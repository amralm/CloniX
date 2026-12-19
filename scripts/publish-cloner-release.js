#!/usr/bin/env node
'use strict';

/**
 * [RELEASE PIPELINE] Official E-Plus Cloner APK Publisher (Cloudflare R2 + Signed Admin Panel Manifest).
 * Mirrors `Eplus-Bot-src/scripts/publish-release.js` SSOT:
 *   1. Computes streaming SHA-256 & byte size of `releases/E-Plus-Cloner-v<version>.apk`.
 *   2. Uploads to `cloner/v<version>/E-Plus-Cloner-v<version>.apk` in Cloudflare R2 (`R2_RELEASES_BUCKET`)
 *      using pure Node.js AWS SigV4 (zero external SDK dependencies).
 *   3. Calls `POST /api/admin/cloner/releases/publish` so the server signs `CLONER_UPDATE_V1` with RSA-4096
 *      and syncs `cloner/latest.json` + root `latest.json` (`eplus-bot.pages.dev` + Bot + Phone Self-Updater).
 *
 * Usage:
 *   node scripts/publish-cloner-release.js --version 2.2.0 --code 4 [--mandatory true] [--dry-run]
 */

const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const https = require('https');

const ROOT = path.resolve(__dirname, '..');
const BOT_ENV = path.resolve(ROOT, '..', 'Eplus-Bot-src', '.env.release');
const BOT_ENV_LOCAL = path.resolve(ROOT, '..', 'Eplus-Bot-src', '.env.release.local');

function loadDotEnv(fp) {
    if (!fp || !fs.existsSync(fp)) return;
    for (const line of fs.readFileSync(fp, 'utf8').split(/\r?\n/)) {
        const t = line.trim();
        if (!t || t.startsWith('#')) continue;
        const eq = t.indexOf('=');
        if (eq <= 0) continue;
        const k = t.slice(0, eq).trim();
        let v = t.slice(eq + 1).trim();
        if ((v.startsWith('"') && v.endsWith('"')) || (v.startsWith("'") && v.endsWith("'"))) v = v.slice(1, -1);
        if (process.env[k] === undefined) process.env[k] = v;
    }
}
loadDotEnv(path.join(ROOT, '.env.release'));
loadDotEnv(BOT_ENV_LOCAL);
loadDotEnv(BOT_ENV);

function parseArgs(argv) {
    const out = {};
    for (let i = 2; i < argv.length; i++) {
        if (!argv[i].startsWith('--')) continue;
        const k = argv[i].slice(2);
        const nxt = argv[i + 1];
        if (nxt === undefined || nxt.startsWith('--')) out[k] = 'true';
        else { out[k] = nxt; i++; }
    }
    return out;
}

function sha256FileSync(fp) {
    const h = crypto.createHash('sha256');
    const buf = fs.readFileSync(fp);
    h.update(buf);
    return { sha256: h.digest('hex'), sizeBytes: buf.length, buffer: buf };
}

function rfc3986(s) {
    return encodeURIComponent(s).replace(/[!'()*]/g, c => '%' + c.charCodeAt(0).toString(16).toUpperCase());
}

function hmac(key, data) { return crypto.createHmac('sha256', key).update(data, 'utf8').digest(); }

function putToR2({ endpointUrl, bucket, objectKey, body, contentType, accessKeyId, secretAccessKey }) {
    const base = new URL(endpointUrl);
    const basePath = base.pathname.replace(/\/+$/, '');
    const uri = `${basePath}/${rfc3986(bucket)}/${objectKey.split('/').filter(Boolean).map(rfc3986).join('/')}`;
    const target = new URL(`${base.origin}${uri}`);
    const amzDate = new Date().toISOString().replace(/[:-]|\.\d{3}/g, '');
    const dateStamp = amzDate.slice(0, 8);
    const payloadHash = crypto.createHash('sha256').update(body).digest('hex');
    const cacheControl = 'public, max-age=31536000, immutable';
    const canonicalHeaders = `cache-control:${cacheControl}\ncontent-type:${contentType}\nhost:${target.host}\nx-amz-content-sha256:${payloadHash}\nx-amz-date:${amzDate}\n`;
    const signedHeaders = 'cache-control;content-type;host;x-amz-content-sha256;x-amz-date';
    const canonicalReq = ['PUT', uri, '', canonicalHeaders, signedHeaders, payloadHash].join('\n');
    const scope = `${dateStamp}/auto/s3/aws4_request`;
    const strToSign = ['AWS4-HMAC-SHA256', amzDate, scope, crypto.createHash('sha256').update(canonicalReq, 'utf8').digest('hex')].join('\n');
    const kSign = hmac(hmac(hmac(hmac('AWS4' + secretAccessKey, dateStamp), 'auto'), 's3'), 'aws4_request');
    const sig = crypto.createHmac('sha256', kSign).update(strToSign, 'utf8').digest('hex');

    return new Promise((resolve, reject) => {
        const req = https.request(target, {
            method: 'PUT',
            headers: {
                'Cache-Control': cacheControl,
                'Content-Length': String(body.length),
                'Content-Type': contentType,
                Host: target.host,
                'x-amz-content-sha256': payloadHash,
                'x-amz-date': amzDate,
                Authorization: `AWS4-HMAC-SHA256 Credential=${accessKeyId}/${scope}, SignedHeaders=${signedHeaders}, Signature=${sig}`
            }
        }, res => {
            let txt = '';
            res.on('data', d => { txt += d; });
            res.on('end', () => res.statusCode >= 200 && res.statusCode < 300 ? resolve() : reject(new Error(`R2 HTTP ${res.statusCode}: ${txt}`)));
        });
        req.on('error', reject);
        req.end(body);
    });
}

function postJson(urlStr, headers, bodyObj) {
    const u = new URL(urlStr);
    const data = Buffer.from(JSON.stringify(bodyObj), 'utf8');
    return new Promise((resolve, reject) => {
        const req = https.request(u, {
            method: 'POST',
            headers: Object.assign({ 'Content-Type': 'application/json', 'Content-Length': String(data.length) }, headers)
        }, res => {
            let txt = '';
            res.on('data', d => { txt += d; });
            res.on('end', () => resolve({ status: res.statusCode, body: txt }));
        });
        req.on('error', reject);
        req.end(data);
    });
}

async function main() {
    const args = parseArgs(process.argv);
    const version = String(args.version || '2.2.0').trim().replace(/^v/i, '');
    const versionCode = parseInt(args.code || '4', 10);
    const apkFile = path.resolve(args.apk || path.join(ROOT, 'releases', `E-Plus-Cloner-v${version}.apk`));
    if (!fs.existsSync(apkFile)) throw new Error(`APK not found: ${apkFile}`);

    const { sha256, sizeBytes, buffer } = sha256FileSync(apkFile);
    const publicBase = (process.env.R2_RELEASES_PUBLIC_URL || 'https://pub-1c81ef27f92944b19e798d14fdb96eb9.r2.dev').replace(/\/+$/, '');
    const objectKey = `cloner/v${version}/E-Plus-Cloner-v${version}.apk`;
    const downloadUrl = `${publicBase}/${objectKey}`;

    console.log(`[CLONER-PUBLISH] v${version} (code=${versionCode}) | size=${sizeBytes} | sha256=${sha256}`);
    if (args['dry-run'] === 'true') {
        console.log('[CLONER-PUBLISH] Dry-run OK ->', downloadUrl);
        return;
    }

    const endpointUrl = process.env.R2_ENDPOINT_URL;
    const bucket = process.env.R2_RELEASES_BUCKET;
    const accessKeyId = process.env.R2_ACCESS_KEY_ID;
    const secretAccessKey = process.env.R2_SECRET_ACCESS_KEY;
    if (endpointUrl && bucket && accessKeyId && secretAccessKey) {
        console.log(`[CLONER-PUBLISH] Uploading ${objectKey} to R2...`);
        await putToR2({
            endpointUrl, bucket, objectKey, body: buffer,
            contentType: 'application/vnd.android.package-archive',
            accessKeyId, secretAccessKey
        });
    }

    const serverUrl = (process.env.LICENSE_SERVER_URL || 'https://rewards-admin-panel-production.onrender.com').replace(/\/+$/, '');
    const adminKey = process.env.LICENSE_ADMIN_KEY || '';
    if (adminKey) {
        const res = await postJson(
            `${serverUrl}/api/admin/cloner/releases/publish`,
            { Authorization: `Bearer ${adminKey}`, 'X-API-Key': adminKey },
            {
            version,
            versionCode,
            mandatory: args.mandatory === 'true',
            updateType: args.mandatory === 'true' ? 'critical' : 'optional',
            downloadUrl,
            sha256,
            sizeBytes,
            changelog: String(args.changelog || 'تصميم جديد بالفضي البلاتيني مع اللمسة الزمردية|إضافة بطاقة حول البرنامج وزر التحقق من آخر التحديثات|إضافة زر Remove للمسح النهائي للنسخ|تحصين شامل ضد الانهيارات على أندرويد 14–16 وتحسين الأداء').split('|')
        });
        console.log(`[CLONER-PUBLISH] Server publish HTTP ${res.status}:`, res.body.slice(0, 240));
        if (res.status < 200 || res.status >= 300) {
            throw new Error(`Server publish failed with HTTP ${res.status}`);
        }
    }
}

main().catch(err => { console.error('[CLONER-PUBLISH] ERROR:', err.message); process.exit(1); });
