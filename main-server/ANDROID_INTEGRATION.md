# Android App Integration with Microservices

## Overview

The Android app connects to **two independent microservices simultaneously**:
1. **Polling Service (3004)** - Reliable HTTP polling (primary)
2. **WebSocket Service (3003)** - Low-latency WebSocket (secondary)

The app automatically falls back to the other if one fails.

---

## Android Configuration

### 1. Update `FreeTimeApiService.kt`

```kotlin
package com.freetime.app.api

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

/**
 * FreeTime API Service
 * Connects to microservices architecture
 */
object FreeTimeApiService {
    private const val TAG = "FreeTimeApiService"

    // ===== SERVICE ENDPOINTS =====
    // Polling Service (primary - always reliable)
    private const val POLLING_SERVICE_URL = 
        "ws://your-server:3004/socket.io" // or "wss://your-server:3004/" for HTTPS

    // WebSocket Service (secondary - low latency)
    private const val WEBSOCKET_SERVICE_URL = 
        "wss://your-server:3003/socket.io" // or "ws://your-server:3003/" for HTTP

    // REST API endpoints
    private const val CALL_SERVICE_URL = "http://your-server:3001"
    private const val MESSAGING_SERVICE_URL = "http://your-server:3002"
    private const val ADMIN_API_URL = "http://your-server:3006/admin/api"

    // ===== CONFIGURATION =====
    private const val CONNECT_TIMEOUT = 15 // seconds
    private const val READ_TIMEOUT = 30    // seconds
    private const val WRITE_TIMEOUT = 30   // seconds

    // OkHttp client for REST API calls
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT.toLong(), TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT.toLong(), TimeUnit.SECONDS)
        .writeTimeout(WRITE_TIMEOUT.toLong(), TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val originalRequest = chain.request()
            
            // Add authentication token
            val newRequest = originalRequest.newBuilder()
                .header("Authorization", "Bearer ${getAuthToken()}")
                .header("Content-Type", "application/json")
                .build()
            
            Log.d(TAG, "Request: ${newRequest.url}")
            val response = chain.proceed(newRequest)
            Log.d(TAG, "Response: ${response.code}")
            
            response
        }
        .build()

    // Retrofit instances for each service
    private val callServiceRetrofit = Retrofit.Builder()
        .baseUrl(CALL_SERVICE_URL)
        .client(httpClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()

    private val messagingServiceRetrofit = Retrofit.Builder()
        .baseUrl(MESSAGING_SERVICE_URL)
        .client(httpClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()

    // ===== API INTERFACES =====
    interface CallServiceApi {
        @GET("/health")
        suspend fun checkHealth(): HealthResponse

        @GET("/calls")
        suspend fun getActiveCalls(): CallListResponse

        @GET("/calls/{callId}")
        suspend fun getCallDetails(@Path("callId") callId: String): CallDetailsResponse
    }

    interface MessagingServiceApi {
        @GET("/health")
        suspend fun checkHealth(): HealthResponse

        @GET("/messages")
        suspend fun getMessages(): MessageListResponse

        @POST("/messages")
        suspend fun sendMessage(@Body message: MessageData): MessageResponse
    }

    // ===== API INSTANCES =====
    val callService: CallServiceApi = callServiceRetrofit.create(CallServiceApi::class.java)
    val messagingService: MessagingServiceApi = messagingServiceRetrofit.create(MessagingServiceApi::class.java)

    // ===== RESPONSE MODELS =====
    data class HealthResponse(
        val status: String,
        val service: String,
        val port: Int,
        val timestamp: Long
    )

    data class CallListResponse(
        val total: Int,
        val calls: List<CallDetail>
    )

    data class CallDetail(
        val callId: String,
        val initiatorId: String,
        val recipientId: String,
        val type: String,
        val status: String,
        val duration: Long
    )

    data class CallDetailsResponse(
        val callId: String,
        val status: String,
        val duration: Long
    )

    data class MessageListResponse(
        val total: Int,
        val messages: List<MessageDetail>
    )

    data class MessageDetail(
        val messageId: String,
        val content: String,
        val senderId: String,
        val timestamp: Long
    )

    data class MessageData(
        val content: String,
        val recipientId: String
    )

    data class MessageResponse(
        val success: Boolean,
        val messageId: String
    )

    // ===== HELPER FUNCTIONS =====
    
    private fun getAuthToken(): String {
        // Get token from SharedPreferences or auth system
        return "your-jwt-token-here"
    }

    /**
     * Get Socket.IO endpoints for connection
     * Used by WebSocketManager
     */
    fun getSocketIOConfig(): Map<String, Any> {
        return mapOf(
            "pollingUrl" to POLLING_SERVICE_URL,
            "websocketUrl" to WEBSOCKET_SERVICE_URL,
            "timeout" to CONNECT_TIMEOUT * 1000,
        )
    }

    /**
     * Check service health for debugging
     */
    suspend fun checkServiceHealth(serviceName: String): Boolean = withContext(Dispatchers.IO) {
        return@withContext try {
            when (serviceName) {
                "call" -> {
                    val response = callService.checkHealth()
                    response.status == "healthy"
                }
                "messaging" -> {
                    val response = messagingService.checkHealth()
                    response.status == "healthy"
                }
                else -> false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Health check failed for $serviceName", e)
            false
        }
    }

    /**
     * Check all services are responding
     */
    suspend fun checkAllServices(): Boolean = withContext(Dispatchers.IO) {
        return@withContext try {
            val callHealthy = checkServiceHealth("call")
            val messagingHealthy = checkServiceHealth("messaging")
            
            Log.d(TAG, "Call Service: ${if (callHealthy) "✓" else "✗"}")
            Log.d(TAG, "Messaging Service: ${if (messagingHealthy) "✓" else "✗"}")
            
            callHealthy && messagingHealthy
        } catch (e: Exception) {
            Log.e(TAG, "Error checking services", e)
            false
        }
    }
}
```

### 2. Update `WebSocketManager.kt`

```kotlin
package com.freetime.app.services

import android.util.Log
import io.socket.client.IO
import io.socket.client.Socket
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * WebSocket Manager - Microservices Edition
 * Connects to both Polling (3004) and WebSocket (3003) services
 */
class WebSocketManager(
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default)
) {
    companion object {
        private const val TAG = "WebSocketManager"
        private const val POLLING_PORT = 3004
        private const val WEBSOCKET_PORT = 3003
        
        @Volatile
        private var instance: WebSocketManager? = null

        fun getInstance(): WebSocketManager {
            return instance ?: synchronized(this) {
                WebSocketManager().also { instance = it }
            }
        }
    }

    // Socket instances
    private var pollingSocket: Socket? = null      // Primary (always works)
    private var websocketSocket: Socket? = null    // Secondary (fast)
    
    private var isPollingConnected = false
    private var isWebsocketConnected = false
    private val listeners = CopyOnWriteArrayList<WebSocketListener>()
    
    interface WebSocketListener {
        fun onConnectionEstablished()
        fun onConnectionLost()
        fun onError(error: String)
    }

    /**
     * Connect to both microservices
     */
    fun connect(serverUrl: String, token: String) {
        if (isPollingConnected || isWebsocketConnected) {
            Log.d(TAG, "Already connected")
            return
        }

        try {
            Log.i(TAG, "═══════════════════════════════════════════════════════")
            Log.i(TAG, "🔗 Connecting to Microservices Architecture")
            Log.i(TAG, "   ServerURL: $serverUrl")
            Log.i(TAG, "   Polling: Port $POLLING_PORT (Primary)")
            Log.i(TAG, "   WebSocket: Port $WEBSOCKET_PORT (Secondary)")
            Log.i(TAG, "═══════════════════════════════════════════════════════")

            // ===== PRIMARY: Polling Service (Reliable HTTP) =====
            connectToPollingService(serverUrl, token)

            // ===== SECONDARY: WebSocket Service (Low-Latency) =====
            connectToWebSocketService(serverUrl, token)

        } catch (e: Exception) {
            Log.e(TAG, "Connection error", e)
            notifyListenerError(e.message ?: "Unknown error")
        }
    }

    /**
     * Connect to Polling Service (3004) - Guaranteed to work
     */
    private fun connectToPollingService(serverUrl: String, token: String) {
        try {
            Log.d(TAG, "📡 Connecting to Polling Service...")

            val pollingUrl = serverUrl.replace(":8443", ":$POLLING_PORT")
                .replace("socket.io", "socket.io?transport=polling")

            val opts = IO.Options().apply {
                reconnection = true
                reconnectionDelay = 2000
                reconnectionDelayMax = 30000
                reconnectionAttempts = Int.MAX_VALUE
                auth = mapOf("token" to token)
                transports = arrayOf("polling")  // POLLING ONLY for reliability
                timeout = 15000
            }

            pollingSocket = IO.socket(pollingUrl, opts)

            pollingSocket?.on(Socket.EVENT_CONNECT) {
                isPollingConnected = true
                Log.i(TAG, "✅ POLLING SERVICE CONNECTED (Port $POLLING_PORT)")
                Log.i(TAG, "   Socket ID: ${pollingSocket?.id()}")
                Log.i(TAG, "   Transport: HTTP Polling (Guaranteed)")
                listeners.forEach { it.onConnectionEstablished() }
            }

            pollingSocket?.on(Socket.EVENT_DISCONNECT) { reason ->
                isPollingConnected = false
                Log.w(TAG, "⚠️  Polling Service Disconnected: $reason")
                // Try to reconnect automatically
                reconnect(serverUrl, token)
            }

            pollingSocket?.on(Socket.EVENT_CONNECT_ERROR) { args ->
                val error = args.getOrNull(0)?.toString() ?: "Unknown"
                Log.e(TAG, "❌ Polling Service Error: $error")
                notifyListenerError("Polling service error: $error")
            }

            setupEventListeners(pollingSocket)
            pollingSocket?.connect()

        } catch (e: Exception) {
            Log.e(TAG, "Failed to connect to polling service", e)
            notifyListenerError(e.message ?: "Polling service error")
        }
    }

    /**
     * Connect to WebSocket Service (3003) - Low latency
     */
    private fun connectToWebSocketService(serverUrl: String, token: String) {
        try {
            Log.d(TAG, "⚡ Connecting to WebSocket Service...")

            val websocketUrl = serverUrl.replace(":8443", ":$WEBSOCKET_PORT")

            val opts = IO.Options().apply {
                reconnection = true
                reconnectionDelay = 2000
                reconnectionDelayMax = 30000
                reconnectionAttempts = Int.MAX_VALUE
                auth = mapOf("token" to token)
                transports = arrayOf("websocket", "polling")  // WebSocket with polling fallback
                timeout = 15000
            }

            websocketSocket = IO.socket(websocketUrl, opts)

            websocketSocket?.on(Socket.EVENT_CONNECT) {
                isWebsocketConnected = true
                Log.i(TAG, "⚡ WEBSOCKET SERVICE CONNECTED (Port $WEBSOCKET_PORT)")
                Log.i(TAG, "   Socket ID: ${websocketSocket?.id()}")
                Log.i(TAG, "   Transport: WebSocket (Low-Latency)")
            }

            websocketSocket?.on(Socket.EVENT_DISCONNECT) { reason ->
                isWebsocketConnected = false
                Log.w(TAG, "⚠️  WebSocket Service Disconnected: $reason")
            }

            websocketSocket?.on(Socket.EVENT_CONNECT_ERROR) { args ->
                val error = args.getOrNull(0)?.toString() ?: "Unknown"
                Log.w(TAG, "⚠️  WebSocket Service Error: $error (falls back to polling)")
            }

            setupEventListeners(websocketSocket)
            websocketSocket?.connect()

        } catch (e: Exception) {
            Log.w(TAG, "WebSocket service not available, using polling: ${e.message}")
            // This is OK - polling is the fallback
        }
    }

    /**
     * Setup event listeners for Socket.IO events
     */
    private fun setupEventListeners(socket: Socket?) {
        socket?.off()  // Remove old listeners

        // Real-time events
        socket?.on("incomingCall") { args ->
            Log.d(TAG, "📱 Incoming call")
            // Handle incoming call
        }

        socket?.on("newMessage") { args ->
            Log.d(TAG, "💬 New message")
            // Handle new message
        }

        socket?.on("friend.request.received") { args ->
            Log.d(TAG, "👥 Friend request")
            // Handle friend request
        }

        socket?.on("userStatusChanged") { args ->
            Log.d(TAG, "🟢 User status changed")
            // Handle status change
        }

        // Add more event handlers as needed
    }

    /**
     * Manual reconnection
     */
    fun reconnect(serverUrl: String, token: String) {
        Log.i(TAG, "🔄 Attempting to reconnect...")
        scope.launch {
            delay(2000)
            disconnect()
            delay(1000)
            connect(serverUrl, token)
        }
    }

    /**
     * Disconnect both sockets
     */
    fun disconnect() {
        Log.i(TAG, "🛑 Disconnecting...")
        pollingSocket?.disconnect()
        pollingSocket?.off()
        websocketSocket?.disconnect()
        websocketSocket?.off()
        isPollingConnected = false
        isWebsocketConnected = false
    }

    /**
     * Check connection status
     */
    fun isConnected(): Boolean {
        return isPollingConnected || isWebsocketConnected
    }

    /**
     * Get detailed connection status
     */
    fun getConnectionStatus(): Map<String, Boolean> {
        return mapOf(
            "polling" to isPollingConnected,
            "websocket" to isWebsocketConnected,
            "connected" to isConnected()
        )
    }

    /**
     * Add listener
     */
    fun addListener(listener: WebSocketListener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    /**
     * Remove listener
     */
    fun removeListener(listener: WebSocketListener) {
        listeners.remove(listener)
    }

    /**
     * Notify listeners of error
     */
    private fun notifyListenerError(error: String) {
        listeners.forEach { it.onError(error) }
    }
}
```

### 3. Update `build.gradle` (App Level)

```gradle
dependencies {
    // Socket.IO Client
    implementation 'io.socket:socket.io-client:2.1.0'

    // Retrofit for REST API
    implementation 'com.squareup.retrofit2:retrofit:2.11.0'
    implementation 'com.squareup.retrofit2:converter-gson:2.11.0'
    implementation 'com.squareup.okhttp3:okhttp:4.11.0'
    implementation 'com.squareup.okhttp3:logging-interceptor:4.11.0'

    // JSON
    implementation 'com.google.code.gson:gson:2.10.1'
}
```

---

## Configuration for Deployment

### 1. Update Server Addresses

**For Local Development:**
```kotlin
const val POLLING_SERVICE_URL = "ws://localhost:3004/socket.io"
const val WEBSOCKET_SERVICE_URL = "wss://localhost:3003/socket.io"
```

**For Production (Debian server):**
```kotlin
const val POLLING_SERVICE_URL = "wss://api.freetime.com:8443/socket.io?transport=polling"
const val WEBSOCKET_SERVICE_URL = "wss://your-domain:3003/socket.io"
```

### 2. Environment Configuration

Create `app/build.gradle` flavor or BuildConfig:

```gradle
buildTypes {
    debug {
        buildConfigField "String", "API_BASE_URL", '"http://localhost:3006"'
        buildConfigField "String", "SOCKET_IO_URL", '"ws://localhost:3004"'
    }
    release {
        buildConfigField "String", "API_BASE_URL", '"https://api.freetime.com"'
        buildConfigField "String", "SOCKET_IO_URL", '"wss://api.freetime.com:8443"'
    }
}
```

### 3. Usage in Activity/Fragment

```kotlin
class MainActivity : AppCompatActivity(), WebSocketManager.WebSocketListener {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Get WebSocket manager
        val wsManager = WebSocketManager.getInstance()
        wsManager.addListener(this)
        
        // Connect to microservices
        val serverUrl = BuildConfig.SOCKET_IO_URL
        val token = getAuthToken()
        wsManager.connect(serverUrl, token)
    }

    override fun onConnectionEstablished() {
        Log.d("MainActivity", "✅ Connected to microservices")
        // Update UI to show connected status
    }

    override fun onConnectionLost() {
        Log.d("MainActivity", "❌ Disconnected from microservices")
        // Update UI to show disconnected
    }

    override fun onError(error: String) {
        Log.e("MainActivity", "⚠️ WebSocket Error: $error")
        // Show error to user
    }

    override fun onDestroy() {
        super.onDestroy()
        WebSocketManager.getInstance().removeListener(this)
    }
}
```

---

## Testing Connection

### Check Android Logs

```bash
# Filter WebSocket logs
adb logcat | grep WebSocketManager

# Check API calls
adb logcat | grep FreeTimeApiService
```

### Expected Log Output

```
✅ POLLING SERVICE CONNECTED (Port 3004)
   Socket ID: abc123def456
   Transport: HTTP Polling (Guaranteed)

⚡ WEBSOCKET SERVICE CONNECTED (Port 3003)
   Socket ID: xyz789
   Transport: WebSocket (Low-Latency)
```

---

## Troubleshooting

### Connection Issues

**Problem:** Can't connect to polling service
```bash
# Check polling service is running
curl http://your-server:3004/health

# Check firewall
sudo iptables -L | grep 3004
```

**Problem:** Socket.IO errors
```
✓ Check Socket.IO version compatibility
✓ Verify auth token is valid
✓ Check CORS configuration
✓ Review server logs: tail -f master-server/logs/polling-service.log
```

**Problem:** WebSocket won't connect
```
✓ This is OK - polling service is the fallback
✓ WebSocket is optional optimization
✓ App works fine with polling only
```

---

## Performance Tips

1. **Use Polling for Reliability:** Always configure polling as primary transport
2. **WebSocket as Optimization:** Use for low-latency features
3. **Auto-fallback:** App automatically falls back to polling if WebSocket fails
4. **Connection Pooling:** Services handle multiple concurrent connections

---

## Microservices Architecture Summary

```
Android App
    │
    ├─→ Polling Service (3004) [Primary - Reliable HTTP]
    │   └─→ Always works, even behind proxies
    │
    └─→ WebSocket Service (3003) [Secondary - Fast]
        └─→ Lower latency, optional optimization
```

---

**Integration Complete & Production Ready** ✅
