#!/usr/bin/env node

/**
 * Server Defender - Entry Point
 * Protects SecureChatApp master-server on Debian 13
 */

const path = require('path');
const fs = require('fs');

// Ensure log directory exists
const logDir = path.join(__dirname, 'logs');
if (!fs.existsSync(logDir)) {
    fs.mkdirSync(logDir, { recursive: true });
}

// Start the defender
const ServerDefender = require('./defender');

async function main() {
    defender = new ServerDefender();

    await defender.start();

    // Print status every 5 minutes
    setInterval(() => {
        const stats = defender.getStats();
        console.log('\n\x1b[36m[STATUS] Server Defender\x1b[0m');
        console.log(`  Active Connections: ${stats.activeConnections}`);
        console.log(`  Tracked Attackers: ${stats.trackedAttackers}`);
        console.log(`  Blocked IPs: ${stats.blockedIPs}`);
        console.log(`  Uptime: ${Math.round(stats.uptime / 60)} minutes`);
        console.log('');
    }, 300000);
}

// Graceful shutdown on Ctrl+C / kill -TERM:
// closes honeypots + C2 listener and flushes the defender's iptables chain.
// (defender.js only registers these handlers when run directly, so start.js
//  needs its own - this is the path start.sh and defender.sh actually use)
let defender = null;

const shutdown = async (signal) => {
    console.log(`\n[*] ${signal} received - shutting down Server Defender...`);
    if (defender) {
        try {
            await defender.stop();
        } catch (e) {
            console.error('Shutdown error:', e.message);
        }
    }
    process.exit(0);
};

process.on('SIGINT', () => shutdown('SIGINT'));
process.on('SIGTERM', () => shutdown('SIGTERM'));

// Prevent ECONNRESET / socket errors from crashing the defender
process.on('uncaughtException', (err) => {
    if (err && (err.code === 'ECONNRESET' || err.code === 'EPIPE' || err.code === 'ECONNABORTED')) {
        // Common with raw TCP sockets - ignore benign network errors
        return;
    }
    console.error('Uncaught exception:', err);
    if (defender && typeof defender.logAlert === 'function') {
        try {
            defender.logAlert('SYSTEM_ERROR', err && err.message ? err.message : String(err));
        } catch (e) {}
    }
});

process.on('unhandledRejection', (reason) => {
    const err = reason;
    if (err && (err.code === 'ECONNRESET' || err.code === 'EPIPE' || err.code === 'ECONNABORTED')) {
        return;
    }
    console.error('Unhandled rejection:', reason);
});

main().catch(err => {
    if (err && (err.code === 'ECONNRESET' || err.code === 'EPIPE')) {
        // Don't crash on network errors during startup
        return;
    }
    console.error('Fatal error:', err);
    process.exit(1);
});
