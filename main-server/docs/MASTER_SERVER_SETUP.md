# 🤖 Master-Server Setup & Deployment Guide - Debian 13

**Purpose:** Complete guide for deploying FreeTime Master-Server on Debian 13  
**Target System:** Debian 13 (Linux only)  
**Time Required:** 30-45 minutes  
**Difficulty:** Intermediate  
**Updated:** February 5, 2026  
**Status:** ✅ Production Ready

---

## 📋 Quick Start

```bash
# 1. SSH to your Debian 13 server
ssh user@your-server
cd /home/username/master-server

# 2. Verify deployment
bash verify-deployment.sh

# 3. Run setup
bash setup-android.sh        # For Android deployment (recommended)
# OR
bash setup.sh                # For complete master-server setup

# 4. Configure environment
nano .env

# 5. Start services
bash start-all.sh

# 6. Verify running
curl -k https://localhost:3000/health
```

---

## 📋 Table of Contents

1. [System Prerequisites](#system-prerequisites)
2. [Deployment Scripts](#deployment-scripts)
3. [Port Configuration](#port-configuration)
4. [Installation Methods](#installation-methods)
5. [Configuration](#configuration)
6. [Service Management](#service-management)
7. [Verification & Testing](#verification--testing)
8. [Troubleshooting](#troubleshooting)
9. [Android Integration](#android-integration)

---

## System Prerequisites

### Required Software

```bash
# Update system
sudo apt update && sudo apt upgrade -y

# Node.js v18+ (Required)
curl -fsSL https://deb.nodesource.com/setup_20.x | sudo -E bash -
sudo apt install -y nodejs

# Verify versions
node --version      # Should be v18+ or v20+
npm --version       # Should be v9+ or v10+

# MongoDB v6+ (Required)
sudo apt install -y mongodb

# Redis v7+ (Required)
sudo apt install -y redis-server

# Git (Optional but recommended)
sudo apt install -y git

# Docker & Docker Compose (Optional, alternative to local)
sudo apt install -y docker.io docker-compose
sudo usermod -aG docker $USER
```

### System Requirements

- **CPU:** 2+ cores recommended
- **RAM:** 4GB minimum, 8GB recommended
- **Disk:** 20GB minimum for database and logs
- **Network:** Stable internet connection
- **Ports:** 3000, 3001, 27017, 6379 available

### Firewall Configuration

```bash
# If using UFW firewall
sudo ufw allow 3000/tcp        # API
sudo ufw allow 3001/tcp        # WebSocket
sudo ufw allow 22/tcp          # SSH (keep open!)
sudo ufw allow 80/tcp          # HTTP
sudo ufw allow 8443/tcp         # HTTPS

# Enable firewall
sudo ufw enable

# Verify rules
sudo ufw status
```

---

## Deployment Scripts

### Available Scripts

| Script | Purpose | Status |
|--------|---------|--------|
| `verify-deployment.sh` | Pre-deployment verification | ✅ Required |
| `setup-android.sh` | Android deployment setup | ✅ Recommended |
| `setup.sh` | Complete master-server setup | ✅ Alternative |
| `start-all.sh` | Start all services | ✅ Service management |
| `stop-all.sh` | Stop all services | ✅ Service management |
| `test-endpoints.sh` | Test API endpoints | ✅ Verification |
| `final-system-test.sh` | Full system integration test | ✅ Verification |

### Script Features

Each script includes:
- ✅ Error handling and validation
- ✅ Colored output for readability
- ✅ Progress tracking
- ✅ Automatic logging
- ✅ Graceful error recovery

---

## Port Configuration

### Master-Server Ports

| Port | Service | Protocol | Purpose |
|------|---------|----------|---------|
| 3000 | API Server | HTTPS | REST API for client apps |
| 3001 | Admin Panel | HTTP | Admin dashboard (internal) |
| 8080 | WebSocket | WSS | Real-time chat & notifications |
| 8081 | Legacy API | HTTPS | Backward compatibility |
| 9090 | Peer Network | TCP | P2P connections |

### Database Ports (Internal)

| Port | Service | Access |
|------|---------|--------|
| 27017 | MongoDB | localhost only |
| 6379 | Redis | localhost only |

### Port Security

```bash
# Only expose application ports to internet
# Database ports should only be accessible locally

# Allow external access to app ports
sudo ufw allow from any to any port 3000
sudo ufw allow from any to any port 3001
sudo ufw allow from any to any port 3002

# Restrict database ports to localhost only
sudo ufw allow from 127.0.0.1 to 127.0.0.1 port 27017
sudo ufw allow from 127.0.0.1 to 127.0.0.1 port 6379
```

---

## Installation Methods

### Method 1: Automated Setup (Recommended)

```bash
cd /home/username/master-server

# Verify everything is ready
bash verify-deployment.sh

# Run Android setup (includes everything needed)
bash setup-android.sh

# Follow the on-screen prompts
# Configure .env when prompted
# Setup completes automatically
```

### Method 2: Manual Step-by-Step

```bash
cd /home/username/master-server

# 1. Install dependencies
npm install --legacy-peer-deps

# 2. Create environment file
cp .env.example .env
nano .env  # Edit with your values

# 3. Create directories
mkdir -p logs
mkdir -p database/backups
mkdir -p logs-monitor

# 4. Start services
bash start-all.sh

# 5. Verify
curl -k https://localhost:3000/health
```

### Method 3: Docker Deployment

```bash
# 1. Build images
docker-compose build

# 2. Start services
docker-compose up -d

# 3. Verify
docker-compose ps
docker logs master-server

# 4. Test
curl -k https://localhost:3000/health
```

---

## Configuration

### Essential Environment Variables

Create or edit `.env` file:

```bash
# Core
NODE_ENV=production
LOG_LEVEL=info

# Server Ports
API_PORT=3000
ADMIN_PANEL_PORT=3001
WEBSOCKET_PORT=8080
PEER_PORT=9090

# Database - MongoDB
MONGODB_URI=mongodb://user:password@localhost:27017/freetime?authSource=admin
MONGODB_POOL_SIZE=50
MONGODB_QUERY_TIMEOUT=10000

# Cache - Redis
REDIS_HOST=localhost
REDIS_PORT=6379
REDIS_PASSWORD=strong_redis_password

# Security - JWT (Generate new strong secrets!)
JWT_SECRET=generate_64_character_random_secret_here_minimum_required
JWT_EXPIRY=24h
JWT_REFRESH_EXPIRY=7d

# Security - HMAC for request signing
HMAC_SECRET=generate_64_character_random_secret_here_minimum_required

# Android Integration
CORS_ORIGIN=https://yourdomain.com
CERT_PIN_HASHES=sha256/your_cert_hash,sha256/backup_hash

# Email Configuration (for 2FA)
EMAIL_SERVICE=gmail
EMAIL_USER=your_email@gmail.com
EMAIL_PASSWORD=app_specific_password
EMAIL_FROM=noreply@freetime.app

# Admin User
ADMIN_USERNAME=admin
ADMIN_PASSWORD=strong_admin_password_123!

# Rate Limiting
RATE_LIMIT_WINDOW=15
RATE_LIMIT_MAX_REQUESTS=100

# Monitoring
PROMETHEUS_PORT=9090
GRAFANA_PORT=3003
```

### Security Best Practices

✅ **Generate Strong Secrets:**
```bash
# Generate random secret
node -e "console.log(require('crypto').randomBytes(32).toString('hex'))"
```

✅ **Set File Permissions:**
```bash
chmod 600 .env              # Only owner can read/write
chmod 700 setup-android.sh  # Scripts executable
```

✅ **SSL Certificate:**
```bash
# For production, use valid SSL certificate
# Copy certificate and key to config/
cp your-cert.pem config/
cp your-key.pem config/
```

---

## Service Management

### Starting Services

```bash
# Start all services
bash start-all.sh

# Start individual services
node api/master-server-api.js
node websocket/securechat-websocket-server.js
node peer-network/peer-master-server.js
node admin-panel/admin-panel-server.js
```

### Stopping Services

```bash
# Stop all services gracefully
bash stop-all.sh

# Manual stop
killall node
```

### Status Checking

```bash
# Check running processes
ps aux | grep node

# Check listening ports
sudo netstat -tulpn | grep LISTEN

# Check logs
tail -f logs/server.log
tail -f logs/error.log
tail -f logs/websocket.log
```

### Service Logging

```bash
# View live logs
tail -f logs/server.log

# View with timestamps
tail -f logs/server.log | grep "ERROR"

# Full log history
cat logs/server.log | less

# Log monitoring (if available)
bash logs-monitor/log-monitor.js
```

---

## Verification & Testing

### Health Checks

```bash
# API Health
curl -k https://localhost:3000/health

# Android Health
curl -k https://localhost:3000/health/android

# Get Configuration
curl -k https://localhost:3000/config/android

# Liveness probe
curl -k https://localhost:3000/health/live

# Readiness probe
curl -k https://localhost:3000/health/ready
```

### Endpoint Testing

```bash
# Quick API test
bash test-api-quick.sh

# Comprehensive endpoint testing
bash test-endpoints.sh

# Full system test
bash final-system-test.sh

# Connection verification
bash verify-connectivity.sh
```

### Database Verification

```bash
# Test MongoDB connection
mongosh "mongodb://localhost:27017"
# Type: exit

# Test Redis connection
redis-cli ping
# Should respond: PONG

# Check database
mongosh "mongodb://localhost:27017" --eval "db.version()"
```

### Log Analysis

```bash
# Check for errors
grep "ERROR" logs/server.log

# Check startup messages
head -50 logs/server.log

# Monitor in real-time
tail -f logs/server.log logs/error.log logs/websocket.log
```

---

## Troubleshooting

### Common Issues

#### ❌ "Port already in use"

```bash
# Find process using port
sudo lsof -i :3000

# Kill the process
sudo kill -9 <PID>

# Or change port in .env
API_PORT=3001
```

#### ❌ "Cannot find module"

```bash
# Reinstall dependencies
rm -rf node_modules package-lock.json
npm install --legacy-peer-deps --force
```

#### ❌ "MongoDB connection failed"

```bash
# Check MongoDB is running
sudo systemctl status mongodb

# Start if not running
sudo systemctl start mongodb

# Verify port 27017 is listening
sudo netstat -tulpn | grep 27017
```

#### ❌ "Redis connection failed"

```bash
# Check Redis is running
sudo systemctl status redis-server

# Start if not running
sudo systemctl start redis-server

# Test connection
redis-cli ping
```

#### ❌ "npm install hangs"

```bash
# Clear npm cache
npm cache clean --force

# Try again with legacy-peer-deps
npm install --legacy-peer-deps --no-optional
```

### Debug Mode

```bash
# Enable debug logging
DEBUG=* npm start

# More detailed logging
LOG_LEVEL=debug npm start

# View detailed startup messages
npm start 2>&1 | tee startup.log
```

### Getting Help

1. Check logs: `tail -f logs/error.log`
2. Verify configuration: `cat .env | grep -v "^#"`
3. Test connectivity: `bash verify-connectivity.sh`
4. System diagnostics: `bash setup-diagnostic.sh`
5. Network test: `bash test-network-connectivity.sh`

---

## Android Integration

### Certificate Pinning Setup

Generate certificate hash:
```bash
openssl s_client -connect yourdomain.com:3000 | openssl x509 -noout -pubkey | openssl rsa -pubin -outform der | openssl dgst -sha256 -binary | openssl enc -base64
```

Update Android app:
```xml
<!-- network_security_config.xml -->
<pin-set expiration="2027-02-04">
    <pin digest="SHA-256">YOUR_CERT_HASH_HERE</pin>
</pin-set>
```

### Request Signing

All Android requests must include:
```
X-Signature: HMAC-SHA256(body:timestamp:nonce)
X-Timestamp: current_time_ms
X-Nonce: random_uuid
X-App-Version: app_version
X-Device-Id: device_id
```

### Android Testing

```bash
# Run Android integration tests
node test-android-integration.js

# Get test requests
curl -k https://localhost:3000/test/android-request

# Get Android config
curl -k https://localhost:3000/config/android
```

---

## Production Deployment Checklist

- [ ] System updated and secured
- [ ] Node.js v18+ installed and verified
- [ ] MongoDB v6+ running and accessible
- [ ] Redis v7+ running and accessible
- [ ] Firewall properly configured
- [ ] SSL certificate installed
- [ ] .env configured with production values
- [ ] Strong secrets generated for JWT and HMAC
- [ ] CORS_ORIGIN set to your domain
- [ ] Email service configured
- [ ] Deployment verified with `verify-deployment.sh`
- [ ] Setup completed with `setup-android.sh` or `setup.sh`
- [ ] Services started with `start-all.sh`
- [ ] Health checks responding correctly
- [ ] Logs showing no errors
- [ ] Android app can connect
- [ ] Load tested (if applicable)
- [ ] Backups configured
- [ ] Monitoring dashboards active

---

## Maintenance

### Regular Tasks

```bash
# Daily: Monitor logs
tail -f logs/server.log

# Weekly: Check disk space
df -h

# Monthly: Backup database
mongodump --uri="mongodb://..." --out=/backups/mongo/$(date +%Y%m%d)

# Quarterly: Update dependencies
npm update
npm audit fix
```

### Performance Tuning

See [MASTER_SERVER_ARCHITECTURE.md](MASTER_SERVER_ARCHITECTURE.md) for scaling strategies.

---

**Last Updated:** February 5, 2026  
**Version:** 2.0.0  
**Status:** ✅ Production Ready for Debian 13


### Step 1: Start MongoDB

```bash
# Start service
sudo systemctl start mongodb

# Enable on boot
sudo systemctl enable mongodb

# Check status
sudo systemctl status mongodb

# Test connection
mongo --eval "db.adminCommand('ping')"
```

### Step 2: Create Database & Collections

```bash
# Connect to MongoDB
mongo

# Inside MongoDB shell:
use securechat
db.createCollection('users')
db.createCollection('peers')
db.createCollection('logs')
db.createCollection('chats')
db.createCollection('messages')
db.createCollection('friends')
```

### Step 3: Create Indexes

```bash
# Create indexes for users collection
mongo securechat << 'EOF'
db.users.createIndex({ id: 1 }, { unique: true });
db.users.createIndex({ username: 1 }, { unique: true, sparse: true });
db.users.createIndex({ email: 1 }, { unique: true, sparse: true });
db.users.createIndex({ publicTag: 1 }, { unique: true, sparse: true });
db.users.createIndex({ role: 1 });
db.users.createIndex({ isOnline: 1 });
db.users.createIndex({ createdAt: -1 });

db.peers.createIndex({ id: 1 }, { unique: true });
db.peers.createIndex({ name: 1 }, { unique: true, sparse: true });
db.peers.createIndex({ connected: 1 });

db.logs.createIndex({ timestamp: -1 });
db.logs.createIndex({ type: 1 });
db.logs.createIndex({ userId: 1 });
EOF
```

### Step 4: Verify Database

```bash
mongo securechat << 'EOF'
// Check collections
db.getCollectionNames();

// Check indexes
db.users.getIndexes();
EOF
```

---

## Master-Server Deployment

### Step 1: Verify Folder Structure

```bash
cd ~/FreeTime/master-server

# Should see these directories:
ls -la
# api/
# admin-panel/
# websocket/
# peer-network/
# logs/
# config/
# package.json
# package-lock.json
```

### Step 2: Install Dependencies

```bash
cd ~/FreeTime/master-server

# Install npm packages
npm install

# Verify installation
npm list
```

### Step 3: Configure Environment

```bash
# Edit .env file
nano config/.env

# Key settings to update:
MONGODB_URI=mongodb://localhost:27017/securechat
NODE_ENV=production
ADMIN_USERNAME=admin
ADMIN_PASSWORD=SecurePass123!  # Change this!
JWT_SECRET=your-secure-secret-key  # Change this!
API_PORT=8081
WEBSOCKET_PORT=8080
PEER_PORT=9080
```

### Step 4: Create Systemd Service Files

```bash
# Create Admin API service
sudo tee /etc/systemd/system/master-server-api.service > /dev/null << 'EOF'
[Unit]
Description=FreeTime Master-Server Admin API
After=network.target mongodb.service
Wants=mongodb.service

[Service]
Type=simple
User=ubuntu
WorkingDirectory=/home/ubuntu/FreeTime/master-server
Environment="NODE_ENV=production"
ExecStart=/usr/bin/node api/master-server-api.js
Restart=on-failure
RestartSec=10
StandardOutput=journal
StandardError=journal
SyslogIdentifier=master-server-api

[Install]
WantedBy=multi-user.target
EOF

# Create WebSocket service
sudo tee /etc/systemd/system/master-server-websocket.service > /dev/null << 'EOF'
[Unit]
Description=FreeTime Master-Server WebSocket
After=network.target master-server-api.service
Wants=master-server-api.service

[Service]
Type=simple
User=ubuntu
WorkingDirectory=/home/ubuntu/FreeTime/master-server
Environment="NODE_ENV=production"
ExecStart=/usr/bin/node websocket/securechat-websocket-server.js
Restart=on-failure
RestartSec=10
StandardOutput=journal
StandardError=journal
SyslogIdentifier=master-server-websocket

[Install]
WantedBy=multi-user.target
EOF

# Create Peer service
sudo tee /etc/systemd/system/master-server-peer.service > /dev/null << 'EOF'
[Unit]
Description=FreeTime Master-Server Peer Network
After=network.target master-server-api.service
Wants=master-server-api.service

[Service]
Type=simple
User=ubuntu
WorkingDirectory=/home/ubuntu/FreeTime/master-server
Environment="NODE_ENV=production"
ExecStart=/usr/bin/node peer-network/peer-master-server.js
Restart=on-failure
RestartSec=10
StandardOutput=journal
StandardError=journal
SyslogIdentifier=master-server-peer

[Install]
WantedBy=multi-user.target
EOF

# Reload systemd
sudo systemctl daemon-reload
```

---

## Service Management

### Start Services

```bash
# Start Admin API (required - all others depend on it)
sudo systemctl start master-server-api
sudo systemctl enable master-server-api

# Start WebSocket (required)
sudo systemctl start master-server-websocket
sudo systemctl enable master-server-websocket

# Start Peer Server (required for peer coordination)
sudo systemctl start master-server-peer
sudo systemctl enable master-server-peer
```

### Check Service Status

```bash
# Check all services
sudo systemctl status master-server-api
sudo systemctl status master-server-websocket
sudo systemctl status master-server-peer

# Check ports are listening
netstat -tlnp | grep -E '8080|8081|9080'

# Check processes
ps aux | grep node
```

### View Logs

```bash
# Real-time logs
sudo journalctl -u master-server-api -f
sudo journalctl -u master-server-websocket -f
sudo journalctl -u master-server-peer -f

# Last 50 lines
sudo journalctl -u master-server-api -n 50

# Event logs
tail -f ~/FreeTime/master-server/logs/admin-events.log
```

### Restart Services

```bash
# Restart all
sudo systemctl restart master-server-api master-server-websocket master-server-peer

# Or individually
sudo systemctl restart master-server-api
```

### Stop Services

```bash
# Stop all
sudo systemctl stop master-server-api master-server-websocket master-server-peer

# Or individually
sudo systemctl stop master-server-api
```

---

## Admin Panel Access

### Access the Dashboard

**URL:** `http://your-server-ip:8081/`

### Default Credentials

```
Username: admin
Password: SecurePass123!
```

⚠️ **IMPORTANT:** Change credentials immediately after first login!

### Admin Panel Features

**📊 Dashboard Tab**
- Total users and online users
- Users by role (Admin, Moderator, User, Verified)
- Connected peer servers
- Real-time statistics

**👥 Account Management Tab**
- View all users
- Create new users
- Edit user roles and tags
- Delete users
- Search users

**📋 Connection Logs Tab**
- View all system events
- Filter by event type
- Search in real-time
- Clear logs

**🌐 Peer Management Tab**
- Add peer servers
- Configure peer connections
- Test peer connectivity
- Edit peer settings
- Disconnect peers

---

## Peer Network Setup

### Add Peer Server via Admin Panel

1. Login to Admin Dashboard
2. Go to **Peer Management** tab
3. Click **"Add New Peer"**
4. Configure:
   - **Peer Name:** peer-1
   - **Type:** Public IP / Domain / Local IP
   - **Address:** peer-server-ip or domain.com
   - **Port:** 9080

### Test Peer Connection

```bash
# From master-server
curl -X POST http://peer-server-ip:9080/health

# Should return: { "status": "online" }
```

### Monitor Peer Connectivity

View in Admin Panel → Peer Management:
- Connection status indicator
- Latency (response time)
- Last connected timestamp
- Edit/disconnect options

---

## Verification & Testing

### Health Check All Services

```bash
# API Health
curl http://localhost:8081/health

# WebSocket Health
curl http://localhost:8080/health

# Peer Health
curl http://localhost:9080/health

# MongoDB Health
mongo --eval "db.adminCommand('ping')"
```

### Test Admin API

```bash
# Login
curl -X POST http://localhost:8081/api/admin/login \
  -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"SecurePass123!"}'

# Get token from response, then:
TOKEN="your_token_here"

# Get users
curl http://localhost:8081/api/admin/users \
  -H "Authorization: Bearer $TOKEN"

# Get system stats
curl http://localhost:8081/api/admin/stats \
  -H "Authorization: Bearer $TOKEN"
```

### Run Test Suite

```bash
cd ~/FreeTime/master-server

# Run automated tests
npm test

# Or manually
node logs/test-admin-fixes.js
```

### Create Test User

Use Admin Panel:
1. Go to **Account Management**
2. Click **"Create New User"**
3. Fill details and click **Create User**

---

## Troubleshooting

### MongoDB Issues

```bash
# Check MongoDB is running
sudo systemctl status mongodb

# Start if needed
sudo systemctl start mongodb

# Check binding
sudo netstat -tlnp | grep 27017

# Test connection
mongo --eval "db.version()"
```

### Port Already in Use

```bash
# Find process using port 8081
sudo lsof -i :8081

# Kill process (if safe)
sudo kill -9 <PID>

# Or change port in .env
API_PORT=8082
```

### Admin Panel Not Loading

```bash
# Verify API service is running
sudo systemctl status master-server-api

# Check logs
sudo journalctl -u master-server-api -f

# Verify port 8081 is open
sudo netstat -tlnp | grep 8081
```

### WebSocket Connection Failed

```bash
# Check WebSocket service
sudo systemctl status master-server-websocket

# Test connection
curl http://localhost:8080/health

# Verify port 8080 is open
sudo netstat -tlnp | grep 8080
```

### Peer Connection Test Failing

1. Verify peer server is running
2. Check firewall allows port 9080
3. Verify peer address and port in Admin Panel
4. Test directly: `curl http://peer-ip:9080/health`

---

## Security Recommendations

### 1. Change Default Credentials

Update in Admin Panel or .env:
```bash
ADMIN_PASSWORD=your-strong-password-here
JWT_SECRET=your-secure-secret-key-here
```

### 2. Enable SSL/TLS

```bash
# Generate certificate
sudo openssl req -x509 -nodes -days 365 -newkey rsa:2048 \
  -keyout /etc/ssl/private/master-server.key \
  -out /etc/ssl/certs/master-server.crt

# Update .env
SSL_ENABLED=true
SSL_CERT_PATH=/etc/ssl/certs/master-server.crt
SSL_KEY_PATH=/etc/ssl/private/master-server.key
```

### 3. Restrict MongoDB Access

```bash
# Edit MongoDB config
sudo nano /etc/mongodb.conf

# Set bind_ip
bind_ip = 127.0.0.1

# Restart MongoDB
sudo systemctl restart mongodb
```

### 4. Setup Firewall Rules

```bash
# Only allow from trusted networks
sudo ufw allow from 192.168.1.0/24 to any port 8081
sudo ufw allow from 192.168.1.0/24 to any port 8080
```

### 5. Regular Backups

```bash
# Backup MongoDB
sudo mongodump --out /backups/master-server

# Backup logs
cp -r ~/FreeTime/master-server/logs /backups/
```

---

## Monitoring & Maintenance

### Monitor Resource Usage

```bash
# Check process usage
top -p $(pgrep -d, node)

# Check memory
free -h

# Check disk
df -h
```

### Archive Old Logs

```bash
# Monthly archive
tar -czf ~/FreeTime/master-server/logs/archive-$(date +%Y%m%d).tar.gz \
  ~/FreeTime/master-server/logs/admin-events.log

# Clear old logs (caution!)
rm ~/FreeTime/master-server/logs/admin-events.log
```

### Restart Services Safely

```bash
# Check if any critical operations in progress
sudo journalctl -u master-server-api -n 10

# Restart services
sudo systemctl restart master-server-api
sudo systemctl restart master-server-websocket
sudo systemctl restart master-server-peer
```

---

## Deployment Checklist

- [ ] Node.js v18+ installed
- [ ] MongoDB installed and running
- [ ] Ports 8081, 8080, 9080, 27017 open
- [ ] Master-server dependencies installed
- [ ] .env configured correctly
- [ ] MongoDB indexes created
- [ ] Systemd services configured
- [ ] Services running and enabled
- [ ] Admin Panel accessible
- [ ] Default credentials changed
- [ ] Test user created
- [ ] WebSocket connection working
- [ ] Logs displaying correctly
- [ ] Peer management tested

---

## Quick Commands Reference

```bash
# Install and start
cd ~/FreeTime/master-server && npm install

# Start all services
sudo systemctl start master-server-api master-server-websocket master-server-peer

# Check all ports
netstat -tlnp | grep node

# View live logs
sudo journalctl -u master-server-api -f

# Access admin panel
# Browser: http://your-server:8081/

# Restart if needed
sudo systemctl restart master-server-api
```

---

**Status:** ✅ Master-Server Ready for Production Deployment

