/**
 * IP Classifier Module
 * Classifies connecting IPs as: hacker, user, or service
 * Logs all connections without blocking (honeypot + firewall handle that)
 */

const { execSync } = require('child_process');
const config = require('../config');
const { normalizeIP } = require('./ip_utils');

class IPClassifier {
    constructor(defender) {
        this.defender = defender;
        this.ipLog = new Map(); // ip -> { classification, firstSeen, lastSeen, count, details }
        this.classifications = {
            HACKER: 'hacker',
            USER: 'user',
            SERVICE: 'service',
            UNKNOWN: 'unknown'
        };
        this.knownServiceIPs = new Set([
            '127.0.0.1',
            '::1',
            'localhost',
            '0.0.0.0'
        ]);
        // Derived from config.PROTECTED_SERVICES (single source of truth),
        // plus management/public entry ports.  No hard-coded 8080/9080-only
        // logic: adding a service to config.js updates this automatically.
        this.protectedPorts = new Set([22, 443]);
        for (const service of Object.values(config.PROTECTED_SERVICES || {})) {
            if (service && service.port) this.protectedPorts.add(service.port);
        }
        this.knownServicePorts = new Set(this.protectedPorts);
    }

    /**
     * Classify an IP address
     * Returns: { type: 'hacker'|'user'|'service'|'unknown', reason: string }
     */
    classify(ip, port, payload = null) {
        ip = normalizeIP(ip);
        // 1. Check if it's a known service/bot IP
        if (this.knownServiceIPs.has(ip)) {
            return { type: this.classifications.SERVICE, reason: 'localhost/internal' };
        }

        // 2. Check if IP is in whitelist (trusted)
        if (config.WHITELIST && config.WHITELIST.includes(ip)) {
            return { type: this.classifications.SERVICE, reason: 'whitelisted' };
        }

        // 3. Check if IP has triggered attack patterns (hacker)
        if (this.defender.attackers && this.defender.attackers.has(ip)) {
            const attacker = this.defender.attackers.get(ip);
            if (attacker && attacker.attacks && attacker.attacks.length > 0) {
                return { type: this.classifications.HACKER, reason: `attack:${attacker.attacks[0]}` };
            }
        }

        // 4. Check if IP is in blocked list (confirmed hacker)
        if (this.defender.blockedIPs && this.defender.blockedIPs.has(ip)) {
            return { type: this.classifications.HACKER, reason: 'blocked' };
        }

        // 5. Check payload for attack patterns
        if (payload) {
            const payloadStr = typeof payload === 'string' ? payload : JSON.stringify(payload);
            const attackPatterns = this.defender.detector ? this.defender.detector.patterns : null;
            if (attackPatterns) {
                for (const [category, patterns] of Object.entries(attackPatterns)) {
                    for (const pattern of patterns) {
                        if (pattern.test(payloadStr)) {
                            return { type: this.classifications.HACKER, reason: `attack:${category}` };
                        }
                    }
                }
            }
        }

        // 6. Check if it's a database user (has valid credentials / session)
        // We check if the IP has an active session in the database.
        // Protected service ports (derived from config) classify as API users
        // when no attack pattern matched.
        if (this.protectedPorts.has(port)) {
            return { type: this.classifications.USER, reason: 'api_client' };
        }

        // 7. Check if it's a bot (common bot user agents or rapid requests)
        // Default to unknown for unclassified connections
        return { type: this.classifications.UNKNOWN, reason: 'unclassified' };
    }

    /**
     * Log a connection with its classification
     */
    logConnection(ip, port, service, classification, details = {}) {
        ip = normalizeIP(ip);
        const now = Date.now();
        const entry = {
            ip,
            port,
            service,
            classification: classification.type,
            reason: classification.reason,
            timestamp: new Date().toISOString(),
            // Real IP detection fields
            proxyIP: details.proxyIP || null,
            realIP: details.realIP || null,
            xForwardedFor: details.xForwardedFor || null,
            xRealIP: details.xRealIP || null,
            cfConnectingIP: details.cfConnectingIP || null,
            webrtcLeak: details.webrtcLeak || false,
            ...details
        };

        // Update IP log
        if (!this.ipLog.has(ip)) {
            this.ipLog.set(ip, {
                classification: classification.type,
                firstSeen: now,
                lastSeen: now,
                count: 0,
                ports: new Set(),
                services: new Set(),
                proxyIP: details.proxyIP || null,
                realIP: details.realIP || null,
                realIPs: new Set(), // Track all discovered real IPs for this proxy
                detectionMethods: new Set()
            });
        }

        const ipEntry = this.ipLog.get(ip);
        ipEntry.classification = classification.type;
        ipEntry.lastSeen = now;
        ipEntry.count++;
        ipEntry.ports.add(port);
        ipEntry.services.add(service);
        
        // Track real IPs and detection methods
        if (details.realIP) {
            ipEntry.realIPs.add(details.realIP);
        }
        if (details.xForwardedFor) {
            ipEntry.detectionMethods.add('x-forwarded-for');
        }
        if (details.webrtcLeak) {
            ipEntry.detectionMethods.add('webrtc');
        }
        if (details.realIP && details.proxyIP) {
            ipEntry.detectionMethods.add('proxy_bypass');
        }

        // Log to console with color coding
        const colorCode = {
            'hacker': '\x1b[31m',      // Red
            'user': '\x1b[32m',        // Green
            'service': '\x1b[34m',     // Blue
            'unknown': '\x1b[33m'      // Yellow
        }[classification.type] || '\x1b[0m';

        const resetCode = '\x1b[0m';
        const label = classification.type.toUpperCase().padEnd(8);

        // Enhanced log with real IP info
        let logMsg = `${colorCode}[IP-LOG] ${label} ${ip} -> port ${port} (${service}) [${classification.reason}]${resetCode}`;
        if (details.realIP && details.realIP !== ip) {
            logMsg += `\n  \x1b[31m[REAL IP] ${details.realIP} (via ${details.xForwardedFor ? 'X-Forwarded-For' : details.webrtcLeak ? 'WebRTC' : 'unknown'})${resetCode}`;
        }
        if (details.proxyIP && details.proxyIP !== ip) {
            logMsg += `\n  \x1b[33m[PROXY] ${details.proxyIP}${resetCode}`;
        }

        console.log(logMsg);

        // Log to forensics
        if (this.defender.forensics) {
            this.defender.forensics.logConnection({
                ...entry,
                classification: classification.type,
                ipLabel: `${ip} (${classification.type})`
            });
            this.defender.forensics.logIPClassification(ip, port, service, classification, details);
        }

        return entry;
    }

    /**
     * Get all logged IPs with their classifications
     */
    getAllIPs() {
        const result = [];
        for (const [ip, data] of this.ipLog.entries()) {
            result.push({
                ip,
                classification: data.classification,
                firstSeen: new Date(data.firstSeen).toISOString(),
                lastSeen: new Date(data.lastSeen).toISOString(),
                connectionCount: data.count,
                ports: Array.from(data.ports),
                services: Array.from(data.services),
                // Real IP detection data
                proxyIP: data.proxyIP,
                realIP: data.realIP,
                realIPs: Array.from(data.realIPs || []),
                detectionMethods: Array.from(data.detectionMethods || [])
            });
        }
        return result;
    }

    /**
     * Get IPs by classification
     */
    getIPsByType(type) {
        return this.getAllIPs().filter(entry => entry.classification === type);
    }

    /**
     * Get summary counts
     */
    getSummary() {
        const all = this.getAllIPs();
        return {
            total: all.length,
            hackers: all.filter(e => e.classification === 'hacker').length,
            users: all.filter(e => e.classification === 'user').length,
            services: all.filter(e => e.classification === 'service').length,
            unknown: all.filter(e => e.classification === 'unknown').length
        };
    }
}

module.exports = IPClassifier;