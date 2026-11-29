# FreeTime Master Server Documentation Index

## Quick Links

### 🚀 Getting Started
- **[Quick Start Guide](./QUICK_START.md)** - 5-minute setup
- **[Debug Guide](./DEBUG_GUIDE.md)** - Testing & troubleshooting
- **[Security Summary](./SECURITY_COMMUNICATION_SUMMARY.md)** - Overview of security features

### 📖 Technical Documentation
- **[Admin Communication Protocol](./ADMIN_COMMUNICATION_PROTOCOL.md)** - Complete specification for admin-server communication
- **[Architecture Guide](../docs/ARCHITECTURE.md)** - System design and components
- **[API Documentation](../docs/API.md)** - RESTful API endpoints
- **[Rooms API](./docs/MASTER_SERVER_STRUCTURE.md#rooms-chat-channels-are-the-legacy-name)** - Chat Rooms (`/api/rooms/*`), with `/api/channels/*` legacy aliases, dual `room.*`/`channel.*` socket events and the unchanged physical `channels` collection

### 🧪 Testing & Quality Assurance
- **[Integration Test Suite](./integration-test.js)** - Complete test suite covering all communication paths
- **[Debug & Test Suite](./debug-and-test-suite.js)** - Service connectivity verification

### 🔐 Security
- **[AdminComPort Source](./admin-panel/admin-com-port.js)** - Secure authentication layer
- **[Admin Panel Server](./admin-panel/admin-panel-server.js)** - Admin dashboard backend
- **[Master Server API](./master-server-api.js)** - Main API with security integration

---

## Project Overview

The FreeTime project is a secure, real-time chat application with:

- **Android Mobile App** - User interface for messaging, friend management, and chat
- **Master Server** - Central API handling authentication, data storage, and real-time events
- **Admin Panel** - Dashboard for system monitoring and administrative tasks
- **WebSocket Server** - Real-time chat message delivery
- **Peer Network** - P2P peer-to-peer communication (optional)
- **MongoDB** - User data, messages, friend lists, and application state

### Rooms (formerly Channels)

The chat "Rooms" feature is the new name for what older clients call "Channels". The master server serves both `/api/rooms/*` and `/api/channels/*` paths through the same handlers, accepts `roomId`/`channelId` request fields, and returns both `roomId`/`roomName`/`rooms` and the legacy `channelId`/`channelName`/`channels` keys. Socket notifications are emitted as both `room.*` and `channel.*` events. The MongoDB collection is still named `channels` and no stored field names were migrated. See [Master Server Structure](./docs/MASTER_SERVER_STRUCTURE.md#rooms-chat-channels-are-the-legacy-name) for the full route list.

---

## Communications Architecture

### 1. Admin-Server Communication
**Secure authenticated channel between admin panel and master server**

- **Protocol**: HTTP/HTTPS with HMAC-SHA256 signing
- **Authentication**: Admin token + HMAC signature
- **Verification**: Timestamp validation, rate limiting, audit logging
- **Endpoints**: `/api/admin/*` (protected)
- **Port**: 80 (HTTP) or 8443 (HTTPS)

[Details →](./ADMIN_COMMUNICATION_PROTOCOL.md)

### 2. App-Server Communication
**Secure authenticated channel between Android app and master server**

- **Protocol**: HTTP/HTTPS with JWT token
- **Authentication**: JWT Bearer token
- **Verification**: Token validation, user permissions, rate limiting
- **Endpoints**: `/auth/*`, `/users/*`, `/messages/*`, `/friends/*`, etc.
- **Port**: 80 (HTTP) or 8443 (HTTPS)

[Details →](../docs/API.md)

### 3. Real-time Communication
**WebSocket connection for live chat messages**

- **Protocol**: WebSocket (WSS for secure)
- **Connection**: JWT authenticated
- **Events**: message, typing, online_status, reactions
- **Port**: 8080 (WS) or 8443 (WSS with upgrade)

[Details →](./enhanced-websocket-handlers.js)

---

## Service Ports

| Service | Port | Protocol | Purpose | Auth Required |
|---------|------|----------|---------|---|
| Master API | 80 | HTTP | Main API server | Yes (JWT) |
| Master API | 8443 | HTTPS | Secure API server | Yes (JWT) |
| Admin Panel | 3001 | HTTP | Admin dashboard | Yes (HMAC) |
| WebSocket | 8080 | WSS | Real-time chat | Yes (JWT) |
| Peer Network | 9080 | WSS | P2P discovery | Yes (JWT) |
| MongoDB | 27017 | TCP | Database | Yes |

---

## Key Features

### Security
- ✅ HMAC-SHA256 request signing for admin operations
- ✅ JWT token-based authentication for app
- ✅ Timestamp validation (prevents replay attacks)
- ✅ Rate limiting (100 req/60s per admin, configurable per user)
- ✅ Comprehensive audit logging (all admin actions logged)
- ✅ Constant-time signature verification
- ✅ Real-time monitoring and alerts

### Functionality
- ✅ User authentication (registration, login, 2FA)
- ✅ Friend management (add, remove, block)
- ✅ Group chat support
- ✅ Real-time messaging with WebSocket
- ✅ Message persistence in MongoDB
- ✅ User presence/online status
- ✅ Typing indicators
- ✅ Message reactions (emoji)
- ✅ Media uploads (images, files)

### Operations
- ✅ Service health monitoring (API, WebSocket, Peer, MongoDB)
- ✅ System resource monitoring (CPU, RAM, uptime)
- ✅ Server configuration visibility
- ✅ Audit log retrieval and analysis
- ✅ Real-time service status

---

## Setup Instructions

### Prerequisites
- Node.js 14+ or 16+
- MongoDB 4.4+
- npm or yarn

### Installation

```bash
# 1. Clone repository
git clone <repo-url>
cd SecureChatApp/master-server

# 2. Install dependencies
npm install

# 3. Configure environment
cp .env.example .env
# Edit .env with your settings

# 4. Start services
npm run start:all
# Or individually:
node master-server-api.js &
node admin-panel/admin-panel-server.js &
node websocket-server.js &

# 5. Verify all services
node debug-and-test-suite.js
```

---

## Testing

### Run All Tests

```bash
# Complete test suite
node integration-test.js

# Expected output:
# ✅ API connectivity
# ✅ Admin panel connectivity
# ✅ Admin HMAC authentication
# ✅ App login flow
# ✅ Service monitoring
# ✅ All tests PASS
```

### Individual Service Tests

```bash
# Test API
curl http://localhost/health

# Test Admin Panel
curl http://192.168.1.7:3001/health

# Test Admin Authentication
./test-admin-auth.sh

# Test WebSocket
wscat -c ws://localhost:8080
```

---

## Configuration

### Environment Variables

```bash
# Server Configuration
PORT_API=80
PORT_ADMIN_PANEL=3001
PORT_WEBSOCKET=8080
PORT_PEER=9080
BIND_IP=192.168.1.7
DOMAIN=localhost

# Security
ADMIN_SECRET=your-very-long-random-secret
ADMIN_TOKEN=your-admin-token
JWT_SECRET=your-jwt-secret

# Database
MONGODB_URI=mongodb://localhost:27017/freetime

# Email (for 2FA)
SMTP_HOST=smtp.gmail.com
SMTP_PORT=587
SMTP_USER=your-email@gmail.com
SMTP_PASS=your-app-password

# Environment
NODE_ENV=production
LOG_LEVEL=info
```

---

## Monitoring & Maintenance

### Daily Operations

```bash
# Check service health
curl http://192.168.1.7:3001/api/admin/monitor

# View recent admin actions
tail -100 logs/admin-audit.log | jq '.'

# Check system resources
curl http://192.168.1.7:3001/api/admin/system
```

### Log Files

- `logs/admin-audit.log` - All admin actions (JSON lines)
- `logs/api-server.log` - API server logs
- `logs/error.log` - Error logs
- `logs/access.log` - HTTP access logs

### Backup

```bash
# Backup MongoDB
mongodump -d freetime -o ./backups/freetime-$(date +%Y%m%d)

# Backup logs
tar czf logs-$(date +%Y%m%d).tar.gz logs/

# Backup audit trail
cp logs/admin-audit.log backups/admin-audit-$(date +%Y%m%d).log
```

---

## Deployment

### Development

```bash
NODE_ENV=development node master-server-api.js
```

### Production

```bash
# Set strong secrets
export ADMIN_SECRET=$(openssl rand -hex 32)
export ADMIN_TOKEN=$(openssl rand -hex 32)
export JWT_SECRET=$(openssl rand -hex 32)

# Use HTTPS
export PORT_API=8443
export USE_HTTPS=true

# Enable production mode
export NODE_ENV=production

# Start with process manager
pm2 start ecosystem.config.js
```

---

## Troubleshooting

### Services Not Responding

```bash
# Run debug suite
node debug-and-test-suite.js

# Check firewall
sudo ufw status

# Check ports
netstat -tlnp | grep -E "(80|8443|3001|8080|9080)"

# Check logs
tail -50 logs/error.log
```

### Admin Authentication Fails

```bash
# Verify secrets
echo $ADMIN_SECRET
echo $ADMIN_TOKEN

# Test with correct values
ADMIN_SECRET="your-actual-secret" node integration-test.js

# Check audit logs
grep "failed_auth" logs/admin-audit.log
```

### App Connection Issues

```bash
# Verify app server URLs
grep -r "API_BASE_URL\|WEBSOCKET_URL" app/

# Test from app device
# Change localhost to 192.168.x.x or actual domain

# Check JWT token
curl -X POST http://localhost/auth/login \
  -H "Content-Type: application/json" \
  -d '{"phoneNumber": "+1234567890", "password": "test"}'
```

---

## Documentation Files

### Core Documentation
1. **[SECURITY_COMMUNICATION_SUMMARY.md](./SECURITY_COMMUNICATION_SUMMARY.md)** - High-level security overview
2. **[ADMIN_COMMUNICATION_PROTOCOL.md](./ADMIN_COMMUNICATION_PROTOCOL.md)** - Detailed admin API specification
3. **[DEBUG_GUIDE.md](./DEBUG_GUIDE.md)** - Testing, debugging, and troubleshooting

### Code Documentation
4. **[admin-com-port.js](./admin-panel/admin-com-port.js)** - Security implementation (450+ lines)
5. **[admin-panel-server.js](./admin-panel/admin-panel-server.js)** - Admin dashboard backend (380+ lines)
6. **[master-server-api.js](./master-server-api.js)** - Main API server (7300+ lines)

### Testing Documentation
7. **[debug-and-test-suite.js](./debug-and-test-suite.js)** - Service health checker
8. **[integration-test.js](./integration-test.js)** - End-to-end test suite

### Project Documentation
9. **[../docs/API.md](../docs/API.md)** - RESTful API endpoints
10. **[../docs/ARCHITECTURE.md](../docs/ARCHITECTURE.md)** - System architecture
11. **[../docs/DATABASE.md](../docs/DATABASE.md)** - Database schema
12. **[README.md](./README.md)** - Project readme

---

## Quick Reference Commands

```bash
# Start all services
npm run start:all

# Run debug suite
node debug-and-test-suite.js

# Run integration tests
node integration-test.js

# View admin actions
tail -f logs/admin-audit.log

# Check service status
curl http://192.168.1.7:3001/api/admin/monitor

# Check system stats
curl http://192.168.1.7:3001/api/admin/system

# Generate admin request signature
./scripts/generate-admin-request.sh <endpoint> <method>

# Backup database
mongodump -d freetime -o ./backups/freetime-backup

# Monitor logs
tail -f logs/api-server.log
```

---

## Support

For issues or questions:
1. Check [DEBUG_GUIDE.md](./DEBUG_GUIDE.md) troubleshooting section
2. Review [ADMIN_COMMUNICATION_PROTOCOL.md](./ADMIN_COMMUNICATION_PROTOCOL.md) for technical details
3. Run `node debug-and-test-suite.js` to identify service issues
4. Run `node integration-test.js` to validate communication
5. Review audit logs: `cat logs/admin-audit.log | jq '.'`
6. Check error logs: `tail -100 logs/error.log`

---

## Changelog

### v1.0.0 - Security Implementation (Current)
- ✅ Added AdminComPort security layer (HMAC-SHA256, rate limiting, audit logging)
- ✅ Protected all admin endpoints with authentication
- ✅ Integrated admin panel with security middleware
- ✅ Created comprehensive test suites
- ✅ Added detailed documentation (3 guides + source code comments)
- ✅ Implemented replay attack prevention (timestamp validation)
- ✅ Real-time service monitoring from admin dashboard

### v0.9.0 - UI Enhancement (Previous)
- ✅ Glassmorphism UI components (13 new components)
- ✅ Enhanced animation system
- ✅ New REST API routes (28 endpoints)
- ✅ WebSocket real-time events (15+ handlers)
- ✅ Database schema with optimized indexes

---

## License

[Specify your license here]

---

**Last Updated**: 2024-01-15
**Status**: ✅ Production Ready
**Security Level**: Enterprise-grade
**Test Coverage**: Comprehensive (10+ scenarios)

For the latest updates, visit the project repository.
