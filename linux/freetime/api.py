"""Thin, dependency-light REST client for the FreeTime master server.

Design notes
------------
* Every method returns ``(ok, data)`` instead of raising, which keeps the UI
  layer free of try/except noise. ``data`` is the decoded JSON body, or a
  synthetic ``{"error": ...}`` dict on transport failure.
* ``ok`` is ``True`` for any 2xx/3xx status. The server signals business
  errors with 4xx plus an ``error`` string, which the caller surfaces to the
  user verbatim.
* The base URL is read from config on *every* call so that changing the server
  from the Settings tab takes effect immediately (the Windows client had to
  restart for this).
"""

from __future__ import annotations

import io
import json
import mimetypes
import os
import uuid
from typing import Any, Dict, Iterable, List, Optional, Tuple
from urllib.parse import quote

import requests
import urllib3
from requests.adapters import HTTPAdapter

from . import config, network, offline
from .logging_setup import get_logger
from .models import (
    CALL_MISSED,
    CALL_TYPE_AUDIO,
    CALL_TYPE_VIDEO,
    CallSession,
    DownloadRequest,
    FriendRequest,
    Group,
    GroupMember,
    Message,
    User,
    Vote,
    pick,
    unwrap_list,
)

urllib3.disable_warnings(urllib3.exceptions.InsecureRequestWarning)

log = get_logger("api")

Result = Tuple[bool, Any]
DEFAULT_TIMEOUT = 15
STARTUP_TIMEOUT = 8
# (connect, read) bounds. A large upload can still take as long as it
# needs while bytes keep flowing; a stalled one now fails in seconds
# instead of occupying a UI worker for 15 minutes.
UPLOAD_TIMEOUT = (10, 120)
DOWNLOAD_TIMEOUT = (10, 180)
IDEMPOTENT_METHODS = {"GET", "HEAD", "OPTIONS", "PUT"}


def _status_code(data: Any) -> int:
    """HTTP status attached to a failed result by :meth:`ApiClient._parse`."""
    if not isinstance(data, dict):
        return 0
    try:
        return int(data.get("statusCode") or 0)
    except (TypeError, ValueError):
        return 0


def _is_not_found(result: Result) -> bool:
    """True when the first room route was answered with HTTP 404."""
    ok, data = result
    return not ok and _status_code(data) == 404


def _room_path(path: str) -> str:
    """Map a legacy /api/channels route onto its /api/rooms equivalent."""
    if path.startswith("/api/channels"):
        return "/api/rooms" + path[len("/api/channels"):]
    return path


def _device_id() -> str:
    """Stable per-machine device id, so concurrent-login checks work."""
    device_id = config.get("device_id", "")
    if not device_id:
        device_id = f"linux-tui-{uuid.uuid4().hex[:12]}"
        config.set_value("device_id", device_id)
    return str(device_id)


def _device_info() -> dict:
    """Describe this client to the server's session manager.

    Must be sent on *every* endpoint that creates a session, not just login.
    ``session-manager.js`` groups sessions by ``deviceInfo.platform`` and blocks
    a second live session on the same platform unless ``force`` is set. A request
    that omits this gets ``platform: 'Unknown'``, so two logins from this client
    - notably the two-step 2FA one, where ``/api/login`` returns a temp token and
    ``/api/verify-login-totp`` creates the real session - collide with each
    other as "the same unknown platform" and the second one is refused.
    """
    uname = os.uname()
    return {
        "platform": "linux",
        "deviceName": uname.nodename,
        "osVersion": uname.release.split()[0] if uname.release else "",
        "appVersion": "1.0.0",
    }


class ApiClient:
    def __init__(self) -> None:
        self._session = requests.Session()
        # The UI shares this session across its worker pool. Match the
        # pool size so concurrent sends do not queue inside urllib3.
        adapter = HTTPAdapter(pool_connections=8, pool_maxsize=16, max_retries=0)
        self._session.mount("https://", adapter)
        self._session.mount("http://", adapter)
        # Set on the session too, so any call that builds its own headers
        # cannot fall back to the python-requests default that the server's
        # bot check rejects.
        self._session.headers["User-Agent"] = self.USER_AGENT

    # -- transport ---------------------------------------------------------

    def _verify(self) -> bool:
        return not config.allow_self_signed()

    # The server's detectSuspiciousActivity() rejects any User-Agent matching
    # /python/i as a bot (master-server-api.js, the pattern list includes
    # 'python' and 'java' next to 'curl' and 'postman'). A bare requests
    # default is "python-requests/2.x", so every signup came back
    # "Access denied - Suspicious activity detected". Identify the client the
    # way a browser or the Android app would.
    USER_AGENT = "FreeTime/1.0 (Linux TUI)"

    def _headers(self, token: Optional[str] = None) -> Dict[str, str]:
        headers = {
            "Accept": "application/json",
            "User-Agent": self.USER_AGENT,
        }
        auth = token if token is not None else config.get_token()
        if auth:
            headers["Authorization"] = f"Bearer {auth}"
        return headers

    def request(
        self,
        method: str,
        path: str,
        *,
        token: Optional[str] = None,
        json_body: Optional[Dict[str, Any]] = None,
        params: Optional[Dict[str, Any]] = None,
        timeout: int = DEFAULT_TIMEOUT,
    ) -> Result:
        url = f"{config.get_api_url()}{path}"
        headers = self._headers(token)
        if json_body is not None:
            headers["Content-Type"] = "application/json"
        log.debug("%s %s", method, url)
        # One cheap routing decision before the first call, so a VPN that
        # cannot reach the server does not cost a full request timeout.
        if network.state() == "unknown":
            network.ensure()
        # A transport retry on POST can duplicate a message the server
        # already relayed before the response was lost. Only retry
        # methods that are safe to repeat.
        attempts = (0, 1) if method.upper() in IDEMPOTENT_METHODS else (0,)
        for attempt in attempts:
            try:
                response = self._session.request(
                    method,
                    url,
                    headers=headers,
                    json=json_body,
                    params=params,
                    timeout=timeout,
                    verify=self._verify(),
                )
                network.note_success()
                offline.offline.note_success()
                return self._parse(response)
            except requests.RequestException as exc:
                # A full-tunnel VPN can make the server unreachable even when
                # it is healthy. ``note_failure`` probes the physical interface
                # and pins this host's sockets to it when that route works.
                if attempt == 0 and network.note_failure():
                    log.info("retrying %s %s over the direct route", method, url)
                    continue
                log.warning("%s %s failed: %s", method, url, exc)
                offline.offline.note_failure()
                return False, {"error": f"Network error: {exc}"}
        return False, {"error": "Network error: request failed"}

    def _parse(self, response: requests.Response) -> Result:
        if not response.content:
            if response.status_code >= 400:
                # Keep the HTTP status on failures so callers can tell a
                # rejected token (401) apart from an unreachable server.
                return False, {
                    "error": f"HTTP {response.status_code}",
                    "statusCode": response.status_code,
                }
            return True, {}
        try:
            data = response.json()
        except ValueError:
            data = {"raw": response.text}
        if response.status_code >= 400:
            if isinstance(data, dict):
                data.setdefault("statusCode", response.status_code)
            else:
                data = {"raw": data, "statusCode": response.status_code}
            return False, data
        return True, data

    def get(self, path: str, **kw: Any) -> Result:
        return self.request("GET", path, **kw)

    def post(self, path: str, json_body: Optional[Dict[str, Any]] = None, **kw: Any) -> Result:
        return self.request("POST", path, json_body=json_body, **kw)

    def put(self, path: str, json_body: Optional[Dict[str, Any]] = None, **kw: Any) -> Result:
        return self.request("PUT", path, json_body=json_body, **kw)

    def delete(self, path: str, **kw: Any) -> Result:
        return self.request("DELETE", path, **kw)

    # -- multipart ---------------------------------------------------------

    def upload(
        self,
        path: str,
        file_path: str,
        *,
        field: str = "media",
        fields: Optional[Dict[str, str]] = None,
        token: Optional[str] = None,
        timeout: int = UPLOAD_TIMEOUT,
        progress: Optional[Any] = None,
    ) -> Result:
        url = f"{config.get_api_url()}{path}"
        headers = {"Authorization": f"Bearer {token or config.get_token()}"}
        mime = mimetypes.guess_type(file_path)[0] or "application/octet-stream"
        for attempt in (0,):
            try:
                with open(file_path, "rb") as handle:
                    files = {field: (os.path.basename(file_path), handle, mime)}
                    response = self._session.post(
                        url,
                        files=files,
                        data=fields or {},
                        headers=headers,
                        timeout=timeout,
                        verify=self._verify(),
                    )
                network.note_success()
                return self._parse(response)
            except OSError as exc:
                return False, {"error": f"Cannot read file: {exc}"}
            except requests.RequestException as exc:
                if attempt == 0 and network.note_failure():
                    log.info("retrying upload to %s over the direct route", url)
                    continue
                return False, {"error": f"Upload failed: {exc}"}
        return False, {"error": "Upload failed"}

    def upload_data(
        self,
        path: str,
        data: bytes,
        file_name: str,
        mime_type: str,
        *,
        field: str = "media",
        fields: Optional[Dict[str, str]] = None,
        token: Optional[str] = None,
        timeout: int = UPLOAD_TIMEOUT,
    ) -> Result:
        """Multipart upload from memory.

        GIFs are downloaded from the Giphy CDN as bytes, so writing them to a
        temporary file just to upload them again would be wasted work.
        """
        url = f"{config.get_api_url()}{path}"
        headers = {"Authorization": f"Bearer {token or config.get_token()}"}
        for attempt in (0,):
            try:
                files = {field: (file_name, io.BytesIO(data), mime_type or "application/octet-stream")}
                response = self._session.post(
                    url,
                    files=files,
                    data=fields or {},
                    headers=headers,
                    timeout=timeout,
                    verify=self._verify(),
                )
                network.note_success()
                return self._parse(response)
            except requests.RequestException as exc:
                if attempt == 0 and network.note_failure():
                    log.info("retrying upload to %s over the direct route", url)
                    continue
                return False, {"error": f"Upload failed: {exc}"}
        return False, {"error": "Upload failed"}

    def upload_many_data(
        self,
        path: str,
        files: List[Tuple[str, str, bytes, str]],
        *,
        fields: Any = None,
        token: Optional[str] = None,
        timeout: int = UPLOAD_TIMEOUT,
    ) -> Result:
        """Multipart upload of several in-memory files (a sticker pack).

        ``files`` entries are ``(field, file_name, bytes, mime_type)``. ``fields``
        may be a dict or a list of tuples when a key has to be repeated.
        """
        url = f"{config.get_api_url()}{path}"
        headers = self._headers(token)
        for attempt in (0,):
            streams: List[io.BytesIO] = []
            try:
                multipart = []
                for field, file_name, data, mime_type in files:
                    stream = io.BytesIO(data)
                    streams.append(stream)
                    multipart.append((field, (file_name, stream, mime_type or "application/octet-stream")))
                response = self._session.post(
                    url,
                    files=multipart,
                    data=fields or {},
                    headers=headers,
                    timeout=timeout,
                    verify=self._verify(),
                )
                network.note_success()
                return self._parse(response)
            except requests.RequestException as exc:
                if attempt == 0 and network.note_failure():
                    log.info("retrying pack upload to %s over the direct route", url)
                    continue
                return False, {"error": f"Upload failed: {exc}"}
            finally:
                for stream in streams:
                    try:
                        stream.close()
                    except Exception:
                        pass
        return False, {"error": "Upload failed"}

    def download(
        self,
        path: str,
        save_path: str,
        *,
        token: Optional[str] = None,
        timeout: int = DOWNLOAD_TIMEOUT,
    ) -> Tuple[bool, Dict[str, Any]]:
        """Stream a URL to ``save_path``; returns ``(ok, meta)``.

        ``meta`` always carries the response headers, because the media
        endpoints signal encryption via ``X-Encrypted`` / ``X-Encryption-Key``.
        """
        url = path if path.startswith("http") else f"{config.get_api_url()}{path}"
        os.makedirs(os.path.dirname(os.path.abspath(save_path)), exist_ok=True)
        for attempt in (0, 1):
            try:
                response = self._session.get(
                    url,
                    headers={
                        **self._headers(token),
                        "Authorization": f"Bearer {token or config.get_token()}",
                    },
                    timeout=timeout,
                    stream=True,
                    verify=self._verify(),
                )
                network.note_success()
                if response.status_code >= 400:
                    # Keep the numeric status so callers can special-case 403
                    # (protected media awaiting the sender's approval).
                    body: Dict[str, Any] = {"status_code": response.status_code}
                    try:
                        payload = response.json()
                        if isinstance(payload, dict):
                            body.update(payload)
                    except ValueError:
                        body.setdefault("error", f"HTTP {response.status_code}")
                    body["status_code"] = response.status_code
                    return False, body
                with open(save_path, "wb") as handle:
                    for chunk in response.iter_content(chunk_size=65536):
                        if chunk:
                            handle.write(chunk)
                return True, dict(response.headers)
            except OSError as exc:
                return False, {"error": f"Cannot write file: {exc}"}
            except requests.RequestException as exc:
                if attempt == 0 and network.note_failure():
                    log.info("retrying download from %s over the direct route", url)
                    continue
                return False, {"error": f"Download failed: {exc}"}
        return False, {"error": "Download failed"}

    def get_bytes(
        self,
        path: str,
        *,
        token: Optional[str] = None,
        timeout: int = DEFAULT_TIMEOUT,
    ) -> Optional[bytes]:
        """Fetch a small authenticated binary payload (a sticker image).

        Unlike :meth:`download` this keeps the bytes in memory; stickers are a
        few kilobytes and the caller caches them on disk itself. Same retry and
        routing rules as every other request, and it never raises.
        """
        url = f"{config.get_api_url()}{path}"
        for attempt in (0, 1):
            try:
                response = self._session.get(
                    url,
                    headers=self._headers(token),
                    timeout=timeout,
                    verify=self._verify(),
                )
                network.note_success()
                if response.status_code >= 400:
                    log.warning("binary GET %s returned HTTP %s", url, response.status_code)
                    return None
                return response.content
            except requests.RequestException as exc:
                if attempt == 0 and network.note_failure():
                    log.info("retrying binary GET %s over the direct route", url)
                    continue
                log.warning("binary GET %s failed: %s", url, exc)
                return None
        return None


class ApiService:
    """Typed wrapper around :class:`ApiClient`."""

    def __init__(self) -> None:
        self.client = ApiClient()

    # ======================================================================
    # Auth
    # ======================================================================

    def login(self, username: str, password: str, remember_me: bool = True, force: bool = False) -> Result:
        ok, data = self.client.post(
            "/api/login",
            {
                "username": username.strip(),
                "password": password,
                "deviceId": _device_id(),
                "rememberMe": remember_me,
                "force": force,
                "deviceInfo": _device_info(),
            },
        )
        if ok and data.get("requiresTwoFactor") and data.get("tempToken"):
            config.save_session_token(data["tempToken"])
        return ok, data

    def signup(
        self,
        username: str,
        email: str,
        display_name: str,
        password: str,
        confirm_password: str,
    ) -> Result:
        ok, data = self.client.post(
            "/api/signup",
            {
                "username": username.strip(),
                "email": email.strip().lower(),
                "displayName": display_name.strip(),
                "password": password,
                "confirmPassword": confirm_password,
                "deviceFingerprint": {
                    "deviceId": _device_id(),
                    "deviceName": os.uname().nodename,
                    "deviceModel": "TUI",
                    "deviceBrand": "FreeTime",
                    "product": "freetime-linux-gui",
                    "osVersion": " ".join(os.uname().release.split()[:1]),
                    "appVersion": "1.0.0",
                    "timestamp": 0,
                },
            },
        )
        if ok and data.get("tempToken"):
            config.save_session_token(data["tempToken"])
        return ok, data

    def verify_login_totp(self, code: str, force: bool = False, remember_me: bool = True) -> Result:
        # deviceId and deviceInfo are required here, not just on /api/login:
        # this is the call that actually creates the session, and the server
        # reads the platform off this body. Omitting them made every 2FA login
        # register as platform 'Unknown', so the next one collided with it.
        ok, data = self.client.post(
            "/api/verify-login-totp",
            {
                "totpCode": code.strip(),
                "rememberMe": remember_me,
                "force": force,
                "deviceId": _device_id(),
                "deviceInfo": _device_info(),
            },
            token=config.get_session_token(),
        )
        token = data.get("token") or data.get("accessToken")
        if ok and token:
            config.save_token(str(token))
            config.save_session_token("")
        return ok, data

    def setup_authenticator(self) -> Result:
        # The handler reads `setupMode` off the temp JWT (not the body) and
        # generates the secret server-side, returning the otpauth:// URI.
        return self.client.post("/api/setup-authenticator", {}, token=config.get_session_token())

    def verify_authenticator(self, code: str) -> Result:
        # The secret is read from the user record server-side; sending it in
        # the body is ignored, so we only need the code plus the temp token.
        ok, data = self.client.post(
            "/api/verify-authenticator",
            {"totpCode": code.strip(), "rememberMe": True},
            token=config.get_session_token(),
        )
        token = data.get("token") or data.get("accessToken")
        if ok and token:
            config.save_token(str(token))
            config.save_session_token("")
            config.set_two_factor_secret("")
        return ok, data

    def send_login_verification_email(self) -> Result:
        return self.client.post("/api/send-login-verification-email", {}, token=config.get_session_token())

    def verify_login_email_code(self, email_code: str) -> Result:
        # The handler destructures `{ code }`; an `emailCode` key is silently
        # ignored and always comes back 400 "Code is required".
        ok, data = self.client.post(
            "/api/verify-login-email-code", {"code": email_code.strip()}, token=config.get_session_token()
        )
        token = data.get("token") or data.get("accessToken")
        if ok and token:
            config.save_token(str(token))
            config.save_session_token("")
        return ok, data

    def recover(self, email: str) -> Result:
        """Start account recovery (``POST /api/auth/recover``).

        Like ``login`` this hands back a 2FA temp token rather than a session,
        so it is stored here - every caller then proves ownership with the
        authenticator before anything privileged is allowed.
        """
        ok, data = self.client.post("/api/auth/recover", {"email": email.strip().lower()})
        if ok and data.get("tempToken"):
            config.save_session_token(data["tempToken"])
        return ok, data

    def reset_password(self, new_password: str) -> Result:
        # Gated on verifyToken, so this needs the *full* token that
        # verify-login-totp hands back, not the 2FA temp token.
        return self.client.post(
            "/api/auth/reset-password", {"newPassword": new_password}, token=config.get_any_token()
        )

    def verify_token(self) -> Result:
        """``GET /api/verify`` - the identity check behind forgot-username.

        Unlike the ``verifyToken``-gated routes this handler reads the header
        itself with ``authorization.replace('Bearer ', '')``, so it accepts a
        2FA temp token as well as a full session token - hence
        :func:`config.get_any_token`. The response nests the identity under
        ``user`` rather than at the top level.
        """
        return self.client.get("/api/verify", token=config.get_any_token())

    def verify_session(self) -> Result:
        """Check the saved session token on startup.

        Only the full token is used here: a 2FA temp token is not a session,
        and treating one as valid would make the client think a half-finished
        login is a signed-in account. A 401 in the returned payload means the
        token really is dead; anything else (a timeout, a 5xx) is treated as
        "unknown" by the caller so a temporary outage never signs the user out.
        """
        token = config.get_token()
        if not token:
            return False, {"error": "No saved session", "statusCode": 401}
        return self.client.get("/api/verify", token=token)

    def logout(self, timeout: int = 5) -> Result:
        """End the session on the server and clear local credentials.

        Kept short-timeout because it may be called from a synchronous path.
        UI code that must never block should clear locally and use
        :meth:`revoke_session` instead.
        """
        # master-server only exposes POST /api/logout.
        ok, _ = self.client.post("/api/logout", {}, timeout=timeout)
        config.clear_tokens()
        return ok, {}

    def revoke_session(self, token: str, timeout: int = 5) -> None:
        """Best-effort server-side logout for an already-cleared session.

        Never raises and never touches local storage. The desktop has already
        forgotten the token by the time this runs, so an unreachable server
        cannot keep the logout button frozen on the Tk thread.
        """
        if not token:
            return
        try:
            self.client.post("/api/logout", {}, token=token, timeout=timeout)
        except Exception:  # noqa: BLE001 - logout is best effort
            pass

    # ======================================================================
    # Profile
    # ======================================================================

    def get_profile(self, user_id: str = "") -> Result:
        """`GET /api/users/:userId/public-profile` (there is no plain GET .../profile)."""
        uid = user_id or config.current_user_id()
        if not uid:
            return False, {"error": "Not signed in"}
        ok, data = self.client.get(f"/api/users/{uid}/public-profile")
        if ok and not user_id:
            user = pick(data, "user", "profile", default=data)
            if isinstance(user, dict):
                config.save_user_data(user)
        return ok, data

    def update_profile(self, **fields: Any) -> Result:
        uid = config.current_user_id()
        if not uid:
            return False, {"error": "Not signed in"}
        payload = {k: v for k, v in fields.items() if v is not None}
        ok, data = self.client.put(f"/api/users/{uid}/profile", payload)
        if ok:
            cached = config.get_user_data()
            cached.update(payload)
            config.save_user_data(cached)
        return ok, data

    def update_username(self, username: str) -> Result:
        return self.client.put(f"/api/users/{config.current_user_id()}/username", {"username": username.strip()})

    def update_display_name(self, display_name: str) -> Result:
        return self.client.put(
            f"/api/users/{config.current_user_id()}/displayName", {"displayName": display_name.strip()}
        )

    def update_bio(self, bio: str) -> Result:
        return self.client.put(f"/api/users/{config.current_user_id()}/bio", {"bio": bio})

    def set_status_message(self, message: str) -> Result:
        return self.client.put(
            f"/api/users/{config.current_user_id()}/status-message", {"message": message}
        )

    def set_pronouns(self, pronouns: str) -> Result:
        return self.update_profile(pronouns=pronouns)

    # NB: there is deliberately no set_tags(). Tags are granted from the admin
    # panel, so the client does not offer a way to assign them to yourself.

    def get_status(self, user_id: str) -> Result:
        return self.client.get(f"/api/users/{user_id}/status")

    def get_online_status(self, user_id: str) -> Result:
        return self.client.get(f"/api/users/{user_id}/online-status")

    def get_public_profile(self, user_id: str) -> Dict[str, Any]:
        """A user's profile, including the avatar URL.

        ``GET /api/verify`` - which is what establishes who the signed-in user is
        - returns a deliberately minimal object: id, username, email, name, role
        and tags, with **no profile block at all**. So the client had no way to
        learn its own avatar URL, and its own picture never appeared, even on
        accounts that had one. This route returns the full profile including
        ``avatar``, and it is permitted for your own id.
        """
        ok, data = self.client.get(f"/api/users/{user_id}/public-profile")
        return data if ok and isinstance(data, dict) else {}

    def get_online_status_batch(self, user_ids: Iterable[str]) -> Dict[str, Any]:
        """Presence for many users in one request.

        ``POST /api/users/online-status-batch`` returns
        ``{success, statuses: {<userId>: {userId, isOnline, lastSeen,
        status}}}``. This is the call a contact list needs: the per-user route
        means one request per row, which on a fifty-chat sidebar is fifty
        round trips before anything can be drawn, and it is why presence used to
        read as "everyone offline" until a socket event happened to arrive.

        Never raises: a failed lookup yields an empty dict, so a contact list
        degrades to "unknown" rather than to a false "offline".
        """
        ids = [str(u) for u in user_ids if u]
        if not ids:
            return {}
        ok, data = self.client.post("/api/users/online-status-batch", {"userIds": ids})
        if not ok or not isinstance(data, dict):
            return {}
        statuses = data.get("statuses")
        if not isinstance(statuses, dict):
            return {}
        return {str(k): v for k, v in statuses.items() if isinstance(v, dict)}

    def get_badges(self, user_id: str) -> List[Dict[str, Any]]:
        ok, data = self.client.get(f"/api/users/{user_id}/badges")
        return unwrap_list(data, "badges") if ok else []

    def search_users(self, query: str) -> List[User]:
        if not query.strip():
            return []
        ok, data = self.client.get("/api/users/search", params={"q": query.strip()})
        if not ok:
            return []
        return [User.from_dict(item) for item in unwrap_list(data, "users", "results")]

    def block_user(self, user_id: str) -> Result:
        # Blocking lives under /api/friends/:userId/block; /api/users/:id/block
        # is only an unblock (DELETE .../block/:blockUserId).
        return self.client.post(f"/api/friends/{user_id}/block", {})

    def unblock_user(self, user_id: str) -> Result:
        uid = config.current_user_id()
        ok, data = self.client.delete(f"/api/users/{uid}/block/{user_id}")
        if not ok:
            # No block id available to the client, so fall back to the friend
            # delete route which the server also treats as an unblock.
            ok, data = self.client.delete(f"/api/friends/{user_id}")
        return ok, data

    def report_user(self, user_id: str, reason: str, description: str = "") -> Result:
        return self.client.post(
            f"/api/users/{user_id}/report",
            {"reason": reason, "description": description},
        )

    # -- avatar / banner ----------------------------------------------------

    def upload_profile_image(self, file_path: str) -> Result:
        import base64

        uid = config.current_user_id()
        with open(file_path, "rb") as handle:
            payload = base64.b64encode(handle.read()).decode()
        mime = mimetypes.guess_type(file_path)[0] or "image/png"
        return self.client.post(f"/api/users/{uid}/profile-image", {"image": payload, "mimeType": mime})

    def delete_profile_image(self) -> Result:
        return self.client.delete(f"/api/users/{config.current_user_id()}/profile-image")

    def upload_banner(self, file_path: str) -> Result:
        import base64

        uid = config.current_user_id()
        with open(file_path, "rb") as handle:
            payload = base64.b64encode(handle.read()).decode()
        mime = mimetypes.guess_type(file_path)[0] or "image/png"
        return self.client.post(f"/api/users/{uid}/profile-banner", {"image": payload, "mimeType": mime})

    def delete_banner(self) -> Result:
        return self.client.delete(f"/api/users/{config.current_user_id()}/profile-banner")

    # ======================================================================
    # Privacy + security
    # ======================================================================

    def get_privacy_settings(self) -> Result:
        return self.client.get(f"/api/users/{config.current_user_id()}/privacy-settings")

    def update_privacy_settings(self, settings: Dict[str, str]) -> Result:
        return self.client.put(f"/api/users/{config.current_user_id()}/privacy-settings", settings)

    def change_password(self, old_password: str, new_password: str, totp_code: str = "") -> Result:
        uid = config.current_user_id()
        body: Dict[str, Any] = {"oldPassword": old_password, "newPassword": new_password}
        if totp_code:
            body["totpCode"] = totp_code
        return self.client.put(f"/api/users/{uid}/change-password", body)

    def delete_account(self, reason: str = "") -> Result:
        return self.client.delete(
            f"/api/users/{config.current_user_id()}/delete-account", json_body={"reason": reason}
        )

    def register_device(self) -> Result:
        return self.client.post(
            "/api/device/register",
            {
                "deviceId": _device_id(),
                "deviceName": os.uname().nodename,
                "deviceType": "linux",
                "osVersion": " ".join(os.uname().release.split()[:1]),
                "appVersion": "1.0.0",
            },
        )

    def server_health(self) -> Result:
        return self.client.get("/api/health", token="")

    # ======================================================================
    # Device synchronisation (Linux <-> Android)
    # ======================================================================
    def export_account(self) -> Result:
        """``GET /api/sync/export`` - the server-side full account bundle."""
        return self.client.get("/api/sync/export")

    def generate_sync_code(self) -> Result:
        """Ask the server for a fresh one-time device-pairing code.

        The Android client shows this code; the Linux client claims it.  The
        code is single-use and expires after five minutes.
        """
        return self.client.post("/api/sync/code", {})

    def sync_code_status(self, code: str) -> Result:
        return self.client.get(f"/api/sync/code/{code}/status")

    def claim_sync_code(self, code: str) -> Result:
        """Claim a code generated on another device of the same account."""
        return self.client.post("/api/sync/claim", {"code": code})

    def sync_bundle(self, code: str) -> Result:
        """Fetch the history bundle the Android device pushed for ``code``."""
        return self.client.get(f"/api/sync/bundle/{code}")

    def push_sync_bundle(self, code: str, bundle: Any) -> Result:
        """Android side: upload the history bundle for a claimed code."""
        return self.client.post("/api/sync/push", {"code": code, "bundle": bundle})

    # ======================================================================
    # Private messages
    # ======================================================================

    def fetch_messages(self, peer_id: str, limit: int = 100) -> Tuple[bool, List[Message]]:
        """``GET /api/messages/:peerId`` - returns success alongside the page.

        The flag matters: an empty list from a failed request is
        indistinguishable from a genuinely empty conversation, and callers
        must not treat the first as "there are no messages".
        """
        ok, data = self.client.get(f"/api/messages/{peer_id}", params={"limit": limit})
        if not ok:
            return False, []
        return True, [Message.from_dict(m) for m in unwrap_list(data, "messages")]

    def get_messages(self, peer_id: str, limit: int = 100) -> List[Message]:
        return self.fetch_messages(peer_id, limit)[1]

    def send_message(
        self,
        recipient_id: str,
        content: str,
        reply_to_id: str = "",
        reply_to_username: str = "",
        reply_to_text: str = "",
        media_share_mode: str = "",
        media_id: str = "",
        media_type: str = "",
        media_name: str = "",
        media_size: int = 0,
        encrypted: bool = False,
        encryption_key: str = "",
        sticker_id: str = "",
        pack_id: str = "",
        sticker_emoji: str = "",
        message_id: str = "",
    ) -> Result:
        body: Dict[str, Any] = {"recipientId": recipient_id, "content": content}
        if message_id:
            body["messageId"] = message_id
        if reply_to_id:
            body.update(
                {
                    "replyToMessageId": reply_to_id,
                    "replyToUsername": reply_to_username,
                    "replyToText": reply_to_text,
                }
            )
        if media_share_mode:
            body["mediaShareMode"] = media_share_mode
        if media_id:
            body["mediaId"] = media_id
        if media_type:
            body["mediaType"] = media_type
        if media_name:
            body["mediaName"] = media_name
        if media_size:
            body["mediaSize"] = media_size
        if encrypted:
            body["encrypted"] = True
        if encryption_key:
            body["encryptionKey"] = encryption_key
        if sticker_id:
            body["stickerId"] = sticker_id
        if pack_id:
            body["packId"] = pack_id
        if sticker_emoji:
            body["stickerEmoji"] = sticker_emoji
        return self.client.post("/api/messages", body)

    def search_messages(self, peer_id: str, query: str, limit: int = 50) -> List[Message]:
        """The server has no message-search endpoint, so filter the page we hold.

        The conversation already keeps the most recent ``limit`` messages in
        memory; scanning that is what the Android app effectively does too.
        """
        from .state import store  # local import: state imports this module

        needle = query.strip().lower()
        if not needle:
            return []
        history = store.private_messages.get(peer_id, [])
        hits = [m for m in history if needle in (m.content or "").lower()]
        return hits[-limit:]

    def delete_message(self, message_id: str) -> Result:
        return self.client.delete(f"/api/messages/{message_id}")

    def mark_read(self, message_id: str) -> Result:
        return self.client.post(f"/api/messages/{message_id}/read", {})

    def send_typing(self, peer_id: str) -> Result:
        return self.client.post(f"/api/chat/{peer_id}/typing", {})

    def stop_typing(self, peer_id: str) -> Result:
        """Clear the peer's "typing..." indicator.

        Without this the other side keeps showing it until the server's own
        timeout expires, which reads as a stuck indicator.
        """
        return self.client.post(f"/api/chat/{peer_id}/typing-stop", {})

    def delete_history(self, peer_id: str, deletion_type: str = "one_side") -> Result:
        """Clear a private chat.

        ``one_side`` hides the exchange for this account only (the other
        person keeps their copy); ``both`` asks the server to remove it for
        everyone. The old client sent no body at all, which made every clear
        destructive for both users.
        """
        return self.client.delete(
            f"/api/chat/{peer_id}/delete-history",
            json_body={
                "targetUserId": peer_id,
                "chatId": "all",
                "deletionType": deletion_type,
            },
        )

    def add_reaction(self, message_id: str, emoji: str) -> Result:
        return self.client.post(f"/api/messages/{message_id}/reactions", {"emoji": emoji})

    def remove_reaction(self, message_id: str, emoji: str) -> Result:
        return self.client.delete(f"/api/messages/{message_id}/reactions/{emoji}")

    # ======================================================================
    # Group messages
    # ======================================================================

    def fetch_group_messages(self, group_id: str, limit: int = 100) -> Tuple[bool, List[Message]]:
        ok, data = self.client.get(f"/api/groups/{group_id}/messages", params={"limit": limit})
        if not ok:
            return False, []
        return True, [Message.from_dict(m) for m in unwrap_list(data, "messages")]

    def get_group_messages(self, group_id: str, limit: int = 100) -> List[Message]:
        return self.fetch_group_messages(group_id, limit)[1]

    def send_group_message(
        self,
        group_id: str,
        content: str,
        reply_to_id: str = "",
        media_share_mode: str = "",
        media_id: str = "",
        media_type: str = "",
        media_name: str = "",
        media_size: int = 0,
        encrypted: bool = False,
        encryption_key: str = "",
        sticker_id: str = "",
        pack_id: str = "",
        sticker_emoji: str = "",
        message_id: str = "",
    ) -> Result:
        body: Dict[str, Any] = {"content": content}
        if message_id:
            body["messageId"] = message_id
        if reply_to_id:
            body["replyToMessageId"] = reply_to_id
        if media_share_mode:
            body["mediaShareMode"] = media_share_mode
        if media_id:
            body["mediaId"] = media_id
        if media_type:
            body["mediaType"] = media_type
        if media_name:
            body["mediaName"] = media_name
        if media_size:
            body["mediaSize"] = media_size
        if encrypted:
            body["encrypted"] = True
        if encryption_key:
            body["encryptionKey"] = encryption_key
        if sticker_id:
            body["stickerId"] = sticker_id
        if pack_id:
            body["packId"] = pack_id
        if sticker_emoji:
            body["stickerEmoji"] = sticker_emoji
        return self.client.post(f"/api/groups/{group_id}/messages", body)

    def delete_group_message(self, group_id: str, message_id: str) -> Result:
        return self.client.delete(f"/api/groups/{group_id}/messages/{message_id}")

    def add_group_reaction(self, group_id: str, message_id: str, emoji: str) -> Result:
        return self.client.post(f"/api/groups/{group_id}/messages/{message_id}/reactions", {"emoji": emoji})

    def remove_group_reaction(self, group_id: str, message_id: str, emoji: str) -> Result:
        return self.client.delete(f"/api/groups/{group_id}/messages/{message_id}/reactions/{emoji}")

    # ======================================================================
    # Media / file exchange
    # ======================================================================

    def upload_media(
        self,
        file_path: str,
        recipient_id: str = "",
        group_id: str = "",
        public: bool = False,
    ) -> Result:
        """Upload a file.

        ``public=True`` sends ``mediaShareMode=public`` and the server stores it
        unencrypted (it becomes a *public image* that anyone with the id can
        fetch). Everything else is *protected*: encrypted client- or
        server-side with a key returned in the upload response.
        """
        fields = {
            "recipientId": recipient_id or "",
            "groupId": group_id or "",
            "encrypted": "false" if public else "true",
            "mediaShareMode": "public" if public else "protected",
        }
        if public:
            fields["encrypted"] = "false"
        return self.client.upload("/api/media/upload", file_path, field="media", fields=fields)

    def upload_media_bytes(
        self,
        data: bytes,
        file_name: str,
        mime_type: str,
        recipient_id: str = "",
        group_id: str = "",
        public: bool = False,
    ) -> Result:
        """Upload in-memory bytes (used for GIFs downloaded from the CDN)."""
        fields = {
            "recipientId": recipient_id or "",
            "groupId": group_id or "",
            "encrypted": "false" if public else "true",
            "mediaShareMode": "public" if public else "protected",
        }
        return self.client.upload_data(
            "/api/media/upload",
            data,
            file_name,
            mime_type,
            field="media",
            fields=fields,
        )

    # -- GIF library -------------------------------------------------------
    # The server proxies Giphy, so the desktop client uses the same library and
    # response shape as the Android GifPickerDialog.
    def trending_gifs(self, limit: int = 30) -> Result:
        capped = max(1, min(int(limit or 30), 50))
        return self.client.get("/api/gifs/trending", params={"limit": capped, "rating": "g"})

    def search_gifs(self, query: str, limit: int = 30) -> Result:
        capped = max(1, min(int(limit or 30), 50))
        return self.client.get(
            "/api/gifs/search",
            params={"q": query, "limit": capped, "rating": "g"},
        )

    # -- sticker library ---------------------------------------------------
    # Stickers are first-party assets served by the master server, so they use
    # the same authenticated session as the rest of the API (not the Giphy
    # proxy's public CDN).
    def get_sticker_packs(self) -> Result:
        return self.client.get("/api/stickers/packs")

    def get_sticker_pack(self, pack_id: str) -> Result:
        if not pack_id:
            return False, {"error": "No sticker pack selected"}
        return self.client.get(f"/api/stickers/packs/{quote(str(pack_id), safe='')}")

    def get_sticker_bytes(self, sticker_id: str) -> Optional[bytes]:
        """Download one sticker's image bytes, or ``None`` on any failure."""
        if not sticker_id:
            return None
        return self.client.get_bytes(f"/api/stickers/{quote(str(sticker_id), safe='')}/download")

    def upload_sticker(
        self,
        data: bytes,
        file_name: str,
        mime_type: str,
        *,
        pack_id: str = "",
        pack_name: str = "",
        emoji: str = "",
        keywords: str = "",
    ) -> Result:
        """Publish a personal sticker. The server creates the pack if needed."""
        fields: Dict[str, str] = {}
        for key, value in (
            ("packId", pack_id),
            ("packName", pack_name),
            ("emoji", emoji),
            ("keywords", keywords),
        ):
            if value:
                fields[key] = value
        return self.client.upload_data(
            "/api/stickers",
            data,
            file_name or "sticker.png",
            mime_type or "image/png",
            field="sticker",
            fields=fields,
        )

    def upload_sticker_pack(
        self,
        entries: List[Dict[str, Any]],
        pack_name: str,
        description: str = "",
    ) -> Result:
        """Create a new pack from two or more prepared sticker images.

        Each entry is ``{"data": bytes, "name": str, "mime": str,
        "emoji": str, "keywords": list[str] | str}``. Editing is done in the
        creator dialog before this call; the server only stores/publishes.
        """
        if len(entries) < 2:
            return False, {"error": "A sticker pack needs at least two images"}
        if len(entries) > 32:
            return False, {"error": "A sticker pack can contain at most 32 images"}

        files: List[Tuple[str, str, bytes, str]] = []
        fields: List[Tuple[str, str]] = [("packName", str(pack_name or "").strip())]
        if description.strip():
            fields.append(("description", description.strip()))

        for entry in entries:
            keywords = entry.get("keywords") or []
            if isinstance(keywords, (list, tuple)):
                keyword_text = ",".join(str(item).strip() for item in keywords if str(item).strip())
            else:
                keyword_text = str(keywords)
            files.append((
                "stickers",
                str(entry.get("name") or "sticker.png"),
                bytes(entry.get("data") or b""),
                str(entry.get("mime") or "image/png"),
            ))
            fields.append(("emojis", str(entry.get("emoji") or "")))
            fields.append(("keywords", keyword_text))

        return self.client.upload_many_data("/api/stickers/packs", files, fields=fields)

    def delete_sticker(self, sticker_id: str) -> Result:
        """Remove one of the signed-in user's own uploaded stickers."""
        if not sticker_id:
            return False, {"error": "No sticker selected"}
        return self.client.delete(f"/api/stickers/{quote(str(sticker_id), safe='')}")

    def delete_sticker_pack(self, pack_id: str) -> Result:
        """Delete one of the signed-in user's own sticker packs."""
        if not pack_id:
            return False, {"error": "No sticker pack selected"}
        return self.client.delete(f"/api/stickers/packs/{quote(str(pack_id), safe='')}")

    def download_media(self, media_id: str, save_path: str) -> Tuple[bool, Dict[str, Any]]:
        return self.client.download(f"/api/media/{media_id}/download", save_path)

    def request_media_download(self, media_id: str, reason: str = "") -> Result:
        return self.client.post(f"/api/media/{media_id}/download-request", {"reason": reason})

    def approve_media_download(self, request_id: str) -> Result:
        return self.client.put(f"/api/media/download-request/{request_id}/approve", {})

    def deny_media_download(self, request_id: str) -> Result:
        return self.client.put(f"/api/media/download-request/{request_id}/deny", {})

    def pending_download_requests(self) -> List[DownloadRequest]:
        ok, data = self.client.get("/api/media/download-requests/pending")
        if not ok:
            return []
        return [DownloadRequest.from_dict(r) for r in unwrap_list(data, "requests")]

    # -- calls -------------------------------------------------------------

    def initiate_call(self, recipient_id: str, call_type: str = CALL_TYPE_AUDIO,
                      offer: Any = "") -> Result:
        """Ring someone (``POST /api/calls/initiate``).

        The server only accepts ``audio`` or ``video`` and creates a ``ringing``
        record that the peer sees as an ``incomingCall`` event.  ``offer`` is
        the WebRTC SDP offer produced by :mod:`freetime.call_media`; the server
        relays it to the peer untouched so it can build an answer.
        """
        if call_type not in (CALL_TYPE_AUDIO, CALL_TYPE_VIDEO):
            return False, {"error": 'callType must be "audio" or "video"'}
        payload: Dict[str, Any] = {
            "recipientId": recipient_id,
            "callType": call_type,
        }
        if offer:
            payload["offer"] = offer
        return self.client.post("/api/calls/initiate", payload)

    def answer_call(self, call_id: str, answer: Any = None) -> Result:
        return self.client.post(f"/api/calls/{call_id}/answer", {"answer": answer})

    def reject_call(self, call_id: str, reason: str = "") -> Result:
        return self.client.post(f"/api/calls/{call_id}/reject", {"reason": reason})

    def end_call(self, call_id: str) -> Result:
        return self.client.post(f"/api/calls/{call_id}/end", {})

    def send_ice_candidate(self, call_id: str, recipient_id: str, candidate: Any) -> Result:
        """Relay one trickled ICE candidate to the other participant."""
        return self.client.post(
            f"/api/calls/{call_id}/ice-candidate",
            {"to": recipient_id, "candidate": candidate},
        )

    def call_state(self, call_id: str) -> Result:
        return self.client.get(f"/api/calls/{call_id}")

    def pending_incoming_calls(self) -> List[CallSession]:
        """Calls ringing right now that we have not answered.

        The socket delivers ``incomingCall`` live, but if this client was
        reconnecting when it arrived the event is gone. The server keeps
        ringing calls for 60s, so polling this is what stops a missed event
        from silently dropping a call.
        """
        ok, data = self.client.get("/api/calls/pending/incoming")
        if not ok:
            return []
        return [CallSession.from_incoming(c) for c in unwrap_list(data, "pendingCalls")]

    def missed_calls(self) -> List[CallSession]:
        ok, data = self.client.get("/api/calls/missed")
        if not ok:
            return []
        sessions = [CallSession.from_dict(c) for c in unwrap_list(data, "missedCalls")]
        for session in sessions:
            session.status = CALL_MISSED
        return sessions

    def mark_missed_call_read(self, call_id: str) -> Result:
        return self.client.post(f"/api/calls/missed/{call_id}/read", {})

    def call_history(self, limit: int = 50) -> List[CallSession]:
        ok, data = self.client.get("/api/calls/history", params={"limit": limit})
        if not ok:
            return []
        return [CallSession.from_dict(c) for c in unwrap_list(data, "calls")]

    # ======================================================================
    # Friends
    # ======================================================================

    def get_friends(self, not_in_group: str = "") -> Result:
        params = {"notInGroup": not_in_group} if not_in_group else None
        return self.client.get("/api/friends", params=params)

    def friends(self) -> List[User]:
        ok, data = self.get_friends()
        if not ok:
            return []
        return [User.from_dict(f) for f in unwrap_list(data, "friends", "users")]

    def send_friend_request(self, username: str) -> Result:
        handle = username.strip().lstrip("@")
        ok, data = self.client.post("/api/friends/request/username", {"username": handle})
        if not ok:
            ok, data = self.client.post("/api/friends/request", {"username": handle})
        return ok, data

    def friend_requests(self) -> List[FriendRequest]:
        ok, data = self.client.get("/api/friends/requests/pending")
        if not ok:
            return []
        requests: List[FriendRequest] = []
        for item in unwrap_list(data, "requests"):
            parsed = FriendRequest.from_dict(item, "incoming")
            direction = str(pick(item, "direction", default="") or "").lower()
            parsed.direction = direction if direction in {"incoming", "outgoing"} else "incoming"
            requests.append(parsed)
        return requests

    def incoming_requests(self) -> List[FriendRequest]:
        ok, data = self.client.get("/api/friends/requests/incoming/pending")
        if not ok:
            return []
        return [FriendRequest.from_dict(r, "incoming") for r in unwrap_list(data, "requests")]

    def outgoing_requests(self) -> List[FriendRequest]:
        ok, data = self.client.get("/api/friends/requests/outgoing/pending")
        if not ok:
            return []
        return [FriendRequest.from_dict(r, "outgoing") for r in unwrap_list(data, "requests")]

    def accept_friend_request(self, sender_id: str) -> Result:
        return self.client.post(f"/api/friends/requests/{sender_id}/accept", {})

    def reject_friend_request(self, request_id: str, sender_id: str = "") -> Result:
        """Decline an *incoming* request.

        The server resolves the identifier itself: an outgoing request is
        cancelled by request id, an incoming one is declined by sender id.
        We try the sender id first and fall back to the request id, so either
        identifier works regardless of which server build is deployed.
        """
        attempts: List[Tuple[str, str]] = []
        if sender_id:
            attempts.append((sender_id, ""))
        if request_id and request_id != sender_id:
            attempts.append((request_id, ""))
        if not attempts:
            return False, {"error": "This request is missing an identifier"}
        last: Dict[str, Any] = {"error": "Decline failed"}
        for identifier, _ in attempts:
            ok, data = self.client.delete(f"/api/friends/requests/{identifier}")
            if ok:
                return ok, data
            last = data if isinstance(data, dict) else {"error": str(data)}
        return False, last

    def cancel_friend_request(self, request_id: str) -> Result:
        """Withdraw an *outgoing* request (sender-only, keyed by request id)."""
        return self.client.delete(f"/api/friends/requests/{request_id}")

    def remove_friend(self, friend_id: str) -> Result:
        return self.client.delete(f"/api/friends/{friend_id}")

    # ======================================================================
    # Groups
    # ======================================================================

    def get_groups(self) -> List[Group]:
        ok, data = self.client.get("/api/groups")
        if not ok:
            return []
        return [Group.from_dict(g) for g in unwrap_list(data, "groups")]

    def get_group(self, group_id: str) -> Result:
        return self.client.get(f"/api/groups/{group_id}")

    def create_group(
        self,
        name: str,
        description: str = "",
        is_private: bool = True,
        members: Optional[List[str]] = None,
    ) -> Result:
        """Create a group. The defaults are a private group you are alone in."""
        return self.client.post(
            "/api/groups",
            {
                "name": name.strip(),
                "description": description,
                "isPrivate": is_private,
                "members": members or [],
            },
        )

    def update_group(self, group_id: str, **fields: Any) -> Result:
        return self.client.put(f"/api/groups/{group_id}", {k: v for k, v in fields.items() if v is not None})

    def delete_group(self, group_id: str) -> Result:
        return self.client.delete(f"/api/groups/{group_id}")

    def get_group_members(self, group_id: str) -> List[GroupMember]:
        ok, data = self.client.get(f"/api/groups/{group_id}/members")
        if not ok:
            return []
        return [GroupMember.from_any(m) for m in unwrap_list(data, "members")]

    def add_group_member(self, group_id: str, user_id: str) -> Result:
        """There is no POST .../members; adding someone is an invite.

        ``POST /api/groups/:groupId/invite`` takes a ``userIds`` array, creates a
        pending ``groupInvitations`` record, and the invitee accepts it.
        """
        if not user_id:
            return False, {"error": "No user selected"}
        return self.client.post(f"/api/groups/{group_id}/invite", {"userIds": [user_id]})

    def remove_group_member(self, group_id: str, user_id: str) -> Result:
        return self.client.delete(f"/api/groups/{group_id}/members/{user_id}")

    def promote_member(self, group_id: str, user_id: str) -> Result:
        return self.client.put(f"/api/groups/{group_id}/admins/{user_id}", {})

    def demote_member(self, group_id: str, user_id: str) -> Result:
        return self.client.delete(f"/api/groups/{group_id}/admins/{user_id}")

    def leave_group(self, group_id: str) -> Result:
        # The cached profile may not be loaded yet (or may have been cleared),
        # and an empty userId would ask the server to remove nobody. The token
        # is the authority on who is signed in, so fall back to the store, then
        # refuse outright rather than sending a blank.
        user_id = config.current_user_id()
        if not user_id:
            from .state import store  # local import: state imports this module

            user_id = store.user.user_id if store.user else ""
        if not user_id:
            return False, {"error": "Not signed in"}
        return self.client.post(
            f"/api/groups/{group_id}/leave", {"groupId": group_id, "userId": user_id}
        )

    def invite_to_group(self, group_id: str, user_id: str = "", user_ids: List[str] = "") -> Result:
        if user_ids:
            return self.client.post(f"/api/groups/{group_id}/invite", {"userIds": user_ids})
        return self.client.post(f"/api/groups/{group_id}/invite", {"userId": user_id})

    def generate_invite_code(self, group_id: str, expires_in_hours: int = 24) -> Result:
        """Generate a one-time join code; the admin picks the expiry.

        ``0`` mints a code that never expires (Discord "never"); positive
        hours are capped by the server at 90 days. Default stays 24 h.
        """
        return self.client.post(
            f"/api/groups/{group_id}/invite-code",
            {"expiresInHours": int(expires_in_hours)},
        )

    def revoke_invite_code(self, group_id: str) -> Result:
        return self.client.delete(f"/api/groups/{group_id}/invite-code")

    def generate_invite_link(self, group_id: str, expires_in_ms: int = 3_600_000) -> Result:
        return self.client.post(f"/api/groups/{group_id}/invite-link", {"expiresIn": expires_in_ms})

    def preview_invite(self, code: str) -> Result:
        return self.client.post(f"/api/groups/preview/{code}", {})

    def join_group(self, code: str) -> Result:
        # The only code-based join is POST /api/groups/join/:code; the sibling
        # /api/groups/:groupId/join-by-invite needs a group id, not a code.
        return self.client.post(f"/api/groups/join/{code.strip()}", {})

    # -- rooms (formerly channels) -----------------------------------------
    # Broadcast rooms: anyone may subscribe, admins post and moderate.
    # New servers expose /api/rooms; _room_call falls back to the legacy
    # /api/channels routes when the new ones answer with HTTP 404.

    def _room_call(self, method: str, path: str, **kw: Any) -> Result:
        """Call a room route, retrying the legacy channel route on 404."""
        room_path = _room_path(path)
        result = self.client.request(method, room_path, **kw)
        if _is_not_found(result):
            log.debug("room route %s unavailable; trying %s", room_path, path)
            result = self.client.request(method, path, **kw)
        return result

    def get_rooms(self, query: str = "") -> Result:
        params = {"query": query} if query else None
        return self._room_call("GET", "/api/channels", params=params)

    def get_featured_rooms(self) -> Result:
        return self._room_call("GET", "/api/channels/featured")

    def create_room(
        self, name: str, description: str = "", is_public: bool = True
    ) -> Result:
        title = name.strip()
        return self._room_call(
            "POST",
            "/api/channels",
            json_body={
                "name": title,
                # Both spellings keep legacy servers and callers happy.
                "roomName": title,
                "channelName": title,
                "description": description,
                "isPublic": is_public,
            },
        )

    def subscribe_room(self, room_id: str) -> Result:
        return self._room_call(
            "POST",
            f"/api/channels/{room_id}/subscribe",
            json_body={"roomId": room_id, "channelId": room_id},
        )

    def unsubscribe_room(self, room_id: str) -> Result:
        return self._room_call(
            "POST",
            f"/api/channels/{room_id}/unsubscribe",
            json_body={"roomId": room_id, "channelId": room_id},
        )

    def get_room(self, room_id: str) -> Result:
        return self._room_call("GET", f"/api/channels/{room_id}")

    def get_room_members(self, room_id: str) -> Result:
        return self._room_call("GET", f"/api/channels/{room_id}/members")

    def promote_room_member(self, room_id: str, user_id: str) -> Result:
        return self._room_call(
            "POST",
            f"/api/channels/{room_id}/members/{user_id}/promote",
            json_body={"roomId": room_id, "channelId": room_id},
        )

    def demote_room_member(self, room_id: str, user_id: str) -> Result:
        return self._room_call(
            "POST",
            f"/api/channels/{room_id}/members/{user_id}/demote",
            json_body={"roomId": room_id, "channelId": room_id},
        )

    def get_room_messages(self, room_id: str, limit: int = 100) -> Result:
        return self._room_call(
            "GET", f"/api/channels/{room_id}/messages", params={"limit": limit}
        )

    def send_room_message(
        self,
        room_id: str,
        content: str,
        media_share_mode: str = "",
        media_id: str = "",
        media_type: str = "",
        media_name: str = "",
        media_size: int = 0,
        encrypted: bool = False,
        encryption_key: str = "",
    ) -> Result:
        # Rooms have no reply-to or per-recipient routing: everyone in the
        # room sees it, so the body is just the content plus media metadata.
        body: Dict[str, Any] = {
            "content": content,
            # Send both spellings: old servers/clients still read channelId.
            "roomId": room_id,
            "channelId": room_id,
        }
        if media_share_mode:
            body["mediaShareMode"] = media_share_mode
        if media_id:
            body["mediaId"] = media_id
        if media_type:
            body["mediaType"] = media_type
        if media_name:
            body["mediaName"] = media_name
        if media_size:
            body["mediaSize"] = media_size
        if encrypted:
            body["encrypted"] = True
        if encryption_key:
            body["encryptionKey"] = encryption_key
        return self._room_call(
            "POST", f"/api/channels/{room_id}/messages", json_body=body
        )

    def delete_room_message(self, room_id: str, message_id: str) -> Result:
        return self._room_call(
            "DELETE", f"/api/channels/{room_id}/messages/{message_id}"
        )

    def can_send_room_message(self, room_id: str) -> Result:
        """Whether the signed-in user may post here (rooms can mute members)."""
        return self._room_call(
            "GET", f"/api/channels/{room_id}/permissions/message"
        )

    # -- deprecated channel aliases ----------------------------------------
    # Old callers keep working; each wrapper delegates to the Room API, so a
    # modern /api/rooms server is used whenever one is available.

    def get_channels(self, query: str = "") -> Result:
        """Deprecated: use :meth:`get_rooms`."""
        return self.get_rooms(query)

    def get_featured_channels(self) -> Result:
        """Deprecated: use :meth:`get_featured_rooms`."""
        return self.get_featured_rooms()

    def create_channel(
        self, name: str, description: str = "", is_public: bool = True
    ) -> Result:
        """Deprecated: use :meth:`create_room`."""
        return self.create_room(name, description, is_public)

    def subscribe_channel(self, channel_id: str) -> Result:
        """Deprecated: use :meth:`subscribe_room`."""
        return self.subscribe_room(channel_id)

    def unsubscribe_channel(self, channel_id: str) -> Result:
        """Deprecated: use :meth:`unsubscribe_room`."""
        return self.unsubscribe_room(channel_id)

    def get_channel(self, channel_id: str) -> Result:
        """Deprecated: use :meth:`get_room`."""
        return self.get_room(channel_id)

    def get_channel_members(self, channel_id: str) -> Result:
        """Deprecated: use :meth:`get_room_members`."""
        return self.get_room_members(channel_id)

    def promote_channel_member(self, channel_id: str, user_id: str) -> Result:
        """Deprecated: use :meth:`promote_room_member`."""
        return self.promote_room_member(channel_id, user_id)

    def demote_channel_member(self, channel_id: str, user_id: str) -> Result:
        """Deprecated: use :meth:`demote_room_member`."""
        return self.demote_room_member(channel_id, user_id)

    def get_channel_messages(self, channel_id: str, limit: int = 100) -> Result:
        """Deprecated: use :meth:`get_room_messages`."""
        return self.get_room_messages(channel_id, limit)

    def send_channel_message(
        self,
        channel_id: str,
        content: str,
        media_share_mode: str = "",
        media_id: str = "",
        media_type: str = "",
        media_name: str = "",
        media_size: int = 0,
        encrypted: bool = False,
        encryption_key: str = "",
    ) -> Result:
        """Deprecated: use :meth:`send_room_message`."""
        return self.send_room_message(
            channel_id,
            content,
            media_share_mode,
            media_id,
            media_type,
            media_name,
            media_size,
            encrypted,
            encryption_key,
        )

    def delete_channel_message(self, channel_id: str, message_id: str) -> Result:
        """Deprecated: use :meth:`delete_room_message`."""
        return self.delete_room_message(channel_id, message_id)

    def can_send_channel_message(self, channel_id: str) -> Result:
        """Deprecated: use :meth:`can_send_room_message`."""
        return self.can_send_room_message(channel_id)

    # -- group votes --------------------------------------------------------
    # Groups are governed by member votes: deleting a group or clearing its
    # history needs more than half the membership to agree.
    def active_group_votes(self, group_id: str) -> Result:
        """Every open vote (deletion or clear-history) with the caller's status."""
        return self.client.get(f"/api/groups/{group_id}/votes/active")

    def group_vote_results(self, group_id: str, vote_id: str) -> Result:
        return self.client.get(f"/api/groups/{group_id}/votes/{vote_id}/results")

    def initiate_deletion_vote(self, group_id: str) -> Result:
        """Call a deletion vote. Anyone who can delete the group may call one."""
        return self.client.post(f"/api/groups/{group_id}/deletion-vote/initiate", {})

    def cast_group_vote(
        self, group_id: str, vote_id: str, approve: bool
    ) -> Result:
        """Vote on a deletion vote: ``approve`` is a yes for deletion."""
        return self.client.post(
            f"/api/groups/{group_id}/deletion-vote/{vote_id}/vote",
            {"vote": bool(approve)},
        )

    def initiate_clear_history_vote(self, group_id: str) -> Result:
        return self.client.post(f"/api/groups/{group_id}/clear-history-vote", {})

    def cast_clear_history_vote(
        self, group_id: str, vote_id: str, approve: bool
    ) -> Result:
        return self.client.post(
            f"/api/groups/{group_id}/clear-history-vote/{vote_id}/vote",
            {"vote": bool(approve)},
        )

    def group_invitations(self) -> List[Dict[str, Any]]:
        ok, data = self.client.get("/api/group-invitations")
        return unwrap_list(data, "invitations") if ok else []

    def accept_group_invitation(self, invite_id: str) -> Result:
        return self.client.post(f"/api/group-invitations/{invite_id}/accept", {})

    def decline_group_invitation(self, invite_id: str) -> Result:
        return self.client.post(f"/api/group-invitations/{invite_id}/decline", {})

    def upload_group_picture(self, group_id: str, file_path: str) -> Result:
        return self.client.upload(
            f"/api/groups/{group_id}/picture", file_path, field="picture", timeout=180
        )

    def delete_group_picture(self, group_id: str) -> Result:
        return self.client.delete(f"/api/groups/{group_id}/picture")

    def active_votes(self, group_id: str) -> List[Vote]:
        ok, data = self.client.get(f"/api/groups/{group_id}/votes/active")
        if not ok:
            return []
        return [Vote.from_dict(v) for v in unwrap_list(data, "votes")]

    def initiate_clear_history_vote(self, group_id: str) -> Result:
        return self.client.post(f"/api/groups/{group_id}/clear-history-vote", {})

    def cast_clear_history_vote(self, group_id: str, vote_id: str, yes: bool) -> Result:
        return self.client.post(
            f"/api/groups/{group_id}/clear-history-vote/{vote_id}/vote", {"vote": "yes" if yes else "no"}
        )

    def initiate_deletion_vote(self, group_id: str) -> Result:
        return self.client.post(f"/api/groups/{group_id}/deletion-vote/initiate", {})

    def cast_deletion_vote(self, group_id: str, vote_id: str, approve: bool) -> Result:
        return self.client.post(
            f"/api/groups/{group_id}/deletion-vote/{vote_id}/vote", {"approve": approve}
        )


# Shared singleton - the UI imports this.
api = ApiService()
