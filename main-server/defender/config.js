/**
 * Server Defender Configuration
 * Protects SecureChatApp master-server on Debian 13
 */

module.exports = {
    // Server identity
    SERVER_NAME: process.env.SERVER_NAME || 'freetime-master',
    SERVER_IP: process.env.SERVER_IP || '0.0.0.0',

    // Protected services (SecureChatApp master-server ports)
    // Matches start-all.sh: API=8443, Admin=3001, WebSocket=8080, Peer=9080
    PROTECTED_SERVICES: {
        publicHttps: { port: 443, name: 'PUBLIC-HTTPS' },
        api: { port: 8443, name: 'API-SERVER' },
        admin: { port: 3001, name: 'ADMIN-PANEL' },
        websocket: { port: 8080, name: 'WEBSOCKET-SERVICE' },
        peer: { port: 9080, name: 'PEER-NETWORK' },
        call: { port: 3002, name: 'CALL-SERVICE' },
        messaging: { port: 3003, name: 'MESSAGING-SERVICE' },
        polling: { port: 3004, name: 'POLLING-SERVICE' },
        peerManager: { port: 3005, name: 'PEER-MANAGER' },
    },

    // Honeypot decoy ports (fake services to trap attackers)
    HONEYPOT_PORTS: {
        ssh: { port: 2222, banner: 'SSH-2.0-OpenSSH_9.7p1 Debian-7' },
        http: { port: 8888, banner: 'Apache/2.4.62 (Debian)' },
        ftp: { port: 2121, banner: '220 (vsFTPd 3.0.5)' },
        mysql: { port: 3307, banner: '5.7.42-0ubuntu0.18.04.1' },
        redis: { port: 6380, banner: '6.0.16' },
    },

    // C2 Listener for reverse shells
    C2: {
        HOST: process.env.C2_HOST || '0.0.0.0',
        PORT: parseInt(process.env.C2_PORT || '4444'),
        CALLBACK_URL: process.env.CALLBACK_URL || '',
    },

    // Attack detection thresholds
    DETECTION: {
        BRUTE_FORCE_THRESHOLD: 5,      // Failed logins before block
        PORT_SCAN_THRESHOLD: 10,       // Ports probed before block
        EXPLOIT_THRESHOLD: 3,          // Exploit attempts before counter
        RATE_LIMIT_WINDOW: 60000,      // 1 minute window
        RATE_LIMIT_MAX: 100,           // Max requests per window
        BLOCK_DURATION: 3600000,       // 1 hour block
    },

    // Counter-attack settings
    COUNTER_ATTACK: {
        ENABLED: process.env.COUNTER_ATTACK === 'true',
        PAYLOAD_TYPE: 'meterpreter',   // meterpreter | reverse_tcp | reverse_python
        PAYLOAD_HOST: process.env.PAYLOAD_HOST || '0.0.0.0',
        PAYLOAD_PORT: parseInt(process.env.PAYLOAD_PORT || '8080'),
    },

    // Logging
    LOGGING: {
        DIR: process.env.LOG_DIR || __dirname + '/logs',
        LEVEL: process.env.LOG_LEVEL || 'info',
        MAX_SIZE: '50mb',
        MAX_FILES: 30,
    },

    // Alert webhooks
    ALERTS: {
        WEBHOOK_URL: process.env.ALERT_WEBHOOK || '',
        EMAIL_ENABLED: process.env.EMAIL_ALERTS === 'true',
        EMAIL_TO: process.env.ALERT_EMAIL || '',
    },

    // Whitelist (never block these IPs)
    WHITELIST: [
        '127.0.0.1',
        '::1',
        ...(process.env.WHITELIST_IPS || '').split(',').filter(Boolean),
    ],
};
