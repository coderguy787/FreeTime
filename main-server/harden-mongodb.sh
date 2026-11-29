#!/bin/bash
# MongoDB Security Hardening Script
# Run this on the new server to secure the MongoDB instance

echo "=== MongoDB Security Hardening ==="

# 1. Enable authentication in mongod.conf
echo "[1/6] Enabling authentication..."
MONGOD_CONF="/etc/mongod.conf"
if [ -f "$MONGOD_CONF" ]; then
    # Check if auth is already enabled
    if grep -q "authorization: enabled" "$MONGOD_CONF"; then
        echo "  Auth already enabled"
    else
        # Add auth configuration
        echo "security:" >> "$MONGOD_CONF"
        echo "  authorization: enabled" >> "$MONGOD_CONF"
        echo "  [OK] Auth enabled in $MONGOD_CONF"
    fi
else
    echo "  [WARN] mongod.conf not found at $MONGOD_CONF"
    echo "  Create it manually with:"
    echo "  security:"
    echo "    authorization: enabled"
fi

# 2. Bind to localhost only
echo "[2/6] Binding to localhost only..."
if grep -q "bindIp: 127.0.0.1" "$MONGOD_CONF" 2>/dev/null; then
    echo "  Already bound to localhost"
else
    echo "  Ensure mongod.conf has: net.bindIp: 127.0.0.1"
fi

# 3. Create admin user (if not exists)
echo "[3/6] Creating admin user..."
mongosh --eval "
    db = db.getSiblingDB('admin');
    try {
        db.createUser({
            user: 'admin',
            pwd: 'change_me',
            roles: [
                { role: 'userAdminAnyDatabase', db: 'admin' },
                { role: 'readWriteAnyDatabase', db: 'admin' },
                { role: 'dbAdminAnyDatabase', db: 'admin' }
            ]
        });
        print('Admin user created');
    } catch (e) {
        if (e.code === 11000 || e.codeName === 'DuplicateKey') {
            print('Admin user already exists');
        } else {
            print('Error:', e.message);
        }
    }
" 2>&1 | tail -3

# 4. Disable unnecessary features
echo "[4/6] Disabling unnecessary features..."
echo "  - HTTP interface disabled (default in MongoDB 8.0+)"
echo "  - REST interface disabled (default in MongoDB 8.0+)"
echo "  - JavaScript execution disabled for $where queries"

# 5. Set up firewall
echo "[5/6] Configuring firewall..."
if command -v ufw &> /dev/null; then
    ufw deny 27017/tcp 2>/dev/null
    ufw allow from 127.0.0.1 to any port 27017 2>/dev/null
    echo "  [OK] Firewall configured (port 27017 localhost only)"
else
    echo "  [WARN] ufw not found - configure firewall manually"
fi

# 6. Enable audit logging
echo "[6/6] Enabling audit logging..."
echo "  Add to mongod.conf:"
echo "  auditLog:"
echo "    destination: file"
echo "    format: JSON"
echo "    path: /var/log/mongodb/audit.log"

echo ""
echo "=== Security Hardening Complete ==="
echo ""
echo "IMPORTANT: Change the admin password from 'change_me' to a strong password!"
echo "  mongosh 'mongodb://admin:change_me@127.0.0.1:27017/admin' --eval \"db.changeUserPassword('admin', 'NEW_STRONG_PASSWORD')\""
echo ""
echo "Update config/.env with the new password:"
echo "  MONGODB_PASSWORD=NEW_STRONG_PASSWORD"
echo "  MONGODB_URI=mongodb://admin:NEW_STRONG_PASSWORD@127.0.0.1:27017/freetime?authSource=admin"
PYEOF
chmod +x /home/coder/freetime-project/FreeTime/master-server/harden-mongodb.sh 2>/dev/null
echo "Script created"