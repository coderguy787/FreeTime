"""Private and group conversation view.

Renders encrypted message history, the composer, attachments, reactions,
replies and the per-message / per-conversation action menus.
"""

from __future__ import annotations

from dataclasses import asdict
import os
import shutil
import subprocess
import time
import tkinter as tk
from tkinter import filedialog
from typing import Any, Dict, List, Optional

from PIL import Image, ImageTk

from .. import media_files, media_markers, offline, peer_delivery, sticker_cache
from ..api import api
from ..local_db import local_db
from ..models import Group, Message, User
from ..state import store
from . import theme
from .animated import AnimatedImage, decode_frames
from .gif_picker import GifPickerDialog, download_bytes as download_gif_bytes
from .send_file import SendFileDialog
from .widgets import (
    Avatar,
    ElidedLabel,
    HoverButton,
    ModalDialog,
    ScrollFrame,
    ask_text,
    choose,
    confirm,
    format_day,
    format_time,
    human_size,
    make_menu,
    show_error,
    show_info,
    toast,
)

EMOJIS = ["👍", "❤️", "😂", "😮", "😢", "🔥"]

class ImageViewerDialog(ModalDialog):
    """Show an attachment large inside the client.

    The old "Open" button handed the file to the desktop image viewer, which
    looked exactly like a download. Public pictures should open here first;
    saving is a separate, explicit action.
    """

    def __init__(self, parent, path: str, title: str = "Image") -> None:
        self._path = path
        self._animated = None
        try:
            with Image.open(path) as probe:
                width, height = probe.size
        except Exception:
            width, height = 0, 0
        max_w = max(320, min(1100, parent.winfo_screenwidth() - 140))
        max_h = max(240, min(820, parent.winfo_screenheight() - 200))
        if width and height:
            scale = min(max_w / max(1, width), max_h / max(1, height), 1.0)
            view_w = max(1, int(width * scale))
            view_h = max(1, int(height * scale))
        else:
            view_w, view_h = 480, 300
        super().__init__(parent, title, width=view_w + 48, height=view_h + 132)
        self.resizable(True, True)
        try:
            if width and height:
                # AnimatedImage also handles stills, so GIFs keep playing here.
                self._animated = AnimatedImage(
                    self.body, path, max_size=(view_w, view_h), bg=theme.PANEL
                )
                self._animated.pack(fill="both", expand=True)
            else:
                tk.Label(
                    self.body, text="This image could not be displayed.",
                    bg=theme.PANEL, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 10),
                ).pack(fill="both", expand=True)
        except Exception:
            pass
        self.add_button("Close", self.destroy, "ghost")
        self.add_button("Save as…", self._save_as, "secondary")

    def _save_as(self) -> None:
        try:
            initial = os.path.basename(self._path)
            target = filedialog.asksaveasfilename(parent=self, title="Save image", initialfile=initial)
            if target:
                shutil.copy2(self._path, target)
                toast(self, f"Saved to {target}", "ok")
        except Exception as exc:
            show_error(self, "Save image", str(exc))



def _message_id(payload: Any) -> str:
    if isinstance(payload, dict):
        for key in ("messageId", "id", "_id"):
            value = payload.get(key)
            if value:
                return str(value)
        nested = payload.get("message")
        if isinstance(nested, dict):
            return _message_id(nested)
    return ""


def _save_local(message: Message, conversation_id: str) -> None:
    try:
        extra: Dict[str, Any] = {
            "replyToMessageId": message.reply_to_message_id,
            "replyToUsername": message.reply_to_username,
            "replyToText": message.reply_to_text,
            "reactions": message.reactions,
            "stickerId": message.sticker_id,
            "packId": message.pack_id,
            "stickerEmoji": message.sticker_emoji,
            "senderUsername": message.sender_username,
            "senderDisplayName": message.sender_display_name,
            "senderAvatar": message.sender_avatar,
        }
        attachment = message.attachment
        if attachment is not None:
            extra.update(
                {
                    "mediaId": attachment.media_id,
                    "mediaName": attachment.file_name,
                    "mediaType": attachment.mime_type,
                    "mediaSize": attachment.size,
                    "mediaShareMode": attachment.share_mode,
                }
            )
        local_db.save_message(
            conversation_id=conversation_id,
            kind="group" if message.is_group else "private",
            message_id=message.message_id,
            sender_id=message.sender_id,
            content=message.content,
            timestamp=message.timestamp,
            sender_username=message.sender_username,
            recipient_id=message.recipient_id,
            extra=extra,
        )
    except Exception:
        pass


class MessageBubble(tk.Frame):
    def __init__(self, master, message: Message, panel: "ConversationPanel") -> None:
        super().__init__(master, bg=theme.BACKGROUND)
        self.message = message
        self.panel = panel
        self.mine = message.sender_id == store.user.user_id
        self._selected = False
        self._preview_photo = None
        self._wrap_labels: List[tk.Label] = []
        self._build()
        self._bind_tree(self)

    def set_wrap(self, width: int) -> None:
        for label in self._wrap_labels:
            try:
                label.configure(wraplength=width)
            except Exception:
                pass

    def _stamp_text(self) -> str:
        if self.mine and self.message.status == "pending":
            return "sending…"
        if self.mine and self.message.status == "failed":
            return "not sent"
        return format_time(self.message.timestamp)

    def refresh_status(self) -> None:
        """Update the footer in place instead of rebuilding the whole chat."""
        try:
            self.stamp_label.configure(text=self._stamp_text())
        except tk.TclError:
            pass

    # -- build -------------------------------------------------------------
    def _build(self) -> None:
        row = tk.Frame(self, bg=theme.BACKGROUND)
        row.pack(anchor="e" if self.mine else "w", fill="x")
        self.row = row

        # Stickers are artwork, not text in a bubble: draw them without the
        # chat chrome so the image itself is the message.
        if self.message.sticker_id:
            self._build_sticker()
            return

        bubble_bg = theme.PURPLE_DARK if self.mine else theme.SURFACE_RAISED
        self._bubble_bg = bubble_bg
        self.bubble = tk.Frame(
            row,
            bg=bubble_bg,
            highlightbackground=theme.PURPLE,
            highlightthickness=2 if self._selected else 1,
            padx=11,
            pady=8,
        )
        self.bubble.pack(anchor="e" if self.mine else "w")

        if self.panel.is_group and not self.mine:
            author = tk.Label(
                self.bubble,
                text=self.message.author,
                bg=bubble_bg,
                fg=theme.PURPLE,
                font=("DejaVu Sans", 9, "bold"),
                anchor="w",
                justify="left",
                wraplength=self.panel.wrap_width(),
            )
            author.pack(fill="x", pady=(0, 3))
            self._wrap_labels.append(author)

        if self.message.reply_to_message_id or self.message.reply_to_text:
            self._build_reply(bubble_bg)

        content = self.message.content or ""
        if content:
            self.content_label = tk.Label(
                self.bubble,
                text=content,
                bg=bubble_bg,
                fg=theme.WHITE if self.mine else theme.TEXT,
                font=("DejaVu Sans", 10),
                justify="left",
                anchor="w",
                wraplength=self.panel.wrap_width(),
            )
            self.content_label.pack(fill="x", anchor="w")
            self._wrap_labels.append(self.content_label)

        if self.message.attachment is not None:
            self._build_attachment(bubble_bg)

        footer = tk.Frame(self.bubble, bg=bubble_bg)
        footer.pack(fill="x", pady=(4, 0))
        self.stamp_label = tk.Label(
            footer,
            text=self._stamp_text(),
            bg=bubble_bg,
            fg="#D9D0FF" if self.mine else theme.TEXT_FAINT,
            font=("DejaVu Sans", 7),
        )
        self.stamp_label.pack(side="left")
        if self.message.reactions:
            tk.Label(
                footer,
                text=self.message.reaction_summary(),
                bg=bubble_bg,
                fg=theme.WHITE if self.mine else theme.TEXT_MUTED,
                font=("DejaVu Sans", 8),
                cursor="hand2",
            ).pack(side="right", padx=(8, 0))

    def _build_sticker(self) -> None:
        """Draw a sticker as a bare, larger image with only a faint stamp."""
        self._bubble_bg = theme.BACKGROUND
        self.bubble = tk.Frame(self.row, bg=theme.BACKGROUND)
        self.bubble.pack(anchor="e" if self.mine else "w", padx=2, pady=2)
        holder = tk.Frame(self.bubble, bg=theme.BACKGROUND, cursor="hand2")
        holder.pack()
        holder.bind("<Button-1>", self._sticker_click)
        self.panel.load_sticker(self.message, holder)
        footer = tk.Frame(self.bubble, bg=theme.BACKGROUND)
        footer.pack(fill="x")
        self.stamp_label = tk.Label(
            footer,
            text=self._stamp_text(),
            bg=theme.BACKGROUND,
            fg=theme.TEXT_FAINT,
            font=("DejaVu Sans", 7),
        )
        self.stamp_label.pack(side="left")

    def _sticker_click(self, _event=None) -> None:
        self.panel.open_sticker(self.message)

    def _build_reply(self, bg: str) -> None:
        # A reply preview is a real quote, not a one-line caption. Use a
        # slightly inset card with readable type and let the quoted text wrap
        # to the bubble width so it is never cut off or squashed.
        box = tk.Frame(
            self.bubble,
            bg=theme.SURFACE,
            highlightbackground=theme.PURPLE,
            highlightthickness=0,
            padx=11,
            pady=9,
        )
        box.pack(fill="x", pady=(0, 7))
        bar = tk.Frame(box, bg=theme.PURPLE, width=5)
        bar.pack(side="left", fill="y", padx=(0, 10))
        text = tk.Frame(box, bg=theme.SURFACE)
        text.pack(side="left", fill="x", expand=True)
        who = self.message.reply_to_username or "Message"
        tk.Label(
            text,
            text=f"Replying to {who}",
            bg=theme.SURFACE,
            fg=theme.PURPLE,
            font=("DejaVu Sans", 10, "bold"),
            anchor="w",
            justify="left",
            wraplength=self.panel.wrap_width(),
        ).pack(fill="x")
        quoted = self.message.reply_to_text or ""
        tk.Label(
            text,
            text=quoted,
            bg=theme.SURFACE,
            fg=theme.TEXT,
            font=("DejaVu Sans", 10),
            anchor="w",
            justify="left",
            wraplength=max(180, self.panel.wrap_width() - 36),
        ).pack(fill="x", pady=(3, 0))

    def _build_attachment(self, bg: str) -> None:
        attachment = self.message.attachment
        card = tk.Frame(self.bubble, bg=theme.SURFACE, highlightbackground=theme.BORDER, highlightthickness=1)
        card.pack(fill="x", pady=(5, 0))
        inner = tk.Frame(card, bg=theme.SURFACE)
        inner.pack(fill="x", padx=10, pady=8)

        self.preview_holder = None
        if attachment.is_image or attachment.is_video:
            cached = media_files.cached_path(attachment.media_id, attachment.file_name)
            if attachment.share_mode == "public" or cached:
                self.preview_holder = tk.Frame(inner, bg=theme.SURFACE)
                self.preview_holder.pack(anchor="w", pady=(0, 6))
                placeholder = tk.Label(
                    self.preview_holder,
                    bg=theme.SURFACE,
                    fg=theme.TEXT_MUTED,
                    text=("Loading video preview…" if attachment.is_video else "Loading preview…"),
                    font=("DejaVu Sans", 8),
                )
                placeholder.pack()
                self.panel.load_thumbnail(attachment, self.preview_holder, self.message)

        title = tk.Frame(inner, bg=theme.SURFACE)
        title.pack(fill="x")
        icon = "🔒" if attachment.share_mode != "public" else (
            "▶" if attachment.is_video else ("🖼" if attachment.is_image else "📎")
        )
        tk.Label(title, text=icon, bg=theme.SURFACE, fg=theme.PURPLE, font=("DejaVu Sans", 14)).pack(side="left")
        meta = tk.Frame(title, bg=theme.SURFACE)
        meta.pack(side="left", fill="x", expand=True, padx=(8, 0))
        ElidedLabel(
            meta, text=attachment.file_name, bg=theme.SURFACE, fg=theme.TEXT,
            font=("DejaVu Sans", 9, "bold"), anchor="w",
        ).pack(fill="x")
        mode = "Public file" if attachment.share_mode == "public" else "Protected · AES-256"
        if attachment.size:
            mode += f" · {human_size(attachment.size)}"
        tk.Label(meta, text=mode, bg=theme.SURFACE, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8), anchor="w").pack(fill="x")

        actions = tk.Frame(inner, bg=theme.SURFACE)
        actions.pack(fill="x", pady=(7, 0))
        is_public = attachment.share_mode == "public"
        if is_public and (attachment.is_image or attachment.is_video):
            # Opening a picture must show it in the client, never hand it to
            # the desktop image viewer (which looked like a download).
            HoverButton(
                actions,
                text=("Play" if attachment.is_video else "Open"),
                command=lambda: self.panel.open_attachment(self.message),
                variant="secondary",
                padx=10,
                pady=4,
                size=8,
            ).pack(side="left")
            HoverButton(
                actions,
                text="Download",
                command=lambda: self.panel.save_attachment(self.message),
                variant="ghost",
                padx=10,
                pady=4,
                size=8,
            ).pack(side="left", padx=(6, 0))
        elif is_public:
            HoverButton(
                actions,
                text="Download",
                command=lambda: self.panel.save_attachment(self.message),
                variant="secondary",
                padx=10,
                pady=4,
                size=8,
            ).pack(side="left")
        else:
            HoverButton(
                actions,
                text="Download",
                command=lambda: self.panel.download_attachment(self.message),
                variant="secondary",
                padx=10,
                pady=4,
                size=8,
            ).pack(side="left")

    # -- interaction -------------------------------------------------------
    def _bind_tree(self, widget) -> None:
        widget.bind("<Button-3>", self._right_click)
        widget.bind("<Button-2>", self._right_click)
        widget.bind("<Button-1>", self._left_click)
        for child in widget.winfo_children():
            self._bind_tree(child)

    def _left_click(self, _event=None) -> None:
        if self.panel.selection_mode:
            self.panel.toggle_selection(self.message)
            return "break"
        return None

    def _right_click(self, event) -> None:
        self.panel.open_message_menu(event, self.message)
        return "break"

    def set_selected(self, selected: bool) -> None:
        self._selected = selected
        self.bubble.configure(highlightthickness=2 if selected else 1)
        self.bubble.configure(highlightbackground=theme.PURPLE if selected else theme.BORDER_LIGHT)


class ConversationPanel(tk.Frame):
    def __init__(
        self,
        master,
        conversation_id: str,
        title: str,
        is_group: bool = False,
        avatar_url: str = "",
        shell=None,
    ) -> None:
        super().__init__(master, bg=theme.BACKGROUND)
        self.conversation_id = conversation_id
        self.is_group = is_group
        if not is_group and conversation_id:
            peer = store.resolve_peer(
                conversation_id,
                User(user_id=conversation_id, display_name=title, avatar=avatar_url),
            )
            title = peer.label if peer.label != "Unknown user" else (title or "Private chat")
            avatar_url = peer.avatar or avatar_url
        self.title = title or "Conversation"
        self.avatar_url = avatar_url
        self.shell = shell
        self.app = shell.app if shell is not None else None
        self.reply_to: Optional[Message] = None
        self.selection_mode = False
        self.selected: Dict[str, Message] = {}
        self._messages: List[Message] = []
        self._bubbles: Dict[str, MessageBubble] = {}
        self._pending_sends: Dict[str, Message] = {}
        self._empty_mascot: Optional[ImageTk.PhotoImage] = None
        self._empty_label: Optional[tk.Label] = None
        self._last_day = ""
        self._wrap = 0
        self._typing_sent = 0.0
        self._group: Optional[Group] = None
        self._picker_window: Optional[tk.Toplevel] = None
        self._build()

    # -- build -------------------------------------------------------------
    def _build(self) -> None:
        self.grid_rowconfigure(1, weight=1)
        self.grid_columnconfigure(0, weight=1)

        header = tk.Frame(self, bg=theme.PANEL, height=68)
        header.grid(row=0, column=0, sticky="ew")
        header.grid_propagate(False)
        header.grid_columnconfigure(1, weight=1)
        self.header = header

        self.avatar = Avatar(header, name=self.title, url=self.avatar_url, size=42, bg=theme.PANEL)
        self.avatar.grid(row=0, column=0, rowspan=2, padx=(16, 10), pady=12)
        if not self.is_group:
            self.avatar.configure(cursor="hand2")
            self.avatar.bind("<Button-1>", lambda _event: self.show_profile())

        self.title_label = ElidedLabel(
            header, text=self.title, bg=theme.PANEL, fg=theme.TEXT, font=("DejaVu Sans", 12, "bold"), anchor="w"
        )
        self.title_label.grid(row=0, column=1, sticky="ew", pady=(12, 0))
        self.subtitle_label = ElidedLabel(
            header, text=self._subtitle(), bg=theme.PANEL, fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 8), anchor="w",
        )
        self.subtitle_label.grid(row=1, column=1, sticky="ew")

        if not self.is_group:
            HoverButton(
                header, text="📞  Call", command=self.start_call, variant="secondary", padx=12, pady=5, size=9
            ).grid(row=0, column=2, rowspan=2, padx=(6, 2))
        else:
            HoverButton(
                header, text="ⓘ  Info", command=self.show_group_info, variant="secondary", padx=12, pady=5, size=9
            ).grid(row=0, column=2, rowspan=2, padx=(6, 2))
        HoverButton(
            header, text="⋮", command=self.open_conversation_menu, variant="ghost", padx=10, pady=4, size=14
        ).grid(row=0, column=3, rowspan=2, padx=(2, 12))

        self.messages = ScrollFrame(self, bg=theme.BACKGROUND)
        self.messages.grid(row=1, column=0, sticky="nsew")
        # Long messages wrap to the real bubble width instead of a fixed 480px
        # that clips on a narrow window and wastes space on a wide one.
        self.bind("<Configure>", self._on_resize, add="+")

        bottom = tk.Frame(self, bg=theme.PANEL)
        bottom.grid(row=2, column=0, sticky="ew")
        bottom.grid_columnconfigure(0, weight=1)

        self.selection_bar = tk.Frame(bottom, bg=theme.PURPLE_SOFT)
        self.selection_label = tk.Label(
            self.selection_bar, text="", bg=theme.PURPLE_SOFT, fg=theme.PURPLE,
            font=("DejaVu Sans", 9, "bold"), anchor="w",
        )
        self.selection_label.pack(side="left", padx=14, pady=8)
        HoverButton(self.selection_bar, text="Cancel", command=self.exit_selection, variant="ghost", padx=10, pady=4, size=8).pack(
            side="right", padx=(4, 12), pady=5
        )
        HoverButton(self.selection_bar, text="Delete", command=self.delete_selected, variant="danger", padx=10, pady=4, size=8).pack(
            side="right", padx=4, pady=5
        )
        HoverButton(self.selection_bar, text="Forward", command=self.forward_selected, variant="secondary", padx=10, pady=4, size=8).pack(
            side="right", padx=4, pady=5
        )

        self.reply_bar = tk.Frame(bottom, bg=theme.SURFACE)
        reply_text = tk.Frame(self.reply_bar, bg=theme.SURFACE)
        reply_text.pack(side="left", fill="x", expand=True, padx=(14, 8), pady=6)
        self.reply_label = ElidedLabel(
            reply_text, text="", bg=theme.SURFACE, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8), anchor="w"
        )
        self.reply_label.pack(fill="x")
        HoverButton(self.reply_bar, text="✕", command=self.cancel_reply, variant="ghost", padx=8, pady=2, size=9).pack(
            side="right", padx=(0, 10)
        )

        composer = tk.Frame(bottom, bg=theme.PANEL)
        composer.pack(fill="x", padx=12, pady=10)
        self.composer = composer
        self.bottom = bottom
        composer.grid_columnconfigure(3, weight=1)
        HoverButton(
            composer, text="📎", command=self.attach_file, variant="ghost", padx=8, pady=5, size=13
        ).grid(row=0, column=0, padx=(0, 4))
        HoverButton(
            composer, text="GIF", command=self.open_gif_picker, variant="ghost", padx=8, pady=5, size=9, bold=True
        ).grid(row=0, column=1, padx=(0, 6))
        HoverButton(
            composer, text="😊", command=self.open_emoji_picker, variant="ghost", padx=8, pady=5, size=12
        ).grid(row=0, column=2, padx=(0, 6))
        self.entry = tk.Entry(
            composer, bg=theme.SURFACE, fg=theme.TEXT, insertbackground=theme.TEXT,
            selectbackground=theme.PURPLE, selectforeground=theme.WHITE,
            relief="flat", bd=0, highlightthickness=0, font=("DejaVu Sans", 10),
        )
        self.entry.grid(row=0, column=3, sticky="ew", ipady=9, padx=(0, 6))
        self.entry.bind("<Return>", lambda _e: self.send_message())
        self.entry.bind("<KeyRelease>", self._on_typing)
        HoverButton(
            composer, text="Send", command=self.send_message, variant="primary", padx=18, pady=7, size=9, bold=True
        ).grid(row=0, column=4)

        self.reply_bar.pack_forget()
        self.selection_bar.pack_forget()

    def _subtitle(self) -> str:
        if self.is_group:
            group = store.find_group(self.conversation_id)
            if group is not None:
                return f"{group.member_count or len(group.members)} members · group chat"
            return "Group chat"
        if store.typing_now(self.conversation_id):
            return "typing…"
        peer = store.resolve_peer(self.conversation_id)
        if peer.username:
            return f"@{peer.username}"
        record = store.presence_for(self.conversation_id)
        if record is not None:
            return record.presence_label
        return "Private chat"

    def wrap_width(self) -> int:
        """Pixel width available for a message bubble's text."""
        try:
            width = self.messages.canvas.winfo_width()
        except Exception:
            width = 0
        if width <= 1:
            panel = self.winfo_width()
            width = panel - 80 if panel > 1 else 600
        # Bubble padding, the scrollbar and the avatar gutter.
        return max(180, width - 110)

    def _on_resize(self, _event=None) -> None:
        wrap = self.wrap_width()
        if wrap == self._wrap:
            return
        self._wrap = wrap
        for bubble in self._bubbles.values():
            bubble.set_wrap(wrap)

    def update_header(self, title: str = "", subtitle: str = "", avatar_url: str = "") -> None:
        if title:
            self.title = title
            self.title_label.set_text(title)
        if avatar_url:
            self.avatar_url = avatar_url
        self.avatar.set(self.title, self.avatar_url, store.is_online(self.conversation_id) if not self.is_group else None)
        self.subtitle_label.set_text(subtitle or self._subtitle())

    # -- history -----------------------------------------------------------
    def reload(self, force_clear: bool = False) -> None:
        if force_clear:
            if self.is_group:
                store.clear_group_messages(self.conversation_id)
            else:
                store.clear_private_messages(self.conversation_id)
        if self.app is None:
            self._render()
            return

        def work() -> List[Message]:
            if self.is_group:
                store.load_group_members(self.conversation_id)
                return store.load_group_messages(self.conversation_id)
            return store.load_private_messages(self.conversation_id)

        def done(messages) -> None:
            self._messages = list(messages or [])
            self._render()

        self.app.run_async(work, done, lambda exc: self._render())

    def _settle_optimistic(self, optimistic: Message, server_id: str, timestamp: int = 0) -> None:
        """Merge a local optimistic bubble with its server echo exactly once."""
        local_id = optimistic.message_id
        if local_id not in self._pending_sends:
            return
        self._pending_sends.pop(local_id, None)
        server_id = str(server_id or local_id)
        if server_id and server_id != local_id:
            try:
                local_db.delete_message(local_id)
            except Exception:
                pass
            if any(m.message_id == server_id for m in self._messages):
                # A socket echo already rendered this server message. Drop the
                # temporary bubble instead of showing the same message twice.
                bubble = self._bubbles.pop(local_id, None)
                if bubble is not None:
                    try:
                        bubble.destroy()
                    except Exception:
                        pass
                return
        optimistic.message_id = server_id
        optimistic.status = "delivered"
        if timestamp:
            optimistic.timestamp = int(timestamp)
        if self.is_group:
            store.append_group_message(self.conversation_id, optimistic)
        else:
            store.append_private_message(self.conversation_id, optimistic)
        _save_local(optimistic, self.conversation_id)
        bubble = self._bubbles.pop(local_id, None)
        if bubble is not None:
            existing = self._bubbles.get(server_id)
            if existing is not None and existing is not bubble:
                try:
                    existing.destroy()
                except Exception:
                    pass
            bubble.message = optimistic
            self._bubbles[server_id] = bubble
            bubble.refresh_status()
        else:
            self._render()

    def receive_message(self, message: Message) -> None:
        if not message.message_id:
            return
        if any(m.message_id == message.message_id for m in self._messages):
            return
        # Group sends and the private relay can echo the message back to the
        # sender before the REST response arrives. Match it to the optimistic
        # row by author/content/time instead of painting a second bubble.
        if message.sender_id == store.user.user_id:
            for pending in list(self._pending_sends.values()):
                if pending.content != message.content:
                    continue
                if abs((message.timestamp or 0) - (pending.timestamp or 0)) > 120000:
                    continue
                self._settle_optimistic(pending, message.message_id, message.timestamp or 0)
                return
        media_markers.hydrate(message)
        self._messages.append(message)
        self._messages.sort(key=lambda m: m.timestamp or 0)
        if self.is_group:
            store.append_group_message(self.conversation_id, message)
        else:
            store.append_private_message(self.conversation_id, message)
        _save_local(message, self.conversation_id)
        # Appending only the new bubble keeps every already-loaded image and
        # GIF on screen.  Rebuilding the whole history used to re-decode all
        # media whenever a single message arrived, which is what made busy
        # chats feel slow.  Fall back to a full render when the message is not
        # at the end (out-of-order delivery) or the panel was never drawn.
        if self._bubbles and self._messages and self._messages[-1] is message:
            self._append_bubble(message, scroll=True)
        else:
            self._render(scroll=True)

    def _append_bubble(self, message: Message, scroll: bool = True) -> MessageBubble:
        """Add one message bubble without touching the existing ones."""
        body = self.messages.body
        if self._empty_label is not None:
            try:
                self._empty_label.destroy()
            except tk.TclError:
                pass
            self._empty_label = None
        day = format_day(message.timestamp)
        if day and day != self._last_day:
            self._last_day = day
            tk.Label(
                body, text=day, bg=theme.BACKGROUND, fg=theme.TEXT_FAINT,
                font=("DejaVu Sans", 8, "bold"),
            ).pack(pady=(12, 4))
        bubble = MessageBubble(body, message, self)
        bubble.pack(fill="x", padx=12, pady=2)
        self._bubbles[message.message_id] = bubble
        if message.message_id in self.selected:
            bubble.set_selected(True)
        if scroll:
            try:
                self.messages.canvas.update_idletasks()
                self.messages.scroll_to_bottom()
            except tk.TclError:
                pass
        return bubble

    def _render(self, scroll: bool = False) -> None:
        self.messages.clear()
        self._bubbles = {}
        self._empty_label = None
        self._last_day = ""
        if not self._messages:
            wrapper = tk.Frame(self.messages.body, bg=theme.BACKGROUND)
            wrapper.pack(fill="both", expand=True, pady=(120, 40))
            try:
                from . import images

                mascot = images.mascot_thumb((96, 144))
                if mascot is not None:
                    self._empty_mascot = ImageTk.PhotoImage(mascot, master=self)
                    tk.Label(
                        wrapper, image=self._empty_mascot, bg=theme.BACKGROUND
                    ).pack(anchor="center")
            except Exception:
                pass
            self._empty_label = tk.Label(
                wrapper,
                text="No messages yet.\nSay hello, or send a file with the 📎 button.",
                bg=theme.BACKGROUND, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 10), justify="center",
            )
            self._empty_label.pack(anchor="center", pady=(12, 0))
        for message in self._messages:
            day = format_day(message.timestamp)
            if day and day != self._last_day:
                self._last_day = day
                tk.Label(
                    self.messages.body, text=day, bg=theme.BACKGROUND, fg=theme.TEXT_FAINT,
                    font=("DejaVu Sans", 8, "bold"),
                ).pack(pady=(12, 4))
            bubble = MessageBubble(self.messages.body, message, self)
            bubble.pack(fill="x", padx=12, pady=2)
            self._bubbles[message.message_id] = bubble
            if message.message_id in self.selected:
                bubble.set_selected(True)
        self.update_header()
        self._wrap = 0
        self._on_resize()
        self.messages.canvas.update_idletasks()
        self.messages.scroll_to_bottom()
        if scroll:
            self.messages.scroll_to_bottom()

    # -- sending -----------------------------------------------------------
    def _on_typing(self, _event=None) -> None:
        if self.is_group or not self.conversation_id:
            return
        if not store.is_friend(self.conversation_id):
            return
        now = time.time()
        if now - self._typing_sent < 3:
            return
        self._typing_sent = now
        if self.app is not None:
            self.app.run_async(lambda: api.send_typing(self.conversation_id))

    def send_message(
        self,
        sticker_id: str = "",
        pack_id: str = "",
        sticker_emoji: str = "",
    ) -> None:
        """Send typed text, or a sticker chosen from the picker.

        Sticker sends keep the marker in the body so other clients can recognise
        them, and send the structured fields alongside it when the API supports
        them. Existing text/media sends pass empty sticker fields and are
        unchanged.
        """
        if sticker_id:
            text = f"[Sticker: {sticker_id}] {sticker_emoji}".strip()
        else:
            text = self.entry.get().strip()
        if not text:
            return
        if not self.is_group and not store.is_friend(self.conversation_id):
            toast(self, "You can only message people on your friend list", "warn")
            return
        if self.is_group and offline.offline.is_down():
            toast(
                self,
                "Group chats and rooms are unavailable while servers are offline",
                "warn",
            )
            return
        reply = self.reply_to
        self.entry.delete(0, "end")
        self.cancel_reply()

        now = int(time.time() * 1000)
        optimistic = Message(
            message_id=f"local_{now}_{int(time.time_ns() % 100000)}",
            sender_id=store.user.user_id,
            recipient_id="" if self.is_group else self.conversation_id,
            content=text,
            timestamp=now,
            sender_username=store.user.username,
            sender_display_name=store.user.display_name,
            is_group=self.is_group,
            group_id=self.conversation_id if self.is_group else "",
            status="pending",
            reply_to_message_id=reply.message_id if reply else "",
            reply_to_username=reply.author if reply else "",
            reply_to_text=reply.content if reply else "",
            sticker_id=sticker_id,
            pack_id=pack_id,
            sticker_emoji=sticker_emoji,
        )
        self._pending_sends[optimistic.message_id] = optimistic
        self._messages.append(optimistic)
        if self._bubbles or self._empty_label is not None:
            self._append_bubble(optimistic, scroll=True)
        else:
            self._render(scroll=True)
        if self.app is not None:
            self.app.run_async(lambda: _save_local(optimistic, self.conversation_id), lambda _: None, lambda _: None)
        else:
            _save_local(optimistic, self.conversation_id)

        if not self.is_group and (offline.offline.is_down() or not store.connected):
            # Local database first. Ask any reachable same-account peer to take
            # the message; otherwise keep it in the durable outbox until the
            # master server returns.
            peer_payload = asdict(optimistic)
            peer_payload["message_id"] = optimistic.message_id

            def finish(peer_delivered: bool) -> None:
                local_id = optimistic.message_id
                self._pending_sends.pop(local_id, None)
                if peer_delivered:
                    optimistic.status = "delivered"
                    toast(self, "Delivered directly to a nearby device", "ok")
                else:
                    offline.offline.queue_private_message(
                        conversation_id=self.conversation_id,
                        recipient_id=self.conversation_id,
                        content=text,
                        extra={
                            "replyToMessageId": optimistic.reply_to_message_id,
                            "replyToUsername": optimistic.reply_to_username,
                            "replyToText": optimistic.reply_to_text,
                            "stickerId": sticker_id,
                            "packId": pack_id,
                            "stickerEmoji": sticker_emoji,
                            "localMessageId": local_id,
                        },
                    )
                    optimistic.status = "pending"
                    toast(
                        self,
                        "Saved offline — will send when a server or peer is available",
                        "info",
                    )
                bubble = self._bubbles.get(local_id)
                if bubble is not None:
                    bubble.refresh_status()

            def peer_work() -> bool:
                try:
                    return bool(
                        peer_delivery.peer_delivery.send_private(
                            self.conversation_id, peer_payload
                        )
                    )
                except Exception:
                    return False

            # peer_delivery waits up to 1.5s for an ACK. That wait used to run
            # on the Tk thread and froze the whole window on every offline send.
            self.app.run_async(peer_work, finish, lambda _exc: finish(False))
            return

        sticker_fields = dict(
            sticker_id=sticker_id,
            pack_id=pack_id,
            sticker_emoji=sticker_emoji,
        )

        def work():
            if self.is_group:
                return api.send_group_message(
                    self.conversation_id,
                    text,
                    reply_to_id=reply.message_id if reply else "",
                    message_id=optimistic.message_id,
                    **sticker_fields,
                )
            return api.send_message(
                self.conversation_id,
                text,
                reply_to_id=reply.message_id if reply else "",
                reply_to_username=reply.author if reply else "",
                reply_to_text=reply.content if reply else "",
                message_id=optimistic.message_id,
                **sticker_fields,
            )

        def done(result) -> None:
            ok, data = result
            if not ok:
                error_text = str(
                    data.get("error") if isinstance(data, dict) else (data or "")
                )
                self._pending_sends.pop(optimistic.message_id, None)
                if not self.is_group and "friend" in error_text.lower():
                    try:
                        local_db.delete_message(optimistic.message_id)
                    except Exception:
                        pass
                    self._messages = [
                        m for m in self._messages
                        if m.message_id != optimistic.message_id
                    ]
                    bubble = self._bubbles.pop(optimistic.message_id, None)
                    if bubble is not None:
                        try:
                            bubble.destroy()
                        except Exception:
                            pass
                    self._render()
                    toast(self, "You can only message people on your friend list", "error")
                    return
                if self.is_group:
                    optimistic.status = "failed"
                    bubble = self._bubbles.get(optimistic.message_id)
                    if bubble is not None:
                        bubble.refresh_status()
                    else:
                        self._render()
                    # Group messages never enter the private outbox.
                    try:
                        local_db.delete_message(optimistic.message_id)
                    except Exception:
                        pass
                    toast(self, "Group messages require a server connection.", "error")
                    return
                # A private message is never lost just because this request
                # failed: keep the local row and queue it for delivery.
                offline.offline.queue_private_message(
                    conversation_id=self.conversation_id,
                    recipient_id=self.conversation_id,
                    content=text,
                    extra={
                        "replyToMessageId": optimistic.reply_to_message_id,
                        "replyToUsername": optimistic.reply_to_username,
                        "replyToText": optimistic.reply_to_text,
                        "stickerId": sticker_id,
                        "packId": pack_id,
                        "stickerEmoji": sticker_emoji,
                        "localMessageId": optimistic.message_id,
                    },
                )
                optimistic.status = "pending"
                bubble = self._bubbles.get(optimistic.message_id)
                if bubble is not None:
                    bubble.refresh_status()
                else:
                    self._render()
                toast(self, "Saved offline — will send when online", "info")
                return
            payload = data.get("message") if isinstance(data, dict) else None
            if not isinstance(payload, dict):
                payload = data if isinstance(data, dict) else {}
            server_id = _message_id(payload) or optimistic.message_id
            self._settle_optimistic(
                optimistic,
                server_id,
                int(payload.get("timestamp") or 0) if isinstance(payload, dict) else 0,
            )

        def failed(exc: Exception) -> None:
            self._pending_sends.pop(optimistic.message_id, None)
            if self.is_group:
                optimistic.status = "failed"
                bubble = self._bubbles.get(optimistic.message_id)
                if bubble is not None:
                    bubble.refresh_status()
                else:
                    self._render()
                try:
                    local_db.delete_message(optimistic.message_id)
                except Exception:
                    pass
                toast(self, str(exc), "error")
                return
            offline.offline.queue_private_message(
                conversation_id=self.conversation_id,
                recipient_id=self.conversation_id,
                content=text,
                extra={
                    "replyToMessageId": optimistic.reply_to_message_id,
                    "replyToUsername": optimistic.reply_to_username,
                    "replyToText": optimistic.reply_to_text,
                    "stickerId": sticker_id,
                    "packId": pack_id,
                    "stickerEmoji": sticker_emoji,
                    "localMessageId": optimistic.message_id,
                },
            )
            optimistic.status = "pending"
            bubble = self._bubbles.get(optimistic.message_id)
            if bubble is not None:
                bubble.refresh_status()
            else:
                self._render()
            toast(self, "Saved offline — will send when online", "info")

        self.app.run_async(work, done, failed)

    # -- attachments -------------------------------------------------------
    def attach_file(self) -> None:
        choice = SendFileDialog(self).show()
        if not choice:
            return
        path, mode = choice
        self.send_file(path, mode)

    def send_file(self, path: str, mode: str = "protected") -> None:
        """Upload ``path`` and post the media marker to this conversation."""
        try:
            size = os.path.getsize(path)
        except OSError:
            size = 0
        self._upload_and_send(
            path=path,
            name=os.path.basename(path),
            share=mode,
            size=size,
        )

    def _hide_composer_area(self) -> None:
        """Remove the bottom input row while a picker is docked."""
        bottom = getattr(self, "bottom", None)
        if bottom is None:
            return
        try:
            if bottom.winfo_ismapped():
                bottom.grid_forget()
        except tk.TclError:
            pass

    def _show_composer_area(self) -> None:
        """Restore the bottom input row after a picker closes."""
        bottom = getattr(self, "bottom", None)
        if bottom is None:
            return
        try:
            if not bottom.winfo_ismapped():
                bottom.grid(row=2, column=0, sticky="ew")
        except tk.TclError:
            pass

    def _close_picker(self) -> None:
        """Close the inline attachment pane and bring the composer back."""
        window = self._picker_window
        self._picker_window = None
        self._show_composer_area()
        if window is not None:
            try:
                window.destroy()
            except tk.TclError:
                pass

    def _dock_picker(self, dialog: ModalDialog, height: int = 560) -> None:
        """Dock a large picker at the bottom without pushing the chat around."""
        self._close_picker()
        self._hide_composer_area()
        self._picker_window = dialog
        dialog.protocol("WM_DELETE_WINDOW", self._close_picker)
        dialog.show_overlay(self.bottom, height=height)

    def open_gif_picker(self) -> None:
        dialog = GifPickerDialog(
            self, self.app, on_result=self._on_gif_chosen, modal=False
        )
        self._dock_picker(dialog, height=560)

    def _on_gif_chosen(self, choice) -> None:
        self._close_picker()
        if not choice:
            return
        url, _preview, _title = choice
        name = f"gif_{int(time.time() * 1000)}.gif"
        toast(self, "Downloading GIF…", "info")

        def work():
            return download_gif_bytes(url)

        def done(data) -> None:
            if not data:
                toast(self, "Could not download that GIF.", "error")
                return
            # Android uploads GIFs as public media, then sends a key-less marker.
            # Matching that keeps the GIF inline on every client.
            self._upload_and_send(
                data=bytes(data),
                name=name,
                share="public",
                mime="image/gif",
                size=len(data),
            )

        self.app.run_async(work, done, lambda exc: toast(self, f"Could not download GIF: {exc}", "error"))

    def open_emoji_picker(self) -> None:
        """Dock the unified emoji/sticker pane on its Emoji tab."""
        from .sticker_picker import StickerPickerDialog

        self._dock_picker(
            StickerPickerDialog(
                self, self.app,
                on_emoji=self._insert_emoji,
                on_select=self._on_sticker_chosen,
                modal=False,
                initial_tab=0,
            )
        )

    def _on_sticker_chosen(self, sticker_id: str, emoji: str, pack_id: str) -> None:
        self._close_picker()
        self.send_message(
            sticker_id=sticker_id,
            pack_id=pack_id,
            sticker_emoji=emoji,
        )

    def _insert_emoji(self, emoji: str) -> None:
        try:
            self.entry.insert(tk.INSERT, emoji)
            self.entry.focus_set()
        except tk.TclError:
            pass

    def _upload_and_send(
        self,
        *,
        path: str = "",
        data: bytes = b"",
        name: str,
        share: str,
        mime: str = "",
        size: int = 0,
    ) -> None:
        """Upload (from disk or memory) and send the media message in one job.

        Both network calls run on the worker thread; doing the send from the
        completion callback would freeze the window for the duration of a slow
        upload.
        """
        share = "public" if share == "public" else "protected"
        recipient_id = "" if self.is_group else self.conversation_id
        group_id = self.conversation_id if self.is_group else ""
        toast(self, f"Uploading {name}…", "info")

        def work():
            if data:
                ok, uploaded = api.upload_media_bytes(
                    data,
                    name,
                    mime or "application/octet-stream",
                    recipient_id=recipient_id,
                    group_id=group_id,
                    public=(share == "public"),
                )
            else:
                ok, uploaded = api.upload_media(
                    path,
                    recipient_id=recipient_id,
                    group_id=group_id,
                    public=(share == "public"),
                )
            if not ok:
                return False, uploaded if isinstance(uploaded, dict) else {"error": str(uploaded)}
            if not isinstance(uploaded, dict):
                uploaded = {}
            media_id = str(uploaded.get("mediaId") or uploaded.get("media_id") or uploaded.get("id") or "")
            if not media_id:
                return False, {"error": "The server did not return a media id."}
            encryption_key = str(
                uploaded.get("encryptionKey") or uploaded.get("encryption_key") or uploaded.get("key") or ""
            )
            # Match Android's wire format exactly: protected media carries the
            # server-issued key inline so the recipient can decrypt it after
            # approval, while public media has no key and needs no approval.
            if share == "protected":
                marker = f"[Media: {media_id}|{encryption_key}] {name}"
            else:
                marker = f"[Media: {media_id}] {name}"
                encryption_key = ""
            media_type = str(uploaded.get("mimeType") or uploaded.get("mime_type") or mime or "")
            kwargs = dict(
                media_share_mode=share,
                media_id=media_id,
                media_type=media_type,
                media_name=name,
                media_size=size,
                encrypted=share == "protected",
                encryption_key=encryption_key,
            )
            if self.is_group:
                result = api.send_group_message(self.conversation_id, marker, **kwargs)
            else:
                result = api.send_message(self.conversation_id, marker, **kwargs)
            ok2, sent = result
            if not ok2:
                return False, sent if isinstance(sent, dict) else {"error": "The message could not be sent."}
            return True, {
                "uploaded": uploaded,
                "sent": sent,
                "media_id": media_id,
                "key": encryption_key,
                "marker": marker,
                "share": share,
            }

        def done(result) -> None:
            ok, payload = result
            if not ok:
                message = payload.get("error") if isinstance(payload, dict) else payload
                toast(self, str(message or "Upload failed."), "error")
                return
            media_id = payload["media_id"]
            key = payload["key"]
            marker = payload["marker"]
            share_mode = payload["share"]
            sent = payload["sent"]
            payload_message = sent.get("message") if isinstance(sent, dict) else None
            message = Message.from_dict(
                payload_message if isinstance(payload_message, dict) else sent,
                store.user.user_id,
            )
            if not message.message_id:
                message.message_id = f"local_file_{int(time.time() * 1000)}"
            message.content = marker
            message.is_group = self.is_group
            message.group_id = self.conversation_id if self.is_group else ""
            message.attachment = media_markers.build(media_id, name, key, share_mode, size)
            media_markers.hydrate(message)
            self.receive_message(message)
            toast(self, "GIF sent." if mime == "image/gif" else "File sent.", "ok")

        self.app.run_async(work, done, lambda exc: toast(self, f"Upload failed: {exc}", "error"))

    @staticmethod
    def _preview_message(holder, text: str) -> None:
        try:
            for child in holder.winfo_children():
                child.destroy()
            tk.Label(
                holder,
                text=text,
                bg=theme.SURFACE,
                fg=theme.TEXT_MUTED,
                font=("DejaVu Sans", 8),
            ).pack()
        except tk.TclError:
            pass

    @staticmethod
    def _video_thumbnail(media_id: str, video_path: str) -> str:
        """Best-effort still frame for a video card; never a hard dependency."""
        thumb = media_files.cache_path(media_id, "video_preview.png")
        if os.path.exists(thumb) and os.path.getsize(thumb) > 0:
            return thumb
        ffmpeg = shutil.which("ffmpeg")
        if not ffmpeg:
            try:
                from PIL import Image, ImageDraw
                image = Image.new("RGBA", (320, 240), (30, 30, 30, 255))
                draw = ImageDraw.Draw(image)
                draw.polygon([(120, 80), (120, 160), (200, 120)], fill=(255, 255, 255, 255))
                image.save(thumb)
                return thumb
            except Exception:
                return ""
        ffmpeg = shutil.which("ffmpeg")
        if not ffmpeg:
            return ""
        try:
            if os.path.exists(thumb) and os.path.getsize(thumb) > 0:
                return thumb
            result = subprocess.run(
                [
                    ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
                    "-ss", "00:00:01", "-i", video_path,
                    "-frames:v", "1", "-vf",
                    "scale=320:240:force_original_aspect_ratio=decrease",
                    thumb,
                ],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                timeout=15,
                check=False,
            )
            if result.returncode == 0 and os.path.exists(thumb) and os.path.getsize(thumb) > 0:
                return thumb
        except Exception:
            pass
        return ""

    def load_thumbnail(self, attachment, holder: tk.Frame, message: Optional[Message] = None) -> None:
        if self.app is None:
            self._preview_message(holder, "Preview unavailable")
            return

        def work():
            # Never trigger an approval request just to paint history. Protected
            # files only get an inline preview once a decrypted copy is cached.
            if attachment.share_mode != "public" and not media_files.cached_path(
                attachment.media_id, attachment.file_name
            ):
                return False, "", "not-cached", None
            ok, path, error = media_files.fetch(
                attachment.media_id,
                attachment.file_name,
                inline_key=attachment.encryption_key,
            )
            if not ok or not path:
                return ok, path, error, None
            # Decode and scale off the Tk thread; only the cheap PhotoImage
            # wrapping happens in ``done``. This keeps the UI responsive while
            # a large GIF is prepared.
            preview_path = path
            if attachment.is_video:
                preview_path = self._video_thumbnail(attachment.media_id, path)
                if not preview_path:
                    return True, path, "no-thumbnail", []
            frames = decode_frames(preview_path, (320, 240))
            return True, path, "", frames

        def done(result) -> None:
            ok, path, error, frames = result
            if not ok or not path:
                if error == "not-cached":
                    try:
                        holder.destroy()
                    except Exception:
                        pass
                elif error == "no-thumbnail":
                    self._preview_message(holder, "▶ Video — tap Play to open")
                else:
                    self._preview_message(holder, "Preview unavailable")
                return
            try:
                for child in holder.winfo_children():
                    child.destroy()
                command = (lambda: self.open_attachment(message)) if message is not None else None
                image = AnimatedImage(
                    holder,
                    path,
                    max_size=(320, 240),
                    bg=theme.SURFACE,
                    command=command,
                    preloaded=frames,
                )
                image.pack(anchor="w")
            except Exception:
                self._preview_message(holder, "Preview unavailable")

        self.app.run_async(
            work,
            done,
            lambda _exc: self._preview_message(holder, "Preview unavailable"),
        )

    # -- stickers ----------------------------------------------------------
    @staticmethod
    def _sticker_cache_path(sticker_id: str, magic: bytes = b"") -> str:
        """Cache path for a sticker; the header decides the file extension."""
        ext = ".gif" if magic[:6] in (b"GIF87a", b"GIF89a") else ".png"
        return media_files.cache_path(sticker_id, f"sticker_{sticker_id}{ext}")

    @staticmethod
    def _sticker_path(sticker_id: str) -> str:
        if not sticker_id:
            return ""
        for ext in (".png", ".gif"):
            path = media_files.cached_path(sticker_id, f"sticker_{sticker_id}{ext}")
            if path:
                return path
        return ""

    def load_sticker(self, message: Message, holder: tk.Frame) -> None:
        """Download and draw a sticker off the Tk thread, reusing media helpers."""
        sticker_id = message.sticker_id
        if not sticker_id:
            return
        if self.app is None:
            self._preview_message(holder, "Sticker unavailable")
            return

        def work():
            path = self._sticker_path(sticker_id)
            if not path:
                data = sticker_cache.get_bytes(sticker_id)
                if not data:
                    return False, "", None
                path = self._sticker_cache_path(sticker_id, data[:6])
                try:
                    with open(path, "wb") as handle:
                        handle.write(data)
                except OSError:
                    return False, "", None
            return True, path, decode_frames(path, (200, 200))

        def done(result) -> None:
            ok, path, frames = result
            try:
                for child in holder.winfo_children():
                    child.destroy()
                if not ok or not path:
                    return
                image = AnimatedImage(
                    holder,
                    path,
                    max_size=(200, 200),
                    bg=theme.BACKGROUND,
                    command=lambda: self.open_sticker(message),
                    preloaded=frames,
                )
                image.pack()
            except Exception:
                pass

        self.app.run_async(work, done, lambda _exc: None)

    def open_sticker(self, message: Message) -> None:
        """Tap action sheet for a received sticker (save/manage like WhatsApp)."""
        sticker = {
            "id": message.sticker_id,
            "packId": getattr(message, "pack_id", "") or "",
            "emoji": getattr(message, "sticker_emoji", "") or "",
        }
        from .sticker_picker import open_sticker_actions

        open_sticker_actions(self, sticker)

    def _mark_protected(self, attachment) -> None:
        if attachment.share_mode != "protected":
            # A key-less marker means "public" on the wire, but an older
            # protected upload also has no key. The 403 is authoritative:
            # relabel the attachment so the next attempt goes through the
            # approval flow instead of looking like a broken public file.
            attachment.share_mode = "protected"
            attachment.encrypted = True
            self._render()

    def _fetch_attachment(self, attachment, use_cache: bool = True):
        return media_files.fetch(
            attachment.media_id,
            attachment.file_name,
            inline_key=attachment.encryption_key,
            use_cache=use_cache,
        )

    def open_attachment(self, message: Message) -> None:
        """Open a public image or play a public video inside the client flow."""
        attachment = message.attachment
        if attachment is None:
            return
        if attachment.is_video:
            self.play_attachment(message)
            return
        if not attachment.is_image:
            self.download_attachment(message)
            return
        try:
            cached = media_files.cache_path(attachment.media_id, attachment.file_name)
            if os.path.exists(cached) and os.path.getsize(cached) > 0:
                ImageViewerDialog(self, cached, attachment.file_name or "Image")
                return
        except Exception:
            pass

        def work():
            return self._fetch_attachment(attachment)

        def done(result) -> None:
            ok, path, error = result
            if ok and path:
                ImageViewerDialog(self, path, attachment.file_name or "Image")
                return
            if error == "forbidden":
                self._mark_protected(attachment)
                self._request_media_access(attachment)
                return
            toast(self, f"Could not open image: {error}", "error")

        self.app.run_async(work, done, lambda exc: toast(self, f"Could not open image: {exc}", "error"))

    def play_attachment(self, message: Message) -> None:
        """Fetch a video if needed and hand it to the desktop media player."""
        attachment = message.attachment
        if attachment is None or not attachment.is_video:
            return
        try:
            cached = media_files.cache_path(attachment.media_id, attachment.file_name)
            if os.path.exists(cached) and os.path.getsize(cached) > 0:
                self._open_path(cached)
                return
        except Exception:
            pass

        def work():
            return self._fetch_attachment(attachment)

        def done(result) -> None:
            ok, path, error = result
            if ok and path:
                self._open_path(path)
                return
            if error == "forbidden":
                self._mark_protected(attachment)
                self._request_media_access(attachment)
                return
            toast(self, f"Could not play video: {error}", "error")

        self.app.run_async(work, done, lambda exc: toast(self, f"Could not play video: {exc}", "error"))

    def save_attachment(self, message: Message, open_after: bool = False) -> None:
        """Fetch a file and put a decrypted copy in the Download folder."""
        attachment = message.attachment
        if attachment is None:
            return
        toast(self, f"Saving {attachment.file_name}…", "info")

        def work():
            return self._fetch_attachment(attachment)

        def done(result) -> None:
            ok, path, error = result
            if ok and path:
                try:
                    destination = media_files.export(path, attachment.file_name)
                except Exception as exc:  # noqa: BLE001
                    toast(self, f"Could not save file: {exc}", "error")
                    return
                if open_after:
                    self._open_path(destination)
                toast(self, f"Saved to {destination}", "ok")
                return
            if error == "forbidden":
                self._mark_protected(attachment)
                self._request_media_access(attachment)
                return
            toast(self, f"Download failed: {error}", "error")

        self.app.run_async(work, done, lambda exc: toast(self, f"Download failed: {exc}", "error"))

    def download_attachment(self, message: Message) -> None:
        """Download a protected file (the sender must have approved it)."""
        self.save_attachment(message)

    def _request_media_access(self, attachment) -> None:
        reason = ask_text(
            self,
            "Request access",
            f"{attachment.file_name} is protected. The sender must approve your download.\n\nReason (optional):",
        )
        if reason is None:
            return

        def done(result) -> None:
            ok, data = result
            if ok:
                show_info(self, "Request sent", "The sender has been asked to approve this download.")
            else:
                show_error(self, "Request failed", str(data.get("error") if isinstance(data, dict) else data))

        self.app.run_async(lambda: api.request_media_download(attachment.media_id, reason or ""), done)

    @staticmethod
    def _open_path(path: str) -> None:
        try:
            if os.name == "nt":
                os.startfile(path)  # type: ignore[attr-defined]
            elif sys_platform() == "darwin":
                subprocess.Popen(["open", path])
            else:
                subprocess.Popen(["xdg-open", path])
        except Exception:
            pass

    # -- per-message menu --------------------------------------------------
    def _run_menu_command(self, menu, callback, *args) -> None:
        """Close a posted popup menu before running a dialog-opening command.

        Tk keeps the menu grabbed until its command callback returns. Opening
        the modal reaction chooser from that callback can leave the menu on
        screen behind the dialog, so unpost first and run the action on the
        next idle turn.
        """
        try:
            menu.unpost()
        except Exception:
            pass
        self.after_idle(lambda: callback(*args))

    def open_message_menu(self, event, message: Message) -> None:
        menu = make_menu(self)
        mine = message.sender_id == store.user.user_id
        menu.add_command(label="Reply", command=lambda: self.set_reply(message))
        menu.add_command(label="React", command=lambda: self._run_menu_command(menu, self.react, message))
        menu.add_command(label="Copy text", command=lambda: self._copy(message.content))
        attachment = message.attachment
        if attachment is not None:
            if attachment.share_mode == "public":
                if attachment.is_image:
                    menu.add_command(label="Open image", command=lambda: self.open_attachment(message))
                if attachment.is_video:
                    menu.add_command(
                        label="Play video",
                        command=lambda: self._run_menu_command(menu, self.play_attachment, message),
                    )
                menu.add_command(label="Download file", command=lambda: self.save_attachment(message))
            else:
                menu.add_command(label="Download protected file", command=lambda: self.download_attachment(message))
        menu.add_separator()
        if self.selection_mode:
            label = "Deselect" if message.message_id in self.selected else "Select"
            menu.add_command(label=label, command=lambda: self.toggle_selection(message))
        else:
            menu.add_command(label="Select messages", command=lambda: self.enter_selection(message))
        menu.add_command(label="Forward", command=lambda: self._run_menu_command(menu, self.forward_messages, [message]))
        if mine:
            menu.add_command(label="Delete for me", command=lambda: self._run_menu_command(menu, self.delete_messages, [message]))
        menu.add_separator()
        menu.add_command(label="Cancel")
        try:
            menu.tk_popup(event.x_root, event.y_root)
        finally:
            menu.grab_release()

    def _copy(self, text: str) -> None:
        try:
            self.clipboard_clear()
            self.clipboard_append(text or "")
            toast(self, "Copied.", "ok")
        except Exception:
            pass

    def set_reply(self, message: Message) -> None:
        self.reply_to = message
        self.reply_label.set_text(f"Replying to {message.author}: {message.content or ''}")
        self.reply_bar.pack(fill="x", before=self.composer)
        try:
            self.entry.focus_set()
        except Exception:
            pass

    def cancel_reply(self) -> None:
        self.reply_to = None
        self.reply_bar.pack_forget()

    def react(self, message: Message) -> None:
        emoji = choose(self, "React", "Choose a reaction", [(e, e) for e in EMOJIS])
        if not emoji:
            return
        current = message.reactions.get(emoji, [])
        remove = store.user.user_id in current

        def work():
            if self.is_group:
                return (
                    api.remove_group_reaction(self.conversation_id, message.message_id, emoji)
                    if remove
                    else api.add_group_reaction(self.conversation_id, message.message_id, emoji)
                )
            return (
                api.remove_reaction(message.message_id, emoji)
                if remove
                else api.add_reaction(message.message_id, emoji)
            )

        def done(result) -> None:
            ok, data = result
            if not ok:
                toast(self, "Could not update the reaction.", "error")
                return
            users = message.reactions.setdefault(emoji, [])
            if remove:
                if store.user.user_id in users:
                    users.remove(store.user.user_id)
                if not users:
                    message.reactions.pop(emoji, None)
            else:
                if store.user.user_id not in users:
                    users.append(store.user.user_id)
            self._render()

        self.app.run_async(work, done)

    # -- selection ---------------------------------------------------------
    def enter_selection(self, message: Message) -> None:
        self.selection_mode = True
        self.selected = {}
        self.selection_bar.pack(fill="x", before=self.composer)
        self.toggle_selection(message)

    def toggle_selection(self, message: Message) -> None:
        if message.message_id in self.selected:
            self.selected.pop(message.message_id, None)
        else:
            self.selected[message.message_id] = message
        bubble = self._bubbles.get(message.message_id)
        if bubble is not None:
            bubble.set_selected(message.message_id in self.selected)
        self._update_selection_label()
        if not self.selected:
            self.exit_selection()

    def _update_selection_label(self) -> None:
        count = len(self.selected)
        self.selection_label.configure(text=f"{count} selected")

    def exit_selection(self) -> None:
        self.selection_mode = False
        self.selected = {}
        self.selection_bar.pack_forget()
        for bubble in self._bubbles.values():
            bubble.set_selected(False)

    def forward_selected(self) -> None:
        self.forward_messages(list(self.selected.values()))

    def delete_selected(self) -> None:
        self.delete_messages(list(self.selected.values()))

    def delete_messages(self, messages: List[Message]) -> None:
        own = [m for m in messages if m.sender_id == store.user.user_id]
        if not own:
            toast(self, "You can only delete your own messages.", "warn")
            return
        if not confirm(self, "Delete messages", f"Delete {len(own)} message(s) for you?"):
            return

        def work():
            results = []
            for message in own:
                if self.is_group:
                    results.append(api.delete_group_message(self.conversation_id, message.message_id))
                else:
                    results.append(api.delete_message(message.message_id))
            return results

        def done(results) -> None:
            deleted = 0
            pending = 0
            for message, (ok, _data) in zip(own, results):
                # Local state is authoritative: remove it even when the server
                # could not be reached, then replay the delete on reconnect.
                self._messages = [
                    m for m in self._messages if m.message_id != message.message_id
                ]
                if self.is_group:
                    store.remove_group_message(self.conversation_id, message.message_id)
                else:
                    store.remove_private_message(message.message_id)
                if ok:
                    deleted += 1
                else:
                    offline.offline.queue_deletion(
                        "group_message" if self.is_group else "message",
                        message.message_id,
                        extra={"groupId": self.conversation_id} if self.is_group else None,
                    )
                    pending += 1
            self.exit_selection()
            self._render()
            if pending:
                toast(
                    self,
                    f"Deleted {deleted + pending} message(s) locally; "
                    f"{pending} will sync when online.",
                    "warn",
                )
            else:
                toast(self, f"Deleted {deleted} message(s).", "ok")

        self.app.run_async(work, done)

    def forward_messages(self, messages: List[Message]) -> None:
        if not messages:
            return
        options: List[tuple[str, Any]] = []
        for friend in store.friends:
            options.append((f"👤  {friend.label}", ("private", friend.user_id, friend.label)))
        for group in store.groups:
            options.append((f"👥  {group.name}", ("group", group.group_id, group.name)))
        if not options:
            toast(self, "Add a friend or group first.", "warn")
            return
        target = choose(self, "Forward", "Forward to a conversation", options)
        if not target:
            return
        kind, target_id, target_name = target

        def work():
            results = []
            for message in messages:
                attachment = message.attachment
                marker = message.content or ""
                if message.sticker_id:
                    # Preserve the sticker marker (and its structured fields)
                    # when forwarding, instead of sending the emoji as prose.
                    marker = f"[Sticker: {message.sticker_id}] {message.sticker_emoji}".strip()
                    kwargs = dict(
                        sticker_id=message.sticker_id,
                        pack_id=message.pack_id,
                        sticker_emoji=message.sticker_emoji,
                    )
                else:
                    if attachment is not None:
                        share = "public" if attachment.share_mode == "public" else "protected"
                        if share == "protected" and attachment.encryption_key:
                            marker = f"[Media: {attachment.media_id}|{attachment.encryption_key}] {attachment.file_name}"
                        else:
                            marker = f"[Media: {attachment.media_id}] {attachment.file_name}"
                    kwargs = dict(
                        media_share_mode=attachment.share_mode if attachment else "",
                        media_id=attachment.media_id if attachment else "",
                        media_type=attachment.mime_type if attachment else "",
                        media_name=attachment.file_name if attachment else "",
                        media_size=attachment.size if attachment else 0,
                    )
                    if attachment is not None:
                        kwargs["encrypted"] = share == "protected"
                        kwargs["encryption_key"] = (
                            attachment.encryption_key if share == "protected" else ""
                        )
                if kind == "group":
                    results.append(api.send_group_message(target_id, marker, **kwargs))
                else:
                    results.append(api.send_message(target_id, marker, **kwargs))
            return results

        def done(results) -> None:
            sent = sum(1 for ok, _ in results if ok)
            self.exit_selection()
            toast(self, f"Forwarded {sent} message(s) to {target_name}.", "ok")

        self.app.run_async(work, done)

    # -- conversation menu -------------------------------------------------
    def open_conversation_menu(self) -> None:
        menu = make_menu(self)
        if self.is_group:
            group = store.find_group(self.conversation_id)
            menu.add_command(label="Group info", command=self.show_group_info)
            menu.add_command(label="Group settings", command=self.open_group_settings)
            menu.add_separator()
            menu.add_command(label="Vote to clear history", command=self.vote_clear_history)
            menu.add_command(label="File requests", command=self.show_file_requests)
            menu.add_command(label="Report group", command=self.report_group)
            if group is not None and group.is_admin(store.user.user_id):
                menu.add_command(label="Remove a member", command=self.remove_member)
            menu.add_separator()
            menu.add_command(label="Leave group", command=self.leave_group)
        else:
            menu.add_command(label="Clear history", command=self.clear_history)
            menu.add_command(label="File requests", command=self.show_file_requests)
            menu.add_command(label="Report user", command=self.report_user)
            menu.add_separator()
            menu.add_command(label="View profile", command=self.show_profile)
        menu.add_separator()
        menu.add_command(label="Cancel")
        try:
            menu.tk_popup(self.winfo_pointerx(), self.winfo_pointery())
        finally:
            menu.grab_release()

    def clear_history(self) -> None:
        scope = choose(
            self,
            "Clear history",
            "Choose what to delete. Deleting for both users removes the "
            "conversation from their side too and cannot be undone.",
            [
                ("Delete for me only", "one_side"),
                ("Delete for both of us", "both"),
            ],
        )
        if not scope:
            return

        if scope == "both":
            if not confirm(
                self,
                "Delete for both users",
                "Delete this conversation's history for both users?\nThis cannot be undone.",
                danger=True,
            ):
                return

        def done(result) -> None:
            ok, data = result
            # Clear the local copy first: the history is gone on this device
            # whether or not the server acknowledged the request.
            store.clear_private_messages(self.conversation_id)
            self._messages = []
            self._render()
            if not ok:
                offline.offline.queue_deletion("history", self.conversation_id, scope=scope)
                toast(
                    self,
                    "History cleared locally; it will sync when the server returns.",
                    "warn",
                )
                return
            if scope == "both":
                toast(self, "History deleted for both users.", "ok")
            else:
                toast(self, "History cleared for you.", "ok")

        self.app.run_async(lambda: api.delete_history(self.conversation_id, scope), done)

    def report_user(self) -> None:
        reason = choose(
            self,
            "Report user",
            "Why are you reporting this user?",
            [(r, r) for r in ("Spam", "Harassment", "Inappropriate content", "Impersonation", "Other")],
        )
        if not reason:
            return

        def done(result) -> None:
            ok, data = result
            if ok:
                show_info(self, "Report sent", "Thank you. The moderation team will review this report.")
            else:
                show_error(self, "Report failed", str(data.get("error") if isinstance(data, dict) else data))

        self.app.run_async(lambda: api.report_user(self.conversation_id, reason), done)

    def report_group(self) -> None:
        group = store.find_group(self.conversation_id)
        creator = group.creator_id if group is not None else ""
        if not creator:
            show_info(self, "Report group", "This group has no reportable owner.")
            return
        reason = choose(
            self,
            "Report group",
            "Why are you reporting this group?",
            [(r, r) for r in ("Spam", "Harassment", "Inappropriate content", "Other")],
        )
        if not reason:
            return
        self.app.run_async(
            lambda: api.report_user(creator, f"Group {self.title}: {reason}"),
            lambda result: show_info(self, "Report sent", "The moderation team will review this group.")
            if result[0]
            else show_error(self, "Report failed", str(result[1])),
        )

    def show_profile(self) -> None:
        friend = store.resolve_peer(
            self.conversation_id,
            User(user_id=self.conversation_id, display_name=self.title),
        )
        from .profile import ProfileDialog

        ProfileDialog(self, friend, app=self.app, user_id=self.conversation_id)

    def start_call(self) -> None:
        if self.is_group:
            return
        peer = store.resolve_peer(
            self.conversation_id,
            User(user_id=self.conversation_id, display_name=self.title),
        )
        from .calls import CallDialog

        session = store.start_call(peer.user_id, peer.label, peer.avatar)
        dialog = CallDialog(self, self.shell, session, outgoing=True)
        dialog.show()

    # -- groups ------------------------------------------------------------
    @staticmethod
    def _owner_label(group: Group, members: List[Any]) -> str:
        """Show the owner's name, not their internal id.

        The group list endpoint often omits ``creatorUsername`` even though the
        full record has it, and the member rows usually carry a name. Resolve
        from those first; the raw id is only a last resort.
        """
        owner_id = str(group.creator_id or "")
        if group.creator_username:
            return group.creator_username
        for member in members or []:
            if not owner_id or getattr(member, "user_id", "") != owner_id:
                continue
            label = (
                getattr(member, "username", "")
                or getattr(member, "display_name", "")
                or getattr(member, "label", "")
            )
            if label:
                return str(label)
        if owner_id and owner_id == store.user.user_id:
            label = store.user.username or store.user.label
            if label:
                return str(label)
        return owner_id or "unknown"

    def show_group_info(self) -> None:
        group = store.find_group(self.conversation_id)
        if group is None:
            show_info(self, "Group", self.title)
            return
        members = store.get_group_members(group.group_id) or group.members
        lines = [group.name]
        if group.description:
            lines.append(group.description)
        lines.append(f"{group.member_count or len(members)} members")
        lines.append(f"Owner: {self._owner_label(group, members)}")
        if group.invite_code:
            lines.append(f"Invite code: {group.invite_code}")
        show_info(self, "Group info", "\n".join(lines))

    def open_group_settings(self) -> None:
        group = store.find_group(self.conversation_id)
        if group is None:
            show_info(self, "Group settings", "Group information is still loading.")
            return
        from .group_settings import GroupSettingsDialog

        GroupSettingsDialog(self, self.shell, group).show()

    def vote_clear_history(self) -> None:
        if not confirm(
            self,
            "Clear history vote",
            "Start a vote to clear this group's history for everyone?\n"
            "A majority of members must approve before anything is deleted.",
        ):
            return

        def done(result) -> None:
            ok, data = result
            if ok:
                show_info(self, "Vote started", "Members can now vote on clearing the group history.")
            else:
                show_error(self, "Vote", str(data.get("error") if isinstance(data, dict) else data))

        self.app.run_async(lambda: api.initiate_clear_history_vote(self.conversation_id), done)

    def remove_member(self) -> None:
        group = store.find_group(self.conversation_id)
        if group is None:
            return
        members = store.get_group_members(group.group_id) or group.members
        options = [
            (f"{m.label} ({m.hierarchy_role(group.creator_id)})", m.user_id)
            for m in members
            if m.user_id and m.user_id != store.user.user_id
        ]
        if not options:
            show_info(self, "Remove member", "There is nobody else in this group.")
            return
        user_id = choose(self, "Remove member", "Choose a member to remove from the group", options)
        if not user_id:
            return
        if not confirm(self, "Remove member", "Remove this member from the group?", danger=True):
            return

        def done(result) -> None:
            ok, data = result
            if ok:
                store.load_group_members(group.group_id)
                self._render()
                toast(self, "Member removed.", "ok")
            else:
                show_error(self, "Remove member", str(data.get("error") if isinstance(data, dict) else data))

        self.app.run_async(lambda: api.remove_group_member(group.group_id, user_id), done)

    def leave_group(self) -> None:
        if not confirm(self, "Leave group", f"Leave {self.title}?", danger=True):
            return

        def done(result) -> None:
            ok, data = result
            if not ok:
                show_error(self, "Leave group", str(data.get("error") if isinstance(data, dict) else data))
                return
            store.clear_group_messages(self.conversation_id)
            try:
                store.load_groups()
            except Exception:
                pass
            if self.shell is not None:
                self.shell.show("groups")

        self.app.run_async(lambda: api.leave_group(self.conversation_id), done)

    # -- file requests -----------------------------------------------------
    def show_file_requests(self) -> None:
        dialog = ModalDialog(self, "Protected file requests", width=560, height=420)
        listing = tk.Frame(dialog.body, bg=theme.PANEL)
        listing.pack(fill="both", expand=True)
        status = tk.Label(dialog.body, text="Loading…", bg=theme.PANEL, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9))
        status.pack(fill="x", pady=(6, 0))
        dialog.add_button("Close", dialog.destroy, "ghost")

        def work():
            return api.pending_download_requests()

        def done(requests) -> None:
            status.configure(text="")
            for child in listing.winfo_children():
                child.destroy()
            if not requests:
                tk.Label(
                    listing, text="No pending download requests.", bg=theme.PANEL,
                    fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9),
                ).pack(anchor="w", pady=10)
                return
            for request in requests:
                row = tk.Frame(listing, bg=theme.SURFACE, highlightbackground=theme.BORDER, highlightthickness=1)
                row.pack(fill="x", pady=4)
                info = tk.Frame(row, bg=theme.SURFACE)
                info.pack(side="left", fill="x", expand=True, padx=10, pady=8)
                tk.Label(
                    info, text=request.media_id or "File", bg=theme.SURFACE,
                    fg=theme.TEXT, font=("DejaVu Sans", 9, "bold"), anchor="w",
                ).pack(fill="x")
                who = request.requester_name or request.requester_id or "someone"
                if request.reason:
                    who += f" · {request.reason}"
                tk.Label(
                    info, text=f"Requested by {who}",
                    bg=theme.SURFACE, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8), anchor="w",
                ).pack(fill="x")

                def approve(request_id=request.request_id) -> None:
                    self.app.run_async(
                        lambda: api.approve_media_download(request_id),
                        lambda result: (toast(self, "Download approved.", "ok"), dialog.destroy()),
                    )

                def deny(request_id=request.request_id) -> None:
                    self.app.run_async(
                        lambda: api.deny_media_download(request_id),
                        lambda result: (toast(self, "Download denied.", "warn"), dialog.destroy()),
                    )

                HoverButton(row, text="Deny", command=deny, variant="ghost", padx=8, pady=4, size=8).pack(
                    side="right", padx=(2, 8)
                )
                HoverButton(row, text="Approve", command=approve, variant="success", padx=8, pady=4, size=8).pack(
                    side="right", padx=2
                )

        self.app.run_async(work, done, lambda exc: status.configure(text=f"Could not load requests: {exc}"))

    # -- socket events -----------------------------------------------------
    def on_presence(self, user_id: str) -> None:
        if not self.is_group and user_id == self.conversation_id:
            self.update_header()

    def on_media_request(self, _data=None) -> None:
        if self.is_group:
            return
        toast(self, "A protected file request is waiting — open ⋮ → File requests.", "warn")


def sys_platform() -> str:
    import sys

    return sys.platform
