"""Persistent configuration + credential storage for the FreeTime TUI.

Everything lives in ``~/.freetime/config.json``. The file is created with
sane defaults on first run, so the client is usable straight after install.
"""

from __future__ import annotations

import argparse
import json
import os
import stat
import threading
import time
from typing import Any, Dict

def _home() -> str:
    """``FREETIME_HOME`` relocates every file this client writes.

    Useful for keeping a separate profile per project, and it is what the test
    suite uses so a run never touches a real ``~/.freetime``.
    """
    override = os.environ.get("FREETIME_HOME", "").strip()
    return os.path.expanduser(override) if override else os.path.expanduser("~")


DATA_DIR = os.path.join(_home(), ".freetime")
CONFIG_FILE = os.path.join(DATA_DIR, "config.json")
CACHE_DIR = os.path.join(DATA_DIR, "cache")
AVATAR_DIR = os.path.join(DATA_DIR, "avatars")
DOWNLOAD_DIR = os.path.join(_home(), "FreeTime")
# Saved/favourite stickers must survive the media-cache purge on startup.
SAVED_STICKERS_DIR = os.path.join(DATA_DIR, "saved_stickers")
SAVED_STICKERS_FILE = os.path.join(DATA_DIR, "saved_stickers.json")

DEFAULTS: Dict[str, Any] = {
    # No api_base_url / socket_url here on purpose. The endpoint is fixed in
    # this module (see get_api_url) and must never be read from a file that
    # also holds the bearer token.
    #
    "user_data": {},              # cached profile of the signed-in user
    "last_username": "",          # prefilled on the login form after logout
    "remember_me": True,
    "allow_self_signed": True,    # the project ships self-signed certs
    "notif_sound": True,
    "show_avatars": True,
    # Deliberately not tied to show_avatars: turning off profile pictures
    # should not also blank every image in every chat.
    "show_media_previews": True,
    "avatar_size": 9,
    "compact_mode": False,
    # "auto" bypasses a VPN route only when it cannot reach the server at all;
    # "off" never bypasses; "on" always prefers the physical interface.
    "direct_connection": "auto",
}

# Written by earlier versions, which kept the server next to the token. Stripped
# on load so an old file cannot keep steering the client.
_RETIRED_KEYS = ("api_base_url", "socket_url")

# Secrets are held by the OS keyring (freetime.core.secrets). These stay out of
# the merged config entirely: a value of "" in the file must never win over a
# real token in the keyring, and a stale file must never be able to hand a token
# to something that asked for a setting. They are removed on both read and write
# once the keyring holds them, so the file ends up without them at all.
_SECRET_KEYS = ("jwt_token", "session_token", "two_factor_secret")

_LOCK = threading.RLock()


def ensure_dirs() -> None:
    for path in (DATA_DIR, CACHE_DIR, AVATAR_DIR, DOWNLOAD_DIR):
        os.makedirs(path, exist_ok=True)


def _read() -> Dict[str, Any]:
    ensure_dirs()
    try:
        with open(CONFIG_FILE, "r", encoding="utf-8") as fh:
            data = json.load(fh)
        if isinstance(data, dict):
            merged = dict(DEFAULTS)
            merged.update(data)
            # The retired server keys are dropped on the way in, so nothing in
            # this process can read a host out of the token file.
            for key in _RETIRED_KEYS:
                merged.pop(key, None)
            # Secrets are hidden from the merged view whenever the keyring
            # actually holds them, because then it is the real store and a stale
            # file value must not be able to shadow it. A secret still only in
            # the file stays readable, so an install whose keyring arrived late
            # keeps working. secrets.py reads the file directly regardless.
            for key in _SECRET_KEYS:
                if _secret_is_safe_to_drop(key):
                    merged.pop(key, None)
            return merged
    except (OSError, ValueError):
        pass
    return dict(DEFAULTS)


def _secret_is_safe_to_drop(name: str) -> bool:
    """True when the keyring holds ``name``, so the file copy is redundant.

    The check is for the keyring specifically, not "a value is readable": the
    read path falls back to the file, so a file-only token would answer yes to
    the looser question and get deleted by an unrelated save.

    This runs on every config write, so the answer is cached rather than asking
    the keyring each time - a D-Bus round trip inside the save path would stall
    the UI.
    """
    try:
        from . import secrets as secrets_mod

        return secrets_mod.in_keyring(name)
    except Exception:  # noqa: BLE001
        return False


def _write(data: Dict[str, Any]) -> None:
    ensure_dirs()
    for key in _RETIRED_KEYS:
        data.pop(key, None)
    # A secret is dropped from the file only once the keyring is known to hold
    # it. Merely having a keyring is not enough: on a machine where the keyring
    # was installed *after* the token was written, the token is still only in
    # the file, and an unrelated save would destroy the user's session.
    for key in _SECRET_KEYS:
        if _secret_is_safe_to_drop(key):
            data.pop(key, None)
    tmp = CONFIG_FILE + ".tmp"
    with open(tmp, "w", encoding="utf-8") as fh:
        json.dump(data, fh, indent=2)
    # 0600 - the file holds a bearer token.
    os.chmod(tmp, stat.S_IRUSR | stat.S_IWUSR)
    os.replace(tmp, CONFIG_FILE)


def load_config() -> Dict[str, Any]:
    with _LOCK:
        return _read()


def save_config(data: Dict[str, Any]) -> None:
    with _LOCK:
        _write(data)


def update_config(**kwargs: Any) -> Dict[str, Any]:
    with _LOCK:
        data = _read()
        data.update(kwargs)
        _write(data)
        return data


def get(key: str, default: Any = None) -> Any:
    with _LOCK:
        return _read().get(key, DEFAULTS.get(key, default))


def set_value(key: str, value: Any) -> None:
    update_config(**{key: value})


# --------------------------------------------------------------------------
# Convenience accessors
# --------------------------------------------------------------------------

# The desktop client is a hosted service: every build talks to the same
# production master server. The endpoint is deliberately not configurable from
# the command line, the environment, or a file on disk - there is no server
# field on the login screen either. Keeping it in one constant means a stale
# value in an old profile can never point the client (or its bearer token)
# somewhere else.
PRODUCTION_API_URL = "https://freetime.publicvm.com:8443"
DEFAULT_API_URL = PRODUCTION_API_URL


def get_api_url() -> str:
    """The one master server this client talks to."""
    return PRODUCTION_API_URL


def get_socket_url() -> str:
    """Socket.IO is served from the same origin as the REST API."""
    return PRODUCTION_API_URL


# The three values below are bearer/identity secrets. They are read through
# freetime.core.secrets, which keeps them in the OS keyring when one exists and
# only falls back to this file otherwise - see that module for why. Every
# accessor here keeps its old name and signature so callers are unaffected.
def get_token() -> str:
    from .secrets import TOKEN, get_secret

    return get_secret(TOKEN)


def save_token(token: str) -> None:
    from .secrets import TOKEN, set_secret

    set_secret(TOKEN, token)


def get_session_token() -> str:
    """The short-lived 2FA temp token, if a login is part-way through."""
    from .secrets import SESSION_TOKEN, get_secret

    return get_secret(SESSION_TOKEN)


def get_any_token() -> str:
    """The full session token if we have one, else the 2FA temp token.

    Endpoints gated on ``verifyToken`` (``/api/auth/reset-password``) only
    accept the full token, and ``GET /api/verify`` accepts either, so callers
    that run after ``verify-login-totp`` have already swapped the temp token out
    for a real one and need this fallback.
    """
    return get_token() or get_session_token()


def save_session_token(token: str) -> None:
    update_config(session_token_saved_at=time.time())
    from .secrets import SESSION_TOKEN, set_secret

    set_secret(SESSION_TOKEN, token)


def clear_tokens() -> None:
    from .secrets import SESSION_TOKEN, TOKEN, TWO_FACTOR_SECRET, clear_secret

    for name in (TOKEN, SESSION_TOKEN, TWO_FACTOR_SECRET):
        clear_secret(name)
    update_config(user_data={}, session_token_saved_at=0)


def has_token() -> bool:
    return bool(get_token())


def get_last_username() -> str:
    """The account name to prefill on the login form.

    Deliberately separate from ``user_data``: logging out clears the cached
    profile (including its username), but the next login should still start
    with the name typed rather than an empty box.
    """
    return str(get("last_username", "") or "")


def save_last_username(username: str) -> None:
    username = str(username or "").strip()
    if username:
        update_config(last_username=username)


def get_user_data() -> Dict[str, Any]:
    data = get("user_data", {})
    return data if isinstance(data, dict) else {}


def save_user_data(data: Dict[str, Any]) -> None:
    update_config(user_data=data or {})


def clear_user_data() -> None:
    update_config(user_data={})


def current_user_id() -> str:
    return str(get_user_data().get("userId") or get_user_data().get("_id") or "")


def set_two_factor_secret(secret: str) -> None:
    from .secrets import TWO_FACTOR_SECRET, set_secret

    set_secret(TWO_FACTOR_SECRET, secret)


def get_two_factor_secret() -> str:
    from .secrets import TWO_FACTOR_SECRET, get_secret

    return get_secret(TWO_FACTOR_SECRET)


def allow_self_signed() -> bool:
    """Whether to accept the project's self-signed certificates.

    ``FREETIME_ALLOW_SELF_SIGNED`` overrides the stored value because TLS trust
    is a deployment choice and there is no checkbox for it in the UI.
    """
    override = os.environ.get("FREETIME_ALLOW_SELF_SIGNED", "").strip().lower()
    if override in {"1", "true", "yes", "on"}:
        return True
    if override in {"0", "false", "no", "off"}:
        return False
    return bool(get("allow_self_signed", True))


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="freetime",
        description="FreeTime - Linux desktop client.",
    )
    parser.add_argument(
        "--doctor",
        action="store_true",
        help="check the endpoint, TLS, sign-in state and image support, then exit",
    )
    parser.add_argument(
        "--reset",
        action="store_true",
        help="clear saved tokens, then start at the splash screen",
    )
    parser.add_argument(
        "--log-level",
        default="WARNING",
        choices=["DEBUG", "INFO", "WARNING", "ERROR"],
        help="set the logging level",
    )
    parser.add_argument(
        "--log-file",
        metavar="PATH",
        help="append logs to a file instead of stderr",
    )
    return parser
