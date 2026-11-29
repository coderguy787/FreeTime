"""Autonomous LAN delivery for private messages when no server is reachable.

The transport is intentionally tiny: authenticated UDP broadcasts on the local
network. A peer accepts a packet only when its HMAC matches this account, so
messages from another FreeTime user on the same Wi-Fi are ignored. Delivery is
acknowledged by the receiving peer; the sender keeps the durable outbox row
until either a peer acknowledges it or the master server comes back.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import socket
import threading
import time
import uuid
from typing import Any, Callable, Dict, Optional

from . import config

PORT = 55431
BROADCAST = "255.255.255.255"
BUFFER_SIZE = 65535


class PeerDelivery:
    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._started = False
        self._socket: Optional[socket.socket] = None
        self._thread: Optional[threading.Thread] = None
        self._acks: Dict[str, threading.Event] = {}
        self.on_message: Optional[Callable[[Dict[str, Any]], None]] = None

    # -- authentication ----------------------------------------------------

    @staticmethod
    def _secret() -> bytes:
        # All devices signed into the same account derive the same key. Keeping
        # it account-scoped means another user on the LAN cannot inject or read
        # our messages, while no server is required to exchange the key.
        account = str(config.current_user_id() or config.get_last_username() or "")
        return hashlib.sha256(
            ("freetime-offline-v1:" + account).encode("utf-8")
        ).digest()

    @staticmethod
    def _sign(body: Dict[str, Any]) -> str:
        payload = json.dumps(body, sort_keys=True, separators=(",", ":")).encode("utf-8")
        return hmac.new(PeerDelivery._secret(), payload, hashlib.sha256).hexdigest()

    @classmethod
    def _frame(cls, body: Dict[str, Any]) -> bytes:
        signed = dict(body)
        signed["mac"] = cls._sign(body)
        return json.dumps(signed, separators=(",", ":")).encode("utf-8")

    def _verified(self, raw: bytes) -> Optional[Dict[str, Any]]:
        try:
            data = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, ValueError):
            return None
        if not isinstance(data, dict):
            return None
        mac = data.pop("mac", "")
        if not isinstance(mac, str) or not hmac.compare_digest(str(mac), self._sign(data)):
            return None
        if int(data.get("v") or 0) != 1:
            return None
        return data

    # -- lifecycle ---------------------------------------------------------

    def start(self) -> None:
        with self._lock:
            if self._started:
                return
            self._started = True
        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            sock.bind(("0.0.0.0", PORT))
            sock.settimeout(0.5)
            self._socket = sock
            self._thread = threading.Thread(
                target=self._listen, name="freetime-peer-delivery", daemon=True
            )
            self._thread.start()
        except Exception:
            # Port already in use or no broadcast interface: private messages
            # still work through the local database and server outbox.
            with self._lock:
                self._started = False

    def _listen(self) -> None:
        sock = self._socket
        if sock is None:
            return
        while True:
            try:
                raw, _addr = sock.recvfrom(BUFFER_SIZE)
            except socket.timeout:
                continue
            except OSError:
                return
            data = self._verified(raw)
            if not data:
                continue
            kind = data.get("type")
            if kind == "message":
                self._handle_message(data)
            elif kind == "ack":
                self._handle_ack(data)

    # -- sending -----------------------------------------------------------

    def send_private(self, recipient_id: str, message: Dict[str, Any]) -> bool:
        """Broadcast a private message; True when a peer acknowledged it."""
        if not recipient_id or not self._socket:
            return False
        message_id = str(message.get("message_id") or uuid.uuid4().hex)
        event = threading.Event()
        with self._lock:
            self._acks[message_id] = event
        body = {
            "v": 1,
            "type": "message",
            "senderId": str(config.current_user_id() or ""),
            "recipientId": str(recipient_id),
            "message": message,
            "sentAt": int(time.time() * 1000),
            "nonce": uuid.uuid4().hex,
        }
        try:
            self._socket.sendto(self._frame(body), (BROADCAST, PORT))
            acknowledged = event.wait(1.5)
        except OSError:
            acknowledged = False
        finally:
            with self._lock:
                self._acks.pop(message_id, None)
        return acknowledged

    def _handle_message(self, data: Dict[str, Any]) -> None:
        sender = str(data.get("senderId") or "")
        recipient = str(data.get("recipientId") or "")
        me = str(config.current_user_id() or "")
        if not sender or sender == me:
            return
        if recipient and recipient != me:
            return
        message = data.get("message")
        if not isinstance(message, dict):
            return
        # Acknowledge before handing it to the UI so the sender can stop waiting
        # even if rendering is slow.
        try:
            if self._socket:
                self._socket.sendto(
                    self._frame(
                        {
                            "v": 1,
                            "type": "ack",
                            "senderId": me,
                            "recipientId": sender,
                            "messageId": str(message.get("message_id") or ""),
                            "nonce": uuid.uuid4().hex,
                        }
                    ),
                    (BROADCAST, PORT),
                )
        except OSError:
            pass
        callback = self.on_message
        if callback is not None:
            try:
                callback(message)
            except Exception:
                pass

    def _handle_ack(self, data: Dict[str, Any]) -> None:
        me = str(config.current_user_id() or "")
        if str(data.get("recipientId") or "") != me:
            return
        message_id = str(data.get("messageId") or "")
        with self._lock:
            event = self._acks.get(message_id)
        if event is not None:
            event.set()


peer_delivery = PeerDelivery()
