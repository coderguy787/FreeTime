"""Group settings: identity, membership, invitations and group votes.

Mirrors the Android ``GroupSettingsScreen`` plus ``GroupVotingScreen``.  The
group conversation only shows messages; everything about the group itself -
renaming it, its picture, one-time join codes, inviting friends, leaving,
deleting - lives here.

Role hierarchy (Android parity): Owner > Admin > Moderator > Member.

    Owner      the group creator - may do everything except be removed
    Admin      promoted by the owner - manage name, picture, privacy,
               invites and members
    Moderator  system-level moderator - may vote, may not manage the group
    Member     may edit the description and vote

Invites use ONE-TIME JOIN CODES only.  An owner/admin picks the expiry and a
friend can be handed the code automatically as a private message.

Deleting a group is not a single user's decision: the server requires a vote
that more than half the members approve, so this dialog shows the open votes
and lets the user cast one.
"""

from __future__ import annotations

import os
import tkinter as tk
from tkinter import filedialog
from typing import Any, Callable, Dict, List, Optional

from ..api import api
from ..models import Group, GroupMember, User
from ..state import store
from . import theme
from .widgets import (
    Avatar,
    ElidedLabel,
    EntryField,
    HoverButton,
    ModalDialog,
    ScrollFrame,
    ask_text,
    badge,
    confirm,
    divider,
    make_menu,
    show_error,
    show_info,
    toast,
)

# Android role colours: Owner gold, Admin red, Moderator orange, Member grey.
ROLE_COLOURS = {
    "Owner": "#FFD700",
    "Admin": "#FF5C7A",
    "Moderator": "#F5A623",
    "Member": "#9A9AAE",
}
ROLE_TEXT_COLOURS = {
    "Owner": "#231A00",
    "Admin": "#FFFFFF",
    "Moderator": "#231A00",
    "Member": "#10151B",
}
ROLE_ORDER = {"Owner": 0, "Admin": 1, "Moderator": 2, "Member": 3}

# Discord-style expiry chooser for a freshly generated one-time code.
DURATION_CHOICES = (
    (1, "Expires in 1 hour"),
    (24, "Expires in 24 hours"),
    (168, "Expires in 7 days"),
    (720, "Expires in 30 days"),
    (0, "Never expires"),
)


def _role_of(member: GroupMember, owner_id: str) -> str:
    if owner_id and member.user_id == owner_id:
        return "Owner"
    if (member.role or "").upper() in ("OWNER", "CREATOR"):
        return "Owner"
    return member.hierarchy_role(owner_id)


def _as_int(value: Any, fallback: int = 0) -> int:
    try:
        return int(value)
    except (TypeError, ValueError):
        return fallback


def _error(data: Any, fallback: str) -> str:
    if isinstance(data, dict):
        for key in ("error", "message", "details"):
            if data.get(key):
                return str(data[key])
    return fallback


class GroupSettingsDialog(ModalDialog):
    """Everything about one group, in one dialog."""

    def __init__(self, parent, shell, group: Group) -> None:
        super().__init__(parent, f"{group.name} settings", width=900, height=700)
        self.shell = shell
        self.app = shell.app if shell is not None else None
        self.group = group
        self.members: List[GroupMember] = list(group.members or [])
        self.invite_code = group.invite_code or ""
        self.my_role = "Member"
        self._pages: Dict[str, tk.Frame] = {}
        self._nav_buttons: Dict[str, HoverButton] = {}
        self._active = ""
        self._compose()
        self._select("General")
        self._refresh_role_gate()
        self._load_members(initial=True)
        # The list endpoint omits the picture; fetch the full record so the real
        # group picture shows even when opened from a lightweight Group object.
        if not self.group.avatar:
            self._load_full_group()

    # ------------------------------------------------------------------
    # layout
    # ------------------------------------------------------------------
    def _compose(self) -> None:
        self.status_label = tk.Label(
            self.footer,
            text="",
            bg=theme.PANEL,
            fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9),
            anchor="w",
            justify="left",
            wraplength=520,
        )
        self.status_label.pack(side="left", fill="x", expand=True)
        self.add_button("Close", self.destroy, "ghost")

        self.body.grid_columnconfigure(1, weight=1)
        self.body.grid_rowconfigure(0, weight=1)

        sidebar = tk.Frame(self.body, bg=theme.SURFACE, width=180)
        sidebar.grid(row=0, column=0, sticky="nsw", padx=(0, 12))
        sidebar.grid_propagate(False)

        for name in ("General", "Invitations", "Members", "Votes"):
            button = HoverButton(
                sidebar,
                text=f"  {name}",
                command=lambda n=name: self._select(n),
                variant="nav",
                anchor="w",
                padx=10,
                pady=9,
                size=9,
                bold=True,
            )
            button.pack(fill="x", padx=8, pady=2)
            self._nav_buttons[name] = button

        self.side_hint = tk.Label(
            sidebar,
            text="",
            bg=theme.SURFACE,
            fg=theme.TEXT_FAINT,
            font=("DejaVu Sans", 8),
            anchor="w",
            justify="left",
            wraplength=150,
        )
        self.side_hint.pack(side="bottom", fill="x", padx=12, pady=12)

        self.stack = tk.Frame(self.body, bg=theme.PANEL)
        self.stack.grid(row=0, column=1, sticky="nsew")
        self.stack.grid_rowconfigure(0, weight=1)
        self.stack.grid_columnconfigure(0, weight=1)

        self._pages["General"] = self._build_general()
        self._pages["Invitations"] = self._build_invitations()
        self._pages["Members"] = self._build_members()
        self._pages["Votes"] = self._build_votes()
        for page in self._pages.values():
            page.grid(row=0, column=0, sticky="nsew")
            page.grid_remove()

    def _page(self) -> ScrollFrame:
        page = ScrollFrame(self.stack, bg=theme.PANEL)
        page.body.grid_columnconfigure(0, weight=1)
        return page

    def _select(self, name: str) -> None:
        if name not in self._pages:
            return
        self._active = name
        for label, button in self._nav_buttons.items():
            button.set_selected(label == name)
        for label, page in self._pages.items():
            if label == name:
                page.grid()
            else:
                page.grid_remove()
        if name == "Invitations":
            if self.my_role in ("Owner", "Admin"):
                self._load_invitable()
        elif name == "Members":
            self._fill_members()
            self._load_members()
        elif name == "Votes":
            self._load_votes()
        else:
            self.set_status("")

    # ------------------------------------------------------------------
    # helpers
    # ------------------------------------------------------------------
    def _guard(self, done: Callable[[Any], None]) -> Callable[[Any], None]:
        def wrapped(result: Any) -> None:
            try:
                if not self.winfo_exists():
                    return
            except Exception:
                return
            done(result)

        return wrapped

    def set_status(self, text: str, tone: str = "info") -> None:
        colour = {
            "ok": theme.SUCCESS,
            "error": theme.DANGER,
            "warn": theme.WARNING,
        }.get(tone, theme.TEXT_MUTED)
        try:
            self.status_label.configure(text=text, fg=colour)
        except Exception:
            pass

    def _owner_id(self) -> str:
        creator = getattr(self.group, "creator_id", "") or ""
        if creator:
            return creator
        for member in self.members:
            if (member.role or "").upper() in ("OWNER", "CREATOR"):
                return member.user_id
        return ""

    def _member_for_me(self) -> Optional[GroupMember]:
        me = store.user.user_id
        for member in self.members:
            if member.user_id == me:
                return member
        return None

    def _load_full_group(self) -> None:
        def done(result: Any) -> None:
            ok, data = result
            if not ok or not isinstance(data, dict):
                return
            payload = data.get("group") if isinstance(data.get("group"), dict) else data
            full = Group.from_dict(payload)
            if full.avatar:
                self.group.avatar = full.avatar
            if full.name:
                self.group.name = full.name
            if full.description:
                self.group.description = full.description
            if full.creator_id:
                self.group.creator_id = full.creator_id
            if full.creator_username:
                self.group.creator_username = full.creator_username
            if full.admins:
                self.group.admins = full.admins
            self._refresh_header()
            self._refresh_role_gate()

        self.app.run_async(lambda: api.get_group(self.group.group_id), self._guard(done))

    def _load_members(self, initial: bool = False) -> None:
        def work() -> List[GroupMember]:
            fetched = store.load_group_members(self.group.group_id)
            return fetched or list(self.group.members or [])

        def done(members: List[GroupMember]) -> None:
            if members:
                self.members = members
                self.group.members = members
                if not self.group.member_count:
                    self.group.member_count = len(members)
            self._refresh_header()
            self._refresh_role_gate()
            if self._active == "Members":
                self._fill_members()
            if self._active == "Invitations" and self.my_role in ("Owner", "Admin"):
                self._load_invitable()

        self.app.run_async(work, self._guard(done))

    def _refresh_header(self) -> None:
        count = max(len(self.members or []), len(self.group.members or []), self.group.member_count or 0)
        privacy = "Private group" if self.group.is_private else "Public group"
        description = (self.group.description or "").strip()
        subtitle = f"{count} member{'s' if count != 1 else ''}  ·  {privacy}"
        if description:
            subtitle += f"  ·  {description}"
        try:
            self.title_label.set_text(self.group.name)
            self.avatar.set(self.group.name, self.group.avatar, None)
            self.subtitle_label.set_text(subtitle)
        except Exception:
            pass

    # ------------------------------------------------------------------
    # role gate
    # ------------------------------------------------------------------
    def _refresh_role_gate(self) -> None:
        me = store.user.user_id
        owner_id = self._owner_id()
        found = self._member_for_me()
        role = "Member"
        if owner_id and me == owner_id:
            role = "Owner"
        elif me and me in (self.group.admins or []):
            role = "Admin"
        elif found is not None:
            role = _role_of(found, owner_id)
        if role == "Member" and found is not None and found.is_admin:
            role = "Admin"
        self.my_role = role
        can_manage = role in ("Owner", "Admin")
        is_owner = role == "Owner"

        try:
            colour = ROLE_COLOURS.get(role, theme.TEXT_MUTED)
            text = ROLE_TEXT_COLOURS.get(role, theme.BLACK)
            self.role_pill.configure(text=role, bg=colour, fg=text)
        except Exception:
            pass

        # General: description is editable by everyone (Android parity); the
        # name, picture and privacy toggle are owner/admin only.
        try:
            self.name_field.entry.configure(state="normal" if can_manage else "disabled")
            self.private_check.configure(state="normal" if can_manage else "disabled")
            if can_manage:
                self.picture_button.pack(side="left", padx=(10, 0))
            else:
                self.picture_button.pack_forget()
            self.change_hint.configure(text="" if can_manage else "Only the owner and admins can change the group picture.")
            self.general_admin_hint.configure(
                text="" if can_manage else "Only the owner and admins can rename the group or change who can join it."
            )
            self.save_button.configure(text="Update settings" if can_manage else "Update description")
        except Exception:
            pass

        try:
            self._sync_invite_visibility()
        except Exception:
            pass

        try:
            self.members_admin_hint.configure(
                text="" if can_manage else "Only the owner and admins can promote or remove members. You can still see who is in the group."
            )
            self.leave_button.pack_forget()
            self.delete_button.pack_forget()
            if not is_owner:
                self.leave_button.pack(fill="x", pady=(0, 6))
            if can_manage:
                self.delete_button.pack(fill="x", pady=(0, 6))
            self.danger_hint.configure(
                text=""
                if can_manage
                else "Only the owner and admins can start a deletion vote. The owner cannot leave the group."
            )
        except Exception:
            pass

        if is_owner:
            hint = "You own this group. You can change everything and manage members, invites and votes."
        elif role == "Admin":
            hint = "As an admin you can manage the group, its invites and its members."
        elif role == "Moderator":
            hint = "Moderators can vote on group decisions. Only the owner and admins can change group settings."
        else:
            hint = "Only the owner and admins can change group settings. You can edit the description and vote."
        try:
            self.side_hint.configure(text=hint)
        except Exception:
            pass
        self._fill_members()

    # ------------------------------------------------------------------
    # general
    # ------------------------------------------------------------------
    def _build_general(self) -> tk.Frame:
        page = self._page()
        body = page.body

        header = tk.Frame(body, bg=theme.SURFACE, highlightbackground=theme.BORDER, highlightthickness=1)
        header.pack(fill="x", pady=(0, 12))
        self.avatar = Avatar(header, name=self.group.name, url=self.group.avatar, size=64, bg=theme.SURFACE)
        self.avatar.pack(side="left", padx=14, pady=12)
        identity = tk.Frame(header, bg=theme.SURFACE)
        identity.pack(side="left", fill="x", expand=True, pady=12)
        title_row = tk.Frame(identity, bg=theme.SURFACE)
        title_row.pack(fill="x")
        self.title_label = ElidedLabel(
            title_row, text=self.group.name, bg=theme.SURFACE, fg=theme.TEXT,
            font=("DejaVu Sans", 14, "bold"), anchor="w",
        )
        self.title_label.pack(side="left", fill="x", expand=True)
        self.role_pill = tk.Label(
            title_row, text="", bg=theme.PURPLE_SOFT, fg=theme.PURPLE,
            font=("DejaVu Sans", 8, "bold"), padx=9, pady=2,
        )
        self.role_pill.pack(side="right", padx=(8, 0))
        self.subtitle_label = ElidedLabel(
            identity, text="", bg=theme.SURFACE, fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9), anchor="w",
        )
        self.subtitle_label.pack(fill="x", pady=(4, 0))

        picture_row = tk.Frame(body, bg=theme.PANEL)
        picture_row.pack(fill="x", pady=(0, 10))
        self.picture_button = HoverButton(
            picture_row, text="Change picture", command=self._pick_picture,
            variant="primary", padx=12, pady=5, size=9,
        )
        self.picture_button.pack(side="left")
        self.change_hint = tk.Label(
            picture_row, text="", bg=theme.PANEL, fg=theme.TEXT_FAINT,
            font=("DejaVu Sans", 8), anchor="w", justify="left", wraplength=520,
        )
        self.change_hint.pack(side="left", fill="x", expand=True, padx=(10, 0))

        divider(body, pady=(2, 8))

        self.name_field = EntryField(body, label="Group name", value=self.group.name, bg=theme.PANEL, width=48)
        self.name_field.pack(fill="x", pady=(0, 8))
        tk.Label(
            body, text="Description", bg=theme.PANEL, fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9, "bold"), anchor="w",
        ).pack(fill="x", pady=(0, 4))
        self.description_box = tk.Text(
            body, height=4, bg=theme.SURFACE, fg=theme.TEXT, insertbackground=theme.TEXT,
            selectbackground=theme.PURPLE, selectforeground=theme.WHITE,
            relief="flat", bd=0, padx=10, pady=8,
            highlightbackground=theme.SURFACE_RAISED, highlightcolor=theme.PURPLE,
            highlightthickness=1, font=("DejaVu Sans", 10), wrap="word",
        )
        self.description_box.pack(fill="x", pady=(0, 8))
        self.description_box.insert("1.0", self.group.description or "")

        self.private_var = tk.BooleanVar(value=bool(self.group.is_private))
        self.private_check = tk.Checkbutton(
            body, text="Private group — only invited people can join with a one-time code",
            variable=self.private_var, bg=theme.PANEL, fg=theme.TEXT_MUTED,
            selectcolor=theme.SURFACE, activebackground=theme.PANEL,
            activeforeground=theme.TEXT, bd=0, highlightthickness=0,
            font=("DejaVu Sans", 9), anchor="w",
        )
        self.private_check.pack(fill="x", pady=(0, 6))
        self.general_admin_hint = tk.Label(
            body, text="", bg=theme.PANEL, fg=theme.TEXT_FAINT,
            font=("DejaVu Sans", 8), anchor="w", justify="left", wraplength=600,
        )
        self.general_admin_hint.pack(fill="x", pady=(0, 8))

        self.save_button = HoverButton(
            body, text="Update settings", command=self._save_general,
            variant="primary", padx=16, pady=7, size=9, bold=True,
        )
        self.save_button.pack(fill="x", pady=(0, 16))

        danger = tk.Frame(body, bg=theme.SURFACE, highlightbackground=theme.DANGER, highlightthickness=1)
        danger.pack(fill="x", pady=(0, 8))
        inner = tk.Frame(danger, bg=theme.SURFACE)
        inner.pack(fill="x", padx=14, pady=12)
        tk.Label(
            inner, text="Danger zone", bg=theme.SURFACE, fg=theme.DANGER,
            font=("DejaVu Sans", 10, "bold"), anchor="w",
        ).pack(fill="x")
        tk.Label(
            inner,
            text="Deleting a group needs more than half of the members to agree, "
                 "so an owner or admin starts a vote instead of deleting outright.",
            bg=theme.SURFACE, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8),
            anchor="w", justify="left", wraplength=580,
        ).pack(fill="x", pady=(3, 8))
        self.leave_button = HoverButton(
            inner, text="Leave group", command=self._leave_group,
            variant="danger", padx=12, pady=6, size=9,
        )
        self.delete_button = HoverButton(
            inner, text="Start deletion vote", command=self._request_deletion_vote,
            variant="danger", padx=12, pady=6, size=9,
        )
        self.danger_hint = tk.Label(
            inner, text="", bg=theme.SURFACE, fg=theme.TEXT_FAINT,
            font=("DejaVu Sans", 8), anchor="w", justify="left", wraplength=580,
        )
        self.danger_hint.pack(fill="x", pady=(4, 0))

        return page

    def _save_general(self) -> None:
        can_manage = self.my_role in ("Owner", "Admin")
        name = self.name_field.get() if can_manage else self.group.name
        if not name:
            self.set_status("A group needs a name", "warn")
            return
        description = self.description_box.get("1.0", "end").strip()

        fields: Dict[str, Any] = {"description": description}
        if can_manage:
            fields["name"] = name
            fields["isPrivate"] = bool(self.private_var.get())

        def done(result: Any) -> None:
            ok, data = result
            if not ok:
                self.set_status(_error(data, "Could not save"), "error")
                return
            self.group.name = name
            self.group.description = description
            if can_manage:
                self.group.is_private = bool(fields["isPrivate"])
            self._refresh_header()
            self.set_status("Saved", "ok")

        self.app.run_async(lambda: api.update_group(self.group.group_id, **fields), self._guard(done))

    def _pick_picture(self) -> None:
        if self.my_role not in ("Owner", "Admin"):
            self.set_status("Only the owner and admins can change the picture", "warn")
            return
        path = filedialog.askopenfilename(
            title="Group picture",
            filetypes=[("Images", "*.png *.jpg *.jpeg *.webp"), ("All files", "*.*")],
        )
        if not path:
            return
        self.set_status("Uploading picture…")

        def done(result: Any) -> None:
            ok, data = result
            if not ok:
                self.set_status(_error(data, "Upload failed"), "error")
                return
            url = ""
            if isinstance(data, dict):
                url = str(data.get("picture") or data.get("url") or data.get("avatar") or "")
            if url:
                self.group.avatar = url
            self.avatar.set(self.group.name, self.group.avatar, None)
            self._refresh_header()
            self.set_status("Picture updated", "ok")

        self.app.run_async(
            lambda: api.upload_group_picture(self.group.group_id, path),
            self._guard(done),
        )

    def _leave_group(self) -> None:
        if self.my_role == "Owner":
            self.set_status("The owner cannot leave before deleting the group", "warn")
            return
        if not confirm(self, "Leave group", f"Leave {self.group.name}?", danger=True):
            return

        def done(result: Any) -> None:
            ok, data = result
            if not ok:
                self.set_status(_error(data, "Could not leave"), "error")
                return
            try:
                store.clear_group_messages(self.group.group_id)
                store.load_groups()
            except Exception:
                pass
            self.set_status("You left the group", "ok")
            self.destroy()

        self.app.run_async(lambda: api.leave_group(self.group.group_id), self._guard(done))

    def _request_deletion_vote(self) -> None:
        if self.my_role not in ("Owner", "Admin"):
            self.set_status("Only the owner and admins can start a deletion vote", "warn")
            return
        if not confirm(
            self,
            "Delete group",
            "Deleting a group needs more than half the members to agree.\nStart a deletion vote?",
            danger=True,
        ):
            return

        def done(result: Any) -> None:
            ok, data = result
            if ok:
                self.set_status("Deletion vote started", "ok")
                self._select("Votes")
            else:
                self.set_status(_error(data, "Could not start the vote"), "error")

        self.app.run_async(lambda: api.initiate_deletion_vote(self.group.group_id), self._guard(done))

    # ------------------------------------------------------------------
    # invitations
    # ------------------------------------------------------------------
    def _build_invitations(self) -> tk.Frame:
        page = self._page()
        body = page.body

        tk.Label(
            body, text="One-time join code", bg=theme.PANEL, fg=theme.TEXT,
            font=("DejaVu Sans", 11, "bold"), anchor="w",
        ).pack(fill="x")
        tk.Label(
            body,
            text="Each code works exactly once. The owner or an admin picks how long it stays valid.",
            bg=theme.PANEL, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8),
            anchor="w", justify="left", wraplength=600,
        ).pack(fill="x", pady=(2, 8))

        self.code_label = tk.Label(
            body, text=self.invite_code or "No active invite code",
            bg=theme.SURFACE, fg=theme.TEXT, font=("DejaVu Sans Mono", 13, "bold"),
            padx=14, pady=12, anchor="w", justify="left",
            highlightbackground=theme.SURFACE_RAISED, highlightthickness=1,
        )
        self.code_label.pack(fill="x", pady=(0, 8))

        controls = tk.Frame(body, bg=theme.PANEL)
        controls.pack(fill="x", pady=(0, 6))
        self.duration_var = tk.StringVar(value=DURATION_CHOICES[1][1])
        self.duration_menu = tk.OptionMenu(
            controls, self.duration_var, *[label for _hours, label in DURATION_CHOICES]
        )
        self.duration_menu.configure(
            bg=theme.SURFACE, fg=theme.TEXT, activebackground=theme.SURFACE_HOVER,
            activeforeground=theme.TEXT, relief="flat", bd=0, highlightthickness=0,
            font=("DejaVu Sans", 9), anchor="w",
        )
        self.duration_menu["menu"].configure(
            bg=theme.SURFACE, fg=theme.TEXT, activebackground=theme.PURPLE,
            activeforeground=theme.WHITE, font=("DejaVu Sans", 9),
            bd=0, relief="flat", activeborderwidth=0,
        )
        self.duration_menu.pack(side="left", fill="x", expand=True, padx=(0, 6))

        self.generate_button = HoverButton(
            controls, text="Generate code", command=lambda: self._invite_code_action("generate"),
            variant="primary", padx=10, pady=5, size=8,
        )
        self.generate_button.pack(side="left", padx=2)
        self.copy_button = HoverButton(
            controls, text="Copy", command=self._copy_code, variant="secondary",
            padx=10, pady=5, size=8,
        )
        self.copy_button.pack(side="left", padx=2)
        self.revoke_button = HoverButton(
            controls, text="Revoke", command=lambda: self._invite_code_action("revoke"),
            variant="danger", padx=10, pady=5, size=8,
        )
        self.revoke_button.pack(side="left", padx=2)

        self.invite_admin_hint = tk.Label(
            body, text="", bg=theme.PANEL, fg=theme.TEXT_FAINT,
            font=("DejaVu Sans", 8), anchor="w", justify="left", wraplength=600,
        )
        self.invite_admin_hint.pack(fill="x", pady=(4, 12))

        divider(body, pady=(2, 8))
        tk.Label(
            body, text="Invite a friend", bg=theme.PANEL, fg=theme.TEXT,
            font=("DejaVu Sans", 11, "bold"), anchor="w",
        ).pack(fill="x")
        tk.Label(
            body,
            text="Sends a freshly generated one-time code to a friend as a private message.",
            bg=theme.PANEL, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8),
            anchor="w", justify="left", wraplength=600,
        ).pack(fill="x", pady=(2, 8))
        self.friends_hint = tk.Label(
            body, text="Loading friends…", bg=theme.PANEL, fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9), anchor="w", justify="left",
        )
        self.friends_hint.pack(fill="x", pady=(0, 6))
        self.friends_list = tk.Frame(body, bg=theme.PANEL)
        self.friends_list.pack(fill="x")

        return page

    def _sync_invite_visibility(self) -> None:
        can_manage = self.my_role in ("Owner", "Admin")
        has_code = bool(self.invite_code)
        try:
            self.code_label.configure(text=self.invite_code or "No active invite code")
            if can_manage:
                self.generate_button.pack(side="left", padx=2)
                self.duration_menu.pack(side="left", fill="x", expand=True, padx=(0, 6))
            else:
                self.generate_button.pack_forget()
                self.duration_menu.pack_forget()
            self.duration_menu.configure(state="normal" if can_manage else "disabled")
            if can_manage and has_code:
                self.revoke_button.pack(side="left", padx=2)
            else:
                self.revoke_button.pack_forget()
            if has_code:
                self.copy_button.pack(side="left", padx=2)
            else:
                self.copy_button.pack_forget()
            self.invite_admin_hint.configure(
                text="" if can_manage else "Only the owner and admins can create or revoke invite codes. You can still copy an active code."
            )
        except Exception:
            pass

    def _copy_code(self) -> None:
        if not self.invite_code:
            return
        try:
            self.clipboard_clear()
            self.clipboard_append(self.invite_code)
            self.set_status("Invite code copied to the clipboard", "ok")
        except Exception:
            pass

    def _selected_duration(self) -> int:
        label = self.duration_var.get()
        for hours, text in DURATION_CHOICES:
            if text == label:
                return hours
        return 24

    def _invite_code_action(self, action: str) -> None:
        if self.my_role not in ("Owner", "Admin"):
            self.set_status("Only the owner and admins can manage invite codes", "warn")
            return
        expires = self._selected_duration()

        def work():
            if action == "generate":
                return api.generate_invite_code(self.group.group_id, expires_in_hours=expires)
            return api.revoke_invite_code(self.group.group_id)

        def done(result: Any) -> None:
            ok, data = result
            if not ok:
                self.set_status(_error(data, "Invite code failed"), "error")
                return
            if action == "generate":
                code = ""
                if isinstance(data, dict):
                    code = str(data.get("inviteCode") or data.get("code") or "")
                if code:
                    self.invite_code = code
                    self.group.invite_code = code
                self._sync_invite_visibility()
                if expires == 0:
                    self.set_status("One-time code ready — it never expires", "ok")
                else:
                    self.set_status(f"One-time code ready — valid for {expires}h", "ok")
            else:
                self.invite_code = ""
                self.group.invite_code = ""
                self._sync_invite_visibility()
                self.set_status("Invite code revoked", "ok")

        self.app.run_async(work, self._guard(done))

    def _load_invitable(self) -> None:
        if self.my_role not in ("Owner", "Admin"):
            return
        self.friends_hint.configure(text="Loading friends…")
        for child in self.friends_list.winfo_children():
            child.destroy()

        def done(result: Any) -> None:
            ok, data = result
            peers: List[User] = []
            if ok:
                if isinstance(data, dict):
                    raw = data.get("friends") or data.get("users") or []
                elif isinstance(data, list):
                    raw = data
                else:
                    raw = []
                peers = [User.from_dict(p) for p in raw if p]
            member_ids = {m.user_id for m in self.members if m.user_id}
            member_ids.add(store.user.user_id)
            seen = set()
            unique: List[User] = []
            for peer in peers:
                if not peer.user_id or peer.user_id in member_ids or peer.user_id in seen:
                    continue
                seen.add(peer.user_id)
                unique.append(peer)
            for child in self.friends_list.winfo_children():
                child.destroy()
            if not unique:
                self.friends_hint.configure(
                    text="Everyone you are friends with is already in this group."
                    if ok
                    else "Could not load your friends"
                )
                return
            self.friends_hint.configure(text="")
            for peer in unique:
                row = tk.Frame(
                    self.friends_list, bg=theme.SURFACE,
                    highlightbackground=theme.BORDER, highlightthickness=1,
                )
                row.pack(fill="x", pady=3)
                Avatar(row, name=peer.label, url=peer.avatar, size=32, bg=theme.SURFACE).pack(
                    side="left", padx=(10, 8), pady=7
                )
                info = tk.Frame(row, bg=theme.SURFACE)
                info.pack(side="left", fill="x", expand=True)
                tk.Label(
                    info, text=peer.label, bg=theme.SURFACE, fg=theme.TEXT,
                    font=("DejaVu Sans", 9, "bold"), anchor="w",
                ).pack(fill="x")
                if peer.username and peer.username != peer.label:
                    tk.Label(
                        info, text=f"@{peer.username}", bg=theme.SURFACE,
                        fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8), anchor="w",
                    ).pack(fill="x")
                HoverButton(
                    row, text="Send invite", command=lambda p=peer: self._invite(p),
                    variant="primary", padx=10, pady=4, size=8,
                ).pack(side="right", padx=10)

        self.app.run_async(
            lambda: api.get_friends(not_in_group=self.group.group_id),
            self._guard(done),
        )

    def _invite(self, peer: User) -> None:
        if self.my_role not in ("Owner", "Admin"):
            self.set_status("Only the owner and admins can invite people", "warn")
            return
        expires = self._selected_duration()

        def work():
            ok_code, code_data = api.generate_invite_code(
                self.group.group_id, expires_in_hours=expires
            )
            if not ok_code or not isinstance(code_data, dict):
                return False, {"error": _error(code_data, "Could not create an invite code")}
            code = str(code_data.get("inviteCode") or code_data.get("code") or "")
            if not code:
                return False, {"error": "The server returned no invite code"}
            text = (
                f"You are invited to join {self.group.name}!\n"
                f"One-time join code: {code}\n"
                f"It works exactly once and"
                f"{' never expires' if expires == 0 else f' expires in {expires}h'}."
            )
            ok_msg, msg_data = api.send_message(peer.user_id, text)
            if not ok_msg:
                return False, {"error": _error(msg_data, "Could not message this friend")}
            return True, {"code": code}

        def done(result: Any) -> None:
            ok, data = result
            if ok:
                self.invite_code = str(data.get("code") or self.invite_code)
                self.group.invite_code = self.invite_code
                self._sync_invite_visibility()
                self.set_status(f"Invite code sent to {peer.label}", "ok")
            else:
                self.set_status(_error(data, "Invite failed"), "error")

        self.app.run_async(work, self._guard(done))

    # ------------------------------------------------------------------
    # members
    # ------------------------------------------------------------------
    def _build_members(self) -> tk.Frame:
        page = self._page()
        body = page.body
        self.members_title = tk.Label(
            body, text="Members", bg=theme.PANEL, fg=theme.TEXT,
            font=("DejaVu Sans", 11, "bold"), anchor="w",
        )
        self.members_title.pack(fill="x")
        tk.Label(
            body,
            text="Ordered owner → admin → moderator → member. Only the owner and "
                 "admins can promote or remove people, and the owner is never actionable.",
            bg=theme.PANEL, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8),
            anchor="w", justify="left", wraplength=600,
        ).pack(fill="x", pady=(2, 6))
        self.members_admin_hint = tk.Label(
            body, text="", bg=theme.PANEL, fg=theme.TEXT_FAINT,
            font=("DejaVu Sans", 8), anchor="w", justify="left", wraplength=600,
        )
        self.members_admin_hint.pack(fill="x", pady=(0, 8))
        self.members_list = tk.Frame(body, bg=theme.PANEL)
        self.members_list.pack(fill="x")
        return page

    def _fill_members(self) -> None:
        if not hasattr(self, "members_list"):
            return
        for child in self.members_list.winfo_children():
            child.destroy()
        owner_id = self._owner_id()
        me = store.user.user_id
        can_manage = self.my_role in ("Owner", "Admin")
        try:
            self.members_title.configure(text=f"Members · {len(self.members)}")
        except Exception:
            pass

        ordered = sorted(
            self.members,
            key=lambda m: (ROLE_ORDER.get(_role_of(m, owner_id), 3), (m.label or "").lower()),
        )
        if not ordered:
            tk.Label(
                self.members_list, text="No members listed", bg=theme.PANEL,
                fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9),
            ).pack(anchor="w", pady=8)
            return

        for member in ordered:
            role = _role_of(member, owner_id)
            is_me = member.user_id == me
            row = tk.Frame(
                self.members_list, bg=theme.SURFACE,
                highlightbackground=theme.BORDER, highlightthickness=1,
            )
            row.pack(fill="x", pady=3)
            Avatar(
                row, name=member.label, url=member.avatar or store.avatar_for(member.user_id),
                size=38, bg=theme.SURFACE,
            ).pack(side="left", padx=(10, 8), pady=8)

            identity = tk.Frame(row, bg=theme.SURFACE)
            identity.pack(side="left", fill="x", expand=True)
            name_row = tk.Frame(identity, bg=theme.SURFACE)
            name_row.pack(fill="x")
            tk.Label(
                name_row, text=member.label, bg=theme.SURFACE, fg=theme.TEXT,
                font=("DejaVu Sans", 9, "bold"), anchor="w",
            ).pack(side="left")
            tk.Label(
                name_row,
                text=role + (" · you" if is_me else ""),
                bg=ROLE_COLOURS.get(role, theme.TEXT_MUTED),
                fg=ROLE_TEXT_COLOURS.get(role, theme.BLACK),
                font=("DejaVu Sans", 7, "bold"), padx=7, pady=1,
            ).pack(side="left", padx=(7, 0))

            bits: List[str] = []
            if member.username:
                bits.append(f"@{member.username}")
            record = store.presence_for(member.user_id)
            if record is not None:
                bits.append(record.presence_label)
            elif member.joined_at:
                import time

                try:
                    bits.append("joined " + time.strftime("%d %b %Y", time.localtime(member.joined_at / 1000)))
                except Exception:
                    pass
            if member.tags:
                bits.append("  ".join("#" + t for t in member.tags[:3]))
            if bits:
                tk.Label(
                    identity, text="  ·  ".join(bits), bg=theme.SURFACE,
                    fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8), anchor="w",
                ).pack(fill="x")

            if can_manage and role != "Owner" and not is_me:
                HoverButton(
                    row, text="⋮", command=lambda m=member: self._open_member_menu(m),
                    variant="ghost", padx=8, pady=4, size=12,
                ).pack(side="right", padx=8)

    def _open_member_menu(self, member: GroupMember) -> None:
        menu = make_menu(self)
        if member.is_admin:
            menu.add_command(label="Remove admin", command=lambda: self._change_role(member, demote=True))
        else:
            menu.add_command(label="Make admin", command=lambda: self._change_role(member, demote=False))
        menu.add_separator()
        menu.add_command(label="Remove from group", command=lambda: self._remove_member(member))
        menu.add_separator()
        menu.add_command(label="Cancel")
        try:
            menu.tk_popup(self.winfo_pointerx(), self.winfo_pointery())
        finally:
            menu.grab_release()

    def _change_role(self, member: GroupMember, *, demote: bool) -> None:
        if self.my_role not in ("Owner", "Admin"):
            self.set_status("Only the owner and admins can manage members", "warn")
            return

        def work():
            if demote:
                return api.demote_member(self.group.group_id, member.user_id)
            return api.promote_member(self.group.group_id, member.user_id)

        def done(result: Any) -> None:
            ok, data = result
            if ok:
                self.set_status(
                    ("Removed admin from " if demote else "Made ") + member.label
                    + ("" if demote else " an admin"),
                    "ok",
                )
                self._load_members()
            else:
                self.set_status(_error(data, "Failed"), "error")

        self.app.run_async(work, self._guard(done))

    def _remove_member(self, member: GroupMember) -> None:
        if self.my_role not in ("Owner", "Admin"):
            self.set_status("Only the owner and admins can manage members", "warn")
            return
        if not confirm(self, "Remove member", f"Remove {member.label} from {self.group.name}?", danger=True):
            return

        def done(result: Any) -> None:
            ok, data = result
            if ok:
                self.members = [m for m in self.members if m.user_id != member.user_id]
                self.group.members = self.members
                self.group.member_count = max(0, (self.group.member_count or 1) - 1)
                self._refresh_header()
                self._fill_members()
                self.set_status(f"Removed {member.label}", "ok")
                self._load_members()
            else:
                self.set_status(_error(data, "Failed"), "error")

        self.app.run_async(
            lambda: api.remove_group_member(self.group.group_id, member.user_id),
            self._guard(done),
        )

    # ------------------------------------------------------------------
    # votes
    # ------------------------------------------------------------------
    def _build_votes(self) -> tk.Frame:
        page = self._page()
        body = page.body
        head = tk.Frame(body, bg=theme.PANEL)
        head.pack(fill="x")
        tk.Label(
            head, text="Open votes", bg=theme.PANEL, fg=theme.TEXT,
            font=("DejaVu Sans", 11, "bold"), anchor="w",
        ).pack(side="left")
        HoverButton(
            head, text="Refresh", command=self._load_votes, variant="secondary",
            padx=10, pady=4, size=8,
        ).pack(side="right")
        tk.Label(
            body,
            text="Group decisions pass when more than half of the members agree. "
                 "Every member, moderators included, can cast one vote.",
            bg=theme.PANEL, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8),
            anchor="w", justify="left", wraplength=600,
        ).pack(fill="x", pady=(2, 8))
        self.votes_list = tk.Frame(body, bg=theme.PANEL)
        self.votes_list.pack(fill="x")
        return page

    def _load_votes(self) -> None:
        def done(result: Any) -> None:
            for child in self.votes_list.winfo_children():
                child.destroy()
            ok, data = result
            if not ok:
                self.set_status(_error(data, "Could not load votes"), "error")
                return
            votes: List[Dict[str, Any]] = []
            if isinstance(data, dict):
                votes = [v for v in (data.get("votes") or []) if isinstance(v, dict)]
            elif isinstance(data, list):
                votes = [v for v in data if isinstance(v, dict)]
            if not votes:
                tk.Label(
                    self.votes_list, text="No open votes in this group.",
                    bg=theme.PANEL, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9),
                ).pack(anchor="w", pady=10)
                self.set_status("No open votes")
                return
            for vote in votes:
                self._vote_card(vote)
            self.set_status(f"{len(votes)} open vote{'s' if len(votes) != 1 else ''}")

        self.app.run_async(lambda: api.active_group_votes(self.group.group_id), self._guard(done))

    def _vote_card(self, vote: Dict[str, Any]) -> None:
        card = tk.Frame(
            self.votes_list, bg=theme.SURFACE,
            highlightbackground=theme.BORDER, highlightthickness=1,
        )
        card.pack(fill="x", pady=4)
        inner = tk.Frame(card, bg=theme.SURFACE)
        inner.pack(fill="x", padx=12, pady=10)

        vote_type = str(vote.get("voteType") or "DELETION").upper()
        title = "Vote: delete this group" if vote_type == "DELETION" else "Vote: clear group history"
        tk.Label(
            inner, text=title, bg=theme.SURFACE, fg=theme.PURPLE,
            font=("DejaVu Sans", 10, "bold"), anchor="w",
        ).pack(fill="x")

        percent = _as_int(vote.get("approvalPercentage"))
        threshold = _as_int(vote.get("approvalThreshold"), 50)
        approving = _as_int(vote.get("approvingVotes"))
        rejecting = _as_int(vote.get("rejectingVotes"))
        total = _as_int(vote.get("totalMembers"))
        tk.Label(
            inner,
            text=f"by @{vote.get('initiatorUsername') or 'unknown'}   "
                 f"{approving} for / {rejecting} against of {total} members   "
                 f"{threshold}% needed to pass",
            bg=theme.SURFACE, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8),
            anchor="w", justify="left", wraplength=560,
        ).pack(fill="x", pady=(3, 6))

        bar = tk.Canvas(inner, height=18, bg=theme.SURFACE, highlightthickness=0, bd=0)
        bar.pack(fill="x", pady=(0, 6))

        def paint(_event=None, canvas=bar, pct=percent, thresh=threshold) -> None:
            canvas.delete("all")
            width = max(1, canvas.winfo_width())
            canvas.create_rectangle(0, 4, width, 14, fill=theme.BACKGROUND, outline="")
            filled = int(width * max(0, min(100, pct)) / 100)
            canvas.create_rectangle(0, 4, filled, 14, fill=theme.PURPLE, outline="")
            mark = int(width * max(0, min(100, thresh)) / 100)
            canvas.create_line(mark, 1, mark, 17, fill=theme.WARNING, width=2)
            canvas.create_text(6, 9, text=f"{pct}% of the {thresh}% threshold", anchor="w", fill=theme.WHITE, font=("DejaVu Sans", 7, "bold"))

        bar.bind("<Configure>", paint)

        if vote.get("hasUserVoted"):
            tk.Label(
                inner, text="You have already voted", bg=theme.SURFACE,
                fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8), anchor="w",
            ).pack(fill="x")
            return

        buttons = tk.Frame(inner, bg=theme.SURFACE)
        buttons.pack(fill="x", pady=(4, 0))
        HoverButton(
            buttons, text="Approve", command=lambda v=vote: self._cast_vote(v, True),
            variant="success", padx=12, pady=4, size=8,
        ).pack(side="left")
        HoverButton(
            buttons, text="Reject", command=lambda v=vote: self._cast_vote(v, False),
            variant="danger", padx=12, pady=4, size=8,
        ).pack(side="left", padx=(6, 0))

    def _cast_vote(self, vote: Dict[str, Any], approve: bool) -> None:
        vote_id = str(vote.get("voteId") or vote.get("_id") or vote.get("id") or "")
        if not vote_id:
            return
        vote_type = str(vote.get("voteType") or "DELETION").upper()

        def work():
            if vote_type == "CLEAR_HISTORY":
                return api.cast_clear_history_vote(self.group.group_id, vote_id, approve)
            return api.cast_group_vote(self.group.group_id, vote_id, approve)

        def done(result: Any) -> None:
            ok, data = result
            if ok:
                self.set_status("Vote recorded", "ok")
                self._load_votes()
            else:
                self.set_status(_error(data, "Vote failed"), "error")

        self.app.run_async(work, self._guard(done))
