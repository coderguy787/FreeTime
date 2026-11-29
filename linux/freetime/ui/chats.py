"""Chats section: the private conversation list and the open chat."""

from __future__ import annotations

import time
import tkinter as tk
from typing import Dict, List, Optional

from PIL import ImageTk

from ..models import Message, User
from ..state import store
from . import images, theme
from .conversation import ConversationPanel
from .widgets import (
    Avatar,
    ElidedLabel,
    EntryField,
    HoverButton,
    ScrollFrame,
    collect_background_targets,
    format_time,
    paint_background,
    status_dot,
    toast,
)


class ChatRow(tk.Frame):
    """One contact in the private chat list."""

    def __init__(self, master, user: User, view: "ChatsView", avatar_url: str = "") -> None:
        super().__init__(master, bg=theme.PANEL, cursor="hand2")
        self.user = user
        self.view = view
        self.avatar_url = avatar_url or self.user.avatar
        self._selected = False
        self._build()
        self._bind_all(self)

    def _build(self) -> None:
        self.grid_columnconfigure(1, weight=1)
        self.avatar = Avatar(self, name=self.user.label, url=self.avatar_url, size=44, bg=theme.PANEL)
        self.avatar.grid(row=0, column=0, rowspan=2, padx=(12, 10), pady=10)

        top = tk.Frame(self, bg=theme.PANEL)
        top.grid(row=0, column=1, sticky="ew", pady=(11, 0))
        top.grid_columnconfigure(0, weight=1)
        self.name = ElidedLabel(
            top, text=self.user.label, bg=theme.PANEL, fg=theme.TEXT,
            font=("DejaVu Sans", 10, "bold"), anchor="w",
        )
        self.name.grid(row=0, column=0, sticky="ew")
        self.time = tk.Label(top, text="", bg=theme.PANEL, fg=theme.TEXT_FAINT, font=("DejaVu Sans", 8))
        self.time.grid(row=0, column=1, sticky="e", padx=(6, 12))

        bottom = tk.Frame(self, bg=theme.PANEL)
        bottom.grid(row=1, column=1, sticky="ew", pady=(0, 10))
        bottom.grid_columnconfigure(0, weight=1)
        self.preview = ElidedLabel(
            bottom, text="", bg=theme.PANEL, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9), anchor="w"
        )
        self.preview.grid(row=0, column=0, sticky="ew")
        self.unread = tk.Label(
            bottom, text="", bg=theme.PURPLE, fg=theme.WHITE, font=("DejaVu Sans", 8, "bold"), padx=6, pady=1
        )
        self.unread.grid(row=0, column=1, sticky="e", padx=(6, 12))
        self.unread.grid_remove()

        self.dot = status_dot(bottom, False, bg=theme.PANEL)
        self.dot.grid(row=0, column=2, sticky="e", padx=(4, 12))

        # Everything painted with the row's neutral PANEL colour.  Repainting
        # this set keeps the nested labels in step with the row on hover and
        # selection instead of leaving dark rectangles behind the text.
        self._paint_targets = collect_background_targets(self, (theme.PANEL,))
        self.refresh()

    def _bind_all(self, widget) -> None:
        widget.bind("<Button-1>", lambda _e: self.view.open_conversation(self.user))
        widget.bind("<Enter>", lambda _e: self._hover(True))
        widget.bind("<Leave>", lambda _e: self._hover(False))
        for child in widget.winfo_children():
            self._bind_all(child)

    def _hover(self, active: bool) -> None:
        if self._selected:
            return
        color = theme.SURFACE if active else theme.PANEL
        paint_background(self._paint_targets, color)

    def set_selected(self, selected: bool) -> None:
        self._selected = selected
        color = theme.PURPLE_SOFT if selected else theme.PANEL
        paint_background(self._paint_targets, color)
        if selected:
            self.name.configure(fg=theme.PURPLE)
        else:
            self.name.configure(fg=theme.TEXT)

    def refresh(self) -> None:
        messages = store.get_messages(self.user.user_id)
        last: Optional[Message] = messages[-1] if messages else None
        if last is not None:
            text = last.content or ("📎 " + (last.attachment.file_name if last.attachment else "attachment"))
            self.preview.set_text(text)
            self.time.configure(text=format_time(last.timestamp))
        else:
            presence = store.presence_label(self.user.user_id)
            self.preview.set_text(presence or (f"@{self.user.username}" if self.user.username else "Start a chat"))
            self.time.configure(text="")
        count = store.unread_for(self.user.user_id)
        if count:
            self.unread.configure(text=str(count if count < 100 else "99+"))
            self.unread.grid()
        else:
            self.unread.grid_remove()
        online = store.is_online(self.user.user_id) or self.user.is_online
        self.dot.itemconfigure(1, fill=theme.ONLINE if online else theme.OFFLINE)
        self.avatar.set(self.user.label, self.avatar_url, online)


class ChatsView(tk.Frame):
    def __init__(self, master, shell) -> None:
        super().__init__(master, bg=theme.BACKGROUND)
        self.shell = shell
        self.app = shell.app
        self.active_peer = ""
        self.conversation: Optional[ConversationPanel] = None
        self._rows: Dict[str, ChatRow] = {}
        self._peers: List[User] = []
        self._placeholder_mascot: Optional[ImageTk.PhotoImage] = None
        self._render_key = None
        self._search = tk.StringVar()
        self._build()

    # -- build -------------------------------------------------------------
    def _build(self) -> None:
        self.grid_rowconfigure(0, weight=1)
        self.grid_columnconfigure(1, weight=1)

        left = tk.Frame(self, bg=theme.PANEL, width=320)
        left.grid(row=0, column=0, sticky="nsew")
        left.grid_propagate(False)
        left.grid_rowconfigure(3, weight=1)
        left.grid_columnconfigure(0, weight=1)

        header = tk.Frame(left, bg=theme.PANEL)
        header.grid(row=0, column=0, sticky="ew", padx=16, pady=(18, 8))
        tk.Label(header, text="Chats", bg=theme.PANEL, fg=theme.TEXT, font=("DejaVu Sans", 17, "bold"), anchor="w").pack(
            side="left"
        )
        HoverButton(header, text="＋", command=lambda: self.shell.show("friends"), variant="ghost", padx=8, pady=2).pack(
            side="right"
        )

        search_wrap = tk.Frame(left, bg=theme.PANEL)
        search_wrap.grid(row=1, column=0, sticky="ew", padx=14, pady=(2, 10))
        self.search_field = EntryField(search_wrap, value="", bg=theme.PANEL, width=28)
        self.search_field.pack(fill="x")
        self.search_field.entry.configure(
            bg=theme.SURFACE, fg=theme.TEXT, insertbackground=theme.TEXT, relief="flat"
        )
        self.search_field.var.trace_add("write", lambda *_: self._fill())

        tk.Label(
            left, text="CONVERSATIONS", bg=theme.PANEL, fg=theme.TEXT_FAINT,
            font=("DejaVu Sans", 8, "bold"), anchor="w",
        ).grid(row=2, column=0, sticky="ew", padx=18, pady=(2, 4))

        self.list = ScrollFrame(left, bg=theme.PANEL)
        self.list.grid(row=3, column=0, sticky="nsew")

        self.right = tk.Frame(self, bg=theme.BACKGROUND)
        self.right.grid(row=0, column=1, sticky="nsew")
        self.right.grid_rowconfigure(0, weight=1)
        self.right.grid_columnconfigure(0, weight=1)
        self._show_placeholder()

    def _show_placeholder(self) -> None:
        for child in self.right.winfo_children():
            child.destroy()
        box = tk.Frame(self.right, bg=theme.BACKGROUND)
        box.place(relx=0.5, rely=0.5, anchor="center")
        try:
            mascot = images.mascot_thumb((110, 165))
            if mascot is None:
                raise RuntimeError("mascot unavailable")
            self._placeholder_mascot = ImageTk.PhotoImage(mascot, master=self)
            tk.Label(box, image=self._placeholder_mascot, bg=theme.BACKGROUND).pack()
        except Exception:
            tk.Label(box, text="💬", bg=theme.BACKGROUND, fg=theme.PURPLE, font=("DejaVu Sans", 42)).pack()
        tk.Label(
            box, text="Select a conversation", bg=theme.BACKGROUND, fg=theme.TEXT,
            font=("DejaVu Sans", 16, "bold"),
        ).pack(pady=(10, 2))
        tk.Label(
            box, text="Your private, end-to-end encrypted chats appear here.",
            bg=theme.BACKGROUND, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 10),
        ).pack()

    # -- data --------------------------------------------------------------
    def refresh(self) -> None:
        # Paint the local cache first. The encrypted store already knows which
        # conversations exist, so the sidebar is populated before the network
        # call even starts instead of showing an empty list for a round trip.
        self._peers = store.conversation_peers()
        self._fill()

        def work() -> List[User]:
            try:
                store.load_friends()
            except Exception:
                pass
            return store.conversation_peers()

        def done(peers) -> None:
            self._peers = peers
            self._fill()

        self.app.run_async(work, done)

    def _fill(self) -> None:
        query = self.search_field.get().lower().strip()
        peers = [
            p for p in self._peers
            if not query or query in p.label.lower() or query in (p.username or "").lower()
        ]
        key = (
            query,
            tuple(
                (
                    p.user_id,
                    p.label,
                    p.username or "",
                    p.avatar or "",
                    store.avatar_for(p.user_id) or "",
                    store.unread_for(p.user_id),
                    store.is_online(p.user_id) or p.is_online,
                )
                for p in peers
            ),
        )
        if key == self._render_key:
            if self.active_peer in self._rows:
                self._rows[self.active_peer].set_selected(True)
            return
        self._render_key = key
        self.list.clear()
        self._rows = {}
        if not peers:
            tk.Label(
                self.list.body,
                text="No conversations yet.\nAdd a friend from the Friends tab to start chatting.",
                bg=theme.PANEL, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9), justify="left",
            ).pack(anchor="w", padx=18, pady=18)
            return
        avatars = {p.user_id: (store.avatar_for(p.user_id) or p.avatar) for p in peers}
        for peer in peers:
            row = ChatRow(self.list.body, peer, self, avatars.get(peer.user_id, peer.avatar))
            row.pack(fill="x")
            self._rows[peer.user_id] = row
        if self.active_peer in self._rows:
            self._rows[self.active_peer].set_selected(True)

    def on_message_incoming(self, peer_id: str, message: Message) -> None:
        if self.conversation is not None and not self.conversation.is_group and self.active_peer == peer_id:
            self.conversation.receive_message(message)
            store.clear_unread(peer_id)
        else:
            store.bump_unread(peer_id)
        row = self._rows.get(peer_id)
        if row is not None:
            row.refresh()
        else:
            self.refresh()

    def on_presence(self, user_id: str) -> None:
        row = self._rows.get(user_id)
        if row is not None:
            row.refresh()

    # -- navigation --------------------------------------------------------
    def open_conversation(self, user: User) -> None:
        user = store.resolve_peer(user.user_id, user)
        if not store.is_friend(user.user_id):
            toast(self, "You can only chat with people on your friend list", "warn")
            return
        self.active_peer = user.user_id
        store.clear_unread(user.user_id)
        for peer_id, row in self._rows.items():
            row.set_selected(peer_id == user.user_id)

        if self.conversation is not None and not self.conversation.is_group and self.conversation.conversation_id == user.user_id:
            self.conversation.update_header(
                title=user.label,
                subtitle=f"@{user.username}" if user.username else "",
                avatar_url=store.avatar_for(user.user_id) or user.avatar,
            )
            self.conversation.reload()
            return

        for child in self.right.winfo_children():
            child.destroy()
        self.conversation = ConversationPanel(
            self.right,
            conversation_id=user.user_id,
            title=user.label,
            is_group=False,
            avatar_url=store.avatar_for(user.user_id) or user.avatar,
            shell=self.shell,
        )
        self.conversation.grid(row=0, column=0, sticky="nsew")
        self.conversation.reload()
    def close_nonfriend_conversation(self) -> None:
        """Close a private chat whose friendship was removed elsewhere."""
        conv = self.conversation
        if conv is None or conv.is_group:
            return
        if store.is_friend(conv.conversation_id):
            return
        try:
            conv.destroy()
        except Exception:
            pass
        self.conversation = None
        self.active_peer = ""
        self._show_placeholder()
        self._fill()
