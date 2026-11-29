"""Terminal QR + TOTP helpers for the 2FA enrolment screen.

``pyotp`` and ``qrcode`` are optional: when they are missing we fall back to
printing the raw ``otpauth://`` URI and base32 secret, which every
authenticator app can still consume by hand.
"""

from __future__ import annotations

import base64
import hmac
import hashlib
import os
import struct
import time
from typing import Any, List, Optional

try:  # optional dependency
    import pyotp  # type: ignore
except Exception:  # pragma: no cover
    pyotp = None  # type: ignore

try:  # optional dependency
    import qrcode  # type: ignore
except Exception:  # pragma: no cover
    qrcode = None  # type: ignore

try:
    from PIL import Image  # type: ignore

    _PIL = True
except Exception:  # pragma: no cover
    Image = None  # type: ignore
    _PIL = False


# --------------------------------------------------------------------------
# TOTP (RFC 6238) - pure stdlib fallback
# --------------------------------------------------------------------------

def generate_secret(length: int = 32) -> str:
    if pyotp is not None:
        return pyotp.random_base32()
    return base64.b32encode(os.urandom(length)).decode("ascii").rstrip("=")


def provisioning_uri(secret: str, username: str, issuer: str = "FreeTime") -> str:
    if pyotp is not None:
        return pyotp.TOTP(secret).provisioning_uri(name=username, issuer_name=issuer)
    return (
        f"otpauth://totp/{issuer}:{username}?secret={secret}&issuer={issuer}&algorithm=SHA1&digits=6&period=30"
    )


def current_code(secret: str) -> str:
    if pyotp is not None:
        return pyotp.TOTP(secret).now()
    return _totp(secret, int(time.time()) // 30)


def seconds_remaining(secret_len: int = 30) -> int:
    return 30 - (int(time.time()) % 30)


def _totp(secret: str, counter: int, digits: int = 6) -> str:
    padded = secret + "=" * ((8 - len(secret) % 8) % 8)
    key = base64.b32decode(padded, casefold=True)
    digest = hmac.new(key, struct.pack(">Q", counter), hashlib.sha1).digest()
    offset = digest[-1] & 0x0F
    code = struct.unpack(">I", digest[offset:offset + 4])[0] & 0x7FFFFFFF
    return str(code % (10 ** digits)).zfill(digits)


def generate_backup_codes(count: int = 8) -> List[str]:
    codes = []
    for _ in range(count):
        raw = base64.b32encode(os.urandom(5)).decode()[:8]
        codes.append(f"{raw[:4]}-{raw[4:]}")
    return codes


# --------------------------------------------------------------------------
# QR rendering
# --------------------------------------------------------------------------

_BLOCKS = " █"  # light, dark


def qr_ascii(data: str, size: int = 21) -> Optional[str]:
    """Render ``data`` as a half-block QR, or ``None`` if ``qrcode`` is absent."""
    if qrcode is None:
        return None
    try:
        qr = qrcode.QRCode(border=1)
        qr.add_data(data)
        qr.make(fit=True)
        matrix = qr.get_matrix()
    except Exception:
        return None
    return matrix_to_blocks(matrix)


def matrix_to_blocks(matrix: List[List[bool]]) -> str:
    """Half-block render: one terminal cell shows two matrix rows."""
    rows: List[str] = []
    height = len(matrix)
    for y in range(0, height, 2):
        top = matrix[y]
        bottom = matrix[y + 1] if y + 1 < height else [False] * len(top)
        line = []
        for x in range(len(top)):
            line.append(f"{_BLOCKS[1 if top[x] else 0]}{_BLOCKS[1 if bottom[x] else 0]}")
        rows.append("".join(line))
    return "\n".join(rows)


def qr_from_data_url(data_url: str, width: int = 33) -> Optional[str]:
    """Render the server's ``qrCode`` PNG (a data URL) as terminal art.

    ``/api/setup-authenticator`` already returns a scannable PNG, so this lets
    the enrolment screen show a QR even when the optional ``qrcode`` package is
    not installed - only Pillow is needed to decode it.
    """
    if not data_url or not data_url.startswith("data:image/"):
        return None
    if "base64," not in data_url:
        return None
    try:
        import base64
        import io

        raw = base64.b64decode(data_url.split("base64,", 1)[1])
        img = Image.open(io.BytesIO(raw)).convert("L")
    except Exception:
        return None
    return _image_to_blocks(img, width)


def _image_to_blocks(img: Any, width: int) -> str:
    columns = max(1, width * 2)
    rows = max(1, columns // 2)
    img = img.resize((columns, rows))
    pixels = img.load()
    out = []
    for y in range(rows):
        out.append("".join(_BLOCKS[1 if pixels[x, y] < 128 else 0] for x in range(columns)))
    return "\n".join(out)


def qr_ascii_pil(data: str, width: int = 33) -> Optional[str]:
    """PIL-based fallback renderer that keeps the QR quiet zone legible."""
    if not _PIL or qrcode is None:
        return qr_ascii(data)
    try:
        qr = qrcode.QRCode(border=2, box_size=4)
        qr.add_data(data)
        qr.make(fit=True)
        return _image_to_blocks(qr.make_image(fill_color="black", back_color="white").convert("L"), width)
    except Exception:
        return qr_ascii(data)
