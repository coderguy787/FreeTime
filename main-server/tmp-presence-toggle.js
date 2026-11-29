// Temporary verification helper for the presence fix (deleted after use).
const path = require('path');
require('dotenv').config({ path: path.join(__dirname, 'config/.env') });
const fs = require('fs');
const { MongoClient } = require('mongodb');

(async () => {
    const client = new MongoClient('mongodb://127.0.0.1:27017');
    await client.connect();
    const db = client.db('freetime');
    const id = fs.readFileSync('/tmp/giga-id.txt', 'utf8').trim();
    const mode = process.argv[2];
    if (mode === 'fresh') {
        await db.collection('users').updateOne({ id }, { $set: { isOnline: true, lastActivityAt: new Date() } });
        console.log('giga flag fresh');
    } else if (mode === 'stale') {
        await db.collection('users').updateOne({ id }, { $set: { isOnline: true, lastActivityAt: new Date(Date.now() - 30 * 60 * 1000) } });
        console.log('giga flag stale');
    } else {
        await db.collection('users').updateOne({ id }, { $set: { isOnline: false, lastActivityAt: new Date('2026-08-12T10:53:45.239Z') } });
        console.log('giga restored');
    }
    await client.close();
})();
