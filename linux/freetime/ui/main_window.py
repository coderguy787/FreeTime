"""The signed-in shell: navigation rail plus the five sections."""

from __future__ import annotations

import os
import time
from typing import Any, Dict

import tkinter as tk
from PIL import Image, ImageTk

from .. import config
from .. import media_files
from .. import media_markers
from .. import notification_text
from .. import local_db
from .. import offline
from .. import socket_client as sc
from ..api import api
from ..logging_setup import get_logger
from ..models import CALL_ENDED, CALL_REJECTED, CallSession, Message
from ..state import store
from . import theme
from .images import logo_thumb
from .widgets import Avatar, HoverButton, confirm, show_error, toast

log = get_logger("ui.main_window")

ASSETS = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))), "assets")
LOGO_PATH = os.path.join(ASSETS, "freetime_logo.png")

NAV = (
    ("chats", "Chats", "💬"),
    ("groups", "Groups", "👥"),
    ("friends", "Friends", "➕"),
    ("calls", "Calls", "📞"),
    ("settings", "Settings", "⚙"),
)


class MainWindow(tk.Frame):
    def __init__(self, app, on_logout) -> None:
        # Child of the app's container, not of the root: the shell is swapped
        # in with ``place``, and a mismatched parent made the first layout pass
        # collapse the whole shell into the top-left corner.
        super().__init__(app.container, bg=theme.BACKGROUND)
        self.app = app
        self.on_logout = on_logout
        self.views: Dict[str, tk.Frame] = {}
        self.current = ""
        self._unsubscribers = []
        self._last_refresh: Dict[str, float] = {}
        # Open call windows keyed by call id, so socket events (answer, ICE,
        # remote hangup) reach the dialog that owns the media session.
        self._call_dialogs: Dict[str, Any] = {}
        # Switching back to a section within this window reuses the cached
        # rows instead of tearing the list down and rebuilding it. Socket
        # events keep the data live in between; the Refresh buttons and this
        # TTL cover anything that changed elsewhere.
        self._refresh_ttl = 15.0
        self._logo = None
        self._build()
        # Let the shell and first section paint before touching the socket:
        # reading the token can hit the keyring, and constructing the
        # Socket.IO client is wasted work if the window is still laying out.
        self.after_idle(self._connect_socket)
        self.show("chats")
        self._load_profile_async()

    # ------------------------------------------------------------------
    def _build(self) -> None:
        self.grid_rowconfigure(0, weight=1)
        self.grid_columnconfigure(1, weight=1)

        rail = tk.Frame(self, bg=theme.PANEL, width=224)
        rail.grid(row=0, column=0, sticky="nsew")
        rail.grid_propagate(False)
        rail.grid_rowconfigure(2, weight=1)

        brand = tk.Frame(rail, bg=theme.PANEL)
        brand.grid(row=0, column=0, sticky="ew", padx=18, pady=(20, 12))
        try:
            image = logo_thumb(LOGO_PATH, 34)
            self._logo = ImageTk.PhotoImage(image, master=self)
            tk.Label(brand, image=self._logo, bg=theme.PANEL).pack(side="left")
        except Exception:
            pass
        tk.Label(brand, text="FreeTime", bg=theme.PANEL, fg=theme.WHITE, font=("DejaVu Sans", 16, "bold")).pack(
            side="left", padx=(10, 0)
        )

        nav = tk.Frame(rail, bg=theme.PANEL)
        nav.grid(row=1, column=0, sticky="ew", padx=10)
        self.nav_buttons: Dict[str, HoverButton] = {}
        for key, label, icon in NAV:
            button = HoverButton(
                nav,
                text=f"  {icon}   {label}",
                command=lambda k=key: self.show(k),
                variant="nav",
                anchor="w",
                padx=14,
                pady=10,
                size=10,
                bold=True,
            )
            button.pack(fill="x", pady=2)
            self.nav_buttons[key] = button

        # spacer row
        tk.Frame(rail, bg=theme.PANEL).grid(row=2, column=0, sticky="nsew")

        profile = tk.Frame(rail, bg=theme.PANEL)
        profile.grid(row=3, column=0, sticky="ew", padx=12, pady=(8, 14))
        self.me_avatar = Avatar(profile, name=store.user.display_name or store.user.username, size=40, bg=theme.PANEL)
        self.me_avatar.pack(side="left")
        info = tk.Frame(profile, bg=theme.PANEL)
        info.pack(side="left", fill="x", expand=True, padx=(10, 0))
        self.me_name = tk.Label(
            info,
            text=store.user.display_name or store.user.username or "You",
            bg=theme.PANEL,
            fg=theme.TEXT,
            font=("DejaVu Sans", 10, "bold"),
            anchor="w",
        )
        self.me_name.pack(fill="x")
        self.me_status = tk.Label(
            info,
            text="online" if store.connected and not offline.offline.is_down() else "offline",
            bg=theme.PANEL,
            fg=theme.SUCCESS if store.connected and not offline.offline.is_down() else theme.TEXT_MUTED,
            font=("DejaVu Sans", 8),
            anchor="w",
        )
        self.me_status.pack(fill="x")
        HoverButton(profile, text="⏻", command=self._logout, variant="ghost", padx=6, pady=4).pack(side="right")

        self.content = tk.Frame(self, bg=theme.BACKGROUND)
        self.content.grid(row=0, column=1, sticky="nsew")
        # The content pane is sized by this shell's weighted grid cell, not by
        # whatever section happens to be inside it. Leaving propagation on let
        # a freshly created section shrink the pane back to its requested size
        # (e.g. 331x1) until the window was resized, which is what made a newly
        # opened section look squashed into the corner.
        self.content.grid_propagate(False)
        self.content.grid_rowconfigure(0, weight=1)
        self.content.grid_columnconfigure(0, weight=1)

        self._refresh_me()

    def _refresh_me(self) -> None:
        user = store.user
        self.me_avatar.set(user.display_name or user.username, user.avatar, None)
        self.me_name.configure(text=user.display_name or user.username or "You")
        online = store.connected and not offline.offline.is_down()
        self.me_status.configure(
            text="online" if online else "offline",
            fg=theme.SUCCESS if online else theme.TEXT_MUTED,
        )

    def _load_profile_async(self) -> None:
        """Fetch the signed-in profile without delaying the first paint."""

        def work():
            # refresh_profile() now folds the same response into the local
            # profile cache, so a second /public-profile GET is unnecessary.
            try:
                store.refresh_profile()
            except Exception:
                pass

        self.app.run_async(work, lambda _result: self._safe(self._refresh_me, None))

    # ------------------------------------------------------------------
    def show(self, name: str) -> None:
        if name not in self.nav_buttons:
            return
        for key, button in self.nav_buttons.items():
            button.set_selected(key == name)
        if self.current and self.current in self.views:
            self.views[self.current].grid_remove()
        view = self.views.get(name)
        is_new = view is None
        if is_new:
            view = self._create_view(name)
            if view is None:
                return
            self.views[name] = view
            view.grid(row=0, column=0, sticky="nsew")
            # Build the widgets now, but let Tk finish mapping them before
            # running the first data load. Doing it in the constructor held
            # up the section switch itself; doing it here after idle keeps
            # the navigation responsive and still fills the list immediately
            # afterwards.
            if hasattr(view, "refresh"):
                self._last_refresh[name] = time.monotonic()
                self.after_idle(lambda v=view: self._first_refresh(v))
        else:
            view.grid()
        # Sections fill the content pane; they must not resize the pane back to
        # their own requested size when their children change. Without this a
        # freshly built section could stay at its natural size (e.g. 331x1)
        # inside an otherwise full-size window.
        view.grid_propagate(False)
        self.current = name
        if not is_new and hasattr(view, "refresh"):
            now = time.monotonic()
            if now - self._last_refresh.get(name, 0.0) >= self._refresh_ttl:
                self._last_refresh[name] = now
                try:
                    view.refresh()
                except Exception as exc:
                    show_error(self, "FreeTime", f"Could not load this section: {exc}")

    def _first_refresh(self, view) -> None:
        """Run a newly created section's first load once it is on screen."""

        if not hasattr(view, "refresh"):
            return
        try:
            view.refresh()
        except Exception:
            # A failed first load must not surface as a modal on top of the
            # section the user just opened; the view's own error handling
            # already shows the problem inline.
            log.exception("first refresh failed for %s", type(view).__name__)

    def _create_view(self, name: str):
        # Sections live *inside* ``self.content`` (column 1, next to the nav
        # rail), not directly in the shell. Parenting them to the shell and
        # gridding them at (0, 0) put every section in the rail's grid cell,
        # so the right-hand pane collapsed to its natural size and the whole
        # section appeared squashed over the navigation rail.
        if name == "chats":
            from .chats import ChatsView

            return ChatsView(self.content, self)
        if name == "groups":
            from .groups import GroupsView

            return GroupsView(self.content, self)
        if name == "friends":
            from .friends import FriendsView

            return FriendsView(self.content, self)
        if name == "calls":
            from .calls import CallsView

            return CallsView(self.content, self)
        if name == "settings":
            from .settings import SettingsView

            return SettingsView(self.content, self)
        return None

    # -- cross-section navigation -----------------------------------------
    def open_private_chat(self, user) -> None:
        self.show("chats")
        view = self.views.get("chats")
        if view is not None:
            view.open_conversation(user)

    def open_group(self, group) -> None:
        if offline.offline.is_down():
            toast(self, "Group chats and rooms are unavailable while servers are offline", "warn")
            return
        self.show("groups")
        view = self.views.get("groups")
        if view is not None:
            view.open_group(group)

    # ------------------------------------------------------------------
    def _connect_socket(self) -> None:
        handlers = {
            sc.EV_CONNECTED: self._on_connected,
            sc.EV_DISCONNECTED: self._on_disconnected,
            sc.EV_ERROR: self._on_socket_error,
            sc.EV_MESSAGE: self._on_new_message,
            sc.EV_GROUP_MESSAGE: self._on_group_message,
            sc.EV_TYPING: self._on_typing,
            sc.EV_MESSAGE_DELETED: self._on_message_deleted,
            sc.EV_GROUP_MESSAGE_DELETED: self._on_group_message_deleted,
            sc.EV_CHAT_CLEARED: self._on_history_cleared,
            sc.EV_REACTION: self._on_reaction,
            sc.EV_MESSAGE_READ: self._on_message_read,
            sc.EV_CONVERSATION_READ: self._on_conversation_read,
            sc.EV_MESSAGE_PINNED: self._on_message_pinned,
            sc.EV_MESSAGE_UNPINNED: self._on_message_unpinned,
            sc.EV_REACTION_REMOVED: self._on_reaction,
            sc.EV_GROUP_REACTION: self._on_reaction,
            sc.EV_GROUP_REACTION_REMOVED: self._on_reaction,
            sc.EV_CALL_INCOMING: self._on_call_incoming,
            sc.EV_CALL_ANSWERED: self._on_call_answered,
            sc.EV_CALL_ICE: self._on_call_ice,
            sc.EV_CALL_ENDED: self._on_call_ended,
            sc.EV_CALL_REJECTED: self._on_call_ended,
            sc.EV_FRIEND_REQUEST: self._on_friend_request,
            sc.EV_FRIEND_ADDED: self._on_friend_added,
            sc.EV_FRIEND_REMOVED: self._on_friend_removed,
            sc.EV_GROUP_MEMBER: self._on_group_changed,
            sc.EV_GROUP_UPDATED: self._on_group_changed,
            sc.EV_GROUP_PICTURE: self._on_group_changed,
            sc.EV_GROUP_VOTE: self._on_group_changed,
            sc.EV_GROUP_DELETED: self._on_group_deleted,
            sc.EV_GROUP_INVITE: self._on_group_invite,
            sc.EV_MEDIA_REQUEST: self._on_media_request,
            sc.EV_MEDIA_APPROVED: self._on_media_approved,
            sc.EV_MEDIA_DENIED: self._on_media_denied,
            sc.EV_SESSION_TERMINATED: self._on_session_terminated,
            sc.EV_PRESENCE: self._on_presence,
            sc.EV_PROFILE_UPDATED: self._on_profile_updated,
        }
        for event, handler in handlers.items():
            self._unsubscribers.append(
                sc.bus.on(event, lambda data, _h=handler: self.app.after(0, lambda: self._safe(_h, data)))
            )
        try:
            sc.socket_client.connect(store.user.user_id, config.get_token())
        except Exception:
            pass
        self.app.after(4000, self._keepalive)

    def _safe(self, handler, data) -> None:
        try:
            if self.winfo_exists():
                handler(data)
        except Exception:
            pass

    def _keepalive(self) -> None:
        if not self.winfo_exists():
            return
        if store.connected:
            sc.socket_client.keepalive()
        self.app.after(25000, self._keepalive)

    @staticmethod
    def _payload(data: Any) -> dict:
        if isinstance(data, dict):
            inner = data.get("data")
            return inner if isinstance(inner, dict) else data
        if isinstance(data, tuple) and len(data) == 2:
            return MainWindow._payload(data[1])
        return {}

    @staticmethod
    def _event_name(data: Any) -> str:
        if isinstance(data, dict):
            return str(data.get("event") or "")
        if isinstance(data, tuple) and len(data) == 2:
            return MainWindow._event_name(data[1])
        return ""

    # -- events ------------------------------------------------------------
    def _on_connected(self, _data=None) -> None:
        store.connected = True
        offline.offline.mark_up()
        self._refresh_me()
        # Refresh groups in the background so their Socket.IO rooms are joined
        # even when the user never opens the Groups section.
        try:
            self.app.run_async(store.load_groups)
        except Exception:
            pass

    def _on_disconnected(self, _data=None) -> None:
        store.connected = False
        offline.offline.note_failure()
        self._refresh_me()

    def _on_socket_error(self, _data=None) -> None:
        offline.offline.note_failure()

    def _on_new_message(self, data: Any) -> None:
        payload = self._payload(data)
        message = Message.from_dict(payload, store.user.user_id)
        if not message.message_id or store.is_duplicate(message.message_id):
            return
        peer_id = message.sender_id
        if peer_id == store.user.user_id:
            peer_id = message.recipient_id
        if not peer_id or peer_id == store.user.user_id:
            return
        media_markers.hydrate(message)
        if not store.is_friend(peer_id) and not message.sender_is_admin:
            # Private chat is friends-only. Admin announcements are the one
            # system-originated exception and carry senderRole ADMIN.
            return
        store.append_private_message(peer_id, message)
        try:
            local_db_save(peer_id, message)
        except Exception:
            pass
        view = self.views.get("chats")
        if view is not None and hasattr(view, "on_message_incoming"):
            view.on_message_incoming(peer_id, message)
        if not self.current == "chats" or getattr(view, "active_peer", "") != peer_id:
            sender_user = store.resolve_peer(
                peer_id,
                User(
                    user_id=peer_id,
                    display_name=message.sender_display_name,
                    username=message.sender_username,
                    avatar=message.sender_avatar,
                ),
            )
            sender = sender_user.label
            toast(self, f"{sender} {notification_text.notification_preview(message)}", "info")

    def _on_group_message(self, data: Any) -> None:
        payload = self._payload(data)
        message = Message.from_dict(payload, store.user.user_id)
        message.is_group = True
        group_id = message.group_id or message.recipient_id or str(payload.get("groupId") or "")
        if not message.message_id or not group_id or store.is_duplicate(message.message_id):
            return
        media_markers.hydrate(message)
        store.append_group_message(group_id, message)
        try:
            local_db_save(group_id, message)
        except Exception:
            pass
        view = self.views.get("groups")
        if view is not None and hasattr(view, "on_message_incoming"):
            view.on_message_incoming(group_id, message)
        if self.current != "groups" or getattr(view, "active_group", "") != group_id:
            sender = message.sender_display_name or message.sender_username or "Someone"
            group = store.find_group(group_id)
            group_name = group.name if group is not None else "group"
            toast(
                self,
                f"{sender} {notification_text.notification_preview(message)} in {group_name}",
                "info",
            )

    def _on_message_deleted(self, data: Any) -> None:
        payload = self._payload(data)
        message_id = str(payload.get("messageId") or payload.get("id") or payload.get("_id") or "")
        if message_id:
            store.remove_private_message(message_id)
            self._refresh_open_conversation()

    def _on_group_message_deleted(self, data: Any) -> None:
        payload = self._payload(data)
        message_id = str(payload.get("messageId") or payload.get("id") or payload.get("_id") or "")
        group_id = str(payload.get("groupId") or "")
        if message_id and group_id:
            store.remove_group_message(group_id, message_id)
            self._refresh_open_conversation()

    def _on_history_cleared(self, data: Any) -> None:
        # Clear only the conversation the event refers to. The server sends a
        # one-sided clear to the deleting account's own room, and a two-sided
        # clear to both rooms, so ``recipientId`` is the peer unless it is us.
        payload = self._payload(data)
        group_id = str(payload.get("groupId") or "")
        peer_id = str(payload.get("recipientId") or "")
        deleted_by = str(payload.get("deletedBy") or "")
        if peer_id and peer_id == store.user.user_id:
            peer_id = deleted_by
        target_id = group_id or peer_id
        if not target_id:
            # An unknown payload must never wipe every open conversation.
            return
        # Clear the local copy even when the conversation is not on screen,
        # otherwise reopening it would show the stale cached history.
        if group_id:
            store.clear_group_messages(group_id)
        else:
            store.clear_private_messages(peer_id)
        for view in self.views.values():
            conv = getattr(view, "conversation", None)
            if conv is None or not getattr(conv, "winfo_exists", lambda: False)():
                continue
            if getattr(conv, "conversation_id", "") != target_id:
                continue
            try:
                conv.reload(force_clear=True)
            except Exception:
                pass

    def _on_reaction(self, data: Any) -> None:
        payload = self._payload(data)
        message_id = str(payload.get("messageId") or payload.get("id") or payload.get("_id") or "")
        if not message_id:
            return

        wire_event = self._event_name(data).lower()
        is_remove = "removed" in wire_event or wire_event.endswith(":remove")
        reactions = payload.get("reactions")
        emoji = str(payload.get("emoji") or "")
        user_id = str(payload.get("userId") or payload.get("senderId") or "")

        # Prefer full reactions map when server provides it; otherwise apply
        # incremental add/remove so reactions still update in real time.
        if isinstance(reactions, dict):
            normalized: Dict[str, list] = {}
            for k, v in reactions.items():
                if isinstance(v, list):
                    normalized[str(k)] = [str(u) for u in v]
                elif isinstance(v, int):
                    # Some payloads send counts; keep as empty user list marker.
                    normalized[str(k)] = []
            reactions = normalized
        elif emoji:
            reactions = None
        else:
            reactions = None

        def _apply_to_message(msg) -> bool:
            if not msg or str(getattr(msg, "message_id", "")) != message_id:
                return False
            if isinstance(reactions, dict):
                msg.reactions = reactions
                return True
            if not emoji:
                return False
            current = msg.reactions if isinstance(getattr(msg, "reactions", None), dict) else {}
            users = list(current.get(emoji, []))
            if is_remove:
                if user_id and user_id in users:
                    users.remove(user_id)
                elif users:
                    users.pop()
                if users:
                    current[emoji] = users
                else:
                    current.pop(emoji, None)
            else:
                if user_id:
                    if user_id not in users:
                        users.append(user_id)
                elif not users:
                    users.append("unknown")
                current[emoji] = users
            msg.reactions = current
            return True

        changed = False
        try:
            with store._lock:
                for bucket in list(store.private_messages.values()) + list(store.group_messages.values()):
                    for msg in bucket:
                        if _apply_to_message(msg):
                            changed = True
                            reactions_to_save = msg.reactions
                            break
                    if changed:
                        break
        except Exception:
            reactions_to_save = reactions if isinstance(reactions, dict) else None

        if not changed and isinstance(reactions, dict):
            reactions_to_save = reactions
            changed = True
        else:
            try:
                reactions_to_save
            except NameError:
                reactions_to_save = reactions if isinstance(reactions, dict) else None

        if changed and isinstance(reactions_to_save, dict):
            try:
                local_db.update_message_extra(message_id, {"reactions": reactions_to_save})
            except Exception:
                pass
        self._refresh_open_conversation()

    def _on_message_read(self, data: Any) -> None:
        payload = self._payload(data)
        message_id = str(payload.get("messageId") or payload.get("id") or payload.get("_id") or "")
        if not message_id:
            return
        local_db.update_message_extra(message_id, {
            "read": True,
            "status": "read",
            "readBy": str(payload.get("readBy") or ""),
            "readAt": payload.get("readAt") or int(time.time() * 1000),
        })
        self._refresh_open_conversation()

    def _on_conversation_read(self, data: Any) -> None:
        payload = self._payload(data)
        conversation_id = str(
            payload.get("conversationId") or payload.get("recipientId") or ""
        )
        if not conversation_id or conversation_id == store.user.user_id:
            return
        local_db.mark_conversation_read(conversation_id, store.user.user_id)
        self._refresh_open_conversation()

    def _on_message_pinned(self, data: Any) -> None:
        payload = self._payload(data)
        message_id = str(payload.get("messageId") or payload.get("id") or "")
        if message_id:
            local_db.update_message_extra(message_id, {
                "pinned": True,
                "pinnedBy": str(payload.get("pinnedBy") or ""),
            })
            self._refresh_open_conversation()

    def _on_message_unpinned(self, data: Any) -> None:
        payload = self._payload(data)
        message_id = str(payload.get("messageId") or payload.get("id") or "")
        if message_id:
            local_db.update_message_extra(message_id, {
                "pinned": False,
                "unpinnedBy": str(payload.get("unpinnedBy") or ""),
            })
            self._refresh_open_conversation()

    def _on_typing(self, data: Any) -> None:
        payload = self._payload(data)
        peer_id = str(payload.get("userId") or payload.get("senderId") or "")
        if not peer_id or peer_id == store.user.user_id:
            return
        active = bool(payload.get("isTyping", True))
        store.set_typing(peer_id, active)
        for view in self.views.values():
            conv = getattr(view, "conversation", None)
            if conv is not None and getattr(conv, "conversation_id", "") == peer_id:
                try:
                    conv.update_header()
                except Exception:
                    pass
        if active:
            # The server only sends a stop event on some paths; expire locally.
            self.app.after(3200, lambda: self._expire_typing(peer_id))

    def _expire_typing(self, peer_id: str) -> None:
        if store.typing_now(peer_id):
            self.app.after(3200, lambda: self._expire_typing(peer_id))
            return
        for view in self.views.values():
            conv = getattr(view, "conversation", None)
            if conv is not None and getattr(conv, "conversation_id", "") == peer_id:
                try:
                    conv.update_header()
                except Exception:
                    pass

    def _refresh_open_conversation(self, clear: bool = False) -> None:
        for view in self.views.values():
            conv = getattr(view, "conversation", None)
            if conv is not None and getattr(conv, "winfo_exists", lambda: False)():
                try:
                    if clear:
                        conv.reload(force_clear=True)
                    else:
                        conv.reload()
                except Exception:
                    pass

    # -- calls -------------------------------------------------------------
    def register_call_dialog(self, call_id: str, dialog: Any) -> None:
        if call_id:
            self._call_dialogs[call_id] = dialog

    def unregister_call_dialog(self, call_id: str, dialog: Any = None) -> None:
        current = self._call_dialogs.get(call_id)
        if current is not None and (dialog is None or current is dialog):
            self._call_dialogs.pop(call_id, None)

    def _call_dialog(self, call_id: str) -> Any:
        if not call_id:
            return None
        return self._call_dialogs.get(call_id)

    def _on_call_incoming(self, data: Any) -> None:
        payload = self._payload(data)
        session = CallSession.from_incoming(payload)
        if not session.call_id:
            return
        store.incoming_call(payload)
        from .calls import IncomingCallDialog

        IncomingCallDialog(self, self, session)

    def _on_call_answered(self, data: Any) -> None:
        payload = self._payload(data)
        call_id = str(payload.get("callId") or payload.get("call_id") or "")
        dialog = self._call_dialog(call_id)
        if dialog is not None and hasattr(dialog, "apply_answer"):
            dialog.apply_answer(payload.get("answer"))

    def _on_call_ice(self, data: Any) -> None:
        payload = self._payload(data)
        call_id = str(payload.get("callId") or payload.get("call_id") or "")
        candidate = payload.get("candidate")
        dialog = self._call_dialog(call_id)
        if dialog is not None and hasattr(dialog, "apply_ice"):
            dialog.apply_ice(candidate)

    def _on_call_ended(self, data: Any) -> None:
        payload = self._payload(data)
        call_id = str(payload.get("callId") or payload.get("call_id") or "")
        wire = str(data.get("event") if isinstance(data, dict) else "") or ""
        rejected = wire == "callRejected" or str(payload.get("status") or "").lower() == "rejected"
        status = CALL_REJECTED if rejected else CALL_ENDED
        store.finish_call(status, call_id)
        dialog = self._call_dialog(call_id)
        if dialog is not None and hasattr(dialog, "remote_ended"):
            dialog.remote_ended(status)
        elif not call_id:
            for open_dialog in list(self._call_dialogs.values()):
                if hasattr(open_dialog, "remote_ended"):
                    open_dialog.remote_ended(status)
        self._call_dialogs.pop(call_id, None)

    def _on_friend_request(self, data: Any) -> None:
        payload = self._payload(data)
        name = payload.get("senderUsername") or payload.get("username") or "Someone"
        toast(self, f"Friend request from {name}", "info")
        view = self.views.get("friends")
        if view is not None and hasattr(view, "refresh"):
            view.refresh()

    def _on_friend_added(self, _data: Any) -> None:
        toast(self, "Friend request accepted", "ok")

        def done(_friends=None) -> None:
            for key in ("friends", "chats"):
                view = self.views.get(key)
                if view is not None and hasattr(view, "refresh"):
                    view.refresh()

        self.app.run_async(store.load_friends, done)

    def _on_media_request(self, _data: Any) -> None:
        toast(self, "Someone requested a protected file you sent", "warn")

    def _on_media_approved(self, data: Any) -> None:
        """The sender approved a protected download we asked for."""
        payload = self._payload(data)
        name = str(payload.get("fileName") or "your file")
        media_id = str(payload.get("mediaId") or "")
        self._resolve_media_request(media_id)
        attachment = store.find_attachment(media_id)
        if attachment is None:
            toast(self, f"Download approved: {name}. Open it again to save.", "ok")
            return

        # Protected files are downloaded automatically once access is granted,
        # decrypted, and copied into the Download folder.
        def work():
            ok, path, error = media_files.fetch(
                attachment.media_id,
                attachment.file_name,
                inline_key=attachment.encryption_key,
                use_cache=True,
            )
            if not ok or not path:
                return "", error
            return media_files.export(path, attachment.file_name), ""

        def done(result) -> None:
            destination, error = result
            if destination:
                toast(self, f"Approved and saved to {destination}", "ok")
            else:
                toast(self, f"Approved, but the download failed: {error}", "error")

        self.app.run_async(work, done, lambda exc: toast(self, f"Download failed: {exc}", "error"))

    def _on_media_denied(self, data: Any) -> None:
        payload = self._payload(data)
        media_id = str(payload.get("mediaId") or "")
        reason = str(payload.get("reason") or "The sender declined the request.")
        self._resolve_media_request(media_id)
        toast(self, f"Download denied: {reason}", "error")

    def _resolve_media_request(self, media_id: str) -> None:
        """Clear the pending badge for ``media_id`` and repaint the chat."""
        if not media_id:
            return
        try:
            store.mark_media_resolved(media_id)
        except Exception:
            pass
        self._refresh_open_conversation()

    def _on_friend_removed(self, _data: Any) -> None:
        toast(self, "A friend removed you", "info")

        def done(_friends=None) -> None:
            chats = self.views.get("chats")
            if chats is not None and hasattr(chats, "close_nonfriend_conversation"):
                chats.close_nonfriend_conversation()
            for key in ("friends", "chats"):
                view = self.views.get(key)
                if view is not None and hasattr(view, "refresh"):
                    view.refresh()

        self.app.run_async(store.load_friends, done)

    def _on_group_changed(self, _data: Any) -> None:
        """A group we belong to changed: membership, name, picture or vote."""
        def work():
            return store.load_groups()

        def done(_groups) -> None:
            view = self.views.get("groups")
            if view is not None and hasattr(view, "refresh"):
                view.refresh()

        self.app.run_async(work, done)

    def _on_group_deleted(self, data: Any) -> None:
        payload = self._payload(data)
        group_id = str(payload.get("groupId") or payload.get("group_id") or "")
        toast(self, "A group you were in was deleted", "warn")
        if group_id:
            store.drop_group(group_id)
        view = self.views.get("groups")
        if view is not None:
            if group_id and getattr(view, "active_group", "") == group_id:
                try:
                    if getattr(view, "conversation", None) is not None:
                        view.conversation.destroy()
                    view.conversation = None
                    view.active_group = ""
                    view._placeholder()  # noqa: SLF001
                except Exception:
                    pass
            if hasattr(view, "refresh"):
                view.refresh()

    def _on_group_invite(self, data: Any) -> None:
        payload = self._payload(data)
        name = payload.get("groupName") or payload.get("name") or "A group"
        toast(self, f"You were invited to {name}", "info")
        view = self.views.get("groups")
        if view is not None and hasattr(view, "refresh"):
            view.refresh()

    def _on_presence(self, data: Any) -> None:
        payload = self._payload(data)
        user_id = str(payload.get("userId") or payload.get("id") or "")
        if not user_id:
            return
        status = str(payload.get("status") or self._event_name(data) or "")
        store.apply_presence_event(user_id, status, payload.get("lastSeen"))
        for view in self.views.values():
            if hasattr(view, "on_presence"):
                try:
                    view.on_presence(user_id)
                except Exception:
                    pass

    def _on_profile_updated(self, _data: Any) -> None:
        def work():
            try:
                store.refresh_profile()
            except Exception:
                pass

        self.app.run_async(work, lambda _result: self._safe(self._refresh_me, None))

    def _on_session_terminated(self, data: Any) -> None:
        payload = self._payload(data)
        reason = payload.get("reason") or "signed in on another device"
        show_error(self, "Session ended", f"This session was terminated: {reason}")
        self._logout(force=True)

    # ------------------------------------------------------------------
    def _logout(self, force: bool = False) -> None:
        if not force and not confirm(self, "Log out", "Log out of FreeTime on this computer?"):
            return
        # Clear the local session and show the login screen *first*. The
        # server-side logout is best effort in the background: doing that POST
        # on this thread blocked Tk for the full request timeout (up to 30s)
        # whenever the server was unreachable, which made the power button
        # look like it had frozen the app.
        token = ""
        try:
            token = config.get_token()
        except Exception:
            pass
        try:
            sc.socket_client.disconnect()
        except Exception:
            pass
        try:
            config.clear_tokens()
        except Exception:
            pass
        store.reset()
        for unsubscribe in self._unsubscribers:
            try:
                unsubscribe()
            except Exception:
                pass
        self._unsubscribers = []
        self.on_logout()
        if token:
            try:
                self.app.run_async(
                    lambda: api.revoke_session(token),
                    lambda _result: None,
                    lambda _exc: None,
                )
            except Exception:
                pass

    def destroy(self) -> None:
        for unsubscribe in self._unsubscribers:
            try:
                unsubscribe()
            except Exception:
                pass
        self._unsubscribers = []
        super().destroy()


def local_db_save(peer_id: str, message: Message) -> None:
    from ..local_db import local_db

    local_db.save_message(
        conversation_id=peer_id,
        kind="group" if message.is_group else "private",
        message_id=message.message_id,
        sender_id=message.sender_id,
        content=message.content,
        timestamp=message.timestamp,
        sender_username=message.sender_username,
        recipient_id=message.recipient_id,
        extra={
            "replyToMessageId": message.reply_to_message_id,
            "replyToUsername": message.reply_to_username,
            "replyToText": message.reply_to_text,
            "reactions": message.reactions,
            "senderUsername": message.sender_username,
            "senderDisplayName": message.sender_display_name,
            "senderAvatar": message.sender_avatar,
        },
    )
