"""Server availability and durable offline outbox coordination.

The server is a sync layer, not the source of truth. Private messages remain
usable locally when it disappears; group/room chats, device sync and profile
updates are deliberately blocked while it is down.
"""

from __future__ import annotations

import json
import threading
import time
from typing import Any, Dict, List, Optional

from . import config, local_db


class OfflineManager:
    """Small state machine fed by health checks, socket events and REST errors."""

    POLL_SECONDS = 15
    FAILURE_THRESHOLD = 2

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._down = False
        self._failures = 0
        self._started = False
        self._stop = threading.Event()
        self._thread: Optional[threading.Thread] = None
        self.on_status_change: Optional[Any] = None

    # -- state -------------------------------------------------------------

    def is_down(self) -> bool:
        with self._lock:
            return self._down

    def note_failure(self) -> bool:
        """Record one failed request. Returns True when we became offline."""
        with self._lock:
            self._failures += 1
            became_down = False
            if self._failures >= self.FAILURE_THRESHOLD and not self._down:
                self._down = True
                became_down = True
        if became_down:
            self._notify(False)
        return became_down

    def note_success(self) -> None:
        """Record one successful request. Recovery flushes the outbox."""
        with self._lock:
            was_down = self._down
            self._failures = 0
            self._down = False
        if was_down:
            self._notify(True)
            self.flush_outbox()

    def mark_down(self) -> bool:
        return self.note_failure()

    def mark_up(self) -> None:
        self.note_success()

    def _notify(self, up: bool) -> None:
        callback = self.on_status_change
        if callback is None:
            return
        try:
            callback(up)
        except Exception:
            pass

    # -- health monitor ----------------------------------------------------

    def start(self) -> None:
        with self._lock:
            if self._started:
                return
            self._started = True
            self._stop.clear()
        self._thread = threading.Thread(
            target=self._run, name="freetime-health", daemon=True
        )
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()

    def _run(self) -> None:
        # Check once immediately, then keep a lightweight heartbeat running.
        while not self._stop.is_set():
            try:
                self.check_health()
            except Exception:
                self.note_failure()
            self._stop.wait(self.POLL_SECONDS)

    def check_health(self) -> bool:
        from .api import api

        ok, _data = api.server_health()
        if ok:
            self.note_success()
        else:
            self.note_failure()
        return ok

    # -- offline outbox ----------------------------------------------------

    def queue_private_message(
        self,
        conversation_id: str,
        recipient_id: str,
        content: str,
        extra: Optional[Dict[str, Any]] = None,
    ) -> str:
        """Persist a private message locally for later server delivery."""
        extra = dict(extra or {})
        local_id = str(extra.get("localMessageId") or "")
        if local_id:
            # A failed send and its error handler can both queue the same
            # optimistic bubble. Keep one durable row per local message id.
            try:
                for row in self.pending_outbox():
                    raw = row.get("extra")
                    if isinstance(raw, str):
                        try:
                            raw = json.loads(raw) or {}
                        except (TypeError, ValueError):
                            raw = {}
                    if isinstance(raw, dict) and str(raw.get("localMessageId") or "") == local_id:
                        return str(row.get("outbox_id") or "")
            except Exception:
                pass
        return local_db.local_db.queue_outgoing(
            conversation_id=conversation_id,
            kind="private",
            recipient_id=recipient_id,
            content=content,
            extra=extra,
        )

    def flush_outbox(self) -> int:
        """Deliver queued private messages once the server is reachable again."""
        from .api import api

        delivered = 0
        try:
            pending = local_db.local_db.pending_outbox()
        except Exception:
            return 0
        for row in pending:
            if str(row.get("kind") or "") != "private":
                continue
            extra: Dict[str, Any] = {}
            raw_extra = row.get("extra")
            if isinstance(raw_extra, dict):
                extra = raw_extra
            elif isinstance(raw_extra, str):
                try:
                    extra = json.loads(raw_extra) or {}
                except (TypeError, ValueError):
                    extra = {}
            try:
                ok, data = api.send_message(
                    str(row.get("recipient_id") or ""),
                    str(row.get("content") or ""),
                    reply_to_id=str(extra.get("replyToMessageId") or ""),
                    reply_to_username=str(extra.get("replyToUsername") or ""),
                    reply_to_text=str(extra.get("replyToText") or ""),
                    sticker_id=str(extra.get("stickerId") or ""),
                    pack_id=str(extra.get("packId") or ""),
                    sticker_emoji=str(extra.get("stickerEmoji") or ""),
                    message_id=str(extra.get("localMessageId") or ""),
                )
            except Exception:
                ok, data = False, {}
            if not ok:
                self.note_failure()
                break
            message_id = ""
            if isinstance(data, dict):
                message_id = str(
                    data.get("messageId") or data.get("_id") or data.get("id") or ""
                )
            local_db.local_db.mark_outbox_delivered(
                str(row.get("outbox_id") or ""), message_id
            )
            delivered += 1

        # Deletions performed while offline must not resurrect on the next sync.
        for row in local_db.local_db.pending_deletions():
            kind = str(row.get("kind") or "")
            target_id = str(row.get("target_id") or "")
            scope = str(row.get("scope") or "") or "one_side"
            extra = row.get("extra") if isinstance(row.get("extra"), dict) else {}
            try:
                if kind == "message":
                    ok, _data = api.delete_message(target_id)
                elif kind == "group_message":
                    ok, _data = api.delete_group_message(
                        str(extra.get("groupId") or ""), target_id
                    )
                elif kind == "history":
                    ok, _data = api.delete_history(target_id, scope)
                else:
                    ok = True
            except Exception:
                ok = False
            if not ok:
                self.note_failure()
                break
            local_db.local_db.remove_pending_deletion(
                str(row.get("deletion_id") or "")
            )
        return delivered


offline = OfflineManager()
