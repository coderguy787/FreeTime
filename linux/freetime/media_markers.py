"""Parse the FreeTime media markers out of message content.

The Android client encodes attachments inside the text body so that *every*
client sees them. The shapes that occur in the wild::

    [Media: <mediaId>] <filename>                  (public)
    [Media: <mediaId>|<encryptionKey>] <filename>   (protected, key inline)
    [Shared image: <filename>]                     (legacy public form)
    [Sticker: <stickerId>] <emoji>                  (sticker catalogue)

``master-server`` itself uses an *unanchored* regex
(``/\\[Media:\\s*([^|\\]\\s]+)/``) and takes the file name to be everything
after ``"] "``, so the marker is not required to start the body even though
that is what the Android app writes. We match the same way.

The key is optional. Android writes it for protected media because the
recipient only receives the file after the sender approves the download;
public media is written without one. The server also returns the key in the
``X-Encryption-Key`` header, which is the fallback for older key-less
protected markers.

``hydrate`` turns a raw :class:`Message` into one that also carries a proper
:class:`Attachment`, which is what the UI renders.
"""

from __future__ import annotations

import mimetypes
import re
from typing import Optional

from .models import Attachment, Message

MEDIA_RE = re.compile(
    r"\[(?:Media|Public\s+Media|Protected\s+Media|File):\s*([^|\]\s]+)(?:\|([^\]]*))?\]\s*(.*)",
    re.IGNORECASE | re.DOTALL,
)
SHARED_RE = re.compile(r"\[Shared\s+([a-zA-Z]+):\s*([^\]]+)\]\s*(.*)", re.IGNORECASE | re.DOTALL)
STICKER_RE = re.compile(r"\[Sticker:\s*([^\]\s]+)\]", re.IGNORECASE)


def parse_sticker(content: str) -> str:
    """Return the sticker id in a ``[Sticker: <id>]`` marker, else ``""``.

    Stickers do not use the media pipeline at all, so this is deliberately a
    separate parser: a sticker marker must never be mistaken for an attachment.
    """
    match = STICKER_RE.search(content or "")
    return match.group(1).strip() if match else ""


def infer_share_mode(content: str) -> str:
    """Best guess at the share mode implied by a message body.

    This mirrors Android's ``ChatUtils.inferMediaShareMode``: a marker that
    carries a key is protected, a marker without one is public.  Keeping the
    two clients on the same rule is what lets a file sent from either side
    open in the other without an unnecessary approval prompt.
    """
    text = content or ""
    if re.search(r"\[Public\s+Media\s*:", text, re.IGNORECASE):
        return "public"
    if re.search(r"\[Protected\s+Media\s*:", text, re.IGNORECASE):
        return "protected"
    match = MEDIA_RE.search(text)
    if match:
        return "protected" if (match.group(2) or "").strip() else "public"
    if SHARED_RE.search(text):
        return "public"
    return "unknown"


def parse(content: str) -> Optional[tuple]:
    """Return ``(media_id, encryption_key, file_name, mode)`` or ``None``.

    ``mode`` follows the Android convention: a key in the marker means
    protected, its absence means public.  The old desktop build wrote
    key-less markers for protected files; those now read as public and the
    first download attempt returns 403, which triggers the same access-request
    flow as any other protected file.
    """
    text = content or ""
    match = MEDIA_RE.search(text)
    if match:
        media_id = match.group(1).strip()
        key = (match.group(2) or "").strip()
        remainder = (match.group(3) or "").strip()
        name = remainder.splitlines()[0].strip() if remainder else ""
        name = name or media_id
        if media_id:
            mode = "protected" if key else "public"
            if re.search(r"\[Public\s+Media\s*:", text, re.IGNORECASE):
                mode = "public"
            elif re.search(r"\[Protected\s+Media\s*:", text, re.IGNORECASE):
                mode = "protected"
            return media_id, key, name, mode
    match = SHARED_RE.search(text)
    if match:
        name = match.group(2).strip()
        if name:
            return "", "", name, "public"
    return None


def strip_markers(content: str) -> str:
    """Remove any media/sticker markers, leaving the human-written remainder."""
    text = STICKER_RE.sub("", content or "")
    text = MEDIA_RE.sub("", text)
    text = SHARED_RE.sub("", text)
    return text.strip()


def build(media_id: str, file_name: str, key: str, mode: str, size: int = 0) -> Attachment:
    # A key is the wire-level signal for protected media, so it wins over a
    # caller that forgot to pass the mode.  Anything else is public, matching
    # Android's marker parser.
    resolved = "protected" if (key or mode == "protected") else "public"
    attachment = Attachment(
        media_id=media_id,
        file_name=file_name or (media_id or "attachment"),
        size=size,
        encryption_key=key,
        share_mode=resolved,
        encrypted=resolved != "public",
    )
    attachment.mime_type = mimetypes.guess_type(attachment.file_name)[0] or ""
    return attachment


def hydrate(message: Message) -> Message:
    """Attach an :class:`Attachment` to ``message`` if its body carries one.

    The marker is authoritative for the sharing mode.  The server defaults a
    missing ``mediaShareMode`` to ``"protected"`` even for Android's public
    uploads, so trusting the explicit field alone made public files demand an
    approval.  A keyed marker still upgrades the attachment to protected and
    supplies the key needed to decrypt it.

    Any marker is stripped from the body once an attachment is present, so a
    client does not render the raw ``[Media: …]`` line as prose. A sticker
    marker is handled first: it sets ``message.sticker_id`` and leaves any
    trailing emoji as the visible text.
    """
    sticker_id = parse_sticker(message.content)
    if sticker_id:
        message.sticker_id = sticker_id
        message.content = strip_markers(message.content)
    parsed = parse(message.content)
    if parsed is None:
        return message
    media_id, key, file_name, mode = parsed

    if message.attachment is not None and message.attachment.media_id:
        attachment = message.attachment
        attachment.share_mode = mode
        attachment.encrypted = mode != "public"
        if key:
            attachment.encryption_key = key
        if not attachment.file_name or attachment.file_name == attachment.media_id:
            attachment.file_name = file_name
        message.content = strip_markers(message.content)
        return message

    message.attachment = build(media_id, file_name, key, mode)
    # The attachment block renders the marker, so drop it from the body but
    # keep any prose the sender wrote around it.
    message.content = strip_markers(message.content)
    return message
