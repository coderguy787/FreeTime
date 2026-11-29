# FreeTime Master-Server Deployment Guide

## Quick Start (After Copying to Debian 13)

```bash
cd ~/master-server

# 1. Generate SSL certificates (required for HTTPS)
sudo ./create-self-signed-cert.sh

# 2. Start all services
sudo ./start-all.sh

# 3. Monitor the startup (should complete in ~15 seconds)
# Watch for: "ALL SERVICES STARTED SUCCESSFULLY"

# 4. Verify ports are open
sudo ss -tlnp | grep -E ':(8443|3001|8080|9080)'
```

## Services & Ports

| Service | Port | Protocol | Purpose |
|---------|------|----------|---------|
| API Server | 8443 | HTTPS | REST API (messages, friends, calls) |
| WebSocket Server | 8080 | WSS (HTTPS/WebSocket) | Real-time notifications |
| Admin Panel | 3001 | HTTP | Backend administration |
| Peer Network | 9080 | HTTPS | P2P call streaming |

## SSL Certificate Setup

### Generate Self-Signed Certificate (365 days valid)
```bash
sudo ./create-self-signed-cert.sh
```

This creates:
- `certs/fullchain.pem` - SSL certificate
- `certs/privkey.pem` - Private key

Certificates are stored unencrypted (development). For production, use Let's Encrypt.

### Renew Certificate (after 365 days)
```bash
sudo ./create-self-signed-cert.sh
sudo ./stop-all.sh
sleep 3
sudo ./start-all.sh
```

## Starting & Stopping Services

### Start all services
```bash
cd ~/master-server
sudo ./start-all.sh
```

### Stop all services
```bash
cd ~/master-server
./stop-all.sh
```

### Restart services
```bash
cd ~/master-server
./stop-all.sh
sleep 3
sudo ./start-all.sh
```

### Check service status
```bash
# Watch logs in real-time
tail -f logs/*.log

# Check specific service
tail -f logs/api-service.log      # API Server
tail -f logs/websocket.log         # WebSocket
tail -f logs/admin-panel.log       # Admin Panel
tail -f logs/peer-network.log      # Peer Network

# Verify ports are listening
sudo ss -tlnp | grep node
```

## Configuration

### Environment Variables (config/.env)
Required variables:
```
MONGODB_URI=mongodb://localhost:27017/freetime
JWT_SECRET=<your-secret-key>
FIREBASE_PROJECT_ID=<firebase-project>
FIREBASE_PRIVATE_KEY=<firebase-key>
FIREBASE_CLIENT_EMAIL=<firebase-email>
```

*Note: If upgrading from previous installation, preserve your existing config/.env*

## Troubleshooting

### Port already in use
```bash
# Kill old processes
sudo pkill -9 node

# Wait for cleanup
sleep 3

# Restart
sudo ./start-all.sh
```

### WebSocket not connecting in app
- Check WebSocket logs: `tail logs/websocket.log`
- Verify port 8080 is open: `sudo ss -tlnp | grep 8080`
- Ensure SSL certificates exist: `ls -la certs/`

### MongoDB connection failed
```bash
# Check MongoDB is running
sudo systemctl status mongod

# Start MongoDB if needed
sudo systemctl start mongod
```

### Admin panel not accessible
- Check firewall allows port 3001 from your IP
- Access via: `http://your-server:3001`
- Default restricted to LAN only (security feature)

## Health Check

Test all services are responding:

```bash
# API Server (HTTPS - ignore certificate warnings)
curl -k https://localhost/health

# WebSocket Server  
curl -k https://localhost:8080/health

# Admin Panel
curl http://localhost:3001/health

# Peer Network
curl -k https://localhost:9080/health

# All should return HTTP 200 with JSON response
```

## Logging & Monitoring

### View all logs
```bash
# Real-time monitoring
tail -f logs/*.log

# Last 50 lines
tail -50 logs/*.log

# Search for errors
grep ERROR logs/*.log
grep WARN logs/*.log
```

### Log file locations
- `logs/api-service.log` - Main API server
- `logs/websocket.log` - WebSocket/real-time events
- `logs/admin-panel.log` - Admin panel
- `logs/peer-network.log` - P2P network

## Performance Tuning

### MongoDB Connection Pool (config/.env)
```
MONGO_POOL_SIZE=20        # Connection pool size (default: 10)
MONGO_TIMEOUT=30000       # Query timeout in ms (default: 30000)
```

### Increase for high load
- MONGO_POOL_SIZE=50 (if serving 100+ concurrent users)
- MONGO_TIMEOUT=60000 (if slow network)

## Security Notes

⚠️ **Development Setup:**
- Self-signed SSL certificate (not browser-trusted)
- Basic security configuration
- Not suitable for public production

🔒 **For Production:**
1. Replace self-signed cert with Let's Encrypt
2. Enable CORS restrictions
3. Implement rate limiting
4. Use environment-specific secrets
5. Enable MongoDB authentication
6. Use firewall to restrict admin panel to LAN only

## Updates & Maintenance

### Before updating code
```bash
# Backup current installation
cp -r ~/master-server ~/master-server.backup

# Stop services
./stop-all.sh
```

### After updating code
```bash
# Install new dependencies if changed
npm install --production

# Restart services
sudo ./start-all.sh

# Monitor for errors
tail -f logs/*.log
```

## Additional Help

### View complete startup output
```bash
# Re-run startup script with verbose output
sudo bash -x ./start-all.sh
```

### Check Process Status
```bash
# List all Node.js processes
ps aux | grep node

# Show with PIDs
lsof -p $(pgrep -d, node)
```

### Database Inspection
```bash
# Connect to MongoDB
mongo mongodb://localhost:27017/freetime

# Check collections
db.getCollectionNames()

# View FCM tokens
db.FCMTokens.find().pretty()

# View users
db.users.find().pretty()
```

---

**Last Updated:** March 29, 2026  
**Server Version:** FreeTime Master-Server v1.0  
**Node.js:** v18.20.8+  
**MongoDB:** 4.4+ required
