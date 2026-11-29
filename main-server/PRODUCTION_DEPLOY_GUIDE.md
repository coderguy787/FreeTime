# Production Deployment Guide - FreeTime Microservices

## Pre-Deployment Checklist

### Phase 1: Server Preparation (Debian 13)

- [ ] **OS Verification**
  ```bash
  cat /etc/os-release
  # Should show: Debian GNU/Linux 13 (Trixie)
  ```

- [ ] **Run Compatibility Check**
  ```bash
  bash check-compatibility.sh
  # Should show: ✓ System is compatible
  ```

- [ ] **Verify Node.js Installation**
  ```bash
  node --version     # v16+ required
  npm --version      # v8+ required
  ```

- [ ] **Verify Required Ports Available**
  ```bash
  netstat -tuln | grep -E '300[1-6]|3006'
  # Should show: No output (ports are free)
  ```

- [ ] **Verify Disk Space**
  ```bash
  df -h /var/www
  # Should show: >5GB available
  ```

---

### Phase 2: Code Deployment

- [ ] **Clone/Pull Latest Code**
  ```bash
  cd /var/www/freetime
  git pull origin main  # or deploy from CI/CD
  ```

- [ ] **Update Environment Configuration**
  ```bash
  cp config.example.js config.js
  # Edit config.js with production values:
  # - Database URLs
  # - JWT secret
  # - Server domain
  # - API keys
  ```

- [ ] **Install Dependencies**
  ```bash
  npm install
  # Should complete without errors
  ```

- [ ] **Verify File Permissions**
  ```bash
  ls -la | grep -E 'start-all.sh|stop-all.sh|check-compatibility.sh'
  # Add executable permission if needed:
  chmod +x *.sh
  ```

---

### Phase 3: Database Preparation

- [ ] **MongoDB Connection**
  ```bash
  mongosh "mongodb://your-connection-string"
  # Run: show databases
  # Should connect successfully
  ```

- [ ] **Redis Connection**
  ```bash
  redis-cli ping
  # Should return: PONG
  ```

- [ ] **Database Backups**
  ```bash
  mongodump --uri="mongodb://..." --out=/backups/pre-deploy-$(date +%Y%m%d)
  ```

---

### Phase 4: Service Testing

#### A. Start All Services
```bash
cd /var/www/freetime
./start-all.sh

# Expected output:
# ✓ Admin Panel Service started on port 3006
# ✓ WebSocket Service started on port 3003
# ✓ Polling Service started on port 3004
# ✓ Call Service started on port 3001
# ✓ Peer Manager Service started on port 3005
```

#### B. Verify Each Service is Running
```bash
for port in 3001 3003 3004 3005 3006; do
  curl -s http://localhost:$port/health | jq .
done

# All should return: {"status":"healthy",...}
```

#### C. Access Admin Dashboard
- Open browser: `http://your-server:3006/admin/dashboard`
- Should show: All 6 services with "Connected" status
- Verify: Real-time metrics updating every 30 seconds

#### D. Check Service Logs
```bash
# Each service logs to its own file
tail -f logs/admin-panel-service.log
tail -f logs/call-service.log
tail -f logs/websocket-service.log
tail -f logs/polling-service.log
tail -f logs/peer-manager-service.log
```

---

### Phase 5: Android App Configuration

#### A. Update `FreeTimeApiService.kt`
```kotlin
// Update server addresses
private const val POLLING_SERVICE_URL = 
    "wss://api.yourdomain.com:3004/socket.io"  // HTTPS/WSS for production

private const val WEBSOCKET_SERVICE_URL = 
    "wss://api.yourdomain.com:3003/socket.io"
```

#### B. Update `build.gradle` (Release Build)
```gradle
buildTypes {
    release {
        buildConfigField "String", "API_BASE_URL", '"https://api.yourdomain.com"'
        buildConfigField "String", "SOCKET_IO_URL", '"wss://api.yourdomain.com:3004"'
    }
}
```

#### C. Build & Test
```bash
# Terminal in Android Studio project
./gradlew assembleRelease

# Push to testing device
adb install -r app/release/app-release.apk

# Check logs for connection
adb logcat | grep -E "WebSocketManager|FreeTimeApiService"
```

---

### Phase 6: SSL/TLS Configuration (HTTPS)

#### A. For Debian 13 with Let's Encrypt

```bash
# Install certbot
sudo apt-get update
sudo apt-get install certbot python3-certbot-nginx

# Get certificate for your domain
sudo certbot certonly --standalone -d api.yourdomain.com

# Update Node services to use SSL
# Edit each service to load certificate:
const fs = require('fs');
const https = require('https');

const options = {
  key: fs.readFileSync('/etc/letsencrypt/live/api.yourdomain.com/privkey.pem'),
  cert: fs.readFileSync('/etc/letsencrypt/live/api.yourdomain.com/fullchain.pem')
};

const httpsServer = https.createServer(options, app);
```

#### B. Nginx Reverse Proxy (Recommended)
```nginx
# /etc/nginx/sites-available/freetime.conf
upstream polling_service {
  server 127.0.0.1:3004;
}

upstream websocket_service {
  server 127.0.0.1:3003;
}

server {
  listen 8443 ssl http2;
  server_name api.yourdomain.com;

  ssl_certificate /etc/letsencrypt/live/api.yourdomain.com/fullchain.pem;
  ssl_certificate_key /etc/letsencrypt/live/api.yourdomain.com/privkey.pem;

  location /socket.io {
    proxy_pass http://polling_service;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
  }

  location / {
    proxy_pass http://polling_service;
  }
}

# Enable site
sudo ln -s /etc/nginx/sites-available/freetime.conf /etc/nginx/sites-enabled/
sudo nginx -t
sudo systemctl restart nginx
```

---

### Phase 7: Systemd Integration (Auto-Start)

#### Create Service File
```bash
sudo tee /etc/systemd/system/freetime.service > /dev/null <<EOF
[Unit]
Description=FreeTime Microservices
After=network.target mongodb.service redis-server.service

[Service]
Type=forking
User=freetime
Group=freetime
WorkingDirectory=/var/www/freetime

# Start all services
ExecStart=/var/www/freetime/start-all.sh

# Stop all services gracefully
ExecStop=/var/www/freetime/stop-all.sh

# Restart on failure
Restart=on-failure
RestartSec=30s

# Logging
StandardOutput=journal
StandardError=journal
SyslogIdentifier=freetime

[Install]
WantedBy=multi-user.target
EOF
```

#### Enable & Test
```bash
sudo systemctl daemon-reload
sudo systemctl enable freetime
sudo systemctl start freetime
sudo systemctl status freetime

# View logs
sudo journalctl -u freetime -f
```

---

### Phase 8: Monitoring & Health Checks

#### A. Health Check Script
```bash
#!/bin/bash
# health-check.sh

SERVICES=("3001" "3003" "3004" "3005" "3006")
FAILURES=0

echo "=== FreeTime Services Health Check ==="
echo "Time: $(date)"
echo ""

for port in "${SERVICES[@]}"; do
  if curl -s http://localhost:$port/health >/dev/null 2>&1; then
    echo "✓ Service on port $port: HEALTHY"
  else
    echo "✗ Service on port $port: FAILED"
    FAILURES=$((FAILURES + 1))
  fi
done

echo ""
if [ $FAILURES -eq 0 ]; then
  echo "✓ All services healthy"
  exit 0
else
  echo "✗ $FAILURES services failed"
  exit 1
fi
```

#### B. Setup Automated Health Checks
```bash
# Add to crontab for every 5 minutes
crontab -e

# Add line:
*/5 * * * * /var/www/freetime/health-check.sh >> /var/log/freetime-health.log 2>&1

# Or use systemd timer (preferred):
sudo tee /etc/systemd/system/freetime-health.timer > /dev/null <<EOF
[Unit]
Description=FreeTime Health Check

[Timer]
OnBootSec=1min
OnUnitActiveSec=5min
Unit=freetime-health.service

[Install]
WantedBy=timers.target
EOF

sudo tee /etc/systemd/system/freetime-health.service > /dev/null <<EOF
[Unit]
Description=FreeTime Health Check Service

[Service]
Type=oneshot
ExecStart=/var/www/freetime/health-check.sh
StandardOutput=journal
StandardError=journal
EOF

sudo systemctl daemon-reload
sudo systemctl enable freetime-health.timer
sudo systemctl start freetime-health.timer
```

#### C. View Metrics via Admin Panel
- Open: `http://your-server:3006/admin/dashboard`
- See real-time: Connections, messages/min, calls/min, errors
- Control: Start/Stop/Restart any service

---

### Phase 9: Logs & Debugging

#### A. Service Logs Location
```bash
# All logs in /var/www/freetime/logs/
ls -lh logs/

# Real-time tail of specific service
tail -f logs/call-service.log
tail -f logs/websocket-service.log
tail -f logs/polling-service.log
```

#### B. System Logs (via Systemd)
```bash
# View all FreeTime-related logs
sudo journalctl -u freetime -f --lines=100

# View last 24 hours
sudo journalctl -u freetime --since "24 hours ago"

# Export logs for analysis
sudo journalctl -u freetime > /tmp/freetime-logs.txt
```

#### C. Debug Mode
```bash
# Run services in foreground for immediate output
DEBUG=* npm start

# Or run individual service
DEBUG=* node services/call-service.js
```

---

### Phase 10: Verification Checklist

- [ ] **All 6 Services Running**
  ```bash
  ps aux | grep "node" | grep -v grep
  # Should show 6 Node.js processes
  ```

- [ ] **All Ports in Use**
  ```bash
  netstat -tuln | grep LISTEN | grep -E '300[1-6]'
  # Should show 6 listening ports
  ```

- [ ] **Database Connected**
  ```bash
  curl -s http://localhost:3006/admin/api/health | jq .database
  # Should show: {status: "connected"}
  ```

- [ ] **Admin Dashboard Accessible**
  ```bash
  curl -s http://localhost:3006/admin/dashboard | head -20
  # Should contain: HTML/Dashboard content
  ```

- [ ] **Android App Connects**
  ```
  Launch app on test device
  Check logs: adb logcat | grep WebSocketManager
  Should see: ✅ POLLING SERVICE CONNECTED
  ```

- [ ] **No Errors in Logs**
  ```bash
  grep -i "error" logs/*.log
  # Should return: few/no critical errors
  ```

---

## Post-Deployment Verification

### 1. Load Testing
```bash
# Install artillery (load testing tool)
npm install -g artillery

# Create test file: test-load.yml
# Run basic load test
artillery run test-load.yml
```

### 2. Connection Test from Android
```bash
# Build test APK with new endpoints
# Install on test device
# Open in Activity
// In onCreate():
val wsManager = WebSocketManager.getInstance()
wsManager.connect("wss://api.yourdomain.com:3004", token)

// Check logs
adb logcat WebSocketManager
// Should show successful connection
```

### 3. Real Transaction Testing
- [ ] Send friend request → Verify received
- [ ] Make voice call → Verify ICE candidates exchange
- [ ] Send message → Verify delivery
- [ ] Upload profile image → Verify encryption
- [ ] Download media → Verify authorization

---

## Troubleshooting During Deployment

### Services Won't Start
```bash
# Check port conflicts
sudo lsof -i :3001
sudo lsof -i :3004

# Check logs for errors
cat logs/call-service.log | tail -100
tail -f logs/admin-panel-service.log

# Kill any conflicting processes
sudo killall node
```

### WebSocket Errors on Android
```bash
# Verify polling service is accessible
curl -s http://your-server:3004/health

# Check firewall rules
sudo iptables -L | grep 3004

# Test from Android device
adb shell curl http://your-server:3004/health
```

### Admin Dashboard Won't Load
```bash
# Check if admin service is running
curl -s http://localhost:3006/health

# Verify port 3006 is open in firewall
sudo ufw allow 3006/tcp

# Check logs
tail -f logs/admin-panel-service.log
```

### Database Connection Issues
```bash
# Test MongoDB connection
mongosh "mongodb://your-url"

# Test Redis
redis-cli ping

# Update connection strings in config.js
# Restart services
./stop-all.sh
./start-all.sh
```

---

## Rollback Plan

### If Something Goes Wrong
```bash
# 1. Stop all services
./stop-all.sh

# 2. Restore from backup
mongorestore --uri="mongodb://..." /backups/pre-deploy-20240325/

# 3. Revert code changes
git checkout previous-version
npm install

# 4. Start services
./start-all.sh

# 5. Notify team and investigate
```

---

## Production Success Metrics

✅ **Deployment Complete When:**
1. All 6 services show "healthy" status
2. Admin dashboard loads and updates metrics
3. Android app successfully connects via polling service
4. WebSocket service available as optional secondary
5. No errors in last 100 log lines
6. All ports (3001-3006) listening and accessible
7. Database connections operational
8. systemd service auto-starts on reboot
9. Health checks running every 5 minutes
10. Team can access admin dashboard and view metrics

---

**🚀 Production Deployment Ready**
