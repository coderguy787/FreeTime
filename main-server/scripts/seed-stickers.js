// Seed the "FreeTime Mascots" sticker pack from the local WebP assets.
// Safe to re-run: stickers and the pack are upserted by id and GridFS files are
// only uploaded when they are missing. Runs directly from the CLI or through
// the authenticated admin-panel action; it is never executed at startup.
const fs = require('fs');
const path = require('path');

require('dotenv').config({ path: path.join(__dirname, '../config/.env') });

const DatabaseConnectionManager = require('../utils/database-connection-manager');
const GridFSHandler = require('../utils/gridfs-handler');

const DEFAULT_MONGODB_HOST = process.env.MONGODB_HOST || '127.0.0.1';
const DEFAULT_MONGODB_PORT = process.env.PORT_MONGODB || '27017';
const DEFAULT_MONGODB_USER = process.env.MONGODB_USER || 'admin';
const DEFAULT_MONGODB_PASSWORD = process.env.MONGODB_PASSWORD || 'change_me';
const DEFAULT_MONGODB_DB = 'freetime';

const MONGODB_URI = process.env.MONGODB_URI ||
    `mongodb://${DEFAULT_MONGODB_USER}:${DEFAULT_MONGODB_PASSWORD}@${DEFAULT_MONGODB_HOST}:${DEFAULT_MONGODB_PORT}/${DEFAULT_MONGODB_DB}?authSource=admin&retryWrites=true&w=majority`;
const BASE_SERVER_URL = (process.env.MAIN_SERVER_URL || 'https://freetime.app').trimEnd('/');
const ASSETS_DIR = path.join(__dirname, '../assets/stickers/freetime');

async function seedStickers({ baseServerUrl = BASE_SERVER_URL } = {}) {
    const manifestPath = path.join(ASSETS_DIR, 'manifest.json');
    if (!fs.existsSync(manifestPath)) {
        throw new Error(`Sticker manifest not found: ${manifestPath}`);
    }

    const manifest = JSON.parse(fs.readFileSync(manifestPath, 'utf8'));
    const packInfo = manifest.pack || {};
    const packId = packInfo.id || 'freetime-mascots';
    const stickerEntries = Array.isArray(manifest.stickers) ? manifest.stickers : [];
    if (stickerEntries.length === 0) {
        throw new Error('No stickers listed in manifest.json');
    }

    console.log(`[SEED] Connecting to MongoDB (${process.env.MONGODB_URI ? 'MONGODB_URI' : 'env host/port'})...`);
    const dbManager = new DatabaseConnectionManager(MONGODB_URI, {
        maxRetries: 2,
        enableHealthCheck: false
    });

    try {
        await dbManager.initialize();
        const db = dbManager.getDatabase();
        const gridfs = new GridFSHandler(db);
        const stickerPacksCol = db.collection('stickerPacks');
        const stickersCol = db.collection('stickers');
        const now = new Date();
        const stickerIds = [];

        for (const entry of stickerEntries) {
            if (!entry.file) {
                console.warn('[SEED] Skipping sticker without a file name');
                continue;
            }

            const filePath = path.join(ASSETS_DIR, entry.file);
            if (!fs.existsSync(filePath)) {
                console.warn(`[SEED] Missing asset, skipping: ${filePath}`);
                continue;
            }

            const stickerId = entry.id || path.basename(entry.file).replace(/\.[^.]+$/, '');
            const existing = await stickersCol.findOne({ id: stickerId });
            const previousFileId = existing?.mediaId || existing?.gridfsId;
            let fileId = previousFileId;

            let fileInfo = fileId ? await gridfs.getFileInfo(String(fileId)) : null;
            if (!fileInfo) {
                const buffer = fs.readFileSync(filePath);
                const uploaded = await gridfs.uploadFile(buffer, stickerId, {
                    kind: 'sticker',
                    packId: packId,
                    stickerId: stickerId,
                    mimeType: 'image/webp',
                    source: 'freetime-mascots-seed'
                });
                fileId = String(uploaded.fileId);
                console.log(`[SEED] Uploaded ${entry.file} as GridFS file ${fileId}`);

                if (previousFileId && String(previousFileId) !== String(fileId)) {
                    try {
                        await gridfs.deleteFile(previousFileId);
                    } catch (deleteErr) {
                        console.warn(`[SEED] Could not remove old GridFS file: ${deleteErr.message}`);
                    }
                }
            } else {
                console.log(`[SEED] Reusing existing GridFS file ${fileId} for ${stickerId}`);
            }

            const stickerDoc = {
                id: stickerId,
                packId: packId,
                mediaId: String(fileId),
                gridfsId: fileId,
                emoji: entry.emoji || '',
                keywords: Array.isArray(entry.keywords) ? entry.keywords : [],
                mimeType: 'image/webp',
                width: entry.width || null,
                height: entry.height || null,
                updatedAt: now
            };

            await stickersCol.updateOne(
                { id: stickerId },
                { $set: stickerDoc, $setOnInsert: { createdAt: now } },
                { upsert: true }
            );
            stickerIds.push(stickerId);
        }

        if (stickerIds.length === 0) {
            console.warn('[SEED] No stickers were seeded; pack was not modified');
            return;
        }

        const existingPack = await stickerPacksCol.findOne({ id: packId });
        await stickerPacksCol.updateOne(
            { id: packId },
            {
                $set: {
                    name: packInfo.name || 'FreeTime Mascots',
                    publisher: packInfo.publisher || 'FreeTime',
                    description: packInfo.description || '',
                    coverUrl: existingPack?.coverUrl || `${baseServerUrl}/api/stickers/${stickerIds[0]}/download`,
                    isActive: true,
                    updatedAt: now
                },
                $setOnInsert: { stickerIds: [], createdAt: now }
            },
            { upsert: true }
        );

        for (const stickerId of stickerIds) {
            await stickerPacksCol.updateOne({ id: packId }, { $addToSet: { stickerIds: stickerId } });
        }

        console.log(`[SEED] Done. Pack "${packId}" contains ${stickerIds.length} sticker(s): ${stickerIds.join(', ')}`);
        return { packId, stickerIds };
    } finally {
        await dbManager.shutdown();
    }
}

if (require.main === module) {
    seedStickers()
        .then(() => process.exit(0))
        .catch(err => {
            console.error('[SEED] Failed to seed stickers:', err.message);
            process.exitCode = 1;
        });
}

module.exports = { seedStickers };
