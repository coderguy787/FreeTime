"""Secret storage, with the OS keyring as the real store and the file as a fallback.

The session token is a bearer credential: anyone holding it is the signed-in
user. It used to sit in ``config.json`` next to the settings, protected only by
the file mode. That is enough against other accounts on a shared machine, and
not enough against anything that can read a user's home directory - a backup
that syncs it, a dotfile manager that commits it, a support bundle that zips it.

So the token moves into the platform keyring when one is available (Secret
Service, KWallet, or libsecret on Linux; Keychain on macOS; the Windows
credential vault), and only falls back to the config file when no keyring can be
reached. The fallback is recorded explicitly rather than silently, because a
"we protected your token" claim that quietly degraded is worse than no claim at
all.

Nothing here raises. A keyring that hangs or a locked vault must not stop the
client from starting - it degrades to the file and says so.
"""

from __future__ import annotations

import hashlib
import threading
from typing import Dict, Iterable, Optional, Tuple

from .logging_setup import get_logger

log = get_logger("secrets")

# Secret names. These are deliberately identical to the config.json keys they
# mirror, so the fallback lookup is the same string in both places - when the
# names differ, a fallback silently reads a key that was never written and
# every secret looks empty.
TOKEN = "jwt_token"
SESSION_TOKEN = "session_token"
TWO_FACTOR_SECRET = "two_factor_secret"
MEDIA_KEY = "media_key"

# The keyring is a machine-wide store, so the service name is namespaced per
# data directory. Without this, every profile shares one slot: a throwaway
# FREETIME_HOME used for a test would read the signed-in user's real token, and
# two real accounts on one machine would overwrite each other. It also keeps the
# test suite out of the user's actual keyring.
def _service_name() -> str:
    from . import config

    digest = hashlib.sha256(config.DATA_DIR.encode("utf-8")).hexdigest()[:12]
    return f"freetime:{digest}"

_LOCK = threading.RLock()
_BACKEND_STATE: Optional[Tuple[bool, str]] = None   # (usable, backend name)

# Every keyring call is a D-Bus round trip costing a few hundred milliseconds,
# and the client reads the session token on every authenticated request. Left
# uncached that stalls the event loop and makes the UI feel broken, so values
# are held in memory for the life of the process. The cache is invalidated
# whenever a secret is written or cleared, so it can never serve a stale token
# after a login or a logout.
_MEM: Dict[str, str] = {}

# Which names the keyring is known to hold, and which it is known not to.
# _write() consults this on every config save, so a D-Bus round trip there would
# put a visible stall in the middle of the UI thread. Once known, a name stays
# known: a secret only enters or leaves the keyring through this module.
_IN_KEYRING: Dict[str, bool] = {}


def _keyring():
    """Return a working keyring module, or ``None``."""
    global _BACKEND_STATE
    with _LOCK:
        if _BACKEND_STATE is not None:
            usable, name = _BACKEND_STATE
            if not usable:
                return None
            try:
                import keyring

                return keyring
            except Exception:  # noqa: BLE001
                return None
        try:
            import keyring
        except Exception as exc:  # noqa: BLE001
            log.info("no keyring module available (%s)", exc)
            _BACKEND_STATE = (False, "none (keyring not installed)")
            return None
        try:
            backend = keyring.get_keyring()
            name = type(backend).__module__.rsplit(".", 1)[-1]
            # A probe, because a backend can import fine and still have no
            # running service behind it - the common case on a headless box.
            probe = "freetime.__probe__"
            keyring.set_password(_service_name(), probe, "1")
            ok = keyring.get_password(_service_name(), probe) == "1"
            try:
                keyring.delete_password(_service_name(), probe)
            except Exception:  # noqa: BLE001
                pass
            if not ok:
                _BACKEND_STATE = (False, f"{name} (no unlocked keyring behind it)")
                log.warning("keyring backend %s did not answer; using the config file", name)
                return None
        except Exception as exc:  # noqa: BLE001
            name = getattr(exc, "__class__", type(exc)).__name__
            log.warning("keyring unusable (%s: %s); using the config file", name, exc)
            _BACKEND_STATE = (False, f"{name}: {exc}")
            return None
        _BACKEND_STATE = (True, name)
        log.info("storing secrets in the %s keyring", name)
        return keyring


def backend_name() -> str:
    """Human-readable description of where secrets currently live."""
    _keyring()
    if _BACKEND_STATE is None:
        return "unknown"
    usable, name = _BACKEND_STATE
    return f"{name}" if usable else f"config.json (no keyring: {name})"


def available() -> bool:
    """True when secrets are held by the OS keyring rather than the file."""
    return _keyring() is not None


def reset_backend_cache() -> None:
    """Forget what we learned about the keyring, and drop cached values."""
    global _BACKEND_STATE
    with _LOCK:
        _BACKEND_STATE = None
        _MEM.clear()
        _IN_KEYRING.clear()


def warm(names: Optional[Iterable[str]] = None) -> None:
    """Pre-load secrets in a background thread.

    The first keyring call is a D-Bus round trip that can take a few hundred
    milliseconds. Reading a token happens inside request setup and inside widget
    mounting, so paying that on the event loop stalls the UI for long enough to
    be visible - a pushed screen can appear before it has composed. Doing it on
    a worker at startup means every later read is a dictionary hit.

    Best effort by design: a failure here is logged and ignored, because the
    synchronous path still works, just slower.
    """
    wanted = tuple(names) if names else (TOKEN, SESSION_TOKEN, TWO_FACTOR_SECRET)
    for name in wanted:
        try:
            get_secret(name)
        except Exception as exc:  # noqa: BLE001
            log.debug("could not warm %s: %s", name, exc)


def warm_async(names: Optional[Iterable[str]] = None) -> None:
    """Start :func:`warm` on a daemon thread. Safe to call from startup."""
    thread = threading.Thread(
        target=warm, args=(names,), name="freetime-secrets-warm", daemon=True
    )
    thread.start()


def _from_file(name: str) -> str:
    """Read a secret straight out of config.json.

    Deliberately not config.get(): the merged config deliberately omits these
    keys whenever a keyring is in use, so going through it would report "no
    token" on a machine where the token is perfectly safe in the keyring.
    """
    import json

    from . import config

    try:
        with open(config.CONFIG_FILE, "r", encoding="utf-8") as fh:
            data = json.load(fh)
    except (OSError, ValueError):
        return ""
    if not isinstance(data, dict):
        return ""
    return str(data.get(name, "") or "")


def _to_file(name: str, value: str) -> None:
    """Write a secret into config.json without going through the merge."""
    import json

    from . import config

    try:
        with open(config.CONFIG_FILE, "r", encoding="utf-8") as fh:
            data = json.load(fh)
        if not isinstance(data, dict):
            data = {}
    except (OSError, ValueError):
        data = {}
    data[name] = value
    config.save_config(data)


def in_keyring(name: str) -> bool:
    """True when the keyring itself holds ``name``.

    Deliberately separate from :func:`get_secret`, which falls back to the file.
    That fallback is right for reading a token and catastrophic for deciding
    whether the file's copy is redundant: a file-only token read back through
    ``get_secret`` looks like a keyring hit, so a cleanup pass would delete the
    only copy of the user's session.
    """
    with _LOCK:
        if name in _IN_KEYRING:
            return _IN_KEYRING[name]
    keyring = _keyring()
    if keyring is None:
        return False
    try:
        held = bool(keyring.get_password(_service_name(), name))
    except Exception as exc:  # noqa: BLE001
        log.warning("could not read %s from the keyring: %s", name, exc)
        return False
    with _LOCK:
        _IN_KEYRING[name] = held
    return held


def get_secret(name: str) -> str:
    """Read a secret: memory, then the keyring, then the config file."""
    with _LOCK:
        if name in _MEM:
            return _MEM[name]
    keyring = _keyring()
    if keyring is not None:
        try:
            value = keyring.get_password(_service_name(), name)
            with _LOCK:
                _IN_KEYRING[name] = bool(value)
            if value:
                with _LOCK:
                    _MEM[name] = value
                return value
        except Exception as exc:  # noqa: BLE001
            log.warning("could not read %s from the keyring: %s", name, exc)
    return _from_file(name)


def set_secret(name: str, value: str) -> bool:
    """Store a secret. Returns True when it went into the keyring.

    An empty value always clears both copies, so a logout cannot leave a token
    behind in one store while the other still has it.
    """
    from . import config

    if not value:
        clear_secret(name)
        return False

    stored_in_keyring = False
    keyring = _keyring()
    if keyring is not None:
        try:
            keyring.set_password(_service_name(), name, value)
            stored_in_keyring = True
        except Exception as exc:  # noqa: BLE001
            log.warning("could not write %s to the keyring: %s", name, exc)
    with _LOCK:
        _MEM[name] = value
        _IN_KEYRING[name] = stored_in_keyring
    if stored_in_keyring:
        # The keyring is the store. Scrubbed from the file so a backup, a
        # dotfile repo or a support bundle cannot pick the token up.
        _scrub_file(name)
    else:
        # No keyring: the file is the only place it can live.
        _to_file(name, value)
    return stored_in_keyring


def _scrub_file(name: str) -> None:
    """Remove one secret from config.json."""
    import json

    from . import config

    try:
        with open(config.CONFIG_FILE, "r", encoding="utf-8") as fh:
            data = json.load(fh)
    except FileNotFoundError:
        return  # nothing written yet, so nothing to scrub
    except (OSError, ValueError) as exc:
        log.warning("could not read config.json to scrub %s: %s", name, exc)
        return
    try:
        if not isinstance(data, dict) or name not in data:
            return
        data.pop(name, None)
        config.save_config(data)
    except (OSError, ValueError) as exc:
        log.warning("could not scrub %s from config.json: %s", name, exc)


def clear_secret(name: str) -> None:
    """Remove a secret from every store and from the in-memory cache.

    Both copies, always. A logout that cleared the keyring but left the file
    behind would look like it worked and leave a live credential on disk.
    """
    with _LOCK:
        _MEM.pop(name, None)
    keyring = _keyring()
    removed = False
    if keyring is not None:
        try:
            keyring.delete_password(_service_name(), name)
            removed = True
        except Exception as exc:  # noqa: BLE001
            log.debug("keyring had no %s to delete: %s", name, exc)
    with _LOCK:
        # Only claim it is gone if a delete actually succeeded. Recording False
        # after a failed delete would make the next config save drop the file
        # copy on the strength of a keyring entry that is still there.
        if removed:
            _IN_KEYRING[name] = False
    _scrub_file(name)


def migrate_to_keyring() -> int:
    """Move any secrets already sitting in config.json into the keyring.

    Returns how many were moved. Called at startup so an existing install stops
    leaving tokens in the file without the user having to do anything.
    """
    if not available():
        return 0
    moved = 0
    for name in (TOKEN, SESSION_TOKEN, TWO_FACTOR_SECRET):
        value = _from_file(name)
        if not value:
            continue
        try:
            import keyring

            keyring.set_password(_service_name(), name, value)
        except Exception as exc:  # noqa: BLE001
            log.warning("could not migrate %s: %s", name, exc)
            continue
        # Scrubbed only once the keyring copy is confirmed, so a failed write
        # never costs the user their session.
        _scrub_file(name)
        with _LOCK:
            _MEM[name] = value
            _IN_KEYRING[name] = True
        moved += 1
    if moved:
        log.info("moved %d secret(s) out of config.json into the keyring", moved)
    return moved