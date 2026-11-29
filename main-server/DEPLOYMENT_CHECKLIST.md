# Deployment Checklist - FreeTime Master-Server (nginx Reverse Proxy)

## ⚡ Quick Start (3 Steps)

```bash
# Step 1: Setup nginx configuration
sudo cp /home/furrmin/master-server/nginx-freetime-api.conf /etc/nginx/sites-available/freetime-api
sudo ln -s /etc/nginx/sites-available/freetime-api /etc/nginx/sites-enabled/freetime-api
sudo nginx -t && sudo systemctl reload nginx

# Step 2: Start services (NO SUDO NEEDED!)
cd /home/furrmin/master-server
chmod +x start-server.sh
./start-server.sh

# Step 3: Verify it works
curl http://freetime.publicvm.com/api/health
```

## Architecture ✅ FINALIZED

**Port Configuration in `.env`:**
- [x] `PORT_API=8000` (internal - Node.js)
- [x] `PORT_ADMIN_PANEL=3001` (internal)
- [x] `PORT_WEBSOCKET=8080` (internal)
- [x] `PORT_PEER=9090` (internal)
- [x] nginx on port 80 (PUBLIC facing, already running)

**Public Access (via nginx):**
- `http://freetime.publicvm.com/api/*` → proxies to `localhost:8000`
- `http://freetime.publicvm.com/ws/*` → proxies to `localhost:8080`
- `http://freetime.publicvm.com/peer/*` → proxies to `localhost:9090`

**Android App Configuration:**
- ✅ Default URL: `http://freetime.publicvm.com/api` (no port needed!)
- ✅ Timeout: 5 seconds
- ✅ Retry logic: 3 attempts with exponential backoff
- ✅ Network security: Cleartext allowed for development

### 2. System Requirements Check

**Verify on Linux Server:**

```bash
# Check Node.js version (need v18.20.8+)
node --version

# Check npm version (need 10.8.2+)
npm --version

# Check MongoDB installation and status
sudo systemctl status mongod
# Expected: active (running)

# Check nginx installation and status
sudo systemctl status nginx
# Expected: active (running) on port 80
```

### 3. Pre-Deployment Checks

```bash
# [ ] Is MongoDB running?
sudo systemctl status mongod
# Expected: active (running)

# [ ] Can we connect to MongoDB?
mongo --eval "db.adminCommand('ping')"
# Expected: { "ok" : 1 }

# [ ] Is nginx running?
sudo systemctl status nginx
# Expected: active (running)

# [ ] Is port 80 in use by nginx?
sudo lsof -i :80
# Expected: nginx listening on port 80

# [ ] Is port 8000 available?
sudo lsof -i :8000
# Expected: No output (port is free)
```

## Deployment Steps

### Step 1: Setup nginx Configuration (One-Time)

```bash
# [ ] Copy nginx config to sites-available
sudo cp /home/furrmin/master-server/nginx-freetime-api.conf \
  /etc/nginx/sites-available/freetime-api

# [ ] Enable the site (create symlink)
sudo ln -s /etc/nginx/sites-available/freetime-api \
  /etc/nginx/sites-enabled/freetime-api

# [ ] Test nginx configuration
sudo nginx -t
# Expected: syntax is ok, test is successful

# [ ] Reload nginx
sudo systemctl reload nginx
# Expected: No errors
```

### Step 2: Verify nginx Configuration

```bash
# [ ] Check if our site is enabled
ls -la /etc/nginx/sites-enabled/freetime-api
# Expected: Symlink to /etc/nginx/sites-available/freetime-api

# [ ] Verify the upstreams are configured
sudo grep -A 3 "upstream freetime" /etc/nginx/sites-available/freetime-api
# Expected: Upstream definitions present

# [ ] Verify location blocks
sudo grep "location /" /etc/nginx/sites-available/freetime-api
# Expected: /api/, /health, /ws, /peer locations
```

### Step 3: Start the Application (NO SUDO NEEDED!)

```bash
# [ ] Navigate to master-server
cd /home/furrmin/master-server

# [ ] Make start script executable
chmod +x start-server.sh

# [ ] Start the server
./start-server.sh

# [ ] Wait 3 seconds for startup
sleep 3

# [ ] Verify MongoDB check passed
echo "Status: Check output above for MongoDB check"

# [ ] Verify nginx check passed
echo "Status: Check output above for nginx check"

# [ ] Verify processes started
lsof -i :8000
# Expected: node (API) listening on port 8000

lsof -i :3001
# Expected: node (Admin panel) listening on port 3001
```

### Step 4: Verify Connectivity

```bash
# [ ] Test API health (internal via Node.js)
curl -v http://localhost:8000/api/health
# Expected: HTTP/1.1 200 OK with JSON response

# [ ] Test API health (via localhost nginx proxy)
curl -v http://localhost/api/health
# Expected: Same response as above

# [ ] Test API health (via external domain)
curl -v http://freetime.publicvm.com/api/health
# Expected: Same response, no errors

# [ ] Test admin panel health
curl http://localhost:3001/
# Expected: HTML response or JSON with server info
```

## Post-Deployment Verification

### Check Logs

```bash
# [ ] Check API server logs (last 30 lines)
tail -30 /home/furrmin/master-server/logs/api-service.log
# Expected: Startup messages, no ERROR messages

# [ ] Check nginx access log
sudo tail -20 /var/log/nginx/access.log | grep freetime
# Expected: Requests logged with HTTP 200, 404, etc.

# [ ] Check nginx error log
sudo tail -20 /var/log/nginx/error.log
# Expected: No 502 Bad Gateway or upstream errors

# [ ] Check for any critical errors
tail -50 /home/furrmin/master-server/logs/api-service.log | grep -i "error\|fatal"
# Expected: No output (no errors)
```

### Verify All Services

```bash
# [ ] Verify MongoDB
sudo lsof -i :27017
# Expected: mongod process

# [ ] Verify nginx
sudo lsof -i :80
# Expected: nginx processes (master + workers)

# [ ] Verify API
lsof -i :8000
# Expected: node process

# [ ] Verify Admin Panel
lsof -i :3001
# Expected: node process

# [ ] Verify all ports
echo "=== Port Check ===" && \
for port in 27017 80 8000 3001; do \
  echo -n "Port $port: "; \
  lsof -i :$port >/dev/null && echo "✅ Open" || echo "❌ Closed"; \
done
```

## Troubleshooting Checklist

### Problem: 502 Bad Gateway (API not responding)

```bash
# [ ] Is API running?
lsof -i :8000
# If no: Check logs: tail -50 /home/furrmin/master-server/logs/api-service.log

# [ ] Is localhost:8000 accessible?
nc -zv localhost 8000
# If fails: API process might be crashed

# [ ] Check upstream configuration
sudo grep "server localhost:8000" /etc/nginx/sites-available/freetime-api
# Expected: Present and correct

# [ ] Check nginx error logs
sudo tail -30 /var/log/nginx/error.log
# Look for "upstream timed out", "connection refused"

# Restart API:
pkill -f "node api-service.js"
sleep 2
cd /home/furrmin/master-server
node api-service.js &
```

### Problem: Connection Timeout (Firewall issue)

```bash
# [ ] Is nginx listening on port 80?
sudo lsof -i :80
# Expected: nginx in LISTEN

# [ ] Is port 80 open externally?
curl -v http://freetime.publicvm.com/api/health
# If timeout: Contact hosting provider about firewall

# [ ] Check local firewall
sudo ufw status
# Verify port 80 is allowed: sudo ufw allow 80

# [ ] Check iptables
sudo iptables -n -L | grep "80\|freetime"
```

### Problem: "Address already in use"

```bash
# [ ] Find process using the port
sudo lsof -i :80
sudo lsof -i :8000
sudo lsof -i :3001

# [ ] Kill process if needed
sudo kill -9 <PID>

# [ ] Restart services
pkill -f "node"
sudo systemctl restart nginx
sleep 2
./start-server.sh
```

### Problem: MongoDB connection error

```bash
# [ ] Is MongoDB running?
sudo systemctl status mongod

# [ ] Can we connect?
mongo --eval "db.adminCommand('ping')"
# Expected: { "ok" : 1 }

# [ ] Restart MongoDB
sudo systemctl restart mongod
sleep 3

# [ ] Check MongoDB logs
tail -50 /var/log/mongodb/mongod.log

# [ ] Port in use?
sudo lsof -i :27017
```

### Problem: nginx won't reload

```bash
# [ ] Test configuration first
sudo nginx -t
# If fails: Fix the error shown

# [ ] Check syntax errors
sudo cat /etc/nginx/sites-available/freetime-api

# [ ] Reload nginx
sudo systemctl reload nginx

# Or restart
sudo systemctl restart nginx
```

## Success Criteria ✅

After deployment, verify all of the following:

- [x] **nginx**: Running on port 80 and listening
- [x] **API Server**: Running on internal port 8000
- [x] **Admin Panel**: Running on port 3001
- [x] **MongoDB**: Running and responsive
- [x] **External Access**: `curl http://freetime.publicvm.com/api/health` works
- [x] **No sudo needed**: `./start-server.sh` starts everything without sudo
- [x] **No errors in logs**: grep "ERROR" logs/api-service.log returns nothing
- [x] **nginx error logs clean**: sudo tail -20 /var/log/nginx/error.log shows no 502/upstream errors
- [x] **All 4 Node processes**: ps aux | grep "node" shows 2 processes (API + Admin)
- [x] **Android app connects**: Verify login works from app

## Status Summary Table

| Component | Status | Port | Verification |
|-----------|--------|------|--------------|
| MongoDB | ✅ Running | 27017 | `sudo systemctl status mongod` |
| nginx | ✅ Running | 80 | `sudo systemctl status nginx` |
| Node.js API | ✅ Running | 8000 | `lsof -i :8000` |
| Admin Panel | ✅ Running | 3001 | `lsof -i :3001` |
| **External Access** | ✅ Working | 80 | `curl freetime.publicvm.com/api/health` |
| **Android App** | ✅ Connected | - | Login works in app |

## Emergency Restart

```bash
# If something goes wrong, use this:

# 1. Stop everything
pkill -f "node api-service.js"
pkill -f "node admin-panel-server.js"
pkill -f "node"

# 2. Wait
sleep 2

# 3. Restart all services
cd /home/furrmin/master-server
./start-server.sh

# 4. Verify
curl http://freetime.publicvm.com/api/health
```

## Quick Reference Commands

| Command | Purpose |
|---------|---------|
| `./start-server.sh` | Start all services |
| `./stop-port-80.sh` | Stop all services |
| `curl http://freetime.publicvm.com/api/health` | Test external API |
| `tail -50 logs/api-service.log` | View API logs |
| `sudo tail -20 /var/log/nginx/error.log` | Check nginx errors |
| `lsof -i :8000` | Verify API running |
| `sudo lsof -i :80` | Verify nginx running |
| `sudo systemctl status mongodb` | Check MongoDB |
| `ps aux \| grep "node"` | List all Node processes |
| `sudo systemctl reload nginx` | Reload nginx config |

## Documentation

- **nginx Setup**: See `NGINX_SETUP.md` in this directory
- **Server Architecture**: See `docs/SERVER_STRUCTURE.md`
- **API Integration**: See `docs/ANDROID_INTEGRATION.md`
- **Troubleshooting**: This file (DEPLOYMENT_CHECKLIST.md)
