// B-282 server-state.mjs 単体テスト（一時ディレクトリ＋注入 rconFactory/getCoordStatus。実サーバーは触らない）
import assert from 'node:assert/strict';
import fs from 'node:fs';
import net from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { createStateCollector, isSessionLockHeld, resolveSessionLockPath } from '../lib/server-state.mjs';

const SECRET = 'sekret-rcon-pw';

function makeTarget(t, { levelName = 'world', lock = true, rootLock = false } = {}) {
  const dir = fs.mkdtempSync(path.join(tmpdir(), 'fugu-state-target-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  if (lock) {
    fs.mkdirSync(path.join(dir, levelName), { recursive: true });
    fs.writeFileSync(path.join(dir, levelName, 'session.lock'), '', 'utf8');
  }
  if (rootLock) {
    fs.writeFileSync(path.join(dir, 'session.lock'), '', 'utf8');
  }
  return dir;
}

function failingRconFactory(seen) {
  return (opts) => {
    seen.push(opts);
    return {
      async connect() { throw new Error(`connect failed password=${SECRET}`); },
      async command() { throw new Error('unreachable'); },
      close() {},
    };
  };
}

test('session.lock: level-name 既定 world 配下で running/sessionLock を判定する（lockCheck=true で保持中）', async (t) => {
  const dir = makeTarget(t);
  const seenLockPaths = [];
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: { 'enable-rcon': 'false' },
    lockCheck: async (lockPath) => { seenLockPaths.push(lockPath); return true; },
  });
  const state = await collector.collect();
  const expectedAt = fs.statSync(path.join(dir, 'world', 'session.lock')).mtime.toISOString();
  assert.equal(state.server.sessionLock, true);
  assert.equal(state.server.sessionLockAt, expectedAt);
  assert.equal(state.server.running, true);
  assert.equal(state.server.portListening, false);
  assert.equal(state.server.pid, null);
  assert.deepEqual(seenLockPaths, [path.join(dir, 'world', 'session.lock')]);
  assert.deepEqual(state.server.rcon, { enabled: false, ok: false, error: null });
  assert.deepEqual(state.players, { online: null, max: null, names: [] });
  assert.equal(state.tps, null);
  assert.equal(state.mspt, null);
  assert.equal(state.coord, null);
});

test('session.lock: level-name 指定時はその配下を参照する', async (t) => {
  const dir = makeTarget(t, { levelName: 'myworld' });
  const seenLockPaths = [];
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: { 'enable-rcon': 'false', 'level-name': 'myworld' },
    lockCheck: async (lockPath) => { seenLockPaths.push(lockPath); return true; },
  });
  const state = await collector.collect();
  assert.equal(state.server.sessionLock, true);
  assert.equal(state.server.running, true);
  assert.deepEqual(seenLockPaths, [path.join(dir, 'myworld', 'session.lock')]);
});

test('session.lock: 空白・日本語の level-name はそのまま配下を参照する', async (t) => {
  for (const levelName of ['my world', '私のワールド']) {
    const dir = makeTarget(t, { levelName });
    const seenLockPaths = [];
    const collector = createStateCollector({
      target: { slot: 'slot-2', path: dir },
      serverProps: { 'enable-rcon': 'false', 'level-name': levelName },
      lockCheck: async (lockPath) => { seenLockPaths.push(lockPath); return true; },
    });
    const state = await collector.collect();
    assert.equal(state.server.sessionLock, true, levelName);
    assert.deepEqual(seenLockPaths, [path.join(dir, levelName, 'session.lock')]);
  }
});

test('session.lock: ルート直下の session.lock は使わない（実仕様は <level-name> 配下）', async (t) => {
  const dir = makeTarget(t, { lock: false, rootLock: true });
  const seenLockPaths = [];
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: { 'enable-rcon': 'false' },
    // 正しいパス配下にファイルがある場合のみ保持中とみなすモックで、パス解決を検証する
    lockCheck: async (lockPath) => { seenLockPaths.push(lockPath); return fs.existsSync(lockPath); },
  });
  const state = await collector.collect();
  assert.equal(state.server.sessionLock, false);
  assert.equal(state.server.sessionLockAt, null);
  assert.equal(state.server.running, false);
  assert.deepEqual(seenLockPaths, [path.join(dir, 'world', 'session.lock')]);
});

test('session.lock: 不正な level-name は world へ倒す（パストラバーサル防止）', async (t) => {
  const dir = makeTarget(t);
  const seenLockPaths = [];
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: { 'enable-rcon': 'false', 'level-name': '../evil' },
    lockCheck: async (lockPath) => { seenLockPaths.push(lockPath); return true; },
  });
  const state = await collector.collect();
  assert.equal(state.server.sessionLock, true);
  assert.deepEqual(seenLockPaths, [path.join(dir, 'world', 'session.lock')]);
});

test('session.lock: ファイルは存在するが排他オープン可（lockCheck=false）なら running/sessionLock=false（stale lock）', async (t) => {
  const dir = makeTarget(t);
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: { 'enable-rcon': 'false' },
    lockCheck: async () => false,
  });
  const state = await collector.collect();
  const expectedAt = fs.statSync(path.join(dir, 'world', 'session.lock')).mtime.toISOString();
  assert.equal(state.server.sessionLock, false);
  assert.equal(state.server.sessionLockAt, expectedAt);
  assert.equal(state.server.portListening, false);
  assert.equal(state.server.running, false);
});

test('session.lock: lockCheck が null（不明）なら sessionLock=false とし running はポートのみで判定する', async (t) => {
  const dir = makeTarget(t);
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: { 'enable-rcon': 'false' },
    lockCheck: async () => null,
  });
  const state = await collector.collect();
  assert.equal(state.server.sessionLock, false);
  assert.equal(state.server.running, false);
});

test('resolveSessionLockPath: level-name の安全解決', () => {
  const base = path.join('C:', 'slot');
  assert.equal(resolveSessionLockPath(base, {}), path.join(base, 'world', 'session.lock'));
  assert.equal(resolveSessionLockPath(base, null), path.join(base, 'world', 'session.lock'));
  assert.equal(resolveSessionLockPath(base, { 'level-name': 'my_world-1.2' }), path.join(base, 'my_world-1.2', 'session.lock'));
  // 通常文字（空白・日本語）は許可する（ASCII 限定にしない）
  assert.equal(resolveSessionLockPath(base, { 'level-name': 'my world' }), path.join(base, 'my world', 'session.lock'));
  assert.equal(resolveSessionLockPath(base, { 'level-name': '私のワールド' }), path.join(base, '私のワールド', 'session.lock'));
  assert.equal(resolveSessionLockPath(base, { 'level-name': 'a b' }), path.join(base, 'a b', 'session.lock'));
  for (const bad of ['../evil', '../x', 'a/b', 'a\\b', '', '   ', '..', '.', 'a\u0007b', 'C:foo', 'a:b', ' world', 'world ', ' world ', '.world', 'world.', '..world']) {
    assert.equal(resolveSessionLockPath(base, { 'level-name': bad }), path.join(base, 'world', 'session.lock'), `bad=${JSON.stringify(bad)}`);
  }
  assert.equal(resolveSessionLockPath(null, {}), null);
  assert.equal(resolveSessionLockPath('', {}), null);
});

test('portListening/pid: 実際に LISTEN 中のポートと注入 PID を返す（実 PowerShell 非依存）', async (t) => {
  const dir = makeTarget(t, { lock: false });
  const server = net.createServer();
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', resolve);
  });
  t.after(() => new Promise((resolve) => server.close(resolve)));
  const port = server.address().port;
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir, serverPort: port },
    serverProps: { 'server-port': String(port), 'enable-rcon': 'false' },
    lockCheck: async () => false,
    pidProvider: async (p) => { assert.equal(p, port); return process.pid; },
  });
  const state = await collector.collect();
  assert.equal(state.server.portListening, true);
  assert.equal(state.server.running, true);
  assert.equal(state.server.pid, process.pid);
});

test('pidProvider: 注入した固定 PID を返し、例外時は null に倒す', async (t) => {
  const dir = makeTarget(t, { lock: false });
  const okCollector = createStateCollector({
    target: { slot: 'slot-2', path: dir, serverPort: 1124 },
    serverProps: { 'server-port': '1124', 'enable-rcon': 'false' },
    lockCheck: async () => false,
    pidProvider: async (port) => { assert.equal(port, 1124); return 424242; },
  });
  assert.equal((await okCollector.collect()).server.pid, 424242);

  const failingCollector = createStateCollector({
    target: { slot: 'slot-2', path: dir, serverPort: 1124 },
    serverProps: { 'server-port': '1124', 'enable-rcon': 'false' },
    lockCheck: async () => false,
    pidProvider: async () => { throw new Error('pid lookup failed'); },
  });
  assert.equal((await failingCollector.collect()).server.pid, null);
});

test('RCON 未接続時: rcon.ok=false・players/tps は null で、エラー文から秘密をマスクする', async (t) => {
  const dir = makeTarget(t);
  const seen = [];
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: {
      'enable-rcon': 'true', 'rcon.port': '25576', 'rcon.password': SECRET,
    },
    rconFactory: failingRconFactory(seen),
    lockCheck: async () => false,
  });
  const state = await collector.collect();
  assert.equal(seen.length, 1);
  assert.equal(seen[0].password, SECRET); // 内部保持のみ（返却形には出さない）
  assert.equal(state.server.rcon.enabled, true);
  assert.equal(state.server.rcon.ok, false);
  assert.ok(!String(state.server.rcon.error).includes(SECRET));
  assert.deepEqual(state.players, { online: null, max: null, names: [] });
  assert.equal(state.tps, null);
  assert.equal(state.mspt, null);
  assert.ok(!JSON.stringify(state).includes(SECRET));
});

test('RCON 成功時: list をパースし tps 文字列をマスクして返す', async (t) => {
  const dir = makeTarget(t);
  let closed = 0;
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: {
      'enable-rcon': 'true', 'rcon.port': '25576', 'rcon.password': SECRET,
    },
    rconFactory: () => ({
      async connect() {},
      async command(cmd) {
        if (cmd === 'list') return 'There are 2 of a max of 20 players online: Alice, Bob';
        if (cmd === 'tps') return `TPS 19.9 password=${SECRET}`;
        throw new Error(`unknown command ${cmd}`);
      },
      close() { closed += 1; },
    }),
    lockCheck: async () => false,
  });
  const state = await collector.collect();
  assert.deepEqual(state.server.rcon, { enabled: true, ok: true, error: null });
  assert.deepEqual(state.players, { online: 2, max: 20, names: ['Alice', 'Bob'] });
  assert.ok(typeof state.tps === 'string' && state.tps.includes('19.9'));
  assert.ok(!state.tps.includes(SECRET));
  // mspt は未知コマンドとして throw されるモックでも null に倒し、state を壊さない。
  assert.equal(state.mspt, null);
  assert.equal(closed, 1);
});

test('RCON tps: Minecraft 装飾コードを除去し 1m/5m/15m 形式に整形する', async (t) => {
  const dir = makeTarget(t);
  const factoryWith = (tpsResp) => () => ({
    async connect() {},
    async command(cmd) {
      if (cmd === 'list') return 'There are 0 of a max of 20 players online:';
      if (cmd === 'tps') return tpsResp;
      throw new Error(`unknown command ${cmd}`);
    },
    close() {},
  });
  const baseProps = {
    'enable-rcon': 'true', 'rcon.port': '25576', 'rcon.password': SECRET,
  };

  const full = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: baseProps,
    rconFactory: factoryWith('§6TPS from last 1m, 5m, 15m: §a20.0§r, §a20.0§r, §a20.0\n'),
    lockCheck: async () => false,
  });
  const fullState = await full.collect();
  assert.equal(fullState.tps, '1m 20.0 / 5m 20.0 / 15m 20.0');
  assert.ok(!fullState.tps.includes('§'));

  // 数値が 3 つ揃わない場合は装飾コード除去＋trim のみで返す。
  const partial = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: baseProps,
    rconFactory: factoryWith('§6TPS from last 1m, 5m, 15m: §a20.0§r, §a19.5§r\n'),
    lockCheck: async () => false,
  });
  const partialState = await partial.collect();
  assert.equal(partialState.tps, 'TPS from last 1m, 5m, 15m: 20.0, 19.5');
  assert.ok(!partialState.tps.includes('§'));
  assert.equal(partialState.mspt, null);
});

test('RCON mspt: 装飾コードを除去し 5s/1m/5m 形式に整形し、tps の後に取得する', async (t) => {
  const dir = makeTarget(t);
  const commands = [];
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: {
      'enable-rcon': 'true', 'rcon.port': '25576', 'rcon.password': SECRET,
    },
    rconFactory: () => ({
      async connect() {},
      async command(cmd) {
        commands.push(cmd);
        if (cmd === 'list') return 'There are 1 of a max of 20 players online: Alice';
        if (cmd === 'tps') return '§6TPS from last 1m, 5m, 15m: §a20.0§r, §a20.0§r, §a20.0\n';
        if (cmd === 'mspt') return '§6MSPT from last 5s, 1m, 5m: §a12.3§r, §a10.4§r, §a9.8\n';
        throw new Error(`unknown command ${cmd}`);
      },
      close() {},
    }),
    lockCheck: async () => false,
  });
  const state = await collector.collect();
  assert.deepEqual(commands, ['list', 'tps', 'mspt']);
  assert.equal(state.mspt, '5s 12.3 / 1m 10.4 / 5m 9.8');
  assert.ok(!state.mspt.includes('§'));
  assert.equal(state.tps, '1m 20.0 / 5m 20.0 / 15m 20.0');
  assert.deepEqual(state.server.rcon, { enabled: true, ok: true, error: null });
});

test('RCON mspt: 実機 Paper 26.2 形式（Server tick times）をラベル付き 1 行に整形する', async (t) => {
  const dir = makeTarget(t);
  const baseProps = {
    'enable-rcon': 'true', 'rcon.port': '25576', 'rcon.password': SECRET,
  };
  const factoryWithMspt = (msptResp) => () => ({
    async connect() {},
    async command(cmd) {
      if (cmd === 'list') return 'There are 0 of a max of 20 players online:';
      if (cmd === 'tps') return 'TPS from last 1m, 5m, 15m: 20.0, 20.0, 20.0';
      if (cmd === 'mspt') return msptResp;
      throw new Error(`unknown command ${cmd}`);
    },
    close() {},
  });

  // 実機フィクスチャ: § 色コード・改行・色コード除去後に残る先頭 "? " ノイズを含む。
  const real = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: baseProps,
    rconFactory: factoryWithMspt('§6Server tick times (avg/min/max) from last §f5s§7, §f10s§7, §f1m§7:\n§f? 0.6/0.1/2.3, §f0.7/0.1/2.3§7, §f0.7/0.1/7.5\n'),
    lockCheck: async () => false,
  });
  const realState = await real.collect();
  assert.equal(realState.mspt, '5s 0.6/0.1/2.3 / 10s 0.7/0.1/2.3 / 1m 0.7/0.1/7.5');
  assert.ok(!realState.mspt.includes('§'));
  assert.ok(!realState.mspt.includes('?'));

  // 数値 3 組が取れない場合は従来フォールバック（改行を 1 スペースへ）で返す。
  const partial = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: baseProps,
    rconFactory: factoryWithMspt('§6Server tick times (avg/min/max) from last §f5s§7, §f10s§7, §f1m§7:\n§f0.6/0.1/2.3, §f0.7/0.1/2.3\n'),
    lockCheck: async () => false,
  });
  const partialState = await partial.collect();
  assert.equal(partialState.mspt, 'Server tick times (avg/min/max) from last 5s, 10s, 1m: 0.6/0.1/2.3, 0.7/0.1/2.3');
});

test('RCON mspt: 形式不明応答は装飾除去＋trim＋200 字上限で返し、秘密はマスクする', async (t) => {
  const dir = makeTarget(t);
  const baseProps = {
    'enable-rcon': 'true', 'rcon.port': '25576', 'rcon.password': SECRET,
  };
  const factoryWithMspt = (msptResp) => () => ({
    async connect() {},
    async command(cmd) {
      if (cmd === 'list') return 'There are 0 of a max of 20 players online:';
      if (cmd === 'tps') return 'TPS from last 1m, 5m, 15m: 20.0, 20.0, 20.0';
      if (cmd === 'mspt') return msptResp;
      throw new Error(`unknown command ${cmd}`);
    },
    close() {},
  });

  const unknownFormat = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: baseProps,
    rconFactory: factoryWithMspt(` §6MSPT custom ${SECRET} value\n`),
    lockCheck: async () => false,
  });
  const unknownState = await unknownFormat.collect();
  assert.ok(typeof unknownState.mspt === 'string' && unknownState.mspt.startsWith('MSPT custom'));
  assert.ok(!unknownState.mspt.includes('§'));
  assert.ok(!unknownState.mspt.includes(SECRET));

  const longState = await createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: baseProps,
    rconFactory: factoryWithMspt('x'.repeat(300)),
    lockCheck: async () => false,
  }).collect();
  assert.equal(longState.mspt.length, 200);
});

test('RCON mspt: 例外・未知コマンド応答・空・非文字列は null になり tps/state を壊さない', async (t) => {
  const dir = makeTarget(t);
  const baseProps = {
    'enable-rcon': 'true', 'rcon.port': '25576', 'rcon.password': SECRET,
  };
  const cases = [
    ['throw', () => { throw new Error('unknown command mspt'); }],
    ['unknown-command-response', () => 'Unknown command. Type "help" for list of commands'],
    ['unknown-or-incomplete', () => 'Unknown or incomplete command, see below for error'],
    ['empty', () => ''],
    ['blank-decorated', () => ' §a \n'],
    ['null', () => null],
    ['number', () => 42],
  ];
  for (const [label, msptHandler] of cases) {
    const collector = createStateCollector({
      target: { slot: 'slot-2', path: dir },
      serverProps: baseProps,
      rconFactory: () => ({
        async connect() {},
        async command(cmd) {
          if (cmd === 'list') return 'There are 0 of a max of 20 players online:';
          if (cmd === 'tps') return 'TPS from last 1m, 5m, 15m: 20.0, 19.0, 18.0';
          if (cmd === 'mspt') return msptHandler();
          throw new Error(`unknown command ${cmd}`);
        },
        close() {},
      }),
      lockCheck: async () => false,
    });
    const state = await collector.collect();
    assert.equal(state.mspt, null, label);
    assert.equal(state.tps, '1m 20.0 / 5m 19.0 / 15m 18.0', label);
    assert.deepEqual(state.server.rcon, { enabled: true, ok: true, error: null }, label);
    assert.deepEqual(state.players, { online: 0, max: 20, names: [] }, label);
  }
});

test('RCON mspt: tps が throw しても mspt は独立して取得できる', async (t) => {
  const dir = makeTarget(t);
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: {
      'enable-rcon': 'true', 'rcon.port': '25576', 'rcon.password': SECRET,
    },
    rconFactory: () => ({
      async connect() {},
      async command(cmd) {
        if (cmd === 'list') return 'There are 0 of a max of 20 players online:';
        if (cmd === 'tps') throw new Error('tps unavailable');
        if (cmd === 'mspt') return 'MSPT from last 5s, 1m, 5m: 12.3, 10.4, 9.8';
        throw new Error(`unknown command ${cmd}`);
      },
      close() {},
    }),
    lockCheck: async () => false,
  });
  const state = await collector.collect();
  assert.equal(state.tps, null);
  assert.equal(state.mspt, '5s 12.3 / 1m 10.4 / 5m 9.8');
  assert.deepEqual(state.server.rcon, { enabled: true, ok: true, error: null });
});

test('coord: 対象スロットを抽出し、coordキャッシュと invalidate を効かせる', async (t) => {
  const dir = makeTarget(t);
  let calls = 0;
  const lease = {
    leaseId: 'lease-1', owner: 'me', slot: 'slot-2',
    expiresAt: '2026-12-19T12:00:00.000Z', purpose: `server-console password=${SECRET}`,
  };
  const reservation = {
    reservationId: 'res-1', owner: 'me', slot: 'slot-2',
    startAt: '2026-12-19T11:00:00.000Z', endAt: '2026-12-19T12:00:00.000Z',
  };
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: { 'enable-rcon': 'false', 'rcon.password': SECRET },
    lockCheck: async () => false,
    cacheMs: 0,
    coordCacheMs: 60000,
    getCoordStatus: async () => {
      calls += 1;
      return {
        ok: true,
        slots: {
          'slot-2': { activeLease: lease, nextReservation: reservation, reservations: [reservation] },
          'slot-3': { activeLease: null, nextReservation: null, reservations: [] },
        },
      };
    },
  });

  const first = await collector.collect();
  assert.equal(first.coord.slot, 'slot-2');
  assert.equal(first.coord.activeLease.leaseId, 'lease-1');
  assert.equal(first.coord.nextReservation.reservationId, 'res-1');
  assert.equal(first.coord.reservations.length, 1);
  assert.ok(!JSON.stringify(first.coord).includes(SECRET));

  const second = await collector.collect();
  assert.equal(calls, 1); // coord キャッシュ内（cacheMs=0 でも coord は再利用）
  assert.equal(second.coord.activeLease.leaseId, 'lease-1');

  collector.invalidate();
  await collector.collect();
  assert.equal(calls, 2); // invalidate で coord キャッシュも破棄される
});

test('B-315 beta（coordManaged:false）: getCoordStatus を呼ばず coord=null で RCON tps/mspt/players を取得する', async (t) => {
  const dir = makeTarget(t);
  let coordCalls = 0;
  const collector = createStateCollector({
    target: { slot: 'beta', path: dir, coordManaged: false, restartSupported: false },
    serverProps: {
      'enable-rcon': 'true', 'rcon.port': '25578', 'rcon.password': SECRET,
    },
    getCoordStatus: async () => {
      coordCalls += 1;
      return {
        ok: true,
        slots: {
          beta: { activeLease: { leaseId: 'should-not-be-read' }, nextReservation: null, reservations: [] },
        },
      };
    },
    rconFactory: () => ({
      async connect() {},
      async command(cmd) {
        if (cmd === 'list') return 'There are 1 of a max of 20 players online: Alice';
        if (cmd === 'tps') return 'TPS from last 1m, 5m, 15m: 20.0, 19.9, 19.8';
        if (cmd === 'mspt') return 'MSPT from last 5s, 1m, 5m: 12.3, 10.4, 9.8';
        throw new Error(`unknown command ${cmd}`);
      },
      close() {},
    }),
    lockCheck: async () => false,
  });
  const state = await collector.collect();
  assert.equal(coordCalls, 0, 'beta では getCoordStatus を呼ばない');
  assert.equal(state.coord, null);
  assert.deepEqual(state.players, { online: 1, max: 20, names: ['Alice'] });
  assert.equal(state.tps, '1m 20.0 / 5m 19.9 / 15m 19.8');
  assert.equal(state.mspt, '5s 12.3 / 1m 10.4 / 5m 9.8');
  assert.deepEqual(state.server.rcon, { enabled: true, ok: true, error: null });
});

// ---- isSessionLockHeld 実動テスト（実 PowerShell 排他オープン）----

test('isSessionLockHeld: 偽 spawnImpl で FREE/LOCKED/ABSENT・環境変数渡し・タイムアウト=null を検証', async (t) => {
  const dir = fs.mkdtempSync(path.join(tmpdir(), 'fugu-lockcheck-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const lockPath = path.join(dir, 'world', 'session.lock');
  fs.mkdirSync(path.dirname(lockPath), { recursive: true });
  fs.writeFileSync(lockPath, '', 'utf8');

  const seen = [];
  const fakeExec = (output) => (file, args, opts, cb) => {
    seen.push({ file, args, opts });
    cb(null, `${output}\n`, '');
  };
  assert.equal(await isSessionLockHeld(lockPath, { spawnImpl: fakeExec('FREE') }), false);
  assert.equal(await isSessionLockHeld(lockPath, { spawnImpl: fakeExec('LOCKED') }), true);
  assert.equal(await isSessionLockHeld(lockPath, { spawnImpl: fakeExec('ABSENT') }), false);
  assert.equal(seen.length, 3);
  for (const call of seen) {
    assert.equal(call.file, 'powershell.exe');
    assert.equal(call.opts.shell, false);
    assert.equal(call.opts.env.FUGU_LOCK_CHECK_PATH, lockPath);
    assert.ok(call.args.includes('-NoProfile'));
    assert.ok(call.args.includes('-Command'));
    assert.ok(call.args.some((a) => String(a).includes('FileShare') && String(a).includes('None')));
  }
  // コールバックしない偽プロセスはタイムアウトで null（不明）
  const hanging = () => {};
  assert.equal(await isSessionLockHeld(lockPath, { timeoutMs: 100, spawnImpl: hanging }), null);
  // 失敗（exec エラー）も null
  const failing = (file, args, opts, cb) => cb(new Error('spawn failed'));
  assert.equal(await isSessionLockHeld(lockPath, { spawnImpl: failing }), null);
});

test('isSessionLockHeld 実測: 無し=false（ABSENT）/ 未保持=false（FREE）を実 PowerShell で 1 箇所だけ確認', async (t) => {
  // 時間依存の別プロセス保持（LOCKED 実測）はここでは行わず、偽 spawnImpl テストで LOCKED 解析を担保する。
  const dir = fs.mkdtempSync(path.join(tmpdir(), 'fugu-lockreal-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const lockPath = path.join(dir, 'world', 'session.lock');
  fs.mkdirSync(path.dirname(lockPath), { recursive: true });

  // ABSENT: ファイル無し（existsSync で即 false、PowerShell は起動しない）
  assert.equal(await isSessionLockHeld(lockPath), false);

  // FREE: ファイルあり・未保持（実 PowerShell 排他オープンが 1 回だけ）
  fs.writeFileSync(lockPath, '', 'utf8');
  assert.equal(await isSessionLockHeld(lockPath), false);
});
