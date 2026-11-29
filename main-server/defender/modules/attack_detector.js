/**
 * Attack Detection Module
 * Analyzes connections for malicious activity
 */

const config = require('../config');

class AttackDetector {
    constructor(defender) {
        this.defender = defender;
        this.patterns = this.loadAttackPatterns();
    }

    loadAttackPatterns() {
        return {
            // SQL Injection patterns
            sqlInjection: [
                /union\s+select/i,
                /insert\s+into/i,
                /drop\s+table/i,
                /delete\s+from/i,
                /update\s+.*set/i,
                /or\s+1\s*=\s*1/i,
                /'\s*or\s*'/i,
                /--\s*$/,
                /\/\*.*\*\//,
                /benchmark\s*\(/i,
                /sleep\s*\(/i,
                /load_file\s*\(/i,
                /into\s+outfile/i,
            ],

            // XSS patterns
            xss: [
                /<script[\s>]/i,
                /javascript:/i,
                /onerror\s*=/i,
                /onload\s*=/i,
                /document\.cookie/i,
                /document\.write/i,
                /eval\s*\(/i,
                /alert\s*\(/i,
                /confirm\s*\(/i,
            ],

            // Command Injection
            commandInjection: [
                /;\s*(cat|ls|pwd|id|whoami|uname)/i,
                /\|\s*(cat|ls|pwd|id|whoami|uname)/i,
                /`[^`]+`/,
                /\$\([^)]+\)/,
                /&&\s*(cat|ls|pwd|id|whoami|uname)/i,
                /wget\s+http/i,
                /curl\s+http/i,
                /nc\s+-/i,
                /netcat/i,
                /\/bin\/(ba)?sh/i,
            ],

            // Path Traversal
            pathTraversal: [
                /\.\.\//,
                /\.\.\\/,
                /%2e%2e/i,
                /%252e%252e/i,
                /\/etc\/passwd/i,
                /\/etc\/shadow/i,
                /\/proc\/self/i,
                /\/var\/log/i,
            ],

            // Exploit Patterns
            exploits: [
                /\/wp-admin/i,
                /\/wp-login/i,
                /\/phpmyadmin/i,
                /\/admin\.php/i,
                /\/config\.php/i,
                /\/\.env/i,
                /\/\.git/i,
                /\/backup/i,
                /\/debug/i,
                /\/test\.php/i,
                /\/shell\.php/i,
                /\/cmd\.php/i,
                /\/uploads\//i,
            ],

            // Brute Force Indicators
            bruteForce: [
                /username.*password/i,
                /login.*failed/i,
                /authentication.*error/i,
                /invalid.*credentials/i,
            ],

            // Reconnaissance
            reconnaissance: [
                /\/robots\.txt/i,
                /\/sitemap\.xml/i,
                /\/\.htaccess/i,
                /\/server-status/i,
                /\/server-info/i,
                /\/favicon\.ico/i,
                /HEAD\s+\/HTTP/i,
            ],
        };
    }

    async analyzeConnection(socket, clientInfo) {
        const ip = clientInfo.ip;
        const dataChunks = [];

        socket.on('error', () => {});
        socket.on('data', (data) => {
            const dataStr = data.toString('utf8');
            dataChunks.push(dataStr);

            // Analyze each chunk
            this.analyzeData(ip, dataStr, clientInfo);
        });

        socket.on('close', () => {
            // Analyze complete request
            const fullData = dataChunks.join('');
            if (fullData.length > 0) {
                this.analyzeCompleteRequest(ip, fullData, clientInfo);
            }
        });
    }

    analyzeData(ip, data, clientInfo) {
        // Check for attack patterns
        const threats = this.detectThreats(data);

        if (threats.length > 0) {
            for (const threat of threats) {
                this.defender.recordAttacker(ip, {
                    service: clientInfo.service,
                    threat: threat.type,
                    pattern: threat.pattern,
                    data: data.substring(0, 500),
                    isExploit: threat.severity === 'critical'
                });

                // Log the threat
                this.defender.forensics.logThreat({
                    ip,
                    service: clientInfo.service,
                    type: threat.type,
                    severity: threat.severity,
                    data: data.substring(0, 500)
                });

                console.log(`\x1b[31m[THREAT] ${ip} via ${clientInfo.service}: ${threat.type} (${threat.severity})\x1b[0m`);

                // Block if severe enough
                if (threat.severity === 'critical') {
                    this.defender.blockIP(ip, `exploit_attempt: ${threat.type}`);
                }
            }
        }

        // Check for brute force
        this.checkBruteForce(ip, data, clientInfo);
    }

    analyzeCompleteRequest(ip, data, clientInfo) {
        // Check for patterns in full request
        const lines = data.split('\r\n');

        // Check headers for suspicious user agents
        const userAgent = this.extractHeader(lines, 'User-Agent');
        if (userAgent) {
            this.checkUserAgent(ip, userAgent, clientInfo);
        }

        // Check Host header
        const host = this.extractHeader(lines, 'Host');
        if (host) {
            this.checkHostHeader(ip, host, clientInfo);
        }
    }

    analyzeNetworkConnection(srcIP, dstPort, service) {
        // Track connection attempts to protected ports
        this.defender.recordAttacker(srcIP, {
            service,
            type: 'connection',
            dstPort,
            isExploit: false
        });
    }

    detectThreats(data) {
        const threats = [];

        // Check each threat category
        for (const [category, patterns] of Object.entries(this.patterns)) {
            for (const pattern of patterns) {
                if (pattern.test(data)) {
                    threats.push({
                        type: category,
                        pattern: pattern.toString(),
                        severity: this.getSeverity(category)
                    });
                }
            }
        }

        return threats;
    }

    getSeverity(category) {
        const severityMap = {
            sqlInjection: 'critical',
            commandInjection: 'critical',
            xss: 'high',
            pathTraversal: 'high',
            exploits: 'critical',
            bruteForce: 'medium',
            reconnaissance: 'low'
        };
        return severityMap[category] || 'medium';
    }

    checkBruteForce(ip, data, clientInfo) {
        const attacker = this.defender.attackers.get(ip);
        if (!attacker) return;

        const recentAttempts = attacker.data
            .filter(d => d.timestamp > Date.now() - config.DETECTION.RATE_LIMIT_WINDOW)
            .length;

        if (recentAttempts > config.DETECTION.BRUTE_FORCE_THRESHOLD) {
            this.defender.blockIP(ip, 'brute_force');
        }
    }

    checkUserAgent(ip, userAgent, clientInfo) {
        const suspiciousAgents = [
            /nikto/i,
            /sqlmap/i,
            /nmap/i,
            /masscan/i,
            /hydra/i,
            /medusa/i,
            /burpsuite/i,
            /dirbuster/i,
            /gobuster/i,
            /ffuf/i,
            /feroxbuster/i,
            /zgrab/i,
            /httpx/i,
            /curl/i,  // curl is often used in attacks
            /wget/i,
            /python-requests/i,
            /go-http-client/i,
        ];

        for (const pattern of suspiciousAgents) {
            if (pattern.test(userAgent)) {
                this.defender.recordAttacker(ip, {
                    service: clientInfo.service,
                    type: 'suspicious_user_agent',
                    userAgent,
                    isExploit: true
                });
                break;
            }
        }
    }

    checkHostHeader(ip, host, clientInfo) {
        // Check for host header injection
        if (host.includes('..') || host.includes('@') || host.includes('\\')) {
            this.defender.recordAttacker(ip, {
                service: clientInfo.service,
                type: 'host_header_injection',
                host,
                isExploit: true
            });
        }
    }

    extractHeader(lines, headerName) {
        for (const line of lines) {
            if (line.toLowerCase().startsWith(headerName.toLowerCase() + ':')) {
                return line.substring(headerName.length + 1).trim();
            }
        }
        return null;
    }
}

module.exports = AttackDetector;
