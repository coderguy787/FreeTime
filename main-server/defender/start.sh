#!/bin/bash
# Server Defender - Report TUI Launcher
# Starts TUI with report of all attackers that attacked or scanned the honeypot and protected ports
# Actual scanner/defender is run and stopped by defender.sh

set +m

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR" || exit 1

LOG_DIR="$SCRIPT_DIR/logs"
mkdir -p "$LOG_DIR"

echo ""

echo "========================================"
echo "Server Defender - Attack Report TUI"
echo "========================================"
echo ""

# ASCII logo
if [ -f "$SCRIPT_DIR/ascii.txt" ]; then
    printf '\033[31m'
    cat "$SCRIPT_DIR/ascii.txt"
    printf '\033[0m'
fi
echo ""

# Check if Python3 is available
if ! command -v python3 &> /dev/null; then
    echo "[ERROR] python3 is not installed"
    exit 1
fi

echo "[OK] Launching attack report TUI..."
echo "[INFO] Showing attackers from honeypot and protected ports"
echo "[INFO] Press 'q' to quit, Tab to switch panels"
echo ""

# Launch TUI
exec python3 "$SCRIPT_DIR/tui.py"
