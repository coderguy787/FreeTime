"""Persistent local favourites for stickers received from other users.

WhatsApp keeps a sticker you tap in a local favourites tray so it can be reused
without hunting through the sender's pack.  FreeTime does the same here: the
index and the image bytes live under ``~/.freetime/saved_stickers`` (never in
the media cache, which is cleared on startup).

The index is a small JSON list.  It is deliberately independent of the server:
saving somebody else's sticker does not copy their upload into our account, it
only pins a local reference and a cached copy on this device.
"""

from __future__ import annotations

import json
import os
import re
import threading
import time
from typing import Any, Dict, List, Optional

from . import config

INDEX_FILE = config.SAVED_STICKERS_FILE
STICKER_DIR = config.SAVED_STICKERS_DIR

_LOCK = threading.RLock()
_SAFE_ID = re.compile(r"[^A-Za-z0-9_.-]+")
_EXTENSIONS = (".webp", ".png", ".gif", ".jpg", ".jpeg")
_MAX_SAVED = 500


def _safe_id(sticker_id: str) -> str:
    cleaned = _SAFE_ID.sub("_", str(sticker_id or "").strip()).strip("._")
    return (cleaned or "sticker")[:120]


def _text(value: Any, default: str = "") -> str:
    return str(value if value is not None else default)


def _normalise(row: Dict[str, Any]) -> Dict[str, str]:
    sticker_id = _text(
        row.get("id") or row.get("stickerId") or row.get("sticker_id") or row.get("_id")
    ).strip()
    keywords = row.get("keywords")
    if isinstance(keywords, list):
        keywords_text = ", ".join(str(item) for item in keywords if item)
    else:
        keywords_text = _text(keywords)
    return {
        "id": sticker_id,
        "packId": _text(row.get("packId") or row.get("pack_id")),
        "emoji": _text(row.get("emoji")),
        "keywords": keywords_text,
        "url": _text(row.get("url")),
        "mimeType": _text(row.get("mimeType") or row.get("mime_type")),
        "savedAt": _text(row.get("savedAt") or int(time.time())),
    }


def _ensure_dirs() -> None:
    os.makedirs(STICKER_DIR, exist_ok=True)


def _write_index(rows: List[Dict[str, str]]) -> None:
    _ensure_dirs()
    tmp = INDEX_FILE + ".tmp"
    with open(tmp, "w", encoding="utf-8") as handle:
        json.dump(rows[:_MAX_SAVED], handle, indent=2, ensure_ascii=False)
    os.replace(tmp, INDEX_FILE)


def load() -> List[Dict[str, str]]:
    """Return saved sticker rows, newest first."""
    with _LOCK:
        try:
            with open(INDEX_FILE, "r", encoding="utf-8") as handle:
                values = json.load(handle)
        except (OSError, ValueError):
            return []
        if not isinstance(values, list):
            return []
        rows: List[Dict[str, str]] = []
        seen = set()
        for value in values:
            if not isinstance(value, dict):
                continue
            row = _normalise(value)
            if not row["id"] or row["id"] in seen:
                continue
            seen.add(row["id"])
            rows.append(row)
        return rows[:_MAX_SAVED]


def is_saved(sticker_id: str) -> bool:
    if not sticker_id:
        return False
    return any(row["id"] == sticker_id for row in load())


def path(sticker_id: str) -> str:
    """Local file for a saved sticker, or ``""`` when it was never cached."""
    if not sticker_id:
        return ""
    base = os.path.join(STICKER_DIR, _safe_id(sticker_id))
    for ext in _EXTENSIONS:
        candidate = base + ext
        if os.path.isfile(candidate) and os.path.getsize(candidate) > 0:
            return candidate
    return ""


def extension_for(mime_type: str = "", magic: bytes = b"") -> str:
    if magic[:6] in (b"GIF87a", b"GIF89a") or "gif" in mime_type.lower():
        return ".gif"
    if "webp" in mime_type.lower():
        return ".webp"
    if "jpeg" in mime_type.lower() or "jpg" in mime_type.lower():
        return ".jpg"
    if "png" in mime_type.lower():
        return ".png"
    return ".png"


def save(row: Dict[str, Any], data: Optional[bytes] = None) -> List[Dict[str, str]]:
    """Pin a sticker locally, optionally storing its bytes for offline reuse."""
    sticker = _normalise(row)
    if not sticker["id"]:
        return load()
    with _LOCK:
        rows = [item for item in load() if item["id"] != sticker["id"]]
        rows.insert(0, sticker)
        _write_index(rows)
        if data:
            _ensure_dirs()
            base = os.path.join(STICKER_DIR, _safe_id(sticker["id"]))
            ext = extension_for(sticker.get("mimeType", ""), bytes(data)[:6])
            final_path = base + ext
            tmp = final_path + ".tmp"
            with open(tmp, "wb") as handle:
                handle.write(data)
            os.replace(tmp, final_path)
            for old_ext in _EXTENSIONS:
                old_path = base + old_ext
                if old_path != final_path and os.path.exists(old_path):
                    try:
                        os.remove(old_path)
                    except OSError:
                        pass
        return rows


def remove(sticker_id: str) -> List[Dict[str, str]]:
    """Unpin a sticker from favourites without deleting the server's copy."""
    with _LOCK:
        rows = [row for row in load() if row["id"] != sticker_id]
        _write_index(rows)
        base = os.path.join(STICKER_DIR, _safe_id(sticker_id))
        for ext in _EXTENSIONS:
            candidate = base + ext
            if os.path.exists(candidate):
                try:
                    os.remove(candidate)
                except OSError:
                    pass
        return rows
