import assert from 'node:assert/strict';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { after, before, test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { createConsoleHttp } from '../lib/http-router.mjs';
import { createMasker } from '../lib/secrets-mask.mjs';

const TOKEN = 'test-token-1234567890abcdef';
const RCON_PASSWORD = 'dummy-rcon-password-9f8e7d6c';
const COOKIE = `fugu_console_token=${TOKEN}`;
const DATA_DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'fugu-console-test-'));
const webDir = fileURLToPath(new URL('../web/', import.meta.url));

const logBuffer = [
  {
    id: 1,
    time: '12:00:01',
    level: 'ERROR',
    thread: 'Server thread/ERROR',
    source: 'FuguCore',
    message: 'Foo failed database is locked',
    exceptionClass: 'java.sql.SQLException',
    exceptionMessage: 'database is locked',
    stack: ['at example.Foo(Foo.java:10)'],
    fingerprint: '0123456789abcdef',
  },
  {
    id: 2,
    time: '12:00:02',
    level: 'INFO',
    thread: 'Server thread/INFO',
    source: 'FuguCore',
    message: 'hello foo bar',
    exceptionClass: '',
    exceptionMessage: '',
    stack: [],
    fingerprint: '1111111111111111',
  },
  {
    id: 3,
    time: '12:00:03',
    level: 'ERROR',
    thread: 'Server thread/ERROR',
    source: 'Other',
    message: 'FOO other failure',
    exceptionClass: 'java.lang.IllegalStateException',
    exceptionMessage: 'other failure',
    stack: [],
    fingerprint: '0123456789abcdef',
  },
  {
    id: 4,
    time: '12:00:04',
    level: 'WARN',
    thread: 'Server thread/WARN',
    source: 'Misc',
    message: 'foo warn only',
    exceptionClass: '',
    exceptionMessage: '',
    stack: [],
    fingerprint: '2222222222222222',
  },
  {
    id: 5,
    time: '12:00:05',
    level: 'ERROR',
    thread: 'Server thread/ERROR',
    source: 'SecretSource',
    message: `secret sample ${RCON_PASSWORD}`,
    exceptionClass: 'java.lang.RuntimeException',
    exceptionMessage: `failed ${TOKEN}`,
    stack: [`at example.Secret(${TOKEN})`],
    fingerprint: 'bbbbbbbbbbbbbbbb',
  },
];

const digestEntries = [
  {
    fingerprint: '0123456789abcdef',
    level: 'ERROR',
    source: 'FuguCore',
    exceptionClass: 'java.sql.SQLException',
    messageSample: 'database is locked',
    count: 3,
    firstSeen: 1700000000000,
    lastSeen: 1700000060000,
    isNew: true,
    patternId: 'db-locked',
    pattern: {
      id: 'db-locked',
      category: 'database',
      severity: 'error',
      titleJa: 'DB がロック競合しています',
      causeJa: '同時に DB へ書き込む処理が競合しています',
      recommendationJa: '競合する処理を順に実行してください',
      suggestedActions: ['refresh-state', 'nonexistent-action'],
    },
    titleJa: 'DB がロック競合しています',
    severity: 'error',
    category: 'database',
  },
  {
    fingerprint: 'aaaaaaaaaaaaaaaa',
    level: 'ERROR',
    source: 'Misc',
    exceptionClass: '',
    messageSample: 'unknown problem',
    count: 1,
    firstSeen: 1700000010000,
    lastSeen: 1700000010000,
    isNew: true,
    patternId: null,
    pattern: null,
    titleJa: '未分類のエラー（Misc）',
    severity: 'error',
    category: 'unknown',
  },
  {
    fingerprint: 'bbbbbbbbbbbbbbbb',
    level: 'ERROR',
    source: 'SecretSource',
    exceptionClass: 'java.lang.RuntimeException',
    messageSample: `failed with ${RCON_PASSWORD} and ${TOKEN}`,
    count: 1,
    firstSeen: 1700000020000,
    lastSeen: 1700000025000,
    isNew: true,
    patternId: 'secret-pattern',
    pattern: {
      id: 'secret-pattern',
      category: 'unknown',
      severity: 'error',
      titleJa: `タイトル ${RCON_PASSWORD}`,
      causeJa: `原因 ${TOKEN}`,
      recommendationJa: `推奨 ${RCON_PASSWORD}`,
      suggestedActions: ['refresh-state'],
    },
    titleJa: `タイトル ${RCON_PASSWORD}`,
    severity: 'error',
    category: 'unknown',
  },
];

const calls = {
  prepare: [],
  execute: [],
  auditLimits: [],
  afterAction: [],
};

function codedError(code, messageJa) {
  const err = new Error(messageJa);
  err.code = code;
  err.messageJa = messageJa;
  return err;
}

const fakeDigest = {
  list: () => digestEntries.map((e) => ({ ...e })),
  get: (fp) => {
    const found = digestEntries.find((e) => e.fingerprint === fp);
    return found ? { ...found } : null;
  },
  banner: () => ({
    windowMinutes: 15,
    totalErrors: 3,
    newErrors: 2,
    knownErrors: 1,
    topError: {
      fingerprint: '0123456789abcdef',
      titleJa: 'DB がロック競合しています',
      count: 2,
    },
    lastErrorAt: 1700000060000,
  }),
  ingest: () => {},
  reset: () => {},
  summaryFor: () => null,
};

const fakeStateCollector = {
  collect: async () => ({
    generatedAt: '2026-12-19T00:00:00.000Z',
    server: {
      running: true,
      portListening: true,
      sessionLock: false,
      sessionLockAt: null,
      pid: 1234,
      rcon: { enabled: true, ok: true, error: null },
    },
    players: { online: 1, max: 20, names: ['alice'] },
    tps: `19.8 rcon=${RCON_PASSWORD} token=${TOKEN}`,
    mspt: '5s 12.3 / 1m 10.4 / 5m 9.8',
    coord: { slot: 'slot-2', activeLease: null, nextReservation: null, reservations: [] },
    serverProperties: { 'server-port': '1124' },
  }),
  invalidate: () => {},
};

const fakeSystemSnapshot = {
  sampledAt: '2026-12-19T00:00:00.000Z',
  stale: false,
  errorCode: null,
  host: { uptimeSeconds: 12345 },
  cpu: { model: 'Fake CPU', cores: 2, usagePercent: 12.3, perCore: [10.1, 15.2] },
  memory: { totalBytes: 1000, usedBytes: 600, freeBytes: 400, usedPercent: 60 },
  disk: { readBytesPerSec: 100, writeBytesPerSec: 200 },
  network: { rxBytesPerSec: 300, txBytesPerSec: 400 },
  process: { pid: 1234, workingSetBytes: 500, privateBytes: 600, cpuPercent: 1.5 },
  temps: {
    available: false,
    source: 'none',
    cpuC: null,
    cpuPackageC: null,
    gpuC: null,
    motherboardC: null,
    errorCode: 'LHM_NOT_RUNNING',
  },
};

const systemMetricsCalls = { setServerPid: [], noteDemand: 0, get: 0 };

const fakeSystemMetrics = {
  setServerPid(pid) {
    systemMetricsCalls.setServerPid.push(pid);
  },
  noteDemand() {
    systemMetricsCalls.noteDemand += 1;
  },
  get() {
    systemMetricsCalls.get += 1;
    return fakeSystemSnapshot;
  },
  start() {},
  stop() {},
};

const fakeActionEngine = {
  listActions: () => [
    {
      id: 'refresh-state',
      nameJa: '状態を再取得',
      descriptionJa: '表示用の状態を再取得します',
      danger: 'info',
      requiresConfirm: false,
      available: true,
      unavailableReason: null,
    },
    {
      id: 'fugu-reload',
      nameJa: 'FuguCore 設定をリロード',
      descriptionJa: '設定をリロードします',
      danger: 'warn',
      requiresConfirm: true,
      available: false,
      unavailableReason: 'スロットが使用中です',
    },
  ],
  prepare: async (id) => {
    calls.prepare.push(id);
    if (id === 'busy-action') {
      throw codedError('SLOT_BUSY', 'スロットが使用中です');
    }
    if (id === 'coded-no-messageja') {
      const err = new Error(`bad input ${RCON_PASSWORD}`);
      err.code = 'INVALID_INPUT';
      throw err;
    }
    if (id === 'internal-error-action') {
      throw new Error(`boom ${RCON_PASSWORD}`);
    }
    return {
      confirmToken: 'ct-123',
      expiresAt: '2026-12-19T00:01:00.000Z',
      descriptionJa: '説明です',
      riskJa: 'リスクです',
    };
  },
  execute: async (id, confirmToken) => {
    calls.execute.push([id, confirmToken]);
    if (id === 'busy-action') {
      throw codedError('SLOT_BUSY', 'スロットが使用中です');
    }
    if (id === 'secret-leak-action') {
      return {
        ok: true,
        actionId: id,
        startedAt: '2026-12-19T00:00:00.000Z',
        finishedAt: '2026-12-19T00:00:01.000Z',
        summaryJa: `完了 ${TOKEN}`,
        output: `out ${RCON_PASSWORD} ${TOKEN}`,
      };
    }
    return {
      ok: true,
      actionId: id,
      startedAt: '2026-12-19T00:00:00.000Z',
      finishedAt: '2026-12-19T00:00:01.000Z',
      summaryJa: '実行しました',
      output: '',
    };
  },
  getAudit: (limit) => {
    calls.auditLimits.push(limit);
    return [{ at: '2026-12-19T00:00:00.000Z', actionId: 'refresh-state', ok: true }];
  },
};

let consoleHttp;
let port;
let base;
let issuedCookieHeader = null;

function rawRequest({ method = 'GET', path: reqPath = '/', headers = {}, body } = {}) {
  return new Promise((resolve, reject) => {
    const req = http.request(
      { host: '127.0.0.1', port, method, path: reqPath, headers },
      (res) => {
        const chunks = [];
        res.on('data', (chunk) => chunks.push(chunk));
        res.on('end', () => {
          resolve({
            status: res.statusCode,
            headers: res.headers,
            body: Buffer.concat(chunks).toString('utf8'),
          });
        });
      },
    );
    req.on('error', reject);
    if (body !== undefined) req.write(body);
    req.end();
  });
}

async function fetchJson(pathname, options = {}) {
  const headers = { cookie: COOKIE, ...(options.headers || {}) };
  const res = await fetch(`${base}${pathname}`, { ...options, headers });
  const text = await res.text();
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    json = null;
  }
  return { res, text, json };
}

before(async () => {
  consoleHttp = createConsoleHttp({
    token: TOKEN,
    port: 8899,
    target: { slot: 'slot-2', path: 'C:\\fake\\slot-2', serverPort: 1124, rconPort: 25576 },
    coordOwner: 'test-owner',
    dataDir: DATA_DIR,
    version: '0.1.0',
    startedAt: '2026-12-19T00:00:00.000Z',
    stateCollector: fakeStateCollector,
    actionEngine: fakeActionEngine,
    digest: fakeDigest,
    logBuffer,
    getLastLogAt: () => '2026-12-19T00:00:01.000Z',
    masker: createMasker({ literalSecrets: [TOKEN, RCON_PASSWORD] }),
    systemMetrics: fakeSystemMetrics,
    onAfterAction: async (actionId, result) => {
      calls.afterAction.push([actionId, result?.ok]);
    },
  });
  const addr = await consoleHttp.listen(0, '127.0.0.1');
  port = addr.port;
  base = `http://127.0.0.1:${port}`;
});

after(async () => {
  if (consoleHttp) await consoleHttp.close();
  try {
    fs.rmSync(DATA_DIR, { recursive: true, force: true });
  } catch {
    // ignore
  }
});

test('healthz は認証不要で 200、Host 不正は 403', async () => {
  const res = await fetch(`${base}/healthz`);
  assert.equal(res.status, 200);
  assert.deepEqual(await res.json(), { ok: true });

  const bad = await rawRequest({
    path: '/healthz',
    headers: { host: 'evil.example' },
  });
  assert.equal(bad.status, 403);
  const badJson = JSON.parse(bad.body);
  assert.equal(badJson.errorCode, 'FORBIDDEN_HOST');
});

test('favicon.ico は認証不要で 204（本文なし・セキュリティヘッダ付き）、Host 不正は 403', async () => {
  const res = await fetch(`${base}/favicon.ico`);
  assert.equal(res.status, 204);
  assert.equal(await res.text(), '');
  assert.ok((res.headers.get('content-security-policy') || '').includes("default-src 'self'"));
  assert.equal(res.headers.get('x-frame-options'), 'DENY');
  assert.equal(res.headers.get('x-content-type-options'), 'nosniff');
  assert.equal(res.headers.get('referrer-policy'), 'no-referrer');

  const bad = await rawRequest({
    path: '/favicon.ico',
    headers: { host: 'evil.example' },
  });
  assert.equal(bad.status, 403);
  assert.equal(JSON.parse(bad.body).errorCode, 'FORBIDDEN_HOST');
});

test('認証: 401、トークン不一致 401、一致で 302+Cookie、Cookie/ヘッダで API 200', async () => {
  const noAuth = await fetch(`${base}/api/state`);
  assert.equal(noAuth.status, 401);
  const noAuthJson = await noAuth.json();
  assert.equal(noAuthJson.errorCode, 'UNAUTHORIZED');
  assert.equal(noAuthJson.ok, false);

  const wrong = await fetch(`${base}/?token=wrong-token`, { redirect: 'manual' });
  assert.equal(wrong.status, 401);
  await wrong.text();

  const rootNoAuth = await fetch(`${base}/`, { redirect: 'manual' });
  assert.equal(rootNoAuth.status, 401);
  const rootText = await rootNoAuth.text();
  assert.ok(rootText.includes('認証が必要です。起動コンソールに表示された URL を開いてください。'));

  const ok = await fetch(`${base}/?token=${TOKEN}`, { redirect: 'manual' });
  assert.equal(ok.status, 302);
  assert.equal(ok.headers.get('location'), '/');
  const setCookie = ok.headers.get('set-cookie') || '';
  assert.ok(setCookie.includes(`fugu_console_token=${TOKEN}`));
  assert.ok(setCookie.includes('HttpOnly'));
  assert.ok(setCookie.includes('SameSite=Strict'));
  assert.ok(setCookie.includes('Path=/'));
  issuedCookieHeader = setCookie.split(';')[0];
  await ok.text();

  const meta = await fetchJson('/api/meta');
  assert.equal(meta.res.status, 200);
  assert.equal(meta.json.tool, 'fugu-server-console');
  assert.equal(meta.json.version, '0.1.0');
  assert.equal(meta.json.target.slot, 'slot-2');
  assert.equal(meta.json.coordOwner, 'test-owner');
  assert.equal(meta.json.startedAt, '2026-12-19T00:00:00.000Z');
  assert.equal(meta.json.dataDir, DATA_DIR);

  const byHeader = await fetch(`${base}/api/meta`, {
    headers: { 'x-fugu-console-token': TOKEN },
  });
  assert.equal(byHeader.status, 200);
  await byHeader.text();

  assert.ok(issuedCookieHeader);
});

test('セキュリティヘッダが / /api/meta /healthz にある', async () => {
  const targets = [
    [`${base}/`, { headers: { cookie: COOKIE } }],
    [`${base}/api/meta`, { headers: { cookie: COOKIE } }],
    [`${base}/healthz`, {}],
  ];
  for (const [url, init] of targets) {
    const res = await fetch(url, init);
    assert.equal(res.status, 200, url);
    const csp = res.headers.get('content-security-policy') || '';
    assert.ok(csp.includes("default-src 'self'"), url);
    assert.ok(csp.includes("script-src 'self'"), url);
    assert.equal(res.headers.get('x-frame-options'), 'DENY');
    assert.equal(res.headers.get('x-content-type-options'), 'nosniff');
    assert.equal(res.headers.get('referrer-policy'), 'no-referrer');
    assert.equal(res.headers.get('cache-control'), 'no-store');
    await res.text();
  }
});

test('POST 検証: Content-Type 欠落 400、Origin 不正 403、Origin/トークン無し 403、正規 200、PUT 405、413', async () => {
  const origin = `http://127.0.0.1:${port}`;

  const noCt = await rawRequest({
    method: 'POST',
    path: '/api/actions/refresh-state/prepare',
    headers: { cookie: COOKIE, origin },
    body: '{}',
  });
  assert.equal(noCt.status, 400);
  assert.equal(JSON.parse(noCt.body).errorCode, 'INVALID_INPUT');

  const badOrigin = await rawRequest({
    method: 'POST',
    path: '/api/actions/refresh-state/prepare',
    headers: { cookie: COOKIE, origin: 'http://evil.example', 'content-type': 'application/json' },
    body: '{}',
  });
  assert.equal(badOrigin.status, 403);
  assert.equal(JSON.parse(badOrigin.body).errorCode, 'FORBIDDEN_ORIGIN');

  const noOriginNoToken = await rawRequest({
    method: 'POST',
    path: '/api/actions/refresh-state/prepare',
    headers: { cookie: COOKIE, 'content-type': 'application/json' },
    body: '{}',
  });
  assert.equal(noOriginNoToken.status, 403);
  assert.equal(JSON.parse(noOriginNoToken.body).errorCode, 'FORBIDDEN_ORIGIN');

  const goodOrigin = await rawRequest({
    method: 'POST',
    path: '/api/actions/refresh-state/prepare',
    headers: { cookie: COOKIE, origin, 'content-type': 'application/json; charset=utf-8' },
    body: '{}',
  });
  assert.equal(goodOrigin.status, 200);
  const goodJson = JSON.parse(goodOrigin.body);
  assert.equal(goodJson.ok, true);
  assert.equal(goodJson.confirmToken, 'ct-123');

  const goodTokenHeader = await rawRequest({
    method: 'POST',
    path: '/api/actions/refresh-state/prepare',
    headers: { 'x-fugu-console-token': TOKEN, 'content-type': 'application/json' },
    body: '{}',
  });
  assert.equal(goodTokenHeader.status, 200);

  const put = await rawRequest({
    method: 'PUT',
    path: '/api/actions/refresh-state/prepare',
    headers: { cookie: COOKIE, origin, 'content-type': 'application/json' },
    body: '{}',
  });
  assert.equal(put.status, 405);
  assert.equal(JSON.parse(put.body).errorCode, 'METHOD_NOT_ALLOWED');

  const tooBigBody = JSON.stringify({ confirmToken: 'x'.repeat(70000) });
  const tooBig = await rawRequest({
    method: 'POST',
    path: '/api/actions/refresh-state/execute',
    headers: { cookie: COOKIE, origin, 'content-type': 'application/json' },
    body: tooBigBody,
  });
  assert.equal(tooBig.status, 413);
  assert.equal(JSON.parse(tooBig.body).errorCode, 'PAYLOAD_TOO_LARGE');
});

test('入力検証とログフィルタ', async () => {
  for (const p of [
    '/api/logs?limit=0',
    '/api/logs?limit=2001',
    '/api/logs?limit=abc',
    `/api/logs?q=${'a'.repeat(257)}`,
    '/api/logs?level=BOGUS',
    '/api/errors/zz',
    '/api/audit?limit=abc',
    '/api/audit?limit=0',
  ]) {
    const { res, json } = await fetchJson(p);
    assert.equal(res.status, 400, p);
    assert.equal(json.errorCode, 'INVALID_INPUT', p);
  }

  const filtered = await fetchJson('/api/logs?level=ERROR&errorsOnly=1&q=foo');
  assert.equal(filtered.res.status, 200);
  assert.equal(filtered.json.total, 2);
  assert.deepEqual(
    filtered.json.records.map((r) => r.id),
    [1, 3],
  );

  const bySource = await fetchJson('/api/logs?source=fugucore');
  assert.equal(bySource.json.total, 2);
  assert.deepEqual(
    bySource.json.records.map((r) => r.id),
    [1, 2],
  );
});

test('静的配信とパストラバーサル拒否', async () => {
  const indexRes = await fetch(`${base}/`, { headers: { cookie: COOKIE } });
  assert.equal(indexRes.status, 200);
  assert.ok((indexRes.headers.get('content-type') || '').includes('text/html'));
  const indexText = await indexRes.text();
  assert.equal(indexText, fs.readFileSync(path.join(webDir, 'index.html'), 'utf8'));

  const appRes = await fetch(`${base}/app.js`, { headers: { cookie: COOKIE } });
  assert.equal(appRes.status, 200);
  assert.ok((appRes.headers.get('content-type') || '').includes('text/javascript'));
  assert.equal(await appRes.text(), fs.readFileSync(path.join(webDir, 'app.js'), 'utf8'));

  const cssRes = await fetch(`${base}/style.css`, { headers: { cookie: COOKIE } });
  assert.equal(cssRes.status, 200);
  assert.ok((cssRes.headers.get('content-type') || '').includes('text/css'));
  assert.equal(await cssRes.text(), fs.readFileSync(path.join(webDir, 'style.css'), 'utf8'));

  for (const p of ['/../server.mjs', '/..%2f..%2fpackage.json', '/unknown']) {
    const r = await rawRequest({ path: p, headers: { cookie: COOKIE } });
    assert.equal(r.status, 404, p);
  }
});

test('アクション: prepare/execute 委譲、codedError 409、onAfterAction、audit', async () => {
  const beforeAfter = calls.afterAction.length;
  const prep = await fetchJson('/api/actions/fugu-reload/prepare', {
    method: 'POST',
    headers: { 'content-type': 'application/json', origin: `http://127.0.0.1:${port}` },
    body: '{}',
  });
  assert.equal(prep.res.status, 200);
  assert.equal(prep.json.ok, true);
  assert.equal(prep.json.confirmToken, 'ct-123');
  assert.ok(prep.json.expiresAt);
  assert.ok(prep.json.descriptionJa);

  const exec = await fetchJson('/api/actions/fugu-reload/execute', {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      'x-fugu-console-token': TOKEN,
    },
    body: JSON.stringify({ confirmToken: 'ct-123' }),
  });
  assert.equal(exec.res.status, 200);
  assert.equal(exec.json.ok, true);
  assert.equal(exec.json.result.ok, true);
  assert.equal(exec.json.result.actionId, 'fugu-reload');
  assert.deepEqual(calls.execute.at(-1), ['fugu-reload', 'ct-123']);
  assert.equal(calls.afterAction.length, beforeAfter + 1);
  assert.deepEqual(calls.afterAction.at(-1), ['fugu-reload', true]);

  const busy = await fetchJson('/api/actions/busy-action/prepare', {
    method: 'POST',
    headers: { 'content-type': 'application/json', origin: `http://127.0.0.1:${port}` },
    body: '{}',
  });
  assert.equal(busy.res.status, 409);
  assert.equal(busy.json.ok, false);
  assert.equal(busy.json.errorCode, 'SLOT_BUSY');
  assert.equal(busy.json.messageJa, 'スロットが使用中です');

  const actions = await fetchJson('/api/actions');
  assert.equal(actions.res.status, 200);
  assert.equal(actions.json.actions.length, 2);
  assert.equal(actions.json.actions[0].id, 'refresh-state');

  const audit = await fetchJson('/api/audit?limit=5');
  assert.equal(audit.res.status, 200);
  assert.equal(audit.json.entries.length, 1);
  assert.equal(calls.auditLimits.at(-1), 5);
});

test('state/errors の時刻 ISO 化と flatten', async () => {
  const state = await fetchJson('/api/state');
  assert.equal(state.res.status, 200);
  assert.equal(state.json.server.running, true);
  assert.equal(state.json.errors.banner.lastErrorAt, new Date(1700000060000).toISOString());
  assert.equal(state.json.errors.top[0].lastSeen, new Date(1700000060000).toISOString());
  assert.equal(state.json.errors.top[0].fingerprint, '0123456789abcdef');
  assert.deepEqual(state.json.actions, { availableCount: 1, totalCount: 2 });
  assert.equal(state.json.coordOwner, 'test-owner');
  assert.equal(state.json.logBufferSize, logBuffer.length);
  assert.equal(state.json.lastLogAt, '2026-12-19T00:00:01.000Z');

  const errors = await fetchJson('/api/errors');
  assert.equal(errors.res.status, 200);
  assert.equal(errors.json.banner.lastErrorAt, new Date(1700000060000).toISOString());
  const first = errors.json.errors[0];
  assert.equal(first.firstSeen, new Date(1700000000000).toISOString());
  assert.equal(first.lastSeen, new Date(1700000060000).toISOString());
  assert.equal(first.causeJa, '同時に DB へ書き込む処理が競合しています');
  assert.equal(first.recommendationJa, '競合する処理を順に実行してください');
  assert.deepEqual(first.suggestedActions, ['refresh-state', 'nonexistent-action']);
  const second = errors.json.errors[1];
  assert.equal(second.causeJa, '');
  assert.equal(second.recommendationJa, '');
  assert.deepEqual(second.suggestedActions, []);

  const detail = await fetchJson('/api/errors/0123456789abcdef');
  assert.equal(detail.res.status, 200);
  assert.equal(detail.json.error.fingerprint, '0123456789abcdef');
  assert.equal(detail.json.error.causeJa, first.causeJa);
  assert.equal(detail.json.pattern.id, 'db-locked');
  assert.equal(detail.json.samples.length, 2);
  assert.equal(detail.json.suggestedActions[0].id, 'refresh-state');
  assert.equal(detail.json.suggestedActions[0].available, true);
  assert.equal(detail.json.suggestedActions[1].id, 'nonexistent-action');
  assert.equal(detail.json.suggestedActions[1].available, false);

  const missing = await fetchJson('/api/errors/ffffffffffffffff');
  assert.equal(missing.res.status, 404);
  assert.equal(missing.json.errorCode, 'NOT_FOUND');
});

test('B-293 /api/state: serverState.mspt と system（fakeSystemMetrics）が含まれる', async () => {
  const beforePidCalls = systemMetricsCalls.setServerPid.length;
  const beforeDemand = systemMetricsCalls.noteDemand;
  const beforeGet = systemMetricsCalls.get;

  const state = await fetchJson('/api/state');
  assert.equal(state.res.status, 200);
  assert.equal(state.json.mspt, '5s 12.3 / 1m 10.4 / 5m 9.8');
  assert.deepEqual(state.json.system, fakeSystemSnapshot);
  assert.ok(systemMetricsCalls.setServerPid.length > beforePidCalls);
  assert.equal(systemMetricsCalls.setServerPid.at(-1), 1234);
  assert.ok(systemMetricsCalls.noteDemand > beforeDemand);
  assert.ok(systemMetricsCalls.get > beforeGet);
});

test('B-293 SSE state: mspt と system が含まれる', { timeout: 10000 }, async () => {
  let sseReq = null;
  let buf = '';
  const opened = new Promise((resolve, reject) => {
    const req = http.request(
      {
        host: '127.0.0.1',
        port,
        method: 'GET',
        path: '/api/events',
        headers: { cookie: COOKIE },
      },
      (res) => {
        res.on('data', (c) => {
          buf += c.toString('utf8');
        });
        resolve(res);
      },
    );
    req.on('error', reject);
    sseReq = req;
    req.end();
  });
  try {
    await opened;
    const deadline = Date.now() + 3000;
    while (Date.now() < deadline && !buf.includes('event: state')) {
      await new Promise((r) => setTimeout(r, 25));
    }
    assert.ok(buf.includes('event: state'), 'SSE state を受信する');
    const dataLine = buf
      .split('\n')
      .find((line) => line.startsWith('data:') && line.includes('"mspt"'));
    assert.ok(dataLine, 'state ペイロードに mspt が含まれる');
    const payload = JSON.parse(dataLine.slice('data:'.length).trim());
    assert.equal(payload.mspt, '5s 12.3 / 1m 10.4 / 5m 9.8');
    assert.deepEqual(payload.system, fakeSystemSnapshot);
  } finally {
    if (sseReq) {
      try {
        sseReq.destroy();
      } catch {
        // ignore
      }
    }
    const deadline = Date.now() + 3000;
    while (Date.now() < deadline && consoleHttp.sseClientCount() !== 0) {
      await new Promise((r) => setTimeout(r, 25));
    }
    assert.equal(consoleHttp.sseClientCount(), 0);
  }
});

test('B-293 /api/state: systemMetrics=null でも mspt/system が安全に出て、例外を投げる fake でも失敗しない', async () => {
  async function fetchStateWith({ collector, metrics }) {
    const httpInstance = createConsoleHttp({
      token: TOKEN,
      port: 8899,
      target: { slot: 'slot-2', path: 'C:\\fake\\slot-2', serverPort: 1124, rconPort: 25576 },
      coordOwner: 'test-owner',
      dataDir: DATA_DIR,
      version: '0.1.0',
      startedAt: '2026-12-19T00:00:00.000Z',
      stateCollector: collector,
      actionEngine: fakeActionEngine,
      digest: fakeDigest,
      logBuffer: [],
      getLastLogAt: () => null,
      masker: createMasker({ literalSecrets: [TOKEN, RCON_PASSWORD] }),
      systemMetrics: metrics,
    });
    const addr = await httpInstance.listen(0, '127.0.0.1');
    try {
      const res = await fetch(`http://127.0.0.1:${addr.port}/api/state`, {
        headers: { cookie: COOKIE },
      });
      const text = await res.text();
      return { status: res.status, json: JSON.parse(text) };
    } finally {
      await httpInstance.close();
    }
  }

  const collectorWithoutMspt = {
    collect: async () => ({
      generatedAt: '2026-12-19T00:00:00.000Z',
      server: { running: false, portListening: false, pid: null, rcon: { enabled: false, ok: false, error: null } },
      players: { online: null, max: null, names: [] },
      tps: null,
      coord: null,
      serverProperties: { 'server-port': '1124' },
    }),
    invalidate: () => {},
  };

  // systemMetrics=null: mspt は collector 由来、system は null（フィールド自体は存在する）。
  const noMetrics = await fetchStateWith({ collector: fakeStateCollector, metrics: null });
  assert.equal(noMetrics.status, 200);
  assert.ok('mspt' in noMetrics.json);
  assert.ok('system' in noMetrics.json);
  assert.equal(noMetrics.json.mspt, '5s 12.3 / 1m 10.4 / 5m 9.8');
  assert.equal(noMetrics.json.system, null);

  // collector に mspt が無い場合も null になる。
  const noMspt = await fetchStateWith({ collector: collectorWithoutMspt, metrics: null });
  assert.equal(noMspt.status, 200);
  assert.equal(noMspt.json.mspt, null);
  assert.equal(noMspt.json.system, null);

  // get() が null を返す fake でも system=null で安全。
  const nullGetMetrics = {
    setServerPid() {},
    noteDemand() {},
    get: () => null,
  };
  const nullGet = await fetchStateWith({ collector: fakeStateCollector, metrics: nullGetMetrics });
  assert.equal(nullGet.status, 200);
  assert.equal(nullGet.json.system, null);
  assert.equal(nullGet.json.mspt, '5s 12.3 / 1m 10.4 / 5m 9.8');

  // すべてのメソッドが例外を投げる fake でも buildState は失敗しない。
  const throwingMetrics = {
    setServerPid() { throw new Error('boom pid'); },
    noteDemand() { throw new Error('boom demand'); },
    get() { throw new Error('boom get'); },
  };
  const throwing = await fetchStateWith({ collector: fakeStateCollector, metrics: throwingMetrics });
  assert.equal(throwing.status, 200);
  assert.equal(throwing.json.system, null);
  assert.equal(throwing.json.mspt, '5s 12.3 / 1m 10.4 / 5m 9.8');
});

test('B-293 system マスク回帰: cpu.model の秘密が /api/state と SSE state の両方でマスクされる', { timeout: 10000 }, async () => {
  const secretModel = `Fake ${TOKEN} ${RCON_PASSWORD}`;
  const maskedMetrics = {
    setServerPid() {},
    noteDemand() {},
    get: () => ({
      ...fakeSystemSnapshot,
      cpu: { ...fakeSystemSnapshot.cpu, model: secretModel },
    }),
  };
  const maskHttp = createConsoleHttp({
    token: TOKEN,
    port: 8899,
    target: { slot: 'slot-2', path: 'C:\\fake\\slot-2', serverPort: 1124, rconPort: 25576 },
    coordOwner: 'test-owner',
    dataDir: DATA_DIR,
    version: '0.1.0',
    startedAt: '2026-12-19T00:00:00.000Z',
    stateCollector: fakeStateCollector,
    actionEngine: fakeActionEngine,
    digest: fakeDigest,
    logBuffer: [],
    getLastLogAt: () => null,
    masker: createMasker({ literalSecrets: [TOKEN, RCON_PASSWORD] }),
    systemMetrics: maskedMetrics,
  });
  const maskAddr = await maskHttp.listen(0, '127.0.0.1');
  const maskPort = maskAddr.port;
  const maskBase = `http://127.0.0.1:${maskPort}`;

  let sseReq = null;
  let sseBuf = '';
  try {
    const stateRes = await fetch(`${maskBase}/api/state`, { headers: { cookie: COOKIE } });
    assert.equal(stateRes.status, 200);
    const stateText = await stateRes.text();
    assert.ok(!stateText.includes(TOKEN), '/api/state にトークンが含まれない');
    assert.ok(!stateText.includes(RCON_PASSWORD), '/api/state に RCON パスワードが含まれない');
    assert.ok(stateText.includes('[REDACTED_LITERAL]'), '/api/state で system がマスクされる');
    const stateJson = JSON.parse(stateText);
    assert.ok(stateJson.system.cpu.model.includes('[REDACTED_LITERAL]'));
    assert.ok(!stateJson.system.cpu.model.includes(TOKEN));
    assert.ok(!stateJson.system.cpu.model.includes(RCON_PASSWORD));

    const opened = new Promise((resolve, reject) => {
      const req = http.request(
        {
          host: '127.0.0.1',
          port: maskPort,
          method: 'GET',
          path: '/api/events',
          headers: { cookie: COOKIE },
        },
        (res) => {
          res.on('data', (c) => {
            sseBuf += c.toString('utf8');
          });
          resolve(res);
        },
      );
      req.on('error', reject);
      sseReq = req;
      req.end();
    });
    await opened;
    const deadline = Date.now() + 3000;
    while (Date.now() < deadline && !sseBuf.includes('event: state')) {
      await new Promise((r) => setTimeout(r, 25));
    }
    assert.ok(sseBuf.includes('event: state'), 'SSE state を受信する');
    assert.ok(!sseBuf.includes(TOKEN), 'SSE state にトークンが含まれない');
    assert.ok(!sseBuf.includes(RCON_PASSWORD), 'SSE state に RCON パスワードが含まれない');
    assert.ok(sseBuf.includes('[REDACTED_LITERAL]'), 'SSE state で system がマスクされる');
    const dataLine = sseBuf
      .split('\n')
      .find((line) => line.startsWith('data:') && line.includes('"system"'));
    assert.ok(dataLine, 'SSE state ペイロードに system が含まれる');
    const payload = JSON.parse(dataLine.slice('data:'.length).trim());
    assert.ok(payload.system.cpu.model.includes('[REDACTED_LITERAL]'));
    assert.ok(!payload.system.cpu.model.includes(secretModel));
  } finally {
    if (sseReq) {
      try {
        sseReq.destroy();
      } catch {
        // ignore
      }
    }
    await maskHttp.close();
  }
  const deadline = Date.now() + 3000;
  while (Date.now() < deadline && maskHttp.sseClientCount() !== 0) {
    await new Promise((r) => setTimeout(r, 25));
  }
  assert.equal(maskHttp.sseClientCount(), 0);
});

test('B-293 system-metrics フック例外: 200 を継続し canary 非出力・初回のみログ、LHM_NOT_RUNNING は出さない', async () => {
  const CANARY = 'CANARY_HOOK_SECRET_9f8e7d6c';
  let mode = 'lhm';
  const makeThrowing = () => {
    const err = new Error(`boom ${CANARY} ${TOKEN}`);
    err.code = mode === 'lhm' ? 'LHM_NOT_RUNNING' : `BAD ${CANARY}`;
    throw err;
  };
  const throwingMetrics = {
    setServerPid() { makeThrowing(); },
    noteDemand() { makeThrowing(); },
    get() { makeThrowing(); },
  };
  const hookHttp = createConsoleHttp({
    token: TOKEN,
    port: 8899,
    target: { slot: 'slot-2', path: 'C:\\fake\\slot-2', serverPort: 1124, rconPort: 25576 },
    coordOwner: 'test-owner',
    dataDir: DATA_DIR,
    version: '0.1.0',
    startedAt: '2026-12-19T00:00:00.000Z',
    stateCollector: fakeStateCollector,
    actionEngine: fakeActionEngine,
    digest: fakeDigest,
    logBuffer: [],
    getLastLogAt: () => null,
    masker: createMasker({ literalSecrets: [TOKEN, RCON_PASSWORD] }),
    systemMetrics: throwingMetrics,
  });
  const hookAddr = await hookHttp.listen(0, '127.0.0.1');
  const hookBase = `http://127.0.0.1:${hookAddr.port}`;

  const originalConsoleError = console.error;
  const captured = [];
  console.error = (...args) => {
    captured.push(args.map((a) => String(a)).join(' '));
  };
  const hookLines = () =>
    captured.filter((line) => line.includes('system-metrics hook failed'));
  try {
    // LHM 未起動扱いの例外ではログしない（初回扱いも消費しない）。
    mode = 'lhm';
    const lhmRes = await fetch(`${hookBase}/api/state`, { headers: { cookie: COOKIE } });
    assert.equal(lhmRes.status, 200);
    const lhmJson = await lhmRes.json();
    assert.equal(lhmJson.system, null);
    assert.equal(lhmJson.mspt, '5s 12.3 / 1m 10.4 / 5m 9.8');
    assert.equal(hookLines().length, 0, 'LHM_NOT_RUNNING では警告しない');
    assert.ok(!captured.join('\n').includes(CANARY));
    assert.ok(!captured.join('\n').includes(TOKEN));

    // 通常のフック例外でも 200 を継続し、コードのみ初回 1 回だけ警告する。
    mode = 'bad';
    const firstRes = await fetch(`${hookBase}/api/state`, { headers: { cookie: COOKIE } });
    assert.equal(firstRes.status, 200);
    const firstJson = await firstRes.json();
    assert.equal(firstJson.system, null);
    assert.equal(firstJson.mspt, '5s 12.3 / 1m 10.4 / 5m 9.8');
    assert.equal(hookLines().length, 1, 'フック例外は初回 1 回だけ警告する');
    assert.ok(hookLines()[0].includes('code=SYSTEM_METRICS_HOOK_FAILED'));
    assert.ok(!captured.join('\n').includes(CANARY), 'canary がログに出ない');
    assert.ok(!captured.join('\n').includes(TOKEN), 'トークンがログに出ない');
    assert.ok(!captured.join('\n').includes('boom'), '例外 message がログに出ない');

    const secondRes = await fetch(`${hookBase}/api/state`, { headers: { cookie: COOKIE } });
    assert.equal(secondRes.status, 200);
    await secondRes.json();
    assert.equal(hookLines().length, 1, '2 回目以降は警告しない');
  } finally {
    console.error = originalConsoleError;
    await hookHttp.close();
  }
});

test('SSE: 初回 state、broadcastLog、5 本上限で 6 本目 429、切断で解放', { timeout: 10000 }, async () => {
  function openSse() {
    return new Promise((resolve, reject) => {
      const req = http.request(
        {
          host: '127.0.0.1',
          port,
          method: 'GET',
          path: '/api/events',
          headers: { cookie: COOKIE },
        },
        (res) => {
          let buf = '';
          const onData = (chunk) => {
            buf += chunk.toString('utf8');
            if (buf.includes('event: state')) {
              res.off('data', onData);
              res.on('data', (c) => {
                buf += c.toString('utf8');
              });
              resolve({ req, res, read: () => buf });
            }
          };
          res.on('data', onData);
        },
      );
      req.on('error', reject);
      req.end();
    });
  }

  const clients = [];
  try {
    for (let i = 0; i < 5; i += 1) {
      const client = await openSse();
      clients.push(client);
      assert.ok(client.read().includes('event: state'));
      if (clients.length === 1) {
        assert.equal(client.res.headers['cache-control'], 'no-cache, no-store');
      }
    }
    assert.equal(consoleHttp.sseClientCount(), 5);

    consoleHttp.broadcastLog([{ id: 999, level: 'INFO', message: 'broadcast-check' }]);
    await new Promise((r) => setTimeout(r, 200));
    assert.ok(clients[0].read().includes('event: log'));
    assert.ok(clients[0].read().includes('broadcast-check'));

    const sixth = await rawRequest({
      path: '/api/events',
      headers: { cookie: COOKIE },
    });
    assert.equal(sixth.status, 429);
    assert.equal(JSON.parse(sixth.body).errorCode, 'RATE_LIMITED');
  } finally {
    for (const client of clients) {
      try {
        client.req.destroy();
      } catch {
        // ignore
      }
    }
  }

  const deadline = Date.now() + 3000;
  while (Date.now() < deadline && consoleHttp.sseClientCount() !== 0) {
    await new Promise((r) => setTimeout(r, 50));
  }
  assert.equal(consoleHttp.sseClientCount(), 0);
});

test('ルータ層マスク: literalSecrets が state/errors/execute 経由で漏れない', async () => {
  const origin = `http://127.0.0.1:${port}`;

  const state = await fetchJson('/api/state');
  assert.equal(state.res.status, 200);
  assert.ok(!state.text.includes(TOKEN));
  assert.ok(!state.text.includes(RCON_PASSWORD));
  assert.ok(state.text.includes('[REDACTED_LITERAL]'));

  const errors = await fetchJson('/api/errors');
  assert.equal(errors.res.status, 200);
  assert.ok(!errors.text.includes(TOKEN));
  assert.ok(!errors.text.includes(RCON_PASSWORD));
  const secretEntry = errors.json.errors.find((e) => e.fingerprint === 'bbbbbbbbbbbbbbbb');
  assert.ok(secretEntry);
  assert.ok(secretEntry.messageSample.includes('[REDACTED_LITERAL]'));
  assert.ok(secretEntry.causeJa.includes('[REDACTED_LITERAL]'));
  assert.ok(secretEntry.pattern.causeJa.includes('[REDACTED_LITERAL]'));

  const detail = await fetchJson('/api/errors/bbbbbbbbbbbbbbbb');
  assert.equal(detail.res.status, 200);
  assert.ok(!detail.text.includes(TOKEN));
  assert.ok(!detail.text.includes(RCON_PASSWORD));
  assert.ok(detail.json.error.messageSample.includes('[REDACTED_LITERAL]'));
  assert.ok(detail.json.pattern.causeJa.includes('[REDACTED_LITERAL]'));
  assert.ok(detail.json.samples[0].message.includes('[REDACTED_LITERAL]'));

  const exec = await fetchJson('/api/actions/secret-leak-action/execute', {
    method: 'POST',
    headers: { 'content-type': 'application/json', origin },
    body: JSON.stringify({ confirmToken: 'ct-123' }),
  });
  assert.equal(exec.res.status, 200);
  assert.ok(!exec.text.includes(TOKEN));
  assert.ok(!exec.text.includes(RCON_PASSWORD));
  assert.ok(exec.text.includes('[REDACTED_LITERAL]'));
  assert.ok(exec.json.result.output.includes('[REDACTED_LITERAL]'));

  const coded = await fetchJson('/api/actions/coded-no-messageja/prepare', {
    method: 'POST',
    headers: { 'content-type': 'application/json', origin },
    body: '{}',
  });
  assert.equal(coded.res.status, 400);
  assert.equal(coded.json.errorCode, 'INVALID_INPUT');
  assert.equal(coded.json.messageJa, '入力が不正です');
  assert.ok(!coded.text.includes(RCON_PASSWORD));
  assert.ok(!coded.text.includes('bad input'));

  const internal = await fetchJson('/api/actions/internal-error-action/prepare', {
    method: 'POST',
    headers: { 'content-type': 'application/json', origin },
    body: '{}',
  });
  assert.equal(internal.res.status, 500);
  assert.equal(internal.json.errorCode, 'INTERNAL');
  assert.equal(internal.json.messageJa, '内部エラーが発生しました');
  assert.ok(!internal.text.includes(RCON_PASSWORD));
  assert.ok(!internal.text.includes('boom'));
});

test('P3-10: errorsOnly 不正値 400、非オブジェクト JSON body 400、GET専用パスへの POST 405、未知パス POST 404', async () => {
  const bad = await fetchJson('/api/logs?errorsOnly=banana');
  assert.equal(bad.res.status, 400);
  assert.equal(bad.json.errorCode, 'INVALID_INPUT');
  assert.equal(bad.json.ok, false);

  for (const value of ['', '0', 'false', '1', 'true']) {
    const ok = await fetchJson(`/api/logs?errorsOnly=${value}`);
    assert.equal(ok.res.status, 200, `errorsOnly=${value}`);
  }

  const origin = `http://127.0.0.1:${port}`;
  for (const body of ['[]', '"text"', '42', 'null']) {
    const res = await rawRequest({
      method: 'POST',
      path: '/api/actions/refresh-state/prepare',
      headers: { cookie: COOKIE, origin, 'content-type': 'application/json' },
      body,
    });
    assert.equal(res.status, 400, body);
    assert.equal(JSON.parse(res.body).errorCode, 'INVALID_INPUT', body);
  }

  for (const p of [
    '/api/meta',
    '/api/state',
    '/api/logs',
    '/api/errors',
    '/api/errors/0123456789abcdef',
    '/api/actions',
    '/api/audit',
    '/api/events',
    '/healthz',
    '/',
    '/app.js',
    '/style.css',
  ]) {
    const res = await rawRequest({
      method: 'POST',
      path: p,
      headers: { cookie: COOKIE, origin, 'content-type': 'application/json' },
      body: '{}',
    });
    assert.equal(res.status, 405, p);
    assert.equal(JSON.parse(res.body).errorCode, 'METHOD_NOT_ALLOWED', p);
  }

  for (const p of ['/api/nope', '/unknown']) {
    const res = await rawRequest({
      method: 'POST',
      path: p,
      headers: { cookie: COOKIE, origin, 'content-type': 'application/json' },
      body: '{}',
    });
    assert.equal(res.status, 404, p);
    assert.equal(JSON.parse(res.body).errorCode, 'NOT_FOUND', p);
  }
});

test('ルータ層マスク多層化: 未マスク producer の秘密が SSE state/log/action・actions・prepare から漏れない', { timeout: 15000 }, async () => {
  const leakDigest = {
    list: () => [
      {
        fingerprint: 'cccccccccccccccc',
        level: 'ERROR',
        source: 'LeakSource',
        exceptionClass: 'java.lang.RuntimeException',
        messageSample: `sample ${TOKEN}`,
        count: 1,
        firstSeen: 1700000000000,
        lastSeen: 1700000010000,
        isNew: true,
        patternId: null,
        pattern: null,
        titleJa: `題 ${RCON_PASSWORD}`,
        severity: 'error',
        category: 'unknown',
      },
    ],
    get: () => null,
    banner: () => ({
      windowMinutes: 15,
      totalErrors: 1,
      newErrors: 1,
      knownErrors: 0,
      topError: { fingerprint: 'cccccccccccccccc', titleJa: `top ${TOKEN}`, count: 1 },
      lastErrorAt: 1700000010000,
    }),
    ingest: () => {},
  };
  const leakStateCollector = {
    collect: async () => ({
      generatedAt: '2026-12-19T00:00:00.000Z',
      server: { running: true, portListening: true, note: `srv ${TOKEN}` },
      players: { online: 1, max: 20, names: [`alice-${RCON_PASSWORD}`] },
      tps: `19.8 pw ${RCON_PASSWORD} tok ${TOKEN}`,
      mspt: `5s 1.0 pw ${RCON_PASSWORD}`,
      coord: { note: `coord ${TOKEN}` },
      serverProperties: { 'server-port': '1124' },
    }),
    invalidate: () => {},
  };
  const leakActionEngine = {
    listActions: () => [
      {
        id: 'refresh-state',
        nameJa: `名前 ${TOKEN}`,
        descriptionJa: `説明 ${RCON_PASSWORD}`,
        danger: 'info',
        requiresConfirm: false,
        available: true,
        unavailableReason: `理由 ${TOKEN}`,
      },
    ],
    prepare: async () => ({
      confirmToken: 'ct-mask',
      expiresAt: '2026-12-19T00:01:00.000Z',
      descriptionJa: `説明 ${TOKEN}`,
      riskJa: `リスク ${RCON_PASSWORD}`,
    }),
    execute: async (id) => ({
      ok: true,
      actionId: id,
      startedAt: '2026-12-19T00:00:00.000Z',
      finishedAt: '2026-12-19T00:00:01.000Z',
      summaryJa: `完了 ${TOKEN}`,
      output: `出力 ${RCON_PASSWORD}`,
    }),
    getAudit: () => [],
  };
  const leakHttp = createConsoleHttp({
    token: TOKEN,
    port: 8899,
    target: { slot: 'slot-2', path: 'C:\\fake\\slot-2', serverPort: 1124, rconPort: 25576 },
    coordOwner: 'test-owner',
    dataDir: DATA_DIR,
    version: '0.1.0',
    startedAt: '2026-12-19T00:00:00.000Z',
    stateCollector: leakStateCollector,
    actionEngine: leakActionEngine,
    digest: leakDigest,
    logBuffer: [
      {
        id: 1,
        time: '12:00:01',
        level: 'ERROR',
        thread: 'Server thread/ERROR',
        source: 'FuguCore',
        message: `log ${TOKEN}`,
        exceptionClass: '',
        exceptionMessage: '',
        stack: [],
        fingerprint: 'cccccccccccccccc',
      },
    ],
    getLastLogAt: () => '2026-12-19T00:00:01.000Z',
    masker: createMasker({ literalSecrets: [TOKEN, RCON_PASSWORD] }),
  });
  const leakAddr = await leakHttp.listen(0, '127.0.0.1');
  const leakPort = leakAddr.port;
  const leakBase = `http://127.0.0.1:${leakPort}`;

  async function leakFetchJson(pathname, options = {}) {
    const res = await fetch(`${leakBase}${pathname}`, {
      ...options,
      headers: { cookie: COOKIE, ...(options.headers || {}) },
    });
    const text = await res.text();
    let json = null;
    try {
      json = JSON.parse(text);
    } catch {
      json = null;
    }
    return { res, text, json };
  }

  async function waitFor(predicate, timeoutMs = 3000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (predicate()) return true;
      await new Promise((r) => setTimeout(r, 25));
    }
    return predicate();
  }

  let sseReq = null;
  let sseBuf = '';
  function openLeakSse() {
    return new Promise((resolve, reject) => {
      const req = http.request(
        {
          host: '127.0.0.1',
          port: leakPort,
          method: 'GET',
          path: '/api/events',
          headers: { cookie: COOKIE },
        },
        (res) => {
          res.on('data', (c) => {
            sseBuf += c.toString('utf8');
          });
          resolve(res);
        },
      );
      req.on('error', reject);
      sseReq = req;
      req.end();
    });
  }

  try {
    const actions = await leakFetchJson('/api/actions');
    assert.equal(actions.res.status, 200);
    assert.ok(!actions.text.includes(TOKEN));
    assert.ok(!actions.text.includes(RCON_PASSWORD));
    assert.ok(actions.text.includes('[REDACTED_LITERAL]'));

    const prep = await leakFetchJson('/api/actions/refresh-state/prepare', {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        origin: `http://127.0.0.1:${leakPort}`,
      },
      body: '{}',
    });
    assert.equal(prep.res.status, 200);
    assert.ok(!prep.text.includes(TOKEN));
    assert.ok(!prep.text.includes(RCON_PASSWORD));
    assert.ok(prep.text.includes('[REDACTED_LITERAL]'));
    assert.equal(prep.json.confirmToken, 'ct-mask');

    await openLeakSse();
    assert.ok(await waitFor(() => sseBuf.includes('event: state')), 'SSE state を受信する');
    assert.ok(!sseBuf.includes(TOKEN));
    assert.ok(!sseBuf.includes(RCON_PASSWORD));
    assert.ok(sseBuf.includes('[REDACTED_LITERAL]'));

    leakHttp.broadcastLog([
      { id: 99, level: 'ERROR', message: `logmsg ${TOKEN} ${RCON_PASSWORD}` },
    ]);
    assert.ok(await waitFor(() => sseBuf.includes('event: log')), 'SSE log を受信する');
    assert.ok(!sseBuf.includes(TOKEN));
    assert.ok(!sseBuf.includes(RCON_PASSWORD));
    assert.ok(sseBuf.includes('[REDACTED_LITERAL]'));

    leakHttp.broadcastAction({
      at: new Date().toISOString(),
      actionId: 'refresh-state',
      ok: true,
      summaryJa: `act ${TOKEN} ${RCON_PASSWORD}`,
    });
    assert.ok(await waitFor(() => sseBuf.includes('event: action')), 'SSE action を受信する');
    assert.ok(!sseBuf.includes(TOKEN));
    assert.ok(!sseBuf.includes(RCON_PASSWORD));

    const beforeExec = sseBuf.length;
    const exec = await leakFetchJson('/api/actions/refresh-state/execute', {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        origin: `http://127.0.0.1:${leakPort}`,
      },
      body: JSON.stringify({ confirmToken: 'ct-mask' }),
    });
    assert.equal(exec.res.status, 200);
    assert.ok(!exec.text.includes(TOKEN));
    assert.ok(!exec.text.includes(RCON_PASSWORD));
    assert.ok(
      await waitFor(() => sseBuf.slice(beforeExec).includes('event: action')),
      'execute の SSE action を受信する',
    );
    const execSlice = sseBuf.slice(beforeExec);
    assert.ok(!execSlice.includes(TOKEN));
    assert.ok(!execSlice.includes(RCON_PASSWORD));
    assert.ok(execSlice.includes('[REDACTED_LITERAL]'));
  } finally {
    if (sseReq) {
      try {
        sseReq.destroy();
      } catch {
        // ignore
      }
    }
    await leakHttp.close();
  }
});

test('SSE state timeout: ハングした collect がタイムアウトし次 tick で再試行される（旧 payload 再送含む）', { timeout: 15000 }, async () => {
  let collectCalls = 0;
  const hangingCollector = {
    collect: async () => {
      collectCalls += 1;
      if (collectCalls === 1 || collectCalls === 3) {
        return new Promise(() => {});
      }
      return {
        generatedAt: '2026-12-19T00:00:00.000Z',
        server: { running: true, portListening: true },
        players: { online: 2, max: 20, names: ['bob'] },
        tps: '19.9',
        mspt: '5s 11.1 / 1m 10.0 / 5m 9.0',
        coord: null,
        serverProperties: { 'server-port': '1124' },
      };
    },
    invalidate: () => {},
  };
  const hangHttp = createConsoleHttp({
    token: TOKEN,
    port: 8899,
    target: { slot: 'slot-2', path: 'C:\\fake\\slot-2', serverPort: 1124, rconPort: 25576 },
    coordOwner: 'test-owner',
    dataDir: DATA_DIR,
    version: '0.1.0',
    startedAt: '2026-12-19T00:00:00.000Z',
    stateCollector: hangingCollector,
    actionEngine: fakeActionEngine,
    digest: { list: () => [], banner: () => null, get: () => null, ingest: () => {} },
    logBuffer: [],
    getLastLogAt: () => '2026-12-19T00:00:01.000Z',
    masker: createMasker({ literalSecrets: [TOKEN, RCON_PASSWORD] }),
    stateCollectTimeoutMs: 50,
  });
  const hangAddr = await hangHttp.listen(0, '127.0.0.1');
  const hangPort = hangAddr.port;

  async function waitFor(predicate, timeoutMs = 3000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (predicate()) return true;
      await new Promise((r) => setTimeout(r, 25));
    }
    return predicate();
  }

  let sseReq = null;
  let sseBuf = '';
  function openHangSse() {
    return new Promise((resolve, reject) => {
      const req = http.request(
        {
          host: '127.0.0.1',
          port: hangPort,
          method: 'GET',
          path: '/api/events',
          headers: { cookie: COOKIE },
        },
        (res) => {
          res.on('data', (c) => {
            sseBuf += c.toString('utf8');
          });
          resolve(res);
        },
      );
      req.on('error', reject);
      sseReq = req;
      req.end();
    });
  }

  try {
    // 初回 broadcast は collect ハングを 50ms でタイムアウトし、旧 payload が
    // 無いので何も送らずに完了する（inFlight は解除される）。
    const firstStarted = Date.now();
    await hangHttp.broadcastState();
    assert.ok(Date.now() - firstStarted < 2000);
    assert.equal(collectCalls, 1);

    // 次の接続（＝次の tick での broadcastState 再実行）で collect が再実行され、
    // 成功 payload が SSE クライアントへ届く。
    await openHangSse();
    assert.ok(await waitFor(() => sseBuf.includes('event: state')), '再試行で state を受信する');
    assert.ok(collectCalls >= 2);
    assert.ok(sseBuf.includes('19.9'));

    // 3 回目は再びハングするが、タイムアウト時に旧 payload が再送される。
    const beforeThird = sseBuf.split('event: state').length - 1;
    const callsBeforeThird = collectCalls;
    const startedThird = Date.now();
    await hangHttp.broadcastState();
    assert.ok(Date.now() - startedThird < 2000);
    assert.equal(collectCalls, callsBeforeThird + 1);
    assert.ok(
      await waitFor(() => sseBuf.split('event: state').length - 1 > beforeThird),
      'タイムアウト時に旧 payload が再送される',
    );
    assert.ok(sseBuf.slice(sseBuf.lastIndexOf('event: state')).includes('19.9'));
  } finally {
    if (sseReq) {
      try {
        sseReq.destroy();
      } catch {
        // ignore
      }
    }
    await hangHttp.close();
  }
});
