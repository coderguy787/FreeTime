"""GIF picker for the desktop client.

The Android app gets its GIFs from the master server's Giphy proxy
(``/api/gifs/trending`` and ``/api/gifs/search``).  This dialog deliberately
uses the exact same endpoints and response parser so both clients show the same
library instead of two unrelated GIF sources.

Selecting a tile returns ``(gif_url, preview_url, title)`` through
:attr:`ModalDialog.result`; the conversation panel then downloads the original
GIF and uploads it as public media, which is what Android does too.
"""

from __future__ import annotations

import io
import threading
import time
import tkinter as tk
from typing import Any, Callable, Dict, List, Optional, Tuple

import requests
from PIL import Image, ImageTk

from .. import config
from ..api import api
from . import theme
from .widgets import HoverButton, ModalDialog, ScrollFrame

# Same categories as GifPickerDialog.kt.
CATEGORIES: List[Tuple[str, str]] = [
    ("Trending", ""),
    ("Reactions", "reactions"),
    ("Love", "love"),
    ("Celebration", "celebration"),
    ("Funny", "funny"),
]

_GIF_SESSION = requests.Session()
_GIF_SESSION.headers["User-Agent"] = "FreeTime/1.0 (Linux)"
_BYTE_CACHE: Dict[str, bytes] = {}
_BYTE_EXPIRES: Dict[str, float] = {}
_BYTE_INFLIGHT: set = set()
_BYTE_LOCK = threading.Condition()
_BYTE_TTL = 300.0


def _text(value: Any, default: str = "") -> str:
    return str(value if value is not None else default)


def parse_giphy_response(data: Any) -> List[Dict[str, str]]:
    """Turn a Giphy response body into the rows the picker renders.

    This mirrors ``parseGiphyResponse`` in the Android client: the original URL
    is what gets sent, and ``fixed_height_small``/``fixed_height`` is the grid
    thumbnail.
    """
    if isinstance(data, dict):
        items = data.get("data") or []
    elif isinstance(data, list):
        items = data
    else:
        items = []
    rows: List[Dict[str, str]] = []
    for item in items:
        if not isinstance(item, dict):
            continue
        images = item.get("images") if isinstance(item.get("images"), dict) else {}
        original = images.get("original") if isinstance(images.get("original"), dict) else {}
        url = _text(original.get("url"))
        preview = ""
        for key in ("fixed_height_small", "fixed_height", "downsized", "preview_gif"):
            entry = images.get(key)
            if isinstance(entry, dict) and entry.get("url"):
                preview = _text(entry.get("url"))
                break
        if not preview:
            preview = url
        gif_id = _text(item.get("id"))
        if not url:
            continue
        rows.append(
            {
                "id": gif_id or url,
                "url": url,
                "preview": preview,
                "title": _text(item.get("title"), "GIF"),
                "width": _text(original.get("width")),
                "height": _text(original.get("height")),
            }
        )
    return rows


def fetch_trending(limit: int = 30) -> List[Dict[str, str]]:
    ok, data = api.trending_gifs(limit)
    if not ok:
        message = data.get("error") if isinstance(data, dict) else data
        raise RuntimeError(str(message or "Could not load GIFs"))
    return parse_giphy_response(data)


def search_gifs(query: str, limit: int = 30) -> List[Dict[str, str]]:
    ok, data = api.search_gifs(query, limit)
    if not ok:
        message = data.get("error") if isinstance(data, dict) else data
        raise RuntimeError(str(message or "Could not search GIFs"))
    return parse_giphy_response(data)


def download_bytes(url: str, timeout: int = 30) -> bytes:
    """Fetch a GIF/preview from the Giphy CDN, with a short-lived cache."""
    now = time.monotonic()
    with _BYTE_LOCK:
        if url in _BYTE_CACHE and _BYTE_EXPIRES.get(url, 0.0) > now:
            return _BYTE_CACHE[url]
        if url in _BYTE_INFLIGHT:
            _BYTE_LOCK.wait_for(lambda: url not in _BYTE_INFLIGHT, timeout=timeout + 2)
            if url in _BYTE_CACHE and _BYTE_EXPIRES.get(url, 0.0) > time.monotonic():
                return _BYTE_CACHE[url]
            return b""
        _BYTE_INFLIGHT.add(url)
    try:
        response = _GIF_SESSION.get(url, timeout=timeout, verify=not config.allow_self_signed())
        response.raise_for_status()
        data = response.content
    finally:
        with _BYTE_LOCK:
            _BYTE_INFLIGHT.discard(url)
            _BYTE_LOCK.notify_all()
    with _BYTE_LOCK:
        if len(_BYTE_CACHE) > 180:
            _BYTE_CACHE.clear()
            _BYTE_EXPIRES.clear()
        _BYTE_CACHE[url] = data
        _BYTE_EXPIRES[url] = time.monotonic() + _BYTE_TTL
    return data


class GifPickerDialog(ModalDialog):
    """Searchable grid of GIFs backed by the server's Giphy proxy."""

    def __init__(self, parent, app=None, on_result=None, modal: bool = True) -> None:
        super().__init__(parent, "GIF Picker", width=1080, height=760, modal=modal)
        self.resizable(True, True)
        self.app = app
        self.on_result = on_result
        self.result: Optional[Tuple[str, str, str]] = None
        self._query = ""
        self._request_id = 0
        self._search_after: Optional[str] = None
        self._closed = False
        self._preview_slots = threading.BoundedSemaphore(6)
        self._category_buttons: Dict[str, HoverButton] = {}
        self._build_picker()
        self.bind("<Destroy>", self._on_destroy_event, add="+")
        self.after(40, lambda: self._load(""))

    # -- layout ------------------------------------------------------------
    def _build_picker(self) -> None:
        tk.Label(
            self.body,
            text="Pick a GIF to send. The library comes from the same Giphy "
                 "proxy the Android app uses.",
            bg=theme.PANEL,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9),
            anchor="w",
            justify="left",
            wraplength=980,
        ).pack(fill="x", pady=(0, 10))

        search = tk.Frame(self.body, bg=theme.PANEL)
        search.pack(fill="x", pady=(0, 10))
        search.grid_columnconfigure(0, weight=1)
        self.entry = tk.Entry(
            search,
            bg=theme.SURFACE,
            fg=theme.TEXT,
            insertbackground=theme.TEXT,
            selectbackground=theme.PURPLE,
            selectforeground=theme.WHITE,
            relief="flat",
            bd=0,
            highlightthickness=1,
            highlightbackground=theme.BORDER,
            highlightcolor=theme.PURPLE,
            font=("DejaVu Sans", 10),
        )
        self.entry.grid(row=0, column=0, sticky="ew", ipady=8, padx=(0, 8))
        self.entry.bind("<Return>", lambda _event: self._search())
        self.entry.bind("<KeyRelease>", self._on_key)
        HoverButton(
            search, text="Search", command=self._search, variant="primary", padx=16, pady=6, size=9, bold=True
        ).grid(row=0, column=1)
        HoverButton(
            search, text="Clear", command=self._clear, variant="ghost", padx=10, pady=6, size=9
        ).grid(row=0, column=2, padx=(6, 0))

        categories = tk.Frame(self.body, bg=theme.PANEL)
        categories.pack(fill="x", pady=(0, 8))
        for name, query in CATEGORIES:
            button = HoverButton(
                categories,
                text=name,
                command=lambda q=query, n=name: self._pick_category(n, q),
                variant="secondary",
                padx=12,
                pady=5,
                size=9,
            )
            button.pack(side="left", padx=(0, 6))
            self._category_buttons[name] = button
        self._category_buttons["Trending"].set_selected(True)

        self.status = tk.Label(
            self.body,
            text="",
            bg=theme.PANEL,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9),
            anchor="w",
        )
        self.status.pack(fill="x", pady=(0, 4))

        self.grid_frame = ScrollFrame(self.body, bg=theme.PANEL)
        self.grid_frame.pack(fill="both", expand=True)
        self.grid_body = self.grid_frame.body
        for column in range(3):
            self.grid_body.grid_columnconfigure(column, weight=1, uniform="gif")

        self.add_button("Close", self.destroy, "ghost")

    # -- loading -----------------------------------------------------------
    def _set_status(self, text: str) -> None:
        try:
            self.status.configure(text=text)
        except tk.TclError:
            pass

    def _clear_tiles(self) -> None:
        try:
            for child in self.grid_body.winfo_children():
                child.destroy()
        except tk.TclError:
            pass

    def _load(self, query: str) -> None:
        self._request_id += 1
        request_id = self._request_id
        self._query = query
        self._clear_tiles()
        self._set_status("Loading GIFs…" if not query else f"Searching for “{query}”…")

        def work():
            return search_gifs(query) if query.strip() else fetch_trending()

        def done(result) -> None:
            if self._closed or request_id != self._request_id:
                return
            if isinstance(result, Exception):
                self._set_status(f"Could not load GIFs: {result}")
                return
            self._populate(result)

        self._run(work, done)

    def _populate(self, rows: List[Dict[str, str]]) -> None:
        self._clear_tiles()
        if not rows:
            self._set_status("No GIFs found. Try a different search term.")
            return
        self._set_status(f"{len(rows)} GIFs — click one to send it.")
        for index, row in enumerate(rows):
            tile = tk.Frame(
                self.grid_body,
                bg=theme.SURFACE_RAISED,
                width=320,
                height=200,
                highlightbackground=theme.BORDER,
                highlightthickness=1,
                cursor="hand2",
            )
            tile.grid(row=index // 3, column=index % 3, padx=6, pady=6, sticky="nsew")
            tile.grid_propagate(False)
            caption = tk.Label(
                tile,
                text=(row.get("title") or "GIF")[:44],
                bg=theme.SURFACE_RAISED,
                fg=theme.TEXT_MUTED,
                font=("DejaVu Sans", 8),
                anchor="w",
            )
            caption.pack(side="bottom", fill="x", padx=8, pady=(0, 6))
            preview = tk.Label(
                tile,
                text="Loading…",
                bg=theme.SURFACE_RAISED,
                fg=theme.TEXT_FAINT,
                font=("DejaVu Sans", 8),
            )
            preview.pack(side="top", fill="both", expand=True, padx=4, pady=(4, 0))

            def choose(_event=None, selected=row) -> None:
                self.result = (
                    selected.get("url", ""),
                    selected.get("preview", "") or selected.get("url", ""),
                    selected.get("title", "GIF"),
                )
                if self.on_result is not None:
                    try:
                        self.on_result(self.result)
                    except Exception:
                        pass
                self.destroy()

            for widget in (tile, preview, caption):
                widget.bind("<Button-1>", choose)
            self._bind_hover(tile, preview, caption)
            self._load_preview(preview, row.get("preview") or row.get("url", ""))

    def _bind_hover(self, tile: tk.Frame, preview: tk.Label, caption: tk.Label) -> None:
        def enter(_event=None) -> None:
            for widget in (tile, preview, caption):
                try:
                    widget.configure(bg=theme.SURFACE_HOVER)
                except tk.TclError:
                    pass
            try:
                tile.configure(highlightbackground=theme.PURPLE)
            except tk.TclError:
                pass

        def leave(_event=None) -> None:
            for widget in (tile, preview, caption):
                try:
                    widget.configure(bg=theme.SURFACE_RAISED)
                except tk.TclError:
                    pass
            try:
                tile.configure(highlightbackground=theme.BORDER)
            except tk.TclError:
                pass

        for widget in (tile, preview, caption):
            widget.bind("<Enter>", enter, add="+")
            widget.bind("<Leave>", leave, add="+")

    def _load_preview(self, label: tk.Label, url: str) -> None:
        if not url:
            label.configure(text="")
            return

        def work():
            with self._preview_slots:
                return download_bytes(url, timeout=20)

        def done(result) -> None:
            if self._closed or not isinstance(result, (bytes, bytearray)) or not result:
                return
            try:
                image = Image.open(io.BytesIO(result))
                image.load()
                image.thumbnail((300, 170), Image.LANCZOS)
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

    # -- search ------------------------------------------------------------
    def _on_key(self, _event=None) -> None:
        if self._search_after is not None:
            try:
                self.after_cancel(self._search_after)
            except Exception:
                pass
            self._search_after = None
        self._search_after = self.after(450, self._search)

    def _search(self) -> None:
        self._search_after = None
        query = self.entry.get().strip()
        self._select_category("Trending")
        self._load(query)

    def _clear(self) -> None:
        try:
            self.entry.delete(0, "end")
        except tk.TclError:
            return
        self._select_category("Trending")
        self._load("")

    def _pick_category(self, name: str, query: str) -> None:
        self._select_category(name)
        try:
            self.entry.delete(0, "end")
        except tk.TclError:
            pass
        self._load(query)

    def _select_category(self, name: str) -> None:
        for key, button in self._category_buttons.items():
            try:
                button.set_selected(key == name)
            except tk.TclError:
                pass

    # -- threading ---------------------------------------------------------
    def _run(self, work: Callable[[], Any], done: Callable[[Any], None]) -> None:
        def runner() -> None:
            try:
                result: Any = work()
            except Exception as exc:  # noqa: BLE001 - shown in the dialog
                result = exc
            if self._closed:
                return
            try:
                self.after(0, lambda r=result: self._deliver(done, r))
            except tk.TclError:
                pass

        threading.Thread(target=runner, daemon=True).start()

    def _deliver(self, done: Callable[[Any], None], result: Any) -> None:
        if self._closed:
            return
        try:
            done(result)
        except tk.TclError:
            pass

    def _on_destroy_event(self, event=None) -> None:
        if event is not None and getattr(event, "widget", None) is not self:
            return
        self._closed = True
        if self._search_after is not None:
            try:
                self.after_cancel(self._search_after)
            except Exception:
                pass
            self._search_after = None

    def destroy(self) -> None:  # noqa: D401 - Tk override
        self._on_destroy_event()
        super().destroy()
