"""Groups section: clickable group cards and the open group chat."""

from __future__ import annotations

import tkinter as tk
from typing import Dict, List, Optional

from PIL import ImageTk

from .. import offline
from ..api import api
from ..models import Group, Message
from ..state import store
from . import images, theme
from .conversation import ConversationPanel
from .group_settings import GroupSettingsDialog
from .widgets import (
    Avatar,
    ElidedLabel,
    EntryField,
    HoverButton,
    ModalDialog,
    ScrollFrame,
    ask_text,
    choose,
    collect_background_targets,
    confirm,
    paint_background,
    show_error,
    show_info,
    toast,
)


class GroupCard(tk.Frame):
    def __init__(self, master, group: Group, view: "GroupsView") -> None:
        super().__init__(
            master,
            bg=theme.SURFACE,
            highlightbackground=theme.BORDER,
            highlightthickness=1,
            cursor="hand2",
        )
        self.group = group
        self.view = view
        self._selected = False
        self._build()
        # Not ``_bind``: tkinter.Misc already defines ``_bind(self, what,
        # sequence, func, add)`` and ``widget.bind(...)`` calls it internally.
        # Overriding that name made every GroupCard raise TypeError as soon as
        # it tried to bind a click handler.
        self._bind_events(self)

    def _build(self) -> None:
        self.grid_columnconfigure(1, weight=1)
        avatar = Avatar(
            self, name=self.group.name, url=self.group.avatar, size=44, bg=theme.SURFACE
        )
        avatar.grid(row=0, column=0, rowspan=2, padx=(12, 10), pady=12)
        self.avatar = avatar

        name = tk.Frame(self, bg=theme.SURFACE)
        name.grid(row=0, column=1, sticky="ew", pady=(11, 0))
        name.grid_columnconfigure(0, weight=1)
        self.name_label = ElidedLabel(
            name, text=self.group.name, bg=theme.SURFACE, fg=theme.TEXT,
            font=("DejaVu Sans", 10, "bold"), anchor="w",
        )
        self.name_label.grid(row=0, column=0, sticky="ew")
        admin = self.group.is_admin(store.user.user_id)
        if admin:
            tk.Label(
                name, text="ADMIN", bg=theme.PURPLE_SOFT, fg=theme.PURPLE,
                font=("DejaVu Sans", 7, "bold"), padx=6, pady=1,
            ).grid(row=0, column=1, padx=(6, 10))

        sub = tk.Frame(self, bg=theme.SURFACE)
        sub.grid(row=1, column=1, sticky="ew", pady=(1, 11))
        sub.grid_columnconfigure(0, weight=1)
        count = self.group.member_count or len(self.group.members)
        text = f"{count} member{'s' if count != 1 else ''}"
        if self.group.description:
            text += f" · {self.group.description}"
        self.sub_label = ElidedLabel(
            sub, text=text, bg=theme.SURFACE, fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 8), anchor="w",
        )
        self.sub_label.grid(row=0, column=0, sticky="ew")
        unread = store.unread_for_group(self.group.group_id)
        self.unread = tk.Label(
            sub, text=str(unread if unread < 100 else "99+"), bg=theme.PURPLE,
            fg=theme.WHITE, font=("DejaVu Sans", 8, "bold"), padx=6, pady=1,
        )
        self.unread.grid(row=0, column=1, padx=(6, 10))
        if not unread:
            self.unread.grid_remove()

        gear = HoverButton(
            self,
            text="⚙",
            command=self._open_settings,
            variant="ghost",
            bg=theme.SURFACE,
            hover_bg=theme.SURFACE_RAISED,
            padx=7,
            pady=3,
            size=11,
        )
        gear.grid(row=0, column=2, rowspan=2, padx=(0, 8))

        # Repaint the whole card, not just its direct child frames: the nested
        # labels otherwise keep a SURFACE background and show up as dark boxes
        # when the card is hovered or selected.
        self._paint_targets = collect_background_targets(
            self, (theme.SURFACE, theme.SURFACE_RAISED, theme.PANEL)
        )

    def _bind_events(self, widget) -> None:
        if isinstance(widget, tk.Button):
            return
        widget.bind("<Button-1>", lambda _e: self.view.open_group(self.group))
        widget.bind("<Enter>", lambda _e: self._hover(True))
        widget.bind("<Leave>", lambda _e: self._hover(False))
        for child in widget.winfo_children():
            self._bind_events(child)

    def _hover(self, active: bool) -> None:
        if self._selected:
            return
        color = theme.SURFACE_RAISED if active else theme.SURFACE
        paint_background(self._paint_targets, color)

    def set_selected(self, selected: bool) -> None:
        self._selected = selected
        color = theme.PURPLE_SOFT if selected else theme.SURFACE
        self.configure(highlightbackground=theme.PURPLE if selected else theme.BORDER)
        paint_background(self._paint_targets, color)

    def _open_settings(self) -> None:
        GroupSettingsDialog(self.view, self.view.shell, self.group).show()
        self.view.refresh()


class GroupsView(tk.Frame):
    def __init__(self, master, shell) -> None:
        super().__init__(master, bg=theme.BACKGROUND)
        self.shell = shell
        self.app = shell.app
        self.active_group = ""
        self.conversation: Optional[ConversationPanel] = None
        self._cards: Dict[str, GroupCard] = {}
        self._groups: List[Group] = []
        self._placeholder_mascot: Optional[ImageTk.PhotoImage] = None
        self._render_key = None
        self._build()

    def _build(self) -> None:
        self.grid_rowconfigure(0, weight=1)
        self.grid_columnconfigure(1, weight=1)

        left = tk.Frame(self, bg=theme.PANEL, width=330)
        left.grid(row=0, column=0, sticky="nsew")
        left.grid_propagate(False)
        left.grid_rowconfigure(2, weight=1)

        header = tk.Frame(left, bg=theme.PANEL)
        header.grid(row=0, column=0, sticky="ew", padx=16, pady=(18, 10))
        tk.Label(header, text="Groups", bg=theme.PANEL, fg=theme.TEXT, font=("DejaVu Sans", 17, "bold"), anchor="w").pack(
            side="left"
        )
        actions = tk.Frame(header, bg=theme.PANEL)
        actions.pack(side="left", padx=(12, 0))
        HoverButton(actions, text="＋ Create", command=self.create_group, variant="primary", padx=8, pady=4, size=8).pack(
            side="left", padx=(0, 4)
        )
        HoverButton(actions, text="Join group", command=self.join_group, variant="primary", padx=8, pady=4, size=8).pack(
            side="left"
        )

        tk.Label(
            left, text="YOUR GROUPS", bg=theme.PANEL, fg=theme.TEXT_FAINT,
            font=("DejaVu Sans", 8, "bold"), anchor="w",
        ).grid(row=1, column=0, sticky="ew", padx=18, pady=(4, 6))

        self.list = ScrollFrame(left, bg=theme.PANEL)
        self.list.grid(row=2, column=0, sticky="nsew")

        self.right = tk.Frame(self, bg=theme.BACKGROUND)
        self.right.grid(row=0, column=1, sticky="nsew")
        self.right.grid_rowconfigure(0, weight=1)
        self.right.grid_columnconfigure(0, weight=1)
        self._placeholder()

    def _placeholder(self) -> None:
        for child in self.right.winfo_children():
            child.destroy()
        box = tk.Frame(self.right, bg=theme.BACKGROUND)
        box.place(relx=0.5, rely=0.5, anchor="center")
        try:
            mascot = images.mascot_tips_thumb((110, 165))
            if mascot is None:
                raise RuntimeError("mascot unavailable")
            self._placeholder_mascot = ImageTk.PhotoImage(mascot, master=self)
            tk.Label(box, image=self._placeholder_mascot, bg=theme.BACKGROUND).pack()
        except Exception:
            tk.Label(box, text="👥", bg=theme.BACKGROUND, fg=theme.PURPLE, font=("DejaVu Sans", 42)).pack()
        tk.Label(box, text="Pick a group", bg=theme.BACKGROUND, fg=theme.TEXT, font=("DejaVu Sans", 16, "bold")).pack(
            pady=(10, 2)
        )
        tk.Label(
            box, text="Create one, or join with a code from an admin.",
            bg=theme.BACKGROUND, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 10),
        ).pack()
        HoverButton(
            box, text="Join with code", command=self.join_group,
            variant="primary", padx=12, pady=6, size=9,
        ).pack(pady=(12, 0))

    # -- data --------------------------------------------------------------
    def refresh(self) -> None:
        # The group list is cached in memory; show it before the request.
        self._groups = list(store.groups)
        self._fill()

        def work():
            return store.load_groups()

        def done(groups) -> None:
            self._groups = groups or []
            self._fill()

        self.app.run_async(work, done)

    def _fill(self) -> None:
        key = tuple(
            (
                g.group_id,
                g.name,
                g.description or "",
                g.member_count,
                g.avatar or "",
                store.unread_for_group(g.group_id),
                g.is_admin(store.user.user_id),
            )
            for g in self._groups
        )
        if key == self._render_key:
            if self.active_group in self._cards:
                self._cards[self.active_group].set_selected(True)
            return
        self._render_key = key
        self.list.clear()
        self._cards = {}
        if not self._groups:
            tk.Label(
                self.list.body,
                text="No groups yet.\nCreate one, or join with an admin code.",
                bg=theme.PANEL, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9), justify="left",
            ).pack(anchor="w", padx=18, pady=18)
            HoverButton(
                self.list.body, text="Join with code", command=self.join_group,
                variant="primary", padx=10, pady=5, size=9,
            ).pack(anchor="w", padx=18, pady=(0, 18))
            return
        for group in self._groups:
            card = GroupCard(self.list.body, group, self)
            card.pack(fill="x", padx=10, pady=4)
            self._cards[group.group_id] = card
        if self.active_group in self._cards:
            self._cards[self.active_group].set_selected(True)

    def on_message_incoming(self, group_id: str, message: Message) -> None:
        if self.conversation is not None and self.conversation.is_group and self.active_group == group_id:
            self.conversation.receive_message(message)
        else:
            store.bump_group_unread(group_id)
            card = self._cards.get(group_id)
            if card is not None:
                unread = store.unread_for_group(group_id)
                card.unread.configure(text=str(unread if unread < 100 else "99+"))
                card.unread.grid()
            else:
                self.refresh()

    def on_presence(self, _user_id: str) -> None:
        if self.conversation is not None and self.conversation.is_group:
            self.conversation.update_header()

    # -- navigation --------------------------------------------------------
    def open_group(self, group: Group) -> None:
        self.active_group = group.group_id
        store.unread.pop(f"group:{group.group_id}", None)
        for group_id, card in self._cards.items():
            card.set_selected(group_id == group.group_id)
            if group_id == group.group_id:
                card.unread.grid_remove()

        if self.conversation is not None and self.conversation.is_group and self.conversation.conversation_id == group.group_id:
            self.conversation.update_header(
                title=group.name, subtitle=f"{group.member_count or len(group.members)} members", avatar_url=group.avatar
            )
            self.conversation.reload()
            return

        for child in self.right.winfo_children():
            child.destroy()
        self.conversation = ConversationPanel(
            self.right,
            conversation_id=group.group_id,
            title=group.name,
            is_group=True,
            avatar_url=group.avatar,
            shell=self.shell,
        )
        self.conversation.grid(row=0, column=0, sticky="nsew")
        self.conversation.reload()

    # -- create / join -----------------------------------------------------
    def create_group(self) -> None:
        if offline.offline.is_down():
            toast(self, "Group chats and rooms are unavailable while servers are offline", "warn")
            return
        dialog = ModalDialog(self, "Create a group", width=500, height=430)
        name = EntryField(dialog.body, label="Group name", bg=theme.PANEL, width=42)
        name.pack(fill="x", pady=(0, 10))
        description = EntryField(dialog.body, label="Description", bg=theme.PANEL, width=42)
        description.pack(fill="x", pady=(0, 10))
        private_var = tk.BooleanVar(value=True)
        tk.Checkbutton(
            dialog.body,
            text="Private group (invite only)",
            variable=private_var,
            bg=theme.PANEL,
            fg=theme.TEXT_MUTED,
            selectcolor=theme.SURFACE,
            activebackground=theme.PANEL,
            activeforeground=theme.TEXT,
            bd=0,
            highlightthickness=0,
            font=("DejaVu Sans", 9),
            anchor="w",
        ).pack(fill="x", pady=(0, 10))
        tk.Label(
            dialog.body,
            text="You become the owner. Invite members from the group settings afterwards.",
            bg=theme.PANEL, fg=theme.TEXT_FAINT, font=("DejaVu Sans", 8), wraplength=420, justify="left",
        ).pack(fill="x")
        status = tk.Label(dialog.body, text="", bg=theme.PANEL, fg=theme.DANGER, font=("DejaVu Sans", 9), anchor="w")
        status.pack(fill="x", pady=(8, 0))

        def submit() -> None:
            if not name.get():
                status.configure(text="Give the group a name.")
                return
            create_button.configure(state="disabled", text="Creating…")

            def work():
                return api.create_group(name.get(), description.get(), private_var.get())

            def done(result) -> None:
                ok, data = result
                if not ok:
                    create_button.configure(state="normal", text="Create group")
                    status.configure(text=str(data.get("error") if isinstance(data, dict) else data))
                    return
                dialog.destroy()
                toast(self, "Group created.", "ok")
                self.refresh()

            self.app.run_async(work, done, lambda exc: (create_button.configure(state="normal", text="Create group"), status.configure(text=str(exc))))

        create_button = dialog.add_button("Create group", submit, "primary")
        dialog.add_button("Cancel", dialog.destroy, "ghost")
        name.focus()
        dialog.show()

    def join_group(self) -> None:
        if offline.offline.is_down():
            toast(self, "Group chats and rooms are unavailable while servers are offline", "warn")
            return
        code = ask_text(self, "Join a group", "Enter the invite code an admin shared with you:")
        if not code:
            return

        def preview():
            return api.preview_invite(code)

        def preview_done(result) -> None:
            ok, data = result
            if not ok:
                show_error(self, "Join group", str(data.get("error") if isinstance(data, dict) else data))
                return
            group = data.get("group") if isinstance(data, dict) else None
            name = (group or {}).get("name") if isinstance(group, dict) else ""
            if not confirm(self, "Join group", f"Join {name or 'this group'}?"):
                return

            def done(result2) -> None:
                ok2, data2 = result2
                if ok2:
                    toast(self, "Joined the group.", "ok")
                    self.refresh()
                else:
                    show_error(self, "Join group", str(data2.get("error") if isinstance(data2, dict) else data2))

            self.app.run_async(lambda: api.join_group(code), done)

        self.app.run_async(preview, preview_done)
