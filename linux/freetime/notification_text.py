"""WhatsApp-style notification previews for media and sticker messages.

Notification bodies must describe the payload instead of showing the raw
``[Media: ...]`` / ``[Sticker: ...]`` wire markers.  This helper is shared by
the private-message and group-message toast paths on every desktop platform.
"""

from __future__ import annotations

import re
from typing import Any

_MEDIA_MARKER = re.compile(r"\[(?:Public\s+|Protected\s+)?Media:\s*[^]]*\]\s*([^\[]*)")
_STICKER_MARKER = re.compile(r"\[Sticker:\s*[^]]*\]")


def media_label(message: Any) -> str:
    """Return ``'a video'``/``'an image'``/... or an empty string."""
    if getattr(message, "sticker_id", ""):
        return "a sticker"

    attachment = getattr(message, "attachment", None)
    if attachment is not None:
        mime = str(getattr(attachment, "mime_type", "") or "").lower()
        name = str(getattr(attachment, "file_name", "") or "").lower()
        if "gif" in mime or name.endswith(".gif"):
            return "a GIF"
        if mime.startswith("image/") or name.endswith((".jpg", ".jpeg", ".png", ".webp", ".bmp")):
            return "an image"
        if mime.startswith("video/") or name.endswith((".mp4", ".mov", ".mkv", ".avi", ".webm")):
            return "a video"
        if mime.startswith("audio/") or name.endswith((".mp3", ".wav", ".ogg", ".m4a")):
            return "a voice message"
        return "a file"

    content = str(getattr(message, "content", "") or "")
    if _STICKER_MARKER.search(content):
        return "a sticker"
    marker = _MEDIA_MARKER.search(content)
    if marker:
        name = marker.group(1).strip().lower()
        if name.endswith(".gif"):
            return "a GIF"
        if name.endswith((".jpg", ".jpeg", ".png", ".webp", ".bmp")):
            return "an image"
        if name.endswith((".mp4", ".mov", ".mkv", ".avi", ".webm")):
            return "a video"
        if name.endswith((".mp3", ".wav", ".ogg", ".m4a")):
            return "a voice message"
        return "a file"
    return ""


def notification_preview(message: Any, max_length: int = 60) -> str:
    """Text placed after the sender name in an incoming-message toast."""
    label = media_label(message)
    if label:
        return f"sent you {label}"
    content = _STICKER_MARKER.sub("", str(getattr(message, "content", "") or ""))
    content = _MEDIA_MARKER.sub("", content).strip()
    return content[:max_length]
