# 📂 Master-Server Folder Structure & Organization

**Document Version:** 2.0  
**Last Updated:** January 13, 2026  
**Focus:** Master-Server Internal Organization

---

## 📋 Table of Contents

1. [Root Structure](#root-structure)
2. [API Layer](#api-layer)
3. [Admin Panel](#admin-panel)
4. [WebSocket Layer](#websocket-layer)
5. [Peer Network](#peer-network)
6. [Logging & Testing](#logging--testing)
7. [Configuration](#configuration)
8. [Dependencies](#dependencies)

---

## 📁 Root Structure

```
master-server/
│
├── 📂 api/                     REST API endpoints (Port 8081)
├── 📂 admin-panel/             Web admin dashboard (HTML UI)
├── 📂 websocket/               Real-time updates (Port 8080)
├── 📂 peer-network/            Peer coordination (Port 9080)
├── 📂 logs/                    Event logging & testing
├── 📂 config/                  Configuration files
├── 📂 database/                Database utilities
├── 📂 logs-monitor/            Log monitoring tools
├── 📂 peer-manager/            Peer management utilities
├── 📂 utils/                   Helper utilities
├── 📂 docs/                    Documentation (THIS FOLDER)
├── 📄 package.json             npm dependencies
├── 📄 package-lock.json        Dependency lock file
└── 📄 peer/                    Peer module (optional)
```

---

## 🔷 API Layer (api/)

The REST API server handling all admin functions.

```
api/
├── master-server-api.js                (MAIN - 600+ lines)
│   ├── Purpose: Express.js REST API server
│   ├── Port: 8081
│   ├── Features:
│   │   ├── Admin login with JWT authentication
│   │   ├── User CRUD operations with validation
│   │   ├── Peer management (CRUD + test + disconnect)
│   │   ├── Connection logs retrieval and filtering
│   │   ├── System statistics endpoint
│   │   ├── Health check endpoint
│   │   ├── MongoDB connection and index initialization
│   │   ├── Event logging (database + file)
│   │   └── Error handling middleware
│   │
│   ├── Key Exports:
│   │   ├── startServer()
│   │   ├── setupRoutes()
│   │   ├── createIndexes()
│   │   └── setupEventLogging()
│   │
│   └── Dependencies:
│       ├── express (web framework)
│       ├── mongodb (database)
│       ├── bcryptjs (password hashing)
│       ├── jsonwebtoken (JWT)
│       ├── uuid (unique IDs)
│       └── cors (cross-origin)
│
├── securechat-admin-api.js             (Legacy admin API)
│   └── Alternative implementation for reference
│
├── admin-server.js                     (Admin server utilities)
│   └── Additional admin functions
│
├── api-proxy.js                        (API routing and proxy)
│   └── Request forwarding and load balancing
│
├── terminal-api.js                     (CLI API)
│   └── Terminal/command-line access
│
└── simple-fix.js                       (Quick utilities)
    └── Quick fix scripts and utilities
```

### Master-Server API Endpoints

**Authentication:**
```
POST   /api/admin/login          - Login with credentials
POST   /api/admin/verify         - Verify JWT token
```

**User Management:**
```
GET    /api/admin/users          - List all users
POST   /api/admin/users          - Create new user
GET    /api/admin/users/:id      - Get user details
PUT    /api/admin/users/:id      - Update user
DELETE /api/admin/users/:id      - Delete user
```

**Peer Management:**
```
GET    /api/admin/peers          - List all peers
POST   /api/admin/peers          - Add new peer
GET    /api/admin/peers/:id      - Get peer details
PUT    /api/admin/peers/:id      - Update peer
DELETE /api/admin/peers/:id      - Delete peer
POST   /api/admin/peers/:id/test - Test connectivity
POST   /api/admin/peers/:id/disconnect - Disconnect peer
```

**System:**
```
GET    /api/admin/logs           - Get logs (filterable)
GET    /api/admin/stats          - Get statistics
GET    /health                   - Health check
DELETE /api/admin/logs           - Clear logs
```

#### Rooms (chat "Channels" are the legacy name)

`/api/rooms/*` routes are additive aliases of the legacy `/api/channels/*` routes. Both path sets call the same handlers; the legacy routes, response keys and socket events are preserved.

```
POST   /api/rooms                                  (alias: POST   /api/channels)
GET    /api/rooms                                  (alias: GET    /api/channels)
GET    /api/rooms/featured                          (alias: GET    /api/channels/featured)
POST   /api/rooms/:roomId/subscribe                 (alias: POST   /api/channels/:channelId/subscribe)
POST   /api/rooms/:roomId/unsubscribe               (alias: POST   /api/channels/:channelId/unsubscribe)
GET    /api/rooms/:roomId/permissions/message       (alias: GET    /api/channels/:channelId/permissions/message)
POST   /api/rooms/:roomId/messages                  (alias: POST   /api/channels/:channelId/messages)
GET    /api/rooms/:roomId/messages                  (alias: GET    /api/channels/:channelId/messages)
GET    /api/rooms/:roomId/members                   (alias: GET    /api/channels/:channelId/members)
POST   /api/rooms/:roomId/members/:memberId/promote (alias: POST   /api/channels/:channelId/members/:memberId/promote)
POST   /api/rooms/:roomId/members/:memberId/demote  (alias: POST   /api/channels/:channelId/members/:memberId/demote)
DELETE /api/rooms/:roomId/messages/:messageId       (alias: DELETE /api/channels/:channelId/messages/:messageId)
GET    /api/rooms/:roomId                           (alias: GET    /api/channels/:channelId)
```

Handlers accept `roomId` or `channelId` (body/params) and `roomName` or `channelName`. Responses include both `roomId`/`channelId`, `roomName`/`channelName` and `rooms`/`channels`. The physical MongoDB collection remains `channels` (constant `ROOM_COLLECTION`) and stored field names such as `channelId` are unchanged. Socket events are emitted twice: legacy `channel.*` and new `room.*` (see `websocket/broadcast-utils.js`).

---

## 🌐 Admin Panel (admin-panel/)

The web-based admin dashboard interface.

```
admin-panel/
├── admin-dashboard.html                (MAIN - 1000+ lines)
│   ├── Purpose: Complete admin interface
│   ├── Browser: Chrome, Firefox, Safari, Edge
│   ├── Port: Served by API on 8081
│   │
│   ├── Features:
│   │   ├── Login Form
│   │   │   ├── Username/password input
│   │   │   ├── JWT token generation
│   │   │   ├── Token persistence (localStorage)
│   │   │   └── Session management
│   │   │
│   │   ├── Dashboard Tab
│   │   │   ├── Real-time statistics
│   │   │   ├── Total/online users
│   │   │   ├── Users by role
│   │   │   ├── Connected peers count
│   │   │   ├── Server uptime
│   │   │   └── Last statistics refresh time
│   │   │
│   │   ├── Account Management Tab
│   │   │   ├── User list view
│   │   │   ├── Search/filter functionality
│   │   │   ├── Create user modal
│   │   │   ├── Edit user modal
│   │   │   ├── Delete user confirmation
│   │   │   ├── Role selection
│   │   │   ├── Tags management
│   │   │   └── Status indicators
│   │   │
│   │   ├── Connection Logs Tab
│   │   │   ├── Real-time log viewer
│   │   │   ├── Auto-refresh (5 seconds)
│   │   │   ├── Filter by event type
│   │   │   ├── Search functionality
│   │   │   ├── Timestamp display
│   │   │   ├── Event type indicators
│   │   │   └── Clear logs option
│   │   │
│   │   └── Peer Management Tab
│   │       ├── Peer list view
│   │       ├── Peer status indicators
│   │       ├── Latency display
│   │       ├── Add peer modal
│   │       ├── Edit peer modal
│   │       ├── Test connectivity button
│   │       ├── Disconnect button
│   │       ├── Connection type selection
│   │       └── Peer details view
│   │
│   ├── UI Components:
│   │   ├── Modal forms for CRUD
│   │   ├── Status badges (role, online)
│   │   ├── Loading indicators
│   │   ├── Success/error messages
│   │   ├── Responsive design
│   │   └── Professional styling
│   │
│   ├── JavaScript Integration:
│   │   ├── API endpoint calls
│   │   ├── JWT token management
│   │   ├── Real-time updates
│   │   ├── Form validation
│   │   ├── Error handling
│   │   └── Local data caching
│   │
│   └── Storage:
│       ├── localStorage: JWT token
│       └── Session: Temporary data
│
└── debug-admin.html                    (Debug interface)
    └── Testing and debugging utilities
```

### Admin Panel Architecture

```
┌─────────────────────────────────┐
│   Admin Dashboard UI            │
│  (HTML5 + CSS3 + JavaScript)    │
└──────────────┬──────────────────┘
               │
      Tabs: ─┬─┬─┬─┐
             │ │ │ │
             ▼ ▼ ▼ ▼
        ┌─────────────────────┐
        │  API Integration    │
        │  (master-server-api)│
        └─────────────────────┘
               │
      ┌────────┼────────┐
      ▼        ▼        ▼
    Users   Peers    Logs    Stats
      │        │       │       │
      └────────┼───────┼───────┘
               │
        ┌──────▼───────┐
        │  MongoDB     │
        │  Database    │
        └──────────────┘
```

---

## 📡 WebSocket Layer (websocket/)

Real-time communication between server and clients.

```
websocket/
├── securechat-websocket-server.js      (Main WebSocket server)
│   ├── Purpose: Real-time messaging and updates
│   ├── Port: 8080
│   ├── Protocol: WebSocket (ws://)
│   ├── Technology: Socket.io or Native WS
│   │
│   ├── Features:
│   │   ├── Client authentication
│   │   ├── Message broadcasting
│   │   ├── Presence tracking
│   │   ├── Event emission/listening
│   │   ├── Room management (legacy name: Channels)
│   │   ├── Error handling
│   │   └── Reconnection logic
│   │
│   └── Supported Events:
│       ├── user:login
│       ├── user:logout
│       ├── message:send
│       ├── message:receive
│       ├── user:typing
│       ├── user:online
│       ├── connection:update
│       └── peer:status
│
├── android-websocket-server.js         (Android-specific WS)
│   ├── Purpose: Android app optimizations
│   ├── Features: Compression, battery optimization
│   └── Compatibility: Android protocols
│
└── android-api-server.js               (Android API bridge)
    ├── Purpose: REST-to-WebSocket conversion
    ├── Features: Protocol translation
    └── Compatibility: Legacy Android versions
```

---

## 🔗 Peer Network (peer-network/)

Peer-to-peer networking and coordination.

```
peer-network/
├── peer-master-server.js               (Peer coordinator)
│   ├── Purpose: Manage peer connections and routing
│   ├── Port: 9080
│   ├── Protocol: Custom P2P (TCP)
│   │
│   ├── Features:
│   │   ├── Peer registration and discovery
│   │   ├── Message routing between peers
│   │   ├── Peer health monitoring
│   │   ├── Latency measurement
│   │   ├── Connectivity testing
│   │   ├── NAT traversal handling
│   │   ├── Peer synchronization
│   │   └── Automatic reconnection
│   │
│   └── Operations:
│       ├── Register new peer
│       ├── Update peer status
│       ├── Route messages to peers
│       ├── Test peer connectivity
│       ├── Measure latency
│       └── Handle peer failures
│
├── securechat-account-manager.js       (Account/peer sync)
│   ├── Purpose: Keep accounts synchronized
│   ├── Features:
│   │   ├── User data replication
│   │   ├── Role synchronization
│   │   ├── Message history sync
│   │   └── Conflict resolution
│   └── Operations:
│       ├── Sync user creation
│       ├── Sync user updates
│       ├── Replicate messages
│       └── Handle disconnections
│
├── create-user.js                      (User creation utility)
│   ├── Purpose: CLI tool for user creation
│   ├── Usage: node peer-network/create-user.js
│   ├── Features:
│   │   ├── Interactive user input
│   │   ├── Input validation
│   │   ├── Password hashing
│   │   ├── Database insertion
│   │   └── Confirmation feedback
│   │
│   └── Created Fields:
│       ├── id (UUID)
│       ├── username (unique)
│       ├── email (unique)
│       ├── password (bcrypt hash)
│       ├── name, publicTag, role
│       └── Timestamps
│
└── debug-user-edit.js                  (User editing utility)
    ├── Purpose: CLI tool for user modifications
    ├── Usage: node peer-network/debug-user-edit.js
    ├── Features:
    │   ├── Find user by username
    │   ├── Edit role, status, tags
    │   ├── Update fields
    │   └── Database save
    │
    └── Editable Fields:
        ├── role (ADMIN, MODERATOR, USER, VERIFIED)
        ├── status (active, suspended, deleted)
        ├── tags (array of tags)
        └── name
```

---

## 📊 Logging & Testing (logs/)

Event logging and automated testing.

```
logs/
├── admin-events.log                    (Event log file)
│   ├── Format: [TIMESTAMP] [TYPE] message
│   ├── Created at runtime
│   ├── Examples:
│   │   [2026-01-13 10:30:00] [LOGIN] User admin logged in
│   │   [2026-01-13 10:35:00] [MESSAGE] john_doe → jane_doe
│   │   [2026-01-13 10:40:00] [PEER_CONNECT] Peer-Singapore online
│   │   [2026-01-13 10:45:00] [ERROR] Connection timeout
│   │
│   ├── Log Types:
│   │   ├── LOGIN: User authentication
│   │   ├── LOGOUT: Session termination
│   │   ├── MESSAGE: Message delivery
│   │   ├── USER_CREATED: New account
│   │   ├── USER_DELETED: Account removal
│   │   ├── PEER_CONNECT: Peer joins
│   │   ├── PEER_DISCONNECT: Peer leaves
│   │   ├── ERROR: System errors
│   │   └── [custom types]
│   │
│   ├── Rotation: Daily (configurable)
│   └── Retention: 30 days (configurable)
│
├── test-admin-fixes.js                 (Test suite - 10 tests)
│   ├── Purpose: Validate admin API functionality
│   ├── Usage: node logs/test-admin-fixes.js
│   │
│   ├── Tests:
│   │   ├── Admin login with valid credentials
│   │   ├── Admin login with invalid credentials
│   │   ├── User CRUD operations
│   │   ├── Password hashing verification
│   │   ├── MongoDB indexes validation
│   │   ├── Duplicate prevention
│   │   ├── Input validation
│   │   ├── Token validation
│   │   ├── Peer management
│   │   └── Error handling
│   │
│   └── Output: Test results with pass/fail status
│
├── test-admin-data.js                  (Test data generator)
│   ├── Purpose: Create sample test data
│   ├── Usage: node logs/test-admin-data.js
│   │
│   ├── Generated Data:
│   │   ├── 10+ test users with various roles
│   │   ├── 5+ test peers
│   │   ├── Sample messages
│   │   ├── Test relationships
│   │   └── Various timestamps
│   │
│   └── Use Cases:
│       ├── Development and testing
│       ├── Load testing
│       ├── Feature demonstration
│       └── Performance benchmarking
│
└── test-admin-panel.js                 (Admin panel tests)
    ├── Purpose: Verify admin panel integration
    ├── Usage: node logs/test-admin-panel.js
    │
    ├── Tests:
    │   ├── API endpoint accessibility
    │   ├── WebSocket connections
    │   ├── Database query performance
    │   ├── CRUD operation success
    │   ├── Error handling
    │   ├── Authentication flow
    │   └── Real-time updates
    │
    └── Output: Integration test results
```

---

## ⚙️ Configuration (config/)

Server configuration and deployment files.

```
config/
├── .env                                (Environment variables)
│   ├── Database:
│   │   └── MONGODB_URI=mongodb://localhost:27017/securechat
│   │
│   ├── Server Ports:
│   │   ├── API_PORT=8081
│   │   ├── WEBSOCKET_PORT=8080
│   │   └── PEER_PORT=9080
│   │
│   ├── JWT Configuration:
│   │   ├── JWT_SECRET=your-secret-key
│   │   └── JWT_EXPIRATION=24h
│   │
│   ├── Admin Credentials:
│   │   ├── ADMIN_USERNAME=admin
│   │   └── ADMIN_PASSWORD=SecurePass123!
│   │
│   ├── Logging:
│   │   ├── LOG_LEVEL=info
│   │   ├── LOG_DIR=./logs
│   │   ├── LOG_ROTATION=daily
│   │   └── LOG_RETENTION=30d
│   │
│   ├── Security:
│   │   ├── BCRYPT_ROUNDS=10
│   │   ├── CORS_ENABLED=true
│   │   └── RATE_LIMIT=100
│   │
│   ├── Features:
│   │   ├── DEBUG_MODE=false
│   │   ├── BACKUP_ENABLED=true
│   │   └── SSL_ENABLED=false
│   │
│   └── Optional:
│       ├── EMAIL_* (SMTP config)
│       └── SSL_* (certificate paths)
│
├── docker-compose.yml                  (Docker orchestration)
│   ├── Purpose: Container-based deployment
│   ├── Services: Node.js, MongoDB, Nginx
│   ├── Networks: Private network for services
│   └── Volumes: Data persistence
│
├── nginx.conf                          (Nginx reverse proxy)
│   ├── Purpose: Front-end proxy server
│   ├── Features:
│   │   ├── SSL/TLS termination
│   │   ├── Load balancing
│   │   ├── Caching
│   │   ├── Compression
│   │   ├── Request routing
│   │   └── Security headers
│   │
│   └── Upstreams:
│       ├── api (localhost:8081)
│       ├── websocket (localhost:8080)
│       └── peer (localhost:9080)
│
├── securechat-server.service           (Systemd service file)
│   ├── Purpose: Systemd service unit
│   ├── Features:
│   │   ├── Auto-start on boot
│   │   ├── Auto-restart on failure
│   │   ├── Service management
│   │   └── Dependency handling
│   │
│   ├── Settings:
│   │   ├── User: ubuntu
│   │   ├── WorkingDirectory: /home/ubuntu/FreeTime/master-server
│   │   ├── ExecStart: node api/master-server-api.js
│   │   ├── Restart: on-failure
│   │   └── RestartSec: 10 seconds
│   │
│   └── Usage:
│       ├── sudo systemctl start master-server-api
│       ├── sudo systemctl status master-server-api
│       └── sudo systemctl enable master-server-api
│
├── start-admin-panel.sh                (Startup script)
│   └── Launches admin panel server
│
├── setup-terminal.sh                   (Terminal setup)
│   └── Configures shell environment
│
├── debug-console.sh                    (Debug utilities)
│   └── Development and debugging tools
│
└── [other .sh scripts]                 (Additional utilities)
    └── Various setup and management scripts
```

---

## 📦 Dependencies (package.json)

```json
{
  "name": "master-server",
  "version": "2.0.0",
  "description": "FreeTime Master-Server with Admin Panel",
  
  "main": "api/master-server-api.js",
  
  "scripts": {
    "start": "node api/master-server-api.js",
    "dev": "nodemon api/master-server-api.js",
    "test": "jest",
    "admin": "open http://localhost:8081",
    "ws": "node websocket/securechat-websocket-server.js",
    "peer": "node peer-network/peer-master-server.js",
    "logs": "tail -f logs/admin-events.log"
  },
  
  "dependencies": {
    "express": "^4.18.2",           // Web framework
    "cors": "^2.8.5",               // CORS middleware
    "dotenv": "^16.0.3",            // Environment variables
    "mongodb": "^5.1.0",            // Database driver
    "bcryptjs": "^2.4.3",           // Password hashing
    "jsonwebtoken": "^9.0.0",       // JWT authentication
    "uuid": "^9.0.0",               // Unique IDs
    "socket.io": "^4.5.4",          // WebSocket library
    "ws": "^8.12.0",                // WebSocket (alternative)
    "axios": "^1.3.2",              // HTTP client
    "helmet": "^7.0.0",             // Security headers
    "compression": "^1.7.4",        // Gzip compression
    "body-parser": "^1.20.2",       // Request parsing
    "morgan": "^1.10.0",            // HTTP logging
    "express-rate-limit": "^6.7.0"  // Rate limiting
  },
  
  "devDependencies": {
    "nodemon": "^2.0.20",           // Auto-restart
    "jest": "^29.5.0"               // Testing framework
  },
  
  "engines": {
    "node": ">=14.0.0",
    "npm": ">=6.0.0"
  }
}
```

---

## 🗂️ Additional Directories

### database/
```
database/
└── MongoDB utilities and backup scripts
```

### logs-monitor/
```
logs-monitor/
└── Log monitoring and analysis tools
```

### peer-manager/
```
peer-manager/
└── Peer management utilities
```

### utils/
```
utils/
└── Helper functions and utilities
```

---

## 📊 File Statistics

| Component | Files | Lines | Purpose |
|-----------|-------|-------|---------|
| **API** | 6 | 600+ | REST endpoints |
| **Admin Panel** | 2 | 1000+ | Web dashboard |
| **WebSocket** | 3 | 500+ | Real-time updates |
| **Peer Network** | 4 | 400+ | P2P coordination |
| **Logs** | 4 | 300+ | Event logging |
| **Config** | 8 | 200+ | Configuration |
| **Total** | 27+ | 3000+ | Complete system |

---

## ✅ Verification Checklist

- [ ] All 10 subdirectories exist
- [ ] master-server-api.js in api/
- [ ] admin-dashboard.html in admin-panel/
- [ ] WebSocket files in websocket/
- [ ] Peer files in peer-network/
- [ ] Test files in logs/
- [ ] .env in config/
- [ ] package.json in master-server root
- [ ] docs/ folder with 3 markdown files
- [ ] All services configured and running

---

**Status:** ✅ Master-Server Structure Organized

