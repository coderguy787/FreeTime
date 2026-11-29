# FreeTime Admin-Server Communication Protocol

## Overview

The AdminComPort system provides secure, authenticated communication between the admin panel and the master server. It implements:

- **HMAC-SHA256 Request Signing** - Ensures request integrity and authenticity
- **Timestamp Validation** - Prevents replay attacks (5-minute window)
- **Admin Token Authentication** - Verifies admin permissions
- **Rate Limiting** - Prevents abuse (100 requests per 60 seconds per admin)
- **Comprehensive Audit Logging** - Tracks all admin actions to disk

---

## Architecture

### Request Flow

```
┌─────────────────────────────────────────────────────────────────┐
│ Admin Panel / Dashboard                                         │
│ (Browser or automated tool)                                     │
└──────────────────────┬──────────────────────────────────────────┘
                       │
                       │ 1. Create request with admin ID & token
                       │ 2. Generate timestamp
                       │ 3. Create HMAC signature
                       │ 4. Add to request headers
                       ▼
┌─────────────────────────────────────────────────────────────────┐
│ HTTP Request                                                    │
│ Headers:                                                        │
│   X-Admin-ID: admin-123                                        │
│   X-Admin-Token: secure-token-abc...                           │
│   X-Timestamp: 1234567890                                      │
│   X-Signature: hmac-sha256-hex-string                          │
└──────────────────────┬──────────────────────────────────────────┘
                       │
                       │ Sent to /api/admin/* endpoints
                       ▼
┌─────────────────────────────────────────────────────────────────┐
│ Master Server (AdminComPort Middleware)                         │
│                                                                 │
│ Step 1: Extract headers                                        │
│ Step 2: Verify timestamp (within 5-min window)                 │
│ Step 3: Recreate HMAC signature from request data              │
│ Step 4: Compare signatures (constant-time)                     │
│ Step 5: Check admin token                                      │
│ Step 6: Verify rate limit (100 req/60s)                        │
│ Step 7: Log admin action to audit file                         │
│ Step 8: Allow/deny request                                     │
└──────────────────────┬──────────────────────────────────────────┘
                       │
                       ▼
┌─────────────────────────────────────────────────────────────────┐
│ Response                                                        │
│ 200 OK    - Request authenticated and processed                │
│ 401 Unauth - Invalid signature or token                         │
│ 410 Gone  - Timestamp expired (>5 min old)                     │
│ 429 Limit - Rate limit exceeded                                │
└─────────────────────────────────────────────────────────────────┘
```

---

## Message Format

### Signature Calculation

The signature is calculated using HMAC-SHA256 with the following message format:

```
MESSAGE = ENDPOINT|METHOD|TIMESTAMP

Examples:
/api/admin/monitor|GET|1234567890
/api/admin/users|POST|1234567890
/api/admin/system|GET|1234567890
```

### Signature Generation

```javascript
const crypto = require('crypto');

function generateSignature(endpoint, method, timestamp, secret) {
    const message = `${endpoint}|${method}|${timestamp}`;
    return crypto
        .createHmac('sha256', secret)
        .update(message)
        .digest('hex');  // 64-character hex string
}
```

### Request Headers

```
X-Admin-ID: unique-admin-identifier
    → Identifies which admin is making the request
    → Used for rate limiting and audit logging
    → Format: string, can be UUID or email

X-Admin-Token: admin-authentication-token
    → Static token assigned to admin account
    → Must match server configuration
    → Sent with every request
    → Example: abc123def456...xyz789

X-Timestamp: 1234567890
    → Unix timestamp (seconds since epoch)
    → Must be within ±5 minutes of server time
    → Prevents replay attacks
    → Format: decimal as string
    → Generate: Math.floor(Date.now() / 1000)

X-Signature: abcd1234...wxyz9999
    → HMAC-SHA256 hex digest
    → Calculated from: endpoint|method|timestamp + secret
    → Must be exactly 64 characters
    → Used to verify request integrity
```

---

## Implementation

### On Client Side (Admin Panel)

#### Node.js Example

```javascript
const crypto = require('crypto');
const http = require('http');
const AdminComPort = require('./admin-com-port');

class AdminClient {
    constructor(adminId, adminToken, adminSecret) {
        this.adminId = adminId;
        this.adminToken = adminToken;
        this.adminSecret = adminSecret;
    }

    // Create signed request
    createSignedRequest(method, endpoint, body = null) {
        const timestamp = Math.floor(Date.now() / 1000);
        const message = `${endpoint}|${method}|${timestamp}`;
        
        const signature = crypto
            .createHmac('sha256', this.adminSecret)
            .update(message)
            .digest('hex');

        return {
            method,
            endpoint,
            timestamp,
            signature,
            headers: {
                'Content-Type': 'application/json',
                'X-Admin-ID': this.adminId,
                'X-Admin-Token': this.adminToken,
                'X-Timestamp': timestamp.toString(),
                'X-Signature': signature
            },
            body
        };
    }

    // Make authenticated request
    async makeRequest(method, endpoint, body = null) {
        const request = this.createSignedRequest(method, endpoint, body);
        
        return new Promise((resolve, reject) => {
            const options = {
                hostname: 'localhost',
                port: 80,
                path: request.endpoint,
                method: request.method,
                headers: request.headers
            };

            const req = http.request(options, (res) => {
                let data = '';
                res.on('data', chunk => data += chunk);
                res.on('end', () => {
                    resolve({
                        statusCode: res.statusCode,
                        data: JSON.parse(data)
                    });
                });
            });

            req.on('error', reject);
            
            if (request.body) {
                req.write(JSON.stringify(request.body));
            }
            req.end();
        });
    }
}

// Usage
const client = new AdminClient(
    'admin-001',
    'admin-token-change-me',
    'change-this-in-production'
);

// Make authenticated request
const result = await client.makeRequest('GET', '/api/admin/monitor');
console.log(result.statusCode, result.data);
```

#### cURL Example

```bash
#!/bin/bash

ADMIN_ID="admin-001"
ADMIN_TOKEN="admin-token-change-me"
ADMIN_SECRET="change-this-in-production"

ENDPOINT="/api/admin/monitor"
METHOD="GET"
TIMESTAMP=$(date +%s)

# Create message
MESSAGE="${ENDPOINT}|${METHOD}|${TIMESTAMP}"

# Create HMAC-SHA256 signature
SIGNATURE=$(echo -n "$MESSAGE" | openssl dgst -sha256 -hmac "$ADMIN_SECRET" -hex | cut -d' ' -f2)

# Make request with headers
curl -X $METHOD "http://localhost${ENDPOINT}" \
    -H "Content-Type: application/json" \
    -H "X-Admin-ID: ${ADMIN_ID}" \
    -H "X-Admin-Token: ${ADMIN_TOKEN}" \
    -H "X-Timestamp: ${TIMESTAMP}" \
    -H "X-Signature: ${SIGNATURE}" \
    -v

# Expected output (200 OK with monitoring data)
```

#### Python Example

```python
import requests
import hmac
import hashlib
import json
import time

class AdminClient:
    def __init__(self, admin_id, admin_token, admin_secret):
        self.admin_id = admin_id
        self.admin_token = admin_token
        self.admin_secret = admin_secret
        self.base_url = 'http://localhost'

    def create_signature(self, endpoint, method, timestamp):
        """Create HMAC-SHA256 signature"""
        message = f"{endpoint}|{method}|{timestamp}"
        signature = hmac.new(
            self.admin_secret.encode(),
            message.encode(),
            hashlib.sha256
        ).hexdigest()
        return signature

    def make_request(self, method, endpoint, data=None):
        """Make authenticated admin request"""
        timestamp = int(time.time())
        signature = self.create_signature(endpoint, method, timestamp)

        headers = {
            'Content-Type': 'application/json',
            'X-Admin-ID': self.admin_id,
            'X-Admin-Token': self.admin_token,
            'X-Timestamp': str(timestamp),
            'X-Signature': signature
        }

        url = f"{self.base_url}{endpoint}"
        
        if method.upper() == 'GET':
            response = requests.get(url, headers=headers)
        elif method.upper() == 'POST':
            response = requests.post(url, headers=headers, json=data)
        else:
            raise ValueError(f"Unsupported method: {method}")

        return response.status_code, response.json()

# Usage
client = AdminClient(
    admin_id='admin-001',
    admin_token='admin-token-change-me',
    admin_secret='change-this-in-production'
)

status_code, response = client.make_request('GET', '/api/admin/monitor')
print(f"Status: {status_code}")
print(f"Response: {json.dumps(response, indent=2)}")
```

### On Server Side (Master Server)

#### Express Middleware Integration

```javascript
const express = require('express');
const AdminComPort = require('./admin-com-port');

const app = express();

// Initialize AdminComPort
const adminComPort = new AdminComPort({
    secret: process.env.ADMIN_SECRET || 'change-this-in-production',
    adminToken: process.env.ADMIN_TOKEN || 'admin-token-change-me',
    timestampWindow: 5 * 60 * 1000,  // 5 minutes
    rateLimit: { max: 100, window: 60000 },  // 100 req/60s
    auditLogPath: './logs/admin-audit.log'
});

// Apply middleware to all admin endpoints
app.use('/api/admin', adminComPort.middleware());

// Protected endpoint example
app.get('/api/admin/monitor', (req, res) => {
    // Request is already validated by middleware
    // req.adminId contains the authenticated admin ID
    
    const result = {
        adminId: req.adminId,
        timestamp: new Date().toISOString(),
        services: getServiceStatus(),
        system: getSystemStats()
    };

    res.json(result);
});

app.post('/api/admin/users/:id/ban', (req, res) => {
    // Admin action is automatically logged
    const userId = req.params.id;
    
    // Ban user logic...
    
    res.json({ success: true, message: `User ${userId} banned` });
});

// Error handling
app.use((err, req, res, next) => {
    if (err.message.includes('signature')) {
        return res.status(401).json({ error: 'Invalid signature' });
    }
    if (err.message.includes('timestamp')) {
        return res.status(410).json({ error: 'Request expired' });
    }
    if (err.message.includes('rate limit')) {
        return res.status(429).json({ error: 'Too many requests' });
    }
    
    res.status(500).json({ error: 'Server error' });
});

app.listen(80);
```

---

## Endpoints

### Protected Admin Endpoints

All endpoints under `/api/admin/*` require:
1. Valid X-Admin-Token header
2. Valid X-Signature header (HMAC-SHA256)
3. Valid X-Timestamp header (within 5-minute window)
4. Not exceed rate limit (100 requests/60 seconds)

#### GET /api/admin/monitor
**Monitor all services**

Response:
```json
{
    "timestamp": "2024-01-15T10:30:00Z",
    "services": {
        "api": { "online": true, "responseTime": 10 },
        "websocket": { "online": true, "responseTime": 5 },
        "peer": { "online": true, "responseTime": 8 },
        "mongodb": { "online": true, "responseTime": 2 }
    },
    "system": {
        "uptime": 86400,
        "cpus": 4,
        "totalMemory": 16000000000,
        "freeMemory": 8000000000
    }
}
```

#### GET /api/admin/system
**Get system statistics**

Response:
```json
{
    "uptime": 86400,
    "nodeVersion": "v18.12.0",
    "platform": "linux",
    "arch": "x64",
    "cpus": 4,
    "totalMemory": 16000000000,
    "freeMemory": 8000000000,
    "usedMemory": 8000000000,
    "memoryPercent": "50.00",
    "timestamp": "2024-01-15T10:30:00Z"
}
```

#### GET /api/admin/config
**Get server configuration**

Response:
```json
{
    "ports": {
        "api": 80,
        "adminPanel": 3001,
        "websocket": 8080,
        "peer": 9080,
        "mongodb": 27017
    },
    "addresses": {
        "api": "http://localhost:80",
        "websocket": "ws://localhost:8080",
        "peer": "ws://localhost:9080",
        "mongodb": "mongodb://localhost:27017",
        "adminPanel": "http://192.168.1.7:3001"
    },
    "domain": "localhost",
    "environment": "development",
    "timestamp": "2024-01-15T10:30:00Z"
}
```

#### GET /api/admin/audit-logs
**Get audit log statistics**

Response:
```json
{
    "totalActions": 1250,
    "actionsBy": {
        "admin-001": 450,
        "admin-002": 300,
        "admin-003": 500
    },
    "recentActions": [
        {
            "adminId": "admin-001",
            "action": "monitor_all_services",
            "endpoint": "/api/admin/monitor",
            "timestamp": "2024-01-15T10:30:00Z",
            "ip": "192.168.1.100"
        }
    ],
    "statistics": {
        "failedAttempts": 5,
        "rateLimitViolations": 0,
        "signatureErrors": 3
    }
}
```

---

## Error Responses

### 200 OK - Success
Request authenticated and processed successfully.

```json
{
    "success": true,
    "data": { /* endpoint-specific data */ }
}
```

### 400 Bad Request
Missing required headers.

```json
{
    "error": "Bad request",
    "missing": ["X-Admin-ID", "X-Signature"]
}
```

### 401 Unauthorized
Invalid signature or token.

```json
{
    "error": "Unauthorized",
    "reason": "Invalid signature or admin token"
}
```

### 410 Gone
Timestamp expired (older than 5 minutes).

```json
{
    "error": "Request expired",
    "reason": "Timestamp outside valid window (5 minutes)"
}
```

### 429 Too Many Requests
Rate limit exceeded.

```json
{
    "error": "Rate limit exceeded",
    "retryAfter": 30
}
```

### 500 Internal Server Error
Server error processing request.

```json
{
    "error": "Internal server error",
    "message": "Database connection failed"
}
```

---

## Security Considerations

### 1. Secret Management

**❌ WRONG:**
```javascript
const secret = "my-secret";  // Hardcoded!
```

**✅ CORRECT:**
```javascript
const secret = process.env.ADMIN_SECRET;  // From environment
const token = process.env.ADMIN_TOKEN;    // From environment
```

### 2. Timestamp Validation

The 5-minute window prevents:
- **Replay Attacks**: Old signed requests cannot be reused
- **Clock Skew**: Allows minor time differences between systems
- **Expiration**: Old compromised signatures are automatically invalid

```javascript
// Timestamp within 5 minutes is valid
const currentTime = Math.floor(Date.now() / 1000);
const isValid = Math.abs(currentTime - requestTimestamp) <= 300;
```

### 3. Constant-Time Comparison

Prevents timing attacks on signature verification:

```javascript
// ❌ WRONG: Stops at first mismatch (timing leak)
if (signature === calculatedSignature) { ... }

// ✅ CORRECT: Always compares all bytes
const crypto = require('crypto');
const isValid = crypto.timingSafeEqual(
    Buffer.from(signature),
    Buffer.from(calculatedSignature)
);
```

### 4. Rate Limiting Per Admin

Prevents DoS attacks:

```javascript
// Current configuration
{
    max: 100,           // requests
    window: 60000       // milliseconds = 60 seconds
}

// Allows 100 requests per admin per 60-second window
```

### 5. Audit Logging

All admin actions are logged to disk:

```json
{
    "timestamp": "2024-01-15T10:30:00Z",
    "adminId": "admin-001",
    "action": "monitor_all_services",
    "endpoint": "/api/admin/monitor",
    "statusCode": 200,
    "ip": "192.168.1.100",
    "userAgent": "curl/7.68.0"
}
```

---

## Testing

### Unit Tests

```javascript
// test/admin-com-port.test.js
const AdminComPort = require('../admin-com-port');
const crypto = require('crypto');

describe('AdminComPort', () => {
    let adminCom;

    before(() => {
        adminCom = new AdminComPort({
            secret: 'test-secret',
            adminToken: 'test-token'
        });
    });

    it('creates valid signatures', () => {
        const timestamp = Math.floor(Date.now() / 1000);
        const message = `/api/admin/system|GET|${timestamp}`;
        
        const signature = crypto
            .createHmac('sha256', 'test-secret')
            .update(message)
            .digest('hex');

        expect(signature).to.have.lengthOf(64);
        expect(signature).to.match(/^[0-9a-f]+$/);
    });

    it('rejects old timestamps', () => {
        const oldTimestamp = Math.floor(Date.now() / 1000) - 600;  // 10 min ago
        const isValid = adminCom._isTimestampValid(oldTimestamp);
        
        expect(isValid).to.be.false;
    });

    it('enforces rate limiting', () => {
        const adminId = 'test-admin';
        
        // Make 101 requests
        for (let i = 0; i < 101; i++) {
            const canMakeRequest = adminCom.checkRateLimit(adminId);
            if (i < 100) {
                expect(canMakeRequest).to.be.true;
            } else {
                expect(canMakeRequest).to.be.false;
            }
        }
    });
});
```

### Integration Tests

```bash
# Run complete integration test
node integration-test.js

# Expected output:
# ✅ Admin HMAC signed request properly formatted
# ✅ Old timestamp rejected (replay attack prevention)
# ✅ Rate limiting mechanism is functional
# ✅ Audit log endpoint accessible to admins
# ✅ Status: 100% (10/10 tests passed)
```

---

## Environment Variables

Set these before running:

```bash
# .env
ADMIN_SECRET="your-very-long-random-secret-change-in-production"
ADMIN_TOKEN="your-secure-admin-token-change-in-production"
ADMIN_PANEL_HOST="192.168.1.7"
ADMIN_PANEL_PORT="3001"
LOG_DIR="./logs"
```

---

## References

- [AdminComPort Source Code](./admin-com-port.js)
- [Admin Panel Server Integration](./admin-panel/admin-panel-server.js)
- [Integration Test Suite](./integration-test.js)
- [Debug & Testing Guide](./DEBUG_GUIDE.md)

---

**Last Updated**: 2024
**FreeTime Project**: Secure Chat Application with AdminComPort Authentication
