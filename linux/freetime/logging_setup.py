"""Tiny logging helper.

Textual takes over stdout, so logs must never go there: by default they go to
stderr at WARNING level, which stays out of the way during normal use. Set
``--log-level DEBUG`` (or point ``--log-file`` at a path) when you need a trace.
"""

from __future__ import annotations

import logging
import os
import sys
from typing import Optional

LOGGER_NAME = "freetime"

_configured = False


def setup_logging(
    level: str = "WARNING",
    log_file: Optional[str] = None,
) -> logging.Logger:
    """Configure and return the package logger. Safe to call more than once."""
    global _configured

    logger = logging.getLogger(LOGGER_NAME)
    numeric = getattr(logging, str(level).upper(), logging.WARNING)
    logger.setLevel(numeric)

    if not _configured:
        fmt = "%(asctime)s %(levelname)-7s %(name)s: %(message)s"
        if log_file:
            directory = os.path.dirname(log_file)
            if directory:
                os.makedirs(directory, exist_ok=True)
            handler: logging.Handler = logging.FileHandler(log_file, encoding="utf-8")
        else:
            handler = logging.StreamHandler(sys.stderr)
        handler.setFormatter(logging.Formatter(fmt, datefmt="%H:%M:%S"))
        logger.addHandler(handler)
        logger.propagate = False
        _configured = True

    return logger


def get_logger(name: str = "") -> logging.Logger:
    """Return a child of the package logger, e.g. ``get_logger("api")``."""
    if not name:
        return logging.getLogger(LOGGER_NAME)
    return logging.getLogger(f"{LOGGER_NAME}.{name}")
