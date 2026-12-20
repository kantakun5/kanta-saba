import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { createConsoleHttp } from '../lib/http-router.mjs';
import {
  CLOSE_ACTION_TIMEOUT_MS,
  createShutdownHandler,
  isDirectRun,
  parseArgs,
  startConsoleServer,
} from '../server.mjs';

const SERVER_PATH = fileURLToPath(new URL('../server.mjs', import.meta.url));
const TOKEN = 'server-test-token-0123456789';

function expectUsageError(fn) {
  assert.throws(fn, (err) => err && err.code === 'INVALID_INPUT');
}

function makeFakeSlot(t) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'fugu-console-server-test-'));
  const slotDir = path.join(root, 'slot-2');
  fs.mkdirSync(path.join(slotDir, 'logs'), { recursive: true });
  fs.writeFileSync(
    path.join(slotDir, 'server.properties'),
    'server-port=1124\nrcon.port=25576\nenable-rcon=false\n',
  );
  fs.writeFileSync(path.join(slotDir, 'logs', 'latest.log'), '');
  const realSlot = fs.realpathSync(slotDir);
  const coordStatus = {
    ok: true,
    slots: {
      'slot-2': { targetPath: realSlot, serverPort: 1124, rconPort: 25576 },
    },
  };
  const env = { ...process.env, FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  const coordCache = {
    get: async () => coordStatus,
    invalidate: () => {},
  };
  t.after(() => {
    try {
      fs.rmSync(root, { recursive: true, force: true });
    } catch {
      // ignore
    }
  });
  return { root, realSlot, env, coordCache, coordStatus };
}

function makeCountingCoordCache(status) {
  const cache = {
    calls: 0,
    get: async () => {
      cache.calls += 1;
      return status;
    },
    invalidate: () => {},
  };
  return cache;
}

function makeFakeBeta(t) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'fugu-console-beta-test-'));
  const betaDir = path.join(root, 'beta');
  fs.mkdirSync(path.join(betaDir, 'logs'), { recursive: true });
  fs.writeFileSync(
    path.join(betaDir, 'server.properties'),
    'server-port=25565\nrcon.port=25578\nenable-rcon=true\nrcon.password=test-beta-password\n',
  );
  fs.writeFileSync(path.join(betaDir, 'logs', 'latest.log'), '');
  const realBeta = fs.realpathSync(betaDir);
  const env = { ...process.env, FUGU_CONSOLE_BETA_DIR: betaDir, LOCALAPPDATA: root };
  delete env.FUGU_CONSOLE_SLOT1_DIR;
  const coordCache = makeCountingCoordCache({ ok: true, slots: {} });
  t.after(() => {
    try {
      fs.rmSync(root, { recursive: true, force: true });
    } catch {
      // ignore
    }
  });
  return { root, realBeta, env, coordCache };
}

function makeFakeSlot1(t) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'fugu-console-slot1-test-'));
  const slot1Dir = path.join(root, 'slot-1');
  fs.mkdirSync(path.join(slot1Dir, 'logs'), { recursive: true });
  fs.writeFileSync(
    path.join(slot1Dir, 'server.properties'),
    'server-port=1123\nrcon.port=25575\nenable-rcon=false\n',
  );
  fs.writeFileSync(path.join(slot1Dir, 'logs', 'latest.log'), '');
  const realSlot1 = fs.realpathSync(slot1Dir);
  const env = { ...process.env, FUGU_CONSOLE_SLOT1_DIR: slot1Dir, LOCALAPPDATA: root };
  delete env.FUGU_CONSOLE_BETA_DIR;
  const coordStatus = {
    ok: true,
    slots: {
      'slot-1': { targetPath: realSlot1, serverPort: 1123, rconPort: 25575 },
    },
  };
  const coordCache = makeCountingCoordCache(coordStatus);
  t.after(() => {
    try {
      fs.rmSync(root, { recursive: true, force: true });
    } catch {
      // ignore
    }
  });
  return { root, realSlot1, env, coordCache, coordStatus };
}

test('parseArgs: 正常解析（--target/--port/--coord-owner）と既定値', () => {
  const parsed = parseArgs(['--target', 'slot-2', '--port', '9000', '--coord-owner', 'abc']);
  assert.equal(parsed.target, 'slot-2');
  assert.equal(parsed.port, 9000);
  assert.equal(parsed.coordOwner, 'abc');
  assert.equal(parsed.maxLogBuffer, 2000);
  assert.equal(parsed.open, false);
  assert.equal(parsed.help, false);

  const minimal = parseArgs(['--target', 'slot-3']);
  assert.equal(minimal.target, 'slot-3');
  assert.equal(minimal.port, 8899);
  assert.equal(minimal.coordOwner, undefined);

  const eqForm = parseArgs([
    '--target=slot-2',
    '--port=9001',
    '--coord-owner=owner-1',
    '--max-log-buffer=500',
  ]);
  assert.equal(eqForm.target, 'slot-2');
  assert.equal(eqForm.port, 9001);
  assert.equal(eqForm.coordOwner, 'owner-1');
  assert.equal(eqForm.maxLogBuffer, 500);
});

test("parseArgs: --coord-owner '' は null 扱い、--max-log-buffer の範囲検証", () => {
  assert.equal(parseArgs(['--target', 'slot-2', '--coord-owner', '']).coordOwner, null);
  assert.equal(parseArgs(['--target', 'slot-2', '--coord-owner=']).coordOwner, null);
  assert.equal(parseArgs(['--target', 'slot-2', '--max-log-buffer', '1']).maxLogBuffer, 1);
  assert.equal(
    parseArgs(['--target', 'slot-2', '--max-log-buffer', '10000']).maxLogBuffer,
    10000,
  );
  expectUsageError(() => parseArgs(['--target', 'slot-2', '--max-log-buffer', '0']));
  expectUsageError(() => parseArgs(['--target', 'slot-2', '--max-log-buffer', '10001']));
  expectUsageError(() => parseArgs(['--target', 'slot-2', '--max-log-buffer', 'abc']));
});

test('parseArgs: --target 無し・未知引数・不正ポート・値欠落は INVALID_INPUT', () => {
  expectUsageError(() => parseArgs([]));
  expectUsageError(() => parseArgs(['--port', '9000']));
  expectUsageError(() => parseArgs(['--target', 'slot-2', '--bogus']));
  expectUsageError(() => parseArgs(['--target', 'slot-2', 'positional']));
  expectUsageError(() => parseArgs(['--target', 'slot-2', '--port', 'abc']));
  expectUsageError(() => parseArgs(['--target', 'slot-2', '--port', '0']));
  expectUsageError(() => parseArgs(['--target', 'slot-2', '--port', '65536']));
  expectUsageError(() => parseArgs(['--target']));
  expectUsageError(() => parseArgs(['--target', 'slot-2', '--port']));
});

test('isDirectRun: モジュール import 時は false', () => {
  assert.equal(isDirectRun(), false);
});

test('CLI: --help は exit 0、--target 未指定と未知引数は exit 2', () => {
  const help = spawnSync(process.execPath, [SERVER_PATH, '--help'], {
    encoding: 'utf8',
    timeout: 30000,
  });
  assert.equal(help.status, 0, help.stderr);
  assert.ok(help.stdout.includes('--max-log-buffer'));

  const noTarget = spawnSync(process.execPath, [SERVER_PATH], {
    encoding: 'utf8',
    timeout: 30000,
  });
  assert.equal(noTarget.status, 2);

  const unknown = spawnSync(process.execPath, [SERVER_PATH, '--target', 'slot-2', '--bogus'], {
    encoding: 'utf8',
    timeout: 30000,
  });
  assert.equal(unknown.status, 2);
});

test('CLI: --target prod / slot-99 / 本番名は exit 1 かつ TARGET_REFUSED（coord を呼ばず実環境に依存しない）', () => {
  // FUGU_VERIFY_SLOTS_ROOT を存在しないパスへ向ける。早期拒否なら実 coord・実スロットに
  // 触れずに TARGET_REFUSED で終わる（旧順序では coord 障害時に COORD_UNAVAILABLE になり得た）。
  const bogusRoot = path.join(os.tmpdir(), 'fugu-console-no-such-slots-root');
  for (const target of ['prod', 'slot-99', '26.2 - コピー']) {
    const res = spawnSync(process.execPath, [SERVER_PATH, '--target', target], {
      encoding: 'utf8',
      timeout: 30000,
      env: { ...process.env, FUGU_VERIFY_SLOTS_ROOT: bogusRoot },
    });
    assert.equal(res.status, 1, `${target}: ${res.stdout}\n${res.stderr}`);
    assert.ok(
      `${res.stdout}\n${res.stderr}`.includes('TARGET_REFUSED'),
      `${target}: ${res.stdout}\n${res.stderr}`,
    );
  }
});

test('startConsoleServer: 許可外トークンは coord を呼ばず TARGET_REFUSED、許可トークンの coord 障害は COORD_UNAVAILABLE', async () => {
  const bogusRoot = path.join(os.tmpdir(), 'fugu-console-no-such-slots-root');

  for (const target of ['slot-99', 'prod', 'production', '26.2 - コピー', undefined]) {
    let getCalls = 0;
    const coordCache = {
      // 呼ばれたら失敗する偽 coord: 早期拒否なら一度も呼ばれないはず。
      get: async () => {
        getCalls += 1;
        const err = new Error('COORD_UNAVAILABLE');
        err.code = 'COORD_UNAVAILABLE';
        throw err;
      },
      invalidate: () => {},
    };
    await assert.rejects(
      startConsoleServer({
        target,
        port: 0,
        env: { ...process.env, FUGU_VERIFY_SLOTS_ROOT: bogusRoot },
        coordCache,
        dataDir: path.join(bogusRoot, 'data'),
      }),
      (err) => err && err.code === 'TARGET_REFUSED',
    );
    assert.equal(getCalls, 0, `target=${String(target)} で coord.get が呼ばれた`);
  }

  // 許可トークンでは従来どおり coord を取得し、障害時は COORD_UNAVAILABLE で落ちる。
  let getCalls = 0;
  const failingCoordCache = {
    get: async () => {
      getCalls += 1;
      const err = new Error('COORD_UNAVAILABLE');
      err.code = 'COORD_UNAVAILABLE';
      throw err;
    },
    invalidate: () => {},
  };
  await assert.rejects(
    startConsoleServer({
      target: 'slot-2',
      port: 0,
      env: { ...process.env, FUGU_VERIFY_SLOTS_ROOT: bogusRoot },
      coordCache: failingCoordCache,
      dataDir: path.join(bogusRoot, 'data'),
    }),
    (err) => err && err.code === 'COORD_UNAVAILABLE',
  );
  assert.equal(getCalls, 1);
});

test('close 待ち上限は server-restart 最悪ケース（≒220 秒）以上', () => {
  assert.ok(CLOSE_ACTION_TIMEOUT_MS >= 250000, String(CLOSE_ACTION_TIMEOUT_MS));
});

test('shutdown: 1回目は graceful に exit 0、2回目は完了待ちを中断して exit 130', async () => {
  // 1 回目のみ: close 完了後に exit 0。
  {
    const exits = [];
    const logs = [];
    let closed = false;
    const handler = createShutdownHandler({
      close: async () => {
        closed = true;
      },
      exit: (code) => exits.push(code),
      log: (msg) => logs.push(String(msg)),
    });
    await handler('SIGINT');
    assert.equal(closed, true);
    assert.deepEqual(exits, [0]);
    assert.ok(logs.every((m) => !m.includes(TOKEN)));
  }

  // 2 回目: close が未完了でも即 exit 130 し、close は 1 回だけ。SIGINT→SIGTERM でも数える。
  {
    const exits = [];
    const logs = [];
    let closeCalls = 0;
    let releaseClose;
    const closeGate = new Promise((resolve) => {
      releaseClose = resolve;
    });
    const handler = createShutdownHandler({
      close: async () => {
        closeCalls += 1;
        await closeGate;
      },
      exit: (code) => exits.push(code),
      log: (msg) => logs.push(String(msg)),
    });
    const first = handler('SIGINT');
    await new Promise((r) => setTimeout(r, 20));
    assert.equal(closeCalls, 1);
    assert.deepEqual(exits, []);

    await handler('SIGTERM');
    assert.deepEqual(exits, [130]);
    assert.equal(closeCalls, 1);
    assert.ok(logs.every((m) => !m.includes(TOKEN)));

    releaseClose();
    await first;
    assert.deepEqual(exits, [130]);
  }
});

test('startConsoleServer: opts.env 注入で一時スロット配下の slot-2 を解決し起動できる', async (t) => {
  const fake = makeFakeSlot(t);
  const started = await startConsoleServer({
    target: 'slot-2',
    coordOwner: 'test-owner',
    port: 0,
    token: TOKEN,
    env: fake.env,
    coordCache: fake.coordCache,
    dataDir: path.join(fake.root, 'data'),
    maxLogBuffer: 1234,
  });
  try {
    assert.equal(started.target.slot, 'slot-2');
    assert.equal(started.target.path, fake.realSlot);
    assert.equal(started.maxLogBuffer, 1234);
    assert.ok(started.port > 0);
    const res = await fetch(`http://127.0.0.1:${started.port}/healthz`);
    assert.equal(res.status, 200);
    assert.deepEqual(await res.json(), { ok: true });
  } finally {
    await started.close();
  }
});

test('startConsoleServer(beta): coordCache.get は 0 回で /api/meta は beta・coordManaged:false・restartSupported:false を返す', async (t) => {
  const fake = makeFakeBeta(t);
  const started = await startConsoleServer({
    target: 'beta',
    port: 0,
    token: TOKEN,
    env: fake.env,
    coordCache: fake.coordCache,
    dataDir: path.join(fake.root, 'data'),
  });
  try {
    assert.equal(started.target.slot, 'beta');
    assert.equal(started.target.path, fake.realBeta);
    assert.equal(started.target.coordManaged, false);
    assert.equal(started.target.restartSupported, false);
    assert.equal(fake.coordCache.calls, 0, 'beta 起動時は coordCache.get を呼ばない');

    const res = await fetch(`http://127.0.0.1:${started.port}/api/meta`, {
      headers: { 'x-fugu-console-token': TOKEN },
    });
    assert.equal(res.status, 200);
    const meta = await res.json();
    assert.equal(meta.target.slot, 'beta');
    assert.equal(meta.target.coordManaged, false);
    assert.equal(meta.target.restartSupported, false);
    assert.equal(fake.coordCache.calls, 0, 'beta /api/meta 後も coordCache.get を呼ばない');
  } finally {
    await started.close();
  }
});

test('startConsoleServer(slot-1): ブラウザ/SSE 未接続の待機中は coordCache.get が起動時の 1 回のみ', async (t) => {
  const fake = makeFakeSlot1(t);
  const started = await startConsoleServer({
    target: 'slot-1',
    port: 0,
    token: TOKEN,
    env: fake.env,
    coordCache: fake.coordCache,
    dataDir: path.join(fake.root, 'data'),
  });
  try {
    assert.equal(started.target.slot, 'slot-1');
    assert.equal(started.target.coordManaged, true);
    assert.equal(started.target.restartSupported, false);
    assert.equal(fake.coordCache.calls, 1, '起動時の coord 取得が 1 回');
    // ブラウザ/SSE 未接続のまま待機しても定期取得が始まらないこと（reap 書き込み抑制）
    await new Promise((r) => setTimeout(r, 500));
    assert.equal(fake.coordCache.calls, 1, '待機中は coordCache.get が増えない');
  } finally {
    await started.close();
  }
});

test('稼働ポインタ active-beta.json: 起動で生成され EADDRINUSE 失敗でも消えず close で削除される', async (t) => {
  const fake = makeFakeBeta(t);
  const dataDir = path.join(fake.root, 'data');
  const activePath = path.join(dataDir, 'active-beta.json');
  const started = await startConsoleServer({
    target: 'beta',
    port: 0,
    token: TOKEN,
    env: fake.env,
    coordCache: fake.coordCache,
    dataDir,
  });
  try {
    assert.ok(fs.existsSync(activePath), 'active-beta.json が生成される');
    const active = JSON.parse(fs.readFileSync(activePath, 'utf8'));
    assert.equal(active.pid, process.pid);
    assert.equal(active.port, started.port);
    assert.equal(typeof active.url, 'string');
    assert.ok(active.url.includes(`127.0.0.1:${started.port}`), 'url にポートが入る');
    assert.ok(active.url.includes('token='), 'url にトークンが入る');

    // 同一ポートの別インスタンスは EADDRINUSE で失敗し、既存ポインタを消さない
    const secondCoordCache = makeCountingCoordCache({ ok: true, slots: {} });
    await assert.rejects(
      startConsoleServer({
        target: 'beta',
        port: started.port,
        token: TOKEN,
        env: fake.env,
        coordCache: secondCoordCache,
        dataDir,
      }),
      (err) => err && err.code === 'EADDRINUSE',
    );
    assert.ok(fs.existsSync(activePath), 'EADDRINUSE 後も active-beta.json が残る');
    const activeAfter = JSON.parse(fs.readFileSync(activePath, 'utf8'));
    assert.equal(activeAfter.pid, process.pid);
    assert.equal(activeAfter.port, started.port);
  } finally {
    await started.close();
  }
  assert.ok(!fs.existsSync(activePath), 'close 後は active-beta.json が削除される');
});

test('startConsoleServer(B-293): systemMetrics.start は listen 後に呼ばれ、close で stop が http.close より前に呼ばれる', async (t) => {
  const fake = makeFakeSlot(t);

  // listen 後に start されたことを接続で証明するため、先に空きポートを確保して解放する。
  const probe = net.createServer();
  await new Promise((resolve, reject) => {
    probe.once('error', reject);
    probe.listen(0, '127.0.0.1', resolve);
  });
  const freePort = probe.address().port;
  await new Promise((resolve) => probe.close(resolve));

  const order = [];
  const snapshot = {
    sampledAt: '2026-12-19T00:00:00.000Z',
    stale: false,
    errorCode: null,
    cpu: { usagePercent: 1.2 },
    process: { pid: 4242 },
  };
  let startCalls = 0;
  let stopCalls = 0;
  let startHealth = null;
  const fakeSystemMetrics = {
    start() {
      startCalls += 1;
      order.push('system:start');
      // この時点ですでに listen 済みなら /healthz が 200 で応答するはず。
      startHealth = fetch(`http://127.0.0.1:${freePort}/healthz`)
        .then((r) => r.status)
        .catch((e) => `ERR:${e?.cause?.code || e?.message || e}`);
    },
    stop() {
      stopCalls += 1;
      order.push('system:stop');
    },
    noteDemand() {
      order.push('system:noteDemand');
    },
    setServerPid(pid) {
      order.push(`system:setServerPid:${pid}`);
    },
    get() {
      order.push('system:get');
      return snapshot;
    },
  };

  let started;
  try {
    started = await startConsoleServer({
      target: 'slot-2',
      coordOwner: 'test-owner',
      port: freePort,
      token: TOKEN,
      env: fake.env,
      coordCache: fake.coordCache,
      dataDir: path.join(fake.root, 'data'),
      systemMetrics: fakeSystemMetrics,
    });
    assert.equal(started.port, freePort);
    assert.equal(started.systemMetrics, fakeSystemMetrics);
    assert.equal(startCalls, 1);
    assert.equal(await startHealth, 200, 'start 時点で listen 済みであること');

    const stateRes = await fetch(`http://127.0.0.1:${freePort}/api/state`, {
      headers: { 'x-fugu-console-token': TOKEN },
    });
    assert.equal(stateRes.status, 200);
    const stateJson = await stateRes.json();
    assert.deepEqual(stateJson.system, snapshot);
    // fake スロットは enable-rcon=false のため mspt は null。
    assert.equal(stateJson.mspt, null);
    assert.ok(order.some((e) => e.startsWith('system:setServerPid:')), order.join(','));
    assert.ok(order.includes('system:noteDemand'), order.join(','));

    const originalHttpClose = started.http.close;
    started.http.close = async (...args) => {
      order.push('http:close');
      return originalHttpClose(...args);
    };
    await started.close();
    assert.equal(stopCalls, 1);
    assert.ok(order.indexOf('system:stop') >= 0, order.join(','));
    assert.ok(
      order.indexOf('system:stop') < order.indexOf('http:close'),
      `stop は http.close より前に呼ばれる: ${order.join(',')}`,
    );

    // 二重 close は無害で、stop を再度呼ばない（既存の closed ガード）。
    await started.close();
    assert.equal(stopCalls, 1);
  } finally {
    if (started) await started.close().catch(() => {});
  }
});

test('startConsoleServer(B-293): start/stop の無い fake や例外を投げる fake でも起動・終了できる', async (t) => {
  const fake = makeFakeSlot(t);

  const minimalMetrics = {
    setServerPid() {},
    noteDemand() {},
    get: () => null,
  };
  const startedMinimal = await startConsoleServer({
    target: 'slot-2',
    port: 0,
    token: TOKEN,
    env: fake.env,
    coordCache: fake.coordCache,
    dataDir: path.join(fake.root, 'data'),
    systemMetrics: minimalMetrics,
  });
  try {
    assert.ok(startedMinimal.port > 0);
    const res = await fetch(`http://127.0.0.1:${startedMinimal.port}/healthz`);
    assert.equal(res.status, 200);
    await res.text();
  } finally {
    await startedMinimal.close();
  }

  const throwingMetrics = {
    start() { throw new Error('boom start'); },
    stop() { throw new Error('boom stop'); },
    setServerPid() { throw new Error('boom pid'); },
    noteDemand() { throw new Error('boom demand'); },
    get() { throw new Error('boom get'); },
  };
  const startedThrowing = await startConsoleServer({
    target: 'slot-2',
    port: 0,
    token: TOKEN,
    env: fake.env,
    coordCache: fake.coordCache,
    dataDir: path.join(fake.root, 'data'),
    systemMetrics: throwingMetrics,
  });
  try {
    assert.ok(startedThrowing.port > 0);
    const res = await fetch(`http://127.0.0.1:${startedThrowing.port}/api/state`, {
      headers: { 'x-fugu-console-token': TOKEN },
    });
    assert.equal(res.status, 200);
    const json = await res.json();
    assert.equal(json.system, null);
    assert.equal(json.mspt, null);
  } finally {
    await startedThrowing.close();
  }
});

test('startConsoleServer(B-293): start/stop の例外は canary を出さずコードのみ初回 1 回警告する', async (t) => {
  const fake = makeFakeSlot(t);
  const CANARY = 'CANARY_SERVER_HOOK_SECRET_1a2b3c';
  const throwingMetrics = {
    start() {
      const err = new Error(`boom start ${CANARY} ${TOKEN}`);
      err.code = `BAD ${CANARY}`;
      throw err;
    },
    stop() {
      const err = new Error(`boom stop ${CANARY} ${TOKEN}`);
      err.code = 'STOP_FAILED';
      throw err;
    },
    setServerPid() {},
    noteDemand() {},
    get: () => null,
  };

  const originalConsoleError = console.error;
  const captured = [];
  console.error = (...args) => {
    captured.push(args.map((a) => String(a)).join(' '));
  };
  let started = null;
  try {
    started = await startConsoleServer({
      target: 'slot-2',
      port: 0,
      token: TOKEN,
      env: fake.env,
      coordCache: fake.coordCache,
      dataDir: path.join(fake.root, 'data'),
      systemMetrics: throwingMetrics,
    });
    assert.ok(started.port > 0);
    const res = await fetch(`http://127.0.0.1:${started.port}/api/state`, {
      headers: { 'x-fugu-console-token': TOKEN },
    });
    assert.equal(res.status, 200);
    const json = await res.json();
    assert.equal(json.system, null);
    await started.close();
    started = null;

    const hookLines = captured.filter((line) =>
      line.includes('system-metrics hook failed'),
    );
    assert.equal(hookLines.length, 1, 'start の例外は初回 1 回だけ警告し stop では再警告しない');
    assert.ok(hookLines[0].includes('code=SYSTEM_METRICS_HOOK_FAILED'));
    assert.ok(!captured.join('\n').includes(CANARY), 'canary がログに出ない');
    assert.ok(!captured.join('\n').includes(TOKEN), 'トークンがログに出ない');
    assert.ok(!captured.join('\n').includes('boom'), '例外 message がログに出ない');
  } finally {
    console.error = originalConsoleError;
    if (started) await started.close().catch(() => {});
  }
});

test('startConsoleServer: 不正な maxLogBuffer は INVALID_INPUT', async (t) => {
  const fake = makeFakeSlot(t);
  await assert.rejects(
    startConsoleServer({
      target: 'slot-2',
      env: fake.env,
      coordCache: fake.coordCache,
      dataDir: path.join(fake.root, 'data'),
      maxLogBuffer: 0,
    }),
    (err) => err && err.code === 'INVALID_INPUT',
  );
});

test('startConsoleServer: ポート使用中（EADDRINUSE）はエラーで起動しない', async (t) => {
  const fake = makeFakeSlot(t);
  const blocker = net.createServer();
  await new Promise((resolve, reject) => {
    blocker.once('error', reject);
    blocker.listen(0, '127.0.0.1', resolve);
  });
  try {
    const occupiedPort = blocker.address().port;
    await assert.rejects(
      startConsoleServer({
        target: 'slot-2',
        port: occupiedPort,
        env: fake.env,
        coordCache: fake.coordCache,
        dataDir: path.join(fake.root, 'data'),
      }),
      (err) => err && err.code === 'EADDRINUSE',
    );
  } finally {
    await new Promise((resolve) => blocker.close(() => resolve()));
  }
});

async function waitUntil(predicate, timeoutMs = 3000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (predicate()) return true;
    await new Promise((r) => setTimeout(r, 10));
  }
  return predicate();
}

function makeDelayedHttp(executeDelayMs) {
  return createConsoleHttp({
    token: TOKEN,
    port: 0,
    target: { slot: 'slot-2', path: 'C:\\fake\\slot-2' },
    coordOwner: 'test-owner',
    dataDir: os.tmpdir(),
    version: '0.1.0',
    startedAt: '2026-12-19T00:00:00.000Z',
    stateCollector: null,
    actionEngine: {
      listActions: () => [],
      prepare: async () => ({ confirmToken: 'ct-1' }),
      execute: async (id) => {
        await new Promise((r) => setTimeout(r, executeDelayMs));
        return { ok: true, actionId: id, summaryJa: '完了', output: '' };
      },
      getAudit: () => [],
    },
    digest: null,
    logBuffer: [],
    getLastLogAt: () => null,
    masker: null,
    onAfterAction: null,
  });
}

function postExecute(port) {
  return fetch(`http://127.0.0.1:${port}/api/actions/delayed-action/execute`, {
    method: 'POST',
    headers: { 'content-type': 'application/json', 'x-fugu-console-token': TOKEN },
    body: JSON.stringify({ confirmToken: 'ct-1' }),
  });
}

test('http-router: activeActionCount / waitForIdle が実行中アクションを追跡する', async () => {
  const http = makeDelayedHttp(400);
  const addr = await http.listen(0, '127.0.0.1');
  try {
    assert.equal(http.activeActionCount(), 0);
    assert.equal(await http.waitForIdle(100), true);

    const responsePromise = postExecute(addr.port);
    assert.ok(await waitUntil(() => http.activeActionCount() === 1));
    assert.equal(await http.waitForIdle(50), false);
    assert.equal(await http.waitForIdle(5000), true);
    assert.equal(http.activeActionCount(), 0);

    const res = await responsePromise;
    assert.equal(res.status, 200);
    const json = await res.json();
    assert.equal(json.ok, true);
    assert.equal(json.result.ok, true);
  } finally {
    await http.close(1000);
  }
});

test('http-router: close() は実行中アクションの完了を待ってから終了する', async () => {
  const http = makeDelayedHttp(500);
  const addr = await http.listen(0, '127.0.0.1');
  const order = [];
  try {
    const responsePromise = postExecute(addr.port).then(async (res) => {
      const json = await res.json();
      order.push('response');
      return { status: res.status, json };
    });
    assert.ok(await waitUntil(() => http.activeActionCount() === 1));

    let closeResolved = false;
    const closePromise = http.close(5000).then(() => {
      closeResolved = true;
      // close が解決する時点では実行中アクションが 0 件になっていること
      order.push(`closed:${http.activeActionCount()}`);
    });
    // アクション完了前に close が解決しないこと
    await new Promise((r) => setTimeout(r, 150));
    assert.equal(closeResolved, false);
    assert.equal(http.activeActionCount(), 1);

    const { status, json } = await responsePromise;
    assert.equal(status, 200);
    assert.equal(json.ok, true);
    await closePromise;
    assert.equal(closeResolved, true);
    assert.ok(order.includes('closed:0'));
    assert.ok(order.includes('response'));
    assert.equal(http.activeActionCount(), 0);
  } finally {
    await http.close(1000).catch(() => {});
  }
});
