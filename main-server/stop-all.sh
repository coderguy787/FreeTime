#!/bin/bash

set +m

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$SCRIPT_DIR" || exit 1

# Some terminal sessions arrive with output post-processing or ONLCR turned off
# (for example after a TUI/editor exited abnormally, or a client that does not
# do implicit CR on LF). With ONLCR off a newline moves the cursor down but
# keeps the current column, so every formatted line drifts further right and
# the whole output looks like a staircase. Restore normal newline handling so
# the aligned output below renders correctly. Harmless when already correct.
if [ -t 1 ]; then
    stty opost onlcr < /dev/tty 2>/dev/null || true
fi

section() {
    printf '\n============================================================\n'
    printf ' %s\n' "$1"
    printf '============================================================\n\n'
}

status() {
    local level="$1"
    shift
    printf '  [%-5s] %s\n' "$level" "$*"
}

detail() {
    printf '           %s\n' "$*"
}

NODE_BIN="${NODE_BIN:-$(command -v node 2>/dev/null || true)}"

section "FreeTime Master-Server Shutdown"

printf 'Sending shutdown notification to all users...\n'
NOTIFY_OK=false
if curl -sf -X POST http://localhost:8443/api/internal/broadcast-shutdown \
    -H "Content-Type: application/json" \
    --connect-timeout 5 \
    --max-time 10 > /dev/null 2>&1; then
    NOTIFY_OK=true
elif curl -skf -X POST https://localhost:8443/api/internal/broadcast-shutdown \
    -H "Content-Type: application/json" \
    --connect-timeout 5 \
    --max-time 10 > /dev/null 2>&1; then
    NOTIFY_OK=true
fi

if [ "$NOTIFY_OK" = true ]; then
    status OK "Shutdown notification sent"
else
    status WARN "API not reachable - notification skipped"
fi

sleep 3

GRACEFUL_SHUTDOWN_TIMEOUT=5

stop_service() {
    local pid_file=$1
    local service_name=$2
    local pid

    if [ ! -f "$pid_file" ]; then
        printf '  %-18s [SKIP]  no pid file\n' "$service_name"
        return 0
    fi

    pid=$(cat "$pid_file" 2>/dev/null)
    if [ -z "$pid" ] || ! ps -p "$pid" > /dev/null 2>&1; then
        rm -f "$pid_file"
        printf '  %-18s [SKIP]  not running\n' "$service_name"
        return 0
    fi

    kill "$pid" 2>/dev/null

    local waited=0
    while [ "$waited" -lt "$GRACEFUL_SHUTDOWN_TIMEOUT" ] && ps -p "$pid" > /dev/null 2>&1; do
        sleep 1
        waited=$((waited + 1))
    done

    if ps -p "$pid" > /dev/null 2>&1; then
        printf '  %-18s [WARN]  did not stop gracefully, force killing\n' "$service_name"
        kill -9 "$pid" 2>/dev/null
        sleep 1
    fi

    rm -f "$pid_file"
    printf '  %-18s [ OK ]  stopped\n' "$service_name"
}

section "Stopping Node.js Services"

stop_service ".api-pid" "API Server"
stop_service ".admin-pid" "Admin Panel"
stop_service ".websocket-pid" "WebSocket Server"
stop_service ".peer-pid" "Peer Network"

printf '\nCleaning up stray Node.js processes...\n'
(sudo pkill -9 -f "master-server-api" && sudo pkill -9 -f "admin-panel" && sudo pkill -9 -f "websocket-server" && sudo pkill -9 -f "peer-master-server") >/dev/null 2>&1 || true

printf 'Force-killing all processes on FreeTime ports...\n'
for port in 8443 3001 8080 9080; do
    pids=$(sudo lsof -ti:$port 2>/dev/null)
    if [ -n "$pids" ]; then
        printf '  port %-5s [KILL]  %s\n' "$port" "$pids"
        echo "$pids" | xargs -r sudo kill -9 2>/dev/null || true
    fi
done

sleep 2

status OK "All Node.js services stopped"

section "Stopping MongoDB Service"

printf 'Stopping MongoDB (systemd service)...\n'
sudo systemctl stop mongod 2>/dev/null || true
sleep 2

if sudo systemctl is-active --quiet mongod; then
    status WARN "MongoDB still running - forcing shutdown"
    sudo systemctl kill -s 9 mongod 2>/dev/null || true
    sleep 1
fi

if sudo systemctl is-active --quiet mongod; then
    status ERROR "MongoDB is still running"
else
    status OK "MongoDB stopped"
fi

section "Shutdown Complete"
status OK "All services stopped"

if [ "$1" = "restart" ]; then
    section "Restarting Services"

    sleep 3

    if [ -f "$SCRIPT_DIR/start-all.sh" ]; then
        bash "$SCRIPT_DIR/start-all.sh"
    else
        status ERROR "start-all.sh not found"
        exit 1
    fi
elif [ "$1" = "restart-admin" ]; then
    section "Restarting Admin Panel Only"

    sleep 2

    attempts=0
    max_attempts=10
    while [ $attempts -lt $max_attempts ]; do
        if ! lsof -Pi :3001 -sTCP:LISTEN -t >/dev/null 2>&1; then
            break
        fi
        sleep 1
        attempts=$((attempts + 1))
    done

    if [ -z "$NODE_BIN" ]; then
        status ERROR "node is not installed or not in PATH"
        exit 1
    fi

    printf 'Starting Admin Panel on port 3001...\n'
    cd "$SCRIPT_DIR" || exit 1
    nohup "$NODE_BIN" admin-panel/admin-panel-server.js > logs/admin-panel.log 2>&1 &
    ADMIN_PID=$!
    echo "$ADMIN_PID" > .admin-pid

    sleep 2

    if lsof -i :3001 > /dev/null 2>&1; then
        status OK "Admin Panel restarted on port 3001"
    else
        status ERROR "Admin Panel failed to start"
        detail "- tail -n 20 logs/admin-panel.log"
        tail -20 logs/admin-panel.log
        exit 1
    fi
elif [ "$1" = "restart-api" ]; then
    section "Restarting API Server Only"

    sleep 2

    attempts=0
    max_attempts=10
    while [ $attempts -lt $max_attempts ]; do
        if ! lsof -Pi :8443 -sTCP:LISTEN -t >/dev/null 2>&1; then
            break
        fi
        sleep 1
        attempts=$((attempts + 1))
    done

    if [ -z "$NODE_BIN" ]; then
        status ERROR "node is not installed or not in PATH"
        exit 1
    fi

    printf 'Starting API Server on port 8443...\n'
    cd "$SCRIPT_DIR" || exit 1
    nohup "$NODE_BIN" api/master-server-api.js > logs/api-service.log 2>&1 &
    API_PID=$!
    echo "$API_PID" > .api-pid

    sleep 3

    if lsof -i :8443 > /dev/null 2>&1; then
        status OK "API Server restarted on port 8443"
    else
        status ERROR "API Server failed to start"
        detail "- tail -n 20 logs/api-service.log"
        tail -20 logs/api-service.log
        exit 1
    fi
fi
