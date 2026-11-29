"""Friends section: user search, your friend list, and pending requests."""

from __future__ import annotations

import tkinter as tk
from typing import Dict, List, Optional, Set

from ..api import api
from ..models import FriendRequest, User
from ..state import store
from . import theme
from .widgets import (
    Avatar,
    ElidedLabel,
    EntryField,
    HoverButton,
    ScrollFrame,
    confirm,
    show_error,
    toast,
)


class UserRow(tk.Frame):
    """One person in a search result or friend list."""

    def __init__(
        self,
        master,
        user: User,
        *,
        action: str = "",
        on_action: Optional[callable] = None,
        on_open: Optional[callable] = None,
        secondary_action: str = "",
        on_secondary_action: Optional[callable] = None,
    ) -> None:
        super().__init__(
            master,
            bg=theme.SURFACE,
            highlightbackground=theme.BORDER,
            highlightthickness=1,
        )
        self.user = user
        self.action = action
        self.on_action = on_action
        self.on_open = on_open
        self.secondary_action = secondary_action
        self.on_secondary_action = on_secondary_action
        self._build()

    def _build(self) -> None:
        row = tk.Frame(self, bg=theme.SURFACE)
        row.pack(fill="x", padx=12, pady=9)
        online = store.is_online(self.user.user_id) or self.user.is_online
        avatar = Avatar(
            row,
            name=self.user.label,
            url=store.avatar_for(self.user.user_id) or self.user.avatar,
            size=40,
            online=online,
            bg=theme.SURFACE,
        )
        avatar.pack(side="left", padx=(0, 10))

        info = tk.Frame(row, bg=theme.SURFACE)
        info.pack(side="left", fill="x", expand=True)
        name = ElidedLabel(
            info, text=self.user.label, bg=theme.SURFACE, fg=theme.TEXT,
            font=("DejaVu Sans", 10, "bold"), anchor="w",
            cursor="hand2" if self.on_open else "",
        )
        name.pack(fill="x")
        if self.on_open:
            name.bind("<Button-1>", lambda _e: self.on_open(self.user))

        meta_bits: List[str] = []
        if self.user.username and self.user.username != self.user.label:
            meta_bits.append(f"@{self.user.username}")
        if store.presence_label(self.user.user_id):
            meta_bits.append(store.presence_label(self.user.user_id))
        if self.user.bio:
            meta_bits.append(self.user.bio)
        if meta_bits:
            ElidedLabel(
                info, text="  ·  ".join(meta_bits), bg=theme.SURFACE,
                fg=theme.TEXT_MUTED, font=("DejaVu Sans", 8), anchor="w",
            ).pack(fill="x")

        if self.action and self.on_action is not None:
            HoverButton(
                row,
                text=self.action,
                command=lambda: self.on_action(self.user),
                variant="primary",
                padx=12,
                pady=5,
                size=8,
                bold=True,
            ).pack(side="right", padx=(8, 0))
        if self.secondary_action and self.on_secondary_action is not None:
            HoverButton(
                row,
                text=self.secondary_action,
                command=lambda: self.on_secondary_action(self.user),
                variant="ghost",
                padx=10,
                pady=5,
                size=8,
            ).pack(side="right", padx=(2, 0))


class RequestRow(tk.Frame):
    """One incoming or outgoing friend request."""

    def __init__(
        self,
        master,
        request: FriendRequest,
        direction: str,
        on_accept: Optional[callable] = None,
        on_decline: Optional[callable] = None,
    ) -> None:
        super().__init__(
            master,
            bg=theme.SURFACE,
            highlightbackground=theme.BORDER,
            highlightthickness=1,
        )
        self.request = request
        self.direction = direction
        row = tk.Frame(self, bg=theme.SURFACE)
        row.pack(fill="x", padx=12, pady=9)
        Avatar(
            row, name=request.author, url=request.sender_avatar, size=40, bg=theme.SURFACE
        ).pack(side="left", padx=(0, 10))

        info = tk.Frame(row, bg=theme.SURFACE)
        info.pack(side="left", fill="x", expand=True)
        ElidedLabel(
            info, text=request.author, bg=theme.SURFACE, fg=theme.TEXT,
            font=("DejaVu Sans", 10, "bold"), anchor="w",
        ).pack(fill="x")
        detail = f"@{request.sender_username}" if request.sender_username else "wants to be friends"
        if direction == "outgoing":
            detail = "Request sent" + (f" · @{request.sender_username}" if request.sender_username else "")
        ElidedLabel(
            info, text=detail, bg=theme.SURFACE, fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 8), anchor="w",
        ).pack(fill="x")

        if direction == "incoming":
            HoverButton(
                row, text="Decline", command=lambda: on_decline and on_decline(request),
                variant="ghost", padx=10, pady=4, size=8,
            ).pack(side="right", padx=(2, 0))
            HoverButton(
                row, text="Accept", command=lambda: on_accept and on_accept(request),
                variant="success", padx=12, pady=4, size=8, bold=True,
            ).pack(side="right", padx=2)
        else:
            HoverButton(
                row, text="Cancel", command=lambda: on_decline and on_decline(request),
                variant="ghost", padx=10, pady=4, size=8,
            ).pack(side="right")


class FriendsView(tk.Frame):
    def __init__(self, master, shell) -> None:
        super().__init__(master, bg=theme.BACKGROUND)
        self.shell = shell
        self.app = shell.app
        self._tab = "find"
        self._friends: List[User] = []
        self._results: List[User] = []
        self._incoming: List[FriendRequest] = []
        self._outgoing: List[FriendRequest] = []
        self._friend_ids: Set[str] = set()
        self._incoming_ids: Set[str] = set()
        self._outgoing_ids: Set[str] = set()
        self._find_key = None
        self._requests_key = None
        self._build()

    # ------------------------------------------------------------------
    # layout
    # ------------------------------------------------------------------
    def _build(self) -> None:
        self.grid_rowconfigure(1, weight=1)
        self.grid_columnconfigure(0, weight=1)

        header = tk.Frame(self, bg=theme.BACKGROUND)
        header.grid(row=0, column=0, sticky="ew", padx=24, pady=(20, 8))
        tk.Label(
            header, text="Friends", bg=theme.BACKGROUND, fg=theme.TEXT,
            font=("DejaVu Sans", 19, "bold"), anchor="w",
        ).pack(side="left")
        HoverButton(
            header, text="Refresh", command=self.refresh, variant="secondary",
            padx=12, pady=5, size=8,
        ).pack(side="right")

        self.tabbar = tk.Frame(self, bg=theme.BACKGROUND)
        self.tabbar.grid(row=0, column=0, sticky="w", padx=24, pady=(58, 0))
        self.tab_buttons: Dict[str, HoverButton] = {}
        for key, label in (("find", "Find people"), ("requests", "Requests")):
            button = HoverButton(
                self.tabbar, text=label, command=lambda k=key: self.select_tab(k),
                variant="nav", padx=14, pady=6, size=9, bold=True,
            )
            button.pack(side="left", padx=(0, 6))
            self.tab_buttons[key] = button

        self.stack = tk.Frame(self, bg=theme.BACKGROUND)
        self.stack.grid(row=1, column=0, sticky="nsew", padx=18, pady=(4, 16))
        self.stack.grid_rowconfigure(0, weight=1)
        self.stack.grid_columnconfigure(0, weight=1)

        self.find_page = self._build_find()
        self.requests_page = self._build_requests()
        for page in (self.find_page, self.requests_page):
            page.grid(row=0, column=0, sticky="nsew")

        self.select_tab("find")

    def _build_find(self) -> tk.Frame:
        page = tk.Frame(self.stack, bg=theme.BACKGROUND)
        page.grid_rowconfigure(2, weight=1)
        page.grid_columnconfigure(0, weight=1)

        search = tk.Frame(page, bg=theme.BACKGROUND)
        search.grid(row=0, column=0, sticky="ew", padx=6, pady=(6, 4))
        search.grid_columnconfigure(0, weight=1)
        self.search_field = EntryField(
            search, value="", hint="Search by username or display name", bg=theme.BACKGROUND, width=40
        )
        self.search_field.grid(row=0, column=0, sticky="ew")
        self.search_field.entry.bind("<Return>", lambda _e: self.search())
        self.search_button = HoverButton(
            search, text="Search", command=self.search, variant="primary",
            padx=16, pady=7, size=9, bold=True,
        )
        self.search_button.grid(row=0, column=1, sticky="s", padx=(8, 0))

        self.find_hint = tk.Label(
            page, text="", bg=theme.BACKGROUND, fg=theme.TEXT_MUTED,
            font=("DejaVu Sans", 9), anchor="w", justify="left",
        )
        self.find_hint.grid(row=1, column=0, sticky="ew", padx=6, pady=(2, 4))

        self.find_list = ScrollFrame(page, bg=theme.BACKGROUND)
        self.find_list.grid(row=2, column=0, sticky="nsew")
        return page

    def _build_requests(self) -> tk.Frame:
        page = tk.Frame(self.stack, bg=theme.BACKGROUND)
        page.grid_rowconfigure(0, weight=1)
        page.grid_columnconfigure(0, weight=1)
        self.requests_list = ScrollFrame(page, bg=theme.BACKGROUND)
        self.requests_list.grid(row=0, column=0, sticky="nsew")
        return page

    def select_tab(self, key: str) -> None:
        self._tab = key
        for name, button in self.tab_buttons.items():
            button.set_selected(name == key)
        if key == "find":
            self.find_page.grid()
            self.requests_page.grid_remove()
            self._fill_find()
        else:
            self.requests_page.grid()
            self.find_page.grid_remove()
            self._fill_requests()

    # ------------------------------------------------------------------
    # data
    # ------------------------------------------------------------------
    def refresh(self) -> None:
        # Show the cached lists first, then reconcile with the server.
        self._apply_lists(store.friends, store.incoming_requests, store.outgoing_requests)

        def work():
            friends = store.load_friends()
            store.load_requests()
            return friends, store.incoming_requests, store.outgoing_requests

        def done(result) -> None:
            friends, incoming, outgoing = result
            self._apply_lists(friends, incoming, outgoing)

        self.app.run_async(work, done, lambda exc: self.find_hint.configure(text=f"Could not load friends: {exc}"))

    def _apply_lists(self, friends, incoming, outgoing) -> None:
        self._friends = list(friends or [])
        self._incoming = list(incoming or [])
        self._outgoing = list(outgoing or [])
        self._friend_ids = {u.user_id for u in self._friends if u.user_id}
        self._incoming_ids = {r.sender_id for r in self._incoming if r.sender_id}
        self._outgoing_ids = {r.sender_id for r in self._outgoing if r.sender_id}
        self._update_tab_labels()
        if self._tab == "find":
            self._fill_find()
        else:
            self._fill_requests()

    def _update_tab_labels(self) -> None:
        pending = len(self._incoming)
        label = "Requests" + (f"  ·  {pending}" if pending else "")
        self.tab_buttons["requests"].configure(text=label)

    def _fill_find(self) -> None:
        query = self.search_field.get().strip()
        key = (
            query,
            tuple(
                (u.user_id, u.label, u.username or "", u.avatar or "",
                 store.is_online(u.user_id) or u.is_online)
                for u in self._results
            ),
            tuple(
                (u.user_id, u.label, u.username or "", u.avatar or "",
                 store.is_online(u.user_id) or u.is_online)
                for u in self._friends
            ),
            tuple(sorted(self._friend_ids)),
            tuple(sorted(self._incoming_ids)),
            tuple(sorted(self._outgoing_ids)),
        )
        if key == self._find_key:
            return
        self._find_key = key
        self.find_list.clear()
        body = self.find_list.body

        if query and self._results:
            tk.Label(
                body, text="SEARCH RESULTS", bg=theme.BACKGROUND, fg=theme.TEXT_FAINT,
                font=("DejaVu Sans", 8, "bold"), anchor="w",
            ).pack(fill="x", padx=6, pady=(6, 4))
            for user in self._results:
                if user.user_id == store.user.user_id:
                    continue
                self._user_row(body, user)
            tk.Frame(body, bg=theme.BORDER, height=1).pack(fill="x", padx=6, pady=10)

        tk.Label(
            body, text=f"YOUR FRIENDS · {len(self._friends)}", bg=theme.BACKGROUND,
            fg=theme.TEXT_FAINT, font=("DejaVu Sans", 8, "bold"), anchor="w",
        ).pack(fill="x", padx=6, pady=(6, 4))
        if not self._friends:
            tk.Label(
                body,
                text="No friends yet.\nSearch for someone above and send them a friend request.",
                bg=theme.BACKGROUND, fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9), justify="left",
            ).pack(anchor="w", padx=8, pady=10)
            return
        for user in self._friends:
            self._user_row(body, user, friend=True)

    def _user_row(self, master, user: User, friend: bool = False) -> None:
        is_friend = friend or user.user_id in self._friend_ids
        if is_friend:
            action = "Message"
            handler = self._open_chat
            secondary = "Remove"
            secondary_handler = self._remove
        elif user.user_id in self._incoming_ids:
            action = "Respond"
            handler = lambda _u: self.select_tab("requests")
            secondary = ""
            secondary_handler = None
        elif user.user_id in self._outgoing_ids:
            action = "Requested"
            handler = None
            secondary = ""
            secondary_handler = None
        else:
            action = "Add friend"
            handler = self._send_request
            secondary = ""
            secondary_handler = None

        row = UserRow(
            master,
            user,
            action=action,
            on_action=handler,
            on_open=self._open_chat if is_friend else None,
            secondary_action=secondary,
            on_secondary_action=secondary_handler,
        )
        row.pack(fill="x", padx=6, pady=3)

    def _fill_requests(self) -> None:
        key = (
            tuple(
                (r.request_id, r.sender_id, r.author, r.sender_username or "",
                 r.sender_avatar or "", r.direction)
                for r in self._incoming
            ),
            tuple(
                (r.request_id, r.sender_id, r.author, r.sender_username or "",
                 r.sender_avatar or "", r.direction)
                for r in self._outgoing
            ),
        )
        if key == self._requests_key:
            return
        self._requests_key = key
        self.requests_list.clear()
        body = self.requests_list.body

        tk.Label(
            body, text=f"INCOMING · {len(self._incoming)}", bg=theme.BACKGROUND,
            fg=theme.TEXT_FAINT, font=("DejaVu Sans", 8, "bold"), anchor="w",
        ).pack(fill="x", padx=6, pady=(6, 4))
        if not self._incoming:
            tk.Label(
                body, text="No incoming requests.", bg=theme.BACKGROUND,
                fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9),
            ).pack(anchor="w", padx=8, pady=6)
        for request in self._incoming:
            RequestRow(
                body, request, "incoming",
                on_accept=self._accept,
                on_decline=self._decline,
            ).pack(fill="x", padx=6, pady=3)

        tk.Frame(body, bg=theme.BORDER, height=1).pack(fill="x", padx=6, pady=12)

        tk.Label(
            body, text=f"OUTGOING · {len(self._outgoing)}", bg=theme.BACKGROUND,
            fg=theme.TEXT_FAINT, font=("DejaVu Sans", 8, "bold"), anchor="w",
        ).pack(fill="x", padx=6, pady=(6, 4))
        if not self._outgoing:
            tk.Label(
                body, text="No outgoing requests.", bg=theme.BACKGROUND,
                fg=theme.TEXT_MUTED, font=("DejaVu Sans", 9),
            ).pack(anchor="w", padx=8, pady=6)
        for request in self._outgoing:
            RequestRow(
                body, request, "outgoing",
                on_decline=self._cancel,
            ).pack(fill="x", padx=6, pady=3)

    # ------------------------------------------------------------------
    # actions
    # ------------------------------------------------------------------
    def search(self) -> None:
        query = self.search_field.get().strip()
        if not query:
            self._results = []
            self.find_hint.configure(text="")
            self._fill_find()
            return
        self.find_hint.configure(text=f"Searching for “{query}”…")
        self.search_button.configure(state="disabled", text="Searching…")

        def done(users) -> None:
            self.search_button.configure(state="normal", text="Search")
            self._results = list(users or [])
            if not self._results:
                self.find_hint.configure(text=f"No users matched “{query}”.")
            else:
                self.find_hint.configure(text=f"{len(self._results)} result(s) for “{query}”.")
            self._fill_find()

        self.app.run_async(
            lambda: api.search_users(query),
            done,
            lambda exc: (
                self.search_button.configure(state="normal", text="Search"),
                self.find_hint.configure(text=f"Search failed: {exc}"),
            ),
        )

    def _send_request(self, user: User) -> None:
        handle = user.username or user.label
        if not handle:
            return

        def done(result) -> None:
            ok, data = result
            if not ok:
                show_error(self, "Friend request", str(data.get("error") if isinstance(data, dict) else data))
                return
            toast(self, f"Friend request sent to {user.label}.", "ok")
            self.refresh()

        self.app.run_async(lambda: api.send_friend_request(handle), done)

    def _accept(self, request: FriendRequest) -> None:
        if not request.sender_id:
            return

        def done(result) -> None:
            ok, data = result
            if not ok:
                show_error(self, "Accept request", str(data.get("error") if isinstance(data, dict) else data))
                return
            toast(self, f"You are now friends with {request.author}.", "ok")
            self.refresh()

        self.app.run_async(lambda: api.accept_friend_request(request.sender_id), done)

    def _decline(self, request: FriendRequest) -> None:
        def done(result) -> None:
            ok, data = result
            if not ok:
                show_error(self, "Decline request", str(data.get("error") if isinstance(data, dict) else data))
                return
            toast(self, "Request declined.", "warn")
            self.refresh()

        self.app.run_async(
            lambda: api.reject_friend_request(request.request_id, request.sender_id), done
        )

    def _cancel(self, request: FriendRequest) -> None:
        if not request.request_id:
            return

        def done(result) -> None:
            ok, data = result
            if not ok:
                show_error(self, "Cancel request", str(data.get("error") if isinstance(data, dict) else data))
                return
            toast(self, "Request withdrawn.", "warn")
            self.refresh()

        self.app.run_async(lambda: api.cancel_friend_request(request.request_id), done)

    def _remove(self, user: User) -> None:
        if not user.user_id:
            return
        if not confirm(
            self,
            "Remove friend",
            f"Remove {user.label} from your friends? You will no longer be able to chat with them.",
            danger=True,
        ):
            return

        def done(result) -> None:
            ok, data = result
            error = str(
                data.get("error") if isinstance(data, dict) else (data or "")
            )
            if not ok and "not found" not in error.lower():
                show_error(self, "Remove friend", error or "Could not remove this friend.")
                return
            store.remove_friend_locally(user.user_id)
            self._apply_lists(
                [u for u in store.friends if u.user_id != user.user_id],
                store.incoming_requests,
                store.outgoing_requests,
            )
            toast(self, f"{user.label} removed from friends.", "warn")
            self.refresh()
            chats = self.shell.views.get("chats") if hasattr(self.shell, "views") else None
            if chats is not None and hasattr(chats, "close_nonfriend_conversation"):
                chats.close_nonfriend_conversation()

        self.app.run_async(lambda: api.remove_friend(user.user_id), done)

    def _open_chat(self, user: User) -> None:
        self.shell.open_private_chat(user)

    # ------------------------------------------------------------------
    def on_presence(self, _user_id: str) -> None:
        if self._tab == "find":
            self._fill_find()
