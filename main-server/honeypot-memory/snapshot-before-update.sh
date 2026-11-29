#!/bin/bash
# snapshot-before-update.sh - safe pre-update snapshot helper
#
#   sync logs into the durable DB -> consistent DB backup -> tar the logs
#
# It refuses to archive the log files while the defender is running (the
# JSONL files would be captured half-written).  The DB backup is still safe
# while the defender runs because SQLite is used in WAL mode.
#
# Usage:
#   ./snapshot-before-update.sh             # sync + backup + archive logs
#   ./snapshot-before-update.sh --db-only   # sync + backup, skip log archive
#
# Exit codes: 0 ok, 1 log archive refused/skipped (defender running), 3 unsafe.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SERVER_DIR="${HONEYPOT_SERVER_DIR:-$(cd "$SCRIPT_DIR/.." && pwd)}"
MEMORY_DIR="${HONEYBOOM_MEMORY_DIR:-/home/furrmin/honeypot-memory}"
LOG_DIR="${HONEYPOT_LOG_DIR:-$SERVER_DIR/defender/logs}"
DB_ONLY=0

for arg in "$@"; do
    case "$arg" in
        --db-only) DB_ONLY=1 ;;
        --help|-h) echo "Usage: $0 [--db-only]"; exit 0 ;;
        *) echo "unknown argument: $arg" >&2; exit 2 ;;
    esac
done

RED='\033[0;31m'; GREEN='\033[0;32m'; YELLOW='\033[1;33m'; CYAN='\033[0;36m'; NC='\033[0m'
info() { echo -e "${CYAN}[info]${NC} $*"; }
ok()   { echo -e "${GREEN}[ ok ]${NC} $*"; }
warn() { echo -e "${YELLOW}[warn]${NC} $*"; }
die()  { echo -e "${RED}[fail]${NC} $*" >&2; exit 3; }

STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
BACKUP_DIR="$MEMORY_DIR/backups"

IMPORTER=""
for candidate in \
    "$SERVER_DIR/honeypot-memory/honeypot_memory.py" \
    "$MEMORY_DIR/tooling-v2/honeypot_memory.py" \
    "$MEMORY_DIR/honeypot_memory.py"; do
    if [ -f "$candidate" ]; then IMPORTER="$candidate"; break; fi
done
[ -n "$IMPORTER" ] || die "honeypot_memory.py not found"

[ -f "$MEMORY_DIR/honeypot.db" ] || die "durable DB missing: $MEMORY_DIR/honeypot.db"

mkdir -p "$BACKUP_DIR"

# Is the defender running?  The PID file is authoritative; pgrep catches
# systemd/sudo starts that did not write one.
defender_running() {
    local pidfile="$SERVER_DIR/defender/.defender-pid"
    if [ -f "$pidfile" ]; then
        local pid
        pid="$(cat "$pidfile" 2>/dev/null || true)"
        if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
            return 0
        fi
    fi
    if pgrep -f "$SERVER_DIR/defender/start\.js" >/dev/null 2>&1; then
        return 0
    fi
    return 1
}

export HONEYBOOM_MEMORY_DIR="$MEMORY_DIR" HONEYPOT_SERVER_DIR="$SERVER_DIR"

# 1) Import whatever the running defender already flushed to disk.
info "syncing new log lines into $MEMORY_DIR/honeypot.db"
python3 "$IMPORTER" sync --quiet
ok "sync complete"

# 2) Consistent DB backup (works while the defender runs).
python3 "$IMPORTER" backup --out "$BACKUP_DIR/honeypot-$STAMP.db"
ok "database backup: $BACKUP_DIR/honeypot-$STAMP.db"

if [ "$DB_ONLY" -eq 1 ]; then
    ok "database-only snapshot finished"
    exit 0
fi

# 3) Archive the log files - never while the defender is writing them.
if defender_running; then
    warn "defender is running - refusing to archive $LOG_DIR"
    warn "stop it first (sudo ./defender.sh --stop) or use --db-only"
    exit 1
fi

if [ ! -d "$LOG_DIR" ]; then
    warn "log directory not found: $LOG_DIR"
    exit 1
fi

ARCHIVE="$BACKUP_DIR/defender-logs-$STAMP.tar.gz"
tar -czf "$ARCHIVE" -C "$(dirname "$LOG_DIR")" "$(basename "$LOG_DIR")"
ok "log archive: $ARCHIVE"

python3 "$IMPORTER" verify >/dev/null
ok "memory verify passed"

cat <<EOF

Snapshot complete ($STAMP)
  database : $MEMORY_DIR/honeypot.db
  db backup: $BACKUP_DIR/honeypot-$STAMP.db
  logs     : $ARCHIVE

The durable database was not truncated or recreated.  The defender is not
running, so the log archive is complete.
EOF
