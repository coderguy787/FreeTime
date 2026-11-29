"""Reusable Tkinter widgets for the FreeTime desktop client.

Everything is plain Tk: the client deliberately does not require a themed
widget library, so it runs on a stock Python install.  The helpers here keep
the screens readable and the purple/grey/black palette consistent.
"""

from __future__ import annotations

import threading
import time
from typing import Any, Callable, List, Optional

import tkinter as tk
from tkinter import font as tkfont
from tkinter import ttk

from . import images, theme
from .theme import font


# ---------------------------------------------------------------------------
# small helpers
# ---------------------------------------------------------------------------
def initials(name: str) -> str:
    parts = [p for p in (name or "?").replace("_", " ").split() if p]
    if not parts:
        return "?"
    if len(parts) == 1:
        return parts[0][:2].upper()
    return (parts[0][0] + parts[-1][0]).upper()


def format_time(timestamp: int | float | None) -> str:
    if not timestamp:
        return ""
    value = float(timestamp)
    if value > 10_000_000_000:  # milliseconds
        value /= 1000.0
    try:
        return time.strftime("%H:%M", time.localtime(value))
    except Exception:
        return ""


def format_day(timestamp: int | float | None) -> str:
    if not timestamp:
        return ""
    value = float(timestamp)
    if value > 10_000_000_000:
        value /= 1000.0
    now = time.time()
    if value > now - 86_400:
        return "Today"
    if value > now - 172_800:
        return "Yesterday"
    try:
        return time.strftime("%d %b %Y", time.localtime(value))
    except Exception:
        return ""


def elide(text: str, limit: int = 60) -> str:
    text = " ".join((text or "").split())
    return text if len(text) <= limit else text[: max(0, limit - 1)] + "…"


_MEASURE_FONTS: dict[str, Optional[tkfont.Font]] = {}


def _measure_font(spec) -> Optional[tkfont.Font]:
    key = str(spec)
    if key not in _MEASURE_FONTS:
        try:
            _MEASURE_FONTS[key] = tkfont.Font(root=tk._default_root, font=spec)
        except Exception:
            _MEASURE_FONTS[key] = None
    return _MEASURE_FONTS[key]


def elide_pixels(text: str, width: int, font_spec, suffix: str = "…") -> str:
    """Trim ``text`` so it measures at most ``width`` pixels.

    Character-count elision cannot know how wide a label really is: the same
    34 characters fit a 900px window and are cut off in a 320px sidebar. This
    measures with the actual Tk font instead, so the ellipsis lands where the
    space runs out.
    """
    text = " ".join((text or "").split())
    if not text or width <= 0:
        return ""
    measure = _measure_font(font_spec)
    if measure is None:
        return text
    if measure.measure(text) <= width:
        return text
    if measure.measure(suffix) > width:
        return ""
    low, high = 0, len(text)
    while low < high:
        middle = (low + high + 1) // 2
        if measure.measure(text[:middle].rstrip() + suffix) <= width:
            low = middle
        else:
            high = middle - 1
    return (text[:low].rstrip() + suffix) if low else suffix


class ElidedLabel(tk.Label):
    """A label that shortens its text instead of letting Tk clip it.

    ``width=1`` keeps the label from *requesting* the full text width. That is
    what pushed long names and previews out of the sidebar and cut the right
    edge off: a grid column cannot shrink below its child's requested width.
    The label then fills the cell it is given and re-trims to the real pixel
    width whenever the window is resized.
    """

    def __init__(self, master, text: str = "", min_width: int = 24, **kwargs) -> None:
        kwargs.setdefault("anchor", "w")
        kwargs.setdefault("width", 1)
        super().__init__(master, text=text or "", **kwargs)
        self._full_text = text or ""
        self._min_width = min_width
        self._last_width = -1
        self.bind("<Configure>", self._on_configure, add="+")
        self._apply(self.winfo_width())

    def set_text(self, text: str) -> None:
        self._full_text = text or ""
        self._apply(self.winfo_width())

    def full_text(self) -> str:
        return self._full_text

    def _on_configure(self, event) -> None:
        if event.width != self._last_width:
            self._last_width = event.width
            self._apply(event.width)

    def _apply(self, width: int) -> None:
        if width is None or width <= 1:
            # Not laid out yet. Keep the full text so the widget has a sane
            # requested size until <Configure> supplies the real width.
            super().configure(text=self._full_text)
            return
        try:
            padx = int(self.cget("padx") or 0) * 2 + int(self.cget("borderwidth") or 0) * 2
        except Exception:
            padx = 0
        available = max(self._min_width, width - padx)
        trimmed = elide_pixels(self._full_text, available, self.cget("font"))
        if trimmed != self.cget("text"):
            super().configure(text=trimmed)


def human_size(size: int) -> str:
    value = float(size or 0)
    for unit in ("B", "KB", "MB", "GB"):
        if value < 1024 or unit == "GB":
            return f"{value:.0f} {unit}" if unit == "B" else f"{value:.1f} {unit}"
        value /= 1024.0
    return f"{value:.1f} GB"


# ---------------------------------------------------------------------------
# buttons
# ---------------------------------------------------------------------------
class HoverButton(tk.Button):
    """Flat button with a hover state and FreeTime variants."""

    VARIANTS = {
        "primary": (theme.PURPLE, theme.WHITE, theme.PURPLE_HOVER),
        "secondary": (theme.SURFACE_RAISED, theme.TEXT, theme.SURFACE_HOVER),
        "ghost": (theme.PANEL, theme.TEXT_MUTED, theme.SURFACE),
        "danger": (theme.DANGER, theme.WHITE, theme.DANGER_HOVER),
        "success": (theme.SUCCESS, theme.BLACK, "#5DEB9C"),
        "accent": (theme.SURFACE_RAISED, theme.CYAN, theme.SURFACE_HOVER),
        # Nav buttons sit on the PANEL rail; using BACKGROUND here drew a
        # darker rectangle behind every label.
        "nav": (theme.PANEL, theme.TEXT_MUTED, theme.SURFACE),
        "link": (theme.PANEL, theme.PURPLE, theme.SURFACE),
    }

    def __init__(
        self,
        master,
        text: str = "",
        command: Optional[Callable[[], Any]] = None,
        variant: str = "secondary",
        size: int = 10,
        bold: bool = False,
        padx: int = 14,
        pady: int = 7,
        anchor: str = "center",
        **kwargs,
    ) -> None:
        bg, fg, hover = self.VARIANTS.get(variant, self.VARIANTS["secondary"])
        # ``nav`` and ``ghost`` buttons should look borderless: their resting
        # colour follows whatever surface they sit on.  A fixed colour drew a
        # darker rectangle behind the label whenever the parent was not that
        # exact shade (nav rail vs. section tab bars, ghost buttons on cards).
        if variant in ("nav", "ghost") and "bg" not in kwargs:
            try:
                bg = str(master.cget("bg"))
            except Exception:
                pass
        # A nav button that is selected keeps the purple accent.
        self._normal_bg = kwargs.pop("bg", bg)
        self._normal_fg = kwargs.pop("fg", fg)
        self._hover_bg = kwargs.pop("hover_bg", hover)
        super().__init__(
            master,
            text=text,
            command=command,
            bg=self._normal_bg,
            fg=self._normal_fg,
            activebackground=self._hover_bg,
            activeforeground=self._normal_fg,
            relief="flat",
            bd=0,
            cursor="hand2",
            font=font(size, "bold" if bold else "normal"),
            padx=padx,
            pady=pady,
            anchor=anchor,
            highlightthickness=0,
            **kwargs,
        )
        # Remember the colours the button was created with so ``set_selected``
        # can restore them instead of assuming every button lives on the
        # BACKGROUND surface.
        self._base_bg = self._normal_bg
        self._base_fg = self._normal_fg
        self._base_hover = self._hover_bg
        self.bind("<Enter>", self._on_enter)
        self.bind("<Leave>", self._on_leave)

    def _on_enter(self, _event=None) -> None:
        if str(self["state"]) != "disabled":
            self.configure(bg=self._hover_bg)

    def _on_leave(self, _event=None) -> None:
        self.configure(bg=self._normal_bg)

    def set_selected(self, selected: bool) -> None:
        if selected:
            self.configure(bg=theme.PURPLE_SOFT, fg=theme.PURPLE)
            self._normal_bg, self._normal_fg = theme.PURPLE_SOFT, theme.PURPLE
            self._hover_bg = theme.PURPLE_SOFT
        else:
            self.configure(bg=self._base_bg, fg=self._base_fg)
            self._normal_bg, self._normal_fg = self._base_bg, self._base_fg
            self._hover_bg = self._base_hover


# ---------------------------------------------------------------------------
# containers
# ---------------------------------------------------------------------------
class Card(tk.Frame):
    def __init__(self, master, padding: int = 16, bg: str = theme.SURFACE, **kwargs) -> None:
        super().__init__(
            master,
            bg=bg,
            highlightbackground=theme.BORDER,
            highlightcolor=theme.BORDER,
            highlightthickness=1,
            bd=0,
            **kwargs,
        )
        self.inner = tk.Frame(self, bg=bg)
        self.inner.pack(fill="both", expand=True, padx=padding, pady=padding)


class ScrollFrame(tk.Frame):
    """A vertically scrollable frame.

    Put content in :attr:`body`.  The scrollbar is hidden until it is needed,
    which keeps short lists looking clean.
    """

    def __init__(self, master, bg: str = theme.BACKGROUND, **kwargs) -> None:
        super().__init__(master, bg=bg, **kwargs)
        self._bg = bg
        self.canvas = tk.Canvas(self, bg=bg, highlightthickness=0, bd=0)
        self.scrollbar = ttk.Scrollbar(self, orient="vertical", command=self.canvas.yview)
        self.canvas.configure(yscrollcommand=self._on_scroll)
        self.canvas.grid(row=0, column=0, sticky="nsew")
        self.scrollbar.grid(row=0, column=1, sticky="ns")
        self.grid_rowconfigure(0, weight=1)
        self.grid_columnconfigure(0, weight=1)
        self.body = tk.Frame(self.canvas, bg=bg)
        self._window = self.canvas.create_window((0, 0), window=self.body, anchor="nw")
        self.body.bind("<Configure>", self._on_body_configure)
        self.canvas.bind("<Configure>", self._on_canvas_configure)
        self.canvas.bind("<Enter>", self._bind_wheel)
        self.canvas.bind("<Leave>", self._unbind_wheel)

    def _on_scroll(self, first: str, last: str) -> None:
        self.scrollbar.set(first, last)
        if float(first) <= 0.0 and float(last) >= 1.0:
            self.scrollbar.grid_remove()
        else:
            self.scrollbar.grid()

    def _on_body_configure(self, _event=None) -> None:
        self.canvas.configure(scrollregion=self.canvas.bbox("all"))

    def _on_canvas_configure(self, event) -> None:
        self.canvas.itemconfigure(self._window, width=event.width)

    def _bind_wheel(self, _event=None) -> None:
        self.canvas.bind_all("<MouseWheel>", self._wheel)
        self.canvas.bind_all("<Button-4>", self._wheel)
        self.canvas.bind_all("<Button-5>", self._wheel)

    def _unbind_wheel(self, _event=None) -> None:
        self.canvas.unbind_all("<MouseWheel>")
        self.canvas.unbind_all("<Button-4>")
        self.canvas.unbind_all("<Button-5>")

    def _wheel(self, event) -> None:
        if getattr(event, "num", None) == 4:
            self.canvas.yview_scroll(-3, "units")
        elif getattr(event, "num", None) == 5:
            self.canvas.yview_scroll(3, "units")
        elif getattr(event, "delta", 0):
            self.canvas.yview_scroll(int(-event.delta / 120) or (-1 if event.delta > 0 else 1), "units")

    def clear(self) -> None:
        for child in self.body.winfo_children():
            child.destroy()
        self.canvas.yview_moveto(0)

    def scroll_to_bottom(self) -> None:
        """Move to the newest message, including after delayed image layout."""
        try:
            self.update_idletasks()
            bbox = self.canvas.bbox("all")
            if bbox:
                self.canvas.configure(scrollregion=bbox)
            self.canvas.yview_moveto(1.0)
            if not getattr(self, "_bottom_scroll_pending", False):
                self._bottom_scroll_pending = True
                self.after(80, self._finish_scroll_to_bottom)
        except tk.TclError:
            pass

    def _finish_scroll_to_bottom(self) -> None:
        self._bottom_scroll_pending = False
        try:
            self.update_idletasks()
            bbox = self.canvas.bbox("all")
            if bbox:
                self.canvas.configure(scrollregion=bbox)
            self.canvas.yview_moveto(1.0)
        except tk.TclError:
            pass


# ---------------------------------------------------------------------------
# avatar
# ---------------------------------------------------------------------------
class Avatar(tk.Canvas):
    """A circular avatar with a monogram fallback and an optional presence dot."""

    def __init__(
        self,
        master,
        name: str = "",
        url: str = "",
        size: int = 44,
        online: Optional[bool] = None,
        bg: str = theme.BACKGROUND,
        **kwargs,
    ) -> None:
        super().__init__(master, width=size, height=size, bg=bg, highlightthickness=0, bd=0, **kwargs)
        self._size = size
        self._name = name or "?"
        self._url = url or ""
        self._online = online
        self._photo = None
        self._draw()
        # A widget constructed with a picture URL (chat rows, conversation
        # header, friend/group cards, call dialogs) must fetch it right away.
        # Without this only ``set()`` ever triggered a load, so every avatar
        # created with a URL stayed a monogram until something else refreshed
        # it - which is why profile pictures looked missing everywhere.
        if self._url:
            self._load_async(self._url)

    def set(self, name: str = "", url: str = "", online: Optional[bool] = None) -> None:
        changed = (name or "?") != self._name or (url or "") != self._url
        self._name = name or "?"
        self._url = url or ""
        self._online = online
        if changed:
            self._photo = None
            self._draw()
            if self._url:
                self._load_async(self._url)
        else:
            self._draw()

    def _draw(self) -> None:
        try:
            if not self.winfo_exists():
                return
            self.delete("all")
        except tk.TclError:
            return
        size = self._size
        pad = 1
        if self._photo is not None:
            self.create_image(size / 2, size / 2, image=self._photo)
        else:
            color = theme.PURPLE if self._name else theme.SURFACE_RAISED
            self.create_oval(pad, pad, size - pad, size - pad, fill=color, outline="")
            self.create_text(
                size / 2,
                size / 2,
                text=initials(self._name),
                fill=theme.WHITE,
                font=font(max(8, size // 3), "bold"),
            )
        if self._online is not None:
            r = max(4, size // 7)
            x = size - r - 2
            y = size - r - 2
            color = theme.ONLINE if self._online else theme.OFFLINE
            self.create_oval(x - r, y - r, x + r, y + r, fill=theme.BACKGROUND, outline="")
            self.create_oval(x - r + 2, y - r + 2, x + r - 2, y + r - 2, fill=color, outline="")

    def _load_async(self, url: str) -> None:
        size = self._size

        def worker() -> None:
            image = images.load_remote(url)
            if image is None:
                return
            try:
                rounded = images.rounded(image, size)
                from PIL import ImageTk

                photo = ImageTk.PhotoImage(rounded, master=self)
            except Exception:
                return
            try:
                self.after(0, lambda: self._apply(photo, url))
            except Exception:
                pass

        threading.Thread(target=worker, daemon=True).start()

    def _apply(self, photo, url: str) -> None:
        try:
            if not self.winfo_exists():
                return
        except tk.TclError:
            return
        if url != self._url:
            return
        self._photo = photo
        self._draw()


# ---------------------------------------------------------------------------
# form controls
# ---------------------------------------------------------------------------
class EntryField(tk.Frame):
    def __init__(
        self,
        master,
        label: str = "",
        value: str = "",
        show: str = "",
        hint: str = "",
        bg: str = theme.PANEL,
        width: int = 30,
    ) -> None:
        super().__init__(master, bg=bg)
        self.var = tk.StringVar(value=value)
        if label:
            tk.Label(
                self,
                text=label,
                bg=bg,
                fg=theme.TEXT_MUTED,
                font=font(9, "bold"),
                anchor="w",
            ).pack(fill="x", pady=(0, 4))
        wrapper = tk.Frame(
            self,
            bg=theme.SURFACE,
            # Keep the resting border close to the field colour; BORDER is
            # noticeably lighter and reads as a white outline on some
            # displays.  Focus still turns it purple.
            highlightbackground=theme.SURFACE_RAISED,
            highlightcolor=theme.PURPLE,
            highlightthickness=1,
        )
        wrapper.pack(fill="x")
        self.entry = tk.Entry(
            wrapper,
            textvariable=self.var,
            show=show,
            bg=theme.SURFACE,
            fg=theme.TEXT,
            insertbackground=theme.TEXT,
            selectbackground=theme.PURPLE,
            selectforeground=theme.WHITE,
            disabledbackground=theme.SURFACE,
            disabledforeground=theme.TEXT_FAINT,
            readonlybackground=theme.SURFACE,
            relief="flat",
            bd=0,
            # Tk's default focus highlight is a 1px pure-black ring. The
            # wrapper below already draws the purple focus border, so suppress
            # the inner ring entirely.
            highlightthickness=0,
            font=font(10),
            width=width,
        )
        self.entry.pack(fill="x", padx=10, pady=8)
        if hint:
            tk.Label(self, text=hint, bg=bg, fg=theme.TEXT_FAINT, font=font(8), anchor="w").pack(
                fill="x", pady=(3, 0)
            )
        self.entry.bind("<FocusIn>", lambda _e: wrapper.configure(highlightbackground=theme.PURPLE))
        self.entry.bind("<FocusOut>", lambda _e: wrapper.configure(highlightbackground=theme.SURFACE_RAISED))

    def get(self) -> str:
        return self.var.get().strip()

    def set(self, value: str) -> None:
        self.var.set(value or "")

    def focus(self) -> None:
        self.entry.focus_set()


class ToggleRow(tk.Frame):
    def __init__(
        self,
        master,
        title: str,
        description: str = "",
        value: bool = False,
        command: Optional[Callable[[bool], Any]] = None,
        bg: str = theme.SURFACE,
    ) -> None:
        super().__init__(master, bg=bg)
        self.var = tk.BooleanVar(value=bool(value))
        self._command = command
        text = tk.Frame(self, bg=bg)
        text.pack(side="left", fill="x", expand=True)
        tk.Label(text, text=title, bg=bg, fg=theme.TEXT, font=font(10, "bold"), anchor="w").pack(fill="x")
        if description:
            tk.Label(
                text, text=description, bg=bg, fg=theme.TEXT_MUTED, font=font(9), anchor="w", justify="left"
            ).pack(fill="x", pady=(2, 0))
        self.check = tk.Checkbutton(
            self,
            variable=self.var,
            command=self._changed,
            bg=bg,
            activebackground=bg,
            selectcolor=theme.SURFACE_RAISED,
            fg=theme.PURPLE,
            bd=0,
            highlightthickness=0,
            cursor="hand2",
        )
        self.check.pack(side="right", padx=(12, 0))

    def _changed(self) -> None:
        if self._command:
            self._command(self.var.get())

    def set(self, value: bool) -> None:
        self.var.set(bool(value))


class SectionTitle(tk.Frame):
    def __init__(self, master, title: str, subtitle: str = "", bg: str = theme.BACKGROUND) -> None:
        super().__init__(master, bg=bg)
        tk.Label(self, text=title, bg=bg, fg=theme.TEXT, font=font(15, "bold"), anchor="w").pack(fill="x")
        if subtitle:
            tk.Label(
                self, text=subtitle, bg=bg, fg=theme.TEXT_MUTED, font=font(9), anchor="w", justify="left"
            ).pack(fill="x", pady=(2, 0))


def divider(master, bg: str = theme.BORDER, pady: int = 8) -> tk.Frame:
    line = tk.Frame(master, bg=bg, height=1)
    line.pack(fill="x", pady=pady)
    return line


def badge(master, text: str, color: str = theme.PURPLE, bg: str = theme.PURPLE_SOFT) -> tk.Label:
    return tk.Label(
        master,
        text=text,
        bg=bg,
        fg=color,
        font=font(8, "bold"),
        padx=7,
        pady=2,
    )


def status_dot(master, online: bool, bg: str = theme.PANEL) -> tk.Canvas:
    canvas = tk.Canvas(master, width=10, height=10, bg=bg, highlightthickness=0, bd=0)
    canvas.create_oval(1, 1, 9, 9, fill=theme.ONLINE if online else theme.OFFLINE, outline="")
    return canvas


# ---------------------------------------------------------------------------
# row repainting
# ---------------------------------------------------------------------------
def collect_background_targets(widget, colors) -> list:
    """Collect ``widget`` and its descendants whose background is in ``colors``.

    List rows (chat rows, group cards) change their background on hover and
    selection.  Repainting only the direct child frames leaves the nested
    labels with their old, darker background, which looks like a black box
    behind every line of text.  Collecting the matching widgets once lets the
    row repaint the whole tree consistently.
    """
    wanted = {str(color).lower() for color in colors}
    targets = []

    def walk(node) -> None:
        try:
            background = str(node.cget("bg")).lower()
        except Exception:
            background = ""
        if background in wanted:
            targets.append(node)
        for child in node.winfo_children():
            walk(child)

    walk(widget)
    return targets


def paint_background(targets, color: str) -> None:
    """Repaint a set of widgets, keeping hover buttons' own state in sync."""
    for target in targets:
        try:
            target.configure(bg=color)
        except Exception:
            continue
        if isinstance(target, HoverButton):
            target._normal_bg = color
            target._hover_bg = color


# ---------------------------------------------------------------------------
# dialogs
# ---------------------------------------------------------------------------
class ModalDialog(tk.Toplevel):
    def __init__(self, parent, title: str, width: int = 460, height: int = 300, modal: bool = True) -> None:
        super().__init__(parent)
        self.title(title)
        self.configure(bg=theme.PANEL)
        self.resizable(False, False)
        self.transient(parent)
        self.result: Any = None
        self._parent = parent
        self._modal = modal
        self._build(width, height)
        self.update_idletasks()
        if modal:
            self._center(parent)
            try:
                self.grab_set()
            except Exception:
                pass

    def _build(self, width: int, height: int) -> None:
        # A thin purple rule and an accent line make dialogs read as layered
        # surfaces instead of the flat grey boxes Tk draws by default.
        accent = tk.Frame(self, bg=theme.PURPLE, height=3)
        accent.pack(fill="x")
        header = tk.Frame(self, bg=theme.PANEL)
        header.pack(fill="x", padx=20, pady=(16, 10))
        tk.Label(header, text=self.title(), bg=theme.PANEL, fg=theme.TEXT, font=font(15, "bold"), anchor="w").pack(
            fill="x"
        )
        separator = tk.Frame(self, bg=theme.BORDER, height=1)
        separator.pack(fill="x", padx=20)
        self.body = tk.Frame(self, bg=theme.PANEL)
        self.body.pack(fill="both", expand=True, padx=20, pady=16)
        self.footer = tk.Frame(self, bg=theme.PANEL)
        self.footer.pack(fill="x", padx=20, pady=(0, 18))
        self.geometry(f"{width}x{height}")

    def add_button(self, text: str, command: Callable, variant: str = "secondary") -> HoverButton:
        button = HoverButton(self.footer, text=text, command=command, variant=variant)
        button.pack(side="right", padx=(8, 0))
        return button

    def _center(self, parent) -> None:
        try:
            parent.update_idletasks()
            x = parent.winfo_rootx() + (parent.winfo_width() - self.winfo_width()) // 2
            y = parent.winfo_rooty() + (parent.winfo_height() - self.winfo_height()) // 3
            self.geometry(f"+{max(0, x)}+{max(0, y)}")
        except Exception:
            pass

    def show(self) -> Any:
        if self._modal:
            self.wait_window()
        return self.result

    def show_overlay(self, composer=None, height: int = 560) -> "ModalDialog":
        """Dock the picker above the composer like WhatsApp's attachment pane.

        Unlike the modal dialog this does not grab input or block the chat: the
        message list above the picker stays visible and scrollable.
        """
        try:
            self.update_idletasks()
            toplevel = composer.winfo_toplevel() if composer is not None else self._parent.winfo_toplevel()
            toplevel.update_idletasks()
            root_x = toplevel.winfo_rootx()
            root_y = toplevel.winfo_rooty()
            width = max(320, toplevel.winfo_width())
            if composer is not None and composer.winfo_ismapped():
                bottom = composer.winfo_rooty()
            else:
                bottom = root_y + toplevel.winfo_height()
            top = max(root_y + 40, bottom - height)
            self.geometry(f"{width}x{height}+{max(0, root_x)}+{max(0, top)}")
        except Exception:
            pass
        self.deiconify()
        self.lift()
        return self


def _dialog(parent, title: str, prompt: str, initial: str = "", show: str = "", width: int = 460) -> Optional[str]:
    dialog = ModalDialog(parent, title, width=width, height=250)
    tk.Label(
        dialog.body, text=prompt, bg=theme.PANEL, fg=theme.TEXT_MUTED, font=font(10), anchor="w", justify="left", wraplength=400
    ).pack(fill="x", pady=(0, 12))
    field = EntryField(dialog.body, value=initial, show=show, bg=theme.PANEL, width=40)
    field.pack(fill="x")
    field.focus()

    def accept(_event=None) -> None:
        dialog.result = field.get()
        dialog.destroy()

    field.entry.bind("<Return>", accept)
    dialog.add_button("Cancel", dialog.destroy, "ghost")
    dialog.add_button("OK", accept, "primary")
    return dialog.show()


def ask_text(parent, title: str, prompt: str, initial: str = "") -> Optional[str]:
    return _dialog(parent, title, prompt, initial)


def ask_password(parent, title: str, prompt: str) -> Optional[str]:
    return _dialog(parent, title, prompt, show="*")


def confirm(parent, title: str, message: str, danger: bool = False) -> bool:
    dialog = ModalDialog(parent, title, width=460, height=220)
    tk.Label(
        dialog.body, text=message, bg=theme.PANEL, fg=theme.TEXT, font=font(10), anchor="w", justify="left", wraplength=400
    ).pack(fill="x")

    def yes() -> None:
        dialog.result = True
        dialog.destroy()

    dialog.add_button("Cancel", dialog.destroy, "ghost")
    dialog.add_button("Confirm", yes, "danger" if danger else "primary")
    return bool(dialog.show())


def choose(parent, title: str, prompt: str, options: List[tuple[str, Any]]) -> Any:
    """A modal list of ``(label, value)`` options; returns the chosen value."""
    dialog = ModalDialog(parent, title, width=480, height=120 + 42 * len(options))
    tk.Label(
        dialog.body, text=prompt, bg=theme.PANEL, fg=theme.TEXT_MUTED, font=font(10), anchor="w", justify="left", wraplength=420
    ).pack(fill="x", pady=(0, 12))
    for label, value in options:
        def pick(v=value) -> None:
            dialog.result = v
            dialog.destroy()

        HoverButton(dialog.body, text=label, command=pick, variant="secondary", anchor="w", padx=14).pack(
            fill="x", pady=3
        )
    dialog.add_button("Cancel", dialog.destroy, "ghost")
    return dialog.show()


def show_error(parent, title: str, message: str) -> None:
    dialog = ModalDialog(parent, title, width=460, height=210)
    tk.Label(
        dialog.body, text=message, bg=theme.PANEL, fg=theme.DANGER, font=font(10), anchor="w", justify="left", wraplength=400
    ).pack(fill="x")
    dialog.add_button("Close", dialog.destroy, "primary")
    dialog.show()


def show_info(parent, title: str, message: str) -> None:
    dialog = ModalDialog(parent, title, width=460, height=210)
    tk.Label(
        dialog.body, text=message, bg=theme.PANEL, fg=theme.TEXT, font=font(10), anchor="w", justify="left", wraplength=400
    ).pack(fill="x")
    dialog.add_button("Close", dialog.destroy, "primary")
    dialog.show()


class Toast(tk.Frame):
    """A short-lived message in the bottom-right corner of the window."""

    def __init__(self, master, text: str, kind: str = "info", duration: int = 3500) -> None:
        color = {
            "info": theme.PURPLE,
            "ok": theme.SUCCESS,
            "error": theme.DANGER,
            "warn": theme.WARNING,
        }.get(kind, theme.PURPLE)
        super().__init__(
            master,
            bg=theme.SURFACE_RAISED,
            highlightbackground=color,
            highlightthickness=1,
        )
        tk.Label(
            self, text=text, bg=theme.SURFACE_RAISED, fg=theme.TEXT, font=font(9), padx=14, pady=9, wraplength=340, justify="left"
        ).pack()
        self.place(relx=1.0, rely=1.0, x=-20, y=-20, anchor="se")
        self.after(duration, self.destroy)


def toast(master, text: str, kind: str = "info") -> None:
    try:
        Toast(master.winfo_toplevel(), text, kind)
    except Exception:
        pass


# ---------------------------------------------------------------------------
# menu
# ---------------------------------------------------------------------------
def make_menu(parent) -> tk.Menu:
    return tk.Menu(
        parent,
        tearoff=0,
        bg=theme.SURFACE_RAISED,
        fg=theme.TEXT,
        activebackground=theme.PURPLE,
        activeforeground=theme.WHITE,
        bd=0,
        activeborderwidth=0,
        relief="flat",
        font=font(9),
    )
