# Login Troubleshooting Guide

## Current Status
- ❌ Login returning 401 (Invalid username or password)
- 🐛 Root cause: Admin panel proxy was forwarding to **wrong port (80 instead of 8443)**

## Fix Applied ✅

Updated `admin-panel-server.js` to use the correct API port:
```javascript
// BEFORE (Wrong)
const API_PORT = process.env.PORT_API || 80;

// AFTER (Correct)
const API_PORT = process.env.PORT_API || 8443;
```

## What This Fixes

The admin panel proxy was trying to connect to:
```
❌ https://localhost:80/api/admin/login  (WRONG - port 80 is HTTP)
```

Now it will connect to:
```  
✅ https://127.0.0.1:8443/api/admin/login  (CORRECT - port 8443 is HTTPS)
```

## Next Steps

1. **Restart the Admin Panel server**
   - Kill the existing admin panel process
   - Start it again: `npm run admin`

2. **Clear browser cache**
   - Press Ctrl+Shift+Delete
   - Or just open in private/incognito mode

3. **Try logging in again**
   - URL: http://192.168.1.7:3001
   - Username: `admin`
   - Password: `SecurePass123!`

## If Still Having Issues

Try these credentials:
1. `admin` / `SecurePass123!` (hardcoded default)
2. `admin` / `CHANGE_ME` (from .env)

Or check the debug log at:
```
master-server/logs/proxy-debug.log
```

The log should now show:
```
Target URL: https://127.0.0.1:8443/api/admin/login
```

If you see a different port, the environment variables aren't being loaded.
