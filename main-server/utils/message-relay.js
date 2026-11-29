'use strict';

/**
 * Ephemeral in-memory message relay.
 *
 * Message content is never written to MongoDB. Envelopes live only in this
 * process, expire after a short TTL, and are removed as soon as the intended
 * device receives them. The device's local database remains the only
 * permanent record of a conversation.
 */

const DEFAULT_TTL_MS = 10 * 60 * 1000;
const MAX_PER_KEY = 500;
const MAX_META = 2000;

const pending = new Map();
const meta = new Map();

function now() {
    return Date.now();
}

function pruneList(list) {
    const t = now();
    return list.filter(entry => entry.expiresAt > t);
}

function pushlimited(key, entry) {
    const list = pruneList(pending.get(key) || []);
    list.push(entry);
    while (list.length > MAX_PER_KEY) list.shift();
    pending.set(key, list);
}

function remember(message) {
    const id = String(message.messageId || message.id || '');
    if (!id) return;
    if (meta.size >= MAX_META) {
        const oldest = meta.keys().next().value;
        if (oldest) meta.delete(oldest);
    }
    const previous = meta.get(id) || {};
    meta.set(id, {
        ...previous,
        message,
        expiresAt: now() + DEFAULT_TTL_MS,
        reactions: previous.reactions || [],
        readAt: previous.readAt || null,
        readBy: previous.readBy || null
    });
}

function enqueue(key, message) {
    const envelope = { message, expiresAt: now() + DEFAULT_TTL_MS };
    pushlimited(key, envelope);
    remember(message);
    return envelope;
}

function drain(key) {
    const list = pruneList(pending.get(key) || []);
    pending.delete(key);
    return list.map(entry => entry.message);
}

function peek(key) {
    return pruneList(pending.get(key) || []).map(entry => entry.message);
}

function take(key, predicate, limit) {
    const list = pruneList(pending.get(key) || []);
    const matched = [];
    const kept = [];
    for (const entry of list) {
        if (matched.length < limit && predicate(entry.message)) matched.push(entry.message);
        else kept.push(entry);
    }
    if (kept.length) pending.set(key, kept);
    else pending.delete(key);
    return matched;
}

function remove(key, messageId) {
    const list = pruneList(pending.get(key) || []);
    const id = String(messageId || '');
    const kept = list.filter(entry => String(entry.message.messageId || entry.message.id) !== id);
    if (kept.length) pending.set(key, kept);
    else pending.delete(key);
}

function removeFromAll(messageId) {
    const id = String(messageId || '');
    for (const [key, list] of pending.entries()) {
        const kept = list.filter(entry => String(entry.message.messageId || entry.message.id) !== id);
        if (kept.length) pending.set(key, kept);
        else pending.delete(key);
    }
    meta.delete(id);
}

function purgeParticipant(userId) {
    const id = String(userId || '');
    if (!id) return;
    for (const [key, list] of pending.entries()) {
        const kept = list.filter(entry => {
            const m = entry.message || {};
            return String(m.senderId) !== id && String(m.recipientId) !== id;
        });
        if (kept.length) pending.set(key, kept);
        else pending.delete(key);
    }
    for (const [messageId, entry] of meta.entries()) {
        const m = entry.message || {};
        if (String(m.senderId) === id || String(m.recipientId) === id) meta.delete(messageId);
    }
}

function getMeta(messageId) {
    const id = String(messageId || '');
    const entry = meta.get(id);
    if (!entry) return null;
    if (entry.expiresAt <= now()) {
        meta.delete(id);
        return null;
    }
    return entry;
}

function markRead(messageId, userId) {
    const entry = getMeta(messageId);
    if (!entry) return null;
    entry.readAt = new Date();
    entry.readBy = userId;
    if (entry.message) entry.message.isRead = true;
    return entry;
}

function addReaction(messageId, emoji, userId, username) {
    const entry = getMeta(messageId);
    if (!entry) return null;
    const reactions = entry.reactions || [];
    if (reactions.some(r => r.emoji === emoji && r.userId === userId)) return false;
    reactions.push({ emoji, userId, username: username || '', timestamp: new Date() });
    entry.reactions = reactions;
    return reactions;
}

function removeReaction(messageId, emoji, userId) {
    const entry = getMeta(messageId);
    if (!entry) return null;
    const reactions = entry.reactions || [];
    const kept = reactions.filter(r => !(r.emoji === emoji && r.userId === userId));
    if (kept.length === reactions.length) return false;
    entry.reactions = kept;
    return kept;
}

function sweep() {
    const t = now();
    for (const [key, list] of pending.entries()) {
        const kept = list.filter(entry => entry.expiresAt > t);
        if (kept.length) pending.set(key, kept);
        else pending.delete(key);
    }
    for (const [id, entry] of meta.entries()) {
        if (entry.expiresAt <= t) meta.delete(id);
    }
}

const timer = setInterval(sweep, 60 * 1000);
if (timer.unref) timer.unref();

module.exports = {
    enqueue,
    drain,
    peek,
    take,
    remove,
    removeFromAll,
    purgeParticipant,
    getMeta,
    markRead,
    addReaction,
    removeReaction,
    sweep,
    keyForUser: id => `user:${id}`,
    keyForGroup: id => `group:${id}`,
    keyForRoom: id => `room:${id}`,
    isUserConnected: userId => {
        const io = global.socketIoServer || global.io;
        return !!(io && io.sockets && io.sockets.adapter &&
            io.sockets.adapter.rooms && io.sockets.adapter.rooms.has(`user:${userId}`));
    },
    isGroupConnected: groupId => {
        const io = global.socketIoServer || global.io;
        return !!(io && io.sockets && io.sockets.adapter &&
            io.sockets.adapter.rooms && io.sockets.adapter.rooms.has(`group:${groupId}`));
    },
    isRoomConnected: roomId => {
        const io = global.socketIoServer || global.io;
        return !!(io && io.sockets && io.sockets.adapter &&
            io.sockets.adapter.rooms &&
            (io.sockets.adapter.rooms.has(`room:${roomId}`) || io.sockets.adapter.rooms.has(`channel:${roomId}`)));
    }
};
