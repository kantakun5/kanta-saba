// B-282 coord.mjs 単体テスト（フィクスチャJSON＋注入 runner。台帳変更は行わない）
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { acquireSlot, analyzeSlot, createCoordCache, readCoordStatus, releaseLease } from '../lib/coord.mjs';

const NOW = Date.parse('2026-12-19T10:00:00.000Z');
const iso = (ms) => new Date(ms).toISOString();

function lease(overrides = {}) {
  return {
    leaseId: 'lease-aaa',
    owner: 'me',
    ownerPid: 0,
    ownerPidCreation: '',
    slot: 'slot-2',
    resources: ['verify-server'],
    targetPath: 'C:\\fugu-verify\\slot-2',
    serverPort: 1124,
    rconPort: 25576,
    purpose: 'test',
    reservationId: '',
    acquiredAt: iso(NOW - 60000),
    expiresAt: iso(NOW + 600000),
    lastHeartbeatAt: iso(NOW - 60000),
    ...overrides,
  };
}

function reservation(overrides = {}) {
  return {
    reservationId: 'res-1',
    owner: 'other',
    resource: 'verify-server',
    slot: 'slot-2',
    startAt: iso(NOW + 30000),
    endAt: iso(NOW + 1800000),
    noShowGraceMinutes: 3,
    priority: 'normal',
    purpose: 'test-reservation',
    strictTime: false,
    createdAt: iso(NOW - 60000),
    ...overrides,
  };
}

function statusWith(slotViewOverrides = {}) {
  return {
    ok: true,
    coordDir: 'C:\\Users\\x\\AppData\\Local\\fugu-coord',
    now: iso(NOW),
    updatedAt: iso(NOW),
    reaped: { leases: 0, reservations: 0, queue: 0, lanesMarkedStale: 0, lanesPruned: 0, changed: false },
    slots: {
      'slot-2': {
        name: 'slot-2',
        targetPath: 'C:\\fugu-verify\\slot-2',
        dirExists: true,
        serverPort: 1124,
        rconPort: 25576,
        priority: 1,
        activeLease: null,
        nextReservation: null,
        reservations: [],
        ...slotViewOverrides,
      },
      'slot-3': {
        name: 'slot-3',
        targetPath: 'C:\\fugu-verify\\slot-3',
        dirExists: true,
        serverPort: 1125,
        rconPort: 25577,
        priority: 2,
        activeLease: null,
        nextReservation: null,
        reservations: [],
      },
    },
    singletons: {},
    leases: [],
    reservations: [],
    queue: [],
    lanes: {},
    laneConflicts: [],
  };
}

// ---- analyzeSlot ----

test('analyzeSlot: 自分の有効リースは再利用対象（busy=false, ownLease）', () => {
  const mine = lease({ owner: 'me' });
  const r = analyzeSlot(statusWith({ activeLease: mine }), 'slot-2', 'me', NOW);
  assert.equal(r.busy, false);
  assert.equal(r.ownLease.leaseId, 'lease-aaa');
  assert.equal(r.activeLease.leaseId, 'lease-aaa');
});

test('analyzeSlot: 他人の有効リースは busy', () => {
  const r = analyzeSlot(statusWith({ activeLease: lease({ owner: 'someone-else' }) }), 'slot-2', 'me', NOW);
  assert.equal(r.busy, true);
  assert.match(r.reason, /使用中/);
  assert.equal(r.ownLease, null);
});

test('analyzeSlot: 期限切れリースは占有扱いしない', () => {
  const expired = lease({ owner: 'someone-else', expiresAt: iso(NOW - 1000) });
  const r = analyzeSlot(statusWith({ activeLease: expired }), 'slot-2', 'me', NOW);
  assert.equal(r.busy, false);
  assert.equal(r.activeLease, null);
});

test('analyzeSlot: expiresAt が NaN（不正/欠如）のリースは有効扱いしない', () => {
  const otherBad = lease({ owner: 'someone-else', expiresAt: 'not-a-date' });
  const ro = analyzeSlot(statusWith({ activeLease: otherBad }), 'slot-2', 'me', NOW);
  assert.equal(ro.busy, false);
  assert.equal(ro.activeLease, null);
  assert.equal(ro.ownLease, null);

  const mineBad = lease({ owner: 'me', expiresAt: '' });
  const rm = analyzeSlot(statusWith({ activeLease: mineBad }), 'slot-2', 'me', NOW);
  assert.equal(rm.ownLease, null);
  assert.equal(rm.activeLease, null);
});

test('analyzeSlot: 自分の予約（60秒以内開始）は ownReservationId', () => {
  const res = reservation({ owner: 'me', reservationId: 'res-mine' });
  const r = analyzeSlot(statusWith({ reservations: [res], nextReservation: res }), 'slot-2', 'me', NOW);
  assert.equal(r.busy, false);
  assert.equal(r.ownReservationId, 'res-mine');
});

test('analyzeSlot: 他人の予約（60秒以内開始）は busy', () => {
  const res = reservation({ owner: 'other', startAt: iso(NOW + 30000) });
  const r = analyzeSlot(statusWith({ reservations: [res] }), 'slot-2', 'me', NOW);
  assert.equal(r.busy, true);
  assert.match(r.reason, /予約/);
});

test('analyzeSlot: 他人の予約（開始済み未終了／no-show猶予中）は busy', () => {
  const res = reservation({ owner: 'other', startAt: iso(NOW - 120000), endAt: iso(NOW + 600000) });
  const r = analyzeSlot(statusWith({ reservations: [res] }), 'slot-2', 'me', NOW);
  assert.equal(r.busy, true);
});

test('analyzeSlot: owner 未設定の予約は busy', () => {
  const res = reservation({ owner: '', startAt: iso(NOW - 1000), endAt: iso(NOW + 600000) });
  const r = analyzeSlot(statusWith({ reservations: [res] }), 'slot-2', 'me', NOW);
  assert.equal(r.busy, true);
});

test('analyzeSlot: 60秒より先の他人の予約・終了済み予約は busy でない（空き）', () => {
  const future = reservation({ owner: 'other', startAt: iso(NOW + 120000), endAt: iso(NOW + 1800000) });
  const past = reservation({ owner: 'other', reservationId: 'res-past', startAt: iso(NOW - 3600000), endAt: iso(NOW - 1000) });
  const r = analyzeSlot(statusWith({ reservations: [future, past] }), 'slot-2', 'me', NOW);
  assert.equal(r.busy, false);
  assert.equal(r.ownReservationId, null);
});

test('analyzeSlot: 不明スロットは busy', () => {
  const r = analyzeSlot(statusWith(), 'slot-9', 'me', NOW);
  assert.equal(r.busy, true);
});

// ---- createCoordCache ----

test('createCoordCache: TTL内で再利用し force/invalidate で再取得する', async () => {
  let calls = 0;
  const load = async () => { calls += 1; return statusWith(); };
  const cache = createCoordCache({ load, ttlMs: 30000 });
  const a = await cache.get();
  const b = await cache.get();
  assert.equal(calls, 1);
  assert.equal(a, b);
  await cache.get({ force: true });
  assert.equal(calls, 2);
  cache.invalidate();
  await cache.get();
  assert.equal(calls, 3);
});

test('createCoordCache: force 同時実行でも実行中取得を共有し status を二重発火しない', async () => {
  let calls = 0;
  const load = async () => {
    calls += 1;
    await new Promise((r) => setTimeout(r, 30));
    return statusWith();
  };
  const cache = createCoordCache({ load, ttlMs: 30000 });
  const [a, b, c] = await Promise.all([cache.get(), cache.get({ force: true }), cache.get({ force: true })]);
  assert.equal(calls, 1);
  assert.equal(a, b);
  assert.equal(b, c);
});

test('createCoordCache: load 失敗は COORD_UNAVAILABLE', async () => {
  const cache = createCoordCache({ load: async () => { throw new Error('boom'); } });
  await assert.rejects(() => cache.get(), (e) => e.code === 'COORD_UNAVAILABLE');
});

// ---- readCoordStatus（注入 runner） ----

test('readCoordStatus: 正常な JSON をパースして返す', async () => {
  const expected = statusWith();
  const runCommand = async ({ file, args }) => {
    assert.equal(file, 'powershell.exe');
    assert.ok(args.includes('status'));
    assert.ok(args.includes('-Json'));
    return { stdout: JSON.stringify(expected), stderr: '', code: 0 };
  };
  const got = await readCoordStatus({ runCommand });
  assert.equal(got.ok, true);
  assert.equal(got.slots['slot-2'].serverPort, 1124);
});

test('readCoordStatus: 非JSON / ok!==true / 非ゼロ終了は COORD_UNAVAILABLE', async () => {
  await assert.rejects(
    () => readCoordStatus({ runCommand: async () => ({ stdout: 'hello', stderr: '', code: 0 }) }),
    (e) => e.code === 'COORD_UNAVAILABLE',
  );
  await assert.rejects(
    () => readCoordStatus({ runCommand: async () => ({ stdout: JSON.stringify({ ok: false, reason: 'broken' }), stderr: '', code: 0 }) }),
    (e) => e.code === 'COORD_UNAVAILABLE',
  );
  await assert.rejects(
    () => readCoordStatus({ runCommand: async () => ({ stdout: JSON.stringify({ ok: false, reason: 'broken' }), stderr: '', code: 2 }) }),
    (e) => e.code === 'COORD_UNAVAILABLE' && /broken/.test(e.message),
  );
});

test('readCoordStatus: タイムアウトは COORD_UNAVAILABLE', async () => {
  const runCommand = () => new Promise(() => { /* never resolves */ });
  await assert.rejects(
    () => readCoordStatus({ runCommand, timeoutMs: 50 }),
    (e) => e.code === 'COORD_UNAVAILABLE' && /タイムアウト/.test(e.message),
  );
});

// ---- acquireSlot / releaseLease（注入 runner） ----

test('acquireSlot: 自分の予約を -ReservationId で渡し -Wait なしで acquire する', async () => {
  let seen = null;
  const runCommand = async ({ args }) => {
    seen = args;
    return { stdout: JSON.stringify({ ok: true, leaseId: 'lease-new', slot: 'slot-2', targetPath: 'C:\\fugu-verify\\slot-2', serverPort: 1124, rconPort: 25576, resources: ['verify-server'], expiresAt: iso(NOW + 600000), reservationId: 'res-mine' }), stderr: '', code: 0 };
  };
  const analysis = analyzeSlot(statusWith({ reservations: [reservation({ owner: 'me', reservationId: 'res-mine' })] }), 'slot-2', 'me', NOW);
  assert.equal(analysis.ownReservationId, 'res-mine');
  const got = await acquireSlot({ owner: 'me', slot: 'slot-2', purpose: 'server-console:fugu-reload', reservationId: analysis.ownReservationId, runCommand });
  assert.equal(got.leaseId, 'lease-new');
  assert.ok(seen.includes('acquire'));
  assert.ok(seen.includes('-ReservationId'));
  assert.equal(seen[seen.indexOf('-ReservationId') + 1], 'res-mine');
  assert.equal(seen[seen.indexOf('-Purpose') + 1], 'server-console:fugu-reload');
  assert.ok(!seen.includes('-Wait'));
  assert.ok(seen.includes('-Resources'));
  assert.equal(seen[seen.indexOf('-Resources') + 1], 'verify-server');
});

test('acquireSlot: 空きスロットでは予約なしで acquire できる', async () => {
  const runCommand = async () => ({ stdout: JSON.stringify({ ok: true, leaseId: 'lease-free', slot: 'slot-3', expiresAt: iso(NOW + 600000) }), stderr: '', code: 0 });
  const got = await acquireSlot({ owner: 'me', slot: 'slot-3', purpose: 'server-console:rcon-list', runCommand });
  assert.equal(got.slot, 'slot-3');
});

test('acquireSlot: 失敗（ok!==true / 非ゼロ）は SLOT_BUSY', async () => {
  await assert.rejects(
    () => acquireSlot({ owner: 'me', slot: 'slot-2', purpose: 'x', runCommand: async () => ({ stdout: JSON.stringify({ ok: false, reason: 'slot_busy' }), stderr: '', code: 2 }) }),
    (e) => e.code === 'SLOT_BUSY' && /slot_busy/.test(e.message),
  );
});

test('acquireSlot: タイムアウトは SLOT_BUSY', async () => {
  await assert.rejects(
    () => acquireSlot({ owner: 'me', slot: 'slot-2', purpose: 'x', timeoutMs: 50, runCommand: () => new Promise(() => {}) }),
    (e) => e.code === 'SLOT_BUSY',
  );
});

test('acquireSlot: 返却 slot 不一致は SLOT_BUSY かつ即 release を試行する', async () => {
  const calls = [];
  const runCommand = async ({ args }) => {
    calls.push(args.join(' '));
    if (args.includes('acquire')) {
      return { stdout: JSON.stringify({ ok: true, leaseId: 'lease-wrong', slot: 'slot-3', expiresAt: iso(NOW + 600000) }), stderr: '', code: 0 };
    }
    return { stdout: JSON.stringify({ ok: true, leaseId: 'lease-wrong', slot: 'slot-3', resources: [] }), stderr: '', code: 0 };
  };
  await assert.rejects(
    () => acquireSlot({ owner: 'me', slot: 'slot-2', purpose: 'x', runCommand }),
    (e) => e.code === 'SLOT_BUSY' && e.leaseId === 'lease-wrong',
  );
  assert.ok(calls.some((c) => c.includes('release') && c.includes('lease-wrong')));
});

test('releaseLease: 成功は ok:true、失敗は RELEASE_FAILED', async () => {
  const ok = await releaseLease({ leaseId: 'lease-new', runCommand: async () => ({ stdout: JSON.stringify({ ok: true, leaseId: 'lease-new', slot: 'slot-2', resources: ['verify-server'] }), stderr: '', code: 0 }) });
  assert.equal(ok.ok, true);
  await assert.rejects(
    () => releaseLease({ leaseId: 'lease-missing', runCommand: async () => ({ stdout: JSON.stringify({ ok: false, reason: 'lease_not_found' }), stderr: '', code: 2 }) }),
    (e) => e.code === 'RELEASE_FAILED',
  );
});

// ---- 実 fugu-coord.ps1 status -Json（任意・台帳変更なしの読み取りのみ）----
// 実行するには FUGU_COORD_REAL_STATUS_TEST=1 を付ける（status は reap で台帳書込みがあり得るため通常はスキップ）。
test('real: fugu-coord.ps1 status -Json スキーマ確認', { skip: !process.env.FUGU_COORD_REAL_STATUS_TEST }, async () => {
  const s = await readCoordStatus({ timeoutMs: 20000 });
  assert.equal(s.ok, true);
  assert.ok(s.slots && typeof s.slots === 'object');
  assert.ok('slot-2' in s.slots);
  assert.ok(Array.isArray(s.slots['slot-2'].reservations));
});
