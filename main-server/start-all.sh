#!/bin/bash

set +m

API_PORT=8443
ADMIN_PORT=3001
WEBSOCKET_PORT=8080
PEER_PORT=9080
MONGODB_PORT=27017
REDIS_PORT=6379

SKIP_PEER=${SKIP_PEER:-0}

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PARENT_DIR="$(dirname "$SCRIPT_DIR")"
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

section "FreeTime Master-Server Startup"

echo "Checking prerequisites..."
echo ""

# resolve node to an absolute path so sudo invocations find it too
NODE_BIN="$(command -v node 2>/dev/null || true)"
NPM_BIN="$(command -v npm 2>/dev/null || true)"

if [ -z "$NODE_BIN" ]; then
    status WARN "node not in current PATH, searching common install locations..."
    for cand in \
        "$HOME/.nvm/versions/node/"*/bin/node \
        "$HOME/.local/bin/node" \
        /usr/local/bin/node \
        /usr/bin/node \
        /opt/node/bin/node \
        "${SUDO_USER:+$(getent passwd "$SUDO_USER" 2>/dev/null | cut -d: -f6)}/.nvm/versions/node/"*/bin/node \
        /root/.nvm/versions/node/"*/bin/node"
    do
        [ -x "$cand" ] && NODE_BIN="$cand" && break
    done
    if [ -n "$NODE_BIN" ]; then
        status WARN "Found node at: $NODE_BIN"
        if command -v npm &> /dev/null; then
            NPM_BIN="$(command -v npm 2>/dev/null || true)"
        fi
    fi
fi

if [ -z "$NODE_BIN" ]; then
    status ERROR "Node.js is not installed or not in PATH"
    exit 1
fi
NODE_VERSION="$("$NODE_BIN" --version)"
status OK "Node.js: $NODE_VERSION ($NODE_BIN)"

if [ -z "$NPM_BIN" ]; then
    npmdir="$(dirname "$NODE_BIN")"
    [ -x "$npmdir/npm" ] && NPM_BIN="$npmdir/npm"
fi
if [ -z "$NPM_BIN" ]; then
    status ERROR "npm is not installed or not in PATH"
    exit 1
fi

if [ ! -d "node_modules" ] || [ ! -d "node_modules/express" ]; then
    status WARN "Dependencies missing, installing..."
    "$NPM_BIN" install --production >/dev/null 2>&1
fi
status OK "npm dependencies found"

if [ ! -f "config/.env" ]; then
    status ERROR "config/.env not found"
    status ERROR "Please create config/.env with MongoDB and JWT configuration"
    exit 1
fi
status OK "Configuration file found"

echo "Loading environment variables from config/.env..."
TEMP_ENV_FILE="$(mktemp)"
tr -d '\r' < config/.env > "$TEMP_ENV_FILE"
set -a
source "$TEMP_ENV_FILE"
set +a
rm -f "$TEMP_ENV_FILE"

status INFO "Applying port overrides from config/.env (if present)"
if [ -n "$PORT_API" ]; then
    API_PORT="$PORT_API"
    status INFO "Using API port from config/.env: $API_PORT"
fi
if [ -n "$PORT_ADMIN_PANEL" ]; then
    ADMIN_PORT="$PORT_ADMIN_PANEL"
    status INFO "Using Admin panel port from config/.env: $ADMIN_PORT"
fi
if [ -n "$PORT_WEBSOCKET" ]; then
    WEBSOCKET_PORT="$PORT_WEBSOCKET"
    status INFO "Using WebSocket port from config/.env: $WEBSOCKET_PORT"
fi
if [ -n "$PORT_PEER" ]; then
    PEER_PORT="$PORT_PEER"
    status INFO "Using Peer port from config/.env: $PEER_PORT"
fi
export PORT_API ADMIN_PORT PORT_WEBSOCKET PORT_PEER

status OK "Environment variables loaded"

echo "Verifying environment variables..."
if [ -z "$JWT_SECRET" ]; then
    status ERROR "JWT_SECRET not set in config/.env"
    status ERROR "Add: JWT_SECRET=your-secret-key-here"
    exit 1
fi
status OK "JWT_SECRET is configured"

if [ -z "$MONGODB_URI" ]; then
    status WARN "MONGODB_URI not set, will use default: mongodb://admin:change_me@127.0.0.1:27017/freetime?authSource=admin"
fi

echo "Checking Docker installation..."
if command -v docker &> /dev/null; then
    DOCKER_VERSION=$(docker --version)
    status OK "Docker: $DOCKER_VERSION"
    DOCKER_AVAILABLE=true
else
    status WARN "Docker is not installed or not in PATH"
    DOCKER_AVAILABLE=false
fi

echo "Verifying MongoDB configuration..."
if [ -z "$MONGODB_URI" ]; then
    status WARN "MONGODB_URI not set, defaulting to mongodb://admin:change_me@127.0.0.1:27017/freetime?authSource=admin"
    MONGODB_URI="mongodb://admin:change_me@127.0.0.1:27017/freetime?authSource=admin"
fi
status OK "MongoDB URI: $MONGODB_URI"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

echo "Verifying HTTPS certificate configuration..."
DOMAIN="${DOMAIN:-example.com}"
SSL_CERT_PATH="${SSL_CERT:-/etc/letsencrypt/live/$DOMAIN/fullchain.pem}"
SSL_KEY_PATH="${SSL_KEY:-/etc/letsencrypt/live/$DOMAIN/privkey.pem}"
LOCAL_SSL_CERT_PATH="$SCRIPT_DIR/certs/fullchain.pem"
LOCAL_SSL_KEY_PATH="$SCRIPT_DIR/certs/privkey.pem"

if [ -f "$SSL_CERT_PATH" ] && [ -f "$SSL_KEY_PATH" ]; then
    status OK "Let's Encrypt certificates found - running in HTTPS/WSS mode"
    export SSL_CERT="$SSL_CERT_PATH"
    export SSL_KEY="$SSL_KEY_PATH"
elif [ -f "$LOCAL_SSL_CERT_PATH" ] && [ -f "$LOCAL_SSL_KEY_PATH" ]; then
    status OK "Local self-signed certificates found - running in HTTPS/WSS mode"
    export SSL_CERT="$LOCAL_SSL_CERT_PATH"
    export SSL_KEY="$LOCAL_SSL_KEY_PATH"
else
    status WARN "HTTPS certificates not found at:"
    detail "- Let's Encrypt: $SSL_CERT_PATH"
    detail "- Local fallback: $LOCAL_SSL_CERT_PATH"
    status WARN "Setting defaults anyway - services will attempt to use them"
    export SSL_CERT="$LOCAL_SSL_CERT_PATH"
    export SSL_KEY="$LOCAL_SSL_KEY_PATH"
fi

MONGODB_CONN=$(echo "$MONGODB_URI" | sed -E 's|mongodb://([^@/]*@)?||')
MONGODB_HOST=$(echo "$MONGODB_CONN" | sed -E 's|([^/:]+).*|\1|')
[ -z "$MONGODB_HOST" ] && MONGODB_HOST="127.0.0.1"
MONGODB_PORT=$(echo "$MONGODB_CONN" | sed -E 's|^[^/:]+:([0-9]+).*|\1|')
if [ -z "$MONGODB_PORT" ] || [ "$MONGODB_PORT" = "$MONGODB_CONN" ]; then
    MONGODB_PORT="27017"
fi

export MONGODB_URI

section "Starting MongoDB Service"

echo "Starting MongoDB (systemd service)..."
sudo systemctl start mongod
sleep 2

if sudo systemctl is-active --quiet mongod; then
    status OK "MongoDB service started successfully"
else
    status ERROR "Failed to start MongoDB service"
    status ERROR "Check systemd status with: sudo systemctl status mongod"
    status ERROR "Check logs with: sudo journalctl -u mongod -n 50"
    exit 1
fi

echo ""

echo "Validating MongoDB connectivity (attempting to connect to $MONGODB_HOST:$MONGODB_PORT)..."
if timeout 5 bash -c "cat < /dev/null > /dev/tcp/$MONGODB_HOST/$MONGODB_PORT" 2>/dev/null; then
    status OK "MongoDB is reachable at $MONGODB_HOST:$MONGODB_PORT"
else
    status WARN "Cannot connect to MongoDB at $MONGODB_HOST:$MONGODB_PORT"
    status WARN "Services will retry MongoDB connection automatically on startup"
fi
echo ""

echo "Cleaning up old processes..."
echo ""

(sudo pkill -9 -f "node api/master-server-api" && sudo pkill -9 -f "node admin-panel/admin-panel-server" && sudo pkill -9 -f "node websocket/securechat-websocket-server" && sudo pkill -9 -f "node peer-network/peer-master-server") >/dev/null 2>&1 || true

echo "Killing processes on target ports (8443, 3001, 8080, 9080)..."
for port in $API_PORT $ADMIN_PORT $WEBSOCKET_PORT $PEER_PORT; do
    pids=$(sudo lsof -ti:$port 2>/dev/null)
    if [ -n "$pids" ]; then
        printf '  port %-5s [KILL]  %s\n' "$port" "$pids"
        echo "$pids" | xargs -r sudo kill -9 2>/dev/null || true
    fi
done

echo "Waiting for ports to be released..."
for port in $API_PORT $ADMIN_PORT $WEBSOCKET_PORT $PEER_PORT; do
    attempts=0
    max_attempts=10
    while [ $attempts -lt $max_attempts ]; do
        if ! lsof -Pi :$port -sTCP:LISTEN -t >/dev/null 2>&1; then
            printf '  port %-5s [ OK ]  free\n' "$port"
            break
        fi
        printf '  port %-5s [WAIT]  in use (attempt %s/%s)\n' "$port" "$((attempts+1))" "$max_attempts"
        ((attempts++))
        sleep 1
    done

    if [ $attempts -ge $max_attempts ]; then
        printf '  port %-5s [WARN]  still in use after %s attempts - forcing kill\n' "$port" "$max_attempts"
        pids=$(sudo lsof -ti:$port 2>/dev/null)
        if [ -n "$pids" ]; then
            printf '  port %-5s [KILL]  %s\n' "$port" "$pids"
            echo "$pids" | xargs -r sudo kill -9 2>/dev/null || true
            sleep 2
        fi
    fi
done

sleep 2

status OK "Cleanup complete"
echo ""

echo "Verifying ports are available..."
echo ""

for port in $API_PORT $ADMIN_PORT $WEBSOCKET_PORT $PEER_PORT; do
    if lsof -Pi :$port -sTCP:LISTEN -t >/dev/null 2>&1; then
        status ERROR "Port $port is still in use"
        exit 1
    fi
done
status OK "All ports available"
echo ""

mkdir -p logs
rm -f logs/api-service.log logs/admin-panel.log logs/websocket.log logs/peer-network.log
touch logs/api-service.log logs/admin-panel.log logs/websocket.log logs/peer-network.log

status OK "Log files prepared"

section "Starting Services"

echo "Starting API Server with HTTPS + Socket.IO Support (port $API_PORT)..."
detail "- Provides: REST API + Socket.IO (HTTPS/WSS primary, HTTP/Polling fallback)"
detail "- HTTPS: Uses Let's Encrypt certificate (or falls back to HTTP)"
detail "- Socket.IO: Polling-first strategy for maximum compatibility"
detail "- Reliability: Automatic fallback if HTTPS unavailable"
sudo PORT_API=$API_PORT NODE_ENV=production MONGODB_URI="$MONGODB_URI" MONGO_TIMEOUT=$MONGO_TIMEOUT MONGO_POOL_SIZE=$MONGO_POOL_SIZE "$NODE_BIN" api/master-server-api.js >> logs/api-service.log 2>&1 &
API_PID=$!
echo $API_PID > .api-pid
status OK "API Server started (PID: $API_PID)"
sleep 3

echo "Starting Admin Panel (port $ADMIN_PORT)..."
detail "- Provides: Admin dashboard for user/server management"
detail "- Access: Restricted to localhost and LAN only"
detail "- Protocol: HTTP (not HTTPS, as this is for local admin use)"
PORT_ADMIN_PANEL=$ADMIN_PORT BIND_IP="0.0.0.0" MONGODB_URI="$MONGODB_URI" MONGO_TIMEOUT=$MONGO_TIMEOUT MONGO_POOL_SIZE=$MONGO_POOL_SIZE "$NODE_BIN" admin-panel/admin-panel-server.js >> logs/admin-panel.log 2>&1 &
ADMIN_PID=$!
echo $ADMIN_PID > .admin-pid
status OK "Admin Panel started (PID: $ADMIN_PID)"
sleep 2

echo "Configuring firewall rules for Admin Panel..."
if command -v ufw &> /dev/null; then
    sudo ufw allow from 127.0.0.1 to any port $ADMIN_PORT comment 'Admin Panel - Localhost' 2>/dev/null || true
    sudo ufw allow from 192.168.0.0/16 to any port $ADMIN_PORT comment 'Admin Panel - LAN (192.168.x.x)' 2>/dev/null || true
    sudo ufw allow from 10.0.0.0/8 to any port $ADMIN_PORT comment 'Admin Panel - LAN (10.x.x.x)' 2>/dev/null || true
    sudo ufw allow from 172.16.0.0/12 to any port $ADMIN_PORT comment 'Admin Panel - LAN (172.16-31.x.x)' 2>/dev/null || true
    status OK "UFW firewall rules applied"
elif command -v iptables &> /dev/null; then
    sudo iptables -A INPUT -p tcp --dport $ADMIN_PORT -s 127.0.0.1 -j ACCEPT 2>/dev/null || true
    sudo iptables -A INPUT -p tcp --dport $ADMIN_PORT -s 192.168.0.0/16 -j ACCEPT 2>/dev/null || true
    sudo iptables -A INPUT -p tcp --dport $ADMIN_PORT -s 10.0.0.0/8 -j ACCEPT 2>/dev/null || true
    sudo iptables -A INPUT -p tcp --dport $ADMIN_PORT -s 172.16.0.0/12 -j ACCEPT 2>/dev/null || true
    sudo iptables -A INPUT -p tcp --dport $ADMIN_PORT -j DROP 2>/dev/null || true
    status OK "iptables firewall rules applied"
else
    status WARN "No firewall detected - configure manually to restrict port $ADMIN_PORT to LAN only"
fi
sleep 2

echo "Starting WebSocket Server (port $WEBSOCKET_PORT)..."
detail "- Provides: Real-time bidirectional communication via Socket.IO"
detail "- Protocol: HTTP with WebSocket upgrade support"
detail "- Features: Message delivery, typing indicators, presence updates"
PORT_WEBSOCKET=$WEBSOCKET_PORT NODE_ENV=production MONGODB_URI="$MONGODB_URI" MONGO_TIMEOUT=$MONGO_TIMEOUT MONGO_POOL_SIZE=$MONGO_POOL_SIZE "$NODE_BIN" websocket/securechat-websocket-server.js >> logs/websocket.log 2>&1 &
WEBSOCKET_PID=$!
echo $WEBSOCKET_PID > .websocket-pid
status OK "WebSocket Server started (PID: $WEBSOCKET_PID)"
sleep 2

echo ""

if [ "$SKIP_PEER" = "0" ]; then
    echo "Starting Peer Network (port $PEER_PORT)..."
    nohup env PORT_PEER="$PEER_PORT" NODE_ENV="production" MONGODB_URI="$MONGODB_URI" MONGO_TIMEOUT="$MONGO_TIMEOUT" MONGO_POOL_SIZE="$MONGO_POOL_SIZE" SSL_CERT="$SSL_CERT" SSL_KEY="$SSL_KEY" "$NODE_BIN" peer-network/peer-master-server.js >> logs/peer-network.log 2>&1 &
    PEER_PID=$!
    echo $PEER_PID > .peer-pid
    status OK "Peer Network started (PID: $PEER_PID)"
    sleep 2
else
    status SKIP "Peer Network disabled (set SKIP_PEER=0 to enable)"
    PEER_PID=0
fi

check_health() {
    local port=$1
    local name=$2
    local scheme=${3:-http}
    local log_file=$4
    local attempt=0
    local max_attempts=15
    local status_code

    while [ "$attempt" -lt "$max_attempts" ]; do
        if [ "$scheme" = "https" ]; then
            status_code=$(timeout 2 curl -k -s -o /dev/null -w "%{http_code}" "https://localhost:$port/health" 2>/dev/null)
        else
            status_code=$(timeout 2 curl -s -o /dev/null -w "%{http_code}" "http://localhost:$port/health" 2>/dev/null)
        fi

        if [ "$status_code" = "200" ]; then
            printf '  %-16s [ OK ]  %s://localhost:%s/health (HTTP %s)\n' \
                "$name" "$scheme" "$port" "$status_code"
            return 0
        fi

        attempt=$((attempt + 1))
        sleep 1
    done

    printf '  %-16s [FAIL]  %s://localhost:%s/health (no response after %ss)\n' \
        "$name" "$scheme" "$port" "$max_attempts"
    if [ -n "$log_file" ]; then
        printf '           see %s\n' "$log_file"
    fi
    return 1
}

section "Service Health Status"

ALL_HEALTHY=true

API_SCHEME="http"
if [ "$API_PORT" -eq 8443 ] || [ "${HTTPS_ENABLED:-}" = "true" ]; then
    API_SCHEME="https"
fi

check_health "$API_PORT" "API Server" "$API_SCHEME" "logs/api-service.log" || ALL_HEALTHY=false
check_health "$ADMIN_PORT" "Admin Panel" "http" "logs/admin-panel.log" || ALL_HEALTHY=false
check_health "$WEBSOCKET_PORT" "WebSocket" "http" "logs/websocket.log" || ALL_HEALTHY=false

if [ "$SKIP_PEER" = "0" ]; then
    check_health "$PEER_PORT" "Peer Network" "https" "logs/peer-network.log" || ALL_HEALTHY=false
else
    printf '  %-16s [SKIP]  disabled (SKIP_PEER=1)\n' "Peer Network"
fi

section "Verifying Critical API Endpoints"

verify_endpoint() {
    local method=$1
    local endpoint=$2
    local port=$3
    local description=$4
    local scheme=${5:-https}
    local status_code

    status_code=$(timeout 3 curl -k -s -o /dev/null -w "%{http_code}" \
        -X "$method" "$scheme://localhost:$port$endpoint" 2>/dev/null)

    if [ "$status_code" = "000" ]; then
        printf '  %-26s [FAIL]  no response (%s)\n' "$description" "$endpoint"
        return 1
    fi

    printf '  %-26s [ OK ]  HTTP %s\n' "$description" "$status_code"
    return 0
}

verify_endpoint "GET" "/health" "$API_PORT" "Health check" "$API_SCHEME" || true
verify_endpoint "GET" "/api/health" "$API_PORT" "API health endpoint" "$API_SCHEME" || true
verify_endpoint "GET" "/api/socket.io/test" "$API_PORT" "Socket.IO test endpoint" "$API_SCHEME" || true

if [ "$ALL_HEALTHY" = true ]; then
    printf '\n  All services are healthy.\n'
else
    printf '\n  WARNING: some services are not ready yet.\n'
    printf '  They are starting in the background and may need a few moments.\n'
    printf '\n  Troubleshooting:\n'
    printf '    1. MongoDB: %s:%s\n' "$MONGODB_HOST" "$MONGODB_PORT"
    printf '    2. Logs:\n'
    detail "- tail -f logs/api-service.log"
    detail "- tail -f logs/admin-panel.log"
    detail "- tail -f logs/websocket.log"
    detail "- tail -f logs/peer-network.log"
    printf '    3. Ports in use: sudo lsof -i -P -n | grep LISTEN\n'
    printf '    4. HTTPS certificates:\n'
    detail "- /etc/letsencrypt/live/$DOMAIN/fullchain.pem"
    detail "- /etc/letsencrypt/live/$DOMAIN/privkey.pem"
fi

section "Startup Complete"

printf 'SERVICE ENDPOINTS\n'
printf '  %-14s %s\n' "API Server" "$API_SCHEME://localhost:$API_PORT/health"
printf '  %-14s %s\n' "" "(public: https://$DOMAIN/health)"
printf '  %-14s %s\n' "Admin Panel" "http://localhost:$ADMIN_PORT/health"
printf '  %-14s %s\n' "" "(LAN/localhost only)"
printf '  %-14s %s\n' "WebSocket" "http://localhost:$WEBSOCKET_PORT/health"
if [ "$SKIP_PEER" = "0" ]; then
    printf '  %-14s %s\n' "Peer Network" "https://localhost:$PEER_PORT/health"
else
    printf '  %-14s %s\n' "Peer Network" "disabled (SKIP_PEER=1)"
fi
printf '  %-14s %s\n' "Database" "$MONGODB_URI"

printf '\nMONITORING & LOGS\n'
printf '  %-14s %s\n' "API" "tail -f logs/api-service.log"
printf '  %-14s %s\n' "Admin" "tail -f logs/admin-panel.log"
printf '  %-14s %s\n' "WebSocket" "tail -f logs/websocket.log"
printf '  %-14s %s\n' "Peer" "tail -f logs/peer-network.log"
printf '  %-14s %s\n' "All" "tail -f logs/*.log"

printf '\nSERVICE MANAGEMENT\n'
printf '  %-24s %s\n' "Stop all" "./stop-all.sh"
printf '  %-24s %s\n' "Restart all" "./stop-all.sh restart"
printf '  %-24s %s\n' "Restart API" "./stop-all.sh restart-api"
printf '  %-24s %s\n' "Restart Admin" "./stop-all.sh restart-admin"
printf '\n'

trap 'printf "\n  [WARN] Received interrupt signal - services are still running\n"; printf "  [INFO] To stop: ./stop-all.sh\n\n"; exit 0' SIGINT

wait

