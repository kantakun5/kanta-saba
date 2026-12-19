// B-282 actions.mjs 単体テスト（RCON/coord/spawn は注入モック。実サーバー・実台帳は触らない）
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { createActionEngine } from '../lib/actions.mjs';
import { analyzeSlot, createCoordCache } from '../lib/coord.mjs';

const BASE_NOW = Date.parse('2026-12-19T10:00:00.000Z');
const iso = (ms) => new Date(ms).toISOString();
const SECRET = 'sekret123';

function fakeMasker() {
  const mask = (text) => String(text ?? '')
    .replaceAll(SECRET, '[MASKED_SECRET]')
    .replace(/(password[=:]\s*)\S+/gi, '$1[REDACTED]');
  const maskDeep = (v) => {
    if (typeof v === 'string') return mask(v);
    if (Array.isArray(v)) return v.map(maskDeep);
    if (v && typeof v === 'object') return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, maskDeep(x)]));
    return v;
  };
  return { mask, maskDeep };
}

function coordStatus(slot2 = {}) {
  return {
    ok: true,
    now: iso(BASE_NOW),
    slots: {
      'slot-2': {
        name: 'slot-2', targetPath: 'C:\\fugu-verify\\slot-2', dirExists: true,
        serverPort: 1124, rconPort: 25576, priority: 1,
        activeLease: null, nextReservation: null, reservations: [],
        ...slot2,
      },
    },
    leases: [], reservations: [], queue: [], lanes: {}, laneConflicts: [],
  };
}

function myLease() {
  return {
    leaseId: 'lease-mine', owner: 'me', slot: 'slot-2', resources: ['verify-server'],
    expiresAt: iso(BASE_NOW + 600000), acquiredAt: iso(BASE_NOW - 60000),
  };
}

function otherLease() {
  return { ...myLease(), leaseId: 'lease-other', owner: 'someone-else' };
}

function myReservation() {
  return {
    reservationId: 'res-mine', owner: 'me', resource: 'verify-server', slot: 'slot-2',
    startAt: iso(BASE_NOW + 10000), endAt: iso(BASE_NOW + 1800000),
  };
}

function makeTarget(t, { bat = true, batPortCount = 1, lock = true } = {}) {
  const dir = mkdtempSync(join(tmpdir(), 'fugu-actions-target-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  if (bat) {
    mkdirSync(join(dir, 'media-gateway'), { recursive: true });
    const ports = Array.from({ length: batPortCount }, (_, i) => `--port 81${65 + i}`).join(' ');
    writeFileSync(join(dir, 'media-gateway', 'start-gateway.bat'), `@echo off\r\njava -jar gw.jar ${ports}\r\n`, 'utf8');
  }
  if (lock) writeFileSync(join(dir, 'session.lock'), '', 'utf8');
  return dir;
}

function makeEngine(t, overrides = {}) {
  const dataDir = mkdtempSync(join(tmpdir(), 'fugu-actions-data-'));
  t.after(() => rmSync(dataDir, { recursive: true, force: true }));
  const targetPath = overrides.targetPath ?? makeTarget(t, overrides.targetOpts ?? {});
  let nowMs = BASE_NOW;
  const state = {
    commands: [],
    closed: 0,
    listening: true,
    stopSetsStopped: true,
    failConnect: false,
    failCommandFor: null,
    outputByCommand: {},
    acquireCalls: [],
    releaseCalls: [],
    spawnCalls: [],
    coord: overrides.coord ?? coordStatus(),
    loadThrows: false,
    startSucceeds: true,
    spawnImplOverride: null,
  };
  const rconFactory = () => ({
    async connect() {
      if (state.failConnect) throw new Error(`connect failed password=${SECRET}`);
    },
    async command(cmd) {
      state.commands.push(cmd);
      if (state.failCommandFor === cmd) throw new Error(`command failed password=${SECRET}`);
      if (cmd === 'stop' && state.stopSetsStopped) {
        state.listening = false;
        try { rmSync(join(targetPath, 'session.lock'), { force: true }); } catch { /* ignore */ }
      }
      return state.outputByCommand[cmd] ?? `応答:${cmd} password=${SECRET}`;
    },
    close() { state.closed += 1; },
  });
  const coordCache = overrides.coordCache ?? createCoordCache({
    load: async () => {
      if (state.loadThrows) {
        const e = new Error('coord unavailable');
        e.code = 'COORD_UNAVAILABLE';
        throw e;
      }
      return state.coord;
    },
  });
  const defaultSpawn = (file, args, opts) => {
    state.spawnCalls.push({ file, args, opts });
    if (state.startSucceeds) {
      state.listening = true;
      writeFileSync(join(targetPath, 'session.lock'), '', 'utf8');
    }
    return { stdout: `起動しました password=${SECRET}`, stderr: '', code: 0 };
  };
  const engine = createActionEngine({
    target: { slot: 'slot-2', path: targetPath },
    serverProps: overrides.serverProps ?? {
      'server-port': '1124', 'rcon.port': '25576', 'rcon.password': SECRET, 'enable-rcon': 'true',
    },
    masker: overrides.masker === 'none' ? undefined : fakeMasker(),
    coordOwner: overrides.coordOwner === undefined ? 'me' : overrides.coordOwner,
    coordCache,
    dataDir,
    now: () => nowMs,
    rconFactory: overrides.useDynamicRcon ? undefined : rconFactory,
    coordFns: {
      analyzeSlot,
      acquireSlot: async (args) => {
        state.acquireCalls.push(args);
        return { ok: true, leaseId: `lease-new-${state.acquireCalls.length}`, slot: args.slot, expiresAt: iso(BASE_NOW + 1200000) };
      },
      releaseLease: async (args) => {
        state.releaseCalls.push(args);
        return { ok: true, leaseId: args.leaseId, slot: 'slot-2', resources: ['verify-server'] };
      },
    },
    spawnImpl: overrides.spawnImpl ?? ((file, args, opts) => {
      if (state.spawnImplOverride) return state.spawnImplOverride(file, args, opts);
      return defaultSpawn(file, args, opts);
    }),
    waitPort: async () => state.listening,
    stopTimeoutMs: overrides.stopTimeoutMs ?? 2000,
    startTimeoutMs: overrides.startTimeoutMs ?? 2000,
    pollIntervalMs: 10,
  });
  return {
    engine, state, dataDir, targetPath,
    advanceNow(ms) { nowMs += ms; },
    setCoord(c) { state.coord = c; },
  };
}

function findAction(engine, id) {
  return engine.listActions().find((a) => a.id === id);
}

test('許可リスト: 8種のみで backup-create / maintenance-checkpoint は無い', (t) => {
  const { engine } = makeEngine(t);
  const ids = engine.listActions().map((a) => a.id);
  assert.deepEqual(ids, ['refresh-state', 'rcon-list', 'rcon-tps', 'plugins-list', 'fugu-status', 'fugu-reload', 'pack-reload', 'server-restart']);
  assert.ok(!ids.includes('backup-create'));
  assert.ok(!ids.includes('maintenance-checkpoint'));
  assert.equal(findAction(engine, 'refresh-state').available, true);
  assert.equal(findAction(engine, 'fugu-reload').requiresConfirm, true);
  assert.equal(findAction(engine, 'server-restart').danger, 'danger');
});

test('許可リスト外は ACTION_UNKNOWN（prepare/execute ともに deny 監査）', async (t) => {
  const { engine } = makeEngine(t);
  await assert.rejects(() => engine.prepare('backup-create'), (e) => e.code === 'ACTION_UNKNOWN');
  await assert.rejects(() => engine.execute('maintenance-checkpoint', 'x'), (e) => e.code === 'ACTION_UNKNOWN');
  const audit = engine.getAudit(10);
  assert.ok(audit.some((e) => e.phase === 'deny' && e.errorCode === 'ACTION_UNKNOWN'));
});

test('owner 未指定: 変更系は OWNER_REQUIRED／読み取り系は実行可', async (t) => {
  const { engine } = makeEngine(t, { coordOwner: null });
  assert.equal(findAction(engine, 'fugu-reload').available, false);
  assert.match(findAction(engine, 'fugu-reload').unavailableReason, /OWNER_REQUIRED/);
  await assert.rejects(() => engine.prepare('fugu-reload'), (e) => e.code === 'OWNER_REQUIRED');
  const r = await engine.execute('rcon-list');
  assert.equal(r.ok, true);
});

test('確認トークン: 不一致は拒否・成功後に再利用できない（1回限り）', async (t) => {
  const { engine, state } = makeEngine(t);
  const prep = await engine.prepare('fugu-reload');
  assert.equal(typeof prep.confirmToken, 'string');
  assert.ok(prep.confirmToken.length >= 20);
  assert.ok(Date.parse(prep.expiresAt) > BASE_NOW);
  await assert.rejects(() => engine.execute('fugu-reload', 'wrong-token'), (e) => e.code === 'CONFIRM_MISMATCH');
  const ok = await engine.execute('fugu-reload', prep.confirmToken);
  assert.equal(ok.ok, true);
  assert.ok(state.commands.includes('fugu reload'));
  await assert.rejects(() => engine.execute('fugu-reload', prep.confirmToken), (e) => e.code === 'CONFIRM_REQUIRED');
});

test('確認トークン: 期限切れ（60秒）は CONFIRM_EXPIRED', async (t) => {
  const { engine, advanceNow } = makeEngine(t);
  const prep = await engine.prepare('fugu-reload');
  advanceNow(61000);
  await assert.rejects(() => engine.execute('fugu-reload', prep.confirmToken), (e) => e.code === 'CONFIRM_EXPIRED');
});

test('確認不要アクションは prepare なしで execute でき、出力はマスク＋8000字上限', async (t) => {
  const { engine, state } = makeEngine(t);
  state.outputByCommand.list = `players password=${SECRET} ${'x'.repeat(9000)}`;
  const r = await engine.execute('rcon-list');
  assert.equal(r.ok, true);
  assert.ok(!r.output.includes(SECRET));
  assert.ok(r.output.includes('[MASKED_SECRET]') || r.output.includes('[REDACTED]'));
  assert.ok(r.output.length <= 8000);
});

test('RCON 無効・接続不可は RCON_UNAVAILABLE', async (t) => {
  const disabled = makeEngine(t, {
    serverProps: { 'server-port': '1124', 'rcon.port': '25576', 'rcon.password': SECRET, 'enable-rcon': 'false' },
  });
  assert.equal(findAction(disabled.engine, 'rcon-list').available, false);
  await assert.rejects(() => disabled.engine.execute('rcon-list'), (e) => e.code === 'RCON_UNAVAILABLE');

  const failing = makeEngine(t);
  failing.state.failConnect = true;
  await assert.rejects(() => failing.engine.execute('rcon-tps'), (e) => e.code === 'RCON_UNAVAILABLE');
});

test('変更系: 空きスロットでは acquire して finally release し、監査に残る', async (t) => {
  const { engine, state } = makeEngine(t);
  const prep = await engine.prepare('fugu-reload');
  const r = await engine.execute('fugu-reload', prep.confirmToken);
  assert.equal(r.ok, true);
  assert.equal(state.acquireCalls.length, 1);
  assert.equal(state.acquireCalls[0].owner, 'me');
  assert.equal(state.acquireCalls[0].slot, 'slot-2');
  assert.equal(state.acquireCalls[0].purpose, 'server-console:fugu-reload');
  assert.equal(state.acquireCalls[0].reservationId, null);
  assert.equal(state.releaseCalls.length, 1);
  assert.equal(state.releaseCalls[0].leaseId, 'lease-new-1');
  const execAudit = engine.getAudit(10).find((e) => e.phase === 'execute');
  assert.equal(execAudit.leaseId, 'lease-new-1');
  assert.equal(execAudit.leaseAcquired, true);
  assert.equal(execAudit.leaseReleased, true);
  assert.equal(execAudit.coordOwner, 'me');
});

test('変更系: 本体が失敗しても finally で release する', async (t) => {
  const { engine, state } = makeEngine(t);
  state.failCommandFor = 'fugu reload';
  const prep = await engine.prepare('fugu-reload');
  await assert.rejects(() => engine.execute('fugu-reload', prep.confirmToken), (e) => e.code === 'RCON_UNAVAILABLE');
  assert.equal(state.releaseCalls.length, 1);
  const audit = engine.getAudit(10).find((e) => e.phase === 'execute');
  assert.equal(audit.ok, false);
  assert.equal(audit.leaseReleased, true);
});

test('変更系: 自分の有効リースがあれば再利用し acquire/release しない', async (t) => {
  const { engine, state } = makeEngine(t, { coord: coordStatus({ activeLease: myLease() }) });
  const prep = await engine.prepare('fugu-reload');
  const r = await engine.execute('fugu-reload', prep.confirmToken);
  assert.equal(r.ok, true);
  assert.equal(state.acquireCalls.length, 0);
  assert.equal(state.releaseCalls.length, 0);
  const audit = engine.getAudit(10).find((e) => e.phase === 'execute');
  assert.equal(audit.leaseId, 'lease-mine');
  assert.equal(audit.leaseAcquired, false);
});

test('変更系: 自分の予約は reservationId として acquire に渡す', async (t) => {
  const res = myReservation();
  const { engine, state } = makeEngine(t, { coord: coordStatus({ reservations: [res], nextReservation: res }) });
  const prep = await engine.prepare('pack-reload');
  const r = await engine.execute('pack-reload', prep.confirmToken);
  assert.equal(r.ok, true);
  assert.equal(state.acquireCalls[0].reservationId, 'res-mine');
});

test('変更系: 他人のリースは prepare で SLOT_BUSY（acquire しない）', async (t) => {
  const { engine, state } = makeEngine(t, { coord: coordStatus({ activeLease: otherLease() }) });
  await assert.rejects(() => engine.prepare('fugu-reload'), (e) => e.code === 'SLOT_BUSY');
  assert.equal(state.acquireCalls.length, 0);
  assert.equal(findAction(engine, 'fugu-reload').available, false);
});

test('変更系: prepare 後に他人リースが入ったら execute は SLOT_BUSY', async (t) => {
  const ctx = makeEngine(t);
  const prep = await ctx.engine.prepare('fugu-reload');
  ctx.setCoord(coordStatus({ activeLease: otherLease() }));
  await assert.rejects(() => ctx.engine.execute('fugu-reload', prep.confirmToken), (e) => e.code === 'SLOT_BUSY');
  assert.equal(ctx.state.acquireCalls.length, 0);
});

test('変更系: coord 取得失敗は COORD_UNAVAILABLE', async (t) => {
  const { engine, state } = makeEngine(t);
  state.loadThrows = true;
  await assert.rejects(() => engine.prepare('fugu-reload'), (e) => e.code === 'COORD_UNAVAILABLE');
});

test('pack-reload: MAINTENANCE 中は unavailable（flag / lock state / desiredState）', async (t) => {
  const ctx = makeEngine(t);
  mkdirSync(join(ctx.targetPath, '.fugu-infra'), { recursive: true });
  writeFileSync(join(ctx.targetPath, '.fugu-infra', 'maintenance.flag'), '', 'utf8');
  assert.equal(findAction(ctx.engine, 'pack-reload').available, false);
  assert.match(findAction(ctx.engine, 'pack-reload').unavailableReason, /MAINTENANCE/);
  await assert.rejects(() => ctx.engine.prepare('pack-reload'), (e) => e.code === 'ACTION_UNAVAILABLE');
  rmSync(join(ctx.targetPath, '.fugu-infra', 'maintenance.flag'), { force: true });

  writeFileSync(join(ctx.targetPath, '.fugu-infra', 'maintenance.lock.json'), JSON.stringify({ state: 'IN_PROGRESS', runId: 'r1' }), 'utf8');
  assert.equal(findAction(ctx.engine, 'pack-reload').available, false);
  writeFileSync(join(ctx.targetPath, '.fugu-infra', 'maintenance.lock.json'), JSON.stringify({ state: 'CLEAR', runId: 'r1' }), 'utf8');
  assert.equal(findAction(ctx.engine, 'pack-reload').available, true);

  mkdirSync(join(ctx.targetPath, 'controller'), { recursive: true });
  writeFileSync(join(ctx.targetPath, 'controller', 'desired-state.json'), JSON.stringify({ desiredState: 'MAINTENANCE' }), 'utf8');
  assert.equal(findAction(ctx.engine, 'pack-reload').available, false);
});

test('refresh-state: 何もせず成功し RCON/coord を使わない', async (t) => {
  const { engine, state } = makeEngine(t);
  const prep = await engine.prepare('refresh-state');
  assert.ok(prep.confirmToken);
  const r = await engine.execute('refresh-state', prep.confirmToken);
  assert.equal(r.ok, true);
  assert.equal(state.commands.length, 0);
  assert.equal(state.acquireCalls.length, 0);
});

test('監査: prepare/execute/deny が記録され秘密が含まれない', async (t) => {
  const { engine, dataDir } = makeEngine(t);
  const prep = await engine.prepare('fugu-reload');
  await engine.execute('fugu-reload', prep.confirmToken);
  await assert.rejects(() => engine.execute('unknown-action'), (e) => e.code === 'ACTION_UNKNOWN');
  const phases = engine.getAudit(10).map((e) => e.phase);
  assert.ok(phases.includes('prepare'));
  assert.ok(phases.includes('execute'));
  assert.ok(phases.includes('deny'));
  const rawFiles = readdirSync(dataDir).filter((f) => f.startsWith('audit-'));
  const raw = rawFiles.map((f) => readFileSync(join(dataDir, f), 'utf8')).join('\n');
  assert.ok(!raw.includes(SECRET));
});

test('masker 未注入でも出力がマスクされる（B secrets-mask 動的ロード／fallback）', async (t) => {
  const { engine, state } = makeEngine(t, { masker: 'none' });
  state.outputByCommand.list = `players password=${SECRET}`;
  const r = await engine.execute('rcon-list');
  assert.equal(r.ok, true);
  assert.ok(!r.output.includes(SECRET));
});

test('rconFactory 未注入でも動的ロードで接続不可は RCON_UNAVAILABLE', async (t) => {
  const { engine } = makeEngine(t, {
    useDynamicRcon: true,
    serverProps: { 'server-port': '1124', 'rcon.port': '25999', 'rcon.password': 'dummy', 'enable-rcon': 'true' },
  });
  await assert.rejects(() => engine.execute('rcon-list'), (e) => e.code === 'RCON_UNAVAILABLE');
});

// ---- server-restart ----

test('server-restart: stop → start-all（引数配列・shell:false・絶対パス）→ 起動確認', async (t) => {
  const ctx = makeEngine(t);
  const prep = await ctx.engine.prepare('server-restart');
  const r = await ctx.engine.execute('server-restart', prep.confirmToken);
  assert.equal(r.ok, true);
  assert.ok(ctx.state.commands.includes('stop'));
  assert.equal(ctx.state.spawnCalls.length, 1);
  const call = ctx.state.spawnCalls[0];
  assert.equal(call.file, 'powershell.exe');
  assert.equal(call.opts.shell, false);
  assert.ok(call.args.some((a) => String(a).endsWith('start-all.ps1')));
  assert.ok(call.args.includes('-NoWait'));
  assert.ok(call.args.includes('-SkipGateway'));
  const targetArg = call.args[call.args.indexOf('-Target') + 1];
  assert.equal(targetArg, ctx.targetPath);
  assert.ok(!r.output.includes(SECRET));
  assert.equal(ctx.state.releaseCalls.length, 1);
});

test('server-restart: 他人のリースなら SLOT_BUSY で stop/spawn しない', async (t) => {
  const ctx = makeEngine(t, { coord: coordStatus({ activeLease: otherLease() }) });
  await assert.rejects(() => ctx.engine.prepare('server-restart'), (e) => e.code === 'SLOT_BUSY');
  assert.equal(ctx.state.commands.length, 0);
  assert.equal(ctx.state.spawnCalls.length, 0);
});

test('server-restart: 停止を確認できない場合は失敗し spawn せず kill しない', async (t) => {
  const ctx = makeEngine(t, { stopTimeoutMs: 150, startTimeoutMs: 150 });
  ctx.state.stopSetsStopped = false;
  const prep = await ctx.engine.prepare('server-restart');
  const r = await ctx.engine.execute('server-restart', prep.confirmToken);
  assert.equal(r.ok, false);
  assert.equal(r.errorCode, 'RESTART_STOP_TIMEOUT');
  assert.match(r.summaryJa, /強制終了していません/);
  assert.equal(ctx.state.spawnCalls.length, 0);
  assert.equal(ctx.state.releaseCalls.length, 1);
});

test('server-restart: 起動を確認できない場合は失敗し子プロセスを kill しない', async (t) => {
  const ctx = makeEngine(t, { stopTimeoutMs: 2000, startTimeoutMs: 200 });
  ctx.state.startSucceeds = false;
  let killCalls = 0;
  const child = new EventEmitter();
  child.stdout = new EventEmitter();
  child.stderr = new EventEmitter();
  child.pid = 424242;
  child.kill = () => { killCalls += 1; return true; };
  ctx.state.spawnImplOverride = (file, args, opts) => {
    ctx.state.spawnCalls.push({ file, args, opts });
    return child; // close しない
  };
  const prep = await ctx.engine.prepare('server-restart');
  const r = await ctx.engine.execute('server-restart', prep.confirmToken);
  assert.equal(r.ok, false);
  assert.equal(r.errorCode, 'RESTART_START_TIMEOUT');
  assert.equal(killCalls, 0);
  assert.equal(ctx.state.releaseCalls.length, 1);
});

test('server-restart: start-gateway.bat 欠如／--port 数異常で unavailable（PRECONDITION_MISSING）', async (t) => {
  const noBat = makeEngine(t, { targetOpts: { bat: false } });
  assert.equal(findAction(noBat.engine, 'server-restart').available, false);
  assert.match(findAction(noBat.engine, 'server-restart').unavailableReason, /PRECONDITION_MISSING/);
  await assert.rejects(() => noBat.engine.prepare('server-restart'), (e) => e.code === 'PRECONDITION_MISSING');

  const twoPorts = makeEngine(t, { targetOpts: { batPortCount: 2 } });
  assert.equal(findAction(twoPorts.engine, 'server-restart').available, false);
  assert.equal(existsSync(join(twoPorts.targetPath, 'media-gateway', 'start-gateway.bat')), true);
});
