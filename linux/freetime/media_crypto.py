"""Media encryption compatible with the FreeTime server.

Layout: ``AES-256-CBC`` with a random 16-byte IV **prepended** to the
ciphertext, PKCS#7 padding. Keys are base64 (possibly URL-safe) and may be
16, 24 or 32 bytes long.

This is the exact format ``master-server`` produces via ``encryptMediaFile``,
so a blob uploaded by the Android app decrypts here and vice versa.
"""

from __future__ import annotations

import base64
import binascii
import os
from typing import Optional, Tuple

from cryptography.hazmat.primitives import padding
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

BLOCK = 128  # bits
KEY_SIZES = (16, 24, 32)


class MediaDecryptError(Exception):
    """Raised when a protected blob cannot be decoded."""


def generate_key() -> bytes:
    return os.urandom(32)


def encode_key(key: bytes) -> str:
    return base64.b64encode(key).decode()


def decode_key_material(material: str) -> bytes:
    """Decode a base64 (or hex) key handed out by the server."""
    if not material:
        raise MediaDecryptError("Missing encryption key")
    raw = material.strip()
    # The server occasionally wraps keys; strip quotes and stray whitespace.
    raw = raw.strip("\"'").replace("\n", "").replace("\r", "")

    candidates = []
    for decoder in (base64.b64decode, base64.urlsafe_b64decode):
        for padding_chars in ("", "=", "==", "==="):
            try:
                candidates.append(decoder(raw + padding_chars))
            except (binascii.Error, ValueError):
                continue
    try:
        candidates.append(bytes.fromhex(raw))
    except ValueError:
        pass

    for candidate in candidates:
        if len(candidate) in KEY_SIZES:
            return candidate

    if candidates:
        raise MediaDecryptError("Encryption key has an unexpected size")
    raise MediaDecryptError("Encryption key is not valid base64")


def encrypt(data: bytes, key: bytes) -> bytes:
    """Return ``iv || ciphertext`` for AES-256-CBC."""
    iv = os.urandom(16)
    padder = padding.PKCS7(BLOCK).padder()
    padded = padder.update(data) + padder.finalize()
    encryptor = Cipher(algorithms.AES(key), modes.CBC(iv)).encryptor()
    return iv + encryptor.update(padded) + encryptor.finalize()


def decrypt(blob: bytes, key: bytes) -> bytes:
    """Inverse of :func:`encrypt`."""
    if len(blob) <= 16:
        raise MediaDecryptError("Encrypted payload is too short")
    iv, ciphertext = blob[:16], blob[16:]
    if len(ciphertext) % 16 != 0:
        raise MediaDecryptError("Encrypted payload is not block aligned")
    decryptor = Cipher(algorithms.AES(key), modes.CBC(iv)).decryptor()
    padded = decryptor.update(ciphertext) + decryptor.finalize()
    unpadder = padding.PKCS7(BLOCK).unpadder()
    try:
        return unpadder.update(padded) + unpadder.finalize()
    except ValueError as exc:  # wrong key
        raise MediaDecryptError("Decryption failed - wrong key or corrupt file") from exc


def encrypt_with_key_string(data: bytes, key_material: str) -> bytes:
    return encrypt(data, decode_key_material(key_material))


def decrypt_with_key_string(blob: bytes, key_material: str) -> bytes:
    return decrypt(blob, decode_key_material(key_material))


def is_encrypted(payload: bytes) -> bool:
    """Heuristic used when a blob arrives without encryption metadata."""
    return len(payload) > 16 and len(payload) % 16 == 0
