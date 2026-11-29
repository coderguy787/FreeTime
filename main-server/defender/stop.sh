#!/bin/bash
# Server Defender - Stop Script
# Stops the honeypot/defender service

set +m

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR" || exit 1

echo ""
echo "========================================"
echo "Server Defender Shutdown"
echo "========================================"
echo ""

GRACEFUL_SHUTDOWN_TIMEOUT=5

echo "Stopping Server Defender..."

if [ -f "$SCRIPT_DIR/.defender-pid" ]; then
    PID=$(cat "$SCRIPT_DIR/.defender-pid")
    if ps -p "$PID" > /dev/null 2>&1; then
        kill "$PID" 2>/dev/null
        sleep "$GRACEFUL_SHUTDOWN_TIMEOUT"
        if ps -p "$PID" > /dev/null 2>&1; then
            echo "[WARN] Server Defender did not stop gracefully, force killing..."
            kill -9 "$PID" 2>/dev/null
        fi
    fi
    rm -f "$SCRIPT_DIR/.defender-pid"
    echo "[OK] Server Defender stopped"
else
    echo "[WARN] No defender running (PID file not found)"
fi

# Remove the defender's firewall rules (root only)
if [ "$(id -u)" -eq 0 ]; then
    IPT="$(command -v iptables 2>/dev/null || echo /usr/sbin/iptables)"
    if [ -x "$IPT" ]; then
        if "$IPT" -F HONEYBOOM_DEFENDER 2>/dev/null \
            && "$IPT" -D INPUT -j HONEYBOOM_DEFENDER 2>/dev/null \
            && "$IPT" -X HONEYBOOM_DEFENDER 2>/dev/null; then
            echo "[OK] iptables chain HONEYBOOM_DEFENDER flushed and removed"
        fi
    fi
fi

echo "Cleaning up any stray defender processes..."
(pkill -9 -f "defender/start.js" && pkill -9 -f "defender/defender.js") >/dev/null 2>&1 || true

echo "Releasing honeypot ports..."
for port in 2222 8888 2121 3307 6380 4444 8080; do
    pids=$(lsof -ti:$port 2>/dev/null)
    if [ -n "$pids" ]; then
        echo " Port $port released (was PID: $pids)"
        echo "$pids" | xargs -r kill -9 2>/dev/null || true
    fi
done

sleep 1

echo ""
echo "========================================"
echo "Shutdown Complete"
echo "========================================"
echo ""
echo "[OK] Server Defender is no longer protecting the server"
echo ""

# Optional restart
if [ "$1" = "restart" ]; then
    echo ""
    echo "========================================"
    echo "Restarting Server Defender..."
    echo "========================================"
    echo ""
    sleep 2
    if [ -f "$SCRIPT_DIR/start.sh" ]; then
        bash "$SCRIPT_DIR/start.sh"
    else
        echo "[ERROR] start.sh not found"
        exit 1
    fi
fi