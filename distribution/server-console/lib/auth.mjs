import crypto from 'node:crypto';

export const COOKIE_NAME = 'fugu_console_token';

export function timingSafeEqualStr(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return false;
  const ab = Buffer.from(a, 'utf8');
  const bb = Buffer.from(b, 'utf8');
  if (ab.length !== bb.length) return false;
  return crypto.timingSafeEqual(ab, bb);
}

export function parseCookies(header) {
  const out = {};
  if (typeof header !== 'string' || header === '') return out;
  for (const part of header.split(';')) {
    const idx = part.indexOf('=');
    if (idx <= 0) continue;
    const key = part.slice(0, idx).trim();
    const raw = part.slice(idx + 1).trim();
    if (!key) continue;
    try {
      out[key] = decodeURIComponent(raw);
    } catch {
      out[key] = raw;
    }
  }
  return out;
}

export function tokenUrl(token, port) {
  return `http://127.0.0.1:${port}/?token=${token}`;
}

export function setCookieValue(token) {
  return `${COOKIE_NAME}=${token}; HttpOnly; SameSite=Strict; Path=/`;
}

export function createAuth({ token } = {}) {
  function isAuthenticated(req) {
    if (typeof token !== 'string' || token === '') return false;
    const headers = (req && req.headers) || {};
    const headerToken = headers['x-fugu-console-token'];
    if (typeof headerToken === 'string' && timingSafeEqualStr(headerToken, token)) {
      return true;
    }
    const cookies = parseCookies(headers.cookie);
    const cookieToken = cookies[COOKIE_NAME];
    return typeof cookieToken === 'string' && timingSafeEqualStr(cookieToken, token);
  }

  function checkHost(req, port) {
    const host = req?.headers?.host;
    if (typeof host !== 'string') return false;
    return host === `127.0.0.1:${port}` || host === `localhost:${port}`;
  }

  function checkOrigin(req, port) {
    const origin = req?.headers?.origin;
    if (origin === undefined || origin === null || origin === '') return null;
    return origin === `http://127.0.0.1:${port}` || origin === `http://localhost:${port}`;
  }

  return {
    token,
    cookieName: COOKIE_NAME,
    timingSafeEqualStr,
    parseCookies,
    isAuthenticated,
    checkHost,
    checkOrigin,
    tokenUrl: (t, p) => tokenUrl(t ?? token, p),
    setCookieValue: (t) => setCookieValue(t ?? token),
    cookieHeader: (t) => setCookieValue(t ?? token),
  };
}
