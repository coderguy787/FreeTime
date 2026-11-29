"""Unified emoji + sticker picker for the desktop client.

Emoji and stickers now live in one docked pane instead of two composer buttons.
The sticker side still talks to the authenticated ``/api/stickers/*`` catalogue,
but it also shows a local *Saved* pack (filled by tapping a sticker in chat or
right-clicking one here) and can publish the user's own stickers.

``on_select`` receives ``(sticker_id, emoji, pack_id)``; the id is what goes into
the ``[Sticker: <id>]`` wire marker and the emoji is its visible caption.
"""

from __future__ import annotations

import io
import math
import mimetypes
import os
import threading
import tkinter as tk
import uuid
import weakref
import zipfile
from dataclasses import dataclass, field
from functools import lru_cache
from tkinter import filedialog, messagebox
from typing import Any, Callable, Dict, List, Optional, Tuple

from PIL import Image, ImageDraw, ImageFont, ImageOps, ImageTk

from .. import config
from .. import local_sticker_overrides as local_hides
from .. import saved_stickers
from .. import sticker_cache
from ..api import api
from . import theme
from .widgets import HoverButton, ModalDialog, ScrollFrame, font, toast

# Written as an escape so tooling that strips literal emoji cannot lose it.
_FALLBACK_EMOJI = "\U0001F600"
SAVED_PACK_ID = "__saved__"
MAX_UPLOAD_BYTES = 5 * 1024 * 1024
MAX_PACK_STICKERS = 32
STICKER_EXTENSIONS = (".png", ".webp", ".jpg", ".jpeg", ".gif")

# Docked pickers register themselves here so chat-side save/hide actions can
# refresh them without conversation.py needing to know about this module.
_ACTIVE_PICKERS: "weakref.WeakSet[Any]" = weakref.WeakSet()


def _current_username() -> str:
    """Best-effort display name for comparing a pack's ``publisher`` field."""
    data = config.get_user_data()
    for key in ("username", "userName", "user", "name", "displayName"):
        value = str(data.get(key) or "").strip()
        if value:
            return value
    return str(config.get("last_username") or "").strip()


def _is_own_pack(pack: Any) -> bool:
    """True only for packs the signed-in user is allowed to manage.

    Older personal packs sometimes have a blank ``ownerId``.  In that case a
    matching publisher name or the legacy ``personal_<uid>_`` id prefix is
    accepted.  With no uid configured (offline harnesses, pre-login UI) the
    catalogue is left permissive so existing callers keep working.
    """
    if not isinstance(pack, dict):
        return False
    uid = config.current_user_id()
    if not uid:
        return True
    if not pack.get("isPersonal"):
        return False
    owner_id = str(pack.get("ownerId") or "").strip()
    if owner_id:
        return owner_id == uid
    publisher = str(pack.get("publisher") or "").strip()
    username = _current_username()
    if username and publisher == username:
        return True
    pack_id = str(pack.get("id") or pack.get("packId") or pack.get("_id") or "").strip()
    return pack_id.startswith(f"personal_{uid}_")


def refresh_open_sticker_pickers() -> None:
    """Reload any open docked picker after a local save/hide change."""
    for picker in list(_ACTIVE_PICKERS):
        try:
            refresh = getattr(picker, "_on_local_change", None)
            if callable(refresh):
                refresh()
        except Exception:
            # A stale/closing picker must never break the chat action sheet.
            continue


def remove_sticker_from_open_pickers(sticker_id: str) -> None:
    """Remove a deleted sticker from all open pickers and refresh them."""
    sid = str(sticker_id or "").strip()
    if not sid:
        return
    try:
        sticker_cache.invalidate(sid)
    except Exception:
        pass
    for picker in list(_ACTIVE_PICKERS):
        try:
            handler = getattr(picker, "_on_sticker_deleted", None)
            if callable(handler):
                handler(sid)
            else:
                refresh = getattr(picker, "_on_local_change", None)
                if callable(refresh):
                    refresh()
        except Exception:
            continue


def _notify_picker_refresh(on_changed: Optional[Callable[[], None]]) -> None:
    if callable(on_changed):
        on_changed()
    else:
        refresh_open_sticker_pickers()


TEXT_STYLE_OUTLINE = "OUTLINE"
TEXT_STYLE_SOLID_PILL = "SOLID_PILL"
TEXT_STYLE_TRANSLUCENT_PILL = "TRANSLUCENT_PILL"
TEXT_STYLE_MODES = (TEXT_STYLE_OUTLINE, TEXT_STYLE_SOLID_PILL, TEXT_STYLE_TRANSLUCENT_PILL)

TEXT_COLOR_CHOICES: List[Tuple[str, str]] = [
    ("White", "#FFFFFF"),
    ("Black", "#000000"),
    ("Gray", "#AAAAAA"),
    ("Purple", "#7B61FF"),
    ("Cyan", "#35E0F0"),
    ("Red", "#FF5050"),
    ("Yellow", "#FFC800"),
    ("Green", "#50DC78"),
]


def _hex_to_rgb(color: str) -> Tuple[int, int, int]:
    value = str(color or "#FFFFFF").strip().lstrip("#")
    if len(value) == 3:
        value = "".join(ch * 2 for ch in value)
    if len(value) != 6:
        return (255, 255, 255)
    try:
        return int(value[0:2], 16), int(value[2:4], 16), int(value[4:6], 16)
    except Exception:
        return (255, 255, 255)


def _contrasting_color(color: str) -> str:
    r, g, b = _hex_to_rgb(color)
    lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
    return "#000000" if lum > 0.55 else "#FFFFFF"


@dataclass
class StickerText:
    """A text layer drawn onto a sticker."""

    text: str
    x: float = 0.5
    y: float = 0.5
    size: int = 42
    color: str = "#FFFFFF"
    outline_color: str = "#000000"
    outline_width: int = 3
    style_mode: str = TEXT_STYLE_OUTLINE
    uid: str = field(default_factory=lambda: uuid.uuid4().hex)


_TEXT_FONT_PATHS = (
    "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
    "/usr/share/fonts/truetype/liberation2/LiberationSans-Bold.ttf",
    "/usr/share/fonts/truetype/freefont/FreeSansBold.ttf",
    "C:/Windows/Fonts/arialbd.ttf",
    "C:/Windows/Fonts/segoeuib.ttf",
)


@lru_cache(maxsize=64)
def _text_font(pixels: int) -> Any:
    for path in _TEXT_FONT_PATHS:
        try:
            return ImageFont.truetype(path, pixels)
        except OSError:
            continue
    return ImageFont.load_default()


TEXT_CHARACTERS = (
    "★", "☆", "♥", "♦", "♣", "♠", "✓", "✗", "➤", "✦", "✧", "✿",
    "❄", "☀", "☁", "⚡", "☕", "⭐", "❤", "™", "©",
)


@dataclass
class EditorLayer:
    uid: str = field(default_factory=lambda: uuid.uuid4().hex)
    x: float = 0.5  # center, normalized to canvas
    y: float = 0.5
    scale: float = 1.0
    rotation: float = 0.0  # degrees
    width: float = 1.0  # base width in canvas px
    height: float = 1.0
    locked: bool = False

    def center(self, canvas_w: float, canvas_h: float) -> Tuple[float, float]:
        return self.x * canvas_w, self.y * canvas_h

    def local_corners(self) -> List[Tuple[float, float]]:
        hw, hh = self.width / 2.0, self.height / 2.0
        return [(-hw, -hh), (hw, -hh), (hw, hh), (-hw, hh)]

    def mapped_corners(self, canvas_w: float, canvas_h: float) -> List[Tuple[float, float]]:
        cx, cy = self.center(canvas_w, canvas_h)
        rad = math.radians(self.rotation)
        cos_a, sin_a = math.cos(rad), math.sin(rad)
        pts = []
        for lx, ly in self.local_corners():
            sx, sy = lx * self.scale, ly * self.scale
            rx = sx * cos_a - sy * sin_a
            ry = sx * sin_a + sy * cos_a
            pts.append((cx + rx, cy + ry))
        return pts

    def contains(self, px: float, py: float, canvas_w: float, canvas_h: float, pad: float = 12.0) -> bool:
        cx, cy = self.center(canvas_w, canvas_h)
        dx, dy = px - cx, py - cy
        rad = math.radians(-self.rotation)
        cos_a, sin_a = math.cos(rad), math.sin(rad)
        lx = dx * cos_a - dy * sin_a
        ly = dx * sin_a + dy * cos_a
        hw = self.width * self.scale / 2.0 + pad
        hh = self.height * self.scale / 2.0 + pad
        return -hw <= lx <= hw and -hh <= ly <= hh


@dataclass
class EditorImageLayer(EditorLayer):
    image: Any = None  # PIL RGBA
    source_bytes: bytes = b""
    source_mime: str = "image/png"


@dataclass
class EditorTextLayer(EditorLayer):
    text: str = "Text"
    color: str = "#FFFFFF"
    style_mode: str = TEXT_STYLE_OUTLINE
    base_text_size: int = 42


def _measure_text_layer(layer: EditorTextLayer) -> None:
    text = layer.text or "Text"
    font = _text_font(max(10, int(layer.base_text_size * 2.2)))
    dummy = Image.new("RGBA", (1, 1))
    draw = ImageDraw.Draw(dummy)
    lines = text.split("\n")
    max_w = 1.0
    line_h = max(12.0, layer.base_text_size * 2.6)
    for line in lines:
        try:
            bbox = draw.textbbox((0, 0), line or " ", font=font, stroke_width=max(2, int(layer.base_text_size * 0.12)))
            w = bbox[2] - bbox[0]
            line_h = max(line_h, bbox[3] - bbox[1] + layer.base_text_size * 0.8)
        except Exception:
            w = len(line or " ") * layer.base_text_size * 1.2
        max_w = max(max_w, float(w))
    pad_x = layer.base_text_size * 1.2
    pad_y = layer.base_text_size * 0.9
    layer.width = max_w + pad_x * 2
    layer.height = line_h * len(lines) + pad_y * 2


def _draw_text_layer_on_image(image: Image.Image, layer: EditorTextLayer, canvas_w: float, canvas_h: float) -> None:
    text = layer.text or "Text"
    lines = text.split("\n")
    font_px = max(10, int(layer.base_text_size * 2.2))
    font = _text_font(font_px)
    # render text in local layer image, then transform
    local_w = max(1, int(layer.width))
    local_h = max(1, int(layer.height))
    local = Image.new("RGBA", (local_w, local_h), (0, 0, 0, 0))
    draw = ImageDraw.Draw(local)
    # approximate line height
    try:
        bbox = draw.textbbox((0, 0), "Ag", font=font)
        line_h = (bbox[3] - bbox[1]) + font_px * 0.35
    except Exception:
        line_h = font_px * 1.3
    total_h = line_h * len(lines)
    y = (local_h - total_h) / 2.0
    cx = local_w / 2.0
    text_rgb = _hex_to_rgb(layer.color)
    contrast = _contrasting_color(layer.color)
    contrast_rgb = _hex_to_rgb(contrast)
    if layer.style_mode in (TEXT_STYLE_SOLID_PILL, TEXT_STYLE_TRANSLUCENT_PILL):
        alpha = 255 if layer.style_mode == TEXT_STYLE_SOLID_PILL else 160
        pill = Image.new("RGBA", (local_w, local_h), (0, 0, 0, 0))
        pd = ImageDraw.Draw(pill)
        radius = int(min(local_w, local_h) * 0.22)
        pd.rounded_rectangle([0, 0, local_w - 1, local_h - 1], radius=radius, fill=text_rgb + (alpha,))
        local.alpha_composite(pill)
        fill = contrast
    else:
        fill = layer.color

    for line in lines:
        draw_line = line if line != "" else " "
        ty = y
        if layer.style_mode == TEXT_STYLE_OUTLINE:
            stroke_w = max(2, int(font_px * 0.12))
            try:
                draw.text((cx, ty), draw_line, font=font, fill=fill, anchor="ma", stroke_width=stroke_w, stroke_fill=contrast)
            except Exception:
                draw.text((cx - 1, ty), draw_line, font=font, fill=contrast)
                draw.text((cx + 1, ty), draw_line, font=font, fill=contrast)
                draw.text((cx, ty - 1), draw_line, font=font, fill=contrast)
                draw.text((cx, ty + 1), draw_line, font=font, fill=contrast)
                draw.text((cx, ty), draw_line, font=font, fill=fill)
        else:
            try:
                draw.text((cx, ty), draw_line, font=font, fill=fill, anchor="ma")
            except Exception:
                draw.text((cx, ty), draw_line, font=font, fill=fill)
        y += line_h

    # scale and rotate
    sw = max(1, int(local_w * layer.scale))
    sh = max(1, int(local_h * layer.scale))
    transformed = local.resize((sw, sh), Image.LANCZOS)
    if abs(layer.rotation) > 0.01:
        transformed = transformed.rotate(-layer.rotation, expand=True, resample=Image.BICUBIC)
    px = int(layer.x * canvas_w - transformed.width / 2)
    py = int(layer.y * canvas_h - transformed.height / 2)
    image.alpha_composite(transformed, (px, py))


@dataclass
class DraftSticker:
    """An editable sticker image held in memory by the creator dialog."""

    data: bytes
    name: str
    mime: str
    uid: str = field(default_factory=lambda: uuid.uuid4().hex)
    emoji: str = ""
    keywords: str = ""
    # Editor state
    edited_bytes: Optional[bytes] = None
    edited_mime: Optional[str] = None
    crop_rect: Tuple[float, float, float, float] = (0.1, 0.1, 0.9, 0.9)  # normalized canvas coords
    layers: List[EditorLayer] = field(default_factory=list, repr=False)
    canvas_w: int = 512
    canvas_h: int = 512
    # Legacy/compat fields
    rotation: int = 0
    flip: bool = False
    crop_shape: str = "square"
    size: int = 512
    text_layers: List[StickerText] = field(default_factory=list)
    image: Any = field(default=None, repr=False)
    thumb: Any = field(default=None, repr=False)
    source_photo: Any = field(default=None, repr=False)
    source_size: Tuple[int, int] = (0, 0)
    source_box: Tuple[int, int, int, int] = (0, 0, 0, 0)

    @staticmethod
    def _draw_text(image: Image.Image, layer: StickerText, side: int) -> None:
        if not layer.text:
            return
        font = _text_font(max(10, int(layer.size * side / 256.0)))
        local_w = max(80, int(side * 0.9))
        local_h = max(40, int(layer.size * side / 256.0 * 2.2))
        dummy = Image.new("RGBA", (1, 1))
        d = ImageDraw.Draw(dummy)
        lines = (layer.text or "Text").split("\n")
        try:
            bbox = d.textbbox((0, 0), "Ag", font=font)
            line_h = (bbox[3] - bbox[1]) + max(4, font_px := max(10, int(layer.size * side / 256.0))) * 0.35
        except Exception:
            line_h = max(10, int(layer.size * side / 256.0)) * 1.3
        local_h = int(line_h * len(lines) + max(10, int(layer.size * side / 256.0)) * 0.8)
        max_w = 1
        for line in lines:
            try:
                bb = d.textbbox((0, 0), line or " ", font=font)
                max_w = max(max_w, bb[2] - bb[0])
            except Exception:
                max_w = max(max_w, len(line) * max(10, int(layer.size * side / 256.0)))
        local_w = int(max_w + max(10, int(layer.size * side / 256.0)) * 1.2)
        tl = EditorTextLayer(
            x=max(0.0, min(1.0, layer.x)), y=max(0.0, min(1.0, layer.y)),
            width=float(local_w), height=float(local_h),
            scale=1.0, rotation=0.0,
            text=layer.text, color=layer.color,
            style_mode=getattr(layer, "style_mode", TEXT_STYLE_OUTLINE),
            base_text_size=max(10, int(layer.size * side / 256.0 / 2.2)),
        )
        _draw_text_layer_on_image(image, tl, float(side), float(side))

    def render_canvas(self) -> Image.Image:
        canvas = Image.new("RGBA", (max(1, self.canvas_w), max(1, self.canvas_h)), (0, 0, 0, 0))
        for layer in self.layers:
            if isinstance(layer, EditorImageLayer) and layer.image is not None:
                src = layer.image.convert("RGBA")
                sw = max(1, int(layer.width * layer.scale))
                sh = max(1, int(layer.height * layer.scale))
                transformed = src.resize((sw, sh), Image.LANCZOS)
                if abs(layer.rotation) > 0.01:
                    transformed = transformed.rotate(-layer.rotation, expand=True, resample=Image.BICUBIC)
                px = int(layer.x * self.canvas_w - transformed.width / 2)
                py = int(layer.y * self.canvas_h - transformed.height / 2)
                canvas.alpha_composite(transformed, (px, py))
            elif isinstance(layer, EditorTextLayer):
                _draw_text_layer_on_image(canvas, layer, float(self.canvas_w), float(self.canvas_h))
        return canvas

    def rendered(self) -> Tuple[bytes, str]:
        if self.mime == "image/gif":
            return self.data, "image/gif"
        if self.edited_bytes:
            return self.edited_bytes, (self.edited_mime or "image/webp")

        # Legacy/simple render fallback
        with Image.open(io.BytesIO(self.data)) as opened:
            image = opened.convert("RGBA")
        if self.rotation:
            image = image.rotate(-self.rotation, expand=True)
        if self.flip:
            image = ImageOps.mirror(image)
        width, height = image.size
        left, top, right, bottom = self.crop_rect
        left = max(0.0, min(0.999, left))
        top = max(0.0, min(0.999, top))
        right = max(left + 0.001, min(1.0, right))
        bottom = max(top + 0.001, min(1.0, bottom))
        box = (
            int(left * width), int(top * height),
            max(int(left * width) + 1, int(right * width)),
            max(int(top * height) + 1, int(bottom * height)),
        )
        image = image.crop(box)
        side = 512
        image = image.resize((side, side), Image.LANCZOS)
        for layer in self.text_layers:
            self._draw_text(image, layer, side)
        output = io.BytesIO()
        image.save(output, format="WEBP", quality=95, method=6)
        return output.getvalue(), "image/webp"

    def to_entry(self) -> Dict[str, Any]:
        data, mime = self.rendered()
        extension = "gif" if mime == "image/gif" else "webp"
        return {
            "data": data,
            "name": f"sticker_{abs(hash(self.name)) % 100000}.{extension}",
            "mime": mime,
            "emoji": self.emoji.strip(),
            "keywords": [part.strip() for part in self.keywords.split(",") if part.strip()],
        }


def _mime_for_upload_file(path: str) -> str:
    mime = mimetypes.guess_type(path)[0] or ""
    ext = os.path.splitext(path)[1].lower()
    mime = mime or {
        ".png": "image/png",
        ".webp": "image/webp",
        ".jpg": "image/jpeg",
        ".jpeg": "image/jpeg",
        ".gif": "image/gif",
    }.get(ext, "")
    return mime if mime in ("image/png", "image/webp", "image/jpeg", "image/gif") else ""


def _decodable_image(data: bytes) -> bool:
    """Reject files that carry an image extension but cannot actually be opened."""
    try:
        with Image.open(io.BytesIO(data)) as probe:
            probe.load()
        return True
    except Exception:
        return False


def _read_upload_file(path: str) -> Optional[DraftSticker]:
    mime = _mime_for_upload_file(path)
    if not mime:
        return None
    try:
        with open(path, "rb") as handle:
            data = handle.read()
    except OSError:
        return None
    if not data or len(data) > MAX_UPLOAD_BYTES or not _decodable_image(data):
        return None
    return DraftSticker(data=data, name=os.path.basename(path), mime=mime)


EMOJI_ITEMS = [
    "😀", "😃", "😄", "😁", "😆", "😅", "😂", "🤣",
    "😊", "😇", "🙂", "🙃", "😉", "😍", "🥰", "😘",
    "😋", "😜", "🤪", "🤗", "🤔", "🤨", "😐", "😴",
    "😭", "😢", "😡", "🤯", "🥳", "😎", "🤩", "😱",
    "👍", "👎", "👏", "🙏", "💪", "🤝", "❤️", "🧡",
    "💛", "💚", "💙", "💜", "🔥", "✨", "🎉", "💯",
]


def _text(value: Any, default: str = "") -> str:
    return str(value if value is not None else default)


def _keywords(value: Any) -> str:
    if isinstance(value, list):
        return ", ".join(str(item) for item in value if item)
    return _text(value)


def _normalise_sticker(item: Any, pack_id: str = "") -> Dict[str, str]:
    if not isinstance(item, dict):
        return {}
    sticker_id = _text(
        item.get("id") or item.get("stickerId") or item.get("sticker_id") or item.get("_id")
    ).strip()
    if not sticker_id:
        return {}
    return {
        "id": sticker_id,
        "packId": _text(item.get("packId") or item.get("pack_id") or pack_id),
        "emoji": _text(item.get("emoji")),
        "keywords": _keywords(item.get("keywords")),
        "url": _text(item.get("url")),
        "mimeType": _text(item.get("mimeType") or item.get("mime_type")),
        "ownerId": _text(item.get("ownerId")),
        "savedAt": _text(item.get("savedAt")),
    }


def _sticker_rows(values: Any, pack_id: str = "") -> List[Dict[str, str]]:
    rows: List[Dict[str, str]] = []
    if not isinstance(values, list):
        return rows
    for item in values:
        row = _normalise_sticker(item, pack_id)
        if row:
            rows.append(row)
    return rows


def _normalise_pack(item: Any) -> Optional[Dict[str, Any]]:
    if not isinstance(item, dict):
        return None
    pack_id = _text(item.get("id") or item.get("packId") or item.get("pack_id") or item.get("_id")).strip()
    if not pack_id:
        return None
    return {
        "id": pack_id,
        "name": _text(item.get("name"), "Stickers"),
        "publisher": _text(item.get("publisher")),
        "description": _text(item.get("description")),
        "coverUrl": _text(item.get("coverUrl")),
        "isPersonal": bool(item.get("isPersonal")),
        "ownerId": _text(item.get("ownerId")),
        "stickers": _sticker_rows(item.get("stickers"), pack_id),
    }


def fetch_packs() -> List[Dict[str, Any]]:
    """Load the signed-in user's packs. Raises ``RuntimeError`` on failure.

    The server currently returns the whole catalogue to every user, so the
    client applies the ownership filter here.  The local *Saved* tray is added
    by :class:`StickerPickerDialog`, not by this function.
    """
    ok, data = api.get_sticker_packs()
    if not ok:
        message = data.get("error") if isinstance(data, dict) else data
        raise RuntimeError(str(message or "Could not load sticker packs"))
    values = data.get("packs") if isinstance(data, dict) else data
    if not isinstance(values, list):
        values = []
    packs: List[Dict[str, Any]] = []
    for item in values:
        pack = _normalise_pack(item)
        if pack is not None and _is_own_pack(pack) and not local_hides.is_pack_hidden(pack["id"]):
            pack["stickers"] = [
                row for row in pack["stickers"] if not local_hides.is_sticker_hidden(row["id"])
            ]
            packs.append(pack)
    return packs


def fetch_pack(pack_id: str) -> List[Dict[str, str]]:
    """Load the stickers of one server pack."""
    ok, data = api.get_sticker_pack(pack_id)
    if not ok:
        message = data.get("error") if isinstance(data, dict) else data
        raise RuntimeError(str(message or "Could not load this sticker pack"))
    pack = data.get("pack") if isinstance(data, dict) and isinstance(data.get("pack"), dict) else data
    stickers = pack.get("stickers") if isinstance(pack, dict) else None
    if stickers is None and isinstance(data, dict):
        stickers = data.get("stickers")
    return [
        row for row in _sticker_rows(stickers, pack_id)
        if not local_hides.is_sticker_hidden(row["id"])
    ]


def _saved_pack() -> Dict[str, Any]:
    return {
        "id": SAVED_PACK_ID,
        "name": "Saved",
        "publisher": "On this device",
        "description": "Stickers you saved from chats.",
        "coverUrl": "",
        "isPersonal": False,
        "ownerId": "",
        "stickers": [
            row for row in _sticker_rows(saved_stickers.load())
            if not local_hides.is_sticker_hidden(row["id"])
        ],
    }


class _AsyncDialogMixin:
    """Small worker helper shared by the picker and its sub-dialogs."""

    def __init__(self, *args: Any, **kwargs: Any) -> None:
        self._closed = False
        super().__init__(*args, **kwargs)  # type: ignore[misc]
        self.bind("<Destroy>", self._on_destroy_event, add="+")

    def _run(self, work: Callable[[], Any], done: Callable[[Any], None]) -> None:
        def runner() -> None:
            try:
                result: Any = work()
            except Exception as exc:  # noqa: BLE001 - delivered to the dialog
                result = exc
            if self._closed:
                return
            try:
                self.after(0, lambda r=result: self._deliver(done, r))
            except (tk.TclError, RuntimeError):
                pass

        threading.Thread(target=runner, daemon=True).start()

    def _deliver(self, done: Callable[[Any], None], result: Any) -> None:
        if self._closed:
            return
        try:
            done(result)
        except tk.TclError:
            pass

    def _on_destroy_event(self, event: Any = None) -> None:
        if event is not None and getattr(event, "widget", None) is not self:
            return
        self._closed = True

    def destroy(self) -> None:  # noqa: D401 - Tk override
        self._on_destroy_event()
        super().destroy()  # type: ignore[misc]


class StickerUploadDialog(_AsyncDialogMixin, ModalDialog):
    """Append one sticker to an existing pack the signed-in user owns."""

    def __init__(
        self,
        parent,
        pack_id: str,
        on_uploaded: Optional[Callable[[Dict[str, Any]], None]] = None,
    ) -> None:
        self.on_uploaded = on_uploaded
        self.pack_id = pack_id
        self._path = ""
        super().__init__(parent, "Add sticker to pack", width=540, height=320, modal=True)
        self._build_form()

    def _build_form(self) -> None:
        picker_row = tk.Frame(self.body, bg=theme.PANEL)
        picker_row.pack(fill="x", pady=(0, 12))
        HoverButton(
            picker_row, text="Choose image…", command=self._choose_file,
            variant="secondary", padx=12, pady=6, size=9,
        ).pack(side="left")
        self.path_label = tk.Label(
            picker_row, text="No image selected", bg=theme.PANEL, fg=theme.TEXT_MUTED,
            font=font(9), anchor="w",
        )
        self.path_label.pack(side="left", fill="x", expand=True, padx=(10, 0))

        self.fields: Dict[str, tk.Entry] = {}
        for key, label, hint in (
            ("emoji", "Emoji (optional)", "😀"),
            ("keywords", "Keywords (optional)", "cat, funny"),
        ):
            row = tk.Frame(self.body, bg=theme.PANEL)
            row.pack(fill="x", pady=4)
            tk.Label(row, text=label, bg=theme.PANEL, fg=theme.TEXT, font=font(9), width=22, anchor="w").pack(
                side="left"
            )
            entry = tk.Entry(
                row, bg=theme.SURFACE, fg=theme.TEXT, insertbackground=theme.TEXT,
                relief="flat", bd=0, font=font(10),
            )
            entry.insert(0, hint)
            entry.pack(side="left", fill="x", expand=True, ipady=5)
            self.fields[key] = entry

        tk.Label(
            self.body,
            text="PNG, WebP, JPEG or GIF up to 5 MB. This adds one sticker to the selected pack you own.",
            bg=theme.PANEL, fg=theme.TEXT_MUTED, font=font(8), anchor="w", justify="left", wraplength=490,
        ).pack(fill="x", pady=(12, 0))

        self.add_button("Cancel", self.destroy, "ghost")
        self.add_button("Upload", self._upload, "primary")

    def _choose_file(self) -> None:
        path = filedialog.askopenfilename(
            parent=self,
            title="Choose a sticker image",
            filetypes=[
                ("Sticker images", "*.png *.webp *.jpg *.jpeg *.gif"),
                ("All files", "*.*"),
            ],
        )
        if not path:
            return
        self._path = path
        try:
            self.path_label.configure(text=os.path.basename(path), fg=theme.TEXT)
        except tk.TclError:
            pass

    def _mime_type(self) -> str:
        mime = mimetypes.guess_type(self._path)[0] or ""
        ext = os.path.splitext(self._path)[1].lower()
        mime = mime or {
            ".png": "image/png",
            ".webp": "image/webp",
            ".jpg": "image/jpeg",
            ".jpeg": "image/jpeg",
            ".gif": "image/gif",
        }.get(ext, "")
        if mime not in ("image/png", "image/webp", "image/jpeg", "image/gif"):
            return ""
        return mime

    def _upload(self) -> None:
        if not self.pack_id:
            toast(self, "Select one of your own packs first", "warn")
            return
        if not self._path:
            toast(self, "Choose an image first", "warn")
            return
        mime = self._mime_type()
        if not mime:
            toast(self, "Choose a PNG, WebP, JPEG or GIF image", "error")
            return
        try:
            with open(self._path, "rb") as handle:
                data = handle.read()
        except OSError as exc:
            toast(self, f"Could not read image: {exc}", "error")
            return
        if len(data) > MAX_UPLOAD_BYTES:
            toast(self, "Sticker must be 5 MB or smaller", "error")
            return
        hinted = {key: entry.get().strip() for key, entry in self.fields.items()}

        def work():
            return api.upload_sticker(
                data,
                os.path.basename(self._path),
                mime,
                pack_id=self.pack_id,
                emoji=hinted.get("emoji", ""),
                keywords=hinted.get("keywords", ""),
            )

        def done(result) -> None:
            if isinstance(result, Exception):
                toast(self, f"Upload failed: {result}", "error")
                return
            ok, payload = result
            if not ok:
                message = payload.get("error") if isinstance(payload, dict) else payload
                toast(self, str(message or "Upload failed"), "error")
                return
            toast(self, "Sticker uploaded", "ok")
            self.result = payload
            self.destroy()
            if self.on_uploaded is not None and isinstance(payload, dict):
                self.on_uploaded(payload)

        self._run(work, done)



class StickerCreatorDialog(_AsyncDialogMixin, ModalDialog):
    """Sticker maker/editor with multi-layer canvas, crop export, and text styles."""

    CANVAS_SIZE = 512

    def __init__(
        self,
        parent,
        on_created: Optional[Callable[[str], None]] = None,
        pack_id: Optional[str] = None,
        on_changed: Optional[Callable[[], None]] = None,
    ) -> None:
        self.pack_id = str(pack_id or "").strip()
        self.editing = bool(self.pack_id)
        self.on_created = on_created
        self.on_changed = on_changed
        self.existing: List[Dict[str, str]] = []
        self.drafts: List[DraftSticker] = []
        self.selected_id = ""
        self.busy = False
        self._updating = False
        self._active_layer_uid = ""
        self._drag_mode = ""
        self._drag_handle = -1
        self._drag_start = (0.0, 0.0)
        self._drag_start_layer: Optional[Dict[str, Any]] = None
        self._drag_start_crop: Tuple[float, float, float, float] = (0.1, 0.1, 0.9, 0.9)
        self._canvas_image_ref = None
        self._display_scale = 1.0
        self._display_offset = (0, 0)
        self._last_click_time = 0.0
        self._last_click_layer = ""
        title = "Edit Sticker Pack" if self.editing else "Sticker Maker"
        super().__init__(parent, title, width=1180, height=820, modal=True)
        self.resizable(True, True)
        self.minsize(1020, 700)
        self._build_creator()
        if self.editing:
            self._load_existing()
        else:
            self._render_all()

    # -- layout ------------------------------------------------------------
    def _build_creator(self) -> None:
        source = tk.Frame(self.body, bg=theme.PANEL)
        source.pack(fill="x", pady=(0, 10))
        HoverButton(source, text="Images…", command=self._add_images, variant="secondary", padx=12, pady=6, size=9).pack(side="left")
        HoverButton(source, text="ZIP…", command=self._add_zip, variant="secondary", padx=12, pady=6, size=9).pack(side="left", padx=(8, 0))
        HoverButton(source, text="Folder…", command=self._add_folder, variant="secondary", padx=12, pady=6, size=9).pack(side="left", padx=(8, 0))
        if self.editing:
            HoverButton(
                source, text="Delete Pack", command=self._delete_pack,
                variant="danger", padx=12, pady=6, size=9,
            ).pack(side="right")
        hint = "Add new stickers to this pack — up to 32 in total" if self.editing else "Select 2–32 images, a ZIP archive or a whole folder"
        tk.Label(source, text=hint, bg=theme.PANEL, fg=theme.TEXT_MUTED, font=font(9), anchor="e").pack(
            side="right", fill="x", expand=True, padx=(0, 8 if self.editing else 0)
        )

        main = tk.Frame(self.body, bg=theme.PANEL)
        main.pack(fill="both", expand=True)
        main.grid_columnconfigure(0, weight=3, minsize=520)
        main.grid_columnconfigure(1, weight=2, minsize=360)
        main.grid_rowconfigure(0, weight=1)

        self.canvas_pane = tk.Frame(main, bg=theme.SURFACE, width=520, height=520)
        self.canvas_pane.grid(row=0, column=0, sticky="nsew", padx=(0, 12))
        self.canvas_pane.grid_propagate(False)
        self.canvas_pane.grid_columnconfigure(0, weight=1)
        self.canvas_pane.grid_rowconfigure(0, weight=1)

        self.preview_canvas = tk.Canvas(self.canvas_pane, bg="#1c1c1c", highlightthickness=1, highlightbackground=theme.BORDER)
        self.preview_canvas.grid(row=0, column=0, sticky="nsew", padx=12, pady=12)
        self.preview_canvas.bind("<Configure>", lambda _e: self._draw_canvas())
        self.preview_canvas.bind("<ButtonPress-1>", self._on_canvas_press)
        self.preview_canvas.bind("<B1-Motion>", self._on_canvas_drag)
        self.preview_canvas.bind("<ButtonRelease-1>", self._on_canvas_release)
        self.preview_canvas.bind("<Double-Button-1>", self._on_canvas_double)

        tools = tk.Frame(self.canvas_pane, bg=theme.SURFACE)
        tools.grid(row=1, column=0, sticky="ew", padx=12, pady=(0, 12))
        HoverButton(tools, text="Add Text", command=self._add_text_layer, variant="secondary", padx=10, pady=5, size=9).pack(side="left")
        HoverButton(tools, text="Add Image", command=self._add_image_layer, variant="secondary", padx=10, pady=5, size=9).pack(side="left", padx=(8, 0))
        HoverButton(tools, text="Delete Selected", command=self._delete_active_layer, variant="ghost", padx=10, pady=5, size=9).pack(side="left", padx=(8, 0))
        self.canvas_hint = tk.Label(tools, text="Drag to move. Drag corner to resize/rotate. Double-click text to edit.", bg=theme.SURFACE, fg=theme.TEXT_MUTED, font=font(8), anchor="w")
        self.canvas_hint.pack(side="left", padx=(12, 0), fill="x", expand=True)

        details_pane = ScrollFrame(main, bg=theme.SURFACE)
        details_pane.grid(row=0, column=1, sticky="nsew")
        settings = details_pane.body

        details = tk.Frame(settings, bg=theme.SURFACE)
        details.pack(fill="x", pady=(0, 10))
        details.grid_columnconfigure(1, weight=1)
        tk.Label(details, text="Pack name", bg=theme.SURFACE, fg=theme.TEXT, font=font(9), anchor="w").grid(row=0, column=0, sticky="w")
        self.pack_name = tk.Entry(details, bg=theme.SURFACE_RAISED, fg=theme.TEXT, insertbackground=theme.TEXT, relief="flat", bd=0, font=font(10))
        self.pack_name.insert(0, "Editing pack" if self.editing else "My Stickers")
        self.pack_name.grid(row=0, column=1, sticky="ew", ipady=5, pady=(0, 4))
        tk.Label(details, text="Description", bg=theme.SURFACE, fg=theme.TEXT, font=font(9), anchor="w").grid(row=1, column=0, sticky="w")
        self.description = tk.Entry(details, bg=theme.SURFACE_RAISED, fg=theme.TEXT, insertbackground=theme.TEXT, relief="flat", bd=0, font=font(10))
        self.description.grid(row=1, column=1, sticky="ew", ipady=5)
        if self.editing:
            self.pack_name.configure(state="disabled")
            self.description.configure(state="disabled")

        self.progress_label = tk.Label(settings, text="", bg=theme.SURFACE, fg=theme.CYAN, font=font(9), anchor="w")
        self.progress_label.pack(fill="x", pady=(0, 6))

        self.existing_section = tk.Frame(settings, bg=theme.SURFACE)
        if self.editing:
            self.existing_section.pack(fill="x", pady=(0, 10))
        tk.Label(self.existing_section, text="Existing stickers", bg=theme.SURFACE, fg=theme.TEXT, font=font(10, "bold"), anchor="w").pack(fill="x", pady=(0, 4))
        self.existing_body = tk.Frame(self.existing_section, bg=theme.SURFACE)
        self.existing_body.pack(fill="x")

        list_section = tk.Frame(settings, bg=theme.SURFACE)
        list_section.pack(fill="x", pady=(0, 10))
        list_header = tk.Frame(list_section, bg=theme.SURFACE)
        list_header.pack(fill="x")
        tk.Label(list_header, text="New stickers" if self.editing else "Stickers", bg=theme.SURFACE, fg=theme.TEXT, font=font(10, "bold"), anchor="w").pack(side="left")
        self.count_label = tk.Label(list_header, text="0 / 32", bg=theme.SURFACE, fg=theme.TEXT_MUTED, font=font(9), anchor="e")
        self.count_label.pack(side="right")
        self.list_body = tk.Frame(list_section, bg=theme.SURFACE)
        self.list_body.pack(fill="x", pady=(4, 0))

        text_panel = tk.Frame(settings, bg=theme.SURFACE)
        text_panel.pack(fill="x", pady=(0, 8))
        tk.Label(text_panel, text="Text layer", bg=theme.SURFACE, fg=theme.TEXT, font=font(9, "bold"), anchor="w").pack(fill="x")
        text_entry_row = tk.Frame(text_panel, bg=theme.SURFACE)
        text_entry_row.pack(fill="x", pady=(4, 2))
        self.text_var = tk.StringVar()
        self.text_entry = tk.Entry(text_entry_row, textvariable=self.text_var, bg=theme.SURFACE_RAISED, fg=theme.TEXT, insertbackground=theme.TEXT, relief="flat", bd=0, font=font(10))
        self.text_entry.pack(side="left", fill="x", expand=True, ipady=5)
        self.text_entry.bind("<Return>", lambda _e: self._commit_text())
        HoverButton(text_entry_row, text="Done", command=self._commit_text, variant="secondary", padx=10, pady=4, size=9).pack(side="left", padx=(6, 0))

        style_row = tk.Frame(text_panel, bg=theme.SURFACE)
        style_row.pack(fill="x", pady=(6, 2))
        tk.Label(style_row, text="Style", bg=theme.SURFACE, fg=theme.TEXT_MUTED, font=font(8), width=8, anchor="w").pack(side="left")
        self.style_var = tk.StringVar(value=TEXT_STYLE_OUTLINE)
        for label, value in (("Outline", TEXT_STYLE_OUTLINE), ("Solid", TEXT_STYLE_SOLID_PILL), ("Translucent", TEXT_STYLE_TRANSLUCENT_PILL)):
            tk.Radiobutton(style_row, text=label, variable=self.style_var, value=value, command=self._on_text_style, bg=theme.SURFACE, fg=theme.TEXT, selectcolor=theme.PURPLE_SOFT, activebackground=theme.SURFACE, highlightthickness=0, font=font(8)).pack(side="left", padx=(0, 6))

        color_row = tk.Frame(text_panel, bg=theme.SURFACE)
        color_row.pack(fill="x", pady=(4, 2))
        tk.Label(color_row, text="Color", bg=theme.SURFACE, fg=theme.TEXT_MUTED, font=font(8), width=8, anchor="w").pack(side="left")
        for label, value in TEXT_COLOR_CHOICES:
            fg = "#111111" if value in ("#FFFFFF", "#AAAAAA", "#FFC800", "#35E0F0", "#50DC78") else "#FFFFFF"
            tk.Button(color_row, text="  ", bg=value, fg=fg, activebackground=value, relief="flat", bd=0, padx=8, pady=2, command=lambda c=value: self._set_text_color(c)).pack(side="left", padx=2)

        self.active_layer_label = tk.Label(text_panel, text="No active layer", bg=theme.SURFACE, fg=theme.TEXT_MUTED, font=font(8), anchor="w")
        self.active_layer_label.pack(fill="x", pady=(4, 0))

        meta = tk.Frame(settings, bg=theme.SURFACE)
        meta.pack(fill="x", pady=(0, 10))
        self.emoji_var = tk.StringVar()
        self.keywords_var = tk.StringVar()
        for row, label, variable in ((0, "Emoji", self.emoji_var), (1, "Keywords", self.keywords_var)):
            tk.Label(meta, text=label, bg=theme.SURFACE, fg=theme.TEXT, font=font(9), width=10, anchor="w").grid(row=row, column=0, sticky="w")
            entry = tk.Entry(meta, textvariable=variable, bg=theme.SURFACE_RAISED, fg=theme.TEXT, insertbackground=theme.TEXT, relief="flat", bd=0, font=font(10))
            entry.grid(row=row, column=1, sticky="ew", ipady=5, pady=2)
            entry.bind("<KeyRelease>", self._on_meta)
        meta.grid_columnconfigure(1, weight=1)

        self.add_button("Cancel", self.destroy, "ghost")
        self.add_button("Add stickers" if self.editing else "Create pack", self._create_pack, "primary")

    # -- helpers -----------------------------------------------------------
    @property
    def selected(self) -> Optional[DraftSticker]:
        return next((draft for draft in self.drafts if draft.uid == self.selected_id), None)

    def _ensure_editor_state(self, draft: DraftSticker) -> None:
        if draft.layers:
            return
        if draft.edited_bytes:
            try:
                with Image.open(io.BytesIO(draft.edited_bytes)) as opened:
                    img = opened.convert("RGBA")
            except Exception:
                img = None
            if img is not None:
                draft.canvas_w = draft.canvas_h = self.CANVAS_SIZE
                layer = EditorImageLayer(image=img, source_bytes=draft.edited_bytes, source_mime=draft.edited_mime or "image/webp", locked=True)
                self._fit_layer_to_canvas(draft, layer, 0.92)
                draft.layers = [layer]
                draft.crop_rect = self._layer_bounds_normalized(draft, layer)
                return
        # Build from source
        try:
            with Image.open(io.BytesIO(draft.data)) as opened:
                base = opened.convert("RGBA")
        except Exception:
            base = Image.new("RGBA", (self.CANVAS_SIZE, self.CANVAS_SIZE), (0, 0, 0, 0))
        draft.canvas_w = draft.canvas_h = self.CANVAS_SIZE
        base_layer = EditorImageLayer(image=base, source_bytes=draft.data, source_mime=draft.mime, locked=True)
        self._fit_layer_to_canvas(draft, base_layer, 0.92)
        draft.layers = [base_layer]
        draft.crop_rect = self._layer_bounds_normalized(draft, base_layer)
        # Legacy text layers
        for tl in draft.text_layers:
            et = EditorTextLayer(text=tl.text, color=tl.color, style_mode=getattr(tl, "style_mode", TEXT_STYLE_OUTLINE), base_text_size=max(16, int(tl.size / 2.2)))
            _measure_text_layer(et)
            et.x, et.y = tl.x, tl.y
            self._fit_text_scale(draft, et)
            draft.layers.append(et)
        draft.text_layers = []

    def _fit_layer_to_canvas(self, draft: DraftSticker, layer: EditorLayer, fraction: float) -> None:
        cw, ch = float(draft.canvas_w), float(draft.canvas_h)
        lw, lh = max(1.0, float(layer.width)), max(1.0, float(layer.height))
        if isinstance(layer, EditorImageLayer) and layer.image is not None:
            lw, lh = float(layer.image.width), float(layer.image.height)
            layer.width, layer.height = lw, lh
        scale = min(cw * fraction / lw, ch * fraction / lh)
        layer.scale = max(0.05, scale)
        layer.x, layer.y = 0.5, 0.5
        layer.rotation = 0.0

    def _fit_text_scale(self, draft: DraftSticker, layer: EditorTextLayer) -> None:
        cw = float(draft.canvas_w)
        if layer.width <= 0:
            _measure_text_layer(layer)
        max_w = cw * 0.86
        layer.scale = min(1.0, max_w / max(1.0, layer.width))

    def _layer_bounds_normalized(self, draft: DraftSticker, layer: EditorLayer) -> Tuple[float, float, float, float]:
        corners = layer.mapped_corners(float(draft.canvas_w), float(draft.canvas_h))
        xs = [p[0] / draft.canvas_w for p in corners]
        ys = [p[1] / draft.canvas_h for p in corners]
        l, r = max(0.0, min(xs)), min(1.0, max(xs))
        t, b = max(0.0, min(ys)), min(1.0, max(ys))
        if r - l < 0.05: r = min(1.0, l + 0.05)
        if b - t < 0.05: b = min(1.0, t + 0.05)
        return (l, t, r, b)

    def _active_layer(self, draft: Optional[DraftSticker] = None) -> Optional[EditorLayer]:
        draft = draft or self.selected
        if draft is None:
            return None
        for layer in draft.layers:
            if layer.uid == self._active_layer_uid:
                return layer
        for layer in reversed(draft.layers):
            if not layer.locked:
                self._active_layer_uid = layer.uid
                return layer
        self._active_layer_uid = ""
        return None

    # -- importing ---------------------------------------------------------
    def _append(self, drafts: List[DraftSticker]) -> None:
        room = MAX_PACK_STICKERS - len(self.existing) - len(self.drafts)
        if room <= 0:
            toast(self, f"A pack can contain at most {MAX_PACK_STICKERS} stickers", "warn")
            return
        accepted = drafts[:room]
        for d in accepted:
            self._ensure_editor_state(d)
            self._export_draft(d)
        self.drafts.extend(accepted)
        if accepted:
            self.selected_id = accepted[-1].uid
            self._active_layer_uid = ""
        if len(drafts) > room:
            toast(self, f"Only the first {MAX_PACK_STICKERS} images were added", "warn")
        self._render_all()

    def _add_images(self) -> None:
        try:
            paths = filedialog.askopenfilenames(parent=self, title="Choose sticker images", filetypes=[("Sticker images", "*.png *.webp *.jpg *.jpeg *.gif"), ("All files", "*.*")])
            drafts = [draft for draft in (_read_upload_file(path) for path in paths) if draft]
        except Exception as exc:
            toast(self, f"Could not read images: {exc}", "error")
            return
        if not drafts and paths:
            toast(self, "Choose readable PNG, WebP, JPEG or GIF files up to 5 MB", "warn")
        self._append(drafts)

    def _add_zip(self) -> None:
        path = filedialog.askopenfilename(parent=self, title="Choose a sticker ZIP", filetypes=[("ZIP archive", "*.zip"), ("All files", "*.*")])
        if not path:
            return
        try:
            with open(path, "rb") as handle:
                data = handle.read()
            drafts: List[DraftSticker] = []
            with zipfile.ZipFile(io.BytesIO(data)) as archive:
                for name in sorted(archive.namelist()):
                    if len(drafts) >= MAX_PACK_STICKERS:
                        break
                    base = os.path.basename(name)
                    if not base or base.startswith(".") or not base.lower().endswith(STICKER_EXTENSIONS):
                        continue
                    mime = _mime_for_upload_file(base)
                    if not mime:
                        continue
                    raw = archive.read(name)
                    if raw and len(raw) <= MAX_UPLOAD_BYTES and _decodable_image(raw):
                        drafts.append(DraftSticker(data=raw, name=base, mime=mime))
            if not drafts:
                toast(self, "No supported sticker images were found in that ZIP", "warn")
            self._append(drafts)
        except Exception as exc:
            toast(self, f"Could not read ZIP: {exc}", "error")

    def _add_folder(self) -> None:
        folder = filedialog.askdirectory(parent=self, title="Choose a folder of sticker images")
        if not folder:
            return
        drafts: List[DraftSticker] = []
        try:
            for root, _dirs, files in os.walk(folder):
                for name in sorted(files):
                    if len(drafts) >= MAX_PACK_STICKERS:
                        break
                    if not name.lower().endswith(STICKER_EXTENSIONS):
                        continue
                    draft = _read_upload_file(os.path.join(root, name))
                    if draft:
                        drafts.append(draft)
        except Exception as exc:
            toast(self, f"Could not read folder: {exc}", "error")
            return
        if not drafts:
            toast(self, "No supported sticker images were found in that folder", "warn")
        self._append(drafts)

    # -- canvas coords -----------------------------------------------------
    def _canvas_to_image_pt(self, draft: DraftSticker, cx: float, cy: float) -> Tuple[float, float]:
        ox, oy = self._display_offset
        s = self._display_scale or 1.0
        return (cx - ox) / s, (cy - oy) / s

    def _crop_screen_rect(self, draft: DraftSticker) -> Tuple[float, float, float, float]:
        ox, oy = self._display_offset
        s = self._display_scale or 1.0
        l, t, r, b = draft.crop_rect
        cw, ch = float(draft.canvas_w), float(draft.canvas_h)
        return ox + l * cw * s, oy + t * ch * s, ox + r * cw * s, oy + b * ch * s

    def _hit_crop_handle(self, draft: DraftSticker, cx: float, cy: float) -> int:
        x0, y0, x1, y1 = self._crop_screen_rect(draft)
        pts = [(x0, y0), (x1, y0), (x1, y1), (x0, y1)]
        for i, (hx, hy) in enumerate(pts):
            if abs(cx - hx) <= 10 and abs(cy - hy) <= 10:
                return i
        return -1

    def _hit_layer_handle(self, layer: EditorLayer, draft: DraftSticker, cx: float, cy: float) -> int:
        ox, oy = self._display_offset
        s = self._display_scale or 1.0
        corners = layer.mapped_corners(float(draft.canvas_w), float(draft.canvas_h))
        for i, (lx, ly) in enumerate(corners):
            hx, hy = ox + lx * s, oy + ly * s
            if abs(cx - hx) <= 12 and abs(cy - hy) <= 12:
                return i
        return -1

    def _layer_at(self, draft: DraftSticker, cx: float, cy: float) -> Optional[EditorLayer]:
        ix, iy = self._canvas_to_image_pt(draft, cx, cy)
        for layer in reversed(draft.layers):
            if layer.locked:
                continue
            if layer.contains(ix, iy, float(draft.canvas_w), float(draft.canvas_h), pad=8.0):
                return layer
        return None

    def _draw_canvas(self) -> None:
        canvas = self.preview_canvas
        try:
            canvas.delete("all")
            cw = max(1, canvas.winfo_width())
            ch = max(1, canvas.winfo_height())
        except tk.TclError:
            return
        draft = self.selected
        if draft is None:
            canvas.create_text(cw // 2, ch // 2, text="Select images to see the sticker editor", fill=theme.TEXT_FAINT, font=font(10))
            return
        self._ensure_editor_state(draft)
        # checkerboard
        tile = 18
        for y in range(0, ch, tile):
            for x in range(0, cw, tile):
                color = "#282828" if ((x // tile + y // tile) % 2 == 0) else "#1c1c1c"
                canvas.create_rectangle(x, y, x + tile, y + tile, fill=color, outline=color)

        img = draft.render_canvas()
        scale = min((cw - 24) / img.width, (ch - 24) / img.height)
        scale = max(0.05, scale)
        dw, dh = max(1, int(img.width * scale)), max(1, int(img.height * scale))
        ox, oy = (cw - dw) // 2, (ch - dh) // 2
        self._display_scale = scale
        self._display_offset = (ox, oy)
        disp = img.resize((dw, dh), Image.LANCZOS)
        photo = ImageTk.PhotoImage(disp, master=self)
        self._canvas_image_ref = photo
        canvas.create_image(ox, oy, image=photo, anchor="nw")

        # crop overlay dim
        l, t, r, b = draft.crop_rect
        x0, y0, x1, y1 = ox + l * dw, oy + t * dh, ox + r * dw, oy + b * dh
        dim = "#000000"
        # stipple not great; use semi-opaque approximation by dark rectangles around
        canvas.create_rectangle(ox, oy, ox + dw, y0, fill=dim, outline="", stipple="gray50")
        canvas.create_rectangle(ox, y1, ox + dw, oy + dh, fill=dim, outline="", stipple="gray50")
        canvas.create_rectangle(ox, y0, x0, y1, fill=dim, outline="", stipple="gray50")
        canvas.create_rectangle(x1, y0, ox + dw, y1, fill=dim, outline="", stipple="gray50")
        canvas.create_rectangle(x0, y0, x1, y1, outline="#FFFFFF", width=2)
        for hx, hy in ((x0, y0), (x1, y0), (x1, y1), (x0, y1)):
            canvas.create_rectangle(hx - 6, hy - 6, hx + 6, hy + 6, fill="#FFFFFF", outline="#333333")

        # active layer handles
        active = self._active_layer(draft)
        if active is not None and not active.locked:
            corners = active.mapped_corners(float(draft.canvas_w), float(draft.canvas_h))
            pts = []
            for lx, ly in corners:
                pts.extend([ox + lx * scale, oy + ly * scale])
            canvas.create_polygon(*pts, outline=theme.CYAN, fill="", width=2)
            for i in range(0, 8, 2):
                hx, hy = pts[i], pts[i + 1]
                canvas.create_rectangle(hx - 6, hy - 6, hx + 6, hy + 6, fill="#FFFFFF", outline=theme.CYAN)

    # -- interactions ------------------------------------------------------
    def _on_canvas_press(self, event: Any) -> None:
        draft = self.selected
        if draft is None:
            return
        self._ensure_editor_state(draft)
        cx, cy = float(event.x), float(event.y)
        # crop handles first
        ch = self._hit_crop_handle(draft, cx, cy)
        if ch >= 0:
            self._drag_mode = "crop-handle"
            self._drag_handle = ch
            self._drag_start = (cx, cy)
            self._drag_start_crop = draft.crop_rect
            return
        active = self._active_layer(draft)
        if active is not None and not active.locked:
            lh = self._hit_layer_handle(active, draft, cx, cy)
            if lh >= 0:
                self._drag_mode = "layer-handle"
                self._drag_handle = lh
                self._drag_start = (cx, cy)
                ix, iy = self._canvas_to_image_pt(draft, cx, cy)
                center = active.center(float(draft.canvas_w), float(draft.canvas_h))
                self._drag_start_layer = {
                    "x": active.x, "y": active.y, "scale": active.scale, "rotation": active.rotation,
                    "cx": center[0], "cy": center[1],
                    "dist": max(1.0, math.hypot(ix - center[0], iy - center[1])),
                    "angle": math.atan2(iy - center[1], ix - center[0]),
                }
                return
        hit = self._layer_at(draft, cx, cy)
        if hit is not None:
            self._active_layer_uid = hit.uid
            self._drag_mode = "layer-move"
            self._drag_start = (cx, cy)
            self._drag_start_layer = {"x": hit.x, "y": hit.y}
            self._sync_text_controls()
            self._draw_canvas()
            return
        # crop drag if inside crop
        x0, y0, x1, y1 = self._crop_screen_rect(draft)
        if x0 <= cx <= x1 and y0 <= cy <= y1:
            self._active_layer_uid = ""
            self._drag_mode = "crop-move"
            self._drag_start = (cx, cy)
            self._drag_start_crop = draft.crop_rect
            self._sync_text_controls()
            self._draw_canvas()
            return
        self._active_layer_uid = ""
        self._drag_mode = ""
        self._sync_text_controls()
        self._draw_canvas()

    def _on_canvas_drag(self, event: Any) -> None:
        draft = self.selected
        if draft is None or not self._drag_mode:
            return
        cx, cy = float(event.x), float(event.y)
        s = self._display_scale or 1.0
        if self._drag_mode == "crop-move":
            dx = (cx - self._drag_start[0]) / s / draft.canvas_w
            dy = (cy - self._drag_start[1]) / s / draft.canvas_h
            l, t, r, b = self._drag_start_crop
            w, h = r - l, b - t
            nl = max(0.0, min(1.0 - w, l + dx))
            nt = max(0.0, min(1.0 - h, t + dy))
            draft.crop_rect = (nl, nt, nl + w, nt + h)
            self._draw_canvas()
            return
        if self._drag_mode == "crop-handle":
            dx = (cx - self._drag_start[0]) / s / draft.canvas_w
            dy = (cy - self._drag_start[1]) / s / draft.canvas_h
            l, t, r, b = self._drag_start_crop
            if self._drag_handle == 0: l, t = l + dx, t + dy
            elif self._drag_handle == 1: r, t = r + dx, t + dy
            elif self._drag_handle == 2: r, b = r + dx, b + dy
            elif self._drag_handle == 3: l, b = l + dx, b + dy
            if r - l < 0.05:
                if self._drag_handle in (0, 3): l = r - 0.05
                else: r = l + 0.05
            if b - t < 0.05:
                if self._drag_handle in (0, 1): t = b - 0.05
                else: b = t + 0.05
            l = max(0.0, min(1.0 - 0.05, l)); t = max(0.0, min(1.0 - 0.05, t))
            r = max(l + 0.05, min(1.0, r)); b = max(t + 0.05, min(1.0, b))
            draft.crop_rect = (l, t, r, b)
            self._draw_canvas()
            return
        active = self._active_layer(draft)
        if active is None or active.locked or not self._drag_start_layer:
            return
        if self._drag_mode == "layer-move":
            dx = (cx - self._drag_start[0]) / s / draft.canvas_w
            dy = (cy - self._drag_start[1]) / s / draft.canvas_h
            active.x = self._drag_start_layer["x"] + dx
            active.y = self._drag_start_layer["y"] + dy
            self._draw_canvas()
            return
        if self._drag_mode == "layer-handle":
            ix, iy = self._canvas_to_image_pt(draft, cx, cy)
            center_x = self._drag_start_layer["cx"]
            center_y = self._drag_start_layer["cy"]
            dist = max(1.0, math.hypot(ix - center_x, iy - center_y))
            angle = math.atan2(iy - center_y, ix - center_x)
            start_dist = max(1.0, float(self._drag_start_layer["dist"]))
            start_angle = float(self._drag_start_layer["angle"])
            active.scale = max(0.05, float(self._drag_start_layer["scale"]) * (dist / start_dist))
            active.rotation = float(self._drag_start_layer["rotation"]) + math.degrees(angle - start_angle)
            self._draw_canvas()

    def _on_canvas_release(self, _event: Any = None) -> None:
        if self._drag_mode:
            draft = self.selected
            if draft is not None:
                self._export_draft(draft)
                self._render_list()
        self._drag_mode = ""
        self._drag_handle = -1
        self._drag_start_layer = None

    def _on_canvas_double(self, event: Any) -> None:
        draft = self.selected
        if draft is None:
            return
        cx, cy = float(event.x), float(event.y)
        hit = self._layer_at(draft, cx, cy)
        if isinstance(hit, EditorTextLayer):
            self._active_layer_uid = hit.uid
            self._sync_text_controls()
            self._draw_canvas()
            try:
                self.text_entry.focus_set()
                self.text_entry.selection_range(0, "end")
            except Exception:
                pass

    # -- text layer controls -----------------------------------------------
    def _add_text_layer(self) -> None:
        draft = self.selected
        if draft is None:
            toast(self, "Select a sticker first", "warn")
            return
        text = self.text_var.get().strip() or "Text"
        layer = EditorTextLayer(text=text, color="#FFFFFF", style_mode=self.style_var.get() or TEXT_STYLE_OUTLINE, base_text_size=42)
        _measure_text_layer(layer)
        self._fit_text_scale(draft, layer)
        layer.x, layer.y = 0.5, 0.5
        draft.layers.append(layer)
        self._active_layer_uid = layer.uid
        self.text_var.set(text)
        self._export_draft(draft)
        self._render_all()

    def _add_image_layer(self) -> None:
        draft = self.selected
        if draft is None:
            toast(self, "Select a sticker first", "warn")
            return
        path = filedialog.askopenfilename(parent=self, title="Choose image layer", filetypes=[("Images", "*.png *.webp *.jpg *.jpeg *.gif"), ("All files", "*.*")])
        if not path:
            return
        layer_draft = _read_upload_file(path)
        if layer_draft is None:
            toast(self, "Could not read that image", "error")
            return
        try:
            with Image.open(io.BytesIO(layer_draft.data)) as opened:
                img = opened.convert("RGBA")
        except Exception:
            toast(self, "Could not read that image", "error")
            return
        layer = EditorImageLayer(image=img, source_bytes=layer_draft.data, source_mime=layer_draft.mime)
        layer.width, layer.height = float(img.width), float(img.height)
        self._fit_layer_to_canvas(draft, layer, 0.45)
        draft.layers.append(layer)
        self._active_layer_uid = layer.uid
        self._export_draft(draft)
        self._render_all()

    def _delete_active_layer(self) -> None:
        draft = self.selected
        if draft is None:
            return
        active = self._active_layer(draft)
        if active is None or active.locked:
            toast(self, "Select a text or image layer to delete", "warn")
            return
        draft.layers = [l for l in draft.layers if l.uid != active.uid]
        self._active_layer_uid = ""
        self._export_draft(draft)
        self._render_all()

    def _commit_text(self) -> None:
        draft = self.selected
        if draft is None:
            return
        active = self._active_layer(draft)
        text = self.text_var.get().strip()
        if not isinstance(active, EditorTextLayer):
            if text:
                self._add_text_layer()
            return
        if not text:
            return
        active.text = text
        active.style_mode = self.style_var.get() or TEXT_STYLE_OUTLINE
        _measure_text_layer(active)
        self._export_draft(draft)
        self._render_all()

    def _on_text_style(self) -> None:
        draft = self.selected
        active = self._active_layer(draft)
        if isinstance(active, EditorTextLayer):
            active.style_mode = self.style_var.get() or TEXT_STYLE_OUTLINE
            self._export_draft(draft)
            self._render_all()

    def _set_text_color(self, color: str) -> None:
        draft = self.selected
        active = self._active_layer(draft)
        if isinstance(active, EditorTextLayer):
            active.color = color
            self._export_draft(draft)
            self._render_all()

    def _sync_text_controls(self) -> None:
        draft = self.selected
        active = self._active_layer(draft) if draft else None
        self._updating = True
        try:
            if isinstance(active, EditorTextLayer):
                self.text_var.set(active.text)
                self.style_var.set(active.style_mode)
                self.active_layer_label.configure(text=f"Active text layer: {active.text[:24]}")
            elif isinstance(active, EditorImageLayer):
                self.active_layer_label.configure(text="Active image layer")
            else:
                self.active_layer_label.configure(text="No active layer")
        finally:
            self._updating = False

    # -- meta --------------------------------------------------------------
    def _on_meta(self, _event=None) -> None:
        draft = self.selected
        if draft is None or self._updating:
            return
        draft.emoji = self.emoji_var.get()
        draft.keywords = self.keywords_var.get()
        self._render_list()

    # -- render/export -----------------------------------------------------
    def _export_draft(self, draft: DraftSticker) -> None:
        self._ensure_editor_state(draft)
        img = draft.render_canvas()
        l, t, r, b = draft.crop_rect
        x0 = max(0, int(l * draft.canvas_w))
        y0 = max(0, int(t * draft.canvas_h))
        x1 = min(draft.canvas_w, int(r * draft.canvas_w))
        y1 = min(draft.canvas_h, int(b * draft.canvas_h))
        if x1 <= x0 + 1: x1 = min(draft.canvas_w, x0 + 2)
        if y1 <= y0 + 1: y1 = min(draft.canvas_h, y0 + 2)
        cropped = img.crop((x0, y0, x1, y1)).resize((512, 512), Image.LANCZOS)
        out = io.BytesIO()
        cropped.save(out, format="WEBP", quality=95, method=6)
        draft.edited_bytes = out.getvalue()
        draft.edited_mime = "image/webp"

    def _render_all(self) -> None:
        if self.editing:
            total = len(self.existing) + len(self.drafts)
            self.count_label.configure(text=f"{len(self.existing)} existing + {len(self.drafts)} new / {MAX_PACK_STICKERS} ({total})")
        else:
            self.count_label.configure(text=f"{len(self.drafts)} / {MAX_PACK_STICKERS}")
        if self.drafts and not any(d.uid == self.selected_id for d in self.drafts):
            self.selected_id = self.drafts[0].uid
        draft = self.selected
        if draft is not None:
            self._ensure_editor_state(draft)
        self._render_existing()
        self._render_list()
        self._sync_text_controls()
        self._sync_meta_controls()
        self._draw_canvas()

    def _sync_meta_controls(self) -> None:
        draft = self.selected
        self._updating = True
        try:
            self.emoji_var.set(draft.emoji if draft else "")
            self.keywords_var.set(draft.keywords if draft else "")
        finally:
            self._updating = False

    @staticmethod
    def _clear(frame: tk.Frame) -> None:
        try:
            for child in frame.winfo_children():
                child.destroy()
        except tk.TclError:
            pass

    def _thumb(self, draft: DraftSticker):
        try:
            data, _mime = draft.rendered()
            image = Image.open(io.BytesIO(data))
            image.load()
            image.thumbnail((92, 72), Image.LANCZOS)
            photo = ImageTk.PhotoImage(image.convert("RGBA"), master=self)
            draft.thumb = photo
            return photo
        except Exception:
            return None

    def _render_list(self) -> None:
        frame = self.list_body
        self._clear(frame)
        if not self.drafts:
            message = "No new images yet. Add images, a ZIP or a folder above." if self.editing else "No images yet. Add images, a ZIP or a folder above."
            tk.Label(frame, text=message, bg=theme.SURFACE, fg=theme.TEXT_MUTED, font=font(9), anchor="w", justify="left", wraplength=320).pack(padx=8, pady=14)
            return
        for index, draft in enumerate(self.drafts):
            row = tk.Frame(frame, bg=theme.SURFACE_RAISED if draft.uid == self.selected_id else theme.SURFACE, highlightbackground=theme.PURPLE if draft.uid == self.selected_id else theme.BORDER, highlightthickness=1)
            row.pack(fill="x", pady=3, padx=4)
            photo = self._thumb(draft)
            if photo is not None:
                tk.Label(row, image=photo, bg=row["bg"]).pack(side="left", padx=4, pady=4)
            tk.Label(row, text=f"{draft.emoji or _FALLBACK_EMOJI} {draft.name[:18]}", bg=row["bg"], fg=theme.TEXT, font=font(9), anchor="w", width=20).pack(side="left", fill="x", expand=True)
            HoverButton(row, text="‹", command=lambda i=index: self._move(i, -1), variant="ghost", padx=5, pady=2, size=10).pack(side="left")
            HoverButton(row, text="›", command=lambda i=index: self._move(i, 1), variant="ghost", padx=5, pady=2, size=10).pack(side="left")
            HoverButton(row, text="×", command=lambda i=index: self._remove(i), variant="ghost", padx=5, pady=2, size=10).pack(side="left")
            row.bind("<Button-1>", lambda _e, uid=draft.uid: self._select(uid))

    def _select(self, uid: str) -> None:
        if self.selected_id == uid:
            return
        self.selected_id = uid
        self._active_layer_uid = ""
        self._render_all()

    def _move(self, index: int, delta: int) -> None:
        target = index + delta
        if not (0 <= target < len(self.drafts)):
            return
        self.drafts[index], self.drafts[target] = self.drafts[target], self.drafts[index]
        self._render_all()

    def _remove(self, index: int) -> None:
        self.drafts.pop(index)
        self._render_all()

    # -- existing pack management -----------------------------------------
    def _set_progress(self, text: str) -> None:
        try:
            self.progress_label.configure(text=text)
        except (tk.TclError, AttributeError):
            pass

    def _queue_progress(self, text: str) -> None:
        try:
            self.after(0, lambda value=text: self._set_progress(value))
        except (tk.TclError, RuntimeError):
            pass

    def _load_existing(self) -> None:
        if not self.editing:
            return
        self._set_progress("Loading pack…")

        def work():
            try:
                return fetch_pack(self.pack_id)
            except Exception as exc:
                return exc

        def done(result) -> None:
            if isinstance(result, Exception):
                toast(self, f"Could not load this pack: {result}", "error")
                self.existing = []
            elif isinstance(result, list):
                self.existing = result
            self._set_progress("")
            self._render_all()

        self._run(work, done)

    def _render_existing(self) -> None:
        frame = self.existing_body
        self._clear(frame)
        if not self.editing:
            return
        if not self.existing:
            tk.Label(frame, text="This pack has no stickers yet.", bg=theme.SURFACE, fg=theme.TEXT_MUTED, font=font(9), anchor="w").pack(fill="x", padx=6, pady=4)
            return
        for row in self.existing:
            item = tk.Frame(frame, bg=theme.SURFACE_RAISED, highlightbackground=theme.BORDER, highlightthickness=1)
            item.pack(fill="x", pady=2)
            tk.Label(item, text=f"{row.get('emoji') or _FALLBACK_EMOJI}  {row.get('id', '')[:32]}", bg=theme.SURFACE_RAISED, fg=theme.TEXT, font=font(9), anchor="w").pack(side="left", fill="x", expand=True, padx=8, pady=6)
            HoverButton(item, text="Remove", command=lambda sticker_id=row.get("id", ""): self._remove_existing(sticker_id), variant="ghost", padx=10, pady=5, size=9).pack(side="right")

    def _remove_existing(self, sticker_id: str) -> None:
        if self.busy or not sticker_id:
            return
        self.busy = True
        self._set_progress("Removing sticker…")

        def work():
            try:
                return api.delete_sticker(sticker_id)
            except Exception as exc:
                return exc

        def done(result) -> None:
            self.busy = False
            if isinstance(result, Exception):
                toast(self, f"Could not remove sticker: {result}", "error")
                self._set_progress("")
                return
            ok, payload = result
            if not ok:
                message = payload.get("error") if isinstance(payload, dict) else payload
                toast(self, str(message or "Could not remove sticker"), "error")
                self._set_progress("")
                return
            toast(self, "Sticker removed", "ok")
            self._load_existing()
            if self.on_changed is not None:
                self.on_changed()

        self._run(work, done)

    def _delete_pack(self) -> None:
        if self.busy or not self.pack_id:
            return
        if not messagebox.askyesno(
            "Delete sticker pack",
            "Delete this sticker pack? This removes the pack and its stickers for everyone. This cannot be undone.",
            parent=self,
        ):
            return
        self.busy = True
        self._set_progress("Deleting pack…")

        def work():
            try:
                return api.delete_sticker_pack(self.pack_id)
            except Exception as exc:
                return exc

        def done(result) -> None:
            self.busy = False
            if isinstance(result, Exception):
                toast(self, f"Could not delete pack: {result}", "error")
                self._set_progress("")
                return
            ok, payload = result
            if not ok:
                message = payload.get("error") if isinstance(payload, dict) else payload
                toast(self, str(message or "Could not delete pack"), "error")
                self._set_progress("")
                return
            try:
                local_hides.restore_pack(self.pack_id)
            except Exception:
                pass
            toast(self, "Sticker pack deleted", "ok")
            if self.on_changed is not None:
                try:
                    self.on_changed()
                except Exception:
                    pass
            try:
                self.destroy()
            except tk.TclError:
                pass

        self._run(work, done)

    def _add_to_pack(self) -> None:
        if self.busy:
            return
        if not self.drafts:
            toast(self, "Add at least one new sticker first", "warn")
            return
        if len(self.existing) + len(self.drafts) > MAX_PACK_STICKERS:
            toast(self, f"A pack can contain at most {MAX_PACK_STICKERS} stickers", "warn")
            return
        try:
            entries = [draft.to_entry() for draft in self.drafts]
        except Exception as exc:
            toast(self, f"Could not prepare a sticker: {exc}", "error")
            return
        if any(len(entry["data"]) > MAX_UPLOAD_BYTES for entry in entries):
            toast(self, "One sticker is larger than 5 MB after editing", "error")
            return
        self.busy = True
        self._set_progress("Preparing stickers…")
        count = len(entries)

        def work():
            uploaded = 0
            for index, entry in enumerate(entries, 1):
                self._queue_progress(f"Adding sticker {index} of {count}…")
                keywords = entry.get("keywords") or ""
                if isinstance(keywords, (list, tuple)):
                    keyword_text = ",".join(str(part).strip() for part in keywords if str(part).strip())
                else:
                    keyword_text = str(keywords)
                try:
                    result = api.upload_sticker(entry["data"], entry["name"], entry["mime"], pack_id=self.pack_id, emoji=entry.get("emoji", ""), keywords=keyword_text)
                except Exception as exc:
                    return uploaded, exc
                ok, payload = result
                if not ok:
                    message = payload.get("error") if isinstance(payload, dict) else payload
                    return uploaded, RuntimeError(str(message or "Upload failed"))
                uploaded += 1
            return uploaded, None

        def done(result) -> None:
            self.busy = False
            if isinstance(result, Exception):
                uploaded, error = 0, result
            else:
                uploaded, error = result
            if uploaded:
                self.drafts = self.drafts[uploaded:]
                self._load_existing()
                if self.on_changed is not None:
                    self.on_changed()
            if isinstance(error, Exception):
                toast(self, f"Could not add all stickers: {error}", "error")
                self._set_progress("")
            else:
                toast(self, f"Added {uploaded} sticker{'s' if uploaded != 1 else ''}", "ok")
            self._render_all()

        self._run(work, done)

    def _create_pack(self) -> None:
        if self.editing:
            self._add_to_pack()
            return
        if self.busy:
            return
        if len(self.drafts) < 2:
            toast(self, "Create a pack with at least two stickers", "warn")
            return
        pack_name = self.pack_name.get().strip()
        if not pack_name:
            toast(self, "Give the pack a name", "warn")
            return
        try:
            entries = [draft.to_entry() for draft in self.drafts]
        except Exception as exc:
            toast(self, f"Could not prepare a sticker: {exc}", "error")
            return
        if any(len(entry["data"]) > MAX_UPLOAD_BYTES for entry in entries):
            toast(self, "One sticker is larger than 5 MB after editing", "error")
            return

        def work():
            return api.upload_sticker_pack(entries, pack_name, self.description.get().strip())

        self.busy = True

        def done(result) -> None:
            self.busy = False
            if isinstance(result, Exception):
                toast(self, f"Could not create pack: {result}", "error")
                return
            ok, payload = result
            if not ok:
                message = payload.get("error") if isinstance(payload, dict) else payload
                toast(self, str(message or "Could not create pack"), "error")
                return
            pack_id = ""
            pack = payload.get("pack") if isinstance(payload, dict) else None
            if isinstance(pack, dict):
                pack_id = _text(pack.get("id") or pack.get("packId"))
            toast(self, "Sticker pack created", "ok")
            self.result = payload
            self.destroy()
            if self.on_created is not None and pack_id:
                self.on_created(pack_id)

        self._run(work, done)


class StickerActionsDialog(_AsyncDialogMixin, ModalDialog):
    """Sticker action sheet: preview, save/hide locally, and delete owned stickers."""

    def __init__(
        self,
        parent,
        sticker: Dict[str, Any],
        on_changed: Optional[Callable[[], None]] = None,
        on_send: Optional[Callable[[], None]] = None,
        can_delete: bool = False,
    ) -> None:
        self.sticker = _normalise_sticker(sticker)
        self.on_changed = on_changed
        self.on_send = on_send
        self.can_delete = bool(can_delete)
        self.saved = saved_stickers.is_saved(self.sticker.get("id", ""))
        self.hidden = local_hides.is_sticker_hidden(self.sticker.get("id", ""))
        super().__init__(parent, "Sticker", width=420, height=480, modal=True)
        self._build_form()
        self._load_preview(self.preview, self.sticker)

    def _build_form(self) -> None:
        self.preview = tk.Label(
            self.body, text="Loading…", bg=theme.PANEL, fg=theme.TEXT_FAINT, font=font(9)
        )
        self.preview.pack(fill="both", expand=True)
        sticker_id = self.sticker.get("id", "")
        emoji = self.sticker.get("emoji") or _FALLBACK_EMOJI
        tk.Label(
            self.body, text=f"{emoji}  {sticker_id[:28]}", bg=theme.PANEL, fg=theme.TEXT,
            font=font(11, "bold"), anchor="w",
        ).pack(fill="x", pady=(8, 2))
        tk.Label(
            self.body,
            text="Saved stickers stay on this device and appear in the Saved pack in the picker.",
            bg=theme.PANEL, fg=theme.TEXT_MUTED, font=font(8), anchor="w", justify="left", wraplength=380,
        ).pack(fill="x", pady=(0, 10))

        actions = tk.Frame(self.body, bg=theme.PANEL)
        actions.pack(fill="x")
        if self.on_send is not None:
            HoverButton(actions, text="Send", command=self.on_send, variant="primary", padx=14, pady=6).pack(
                side="left", padx=(0, 8)
            )
        self.save_button = HoverButton(
            actions, text=self._save_label(), command=self._toggle_saved,
            variant="primary" if not self.saved else "secondary", padx=14, pady=6,
        )
        self.save_button.pack(side="left", padx=(0, 8))
        HoverButton(actions, text="Close", command=self.destroy, variant="ghost", padx=14, pady=6).pack(
            side="left"
        )

        hide_row = tk.Frame(self.body, bg=theme.PANEL)
        hide_row.pack(fill="x", pady=(4, 0))
        self.hide_button = HoverButton(
            hide_row, text=self._hide_label(), command=self._toggle_hidden,
            variant="ghost", padx=10, pady=5, size=9,
        )
        self.hide_button.pack(side="left")
        tk.Label(
            hide_row,
            text="Hiding only affects this device; nobody else sees the change.",
            bg=theme.PANEL, fg=theme.TEXT_FAINT, font=font(8), anchor="w", justify="left",
            wraplength=240,
        ).pack(side="left", fill="x", expand=True, padx=(8, 0))

        if self.can_delete:
            delete_row = tk.Frame(self.body, bg=theme.PANEL)
            delete_row.pack(fill="x", pady=(4, 0))
            HoverButton(
                delete_row, text="Delete sticker", command=self._delete_sticker,
                variant="danger", padx=10, pady=5, size=9,
            ).pack(side="left")
            tk.Label(
                delete_row,
                text="Deletes this sticker from the pack for everyone.",
                bg=theme.PANEL, fg=theme.TEXT_FAINT, font=font(8), anchor="w", justify="left",
                wraplength=240,
            ).pack(side="left", fill="x", expand=True, padx=(8, 0))

    def _save_label(self) -> str:
        return "Remove from Favorites" if self.saved else "Add to Favorites"

    def _hide_label(self) -> str:
        return "Restore on this device" if self.hidden else "Delete on this device"

    def _update_hide_button(self) -> None:
        try:
            self.hide_button.configure(text=self._hide_label())
        except tk.TclError:
            pass

    def _toggle_hidden(self) -> None:
        sticker_id = self.sticker.get("id", "")
        if not sticker_id:
            return
        if self.hidden:
            local_hides.restore_sticker(sticker_id)
            self.hidden = False
            toast(self, "Sticker restored on this device", "ok")
        else:
            local_hides.hide_sticker(sticker_id)
            self.hidden = True
            toast(self, "Sticker deleted from this device only", "info")
        self._update_hide_button()
        _notify_picker_refresh(self.on_changed)

    def _delete_sticker(self) -> None:
        sticker_id = str(self.sticker.get("id") or "").strip()
        if not sticker_id:
            return
        if not messagebox.askyesno("Delete sticker", "Delete this sticker from the pack? This cannot be undone.", parent=self):
            return

        def work():
            try:
                return api.delete_sticker(sticker_id)
            except Exception as exc:
                return exc

        def done(result) -> None:
            if isinstance(result, Exception):
                toast(self, f"Could not delete sticker: {result}", "error")
                return
            ok, payload = result
            if not ok:
                message = payload.get("error") if isinstance(payload, dict) else payload
                toast(self, str(message or "Could not delete sticker"), "error")
                return
            try:
                saved_stickers.remove(sticker_id)
            except Exception:
                pass
            try:
                local_hides.restore_sticker(sticker_id)
            except Exception:
                pass
            toast(self, "Sticker deleted", "ok")
            remove_sticker_from_open_pickers(sticker_id)
            if callable(self.on_changed):
                try:
                    self.on_changed()
                except Exception:
                    pass
            try:
                self.destroy()
            except tk.TclError:
                pass

        self._run(work, done)

    def _update_save_button(self) -> None:
        try:
            self.save_button.configure(text=self._save_label())
        except tk.TclError:
            pass

    def _load_preview(self, label: tk.Label, sticker: Dict[str, str]) -> None:
        sticker_id = sticker.get("id", "")

        def work():
            try:
                local = saved_stickers.path(sticker_id)
                if local:
                    with open(local, "rb") as handle:
                        return handle.read()
            except OSError:
                pass
            return api.get_sticker_bytes(sticker_id)

        def done(result) -> None:
            if self._closed or not isinstance(result, (bytes, bytearray)) or not result:
                return
            try:
                image = Image.open(io.BytesIO(result))
                image.load()
                image.thumbnail((300, 260), Image.LANCZOS)
                photo = ImageTk.PhotoImage(image.convert("RGBA"), master=self)
                if label.winfo_exists():
                    label.configure(image=photo, text="")
                    label.image = photo
            except Exception:
                pass

        self._run(work, done)

    def _toggle_saved(self) -> None:
        sticker_id = self.sticker.get("id", "")
        if not sticker_id:
            return
        if self.saved:
            saved_stickers.remove(sticker_id)
            self.saved = False
            self._update_save_button()
            toast(self, "Removed from your saved stickers", "info")
            _notify_picker_refresh(self.on_changed)
            return

        def work():
            try:
                local = saved_stickers.path(sticker_id)
                if local:
                    with open(local, "rb") as handle:
                        return handle.read()
            except OSError:
                pass
            return api.get_sticker_bytes(sticker_id)

        def done(result) -> None:
            if not isinstance(result, (bytes, bytearray)) or not result:
                toast(self, "Could not download that sticker", "error")
                return
            saved_stickers.save(self.sticker, bytes(result))
            self.saved = True
            self._update_save_button()
            toast(self, "Saved to your stickers", "ok")
            _notify_picker_refresh(self.on_changed)

        self._run(work, done)


class SavedStickersDialog(_AsyncDialogMixin, ModalDialog):
    """Simple manager for the local favourites tray."""

    def __init__(self, parent, on_changed: Optional[Callable[[], None]] = None) -> None:
        self.on_changed = on_changed
        super().__init__(parent, "Manage saved stickers", width=520, height=430, modal=True)
        self.list_frame = ScrollFrame(self.body, bg=theme.PANEL)
        self.list_frame.pack(fill="both", expand=True)
        self._render()
        self.add_button("Done", self.destroy, "primary")

    def _render(self) -> None:
        self._clear(self.list_frame.body)
        rows = saved_stickers.load()
        if not rows:
            tk.Label(
                self.list_frame.body, text="No saved stickers yet. Tap a sticker in a chat to save it here.",
                bg=theme.PANEL, fg=theme.TEXT_MUTED, font=font(9), anchor="w", wraplength=450,
            ).pack(pady=20)
            return
        for row in rows:
            item = tk.Frame(
                self.list_frame.body, bg=theme.SURFACE, highlightbackground=theme.BORDER,
                highlightthickness=1,
            )
            item.pack(fill="x", pady=3)
            label = tk.Label(
                item,
                text=f"{row.get('emoji') or _FALLBACK_EMOJI}  {row['id'][:42]}",
                bg=theme.SURFACE, fg=theme.TEXT, font=font(9), anchor="w",
            )
            label.pack(side="left", fill="x", expand=True, padx=10, pady=8)

            def remove(sticker_id: str = row["id"]) -> None:
                saved_stickers.remove(sticker_id)
                self._render()
                _notify_picker_refresh(self.on_changed)

            HoverButton(item, text="Remove", command=remove, variant="ghost", padx=10, pady=6, size=9).pack(
                side="right"
            )

    @staticmethod
    def _clear(frame: tk.Frame) -> None:
        try:
            for child in frame.winfo_children():
                child.destroy()
        except tk.TclError:
            pass


class HiddenStickersDialog(_AsyncDialogMixin, ModalDialog):
    """Restore packs/stickers hidden on this device."""

    def __init__(self, parent, on_changed: Optional[Callable[[], None]] = None) -> None:
        self.on_changed = on_changed
        super().__init__(parent, "Hidden stickers", width=560, height=460, modal=True)
        self.list_frame = ScrollFrame(self.body, bg=theme.PANEL)
        self.list_frame.pack(fill="both", expand=True)
        self._render()
        HoverButton(self.body, text="Restore all", command=self._restore_all, variant="secondary", padx=12, pady=6).pack(
            side="left", pady=(10, 0)
        )
        self.add_button("Done", self.destroy, "primary")

    def _changed(self) -> None:
        self._render()
        _notify_picker_refresh(self.on_changed)

    def _render(self) -> None:
        self._clear(self.list_frame.body)
        packs = local_hides.hidden_packs()
        stickers = local_hides.hidden_stickers()
        if not packs and not stickers:
            tk.Label(
                self.list_frame.body,
                text="Nothing is hidden on this device.",
                bg=theme.PANEL, fg=theme.TEXT_MUTED, font=font(9), anchor="w", wraplength=500,
            ).pack(padx=12, pady=18)
            return
        for pack_id in packs:
            row = tk.Frame(
                self.list_frame.body, bg=theme.SURFACE,
                highlightbackground=theme.BORDER, highlightthickness=1,
            )
            row.pack(fill="x", pady=3, padx=4)
            tk.Label(
                row, text=f"Pack  {pack_id[:48]}", bg=theme.SURFACE, fg=theme.TEXT,
                font=font(9), anchor="w",
            ).pack(side="left", fill="x", expand=True, padx=10, pady=8)
            HoverButton(
                row, text="Restore", command=lambda pid=pack_id: self._restore_pack(pid),
                variant="ghost", padx=10, pady=6, size=9,
            ).pack(side="right")
        for sticker_id in stickers:
            row = tk.Frame(
                self.list_frame.body, bg=theme.SURFACE,
                highlightbackground=theme.BORDER, highlightthickness=1,
            )
            row.pack(fill="x", pady=3, padx=4)
            tk.Label(
                row, text=f"Sticker  {sticker_id[:48]}", bg=theme.SURFACE, fg=theme.TEXT,
                font=font(9), anchor="w",
            ).pack(side="left", fill="x", expand=True, padx=10, pady=8)
            HoverButton(
                row, text="Restore", command=lambda sid=sticker_id: self._restore_sticker(sid),
                variant="ghost", padx=10, pady=6, size=9,
            ).pack(side="right")

    def _restore_pack(self, pack_id: str) -> None:
        local_hides.restore_pack(pack_id)
        toast(self, "Pack restored on this device", "ok")
        self._changed()

    def _restore_sticker(self, sticker_id: str) -> None:
        local_hides.restore_sticker(sticker_id)
        toast(self, "Sticker restored on this device", "ok")
        self._changed()

    def _restore_all(self) -> None:
        local_hides.clear_all()
        toast(self, "Everything restored on this device", "ok")
        self._changed()

    @staticmethod
    def _clear(frame: tk.Frame) -> None:
        try:
            for child in frame.winfo_children():
                child.destroy()
        except tk.TclError:
            pass


class StickerPickerDialog(_AsyncDialogMixin, ModalDialog):
    """Docked emoji/sticker pane with pack list, saved tray and upload."""

    def __init__(
        self,
        parent,
        app=None,
        on_select: Optional[Callable[[str, str, str], None]] = None,
        on_emoji: Optional[Callable[[str], None]] = None,
        modal: bool = True,
        initial_tab: int = 0,
    ) -> None:
        self.app = app
        self.on_select = on_select
        self.on_emoji = on_emoji
        self.result: Optional[Tuple[str, str]] = None
        self.selected_pack_id = SAVED_PACK_ID
        self._packs: List[Dict[str, Any]] = []
        self._pack_buttons: Dict[str, HoverButton] = {}
        self._tab_buttons: Dict[str, HoverButton] = {}
        self._preview_slots = threading.BoundedSemaphore(6)
        self._packs_loaded = False
        super().__init__(parent, "Emoji & Stickers", width=1080, height=720, modal=modal)
        self.resizable(True, True)
        self._build_picker()
        self._show_tab("emoji" if int(initial_tab or 0) == 0 else "stickers")
        _ACTIVE_PICKERS.add(self)

    def _on_destroy_event(self, event: Any = None) -> None:
        if event is not None and getattr(event, "widget", None) is not self:
            return
        _ACTIVE_PICKERS.discard(self)
        super()._on_destroy_event(event)

    # -- layout ------------------------------------------------------------
    def _build_picker(self) -> None:
        tabs = tk.Frame(self.body, bg=theme.PANEL)
        tabs.pack(fill="x", pady=(0, 10))
        for key, label in (("emoji", "Emoji"), ("stickers", "Stickers")):
            button = HoverButton(
                tabs, text=label, command=lambda value=key: self._show_tab(value),
                variant="nav", padx=20, pady=7, size=10, bold=True,
            )
            button.pack(side="left", padx=(0, 6))
            self._tab_buttons[key] = button
        tk.Label(
            tabs, text="One pane — emoji for text, stickers to send",
            bg=theme.PANEL, fg=theme.TEXT_FAINT, font=font(8), anchor="e",
        ).pack(side="right")

        self.emoji_tab = tk.Frame(self.body, bg=theme.PANEL)
        self.sticker_tab = tk.Frame(self.body, bg=theme.PANEL)
        self._build_emoji_tab()
        self._build_sticker_tab()

    def _build_emoji_tab(self) -> None:
        holder = ScrollFrame(self.emoji_tab, bg=theme.PANEL)
        holder.pack(fill="both", expand=True)
        body = holder.body
        for column in range(6):
            body.grid_columnconfigure(column, weight=1)
        for index, emoji in enumerate(EMOJI_ITEMS):
            label = tk.Label(
                body, text=emoji, bg=theme.PANEL, fg=theme.TEXT, font=font(26),
                cursor="hand2", padx=8, pady=6,
            )
            label.grid(row=index // 6, column=index % 6, padx=4, pady=4)

            def choose(_event=None, value=emoji) -> None:
                if self.on_emoji is not None:
                    try:
                        self.on_emoji(value)
                    except Exception:
                        pass

            label.bind("<Button-1>", choose)
            label.bind("<Enter>", lambda _e, w=label: w.configure(bg=theme.SURFACE_HOVER))
            label.bind("<Leave>", lambda _e, w=label: w.configure(bg=theme.PANEL))

    def _build_sticker_tab(self) -> None:
        header = tk.Frame(self.sticker_tab, bg=theme.PANEL)
        header.pack(fill="x", pady=(0, 4))
        tk.Label(
            header, text="Only your packs + saved stickers are shown",
            bg=theme.PANEL, fg=theme.TEXT_MUTED, font=font(9, "bold"), anchor="w",
        ).pack(side="left", fill="x", expand=True)
        self.edit_button = HoverButton(
            header, text="Edit this pack", command=self._open_pack_editor,
            variant="secondary", padx=10, pady=5, size=9,
        )
        self.edit_button.pack(side="right", padx=(0, 6))
        self.create_button = HoverButton(
            header, text="Create / manage stickers", command=self._open_creator,
            variant="secondary", padx=10, pady=5, size=9, bold=True,
        )
        self.create_button.pack(side="right")

        top = tk.Frame(self.sticker_tab, bg=theme.PANEL)
        top.pack(fill="x", pady=(0, 8))
        tk.Label(
            top, text="Tap to send · right-click a sticker to save or manage it",
            bg=theme.PANEL, fg=theme.TEXT_MUTED, font=font(8), anchor="w",
        ).pack(side="left", fill="x", expand=True)
        HoverButton(
            top, text="Hidden", command=self._manage_hidden,
            variant="ghost", padx=9, pady=5, size=9,
        ).pack(side="right", padx=(0, 6))
        HoverButton(
            top, text="Manage saved", command=self._manage_saved,
            variant="ghost", padx=9, pady=5, size=9,
        ).pack(side="right", padx=(0, 6))
        self.single_button = HoverButton(
            top, text="Add single", command=self._open_single,
            variant="ghost", padx=9, pady=5, size=9,
        )
        self.single_button.pack(side="right", padx=(0, 6))

        content = tk.Frame(self.sticker_tab, bg=theme.PANEL)
        content.pack(fill="both", expand=True)
        content.grid_columnconfigure(1, weight=1)
        content.grid_rowconfigure(0, weight=1)

        sidebar = tk.Frame(content, bg=theme.SURFACE, width=180)
        sidebar.grid(row=0, column=0, sticky="nsw", padx=(0, 10))
        sidebar.grid_propagate(False)
        tk.Label(
            sidebar, text="Packs", bg=theme.SURFACE, fg=theme.TEXT,
            font=font(10, "bold"), anchor="w",
        ).pack(fill="x", padx=10, pady=(10, 6))
        self.pack_frame = ScrollFrame(sidebar, bg=theme.SURFACE)
        self.pack_frame.pack(fill="both", expand=True, pady=(0, 8))

        right = tk.Frame(content, bg=theme.PANEL)
        right.grid(row=0, column=1, sticky="nsew")
        right.grid_columnconfigure(0, weight=1)
        right.grid_rowconfigure(2, weight=1)

        self.search_var = tk.StringVar(value="")
        self.search = tk.Entry(
            right, textvariable=self.search_var, bg=theme.SURFACE, fg=theme.TEXT,
            insertbackground=theme.TEXT, relief="flat", bd=0, highlightthickness=1,
            highlightbackground=theme.BORDER, highlightcolor=theme.PURPLE, font=font(10),
        )
        self.search.grid(row=0, column=0, sticky="ew", ipady=7, pady=(0, 8))
        self._search_placeholder = "Search stickers by name or emoji..."
        self.search.insert(0, self._search_placeholder)
        self.search.configure(fg=theme.TEXT_FAINT)
        self.search.bind("<FocusIn>", self._search_focus_in)
        self.search.bind("<FocusOut>", self._search_focus_out)
        self.search.bind("<KeyRelease>", self._on_search)

        self.status = tk.Label(
            right, text="Loading packs...", bg=theme.PANEL, fg=theme.TEXT_MUTED,
            font=font(9), anchor="w",
        )
        self.status.grid(row=1, column=0, sticky="ew", pady=(0, 6))
        self.grid_frame = ScrollFrame(right, bg=theme.PANEL)
        self.grid_frame.grid(row=2, column=0, sticky="nsew")
        self.grid_body = self.grid_frame.body
        for column in range(6):
            self.grid_body.grid_columnconfigure(column, weight=1, uniform="sticker")

        self.add_button("Close", self.destroy, "ghost")

    def _show_tab(self, key: str) -> None:
        for name, button in self._tab_buttons.items():
            try:
                button.set_selected(name == key)
            except tk.TclError:
                pass
        target = self.emoji_tab if key == "emoji" else self.sticker_tab
        target.pack(fill="both", expand=True)
        other = self.sticker_tab if key == "emoji" else self.emoji_tab
        other.pack_forget()
        # Catalogue traffic is only needed once the user actually opens the
        # Stickers tab; opening the emoji tab must stay instant.
        if key == "stickers" and not self._packs_loaded:
            self._packs_loaded = True
            self.after(20, self._load_packs)

    # -- search ------------------------------------------------------------
    def _search_focus_in(self, _event=None) -> None:
        if self.search_var.get() == self._search_placeholder:
            self.search.delete(0, "end")
            self.search.configure(fg=theme.TEXT)

    def _search_focus_out(self, _event=None) -> None:
        if not self.search_var.get().strip():
            self.search.insert(0, self._search_placeholder)
            self.search.configure(fg=theme.TEXT_FAINT)

    def _on_search(self, _event=None) -> None:
        pack = next((p for p in self._packs if p["id"] == self.selected_pack_id), None)
        if pack is not None and pack.get("stickers"):
            self._populate(pack["stickers"], pack.get("name", "Stickers"))

    # -- loading -----------------------------------------------------------
    def _set_status(self, text: str) -> None:
        try:
            self.status.configure(text=text)
        except tk.TclError:
            pass

    @staticmethod
    def _clear(frame: tk.Frame) -> None:
        try:
            for child in frame.winfo_children():
                child.destroy()
        except tk.TclError:
            pass

    def _load_packs(self, select_id: str = "") -> None:
        self._packs_loaded = True

        def work():
            return fetch_packs()

        def done(result) -> None:
            if self._closed:
                return
            server_packs: List[Dict[str, Any]] = []
            if isinstance(result, Exception):
                toast(self, f"Could not refresh sticker packs: {result}", "warn")
            elif isinstance(result, list):
                server_packs = result
            self._packs = [_saved_pack()] + server_packs
            self._render_pack_buttons()
            preferred = select_id or self.selected_pack_id
            if not any(pack["id"] == preferred for pack in self._packs):
                preferred = self._packs[0]["id"] if self._packs else SAVED_PACK_ID
            self._select_pack(preferred)

        self._run(work, done)

    def _render_pack_buttons(self) -> None:
        self._clear(self.pack_frame.body)
        self._pack_buttons = {}
        for pack in self._packs:
            count = len(pack.get("stickers") or [])
            label = f"{pack['name']} ({count})"
            button = HoverButton(
                self.pack_frame.body, text=label[:30],
                command=lambda pid=pack["id"]: self._select_pack(pid),
                variant="nav", anchor="w", padx=10, pady=7, size=9,
            )
            button.pack(fill="x", pady=2)
            button.bind(
                "<Button-3>",
                lambda event, pid=pack["id"], name=pack["name"]: self._pack_context_menu(event, pid, name),
            )
            self._pack_buttons[pack["id"]] = button
        for key, button in self._pack_buttons.items():
            try:
                button.set_selected(key == self.selected_pack_id)
            except tk.TclError:
                pass
        self._update_pack_actions()

    def _update_pack_actions(self) -> None:
        """Only offer add/edit controls for an owned, non-Saved pack."""
        pack = next((p for p in self._packs if p["id"] == self.selected_pack_id), None)
        editable = bool(
            pack and pack["id"] != SAVED_PACK_ID and _is_own_pack(pack)
        )
        for button in (getattr(self, "edit_button", None), getattr(self, "single_button", None)):
            if button is None:
                continue
            try:
                button.configure(state="normal" if editable else "disabled")
            except tk.TclError:
                pass

    def _pack_context_menu(self, event: Any, pack_id: str, name: str) -> None:
        if pack_id == SAVED_PACK_ID:
            return
        pack = next((p for p in self._packs if p["id"] == pack_id), None)
        owned = bool(pack and _is_own_pack(pack))
        menu = tk.Menu(self, tearoff=0, bg=theme.SURFACE, fg=theme.TEXT, activebackground=theme.PURPLE_SOFT)
        if owned:
            menu.add_command(
                label=f"Delete pack '{name[:24]}'",
                command=lambda: self._delete_pack(pack_id, name),
            )
        menu.add_command(
            label=f"Hide '{name[:24]}' on this device",
            command=lambda: self._hide_pack(pack_id),
        )
        menu.add_separator()
        menu.add_command(label="Cancel", command=menu.destroy)
        try:
            menu.tk_popup(event.x_root, event.y_root)
        finally:
            menu.grab_release()

    def _hide_pack(self, pack_id: str) -> None:
        if not pack_id or pack_id == SAVED_PACK_ID:
            return
        local_hides.hide_pack(pack_id)
        toast(self, "Pack hidden on this device", "info")
        self._packs = [pack for pack in self._packs if pack["id"] != pack_id]
        if self.selected_pack_id == pack_id:
            self.selected_pack_id = SAVED_PACK_ID
        self._render_pack_buttons()
        self._select_pack(self.selected_pack_id)

    def _delete_pack(self, pack_id: str, name: str = "") -> None:
        if not pack_id or pack_id == SAVED_PACK_ID:
            return
        label = name[:40] or pack_id[:24]
        if not messagebox.askyesno(
            "Delete sticker pack",
            f"Delete '{label}'? This removes the pack and its stickers for everyone. This cannot be undone.",
            parent=self,
        ):
            return

        def work():
            try:
                return api.delete_sticker_pack(pack_id)
            except Exception as exc:
                return exc

        def done(result) -> None:
            if isinstance(result, Exception):
                toast(self, f"Could not delete pack: {result}", "error")
                return
            ok, payload = result
            if not ok:
                message = payload.get("error") if isinstance(payload, dict) else payload
                toast(self, str(message or "Could not delete pack"), "error")
                return
            local_hides.restore_pack(pack_id)
            self._packs = [pack for pack in self._packs if pack["id"] != pack_id]
            if self.selected_pack_id == pack_id:
                self.selected_pack_id = SAVED_PACK_ID
            toast(self, "Sticker pack deleted", "ok")
            self._render_pack_buttons()
            self._select_pack(self.selected_pack_id)
            _notify_picker_refresh(None)

        self._run(work, done)

    def _on_local_change(self) -> None:
        """Keep the tray in sync after a local hide/restore or favourite change."""
        if self._closed:
            return
        for pack in self._packs:
            pack["stickers"] = [
                row for row in (pack.get("stickers") or [])
                if not local_hides.is_sticker_hidden(row.get("id", ""))
            ]
        self._refresh_saved_pack()
        self._render_pack_buttons()
        if not any(pack["id"] == self.selected_pack_id for pack in self._packs):
            self.selected_pack_id = SAVED_PACK_ID
        self._select_pack(self.selected_pack_id)

    def _on_sticker_deleted(self, sticker_id: str = "") -> None:
        """Remove a server-deleted sticker from loaded packs and refresh UI."""
        if self._closed:
            return
        sid = str(sticker_id or "").strip()
        if sid:
            try:
                sticker_cache.invalidate(sid)
            except Exception:
                pass
            for pack in self._packs:
                stickers = pack.get("stickers")
                if isinstance(stickers, list):
                    pack["stickers"] = [row for row in stickers if str(row.get("id") or "") != sid]
        self._refresh_saved_pack()
        self._render_pack_buttons()
        if not any(pack["id"] == self.selected_pack_id for pack in self._packs):
            self.selected_pack_id = SAVED_PACK_ID
        self._select_pack(self.selected_pack_id)

    def _refresh_saved_pack(self) -> None:
        """Called after a sticker is saved/removed from any dialog."""
        if self._closed:
            return
        saved = _saved_pack()
        self._packs = [saved] + [pack for pack in self._packs if pack["id"] != SAVED_PACK_ID]
        self._render_pack_buttons()
        if self.selected_pack_id == SAVED_PACK_ID:
            self._populate(saved["stickers"], "Saved")

    def _select_pack(self, pack_id: str) -> None:
        self.selected_pack_id = pack_id
        for key, button in self._pack_buttons.items():
            try:
                button.set_selected(key == pack_id)
            except tk.TclError:
                pass
        self._update_pack_actions()
        pack = next((p for p in self._packs if p["id"] == pack_id), None)
        if pack is not None and pack.get("stickers") is not None:
            if pack["stickers"]:
                self._populate(pack["stickers"], pack.get("name", "Stickers"))
            elif pack_id == SAVED_PACK_ID:
                self._clear(self.grid_body)
                self._set_status("No saved stickers yet — tap a sticker in a chat to save it.")
            else:
                self._clear(self.grid_body)
                self._set_status("This pack has no stickers.")
            return
        self._clear(self.grid_body)
        self._set_status("Loading stickers...")

        def work():
            return fetch_pack(pack_id)

        def done(result) -> None:
            if self._closed or self.selected_pack_id != pack_id:
                return
            if isinstance(result, Exception):
                self._set_status(f"Could not load stickers: {result}")
                return
            if isinstance(result, list):
                if pack is not None:
                    pack["stickers"] = result
                self._populate(result, pack.get("name", "Stickers") if pack else "Stickers")

        self._run(work, done)

    def _populate(self, rows: List[Dict[str, str]], title: str) -> None:
        self._clear(self.grid_body)
        if not rows:
            self._set_status("No stickers here yet.")
            return
        query = self.search_var.get().strip().lower()
        if query and query != self._search_placeholder.lower():
            rows = [
                row for row in rows
                if query in (row.get("emoji") or "").lower()
                or query in (row.get("keywords") or "").lower()
                or query in (row.get("id") or "").lower()
                or query in title.lower()
            ]
        if not rows:
            self._set_status("No stickers match your search.")
            return
        self._set_status(f"{title} — {len(rows)} stickers — click to send, right-click to save.")
        for index, row in enumerate(rows):
            tile = tk.Frame(
                self.grid_body, bg=theme.SURFACE_RAISED, width=150, height=140,
                highlightbackground=theme.BORDER, highlightthickness=1, cursor="hand2",
            )
            tile.grid(row=index // 6, column=index % 6, padx=5, pady=5, sticky="nsew")
            tile.grid_propagate(False)
            preview = tk.Label(
                tile, text="Loading…", bg=theme.SURFACE_RAISED, fg=theme.TEXT_FAINT,
                font=font(8),
            )
            preview.pack(fill="both", expand=True, padx=4, pady=4)

            def choose(_event=None, selected=row) -> None:
                sticker_id = selected.get("id", "")
                if not sticker_id:
                    return
                emoji = selected.get("emoji") or _FALLBACK_EMOJI
                pack_id = selected.get("packId", "") or ""
                if pack_id == SAVED_PACK_ID:
                    pack_id = ""
                self.result = (sticker_id, emoji)
                if self.on_select is not None:
                    try:
                        self.on_select(sticker_id, emoji, pack_id)
                    except Exception:
                        pass
                # The conversation closes the docked picker itself; only do it
                # here when the dialog is being used on its own.
                try:
                    if self.winfo_exists():
                        self.destroy()
                except tk.TclError:
                    pass

            def manage(_event=None, selected=row) -> None:
                pack = next((p for p in self._packs if p["id"] == self.selected_pack_id), None)
                can_delete = bool(pack and pack["id"] != SAVED_PACK_ID and _is_own_pack(pack))
                open_sticker_actions(
                    self, selected, on_changed=self._on_local_change, can_delete=can_delete
                )

            for widget in (tile, preview):
                widget.bind("<Button-1>", choose)
                widget.bind("<Button-3>", manage)
            self._load_preview(preview, row)

    def _load_preview(self, label: tk.Label, sticker: Dict[str, str]) -> None:
        sticker_id = sticker.get("id", "")
        if not sticker_id:
            label.configure(text="")
            return

        def work():
            try:
                local = saved_stickers.path(sticker_id)
                if local:
                    with open(local, "rb") as handle:
                        return handle.read()
            except OSError:
                pass
            with self._preview_slots:
                return sticker_cache.get_bytes(sticker_id)

        def done(result) -> None:
            if self._closed or not isinstance(result, (bytes, bytearray)) or not result:
                try:
                    label.configure(text="")
                except tk.TclError:
                    return
                return
            try:
                image = Image.open(io.BytesIO(result))
                image.load()
                image.thumbnail((138, 118), Image.LANCZOS)
                photo = ImageTk.PhotoImage(image.convert("RGBA"), master=self)
                if label.winfo_exists():
                    label.configure(image=photo, text="")
                    label.image = photo
            except Exception:
                try:
                    label.configure(text="")
                except tk.TclError:
                    pass

        self._run(work, done)

    # -- upload / saved management ----------------------------------------
    def _open_creator(self) -> None:
        StickerCreatorDialog(self, on_created=self._on_uploaded).show()

    def _open_pack_editor(self) -> None:
        pack = next((p for p in self._packs if p["id"] == self.selected_pack_id), None)
        if pack is None or pack["id"] == SAVED_PACK_ID or not _is_own_pack(pack):
            toast(self, "Select one of your own packs first", "warn")
            return
        StickerCreatorDialog(
            self, pack_id=pack["id"], on_changed=self._load_packs
        ).show()

    def _open_single(self) -> None:
        pack = next((p for p in self._packs if p["id"] == self.selected_pack_id), None)
        if pack is None or not _is_own_pack(pack):
            toast(self, "Select one of your own packs first", "warn")
            return
        StickerUploadDialog(self, pack_id=pack["id"], on_uploaded=self._on_uploaded).show()

    def _on_uploaded(self, payload: Any) -> None:
        """Accept the creator's pack-id string and API payload dicts alike."""
        pack_id = ""
        if isinstance(payload, str):
            pack_id = payload.strip()
        elif isinstance(payload, dict):
            pack = payload.get("pack")
            if isinstance(pack, dict):
                pack_id = _text(pack.get("id") or pack.get("packId"))
            sticker = payload.get("sticker")
            if not pack_id and isinstance(sticker, dict):
                pack_id = _text(sticker.get("packId"))
            if not pack_id:
                pack_id = _text(payload.get("packId") or payload.get("id"))
        self._show_tab("stickers")
        self._load_packs(pack_id)

    def _manage_saved(self) -> None:
        if not saved_stickers.load():
            toast(self, "No saved stickers yet — tap one in a chat first", "info")
            return
        SavedStickersDialog(self, on_changed=self._refresh_saved_pack).show()

    def _manage_hidden(self) -> None:
        HiddenStickersDialog(self, on_changed=self._load_packs).show()


def open_sticker_actions(
    parent,
    sticker: Dict[str, Any],
    on_changed: Optional[Callable[[], None]] = None,
    on_send: Optional[Callable[[], None]] = None,
    can_delete: bool = False,
):
    """Open the tap-to-save sheet, refreshing an open picker when possible."""
    if on_changed is None:
        refresh = getattr(parent, "_refresh_saved_pack", None)
        if callable(refresh):
            on_changed = refresh
    dialog = StickerActionsDialog(
        parent, sticker, on_changed=on_changed, on_send=on_send, can_delete=can_delete
    )
    dialog.show()
    return dialog


# Backwards-compatible alias for older imports.
StickerPicker = StickerPickerDialog
