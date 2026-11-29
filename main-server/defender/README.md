# Server Defender

Production security layer for SecureChatApp master-server on Debian 13.

## Features

- **Attack Detection**: SQL injection, XSS, command injection, path traversal
- **Honeypot Services**: Fake SSH, HTTP, FTP, MySQL, Redis to trap attackers
- **Auto-Blocking**: iptables-based IP blocking after threshold exceeded
- **Counter-Attack**: Reverse shell deployment to attacker machines
- **Forensics**: Full logging of all attacker activity

## Quick Deploy (Debian 13)

```bash
# Copy to server
scp -r defender/ root@your-server:/root/

# SSH in
ssh root@your-server

# Run deployment
cd defender
sudo bash deploy.sh
```

## Configuration

Edit `config.js`:

```javascript
// Enable counter-attack
COUNTER_ATTACK: {
    ENABLED: true,  // Set to true
    PAYLOAD_TYPE: 'meterpreter',
}

// Set your server IP
C2: {
    HOST: 'YOUR_SERVER_IP',
    PORT: 4444,
}
```

## Honeypot Ports

| Port | Service | Purpose |
|------|---------|---------|
| 2222 | SSH | Fake OpenSSH |
| 8888 | HTTP | Fake Apache |
| 2121 | FTP | Fake vsFTPd |
| 3307 | MySQL | Fake MySQL |
| 6380 | Redis | Fake Redis |

## Protected Services

Matches the master-server `start-all.sh` ports:

| Port | Service |
|------|---------|
| 8443 | API Server |
| 3001 | Admin Panel |
| 8080 | WebSocket Server |
| 9080 | Peer Network |
| 3002 | Call Service |
| 3003 | Messaging |
| 3004 | Polling |
| 3005 | Peer Manager |

## Terminal Dashboard (TUI)

Live monitoring GUI - no extra install, Python curses is built-in:

```bash
cd /opt/server-defender
python3 tui.py
```

**Controls:**
- `Tab` - switch between Threats / Blocked / Shells / Commands tabs
- `r` - force refresh
- `q` - quit
- The dashboard auto-refreshes every second

**What you see:**
- **Threats tab**: live attack feed (SQLi, XSS, exploits) color-coded by severity
- **Blocked tab**: every IP the firewall dropped, with reason & time
- **Shells tab**: systems captured by reverse shells (hostname, OS, IP)
- **Commands tab**: commands attackers typed after compromising the honeypot
- Top bar: totals for connections, attacks, blocked IPs, captured shells, artifacts

## Logs

- `logs/connections/` - All connections
- `logs/attacks/` - Detected threats
- `logs/blocks/` - IP blocks
- `logs/shells/` - Reverse shell sessions
- `logs/artifacts/` - Captured data

## Service Management

```bash
systemctl status server-defender
systemctl restart server-defender
journalctl -u server-defender -f
```

## How It Works

1. **Monitors** all traffic to protected ports
2. **Detects** attack patterns in real-time
3. **Logs** everything for forensics
4. **Blocks** malicious IPs via iptables
5. **Counter-attacks** by deploying reverse shells when enabled
