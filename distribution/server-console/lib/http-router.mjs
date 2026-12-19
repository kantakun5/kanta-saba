import fs from 'node:fs';
import http from 'node:http';
import { createAuth } from './auth.mjs';

export const SECURITY_HEADERS = Object.freeze({
  'Content-Security-Policy':
    "default-src 'self'; img-src 'self'; style-src 'self'; script-src 'self'",
  'X-Frame-Options': 'DENY',
  'X-Content-Type-Options': 'nosniff',
  'Referrer-Policy': 'no-referrer',
  'Cache-Control': 'no-store',
});

const STATIC_FILES = new Map([
  ['/', { file: 'index.html', contentType: 'text/html; charset=utf-8' }],
  ['/app.js', { file: 'app.js', contentType: 'text/javascript; charset=utf-8' }],
  ['/style.css', { file: 'style.css', contentType: 'text/css; charset=utf-8' }],
]);

const BODY_LIMIT_BYTES = 64 * 1024;
const SSE_MAX_CLIENTS = 5;
const ALLOWED_LEVELS = new Set(['ALL', 'INFO', 'WARN', 'ERROR', 'FATAL', 'DEBUG', 'TRACE']);
const FINGERPRINT_RE = /^[0-9a-f]{16}$/;

function statusForCode(code) {
  if (code === 'ACTION_UNKNOWN' || code === 'NOT_FOUND') return 404;
  if (code === 'UNAUTHORIZED') return 401;
  if (typeof code === 'string' && code.startsWith('FORBIDDEN_')) return 403;
  if (code === 'INVALID_INPUT') return 400;
  if (code === 'METHOD_NOT_ALLOWED') return 405;
  if (code === 'PAYLOAD_TOO_LARGE') return 413;
  if (code === 'RATE_LIMITED') return 429;
  const conflict = new Set([
    'SLOT_BUSY',
    'CONFIRM_REQUIRED',
    'CONFIRM_EXPIRED',
    'CONFIRM_MISMATCH',
    'OWNER_REQUIRED',
    'ACTION_UNAVAILABLE',
    'COORD_UNAVAILABLE',
    'PRECONDITION_MISSING',
    'RCON_UNAVAILABLE',
  ]);
  if (conflict.has(code)) return 409;
  return 500;
}

function defaultMessageJa(code) {
  const map = {
    ACTION_UNKNOWN: '未知のアクションです',
    NOT_FOUND: '見つかりません',
    UNAUTHORIZED: '認証が必要です',
    FORBIDDEN_HOST: '許可されていない Host です',
    FORBIDDEN_ORIGIN: '許可されていない Origin です',
    INVALID_INPUT: '入力が不正です',
    METHOD_NOT_ALLOWED: '許可されていないメソッドです',
    PAYLOAD_TOO_LARGE: 'リクエストボディが大きすぎます',
    RATE_LIMITED: 'リクエストの上限に達しています',
    SLOT_BUSY: 'スロットが使用中です',
    CONFIRM_REQUIRED: '確認が必要です',
    CONFIRM_EXPIRED: '確認の有効期限が切れました',
    CONFIRM_MISMATCH: '確認トークンが一致しません',
    OWNER_REQUIRED: 'coord-owner が必要です',
    ACTION_UNAVAILABLE: '実行できないアクションです',
    COORD_UNAVAILABLE: 'coord の状態を取得できません',
    PRECONDITION_MISSING: '実行前提が揃っていません',
    RCON_UNAVAILABLE: 'RCON に接続できません',
    INTERNAL: '内部エラーが発生しました',
  };
  return map[code] || '内部エラーが発生しました';
}

function makeError(code, messageJa) {
  const err = new Error(messageJa);
  err.code = code;
  err.messageJa = messageJa;
  return err;
}

export function toIso(value) {
  if (value === null || value === undefined) return null;
  if (typeof value === 'number') {
    return Number.isFinite(value) ? new Date(value).toISOString() : null;
  }
  if (value instanceof Date) {
    return Number.isNaN(value.getTime()) ? null : value.toISOString();
  }
  if (typeof value === 'string') {
    const trimmed = value.trim();
    if (/^\d+$/.test(trimmed)) {
      const n = Number(trimmed);
      if (Number.isFinite(n)) return new Date(n).toISOString();
    }
    const d = new Date(value);
    return Number.isNaN(d.getTime()) ? value : d.toISOString();
  }
  return value;
}

export function normalizeBanner(banner) {
  if (!banner || typeof banner !== 'object') {
    return {
      windowMinutes: 15,
      totalErrors: 0,
      newErrors: 0,
      knownErrors: 0,
      topError: null,
      lastErrorAt: null,
    };
  }
  return {
    ...banner,
    lastErrorAt:
      typeof banner.lastErrorAt === 'number'
        ? new Date(banner.lastErrorAt).toISOString()
        : (banner.lastErrorAt ?? null),
  };
}

export function flattenEntry(entry) {
  if (!entry || typeof entry !== 'object') return entry;
  const pattern =
    entry.pattern && typeof entry.pattern === 'object' ? entry.pattern : null;
  return {
    ...entry,
    firstSeen: toIso(entry.firstSeen),
    lastSeen: toIso(entry.lastSeen),
    causeJa: typeof pattern?.causeJa === 'string' ? pattern.causeJa : '',
    recommendationJa:
      typeof pattern?.recommendationJa === 'string' ? pattern.recommendationJa : '',
    suggestedActions: Array.isArray(pattern?.suggestedActions)
      ? [...pattern.suggestedActions]
      : [],
  };
}

export function createConsoleHttp({
  token,
  port,
  target,
  coordOwner,
  dataDir,
  version = '0.1.0',
  startedAt,
  stateCollector,
  actionEngine,
  digest,
  logBuffer,
  getLastLogAt,
  masker,
  onAfterAction,
} = {}) {
  const auth = createAuth({ token });
  const logs = Array.isArray(logBuffer) ? logBuffer : [];
  const startedAtValue =
    startedAt instanceof Date && !Number.isNaN(startedAt.getTime())
      ? startedAt.toISOString()
      : typeof startedAt === 'number' && Number.isFinite(startedAt)
        ? new Date(startedAt).toISOString()
        : typeof startedAt === 'string' && startedAt !== ''
          ? startedAt
          : new Date().toISOString();

  let boundPort =
    typeof port === 'number' && Number.isInteger(port) && port > 0 ? port : null;

  const staticCache = new Map();
  const sseClients = new Set();
  const sockets = new Set();

  function loadStatic(entry) {
    if (!staticCache.has(entry.file)) {
      const buf = fs.readFileSync(new URL(`../web/${entry.file}`, import.meta.url));
      staticCache.set(entry.file, buf);
    }
    return staticCache.get(entry.file);
  }

  function effectivePort() {
    if (boundPort) return boundPort;
    try {
      const addr = server.address();
      if (addr && typeof addr === 'object' && typeof addr.port === 'number') {
        return addr.port;
      }
    } catch {
      // ignore
    }
    return port;
  }

  function maskIfNeeded(value) {
    if (masker && typeof masker.maskDeep === 'function') {
      try {
        return masker.maskDeep(value);
      } catch {
        return value;
      }
    }
    return value;
  }

  function setSecurityHeaders(res) {
    for (const [name, value] of Object.entries(SECURITY_HEADERS)) {
      res.setHeader(name, value);
    }
  }

  function sendJson(res, status, obj) {
    const body = JSON.stringify(obj ?? {});
    res.statusCode = status;
    res.setHeader('Content-Type', 'application/json; charset=utf-8');
    res.setHeader('Content-Length', Buffer.byteLength(body));
    res.end(body);
  }

  function sendText(res, status, text) {
    const body = String(text ?? '');
    res.statusCode = status;
    res.setHeader('Content-Type', 'text/plain; charset=utf-8');
    res.setHeader('Content-Length', Buffer.byteLength(body));
    res.end(body);
  }

  function sendError(res, status, errorCode, messageJa) {
    sendJson(res, status, { ok: false, errorCode, messageJa });
  }

  function sendCodedError(res, err) {
    const code =
      err && typeof err.code === 'string' && err.code !== '' ? err.code : 'INTERNAL';
    const status = statusForCode(code);
    let messageJa;
    if (status === 500) {
      messageJa = '内部エラーが発生しました';
    } else if (typeof err?.messageJa === 'string' && err.messageJa !== '') {
      messageJa = err.messageJa;
    } else if (typeof err?.message === 'string' && err.message !== '') {
      messageJa = err.message;
    } else {
      messageJa = defaultMessageJa(code);
    }
    sendError(res, status, code, messageJa);
  }

  function suggestedActionViews(pattern) {
    const ids = Array.isArray(pattern?.suggestedActions) ? pattern.suggestedActions : [];
    let views = [];
    try {
      if (actionEngine && typeof actionEngine.listActions === 'function') {
        views = actionEngine.listActions() || [];
      }
    } catch {
      views = [];
    }
    const byId = new Map();
    for (const view of Array.isArray(views) ? views : []) {
      if (view && typeof view.id === 'string') byId.set(view.id, view);
    }
    return ids.map((id) => {
      const view = byId.get(id);
      if (view) {
        return {
          id: view.id,
          nameJa: typeof view.nameJa === 'string' ? view.nameJa : '',
          available: !!view.available,
          unavailableReason:
            view.unavailableReason !== undefined ? view.unavailableReason : null,
        };
      }
      return {
        id: String(id),
        nameJa: '',
        available: false,
        unavailableReason: 'アクションが見つかりません',
      };
    });
  }

  async function buildState() {
    let serverState = {
      server: {},
      players: { online: null, max: null, names: [] },
      tps: null,
      coord: null,
    };
    if (stateCollector && typeof stateCollector.collect === 'function') {
      serverState = await stateCollector.collect();
    }
    let bannerRaw = null;
    try {
      bannerRaw =
        digest && typeof digest.banner === 'function' ? digest.banner(Date.now()) : null;
    } catch {
      bannerRaw = null;
    }
    let errorList = [];
    try {
      errorList =
        digest && typeof digest.list === 'function' ? digest.list() : [];
    } catch {
      errorList = [];
    }
    if (!Array.isArray(errorList)) errorList = [];
    let actionsCount = { availableCount: 0, totalCount: 0 };
    try {
      if (actionEngine && typeof actionEngine.listActions === 'function') {
        const acts = actionEngine.listActions() || [];
        const arr = Array.isArray(acts) ? acts : [];
        actionsCount = {
          availableCount: arr.filter((a) => a && a.available).length,
          totalCount: arr.length,
        };
      }
    } catch {
      actionsCount = { availableCount: 0, totalCount: 0 };
    }
    const top = errorList.slice(0, 5).map((e) => ({
      fingerprint: e?.fingerprint,
      level: e?.level,
      source: e?.source,
      titleJa: e?.titleJa,
      count: e?.count,
      lastSeen: toIso(e?.lastSeen),
      isNew: e?.isNew,
    }));
    return {
      generatedAt: new Date().toISOString(),
      server: serverState?.server ?? {},
      players: serverState?.players ?? { online: null, max: null, names: [] },
      tps: serverState?.tps ?? null,
      coord: serverState?.coord ?? null,
      errors: { banner: normalizeBanner(bannerRaw), top },
      lastLogAt: typeof getLastLogAt === 'function' ? getLastLogAt() : null,
      logBufferSize: logs.length,
      actions: actionsCount,
      coordOwner: coordOwner ?? null,
    };
  }

  function parseIntParam(searchParams, name, defaultValue) {
    const raw = searchParams.get(name);
    if (raw === null) return defaultValue;
    if (!/^-?\d+$/.test(raw)) {
      throw makeError('INVALID_INPUT', `${name} は 1〜2000 の整数で指定してください`);
    }
    const n = Number(raw);
    if (!Number.isInteger(n) || n < 1 || n > 2000) {
      throw makeError('INVALID_INPUT', `${name} は 1〜2000 の整数で指定してください`);
    }
    return n;
  }

  function cleanupSse(client) {
    if (!sseClients.has(client)) return;
    sseClients.delete(client);
    if (client.heartbeatTimer) clearInterval(client.heartbeatTimer);
    if (client.stateTimer) clearInterval(client.stateTimer);
    client.heartbeatTimer = null;
    client.stateTimer = null;
    try {
      client.res.end();
    } catch {
      // ignore
    }
  }

  function broadcastLog(records) {
    const payload = `event: log\ndata: ${JSON.stringify({
      records: Array.isArray(records) ? records : [],
    })}\n\n`;
    for (const client of [...sseClients]) {
      try {
        client.res.write(payload);
      } catch {
        cleanupSse(client);
      }
    }
  }

  function broadcastAction(evt) {
    const payload = `event: action\ndata: ${JSON.stringify(evt ?? {})}\n\n`;
    for (const client of [...sseClients]) {
      try {
        client.res.write(payload);
      } catch {
        cleanupSse(client);
      }
    }
  }

  function sseClientCount() {
    return sseClients.size;
  }

  function readJsonBody(req) {
    return new Promise((resolve, reject) => {
      let total = 0;
      let tooLarge = false;
      let guard = 0;
      const chunks = [];
      req.on('data', (chunk) => {
        total += chunk.length;
        guard += chunk.length;
        if (guard > 1024 * 1024) {
          try {
            req.destroy();
          } catch {
            // ignore
          }
          reject(makeError('PAYLOAD_TOO_LARGE', 'リクエストボディが大きすぎます'));
          return;
        }
        if (tooLarge) return;
        if (total > BODY_LIMIT_BYTES) {
          tooLarge = true;
          chunks.length = 0;
          return;
        }
        chunks.push(chunk);
      });
      req.on('end', () => {
        if (tooLarge) {
          reject(makeError('PAYLOAD_TOO_LARGE', 'リクエストボディが大きすぎます'));
          return;
        }
        const text = Buffer.concat(chunks).toString('utf8').trim();
        if (!text) {
          resolve({});
          return;
        }
        try {
          const parsed = JSON.parse(text);
          if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
            resolve({});
          } else {
            resolve(parsed);
          }
        } catch {
          reject(makeError('INVALID_INPUT', 'JSON の形式が不正です'));
        }
      });
      req.on('error', (err) => {
        if (tooLarge) {
          reject(makeError('PAYLOAD_TOO_LARGE', 'リクエストボディが大きすぎます'));
        } else {
          reject(err);
        }
      });
    });
  }

  function serveStatic(res, pathname) {
    const entry = STATIC_FILES.get(pathname);
    if (!entry) {
      sendError(res, 404, 'NOT_FOUND', '見つかりません');
      return;
    }
    let buf;
    try {
      buf = loadStatic(entry);
    } catch {
      sendError(res, 404, 'NOT_FOUND', '見つかりません');
      return;
    }
    res.statusCode = 200;
    res.setHeader('Content-Type', entry.contentType);
    res.setHeader('Content-Length', buf.length);
    res.end(buf);
  }

  async function handleSse(req, res) {
    if (sseClients.size >= SSE_MAX_CLIENTS) {
      sendError(res, 429, 'RATE_LIMITED', 'SSE 接続が上限に達しています');
      return;
    }
    res.statusCode = 200;
    res.setHeader('Content-Type', 'text/event-stream; charset=utf-8');
    res.setHeader('Cache-Control', 'no-cache');
    res.setHeader('Connection', 'keep-alive');
    res.setHeader('X-Accel-Buffering', 'no');
    // Security headers were already set by the caller.
    const client = { res, heartbeatTimer: null, stateTimer: null };
    sseClients.add(client);
    const cleanup = () => cleanupSse(client);
    req.on('close', cleanup);
    res.on('close', cleanup);

    client.heartbeatTimer = setInterval(() => {
      try {
        res.write(': heartbeat\n\n');
      } catch {
        cleanup();
      }
    }, 15000);
    if (typeof client.heartbeatTimer.unref === 'function') client.heartbeatTimer.unref();

    client.stateTimer = setInterval(async () => {
      try {
        const state = await buildState();
        res.write(`event: state\ndata: ${JSON.stringify(state)}\n\n`);
      } catch {
        // keep the connection alive
      }
    }, 5000);
    if (typeof client.stateTimer.unref === 'function') client.stateTimer.unref();

    try {
      const state = await buildState();
      res.write(`event: state\ndata: ${JSON.stringify(state)}\n\n`);
    } catch {
      try {
        res.write(
          `event: state\ndata: ${JSON.stringify({
            generatedAt: new Date().toISOString(),
          })}\n\n`,
        );
      } catch {
        cleanup();
      }
    }
  }

  async function handle(req, res) {
    setSecurityHeaders(res);
    let url;
    try {
      url = new URL(req.url || '/', 'http://127.0.0.1');
    } catch {
      sendError(res, 400, 'INVALID_INPUT', '入力が不正です');
      return;
    }
    const pathname = url.pathname;
    const effPort = effectivePort();

    // Host validation applies to every request, including /healthz.
    if (!auth.checkHost(req, effPort)) {
      sendError(res, 403, 'FORBIDDEN_HOST', '許可されていない Host です');
      return;
    }

    const method = req.method || 'GET';
    if (method !== 'GET' && method !== 'POST') {
      sendError(res, 405, 'METHOD_NOT_ALLOWED', '許可されていないメソッドです');
      return;
    }

    if (pathname === '/healthz') {
      if (method !== 'GET') {
        sendError(res, 405, 'METHOD_NOT_ALLOWED', '許可されていないメソッドです');
        return;
      }
      sendJson(res, 200, { ok: true });
      return;
    }

    // Root: token exchange or authenticated index or plain-text 401.
    if (pathname === '/' && method === 'GET') {
      if (url.searchParams.has('token')) {
        const given = url.searchParams.get('token');
        if (typeof given === 'string' && auth.timingSafeEqualStr(given, token)) {
          res.setHeader('Set-Cookie', auth.setCookieValue(token));
          res.setHeader('Location', '/');
          res.statusCode = 302;
          res.setHeader('Content-Length', '0');
          res.end();
          return;
        }
        sendText(res, 401, '認証が必要です。起動コンソールに表示された URL を開いてください。');
        return;
      }
      if (!auth.isAuthenticated(req)) {
        sendText(res, 401, '認証が必要です。起動コンソールに表示された URL を開いてください。');
        return;
      }
      serveStatic(res, '/');
      return;
    }

    if (pathname.startsWith('/api/')) {
      if (!auth.isAuthenticated(req)) {
        sendError(res, 401, 'UNAUTHORIZED', '認証が必要です');
        return;
      }

      if (method === 'GET') {
        if (pathname === '/api/meta') {
          sendJson(res, 200, {
            tool: 'fugu-server-console',
            version,
            target: {
              slot: target?.slot,
              path: target?.path,
            },
            coordOwner: coordOwner ?? null,
            startedAt: startedAtValue,
            dataDir: dataDir ?? null,
          });
          return;
        }

        if (pathname === '/api/state') {
          try {
            const state = await buildState();
            sendJson(res, 200, state);
          } catch {
            sendError(res, 500, 'INTERNAL', '内部エラーが発生しました');
          }
          return;
        }

        if (pathname === '/api/logs') {
          try {
            const limit = parseIntParam(url.searchParams, 'limit', 200);
            const rawLevel = url.searchParams.get('level');
            let levelFilter = null;
            if (rawLevel !== null && rawLevel !== '') {
              const up = rawLevel.toUpperCase();
              if (!ALLOWED_LEVELS.has(up)) {
                throw makeError('INVALID_INPUT', 'level が不正です');
              }
              if (up !== 'ALL') levelFilter = up;
            }
            const rawSource = url.searchParams.get('source');
            let sourceFilter = null;
            if (rawSource !== null && rawSource !== '') {
              if (rawSource.length > 128) {
                throw makeError('INVALID_INPUT', 'source が長すぎます');
              }
              sourceFilter = rawSource.toLowerCase();
            }
            const rawQ = url.searchParams.get('q');
            let qFilter = null;
            if (rawQ !== null && rawQ !== '') {
              if (rawQ.length > 256) {
                throw makeError('INVALID_INPUT', 'q が長すぎます');
              }
              qFilter = rawQ.toLowerCase();
            }
            const rawErrorsOnly = url.searchParams.get('errorsOnly');
            const errorsOnly =
              rawErrorsOnly !== null &&
              (rawErrorsOnly === '1' || rawErrorsOnly.toLowerCase() === 'true');

            const matched = logs.filter((record) => {
              const lvl = String(record?.level || '').toUpperCase();
              if (levelFilter && lvl !== levelFilter) return false;
              if (errorsOnly && lvl !== 'ERROR' && lvl !== 'FATAL') return false;
              if (sourceFilter) {
                if (String(record?.source || '').toLowerCase() !== sourceFilter) return false;
              }
              if (qFilter) {
                const stackText = Array.isArray(record?.stack)
                  ? record.stack.join('\n')
                  : typeof record?.stack === 'string'
                    ? record.stack
                    : '';
                const haystack = [
                  record?.message ?? '',
                  record?.source ?? '',
                  record?.exceptionClass ?? '',
                  record?.exceptionMessage ?? '',
                  stackText,
                ]
                  .join('\n')
                  .toLowerCase();
                if (!haystack.includes(qFilter)) return false;
              }
              return true;
            });
            const records = matched.slice(-limit);
            sendJson(res, 200, { records: maskIfNeeded(records), total: matched.length });
          } catch (err) {
            sendCodedError(res, err);
          }
          return;
        }

        if (pathname === '/api/errors') {
          let bannerRaw = null;
          try {
            bannerRaw =
              digest && typeof digest.banner === 'function'
                ? digest.banner(Date.now())
                : null;
          } catch {
            bannerRaw = null;
          }
          let list = [];
          try {
            list = digest && typeof digest.list === 'function' ? digest.list() : [];
          } catch {
            list = [];
          }
          if (!Array.isArray(list)) list = [];
          sendJson(res, 200, {
            banner: normalizeBanner(bannerRaw),
            errors: list.map((e) => flattenEntry(e)),
          });
          return;
        }

        const errorDetailMatch = pathname.match(/^\/api\/errors\/([^/]+)$/);
        if (errorDetailMatch) {
          const fp = errorDetailMatch[1];
          if (!FINGERPRINT_RE.test(fp)) {
            sendError(res, 400, 'INVALID_INPUT', 'fingerprint が不正です');
            return;
          }
          let entry = null;
          try {
            entry = digest && typeof digest.get === 'function' ? digest.get(fp) : null;
          } catch {
            entry = null;
          }
          if (!entry) {
            sendError(res, 404, 'NOT_FOUND', 'エラーが見つかりません');
            return;
          }
          const allSamples = logs.filter((r) => r && r.fingerprint === fp);
          const samples = allSamples.slice(-5);
          sendJson(res, 200, {
            error: flattenEntry(entry),
            samples: maskIfNeeded(samples),
            pattern: entry.pattern ?? null,
            suggestedActions: suggestedActionViews(entry.pattern),
          });
          return;
        }

        if (pathname === '/api/actions') {
          try {
            const actions =
              actionEngine && typeof actionEngine.listActions === 'function'
                ? actionEngine.listActions()
                : [];
            sendJson(res, 200, { actions });
          } catch (err) {
            sendCodedError(res, err);
          }
          return;
        }

        if (pathname === '/api/audit') {
          try {
            const limit = parseIntParam(url.searchParams, 'limit', 100);
            const entries =
              actionEngine && typeof actionEngine.getAudit === 'function'
                ? actionEngine.getAudit(limit)
                : [];
            sendJson(res, 200, { entries: maskIfNeeded(entries) });
          } catch (err) {
            sendCodedError(res, err);
          }
          return;
        }

        if (pathname === '/api/events') {
          await handleSse(req, res);
          return;
        }

        sendError(res, 404, 'NOT_FOUND', '見つかりません');
        return;
      }

      // POST
      if (method === 'POST') {
        const actionMatch = pathname.match(/^\/api\/actions\/([^/]+)\/(prepare|execute)$/);
        if (!actionMatch) {
          sendError(res, 404, 'NOT_FOUND', '見つかりません');
          return;
        }
        let actionId;
        try {
          actionId = decodeURIComponent(actionMatch[1]);
        } catch {
          sendError(res, 400, 'INVALID_INPUT', '入力が不正です');
          return;
        }
        const phase = actionMatch[2];

        const contentType = req.headers['content-type'];
        const mainType =
          typeof contentType === 'string'
            ? contentType.split(';')[0].trim().toLowerCase()
            : '';
        if (mainType !== 'application/json') {
          sendError(res, 400, 'INVALID_INPUT', 'Content-Type は application/json が必要です');
          return;
        }

        const originCheck = auth.checkOrigin(req, effPort);
        if (originCheck !== null) {
          if (originCheck !== true) {
            sendError(res, 403, 'FORBIDDEN_ORIGIN', '許可されていない Origin です');
            return;
          }
        } else {
          const headerToken = req.headers['x-fugu-console-token'];
          if (
            !(typeof headerToken === 'string' && auth.timingSafeEqualStr(headerToken, token))
          ) {
            sendError(res, 403, 'FORBIDDEN_ORIGIN', '許可されていない Origin です');
            return;
          }
        }

        let body;
        try {
          body = await readJsonBody(req);
        } catch (err) {
          sendCodedError(res, err);
          return;
        }

        try {
          if (!actionEngine) {
            throw makeError('INTERNAL', '内部エラーが発生しました');
          }
          if (phase === 'prepare') {
            const view = await actionEngine.prepare(actionId);
            const viewObj =
              view && typeof view === 'object' && !Array.isArray(view) ? view : {};
            sendJson(res, 200, { ok: true, ...viewObj });
            return;
          }
          const result = await actionEngine.execute(actionId, body.confirmToken);
          try {
            if (typeof onAfterAction === 'function') {
              await onAfterAction(actionId, result);
            }
          } catch {
            // A cache-invalidation failure must not fail the action response.
          }
          broadcastAction({
            at: new Date().toISOString(),
            actionId,
            ok: !!result?.ok,
            summaryJa: typeof result?.summaryJa === 'string' ? result.summaryJa : '',
          });
          sendJson(res, 200, { ok: true, result });
          return;
        } catch (err) {
          sendCodedError(res, err);
          return;
        }
      }

      sendError(res, 404, 'NOT_FOUND', '見つかりません');
      return;
    }

    // Static files (fixed map only; everything else is 404).
    if (STATIC_FILES.has(pathname)) {
      if (method !== 'GET') {
        sendError(res, 405, 'METHOD_NOT_ALLOWED', '許可されていないメソッドです');
        return;
      }
      if (!auth.isAuthenticated(req)) {
        sendText(res, 401, '認証が必要です。起動コンソールに表示された URL を開いてください。');
        return;
      }
      serveStatic(res, pathname);
      return;
    }

    sendError(res, 404, 'NOT_FOUND', '見つかりません');
  }

  const server = http.createServer((req, res) => {
    handle(req, res).catch(() => {
      try {
        if (!res.headersSent) {
          sendError(res, 500, 'INTERNAL', '内部エラーが発生しました');
        } else if (!res.writableEnded) {
          res.end();
        }
      } catch {
        // ignore
      }
    });
  });

  server.on('connection', (socket) => {
    sockets.add(socket);
    socket.on('close', () => sockets.delete(socket));
  });

  async function listen(listenPort, host = '127.0.0.1') {
    const p = listenPort === undefined ? port : listenPort;
    const h = host || '127.0.0.1';
    if (server.listening) return server.address();
    return new Promise((resolve, reject) => {
      const onError = (err) => {
        server.off('listening', onListening);
        reject(err);
      };
      const onListening = () => {
        server.off('error', onError);
        const addr = server.address();
        if (addr && typeof addr === 'object' && typeof addr.port === 'number') {
          boundPort = addr.port;
        }
        resolve(addr);
      };
      server.once('error', onError);
      server.once('listening', onListening);
      server.listen(p, h);
    });
  }

  async function close() {
    for (const client of [...sseClients]) cleanupSse(client);
    if (!server.listening) {
      for (const socket of [...sockets]) {
        try {
          socket.destroy();
        } catch {
          // ignore
        }
      }
      return;
    }
    await new Promise((resolve) => {
      server.close(() => resolve());
      if (typeof server.closeIdleConnections === 'function') {
        try {
          server.closeIdleConnections();
        } catch {
          // ignore
        }
      }
      for (const socket of [...sockets]) {
        try {
          socket.destroy();
        } catch {
          // ignore
        }
      }
    });
  }

  return { server, listen, close, broadcastLog, broadcastAction, sseClientCount };
}
