# FreeTime Services Status & Fix Guide

**Status Report: March 7, 2026**

## 📊 Current Service Status

```
✅ Admin Panel       - ONLINE (http://localhost:3001)
⚠️  API Server       - UNHEALTHY (MongoDB connection failed)
❌ WebSocket Server  - OFFLINE (MongoDB connection failed)
❌ Peer Network      - OFFLINE (MongoDB connection failed)
❌ MongoDB           - OFFLINE (Not running)
```

## 🔴 Root Cause

**MongoDB is not running** on port 27017. All backend services require MongoDB to function:
- API Server checks MongoDB health and returns 503 if unavailable
- WebSocket Server attempts to connect and exits if MongoDB unavailable
- Peer Network attempts to connect and exits if MongoDB unavailable

## ✅ Solutions to Fix

### Option 1: Start MongoDB with Docker (Recommended for Windows)

```powershell
# Step 1: Start Docker Desktop
Start-Process "C:\Program Files\Docker\Docker\Docker.exe"
Start-Sleep -Seconds 15  # Wait for Docker to start

# Step 2: Run MongoDB container
docker run -d `
  --name freetime-mongodb `
  -p 27017:27017 `
  -e MONGO_INITDB_ROOT_USERNAME=admin `
  -e MONGO_INITDB_ROOT_PASSWORD=changeme `
  -e MONGO_INITDB_DATABASE=freetime `
  mongo:6.0-alpine

# Step 3: Verify MongoDB is running
docker logs freetime-mongodb

# Step 4: Stop MongoDB (when done)
docker stop freetime-mongodb
docker rm freetime-mongodb
```

### Option 2: Use MongoDB Atlas (Cloud - No Local Installation)

1. Go to https://www.mongodb.com/cloud/atlas
2. Create a free account
3. Create a project and cluster
4. Get the connection string (looks like: `mongodb+srv://username:password@cluster.mongodb.net/database`)
5. Update `.env` with `MONGODB_URI=your_connection_string`
6. Run services again: `npm start`

### Option 3: Install MongoDB Locally on Windows

```powershell
# Download and install MongoDB Community Edition
# https://www.mongodb.com/try/download/community

# Start MongoDB service
net start MongoDB

# Or use MongoDB manually:
# C:\Program Files\MongoDB\Server\6.0\bin\mongod.exe
```

## 🚀 Starting Services (After MongoDB is Running)

### Method 1: Start Services Individually
```powershell
cd master-server

# Terminal 1 - API Server
npm start

# Terminal 2 - WebSocket Server  
npm run ws

# Terminal 3 - Peer Network
npm run peer

# Terminal 4 - Admin Panel (optional, starts automatically)
npm run admin
```

### Method 2: Start All at Once (Linux/macOS/Git Bash on Windows)
```bash
cd master-server
bash start-all.sh
```

### Method 3: Use Docker Compose (All Services + MongoDB)
```bash
cd SecureChatApp
docker-compose up -d
```

## 📱 Verify Everything is Working

### Check Service Status
```powershell
cd master-server
node diagnose-services.js
```

Expected output:
```
✅ API Server        - ONLINE
✅ WebSocket Server  - ONLINE
✅ Peer Network      - ONLINE
✓ MongoDB            - OK
✅ Admin Panel       - ONLINE
```

### Access Admin Panel
```
URL: http://192.168.1.7:3001
Username: admin
Password: CHANGE_ME
```

### Test Android App Profile Fetching
1. Login to Android app
2. Go to Profile screen
3. Should now display profile information (without 401 errors)

## 📋 Troubleshooting

### API Server still unhealthy after MongoDB starts
1. Check MongoDB is running: `docker logs freetime-mongodb`
2. Verify connection: `telnet 127.0.0.1 27017`
3. Check firewall isn't blocking port 27017
4. Restart API server: Stop process and run `npm start` again

### WebSocket/Peer servers show OFFLINE
1. Verify MongoDB is online first
2. Kill existing processes: `taskkill /F /IM node.exe`
3. Start fresh: `npm start`, `npm run ws`, `npm run peer`

### Port already in use
```powershell
# Find process using the port
netstat -ano | findstr :8443    # API
netstat -ano | findstr :8080   # WebSocket  
netstat -ano | findstr :9080   # Peer
netstat -ano | findstr :27017  # MongoDB

# Kill the process (replace PID)
taskkill /PID <PID> /F
```

### MongoDB connection timeout
- First verify MongoDB is actually running: `docker ps` or check mongod process
- Check MONGODB_URI in .env is correct
- If using MongoDB Atlas, verify credentials and network whitelist
- Add IP 192.168.1.7 to MongoDB Atlas network access

## 🔐 Authentication Fix Applied

A fix for the "HTTP 401 Unauthorized" error in the admin panel has been applied:

**Changes Made:**
- ✅ Admin panel now accepts JWT Bearer tokens for authentication
- ✅ Service status monitoring endpoint now works without HMAC signatures
- ✅ Backward compatible with HMAC authentication

**What this means:**
- Admin panel login now works correctly
- Service monitoring tab shows actual service status
- Profiles in Android app will display once API server is healthy

## 📝 Files Modified

- `master-server/admin-panel/admin-com-port.js` - JWT authentication support
- `master-server/admin-panel/admin-panel-server.js` - Configuration for JWT
- `master-server/diagnose-services.js` - New diagnostic tool (created)

## 🔗 Quick Links

- **Admin Panel**: http://192.168.1.7:3001
- **API Server**: https://localhost:8443 (or https://192.168.1.7:8443)
- **WebSocket**: wss://localhost:8080 (or wss://192.168.1.7:8080)
- **Peer Network**: wss://localhost:9080 (or wss://192.168.1.7:9080)
- **MongoDB**: mongodb://admin:changeme@localhost:27017/freetime

---

**Next Steps:**
1. ✅ Start MongoDB using your preferred method (Docker recommended)
2. ✅ Verify services are online with `node diagnose-services.js`
3. ✅ Test admin panel access
4. ✅ Test Android app profile display
