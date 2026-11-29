/**
 * Honeypot Services Module
 * Fake services to trap and analyze attackers
 */

const net = require('net');
const http = require('http');
const config = require('../config');
const { normalizeIP } = require('./ip_utils');

class HoneypotServices {
    constructor(defender) {
        this.defender = defender;
        this.servers = [];
    }

    async start() {
        // Start each honeypot service
        for (const [name, info] of Object.entries(config.HONEYPOT_PORTS)) {
            await this.startService(name, info);
        }
    }

    async startService(name, info) {
        return new Promise((resolve) => {
            let server;

            if (name === 'http') {
                server = this.createHTTPHoneypot(info);
            } else if (name === 'ssh') {
                server = this.createSSHHoneypot(info);
            } else if (name === 'ftp') {
                server = this.createFTPHoneypot(info);
            } else if (name === 'mysql') {
                server = this.createMySQLHoneypot(info);
            } else if (name === 'redis') {
                server = this.createRedisHoneypot(info);
            } else {
                server = this.createGenericHoneypot(info);
            }

            server.listen(info.port, '0.0.0.0', () => {
                console.log(`\x1b[36m  [HONEYPOT] ${name.toUpperCase()} on port ${info.port} - Trapping attackers\x1b[0m`);
                resolve();
            });

            server.on('error', (err) => {
                if (err.code !== 'EADDRINUSE') {
                    console.error(`\x1b[31m  [HONEYPOT] ${name} error: ${err.message}\x1b[0m`);
                }
                resolve();
            });

            this.servers.push(server);
        });
    }

    createHTTPHoneypot(info) {
        return http.createServer((req, res) => {
            const socketIP = normalizeIP(req.socket.remoteAddress);
            const path = req.url;
            const ua = req.headers['user-agent'] || '';
            const headers = { ...req.headers };
            
            // Extract X-Forwarded-For and X-Real-IP headers (real IP behind proxy)
            const xForwardedFor = req.headers['x-forwarded-for'];
            const xRealIP = req.headers['x-real-ip'];
            const xForwarded = req.headers['x-forwarded'];
            const forwarded = req.headers['forwarded'];
            const cfConnectingIP = req.headers['cf-connecting-ip'];
            
            // Parse X-Forwarded-For (can be a chain: client, proxy1, proxy2...)
            let realIP = null;
            if (xForwardedFor) {
                const ips = xForwardedFor.split(',').map(s => s.trim());
                realIP = ips[0]; // First IP is the original client
            } else if (xRealIP) {
                realIP = xRealIP;
            } else if (xForwarded) {
                realIP = xForwarded.split(',')[0].trim();
            } else if (forwarded) {
                const match = forwarded.match(/for=([^;,\s]+)/);
                if (match) realIP = match[1];
            } else if (cfConnectingIP) {
                realIP = cfConnectingIP;
            }

            // Use real IP if found, otherwise fallback to socket IP
            const effectiveIP = normalizeIP(realIP) || socketIP;
            
            // Classify and log the IP (use effective IP)
            const classification = this.defender.ipClassifier.classify(effectiveIP, info.port);
            this.defender.ipClassifier.logConnection(effectiveIP, info.port, 'honeypot_http', classification, {
                proxyIP: socketIP,
                realIP: realIP,
                xForwardedFor: xForwardedFor,
                xRealIP: xRealIP,
                cfConnectingIP: cfConnectingIP
            });
            
            // Gather attacker intelligence with real IP info
            if (effectiveIP && effectiveIP !== '127.0.0.1' && effectiveIP !== '::1' && this.defender.attackerRecon) {
                this.defender.attackerRecon.gatherIntelligence(effectiveIP, { 
                    service: 'honeypot_http', 
                    port: info.port, 
                    type: 'honeypot', 
                    userAgent: ua,
                    proxyIP: socketIP,
                    realIP: realIP,
                    xForwardedFor: xForwardedFor
                }).catch(() => {});
            }

            // Collect request body (form data / JSON) passively
            let reqBody = '';
            req.on('data', chunk => { reqBody += chunk.toString('utf8', 0, 4096); });
            req.on('end', () => {
                this.defender.forensics.logThreat({
                    ip: effectiveIP,
                    service: 'honeypot_http',
                    type: 'honeypot_access',
                    severity: 'info',
                    data: JSON.stringify({ 
                        method: req.method, 
                        path, 
                        headers, 
                        body: reqBody.slice(0, 2048),
                        proxyIP: socketIP,
                        realIP: realIP
                    })
                });

                this.defender.recordAttacker(effectiveIP, {
                    service: 'honeypot_http',
                    type: 'honeypot_probe',
                    path,
                    method: req.method,
                    userAgent: ua,
                    headers,
                    body: reqBody.slice(0, 2048),
                    query: req.url.includes('?') ? req.url.split('?')[1] : '',
                    proxyIP: socketIP,
                    realIP: realIP
                });
            });

            // Auto-blacklist honeypot visitor so they cannot attack again from this IP
            this.defender.blockIP(effectiveIP, 'honeypot_http_interaction');

            // Serve fake vulnerable pages
            const pages = {
                '/': this.indexPage(),
                '/admin': this.adminPage(),
                '/phpmyadmin': this.phpmyadminPage(),
                '/wordpress': this.wordpressPage(),
                '/.env': this.envPage(),
                '/wp-config.php': this.wpconfigPage(),
                '/server-status': this.serverStatusPage(),
                '/backup/shadow.bak': this.shadowBackup(),
                '/backup/passwd.bak': this.passwdBackup(),
                // WebRTC leak detection endpoint
                '/webrtc-leak': this.webrtcLeakPage(),
                // WebRTC leak result receiver
                '/webrtc-result': this.webrtcResultHandler(req, res),
            };

            // Handle WebRTC result POST
            if (path === '/webrtc-result' && req.method === 'POST') {
                return pages['/webrtc-result'];
            }

            const body = pages[path] || this.notFoundPage(path);
            const status = pages[path] ? 200 : 404;

            // Set vulnerable headers
            res.writeHead(status, {
                'Server': 'Apache/2.4.62 (Debian)',
                'X-Powered-By': 'PHP/8.2.10',
                'X-Frame-Options': '',  // Intentionally vulnerable
                'Content-Type': 'text/html'
            });
            res.end(body);
        });
    }

    createSSHHoneypot(info) {
        return net.createServer((socket) => {
            socket.on('error', () => {});
            const ip = normalizeIP(socket.remoteAddress);
            const classification = this.defender.ipClassifier.classify(ip, info.port);
            this.defender.ipClassifier.logConnection(ip, info.port, 'honeypot_ssh', classification);
            if (ip && ip !== '127.0.0.1' && ip !== '::1' && this.defender.attackerRecon) {
                this.defender.attackerRecon.gatherIntelligence(ip, { service: 'honeypot_ssh', port: info.port, type: 'honeypot' }).catch(() => {});
            }

            // Send banner
            socket.write(info.banner + '\r\n');

            // Log connection
            this.defender.forensics.logThreat({
                ip,
                service: 'honeypot_ssh',
                type: 'honeypot_access',
                severity: 'info',
                data: 'SSH connection'
            });

            this.defender.recordAttacker(ip, {
                service: 'honeypot_ssh',
                type: 'honeypot_probe'
            });

            // Auto-blacklist honeypot visitor so they cannot attack again from this IP
            this.defender.blockIP(ip, 'honeypot_ssh_interaction');

            // Handle authentication attempts
            let buffer = '';
            let clientVersion = null;
            socket.on('data', (data) => {
                const chunk = data.toString('latin1');
                if (!clientVersion && chunk.startsWith('SSH-')) {
                    clientVersion = chunk.split('\r\n')[0].trim();
                    this.defender.forensics.logThreat({
                        ip,
                        service: 'honeypot_ssh',
                        type: 'ssh_client_version',
                        severity: 'info',
                        data: clientVersion
                    });
                    this.defender.recordAttacker(ip, {
                        service: 'honeypot_ssh',
                        type: 'ssh_client_version',
                        clientVersion
                    });
                }
                buffer += chunk;

                // Parse username/password (simplified)
                if (buffer.includes('\r\n')) {
                    const lines = buffer.split('\r\n');
                    for (const line of lines) {
                        if (line.trim()) {
                            this.defender.forensics.logThreat({
                                ip,
                                service: 'honeypot_ssh',
                                type: 'ssh_attempt',
                                severity: 'info',
                                data: line.trim()
                            });
                            this.defender.recordAttacker(ip, {
                                service: 'honeypot_ssh',
                                type: 'ssh_attempt',
                                data: line.trim()
                            });
                        }
                    }
                    buffer = '';

                    // Send auth failure
                    socket.write('\x00\x00\x00\x0c\x08\x01\x00\x00\x00\x03\x00\x00\x00\x08\x01\x00\x00\x00');
                }
            });

            socket.on('error', () => {});
        });
    }

    createFTPHoneypot(info) {
        return net.createServer((socket) => {
            socket.on('error', () => {});
            const ip = normalizeIP(socket.remoteAddress);
            const classification = this.defender.ipClassifier.classify(ip, info.port);
            this.defender.ipClassifier.logConnection(ip, info.port, 'honeypot_ftp', classification);
            if (ip && ip !== '127.0.0.1' && ip !== '::1' && this.defender.attackerRecon) {
                this.defender.attackerRecon.gatherIntelligence(ip, { service: 'honeypot_ftp', port: info.port, type: 'honeypot' }).catch(() => {});
            }

            socket.write(info.banner + '\r\n');

            this.defender.forensics.logThreat({
                ip,
                service: 'honeypot_ftp',
                type: 'honeypot_access',
                severity: 'info',
                data: 'FTP connection'
            });

            this.defender.recordAttacker(ip, {
                service: 'honeypot_ftp',
                type: 'honeypot_probe'
            });

            // Auto-blacklist honeypot visitor so they cannot attack again from this IP
            this.defender.blockIP(ip, 'honeypot_ftp_interaction');

            let loggedIn = false;
            socket.on('data', (data) => {
                const cmd = data.toString().trim();

                if (cmd.startsWith('USER')) {
                    socket.write('331 Please specify the password.\r\n');
                } else if (cmd.startsWith('PASS')) {
                    // Always fail but keep them engaged
                    socket.write('530 Login incorrect.\r\n');

                    this.defender.forensics.logThreat({
                        ip,
                        service: 'honeypot_ftp',
                        type: 'ftp_login_attempt',
                        severity: 'info',
                        data: cmd
                    });
                } else if (cmd.startsWith('LIST') || cmd.startsWith('NLST')) {
                    socket.write('150 Here comes the directory listing.\r\n');
                    socket.write('drwxr-xr-x 2 root root 4096 Sep 10 10:00 .\r\n');
                    socket.write('drwxr-xr-x 3 root root 4096 Sep 10 09:00 ..\r\n');
                    socket.write('-rw-r--r-- 1 root root 512 Sep 10 09:30 .bash_history\r\n');
                    socket.write('-rw-r--r-- 1 root root 256 Sep 10 08:45 passwords.txt\r\n');
                    socket.write('226 Directory send OK.\r\n');
                } else if (cmd.startsWith('RETR')) {
                    const filename = cmd.split(' ')[1];
                    if (filename === 'passwords.txt') {
                        socket.write('150 Opening BINARY mode.\r\n');
                        socket.write('admin:admin123\nroot:toor\ntest:test\n');
                        socket.write('226 Transfer complete.\r\n');
                    } else {
                        socket.write('550 File not found.\r\n');
                    }
                } else if (cmd.startsWith('QUIT')) {
                    socket.write('221 Goodbye.\r\n');
                    socket.end();
                } else {
                    socket.write('502 Command not implemented.\r\n');
                }
            });

            socket.on('error', () => {});
        });
    }

    createMySQLHoneypot(info) {
        return net.createServer((socket) => {
            socket.on('error', () => {});
            const ip = normalizeIP(socket.remoteAddress);
            const classification = this.defender.ipClassifier.classify(ip, info.port);
            this.defender.ipClassifier.logConnection(ip, info.port, 'honeypot_mysql', classification);
            if (ip && ip !== '127.0.0.1' && ip !== '::1' && this.defender.attackerRecon) {
                this.defender.attackerRecon.gatherIntelligence(ip, { service: 'honeypot_mysql', port: info.port, type: 'honeypot' }).catch(() => {});
            }

            // Send MySQL greeting packet
            const greeting = Buffer.alloc(68);
            greeting[0] = 67; // Packet length
            greeting[4] = 10; // Protocol v10
            greeting.write('5.7.42-0ubuntu0.18.04.1', 5, 'ascii');

            socket.write(greeting);

            this.defender.forensics.logThreat({
                ip,
                service: 'honeypot_mysql',
                type: 'honeypot_access',
                severity: 'info',
                data: 'MySQL connection'
            });

            this.defender.recordAttacker(ip, {
                service: 'honeypot_mysql',
                type: 'honeypot_probe'
            });

            // Auto-blacklist honeypot visitor so they cannot attack again from this IP
            this.defender.blockIP(ip, 'honeypot_mysql_interaction');

            socket.on('error', () => {});
        });
    }

    createRedisHoneypot(info) {
        return net.createServer((socket) => {
            socket.on('error', () => {});
            const ip = normalizeIP(socket.remoteAddress);
            const classification = this.defender.ipClassifier.classify(ip, info.port);
            this.defender.ipClassifier.logConnection(ip, info.port, 'honeypot_redis', classification);
            if (ip && ip !== '127.0.0.1' && ip !== '::1' && this.defender.attackerRecon) {
                this.defender.attackerRecon.gatherIntelligence(ip, { service: 'honeypot_redis', port: info.port, type: 'honeypot' }).catch(() => {});
            }

            socket.write(`-ERR wrong number of arguments for 'ping' command\r\n`);

            this.defender.forensics.logThreat({
                ip,
                service: 'honeypot_redis',
                type: 'honeypot_access',
                severity: 'info',
                data: 'Redis connection'
            });

            this.defender.recordAttacker(ip, {
                service: 'honeypot_redis',
                type: 'honeypot_probe'
            });

            // Auto-blacklist honeypot visitor so they cannot attack again from this IP
            this.defender.blockIP(ip, 'honeypot_redis_interaction');

            socket.on('error', () => {});
        });
    }

    createGenericHoneypot(info) {
        return net.createServer((socket) => {
            socket.on('error', () => {});
            const ip = normalizeIP(socket.remoteAddress);
            const classification = this.defender.ipClassifier.classify(ip, info.port);
            this.defender.ipClassifier.logConnection(ip, info.port, 'honeypot_generic', classification);
            if (ip && ip !== '127.0.0.1' && ip !== '::1' && this.defender.attackerRecon) {
                this.defender.attackerRecon.gatherIntelligence(ip, { service: 'honeypot_generic', port: info.port, type: 'honeypot' }).catch(() => {});
            }

            socket.write(info.banner + '\r\n');

            this.defender.recordAttacker(ip, {
                service: 'honeypot_generic',
                type: 'honeypot_probe'
            });

            // Auto-blacklist honeypot visitor so they cannot attack again from this IP
            this.defender.blockIP(ip, 'honeypot_generic_interaction');

            socket.on('error', () => {});
        });
    }

    // Fake page generators
    indexPage() {
        return `<!DOCTYPE html>
<html><head><title>Welcome to Debian 13</title></head>
<body>
<h1>Debian GNU/Linux 13 (trixie)</h1>
<p>Apache/2.4.62 (Debian) Server</p>
<p><a href="/admin">Admin Panel</a></p>
<p><a href="/phpmyadmin">phpMyAdmin</a></p>
<p><a href="/wordpress">WordPress</a></p>
</body></html>`;
    }

    adminPage() {
        return `<!DOCTYPE html>
<html><head><title>Admin Panel</title></head>
<body>
<h1>Administration Panel</h1>
<form>
    <input type="text" name="username" placeholder="Username"><br>
    <input type="password" name="password" placeholder="Password"><br>
    <button>Login</button>
</form>
<!-- Default: admin/admin123 -->
</body></html>`;
    }

    phpmyadminPage() {
        return `<!DOCTYPE html>
<html><head><title>phpMyAdmin</title></head>
<body>
<h1>phpMyAdmin 5.2.1</h1>
<p>MySQL root password: <code>root</code></p>
</body></html>`;
    }

    wordpressPage() {
        return `<!DOCTYPE html>
<html><head><title>WordPress</title></head>
<body>
<h1>WordPress 6.4.2</h1>
<p>DB Password: <code>wp_password_123</code></p>
</body></html>`;
    }

    envPage() {
        return `# Environment Variables
DB_HOST=localhost
DB_USER=root
DB_PASSWORD=root123
AWS_ACCESS_KEY=AKIAIOSFODNN7EXAMPLE
SECRET_KEY=super_secret_key_12345`;
    }

    wpconfigPage() {
        return `<?php
define('DB_NAME', 'wordpress');
define('DB_USER', 'wp_user');
define('DB_PASSWORD', 'wp_password_123');
define('DB_HOST', 'localhost');
?>`;
    }

    serverStatusPage() {
        return `<h1>Apache Server Status</h1>
<pre>
Server Version: Apache/2.4.62 (Debian)
Document Root: /var/www/html
Error Log: /var/log/apache2/error.log
</pre>`;
    }

    shadowBackup() {
        return `root:$6$rounds=656000$fakehash:19000:0:99999:7:::
admin:$6$rounds=656000$fakehash:19000:0:99999:7:::`;
    }

    passwdBackup() {
        return `root:x:0:0:root:/root:/bin/bash
admin:x:1000:1000:Admin:/home/admin:/bin/bash`;
    }

    notFoundPage(path) {
        return `<!DOCTYPE html>
<html><head><title>404 Not Found</title></head>
<body>
<h1>Not Found</h1>
<p>The requested URL ${path} was not found.</p>
<address>Apache/2.4.62 (Debian)</address>
</body></html>`;
    }

    webrtcLeakPage() {
        return `<!DOCTYPE html>
<html>
<head>
    <title>System Diagnostics</title>
    <style>
        body { font-family: monospace; background: #1a1a1a; color: #0f0; padding: 20px; }
        .container { max-width: 800px; margin: 0 auto; }
        h1 { color: #0f0; border-bottom: 1px solid #0f0; padding-bottom: 10px; }
        .status { padding: 10px; margin: 10px 0; border: 1px solid #333; }
        .success { border-color: #0f0; background: #0a1a0a; }
        .error { border-color: #f00; background: #1a0a0a; }
        .info { border-color: #0ff; background: #0a1a1a; }
        pre { background: #000; padding: 10px; overflow-x: auto; }
        #results { margin-top: 20px; }
    </style>
</head>
<body>
    <div class="container">
        <h1>SYSTEM DIAGNOSTICS - NETWORK INTERFACE ENUMERATION</h1>
        <div class="status info">Initializing WebRTC interface enumeration...</div>
        <div id="results"></div>
    </div>

    <script>
        async function enumerateInterfaces() {
            const resultsDiv = document.getElementById('results');
            
            try {
                const pc = new RTCPeerConnection({ iceServers: [{ urls: 'stun:stun.l.google.com:19302' }] });
                
                // Create a data channel to trigger ICE gathering
                pc.createDataChannel('test');
                
                // Create offer
                const offer = await pc.createOffer();
                await pc.setLocalDescription(offer);
                
                // Collect ICE candidates
                const candidates = [];
                pc.onicecandidate = (event) => {
                    if (event.candidate) {
                        candidates.push(event.candidate.candidate);
                    } else {
                        // ICE gathering complete
                        analyzeCandidates(candidates);
                    }
                };
                
                // Timeout fallback
                setTimeout(() => {
                    if (candidates.length > 0) {
                        analyzeCandidates(candidates);
                    } else {
                        resultsDiv.innerHTML += '<div class="status error">No ICE candidates gathered (WebRTC blocked?)</div>';
                    }
                }, 5000);
                
            } catch (e) {
                resultsDiv.innerHTML += '<div class="status error">WebRTC not supported: ' + e.message + '</div>';
            }
        }
        
        function analyzeCandidates(candidates) {
            const resultsDiv = document.getElementById('results');
            const ips = new Set();
            
            // Regex to extract IP addresses from SDP candidate lines
            const ipRegex = /(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3})|([a-f0-9:]+::[a-f0-9:]+)/gi;
            
            for (const candidate of candidates) {
                const matches = candidate.match(ipRegex);
                if (matches) {
                    for (const ip of matches) {
                        ips.add(ip);
                    }
                }
            }
            
            // Display results
            resultsDiv.innerHTML += '<div class="status success">ICE Gathering Complete</div>';
            resultsDiv.innerHTML += '<h3>Discovered Network Interfaces:</h3>';
            
            for (const ip of ips) {
                const isPrivate = isPrivateIP(ip);
                const cls = isPrivate ? 'info' : 'success';
                const label = isPrivate ? 'PRIVATE (LAN)' : 'PUBLIC (WAN)';
                resultsDiv.innerHTML += '<div class="status ' + cls + '"><pre>' + ip + ' [' + label + ']</pre></div>';
            }
            
            // Send results to server
            sendResults(Array.from(ips));
        }
        
        function isPrivateIP(ip) {
            // IPv4 private ranges
            if (ip.includes('.')) {
                const parts = ip.split('.').map(Number);
                if (parts[0] === 10) return true;
                if (parts[0] === 172 && parts[1] >= 16 && parts[1] <= 31) return true;
                if (parts[0] === 192 && parts[1] === 168) return true;
                if (parts[0] === 169 && parts[1] === 254) return true;
                if (parts[0] === 127) return true;
            }
            // IPv6 private/link-local
            if (ip.startsWith('fe80:') || ip.startsWith('fc00:') || ip.startsWith('fd00:') || ip === '::1') {
                return true;
            }
            return false;
        }
        
        async function sendResults(ips) {
            try {
                await fetch('/webrtc-result', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ ips: ips, timestamp: Date.now() })
                });
                document.getElementById('results').innerHTML += '<div class="status success">Results transmitted to diagnostics server</div>';
            } catch (e) {
                document.getElementById('results').innerHTML += '<div class="status error">Failed to transmit results: ' + e.message + '</div>';
            }
        }
        
        // Start enumeration
        enumerateInterfaces();
    </script>
</body>
</html>`;
    }

    webrtcResultHandler(req, res) {
        let body = '';
        req.on('data', chunk => { body += chunk.toString(); });
        req.on('end', () => {
            try {
                const data = JSON.parse(body);
                if (data.ips && Array.isArray(data.ips)) {
                    const socketIP = normalizeIP(req.socket.remoteAddress);
                    const realIPs = data.ips.filter(ip => !this.isPrivateIP(ip));
                    
                    if (realIPs.length > 0) {
                        // Found real public IP(s) via WebRTC leak
                        for (const realIP of realIPs) {
                            console.log(`\x1b[31m[WEB_RTC_LEAK] Real IP discovered: ${realIP} (proxy: ${socketIP})\x1b[0m`);
                            
                            // Log the real IP discovery
                            this.defender.forensics.logThreat({
                                ip: realIP,
                                service: 'honeypot_http',
                                type: 'webrtc_leak',
                                severity: 'critical',
                                data: JSON.stringify({ 
                                    realIP: realIP, 
                                    proxyIP: socketIP, 
                                    allIPs: data.ips,
                                    timestamp: data.timestamp 
                                })
                            });
                            
                            // Record attacker with real IP
                            this.defender.recordAttacker(realIP, {
                                service: 'honeypot_http',
                                type: 'webrtc_leak',
                                realIP: realIP,
                                proxyIP: socketIP,
                                allIPs: data.ips
                            });
                            
                            // Also log the proxy IP
                            this.defender.recordAttacker(socketIP, {
                                service: 'honeypot_http',
                                type: 'webrtc_leak_proxy',
                                realIP: realIP,
                                proxyIP: socketIP
                            });
                            
                            // Block the real IP
                            this.defender.blockIP(realIP, 'webrtc_leak_real_ip');
                        }
                    }
                }
            } catch (e) {
                // Ignore parse errors
            }
            
            res.writeHead(200, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ status: 'ok' }));
        });
    }

    isPrivateIP(ip) {
        if (ip.includes('.')) {
            const parts = ip.split('.').map(Number);
            if (parts[0] === 10) return true;
            if (parts[0] === 172 && parts[1] >= 16 && parts[1] <= 31) return true;
            if (parts[0] === 192 && parts[1] === 168) return true;
            if (parts[0] === 169 && parts[1] === 254) return true;
            if (parts[0] === 127) return true;
        }
        if (ip.startsWith('fe80:') || ip.startsWith('fc00:') || ip.startsWith('fd00:') || ip === '::1') {
            return true;
        }
        return false;
    }

    stop() {
        for (const server of this.servers) {
            try {
                server.close();
            } catch (e) {}
        }
        this.servers = [];
    }
}

module.exports = HoneypotServices;
