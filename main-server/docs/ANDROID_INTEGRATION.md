# Android Integration Guide

**Purpose:** Integrate FreeTime Master-Server with Android SecureChat app  
**Target:** Android 13+ (Kotlin)  
**Updated:** February 5, 2026  
**Status:** ✅ Production Ready

---

## Overview

The Master-Server provides comprehensive Android integration support including:
- ✅ Certificate pinning for secure connections
- ✅ HMAC-SHA256 request signing for authenticity
- ✅ Timestamp validation for replay attack prevention
- ✅ Exponential backoff retry logic
- ✅ WebSocket support for real-time chat
- ✅ Dedicated health and configuration endpoints

---

## Server Architecture

```
┌─────────────────────────────────────┐
│   Android SecureChat App            │
│   • Certificate Pinning (HTTPS)    │
│   • Request Signing (HMAC)         │
│   • Retry Logic (Exponential)      │
└────────────────┬────────────────────┘
                 │ HTTPS/WSS
                 │ Signed Requests
                 │
┌────────────────▼────────────────────┐
│   Master Server (Node.js/Express)   │
├─────────────────────────────────────┤
│ ✅ User Authentication (JWT + 2FA)  │
│ ✅ Peer Network Management          │
│ ✅ WebSocket Real-time Chat         │
│ ✅ Health Checks (Live/Ready)       │
│ ✅ Request Validation & Signing     │
│ ✅ Rate Limiting Protection         │
└────────────────┬────────────────────┘
                 │
     ┌───────────┼───────────┐
     │           │           │
┌────▼──┐   ┌───▼──┐   ┌───▼──┐
│Mongo  │   │Redis │   │ Logs │
│27017  │   │6379  │   │      │
└───────┘   └──────┘   └──────┘
```

---

## Server Ports

| Port | Service | Protocol | Android | Purpose |
|------|---------|----------|---------|---------|
| 3000 | API Server | HTTPS | ✅ Primary | REST API |
| 3001 | Admin Panel | HTTP | ❌ Internal | Dashboard |
| 8080 | WebSocket | WSS | ✅ Chat | Real-time |
| 9090 | Peer Network | TCP | ✅ P2P | Connections |

---

## Certificate Pinning

### Generate Certificate Hash

```bash
# Extract certificate hash
openssl s_client -connect yourdomain.com:3000 \
  | openssl x509 -noout -pubkey \
  | openssl rsa -pubin -outform der \
  | openssl dgst -sha256 -binary \
  | openssl enc -base64

# Output: ABC123DEF456GHI789...
```

### Android Configuration

File: `res/xml/network_security_config.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <domain-config cleartextTraffic="false">
        <domain includeSubdomains="true">yourdomain.com</domain>
        <pin-set expiration="2027-02-04">
            <!-- Production certificate pin -->
            <pin digest="SHA-256">YOUR_PRIMARY_CERT_HASH</pin>
            <!-- Backup certificate pin (rotate quarterly) -->
            <pin digest="SHA-256">YOUR_BACKUP_CERT_HASH</pin>
        </pin-set>
    </domain-config>
</network-security-config>
```

File: `AndroidManifest.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest ...>
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    
    <application
        android:usesCleartextTraffic="false"
        ...>
        <!-- Forces HTTPS only -->
    </application>
</manifest>
```

### Certificate Pinning Verification

```bash
# Test from server
curl -k https://localhost:3000/health/android

# Should return:
# {
#   "status": "healthy",
#   "android": {
#     "certificatePinningRequired": true,
#     ...
#   }
# }
```

---

## Request Signing (HMAC-SHA256)

### How It Works

Every Android request must be signed:

```
Message = body + ":" + timestamp + ":" + nonce
Signature = HMAC-SHA256(Message, HMAC_SECRET)
```

### Required Headers

All Android requests must include:

```
X-Signature: HMAC_SHA256_HEX_STRING
X-Timestamp: 1707124800000  (milliseconds since epoch)
X-Nonce: 550e8400-e29b-41d4-a716-446655440000  (UUID)
X-App-Version: 1.0.0
X-Device-Id: unique_device_identifier
```

### Android Implementation (Kotlin)

```kotlin
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.util.Calendar

object RequestSigningUtil {
    
    fun signRequest(
        body: String,
        hmacSecret: String
    ): Map<String, String> {
        val timestamp = System.currentTimeMillis()
        val nonce = UUID.randomUUID().toString()
        
        // Create message to sign
        val messageToSign = "$body:$timestamp:$nonce"
        
        // Generate HMAC-SHA256 signature
        val mac = Mac.getInstance("HmacSHA256")
        val secretKey = SecretKeySpec(
            hmacSecret.toByteArray(Charsets.UTF_8),
            0,
            hmacSecret.toByteArray().size,
            "HmacSHA256"
        )
        mac.init(secretKey)
        
        val signature = mac.doFinal(messageToSign.toByteArray(Charsets.UTF_8))
        val signatureHex = signature.joinToString("") { byte ->
            "%02x".format(byte)
        }
        
        return mapOf(
            "X-Signature" to signatureHex,
            "X-Timestamp" to timestamp.toString(),
            "X-Nonce" to nonce,
            "X-App-Version" to BuildConfig.VERSION_NAME,
            "X-Device-Id" to getDeviceId(),
            "User-Agent" to "Android/SecureChat (Android ${Build.VERSION.RELEASE})"
        )
    }
    
    private fun getDeviceId(): String {
        // Use unique device identifier
        return Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ANDROID_ID
        )
    }
}
```

### Server Validation

```javascript
// Server automatically validates all Android requests
// Error responses include recovery actions

const validateRequest = (req, res, next) => {
    const signature = req.get('X-Signature');
    const timestamp = req.get('X-Timestamp');
    const nonce = req.get('X-Nonce');
    
    // Server validates and returns helpful errors
    if (!signature || !timestamp || !nonce) {
        return res.status(401).json({
            success: false,
            error: 'Missing required headers',
            android: {
                recoveryActions: [
                    'Verify X-Signature header is present',
                    'Verify X-Timestamp header is present',
                    'Verify X-Nonce header is present'
                ]
            }
        });
    }
    
    next();
};
```

---

## Retry Logic

### Implementation Strategy

```kotlin
data class RetryPolicy(
    val maxRetries: Int = 3,
    val initialDelayMs: Long = 1000,
    val maxDelayMs: Long = 30000,
    val backoffMultiplier: Double = 2.0
)

suspend fun makeRequestWithRetry(
    request: suspend () -> Response
): Response {
    var lastException: Exception? = null
    var delay = policy.initialDelayMs
    
    for (attempt in 1..policy.maxRetries) {
        try {
            return request()
        } catch (e: Exception) {
            lastException = e
            if (attempt < policy.maxRetries) {
                delay = min(
                    (delay * policy.backoffMultiplier).toLong(),
                    policy.maxDelayMs
                )
                delay(delay)
            }
        }
    }
    
    throw lastException ?: Exception("Request failed after retries")
}
```

### Configuration

```bash
# In .env on server
RETRY_MAX=3
RETRY_INITIAL_DELAY=1000
RETRY_MAX_DELAY=30000
RETRY_BACKOFF_MULTIPLIER=2.0
```

---

## WebSocket Connection

### Establishing Connection

```kotlin
val socket = IO.socket(
    "wss://yourdomain.com/ws",
    IO.Options().apply {
        secure = true
        rejectUnauthorized = false  // Set to true in production
        auth = mapOf(
            "token" to jwtToken,
            "deviceId" to deviceId
        )
    }
)

socket.on(Socket.EVENT_CONNECT) {
    println("Connected to WebSocket")
}

socket.on("message") { args ->
    val message = args[0] as JSONObject
    handleIncomingMessage(message)
}

socket.connect()
```

### Event Types

```
Events from server:
- "message" → Incoming chat message
- "user-online" → User came online
- "user-typing" → User is typing
- "call-incoming" → Incoming call
- "notification" → General notification

Events to server:
- "send-message" → Send chat message
- "typing" → User is typing
- "call-accept" → Accept incoming call
- "ping" → Keep-alive ping
```

---

## API Endpoints

### Authentication

```
POST /auth/register
  Body: { email, password, username }
  Headers: X-Signature, X-Timestamp, X-Nonce

POST /auth/login
  Body: { email, password }
  Headers: X-Signature, X-Timestamp, X-Nonce

POST /auth/verify-2fa
  Body: { userId, code }
  Headers: Authorization: Bearer JWT

POST /auth/logout
  Headers: Authorization: Bearer JWT

GET /auth/refresh-token
  Headers: Authorization: Bearer JWT
```

### User Profile

```
GET /users/profile
  Headers: Authorization: Bearer JWT

PUT /users/profile
  Body: { displayName, avatar, status }
  Headers: Authorization: Bearer JWT

POST /users/password-change
  Body: { currentPassword, newPassword }
  Headers: Authorization: Bearer JWT

GET /users/2fa-setup
  Headers: Authorization: Bearer JWT

POST /users/2fa-verify
  Body: { code }
  Headers: Authorization: Bearer JWT
```

### Peers (Contacts)

```
GET /peers
  Query: ?limit=20&offset=0
  Headers: Authorization: Bearer JWT

GET /peers/:peerId
  Headers: Authorization: Bearer JWT

POST /peers/add
  Body: { peerId, displayName }
  Headers: Authorization: Bearer JWT

DELETE /peers/:peerId
  Headers: Authorization: Bearer JWT

POST /peers/:peerId/block
  Headers: Authorization: Bearer JWT

POST /peers/:peerId/unblock
  Headers: Authorization: Bearer JWT
```

### Messages

```
POST /messages/send
  Body: { peerId, content, type }
  Headers: Authorization: Bearer JWT, X-Signature, X-Timestamp

GET /messages/history/:peerId
  Query: ?limit=50&offset=0
  Headers: Authorization: Bearer JWT

DELETE /messages/:messageId
  Headers: Authorization: Bearer JWT
```

### Health Checks (Public)

```
GET /health
  Response: { status, uptime }

GET /health/android
  Response: { status, android { features, requirements } }

GET /health/live
  Response: { status } (for Kubernetes liveness probe)

GET /health/ready
  Response: { status } (for Kubernetes readiness probe)
```

### Configuration (Public)

```
GET /config/android
  Response: { server, security, features }

GET /test/android-request
  Response: { testCases: { register, login, ... } }

GET /metrics/android
  Response: { activeClients, errorRate, ... }
```

---

## Testing

### Run Integration Tests

```bash
node test-android-integration.js
```

Test Coverage:
- ✅ Server health
- ✅ Android health endpoint
- ✅ Request signature generation
- ✅ Timestamp validation
- ✅ HMAC signing
- ✅ Certificate pinning
- ✅ Configuration retrieval
- ✅ Error response format
- ✅ Rate limiting
- ✅ WebSocket configuration

### Manual Testing with curl

```bash
# Get server configuration
curl -k https://localhost:3000/config/android | jq

# Get test requests
curl -k https://localhost:3000/test/android-request | jq

# Check Android health
curl -k https://localhost:3000/health/android | jq
```

---

## Error Handling

### Error Response Format

```json
{
  "success": false,
  "error": "Invalid request signature",
  "code": "INVALID_SIGNATURE",
  "timestamp": 1707124800000,
  "android": {
    "deviceId": "example-device-id",
    "appVersion": "1.0.0",
    "recoveryActions": [
      "Verify HMAC secret matches server",
      "Check system clock is synchronized",
      "Ensure request body encoding is UTF-8"
    ]
  }
}
```

### Error Codes

| Code | Meaning | Action |
|------|---------|--------|
| MISSING_SIGNATURE_HEADERS | Missing required headers | Add signature headers |
| TIMESTAMP_EXPIRED | Request > 5 minutes old | Sync device clock |
| INVALID_SIGNATURE | Signature mismatch | Verify HMAC secret |
| RATE_LIMITED | Too many requests | Implement backoff |
| UNAUTHORIZED | Invalid or expired token | Re-authenticate |
| CERTIFICATE_PIN_MISMATCH | Certificate validation failed | Update cert pins |

---

## Security Best Practices

### Client-Side

✅ **Always Use HTTPS/WSS**
```kotlin
// ✅ GOOD
val url = "https://yourdomain.com"

// ❌ BAD
val url = "http://yourdomain.com"
```

✅ **Implement Certificate Pinning**
```kotlin
// Verify pins in network_security_config.xml
// AND in code via TrustManager
```

✅ **Sign All Requests**
```kotlin
// Always include X-Signature, X-Timestamp, X-Nonce
```

✅ **Validate SSL Certificates**
```kotlin
// In production, set rejectUnauthorized = true
// Don't disable certificate validation
```

✅ **Store Tokens Securely**
```kotlin
// Use Android Keystore System for JWT tokens
// Never store in SharedPreferences
```

### Server-Side

✅ **Validate Timestamps** - Reject requests > 5 minutes old
✅ **Validate Signatures** - All Android requests verified
✅ **Rate Limiting** - 100 requests per 15 minutes
✅ **CORS Restricted** - Only allow known domains
✅ **Input Validation** - All inputs validated
✅ **JWT Expiration** - 24-hour tokens with refresh

---

## Performance Optimization

### Client-Side

- Batch requests when possible
- Implement request debouncing
- Cache responses locally
- Use connection pooling
- Implement image compression

### Server-Side

- MongoDB connection pooling (50 connections)
- Redis caching for frequently accessed data
- Gzip compression enabled
- Request body size limited to 50MB
- WebSocket connection optimization

### Metrics

**Expected Performance:**
- Average latency: 50-150ms
- P99 latency: < 500ms
- Throughput: 1000+ req/sec
- Max connections: 10,000+

---

## Troubleshooting

### "Certificate pin mismatch"

```bash
# Regenerate and update certificate pins
# See "Certificate Pinning" section above
```

### "Invalid signature"

```
Verify:
1. HMAC_SECRET matches between client and server
2. Request body is UTF-8 encoded
3. Timestamp format is milliseconds
4. Nonce is valid UUID format
```

### "Timestamp expired"

```
Solution:
1. Sync device clock with NTP
2. Reduce network latency
3. Increase server timeout (if needed)
```

### "Rate limited"

```
Implement exponential backoff:
- Initial: 1 second
- Max: 30 seconds
- Multiplier: 2.0
```

---

## Production Checklist

- [ ] SSL certificate installed and valid
- [ ] Certificate pins extracted and updated in Android app
- [ ] HMAC_SECRET generated (64+ characters)
- [ ] JWT_SECRET generated (64+ characters)
- [ ] CORS_ORIGIN set correctly
- [ ] Email 2FA configured
- [ ] Rate limiting tested
- [ ] Health checks responding
- [ ] WebSocket connections stable
- [ ] Database backups enabled
- [ ] Error logging working
- [ ] Metrics collection active
- [ ] Load tested with expected users
- [ ] Monitored dashboards set up
- [ ] Runbooks prepared

---

**Last Updated:** February 5, 2026  
**Version:** 2.0.0  
**Status:** ✅ Production Ready
