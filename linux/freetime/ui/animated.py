"""Animated image widget for Tkinter.

Pillow's :class:`ImageTk.PhotoImage` only renders one frame, which is why every
GIF attachment used to look like a still picture.  :class:`AnimatedImage` walks
the frames of an animated GIF (or shows a single frame for a normal image) and
re-renders it with a Tk ``after`` timer.

The widget is deliberately self-contained: it cancels its timer when it is
destroyed, so scrolling a conversation or clearing its history never leaves
stray callbacks running against a dead widget.
"""

from __future__ import annotations

import os
import threading
import tkinter as tk
from collections import OrderedDict
from typing import Callable, List, Optional, Sequence, Tuple

from PIL import Image, ImageSequence, ImageTk

from . import theme

# A chat full of long GIFs should not pin a core forever.  The first N frames
# are enough for every normal reaction GIF; the limit also bounds the amount of
# memory a single bubble can use.
MAX_FRAMES = 240

# Decoding and resizing every frame is the slow part of showing an attachment,
# and the conversation rebuilds its bubbles whenever a message arrives.  Keeping
# the scaled frames in memory turns those rebuilds into a few milliseconds of
# PhotoImage work instead of re-decoding a multi-megabyte GIF on every repaint.
# Bounded both by entry count and by total pixels so opening the full-size
# viewer cannot blow up memory.
_CACHE_LIMIT = 48
_CACHE_MAX_PIXELS = 20_000_000  # ~80 MB of RGBA frames across cached entries
_CACHE: "OrderedDict[tuple, Tuple[List[Image.Image], List[int]]]" = OrderedDict()
_CACHE_LOCK = threading.RLock()
_CACHE_PIXELS = 0


def is_gif_path(path: str) -> bool:
    """True when ``path`` looks like a GIF (extension is enough for our use)."""
    return os.path.splitext(str(path or ""))[1].lower() == ".gif"


def image_size(path: str) -> Tuple[int, int]:
    """Return the pixel size of the first frame, or ``(0, 0)`` on failure."""
    try:
        with Image.open(path) as source:
            return source.size
    except Exception:
        return 0, 0


def _duration(info) -> int:
    try:
        value = int(info.get("duration") or 0)
    except (TypeError, ValueError):
        value = 0
    if value <= 0:
        value = 100
    # Very small durations burn CPU; very large ones make a GIF look frozen.
    return max(30, min(value, 1500))


def _frame_limit(width: int, height: int) -> int:
    """How many frames fit in a sane memory budget for this target size."""
    pixels = max(1, width * height)
    return max(1, min(MAX_FRAMES, _CACHE_MAX_PIXELS // pixels))


def _cache_key(path: str, max_size: Sequence[int]) -> Optional[tuple]:
    try:
        stat = os.stat(path)
    except OSError:
        return None
    return (
        os.path.abspath(path),
        stat.st_mtime_ns,
        stat.st_size,
        int(max_size[0]),
        int(max_size[1]),
    )


def _cache_get(key: tuple) -> Optional[Tuple[List[Image.Image], List[int]]]:
    with _CACHE_LOCK:
        cached = _CACHE.get(key)
        if cached is not None:
            _CACHE.move_to_end(key)
        return cached


def _cache_put(key: tuple, value: Tuple[List[Image.Image], List[int]]) -> None:
    global _CACHE_PIXELS
    frames, _durations = value
    pixels = sum(image.width * image.height for image in frames)
    # Huge decodes (the full-screen viewer) are not worth caching: one entry
    # could crowd out every chat preview.  They still get the fast BILINEAR
    # path, just not the memory cache.
    if pixels > _CACHE_MAX_PIXELS // 4:
        return
    with _CACHE_LOCK:
        old = _CACHE.pop(key, None)
        if old is not None:
            _CACHE_PIXELS -= sum(image.width * image.height for image in old[0])
        _CACHE[key] = value
        _CACHE_PIXELS += pixels
        while _CACHE and (len(_CACHE) > _CACHE_LIMIT or _CACHE_PIXELS > _CACHE_MAX_PIXELS):
            _old_key, old_value = _CACHE.popitem(last=False)
            _CACHE_PIXELS -= sum(image.width * image.height for image in old_value[0])


def decode_frames(
    path: str, max_size: Sequence[int] = (320, 240)
) -> Tuple[List[Image.Image], List[int]]:
    """Decode and scale every frame of ``path`` for display.

    Safe to call from a worker thread: the result contains plain Pillow images,
    not Tk objects, so the UI thread only has to wrap them in
    ``ImageTk.PhotoImage``.  Results are memoised per file version and target
    size, which is what makes re-rendering a media-heavy chat fast.
    """
    if not path or not os.path.exists(path):
        return [], []
    bound = (max(1, int(max_size[0])), max(1, int(max_size[1])))
    key = _cache_key(path, bound)
    if key is not None:
        cached = _cache_get(key)
        if cached is not None:
            return cached

    frames: List[Image.Image] = []
    durations: List[int] = []
    try:
        with Image.open(path) as source:
            source.load()
            width, height = source.size
            scale = min(bound[0] / max(1, width), bound[1] / max(1, height), 1.0)
            target = (max(1, int(width * scale)), max(1, int(height * scale)))
            default_duration = _duration(source.info)
            limit = _frame_limit(*target)
            for index, frame in enumerate(ImageSequence.Iterator(source)):
                if index >= limit:
                    break
                try:
                    image = frame.convert("RGBA")
                    if image.size != target:
                        # BILINEAR is visually indistinguishable at chat sizes
                        # and several times faster than LANCZOS on every frame.
                        image = image.resize(target, Image.Resampling.BILINEAR)
                except Exception:
                    continue
                frames.append(image)
                durations.append(_duration(frame.info) or default_duration)
    except Exception:
        return [], []

    if frames and key is not None:
        _cache_put(key, (frames, durations))
    return frames, durations


class AnimatedImage(tk.Label):
    """A ``tk.Label`` that plays every frame of a GIF.

    ``max_size`` is a bounding box: the image is scaled down to fit inside it
    but never enlarged, so small icons stay crisp.  ``command`` makes the whole
    picture clickable, which is how a bubble preview opens the viewer.
    """

    def __init__(
        self,
        master,
        path: str,
        max_size: Sequence[int] = (320, 240),
        bg: str = theme.SURFACE,
        command: Optional[Callable[[], None]] = None,
        preloaded: Optional[Tuple[List[Image.Image], List[int]]] = None,
        **kwargs,
    ) -> None:
        super().__init__(master, bg=bg, bd=0, highlightthickness=0, **kwargs)
        self._path = str(path or "")
        self._max_size = (max(1, int(max_size[0])), max(1, int(max_size[1])))
        self._frames: List[ImageTk.PhotoImage] = []
        self._durations: List[int] = []
        self._index = 0
        self._after_id: Optional[str] = None
        self._alive = True
        self._command = command
        self._load(preloaded)
        if command is not None:
            self.configure(cursor="hand2")
            self.bind("<Button-1>", self._on_click, add="+")
        self.bind("<Destroy>", self._on_destroy_event, add="+")

    # -- loading -----------------------------------------------------------
    def _load(self, preloaded: Optional[Tuple[List[Image.Image], List[int]]] = None) -> None:
        if preloaded is not None:
            images, durations = preloaded
        else:
            images, durations = decode_frames(self._path, self._max_size)

        # Wrapping Pillow frames in Tk images must happen on the UI thread, but
        # it is cheap; the expensive decode/resize has already been done off it
        # (or served from the frame cache).
        for image, duration in zip(images, durations):
            try:
                self._frames.append(ImageTk.PhotoImage(image, master=self))
            except Exception:
                continue
            self._durations.append(duration)

        if not self._frames:
            self.configure(text="Preview unavailable", fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8))
            return

        self.configure(image=self._frames[0], width=self._frames[0].width(), height=self._frames[0].height())
        if len(self._frames) > 1:
            self._schedule()

    # -- playback ----------------------------------------------------------
    @property
    def is_animated(self) -> bool:
        return len(self._frames) > 1

    def _schedule(self) -> None:
        if not self._alive or len(self._frames) <= 1:
            return
        delay = self._durations[self._index] if self._index < len(self._durations) else 100
        try:
            self._after_id = self.after(delay, self._advance)
        except tk.TclError:
            self._after_id = None

    def _advance(self) -> None:
        self._after_id = None
        if not self._alive or len(self._frames) <= 1:
            return
        self._index = (self._index + 1) % len(self._frames)
        try:
            self.configure(image=self._frames[self._index])
        except tk.TclError:
            self._alive = False
            return
        self._schedule()

    def stop(self) -> None:
        self._alive = False
        if self._after_id is not None:
            try:
                self.after_cancel(self._after_id)
            except Exception:
                pass
            self._after_id = None

    def _on_click(self, _event=None) -> None:
        if self._command is not None:
            try:
                self._command()
            except Exception:
                pass

    def _on_destroy_event(self, event=None) -> None:
        # ``<Destroy>`` bubbles up from child widgets; only react to our own.
        if event is not None and getattr(event, "widget", None) is not self:
            return
        self.stop()

    def destroy(self) -> None:  # noqa: D401 - Tk override
        self.stop()
        super().destroy()
