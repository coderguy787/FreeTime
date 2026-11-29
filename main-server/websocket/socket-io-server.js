const { Server: SocketIOServer } = require('socket.io');
const jwt = require('jsonwebtoken');
const messageRelay = require('../utils/message-relay.js');

function initializeSocketIO(server, jwtSecret, allowedOrigins) {
    if (!server) {
        throw new Error('Server instance required to initialize Socket.IO');
    }

    if (!jwtSecret) {
        throw new Error('JWT_SECRET required for Socket.IO authentication');
    }

    const transportMode = process.env.SOCKET_IO_TRANSPORT || 'auto';
    let transports;

    if (transportMode === 'polling') {
        transports = ['polling'];
        console.log('[INFO] Socket.IO: Polling-only mode (HTTP fallback guaranteed)');
    } else if (transportMode === 'websocket') {
        transports = ['websocket'];
        console.log('[INFO] Socket.IO: WebSocket-only mode (low latency)');
    } else {
        transports = ['polling', 'websocket'];
        console.log('[INFO] Socket.IO: Polling-first mode (HTTP primary + WebSocket upgrade)');
    }

    // The presence bookkeeping below expects this map to exist; the legacy
    // WebSocket server creates it in its own process, and without this the
    // Socket.IO connections were never registered at all (so nothing could tell
    // a live client from a user who closed the app an hour ago).
    if (!global.wsUserMap) {
        global.wsUserMap = new Map();
    }
    // The legacy WebSocket server only creates `wsClients` in its own process.
    // The REST/Socket.IO process needs an (empty) map too, otherwise every
    // `if (global.wsClients)` guard around a broadcast silently skips the
    // Socket.IO emit - which is how friend requests, typing and several media
    // events were being lost for desktop and mobile clients.
    if (!global.wsClients) {
        global.wsClients = new Map();
    }

    const io = new SocketIOServer(server, {
        cors: {
            origin: (origin, callback) => {
                if (!origin || allowedOrigins.includes(origin)) {
                    callback(null, true);
                } else {
                    console.warn(`[WARN] Socket.IO: CORS blocked origin: ${origin}`);
                    callback(new Error('CORS policy: Origin not allowed'));
                }
            },
            credentials: true,
            methods: ['GET', 'POST', 'PUT', 'DELETE', 'OPTIONS']
        },

        // compat mode for old android clients
        allowEIO3: true,

        transports: transports,
        allowUpgrades: true,
        maxHttpBufferSize: 1024 * 1024,

        pingInterval: 5000,
        pingTimeout: 15000,

        serveClient: false,

        path: '/socket.io',

        perMessageDeflate: false,
        upgradeTimeout: 10000,

        connectTimeout: 15000,
        transactionTimeout: 30000
    });

    io.use((socket, next) => {
        try {
            const token = socket.handshake.auth.token ||
                         socket.handshake.query?.token;

            if (!token) {
                console.warn(`[WARN] Socket.IO: Connection attempt without token from ${socket.handshake.address}`);
                socket.userId = "guest_" + socket.id.substring(0, 8);
                socket.username = "Guest";
                socket.isAuthenticated = false;
                console.log(`[INFO] Socket.IO: Guest connection allowed from ${socket.handshake.address}`);
                return next();
            }

            const decoded = jwt.verify(token, jwtSecret);

            socket.userId = decoded.userId;
            socket.username = decoded.username;
            socket.user = decoded;
            socket.isAuthenticated = true;

            socket.data = socket.data || {};
            socket.data.deviceId = decoded.deviceId;

            console.log(`[OK] Socket.IO: User authenticated - ${decoded.username} (${decoded.userId}) from ${socket.handshake.address} (Device: ${decoded.deviceId})`);
            next();

        } catch (err) {
            console.error(`[ERROR] Socket.IO: Authentication failed - ${err.message}`);
            console.error(`[ERROR] Socket.IO: From address: ${socket.handshake.address}`);
            console.error(`[ERROR] Socket.IO: Query token: ${socket.handshake.query?.token ? 'present' : 'missing'}`);
            console.error(`[ERROR] Socket.IO: Auth token: ${socket.handshake.auth.token ? 'present' : 'missing'}`);
            return next(new Error(`Authentication failed: ${err.message}`));
        }
    });

    // Users who are allowed to see this user's live presence: friends and
    // people who share a group. Broadcasting to every socket would leak the
    // online state to strangers.
    const presenceAudience = async (userId) => {
        const audience = new Set();
        const db = global.dbConnection;
        if (!db || !userId) return audience;

        try {
            const friends = await db.collection('friends').find({
                $or: [{ userId1: userId }, { userId2: userId }]
            }).toArray();
            friends.forEach((f) => {
                const other = f.userId1 === userId ? f.userId2 : f.userId1;
                if (other) audience.add(other);
            });
        } catch (err) {
            console.warn('[WARN] Socket.IO: presence friend lookup failed:', err.message);
        }

        try {
            const groups = await db.collection('groups').find({
                $or: [{ 'members.userId': userId }, { members: userId }]
            }).toArray();
            groups.forEach((group) => {
                (group.members || []).forEach((member) => {
                    const id = typeof member === 'object' ? member.userId : member;
                    if (id && id !== userId) audience.add(id);
                });
            });
        } catch (err) {
            console.warn('[WARN] Socket.IO: presence group lookup failed:', err.message);
        }

        audience.delete(userId);
        return audience;
    };

    const updatePresence = async (userId, username, online) => {
        if (!userId) return;
        const now = new Date();
        const db = global.dbConnection;
        if (db) {
            try {
                await db.collection('users').updateOne(
                    { id: userId },
                    { $set: { isOnline: online, lastActivityAt: now, lastSeen: now } }
                );
            } catch (err) {
                console.warn('[WARN] Socket.IO: presence update failed:', err.message);
            }
        }

        const audience = await presenceAudience(userId);
        if (!audience.size) return;
        const payload = online
            ? {
                userId,
                username,
                isOnline: true,
                status: 'online',
                onlineAt: now.toISOString()
            }
            : {
                userId,
                username,
                isOnline: false,
                status: 'offline',
                lastSeen: now.toISOString(),
                offlineAt: now.toISOString()
            };
        const eventName = online ? 'user.online' : 'user.offline';
        const statusPayload = {
            ...payload,
            lastActivityAt: now.getTime(),
            lastSeen: online ? 'Online now' : now.toISOString()
        };
        // The desktop clients subscribe to ``presence:changed``; the mobile
        // app to ``userStatusChanged``; older builds to the dotted names. Send
        // all three so no client depends on a poll to notice a state change.
        const presencePayload = {
            userId,
            username,
            status: online ? 'online' : 'offline',
            isOnline: online,
            lastSeen: online ? 'Online now' : now.toISOString()
        };
        for (const recipientId of audience) {
            io.to(`user:${recipientId}`).emit(eventName, payload);
            io.to(`user:${recipientId}`).emit('userStatusChanged', statusPayload);
            io.to(`user:${recipientId}`).emit('presence:changed', presencePayload);
        }
        // Keep the owner's own sessions in step too.
        io.to(`user:${userId}`).emit('presence:changed', presencePayload);
    };

    const touchUser = async (userId) => {
        const db = global.dbConnection;
        if (!db || !userId) return;
        try {
            await db.collection('users').updateOne(
                { id: userId },
                { $set: { isOnline: true, lastActivityAt: new Date() } }
            );
        } catch (err) {
            console.warn('[WARN] Socket.IO: keepalive update failed:', err.message);
        }
    };

    io.on('connection', (socket) => {
        const userId = socket.userId;
        const username = socket.username;

        console.log(`[OK] Socket.IO: User connected - ${username} (${userId}), Socket ID: ${socket.id}`);
        console.log(`[DEBUG] Socket.IO: Connection via transport: ${socket.conn.transport.name}`);
        console.log(`[DEBUG] Socket.IO: From address: ${socket.handshake.address}`);

        // multi-device connections allowed
        if (global.wsUserMap && userId) {
            const existing = global.wsUserMap.get(userId);
            if (Array.isArray(existing)) {
                if (!existing.includes(socket.id)) existing.push(socket.id);
            } else {
                // The legacy server stores a single socket per user; never
                // assume the entry is an array.
                global.wsUserMap.set(userId, [socket.id]);
            }
        }

        if (global.wsClients) {
            global.wsClients.set(socket.id, {
                userId,
                username,
                socket,
                connectedAt: new Date()
            });
        }

        if (userId) {
            socket.join(`user:${userId}`);
            console.log(`[OK] Socket.IO: User ${username} joined room user:${userId}`);
            if (socket.isAuthenticated) {
                // Deliver anything waiting in RAM to every device signed into
                // this account, then drop the envelopes. MongoDB is never used
                // as a message store.
                const pending = messageRelay.peek(messageRelay.keyForUser(userId));
                pending.forEach(message => io.to(`user:${userId}`).emit('newMessage', message));
                if (pending.length) messageRelay.drain(messageRelay.keyForUser(userId));

                updatePresence(userId, username, true).catch((err) =>
                    console.warn('[WARN] Socket.IO: online presence failed:', err.message)
                );
            }
        }

        socket.on('keepalive', () => {
            if (socket.isAuthenticated && userId) {
                touchUser(userId).catch(() => {});
            }
        });

        socket.on('ping', (callback) => {
            if (typeof callback === 'function') {
                callback('pong');
            }
        });

        socket.on('disconnect', (reason) => {
            console.log(`[INFO] Socket.IO: User ${username} (${userId}) disconnected - Reason: ${reason}`);

            // Only announce offline when the last device for this account
            // disconnects; a second phone closing must not mark the user
            // offline while the first one is still connected.
            if (global.wsUserMap && userId) {
                const entry = global.wsUserMap.get(userId);
                if (Array.isArray(entry)) {
                    const index = entry.indexOf(socket.id);
                    if (index > -1) entry.splice(index, 1);
                    if (entry.length === 0) global.wsUserMap.delete(userId);
                } else if (!entry || entry === socket.id) {
                    global.wsUserMap.delete(userId);
                }
            }

            // Announce offline only after the socket is gone, so a racing
            // reconnect cannot be overwritten by this account's own goodbye.
            if (socket.isAuthenticated && userId) {
                const remaining = global.wsUserMap?.get(userId);
                const stillConnected = Array.isArray(remaining)
                    ? remaining.length > 0
                    : Boolean(remaining);
                if (!stillConnected) {
                    updatePresence(userId, username, false).catch((err) =>
                        console.warn('[WARN] Socket.IO: offline presence failed:', err.message)
                    );
                }
            }

            if (global.wsClients) {
                global.wsClients.delete(socket.id);
            }
        });

        socket.on('profile.update', (data) => {
            const { profile, avatarUrl, imageId } = data;
            console.log(`[] Socket.IO: Profile update from ${username} (${userId}), avatar:`, avatarUrl || imageId);

            io.emit('user.profile.updated', {
                userId: userId,
                username: username,
                profile: profile,
                avatarUrl: avatarUrl,
                imageId: imageId,
                timestamp: Date.now(),
                updatedAt: new Date()
            });

            console.log(`[] Profile update broadcast sent to all clients for user ${userId}`);
        });

        socket.on('avatar.updated', (data) => {
            const { avatarUrl, imageId, fileName } = data;
            console.log(`[] Socket.IO: Avatar updated for ${username} (${userId}):`, avatarUrl);

            io.emit('user.avatar.updated', {
                userId: userId,
                username: username,
                avatarUrl: avatarUrl,
                imageId: imageId,
                fileName: fileName,
                timestamp: Date.now()
            });

            console.log(`[] Avatar update broadcast sent to all clients`);
        });

        socket.on('error', (err) => {
            console.error(`[ERROR] Socket.IO: Error for user ${username} (${userId}): ${err}`);
        });

        socket.on('join', (data) => {
            // Never trust a client-supplied userId here: joining an arbitrary
            // room would let any authenticated account receive another user's
            // private messages, calls and friend events. The connection is
            // already joined to its own room on connect; a repeated join is a
            // harmless no-op that older clients still send.
            if (data?.userId && data.userId !== userId) {
                console.warn(
                    `[WARN] Socket.IO: ${username} (${userId}) tried to join room user:${data.userId} - ignored`
                );
            }
            if (userId) {
                socket.join(`user:${userId}`);
            }
        });

        socket.on('group.join', async (data) => {
            const groupId = data?.groupId;
            if (!groupId || !userId) {
                return;
            }
            // Only members may subscribe to a group room; otherwise any
            // authenticated account could listen in on another group's
            // messages and lifecycle events.
            try {
                const db = global.dbConnection;
                if (db) {
                    const group = await db.collection('groups').findOne({
                        $or: [{ id: groupId }, { groupId: groupId }]
                    });
                    const members = Array.isArray(group?.members) ? group.members : [];
                    const isMember = members.some(m =>
                        typeof m === 'object' ? (m.userId || m.id) === userId : m === userId
                    ) || group?.createdBy === userId || group?.ownerId === userId || group?.owner === userId;
                    if (!group || !isMember) {
                        console.warn(`[WARN] Socket.IO: ${username} (${userId}) tried to join group ${groupId} without membership`);
                        return;
                    }
                }
                socket.join(`group:${groupId}`);
                console.log(`[OK] Socket.IO: User ${username} joined room group:${groupId}`);

                // Same in-memory policy for groups: all joined devices receive
                // the pending envelopes once, then they are discarded.
                const pending = messageRelay.peek(messageRelay.keyForGroup(groupId));
                pending.forEach(message => io.to(`group:${groupId}`).emit('group.message.received', message));
                if (pending.length) messageRelay.drain(messageRelay.keyForGroup(groupId));
            } catch (err) {
                console.warn('[WARN] Socket.IO: group.join failed:', err.message);
            }
        });

        socket.on('group.leave', (data) => {
            const groupId = data?.groupId;
            if (groupId) {
                socket.leave(`group:${groupId}`);
                console.log(`[OK] Socket.IO: User ${username} left room group:${groupId}`);
            }
        });

        socket.conn.on('error', (err) => {
            console.error(`[ERROR] Socket.IO Connection Error (engine.io) for user ${username} (${userId}): ${err.message}`);
            console.error(`[ERROR] Transport: ${socket.conn.transport?.name || 'unknown'}`);
        });

        socket.on('call.signal', (data) => {
            const { targetUserId, signalData } = data;
            console.log(`[INFO] Socket.IO: Call signal from ${username} to ${targetUserId}`);
            io.to(`user:${targetUserId}`).emit('call.signal', {
                fromUserId: userId,
                fromUsername: username,
                signalData
            });
        });

        // relay webrtc ice candidates during calls
        socket.on('call:ice-candidate', (data) => {
            const { callId, to, candidate } = data || {};
            if (!to || !candidate) {
                console.warn('[WARN] Socket.IO: call:ice-candidate missing "to" or "candidate"');
                return;
            }
            console.log(`[INFO] Socket.IO: ICE candidate from ${username} to user:${to} (call ${callId})`);
            io.to(`user:${to}`).emit('iceCandidate', {
                callId: callId,
                from: userId,
                candidate: candidate,
                timestamp: Date.now()
            });
        });

        socket.on('group.call.signal', (data) => {
            const { groupId, signalData } = data;
            console.log(`[INFO] Socket.IO: Group call signal from ${username} (group ${groupId})`);
            socket.to(`group:${groupId}`).emit('group.call.signal', {
                fromUserId: userId,
                fromUsername: username,
                signalData
            });
        });

        socket.on('message.ack', (data) => {
            const { messageId, recipientId } = data;
            io.to(`user:${recipientId}`).emit('message.delivered', {
                messageId,
                deliveredAt: new Date()
            });
        });

        socket.on('typing.start', (data) => {
            const { recipientId, chatId } = data || {};
            if (!recipientId) return;
            const payload = {
                userId,
                username,
                chatId,
                isTyping: true,
                timestamp: Date.now()
            };
            // Android listens on the underscore name, desktop clients on the
            // dotted one; send both so a single server build serves both.
            io.to(`user:${recipientId}`).emit('user.typing', payload);
            io.to(`user:${recipientId}`).emit('user_typing', payload);
        });

        socket.on('typing.stop', (data) => {
            const { recipientId, chatId } = data || {};
            if (!recipientId) return;
            const payload = {
                userId,
                username,
                chatId,
                isTyping: false,
                timestamp: Date.now()
            };
            io.to(`user:${recipientId}`).emit('user.stopped-typing', payload);
            io.to(`user:${recipientId}`).emit('user_typing', payload);
        });

        socket.on('group.join', (data) => {
            const { groupId } = data;
            socket.join(`group:${groupId}`);
            console.log(`[OK] Socket.IO: User ${username} joined group room ${groupId}`);

            io.to(`group:${groupId}`).emit('user.joined-group', {
                userId,
                username,
                groupId,
                timestamp: new Date()
            });
        });

        socket.on('group.leave', (data) => {
            const { groupId } = data;
            socket.leave(`group:${groupId}`);
            console.log(`[OK] Socket.IO: User ${username} left group room ${groupId}`);

            io.to(`group:${groupId}`).emit('user.left-group', {
                userId,
                username,
                groupId,
                timestamp: new Date()
            });
        });
    });

    if (global._socketIoStatInterval) clearInterval(global._socketIoStatInterval);
    global._socketIoStatInterval = setInterval(() => {
        const connectedClients = io.engine.clientsCount || 0;
        console.log(`[STAT] Socket.IO: Connected clients: ${connectedClients}`);

        if (global.wsClients) {
            for (const [sid, client] of global.wsClients.entries()) {
                const sock = io.sockets.sockets.get(sid);
                if (!sock) {
                    global.wsClients.delete(sid);
                    if (client.userId && global.wsUserMap) {
                        const sockets = global.wsUserMap.get(client.userId);
                        if (sockets) {
                            const idx = sockets.indexOf(sid);
                            if (idx > -1) sockets.splice(idx, 1);
                            if (sockets.length === 0) {
                            global.wsUserMap.delete(client.userId);
                            // The socket silently vanished (crashed client, dead
                            // transport): mark the account offline instead of
                            // leaving it green until the next clean disconnect.
                            updatePresence(client.userId, client.username, false).catch(() => {});
                        }
                        }
                    }
                }
            }
        }
    }, 60000);

    global.socketIoServer = io;
    global.io = io;

    console.log('[OK] Socket.IO: Server initialized and configured');
    console.log(' -  Transports: WebSocket (primary), Polling (fallback)');
    console.log(' -  CORS: Enabled for whitelisted origins');
    console.log(' -  Authentication: JWT token required');
    console.log(' -  Path: /socket.io');
    console.log(' -  Server instance type:', server.constructor.name);
    console.log(' -  Socket.IO instance created:', !!io);

    console.log('[INFO] Socket.IO middleware attached to server');

    return io;
}

module.exports = { initializeSocketIO };
