"""Socket.IO client + a tiny in-process event bus.

Runs on its own daemon thread with the ``Client`` engine (long-polling and
websocket transports, exactly like the Android client). Listeners are
registered on the ``*`` catch-all so we never miss an event, then dispatched
into a local :class:`EventBus` that the Textual UI subscribes to.
"""

from __future__ import annotations

import threading
import time
from typing import Any, Callable, Dict, List, Optional

import socketio

from . import config, network
from .logging_setup import get_logger

log = get_logger("socket")

try:  # optional: sound alerts for incoming messages
    import winsound  # type: ignore  # noqa: F401  (Windows only, unused on Linux)

    _HAVE_BELL = False
except Exception:  # pragma: no cover
    _HAVE_BELL = False


class EventBus:
    """Minimal synchronous pub/sub used to hand socket events to the UI."""

    def __init__(self) -> None:
        self._subscribers: Dict[str, List[Callable[[Any], None]]] = {}
        self._lock = threading.RLock()

    def on(self, event: str, callback: Callable[[Any], None]) -> Callable[[], None]:
        with self._lock:
            self._subscribers.setdefault(event, []).append(callback)

        def unsubscribe() -> None:
            with self._lock:
                handlers = self._subscribers.get(event, [])
                if callback in handlers:
                    handlers.remove(callback)

        return unsubscribe

    def emit(self, event: str, payload: Any = None) -> None:
        with self._lock:
            handlers = list(self._subscribers.get(event, []))
            wildcard = list(self._subscribers.get("*", []))
        for handler in handlers:
            try:
                handler(payload)
            except Exception as exc:  # never let a UI bug kill the socket thread
                log.exception("handler error for %s: %s", event, exc)
        for handler in wildcard:
            try:
                handler((event, payload))
            except Exception as exc:
                log.exception("wildcard handler error for %s: %s", event, exc)


bus = EventBus()


def _normalise_room_payload(payload: Any) -> Any:
    """Accept both room.* and channel.* key spellings on room events."""
    if not isinstance(payload, dict):
        return payload
    data = dict(payload)
    room_id = data.get("roomId") or data.get("channelId") or ""
    if room_id:
        data["roomId"] = room_id
        data["channelId"] = room_id
    room_name = data.get("roomName") or data.get("channelName") or ""
    if room_name:
        data["roomName"] = room_name
        data["channelName"] = room_name
    return data


def _quiet_insecure_warnings() -> None:
    """Silence urllib3's per-request self-signed warnings (expected here)."""
    try:
        import urllib3

        urllib3.disable_warnings(urllib3.exceptions.InsecureRequestWarning)
    except Exception:  # pragma: no cover
        pass


# Socket.IO event names used by the FreeTime server. Declared here so the
# mapping from wire event -> internal event is explicit and testable.
INBOUND_EVENTS = (
    "newMessage",
    "message:sticker:sent",
    "group.message.received",
    "group:message:sticker:sent",
    "channel.message.received",   # legacy server spelling
    "room.message.received",      # new server spelling
    "user_typing",
    "message:deleted",
    "groupMessage:deleted",
    "chat.history.deleted",
    "chatHistoryDeleted",
    "groupHistoryDeleted",
    "message:reaction:added",
    "message:reaction:remove",
    "group:message:reaction:added",
    "group:message:reaction:removed",
    "message.read",
    "conversation.allRead",
    "message:pinned",
    "message:unpinned",
    "profile_updated",
    "user:profile-updated",
    "avatar.updated",
    "user.avatar.updated",
    "friend.request.received",
    "friend.request.accepted",
    "friend.request.rejected",
    "friend.request.canceled",
    "friend.added",
    "friend.removed",
    "friend.request.auto_accepted",
    "group.member.joined",
    "group.member.left",
    "group.member.promoted",
    "group.member.demoted",
    "group.member.removed",
    "groupMemberLeft",
    "group.updated",
    "group_invite",
    "group.deleted",
    "group:pictureUpdated",
    "group:pictureRemoved",
    "group:nameUpdated",
    "group.vote.initiated",
    "group.vote.cast",
    "group.clearHistory.voteStarted",
    "group.clearHistory.voteUpdated",
    "group.clearHistory.passed",
    "group.clearHistory.failed",
    "media.download.requested",
    "media.download.approved",
    "media.download.denied",
    "userStatusChanged",
    "user.online",
    "user.offline",
    "user:status:changed",
    "notification:received",
    "session:terminated",
    "incomingCall",
    "callAnswered",
    "callRejected",
    "callEnded",
)

# Internal (bus) event names, decoupled from the wire names.
EV_CONNECTED = "ws:connected"
EV_DISCONNECTED = "ws:disconnected"
EV_ERROR = "ws:error"
EV_MESSAGE = "chat:message"
EV_GROUP_MESSAGE = "chat:group_message"
EV_TYPING = "chat:typing"
EV_MESSAGE_DELETED = "chat:message_deleted"
EV_GROUP_MESSAGE_DELETED = "chat:group_message_deleted"
EV_CHAT_CLEARED = "chat:cleared"
# Calls. These used to be folded into EV_NOTIFICATION, which meant a ringing
# call surfaced as a plain toast with no way to answer it.
EV_CALL_INCOMING = "call:incoming"
EV_CALL_ANSWERED = "call:answered"
EV_CALL_REJECTED = "call:rejected"
EV_CALL_ENDED = "call:ended"
EV_CALL_ICE = "call:ice"
EV_REACTION = "chat:reaction_added"
EV_REACTION_REMOVED = "chat:reaction_removed"
EV_MESSAGE_READ = "chat:message_read"
EV_CONVERSATION_READ = "chat:conversation_read"
EV_MESSAGE_PINNED = "chat:message_pinned"
EV_MESSAGE_UNPINNED = "chat:message_unpinned"
EV_GROUP_REACTION = "chat:group_reaction_added"
EV_GROUP_REACTION_REMOVED = "chat:group_reaction_removed"
EV_FRIEND_REQUEST = "friends:request_received"
EV_FRIEND_ACCEPTED = "friends:request_accepted"
EV_FRIEND_REJECTED = "friends:request_rejected"
EV_FRIEND_CANCELLED = "friends:request_cancelled"
EV_FRIEND_ADDED = "friends:added"
EV_FRIEND_REMOVED = "friends:removed"
EV_GROUP_UPDATED = "group:updated"
EV_GROUP_DELETED = "group:deleted"
EV_GROUP_INVITE = "group:invite"
EV_GROUP_MEMBER = "group:member"
EV_GROUP_PICTURE = "group:picture"
EV_GROUP_VOTE = "group:vote"
EV_PROFILE_UPDATED = "profile:updated"
EV_AVATAR_UPDATED = "profile:avatar"
EV_PRESENCE = "presence:changed"
EV_NOTIFICATION = "notification:received"
EV_MEDIA_REQUEST = "media:download_requested"
EV_MEDIA_APPROVED = "media:download_approved"
EV_MEDIA_DENIED = "media:download_denied"
EV_SESSION_TERMINATED = "session:terminated"


class SocketClient:
    """Threaded Socket.IO client with automatic reconnection."""

    def __init__(self) -> None:
        self._sio: Optional[socketio.Client] = None
        self._thread: Optional[threading.Thread] = None
        self._should_run = False
        self._user_id = ""
        self.connected = False
        self._outbox: List[tuple] = []
        self._lock = threading.RLock()

    # -- lifecycle ---------------------------------------------------------

    def connect(self, user_id: str = "", token: str = "") -> None:
        token = token or config.get_token()
        user_id = user_id or config.current_user_id()
        if not token or not user_id:
            log.info("connect skipped: missing token or user id")
            return

        self.disconnect()
        self._user_id = user_id
        self._should_run = True
        log.info("connecting to %s as %s", config.get_socket_url(), user_id)

        self._sio = socketio.Client(
            reconnection=True,
            reconnection_attempts=0,          # retry forever
            reconnection_delay=1,
            reconnection_delay_max=10,
            logger=False,
            engineio_logger=False,
        )

        self._sio.on("connect", self._on_connect)
        self._sio.on("disconnect", self._on_disconnect)
        self._sio.on("connect_error", self._on_error)
        self._sio.on("*", self._on_any)

        kwargs: Dict[str, Any] = {
            "transports": ["polling", "websocket"],
            "auth": {"token": token},
            "wait_timeout": 20,
        }
        # The project ships self-signed certificates; verification is opt-out.
        # engineio only honours ``ssl_verify`` as an attribute on the client.
        verify = not config.allow_self_signed()
        try:
            self._sio.eio.ssl_verify = bool(verify)
        except Exception:  # pragma: no cover - depends on the engineio version
            pass
        if not verify:
            _quiet_insecure_warnings()

        self._thread = threading.Thread(
            target=self._run,
            args=(self._sio, kwargs),
            name="freetime-socketio",
            daemon=True,
        )
        self._thread.start()

    def _run(self, sio: socketio.Client, kwargs: Dict[str, Any]) -> None:
        # Same routing decision as the REST client; cheap after the first call.
        network.ensure()
        try:
            sio.connect(config.get_socket_url(), **kwargs)
            network.note_success()
        except Exception as exc:
            log.warning("initial connect failed: %s", exc)
            bus.emit(EV_ERROR, str(exc))
            # A VPN that owns the default route can hide a healthy server.
            # Switch to the physical interface once, then retry immediately
            # instead of waiting for the slow backoff below.
            if network.note_failure():
                try:
                    log.info("retrying socket connection over the direct route")
                    sio.connect(config.get_socket_url(), **kwargs)
                    return
                except Exception as retry_exc:
                    log.warning("direct socket connect failed: %s", retry_exc)
            # socket.io's own reconnection loop handles retries once connected;
            # a hard failure here gets a slow manual retry.
            delay = 5
            while self._should_run and not self.connected:
                time.sleep(delay)
                if not self._should_run:
                    return
                try:
                    log.info("retrying socket connection in %ss", delay)
                    sio.connect(config.get_socket_url(), **kwargs)
                except Exception:
                    delay = min(delay * 2, 60)

    def disconnect(self) -> None:
        self._should_run = False
        sio, self._sio = self._sio, None
        if sio is not None:
            try:
                sio.disconnect()
            except Exception:
                pass
        self.connected = False

    # -- handlers ----------------------------------------------------------

    def _on_connect(self) -> None:
        self.connected = True
        # Server-side room join - mirrors the Android client.
        self.emit("join", {"userId": self._user_id})
        self._flush()
        bus.emit(EV_CONNECTED, {"userId": self._user_id})

    def _on_disconnect(self, *args: Any) -> None:
        self.connected = False
        log.info("disconnected from %s", config.get_socket_url())
        bus.emit(EV_DISCONNECTED, None)

    def _on_error(self, data: Any = None) -> None:
        bus.emit(EV_ERROR, str(data))

    def _on_any(self, event: str, *args: Any) -> None:
        payload: Any = {}
        if args:
            payload = args[0] if len(args) == 1 else list(args)
        self._route(event, payload)

    def _route(self, event: str, payload: Any) -> None:
        """Map a wire event onto the internal bus."""
        mapping = {
            "newMessage": EV_MESSAGE,
            "message:sticker:sent": EV_MESSAGE,
            "group.message.received": EV_GROUP_MESSAGE,
            "group:message:sticker:sent": EV_GROUP_MESSAGE,
            # Both spellings stay live: old servers emit channel.*, new ones
            # emit room.*, and both must reach the same conversation handler.
            "channel.message.received": EV_MESSAGE,
            "room.message.received": EV_MESSAGE,
            "user_typing": EV_TYPING,
            "user.typing": EV_TYPING,
            "user.stopped-typing": EV_TYPING,
            "message:deleted": EV_MESSAGE_DELETED,
            "groupMessage:deleted": EV_GROUP_MESSAGE_DELETED,
            "chat.history.deleted": EV_CHAT_CLEARED,
            "chatHistoryDeleted": EV_CHAT_CLEARED,
            "groupHistoryDeleted": EV_CHAT_CLEARED,
            "message:reaction:added": EV_REACTION,
            "message:reaction:remove": EV_REACTION_REMOVED,
            "message.read": EV_MESSAGE_READ,
            "conversation.allRead": EV_CONVERSATION_READ,
            "message:pinned": EV_MESSAGE_PINNED,
            "message:unpinned": EV_MESSAGE_UNPINNED,
            "group:message:reaction:added": EV_GROUP_REACTION,
            "group:message:reaction:removed": EV_GROUP_REACTION_REMOVED,
            "friend.request.received": EV_FRIEND_REQUEST,
            "friend.request.accepted": EV_FRIEND_ACCEPTED,
            "friend.request.rejected": EV_FRIEND_REJECTED,
            "friend.request.canceled": EV_FRIEND_CANCELLED,
            "friend.added": EV_FRIEND_ADDED,
            "friend.removed": EV_FRIEND_REMOVED,
            "friend:removed": EV_FRIEND_REMOVED,
            "friend.request.auto_accepted": EV_FRIEND_ADDED,
            "group.member.joined": EV_GROUP_MEMBER,
            "group.member.left": EV_GROUP_MEMBER,
            "groupMemberLeft": EV_GROUP_MEMBER,
            "group.member.promoted": EV_GROUP_MEMBER,
            "group.member.demoted": EV_GROUP_MEMBER,
            "group.member.removed": EV_GROUP_MEMBER,
            "group.updated": EV_GROUP_UPDATED,
            "groupUpdated": EV_GROUP_UPDATED,
            "group_created": EV_GROUP_UPDATED,
            "group.deleted": EV_GROUP_DELETED,
            "groupDeleted": EV_GROUP_DELETED,
            "group_invite": EV_GROUP_INVITE,
            "group:pictureUpdated": EV_GROUP_PICTURE,
            "group:pictureRemoved": EV_GROUP_PICTURE,
            "group:nameUpdated": EV_GROUP_UPDATED,
            "group.vote.initiated": EV_GROUP_VOTE,
            "group.vote.cast": EV_GROUP_VOTE,
            "group.clearHistory.voteStarted": EV_GROUP_VOTE,
            "group.clearHistory.voteUpdated": EV_GROUP_VOTE,
            "group.clearHistory.passed": EV_CHAT_CLEARED,
            "group.clearHistory.failed": EV_GROUP_VOTE,
            "media.download.requested": EV_MEDIA_REQUEST,
            "media.download.approved": EV_MEDIA_APPROVED,
            "media.download.denied": EV_MEDIA_DENIED,
            "userStatusChanged": EV_PRESENCE,
            "user.online": EV_PRESENCE,
            "user.offline": EV_PRESENCE,
            "user:status:changed": EV_PRESENCE,
            "profile_updated": EV_PROFILE_UPDATED,
            "user:profile-updated": EV_PROFILE_UPDATED,
            "avatar.updated": EV_AVATAR_UPDATED,
            "user.avatar.updated": EV_AVATAR_UPDATED,
            "notification:received": EV_NOTIFICATION,
            "session:terminated": EV_SESSION_TERMINATED,
            # master-server-api.js emits these on the `user:<id>` room.
            "incomingCall": EV_CALL_INCOMING,
            "call.incoming": EV_CALL_INCOMING,
            "callAnswered": EV_CALL_ANSWERED,
            "callRejected": EV_CALL_REJECTED,
            "callEnded": EV_CALL_ENDED,
            "iceCandidate": EV_CALL_ICE,
        }
        if event in ("channel.message.received", "room.message.received"):
            payload = _normalise_room_payload(payload)
        internal = mapping.get(event)
        if internal is None:
            return
        bus.emit(internal, {"event": event, "data": payload})

    # -- sending -----------------------------------------------------------

    def emit(self, event: str, payload: Any = None) -> bool:
        with self._lock:
            if not self.connected or self._sio is None:
                self._outbox.append((event, payload))
                return False
        try:
            self._sio.emit(event, payload)
            return True
        except Exception as exc:
            bus.emit(EV_ERROR, str(exc))
            return False

    def _flush(self) -> None:
        with self._lock:
            pending, self._outbox = self._outbox, []
        for event, payload in pending:
            try:
                self._sio.emit(event, payload)
            except Exception:
                pass

    # -- convenience -------------------------------------------------------

    def join_group(self, group_id: str) -> bool:
        return self.emit("group.join", {"groupId": group_id})

    def keepalive(self) -> bool:
        return self.emit("keepalive", {"timestamp": int(time.time() * 1000)})

    def reaction_add(self, message_id: str, emoji: str, recipient_id: str) -> bool:
        return self.emit(
            "message:reaction:add", {"messageId": message_id, "emoji": emoji, "recipientId": recipient_id}
        )

    def reaction_remove(self, message_id: str, emoji: str, recipient_id: str) -> bool:
        return self.emit(
            "message:reaction:remove", {"messageId": message_id, "emoji": emoji, "recipientId": recipient_id}
        )


socket_client = SocketClient()
