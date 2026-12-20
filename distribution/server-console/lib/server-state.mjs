import { execFile } from 'node:child_process';
import fs from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import { createMasker } from './secrets-mask.mjs';
import { createRconClient } from './rcon.mjs';
import { readServerProperties } from './server-properties.mjs';

function checkPortListening(port) {
  return new Promise((resolve) => {
    if (!Number.isInteger(port) || port < 1 || port > 65535) {
      resolve(false);
      return;
    }
    let settled = false;
    const done = (value) => {
      if (settled) {
        return;
      }
      settled = true;
      try {
        sock.destroy();
      } catch {
        // ignore
      }
      resolve(value);
    };
    const sock = net.connect({ host: '127.0.0.1', port });
    const timer = setTimeout(() => done(false), 500);
    if (typeof timer.unref === 'function') {
      // ソケットイベントで解決するため unref してよいが、誤終了防止のため通常タイマにする。
    }
    sock.once('connect', () => {
      clearTimeout(timer);
      done(true);
    });
    sock.once('error', () => {
      clearTimeout(timer);
      done(false);
    });
    sock.once('close', () => {
      clearTimeout(timer);
      // connect 成功時は done 済みのため無視される。
      if (!settled) {
        done(false);
      }
    });
  });
}

function lookupPidByPort(port) {
  return new Promise((resolve) => {
    if (!Number.isInteger(port) || port < 1 || port > 65535) {
      resolve(null);
      return;
    }
    const command = `Get-NetTCPConnection -State Listen -LocalPort ${port} -ErrorAction Stop | Select-Object -First 1 -ExpandProperty OwningProcess`;
    execFile(
      'powershell.exe',
      ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', command],
      { timeout: 5000, windowsHide: true },
      (err, stdout) => {
        if (err) {
          resolve(null);
          return;
        }
        const text = typeof stdout === 'string' ? stdout.trim() : '';
        const match = text.match(/\d+/);
        if (!match) {
          resolve(null);
          return;
        }
        const pid = Number.parseInt(match[0], 10);
        resolve(Number.isInteger(pid) && pid > 0 ? pid : null);
      },
    );
  });
}

function parseListResponse(text) {
  if (typeof text !== 'string') {
    return null;
  }
  const match = text.match(
    /There are\s+(\d+)\s+of a max of\s+(\d+)\s+players online(?::\s*([\s\S]*))?/,
  );
  if (!match) {
    return null;
  }
  const online = Number.parseInt(match[1], 10);
  const max = Number.parseInt(match[2], 10);
  const namesText = typeof match[3] === 'string' ? match[3].trim() : '';
  const names = namesText === ''
    ? []
    : namesText
      .split(',')
      .map((n) => n.trim())
      .filter((n) => n !== '');
  return { online, max, names };
}

function formatTpsResponse(text) {
  if (typeof text !== 'string') {
    return null;
  }
  const stripped = text.replace(/§./g, '');
  const match = stripped.match(/TPS from last 1m, 5m, 15m:\s*(.+)/);
  if (match) {
    const values = match[1]
      .split(',')
      .map((v) => v.trim())
      .filter((v) => v !== '');
    if (
      values.length === 3 &&
      values.every((v) => /^-?\d+(?:\.\d+)?$/.test(v))
    ) {
      return `1m ${values[0]} / 5m ${values[1]} / 15m ${values[2]}`;
    }
  }
  return stripped.trim();
}

function formatMsptResponse(text) {
  if (typeof text !== 'string') {
    return null;
  }
  const stripped = text.replace(/§./g, '');
  const collapsed = stripped.replace(/\s+/g, ' ').trim();
  if (collapsed === '') {
    return null;
  }
  // 未知コマンド応答（Paper/Brigadier 形式）は値ではないので null に倒す。
  if (/unknown(?: or incomplete)? command/i.test(collapsed)) {
    return null;
  }
  // 実機 Paper 26.2 形式: "Server tick times (avg/min/max) from last 5s, 10s, 1m:" の後の
  // avg/min/max 3 組（"/" 区切り・カンマ区切り）を、原文ラベル付き 1 行に整形する。
  // 色コード除去後に先頭へ残る "? " 等のノイズは数値開始位置まで読み飛ばす。
  const tickMatch = collapsed.match(/Server tick times \(avg\/min\/max\) from last ([^:]+):\s*(.*)$/);
  if (tickMatch) {
    const labels = tickMatch[1].split(',').map((v) => v.trim()).filter((v) => v !== '');
    const rest = tickMatch[2].trim().replace(/^[^\d-]+/, '');
    const groups = rest
      .split(',')
      .map((v) => v.trim())
      .filter((v) => v !== '');
    const isTriplet = (g) => {
      const parts = g.split('/').map((p) => p.trim());
      return parts.length === 3 && parts.every((p) => /^-?\d+(?:\.\d+)?$/.test(p));
    };
    if (labels.length === 3 && groups.length === 3 && groups.every(isTriplet)) {
      const formatted = groups
        .map((g, i) => `${labels[i]} ${g.split('/').map((p) => p.trim()).join('/')}`)
        .join(' / ');
      return formatted.slice(0, 200);
    }
  }
  const match = collapsed.match(/MSPT from last 5s, 1m, 5m:\s*(.+)/);
  if (match) {
    const values = match[1]
      .split(',')
      .map((v) => v.trim())
      .filter((v) => v !== '');
    if (
      values.length === 3 &&
      values.every((v) => /^-?\d+(?:\.\d+)?$/.test(v))
    ) {
      return `5s ${values[0]} / 1m ${values[1]} / 5m ${values[2]}`.slice(0, 200);
    }
  }
  return collapsed.slice(0, 200);
}

// ---- session.lock 実仕様ヘルパ（start-all.ps1 Test-ServerWorldLocked / infra-common Assert-FuguTargetServerStopped と同義）----
// level-name を安全解決する: 無ければ world。空白・日本語等の通常文字は許可するが、
// 空文字・`.`・`..`（含む）・パス区切り（`/`・`\`）・ドライブコロン（`:`）・制御文字（0x00-0x1F/0x7F）・
// 先頭/末尾の空白やドットは world に倒す（パストラバーサル・曖昧な解決の防止）。
function sanitizeLevelName(raw) {
  if (raw === undefined || raw === null) return 'world';
  const v = String(raw);
  if (v === '') return 'world';
  if (/[\u0000-\u001f\u007f]/.test(v)) return 'world';
  if (v.includes('/') || v.includes('\\') || v.includes(':')) return 'world';
  if (/^\s/.test(v) || /\s$/.test(v)) return 'world';
  if (v.startsWith('.') || v.endsWith('.')) return 'world';
  if (v === '.' || v === '..' || v.includes('..')) return 'world';
  return v;
}

function extractLevelName(serverProps) {
  if (!serverProps || typeof serverProps !== 'object') return undefined;
  if (serverProps['level-name'] !== undefined) return serverProps['level-name'];
  if (serverProps.levelName !== undefined) return serverProps.levelName;
  for (const nestKey of ['properties', 'serverProperties', 'props']) {
    const nest = serverProps[nestKey];
    if (nest && typeof nest === 'object') {
      if (nest['level-name'] !== undefined) return nest['level-name'];
      if (nest.levelName !== undefined) return nest.levelName;
    }
  }
  return undefined;
}

export function resolveSessionLockPath(targetPath, serverProps) {
  if (typeof targetPath !== 'string' || targetPath === '') return null;
  return path.join(targetPath, sanitizeLevelName(extractLevelName(serverProps)), 'session.lock');
}

// session.lock の排他オープン可否で保持中を判定する（ファイル存在だけでは判定しない）。
// 戻り値: true=保持中（LOCKED）、false=解放済み（FREE）またはファイル無し（ABSENT）、null=不明（タイムアウト/失敗）。
// パスは環境変数で子プロセスへ渡し、引数配列・shell:false で PowerShell を呼ぶ。パス・内容はログに出さない。
// spawnImpl は execFile 互換 (file,args,opts,cb) の注入点（テスト用）。
export async function isSessionLockHeld(lockPath, { timeoutMs = 8000, spawnImpl } = {}) {
  if (typeof lockPath !== 'string' || lockPath === '') return null;
  let exists;
  try {
    exists = fs.existsSync(lockPath);
  } catch {
    return null;
  }
  if (!exists) return false;
  const timeout = Number.isFinite(timeoutMs) && timeoutMs > 0 ? timeoutMs : 8000;
  const execFn = typeof spawnImpl === 'function' ? spawnImpl : execFile;
  const script = [
    '$p = $env:FUGU_LOCK_CHECK_PATH;',
    'if (-not (Test-Path -LiteralPath $p -PathType Leaf)) { Write-Output "ABSENT"; exit 0 }',
    'try {',
    '  $fs = [System.IO.File]::Open($p, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None);',
    '  try { $fs.Close() } finally { $fs.Dispose() }',
    '  Write-Output "FREE"',
    '} catch { Write-Output "LOCKED" }',
  ].join(' ');
  const stdout = await new Promise((resolve) => {
    let settled = false;
    let timer = null;
    const finish = (value) => {
      if (settled) return;
      settled = true;
      if (timer) clearTimeout(timer);
      resolve(value);
    };
    timer = setTimeout(() => finish(null), timeout);
    try {
      const maybe = execFn(
        'powershell.exe',
        ['-NoProfile', '-Command', script],
        { timeout, shell: false, windowsHide: true, env: { ...process.env, FUGU_LOCK_CHECK_PATH: lockPath } },
        (err, out) => {
          if (err) finish(null);
          else finish(typeof out === 'string' ? out : String(out ?? ''));
        },
      );
      if (maybe && typeof maybe.then === 'function') {
        maybe.then((res) => {
          const out = res && typeof res === 'object' ? res.stdout : res;
          finish(typeof out === 'string' ? out : String(out ?? ''));
        }).catch(() => finish(null));
      }
    } catch {
      finish(null);
    }
  });
  if (stdout === null) return null;
  const tokens = String(stdout).split(/\s+/).filter(Boolean);
  if (tokens.includes('LOCKED')) return true;
  if (tokens.includes('FREE') || tokens.includes('ABSENT')) return false;
  return null;
}

export function createStateCollector({
  target,
  serverProps,
  masker,
  getCoordStatus,
  env = process.env,
  cacheMs = 5000,
  coordCacheMs = 30000,
  rconFactory = createRconClient,
  lockCheck = isSessionLockHeld,
  pidProvider = null,
} = {}) {
  // env は将来の拡張用に受け付ける (現行実装では未使用)。
  void env;

  let cachedState = null;
  let cachedAt = 0;
  let inflight = null;
  let generation = 0;
  let coordCache = { raw: null, at: 0, has: false };

  function invalidate() {
    cachedState = null;
    cachedAt = 0;
    coordCache = { raw: null, at: 0, has: false };
    generation += 1;
    inflight = null;
  }

  async function resolveServerProps() {
    if (typeof serverProps === 'function') {
      try {
        const value = await serverProps();
        return value && typeof value === 'object' ? value : {};
      } catch {
        return {};
      }
    }
    if (serverProps && typeof serverProps === 'object') {
      return serverProps;
    }
    if (target?.path) {
      try {
        return readServerProperties(target.path);
      } catch {
        return {};
      }
    }
    return {};
  }

  async function resolvePid(port) {
    if (!port) return null;
    if (typeof pidProvider === 'function') {
      try {
        const v = await pidProvider(port);
        if (typeof v === 'number') return Number.isInteger(v) && v > 0 ? v : null;
        if (v && typeof v === 'object' && Number.isInteger(v.pid)) return v.pid > 0 ? v.pid : null;
        return null;
      } catch {
        return null;
      }
    }
    return lookupPidByPort(port);
  }

  async function fetchCoordRaw() {
    const now = Date.now();
    if (coordCache.has && now - coordCache.at < coordCacheMs) {
      return coordCache.raw;
    }
    let raw = null;
    if (typeof getCoordStatus === 'function') {
      try {
        raw = await getCoordStatus();
      } catch {
        raw = null;
      }
    }
    coordCache = { raw: raw ?? null, at: Date.now(), has: true };
    return coordCache.raw;
  }

  async function collectInternal() {
    const props = await resolveServerProps();
    const rconPassword = typeof props['rcon.password'] === 'string'
      ? props['rcon.password']
      : (props['rcon.password'] != null ? String(props['rcon.password']) : '');

    const literalMasker = rconPassword ? createMasker({ literalSecrets: [rconPassword] }) : null;
    const providedMasker = masker && typeof masker.mask === 'function' ? masker : null;
    const fallbackMasker = providedMasker ? null : createMasker();

    function applyMask(text) {
      if (typeof text !== 'string') {
        return text;
      }
      let out = text;
      if (literalMasker) {
        out = literalMasker.mask(out);
      }
      if (providedMasker) {
        out = providedMasker.mask(out);
      } else if (fallbackMasker) {
        out = fallbackMasker.mask(out);
      }
      return out;
    }

    function applyMaskDeep(value) {
      if (typeof value === 'string') {
        return applyMask(value);
      }
      if (Array.isArray(value)) {
        return value.map((item) => applyMaskDeep(item));
      }
      if (value !== null && typeof value === 'object') {
        const proto = Object.getPrototypeOf(value);
        if (proto !== Object.prototype && proto !== null) {
          return value;
        }
        const out = {};
        for (const [key, item] of Object.entries(value)) {
          out[key] = applyMaskDeep(item);
        }
        return out;
      }
      return value;
    }

    const serverPortRaw = target?.serverPort ?? props['server-port'];
    const serverPort = Number(serverPortRaw);
    const effectiveServerPort = Number.isInteger(serverPort) ? serverPort : null;

    const [portListening, pid] = await Promise.all([
      effectiveServerPort ? checkPortListening(effectiveServerPort) : Promise.resolve(false),
      effectiveServerPort ? resolvePid(effectiveServerPort) : Promise.resolve(null),
    ]);

    // 実仕様は <target>/<level-name>/session.lock（start-all.ps1 Test-ServerWorldLocked と同解決）。
    // ファイル存在だけでは保持中とみなさず、排他オープン判定（lockCheck）で held のときだけ sessionLock=true。
    // sessionLockAt は従来どおりファイル mtime（解放済みの stale lock でも mtime は返す）。
    let sessionLock = false;
    let sessionLockAt = null;
    if (target?.path) {
      let lockProps = props && typeof props === 'object' ? props : {};
      if (lockProps['level-name'] === undefined && lockProps.levelName === undefined && target?.levelName !== undefined) {
        lockProps = { ...lockProps, levelName: target.levelName };
      }
      const lockPath = resolveSessionLockPath(target.path, lockProps);
      if (lockPath) {
        try {
          sessionLockAt = fs.statSync(lockPath).mtime.toISOString();
        } catch {
          sessionLockAt = null;
        }
        try {
          const held = typeof lockCheck === 'function' ? await lockCheck(lockPath) : await isSessionLockHeld(lockPath);
          sessionLock = held === true;
        } catch {
          sessionLock = false;
        }
      }
    }

    const running = Boolean(portListening || sessionLock);

    // RCON
    const enabledRaw = props['enable-rcon'];
    const rconEnabled = enabledRaw === true
      || (typeof enabledRaw === 'string' && enabledRaw.trim().toLowerCase() === 'true');
    const rconPortRaw = Number(props['rcon.port'] ?? target?.rconPort);
    const rconPort = Number.isInteger(rconPortRaw) ? rconPortRaw : null;

    let rconState = { enabled: false, ok: false, error: null };
    let players = { online: null, max: null, names: [] };
    let tps = null;
    let mspt = null;

    if (!rconEnabled) {
      rconState = { enabled: false, ok: false, error: null };
    } else if (!rconPort) {
      rconState = { enabled: true, ok: false, error: applyMask('RCON port is unavailable') };
    } else {
      const factory = typeof rconFactory === 'function' ? rconFactory : createRconClient;
      let client = null;
      try {
        client = factory({
          host: '127.0.0.1',
          port: rconPort,
          password: rconPassword,
          timeoutMs: 2000,
        });
        await client.connect();
        const listResp = await client.command('list');
        const parsed = parseListResponse(listResp);
        if (parsed) {
          players = {
            online: parsed.online,
            max: parsed.max,
            names: parsed.names.map((n) => applyMask(n)),
          };
        }
        try {
          const tpsResp = await client.command('tps');
          if (typeof tpsResp === 'string' && tpsResp.length > 0) {
            const formatted = formatTpsResponse(tpsResp);
            tps = formatted ? applyMask(formatted).slice(0, 200) : null;
          } else {
            tps = null;
          }
        } catch {
          tps = null;
        }
        // mspt はベストエフォート: 失敗・未知コマンド・空でも state 全体を失敗させない。
        try {
          const msptResp = await client.command('mspt');
          if (typeof msptResp === 'string' && msptResp.length > 0) {
            const formatted = formatMsptResponse(msptResp);
            mspt = formatted ? applyMask(formatted).slice(0, 200) : null;
            if (mspt === '') mspt = null;
          } else {
            mspt = null;
          }
        } catch {
          mspt = null;
        }
        rconState = { enabled: true, ok: true, error: null };
      } catch (err) {
        const message = err && typeof err.message === 'string' && err.message !== ''
          ? err.message
          : 'RCON unavailable';
        rconState = { enabled: true, ok: false, error: applyMask(message) };
        players = { online: null, max: null, names: [] };
        tps = null;
        mspt = null;
      } finally {
        if (client && typeof client.close === 'function') {
          try {
            client.close();
          } catch {
            // ignore
          }
        }
      }
    }

    // coord
    let coord = null;
    const coordRaw = target?.coordManaged === false ? null : await fetchCoordRaw();
    if (coordRaw && typeof coordRaw === 'object') {
      const slotKey = target?.slot;
      const slotRaw = slotKey ? coordRaw.slots?.[slotKey] : null;
      if (slotRaw && typeof slotRaw === 'object') {
        const extracted = {
          slot: slotKey,
          activeLease: slotRaw.activeLease ?? null,
          nextReservation: slotRaw.nextReservation ?? null,
          reservations: slotRaw.reservations ?? [],
        };
        coord = applyMaskDeep(extracted);
      }
    }

    const serverPortForProps = props['server-port'] != null
      ? String(props['server-port'])
      : (target?.serverPort != null ? String(target.serverPort) : '');

    const state = {
      generatedAt: new Date().toISOString(),
      server: {
        running,
        portListening,
        sessionLock,
        sessionLockAt,
        pid,
        rcon: rconState,
      },
      players,
      tps,
      mspt,
      coord,
      serverProperties: {
        'server-port': serverPortForProps,
      },
    };
    return state;
  }

  async function collect() {
    const now = Date.now();
    if (cachedState && now - cachedAt < cacheMs) {
      return cachedState;
    }
    if (inflight) {
      return inflight;
    }
    const gen = generation;
    inflight = (async () => {
      try {
        const state = await collectInternal();
        if (gen === generation) {
          cachedState = state;
          cachedAt = Date.now();
        }
        return state;
      } finally {
        if (gen === generation) {
          inflight = null;
        }
      }
    })();
    return inflight;
  }

  return { collect, invalidate };
}
