// Temporary verification helper for the presence fix (deleted after use).
const path = require('path');
require('dotenv').config({ path: path.join(__dirname, 'config/.env') });
const jwt = require('jsonwebtoken');
const fs = require('fs');
const { MongoClient } = require('mongodb');

(async () => {
    const client = new MongoClient('mongodb://127.0.0.1:27017');
    await client.connect();
    const db = client.db('freetime');

    const token = jwt.sign(
        { userId: 'user-001', username: 'coder', deviceId: 'presence-check' },
        process.env.JWT_SECRET,
        { expiresIn: '1h' }
    );
    fs.writeFileSync('/tmp/tok.txt', token);

    const giga = await db.collection('users').findOne({ username: 'giga' });
    fs.writeFileSync('/tmp/giga-id.txt', giga.id);
    console.log('giga id:', giga.id, 'was online:', giga.isOnline);

    // stale flag: isOnline true, last activity 10 minutes ago
    await db.collection('users').updateOne(
        { id: giga.id },
        { $set: { isOnline: true, lastActivityAt: new Date(Date.now() - 10 * 60 * 1000) } }
    );
    console.log('set stale online flag for giga');
    await client.close();
})();
