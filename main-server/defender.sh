#!/bin/bash
# defender.sh - Server Defender Manager
# Starts the defender and shows live logs, statistics, IP classifications,
# honeypot activity, and connection events.
#
# Usage:
#   ./defender.sh              # Start defender + show live dashboard
#   ./defender.sh --start      # Start defender only
#   ./defender.sh --stop       # Stop all defender services (apps untouched)
#   ./defender.sh --status     # Show status
#   ./defender.sh --logs       # Show live logs
#   ./defender.sh --ips        # Show IP classifications
#   ./defender.sh --ips-dashboard  # Show attacker IP dashboard TUI (real IP detection)
#   ./defender.sh --honeypot   # Show honeypot activity
#   ./defender.sh --stats      # Show statistics
#   ./defender.sh --actions    # Show recent actions/events

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEFENDER_DIR="$SCRIPT_DIR/defender"
LOG_DIR="$DEFENDER_DIR/logs"
PID_FILE="$DEFENDER_DIR/.defender-pid"
MONGO_USER_DIR="$SCRIPT_DIR/mongodb_user"
MEMORY_DIR="${HONEYBOOM_MEMORY_DIR:-/home/furrmin/honeypot-memory}"
MEMORY_IMPORTER="$SCRIPT_DIR/honeypot-memory/honeypot_memory.py"

# Colors
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BLUE='\033[0;34m'
CYAN='\033[0;36m'
MAGENTA='\033[0;35m'
NC='\033[0m'

log_info() { echo -e "${BLUE}[INFO]${NC} $1"; }
log_ok() { echo -e "${GREEN}[OK]${NC} $1"; }
log_warn() { echo -e "${YELLOW}[WARN]${NC} $1"; }
log_error() { echo -e "${RED}[ERROR]${NC} $1"; }
log_header() { echo -e "${CYAN}========================================${NC}"; echo -e "${CYAN}  $1${NC}"; echo -e "${CYAN}========================================${NC}"; }

# Print the ASCII logo from defender/ascii.txt (same one start.sh/defender.js print)
show_logo() {
    if [ -f "$DEFENDER_DIR/ascii.txt" ]; then
        printf '%b' "$RED"
        cat "$DEFENDER_DIR/ascii.txt"
        printf '%b' "$NC"
        echo ""
    else
        log_warn "Logo not found: $DEFENDER_DIR/ascii.txt"
    fi
}

# Check if defender is running
is_running() {
    if [ -f "$PID_FILE" ]; then
        local pid=$(cat "$PID_FILE")
        if kill -0 "$pid" 2>/dev/null; then
            return 0
        fi
    fi
    return 1
}

# Start defender
start_defender() {
    log_header "Starting Server Defender"
    
    if is_running; then
        log_warn "Defender already running (PID: $(cat $PID_FILE))"
        return 0
    fi
    
    if [ ! -d "$DEFENDER_DIR" ]; then
        log_error "Defender directory not found: $DEFENDER_DIR"
        exit 1
    fi
    
    cd "$DEFENDER_DIR"
    
    # Check Node.js
    if ! command -v node &> /dev/null; then
        log_error "Node.js not found"
        exit 1
    fi
    
    show_logo
    
    # Log file must be writable (a `sudo defender/start.sh` run leaves it root-owned)
    if ! touch "$LOG_DIR/defender.log" 2>/dev/null; then
        log_error "Cannot write $LOG_DIR/defender.log"
        echo -e "        It is root-owned from a previous sudo run. Fix with:"
        echo -e "        sudo chown -R $(id -un):$(id -gn) $LOG_DIR"
        exit 1
    fi
    
    # Start defender.
    # setsid puts node in its own session so Ctrl+C / closing the terminal
    # doesn't kill it (same promise start.sh makes: runs in background).
    # Without setsid, $! would still be node's PID (setsid execs in place here).
    if command -v setsid &> /dev/null; then
        setsid nohup node start.js >> "$LOG_DIR/defender.log" 2>&1 &
    else
        nohup node start.js >> "$LOG_DIR/defender.log" 2>&1 &
    fi
    local pid=$!
    echo "$pid" > "$PID_FILE"
    
    sleep 3
    
    if kill -0 "$pid" 2>/dev/null; then
        log_ok "Defender started (PID: $pid)"
    else
        log_error "Defender failed to start"
        tail -20 "$LOG_DIR/defender.log"
        exit 1
    fi
}

# Does this PID belong to the defender? Only paths inside the defender folder
# count, so editors/viewers that merely mention the folder are never matched.
proc_is_defender() {
    local p="$1" cwd cmd
    cwd=$(readlink -f "/proc/$p/cwd" 2>/dev/null || true)
    [ "$cwd" = "$DEFENDER_DIR" ] && return 0
    cmd=$(tr '\0' ' ' < "/proc/$p/cmdline" 2>/dev/null || true)
    case "$cmd" in
        *"$DEFENDER_DIR/"*) return 0 ;;
    esac
    return 1
}

# Kill defender-owned helpers: TUI viewers and anything still listening on a
# defender port from the defender folder. Non-defender processes are left alone.
stop_defender_helpers() {
    local p port cmd cwd

    # TUI viewers - only python processes actually running defender/tui.py
    # (a `vim defender/tui.py` or any unrelated shell never matches)
    for p in $(pgrep -f "python3? .*tui\.py" 2>/dev/null || true); do
        cmd=$(tr '\0' ' ' < "/proc/$p/cmdline" 2>/dev/null || true)
        cwd=$(readlink -f "/proc/$p/cwd" 2>/dev/null || true)
        case "$cmd" in
            *defender/tui.py*)
                if kill "$p" 2>/dev/null; then
                    log_ok "Defender TUI viewer stopped (PID $p)"
                fi
                ;;
            *)
                if [ "$cwd" = "$DEFENDER_DIR" ] && kill "$p" 2>/dev/null; then
                    log_ok "Defender TUI viewer stopped (PID $p)"
                fi
                ;;
        esac
    done

    # Leftover listeners on defender ports
    if command -v lsof &> /dev/null; then
        for port in 2222 8888 2121 3307 6380 4444; do
            for p in $(lsof -tiTCP:"$port" -sTCP:LISTEN 2>/dev/null || true); do
                if proc_is_defender "$p"; then
                    if kill "$p" 2>/dev/null; then
                        log_ok "Killed leftover defender listener on port $port (PID $p)"
                    fi
                else
                    log_warn "Port $port still held by PID $p (not defender-owned) - left alone"
                fi
            done
        done
    fi
    return 0
}

# Remove the defender's firewall rules (its iptables chain) - root only
flush_firewall() {
    if [ "$(id -u)" -ne 0 ]; then
        return 0
    fi
    local ipt
    ipt="$(command -v iptables 2>/dev/null || echo /usr/sbin/iptables)"
    [ -x "$ipt" ] || return 0
    if "$ipt" -F HONEYBOOM_DEFENDER 2>/dev/null \
        && "$ipt" -D INPUT -j HONEYBOOM_DEFENDER 2>/dev/null \
        && "$ipt" -X HONEYBOOM_DEFENDER 2>/dev/null; then
        log_ok "iptables chain HONEYBOOM_DEFENDER flushed and removed"
    fi
    return 0
}

# Stop defender
stop_defender() {
    log_header "Stopping Server Defender"
    
    if [ -f "$PID_FILE" ]; then
        local pid=$(cat "$PID_FILE")
        if kill -0 "$pid" 2>/dev/null; then
            if ! kill "$pid" 2>/dev/null; then
                # kill silently fails when the defender was started as root
                log_warn "Cannot signal PID $pid (started as root?)"
                echo -e "        Run: ${YELLOW}sudo ./defender.sh --stop${NC}  or  ${YELLOW}sudo defender/stop.sh${NC}"
                return 1
            fi
            sleep 2
            if kill -0 "$pid" 2>/dev/null; then
                kill -9 "$pid" 2>/dev/null || true
            fi
            log_ok "Defender stopped (PID: $pid)"
        else
            log_warn "Defender not running"
        fi
        rm -f "$PID_FILE"
    else
        log_warn "No PID file found"
        pkill -f "defender/start.js" 2>/dev/null || true
    fi
    
    # Belt and braces: node flushes its own chain on SIGTERM, this covers
    # the case where it had to be force-killed
    stop_defender_helpers
    flush_firewall
}

# Show status
show_status() {
    log_header "Server Defender Status"
    show_logo
    
    if is_running; then
        log_ok "Defender is running (PID: $(cat $PID_FILE))"
    else
        log_warn "Defender is NOT running"
    fi
    
    echo ""
    echo "Port scope (blocked per-attacker IP, 15 ports):"
    echo "  443, 2121, 2222, 3001-3005, 3307, 4444, 6380, 8080, 8443, 8888, 9080"
    echo "  Honeypot ports are scoped; game/voice ports"
    echo "  (25565/tcp, 19132/udp, 24454/udp) are never filtered."
    echo ""

    # Durable memory lives outside the code tree; show it if present.
    if [ -f "$MEMORY_DIR/honeypot.db" ] && [ -f "$MEMORY_IMPORTER" ] && command -v python3 >/dev/null 2>&1; then
        if memory_stats="$(HONEYBOOM_MEMORY_DIR="$MEMORY_DIR" HONEYPOT_SERVER_DIR="$SCRIPT_DIR" \
                python3 "$MEMORY_IMPORTER" stats 2>/dev/null)"; then
            printf '%s' "$memory_stats" | python3 -c 'import json,sys
d = json.load(sys.stdin)
print("Durable memory: %s (schema v%s)" % (d["db"], d["schema_version"]))
print("  %s tracked IPs, %s active blocks, %s durable unblocks" % (d["tracked_ips"], d["active"], d["unblocks"]))' 2>/dev/null \
                || log_warn "Durable memory present but stats could not be parsed"
        else
            log_warn "Durable memory present but stats failed"
        fi
        echo ""
    else
        echo "Durable memory: not installed (expected $MEMORY_DIR/honeypot.db)"
        echo ""
    fi
    
    # Show recent log entries
    if [ -f "$LOG_DIR/defender.log" ]; then
        echo "Recent log entries:"
        tail -10 "$LOG_DIR/defender.log" | sed 's/^/  /'
    fi
}

# Show live logs
show_logs() {
    log_header "Live Defender Logs"
    show_logo
    echo "Live tail of: $LOG_DIR/defender.log (written by defender/start.sh)"
    echo "Press Ctrl+C to stop watching"
    echo ""
    
    if [ -f "$LOG_DIR/defender.log" ]; then
        # -F follows across rotation/truncation, -n shows recent history first
        tail -n 40 -F "$LOG_DIR/defender.log"
    else
        log_warn "No log file found: $LOG_DIR/defender.log"
        log_info "Start the defender first: ./defender.sh --start  (or defender/start.sh)"
    fi
}

# Show IP classifications
show_ips() {
    log_header "IP Classifications"
    
    # Parse logs for IP-LOG entries
    if [ -f "$LOG_DIR/defender.log" ]; then
        echo "Recent IP classifications:"
        echo ""
        grep "\[IP-LOG\]" "$LOG_DIR/defender.log" 2>/dev/null | tail -30 | while read -r line; do
            # Color code based on classification
            if echo "$line" | grep -q "HACKER"; then
                echo -e "  ${RED}$line${NC}"
            elif echo "$line" | grep -q "USER"; then
                echo -e "  ${GREEN}$line${NC}"
            elif echo "$line" | grep -q "SERVICE"; then
                echo -e "  ${BLUE}$line${NC}"
            elif echo "$line" | grep -q "UNKNOWN"; then
                echo -e "  ${YELLOW}$line${NC}"
            else
                echo "  $line"
            fi
        done || true
    else
        log_warn "No log file found"
    fi
    
    echo ""
    echo "Summary:"
    if [ -f "$LOG_DIR/defender.log" ]; then
        local hackers=$(grep -c "\[IP-LOG\].*HACKER" "$LOG_DIR/defender.log" 2>/dev/null || echo "0")
        local users=$(grep -c "\[IP-LOG\].*USER" "$LOG_DIR/defender.log" 2>/dev/null || echo "0")
        local services=$(grep -c "\[IP-LOG\].*SERVICE" "$LOG_DIR/defender.log" 2>/dev/null || echo "0")
        local unknowns=$(grep -c "\[IP-LOG\].*UNKNOWN" "$LOG_DIR/defender.log" 2>/dev/null || echo "0")
        echo "  Hackers:  $hackers"
        echo "  Users:    $users"
        echo "  Services: $services"
        echo "  Unknown:  $unknowns"
    fi
}

# Show honeypot activity
show_honeypot() {
    log_header "Honeypot Activity"
    
    if [ -f "$LOG_DIR/defender.log" ]; then
        echo "Recent honeypot connections:"
        echo ""
        grep -i "honeypot\|trap\|probe" "$LOG_DIR/defender.log" 2>/dev/null | tail -30 | while read -r line; do
            echo "  $line"
        done || true
    else
        log_warn "No log file found"
    fi
    
    echo ""
    echo "Honeypot ports:"
    for port in 2222 8888 2121 3307 6380; do
        if lsof -Pi :$port -sTCP:LISTEN -t >/dev/null 2>&1; then
            echo -e "  Port $port: ${GREEN}LISTENING${NC}"
        else
            echo -e "  Port $port: ${RED}NOT LISTENING${NC}"
        fi
    done
}

# Show statistics
show_stats() {
    log_header "Server Defender Statistics"
    
    if [ -f "$LOG_DIR/defender.log" ]; then
        echo "Connection Statistics:"
        echo "  Total connections: $(grep -c "IP-LOG" "$LOG_DIR/defender.log" 2>/dev/null || echo "0")"
        echo "  Unique IPs: $(grep "IP-LOG" "$LOG_DIR/defender.log" 2>/dev/null | awk '{print $3}' | sort -u | wc -l)"
        echo ""
        echo "Attack Statistics:"
        echo "  SQL injection: $(grep -ci "sql" "$LOG_DIR/defender.log" 2>/dev/null || echo "0")"
        echo "  XSS: $(grep -ci "xss" "$LOG_DIR/defender.log" 2>/dev/null || echo "0")"
        echo "  Command injection: $(grep -ci "command" "$LOG_DIR/defender.log" 2>/dev/null || echo "0")"
        echo "  Path traversal: $(grep -ci "traversal\|path" "$LOG_DIR/defender.log" 2>/dev/null || echo "0")"
        echo ""
        echo "Blocked IPs: $(grep -c "Blocked" "$LOG_DIR/defender.log" 2>/dev/null || echo "0")"
        echo "Honeypot hits: $(grep -ci "honeypot" "$LOG_DIR/defender.log" 2>/dev/null || echo "0")"
    else
        log_warn "No log file found"
    fi
    
    echo ""
    echo "Protected ports:"
    for port in 443 8443 3001 3002 3003 3004 3005 8080 9080; do
        if lsof -Pi :$port -sTCP:LISTEN -t >/dev/null 2>&1; then
            echo -e "  Port $port: ${GREEN}LISTENING${NC}"
        else
            echo -e "  Port $port: ${RED}NOT LISTENING${NC}"
        fi
    done
}

# Show all actions/events
show_actions() {
    log_header "Server Actions & Events"
    
    if [ -f "$LOG_DIR/defender.log" ]; then
        echo "Recent actions (last 30):"
        echo ""
        tail -30 "$LOG_DIR/defender.log" | while read -r line; do
            if echo "$line" | grep -qi "block\|hack\|attack\|threat"; then
                echo -e "  ${RED}$line${NC}"
            elif echo "$line" | grep -qi "ip-log\|connection"; then
                echo -e "  ${GREEN}$line${NC}"
            elif echo "$line" | grep -qi "honeypot"; then
                echo -e "  ${YELLOW}$line${NC}"
            else
                echo "  $line"
            fi
        done
    else
        log_warn "No log file found"
    fi
}

# Show attacker IP dashboard TUI (real IP detection)
show_ips_dashboard() {
    log_header "Attacker IP Dashboard - Real IP Detection"
    echo "Launching interactive TUI for attacker IP analysis..."
    echo "This will show:"
    echo "  • Proxy IP (what the server sees)"
    echo "  • Real IP (discovered via X-Forwarded-For, WebRTC leaks)"
    echo "  • Classification (Hacker/User/Service/Unknown)"
    echo "  • Detection methods used"
    echo "  • Geolocation and threat intelligence"
    echo ""
    echo "Press Ctrl+C to exit"
    echo ""
    
    # Check if Python3 is available
    if ! command -v python3 &> /dev/null; then
        log_error "python3 is not installed"
        return 1
    fi
    
    # Check if dashboard script exists
    if [ ! -f "$DEFENDER_DIR/ip_dashboard.py" ]; then
        log_error "IP dashboard not found: $DEFENDER_DIR/ip_dashboard.py"
        return 1
    fi
    
    # Start defender if not running
    local started_here=0
    if ! is_running; then
        log_info "Defender not running, starting it first..."
        start_defender
        started_here=1
        sleep 3
    fi
    
    # Launch the IP dashboard TUI
    cd "$DEFENDER_DIR"
    python3 ip_dashboard.py
}

# Ctrl+C in the dashboard = shut down the defender AND every service it runs
# (honeypots, C2 listener, protected-port monitors). The master-server is NOT touched.
_dashboard_interrupt() {
    trap - INT TERM
    echo ""
    log_warn "Interrupt received - stopping all defender services (your apps keep running)..."
    if stop_defender; then
        log_ok "Defender stopped - honeypots, C2 listener, port monitors, firewall and TUI viewers released"
    else
        log_warn "Could not stop the defender (started as root?)"
        echo -e "        Run: ${YELLOW}sudo ./defender.sh --stop${NC}"
    fi
    echo ""
    exit 130
}

# Live dashboard
live_dashboard() {
    log_header "Live Defender Dashboard"
    
    # Ctrl+C shuts everything down (not just the view)
    trap '_dashboard_interrupt' INT TERM
    
    # Start defender if not running (start_defender prints the logo itself)
    local started_here=0
    if ! is_running; then
        start_defender
        started_here=1
    fi
    
    if [ "$started_here" -eq 0 ]; then
        show_logo
    fi
    
    echo -e "${CYAN}Live tail of:${NC} $LOG_DIR/defender.log"
    echo -e "${CYAN}Source:${NC}      defender (started by defender/start.sh or ./defender.sh --start)"
    echo -e "${YELLOW}Press Ctrl+C to stop the defender and exit${NC}"
    echo ""
    
    # Show live logs with color coding (-F follows log rotation/truncation)
    if [ -f "$LOG_DIR/defender.log" ]; then
        tail -n 40 -F "$LOG_DIR/defender.log" | while read -r line; do
            # Strip ANSI codes the defender already embedded, then color by category
            clean=$(printf '%s' "$line" | sed $'s/\x1b\\[[0-9;]*m//g')
            if printf '%s' "$clean" | grep -qi "HACKER\|block\|attack\|threat"; then
                echo -e "${RED}$clean${NC}"
            elif printf '%s' "$clean" | grep -qi "USER\|connection"; then
                echo -e "${GREEN}$clean${NC}"
            elif printf '%s' "$clean" | grep -qi "SERVICE\|honeypot"; then
                echo -e "${BLUE}$clean${NC}"
            elif printf '%s' "$clean" | grep -qi "UNKNOWN"; then
                echo -e "${YELLOW}$clean${NC}"
            else
                echo "$clean"
            fi
        done || true
        # Reached only if the log stream ended on its own - drop the shutdown trap
        trap - INT TERM
        echo ""
        log_warn "Log stream ended (file removed?) - restart with: ./defender.sh"
    else
        log_warn "No log file found: $LOG_DIR/defender.log"
    fi
}

# Main
case "${1:-dashboard}" in
    --start)
        start_defender
        ;;
    --stop)
        stop_defender
        ;;
    --status)
        show_status
        ;;
    --logs)
        show_logs
        ;;
    --ips)
        show_ips
        ;;
    --ips-dashboard)
        show_ips_dashboard
        ;;
    --honeypot)
        show_honeypot
        ;;
    --stats)
        show_stats
        ;;
    --actions)
        show_actions
        ;;
    --help|-h)
        echo "Usage: $0 [dashboard|--start|--stop|--status|--logs|--ips|--ips-dashboard|--honeypot|--stats|--actions|--help]"
        echo ""
        echo "  (no args)   Start defender + live dashboard (default)"
        echo "              Ctrl+C stops ALL defender services (honeypots, C2 listener,"
        echo "              port monitors, firewall rules, TUI viewers) and exits."
        echo "              SecureChatApp processes are never touched."
        echo "  --stop      Stop all defender services (same as Ctrl+C, no view)"
        echo "  --start     Start defender only"
        echo "  --status    Show defender status"
        echo "  --logs      Show live logs"
        echo "  --ips       Show IP classifications"
        echo "  --ips-dashboard  Show attacker IP dashboard TUI (real IP detection)"
        echo "  --honeypot  Show honeypot activity"
        echo "  --stats     Show statistics"
        echo "  --actions   Show recent actions/events"
        echo "  --help      Show this help"
        ;;
    *)
        live_dashboard
        ;;
esac