"""Local-only hides for sticker packs and stickers.

Hiding never talks to the server: the pack/sticker stays in the account and is
still visible on other devices. This file just lets this device keep its own
sticker tray tidy. The saved-sticker favourites live in :mod:`saved_stickers`;
these overrides are a separate list so "unpin" and "hide" stay distinct.
"""

from __future__ import annotations

import json
import os
import threading
from typing import Any, Dict, List, Set

from . import config

INDEX_FILE = os.path.join(config.DATA_DIR, "hidden_stickers.json")

_LOCK = threading.RLock()


def _load() -> Dict[str, List[str]]:
    try:
        with open(INDEX_FILE, "r", encoding="utf-8") as handle:
            values = json.load(handle)
    except (OSError, ValueError):
        return {"packs": [], "stickers": []}
    if not isinstance(values, dict):
        return {"packs": [], "stickers": []}

    def ids(key: str) -> List[str]:
        raw = values.get(key)
        if not isinstance(raw, list):
            return []
        return list(dict.fromkeys(str(item).strip() for item in raw if str(item).strip()))

    return {"packs": ids("packs"), "stickers": ids("stickers")}


def _write(values: Dict[str, List[str]]) -> None:
    os.makedirs(config.DATA_DIR, exist_ok=True)
    temporary = INDEX_FILE + ".tmp"
    with open(temporary, "w", encoding="utf-8") as handle:
        json.dump(values, handle, indent=2, ensure_ascii=False)
    os.replace(temporary, INDEX_FILE)


def hidden_packs() -> List[str]:
    with _LOCK:
        return list(_load()["packs"])


def hidden_stickers() -> List[str]:
    with _LOCK:
        return list(_load()["stickers"])


def is_pack_hidden(pack_id: str) -> bool:
    return bool(pack_id) and str(pack_id) in hidden_packs()


def is_sticker_hidden(sticker_id: str) -> bool:
    return bool(sticker_id) and str(sticker_id) in hidden_stickers()


def hide_pack(pack_id: str) -> None:
    if not pack_id:
        return
    with _LOCK:
        values = _load()
        if str(pack_id) not in values["packs"]:
            values["packs"].append(str(pack_id))
            _write(values)


def hide_sticker(sticker_id: str) -> None:
    if not sticker_id:
        return
    with _LOCK:
        values = _load()
        if str(sticker_id) not in values["stickers"]:
            values["stickers"].append(str(sticker_id))
            _write(values)


def restore_pack(pack_id: str) -> None:
    with _LOCK:
        values = _load()
        values["packs"] = [item for item in values["packs"] if item != str(pack_id)]
        _write(values)


def restore_sticker(sticker_id: str) -> None:
    with _LOCK:
        values = _load()
        values["stickers"] = [item for item in values["stickers"] if item != str(sticker_id)]
        _write(values)


def clear_all() -> None:
    """Restore everything hidden on this device."""
    with _LOCK:
        _write({"packs": [], "stickers": []})
