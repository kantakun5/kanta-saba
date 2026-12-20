// B-282 Phase 1: 許可リスト型アクション（確認トークン・所有リース制御・監査）
// 許可アクションは設計メモ §3.8 の8種のみ。backup-create / maintenance-checkpoint は作らない。
// 変更系3種（fugu-reload / pack-reload / server-restart）は --coord-owner 必須で、
// prepare で空き確認、execute 直前に acquire（自分の有効リースは再利用・自分の予約は ReservationId で消費）、
// finally で新規取得分のみ release する（§3.8.1）。
// server-restart は RCON stop → 停止待ち（最大60秒・killしない）→ start-all.ps1（引数配列・shell:false）
// → 起動待ち（最大120秒・killしない）（§3.8.2）。
// session.lock はファイル存在ではなく排他オープン判定（server-state.mjs の isSessionLockHeld / lockCheck 注入点）で保持中を判定する。
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { closeSync, existsSync, openSync, readFileSync } from 'node:fs';
import { connect as tcpConnect } from 'node:net';
import { join, resolve as pathResolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { appendAudit, readAudit } from './audit.mjs';
import { isSessionLockHeld, resolveSessionLockPath } from './server-state.mjs';
import { analyzeSlot as defaultAnalyzeSlot, acquireSlot as defaultAcquireSlot, releaseLease as defaultReleaseLease, createCoordCache, readCoordStatus } from './coord.mjs';

export const ACTION_DEFINITIONS = [
  { id: 'refresh-state', nameJa: '状態を再取得', descriptionJa: '表示用のサーバー状態を再取得します。サーバー自体は変更しません。', riskJa: '影響なし（読み取りのみ）', danger: 'info', requiresConfirm: false, kind: 'refresh' },
  { id: 'rcon-list', nameJa: 'プレイヤー一覧を取得', descriptionJa: 'RCON の list コマンドでオンラインプレイヤーを取得します。', riskJa: '読み取りのみ。サーバーは変更しません。', danger: 'info', requiresConfirm: false, kind: 'rcon-read', rconCommand: 'list' },
  { id: 'rcon-tps', nameJa: 'TPS を取得', descriptionJa: 'RCON の tps コマンドで TPS を取得します。', riskJa: '読み取りのみ。サーバーは変更しません。', danger: 'info', requiresConfirm: false, kind: 'rcon-read', rconCommand: 'tps' },
  { id: 'plugins-list', nameJa: 'プラグイン一覧を取得', descriptionJa: 'RCON の plugins コマンドでプラグイン一覧を取得します。', riskJa: '読み取りのみ。サーバーは変更しません。', danger: 'info', requiresConfirm: false, kind: 'rcon-read', rconCommand: 'plugins' },
  { id: 'fugu-status', nameJa: 'FuguCore 状態を取得', descriptionJa: 'RCON の fugu status コマンドで FuguCore の状態を取得します。', riskJa: '読み取りのみ。サーバーは変更しません。', danger: 'info', requiresConfirm: false, kind: 'rcon-read', rconCommand: 'fugu status' },
  { id: 'fugu-reload', nameJa: 'FuguCore 設定をリロード', descriptionJa: 'RCON の fugu reload コマンドで FuguCore の設定をリロードします。', riskJa: '設定の再読み込みにより一時的に処理が止まる場合があります。coord-owner のリースが必要です。', danger: 'warn', requiresConfirm: true, kind: 'rcon-change', rconCommand: 'fugu reload', change: true },
  { id: 'pack-reload', nameJa: 'リソースパックを再読込', descriptionJa: 'RCON の fugu pack reload コマンドでリソースパックを再読込します。', riskJa: 'プレイヤーへのパック再送が走ります。MAINTENANCE 中は実行できません。coord-owner のリースが必要です。', danger: 'warn', requiresConfirm: true, kind: 'rcon-change', rconCommand: 'fugu pack reload', change: true },
  { id: 'server-restart', nameJa: 'サーバーを再起動', descriptionJa: 'RCON stop でサーバーを停止し、start-all.ps1 で再起動します。', riskJa: 'プレイヤーは切断されます。再起動には数分かかる場合があります。失敗してもプロセスは強制終了しません。', danger: 'danger', requiresConfirm: true, kind: 'restart', change: true },
];

const DEFS_BY_ID = new Map(ACTION_DEFINITIONS.map((d) => [d.id, d]));
const SLOT_DEFAULT_PORTS = {
  'slot-1': { serverPort: 1123, rconPort: 25575 },
  'slot-2': { serverPort: 1124, rconPort: 25576 },
  'slot-3': { serverPort: 1125, rconPort: 25577 },
};
const RESTART_UNAVAILABLE_REASON = 'この対象環境ではコンソールからの自動再起動に対応していません（start.bat で手動再起動してください）';
const CONFIRM_TTL_MS = 60000;
const OUTPUT_MAX_CHARS = 8000;
// start-all 子プロセス終了後、ポートが直後に開くケース (-NoWait) の猶予。
const START_EXIT_GRACE_MS = 1000;

function actError(code, messageJa) {
  const e = new Error(messageJa);
  e.code = code;
  e.messageJa = messageJa;
  return e;
}

function isPlainObject(v) {
  return v !== null && typeof v === 'object';
}

function getNested(obj, dottedKey) {
  let cur = obj;
  for (const part of String(dottedKey).split('.')) {
    if (!isPlainObject(cur) || !(part in cur)) return undefined;
    cur = cur[part];
  }
  return cur;
}

/**
 * serverProps / target の形状ゆらぎに対応する値取得。
 * フラットキー（'rcon.port'）、ネスト（rcon.port）、キャメル、properties 包み を探す。
 */
function lookupValue(maps, keys) {
  for (const map of maps) {
    if (!isPlainObject(map)) continue;
    for (const key of keys) {
      if (key in map && map[key] !== undefined) return map[key];
      const nested = getNested(map, key);
      if (nested !== undefined) return nested;
    }
  }
  return undefined;
}

function toBool(v, fallback) {
  if (v === undefined || v === null || v === '') return fallback;
  if (typeof v === 'boolean') return v;
  if (typeof v === 'number') return v !== 0;
  const s = String(v).trim().toLowerCase();
  if (['true', '1', 'yes', 'on'].includes(s)) return true;
  if (['false', '0', 'no', 'off'].includes(s)) return false;
  return fallback;
}

function toPort(v) {
  const n = Number(v);
  return Number.isInteger(n) && n >= 1 && n <= 65535 ? n : undefined;
}

function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms));
}

// ---- fallback masker（B レーン secrets-mask.mjs が無い/注入されていない時の最小実装）----
function fallbackMaskText(text) {
  let out = String(text ?? '');
  out = out.replace(/-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----/g, '[REDACTED_KEY]');
  out = out.replace(/https:\/\/(?:[a-z]+\.)?discord(?:app)?\.com\/api\/webhooks\/\S+/gi, '[REDACTED_WEBHOOK]');
  out = out.replace(/Authorization:\s*Bearer\s+\S+/gi, 'Authorization: Bearer [REDACTED]');
  out = out.replace(/\bBearer\s+\S+/gi, 'Bearer [REDACTED]');
  out = out.replace(/\bsk-[A-Za-z0-9_-]{16,}/g, '[REDACTED_KEY]');
  out = out.replace(/((?:password|passwd|rcon\.password|secret|token|api[_-]?key)\s*[=:]\s*)\S+/gi, '$1[REDACTED]');
  return out;
}

function fallbackMaskDeep(value) {
  if (typeof value === 'string') return fallbackMaskText(value);
  if (Array.isArray(value)) return value.map(fallbackMaskDeep);
  if (isPlainObject(value)) {
    const out = {};
    for (const [k, v] of Object.entries(value)) out[k] = fallbackMaskDeep(v);
    return out;
  }
  return value;
}

function defaultProbeListening(port) {
  return new Promise((resolve) => {
    const socket = tcpConnect({ host: '127.0.0.1', port });
    let done = false;
    const finish = (v) => {
      if (done) return;
      done = true;
      try { socket.destroy(); } catch { /* ignore */ }
      resolve(v);
    };
    socket.setTimeout(400);
    socket.once('connect', () => finish(true));
    socket.once('timeout', () => finish(false));
    socket.once('error', () => finish(false));
  });
}

/**
 * アクションエンジン。
 * rconFactory / coordFns / spawnImpl / waitPort はテスト用注入点（未注入時は ./rcon.mjs・./coord.mjs・実 spawn・実TCP）。
 * waitPort 注入時は waitPort(port, sliceMs) -> Promise<boolean: LISTEN中か> のスライス型、
 * または waitPort(port) -> Promise<boolean> の単発プローブ型のどちらでもよい。
 * portCheck も同義の別名として受け付ける。
 */
export function createActionEngine({
  target = null,
  serverProps = null,
  masker = null,
  coordOwner = null,
  coordCache = null,
  dataDir = null,
  env = process.env,
  now = () => Date.now(),
  rconFactory = null,
  coordFns = null,
  spawnImpl = null,
  waitPort = null,
  portCheck = null,
  lockCheck = null,
  coordScriptPath = undefined,
  startAllScriptPath = undefined,
  stopTimeoutMs = 60000,
  startTimeoutMs = 120000,
  pollIntervalMs = 500,
} = {}) {
  const targetObj = isPlainObject(target) ? target : {};
  const slot = targetObj.slot ?? targetObj.name ?? (typeof target === 'string' ? null : null);
  const targetPathRaw = (typeof target === 'string' && target) ? target
    : (targetObj.path ?? targetObj.targetPath ?? targetObj.dir ?? targetObj.root ?? null);
  const targetPath = targetPathRaw ? String(targetPathRaw) : null;
  const isCoordManaged = targetObj.coordManaged !== false && slot !== 'beta';
  const isRestartSupported = targetObj.restartSupported !== false && slot !== 'slot-1' && slot !== 'beta';
  const injectedProbe = typeof waitPort === 'function' ? waitPort : (typeof portCheck === 'function' ? portCheck : null);
  const effectiveLockCheck = typeof lockCheck === 'function' ? lockCheck : isSessionLockHeld;
  const analyzeFn = coordFns?.analyzeSlot ?? defaultAnalyzeSlot;
  const acquireFn = coordFns?.acquireSlot ?? defaultAcquireSlot;
  const releaseFn = coordFns?.releaseLease ?? defaultReleaseLease;

  let effectiveCoordCache = coordCache;
  if (!effectiveCoordCache) {
    const loadFn = coordFns?.loadStatus ?? coordFns?.readCoordStatus ?? coordFns?.getStatus ?? null;
    if (loadFn) {
      // 注入 load は () または ({env}) のどちらでも呼べるよう両対応で包む
      effectiveCoordCache = createCoordCache({ env, load: async (arg) => loadFn(arg) });
    } else {
      effectiveCoordCache = createCoordCache({
        env,
        ...(coordScriptPath ? { load: (arg) => readCoordStatus({ ...arg, coordScriptPath }) } : {}),
      });
    }
  }

  const pendingTokens = new Map(); // actionId -> { token, expiresAtMs }
  let maskerPromise = null;
  let resolvedMasker = masker;

  async function ensureMasker() {
    if (resolvedMasker) return resolvedMasker;
    if (!maskerPromise) {
      maskerPromise = (async () => {
        try {
          const mod = await import('./secrets-mask.mjs');
          if (typeof mod.createMasker === 'function') {
            const literals = [];
            const pw = resolveRconProps().password;
            if (pw) literals.push(pw);
            resolvedMasker = mod.createMasker({ literalSecrets: literals });
            return resolvedMasker;
          }
        } catch { /* B レーン未完成時は fallback */ }
        resolvedMasker = { mask: fallbackMaskText, maskDeep: fallbackMaskDeep };
        return resolvedMasker;
      })();
    }
    return maskerPromise;
  }

  function maskTextSync(text) {
    return resolvedMasker && typeof resolvedMasker.mask === 'function' ? resolvedMasker.mask(String(text ?? '')) : fallbackMaskText(String(text ?? ''));
  }
  function maskDeepSync(value) {
    return resolvedMasker && typeof resolvedMasker.maskDeep === 'function' ? resolvedMasker.maskDeep(value) : fallbackMaskDeep(value);
  }
  async function maskText(text) {
    const m = await ensureMasker();
    return typeof m.mask === 'function' ? m.mask(String(text ?? '')) : fallbackMaskText(String(text ?? ''));
  }
  async function maskDeep(value) {
    const m = await ensureMasker();
    return typeof m.maskDeep === 'function' ? m.maskDeep(value) : fallbackMaskDeep(value);
  }

  function propMaps() {
    const maps = [];
    if (isPlainObject(serverProps)) {
      maps.push(serverProps);
      if (isPlainObject(serverProps.properties)) maps.push(serverProps.properties);
      if (isPlainObject(serverProps.serverProperties)) maps.push(serverProps.serverProperties);
      if (isPlainObject(serverProps.props)) maps.push(serverProps.props);
    }
    if (isPlainObject(targetObj)) {
      maps.push(targetObj);
      if (isPlainObject(targetObj.serverProperties)) maps.push(targetObj.serverProperties);
      if (isPlainObject(targetObj.properties)) maps.push(targetObj.properties);
    }
    return maps;
  }

  function resolveRconProps() {
    const maps = propMaps();
    const passwordRaw = lookupValue(maps, ['rcon.password', 'rconPassword', 'password']);
    const portNum = toPort(lookupValue(maps, ['rcon.port', 'rconPort'])) ?? (slot && SLOT_DEFAULT_PORTS[slot] ? SLOT_DEFAULT_PORTS[slot].rconPort : undefined);
    const enableRaw = lookupValue(maps, ['enable-rcon', 'enableRcon', 'rcon.enabled', 'rconEnabled']);
    const enabled = toBool(enableRaw, undefined);
    void enabled;
    return {
      password: passwordRaw !== undefined && passwordRaw !== null && String(passwordRaw) !== '' ? String(passwordRaw) : undefined,
      port: portNum,
      enabledExplicit: enableRaw === undefined ? undefined : toBool(enableRaw, undefined),
    };
  }

  function resolveServerPort(coordSlotView = null) {
    const fromProps = toPort(lookupValue(propMaps(), ['server-port', 'serverPort']));
    if (fromProps) return fromProps;
    if (coordSlotView && toPort(coordSlotView.serverPort)) return toPort(coordSlotView.serverPort);
    if (slot && SLOT_DEFAULT_PORTS[slot]) return SLOT_DEFAULT_PORTS[slot].serverPort;
    return undefined;
  }

  function rconPropsReason() {
    const p = resolveRconProps();
    if (p.enabledExplicit === false) return 'RCON が無効です（enable-rcon=false）';
    if (!p.password || !p.port) return 'RCON 接続情報（rcon.password / rcon.port）が不足しています';
    return null;
  }

  // 実仕様は <target>/<level-name>/session.lock（start-all.ps1 Test-ServerWorldLocked と同解決）。
  // パス解決と level-name の安全化は server-state.mjs の resolveSessionLockPath を共用する。
  function sessionLockPath() {
    if (!targetPath) return null;
    const rawLevel = lookupValue(propMaps(), ['level-name', 'levelName']);
    return resolveSessionLockPath(targetPath, rawLevel !== undefined ? { 'level-name': rawLevel } : {});
  }

  // 排他オープン判定（lockCheck 注入可・既定 isSessionLockHeld の PowerShell 判定）。
  // 戻り値: true=保持中 / false=解放済み・無し / null=不明（タイムアウト等）。
  async function checkLockHeld() {
    const lockPath = sessionLockPath();
    if (!lockPath) return null;
    try {
      const v = await effectiveLockCheck(lockPath);
      if (v === true || v === false) return v;
      if (v === null || v === undefined) return null;
      return Boolean(v);
    } catch {
      return null;
    }
  }

  // listActions は同期APIのため、表示判定だけ同期オープン試行で代用する（最終判定は precheck の checkLockHeld）。
  // Java RandomAccessFile+tryLock()（Paper の session.lock）中でも Node openSync('r') は成功するため、
  // open 成功では保持/解放を区別できない → null（不明）。ENOENT のみ false（未起動の表示根拠）、
  // EBUSY/EACCES/EPERM/EAGAIN は true（保持中表示）、その他失敗は null。
  function sessionLockHeldSyncForDisplay() {
    const lockPath = sessionLockPath();
    if (!lockPath) return null;
    let fd;
    try {
      fd = openSync(lockPath, 'r');
    } catch (e) {
      const code = e && e.code;
      if (code === 'ENOENT') return false;
      if (code === 'EBUSY' || code === 'EACCES' || code === 'EPERM' || code === 'EAGAIN') return true;
      return null;
    }
    try { closeSync(fd); } catch { /* ignore */ }
    return null;
  }

  function batPreconditionReason() {
    if (!targetPath) return '対象パスが不明です（PRECONDITION_MISSING）';
    const batPath = join(targetPath, 'media-gateway', 'start-gateway.bat');
    let text;
    try {
      if (!existsSync(batPath)) return 'media-gateway/start-gateway.bat が無いため再起動できません（PRECONDITION_MISSING）';
      text = readFileSync(batPath, 'utf8');
    } catch {
      return 'media-gateway/start-gateway.bat を読めません（PRECONDITION_MISSING）';
    }
    // start-all.ps1:74-84 / infra-common の bat 解決に合わせ、コメント行除去→
    // set 変数展開（%VAR%、最大4巡）→ --port 値がちょうど1個で 1..65535 の数値であることまで検証する。
    // 変数が未定義のまま残る等で曖昧な場合は使えない扱いにする。
    const cleanText = text.split(/\r?\n/).filter((l) => !/^\s*@?(REM\b|::)/i.test(l)).join('\n');
    const varMap = new Map();
    for (const m of cleanText.matchAll(/^[ \t]*set[ \t]+"?([A-Za-z0-9_]+)=([^"\r\n]*)"?/gim)) {
      varMap.set(m[1].toUpperCase(), m[2].trim());
    }
    let expanded = cleanText;
    for (let round = 0; round < 4; round += 1) {
      const next = expanded.replace(/%([A-Za-z0-9_]+)%/g, (whole, name) => {
        const key = String(name).toUpperCase();
        return varMap.has(key) ? varMap.get(key) : whole;
      });
      if (next === expanded) { expanded = next; break; }
      expanded = next;
    }
    const values = [];
    for (const m of expanded.matchAll(/--port(?![A-Za-z0-9-])(?:=([^\s"]+)|\s+"([^"]*)"|\s+([^\s"]+))?/g)) {
      let v = '';
      if (m[1] !== undefined) v = m[1];
      else if (m[2] !== undefined) v = m[2];
      else if (m[3] !== undefined) v = m[3].startsWith('-') ? '' : m[3];
      values.push(v);
    }
    if (values.length !== 1) {
      return `media-gateway/start-gateway.bat の --port が1つではありません（${values.length}個）（PRECONDITION_MISSING）`;
    }
    const portNum = /^[0-9]+$/.test(values[0]) ? Number(values[0]) : NaN;
    if (!Number.isInteger(portNum) || portNum < 1 || portNum > 65535) {
      return 'media-gateway/start-gateway.bat の --port 値が不正です（1..65535 の数値が必要です）（PRECONDITION_MISSING）';
    }
    return null;
  }

  // pack-reload の MAINTENANCE 判定:
  // infra-common.ps1 の .fugu-infra/maintenance.flag（Assert-FuguMaintenanceFlagAbsent）、
  // maintenance.lock.json の state（Get-FuguMaintenanceLockState、!= CLEAR で保守中）、
  // controller/desired-state.json の desiredState（!= ACTIVE で MAINTENANCE。FuguCorePlugin は
  // MAINTENANCE 時 pack を許可しない）をファイル存在/読取で簡潔に判定する。
  // desired-state は FuguCorePlugin/DesiredStateSnapshot.load の扱いに合わせ fail-closed:
  // スナップショット欠如・破損（deploymentId 空/controlEpoch<1/desiredState 不正）は
  // 非 ACTIVE（MAINTENANCE）として pack-reload 不可にする。lock ファイル欠如時の許可は維持。
  function parseJsonFileStripBom(filePath) {
    const raw = readFileSync(filePath, 'utf8');
    return JSON.parse(raw.charCodeAt(0) === 0xfeff ? raw.slice(1) : raw);
  }

  function maintenanceReason() {
    if (!targetPath) return null;
    try {
      if (existsSync(join(targetPath, '.fugu-infra', 'maintenance.flag'))) {
        return 'MAINTENANCE 中です（.fugu-infra/maintenance.flag があります）';
      }
    } catch { /* ignore */ }
    try {
      const lockPath = join(targetPath, '.fugu-infra', 'maintenance.lock.json');
      if (existsSync(lockPath)) {
        try {
          const obj = parseJsonFileStripBom(lockPath);
          const st = obj && obj.state !== undefined ? String(obj.state) : '';
          if (st && st !== 'CLEAR') return `MAINTENANCE 中です（maintenance.lock state=${st}）`;
        } catch {
          return 'MAINTENANCE 中です（maintenance.lock.json を確認できません）';
        }
      }
    } catch { /* ignore */ }
    const desiredPath = join(targetPath, 'controller', 'desired-state.json');
    let desiredExists = false;
    try { desiredExists = existsSync(desiredPath); } catch { desiredExists = false; }
    if (!desiredExists) {
      return 'MAINTENANCE 中です（controller/desired-state.json がありません）';
    }
    try {
      const obj = parseJsonFileStripBom(desiredPath);
      if (!obj || typeof obj !== 'object' || Array.isArray(obj)) {
        return 'MAINTENANCE 中です（controller/desired-state.json を確認できません）';
      }
      const deploymentId = obj.deploymentId !== undefined && obj.deploymentId !== null ? String(obj.deploymentId) : '';
      const epochRaw = typeof obj.controlEpoch === 'number' ? obj.controlEpoch : Number(obj.controlEpoch);
      const st = obj.desiredState !== undefined && obj.desiredState !== null ? String(obj.desiredState) : '';
      if (!deploymentId.trim() || !Number.isFinite(epochRaw) || epochRaw < 1 || (st !== 'ACTIVE' && st !== 'MAINTENANCE')) {
        return 'MAINTENANCE 中です（controller/desired-state.json を確認できません）';
      }
      if (st !== 'ACTIVE') return `MAINTENANCE 中です（desiredState=${st}）`;
    } catch {
      return 'MAINTENANCE 中です（controller/desired-state.json を確認できません）';
    }
    return null;
  }

  async function probeListening(port) {
    if (!port) return false;
    if (injectedProbe) {
      try {
        return !!(await injectedProbe(port, 500));
      } catch {
        return false;
      }
    }
    return defaultProbeListening(port);
  }

  async function pollUntil(conditionFn, timeoutMs) {
    // 待機の締切は注入 now ではなく実時計で測る（now を固定するテストでも無限ループにしない）
    const deadline = Date.now() + timeoutMs;
    let first = true;
    while (first || Date.now() < deadline) {
      first = false;
      let ok = false;
      try { ok = !!(await conditionFn()); } catch { ok = false; }
      if (ok) return true;
      if (Date.now() >= deadline) break;
      await sleep(Math.min(pollIntervalMs, Math.max(1, deadline - Date.now())));
    }
    return false;
  }

  function syncUnavailableReason(def) {
    if (def.kind === 'refresh') return null;
    if (def.id === 'server-restart' && !isRestartSupported) return RESTART_UNAVAILABLE_REASON;
    if (def.change && !coordOwner) return '変更系アクションには coord-owner が必要です（OWNER_REQUIRED）';
    const rconReason = rconPropsReason();
    if (rconReason) return rconReason;
    if (def.id === 'pack-reload') {
      const m = maintenanceReason();
      if (m) return m;
    }
    if (def.id === 'server-restart') {
      const batReason = batPreconditionReason();
      if (batReason) return batReason;
      // 同期判定は ENOENT（=== false）のときだけ未起動表示。null（open 成功・不明）は表示上 available のままとし、
      // 最終判定は precheck の非同期 checkLockHeld()＋ポート LISTEN で行う。
      if (!injectedProbe && sessionLockHeldSyncForDisplay() === false) return 'サーバーが起動していません（session.lock が解放済みです）';
    }
    if (def.change && isCoordManaged && effectiveCoordCache && typeof effectiveCoordCache.peek === 'function') {
      try {
        const cached = effectiveCoordCache.peek();
        if (cached) {
          const a = analyzeFn(cached, slot, coordOwner, now());
          if (a && a.busy) return a.reason || 'スロットが使用中です（SLOT_BUSY）';
        }
      } catch { /* 表示用なので無視 */ }
    }
    return null;
  }

  async function precheck(def) {
    if (def.kind === 'refresh') return;
    if (def.id === 'server-restart' && !isRestartSupported) {
      throw actError('ACTION_UNAVAILABLE', RESTART_UNAVAILABLE_REASON);
    }
    if (def.change && !coordOwner) {
      throw actError('OWNER_REQUIRED', '変更系アクションには coord-owner が必要です');
    }
    const rconReason = rconPropsReason();
    if (rconReason) {
      throw actError('RCON_UNAVAILABLE', rconReason);
    }
    if (def.id === 'pack-reload') {
      const m = maintenanceReason();
      if (m) throw actError('ACTION_UNAVAILABLE', m);
    }
    if (def.id === 'server-restart') {
      const batReason = batPreconditionReason();
      if (batReason) throw actError('PRECONDITION_MISSING', batReason);
      const port = resolveServerPort(null);
      if (!port) throw actError('PRECONDITION_MISSING', 'サーバーポートが不明です（PRECONDITION_MISSING）');
      const listening = await probeListening(port);
      // 起動中判定: ポート LISTEN を主とし、排他オープン保持中（lockCheck=true）も起動中とみなす。
      // stale な session.lock ファイルの存在だけでは起動中にしない。
      if (!listening && (await checkLockHeld()) !== true) {
        throw actError('ACTION_UNAVAILABLE', 'サーバーが起動していません');
      }
    }
  }

  async function writeAudit(entry) {
    if (!dataDir) return;
    try {
      const maskedParams = await maskDeep(entry.params ?? {});
      const maskedSummary = await maskText(entry.summaryJa ?? '');
      appendAudit(dataDir, {
        at: new Date(now()).toISOString(),
        actor: 'local-console',
        coordOwner: coordOwner ?? null,
        actionId: entry.actionId,
        phase: entry.phase,
        params: maskedParams,
        leaseId: entry.leaseId ?? null,
        leaseAcquired: !!entry.leaseAcquired,
        leaseReleased: !!entry.leaseReleased,
        ok: !!entry.ok,
        durationMs: entry.durationMs ?? 0,
        summaryJa: maskedSummary,
        ...(entry.errorCode ? { errorCode: entry.errorCode } : {}),
      });
    } catch { /* 監査書き込み失敗で操作自体は失敗扱いにしない */ }
  }

  function normalizeCodedError(err, fallbackCode, fallbackMessage) {
    if (err && typeof err.code === 'string' && err.code) {
      const e = actError(err.code, err.messageJa || err.message || fallbackMessage);
      return e;
    }
    return actError(fallbackCode, fallbackMessage || err?.message || fallbackCode);
  }

  async function getCoordStatusForce() {
    try {
      return await effectiveCoordCache.get({ force: true });
    } catch (e) {
      if (e && e.code === 'COORD_UNAVAILABLE') throw actError('COORD_UNAVAILABLE', e.messageJa || e.message || 'coord 台帳を取得できません');
      throw actError('COORD_UNAVAILABLE', `coord 台帳を取得できません: ${e?.message || e}`);
    }
  }

  async function checkCoordNotBusy(def) {
    const status = await getCoordStatusForce();
    const analysis = analyzeFn(status, slot, coordOwner, now());
    if (analysis && analysis.busy) {
      throw actError('SLOT_BUSY', analysis.reason || 'スロットが使用中です');
    }
    return { status, analysis };
  }

  let rconModulePromise = null;
  async function resolveRconFactoryFn() {
    if (typeof rconFactory === 'function') return rconFactory;
    if (!rconModulePromise) {
      rconModulePromise = import('./rcon.mjs').then((mod) => {
        if (typeof mod.createRconClient !== 'function') throw new Error('createRconClient がありません');
        return mod.createRconClient;
      });
    }
    return rconModulePromise;
  }

  async function connectRcon() {
    const p = resolveRconProps();
    let factory;
    try {
      factory = await resolveRconFactoryFn();
    } catch (e) {
      throw actError('RCON_UNAVAILABLE', `RCON クライアントを用意できません: ${maskTextSync(e?.message || e)}`);
    }
    let client;
    try {
      client = factory({ host: '127.0.0.1', port: p.port, password: p.password, timeoutMs: 2000 });
      await client.connect();
    } catch (e) {
      throw actError('RCON_UNAVAILABLE', `RCON に接続できません: ${maskTextSync(e?.message || e)}`);
    }
    return client;
  }

  async function runRconCommand(command) {
    const client = await connectRcon();
    try {
      const out = await client.command(command);
      return String(out ?? '');
    } catch (e) {
      throw actError('RCON_UNAVAILABLE', `RCON コマンド「${command}」の実行に失敗しました: ${maskTextSync(e?.message || e)}`);
    } finally {
      try { client.close?.(); } catch { /* ignore */ }
    }
  }

  async function finishOutput(text) {
    const masked = await maskText(String(text ?? ''));
    return masked.length > OUTPUT_MAX_CHARS ? masked.slice(0, OUTPUT_MAX_CHARS) : masked;
  }

  function defaultStartAllPath() {
    if (startAllScriptPath) return String(startAllScriptPath);
    return fileURLToPath(new URL('../../scripts/start-all.ps1', import.meta.url));
  }

  function normalizeSpawnPlain(raw) {
    if (typeof raw === 'string') return { stdout: raw, stderr: '', code: 0 };
    if (raw && typeof raw === 'object') {
      return {
        stdout: raw.stdout !== undefined ? String(raw.stdout ?? '') : '',
        stderr: raw.stderr !== undefined ? String(raw.stderr ?? '') : '',
        code: raw.code !== undefined ? Number(raw.code) : 0,
      };
    }
    return { stdout: '', stderr: '', code: 0 };
  }

  // start-all.ps1 を起動する。前提: 子プロセスは kill しない。
  // 戻り値 handle: { type:'done', stdout, stderr, code, child:null } |
  //               { type:'child', child, getOutput(), waitClose(ms)->Promise<boolean closed> }
  async function launchStartAll() {
    const file = 'powershell.exe';
    const args = [
      '-NoProfile', '-ExecutionPolicy', 'Bypass',
      '-File', defaultStartAllPath(),
      '-Target', pathResolve(targetPath),
      '-SkipGateway', '-SkipApp', '-SkipSite', '-SkipTunnel', '-NoWait',
    ];
    const opts = { shell: false, windowsHide: true, env };
    if (typeof spawnImpl === 'function') {
      const raw = spawnImpl(file, args, opts);
      const resolved = raw && typeof raw.then === 'function' ? await raw : raw;
      if (resolved && typeof resolved === 'object' && typeof resolved.on === 'function' && (resolved.stdout || resolved.stderr || resolved.pid !== undefined || typeof resolved.kill === 'function')) {
        return wrapChildHandle(resolved);
      }
      const n = normalizeSpawnPlain(resolved);
      return { type: 'done', ...n, child: null };
    }
    const child = spawn(file, args, opts);
    return wrapChildHandle(child);
  }

  function wrapChildHandle(child) {
    let stdout = '';
    let stderr = '';
    let closed = false;
    let closeCode = null;
    let waiters = [];
    const notify = () => { const w = waiters; waiters = []; for (const fn of w) fn(); };
    try { child.stdout?.on?.('data', (d) => { stdout += d.toString(); }); } catch { /* ignore */ }
    try { child.stderr?.on?.('data', (d) => { stderr += d.toString(); }); } catch { /* ignore */ }
    try {
      child.on('error', (err) => {
        closed = true;
        try { stderr += String(err?.message || err || ''); } catch { /* ignore */ }
        notify();
      });
      child.on('close', (code) => { closed = true; closeCode = code; notify(); });
      child.on('exit', (code) => { if (closeCode === null) closeCode = code; });
    } catch { /* ignore */ }
    return {
      type: 'child',
      child,
      code: () => closeCode,
      getOutput: () => ({ stdout, stderr, code: closeCode === null ? 0 : Number(closeCode || 0) }),
      isClosed: () => closed,
      async waitClose(ms) {
        if (closed) return true;
        if (!ms || ms <= 0) return closed;
        await Promise.race([
          new Promise((res) => waiters.push(res)),
          sleep(ms),
        ]);
        return closed;
      },
    };
  }

  async function executeRestartBody(def, startedAtMs) {
    const port = resolveServerPort(null);
    const outputs = [];
    // RCON stop（接続失敗は RCON_UNAVAILABLE、送信後の切断は停止待ちへ進む）
    const client = await connectRcon();
    try {
      const out = await client.command('stop');
      if (out) outputs.push(String(out));
    } catch (e) {
      outputs.push(`stop 送信時の応答エラー: ${maskTextSync(e?.message || e)}`);
    } finally {
      try { client.close?.(); } catch { /* ignore */ }
    }
    const stopped = await pollUntil(
      async () => {
        if (await probeListening(port)) return false;
        // ポート閉鎖かつロック保持でないときに停止完了（null 不明時はポート閉鎖を優先して完了扱い）。
        return (await checkLockHeld()) !== true;
      },
      stopTimeoutMs,
    );
    if (!stopped) {
      return {
        ok: false,
        actionId: def.id,
        startedAt: new Date(startedAtMs).toISOString(),
        finishedAt: new Date(now()).toISOString(),
        summaryJa: 'サーバーの停止を確認できませんでした。プロセスは強制終了していません。',
        output: await finishOutput(outputs.join('\n')),
        errorCode: 'RESTART_STOP_TIMEOUT',
      };
    }
    let handle;
    try {
      handle = await launchStartAll();
    } catch (e) {
      outputs.push(`start-all.ps1 の起動に失敗しました: ${maskTextSync(e?.message || e)}`);
      return {
        ok: false,
        actionId: def.id,
        startedAt: new Date(startedAtMs).toISOString(),
        finishedAt: new Date(now()).toISOString(),
        summaryJa: 'サーバーの起動を確認できませんでした。起動プロセスは終了していません。',
        output: await finishOutput(outputs.join('\n')),
        errorCode: 'RESTART_START_TIMEOUT',
      };
    }
    // 起動待ち: ポート確認を主とし、子プロセスの早期終了は検知して猶予後に早期失敗する
    // （op.lock 競合等で120秒待って TIMEOUT と誤表示しない）。子は kill しない。
    // 例外: 終了コード0かつ session.lock が保持されている場合、start-all.ps1 の -NoWait は
    // Paper のポート解放前に終了しうる（start-all.ps1:337-356,595）ため、ポート確認まで継続する。
    // 終了直後にポートが開く場合に備え START_EXIT_GRACE_MS だけ猶予する。
    let listening = false;
    let startFinished = null; // { code } 子/同期完了が確定した時刻の終了コード
    let finishedAtMs = null;
    const startDeadline = Date.now() + startTimeoutMs;
    for (;;) {
      listening = await probeListening(port);
      if (listening) break;
      const atMs = Date.now();
      if (!startFinished) {
        if (handle.type === 'done') {
          startFinished = { code: handle.code };
          finishedAtMs = atMs;
        } else if (typeof handle.isClosed === 'function' && handle.isClosed()) {
          startFinished = { code: handle.code() };
          finishedAtMs = atMs;
        }
      }
      let detachedStarting = false;
      if (startFinished && startFinished.code === 0) {
        detachedStarting = (await checkLockHeld()) === true;
      }
      const limitMs = startFinished && !detachedStarting
        ? Math.min(startDeadline, finishedAtMs + START_EXIT_GRACE_MS)
        : startDeadline;
      if (atMs >= limitMs) break;
      await sleep(Math.min(pollIntervalMs, Math.max(1, limitMs - atMs)));
    }
    let spawnOut = { stdout: '', stderr: '' };
    if (handle.type === 'done') {
      spawnOut = handle;
    } else {
      // 起動成功時は出力回収のため短く待つ。失敗時も kill はしない。
      if (listening) await handle.waitClose(1000);
      spawnOut = handle.getOutput();
    }
    if (spawnOut.stdout) outputs.push(String(spawnOut.stdout));
    if (spawnOut.stderr) outputs.push(String(spawnOut.stderr));
    const output = await finishOutput(outputs.join('\n'));
    if (!listening && startFinished) {
      const codeLabel = startFinished.code === null || startFinished.code === undefined ? '不明' : String(startFinished.code);
      return {
        ok: false,
        actionId: def.id,
        startedAt: new Date(startedAtMs).toISOString(),
        finishedAt: new Date(now()).toISOString(),
        summaryJa: `start-all.ps1 が終了コード ${codeLabel} で終了し、サーバーの起動を確認できませんでした。起動プロセスは強制終了していません。`,
        output,
        errorCode: 'RESTART_START_EXITED',
      };
    }
    if (!listening) {
      return {
        ok: false,
        actionId: def.id,
        startedAt: new Date(startedAtMs).toISOString(),
        finishedAt: new Date(now()).toISOString(),
        summaryJa: 'サーバーの起動を確認できませんでした。起動プロセスは終了していません。',
        output,
        errorCode: 'RESTART_START_TIMEOUT',
      };
    }
    return {
      ok: true,
      actionId: def.id,
      startedAt: new Date(startedAtMs).toISOString(),
      finishedAt: new Date(now()).toISOString(),
      summaryJa: 'サーバーを再起動しました',
      output,
    };
  }

  function listActions() {
    return ACTION_DEFINITIONS.map((def) => {
      const reason = syncUnavailableReason(def);
      return {
        id: def.id,
        nameJa: def.nameJa,
        descriptionJa: def.descriptionJa,
        danger: def.danger,
        requiresConfirm: def.requiresConfirm,
        available: !reason,
        unavailableReason: reason,
      };
    });
  }

  async function prepare(actionId) {
    const startedAtMs = now();
    const def = DEFS_BY_ID.get(actionId);
    if (!def) {
      const err = actError('ACTION_UNKNOWN', `未知のアクションです: ${actionId}`);
      await writeAudit({ phase: 'deny', actionId: String(actionId), ok: false, durationMs: Math.max(0, now() - startedAtMs), summaryJa: err.messageJa, errorCode: err.code, params: {} });
      throw err;
    }
    try {
      await precheck(def);
      if (def.change && isCoordManaged) await checkCoordNotBusy(def);
    } catch (e) {
      const err = normalizeCodedError(e, 'ACTION_UNAVAILABLE', e?.message || '実行できません');
      await writeAudit({ phase: 'deny', actionId: def.id, ok: false, durationMs: Math.max(0, now() - startedAtMs), summaryJa: err.messageJa, errorCode: err.code, params: {} });
      throw err;
    }
    const token = randomBytes(18).toString('base64url');
    const expiresAtMs = now() + CONFIRM_TTL_MS;
    pendingTokens.set(def.id, { token, expiresAtMs });
    const expiresAt = new Date(expiresAtMs).toISOString();
    await writeAudit({
      phase: 'prepare', actionId: def.id, ok: true,
      durationMs: Math.max(0, now() - startedAtMs),
      summaryJa: `${def.nameJa} の確認トークンを発行しました`, params: {},
    });
    return { confirmToken: token, expiresAt, descriptionJa: def.descriptionJa, riskJa: def.riskJa };
  }

  function validateAndConsumeToken(def, confirmToken) {
    if (!def.requiresConfirm) {
      pendingTokens.delete(def.id);
      return;
    }
    if (!confirmToken || typeof confirmToken !== 'string') {
      throw actError('CONFIRM_REQUIRED', '確認トークンが必要です。先に prepare を実行してください');
    }
    const pending = pendingTokens.get(def.id);
    if (!pending) {
      throw actError('CONFIRM_REQUIRED', '確認トークンがありません。先に prepare を実行してください');
    }
    if (now() > pending.expiresAtMs) {
      pendingTokens.delete(def.id);
      throw actError('CONFIRM_EXPIRED', '確認トークンの有効期限が切れました。再度 prepare を実行してください');
    }
    if (confirmToken !== pending.token) {
      throw actError('CONFIRM_MISMATCH', '確認トークンが一致しません');
    }
    pendingTokens.delete(def.id); // 1回限り消費
  }

  async function execute(actionId, confirmToken) {
    const startedAtMs = now();
    const def = DEFS_BY_ID.get(actionId);
    if (!def) {
      const err = actError('ACTION_UNKNOWN', `未知のアクションです: ${actionId}`);
      await writeAudit({ phase: 'deny', actionId: String(actionId), ok: false, durationMs: Math.max(0, now() - startedAtMs), summaryJa: err.messageJa, errorCode: err.code, params: {} });
      throw err;
    }

    let leaseId = null;
    let leaseAcquired = false;
    let leaseReleased = false;
    let phase = 'deny';
    let result = null;
    let thrown = null;

    try {
      await precheck(def);
      validateAndConsumeToken(def, confirmToken);

      if (def.change && isCoordManaged) {
        const status = await getCoordStatusForce();
        const analysis = analyzeFn(status, slot, coordOwner, now());
        if (!analysis || analysis.busy) {
          throw actError('SLOT_BUSY', (analysis && analysis.reason) || 'スロットが使用中です');
        }
        if (analysis.ownLease && analysis.ownLease.leaseId) {
          leaseId = String(analysis.ownLease.leaseId);
          leaseAcquired = false; // 再利用（新規取得ではないので release しない）
        } else {
          let acquired;
          try {
            acquired = await acquireFn({
              owner: coordOwner,
              slot,
              purpose: `server-console:${def.id}`,
              reservationId: analysis.ownReservationId ?? null,
              env,
              timeoutMs: 15000,
              ...(coordScriptPath ? { coordScriptPath } : {}),
            });
          } catch (e) {
            // acquireSlot が slot 不一致で leaseId を付けた場合は即 release を試みる
            if (e && e.leaseId) {
              try { await releaseFn({ leaseId: String(e.leaseId), env, timeoutMs: 15000, ...(coordScriptPath ? { coordScriptPath } : {}) }); } catch { /* ignore */ }
            }
            throw normalizeCodedError(e, 'SLOT_BUSY', e?.messageJa || e?.message || 'リースを取得できません');
          }
          if (!acquired || !acquired.leaseId) {
            throw actError('SLOT_BUSY', 'リースを取得できませんでした');
          }
          leaseId = String(acquired.leaseId);
          leaseAcquired = true;
          if (acquired.slot && slot && String(acquired.slot) !== String(slot)) {
            // 座標整合のため即 release（finally でも解放する。ここでは明示的に失敗扱いにする）
            throw actError('SLOT_BUSY', `acquire 結果の slot が一致しません（要求=${slot} 返却=${acquired.slot}）`);
          }
        }
      }

      phase = 'execute';
      if (def.kind === 'refresh') {
        result = {
          ok: true,
          actionId: def.id,
          startedAt: new Date(startedAtMs).toISOString(),
          finishedAt: new Date(now()).toISOString(),
          summaryJa: '状態を再取得しました（画面側のキャッシュ更新は別途行われます）',
          output: '',
        };
      } else if (def.kind === 'restart') {
        result = await executeRestartBody(def, startedAtMs);
      } else {
        const rawOut = await runRconCommand(def.rconCommand);
        result = {
          ok: true,
          actionId: def.id,
          startedAt: new Date(startedAtMs).toISOString(),
          finishedAt: new Date(now()).toISOString(),
          summaryJa: `${def.nameJa} を実行しました`,
          output: await finishOutput(rawOut),
        };
      }
    } catch (e) {
      thrown = e && e.code ? e : normalizeCodedError(e, 'INTERNAL', e?.message || '内部エラーが発生しました');
    } finally {
      if (isCoordManaged && leaseAcquired && leaseId) {
        try {
          await releaseFn({ leaseId, env, timeoutMs: 15000, ...(coordScriptPath ? { coordScriptPath } : {}) });
          leaseReleased = true;
        } catch {
          leaseReleased = false;
        }
      }
    }

    if (result && !thrown) {
      // restart の待機タイムアウト等は ok:false の Result を返す（kill しない）
      await writeAudit({
        phase, actionId: def.id, ok: !!result.ok,
        durationMs: Math.max(0, now() - startedAtMs),
        summaryJa: result.summaryJa, errorCode: result.ok ? undefined : result.errorCode,
        leaseId, leaseAcquired, leaseReleased,
        params: def.id === 'server-restart' && targetPath ? { targetPath } : {},
      });
      return result;
    }
    const err = thrown || actError('INTERNAL', '内部エラーが発生しました');
    await writeAudit({
      phase, actionId: def.id, ok: false,
      durationMs: Math.max(0, now() - startedAtMs),
      summaryJa: err.messageJa || err.message || err.code,
      errorCode: err.code, leaseId, leaseAcquired, leaseReleased, params: {},
    });
    throw err;
  }

  function getAudit(limit) {
    const lim = isPlainObject(limit) ? limit.limit : limit;
    if (!dataDir) return [];
    return readAudit(dataDir, { limit: lim === undefined ? 100 : lim });
  }

  return { listActions, prepare, execute, getAudit };
}
