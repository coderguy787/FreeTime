/**
 * Attacker Reconnaissance Module
 * Gathers as much information as possible about attacking machines
 * IP address, VPN/proxy detection, OS hints, open ports, etc.
 */

const net = require('net');
const https = require('https');
const http = require('http');
const { execSync, spawn } = require('child_process');
const fs = require('fs');
const path = require('path');
const dns = require('dns').promises;

const config = require('../config');
const { normalizeIP } = require('./ip_utils');

class AttackerRecon {
    constructor(defender) {
        this.defender = defender;
        this.reconData = new Map(); // ip -> recon info
        this.reconDir = path.join(config.LOGGING.DIR, 'attacker_recon');
        this.ensureDir();
    }

    ensureDir() {
        if (!fs.existsSync(this.reconDir)) {
            fs.mkdirSync(this.reconDir, { recursive: true });
        }
    }

    /**
     * Determine whether an IP should be skipped during reconnaissance.
     * Private/RFC1918, loopback, link-local and multicast addresses belong to
     * local networks (e.g. your home router) and are never attackers.
     */
    isWhitelistedIP(ip) {
        if (!ip) return true;
        ip = normalizeIP(ip);
        if (!ip) return true;
        // Explicit whitelist from config
        if (config.WHITELIST && config.WHITELIST.includes(ip)) {
            return true;
        }
        // Loopback / unspecified
        if (ip === '127.0.0.1' || ip === '::1' || ip === '::ffff:127.0.0.1' || ip === '0.0.0.0' || ip === '0:0:0:0:0:0:0:0') {
            return true;
        }
        const clean = ip.replace(/^::ffff:/, '');
        const parts = clean.split('.');
        if (parts.length === 4 && parts.every(p => /^\d+$/.test(p))) {
            const a = parseInt(parts[0], 10);
            const b = parseInt(parts[1], 10);
            // RFC 1918 private ranges
            if (a === 10) return true;                          // 10.0.0.0/8
            if (a === 172 && b >= 16 && b <= 31) return true;   // 172.16.0.0/12
            if (a === 192 && b === 168) return true;            // 192.168.0.0/16 (your router)
            // Link-local, multicast, broadcast, 0.x
            if (a === 169 && b === 254) return true;            // 169.254.0.0/16
            if (a >= 224 && a <= 239) return true;              // 224.0.0.0/4
            if (a === 255 || a === 0) return true;
        }
        // IPv6 link-local and multicast
        if (clean.startsWith('fe80:') || clean.startsWith('ff0')) return true;
        return false;
    }

    /**
     * Gather comprehensive intelligence on an attacker IP
     */
    async gatherIntelligence(ip, context = {}) {
        // Every downstream log key must be a plain address (no ::ffff: form).
        ip = normalizeIP(ip);

        // Skip local/private/whitelisted IPs
        if (this.isWhitelistedIP(ip)) {
            return null;
        }

        if (this.reconData.has(ip)) {
            // Return cached data if recent (within 1 hour)
            const cached = this.reconData.get(ip);
            if (Date.now() - cached.timestamp < 3600000) {
                return cached;
            }
        }

        console.log(`\x1b[35m[RECON] Gathering intelligence on attacker ${ip}...\x1b[0m`);
        
        const intel = {
            ip: ip,
            timestamp: Date.now(),
            context: context,
            network: {},
            geolocation: {},
            vpn_detection: {},
            ports: [],
            os_hints: {},
            reverse_dns: null,
            whois: null,
            threats: {}
        };

        // Run all reconnaissance in parallel where possible
        const tasks = [
            this.getReverseDNS(ip).then(r => { intel.reverse_dns = r; }),
            this.checkVPNProxy(ip).then(r => { intel.vpn_detection = r; }),
            this.getGeoLocation(ip).then(r => { intel.geolocation = r; }),
            this.scanOpenPorts(ip).then(r => { intel.ports = r; }),
            this.getWhoisInfo(ip).then(r => { intel.whois = r; }),
            this.fingerprintOS(ip).then(r => { intel.os_hints = r; })
        ];

        try {
            await Promise.allSettled(tasks);
        } catch (e) {
            console.error(`[RECON] Error gathering intel for ${ip}:`, e.message);
        }

        // Determine if likely using VPN
        intel.vpn_likely = this.isLikelyVPN(intel);
        intel.summary = this.generateSummary(intel);
        intel.threats = this.computeThreatScore(intel);

        this.reconData.set(ip, intel);
        this.saveIntel(ip, intel);
        this.logIntel(ip, intel);

        return intel;
    }

    async getReverseDNS(ip) {
        try {
            const hostnames = await dns.reverse(ip);
            return hostnames;
        } catch (e) {
            return null;
        }
    }

    async checkVPNProxy(ip) {
        const result = {
            is_vpn: false,
            is_proxy: false,
            is_tor: false,
            is_hosting: false,
            services: [],
            asn: null,
            org: null,
            confidence: 0
        };

        // ipinfo.io free API: privacy flags + org/ASN
        try {
            const data = await this.httpGet(`https://ipinfo.io/${ip}/json`);
            if (data) {
                result.org = data.org || null;
                result.asn = data.asn || null;
                if (data.org) {
                    const org = data.org.toLowerCase();
                    result.services.push(data.org);
                    const vpnKeywords = ['vpn', 'proxy', 'hosting', 'datacenter', 'cloud', 'amazon', 'digitalocean', 'linode', 'vultr', 'ovh', 'hetzner', 'microsoft', 'google'];
                    for (const keyword of vpnKeywords) {
                        if (org.includes(keyword)) {
                            result.is_vpn = true;
                            result.is_hosting = true;
                            result.confidence += 25;
                            break;
                        }
                    }
                }
                if (data.privacy) {
                    if (data.privacy.vpn) { result.is_vpn = true; result.confidence += 40; }
                    if (data.privacy.proxy) { result.is_proxy = true; result.confidence += 40; }
                    if (data.privacy.tor) { result.is_tor = true; result.confidence += 50; }
                    if (data.privacy.hosting) { result.is_hosting = true; result.confidence += 20; }
                }
            }
        } catch (e) {}

        // Tor exit node bulk list
        try {
            const torData = await this.httpGet('https://check.torproject.org/torbulkexitlist');
            if (torData && torData.includes(ip)) {
                result.is_tor = true;
                result.confidence += 60;
            }
        } catch (e) {}

        result.confidence = Math.min(result.confidence, 100);
        return result;
    }

    async getGeoLocation(ip) {
        try {
            const data = await this.httpGet(`https://ipapi.co/${ip}/json/`);
            if (data && !data.error) {
                return {
                    country: data.country_name,
                    country_code: data.country_code,
                    region: data.region,
                    city: data.city,
                    lat: data.latitude,
                    lon: data.longitude,
                    timezone: data.timezone,
                    asn: data.asn,
                    org: data.org,
                    isp: data.org
                };
            }
        } catch (e) {}
        
        // Fallback to ipinfo
        try {
            const data = await this.httpGet(`https://ipinfo.io/${ip}/json`);
            if (data) {
                const loc = data.loc ? data.loc.split(',') : [];
                return {
                    country: data.country,
                    region: data.region,
                    city: data.city,
                    lat: loc[0] ? parseFloat(loc[0]) : null,
                    lon: loc[1] ? parseFloat(loc[1]) : null,
                    org: data.org,
                    asn: data.org
                };
            }
        } catch (e) {}
        
        return {};
    }

    async scanOpenPorts(ip) {
        const commonPorts = [21, 22, 23, 25, 53, 80, 110, 111, 135, 139, 143, 443, 445, 993, 995, 1723, 3306, 3389, 5900, 8080, 8443];
        const openPorts = [];

        // Quick TCP connect scan on common ports
        const scanPromises = commonPorts.map(port => {
            return new Promise(resolve => {
                const socket = new net.Socket();
                const timeout = setTimeout(() => {
                    socket.destroy();
                    resolve(null);
                }, 2000);

                socket.connect(port, ip, () => {
                    clearTimeout(timeout);
                    openPorts.push({ port: port, service: this.getServiceName(port), status: 'open' });
                    // Grab service banner for precise version detection
                    this.grabBanner(socket, port).then(banner => {
                        const entry = openPorts.find(p => p.port === port);
                        if (entry && banner) entry.banner = banner;
                        socket.destroy();
                    }).catch(() => socket.destroy());
                    resolve(port);
                });

                socket.on('error', () => {
                    clearTimeout(timeout);
                    socket.destroy();
                    resolve(null);
                });
            });
        });

        try {
            await Promise.allSettled(scanPromises);
        } catch (e) {}

        // Sort by port number
        openPorts.sort((a, b) => a.port - b.port);
        return openPorts;
    }

    grabBanner(socket, port) {
        return new Promise(resolve => {
            let banner = '';
            socket.setTimeout(1500);
            const probes = {
                21: 'USER anonymous\r\n',
                22: '',
                25: 'EHLO localhost\r\n',
                80: 'GET / HTTP/1.1\r\nHost: localhost\r\n\r\n',
                110: 'USER test\r\n',
                143: 'a001 CAPABILITY\r\n',
                443: '',
                3306: '',
                3389: '',
                5900: '',
                8080: 'GET / HTTP/1.1\r\nHost: localhost\r\n\r\n',
                8443: '',
            };
            const probe = probes[port] || '';
            if (probe) socket.write(probe);
            socket.on('data', chunk => {
                banner += chunk.toString('latin1', 0, 400);
                if (banner.includes('\n') || banner.length > 250) {
                    socket.destroy();
                    resolve(banner.replace(/[\r\n\t]+/g, ' ').trim());
                }
            });
            socket.on('error', () => resolve(banner || null));
            socket.on('timeout', () => { socket.destroy(); resolve(banner || null); });
            socket.on('close', () => resolve(banner || null));
            setTimeout(() => socket.destroy(), 1500);
        });
    }

    getServiceName(port) {
        const services = {
            21: 'ftp', 22: 'ssh', 23: 'telnet', 25: 'smtp', 53: 'dns',
            80: 'http', 110: 'pop3', 111: 'rpc', 135: 'msrpc', 139: 'netbios',
            143: 'imap', 443: 'https', 445: 'smb', 993: 'imaps', 995: 'pop3s',
            1723: 'pptp', 3306: 'mysql', 3389: 'rdp', 5900: 'vnc', 8080: 'http-proxy', 8443: 'https-alt'
        };
        return services[port] || 'unknown';
    }

    async getWhoisInfo(ip) {
        try {
            // Try using whois command if available
            const output = execSync(`whois ${ip} 2>&1 | head -80`, { timeout: 5000, encoding: 'utf8' });
            return output;
        } catch (e) {
            return null;
        }
    }

    async fingerprintOS(ip) {
        const hints = {
            likely_os: 'unknown',
            confidence: 0,
            indicators: [],
            ttl: null,
            tcp_window: null,
            nmap: null
        };

        try {
            // nmap OS detection (requires root) - most accurate signal
            try {
                const output = execSync(`nmap -O --osscan-guess ${ip} 2>&1 | head -80`, { timeout: 30000, encoding: 'utf8' });
                const running = output.match(/Running: ([^\n]+)/);
                const osDetails = output.match(/OS details: ([^\n]+)/);
                const osMatch = output.match(/OS match: ([^\n]+)/);
                if (running) {
                    hints.likely_os = running[1].trim();
                    hints.confidence += 75;
                    hints.indicators.push('nmap_running');
                    hints.nmap = running[1].trim();
                } else if (osDetails) {
                    hints.likely_os = osDetails[1].trim();
                    hints.confidence += 65;
                    hints.indicators.push('nmap_os_details');
                    hints.nmap = osDetails[1].trim();
                } else if (osMatch) {
                    hints.likely_os = osMatch[1].trim();
                    hints.confidence += 55;
                    hints.indicators.push('nmap_os_match');
                    hints.nmap = osMatch[1].trim();
                }
            } catch (e) {}

            // TTL-based OS guessing from ping
            try {
                const output = execSync(`ping -c 1 -W 2 ${ip} 2>&1 | grep -i ttl`, { timeout: 5000, encoding: 'utf8' });
                const ttlMatch = output.match(/ttl=(\d+)/i);
                if (ttlMatch) {
                    const ttl = parseInt(ttlMatch[1], 10);
                    hints.ttl = ttl;
                    // Subtract TTL hops: initial TTL minus observed = hops (approx)
                    // Common initial TTLs: Linux 64, Windows 128, Cisco 255, FreeBSD 64, Solaris 255, AIX 254
                    if (ttl >= 55 && ttl <= 64) {
                        hints.likely_os = hints.likely_os === 'unknown' ? 'Linux/Unix' : hints.likely_os;
                        hints.confidence += 20;
                        hints.indicators.push(`ttl_${ttl}_linux`);
                    } else if (ttl >= 100 && ttl <= 128) {
                        hints.likely_os = hints.likely_os === 'unknown' ? 'Windows' : hints.likely_os;
                        hints.confidence += 20;
                        hints.indicators.push(`ttl_${ttl}_windows`);
                    } else if (ttl >= 240 && ttl <= 255) {
                        hints.likely_os = hints.likely_os === 'unknown' ? 'Cisco/Network-device' : hints.likely_os;
                        hints.confidence += 20;
                        hints.indicators.push(`ttl_${ttl}_network`);
                    } else if (ttl >= 200 && ttl <= 239) {
                        hints.likely_os = hints.likely_os === 'unknown' ? 'AIX/HP-UX' : hints.likely_os;
                        hints.confidence += 15;
                        hints.indicators.push(`ttl_${ttl}_unix_vendor`);
                    }
                }
            } catch (e) {}

            // TCP initial window size hints via nmap service scan
            try {
                const output = execSync(`nmap -sS --version-intensity 0 ${ip} 2>&1 | head -40`, { timeout: 20000, encoding: 'utf8' });
                const winMatch = output.match(/Window size: (\d+)/);
                if (winMatch) {
                    hints.tcp_window = parseInt(winMatch[1], 10);
                }
            } catch (e) {}
        } catch (e) {}

        hints.confidence = Math.min(hints.confidence, 100);
        return hints;
    }

    isLikelyVPN(intel) {
        if (intel.vpn_detection.is_tor) return true;
        if (intel.vpn_detection.is_vpn && intel.vpn_detection.confidence >= 40) return true;
        if (intel.vpn_detection.is_proxy && intel.vpn_detection.confidence >= 40) return true;
        if (intel.vpn_detection.is_hosting && intel.vpn_detection.confidence >= 40) return true;

        // Check geolocation org - hosting providers are common VPN/proxy sources
        if (intel.geolocation.org) {
            const org = intel.geolocation.org.toLowerCase();
            const hostingProviders = ['amazon', 'microsoft', 'google', 'digitalocean', 'linode', 'vultr', 'ovh', 'hetzner', 'rackspace'];
            for (const provider of hostingProviders) {
                if (org.includes(provider)) {
                    return true;
                }
            }
        }

        return false;
    }

    generateSummary(intel) {
        const parts = [];
        parts.push(`IP: ${intel.ip}`);
        if (intel.geolocation.city && intel.geolocation.country) {
            parts.push(`Location: ${intel.geolocation.city}, ${intel.geolocation.country}`);
        } else if (intel.geolocation.country) {
            parts.push(`Country: ${intel.geolocation.country}`);
        }
        if (intel.geolocation.org) {
            parts.push(`ISP/Org: ${intel.geolocation.org}`);
        }
        if (intel.vpn_detection.asn) {
            parts.push(`ASN: ${intel.vpn_detection.asn}`);
        }
        parts.push(`VPN/Proxy: ${intel.vpn_likely ? 'LIKELY' : 'Unclear'}`);
        if (intel.vpn_detection.is_tor) parts.push(`TOR: YES`);
        if (intel.vpn_detection.is_hosting) parts.push(`Hosting: YES`);
        if (intel.os_hints.likely_os !== 'unknown') {
            parts.push(`OS: ${intel.os_hints.likely_os} (${intel.os_hints.confidence}% confidence)`);
        }
        if (intel.os_hints.ttl) parts.push(`TTL: ${intel.os_hints.ttl}`);
        if (intel.ports.length > 0) {
            const portDetail = intel.ports.map(p => {
                let s = `${p.port}`;
                if (p.banner) s += ` [${p.banner.slice(0, 60)}]`;
                return s;
            }).join(', ');
            parts.push(`Open ports: ${portDetail}`);
        } else {
            parts.push(`Open ports: None detected (or filtered)`);
        }
        if (intel.reverse_dns && intel.reverse_dns.length > 0) {
            parts.push(`Reverse DNS: ${intel.reverse_dns[0]}`);
        }
        return parts.join(' | ');
    }

    computeThreatScore(intel) {
        let score = 0;
        const flags = [];
        // VPN/proxy/Tor hosting raises suspicion
        if (intel.vpn_detection.is_tor) { score += 40; flags.push('tor'); }
        if (intel.vpn_detection.is_vpn && intel.vpn_detection.confidence >= 40) { score += 25; flags.push('vpn'); }
        if (intel.vpn_detection.is_proxy && intel.vpn_detection.confidence >= 40) { score += 25; flags.push('proxy'); }
        if (intel.vpn_detection.is_hosting) { score += 15; flags.push('hosting'); }
        // Many open ports suggests exposed services / scanning target
        if (intel.ports.length >= 5) { score += 15; flags.push('many_ports'); }
        if (intel.ports.length >= 10) { score += 15; flags.push('many_ports_extra'); }
        // SSH exposed on a non-admin host is a common brute-force target
        if (intel.ports.some(p => p.port === 22)) { score += 10; flags.push('ssh_exposed'); }
        // RDP exposed
        if (intel.ports.some(p => p.port === 3389)) { score += 15; flags.push('rdp_exposed'); }
        // Database ports exposed
        if (intel.ports.some(p => p.port === 3306)) { score += 10; flags.push('mysql_exposed'); }
        if (intel.ports.some(p => p.port === 6379)) { score += 10; flags.push('redis_exposed'); }
        // No reverse DNS can indicate a compromised / dynamically assigned host
        if (!intel.reverse_dns || intel.reverse_dns.length === 0) { score += 5; flags.push('no_ptr'); }
        return {
            score: Math.min(score, 100),
            level: score >= 60 ? 'high' : score >= 30 ? 'medium' : score >= 10 ? 'low' : 'minimal',
            flags
        };
    }

    httpGet(url) {
        return new Promise((resolve) => {
            const protocol = url.startsWith('https') ? https : http;
            const req = protocol.get(url, { timeout: 5000, headers: { 'User-Agent': 'ServerDefender/1.0' } }, (res) => {
                let data = '';
                res.on('data', chunk => data += chunk);
                res.on('end', () => {
                    try {
                        if (res.headers['content-type'] && res.headers['content-type'].includes('json')) {
                            resolve(JSON.parse(data));
                        } else {
                            resolve(data);
                        }
                    } catch (e) {
                        resolve(data);
                    }
                });
            });
            req.on('error', () => resolve(null));
            req.on('timeout', () => { req.destroy(); resolve(null); });
        });
    }

    saveIntel(ip, intel) {
        try {
            const filename = `${ip.replace(/[:.]/g, '_')}_${Date.now()}.json`;
            const filepath = path.join(this.reconDir, filename);
            fs.writeFileSync(filepath, JSON.stringify(intel, null, 2));
        } catch (e) {
            console.error(`[RECON] Failed to save intel for ${ip}:`, e.message);
        }
    }

    logIntel(ip, intel) {
        if (this.defender.forensics) {
            try {
                const logFile = path.join(this.defender.forensics.logDir, 'attacker_recon.jsonl');
                fs.appendFileSync(logFile, JSON.stringify({
                    timestamp: new Date().toISOString(),
                    ip: ip,
                    summary: intel.summary,
                    vpn_likely: intel.vpn_likely,
                    is_tor: intel.vpn_detection.is_tor,
                    location: intel.geolocation,
                    os: intel.os_hints,
                    open_ports: intel.ports
                }) + '\n');
            } catch (e) {}
        }
        
        // Also log to console
        console.log(`\x1b[35m[RECON] Intelligence report for ${ip}:\x1b[0m`);
        console.log(`\x1b[35m  ${intel.summary}\x1b[0m`);
    }

    getIntel(ip) {
        return this.reconData.get(ip);
    }

    getAllIntel() {
        return Array.from(this.reconData.entries()).map(([ip, data]) => ({ ip, ...data }));
    }
}

module.exports = AttackerRecon;
