"""Application state shared between screens.

Holds the signed-in profile, the conversation/group/friend caches, and the
notification stack. UI widgets read from here; socket events mutate it.
"""

from __future__ import annotations

import json
import threading
import time
from typing import Any, Dict, Iterable, List, Optional

from . import config
from .local_db import local_db
from .models import (
    CALL_ACTIVE,
    CALL_MISSED,
    CALL_OUTGOING,
    CALL_TYPE_AUDIO,
    CallSession,
    DownloadRequest,
    FriendRequest,
    Group,
    GroupMember,
    Message,
    now_ms,
    Presence,
    Room,
    unwrap_list,
    User,
)

MAX_MESSAGES_PER_CHAT = 500
MAX_NOTIFICATIONS = 200


def _message_from_local(record: Dict[str, Any]) -> Message:
    """Turn a local SQLite row into a :class:`Message`.

    The row uses snake_case columns and keeps reply/reaction/media metadata in
    a JSON ``extra`` blob. ``Message.from_dict`` understands the camelCase
    server shape, so the fields are renamed and the extras folded in first.
    """
    extra = record.get("extra")
    if isinstance(extra, str):
        try:
            extra = json.loads(extra)
        except (TypeError, ValueError):
            extra = {}
    if not isinstance(extra, dict):
        extra = {}

    is_group = str(record.get("kind") or "") == "group"
    conversation_id = str(record.get("conversation_id") or "")
    data: Dict[str, Any] = {
        **extra,
        "messageId": record.get("message_id") or "",
        "senderId": record.get("sender_id") or "",
        "recipientId": record.get("recipient_id") or "",
        "content": record.get("content") or "",
        "timestamp": record.get("timestamp") or 0,
        "senderUsername": record.get("sender_username") or "",
        "senderDisplayName": extra.get("senderDisplayName")
        or extra.get("sender_display_name")
        or "",
        "senderAvatar": extra.get("senderAvatar") or extra.get("sender_avatar") or "",
        "senderTags": extra.get("senderTags") or [],
        "senderRole": extra.get("senderRole") or "",
        "isGroupMessage": is_group,
        "groupId": conversation_id if is_group else "",
    }
    return Message.from_dict(data, config.current_user_id())


class Store:
    def __init__(self) -> None:
        self._lock = threading.RLock()
        self.user: User = User()
        self.friends: List[User] = []
        self.groups: List[Group] = []
        self.rooms: List[Room] = []
        self.featured_rooms: List[Room] = []
        self.incoming_requests: List[FriendRequest] = []
        self.outgoing_requests: List[FriendRequest] = []
        # peer_id -> chronological message list
        self.private_messages: Dict[str, List[Message]] = {}
        # group_id -> chronological message list
        self.group_messages: Dict[str, List[Message]] = {}
        self.group_members: Dict[str, List[GroupMember]] = {}
        # Local offline storage - the device is the database.
        try:
            local_db.connect()
        except Exception:
            pass
        # Friendship is the gate for private chat. Load the verified list from
        # this account's device store before any network call, so an offline
        # start still knows which chats are allowed.
        try:
            self.friends = self._friends_from_local_db()
        except Exception:  # noqa: BLE001 - local cache is an enhancement
            self.friends = []
        self.typing: Dict[str, float] = {}          # conversation id -> expiry
        self.notifications: List[Dict[str, Any]] = []
        self.media_requests: List[DownloadRequest] = []
        self.presence: Dict[str, Presence] = {}     # user id -> Presence
        self._seen_message_ids: set = set()
        self._seen_order: List[str] = []
        self.unread: Dict[str, int] = {}            # conversation id -> count
        self.connected = False
        # The call in progress, if any, plus the ones we missed while away.
        self.call: Optional[CallSession] = None
        self.missed_calls: List[CallSession] = []

    # -- offline peer identity --------------------------------------------
    # When the API is unreachable, private chats must still show the last
    # known display name, username and avatar. Keep every identity hint we
    # have seen locally so an id never gets rendered as a fake username.

    @staticmethod
    def _clean_identity(value: Any) -> str:
        text = str(value or "").strip()
        lowered = text.lower()
        if lowered in {"", "unknown", "unknown user", "user", "friend"}:
            return ""
        return text

    def _cached_friends(self) -> List[User]:
        with self._lock:
            return list(self.friends)

    def _friends_from_local_db(self) -> List[User]:
        'Rebuild friend identities from the per-account local cache.'
        try:
            friend_ids = local_db.friend_ids()
            profiles = local_db.get_contact_profiles()
        except Exception:  # noqa: BLE001 - local cache is an enhancement
            return []
        friends: List[User] = []
        for friend_id in friend_ids:
            row = profiles.get(friend_id) or {}
            try:
                last_seen = int(row.get("last_seen") or 0)
            except (TypeError, ValueError):
                last_seen = 0
            friends.append(
                User(
                    user_id=friend_id,
                    username=str(row.get("username") or ""),
                    display_name=str(row.get("display_name") or ""),
                    avatar=str(row.get("avatar") or ""),
                    bio=str(row.get("bio") or ""),
                    pronouns=str(row.get("pronouns") or ""),
                    banner=str(row.get("banner") or ""),
                    role=str(row.get("role") or ""),
                    tags=list(row.get("tags") or []),
                    status=str(row.get("status") or ""),
                    last_seen=last_seen,
                )
            )
        return friends

    def _cache_message_sender(self, message: Message) -> None:
        if message.is_group or not message.sender_id:
            return
        if message.sender_id == self.user.user_id:
            return
        try:
            local_db.upsert_contact_profile(
                message.sender_id,
                username=message.sender_username,
                display_name=message.sender_display_name,
                avatar=message.sender_avatar,
                bio=getattr(message, "sender_bio", ""),
                banner=getattr(message, "sender_banner", ""),
                role=message.sender_role,
                tags=message.sender_tags,
            )
        except Exception:  # noqa: BLE001 - local cache is an enhancement
            pass

    def resolve_peer(
        self, user_id: str, fallback: Optional[User] = None
    ) -> User:
        """Return the best locally known identity for ``user_id``.

        Order: self, friends, persisted contact profile, in-memory private
        message metadata, local SQLite message metadata, group members, then
        the caller's fallback. The raw database id is never used as a display
        name or username; unknown peers render as "Unknown user".
        """
        user_id = str(user_id or "")
        if not user_id:
            return fallback or User()
        if user_id == self.user.user_id and self.user.user_id:
            return self.user

        try:
            profile_rows = local_db.get_contact_profiles()
        except Exception:  # noqa: BLE001 - local cache is an enhancement
            profile_rows = {}

        for friend in self._cached_friends():
            if friend.user_id == user_id:
                return friend

        profile: Optional[User] = None
        try:
            row = profile_rows.get(user_id) or {}
            if row:
                profile = User(
                    user_id=user_id,
                    username=str(row.get("username") or ""),
                    display_name=str(row.get("display_name") or ""),
                    avatar=str(row.get("avatar") or ""),
                    bio=str(row.get("bio") or ""),
                    pronouns=str(row.get("pronouns") or ""),
                    banner=str(row.get("banner") or ""),
                    role=str(row.get("role") or ""),
                    tags=row.get("tags") or [],
                    status=str(row.get("status") or ""),
                    last_seen=int(row.get("last_seen") or 0),
                )
        except Exception:  # noqa: BLE001 - local cache is an enhancement
            profile = None

        with self._lock:
            messages = [
                m
                for bucket in self.private_messages.values()
                for m in bucket
                if m.sender_id == user_id or m.recipient_id == user_id
            ]
            members = [
                member
                for group_members in self.group_members.values()
                for member in group_members
                if member.user_id == user_id
            ]

        if profile is None:
            profile = User(user_id=user_id)
        for message in messages:
            if message.sender_id != user_id:
                continue
            profile.username = profile.username or self._clean_identity(message.sender_username)
            profile.display_name = profile.display_name or self._clean_identity(
                message.sender_display_name
            )
            profile.avatar = profile.avatar or message.sender_avatar
            profile.bio = profile.bio or getattr(message, "sender_bio", "")
            profile.banner = profile.banner or getattr(message, "sender_banner", "")
            profile.role = profile.role or message.sender_role
            if not profile.tags and message.sender_tags:
                profile.tags = list(message.sender_tags)
            if profile.display_name and profile.username and profile.avatar:
                break

        if not (profile.display_name and profile.username and profile.avatar):
            try:
                records = local_db.get_messages(user_id)
            except Exception:  # noqa: BLE001 - local cache is an enhancement
                records = []
            for record in reversed(records):
                extra = record.get("extra")
                if isinstance(extra, str):
                    try:
                        extra = json.loads(extra)
                    except (TypeError, ValueError):
                        extra = {}
                if not isinstance(extra, dict):
                    extra = {}
                username = self._clean_identity(
                    extra.get("senderUsername")
                    or extra.get("sender_username")
                    or record.get("sender_username")
                )
                display = self._clean_identity(
                    extra.get("senderDisplayName")
                    or extra.get("sender_display_name")
                )
                avatar = extra.get("senderAvatar") or extra.get("sender_avatar") or ""
                if str(record.get("sender_id") or "") != user_id:
                    username = display = avatar = ""
                profile.username = profile.username or username
                profile.display_name = profile.display_name or display
                profile.avatar = profile.avatar or avatar
                if profile.display_name and profile.username and profile.avatar:
                    break

        for member in members:
            profile.username = profile.username or self._clean_identity(member.username)
            profile.display_name = profile.display_name or self._clean_identity(member.display_name)
            profile.avatar = profile.avatar or member.avatar
            profile.role = profile.role or member.role
            if not profile.tags and member.tags:
                profile.tags = list(member.tags)

        if fallback is not None:
            profile.username = profile.username or self._clean_identity(fallback.username)
            profile.display_name = profile.display_name or self._clean_identity(
                fallback.display_name
            )
            profile.avatar = profile.avatar or fallback.avatar
            profile.bio = profile.bio or fallback.bio
            profile.banner = profile.banner or fallback.banner
            profile.role = profile.role or fallback.role
            if not profile.tags and fallback.tags:
                profile.tags = list(fallback.tags)

        # A fallback title may legitimately be a display name, but never treat
        # the raw user id as a username.
        if self._clean_identity(profile.username) == user_id:
            profile.username = ""
        if self._clean_identity(profile.display_name) == user_id:
            profile.display_name = ""
        return profile

    # Room caches. The channel_* names are deprecated aliases kept so older
    # callers still resolve to the same list objects.

    @property
    def rooms(self) -> List[Room]:
        return self._rooms

    @rooms.setter
    def rooms(self, value: List[Room]) -> None:
        self._rooms = value

    @property
    def featured_rooms(self) -> List[Room]:
        return self._featured_rooms

    @featured_rooms.setter
    def featured_rooms(self, value: List[Room]) -> None:
        self._featured_rooms = value

    @property
    def channels(self) -> List[Room]:
        """Deprecated alias for :attr:`rooms`."""
        return self._rooms

    @channels.setter
    def channels(self, value: List[Room]) -> None:
        self._rooms = value

    @property
    def featured_channels(self) -> List[Room]:
        """Deprecated alias for :attr:`featured_rooms`."""
        return self._featured_rooms

    @featured_channels.setter
    def featured_channels(self, value: List[Room]) -> None:
        self._featured_rooms = value

    # -- session -----------------------------------------------------------

    def load_session(self, refresh_remote: bool = True) -> None:
        """Load the signed-in user and open their local message database.

        ``refresh_remote`` defaults to True for callers that want the server
        profile immediately. The login screen passes False and lets the main
        window fetch it in the background, so a slow profile request cannot
        hold up the transition from the login form.
        """
        data = config.get_user_data()
        with self._lock:
            self.user = User.from_dict(data)
        if not self.user.user_id:
            return
        try:
            local_db.use_account(self.user.user_id)
            self.friends = self._friends_from_local_db()
        except Exception:  # noqa: BLE001 - local storage is an enhancement
            pass
        if refresh_remote:
            self.refresh_profile()

    def refresh_profile(self) -> Optional[dict]:
        from .api import api

        uid = self.user.user_id
        if not uid:
            return None
        ok, data = api.get_profile(uid)
        if not ok:
            return None
        payload = data.get("user") or data.get("profile") or data
        if not isinstance(payload, dict):
            return None
        with self._lock:
            self.user = User.from_dict({**config.get_user_data(), **payload})
        # apply the SAME response to the offline identity cache. This used to
        # issue a second GET to the identical route on every startup.
        self.load_self_profile(uid, data=payload)
        return payload

    def reset(self) -> None:
        """Drop every trace of the session. The lock is deliberately kept."""
        with self._lock:
            self.user = User()
            self.friends = []
            self.groups = []
            self.incoming_requests = []
            self.outgoing_requests = []
            self.private_messages = {}
            self.group_messages = {}
            self.group_members = {}
            self.rooms = []
            self.featured_rooms = []
            self.typing = {}
            self.notifications = []
            self.media_requests = []
            self.presence = {}
            self._seen_message_ids = set()
            self._seen_order = []
            self.unread = {}
            self.connected = False
            self.call = None
            self.missed_calls = []
        try:
            local_db.close()
        except Exception:  # noqa: BLE001 - local storage is an enhancement
            pass

    # -- dedupe ------------------------------------------------------------

    def is_duplicate(self, message_id: str) -> bool:
        """True the first time we have seen ``message_id``, then False.

        This is the socket-level duplicate-delivery guard, and the set is
        permanent (4000 ids). So only *live* messages may pass through it -
        registering ids while loading history meant every message already in
        the backlog was already "seen", and a re-delivery of it could never be
        shown again. The history loaders deliberately do not call this.
        """
        if not message_id:
            return False
        with self._lock:
            if message_id in self._seen_message_ids:
                return True
            self._seen_message_ids.add(message_id)
            self._seen_order.append(message_id)
            if len(self._seen_order) > 4000:
                stale = self._seen_order.pop(0)
                self._seen_message_ids.discard(stale)
            return False

    # -- calls -------------------------------------------------------------

    def start_call(self, peer_id: str, peer_name: str = "", peer_avatar: str = "",
                   call_type: str = CALL_TYPE_AUDIO) -> CallSession:
        """Begin an outgoing call locally, before the server has answered."""
        with self._lock:
            session = CallSession(
                peer_id=peer_id,
                peer_name=peer_name,
                peer_avatar=peer_avatar,
                call_type=call_type,
                status=CALL_OUTGOING,
                direction="outgoing",
                started_at=now_ms(),
            )
            self.call = session
            return session

    def attach_call(self, session: CallSession) -> None:
        """Adopt a call id the server just handed us."""
        with self._lock:
            if self.call is None or self.call.call_id != session.call_id:
                self.call = session

    def incoming_call(self, payload: Any) -> Optional[CallSession]:
        """Record a call the server says is ringing at us.

        Ignored while another call is already live: the server allows one
        ringing call per user, and clobbering the in-progress one would leave
        its end/reject calls pointing at a call that is no longer current.
        """
        session = CallSession.from_incoming(payload)
        if not session.call_id or not session.peer_id:
            return None
        with self._lock:
            if self.call is not None and self.call.call_id != session.call_id and self.call.is_live:
                return None
            self.call = session
            return session

    def answer_call(self, call_id: str = "") -> bool:
        with self._lock:
            if self.call is None:
                return False
            if call_id and self.call.call_id and self.call.call_id != call_id:
                return False
            self.call.status = CALL_ACTIVE
            self.call.connected_at = now_ms()
            return True

    def finish_call(self, status: str, call_id: str = "") -> Optional[CallSession]:
        """Move the current call to a terminal state and keep it for the log."""
        with self._lock:
            session = self.call
            if session is None:
                return None
            if call_id and session.call_id and session.call_id != call_id:
                return None
            session.status = status
            session.ended_at = now_ms()
            if status == CALL_MISSED:
                self.missed_calls.insert(0, session)
                del self.missed_calls[10:]
            self.call = None
            return session

    def record_missed(self, session: CallSession) -> None:
        with self._lock:
            if any(c.call_id == session.call_id for c in self.missed_calls):
                return
            session.status = CALL_MISSED
            self.missed_calls.insert(0, session)
            del self.missed_calls[10:]

    def load_missed_calls(self) -> List[CallSession]:
        from .api import api

        calls = api.missed_calls()
        with self._lock:
            self.missed_calls = calls[:10]
            return list(self.missed_calls)

    def clear_missed_calls(self) -> None:
        with self._lock:
            self.missed_calls = []

    # -- private chat ------------------------------------------------------

    def conversation_key(self, peer_id: str) -> str:
        return f"private:{peer_id}"

    def get_messages(self, peer_id: str) -> List[Message]:
        with self._lock:
            return list(self.private_messages.get(peer_id, []))

    def _merge_local_history(
        self, conversation_id: str, history: List[Message]
    ) -> List[Message]:
        """Append locally stored messages the relay did not return.

        The local database is the only permanent message store. The server has
        no message database; at most it forwards a short-lived relay envelope.
        Messages are de-duplicated by id, merged chronologically, and capped
        like any other history page.
        """
        try:
            records = local_db.get_messages(conversation_id)
        except Exception:  # noqa: BLE001 - local storage is an enhancement
            return history
        if not records:
            return history

        from . import media_markers

        local_by_id: Dict[str, Dict[str, Any]] = {}
        for record in records:
            mid = str(record.get("message_id") or "")
            if mid:
                local_by_id[mid] = record

        merged = list(history)
        seen = {m.message_id for m in merged if m.message_id}

        # Overlay local-only extras (reactions/read state) onto server messages
        # when the server copy is missing them.
        for message in merged:
            mid = str(getattr(message, "message_id", "") or "")
            rec = local_by_id.get(mid)
            if not rec:
                continue
            extra = rec.get("extra")
            if isinstance(extra, str):
                try:
                    extra = json.loads(extra)
                except Exception:
                    extra = {}
            if not isinstance(extra, dict):
                extra = {}
            local_reactions = extra.get("reactions")
            if isinstance(local_reactions, str):
                try:
                    local_reactions = json.loads(local_reactions)
                except Exception:
                    local_reactions = None
            if isinstance(local_reactions, dict) and not getattr(message, "reactions", None):
                normalized: Dict[str, list] = {}
                for k, v in local_reactions.items():
                    if isinstance(v, list):
                        normalized[str(k)] = [str(u) for u in v]
                if normalized:
                    message.reactions = normalized
            if not getattr(message, "sender_avatar", ""):
                message.sender_avatar = str(extra.get("senderAvatar") or extra.get("sender_avatar") or "")
            if not getattr(message, "sender_display_name", ""):
                message.sender_display_name = str(extra.get("senderDisplayName") or extra.get("sender_display_name") or "")

        for record in records:
            message_id = str(record.get("message_id") or "")
            if not message_id or message_id in seen:
                continue
            try:
                message = _message_from_local(record)
                self._cache_message_sender(message)
            except Exception:  # noqa: BLE001 - skip an unreadable row
                continue
            try:
                media_markers.hydrate(message)
            except Exception:  # noqa: BLE001
                pass
            merged.append(message)
            seen.add(message_id)
        merged.sort(key=lambda m: m.timestamp or 0)
        return merged[-MAX_MESSAGES_PER_CHAT:]

    def _persist_private_history(self, peer_id: str, history: List[Message]) -> None:
        """Write relay-delivered messages into SQLite.

        Only locally composed/synced rows and short-lived relay envelopes reach
        the server. Persisting them here keeps device sync able to export the
        complete local history without treating the server as a database.
        """
        if not peer_id or not history:
            return
        try:
            local_db.ensure_connected()
            conversation_id = peer_id
            for message in history:
                self._cache_message_sender(message)
                if not message.message_id:
                    continue
                local_db.save_message(
                    conversation_id=conversation_id,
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
                        "stickerId": message.sticker_id,
                        "packId": message.pack_id,
                        "stickerEmoji": message.sticker_emoji,
                        "senderDisplayName": message.sender_display_name,
                        "senderAvatar": message.sender_avatar,
                        "senderTags": message.sender_tags,
                        "senderRole": message.sender_role,
                    },
                )
        except Exception:  # noqa: BLE001 - local storage is an enhancement
            pass

    def load_private_messages(self, peer_id: str) -> List[Message]:
        from . import media_markers
        from .api import api

        ok, history = api.fetch_messages(peer_id, limit=100)
        if ok:
            self._persist_private_history(peer_id, history)
        for message in history:
            media_markers.hydrate(message)
        if not ok:
            # A failed fetch must not erase what we already hold. The old code
            # assigned unconditionally, and because the API returns [] on error
            # that blanked the conversation, so a flaky connection showed
            # "No messages yet" over messages the user could already see.
            with self._lock:
                cached = list(self.private_messages.get(peer_id, []))
            return self._merge_local_history(peer_id, cached)
        merged = self._merge_local_history(peer_id, history)
        with self._lock:
            self.private_messages[peer_id] = merged
            return list(merged)

    def append_private_message(self, peer_id: str, message: Message) -> None:
        self._cache_message_sender(message)
        with self._lock:
            bucket = self.private_messages.setdefault(peer_id, [])
            # A forwarded message is written locally from the send response and
            # can also arrive in a later history page; the id makes that a
            # duplicate, not a second bubble.
            if message.message_id and any(
                m.message_id == message.message_id for m in bucket
            ):
                return
            bucket.append(message)
            if len(bucket) > MAX_MESSAGES_PER_CHAT:
                del bucket[: len(bucket) - MAX_MESSAGES_PER_CHAT]

    def mark_media_resolved(self, media_id: str) -> None:
        """Clear the pending-approval flag on every copy of a media item."""
        if not media_id:
            return
        with self._lock:
            buckets = list(self.private_messages.values()) + list(
                self.group_messages.values()
            )
            for bucket in buckets:
                for message in bucket:
                    attachment = getattr(message, "attachment", None)
                    if attachment is not None and attachment.media_id == media_id:
                        message.pending_requests = False

    def update_private_message(self, peer_id: str, message_id: str, **fields: Any) -> None:
        with self._lock:
            for message in self.private_messages.get(peer_id, []):
                if message.message_id == message_id:
                    for key, value in fields.items():
                        setattr(message, key, value)
                    return

    def remove_private_message(self, message_id: str) -> None:
        """Drop a deleted message from every private conversation."""
        if not message_id:
            return
        with self._lock:
            for bucket in self.private_messages.values():
                bucket[:] = [m for m in bucket if m.message_id != message_id]
        try:
            local_db.delete_message(message_id)
        except Exception:  # noqa: BLE001 - local storage is an enhancement
            pass

    def find_attachment(self, media_id: str):
        """Locate an already-loaded attachment by media id, if any."""
        if not media_id:
            return None
        with self._lock:
            buckets = list(self.private_messages.values()) + list(self.group_messages.values())
            for bucket in buckets:
                for message in bucket:
                    attachment = getattr(message, "attachment", None)
                    if attachment is not None and attachment.media_id == media_id:
                        return attachment
        return None

    def clear_private_messages(self, peer_id: str) -> None:
        with self._lock:
            self.private_messages.pop(peer_id, None)
            self.unread.pop(self.conversation_key(peer_id), None)
        try:
            local_db.delete_conversation_messages(peer_id)
        except Exception:  # noqa: BLE001 - local storage is an enhancement
            pass

    def bump_unread(self, peer_id: str) -> None:
        key = self.conversation_key(peer_id)
        with self._lock:
            self.unread[key] = self.unread.get(key, 0) + 1

    def clear_unread(self, peer_id: str) -> None:
        with self._lock:
            self.unread.pop(self.conversation_key(peer_id), None)

    def unread_for(self, peer_id: str) -> int:
        with self._lock:
            return self.unread.get(self.conversation_key(peer_id), 0)

    # -- groups ------------------------------------------------------------

    def get_group_messages(self, group_id: str) -> List[Message]:
        with self._lock:
            return list(self.group_messages.get(group_id, []))

    def load_group_messages(self, group_id: str) -> List[Message]:
        from . import media_markers
        from .api import api

        ok, history = api.fetch_group_messages(group_id, limit=100)
        for message in history:
            media_markers.hydrate(message)
        if not ok:
            # Same as load_private_messages: a failed fetch keeps what we have.
            with self._lock:
                cached = list(self.group_messages.get(group_id, []))
            return self._merge_local_history(group_id, cached)
        merged = self._merge_local_history(group_id, history)
        with self._lock:
            self.group_messages[group_id] = merged
            return list(merged)

    def append_group_message(self, group_id: str, message: Message) -> None:
        with self._lock:
            bucket = self.group_messages.setdefault(group_id, [])
            if message.message_id and any(
                m.message_id == message.message_id for m in bucket
            ):
                return
            bucket.append(message)
            if len(bucket) > MAX_MESSAGES_PER_CHAT:
                del bucket[: len(bucket) - MAX_MESSAGES_PER_CHAT]
            self.unread.pop(f"group:{group_id}", None)

    def remove_group_message(self, group_id: str, message_id: str) -> None:
        """Drop a deleted message from a group conversation."""
        if not message_id:
            return
        with self._lock:
            bucket = self.group_messages.get(group_id, [])
            bucket[:] = [m for m in bucket if m.message_id != message_id]
        try:
            local_db.delete_message(message_id)
        except Exception:  # noqa: BLE001 - local storage is an enhancement
            pass

    def clear_group_messages(self, group_id: str) -> None:
        with self._lock:
            self.group_messages.pop(group_id, None)
            self.unread.pop(f"group:{group_id}", None)
        try:
            local_db.delete_conversation_messages(group_id)
        except Exception:  # noqa: BLE001 - local storage is an enhancement
            pass

    def bump_group_unread(self, group_id: str) -> None:
        key = f"group:{group_id}"
        with self._lock:
            self.unread[key] = self.unread.get(key, 0) + 1

    def unread_for_group(self, group_id: str) -> int:
        with self._lock:
            return self.unread.get(f"group:{group_id}", 0)

    def load_groups(self) -> List[Group]:
        from .api import api

        groups = api.get_groups()
        with self._lock:
            self.groups = groups
        # The server emits most group lifecycle events to the `group:<id>`
        # Socket.IO room, so subscribe to every group we belong to. Group
        # messages themselves are also delivered to the member user rooms,
        # but joining makes promotions, picture/name changes and vote events
        # arrive in real time.
        self.join_group_rooms()
        return groups

    def drop_group(self, group_id: str) -> None:
        """Forget a group that was deleted or that we were removed from."""
        with self._lock:
            self.groups = [g for g in self.groups if getattr(g, "group_id", "") != group_id]
            self.group_messages.pop(group_id, None)
            self.group_members.pop(group_id, None)
            self.unread.pop(f"group:{group_id}", None)

    def join_group_rooms(self) -> None:
        from .socket_client import socket_client

        with self._lock:
            group_ids = [getattr(g, "group_id", "") for g in self.groups]
        for group_id in group_ids:
            if group_id:
                try:
                    socket_client.join_group(group_id)
                except Exception:  # noqa: BLE001 - realtime is best effort
                    pass

    def load_rooms(self, query: str = "") -> List[Room]:
        """Every public room, newest message count first, as the server sorts them."""
        from .api import api

        ok, data = api.get_rooms(query)
        rooms = [
            Room.from_dict(record, config.current_user_id())
            for record in (unwrap_list(data, "rooms", "channels") if ok else [])
            if record
        ]
        with self._lock:
            self.rooms = rooms
        return rooms

    def load_featured_rooms(self) -> List[Room]:
        from .api import api

        ok, data = api.get_featured_rooms()
        rooms = [
            Room.from_dict(record, config.current_user_id())
            for record in (unwrap_list(data, "rooms", "channels") if ok else [])
            if record
        ]
        with self._lock:
            self.featured_rooms = rooms
        return rooms

    def load_room_messages(self, room_id: str) -> List[Message]:
        from .api import api
        from . import media_markers

        ok, data = api.get_room_messages(room_id)
        if not ok:
            return []
        raw = unwrap_list(data, "messages")
        messages = [Message.from_dict(record, config.current_user_id()) for record in raw]
        for message in messages:
            media_markers.hydrate(message)
        return messages

    def find_room(self, room_id: str) -> Optional[Room]:
        with self._lock:
            for room in self.rooms:
                if room.room_id == room_id:
                    return room
        return None

    # -- deprecated channel aliases ----------------------------------------

    def load_channels(self, query: str = "") -> List[Room]:
        """Deprecated: use :meth:`load_rooms`."""
        return self.load_rooms(query)

    def load_featured_channels(self) -> List[Room]:
        """Deprecated: use :meth:`load_featured_rooms`."""
        return self.load_featured_rooms()

    def load_channel_messages(self, channel_id: str) -> List[Message]:
        """Deprecated: use :meth:`load_room_messages`."""
        return self.load_room_messages(channel_id)

    def find_channel(self, channel_id: str) -> Optional[Room]:
        """Deprecated: use :meth:`find_room`."""
        return self.find_room(channel_id)

    def find_group(self, group_id: str) -> Optional[Group]:
        with self._lock:
            for group in self.groups:
                if group.group_id == group_id:
                    return group
        return None

    def load_group_members(self, group_id: str) -> List[GroupMember]:
        from .api import api

        members = api.get_group_members(group_id)
        if not members:
            group = self.find_group(group_id)
            members = group.members if group else []
        with self._lock:
            self.group_members[group_id] = members
            group = self.find_group(group_id)
            if group:
                group.members = members
        # The members endpoint carries a stored ``displayedStatus`` that is
        # almost always stale ("offline" even for people who are connected).
        # Fetch the live batch here so "N/M online" and member rows are correct
        # the first time they are drawn.
        try:
            self.refresh_presence([m.user_id for m in members if m.user_id])
        except Exception:  # noqa: BLE001 - presence is decoration, never fatal
            pass
        return members

    def get_group_members(self, group_id: str) -> List[GroupMember]:
        with self._lock:
            return list(self.group_members.get(group_id, []))

    # -- friends -----------------------------------------------------------

    def load_friends(self) -> List[User]:
        from .api import api

        ok, data = api.get_friends()
        if ok:
            friends = [User.from_dict(f) for f in unwrap_list(data, "friends", "users")]
            local_db.replace_friends([f.user_id for f in friends if f.user_id])
            for friend in friends:
                try:
                    local_db.upsert_contact_profile(
                        friend.user_id,
                        username=friend.username,
                        display_name=friend.display_name,
                        avatar=friend.avatar,
                        bio=friend.bio,
                        pronouns=friend.pronouns,
                        banner=friend.banner,
                        role=friend.role,
                        tags=friend.tags,
                        status=friend.status,
                        last_seen=getattr(friend, "last_seen", ""),
                    )
                except Exception:  # noqa: BLE001 - local storage is an enhancement
                    pass
            with self._lock:
                self.friends = friends
        else:
            # A failed refresh must not erase this device's verified friends.
            # Keep the in-memory list first, then fall back to the local store
            # on a cold offline start.
            with self._lock:
                friends = list(self.friends)
            if not friends:
                friends = self._friends_from_local_db()
                with self._lock:
                    self.friends = friends

        # Presence is a second, batched request for the whole friend list so
        # rows do not render a confident "offline" before their status arrives.
        ids = [f.user_id for f in friends if f.user_id]
        if ids:
            try:
                self.refresh_presence(ids)
            except Exception:  # noqa: BLE001 - presence is decoration, never fatal
                pass
        return friends

    def conversation_peers(self) -> List[User]:
        """Friends we may chat with, most recent conversation first.

        Private chat is friends-only. Local history for a removed or unknown
        peer is deliberately hidden instead of offered as a conversation the
        user is not allowed to continue.
        """
        with self._lock:
            friends = list(self.friends)
            known = {user.user_id for user in friends}

        # Include verified friends whose profile cache is missing; the local
        # friend table is per account and survives an offline restart.
        try:
            persisted_ids = set(local_db.friend_ids())
        except Exception:  # noqa: BLE001 - local cache is an enhancement
            persisted_ids = set()
        for friend_id in persisted_ids:
            if friend_id and friend_id not in known:
                known.add(friend_id)
                friends.append(self.resolve_peer(friend_id))

        friends = [user for user in friends if user.user_id and user.user_id in known]

        def sort_key(user: User) -> tuple:
            messages = self.get_messages(user.user_id)
            last = messages[-1].timestamp if messages else 0
            return (last, self.unread_for(user.user_id), user.label.lower())

        return sorted(friends, key=sort_key, reverse=True)

    def load_requests(self) -> None:
        from .api import api

        incoming = api.incoming_requests()
        outgoing = api.outgoing_requests()
        if not incoming and not outgoing:
            combined = api.friend_requests()
            for request in combined:
                (outgoing if request.direction == "outgoing" else incoming).append(request)
        with self._lock:
            self.incoming_requests = incoming
            self.outgoing_requests = outgoing

    def find_friend(self, user_id: str) -> Optional[User]:
        with self._lock:
            for friend in self.friends:
                if friend.user_id == user_id:
                    return friend
        return None

    def is_friend(self, user_id: str) -> bool:
        """Whether private chat with ``user_id`` is allowed.

        The in-memory list is authoritative once loaded; the per-account local
        table keeps an offline cold start working. A raw id in a socket event
        therefore never grants access to a conversation.
        """
        peer_id = str(user_id or "")
        if not peer_id or peer_id == self.user.user_id:
            return False
        with self._lock:
            if any(friend.user_id == peer_id for friend in self.friends):
                return True
        try:
            return peer_id in set(local_db.friend_ids())
        except Exception:  # noqa: BLE001 - local cache is an enhancement
            return False

    def remove_friend_locally(self, friend_id: str) -> None:
        """Apply a removal immediately, before the next server refresh."""
        peer_id = str(friend_id or "")
        if not peer_id:
            return
        with self._lock:
            self.friends = [f for f in self.friends if f.user_id != peer_id]
            self.unread.pop(peer_id, None)
        try:
            local_db.remove_friend(peer_id)
        except Exception:  # noqa: BLE001 - local cache is an enhancement
            pass

    def avatar_for(self, user_id: str) -> str:
        """Best known profile picture for ``user_id``, or ``""``.

        Chat history does not repeat every sender's avatar, and a message row
        that only knows the sender id should still draw the picture the friend
        list (or a loaded group member list) already holds. Checking all three
        sources means private pictures work before the friend list refreshes
        and group pictures work even for members outside the friend list.
        """
        if not user_id:
            return ""
        with self._lock:
            if self.user.user_id == user_id:
                return self.user.avatar or ""
            for friend in self.friends:
                if friend.user_id == user_id:
                    return friend.avatar or ""
            for members in self.group_members.values():
                for member in members:
                    if member.user_id == user_id:
                        return member.avatar or ""
        try:
            cached = local_db.get_contact_profile(user_id)
            if cached and cached.get("avatar"):
                return str(cached["avatar"])
        except Exception:  # noqa: BLE001
            pass
        return ""

    # -- misc --------------------------------------------------------------

    def set_typing(self, conversation_id: str, active: bool = True) -> None:
        with self._lock:
            if active:
                # Expire on its own so a dropped "stop" frame cannot leave the
                # indicator stuck on forever.
                self.typing[conversation_id] = time.time() + 3.0
            else:
                self.typing.pop(conversation_id, None)

    def clear_typing(self, conversation_id: str) -> None:
        self.set_typing(conversation_id, False)

    def typing_now(self, conversation_id: str) -> bool:
        with self._lock:
            expiry = self.typing.get(conversation_id, 0)
            if expiry and expiry > time.time():
                return True
            self.typing.pop(conversation_id, None)
            return False

    def push_notification(self, title: str, body: str, kind: str = "") -> None:
        with self._lock:
            self.notifications.append(
                {"title": title, "body": body, "kind": kind, "at": time.time()}
            )
            if len(self.notifications) > MAX_NOTIFICATIONS:
                del self.notifications[:-MAX_NOTIFICATIONS]

    def is_online(self, user_id: str) -> bool:
        """Whether a user is connected right now.

        Kept as a bool for callers that only need a dot. The richer view -
        last seen, availability - is :meth:`presence_for`.
        """
        record = self.presence_for(user_id)
        if record is not None:
            return record.is_online
        return False

    def presence_for(self, user_id: str) -> Optional[Presence]:
        """The full presence record, or ``None`` if we have never asked.

        ``None`` is deliberately distinct from an offline record: it means
        "unknown", and a UI should not draw a definite offline state for a user
        it simply has not checked yet.
        """
        if not user_id:
            return None
        with self._lock:
            return self.presence.get(user_id)

    def presence_label(self, user_id: str) -> str:
        """A human label for a contact row, falling back to friend data."""
        record = self.presence_for(user_id)
        if record is not None:
            return record.presence_label
        return ""

    def set_presence(self, user_id: str, record: Presence) -> None:
        with self._lock:
            self.presence[user_id] = record

    def apply_presence_event(
        self, user_id: str, status: str, last_seen: Optional[str] = None
    ) -> None:
        """Fold a live ``presence:changed`` event into the stored record.

        The socket sends an event name rather than a status - "user.online",
        "user.away" - so the last dotted segment is taken and the caller does not
        have to know that. Some events also carry a ``lastSeen`` value (the
        offline broadcast does); when it is present it is more accurate than the
        previous record and is stored as-is. Without that, a live event would
        wipe the "5m ago" a user is otherwise entitled to see.
        """
        if not user_id:
            return
        cleaned = (status or "").strip().lower()
        cleaned = cleaned.rsplit(".", 1)[-1]        # "user.online" -> "online"
        cleaned = cleaned.removeprefix("user_")    # "user_online"  -> "online"
        # "idle"/"away"/"busy" still mean the client is connected; the
        # availability status is what differs, and it is kept in ``status``.
        online = cleaned in {"online", "available", "idle", "away", "busy", "dnd"}
        with self._lock:
            previous = self.presence.get(user_id)
            offline_seen = str(last_seen or "").strip()
            if online:
                seen = offline_seen or "Online now"
            elif offline_seen:
                seen = offline_seen
            else:
                seen = previous.last_seen if previous else ""
                # Going offline with no timestamp must not keep "Online now"
                # left over from the previous online record.
                if seen == "Online now":
                    seen = "Offline now"
            self.presence[user_id] = Presence(
                user_id=user_id,
                is_online=online,
                last_seen=seen,
                status=cleaned or ("online" if online else "offline"),
            )

    def load_self_profile(self, user_id: Optional[str] = None, data: Optional[dict] = None) -> Optional[User]:
        """Fetch the signed-in user's own profile and fold it into ``store.user``.

        This is what makes your own picture appear. ``/api/verify`` identifies
        you but deliberately returns no profile block, so without this the client
        knows your username and nothing else about how you should be drawn.

        ``user_id`` may be passed when the caller has just learned who it is -
        from a login or a verify response - and the store has not been updated
        with that yet. Leaving it out relies on ``store.user`` already knowing.
        """
        me = self.user
        target = user_id or me.user_id
        if not target:
            return None
        if data is None:
            from .api import api

            data = api.get_public_profile(target)
        if not data:
            return None
        if isinstance(data, dict) and ("profile" in data or "user" in data) and not any(
            key in data for key in ("avatar", "displayName", "username")
        ):
            data = data.get("profile") or data.get("user") or data
        if not me.user_id:
            me.user_id = target
        # The public profile is a projection, so only the fields it actually
        # carries are applied - a "Hidden" value must not blank what we know.
        avatar = data.get("avatar")
        if avatar:
            me.avatar = str(avatar)
        if data.get("displayName"):
            me.display_name = str(data["displayName"])
        if data.get("username"):
            me.username = str(data["username"])
        if data.get("role"):
            me.role = str(data["role"])
        if data.get("tags"):
            me.tags = [str(t) for t in data["tags"] if t]
        if data.get("status"):
            me.status = str(data["status"])
        if data.get("bio"):
            me.bio = str(data["bio"])
        if data.get("pronouns"):
            me.pronouns = str(data["pronouns"])
        if data.get("banner"):
            me.banner = str(data["banner"])
        try:
            local_db.upsert_contact_profile(
                target,
                username=me.username,
                display_name=me.display_name,
                avatar=me.avatar,
                bio=me.bio,
                pronouns=me.pronouns,
                banner=me.banner,
                role=me.role,
                tags=me.tags,
                status=me.status,
            )
        except Exception:  # noqa: BLE001
            pass
        return me

    def refresh_presence(self, user_ids: Optional[Iterable[str]] = None) -> int:
        """Fetch presence for ``user_ids`` (default: everyone we know).

        Returns how many records were stored. This is what makes a contact list
        show real presence instead of waiting for a socket event that may never
        come - previously nothing called the online-status endpoints at all, so
        every row read as offline until someone happened to come online.
        """
        from .api import api

        if user_ids is None:
            with self._lock:
                wanted = {u.user_id for u in self.friends if u.user_id}
                wanted |= set(self.private_messages)
                wanted |= set(self.presence)
                for members in self.group_members.values():
                    wanted |= {m.user_id for m in members if m.user_id}
            try:
                wanted |= set(local_db.private_conversation_ids())
            except Exception:  # noqa: BLE001 - local storage is an enhancement
                pass
            ids = sorted(wanted)
        else:
            ids = [str(u) for u in user_ids if u]
        if not ids:
            return 0
        raw = api.get_online_status_batch(ids)
        if not raw:
            return 0
        with self._lock:
            for user_id, payload in raw.items():
                record = Presence.from_dict(payload)
                record.user_id = record.user_id or user_id
                self.presence[user_id] = record
        return len(raw)


store = Store()
