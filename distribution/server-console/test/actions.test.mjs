// B-282 actions.mjs 単体テスト（RCON/coord/spawn は注入モック。実サーバー・実台帳は触らない）
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:net';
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

function slotCoordStatus(slot, { serverPort, rconPort }, slotOverrides = {}) {
  return {
    ok: true,
    now: iso(BASE_NOW),
    slots: {
      [slot]: {
        name: slot, targetPath: `C:\\fugu-verify\\${slot}`, dirExists: true,
        serverPort, rconPort, priority: 1,
        activeLease: null, nextReservation: null, reservations: [],
        ...slotOverrides,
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

const DEPLOYMENT_ID = 'a'.repeat(64);

function validDesiredState(state = 'ACTIVE') {
  return JSON.stringify({ deploymentId: DEPLOYMENT_ID, controlEpoch: 1, desiredState: state });
}

function makeTarget(t, { bat = true, batPortCount = 1, lock = true, levelName = 'world', desired = 'ACTIVE', batContent = null } = {}) {
  const dir = mkdtempSync(join(tmpdir(), 'fugu-actions-target-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  if (bat || batContent !== null) {
    mkdirSync(join(dir, 'media-gateway'), { recursive: true });
    const ports = Array.from({ length: batPortCount }, (_, i) => `--port 81${65 + i}`).join(' ');
    writeFileSync(join(dir, 'media-gateway', 'start-gateway.bat'), batContent ?? `@echo off\r\njava -jar gw.jar ${ports}\r\n`, 'utf8');
  }
  // 実仕様: <target>/<level-name>/session.lock（既定 world）
  if (lock) {
    mkdirSync(join(dir, levelName), { recursive: true });
    writeFileSync(join(dir, levelName, 'session.lock'), '', 'utf8');
  }
  // 稼働中の検証スロット相当: 有効な desired-state（ACTIVE）スナップショットがある。
  mkdirSync(join(dir, 'controller'), { recursive: true });
  writeFileSync(join(dir, 'controller', 'desired-state.json'), validDesiredState(desired), 'utf8');
  return dir;
}

function makeEngine(t, overrides = {}) {
  const dataDir = mkdtempSync(join(tmpdir(), 'fugu-actions-data-'));
  t.after(() => rmSync(dataDir, { recursive: true, force: true }));
  const targetPath = overrides.targetPath ?? makeTarget(t, overrides.targetOpts ?? {});
  const levelName = overrides.targetOpts?.levelName ?? overrides.serverProps?.['level-name'] ?? 'world';
  const sessionLockPath = join(targetPath, levelName, 'session.lock');
  let nowMs = BASE_NOW;
  const state = {
    commands: [],
    closed: 0,
    listening: true,
    lockHeld: true,
    lockCheckCalls: [],
    stopSetsStopped: true,
    failConnect: false,
    failCommandFor: null,
    outputByCommand: {},
    acquireCalls: [],
    releaseCalls: [],
    spawnCalls: [],
    coord: overrides.coord ?? coordStatus(),
    coordLoads: 0,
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
        // 実サーバー同様、stop 後も session.lock ファイル自体は stale として残る（保持だけ解放される）
        state.lockHeld = false;
      }
      return state.outputByCommand[cmd] ?? `応答:${cmd} password=${SECRET}`;
    },
    close() { state.closed += 1; },
  });
  const coordCache = overrides.coordCache ?? createCoordCache({
    load: async () => {
      state.coordLoads += 1;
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
      state.lockHeld = true;
      mkdirSync(join(targetPath, levelName), { recursive: true });
      writeFileSync(sessionLockPath, '', 'utf8');
    }
    return { stdout: `起動しました password=${SECRET}`, stderr: '', code: 0 };
  };
  const engine = createActionEngine({
    target: {
      slot: overrides.targetSlot ?? 'slot-2',
      path: targetPath,
      ...(overrides.targetFlags ?? {}),
    },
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
    // 既定は waitPort 注入経路。noWaitPort:true のときは injectedProbe なし経路（実TCPプローブ＋同期表示判定）を通す。
    waitPort: overrides.noWaitPort ? undefined : async () => state.listening,
    // 既定は排他判定モック（state.lockHeld）。実 PowerShell を呼ばない。個別テストは overrides.lockCheck で差し替え可。
    lockCheck: overrides.lockCheck ?? (async (lockPath) => { state.lockCheckCalls.push(lockPath); return state.lockHeld; }),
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

// 一度 LISTEN して閉じたポート（= 閉鎖中が確実なポート）を得る。injectedProbe なし経路の実TCPプローブ用。
async function getClosedPort() {
  const srv = createServer();
  await new Promise((resolve, reject) => {
    srv.once('error', reject);
    srv.listen(0, '127.0.0.1', resolve);
  });
  const port = srv.address().port;
  await new Promise((resolve) => srv.close(resolve));
  return port;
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
  const desiredPath = join(ctx.targetPath, 'controller', 'desired-state.json');
  // 既定フィクスチャは有効な ACTIVE スナップショット＋lock 欠如 → 利用可（lock 欠如時の許可は維持）
  assert.equal(findAction(ctx.engine, 'pack-reload').available, true);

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
  rmSync(join(ctx.targetPath, '.fugu-infra', 'maintenance.lock.json'), { force: true });
  assert.equal(findAction(ctx.engine, 'pack-reload').available, true);

  writeFileSync(desiredPath, validDesiredState('MAINTENANCE'), 'utf8');
  assert.equal(findAction(ctx.engine, 'pack-reload').available, false);
  assert.match(findAction(ctx.engine, 'pack-reload').unavailableReason, /desiredState=MAINTENANCE/);

  // P2: desired-state 欠如・破損も fail-closed（スナップショットなしではプラグイン側も非 ACTIVE）
  rmSync(desiredPath, { force: true });
  assert.equal(findAction(ctx.engine, 'pack-reload').available, false);
  assert.match(findAction(ctx.engine, 'pack-reload').unavailableReason, /desired-state\.json/);
  await assert.rejects(() => ctx.engine.prepare('pack-reload'), (e) => e.code === 'ACTION_UNAVAILABLE');

  writeFileSync(desiredPath, '{broken-json', 'utf8');
  assert.equal(findAction(ctx.engine, 'pack-reload').available, false);

  // deploymentId/controlEpoch を欠く ACTIVE 指定だけでもプラグインの load は失敗扱い → 不可
  writeFileSync(desiredPath, JSON.stringify({ desiredState: 'ACTIVE' }), 'utf8');
  assert.equal(findAction(ctx.engine, 'pack-reload').available, false);

  writeFileSync(desiredPath, validDesiredState('ACTIVE'), 'utf8');
  assert.equal(findAction(ctx.engine, 'pack-reload').available, true);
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

test('server-restart: 起動中判定はポート主＋lockCheck排他判定（stale lockファイルだけでは起動中にしない）', async (t) => {
  const ctx = makeEngine(t, {
    targetOpts: { levelName: 'myworld' },
    serverProps: { 'server-port': '1124', 'rcon.port': '25576', 'rcon.password': SECRET, 'enable-rcon': 'true', 'level-name': 'myworld' },
  });
  ctx.state.listening = false;
  ctx.state.lockHeld = false;
  // ポート閉鎖＋stale な <target>/myworld/session.lock ファイルあり（排他オープン可）→ 起動中でないので unavailable
  assert.equal(existsSync(join(ctx.targetPath, 'myworld', 'session.lock')), true);
  await assert.rejects(() => ctx.engine.prepare('server-restart'), (e) => e.code === 'ACTION_UNAVAILABLE');
  // ポート閉鎖でも lockCheck=true（保持中）なら起動中とみなす
  ctx.state.lockHeld = true;
  const prep = await ctx.engine.prepare('server-restart');
  assert.ok(prep.confirmToken);
  // lockCheck には実パス <target>/myworld/session.lock が渡される（ルート直下や world ではない）
  assert.ok(ctx.state.lockCheckCalls.length >= 2);
  for (const p of ctx.state.lockCheckCalls) {
    assert.equal(p, join(ctx.targetPath, 'myworld', 'session.lock'));
  }
  // ファイルが無くても（解放済み扱いなら）起動中ではない
  rmSync(join(ctx.targetPath, 'myworld', 'session.lock'), { force: true });
  ctx.state.lockHeld = false;
  await assert.rejects(() => ctx.engine.prepare('server-restart'), (e) => e.code === 'ACTION_UNAVAILABLE');
  // ルート直下の session.lock は実仕様ではないため採用しない
  writeFileSync(join(ctx.targetPath, 'session.lock'), '', 'utf8');
  await assert.rejects(() => ctx.engine.prepare('server-restart'), (e) => e.code === 'ACTION_UNAVAILABLE');
});

test('server-restart 表示（injectedProbe なし）: lock 存在＋Node open 成功＋lockCheck=true（Java保持相当）なら unavailable にせず prepare も許可', async (t) => {
  const closedPort = await getClosedPort();
  const ctx = makeEngine(t, {
    noWaitPort: true,
    serverProps: { 'server-port': String(closedPort), 'rcon.port': '25576', 'rcon.password': SECRET, 'enable-rcon': 'true' },
  });
  ctx.state.lockHeld = true;
  const lockPath = join(ctx.targetPath, 'world', 'session.lock');
  assert.equal(existsSync(lockPath), true);
  // 同期表示判定は openSync('r') 成功を null（不明）として扱うため、起動中を理由に unavailable にしない。
  // （Java RandomAccessFile+tryLock 中でも Node openSync は成功する実測への対応）
  const act = findAction(ctx.engine, 'server-restart');
  assert.equal(act.available, true);
  assert.ok(!act.unavailableReason || !/サーバーが起動していません/.test(act.unavailableReason));
  // 同条件で prepare/precheck は非同期 lockCheck=true により許可される（ポート閉鎖でも保持中とみなす）
  const prep = await ctx.engine.prepare('server-restart');
  assert.ok(prep.confirmToken);
  assert.ok(ctx.state.lockCheckCalls.includes(lockPath));
});

test('server-restart 表示（injectedProbe なし）: session.lock 未存在（ENOENT）は従来どおり未起動で unavailable', async (t) => {
  const ctx = makeEngine(t, {
    noWaitPort: true,
    targetOpts: { lock: false },
  });
  ctx.state.lockHeld = false;
  assert.equal(existsSync(join(ctx.targetPath, 'world', 'session.lock')), false);
  const act = findAction(ctx.engine, 'server-restart');
  assert.equal(act.available, false);
  assert.match(act.unavailableReason, /サーバーが起動していません/);
});

test('server-restart precheck（injectedProbe なし）: lockCheck=false（解放済み）＋ポート閉鎖なら未起動で拒否', async (t) => {
  const closedPort = await getClosedPort();
  const ctx = makeEngine(t, {
    noWaitPort: true,
    serverProps: { 'server-port': String(closedPort), 'rcon.port': '25576', 'rcon.password': SECRET, 'enable-rcon': 'true' },
  });
  ctx.state.lockHeld = false;
  // ファイルは残っていても（stale）排他判定が解放済みなら起動中にしない
  assert.equal(existsSync(join(ctx.targetPath, 'world', 'session.lock')), true);
  await assert.rejects(() => ctx.engine.prepare('server-restart'), (e) => e.code === 'ACTION_UNAVAILABLE');
});

test('server-restart: 停止中＋stale session.lock（lockCheck=false）でも停止待ちが成立する', async (t) => {
  const ctx = makeEngine(t);
  let lockExistedAtSpawn = false;
  ctx.state.spawnImplOverride = (file, args, opts) => {
    ctx.state.spawnCalls.push({ file, args, opts });
    lockExistedAtSpawn = existsSync(join(ctx.targetPath, 'world', 'session.lock'));
    ctx.state.listening = true;
    ctx.state.lockHeld = true;
    return { stdout: '起動しました', stderr: '', code: 0 };
  };
  const prep = await ctx.engine.prepare('server-restart');
  const r = await ctx.engine.execute('server-restart', prep.confirmToken);
  assert.equal(r.ok, true);
  // stop 後もファイルは残ったまま（stale）で停止待ちを通過し、spawn まで進んだこと
  assert.equal(lockExistedAtSpawn, true);
  assert.equal(ctx.state.spawnCalls.length, 1);
});

test('server-restart: lockCheck=null（不明）でもポート閉鎖時に停止待ちを完了扱いにする', async (t) => {
  const ctx = makeEngine(t, { lockCheck: async () => null });
  const prep = await ctx.engine.prepare('server-restart');
  const r = await ctx.engine.execute('server-restart', prep.confirmToken);
  assert.equal(r.ok, true);
  assert.equal(ctx.state.spawnCalls.length, 1);
});

test('server-restart: ポート閉鎖後も lockCheck=true（保持中）なら停止待ちタイムアウトで spawn しない', async (t) => {
  const ctx = makeEngine(t, { stopTimeoutMs: 200, startTimeoutMs: 200, lockCheck: async () => true });
  const prep = await ctx.engine.prepare('server-restart');
  const r = await ctx.engine.execute('server-restart', prep.confirmToken);
  assert.equal(r.ok, false);
  assert.equal(r.errorCode, 'RESTART_STOP_TIMEOUT');
  assert.equal(ctx.state.spawnCalls.length, 0);
  assert.equal(ctx.state.releaseCalls.length, 1);
});

test('server-restart: start-all が終了コード付きで早期終了したら早期に失敗し kill しない', async (t) => {
  const ctx = makeEngine(t, { stopTimeoutMs: 2000, startTimeoutMs: 8000 });
  let killCalls = 0;
  const child = new EventEmitter();
  child.stdout = new EventEmitter();
  child.stderr = new EventEmitter();
  child.pid = 424243;
  child.kill = () => { killCalls += 1; return true; };
  ctx.state.spawnImplOverride = (file, args, opts) => {
    ctx.state.spawnCalls.push({ file, args, opts });
    setTimeout(() => {
      child.stderr.emit('data', Buffer.from(`op.lock locked password=${SECRET}`));
      child.emit('close', 1);
    }, 30);
    return child;
  };
  const prep = await ctx.engine.prepare('server-restart');
  const started = Date.now();
  const r = await ctx.engine.execute('server-restart', prep.confirmToken);
  assert.equal(r.ok, false);
  assert.equal(r.errorCode, 'RESTART_START_EXITED');
  assert.match(r.summaryJa, /終了コード 1/);
  assert.ok(r.output.includes('op.lock locked'));
  assert.ok(!r.output.includes(SECRET));
  assert.ok(Date.now() - started < 4000, '120秒待たず早期に失敗する');
  assert.equal(killCalls, 0);
  assert.equal(ctx.state.releaseCalls.length, 1);
});

test('server-restart: start-all が終了コードなしで早期終了（code 0）しても早期に失敗する', async (t) => {
  const ctx = makeEngine(t, { stopTimeoutMs: 2000, startTimeoutMs: 8000 });
  ctx.state.startSucceeds = false;
  ctx.state.spawnImplOverride = (file, args, opts) => {
    ctx.state.spawnCalls.push({ file, args, opts });
    return { stdout: 'すぐ終わった', stderr: '', code: 0 };
  };
  const prep = await ctx.engine.prepare('server-restart');
  const started = Date.now();
  const r = await ctx.engine.execute('server-restart', prep.confirmToken);
  assert.equal(r.ok, false);
  assert.equal(r.errorCode, 'RESTART_START_EXITED');
  assert.match(r.summaryJa, /終了コード 0/);
  assert.ok(Date.now() - started < 4000, '120秒待たず早期に失敗する');
});

test('server-restart: start-all が code 0 で終了しても lock 保持中の起動継続ならポート解放まで待つ', async (t) => {
  const ctx = makeEngine(t, { stopTimeoutMs: 2000, startTimeoutMs: 8000 });
  const child = new EventEmitter();
  child.stdout = new EventEmitter();
  child.stderr = new EventEmitter();
  child.pid = 424244;
  child.kill = () => true;
  ctx.state.spawnImplOverride = (file, args, opts) => {
    ctx.state.spawnCalls.push({ file, args, opts });
    // -NoWait の分離起動を模す: スクリプトは即終了するが Paper は lock を保持し続ける（lockCheck=true）
    ctx.state.lockHeld = true;
    mkdirSync(join(ctx.targetPath, 'world'), { recursive: true });
    writeFileSync(join(ctx.targetPath, 'world', 'session.lock'), '', 'utf8');
    setTimeout(() => { ctx.state.listening = true; }, 300);
    setTimeout(() => { child.emit('close', 0); }, 30);
    return child;
  };
  const prep = await ctx.engine.prepare('server-restart');
  const r = await ctx.engine.execute('server-restart', prep.confirmToken);
  assert.equal(r.ok, true);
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

test('server-restart: bat --port の値検証（範囲・変数展開・不定変数は PRECONDITION_MISSING）', async (t) => {
  const mk = (batContent) => makeEngine(t, { targetOpts: { batContent } });

  const notNumber = mk('@echo off\r\njava -jar gw.jar --port abc\r\n');
  assert.equal(findAction(notNumber.engine, 'server-restart').available, false);
  assert.match(findAction(notNumber.engine, 'server-restart').unavailableReason, /PRECONDITION_MISSING/);

  const outOfRange = mk('@echo off\r\njava -jar gw.jar --port 70000\r\n');
  assert.equal(findAction(outOfRange.engine, 'server-restart').available, false);

  const undefinedVar = mk('@echo off\r\njava -jar gw.jar --port %GW_PORT%\r\n');
  assert.equal(findAction(undefinedVar.engine, 'server-restart').available, false);

  const noValue = mk('@echo off\r\njava -jar gw.jar --port\r\n');
  assert.equal(findAction(noValue.engine, 'server-restart').available, false);

  const viaVar = mk('@echo off\r\nset "GW_PORT=8165"\r\njava -jar gw.jar --port %GW_PORT%\r\n');
  assert.equal(findAction(viaVar.engine, 'server-restart').available, true);

  const equalsForm = mk('@echo off\r\njava -jar gw.jar --port=8166\r\n');
  assert.equal(findAction(equalsForm.engine, 'server-restart').available, true);

  const commented = mk('@echo off\r\nREM java -jar gw.jar --port abc\r\njava -jar gw.jar --port 8165\r\n');
  assert.equal(findAction(commented.engine, 'server-restart').available, true);
});

// ---- B-315: slot-1 / beta の server-restart 無効化と beta の coord 非接触 ----

test('B-315 slot-1: server-restart は ACTION_UNAVAILABLE で stop せず、fugu-reload は coord リース経由で実行できる', async (t) => {
  const ctx = makeEngine(t, {
    targetSlot: 'slot-1',
    targetFlags: { coordManaged: true, restartSupported: false },
    serverProps: {
      'server-port': '1123', 'rcon.port': '25575', 'rcon.password': SECRET, 'enable-rcon': 'true',
    },
    coord: slotCoordStatus('slot-1', { serverPort: 1123, rconPort: 25575 }),
  });

  const restart = findAction(ctx.engine, 'server-restart');
  assert.equal(restart.available, false);
  assert.match(restart.unavailableReason, /対応していません/);
  await assert.rejects(() => ctx.engine.prepare('server-restart'), (e) => e.code === 'ACTION_UNAVAILABLE');
  await assert.rejects(() => ctx.engine.execute('server-restart', 'dummy-token'), (e) => e.code === 'ACTION_UNAVAILABLE');
  assert.ok(!ctx.state.commands.includes('stop'), 'RCON stop が 1 回も呼ばれない');
  assert.equal(ctx.state.spawnCalls.length, 0);

  // fugu-reload は従来どおり coord リース（acquire/release）経由で実行できる
  const prep = await ctx.engine.prepare('fugu-reload');
  const r = await ctx.engine.execute('fugu-reload', prep.confirmToken);
  assert.equal(r.ok, true);
  assert.ok(ctx.state.commands.includes('fugu reload'));
  assert.equal(ctx.state.acquireCalls.length, 1);
  assert.equal(ctx.state.acquireCalls[0].slot, 'slot-1');
  assert.equal(ctx.state.releaseCalls.length, 1);
});

test('B-315 beta（owner 無し）: server-restart は ACTION_UNAVAILABLE、変更系 RCON は OWNER_REQUIRED', async (t) => {
  const ctx = makeEngine(t, {
    targetSlot: 'beta',
    targetFlags: { coordManaged: false, restartSupported: false },
    coordOwner: null,
    serverProps: {
      'server-port': '25565', 'rcon.port': '25578', 'rcon.password': SECRET, 'enable-rcon': 'true',
    },
    coord: slotCoordStatus('beta', { serverPort: 25565, rconPort: 25578 }),
  });

  const restart = findAction(ctx.engine, 'server-restart');
  assert.equal(restart.available, false);
  assert.match(restart.unavailableReason, /対応していません/);
  await assert.rejects(() => ctx.engine.prepare('server-restart'), (e) => e.code === 'ACTION_UNAVAILABLE');
  await assert.rejects(() => ctx.engine.execute('server-restart', 'dummy-token'), (e) => e.code === 'ACTION_UNAVAILABLE');
  assert.ok(!ctx.state.commands.includes('stop'), 'RCON stop が 1 回も呼ばれない');
  assert.equal(ctx.state.spawnCalls.length, 0);

  await assert.rejects(() => ctx.engine.prepare('fugu-reload'), (e) => e.code === 'OWNER_REQUIRED');
  await assert.rejects(() => ctx.engine.prepare('pack-reload'), (e) => e.code === 'OWNER_REQUIRED');
});

test('B-315 beta（--coord-owner user）: coord 台帳を一切呼ばず 2 段階確認で RCON 実行＆監査される', async (t) => {
  const ctx = makeEngine(t, {
    targetSlot: 'beta',
    targetFlags: { coordManaged: false, restartSupported: false },
    coordOwner: 'user',
    serverProps: {
      'server-port': '25565', 'rcon.port': '25578', 'rcon.password': SECRET, 'enable-rcon': 'true',
    },
    coord: slotCoordStatus('beta', { serverPort: 25565, rconPort: 25578 }),
  });

  // server-restart は owner があっても ACTION_UNAVAILABLE（stop 送信前拒否）
  assert.equal(findAction(ctx.engine, 'server-restart').available, false);
  await assert.rejects(() => ctx.engine.prepare('server-restart'), (e) => e.code === 'ACTION_UNAVAILABLE');
  assert.ok(!ctx.state.commands.includes('stop'));

  const loadsBefore = ctx.state.coordLoads;

  const prep = await ctx.engine.prepare('fugu-reload');
  const r = await ctx.engine.execute('fugu-reload', prep.confirmToken);
  assert.equal(r.ok, true);
  assert.ok(ctx.state.commands.includes('fugu reload'));
  assert.equal(ctx.state.acquireCalls.length, 0, 'beta では coord acquire しない');
  assert.equal(ctx.state.releaseCalls.length, 0, 'beta では coord release しない');
  assert.equal(ctx.state.coordLoads, loadsBefore, 'beta では coord 台帳を読まない');

  const audit = ctx.engine.getAudit(10).find((e) => e.phase === 'execute' && e.actionId === 'fugu-reload');
  assert.ok(audit, 'fugu-reload の execute 監査がある');
  assert.equal(audit.leaseId, null);
  assert.equal(audit.leaseAcquired, false);
  assert.equal(audit.coordOwner, 'user');

  const prep2 = await ctx.engine.prepare('pack-reload');
  const r2 = await ctx.engine.execute('pack-reload', prep2.confirmToken);
  assert.equal(r2.ok, true);
  assert.ok(ctx.state.commands.includes('fugu pack reload'));
  assert.equal(ctx.state.acquireCalls.length, 0);
  assert.equal(ctx.state.releaseCalls.length, 0);
  assert.equal(ctx.state.coordLoads, loadsBefore, 'pack-reload でも coord 台帳を読まない');
  const audit2 = ctx.engine.getAudit(10).find((e) => e.phase === 'execute' && e.actionId === 'pack-reload');
  assert.ok(audit2, 'pack-reload の execute 監査がある');
  assert.equal(audit2.leaseId, null);
  assert.equal(audit2.leaseAcquired, false);
});
