"""Image loading/caching for avatars, banners and chat attachments."""

from __future__ import annotations

import hashlib
import io
import os
import threading
from typing import Optional
from urllib.parse import parse_qs, urlencode, urlparse, urlunparse

import requests
from PIL import Image, ImageDraw, ImageOps

from .. import config
_ASSETS = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))), "assets")
_MASCOT_PATH = os.path.join(_ASSETS, "freetime_mascot.png")
_MASCOT_TIPS_PATH = os.path.join(_ASSETS, "freetime_mascot_tips.png")

_LOCK = threading.Condition()
_MEM: dict[str, Image.Image] = {}
_INFLIGHT: set[str] = set()
_LOGO_SRC: Optional[Image.Image] = None
_MASCOT_SRC: Optional[Image.Image] = None
_MASCOT_TIPS_SRC: Optional[Image.Image] = None
_SESSION = requests.Session()
_SESSION.headers["User-Agent"] = "FreeTime/1.0 (Linux)"


def resolve_url(url: str) -> str:
    """Turn a server-relative media path into an absolute URL.

    The master server stores and returns paths such as
    ``/api/users/<id>/profile-image/<imageId>`` and
    ``/api/groups/<id>/picture``.  Passing those straight to ``requests``
    raises ``MissingSchema``, which is why every avatar, group picture and
    profile banner silently fell back to a monogram.  Android resolves the
    same values with ``resolveAvatarUrl`` before handing them to its image
    loader; this is the desktop equivalent.
    """
    value = str(url or "").strip()
    if not value or value.lower() in {"null", "undefined", "none"}:
        return ""
    if value.startswith("data:"):
        return value
    base = config.get_api_url().rstrip("/")
    url = value if value.startswith(("http://", "https://")) else f"{base}/{value.lstrip('/')}"

    # Image tags cannot send an Authorization header. Pass the session token
    # to our own media endpoints so the server can apply avatar/banner privacy.
    token = config.get_any_token()
    if not token:
        return url
    try:
        parsed = urlparse(url)
        origin = urlparse(base)
        if parsed.netloc != origin.netloc or "token" in parse_qs(parsed.query):
            return url
        query = parse_qs(parsed.query)
        query["token"] = [token]
        return urlunparse(parsed._replace(query=urlencode(query, doseq=True)))
    except Exception:
        return url


def _cache_path(url: str) -> str:
    digest = hashlib.sha256(url.encode("utf-8")).hexdigest()[:24]
    return os.path.join(config.AVATAR_DIR, digest + ".img")


def load_remote(url: str, timeout: int = 20) -> Optional[Image.Image]:
    """Download and decode an image URL, with a memory + disk cache.

    Several chat rows can ask for the same avatar during one paint. The
    in-flight set makes the followers wait for the first download instead of
    opening duplicate connections to the same image.
    """
    url = resolve_url(url)
    if not url:
        return None
    with _LOCK:
        if url in _MEM:
            return _MEM[url]
        if url in _INFLIGHT:
            _LOCK.wait_for(lambda: url not in _INFLIGHT, timeout=timeout + 2)
            return _MEM.get(url)
        _INFLIGHT.add(url)
    try:
        path = _cache_path(url)
        try:
            if os.path.exists(path) and os.path.getsize(path) > 0:
                with Image.open(path) as cached:
                    image = cached.convert("RGBA")
                with _LOCK:
                    _MEM[url] = image
                return image
        except Exception:
            pass
        try:
            response = _SESSION.get(url, timeout=timeout, verify=not config.allow_self_signed())
            if response.status_code >= 400:
                return None
            image = Image.open(io.BytesIO(response.content)).convert("RGBA")
            try:
                os.makedirs(config.AVATAR_DIR, exist_ok=True)
                image.save(path)
            except Exception:
                pass
            with _LOCK:
                _MEM[url] = image
            return image
        except Exception:
            return None
    finally:
        with _LOCK:
            _INFLIGHT.discard(url)
            _LOCK.notify_all()


def logo_thumb(path: str, size: int) -> Image.Image:
    """Decode the 1024px brand PNG once and return a resized copy."""
    global _LOGO_SRC
    with _LOCK:
        if _LOGO_SRC is None:
            with Image.open(path) as source:
                _LOGO_SRC = source.convert("RGBA")
        source = _LOGO_SRC
    image = source.copy()
    image.thumbnail((size, size), Image.LANCZOS)
    return image


def mascot_thumb(size=(110, 165)) -> Optional[Image.Image]:
    """Return a resized FreeTime mascot for empty-state panels."""
    global _MASCOT_SRC
    try:
        with _LOCK:
            if _MASCOT_SRC is None:
                with Image.open(_MASCOT_PATH) as source:
                    _MASCOT_SRC = source.convert("RGBA")
            source = _MASCOT_SRC
        image = source.copy()
        image.thumbnail(size, Image.LANCZOS)
        return image
    except Exception:
        return None


def mascot_tips_thumb(size=(110, 165)) -> Optional[Image.Image]:
    """Return a resized FreeTime mascot for group-chat tips/empty states."""
    global _MASCOT_TIPS_SRC
    try:
        with _LOCK:
            if _MASCOT_TIPS_SRC is None:
                with Image.open(_MASCOT_TIPS_PATH) as source:
                    _MASCOT_TIPS_SRC = source.convert("RGBA")
            source = _MASCOT_TIPS_SRC
        image = source.copy()
        image.thumbnail(size, Image.LANCZOS)
        return image
    except Exception:
        return None


def rounded(image: Image.Image, size: int, radius: Optional[int] = None) -> Image.Image:
    """Square crop + circular/rounded mask, so avatars are not stretched."""
    image = ImageOps.fit(image.convert("RGBA"), (size, size), Image.LANCZOS)
    radius = size // 2 if radius is None else radius
    mask = Image.new("L", (size, size), 0)
    draw = ImageDraw.Draw(mask)
    draw.rounded_rectangle((0, 0, size, size), radius=radius, fill=255)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(image, (0, 0), mask)
    return out


def cover(image: Image.Image, width: int, height: int) -> Image.Image:
    """Scale-to-cover crop, used for the profile banner."""
    return ImageOps.fit(image.convert("RGBA"), (width, height), Image.LANCZOS)


def open_local(path: str) -> Optional[Image.Image]:
    try:
        with Image.open(path) as img:
            return img.convert("RGBA")
    except Exception:
        return None


def clear_memory_cache() -> None:
    with _LOCK:
        _MEM.clear()
