#!/bin/bash
# Server Defender Deployment Script for Debian 13
# Protects SecureChatApp master-server

set -e

RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m'

echo -e "${GREEN}========================================${NC}"
echo -e "${GREEN}  Server Defender Deployment${NC}"
echo -e "${GREEN}  SecureChatApp Protection${NC}"
echo -e "${GREEN}========================================${NC}"

if [ "$EUID" -ne 0 ]; then
    echo -e "${RED}Please run as root (sudo)${NC}"
    exit 1
fi

echo -e "${GREEN}[1/5] Checking Node.js...${NC}"
if ! command -v node &> /dev/null; then
    echo -e "${RED}Node.js not found. Installing...${NC}"
    apt-get update
    apt-get install -y nodejs
fi
NODE_VERSION=$(node --version)
echo -e "${GREEN}[OK] Node.js: $NODE_VERSION${NC}"

echo -e "${GREEN}[2/5] Installing system tools...${NC}"
apt-get update
apt-get install -y \
    iptables \
    fail2ban \
    net-tools \
    tcpdump

echo -e "${GREEN}[3/5] Setting up project directory...${NC}"
DEFENDER_DIR="/opt/server-defender"
SCRIPT_SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
mkdir -p $DEFENDER_DIR
cp -r "$SCRIPT_SRC/." $DEFENDER_DIR/
# No npm install needed - defender uses only Node.js built-in modules

echo -e "${GREEN}[4/5] Configuring scoped firewall chain...${NC}"

# All defender rules live in HONEYBOOM_DEFENDER and match ONLY the honeypot /
# C2 / application ports below (iptables multiport limit: 15).  There is no
# global allow/deny list here: per-attacker drops are added by the running
# defender as a scoped multiport rule for those 15 ports.
# Never drop all ports for one IP, never add an outbound per-IP drop, and
# never filter the game/voice ports (see MEMORY_CONTRACT.md).
HONEYBOOM_PORTS="443,2121,2222,3001,3002,3003,3004,3005,3307,4444,6380,8080,8443,8888,9080"

iptables -N HONEYBOOM_DEFENDER 2>/dev/null || true

# Keep exactly one INPUT jump (restarts used to stack duplicates).
while [ "$(iptables -S INPUT | grep -c -- '-j HONEYBOOM_DEFENDER')" -gt 1 ]; do
    iptables -D INPUT -j HONEYBOOM_DEFENDER
done
if ! iptables -S INPUT | grep -q -- '-j HONEYBOOM_DEFENDER'; then
    iptables -I INPUT 1 -j HONEYBOOM_DEFENDER
fi

# Guards: loopback and established/related traffic always pass.
iptables -C HONEYBOOM_DEFENDER -i lo -j RETURN 2>/dev/null || \
    iptables -A HONEYBOOM_DEFENDER -i lo -j RETURN
iptables -C HONEYBOOM_DEFENDER -m state --state ESTABLISHED,RELATED -j RETURN 2>/dev/null || \
    iptables -A HONEYBOOM_DEFENDER -m state --state ESTABLISHED,RELATED -j RETURN

echo -e "${GREEN}[OK] HONEYBOOM_DEFENDER scoped to ${HONEYBOOM_PORTS}${NC}"

# Save rules
mkdir -p /etc/iptables
iptables-save > /etc/iptables/rules.v4

echo -e "${GREEN}[5/5] Creating systemd service...${NC}"
cat > /etc/systemd/system/server-defender.service << 'EOF'
[Unit]
Description=Server Defender - SecureChatApp Protection
After=network.target

[Service]
Type=simple
User=root
WorkingDirectory=/opt/server-defender
ExecStart=/usr/bin/node start.js
Restart=always
RestartSec=5
Environment=NODE_ENV=production
Environment=C2_PORT=4444
Environment=LOG_DIR=/opt/server-defender/logs

[Install]
WantedBy=multi-user.target
EOF

echo -e "${GREEN}[5/5] Enabling and starting service...${NC}"
systemctl daemon-reload
systemctl enable server-defender
systemctl start server-defender

echo -e "${GREEN}========================================${NC}"
echo -e "${GREEN}  Deployment Complete!${NC}"
echo -e "${GREEN}========================================${NC}"
echo
echo -e "Service status: ${GREEN}$(systemctl is-active server-defender)${NC}"
echo
echo "Commands:"
echo "  systemctl status server-defender    - Check status"
echo "  systemctl restart server-defender   - Restart"
echo "  journalctl -u server-defender -f    - Live logs"
echo
echo "Protected app ports:"
echo "  443:    Public HTTPS"
echo "  8443:   API Server (TLS)"
echo "  3001:   Admin Panel"
echo "  3002-3005: Call/Messaging/Polling/Peer Manager"
echo "  8080:   WebSocket Server"
echo "  9080:   Peer Network"
echo
echo "Honeypot ports (scoped):"
echo "  SSH:    2222 (fake OpenSSH)"
echo "  HTTP:   8888 (fake Apache)"
echo "  FTP:    2121 (fake vsFTPd)"
echo "  MySQL:  3307 (fake MySQL)"
echo "  Redis:  6380 (fake Redis)"
echo
echo "C2 Listener: 4444"
echo "Honeypot ports are scoped; game/voice ports (25565/tcp, 19132/udp,"
echo "24454/udp) are never filtered."
echo
echo -e "${YELLOW}To enable counter-attack:${NC}"
echo "  Edit /opt/server-defender/config.js"
echo "  Set COUNTER_ATTACK.ENABLED to true"
echo "  Set C2.HOST to your IP"
