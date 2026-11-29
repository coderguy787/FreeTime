#!/usr/bin/env bash
# Launch the FreeTime Linux client, regardless of the caller's current directory.
cd -- "$(dirname -- "$0")" || exit 1
exec python3 run.py "$@"
