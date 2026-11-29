/**
 * IP Blocker Module
 *
 * All firewall rules live in the HONEYBOOM_DEFENDER chain and match the
 * honeypot/C2/app ports only (max 15, iptables multiport).  Contract:
 *
 *   -s <ip> -p tcp -m multiport --dports <scope> -j DROP
 *
 * Never an unscoped all-port drop for an IP, and never a per-IP drop in the
 * OUTPUT chain.  Forbidden game/voice ports are excluded by construction: the
 * scope is derived from defender/config.js, which never lists them.
 */

const fs = require('fs');
const { execFile, execFileSync } = require('child_process');
const config = require('../config');
const { normalizeIP } = require('./ip_utils');

const CHAIN = 'HONEYBOOM_DEFENDER';
const MAX_MULTIPORT_PORTS = 15;

function findIptables() {
    const candidates = ['/usr/sbin/iptables', '/sbin/iptables', '/usr/bin/iptables'];
    for (const candidate of candidates) {
        try {
            if (fs.existsSync(candidate)) return candidate;
        } catch (e) { /* ignore */ }
    }
    return null;
}

function derivePorts() {
    const ports = new Set([443]);
    for (const service of Object.values(config.PROTECTED_SERVICES || {})) {
        if (service && service.port) ports.add(service.port);
    }
    for (const service of Object.values(config.HONEYPOT_PORTS || {})) {
        if (service && service.port) ports.add(service.port);
    }
    if (config.C2 && config.C2.PORT) ports.add(config.C2.PORT);
    return [...ports]
        .filter(p => Number.isInteger(p) && p > 0 && p < 65536)
        .sort((a, b) => a - b)
        .slice(0, MAX_MULTIPORT_PORTS);
}

class IPBlocker {
    constructor(defender) {
        this.defender = defender;
        this.blockedIPs = new Map(); // ip -> { expiry, reason }
        this.chainName = CHAIN;
        this.iptables = findIptables();
        this.isRoot = typeof process.getuid === 'function' && process.getuid() === 0;
        this.chainReady = false;

        const ports = (defender && defender.memory && defender.memory.getPorts)
            ? defender.memory.getPorts()
            : derivePorts();
        this.ports = ports;
        this.portsString = ports.join(',');

        this.initializeChain();
    }

    ipt(args, timeout = 5000) {
        if (!this.iptables) throw new Error('iptables not found');
        return execFileSync(this.iptables, args, {
            timeout,
            encoding: 'utf8',
            stdio: ['ignore', 'pipe', 'pipe'],
        });
    }

    iptQuiet(args) {
        try {
            return this.ipt(args);
        } catch (e) {
            return null;
        }
    }

    scopedRule(ip) {
        return [
            '-s', ip, '-p', 'tcp', '-m', 'multiport',
            '--dports', this.portsString, '-j', 'DROP',
        ];
    }

    initializeChain() {
        if (!this.iptables) {
            console.error('\x1b[33m  [BLOCKER] iptables not found - rules disabled (logging only)\x1b[0m');
            return;
        }
        if (!this.isRoot) {
            console.error('\x1b[33m  [BLOCKER] not root - rules disabled (logging only); run the defender as root\x1b[0m');
            return;
        }
        try {
            this.iptQuiet(['-N', this.chainName]);

            // Add the INPUT jump only when it is not already there (restarts
            // used to stack duplicate jumps).
            let jumps = 0;
            const inputRules = this.iptQuiet(['-S', 'INPUT']) || '';
            inputRules.split('\n').forEach(line => {
                if (line.includes(`-j ${this.chainName}`)) jumps += 1;
            });
            while (jumps > 1) {
                this.iptQuiet(['-D', 'INPUT', '-j', this.chainName]);
                jumps -= 1;
            }
            if (jumps === 0) {
                this.ipt(['-I', 'INPUT', '1', '-j', this.chainName]);
            }

            // Guards: loopback and established connections always pass.
            if (this.iptQuiet(['-C', this.chainName, '-i', 'lo', '-j', 'RETURN']) === null) {
                this.ipt(['-A', this.chainName, '-i', 'lo', '-j', 'RETURN']);
            }
            if (this.iptQuiet(['-C', this.chainName, '-m', 'state',
                '--state', 'ESTABLISHED,RELATED', '-j', 'RETURN']) === null) {
                this.ipt(['-A', this.chainName, '-m', 'state',
                    '--state', 'ESTABLISHED,RELATED', '-j', 'RETURN']);
            }

            this.chainReady = true;
            console.log(`\x1b[32m  [BLOCKER] ${this.chainName} ready (${this.ports.length} scoped ports: ${this.portsString})\x1b[0m`);
        } catch (e) {
            console.error(`\x1b[31m  [BLOCKER] Failed to initialize iptables: ${e.message}\x1b[0m`);
        }
    }

    /** Load durable state without touching iptables (restore-firewall does that). */
    hydrate(activeIPs = [], unblockedIPs = []) {
        const unblocked = new Set(unblockedIPs.map(normalizeIP));
        for (const raw of activeIPs) {
            const ip = normalizeIP(raw);
            if (ip && !unblocked.has(ip)) {
                this.blockedIPs.set(ip, { reason: 'durable block', expiry: null });
            }
        }
        for (const ip of unblocked) {
            this.blockedIPs.delete(ip);
        }
    }

    /** Remove legacy unscoped and OUTPUT rules for one IP (best effort). */
    _removeLegacy(ip) {
        if (!this.iptables || !this.isRoot) return;
        const legacy = [
            ['-D', this.chainName, '-s', ip, '-j', 'DROP'],
            ['-D', 'OUTPUT',
                '-d', ip, '-j', 'DROP'],
            ['-D', 'INPUT', '-s', ip, '-j', 'DROP'],
        ];
        for (const args of legacy) {
            for (let i = 0; i < 8; i += 1) {
                if (this.iptQuiet(args) === null) break;
            }
        }
    }

    block(ip, reason, duration = null) {
        const clean = normalizeIP(ip);
        if (!clean) return false;
        if (this.defender && this.defender.memory
            && this.defender.memory.isDurablyUnblocked
            && this.defender.memory.isDurablyUnblocked(clean)) {
            console.log(`\x1b[33m  [BLOCKER] ${clean} was explicitly unblocked - not re-applying\x1b[0m`);
            return false;
        }
        if (this.blockedIPs.has(clean)) return true;

        let applied = false;
        if (this.iptables && this.isRoot) {
            try {
                this.ipt(['-A', this.chainName, ...this.scopedRule(clean)]);
                this._removeLegacy(clean);
                applied = true;
            } catch (e) {
                console.error(`\x1b[31m  [BLOCKER] Failed to block ${clean}: ${e.message}\x1b[0m`);
            }
        }

        this.blockedIPs.set(clean, {
            reason,
            expiry: duration ? Date.now() + duration : null,
        });
        console.log(`\x1b[32m  [BLOCKER] ${applied ? 'Blocked' : 'Recorded (no rule)'} ${clean}: ${reason} (scoped ports)\x1b[0m`);

        // Persist the new block event (the JSONL log was already written by
        // forensics); the next sync rebuilds active state from it.
        if (this.defender && this.defender.memory
            && typeof this.defender.memory.syncNow === 'function') {
            setTimeout(() => {
                this.defender.memory.syncNow('block').catch(() => {});
            }, 500);
        }
        return applied;
    }

    /**
     * Remove a live rule.  `durable` records an unblock row so a restart can
     * never re-apply it; pass false only during shutdown teardown.
     */
    unblock(ip, options = {}) {
        const clean = normalizeIP(ip);
        if (!clean) return false;
        const durable = options.durable !== false;

        if (this.iptables && this.isRoot) {
            for (let i = 0; i < 8; i += 1) {
                if (this.iptQuiet(['-D', this.chainName, ...this.scopedRule(clean)]) === null) break;
            }
            this._removeLegacy(clean);
        }
        this.blockedIPs.delete(clean);

        if (durable && this.defender && this.defender.memory) {
            const memory = this.defender.memory;
            if (memory.importer) {
                execFile('python3',
                    [memory.importer, 'unblock', clean, '--reason', options.reason || 'expired'],
                    { env: memory._env(), timeout: 30000 },
                    (error) => {
                        if (error) {
                            console.error(`\x1b[31m  [BLOCKER] durable unblock failed for ${clean}: ${error.message}\x1b[0m`);
                        } else if (memory.unblockedIPs) {
                            memory.unblockedIPs.add(clean);
                            if (memory.activeIPs) memory.activeIPs.delete(clean);
                        }
                    });
            }
        }

        console.log(`\x1b[32m  [BLOCKER] Unblocked ${clean}${durable ? ' (durable)' : ''}\x1b[0m`);
        return true;
    }

    /**
     * Block a single port globally.  Refuses anything outside the 15-port scope
     * and refuses app ports (taking an app offline is not a defender decision).
     */
    blockPort(port, protocol = 'tcp') {
        const numeric = Number(port);
        if (!Number.isInteger(numeric) || !this.ports.includes(numeric)) {
            console.error(`\x1b[31m  [BLOCKER] Refusing port ${port}: outside the 15-port scope\x1b[0m`);
            return false;
        }
        const appPorts = new Set(
            Object.values(config.PROTECTED_SERVICES || {}).map(s => s.port)
        );
        if (appPorts.has(numeric)) {
            console.error(`\x1b[31m  [BLOCKER] Refusing port ${port}: it is an application port\x1b[0m`);
            return false;
        }
        if (!this.iptables || !this.isRoot) {
            console.error('\x1b[33m  [BLOCKER] not root/iptables - port rule not applied\x1b[0m');
            return false;
        }
        try {
            this.ipt(['-A', this.chainName, '-p', protocol, '--dport', String(numeric), '-j', 'DROP']);
            console.log(`\x1b[32m  [BLOCKER] Blocked port ${numeric}/${protocol} (honeypot scope)\x1b[0m`);
            return true;
        } catch (e) {
            console.error(`\x1b[31m  [BLOCKER] Failed to block port ${numeric}: ${e.message}\x1b[0m`);
            return false;
        }
    }

    whitelist(ip) {
        const clean = normalizeIP(ip);
        if (!clean) return false;
        if (!this.iptables || !this.isRoot) return false;
        try {
            this.ipt(['-I', this.chainName, '1', '-s', clean, '-j', 'ACCEPT']);
            console.log(`\x1b[32m  [BLOCKER] Whitelisted ${clean}\x1b[0m`);
            return true;
        } catch (e) {
            console.error(`\x1b[31m  [BLOCKER] Failed to whitelist ${clean}: ${e.message}\x1b[0m`);
            return false;
        }
    }

    /**
     * Periodic (every 60s): remove ONLY the blocks whose expiry has passed.
     * The removal is recorded as a durable unblock so a restart does not
     * resurrect it.  The full teardown lives in destroy().
     */
    cleanup() {
        const now = Date.now();
        for (const [ip, info] of [...this.blockedIPs.entries()]) {
            if (info.expiry && info.expiry <= now) {
                this.unblock(ip, { durable: true, reason: 'block expired' });
            }
        }
    }

    /** Shutdown: remove every rule the defender installed. */
    destroy() {
        for (const ip of [...this.blockedIPs.keys()]) {
            if (this.iptables && this.isRoot) {
                for (let i = 0; i < 8; i += 1) {
                    if (this.iptQuiet(['-D', this.chainName, ...this.scopedRule(ip)]) === null) break;
                }
                this._removeLegacy(ip);
            }
        }
        this.blockedIPs.clear();

        if (!this.iptables || !this.isRoot) return;

        // Is there anything to tear down?
        if (this.iptQuiet(['-L', this.chainName, '-n']) === null) return;

        this.iptQuiet(['-F', this.chainName]);
        for (let i = 0; i < 32; i += 1) {
            if (this.iptQuiet(['-D', 'INPUT', '-j', this.chainName]) === null) break;
        }
        this.iptQuiet(['-X', this.chainName]);
        this.chainReady = false;
        console.log('\x1b[32m[BLOCKER] Cleaned up scoped iptables rules\x1b[0m');
    }

    getBlockedIPs() {
        return Array.from(this.blockedIPs.entries()).map(([ip, info]) => ({
            ip,
            reason: info.reason,
            expiry: info.expiry,
        }));
    }

    isBlocked(ip) {
        return this.blockedIPs.has(normalizeIP(ip));
    }
}

module.exports = IPBlocker;
module.exports.CHAIN_NAME = CHAIN;
module.exports.derivePorts = derivePorts;
