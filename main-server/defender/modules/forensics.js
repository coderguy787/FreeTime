/**
 * Forensics Logger Module
 * Comprehensive logging for investigation and evidence collection
 */

const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

const config = require('../config');
const logConfig = require('../honeypot_log_config.json').honeypot_log_config;

class ForensicsLogger {
    constructor(defender) {
        this.defender = defender;
        this.logDir = config.LOGGING.DIR;
        this.files = {};
    }

    initialize() {
        // Create log directories
        const dirs = [
            this.logDir,
            path.join(this.logDir, 'connections'),
            path.join(this.logDir, 'attacks'),
            path.join(this.logDir, 'blocks'),
            path.join(this.logDir, 'shells'),
            path.join(this.logDir, 'artifacts'),
            path.join(this.logDir, 'system'),
            path.join(this.logDir, 'ip_classification'),
        ];

        for (const dir of dirs) {
            if (!fs.existsSync(dir)) {
                fs.mkdirSync(dir, { recursive: true });
            }
        }

        this.writeJSON('system', {
            timestamp: new Date().toISOString(),
            event: 'forensics_logger_initialized',
            message: 'Forensics logger initialized'
        });
    }

    logConnection(clientInfo) {
        const entry = {
            timestamp: new Date().toISOString(),
            ip: clientInfo.ip,
            port: clientInfo.port,
            service: clientInfo.service,
            event: 'connection'
        };

        this.writeJSON('connections', entry);
    }

    logThreat(threatData) {
        const entry = {
            timestamp: new Date().toISOString(),
            ...threatData
        };

        this.writeJSON('attacks', entry);

        // Save artifact if exploit attempt
        if (threatData.severity === 'critical') {
            this.saveArtifact(threatData.ip, 'exploit', threatData.data);
        }
    }

    logBlock(ip, reason) {
        const entry = {
            timestamp: new Date().toISOString(),
            ip,
            reason,
            event: 'ip_blocked'
        };

        this.writeJSON('blocks', entry);
    }

    logAttackerSystem(systemInfo, ip) {
        const entry = {
            timestamp: new Date().toISOString(),
            attackerIP: ip,
            ...systemInfo
        };

        this.writeJSON('shells', entry);

        // Save system info as artifact
        this.saveArtifact(ip, 'system_info', JSON.stringify(systemInfo, null, 2));
    }

    logCommand(ip, command, output) {
        const entry = {
            timestamp: new Date().toISOString(),
            ip,
            command,
            output: output.substring(0, 1000),
            event: 'command_execution'
        };

        this.writeJSON('shells', entry);
    }

    saveArtifact(ip, type, content) {
        const timestamp = new Date().toISOString().replace(/[:.]/g, '-');
        const filename = `${timestamp}_${ip}_${type}`;
        const filepath = path.join(this.logDir, 'artifacts', filename);

        try {
            if (typeof content === 'string') {
                fs.writeFileSync(filepath, content, 'utf8');
            } else {
                fs.writeFileSync(filepath, content);
            }
        } catch (e) {
            console.error(`Failed to save artifact: ${e.message}`);
        }
    }

    writeJSON(category, entry) {
        const dir = path.join(this.logDir, category);
        if (!fs.existsSync(dir)) {
            fs.mkdirSync(dir, { recursive: true });
        }
        const filename = `${category}_${new Date().toISOString().split('T')[0]}.jsonl`;
        const filepath = path.join(dir, filename);

        try {
            fs.appendFileSync(filepath, JSON.stringify(entry) + '\n');
        } catch (e) {
            console.error(`Failed to write log: ${e.message}`);
        }
    }

    logIPClassification(ip, port, service, classification, details = {}) {
        const entry = {
            timestamp: new Date().toISOString(),
            ip,
            port,
            service,
            classification: classification.type,
            reason: classification.reason,
            ...details
        };

        this.writeJSON('ip_classification', entry);
    }

    getStats() {
        const stats = {
            connections: this.countFiles('connections'),
            attacks: this.countFiles('attacks'),
            blocks: this.countFiles('blocks'),
            shells: this.countFiles('shells'),
            artifacts: 0,
        };

        const artifactDir = path.join(this.logDir, 'artifacts');
        if (fs.existsSync(artifactDir)) {
            stats.artifacts = fs.readdirSync(artifactDir).length;
        }

        return stats;
    }

    countFiles(category) {
        const dir = path.join(this.logDir, category);
        if (!fs.existsSync(dir)) return 0;

        let count = 0;
        const files = fs.readdirSync(dir);
        for (const file of files) {
            if (file.endsWith('.jsonl')) {
                const content = fs.readFileSync(path.join(dir, file), 'utf8');
                count += content.split('\n').filter(line => line.trim()).length;
            }
        }
        return count;
    }

    close() {
        for (const file of Object.values(this.files)) {
            try {
                file.close();
            } catch (e) {}
        }
    }
}

module.exports = ForensicsLogger;
