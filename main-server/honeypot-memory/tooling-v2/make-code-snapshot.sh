#!/bin/bash
# make-code-snapshot.sh - restorable snapshot of the code tree
#
# Produces:
#   <out>/honeypot-code-<stamp>.tar.gz
#   <out>/honeypot-code-<stamp>.tar.gz.sha256
#   honeypot-memory/MANIFEST.sha256        (per-file, inside the archive)
#
# The archive contains ./honeypot-memory ./defender ./defender.sh
# ./start-all.sh ./stop-all.sh.  Logs are excluded by default (they are big and
# the DB importer can re-read them in place); pass --with-logs to include them.
#
# NEVER archives the durable database.  The DB lives outside the code folder.
#
# Usage:
#   ./make-code-snapshot.sh                 # write into the durable dir
#   ./make-code-snapshot.sh --out /tmp/snap
#   ./make-code-snapshot.sh --with-logs

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SERVER_DIR="${HONEYPOT_SERVER_DIR:-$(cd "$SCRIPT_DIR/.." && pwd)}"
MEMORY_DIR="${HONEYBOOM_MEMORY_DIR:-/home/furrmin/honeypot-memory}"
TOOLING_DIR="$SERVER_DIR/honeypot-memory"

OUT_DIR=""
WITH_LOGS=0
while [ $# -gt 0 ]; do
    case "$1" in
        --out) OUT_DIR="${2:?--out needs a directory}"; shift 2 ;;
        --with-logs) WITH_LOGS=1; shift ;;
        --help|-h) echo "Usage: $0 [--out DIR] [--with-logs]"; exit 0 ;;
        *) echo "unknown argument: $1" >&2; exit 2 ;;
    esac
done

RED='\033[0;31m'; GREEN='\033[0;32m'; YELLOW='\033[1;33m'; CYAN='\033[0;36m'; NC='\033[0m'
info() { echo -e "${CYAN}[info]${NC} $*"; }
ok()   { echo -e "${GREEN}[ ok ]${NC} $*"; }
die()  { echo -e "${RED}[fail]${NC} $*" >&2; exit 1; }

[ -d "$TOOLING_DIR" ] || die "missing tooling dir: $TOOLING_DIR"
[ -f "$SERVER_DIR/defender/defender.js" ] || die "missing defender tree"

STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
if [ -z "$OUT_DIR" ]; then
    if mkdir -p "$MEMORY_DIR" 2>/dev/null && [ -w "$MEMORY_DIR" ]; then
        OUT_DIR="$MEMORY_DIR"
    else
        OUT_DIR="$SERVER_DIR"
    fi
fi
mkdir -p "$OUT_DIR"
ARCHIVE="$OUT_DIR/honeypot-code-$STAMP.tar.gz"

# ---------------------------------------------------------------------------
# Per-file manifest of honeypot-memory/ (no DB, backups, state, caches, itself)
# ---------------------------------------------------------------------------
info "writing $TOOLING_DIR/MANIFEST.sha256"
(
    cd "$TOOLING_DIR"
    find . -type f \
        ! -name 'honeypot.db' ! -name 'honeypot.db-wal' ! -name 'honeypot.db-shm' \
        ! -name 'MANIFEST.sha256' \
        ! -name '*.pyc' \
        ! -name 'state.json' ! -name 'state-summary.json' \
        ! -name 'active_blocks.txt' ! -name 'active_blocks.iptables' \
        ! -name '.sync.lock' \
        ! -path './backups/*' ! -path './__pycache__/*' \
        -print0 \
        | sort -z \
        | xargs -0 -r sha256sum > MANIFEST.sha256
) || die "manifest generation failed"
MANIFEST_COUNT=$(wc -l < "$TOOLING_DIR/MANIFEST.sha256" | tr -d ' ')
[ "$MANIFEST_COUNT" -gt 0 ] || die "manifest is empty"

# ---------------------------------------------------------------------------
# Archive
# ---------------------------------------------------------------------------
TAR_EXCLUDES=(
    --exclude='./honeypot-memory/honeypot.db'
    --exclude='./honeypot-memory/honeypot.db-*'
    --exclude='./honeypot-memory/backups'
    --exclude='./honeypot-memory/__pycache__'
    --exclude='./honeypot-memory/*.pyc'
    --exclude='./honeypot-memory/state.json'
    --exclude='./honeypot-memory/state-summary.json'
    --exclude='./honeypot-memory/active_blocks.txt'
    --exclude='./honeypot-memory/active_blocks.iptables'
    --exclude='./honeypot-memory/.sync.lock'
    --exclude='./honeypot-memory/*.tmp'
)
if [ "$WITH_LOGS" -eq 0 ]; then
    TAR_EXCLUDES+=( --exclude='./defender/logs' )
fi

MEMBERS=(
    ./honeypot-memory
    ./defender
    ./defender.sh
    ./start-all.sh
    ./stop-all.sh
)
for member in "${MEMBERS[@]}"; do
    [ -e "$SERVER_DIR/$member" ] || die "missing member: $member"
done

info "creating $ARCHIVE"
tar -czf "$ARCHIVE" -C "$SERVER_DIR" "${TAR_EXCLUDES[@]}" "${MEMBERS[@]}"

if command -v sha256sum >/dev/null 2>&1; then
    ( cd "$OUT_DIR" && sha256sum "$(basename "$ARCHIVE")" > "$(basename "$ARCHIVE").sha256" )
    ok "checksum: $ARCHIVE.sha256"
fi

SIZE="$(du -h "$ARCHIVE" | awk '{print $1}')"
ok "snapshot: $ARCHIVE ($SIZE, manifest entries: $MANIFEST_COUNT)"
echo
echo "Restore into a base tree with:"
echo "  tar xzf $ARCHIVE -C /path/to/base-master-server \\"
echo "      ./honeypot-memory ./defender ./defender.sh"
echo "  # then re-apply deployment-specific config.js / honeypot_log_config.json /"
echo "  # start-all.sh / stop-all.sh / config/.env from the base tree."
