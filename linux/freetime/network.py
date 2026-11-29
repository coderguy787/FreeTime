"""Keep FreeTime reachable when a VPN owns the default route.

The desktop client always talks to ``https://freetime.publicvm.com:8443``. On a
machine running a full-tunnel VPN (ProtonVPN, Mullvad, ...), that host can be
unreachable even though it is healthy: the tunnel exit sends the request out to
the internet, the server sits behind a home/office NAT that only answers on the
LAN side, and the TLS handshake is reset. The physical interface usually still
reaches it.

So when a connection to the API host fails at the transport level, this module
probes the *physical* default-route interface (the main routing table, which a
VPN leaves alone) and, if the same host answers there, pins FreeTime's sockets
for that host to that interface with ``SO_BINDTODEVICE``. Only the configured
API host and port are affected - everything else in the process keeps using
the normal route.

Nothing here raises: a missing ``/proc``, a kernel without unprivileged
``SO_BINDTODEVICE`` or a failed probe simply leaves the normal route in place.
"""

from __future__ import annotations

import fcntl
import socket
import ssl
import struct
import threading
from typing import Optional, Set, Tuple

from . import config
from .logging_setup import get_logger

log = get_logger("network")

# Linux-only socket option; older Python builds do not export it.
SO_BINDTODEVICE = getattr(socket, "SO_BINDTODEVICE", 25)

_lock = threading.RLock()
_state = "unknown"          # unknown | normal | direct
_interface = ""
_targets: Set[Tuple[str, int]] = set()
_original_connect = None


# ---------------------------------------------------------------------------
# routing helpers
# ---------------------------------------------------------------------------
def default_interface() -> str:
    """The interface that owns the default route in the main table.

    A full-tunnel VPN installs its default route in its own policy-routing
    table (ProtonVPN uses a numeric table plus fwmark rules), so
    ``/proc/net/route`` still lists the physical uplink. That is exactly the
    route we want for a host on the local network.
    """
    try:
        with open("/proc/net/route", "r", encoding="utf-8") as handle:
            lines = handle.readlines()[1:]
    except OSError:
        return ""
    best = ""
    best_metric = None
    for line in lines:
        fields = line.split()
        if len(fields) < 8:
            continue
        iface, destination, _gateway, flags, _ref, _use, metric, mask = fields[:8]
        if iface == "lo":
            continue
        if destination != "00000000" or mask != "00000000":
            continue
        try:
            if not int(flags, 16) & 0x1:  # RTF_UP
                continue
            value = int(metric)
        except ValueError:
            continue
        if best_metric is None or value < best_metric:
            best, best_metric = iface, value
    return best


def _api_endpoint() -> Tuple[str, int]:
    """Host and port of the configured API URL."""
    try:
        from urllib.parse import urlparse

        parsed = urlparse(config.get_api_url())
        host = parsed.hostname or ""
        port = parsed.port or (443 if parsed.scheme == "https" else 80)
        return host, int(port)
    except Exception:
        return "", 8443


def _resolve(host: str, port: int) -> Set[str]:
    addresses: Set[str] = set()
    try:
        for info in socket.getaddrinfo(host, port, socket.AF_INET, socket.SOCK_STREAM):
            addresses.add(info[4][0])
    except OSError:
        pass
    return addresses


def interface_ip(iface: str) -> str:
    """IPv4 address of ``iface`` (empty string when it has none)."""
    if not iface:
        return ""
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        request = struct.pack("256s", iface[:15].encode())
        result = fcntl.ioctl(sock.fileno(), 0x8915, request)  # SIOCGIFADDR
        return socket.inet_ntoa(result[20:24])
    except (OSError, ValueError):
        return ""
    finally:
        try:
            sock.close()
        except OSError:
            pass


def _route_source_ip(address: str, port: int) -> str:
    """Source IP the kernel would pick for ``address``.

    A UDP ``connect`` sends nothing; it only asks the routing tables. If a VPN
    owns the route, the answer is the tunnel address, not the physical one.
    """
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.connect((address, port))
        return sock.getsockname()[0]
    except (OSError, ValueError):
        return ""
    finally:
        try:
            sock.close()
        except OSError:
            pass


def needs_direct_route(host: str = "", iface: str = "") -> bool:
    """True when the kernel sends the API host somewhere other than ``iface``."""
    host = host or _api_endpoint()[0]
    iface = iface or default_interface()
    local = interface_ip(iface)
    if not host or not local:
        return False
    addresses = sorted(_resolve(host, _api_endpoint()[1]))
    if not addresses:
        return False
    source = _route_source_ip(addresses[0], _api_endpoint()[1])
    return bool(source) and source != local


def probe(host: str, iface: str, timeout: float = 4.0) -> bool:
    """True if a TLS handshake to ``host`` succeeds while bound to ``iface``."""
    if not host:
        return False
    port = _api_endpoint()[1]
    try:
        addresses = sorted(_resolve(host, port))
    except Exception:
        addresses = []
    if not addresses:
        return False
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    for address in addresses:
        sock = None
        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            sock.settimeout(timeout)
            if iface:
                sock.setsockopt(socket.SOL_SOCKET, SO_BINDTODEVICE, iface.encode() + b"\0")
            sock.connect((address, port))
            with context.wrap_socket(sock, server_hostname=host):
                return True
        except (OSError, ssl.SSLError):
            continue
        finally:
            if sock is not None:
                try:
                    sock.close()
                except OSError:
                    pass
    return False


# ---------------------------------------------------------------------------
# socket pinning
# ---------------------------------------------------------------------------
def _install(host: str, iface: str) -> None:
    """Pin sockets that connect to the API host to ``iface``."""
    global _original_connect, _interface, _targets
    with _lock:
        port = _api_endpoint()[1]
        _targets = {(address, port) for address in _resolve(host, port)}
        if not _targets:
            return
        _interface = iface
        if _original_connect is not None:
            return
        original = socket.socket.connect
        device = iface.encode() + b"\0"

        def connect(self, address):  # type: ignore[override]
            try:
                if isinstance(address, tuple) and len(address) >= 2:
                    if (str(address[0]), int(address[1])) in _targets:
                        self.setsockopt(socket.SOL_SOCKET, SO_BINDTODEVICE, device)
            except (OSError, ValueError):
                # If the kernel refuses the option the socket still connects
                # over the normal route, which is no worse than before.
                pass
            return original(self, address)

        socket.socket.connect = connect  # type: ignore[assignment]
        _original_connect = original


def note_failure(host: str = "", iface: str = "") -> bool:
    """Try to switch FreeTime to the direct route after a transport failure.

    Returns ``True`` only when the direct probe succeeded and the socket
    pinning is installed, so callers can retry the failed request once.
    """
    return ensure(host, iface)


def ensure(host: str = "", iface: str = "") -> bool:
    """Decide the route once, before the first request.

    A failed request can take the full 30s timeout, so waiting for one before
    testing the physical interface makes the first screen slow whenever a VPN
    is hiding the server. The kernel already knows which interface it would
    use; comparing that source address with the physical interface's own
    address detects the situation instantly.
    """
    global _state
    with _lock:
        if _state == "direct":
            # The first failure installed the direct route and its caller
            # already retried once. Later failures must not make
            # every request run twice.
            return False
        if _state == "normal":
            return False
        mode = str(config.get("direct_connection", "auto")).lower()
        if mode == "off":
            _state = "normal"
            return False
        host = host or _api_endpoint()[0]
        iface = iface or default_interface()
        if not host or not iface:
            _state = "normal"
            return False
        if mode != "on" and not needs_direct_route(host, iface):
            _state = "normal"
            return False
        if not probe(host, iface):
            log.info("direct route via %s did not reach %s; keeping the default route", iface, host)
            _state = "normal"
            return False
        _install(host, iface)
        _state = "direct"
        log.info(
            "default route cannot reach %s; routing FreeTime traffic directly via %s",
            host,
            iface,
        )
        return True


def note_success() -> None:
    """The default route works; don't probe again until something fails."""
    global _state
    with _lock:
        if _state == "unknown":
            _state = "normal"


def state() -> str:
    with _lock:
        return _state


def using_direct_route() -> bool:
    return state() == "direct"


def reset() -> None:
    """Undo the pinning (tests, and when the server setting changes)."""
    global _state, _original_connect, _targets, _interface
    with _lock:
        if _original_connect is not None:
            socket.socket.connect = _original_connect  # type: ignore[assignment]
        _original_connect = None
        _targets = set()
        _interface = ""
        _state = "unknown"
