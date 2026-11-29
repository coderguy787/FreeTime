# Debian 13 Linux Deployment Guide
## FreeTime Master-Server Production Setup

### 🎯 Overview
This server is specifically designed for **Debian 13 Linux** deployment with the following architecture:
- **Domain**: `freetime.publicvm.com`
- **Public IP**: `80.117.176.191`
- **Target Environment**: Debian 13 (Linux)

### 📋 System Requirements

#### Minimum System Specifications
- **OS**: Debian 13 (Trixie) or compatible
- **RAM**: 2GB minimum, 4GB recommended
- **Storage**: 20GB minimum, SSD recommended
- **Network**: Public internet access with port 80 open

#### Required Software
```bash
# Node.js 18+ (recommended: v20+)
curl -fsSL https://deb.nodesource.com/setup_20.x | sudo -E bash -
sudo apt-get install -y nodejs

# MongoDB 6.0+
wget -qO - https://www.mongodb.org/static/pgp/server-6.0.asc | sudo apt-key add -
echo "deb [ arch=amd64,arm64 ] https://repo.mongodb.org/apt/ubuntu focal/mongodb-org/6.0 multiverse" | sudo tee /etc/apt/sources.list.d/mongodb-org-6.0.list
sudo apt-get update
sudo apt-get install -y mongodb-org

# nginx (for reverse proxy)
sudo apt-get install -y nginx
```

### 🚀 Quick Deployment (3 Commands)

```bash
# 1. Initial setup (one-time)
cd /path/to/master-server
chmod +x setup.sh
./setup.sh

# 2. Start all services
sudo chmod +x start-all.sh
sudo ./start-all.sh

# 3. Verify deployment
curl http://freetime.publicvm.com/api/health
```

### 📁 Directory Structure

```
master-server/
├── start-all.sh              # Main startup script (Linux)
├── stop-all.sh               # Stop all services
├── setup.sh                  # Initial setup script
├── config/.env               # Environment configuration
├── api/
│   └── master-server-api.js  # Main API server
├── admin-panel/
│   └── admin-panel-server.js # Admin interface
├── websocket/
│   └── securechat-websocket-server.js # WebSocket server
├── peer-network/
│   └── peer-master-server.js # P2P network server
├── certs/                    # SSL certificates
├── logs/                     # Application logs
└── nginx-freetime-api.conf   # nginx configuration
```

### 🔧 Service Architecture

#### Port Configuration
| Service | Internal Port | External Access | Protocol |
|---------|---------------|-----------------|----------|
| API Server | 8443 (HTTPS) | Via nginx (80) | HTTPS |
| Admin Panel | 3001 | Local only | HTTP |
| WebSocket | 8080 | Via nginx (/ws) | WSS |
| Peer Network | 9080 | Via nginx (/peer) | WSS |
| MongoDB | 27017 | Internal only | TCP |
| nginx | 80 | Public | HTTP/HTTPS |

#### nginx Reverse Proxy Setup
```nginx
# Public endpoints:
# http://freetime.publicvm.com/api/* → localhost:8443
# http://freetime.publicvm.com/ws/*  → localhost:8080  
# http://freetime.publicvm.com/peer/* → localhost:9080
```

### 🛠️ Step-by-Step Deployment

#### Step 1: System Preparation
```bash
# Update system
sudo apt update && sudo apt upgrade -y

# Install required dependencies
sudo apt install -y curl wget git build-essential

# Install Node.js (v20 recommended)
curl -fsSL https://deb.nodesource.com/setup_20.x | sudo -E bash -
sudo apt-get install -y nodejs

# Verify installation
node --version  # Should be v20.x.x
npm --version   # Should be 9.x.x or higher
```

#### Step 2: MongoDB Setup
```bash
# Install MongoDB
wget -qO - https://www.mongodb.org/static/pgp/server-6.0.asc | sudo apt-key add -
echo "deb [ arch=amd64,arm64 ] https://repo.mongodb.org/apt/ubuntu focal/mongodb-org/6.0 multiverse" | sudo tee /etc/apt/sources.list.d/mongodb-org-6.0.list
sudo apt-get update
sudo apt-get install -y mongodb-org

# Start and enable MongoDB
sudo systemctl start mongod
sudo systemctl enable mongod

# Verify MongoDB is running
sudo systemctl status mongod
```

#### Step 3: nginx Setup
```bash
# Install nginx
sudo apt install -y nginx

# Start and enable nginx
sudo systemctl start nginx
sudo systemctl enable nginx

# Configure nginx for FreeTime
sudo cp nginx-freetime-api.conf /etc/nginx/sites-available/freetime-api
sudo ln -s /etc/nginx/sites-available/freetime-api /etc/nginx/sites-enabled/
sudo rm /etc/nginx/sites-enabled/default  # Remove default site

# Test nginx configuration
sudo nginx -t

# Reload nginx
sudo systemctl reload nginx
```

#### Step 4: Application Setup
```bash
# Navigate to application directory
cd /home/furrmin/master-server  # Or your deployment path

# Make scripts executable
chmod +x setup.sh start-all.sh stop-all.sh

# Run initial setup
./setup.sh

# This will:
# - Install Node.js dependencies
# - Create necessary directories
# - Set proper permissions
# - Validate configuration
```

#### Step 5: SSL Certificate Setup
```bash
# The application expects SSL certificates in certs/ directory
# Place your certificates at:
# - certs/fullchain.pem (certificate)
# - certs/privkey.pem (private key)

# For Let's Encrypt (recommended):
sudo apt install -y certbot python3-certbot-nginx
sudo certbot --nginx -d freetime.publicvm.com

# Copy certificates to application directory
sudo cp /etc/letsencrypt/live/freetime.publicvm.com/fullchain.pem certs/
sudo cp /etc/letsencrypt/live/freetime.publicvm.com/privkey.pem certs/
sudo chown $USER:$USER certs/*.pem
```

#### Step 6: Start Services
```bash
# Start all services (requires sudo for port 8443)
sudo ./start-all.sh

# Services started:
# - API Server (port 8443, HTTPS)
# - Admin Panel (port 3001)
# - WebSocket Server (port 8080)
# - Peer Network (port 9080)
```

### ✅ Verification Checklist

#### Basic Connectivity Tests
```bash
# Test API health endpoint
curl http://freetime.publicvm.com/api/health

# Test admin panel
curl http://localhost:3001/

# Check all processes
ps aux | grep node

# Check port status
sudo lsof -i :8443    # API (HTTPS)
sudo lsof -i :3001   # Admin Panel
sudo lsof -i :8080   # WebSocket
sudo lsof -i :9080   # Peer Network
sudo lsof -i :27017  # MongoDB
```

#### Log Verification
```bash
# Check API logs
tail -f logs/api-service.log

# Check admin panel logs
tail -f logs/admin-panel.log

# Check nginx logs
sudo tail -f /var/log/nginx/access.log
sudo tail -f /var/log/nginx/error.log

# Check MongoDB logs
sudo tail -f /var/log/mongodb/mongod.log
```

### 🔒 Security Configuration

#### Firewall Setup
```bash
# Configure UFW firewall
sudo ufw enable
sudo ufw allow ssh
sudo ufw allow 80/tcp
sudo ufw allow 8443/tcp
sudo ufw status
```

#### SSL/TLS Configuration
- **Certificates**: Use Let's Encrypt or your own SSL certificates
- **Protocol**: TLS 1.2+ enforced
- **Ciphers**: Modern cipher suites configured
- **HSTS**: HTTP Strict Transport Security enabled

#### Database Security
```bash
# MongoDB security (optional but recommended)
# Enable authentication in MongoDB
# Create dedicated database user
# Restrict network access to localhost
```

### 🚨 Troubleshooting

#### Common Issues

1. **Port 8443 Permission Denied**
   ```bash
   # Solution: Run with sudo for privileged port
   sudo ./start-all.sh
   ```

2. **MongoDB Connection Failed**
   ```bash
   # Check MongoDB status
   sudo systemctl status mongod
   
   # Restart MongoDB
   sudo systemctl restart mongod
   
   # Check MongoDB logs
   sudo tail -50 /var/log/mongodb/mongod.log
   ```

3. **nginx 502 Bad Gateway**
   ```bash
   # Check if API is running
   sudo lsof -i :8443
   
   # Check nginx error logs
   sudo tail -50 /var/log/nginx/error.log
   
   # Test API directly
   curl https://localhost:8443/api/health
   ```

4. **SSL Certificate Issues**
   ```bash
   # Verify certificate files exist
   ls -la certs/
   
   # Check certificate permissions
   chmod 600 certs/privkey.pem
   chmod 644 certs/fullchain.pem
   
   # Test SSL configuration
   openssl s_client -connect freetime.publicvm.com:8443
   ```

#### Service Management
```bash
# Stop all services
sudo ./stop-all.sh

# Restart services
sudo ./stop-all.sh
sleep 2
sudo ./start-all.sh

# Check individual service logs
tail -f logs/api-service.log      # API Server
tail -f logs/admin-panel.log      # Admin Panel
tail -f logs/websocket.log         # WebSocket
tail -f logs/peer-network.log      # Peer Network
```

### 📊 Monitoring

#### Health Monitoring Script
```bash
# Create a simple health check
#!/bin/bash
echo "=== FreeTime Service Health Check ==="
echo "API: $(curl -s -o /dev/null -w "%{http_code}" http://freetime.publicvm.com/api/health)"
echo "Admin: $(curl -s -o /dev/null -w "%{http_code}" http://localhost:3001/)"
echo "MongoDB: $(sudo systemctl is-active mongod)"
echo "nginx: $(sudo systemctl is-active nginx)"
```

#### Log Rotation
```bash
# Setup log rotation for application logs
sudo nano /etc/logrotate.d/freetime

# Content:
/home/furrmin/master-server/logs/*.log {
    daily
    missingok
    rotate 30
    compress
    delaycompress
    notifempty
    create 644 $USER $USER
}
```

### 🔄 Maintenance

#### Regular Maintenance Tasks
```bash
# Weekly:
# - Update system packages
sudo apt update && sudo apt upgrade -y

# - Rotate logs
sudo logrotate -f /etc/logrotate.d/freetime

# - Check disk space
df -h

# - Backup MongoDB
mongodump --db freetime --out /backup/$(date +%Y%m%d)

# Monthly:
# - Renew SSL certificates
sudo certbot renew

# - Update Node.js dependencies
npm update
```

### 📞 Support

#### Emergency Contacts
- **Domain**: freetime.publicvm.com
- **Public IP**: 80.117.176.191
- **Documentation**: See files in this directory
- **Configuration**: config/.env

#### Quick Reference
| Command | Purpose |
|---------|---------|
| `sudo ./start-all.sh` | Start all services |
| `sudo ./stop-all.sh` | Stop all services |
| `./setup.sh` | Initial setup |
| `curl freetime.publicvm.com/api/health` | Test API |
| `tail -f logs/api-service.log` | View API logs |
| `sudo systemctl status mongod` | Check MongoDB |
| `sudo systemctl reload nginx` | Reload nginx |

---

**Deployment Target**: Debian 13 Linux Server  
**Architecture**: nginx Reverse Proxy + Node.js Services  
**Database**: MongoDB 6.0+  
**SSL**: Let's Encrypt (recommended)  

This server is production-ready and designed specifically for Debian 13 Linux environments.
