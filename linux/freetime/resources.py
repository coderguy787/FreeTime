"""Locate read-only files bundled with the application.

When the client runs from a source checkout, paths are relative to the project
root (the directory that contains ``freetime/``). In a PyInstaller one-file
build the same files are unpacked into ``sys._MEIPASS``, so use that as the
base instead. Keeping this in one place means the UI code does not need to
know how the application was packaged.
"""

from __future__ import annotations

import os
import sys
from typing import Any


# freetime/resources.py -> freetime/ -> project root (or _MEIPASS when frozen).
_SOURCE_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def resource_path(*parts: str) -> str:
    """Return an absolute path to a bundled resource."""
    candidates = []
    meipass = getattr(sys, "_MEIPASS", None)
    if meipass:
        candidates.append(str(meipass))
    candidates.append(os.path.dirname(os.path.abspath(sys.argv[0])) if sys.argv else "")
    candidates.append(os.path.dirname(os.path.abspath(__file__)))
    candidates.append(_SOURCE_ROOT)
    for base in candidates:
        if not base:
            continue
        path = os.path.join(base, *parts)
        if os.path.exists(path):
            return path
    base = meipass or _SOURCE_ROOT
    return os.path.join(str(base), *parts)