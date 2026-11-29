"""AES-256 encryption used by the Linux client.

Two schemes are used, both matching the Android application:

* **At-rest message storage** - AES-256-GCM (AEAD), the same primitive the
  Android ``EncryptionManager`` uses through Tink (``AeadKeyTemplates.AES256_GCM``).
  The associated data binds a ciphertext to a conversation and sender, exactly
  like ``encrypt(content, associatedData = "$chatId:$senderId")`` on Android.
  Tink keeps its master key in the Android Keystore; a desktop has no Keystore,
  so the key lives in the OS keyring (Secret Service / KWallet) through
  :mod:`freetime.secrets`, with a 0600 file as the documented fallback. The key
  itself is never written into a message or uploaded.

  The envelope is Tink-shaped so the layout is familiar::

      b"FT1" | key-id (4 bytes) | nonce (12 bytes) | ciphertext+tag

* **Media** - AES-256-CBC with a random 16-byte IV prepended and PKCS#7
  padding. That is byte-for-byte the format in Android ``MediaEncryption`` and
  the master server, and lives in :mod:`freetime.media_crypto`.

Nothing here raises on decrypt: a value that is not an envelope is returned
unchanged, which keeps messages written by older builds readable.
"""

from __future__ import annotations

import base64
import hashlib
import os
import threading
from typing import Optional

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from . import secrets
from .logging_setup import get_logger

log = get_logger("crypto")

_PREFIX = b"FT1"
_NONCE = 12
_KEY_SECRET = "storage_aes_key"
_LOCK = threading.RLock()
_CIPHER: Optional["StorageCipher"] = None


class StorageCipher:
    """AES-256-GCM with a persistent per-installation key."""

    def __init__(self, key: bytes) -> None:
        if len(key) != 32:
            raise ValueError("AES-256 needs a 32-byte key")
        self._key = key
        self._key_id = hashlib.sha256(key).digest()[:4]
        self._aead = AESGCM(key)

    @property
    def key_id(self) -> bytes:
        return self._key_id

    def encrypt_bytes(self, data: bytes, associated_data: str = "") -> bytes:
        nonce = os.urandom(_NONCE)
        aad = (associated_data or "").encode("utf-8")
        sealed = self._aead.encrypt(nonce, data, aad)
        return _PREFIX + self._key_id + nonce + sealed

    def decrypt_bytes(self, blob: bytes, associated_data: str = "") -> bytes:
        if not blob.startswith(_PREFIX):
            # Not ours - a plaintext value from an older build.
            return blob
        body = blob[len(_PREFIX):]
        if len(body) < 4 + _NONCE + 16:
            raise ValueError("encrypted payload is too short")
        key_id = body[:4]
        if key_id != self._key_id:
            raise ValueError("encrypted with a different storage key")
        nonce = body[4:4 + _NONCE]
        sealed = body[4 + _NONCE:]
        aad = (associated_data or "").encode("utf-8")
        return self._aead.decrypt(nonce, sealed, aad)

    def encrypt_text(self, text: str, associated_data: str = "") -> str:
        sealed = self.encrypt_bytes(text.encode("utf-8"), associated_data)
        return base64.b64encode(sealed).decode("ascii")

    def decrypt_text(self, value: str, associated_data: str = "") -> str:
        if not value:
            return ""
        try:
            raw = base64.b64decode(value, validate=True)
        except Exception:
            return value
        if not raw.startswith(_PREFIX):
            return value
        try:
            return self.decrypt_bytes(raw, associated_data).decode("utf-8")
        except (InvalidTag, ValueError, UnicodeDecodeError) as exc:
            log.warning("could not decrypt stored message: %s", exc)
            return "[Message decryption failed]"


def _load_key() -> bytes:
    """Read the storage key from the keyring, creating it on first use."""
    stored = secrets.get_secret(_KEY_SECRET)
    if stored:
        try:
            raw = base64.b64decode(stored)
            if len(raw) == 32:
                return raw
        except Exception:
            log.warning("stored storage key is not valid base64; regenerating")
    key = os.urandom(32)
    secrets.set_secret(_KEY_SECRET, base64.b64encode(key).decode("ascii"))
    log.info("generated a new AES-256 storage key")
    return key


def cipher() -> StorageCipher:
    """The process-wide storage cipher (created lazily, thread safe)."""
    global _CIPHER
    if _CIPHER is not None:
        return _CIPHER
    with _LOCK:
        if _CIPHER is None:
            _CIPHER = StorageCipher(_load_key())
    return _CIPHER


def encrypt_text(text: str, associated_data: str = "") -> str:
    return cipher().encrypt_text(text, associated_data)


def decrypt_text(value: str, associated_data: str = "") -> str:
    return cipher().decrypt_text(value, associated_data)


def reset() -> None:
    """Drop the cached cipher and key (used after logout / in tests)."""
    global _CIPHER
    with _LOCK:
        _CIPHER = None
        secrets.clear_secret(_KEY_SECRET)
