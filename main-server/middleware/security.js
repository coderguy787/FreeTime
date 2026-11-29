/**
 * Security Hardening Middleware for FreeTime Master Server
 *
 * Protects against:
 * - NoSQL injection ($gt, $ne, $where, $regex, etc.)
 * - Operator injection in query parameters
 * - Prototype pollution
 * - XSS via input sanitization
 * - Rate limiting enforcement
 * - Request size limits
 */

const helmet = require('helmet');
const rateLimit = require('express-rate-limit');

// NoSQL injection prevention - strips MongoDB operators from user input
function nosqlSanitize() {
    return (req, res, next) => {
        // Sanitize request body
        if (req.body && typeof req.body === 'object') {
            sanitizeObject(req.body);
        }
        // Sanitize query parameters
        if (req.query && typeof req.query === 'object') {
            sanitizeObject(req.query);
        }
        // Sanitize URL parameters
        if (req.params && typeof req.params === 'object') {
            sanitizeObject(req.params);
        }
        next();
    };
}

// Recursively strip MongoDB operators from objects
function sanitizeObject(obj) {
    if (Array.isArray(obj)) {
        obj.forEach(item => {
            if (item && typeof item === 'object') {
                sanitizeObject(item);
            }
        });
        return;
    }

    if (obj && typeof obj === 'object') {
        for (const key in obj) {
            if (Object.prototype.hasOwnProperty.call(obj, key)) {
                // Remove keys that start with $ (MongoDB operators)
                if (key.startsWith('$')) {
                    delete obj[key];
                    continue;
                }
                // Remove keys that contain dots (nested injection)
                if (key.includes('.')) {
                    delete obj[key];
                    continue;
                }
                // Recursively sanitize nested objects
                if (typeof obj[key] === 'object' && obj[key] !== null) {
                    sanitizeObject(obj[key]);
                }
                // Ensure string values don't contain operators
                if (typeof obj[key] === 'string') {
                    // Remove any $ operators embedded in strings
                    obj[key] = obj[key].replace(/\$[a-zA-Z]+/g, '');
                }
            }
        }
    }
}

// Input validation helpers
function validateInput(input, type, options = {}) {
    if (input === null || input === undefined) {
        return { valid: false, error: 'Input is required' };
    }

    switch (type) {
        case 'string':
            if (typeof input !== 'string') {
                return { valid: false, error: 'Must be a string' };
            }
            if (options.minLength && input.length < options.minLength) {
                return { valid: false, error: `Minimum length is ${options.minLength}` };
            }
            if (options.maxLength && input.length > options.maxLength) {
                return { valid: false, error: `Maximum length is ${options.maxLength}` };
            }
            if (options.pattern && !options.pattern.test(input)) {
                return { valid: false, error: 'Invalid format' };
            }
            // Check for SQL/NoSQL injection patterns
            if (/[<>{}$]/.test(input) && !options.allowSpecial) {
                return { valid: false, error: 'Invalid characters' };
            }
            break;

        case 'email':
            if (typeof input !== 'string' || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(input)) {
                return { valid: false, error: 'Invalid email format' };
            }
            break;

        case 'username':
            if (typeof input !== 'string' || !/^[a-zA-Z0-9._@-]+$/.test(input)) {
                return { valid: false, error: 'Invalid username format' };
            }
            break;

        case 'number':
            if (typeof input !== 'number' || isNaN(input)) {
                return { valid: false, error: 'Must be a number' };
            }
            if (options.min !== undefined && input < options.min) {
                return { valid: false, error: `Minimum value is ${options.min}` };
            }
            if (options.max !== undefined && input > options.max) {
                return { valid: false, error: `Maximum value is ${options.max}` };
            }
            break;

        case 'boolean':
            if (typeof input !== 'boolean') {
                return { valid: false, error: 'Must be a boolean' };
            }
            break;

        default:
            return { valid: false, error: 'Unknown validation type' };
    }

    return { valid: true };
}

// Prototype pollution prevention
function preventPrototypePollution() {
    return (req, res, next) => {
        const dangerousKeys = ['__proto__', 'constructor', 'prototype'];
        
        function checkObject(obj) {
            if (obj && typeof obj === 'object') {
                for (const key of dangerousKeys) {
                    if (Object.prototype.hasOwnProperty.call(obj, key)) {
                        delete obj[key];
                    }
                }
                for (const key in obj) {
                    if (Object.prototype.hasOwnProperty.call(obj, key)) {
                        checkObject(obj[key]);
                    }
                }
            }
        }
        
        checkObject(req.body);
        checkObject(req.query);
        checkObject(req.params);
        
        next();
    };
}

// Security headers configuration
function securityHeaders() {
    return helmet({
        contentSecurityPolicy: {
            directives: {
                defaultSrc: ["'self'"],
                styleSrc: ["'self'", "'unsafe-inline'"],
                scriptSrc: ["'self'"],
                imgSrc: ["'self'", "data:", "https:"],
                connectSrc: ["'self'", "wss:", "ws:"],
                fontSrc: ["'self'"],
                objectSrc: ["'none'"],
                mediaSrc: ["'self'"],
                frameSrc: ["'none'"]
            }
        },
        crossOriginEmbedderPolicy: false,
        hsts: {
            maxAge: 31536000,
            includeSubDomains: true,
            preload: true
        }
    });
}

// Rate limiter for authentication endpoints
const authLimiter = rateLimit({
    windowMs: 15 * 60 * 1000, // 15 minutes
    max: 5, // 5 attempts per window
    message: {
        error: 'Too many authentication attempts. Please try again later.',
        retryAfter: '15 minutes'
    },
    standardHeaders: true,
    legacyHeaders: false,
    skipSuccessfulRequests: true
});

// Rate limiter for general API
const apiLimiter = rateLimit({
    windowMs: 1 * 60 * 1000, // 1 minute
    max: 100, // 100 requests per minute
    message: {
        error: 'Too many requests. Please slow down.',
        retryAfter: '1 minute'
    },
    standardHeaders: true,
    legacyHeaders: false
});

// Rate limiter for file uploads
const uploadLimiter = rateLimit({
    windowMs: 1 * 60 * 1000, // 1 minute
    max: 10, // 10 uploads per minute
    message: {
        error: 'Too many uploads. Please slow down.',
        retryAfter: '1 minute'
    },
    standardHeaders: true,
    legacyHeaders: false
});

// MongoDB authentication setup
function setupMongoAuth(dbConnection) {
    const adminDb = dbConnection.getDatabase().admin();
    
    // Create admin user if it doesn't exist
    try {
        adminDb.createUser({
            user: 'admin',
            pwd: process.env.MONGODB_PASSWORD || 'change_me',
            roles: [
                { role: 'userAdminAnyDatabase', db: 'admin' },
                { role: 'readWriteAnyDatabase', db: 'admin' },
                { role: 'dbAdminAnyDatabase', db: 'admin' }
            ]
        });
        console.log('[SECURITY] Admin user created');
    } catch (err) {
        if (err.code === 11000 || err.codeName === 'DuplicateKey') {
            console.log('[SECURITY] Admin user already exists');
        } else {
            console.error('[SECURITY] Failed to create admin user:', err.message);
        }
    }
}

// Export all security functions
module.exports = {
    nosqlSanitize,
    sanitizeObject,
    validateInput,
    preventPrototypePollution,
    securityHeaders,
    authLimiter,
    apiLimiter,
    uploadLimiter,
    setupMongoAuth
};