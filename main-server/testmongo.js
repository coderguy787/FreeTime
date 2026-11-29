const { MongoClient } = require('mongodb');
(async () => {
  const client = new MongoClient('mongodb://freetime_app:change_me@127.0.0.1:27017/freetime?authSource=freetime');
  await client.connect();
  const db = client.db('freetime');
  console.log('users:', await db.collection('users').countDocuments());
  await client.close();
  console.log('OK');
})();
