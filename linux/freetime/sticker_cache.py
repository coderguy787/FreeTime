"""Small shared cache for authenticated sticker bytes.

Sticker tiles and chat bubbles used to issue one authenticated HTTP GET per
sticker, and the same sticker was often fetched several times within seconds.
This module keeps a short-lived in-memory copy and collapses concurrent
requests for the same id into one network call. It never raises.
"""

from __future__ import annotations

import threading
import time
from typing import Dict, Set

from .api import api

_TTL = 300.0
_LOCK = threading.Condition()
_CACHE: Dict[str, bytes] = {}
_EXPIRES: Dict[str, float] = {}
_INFLIGHT: Set[str] = set()


def get_bytes(sticker_id: str) -> bytes:
    """Return sticker bytes, reusing a recent result when possible."""
    sid = str(sticker_id or "").strip()
    if not sid:
        return b""
    now = time.monotonic()
    with _LOCK:
        if sid in _CACHE and _EXPIRES.get(sid, 0.0) > now:
            return _CACHE[sid]
        if sid in _INFLIGHT:
            _LOCK.wait_for(lambda: sid not in _INFLIGHT, timeout=15)
            if sid in _CACHE and _EXPIRES.get(sid, 0.0) > time.monotonic():
                return _CACHE[sid]
            return b""
        _INFLIGHT.add(sid)
    try:
        data = api.get_sticker_bytes(sid)
    finally:
        with _LOCK:
            _INFLIGHT.discard(sid)
            _LOCK.notify_all()
    if not data:
        return b""
    payload = bytes(data)
    with _LOCK:
        if len(_CACHE) > 200:
            _CACHE.clear()
            _EXPIRES.clear()
        _CACHE[sid] = payload
        _EXPIRES[sid] = time.monotonic() + _TTL
    return payload


def invalidate(sticker_id: str) -> None:
    """Drop one cached sticker, e.g. after it is deleted."""
    sid = str(sticker_id or "").strip()
    if not sid:
        return
    with _LOCK:
        _CACHE.pop(sid, None)
        _EXPIRES.pop(sid, None)


def clear() -> None:
    """Drop cached bytes (used when the signed-in account changes)."""
    with _LOCK:
        _CACHE.clear()
        _EXPIRES.clear()
