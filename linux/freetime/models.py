"""Dataclasses mirroring the server payloads.

Every ``from_dict`` is deliberately tolerant: the FreeTime backend is not
consistent about key casing and about whether a collection comes back as a
bare JSON list or wrapped in an envelope, so every parser accepts both.
"""

from __future__ import annotations

import json
import re
import time
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional


def pick(data: Any, *keys: str, default: Any = None) -> Any:
    """Return the first present, non-``None`` key from ``keys``.

    A key may be a dotted path (``"profile.profileImageUrl"``). The server
    nests the picture URL inside the profile object rather than returning it
    at the top level, and a lookup that only tried top-level keys silently
    found nothing - so every avatar fell back to a monogram.
    """
    if not isinstance(data, dict):
        return default
    for key in keys:
        if key in data and data[key] is not None:
            return data[key]
    for key in keys:
        if "." not in key:
            continue
        current: Any = data
        for part in key.split("."):
            if not isinstance(current, dict) or part not in current:
                current = None
                break
            current = current[part]
        if current is not None:
            return current
    return default


# Every spelling the server and the Android client use for "this user's
# picture". Listed once so no call site can forget the nested form again.
AVATAR_KEYS = (
    "avatar",
    "avatarUrl",
    "profilePicture",
    "profilePictureUrl",
    "picture",
    "pictureUrl",
    "profileImageUrl",
    "profileImage",
    "profile.avatar",
    "profile.avatarUrl",
    "profile.profilePicture",
    "profile.profileImageUrl",
    "profile.profilePictureUrl",
    "profile.picture",
    "profile.pictureUrl",
    "settings.avatar",
)


def sender_avatar_of(data: Any) -> str:
    """The sender's picture from a message payload.

    Sender-scoped names are tried first so that a recipient-side avatar on the
    same record can never be mistaken for the sender's.
    """
    scoped = (
        "senderAvatar",
        "senderAvatarUrl",
        "sender.avatar",
        "sender.avatarUrl",
        "sender.profile.profileImageUrl",
        "sender.profile.avatar",
        "sender.profilePicture",
        "senderProfile.profileImageUrl",
    )
    value = pick(data, *scoped, default="")
    if isinstance(value, dict):
        value = pick(value, "imageUrl", "url", "profileImageUrl", default="")
    return str(value or "") or avatar_of(data)


def avatar_of(data: Any) -> str:
    """The best available avatar URL from any user-ish payload.

    ``profileImage`` is a nested object on the upload response rather than a
    string, so it is unwrapped rather than stringified.
    """
    value = pick(data, *AVATAR_KEYS, default="")
    if isinstance(value, dict):
        value = pick(value, "imageUrl", "url", "profileImageUrl", default="")
    return str(value or "")


def unwrap_list(payload: Any, *keys: str) -> List[Any]:
    """Pull a list out of a response that may or may not be enveloped."""
    preferred = tuple(k for k in keys if k)
    common = ("data", "result", "results", "messages", "items", "records", "posts", "response", "payload", "list")

    def _find(obj: Any, depth: int = 0) -> List[Any]:
        if depth > 5:
            return []
        if isinstance(obj, list):
            return obj
        if isinstance(obj, dict):
            for key in preferred + common:
                if key not in obj:
                    continue
                val = obj[key]
                if isinstance(val, list):
                    return val
                if isinstance(val, dict):
                    found = _find(val, depth + 1)
                    if found:
                        return found
            # last resort: scan values
            for val in obj.values():
                if isinstance(val, list):
                    return val
            for val in obj.values():
                if isinstance(val, dict):
                    found = _find(val, depth + 1)
                    if found:
                        return found
        return []

    return _find(payload)


def to_epoch_ms(value: Any) -> int:
    if isinstance(value, (int, float)):
        stamp = float(value)
        # Heuristic: values below ~1e12 are seconds, not milliseconds.
        return int(stamp * 1000) if stamp < 1e11 else int(stamp)
    if isinstance(value, str) and value:
        try:
            return to_epoch_ms(float(value))
        except ValueError:
            pass
        from datetime import datetime

        text = value.replace("Z", "+00:00")
        for parser in (datetime.fromisoformat,):
            try:
                return int(parser(text).timestamp() * 1000)
            except ValueError:
                continue
    return 0


GROUP_MENU_MEMBERS = "members"
GROUP_MENU_INVITE_CODE = "invite-code"
GROUP_MENU_INVITE_LINK = "invite-link"
GROUP_MENU_PICTURE = "picture"
GROUP_MENU_EDIT = "edit"
GROUP_MENU_CLEAR_HISTORY = "clear-history"
GROUP_MENU_DELETE = "delete"
GROUP_MENU_LEAVE = "leave"


@dataclass
class GroupMenuItem:
    """One entry in a group's context menu.

    The menu used to be a numbered list typed into the shared status strip, with
    the number keys captured globally while it was open - so typing a digit into
    any input could fire a group action. The action list now lives here, as data
    with a stable id, so a UI can present it however it likes and keybindings
    cannot collide with text entry.
    """

    action: str
    label: str
    destructive: bool = False


def group_menu_items(group: Any, user_id: str) -> List[GroupMenuItem]:
    """The actions available on a group, in display order.

    Admin-only actions are separated from the rest and marked destructive, so a
    UI can group them visually instead of presenting "Leave group" and "Delete
    group" as adjacent equals. A user who is not an admin never sees the admin
    actions at all.
    """
    is_admin = bool(getattr(group, "is_admin", None)) and group.is_admin(user_id)
    items = [
        GroupMenuItem(GROUP_MENU_MEMBERS, "Members"),
        GroupMenuItem(GROUP_MENU_INVITE_CODE, "Invite code"),
        GroupMenuItem(GROUP_MENU_INVITE_LINK, "Invite link"),
        GroupMenuItem(GROUP_MENU_PICTURE, "Group picture"),
    ]
    if is_admin:
        items += [
            GroupMenuItem(GROUP_MENU_EDIT, "Edit group"),
            GroupMenuItem(GROUP_MENU_CLEAR_HISTORY, "Clear-history vote"),
            GroupMenuItem(GROUP_MENU_DELETE, "Delete group", destructive=True),
        ]
    else:
        items.append(
            GroupMenuItem(GROUP_MENU_LEAVE, "Leave group", destructive=True)
        )
    return items


def to_display_stamp(value: Any) -> str:
    """Keep a last-seen value as the server sent it.

    The server formats last-seen itself - "5m ago", "Online now", "Hidden" -
    and applies the privacy rules before answering, so a value of "Hidden" means
    the viewer is not allowed to know. Running that through a timestamp parser
    throws the information away *and* the privacy decision with it: everything
    became 0, so no client could ever show a last-seen at all, and there was no
    way to tell "we may not know" from "they were never here".
    """
    if value in (None, ""):
        return ""
    if isinstance(value, (int, float)):
        stamp = to_epoch_ms(value)
        if not stamp:
            return ""
        seconds = max(0, int(now_ms() / 1000) - int(stamp / 1000))
        if seconds < 60:
            return "Just now"
        if seconds < 3600:
            return f"{seconds // 60}m ago"
        if seconds < 86400:
            return f"{seconds // 3600}h ago"
        return "Offline"
    return str(value).strip()


_RELATIVE_AGO = re.compile(
    r"^(?P<amount>\d+)\s*"
    r"(?P<unit>s|sec|secs|second|seconds|m|min|mins|minute|minutes|"
    r"h|hr|hrs|hour|hours|d|day|days)\s+ago$",
    re.IGNORECASE,
)


def _parse_stamp(raw: str) -> Optional[datetime]:
    """Parse the ISO timestamps the friends endpoint sends."""
    text = (raw or "").strip()
    if not text:
        return None
    if text.endswith(("Z", "z")):
        text = text[:-1] + "+00:00"
    parsed: Optional[datetime] = None
    try:
        parsed = datetime.fromisoformat(text)
    except ValueError:
        for pattern in (
            "%Y-%m-%dT%H:%M:%S.%f%z",
            "%Y-%m-%dT%H:%M:%S%z",
            "%Y-%m-%dT%H:%M:%S",
            "%Y-%m-%d %H:%M:%S",
            "%Y-%m-%d",
        ):
            try:
                parsed = datetime.strptime(text, pattern)
                break
            except ValueError:
                continue
    if parsed is None:
        return None
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    return parsed


def telegram_last_seen(value: Any, now: Optional[datetime] = None) -> str:
    """The "last seen …" line Telegram shows for an offline contact.

    Telegram never prints a bare "Offline" under a name: it says when the
    person was last around, and only falls back to "last seen recently" when
    the value is missing or hidden by privacy settings. The server answers in
    two shapes - a short relative stamp from the presence endpoint ("Just
    now", "5m ago", "3h ago", "Offline", "Hidden") and a raw ISO timestamp on
    the friends list - so both are understood here.
    """
    raw = str(value or "").strip()
    if not raw:
        return "last seen recently"
    lowered = raw.lower()
    if lowered in {"offline", "hidden", "unknown", "n/a", "recently", "online now"}:
        return "last seen recently"
    if lowered in {"just now", "now", "a moment ago", "moments ago"}:
        return "last seen just now"

    match = _RELATIVE_AGO.match(raw)
    if match:
        amount = int(match.group("amount"))
        unit = match.group("unit").lower()[0]
        if unit == "s":
            return "last seen just now"
        if unit == "m":
            if amount <= 0:
                return "last seen just now"
            return "last seen 1 minute ago" if amount == 1 else f"last seen {amount} minutes ago"
        if unit == "h":
            return "last seen 1 hour ago" if amount <= 1 else f"last seen {amount} hours ago"
        if amount <= 1:
            return "last seen yesterday"
        if amount < 7:
            return f"last seen {amount} days ago"
        return "last seen a long time ago"

    stamp = _parse_stamp(raw)
    if stamp is None:
        # Already a human phrase ("yesterday at 21:14") - do not double-prefix.
        return raw if lowered.startswith("last seen") else f"last seen {raw}"

    current = now or datetime.now(timezone.utc)
    if stamp.tzinfo is None:
        stamp = stamp.replace(tzinfo=timezone.utc)
    seconds = max(0.0, (current - stamp).total_seconds())
    if seconds < 60:
        return "last seen just now"
    if seconds < 3600:
        minutes = max(1, int(seconds // 60))
        return "last seen 1 minute ago" if minutes == 1 else f"last seen {minutes} minutes ago"

    local = stamp.astimezone()
    today = current.astimezone().date()
    day = local.date()
    clock = local.strftime("%H:%M")
    if day == today:
        return f"last seen at {clock}"
    if (today - day).days == 1:
        return f"last seen yesterday at {clock}"
    if (today - day).days < 7:
        return f"last seen on {local.strftime('%A')} at {clock}"
    return f"last seen on {local.strftime('%d %b %Y')}"


@dataclass
class User:
    user_id: str = ""
    username: str = ""
    display_name: str = ""
    email: str = ""
    bio: str = ""
    avatar: str = ""
    banner: str = ""
    status: str = "Available"
    pronouns: str = ""
    role: str = ""
    tags: List[str] = field(default_factory=list)
    badges: List[Dict[str, Any]] = field(default_factory=list)
    is_admin: bool = False
    is_moderator: bool = False
    is_online: bool = False
    last_seen: int = 0
    friend_id: str = ""

    @property
    def label(self) -> str:
        return self.display_name or self.username or ("Unknown user" if self.user_id else "")

    @property
    def is_system_admin(self) -> bool:
        return self.is_admin or self.role.upper() in {"ADMIN", "OWNER"}

    @property
    def is_system_moderator(self) -> bool:
        return self.is_moderator or self.role.upper() in {"MODERATOR", "MOD"}

    @classmethod
    def from_dict(cls, data: Any) -> "User":
        if isinstance(data, str):
            return cls(user_id=data, username=data)
        if not isinstance(data, dict):
            return cls()
        tags = pick(data, "tags", "interests", default=[]) or []
        if isinstance(tags, str):
            tags = [t.strip() for t in tags.split(",") if t.strip()]
        role = str(pick(data, "role", default="") or "")
        is_admin = bool(pick(data, "isAdmin", "is_admin", default=False)) or role.upper() in {"ADMIN", "OWNER"}
        is_mod = bool(pick(data, "isModerator", "is_moderator", default=False)) or role.upper() in {"MODERATOR", "MOD"}
        return cls(
            user_id=str(pick(data, "userId", "user_id", "_id", "id", "peerId", default="") or ""),
            username=str(pick(data, "username", "userName", "name", default="") or ""),
            display_name=str(pick(data, "displayName", "name", "username", default="") or ""),
            email=str(pick(data, "email", default="") or ""),
            bio=str(pick(data, "bio", "about", default="") or ""),
            avatar=avatar_of(data),
            banner=str(pick(data, "bannerUrl", "banner", "profileBanner", default="") or ""),
            status=str(pick(data, "status", "displayedStatus", "actualOnlineStatus", default="Available") or "Available"),
            pronouns=str(pick(data, "pronouns", default="") or ""),
            role=role,
            tags=[str(t) for t in tags if t],
            badges=[b for b in (pick(data, "badges", default=[]) or []) if isinstance(b, dict)],
            is_admin=is_admin,
            is_moderator=is_mod,
            is_online=bool(pick(data, "isOnline", "online", default=False)),
            last_seen=to_display_stamp(pick(data, "lastSeen", "lastSeenAt", default="")),
            friend_id=str(pick(data, "friendId", default="") or ""),
        )


@dataclass
class Presence:
    """One user's availability, as the server reports it.

    This exists because ``is_online`` alone is not enough to draw a contact
    list. The server returns three separate things - whether the user is
    connected, when they were last seen, and the availability status they set
    themselves - and a UI needs all three to show "online", "5m ago" and "away"
    rather than a single green or grey dot. The availability status is
    deliberately *not* derived from ``is_online``: a user can be connected and
    set to "busy", and that is not the same state.

    ``last_seen`` is kept as the server's own display string ("5m ago",
    "Online now", "Hidden") rather than a timestamp, because the server already
    does the relative formatting and applies the privacy rules - it returns the
    literal string "Hidden" when the viewer is not allowed to see it. Rendering
    from a raw timestamp here would leak the fact that a value exists and bypass
    that privacy decision.
    """

    user_id: str = ""
    is_online: bool = False
    last_seen: str = ""
    status: str = "offline"

    @property
    def is_hidden(self) -> bool:
        """True when the server withheld the last-seen value on privacy grounds."""
        return (self.last_seen or "").strip().lower() == "hidden"

    @property
    def presence_label(self) -> str:
        """A short label for a contact list, honouring the privacy rules.

        A hidden last-seen must not degrade into a timestamp, so nothing is
        invented for a user we are not allowed to observe.
        """
        if self.is_online:
            return "Online"
        if self.is_hidden:
            return "Offline"
        if self.last_seen:
            return self.last_seen
        return "Offline"

    @property
    def is_available(self) -> bool:
        """Online and not marked away/busy/offline."""
        return self.is_online and self.status.strip().lower() in {
            "", "online", "available",
        }

    @classmethod
    def from_dict(cls, data: Any) -> "Presence":
        if not isinstance(data, dict):
            return cls()
        return cls(
            user_id=str(pick(data, "userId", "id", "_id", default="") or ""),
            is_online=bool(pick(data, "isOnline", "online", default=False)),
            last_seen=str(pick(data, "lastSeen", default="") or ""),
            status=str(pick(data, "status", default="offline") or "offline").strip().lower(),
        )


@dataclass
class Room:
    """A broadcast room: anyone can subscribe, admins post and moderate.

    Distinct from :class:`Group` - membership is by subscription rather than
    invitation, and there are no private rooms. ``Channel`` remains available
    as a deprecated alias for older callers.
    """

    room_id: str = ""
    name: str = ""
    description: str = ""
    created_by: str = ""
    is_public: bool = True
    is_featured: bool = False
    is_subscribed: bool = False
    member_count: int = 0
    subscriber_count: int = 0
    message_count: int = 0
    admin_ids: List[str] = field(default_factory=list)
    members: List[GroupMember] = field(default_factory=list)
    created_at: int = 0

    @property
    def channel_id(self) -> str:
        """Deprecated alias for :attr:`room_id`."""
        return self.room_id

    @channel_id.setter
    def channel_id(self, value: str) -> None:
        self.room_id = str(value or "")

    @property
    def label(self) -> str:
        return self.name or self.room_id

    def is_admin(self, user_id: str = "") -> bool:
        return bool(user_id) and user_id in self.admin_ids

    @classmethod
    def from_dict(cls, data: Any, current_user_id: str = "") -> "Room":
        if not isinstance(data, dict):
            return cls()
        # Prefer the new spelling but still accept legacy server payloads.
        room_id = str(
            pick(data, "roomId", "channelId", "id", "_id", default="") or ""
        )
        members = [
            GroupMember.from_any(m)
            for m in (pick(data, "members", "memberList", default=[]) or [])
            if m
        ]
        admin_ids = [
            str(a)
            for a in (pick(data, "adminIds", "admins", default=[]) or [])
        ]
        # The members route marks admins per entry with isAdmin rather than
        # listing an adminIds array, so read the flag off the raw entries too.
        raw_entries = pick(data, "members", default=[]) or []
        for entry in raw_entries:
            if isinstance(entry, dict) and pick(entry, "isAdmin", default=False):
                member_id = str(pick(entry, "userId", "_id", "id", default="") or "")
                if member_id:
                    admin_ids.append(member_id)
        raw_members = pick(data, "members", default=None)
        subscribed = pick(data, "isSubscribed", "subscribed", "joined", default=None)
        if subscribed is None and isinstance(raw_members, list) and current_user_id:
            subscribed = any(
                str(pick(m, "userId", "_id", default="") or "")
                == current_user_id
                for m in raw_members
                if isinstance(m, dict)
            )
        return cls(
            room_id=room_id,
            name=str(
                pick(data, "roomName", "channelName", "name", "title", default="") or ""
            ),
            description=str(pick(data, "description", "topic", default="") or ""),
            created_by=str(
                pick(data, "createdBy", "creatorId", "ownerId", default="") or ""
            ),
            is_public=bool(pick(data, "isPublic", "is_public", default=True)),
            is_featured=bool(pick(data, "isFeatured", "featured", default=False)),
            is_subscribed=bool(subscribed),
            member_count=_int_of(pick(data, "memberCount", "subscriberCount", default=0)),
            subscriber_count=_int_of(
                pick(data, "subscriberCount", "memberCount", default=0)
            ),
            message_count=_int_of(pick(data, "messageCount", default=0)),
            admin_ids=list(dict.fromkeys(admin_ids)),
            members=members,
            created_at=_int_of(pick(data, "createdAt", default=0)),
        )


# Deprecated: old imports and isinstance checks keep resolving to the same class.
Channel = Room


def _int_of(value: Any) -> int:
    try:
        return int(value)
    except (TypeError, ValueError):
        return 0


@dataclass
class GroupMember:
    user_id: str = ""
    username: str = ""
    display_name: str = ""
    avatar: str = ""
    role: str = "USER"
    tags: List[str] = field(default_factory=list)
    status: str = "offline"
    joined_at: int = 0
    # Server-side hierarchy signals (parsed members endpoint payloads):
    # is_admin_members = the group's admins set (creator + promoted admins),
    # system role = the account role (USER/ADMIN/MODERATOR) on the server.
    is_admin_members: bool = False
    is_system_admin: bool = False
    is_system_moderator: bool = False

    @property
    def label(self) -> str:
        return self.display_name or self.username or ("Unknown user" if self.user_id else "")

    @property
    def is_admin(self) -> bool:
        return self.role.upper() in {"ADMIN", "OWNER"} or self.is_admin_members

    @property
    def is_moderator(self) -> bool:
        return (
            self.role.upper() in {"MODERATOR", "MOD"}
            or self.is_system_moderator
            or self.is_system_admin
        )

    # -- Android role hierarchy (GroupChatScreen.kt) -------------------------
    # Owner > Admin > Moderator > Member. The owner is whoever created the
    # group: the caller passes the group's creator id because the member
    # payload alone cannot distinguish the creator from promoted admins.
    def hierarchy_role(self, creator_id: str = "") -> str:
        """Return 'Owner' | 'Admin' | 'Moderator' | 'Member'."""
        if creator_id and self.user_id and self.user_id == creator_id:
            return "Owner"
        if self.is_admin:
            return "Admin"
        if self.is_moderator:
            return "Moderator"
        return "Member"

    def role_sort_key(self, creator_id: str = "") -> int:
        return {"Owner": 0, "Admin": 1, "Moderator": 2, "Member": 3}[
            self.hierarchy_role(creator_id)
        ]

    @classmethod
    def from_any(cls, data: Any) -> "GroupMember":
        if isinstance(data, str):
            return cls(user_id=data, username=data)
        if not isinstance(data, dict):
            return cls()
        tags = pick(data, "tags", default=[]) or []
        if isinstance(tags, str):
            tags = [t.strip() for t in tags.split(",") if t.strip()]
        return cls(
            user_id=str(pick(data, "userId", "user_id", "_id", "id", "memberId", default="") or ""),
            username=str(pick(data, "username", "name", default="") or ""),
            display_name=str(pick(data, "displayName", "name", "username", default="") or ""),
            avatar=avatar_of(data),
            role=str(pick(data, "role", default="USER") or "USER"),
            tags=[str(t) for t in tags if t],
            status=str(pick(data, "displayedStatus", "status", default="offline") or "offline"),
            joined_at=to_epoch_ms(pick(data, "joinedAt", default=0)),
            is_admin_members=bool(pick(data, "isAdmin", "isGroupAdmin", default=False)),
            is_system_admin=bool(pick(data, "isSystemAdmin", default=False)),
            is_system_moderator=bool(pick(data, "isSystemModerator", default=False)),
        )


@dataclass
class Group:
    group_id: str = ""
    name: str = ""
    description: str = ""
    avatar: str = ""
    creator_id: str = ""
    creator_username: str = ""
    is_private: bool = False
    is_active: bool = True
    members: List[GroupMember] = field(default_factory=list)
    admins: List[str] = field(default_factory=list)
    member_count: int = 0
    message_count: int = 0
    invite_code: str = ""
    invite_link: str = ""
    created_at: int = 0

    @classmethod
    def from_dict(cls, data: Any) -> "Group":
        if not isinstance(data, dict):
            return cls()
        members = [GroupMember.from_any(m) for m in (pick(data, "members", default=[]) or [])]
        admins = [str(a) for a in (pick(data, "admins", "adminIds", default=[]) or [])]
        return cls(
            group_id=str(pick(data, "groupId", "_id", "id", default="") or ""),
            name=str(pick(data, "name", "groupName", "title", default="") or "Unnamed group"),
            description=str(pick(data, "description", "groupDescription", default="") or ""),
            avatar=avatar_of(data),
            creator_id=str(pick(data, "creatorId", "createdBy", default="") or ""),
            # The owner's name arrives under several spellings depending on the
            # endpoint. ``pick`` understands dotted paths, so the nested
            # creator/owner objects are handled here too.
            creator_username=str(
                pick(
                    data,
                    "creatorUsername",
                    "creatorName",
                    "ownerUsername",
                    "ownerName",
                    "creator.username",
                    "owner.username",
                    default="",
                )
                or ""
            ),
            is_private=bool(pick(data, "isPrivate", default=False)),
            is_active=bool(pick(data, "isActive", default=True)),
            members=members,
            admins=admins,
            member_count=int(pick(data, "memberCount", default=len(members)) or 0),
            message_count=int(pick(data, "messageCount", default=0) or 0),
            invite_code=str(pick(data, "inviteCode", "webInviteCode", default="") or ""),
            invite_link=str(pick(data, "inviteLink", "webInviteLink", default="") or ""),
            created_at=to_epoch_ms(pick(data, "createdAt", default=0)),
        )

    def is_admin(self, user_id: str) -> bool:
        if not user_id:
            return False
        if self.creator_id and self.creator_id == user_id:
            return True
        if user_id in self.admins:
            return True
        return any(m.user_id == user_id and m.is_admin for m in self.members)


@dataclass
class Attachment:
    media_id: str = ""
    file_name: str = ""
    mime_type: str = ""
    size: int = 0
    encryption_key: str = ""
    share_mode: str = "protected"     # "protected" | "public"
    encrypted: bool = True

    @property
    def is_image(self) -> bool:
        """True when the attachment is a raster/vector image safe to render inline.

        Accepts MIME types like ``image/jpeg`` as well as the looser ``image``
        some servers send, and falls back to checking the file extension so
        pictures that arrive without a MIME type still render inline.
        """
        mt = (self.mime_type or "").lower()
        if mt.startswith("image") or mt in {"image", "image/*"}:
            return True
        return self.file_name.lower().endswith(
            (".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".svg", ".tiff")
        )

    @property
    def is_video(self) -> bool:
        """True when the attachment is a playable video.

        Desktop messages may carry the loose ``video`` kind from Android as
        well as a full ``video/mp4`` MIME type, so both are accepted.
        """
        mt = (self.mime_type or "").lower()
        if mt == "video" or mt.startswith("video/"):
            return True
        return self.file_name.lower().endswith(
            (".mp4", ".mov", ".mkv", ".avi", ".webm", ".m4v", ".wmv", ".flv")
        )

    @property
    def is_gif(self) -> bool:
        """True when this attachment should play as an animated GIF.

        The server often reports ``image`` instead of ``image/gif`` for GIF
        uploads, so the file extension is the reliable signal.
        """
        mt = (self.mime_type or "").lower()
        return mt.startswith("image/gif") or self.file_name.lower().endswith(".gif")


@dataclass
class Message:
    message_id: str = ""
    sender_id: str = ""
    recipient_id: str = ""
    content: str = ""
    timestamp: int = 0
    sender_username: str = ""
    sender_display_name: str = ""
    sender_avatar: str = ""
    sender_tags: List[str] = field(default_factory=list)
    sender_role: str = ""
    sender_is_admin: bool = False
    sender_is_moderator: bool = False
    is_group: bool = False
    group_id: str = ""
    status: str = "delivered"         # pending | delivered | failed
    reactions: Dict[str, List[str]] = field(default_factory=dict)
    reply_to_message_id: str = ""
    reply_to_username: str = ""
    reply_to_text: str = ""
    attachment: Optional[Attachment] = None
    pending_requests: bool = False
    # Sticker messages carry the identifier of the sticker plus its optional
    # pack/emoji metadata. Kept separate from ``attachment``: stickers are
    # served by the sticker endpoints, not the protected media pipeline.
    sticker_id: str = ""
    pack_id: str = ""
    sticker_emoji: str = ""

    @classmethod
    def from_dict(cls, data: Any, current_user_id: str = "") -> "Message":
        if not isinstance(data, dict):
            return cls()
        reaction_map = pick(data, "reactions", default={}) or {}
        if isinstance(reaction_map, str):
            # The phone stores reactions as a JSON object string in SQLite and
            # the sync bundle preserves that shape.
            try:
                reaction_map = json.loads(reaction_map)
            except (TypeError, ValueError):
                reaction_map = {}
        normalized: Dict[str, List[str]] = {}
        if isinstance(reaction_map, dict):
            for emoji, users in reaction_map.items():
                if isinstance(users, list):
                    normalized[str(emoji)] = [str(u) for u in users]
                elif isinstance(users, int):
                    normalized[str(emoji)] = []
        elif isinstance(reaction_map, list):
            # The live API returns [{"emoji": "👍", "userId": "..."}, …].
            for entry in reaction_map:
                if not isinstance(entry, dict):
                    continue
                emoji = str(entry.get("emoji") or "").strip()
                if not emoji:
                    continue
                users = normalized.setdefault(emoji, [])
                user_id = str(entry.get("userId") or "")
                if user_id and user_id not in users:
                    users.append(user_id)

        tags = pick(data, "senderTags", "tags", default=[]) or []
        if isinstance(tags, str):
            tags = [t.strip() for t in tags.split(",") if t.strip()]
        role = str(pick(data, "senderRole", "role", default="") or "")

        attachment = None
        media_id = str(pick(data, "mediaId", "media_id", "attachmentId", "fileId", default="") or "")
        media_name = str(pick(data, "mediaName", "fileName", "mediaFileName", "name", default="") or "")
        media_share = pick(data, "mediaShareMode", "shareMode", default=None)
        mime_type = str(pick(data, "mediaType", "mimeType", "contentType", "fileType", default="") or "")
        media_size = int(pick(data, "mediaSize", "fileSize", "size", default=0) or 0)
        nested = pick(data, "attachment", "media", "file", default=None)
        if isinstance(nested, dict):
            media_id = media_id or str(pick(nested, "mediaId", "media_id", "_id", "id", "attachmentId", "fileId", default="") or "")
            media_name = media_name or str(pick(nested, "fileName", "filename", "name", "mediaFileName", default="") or "")
            mime_type = mime_type or str(pick(nested, "mimeType", "mediaType", "contentType", "type", "fileType", default="") or "")
            media_size = media_size or int(pick(nested, "size", "mediaSize", "fileSize", default=0) or 0)
            if media_share is None:
                media_share = pick(nested, "mediaShareMode", "shareMode", default=None)
            if media_share is None and nested.get("isPublic") is True:
                media_share = "public"
        # list forms
        if not media_id:
            atts = pick(data, "attachments", "media", "files", default=None)
            if isinstance(atts, list) and atts and isinstance(atts[0], dict):
                a0 = atts[0]
                media_id = str(pick(a0, "mediaId", "media_id", "_id", "id", "attachmentId", "fileId", default="") or "")
                media_name = media_name or str(pick(a0, "fileName", "filename", "name", default="") or "")
                mime_type = mime_type or str(pick(a0, "mimeType", "mediaType", "contentType", "type", default="") or "")
                media_size = media_size or int(pick(a0, "size", "mediaSize", "fileSize", default=0) or 0)
                if media_share is None:
                    media_share = pick(a0, "mediaShareMode", "shareMode", default=("public" if a0.get("isPublic") else None))
        if media_id or media_name:
            file_name = media_name or "attachment"
            if not mime_type:
                import mimetypes
                mime_type = mimetypes.guess_type(file_name)[0] or ""
            share_mode = str(media_share or "protected")
            if share_mode.lower() in {"true", "1", "public"}:
                share_mode = "public"
            elif share_mode.lower() in {"false", "0", "private", "protected"}:
                share_mode = "protected"
            attachment = Attachment(
                media_id=media_id,
                file_name=file_name,
                mime_type=mime_type,
                size=media_size,
                share_mode=share_mode,
                encrypted=share_mode != "public",
            )

        timestamp = to_epoch_ms(pick(data, "timestamp", "createdAt", "time", default=0)) or int(time.time() * 1000)
        sender_id = str(pick(data, "senderId", "sender_id", "from", "userId", default="") or "")
        sticker = pick(data, "sticker", default=None)
        sticker_fields = sticker if isinstance(sticker, dict) else {}
        sticker_id = str(pick(data, "stickerId", "sticker_id", default="") or "")
        sticker_id = sticker_id or str(pick(sticker_fields, "stickerId", "id", default="") or "")
        pack_id = str(pick(data, "packId", "pack_id", default="") or "")
        pack_id = pack_id or str(pick(sticker_fields, "packId", "pack_id", default="") or "")
        sticker_emoji = str(pick(data, "stickerEmoji", "sticker_emoji", default="") or "")
        sticker_emoji = sticker_emoji or str(pick(sticker_fields, "emoji", default="") or "")

        return cls(
            message_id=str(pick(data, "messageId", "id", "_id", default="") or ""),
            sender_id=sender_id,
            # Room messages may carry the destination as roomId (new) or
            # channelId (legacy) instead of recipientId.
            recipient_id=str(
                pick(
                    data,
                    "recipientId",
                    "recipient_id",
                    "roomId",
                    "channelId",
                    "to",
                    default="",
                )
                or ""
            ),
            content=str(pick(data, "content", "text", "message", default="") or ""),
            timestamp=timestamp,
            sender_username=str(pick(data, "senderUsername", "senderName", "username", default="") or ""),
            sender_display_name=str(pick(data, "senderDisplayName", "displayName", default="") or ""),
            sender_avatar=sender_avatar_of(data),
            sender_tags=[str(t) for t in tags if t],
            sender_role=role,
            sender_is_admin=bool(pick(data, "senderIsAdmin", default=False)) or role.upper() in {"ADMIN", "OWNER"},
            sender_is_moderator=bool(pick(data, "senderIsModerator", default=False)) or role.upper() in {"MODERATOR", "MOD"},
            is_group=bool(pick(data, "isGroupMessage", "is_group", default=False)),
            group_id=str(pick(data, "groupId", "group_id", default="") or ""),
            reactions=normalized,
            reply_to_message_id=str(pick(data, "replyToMessageId", default="") or ""),
            reply_to_username=str(pick(data, "replyToUsername", default="") or ""),
            reply_to_text=str(pick(data, "replyToText", default="") or ""),
            attachment=attachment,
            pending_requests=bool(pick(data, "pendingRequests", default=False)),
            sticker_id=sticker_id,
            pack_id=pack_id,
            sticker_emoji=sticker_emoji,
        )

    @property
    def is_mine(self) -> bool:
        return bool(self.message_id)

    @property
    def author(self) -> str:
        return self.sender_display_name or self.sender_username or self.sender_id

    def reaction_summary(self) -> str:
        if not self.reactions:
            return ""
        parts = []
        for emoji, users in self.reactions.items():
            parts.append(f"{emoji} {len(users)}" if users else emoji)
        return "  ".join(parts)


@dataclass
class FriendRequest:
    request_id: str = ""
    sender_id: str = ""
    sender_username: str = ""
    sender_display_name: str = ""
    sender_avatar: str = ""
    status: str = "pending"          # pending | accepted | rejected | cancelled
    direction: str = "incoming"      # incoming | outgoing
    created_at: int = 0

    @property
    def author(self) -> str:
        return self.sender_display_name or self.sender_username or self.sender_id

    @classmethod
    def from_dict(cls, data: Any, direction: str = "incoming") -> "FriendRequest":
        if isinstance(data, str):
            return cls(request_id=data, sender_id=data, direction=direction)
        if not isinstance(data, dict):
            return cls()
        return cls(
            request_id=str(pick(data, "requestId", "_id", "id", "friendshipId", default="") or ""),
            sender_id=str(pick(data, "senderId", "from", "userId", "requesterId", default="") or ""),
            sender_username=str(pick(data, "senderUsername", "username", "fromUsername", default="") or ""),
            sender_display_name=str(pick(data, "senderDisplayName", "displayName", "name", default="") or ""),
            sender_avatar=sender_avatar_of(data),
            status=str(pick(data, "status", default="pending") or "pending"),
            direction=direction,
            created_at=to_epoch_ms(pick(data, "createdAt", "requestedAt", default=0)),
        )


@dataclass
class DownloadRequest:
    request_id: str = ""
    requester_id: str = ""
    requester_name: str = ""
    media_id: str = ""
    reason: str = ""
    requested_at: int = 0

    @classmethod
    def from_dict(cls, data: Any) -> "DownloadRequest":
        if not isinstance(data, dict):
            return cls()
        return cls(
            request_id=str(pick(data, "_id", "requestId", "id", default="") or ""),
            requester_id=str(pick(data, "requesterId", "userId", "from", default="") or ""),
            requester_name=str(pick(data, "requesterName", "username", "name", default="") or ""),
            media_id=str(pick(data, "mediaId", "media_id", default="") or ""),
            reason=str(pick(data, "reason", default="") or ""),
            requested_at=to_epoch_ms(pick(data, "requestedAt", "createdAt", default=0)),
        )


@dataclass
class Vote:
    vote_id: str = ""
    group_id: str = ""
    type: str = ""                  # clear-history | deletion
    status: str = "active"
    description: str = ""
    yes_count: int = 0
    no_count: int = 0
    required: int = 0
    created_at: int = 0

    @classmethod
    def from_dict(cls, data: Any) -> "Vote":
        if not isinstance(data, dict):
            return cls()
        return cls(
            vote_id=str(pick(data, "_id", "voteId", "id", default="") or ""),
            group_id=str(pick(data, "groupId", default="") or ""),
            type=str(pick(data, "type", "voteType", default="") or ""),
            status=str(pick(data, "status", default="active") or "active"),
            description=str(pick(data, "description", "reason", default="") or ""),
            yes_count=int(pick(data, "yesCount", "yes", "approveCount", default=0) or 0),
            no_count=int(pick(data, "noCount", "no", "rejectCount", default=0) or 0),
            required=int(pick(data, "requiredVotes", "required", default=0) or 0),
            created_at=to_epoch_ms(pick(data, "createdAt", default=0)),
        )


# ==========================================================================
# Calls
# ==========================================================================

# The server only accepts these two (POST /api/calls/initiate).
CALL_TYPE_AUDIO = "audio"
CALL_TYPE_VIDEO = "video"

# Call lifecycle, mirroring the `status` the server writes on the call record.
# The terminal client cannot carry a WebRTC media stream, so a call here is a
# signalling session: we ring, we connect the state machine, we log it - the
# voice itself needs a client with a real media stack.
CALL_IDLE = "idle"
CALL_OUTGOING = "outgoing"      # we called them, waiting on an answer
CALL_INCOMING = "incoming"      # they called us, ringing here
CALL_ACTIVE = "active"          # answered by both sides
CALL_ENDED = "ended"
CALL_REJECTED = "rejected"
CALL_MISSED = "missed"          # rang out with nobody there
CALL_FAILED = "failed"

LIVE_CALL_STATES = {CALL_OUTGOING, CALL_INCOMING, CALL_ACTIVE}


@dataclass
class CallSession:
    """One call, either ours or one we are being offered."""

    call_id: str = ""
    peer_id: str = ""
    peer_name: str = ""
    peer_avatar: str = ""
    call_type: str = CALL_TYPE_AUDIO
    status: str = CALL_IDLE
    direction: str = "outgoing"   # outgoing | incoming
    started_at: int = 0
    connected_at: int = 0
    ended_at: int = 0
    offer: Any = None

    @property
    def is_live(self) -> bool:
        return self.status in LIVE_CALL_STATES

    @property
    def duration_ms(self) -> int:
        """How long the call was actually connected, in ms."""
        if not self.connected_at:
            return 0
        end = self.ended_at or now_ms()
        return max(0, end - self.connected_at)

    def label(self) -> str:
        return self.peer_name or self.peer_id or "unknown"

    def describe(self) -> str:
        """One line of human state, for the status strip and toasts."""
        who = self.label()
        kind = "video" if self.call_type == CALL_TYPE_VIDEO else "audio"
        return {
            CALL_OUTGOING: f"Ringing {who}… ({kind})",
            CALL_INCOMING: f"Incoming {kind} call from {who}",
            CALL_ACTIVE: f"Connected to {who} ({kind})",
            CALL_ENDED: f"Call with {who} ended",
            CALL_REJECTED: f"{who} declined the call",
            CALL_MISSED: f"Missed call from {who}",
            CALL_FAILED: f"Call with {who} failed",
        }.get(self.status, f"Call with {who}")

    @classmethod
    def from_dict(cls, data: Any) -> "CallSession":
        if not isinstance(data, dict):
            return cls()
        # ``/api/calls/history`` returns each call already resolved from the
        # caller's point of view: otherUserId / otherUsername plus isOutgoing
        # and isMissed.  Prefer those over the raw caller/recipient ids, which
        # would otherwise make every incoming call look like it was placed by
        # the signed-in user.
        other_id = str(pick(data, "otherUserId", default="") or "")
        peer_id = other_id or str(
            pick(data, "recipientId", "peerId", "callerId", "userId", "from", default="") or ""
        )
        peer_name = str(
            pick(data, "otherUsername", "recipientName", "callerName", "callerUsername",
                 "peerName", "username", "name", default="") or ""
        )
        peer_avatar = str(
            pick(data, "otherUserAvatar", "recipientAvatar", "callerAvatar", default="") or ""
        ) or avatar_of(data)
        if data.get("isOutgoing") is True:
            direction = "outgoing"
        elif data.get("isIncoming") is True:
            direction = "incoming"
        else:
            direction = str(pick(data, "direction", default="outgoing") or "outgoing")
        status = str(pick(data, "status", default=CALL_IDLE) or CALL_IDLE)
        if data.get("isMissed") and status not in (CALL_REJECTED, CALL_ENDED, CALL_FAILED):
            status = CALL_MISSED
        return cls(
            call_id=str(pick(data, "callId", "call_id", "_id", "id", default="") or ""),
            peer_id=peer_id,
            peer_name=peer_name,
            peer_avatar=peer_avatar,
            call_type=str(pick(data, "callType", "call_type", default=CALL_TYPE_AUDIO) or CALL_TYPE_AUDIO),
            status=status,
            direction=direction,
            started_at=to_epoch_ms(pick(data, "createdAt", "startedAt", "timestamp", default=0)),
            connected_at=to_epoch_ms(pick(data, "answeredAt", "connectedAt", default=0)),
            ended_at=to_epoch_ms(pick(data, "endedAt", default=0)),
            offer=data.get("offer"),
        )

    @classmethod
    def from_incoming(cls, data: Any) -> "CallSession":
        """Build from the server's ``incomingCall`` socket payload."""
        session = cls.from_dict(data)
        session.direction = "incoming"
        session.status = CALL_INCOMING
        if not session.started_at:
            session.started_at = now_ms()
        return session

    def to_dict(self) -> Dict[str, Any]:
        """Snapshot for local persistence.

        Deliberately snake_case, matching :meth:`from_saved` - these two are a
        pair, and a config file written by one build has to be readable by the
        next.
        """
        return {
            "call_id": self.call_id,
            "peer_id": self.peer_id,
            "peer_name": self.peer_name,
            "peer_avatar": self.peer_avatar,
            "call_type": self.call_type,
            "status": self.status,
            "direction": self.direction,
            "started_at": self.started_at,
            "connected_at": self.connected_at,
            "ended_at": self.ended_at,
        }

    @classmethod
    def from_saved(cls, data: Dict[str, Any]) -> "CallSession":
        return cls(
            call_id=str(data.get("call_id") or ""),
            peer_id=str(data.get("peer_id") or ""),
            peer_name=str(data.get("peer_name") or ""),
            peer_avatar=str(data.get("peer_avatar") or ""),
            call_type=str(data.get("call_type") or CALL_TYPE_AUDIO),
            status=str(data.get("status") or CALL_IDLE),
            direction=str(data.get("direction") or "outgoing"),
            started_at=int(data.get("started_at") or 0),
            connected_at=int(data.get("connected_at") or 0),
            ended_at=int(data.get("ended_at") or 0),
        )


def now_ms() -> int:
    """Current wall-clock time in milliseconds, matching the models' stamps."""
    return int(time.time() * 1000)
