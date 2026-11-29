/**
 * IP utilities
 * Every log field must contain a plain IPv4/IPv6 address, never an
 * IPv4-mapped form such as ::ffff:1.2.3.4.
 */

function normalizeIP(ip) {
    if (ip === null || ip === undefined) return '';
    let value = String(ip).trim().replace(/^"|"$/g, '').replace(/^'|'$/g, '');
    if (!value) return '';

    // [2001:db8::1] or [2001:db8::1]:443
    if (value.startsWith('[')) {
        const end = value.indexOf(']');
        if (end !== -1) value = value.slice(1, end);
    }

    // 1.2.3.4:443 (single IPv4 with a port, not an IPv6 literal)
    if (/^(?:\d{1,3}\.){3}\d{1,3}:\d{1,5}$/.test(value)) {
        value = value.slice(0, value.lastIndexOf(':'));
    }

    const lower = value.toLowerCase();
    if (lower === 'localhost' || lower === '::1' || lower === '0:0:0:0:0:0:0:1'
        || lower === '::ffff:127.0.0.1') {
        return '127.0.0.1';
    }
    if (lower.startsWith('::ffff:')) {
        value = value.slice(7);
    }
    // drop an IPv6 zone suffix (fe80::1%eth0)
    const pct = value.indexOf('%');
    if (pct !== -1) value = value.slice(0, pct);
    return value;
}

function isLoopback(ip) {
    const clean = normalizeIP(ip);
    return clean === '127.0.0.1' || clean === '::1' || clean === '';
}

module.exports = { normalizeIP, isLoopback };
