"""Fetching attachments off the server and putting them on local disk.

Shared by the conversation download action and by inline image previews, so
both go through exactly the same download, decrypt and cache rules.

Protected media is AES-256-CBC. Android writes the key into the marker as
``[Media: id|key] name`` so the recipient can decrypt after approval, and the
server also returns it in the ``X-Encryption-Key`` response header. Public
media has no key and is stored unencrypted by the server.
"""

from __future__ import annotations

import os
import re
import shutil
import threading
from typing import Tuple

from . import config, media_crypto
from .api import api
from .logging_setup import get_logger

log = get_logger(__name__)

MEDIA_DIR = os.path.join(config.DATA_DIR, "media")

# The key-inline marker. Android writes this for protected media and the
# download response also carries the same key in ``X-Encryption-Key``.
_KEY_RE = re.compile(r"\[Media:[^|\]]*\|([^\]]+)\]")

_LOCK = threading.RLock()

# Verdict per media id: "renderable" when the server handed us bytes we can
# show, "blocked" when it refused. The message body never says which sharing
# mode a file used - Android writes a bare ``[Media: id] name`` marker and the
# server stores the mode on the media record, not on the message - so the only
# authority is the download response itself. Memoised so scrolling a long
# history probes each file once instead of once per repaint.
_MODE_LOCK = threading.RLock()
_MODE_CACHE: dict = {}


def cached_verdict(media_id: str) -> str:
    with _MODE_LOCK:
        return _MODE_CACHE.get(media_id, "")


def remember_verdict(media_id: str, verdict: str) -> None:
    with _MODE_LOCK:
        _MODE_CACHE[media_id] = verdict


def clear_verdicts() -> None:
    with _MODE_LOCK:
        _MODE_CACHE.clear()


def clear_cache() -> None:
    """Remove every cached media file so stale/encrypted blobs are re-fetched.

    Called on startup so that files cached by older builds (which may have
    stored encrypted bytes without a key) do not block image display forever.
    """
    try:
        if os.path.isdir(MEDIA_DIR):
            for name in os.listdir(MEDIA_DIR):
                try:
                    os.remove(os.path.join(MEDIA_DIR, name))
                except OSError:
                    pass
    except OSError:
        pass
    clear_verdicts()


def key_from_content(content: str) -> str:
    """Pull a key out of a legacy ``[Media: id|key] name`` marker, if present."""
    match = _KEY_RE.search(content or "")
    return match.group(1).strip() if match else ""


def cache_path(media_id: str, file_name: str = "") -> str:
    """Where a decrypted copy of ``media_id`` lives on this machine."""
    safe = os.path.basename(file_name or media_id or "file")
    try:
        os.makedirs(MEDIA_DIR, exist_ok=True)
    except OSError as exc:
        log.warning("could not create media cache: %s", exc)
    return os.path.join(MEDIA_DIR, f"{media_id[:12]}_{safe}")


def cached_path(media_id: str, file_name: str = "") -> str:
    """Return the decrypted cache path if a usable copy already exists."""
    if not media_id:
        return ""
    target = cache_path(media_id, file_name)
    try:
        if os.path.exists(target) and os.path.getsize(target) > 0:
            return target
    except OSError:
        pass
    return ""


def fetch(
    media_id: str,
    file_name: str = "",
    *,
    inline_key: str = "",
    use_cache: bool = True,
) -> Tuple[bool, str, str]:
    """Download an attachment and leave a decrypted copy on disk.

    Returns ``(ok, path, error)``. On success ``path`` points at plaintext, so
    an image viewer can open it directly.

    A cached copy short-circuits the request, which is what keeps scrolling a
    chat that is full of images from re-downloading every one of them.
    """
    if not media_id:
        return False, "", "no media id"

    target = cache_path(media_id, file_name)
    if use_cache and os.path.exists(target) and os.path.getsize(target) > 0:
        return True, target, ""

    try:
        ok, meta = api.download_media(media_id, target)
    except Exception as exc:  # noqa: BLE001 - never let a worker kill the app
        log.warning("media download failed for %s: %s", media_id, exc)
        return False, "", str(exc)

    if not ok:
        status = 0
        if isinstance(meta, dict):
            try:
                status = int(meta.get("status_code") or 0)
            except (TypeError, ValueError):
                status = 0
        # Remove any partial/empty cached file so the next attempt re-downloads.
        try:
            if os.path.exists(target):
                os.remove(target)
        except OSError:
            pass
        return False, "", "forbidden" if status == 403 else "download failed"

    encrypted = str(meta.get("X-Encrypted", "")).lower() == "true"
    key = str(meta.get("X-Encryption-Key", "") or "") or inline_key
    if encrypted and key:
        try:
            with open(target, "rb") as handle:
                blob = handle.read()
            plain = media_crypto.decrypt_with_key_string(blob, key)
            with open(target, "wb") as handle:
                handle.write(plain)
        except media_crypto.MediaDecryptError as exc:
            try:
                if os.path.exists(target):
                    os.remove(target)
            except OSError:
                pass
            return False, "", f"could not decrypt: {exc}"
        except OSError as exc:
            try:
                if os.path.exists(target):
                    os.remove(target)
            except OSError:
                pass
            return False, "", str(exc)
    elif encrypted and not key:
        # Server flags the file as encrypted but sent no key. Some
        # deployments set X-Encrypted on every upload even for public media.
        # Return the raw bytes anyway so decode_image can try to render them;
        # if the data is truly encrypted it will fail to decode and surface an
        # error instead of silently dropping the image.
        log.warning("media %s flagged encrypted with no key; serving raw bytes", media_id)

    # Verify the cached file actually contains data before reporting success.
    try:
        if not os.path.exists(target) or os.path.getsize(target) == 0:
            return False, "", "downloaded file is empty"
    except OSError:
        return False, "", "downloaded file is empty"

    return True, target, ""


def export(path: str, file_name: str = "") -> str:
    """Copy a cached decrypted attachment into the user's Download folder.

    Public files are only written here when the user explicitly asks to
    download them; protected files land here automatically once the sender
    approves access. Returns the destination path.
    """
    if not path or not os.path.exists(path):
        raise FileNotFoundError(path or "missing attachment")
    os.makedirs(config.DOWNLOAD_DIR, exist_ok=True)
    base = os.path.basename(file_name or path) or "attachment"
    target = os.path.join(config.DOWNLOAD_DIR, base)
    stem, ext = os.path.splitext(base)
    counter = 1
    while os.path.exists(target):
        target = os.path.join(config.DOWNLOAD_DIR, f"{stem} ({counter}){ext}")
        counter += 1
    shutil.copy2(path, target)
    return target
