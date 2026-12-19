// B-282 Phase 1: fugu-coord.ps1 連携（status -Json / acquire / release）
// 実スキーマ確認済み（fugu-coord.ps1 status 979-1055 行、acquire 1546-1577 行、release 1745-1750 行）:
//   status: { ok, coordDir, now, updatedAt, reaped, slots:{slot:{name,targetPath,dirExists,serverPort,
//             rconPort,priority,activeLease,nextReservation,reservations[]}}, singletons, leases[],
//             reservations[], queue, lanes, laneConflicts }
//   lease:  { leaseId, owner, ownerPid, ownerPidCreation, slot, resources[], targetPath, serverPort,
//             rconPort, purpose, reservationId, acquiredAt, expiresAt, lastHeartbeatAt }
//   reservation: { reservationId, owner, resource, slot, startAt, endAt, noShowGraceMinutes,
//                  priority, purpose, strictTime, createdAt }
//   acquire 成功: { ok:true, leaseId, slot, targetPath, serverPort, rconPort, resources[], expiresAt, reservationId }
//   release 成功: { ok:true, leaseId, slot, resources[] }
//   失敗: Fail-Coord が { ok:false, reason, suggestedRetrySeconds? } を -Json で出し exit 2
// 注意: status -Json は reap で台帳へ書き込むことがあるため、呼び出し頻度は呼び出し側キャッシュで制御する。
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';

function codedError(code, message, cause) {
  const e = new Error(message);
  e.code = code;
  if (cause !== undefined) e.cause = cause;
  return e;
}

export function defaultCoordScriptPath() {
  // lib/coord.mjs -> ../../scripts/fugu-coord.ps1 = distribution/scripts/fugu-coord.ps1
  // ※ 依頼文の '../../../scripts/...' は1つ多い（repo 直下 scripts になってしまう）。実パスは ../../ 。
  return fileURLToPath(new URL('../../scripts/fugu-coord.ps1', import.meta.url));
}

function normalizeRunResult(raw) {
  if (typeof raw === 'string') return { stdout: raw, stderr: '', code: 0 };
  if (raw && typeof raw === 'object') {
    const stdout = raw.stdout !== undefined ? String(raw.stdout ?? '') : (raw.output !== undefined ? String(raw.output ?? '') : '');
    const stderr = raw.stderr !== undefined ? String(raw.stderr ?? '') : '';
    const code = raw.code !== undefined ? Number(raw.code) : (raw.status !== undefined ? Number(raw.status) : (raw.exitCode !== undefined ? Number(raw.exitCode) : 0));
    return { stdout, stderr, code: Number.isFinite(code) ? code : 0 };
  }
  return { stdout: '', stderr: '', code: 0 };
}

function spawnCollect(file, args, { env, timeoutMs }) {
  return new Promise((resolve, reject) => {
    let child;
    try {
      child = spawn(file, args, { shell: false, windowsHide: true, env });
    } catch (e) {
      reject(e);
      return;
    }
    let stdout = '';
    let stderr = '';
    let timedOut = false;
    const timer = timeoutMs && timeoutMs > 0
      ? setTimeout(() => {
          timedOut = true;
          try { child.kill(); } catch { /* ignore */ }
        }, timeoutMs)
      : null;
    if (timer && typeof timer.unref === 'function') timer.unref();
    child.stdout?.on('data', (d) => { stdout += d.toString(); });
    child.stderr?.on('data', (d) => { stderr += d.toString(); });
    child.on('error', (err) => {
      if (timer) clearTimeout(timer);
      reject(err);
    });
    child.on('close', (code) => {
      if (timer) clearTimeout(timer);
      if (timedOut) {
        const e = new Error(`timeout after ${timeoutMs}ms`);
        e.timedOut = true;
        reject(e);
        return;
      }
      resolve({ stdout, stderr, code: code === null || code === undefined ? 0 : Number(code) });
    });
  });
}

async function withTimeout(promise, timeoutMs, makeError) {
  if (!timeoutMs || timeoutMs <= 0) return promise;
  let timer;
  const timeoutPromise = new Promise((_, reject) => {
    timer = setTimeout(() => reject(makeError()), timeoutMs);
    if (typeof timer.unref === 'function') timer.unref();
  });
  try {
    return await Promise.race([promise, timeoutPromise]);
  } finally {
    clearTimeout(timer);
  }
}

function extractJson(stdout) {
  const text = String(stdout ?? '').trim();
  if (!text) return null;
  try {
    return JSON.parse(text);
  } catch { /* fall through */ }
  const lines = text.split(/\r?\n/).map((s) => s.trim()).filter(Boolean);
  for (let i = lines.length - 1; i >= 0; i -= 1) {
    if (lines[i].startsWith('{')) {
      try { return JSON.parse(lines[i]); } catch { /* continue */ }
    }
  }
  return null;
}

function shortText(s, max = 300) {
  const t = String(s ?? '').trim().replace(/\s+/g, ' ');
  return t.length > max ? `${t.slice(0, max)}...` : t;
}

/**
 * coord コマンドを実行し JSON を返す内部ヘルパ。
 * runCommand 注入時は {file,args,timeoutMs,env} を受け取り {stdout,stderr,code}（または文字列）を返す想定。
 * spawnImpl 注入時は spawnImpl(file,args,{shell:false,env,timeoutMs}) を呼ぶ。
 */
async function invokeCoordJson(args, { env = process.env, timeoutMs = 10000, coordScriptPath, runCommand, spawnImpl, errorCode, label } = {}) {
  const script = coordScriptPath || defaultCoordScriptPath();
  const file = 'powershell.exe';
  const fullArgs = ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', script, ...args];
  const timeoutError = () => codedError(errorCode, `${label}がタイムアウトしました（${timeoutMs}ms）`);
  let raw;
  try {
    if (typeof runCommand === 'function') {
      raw = await withTimeout(
        Promise.resolve().then(() => runCommand({ file, args: fullArgs, timeoutMs, env })),
        timeoutMs,
        timeoutError,
      );
    } else if (typeof spawnImpl === 'function') {
      raw = await withTimeout(
        Promise.resolve().then(() => spawnImpl(file, fullArgs, { shell: false, windowsHide: true, env, timeoutMs })),
        timeoutMs,
        timeoutError,
      );
      // child_process 形式（EventEmitter）が返った場合は collect する
      if (raw && typeof raw === 'object' && typeof raw.on === 'function' && raw.stdout) {
        let out = '';
        let errText = '';
        raw.stdout?.on('data', (d) => { out += d.toString(); });
        raw.stderr?.on('data', (d) => { errText += d.toString(); });
        raw = await withTimeout(new Promise((resolve, reject) => {
          raw.on('error', reject);
          raw.on('close', (code) => resolve({ stdout: out, stderr: errText, code: code ?? 0 }));
        }), timeoutMs, timeoutError);
      }
    } else {
      raw = await spawnCollect(file, fullArgs, { env, timeoutMs });
    }
  } catch (e) {
    if (e && e.code === errorCode) throw e;
    if (e && e.timedOut) throw timeoutError();
    throw codedError(errorCode, `${label}に失敗しました: ${shortText(e?.message || e)}`, e);
  }
  const { stdout, stderr, code } = normalizeRunResult(raw);
  const parsed = extractJson(stdout);
  if (code !== 0) {
    const reason = parsed && parsed.reason ? String(parsed.reason) : shortText(stderr || stdout);
    throw codedError(errorCode, `${label}に失敗しました${reason ? `: ${reason}` : ''}`);
  }
  if (!parsed || typeof parsed !== 'object') {
    throw codedError(errorCode, `${label}の応答が JSON ではありません`);
  }
  if (parsed.ok !== true) {
    const reason = parsed.reason ? String(parsed.reason) : shortText(stderr);
    throw codedError(errorCode, `${label}に失敗しました${reason ? `: ${reason}` : ''}`);
  }
  return parsed;
}

/**
 * fugu-coord.ps1 status -Json を実行しパース済みオブジェクトを返す。
 * 非JSON / ok!==true / 非ゼロ終了 / タイムアウトは Error code='COORD_UNAVAILABLE'。
 */
export async function readCoordStatus({ env = process.env, timeoutMs = 10000, coordScriptPath, runCommand, spawnImpl } = {}) {
  return invokeCoordJson(['status', '-Json'], {
    env, timeoutMs, coordScriptPath, runCommand, spawnImpl,
    errorCode: 'COORD_UNAVAILABLE', label: 'coord status',
  });
}

/**
 * TTL キャッシュ。load 失敗時は COORD_UNAVAILABLE を throw する（呼び出し側は起動制御等に使う）。
 * peek() は同期参照用ユーティリティ（契約外の追加。listActions の表示用）。
 */
export function createCoordCache({ env = process.env, ttlMs = 30000, load = readCoordStatus, now = () => Date.now() } = {}) {
  let cached = null;
  let expiresAt = 0;
  let inFlight = null;
  async function get({ force = false } = {}) {
    if (!force && cached && now() < expiresAt) return cached;
    // 実行中取得を force でも共有する（同時に status を二重発火させない。実行中取得が最新）。
    if (inFlight) return inFlight;
    const p = (async () => {
      try {
        const v = await load({ env });
        cached = v;
        expiresAt = now() + ttlMs;
        return v;
      } catch (e) {
        if (e && e.code === 'COORD_UNAVAILABLE') throw e;
        throw codedError('COORD_UNAVAILABLE', `coord status の取得に失敗しました: ${shortText(e?.message || e)}`, e);
      } finally {
        if (inFlight === p) inFlight = null;
      }
    })();
    inFlight = p;
    return p;
  }
  return {
    get,
    invalidate() { cached = null; expiresAt = 0; },
    peek() { return cached; },
  };
}

function parseTimeMs(v) {
  if (v === null || v === undefined || v === '') return NaN;
  const t = typeof v === 'number' ? v : Date.parse(String(v));
  return Number.isFinite(t) ? t : NaN;
}

/**
 * スロットの占有状況を判定する。
 * - 他人（owner不一致）の有効リースがあれば busy
 * - 自分の有効リースがあれば ownLease
 * - 他人/無所有者の予約で startAt <= now+60000 && endAt > now があれば busy
 * - 自分の予約で同条件のものがあれば ownReservationId（最初の1件）
 */
export function analyzeSlot(coordStatus, slot, owner, nowMs = Date.now()) {
  const now = Number.isFinite(Number(nowMs)) ? Number(nowMs) : Date.now();
  const slotViews = (coordStatus && typeof coordStatus === 'object' && coordStatus.slots && typeof coordStatus.slots === 'object')
    ? coordStatus.slots : {};
  const view = slotViews[slot];
  if (!view || typeof view !== 'object') {
    return {
      busy: true,
      reason: `スロット ${slot} が coord 台帳に見つかりません`,
      ownLease: null,
      ownReservationId: null,
      activeLease: null,
      reservations: [],
    };
  }
  const reservations = Array.isArray(view.reservations) ? view.reservations.slice() : [];
  const rawLease = view.activeLease && typeof view.activeLease === 'object' ? view.activeLease : null;
  let activeLease = null;
  let ownLease = null;
  let busy = false;
  let reason = '空きです';
  if (rawLease) {
    const exp = parseTimeMs(rawLease.expiresAt);
    // expiresAt が不正/欠如 (NaN) のリースは有効扱いしない（期限切れ同等。権威は coord acquire 側）。
    const valid = !Number.isNaN(exp) && exp > now;
    if (valid) {
      activeLease = rawLease;
      const leaseOwner = rawLease.owner !== undefined && rawLease.owner !== null ? String(rawLease.owner) : '';
      if (owner && leaseOwner === String(owner)) {
        ownLease = rawLease;
        reason = '自分の有効リースがあります';
      } else {
        busy = true;
        reason = `スロット ${slot} は他人（${leaseOwner || 'owner不明'}）が使用中です`;
      }
    }
  }
  let ownReservationId = null;
  for (const r of reservations) {
    if (!r || typeof r !== 'object') continue;
    const start = parseTimeMs(r.startAt);
    const end = parseTimeMs(r.endAt);
    if (Number.isNaN(start) || Number.isNaN(end)) continue;
    if (!(start <= now + 60000 && end > now)) continue;
    const rOwner = r.owner !== undefined && r.owner !== null ? String(r.owner) : '';
    if (owner && rOwner === String(owner)) {
      if (!ownReservationId && r.reservationId) ownReservationId = String(r.reservationId);
    } else if (!busy) {
      busy = true;
      reason = `スロット ${slot} は他人（${rOwner || 'owner未設定'}）の予約が間もなく開始／開始済みです`;
    } else if (busy && !ownLease) {
      // 既に busy の場合は理由を維持する
    }
    // busy=true でも自分の予約IDは拾っておく（呼び出し側では busy 優先）
    if (!owner) {
      // owner 未指定時は他人の予約として扱う（上の else と同じ）
    }
  }
  if (!busy && !ownLease && !ownReservationId) reason = '空きです';
  if (!busy && ownReservationId && !ownLease) reason = '自分の予約が間もなく開始します';
  return { busy, reason, ownLease, ownReservationId, activeLease, reservations };
}

/**
 * fugu-coord.ps1 acquire（-Wait なし）を実行する。
 * 成功時 { ok:true, leaseId, slot, targetPath, expiresAt, ... }。
 * 失敗/タイムアウト/ok!==true/返却slot不一致は Error code='SLOT_BUSY'。
 * slot 不一致時は取得した lease を即 release 試行し、Error に leaseId を付ける。
 */
export async function acquireSlot({ owner, slot, purpose, reservationId = null, env = process.env, timeoutMs = 15000, coordScriptPath, runCommand, spawnImpl } = {}) {
  if (!owner || !String(owner).trim()) {
    throw codedError('SLOT_BUSY', 'coord acquire に owner が必要です');
  }
  if (!slot || !String(slot).trim()) {
    throw codedError('SLOT_BUSY', 'coord acquire に slot が必要です');
  }
  const args = [
    'acquire',
    '-Owner', String(owner),
    '-Slot', String(slot),
    '-Resources', 'verify-server',
    '-DurationMinutes', '10',
    '-TtlMinutes', '20',
    '-Purpose', purpose ? String(purpose) : 'server-console',
  ];
  if (reservationId) args.push('-ReservationId', String(reservationId));
  args.push('-Json');
  // invokeCoordJson は失敗時に SLOT_BUSY を付ける
  const parsed = await invokeCoordJson(args, {
    env, timeoutMs, coordScriptPath, runCommand, spawnImpl,
    errorCode: 'SLOT_BUSY', label: 'coord acquire',
  });
  if (!parsed.leaseId) {
    throw codedError('SLOT_BUSY', 'coord acquire の応答に leaseId がありません');
  }
  if (parsed.slot && String(parsed.slot) !== String(slot)) {
    const leaseId = String(parsed.leaseId);
    try {
      await releaseLease({ leaseId, env, timeoutMs, coordScriptPath, runCommand, spawnImpl });
    } catch { /* 即時解放に失敗しても SLOT_BUSY として伝える */ }
    const e = codedError('SLOT_BUSY', `coord acquire の返却 slot が一致しません（要求=${slot} 返却=${parsed.slot}）`);
    e.leaseId = leaseId;
    throw e;
  }
  return parsed;
}

/**
 * fugu-coord.ps1 release -LeaseId <id> -Json を実行する。
 * 成功で { ok:true, ... }。失敗は Error code='RELEASE_FAILED'（呼び出し側 finally で記録すること）。
 */
export async function releaseLease({ leaseId, env = process.env, timeoutMs = 15000, coordScriptPath, runCommand, spawnImpl } = {}) {
  if (!leaseId || !String(leaseId).trim()) {
    throw codedError('RELEASE_FAILED', 'coord release に leaseId が必要です');
  }
  return invokeCoordJson(['release', '-LeaseId', String(leaseId), '-Json'], {
    env, timeoutMs, coordScriptPath, runCommand, spawnImpl,
    errorCode: 'RELEASE_FAILED', label: 'coord release',
  });
}
