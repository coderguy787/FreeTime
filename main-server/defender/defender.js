#!/usr/bin/env node

/**
 * Server Defender - Main Orchestrator
 * Protects SecureChatApp master-server on Debian 13
 * Monitors, detects, and counter-attacks threats
 */

const { execSync } = require('child_process');
const fs = require('fs');
const path = require('path');
const EventEmitter = require('events');

const config = require('./config');
const AttackDetector = require('./modules/attack_detector');
const CounterAttack = require('./modules/counter_attack');
const ForensicsLogger = require('./modules/forensics');
const MemoryStore = require('./modules/memory_store');
const IPBlocker = require('./modules/ip_blocker');
const IPClassifier = require('./modules/ip_classifier');
const HoneypotServices = require('./modules/honeypot_services');
const AttackerRecon = require('./modules/attacker_recon');
const { normalizeIP } = require('./modules/ip_utils');

class ServerDefender extends EventEmitter {
    constructor() {
        super();
        this.config = config;
        this.detector = new AttackDetector(this);
        this.counterAttack = new CounterAttack(this);
        this.forensics = new ForensicsLogger(this);
        // Durable memory must exist before the blocker derives its port scope.
        this.memory = new MemoryStore(this);
        this.blocker = new IPBlocker(this);
        this.honeypots = new HoneypotServices(this);
        this.ipClassifier = new IPClassifier(this);
        this.attackerRecon = new AttackerRecon(this);

        this.activeConnections = new Map();
        this.attackers = new Map();
        this.blockedIPs = new Set();
        this.running = false;

        this.banner();
    }

    banner() {
        // ASCII logo comes exclusively from ascii.txt
        let logo = '';
        try {
            logo = fs.readFileSync(path.join(__dirname, 'ascii.txt'), 'utf8');
        } catch (e) {
            // ascii.txt missing/unreadable - print no logo
        }

        if (logo) {
            console.log('\x1b[31m' + logo.replace(/\n+$/, '') + '\x1b[0m');
        }
        console.log('\x1b[33m  Server Defender v1.0 - SecureChatApp Protection\x1b[0m');
        console.log('\x1b[33m  Debian 13 (trixie) - Production Environment\x1b[0m');
        console.log('\x1b[31m  ⚠ COUNTER-ATTACK: ' + (config.COUNTER_ATTACK.ENABLED ? 'ENABLED' : 'DISABLED') + '\x1b[0m');
        console.log('');
    }

    async start() {
        console.log('\x1b[36m[*] Initializing Server Defender...\x1b[0m');

        // Initialize forensics
        this.forensics.initialize();

        // Load durable memory + rebuild the scoped firewall before anything
        // starts listening.  Never fails hard: the defender keeps logging if
        // the memory layer is unavailable.
        await this.initializeMemory();

        // Start honeypot services
        await this.honeypots.start();

        // Start C2 listener
        await this.counterAttack.startC2Listener();

        // Start attack detection on protected ports
        this.startProtectedPortMonitors();

        // Start network monitoring
        this.startNetworkMonitor();

        // Start cleanup loop
        this.startCleanupLoop();

        this.running = true;
        console.log('\x1b[32m[+] Server Defender ACTIVE\x1b[0m');
        console.log('\x1b[32m[+] Protecting SecureChatApp services\x1b[0m');
        console.log('\x1b[32m[+] Honeypot services listening\x1b[0m');
        console.log('\x1b[32m[+] C2 listener on port ' + config.C2.PORT + '\x1b[0m');
        console.log('');

        this.logAlert('SERVER_DEFENDER_STARTED', 'Server defender initialized and active');
    }

    /**
     * Bring the durable memory layer online:
     *   schema check -> log sync -> hydrate blocked/unblocked sets ->
     *   rebuild HONEYBOOM_DEFENDER from active = 1 rows.
     * The DB is never created, truncated or dropped here.
     */
    async initializeMemory() {
        try {
            await this.memory.initialize();
        } catch (e) {
            console.error(`\x1b[31m  [MEMORY] initialization failed: ${e.message}\x1b[0m`);
            this.logAlert('MEMORY_INIT_FAILED', e.message);
        }
        // Keep hydrated blocks reflected in the main blocked set.
        for (const ip of this.memory.activeIPs) this.blockedIPs.add(ip);
        for (const ip of this.memory.unblockedIPs) this.blockedIPs.delete(ip);
    }

    /**
     * Protected application ports are monitored passively via `ss`/`netstat`
     * (see startNetworkMonitor).  The defender is root and must NEVER bind or
     * reserve an application port - a bind would take the real service down.
     */
    startProtectedPortMonitors() {
        const ports = Object.values(config.PROTECTED_SERVICES || {})
            .map(info => info.port)
            .filter(Boolean);
        if (ports.length > 0) {
            console.log(`\x1b[36m  [MONITOR] Passive watch (no bind) on app ports: ${ports.join(', ')}\x1b[0m`);
        }
    }

    startNetworkMonitor() {
        // Monitor network connections using ss/netstat
        setInterval(() => {
            try {
                const output = execSync('ss -tunap 2>/dev/null || netstat -tunap 2>/dev/null', {
                    encoding: 'utf8',
                    timeout: 5000
                });
                this.parseNetworkConnections(output);
            } catch (e) {
                // Fallback: just continue
            }
        }, 10000);
    }

    parseNetworkConnections(output) {
        const lines = output.split('\n');
        for (const line of lines) {
            const match = line.match(/(\d+\.\d+\.\d+\.\d+):(\d+)\s+(\d+\.\d+\.\d+\.\d+):(\d+)/);
            if (match) {
                const srcIP = match[1];
                const dstPort = parseInt(match[4]);

                // Check if targeting protected services
                for (const [service, info] of Object.entries(config.PROTECTED_SERVICES)) {
                    if (dstPort === info.port) {
                        // Classify the IP
                        const classification = this.ipClassifier.classify(srcIP, dstPort);
                        this.ipClassifier.logConnection(srcIP, dstPort, service, classification);
                        if (srcIP && srcIP !== '127.0.0.1' && srcIP !== '::1') {
                            this.attackerRecon.gatherIntelligence(srcIP, { service: service, port: dstPort, type: 'network_scan' }).catch(() => {});
                        }
                        this.detector.analyzeNetworkConnection(srcIP, dstPort, service);
                    }
                }
            }
        }
    }

    trackConnection(ip, info) {
        if (!this.activeConnections.has(ip)) {
            this.activeConnections.set(ip, []);
        }
        this.activeConnections.get(ip).push(info);

        // Check connection rate
        const recentConns = this.activeConnections.get(ip)
            .filter(c => Date.now() - c.time < config.DETECTION.RATE_LIMIT_WINDOW);

        if (recentConns.length > config.DETECTION.RATE_LIMIT_MAX) {
            this.logAlert('RATE_LIMIT_EXCEEDED', `IP ${ip} exceeded rate limit`);
            this.blockIP(ip, 'rate_limit');
        }
    }

    blockIP(ip, reason) {
        const clean = normalizeIP(ip);
        if (!this.isBlockableIP(clean)) {
            console.log(`\x1b[33m[!] Skipping block for non-blockable IP: ${clean || ip}\x1b[0m`);
            return;
        }

        // A durable unblock is an explicit operator decision and survives
        // restarts; automatic detection must never override it.
        if (this.memory.isDurablyUnblocked(clean)) {
            console.log(`\x1b[33m[!] ${clean} is durably unblocked - not re-blocking\x1b[0m`);
            return;
        }

        if (this.blockedIPs.has(clean)) return;

        this.blockedIPs.add(clean);
        this.blocker.block(clean, reason);
        this.forensics.logBlock(clean, reason);
        this.logAlert('IP_BLOCKED', `Blocked ${clean} - Reason: ${reason}`);

        console.log(`\x1b[31m[!!!] BLOCKED ${clean} - ${reason}\x1b[0m`);

        // Initiate counter-attack if enabled and threat is severe
        if (config.COUNTER_ATTACK.ENABLED && this.shouldCounterAttack(clean)) {
            this.counterAttack.deployPayload(clean);
        }
    }

    /**
     * Determine whether an IP is eligible for blocking.
     * Never block whitelisted, loopback, RFC1918 private, link-local,
     * multicast or broadcast addresses (e.g. your home router).
     */
    isBlockableIP(ip) {
        if (!ip) return false;
        if (config.WHITELIST && config.WHITELIST.includes(ip)) return false;
        const clean = ip.replace(/^::ffff:/, '');
        if (clean === '127.0.0.1' || clean === '::1' || clean === '0.0.0.0') return false;
        const parts = clean.split('.');
        if (parts.length === 4 && parts.every(p => /^\d+$/.test(p))) {
            const a = parseInt(parts[0], 10);
            const b = parseInt(parts[1], 10);
            if (a === 10) return false;                          // 10.0.0.0/8
            if (a === 172 && b >= 16 && b <= 31) return false;   // 172.16.0.0/12
            if (a === 192 && b === 168) return false;            // 192.168.0.0/16
            if (a === 169 && b === 254) return false;            // 169.254.0.0/16
            if (a >= 224 && a <= 239) return false;              // 224.0.0.0/4
            if (a === 255 || a === 0) return false;
        }
        if (clean.startsWith('fe80:') || clean.startsWith('ff0')) return false;
        return true;
    }

    shouldCounterAttack(ip) {
        const attacker = this.attackers.get(ip);
        if (!attacker) return false;

        // Counter-attack if enough exploit attempts
        return (attacker.exploitAttempts || 0) >= config.DETECTION.EXPLOIT_THRESHOLD;
    }

    recordAttacker(ip, data) {
        if (!this.attackers.has(ip)) {
            this.attackers.set(ip, {
                firstSeen: Date.now(),
                attempts: 0,
                exploitAttempts: 0,
                blockedAt: null,
                data: []
            });
        }

        const attacker = this.attackers.get(ip);
        attacker.attempts++;
        attacker.lastSeen = Date.now();
        attacker.data.push({ ...data, timestamp: Date.now() });

        if (data.isExploit) {
            attacker.exploitAttempts++;
        }

        // Keep only last 100 entries per attacker
        if (attacker.data.length > 100) {
            attacker.data = attacker.data.slice(-100);
        }
    }

    logAlert(type, message) {
        const alert = {
            type,
            message,
            timestamp: new Date().toISOString(),
            server: config.SERVER_NAME
        };

        // Console output
        console.log(`\x1b[33m[ALERT] ${type}: ${message}\x1b[0m`);

        // Write to alert log
        try {
            const logFile = path.join(config.LOGGING.DIR, 'alerts.log');
            fs.appendFileSync(logFile, JSON.stringify(alert) + '\n');
        } catch (e) {}

        // Send webhook if configured
        if (config.ALERTS.WEBHOOK_URL) {
            this.sendWebhook(alert);
        }
    }

    sendWebhook(alert) {
        try {
            const http = require('https');
            const url = new URL(config.ALERTS.WEBHOOK_URL);
            const data = JSON.stringify({
                text: `[🛡 Server Defender] ${alert.type}: ${alert.message}`,
                server: config.SERVER_NAME,
                timestamp: alert.timestamp
            });

            const options = {
                hostname: url.hostname,
                path: url.pathname,
                method: 'POST',
                headers: {
                    'Content-Type': 'application/json',
                    'Content-Length': Buffer.byteLength(data)
                }
            };

            const req = http.request(options);
            req.write(data);
            req.end();
        } catch (e) {}
    }

    startCleanupLoop() {
        let ticks = 0;
        setInterval(() => {
            const now = Date.now();

            // Cleanup active connections
            for (const [key, conns] of this.activeConnections) {
                const recent = conns.filter(c => now - c.time < config.DETECTION.RATE_LIMIT_WINDOW);
                if (recent.length === 0) {
                    this.activeConnections.delete(key);
                } else {
                    this.activeConnections.set(key, recent);
                }
            }

            // Cleanup old attackers (keep for 24 hours)
            for (const [ip, attacker] of this.attackers) {
                if (now - attacker.lastSeen > 86400000) {
                    this.attackers.delete(ip);
                }
            }

            // Auto-unblock expired blocks
            this.blocker.cleanup();

            // Pull new log events into durable memory every 5 minutes so a
            // restart never loses more than a few minutes of detections.
            ticks += 1;
            if (ticks % 5 === 0) {
                this.memory.syncNow('periodic').catch(() => {});
            }

        }, 60000); // Every minute
    }

    getStats() {
        return {
            server: config.SERVER_NAME,
            protectedServices: Object.keys(config.PROTECTED_SERVICES).length,
            honeypotPorts: Object.keys(config.HONEYPOT_PORTS).length,
            activeConnections: this.activeConnections.size,
            trackedAttackers: this.attackers.size,
            blockedIPs: this.blockedIPs.size,
            counterAttackEnabled: config.COUNTER_ATTACK.ENABLED,
            uptime: process.uptime(),
            ipClassification: this.ipClassifier.getSummary(),
            memory: this.memory.status()
        };
    }

    getAllIPs() {
        return this.ipClassifier.getAllIPs();
    }

    getIPsByType(type) {
        return this.ipClassifier.getIPsByType(type);
    }

    async stop() {
        console.log('\n\x1b[31m[*] Shutting down Server Defender...\x1b[0m');
        this.running = false;
        this.honeypots.stop();
        this.counterAttack.stop();
        this.blocker.destroy();
        this.forensics.close();
        console.log('\x1b[32m[+] Server Defender stopped\x1b[0m');
    }
}

// Main execution
if (require.main === module) {
    const defender = new ServerDefender();

    defender.start().catch(err => {
        console.error('Failed to start defender:', err);
        process.exit(1);
    });

    process.on('SIGINT', async () => {
        await defender.stop();
        process.exit(0);
    });

    process.on('SIGTERM', async () => {
        await defender.stop();
        process.exit(0);
    });

    process.on('uncaughtException', (err) => {
        console.error('Uncaught exception:', err);
        defender.logAlert('SYSTEM_ERROR', err.message);
    });
}

module.exports = ServerDefender;
