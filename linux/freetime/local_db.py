"""Local message storage: the device is the database.

Every message a user sends or receives is persisted locally in SQLite, so
messaging keeps working when the master server and every peer server are
offline.  The server becomes a *sync layer* rather than the source of truth.

Tables
------
messages       - every private/group/room message this device has seen
                   (persisted kind for rooms is still "channel")
outbox         - messages composed while offline, waiting to be delivered
peers          - known contacts with their last-seen timestamp
friends        - account-scoped friend ids last confirmed by the server
device_keys    - this device's identity key (used for sync auth)
sync_state     - per-peer watermark so a sync only transfers the delta
"""

from __future__ import annotations

import json
import sqlite3
import time
import uuid
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional

from . import config, crypto


def _db_path(account_id: str = "") -> Path:
    """Path of the message database for ``account_id``.

    History is per account: signing into a different account must never show
    the previous user's locally stored or synced conversations. The legacy
    unscoped ``messages.db`` is used until an account is known, and a
    sanitised account suffix is used afterwards.
    """
    base = Path(config.DATA_DIR)
    account = "".join(ch for ch in str(account_id or "") if ch.isalnum() or ch in "-_")[:64]
    name = f"messages-{account}.db" if account else "messages.db"
    return base / name


def _aad(conversation_id: str, sender_id: str) -> str:
    """Associated data for at-rest encryption, mirroring Android.

    Android calls ``encrypt(content, associatedData = "$chatId:$senderId")``;
    using the same binding means a row copied into another conversation (or
    attributed to another sender) fails authentication instead of decrypting.
    """
    return f"{conversation_id}:{sender_id}"


class LocalDB:
    """Per-user, per-device SQLite store."""

    def __init__(self) -> None:
        self._conn: Optional[sqlite3.Connection] = None
        self._lock = __import__("threading").Lock()
        self._account_id = ""

    def connect(self, account_id: str = "") -> None:
        path = _db_path(account_id)
        path.parent.mkdir(parents=True, exist_ok=True)
        self._conn = sqlite3.connect(str(path), check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        self._conn.execute("PRAGMA journal_mode=WAL")
        self._conn.execute("PRAGMA synchronous=NORMAL")
        self._account_id = str(account_id or "")
        self._create_tables()

    def use_account(self, account_id: str) -> None:
        """Point storage at ``account_id``'s database, reopening if needed.

        The client can be used by more than one account on the same machine.
        Keeping a separate file per account means local history and the
        conversations contributed to the sidebar cannot leak across users.
        """
        target = str(account_id or "")
        with self._lock:
            if target == self._account_id and self._conn is not None:
                return
            if self._conn is not None:
                try:
                    self._conn.close()
                except Exception:  # noqa: BLE001
                    pass
                self._conn = None
            self.connect(target)

    def ensure_connected(self) -> bool:
        """Open the account database lazily; return whether storage is usable.

        The UI asks for storage counters before login finishes in some startup
        paths. Without this, every count silently reported 0 because the
        singleton was never connected.
        """
        if self._conn is not None:
            return True
        try:
            self.connect(config.current_user_id())
            return self._conn is not None
        except Exception:  # noqa: BLE001 - storage is an enhancement
            return False

    def _create_tables(self) -> None:
        c = self._conn
        c.executescript(
            """
            CREATE TABLE IF NOT EXISTS messages (
                message_id   TEXT PRIMARY KEY,
                conversation_id TEXT NOT NULL,
                kind         TEXT NOT NULL,   -- private|group|channel
                sender_id    TEXT NOT NULL,
                sender_username TEXT,
                recipient_id TEXT,
                content      TEXT NOT NULL,
                timestamp    INTEGER NOT NULL,
                received_at  INTEGER NOT NULL,
                synced       INTEGER NOT NULL DEFAULT 0,
                device_id    TEXT,
                extra        TEXT
            );
            CREATE INDEX IF NOT EXISTS idx_msg_conv ON messages(conversation_id, timestamp);
            CREATE INDEX IF NOT EXISTS idx_msg_sender ON messages(sender_id);

            CREATE TABLE IF NOT EXISTS outbox (
                outbox_id    TEXT PRIMARY KEY,
                conversation_id TEXT NOT NULL,
                kind         TEXT NOT NULL,
                recipient_id TEXT NOT NULL,
                content      TEXT NOT NULL,
                created_at   INTEGER NOT NULL,
                attempts     INTEGER NOT NULL DEFAULT 0,
                last_attempt INTEGER,
                delivered    INTEGER NOT NULL DEFAULT 0,
                message_id   TEXT
            );
            CREATE INDEX IF NOT EXISTS idx_outbox_pending ON outbox(delivered, created_at);

            CREATE TABLE IF NOT EXISTS contact_profiles (
                user_id      TEXT PRIMARY KEY,
                username     TEXT NOT NULL DEFAULT '',
                display_name TEXT NOT NULL DEFAULT '',
                avatar       TEXT,
                bio          TEXT NOT NULL DEFAULT '',
                pronouns     TEXT NOT NULL DEFAULT '',
                banner       TEXT,
                role         TEXT NOT NULL DEFAULT '',
                tags         TEXT NOT NULL DEFAULT '[]',
                status       TEXT NOT NULL DEFAULT '',
                last_seen    TEXT NOT NULL DEFAULT '',
                updated_at   INTEGER NOT NULL DEFAULT 0
            );

            CREATE TABLE IF NOT EXISTS friends (
                friend_id    TEXT PRIMARY KEY,
                updated_at   INTEGER NOT NULL DEFAULT 0
            );

            CREATE TABLE IF NOT EXISTS peers (
                peer_id      TEXT PRIMARY KEY,
                username     TEXT,
                display_name TEXT,
                avatar       TEXT,
                last_seen    INTEGER,
                online       INTEGER NOT NULL DEFAULT 0,
                device_ids   TEXT
            );

            CREATE TABLE IF NOT EXISTS device_keys (
                device_id    TEXT PRIMARY KEY,
                public_key   TEXT,
                created_at   INTEGER NOT NULL,
                last_used    INTEGER
            );

            CREATE TABLE IF NOT EXISTS sync_state (
                peer_device_id TEXT PRIMARY KEY,
                last_sync_ts    INTEGER NOT NULL DEFAULT 0,
                last_sync_ok    INTEGER NOT NULL DEFAULT 0
            );

            CREATE TABLE IF NOT EXISTS conversations (
                conversation_id TEXT PRIMARY KEY,
                kind            TEXT NOT NULL,
                title           TEXT,
                last_message_ts INTEGER,
                unread_count    INTEGER NOT NULL DEFAULT 0
            );

            CREATE TABLE IF NOT EXISTS pending_deletions (
                deletion_id  TEXT PRIMARY KEY,
                kind         TEXT NOT NULL,      -- message|group_message|history
                target_id    TEXT NOT NULL,
                scope        TEXT NOT NULL DEFAULT '',
                extra        TEXT,
                created_at   INTEGER NOT NULL,
                attempts     INTEGER NOT NULL DEFAULT 0
            );
            CREATE INDEX IF NOT EXISTS idx_pending_deletions
                ON pending_deletions(created_at);
            """
        )
        # Additive upgrade for databases created before offline outbox metadata
        # existed. Never rebuild the live file.
        try:
            c.execute("ALTER TABLE outbox ADD COLUMN extra TEXT")
        except sqlite3.OperationalError:
            pass
        c.commit()

    # -- messages ----------------------------------------------------------

    def save_message(
        self,
        conversation_id: str,
        kind: str,
        message_id: str,
        sender_id: str,
        content: str,
        timestamp: int,
        sender_username: str = "",
        recipient_id: str = "",
        extra: Optional[Dict[str, Any]] = None,
        device_id: str = "",
    ) -> bool:
        """Insert a message; returns True if new, False if duplicate."""
        with self._lock:
            try:
                self._conn.execute(
                    """INSERT INTO messages
                       (message_id, conversation_id, kind, sender_id, sender_username,
                        recipient_id, content, timestamp, received_at, synced, device_id, extra)
                       VALUES (?,?,?,?,?,?,?,?,?,?,?,?)""",
                    (
                        message_id,
                        conversation_id,
                        kind,
                        sender_id,
                        sender_username,
                        recipient_id,
                        # AES-256-GCM at rest, bound to this conversation/sender.
                        crypto.encrypt_text(content, _aad(conversation_id, sender_id)),
                        timestamp,
                        int(time.time() * 1000),
                        0,
                        device_id,
                        json.dumps(extra or {}),
                    ),
                )
                self._conn.commit()
                return True
            except sqlite3.IntegrityError:
                return False

    def get_messages(
        self, conversation_id: str, limit: int = 200
    ) -> List[Dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                """SELECT * FROM messages
                   WHERE conversation_id = ?
                   ORDER BY timestamp DESC
                   LIMIT ?""",
                (conversation_id, limit),
            ).fetchall()
            # Fetch the newest page, then hand it back oldest-first for rendering.
            return [self._row_with_plaintext(r) for r in reversed(rows)]

    def get_all_messages(self, limit: int = 10000) -> List[Dict[str, Any]]:
        """Every stored message, oldest first (used by device sync/export)."""
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM messages ORDER BY timestamp ASC LIMIT ?", (limit,)
            ).fetchall()
            return [self._row_with_plaintext(r) for r in rows]

    def _row_with_plaintext(self, row: sqlite3.Row) -> Dict[str, Any]:
        record = dict(row)
        record["content"] = crypto.decrypt_text(
            str(record.get("content") or ""),
            _aad(str(record.get("conversation_id") or ""), str(record.get("sender_id") or "")),
        )
        return record

    def get_message_extra(self, message_id: str) -> Dict[str, Any]:
        """Return the local metadata blob for a message."""
        with self._lock:
            row = self._conn.execute(
                "SELECT extra FROM messages WHERE message_id = ?", (message_id,)
            ).fetchone()
        if not row:
            return {}
        try:
            extra = json.loads(row["extra"] or "{}")
        except (TypeError, ValueError):
            return {}
        return extra if isinstance(extra, dict) else {}

    def update_message_extra(self, message_id: str, updates: Dict[str, Any]) -> bool:
        """Merge event-only metadata into the device's local message record."""
        with self._lock:
            row = self._conn.execute(
                "SELECT extra FROM messages WHERE message_id = ?", (message_id,)
            ).fetchone()
            if not row:
                return False
            try:
                extra = json.loads(row["extra"] or "{}")
            except (TypeError, ValueError):
                extra = {}
            if not isinstance(extra, dict):
                extra = {}
            extra.update(updates)
            self._conn.execute(
                "UPDATE messages SET extra = ? WHERE message_id = ?",
                (json.dumps(extra), message_id),
            )
            self._conn.commit()
            return True

    def mark_conversation_read(self, conversation_id: str, sender_id: str) -> None:
        """Apply a conversation-wide read event to this device's own messages."""
        with self._lock:
            rows = self._conn.execute(
                "SELECT message_id, extra FROM messages WHERE conversation_id = ? AND sender_id = ?",
                (conversation_id, sender_id),
            ).fetchall()
            for row in rows:
                try:
                    extra = json.loads(row["extra"] or "{}")
                except (TypeError, ValueError):
                    extra = {}
                if not isinstance(extra, dict):
                    extra = {}
                extra["read"] = True
                extra["status"] = "read"
                self._conn.execute(
                    "UPDATE messages SET extra = ? WHERE message_id = ?",
                    (json.dumps(extra), row["message_id"]),
                )
            if rows:
                self._conn.commit()

    def get_all_conversations(self) -> List[Dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                """SELECT conversation_id, kind, title, last_message_ts, unread_count
                   FROM conversations
                   ORDER BY last_message_ts DESC"""
            ).fetchall()
            return [dict(r) for r in rows]

    def upsert_conversation(
        self, conversation_id: str, kind: str, title: str = ""
    ) -> None:
        with self._lock:
            self._conn.execute(
                """INSERT INTO conversations (conversation_id, kind, title, last_message_ts, unread_count)
                   VALUES (?,?,?,?,0)
                   ON CONFLICT(conversation_id) DO UPDATE SET
                       title = COALESCE(NULLIF(excluded.title, ''), title),
                       last_message_ts = MAX(last_message_ts, excluded.last_message_ts)""",
                (conversation_id, kind, title, int(time.time() * 1000)),
            )
            self._conn.commit()

    def private_conversation_ids(self) -> List[str]:
        """Peer ids that have locally stored private history.

        The chat sidebar is built from the friend list plus every known
        conversation. After a device sync the history can contain peers who
        are no longer friends (or never were), so the local database has to
        contribute those ids or the conversations would be unreachable.
        """
        with self._lock:
            rows = self._conn.execute(
                "SELECT DISTINCT conversation_id FROM messages WHERE kind = 'private'"
            ).fetchall()
            return [str(r["conversation_id"]) for r in rows if r["conversation_id"]]

    def delete_message(self, message_id: str) -> None:
        """Remove one message from local storage.

        Called when a message is deleted for this user, so a later history
        reload does not resurrect the row from the local database.
        """
        if not message_id:
            return
        with self._lock:
            self._conn.execute("DELETE FROM messages WHERE message_id = ?", (message_id,))
            self._conn.commit()

    def delete_conversation_messages(self, conversation_id: str) -> None:
        """Remove every locally stored message in a conversation."""
        if not conversation_id:
            return
        with self._lock:
            self._conn.execute(
                "DELETE FROM messages WHERE conversation_id = ?", (conversation_id,)
            )
            self._conn.commit()

    def conversation_count(self) -> int:
        if not self.ensure_connected():
            return 0
        with self._lock:
            return self._conn.execute("SELECT COUNT(*) FROM messages").fetchone()[0]

    def stored_message_count(self) -> int:
        """Messages physically stored on this device, including queued sends.

        Counts ``messages`` plus undelivered outbox rows that are not already
        represented by a message row, so a pending offline send is not reported
        twice after it is flushed to the server.
        """
        if not self.ensure_connected():
            return 0
        with self._lock:
            row = self._conn.execute(
                """SELECT
                     (SELECT COUNT(*) FROM messages) +
                     (SELECT COUNT(*) FROM outbox
                      WHERE delivered = 0
                        AND (message_id IS NULL OR message_id = ''
                             OR message_id NOT IN (SELECT message_id FROM messages)))
                   AS total"""
            ).fetchone()
            return int(row["total"] if row else 0)

    # -- outbox (offline queue) -------------------------------------------

    def queue_outgoing(
        self,
        conversation_id: str,
        kind: str,
        recipient_id: str,
        content: str,
        extra: Optional[Dict[str, Any]] = None,
    ) -> str:
        """Queue a message for delivery; returns the outbox id."""
        outbox_id = str(uuid.uuid4())
        with self._lock:
            self._conn.execute(
                """INSERT INTO outbox
                   (outbox_id, conversation_id, kind, recipient_id, content, created_at, delivered, message_id, extra)
                   VALUES (?,?,?,?,?,?,0,?,?)""",
                (
                    outbox_id,
                    conversation_id,
                    kind,
                    recipient_id,
                    crypto.encrypt_text(content, _aad(conversation_id, "")),
                    int(time.time() * 1000),
                    None,
                    json.dumps(extra or {}),
                ),
            )
            self._conn.commit()
        return outbox_id

    def pending_outbox(self) -> List[Dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                """SELECT * FROM outbox
                   WHERE delivered = 0
                   ORDER BY created_at ASC"""
            ).fetchall()
            records = []
            for row in rows:
                record = dict(row)
                record["content"] = crypto.decrypt_text(
                    str(record.get("content") or ""),
                    _aad(str(record.get("conversation_id") or ""), ""),
                )
                raw_extra = record.get("extra")
                if isinstance(raw_extra, str):
                    try:
                        record["extra"] = json.loads(raw_extra) or {}
                    except (TypeError, ValueError):
                        record["extra"] = {}
                else:
                    record["extra"] = raw_extra or {}
                records.append(record)
            return records

    def mark_outbox_delivered(self, outbox_id: str, message_id: str) -> None:
        with self._lock:
            self._conn.execute(
                """UPDATE outbox SET delivered = 1, message_id = ? WHERE outbox_id = ?""",
                (message_id, outbox_id),
            )
            self._conn.commit()

    def outbox_count(self) -> int:
        if not self.ensure_connected():
            return 0
        with self._lock:
            return self._conn.execute(
                "SELECT COUNT(*) FROM outbox WHERE delivered = 0"
            ).fetchone()[0]

    # -- offline deletions -------------------------------------------------

    def queue_deletion(
        self,
        kind: str,
        target_id: str,
        scope: str = "",
        extra: Optional[Dict[str, Any]] = None,
    ) -> str:
        """Remember a deletion performed locally while the server was offline."""
        if not target_id:
            return ""
        deletion_id = uuid.uuid4().hex
        if not self.ensure_connected():
            return ""
        with self._lock:
            self._conn.execute(
                """INSERT INTO pending_deletions
                   (deletion_id, kind, target_id, scope, extra, created_at, attempts)
                   VALUES (?,?,?,?,?,?,0)""",
                (
                    deletion_id,
                    kind,
                    target_id,
                    scope or "",
                    json.dumps(extra or {}),
                    int(time.time() * 1000),
                ),
            )
            self._conn.commit()
        return deletion_id

    def pending_deletions(self) -> List[Dict[str, Any]]:
        if not self.ensure_connected():
            return []
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM pending_deletions ORDER BY created_at ASC"
            ).fetchall()
        result: List[Dict[str, Any]] = []
        for row in rows:
            record = dict(row)
            raw_extra = record.get("extra")
            if isinstance(raw_extra, str):
                try:
                    record["extra"] = json.loads(raw_extra) or {}
                except (TypeError, ValueError):
                    record["extra"] = {}
            result.append(record)
        return result

    def remove_pending_deletion(self, deletion_id: str) -> None:
        if not deletion_id or not self.ensure_connected():
            return
        with self._lock:
            self._conn.execute(
                "DELETE FROM pending_deletions WHERE deletion_id = ?", (deletion_id,)
            )
            self._conn.commit()

    # -- offline contact profiles -----------------------------------------

    def upsert_contact_profile(self, user_id: str, **fields: Any) -> None:
        """Store the last known full profile, never clearing known fields."""
        if not user_id:
            return

        def value(name: str, default: Any = "") -> Any:
            new = fields.get(name)
            return default if new is None or new == "" else new

        with self._lock:
            old_row = self._conn.execute(
                "SELECT * FROM contact_profiles WHERE user_id = ?", (user_id,)
            ).fetchone()
            old = dict(old_row) if old_row else {}
            tags = fields.get("tags")
            if not tags:
                try:
                    tags = json.loads(str(old.get("tags") or "[]"))
                except (TypeError, ValueError):
                    tags = []
            self._conn.execute(
                """INSERT INTO contact_profiles
                   (user_id, username, display_name, avatar, bio, pronouns, banner,
                    role, tags, status, last_seen, updated_at)
                   VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                   ON CONFLICT(user_id) DO UPDATE SET
                    username = excluded.username,
                    display_name = excluded.display_name,
                    avatar = excluded.avatar,
                    bio = excluded.bio,
                    pronouns = excluded.pronouns,
                    banner = excluded.banner,
                    role = excluded.role,
                    tags = excluded.tags,
                    status = excluded.status,
                    last_seen = excluded.last_seen,
                    updated_at = excluded.updated_at""",
                (
                    user_id,
                    value("username", str(old.get("username") or "")),
                    value("display_name", str(old.get("display_name") or "")),
                    value("avatar", old.get("avatar")),
                    value("bio", str(old.get("bio") or "")),
                    value("pronouns", str(old.get("pronouns") or "")),
                    value("banner", old.get("banner")),
                    value("role", str(old.get("role") or "")),
                    json.dumps(tags or []),
                    value("status", str(old.get("status") or "")),
                    value("last_seen", str(old.get("last_seen") or "")),
                    int(time.time() * 1000),
                ),
            )
            self._conn.commit()

    def get_contact_profiles(self) -> Dict[str, Dict[str, Any]]:
        """Return every cached identity, parsed for offline lookups."""
        if not hasattr(self, "_conn") or self._conn is None:
            return {}
        with self._lock:
            rows = self._conn.execute("SELECT * FROM contact_profiles").fetchall()
        result: Dict[str, Dict[str, Any]] = {}
        for row in rows:
            record = dict(row)
            try:
                record["tags"] = json.loads(str(record.get("tags") or "[]"))
            except (TypeError, ValueError):
                record["tags"] = []
            result[str(record.get("user_id") or "")] = record
        return result

    def get_contact_profile(self, user_id: str) -> Dict[str, Any]:
        if not user_id:
            return {}
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM contact_profiles WHERE user_id = ?", (user_id,)
            ).fetchone()
        if not row:
            return {}
        record = dict(row)
        try:
            record["tags"] = json.loads(str(record.get("tags") or "[]"))
        except (TypeError, ValueError):
            record["tags"] = []
        return record

    # -- friend membership -------------------------------------------------

    def replace_friends(self, friend_ids: Iterable[str]) -> None:
        """Replace the cached friend list after a successful server refresh.

        Friendship decides who may open a private chat. It is cached per account
        so an offline start can still continue chats with known friends, but a
        failed/empty refresh never has to erase the last verified list.
        """
        if not self.ensure_connected():
            return
        ids: List[str] = []
        seen = set()
        for raw in friend_ids or []:
            friend_id = str(raw or "")
            if friend_id and friend_id not in seen:
                seen.add(friend_id)
                ids.append(friend_id)
        now = int(time.time() * 1000)
        with self._lock:
            self._conn.execute("DELETE FROM friends")
            self._conn.executemany(
                "INSERT INTO friends (friend_id, updated_at) VALUES (?,?)",
                [(friend_id, now) for friend_id in ids],
            )
            self._conn.commit()

    def add_friend(self, friend_id: str) -> None:
        if not friend_id or not self.ensure_connected():
            return
        with self._lock:
            self._conn.execute(
                "INSERT OR IGNORE INTO friends (friend_id, updated_at) VALUES (?,?)",
                (str(friend_id), int(time.time() * 1000)),
            )
            self._conn.commit()

    def remove_friend(self, friend_id: str) -> None:
        if not friend_id or not self.ensure_connected():
            return
        with self._lock:
            self._conn.execute(
                "DELETE FROM friends WHERE friend_id = ?", (str(friend_id),)
            )
            self._conn.commit()

    def friend_ids(self) -> List[str]:
        if not self.ensure_connected():
            return []
        with self._lock:
            rows = self._conn.execute(
                "SELECT friend_id FROM friends ORDER BY friend_id"
            ).fetchall()
        return [str(row["friend_id"]) for row in rows if row["friend_id"]]

    # -- peers ------------------------------------------------------------

    def upsert_peer(
        self,
        peer_id: str,
        username: str = "",
        display_name: str = "",
        avatar: str = "",
    ) -> None:
        with self._lock:
            self._conn.execute(
                """INSERT INTO peers (peer_id, username, display_name, avatar, last_seen, online, device_ids)
                   VALUES (?,?,?,?,?,?,?)
                   ON CONFLICT(peer_id) DO UPDATE SET
                       username = COALESCE(NULLIF(excluded.username,''), username),
                       display_name = COALESCE(NULLIF(excluded.display_name,''), display_name),
                       avatar = COALESCE(NULLIF(excluded.avatar,''), avatar)""",
                (peer_id, username, display_name, avatar, int(time.time() * 1000), 0, "[]"),
            )
            self._conn.commit()

    def get_peers(self) -> List[Dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM peers ORDER BY display_name, username"
            ).fetchall()
            return [dict(r) for r in rows]

    # -- device keys ------------------------------------------------------

    def register_device(self, device_id: str) -> None:
        with self._lock:
            self._conn.execute(
                """INSERT INTO device_keys (device_id, public_key, created_at, last_used)
                   VALUES (?,?,?,?)
                   ON CONFLICT(device_id) DO UPDATE SET last_used = excluded.last_used""",
                (device_id, "", int(time.time() * 1000), int(time.time() * 1000)),
            )
            self._conn.commit()

    # -- sync state -------------------------------------------------------

    def get_sync_watermark(self, peer_device_id: str) -> int:
        with self._lock:
            row = self._conn.execute(
                "SELECT last_sync_ts FROM sync_state WHERE peer_device_id = ?",
                (peer_device_id,),
            ).fetchone()
            return row["last_sync_ts"] if row else 0

    def set_sync_watermark(self, peer_device_id: str, ts: int, ok: bool = True) -> None:
        with self._lock:
            self._conn.execute(
                """INSERT INTO sync_state (peer_device_id, last_sync_ts, last_sync_ok)
                   VALUES (?,?,?)
                   ON CONFLICT(peer_device_id) DO UPDATE SET
                       last_sync_ts = excluded.last_sync_ts,
                       last_sync_ok = excluded.last_sync_ok""",
                (peer_device_id, ts, 1 if ok else 0),
            )
            self._conn.commit()

    # -- export for sync ---------------------------------------------------

    def export_delta(self, since_ts: int) -> List[Dict[str, Any]]:
        """All messages newer than ``since_ts`` for syncing to another device.

        The bundle leaves this machine as plaintext JSON over the authenticated
        HTTPS sync channel; each device re-encrypts at rest with its own key.
        """
        with self._lock:
            rows = self._conn.execute(
                """SELECT * FROM messages
                   WHERE received_at > ?
                   ORDER BY received_at ASC""",
                (since_ts,),
            ).fetchall()
            return [self._row_with_plaintext(r) for r in rows]

    def import_delta(self, records: List[Dict[str, Any]]) -> int:
        """Import messages from another device; returns count of new messages."""
        if not self.ensure_connected():
            return 0
        count = 0
        for rec in records:
            extra = rec.get("extra")
            if isinstance(extra, str):
                try:
                    extra = json.loads(extra)
                except json.JSONDecodeError:
                    extra = {}
            new = self.save_message(
                conversation_id=rec["conversation_id"],
                kind=rec["kind"],
                message_id=rec["message_id"],
                sender_id=rec["sender_id"],
                content=rec["content"],
                timestamp=rec["timestamp"],
                sender_username=rec.get("sender_username", ""),
                recipient_id=rec.get("recipient_id", ""),
                extra=extra or {},
                device_id=rec.get("device_id", ""),
            )
            if new:
                count += 1
            # Preserve the sender's receive time: sync deltas are selected by
            # received_at, so rewriting it to "now" breaks future watermarks.
            received_at = rec.get("received_at")
            if received_at is not None:
                try:
                    self._conn.execute(
                        "UPDATE messages SET received_at = ? WHERE message_id = ?",
                        (int(received_at), rec["message_id"]),
                    )
                except (TypeError, ValueError):
                    pass
        self._conn.commit()
        return count

    def close(self) -> None:
        if self._conn:
            self._conn.close()
            self._conn = None
        self._account_id = ""


# Module-level singleton
local_db = LocalDB()