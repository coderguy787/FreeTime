#!/usr/bin/env python3
"""Generate the FreeTime Mascots sticker assets and manifest.

Source PNGs live in <repo>/mascotte; output is written to
<repo>/master-server/assets/stickers/freetime. Safe to re-run.
"""

import json
from pathlib import Path

from PIL import Image

REPO_ROOT = Path(__file__).resolve().parents[2]
SOURCE_DIR = REPO_ROOT / "mascotte"
OUTPUT_DIR = REPO_ROOT / "master-server" / "assets" / "stickers" / "freetime"
MAX_SIZE = (160, 160)

PACK = {
    "id": "freetime-mascots",
    "name": "FreeTime Mascots",
    "publisher": "FreeTime",
    "description": "The official FreeTime mascot sticker pack",
}

SOURCES = [
    {"source": "hello.png", "file": "hello.webp", "id": "hello", "emoji": "\U0001f44b",
     "keywords": ["hello", "hi", "wave", "greeting"]},
    {"source": "Cody.png", "file": "cody.webp", "id": "cody", "emoji": "\U0001f60a",
     "keywords": ["cody", "mascot", "smile", "freetime"]},
    {"source": "saying.png", "file": "talking.webp", "id": "talking", "emoji": "\U0001f4ac",
     "keywords": ["talk", "saying", "chat", "message"]},
    {"source": "half_hello.png", "file": "half-hello.webp", "id": "half-hello", "emoji": "\U0001f44b",
     "keywords": ["hello", "wave", "shy", "hi"]},
    {"source": "open_arms.png", "file": "hug.webp", "id": "hug", "emoji": "\U0001f917",
     "keywords": ["hug", "open arms", "welcome", "love"]},
]


def main():
    OUTPUT_DIR.mkdir(parents=True, exist_ok=True)
    stickers = []

    for entry in SOURCES:
        source_path = SOURCE_DIR / entry["source"]
        with Image.open(source_path) as image:
            image = image.convert("RGBA")
            image.thumbnail(MAX_SIZE, Image.Resampling.LANCZOS)
            width, height = image.size
            image.save(OUTPUT_DIR / entry["file"], "WEBP", quality=88, method=6)

        stickers.append({
            "id": entry["id"],
            "file": entry["file"],
            "emoji": entry["emoji"],
            "keywords": entry["keywords"],
            "width": width,
            "height": height,
        })
        print(f"Generated {entry['file']} ({width}x{height}) from {entry['source']}")

    manifest = {"pack": PACK, "stickers": stickers}
    manifest_path = OUTPUT_DIR / "manifest.json"
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"Wrote {manifest_path}")


if __name__ == "__main__":
    main()
