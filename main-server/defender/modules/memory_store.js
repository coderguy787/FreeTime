/**
 * Durable memory store bridge
 *
 * The attacker/block database lives outside the code tree
 * (default /home/furrmin/honeypot-memory/honeypot.db, schema v2).  This module
 * is the only place where the defender talks to it:
 *
 *   initialize()       schema check -> sync -> hydrate -> restore firewall
 *   syncNow()          import new log lines (never truncates/recreates the DB)
 *   restoreFirewall()  rebuild the scoped chain from active = 1 rows
 *   isDurablyUnblocked(ip)
 *
 * The importer is authoritative; this file never writes SQL.
 */

const fs = require('fs');
const path = require('path');
const { execFile, execFileSync } = require('child_process');
const { promisify } = require('util');

const config = require('../config');
const { normalizeIP } = require('./ip_utils');

const execFileAsync = promisify(execFile);

const CODE_SCHEMA_VERSION = 2;
const FORBIDDEN_PORTS = new Set([25565, 19132, 24454]);
const MAX_MULTIPORT_PORTS = 15;

class MemoryStore {
    constructor(defender) {
        this.defender = defender;
        this.serverDir = path.resolve(__dirname, '..', '..');
        this.memoryDir = process.env.HONEYBOOM_MEMORY_DIR || '/home/furrmin/honeypot-memory';
        this.dbPath = process.env.HONEYPOT_DB || path.join(this.memoryDir, 'honeypot.db');

        this.importer = this._firstExisting([
            path.join(this.serverDir, 'honeypot-memory', 'honeypot_memory.py'),
            path.join(this.memoryDir, 'tooling-v2', 'honeypot_memory.py'),
            path.join(this.memoryDir, 'honeypot_memory.py'),
        ]);
        this.restoreScript = this._firstExisting([
            path.join(this.serverDir, 'honeypot-memory', 'restore-firewall.sh'),
            path.join(this.memoryDir, 'tooling-v2', 'restore-firewall.sh'),
            path.join(this.memoryDir, 'restore-firewall.sh'),
        ]);
        this.statePath = path.join(this.memoryDir, 'state.json');

        this.ports = this._derivePorts();
        this.available = false;
        this.schema = 0;
        this.activeIPs = new Set();
        this.unblockedIPs = new Set();
        this.lastSync = null;
        this._syncing = false;
    }

    _firstExisting(candidates) {
        for (const candidate of candidates) {
            try {
                if (fs.existsSync(candidate)) return candidate;
            } catch (e) { /* ignore */ }
        }
        return null;
    }

    /**
     * Port scope derived from defender/config.js.  Always includes 443 and the
     * C2 port, never the game/voice ports, capped at iptables' 15-port limit.
     */
    _derivePorts() {
        const ports = new Set([443]);
        for (const service of Object.values(config.PROTECTED_SERVICES || {})) {
            if (service && service.port) ports.add(service.port);
        }
        for (const service of Object.values(config.HONEYPOT_PORTS || {})) {
            if (service && service.port) ports.add(service.port);
        }
        if (config.C2 && config.C2.PORT) ports.add(config.C2.PORT);

        let list = [...ports]
            .filter(p => Number.isInteger(p) && p > 0 && p < 65536 && !FORBIDDEN_PORTS.has(p))
            .sort((a, b) => a - b);
        if (list.length > MAX_MULTIPORT_PORTS) {
            console.error(`\x1b[31m  [MEMORY] derived ${list.length} ports; ` +
                `multiport allows ${MAX_MULTIPORT_PORTS} - truncating scope\x1b[0m`);
            list = list.slice(0, MAX_MULTIPORT_PORTS);
        }
        return list;
    }

    getPorts() {
        return [...this.ports];
    }

    getPortString() {
        return this.ports.join(',');
    }

    _env() {
        return {
            ...process.env,
            HONEYBOOM_MEMORY_DIR: this.memoryDir,
            HONEYPOT_SERVER_DIR: this.serverDir,
            HONEYBOOM_PORTS: this.getPortString(),
        };
    }

    _python(args, options = {}) {
        return execFileSync('python3', [this.importer, ...args], {
            env: this._env(),
            encoding: 'utf8',
            timeout: options.timeout || 30000,
        }).trim();
    }

    /**
     * Read the schema version straight from the importer (never from a cached
     * state file).  Refuse to sync when the DB was written by newer tooling.
     */
    checkDbSchema() {
        if (!this.importer) {
            console.error('\x1b[31m  [MEMORY] honeypot_memory.py not found - is the memory layer installed?\x1b[0m');
            return false;
        }
        if (!fs.existsSync(this.dbPath)) {
            console.error(`\x1b[31m  [MEMORY] database missing: ${this.dbPath}\x1b[0m`);
            console.error('\x1b[31m  [MEMORY] refusing to create an empty database; run `honeypot_memory.py init` on a fresh install\x1b[0m');
            return false;
        }

        let version = 0;
        try {
            const out = this._python(['schema-version'], { timeout: 10000 });
            version = parseInt(out, 10);
        } catch (e) {
            console.error(`\x1b[31m  [MEMORY] schema check failed: ${e.message}\x1b[0m`);
            return false;
        }
        this.schema = Number.isFinite(version) ? version : 0;

        if (this.schema > CODE_SCHEMA_VERSION) {
            console.error(
                `\x1b[31m  [MEMORY] REFUSING to sync: database schema v${this.schema} ` +
                `is newer than defender v${CODE_SCHEMA_VERSION}\x1b[0m`
            );
            if (this.defender && this.defender.logAlert) {
                this.defender.logAlert('MEMORY_SCHEMA_TOO_NEW',
                    `DB v${this.schema} > code v${CODE_SCHEMA_VERSION}; sync disabled`);
            }
            return false;
        }
        if (this.schema < CODE_SCHEMA_VERSION) {
            // v1 -> v2 is an in-place migration that never drops data.
            try {
                this._python(['init'], { timeout: 60000 });
                this.schema = parseInt(this._python(['schema-version'], { timeout: 10000 }), 10);
            } catch (e) {
                console.error(`\x1b[31m  [MEMORY] migration to v${CODE_SCHEMA_VERSION} failed: ${e.message}\x1b[0m`);
                return false;
            }
        }
        return this.schema === CODE_SCHEMA_VERSION;
    }

    async syncNow(reason = 'startup') {
        if (this._syncing) return false;
        this._syncing = true;
        try {
            if (!this.checkDbSchema()) return false;
            await execFileAsync('python3', [this.importer, 'sync', '--quiet'], {
                env: this._env(),
                timeout: 120000,
                maxBuffer: 8 * 1024 * 1024,
            });
            this.hydrate();
            this.lastSync = new Date().toISOString();
            this.available = true;
            console.log(`\x1b[32m  [MEMORY] sync ok (${reason}): ${this.activeIPs.size} active / ${this.unblockedIPs.size} unblocked\x1b[0m`);
            return true;
        } catch (e) {
            console.error(`\x1b[31m  [MEMORY] sync failed (${reason}): ${e.message}\x1b[0m`);
            return false;
        } finally {
            this._syncing = false;
        }
    }

    /** Load active + durably unblocked IPs into the defender's in-memory sets. */
    hydrate() {
        let state;
        try {
            state = JSON.parse(fs.readFileSync(this.statePath, 'utf8'));
        } catch (e) {
            return false;
        }

        this.activeIPs = new Set(
            (state.active_ips || []).map(entry => normalizeIP(entry.ip)).filter(Boolean)
        );
        this.unblockedIPs = new Set(
            (state.unblocked_ips || []).map(entry => normalizeIP(entry.ip)).filter(Boolean)
        );

        if (this.defender) {
            if (!this.defender.blockedIPs) this.defender.blockedIPs = new Set();
            for (const ip of this.activeIPs) this.defender.blockedIPs.add(ip);
            // A durable unblock always wins over an old block.
            for (const ip of this.unblockedIPs) this.defender.blockedIPs.delete(ip);
        }
        if (this.defender && this.defender.blocker
            && typeof this.defender.blocker.hydrate === 'function') {
            this.defender.blocker.hydrate([...this.activeIPs], [...this.unblockedIPs]);
        }
        return true;
    }

    isDurablyUnblocked(ip) {
        const clean = normalizeIP(ip);
        return clean !== '' && this.unblockedIPs.has(clean);
    }

    isActive(ip) {
        const clean = normalizeIP(ip);
        return clean !== '' && this.activeIPs.has(clean);
    }

    async initialize() {
        console.log(`\x1b[36m  [MEMORY] durable dir: ${this.memoryDir}\x1b[0m`);
        console.log(`\x1b[36m  [MEMORY] scope (${this.ports.length}): ${this.getPortString()}\x1b[0m`);

        if (process.getuid && process.getuid() !== 0) {
            console.error('\x1b[33m  [MEMORY] WARNING: defender is not root - iptables restore will be skipped\x1b[0m');
        }

        const ok = await this.syncNow('startup');
        if (!ok) {
            console.error('\x1b[31m  [MEMORY] memory layer unavailable; defender will not install firewall rules\x1b[0m');
            return false;
        }
        await this.restoreFirewall();
        return true;
    }

    /**
     * Rebuild only HONEYBOOM_DEFENDER from the durable active=1 rows.
     * HONEYBOOM_PORTS is always the config-derived list.
     */
    async restoreFirewall() {
        if (!this.restoreScript) {
            console.error('\x1b[31m  [MEMORY] restore-firewall.sh not found\x1b[0m');
            return false;
        }
        if (process.getuid && process.getuid() !== 0) {
            console.error('\x1b[33m  [MEMORY] not root - firewall restore skipped\x1b[0m');
            return false;
        }
        try {
            const { stdout } = await execFileAsync('bash', [this.restoreScript], {
                env: this._env(),
                timeout: 60000,
                maxBuffer: 8 * 1024 * 1024,
            });
            if (stdout) {
                stdout.trim().split('\n').forEach(line => {
                    console.log(`\x1b[36m  [MEMORY] ${line}\x1b[0m`);
                });
            }
            return true;
        } catch (e) {
            console.error(`\x1b[31m  [MEMORY] firewall restore failed: ${e.message}\x1b[0m`);
            if (e.stderr) console.error(`\x1b[31m  [MEMORY] ${String(e.stderr).trim()}\x1b[0m`);
            return false;
        }
    }

    status() {
        return {
            available: this.available,
            schema: this.schema,
            codeSchema: CODE_SCHEMA_VERSION,
            dbPath: this.dbPath,
            memoryDir: this.memoryDir,
            ports: this.getPorts(),
            active: this.activeIPs.size,
            unblocked: this.unblockedIPs.size,
            lastSync: this.lastSync,
        };
    }
}

module.exports = MemoryStore;
module.exports.CODE_SCHEMA_VERSION = CODE_SCHEMA_VERSION;
module.exports.normalizeIP = normalizeIP;
