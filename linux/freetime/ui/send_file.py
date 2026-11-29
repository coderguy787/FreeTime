"""The "send a file" dialog.

The old flow was two disconnected system dialogs: a bare file chooser with no
filters, followed by a tiny list asking public/protected.  The second dialog
was too short for its content, so the protected option could be clipped off —
which is why only public uploads seemed possible.

This dialog keeps the whole decision in one place: pick a file (with useful
type filters), see a preview, and choose Private or Public before sending.
Private is the default because that is the safe choice.
"""

from __future__ import annotations

import os
import tkinter as tk
from tkinter import filedialog
from typing import Optional, Tuple

from PIL import Image

from . import theme
from .animated import AnimatedImage
from .widgets import HoverButton, ModalDialog, human_size, show_error

# Filters are deliberately broad and human-readable.  "All files" uses "*" so
# Linux file managers still show extension-less files.
FILETYPES = [
    ("All files", "*"),
    ("Images", "*.png *.jpg *.jpeg *.gif *.webp *.bmp *.tif *.tiff *.svg"),
    ("Videos", "*.mp4 *.mov *.mkv *.webm *.avi *.m4v *.wmv"),
    ("Audio", "*.mp3 *.wav *.ogg *.m4a *.flac *.aac *.opus"),
    (
        "Documents",
        "*.pdf *.txt *.md *.rtf *.doc *.docx *.odt *.xls *.xlsx *.ods "
        "*.ppt *.pptx *.odp *.csv *.json *.xml *.zip *.tar *.gz *.7z",
    ),
]

_IMAGE_EXTS = {".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".tif", ".tiff", ".svg"}


def _looks_like_image(path: str) -> bool:
    return os.path.splitext(path or "")[1].lower() in _IMAGE_EXTS


def _kind_label(path: str) -> str:
    ext = os.path.splitext(path or "")[1].lower().lstrip(".")
    if ext in {"png", "jpg", "jpeg", "gif", "webp", "bmp", "tif", "tiff", "svg"}:
        return f"{ext.upper()} image"
    if ext in {"mp4", "mov", "mkv", "webm", "avi", "m4v", "wmv"}:
        return f"{ext.upper()} video"
    if ext in {"mp3", "wav", "ogg", "m4a", "flac", "aac", "opus"}:
        return f"{ext.upper()} audio"
    if ext == "pdf":
        return "PDF document"
    return (ext.upper() + " file") if ext else "File"


class SendFileDialog(ModalDialog):
    """Choose a file, preview it, and pick Private or Public."""

    _last_dir = ""

    def __init__(self, parent, initial_path: str = "") -> None:
        super().__init__(parent, "Send a file", width=620, height=640)
        self.resizable(True, True)
        self.result: Optional[Tuple[str, str]] = None
        self._path = ""
        self._preview = None
        self.mode_var = tk.StringVar(master=self, value="protected")
        self._build_dialog()
        if initial_path:
            self._select(initial_path)
        self.mode_var.trace_add("write", lambda *_args: self._update_mode_hint())

    # -- layout ------------------------------------------------------------
    def _build_dialog(self) -> None:
        tk.Label(
            self.body,
            text="Choose a file, then decide who can open it.",
            bg=theme.PANEL,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9),
            anchor="w",
        ).pack(fill="x", pady=(0, 10))

        self.chooser = tk.Frame(
            self.body,
            bg=theme.SURFACE,
            highlightbackground=theme.PURPLE,
            highlightthickness=1,
            cursor="hand2",
        )
        self.chooser.pack(fill="x", pady=(0, 12))
        self.chooser.bind("<Button-1>", lambda _event: self._browse())
        icon = tk.Label(
            self.chooser, text="📂", bg=theme.SURFACE, fg=theme.PURPLE, font=("DejaVu Sans", 24)
        )
        icon.pack(side="left", padx=(16, 10), pady=14)
        chooser_text = tk.Frame(self.chooser, bg=theme.SURFACE)
        chooser_text.pack(side="left", fill="x", expand=True, pady=12)
        choose_title = tk.Label(
            chooser_text,
            text="Click to choose a file",
            bg=theme.SURFACE,
            fg=theme.TEXT,
            font=("DejaVu Sans", 10, "bold"),
            anchor="w",
        )
        choose_title.pack(fill="x")
        choose_hint = tk.Label(
            chooser_text,
            text="Images, videos, audio and documents are supported.",
            bg=theme.SURFACE,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 8),
            anchor="w",
        )
        choose_hint.pack(fill="x")
        for widget in (icon, chooser_text, choose_title, choose_hint):
            widget.bind("<Button-1>", lambda _event: self._browse())
        HoverButton(
            self.chooser,
            text="Browse…",
            command=self._browse,
            variant="secondary",
            padx=12,
            pady=5,
            size=9,
        ).pack(side="right", padx=12)

        info = tk.Frame(self.body, bg=theme.PANEL)
        info.pack(fill="x", pady=(0, 10))
        info.grid_columnconfigure(1, weight=1)
        self.preview_holder = tk.Frame(
            info,
            bg=theme.SURFACE,
            width=190,
            height=150,
            highlightbackground=theme.BORDER,
            highlightthickness=1,
        )
        self.preview_holder.grid(row=0, column=0, rowspan=3, sticky="nw", padx=(0, 14))
        self.preview_holder.grid_propagate(False)
        self._placeholder("No file selected")

        self.name_label = tk.Label(
            info,
            text="Nothing selected",
            bg=theme.PANEL,
            fg=theme.TEXT,
            font=("DejaVu Sans", 10, "bold"),
            anchor="w",
            justify="left",
            wraplength=360,
        )
        self.name_label.grid(row=0, column=1, sticky="ew")
        self.meta_label = tk.Label(
            info,
            text="Pick a file to see its size and type.",
            bg=theme.PANEL,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9),
            anchor="w",
            justify="left",
            wraplength=360,
        )
        self.meta_label.grid(row=1, column=1, sticky="ew", pady=(4, 0))
        self.change_button = HoverButton(
            info, text="Choose a different file", command=self._browse, variant="ghost", padx=8, pady=3, size=8
        )
        self.change_button.grid(row=2, column=1, sticky="w", pady=(8, 0))
        self.change_button.grid_remove()

        tk.Label(
            self.body,
            text="Who can open this file?",
            bg=theme.PANEL,
            fg=theme.TEXT,
            font=("DejaVu Sans", 10, "bold"),
            anchor="w",
        ).pack(fill="x", pady=(4, 6))

        modes = tk.Frame(self.body, bg=theme.PANEL)
        modes.pack(fill="x")
        self.private_radio = tk.Radiobutton(
            modes,
            text="🔒  Private (encrypted)",
            variable=self.mode_var,
            value="protected",
            indicatoron=False,
            bg=theme.SURFACE,
            fg=theme.TEXT,
            activebackground=theme.SURFACE_HOVER,
            activeforeground=theme.TEXT,
            selectcolor=theme.PURPLE_SOFT,
            font=("DejaVu Sans", 9, "bold"),
            anchor="w",
            padx=14,
            pady=9,
            bd=0,
            highlightthickness=1,
            highlightbackground=theme.BORDER,
            cursor="hand2",
        )
        self.private_radio.pack(fill="x", pady=(0, 6))
        self.public_radio = tk.Radiobutton(
            modes,
            text="🌐  Public",
            variable=self.mode_var,
            value="public",
            indicatoron=False,
            bg=theme.SURFACE,
            fg=theme.TEXT,
            activebackground=theme.SURFACE_HOVER,
            activeforeground=theme.TEXT,
            selectcolor=theme.PURPLE_SOFT,
            font=("DejaVu Sans", 9, "bold"),
            anchor="w",
            padx=14,
            pady=9,
            bd=0,
            highlightthickness=1,
            highlightbackground=theme.BORDER,
            cursor="hand2",
        )
        self.public_radio.pack(fill="x")

        self.mode_hint = tk.Label(
            self.body,
            text="",
            bg=theme.PANEL,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 8),
            anchor="w",
            justify="left",
            wraplength=560,
        )
        self.mode_hint.pack(fill="x", pady=(8, 0))
        self._update_mode_hint()

        self.add_button("Cancel", self.destroy, "ghost")
        self.send_button = self.add_button("Send file", self._send, "primary")
        self.send_button.configure(state="disabled")

    # -- helpers -----------------------------------------------------------
    def _placeholder(self, text: str) -> None:
        for child in self.preview_holder.winfo_children():
            child.destroy()
        tk.Label(
            self.preview_holder,
            text=text,
            bg=theme.SURFACE,
            fg=theme.TEXT_FAINT,
            font=("DejaVu Sans", 8),
            wraplength=160,
            justify="center",
        ).pack(fill="both", expand=True)

    def _browse(self) -> None:
        try:
            path = filedialog.askopenfilename(
                parent=self,
                title="Choose a file to send",
                initialdir=self._last_dir or os.path.expanduser("~"),
                filetypes=FILETYPES,
            )
        except Exception as exc:  # noqa: BLE001
            show_error(self, "Choose a file", str(exc))
            return
        if path:
            self._select(path)

    def _select(self, path: str) -> None:
        if not os.path.isfile(path):
            show_error(self, "Choose a file", f"“{path}” is not a readable file.")
            return
        self._path = path
        SendFileDialog._last_dir = os.path.dirname(path)
        try:
            size = os.path.getsize(path)
        except OSError:
            size = 0
        self.name_label.configure(text=os.path.basename(path))
        self.meta_label.configure(text=f"{_kind_label(path)} · {human_size(size)}")
        self.change_button.grid()
        self.send_button.configure(state="normal")
        self._show_preview(path)

    def _show_preview(self, path: str) -> None:
        for child in self.preview_holder.winfo_children():
            child.destroy()
        self._preview = None
        if _looks_like_image(path):
            try:
                # Validate before handing it to the animated widget so an SVG or
                # a corrupt file gets a useful icon instead of a blank card.
                with Image.open(path) as probe:
                    probe.verify()
                self._preview = AnimatedImage(
                    self.preview_holder, path, max_size=(180, 140), bg=theme.SURFACE
                )
                self._preview.pack(fill="both", expand=True, padx=5, pady=5)
                return
            except Exception:
                pass
        tk.Label(
            self.preview_holder,
            text="🎬" if _kind_label(path).endswith(("video", "audio")) else "📄",
            bg=theme.SURFACE,
            fg=theme.PURPLE,
            font=("DejaVu Sans", 34),
        ).pack(fill="both", expand=True)

    def _update_mode_hint(self) -> None:
        if self.mode_var.get() == "public":
            text = (
                "Public — anyone who can see this chat can open and download the file. "
                "Use this for pictures or GIFs you want shown inline."
            )
        else:
            text = (
                "Private — the file is AES-256 encrypted. The recipient must request "
                "access and you approve each download. This is the safer default."
            )
        try:
            self.mode_hint.configure(text=text)
        except tk.TclError:
            pass

    def _send(self) -> None:
        if not self._path or not os.path.isfile(self._path):
            show_error(self, "Send a file", "Choose a file first.")
            return
        mode = self.mode_var.get()
        if mode not in {"protected", "public"}:
            mode = "protected"
        self.result = (self._path, mode)
        self.destroy()
