#!/bin/bash
# restore-firewall.sh - rebuild ONLY the scoped HONEYBOOM_DEFENDER chain
#
# Contract:
#   * rules match the honeypot/C2/app ports only (max 15, iptables multiport)
#   * never `-s <ip> -j DROP` on all ports
#   * never `OUTPUT -d <ip> -j DROP`
#   * never filter game/voice ports 25565/tcp, 19132/udp, 24454/udp
#   * only IPs with active = 1 in the durable DB get a rule
#   * legacy per-IP OUTPUT drops and legacy unscoped chain rules are removed
#
# Usage:
#   sudo ./restore-firewall.sh              # apply
#   ./restore-firewall.sh --dry-run         # print the plan, change nothing
#
# Environment:
#   HONEYBOOM_MEMORY_DIR  durable dir (default /home/furrmin/honeypot-memory)
#   HONEYPOT_SERVER_DIR   code tree (default: parent of this script)
#   HONEYBOOM_PORTS       15-port scope override (same default as the importer)

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [ -n "${HONEYPOT_SERVER_DIR:-}" ]; then
    SERVER_DIR="$HONEYPOT_SERVER_DIR"
elif [ -d "$SCRIPT_DIR/../master-server" ]; then
    # Running from the durable folder: <root>/honeypot-memory -> <root>/master-server
    SERVER_DIR="$(cd "$SCRIPT_DIR/../master-server" && pwd)"
else
    SERVER_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
fi

if [ -z "${HONEYBOOM_MEMORY_DIR:-}" ]; then
    if [ -f "$SCRIPT_DIR/honeypot.db" ]; then
        MEMORY_DIR="$SCRIPT_DIR"
    else
        MEMORY_DIR="/home/furrmin/honeypot-memory"
    fi
else
    MEMORY_DIR="$HONEYBOOM_MEMORY_DIR"
fi

CHAIN="HONEYBOOM_DEFENDER"
DEFAULT_PORTS="443,2121,2222,3001,3002,3003,3004,3005,3307,4444,6380,8080,8443,8888,9080"

DRY_RUN=0
for arg in "$@"; do
    case "$arg" in
        --dry-run|-n) DRY_RUN=1 ;;
        --help|-h)
            echo "Usage: $0 [--dry-run]"
            exit 0
            ;;
        *)
            echo "unknown argument: $arg" >&2
            exit 2
            ;;
    esac
done

RED='\033[0;31m'; GREEN='\033[0;32m'; YELLOW='\033[1;33m'; CYAN='\033[0;36m'; NC='\033[0m'
info()  { echo -e "${CYAN}[info]${NC} $*"; }
ok()    { echo -e "${GREEN}[ ok ]${NC} $*"; }
warn()  { echo -e "${YELLOW}[warn]${NC} $*"; }
die()   { echo -e "${RED}[fail]${NC} $*" >&2; exit 1; }

# --- locate the importer -----------------------------------------------------
IMPORTER=""
for candidate in \
    "$SERVER_DIR/honeypot-memory/honeypot_memory.py" \
    "$MEMORY_DIR/tooling-v2/honeypot_memory.py" \
    "$MEMORY_DIR/honeypot_memory.py" \
    "$SCRIPT_DIR/honeypot_memory.py"; do
    if [ -f "$candidate" ]; then
        IMPORTER="$candidate"
        break
    fi
done
[ -n "$IMPORTER" ] || die "honeypot_memory.py not found (set HONEYPOT_SERVER_DIR)"

# --- port scope --------------------------------------------------------------
PORTS="${HONEYBOOM_PORTS:-}"
if [ -z "$PORTS" ]; then
    if PORTS="$(
        HONEYBOOM_MEMORY_DIR="$MEMORY_DIR" HONEYPOT_SERVER_DIR="$SERVER_DIR" \
            python3 "$IMPORTER" ports 2>/dev/null
    )"; then
        :
    else
        PORTS="$DEFAULT_PORTS"
    fi
fi

# Hard validation: reject the forbidden game/voice ports and the >15 limit.
if printf '%s' "$PORTS" | tr ',' '\n' | grep -qE '^(25565|19132|24454)$'; then
    die "scope must never contain game/voice ports 25565, 19132 or 24454"
fi
port_count=$(printf '%s' "$PORTS" | tr ',' '\n' | grep -c .)
[ "$port_count" -ge 1 ] || die "empty port scope"
[ "$port_count" -le 15 ] || die "iptables multiport accepts at most 15 ports (got $port_count)"
info "scope: $PORTS ($port_count ports, game/voice never filtered)"

# --- active IPs --------------------------------------------------------------
ACTIVE_IPS=""
if [ -f "$MEMORY_DIR/honeypot.db" ]; then
    ACTIVE_IPS="$(
        HONEYBOOM_MEMORY_DIR="$MEMORY_DIR" HONEYPOT_SERVER_DIR="$SERVER_DIR" \
            python3 "$IMPORTER" list-active 2>/dev/null || true
    )"
else
    die "durable database missing: $MEMORY_DIR/honeypot.db (refusing to create an empty one)"
fi

active_count=0
while IFS= read -r ip; do
    [ -n "$ip" ] || continue
    case "$ip" in
        *[!0-9a-fA-F:.]*) die "refusing unsafe IP from DB: $ip" ;;
    esac
    active_count=$((active_count + 1))
done <<< "$(printf '%s\n' "$ACTIVE_IPS")"

# --- iptables ----------------------------------------------------------------
IPTABLES="${IPTABLES:-}"
if [ -z "$IPTABLES" ]; then
    for candidate in /usr/sbin/iptables /sbin/iptables "$(command -v iptables 2>/dev/null || true)"; do
        if [ -n "$candidate" ] && [ -x "$candidate" ]; then
            IPTABLES="$candidate"
            break
        fi
    done
fi
[ -n "$IPTABLES" ] || die "iptables not found"

if [ "$DRY_RUN" -eq 0 ] && [ "$(id -u)" -ne 0 ]; then
    die "must run as root (iptables); re-run with sudo or use --dry-run"
fi

run() {
    if [ "$DRY_RUN" -eq 1 ]; then
        echo "  + $*"
    else
        "$@"
    fi
}

info "active blocks in durable DB: $active_count"

# 1) Remove legacy OUTPUT per-IP drops (forbidden: blocks the server's replies
#    to every port, including game/voice).
if [ "$DRY_RUN" -eq 0 ]; then
    while IFS= read -r rule; do
        [ -n "$rule" ] || continue
        read -r -a words <<< "$rule"
        # words = -A OUTPUT -d <ip> -j DROP
        if "$IPTABLES" -D "${words[1]}" "${words[@]:2}" 2>/dev/null; then
            info "removed legacy rule: $rule"
        fi
    done < <("$IPTABLES" -S OUTPUT 2>/dev/null | grep -E '^-A OUTPUT -d [^ ]+ -j (DROP|REJECT)$' || true)
else
    echo "  + remove every legacy: -A OUTPUT -d <ip> -j DROP"
fi

# 2) Remove legacy unscoped all-port INPUT drops (forbidden).
if [ "$DRY_RUN" -eq 0 ]; then
    while IFS= read -r rule; do
        [ -n "$rule" ] || continue
        read -r -a words <<< "$rule"
        if "$IPTABLES" -D "${words[1]}" "${words[@]:2}" 2>/dev/null; then
            info "removed legacy unscoped rule: $rule"
        fi
    done < <("$IPTABLES" -S INPUT 2>/dev/null | grep -E '^-A INPUT -s [^ ]+ -j (DROP|REJECT)$' || true)
else
    echo "  + remove every legacy: -A INPUT -s <ip> -j DROP (no -p multiport)"
fi

# 3) Rebuild our chain.  -F drops legacy unscoped rules inside it, including
#    old `-s <ip> -j DROP` entries.
if [ "$DRY_RUN" -eq 1 ]; then
    echo "  + iptables -N $CHAIN 2>/dev/null || true"
    echo "  + iptables -F $CHAIN"
else
    "$IPTABLES" -N "$CHAIN" 2>/dev/null || true
    "$IPTABLES" -F "$CHAIN"
fi

# 4) INPUT jump exactly once.
if [ "$DRY_RUN" -eq 0 ]; then
    jumps=$("$IPTABLES" -S INPUT 2>/dev/null | grep -c -- "-j $CHAIN" || true)
    while [ "${jumps:-0}" -gt 1 ]; do
        "$IPTABLES" -D INPUT -j "$CHAIN"
        jumps=$((jumps - 1))
    done
    if [ "${jumps:-0}" -eq 0 ]; then
        "$IPTABLES" -I INPUT 1 -j "$CHAIN"
        info "installed INPUT -j $CHAIN (once)"
    fi
else
    echo "  + ensure exactly one: iptables -I INPUT 1 -j $CHAIN"
fi

# 5) Guard rules: loopback and established connections always pass.
if [ "$DRY_RUN" -eq 1 ]; then
    echo "  + iptables -A $CHAIN -i lo -j RETURN"
    echo "  + iptables -A $CHAIN -m state --state ESTABLISHED,RELATED -j RETURN"
else
    "$IPTABLES" -C "$CHAIN" -i lo -j RETURN 2>/dev/null \
        || "$IPTABLES" -A "$CHAIN" -i lo -j RETURN
    "$IPTABLES" -C "$CHAIN" -m state --state ESTABLISHED,RELATED -j RETURN 2>/dev/null \
        || "$IPTABLES" -A "$CHAIN" -m state --state ESTABLISHED,RELATED -j RETURN
fi

# 6) Scoped drop rules, active = 1 only.
while IFS= read -r ip; do
    [ -n "$ip" ] || continue
    case "$ip" in
        *[!0-9a-fA-F:.]*) die "refusing unsafe IP from DB: $ip" ;;
    esac
    run "$IPTABLES" -A "$CHAIN" -s "$ip" -p tcp -m multiport --dports "$PORTS" -j DROP
done <<< "$(printf '%s\n' "$ACTIVE_IPS")"

if [ "$DRY_RUN" -eq 1 ]; then
    ok "dry-run: would install $active_count scoped rules (no changes made)"
    exit 0
fi

ok "restored $active_count scoped rule(s) in $CHAIN; game/voice ports untouched"
