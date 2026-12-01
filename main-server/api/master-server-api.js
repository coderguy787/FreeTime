const express = require('express');
const https = require('https');
const jwt = require('jsonwebtoken');
const bcrypt = require('bcryptjs');
const { MongoClient, ObjectId } = require('mongodb');
const { v4: uuidv4 } = require('uuid');
const cors = require('cors');
const fs = require('fs');
const path = require('path');
const multer = require('multer');
const speakeasy = require('speakeasy');
const QRCode = require('qrcode');
const nodemailer = require('nodemailer');
const crypto = require('crypto');
const os = require('os');
const zlib = require('zlib');
const rateLimit = require('express-rate-limit');
const DatabaseConnectionManager = require('../utils/database-connection-manager');
const SessionManager = require('../utils/session-manager.js');
const messageRelay = require('../utils/message-relay.js');
const { initializeSocketIO } = require('../websocket/socket-io-server.js');
const GridFSHandler = require('../utils/gridfs-handler');

let gridFSHandler;
let pushNotificationManager;
function initializeGridFSHandler() {
    if (!gridFSHandler && typeof dbConnection !== 'undefined' && dbConnection.getDatabase) {
        gridFSHandler = new GridFSHandler(dbConnection.getDatabase());
    }
    return gridFSHandler;
}

let admin;
let firebaseInitialized = false;

try {
    admin = require('firebase-admin');
    const serviceAccountPath = process.env.FIREBASE_SERVICE_ACCOUNT || path.join(__dirname, '../config/firebase-service-account.json');

    if (fs.existsSync(serviceAccountPath)) {
        const serviceAccount = JSON.parse(fs.readFileSync(serviceAccountPath, 'utf8'));
        admin.initializeApp({
            credential: admin.credential.cert(serviceAccount),
            projectId: serviceAccount.project_id
        });
        firebaseInitialized = true;
        console.log('[ FCM] Firebase Admin SDK initialized successfully');
    } else {
        console.warn('[ FCM] Firebase service account not found at:', serviceAccountPath);
        console.warn('[ FCM] Notifications will fall back to WebSocket only');
    }
} catch (err) {
    console.warn('[ FCM] Firebase initialization failed:', err.message);
    console.warn('[ FCM] Notifications will fall back to WebSocket only');
}

async function sendPushNotification(userId, payload) {
    let fcmSent = false;
    let webSocketSent = false;

    try {
        if (firebaseInitialized && admin) {
            try {
                const fcmTokens = await dbConnection.collection('FCMTokens').find({ userId }).toArray();

                if (fcmTokens && fcmTokens.length > 0) {
                    for (const tokenDoc of fcmTokens) {
                        try {
                            const dataPayload = payload.data || {};
                            const isCall = dataPayload.type === 'incomingCall' || payload.type === 'incomingCall';

                            // tag the actual recipient so devices can drop pushes that belong to a different account
                            dataPayload.targetUserId = String(userId);

                            if (!dataPayload.title) dataPayload.title = payload.notification?.title || 'FreeTime';
                            if (!dataPayload.body) dataPayload.body = payload.notification?.body || 'New message';

                            const messagePayload = {
                                token: tokenDoc.fcmToken,
                                data: dataPayload,
                                // call invites expire quickly
                                android: {
                                    priority: 'high',
                                    ttl: isCall ? 60000 : 86400,
                                }
                            };

                            if (!isCall) {
                                messagePayload.notification = {
                                    title: dataPayload.title,
                                    body: dataPayload.body
                                };
                                messagePayload.android.notification = {
                                    channelId: 'messages',
                                    priority: 'high'
                                };
                            } else {
                                messagePayload.notification = {
                                    title: dataPayload.title,
                                    body: dataPayload.body
                                };
                                messagePayload.android.notification = {
                                    channelId: 'calls',
                                    priority: 'high',
                                    category: 'call',
                                    visibility: 'public',
                                    clickAction: 'com.freetime.app.INCOMING_CALL'
                                };
                            }

                            await admin.messaging().send(messagePayload);
                            fcmSent = true;
                            console.log(`[ FCM] ${isCall ? 'Data-only' : 'Mixed'} message sent to ${userId} via token ${tokenDoc.fcmToken.substring(0, 20)}...`);
                        } catch (tokenErr) {
                            if (tokenErr.code === 'messaging/invalid-registration-token' ||
                                tokenErr.code === 'messaging/registration-token-not-registered') {
                                await dbConnection.collection('FCMTokens').deleteOne({ _id: tokenDoc._id });
                                console.log(`[ FCM] Removed invalid token for ${userId}`);
                            } else {
                                console.warn(`[ FCM] Failed to send to token: ${tokenErr.message}`);
                            }
                        }
                    }
                }
            } catch (firebaseErr) {
                console.warn(`[ FCM] Firebase error: ${firebaseErr.message}`);
            }
        }

        try {
            const { broadcastToUser } = require('../websocket/broadcast-utils.js');
            broadcastToUser(global.wsClients, userId, 'notification:received', {
                title: payload.notification?.title || payload.data?.title || 'New Notification',
                body: payload.notification?.body || payload.data?.body || '',
                data: payload.data || {},
                timestamp: new Date().getTime()
            });
            webSocketSent = true;
        } catch (wsErr) {
            console.warn(`[ NOTIFICATION] WebSocket failed: ${wsErr.message}`);
        }

        if (fcmSent || webSocketSent) {
            console.log(`[ NOTIFICATION] Sent to user ${userId} (FCM: ${fcmSent}, WebSocket: ${webSocketSent})`);
            return true;
        } else {
            console.warn(`[ NOTIFICATION] Failed to send to user ${userId} via any method`);
            return false;
        }
    } catch (err) {
        console.warn(`[ NOTIFICATION] Error sending to ${userId}: ${err.message}`);
        return false;
    }
}

// Legacy groups predate creatorUsername, so resolve it defensively from the
// stored value, the live user record, and finally the member snapshot.
function getGroupOwnerId(group) {
    return group?.createdBy || group?.creatorId || group?.ownerId || null;
}

function resolveGroupCreatorUsername(group, usersById = {}) {
    if (typeof group?.creatorUsername === 'string' && group.creatorUsername.trim()) {
        return group.creatorUsername;
    }

    const ownerId = getGroupOwnerId(group);
    if (ownerId && usersById[ownerId]?.username) {
        return usersById[ownerId].username;
    }

    const members = Array.isArray(group?.members) ? group.members : [];
    const ownerMember = members.find(m => m && (typeof m === 'object' ? (m.userId || m.id) : m) === ownerId);
    if (ownerMember && typeof ownerMember === 'object' && ownerMember.username) {
        return ownerMember.username;
    }

    // Last resort for malformed legacy groups with no usable owner id.
    if (!ownerId) {
        const namedMember = members.find(m => m && typeof m === 'object' && m.username);
        if (namedMember) return namedMember.username;
    }

    return null;
}

function getStickerDownloadUrl(stickerId) {
    // Relative URLs keep sticker assets working regardless of which host/port
    // the client uses to reach this API (the clients resolve them against
    // their configured main-server base URL).
    return `/api/stickers/${encodeURIComponent(stickerId)}/download`;
}

function formatStickerForClient(sticker) {
    return {
        id: sticker.id,
        packId: sticker.packId,
        emoji: sticker.emoji || '',
        keywords: Array.isArray(sticker.keywords) ? sticker.keywords : [],
        url: getStickerDownloadUrl(sticker.id),
        mimeType: sticker.mimeType || 'image/webp',
        width: sticker.width || null,
        height: sticker.height || null
    };
}

function formatStickerPackForClient(pack, stickers) {
    return {
        id: pack.id,
        name: pack.name,
        publisher: pack.publisher || '',
        description: pack.description || '',
        coverUrl: pack.coverUrl || (stickers[0] ? getStickerDownloadUrl(stickers[0].id) : ''),
        isPersonal: Boolean(pack.isPersonal),
        ownerId: pack.ownerId || '',
        stickers: stickers.map(formatStickerForClient)
    };
}

const STICKER_IMAGE_MIME_TYPES = new Set([
    'image/webp', 'image/png', 'image/jpeg', 'image/gif'
]);
const STICKER_IMAGE_EXTENSION_RE = /\.(webp|png|jpe?g|gif)$/i;
const MAX_STICKERS_PER_PACK = 32;
const MAX_STICKER_BYTES = 5 * 1024 * 1024;

function mimeTypeForStickerFile(fileName, declaredMimeType) {
    if (declaredMimeType && STICKER_IMAGE_MIME_TYPES.has(declaredMimeType)) {
        return declaredMimeType;
    }
    const extension = path.extname(String(fileName || '')).toLowerCase();
    if (extension === '.webp') return 'image/webp';
    if (extension === '.png') return 'image/png';
    if (extension === '.jpg' || extension === '.jpeg') return 'image/jpeg';
    if (extension === '.gif') return 'image/gif';
    return declaredMimeType || 'application/octet-stream';
}

function parseRepeatedStickerField(value) {
    if (Array.isArray(value)) return value.map(item => String(item));
    if (typeof value !== 'string' || !value.trim()) return [];
    try {
        const parsed = JSON.parse(value);
        if (Array.isArray(parsed)) return parsed.map(item => String(item));
    } catch (_) {
        // Fall through to a single comma-free field value.
    }
    return [value];
}

// Small ZIP reader for sticker packs. Uses only Node built-ins so the server
// does not need a new dependency for client-created archives.
function extractStickerImagesFromZip(buffer) {
    if (!Buffer.isBuffer(buffer) || buffer.length < 22) {
        throw new Error('The sticker archive is empty or invalid');
    }

    let eocdOffset = -1;
    const searchStart = Math.max(0, buffer.length - 65557);
    for (let offset = buffer.length - 22; offset >= searchStart; offset--) {
        if (buffer.readUInt32LE(offset) === 0x06054b50) {
            eocdOffset = offset;
            break;
        }
    }
    if (eocdOffset < 0) throw new Error('The sticker archive is not a valid ZIP file');

    const totalEntries = buffer.readUInt16LE(eocdOffset + 10);
    let centralOffset = buffer.readUInt32LE(eocdOffset + 16);
    const images = [];

    for (let entry = 0; entry < totalEntries && images.length < MAX_STICKERS_PER_PACK; entry++) {
        if (centralOffset + 46 > buffer.length || buffer.readUInt32LE(centralOffset) !== 0x02014b50) {
            throw new Error('The sticker archive has a damaged file index');
        }

        const flags = buffer.readUInt16LE(centralOffset + 8);
        const compressionMethod = buffer.readUInt16LE(centralOffset + 10);
        const compressedSize = buffer.readUInt32LE(centralOffset + 20);
        const uncompressedSize = buffer.readUInt32LE(centralOffset + 24);
        const nameLength = buffer.readUInt16LE(centralOffset + 28);
        const extraLength = buffer.readUInt16LE(centralOffset + 30);
        const commentLength = buffer.readUInt16LE(centralOffset + 32);
        const localHeaderOffset = buffer.readUInt32LE(centralOffset + 42);
        const entryName = buffer.slice(centralOffset + 46, centralOffset + 46 + nameLength)
            .toString('utf8').replace(/\\/g, '/');
        centralOffset += 46 + nameLength + extraLength + commentLength;

        if (!STICKER_IMAGE_EXTENSION_RE.test(path.basename(entryName))) continue;
        if (flags & 0x1) throw new Error('Encrypted sticker archives are not supported');
        if (localHeaderOffset + 30 > buffer.length || buffer.readUInt32LE(localHeaderOffset) !== 0x04034b50) {
            throw new Error('The sticker archive has a damaged image entry');
        }

        const localNameLength = buffer.readUInt16LE(localHeaderOffset + 26);
        const localExtraLength = buffer.readUInt16LE(localHeaderOffset + 28);
        const dataOffset = localHeaderOffset + 30 + localNameLength + localExtraLength;
        let entryBuffer = buffer.slice(dataOffset, dataOffset + compressedSize);

        if (compressionMethod === 8) {
            entryBuffer = zlib.inflateRawSync(entryBuffer);
        } else if (compressionMethod !== 0) {
            throw new Error(`Unsupported sticker compression in ${path.basename(entryName)}`);
        }
        if (entryBuffer.length !== uncompressedSize) {
            throw new Error(`Sticker archive entry ${path.basename(entryName)} is incomplete`);
        }

        images.push({
            buffer: entryBuffer,
            fileName: path.basename(entryName),
            mimeType: mimeTypeForStickerFile(entryName, null)
        });
    }

    return images;
}

function formatReactions(reactionsArray) {
    if (!reactionsArray) return {};
    if (typeof reactionsArray === 'object' && !Array.isArray(reactionsArray)) {
        return reactionsArray;
    }
    if (!Array.isArray(reactionsArray)) return {};

    const reactionsMap = {};
    reactionsArray.forEach(reaction => {
        if (reaction.emoji) {
            if (!reactionsMap[reaction.emoji]) {
                reactionsMap[reaction.emoji] = [];
            }
            if (reaction.userId && !reactionsMap[reaction.emoji].includes(reaction.userId)) {
                reactionsMap[reaction.emoji].push(reaction.userId);
            }
        }
    });
    return reactionsMap;
}

// Rooms are the user-facing name for the legacy Channels feature. Room metadata
// stays in the channels collection; message content is relayed in memory only.
const ROOM_COLLECTION = 'channels';

// Shared by every channel/room handler: keep legacy keys and emit both the
// legacy `channel.*` event and the new `room.*` event with the same payload.
function broadcastRoomEventToMembers(roomDoc, eventTypes, payload, excludeUserId = null) {
    const events = Array.isArray(eventTypes) ? eventTypes : [eventTypes];
    if (!global.wsClients || !events.length) return;

    const { broadcastToUser } = require('../websocket/broadcast-utils.js');
    const memberIds = (roomDoc && roomDoc.members) || [];

    memberIds.forEach(memberId => {
        if (excludeUserId && memberId === excludeUserId) return;
        events.forEach(eventType => {
            broadcastToUser(global.wsClients, memberId, eventType, payload);
        });
    });
}

const app = express();

const envPath = path.join(__dirname, '../config/.env');
console.log(`[INFO] Loading .env from: ${envPath}`);
require('dotenv').config({ path: envPath });

const DEFAULT_MONGODB_HOST = process.env.MONGODB_HOST || '127.0.0.1';
const DEFAULT_MONGODB_PORT = process.env.PORT_MONGODB || '27017';
const DEFAULT_MONGODB_USER = process.env.MONGODB_USER || 'admin';
const DEFAULT_MONGODB_PASSWORD = process.env.MONGODB_PASSWORD || 'change_me';
const DEFAULT_MONGODB_DB = 'freetime';

const MONGODB_URI = process.env.MONGODB_URI || `mongodb://${DEFAULT_MONGODB_USER}:${DEFAULT_MONGODB_PASSWORD}@${DEFAULT_MONGODB_HOST}:${DEFAULT_MONGODB_PORT}/${DEFAULT_MONGODB_DB}?authSource=admin&retryWrites=true&w=majority`;
console.log(`[INFO] MongoDB URI configured: mongodb://${DEFAULT_MONGODB_USER}:****@${DEFAULT_MONGODB_HOST}:${DEFAULT_MONGODB_PORT}/${DEFAULT_MONGODB_DB}`);
const JWT_SECRET = process.env.JWT_SECRET || 'dev-jwt-secret-change-in-production';
const ADMIN_USERNAME = process.env.ADMIN_USERNAME || 'admin';
const ADMIN_PASSWORD = process.env.ADMIN_PASSWORD || 'SecurePass123!';
const SERVER_DOMAIN = process.env.DOMAIN || 'localhost';
const API_PORT = Number(process.env.PORT_API) || 8443;

const SSL_CERT_PATH = process.env.SSL_CERT || path.join(__dirname, '../certs/fullchain.pem');
const SSL_KEY_PATH = process.env.SSL_KEY || path.join(__dirname, '../certs/privkey.pem');
const LOCAL_SSL_CERT_PATH = path.join(__dirname, '../certs/fullchain.pem');
const LOCAL_SSL_KEY_PATH = path.join(__dirname, '../certs/privkey.pem');

console.log('[INFO] Environment values:');
console.log(` PORT_API=${process.env.PORT_API || '(unset)'}`);
console.log(` Resolved API_PORT=${API_PORT}`);
console.log(` SSL_CERT_PATH=${SSL_CERT_PATH}`);
console.log(` SSL_KEY_PATH=${SSL_KEY_PATH}`);

if (!process.env.JWT_SECRET) {
    console.warn('[WARN] JWT_SECRET not set in environment - using default development secret');
    console.warn('[WARN] CHANGE THIS IN PRODUCTION via environment variable JWT_SECRET');
} else {
    console.log('[OK] JWT_SECRET loaded from environment');
}

let sslOptions = null;
try {
    if (fs.existsSync(SSL_CERT_PATH) && fs.existsSync(SSL_KEY_PATH)) {
        sslOptions = {
            cert: fs.readFileSync(SSL_CERT_PATH, 'utf8'),
            key: fs.readFileSync(SSL_KEY_PATH, 'utf8')
        };
        console.log('[ HTTPS] SSL Certificates loaded from configured path:', {
            cert: SSL_CERT_PATH,
            key: SSL_KEY_PATH,
            status: 'READY'
        });
    } else if (SSL_CERT_PATH !== LOCAL_SSL_CERT_PATH && fs.existsSync(LOCAL_SSL_CERT_PATH) && fs.existsSync(LOCAL_SSL_KEY_PATH)) {
        sslOptions = {
            cert: fs.readFileSync(LOCAL_SSL_CERT_PATH, 'utf8'),
            key: fs.readFileSync(LOCAL_SSL_KEY_PATH, 'utf8')
        };
        console.warn('[ HTTPS] Configured SSL certificate path not found. Falling back to local certs:', {
            cert: LOCAL_SSL_CERT_PATH,
            key: LOCAL_SSL_KEY_PATH
        });
    } else {
        console.warn('[ HTTPS] SSL certificates not found at:', {
            cert: SSL_CERT_PATH,
            key: SSL_KEY_PATH
        });
        console.warn('[ HTTPS] To set up Let\'s Encrypt certificates, run on Debian server:');
        console.warn('[ HTTPS] 1. sudo apt install certbot -y');
        console.warn('[ HTTPS] 2. sudo certbot certonly --standalone -d your-domain.com');
        console.warn('[ HTTPS] 3. sudo chmod 644 /etc/letsencrypt/live/your-domain.com/privkey.pem');
        console.warn('[ HTTPS] Server will run in HTTP mode (not suitable for production)');
    }
} catch (err) {
    console.error('[ HTTPS] Failed to load SSL certificates:', err.message);
    console.warn('[ HTTPS] Server will run in HTTP mode');
}

if (!JWT_SECRET) {
    console.error('[ERROR] CRITICAL: JWT_SECRET not set in .env file!');
    console.error('[ERROR] Set JWT_SECRET before running in production');
    process.exit(1);
}

app.use(express.json({ limit: '50mb' }));
app.use(express.urlencoded({ limit: '50mb', extended: true }));

// Security hardening: NoSQL injection prevention + prototype pollution protection
const security = require('../middleware/security');
app.use(security.nosqlSanitize());
app.use(security.preventPrototypePollution());
app.use(security.securityHeaders());

app.use((req, res, next) => {
    res.set('Connection', 'keep-alive');
    res.set('Keep-Alive', 'timeout=65, max=100');
    next();
});

const upload = multer({
    dest: path.join(os.tmpdir(), 'freetime-uploads'),
    limits: {
        fileSize: 200 * 1024 * 1024,
        files: 10
    },
    fileFilter: (req, file, cb) => {
        const allowedTypes = [
            'image/jpeg', 'image/png', 'image/gif', 'image/webp', 'image/svg+xml',
            'video/mp4', 'video/webm', 'video/3gpp', 'video/quicktime',
            'audio/mp3', 'audio/wav', 'audio/ogg', 'audio/m4a', 'audio/mpeg',
            'application/pdf', 'text/plain', 'application/xml', 'text/xml',
            'application/zip', 'application/x-zip-compressed', 'application/msword',
            'application/vnd.openxmlformats-officedocument.wordprocessingml.document'
        ];

        if (allowedTypes.includes(file.mimetype) || file.mimetype.startsWith('image/') || file.mimetype.startsWith('video/') || file.mimetype.startsWith('audio/')) {
            cb(null, true);
        } else {
            cb(null, true);
        }
    }
});

// Sticker packs are small, many-image uploads. Keep them separate from the
// general 200 MB chat-media upload limits.
const stickerPackUpload = multer({
    dest: path.join(os.tmpdir(), 'freetime-uploads'),
    limits: {
        fileSize: MAX_STICKER_BYTES,
        files: MAX_STICKERS_PER_PACK
    }
}).any();

function getFileSizeLimit(mimeType) {
    const MEDIA_LIMIT = 200 * 1024 * 1024;
    const OTHER_LIMIT = 100 * 1024 * 1024;

    const imageTypes = ['image/jpeg', 'image/png', 'image/gif', 'image/webp'];
    const videoTypes = ['video/mp4', 'video/webm', 'video/3gpp', 'audio/mp3', 'audio/wav', 'audio/ogg', 'audio/m4a'];

    if (imageTypes.includes(mimeType) || videoTypes.includes(mimeType)) {
        return MEDIA_LIMIT;
    }

    return OTHER_LIMIT;
}

async function encryptMediaFile(fileData, mimeType, mediaId) {
    try {
        if (!fileData || fileData.length === 0) {
            throw new Error('File data is empty or null');
        }

        const crypto = require('crypto');

        const iv = crypto.randomBytes(16);

        const key = crypto.randomBytes(32);

        console.log(`[ENCRYPTION DETAIL] Encrypting ${mediaId}: input=${fileData.length} bytes, IV=${iv.length} bytes, key=${key.length} bytes`);

        const cipher = crypto.createCipheriv('aes-256-cbc', key, iv);

        let encryptedData = cipher.update(fileData);
        encryptedData = Buffer.concat([encryptedData, cipher.final()]);

        console.log(`[ENCRYPTION DETAIL] Encrypted ${mediaId}: output=${encryptedData.length} bytes`);

        const encryptedWithIv = Buffer.concat([iv, encryptedData]);

        return {
            encryptedData: encryptedWithIv,
            encryptionKey: key.toString('base64'),
            iv: iv.toString('base64')
        };
    } catch (err) {
        console.error(`[ENCRYPTION ERROR] Failed encrypting ${mediaId}:`, err.message);
        throw err;
    }
}

async function decryptMediaFile(encryptedData, encryptionKeyBase64) {
    try {
        const crypto = require('crypto');

        const key = Buffer.from(encryptionKeyBase64, 'base64');

        const iv = encryptedData.slice(0, 16);
        const ciphertext = encryptedData.slice(16);

        const decipher = crypto.createDecipheriv('aes-256-cbc', key, iv);

        let decrypted = decipher.update(ciphertext);
        decrypted = Buffer.concat([decrypted, decipher.final()]);

        return decrypted;
    } catch (err) {
        console.error('[ENCRYPTION] Error decrypting media:', err);
        throw err;
    }
}

function parseAllowedOrigins(allowedOriginsValue) {
    return allowedOriginsValue
        .split(',')
        .map(origin => origin.trim())
        .filter(origin => origin.length > 0)
        .map(origin => origin.replace(/\/+$/, ''));
}

function isAllowedOrigin(origin) {
    if (!origin) return false;
    const normalizedOrigin = origin.trim().replace(/\/+$/, '');
    return allowedOrigins.includes(normalizedOrigin) || allowedOrigins.includes('*');
}

const allowedOrigins = process.env.ALLOWED_ORIGINS ? parseAllowedOrigins(process.env.ALLOWED_ORIGINS) : [
    `https://${SERVER_DOMAIN}`,
    `https://${SERVER_DOMAIN}:8443`,
    'https://localhost',
    'https://localhost:3001',
    'https://localhost:8080',
    'https://localhost:9080',
    'http://localhost',
    'http://localhost:3001',
    'http://localhost:8080',
    'http://localhost:9080',
    'http://192.168.1.6',
    'http://192.168.1.6:3001',
    'http://192.168.1.6:8080',
    'http://192.168.1.6:9080',
    'https://192.168.1.6',
    'https://192.168.1.6:3001',
    'https://192.168.1.6:8080',
    'https://192.168.1.6:9080',
    'http://192.168.1.7',
    'http://192.168.1.7:3001',
    'http://192.168.1.7:8080',
    'http://192.168.1.7:9080',
    'https://192.168.1.7',
    'https://192.168.1.7:3001',
    'https://192.168.1.7:8080',
    'https://192.168.1.7:9080',
    'http://10.0.2.2',
    'http://10.0.2.2:80'
];

let transporter = null;
if (process.env.EMAIL_SERVICE && process.env.EMAIL_SERVICE !== 'disabled') {
    if (process.env.EMAIL_SERVICE === 'ethereal') {
        transporter = nodemailer.createTransport({
            host: 'smtp.ethereal.email',
            port: 587,
            secure: false,
            auth: {
                user: process.env.EMAIL_USER || 'ethereal.user@ethereal.email',
                pass: process.env.EMAIL_PASSWORD || 'ethereal.password'
            }
        });
    } else {
        transporter = nodemailer.createTransport({
            service: process.env.EMAIL_SERVICE,
            auth: {
                user: process.env.EMAIL_USER,
                pass: process.env.EMAIL_PASSWORD
            }
        });
    }
} else {
    console.log('[WARN] Email service disabled - users will rely on authenticator app with backup codes');
}

if (transporter) {
    transporter.verify((error, success) => {
        if (error) {
            console.error('[ERROR] Email service error:', error.message);
            console.log('[WARN] Users will need backup codes for account recovery');
        } else {
            console.log('[OK] Email service ready for 2FA verification');
        }
    });
} else {
    console.log('[OK] Using authenticator app + backup codes for 2FA');
}

app.use((req, res, next) => {
    const origin = req.headers.origin;

    if (!origin || isAllowedOrigin(origin)) {
        res.header('Access-Control-Allow-Origin', origin || '*');
    } else {
        console.log(`[WARN] Requesting origin not in whitelist: ${origin}`);
        res.header('Access-Control-Allow-Origin', origin);
    }

    res.header('Access-Control-Allow-Methods', 'GET, POST, PUT, DELETE, OPTIONS, PATCH');
    res.header('Access-Control-Allow-Headers', 'Content-Type, Authorization, X-Requested-With, Accept, Origin, X-CSRF-Token');
    res.header('Access-Control-Allow-Credentials', 'true');
    res.header('Access-Control-Max-Age', '3600');

    if (req.method === 'OPTIONS') {
        res.sendStatus(200);
        return;
    }
    next();
});

app.use(cors({
    origin: (origin, callback) => {
        if (!origin || isAllowedOrigin(origin)) {
            callback(null, true);
        } else {
            console.warn(`CORS blocked origin: ${origin}`);
            callback(new Error('CORS policy: Origin not allowed'));
        }
    },
    credentials: true,
    methods: ['GET', 'POST', 'PUT', 'DELETE', 'OPTIONS', 'PATCH'],
    allowedHeaders: ['Content-Type', 'Authorization', 'X-Requested-With', 'Accept', 'Origin'],
    preflightContinue: true,
    maxAge: 3600
}));

app.use((req, res, next) => {
    if (req.path.includes('socket.io') || req.path.includes('/api/socket.io')) {
        console.log(`[SOCKET.IO REQUEST] ${req.method} ${req.path}`);
        console.log(' -  Headers:', {
            contentType: req.get('content-type'),
            host: req.get('host'),
            userAgent: req.get('user-agent')?.substring(0, 50),
            origin: req.get('origin')
        });
        if (req.query) console.log(' -  Query:', req.query);
    }

    const originalSend = res.send;
    const originalJson = res.json;

    res.send = function(data) {
        if (req.path.includes('socket.io')) {
            console.log(`[SOCKET.IO RESPONSE] ${req.method} ${req.path} => Status: ${res.statusCode}`);
        }
        return originalSend.call(this, data);
    };

    res.json = function(data) {
        if (req.path.includes('socket.io')) {
            console.log(`[SOCKET.IO JSON] ${req.method} ${req.path} => Status: ${res.statusCode}`);
        }
        return originalJson.call(this, data);
    };

    next();
});

const AUTH_ATTEMPT_WINDOW_MS = 10 * 1000;
const MAX_AUTH_ATTEMPTS_PER_WINDOW = 30;
const LOGIN_COOLDOWN_MS = 30 * 1000;

function createAttemptLimiter({
    scope,
    max = MAX_AUTH_ATTEMPTS_PER_WINDOW,
    windowMs = AUTH_ATTEMPT_WINDOW_MS,
    cooldownMs = 0,
    message = 'Too many attempts. Try again in {seconds}s.',
    skip
}) {
    const attemptsByKey = new Map();
    const blockedUntilByKey = new Map();

    function sendRateLimit(req, res, retryAfterMs, limitReached) {
        const seconds = Math.max(1, Math.ceil(retryAfterMs / 1000));
        res.set('Retry-After', String(seconds));
        return res.status(429).json({
            error: message.replace('{seconds}', String(seconds)),
            code: 'RATE_LIMITED',
            retryAfter: seconds,
            cooldownSeconds: cooldownMs > 0 ? Math.ceil(cooldownMs / 1000) : 0,
            attemptsRemaining: 0,
            limitReached: limitReached === true
        });
    }

    return function attemptLimiter(req, res, next) {
        if (skip && skip(req, res)) {
            return next();
        }

        const now = Date.now();
        const ip = req.ip || req.connection?.remoteAddress || req.socket?.remoteAddress || 'unknown';
        const key = `${scope}:${req.path}:${ip}`;
        const blockedUntil = blockedUntilByKey.get(key) || 0;

        if (blockedUntil > now) {
            return sendRateLimit(req, res, blockedUntil - now, true);
        }
        blockedUntilByKey.delete(key);

        const recentAttempts = (attemptsByKey.get(key) || [])
            .filter(timestamp => now - timestamp < windowMs);

        if (recentAttempts.length >= max) {
            return sendRateLimit(req, res, windowMs - (now - recentAttempts[0]), true);
        }

        recentAttempts.push(now);
        attemptsByKey.set(key, recentAttempts);

        req.attemptInfo = {
            scope,
            limit: max,
            attemptsMade: recentAttempts.length,
            attemptsRemaining: Math.max(0, max - recentAttempts.length),
            retryAfter: 0,
            cooldownSeconds: cooldownMs > 0 ? Math.ceil(cooldownMs / 1000) : 0
        };

        // Login gets an extra hard stop after the 30th attempt in the window.
        if (recentAttempts.length >= max && cooldownMs > 0) {
            blockedUntilByKey.set(key, now + cooldownMs);
            req.attemptInfo.retryAfter = Math.ceil(cooldownMs / 1000);
            req.attemptInfo.attemptsRemaining = 0;
        }

        next();
    };
}

function attemptErrorResponse(req, res, status, error, extra = {}) {
    const info = req.attemptInfo;
    if (info && info.retryAfter > 0) {
        res.set('Retry-After', String(info.retryAfter));
    }
    return res.status(status).json({
        error,
        ...(info ? {
            attemptsRemaining: info.attemptsRemaining,
            retryAfter: info.retryAfter,
            cooldownSeconds: info.cooldownSeconds
        } : {}),
        ...extra
    });
}

const loginLimiter = createAttemptLimiter({
    scope: 'login',
    cooldownMs: LOGIN_COOLDOWN_MS,
    message: 'Too many login attempts. Try again in {seconds}s.',
    // Admin login stays outside this limiter so the local admin panel keeps working.
    skip: (req) => req.path === '/api/admin/login'
});

function detectSuspiciousActivity(userAgent, deviceFingerprint) {
    const reasons = [];

    const botPatterns = [
        /bot/i, /crawler/i, /spider/i, /scraper/i,
        /curl/i, /wget/i, /python/i, /java/i,
        /postman/i, /insomnia/i, /httpie/i
    ];

    if (botPatterns.some(pattern => pattern.test(userAgent))) {
        reasons.push('Bot-like user agent detected');
    }

    if (deviceFingerprint) {
        if (deviceFingerprint.buildFingerprint && (
            deviceFingerprint.buildFingerprint.toLowerCase().includes('test-keys')
        )) {
            reasons.push('Test/development build detected');
        }
    }

    return {
        isBot: reasons.length > 0,
        reasons: reasons,
        reason: reasons.join(', ')
    };
}

const signupLimiter = rateLimit({
    windowMs: 60 * 60 * 1000,
    max: 3,
    message: { error: 'Too many signup attempts. Please try again later.' },
    standardHeaders: true,
    legacyHeaders: false
});

const twoFactorLimiter = createAttemptLimiter({
    scope: '2fa',
    message: 'Too many verification attempts. Try again in {seconds}s.'
});

const passwordResetLimiter = createAttemptLimiter({
    scope: '2fa-recovery',
    message: 'Too many recovery attempts. Try again in {seconds}s.'
});

const REQUEST_TIMEOUT_MS = process.env.REQUEST_TIMEOUT_MS || 30000;

app.use((req, res, next) => {
    req.setTimeout(REQUEST_TIMEOUT_MS, () => {
        console.warn(`Request timeout: ${req.method} ${req.path}`);
        res.status(408).json({ error: 'Request timeout' });
    });
    next();
});

// Public health probes and the GitHub APK redirect do not need the database.
const HEALTH_CHECK_ROUTES = ['/health', '/api/health', '/health/live', '/api/gifs/trending', '/api/gifs/search', '/download/android'];

app.use((req, res, next) => {
    if (HEALTH_CHECK_ROUTES.includes(req.path)) {
        return next();
    }

    if (!dbConnection) {
        return res.status(503).json({
            error: 'Service unavailable',
            message: 'Database is initializing. Please try again in a moment.',
            retry: true
        });
    }
    next();
});

let dbManager = null;
let dbConnection = null;

async function initializeDatabase() {
    try {
        dbManager = new DatabaseConnectionManager(MONGODB_URI, {
            maxPoolSize: 50,
            minPoolSize: 10,
            maxRetries: 3,
            healthCheckIntervalMs: 30000,
            enableHealthCheck: true
        });

        await dbManager.initialize();

        dbConnection = {
            collection: (name) => {
                if (!dbManager.isConnected) throw new Error('Database not connected');
                return dbManager.getCollection(name);
            },
            getDatabase: () => dbManager.getDatabase(),
            get isConnected() { return dbManager.isConnected; }
        };

        // Socket.IO runs in this process and needs the same handle to keep
        // presence (isOnline/lastActivityAt) in step with live connections.
        global.dbConnection = dbConnection;

        // Clear presence flags nothing backs any more. A client that is killed
        // (or a server restart mid-session) never sends a disconnect, so
        // without this sweep those accounts stay green indefinitely - both in
        // the admin panel and in every legacy code path that reads the flag.
        if (global._presenceSweepInterval) clearInterval(global._presenceSweepInterval);
        global._presenceSweepInterval = setInterval(async () => {
            try {
                if (!dbConnection?.isConnected) return;
                const now = Date.now();
                const flagged = await dbConnection.collection('users')
                    .find({ isOnline: true }, { projection: { id: 1, lastActivityAt: 1, lastLogin: 1 } })
                    .toArray();
                for (const user of flagged) {
                    const last = lastActivityMs(user);
                    const stale = last === null || (now - last) > PRESENCE_WINDOW_MS;
                    if (stale && !hasLiveSocket(user.id)) {
                        await dbConnection.collection('users').updateOne(
                            { id: user.id },
                            { $set: { isOnline: false } }
                        );
                    }
                }
            } catch (err) {
                if (!/topology|connection/i.test(err.message || '')) {
                    console.warn('[WARN] Presence sweep failed:', err.message);
                }
            }
        }, 60 * 1000);
        global._presenceSweepInterval.unref?.();

        console.log('[OK] Database connected with resilience layer (connection pooling, health checks, auto-retry)');

        try {
            const PushNotificationManager = require('../services/PushNotificationManager');
            pushNotificationManager = new PushNotificationManager(dbConnection, admin);
            console.log('[OK] PushNotificationManager initialized');
        } catch (pnErr) {
            console.warn('[WARN] PushNotificationManager init failed, using sendPushNotification fallback:', pnErr.message);
            pushNotificationManager = null;
        }

        if (!global.sessionManager) {
            global.sessionManager = new SessionManager(dbConnection, global.socketIoServer, JWT_SECRET);
        }

        await initializeIndexes();

        // Message content is owned by devices; no message migration runs.

        return;
    } catch (err) {
        console.error('[ERROR] Database initialization failed:', err.message);
        console.error('[ERROR] Ensure MongoDB is running on Debian server:', `${DEFAULT_MONGODB_HOST}:${DEFAULT_MONGODB_PORT}`);
        console.error('[ERROR] MongoDB URI:', MONGODB_URI.replace(DEFAULT_MONGODB_PASSWORD, '****'));
        dbConnection = null;
        dbManager = null;
        global.dbConnection = null;
        throw err;
    }
}

async function connectDB() {
    return initializeDatabase();
}

async function initializeIndexes() {
    try {
        const usersCol = dbConnection.collection('users');
        const peersCol = dbConnection.collection('peers');
        const logsCol = dbConnection.collection('logs');
        const friendRequestsCol = dbConnection.collection('friendRequests');
        const friendsCol = dbConnection.collection('friends');
        const blockedUsersCol = dbConnection.collection('blockedUsers');
        const callsCol = dbConnection.collection('calls');

        await usersCol.createIndex({ id: 1 }, { unique: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Users index failed:', err.message);
        });
        await usersCol.createIndex({ username: 1 }, { unique: true, sparse: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Username index failed:', err.message);
        });
        await usersCol.createIndex({ email: 1 }, { unique: true, sparse: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Email index failed:', err.message);
        });
        await usersCol.createIndex({ publicTag: 1 }, { unique: true, sparse: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] PublicTag index failed:', err.message);
        });
        await usersCol.createIndex({ 'signupMetadata.ipAddress': 1, createdAt: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Rate limiting index failed:', err.message);
        });
        await usersCol.createIndex({ 'profile.interests': 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Interests index failed:', err.message);
        });

        await peersCol.createIndex({ id: 1 }, { unique: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Peers index failed:', err.message);
        });
        await peersCol.createIndex({ name: 1 }, { unique: true, sparse: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Peer name index failed:', err.message);
        });

        await friendRequestsCol.createIndex({ id: 1 }, { unique: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Friend requests index failed:', err.message);
        });
        await friendRequestsCol.createIndex({ senderId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] SenderId index failed:', err.message);
        });
        await friendRequestsCol.createIndex({ recipientId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] RecipientId index failed:', err.message);
        });
        await friendRequestsCol.createIndex({ status: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Status index failed:', err.message);
        });
        await friendRequestsCol.createIndex({ createdAt: -1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] CreatedAt index failed:', err.message);
        });

        await friendsCol.createIndex({ id: 1 }, { unique: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Friends index failed:', err.message);
        });
        await friendsCol.createIndex({ userId1: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] UserId1 index failed:', err.message);
        });
        await friendsCol.createIndex({ userId2: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] UserId2 index failed:', err.message);
        });

        await blockedUsersCol.createIndex({ id: 1 }, { unique: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Blocked users index failed:', err.message);
        });
        await blockedUsersCol.createIndex({ userId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] BlockedUsers userId index failed:', err.message);
        });
        await blockedUsersCol.createIndex({ blockedUserId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] BlockedUserId index failed:', err.message);
        });

        // No message indexes: messages live only on devices and in the relay.

        try {
            const badCallsCount = await callsCol.deleteMany({ id: null });
            if (badCallsCount.deletedCount > 0) {
                console.warn(`[CLEANUP] Deleted ${badCallsCount.deletedCount} calls records with null id field`);
            }

            const missingIdCount = await callsCol.deleteMany({ id: { $exists: false } });
            if (missingIdCount.deletedCount > 0) {
                console.warn(`[CLEANUP] Deleted ${missingIdCount.deletedCount} calls records with missing id field`);
            }
        } catch (cleanupErr) {
            console.warn('[CLEANUP] Failed to clean up bad calls data:', cleanupErr.message);
        }

        await callsCol.createIndex({ id: 1 }, { unique: true, sparse: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Calls index failed:', err.message);
        });
        await callsCol.createIndex({ callerId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] CallerId index failed:', err.message);
        });
        await callsCol.createIndex({ recipientId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Calls recipientId index failed:', err.message);
        });
        await callsCol.createIndex({ status: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Calls status index failed:', err.message);
        });
        await callsCol.createIndex({ createdAt: -1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Calls createdAt index failed:', err.message);
        });

        await logsCol.createIndex({ timestamp: -1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Logs index failed:', err.message);
        });

        const mediaDownloadReqCol = dbConnection.collection('mediaDownloadRequests');
        await mediaDownloadReqCol.createIndex({ id: 1 }, { unique: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] MediaDownloadRequests index failed:', err.message);
        });
        await mediaDownloadReqCol.createIndex({ mediaId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] MediaId index failed:', err.message);
        });
        await mediaDownloadReqCol.createIndex({ requesterId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] RequesterId index failed:', err.message);
        });
        await mediaDownloadReqCol.createIndex({ status: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Download status index failed:', err.message);
        });
        await mediaDownloadReqCol.createIndex({ expiresAt: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] ExpiresAt index failed:', err.message);
        });
        await mediaDownloadReqCol.createIndex({ createdAt: 1 }, { expireAfterSeconds: 86400 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Download TTL index failed:', err.message);
        });

        const chatMediaCol = dbConnection.collection('chatMedia');
        await chatMediaCol.createIndex({ id: 1 }, { unique: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] ChatMedia id index failed:', err.message);
        });
        await chatMediaCol.createIndex({ senderId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] ChatMedia senderId index failed:', err.message);
        });
        await chatMediaCol.createIndex({ recipientId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] ChatMedia recipientId index failed:', err.message);
        });
        await chatMediaCol.createIndex({ uploadedAt: -1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] ChatMedia uploadedAt index failed:', err.message);
        });
        await chatMediaCol.createIndex({ expiresAt: 1 }, { expireAfterSeconds: 0 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] ChatMedia TTL index failed:', err.message);
        });

        const groupVotesCol = dbConnection.collection('groupDeletionVotes');
        await groupVotesCol.createIndex({ id: 1 }, { unique: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] GroupVotes index failed:', err.message);
        });
        await groupVotesCol.createIndex({ groupId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] GroupId index failed:', err.message);
        });
        await groupVotesCol.createIndex({ status: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Vote status index failed:', err.message);
        });
        await groupVotesCol.createIndex({ createdAt: -1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Votes createdAt index failed:', err.message);
        });
        await groupVotesCol.createIndex({ groupId: 1, status: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Votes compound index failed:', err.message);
        });

        const clearHistoryVotesCol = dbConnection.collection('clearHistoryVotes');
        await clearHistoryVotesCol.createIndex({ id: 1 }, { unique: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] ClearHistoryVotes index failed:', err.message);
        });
        await clearHistoryVotesCol.createIndex({ groupId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] ClearHistoryVotes groupId index failed:', err.message);
        });
        await clearHistoryVotesCol.createIndex({ status: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] ClearHistoryVotes status index failed:', err.message);
        });
        await clearHistoryVotesCol.createIndex({ groupId: 1, status: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] ClearHistoryVotes compound index failed:', err.message);
        });
        await clearHistoryVotesCol.createIndex({ expiresAt: 1 }, { expireAfterSeconds: 0 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] ClearHistoryVotes TTL index failed:', err.message);
        });

        const syncCodesCol = dbConnection.collection('syncCodes');
        await syncCodesCol.createIndex({ code: 1 }, { unique: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] SyncCodes code index failed:', err.message);
        });
        await syncCodesCol.createIndex({ userId: 1, status: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] SyncCodes user index failed:', err.message);
        });
        await syncCodesCol.createIndex({ expiresAt: 1 }, { expireAfterSeconds: 0 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] SyncCodes TTL index failed:', err.message);
        });

        const roomsCol = dbConnection.collection(ROOM_COLLECTION);
        await roomsCol.createIndex({ id: 1 }, { unique: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Rooms index failed:', err.message);
        });
        await roomsCol.createIndex({ members: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Rooms members index failed:', err.message);
        });
        await roomsCol.createIndex({ adminMembers: 1 }).catch(() => {});

        await usersCol.createIndex({ username: 'text', displayName: 'text' }).catch(() => {});

        await friendRequestsCol.createIndex({ createdAt: 1 }, { expireAfterSeconds: 2592000 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] FriendRequests TTL index failed:', err.message);
        });

        const stickerPacksCol = dbConnection.collection('stickerPacks');
        await stickerPacksCol.createIndex({ id: 1 }, { unique: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] StickerPacks id index failed:', err.message);
        });
        await stickerPacksCol.createIndex({ isActive: 1, createdAt: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] StickerPacks active index failed:', err.message);
        });

        const stickersCol = dbConnection.collection('stickers');
        await stickersCol.createIndex({ id: 1 }, { unique: true }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Stickers id index failed:', err.message);
        });
        await stickersCol.createIndex({ packId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Stickers packId index failed:', err.message);
        });
        await stickersCol.createIndex({ mediaId: 1 }).catch(err => {
            if (err.code !== 48) console.warn('[WARN] Stickers mediaId index failed:', err.message);
        });

        console.log('[OK] Database indexes initialized');
    } catch (err) {
        console.error('[WARN] Index initialization warning:', err.message);
    }
}

const logsDir = path.join(__dirname, '../logs');
if (!fs.existsSync(logsDir)) fs.mkdirSync(logsDir, { recursive: true });

async function logEvent(type, message, userId = null, metadata = {}) {
    const logEntry = {
        id: uuidv4(),
        type,
        message,
        userId,
        timestamp: new Date(),
        metadata
    };

    try {
        if (!dbConnection) {
            const logFile = path.join(logsDir, 'admin-events.log');
            const logText = `[${new Date().toISOString()}] ${type.toUpperCase()}: ${message}\n`;
            fs.appendFileSync(logFile, logText);
            return;
        }

        await dbConnection.collection('logs').insertOne(logEntry);

        const logFile = path.join(logsDir, 'admin-events.log');
        const logText = `[${new Date().toISOString()}] ${type.toUpperCase()}: ${message}\n`;
        fs.appendFileSync(logFile, logText);
    } catch (err) {
        const logFile = path.join(logsDir, 'admin-events.log');
        const logText = `[${new Date().toISOString()}] ${type.toUpperCase()}: ${message}\n`;
        fs.appendFileSync(logFile, logText);
        console.error(`Log error for type '${type}':`, err);
    }
}

function generateVerificationCode(length = 6) {
    const digits = '0123456789';
    let code = '';
    for (let i = 0; i < length; i++) {
        code += digits.charAt(Math.floor(Math.random() * digits.length));
    }
    return code;
}

function generateBackupCodes(count = 10) {
    const codes = [];
    for (let i = 0; i < count; i++) {
        const code = crypto.randomBytes(4).toString('hex').toUpperCase();
        codes.push(code);
    }
    return codes;
}

function validateAndSanitize(input, type = 'string', options = {}) {
    if (!input) return null;

    const {
        minLength = 1,
        maxLength = 10000,
        allowedChars = null,
        required = false
    } = options;

    const trimmed = String(input).trim();

    if (required && !trimmed) {
        throw new Error(`${type} is required`);
    }

    if (trimmed.length < minLength || trimmed.length > maxLength) {
        throw new Error(`${type} must be between ${minLength} and ${maxLength} characters`);
    }

    if (allowedChars && !new RegExp(`^[${allowedChars}]+$`).test(trimmed)) {
        throw new Error(`${type} contains invalid characters`);
    }

    return trimmed;
}

async function executeWithTransaction(callback) {
    try {
        if (dbConnection && dbConnection.client && dbConnection.client.topology &&
            (dbConnection.client.topology.description.type === 'ReplicaSetWithPrimary' ||
             dbConnection.client.topology.description.type === 'Sharded')) {
            const session = dbConnection.client.startSession();
            try {
                await session.withTransaction(async () => {
                    return await callback(session);
                });
            } finally {
                await session.endSession();
            }
        } else {
            console.warn('[WARN] MongoDB transactions not available (requires replica set). Executing without transaction.');
            return await callback(null);
        }
    } catch (err) {
        console.error('Transaction error:', err);
        throw err;
    }
}

async function sendVerificationEmail(email, verificationCode, username) {
    if (!transporter) {
        console.log('[WARN] Email service disabled - skipping verification email');
        return true;
    }

    try {
        const mailOptions = {
            from: `${process.env.EMAIL_FROM_NAME} <${process.env.EMAIL_FROM_ADDRESS}>`,
            to: email,
            subject: 'FreeTime - Email Verification Code',
            html: `
                <div style="font-family: Arial, sans-serif; max-width: 600px; margin: 0 auto;">
                    <div style="background: linear-gradient(135deg, #667eea 0%, #764ba2 100%); padding: 20px; border-radius: 10px; color: white;">
                        <h2 style="margin: 0;">Welcome to FreeTime, ${username}!</h2>
                    </div>
                    <div style="padding: 20px; background: #f9f9f9; border-radius: 10px; margin-top: 10px;">
                        <p>Your email verification code is:</p>
                        <div style="background: white; padding: 15px; border-radius: 5px; text-align: center; margin: 20px 0;">
                            <h3 style="font-size: 32px; letter-spacing: 5px; margin: 0; color: #667eea; font-family: monospace;">
                                ${verificationCode}
                            </h3>
                        </div>
                        <p style="color: #666;">This code will expire in 10 minutes.</p>
                        <p style="color: #666; font-size: 12px;">If you didn't request this code, please ignore this email.</p>
                    </div>
                    <div style="text-align: center; color: #999; font-size: 12px; margin-top: 20px;">
                        <p>© 2026 FreeTime. All rights reserved.</p>
                    </div>
                </div>
            `
        };

        const sendSuccess = await transporter.sendMail(mailOptions);
        console.log('[OK] Verification email sent to:', email);
        return true;
    } catch (error) {
        console.error('[ERROR] Email send error:', error);
        return false;
    }
}

async function sendAuthenticatorSetupEmail(email, username, qrCodeDataUrl) {
    if (!transporter) {
        console.log('[WARN] Email service disabled - skipping authenticator setup email');
        console.log(`[INFO] User can scan QR code directly from app`);
        return true;
    }

    try {
        const mailOptions = {
            from: `${process.env.EMAIL_FROM_NAME} <${process.env.EMAIL_FROM_ADDRESS}>`,
            to: email,
            subject: 'FreeTime - Setup Two-Factor Authentication',
            html: `
                <div style="font-family: Arial, sans-serif; max-width: 600px; margin: 0 auto;">
                    <div style="background: linear-gradient(135deg, #667eea 0%, #764ba2 100%); padding: 20px; border-radius: 10px; color: white;">
                        <h2 style="margin: 0;">Two-Factor Authentication Setup</h2>
                    </div>
                    <div style="padding: 20px; background: #f9f9f9; border-radius: 10px; margin-top: 10px;">
                        <p>Hi ${username},</p>
                        <p>Scan this QR code with your authenticator app (Google Authenticator, Microsoft Authenticator, Authy, etc.):</p>
                        <div style="text-align: center; margin: 20px 0;">
                            <img src="${qrCodeDataUrl}" alt="QR Code" style="max-width: 300px; border: 2px solid #667eea; padding: 10px; border-radius: 5px;">
                        </div>
                        <p style="color: #666;">After scanning, enter the 6-digit code from your authenticator app to complete setup.</p>
                        <p style="color: #999; font-size: 12px;">Keep your backup codes in a safe place. You'll need them if you lose access to your authenticator.</p>
                    </div>
                </div>
            `
        };

        const sendSuccess = await transporter.sendMail(mailOptions);
        console.log('[OK] Authenticator setup email sent to:', email);
        return true;
    } catch (error) {
        console.error('[ERROR] Email send error:', error);
        return false;
    }
}

async function sendBackupCodesEmail(email, username, backupCodes) {
    if (!transporter) {
        console.log('[WARN] Email service disabled - not sending backup codes via email');
        return true;
    }

    try {
        const codesHtml = backupCodes
            .map((code, index) => `<div style="padding: 5px 0;">${index + 1}. <code style="font-family: monospace; background: white; padding: 3px 8px; border-radius: 3px;">${code}</code></div>`)
            .join('');

        const mailOptions = {
            from: `${process.env.EMAIL_FROM_NAME} <${process.env.EMAIL_FROM_ADDRESS}>`,
            to: email,
            subject: 'FreeTime - Backup Codes for Two-Factor Authentication',
            html: `
                <div style="font-family: Arial, sans-serif; max-width: 600px; margin: 0 auto;">
                    <div style="background: linear-gradient(135deg, #667eea 0%, #764ba2 100%); padding: 20px; border-radius: 10px; color: white;">
                        <h2 style="margin: 0;">Your Backup Codes</h2>
                    </div>
                    <div style="padding: 20px; background: #f9f9f9; border-radius: 10px; margin-top: 10px;">
                        <p style="color: #d32f2f; font-weight: bold;">[WARN] Important: Save these codes in a safe place!</p>
                        <p>Each code can be used once if you lose access to your authenticator app:</p>
                        <div style="background: white; padding: 15px; border-radius: 5px; margin: 20px 0; font-size: 13px;">
                            ${codesHtml}
                        </div>
                        <p style="color: #666; font-size: 12px;">Do not share these codes with anyone. Store them securely.</p>
                    </div>
                </div>
            `
        };

        const sendSuccess = await transporter.sendMail(mailOptions);
        console.log('[OK] Backup codes email sent to:', email);
        return true;
    } catch (error) {
        console.error('[ERROR] Email send error:', error);
        return false;
    }
}

async function verifyToken(req, res, next) {
    const token = req.headers.authorization?.replace('Bearer ', '');

    if (!token) {
        console.warn('[AUTH] No token provided in Authorization header');
        return res.status(401).json({ error: 'No token provided' });
    }

    try {
        let decoded;
        try {
            decoded = jwt.verify(token, JWT_SECRET);
        } catch (jwtErr) {
            console.warn(`[AUTH] JWT verification failed: ${jwtErr.message}`);
            return res.status(401).json({ error: 'Invalid token', details: jwtErr.message });
        }

        const userId = decoded.userId || decoded.id;
        if (!userId && decoded.role !== 'ADMIN') {
            console.warn('[AUTH] Token missing userId/id and not an admin token');
            return res.status(401).json({ error: 'Invalid token: missing userId' });
        }

        // same-platform sessions block each other; different platforms may coexist
        if (userId && decoded.deviceId && dbConnection && global.sessionManager) {
            try {
                const requestingPlatform = await global.sessionManager.getPlatformForDevice(userId, decoded.deviceId);
                if (requestingPlatform) {
                    const samePlatformActive = await global.sessionManager.isSamePlatformActive(userId, decoded.deviceId, requestingPlatform);
                    if (samePlatformActive) {
                        console.warn(`[AUTH] Same-platform session active for user ${userId} (platform=${requestingPlatform}, device=${samePlatformActive.deviceName}): token=${decoded.deviceId}`);
                        return res.status(401).json({
                            error: 'Token invalid for this device',
                            code: 'CONCURRENT_SESSION_ACTIVE',
                            message: `This account is already in use on another ${requestingPlatform} device (${samePlatformActive.deviceName}).`
                        });
                    }
                    await dbConnection.collection('users').updateOne(
                        { id: userId },
                        { $set: { currentDeviceId: decoded.deviceId } }
                    );
                    await dbConnection.collection('activeSessions').updateOne(
                        { userId: userId, deviceId: decoded.deviceId },
                        { $set: { lastActivityTime: new Date() } }
                    );
                }
            } catch (dbErr) {
                console.error('[AUTH] Database error checking device ID:', dbErr.message);
            }
        }

        req.user = decoded;
        if (!req.user.userId && req.user.id) {
            req.user.userId = req.user.id;
        }

        // restore the role from the database when the token does not carry one
        // (older tokens were issued without a role claim)
        if (!req.user.role && req.user.userId && dbConnection) {
            try {
                const userDoc = await dbConnection.collection('users').findOne(
                    { id: req.user.userId },
                    { projection: { role: 1 } }
                );
                if (userDoc?.role) {
                    req.user.role = userDoc.role;
                }
            } catch (roleErr) {
                console.warn('[AUTH] Failed to restore role from database:', roleErr.message);
            }
        }

        if (userId && dbConnection) {
            // Activity is refreshed on every call, but "online" is not: a
            // background poll (the mobile app does one every 30s) used to pin
            // an account green forever, and the flag it left behind survived
            // even a crashed client. Only a live socket means online here.
            const updates = { lastActivityAt: new Date() };
            if (hasLiveSocket(userId) || !global.wsUserMap) {
                updates.isOnline = true;
            }
            dbConnection.collection('users').updateOne(
                { id: userId },
                { $set: updates }
            ).catch(err => console.error('[AUTH] Failed to update user activity:', err.message));
        }

        next();
    } catch (err) {
        console.error('[AUTH] Unexpected error in verifyToken:', err.message);
        res.status(401).json({ error: 'Authentication failed', details: err.message });
    }
}

// protects admin-only endpoints: the verified account must have the ADMIN role
function requireAdmin(req, res, next) {
    const role = String(req.user?.role || '').toUpperCase();
    if (!req.user || role !== 'ADMIN') {
        console.warn(`[AUTH] Admin-only endpoint rejected for user ${req.user?.userId || req.user?.username || 'unknown'} (role=${req.user?.role || 'none'})`);
        return res.status(403).json({ error: 'Admin access required' });
    }
    next();
}

app.get('/health', (req, res) => {
    try {
        const uptime = process.uptime();
        res.status(dbConnection ? 200 : 503).json({
            status: dbConnection ? 'healthy' : 'degraded',
            uptime: uptime,
            database: dbConnection ? 'connected' : 'disconnected',
            timestamp: new Date()
        });
    } catch (err) {
        res.status(503).json({ status: 'unhealthy', error: err.message });
    }
});

app.get('/api/health', (req, res) => {
    try {
        const uptime = process.uptime();
        res.status(dbConnection ? 200 : 503).json({
            status: dbConnection ? 'healthy' : 'degraded',
            uptime: uptime,
            database: dbConnection ? 'connected' : 'disconnected',
            timestamp: new Date()
        });
    } catch (err) {
        res.status(503).json({ status: 'unhealthy', error: err.message });
    }
});

app.get('/health/live', (req, res) => {
    res.status(200).json({ status: 'alive', timestamp: new Date() });
});

app.get('/health/ready', (req, res) => {
    const isReady = dbConnection !== null;
    res.status(isReady ? 200 : 503).json({
        status: isReady ? 'ready' : 'not_ready',
        timestamp: new Date()
    });
});

app.get('/api/token/verify', verifyToken, (req, res) => {
    try {
        res.json({
            success: true,
            token_valid: true,
            decoded: {
                userId: req.user?.userId,
                username: req.user?.username,
                twoFaRequired: req.user?.twoFaRequired,
                deviceId: req.user?.deviceId,
                iat: req.user?.iat,
                exp: req.user?.exp
            },
            message: 'Token is valid and was successfully decoded',
            timestamp: new Date()
        });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/socket.io/test', (req, res) => {
    console.log('[DIAG] Socket.IO test endpoint called by client');
    try {
        const socketIoStatus = {
            timestamp: new Date().toISOString(),
            socketIoInitialized: !!global.socketIoServer,
            socketIoServer: !!global.socketIoServer,
            globalIo: !!global.io,
            wsClientsMap: !!global.wsClients,
            wsUserMap: !!global.wsUserMap,
            connectedClients: global.socketIoServer?.engine?.clientsCount || 0,
            socketIoEngine: {
                initialized: !!global.socketIoServer?.engine,
                client_count: global.socketIoServer?.engine?.clientsCount || 0
            },
            services: {
                socketio: global.socketIoServer ? 'OK' : 'NOT_INITIALIZED',
                wsClients: global.wsClients ? 'OK' : 'NOT_INITIALIZED'
            },
            nodeVersion: process.version,
            socketIOVersion: require('socket.io/package.json').version,
            uptime: process.uptime(),
            message: 'Socket.IO diagnostic check'
        };

        const status = socketIoStatus.socketIoInitialized ? 200 : 503;
        console.log('[DIAG] Socket.IO test response:', socketIoStatus);
        res.status(status).json(socketIoStatus);
    } catch (err) {
        res.status(500).json({
            error: 'Socket.IO diagnostic error',
            message: err.message
        });
    }
});

app.get('/api/socket.io/engine-check', (req, res) => {
    console.log('[DIAG] Socket.IO engine check called');

    if (!global.socketIoServer) {
        console.error('[ERROR] Socket.IO server not initialized');
        return res.status(503).json({
            error: 'Socket.IO not initialized',
            timestamp: new Date().toISOString()
        });
    }

    try {
        const engineInfo = {
            haEngine: !!global.socketIoServer.engine,
            engineType: global.socketIoServer.engine?.constructor?.name || 'unknown',
            clientsConnected: global.socketIoServer.engine?.clientsCount || 0,
            transports: global.socketIoServer.transports || [],
            socketIoPath: global.socketIoServer.opts?.path || '/socket.io',
            allowUpgrades: global.socketIoServer.opts?.allowUpgrades,
            pingInterval: global.socketIoServer.opts?.pingInterval || 25000,
            pingTimeout: global.socketIoServer.opts?.pingTimeout || 60000,
            timestamp: new Date().toISOString()
        };

        console.log('[DIAG] Engine check response:', engineInfo);
        res.json(engineInfo);
    } catch (err) {
        console.error('[ERROR] Engine check failed:', err.message);
        res.status(500).json({
            error: 'Engine check failed',
            message: err.message,
            timestamp: new Date().toISOString()
        });
    }
});

app.get('/api/polling/test', (req, res) => {
    res.json({
        status: 'ok',
        message: 'HTTP polling endpoint is working',
        timestamp: new Date().toISOString(),
        serverInfo: {
            socketIoInitialized: !!global.socketIoServer,
            uptime: process.uptime(),
            databaseConnected: !!dbConnection
        }
    });
});

app.get('/api/diagnostic/signup', async (req, res) => {
    try {
        const diagnostic = {
            timestamp: new Date(),
            serverReady: dbConnection !== null,
            services: {
                database: dbConnection !== null ? 'OK' : 'FAILED',
                rateLimiter: signupLimiter ? 'OK' : 'FAILED'
            },
            config: {
                signupEnabled: true,
                twoFaRequired: true,
                twoFaMethods: ['authenticator'],
                passwordMinLength: 8,
                usernameMinLength: 3
            },
            message: 'Signup endpoint is operational',
            nextSteps: [
                'POST /api/signup with username, email, displayName, password, confirmPassword',
                'Server will respond with tempToken for 2FA setup',
                'Use tempToken with POST /api/setup-authenticator'
            ]
        };

        res.status(200).json(diagnostic);
    } catch (err) {
        res.status(500).json({
            timestamp: new Date(),
            error: 'Diagnostic check failed',
            details: err.message
        });
    }
});

async function requireFriendsForChat(res, userId, otherId) {
    if (!userId || !otherId) {
        res.status(400).json({ error: 'A recipient is required', success: false });
        return false;
    }
    if (await checkFriendStatus(userId, otherId) !== 'friends') {
        res.status(403).json({
            error: 'You can only chat with users on your friend list',
            success: false
        });
        return false;
    }
    return true;
}

async function checkFriendStatus(userId1, userId2) {
    if (!dbConnection || !dbConnection.collection) return 'not-friends';

    try {
        const friend = await dbConnection.collection('friends').findOne({
            $or: [
                { userId1, userId2 },
                { userId1: userId2, userId2: userId1 }
            ]
        });
        if (friend) return 'friends';

        const request = await dbConnection.collection('friendRequests').findOne({
            senderId: userId1,
            recipientId: userId2,
            status: 'pending'
        });
        if (request) return 'pending';

        const incomingRequest = await dbConnection.collection('friendRequests').findOne({
            senderId: userId2,
            recipientId: userId1,
            status: 'pending'
        });
        if (incomingRequest) return 'requested';

        return 'not-friends';
    } catch (err) {
        console.error('Error checking friend status:', err);
        return 'not-friends';
    }
}

// ---------------------------------------------------------------------------
// Presence
// ---------------------------------------------------------------------------
// ``isOnline`` is a stored flag that only a clean socket disconnect or logout
// clears, so a crashed/force-closed client leaves it true forever. Anything
// that answers "is this user online" must therefore be derived from the live
// socket table plus a freshness window - never read off the raw flag.
const PRESENCE_WINDOW_MS = 5 * 60 * 1000;

function lastActivityMs(user) {
    const raw = user && (user.lastActivityAt || user.lastLogin);
    if (!raw) return null;
    // Older records store lastLogin as an object ({ loginTime, deviceId }).
    const value = raw instanceof Date ? raw : (raw.loginTime || raw);
    const ms = new Date(value).getTime();
    return Number.isFinite(ms) ? ms : null;
}

function hasLiveSocket(userId) {
    if (!userId || !global.wsUserMap || typeof global.wsUserMap.get !== 'function') return false;
    const entry = global.wsUserMap.get(userId);
    if (!entry) return false;
    if (Array.isArray(entry)) return entry.length > 0;
    return true;
}

function isUserOnline(user, now = Date.now()) {
    if (!user) return false;
    // A connected socket is authoritative: the client is demonstrably there.
    if (user.id && hasLiveSocket(user.id)) return true;
    if (user.isOnline !== true) return false;
    const last = lastActivityMs(user);
    return last !== null && (now - last) < PRESENCE_WINDOW_MS;
}

function formatLastSeenFor(user, now = Date.now()) {
    const last = lastActivityMs(user);
    if (last === null) return 'Offline';
    const minutesAgo = Math.floor((now - last) / (60 * 1000));
    if (minutesAgo < 1) return 'Just now';
    if (minutesAgo < 60) return `${minutesAgo}m ago`;
    const hoursAgo = Math.floor(minutesAgo / 60);
    return hoursAgo < 24 ? `${hoursAgo}h ago` : 'Offline';
}

function userPresence(user, now = Date.now()) {
    const online = isUserOnline(user, now);
    return {
        isOnline: online,
        displayedStatus: online ? 'online' : 'offline',
        lastSeen: online ? 'Online now' : formatLastSeenFor(user, now)
    };
}

function canViewPrivateField(fieldPrivacySetting, viewerId, targetUserId, friendStatus) {
    if (viewerId === targetUserId) return true;

    if (fieldPrivacySetting === 'nobody') return false;
    if (fieldPrivacySetting === 'everyone') return true;
    if (fieldPrivacySetting === 'friends') return friendStatus === 'friends';

    return false;
}

// One canonical set of privacy fields, shared by the read/write endpoints and
// every route that redacts a profile. Older clients used profilePhoto /
// profileImage for the avatar rule; those aliases are accepted on write and
// normalised to `avatar` here.
const PRIVACY_SETTING_KEYS = [
    'lastSeen', 'onlineStatus', 'bio', 'aboutBio', 'calls', 'groups',
    'avatar', 'banner', 'badges', 'tags', 'status'
];
const PRIVACY_SETTING_VALUES = ['nobody', 'friends', 'everyone'];

function normalizePrivacySettings(raw, base = null) {
    const source = raw && typeof raw === 'object' ? raw : {};
    const previous = base && typeof base === 'object' ? base : {};
    const normalized = {};
    for (const key of PRIVACY_SETTING_KEYS) {
        let value = source[key];
        if (value === undefined && key === 'avatar') {
            value = source.profilePhoto !== undefined ? source.profilePhoto : source.profileImage;
        }
        if (value === undefined) value = previous[key];
        normalized[key] = PRIVACY_SETTING_VALUES.includes(value)
            ? value
            : (PRIVACY_SETTING_VALUES.includes(previous[key]) ? previous[key] : 'friends');
    }
    return normalized;
}

// Blocking is read from profile.blockedUsers in most routes but from the
// blockedUsers collection in others. Keep both in sync or a block (or unblock)
// silently applies in one place and not the other.
async function setUserBlock(userId, blockUserId, blocked) {
    await dbConnection.collection('users').updateOne(
        { id: userId },
        {
            [blocked ? '$addToSet' : '$pull']: { 'profile.blockedUsers': blockUserId },
            $set: { 'profile.lastUpdated': new Date(), updatedAt: new Date() }
        }
    );
    const blocks = dbConnection.collection('blockedUsers');
    if (blocked) {
        const existing = await blocks.findOne({ userId, blockedUserId: blockUserId });
        if (!existing) {
            await blocks.insertOne({
                id: uuidv4(),
                userId,
                blockedUserId: blockUserId,
                createdAt: new Date(),
                updatedAt: new Date()
            });
        }
    } else {
        await blocks.deleteMany({ userId, blockedUserId: blockUserId });
    }
}

async function getUserProfileRespectingPrivacy(user, requestUserId) {
    if (!user) return null;

    const targetUserId = user.id;
    const isOwnProfile = requestUserId === targetUserId;

    const friendStatus = isOwnProfile ? 'friends' : await checkFriendStatus(requestUserId, targetUserId);
    const settings = normalizePrivacySettings(user.profile?.privacySettings);
    const canView = (field) => canViewPrivateField(settings[field], requestUserId, targetUserId, friendStatus);
    const redactedFields = PRIVACY_SETTING_KEYS.filter((field) => !canView(field));

    const now = Date.now();
    const lastActivity = user.lastActivityAt ? new Date(user.lastActivityAt).getTime() : null;
    const isOnline = isUserOnline(user, now);

    function getLastSeen() {
        if (isOnline) return 'Online now';
        if (lastActivity) {
            const minutesAgo = Math.floor((now - lastActivity) / (60 * 1000));
            if (minutesAgo < 1) return 'Just now';
            if (minutesAgo < 60) return `${minutesAgo}m ago`;
            const hoursAgo = Math.floor(minutesAgo / 60);
            return hoursAgo < 24 ? `${hoursAgo}h ago` : 'Offline';
        }
        return 'Offline';
    }

    const response = {
        userId: user.id,
        username: user.username || 'Unknown',
        displayName: user.profile?.displayName || user.displayName || user.name || user.username || 'User',
        avatar: canView('avatar') ? (user.profile?.profileImageUrl || user.profile?.profileImage || user.avatar || null) : null,
        role: user.role || 'User',
        tags: canView('tags') ? (Array.isArray(user.profile?.tags) ? user.profile.tags : []) : [],
        badges: canView('badges') ? (Array.isArray(user.profile?.badges) ? user.profile.badges : []) : [],
        banner: canView('banner') ? (user.profile?.bannerUrl || null) : null,
        createdAt: user.createdAt ? user.createdAt.getTime() : Date.now(),
        redactedFields
    };

    if (isOwnProfile) {
        response.email = user.email || '';
    }

    response.bio = canView('bio') ? (user.profile?.bio || '') : '';
    response.aboutBio = canView('aboutBio') ? (user.profile?.aboutBio || user.profile?.bio || '') : '';

    response.isOnline = canView('onlineStatus') ? isOnline : false;
    response.actualOnlineStatus = response.isOnline ? 'online' : 'offline';
    response.lastSeen = canView('lastSeen') ? getLastSeen() : 'Hidden';
    response.status = canView('status') ? (user.profile?.status || 'Available') : 'Available';

    if (isOwnProfile) {
        response.privacySettings = settings;
    }

    response.friendStatus = friendStatus;

    return response;
}

app.post('/api/admin/login', async (req, res) => {
    const { username, password } = req.body;

    if (!username || !password) {
        return res.status(400).json({ error: 'Username and password required' });
    }

    try {
        console.log(`[DEBUG] Login attempt: username=${username}`);

        if (!JWT_SECRET) {
            console.error('[ERROR] JWT_SECRET not configured - cannot generate tokens');
            return res.status(503).json({
                error: 'Service unavailable',
                message: 'Authentication service not properly configured. Please contact administrator.'
            });
        }

        if (username === ADMIN_USERNAME && password === ADMIN_PASSWORD) {
            console.log(`[DEBUG] Admin credentials matched, generating token...`);

            let token;
            try {
                token = jwt.sign(
                    { username, role: 'ADMIN' },
                    JWT_SECRET,
                    { expiresIn: '24h' }
                );
                console.log(`[DEBUG] Token generated successfully (length: ${token.length})`);
            } catch (jwtErr) {
                console.error('[ERROR] JWT signing failed:', jwtErr.message);
                return res.status(500).json({
                    error: 'Authentication error',
                    details: 'Failed to generate authentication token',
                    debug: process.env.NODE_ENV === 'development' ? jwtErr.message : undefined
                });
            }

            try {
                if (dbConnection && dbConnection.isConnected) {
                    await logEvent('auth', `Admin login successful: ${username}`);
                    await dbConnection.collection('admins').updateOne(
                        { username },
                        { $set: { username, role: 'ADMIN', lastLogin: new Date() } },
                        { upsert: true }
                    );
                }
            } catch (logErr) {
                console.warn(`[WARN] Failed to log event / upsert admin: ${logErr.message}`);
            }

            return res.json({
                token,
                user: {
                    username,
                    role: 'ADMIN',
                    email: `${username}@freetime.local`
                }
            });
        }

        if (!dbConnection || !dbConnection.isConnected) {
            console.error('[ERROR] Login failed: Database not connected');
            return res.status(503).json({
                error: 'Service unavailable',
                message: 'Database connection is not ready. Please check MongoDB status.'
            });
        }

        let adminUser;
        try {
            adminUser = await dbConnection.collection('users').findOne({
                username,
                role: 'ADMIN'
            });
        } catch (dbErr) {
            console.error('[ERROR] Login DB query failed:', dbErr.message);
            return res.status(503).json({
                error: 'Service unavailable',
                message: 'Database query failed. Please check MongoDB status.',
                details: process.env.NODE_ENV === 'development' ? dbErr.message : undefined
            });
        }
        if (adminUser && await bcrypt.compare(password, adminUser.password)) {
            console.log(`[DEBUG] Database admin credentials matched, generating token...`);

            let token;
            try {
                token = jwt.sign(
                    { id: adminUser.id, username, role: 'ADMIN' },
                    JWT_SECRET,
                    { expiresIn: '24h' }
                );
                console.log(`[DEBUG] Token generated successfully (length: ${token.length})`);
            } catch (jwtErr) {
                console.error('[ERROR] JWT signing failed:', jwtErr.message);
                return res.status(500).json({
                    error: 'Authentication error',
                    details: 'Failed to generate authentication token',
                    debug: process.env.NODE_ENV === 'development' ? jwtErr.message : undefined
                });
            }

            try {
                await logEvent('auth', `Admin login successful: ${username}`);
            } catch (logErr) {
                console.warn(`[WARN] Failed to log event: ${logErr.message}`);
            }

            return res.json({
                token,
                user: {
                    id: adminUser.id,
                    username,
                    email: adminUser.email,
                    role: 'ADMIN'
                }
            });
        }

        console.log(`[DEBUG] Invalid credentials for user: ${username}`);
        try {
            await logEvent('auth', `Failed login attempt: ${username}`);
        } catch (logErr) {
            console.warn(`[WARN] Failed to log event: ${logErr.message}`);
        }
        res.status(401).json({ error: 'Invalid credentials' });
    } catch (err) {
        console.error('[ERROR] Login endpoint error:', err);
        console.error('[ERROR] Stack trace:', err.stack);
        res.status(500).json({ error: 'Login failed', details: err.message });
    }
});

app.get('/api/admin/monitor', verifyToken, async (req, res) => {
    if (req.user.role !== 'ADMIN') {
        return res.status(403).json({ error: 'Admin access required' });
    }

    try {
        const uptime = process.uptime();
        const systemUptime = os.uptime();
        const totalMem = os.totalmem();
        const freeMem = os.freemem();
        const usedMem = totalMem - freeMem;

        const services = {
            api: {
                online: true,
                responseTime: 0,
                lastCheck: new Date(),
                status: 'healthy'
            },
            mongodb: {
                online: dbConnection ? dbConnection.isConnected : false,
                lastCheck: new Date(),
                status: (dbConnection && dbConnection.isConnected) ? 'healthy' : 'disconnected'
            },
            websocket: {
                online: global.io ? true : false,
                clients: global.io ? (global.io.engine.clientsCount || 0) : 0,
                lastCheck: new Date()
            }
        };

        const systemInfo = {
            uptime: systemUptime,
            nodeUptime: uptime,
            cpus: os.cpus().length,
            totalMemory: totalMem,
            freeMemory: freeMem,
            usedMemory: usedMem,
            memoryPercent: (usedMem / totalMem * 100).toFixed(2),
            platform: os.platform(),
            nodeVersion: process.version,
            loadAverage: os.loadavg()
        };

        res.json({
            timestamp: new Date().toISOString(),
            services: services,
            system: systemInfo,
            summary: {
                totalServices: 3,
                onlineServices: [services.api.online, services.mongodb.online, services.websocket.online].filter(Boolean).length
            }
        });
    } catch (err) {
        console.error('[ADMIN] Monitor error:', err);
        res.status(500).json({ error: 'Failed to retrieve monitor data', details: err.message });
    }
});

app.get('/api/admin/system', verifyToken, (req, res) => {
    if (req.user.role !== 'ADMIN') {
        return res.status(403).json({ error: 'Admin access required' });
    }

    res.json({
        uptime: process.uptime(),
        nodeVersion: process.version,
        platform: os.platform(),
        arch: os.arch(),
        cpus: os.cpus().length,
        totalMemory: os.totalmem(),
        freeMemory: os.freemem(),
        usedMemory: os.totalmem() - os.freemem(),
        memoryPercent: ((os.totalmem() - os.freemem()) / os.totalmem() * 100).toFixed(2),
        loadAvg: os.loadavg(),
        timestamp: new Date().toISOString()
    });
});

app.get('/api/admin/config', verifyToken, (req, res) => {
    if (req.user.role !== 'ADMIN') {
        return res.status(403).json({ error: 'Admin access required' });
    }

    res.json({
        node_env: process.env.NODE_ENV || 'development',
        port: process.env.PORT || 8443,
        domain: process.env.DOMAIN || 'localhost',
        db_type: 'MongoDB',
        features: {
            push_notifications: !!firebaseInitialized,
            websockets: !!global.io,
            two_factor_auth: true
        },
        timestamp: new Date().toISOString()
    });
});

app.post('/api/login', loginLimiter, async (req, res) => {
    const { username, password, force = true } = req.body;

    if (!username || !password) {
        return res.status(400).json({ error: 'Username and password required' });
    }

    const trimmedUsername = String(username).trim();
    if (trimmedUsername.length < 3 || trimmedUsername.length > 100) {
        return res.status(400).json({ error: 'Username must be between 3 and 100 characters' });
    }

    if (String(password).length < 6 || String(password).length > 1000) {
        return res.status(400).json({ error: 'Invalid password format' });
    }

    if (!/^[a-zA-Z0-9._@-]+$/.test(trimmedUsername)) {
        return res.status(400).json({ error: 'Username contains invalid characters' });
    }

    try {
        const user = await dbConnection.collection('users').findOne({
            $or: [
                { username: trimmedUsername.toLowerCase() },
                { username: trimmedUsername },
                { email: trimmedUsername.toLowerCase() }
            ]
        });

        if (!user) {
            await logEvent('auth', `Failed login attempt: ${trimmedUsername} (user not found)`);
            return res.status(401).json({ error: 'Invalid credentials' });
        }

        const passwordMatch = await bcrypt.compare(password, user.password);

        if (!passwordMatch) {
            await logEvent('auth', `Failed login attempt: ${trimmedUsername} (wrong password)`);
            return res.status(401).json({ error: 'Invalid credentials' });
        }

        const twoFaEnabled = user.twoFactorAuth && user.twoFactorAuth.enabled && user.twoFactorAuth.accountVerified;
        const twoFaSetupRequired = user.twoFactorAuth && user.twoFactorAuth.mandatorySetup && !twoFaEnabled;
        const twoFaMandatory = user.twoFactorAuth && user.twoFactorAuth.mandatorySetup;
        const incomingDevice = req.body.deviceId || '';

        if (twoFaEnabled) {
            const tempToken = jwt.sign(
                {
                    userId: user.id,
                    username: user.username,
                    twoFaRequired: true,
                    setupRequired: false,
                    setupMode: false,
                    twoFaMethod: 'authenticator',
                    deviceId: incomingDevice
                },
                JWT_SECRET,
                { expiresIn: '10m' }
            );

            return res.json({
                success: true,
                requiresTwoFactor: true,
                tempToken: tempToken,
                twoFaMethod: 'authenticator',
                nextStep: '/api/verify-login-totp',
                setupRequired: false,
                message: 'Please enter your authenticator app code'
            });
        }

        if (twoFaSetupRequired) {
            const tempToken = jwt.sign(
                {
                    userId: user.id,
                    username: user.username,
                    twoFaRequired: true,
                    setupRequired: true,
                    setupMode: true,
                    twoFaMethod: 'authenticator',
                    deviceId: incomingDevice
                },
                JWT_SECRET,
                { expiresIn: '30m' }
            );

            return res.json({
                success: true,
                requiresTwoFactor: true,
                tempToken: tempToken,
                twoFaMethod: 'authenticator',
                nextStep: '/api/setup-authenticator',
                setupRequired: true,
                message: 'Please set up authenticator app 2FA to continue'
            });
        }

        if (!twoFaMandatory) {
            const deviceId = incomingDevice || crypto.randomBytes(16).toString('hex');
            const deviceInfo = {
                platform: req.body.deviceInfo?.platform || 'Unknown',
                deviceName: req.body.deviceInfo?.deviceName || 'Unknown Device',
                osVersion: req.body.deviceInfo?.osVersion || 'Unknown',
                appVersion: req.body.deviceInfo?.appVersion || 'Unknown',
                ipAddress: req.ip || req.connection.remoteAddress
            };

            const sessionResult = await global.sessionManager.createSession(
                user.id,
                deviceId,
                deviceInfo,
                force
            );

            const authToken = jwt.sign(
                {
                    userId: user.id,
                    username: user.username,
                    twoFaRequired: false,
                    deviceId: deviceId,
                    sessionId: sessionResult.sessionId,
                    sessionToken: sessionResult.sessionToken
                },
                JWT_SECRET,
                { expiresIn: '30d' }
            );

            const userData = {
                id: user.id,
                userId: user.id,
                _id: user._id || user.id,
                username: user.username,
                email: user.email,
                name: user.name || user.displayName,
                displayName: user.displayName || user.name,
                avatarUrl: user.avatarUrl,
                role: user.role,
                tags: user.tags || [],
                bio: user.bio || user.profile?.bio,
                status: user.status,
                isOnline: user.isOnline,
                createdAt: user.createdAt ? user.createdAt.getTime() : Date.now()
            };

            return res.json({
                success: true,
                requiresTwoFactor: false,
                token: authToken,
                sessionId: sessionResult.sessionId,
                deviceId: deviceId,
                userId: user.id,
                username: user.username,
                user: userData,
                message: 'Login successful'
            });
        }

        const incomingDeviceFallback = req.body.deviceId || '';
        if (incomingDeviceFallback) {
            const deviceUpdateResult = await dbConnection.collection('users').updateOne(
                { id: user.id },
                { $set: { currentDeviceId: incomingDeviceFallback } }
            );
            if (deviceUpdateResult.matchedCount === 0) {
                return res.status(404).json({ error: 'User not found' });
            }
        }
        const authToken = jwt.sign(
            {
                userId: user.id,
                username: user.username,
                twoFaRequired: false,
                deviceId: incomingDeviceFallback
            },
            JWT_SECRET,
            { expiresIn: '30d' }
        );

        const fallbackUserData = {
            id: user.id,
            userId: user.id,
            _id: user._id || user.id,
            username: user.username,
            email: user.email,
            name: user.name || user.displayName,
            displayName: user.displayName || user.name,
            avatarUrl: user.avatarUrl,
            role: user.role,
            tags: user.tags || [],
            bio: user.bio || user.profile?.bio,
            status: user.status,
            isOnline: user.isOnline,
            createdAt: user.createdAt ? user.createdAt.getTime() : Date.now()
        };

        return res.json({
            success: true,
            requiresTwoFactor: false,
            token: authToken,
            userId: user.id,
            username: user.username,
            user: fallbackUserData,
            userId: user.id,
            username: user.username,
            message: 'Login successful'
        });
    } catch (err) {
        await logEvent('auth', `Login error: ${err.message}`);

        if (err.code === 'CONCURRENT_LOGIN') {
            return res.status(403).json({
                success: false,
                error: 'Account already in use by another device',
                code: 'CONCURRENT_LOGIN',
                message: `This account is already logged in on ${err.existingDevice}. Multi-device login is disabled for security.`
            });
        }

        res.status(500).json({ error: 'Login failed', details: err.message });
    }
});

app.post('/api/signup', signupLimiter, async (req, res) => {
    const { username, email, displayName, password, confirmPassword, twoFaMethod } = req.body;

    try {
        if (!username || !email || !password || !confirmPassword) {
            return res.status(400).json({
                success: false,
                error: 'Username, email, password, and confirm password are required'
            });
        }

        if (username.length > 12) {
            return res.status(400).json({
                success: false,
                error: 'Username must be at most 12 characters'
            });
        }

        const emailRegex = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
        if (!emailRegex.test(email)) {
            return res.status(400).json({
                success: false,
                error: 'Invalid email format'
            });
        }

        if (password.length < 5 || password.length > 15) {
            return res.status(400).json({
                success: false,
                error: 'Password must be between 5 and 15 characters'
            });
        }

        if (password !== confirmPassword) {
            return res.status(400).json({
                success: false,
                error: 'Passwords do not match'
            });
        }

        const selectedTwoFaMethod = 'authenticator';

        if (twoFaMethod && twoFaMethod !== 'authenticator') {
            return res.status(400).json({
                success: false,
                error: 'Only authenticator app 2FA is supported. Please use Google Authenticator, Microsoft Authenticator, or any TOTP-compatible app.'
            });
        }

        const existingUser = await dbConnection.collection('users').findOne({
            $or: [
                { email: email.toLowerCase() },
                { username: username.toLowerCase() }
            ]
        });
        const existingPending = await dbConnection.collection('pendingRegistrations').findOne({
            $or: [
                { email: email.toLowerCase() },
                { username: username.toLowerCase() }
            ]
        });

        if (existingUser || existingPending) {
            const field = existingUser.email === email.toLowerCase() ? 'Email' : 'Username';
            return res.status(409).json({
                success: false,
                error: `${field} already registered`
            });
        }

        const now = new Date();
        const oneMonthAgo = new Date(now.getFullYear(), now.getMonth() - 1, now.getDate());

        if (!req.body.deviceFingerprint) {
            return res.status(400).json({
                success: false,
                error: 'Device information is required for security verification',
                details: 'Please ensure app includes device fingerprint data'
            });
        }

        const deviceFingerprint = req.body.deviceFingerprint;
        const deviceId = deviceFingerprint.deviceId || 'unknown';
        const androidId = deviceFingerprint.androidId || 'unknown';
        const hardwareSerial = deviceFingerprint.hardwareSerial || 'unknown';
        const deviceModel = deviceFingerprint.deviceModel || 'unknown';

        let primaryDeviceKey = androidId;

        let secondaryDeviceKey = deviceId;

        let tertiaryDeviceKey = hardwareSerial;

        const isEmulator = deviceFingerprint.buildFingerprint?.includes('generic') ||
                           deviceFingerprint.buildFingerprint?.includes('test-keys') ||
                           deviceModel?.includes('Emulator') ||
                           deviceModel?.includes('SDK');

        if (isEmulator) {
            await logEvent('emulator_signup_attempt', `Emulator signup blocked: ${deviceModel}`, null, {
                email: email,
                deviceModel: deviceModel,
                androidId: androidId
            });
            return res.status(403).json({
                success: false,
                error: 'Signup from emulators or virtual devices is not allowed',
                message: 'Please use a physical Android device to create an account'
            });
        }

        if (primaryDeviceKey && primaryDeviceKey !== 'unknown' && primaryDeviceKey !== '9774d56d682e549c') {
            const recentSignupsByAndroidId = await dbConnection.collection('users').countDocuments({
                'deviceFingerprint.androidId': primaryDeviceKey,
                createdAt: { $gte: oneMonthAgo }
            });

            if (recentSignupsByAndroidId >= 3) {
                await logEvent('rate_limit_exceeded', `Device rate limit exceeded (ANDROID_ID): ${primaryDeviceKey}`, null, {
                    email: email,
                    androidId: primaryDeviceKey,
                    limitType: 'android_id',
                    previousSignups: recentSignupsByAndroidId
                });
                return res.status(429).json({
                    success: false,
                    error: 'Device limit exceeded',
                    message: 'This device has already been used to create 3 accounts this month. Try again next month.',
                    limitType: 'device',
                    retryAfter: Math.ceil((oneMonthAgo.getTime() + 30*24*60*60*1000 - now.getTime()) / 1000)
                });
            }
        }

        if (tertiaryDeviceKey && tertiaryDeviceKey !== 'unknown' && tertiaryDeviceKey !== primaryDeviceKey) {
            const recentSignupsBySerial = await dbConnection.collection('users').countDocuments({
                'deviceFingerprint.hardwareSerial': tertiaryDeviceKey,
                createdAt: { $gte: oneMonthAgo }
            });

            if (recentSignupsBySerial >= 3) {
                await logEvent('rate_limit_exceeded', `Device rate limit exceeded (Serial): ${tertiaryDeviceKey}`, null, {
                    email: email,
                    hardwareSerial: tertiaryDeviceKey,
                    limitType: 'hardware_serial',
                    previousSignups: recentSignupsBySerial
                });
                return res.status(429).json({
                    success: false,
                    error: 'Device limit exceeded',
                    message: 'This device has already been used to create 3 accounts this month. Try again next month.',
                    limitType: 'device',
                    retryAfter: Math.ceil((oneMonthAgo.getTime() + 30*24*60*60*1000 - now.getTime()) / 1000)
                });
            }
        }

        if (deviceModel && deviceModel !== 'unknown') {
            const recentSignupsByModel = await dbConnection.collection('users').countDocuments({
                'deviceFingerprint.deviceModel': deviceModel,
                createdAt: { $gte: new Date(now.getTime() - 24*60*60*1000) }
            });

            if (recentSignupsByModel > 5) {
                await logEvent('suspicious_activity', `Many signups from same device model: ${deviceModel}`, null, {
                    email: email,
                    deviceModel: deviceModel,
                    signupsInLast24h: recentSignupsByModel
                });
            }
        }

        let clientIP = req.ip;
        if (!clientIP || clientIP.includes(':')) {
            clientIP = (req.headers['x-forwarded-for'])?.split(',')[0].trim() ||
                      req.socket?.remoteAddress ||
                      req.connection?.remoteAddress ||
                      'unknown';
        }

        const userAgent = req.headers['user-agent'] || 'Unknown';
        const isSuspicious = detectSuspiciousActivity(userAgent, req.body.deviceFingerprint);

        if (isSuspicious.isBot) {
            await logEvent('bot_detection', `Bot activity detected: ${isSuspicious.reason}`, null, {
                email: email,
                ipAddress: clientIP,
                userAgent: userAgent,
                reason: isSuspicious.reason
            });
            return res.status(403).json({
                success: false,
                error: 'Access denied',
                message: 'Suspicious activity detected. Please contact support if you believe this is an error.'
            });
        }

        const newUser = {
            id: uuidv4(),
            username: username.toLowerCase().trim(),
            email: email.toLowerCase(),
            password: await bcrypt.hash(password, 10),
            name: displayName || username,
            role: 'USER',
            tags: [],
            isOnline: false,
            lastSeen: new Date(),
            createdAt: new Date(),
            updatedAt: new Date(),

            signupMetadata: {
                ipAddress: clientIP,
                userAgent: userAgent,
                signupDate: new Date()
            },

            deviceFingerprint: req.body.deviceFingerprint ? {
                deviceId: req.body.deviceFingerprint.deviceId,
                deviceModel: req.body.deviceFingerprint.deviceModel,
                deviceBrand: req.body.deviceFingerprint.deviceBrand,
                osVersion: req.body.deviceFingerprint.osVersion,
                appVersion: req.body.deviceFingerprint.appVersion,
                buildFingerprint: req.body.deviceFingerprint.buildFingerprint,
                androidId: req.body.deviceFingerprint.androidId,
                timestamp: req.body.deviceFingerprint.timestamp
            } : null,

            twoFactorAuth: {
                enabled: false,
                method: selectedTwoFaMethod,
                verifiedAt: null,
                authenticatorSecret: null,
                authenticatorBackupCodes: [],
                emailVerificationCode: null,
                emailVerificationAttempts: 0,
                emailVerificationExpiresAt: null,
                accountVerified: false,
                verificationMethod: null,
                verificationCompletedAt: null,
                mandatorySetup: true
            },

            monthlyCreationLimit: {
                enabled: true,
                maxUsersPerMonth: 3,
                currentMonthUsers: 0,
                lastResetDate: new Date()
            },
            deviceInfo: {
                deviceId: null,
                deviceType: null,
                deviceName: null,
                lastSeen: null,
                isActive: false,
                registeredAt: null
            },
            usageStats: {
                totalLogins: 0,
                totalMessages: 0,
                totalCalls: 0,
                totalConnections: 0,
                lastActivity: new Date(),
                dataUsage: {
                    uploaded: 0,
                    downloaded: 0
                }
            }
        };

        let userInserted = false;
        try {
            await executeWithTransaction(async (session) => {
                await dbConnection.collection('pendingRegistrations').insertOne(newUser, { session });
            });
            userInserted = true;
        } catch (dbErr) {
            console.error('Failed to create user:', dbErr);
            await logEvent('user_signup_failed', `User registration failed: ${dbErr.message}`, null, {
                email: email,
                error: dbErr.message
            });
            if (dbErr.code === 11000) {
                const errMsg = dbErr.message || '';
                const field = errMsg.includes('email') ? 'Email' : 'Username';
                return res.status(409).json({
                    success: false,
                    error: `${field} already registered`
                });
            }
            return res.status(500).json({
                success: false,
                error: 'Failed to create account. Please try again.'
            });
        }

        if (!userInserted) {
            return res.status(500).json({
                success: false,
                error: 'Failed to create account. Please try again.'
            });
        }

        await logEvent('user_signup_started', `User registration started: ${email}`, newUser.id, {
            email: email,
            username: username,
            twoFaMethod: twoFaMethod
        });

        const tempToken = jwt.sign(
            {
                userId: newUser.id,
                username: newUser.username,
                setupMode: true
            },
            JWT_SECRET,
            { expiresIn: '30m' }
        );

        console.log(`[SIGNUP] Account created for ${email}, sending 201 response with tempToken`);

        const successResponse = {
            success: true,
            message: `Account created. Complete mandatory 2FA setup with authenticator app`,
            tempToken: tempToken,
            userId: newUser.id,
            twoFaMethod: selectedTwoFaMethod,
            nextStep: '/api/setup-authenticator',
            instructions: {
                step: 'setup_authenticator',
                message: 'Please set up your authenticator app using Google Authenticator, Microsoft Authenticator, or any TOTP-compatible app',
                qrCode: 'Will be provided in next step'
            }
        };

        res.setHeader('Content-Type', 'application/json; charset=utf-8');
        res.setHeader('Connection', 'close');
        res.setHeader('Cache-Control', 'no-cache, no-store, must-revalidate');

        return res.status(201).json(successResponse);

    } catch (err) {
        console.error('Signup endpoint error:', err);
        await logEvent('signup_error', `Sign-up failed: ${err.message}`, null, {
            email: email,
            error: err.message,
            stack: err.stack
        });
        return res.status(500).json({
            success: false,
            error: 'An error occurred during registration',
            details: err.message
        });
    }
});

app.post('/api/setup-authenticator', passwordResetLimiter, async (req, res) => {
    const token = req.headers.authorization?.replace('Bearer ', '');

    try {
        const decoded = jwt.verify(token, JWT_SECRET);
        if (!decoded.setupMode) {
            return res.status(401).json({ error: 'Invalid setup mode' });
        }

        const user = await dbConnection.collection('pendingRegistrations').findOne({
            id: decoded.userId,
            'twoFactorAuth.accountVerified': false
        });

        if (!user) {
            return res.status(404).json({ error: 'User not found or already verified' });
        }

        const secret = speakeasy.generateSecret({
            name: `FreeTime (${user.email})`,
            issuer: 'FreeTime',
            length: 32
        });

        let qrCode;
        try {
            qrCode = await QRCode.toDataURL(secret.otpauth_url);
        } catch (qrError) {
        console.error('[ERROR] QR code generation failed:', qrError);
            return res.status(500).json({
                error: 'Failed to generate QR code',
                fallback: 'Manual entry available: ' + secret.base32
            });
        }

        const backupCodes = generateBackupCodes(10);
        const now = new Date();

        const updateResult = await dbConnection.collection('pendingRegistrations').updateOne(
            { id: user.id },
            {
                $set: {
                    'twoFactorAuth.authenticatorSecret': secret.base32,
                    'twoFactorAuth.authenticatorBackupCodes': backupCodes.map(code => ({
                        code: code,
                        issuedAt: now,
                        used: false,
                        usedAt: null
                    })),
                    'twoFactorAuth.backupCodesIssuedAt': now
                }
            }
        );

        if (updateResult.modifiedCount === 0) {
            return res.status(500).json({ error: 'Failed to save authenticator setup' });
        }

        await sendAuthenticatorSetupEmail(user.email, user.name, qrCode);

        res.json({
            success: true,
            message: 'Authenticator secret generated. Check your email.',
            qrCode: qrCode,
            secret: secret.base32,
            backupCodes: backupCodes,
            nextStep: '/api/verify-authenticator'
        });

    } catch (error) {
        if (error.name === 'JsonWebTokenError') {
            return res.status(401).json({ error: 'Invalid or expired token' });
        }
        res.status(500).json({ error: 'Setup failed: ' + error.message });
    }
});

app.post('/api/verify-authenticator', twoFactorLimiter, async (req, res) => {
    const { totpCode } = req.body;
    const token = req.headers.authorization?.replace('Bearer ', '');

    if (!totpCode) {
        return res.status(400).json({ error: 'TOTP code is required' });
    }

    try {
        const decoded = jwt.verify(token, JWT_SECRET);
        if (!decoded.setupMode) {
            return res.status(401).json({ error: 'Invalid setup mode' });
        }

        const user = await dbConnection.collection('pendingRegistrations').findOne({
            id: decoded.userId,
            'twoFactorAuth.accountVerified': false
        });

        if (!user || !user.twoFactorAuth.authenticatorSecret) {
            return res.status(404).json({ error: 'User not found or authenticator not set up' });
        }

        const isValidToken = speakeasy.totp.verify({
            secret: user.twoFactorAuth.authenticatorSecret,
            encoding: 'base32',
            token: totpCode,
            window: 2
        });

        if (!isValidToken) {
            return attemptErrorResponse(req, res, 401, 'Invalid verification code');
        }

        const now = new Date();
        const verifiedUser = { ...user };
        verifiedUser.twoFactorAuth = {
            ...user.twoFactorAuth,
            enabled: true,
            verifiedAt: now,
            accountVerified: true,
            verificationMethod: 'authenticator',
            verificationCompletedAt: now
        };
        delete verifiedUser._id;
        await dbConnection.collection('users').insertOne(verifiedUser);
        await dbConnection.collection('pendingRegistrations').deleteOne({ id: user.id });

        const backupCodes = user.twoFactorAuth.authenticatorBackupCodes.map(bc => bc.code);
        await sendBackupCodesEmail(user.email, user.name, backupCodes);

        const finalToken = jwt.sign(
            {
                userId: user.id,
                username: user.username,
                role: user.role
            },
            JWT_SECRET,
            { expiresIn: '30d' }
        );

        await logEvent('user_2fa_verified', `User verified with authenticator: ${user.email}`, user.id);

        res.json({
            success: true,
            message: 'Two-factor authentication verified!',
            token: finalToken,
            user: {
                id: user.id,
                username: user.username,
                email: user.email,
                name: user.name,
                role: user.role
            }
        });

    } catch (error) {
        if (error.name === 'JsonWebTokenError') {
            return res.status(401).json({ error: 'Invalid or expired token' });
        }
        res.status(500).json({ error: 'Verification failed: ' + error.message });
    }
});

app.post('/api/send-verification-email', async (req, res) => {
    const token = req.headers.authorization?.replace('Bearer ', '');

    try {
        const decoded = jwt.verify(token, JWT_SECRET);
        if (!decoded.setupMode) {
            return res.status(401).json({ error: 'Invalid setup mode' });
        }

        const user = await dbConnection.collection('users').findOne({
            id: decoded.userId,
            'twoFactorAuth.accountVerified': false
        });

        if (!user) {
            return res.status(404).json({ error: 'User not found or already verified' });
        }

        const verificationCode = generateVerificationCode(6);
        const expiresAt = new Date(Date.now() + 10 * 60 * 1000);

        await dbConnection.collection('users').updateOne(
            { id: user.id },
            {
                $set: {
                    'twoFactorAuth.emailVerificationCode': verificationCode,
                    'twoFactorAuth.emailVerificationAttempts': 0,
                    'twoFactorAuth.emailVerificationExpiresAt': expiresAt
                }
            }
        );

        res.json({
            success: true,
            message: 'Email verification disabled - use authenticator app for 2FA',
            expiresIn: 600,
            nextStep: '/api/setup-authenticator'
        });

    } catch (error) {
        if (error.name === 'JsonWebTokenError') {
            return res.status(401).json({ error: 'Invalid or expired token' });
        }
        res.status(500).json({ error: 'Failed to send verification email: ' + error.message });
    }
});

app.post('/api/verify-email-code', async (req, res) => {
    return res.status(403).json({
        error: 'Email verification is disabled',
        message: 'Please use authenticator app for two-factor authentication',
        nextStep: '/api/setup-authenticator'
    });
});

app.get('/api/admin/verify', verifyToken, async (req, res) => {
    res.json({
        valid: true,
        user: req.user
    });
});

app.post('/api/verify-login-totp', twoFactorLimiter, async (req, res) => {
    const { totpCode, rememberMe = true, force = true } = req.body;
    const tempToken = req.headers.authorization?.replace('Bearer ', '');

    if (!totpCode) {
        return res.status(400).json({ error: 'Code is required' });
    }

    try {
        const decoded = jwt.verify(tempToken, JWT_SECRET);
        if (!decoded.twoFaRequired) {
            return res.status(401).json({ error: 'Invalid token' });
        }

        const user = await dbConnection.collection('users').findOne({ id: decoded.userId });

        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        if (!user.twoFactorAuth || !user.twoFactorAuth.authenticatorSecret) {
            return res.status(400).json({
                error: 'Two-factor authentication not set up for this user',
                setupRequired: true
            });
        }

        const isTotpFormat = /^\d{6}$/.test(totpCode);
        let isValid = false;
        let usedBackupCode = false;

        if (isTotpFormat) {
            isValid = speakeasy.totp.verify({
                secret: user.twoFactorAuth.authenticatorSecret,
                encoding: 'base32',
                token: totpCode,
                window: 2
            });
        } else {
            if (!user.twoFactorAuth.authenticatorBackupCodes || user.twoFactorAuth.authenticatorBackupCodes.length === 0) {
                return attemptErrorResponse(req, res, 401, 'Invalid code');
            }

            const normalizedInput = totpCode.replace(/\s/g, '').toUpperCase();
            const backupCodeIndex = user.twoFactorAuth.authenticatorBackupCodes.findIndex(bc =>
                bc.code.replace(/\s/g, '').toUpperCase() === normalizedInput && !bc.used
            );

            if (backupCodeIndex !== -1) {
                isValid = true;
                usedBackupCode = true;

                const backupCodes = JSON.parse(JSON.stringify(user.twoFactorAuth.authenticatorBackupCodes));
                backupCodes[backupCodeIndex].used = true;
                backupCodes[backupCodeIndex].usedAt = new Date();

                await dbConnection.collection('users').updateOne(
                    { id: user.id },
                    { $set: { 'twoFactorAuth.authenticatorBackupCodes': backupCodes } }
                );
            }
        }

        if (!isValid) {
            return attemptErrorResponse(req, res, 401, 'Invalid code');
        }

        const tokenExpiry = '30d';

        const loginSessionData = {
            isOnline: true,
            lastLogin: new Date(),
            updatedAt: new Date()
        };
        const decodedTemp = decoded;
        const deviceId = decodedTemp.deviceId || crypto.randomBytes(16).toString('hex');

        const deviceInfo = {
            platform: req.body.deviceInfo?.platform || 'Unknown',
            deviceName: req.body.deviceInfo?.deviceName || 'Unknown Device',
            osVersion: req.body.deviceInfo?.osVersion || 'Unknown',
            appVersion: req.body.deviceInfo?.appVersion || 'Unknown',
            ipAddress: req.ip || req.connection.remoteAddress
        };

        const sessionResult = await global.sessionManager.createSession(
            user.id,
            deviceId,
            deviceInfo,
            force
        );

        if (rememberMe) {
            loginSessionData.rememberMeEnabled = true;
            loginSessionData.rememberMeExpiresAt = new Date(Date.now() + 30 * 24 * 60 * 60 * 1000);
        }

        await dbConnection.collection('users').updateOne(
            { id: user.id },
            {
                $set: loginSessionData
            }
        );

        const token = jwt.sign(
            {
                userId: user.id,
                username: user.username,
                role: user.role,
                rememberMe: rememberMe,
                deviceId: deviceId,
                sessionId: sessionResult.sessionId,
                sessionToken: sessionResult.sessionToken
            },
            JWT_SECRET,
            { expiresIn: tokenExpiry }
        );

        let refreshToken = null;
        if (rememberMe) {
            refreshToken = jwt.sign(
                {
                    userId: user.id,
                    type: 'refresh',
                    deviceId: deviceId,
                    sessionId: sessionResult.sessionId
                },
                JWT_SECRET,
                { expiresIn: '30d' }
            );
        }

        await logEvent('auth', `User 2FA verified (${usedBackupCode ? 'backup code' : 'authenticator'}): ${user.username} ${rememberMe ? '(30-day remember enabled)' : ''}`, user.id);

        res.json({
            success: true,
            token: token,
            refreshToken: refreshToken,
            rememberMeEnabled: rememberMe,
            tokenExpiry: tokenExpiry,
            sessionId: sessionResult.sessionId,
            deviceId: deviceId,
            user: {
                id: user.id,
                username: user.username,
                email: user.email,
                name: user.name,
                role: user.role
            }
        });

    } catch (error) {
        console.error('Verification error:', error);

        if (error.code === 'CONCURRENT_LOGIN') {
            return res.status(403).json({
                success: false,
                error: 'Account already in use by another device',
                code: 'CONCURRENT_LOGIN',
                message: `This account is already logged in on ${error.existingDevice}. Multi-device login is disabled for security.`
            });
        }

        res.status(500).json({ error: 'Verification failed', details: error.message });
    }
});

app.post('/api/auth/recover', passwordResetLimiter, async (req, res) => {
    const { email } = req.body;
    const trimmedEmail = String(email || '').trim().toLowerCase();

    if (!trimmedEmail || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(trimmedEmail)) {
        return res.status(400).json({ error: 'A valid email address is required' });
    }

    try {
        const user = await dbConnection.collection('users').findOne({ email: trimmedEmail });

        if (!user) {
            return res.status(404).json({ error: 'No account found with that email' });
        }

        const twoFaEnabled = user.twoFactorAuth && user.twoFactorAuth.enabled && user.twoFactorAuth.accountVerified;

        if (!twoFaEnabled) {
            return res.status(403).json({
                error: 'Two-factor authentication is not enabled on this account. Please contact support to regain access.',
                contactSupport: true,
                errorCode: 'error852456'
            });
        }

        const tempToken = jwt.sign(
            {
                userId: user.id,
                username: user.username,
                twoFaRequired: true,
                setupRequired: false,
                setupMode: false,
                twoFaMethod: 'authenticator'
            },
            JWT_SECRET,
            { expiresIn: '10m' }
        );

        await logEvent('auth_recovery', `Recovery started via email for user ${user.username}`, user.id);

        res.json({
            success: true,
            requiresTwoFactor: true,
            tempToken: tempToken,
            twoFaMethod: 'authenticator',
            has2FA: true,
            nextStep: '/api/verify-login-totp',
            message: 'Please enter your authenticator app code'
        });
    } catch (error) {
        res.status(500).json({ error: 'Failed to start account recovery' });
    }
});

app.post('/api/auth/reset-password', verifyToken, async (req, res) => {
    const { newPassword } = req.body;
    const userId = req.user.userId;

    if (!newPassword || String(newPassword).length < 5 || String(newPassword).length > 15) {
        return res.status(400).json({ error: 'New password must be between 5 and 15 characters' });
    }

    try {
        const user = await dbConnection.collection('users').findOne({ id: userId });
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const hashedPassword = await bcrypt.hash(newPassword, 10);
        await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $set: {
                    password: hashedPassword,
                    'profile.passwordChangedAt': new Date(),
                    updatedAt: new Date()
                }
            }
        );

        await dbConnection.collection('tokens').updateMany(
            { userId: userId, token: { $ne: req.headers.authorization?.replace('Bearer ', '') } },
            { $set: { invalidated: true, invalidatedAt: new Date() } }
        );

        await logEvent('password_reset', `Password reset after 2FA verification for user ${userId}`, userId);

        res.json({
            success: true,
            message: 'Password reset successfully. Other sessions have been invalidated.'
        });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/send-login-verification-email', async (req, res) => {
    const tempToken = req.headers.authorization?.replace('Bearer ', '');

    try {
        const decoded = jwt.verify(tempToken, JWT_SECRET);
        if (!decoded.twoFaRequired) {
            return res.status(401).json({ error: 'Invalid token' });
        }

        const user = await dbConnection.collection('users').findOne({ id: decoded.userId });
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const verificationCode = generateVerificationCode(6);
        const expiresAt = new Date(Date.now() + 10 * 60 * 1000);

        await dbConnection.collection('users').updateOne(
            { id: user.id },
            {
                $set: {
                    'twoFactorAuth.emailVerificationCode': verificationCode,
                    'twoFactorAuth.emailVerificationAttempts': 0,
                    'twoFactorAuth.emailVerificationExpiresAt': expiresAt
                }
            }
        );

        await sendVerificationEmail(user.email, verificationCode, user.name);

        res.json({
            success: true,
            message: 'Verification code sent to your email',
            expiresIn: 600
        });

    } catch (error) {
        res.status(500).json({ error: 'Failed to send email' });
    }
});

app.post('/api/verify-login-email-code', twoFactorLimiter, async (req, res) => {
    const { code } = req.body;
    const tempToken = req.headers.authorization?.replace('Bearer ', '');

    if (!code) {
        return res.status(400).json({ error: 'Code is required' });
    }

    if (!/^\d{6}$/.test(String(code).trim())) {
        return res.status(400).json({ error: 'Invalid code format. Code must be 6 digits' });
    }

    try {
        const decoded = jwt.verify(tempToken, JWT_SECRET);
        if (!decoded.twoFaRequired) {
            return res.status(401).json({ error: 'Invalid token' });
        }

        const user = await dbConnection.collection('users').findOne({ id: decoded.userId });
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const twoFa = user.twoFactorAuth;

        if (new Date() > twoFa.emailVerificationExpiresAt) {
            return res.status(401).json({ error: 'Code expired' });
        }

        if (code !== twoFa.emailVerificationCode) {
            return attemptErrorResponse(req, res, 401, 'Invalid code');
        }

        await dbConnection.collection('users').updateOne(
            { id: user.id },
            {
                $set: {
                    isOnline: true,
                    lastLogin: new Date(),
                    updatedAt: new Date()
                }
            }
        );

        const token = jwt.sign(
            {
                userId: user.id,
                username: user.username,
                role: user.role
            },
            JWT_SECRET,
            { expiresIn: '30d' }
        );

        await logEvent('auth', `User 2FA verified (email): ${user.username}`, user.id);

        res.json({
            success: true,
            token: token,
            user: {
                id: user.id,
                username: user.username,
                email: user.email,
                name: user.name,
                role: user.role
            }
        });

    } catch (error) {
        res.status(500).json({ error: 'Verification failed' });
    }
});

app.post('/api/refresh-token', async (req, res) => {
    const { refreshToken } = req.body;

    if (!refreshToken) {
        return res.status(400).json({ error: 'Refresh token is required' });
    }

    try {
        const decoded = jwt.verify(refreshToken, JWT_SECRET);

        if (decoded.type !== 'refresh') {
            return res.status(401).json({ error: 'Invalid refresh token' });
        }

        const user = await dbConnection.collection('users').findOne({ id: decoded.userId });

        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        if (!user.rememberMeEnabled || (user.rememberMeExpiresAt && new Date() > user.rememberMeExpiresAt)) {
            return res.status(401).json({ error: 'Remember Me session expired. Please log in again.' });
        }

        const newToken = jwt.sign(
            {
                userId: user.id,
                username: user.username,
                role: user.role,
                rememberMe: true
            },
            JWT_SECRET,
            { expiresIn: '30d' }
        );

        const newRefreshToken = jwt.sign(
            {
                userId: user.id,
                type: 'refresh'
            },
            JWT_SECRET,
            { expiresIn: '30d' }
        );

        await dbConnection.collection('users').updateOne(
            { id: user.id },
            {
                $set: {
                    updatedAt: new Date()
                }
            }
        );

        await logEvent('auth', `Token refreshed (30-day remember): ${user.username}`, user.id);

        res.json({
            success: true,
            token: newToken,
            refreshToken: newRefreshToken,
            rememberMeEnabled: true,
            tokenExpiry: '24h',
            refreshTokenExpiry: '30d'
        });

    } catch (error) {
        if (error.name === 'TokenExpiredError') {
            return res.status(401).json({ error: 'Refresh token expired. Please log in again.' });
        }
        console.error('Token refresh error:', error);
        res.status(500).json({ error: 'Token refresh failed', details: error.message });
    }
});

app.get('/api/verify', async (req, res) => {
    const token = req.headers.authorization?.replace('Bearer ', '');

    if (!token) {
        return res.status(401).json({ valid: false, error: 'No token provided' });
    }

    try {
        const decoded = jwt.verify(token, JWT_SECRET);
        const user = await dbConnection.collection('users').findOne({ id: decoded.userId });

        if (!user) {
            return res.status(401).json({ valid: false, error: 'User not found' });
        }

        const avatarUrl =
            user.profile?.profileImageUrl ||
            user.profile?.profileImage ||
            user.profileImage ||
            null;

        res.json({
            valid: true,
            user: {
                id: user.id,
                username: user.username,
                email: user.email,
                name: user.name,
                role: user.role,
                tags: user.tags,
                avatar: avatarUrl
            }
        });
    } catch (err) {
        res.status(401).json({ valid: false, error: 'Invalid token' });
    }
});

app.post('/api/logout', verifyToken, async (req, res) => {
    try {
        if (req.user?.userId) {
            const updates = {
                isOnline: false,
                lastActivityAt: new Date()
            };
            if (req.user.deviceId) {
                updates.currentDeviceId = null;
            }
            await dbConnection.collection('users').updateOne(
                { id: req.user.userId },
                { $set: updates }
            );

            if (req.user.sessionToken && req.user.deviceId) {
                try {
                    await global.sessionManager.logout(
                        req.user.userId,
                        req.user.sessionToken,
                        req.user.deviceId
                    );
                } catch (err) {
                    console.warn(`[WARN] Failed to logout session: ${err.message}`);
                }
            }

            // the logged-out account must not receive push notifications anymore
            try {
                const fcmCleanup = await dbConnection.collection('FCMTokens').deleteMany({
                    userId: req.user.userId,
                    $or: [
                        { deviceId: req.user.deviceId || '' },
                        { fcmToken: req.body?.fcmToken || '' }
                    ]
                });
                if (fcmCleanup.deletedCount > 0) {
                    console.log(`[OK] Removed ${fcmCleanup.deletedCount} FCM token(s) for logged out user ${req.user.userId}`);
                }
            } catch (err) {
                console.warn(`[WARN] Failed to clean FCM tokens on logout: ${err.message}`);
            }
        }
        res.json({ success: true, message: 'Logged out successfully' });
    } catch (err) {
        console.error('Logout error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/sessions', verifyToken, async (req, res) => {
    try {
        const userId = req.user.userId;
        const sessions = await global.sessionManager.getActiveSessions(userId);

        res.json({
            success: true,
            sessions: sessions,
            count: sessions.length
        });
    } catch (err) {
        console.error(`[ERROR] Failed to get sessions: ${err.message}`);
        res.status(500).json({ error: 'Failed to get sessions' });
    }
});

app.delete('/api/sessions/:sessionId', verifyToken, async (req, res) => {
    try {
        const userId = req.user.userId;
        const sessionId = req.params.sessionId;

        const result = await global.sessionManager.terminateSession(userId, sessionId);

        if (result.success) {
            res.json({ success: true, message: 'Session terminated' });
        } else {
            res.status(400).json({ error: result.reason || 'Failed to terminate session' });
        }
    } catch (err) {
        console.error(`[ERROR] Failed to terminate session: ${err.message}`);
        res.status(500).json({ error: 'Failed to terminate session' });
    }
});

async function resetMonthlyCounters() {
    const config = await dbConnection.collection('systemConfig').findOne({
        configType: 'monthly_limits'
    });

    if (!config) return;

    const now = new Date();
    const resetDate = new Date(now.getFullYear(), now.getMonth(), config.settings.resetDay);

    await dbConnection.collection('systemConfig').updateOne(
        { configType: 'monthly_limits' },
        {
            $set: {
                lastReset: now,
                currentMonthStats: {
                    usersCreated: 0,
                    moderatorsCreated: 0,
                    adminsCreated: 0
                }
            }
        }
    );

    const resetMonthlyResult = await dbConnection.collection('users').updateMany(
        {},
        {
            $set: {
                "monthlyCreationLimit.currentMonthUsers": 0,
                "monthlyCreationLimit.lastResetDate": now
            }
        }
    );
    if (resetMonthlyResult.modifiedCount === 0) {
        console.warn(`resetMonthlyLimits: No users found to reset monthly limits`);
    }
}

async function checkMonthlyLimits(adminRole) {
    const config = await dbConnection.collection('systemConfig').findOne({
        configType: 'monthly_limits'
    });

    if (!config) return { canCreate: true, remaining: 'Unlimited' };

    const now = new Date();
    const lastReset = new Date(config.lastReset);

    if (lastReset.getMonth() !== now.getMonth() || lastReset.getFullYear() !== now.getFullYear()) {
        await resetMonthlyCounters();
        config.currentMonthStats = { usersCreated: 0, moderatorsCreated: 0, adminsCreated: 0 };
    }

    let canCreate = false;
    let remaining = 0;

    if (adminRole === 'ADMIN') {
        canCreate = true;
        remaining = 'Unlimited';
    } else if (adminRole === 'MODERATOR') {
        const created = config.currentMonthStats.moderatorsCreated;
        canCreate = created < config.settings.moderatorCreationPerMonth;
        remaining = config.settings.moderatorCreationPerMonth - created;
    } else {
        const created = config.currentMonthStats.usersCreated;
        canCreate = created < config.settings.userCreationPerMonth;
        remaining = config.settings.userCreationPerMonth - created;
    }

    return { canCreate, remaining, config };
}

async function updateMonthlyCounters(role) {
    const config = await dbConnection.collection('systemConfig').findOne({
        configType: 'monthly_limits'
    });

    if (!config) return;

    const updateField = role === 'ADMIN' ? 'adminsCreated' :
                       role === 'MODERATOR' ? 'moderatorsCreated' : 'usersCreated';

    const updateResult = await dbConnection.collection('systemConfig').updateOne(
        { configType: 'monthly_limits' },
        {
            $inc: {
                [`currentMonthStats.${updateField}`]: 1
            }
        }
    );
}

function getNextResetDate() {
    const now = new Date();
    const nextMonth = new Date(now.getFullYear(), now.getMonth() + 1, 1);
    return nextMonth.toISOString().split('T')[0];
}

app.get('/api/admin/users', verifyToken, requireAdmin, async (req, res) => {
    try {
        const users = await dbConnection.collection('users')
            .find({})
            .project({ password: 0 })
            .sort({ createdAt: -1 })
            .toArray();

        const INACTIVITY_TIMEOUT_MS = 1 * 60 * 1000;
        const now = new Date();

        const usersWithStatus = users.map(user => {
            let isOnline = user.isOnline || false;
            const lastActivity = user.lastActivityAt || user.updatedAt || new Date(0);

            if (isOnline && (now - new Date(lastActivity)) > INACTIVITY_TIMEOUT_MS) {
                isOnline = false;
                dbConnection.collection('users').updateOne(
                    { id: user.id },
                    { $set: { isOnline: false } }
                ).catch(err => console.error('Failed to update user online status:', err));
            }

            return {
                ...user,
                id: user.id || (user._id ? String(user._id) : ''),
                isOnline,
                lastSeen: lastActivity,
                status: isOnline ? 'online' : 'offline',
                role: user.role || 'USER',
                isAdmin: user.role === 'ADMIN',
                isModerator: user.role === 'MODERATOR'
            };
        });

        res.json({ users: usersWithStatus });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/admin/users/:id', verifyToken, requireAdmin, async (req, res) => {
    try {
        const user = await dbConnection.collection('users').findOne(
            { id: req.params.id },
            { projection: { password: 0 } }
        );

        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const userWithRole = {
            ...user,
            role: user.role || 'USER',
            isAdmin: user.role === 'ADMIN',
            isModerator: user.role === 'MODERATOR'
        };

        res.json({ user: userWithRole });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/users', verifyToken, requireAdmin, async (req, res) => {
    const { username, email, password, name, role, tags } = req.body;

    if (!username || !email || !password) {
        return res.status(400).json({ error: 'Username, email, and password required' });
    }

    if (username.length > 12) {
        return res.status(400).json({ error: 'Username must be at most 12 characters' });
    }

    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
        return res.status(400).json({ error: 'Invalid email format' });
    }

    if (password.length < 5 || password.length > 15) {
        return res.status(400).json({ error: 'Password must be between 5 and 15 characters' });
    }

    try {
        const limitCheck = await checkMonthlyLimits(req.user.role);

        if (!limitCheck.canCreate) {
            return res.status(429).json({
                error: 'Monthly creation limit exceeded',
                remaining: limitCheck.remaining,
                resetDate: getNextResetDate(),
                nextReset: getNextResetDate()
            });
        }

        const normalizedUsername = username?.toLowerCase()?.trim();
        const normalizedEmail = email?.toLowerCase()?.trim();

        const existingUser = await dbConnection.collection('users').findOne({
            $or: [
                { username: normalizedUsername },
                { email: normalizedEmail }
            ]
        });

        if (existingUser) {
            return res.status(409).json({
                error: 'User already exists',
                field: existingUser.username === normalizedUsername ? 'username' : 'email'
            });
        }

        const newUser = {
            id: uuidv4(),
            username: normalizedUsername,
            email: normalizedEmail,
            password: await bcrypt.hash(password, 10),
            name: name || username,
            role: role || 'USER',
            tags: tags || [],
            isOnline: false,
            createdAt: new Date(),
            updatedAt: new Date(),
            monthlyCreationLimit: {
                enabled: true,
                maxUsersPerMonth: role === 'ADMIN' ? -1 : (role === 'MODERATOR' ? 5 : 1),
                currentMonthUsers: 0,
                lastResetDate: new Date()
            },
            deviceInfo: {
                deviceId: null,
                deviceType: null,
                deviceName: null,
                lastSeen: null,
                isActive: false,
                registeredAt: null
            },
            usageStats: {
                totalLogins: 0,
                totalMessages: 0,
                totalCalls: 0,
                totalConnections: 0,
                lastActivity: new Date(),
                dataUsage: {
                    uploaded: 0,
                    downloaded: 0
                }
            },

            twoFactorAuth: {
                enabled: false,
                method: 'authenticator',
                verifiedAt: null,
                authenticatorSecret: null,
                authenticatorBackupCodes: [],
                emailVerificationCode: null,
                emailVerificationAttempts: 0,
                emailVerificationExpiresAt: null,
                accountVerified: false,
                verificationMethod: null,
                verificationCompletedAt: null,
                mandatorySetup: true
            }
        };

        const result = await dbConnection.collection('users').insertOne(newUser);

        await updateMonthlyCounters(role);

        await logEvent('user_create', `User created: ${username}`, req.user.id || req.user.userId, {
            userId: newUser.id,
            role: role,
            monthlyRemaining: limitCheck.remaining
        });

        const updatedStats = await checkMonthlyLimits(req.user.roleRole);

        const tempToken = jwt.sign(
            {
                userId: newUser.id,
                username: newUser.username,
                setupMode: true
            },
            JWT_SECRET,
            { expiresIn: '30m' }
        );

        res.json({
            id: newUser.id,
            username: newUser.username,
            email: newUser.email,
            name: newUser.name,
            role: newUser.role,
            tags: newUser.tags,
            createdAt: newUser.createdAt,
            success: true,
            message: 'Account created. User must complete 2FA setup to login.',
            tempToken: tempToken,
            nextStep: '/api/setup-authenticator',
            setupInstructions: {
                step: 'setup_authenticator',
                message: 'User must set up authenticator app 2FA using Google Authenticator, Microsoft Authenticator, or any TOTP-compatible app',
                qrCode: 'Will be provided at next step'
            },
            monthlyStats: {
                created: limitCheck.config.currentMonthStats,
                remaining: updatedStats.remaining,
                nextReset: getNextResetDate(),
                limit: limitCheck.config.settings.userCreationPerMonth
            }
        });

    } catch (err) {
        await logEvent('error', `User creation failed: ${err.message}`, req.user.id || req.user.userId);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/admin/users/:id', verifyToken, requireAdmin, async (req, res) => {
    const { username, email, password, name, role, tags, status } = req.body;

    try {
        const updates = {
            updatedAt: new Date()
        };

        if (username) updates.username = username;
        if (email) updates.email = String(email).toLowerCase();
        if (name) updates.name = name;
        if (role) updates.role = role;
        if (typeof req.body.tags === 'string') {
            updates.tags = req.body.tags.split(',').map(t => t.trim()).filter(t => t);
            updates['profile.tags'] = updates.tags;
        } else if (Array.isArray(req.body.tags)) {
            updates.tags = req.body.tags;
            updates['profile.tags'] = req.body.tags;
        }
        if (status) updates.status = status;
        if (password) {
            if (password.length < 5 || password.length > 15) {
                return res.status(400).json({ error: 'Password must be between 5 and 15 characters' });
            }
            updates.password = await bcrypt.hash(password, 10);
        }

        const matchId = req.params.id;
        const userFilter = [{ id: matchId }];
        if (ObjectId.isValid(matchId)) {
            userFilter.push({ _id: new ObjectId(matchId) });
        }

        const result = await dbConnection.collection('users').findOneAndUpdate(
            { $or: userFilter },
            { $set: updates },
            { returnDocument: 'after', projection: { password: 0 } }
        );

        if (!result.value) {
            return res.status(404).json({ error: 'User not found' });
        }

        await logEvent('user_update', `User updated: ${req.params.id}`, req.user.id || req.user.userId);

        res.json({
            id: result.value.id,
            username: result.value.username,
            email: result.value.email,
            name: result.value.name,
            role: result.value.role || 'USER',
            isAdmin: result.value.role === 'ADMIN',
            isModerator: result.value.role === 'MODERATOR',
            tags: result.value.tags,
            success: true,
            message: 'User updated successfully'
        });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

function adminUserFilter(userId) {
    const filter = [{ id: userId }];
    if (ObjectId.isValid(userId)) {
        filter.push({ _id: new ObjectId(userId) });
    }
    return { $or: filter };
}

// force-terminate every session of a user and take them offline
app.post('/api/admin/users/:id/force-logout', verifyToken, requireAdmin, async (req, res) => {
    try {
        const user = await dbConnection.collection('users').findOne(adminUserFilter(req.params.id), { projection: { password: 0 } });
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const userId = user.id || req.params.id;

        if (global.sessionManager) {
            await global.sessionManager.terminateAllSessions(userId);
        }

        await dbConnection.collection('users').updateOne(
            { id: userId },
            { $set: { isOnline: false, currentDeviceId: null, lastActivityAt: new Date() } }
        );

        // make sure the device stops receiving push while disconnected
        await dbConnection.collection('FCMTokens').deleteMany({ userId: userId });

        try {
            const { broadcastToUser } = require('../websocket/broadcast-utils');
            broadcastToUser(global.wsClients, userId, 'session:terminated', {
                reason: 'admin_force_logout',
                message: 'Your session was terminated by an administrator.'
            });
        } catch (broadcastErr) {
            console.warn(`[WARN] Failed to broadcast admin force-logout: ${broadcastErr.message}`);
        }

        await logEvent('user_force_logout', `Force logout: ${userId}`, req.user.id || req.user.userId);

        res.json({ success: true, message: 'User sessions terminated', id: userId });
    } catch (err) {
        console.error('Admin force logout error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/admin/users/:id', verifyToken, requireAdmin, async (req, res) => {
    try {
        const user = await dbConnection.collection('users').findOne(adminUserFilter(req.params.id));
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const userId = user.id || req.params.id;

        if (global.sessionManager) {
            await global.sessionManager.terminateAllSessions(userId);
        }

        // a recreated account must not inherit any of the old account's data
        const groups = user.groups || [];
        for (const groupId of groups) {
            await dbConnection.collection('groups').updateOne(
                { id: groupId },
                {
                    $pull: {
                        members: { $in: [userId, { userId: userId }] },
                        admins: userId,
                        adminIds: userId
                    }
                }
            );
        }

        const friends = user.friends || [];
        for (const friend of friends) {
            const friendId = typeof friend === 'object' ? friend.userId || friend.id : friend;
            await dbConnection.collection('users').updateOne(
                { id: friendId },
                { $pull: { friends: { userId: userId } } }
            );
        }

        messageRelay.purgeParticipant(userId);

        await dbConnection.collection('tokens').deleteMany({ userId: userId });
        await dbConnection.collection('notifications').deleteMany({ userId: userId });
        await dbConnection.collection('mediaDownloadRequests').deleteMany({
            $or: [{ requesterId: userId }, { ownerId: userId }]
        });
        await dbConnection.collection('chatMedia').deleteMany({ senderId: userId });

        try {
            const { broadcastToUser } = require('../websocket/broadcast-utils');
            friends.forEach(friendId => {
                broadcastToUser(global.wsClients, friendId, 'friend:removed', { userId: userId });
            });
        } catch (broadcastErr) {
            console.warn(`[WARN] Failed to broadcast admin account deletion: ${broadcastErr.message}`);
        }

        await dbConnection.collection('users').deleteOne(adminUserFilter(userId));

        await logEvent('user_delete', `User deleted: ${userId}`, req.user.id || req.user.userId);

        res.json({ success: true, message: 'User deleted successfully', id: userId });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/users/:userId/badges', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const { badgeName, badgeIcon, badgeColor, badgeDescription } = req.body;
    const adminId = req.user?.id || req.user?.username;

    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }

        if (!badgeName || !badgeIcon) {
            return res.status(400).json({ error: 'Badge name and icon required' });
        }

        const user = await dbConnection.collection('users').findOne(adminUserFilter(userId));
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const badge = {
            id: `badge_${Date.now()}_${Math.random().toString(36).substr(2, 9)}`,
            name: badgeName,
            icon: badgeIcon,
            color: badgeColor || '#9C27B0',
            description: badgeDescription || '',
            assignedAt: new Date().toISOString(),
            assignedBy: adminId
        };

        await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $push: {
                    'profile.badges': badge
                },
                $set: {
                    updatedAt: new Date()
                }
            }
        );

        await logEvent('badge_assigned', `Badge '${badgeName}' assigned to user ${userId}`, adminId, { badge });

        res.json({
            success: true,
            message: 'Badge assigned successfully',
            badge: badge
        });
    } catch (err) {
        console.error('Assign badge error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/admin/users/:userId/badges/:badgeId', verifyToken, async (req, res) => {
    const { userId, badgeId } = req.params;
    const adminId = req.user?.id || req.user?.username;

    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }

        const result = await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $pull: {
                    'profile.badges': { id: badgeId }
                },
                $set: {
                    updatedAt: new Date()
                }
            }
        );

        if (result.modifiedCount === 0) {
            return res.status(404).json({ error: 'Badge not found' });
        }

        await logEvent('badge_removed', `Badge removed from user ${userId}`, adminId, { badgeId });

        res.json({
            success: true,
            message: 'Badge removed successfully'
        });
    } catch (err) {
        console.error('Remove badge error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/admin/reports', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') return res.status(403).json({ error: 'Admin access required' });

        const { status, reportedUserId, reporterUserId, limit = 50, skip = 0, from, to } = req.query;
        const q = {};
        if (status) q.status = status;
        if (reportedUserId) q.reportedUserId = reportedUserId;
        if (reporterUserId) q.reporterUserId = reporterUserId;
        if (from || to) q.createdAt = {};
        if (from) q.createdAt.$gte = new Date(from);
        if (to) q.createdAt.$lte = new Date(to);

        const cursor = dbConnection.collection('abuseReports').find(q).sort({ createdAt: -1 }).skip(parseInt(skip, 10)).limit(Math.min(500, parseInt(limit, 10)));
        const total = await dbConnection.collection('abuseReports').countDocuments(q);
        const reports = await cursor.toArray();

        const enrichedReports = await Promise.all(reports.map(async (report) => {
            const [reporterUser, reportedUser] = await Promise.all([
                report.reporterId ? dbConnection.collection('users').findOne({ id: report.reporterId }, { projection: { username: 1, displayName: 1, id: 1 } }) : null,
                report.reportedUserId ? dbConnection.collection('users').findOne({ id: report.reportedUserId }, { projection: { username: 1, displayName: 1, id: 1 } }) : null
            ]);
            return {
                ...report,
                reporter: reporterUser ? {
                    username: reporterUser.displayName || reporterUser.username || 'Unknown',
                    id: report.reporterId
                } : { username: 'Unknown', id: report.reporterId || ' - ' },
                reportedUser: reportedUser ? {
                    username: reportedUser.displayName || reportedUser.username || 'Unknown',
                    id: report.reportedUserId
                } : { username: 'Unknown', id: report.reportedUserId || ' - ' }
            };
        }));

        res.json({ total, reports: enrichedReports });
    } catch (err) {
        console.error('Admin list reports error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/admin/reports/:id', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') return res.status(403).json({ error: 'Admin access required' });

        const report = await dbConnection.collection('abuseReports').findOne({ id: req.params.id });
        if (!report) return res.status(404).json({ error: 'Report not found' });

        res.json({ report });
    } catch (err) {
        console.error('Admin get report error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/reports/:id/resolve', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') return res.status(403).json({ error: 'Admin access required' });

        const { note } = req.body;
        const result = await dbConnection.collection('abuseReports').findOneAndUpdate(
            { id: req.params.id },
            { $set: { status: 'resolved', resolvedBy: req.user?.username || req.user?.id, resolvedAt: new Date(), resolutionNote: note || '' } },
            { returnDocument: 'after' }
        );

        if (!result.value) return res.status(404).json({ error: 'Report not found' });

        await logEvent('report_resolved', `Report ${req.params.id} resolved`, req.user?.username || req.user?.id, { reportId: req.params.id, note });

        res.json({ success: true, report: result.value });
    } catch (err) {
        console.error('Admin resolve report error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/reports/:id/dismiss', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') return res.status(403).json({ error: 'Admin access required' });

        const { note } = req.body;
        const result = await dbConnection.collection('abuseReports').findOneAndUpdate(
            { id: req.params.id },
            { $set: { status: 'dismissed', dismissedBy: req.user?.username || req.user?.id, dismissedAt: new Date(), dismissalNote: note || '' } },
            { returnDocument: 'after' }
        );

        if (!result.value) return res.status(404).json({ error: 'Report not found' });

        await logEvent('report_dismissed', `Report ${req.params.id} dismissed`, req.user?.username || req.user?.id, { reportId: req.params.id, note });

        res.json({ success: true, report: result.value });
    } catch (err) {
        console.error('Admin dismiss report error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/admin/reports', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') return res.status(403).json({ error: 'Admin access required' });
        const result = await dbConnection.collection('abuseReports').deleteMany({});
        await logEvent('admin_reports_cleared',
            `Admin ${req.user.username} cleared all reports (${result.deletedCount} entries)`,
            req.user.userId);
        res.json({ success: true, deletedCount: result.deletedCount });
    } catch (err) {
        console.error('Clear reports error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/users/:userId/toggle-2fa', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const { enabled } = req.body;

    try {
        if (!req.user || req.user.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }

        if (enabled === undefined || typeof enabled !== 'boolean') {
            return res.status(400).json({ error: 'enabled field required (true/false)' });
        }

        const user = await dbConnection.collection('users').findOne(adminUserFilter(userId));
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const currentTwoFA = user.twoFactorAuth || {
            enabled: false,
            method: null,
            secret: null,
            accountVerified: false,
            mandatorySetup: false,
            authenticatorSecret: null,
            authenticatorBackupCodes: []
        };

        const updatedTwoFA = {
            ...currentTwoFA,
            mandatorySetup: enabled,
            enabled: enabled ? currentTwoFA.enabled : false,
            accountVerified: enabled ? currentTwoFA.accountVerified : false,
            secret: enabled ? currentTwoFA.secret : null,
            authenticatorSecret: enabled ? currentTwoFA.authenticatorSecret : null,
            method: enabled ? currentTwoFA.method : null,
            authenticatorBackupCodes: enabled ? currentTwoFA.authenticatorBackupCodes : []
        };

        const updateResult = await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $set: {
                    twoFactorAuth: updatedTwoFA,
                    updatedAt: new Date()
                }
            }
        );

        if (updateResult.modifiedCount === 0) {
            return res.status(500).json({ error: 'Failed to update user 2FA settings' });
        }

        await logEvent('2fa_toggled', `2FA ${enabled ? 'enabled' : 'disabled'} for user ${userId}`, req.user.userId, {
            userId: userId,
            enabled: enabled
        });

        res.json({
            success: true,
            message: `2FA ${enabled ? 'enabled' : 'disabled'} for user`,
            user: {
                id: user.id,
                username: user.username,
                twoFactorAuth: {
                    mandatorySetup: enabled,
                    enabled: updatedTwoFA.enabled
                }
            }
        });
    } catch (err) {
        console.error('Toggle 2FA error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/admin/monthly-stats', verifyToken, async (req, res) => {
    try {
        const config = await dbConnection.collection('systemConfig').findOne({
            configType: 'monthly_limits'
        });

        const limitCheck = await checkMonthlyLimits(req.user.role);

        const deviceStats = await dbConnection.collection('users').aggregate([
            {
                $match: { "deviceInfo.deviceId": { $exists: true, $ne: null } }
            },
            {
                $group: {
                    _id: null,
                    totalDevices: { $sum: 1 },
                    activeDevices: {
                        $sum: { $cond: [{ $eq: ["$deviceInfo.isActive", true] }, 1, 0] }
                    }
                }
            }
        ]).toArray();

        const userStats = await dbConnection.collection('users').aggregate([
            {
                $group: {
                    _id: "$role",
                    count: { $sum: 1 },
                    online: {
                        $sum: { $cond: [{ $eq: ["$isOnline", true] }, 1, 0] }
                    }
                }
            }
        ]).toArray();

        res.json({
            success: true,
            stats: {
                monthly: config ? config.currentMonthStats : { usersCreated: 0, moderatorsCreated: 0, adminsCreated: 0 },
                limits: config ? config.settings : { userCreationPerMonth: 1, moderatorCreationPerMonth: 5 },
                remaining: limitCheck.remaining,
                nextReset: getNextResetDate(),
                devices: deviceStats[0] || { totalDevices: 0, activeDevices: 0 },
                users: userStats.reduce((acc, stat) => {
                    acc[stat._id] = { count: stat.count, online: stat.online };
                    return acc;
                }, {})
            }
        });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/device/register', async (req, res) => {
    const token = req.headers.authorization?.replace('Bearer ', '');

    if (!token) {
        return res.status(401).json({ error: 'No token provided' });
    }

    try {
        const decoded = jwt.verify(token, JWT_SECRET);
        const user = await dbConnection.collection('users').findOne({ id: decoded.userId });

        if (!user) {
            return res.status(401).json({ error: 'User not found' });
        }

        const { deviceId, deviceType, deviceName } = req.body;
        const userId = decoded.userId;

        const existingDevice = await dbConnection.collection('deviceRegistry').findOne({ deviceId });

        if (existingDevice && existingDevice.userId !== userId) {
            return res.status(409).json({
                error: 'Device already registered by another user'
            });
        }

        await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $set: {
                    "deviceInfo.deviceId": deviceId,
                    "deviceInfo.deviceType": deviceType,
                    "deviceInfo.deviceName": deviceName,
                    "deviceInfo.lastSeen": new Date(),
                    "deviceInfo.isActive": true,
                    "deviceInfo.registeredAt": new Date(),
                    updatedAt: new Date()
                }
            }
        );

        await dbConnection.collection('deviceRegistry').updateOne(
            { deviceId },
            {
                $set: {
                    userId,
                    deviceType,
                    deviceName,
                    lastSeen: new Date(),
                    isActive: true,
                    updatedAt: new Date()
                }
            },
            { upsert: true }
        );

        await logEvent('device_register', `Device registered: ${deviceId}`, userId, {
            deviceId,
            deviceType,
            deviceName
        });

        res.json({
            success: true,
            message: 'Device registered successfully',
            device: {
                deviceId,
                deviceType,
                deviceName,
                registeredAt: new Date()
            }
        });

    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/files/upload', verifyToken, upload.single('file'), async (req, res) => {
    const { recipientId, messageId } = req.body;
    const userId = req.user.userId;

    try {
        const uploadDir = path.join(os.tmpdir(), 'freetime-uploads');
        if (!fs.existsSync(uploadDir)) {
            try {
                fs.mkdirSync(uploadDir, { recursive: true });
                console.log('[OK] Created upload directory:', uploadDir);
            } catch (err) {
                console.error('[ERROR] Failed to create upload directory:', err.message);
                return res.status(500).json({ error: 'Upload directory not accessible' });
            }
        }

        if (!req.file) {
            return res.status(400).json({ error: 'No file uploaded' });
        }

        const fileConfig = await dbConnection.collection('systemConfig').findOne({ configType: 'file_upload' });
        const maxSize = fileConfig?.settings?.maxFileSize || 104857600;
        const allowedTypes = fileConfig?.settings?.allowedTypes || [];

        if (req.file.size > maxSize) {
            return res.status(413).json({
                error: `File too large. Maximum size: ${maxSize / 1024 / 1024}MB`
            });
        }

        if (allowedTypes.length > 0 && !allowedTypes.includes(req.file.mimetype)) {
            return res.status(415).json({
                error: `File type not allowed. Allowed types: ${allowedTypes.join(', ')}`
            });
        }

        const fileId = uuidv4();
        const fileExtension = path.extname(req.file.originalname);
        const fileName = `${fileId}${fileExtension}`;
        const filePath = path.join(uploadDir, fileName);

        try {
            fs.copyFileSync(req.file.path, filePath);
            fs.unlinkSync(req.file.path);
        } catch (moveErr) {
            console.error('[ERROR] Failed to move uploaded file:', moveErr.message);
            try {
                fs.renameSync(req.file.path, filePath);
            } catch (renameErr) {
                return res.status(500).json({ error: 'Failed to save uploaded file' });
            }
        }

        const fileRecord = {
            _id: new ObjectId(),
            fileId: fileId,
            fileName: req.file.originalname,
            filePath: filePath,
            fileSize: req.file.size,
            mimeType: req.file.mimetype,
            uploadedBy: userId,
            messageId: messageId || null,
            chatWithUser: recipientId || null,
            uploadedAt: new Date(),
            expiresAt: new Date(Date.now() + (fileConfig?.settings?.retentionDays || 30) * 24 * 60 * 60 * 1000)
        };

        const fileInsertResult = await dbConnection.collection('Files').insertOne(fileRecord);
        if (!fileInsertResult.insertedId) {
            return res.status(500).json({ error: 'Failed to store file record' });
        }

        await logEvent('file_upload', `File uploaded: ${fileName}`, userId, {
            fileId: fileId,
            fileName: req.file.originalname,
            fileSize: req.file.size,
            recipientId
        });

        res.status(201).json({
            success: true,
            file: {
                fileId: fileId,
                fileName: req.file.originalname,
                fileSize: req.file.size,
                mimeType: req.file.mimetype,
                uploadedAt: fileRecord.uploadedAt
            }
        });

    } catch (err) {
        console.error('File upload error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/files/:fileId', verifyToken, async (req, res) => {
    const { fileId } = req.params;
    const userId = req.user.userId;

    try {
        const fileRecord = await dbConnection.collection('Files').findOne({ fileId });

        if (!fileRecord) {
            return res.status(404).json({ error: 'File not found' });
        }

        if (fileRecord.uploadedBy !== userId && fileRecord.chatWithUser !== userId) {
            return res.status(403).json({ error: 'Access denied' });
        }

        if (fileRecord.expiresAt && fileRecord.expiresAt < new Date()) {
            return res.status(410).json({ error: 'File has expired' });
        }

        if (!fs.existsSync(fileRecord.filePath)) {
            return res.status(404).json({ error: 'File not found on disk' });
        }

        res.download(fileRecord.filePath, fileRecord.fileName);

    } catch (err) {
        console.error('File download error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/files/:fileId', verifyToken, async (req, res) => {
    const { fileId } = req.params;
    const userId = req.user.userId;

    try {
        const fileRecord = await dbConnection.collection('Files').findOne({ fileId });

        if (!fileRecord) {
            return res.status(404).json({ error: 'File not found' });
        }

        if (fileRecord.uploadedBy !== userId) {
            return res.status(403).json({ error: 'Access denied' });
        }

        if (fs.existsSync(fileRecord.filePath)) {
            fs.unlinkSync(fileRecord.filePath);
        }

        const deleteResult = await dbConnection.collection('Files').deleteOne({ fileId });
        if (deleteResult.deletedCount === 0) {
            return res.status(500).json({ error: 'Failed to delete file record' });
        }

        await logEvent('file_delete', `File deleted: ${fileRecord.fileName}`, userId, {
            fileId: fileId,
            fileName: fileRecord.fileName
        });

        res.json({ success: true });

    } catch (err) {
        console.error('File delete error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/messages', verifyToken, async (req, res) => {
    // Device-owned messaging: the server only relays this envelope in memory.
    // Nothing from this handler is written to the messages collection.
    const { recipientId, content, messageId, timestamp, replyToMessageId, replyToUsername, replyToText, mediaId, mediaType, mediaName, mediaSize, mediaShareMode, stickerId, packId, stickerEmoji, encrypted, encryptionKey } = req.body;
    const senderId = req.user.userId;

    try {
        if (!recipientId || !content) {
            return res.status(400).json({ error: 'recipientId and content are required' });
        }
        const senderExists = await dbConnection.collection('users').findOne({ id: senderId });
        if (!senderExists) {
            return res.status(401).json({ error: 'Sender user not found in database', success: false });
        }
        const recipientExists = await dbConnection.collection('users').findOne({ id: recipientId });
        if (!recipientExists) {
            return res.status(404).json({ error: 'Recipient user not found in database', success: false });
        }

        if (!(await requireFriendsForChat(res, senderId, recipientId))) return;

        const dbMessageId = messageId || `msg_${uuidv4()}`;
        const msgTimestamp = timestamp || Date.now();
        const messageData = {
            id: dbMessageId,
            messageId: dbMessageId,
            senderId,
            recipientId,
            content,
            status: 'delivered',
            timestamp: msgTimestamp,
            createdAt: msgTimestamp,
            isRead: false,
            replyToMessageId: replyToMessageId || null,
            replyToUsername: replyToUsername || null,
            replyToText: replyToText || null,
            mediaId: mediaId || null,
            mediaType: mediaType || null,
            mediaName: mediaName || null,
            mediaSize: mediaSize || 0,
            mediaShareMode: mediaShareMode || 'protected',
            stickerId: stickerId || null,
            packId: packId || null,
            stickerEmoji: stickerEmoji || null,
            encrypted: encrypted || false,
            encryptionKey: encryptionKey || null
        };
        const enrichedMessage = {
            ...messageData,
            senderUsername: senderExists.username || 'User',
            senderAvatar: senderExists.profile?.profileImageUrl || '',
            senderBio: senderExists.profile?.bio || ''
        };

        const relayKey = messageRelay.keyForUser(recipientId);
        messageRelay.enqueue(relayKey, enrichedMessage);

        try {
            const { broadcastToUser, EVENT_TYPES } = require('../websocket/broadcast-utils.js');
            broadcastToUser(global.wsClients, recipientId, 'newMessage', enrichedMessage);
            if (stickerId) {
                broadcastToUser(global.wsClients, recipientId, EVENT_TYPES.MESSAGE_STICKER_SENT, enrichedMessage);
            }
            if (messageRelay.isUserConnected(recipientId)) {
                messageRelay.remove(relayKey, dbMessageId);
            }
        } catch (broadcastErr) {
            console.warn(`[WARN] Failed to broadcast message to recipient: ${broadcastErr.message}`);
        }

        try {
            const truncatedBody = content.length > 100 ? content.substring(0, 97) + '...' : content;
            await sendPushNotification(recipientId, {
                notification: {
                    title: `Message from ${senderExists.username || 'User'}`,
                    body: truncatedBody,
                    sound: 'default'
                },
                data: {
                    type: 'message',
                    senderId,
                    senderName: senderExists.username || 'User',
                    messageContent: content,
                    messageId: dbMessageId,
                    timestamp: String(msgTimestamp)
                }
            });
        } catch (fcmErr) {
            console.warn(`[ PRIVATE MESSAGE] Notification failed: ${fcmErr.message}`);
        }

        res.json({ ...messageData, success: true });
    } catch (err) {
        console.error('Send message error:', err);
        res.status(500).json({ error: err.message, success: false });
    }
});

app.get('/api/messages/:recipientId', verifyToken, async (req, res) => {
    // No server history exists. Return (and consume) only envelopes that were
    // waiting for this signed-in account from this specific peer.
    const { recipientId } = req.params;
    const userId = req.user.userId;
    const limit = parseInt(req.query.limit) || 50;

    try {
        const friendsOnly = await checkFriendStatus(userId, recipientId) === 'friends';
        const messages = messageRelay.take(
            messageRelay.keyForUser(userId),
            m => String(m.senderId) === String(recipientId) && (
                friendsOnly ||
                String(m.senderRole || '').toUpperCase() === 'ADMIN' ||
                m.isAdminAnnouncement === true
            ),
            limit
        );
        res.json(messages.map(msg => ({
            _id: msg.id,
            id: msg.id,
            messageId: msg.id,
            senderId: msg.senderId,
            recipientId: msg.recipientId,
            content: msg.content,
            status: msg.status || 'delivered',
            read: msg.isRead || false,
            pinned: false,
            timestamp: msg.timestamp || Date.now(),
            reactions: formatReactions(msg.reactions || []),
            replyId: msg.replyToMessageId || null,
            replyUser: msg.replyToUsername || null,
            replyText: msg.replyToText || null,
            replyToMessageId: msg.replyToMessageId || null,
            replyToUsername: msg.replyToUsername || null,
            replyToText: msg.replyToText || null,
            senderTags: [],
            senderIsAdmin: false,
            senderIsModerator: false,
            senderRole: 'User',
            senderDisplayName: msg.senderUsername || 'User',
            senderAvatar: msg.senderAvatar || null,
            subject: '',
            isAdminAnnouncement: false,
            mediaId: msg.mediaId || null,
            mediaType: msg.mediaType || null,
            mediaName: msg.mediaName || null,
            mediaSize: msg.mediaSize || 0,
            mediaShareMode: msg.mediaShareMode || 'protected',
            stickerId: msg.stickerId || null,
            packId: msg.packId || null,
            stickerEmoji: msg.stickerEmoji || null,
            encrypted: msg.encrypted || false,
            encryptionKey: msg.encryptionKey || null
        })));
    } catch (err) {
        console.error('Get pending messages error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/chat/:recipientId/delete-history', verifyToken, async (req, res) => {
    const { recipientId } = req.params;
    const userId = req.user.userId;
    const deletionType = String(req.body?.deletionType || 'one_side').toLowerCase();
    const deleteForEveryone = ['both', 'two_side', 'everyone', 'all'].includes(deletionType);
    const matches = m =>
        (String(m.senderId) === String(userId) && String(m.recipientId) === String(recipientId)) ||
        (String(m.senderId) === String(recipientId) && String(m.recipientId) === String(userId));

    try {
        const affected = messageRelay.take(
            messageRelay.keyForUser(userId), matches, Number.MAX_SAFE_INTEGER
        ).length;
        if (deleteForEveryone) {
            messageRelay.take(messageRelay.keyForUser(recipientId), matches, Number.MAX_SAFE_INTEGER);
        }

        if (global.socketIoServer) {
            global.socketIoServer.to(`user:${userId}`).emit('chatHistoryDeleted', {
                recipientId,
                deletedCount: affected,
                deletedBy: userId,
                deletionType: deleteForEveryone ? 'both' : 'one_side',
                timestamp: Date.now()
            });
            if (deleteForEveryone) {
                global.socketIoServer.to(`user:${recipientId}`).emit('chatHistoryDeleted', {
                    recipientId: userId,
                    deletedCount: affected,
                    deletedBy: userId,
                    deletionType: 'both',
                    timestamp: Date.now()
                });
            }
        }

        res.json({
            success: true,
            deletedCount: affected,
            deletionType: deleteForEveryone ? 'both' : 'one_side'
        });
    } catch (err) {
        console.error('Delete chat history error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/chat/:recipientId', verifyToken, async (req, res) => {
    const { recipientId } = req.params;
    const userId = req.user.userId;

    try {
        const friendsOnly = await checkFriendStatus(userId, recipientId) === 'friends';
        const messages = messageRelay.take(
            messageRelay.keyForUser(userId),
            m => String(m.senderId) === String(recipientId) && (
                friendsOnly ||
                String(m.senderRole || '').toUpperCase() === 'ADMIN' ||
                m.isAdminAnnouncement === true
            ),
            50
        );
        res.json(messages.map(msg => ({
            messageId: msg.id,
            senderId: msg.senderId,
            recipientId: msg.recipientId,
            content: msg.content,
            status: msg.status,
            isRead: msg.isRead,
            stickerId: msg.stickerId || null,
            packId: msg.packId || null,
            stickerEmoji: msg.stickerEmoji || null,
            timestamp: msg.timestamp || Date.now()
        })));
    } catch (err) {
        console.error('Get chat history error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/media/upload', verifyToken, upload.single('media'), async (req, res) => {
    const senderId = req.user.userId;
    const { recipientId, groupId, mediaShareMode } = req.body;

    if (!dbConnection || !dbConnection.isConnected) {
        console.error('[ MEDIA UPLOAD] Database not connected');
        return res.status(503).json({
            error: 'Database unavailable. Please try again in a moment.',
            status: 'db_unavailable'
        });
    }

    console.log(`[MEDIA UPLOAD] Started - senderId=${senderId}, recipientId=${recipientId}, groupId=${groupId}, shareMode=${mediaShareMode}, file=${req.file?.originalname}`);

    try {
        if (!req.file) {
            console.error(`[MEDIA UPLOAD ERROR] No file uploaded. Body keys: ${Object.keys(req.body).join(',')}`);
            return res.status(400).json({ error: 'No file uploaded' });
        }

        if (!recipientId && !groupId) {
            console.error(`[MEDIA UPLOAD ERROR] Missing recipientId and groupId`);
            return res.status(400).json({ error: 'recipientId or groupId is required' });
        }

        if (groupId) {
            const group = await dbConnection.collection('groups').findOne({ $or: [{ id: groupId }, { groupId }] });
            if (!group) {
                return res.status(404).json({ error: 'Group not found' });
            }
            const isMember = group.members && group.members.some(m => m && (typeof m === 'object' ? (m.userId || m.id) : m) === senderId);
            if (!isMember) {
                return res.status(403).json({ error: 'You are not a member of this group' });
            }
        }

        const sizeLimit = getFileSizeLimit(req.file.mimetype);
        if (req.file.size > sizeLimit) {
            const limitMB = sizeLimit === Infinity ? 'unlimited' : (sizeLimit / 1024 / 1024);
            return res.status(413).json({
                error: `File too large. Limit for ${req.file.mimetype}: ${limitMB}MB`,
                maxSize: sizeLimit,
                uploadedSize: req.file.size
            });
        }

        const mediaId = uuidv4();
        const now = new Date();
        // GIFs are reused long after a conversation scrolls out of view. Keep
        // them out of the 30-day chat-media expiry so old GIF bubbles stay
        // visible instead of turning into broken placeholders.
        const isGifMedia = req.file.mimetype === 'image/gif' ||
            String(req.file.originalname || '').toLowerCase().endsWith('.gif');
        const mediaTtlMs = isGifMedia
            ? 10 * 365 * 24 * 60 * 60 * 1000
            : 30 * 24 * 60 * 60 * 1000;

        let fileBuffer = req.file.buffer;
        if (!fileBuffer && req.file.path) {
            console.log(`[MEDIA UPLOAD] Reading file from disk: ${req.file.path}`);
            fileBuffer = fs.readFileSync(req.file.path);
        }

        if (!fileBuffer) {
            console.error(`[MEDIA UPLOAD] ERROR - No file data available. Path: ${req.file.path}`);
            return res.status(500).json({ error: 'File data not available' });
        }

        let encryptedResult;
        const isAlreadyEncrypted = (req.body.encrypted === 'true' || req.body.encrypted === true) && req.body.encryptionKey;
        const isPublic = mediaShareMode === 'public';

        if (isPublic) {
            console.log(`[MEDIA UPLOAD] Public media ${mediaId} - skipping encryption`);
            encryptedResult = {
                encryptedData: fileBuffer,
                encryptionKey: null,
                iv: null
            };
        } else if (isAlreadyEncrypted) {
            console.log(`[MEDIA UPLOAD] Media ${mediaId} already encrypted by client - skipping server-side encryption`);
            encryptedResult = {
                encryptedData: fileBuffer,
                encryptionKey: req.body.encryptionKey || 'client-side',
                iv: req.body.iv || 'client-side'
            };
        } else {
            try {
                console.log(`[ENCRYPTION] Encrypting media ${mediaId} - size=${fileBuffer.length} bytes, type=${req.file.mimetype}`);
                encryptedResult = await encryptMediaFile(fileBuffer, req.file.mimetype, mediaId);
                console.log(`[ENCRYPTION] Media ${mediaId} encrypted successfully - result size=${encryptedResult.encryptedData.length} bytes`);
            } catch (encryptErr) {
                console.error(`[ENCRYPTION] Failed to encrypt media ${mediaId}:`, encryptErr);
                return res.status(500).json({ error: `File encryption failed: ${encryptErr.message}` });
            }
        }

        console.log(`[MEDIA UPLOAD] Using GridFS for media ${mediaId} - size=${fileBuffer.length} bytes`);

        const gridfs = initializeGridFSHandler();
        const fileInfo = await gridfs.uploadFile(
            encryptedResult.encryptedData,
            mediaId,
            {
                senderId: senderId,
                recipientId: recipientId,
                groupId: groupId,
                fileName: req.file.originalname,
                mimeType: req.file.mimetype,
                encrypted: !isPublic,
                encryptionKey: encryptedResult.encryptionKey,
                iv: encryptedResult.iv
            }
        );

        const mediaRecord = {
            id: mediaId,
            senderId: senderId,
            recipientId: recipientId,
            groupId: groupId,
            fileName: req.file.originalname,
            mimeType: req.file.mimetype,
            size: req.file.size,
            uploadedAt: now,
            expiresAt: new Date(now.getTime() + mediaTtlMs),
            status: 'available',
            encrypted: !isPublic,
            encryptionKey: encryptedResult.encryptionKey,
            iv: encryptedResult.iv,
            gridfsId: fileInfo.fileId,
            mediaShareMode: mediaShareMode || "protected"
        };

        console.log(`[MEDIA UPLOAD] Inserting metadata into database - mediaId=${mediaId}`);
        const mediaInsertResult = await dbConnection.collection('chatMedia').insertOne(mediaRecord);
        if (!mediaInsertResult.insertedId) {
            console.error(`[MEDIA UPLOAD ERROR] Database insert failed - no insertedId returned`);
            return res.status(500).json({ error: 'Failed to store media record' });
        }
        console.log(`[MEDIA UPLOAD SUCCESS] Saved to DB - insertedId=${mediaInsertResult.insertedId}`);

        await logEvent('media_uploaded', `Media uploaded by ${senderId} for ${recipientId}`, senderId, {
            mediaId: mediaId,
            fileName: req.file.originalname,
            mimeType: req.file.mimetype,
            size: req.file.size,
            encrypted: true
        });

        res.status(201).json({
            success: true,
            message: 'Media uploaded successfully (encrypted)',
            mediaId: mediaId,
            fileName: req.file.originalname,
            mimeType: req.file.mimetype,
            size: req.file.size,
            encrypted: !isPublic,
            encryptionKey: encryptedResult.encryptionKey,
            iv: encryptedResult.iv
        });

    } catch (err) {
        console.error(`[MEDIA UPLOAD ERROR] Exception: ${err.message}`, err.stack);
        res.status(500).json({ error: `Media upload failed: ${err.message}` });
    }
});

app.get('/api/media/:mediaId/download', verifyToken, async (req, res) => {
    const { mediaId } = req.params;
    const userId = req.user.userId;

    try {
        if (!mediaId) {
            return res.status(400).json({ error: 'mediaId is required' });
        }

        const mediaRecord = await dbConnection.collection('chatMedia').findOne({
            id: mediaId
        });

        if (!mediaRecord) {
            return res.status(404).json({ error: 'Media not found' });
        }

        const shareMode = (mediaRecord.mediaShareMode || '').toLowerCase();
        if (shareMode !== 'public') {
            if (mediaRecord.senderId !== userId) {
                const downloadRequest = await dbConnection.collection('mediaDownloadRequests').findOne({
                    mediaId: mediaId,
                    requesterId: userId,
                    status: 'approved'
                });

                if (!downloadRequest) {
                    return res.status(403).json({ error: 'Not authorized to download this media. Please request permission first.' });
                }
            }
        } else {
            console.log(`[MEDIA DOWNLOAD] PUBLIC media access granted to ${userId} for ${mediaId}`);
        }

        if (mediaRecord.expiresAt < new Date()) {
            return res.status(410).json({ error: 'Media has expired' });
        }

        let encryptedBuffer;
        if (mediaRecord.gridfsId) {
            console.log(`[MEDIA DOWNLOAD] Retrieving from GridFS: ${mediaRecord.gridfsId}`);
            const gridfs = initializeGridFSHandler();
            encryptedBuffer = await gridfs.downloadFile(mediaRecord.gridfsId);
        } else if (mediaRecord.encryptedData) {
            console.log(`[MEDIA DOWNLOAD] Retrieving from legacy MongoDB document: ${mediaId}`);
            encryptedBuffer = Buffer.from(mediaRecord.encryptedData, 'base64');
        }

        if (!encryptedBuffer) {
            return res.status(404).json({ error: 'Encrypted file data not found' });
        }

        res.setHeader('Content-Type', mediaRecord.mimeType || 'application/octet-stream');
        res.setHeader('Content-Length', encryptedBuffer.length);
        res.setHeader('Content-Disposition', `attachment; filename="${mediaRecord.fileName}"`);
        res.setHeader('X-Encrypted', mediaRecord.encrypted ? 'true' : 'false');
        res.setHeader('X-Encryption-Key', mediaRecord.encryptionKey || '');
        res.setHeader('X-Encryption-IV', mediaRecord.iv || '');

        await logEvent('media_downloaded', `Media downloaded by ${userId}`, userId, {
            mediaId: mediaId,
            fileName: mediaRecord.fileName,
            fileSize: mediaRecord.size
        });

        res.send(encryptedBuffer);

    } catch (err) {
        console.error('Media download error:', err);
        res.status(500).json({ error: err.message });
    }
});

// Sticker files live in the default GridFS bucket with kind:'sticker' metadata.
// Unlike chat media they have no 30-day TTL and are stored unencrypted.
app.get('/api/stickers/packs', verifyToken, async (req, res) => {
    try {
        const packs = await dbConnection.collection('stickerPacks')
            .find({ isActive: { $ne: false } })
            .sort({ createdAt: 1 })
            .toArray();
        const stickers = await dbConnection.collection('stickers')
            .find({})
            .sort({ createdAt: 1 })
            .toArray();

        const stickersByPack = {};
        stickers.forEach(sticker => {
            if (!stickersByPack[sticker.packId]) stickersByPack[sticker.packId] = [];
            stickersByPack[sticker.packId].push(sticker);
        });

        res.json({
            success: true,
            packs: packs.map(pack => formatStickerPackForClient(pack, stickersByPack[pack.id] || []))
        });
    } catch (err) {
        console.error('Get sticker packs error:', err);
        res.status(500).json({ error: err.message, success: false });
    }
});

app.get('/api/stickers/packs/:packId', verifyToken, async (req, res) => {
    try {
        const pack = await dbConnection.collection('stickerPacks').findOne({
            id: req.params.packId,
            isActive: { $ne: false }
        });
        if (!pack) {
            return res.status(404).json({ error: 'Sticker pack not found', success: false });
        }

        const stickers = await dbConnection.collection('stickers')
            .find({ packId: pack.id })
            .sort({ createdAt: 1 })
            .toArray();

        const formattedPack = formatStickerPackForClient(pack, stickers);
        res.json({
            success: true,
            pack: formattedPack,
            packs: [formattedPack]
        });
    } catch (err) {
        console.error('Get sticker pack error:', err);
        res.status(500).json({ error: err.message, success: false });
    }
});

app.get('/api/stickers/:stickerId/download', verifyToken, async (req, res) => {
    try {
        const { stickerId } = req.params;
        const sticker = await dbConnection.collection('stickers').findOne({ id: stickerId });
        if (!sticker || (!sticker.gridfsId && !sticker.mediaId)) {
            return res.status(404).json({ error: 'Sticker not found', success: false });
        }

        const fileId = sticker.gridfsId || sticker.mediaId;
        const gridfs = initializeGridFSHandler();
        const fileInfo = await gridfs.getFileInfo(String(fileId));
        const mimeType = sticker.mimeType || fileInfo?.metadata?.mimeType || 'image/webp';
        const extension = (mimeType.split('/')[1] || 'webp').split('+')[0];
        const etag = `"sticker-${sticker.id}"`;

        if (req.headers['if-none-match'] === etag) {
            return res.status(304).end();
        }

        res.setHeader('Content-Type', mimeType);
        res.setHeader('Cache-Control', 'public, max-age=86400, immutable');
        res.setHeader('ETag', etag);
        res.setHeader('Content-Disposition', `inline; filename="${sticker.id}.${extension}"`);
        if (fileInfo?.size) res.setHeader('Content-Length', fileInfo.size);

        const downloadStream = gridfs.bucket.openDownloadStream(new ObjectId(String(fileId)));
        downloadStream.on('error', err => {
            console.error(`[STICKER] Download stream failed for ${stickerId}:`, err.message);
            if (!res.headersSent) return res.status(404).json({ error: 'Sticker file not found', success: false });
            res.end();
        });
        downloadStream.pipe(res);
    } catch (err) {
        console.error('Sticker download error:', err);
        if (!res.headersSent) res.status(500).json({ error: err.message, success: false });
        else res.end();
    }
});

// Regular users can publish stickers to their own pack. Curated/admin packs
// are never taken over: ownership is checked before a pack is reused.
app.post('/api/stickers', verifyToken, upload.single('sticker'), async (req, res) => {
    try {
        const userId = req.user.userId;
        if (!userId) {
            return res.status(401).json({ error: 'Invalid token', success: false });
        }
        if (!req.file) {
            return res.status(400).json({ error: 'No sticker uploaded (multipart field "sticker")', success: false });
        }

        const allowedTypes = ['image/webp', 'image/png', 'image/jpeg', 'image/gif'];
        if (!allowedTypes.includes(req.file.mimetype)) {
            return res.status(415).json({ error: `Unsupported sticker type: ${req.file.mimetype}`, success: false });
        }
        if (req.file.size > 5 * 1024 * 1024) {
            return res.status(413).json({ error: 'Sticker too large (5MB limit)', success: false });
        }

        const fileBuffer = req.file.buffer || (req.file.path ? fs.readFileSync(req.file.path) : null);
        if (!fileBuffer) {
            return res.status(400).json({ error: 'Sticker file data not available', success: false });
        }

        const stickersCol = dbConnection.collection('stickers');
        const packsCol = dbConnection.collection('stickerPacks');
        const personalPackId = `personal_${userId}`;
        const packId = String(req.body.packId || '').trim() || personalPackId;
        const existingPack = await packsCol.findOne({ id: packId });

        // New packs must be created with at least two images via
        // POST /api/stickers/packs. This route only appends to an owned pack.
        if (!existingPack) {
            return res.status(400).json({
                error: 'Create a sticker pack with at least two images before adding single stickers',
                success: false
            });
        }
        if (!existingPack.isPersonal || (existingPack.ownerId && existingPack.ownerId !== userId)) {
            return res.status(403).json({ error: 'That sticker pack belongs to another user', success: false });
        }

        const stickerId = `sticker_${uuidv4()}`;
        const now = new Date();
        const gridfs = initializeGridFSHandler();
        const fileInfo = await gridfs.uploadFile(fileBuffer, stickerId, {
            kind: 'sticker',
            packId: packId,
            stickerId: stickerId,
            mimeType: req.file.mimetype,
            uploadedBy: userId,
            ownerId: userId,
            source: 'user'
        });

        const keywords = String(req.body.keywords || '')
            .split(',')
            .map(keyword => keyword.trim().toLowerCase())
            .filter(Boolean);

        const stickerDoc = {
            id: stickerId,
            packId: packId,
            mediaId: String(fileInfo.fileId),
            gridfsId: fileInfo.fileId,
            emoji: String(req.body.emoji || '').trim(),
            keywords: keywords,
            mimeType: req.file.mimetype,
            width: Number(req.body.width) || null,
            height: Number(req.body.height) || null,
            ownerId: userId,
            source: 'user',
            createdAt: now,
            updatedAt: now
        };

        await stickersCol.insertOne(stickerDoc);

        const packSet = {
            coverUrl: existingPack?.coverUrl || getStickerDownloadUrl(stickerId),
            isActive: true,
            isPersonal: true,
            ownerId: userId,
            updatedAt: now
        };
        await packsCol.updateOne(
            { id: packId },
            {
                $set: packSet,
                $setOnInsert: { stickerIds: [], createdAt: now }
            },
            { upsert: true }
        );
        await packsCol.updateOne({ id: packId }, { $addToSet: { stickerIds: stickerId } });

        try {
            await logEvent('sticker_uploaded', `User sticker ${stickerId} uploaded to pack ${packId}`, userId, {
                stickerId: stickerId,
                packId: packId,
                source: 'user'
            });
        } catch (logErr) {
            console.warn(`[STICKER] Could not log user upload: ${logErr.message}`);
        }

        const savedPack = await packsCol.findOne({ id: packId });
        res.status(201).json({
            success: true,
            sticker: formatStickerForClient(stickerDoc),
            pack: formatStickerPackForClient(savedPack, await stickersCol
                .find({ packId: packId })
                .sort({ createdAt: 1 })
                .toArray())
        });
    } catch (err) {
        console.error('User sticker upload error:', err);
        res.status(500).json({ error: `Sticker upload failed: ${err.message}`, success: false });
    } finally {
        if (req.file?.path) {
            try {
                if (fs.existsSync(req.file.path)) fs.unlinkSync(req.file.path);
            } catch (cleanupErr) {
                console.warn(`[STICKER] Could not clean up upload temp file: ${cleanupErr.message}`);
            }
        }
    }
});

// Create a complete sticker pack from a ZIP archive or a multi-image upload.
// New packs always contain at least two stickers; the legacy single-image route
// is only for appending to a pack the caller already owns.
app.post('/api/stickers/packs', verifyToken, stickerPackUpload, async (req, res) => {
    try {
        const userId = req.user.userId;
        if (!userId) {
            return res.status(401).json({ error: 'Invalid token', success: false });
        }

        const files = Array.isArray(req.files) ? req.files : [];
        if (files.length === 0) {
            return res.status(400).json({
                error: 'Upload a ZIP archive or select multiple images (field "archive" or "stickers")',
                success: false
            });
        }

        const readFileBuffer = (file) => file.buffer || (file.path ? fs.readFileSync(file.path) : null);
        const archiveFile = files.find(file => file.fieldname === 'archive');
        let imageEntries = [];

        if (archiveFile) {
            if (files.length !== 1) {
                return res.status(400).json({ error: 'Send either one ZIP archive or raw images, not both', success: false });
            }
            const archiveBuffer = readFileBuffer(archiveFile);
            if (!archiveBuffer) {
                return res.status(400).json({ error: 'Sticker archive data is not available', success: false });
            }
            imageEntries = extractStickerImagesFromZip(archiveBuffer);
        } else {
            for (const file of files) {
                const mimeType = mimeTypeForStickerFile(file.originalname, file.mimetype);
                if (!STICKER_IMAGE_MIME_TYPES.has(mimeType)) {
                    return res.status(415).json({
                        error: `Unsupported sticker image: ${file.originalname}`,
                        success: false
                    });
                }
                const buffer = readFileBuffer(file);
                if (!buffer) {
                    return res.status(400).json({ error: `Could not read ${file.originalname}`, success: false });
                }
                imageEntries.push({ buffer, fileName: file.originalname, mimeType });
            }
        }

        if (imageEntries.length < 2) {
            return res.status(400).json({
                error: 'A sticker pack needs at least two images',
                success: false
            });
        }
        if (imageEntries.length > MAX_STICKERS_PER_PACK) {
            return res.status(413).json({
                error: `A sticker pack can contain at most ${MAX_STICKERS_PER_PACK} images`,
                success: false
            });
        }
        for (const entry of imageEntries) {
            if (!entry.buffer?.length) {
                return res.status(400).json({ error: `${entry.fileName} is empty`, success: false });
            }
            if (entry.buffer.length > MAX_STICKER_BYTES) {
                return res.status(413).json({ error: `${entry.fileName} exceeds the 5 MB sticker limit`, success: false });
            }
        }

        const emojis = parseRepeatedStickerField(req.body.emojis);
        const keywordGroups = parseRepeatedStickerField(req.body.keywords);
        const packId = `personal_${userId}_${uuidv4().slice(0, 8)}`;
        const now = new Date();
        const stickersCol = dbConnection.collection('stickers');
        const packsCol = dbConnection.collection('stickerPacks');
        const gridfs = initializeGridFSHandler();
        const stickerDocs = [];

        for (let index = 0; index < imageEntries.length; index++) {
            const entry = imageEntries[index];
            const stickerId = `sticker_${uuidv4()}`;
            const fileInfo = await gridfs.uploadFile(entry.buffer, stickerId, {
                kind: 'sticker',
                packId: packId,
                stickerId: stickerId,
                mimeType: entry.mimeType,
                uploadedBy: userId,
                ownerId: userId,
                source: 'user-pack'
            });
            const keywords = String(keywordGroups[index] || '')
                .split(',')
                .map(keyword => keyword.trim().toLowerCase())
                .filter(Boolean);
            stickerDocs.push({
                id: stickerId,
                packId: packId,
                mediaId: String(fileInfo.fileId),
                gridfsId: fileInfo.fileId,
                emoji: String(emojis[index] || '').trim(),
                keywords,
                mimeType: entry.mimeType,
                width: null,
                height: null,
                ownerId: userId,
                source: 'user-pack',
                createdAt: now,
                updatedAt: now
            });
        }

        await stickersCol.insertMany(stickerDocs);
        const packDoc = {
            id: packId,
            name: String(req.body.packName || '').trim() || 'My Stickers',
            publisher: String(req.user.username || '').trim() || 'You',
            description: String(req.body.description || '').trim(),
            coverUrl: getStickerDownloadUrl(stickerDocs[0].id),
            stickerIds: stickerDocs.map(sticker => sticker.id),
            isActive: true,
            isPersonal: true,
            ownerId: userId,
            createdAt: now,
            updatedAt: now
        };
        await packsCol.insertOne(packDoc);

        try {
            await logEvent('sticker_pack_created', `User created pack ${packId} with ${stickerDocs.length} stickers`, userId, {
                packId,
                count: stickerDocs.length,
                source: 'user-pack'
            });
        } catch (logErr) {
            console.warn(`[STICKER] Could not log pack upload: ${logErr.message}`);
        }

        res.status(201).json({
            success: true,
            pack: formatStickerPackForClient(packDoc, stickerDocs),
            stickers: stickerDocs.map(formatStickerForClient)
        });
    } catch (err) {
        console.error('User sticker pack upload error:', err);
        res.status(500).json({ error: `Sticker pack upload failed: ${err.message}`, success: false });
    } finally {
        for (const file of (Array.isArray(req.files) ? req.files : [])) {
            if (file.path) {
                try {
                    if (fs.existsSync(file.path)) fs.unlinkSync(file.path);
                } catch (cleanupErr) {
                    console.warn(`[STICKER] Could not clean up pack upload: ${cleanupErr.message}`);
                }
            }
        }
    }
});

app.delete('/api/stickers/:stickerId', verifyToken, async (req, res) => {
    try {
        const sticker = await dbConnection.collection('stickers').findOne({ id: req.params.stickerId });
        if (!sticker) {
            return res.status(404).json({ error: 'Sticker not found', success: false });
        }

        const isAdmin = String(req.user?.role || '').toUpperCase() === 'ADMIN';
        if (!isAdmin && sticker.ownerId !== req.user.userId) {
            return res.status(403).json({ error: 'You can only remove your own stickers', success: false });
        }

        await dbConnection.collection('stickers').deleteOne({ id: sticker.id });
        await dbConnection.collection('stickerPacks').updateMany(
            { stickerIds: sticker.id },
            { $pull: { stickerIds: sticker.id } }
        );

        if (sticker.gridfsId || sticker.mediaId) {
            const gridfs = initializeGridFSHandler();
            try {
                await gridfs.deleteFile(sticker.gridfsId || sticker.mediaId);
            } catch (deleteErr) {
                console.warn(`[STICKER] Could not delete sticker file: ${deleteErr.message}`);
            }
        }

        res.json({ success: true, stickerId: sticker.id });
    } catch (err) {
        console.error('Delete user sticker error:', err);
        res.status(500).json({ error: err.message, success: false });
    }
});

app.post('/api/admin/stickers', verifyToken, requireAdmin, upload.single('sticker'), async (req, res) => {
    try {
        if (!req.file) {
            return res.status(400).json({ error: 'No sticker uploaded (multipart field "sticker")', success: false });
        }

        const packName = String(req.body.packName || '').trim();
        if (!packName) {
            return res.status(400).json({ error: 'packName is required', success: false });
        }

        const allowedTypes = ['image/webp', 'image/png', 'image/jpeg', 'image/gif'];
        if (!allowedTypes.includes(req.file.mimetype)) {
            return res.status(415).json({ error: `Unsupported sticker type: ${req.file.mimetype}`, success: false });
        }
        if (req.file.size > 5 * 1024 * 1024) {
            return res.status(413).json({ error: 'Sticker too large (5MB limit)', success: false });
        }

        const fileBuffer = req.file.buffer || (req.file.path ? fs.readFileSync(req.file.path) : null);
        if (!fileBuffer) {
            return res.status(400).json({ error: 'Sticker file data not available', success: false });
        }

        const packId = String(req.body.packId || '').trim() || `pack_${uuidv4()}`;
        const stickerId = String(req.body.stickerId || '').trim() || `sticker_${uuidv4()}`;
        const now = new Date();
        const stickersCol = dbConnection.collection('stickers');
        const stickerPacksCol = dbConnection.collection('stickerPacks');

        const existingSticker = await stickersCol.findOne({ id: stickerId });
        const gridfs = initializeGridFSHandler();
        const fileInfo = await gridfs.uploadFile(fileBuffer, stickerId, {
            kind: 'sticker',
            packId: packId,
            stickerId: stickerId,
            mimeType: req.file.mimetype,
            uploadedBy: req.user.userId
        });

        if (existingSticker?.gridfsId && String(existingSticker.gridfsId) !== String(fileInfo.fileId)) {
            try {
                await gridfs.deleteFile(existingSticker.gridfsId);
            } catch (deleteErr) {
                console.warn(`[STICKER] Could not delete replaced file: ${deleteErr.message}`);
            }
        }

        const keywords = String(req.body.keywords || '')
            .split(',')
            .map(keyword => keyword.trim().toLowerCase())
            .filter(Boolean);

        const stickerDoc = {
            id: stickerId,
            packId: packId,
            mediaId: String(fileInfo.fileId),
            gridfsId: fileInfo.fileId,
            emoji: String(req.body.emoji || '').trim(),
            keywords: keywords,
            mimeType: req.file.mimetype,
            width: Number(req.body.width) || null,
            height: Number(req.body.height) || null,
            updatedAt: now
        };

        await stickersCol.updateOne(
            { id: stickerId },
            { $set: stickerDoc, $setOnInsert: { createdAt: now } },
            { upsert: true }
        );

        const existingPack = await stickerPacksCol.findOne({ id: packId });
        await stickerPacksCol.updateOne(
            { id: packId },
            {
                $set: {
                    name: packName,
                    publisher: String(req.body.publisher || '').trim(),
                    description: String(req.body.description || '').trim(),
                    coverUrl: existingPack?.coverUrl || getStickerDownloadUrl(stickerId),
                    isActive: true,
                    updatedAt: now
                },
                $setOnInsert: { stickerIds: [], createdAt: now }
            },
            { upsert: true }
        );
        await stickerPacksCol.updateOne({ id: packId }, { $addToSet: { stickerIds: stickerId } });

        const savedSticker = await stickersCol.findOne({ id: stickerId });
        const savedPack = await stickerPacksCol.findOne({ id: packId });

        try {
            await logEvent('sticker_uploaded', `Sticker ${stickerId} uploaded to pack ${packId}`, req.user.userId, {
                stickerId: stickerId,
                packId: packId
            });
        } catch (logErr) {
            console.warn(`[STICKER] Could not log upload: ${logErr.message}`);
        }

        res.status(201).json({
            success: true,
            sticker: formatStickerForClient(savedSticker),
            pack: formatStickerPackForClient(savedPack, await dbConnection.collection('stickers')
                .find({ packId: packId })
                .sort({ createdAt: 1 })
                .toArray())
        });
    } catch (err) {
        console.error('Sticker upload error:', err);
        res.status(500).json({ error: `Sticker upload failed: ${err.message}`, success: false });
    } finally {
        if (req.file?.path) {
            try {
                if (fs.existsSync(req.file.path)) fs.unlinkSync(req.file.path);
            } catch (cleanupErr) {
                console.warn(`[STICKER] Could not clean up upload temp file: ${cleanupErr.message}`);
            }
        }
    }
});

app.delete('/api/admin/stickers/:stickerId', verifyToken, requireAdmin, async (req, res) => {
    try {
        const { stickerId } = req.params;
        const sticker = await dbConnection.collection('stickers').findOne({ id: stickerId });
        if (!sticker) {
            return res.status(404).json({ error: 'Sticker not found', success: false });
        }

        await dbConnection.collection('stickers').deleteOne({ id: stickerId });
        await dbConnection.collection('stickerPacks').updateMany({ stickerIds: stickerId }, { $pull: { stickerIds: stickerId } });

        if (sticker.gridfsId || sticker.mediaId) {
            const gridfs = initializeGridFSHandler();
            await gridfs.deleteFile(sticker.gridfsId || sticker.mediaId);
        }

        res.json({ success: true, stickerId: stickerId });
    } catch (err) {
        console.error('Delete sticker error:', err);
        res.status(500).json({ error: err.message, success: false });
    }
});

app.post('/api/media/:mediaId/download-request', verifyToken, async (req, res) => {
    const { mediaId } = req.params;
    const requesterId = req.user.userId;
    const { reason = 'User requested download' } = req.body;

    try {
        if (!mediaId) {
            return res.status(400).json({ error: 'mediaId is required' });
        }

        const downloadRequestId = uuidv4();
        const now = new Date();

        const requester = await dbConnection.collection('users').findOne({ id: requesterId });

        const downloadRequest = {
            id: downloadRequestId,
            mediaId: mediaId,
            requesterId: requesterId,
            requesterName: requester?.username || 'User',
            requesterAvatar: requester?.avatar || requester?.profile?.profileImageUrl || null,
            status: 'pending',
            reason: reason,
            requestedAt: now,
            respondedAt: null,
            expiresAt: new Date(now.getTime() + 24 * 60 * 60 * 1000),
            approvedDownloadLink: null
        };

        const downloadReqResult = await dbConnection.collection('mediaDownloadRequests').insertOne(downloadRequest);
        if (!downloadReqResult.insertedId) {
            return res.status(500).json({ error: 'Failed to create download request' });
        }

        try {
            const mediaRecord = await dbConnection.collection('chatMedia').findOne({ id: mediaId });
            if (mediaRecord && mediaRecord.senderId) {
                const { broadcastToUser } = require('../websocket/broadcast-utils.js');
                broadcastToUser(global.wsClients, mediaRecord.senderId, 'media.download.requested', {
                    requestId: downloadRequestId,
                    mediaId: mediaId,
                    requesterId: requesterId,
                    requesterName: req.user.username,
                    requesterUsername: req.user.username,
                    reason: reason
                });

                if (pushNotificationManager) {
                    await pushNotificationManager.sendMediaDownloadRequestNotification(mediaRecord.senderId, {
                        userId: requesterId,
                        username: req.user.username
                    }, {
                        mediaId: mediaId,
                        mediaName: mediaRecord.fileName,
                        reason: reason
                    });
                } else {
                    await sendPushNotification(mediaRecord.senderId, {
                        notification: {
                            title: 'Media Download Request',
                            body: `${req.user.username} requested to download your media`,
                            sound: 'default'
                        },
                        data: {
                            type: 'media_download_request',
                            mediaId: mediaId,
                            requestId: downloadRequestId,
                            requesterId: requesterId,
                            requesterName: req.user.username
                        }
                    });
                }
            }
        } catch (broadcastErr) {
            console.warn(`[WARN] Failed to notify media owner: ${broadcastErr.message}`);
        }

        await logEvent('media_download_request', `Download request for media ${mediaId}`, requesterId, {
            mediaId: mediaId,
            requesterId: requesterId,
            requestId: downloadRequestId
        });

        res.status(201).json({
            success: true,
            message: 'Download request sent to media owner',
            requestId: downloadRequestId,
            status: 'pending',
            expiresAt: downloadRequest.expiresAt
        });

    } catch (err) {
        console.error('Media download request error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/media/download-request/:requestId/approve', verifyToken, async (req, res) => {
    const { requestId } = req.params;
    const approverId = req.user.userId;

    try {
        if (!requestId) {
            return res.status(400).json({ error: 'requestId is required' });
        }

        const downloadRequest = await dbConnection.collection('mediaDownloadRequests').findOne({
            id: requestId
        });

        if (!downloadRequest) {
            return res.status(404).json({ error: 'Download request not found' });
        }

        const mediaRecord = await dbConnection.collection('chatMedia').findOne({
            id: downloadRequest.mediaId
        });

        if (!mediaRecord) {
            return res.status(404).json({ error: 'Media not found' });
        }

        if (mediaRecord.senderId !== approverId) {
            return res.status(403).json({ error: 'Only media owner can approve downloads' });
        }

        const now = new Date();
        const updateResult = await dbConnection.collection('mediaDownloadRequests').updateOne(
            { id: requestId },
            {
                $set: {
                    status: 'approved',
                    respondedAt: now,
                    approvedDownloadLink: `/api/media/${downloadRequest.mediaId}/download`
                }
            }
        );

        if (updateResult.modifiedCount === 0) {
            return res.status(400).json({ error: 'Failed to update download request' });
        }

        try {
            const { broadcastToUser } = require('../websocket/broadcast-utils.js');
            broadcastToUser(global.wsClients, downloadRequest.requesterId, 'media.download.approved', {
                requestId: requestId,
                mediaId: downloadRequest.mediaId,
                downloadUrl: `/api/media/${downloadRequest.mediaId}/download`,
                fileName: mediaRecord.fileName,
                mimeType: mediaRecord.mimeType,
                size: mediaRecord.size,
                expiresAt: new Date(now.getTime() + 7 * 24 * 60 * 60 * 1000),
                encrypted: mediaRecord.encrypted || false,
                encryptionKey: mediaRecord.encryptionKey || null,
                iv: mediaRecord.iv || null
            });

            try {
                if (pushNotificationManager) {
                    await pushNotificationManager.sendMediaApprovedNotification(downloadRequest.requesterId, {
                        mediaId: downloadRequest.mediaId,
                        mediaName: mediaRecord.fileName,
                        downloadUrl: `/api/media/${downloadRequest.mediaId}/download`,
                        mediaKey: mediaRecord.encryptionKey
                    });
                } else {
                    await sendPushNotification(downloadRequest.requesterId, {
                        notification: {
                            title: 'Media Download Approved',
                            body: `Your request to download media has been approved`,
                            sound: 'default'
                        },
                        data: {
                            type: 'media_download_approved',
                            mediaId: downloadRequest.mediaId,
                            requestId: requestId,
                            encrypted: (mediaRecord.encrypted || false).toString()
                        }
                    });
                }
            } catch (fcmErr) {
                console.warn(`[WARN] FCM push notification failed for media approval: ${fcmErr.message}`);
            }
        } catch (broadcastErr) {
            console.warn(`[WARN] Failed to broadcast media approval: ${broadcastErr.message}`);
        }

        await logEvent('media_download_approved', `Download request approved for media ${downloadRequest.mediaId}`, approverId, {
            requestId: requestId,
            mediaId: downloadRequest.mediaId,
            requesterId: downloadRequest.requesterId
        });

        res.json({
            success: true,
            message: 'Download request approved',
            mediaId: downloadRequest.mediaId,
            fileName: mediaRecord.fileName,
            mimeType: mediaRecord.mimeType,
            size: mediaRecord.size,
            downloadLink: `/api/media/${downloadRequest.mediaId}/download`,
            expiresAt: new Date(now.getTime() + 7 * 24 * 60 * 60 * 1000),
            encrypted: mediaRecord.encrypted || false,
            encryptionKey: mediaRecord.encryptionKey || null,
            iv: mediaRecord.iv || null
        });

    } catch (err) {
        console.error('Approve download request error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/media/download-request/:requestId/deny', verifyToken, async (req, res) => {
    const { requestId } = req.params;
    const denierId = req.user.userId;
    const { reason = 'Request denied' } = req.body;

    try {
        if (!requestId) {
            return res.status(400).json({ error: 'requestId is required' });
        }

        const downloadRequest = await dbConnection.collection('mediaDownloadRequests').findOne({
            id: requestId
        });

        if (!downloadRequest) {
            return res.status(404).json({ error: 'Download request not found' });
        }

        const now = new Date();
        const updateResult = await dbConnection.collection('mediaDownloadRequests').updateOne(
            { id: requestId },
            {
                $set: {
                    status: 'denied',
                    respondedAt: now
                }
            }
        );

        if (updateResult.modifiedCount === 0) {
            return res.status(400).json({ error: 'Failed to update download request' });
        }

        try {
            const { broadcastToUser } = require('../websocket/broadcast-utils.js');
            broadcastToUser(global.wsClients, downloadRequest.requesterId, 'media.download.denied', {
                requestId: requestId,
                mediaId: downloadRequest.mediaId,
                reason: reason
            });
        } catch (broadcastErr) {
            console.warn(`[WARN] Failed to broadcast media denial: ${broadcastErr.message}`);
        }

        await logEvent('media_download_denied', `Download request denied for media ${downloadRequest.mediaId}`, denierId, {
            requestId: requestId,
            mediaId: downloadRequest.mediaId,
            requesterId: downloadRequest.requesterId
        });

        res.json({
            success: true,
            message: 'Download request denied',
            reason: reason
        });

    } catch (err) {
        console.error('Deny download request error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/media/download-requests/pending', verifyToken, async (req, res) => {
    const userId = req.user.userId;

    try {
        const ownedMedia = await dbConnection.collection('chatMedia').find({ senderId: userId }).project({ id: 1 }).toArray();
        const ownedMediaIds = ownedMedia.map(m => m.id).filter(Boolean);

        if (ownedMediaIds.length === 0) {
            return res.json({ success: true, count: 0, requests: [] });
        }

        const pendingRequests = await dbConnection.collection('mediaDownloadRequests')
            .find({
                status: 'pending',
                mediaId: { $in: ownedMediaIds }
            })
            .sort({ requestedAt: -1 })
            .limit(100)
            .toArray();

        res.json({
            success: true,
            count: pendingRequests.length,
            requests: pendingRequests.map(req => ({
                requestId: req.id,
                mediaId: req.mediaId,
                requesterId: req.requesterId,
                requesterName: req.requesterName || 'User',
                requesterAvatar: req.requesterAvatar || null,
                reason: req.reason,
                requestedAt: req.requestedAt,
                expiresAt: req.expiresAt,
                status: req.status
            }))
        });

    } catch (err) {
        console.error('Get download requests error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/:groupId/deletion-vote/initiate', verifyToken, async (req, res) => {
    const { groupId } = req.params;
    const { groupName } = req.body;
    const initiatorId = req.user.userId;

    try {
        if (!groupId || !groupName) {
            return res.status(400).json({ error: 'groupId and groupName are required' });
        }

        const group = await dbConnection.collection('groups').findOne({
            id: groupId,
            adminId: initiatorId
        });

        if (!group) {
            return res.status(403).json({ error: 'Only group admin can initiate deletion vote' });
        }

        const voteId = uuidv4();
        const now = new Date();
        const expiresAt = new Date(now.getTime() + 24 * 60 * 60 * 1000);

        const totalMembers = group.members ? group.members.length : 0;

        const groupVote = {
            id: voteId,
            groupId: groupId,
            groupName: groupName,
            voteType: 'deletion',
            status: 'active',
            initiatorId: initiatorId,
            initiatorUsername: req.user.username,
            createdAt: now,
            expiresAt: expiresAt,
            totalMembers: totalMembers,
            approvalThreshold: 50,
            votes: [],
            approvalCount: 0,
            rejectionCount: 0
        };

        const groupVoteResult = await dbConnection.collection('groupDeletionVotes').insertOne(groupVote);
        if (!groupVoteResult.insertedId) {
            return res.status(500).json({ error: 'Failed to create deletion vote' });
        }

        await logEvent('group_deletion_vote_initiated',
            `Group deletion vote started for group: ${groupName}`,
            initiatorId,
            { groupId, voteId, totalMembers }
        );

        res.status(201).json({
            success: true,
            voteId: voteId,
            message: `Group deletion vote started for "${groupName}"`,
            votingPeriodHours: 24,
            totalMembers: totalMembers,
            approvalsNeeded: Math.ceil(totalMembers * 0.5) + 1
        });

    } catch (err) {
        console.error('Initiate group deletion vote error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/:groupId/deletion-vote/:voteId/vote', verifyToken, async (req, res) => {
    const { groupId, voteId } = req.params;
    const { vote } = req.body;
    const voterId = req.user.userId;

    try {
        if (typeof vote !== 'boolean') {
            return res.status(400).json({ error: 'vote must be true (approve) or false (reject)' });
        }

        const groupVote = await dbConnection.collection('groupDeletionVotes').findOne({
            id: voteId,
            groupId: groupId,
            status: 'active'
        });

        if (!groupVote) {
            return res.status(404).json({ error: 'Voting period has ended or vote not found' });
        }

        const alreadyVoted = groupVote.votes.some(v => v.voterId === voterId);
        if (alreadyVoted) {
            return res.status(409).json({ error: 'You have already voted on this' });
        }

        const group = await dbConnection.collection('groups').findOne({
            id: groupId
        });

        if (!group || !group.members.includes(voterId)) {
            return res.status(403).json({ error: 'Only group members can vote' });
        }

        const now = new Date();
        const updateResult = await dbConnection.collection('groupDeletionVotes').updateOne(
            { id: voteId },
            {
                $push: {
                    votes: {
                        voterId: voterId,
                        vote: vote,
                        votedAt: now
                    }
                },
                $inc: {
                    ...(vote ? { approvalCount: 1 } : { rejectionCount: 1 })
                }
            }
        );

        if (updateResult.modifiedCount === 0) {
            return res.status(400).json({ error: 'Failed to record vote' });
        }

        const updatedVote = await dbConnection.collection('groupDeletionVotes').findOne({
            id: voteId
        });

        const approvalPercentage = updatedVote.totalMembers > 0
            ? Math.round((updatedVote.approvalCount / updatedVote.totalMembers) * 100)
            : 0;

        const isApproved = updatedVote.approvalCount > (updatedVote.totalMembers * 0.5);

        if (isApproved) {
            await dbConnection.collection('groupDeletionVotes').updateOne(
                { id: voteId },
                { $set: { status: 'approved' } }
            );

            await dbConnection.collection('groups').deleteOne({ id: groupId });

            await logEvent('group_deleted', `Group deleted by member vote: ${groupVote.groupName}`, voterId);
        }

        await logEvent('group_vote_cast', `Vote cast on group deletion: ${groupId}`, voterId, {
            voteId: voteId,
            vote: vote ? 'approved' : 'rejected',
            approvalPercentage: approvalPercentage
        });

        res.json({
            success: true,
            voteId: voteId,
            voteRecorded: vote ? 'approve' : 'reject',
            approvalPercentage: approvalPercentage,
            totalVotesCast: updatedVote.votes.length,
            totalMembers: updatedVote.totalMembers,
            voteApproved: isApproved
        });

    } catch (err) {
        console.error('Cast group deletion vote error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/groups/:groupId/votes/active', verifyToken, async (req, res) => {
    const { groupId } = req.params;
    const userId = req.user.userId;

    try {
        const [deletionVotes, historyVotes] = await Promise.all([
            dbConnection.collection('groupDeletionVotes')
                .find({
                    groupId: groupId,
                    status: 'active'
                })
                .toArray(),
            dbConnection.collection('clearHistoryVotes')
                .find({
                    groupId: groupId,
                    status: 'active'
                })
                .toArray()
        ]);

        const deletionVotesWithStatus = deletionVotes.map(vote => {
            const hasVoted = vote.votes.some(v => v.voterId === userId);
            const approvalPercentage = vote.totalMembers > 0
                ? Math.round((vote.approvalCount / vote.totalMembers) * 100)
                : 0;

            return {
                voteId: vote.id,
                voteType: vote.voteType || 'DELETION',
                groupName: vote.groupName,
                initiatorUsername: vote.initiatorUsername,
                status: vote.status,
                approvalThreshold: vote.approvalThreshold,
                totalMembers: vote.totalMembers,
                approvingVotes: vote.approvalCount,
                rejectingVotes: vote.rejectionCount,
                approvalPercentage: approvalPercentage,
                hasUserVoted: hasVoted,
                expiresAt: vote.expiresAt instanceof Date ? vote.expiresAt.getTime() : new Date(vote.expiresAt).getTime(),
                createdAt: vote.createdAt instanceof Date ? vote.createdAt.getTime() : new Date(vote.createdAt).getTime()
            };
        });

        const historyVotesWithStatus = historyVotes.map(vote => {
            const hasVoted = !!(vote.votes && vote.votes[userId]);
            const approvalPercentage = vote.memberCount > 0
                ? Math.round((vote.voteCount.yes / vote.memberCount) * 100)
                : 0;

            return {
                voteId: vote.id,
                voteType: 'CLEAR_HISTORY',
                groupName: vote.groupName || 'Group',
                initiatorUsername: vote.initiatorUsername,
                status: vote.status,
                approvalThreshold: vote.memberCount > 0 ? Math.round((Math.max(1, Math.floor(vote.memberCount / 2)) / vote.memberCount) * 100) : 50,
                totalMembers: vote.memberCount,
                approvingVotes: vote.voteCount.yes,
                rejectingVotes: vote.voteCount.no,
                approvalPercentage: approvalPercentage,
                hasUserVoted: hasVoted,
                expiresAt: new Date(vote.expiresAt).getTime(),
                createdAt: new Date(vote.createdAt).getTime()
            };
        });

        const allVotes = [...deletionVotesWithStatus, ...historyVotesWithStatus];

        res.json({
            success: true,
            count: allVotes.length,
            votes: allVotes
        });

    } catch (err) {
        console.error('Get active votes error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/groups/:groupId/votes/:voteId/results', verifyToken, async (req, res) => {
    const { groupId, voteId } = req.params;

    try {
        const vote = await dbConnection.collection('groupDeletionVotes').findOne({
            id: voteId,
            groupId: groupId
        });

        if (!vote) {
            return res.status(404).json({ error: 'Vote not found' });
        }

        const approvalPercentage = vote.totalMembers > 0
            ? Math.round((vote.approvalCount / vote.totalMembers) * 100)
            : 0;

        const isApproved = vote.approvalCount > (vote.totalMembers * 0.5);

        res.json({
            success: true,
            voteId: voteId,
            voteType: vote.voteType,
            status: vote.status,
            approved: isApproved,
            approvalPercentage: approvalPercentage,
            totalMembers: vote.totalMembers,
            approvingVotes: vote.approvalCount,
            rejectingVotes: vote.rejectionCount,
            votesReceived: vote.votes.length,
            result: isApproved ? 'approved' : 'rejected',
            expiresAt: vote.expiresAt.getTime(),
            completedAt: vote.completedAt ? vote.completedAt.getTime() : null
        });

    } catch (err) {
        console.error('Get vote results error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/chat/:recipientId/files', verifyToken, async (req, res) => {
    const { recipientId } = req.params;
    const userId = req.user.userId;

    try {
        const files = await dbConnection.collection('Files').find({
            $or: [
                { chatWithUser: recipientId, uploadedBy: userId },
                { chatWithUser: userId, uploadedBy: recipientId }
            ]
        }).sort({ uploadedAt: -1 }).toArray();

        res.json({
            success: true,
            files: files.map(file => ({
                fileId: file.fileId,
                fileName: file.fileName,
                fileSize: file.fileSize,
                mimeType: file.mimeType,
                uploadedBy: file.uploadedBy,
                uploadedAt: file.uploadedAt
            }))
        });

    } catch (err) {
        console.error('Get chat files error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/messages/:messageId/files', verifyToken, async (req, res) => {
    const { messageId } = req.params;
    const { fileId } = req.body;
    const userId = req.user.userId;

    try {
        const fileRecord = await dbConnection.collection('Files').findOne({ fileId });
        if (!fileRecord || fileRecord.uploadedBy !== userId) {
            return res.status(404).json({ error: 'File not found or access denied' });
        }

        await dbConnection.collection('Files').updateOne(
            { fileId },
            {
                $set: {
                    messageId: messageId,
                    chatWithUser: null,
                    updatedAt: new Date()
                }
            }
        );

        await logEvent('file_attach', `File ${fileId} attached to message ${messageId}`, userId, {
            fileId: fileId,
            messageId: messageId
        });

        res.json({ success: true });

    } catch (err) {
        console.error('Attach file error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/:groupId/messages/:messageId/files', verifyToken, async (req, res) => {
    const { groupId, messageId } = req.params;
    const { fileId } = req.body;
    const userId = req.user.userId;

    try {
        const group = await dbConnection.collection('groups').findOne({
            $or: [{ id: groupId }, { groupId: groupId }]
        });
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const isMember = Array.isArray(group.members) && group.members.some(m => m && (typeof m === 'object' ? (m.userId || m.id) : m) === userId);
        if (!isMember) {
            return res.status(403).json({ error: 'Not a member of this group' });
        }

        // Message content is device-owned; only file metadata is kept here.

        const fileRecord = await dbConnection.collection('Files').findOne({ fileId });
        if (!fileRecord || fileRecord.uploadedBy !== userId) {
            return res.status(404).json({ error: 'File not found or access denied' });
        }

        await dbConnection.collection('Files').updateOne(
            { fileId },
            {
                $set: {
                    messageId: messageId,
                    messageType: 'group',
                    groupId: group.id || groupId,
                    updatedAt: new Date()
                }
            }
        );

        await logEvent('file_attach_group', `File ${fileId} attached to group message ${messageId}`, userId, {
            fileId: fileId,
            messageId: messageId,
            groupId: group.id || groupId
        });

        res.json({ success: true });

    } catch (err) {
        console.error('Attach file to group message error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/users/:userId/fcm-token', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const { fcmToken, deviceName } = req.body;
    const requestUserId = req.user.userId;

    try {
        if (!dbConnection || !dbConnection.isConnected) {
            console.error('[ FCM TOKEN] Database not connected');
            return res.status(503).json({
                error: 'Database unavailable. Please try again in a moment.',
                status: 'db_unavailable'
            });
        }

        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot register token for another user' });
        }

        const fcmConfig = await dbConnection.collection('systemConfig').findOne({ configType: 'fcm' });
        const maxTokens = fcmConfig?.settings?.maxTokensPerUser || 5;

        // a device token can only belong to ONE account: strip it from any other
        // registered account first so logging in with a new account stops pushes
        // from being delivered to the previously logged-in account
        const reassigned = await dbConnection.collection('FCMTokens').deleteMany({
            fcmToken: fcmToken,
            userId: { $ne: userId }
        });
        if (reassigned.deletedCount > 0) {
            console.log(`[OK] Reassigned FCM token from ${reassigned.deletedCount} other account(s) to user ${userId}`);
        }

        const existingTokens = await dbConnection.collection('FCMTokens').find({ userId }).toArray();

        if (existingTokens.length >= maxTokens) {
            const oldestToken = existingTokens.reduce((oldest, current) => {
                const oldestDate = new Date(oldest.registeredAt || oldest.lastUsedAt || new Date());
                const currentDate = new Date(current.registeredAt || current.lastUsedAt || new Date());
                return currentDate < oldestDate ? current : oldest;
            });

            await dbConnection.collection('FCMTokens').deleteOne({ _id: oldestToken._id });
            console.log(`[OK] Auto-removed oldest FCM token for user ${userId} to make room for new device`);
        }

        const tokenExists = existingTokens.some(token => token.fcmToken === fcmToken);
        if (tokenExists) {
            await dbConnection.collection('FCMTokens').updateOne(
                { userId, fcmToken },
                {
                    $set: {
                        deviceName: deviceName || 'Unknown Device',
                        lastUsedAt: new Date(),
                        updatedAt: new Date()
                    }
                }
            );
            console.log(`[OK] Updated existing FCM token for user ${userId}`);
        } else {
            const fcmInsertResult = await dbConnection.collection('FCMTokens').insertOne({
                _id: new ObjectId(),
                userId: userId,
                fcmToken: fcmToken,
                deviceId: req.body.deviceId || req.user.deviceId || '',
                deviceName: deviceName || 'Unknown Device',
                registeredAt: new Date(),
                lastUsedAt: new Date()
            });
            if (!fcmInsertResult.insertedId) {
                return res.status(500).json({ error: 'Failed to register FCM token' });
            }
            console.log(`[OK] Registered new FCM token for user ${userId} on device ${deviceName}`);
        }

        await logEvent('fcm_token_register', `FCM token registered for user ${userId}`, userId, {
            deviceName: deviceName,
            tokenCount: Math.max(1, Math.min(existingTokens.length, maxTokens))
        });

        res.status(201).json({
            success: true,
            message: 'FCM token registered successfully'
        });

    } catch (err) {
        console.error('FCM token registration error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/users/:userId/fcm-token', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const { fcmToken, deviceId } = req.body || {};
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot unregister token for another user' });
        }

        // scope: specific token > this device (when requested) > all tokens of the user
        let filter;
        if (fcmToken) {
            filter = { userId, fcmToken };
        } else if (deviceId) {
            filter = { userId, $or: [{ deviceId: deviceId }, { deviceId: { $exists: false } }] };
        } else {
            filter = { userId };
        }

        const result = await dbConnection.collection('FCMTokens').deleteMany(filter);

        // idempotent: unregistering an already-removed token is not an error
        if (result.deletedCount === 0) {
            console.log(`[OK] FCM token unregister for user ${userId}: nothing to delete (already removed)`);
            return res.json({ success: true, deletedCount: 0 });
        }

        await logEvent('fcm_token_unregister', `FCM token unregistered for user ${userId}`, userId, {
            fcmToken: fcmToken,
            deletedCount: result.deletedCount
        });

        res.json({ success: true, deletedCount: result.deletedCount });

    } catch (err) {
        console.error('FCM token unregistration error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/notifications/send-fcm', verifyToken, async (req, res) => {
    const { userId, title, message, type, data } = req.body;
    const requestUserId = req.user.userId;

    try {
        const user = await dbConnection.collection('users').findOne({ id: requestUserId });
        if (!user || user.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Insufficient permissions' });
        }

        const targetUser = await dbConnection.collection('users').findOne({ id: userId });
        if (!targetUser) {
            return res.status(404).json({ error: 'Target user not found' });
        }

        const fcmTokens = await dbConnection.collection('FCMTokens').find({ userId }).toArray();

        if (fcmTokens.length === 0) {
            return res.status(400).json({ error: 'User has no registered FCM tokens' });
        }

        const notification = {
            data: {
                type: type || 'message',
                title: title,
                body: message,
                senderId: requestUserId,
                ...data
            },
            notification: {
                title: title,
                body: message,
                sound: 'default'
            }
        };

        await logEvent('fcm_notification_sent', `FCM notification sent to user ${userId}`, requestUserId, {
            targetUserId: userId,
            title: title,
            type: type,
            tokenCount: fcmTokens.length
        });

        res.json({
            success: true,
            message: `Notification queued for ${fcmTokens.length} devices`,
            notification: notification
        });

    } catch (err) {
        console.error('Send FCM notification error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/notifications/subscribe', verifyToken, async (req, res) => {
    const { topic } = req.body;
    const userId = req.user.userId;

    try {
        const fcmConfig = await dbConnection.collection('systemConfig').findOne({ configType: 'fcm' });
        const allowedTopics = fcmConfig?.settings?.defaultTopics || ['messages', 'calls', 'system'];

        if (!allowedTopics.includes(topic)) {
            return res.status(400).json({
                error: `Topic not allowed. Allowed topics: ${allowedTopics.join(', ')}`
            });
        }

        await logEvent('topic_subscribe', `User ${userId} subscribed to topic ${topic}`, userId, {
            topic: topic
        });

        res.json({
            success: true,
            message: `Subscribed to topic: ${topic}`
        });

    } catch (err) {
        console.error('Subscribe to topic error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/notifications/register-token', verifyToken, async (req, res) => {
    const { fcmToken, fcm_token, platform = 'android', deviceName, device_name } = req.body;
    const userId = req.user.userId;

    const token = fcmToken || fcm_token;
    const device = deviceName || device_name || 'Android Device';

    if (!token) {
        return res.status(400).json({ error: 'fcmToken or fcm_token is required' });
    }

    try {
        const fcmConfig = await dbConnection.collection('systemConfig').findOne({ configType: 'fcm' });
        const maxTokens = fcmConfig?.settings?.maxTokensPerUser || 5;

        // a device token can only belong to ONE account: strip it from any other
        // registered account first so logging in with a new account stops pushes
        // from being delivered to the previously logged-in account
        const reassigned = await dbConnection.collection('FCMTokens').deleteMany({
            fcmToken: token,
            userId: { $ne: userId }
        });
        if (reassigned.deletedCount > 0) {
            console.log(`[OK] Reassigned FCM token from ${reassigned.deletedCount} other account(s) to user ${userId}`);
        }

        const existingTokens = await dbConnection.collection('FCMTokens').find({ userId }).toArray();

        if (existingTokens.length >= maxTokens) {
            const oldestToken = existingTokens.reduce((oldest, current) => {
                const oldestDate = new Date(oldest.registeredAt || oldest.lastUsedAt || new Date());
                const currentDate = new Date(current.registeredAt || current.lastUsedAt || new Date());
                return currentDate < oldestDate ? current : oldest;
            });
            await dbConnection.collection('FCMTokens').deleteOne({ _id: oldestToken._id });
        }

        const tokenExists = existingTokens.find(t => t.fcmToken === token);
        if (tokenExists) {
            await dbConnection.collection('FCMTokens').updateOne(
                { userId, fcmToken: token },
                {
                    $set: {
                        deviceName: device,
                        platform: platform,
                        lastUsedAt: new Date(),
                        updatedAt: new Date()
                    }
                }
            );
        } else {
            await dbConnection.collection('FCMTokens').insertOne({
                _id: new ObjectId(),
                userId: userId,
                fcmToken: token,
                deviceId: req.user.deviceId || '',
                platform: platform,
                deviceName: device,
                registeredAt: new Date(),
                lastUsedAt: new Date()
            });
        }

        await logEvent('fcm_token_register_compat', `FCM token registered via compat endpoint for user ${userId}`, userId);

        res.json({
            success: true,
            message: 'FCM token registered successfully'
        });
    } catch (err) {
        console.error('Register FCM token compat error:', err);
        res.status(500).json({ error: err.message });
    }
});
app.post('/api/notifications/unsubscribe', verifyToken, async (req, res) => {
    const { topic } = req.body;
    const userId = req.user.userId;

    try {
        await logEvent('topic_unsubscribe', `User ${userId} unsubscribed from topic ${topic}`, userId, {
            topic: topic
        });

        res.json({
            success: true,
            message: `Unsubscribed from topic: ${topic}`
        });

    } catch (err) {
        console.error('Unsubscribe from topic error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/notifications/history', verifyToken, async (req, res) => {
    const userId = req.user.userId;
    const { limit = 50, offset = 0 } = req.query;

    try {
        const notifications = await dbConnection.collection('logs').find({
            userId: userId,
            event: { $in: [
                'fcm_notification_sent',
                'message_received',
                'message_sent',
                'call_initiated',
                'friend_request_sent',
                'friend_request_received',
                'friend_accepted',
                'media_download_request',
                'media_approved',
                'media_denied'
            ] }
        })
        .sort({ timestamp: -1 })
        .limit(parseInt(limit))
        .skip(parseInt(offset))
        .toArray();

        res.json({
            success: true,
            notifications: notifications,
            pagination: {
                limit: parseInt(limit),
                offset: parseInt(offset),
                hasMore: notifications.length === parseInt(limit)
            }
        });

    } catch (err) {
        console.error('Get notification history error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/notifications/pending', verifyToken, async (req, res) => {
    const userId = req.user.userId;
    const lastFetchTime = req.query.lastFetch ? new Date(parseInt(req.query.lastFetch)) : new Date(0);

    try {
        console.log(`[ Pending Notifications] Fetching for user ${userId} since ${lastFetchTime.toISOString()}`);

        const messages = [];

        const calls = await dbConnection.collection('calls').find({
            recipientId: userId,
            status: 'missed',
            timestamp: { $gt: lastFetchTime }
        })
        .sort({ timestamp: -1 })
        .limit(10)
        .toArray();

        const formattedMessages = messages.map(msg => ({
            chatId: msg.chatId || msg.senderId,
            senderId: msg.senderId,
            senderName: msg.senderName || 'Unknown',
            senderAvatar: msg.senderAvatar,
            content: msg.content || msg.message || '',
            timestamp: msg.timestamp.getTime()
        }));

        const formattedCalls = calls.map(call => ({
            callerId: call.callerId,
            callerName: call.callerName || 'Unknown',
            callerAvatar: call.callerAvatar,
            callType: call.type || 'audio',
            timestamp: call.timestamp.getTime()
        }));

        console.log(`[ Pending Notifications] Returning ${formattedMessages.length} messages, ${formattedCalls.length} calls`);

        res.json({
            success: true,
            messages: formattedMessages,
            calls: formattedCalls,
            fetchedAt: new Date().getTime()
        });

    } catch (err) {
        console.error('[ Pending Notifications Error]', err);
        res.status(500).json({
            error: err.message,
            messages: [],
            calls: []
        });
    }
});

app.post('/api/keys/exchange/:peerId', verifyToken, async (req, res) => {
    const { peerId } = req.params;
    const { publicKey } = req.body;
    const userId = req.user.userId;

    try {
        const encryptionConfig = await dbConnection.collection('systemConfig').findOne({ configType: 'encryption' });
        const keyAlgorithm = encryptionConfig?.settings?.keyAlgorithm || 'RSA';
        const keySize = encryptionConfig?.settings?.keySize || 2048;

        if (!publicKey || publicKey.length < 100) {
            return res.status(400).json({ error: 'Invalid public key format' });
        }

        await dbConnection.collection('PublicKeys').updateOne(
            { userId, peerId },
            {
                $set: {
                    publicKey: publicKey,
                    keyType: keyAlgorithm,
                    keySize: keySize,
                    updatedAt: new Date()
                }
            },
            { upsert: true }
        );

        const userPublicKey = await dbConnection.collection('users').findOne({ id: userId });

        await logEvent('key_exchange', `Public key exchanged with peer ${peerId}`, userId, {
            peerId: peerId,
            keyAlgorithm: keyAlgorithm,
            keySize: keySize
        });

        res.json({
            success: true,
            peerPublicKey: publicKey,
            userPublicKey: userPublicKey?.encryption?.publicKey || null,
            keyInfo: {
                algorithm: keyAlgorithm,
                keySize: keySize
            }
        });

    } catch (err) {
        console.error('Key exchange error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/keys/:userId', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const requestUserId = req.user.userId;

    try {
        const user = await dbConnection.collection('users').findOne({ id: userId });

        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const publicKey = user?.encryption?.publicKey || null;
        const keyInfo = user?.encryption || {};

        res.json({
            success: true,
            publicKey: publicKey,
            keyInfo: {
                algorithm: keyInfo.keyType || 'RSA',
                keySize: keyInfo.keySize || 2048,
                createdAt: keyInfo.createdAt
            }
        });

    } catch (err) {
        console.error('Get public key error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/users/:userId/profile', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const { username, bio, status, privacyLevel, tags, pronouns } = req.body;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot update another user\'s profile' });
        }

        const user = await dbConnection.collection('users').findOne({ id: userId });
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const updateData = {};

        if (username && typeof username === 'string' && username.trim()) {
            const existingUser = await dbConnection.collection('users').findOne({
                username: username,
                id: { $ne: userId }
            });

            if (existingUser) {
                return res.status(409).json({ error: 'Username already taken' });
            }

            updateData['username'] = username;
        }

        const finalBio = bio ?? (req.body.profile && req.body.profile.bio);
        const finalStatus = status ?? (req.body.profile && req.body.profile.status);
        const finalDisplayName = req.body.displayName || (req.body.profile && req.body.profile.displayName);
        const finalPrivacyLevel = privacyLevel || (req.body.profile && req.body.profile.privacyLevel);

        if (finalBio !== undefined && finalBio !== null && typeof finalBio === 'string') {
            updateData['profile.bio'] = finalBio;
            updateData['profile.aboutBio'] = finalBio;
        }
        if (finalStatus !== undefined && finalStatus !== null && typeof finalStatus === 'string') {
            updateData['profile.status'] = finalStatus;
        }
        if (finalDisplayName !== undefined && finalDisplayName !== null && typeof finalDisplayName === 'string') {
            updateData['profile.displayName'] = finalDisplayName;
            updateData['displayName'] = finalDisplayName;
        }
        if (finalPrivacyLevel !== undefined && finalPrivacyLevel !== null && typeof finalPrivacyLevel === 'string') {
            updateData['profile.privacyLevel'] = finalPrivacyLevel;
        }
        if (tags !== undefined && Array.isArray(tags)) {
            updateData['profile.tags'] = tags.filter(t => typeof t === 'string' && t.trim()).map(t => t.trim());
        }
        if (pronouns !== undefined && pronouns !== null) {
            updateData['profile.pronouns'] = (typeof pronouns === 'string' && pronouns.trim()) ? pronouns.trim() : '';
        }

        // Accept both the nested object and flat fields from older clients.
        // Missing keys keep their previous value instead of silently becoming
        // 'friends', which made every partial save reset unrelated toggles.
        const privacyInput = (req.body.privacySettings && typeof req.body.privacySettings === 'object')
            ? req.body.privacySettings
            : req.body;
        if (req.body.privacySettings !== undefined ||
            PRIVACY_SETTING_KEYS.some(key => req.body[key] !== undefined) ||
            req.body.profilePhoto !== undefined || req.body.profileImage !== undefined) {
            updateData['profile.privacySettings'] = normalizePrivacySettings(
                privacyInput,
                user.profile?.privacySettings
            );
        }

        updateData['profile.lastUpdated'] = new Date();
        updateData['updatedAt'] = new Date();

        const result = await dbConnection.collection('users').updateOne(
            { id: userId },
            { $set: updateData }
        );

        if (result.matchedCount === 0) {
            return res.status(404).json({ error: 'User not found' });
        }

        await logEvent('profile_update', `Profile updated for user ${userId}`, userId, {
            fields: Object.keys(updateData)
        });

        try {
            const { notifyUserProfileUpdated } = require('../websocket/broadcast-utils.js');
            const userWithFriends = await dbConnection.collection('users').findOne({ id: userId });
            const friends = (userWithFriends && userWithFriends.friends) || [];
            notifyUserProfileUpdated(global.wsClients, userId, updateData, friends);
        } catch (broadcastErr) {
            console.warn(`[WARN] Failed to broadcast profile update: ${broadcastErr.message}`);
        }

        res.json({
            success: true,
            profile: updateData
        });

    } catch (err) {
        console.error('Update profile error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/users/:userId/privacy-settings', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Can only view your own privacy settings' });
        }

        const user = await dbConnection.collection('users').findOne({ id: userId });
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const privacySettings = normalizePrivacySettings(user.profile?.privacySettings);

        res.json({
            success: true,
            privacySettings,
            settings: privacySettings
        });
    } catch (err) {
        console.error('Get privacy settings error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/users/:userId/privacy-settings', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Can only update your own privacy settings' });
        }

        const user = await dbConnection.collection('users').findOne({ id: userId });
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const input = (req.body.privacySettings && typeof req.body.privacySettings === 'object')
            ? req.body.privacySettings
            : req.body;
        const privacySettings = normalizePrivacySettings(input, user.profile?.privacySettings);

        const updateData = {
            'profile.privacySettings': privacySettings,
            'profile.lastUpdated': new Date(),
            'updatedAt': new Date()
        };

        const result = await dbConnection.collection('users').updateOne(
            { id: userId },
            { $set: updateData }
        );

        if (result.matchedCount === 0) {
            return res.status(404).json({ error: 'User not found' });
        }

        res.json({
            success: true,
            privacySettings,
            settings: privacySettings,
            message: 'Privacy settings updated successfully'
        });
    } catch (err) {
        console.error('Update privacy settings error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/users/:userId/profile-image', (req, res, next) => {
    if (req.is('application/json')) {
        return next();
    }
    upload.single('profileImage')(req, res, next);
}, verifyToken, async (req, res) => {
    const { userId } = req.params;
    const requestUserId = req.user?.userId;

    console.log('[UPLOAD] Profile image POST request:', {
        urlUserId: userId,
        tokenUserId: requestUserId,
        hasFile: !!req.file,
        fileName: req.file?.originalname,
        fileSize: req.file?.size,
        mimeType: req.file?.mimetype,
        hasAuth: !!req.user,
        authHeaders: req.headers.authorization ? 'YES' : 'NO',
        contentType: req.headers['content-type']
    });

    try {
        if (userId !== requestUserId) {
            console.error('[UPLOAD] USER MISMATCH:', { urlUserId, requestUserId });
            return res.status(403).json({
                error: 'Cannot upload profile image for another user',
                details: `URL userId (${userId}) != Token userId (${requestUserId})`
            });
        }

        let base64Image, mimeType, originalname, fileSize;

        if (req.file) {
            const allowedTypes = ['image/jpeg', 'image/png', 'image/gif', 'image/webp'];
            if (!allowedTypes.includes(req.file.mimetype)) {
                return res.status(415).json({ error: `Image type not allowed. Allowed types: ${allowedTypes.join(', ')}` });
            }
            const fileBuffer = fs.readFileSync(req.file.path);
            base64Image = fileBuffer.toString('base64');
            mimeType = req.file.mimetype;
            originalname = req.file.originalname;
            fileSize = req.file.size;
        } else if (req.body && req.body.image) {
            base64Image = req.body.image;
            mimeType = req.body.mimeType || 'image/jpeg';
            originalname = 'upload.' + (mimeType.split('/')[1] || 'jpg');
            fileSize = Math.round(base64Image.length * 0.75);
        } else {
            return res.status(400).json({ error: 'No profile image uploaded. Send multipart with field "profileImage" or JSON with "image" (base64).' });
        }

        const imageId = uuidv4();
        const imageUrl = `/api/users/${userId}/profile-image/${imageId}`;

        console.log('[UPLOAD] Storing image:', { userId, imageId, fileName: originalname, size: fileSize });

        const imagesCollection = dbConnection.collection('profile_images');
        const imageInsertResult = await imagesCollection.insertOne({
            imageId: imageId,
            userId: userId,
            filename: originalname,
            mimetype: mimeType,
            base64Data: base64Image,
            fileSize: fileSize,
            createdAt: new Date(),
            updatedAt: new Date()
        });

        if (!imageInsertResult.insertedId) {
            console.error('[UPLOAD] DB INSERT FAILED');
            return res.status(500).json({
                error: 'Failed to store image in database',
                success: false
            });
        }

        console.log('[UPLOAD] Image stored:', { insertedId: imageInsertResult.insertedId });

        const profileUpdateResult = await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $set: {
                    'profile.profileImageUrl': imageUrl,
                    'profile.profileImageId': imageId,
                    'profile.lastUpdated': new Date(),
                    updatedAt: new Date()
                }
            }
        );

        if (profileUpdateResult.matchedCount === 0) {
            console.error('[UPLOAD] USER NOT FOUND:', { userId });
            return res.status(404).json({
                error: 'User not found or profile not updated',
                success: false
            });
        }

        if (profileUpdateResult.modifiedCount === 0) {
            console.warn(`[UPLOAD] Profile already has same image for user ${userId}`);
        }

        if (req.file && req.file.path && fs.existsSync(req.file.path)) {
            fs.unlinkSync(req.file.path);
        }

        await logEvent('profile_image_upload', `Profile image uploaded for user ${userId}`, userId, {
            fileName: originalname,
            fileSize: fileSize,
            imageUrl: imageUrl
        });

        console.log('[UPLOAD] SUCCESS:', { userId, imageUrl });

        try {
            if (global.io) {
                global.io.emit('profile_updated', {
                    userId: userId,
                    field: 'avatar',
                    value: imageUrl,
                    timestamp: new Date()
                });
                console.log('[SOCKET.IO] Profile update broadcast sent for user:', userId);
            }
        } catch (emitErr) {
            console.warn('[SOCKET.IO] Failed to broadcast profile update:', emitErr.message);
        }

        res.status(201).json({
            success: true,
            profileImage: {
                imageUrl: imageUrl,
                fileName: req.file.originalname,
                fileSize: req.file.size
            }
        });

    } catch (err) {
        console.error('[UPLOAD] EXCEPTION:', { error: err.message, stack: err.stack });
        if (req.file && fs.existsSync(req.file.path)) {
            fs.unlinkSync(req.file.path);
        }
        res.status(500).json({
            error: `Server error: ${err.message}`,
            errorType: err.constructor.name
        });
    }
});

app.get('/api/users/:userId/profile-image/:imageId?', async (req, res) => {
    const { userId, imageId } = req.params;

    res.setHeader('Access-Control-Allow-Origin', '*');
    res.setHeader('Access-Control-Allow-Methods', 'GET, OPTIONS');
    res.setHeader('Access-Control-Allow-Headers', 'Content-Type, Authorization');

    try {
        console.log(`[IMG] Fetching profile image:`, { userId, imageId });

        const user = await dbConnection.collection('users').findOne({ id: userId });
        if (!user) {
            console.warn(`[IMG] User not found:`, { userId });
            return res.status(404).json({ error: 'User not found' });
        }

        // Image tags cannot always send an Authorization header, so clients may
        // pass the same JWT as a `token` query parameter. An unauthenticated
        // request can only see avatars explicitly set to 'everyone'.
        const bearer = (req.headers.authorization || '').replace(/^Bearer\s+/i, '').trim();
        const token = bearer || (typeof req.query.token === 'string' ? req.query.token : '');
        let viewerId = null;
        if (token) {
            try {
                const decoded = jwt.verify(token, JWT_SECRET);
                viewerId = decoded.userId || decoded.id || null;
            } catch (authErr) {
                viewerId = null;
            }
        }
        const settings = normalizePrivacySettings(user.profile?.privacySettings);
        const friendStatus = viewerId
            ? await checkFriendStatus(viewerId, userId)
            : 'not-friends';
        if (!canViewPrivateField(settings.avatar, viewerId, userId, friendStatus)) {
            console.warn(`[IMG] Profile image hidden by privacy settings:`, { userId, viewerId });
            return res.status(403).json({ error: 'User has made their profile image private' });
        }

        let image;

        if (imageId) {
            console.log(`[IMG] Querying by imageId:`, { userId, imageId });
            image = await dbConnection.collection('profile_images').findOne({
                imageId: imageId,
                userId: userId
            });

            if (!image) {
                console.warn(`[IMG] Image not found by ID:`, { userId, imageId });
                const existingImages = await dbConnection.collection('profile_images')
                    .find({ userId: userId })
                    .project({ imageId: 1 })
                    .limit(5)
                    .toArray();
                console.warn(`[IMG] Existing images for user ${userId}:`, existingImages);
            }
        } else {
            const profileImageUrl = user?.profile?.profileImageUrl;
            console.log(`[IMG] User profile.profileImageUrl:`, { userId, url: profileImageUrl });

            if (!profileImageUrl) {
                console.warn(`[IMG] No profileImageUrl in user profile:`, { userId });
                return res.status(404).json({ error: 'Profile image not found - no URL in profile' });
            }

            const extractedId = profileImageUrl.split('/').pop();
            console.log(`[IMG] Extracted imageId from URL:`, { userId, extractedId });

            image = await dbConnection.collection('profile_images').findOne({
                imageId: extractedId,
                userId: userId
            });

            if (!image) {
                console.warn(`[IMG] Image not found by extracted ID:`, { userId, extractedId });
            }
        }

        if (!image) {
            console.error(`[IMG] Profile image not found in database:`, { userId, imageId });
            return res.status(404).json({ error: 'Profile image not found in database' });
        }

        console.log(`[IMG] Image found, serving:`, { userId, imageId: image.imageId, size: image.base64Data?.length });

        let base64Data = image.base64Data;
        if (!base64Data) {
            console.error(`[IMG] Image has no base64Data:`, { userId, imageId });
            return res.status(500).json({ error: 'Image data is corrupted (missing base64Data)' });
        }

        if (base64Data.startsWith('data:')) {
            base64Data = base64Data.split(',')[1];
        }

        let imageBuffer;
        try {
            imageBuffer = Buffer.from(base64Data, 'base64');
            if (imageBuffer.length === 0) {
                console.error(`[IMG] Buffer is empty after conversion:`, { userId, imageId });
                return res.status(500).json({ error: 'Image data is corrupted (empty buffer)' });
            }
        } catch (bufErr) {
            console.error(`[IMG] Failed to convert base64 to buffer:`, { userId, imageId, error: bufErr.message });
            return res.status(500).json({ error: 'Failed to decode image data' });
        }

        const mimeType = image.mimetype || 'image/jpeg';
        res.setHeader('Content-Type', mimeType);
        res.setHeader('Content-Length', imageBuffer.length);
        res.setHeader('Cache-Control', 'public, max-age=86400');
        res.setHeader('X-Image-Source', 'profile-images-collection');

        console.log(`[IMG] Sending image to client:`, { userId, mimeType, size: imageBuffer.length });
        res.send(imageBuffer);

    } catch (err) {
        console.error(`[IMG] Error serving profile image:`, { error: err.message, stack: err.stack });
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/users/:userId/profile-image', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot delete another user\'s profile image' });
        }

        const user = await dbConnection.collection('users').findOne({ id: userId });

        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $set: {
                    'profile.profileImageUrl': '',
                    'profile.lastUpdated': new Date(),
                    updatedAt: new Date()
                }
            }
        );

        await logEvent('profile_image_delete', `Profile image deleted for user ${userId}`, userId);

        res.json({ success: true });

    } catch (err) {
        console.error('Delete profile image error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/users/:userId/online-status', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const requestUserId = req.user.userId;

    try {
        const user = await dbConnection.collection('users').findOne(
            { id: userId },
            { projection: { id: 1, isOnline: 1, lastSeen: 1, lastActivityAt: 1, status: 1, 'profile.privacySettings': 1 } }
        );

        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const isOwnProfile = requestUserId === userId;
        const friendStatus = isOwnProfile ? 'friends' : await checkFriendStatus(requestUserId, userId);
        const settings = normalizePrivacySettings(user.profile?.privacySettings);

        const now = Date.now();
        const lastActivity = user.lastActivityAt ? new Date(user.lastActivityAt).getTime() : null;
        const isOnline = isUserOnline(user, now);

        let lastSeenStr = null;
        if (isOnline) {
            lastSeenStr = 'Online now';
        } else if (lastActivity) {
            const minutesAgo = Math.floor((now - lastActivity) / (60 * 1000));
            if (minutesAgo < 1) lastSeenStr = 'Just now';
            else if (minutesAgo < 60) lastSeenStr = `${minutesAgo}m ago`;
            else {
                const hoursAgo = Math.floor(minutesAgo / 60);
                lastSeenStr = hoursAgo < 24 ? `${hoursAgo}h ago` : 'Offline';
            }
        } else {
            lastSeenStr = 'Offline';
        }

        res.json({
            success: true,
            userId: user.id,
            isOnline: canViewPrivateField(settings.onlineStatus, requestUserId, userId, friendStatus) ? isOnline : false,
            lastSeen: canViewPrivateField(settings.lastSeen, requestUserId, userId, friendStatus) ? lastSeenStr : 'Hidden',
            status: user.status || 'offline'
        });
    } catch (err) {
        console.error('Get online status error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/users/online-status-batch', verifyToken, async (req, res) => {
    const { userIds } = req.body;
    const requestUserId = req.user.userId;

    try {
        if (!Array.isArray(userIds)) {
            return res.status(400).json({ error: 'userIds must be an array' });
        }

        const users = await dbConnection.collection('users')
            .find({ id: { $in: userIds } })
            .project({ id: 1, isOnline: 1, lastSeen: 1, lastActivityAt: 1, status: 1, 'profile.privacySettings': 1 })
            .toArray();

        const otherIds = userIds.filter(id => id !== requestUserId);
        const friendRelations = otherIds.length > 0 ? await dbConnection.collection('friends').find({
            $or: [
                { userId1: requestUserId, userId2: { $in: otherIds } },
                { userId2: requestUserId, userId1: { $in: otherIds } }
            ]
        }).toArray() : [];
        const friendIds = new Set();
        friendRelations.forEach(f => {
            friendIds.add(f.userId1 === requestUserId ? f.userId2 : f.userId1);
        });

        const now = Date.now();
        const statusMap = {};
        users.forEach(user => {
            const isOwnProfile = requestUserId === user.id;
            const friendStatus = isOwnProfile ? 'friends' : (friendIds.has(user.id) ? 'friends' : 'not-friends');
            const settings = normalizePrivacySettings(user.profile?.privacySettings);

            const lastActivity = user.lastActivityAt ? new Date(user.lastActivityAt).getTime() : null;
            const isOnline = isUserOnline(user, now);

            let lastSeenStr = null;
            if (isOnline) lastSeenStr = 'Online now';
            else if (lastActivity) {
                const minutesAgo = Math.floor((now - lastActivity) / (60 * 1000));
                if (minutesAgo < 1) lastSeenStr = 'Just now';
                else if (minutesAgo < 60) lastSeenStr = `${minutesAgo}m ago`;
                else {
                    const hoursAgo = Math.floor(minutesAgo / 60);
                    lastSeenStr = hoursAgo < 24 ? `${hoursAgo}h ago` : 'Offline';
                }
            } else lastSeenStr = 'Offline';

            statusMap[user.id] = {
                userId: user.id,
                isOnline: canViewPrivateField(settings.onlineStatus, requestUserId, user.id, friendStatus) ? isOnline : false,
                lastSeen: canViewPrivateField(settings.lastSeen, requestUserId, user.id, friendStatus) ? lastSeenStr : 'Hidden',
                status: user.status || 'offline'
            };
        });

        userIds.forEach(id => {
            if (!statusMap[id]) {
                statusMap[id] = {
                    userId: id,
                    isOnline: false,
                    lastSeen: null,
                    status: 'offline'
                };
            }
        });

        res.json({
            success: true,
            statuses: statusMap
        });
    } catch (err) {
        console.error('Get online status batch error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/users/:userId/profile-banner', (req, res, next) => {
    if (req.is('application/json')) {
        return next();
    }
    upload.single('profileBanner')(req, res, next);
}, verifyToken, async (req, res) => {
    const { userId } = req.params;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot upload profile banner for another user' });
        }

        let base64Image, mimeType, originalname, fileSize;

        if (req.file) {
            const allowedTypes = ['image/jpeg', 'image/png', 'image/gif', 'image/webp'];
            if (!allowedTypes.includes(req.file.mimetype)) {
                return res.status(415).json({ error: `Image type not allowed. Allowed types: ${allowedTypes.join(', ')}` });
            }
            const fileBuffer = fs.readFileSync(req.file.path);
            base64Image = fileBuffer.toString('base64');
            mimeType = req.file.mimetype;
            originalname = req.file.originalname;
            fileSize = req.file.size;
        } else if (req.body && req.body.image) {
            base64Image = req.body.image;
            mimeType = req.body.mimeType || 'image/jpeg';
            originalname = 'banner.' + (mimeType.split('/')[1] || 'jpg');
            fileSize = Math.round(base64Image.length * 0.75);
        } else {
            return res.status(400).json({ error: 'No profile banner uploaded. Send multipart with field "profileBanner" or JSON with "image" (base64).' });
        }

        const bannerId = uuidv4();
        const bannerUrl = `/api/users/${userId}/profile-banner/${bannerId}`;

        const bannersCollection = dbConnection.collection('profile_banners');
        const bannerInsertResult = await bannersCollection.insertOne({
            bannerId: bannerId,
            userId: userId,
            filename: originalname,
            mimetype: mimeType,
            base64Data: base64Image,
            fileSize: fileSize,
            createdAt: new Date(),
            updatedAt: new Date()
        });

        if (!bannerInsertResult.insertedId) {
            return res.status(500).json({
                error: 'Failed to store banner in database',
                success: false
            });
        }

        const bannerUpdateResult = await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $set: {
                    'profile.bannerUrl': bannerUrl,
                    'profile.lastUpdated': new Date(),
                    updatedAt: new Date()
                }
            }
        );

        if (bannerUpdateResult.matchedCount === 0) {
            return res.status(404).json({
                error: 'User not found or banner not updated',
                success: false
            });
        }

        if (bannerUpdateResult.modifiedCount === 0) {
            console.warn(`Banner update for user ${userId} matched but did not modify (possible duplicate banner)`);
        }

        if (req.file && req.file.path && fs.existsSync(req.file.path)) {
            fs.unlinkSync(req.file.path);
        }

        await logEvent('profile_banner_upload', `Profile banner uploaded for user ${userId}`, userId, {
            fileName: originalname,
            fileSize: fileSize,
            bannerUrl: bannerUrl
        });

        res.status(201).json({
            success: true,
            bannerUrl: bannerUrl,
            profileBanner: {
                bannerUrl: bannerUrl,
                fileName: originalname,
                fileSize: fileSize
            }
        });

    } catch (err) {
        console.error('Profile banner upload error:', err);
        if (req.file && fs.existsSync(req.file.path)) {
            fs.unlinkSync(req.file.path);
        }
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/users/:userId/profile-banner/:bannerId', async (req, res) => {
    const { userId, bannerId } = req.params;
    try {
        const user = await dbConnection.collection('users').findOne({ id: userId });
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }
        const bearer = (req.headers.authorization || '').replace(/^Bearer\s+/i, '').trim();
        const token = bearer || (typeof req.query.token === 'string' ? req.query.token : '');
        let viewerId = null;
        if (token) {
            try {
                const decoded = jwt.verify(token, JWT_SECRET);
                viewerId = decoded.userId || decoded.id || null;
            } catch (authErr) {
                viewerId = null;
            }
        }
        const settings = normalizePrivacySettings(user.profile?.privacySettings);
        const friendStatus = viewerId
            ? await checkFriendStatus(viewerId, userId)
            : 'not-friends';
        if (!canViewPrivateField(settings.banner, viewerId, userId, friendStatus)) {
            return res.status(403).json({ error: 'User has made their profile banner private' });
        }

        const banner = await dbConnection.collection('profile_banners').findOne({
            bannerId: bannerId,
            userId: userId
        });

        if (!banner) {
            return res.status(404).json({ error: 'Profile banner not found' });
        }

        let base64Data = banner.base64Data;
        if (base64Data.startsWith('data:')) {
            base64Data = base64Data.split(',')[1];
        }

        const bannerBuffer = Buffer.from(base64Data, 'base64');

        res.setHeader('Content-Type', banner.mimetype || 'image/jpeg');
        res.setHeader('Content-Length', bannerBuffer.length);
        res.setHeader('Cache-Control', 'public, max-age=86400');

        res.send(bannerBuffer);

    } catch (err) {
        console.error('Get profile banner error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/users/:userId/profile-banner', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot delete another user\'s profile banner' });
        }

        await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $set: {
                    'profile.bannerUrl': '',
                    'profile.lastUpdated': new Date(),
                    updatedAt: new Date()
                }
            }
        );

        await logEvent('profile_banner_delete', `Profile banner deleted for user ${userId}`, userId);
        res.json({ success: true });

    } catch (err) {
        console.error('Delete profile banner error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/users/:userId/block/:blockUserId', verifyToken, async (req, res) => {
    const { userId, blockUserId } = req.params;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot block users for another account' });
        }

        if (blockUserId === userId) {
            return res.status(400).json({ error: 'Cannot block yourself' });
        }

        await setUserBlock(userId, blockUserId, true);

        await logEvent('user_blocked', `User ${blockUserId} blocked by ${userId}`, userId);

        res.json({ success: true, message: 'User blocked' });

    } catch (err) {
        console.error('Block user error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/users/:userId/block/:blockUserId', verifyToken, async (req, res) => {
    const { userId, blockUserId } = req.params;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot unblock users for another account' });
        }

        const account = await dbConnection.collection('users').findOne({ id: userId });
        if (!account) {
            return res.status(404).json({ error: 'User not found' });
        }

        await setUserBlock(userId, blockUserId, false);

        await logEvent('user_unblocked', `User ${blockUserId} unblocked by ${userId}`, userId);

        res.json({ success: true, message: 'User unblocked' });

    } catch (err) {
        console.error('Unblock user error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/users/:reportedUserId/report', verifyToken, async (req, res) => {
    const { reportedUserId } = req.params;
    const { reason, description } = req.body;
    const reporterId = req.user.userId;

    try {
        if (!reportedUserId || !reason) {
            return res.status(400).json({ error: 'reportedUserId and reason are required' });
        }

        if (reportedUserId === reporterId) {
            return res.status(400).json({ error: 'Cannot report yourself' });
        }

        const reportedUser = await dbConnection.collection('users').findOne({ id: reportedUserId });
        if (!reportedUser) {
            return res.status(404).json({ error: 'Reported user not found' });
        }

        const reportId = `report_${uuidv4()}`;
        const abuseReportResult = await dbConnection.collection('abuseReports').insertOne({
            id: reportId,
            reporterId,
            reportedUserId,
            reason,
            description: description || '',
            status: 'open',
            createdAt: new Date(),
            updatedAt: new Date()
        });
        if (!abuseReportResult.insertedId) {
            return res.status(500).json({ error: 'Failed to create abuse report' });
        }

        await logEvent('user_reported', `User ${reportedUserId} reported by ${reporterId} for reason: ${reason}`, reporterId);

        res.json({
            success: true,
            reportId,
            message: 'User report submitted successfully. Our team will review it shortly.'
        });
    } catch (err) {
        console.error('Report user error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/users', verifyToken, async (req, res) => {
    const { search } = req.query;
    const limit = Math.min(parseInt(req.query.limit) || 50, 100);
    const skip = parseInt(req.query.skip) || 0;

    try {
        let filter = { role: { $ne: 'ADMIN' } };

        if (search && search.trim().length > 0) {
            const searchRegex = { $regex: search.trim(), $options: 'i' };
            filter = {
                ...filter,
                $or: [
                    { username: searchRegex },
                    { 'profile.displayName': searchRegex }
                ]
            };
        }

        const friendDocs = await dbConnection
            .collection('friends')
            .find({
                $or: [
                    { userId1: req.user.userId },
                    { userId2: req.user.userId }
                ]
            })
            .project({ userId1: 1, userId2: 1 })
            .toArray();
        const friendIds = new Set(
            friendDocs.map(f => f.userId1 === req.user.userId ? f.userId2 : f.userId1)
        );

        const users = await dbConnection
            .collection('users')
            .find(filter)
            .project({
                id: 1,
                username: 1,
                'profile.displayName': 1,
                'profile.profileImageUrl': 1,
                'profile.status': 1,
                'profile.privacyLevel': 1,
                'profile.privacySettings': 1,
                createdAt: 1
            })
            .skip(skip)
            .limit(limit)
            .sort({ username: 1 })
            .toArray();

        res.json({
            success: true,
            users: users.map(user => {
                const settings = normalizePrivacySettings(user.profile?.privacySettings);
                const friendStatus = (user.id === req.user?.userId || friendIds.has(user.id))
                    ? 'friends'
                    : 'not-friends';
                const canView = (field) => canViewPrivateField(settings[field], req.user?.userId, user.id, friendStatus);
                return {
                    userId: user.id,
                    username: user.username,
                    displayName: user.profile?.displayName || user.username,
                    avatar: canView('avatar') ? (user.profile?.profileImageUrl || user.profile?.profileImage || user.profileImage || null) : null,
                    status: canView('status') ? (user.profile?.status || 'Available') : 'Available',
                    privacyLevel: user.profile?.privacyLevel || 'public',
                    createdAt: user.createdAt?.getTime() || Date.now()
                };
            })
        });
    } catch (err) {
        console.error('Get users error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/users/search', verifyToken, async (req, res) => {
    const { q } = req.query;
    const currentUserId = req.user.userId;
    const limit = Math.min(parseInt(req.query.limit) || 20, 100);

    try {
        const currentUser = await dbConnection.collection('users').findOne({ id: currentUserId });
        const blockedUserIds = currentUser?.profile?.blockedUsers || [];

        let users;

        if (!q || q.trim().length === 0) {
            users = await dbConnection.collection('users')
                .find({ id: { $ne: currentUserId, $nin: blockedUserIds } })
                .project({
                    password: 0,
                    twoFactorAuth: 0,
                    securityAnswers: 0
                })
                .limit(limit)
                .toArray();
        } else {
            if (q.trim().length < 2) {
                return res.status(400).json({ error: 'Search query must be at least 2 characters' });
            }

            const searchRegex = new RegExp(q.trim(), 'i');
            users = await dbConnection.collection('users')
                .find({
                    $or: [
                        { username: searchRegex },
                        { name: searchRegex },
                        { 'profile.displayName': searchRegex },
                        { 'profile.bio': searchRegex },
                        { 'profile.tags': searchRegex }
                    ],
                    id: { $ne: currentUserId, $nin: blockedUserIds }
                })
                .project({
                    password: 0,
                    twoFactorAuth: 0,
                    securityAnswers: 0
                })
                .limit(limit)
                .toArray();
        }

        users = users.filter(user => {
            const privacyLevel = user.profile?.privacyLevel || 'public';
            return privacyLevel === 'public' || user.id === currentUserId;
        });

        const otherIds = users.map(u => u.id).filter(id => id !== currentUserId);
        const friendRelations = otherIds.length > 0 ? await dbConnection.collection('friends').find({
            $or: [
                { userId1: currentUserId, userId2: { $in: otherIds } },
                { userId2: currentUserId, userId1: { $in: otherIds } }
            ]
        }).toArray() : [];
        const friendIds = new Set();
        friendRelations.forEach(f => {
            friendIds.add(f.userId1 === currentUserId ? f.userId2 : f.userId1);
        });

        const pendingRequests = otherIds.length > 0 ? await dbConnection.collection('friendRequests').find({
            $or: [
                { senderId: currentUserId, recipientId: { $in: otherIds }, status: 'pending' },
                { senderId: { $in: otherIds }, recipientId: currentUserId, status: 'pending' }
            ]
        }).toArray() : [];
        const pendingSent = new Set();
        const pendingReceived = new Set();
        pendingRequests.forEach(r => {
            if (r.senderId === currentUserId) pendingSent.add(r.recipientId);
            if (r.recipientId === currentUserId) pendingReceived.add(r.senderId);
        });

        const blockers = otherIds.length > 0 ? await dbConnection.collection('users').find({
            id: { $in: otherIds },
            'profile.blockedUsers': currentUserId
        }, { projection: { id: 1 } }).toArray() : [];
        const blockedMeIds = new Set(blockers.map(u => u.id));

        const enrichedResults = users.map(user => {
            const isOwnProfile = currentUserId === user.id;
            const friendStatus = isOwnProfile ? 'friends' : (friendIds.has(user.id) ? 'friends' : 'not-friends');
            const settings = normalizePrivacySettings(user.profile?.privacySettings);
            const canView = (field) => canViewPrivateField(settings[field], currentUserId, user.id, friendStatus);

            return {
                userId: user.id,
                username: user.username,
                displayName: user.profile?.displayName || user.name || user.username,
                bio: canView('bio') ? (user.profile?.bio || '') : '',
                isOnline: canView('onlineStatus') ? userPresence(user).isOnline : false,
                avatar: canView('avatar') ? (user.profile?.profileImageUrl || user.avatar || null) : null,
                status: canView('status') ? (user.profile?.status || 'Available') : 'Available',
                privacyLevel: user.profile?.privacyLevel || 'public',
                tags: canView('tags') ? (Array.isArray(user.profile?.tags) ? user.profile.tags : []) : [],
                role: user.role || 'USER',
                isAdmin: user.role === 'ADMIN',
                isModerator: user.role === 'MODERATOR',
                isFriend: friendIds.has(user.id),
                hasPendingRequest: pendingSent.has(user.id) || pendingReceived.has(user.id),
                pendingRequestId: null,
                hasBlockedMe: blockedMeIds.has(user.id),
                redactedFields: PRIVACY_SETTING_KEYS.filter((field) => !canView(field))
            };
        });

        const accessibleResults = enrichedResults.filter(u => !u.hasBlockedMe);

        res.json({
            success: true,
            query: q || '',
            count: accessibleResults.length,
            users: accessibleResults
        });

    } catch (err) {
        console.error('User search error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/users/check-username', verifyToken, async (req, res) => {
    const { username } = req.query;

    try {
        if (!username || username.trim().length === 0) {
            return res.status(400).json({ error: 'Username is required' });
        }

        const user = await dbConnection.collection('users').findOne({
            username: username.toLowerCase().trim()
        });

        res.json({
            exists: !!user
        });
    } catch (err) {
        console.error('Check username error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/users/:userId', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const requestUserId = req.user.userId;

    try {
        if (!dbConnection || !dbConnection.collection) {
            console.error('Database not connected');
            return res.status(503).json({ error: 'Database unavailable', success: false });
        }

        const user = await dbConnection.collection('users').findOne({ id: userId });

        if (!user) {
            return res.status(404).json({ error: 'User not found', success: false });
        }

        const privacyLevel = user.profile?.privacyLevel || 'public';
        if (privacyLevel === 'private' && userId !== requestUserId) {
            return res.status(403).json({ error: 'User profile is private', success: false });
        }

        try {
            const profileData = await getUserProfileRespectingPrivacy(user, requestUserId);

            const responseData = {
                success: true,
                user: profileData
            };

            res.json(responseData);
        } catch (buildErr) {
            console.error('Error building response:', buildErr);
            res.status(500).json({ error: 'Error building response', success: false });
        }
    } catch (err) {
        console.error('Get user profile error:', err);
        if (!res.headersSent) {
            res.status(500).json({ error: err.message || 'Internal server error', success: false });
        }
    }
});

app.get('/api/users/:userId/status', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const requestUserId = req.user.userId;
    const startTime = Date.now();

    try {
        if (!dbConnection) {
            console.warn('[STATUS] Database not available');
            return res.status(503).json({ error: 'Service temporarily unavailable', success: false });
        }

        if (!userId || userId.trim().length === 0) {
            console.warn('[STATUS] Empty userId provided');
            return res.status(400).json({ error: 'Invalid userId', success: false });
        }

        console.log(`[STATUS] Query for user: ${userId}`);

        const timeoutPromise = new Promise((_, reject) =>
            setTimeout(() => reject(new Error('Status query timeout')), 5000)
        );

        let queryPromise;
        try {
            queryPromise = dbConnection.collection('users').findOne(
                { id: userId },
                { projection: { id: 1, isOnline: 1, lastActivityAt: 1, lastLogin: 1, 'profile.status': 1, 'profile.privacySettings': 1 } }
            );
        } catch (queryErr) {
            console.error('[STATUS] Database query error:', queryErr.message);
            return res.status(503).json({ error: 'Database error', success: false });
        }

        const user = await Promise.race([queryPromise, timeoutPromise]);

        if (!user) {
            console.log(`[STATUS] User not found: ${userId}`);
            return res.status(404).json({ error: 'User not found', success: false });
        }

        const isOwnProfile = requestUserId === userId;
        const friendStatus = isOwnProfile ? 'friends' : await checkFriendStatus(requestUserId, userId);
        const settings = normalizePrivacySettings(user.profile?.privacySettings);

        const now = Date.now();
        const lastActivity = user.lastActivityAt ? new Date(user.lastActivityAt).getTime() : null;
        const isOnline = isUserOnline(user, now);

        let lastSeen = '';
        if (isOnline) {
            lastSeen = 'Online now';
        } else if (lastActivity) {
            const minutesAgo = Math.floor((now - lastActivity) / (60 * 1000));
            if (minutesAgo < 1) {
                lastSeen = 'Just now';
            } else if (minutesAgo < 60) {
                lastSeen = `${minutesAgo}m ago`;
            } else {
                const hoursAgo = Math.floor(minutesAgo / 60);
                lastSeen = hoursAgo < 24 ? `${hoursAgo}h ago` : 'Offline';
            }
        } else {
            lastSeen = 'Offline';
        }

        const duration = Date.now() - startTime;

        const canViewOnline = canViewPrivateField(settings.onlineStatus, requestUserId, userId, friendStatus);
        const canViewLastSeen = canViewPrivateField(settings.lastSeen, requestUserId, userId, friendStatus);

        const response = {
            success: true,
            userId: user.id,
            isOnline: canViewOnline ? isOnline : false,
            actualOnlineStatus: canViewOnline ? (isOnline ? 'online' : 'offline') : 'offline',
            lastSeen: canViewLastSeen ? lastSeen : 'Hidden',
            lastActivityAt: canViewLastSeen ? lastActivity : null,
            userStatus: canViewPrivateField(settings.status, requestUserId, userId, friendStatus)
                ? (user.profile?.status || 'Available')
                : 'Available'
        };

        console.log(`[STATUS] Returned status for ${userId} (${duration}ms)`);

        try {
            res.json(response);
        } catch (resErr) {
            console.error('[STATUS] Error sending response:', resErr.message);
        }

        if (duration > 1000) {
            console.warn(`[SLOW] Status endpoint took ${duration}ms for user ${userId}`);
        }
    } catch (err) {
        const duration = Date.now() - startTime;
        console.error(`[STATUS] Request failed after ${duration}ms: ${err.message}`);

        if (err.message === 'Status query timeout') {
            try {
                return res.status(503).json({ error: 'Service temporarily unavailable', success: false });
            } catch (e) {
                console.error('[STATUS] Failed to send timeout response:', e.message);
            }
        }

        try {
            res.status(500).json({ error: err.message, success: false });
        } catch (e) {
            console.error('[STATUS] Failed to send error response:', e.message);
        }
    }
});

app.post('/api/users/status/bulk', verifyToken, async (req, res) => {
    const { userIds = [] } = req.body;
    const requestUserId = req.user.userId;
    const startTime = Date.now();

    try {
        if (!Array.isArray(userIds) || userIds.length === 0) {
            return res.status(400).json({ error: 'userIds array required', success: false });
        }

        if (userIds.length > 100) {
            return res.status(400).json({ error: 'Maximum 100 users per request', success: false });
        }

        const timeoutPromise = new Promise((_, reject) =>
            setTimeout(() => reject(new Error('Bulk status query timeout')), 5000)
        );

        const queryPromise = dbConnection.collection('users')
            .find(
                { id: { $in: userIds } },
                { projection: { id: 1, isOnline: 1, lastActivityAt: 1, 'profile.status': 1, 'profile.privacySettings': 1 } }
            )
            .toArray();

        const users = await Promise.race([queryPromise, timeoutPromise]);

        const otherIds = userIds.filter(id => id !== requestUserId);
        const friendRelations = otherIds.length > 0 ? await dbConnection.collection('friends').find({
            $or: [
                { userId1: requestUserId, userId2: { $in: otherIds } },
                { userId2: requestUserId, userId1: { $in: otherIds } }
            ]
        }).toArray() : [];
        const friendIds = new Set();
        friendRelations.forEach(f => {
            friendIds.add(f.userId1 === requestUserId ? f.userId2 : f.userId1);
        });

        const now = Date.now();
        const statuses = users.map(user => {
            const isOwnProfile = requestUserId === user.id;
            const friendStatus = isOwnProfile ? 'friends' : (friendIds.has(user.id) ? 'friends' : 'not-friends');
            const settings = normalizePrivacySettings(user.profile?.privacySettings);

            const lastActivity = user.lastActivityAt ? new Date(user.lastActivityAt).getTime() : null;
            const isOnline = isUserOnline(user, now);

            let lastSeen = '';
            if (isOnline) {
                lastSeen = 'Online now';
            } else if (lastActivity) {
                const minutesAgo = Math.floor((now - lastActivity) / (60 * 1000));
                if (minutesAgo < 1) {
                    lastSeen = 'Just now';
                } else if (minutesAgo < 60) {
                    lastSeen = `${minutesAgo}m ago`;
                } else {
                    const hoursAgo = Math.floor(minutesAgo / 60);
                    lastSeen = hoursAgo < 24 ? `${hoursAgo}h ago` : 'Offline';
                }
            } else {
                lastSeen = 'Offline';
            }

            const canViewOnline = canViewPrivateField(settings.onlineStatus, requestUserId, user.id, friendStatus);
            const canViewLastSeen = canViewPrivateField(settings.lastSeen, requestUserId, user.id, friendStatus);

            return {
                userId: user.id,
                isOnline: canViewOnline ? isOnline : false,
                actualOnlineStatus: canViewOnline ? (isOnline ? 'online' : 'offline') : 'offline',
                lastSeen: canViewLastSeen ? lastSeen : 'Hidden',
                lastActivityAt: canViewLastSeen ? lastActivity : null,
                userStatus: canViewPrivateField(settings.status, requestUserId, user.id, friendStatus)
                    ? (user.profile?.status || 'Available')
                    : 'Available'
            };
        });

        const duration = Date.now() - startTime;
        res.json({
            success: true,
            statuses,
            queriedCount: userIds.length,
            foundCount: statuses.length
        });

        if (duration > 1000) {
            console.warn(`[SLOW] Bulk status endpoint took ${duration}ms for ${userIds.length} users`);
        }
    } catch (err) {
        console.error('Get bulk user status error:', err.message);
        if (err.message === 'Bulk status query timeout') {
            return res.status(503).json({ error: 'Service temporarily unavailable', success: false });
        }
        res.status(500).json({ error: err.message, success: false });
    }
});

app.put('/api/users/:userId', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const requestUserId = req.user.userId;
    const { displayName, status, bio } = req.body;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot update another user\'s profile' });
        }

        const updateData = {};

        if (displayName !== undefined) {
            updateData['profile.displayName'] = displayName;
        }

        if (status !== undefined) {
            updateData['profile.status'] = status;
        }

        if (bio !== undefined) {
            updateData['profile.bio'] = bio;
        }

        if (Object.keys(updateData).length === 0) {
            return res.status(400).json({ error: 'No fields to update' });
        }

        updateData['updatedAt'] = new Date();

        const result = await dbConnection.collection('users').findOneAndUpdate(
            { id: userId },
            { $set: updateData },
            { returnDocument: 'after' }
        );

        if (!result.value) {
            return res.status(404).json({ error: 'User not found' });
        }

        await logEvent('user_updated', `User profile updated for ${userId}`, userId);

        res.json({
            success: true,
            user: {
                userId: result.value.id,
                username: result.value.username,
                displayName: result.value.profile?.displayName || result.value.username,
                status: result.value.profile?.status,
                bio: result.value.profile?.bio,
                avatar: result.value.profile?.profileImageUrl || null
            }
        });
    } catch (err) {
        console.error('Update user error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/users/:userId/username', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const { username } = req.body;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot update another user\'s username' });
        }

        if (!username || username.trim().length === 0) {
            return res.status(400).json({ error: 'Username is required' });
        }

        const trimmedUsername = username.toLowerCase().trim();

        const existingUser = await dbConnection.collection('users').findOne({
            username: trimmedUsername,
            id: { $ne: userId }
        });

        if (existingUser) {
            return res.status(409).json({ error: 'Username already taken' });
        }

        const user = await dbConnection.collection('users').findOne({ id: userId });

        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const lastChange = user.profile?.lastUsernameChangeAt || user.createdAt?.getTime() || Date.now();
        const now = Date.now();
        const daysSinceLastChange = Math.floor((now - lastChange) / (1000 * 60 * 60 * 24));

        if (daysSinceLastChange < 4) {
            const remainingDays = 4 - daysSinceLastChange;
            const hoursSinceLastChange = Math.floor((now - lastChange) / (1000 * 60 * 60));
            const remainingHours = Math.max(1, (4 * 24) - hoursSinceLastChange);
            return res.status(429).json({
                error: `Please wait ${remainingDays > 0 ? remainingDays + ' day(s)' : remainingHours + ' hour(s)'} before changing your username again`,
                remainingDays: remainingDays,
                remainingHours: remainingHours
            });
        }

        const result = await dbConnection.collection('users').findOneAndUpdate(
            { id: userId },
            {
                $set: {
                    username: trimmedUsername,
                    'profile.lastUsernameChangeAt': now,
                    updatedAt: new Date()
                }
            },
            { returnDocument: 'after' }
        );

        if (!result.value) {
            return res.status(404).json({ error: 'User not found' });
        }

        await logEvent('username_updated', `Username changed to ${trimmedUsername}`, userId);

        res.json({
            success: true,
            username: result.value.username,
            message: 'Username updated successfully'
        });
    } catch (err) {
        console.error('Update username error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/users/:userId/displayName', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const { displayName } = req.body;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot update another user\'s display name' });
        }

        if (!displayName || displayName.trim().length === 0) {
            return res.status(400).json({ error: 'Display name is required' });
        }

        if (displayName.trim().length > 50) {
            return res.status(400).json({ error: 'Display name must be 50 characters or less' });
        }

        const user = await dbConnection.collection('users').findOne({ id: userId });

        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const lastChange = user.profile?.lastDisplayNameChangeAt || user.createdAt?.getTime() || Date.now();
        const now = Date.now();
        const hoursSinceLastChange = Math.floor((now - lastChange) / (1000 * 60 * 60));

        if (hoursSinceLastChange < 24) {
            const remainingHours = 24 - hoursSinceLastChange;
            return res.status(429).json({
                error: `Please wait ${remainingHours} hour(s) before changing your display name again`,
                remainingHours: remainingHours
            });
        }

        const result = await dbConnection.collection('users').findOneAndUpdate(
            { id: userId },
            {
                $set: {
                    'profile.displayName': displayName.trim(),
                    'profile.lastDisplayNameChangeAt': now,
                    'displayName': displayName.trim(),
                    'name': displayName.trim(),
                    updatedAt: new Date()
                }
            },
            { returnDocument: 'after' }
        );

        if (!result.value) {
            return res.status(404).json({ error: 'User not found' });
        }

        await logEvent('display_name_updated', `Display name changed to "${displayName.trim()}"`, userId);

        res.json({
            success: true,
            displayName: result.value.profile?.displayName,
            message: 'Display name updated successfully'
        });
    } catch (err) {
        console.error('Update display name error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/users/:userId/status-message', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const { message } = req.body;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot update another user\'s status message' });
        }

        const statusMessage = (message || '').trim().substring(0, 200);

        const result = await dbConnection.collection('users').findOneAndUpdate(
            { id: userId },
            {
                $set: {
                    'profile.statusMessage': statusMessage,
                    updatedAt: new Date()
                }
            },
            { returnDocument: 'after' }
        );

        if (!result.value) {
            return res.status(404).json({ error: 'User not found' });
        }

        await logEvent('status_message_updated', `Status message updated for user ${userId}`, userId);

        res.json({
            success: true,
            statusMessage: result.value.profile?.statusMessage || '',
            message: 'Status message updated successfully'
        });
    } catch (err) {
        console.error('Update status message error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/users/:userId/preferences/language', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const { language } = req.body;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot update another user\'s preferences' });
        }

        const lang = (language || 'en').trim().substring(0, 10);

        await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $set: {
                    'profile.preferredLanguage': lang,
                    updatedAt: new Date()
                }
            }
        );

        await logEvent('language_preference_updated', `Language preference updated for user ${userId}`, userId);

        res.json({
            success: true,
            language: lang,
            message: 'Language preference updated successfully'
        });
    } catch (err) {
        console.error('Update language preference error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/users/:userId/preferences/theme', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const { theme } = req.body;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot update another user\'s preferences' });
        }

        const validThemes = ['light', 'dark', 'system', 'blue', 'purple', 'green', 'orange', 'pink', 'red', 'teal', 'slate', 'neutral', 'stone', 'amber', 'lime', 'emerald', 'cyan', 'sky', 'indigo', 'violet', 'rose'];
        const themeValue = (theme || 'dark').trim().toLowerCase();
        const finalTheme = validThemes.includes(themeValue) ? themeValue : 'dark';

        await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $set: {
                    'profile.preferredTheme': finalTheme,
                    updatedAt: new Date()
                }
            }
        );

        await logEvent('theme_preference_updated', `Theme preference updated for user ${userId}`, userId);

        res.json({
            success: true,
            theme: finalTheme,
            message: 'Theme preference updated successfully'
        });
    } catch (err) {
        console.error('Update theme preference error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/users/:userId/change-password', verifyToken, twoFactorLimiter, async (req, res) => {
    const { userId } = req.params;
    const { oldPassword, newPassword, totpCode } = req.body;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot change another user\'s password' });
        }

        if (!oldPassword || !newPassword) {
            return res.status(400).json({ error: 'Old password and new password are required' });
        }

        if (String(newPassword).length < 5 || String(newPassword).length > 15) {
            return res.status(400).json({ error: 'New password must be between 5 and 15 characters' });
        }

        const user = await dbConnection.collection('users').findOne({ id: userId });
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const passwordMatch = await bcrypt.compare(oldPassword, user.password);
        if (!passwordMatch) {
            await logEvent('password_change_failed', `Failed password change attempt for user ${userId}`, userId);
            return res.status(401).json({ error: 'Current password is incorrect' });
        }

        if (user.twoFactorAuth && user.twoFactorAuth.enabled && user.twoFactorAuth.secret) {
            if (!totpCode) {
                return res.status(400).json({ error: 'Two-factor authentication code is required' });
            }
            const speakeasy = require('speakeasy');
            const totpValid = speakeasy.totp.verify({
                secret: user.twoFactorAuth.secret,
                encoding: 'base32',
                token: totpCode,
                window: 2
            });
            if (!totpValid) {
                return attemptErrorResponse(req, res, 401, 'Invalid two-factor authentication code');
            }
        }

        const hashedPassword = await bcrypt.hash(newPassword, 10);
        await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $set: {
                    password: hashedPassword,
                    'profile.passwordChangedAt': new Date(),
                    updatedAt: new Date()
                }
            }
        );

        await dbConnection.collection('tokens').updateMany(
            { userId: userId, token: { $ne: req.headers.authorization?.replace('Bearer ', '') } },
            { $set: { invalidated: true, invalidatedAt: new Date() } }
        );

        await logEvent('password_changed', `Password changed for user ${userId}`, userId);

        res.json({
            success: true,
            message: 'Password changed successfully. Other sessions have been invalidated.'
        });
    } catch (err) {
        console.error('Change password error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/users/:userId/delete-account', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const { reason } = req.body;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot delete another user\'s account' });
        }

        const user = await dbConnection.collection('users').findOne({ id: userId });
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const deletionRecord = {
            userId: userId,
            username: user.username,
            email: user.email,
            reason: reason || 'No reason provided',
            deletedAt: new Date(),
            previousData: {
                createdAt: user.createdAt,
                friendCount: (user.friends || []).length,
                groupCount: (user.groups || []).length
            }
        };
        await dbConnection.collection('deleted_accounts').insertOne(deletionRecord);

        try {
            const { notifyFriendRemoved } = require('../websocket/broadcast-utils');
            const friends = (user.friends || []).map(f => typeof f === 'object' ? f.userId || f.id : f);
            friends.forEach(friendId => {
                notifyFriendRemoved(global.wsClients, friendId, userId);
            });
        } catch (broadcastErr) {
            console.warn(`[WARN] Failed to broadcast account deletion: ${broadcastErr.message}`);
        }

        const groups = user.groups || [];
        for (const groupId of groups) {
            await dbConnection.collection('groups').updateOne(
                { id: groupId },
                {
                    $pull: {
                        members: { $in: [userId, { userId: userId }] },
                        admins: userId,
                        adminIds: userId
                    }
                }
            );
        }

        const friends = user.friends || [];
        for (const friend of friends) {
            const friendId = typeof friend === 'object' ? friend.userId || friend.id : friend;
            await dbConnection.collection('users').updateOne(
                { id: friendId },
                { $pull: { friends: { userId: userId } } }
            );
        }

        messageRelay.purgeParticipant(userId);

        await dbConnection.collection('tokens').deleteMany({ userId: userId });

        await dbConnection.collection('notifications').deleteMany({ userId: userId });

        await dbConnection.collection('mediaDownloadRequests').deleteMany({
            $or: [{ requesterId: userId }, { ownerId: userId }]
        });

        await dbConnection.collection('chatMedia').deleteMany({ senderId: userId });

        await dbConnection.collection('activeSessions').deleteMany({ userId: userId });

        if (global.sessionManager) {
            await global.sessionManager.terminateAllSessions(userId);
        }

        await dbConnection.collection('users').deleteOne({ id: userId });

        await logEvent('account_deleted', `Account deleted for user ${userId}`, userId);

        res.json({
            success: true,
            message: 'Account deleted successfully'
        });
    } catch (err) {
        console.error('Delete account error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/users/:userId/bio', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const { bio } = req.body;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot update another user\'s bio' });
        }

        const bioText = bio || '';

        const result = await dbConnection.collection('users').findOneAndUpdate(
            { id: userId },
            {
                $set: {
                    'profile.bio': bioText,
                    updatedAt: new Date()
                }
            },
            { returnDocument: 'after' }
        );

        if (!result.value) {
            return res.status(404).json({ error: 'User not found' });
        }

        await logEvent('bio_updated', `User bio updated`, userId);

        res.json({
            success: true,
            bio: result.value.profile?.bio || '',
            message: 'Bio updated successfully'
        });
    } catch (err) {
        console.error('Update bio error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/users/:userId/public-profile', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const requestUserId = req.user?.userId;

    try {
        const user = await dbConnection.collection('users').findOne({ id: userId });

        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        if (user.profile?.blockedUsers?.includes(requestUserId)) {
            return res.status(403).json({ error: 'User has blocked you' });
        }

        const isOwnProfile = requestUserId === userId;
        const friendStatus = isOwnProfile ? 'friends' : await checkFriendStatus(requestUserId, userId);
        const settings = normalizePrivacySettings(user.profile?.privacySettings);
        const canView = (field) => canViewPrivateField(settings[field], requestUserId, userId, friendStatus);
        const redactedFields = PRIVACY_SETTING_KEYS.filter((field) => !canView(field));

        const pubProfile = {
            displayName: user.profile?.displayName || user.displayName || user.name || user.username || '',
            username: user.username || '',
            bio: canView('bio') ? (user.profile?.bio || '') : '',
            aboutBio: canView('aboutBio') ? (user.profile?.aboutBio || user.profile?.bio || '') : '',
            pronouns: user.profile?.pronouns || '',
            avatar: canView('avatar') ? (user.profile?.profileImageUrl || user.profile?.profileImage || user.profileImage || null) : null,
            bannerUrl: canView('banner') ? (user.profile?.bannerUrl || null) : null,
            badges: canView('badges') ? (user.profile?.badges || []) : [],
            tags: canView('tags') ? (user.profile?.tags || user.tags || []) : [],
            status: canView('status') ? (user.profile?.status || 'Available') : 'Available',
            lastSeen: canView('lastSeen') ? formatLastSeenFor(user) : 'Hidden',
            isOnline: canView('onlineStatus') ? isUserOnline(user) : false,
            privacyLevel: user.profile?.privacyLevel || 'public',
            isCurrentUser: isOwnProfile,
            isBlocked: false,
            role: user.role || 'User',
            userId: user.id || user.userId,
            redactedFields
        };
        if (isOwnProfile) pubProfile.privacySettings = settings;

        res.json(pubProfile);
    } catch (err) {
        console.error('Get public profile error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/users/:userId/badges', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const requestUserId = req.user.userId;

    try {
        const user = await dbConnection.collection('users').findOne({ id: userId });

        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const isOwnProfile = requestUserId === userId;
        const friendStatus = isOwnProfile ? 'friends' : await checkFriendStatus(requestUserId, userId);
        const settings = normalizePrivacySettings(user.profile?.privacySettings);
        const canViewBadges = canViewPrivateField(settings.badges, requestUserId, userId, friendStatus);

        res.json({
            success: true,
            badges: canViewBadges ? (user.profile?.badges || []) : []
        });
    } catch (err) {
        console.error('Get badges error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/users/:userId/privacy', verifyToken, async (req, res) => {
    const { userId } = req.params;
    const { privacyLevel } = req.body;
    const requestUserId = req.user.userId;

    try {
        if (userId !== requestUserId) {
            return res.status(403).json({ error: 'Cannot set another user\'s privacy level' });
        }

        const validLevels = ['public', 'friends', 'private'];
        if (!validLevels.includes(privacyLevel)) {
            return res.status(400).json({
                error: `Invalid privacy level. Valid levels: ${validLevels.join(', ')}`
            });
        }

        await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $set: {
                    'profile.privacyLevel': privacyLevel,
                    'profile.lastUpdated': new Date(),
                    updatedAt: new Date()
                }
            }
        );

        await logEvent('privacy_update', `Privacy level updated for user ${userId}`, userId, {
            privacyLevel: privacyLevel
        });

        res.json({
            success: true,
            privacyLevel: privacyLevel
        });

    } catch (err) {
        console.error('Set privacy level error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/admin/peers', verifyToken, async (req, res) => {
    try {
        const peers = await dbConnection.collection('peers')
            .find({})
            .sort({ createdAt: -1 })
            .toArray();

        res.json({ peers });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/peers', verifyToken, async (req, res) => {
    const { name, type, address, port, apiKey } = req.body;

    if (!name || !type || !address || !port) {
        return res.status(400).json({ error: 'Name, type, address, and port required' });
    }

    try {
        const existing = await dbConnection.collection('peers').findOne({ name });
        if (existing) {
            return res.status(409).json({ error: 'Peer name already exists' });
        }

        const newPeer = {
            id: uuidv4(),
            name,
            type,
            address,
            port,
            apiKey: apiKey ? await bcrypt.hash(apiKey, 10) : null,
            connected: false,
            lastConnected: null,
            latency: null,
            createdAt: new Date(),
            updatedAt: new Date()
        };

        const peerInsertResult = await dbConnection.collection('peers').insertOne(newPeer);
        if (!peerInsertResult.insertedId) {
            return res.status(500).json({ error: 'Failed to create peer connection' });
        }

        await logEvent('peer_create', `Peer added: ${name}`, req.user.id || req.user.userId, { peerId: newPeer.id });

        res.status(201).json({
            success: true,
            peer: newPeer
        });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/admin/peers/:id', verifyToken, async (req, res) => {
    const { name, type, address, port } = req.body;

    try {
        const updates = {
            updatedAt: new Date()
        };

        if (name) updates.name = name;
        if (type) updates.type = type;
        if (address) updates.address = address;
        if (port) updates.port = port;

        const result = await dbConnection.collection('peers').findOneAndUpdate(
            { id: req.params.id },
            { $set: updates },
            { returnDocument: 'after' }
        );

        if (!result.value) {
            return res.status(404).json({ error: 'Peer not found' });
        }

        await logEvent('peer_update', `Peer updated: ${req.params.id}`, req.user.id || req.user.username);

        res.json({
            success: true,
            peer: result.value
        });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/peers/:id/disconnect', verifyToken, async (req, res) => {
    try {
        const result = await dbConnection.collection('peers').findOneAndUpdate(
            { id: req.params.id },
            {
                $set: {
                    connected: false,
                    updatedAt: new Date()
                }
            },
            { returnDocument: 'after' }
        );

        if (!result.value) {
            return res.status(404).json({ error: 'Peer not found' });
        }

        await logEvent('peer_disconnect', `Peer disconnected: ${req.params.id}`, req.user.id || req.user.username);

        res.json({ success: true });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/peers/:id/test', verifyToken, async (req, res) => {
    try {
        const peer = await dbConnection.collection('peers').findOne({ id: req.params.id });

        if (!peer) {
            return res.status(404).json({ error: 'Peer not found' });
        }

        const startTime = Date.now();

        const maxRetries = 3;
        const baseTimeout = 2000;
        let lastError;

        for (let attempt = 0; attempt < maxRetries; attempt++) {
            try {
                const timeout = baseTimeout * Math.pow(2, attempt);
                const controller = new AbortController();
                const timeoutId = setTimeout(() => controller.abort(), timeout);

                const response = await fetch(`http://${peer.address}:${peer.port}/health`, {
                    signal: controller.signal
                });

                clearTimeout(timeoutId);

                const latency = Date.now() - startTime;

                if (response.ok) {
                    await dbConnection.collection('peers').updateOne(
                        { id: req.params.id },
                        {
                            $set: {
                                connected: true,
                                lastConnected: new Date(),
                                latency,
                                updatedAt: new Date()
                            }
                        }
                    );

                    await logEvent('peer_test', `Peer test successful: ${peer.name} (${latency}ms)`, req.user.id || req.user.username);

                    return res.json({
                        success: true,
                        latency,
                        message: 'Peer is online'
                    });
                } else {
                    throw new Error('Peer returned non-OK status');
                }
            } catch (err) {
                lastError = err;
                if (attempt < maxRetries - 1) {
                    const waitTime = baseTimeout * Math.pow(2, attempt);
                    console.warn(`[WARN] Peer test attempt ${attempt + 1} failed, retrying in ${waitTime}ms...`);
                    await new Promise(resolve => setTimeout(resolve, waitTime));
                }
            }
        }

        await logEvent('peer_test_fail', `Peer test failed after ${maxRetries} attempts: ${peer.name}`, req.user.id || req.user.username);

        res.status(503).json({
            success: false,
            message: 'Peer is offline or unreachable'
        });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/admin/peers/:id', verifyToken, async (req, res) => {
    try {
        const result = await dbConnection.collection('peers').deleteOne({ id: req.params.id });

        if (result.deletedCount === 0) {
            return res.status(404).json({ error: 'Peer not found' });
        }

        await logEvent('peer_delete', `Peer deleted: ${req.params.id}`, req.user.id || req.user.username);

        res.json({ success: true });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/admin/logs', verifyToken, async (req, res) => {
    try {
        const filter = req.query.filter || '';
        const count = parseInt(req.query.count) || 50;

        const query = filter ? { type: new RegExp(filter, 'i') } : {};

        const logs = await dbConnection.collection('logs')
            .find(query)
            .sort({ timestamp: -1 })
            .limit(count)
            .toArray();

        res.json({ logs });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/admin/logs', verifyToken, async (req, res) => {
    try {
        const clearResult = await dbConnection.collection('logs').deleteMany({});

        await logEvent('logs_clear', `System logs cleared (${clearResult.deletedCount} entries removed)`, req.user.id || req.user.username);

        res.json({ success: true, deletedCount: clearResult.deletedCount });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/users/username/:username', verifyToken, async (req, res) => {
    const { username } = req.params;
    const requestUserId = req.user.userId;

    try {
        if (!username) {
            return res.status(400).json({ error: 'Username is required' });
        }

        const user = await dbConnection.collection('users').findOne({
            username: username.toLowerCase().trim()
        });

        if (!user) {
            return res.status(404).json({
                error: 'User not found',
                username: username
            });
        }

        const isOwnProfile = requestUserId === user.id;
        const friendStatus = isOwnProfile ? 'friends' : await checkFriendStatus(requestUserId, user.id);
        const settings = normalizePrivacySettings(user.profile?.privacySettings);
        const canViewOnline = canViewPrivateField(settings.onlineStatus, requestUserId, user.id, friendStatus);
        const canViewAvatar = canViewPrivateField(settings.avatar, requestUserId, user.id, friendStatus);

        res.json({
            success: true,
            user: {
                id: user.id,
                username: user.username,
                displayName: user.name,
                avatar: canViewAvatar ? (user.profile?.profileImageUrl || user.profile?.profileImage || user.avatar || null) : null,
                isOnline: canViewOnline ? userPresence(user).isOnline : false,
                createdAt: user.createdAt.getTime(),
                role: user.role
            }
        });

    } catch (err) {
        console.error('Get user profile error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/friends/request', verifyToken, async (req, res) => {
    const { recipientId } = req.body;
    const senderId = req.user.userId;

    try {
        if (!recipientId) {
            return res.status(400).json({ error: 'recipientId is required' });
        }

        if (senderId === recipientId) {
            return res.status(400).json({ error: 'Cannot send friend request to yourself' });
        }

        const recipient = await dbConnection.collection('users').findOne({ id: recipientId });
        if (!recipient) {
            return res.status(404).json({ error: 'Recipient user not found' });
        }

        const outgoingRequest = await dbConnection.collection('friendRequests').findOne({
            senderId, recipientId
        });

        const incomingRequest = await dbConnection.collection('friendRequests').findOne({
            senderId: recipientId, recipientId: senderId
        });

        if (incomingRequest && !outgoingRequest) {
            console.log(`[FRIEND SYSTEM] Mutual friend request detected: ${senderId} <-> ${recipientId}`);

            const updateResult = await dbConnection.collection('friendRequests').updateOne(
                { id: incomingRequest.id },
                { $set: { status: 'accepted', updatedAt: new Date() } }
            );
            if (updateResult.matchedCount === 0) {
                return res.status(500).json({ error: 'Failed to update friend request status' });
            }

            const sender = await dbConnection.collection('users').findOne({ id: senderId });
            const recipient = await dbConnection.collection('users').findOne({ id: recipientId });

            const friendshipId = uuidv4();
            const friendshipResult = await dbConnection.collection('friends').insertOne({
                id: friendshipId,
                userId1: senderId,
                userId2: recipientId,
                username1: sender.username,
                username2: recipient.username,
                avatar1: sender.avatar || '',
                avatar2: recipient.avatar || '',
                createdAt: new Date(),
                updatedAt: new Date()
            });
            if (!friendshipResult.insertedId) {
                return res.status(500).json({ error: 'Failed to create friendship record' });
            }

            const deleteResult = await dbConnection.collection('friendRequests').deleteOne({ id: incomingRequest.id });
            if (deleteResult.deletedCount === 0) {
                console.warn(`[FRIEND SYSTEM] Failed to delete mutual friend request ${incomingRequest.id}`);
            }

            await logEvent('friend_request_auto_accepted', `Mutual friend request - now friends: ${senderId} <-> ${recipientId}`, senderId);

            if (global.wsClients) {
                const { broadcastToUser } = require('../websocket/broadcast-utils.js');
                broadcastToUser(global.wsClients, senderId, 'friend.request.auto_accepted', {
                    userId: recipientId,
                    username: recipient.username,
                    avatar: recipient.avatar || ''
                });
                broadcastToUser(global.wsClients, recipientId, 'friend.request.auto_accepted', {
                    userId: senderId,
                    username: sender.username,
                    avatar: sender.avatar || ''
                });
            }

            return res.status(200).json({
                success: true,
                message: 'Mutual friend request - now friends!',
                autoAccepted: true,
                friendshipId
            });
        }

        if (outgoingRequest) {
            console.log(`[FRIEND SYSTEM] Removing old request ${outgoingRequest.id} to allow fresh attempt`);
            await dbConnection.collection('friendRequests').deleteOne({ id: outgoingRequest.id });
        }

        const isFriend = await dbConnection.collection('friends').findOne({
            $or: [
                { userId1: senderId, userId2: recipientId },
                { userId1: recipientId, userId2: senderId }
            ]
        });

        if (isFriend) {
            return res.status(409).json({ error: 'Already friends with this user' });
        }

        const sender = await dbConnection.collection('users').findOne({ id: senderId });
        const user = sender;
        if (!sender) {
            return res.status(404).json({ error: 'Sender not found' });
        }

        const requestId = uuidv4();
        const now = new Date();
        const insertResult = await dbConnection.collection('friendRequests').insertOne({
            id: requestId,
            senderId,
            senderName: sender.username,
            senderAvatar: sender.avatar || '',
            recipientId,
            status: 'pending',
            createdAt: now,
            updatedAt: now
        });
        if (!insertResult.insertedId) {
            return res.status(500).json({ error: 'Failed to create friend request' });
        }

        await logEvent('friend_request_sent', `Friend request sent from ${senderId} to ${recipientId}`, senderId);

        const eventData = {
            requestId,
            senderId,
            senderUsername: sender.username,
            createdAt: now.toISOString()
        };

        if (global.wsClients) {
            const { broadcastToUser } = require('../websocket/broadcast-utils.js');
            broadcastToUser(global.wsClients, recipientId, 'friend.request.received', eventData);
        }

try {
    if (pushNotificationManager) {
        await pushNotificationManager.sendFriendRequestNotification(recipientId, {
            userId: senderId,
            username: sender.username,
            avatar: sender.profile?.profileImageUrl || sender.avatar || ''
        }, requestId);
    } else {
                await sendPushNotification(recipientId, {
                    notification: {
                        title: `Friend Request`,
                        body: `${sender.username} sent you a friend request`,
                        sound: 'default'
                    },
                    data: {
                        type: 'friend_request',
                        senderId: senderId,
                        senderName: sender.username,
                        requestId: requestId
                    }
                });
            }
        } catch (fcmErr) {
            console.warn('Friend request FCM failed:', fcmErr.message);
        }

        res.json({
            success: true,
            requestId,
            message: 'Friend request sent'
        });
    } catch (err) {
        console.error('Send friend request error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/friends/request/username', verifyToken, async (req, res) => {
    const { username } = req.body;
    const senderId = req.user.userId;

    try {
        if (!username) {
            return res.status(400).json({ error: 'username is required' });
        }

        const normalizedUsername = username.toLowerCase().trim();

        if (normalizedUsername.length < 3) {
            return res.status(400).json({ error: 'Username must be at least 3 characters' });
        }

        const recipient = await dbConnection.collection('users').findOne({
            username: normalizedUsername
        });

        if (!recipient) {
            return res.status(404).json({
                error: 'User not found',
                username: username,
                hint: 'Make sure you have the exact username'
            });
        }

        const recipientId = recipient.id;

        if (senderId === recipientId) {
            return res.status(400).json({ error: 'Cannot send friend request to yourself' });
        }

        const sender = await dbConnection.collection('users').findOne({ id: senderId });
        if (!sender) {
            return res.status(404).json({ error: 'Sender not found' });
        }

        const outgoingRequest = await dbConnection.collection('friendRequests').findOne({
            senderId, recipientId
        });

        const incomingRequest = await dbConnection.collection('friendRequests').findOne({
            senderId: recipientId, recipientId: senderId
        });

        if (incomingRequest && !outgoingRequest) {
            console.log(`[FRIEND SYSTEM] Mutual friend request detected (username): ${senderId} <-> ${recipientId}`);

            const updateReqResult = await dbConnection.collection('friendRequests').updateOne(
                { id: incomingRequest.id },
                { $set: { status: 'accepted', updatedAt: new Date() } }
            );
            if (updateReqResult.matchedCount === 0) {
                return res.status(500).json({ error: 'Failed to update friend request' });
            }

            const friendshipId = uuidv4();
            const friendshipResult = await dbConnection.collection('friends').insertOne({
                id: friendshipId,
                userId1: senderId,
                userId2: recipientId,
                username1: sender.username,
                username2: recipient.username,
                avatar1: sender.avatar || '',
                avatar2: recipient.avatar || '',
                createdAt: new Date(),
                updatedAt: new Date()
            });
            if (!friendshipResult.insertedId) {
                return res.status(500).json({ error: 'Failed to create friendship' });
            }

            const deleteReqResult = await dbConnection.collection('friendRequests').deleteOne({ id: incomingRequest.id });
            if (deleteReqResult.deletedCount === 0) {
                console.warn(`Failed to delete friend request ${incomingRequest.id}`);
            }

            await logEvent('friend_request_auto_accepted_username', `Mutual friend request - now friends: ${senderId} <-> ${recipientId}`, senderId);

            if (global.wsClients) {
                const { broadcastToUser } = require('../websocket/broadcast-utils.js');
                broadcastToUser(global.wsClients, senderId, 'friend.request.auto_accepted', {
                    userId: recipientId,
                    username: recipient.username,
                    avatar: recipient.avatar || ''
                });
                broadcastToUser(global.wsClients, recipientId, 'friend.request.auto_accepted', {
                    userId: senderId,
                    username: sender.username,
                    avatar: sender.avatar || ''
                });
            }

            return res.status(200).json({
                success: true,
                message: 'Mutual friend request - now friends!',
                autoAccepted: true,
                friendshipId
            });
        }

        if (outgoingRequest) {
            console.log(`[FRIEND SYSTEM] Removing old request ${outgoingRequest.id} to allow fresh attempt`);
            await dbConnection.collection('friendRequests').deleteOne({ id: outgoingRequest.id });
        }

        const isFriend = await dbConnection.collection('friends').findOne({
            $or: [
                { userId1: senderId, userId2: recipientId },
                { userId1: recipientId, userId2: senderId }
            ]
        });

        if (isFriend) {
            return res.status(409).json({ error: 'Already friends with this user' });
        }

        const requestId = uuidv4();
        await dbConnection.collection('friendRequests').insertOne({
            id: requestId,
            senderId,
            senderUsername: sender.username,
            senderName: sender.name || sender.username,
            senderAvatar: sender.avatar || '',
            recipientId,
            recipientUsername: recipient.username,
            status: 'pending',
            createdAt: new Date(),
            updatedAt: new Date(),
            expiresAt: new Date(Date.now() + 30 * 24 * 60 * 60 * 1000)
        });

        await logEvent('friend_request_sent_username',
            `Friend request sent from @${sender.username} to @${recipient.username}`,
            senderId,
            { recipientId, recipientUsername: recipient.username }
        );

        if (global.wsClients) {
            const { broadcastToUser } = require('../websocket/broadcast-utils.js');
            broadcastToUser(global.wsClients, recipientId, 'friend.request.received', {
                requestId,
                senderId,
                senderUsername: sender.username,
                createdAt: new Date().toISOString()
            });
        }

        res.status(201).json({
            success: true,
            requestId,
            message: `Friend request sent to @${recipient.username}`,
            recipient: {
                username: recipient.username,
                displayName: recipient.name
            }
        });
    } catch (err) {
        console.error('Send friend request by username error:', err);
        res.status(500).json({ error: err.message });
    }
});

// A friend request is addressed by two different identifiers depending on the
// action: the *request id* (used by the sender to cancel) and the *sender id*
// (used by the recipient to decline). Express cannot register both
// `DELETE /api/friends/requests/:requestId` and
// `DELETE /api/friends/requests/:senderId` - the first match always wins - so
// a single handler resolves the identifier and performs the right action.
app.delete('/api/friends/requests/:identifier', verifyToken, async (req, res) => {
    const { identifier } = req.params;
    const userId = req.user.userId;

    try {
        if (!identifier) {
            return res.status(400).json({ error: 'A request id or sender id is required' });
        }

        const friendRequests = dbConnection.collection('friendRequests');

        // 1) Sender cancelling their own outgoing request, keyed by request id.
        const ownRequest = await friendRequests.findOne({ id: identifier });
        if (ownRequest) {
            if (ownRequest.senderId !== userId) {
                return res.status(403).json({ error: 'Only the sender can cancel this request' });
            }

            const deleteResult = await friendRequests.deleteOne({ id: identifier });
            if (deleteResult.deletedCount === 0) {
                return res.status(400).json({ error: 'Failed to delete request' });
            }

            await logEvent('friend_request_canceled',
                `Friend request canceled: ${identifier}`,
                userId
            );

            try {
                const { broadcastToUser } = require('../websocket/broadcast-utils.js');
                broadcastToUser(global.wsClients, ownRequest.recipientId, 'friend.request.canceled', {
                    senderId: userId,
                    requestId: identifier,
                    canceledAt: new Date().toISOString()
                });
            } catch (broadcastErr) {
                console.warn('Friend cancel broadcast failed:', broadcastErr.message);
            }

            return res.json({
                success: true,
                message: 'Friend request canceled'
            });
        }

        // 2) Recipient declining an incoming request, keyed by sender id.
        const incoming = await friendRequests.findOne({
            senderId: identifier,
            recipientId: userId,
            status: 'pending'
        });

        if (!incoming) {
            return res.status(404).json({ error: 'Friend request not found' });
        }

        const result = await friendRequests.deleteOne({ id: incoming.id });
        if (result.deletedCount === 0) {
            return res.status(404).json({ error: 'Friend request not found' });
        }

        await logEvent('friend_request_rejected', `${userId} rejected friend request from ${identifier}`, userId);

        try {
            const { broadcastToUser } = require('../websocket/broadcast-utils.js');
            broadcastToUser(global.wsClients, identifier, 'friend.request.rejected', {
                userId,
                senderId: identifier,
                rejectedAt: new Date().toISOString()
            });
        } catch (broadcastErr) {
            console.warn('Friend reject broadcast failed:', broadcastErr.message);
        }

        res.json({
            success: true,
            message: 'Friend request rejected'
        });
    } catch (err) {
        console.error('Delete friend request error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/friends/requests/outgoing/pending', verifyToken, async (req, res) => {
    const userId = req.user.userId;

    try {
        const pendingRequests = await dbConnection.collection('friendRequests')
            .find({
                senderId: userId,
                status: 'pending'
            })
            .sort({ createdAt: -1 })
            .toArray();

        const requests = pendingRequests.map(req => ({
            requestId: req.id,
            recipientUsername: req.recipientUsername || req.recipientId,
            recipientId: req.recipientId,
            status: req.status,
            sentAt: req.createdAt.getTime(),
            expiresAt: req.expiresAt ? req.expiresAt.getTime() : null
        }));

        res.json({
            success: true,
            count: requests.length,
            requests
        });
    } catch (err) {
        console.error('Get outgoing requests error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/friends/requests/incoming/pending', verifyToken, async (req, res) => {
    const userId = req.user.userId;

    try {
        const pendingRequests = await dbConnection.collection('friendRequests')
            .find({
                recipientId: userId,
                status: 'pending'
            })
            .sort({ createdAt: -1 })
            .toArray();

        const requests = pendingRequests.map(req => ({
            id: req.id,
            requestId: req.id,
            senderUsername: req.senderUsername || req.senderName,
            senderId: req.senderId,
            senderName: req.senderName,
            recipientId: req.recipientId,
            recipientUsername: req.recipientUsername,
            status: req.status,
            sentAt: req.createdAt.getTime(),
            createdAt: req.createdAt.toISOString(),
            updatedAt: req.updatedAt ? req.updatedAt.toISOString() : req.createdAt.toISOString(),
            expiresAt: req.expiresAt ? req.expiresAt.getTime() : null
        }));

        res.json({
            success: true,
            count: requests.length,
            requests
        });
    } catch (err) {
        console.error('Get incoming requests error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/friends/requests/pending', verifyToken, async (req, res) => {
    const userId = req.user.userId;

    try {
        const pendingRequests = await dbConnection.collection('friendRequests')
            .find({
                recipientId: userId,
                status: 'pending'
            })
            .sort({ createdAt: -1 })
            .toArray();

        const requests = pendingRequests.map(req => ({
            id: req.id,
            senderId: req.senderId,
            senderName: req.senderName,
            avatar: req.senderAvatar,
            timestamp: req.createdAt
        }));

        res.json(requests);
    } catch (err) {
        console.error('Get pending requests error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/friends/requests/:senderId/accept', verifyToken, async (req, res) => {
    const { senderId } = req.params;
    const userId = req.user.userId;

    try {
        const friendRequest = await dbConnection.collection('friendRequests').findOne({
            senderId: senderId,
            recipientId: userId,
            status: 'pending'
        });

        if (!friendRequest) {
            return res.status(404).json({ error: 'Friend request not found' });
        }

        const friendshipId = uuidv4();
        const now = new Date();

        const recipientUser = await dbConnection.collection('users').findOne({ id: userId });

        let transactionSuccess = false;
        try {
            await executeWithTransaction(async (session) => {
                const friendshipInsertResult = await dbConnection.collection('friends').insertOne({
                    id: friendshipId,
                    userId1: senderId,
                    userId2: userId,
                    createdAt: now,
                    updatedAt: now
                }, { session });
                if (!friendshipInsertResult.insertedId) {
                    throw new Error('Failed to create friendship record');
                }

                const updateResult = await dbConnection.collection('friendRequests').updateOne(
                    { id: friendRequest.id },
                    { $set: { status: 'accepted', updatedAt: now } },
                    { session }
                );
                if (updateResult.matchedCount === 0) {
                    throw new Error('Failed to update friend request status');
                }
            });
            transactionSuccess = true;
        } catch (transErr) {
            console.error('Transaction error accepting friend request:', transErr.message);
            return res.status(500).json({ error: 'Failed to accept friend request: ' + transErr.message });
        }
        if (!transactionSuccess) {
            return res.status(500).json({ error: 'Transaction failed to complete' });
        }

        await logEvent('friend_request_accepted', `${userId} accepted friend request from ${senderId}`, userId);

        const eventData = {
            userId,
            username: recipientUser?.username || 'Unknown User',
            acceptedAt: now.toISOString()
        };

        if (global.wsClients) {
            const { broadcastToUser } = require('../websocket/broadcast-utils.js');
            broadcastToUser(global.wsClients, senderId, 'friend.request.accepted', eventData);
        }

        try {
            if (pushNotificationManager) {
                await pushNotificationManager.sendFriendAcceptedNotification(senderId, {
                    userId: userId,
                    username: recipientUser?.username || 'Unknown User'
                });
            } else {
                await sendPushNotification(senderId, {
                    notification: {
                        title: 'Friend Request Accepted',
                        body: `${recipientUser?.username || 'Someone'} accepted your friend request`,
                        sound: 'default'
                    },
                    data: {
                        type: 'friend_accepted',
                        userId: userId,
                        username: recipientUser?.username || 'Unknown',
                        acceptedAt: now.toISOString()
                    }
                });
            }
        } catch (fcmErr) {
            console.warn('Friend accept FCM failed:', fcmErr.message);
        }

        res.json({
            success: true,
            message: 'Friend request accepted',
            friendshipId
        });
    } catch (err) {
        console.error('Accept friend request error:', err);
        res.status(500).json({ error: err.message });
    }
});

// NOTE: the decline-by-sender route is handled together with cancel-by-request
// id above, because both share the same `DELETE /api/friends/requests/:x`
// path shape and Express would only ever reach the first registration.

app.get('/api/friends', verifyToken, async (req, res) => {
    const userId = req.user.userId;

    try {
        const user = await dbConnection.collection('users').findOne({ id: userId });
        const blockedUserIds = user?.profile?.blockedUsers || [];

        const friendships = await dbConnection.collection('friends')
            .find({
                $or: [
                    { userId1: userId },
                    { userId2: userId }
                ]
            })
            .toArray();

        const friendIds = friendships.map(f => f.userId1 === userId ? f.userId2 : f.userId1)
            .filter(id => !blockedUserIds.includes(id));

        const friends = await dbConnection.collection('users')
            .find({ id: { $in: friendIds } })
            .toArray();

        const friendList = await Promise.all(friends.map(async friend => {
            const lastActivityAt = friend.lastActivityAt ? new Date(friend.lastActivityAt) : null;
            const now = new Date();
            const fiveMinutesAgo = new Date(now.getTime() - 5 * 60 * 1000);
            const rawIsOnline = friend.isOnline === true && lastActivityAt && lastActivityAt > fiveMinutesAgo;

            const friendPrivacy = normalizePrivacySettings(friend.profile?.privacySettings);
            const friendStatus = await checkFriendStatus(userId, friend.id);
            const canView = (field) => canViewPrivateField(friendPrivacy[field], userId, friend.id, friendStatus);

            const canSeeOnline = canView('onlineStatus');
            const canSeeLastSeen = canView('lastSeen');

            let lastSeen = friend.lastActivityAt || friend.lastLogin || 'Never';
            if (!canSeeLastSeen) {
                lastSeen = 'Hidden';
            } else if (!rawIsOnline && lastActivityAt) {
                const minutesAgo = Math.floor((now - lastActivityAt) / (60 * 1000));
                if (minutesAgo < 1) lastSeen = 'Just now';
                else if (minutesAgo < 60) lastSeen = `${minutesAgo}m ago`;
                else {
                    const hoursAgo = Math.floor(minutesAgo / 60);
                    lastSeen = hoursAgo < 24 ? `${hoursAgo}h ago` : 'Offline';
                }
            }

            return {
                userId: friend.id,
                username: friend.username,
                name: friend.name || friend.username,
                email: friend.email || '',
                avatar: canView('avatar') ? (friend.profile?.profileImageUrl || friend.avatar || null) : null,
                bio: canView('bio') ? (friend.profile?.bio || '') : '',
                status: canView('status') ? (friend.profile?.status || 'Available') : 'Available',
                privacyLevel: friend.profile?.privacyLevel || 'public',
                tags: canView('tags') ? (friend.profile?.tags || friend.tags || []) : [],
                role: friend.role || 'USER',
                isAdmin: friend.role === 'ADMIN',
                isModerator: friend.role === 'MODERATOR',
                isOnline: canSeeOnline ? rawIsOnline : false,
                lastSeen: lastSeen,
                redactedFields: PRIVACY_SETTING_KEYS.filter((field) => !canView(field))
            };
        }));

        res.json({ friends: friendList });
    } catch (err) {
        console.error('Get friends list error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/sync/export', verifyToken, async (req, res) => {
    // full account export used by the desktop sync button
    const userId = req.user.userId;

    try {
        const user = await dbConnection.collection('users').findOne({ id: userId });
        const blockedUserIds = user?.profile?.blockedUsers || [];

        const friendships = await dbConnection.collection('friends')
            .find({ $or: [{ userId1: userId }, { userId2: userId }] })
            .toArray();
        const friendIds = friendships
            .map(f => f.userId1 === userId ? f.userId2 : f.userId1)
            .filter(id => !blockedUserIds.includes(id));

        let friends = [];
        const friendDocs = friendIds.length
            ? await dbConnection.collection('users').find({ id: { $in: friendIds } }).toArray()
            : [];
        friends = friendDocs.map(fr => ({
            userId: fr.id,
            username: fr.username,
            name: fr.name || fr.username,
            email: fr.email || '',
            avatar: fr.profile?.profileImageUrl || fr.avatar || null,
            bio: fr.profile?.bio || '',
            status: fr.profile?.status || 'Available',
            isOnline: fr.lastActivityAt ? new Date(fr.lastActivityAt) > new Date(Date.now() - 5 * 60 * 1000) : false
        }));

        // Message history lives only on the devices. The server has none.
        const messages = [];

        const groups = await dbConnection.collection('groups').find({}).toArray();
        const myGroups = groups.filter(g =>
            Array.isArray(g.members) && (
                g.members.includes(userId) ||
                g.members.some(m => (typeof m === 'object' && (m.userId === userId || m.id === userId)))
            ) ||
            (Array.isArray(g.adminIds) && g.adminIds.includes(userId))
        );

        const groupMessages = [];

        // Rooms are stored in the legacy `channels` collection; keep both key sets.
        const roomsAll = await dbConnection.collection(ROOM_COLLECTION).find({}).toArray();
        const myRooms = roomsAll.filter(c =>
            c.createdBy === userId ||
            (Array.isArray(c.members) && c.members.includes(userId))
        );

        const roomMessages = [];

        const groupsBrief = myGroups.map(g => {
            const activeMembers = (g.members || []).filter(Boolean);
            return {
                groupId: g.id || g.groupId || (g._id ? g._id.toString() : null),
                name: g.name,
                description: g.description,
                createdBy: g.createdBy,
                memberCount: activeMembers.length,
                members: activeMembers,
                adminIds: g.adminIds || []
            };
        });

        const roomsBrief = myRooms.map(c => ({
            channelId: c.id,
            roomId: c.id,
            channelName: c.name || c.channelName,
            roomName: c.name || c.channelName,
            channelDescription: c.description || '',
            roomDescription: c.description || '',
            creatorChannelId: c.createdBy,
            creatorRoomId: c.createdBy,
            createdBy: c.createdBy,
            members: c.members || [],
            subscriberCount: (c.members || []).length
        }));

        res.json({
            success: true,
            exportedAt: Date.now(),
            friends: friends,
            messages: messages,
            groups: groupsBrief,
            groupMessages: groupMessages,
            channels: roomsBrief,
            channelMessages: roomMessages,
            rooms: roomsBrief,
            roomMessages: roomMessages
        });
    } catch (err) {
        console.error('Sync export error:', err);
        res.status(500).json({ error: err.message });
    }
});

// ---------------------------------------------------------------------------
// Device-to-device synchronisation
//
// A phone shows a short one-time code; a desktop claims it and waits for the
// phone to upload a history bundle.  Codes live in `syncCodes` and are removed
// by a TTL index, so a stale code can never be reused.  Every route is scoped
// to the authenticated account: knowing somebody else's code is not enough.
// ---------------------------------------------------------------------------
const SYNC_CODE_TTL_MS = 5 * 60 * 1000;

function normaliseSyncCode(value) {
    return String(value || '').replace(/\D/g, '').slice(0, 6);
}

async function createSyncCode(userId) {
    const collection = dbConnection.collection('syncCodes');
    await collection.deleteMany({ userId, expiresAt: { $lt: new Date() } }).catch(() => {});

    for (let attempt = 0; attempt < 10; attempt++) {
        const code = crypto.randomInt(100000, 1000000).toString();
        const now = new Date();
        const doc = {
            code,
            userId,
            status: 'pending',
            createdAt: now,
            expiresAt: new Date(now.getTime() + SYNC_CODE_TTL_MS),
            claimedBy: null,
            claimedAt: null,
            bundle: null,
            pushedAt: null,
            messageCount: 0
        };
        try {
            await collection.insertOne(doc);
            return doc;
        } catch (err) {
            if (err.code !== 11000) throw err;
        }
    }
    throw new Error('Could not allocate a sync code');
}

app.post('/api/sync/code', verifyToken, async (req, res) => {
    try {
        const doc = await createSyncCode(req.user.userId);
        res.json({
            success: true,
            code: doc.code,
            status: doc.status,
            expiresAt: doc.expiresAt.getTime(),
            expiresIn: Math.floor(SYNC_CODE_TTL_MS / 1000)
        });
    } catch (err) {
        console.error('Sync code error:', err);
        res.status(500).json({ error: 'Could not create a sync code' });
    }
});

app.get('/api/sync/code/:code/status', verifyToken, async (req, res) => {
    try {
        const code = normaliseSyncCode(req.params.code);
        if (code.length !== 6) {
            return res.status(400).json({ error: 'A six-digit code is required' });
        }
        const doc = await dbConnection.collection('syncCodes').findOne({
            code,
            userId: req.user.userId
        });
        if (!doc) {
            return res.status(404).json({ error: 'Unknown or expired code', status: 'expired' });
        }
        const expired = new Date(doc.expiresAt).getTime() <= Date.now();
        res.json({
            success: true,
            code,
            status: expired && doc.status !== 'ready' ? 'expired' : doc.status,
            expiresAt: new Date(doc.expiresAt).getTime(),
            claimedBy: doc.claimedBy || null,
            hasBundle: !!doc.bundle,
            messageCount: doc.messageCount || 0,
            pushedAt: doc.pushedAt ? new Date(doc.pushedAt).getTime() : null
        });
    } catch (err) {
        console.error('Sync code status error:', err);
        res.status(500).json({ error: 'Could not read the sync code' });
    }
});

app.post('/api/sync/claim', verifyToken, async (req, res) => {
    try {
        const code = normaliseSyncCode(req.body?.code);
        if (code.length !== 6) {
            return res.status(400).json({ error: 'A six-digit code is required' });
        }
        const collection = dbConnection.collection('syncCodes');
        const doc = await collection.findOne({ code, userId: req.user.userId });
        if (!doc) {
            return res.status(404).json({ error: 'Unknown or expired code' });
        }
        if (new Date(doc.expiresAt).getTime() <= Date.now()) {
            return res.status(410).json({ error: 'That code has expired', status: 'expired' });
        }
        if (doc.status === 'ready') {
            return res.json({ success: true, status: 'ready', code });
        }
        if (doc.status === 'pending') {
            await collection.updateOne(
                { _id: doc._id },
                {
                    $set: {
                        status: 'claimed',
                        claimedBy: String(req.body?.deviceName || req.body?.deviceId || 'desktop'),
                        claimedAt: new Date()
                    }
                }
            );
        }
        res.json({ success: true, status: 'claimed', code });
    } catch (err) {
        console.error('Sync claim error:', err);
        res.status(500).json({ error: 'Could not claim the sync code' });
    }
});

app.post('/api/sync/push', verifyToken, async (req, res) => {
    try {
        const code = normaliseSyncCode(req.body?.code);
        const bundle = req.body?.bundle;
        if (code.length !== 6) {
            return res.status(400).json({ error: 'A six-digit code is required' });
        }
        if (!bundle || typeof bundle !== 'object' || !Array.isArray(bundle.messages)) {
            return res.status(400).json({ error: 'A bundle with a messages array is required' });
        }
        // The code is already scoped to the authenticated account. Require the
        // bundle to name that same account so a stale or malformed bundle can
        // never be imported by a different signed-in user.
        const bundleAccount = String(bundle.account_id || bundle.accountId || '');
        if (!bundleAccount) {
            return res.status(400).json({
                error: 'A sync bundle must identify its account',
                status: 'account_required'
            });
        }
        if (bundleAccount !== String(req.user.userId)) {
            return res.status(403).json({
                error: 'That history belongs to a different account',
                status: 'account_mismatch'
            });
        }
        const collection = dbConnection.collection('syncCodes');
        const doc = await collection.findOne({ code, userId: req.user.userId });
        if (!doc) {
            return res.status(404).json({ error: 'Unknown or expired code' });
        }
        if (new Date(doc.expiresAt).getTime() <= Date.now()) {
            return res.status(410).json({ error: 'That code has expired', status: 'expired' });
        }
        if (doc.status === 'pending') {
            return res.status(409).json({ error: 'The code has not been claimed yet', status: 'pending' });
        }
        const messageCount = bundle.messages.length;
        await collection.updateOne(
            { _id: doc._id },
            {
                $set: {
                    status: 'ready',
                    bundle,
                    messageCount,
                    pushedAt: new Date()
                }
            }
        );
        res.json({ success: true, status: 'ready', messageCount });
    } catch (err) {
        console.error('Sync push error:', err);
        res.status(500).json({ error: 'Could not store the sync bundle' });
    }
});

app.get('/api/sync/bundle/:code', verifyToken, async (req, res) => {
    try {
        const code = normaliseSyncCode(req.params.code);
        if (code.length !== 6) {
            return res.status(400).json({ error: 'A six-digit code is required' });
        }
        const doc = await dbConnection.collection('syncCodes').findOne({
            code,
            userId: req.user.userId
        });
        if (!doc) {
            return res.status(404).json({ error: 'Unknown or expired code' });
        }
        if (new Date(doc.expiresAt).getTime() <= Date.now()) {
            return res.status(410).json({ error: 'That code has expired', status: 'expired' });
        }
        if (doc.status !== 'ready' || !doc.bundle) {
            return res.status(409).json({
                error: 'The other device has not sent its history yet',
                status: doc.status
            });
        }
        res.json({
            success: true,
            code,
            status: 'ready',
            bundle: doc.bundle,
            messageCount: doc.messageCount || 0,
            pushedAt: doc.pushedAt ? new Date(doc.pushedAt).getTime() : null
        });
    } catch (err) {
        console.error('Sync bundle error:', err);
        res.status(500).json({ error: 'Could not read the sync bundle' });
    }
});

app.delete('/api/friends/:friendId', verifyToken, async (req, res) => {
    const { friendId } = req.params;
    const userId = req.user.userId;

    try {
        const friendship = await dbConnection.collection('friends').findOne({
            $or: [
                { userId1: userId, userId2: friendId },
                { userId1: friendId, userId2: userId }
            ]
        });

        if (!friendship) {
            return res.status(404).json({ error: 'Friendship not found' });
        }

        const deleteResult = await dbConnection.collection('friends').deleteOne({ id: friendship.id });
        if (deleteResult.deletedCount === 0) {
            return res.status(500).json({ error: 'Failed to remove friendship - database error' });
        }

        await logEvent('friend_removed', `${userId} removed friend ${friendId}`, userId);

        try {
            const { broadcastToUser } = require('../websocket/broadcast-utils.js');
            broadcastToUser(global.wsClients, friendId, 'friend.removed', {
                userId,
                friendId,
                removedAt: new Date().toISOString()
            });
        } catch (broadcastErr) {
            console.warn('Friend removal broadcast failed:', broadcastErr.message);
        }

        res.json({
            success: true,
            message: 'Friend removed'
        });
    } catch (err) {
        console.error('Remove friend error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/friends/:userId/block', verifyToken, async (req, res) => {
    const { userId: blockUserId } = req.params;
    const currentUserId = req.user.userId;

    try {
        if (currentUserId === blockUserId) {
            return res.status(400).json({ error: 'Cannot block yourself' });
        }

        await setUserBlock(currentUserId, blockUserId, true);
        const blockId = blockUserId;

        const unfriendResult = await dbConnection.collection('friends').deleteOne({
            $or: [
                { userId1: currentUserId, userId2: blockUserId },
                { userId1: blockUserId, userId2: currentUserId }
            ]
        });

        const deleteRequestsResult = await dbConnection.collection('friendRequests').deleteMany({
            $or: [
                { senderId: currentUserId, recipientId: blockUserId },
                { senderId: blockUserId, recipientId: currentUserId }
            ]
        });
        if (deleteRequestsResult.deletedCount === 0) {
            console.warn(`No pending friend requests found to delete between ${currentUserId} and ${blockUserId}`);
        }

        await logEvent('user_blocked', `${currentUserId} blocked user ${blockUserId}`, currentUserId);

        res.json({
            success: true,
            message: 'User blocked',
            blockId
        });
    } catch (err) {
        console.error('Block user error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/friends/:userId/unblock', verifyToken, async (req, res) => {
    const { userId: blockUserId } = req.params;
    const currentUserId = req.user.userId;

    try {
        if (currentUserId === blockUserId) {
            return res.status(400).json({ error: 'Cannot unblock yourself' });
        }
        await setUserBlock(currentUserId, blockUserId, false);
        await logEvent('user_unblocked', `${currentUserId} unblocked user ${blockUserId}`, currentUserId);
        res.json({ success: true, message: 'User unblocked' });
    } catch (err) {
        console.error('Unblock user error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/health', (req, res) => {
    res.json({
        status: 'online',
        timestamp: new Date(),
        uptime: process.uptime()
    });
});

app.get('/api/health', (req, res) => {
    res.json({
        status: 'UP',
        timestamp: new Date(),
        uptime: process.uptime(),
        service: 'FreeTime Master-Server API',
        version: '1.0.0'
    });
});

app.get('/api/admin/stats', verifyToken, requireAdmin, async (req, res) => {
    try {
        const totalUsers = await dbConnection.collection('users').countDocuments();

        const onlineUsers = await dbConnection.collection('users').countDocuments({ isOnline: true });

        const totalPeers = await dbConnection.collection('peers').countDocuments();
        const connectedPeers = await dbConnection.collection('peers').countDocuments({ connected: true });
        const admins = await dbConnection.collection('users').countDocuments({ role: 'ADMIN' });
        const mods = await dbConnection.collection('users').countDocuments({ role: 'MODERATOR' });
        const users = await dbConnection.collection('users').countDocuments({ role: 'USER' });

        let wsStats = {
            active: 0,
            maximum: 35000,
            queued: 0,
            percentageUsed: 0
        };

        try {
            const wsResponse = await fetch('http://localhost:8080/queue-status', { timeout: 2000 });
            if (wsResponse.ok) {
                const wsData = await wsResponse.json();
                const q = wsData.queue || {};
                wsStats = {
                    active: q.currentActive || 0,
                    maximum: q.maxCapacity || 35000,
                    queued: q.size || 0,
                    percentageUsed: q.percentageUsed || 0
                };
            }
        } catch (err) {
            console.warn('[WARN] Could not fetch WebSocket queue stats:', err.message);
        }

        const allUsersList = await dbConnection.collection('users').find({}, { projection: { tags: 1 } }).toArray();
        const vip = allUsersList.filter(u => u.tags && u.tags.includes('vip')).length;

        const openReports = await dbConnection.collection('abuseReports').countDocuments({ status: 'open' });
        const resolvedReports = await dbConnection.collection('abuseReports').countDocuments({ status: 'resolved' });
        const dismissedReports = await dbConnection.collection('abuseReports').countDocuments({ status: 'dismissed' });

        res.json({
            users: {
                total: totalUsers,
                online: onlineUsers,
                offline: totalUsers - onlineUsers,
                admins,
                mods,
                users,
                vip
            },
            reports: {
                open: openReports,
                resolved: resolvedReports,
                dismissed: dismissedReports
            },
            peers: {
                total: totalPeers,
                connected: connectedPeers
            },
            connectionQueue: {
                active: wsStats.active,
                maximum: wsStats.maximum,
                queued: wsStats.queued,
                available: Math.max(0, wsStats.maximum - wsStats.active),
                percentageUsed: wsStats.percentageUsed,
                atCapacity: wsStats.active >= wsStats.maximum,
                message: wsStats.active >= wsStats.maximum ?
                    `Server at capacity. ${wsStats.queued} connections waiting.` :
                    `${Math.max(0, wsStats.maximum - wsStats.active)} connections available`
            },
            uptime: process.uptime(),
            timestamp: new Date()
        });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});


app.post('/api/admin/broadcast', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }

        const { message, targetUsers, title } = req.body;
        if (!message || !title) {
            return res.status(400).json({ error: 'Message and title are required' });
        }

        const broadcastId = require('uuid').v4();
        const now = new Date();

        let targets = [];
        if (targetUsers === 'all') {
            const allUsers = await dbConnection.collection('users').find({}, { projection: { id: 1 } }).toArray();
            targets = allUsers.map(u => u.id);
        } else if (Array.isArray(targetUsers)) {
            targets = targetUsers;
        } else {
            return res.status(400).json({ error: 'targetUsers must be "all" or an array of user IDs' });
        }

        const broadcast = {
            id: broadcastId,
            title: title,
            message: message,
            createdBy: req.user.userId,
            sentTo: targets,
            totalRecipients: targets.length,
            sentAt: now,
            delivered: 0,
            failed: 0
        };

        await dbConnection.collection('broadcasts').insertOne(broadcast);

        const { broadcastToUser } = require('../websocket/broadcast-utils.js');
        let delivered = 0;
        let failed = 0;

        for (const userId of targets) {
            try {
                broadcastToUser(global.wsClients, userId, 'admin:broadcast', {
                    id: broadcastId,
                    title: title,
                    message: message,
                    sentAt: now
                });
                delivered++;
            } catch (err) {
                try {
                    const targetUser = await dbConnection.collection('users').findOne({ id: userId });
                    if (targetUser && targetUser.fcmToken) {
                        delivered++;
                    }
                } catch (fcmErr) {
                    failed++;
                }
            }
        }

        await dbConnection.collection('broadcasts').updateOne(
            { id: broadcastId },
            { $set: { delivered, failed } }
        );

        await logEvent('admin_broadcast_sent', `Broadcast sent to ${targets.length} users`, req.user.userId);

        res.json({
            id: broadcastId,
            message: message,
            sentTo: targets.length,
            delivered: delivered,
            failed: failed,
            timestamp: now
        });
    } catch (err) {
        console.error('Broadcast error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/email/send', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }

        const { subject, htmlContent, plainText, targetUsers } = req.body;
        if (!subject || (!htmlContent && !plainText)) {
            return res.status(400).json({ error: 'Subject and content (HTML or plain text) are required' });
        }

        const emailBatchId = require('uuid').v4();
        const now = new Date();

        let targets = [];
        if (targetUsers === 'all') {
            const allUsers = await dbConnection.collection('users').find({}, { projection: { id: 1, email: 1 } }).toArray();
            targets = allUsers.filter(u => u.email);
        } else if (Array.isArray(targetUsers)) {
            const users = await dbConnection.collection('users').find(
                { id: { $in: targetUsers } },
                { projection: { id: 1, email: 1 } }
            ).toArray();
            targets = users.filter(u => u.email);
        } else {
            return res.status(400).json({ error: 'targetUsers must be "all" or an array of user IDs' });
        }

        const emailBatch = {
            id: emailBatchId,
            subject: subject,
            content: htmlContent || plainText,
            createdBy: req.user.userId,
            sentTo: targets.map(u => u.id),
            totalRecipients: targets.length,
            sentAt: now,
            delivered: 0,
            failed: 0,
            bounced: 0
        };

        await dbConnection.collection('emailBatches').insertOne(emailBatch);

        let delivered = 0;
        let failed = 0;

        for (const userObj of targets) {
            try {
                android.util.Log.d('EMAIL_SEND', `Email queued for ${userObj.email}`);
                delivered++;
            } catch (err) {
                failed++;
            }
        }

        await dbConnection.collection('emailBatches').updateOne(
            { id: emailBatchId },
            { $set: { delivered, failed } }
        );

        await logEvent('admin_email_sent', `Email batch sent to ${targets.length} users`, req.user.userId);

        res.json({
            id: emailBatchId,
            subject: subject,
            sentTo: targets.length,
            queued: delivered,
            failed: failed,
            timestamp: now
        });
    } catch (err) {
        console.error('Email send error:', err);
        res.status(500).json({ error: err.message });
    }
});

async function createRoom(req, res) {
    const name = req.body.roomName || req.body.channelName || req.body.name;
    const { description, isPublic } = req.body;
    const createdBy = req.user.userId;

    try {
        if (!name || name.trim().length === 0) {
            return res.status(400).json({ error: 'Channel name is required' });
        }

        const roomId = uuidv4();
        const now = new Date();

        const room = {
            id: roomId,
            name: name.trim(),
            description: description || '',
            createdBy: createdBy,
            createdAt: now,
            updatedAt: now,
            isPublic: isPublic !== false,
            members: [createdBy],
            adminIds: [createdBy],
            messageCount: 0,
            subscriberCount: 1,
            type: 'public',
            isAdminOnly: false
        };

        await dbConnection.collection(ROOM_COLLECTION).insertOne(room);
        await logEvent('channel_created', `Room ${name} created by ${createdBy}`, createdBy, {
            channelId: roomId,
            roomId: roomId,
            roomName: name.trim()
        });

        if (wss && wss.clients) {
            const legacyBroadcast = JSON.stringify({
                type: 'channel_created',
                event: 'channel_created',
                channelId: roomId,
                roomId: roomId,
                channel: room,
                room: room,
                timestamp: new Date()
            });
            const roomBroadcast = JSON.stringify({
                type: 'room_created',
                event: 'room_created',
                channelId: roomId,
                roomId: roomId,
                channel: room,
                room: room,
                timestamp: new Date()
            });

            Array.from(wss.clients).forEach(client => {
                if (client.userId && client.readyState === 1) {
                    client.send(legacyBroadcast);
                    client.send(roomBroadcast);
                }
            });
            console.log(` Broadcast room_created event for room: ${name}`);
        }

        res.status(201).json({
            success: true,
            channelId: roomId,
            roomId: roomId,
            channelName: name.trim(),
            roomName: name.trim(),
            channel: room,
            room: room
        });
    } catch (err) {
        console.error('Create room error:', err);
        res.status(500).json({ error: err.message });
    }
}

async function listRooms(req, res) {
    const { query } = req.query;

    try {
        let filter = { isPublic: true };

        if (query) {
            filter = {
                ...filter,
                $or: [
                    { name: { $regex: query, $options: 'i' } },
                    { description: { $regex: query, $options: 'i' } }
                ]
            };
        }

        const rooms = await dbConnection
            .collection(ROOM_COLLECTION)
            .find(filter)
            .limit(50)
            .sort({ messageCount: -1 })
            .toArray();

        res.json({
            success: true,
            channels: rooms,
            rooms: rooms
        });
    } catch (err) {
        console.error('List rooms error:', err);
        res.status(500).json({ error: err.message });
    }
}

async function listFeaturedRooms(req, res) {
    try {
        const featuredRooms = await dbConnection
            .collection(ROOM_COLLECTION)
            .find({ isPublic: true })
            .sort({ messageCount: -1 })
            .limit(10)
            .toArray();

        res.json({
            success: true,
            channels: featuredRooms,
            rooms: featuredRooms
        });
    } catch (err) {
        console.error('Get featured rooms error:', err);
        res.status(500).json({ error: err.message });
    }
}

async function subscribeToRoom(req, res) {
    const roomId = req.body?.roomId || req.body?.channelId || req.params?.roomId || req.params?.channelId;
    const userId = req.user.userId;

    try {
        const room = await dbConnection.collection(ROOM_COLLECTION).findOne({ id: roomId });

        if (!room) {
            return res.status(404).json({ error: 'Channel not found' });
        }

        if (room.members && room.members.includes(userId)) {
            return res.status(409).json({ error: 'Already subscribed to this channel' });
        }

        await dbConnection.collection(ROOM_COLLECTION).updateOne(
            { id: roomId },
            {
                $addToSet: { members: userId },
                $inc: { subscriberCount: 1 },
                $set: { updatedAt: new Date() }
            }
        );

        await logEvent('channel_subscribed', `User subscribed to ${room.name}`, userId, {
            channelId: roomId,
            roomId: roomId,
            roomName: room.name
        });

        broadcastRoomEventToMembers(room, ['channel.member.joined', 'room.member.joined'], {
            channelId: roomId,
            roomId: roomId,
            channelName: room.name,
            roomName: room.name,
            memberId: userId,
            userId: userId,
            username: req.user.username,
            displayName: req.user.username,
            action: 'joined',
            timestamp: Date.now()
        });

        res.json({
            success: true,
            channelId: roomId,
            roomId: roomId,
            channelName: room.name,
            roomName: room.name,
            message: 'Subscribed to channel'
        });
    } catch (err) {
        console.error('Subscribe to room error:', err);
        res.status(500).json({ error: err.message });
    }
}

async function unsubscribeFromRoom(req, res) {
    const roomId = req.body?.roomId || req.body?.channelId || req.params?.roomId || req.params?.channelId;
    const userId = req.user.userId;

    try {
        const room = await dbConnection.collection(ROOM_COLLECTION).findOne({ id: roomId });

        if (!room) {
            return res.status(404).json({ error: 'Channel not found' });
        }

        if (!room.members || !room.members.includes(userId)) {
            return res.status(404).json({ error: 'Not subscribed to this channel' });
        }

        await dbConnection.collection(ROOM_COLLECTION).updateOne(
            { id: roomId },
            {
                $pull: { members: userId },
                $inc: { subscriberCount: -1 },
                $set: { updatedAt: new Date() }
            }
        );

        await logEvent('channel_unsubscribed', `User unsubscribed from ${room.name}`, userId, {
            channelId: roomId,
            roomId: roomId,
            roomName: room.name
        });

        broadcastRoomEventToMembers(room, ['channel.member.left', 'room.member.left'], {
            channelId: roomId,
            roomId: roomId,
            channelName: room.name,
            roomName: room.name,
            memberId: userId,
            userId: userId,
            username: req.user.username,
            displayName: req.user.username,
            action: 'left',
            timestamp: Date.now()
        });

        res.json({
            success: true,
            channelId: roomId,
            roomId: roomId,
            channelName: room.name,
            roomName: room.name,
            message: 'Unsubscribed from channel'
        });
    } catch (err) {
        console.error('Unsubscribe from room error:', err);
        res.status(500).json({ error: err.message });
    }
}

async function getRoomMessagePermission(req, res) {
    const roomId = req.body?.roomId || req.body?.channelId || req.params?.roomId || req.params?.channelId;
    const userId = req.user.userId;

    try {
        const room = await dbConnection.collection(ROOM_COLLECTION).findOne({
            id: roomId
        });

        if (!room) {
            return res.status(404).json({ error: 'Channel not found' });
        }

        const isMember = room.members && room.members.includes(userId);
        if (!isMember) {
            return res.status(403).json({
                canSendMessage: false,
                reason: 'Not a member of this channel',
                role: 'none',
                channelId: roomId,
                roomId: roomId,
                roomName: room.name
            });
        }

        const isAdmin = room.adminIds && room.adminIds.includes(userId);
        const isAdminOnly = room.type === 'admin_only' || room.isAdminOnly;

        if (isAdminOnly && !isAdmin) {
            return res.json({
                canSendMessage: false,
                reason: 'This is an admin-only channel',
                role: 'member',
                permissionType: 'admin_only',
                channelId: roomId,
                roomId: roomId,
                roomName: room.name
            });
        }

        res.json({
            canSendMessage: true,
            reason: null,
            role: isAdmin ? 'admin' : 'member',
            permissionType: room.type || 'public',
            channelId: roomId,
            roomId: roomId,
            roomName: room.name
        });

    } catch (err) {
        console.error('Check message permission error:', err);
        res.status(500).json({ error: err.message });
    }
}

async function sendRoomMessage(req, res) {
    const roomId = req.body?.roomId || req.body?.channelId || req.params?.roomId || req.params?.channelId;
    const { content, mediaShareMode, mediaId, mediaType, mediaName, mediaSize, stickerId, packId, stickerEmoji, encrypted, encryptionKey } = req.body;
    const senderId = req.user.userId;

    try {
        if (!content || String(content).trim().length === 0) {
            return res.status(400).json({ error: 'Message content is required' });
        }
        const room = await dbConnection.collection(ROOM_COLLECTION).findOne({ id: roomId });
        if (!room) return res.status(404).json({ error: 'Channel not found' });
        if (!(room.members || []).includes(senderId)) {
            return res.status(403).json({ error: 'Not a member of this channel' });
        }
        const isAdmin = (room.adminIds || []).includes(senderId);
        if ((room.type === 'admin_only' || room.isAdminOnly) && !isAdmin) {
            return res.status(403).json({ error: 'Only admins can send messages in this channel' });
        }

        const messageId = uuidv4();
        const now = new Date();
        const messageEventData = {
            id: messageId,
            messageId,
            channelId: roomId,
            roomId,
            senderId,
            senderUsername: req.user.username,
            content: String(content).trim(),
            mediaShareMode: mediaShareMode || 'protected',
            mediaId: mediaId || null,
            mediaType: mediaType || null,
            mediaName: mediaName || null,
            mediaSize: mediaSize || 0,
            stickerId: stickerId || null,
            packId: packId || null,
            stickerEmoji: stickerEmoji || null,
            encrypted: encrypted || false,
            encryptionKey: encryptionKey || null,
            createdAt: now,
            timestamp: now.getTime(),
            isGroupMessage: false,
            isChannelMessage: true,
            isRoomMessage: true
        };

        const relayKey = messageRelay.keyForRoom(roomId);
        messageRelay.enqueue(relayKey, messageEventData);
        broadcastRoomEventToMembers(
            room,
            ['channel.message.received', 'room.message.received'],
            messageEventData,
            senderId
        );
        if (messageRelay.isRoomConnected(roomId)) messageRelay.drain(relayKey);

        const messageBody = messageEventData.content;
        try {
            for (const memberId of (room.members || [])) {
                if (memberId === senderId) continue;
                const preview = messageBody.length > 100 ? messageBody.substring(0, 97) + '...' : messageBody;
                await sendPushNotification(memberId, {
                    notification: { title: `${req.user.username || 'Someone'} in #${room.name}`, body: preview },
                    data: {
                        type: 'channel_message',
                        channelId: roomId,
                        roomId,
                        channelName: room.name,
                        roomName: room.name,
                        messagePreview: preview,
                        messageContent: messageBody,
                        messageId
                    }
                });
            }
        } catch (fcmErr) {
            console.warn('Room message FCM failed:', fcmErr.message);
        }

        await logEvent('channel_message_sent', `Message sent to room ${room.name}`, senderId, {
            channelId: roomId, roomId, messageId
        });
        res.status(201).json({
            success: true,
            messageId,
            channelId: roomId,
            roomId,
            channelName: room.name,
            roomName: room.name,
            timestamp: now.getTime(),
            mediaShareMode: messageEventData.mediaShareMode,
            mediaId: messageEventData.mediaId,
            mediaType: messageEventData.mediaType,
            mediaName: messageEventData.mediaName,
            mediaSize: messageEventData.mediaSize,
            stickerId: messageEventData.stickerId,
            packId: messageEventData.packId,
            stickerEmoji: messageEventData.stickerEmoji,
            encrypted: messageEventData.encrypted,
            encryptionKey: messageEventData.encryptionKey
        });
    } catch (err) {
        console.error('Send room message error:', err);
        res.status(500).json({ error: err.message });
    }
}

async function getRoomMessages(req, res) {
    const roomId = req.body?.roomId || req.body?.channelId || req.params?.roomId || req.params?.channelId;
    const { limit = 50 } = req.query;

    try {
        const room = await dbConnection.collection(ROOM_COLLECTION).findOne({ id: roomId });
        if (!room) return res.status(404).json({ error: 'Channel not found' });
        const messages = messageRelay.take(
            messageRelay.keyForRoom(roomId),
            () => true,
            parseInt(limit) || 50
        );
        res.json({
            success: true,
            channelId: roomId,
            roomId,
            channelName: room.name,
            roomName: room.name,
            messages,
            total: messages.length
        });
    } catch (err) {
        console.error('Get room messages error:', err);
        res.status(500).json({ error: err.message });
    }
}

async function getRoomMembers(req, res) {
    const roomId = req.body?.roomId || req.body?.channelId || req.params?.roomId || req.params?.channelId;

    try {
        const room = await dbConnection.collection(ROOM_COLLECTION).findOne({
            id: roomId
        });

        if (!room) {
            return res.status(404).json({ error: 'Channel not found' });
        }

        const memberIds = room.members || [];
        const members = await dbConnection.collection('users')
            .find({
                id: { $in: memberIds }
            })
            .project({
                password: 0,
                twoFactorAuth: 0,
                email: 0
            })
            .toArray();

        const enrichedMembers = members.map(member => ({
            userId: member.id,
            username: member.username,
            displayName: member.name,
            role: (room.adminIds && room.adminIds.includes(member.id)) ? 'admin' : 'member',
            isAdmin: room.adminIds && room.adminIds.includes(member.id),
            isOnline: userPresence(member).isOnline
        }));

        res.json({
            success: true,
            channelId: roomId,
            roomId: roomId,
            channelName: room.name,
            roomName: room.name,
            memberCount: enrichedMembers.length,
            members: enrichedMembers.sort((a, b) => {
                if (a.isAdmin !== b.isAdmin) return b.isAdmin ? 1 : -1;
                return a.username.localeCompare(b.username);
            })
        });

    } catch (err) {
        console.error('Get room members error:', err);
        res.status(500).json({ error: err.message });
    }
}

async function promoteRoomMember(req, res) {
    const roomId = req.body?.roomId || req.body?.channelId || req.params?.roomId || req.params?.channelId;
    const memberId = req.body?.memberId || req.params?.memberId;
    const requesterId = req.user.userId;

    try {
        const room = await dbConnection.collection(ROOM_COLLECTION).findOne({
            id: roomId
        });

        if (!room) {
            return res.status(404).json({ error: 'Channel not found' });
        }

        if (!room.adminIds || !room.adminIds.includes(requesterId)) {
            return res.status(403).json({ error: 'Only channel admins can promote members' });
        }

        if (!room.members || !room.members.includes(memberId)) {
            return res.status(404).json({ error: 'User is not a channel member' });
        }

        if (room.adminIds && room.adminIds.includes(memberId)) {
            return res.status(409).json({ error: 'User is already an admin' });
        }

        const updateResult = await dbConnection.collection(ROOM_COLLECTION).updateOne(
            { id: roomId },
            {
                $push: { adminIds: memberId }
            }
        );

        if (updateResult.modifiedCount === 0) {
            return res.status(400).json({ error: 'Failed to promote user' });
        }

        await logEvent('channel_member_promoted',
            `Member promoted to admin in room ${room.name}`,
            requesterId,
            { channelId: roomId, roomId: roomId, roomName: room.name, memberId: memberId }
        );

        broadcastRoomEventToMembers(room, ['channel.member.promoted', 'room.member.promoted'], {
            channelId: roomId,
            roomId: roomId,
            channelName: room.name,
            roomName: room.name,
            memberId: memberId,
            promotedBy: requesterId,
            newRole: 'admin',
            promotedAt: new Date().toISOString()
        });

        res.json({
            success: true,
            message: `User promoted to room admin`,
            memberId: memberId,
            channelId: roomId,
            roomId: roomId,
            role: 'admin'
        });

    } catch (err) {
        console.error('Promote member error:', err);
        res.status(500).json({ error: err.message });
    }
}

async function demoteRoomMember(req, res) {
    const roomId = req.body?.roomId || req.body?.channelId || req.params?.roomId || req.params?.channelId;
    const memberId = req.body?.memberId || req.params?.memberId;
    const requesterId = req.user.userId;

    try {
        const room = await dbConnection.collection(ROOM_COLLECTION).findOne({
            id: roomId
        });

        if (!room) {
            return res.status(404).json({ error: 'Channel not found' });
        }

        if (!room.adminIds || !room.adminIds.includes(requesterId)) {
            return res.status(403).json({ error: 'Only channel admins can demote members' });
        }

        if (!room.adminIds || !room.adminIds.includes(memberId)) {
            return res.status(404).json({ error: 'User is not an admin' });
        }

        if (room.adminIds.length === 1 && room.adminIds[0] === memberId) {
            return res.status(400).json({ error: 'Cannot demote the last channel admin' });
        }

        const updateResult = await dbConnection.collection(ROOM_COLLECTION).updateOne(
            { id: roomId },
            {
                $pull: { adminIds: memberId }
            }
        );

        if (updateResult.modifiedCount === 0) {
            return res.status(400).json({ error: 'Failed to demote user' });
        }

        await logEvent('channel_member_demoted',
            `Member demoted from admin in room ${room.name}`,
            requesterId,
            { channelId: roomId, roomId: roomId, roomName: room.name, memberId: memberId }
        );

        broadcastRoomEventToMembers(room, ['channel.member.demoted', 'room.member.demoted'], {
            channelId: roomId,
            roomId: roomId,
            channelName: room.name,
            roomName: room.name,
            memberId: memberId,
            demotedBy: requesterId,
            newRole: 'member',
            demotedAt: new Date().toISOString()
        });

        res.json({
            success: true,
            message: `User demoted to regular member`,
            memberId: memberId,
            channelId: roomId,
            roomId: roomId,
            role: 'member'
        });

    } catch (err) {
        console.error('Demote member error:', err);
        res.status(500).json({ error: err.message });
    }
}

async function deleteRoomMessage(req, res) {
    const roomId = req.body?.roomId || req.body?.channelId || req.params?.roomId || req.params?.channelId;
    const messageId = req.body?.messageId || req.params?.messageId;
    const requesterId = req.user.userId;

    try {
        const room = await dbConnection.collection(ROOM_COLLECTION).findOne({ id: roomId });
        if (!room) return res.status(404).json({ error: 'Channel not found' });
        if (!(room.adminIds || []).includes(requesterId)) {
            return res.status(403).json({ error: 'Only channel admins can delete messages' });
        }
        messageRelay.removeFromAll(messageId);
        const deletedAt = new Date().toISOString();
        await logEvent('channel_message_deleted', `Message deleted from room ${room.name}`, requesterId, {
            channelId: roomId, roomId, roomName: room.name, messageId
        });
        broadcastRoomEventToMembers(room, ['channel.message.deleted', 'room.message.deleted'], {
            channelId: roomId,
            roomId,
            channelName: room.name,
            roomName: room.name,
            messageId,
            deletedBy: requesterId,
            deletedAt
        });
        res.json({ success: true, message: 'Message deleted', messageId, channelId: roomId, roomId });
    } catch (err) {
        console.error('Delete room message error:', err);
        res.status(500).json({ error: err.message });
    }
}

async function getRoomInfo(req, res) {
    const roomId = req.body?.roomId || req.body?.channelId || req.params?.roomId || req.params?.channelId;
    const userId = req.user.userId;

    try {
        const room = await dbConnection.collection(ROOM_COLLECTION).findOne({
            id: roomId
        });

        if (!room) {
            return res.status(404).json({ error: 'Channel not found' });
        }

        const isMember = room.members && room.members.includes(userId);
        if (!isMember) {
            return res.status(403).json({ error: 'Not a member of this channel' });
        }

        const isAdmin = room.adminIds && room.adminIds.includes(userId);

        res.json({
            success: true,
            channelId: room.id,
            roomId: room.id,
            name: room.name,
            channelName: room.name,
            roomName: room.name,
            description: room.description || '',
            type: room.type || 'public',
            isAdminOnly: room.type === 'admin_only' || room.isAdminOnly,
            isAdmin: isAdmin,
            adminCount: room.adminIds ? room.adminIds.length : 0,
            memberCount: room.members ? room.members.length : 0,
            createdAt: room.createdAt.getTime()
        });

    } catch (err) {
        console.error('Get room info error:', err);
        res.status(500).json({ error: err.message });
    }
}

// Legacy Channels routes - kept unchanged so existing clients keep working.
app.post('/api/channels', verifyToken, createRoom);
app.get('/api/channels', verifyToken, listRooms);
app.get('/api/channels/featured', verifyToken, listFeaturedRooms);
app.post('/api/channels/:channelId/subscribe', verifyToken, subscribeToRoom);
app.post('/api/channels/:channelId/unsubscribe', verifyToken, unsubscribeFromRoom);
app.get('/api/channels/:channelId/permissions/message', verifyToken, getRoomMessagePermission);
app.post('/api/channels/:channelId/messages', verifyToken, sendRoomMessage);
app.get('/api/channels/:channelId/messages', verifyToken, getRoomMessages);
app.get('/api/channels/:channelId/members', verifyToken, getRoomMembers);
app.post('/api/channels/:channelId/members/:memberId/promote', verifyToken, promoteRoomMember);
app.post('/api/channels/:channelId/members/:memberId/demote', verifyToken, demoteRoomMember);
app.delete('/api/channels/:channelId/messages/:messageId', verifyToken, deleteRoomMessage);
app.get('/api/channels/:channelId', verifyToken, getRoomInfo);

// Rooms aliases - additive routes delegating to the exact same handlers.
app.post('/api/rooms', verifyToken, createRoom);
app.get('/api/rooms', verifyToken, listRooms);
app.get('/api/rooms/featured', verifyToken, listFeaturedRooms);
app.post('/api/rooms/:roomId/subscribe', verifyToken, subscribeToRoom);
app.post('/api/rooms/:roomId/unsubscribe', verifyToken, unsubscribeFromRoom);
app.get('/api/rooms/:roomId/permissions/message', verifyToken, getRoomMessagePermission);
app.post('/api/rooms/:roomId/messages', verifyToken, sendRoomMessage);
app.get('/api/rooms/:roomId/messages', verifyToken, getRoomMessages);
app.get('/api/rooms/:roomId/members', verifyToken, getRoomMembers);
app.post('/api/rooms/:roomId/members/:memberId/promote', verifyToken, promoteRoomMember);
app.post('/api/rooms/:roomId/members/:memberId/demote', verifyToken, demoteRoomMember);
app.delete('/api/rooms/:roomId/messages/:messageId', verifyToken, deleteRoomMessage);
app.get('/api/rooms/:roomId', verifyToken, getRoomInfo);

app.post('/api/chat/:recipientId/typing', verifyToken, async (req, res) => {
    const { recipientId } = req.params;
    const userId = req.user.userId;

    try {
        if (!(await requireFriendsForChat(res, userId, recipientId))) return;
        const typingData = {
            userId,
            username: req.user.username,
            recipientId,
            isTyping: true,
            timestamp: Date.now()
        };

        if (global.wsClients) {
            const { broadcastToUser } = require('../websocket/broadcast-utils.js');
            broadcastToUser(global.wsClients, recipientId, 'user.typing', typingData);
            broadcastToUser(global.wsClients, recipientId, 'user_typing', typingData);
        }

        res.json({ success: true, message: 'Typing indicator sent' });
    } catch (err) {
        console.error('Typing indicator error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/chat/:recipientId/typing-stop', verifyToken, async (req, res) => {
    const { recipientId } = req.params;
    const userId = req.user.userId;

    try {
        if (!(await requireFriendsForChat(res, userId, recipientId))) return;
        const typingData = {
            userId,
            username: req.user.username,
            recipientId,
            isTyping: false,
            timestamp: Date.now()
        };

        if (global.wsClients) {
            const { broadcastToUser } = require('../websocket/broadcast-utils.js');
            broadcastToUser(global.wsClients, recipientId, 'user.typing', typingData);
            broadcastToUser(global.wsClients, recipientId, 'user_typing', typingData);
        }

        res.json({ success: true, message: 'Typing stopped' });
    } catch (err) {
        console.error('Stop typing error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/messages/:messageId/read', verifyToken, async (req, res) => {
    // Receipts are device-owned; the server only forwards the event while the
    // message envelope is still in RAM.
    const { messageId } = req.params;
    const userId = req.user.userId;
    const now = new Date();
    const entry = messageRelay.markRead(messageId, userId);

    if (entry && entry.message && String(entry.message.senderId) !== String(userId)) {
        const { broadcastToUser } = require('../websocket/broadcast-utils.js');
        broadcastToUser(global.wsClients, entry.message.senderId, 'message.read', {
            messageId,
            readBy: userId,
            username: req.user.username,
            readAt: now,
            conversationId: entry.message.conversationId
        });
    }

    res.json({ success: true, message: 'Message marked as read', readAt: now });
});

app.post('/api/chat/:recipientId/read-all', verifyToken, async (req, res) => {
    const { recipientId } = req.params;
    const userId = req.user.userId;
    const now = new Date();
    const { broadcastToUser } = require('../websocket/broadcast-utils.js');
    broadcastToUser(global.wsClients, recipientId, 'conversation.allRead', {
        conversationId: recipientId,
        readBy: userId,
        username: req.user.username,
        readAt: now,
        allMessages: true,
        messageCount: 0
    });
    res.json({ success: true, message: 'Conversation marked as read', markedCount: 0 });
});

app.get('/api/messages/:messageId/read-status', verifyToken, async (req, res) => {
    const { messageId } = req.params;
    const userId = req.user.userId;
    const entry = messageRelay.getMeta(messageId);
    if (!entry || !entry.message) {
        return res.status(404).json({ error: 'Message is no longer available on the relay' });
    }
    if (String(entry.message.senderId) !== String(userId)) {
        return res.status(403).json({ error: 'Not authorized' });
    }
    res.json({
        success: true,
        messageId,
        isRead: Boolean(entry.readAt),
        readBy: entry.readBy || null,
        readAt: entry.readAt || null,
        deliveredAt: null
    });
});

app.post('/api/messages/:messageId/reactions', verifyToken, async (req, res) => {
    const { messageId } = req.params;
    const { emoji } = req.body;
    const userId = req.user.userId;
    if (!emoji || typeof emoji !== 'string') {
        return res.status(400).json({ error: 'Emoji is required' });
    }
    const reactions = messageRelay.addReaction(messageId, emoji, userId, req.user.username);
    if (reactions === null) {
        return res.status(404).json({ error: 'Message is no longer available on the relay' });
    }
    if (reactions === false) {
        return res.status(400).json({ error: 'User already reacted with this emoji' });
    }

    const entry = messageRelay.getMeta(messageId);
    const payload = {
        messageId,
        userId,
        username: req.user.username,
        emoji,
        reactions: formatReactions(reactions)
    };
    try {
        const io = global.socketIoServer || global.io || global.socketIoWebSocketServer;
        if (io) io.emit('message:reaction:added', payload);
        const { broadcastToUsers } = require('../websocket/broadcast-utils.js');
        const recipients = entry?.message
            ? [entry.message.senderId, entry.message.recipientId].filter(id => id && String(id) !== String(userId))
            : [];
        broadcastToUsers(global.wsClients, recipients, 'message:reaction:added', payload);
    } catch (e) {
        console.warn('Broadcast reaction failed:', e.message);
    }
    res.json({ success: true, messageId, emoji, reactions: payload.reactions });
});

app.delete('/api/messages/:messageId', verifyToken, async (req, res) => {
    const rawId = decodeURIComponent(req.params.messageId || '');
    const userId = req.user.userId;
    const entry = messageRelay.getMeta(rawId);
    if (!entry || !entry.message) {
        return res.status(404).json({ error: 'Message is no longer available on the relay' });
    }
    if (String(entry.message.senderId) !== String(userId)) {
        return res.status(403).json({ error: 'You can only delete your own messages' });
    }
    const canonicalId = String(entry.message.messageId || entry.message.id || rawId);
    messageRelay.removeFromAll(canonicalId);

    const payload = { messageId: canonicalId, id: canonicalId, _id: canonicalId };
    const io = global.socketIoServer || global.io || global.socketIoWebSocketServer;
    if (io) {
        io.to(`user:${entry.message.senderId}`).emit('message:deleted', payload);
        io.to(`user:${entry.message.recipientId}`).emit('message:deleted', payload);
    }
    res.json({ success: true, messageId: canonicalId, id: canonicalId });
});

app.delete('/api/groups/:groupId/messages/:messageId', verifyToken, async (req, res) => {
    const { groupId } = req.params;
    const rawId = decodeURIComponent(req.params.messageId || '');
    const userId = req.user.userId;
    const group = await dbConnection.collection('groups').findOne({
        $or: [{ id: groupId }, { groupId: groupId }]
    });
    if (!group) return res.status(404).json({ error: 'Group not found' });

    const members = (group.members || []).map(m => typeof m === 'string' ? m : (m.userId || m.id || ''));
    if (!members.includes(userId) && group.createdBy !== userId && req.user.role !== 'ADMIN') {
        return res.status(403).json({ error: 'Not a member of this group' });
    }

    const entry = messageRelay.getMeta(rawId);
    if (!entry || !entry.message) {
        return res.status(404).json({ error: 'Message is no longer available on the relay' });
    }
    const canonicalId = String(entry.message.messageId || entry.message.id || rawId);
    messageRelay.removeFromAll(canonicalId);

    const payload = {
        groupId,
        messageId: canonicalId,
        id: canonicalId,
        _id: canonicalId,
        deletedBy: userId,
        timestamp: Date.now()
    };
    const io = global.socketIoServer || global.io || global.socketIoWebSocketServer;
    if (io) io.to(`group:${groupId}`).emit('groupMessage:deleted', payload);
    const { broadcastToUsers } = require('../websocket/broadcast-utils.js');
    broadcastToUsers(global.wsClients, members, 'groupMessage:deleted', payload);
    res.json({ success: true, messageId: canonicalId, id: canonicalId });
});

app.delete('/api/messages/:messageId/reactions/:emoji', verifyToken, async (req, res) => {
    const { messageId, emoji } = req.params;
    const decodedEmoji = decodeURIComponent(emoji);
    const userId = req.user.userId;
    const reactions = messageRelay.removeReaction(messageId, decodedEmoji, userId);
    if (reactions === null) {
        return res.status(404).json({ error: 'Message is no longer available on the relay' });
    }
    if (reactions === false) {
        return res.status(400).json({ error: 'User has not reacted with this emoji' });
    }
    const entry = messageRelay.getMeta(messageId);
    const payload = {
        messageId,
        userId,
        username: req.user.username,
        emoji: decodedEmoji,
        reactions: formatReactions(reactions)
    };
    try {
        const io = global.socketIoServer || global.io || global.socketIoWebSocketServer;
        if (io) io.emit('message:reaction:remove', payload);
        const { broadcastToUsers } = require('../websocket/broadcast-utils.js');
        const recipients = entry?.message
            ? [entry.message.senderId, entry.message.recipientId].filter(id => id && String(id) !== String(userId))
            : [];
        broadcastToUsers(global.wsClients, recipients, 'message:reaction:remove', payload);
    } catch (e) {
        console.warn('Broadcast reaction removal failed:', e.message);
    }
    res.json({ success: true, messageId, emoji: decodedEmoji, reactions: payload.reactions });
});

function assertRelayParticipant(messageId, userId) {
    const entry = messageRelay.getMeta(messageId);
    if (!entry || !entry.message) return null;
    const m = entry.message;
    if (String(m.senderId) !== String(userId) && String(m.recipientId) !== String(userId)) return null;
    return entry;
}

app.post('/api/messages/:messageId/pin', verifyToken, async (req, res) => {
    const { messageId } = req.params;
    const userId = req.user.userId;
    const entry = assertRelayParticipant(messageId, userId);
    if (!entry) {
        return res.status(404).json({ error: 'Message is no longer available on the relay' });
    }
    const io = global.socketIoServer || global.io || global.socketIoWebSocketServer;
    if (io) {
        io.to(`user:${entry.message.senderId}`).emit('message:pinned', { messageId, pinnedBy: userId });
        io.to(`user:${entry.message.recipientId}`).emit('message:pinned', { messageId, pinnedBy: userId });
    }
    res.json({ success: true, messageId, pinned: true });
});

app.delete('/api/messages/:messageId/pin', verifyToken, async (req, res) => {
    const { messageId } = req.params;
    const userId = req.user.userId;
    const entry = assertRelayParticipant(messageId, userId);
    if (!entry) {
        return res.status(404).json({ error: 'Message is no longer available on the relay' });
    }
    const io = global.socketIoServer || global.io || global.socketIoWebSocketServer;
    if (io) {
        io.to(`user:${entry.message.senderId}`).emit('message:unpinned', { messageId, unpinnedBy: userId });
        io.to(`user:${entry.message.recipientId}`).emit('message:unpinned', { messageId, unpinnedBy: userId });
    }
    res.json({ success: true, messageId, pinned: false });
});

app.post('/api/groups/:groupId/messages/:messageId/reactions', verifyToken, async (req, res) => {
    const { groupId, messageId } = req.params;
    const { emoji } = req.body;
    const userId = req.user.userId;
    if (!emoji || typeof emoji !== 'string') {
        return res.status(400).json({ error: 'Emoji is required and must be a string' });
    }
    const group = await dbConnection.collection('groups').findOne({
        $or: [{ id: groupId }, { groupId: groupId }]
    });
    if (!group) return res.status(404).json({ error: 'Group not found' });
    const members = (group.members || []).filter(m => m).map(m => typeof m === 'object' ? (m.userId || m.id) : m);
    if (!members.includes(userId)) return res.status(403).json({ error: 'Not a member of this group' });

    const reactions = messageRelay.addReaction(messageId, emoji, userId, req.user.username);
    if (reactions === null) {
        return res.status(404).json({ error: 'Message is no longer available on the relay' });
    }
    if (reactions === false) {
        return res.status(400).json({ error: 'User already reacted with this emoji' });
    }

    const payload = {
        groupId: group.id || groupId,
        messageId,
        userId,
        emoji,
        reactions: formatReactions(reactions)
    };
    try {
        const io = global.socketIoServer || global.io || global.socketIoWebSocketServer;
        if (io) {
            io.emit('group:message:reaction:added', payload);
            io.to(`group:${group.id || groupId}`).emit('group:message:reaction:added', payload);
        }
        const { broadcastToUsers } = require('../websocket/broadcast-utils.js');
        broadcastToUsers(global.wsClients, members, 'group:message:reaction:added', payload);
    } catch (e) {
        console.warn('Broadcast GROUP reaction failed:', e.message);
    }
    res.json({ success: true, groupId: group.id || groupId, messageId, emoji, reactions: payload.reactions });
});

app.delete('/api/groups/:groupId/messages/:messageId/reactions/:emoji', verifyToken, async (req, res) => {
    const { groupId, messageId, emoji } = req.params;
    const decodedEmoji = decodeURIComponent(emoji);
    const userId = req.user.userId;
    const group = await dbConnection.collection('groups').findOne({
        $or: [{ id: groupId }, { groupId: groupId }]
    });
    if (!group) return res.status(404).json({ error: 'Group not found' });
    const members = (group.members || []).filter(m => m).map(m => typeof m === 'object' ? (m.userId || m.id) : m);
    if (!members.includes(userId)) return res.status(403).json({ error: 'Not a member of this group' });

    const reactions = messageRelay.removeReaction(messageId, decodedEmoji, userId);
    if (reactions === null) {
        return res.status(404).json({ error: 'Message is no longer available on the relay' });
    }
    if (reactions === false) {
        return res.status(400).json({ error: 'User has not reacted with this emoji' });
    }
    const payload = {
        groupId: group.id || groupId,
        messageId,
        userId,
        emoji: decodedEmoji,
        reactions: formatReactions(reactions)
    };
    try {
        const io = global.socketIoServer || global.io || global.socketIoWebSocketServer;
        if (io) {
            io.emit('group:message:reaction:removed', payload);
            io.to(`group:${group.id || groupId}`).emit('group:message:reaction:removed', payload);
        }
        const { broadcastToUsers } = require('../websocket/broadcast-utils.js');
        broadcastToUsers(global.wsClients, members, 'group:message:reaction:removed', payload);
    } catch (e) {
        console.warn('Broadcast GROUP reaction removal failed:', e.message);
    }
    res.json({ success: true, groupId: group.id || groupId, messageId, emoji: decodedEmoji, reactions: payload.reactions });
});

app.post('/api/calls/initiate', verifyToken, async (req, res) => {
    const { recipientId, callType, offer } = req.body;
    const callerId = req.user.userId;

    try {
        if (!dbConnection || !dbConnection.isConnected) {
            console.error('[ CALL] Database not connected - cannot initiate call');
            return res.status(503).json({
                error: 'Database unavailable. Please try again in a moment.',
                status: 'db_unavailable'
            });
        }

        if (!recipientId || !callType) {
            return res.status(400).json({ error: 'recipientId and callType required' });
        }

        if (callType !== 'audio' && callType !== 'video') {
            return res.status(400).json({ error: 'callType must be "audio" or "video"' });
        }

        const recipientUser = await dbConnection.collection('users').findOne({ id: recipientId });
        if (!recipientUser) {
            return res.status(404).json({ error: 'Recipient user not found' });
        }

        if (recipientUser.profile?.blockedUsers?.includes(callerId)) {
            return res.status(403).json({ error: 'User has blocked you' });
        }
        const callPrivacy = normalizePrivacySettings(recipientUser.profile?.privacySettings).calls;
        const callFriendStatus = await checkFriendStatus(callerId, recipientId);
        if (!canViewPrivateField(callPrivacy, callerId, recipientId, callFriendStatus)) {
            return res.status(403).json({ error: 'User does not accept calls from you' });
        }

        const callId = uuidv4();
        const now = new Date();

        if (!callId || typeof callId !== 'string') {
            console.error('ERROR: callId generation failed', { callId });
            return res.status(500).json({ error: 'Failed to generate call ID' });
        }

        const callRecord = {
            id: callId,
            callId: callId,
            callerId: callerId,
            recipientId: recipientId,
            callType: callType,
            status: 'ringing',
            offer: offer,
            createdAt: now,
            expiresAt: new Date(Date.now() + 60000)
        };

        if (!callRecord.id || callRecord.id !== callId) {
            console.error('ERROR: callRecord.id mismatch or missing', {
                expected: callId,
                actual: callRecord.id,
                recordKeys: Object.keys(callRecord)
            });
            return res.status(500).json({ error: 'Failed to create valid call record' });
        }

        let callInsertResult;
        try {
            callInsertResult = await dbConnection.collection('calls').insertOne(callRecord);
        } catch (dbErr) {
            console.error('E11000 Error Details:', {
                error: dbErr.message,
                code: dbErr.code,
                recordId: callRecord.id,
                recordIds: callRecord.callId
            });
            if (dbErr.code === 11000) {
                return res.status(409).json({
                    error: 'Call already exists or failed to generate unique ID',
                    details: `Duplicate key error on field: ${Object.keys(dbErr.keyPattern || {})[0] || 'unknown'}`
                });
            }
            throw dbErr;
        }

        if (!callInsertResult.insertedId) {
            return res.status(500).json({
                error: 'Failed to create call record in database'
            });
        }

        let notificationSent = false;

        if (global.socketIoServer) {
            try {
                const caller = await dbConnection.collection('users').findOne({ id: callerId });
                const callerUsername = caller?.username || req.user.username || 'Unknown';
                const callerAvatar = caller?.profile?.profileImageUrl || caller?.profile?.profileImage || caller?.avatar || null;

                global.socketIoServer.to(`user:${recipientId}`).emit('incomingCall', {
                    callId: callId,
                    callerId: callerId,
                    callerUsername: callerUsername,
                    callerAvatar: callerAvatar,
                    callType: callType,
                    offer: offer,
                    timestamp: now.getTime()
                });
                notificationSent = true;
                console.log(`[OK] Call notification sent via Socket.IO to ${recipientId} with avatar`);
            } catch (socketErr) {
                console.warn(`[WARN] Socket.IO broadcast failed: ${socketErr.message}`);
            }
        }

        if (!notificationSent && global.wsClients && global.wsClients.get && typeof global.wsClients.get === 'function') {
            try {
                const recipientWs = global.wsClients.get(recipientId);
                if (recipientWs && recipientWs.send) {
                    recipientWs.send(JSON.stringify({
                        type: 'call.incoming',
                        data: {
                            callId: callId,
                            callerId: callerId,
                            callerUsername: callerUsername,
                            callType: callType,
                            offer: offer
                        }
                    }));
                    notificationSent = true;
                    console.log(`[OK] Call notification sent via WebSocket to ${recipientId}`);
                }
            } catch (wsErr) {
                console.warn(`[WARN] WebSocket notification failed: ${wsErr.message}`);
            }
        }

        if (firebaseInitialized && admin) {
            try {
                const recipientTokens = await dbConnection.collection('FCMTokens').find({ userId: recipientId }).toArray();

                if (recipientTokens && recipientTokens.length > 0) {
                    const tokensToSend = recipientTokens.map(t => t.fcmToken);

                    const callerUser = await dbConnection.collection('users').findOne({ id: callerId });
                    const callerAvatar = callerUser?.profile?.profileImageUrl || callerUser?.profileImageUrl || callerUser?.avatar || null;

                    console.log(`[ CALL FCM] Preparing to send to ${tokensToSend.length} FCM token(s) for recipient ${recipientId}`);

                    const fcmMessage = {
                        data: {
                            type: 'incomingCall',
                            callId: callId,
                            callerId: callerId,
                            caller_id: callerId,
                            callerName: callerUsername,
                            caller_name: callerUsername,
                            callerAvatar: callerAvatar || '',
                            caller_avatar: callerAvatar || '',
                            callType: callType,
                            call_type: callType,
                            offer: offer,
                            offerSdp: offer,
                            offer_sdp: offer,
                            timestamp: now.toISOString()
                        },
                        android: {
                            priority: 'high',
                            ttl: 60000,
                            direct_boot_ok: true
                        },
                        apns: {
                            headers: {
                                'apns-priority': '10',
                                'apns-push-type': 'alert'
                            },
                            payload: {
                                aps: {
                                    alert: {
                                        title: `${callerUsername} is calling...`,
                                        body: `Incoming ${callType} call`
                                    },
                                    sound: 'default',
                                    badge: 1,
                                    'content-available': 1
                                }
                            }
                        }
                    };

                    let successCount = 0;
                    let failureCount = 0;

                    for (const token of tokensToSend) {
                        try {
                            await admin.messaging().send({
                                ...fcmMessage,
                                token: token
                            });
                            successCount++;
                            console.log(`[ CALL FCM] Message sent successfully to token ${token.substring(0, 20)}...`);
                        } catch (tokenErr) {
                            failureCount++;
                            console.warn(`[ CALL FCM] Send failed: ${tokenErr.message}`);

                            if (tokenErr.code === 'messaging/invalid-argument' ||
                                tokenErr.code === 'messaging/registration-token-not-registered' ||
                                tokenErr.code === 'messaging/third-party-auth-error') {
                                try {
                                    await dbConnection.collection('FCMTokens').deleteOne({ fcmToken: token });
                                    console.log(`[ CALL FCM] Removed invalid token for ${recipientId}`);
                                } catch (delErr) {
                                    console.warn(`Failed to delete invalid token: ${delErr.message}`);
                                }
                            }
                        }
                    }

                    console.log(`[ CALL FCM] Delivery summary: ${successCount} sent, ${failureCount} failed out of ${tokensToSend.length} tokens`);
                } else {
                    console.log(`[[i] CALL FCM] No FCM tokens found for recipient ${recipientId} - will rely on WebSocket only`);
                }
            } catch (fcmErr) {
                console.warn(`[ CALL FCM] FCM notification error: ${fcmErr.message}`);
            }
        } else {
            console.warn(`[ CALL FCM] Firebase not initialized - will rely on WebSocket only`);
        }

        res.status(201).json({
            success: true,
            callId: callId,
            message: 'Call initiated',
            notificationStatus: notificationSent ? 'delivered' : 'queued',
            recipientStatus: isUserOnline(recipientUser) ? 'online' : 'offline'
        });
    } catch (err) {
        console.error('Initiate call error:', err);
        console.error('Call record that failed:', JSON.stringify({ callId: callId, callerId, recipientId, callType }, null, 2));
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/calls/pending/incoming', verifyToken, async (req, res) => {
    const userId = req.user.userId;

    try {
        const pendingCalls = await dbConnection.collection('calls')
            .find({
                recipientId: userId,
                status: 'ringing',
                expiresAt: { $gt: new Date() }
            })
            .sort({ createdAt: -1 })
            .toArray();

        const callsWithCallerInfo = await Promise.all(
            pendingCalls.map(async (call) => {
                const caller = await dbConnection.collection('users').findOne({ id: call.callerId });
                return {
                    callId: call.callId,
                    callerId: call.callerId,
                    callerUsername: caller?.username || 'Unknown',
                    callerName: caller?.name || caller?.username || 'Unknown User',
                    callerAvatar: caller?.profile?.profileImageUrl || null,
                    callType: call.callType,
                    offer: call.offer || call.offerSdp || call.offer_sdp || null,
                    createdAt: call.createdAt,
                    expiresAt: call.expiresAt
                };
            })
        );

        console.log(`[OK] Retrieved ${callsWithCallerInfo.length} pending calls for user ${userId}`);

        res.json({
            success: true,
            pendingCalls: callsWithCallerInfo,
            count: callsWithCallerInfo.length
        });
    } catch (err) {
        console.error('Get pending calls error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/calls/pending', verifyToken, async (req, res) => {
    try {
        const userId = req.user.userId;
        const pendingCalls = await dbConnection.collection('calls')
            .find({
                recipientId: userId,
                status: 'ringing',
                expiresAt: { $gt: new Date() }
            })
            .sort({ createdAt: -1 })
            .toArray();

        const callsWithCallerInfo = await Promise.all(
            pendingCalls.map(async (call) => {
                const caller = await dbConnection.collection('users').findOne({ id: call.callerId });
                return {
                    callId: call.callId,
                    callerId: call.callerId,
                    callerUsername: caller?.username || 'Unknown',
                    callerName: caller?.name || caller?.username || 'Unknown User',
                    callerAvatar: caller?.profile?.profileImageUrl || null,
                    callType: call.callType,
                    offer: call.offer || call.offerSdp || call.offer_sdp || null,
                    createdAt: call.createdAt,
                    expiresAt: call.expiresAt
                };
            })
        );

        console.log(`[OK] Retrieved ${callsWithCallerInfo.length} pending calls for user ${userId} via legacy alias`);
        res.json(callsWithCallerInfo);
    } catch (err) {
        console.error('Get pending calls alias error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/calls/:callId', verifyToken, async (req, res) => {
    const { callId } = req.params;
    const userId = req.user.userId;

    try {
        const callRecord = await dbConnection.collection('calls').findOne({ callId: callId });

        if (!callRecord) {
            return res.status(404).json({ error: 'Call not found' });
        }

        if (callRecord.recipientId !== userId && callRecord.callerId !== userId) {
            return res.status(403).json({ error: 'Unauthorized to view this call' });
        }

        res.json({
            callId: callRecord.callId,
            callerId: callRecord.callerId,
            recipientId: callRecord.recipientId,
            callType: callRecord.callType,
            status: callRecord.status,
            offer: callRecord.offer || callRecord.offerSdp || callRecord.offer_sdp || null,
            answer: callRecord.answer || null,
            createdAt: callRecord.createdAt,
            expiresAt: callRecord.expiresAt,
            callerName: callRecord.callerName || null,
            callerUsername: callRecord.callerUsername || null
        });
    } catch (err) {
        console.error('Get call details error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/calls/:callId/answer', verifyToken, async (req, res) => {
    const { callId } = req.params;
    const { answer } = req.body;
    const userId = req.user.userId;

    try {
        const callRecord = await dbConnection.collection('calls').findOne({ callId: callId });

        if (!callRecord) {
            return res.status(404).json({ error: 'Call not found' });
        }

        if (callRecord.recipientId !== userId) {
            return res.status(403).json({ error: 'Unauthorized to answer this call' });
        }

        await dbConnection.collection('calls').updateOne(
            { callId: callId },
            {
                $set: {
                    answer: answer,
                    status: 'answered',
                    answeredAt: new Date()
                }
            }
        );

        if (global.socketIoServer) {
            try {
                global.socketIoServer.to(`user:${callRecord.callerId}`).emit('callAnswered', {
                    callId: callId,
                    answeredBy: userId,
                    answer: answer,
                    answeredAt: new Date().getTime()
                });
                console.log(`[OK] Call answered notification sent via Socket.IO to ${callRecord.callerId}`);
            } catch (socketErr) {
                console.warn(`[WARN] Socket.IO broadcast failed: ${socketErr.message}`);
            }
        }

        res.json({ success: true, message: 'Call answered' });
    } catch (err) {
        console.error('Answer call error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/calls/:callId/reject', verifyToken, async (req, res) => {
    const { callId } = req.params;
    const { reason } = req.body;
    const userId = req.user.userId;

    try {
        const callRecord = await dbConnection.collection('calls').findOne({ callId: callId });

        if (!callRecord) {
            return res.status(404).json({ error: 'Call not found' });
        }

        if (callRecord.recipientId !== userId) {
            return res.status(403).json({ error: 'Unauthorized to reject this call' });
        }

        const now = new Date();
        await dbConnection.collection('calls').updateOne(
            { callId: callId },
            {
                $set: {
                    status: 'rejected',
                    rejectedAt: now,
                    rejectedBy: userId,
                    rejectionReason: reason || 'Rejected by recipient'
                }
            }
        );

        const missedCallRecord = {
            id: `missed_${callId}`,
            callId: callId,
            callerId: callRecord.callerId,
            recipientId: userId,
            callType: callRecord.callType,
            missedAt: now,
            isRead: false,
            duration: 0,
            callerUsername: (await dbConnection.collection('users').findOne({ id: callRecord.callerId }))?.username || 'Unknown'
        };

        try {
            await dbConnection.collection('missedCalls').insertOne(missedCallRecord);
            console.log(`[ MISSED CALL] Recorded missed call: ${callId} for user ${userId}`);
        } catch (missedErr) {
            if (missedErr.code !== 11000) {
                console.warn(`[ MISSED CALL] Failed to record missed call: ${missedErr.message}`);
            }
        }

        try {
            const recipientTokens = await dbConnection.collection('FCMTokens').find({ userId: userId }).toArray();
            if (recipientTokens && recipientTokens.length > 0) {
                const missedCallMessage = {
                    data: {
                        type: 'missedCall',
                        title: 'Missed Call',
                        body: `${missedCallRecord.callerUsername} called you`,
                        callId: callId,
                        callerId: callRecord.callerId,
                        callerName: missedCallRecord.callerUsername,
                        callerUsername: missedCallRecord.callerUsername,
                        callType: callRecord.callType,
                        timestamp: now.toISOString()
                    },
                    android: {
                        priority: 'high'
                    }
                };

                for (const tokenDoc of recipientTokens) {
                    try {
                        await admin.messaging().send({
                            ...missedCallMessage,
                            token: tokenDoc.fcmToken
                        });
                    } catch (e) {
                    }
                }
            }
        } catch (notifErr) {
            console.warn(`[ MISSED CALL NOTIF] Failed to send notification: ${notifErr.message}`);
        }

        if (global.socketIoServer) {
            try {
                global.socketIoServer.to(`user:${callRecord.callerId}`).emit('callRejected', {
                    callId: callId,
                    rejectedBy: userId,
                    reason: reason || 'Rejected by recipient',
                    rejectedAt: now.getTime()
                });
                console.log(`[OK] Call rejected notification sent via Socket.IO to ${callRecord.callerId}`);
            } catch (socketErr) {
                console.warn(`[WARN] Socket.IO broadcast failed: ${socketErr.message}`);
            }
        }

        res.json({ success: true, message: 'Call rejected', missedCallRecorded: true });
    } catch (err) {
        console.error('Reject call error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/calls/:callId/metrics', verifyToken, async (req, res) => {
    const { callId } = req.params;
    const { packetLoss, latency, jitter } = req.body;
    const userId = req.user.userId;
    try {
        const callRecord = await dbConnection.collection('calls').findOne({ callId: callId });
        if (!callRecord) {
            return res.status(404).json({ error: 'Call not found' });
        }
        await dbConnection.collection('calls').updateOne(
            { callId: callId },
            { $set: { metrics: { packetLoss, latency, jitter }, metricsReportedBy: userId, metricsUpdatedAt: new Date() } }
        );
        res.json({ success: true });
    } catch (err) {
        console.error('Save call metrics error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/calls/:callId/missed', verifyToken, async (req, res) => {
    const { callId } = req.params;
    const userId = req.user.userId;
    try {
        const callRecord = await dbConnection.collection('calls').findOne({ callId: callId });
        if (!callRecord) {
            return res.status(404).json({ error: 'Call not found' });
        }
        const now = new Date();
        await dbConnection.collection('calls').updateOne(
            { callId: callId },
            { $set: { status: 'missed', missedAt: now } }
        );
        const missedCallRecord = {
            id: `missed_${callId}`,
            callId: callId,
            callerId: callRecord.callerId,
            recipientId: userId,
            callType: callRecord.callType,
            missedAt: now,
            isRead: false,
            duration: 0,
            callerUsername: (await dbConnection.collection('users').findOne({ id: callRecord.callerId }))?.username || 'Unknown'
        };
        try {
            await dbConnection.collection('missedCalls').insertOne(missedCallRecord);
        } catch (missedErr) {
            if (missedErr.code !== 11000) {
                console.warn(`[ MISSED CALL] Failed to record missed call: ${missedErr.message}`);
            }
        }
        res.json({ success: true, message: 'Call marked as missed' });
    } catch (err) {
        console.error('Mark call missed error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/calls/missed', verifyToken, async (req, res) => {
    const userId = req.user.userId;
    const { limit = 50, unreadOnly = false } = req.query;

    try {
        if (!dbConnection || !dbConnection.isConnected) {
            return res.status(503).json({
                error: 'Database unavailable',
                status: 'db_unavailable'
            });
        }

        const query = { recipientId: userId };
        if (unreadOnly === 'true') {
            query.isRead = false;
        }

        const missedCalls = await dbConnection.collection('missedCalls')
            .find(query)
            .sort({ missedAt: -1 })
            .limit(parseInt(limit) || 50)
            .toArray();

        const enrichedCalls = await Promise.all(
            missedCalls.map(async (call) => {
                const caller = await dbConnection.collection('users').findOne({ id: call.callerId });
                return {
                    ...call,
                    callerUsername: caller?.username || 'Unknown',
                    callerAvatar: caller?.profile?.profileImageUrl || caller?.avatar || null
                };
            })
        );

        res.json({
            success: true,
            missedCalls: enrichedCalls,
            count: enrichedCalls.length,
            unreadCount: missedCalls.filter(c => !c.isRead).length
        });
    } catch (err) {
        console.error('Get missed calls error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/calls/missed/:callId/read', verifyToken, async (req, res) => {
    const { callId } = req.params;
    const userId = req.user.userId;

    try {
        const result = await dbConnection.collection('missedCalls').updateOne(
            { callId: callId, recipientId: userId },
            { $set: { isRead: true, readAt: new Date() } }
        );

        if (result.matchedCount === 0) {
            return res.status(404).json({ error: 'Missed call not found' });
        }

        res.json({ success: true, message: 'Marked as read' });
    } catch (err) {
        console.error('Mark missed call read error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/calls/:callId/end', verifyToken, async (req, res) => {
    const { callId } = req.params;
    const userId = req.user.userId;

    try {
        const callRecord = await dbConnection.collection('calls').findOne({ callId: callId });

        if (!callRecord) {
            return res.status(404).json({ error: 'Call not found' });
        }

        const otherId = userId === callRecord.callerId ? callRecord.recipientId : callRecord.callerId;
        const endTime = new Date();
        const duration = Math.floor((endTime - callRecord.createdAt) / 1000);

        let actualDuration = 0;
        if (callRecord.status === 'answered' && callRecord.answeredAt) {
            actualDuration = Math.floor((endTime - new Date(callRecord.answeredAt)) / 1000);
        }

        await dbConnection.collection('calls').updateOne(
            { callId: callId },
            {
                $set: {
                    status: 'ended',
                    endedAt: endTime,
                    endedBy: userId,
                    duration: actualDuration,
                    totalDuration: duration
                }
            }
        );

        const historyRecord = {
            id: `history_${callId}`,
            callId: callId,
            callerId: callRecord.callerId,
            recipientId: callRecord.recipientId,
            callType: callRecord.callType,
            duration: actualDuration,
            status: callRecord.status === 'answered' ? 'completed' : (callRecord.status || 'completed'),
            startedAt: callRecord.createdAt,
            answeredAt: callRecord.answeredAt || null,
            endedAt: endTime,
            endedBy: userId
        };

        try {
            await dbConnection.collection('callHistory').insertOne(historyRecord);
            console.log(`[ CALL HISTORY] Recorded call history for ${callId}`);
        } catch (histErr) {
            if (histErr.code !== 11000) {
                console.warn(`[ CALL HISTORY] Failed to record: ${histErr.message}`);
            }
        }

        if (global.socketIoServer) {
            try {
                global.socketIoServer.to(`user:${otherId}`).emit('callEnded', {
                    callId: callId,
                    endedBy: userId,
                    duration: actualDuration,
                    endedAt: endTime.getTime()
                });
                console.log(`[OK] Call ended notification sent via Socket.IO to ${otherId}`);
            } catch (socketErr) {
                console.warn(`[WARN] Socket.IO broadcast failed: ${socketErr.message}`);
            }
        }

        res.json({ success: true, message: 'Call ended', duration: actualDuration });
    } catch (err) {
        console.error('End call error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/:groupId/calls/initiate', verifyToken, async (req, res) => {
    const { groupId } = req.params;
    const { callType } = req.body;
    const callerId = req.user.userId;

    try {
        if (!dbConnection || !dbConnection.isConnected) {
            return res.status(503).json({ error: 'Database unavailable. Please try again in a moment.', status: 'db_unavailable' });
        }

        if (!groupId || !callType || (callType !== 'audio' && callType !== 'video')) {
            return res.status(400).json({ error: 'groupId and callType (audio|video) required' });
        }

        const group = await dbConnection.collection('groups').findOne({ id: groupId });
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const isMember = Array.isArray(group.members) && group.members.some(m => m && (typeof m === 'object' ? (m.userId || m.id) : m) === callerId);
        if (!isMember) {
            return res.status(403).json({ error: 'Not a member of this group' });
        }

        const memberIds = (group.members || [])
            .filter(m => m != null)
            .map(m => (typeof m === 'object' ? (m.userId || m.id) : m))
            .filter(Boolean);

        const callId = uuidv4();
        const now = new Date();

        const callRecord = {
            id: callId,
            callId: callId,
            groupId: groupId,
            groupName: group.name || 'Group',
            callerId: callerId,
            callType: callType,
            status: 'ringing',
            participants: [{ userId: callerId, joinedAt: now }],
            createdAt: now,
            expiresAt: new Date(Date.now() + 60000)
        };

        const insertResult = await dbConnection.collection('groupCalls').insertOne(callRecord);
        if (!insertResult.insertedId) {
            return res.status(500).json({ error: 'Failed to create group call record' });
        }

        let notificationSent = false;

        if (global.socketIoServer) {
            try {
                const caller = await dbConnection.collection('users').findOne({ id: callerId });
                const callerAvatar = caller?.profile?.profileImageUrl || caller?.profile?.profileImage || caller?.avatar || null;
                for (const mid of memberIds) {
                    if (mid === callerId) continue;
                    global.socketIoServer.to(`user:${mid}`).emit('incomingGroupCall', {
                        callId: callId,
                        groupId: groupId,
                        groupName: callRecord.groupName,
                        callerId: callerId,
                        callerUsername: req.user.username,
                        callerAvatar: callerAvatar,
                        callType: callType,
                        timestamp: now.getTime()
                    });
                }
                notificationSent = true;
                console.log(`[OK] Group call notification sent via Socket.IO to ${memberIds.length - 1} members`);
            } catch (socketErr) {
                console.warn(`[WARN] Socket.IO group call broadcast failed: ${socketErr.message}`);
            }
        }

        if (!notificationSent && global.wsClients && global.wsClients.get && memberIds.length > 0) {
            try {
                for (const mid of memberIds) {
                    if (mid === callerId) continue;
                    const recipientWs = global.wsClients.get(mid);
                    if (recipientWs && recipientWs.send) {
                        recipientWs.send(JSON.stringify({
                            type: 'groupCall.incoming',
                            data: {
                                callId: callId,
                                groupId: groupId,
                                groupName: callRecord.groupName,
                                callerId: callerId,
                                callerUsername: req.user.username,
                                callType: callType
                            }
                        }));
                    }
                }
                notificationSent = true;
                console.log(`[OK] Group call notification sent via WebSocket`);
            } catch (wsErr) {
                console.warn(`[WARN] WebSocket group call notification failed: ${wsErr.message}`);
            }
        }

        res.status(201).json({
            success: true,
            message: 'Group call initiated',
            call: {
                callId: callId,
                groupId: groupId,
                groupName: callRecord.groupName,
                callerId: callerId,
                callType: callType,
                status: callRecord.status,
                participants: callRecord.participants,
                expiresAt: callRecord.expiresAt
            }
        });
    } catch (err) {
        console.error('Group call initiate error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/groups/calls/:callId', verifyToken, async (req, res) => {
    const { callId } = req.params;
    const userId = req.user.userId;

    try {
        const callRecord = await dbConnection.collection('groupCalls').findOne({ callId: callId });
        if (!callRecord) {
            return res.status(404).json({ error: 'Group call not found' });
        }

        const group = await dbConnection.collection('groups').findOne({ id: callRecord.groupId });
        const memberIds = (group?.members || [])
            .filter(m => m != null)
            .map(m => (typeof m === 'object' ? (m.userId || m.id) : m))
            .filter(Boolean);
        if (!memberIds.includes(userId)) {
            return res.status(403).json({ error: 'Not a member of this group' });
        }

        res.json({
            success: true,
            call: {
                callId: callRecord.callId,
                groupId: callRecord.groupId,
                groupName: callRecord.groupName,
                callerId: callRecord.callerId,
                callType: callRecord.callType,
                status: callRecord.status,
                participants: callRecord.participants,
                createdAt: callRecord.createdAt,
                expiresAt: callRecord.expiresAt
            }
        });
    } catch (err) {
        console.error('Get group call error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/calls/:callId/join', verifyToken, async (req, res) => {
    const { callId } = req.params;
    const userId = req.user.userId;

    try {
        const callRecord = await dbConnection.collection('groupCalls').findOne({ callId: callId });
        if (!callRecord) {
            return res.status(404).json({ error: 'Group call not found' });
        }
        if (callRecord.status === 'ended') {
            return res.status(410).json({ error: 'Group call has ended' });
        }

        const group = await dbConnection.collection('groups').findOne({ id: callRecord.groupId });
        const memberIds = (group?.members || [])
            .filter(m => m != null)
            .map(m => (typeof m === 'object' ? (m.userId || m.id) : m))
            .filter(Boolean);
        if (!memberIds.includes(userId)) {
            return res.status(403).json({ error: 'Not a member of this group' });
        }

        const alreadyJoined = (callRecord.participants || []).some(p => p.userId === userId);
        if (!alreadyJoined) {
            await dbConnection.collection('groupCalls').updateOne(
                { callId: callId },
                {
                    $set: { status: 'active' },
                    $push: { participants: { userId: userId, joinedAt: new Date() } }
                }
            );
        }

        const fresh = await dbConnection.collection('groupCalls').findOne({ callId: callId });

        if (global.socketIoServer) {
            try {
                const member = await dbConnection.collection('users').findOne({ id: userId });
                const username = member?.username || req.user.username;
                global.socketIoServer.to(`user:${callRecord.callerId}`).emit('groupCallJoined', {
                    callId: callId,
                    userId: userId,
                    username: username,
                    participants: fresh?.participants || []
                });
            } catch (socketErr) {
                console.warn(`[WARN] Socket.IO group call join notify failed: ${socketErr.message}`);
            }
        }

        res.json({
            success: true,
            message: 'Joined group call',
            call: {
                callId: callRecord.callId,
                groupId: callRecord.groupId,
                groupName: callRecord.groupName,
                callerId: callRecord.callerId,
                callType: callRecord.callType,
                status: fresh?.status || callRecord.status,
                participants: fresh?.participants || callRecord.participants,
                expiresAt: callRecord.expiresAt
            }
        });
    } catch (err) {
        console.error('Join group call error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/calls/:callId/leave', verifyToken, async (req, res) => {
    const { callId } = req.params;
    const userId = req.user.userId;

    try {
        const callRecord = await dbConnection.collection('groupCalls').findOne({ callId: callId });
        if (!callRecord) {
            return res.status(404).json({ error: 'Group call not found' });
        }

        await dbConnection.collection('groupCalls').updateOne(
            { callId: callId },
            { $pull: { participants: { userId: userId } } }
        );

        const fresh = await dbConnection.collection('groupCalls').findOne({ callId: callId });

        if (global.socketIoServer) {
            try {
                global.socketIoServer.to(`user:${callRecord.callerId}`).emit('groupCallLeft', {
                    callId: callId,
                    userId: userId,
                    participants: fresh?.participants || []
                });
            } catch (socketErr) {
                console.warn(`[WARN] Socket.IO group call leave notify failed: ${socketErr.message}`);
            }
        }

        if (!fresh || !fresh.participants || fresh.participants.length === 0) {
            await dbConnection.collection('groupCalls').updateOne(
                { callId: callId },
                { $set: { status: 'ended', endedAt: new Date() } }
            );
        }

        res.json({ success: true, message: 'Left group call' });
    } catch (err) {
        console.error('Leave group call error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/calls/history', verifyToken, async (req, res) => {
    const userId = req.user.userId;
    const { limit = 100, offset = 0 } = req.query;

    try {
        if (!dbConnection || !dbConnection.isConnected) {
            return res.status(503).json({
                error: 'Database unavailable',
                status: 'db_unavailable'
            });
        }

        const callHistory = await dbConnection.collection('callHistory')
            .find({
                $or: [
                    { callerId: userId },
                    { recipientId: userId }
                ]
            })
            .sort({ endedAt: -1 })
            .skip(parseInt(offset) || 0)
            .limit(parseInt(limit) || 100)
            .toArray();

        const enrichedHistory = await Promise.all(
            callHistory.map(async (call) => {
                const otherUserId = call.callerId === userId ? call.recipientId : call.callerId;
                const otherUser = await dbConnection.collection('users').findOne({ id: otherUserId });

                return {
                    ...call,
                    otherUserId: otherUserId,
                    otherUsername: otherUser?.username || 'Unknown',
                    otherUserAvatar: otherUser?.profile?.profileImageUrl || otherUser?.avatar || null,
                    isMissed: call.status === 'missed' || (!call.answeredAt && call.status !== 'answered'),
                    isOutgoing: call.callerId === userId,
                    isIncoming: call.recipientId === userId
                };
            })
        );

        res.json({
            success: true,
            callHistory: enrichedHistory,
            count: enrichedHistory.length
        });
    } catch (err) {
        console.error('Get call history error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/calls/:callId/ice-candidate', verifyToken, async (req, res) => {
    const { callId } = req.params;
    const { to, candidate } = req.body;
    const from = req.user.userId;

    try {
        if (global.socketIoServer) {
            try {
                global.socketIoServer.to(`user:${to}`).emit('iceCandidate', {
                    callId: callId,
                    from: from,
                    candidate: candidate,
                    timestamp: new Date().getTime()
                });
                console.log(`[OK] ICE candidate sent via Socket.IO from ${from} to ${to}`);
            } catch (socketErr) {
                console.warn(`[WARN] Socket.IO broadcast failed: ${socketErr.message}`);
            }
        }

        res.json({ success: true, message: 'ICE candidate sent' });
    } catch (err) {
        console.error('Send ICE candidate error:', err);
        res.status(500).json({ error: err.message });
    }
});


app.post('/api/messages/voice', upload.single('voiceFile'), verifyToken, async (req, res) => {
    const { recipientId, duration } = req.body;
    const senderId = req.user.userId;

    try {
        if (!req.file) return res.status(400).json({ error: 'No voice file uploaded' });
        if (!recipientId) return res.status(400).json({ error: 'recipientId required' });
        if (!(await requireFriendsForChat(res, senderId, recipientId))) {
            if (fs.existsSync(req.file.path)) fs.unlinkSync(req.file.path);
            return;
        }

        const fileBuffer = fs.readFileSync(req.file.path);
        const base64Audio = fileBuffer.toString('base64');
        if (fs.existsSync(req.file.path)) fs.unlinkSync(req.file.path);

        const messageId = uuidv4();
        const voiceMessage = {
            id: messageId,
            messageId,
            senderId,
            recipientId,
            type: 'voice',
            content: `[Voice: ${messageId}|${parseInt(duration) || 0}s]`,
            audioBase64: base64Audio,
            duration: parseInt(duration) || 0,
            status: 'delivered',
            timestamp: Date.now()
        };
        const relayKey = messageRelay.keyForUser(recipientId);
        messageRelay.enqueue(relayKey, voiceMessage);

        const { broadcastToUser } = require('../websocket/broadcast-utils.js');
        broadcastToUser(global.wsClients, recipientId, 'newMessage', voiceMessage);
        if (messageRelay.isUserConnected(recipientId)) messageRelay.remove(relayKey, messageId);

        res.status(201).json({ success: true, messageId, message: 'Voice message sent' });
    } catch (err) {
        console.error('Upload voice message error:', err);
        if (req.file && fs.existsSync(req.file.path)) fs.unlinkSync(req.file.path);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/messages/:messageId/voice', verifyToken, async (req, res) => {
    const entry = messageRelay.getMeta(req.params.messageId);
    const base64Audio = entry?.message?.audioBase64 || entry?.message?.content?.base64Audio;
    if (!base64Audio) {
        return res.status(410).json({ error: 'Voice messages are device-owned and are no longer on the server' });
    }
    const audioBuffer = Buffer.from(base64Audio, 'base64');
    res.setHeader('Content-Type', 'audio/mp4');
    res.setHeader('Content-Length', audioBuffer.length);
    res.send(audioBuffer);
});

app.get('/api/chat/:recipientId/all-messages', verifyToken, async (req, res) => {
    const { recipientId } = req.params;
    const userId = req.user.userId;
    const limit = parseInt(req.query.limit) || 100;
    const skip = parseInt(req.query.skip) || 0;

    try {
        const friendsOnly = await checkFriendStatus(userId, recipientId) === 'friends';
        const messages = messageRelay.take(
            messageRelay.keyForUser(userId),
            m => String(m.senderId) === String(recipientId) && (
                friendsOnly ||
                String(m.senderRole || '').toUpperCase() === 'ADMIN' ||
                m.isAdminAnnouncement === true
            ),
            limit
        ).slice(skip);
        res.json({
            success: true,
            total: messages.length,
            messages: messages.map(msg => ({
                messageId: msg.id,
                senderId: msg.senderId,
                recipientId: msg.recipientId,
                content: msg.content,
                status: msg.status || 'sent',
                isRead: msg.isRead || false,
                deliveredAt: null,
                readAt: null,
                stickerId: msg.stickerId || null,
                packId: msg.packId || null,
                stickerEmoji: msg.stickerEmoji || null,
                timestamp: msg.timestamp || Date.now()
            }))
        });
    } catch (err) {
        console.error('Get all messages error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.use((err, req, res, next) => {
    if (err.message === 'CORS policy: Origin not allowed') {
        return res.status(403).json({
            error: 'CORS policy: Origin not allowed',
            errorType: 'CorsError'
        });
    }

    if (err.name === 'MulterError') {
        console.error('[MULTER ERROR]', {
            code: err.code,
            message: err.message,
            field: err.field,
            url: req.path
        });

        if (err.code === 'FILE_TOO_LARGE') {
            return res.status(413).json({
                error: 'File is too large',
                maxSize: '100MB'
            });
        } else if (err.code === 'LIMIT_FILE_COUNT') {
            return res.status(413).json({
                error: 'Too many files',
                maxFiles: 5
            });
        } else {
            return res.status(400).json({
                error: `Upload error: ${err.message}`,
                code: err.code
            });
        }
    }

    console.error('[ERROR]', {
        message: err.message,
        name: err.name,
        code: err.code,
        status: err.status,
        url: req.path
    });

    res.status(err.status || 500).json({
        error: err.message || 'Internal server error',
        errorType: err.name
    });
});

const GIPHY_API_KEY = process.env.GIPHY_API_KEY || '';

const FALLBACK_GIFS = [
    { id: '3o7TKsQ8nTx5LqIqIM', title: 'Celebration Dance', keywords: ['celebration', 'dance', 'party', 'happy', 'excited', 'congrats'], w: 480, h: 270 },
    { id: '26BRuo6sLetdttPAQ', title: 'Dancing', keywords: ['dance', 'party', 'fun', 'groove', 'move'], w: 480, h: 344 },
    { id: 'l0HlBO7eyXzSZq1uU', title: 'Dancing Cat', keywords: ['cat', 'dance', 'funny', 'animal', 'party'], w: 480, h: 270 },
    { id: 'xT0xeuOy2Fcl9vGsI', title: 'Dancing Kid', keywords: ['dance', 'happy', 'excited', 'fun', 'celebrate'], w: 480, h: 270 },
    { id: 'l0MYt5jPR6QX5pnqM', title: 'Thumbs Up', keywords: ['thumbs', 'up', 'like', 'agree', 'ok', 'good', 'approve', 'yes'], w: 480, h: 344 },
    { id: 'l0He3iDtVQE2XvL84', title: 'LOL', keywords: ['lol', 'laugh', 'funny', 'haha', 'hilarious', 'lmao'], w: 480, h: 270 },
    { id: 'l0MYPL0vnLbYPKuTu', title: 'Eye Roll', keywords: ['eyeroll', 'roll', 'eyes', 'sarcastic', 'whatever', 'annoyed'], w: 480, h: 344 },
    { id: '3o6Zt481J7q6nV4cQM', title: 'Excited', keywords: ['excited', 'happy', 'yes', 'awesome', 'amazing'], w: 480, h: 344 },
    { id: 'xT0BKBjvCFV6oA8Hsc', title: 'Happy Dance', keywords: ['happy', 'dance', 'celebrate', 'joy', 'excited'], w: 480, h: 270 },
    { id: '3o7bu3XilJ3gAUBJM8', title: 'Applause', keywords: ['applause', 'clap', 'bravo', 'well done', 'good job', 'great', 'proud'], w: 480, h: 270 },
    { id: '26tPk0I79JwfoVqXq', title: 'Happy Tears', keywords: ['happy', 'cry', 'tears', 'joy', 'touching', 'emotional', 'sweet'], w: 480, h: 270 },
    { id: 'l0Hl7GhwS1WBN4rAk', title: 'Good Morning', keywords: ['good morning', 'morning', 'wake', 'hello', 'hi'], w: 480, h: 344 },
    { id: 'l0MYt5jPR6QX5pnqM', title: 'Good Job', keywords: ['good job', 'well done', 'great', 'awesome', 'proud', 'congrats'], w: 480, h: 344 },
    { id: 'xT0xeuOy2Fcl9vGsI', title: 'Let\'s Go', keywords: ['lets go', 'lets', 'go', 'party', 'excited', 'ready'], w: 480, h: 270 },
    { id: '3o6Zt481J7q6nV4cQM', title: 'OMG', keywords: ['omg', 'shock', 'surprised', 'wow', 'no way', 'unbelievable'], w: 480, h: 344 },
    { id: 'l0He3iDtVQE2XvL84', title: 'Haha Funny', keywords: ['haha', 'funny', 'lol', 'laugh', 'hilarious', 'joke'], w: 480, h: 270 },
    { id: '26BRuo6sLetdttPAQ', title: 'Party Time', keywords: ['party', 'dance', 'celebrate', 'fun', 'club'], w: 480, h: 344 },
    { id: 'l0HlBO7eyXzSZq1uU', title: 'Cat Dancing', keywords: ['cat', 'kitty', 'dance', 'cute', 'animal', 'pet'], w: 480, h: 270 },
    { id: 'xT0BKBjvCFV6oA8Hsc', title: 'So Happy', keywords: ['happy', 'joy', 'excited', 'glad', 'cheerful'], w: 480, h: 270 },
    { id: 'l0MYPL0vnLbYPKuTu', title: 'Not Impressed', keywords: ['not', 'impressed', 'unimpressed', 'meh', 'whatever', 'bored'], w: 480, h: 344 },
    { id: '3o7bu3XilJ3gAUBJM8', title: 'Standing Ovation', keywords: ['standing', 'ovation', 'applause', 'clap', 'bravo', 'encore'], w: 480, h: 270 },
    { id: '3o7TKsQ8nTx5LqIqIM', title: 'Birthday', keywords: ['birthday', 'celebrate', 'party', 'cake', 'happy birthday'], w: 480, h: 270 },
    { id: '26tPk0I79JwfoVqXq', title: 'Touched', keywords: ['touched', 'emotional', 'heartfelt', 'sweet', 'cry'], w: 480, h: 270 },
    { id: 'l0Hl7GhwS1WBN4rAk', title: 'Hello There', keywords: ['hello', 'hi', 'hey', 'greet', 'wave'], w: 480, h: 344 },
    { id: 'xT0xeuOy2Fcl9vGsI', title: 'Weekend', keywords: ['weekend', 'friday', 'party', 'celebrate', 'fun'], w: 480, h: 270 },
    { id: 'l0He3iDtVQE2XvL84', title: 'Rolling on Floor', keywords: ['rofl', 'laugh', 'funny', 'floor', 'hilarious'], w: 480, h: 270 },
    { id: '3o6Zt481J7q6nV4cQM', title: 'Shocked', keywords: ['shock', 'surprise', 'wow', 'omg', 'gasp', 'stunned'], w: 480, h: 344 },
    { id: 'l0MYt5jPR6QX5pnqM', title: 'Perfect', keywords: ['perfect', 'excellent', 'great', 'awesome', 'nice', 'good'], w: 480, h: 344 },
    { id: '26BRuo6sLetdttPAQ', title: 'Grooving', keywords: ['groove', 'dance', 'music', 'beat', 'rhythm'], w: 480, h: 344 },
    { id: 'l0HlBO7eyXzSZq1uU', title: 'Cute Cat', keywords: ['cat', 'cute', 'adorable', 'kitty', 'meow', 'animal'], w: 480, h: 270 },
    { id: 'xT0BKBjvCFV6oA8Hsc', title: 'Yes!', keywords: ['yes', 'yeah', 'awesome', 'success', 'win', 'victory'], w: 480, h: 270 },
    { id: 'l0MYPL0vnLbYPKuTu', title: 'Bored', keywords: ['bored', 'tired', 'sleepy', 'whatever', 'meh'], w: 480, h: 344 },
    { id: '3o7bu3XilJ3gAUBJM8', title: 'Great Job Everyone', keywords: ['great', 'job', 'team', 'everyone', 'well done', 'congrats'], w: 480, h: 270 },
    { id: '3o7TKsQ8nTx5LqIqIM', title: 'Happy Birthday', keywords: ['happy', 'birthday', 'celebrate', 'cake', 'party'], w: 480, h: 270 },
    { id: '26tPk0I79JwfoVqXq', title: 'Feeling Loved', keywords: ['love', 'loved', 'grateful', 'thankful', 'heart', 'blessed'], w: 480, h: 270 },
    { id: 'l0Hl7GhwS1WBN4rAk', title: 'Waving Hello', keywords: ['wave', 'hello', 'hi', 'greeting', 'hey'], w: 480, h: 344 },
    { id: 'xT0xeuOy2Fcl9vGsI', title: 'So Excited', keywords: ['excited', 'eager', 'can\'t wait', 'ready', 'party'], w: 480, h: 270 },
    { id: 'l0He3iDtVQE2XvL84', title: 'That\'s Funny', keywords: ['funny', 'joke', 'laugh', 'hilarious', 'humor', 'comedy'], w: 480, h: 270 },
    { id: '3o6Zt481J7q6nV4cQM', title: 'Mind Blown', keywords: ['mind', 'blown', 'amazing', 'unbelievable', 'wow', 'shocked'], w: 480, h: 344 },
    { id: 'l0MYt5jPR6QX5pnqM', title: 'Nice', keywords: ['nice', 'cool', 'awesome', 'sweet', 'good', 'great'], w: 480, h: 344 },
    { id: '26BRuo6sLetdttPAQ', title: 'Friday Dance', keywords: ['friday', 'dance', 'weekend', 'party', 'tgif'], w: 480, h: 344 },
    { id: 'l0HlBO7eyXzSZq1uU', title: 'Dancing Dog', keywords: ['dog', 'dance', 'cute', 'pet', 'animal', 'funny'], w: 480, h: 270 },
    { id: 'xT0BKBjvCFV6oA8Hsc', title: 'Good News', keywords: ['good', 'news', 'great', 'awesome', 'wonderful', 'excited'], w: 480, h: 270 },
    { id: 'l0MYPL0vnLbYPKuTu', title: 'Sigh', keywords: ['sigh', 'frustrated', 'annoyed', 'tired', 'whatever'], w: 480, h: 344 },
    { id: '3o7bu3XilJ3gAUBJM8', title: 'Congratulations', keywords: ['congratulations', 'congrats', 'well done', 'proud', 'great', 'achievement'], w: 480, h: 270 },
    { id: '3o7TKsQ8nTx5LqIqIM', title: 'Woohoo', keywords: ['woohoo', 'yay', 'celebrate', 'party', 'happy', 'excited'], w: 480, h: 270 },
    { id: '26tPk0I79JwfoVqXq', title: 'Touched My Heart', keywords: ['heart', 'love', 'touched', 'emotional', 'sweet', 'caring'], w: 480, h: 270 },
    { id: 'l0Hl7GhwS1WBN4rAk', title: 'Good Night', keywords: ['good night', 'night', 'sleep', 'bed', '晚安'], w: 480, h: 344 }
];

function giphyCdnUrl(id) {
    return `https://i.giphy.com/${id}.gif`;
}

function buildGiphyResponse(gifs) {
    return gifs.map(g => ({
        id: g.id,
        title: g.title,
        images: {
            original: { url: giphyCdnUrl(g.id), width: String(g.w), height: String(g.h) },
            fixed_height: { url: giphyCdnUrl(g.id), width: String(Math.round(g.w * 200 / g.h)), height: '200' },
            fixed_height_small: { url: giphyCdnUrl(g.id), width: String(Math.round(g.w * 100 / g.h)), height: '100' }
        }
    }));
}

function proxyGiphyRequest(giphyPath, searchTerm, limit, res) {
    if (!GIPHY_API_KEY) {
        console.log('[GIPHY] No API key configured, using fallback GIF library');
        return serveFallback(searchTerm, limit, res);
    }
    const https = require('https');
    const giphyUrl = `https://api.giphy.com${giphyPath}&api_key=${GIPHY_API_KEY}`;

    const req = https.get(giphyUrl, { timeout: 10000 }, (upstream) => {
        let body = '';
        upstream.on('data', (chunk) => { body += chunk; });
        upstream.on('end', () => {
            try {
                const data = JSON.parse(body);
                if (data.meta && (data.meta.status === 401 || data.meta.status === 403)) {
                    console.warn('[GIPHY] API key rejected (' + data.meta.status + ' ' + data.meta.msg + '), using fallback');
                    return serveFallback(searchTerm, limit, res);
                }
                res.json(data);
            } catch (e) {
                console.error('[GIPHY] Failed to parse upstream response:', e.message);
                serveFallback(searchTerm, limit, res);
            }
        });
    });

    req.on('error', (err) => {
        console.error('[GIPHY] Upstream request failed:', err.message);
        serveFallback(searchTerm, limit, res);
    });

    req.on('timeout', () => {
        req.destroy();
        console.warn('[GIPHY] Upstream request timed out, using fallback');
        serveFallback(searchTerm, limit, res);
    });
}

function serveFallback(searchTerm, limit, res) {
    let results = FALLBACK_GIFS;
    if (searchTerm) {
        const q = searchTerm.toLowerCase();
        results = FALLBACK_GIFS.filter(g =>
            g.title.toLowerCase().includes(q) ||
            g.keywords.some(k => k.toLowerCase().includes(q))
        );
    }
    const deduplicated = [];
    const seen = new Set();
    for (const g of results) {
        if (!seen.has(g.id)) {
            seen.add(g.id);
            deduplicated.push(g);
        }
    }
    const shuffled = deduplicated.sort(() => Math.random() - 0.5);
    const sliced = shuffled.slice(0, limit || 30);
    res.json({ data: buildGiphyResponse(sliced), pagination: { total_count: sliced.length, count: sliced.length, offset: 0 } });
}

app.get('/api/gifs/trending', (req, res) => {
    const limit = Math.min(parseInt(req.query.limit) || 30, 50);
    proxyGiphyRequest(`/v1/gifs/trending?limit=${limit}&rating=g`, null, limit, res);
});

app.get('/api/gifs/search', (req, res) => {
    const q = req.query.q;
    if (!q || !q.trim()) {
        return res.status(400).json({ error: 'Query parameter q is required' });
    }
    const limit = Math.min(parseInt(req.query.limit) || 30, 50);
    const encoded = encodeURIComponent(q.trim());
    proxyGiphyRequest(`/v1/gifs/search?q=${encoded}&limit=${limit}&rating=g`, q.trim(), limit, res);
});

const setupEnhancedFeatures = require('./enhanced-features-api.js');

let server = null;

async function start() {
    return new Promise((resolve, reject) => {
        try {
            const useDirectHttps = Boolean(sslOptions) && (API_PORT === 443 || API_PORT === 8443);
            const serverImpl = useDirectHttps ? https.createServer(sslOptions, app) : require('http').createServer(app);
            server = serverImpl;

            server.keepAliveTimeout = 65000;
            server.headersTimeout = 66000;
            server.requestTimeout = REQUEST_TIMEOUT_MS || 30000;

            server.on('connection', (socket) => {
                socket.setKeepAlive(true, 30000);
            });

            server.on('error', (err) => {
                if (err.code === 'EACCES') {
                    console.error(`[ERROR] Permission denied to bind to port ${API_PORT}. Ports below 1024 require sudo.`);
                } else if (err.code === 'EADDRINUSE') {
                    console.error(`[ERROR] Port ${API_PORT} is already in use.`);
                } else {
                    console.error(`[ERROR] Server startup error: ${err.message}`);
                }
                reject(err);
            });

            server.listen(API_PORT, '0.0.0.0', async () => {
                const protocol = useDirectHttps ? 'HTTPS' : 'HTTP';
                const secureNote = useDirectHttps ? 'Secure direct HTTPS mode' : 'HTTP mode behind reverse proxy';
                console.log(`\n[OK] FreeTime Master-Server Admin API Started\n[INFO] Protocol: ${protocol}\n[INFO] Mode: ${secureNote}\n[INFO] Listening on port ${API_PORT}\n[INFO] Domain: ${SERVER_DOMAIN}\n[INFO] API Port: ${API_PORT} (${protocol})\n[INFO] WebSocket Port: ${process.env.PORT_WEBSOCKET || 8080}\n[INFO] Peer Port: ${process.env.PORT_PEER || 9080}\n[INFO] Admin Port: ${process.env.PORT_ADMIN_PANEL || 3001}\n[INFO] Data store: ${MONGODB_URI.split('/').pop()}\n[INFO] Request timeout: ${REQUEST_TIMEOUT_MS}ms\n `);

                try {
                    initializeSocketIO(server, JWT_SECRET, allowedOrigins);
                    console.log(`[OK] Socket.IO real-time server initialized on same port (${API_PORT})`);
                } catch (ioErr) {
                    console.error('[ERROR] Socket.IO initialization failed:', ioErr.message);
                    console.warn('[WARN] Server running without real-time Socket.IO support');
                }

                console.log('[INFO] Connecting to database in background...');
                try {
                    await connectDB();
                    console.log('[OK] Database connected and ready');
                    logEvent('system', 'Database connection established');
                    try {
                        setupEnhancedFeatures(app, verifyToken, dbConnection, global.wsClients, logEvent, upload);
                        console.log('[OK] Enhanced features API routes initialized');
                        logEvent('system', 'Enhanced features API integrated and ready');
                    } catch (enhancedErr) {
                        console.error('[ERROR] Failed to setup enhanced features:', enhancedErr.message);
                        logEvent('error', `Enhanced features setup failed: ${enhancedErr.message}`);
                    }
                    try {
                        await ensureAnnouncementUserExists();
                    } catch (annErr) {
                        console.error('[ERROR] Announcement user setup failed:', annErr.message);
                    }
                } catch (dbErr) {
                    console.error('[ERROR] Database connection failed:', dbErr.message);
                    console.error('[ERROR] Server is running but database operations will fail');
                    logEvent('error', `Database connection failed: ${dbErr.message}`);
                }

                resolve(server);
            });
        } catch (err) {
            console.error('[ERROR] Failed to start server:', err);
            reject(err);
        }
    });
}

start().catch(err => {
    console.error('[CRITICAL] Server startup error:', err);
    process.exit(1);
});

app.post('/api/admin/broadcast-message', verifyToken, async (req, res) => {
    try {
        const { recipientType, messageContent, messageType, specificUser } = req.body;
        const adminUsername = req.user.username || 'Admin';

        if (!messageContent || messageContent.trim().length === 0) {
            return res.status(400).json({ error: 'Message content required' });
        }

        let recipientCount = 0;

        if (global.io) {
            const message = {
                id: require('uuid').v4(),
                type: 'admin.broadcast',
                messageType: messageType,
                messageContent: messageContent,
                sentBy: adminUsername,
                timestamp: new Date(),
                recipientType: recipientType
            };

            if (recipientType === 'all' || recipientType === 'online') {
                global.io.emit('admin.broadcast', message);
                recipientCount = global.io.engine.clientsCount || 0;
            } else if (recipientType === 'specific' && specificUser) {
                global.io.to(`user:${specificUser}`).emit('admin.broadcast', message);
                recipientCount = 1;
            }

            console.log(`[Admin Broadcast] ${adminUsername} sent "${messageType}" message to ${recipientCount} users`);
        }

        try {
            const broadcastResult = await dbConnection.collection('admin_broadcasts').insertOne({
                id: require('uuid').v4(),
                messageType: messageType,
                sentBy: adminUsername,
                recipientType: recipientType,
                specificUser: specificUser || null,
                recipientCount: recipientCount,
                timestamp: new Date(),
                status: 'sent'
            });
            if (!broadcastResult.insertedId) {
                console.error('Failed to insert broadcast record into database');
            }
        } catch (dbErr) {
            console.warn('Failed to store broadcast in DB:', dbErr.message);
        }

        res.json({
            success: true,
            message: 'Broadcast sent successfully',
            recipientCount: recipientCount
        });
    } catch (err) {
        console.error('Broadcast message error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/admin/chat-history', verifyToken, async (req, res) => {
    try {
        const messages = await dbConnection.collection('admin_broadcasts')
            .find({})
            .sort({ timestamp: -1 })
            .limit(50)
            .toArray();

        res.json(messages);
    } catch (err) {
        console.error('Get chat history error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/admin/connected-users-count', verifyToken, async (req, res) => {
    try {
        const count = global.io ? (global.io.engine.clientsCount || 0) : 0;
        res.json({ count: count });
    } catch (err) {
        res.status(500).json({ error: err.message });
    }
});

const ANNOUNCEMENT_USER_ID = 'announcement_system';
const ANNOUNCEMENT_USERNAME = 'announcement';
const ANNOUNCEMENT_DISPLAY_NAME = ' Announcement';

async function ensureAnnouncementUserExists() {
    try {
        const existing = await dbConnection.collection('users').findOne({ id: ANNOUNCEMENT_USER_ID });
        if (!existing) {
            const now = new Date();
            await dbConnection.collection('users').insertOne({
                id: ANNOUNCEMENT_USER_ID,
                username: ANNOUNCEMENT_USERNAME,
                displayName: ANNOUNCEMENT_DISPLAY_NAME,
                name: ANNOUNCEMENT_DISPLAY_NAME,
                email: 'announcement@freetimeapp.com',
                password: require('crypto').randomBytes(32).toString('hex'),
                role: 'ADMIN',
                tags: ['SYSTEM', 'ANNOUNCEMENT'],
                profile: {
                    displayName: ANNOUNCEMENT_DISPLAY_NAME,
                    profileImageUrl: null,
                    bio: 'Official announcements from the FreeTime team',
                    status: 'active'
                },
                createdAt: now,
                updatedAt: now,
                isOnline: false,
                status: 'active'
            });
            console.log('[OK] Announcement system user created');
        }
    } catch (err) {
        console.error('[ERROR] Failed to create announcement user:', err.message);
    }
}

const emailTransporter = nodemailer.createTransport({
    host: process.env.SMTP_HOST || 'smtp.gmail.com',
    port: process.env.SMTP_PORT || 587,
    secure: process.env.SMTP_SECURE === 'true' || false,
    auth: {
        user: process.env.SMTP_USER || '',
        pass: process.env.SMTP_PASSWORD || ''
    }
});

app.get('/api/admin/user-lookup', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }

        const q = req.query.q;
        if (!q) {
            return res.status(400).json({ error: 'Query parameter q is required' });
        }

        const user = await dbConnection.collection('users').findOne({
            $or: [
                { id: q },
                { username: new RegExp('^' + q.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '$', 'i') }
            ]
        });

        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        res.json({
            id: user.id,
            username: user.username,
            displayName: user.displayName || user.profile?.displayName || user.username,
            email: user.profile?.email || user.email
        });
    } catch (err) {
        console.error('User lookup error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/send-mass-email', verifyToken, async (req, res) => {
    try {
        const {
            subject,
            htmlContent,
            recipientFilter,
            filterValue,
            fromEmail,
            recipientId
        } = req.body;

        if (!subject || !htmlContent) {
            return res.status(400).json({ error: 'Subject and content required' });
        }

        let query = {};

        if (recipientFilter === 'all') {
            query = { 'profile.email': { $exists: true, $ne: '' } };
        } else if (recipientFilter === 'by-tags' && filterValue) {
            const tags = Array.isArray(filterValue)
                ? filterValue
                : filterValue.split(',').map(t => t.trim()).filter(Boolean);

            if (tags.length > 0) {
                query = {
                    'profile.tags': { $in: tags },
                    'profile.email': { $exists: true, $ne: '' }
                };
            } else {
                query = { 'profile.email': { $exists: true, $ne: '' } };
            }
        } else if (recipientFilter === 'specific' && recipientId) {
            const targetUser = await dbConnection.collection('users').findOne({
                $or: [
                    { id: recipientId },
                    { username: recipientId }
                ]
            });
            if (targetUser && (targetUser.profile?.email || targetUser.email)) {
                query = { id: targetUser.id };
            } else {
                return res.status(400).json({ error: 'Specific user not found or has no email' });
            }
        }

        const users = await dbConnection.collection('users').find(query).toArray();
        const recipientsList = users.map(u => ({
            id: u.id,
            email: u.profile?.email || u.email,
            username: u.username
        })).filter(u => u.email && u.email.includes('@'));

        if (recipientsList.length === 0) {
            return res.status(400).json({ error: 'No matching recipients found' });
        }

        const senderAddress = fromEmail || process.env.SMTP_FROM || 'noreply@freetimeapp.com';

        setImmediate(async () => {
            let successCount = 0;
            let failureCount = 0;
            let lastError = '';

            for (const recipient of recipientsList) {
                try {
                    await emailTransporter.sendMail({
                        from: senderAddress,
                        to: recipient.email,
                        subject: subject,
                        html: htmlContent,
                        text: htmlContent.replace(/<[^>]*>/g, '')
                    });
                    successCount++;
                } catch (emailErr) {
                    console.error(`Failed to send email to ${recipient.email}:`, emailErr.message);
                    if (!lastError) lastError = emailErr.message;
                    failureCount++;
                }
            }

            try {
                const campaignResult = await dbConnection.collection('email_campaigns').insertOne({
                    id: require('uuid').v4(),
                    subject: subject,
                    recipientFilter: recipientFilter,
                    filterValue: filterValue,
                    recipientId: recipientFilter === 'specific' ? recipientId : undefined,
                    fromEmail: fromEmail || undefined,
                    totalRecipients: recipientsList.length,
                    successCount: successCount,
                    failureCount: failureCount,
                    lastError: lastError || undefined,
                    sentBy: req.user.username,
                    sentAt: new Date(),
                    status: 'completed'
                });
                if (!campaignResult.insertedId) {
                    console.error('Failed to insert email campaign record into database');
                }
            } catch (dbErr) {
                console.warn('Failed to store campaign:', dbErr.message);
            }

            console.log(`[Email Campaign] Sent to ${successCount}/${recipientsList.length} users`);
        });

        res.json({
            success: true,
            message: 'Email campaign started',
            totalRecipients: recipientsList.length,
            status: 'sending'
        });
    } catch (err) {
        console.error('Mass email error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/announcement/send', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }

        const { recipientId, message, subject } = req.body;
        if (!recipientId || !message) {
            return res.status(400).json({ error: 'recipientId and message are required' });
        }

        const targetUser = await dbConnection.collection('users').findOne({ id: recipientId });
        if (!targetUser) {
            return res.status(404).json({ error: 'Target user not found' });
        }

        await ensureAnnouncementUserExists();

        const messageId = `msg_${require('uuid').v4()}`;
        const now = new Date();
        const announcementMessage = {
            id: messageId,
            _id: messageId,
            senderId: ANNOUNCEMENT_USER_ID,
            recipientId: recipientId,
            content: message,
            type: 'text',
            status: 'delivered',
            createdAt: now,
            updatedAt: now,
            isRead: false,
            isAdminAnnouncement: true,
            subject: subject || ''
        };

        const enrichedMessage = {
            ...announcementMessage,
            _id: messageId,
            id: messageId,
            messageId,
            senderUsername: ANNOUNCEMENT_USERNAME,
            senderDisplayName: ANNOUNCEMENT_DISPLAY_NAME,
            senderRole: 'ADMIN',
            senderTags: ['SYSTEM', 'ANNOUNCEMENT'],
            timestamp: now.getTime()
        };
        const relayKey = messageRelay.keyForUser(recipientId);
        messageRelay.enqueue(relayKey, enrichedMessage);
        const io = global.io || global.socketIoServer || global.socketIoWebSocketServer;
        if (io) {
            io.to(`user:${recipientId}`).emit('newMessage', enrichedMessage);
            if (messageRelay.isUserConnected(recipientId)) messageRelay.remove(relayKey, messageId);
        }

        try {
            await sendPushNotification(recipientId, {
                notification: {
                    title: subject || ' System Announcement',
                    body: message.length > 100 ? message.substring(0, 97) + '...' : message
                },
                data: {
                    type: 'announcement',
                    senderId: ANNOUNCEMENT_USER_ID,
                    senderName: ANNOUNCEMENT_DISPLAY_NAME,
                    messageContent: message,
                    subject: subject || '',
                    timestamp: now.getTime().toString()
                }
            });
        } catch (pushErr) {
            console.warn('Failed to send push notification:', pushErr.message);
        }

        await logEvent('admin_announcement_sent',
            `Admin ${req.user.username} sent announcement to ${targetUser.username || recipientId}`,
            req.user.userId);

        // Announcement bodies are device-owned; no history content is stored.

        res.json({
            success: true,
            message: 'Announcement sent successfully',
            messageId: messageId,
            recipientId: recipientId,
            recipientName: targetUser.username || targetUser.displayName || recipientId
        });
    } catch (err) {
        console.error('Announcement send error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/announcement/broadcast', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }

        const { message, subject } = req.body;
        if (!message) {
            return res.status(400).json({ error: 'message is required' });
        }

        await ensureAnnouncementUserExists();

        const allUsers = await dbConnection.collection('users')
            .find({}, { projection: { id: 1 } })
            .toArray();

        const now = new Date();
        const io = global.io || global.socketIoServer || global.socketIoWebSocketServer;

        const announcementMessages = allUsers.map(u => {
            const msgId = `msg_${require('uuid').v4()}`;
            return {
                _id: msgId,
                id: msgId,
                senderId: ANNOUNCEMENT_USER_ID,
                recipientId: u.id,
                content: message,
                type: 'text',
                status: 'delivered',
                createdAt: now,
                updatedAt: now,
                isRead: false,
                isAdminAnnouncement: true,
                subject: subject || ''
            };
        });

        for (const msg of announcementMessages) {
            const enriched = {
                ...msg,
                senderUsername: ANNOUNCEMENT_USERNAME,
                senderDisplayName: ANNOUNCEMENT_DISPLAY_NAME,
                senderRole: 'ADMIN',
                senderTags: ['SYSTEM', 'ANNOUNCEMENT'],
                timestamp: now.getTime()
            };
            const relayKey = messageRelay.keyForUser(msg.recipientId);
            messageRelay.enqueue(relayKey, enriched);
            if (io) {
                io.to(`user:${msg.recipientId}`).emit('newMessage', enriched);
                if (messageRelay.isUserConnected(msg.recipientId)) messageRelay.remove(relayKey, msg.id);
            }
        }

        setImmediate(async () => {
            for (const u of allUsers) {
                try {
                    await sendPushNotification(u.id, {
                        notification: {
                            title: subject || ' System Announcement',
                            body: message.length > 100 ? message.substring(0, 97) + '...' : message
                        },
                        data: {
                            type: 'announcement',
                            senderId: ANNOUNCEMENT_USER_ID,
                            senderName: ANNOUNCEMENT_DISPLAY_NAME,
                            messageContent: message,
                            subject: subject || '',
                            timestamp: now.getTime().toString()
                        }
                    });
                } catch (pushErr) {
                    console.warn(`Failed to send push to ${u.id}:`, pushErr.message);
                }
            }
        });

        await logEvent('admin_announcement_broadcast',
            `Admin ${req.user.username} broadcast announcement to ${allUsers.length} users`,
            req.user.userId);

        // Announcement bodies are device-owned; no history content is stored.

        res.json({
            success: true,
            message: `Announcement broadcast to ${allUsers.length} users`,
            totalRecipients: allUsers.length
        });
    } catch (err) {
        console.error('Announcement broadcast error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/admin/announcement/history', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }
        res.json({ history: [] });
    } catch (err) {
        console.error('Get announcement history error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/admin/announcement/history', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }
        await logEvent('admin_announcement_history_cleared',
            `Admin ${req.user.username} cleared announcement history (no stored message content)`,
            req.user.userId);
        res.json({ success: true, deletedCount: 0 });
    } catch (err) {
        console.error('Clear announcement history error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/admin/email-campaigns', verifyToken, async (req, res) => {
    try {
        const campaigns = await dbConnection.collection('email_campaigns')
            .find({})
            .sort({ sentAt: -1 })
            .limit(50)
            .toArray();

        res.json(campaigns);
    } catch (err) {
        console.error('Get campaigns error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/admin/email-campaigns', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }
        const result = await dbConnection.collection('email_campaigns').deleteMany({});
        await logEvent('admin_email_campaigns_cleared',
            `Admin ${req.user.username} cleared email campaign history (${result.deletedCount} entries)`,
            req.user.userId);
        res.json({ success: true, deletedCount: result.deletedCount });
    } catch (err) {
        console.error('Clear email campaigns error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/test-email', verifyToken, async (req, res) => {
    try {
        const testEmail = req.body.email || req.user.email;

        if (!testEmail) {
            return res.status(400).json({ error: 'Email address required' });
        }

        await emailTransporter.sendMail({
            from: process.env.SMTP_FROM || 'noreply@freetimeapp.com',
            to: testEmail,
            subject: 'FreeTime Admin Panel - Test Email',
            html: '<h2>Test Email</h2><p>If you received this, email is working correctly!</p>'
        });

        res.json({
            success: true,
            message: 'Test email sent successfully'
        });
    } catch (err) {
        console.error('Test email error:', err);
        res.status(500).json({ error: 'Failed to send test email: ' + err.message });
    }
});

async function broadcastShutdownNotification() {
    if (!firebaseInitialized || !admin) {
        console.warn('[ BROADCAST] Firebase not initialized  -  cannot send shutdown notifications');
        return;
    }

    try {
        const tokens = await dbConnection.collection('FCMTokens').find({}).toArray();
        if (!tokens || tokens.length === 0) {
            console.log('[BROADCAST] No FCM tokens found  -  nothing to send');
            return;
        }

        console.log(`[BROADCAST] Sending server shutdown notification to ${tokens.length} device(s)...`);

        const uniqueTokens = [...new Set(tokens.map(t => t.fcmToken))];
        let successCount = 0;
        let failCount = 0;

        const sendOne = async (token) => {
            try {
                await admin.messaging().send({
                    token,
                    data: {
                        type: 'server_shutdown',
                        title: 'FreeTime servers are offline',
                        body: 'Only private text messages are available. Group chats and media are temporarily disabled.'
                    },
                    android: {
                        priority: 'high',
                        ttl: 300000
                    }
                });
                successCount++;
            } catch (err) {
                failCount++;
                if (err.code === 'messaging/invalid-registration-token' ||
                    err.code === 'messaging/registration-token-not-registered') {
                    await dbConnection.collection('FCMTokens').deleteOne({ fcmToken: token });
                } else {
                    console.warn(`[BROADCAST] Failed to send to token: ${err.message}`);
                }
            }
        };

        const CONCURRENCY = 20;
        for (let i = 0; i < uniqueTokens.length; i += CONCURRENCY) {
            await Promise.all(uniqueTokens.slice(i, i + CONCURRENCY).map(sendOne));
        }

        console.log(`[BROADCAST] Shutdown notifications sent: ${successCount} ok, ${failCount} failed`);
    } catch (err) {
        console.error('[BROADCAST] Error broadcasting shutdown notification:', err.message);
    }
}

app.post('/api/admin/broadcast-shutdown', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }

        await broadcastShutdownNotification();
        res.json({ success: true, message: 'Shutdown notification sent to all users' });
    } catch (err) {
        console.error('Broadcast shutdown error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/internal/broadcast-shutdown', async (req, res) => {
    const clientIp = req.ip || req.connection?.remoteAddress || '';
    const isLocal = clientIp.includes('127.0.0.1') || clientIp.includes('::1') || clientIp.includes('::ffff:127.0.0.1');
    if (!isLocal) {
        return res.status(403).json({ error: 'Internal endpoint  -  localhost only' });
    }

    try {
        await broadcastShutdownNotification();
        res.json({ success: true, message: 'Shutdown notification sent to all users' });
    } catch (err) {
        console.error('Internal broadcast shutdown error:', err);
        res.status(500).json({ error: err.message });
    }
});

async function gracefulShutdown(signal) {
    console.log(`\n${signal} signal received: Gracefully shutting down...`);

    try {
        await broadcastShutdownNotification();
    } catch (err) {
        console.error('[WARN] Failed to broadcast shutdown notification:', err.message);
    }

    if (server) {
        if (global.socketIoServer) {
            console.log('[OK] Closing Socket.IO server...');
            global.socketIoServer.close();
        }

        server.close(async () => {
            console.log('[OK] HTTP server closed');

            try {
                if (dbManager && typeof dbManager.shutdown === 'function') {
                    await dbManager.shutdown();
                    console.log('[OK] Database connection closed');
                }
            } catch (err) {
                console.error('Error closing database:', err);
            }

            console.log('[OK] Graceful shutdown completed');
            process.exit(0);
        });

        setTimeout(() => {
            console.error('[ERROR] Forced shutdown after timeout');
            process.exit(1);
        }, 10000);
    } else {
        process.exit(0);
    }
}

app.get('/api/admin/calls', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }

        const { status, limit = 100, skip = 0 } = req.query;
        const filter = status ? { status } : {};

        const calls = await dbConnection.collection('calls')
            .find(filter)
            .sort({ createdAt: -1 })
            .skip(parseInt(skip))
            .limit(parseInt(limit))
            .toArray();

        const total = await dbConnection.collection('calls').countDocuments(filter);

        res.json({
            calls,
            total,
            limit: parseInt(limit),
            skip: parseInt(skip)
        });
    } catch (err) {
        console.error('Admin get calls error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/admin/calls/stats', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }

        const now = new Date();
        const oneHourAgo = new Date(now - 3600000);
        const oneDayAgo = new Date(now - 86400000);

        const stats = {
            totalCalls: await dbConnection.collection('calls').countDocuments({}),
            activeCalls: await dbConnection.collection('calls').countDocuments({ status: { $in: ['answered', 'ringing'] } }),
            completedToday: await dbConnection.collection('calls').countDocuments({
                endedAt: { $gte: oneDayAgo }
            }),
            completedLastHour: await dbConnection.collection('calls').countDocuments({
                endedAt: { $gte: oneHourAgo }
            }),
            rejectedCalls: await dbConnection.collection('calls').countDocuments({ status: 'rejected' }),
            failedCalls: await dbConnection.collection('calls').countDocuments({ status: 'failed' })
        };

        res.json(stats);
    } catch (err) {
        console.error('Admin get call stats error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/admin/calls/:callId/terminate', verifyToken, async (req, res) => {
    try {
        if (req.user?.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Admin access required' });
        }

        const { callId } = req.params;
        const call = await dbConnection.collection('calls').findOne({ id: callId });

        if (!call) {
            return res.status(404).json({ error: 'Call not found' });
        }

        const now = new Date();
        await dbConnection.collection('calls').updateOne(
            { id: callId },
            {
                $set: {
                    status: 'terminated',
                    endedAt: now,
                    terminatedBy: req.user.userId,
                    updatedAt: now
                }
            }
        );

        await logEvent('call_terminated_by_admin', `Call ${callId} terminated by admin`, req.user.userId);

        res.json({ success: true, message: 'Call terminated' });
    } catch (err) {
        console.error('Admin terminate call error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups', verifyToken, async (req, res) => {
    const { name, description, members } = req.body;
    const createdBy = req.user.userId;

    try {
        if (!name || name.trim().length === 0) {
            return res.status(400).json({ error: 'Group name is required' });
        }

        const groupId = uuidv4();
        const now = new Date();

        const creator = await dbConnection.collection('users').findOne({ id: createdBy });
        const creatorUsername = creator?.username || 'Unknown';

        const memberIds = [createdBy, ...(members || [])];
        const uniqueMemberIds = [...new Set(memberIds)];

        const groupMembers = [];
        for (const memberId of uniqueMemberIds) {
            const user = await dbConnection.collection('users').findOne({ id: memberId });
            if (user) {
                groupMembers.push({
                    userId: memberId,
                    username: user.username || 'Unknown',
                    displayName: user.displayName || '',
                    avatar: user.profile?.profileImageUrl || user.profile?.profileImage || user.avatar || null,
                    role: user.role || 'USER',
                    tags: user.tags || [],
                    displayedStatus: userPresence(user).displayedStatus,
                    isAdmin: memberId === createdBy,
                    joinedAt: now.toISOString()
                });
            }
        }

        const inviteCode = groupId.substring(0, 8).toUpperCase();
        const deepLink = `freetime://group/invite/${groupId}`;
        const webLink = `https://${SERVER_DOMAIN}:8443/group/invite/${inviteCode}`;

        const group = {
            id: groupId,
            groupId: groupId,
            name: name.trim(),
            description: description || '',
            createdBy: createdBy,
            creatorUsername: creatorUsername,
            createdAt: now,
            updatedAt: now,
            members: groupMembers,
            admins: [createdBy],
            adminIds: [createdBy],
            messageCount: 0,
            memberCount: groupMembers.length,
            inviteLink: deepLink,
            inviteCode: inviteCode,
            webInviteLink: webLink,
            webInviteCode: inviteCode,
            isActive: true
        };

        const insertResult = await dbConnection.collection('groups').insertOne(group);
        if (!insertResult.insertedId) {
            return res.status(500).json({ error: 'Failed to create group in database' });
        }

        await logEvent('group_created', `Group ${name} created by ${createdBy}`, createdBy);

        let broadcastSent = false;

        if (global.io || global.socketIoServer) {
            try {
                const io = global.io || global.socketIoServer;
                io.emit('group_created', {
                    groupId: groupId,
                    group: group,
                    timestamp: now
                });
                broadcastSent = true;
                console.log(`[OK] Group creation broadcast via Socket.IO for group ${groupId}`);
            } catch (ioErr) {
                console.warn(`[WARN] Socket.IO broadcast failed: ${ioErr.message}`);
            }
        }

        if (!broadcastSent) {
            try {
                const { broadcastToUsers } = require('../websocket/broadcast-utils.js');
                broadcastToUsers(global.wsClients, uniqueMemberIds, 'group.created', {
                    groupId: groupId,
                    groupName: group.name,
                    description: group.description,
                    memberCount: group.memberCount,
                    createdBy: createdBy,
                    creatorUsername: creatorUsername,
                    createdAt: now.toISOString()
                });
                broadcastSent = true;
                console.log(`[OK] Group creation broadcast via broadcastToUsers for group ${groupId}`);
            } catch (broadcastErr) {
                console.warn(`[WARN] Broadcast-utils broadcast failed: ${broadcastErr.message}`);
            }
        }

        res.status(201).json({
            success: true,
            groupId: groupId,
            creatorUsername: creatorUsername,
            inviteLink: deepLink,
            inviteCode: inviteCode,
            group: group,
            broadcastStatus: broadcastSent ? 'delivered' : 'queued'
        });
    } catch (err) {
        console.error('Create group error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/groups', verifyToken, async (req, res) => {
    try {
        const userId = req.user.userId;

        const groups = await dbConnection.collection('groups')
            .find({
                $or: [
                    { 'members.userId': userId },
                    { 'members.id': userId },
                    { members: userId },
                    { adminIds: userId },
                    { admins: userId }
                ]
            })
            .toArray();

        const allMemberIds = new Set();
        groups.forEach(group => {
            (group.members || []).forEach(m => {
                const mid = typeof m === 'object' ? (m.userId || m.id) : m;
                if (mid) allMemberIds.add(mid);
            });
            // owner ids may be stored only on the group document (legacy groups)
            const ownerId = getGroupOwnerId(group);
            if (ownerId) allMemberIds.add(ownerId);
        });
        const existingUsers = await dbConnection.collection('users').find(
            { id: { $in: [...allMemberIds] } },
            { projection: { id: 1, isOnline: 1, lastActivityAt: 1, lastLogin: 1, profile: 1, avatar: 1, username: 1 } }
        ).toArray();
        const existingUserIds = new Set(existingUsers.map(u => u.id));
        const usersById = {};
        existingUsers.forEach(u => { usersById[u.id] = u; });
        // Member entries carry a displayedStatus frozen at join time; refresh it
        // so the group list cannot show someone online who left hours ago.
        const livePresenceByUser = {};
        existingUsers.forEach(u => { livePresenceByUser[u.id] = userPresence(u); });
        const liveAvatarByUser = {};
        existingUsers.forEach(u => {
            liveAvatarByUser[u.id] =
                u.profile?.profileImageUrl ||
                u.profile?.profileImage ||
                u.avatar ||
                null;
        });

        const groupsData = groups.map(group => {
            const activeMembers = (group.members || []).filter(m => {
                const mid = typeof m === 'object' ? (m.userId || m.id) : m;
                return existingUserIds.has(mid);
            }).map(m => {
                const mid = typeof m === 'object' ? (m.userId || m.id) : m;
                const live = livePresenceByUser[mid];
                if (!live || typeof m !== 'object') return m;
                return {
                    ...m,
                    avatar: liveAvatarByUser[mid] || m.avatar || null,
                    displayedStatus: live.displayedStatus,
                    isOnline: live.isOnline,
                    lastSeen: live.lastSeen
                };
            });
            return {
                groupId: group.id || group.groupId || (group._id ? group._id.toString() : null),
                name: group.name,
                description: group.description,
                createdBy: group.createdBy,
                creatorId: group.createdBy || group.creatorId || group.ownerId,
                creatorUsername: resolveGroupCreatorUsername(group, usersById),
                avatar: group.avatar || group.profilePictureUrl || null,
                profilePictureUrl: group.profilePictureUrl || null,
                profilePictureThumbnailUrl: group.profilePictureThumbnailUrl || null,
                profilePictureUpdatedAt: group.profilePictureUpdatedAt || null,
                pictureUrl: group.profilePictureUrl || group.avatar || null,
                members: activeMembers,
                adminIds: group.adminIds || [],
                createdAt: group.createdAt,
                memberCount: activeMembers.length,
                messageCount: group.messageCount || 0,
                inviteLink: group.inviteLink || `freetime://group/invite/${group.id || group.groupId || (group._id ? group._id.toString() : '')}`,
                inviteCode: group.inviteCode || (group.id || group.groupId || (group._id ? group._id.toString() : 'UNKNOWN')).toString().substring(0, 8).toUpperCase(),
                isPrivate: group.isPrivate || false
            };
        });

        res.json({
            success: true,
            groups: groupsData,
            total: groupsData.length
        });
    } catch (err) {
        console.error('Get groups error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/groups/:groupId', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const userId = req.user.userId;

        const group = await dbConnection.collection('groups').findOne({ $or: [{ id: groupId }, { groupId }] });

        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const isMember = group.members && Array.isArray(group.members) &&
                         group.members.some(m => m && (typeof m === 'object' ? (m.userId || m.id) : m) === userId);

        if (!isMember) {
            const inAdmins = (Array.isArray(group.adminIds) && group.adminIds.includes(userId)) ||
                             (Array.isArray(group.admins) && group.admins.includes(userId));
            if (!inAdmins) {
                return res.status(403).json({ error: 'Not a member of this group' });
            }
        }

        // Legacy groups have no stored creatorUsername; resolve the owner's
        // current username from the live user record when possible.
        const usersById = {};
        try {
            const ownerId = getGroupOwnerId(group);
            if (ownerId) {
                const ownerUser = await dbConnection.collection('users').findOne(
                    { id: ownerId },
                    { projection: { id: 1, username: 1 } }
                );
                if (ownerUser) usersById[ownerId] = ownerUser;
            }
        } catch (ownerErr) {
            console.warn(`[WARN] Could not resolve group owner username: ${ownerErr.message}`);
        }

        const membersWithFreshAvatars = (await Promise.all(
            (group.members || []).filter(m => m !== null).map(async (member) => {
                const mUserId = typeof member === 'object' ? (member.userId || member.id) : member;
                const latestUser = await dbConnection.collection('users').findOne({ id: mUserId });
                if (!latestUser) return null;
                // displayedStatus is written once when the member joins and is
                // never maintained, so a member who joined while online stayed
                // "online" in the list forever. Report live presence instead.
                const livePresence = userPresence(latestUser);
                return {
                    ...(typeof member === 'object' ? member : { userId: member }),
                    avatar: latestUser?.profile?.profileImageUrl || latestUser?.profile?.profileImage || (typeof member === 'object' ? member.avatar : null) || null,
                    displayedStatus: livePresence.displayedStatus,
                    isOnline: livePresence.isOnline,
                    lastSeen: livePresence.lastSeen,
                    systemRole: latestUser.role || 'USER',
                    isSystemAdmin: latestUser.role === 'ADMIN',
                    isSystemModerator: latestUser.role === 'MODERATOR'
                };
            })
        )).filter(m => m !== null);

        const actualGroupId = group.id || group.groupId;
        const generatedInviteCode = group.inviteCode || actualGroupId.substring(0, 8).toUpperCase();

        res.json({
            success: true,
            group: {
                groupId: groupId,
                name: group.name,
                description: group.description,
                createdBy: group.createdBy,
                creatorId: group.createdBy || group.creatorId || group.ownerId,
                creatorUsername: resolveGroupCreatorUsername(group, usersById),
                avatar: group.avatar,
                members: membersWithFreshAvatars,
                adminIds: group.adminIds || [],
                admins: group.admins || [group.createdBy || group.creatorId || group.ownerId].filter(Boolean),
                inviteLink: group.inviteLink || `freetime://group/invite/${groupId}`,
                webInviteLink: `https://${SERVER_DOMAIN}:8443/group/invite/${generatedInviteCode}`,
                inviteCode: generatedInviteCode,
                webInviteCode: generatedInviteCode,
                createdAt: group.createdAt,
                memberCount: membersWithFreshAvatars.length,
                messageCount: group.messageCount || 0,
                isPrivate: group.isPrivate !== undefined ? group.isPrivate : true,
                profilePictureUrl: group.profilePictureUrl || null,
                profilePictureThumbnailUrl: group.profilePictureThumbnailUrl || null,
                profilePictureUpdatedAt: group.profilePictureUpdatedAt || null
            }
        });
    } catch (err) {
        console.error('Get group details error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/:groupId/invite', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const { userIds } = req.body;
        const userId = req.user.userId;

        console.log(' [INVITE] POST /api/groups/:groupId/invite');
        console.log(' [INVITE] groupId:', groupId, 'type:', typeof groupId);
        console.log(' [INVITE] userIds:', userIds);
        console.log(' [INVITE] userId from token:', userId, 'type:', typeof userId);

        if (!Array.isArray(userIds) || userIds.length === 0) {
            return res.status(400).json({ error: 'User IDs array is required' });
        }

        const group = await dbConnection.collection('groups').findOne({ $or: [{ id: groupId }, { groupId }] });
        if (!group) {
            console.log(' [INVITE] Group not found for groupId:', groupId);
            return res.status(404).json({ error: 'Group not found' });
        }

        console.log(' [INVITE] Found group:', group.name);
        console.log(' [INVITE] group.admins:', group.admins, 'type:', Array.isArray(group.admins) ? 'array' : typeof group.admins);
        console.log(' [INVITE] group.admins entries:', group.admins?.map(a => `${a} (type: ${typeof a})`));
        console.log(' [INVITE] Is userId in admins?', group.admins?.includes(userId));

        const isRequesterAdmin =
            (Array.isArray(group.admins) && (group.admins.includes(userId) || group.admins.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            (Array.isArray(group.adminIds) && (group.adminIds.includes(userId) || group.adminIds.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            group.createdBy === userId;
        if (!isRequesterAdmin) {
            console.log(' [INVITE] FORBIDDEN: User', userId, 'not in admins. group.admins:', group.admins, 'group.adminIds:', group.adminIds);
            return res.status(403).json({ error: 'Only admins can invite members' });
        }

        console.log(' [INVITE] User is admin, proceeding with invite');

        const inviterUser = await dbConnection.collection('users').findOne({ id: userId });
        const isInviterModerator = inviterUser?.role === 'MODERATOR' || inviterUser?.role === 'moderator';
        const isInviterAdmin = inviterUser?.role === 'ADMIN' || inviterUser?.role === 'admin';
        const isInviterSystemAdmin = isInviterModerator || isInviterAdmin;

        console.log(` [INVITE] Inviter ${userId}: moderator=${isInviterModerator}, admin=${isInviterAdmin}, systemAdmin=${isInviterSystemAdmin}`);

        const invitedUsers = [];
        const pendingInvites = [];
        const existingMembers = group.members.map(m => m.userId);

        for (const inviteUserId of userIds) {
            if (existingMembers.includes(inviteUserId)) {
                continue;
            }

            const invitedUser = await dbConnection.collection('users').findOne({ id: inviteUserId });
            if (!invitedUser) {
                continue;
            }

            const newMember = {
                userId: inviteUserId,
                username: invitedUser.username || 'Unknown',
                displayName: invitedUser.displayName || '',
                avatar: invitedUser.profile?.profileImageUrl || invitedUser.profile?.profileImage || invitedUser.avatar || null,
                role: invitedUser.role || 'USER',
                tags: invitedUser.tags || [],
                displayedStatus: userPresence(invitedUser).displayedStatus,
                isAdmin: false,
                joinedAt: new Date().toISOString()
            };

            if (isInviterSystemAdmin) {
                invitedUsers.push(newMember);
            } else {
                pendingInvites.push({
                    inviteId: uuidv4(),
                    groupId: group.id || groupId,
                    groupName: group.name,
                    groupIcon: group.icon || null,
                    invitedUserId: inviteUserId,
                    invitedUsername: invitedUser.username,
                    invitedUserDisplayName: invitedUser.displayName || invitedUser.username,
                    inviterUserId: userId,
                    inviterUsername: inviterUser.username,
                    inviterDisplayName: inviterUser.displayName || inviterUser.username,
                    status: 'pending',
                    createdAt: new Date().toISOString(),
                    expiresAt: new Date(Date.now() + 7 * 24 * 60 * 60 * 1000).toISOString()
                });
            }
        }

        if (invitedUsers.length > 0) {
            await dbConnection.collection('groups').updateOne(
                { groupId },
                {
                    $push: { members: { $each: invitedUsers } },
                    $set: { updatedAt: new Date().toISOString() }
                }
            );

            for (const invitedUser of invitedUsers) {
                await dbConnection.collection('users').updateOne(
                    { id: invitedUser.userId },
                    { $push: { userGroups: { groupId, groupName: group.name } } }
                );
            }

            const io = global.io || global.socketIoServer || global.socketIoWebSocketServer;
            for (const invitedUser of invitedUsers) {
                if (io) {
                    io.to(`user:${invitedUser.userId}`).emit('group_invite', {
                        inviteId: '',
                        groupId: groupId,
                        groupName: group.name,
                        groupIcon: group.icon || null,
                        inviterId: userId,
                        inviterName: inviterUser.displayName || inviterUser.username,
                        inviterUsername: inviterUser.username,
                        inviterDisplayName: inviterUser.displayName || inviterUser.username,
                        status: 'accepted',
                        createdAt: new Date().toISOString()
                    });
                    io.to(`group:${groupId}`).emit('groupUpdated', {
                        ...group,
                        members: [...(group.members || []), ...invitedUsers]
                    });
                }

                try {
                    if (pushNotificationManager) {
                        await pushNotificationManager.sendGroupInviteNotification(
                            invitedUser.userId,
                            { userId: userId, username: inviterUser.displayName || inviterUser.username },
                            { groupId: groupId, groupName: group.name },
                            ''
                        );
                    } else {
                        await sendPushNotification(invitedUser.userId, {
                            notification: {
                                title: 'Added to Group',
                                body: `${inviterUser.displayName || inviterUser.username} added you to ${group.name}`,
                                sound: 'default'
                            },
                            data: {
                                type: 'groupInvite',
                                groupId: groupId,
                                groupName: group.name,
                                inviterName: inviterUser.displayName || inviterUser.username,
                                inviteId: ''
                            }
                        });
                    }
                } catch (fcmErr) {
                    console.warn('Direct add FCM failed:', fcmErr.message);
                }
            }

            await logEvent('group_members_invited_direct',
                `${invitedUsers.length} members directly added to group ${group.name} (inviter is system moderator/admin)`,
                userId);
        }

        if (pendingInvites.length > 0) {
            await dbConnection.collection('groupInvitations').insertMany(pendingInvites);

            const io = global.io || global.socketIoServer || global.socketIoWebSocketServer;
            if (io) {
                for (const invite of pendingInvites) {
                    const wsPayload = {
                        inviteId: invite.inviteId,
                        groupId: invite.groupId,
                        groupName: invite.groupName,
                        groupIcon: invite.groupIcon,
                        inviterId: invite.inviterUserId,
                        inviterName: invite.inviterDisplayName || invite.inviterUsername,
                        inviterUsername: invite.inviterUsername,
                        inviterDisplayName: invite.inviterDisplayName,
                        status: 'pending',
                        createdAt: invite.createdAt
                    };
                    io.to(`user:${invite.invitedUserId}`).emit('group_invite', wsPayload);
                    io.to(`user:${invite.invitedUserId}`).emit('group.invite.pending', wsPayload);
                }
            }

            for (const invite of pendingInvites) {
                try {
                    if (pushNotificationManager) {
                        await pushNotificationManager.sendGroupInviteNotification(
                            invite.invitedUserId,
                            { userId: invite.inviterUserId, username: invite.inviterDisplayName || invite.inviterUsername },
                            { groupId: invite.groupId, groupName: invite.groupName },
                            invite.inviteId
                        );
                    } else {
                        await sendPushNotification(invite.invitedUserId, {
                            notification: {
                                title: 'Group Invite',
                                body: `${invite.inviterDisplayName || invite.inviterUsername} invited you to ${invite.groupName}`,
                                sound: 'default'
                            },
                            data: {
                                type: 'groupInvite',
                                groupId: invite.groupId,
                                groupName: invite.groupName,
                                inviterName: invite.inviterDisplayName || invite.inviterUsername,
                                inviteId: invite.inviteId
                            }
                        });
                    }
                } catch (fcmErr) {
                    console.warn('Group invite FCM failed:', fcmErr.message);
                }
            }

            await logEvent('group_invites_pending',
                `${pendingInvites.length} pending invitations sent to group ${group.name} (awaiting user consent)`,
                userId);
        }

        res.json({
            success: true,
            message: `${invitedUsers.length} members added directly, ${pendingInvites.length} pending invitations sent`,
            directlyAdded: invitedUsers,
            pendingInvites: pendingInvites.map(i => ({
                inviteId: i.inviteId,
                invitedUsername: i.invitedUsername,
                status: i.status
            }))
        });
    } catch (err) {
        console.error('Invite to group error:', err);
        res.status(500).json({ error: err.message });
    }
});

// ---------------------------------------------------------------------------
// One-time group join codes
// A join code is generated by a group admin and works EXACTLY once: it is
// stored in the groupJoinCodes collection and consumed when a user joins.
// Codes expire after 24 hours and can be revoked by admins.
// ---------------------------------------------------------------------------

// no confusing characters (0/O, 1/I)
const JOIN_CODE_ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
const JOIN_CODE_TTL_MS = 24 * 60 * 60 * 1000;

function generateJoinCode() {
    const bytes = crypto.randomBytes(8);
    let code = '';
    for (let i = 0; i < 8; i++) {
        code += JOIN_CODE_ALPHABET[bytes[i] % JOIN_CODE_ALPHABET.length];
    }
    return code;
}

function findGroupByIdOrGroupId(groupId) {
    return dbConnection.collection('groups').findOne({ $or: [{ id: groupId }, { groupId: groupId }] });
}

function isAdminOfGroup(group, userId) {
    return (
        (Array.isArray(group.adminIds) && (group.adminIds.includes(userId) || group.adminIds.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
        (Array.isArray(group.admins) && (group.admins.includes(userId) || group.admins.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
        group.createdBy === userId
    );
}

async function createOneTimeJoinCode(group, userId, ttlMs = JOIN_CODE_TTL_MS) {
    const actualGroupId = group.id || group.groupId || '';
    let code = generateJoinCode();

    // codes must be unique among the unused ones (collision is very unlikely)
    for (let attempt = 0; attempt < 3; attempt++) {
        const clash = await dbConnection.collection('groupJoinCodes').findOne({ code: code, used: { $ne: true } });
        if (!clash) break;
        code = generateJoinCode();
    }

    // ttlMs === null means the generating admin chose a code that never expires
    const permanent = ttlMs === null;
    const expiresAt = permanent ? null : new Date(Date.now() + (ttlMs || JOIN_CODE_TTL_MS));
    await dbConnection.collection('groupJoinCodes').insertOne({
        _id: new ObjectId(),
        code: code,
        groupId: actualGroupId,
        createdBy: userId,
        createdAt: new Date(),
        expiresAt: expiresAt,
        permanent: permanent,
        used: false
    });

    // stale reusable codes stored on the group document must not work anymore
    await dbConnection.collection('groups').updateOne(
        { $or: [{ id: actualGroupId }, { groupId: actualGroupId }] },
        { $set: { inviteCode: null, webInviteCode: null, updatedAt: new Date().toISOString() } }
    );

    return { code: code, expiresAt: expiresAt };
}

async function joinGroupViaOneTimeCode(code, userId) {
    const normalizedCode = String(code || '').trim().toUpperCase();
    if (!normalizedCode) {
        return { error: 'A join code is required', status: 400 };
    }

    const joinCode = await dbConnection.collection('groupJoinCodes').findOne({ code: normalizedCode });
    if (!joinCode) {
        return { error: 'Invalid join code. Group not found.', status: 404 };
    }
    if (joinCode.expiresAt && new Date(joinCode.expiresAt) < new Date()) {
        return { error: 'This code has expired. Ask the group admin for a new one.', status: 410 };
    }

    const group = await findGroupByIdOrGroupId(joinCode.groupId);
    if (!group) {
        await dbConnection.collection('groupJoinCodes').deleteOne({ _id: joinCode._id });
        return { error: 'The group for this code no longer exists.', status: 404 };
    }

    const groupId = group.id || group.groupId;
    const isMember = (group.members || []).some(m => {
        if (typeof m === 'string') return m === userId;
        return (m.userId || m.id) === userId;
    });
    if (isMember) {
        return { groupId: groupId, groupName: group.name, alreadyMember: true };
    }

    const maxMembers = group.maxMembers || 500;
    if ((group.members || []).length >= maxMembers) {
        return { error: 'This group is full.', status: 409 };
    }

    // atomically consume the code so exactly one redeem wins a race
    const consumed = await dbConnection.collection('groupJoinCodes').updateOne(
        { _id: joinCode._id, used: { $ne: true } },
        { $set: { used: true, usedBy: userId, usedAt: new Date() } }
    );
    if (consumed.modifiedCount === 0) {
        return { error: 'This one-time code has already been used.', status: 409 };
    }

    const user = await dbConnection.collection('users').findOne({ id: userId });
    const displayName = user?.displayName || user?.username || 'Unknown';
    const username = user?.username || 'unknown';
    const profilePic = user?.profilePic || user?.profilePicture || null;

    const newMember = {
        userId: userId,
        username: username,
        displayName: displayName,
        profilePic: profilePic,
        role: 'member',
        isAdmin: false,
        joinedAt: new Date().toISOString()
    };

    await dbConnection.collection('groups').updateOne(
        { $or: [{ id: groupId }, { groupId: groupId }] },
        {
            $push: { members: newMember },
            $set: { updatedAt: new Date().toISOString() }
        }
    );

    if (typeof io !== 'undefined') {
        const updatedGroup = await findGroupByIdOrGroupId(groupId);
        io.to(`group:${groupId}`).emit('groupUpdated', updatedGroup);
        io.to(`user:${userId}`).emit('memberJoined', { groupId, userId, displayName, username, timestamp: new Date().toISOString() });
    }

    await logEvent('group_joined_one_time_code', `User ${userId} joined group ${groupId} using a one-time code`, userId, { groupId: groupId });

    return { groupId: groupId, groupName: group.name };
}

app.post('/api/groups/:groupId/invite-link', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const userId = req.user.userId;

        const group = await findGroupByIdOrGroupId(groupId);
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        if (!isAdminOfGroup(group, userId)) {
            return res.status(403).json({ error: 'Only admins can generate invite links' });
        }

        // link-sharing was replaced by one-time join codes: the "expiring link"
        // now produces a code that can be redeemed exactly once
        const { expiresIn } = req.body || {};
        const duration = Math.min(Number(expiresIn) || JOIN_CODE_TTL_MS, JOIN_CODE_TTL_MS);
        const { code, expiresAt } = await createOneTimeJoinCode(group, userId, duration);

        const baseServerUrl = (process.env.MAIN_SERVER_URL || 'https://freetime.app').trimEnd('/');
        const shareLink = `${baseServerUrl}/api/groups/web/invite/${code}`;

        res.json({
            success: true,
            inviteCode: code,
            shareLink: shareLink,
            oneTime: true,
            expiresAt: expiresAt instanceof Date ? expiresAt.getTime() : expiresAt
        });
    } catch (err) {
        console.error('Generate invite link error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/:groupId/invite-code', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const userId = req.user.userId;

        const group = await findGroupByIdOrGroupId(groupId);
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        if (!isAdminOfGroup(group, userId)) {
            return res.status(403).json({ error: 'Only admins can generate invite codes' });
        }

        // The generating admin decides the expiry, Discord style:
        //   expiresInHours: number of hours the code can be redeemed,
        //   0 (or "never") -> a code that never expires.
        const { expiresInHours } = req.body || {};
        const hoursRaw = Number(expiresInHours);
        if (Number.isFinite(hoursRaw) && hoursRaw > 0) {
            const ttl = Math.min(Math.round(hoursRaw * 60 * 60 * 1000), 90 * 24 * 60 * 60 * 1000);
            const { code, expiresAt } = await createOneTimeJoinCode(group, userId, ttl);
            await logEvent('group_invite_code_generated', `Admin ${userId} generated a one-time join code for group ${groupId} (expires in ${hoursRaw}h)`, userId, { groupId: groupId });
            return res.json({
                success: true,
                inviteCode: code,
                oneTime: true,
                expiresAt: expiresAt instanceof Date ? expiresAt.getTime() : expiresAt,
                expiresInHours: hoursRaw,
                permanent: false
            });
        }
        if (Number.isFinite(hoursRaw) && hoursRaw <= 0) {
            const { code } = await createOneTimeJoinCode(group, userId, null);
            await logEvent('group_invite_code_generated', `Admin ${userId} generated a permanent one-time join code for group ${groupId}`, userId, { groupId: groupId });
            return res.json({
                success: true,
                inviteCode: code,
                oneTime: true,
                expiresAt: null,
                expiresInHours: 0,
                permanent: true,
                message: 'One-time join code generated. It works exactly once and never expires.'
            });
        }
        const { code, expiresAt } = await createOneTimeJoinCode(group, userId);
        res.json({
            success: true,
            inviteCode: code,
            oneTime: true,
            message: 'One-time join code generated. It works exactly once and expires after 24 hours.',
            expiresAt: expiresAt instanceof Date ? expiresAt.getTime() : expiresAt,
            expiresInHours: 24,
            permanent: false
        });
    } catch (err) {
        console.error('Generate invite code error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/groups/:groupId/invite-code', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const userId = req.user.userId;

        const group = await findGroupByIdOrGroupId(groupId);
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        if (!isAdminOfGroup(group, userId)) {
            return res.status(403).json({ error: 'Only admins can revoke invite codes' });
        }

        // revoke every code of this group that has not been redeemed yet
        const result = await dbConnection.collection('groupJoinCodes').deleteMany({
            groupId: group.id || group.groupId || groupId,
            used: { $ne: true }
        });

        await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }] },
            { $set: { inviteCode: null, webInviteCode: null, updatedAt: new Date().toISOString() } }
        );

        res.json({ success: true, message: `Revoked ${result.deletedCount} unused join code(s)`, revoked: result.deletedCount });
    } catch (err) {
        console.error('Revoke invite code error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/preview/:code', verifyToken, async (req, res) => {
    try {
        const { code } = req.params;

        // one-time join codes: resolve the code through groupJoinCodes
        const joinCode = await dbConnection.collection('groupJoinCodes').findOne({
            code: String(code || '').trim().toUpperCase()
        });
        if (!joinCode) {
            return res.status(404).json({ error: 'Invalid join code. Group not found.' });
        }

        const group = await findGroupByIdOrGroupId(joinCode.groupId);
        if (!group) {
            return res.status(404).json({ error: 'Invalid join code. Group not found.' });
        }

        res.json({
            success: true,
            oneTime: true,
            codeUsed: joinCode.used === true,
            expired: Boolean(joinCode.expiresAt) && new Date(joinCode.expiresAt) < new Date(),
            group: {
                id: group.id || group.groupId,
                name: group.name,
                memberCount: (group.members || []).length
            }
        });
    } catch (err) {
        console.error('Group preview error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/:groupId/join-by-invite', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const userId = req.user.userId;

        const group = await dbConnection.collection('groups').findOne({
            $or: [{ id: groupId }, { groupId: groupId }]
        });

        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const isMember = Array.isArray(group.members) && (
            group.members.some(m => (typeof m === 'object' && m.userId === userId) || m === userId)
        );

        if (isMember) {
            return res.status(409).json({ error: 'You are already a member of this group' });
        }

        // link-sharing was replaced by one-time join codes: joining with a raw
        // group id is no longer allowed. The account needs either a pending
        // direct admin invitation or a system-level admin/moderator role.
        const isSystemAdmin = req.user && (req.user.role === 'ADMIN' || req.user.role === 'MODERATOR');
        if (!isSystemAdmin) {
            const pendingInvite = await dbConnection.collection('groupInvitations').findOne({
                groupId: group.id || group.groupId || groupId,
                invitedUserId: userId,
                status: 'pending'
            });
            const inviteValid = pendingInvite && new Date(pendingInvite.expiresAt || 0) >= new Date();
            if (!inviteValid) {
                return res.status(403).json({ error: 'Joining a group requires a one-time join code or a direct admin invitation' });
            }
        }

        const maxMembers = group.maxMembers || 500;
        if (group.members && group.members.length >= maxMembers) {
            return res.status(400).json({ error: 'Group is at maximum capacity' });
        }

        const user = await dbConnection.collection('users').findOne({ id: userId });
        if (!user) {
            return res.status(404).json({ error: 'User not found' });
        }

        const newMember = {
            userId: userId,
            username: user.username || 'Unknown',
            displayName: user.displayName || '',
            avatar: user.profile?.profileImageUrl || user.profile?.profileImage || user.avatar || null,
            role: user.role || 'USER',
            tags: user.tags || [],
            displayedStatus: userPresence(user).displayedStatus,
            isAdmin: false,
            joinedAt: new Date().toISOString()
        };

        const updateResult = await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }] },
            {
                $push: { members: newMember },
                $set: {
                    updatedAt: new Date().toISOString(),
                    memberCount: (group.members?.length || 0) + 1
                }
            }
        );

        if (updateResult.modifiedCount === 0) {
            return res.status(500).json({ error: 'Failed to add member to group' });
        }

        await dbConnection.collection('users').updateOne(
            { id: userId },
            {
                $push: {
                    userGroups: {
                        groupId: group.id || groupId,
                        groupName: group.name,
                        joinedAt: new Date().toISOString()
                    }
                }
            }
        );

        const io = require('../websocket/socket-io-server').io;
        if (io) {
            io.to(`group:${groupId}`).emit('group.member.joined', {
                groupId: groupId,
                userId: userId,
                username: user.username,
                displayName: user.displayName,
                memberCount: (group.members?.length || 0) + 1,
                timestamp: new Date().toISOString()
            });
        }

        try {
            const existingMemberIds = (group.members || [])
                .filter(m => m != null)
                .map(m => typeof m === 'object' ? (m.userId || m.id) : m)
                .filter(Boolean)
                .filter(id => id !== userId);

            const joinerName = user.displayName || user.username || 'Someone';

            for (const memberId of existingMemberIds) {
                await sendPushNotification(memberId, {
                    notification: {
                        title: group.name || 'Group',
                        body: `${joinerName} joined the group`,
                        sound: 'default'
                    },
                    data: {
                        type: 'group.member.joined',
                        groupId: groupId,
                        groupName: group.name,
                        userId: userId,
                        username: joinerName
                    }
                });
            }
        } catch (fcmErr) {
            console.error(`[FCM] Group member joined notification error: ${fcmErr.message}`);
        }

        await logEvent('group_member_joined_via_invite', `${user.username} joined group ${group.name} via invite link`, userId, {
            groupId: groupId,
            groupName: group.name
        });

        res.json({
            success: true,
            message: `Successfully joined ${group.name}`,
            group: {
                id: group.id || groupId,
                name: group.name,
                description: group.description,
                memberCount: (group.members?.length || 0) + 1
            }
        });
    } catch (err) {
        console.error('Join group by invite error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/group-invitations', verifyToken, async (req, res) => {
    try {
        const userId = req.user.userId;

        const invitations = await dbConnection.collection('groupInvitations').find({
            invitedUserId: userId,
            status: 'pending',
            expiresAt: { $gt: new Date().toISOString() }
        }).toArray();

        res.json({
            success: true,
            invitations: invitations || []
        });
    } catch (err) {
        console.error('Get invitations error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/group-invitations/:inviteId/accept', verifyToken, async (req, res) => {
    try {
        const { inviteId } = req.params;
        const userId = req.user.userId;

        const invitation = await dbConnection.collection('groupInvitations').findOne({ inviteId });
        if (!invitation) {
            return res.status(404).json({ error: 'Invitation not found' });
        }

        if (invitation.invitedUserId !== userId) {
            return res.status(403).json({ error: 'This invitation is not for you' });
        }

        if (invitation.status !== 'pending') {
            return res.status(400).json({ error: `Invitation already ${invitation.status}` });
        }

        if (invitation.expiresAt && new Date(invitation.expiresAt) < new Date()) {
            return res.status(400).json({ error: 'Invitation has expired' });
        }

        const group = await dbConnection.collection('groups').findOne({
            $or: [{ id: invitation.groupId }, { groupId: invitation.groupId }]
        });
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const isMember = group.members.some(m => m.userId === userId);
        if (isMember) {
            return res.status(409).json({ error: 'You are already a member of this group' });
        }

        const user = await dbConnection.collection('users').findOne({ id: userId });

        const newMember = {
            userId: userId,
            username: user?.username || 'Unknown',
            displayName: user?.displayName || '',
            avatar: user?.profile?.profileImageUrl || user?.profile?.profileImage || user?.avatar || null,
            role: user?.role || 'USER',
            tags: user?.tags || [],
            displayedStatus: userPresence(user).displayedStatus,
            isAdmin: false,
            joinedAt: new Date().toISOString()
        };

        await dbConnection.collection('groups').updateOne(
            { $or: [{ id: invitation.groupId }, { groupId: invitation.groupId }] },
            {
                $push: { members: newMember },
                $set: { updatedAt: new Date().toISOString() }
            }
        );

        await dbConnection.collection('users').updateOne(
            { id: userId },
            { $push: { userGroups: { groupId: invitation.groupId, groupName: invitation.groupName } } }
        );

        await dbConnection.collection('groupInvitations').updateOne(
            { inviteId },
            {
                $set: {
                    status: 'accepted',
                    acceptedAt: new Date().toISOString()
                }
            }
        );

        io.to(`group:${invitation.groupId}`).emit('group.member.joined', {
            groupId: invitation.groupId,
            userId: userId,
            username: user?.username,
            displayName: user?.displayName,
            joinedAt: newMember.joinedAt
        });

        try {
            const existingMemberIds = (group.members || [])
                .filter(m => m != null)
                .map(m => typeof m === 'object' ? (m.userId || m.id) : m)
                .filter(Boolean)
                .filter(id => id !== userId);

            const joinerName = user?.displayName || user?.username || 'Someone';

            for (const memberId of existingMemberIds) {
                await sendPushNotification(memberId, {
                    notification: {
                        title: invitation.groupName || 'Group',
                        body: `${joinerName} joined the group`,
                        sound: 'default'
                    },
                    data: {
                        type: 'group.member.joined',
                        groupId: invitation.groupId,
                        groupName: invitation.groupName,
                        userId: userId,
                        username: joinerName
                    }
                });
            }
        } catch (fcmErr) {
            console.error(`[FCM] Group member joined notification error: ${fcmErr.message}`);
        }

        await logEvent('group_invite_accepted', `${user?.username} accepted invitation to group ${invitation.groupName}`, userId);

        res.json({
            success: true,
            message: 'Invitation accepted',
            group: {
                id: group.id,
                name: group.name
            }
        });
    } catch (err) {
        console.error('Accept invitation error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/group-invitations/:inviteId/decline', verifyToken, async (req, res) => {
    try {
        const { inviteId } = req.params;
        const userId = req.user.userId;

        const invitation = await dbConnection.collection('groupInvitations').findOne({ inviteId });
        if (!invitation) {
            return res.status(404).json({ error: 'Invitation not found' });
        }

        if (invitation.invitedUserId !== userId) {
            return res.status(403).json({ error: 'This invitation is not for you' });
        }

        if (invitation.status !== 'pending') {
            return res.status(400).json({ error: `Invitation already ${invitation.status}` });
        }

        await dbConnection.collection('groupInvitations').updateOne(
            { inviteId },
            {
                $set: {
                    status: 'declined',
                    declinedAt: new Date().toISOString()
                }
            }
        );

        await logEvent('group_invite_declined', `User ${userId} declined invitation to group ${invitation.groupName}`, userId);

        res.json({
            success: true,
            message: 'Invitation declined'
        });
    } catch (err) {
        console.error('Decline invitation error:', err);
        res.status(500).json({ error: err.message });
    }
});

async function autoPromoteOldestMember(group, dbConnection, io, userId) {
    try {
        const adminIds = Array.isArray(group.adminIds) ? group.adminIds : (Array.isArray(group.admins) ? group.admins : []);
        const members = Array.isArray(group.members) ? group.members : [];

        const validMembers = members.filter(m => m !== null);

        const otherMembers = validMembers.filter(m => {
            const mid = (m && typeof m === 'object') ? (m.userId || m.id) : m;
            return mid && mid !== userId;
        });

        if (otherMembers.length > 0) {
            const oldestMember = otherMembers.sort((a, b) => {
                const aDate = (a && typeof a === 'object' ? a.joinDate : null) || 0;
                const bDate = (b && typeof b === 'object' ? b.joinDate : null) || 0;

                if (aDate && bDate) return new Date(aDate) - new Date(bDate);
                if (aDate) return -1;
                if (bDate) return 1;
                return 0;
            })[0];

            if (oldestMember) {
                const oldestMemberId = (oldestMember && typeof oldestMember === 'object') ? (oldestMember.userId || oldestMember.id) : oldestMember;
                if (!oldestMemberId) return;

                await dbConnection.collection('groups').updateOne(
                    { $or: [{ id: group.id }, { groupId: group.id }, { id: group.groupId }, { groupId: group.groupId }] },
                    {
                        $addToSet: { admins: oldestMemberId, adminIds: oldestMemberId },
                        $set: { updatedAt: new Date() }
                    }
                );

                const promotedUser = await dbConnection.collection('users').findOne(
                    { id: oldestMemberId },
                    { projection: { username: 1 } }
                );
                const promotedUsername = promotedUser?.username || 'Member';

                if (io) {
                    io.to(`group:${group.id || group.groupId}`).emit('group.member.promoted', {
                        groupId: group.id || group.groupId,
                        userId: oldestMemberId,
                        username: promotedUsername,
                        isAutoPromotion: true,
                        reason: 'Last admin left - auto-promoted as oldest member',
                        timestamp: new Date().toISOString()
                    });
                }

                try {
                    const grpName = group.name || 'Group';
                    await sendPushNotification(oldestMemberId, {
                        notification: {
                            title: 'Auto-Promoted to Admin',
                            body: `You were auto-promoted to admin in "${grpName}" (last admin left)`,
                            sound: 'default'
                        },
                        data: {
                            type: 'group.member.promoted',
                            groupId: group.id || group.groupId,
                            groupName: grpName,
                            userId: oldestMemberId,
                            username: promotedUsername,
                            isAutoPromotion: 'true'
                        }
                    });
                } catch (fcmErr) {
                    console.error(`[FCM] Group auto-promote notification error: ${fcmErr.message}`);
                }

                console.log(`[AUTO-PROMOTE] ${promotedUsername} auto-promoted to admin in group ${group.name} (oldest member, last admin left)`);
                await logEvent('group_auto_promote', `${promotedUsername} auto-promoted to admin as oldest member`, oldestMemberId, {
                    groupId: group.id || group.groupId,
                    groupName: group.name,
                    reason: 'last_admin_left'
                });

                return oldestMemberId;
            }
        }
    } catch (err) {
        console.error(`[ERROR] Auto-promote failed: ${err.message}`);
    }
    return null;
}

app.delete('/api/groups/:groupId/members/:memberId', verifyToken, async (req, res) => {
    try {
        const { groupId, memberId } = req.params;
        const userId = req.user.userId;

        const group = await dbConnection.collection('groups').findOne({ $or: [{ id: groupId }, { groupId: groupId }] });
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        // Owner may be stored as createdBy on current groups, but older
        // databases also used creatorId/ownerId.
        const creatorId = group.createdBy || group.creatorId || group.ownerId;
        const isRemoveAdmin =
            (Array.isArray(group.adminIds) && (group.adminIds.includes(userId) || group.adminIds.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            (Array.isArray(group.admins) && (group.admins.includes(userId) || group.admins.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            creatorId === userId;
        if (userId !== memberId && !isRemoveAdmin) {
            return res.status(403).json({ error: 'Not authorized' });
        }

        // The owner outranks every admin: nobody else can remove them.
        if (memberId === creatorId && userId !== creatorId) {
            return res.status(403).json({ error: 'Cannot remove the group creator' });
        }

        const allAdmins = new Set([
            ...(Array.isArray(group.adminIds) ? group.adminIds.filter(a => typeof a === 'string') : []),
            ...(Array.isArray(group.admins) ? group.admins.filter(a => typeof a === 'string') : []),
            creatorId
        ].filter(Boolean));
        const adminCount = allAdmins.size;
        const isLastAdmin = userId === memberId && adminCount <= 1;
        if (isLastAdmin) {
            return res.status(400).json({ error: 'Cannot remove last administrator' });
        }

        const wasLastAdmin = allAdmins.size === 1 && allAdmins.has(memberId);

        let removeMemberResult = await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }] },
            {
                $pull: {
                    members: { userId: memberId },
                    admins: memberId,
                    adminIds: memberId
                },
                $set: { updatedAt: new Date().toISOString() }
            }
        );
        if (removeMemberResult.modifiedCount === 0) {
            removeMemberResult = await dbConnection.collection('groups').updateOne(
                { $or: [{ id: groupId }, { groupId: groupId }] },
                {
                    $pull: {
                        members: memberId,
                        admins: memberId,
                        adminIds: memberId
                    },
                    $set: { updatedAt: new Date().toISOString() }
                }
            );
        }
        await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }] },
            {
                $pull: {
                    admins: { userId: memberId },
                    adminIds: { userId: memberId }
                }
            }
        );

        if (removeMemberResult.matchedCount === 0) {
            return res.status(500).json({ error: 'Failed to find group for member removal' });
        }

        if (removeMemberResult.modifiedCount === 0) {
            return res.status(404).json({ error: 'Member not found in group' });
        }

        const removeGroupRefResult = await dbConnection.collection('users').updateOne(
            { id: memberId },
            { $pull: { userGroups: { groupId } } }
        );

        if (wasLastAdmin) {
            const updatedGroup = await dbConnection.collection('groups').findOne({
                $or: [{ id: groupId }, { groupId: groupId }]
            });
            const io = global.socketIoServer || global.io;
            if (updatedGroup) {
                await autoPromoteOldestMember(updatedGroup, dbConnection, io, memberId);
            }
        }

        await logEvent('group_member_removed', `Member ${memberId} removed from group ${group.name}`, userId);

        try {
            const removedPayload = {
                groupId,
                userId: memberId,
                username: group.members?.find?.(m => (typeof m === 'object' ? (m.userId || m.id) : m) === memberId)?.username || '',
                removedBy: userId,
                action: 'removed',
                timestamp: Date.now()
            };
            const io = global.socketIoServer || global.io;
            if (io) {
                io.to(`group:${groupId}`).emit('group.member.removed', removedPayload);
            }
            // Make sure the removed member's own clients drop the group too.
            const { broadcastToUser, broadcastToUsers } = require('../websocket/broadcast-utils.js');
            const remainingMembers = (group.members || [])
                .map(m => typeof m === 'object' ? (m.userId || m.id) : m)
                .filter(id => id && id !== memberId);
            broadcastToUsers(global.wsClients, remainingMembers, 'group.member.removed', removedPayload);
            broadcastToUser(global.wsClients, memberId, 'group.member.removed', removedPayload);
        } catch (broadcastErr) {
            console.warn('Group member removal broadcast failed:', broadcastErr.message);
        }

        res.json({
            success: true,
            message: 'Member removed successfully'
        });
    } catch (err) {
        console.error('Remove group member error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/groups/:groupId/members', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const userId = req.user.userId;

        const group = await dbConnection.collection('groups').findOne({ $or: [{ id: groupId }, { groupId: groupId }] });
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const isMember = Array.isArray(group.members) && (
            group.members.includes(userId) ||
            group.members.some(m => (typeof m === 'object' && m.userId === userId))
        );
        if (!isMember) {
            return res.status(403).json({ error: 'Not a member of this group' });
        }

        const adminsSet = new Set([
            ...(Array.isArray(group.admins) ? group.admins.filter(a => typeof a === 'string') : []),
            ...(Array.isArray(group.adminIds) ? group.adminIds.filter(a => typeof a === 'string') : []),
            group.createdBy
        ].filter(Boolean));
        const objectAdmins = [
            ...(Array.isArray(group.admins) ? group.admins.filter(a => a && typeof a === 'object') : []),
            ...(Array.isArray(group.adminIds) ? group.adminIds.filter(a => a && typeof a === 'object') : [])
        ];

        const memberIds = group.members.filter(m => m != null).map(m => (typeof m === 'object' ? (m.userId || m.id) : m)).filter(Boolean);
        const memberUsers = memberIds.length > 0 ? await dbConnection.collection('users').find(
            { id: { $in: memberIds } },
            { projection: { id: 1, role: 1, isOnline: 1, lastActivityAt: 1, lastLogin: 1 } }
        ).toArray() : [];
        const memberRoleMap = {};
        const memberPresenceMap = {};
        memberUsers.forEach(u => {
            memberRoleMap[u.id] = u.role || 'USER';
            // The stored member entry is a snapshot from join time; presence has
            // to be recomputed or the list reports stale "online" (or stale
            // "offline") members forever.
            memberPresenceMap[u.id] = userPresence(u);
        });

        res.json({
            success: true,
            members: group.members.map(member => {
                const mid = typeof member === 'object' ? (member.userId || member.id) : member;
                const systemRole = memberRoleMap[mid] || 'USER';
                const livePresence = memberPresenceMap[mid];
                return {
                    ...member,
                    ...(livePresence ? {
                        displayedStatus: livePresence.displayedStatus,
                        isOnline: livePresence.isOnline,
                        lastSeen: livePresence.lastSeen
                    } : {}),
                    isAdmin: adminsSet.has(mid) || objectAdmins.some(a => a.userId === mid || a.id === mid),
                    systemRole: systemRole,
                    isSystemAdmin: systemRole === 'ADMIN',
                    isSystemModerator: systemRole === 'MODERATOR'
                };
            })
        });
    } catch (err) {
        console.error('Get group members error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/:groupId/leave', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const userId = req.user.userId;

        const group = await dbConnection.collection('groups').findOne({
            $or: [{ id: groupId }, { groupId: groupId }]
        });
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const isMember = Array.isArray(group.members) && (
            group.members.includes(userId) ||
            group.members.some(m => m && typeof m === 'object' && (m.userId === userId || m.id === userId))
        );

        const inAdmins = (Array.isArray(group.adminIds) && group.adminIds.includes(userId)) ||
                         (Array.isArray(group.admins) && group.admins.includes(userId));

        if (!isMember && !inAdmins) {
            return res.status(403).json({ error: 'Not a member of this group' });
        }

        const adminIds = Array.isArray(group.adminIds) ? group.adminIds : (Array.isArray(group.admins) ? group.admins : []);
        const isAdmin = inAdmins || adminIds.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId));

        const adminCount = (Array.isArray(group.members) ? group.members : []).filter(m => {
            if (!m) return false;
            const mid = typeof m === 'object' ? (m.userId || m.id) : m;
            return (Array.isArray(group.adminIds) && group.adminIds.includes(mid)) ||
                   (Array.isArray(group.admins) && group.admins.includes(mid));
        }).length;

        let transferAdminToUserId = req.body?.transferAdminToUserId || null;
        let deleteGroup = req.body?.deleteGroup || false;

        if (isAdmin && adminCount === 1) {
            if (!transferAdminToUserId && !deleteGroup) {
                const otherMembers = (Array.isArray(group.members) ? group.members : []).filter(m => {
                    if (!m) return false;
                    const mid = typeof m === 'object' ? (m.userId || m.id) : m;
                    return mid !== userId;
                });

                return res.status(400).json({
                    error: 'Last admin must transfer admin role or delete group',
                    code: 'LAST_ADMIN_ACTION_REQUIRED',
                    remainingMemberCount: otherMembers.length,
                    requiresAction: {
                        transferAdminToUserId: 'Optional - another member to promote',
                        deleteGroup: 'Optional - true to delete entire group'
                    }
                });
            }

            if (transferAdminToUserId) {
                const targetMember = (Array.isArray(group.members) ? group.members : []).find(m => {
                    if (!m) return false;
                    const mid = typeof m === 'object' ? (m.userId || m.id) : m;
                    return mid === transferAdminToUserId;
                });

                if (!targetMember) {
                    return res.status(400).json({ error: 'Target member not found in group' });
                }

                const newAdminIds = [...adminIds, transferAdminToUserId];
                await dbConnection.collection('groups').updateOne(
                    { $or: [{ id: groupId }, { groupId: groupId }] },
                    {
                        $set: {
                            adminIds: newAdminIds,
                            admins: newAdminIds,
                            updatedAt: new Date()
                        }
                    }
                );

                console.log(`[OK] Admin transferred from ${userId} to ${transferAdminToUserId} in group ${groupId}`);
            }

            if (deleteGroup) {
                await dbConnection.collection('groups').deleteOne({
                    $or: [{ id: groupId }, { groupId: groupId }]
                });

                if (global.socketIoServer) {
                    const deletedPayload = {
                        groupId: groupId,
                        deletedBy: userId,
                        timestamp: new Date().getTime()
                    };
                    global.socketIoServer.emit('groupDeleted', deletedPayload);
                    global.socketIoServer.emit('group.deleted', deletedPayload);
                }

                console.log(`[OK] Group ${groupId} deleted by last admin ${userId}`);

                return res.json({
                    success: true,
                    message: 'Group deleted successfully',
                    action: 'deleted'
                });
            }
        }

        const updateOps = {
            $pull: {
                members: userId
            },
            $set: {
                updatedAt: new Date(),
                memberCount: Math.max(0, (Array.isArray(group.members) ? group.members.length : 0) - 1)
            }
        };

        if (isAdmin) {
            updateOps.$pull.admins = userId;
            updateOps.$pull.adminIds = userId;
        }

        await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }] },
            updateOps
        );

        const pullObjectCondition = { userId: userId };
        const updateOpsObject = {
            $pull: {
                members: pullObjectCondition
            }
        };
        if (isAdmin) {
            updateOpsObject.$pull.admins = pullObjectCondition;
            updateOpsObject.$pull.adminIds = pullObjectCondition;
        }
        await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }] },
            updateOpsObject
        );

        const groupAfterRemoval = await dbConnection.collection('groups').findOne({
            $or: [{ id: groupId }, { groupId: groupId }]
        });
        const io = global.io || global.socketIoServer || global.socketIoWebSocketServer;
        if (groupAfterRemoval && isAdmin && adminCount === 1) {
            const remainingAdmins = (groupAfterRemoval.adminIds || groupAfterRemoval.admins || []);
            if (remainingAdmins.length === 0 && io) {
                await autoPromoteOldestMember(groupAfterRemoval, dbConnection, io, userId);
            }
        }

        await logEvent('group_member_left', `User ${userId} left group ${group.name}`, userId);

        if (global.socketIoServer || global.io) {
            const leftPayload = {
                groupId: groupId,
                userId: userId,
                username: group.members?.find?.(m => (typeof m === 'object' ? (m.userId || m.id) : m) === userId)?.username || '',
                memberCount: Math.max(0, (Array.isArray(group.members) ? group.members.length : 0) - 1),
                action: 'left',
                timestamp: new Date().getTime()
            };
            const io = global.socketIoServer || global.io;
            io.to(`group:${groupId}`).emit('groupMemberLeft', leftPayload);
            io.to(`group:${groupId}`).emit('group.member.left', leftPayload);
            try {
                const { broadcastToUsers } = require('../websocket/broadcast-utils.js');
                const remainingMembers = (groupAfterRemoval?.members || [])
                    .map(m => typeof m === 'object' ? (m.userId || m.id) : m)
                    .filter(id => id && id !== userId);
                broadcastToUsers(global.wsClients, remainingMembers, 'group.member.left', leftPayload);
            } catch (broadcastErr) {
                console.warn('Group leave broadcast failed:', broadcastErr.message);
            }
            console.log(`[OK] Group member left notification sent via Socket.IO for group ${groupId}`);
        }

        res.json({
            success: true,
            message: 'Left group successfully'
        });
    } catch (err) {
        console.error('Leave group error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/groups/web/invite/:inviteCode', async (req, res) => {
    try {
        const { inviteCode } = req.params;

        // one-time join codes: resolve the raw code through groupJoinCodes
        const joinCodeDoc = await dbConnection.collection('groupJoinCodes').findOne({
            code: String(inviteCode || '').trim().toUpperCase()
        });
        const group = joinCodeDoc ? await findGroupByIdOrGroupId(joinCodeDoc.groupId) : null;

        if (!group) {
            return res.status(404).json({ error: 'Group not found or code invalid' });
        }

        const usedCode = joinCodeDoc && joinCodeDoc.used === true;
        const expiredCode = joinCodeDoc && new Date(joinCodeDoc.expiresAt || 0) < new Date();

        if (usedCode || expiredCode) {
            return res.status(409).json({
                error: usedCode ? 'This one-time code has already been used.' : 'This code has expired.',
                codeUsed: usedCode,
                expired: expiredCode
            });
        }

        const groupId = group.id || group.groupId;
        const groupName = group.name || 'Secure Group';
        const groupAvatar = group.avatar || '';

        if (req.headers.accept && req.headers.accept.includes('text/html')) {
            const html = `
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0">
    <title>Join Group: ${groupName}</title>
    <!-- Open Graph / Facebook -->
    <meta property="og:type" content="website">
    <meta property="og:url" content="https://${SERVER_DOMAIN}/api/groups/web/invite/${inviteCode}">
    <meta property="og:title" content="Join ${groupName} on FreeTime">
    <meta property="og:description" content="You have been invited to join '${groupName}' on FreeTime Secure Chat. Click to join the conversation.">
    <meta property="og:image" content="${groupAvatar || `https://${SERVER_DOMAIN}/logo.png`}">

    <!-- Twitter -->
    <meta property="twitter:card" content="summary_large_image">
    <meta property="twitter:url" content="https://${SERVER_DOMAIN}/api/groups/web/invite/${inviteCode}">
    <meta property="twitter:title" content="Join ${groupName} on FreeTime">
    <meta property="twitter:description" content="You have been invited to join '${groupName}' on FreeTime Secure Chat. Click to join the conversation.">
    <meta property="twitter:image" content="${groupAvatar || `https://${SERVER_DOMAIN}/logo.png`}">

    <style>
        body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif; display: flex; align-items: center; justify-content: center; height: 100vh; background-color: #f0f2f5; margin: 0; }
        .card { background: white; padding: 40px; border-radius: 16px; box-shadow: 0 10px 25px rgba(0,0,0,0.1); text-align: center; max-width: 420px; width: 90%; }
        .avatar { width: 120px; height: 120px; border-radius: 30px; background: linear-gradient(135deg, #0084ff, #00c6ff); margin: 0 auto 24px; display: flex; align-items: center; justify-content: center; color: white; font-size: 48px; font-weight: bold; overflow: hidden; box-shadow: 0 4px 15px rgba(0,132,255,0.3); }
        .avatar img { width: 100%; height: 100%; object-fit: cover; }
        h1 { margin: 0 0 12px; color: #1c1e21; font-size: 24px; }
        p { color: #606770; margin-bottom: 32px; font-size: 16px; line-height: 1.5; }
        .btn { display: inline-block; background: #0084ff; color: white; padding: 14px 32px; border-radius: 10px; text-decoration: none; font-weight: bold; font-size: 18px; transition: all 0.2s; box-shadow: 0 4px 12px rgba(0,132,255,0.2); }
        .btn:hover { background: #0073e6; transform: translateY(-2px); box-shadow: 0 6px 15px rgba(0,132,255,0.3); }
        .footer { margin-top: 40px; font-size: 14px; color: #8a8d91; }
        .logo { font-weight: bold; color: #0084ff; }
    </style>
</head>
<body>
    <div class="card">
        <div class="avatar">
            ${groupAvatar ? `<img src="${groupAvatar}" alt="${groupName}">` : groupName.charAt(0).toUpperCase()}
        </div>
        <h1>${groupName}</h1>
        <p>You've been invited to join this secure group chat on <span class="logo">FreeTime</span>.</p>
        <a href="freetime://group/invite/${groupId}" class="btn">Join Group</a>
        <div class="footer">
            FreeTime Secure Chat<br>Private & Encrypted Communication
        </div>
    </div>
    <script>
        // Auto-redirect to deep link after a short delay if on mobile
        window.onload = function() {
            const isMobile = /Android|iPhone|iPad|iPod/i.test(navigator.userAgent);
            if (isMobile) {
                setTimeout(function() {
                    window.location.href = "freetime://group/invite/${groupId}";
                }, 1000);
            }
        };
    </script>
</body>
</html>`;
            return res.send(html);
        }

        res.json({
            success: true,
            group: {
                id: groupId,
                name: groupName,
                description: group.description,
                avatar: groupAvatar,
                memberCount: (group.members || []).length,
                createdAt: group.createdAt,
                isPublic: !group.isPrivate,
                creatorName: group.creatorName || 'Admin',
                code: joinCodeDoc ? joinCodeDoc.code : String(inviteCode || '')
            }
        });
    } catch (err) {
        console.error('Get group info by invite code error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/web/join', verifyToken, async (req, res) => {
    try {
        const { inviteCode } = req.body;
        if (!inviteCode) {
            return res.status(400).json({ error: 'Invite code is required' });
        }

        const userId = req.user.userId;

        const result = await joinGroupViaOneTimeCode(inviteCode, userId);
        if (result.error) {
            return res.status(result.status).json({ error: result.error });
        }

        res.json({
            success: true,
            groupId: result.groupId,
            groupName: result.groupName,
            oneTimeCodeRedeemed: !result.alreadyMember,
            message: result.alreadyMember ? 'Already a member' : 'Joined the group'
        });
    } catch (err) {
        console.error('Web join error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/join/:code', verifyToken, async (req, res) => {
    try {
        const userId = req.user.userId;

        const result = await joinGroupViaOneTimeCode(req.params.code, userId);
        if (result.error) {
            return res.status(result.status).json({ error: result.error });
        }

        res.json({
            success: true,
            groupId: result.groupId,
            groupName: result.groupName,
            oneTimeCodeRedeemed: !result.alreadyMember,
            message: result.alreadyMember ? 'Already a member' : 'Joined the group'
        });
    } catch (err) {
        console.error('Join by code error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/groups/:groupId', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const userId = req.user.userId;

        const group = await dbConnection.collection('groups').findOne({
            $or: [{ id: groupId }, { groupId: groupId }]
        });

        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const isCreator = group.createdBy === userId;
        const members = group.members || [];
        const isLastMember = members.length <= 1 && members.some(m => {
            const memberId = typeof m === 'object' ? (m.userId || m.id) : m;
            return memberId === userId;
        });

        if (!isCreator && !isLastMember && req.user.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Only the group creator or the last member can delete this group' });
        }

        const memberIds = members.map(m => typeof m === 'object' ? m.userId : m);

        await dbConnection.collection('groups').deleteOne({
            $or: [{ id: groupId }, { groupId: groupId }]
        });

        await logEvent('group_deleted', `Group ${group.name} was deleted by ${userId}`, userId, {
            groupId: groupId,
            groupName: group.name
        });

        try {
            const io = global.socketIoServer || global.io || global.socketIoWebSocketServer;
            const deletedPayload = {
                groupId: groupId,
                deletedBy: userId,
                timestamp: new Date().getTime()
            };
            if (io) {
                io.emit('groupDeleted', deletedPayload);
                io.emit('group.deleted', deletedPayload);
            }

            const { broadcastToUsers } = require('../websocket/broadcast-utils.js');
            broadcastToUsers(global.wsClients, memberIds, 'groupDeleted', deletedPayload);
            broadcastToUsers(global.wsClients, memberIds, 'group.deleted', deletedPayload);
        } catch (e) {
            console.warn('Broadcast group deletion failed:', e.message);
        }

        res.json({
            success: true,
            message: 'Group deleted successfully'
        });
    } catch (err) {
        console.error('Delete group error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/:groupId/messages', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const { message, content, messageId: clientMessageId, timestamp: clientTimestamp, replyToMessageId, replyToUsername, replyToText, mediaShareMode, mediaId, mediaType, mediaName, mediaSize, stickerId, packId, stickerEmoji, encrypted, encryptionKey } = req.body;
        const userId = req.user.userId;
        const messageContent = String(message || content || '').trim();
        if (!messageContent) return res.status(400).json({ error: 'Message cannot be empty' });

        const group = await dbConnection.collection('groups').findOne({
            $or: [{ id: groupId }, { groupId: groupId }]
        });
        if (!group) return res.status(404).json({ error: 'Group not found' });
        const isMember = Array.isArray(group.members) && (
            group.members.includes(userId) ||
            group.members.some(m => (typeof m === 'object' && m.userId === userId))
        );
        if (!isMember) return res.status(403).json({ error: 'Not a member of this group' });

        const user = await dbConnection.collection('users').findOne({ id: userId });
        const dbMessageId = clientMessageId || `msg_${uuidv4()}`;
        const msgTimestamp = clientTimestamp || Date.now();

        const groupMessage = {
            id: dbMessageId,
            messageId: dbMessageId,
            groupId: group.id || groupId,
            senderId: userId,
            senderUsername: user?.username || 'Unknown',
            senderAvatar: user?.profile?.profileImageUrl || user?.avatar || null,
            content: messageContent,
            message: messageContent,
            status: 'delivered',
            timestamp: msgTimestamp,
            createdAt: msgTimestamp,
            isGroupMessage: true,
            replyToMessageId: replyToMessageId || null,
            replyToUsername: replyToUsername || null,
            replyToText: replyToText || null,
            mediaShareMode: mediaShareMode || 'protected',
            mediaId: mediaId || null,
            mediaType: mediaType || null,
            mediaName: mediaName || null,
            mediaSize: mediaSize || 0,
            stickerId: stickerId || null,
            packId: packId || null,
            stickerEmoji: stickerEmoji || null,
            encrypted: encrypted || false,
            encryptionKey: encryptionKey || null
        };

        const mediaRegex = /\[Media:\s*([^\|\]\s]+)/;
        const mediaMatch = messageContent.match(mediaRegex);
        if (mediaMatch && mediaMatch[1] && !mediaId) {
            groupMessage.mediaId = mediaMatch[1];
            const fileNamePart = messageContent.split('] ').slice(1).join('] ').trim();
            if (fileNamePart) {
                groupMessage.mediaName = fileNamePart;
                const extension = fileNamePart.split('.').pop()?.toLowerCase() || '';
                if (['jpg', 'jpeg', 'png', 'webp', 'gif', 'bmp'].includes(extension)) groupMessage.mediaType = 'image';
                else if (['mp4', 'mov', 'avi', 'mkv', 'webm', '3gp'].includes(extension)) groupMessage.mediaType = 'video';
                else if (['mp3', 'wav', 'ogg', 'aac', 'm4a'].includes(extension)) groupMessage.mediaType = 'audio';
                else groupMessage.mediaType = 'document';
            }
        }
        const stickerRegex = /\[Sticker:\s*([^\|\]\s]+)/;
        const stickerMatch = messageContent.match(stickerRegex);
        if (stickerMatch && stickerMatch[1] && !groupMessage.stickerId) {
            groupMessage.stickerId = stickerMatch[1];
        }

        const relayKey = messageRelay.keyForGroup(group.id || groupId);
        messageRelay.enqueue(relayKey, groupMessage);
        if (global.wsClients) {
            const { broadcastToGroup, EVENT_TYPES } = require('../websocket/broadcast-utils.js');
            const members = (group.members || []).filter(m => m).map(m => typeof m === 'object' ? (m.userId || m.id) : m);
            broadcastToGroup(global.wsClients, members, 'group.message.received', groupMessage, group.id || groupId);
            if (groupMessage.stickerId) {
                broadcastToGroup(global.wsClients, members, EVENT_TYPES.GROUP_MESSAGE_STICKER_SENT, groupMessage, group.id || groupId);
            }
        }
        if (messageRelay.isGroupConnected(group.id || groupId)) messageRelay.drain(relayKey);

        try {
            const members = (group.members || []).filter(m => m).map(m => typeof m === 'object' ? (m.userId || m.id) : m);
            if (pushNotificationManager) {
                for (const memberId of members) {
                    if (memberId === userId) continue;
                    pushNotificationManager.sendGroupMessageNotification(memberId, {
                        userId,
                        username: user?.username || 'Unknown',
                        displayName: user?.displayName || user?.username || 'Unknown'
                    }, {
                        id: group.id || groupId,
                        groupId: group.id || groupId,
                        name: group.name || 'Group',
                        groupName: group.name || 'Group'
                    }, messageContent).catch(err => console.warn(`[ GROUP MESSAGE] Failed to send to ${memberId}: ${err.message}`));
                }
            }
        } catch (fcmErr) {
            console.error(`[ GROUP MESSAGE] Notification error: ${fcmErr.message}`);
        }

        res.status(201).json({ ...groupMessage, success: true });
    } catch (err) {
        console.error('Send group message error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/groups/:groupId/messages', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const { limit = 50 } = req.query;
        const userId = req.user.userId;
        const group = await dbConnection.collection('groups').findOne({
            $or: [{ id: groupId }, { groupId: groupId }]
        });
        if (!group) return res.status(404).json({ error: 'Group not found' });
        const isMember = Array.isArray(group.members) && (
            group.members.includes(userId) ||
            group.members.some(m => (typeof m === 'object' && m.userId === userId))
        );
        if (!isMember) return res.status(403).json({ error: 'Not a member of this group' });

        const messages = messageRelay.take(
            messageRelay.keyForGroup(group.id || groupId),
            () => true,
            parseInt(limit) || 50
        ).map(msg => ({
            ...msg,
            _id: msg.id || msg.messageId,
            read: false,
            type: 'text',
            reactions: formatReactions(msg.reactions || []),
            senderDisplayName: msg.senderUsername || 'User'
        }));
        res.json({ success: true, messages, total: messages.length });
    } catch (err) {
        console.error('Get group messages error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/:groupId/clear-history-vote', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const userId = req.user.userId;

        const group = await dbConnection.collection('groups').findOne({
            $or: [{ id: groupId }, { groupId: groupId }]
        });

        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const isMember = Array.isArray(group.members) && (
            group.members.includes(userId) ||
            group.members.some(m => (typeof m === 'object' && m.userId === userId))
        );
        if (!isMember) {
            return res.status(403).json({ error: 'Only group members can vote' });
        }

        const existingVote = await dbConnection.collection('clearHistoryVotes').findOne({
            groupId: groupId,
            status: { $in: ['active', 'pending'] }
        });

        if (existingVote) {
            return res.status(400).json({
                error: 'A clear history vote is already in progress',
                voteId: existingVote.id
            });
        }

        const voteId = uuidv4();
        const vote = {
            id: voteId,
            groupId: groupId,
            groupName: group.name,
            initiatorId: userId,
            initiatorUsername: (await dbConnection.collection('users').findOne({ id: userId }, { projection: { username: 1 } }))?.username || 'Member',
            status: 'active',
            votes: { [userId]: 'yes' },
            voteCount: { yes: 1, no: 0 },
            memberCount: group.members.length,
            requiredVotes: Math.max(1, Math.floor(group.members.length / 2)),
            createdAt: new Date().toISOString(),
            expiresAt: new Date(Date.now() + 24 * 60 * 60 * 1000).toISOString()
        };

        await dbConnection.collection('clearHistoryVotes').insertOne(vote);

        const io = require('../websocket/socket-io-server').io;
        if (io) {
            io.to(`group:${groupId}`).emit('group.clearHistory.voteStarted', {
                voteId: voteId,
                groupId: groupId,
                initiatorUsername: vote.initiatorUsername,
                memberCount: vote.memberCount,
                requiredVotes: vote.requiredVotes,
                message: `${vote.initiatorUsername} started a vote to clear group history. ${vote.requiredVotes} votes needed.`,
                timestamp: new Date().toISOString()
            });
        }

        console.log(`[OK] Clear history vote initiated: ${voteId} in group ${groupId} (needs ${vote.requiredVotes} votes)`);

        res.json({
            success: true,
            voteId: voteId,
            message: `Vote started. ${vote.requiredVotes} votes required to clear history.`,
            requiredVotes: vote.requiredVotes,
            memberCount: vote.memberCount
        });
    } catch (err) {
        console.error('Clear history vote initiation error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/:groupId/clear-history-vote/:voteId/vote', verifyToken, async (req, res) => {
    try {
        const { groupId, voteId } = req.params;
        const { vote: voteChoice } = req.body;
        const userId = req.user.userId;

        if (!['yes', 'no'].includes(voteChoice)) {
            return res.status(400).json({ error: 'Vote must be "yes" or "no"' });
        }

        const vote = await dbConnection.collection('clearHistoryVotes').findOne({ id: voteId });
        if (!vote) {
            return res.status(404).json({ error: 'Vote not found' });
        }

        if (vote.status !== 'active') {
            return res.status(400).json({ error: 'This vote is no longer active' });
        }

        if (new Date() > new Date(vote.expiresAt)) {
            await dbConnection.collection('clearHistoryVotes').updateOne({ id: voteId }, { $set: { status: 'expired' } });
            return res.status(400).json({ error: 'This vote has expired' });
        }

        if (vote.votes[userId]) {
            return res.status(400).json({ error: 'You have already voted on this issue' });
        }

        const group = await dbConnection.collection('groups').findOne({ $or: [{ id: groupId }, { groupId: groupId }] });
        const isMember = Array.isArray(group.members) && (
            group.members.includes(userId) ||
            group.members.some(m => (typeof m === 'object' && m.userId === userId))
        );
        if (!isMember) {
            return res.status(403).json({ error: 'Only group members can vote' });
        }

        const memberUsername = (await dbConnection.collection('users').findOne({ id: userId }, { projection: { username: 1 } }))?.username || 'Member';
        const newVotes = { ...vote.votes, [userId]: voteChoice };
        const newVoteCount = {
            yes: Object.values(newVotes).filter(v => v === 'yes').length,
            no: Object.values(newVotes).filter(v => v === 'no').length
        };

        await dbConnection.collection('clearHistoryVotes').updateOne(
            { id: voteId },
            {
                $set: {
                    votes: newVotes,
                    voteCount: newVoteCount
                }
            }
        );

        let voteResult = null;
        if (newVoteCount.yes >= vote.requiredVotes) {
            voteResult = 'passed';
            await dbConnection.collection('clearHistoryVotes').updateOne({ id: voteId }, { $set: { status: 'passed' } });

            messageRelay.drain(messageRelay.keyForGroup(groupId));
            const deleteResult = { deletedCount: 0 };

            await dbConnection.collection('groups').updateOne(
                { $or: [{ id: groupId }, { groupId: groupId }] },
                { $set: { historyClearedAt: new Date().toISOString(), updatedAt: new Date().toISOString() } }
            );

            const clearPayload = {
                groupId: groupId,
                voteId: voteId,
                deletedBy: userId,
                deletedCount: deleteResult.deletedCount,
                title: 'Clear History Passed',
                timestamp: Date.now()
            };
            const io = require('../websocket/socket-io-server').io;
            if (io) {
                io.to(`group:${groupId}`).emit('group.clearHistory.passed', {
                    voteId: voteId,
                    groupId: groupId,
                    title: 'Clear History Passed',
                    body: `Clear history vote passed! ${deleteResult.deletedCount} messages removed.`,
                    deletedCount: deleteResult.deletedCount,
                    timestamp: new Date().toISOString()
                });
                // Clients only clear their local copy when they receive an
                // explicit history-deleted event. The vote event is a UI notice.
                io.to(`group:${groupId}`).emit('groupHistoryDeleted', clearPayload);
            }

            // Android and raw WebSocket clients do not always join the group
            // socket room, so fan the clear out to every member's user room too.
            try {
                const { broadcastToUsers } = require('../websocket/broadcast-utils.js');
                const clearGroup = await dbConnection.collection('groups').findOne({
                    $or: [{ id: groupId }, { groupId: groupId }]
                });
                const memberIds = (clearGroup?.members || []).map(function (m) {
                    return typeof m === 'object' ? (m.userId || m.id || '') : m;
                }).filter(Boolean);
                if (memberIds.length) {
                    broadcastToUsers(global.wsClients, memberIds, 'groupHistoryDeleted', clearPayload);
                }
            } catch (eventErr) {
                console.warn('Could not broadcast group history clear:', eventErr.message);
            }

            console.log(`[OK] Clear history vote PASSED: ${voteId} - cleared ${deleteResult.deletedCount} messages`);
            await logEvent('group_history_voted_clear', `Group ${groupId} cleared chat history via democratic vote (${newVoteCount.yes}/${vote.memberCount} votes)`, userId);
        } else if (newVoteCount.no >= vote.requiredVotes || (newVoteCount.no + newVoteCount.yes >= vote.memberCount && newVoteCount.yes < vote.requiredVotes)) {
            voteResult = 'failed';
            await dbConnection.collection('clearHistoryVotes').updateOne({ id: voteId }, { $set: { status: 'failed' } });

            const io = require('../websocket/socket-io-server').io;
            if (io) {
                io.to(`group:${groupId}`).emit('group.clearHistory.failed', {
                    voteId: voteId,
                    groupId: groupId,
                    yesVotes: newVoteCount.yes,
                    noVotes: newVoteCount.no,
                    message: `Clear history vote failed. (${newVoteCount.yes} yes, ${newVoteCount.no} no)`,
                    timestamp: new Date().toISOString()
                });
            }

            console.log(`[INFO] Clear history vote FAILED: ${voteId} - insufficient votes`);
        } else {
            const io = require('../websocket/socket-io-server').io;
            if (io) {
                io.to(`group:${groupId}`).emit('group.clearHistory.voteUpdated', {
                    voteId: voteId,
                    groupId: groupId,
                    yesVotes: newVoteCount.yes,
                    noVotes: newVoteCount.no,
                    requiredVotes: vote.requiredVotes,
                    voterUsername: memberUsername,
                    voterChoice: voteChoice,
                    message: `${memberUsername} voted to ${voteChoice === 'yes' ? 'clear' : 'keep'} history. (${newVoteCount.yes}/${vote.requiredVotes} votes needed)`,
                    timestamp: new Date().toISOString()
                });
            }
        }

        res.json({
            success: true,
            voteRecorded: true,
            yesVotes: newVoteCount.yes,
            noVotes: newVoteCount.no,
            requiredVotes: vote.requiredVotes,
            result: voteResult,
            message: voteResult ? `Vote ${voteResult}!` : 'Vote recorded. Vote in progress...'
        });
    } catch (err) {
        console.error('Clear history vote error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/groups/:groupId/messages', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const userId = req.user.userId;

        const group = await dbConnection.collection('groups').findOne({
            $or: [{ id: groupId }, { groupId: groupId }]
        });

        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const isClearAdmin =
            (Array.isArray(group.adminIds) && (group.adminIds.includes(userId) || group.adminIds.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            (Array.isArray(group.admins) && (group.admins.includes(userId) || group.admins.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            group.createdBy === userId;
        if (!isClearAdmin && req.user.role !== 'ADMIN') {
            return res.status(403).json({ error: 'Only group admins can clear chat history' });
        }

        messageRelay.drain(messageRelay.keyForGroup(groupId));
        const result = { deletedCount: 0 };

        await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }] },
            { $set: { historyClearedAt: new Date().toISOString(), updatedAt: new Date().toISOString() } }
        );

        await logEvent('group_history_deleted', `Group history for ${groupId} cleared by ${userId}`, userId);

        if (global.socketIoServer) {
            global.socketIoServer.emit('groupHistoryDeleted', {
                groupId: groupId,
                deletedBy: userId,
                title: 'Clear History Passed',
                timestamp: new Date().getTime()
            });
        }

        res.json({
            success: true,
            deletedCount: result.deletedCount
        });
    } catch (err) {
        console.error('Delete group history error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/groups/:groupId/admins/:memberId', verifyToken, async (req, res) => {
    try {
        const { groupId, memberId } = req.params;
        const userId = req.user.userId;

        const group = await dbConnection.collection('groups').findOne({ $or: [{ id: groupId }, { groupId: groupId }] });
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const creatorId = group.createdBy || group.creatorId || group.ownerId;
        const isPromoteAdmin =
            (Array.isArray(group.adminIds) && (group.adminIds.includes(userId) || group.adminIds.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            (Array.isArray(group.admins) && (group.admins.includes(userId) || group.admins.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            creatorId === userId;
        if (!isPromoteAdmin) {
            return res.status(403).json({ error: 'Only group admins can manage group admins' });
        }

        const member = group.members.find(m => m.userId === memberId);
        if (!member) {
            return res.status(404).json({ error: 'Member not found in group' });
        }

        const allAdminIds = new Set([
            ...(Array.isArray(group.adminIds) ? group.adminIds.filter(a => typeof a === 'string') : []),
            ...(Array.isArray(group.admins) ? group.admins.filter(a => typeof a === 'string') : []),
            creatorId
        ].filter(Boolean));
        if (allAdminIds.has(memberId)) {
            return res.status(409).json({ error: 'Member is already a group admin' });
        }

        await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }] },
            {
                $addToSet: { adminIds: memberId, admins: memberId },
                $set: { updatedAt: new Date().toISOString() }
            }
        );

        await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }], 'members.userId': memberId },
            { $set: { 'members.$.isAdmin': true } }
        );

        await logEvent('group_admin_promoted', `Member ${memberId} promoted to admin in group ${group.name} (GROUP-ONLY, not system admin)`, userId);

        const promotedUser = await dbConnection.collection('users').findOne({ id: memberId }, { projection: { username: 1, displayName: 1 } });
        const promotedUsername = promotedUser?.username || 'Member';
        const promotedDisplayName = promotedUser?.displayName || promotedUsername;
        if (global.socketIoServer) {
            global.socketIoServer.to(`group:${groupId}`).emit('group.member.promoted', {
                groupId: groupId,
                userId: memberId,
                username: promotedUsername,
                promotedBy: userId,
                timestamp: new Date().toISOString()
            });
        }

        try {
            const groupName = group.name || 'Group';
            await sendPushNotification(memberId, {
                notification: {
                    title: 'Promoted to Admin',
                    body: `You were promoted to admin in "${groupName}"`,
                    sound: 'default'
                },
                data: {
                    type: 'group.member.promoted',
                    groupId: groupId,
                    groupName: groupName,
                    userId: memberId,
                    username: promotedDisplayName,
                    promotedBy: userId
                }
            });
        } catch (fcmErr) {
            console.error(`[FCM] Group member promoted notification error: ${fcmErr.message}`);
        }

        res.json({
            success: true,
            message: 'Member promoted to group admin (group-only privilege)',
            groupId: group.id || groupId,
            memberId: memberId,
            isGroupAdminOnly: true,
            isSystemAdminUnaffected: true
        });
    } catch (err) {
        console.error('Promote admin error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/groups/:groupId/admins/:memberId', verifyToken, async (req, res) => {
    try {
        const { groupId, memberId } = req.params;
        const userId = req.user.userId;

        const group = await dbConnection.collection('groups').findOne({ $or: [{ id: groupId }, { groupId: groupId }] });
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const creatorId = group.createdBy || group.creatorId || group.ownerId;
        const isDemoteAdmin =
            (Array.isArray(group.adminIds) && (group.adminIds.includes(userId) || group.adminIds.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            (Array.isArray(group.admins) && (group.admins.includes(userId) || group.admins.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            creatorId === userId;
        if (!isDemoteAdmin) {
            return res.status(403).json({ error: 'Only group admins can manage group admins' });
        }

        const allAdminIds = new Set([
            ...(Array.isArray(group.adminIds) ? group.adminIds.filter(a => typeof a === 'string') : []),
            ...(Array.isArray(group.admins) ? group.admins.filter(a => typeof a === 'string') : []),
            creatorId
        ].filter(Boolean));
        const allObjectAdmins = [
            ...(Array.isArray(group.adminIds) ? group.adminIds.filter(a => a && typeof a === 'object') : []),
            ...(Array.isArray(group.admins) ? group.admins.filter(a => a && typeof a === 'object') : [])
        ];
        const isTargetAdmin = allAdminIds.has(memberId) || allObjectAdmins.some(a => a.userId === memberId || a.id === memberId);
        if (!isTargetAdmin) {
            return res.status(400).json({ error: 'Target member is not a group admin' });
        }

        const isRequesterCreator = creatorId === userId;
        const isDemotingCreator = creatorId === memberId;
        const isDemotingSelf = userId === memberId;

        if (isDemotingSelf) {
            return res.status(400).json({ error: 'Cannot demote yourself' });
        }

        if (isDemotingCreator) {
            return res.status(403).json({ error: 'Cannot demote the group creator' });
        }

        const adminCount = allAdminIds.size;
        if (adminCount <= 1 && isTargetAdmin) {
            return res.status(400).json({ error: 'Cannot remove last group admin' });
        }

        await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }] },
            {
                $pull: {
                    adminIds: { $in: [memberId, { userId: memberId }] },
                    admins: { $in: [memberId, { userId: memberId }] }
                },
                $set: { updatedAt: new Date().toISOString() }
            }
        );

        await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }], 'members.userId': memberId },
            { $set: { 'members.$.isAdmin': false } }
        );

        await logEvent('group_admin_demoted', `Member ${memberId} demoted by admin ${userId} in group ${group.name}`, userId);

        const demotedUser = await dbConnection.collection('users').findOne({ id: memberId }, { projection: { username: 1 } });
        const demotedUsername = demotedUser?.username || 'Member';
        if (global.socketIoServer) {
            global.socketIoServer.to(`group:${groupId}`).emit('group.member.demoted', {
                groupId: groupId,
                userId: memberId,
                username: demotedUsername,
                demotedBy: userId,
                timestamp: new Date().toISOString()
            });
        }

        res.json({
            success: true,
            message: 'Admin privileges removed (group-only)',
            groupId: group.id || groupId,
            memberId: memberId,
            isGroupAdminOnly: true,
            isSystemAdminUnaffected: true
        });
    } catch (err) {
        console.error('Demote admin error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.post('/api/groups/:groupId/picture', verifyToken, upload.single('picture'), async (req, res) => {
    try {
        const { groupId } = req.params;
        const userId = req.user.userId;

        console.log(`[DEBUG] Picture upload request: groupId=${groupId}, userId=${userId}, hasFile=${!!req.file}`);

        const group = await dbConnection.collection('groups').findOne({ $or: [{ id: groupId }, { groupId: groupId }] });
        if (!group) {
            console.error(`[ERROR] Group not found: ${groupId}`);
            return res.status(404).json({ error: 'Group not found' });
        }

        const isPictureUploadAdmin =
            (Array.isArray(group.adminIds) && (group.adminIds.includes(userId) || group.adminIds.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            (Array.isArray(group.admins) && (group.admins.includes(userId) || group.admins.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            group.createdBy === userId;

        if (!isPictureUploadAdmin) {
            console.error(`[ERROR] User ${userId} is not admin of group ${groupId}. group.adminIds:`, group.adminIds, 'group.admins:', group.admins);
            return res.status(403).json({ error: 'Only group admins can upload group pictures' });
        }

        if (!req.file) {
            console.error(`[ERROR] No file provided in picture upload for group ${groupId}`);
            return res.status(400).json({ error: 'No image file provided' });
        }

        console.log(`[DEBUG] Uploading file: ${req.file.originalname} (${req.file.size} bytes)`);

        let fileBuffer = req.file.buffer;
        if (!fileBuffer && req.file.path) {
            console.log(`[GROUP PICTURE] Reading file from disk: ${req.file.path}`);
            fileBuffer = fs.readFileSync(req.file.path);
        }

        if (!fileBuffer) {
            console.error(`[GROUP PICTURE] ERROR - No file data available. Path: ${req.file.path}`);
            return res.status(500).json({ error: 'File data not available' });
        }

        const gridfs = initializeGridFSHandler();
        const fileInfo = await gridfs.uploadFile(
            fileBuffer,
            `group_${groupId}_${Date.now()}`,
            {
                groupId: groupId,
                uploadedBy: userId,
                originalName: req.file.originalname
            }
        );

        console.log(`[DEBUG] File uploaded to GridFS: ${fileInfo.fileId}`);

        if (group.profilePictureFileId) {
            try {
                await gridfs.deleteFile(group.profilePictureFileId);
                console.log(`[OK] Old group picture deleted: ${group.profilePictureFileId}`);
            } catch (delErr) {
                console.warn('[WARN] Could not delete old group picture:', delErr.message);
            }
        }

        const updateResult = await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }] },
            {
                $set: {
                    profilePictureFileId: fileInfo.fileId.toString(),
                    profilePictureUrl: `/api/groups/${groupId}/picture`,
                    profilePictureUpdatedAt: new Date().toISOString(),
                    updatedAt: new Date().toISOString()
                }
            }
        );

        console.log(`[DEBUG] Group updated. Matched: ${updateResult.matchedCount}, Modified: ${updateResult.modifiedCount}`);

        const io = require('../websocket/socket-io-server').io;
        if (io) {
            io.to(`group:${groupId}`).emit('group:pictureUpdated', {
                groupId: groupId,
                pictureUrl: `/api/groups/${groupId}/picture`,
                updatedBy: userId,
                updatedAt: new Date().toISOString()
            });
        }

        console.log(`[OK] Group picture uploaded: ${groupId}`);
        res.json({
            success: true,
            message: 'Group picture updated successfully',
            pictureUrl: `/api/groups/${groupId}/picture`,
            fileId: fileInfo.fileId.toString()
        });

    } catch (err) {
        console.error('Upload group picture error:', err);
        console.error('Stack trace:', err.stack);
        res.status(500).json({ error: err.message });
    }
});

app.get('/api/groups/:groupId/picture', async (req, res) => {
    try {
        const { groupId } = req.params;

        const group = await dbConnection.collection('groups').findOne({ $or: [{ id: groupId }, { groupId: groupId }] });
        if (!group || !group.profilePictureFileId) {
            return res.status(404).json({ error: 'Group picture not found' });
        }

        const gridfs = initializeGridFSHandler();
        const fileBuffer = await gridfs.downloadFile(group.profilePictureFileId);

        res.setHeader('Cache-Control', 'public, max-age=604800');
        res.setHeader('Content-Type', 'image/jpeg');
        res.send(fileBuffer);

        console.log(`[OK] Group picture downloaded: ${groupId}`);

    } catch (err) {
        console.error('Download group picture error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/groups/:groupId/name', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const { name } = req.body;
        const userId = req.user.userId;

        if (!name || name.trim().length === 0) {
            return res.status(400).json({ error: 'Group name cannot be empty' });
        }
        if (name.length > 100) {
            return res.status(400).json({ error: 'Group name too long (max 100 characters)' });
        }

        const group = await dbConnection.collection('groups').findOne({
            $or: [{ id: groupId }, { groupId: groupId }]
        });
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const isNameAdmin =
            (Array.isArray(group.admins) && (group.admins.includes(userId) || group.admins.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            (Array.isArray(group.adminIds) && (group.adminIds.includes(userId) || group.adminIds.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            group.createdBy === userId;
        if (!isNameAdmin) {
            return res.status(403).json({ error: 'Only group admins can change group name' });
        }

        await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }] },
            {
                $set: {
                    name: name.trim(),
                    groupName: name.trim(),
                    updatedAt: new Date().toISOString(),
                    updatedBy: userId
                }
            }
        );

        const io = require('../websocket/socket-io-server').io;
        if (io) {
            io.to(`group:${groupId}`).emit('group:nameUpdated', {
                groupId: groupId,
                name: name.trim(),
                updatedBy: userId,
                updatedAt: new Date().toISOString()
            });
        }

        console.log(`[OK] Group name updated: ${groupId} -> ${name}`);
        res.json({
            success: true,
            message: 'Group name updated successfully',
            name: name.trim(),
            groupId: groupId
        });

    } catch (err) {
        console.error('Update group name error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.put('/api/groups/:groupId', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const { name, description, isPrivate } = req.body;
        const userId = req.user.userId;

        const group = await dbConnection.collection('groups').findOne({
            $or: [{ id: groupId }, { groupId: groupId }]
        });
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const members = Array.isArray(group.members) ? group.members : [];
        const isMember = members.some(m => m && (typeof m === 'object' ? (m.userId || m.id) : m) === userId);

        const adminIds = Array.isArray(group.adminIds) ? group.adminIds : (Array.isArray(group.admins) ? group.admins : []);
        const isAdmin = adminIds.some(a => a && (typeof a === 'object' ? (a.userId || a.id) : a) === userId);
        const isOwner = group.createdBy === userId || group.ownerId === userId;

        if (!isMember && !isAdmin && !isOwner) {
            return res.status(403).json({ error: 'Not a member of this group' });
        }

        const hasAdminRights = isAdmin || isOwner;

        const updateObj = { updatedAt: new Date() };
        const eventObj = { groupId: groupId, updatedBy: userId, updatedAt: new Date().getTime() };

        if (name !== undefined && name !== group.name && name !== group.groupName) {
            if (!hasAdminRights) {
                return res.status(403).json({ error: 'Only group admins can change the group name' });
            }
            if (!name || name.trim().length === 0) {
                return res.status(400).json({ error: 'Group name cannot be empty' });
            }
            if (name.length > 100) {
                return res.status(400).json({ error: 'Group name too long (max 100 characters)' });
            }
            updateObj.name = name.trim();
            updateObj.groupName = name.trim();
            eventObj.name = name.trim();
        }

        if (description !== undefined && description !== group.description) {
            if (description && description.length > 500) {
                return res.status(400).json({ error: 'Group description too long (max 500 characters)' });
            }
            updateObj.description = description ? description.trim() : '';
            eventObj.description = updateObj.description;
        }

        if (isPrivate !== undefined && isPrivate !== group.isPrivate) {
            if (!hasAdminRights) {
                return res.status(403).json({ error: 'Only group admins can change group privacy settings' });
            }
            updateObj.isPrivate = !!isPrivate;
            eventObj.isPrivate = !!isPrivate;
        }

        if (Object.keys(updateObj).length <= 1) {
            return res.json({
                success: true,
                message: 'No changes detected',
                groupId: groupId
            });
        }

        const updateResult = await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }] },
            { $set: updateObj }
        );

        if (updateResult.matchedCount === 0) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const io = require('../websocket/socket-io-server').io;
        if (io) {
            const broadcastObj = {
                groupId: groupId,
                id: groupId,
                name: name !== undefined ? name.trim() : group.name,
                description: description !== undefined ? description.trim() : group.description,
                isPrivate: isPrivate !== undefined ? isPrivate : group.isPrivate,
                updatedBy: userId,
                updatedAt: new Date().getTime(),
                ...eventObj
            };
            io.to(`group:${groupId}`).emit('group:updated', broadcastObj);
            io.to(`group:${groupId}`).emit('group.updated', broadcastObj);
        }

        try {
            const memberIds = (group.members || [])
                .filter(m => m != null)
                .map(m => typeof m === 'object' ? (m.userId || m.id) : m)
                .filter(Boolean)
                .filter(id => id !== userId);

            const updater = await dbConnection.collection('users').findOne({ id: userId }, { projection: { username: 1, displayName: 1 } });
            const updaterName = updater?.displayName || updater?.username || 'Someone';
            const groupNameFinal = broadcastObj.name || group.name;

            for (const memberId of memberIds) {
                await sendPushNotification(memberId, {
                    notification: {
                        title: 'Group Updated',
                        body: `${updaterName} updated "${groupNameFinal}"`,
                        sound: 'default'
                    },
                    data: {
                        type: 'groupUpdated',
                        groupId: groupId,
                        groupName: groupNameFinal,
                        updatedBy: userId,
                        updatedByName: updaterName
                    }
                });
            }
        } catch (fcmErr) {
            console.error(`[FCM] Group update notification error: ${fcmErr.message}`);
        }

        console.log(`[OK] Group updated: ${groupId}`, updateObj);
        res.json({
            success: true,
            message: 'Group updated successfully',
            groupId: groupId,
            ...eventObj
        });

    } catch (err) {
        console.error('Update group error:', err);
        res.status(500).json({ error: err.message });
    }
});

app.delete('/api/groups/:groupId/picture', verifyToken, async (req, res) => {
    try {
        const { groupId } = req.params;
        const userId = req.user.userId;

        const group = await dbConnection.collection('groups').findOne({ $or: [{ id: groupId }, { groupId: groupId }] });
        if (!group) {
            return res.status(404).json({ error: 'Group not found' });
        }

        const isPicDeleteAdmin =
            (Array.isArray(group.adminIds) && (group.adminIds.includes(userId) || group.adminIds.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            (Array.isArray(group.admins) && (group.admins.includes(userId) || group.admins.some(a => a && typeof a === 'object' && (a.userId === userId || a.id === userId)))) ||
            group.createdBy === userId;
        if (!isPicDeleteAdmin) {
            return res.status(403).json({ error: 'Only group admins can delete group pictures' });
        }

        if (group.profilePictureFileId) {
            const gridfs = initializeGridFSHandler();
            await gridfs.deleteFile(group.profilePictureFileId);
            console.log(`[OK] Group picture deleted from GridFS: ${group.profilePictureFileId}`);
        }

        await dbConnection.collection('groups').updateOne(
            { $or: [{ id: groupId }, { groupId: groupId }] },
            {
                $unset: {
                    profilePictureFileId: 1,
                    profilePictureUrl: 1,
                    profilePictureUpdatedAt: 1
                },
                $set: { updatedAt: new Date().toISOString() }
            }
        );

        const io = require('../websocket/socket-io-server').io;
        if (io) {
            io.to(`group:${groupId}`).emit('group:pictureRemoved', {
                groupId: groupId,
                removedBy: userId,
                removedAt: new Date().toISOString()
            });
        }

        console.log(`[OK] Group picture removed: ${groupId}`);
        res.json({
            success: true,
            message: 'Group picture removed successfully'
        });

    } catch (err) {
        console.error('Delete group picture error:', err);
        res.status(500).json({ error: err.message });
    }
});

// ---------------------------------------------------------------------------
// Android releases
//
// Android updates are distributed through GitHub Releases. The app checks
// https://api.github.com/repos/<owner>/<repo>/releases/latest and shows an
// "outdated" badge when the installed version is older than the newest
// release. This redirect gives the website and documentation a stable link
// that always points at the current APK, so a new release needs no server
// redeploy.
// ---------------------------------------------------------------------------
const GITHUB_REPO = 'coderguy787/FreeTime';
const GITHUB_LATEST_RELEASE_URL = `https://api.github.com/repos/${GITHUB_REPO}/releases/latest`;
const GITHUB_RELEASE_CACHE_MS = 60 * 60 * 1000;
let androidReleaseCache = { apkUrl: null, releaseUrl: null, version: null, checkedAt: 0 };

async function resolveLatestAndroidRelease() {
    const now = Date.now();
    if (androidReleaseCache.checkedAt && now - androidReleaseCache.checkedAt < GITHUB_RELEASE_CACHE_MS) {
        return androidReleaseCache;
    }

    try {
        const response = await fetch(GITHUB_LATEST_RELEASE_URL, {
            headers: {
                'Accept': 'application/vnd.github+json',
                'User-Agent': 'FreeTime-Master-Server'
            },
            signal: typeof AbortSignal !== 'undefined' && typeof AbortSignal.timeout === 'function'
                ? AbortSignal.timeout(10000)
                : undefined
        });
        if (!response.ok) {
            console.warn(`[ANDROID_RELEASE] GitHub returned HTTP ${response.status}`);
            return androidReleaseCache;
        }

        const release = await response.json();
        const tag = typeof release.tag_name === 'string' ? release.tag_name : '';
        const version = tag.replace(/^v/i, '');
        const assets = Array.isArray(release.assets) ? release.assets : [];
        const expectedApkName = `FreeTimeApp-v${version}.apk`.toLowerCase();
        const apk = assets.find(asset =>
            typeof asset.name === 'string' &&
            asset.name.toLowerCase().endsWith('.apk') &&
            version &&
            asset.name.toLowerCase() === expectedApkName
        ) || assets.find(asset =>
            typeof asset.name === 'string' &&
            asset.name.toLowerCase().endsWith('.apk') &&
            version &&
            asset.name.includes(version)
        ) || assets.find(asset =>
            typeof asset.name === 'string' && asset.name.toLowerCase().endsWith('.apk')
        );

        androidReleaseCache = {
            apkUrl: apk && apk.browser_download_url ? apk.browser_download_url : null,
            releaseUrl: typeof release.html_url === 'string' ? release.html_url : null,
            version,
            checkedAt: now
        };
        return androidReleaseCache;
    } catch (err) {
        console.warn('[ANDROID_RELEASE] Could not read latest GitHub release:', err.message);
        return androidReleaseCache;
    }
}

app.get('/download/android', async (req, res) => {
    const release = await resolveLatestAndroidRelease();
    if (release.apkUrl) {
        return res.redirect(302, release.apkUrl);
    }
    if (release.releaseUrl) {
        return res.redirect(302, release.releaseUrl);
    }
    res.redirect(302, `https://github.com/${GITHUB_REPO}/releases`);
});

process.on('SIGTERM', () => gracefulShutdown('SIGTERM'));
process.on('SIGINT', () => gracefulShutdown('SIGINT'));

process.on('uncaughtException', (err) => {
    console.error('[ERROR] Uncaught Exception:', err);
    logEvent('error', `Uncaught exception: ${err.message}`);
    gracefulShutdown('uncaughtException');
});

process.on('unhandledRejection', (reason, promise) => {
    console.error('[ERROR] Unhandled Rejection at:', promise, 'reason:', reason);
    logEvent('error', `Unhandled rejection: ${reason}`);
});
