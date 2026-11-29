#!/bin/bash
# upgrade-check.sh - is this install safe to start?
#
# Seven checks:
#   1. durable dir + database exist outside the code folder
#   2. schema compatibility (importer / DB / defender CODE_SCHEMA_VERSION = 2)
#   3. replaced-log state (no half-imported or double-imported log)
#   4. firewall scope derived from defender/config.js (15-port cap, game/voice ban)
#   5. nginx / API port wiring (8443, proxy_ssl_verify off, no :8000)
#   6. memory verify + stats (read-only)
#   7. tooling-v2 integrity (--fix restores tooling-v2/ files)
#
# Exit 0 only when every check passes.  WARNs (missing nginx/iptables on a dev
# box) do not fail the run.
#
# Usage:
#   HONEYPOT_SERVER_DIR=/path/to/master-server ./upgrade-check.sh
#   ./upgrade-check.sh --fix
#
# This script is READ-ONLY with respect to the database.

set -uo pipefail

SELF_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# The durable script lives at <root>/honeypot-memory/upgrade-check.sh while the
# code tree is <root>/master-server.  When invoked from the code tree the
# parent is the server dir instead.
if [ -n "${HONEYPOT_SERVER_DIR:-}" ]; then
    SERVER_DIR="$HONEYPOT_SERVER_DIR"
elif [ -d "$SELF_DIR/../master-server" ]; then
    SERVER_DIR="$(cd "$SELF_DIR/../master-server" && pwd)"
else
    SERVER_DIR="$(cd "$SELF_DIR/.." 2>/dev/null && pwd || echo "$SELF_DIR")"
fi

# Only a directory that actually holds the durable DB is the memory dir.
# tooling-v2/ presence proves nothing (it also exists in the code tree).
if [ -z "${HONEYBOOM_MEMORY_DIR:-}" ]; then
    if [ -f "$SELF_DIR/honeypot.db" ]; then
        HONEYBOOM_MEMORY_DIR="$SELF_DIR"
    elif [ -f "$SERVER_DIR/../honeypot-memory/honeypot.db" ]; then
        HONEYBOOM_MEMORY_DIR="$(cd "$SERVER_DIR/../honeypot-memory" && pwd)"
    else
        HONEYBOOM_MEMORY_DIR="/home/furrmin/honeypot-memory"
    fi
fi
MEMORY_DIR="$HONEYBOOM_MEMORY_DIR"

LIVE_TOOLING="$SERVER_DIR/honeypot-memory"
[ -f "$LIVE_TOOLING/honeypot_memory.py" ] || LIVE_TOOLING="$SELF_DIR"
IMPORTER="$LIVE_TOOLING/honeypot_memory.py"

if [ -d "$MEMORY_DIR/tooling-v2" ]; then
    TOOLING_V2="$MEMORY_DIR/tooling-v2"
else
    TOOLING_V2="$LIVE_TOOLING/tooling-v2"
fi

DEFENDER_DIR="$SERVER_DIR/defender"
CONFIG_JS="$DEFENDER_DIR/config.js"
EXPECTED_PORTS="443,2121,2222,3001,3002,3003,3004,3005,3307,4444,6380,8080,8443,8888,9080"
FORBIDDEN_PORTS="25565 19132 24454"

FIX=0
[ "${1:-}" = "--fix" ] && FIX=1

RED='\033[0;31m'; GREEN='\033[0;32m'; YELLOW='\033[1;33m'; CYAN='\033[0;36m'; BOLD='\033[1m'; NC='\033[0m'
N_PASS=0; N_WARN=0; N_FAIL=0

section() { echo; echo -e "${BOLD}${CYAN}== $* ==${NC}"; }
pass()    { echo -e "  ${GREEN}[PASS]${NC} $*"; N_PASS=$((N_PASS+1)); }
warn()    { echo -e "  ${YELLOW}[WARN]${NC} $*"; N_WARN=$((N_WARN+1)); }
fail()    { echo -e "  ${RED}[FAIL]${NC} $*"; N_FAIL=$((N_FAIL+1)); }
detail()  { echo "         $*"; }

run_importer() {
    HONEYBOOM_MEMORY_DIR="$MEMORY_DIR" HONEYPOT_SERVER_DIR="$SERVER_DIR" \
        python3 "$IMPORTER" "$@"
}

port_set() {
    printf '%s' "$1" | tr ',' '\n' | sed '/^$/d' | sort -n | paste -sd, -
}

echo -e "${BOLD}Honeypot memory upgrade check${NC}"
echo "  server tree : $SERVER_DIR"
echo "  durable dir : $MEMORY_DIR"
echo "  live tooling: $LIVE_TOOLING"
echo "  tooling-v2  : $TOOLING_V2"

# ---------------------------------------------------------------------------
# 1. Durable dir / database
# ---------------------------------------------------------------------------
section "1/7 durable directory and database"
if [ -d "$MEMORY_DIR" ]; then
    pass "durable dir exists: $MEMORY_DIR"
else
    fail "durable dir missing: $MEMORY_DIR"
    detail "run: sudo mkdir -p $MEMORY_DIR && sudo chown <operator> $MEMORY_DIR"
fi

real_mem="$(realpath -m "$MEMORY_DIR" 2>/dev/null || echo "$MEMORY_DIR")"
real_srv="$(realpath -m "$SERVER_DIR" 2>/dev/null || echo "$SERVER_DIR")"
case "$real_mem/" in
    "$real_srv/"*) fail "database must live outside the code folder ($real_mem is inside $real_srv)" ;;
    *) [ -d "$MEMORY_DIR" ] && pass "durable dir is outside the code folder" ;;
esac

if [ -d "$MEMORY_DIR" ] && [ -w "$MEMORY_DIR" ]; then
    pass "durable dir is writable"
else
    warn "durable dir is not writable by $(id -un) (root-run writes will still work)"
fi

DB="$MEMORY_DIR/honeypot.db"
if [ -f "$DB" ] && [ -s "$DB" ]; then
    pass "database present and non-empty: $DB ($(du -h "$DB" | awk '{print $1}'))"
else
    fail "database missing or empty: $DB"
    detail "never create an empty DB by hand; restore it or run init on a fresh install"
fi

if compgen -G "$MEMORY_DIR/honeypot.db-*" >/dev/null; then
    pass "WAL sidecars present (database in use or cleanly checkpointed)"
fi

# ---------------------------------------------------------------------------
# 2. Schema compatibility
# ---------------------------------------------------------------------------
section "2/7 schema compatibility (v2)"
if [ -f "$IMPORTER" ]; then
    if grep -qE '^SCHEMA_VERSION[[:space:]]*=[[:space:]]*2$' "$IMPORTER"; then
        pass "importer declares SCHEMA_VERSION = 2"
    else
        fail "importer does not declare SCHEMA_VERSION = 2"
    fi
else
    fail "importer missing: $IMPORTER"
fi

MEMORY_STORE="$DEFENDER_DIR/modules/memory_store.js"
if [ -f "$MEMORY_STORE" ]; then
    if grep -qE 'CODE_SCHEMA_VERSION[[:space:]]*=[[:space:]]*2' "$MEMORY_STORE"; then
        pass "defender CODE_SCHEMA_VERSION = 2"
    else
        fail "defender memory_store.js does not declare CODE_SCHEMA_VERSION = 2"
    fi
else
    fail "defender module missing: $MEMORY_STORE"
fi

if [ -f "$DB" ] && [ -f "$IMPORTER" ]; then
    db_version="$(run_importer schema-version 2>/dev/null | tr -dc '0-9')"
    if [ "$db_version" = "2" ]; then
        pass "database schema version = 2"
    else
        fail "database schema version = '${db_version:-unknown}' (expected 2)"
    fi
fi

# ---------------------------------------------------------------------------
# 3. Replaced-log state
# ---------------------------------------------------------------------------
section "3/7 replaced-log state"
if [ -f "$DB" ] && [ -f "$IMPORTER" ]; then
    if run_importer check-files >/tmp/upgrade-check-files.$$ 2>&1; then
        pass "no replaced/half-imported logs"
        sed 's/^/         /' /tmp/upgrade-check-files.$$ | grep -E 'INFO' || true
    else
        fail "replaced log state needs a sync"
        sed 's/^/         /' /tmp/upgrade-check-files.$$ | grep -E 'FAIL|WARN' || true
        detail "run: python3 $IMPORTER sync   (it re-keys the old rows and imports from line 1)"
    fi
    rm -f /tmp/upgrade-check-files.$$

    archived="$(run_importer stats 2>/dev/null | python3 -c 'import json,sys; print(json.load(sys.stdin).get("archived_files",0))' 2>/dev/null || echo 0)"
    pass "archived log files tracked: ${archived:-0} (auto-rotated, no duplicate rows)"
else
    warn "skipping log-state check (database or importer missing)"
fi

# ---------------------------------------------------------------------------
# 4. Firewall scope
# ---------------------------------------------------------------------------
section "4/7 firewall scope (15 ports, game/voice never filtered)"
DERIVED=""
if command -v node >/dev/null 2>&1 && [ -f "$CONFIG_JS" ]; then
    DERIVED="$(cd "$SERVER_DIR" && node -e "
const c=require('./defender/config');
console.log([...new Set([
 ...Object.values(c.PROTECTED_SERVICES).map(s=>s.port),
 ...Object.values(c.HONEYPOT_PORTS).map(s=>s.port),
 c.C2.PORT, 443])].sort((a,b)=>a-b).join(','))
" 2>/dev/null || true)"
fi
if [ -n "$DERIVED" ]; then
    port_count=$(printf '%s\n' "$DERIVED" | tr ',' '\n' | sed '/^$/d' | grep -c .)
    if [ "$port_count" -eq 15 ]; then
        pass "config.js derives exactly 15 ports"
    else
        fail "config.js derives $port_count ports (expected 15)"
    fi
    if [ "$(port_set "$DERIVED")" = "$(port_set "$EXPECTED_PORTS")" ]; then
        pass "derived scope matches the contract: $DERIVED"
    else
        fail "derived scope differs from contract"
        detail "derived : $DERIVED"
        detail "expected: $EXPECTED_PORTS"
    fi
    for forbidden in $FORBIDDEN_PORTS; do
        if printf '%s' "$DERIVED" | tr ',' '\n' | grep -qx "$forbidden"; then
            fail "scope contains forbidden game/voice port $forbidden"
        fi
    done
else
    warn "could not derive ports (node or defender/config.js missing)"
fi

RESTORE="$LIVE_TOOLING/restore-firewall.sh"
if [ -f "$RESTORE" ]; then
    if grep -q -e "-m multiport --dports" "$RESTORE"; then
        pass "restore-firewall.sh uses a scoped multiport rule"
    else
        fail "restore-firewall.sh has no multiport rule"
    fi
    restore_default="$(sed -n 's/^DEFAULT_PORTS="\([^"]*\)".*/\1/p' "$RESTORE" | head -1)"
    if [ -n "$restore_default" ] \
        && [ "$(port_set "$restore_default")" = "$(port_set "$EXPECTED_PORTS")" ]; then
        pass "restore-firewall.sh defaults to the 15-port scope"
    else
        fail "restore-firewall.sh default scope differs from the contract"
        detail "default : ${restore_default:-missing}"
        detail "expected: $EXPECTED_PORTS"
    fi
    for forbidden in $FORBIDDEN_PORTS; do
        if printf '%s' "$restore_default" | tr ',' '\n' | grep -qx "$forbidden"; then
            fail "restore-firewall.sh default scope contains forbidden port $forbidden"
        fi
    done
    if grep -qE '(\$IPTABLES|iptables)[^|]*-A[[:space:]]+OUTPUT' "$RESTORE"; then
        fail "restore-firewall.sh still appends OUTPUT -d drops"
    else
        pass "restore-firewall.sh never appends OUTPUT per-IP drops"
    fi
    if grep -nE -- '\$IPTABLES"?[[:space:]]+-A.*-s[[:space:]]' "$RESTORE" \
        | grep -v multiport | grep -q .; then
        fail "restore-firewall.sh contains an unscoped -s <ip> -j DROP"
    else
        pass "restore-firewall.sh has no unscoped all-port drop"
    fi
else
    fail "restore-firewall.sh missing: $RESTORE"
fi

BLOCKER="$DEFENDER_DIR/modules/ip_blocker.js"
if [ -f "$BLOCKER" ]; then
    if grep -q 'multiport --dports' "$BLOCKER"; then
        pass "ip_blocker.js blocks with -m multiport --dports"
    else
        fail "ip_blocker.js does not use multiport"
    fi
    if grep -nE -- '-s .* -j DROP' "$BLOCKER" | grep -v multiport | grep -vE '^\s*[0-9]+:\s*(//|\*)' >/dev/null; then
        fail "ip_blocker.js contains an unscoped -s <ip> -j DROP"
    else
        pass "ip_blocker.js has no unscoped all-port drop"
    fi
    if grep -qE "['\"](-A|-I)['\"][^|]*['\"]OUTPUT['\"].*-d|OUTPUT[^#]*-A.*-d" "$BLOCKER"; then
        fail "ip_blocker.js still adds OUTPUT -d <ip> drops"
    else
        pass "ip_blocker.js never adds OUTPUT -d <ip> drops"
    fi
    if grep -qE '25565|19132|24454' "$BLOCKER"; then
        fail "ip_blocker.js mentions a forbidden game/voice port"
    else
        pass "ip_blocker.js never touches 25565/19132/24454"
    fi
else
    fail "ip_blocker.js missing"
fi

if command -v iptables >/dev/null 2>&1; then
    if [ "$(id -u)" -eq 0 ]; then
        if iptables -S OUTPUT 2>/dev/null | grep -qE '^-A OUTPUT -d [^ ]+ -j (DROP|REJECT)$'; then
            fail "live OUTPUT chain still has legacy per-IP drops (run restore-firewall.sh)"
        else
            pass "live OUTPUT chain has no per-IP drops"
        fi
        if iptables -S 2>/dev/null | grep -q 'HONEYBOOM_DEFENDER'; then
            if iptables -S HONEYBOOM_DEFENDER 2>/dev/null | grep -q '\-j DROP' \
                && ! iptables -S HONEYBOOM_DEFENDER 2>/dev/null | grep -q 'multiport --dports'; then
                fail "live HONEYBOOM_DEFENDER rules are unscoped"
            else
                pass "live HONEYBOOM_DEFENDER rules are scoped"
            fi
        else
            warn "HONEYBOOM_DEFENDER chain not installed (defender stopped?)"
        fi
    else
        warn "live iptables not inspected (needs root)"
    fi
else
    warn "iptables not installed on this box (dev environment)"
fi

# ---------------------------------------------------------------------------
# 5. nginx / API port wiring
# ---------------------------------------------------------------------------
section "5/7 nginx / API port wiring"
ENV_FILE="$SERVER_DIR/config/.env"
if [ -f "$ENV_FILE" ]; then
    env_get() { grep -E "^$1=" "$ENV_FILE" | tail -1 | cut -d= -f2- | tr -d '"' | tr -d "'" | tr -d ' '; }
    api_port="$(env_get PORT_API)"; admin_port="$(env_get PORT_ADMIN_PANEL)"
    ws_port="$(env_get PORT_WEBSOCKET)"; peer_port="$(env_get PORT_PEER)"
    if [ "$api_port" = "8443" ] && [ "$admin_port" = "3001" ] \
        && [ "$ws_port" = "8080" ] && [ "$peer_port" = "9080" ]; then
        pass "config/.env ports: API 8443, admin 3001, websocket 8080, peer 9080"
    else
        fail "config/.env ports drifted: API=${api_port:-?} admin=${admin_port:-?} ws=${ws_port:-?} peer=${peer_port:-?}"
    fi
else
    warn "config/.env not found (deployment-specific file)"
fi

check_nginx_site() {
    local file="$1" label="$2" required="$3"
    if [ ! -f "$file" ]; then
        [ "$required" = "required" ] && fail "$label missing: $file" || warn "$label not installed: $file"
        return
    fi
    if grep -qE '127\.0\.0\.1:8000' "$file"; then
        fail "$label still points at 127.0.0.1:8000"
    else
        pass "$label does not use :8000"
    fi
    if grep -qE '127\.0\.0\.1:8443' "$file"; then
        pass "$label upstream is 127.0.0.1:8443"
    else
        fail "$label does not proxy to 127.0.0.1:8443"
    fi
    if grep -q 'proxy_ssl_verify off' "$file"; then
        pass "$label sets proxy_ssl_verify off (self-signed API cert)"
    else
        fail "$label is missing 'proxy_ssl_verify off'"
    fi
    if grep -qE '^[[:space:]]*listen[[:space:]]+8443' "$file"; then
        fail "$label listens on 8443 while the API owns that port"
    else
        pass "$label does not listen on 8443"
    fi
}

check_nginx_site "$SERVER_DIR/nginx-freetime-api.conf" "shipped nginx template" required
check_nginx_site "/etc/nginx/sites-available/freetime-api" "installed nginx site" optional

if [ -f "$SERVER_DIR/start-all.sh" ]; then
    if grep -qE '^API_PORT=8443' "$SERVER_DIR/start-all.sh"; then
        pass "start-all.sh defaults API_PORT=8443"
    else
        fail "start-all.sh does not default API_PORT=8443"
    fi
fi

if command -v ss >/dev/null 2>&1; then
    if ss -ltn 2>/dev/null | grep -qE ':8443[[:space:]]'; then
        if ss -ltnp 2>/dev/null | grep -qE ':8443[[:space:]].*nginx'; then
            fail "nginx is listening on 8443 (the API must own that port)"
        else
            pass "port 8443 is owned by the API, not nginx"
        fi
    else
        warn "nothing listening on 8443 right now (server not started)"
    fi
fi

# ---------------------------------------------------------------------------
# 6. Memory verify + stats (read-only)
# ---------------------------------------------------------------------------
section "6/7 memory verify + stats (read-only)"
if [ -f "$DB" ] && [ -f "$IMPORTER" ]; then
    if verify_out="$(run_importer verify 2>&1)"; then
        pass "memory verify passed"
        printf '%s\n' "$verify_out" | grep -E '^\[stats\]' | sed 's/^/         /' || true
    else
        fail "memory verify failed"
        printf '%s\n' "$verify_out" | sed 's/^/         /' | tail -20
    fi
    if stats_out="$(run_importer stats 2>/dev/null)"; then
        active="$(printf '%s' "$stats_out" | python3 -c 'import json,sys; d=json.load(sys.stdin); print(d["active"], d["tracked_ips"], d["events"])' 2>/dev/null || echo "? ? ?")"
        pass "memory stats: active/tracked/events = $active"
    else
        fail "memory stats failed"
    fi
    if [ -f "$MEMORY_DIR/state-summary.json" ]; then
        state_ports="$(python3 -c 'import json,sys; print(",".join(str(p) for p in json.load(open(sys.argv[1]))["ports"]))' "$MEMORY_DIR/state-summary.json" 2>/dev/null || true)"
        if [ -n "$state_ports" ] && [ "$(port_set "$state_ports")" = "$(port_set "$EXPECTED_PORTS")" ]; then
            pass "state files advertise the 15-port scope"
        else
            warn "state-summary.json scope missing or stale (run sync)"
        fi
    else
        warn "state-summary.json missing (run sync)"
    fi
else
    warn "skipping memory verify (database or importer missing)"
fi

# ---------------------------------------------------------------------------
# 7. Tooling-v2 integrity / --fix
# ---------------------------------------------------------------------------
TOOLING_FILES=(
    honeypot_memory.py
    restore-firewall.sh
    schema.sql
    snapshot-before-update.sh
    upgrade-check.sh
    make-code-snapshot.sh
    README.md
    MEMORY_CONTRACT.md
    UPGRADE.md
)

tooling_v2_compatible() {
    [ -f "$TOOLING_V2/honeypot_memory.py" ] || return 1
    grep -qE '^SCHEMA_VERSION[[:space:]]*=[[:space:]]*2$' \
        "$TOOLING_V2/honeypot_memory.py" 2>/dev/null || return 1
    # An old "schema v2" importer also declares SCHEMA_VERSION=2.  Require the
    # real legacy copier marker before allowing --fix to copy it over live.
    grep -qE '^LEGACY_MIGRATION_VERSION[[:space:]]*=[[:space:]]*1$' \
        "$TOOLING_V2/honeypot_memory.py" 2>/dev/null || return 1
    return 0
}

tooling_drift() {
    # Echo one line per problem; empty output means the tree is consistent.
    if [ ! -d "$TOOLING_V2" ]; then
        echo "tooling-v2 dir missing: $TOOLING_V2"
        return
    fi
    if ! tooling_v2_compatible; then
        echo "tooling-v2 importer is missing the legacy->v2 migration (refusing to copy it over live)"
        return
    fi
    for name in "${TOOLING_FILES[@]}"; do
        local live="$LIVE_TOOLING/$name" canon="$TOOLING_V2/$name"
        if [ ! -f "$live" ]; then
            echo "missing in live tooling: $name"
        elif [ ! -f "$canon" ]; then
            echo "missing canonical copy: $name"
        elif ! cmp -s "$live" "$canon"; then
            echo "drift: $name differs from tooling-v2"
        fi
    done
}

check_tooling() {
    local drift
    drift="$(tooling_drift)"
    if [ -z "$drift" ]; then
        pass "all ${#TOOLING_FILES[@]} tooling files match tooling-v2"
        return
    fi

    if [ "$FIX" -eq 1 ] && [ -d "$TOOLING_V2" ] && tooling_v2_compatible; then
        local copied=0
        for name in "${TOOLING_FILES[@]}"; do
            if [ -f "$TOOLING_V2/$name" ]; then
                cp -p "$TOOLING_V2/$name" "$LIVE_TOOLING/$name" && copied=$((copied+1))
            fi
        done
        chmod +x "$LIVE_TOOLING/honeypot_memory.py" 2>/dev/null || true
        chmod +x "$LIVE_TOOLING"/*.sh 2>/dev/null || true
        drift="$(tooling_drift)"
        if [ -z "$drift" ]; then
            pass "--fix restored $copied tooling file(s) from tooling-v2"
            return
        fi
        fail "--fix could not fully restore tooling-v2"
    fi

    while IFS= read -r line; do
        [ -n "$line" ] && fail "$line"
    done <<< "$drift"
    detail "re-run with --fix to restore tooling-v2/ files"
}

section "7/7 tooling-v2 integrity"
check_tooling

# ---------------------------------------------------------------------------
# Summary
# ---------------------------------------------------------------------------
echo
echo -e "${BOLD}Summary:${NC} ${GREEN}${N_PASS} pass${NC}, ${YELLOW}${N_WARN} warn${NC}, ${RED}${N_FAIL} fail${NC}"
for name in honeypot_memory.py restore-firewall.sh; do
    [ -f "$LIVE_TOOLING/$name" ] || detail "missing $LIVE_TOOLING/$name"
done

if [ "$N_FAIL" -gt 0 ]; then
    echo -e "${RED}NOT SAFE TO START${NC} - fix the FAIL items above first."
    exit 1
fi
echo -e "${GREEN}SAFE TO START${NC} - memory layer, scope and wiring are consistent."
exit 0
