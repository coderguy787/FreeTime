# 🏗️ Master-Server & Peer Network Architecture

**Document Version:** 2.0  
**Last Updated:** January 13, 2026  
**Focus:** Master-Server Backend Architecture & Network Functions

---

## 📊 System Architecture

```
                    ┌─────────────────────────────────┐
                    │   Master-Server (Port 8081)     │
                    │   freetime.publicvm.com         │
                    └──────────┬──────────────────────┘
                               │
                ┌──────────────┼──────────────┐
                │              │              │
                ▼              ▼              ▼
            ┌────────┐   ┌──────────┐   ┌────────┐
            │  Admin │   │ WebSocket│   │  Peer  │
            │  API   │   │ Server   │   │ Network│
            │(8081)  │   │(8080)    │   │(9080)  │
            └────────┘   └──────────┘   └────────┘
                │              │              │
                └──────────────┼──────────────┘
                               │
                               ▼
                    ┌─────────────────────┐
                    │  MongoDB (27017)    │
                    │                     │
                    │ Collections:        │
                    │ - users             │
                    │ - peers             │
                    │ - logs              │
                    │ - messages          │
                    └─────────────────────┘

    Optional: Peer Network Coordination
                    
        Master-Server (Port 9080)
              ↕ P2P Protocol
        ┌─────────────────────┐
        │ Peer-1              │
        │ Peer-2              │
        │ Peer-N              │
        └─────────────────────┘
```

---

## 📂 Master-Server Folder Structure

```
master-server/
│
├── 📂 api/                                (REST API - Port 8081)
│   ├── master-server-api.js               (Main API server, 600+ lines)
│   ├── securechat-admin-api.js            (Legacy admin API)
│   ├── admin-server.js                    (Admin server utilities)
│   ├── api-proxy.js                       (API routing)
│   ├── terminal-api.js                    (CLI API)
│   └── simple-fix.js                      (Quick utilities)
│
├── 📂 admin-panel/                        (Web Admin Dashboard)
│   ├── admin-dashboard.html               (Main admin UI, 1000+ lines)
│   │   ├── Login form with JWT
│   │   ├── Dashboard tab (stats, online users)
│   │   ├── Account Management (user CRUD)
│   │   ├── Connection Logs (real-time viewer)
│   │   └── Peer Management (peer CRUD + test/disconnect)
│   └── debug-admin.html                   (Debug interface)
│
├── 📂 websocket/                          (Real-time Updates - Port 8080)
│   ├── securechat-websocket-server.js     (WebSocket server)
│   ├── android-websocket-server.js        (Android-specific WS)
│   └── android-api-server.js              (Android API bridge)
│
├── 📂 peer-network/                       (Peer Coordination - Port 9080)
│   ├── peer-master-server.js              (Peer management & routing)
│   ├── securechat-account-manager.js      (Account/peer sync)
│   ├── create-user.js                     (User creation utility)
│   └── debug-user-edit.js                 (User editing utility)
│
├── 📂 logs/                               (Event Logging)
│   ├── admin-events.log                   (Event log file)
│   ├── test-admin-fixes.js                (Test suite)
│   ├── test-admin-data.js                 (Test data generator)
│   └── test-admin-panel.js                (Admin panel tests)
│
├── 📂 config/                             (Configuration)
│   ├── .env                               (Environment variables)
│   ├── docker-compose.yml                 (Docker config)
│   ├── nginx.conf                         (Nginx reverse proxy)
│   ├── securechat-server.service          (Systemd service)
│   ├── start-admin-panel.sh               (Startup script)
│   ├── setup-terminal.sh                  (Terminal setup)
│   └── debug-console.sh                   (Debug utilities)
│
├── 📂 docs/                               (Documentation - THIS FOLDER)
│   ├── MASTER_SERVER_SETUP.md             (Deployment guide)
│   ├── MASTER_SERVER_ARCHITECTURE.md      (This file)
│   └── MASTER_SERVER_STRUCTURE.md         (Folder organization)
│
├── package.json                           (npm Dependencies)
└── package-lock.json                      (Dependency lock file)
```

---

## 🔌 Port Configuration

### Port 8081 - Admin API (Express.js)

**Purpose:** Master-Server REST API for admin functions and management  
**Service:** `master-server-api.js`  
**Authentication:** JWT Bearer Token  
**Endpoints:** 15+ REST APIs

**Key Endpoints:**
```
POST   /api/admin/login              - Admin authentication
GET    /api/admin/users              - List users
POST   /api/admin/users              - Create user
PUT    /api/admin/users/:id          - Update user
DELETE /api/admin/users/:id          - Delete user
GET    /api/admin/peers              - List peers
POST   /api/admin/peers              - Add peer
POST   /api/admin/peers/:id/test     - Test peer connectivity
DELETE /api/admin/peers/:id          - Remove peer
GET    /api/admin/logs               - Get logs
GET    /api/admin/stats              - System statistics
GET    /health                       - Health check
```

### Port 8080 - WebSocket Server

**Purpose:** Real-time bidirectional communication  
**Service:** `securechat-websocket-server.js`  
**Technology:** Socket.io or Native WebSocket  
**Auto-connect:** Clients establish connection on authentication

**Events Supported:**
```
user:login          - User authentication
user:logout         - Session termination
message:send        - Message delivery
message:receive     - Message reception
user:typing         - Typing indicator
user:online         - Online status update
connection:update   - Peer status updates
peer:connected      - Peer joins network
peer:disconnected   - Peer leaves network
```

### Port 9080 - Peer Network

**Purpose:** Peer-to-peer messaging and network coordination  
**Service:** `peer-master-server.js`  
**Protocol:** Custom P2P (TCP)  
**Role:** Master-Server coordinates all peer connections

**Peer Operations:**
```
- Peer discovery and registration
- Message routing between peers
- Peer connectivity testing
- NAT traversal handling
- Peer metrics (latency, uptime)
- Peer-to-peer synchronization
```

### Port 27017 - MongoDB

**Purpose:** NoSQL database for all persistent data  
**Protocol:** MongoDB Wire Protocol  
**Security:** Bind to localhost (127.0.0.1) only  
**Size:** Scalable based on data volume

---

## 🔑 Authentication & Security

### JWT Implementation

**Token Generation:**
```javascript
Header:    { "alg": "HS256", "typ": "JWT" }
Payload:   { "admin": true, "iat": 1673500000, "exp": 1673586400 }
Signature: HMACSHA256(base64(header) + "." + base64(payload), secret)
```

**Token Duration:** 24 hours  
**Algorithm:** HS256 (HMAC with SHA-256)  
**Storage:** localStorage on client-side

### Password Security

```javascript
// Bcrypt hashing with 10 rounds
// 2^10 = 1024 iterations
const hash = await bcrypt.hash(password, 10);
const isValid = await bcrypt.compare(plaintext, hash);
```

**Properties:**
- Salt included in hash
- Never stored as plaintext
- Minimum 6 characters (configurable)
- Unique per user

### Input Validation

```
Email:      RFC 5322 compliant
Username:   3-20 alphanumeric + underscore
publicTag:  @-prefixed, 2-20 characters
Password:   No restrictions (bcrypt handles)
Peer Name:  Unique, alphanumeric + hyphen
```

**Unique Constraints:**
- username (case-insensitive)
- email
- publicTag
- peer name

---

## 💾 MongoDB Collections

### Users Collection

```javascript
{
  id: "user-12345",                  // UUID (unique)
  username: "john_doe",              // Unique, 3-20 chars
  email: "john@example.com",         // Unique
  password: "$2a$10$...",            // bcrypt hash
  name: "John Doe",
  publicTag: "@john_doe",            // Unique, searchable
  role: "USER",                      // ADMIN, MODERATOR, USER, VERIFIED
  tags: ["verified", "friend"],
  status: "active",                  // active, suspended, deleted
  isOnline: false,
  lastSeen: "2026-01-13T10:30:00Z",
  createdAt: "2026-01-01T00:00:00Z",
  updatedAt: "2026-01-13T10:30:00Z"
}
```

**Indexes (7 total):**
- id (unique)
- username (unique)
- email (unique)
- publicTag (unique)
- role (role-based queries)
- isOnline (online user lists)
- createdAt (sorting)

### Peers Collection

```javascript
{
  id: "peer-001",                    // UUID (unique)
  name: "Peer-Singapore",            // Unique
  type: "PUBLIC_IP",                 // PUBLIC_IP, DOMAIN, LOCAL_IP
  address: "203.45.67.89",           // IP or domain
  port: 9080,
  apiKey: "$2a$10$...",              // bcrypt hash
  connected: true,
  lastConnected: "2026-01-13T10:30:00Z",
  latency: 45,                       // milliseconds
  region: "Singapore",               // Optional
  createdAt: "2026-01-10T00:00:00Z",
  updatedAt: "2026-01-13T10:30:00Z"
}
```

**Indexes (4 total):**
- id (unique)
- name (unique)
- connected (status filtering)
- lastConnected (connectivity checks)

### Logs Collection

```javascript
{
  id: "log-xyz",                     // UUID
  type: "LOGIN|LOGOUT|MESSAGE|ERROR|PEER_CONNECT",
  message: "User john_doe logged in",
  userId: "user-12345",              // Optional
  peerId: "peer-001",                // Optional
  metadata: {
    ip: "192.168.1.100",
    userAgent: "Android 13",
    duration: 3600
  },
  timestamp: "2026-01-13T10:30:00Z"
}
```

**Indexes (3 total):**
- timestamp (time-range queries)
- type (event filtering)
- userId (user history)

---

## 📡 API Endpoints Reference

### Admin Authentication

```
POST /api/admin/login
  Request:  { username: "admin", password: "..." }
  Response: { token: "eyJ...", adminId: "admin-001" }
  Status:   200 (Success), 401 (Invalid credentials)

POST /api/admin/verify
  Request:  { token: "eyJ..." }
  Response: { valid: true/false, username: "admin" }
  Status:   200 (Valid), 401 (Invalid)
```

### User Management

```
GET /api/admin/users
  Response: [ { id, username, email, role, isOnline, ... }, ... ]
  Header:   Authorization: Bearer <token>

POST /api/admin/users
  Request:  { username, email, password, name, role, ... }
  Response: { id, username, email, ... }
  Status:   201 (Created), 400 (Invalid), 409 (Duplicate)

GET /api/admin/users/:id
  Response: { id, username, email, role, ... }

PUT /api/admin/users/:id
  Request:  { username, email, name, role, ... }
  Response: { id, ... }

DELETE /api/admin/users/:id
  Response: { deleted: true }
```

### Peer Management

```
GET /api/admin/peers
  Response: [ { id, name, address, port, connected, latency, ... }, ... ]

POST /api/admin/peers
  Request:  { name, type, address, port, apiKey, ... }
  Response: { id, name, ... }
  Status:   201 (Created), 400 (Invalid), 409 (Duplicate name)

PUT /api/admin/peers/:id
  Request:  { name, address, port, ... }
  Response: { id, ... }

DELETE /api/admin/peers/:id
  Response: { deleted: true }

POST /api/admin/peers/:id/test
  Response: { status: "online|offline", latency: 45 }

POST /api/admin/peers/:id/disconnect
  Response: { disconnected: true }
```

### Connection Logs

```
GET /api/admin/logs?type=login&limit=50
  Response: [ { id, type, userId, message, timestamp, ... }, ... ]

GET /api/admin/logs?userId=user-123
  Response: [logs for specific user]

DELETE /api/admin/logs
  Response: { deleted: 1000 }
```

### System Statistics

```
GET /api/admin/stats
  Response: {
    totalUsers: 1234,
    onlineUsers: 567,
    usersByRole: { ADMIN: 2, MODERATOR: 5, USER: 1227, VERIFIED: 200 },
    connectedPeers: 3,
    totalMessages: 89456,
    databaseSize: "1.2GB",
    uptime: 345600
  }
```

### Health Check

```
GET /health
  Response: { status: "online", timestamp: "2026-01-13T..." }
```

---

## 🌐 Admin Panel Interface

### Dashboard Tab
- **Real-time Statistics**
  - Total users, online users
  - Users by role distribution
  - Connected peer count

- **Online Users List**
  - Username with public tag
  - Last online time
  - Role badge
  - Status indicator

### Account Management Tab
- **User List View**
  - Search by username/email
  - Filter by role
  - Sort by date/status
  - Pagination

- **User Operations**
  - Create new user (modal form)
  - View user details
  - Update role/name/status
  - Delete user with confirmation

### Connection Logs Tab
- **Real-time Log Viewer**
  - Auto-refresh every 5 seconds
  - Filter by event type
  - Search by user/date

- **Log Details**
  - Timestamp
  - Event type (login, logout, message, error, peer, etc.)
  - User/peer involved
  - IP address and device info

### Peer Management Tab
- **Peer List View**
  - Connected peers with status
  - IP/Domain address
  - Connection type
  - Latency (response time)
  - Last connection time

- **Peer Operations**
  - Add new peer (modal form)
  - Edit peer settings
  - Test connectivity
  - Disconnect peer

---

## 🔄 Data Flow Diagrams

### User Login Flow

```
Admin Panel                  Master-Server                  MongoDB
    │                            │                            │
    ├──POST /api/admin/login────>│                            │
    │  { username, password }    │                            │
    │                            ├──Query users──────────────>│
    │                            │<──User document           │
    │                            ├──Verify password hash      │
    │                            ├──Generate JWT token        │
    │                            │                            │
    │<───Token + JWT─────────────┤                            │
    │  Status: 200 OK            │                            │
    │                            │                            │
    ├──All requests with token──>│                            │
    │  Header: Authorization     │                            │
```

### Peer Message Routing

```
Android App          Master-Server           Peer Server
    │                     │                       │
    ├──Message (8081)────>│                       │
    │  via REST API       │                       │
    │                     ├──Route to peer───────>│
    │                     │  via Port 9080        │
    │                     │<──Acknowledgement     │
    │<──ACK (delivered)───┤                       │
    │                     │                       │
    │<──WebSocket Update──┤──Peer notification    │
```

### Admin Panel Real-time Updates

```
Admin Panel          Master-Server          Database
    │                     │                    │
    ├──WebSocket Conn────>│                    │
    │  (Port 8080)        │                    │
    │                     ├──Monitor changes    │
    │                     │<──Database updates  │
    │<──Real-time events──┤                    │
    │  (logs, stats)      │                    │
```

---

## 🔒 Security Features

### Authentication
✅ JWT-based token authentication  
✅ 24-hour token expiration  
✅ HMAC-SHA256 signing  
✅ Token stored in localStorage

### Password Security
✅ bcrypt hashing (10 rounds)  
✅ Salt included automatically  
✅ Never stored as plaintext  
✅ Comparison timing-safe

### Data Validation
✅ Email format validation  
✅ Username format enforcement  
✅ Public tag validation  
✅ Role-based access control

### Network Security
✅ CORS configuration  
✅ Helmet.js security headers (recommended)  
✅ Rate limiting ready (in .env)  
✅ SSL/TLS support via nginx

---

## 📈 Database Performance

### Query Optimization

```javascript
// Good: Uses index on isOnline
db.users.find({ isOnline: true }).sort({ lastSeen: -1 }).limit(10)

// Good: Uses index on type
db.logs.find({ type: "LOGIN" }).sort({ timestamp: -1 })

// Good: Uses compound index
db.peers.find({ connected: true }).sort({ lastConnected: -1 })
```

### Index Strategy

```
Index on frequently queried fields:
- Role lookups
- Online status checks
- Peer connectivity status
- Log timestamp ranges
- User unique constraints
```

---

## 🚀 Deployment Architecture

### Services & Dependencies

```
[Master-Server API] (Port 8081)
        ↓
[WebSocket Server] (Port 8080)
[Peer Network] (Port 9080)
        ↓
[MongoDB] (Port 27017)
```

**Startup Order:**
1. MongoDB (database must be ready first)
2. Master-Server API (main service)
3. WebSocket Server (depends on API)
4. Peer Network (depends on API)

### Resource Requirements

```
CPU:    1-2 cores minimum
RAM:    512MB-2GB (1GB recommended)
Disk:   10GB minimum (for logs/DB)
Network: 100Mbps recommended
```

---

## 📊 Monitoring Metrics

### Key Metrics to Track

```
CPU Usage:              Should stay <70%
Memory Usage:           Should stay <80%
Disk Space:             Alert if <10% free
DB Connections:         Should be <100
WebSocket Connections:  Track current count
API Response Time:      Should be <200ms
Error Rate:             Should be <1%
Peer Connectivity:      All peers online
```

### Health Check Endpoints

```bash
# API Health
GET /health

# WebSocket Health
GET ws://localhost:8080/health

# Peer Health
GET http://peer-ip:9080/health

# MongoDB Health
mongo --eval "db.adminCommand('ping')"
```

---

## 🔧 Maintenance Tasks

### Daily
- Review error logs
- Check disk usage
- Monitor memory leaks

### Weekly
- Archive old logs
- Review user metrics
- Test backup procedures
- Check peer connectivity

### Monthly
- Full database backup
- Security audit
- Performance analysis
- Dependency updates

---

**Status:** ✅ Master-Server Architecture Documented

