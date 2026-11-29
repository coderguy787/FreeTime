"""Device-to-device sync: the backbone of autonomous messaging.

When the master server is offline, devices on the same account can still
exchange messages through a direct sync channel.  The sync protocol is:

1. Device A exports all messages newer than its last sync watermark for B.
2. Device B imports the delta, updates its own watermark.
3. Device B exports its delta; Device A imports it.
4. Both watermarks are updated.

The sync can be triggered manually ("Sync now" button) or automatically
when a peer device is discovered on the LAN / connected via the same account.

Transport options (in priority order):
  1. Direct socket (if both devices are on the same network)
  2. Server-mediated sync (when server is available - faster)
  3. File-based sync (export to file, import on other device)
"""

from __future__ import annotations

import json
import time
from typing import Any, Dict

from .local_db import local_db
from . import config


class SyncManager:
    """Manages message sync between devices on the same account."""

    def __init__(self) -> None:
        self._device_id: str = ""
        self._account_id: str = ""
        self._sync_in_progress: bool = False

    def initialize(self, account_id: str) -> None:
        """Set up sync for this account. Called after login."""
        import uuid as _uuid

        self._account_id = account_id
        # Keep local history in an account-scoped database.
        try:
            local_db.use_account(account_id)
        except Exception:  # noqa: BLE001 - sync can still work without storage
            pass
        # Generate or load a stable device ID
        device_id_file = __import__("pathlib").Path(config.DATA_DIR) / "device_id"
        if device_id_file.exists():
            self._device_id = device_id_file.read_text().strip()
        else:
            self._device_id = str(_uuid.uuid4())
            device_id_file.parent.mkdir(parents=True, exist_ok=True)
            device_id_file.write_text(self._device_id)
        local_db.register_device(self._device_id)

    @property
    def device_id(self) -> str:
        return self._device_id

    @property
    def account_id(self) -> str:
        return self._account_id

    def is_syncing(self) -> bool:
        return self._sync_in_progress

    # -- export/import (the core sync operation) ---------------------------

    def export_sync_bundle(self, peer_device_id: str = "") -> Dict[str, Any]:
        """Create a sync bundle for another device.

        If ``peer_device_id`` is given, only messages newer than the last
        sync watermark for that device are included.  Otherwise all messages
        are exported.
        """
        since = local_db.get_sync_watermark(peer_device_id) if peer_device_id else 0
        delta = local_db.export_delta(since)
        return {
            "device_id": self._device_id,
            "account_id": self._account_id,
            "since": since,
            "messages": delta,
            "exported_at": int(time.time() * 1000),
            "message_count": len(delta),
        }

    def import_sync_bundle(self, bundle: Dict[str, Any]) -> Dict[str, Any]:
        """Import a sync bundle from another device.

        Returns a summary of what was imported.
        """
        if bundle.get("account_id") != self._account_id:
            return {"ok": False, "error": "Account mismatch - cannot sync different accounts"}

        peer_device = bundle.get("device_id", "unknown")
        messages = bundle.get("messages", [])
        imported = local_db.import_delta(messages)

        # The delta query filters on the sender's ``received_at``, so the
        # watermark must be the newest received_at actually received from that
        # peer. Using the bundle's exported_at (wall clock) can skip messages
        # that were stored just before the export was created.
        received_times = []
        for record in messages:
            if not isinstance(record, dict):
                continue
            try:
                received_times.append(int(record.get("received_at") or 0))
            except (TypeError, ValueError):
                continue
        watermark = max(received_times) if received_times else int(
            bundle.get("exported_at", 0) or time.time() * 1000
        )
        local_db.set_sync_watermark(peer_device, watermark, ok=True)

        return {
            "ok": True,
            "peer_device": peer_device,
            "imported": imported,
            "total_in_bundle": len(messages),
            "watermark": watermark,
        }

    def full_sync(self, peer_device_id: str = "") -> Dict[str, Any]:
        """Prepare a full bundle for file-based transfer.

        Importing our own export used to advance the peer watermark and could
        skip later deltas from that device. A full sync now only exports; the
        receiving device calls :meth:`import_sync_bundle` with the result.
        """
        self._sync_in_progress = True
        try:
            bundle = self.export_sync_bundle(peer_device_id)
            return {
                "ok": True,
                "device_id": self._device_id,
                "exported_messages": bundle["message_count"],
                "total_messages": local_db.stored_message_count(),
                "bundle": bundle,
            }
        finally:
            self._sync_in_progress = False

    def export_to_file(self, path: str) -> Dict[str, Any]:
        """Export a full sync bundle to a file for manual transfer."""
        bundle = self.export_sync_bundle()
        with open(path, "w") as f:
            json.dump(bundle, f, indent=2, default=str)
        return {
            "ok": True,
            "path": path,
            "message_count": bundle["message_count"],
        }

    def import_from_file(self, path: str) -> Dict[str, Any]:
        """Import a sync bundle from a file."""
        with open(path) as f:
            bundle = json.load(f)
        return self.import_sync_bundle(bundle)

    def get_sync_status(self) -> Dict[str, Any]:
        """Summary of sync state for the UI."""
        return {
            "device_id": self._device_id,
            "account_id": self._account_id,
            "total_messages": local_db.stored_message_count(),
            "pending_outbox": local_db.outbox_count(),
            "syncing": self._sync_in_progress,
        }


# Module-level singleton
sync_manager = SyncManager()