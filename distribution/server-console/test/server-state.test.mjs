// B-282 server-state.mjs 単体テスト（一時ディレクトリ＋注入 rconFactory/getCoordStatus。実サーバーは触らない）
import assert from 'node:assert/strict';
import fs from 'node:fs';
import net from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { createStateCollector } from '../lib/server-state.mjs';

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

test('session.lock: level-name 既定 world 配下で running/sessionLock を判定する', async (t) => {
  const dir = makeTarget(t);
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: { 'enable-rcon': 'false' },
  });
  const state = await collector.collect();
  const expectedAt = fs.statSync(path.join(dir, 'world', 'session.lock')).mtime.toISOString();
  assert.equal(state.server.sessionLock, true);
  assert.equal(state.server.sessionLockAt, expectedAt);
  assert.equal(state.server.running, true);
  assert.equal(state.server.portListening, false);
  assert.equal(state.server.pid, null);
  assert.deepEqual(state.server.rcon, { enabled: false, ok: false, error: null });
  assert.deepEqual(state.players, { online: null, max: null, names: [] });
  assert.equal(state.tps, null);
  assert.equal(state.coord, null);
});

test('session.lock: level-name 指定時はその配下を参照する', async (t) => {
  const dir = makeTarget(t, { levelName: 'myworld' });
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: { 'enable-rcon': 'false', 'level-name': 'myworld' },
  });
  const state = await collector.collect();
  assert.equal(state.server.sessionLock, true);
  assert.equal(state.server.running, true);
});

test('session.lock: ルート直下の session.lock は使わない（実仕様は <level-name> 配下）', async (t) => {
  const dir = makeTarget(t, { lock: false, rootLock: true });
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: { 'enable-rcon': 'false' },
  });
  const state = await collector.collect();
  assert.equal(state.server.sessionLock, false);
  assert.equal(state.server.sessionLockAt, null);
  assert.equal(state.server.running, false);
});

test('session.lock: 不正な level-name は world へ倒す（パストラバーサル防止）', async (t) => {
  const dir = makeTarget(t);
  const collector = createStateCollector({
    target: { slot: 'slot-2', path: dir },
    serverProps: { 'enable-rcon': 'false', 'level-name': '../evil' },
  });
  const state = await collector.collect();
  assert.equal(state.server.sessionLock, true);
});

test('portListening/pid: 実際に LISTEN 中のポートと所有 PID を返す', async (t) => {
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
  });
  const state = await collector.collect();
  assert.equal(state.server.portListening, true);
  assert.equal(state.server.running, true);
  assert.equal(state.server.pid, process.pid);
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
  });
  const state = await collector.collect();
  assert.equal(seen.length, 1);
  assert.equal(seen[0].password, SECRET); // 内部保持のみ（返却形には出さない）
  assert.equal(state.server.rcon.enabled, true);
  assert.equal(state.server.rcon.ok, false);
  assert.ok(!String(state.server.rcon.error).includes(SECRET));
  assert.deepEqual(state.players, { online: null, max: null, names: [] });
  assert.equal(state.tps, null);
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
  });
  const state = await collector.collect();
  assert.deepEqual(state.server.rcon, { enabled: true, ok: true, error: null });
  assert.deepEqual(state.players, { online: 2, max: 20, names: ['Alice', 'Bob'] });
  assert.ok(typeof state.tps === 'string' && state.tps.includes('19.9'));
  assert.ok(!state.tps.includes(SECRET));
  assert.equal(closed, 1);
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
