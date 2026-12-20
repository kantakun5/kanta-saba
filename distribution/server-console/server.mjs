import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { pathToFileURL } from 'node:url';
import { resolveTarget, ALLOWED_TARGETS } from './lib/target.mjs';
import { readServerProperties } from './lib/server-properties.mjs';
import { createMasker } from './lib/secrets-mask.mjs';
import { createStateCollector } from './lib/server-state.mjs';
import { createErrorDigest, loadDefaultPatterns } from './lib/error-digest.mjs';
import { createLogTail } from './lib/log-tail.mjs';
import { createCoordCache } from './lib/coord.mjs';
import { createActionEngine } from './lib/actions.mjs';
import { createConsoleHttp } from './lib/http-router.mjs';
import { createSystemMetrics } from './lib/system-metrics.mjs';
import { tokenUrl } from './lib/auth.mjs';

const VERSION = '0.1.0';

// server-restart 最悪ケース: acquire 15 秒 + stop 60 秒 + start 120 秒 + release 15 秒 + status 10 秒 ≒ 220 秒。
// close() の実行中アクション完了待ち上限はそれを超える 260 秒とする。
export const CLOSE_ACTION_TIMEOUT_MS = 260000;

function usageText() {
  return [
    '使い方: node distribution/server-console/server.mjs --target slot-1|slot-2|slot-3|beta [options]',
    '',
    'Options:',
    '  --target <slot-1|slot-2|slot-3|beta>   対象スロット（必須）',
    '  --coord-owner <owner>      変更系アクション用の所有者名（任意）',
    '  --port <num>               ポート（既定 8899）',
    '  --max-log-buffer <num>     ログバッファ保持件数（既定 2000、1〜10000）',
    '  --open                     起動後にブラウザで開く',
    '  --data-dir <dir>           データディレクトリ（既定 %LOCALAPPDATA%\\fugu-console）',
    '  --help                     この使い方を表示',
  ].join('\n');
}

function usageError(message) {
  const err = new Error(message || '引数が不正です');
  err.code = 'INVALID_INPUT';
  err.isUsageError = true;
  return err;
}

export function parseArgs(argv) {
  const args = Array.isArray(argv) ? argv : [];
  const result = {
    target: undefined,
    coordOwner: undefined,
    port: 8899,
    maxLogBuffer: 2000,
    open: false,
    dataDir: undefined,
    help: false,
  };
  const parseBoundedInt = (raw, min, max, label) => {
    if (!/^\d+$/.test(raw)) throw usageError(`${label} は数値で指定してください`);
    const n = Number(raw);
    if (!Number.isInteger(n) || n < min || n > max) {
      throw usageError(`${label} は ${min}〜${max} で指定してください`);
    }
    return n;
  };
  for (let i = 0; i < args.length; i += 1) {
    const arg = args[i];
    const nextValue = () => {
      if (i + 1 >= args.length) throw usageError(`引数 ${arg} の値がありません`);
      const value = args[i + 1];
      if (typeof value !== 'string' || value.startsWith('--')) {
        throw usageError(`引数 ${arg} の値がありません`);
      }
      i += 1;
      return value;
    };
    switch (arg) {
      case '--help':
      case '-h':
        result.help = true;
        break;
      case '--target':
        result.target = nextValue();
        break;
      case '--coord-owner': {
        const value = nextValue();
        result.coordOwner = value === '' ? null : value;
        break;
      }
      case '--port':
        result.port = parseBoundedInt(nextValue(), 1, 65535, '--port');
        break;
      case '--max-log-buffer':
        result.maxLogBuffer = parseBoundedInt(nextValue(), 1, 10000, '--max-log-buffer');
        break;
      case '--open':
        result.open = true;
        break;
      case '--data-dir':
        result.dataDir = nextValue();
        break;
      case '--':
        throw usageError('未知の引数です');
      default:
        if (typeof arg === 'string' && arg.startsWith('--data-dir=')) {
          result.dataDir = arg.slice('--data-dir='.length);
          if (!result.dataDir) throw usageError('--data-dir の値がありません');
        } else if (typeof arg === 'string' && arg.startsWith('--target=')) {
          result.target = arg.slice('--target='.length);
          if (!result.target) throw usageError('--target の値がありません');
        } else if (typeof arg === 'string' && arg.startsWith('--coord-owner=')) {
          const value = arg.slice('--coord-owner='.length);
          result.coordOwner = value === '' ? null : value;
        } else if (typeof arg === 'string' && arg.startsWith('--port=')) {
          result.port = parseBoundedInt(arg.slice('--port='.length), 1, 65535, '--port');
        } else if (typeof arg === 'string' && arg.startsWith('--max-log-buffer=')) {
          result.maxLogBuffer = parseBoundedInt(
            arg.slice('--max-log-buffer='.length),
            1,
            10000,
            '--max-log-buffer',
          );
        } else {
          throw usageError(`未知の引数です: ${arg}`);
        }
        break;
    }
  }
  if (!result.help) {
    if (typeof result.target !== 'string' || result.target === '') {
      throw usageError('--target は必須です（slot-1|slot-2|slot-3|beta）');
    }
    // slot-1|slot-2|slot-3|beta 以外の拒否は startConsoleServer の早期検証（coord 取得前）と resolveTarget で TARGET_REFUSED。
  }
  return result;
}

function defaultDataDir(env = process.env) {
  const local = typeof env?.LOCALAPPDATA === 'string' ? env.LOCALAPPDATA.trim() : '';
  if (local) return path.join(local, 'fugu-console');
  return path.join(os.homedir(), '.fugu-console');
}

function codedError(code, message) {
  const err = new Error(message || code);
  err.code = code;
  return err;
}

export async function startConsoleServer(opts = {}) {
  const slotArg = opts.target ?? opts.slot;
  const coordOwner = opts.coordOwner ?? null;
  const requestedPort = opts.port ?? 8899;
  const open = !!opts.open;
  const dataDir = opts.dataDir ?? defaultDataDir(opts.env ?? process.env);
  const env = opts.env ?? process.env;
  const maxLogBuffer = (() => {
    const v = opts.maxLogBuffer;
    if (v === undefined || v === null) return 2000;
    if (!Number.isInteger(v) || v < 1 || v > 10000) {
      throw codedError('INVALID_INPUT', '--max-log-buffer は 1〜10000 で指定してください');
    }
    return v;
  })();

  const token =
    typeof opts.token === 'string' && opts.token !== ''
      ? opts.token
      : crypto.randomBytes(24).toString('base64url');

  // coord 取得前に許可リスト（ALLOWED_TARGETS）で弾く: status -Json の reap による台帳書き込みを
  // 拒否対象トークンの起動で起こさない。resolveTarget 側の検証は維持する（多層防御）。
  if (!ALLOWED_TARGETS.includes(slotArg)) {
    throw codedError('TARGET_REFUSED', 'target slot is not allowed');
  }

  const coordTtlMs = slotArg === 'slot-1' ? 60000 : 30000;
  const coordCache =
    opts.coordCache ?? createCoordCache({ env, ttlMs: coordTtlMs });

  let coordStatus;
  if (slotArg === 'beta') {
    coordStatus = null;
  } else {
    try {
      coordStatus = await coordCache.get({ force: true });
    } catch (e) {
      const code =
        e && typeof e.code === 'string' && e.code !== '' ? e.code : 'COORD_UNAVAILABLE';
      throw codedError(code, code);
    }
  }

  const target = resolveTarget(slotArg, { env, coordStatus });

  const systemMetrics =
    opts.systemMetrics ?? createSystemMetrics({ env, targetRoot: target.path });

  // system-metrics の start/stop 例外は握り潰すが、初回 1 回だけコードのみ警告する。
  // 例外メッセージ・スタック・秘密は出さない。LHM 未起動は正常系として出さない。
  let systemMetricsHookFailureLogged = false;
  const logSystemMetricsHookFailure = (err) => {
    if (systemMetricsHookFailureLogged) return;
    if (err && err.code === 'LHM_NOT_RUNNING') return;
    systemMetricsHookFailureLogged = true;
    const code =
      err && typeof err.code === 'string' && /^[A-Z0-9_]{1,40}$/.test(err.code)
        ? err.code
        : 'SYSTEM_METRICS_HOOK_FAILED';
    try {
      console.error(`[fugu-server-console] system-metrics hook failed code=${code}`);
    } catch {
      // ignore
    }
  };

  const serverProps = readServerProperties(target.path);

  const masker = createMasker({
    literalSecrets: [serverProps['rcon.password'], token].filter(
      (v) => typeof v === 'string' && v.length > 1,
    ),
  });

  const stateCollector = createStateCollector({
    target,
    serverProps,
    masker,
    getCoordStatus: slotArg === 'beta' ? async () => null : () => coordCache.get(),
    coordCacheMs: coordTtlMs,
  });

  const digest = createErrorDigest({ patterns: loadDefaultPatterns() });

  const logBuffer = [];
  let lastLogAt = null;
  let http = null;

  function ingestRecords(records, meta = {}) {
    const reset = !!(meta && meta.reset);
    if (reset) {
      logBuffer.length = 0;
      digest.reset();
    }
    if (!Array.isArray(records) || records.length === 0) return;
    const maskedRecords = records.map((record) => masker.maskDeep(record));
    for (const masked of maskedRecords) {
      digest.ingest(masked);
      logBuffer.push(masked);
    }
    if (logBuffer.length > maxLogBuffer) {
      logBuffer.splice(0, logBuffer.length - maxLogBuffer);
    }
    lastLogAt = new Date().toISOString();
    if (http && typeof http.broadcastLog === 'function') {
      http.broadcastLog(maskedRecords);
    }
  }

  const logTail = createLogTail({
    filePath: path.join(target.path, 'logs', 'latest.log'),
    initialLines: 500,
    pollMs: 250,
    onRecords: ingestRecords,
  });

  try {
    fs.mkdirSync(dataDir, { recursive: true });
  } catch {
    // The action engine/audit layer will surface problems if the dir is unusable.
  }

  const actionEngine = createActionEngine({
    target,
    serverProps,
    masker,
    coordOwner,
    coordCache,
    dataDir,
    env,
  });

  const startedAt = new Date().toISOString();

  function activePointerPath() {
    return path.join(dataDir, `active-${target.slot}.json`);
  }

  function removeActivePointer() {
    try {
      const pointerPath = activePointerPath();
      const parsed = JSON.parse(fs.readFileSync(pointerPath, 'utf8'));
      if (parsed && parsed.pid === process.pid && parsed.startedAt === startedAt) {
        fs.unlinkSync(pointerPath);
      }
    } catch {
      // ignore
    }
  }

  async function writeActivePointer(portValue, urlValue) {
    try {
      try {
        fs.mkdirSync(dataDir, { recursive: true });
      } catch {
        // ignore
      }
      const pointerPath = activePointerPath();
      const payload = JSON.stringify({
        slot: target.slot,
        targetPath: target.path,
        port: portValue,
        pid: process.pid,
        startedAt,
        url: urlValue,
      });
      const tmpPath = path.join(
        dataDir,
        `active-${target.slot}.json.tmp.${process.pid}.${crypto.randomBytes(6).toString('hex')}`,
      );
      let written = false;
      for (let attempt = 0; attempt < 3 && !written; attempt += 1) {
        try {
          fs.writeFileSync(tmpPath, payload);
          fs.renameSync(tmpPath, pointerPath);
          written = true;
        } catch (e) {
          const code = e && e.code;
          if ((code === 'EPERM' || code === 'EACCES') && attempt < 2) {
            await new Promise((resolve) => setTimeout(resolve, 20));
            continue;
          }
          break;
        }
      }
      if (!written) {
        try {
          fs.unlinkSync(tmpPath);
        } catch {
          // ignore
        }
      }
    } catch {
      // 稼働ポインタの書き込み失敗で起動自体は失敗させない。
    }
  }

  http = createConsoleHttp({
    token,
    port: requestedPort,
    target,
    coordOwner,
    dataDir,
    version: VERSION,
    startedAt,
    stateCollector,
    actionEngine,
    digest,
    logBuffer,
    getLastLogAt: () => lastLogAt,
    masker,
    systemMetrics,
    onAfterAction: async () => {
      stateCollector.invalidate();
      coordCache.invalidate();
    },
  });

  let address;
  try {
    address = await http.listen(requestedPort, '127.0.0.1');
  } catch (e) {
    const code =
      e && typeof e.code === 'string' && e.code !== '' ? e.code : 'LISTEN_FAILED';
    throw codedError(code, code);
  }
  const effectivePort =
    address && typeof address === 'object' && typeof address.port === 'number'
      ? address.port
      : requestedPort;

  const url = tokenUrl(token, effectivePort);
  await writeActivePointer(effectivePort, url);

  // listen 成功後に system-metrics のタイマーを開始する（注入フェイクも同様）。
  try {
    systemMetrics?.start?.();
  } catch (e) {
    logSystemMetricsHookFailure(e);
  }

  logTail.start();

  console.log(
    `[fugu-server-console] target=${target.slot} (${target.path}) port=${effectivePort} coordOwner=${
      coordOwner ? coordOwner : 'なし'
    }`,
  );
  console.log(`[fugu-server-console] URL: ${url}`);

  if (open && process.platform === 'win32') {
    try {
      const child = spawn('cmd.exe', ['/c', 'start', '', url], {
        shell: false,
        detached: true,
        stdio: 'ignore',
      });
      if (child && typeof child.unref === 'function') child.unref();
      if (child) child.on('error', () => {});
    } catch {
      // Opening the browser is best-effort.
    }
  }

  let closed = false;
  async function close() {
    if (closed) return;
    closed = true;
    removeActivePointer();
    // http.close() より前に system-metrics を止める（実行中の計測を先に中断する）。
    try {
      systemMetrics?.stop?.();
    } catch (e) {
      logSystemMetricsHookFailure(e);
    }
    try {
      logTail.stop();
    } catch {
      // ignore
    }
    try {
      // http.close 内で新規受付停止 → SSE 終了 → 実行中アクション完了待ち（最大 260 秒。
      // server-restart 最悪ケース ≒220 秒＋余裕）→ ソケット破棄・サーバー close の順に終了する。
      await http.close(CLOSE_ACTION_TIMEOUT_MS);
    } catch {
      // ignore
    }
  }

  return {
    http,
    server: http.server,
    port: effectivePort,
    token,
    url,
    target,
    coordCache,
    systemMetrics,
    stateCollector,
    actionEngine,
    digest,
    logBuffer,
    logTail,
    masker,
    dataDir,
    startedAt,
    maxLogBuffer,
    activeActionCount: () => http.activeActionCount(),
    waitForIdle: (timeoutMs) => http.waitForIdle(timeoutMs),
    getLastLogAt: () => lastLogAt,
    close,
  };
}

/**
 * SIGINT/SIGTERM の graceful shutdown ハンドラを作成する。
 * 1 回目: 実行中アクションの完了を待って exit 0。
 * 2 回目: 完了待ちを中断して即 exit 130（強制終了）。終了中フラグで SIGINT/SIGTERM を共通に数える。
 */
export function createShutdownHandler({ close, exit, log } = {}) {
  const doExit = typeof exit === 'function' ? exit : (code) => process.exit(code);
  const doLog = typeof log === 'function' ? log : (msg) => console.log(msg);
  let shuttingDown = false;
  let forced = false;
  return async function shutdown() {
    if (shuttingDown) {
      forced = true;
      try {
        doLog('[fugu-server-console] 終了処理中に再シグナルを受信しました。強制終了します');
      } catch {
        // ignore
      }
      doExit(130);
      return;
    }
    shuttingDown = true;
    try {
      doLog('[fugu-server-console] 終了処理を開始します（実行中アクションの完了を待っています）');
    } catch {
      // ignore
    }
    try {
      if (typeof close === 'function') await close();
    } catch {
      // ignore
    }
    if (!forced) doExit(0);
  };
}

async function main(argv) {
  let parsed;
  try {
    parsed = parseArgs(argv);
  } catch (e) {
    console.error(usageText());
    process.exit(2);
    return;
  }

  if (parsed.help) {
    console.log(usageText());
    return;
  }

  let started;
  try {
    started = await startConsoleServer({
      target: parsed.target,
      coordOwner: parsed.coordOwner ?? null,
      port: parsed.port,
      maxLogBuffer: parsed.maxLogBuffer,
      open: parsed.open,
      dataDir: parsed.dataDir ?? defaultDataDir(process.env),
    });
  } catch (e) {
    const code =
      e && typeof e.code === 'string' && e.code !== '' ? e.code : 'INTERNAL';
    if (
      code === 'TARGET_REFUSED' ||
      code === 'TARGET_MISMATCH' ||
      code === 'COORD_UNAVAILABLE'
    ) {
      const message =
        e && typeof e.message === 'string' && e.message && e.message !== code
          ? e.message
          : '';
      console.error(
        `[fugu-server-console] 起動拒否: ${code}${message ? ` ${message}` : ''}`,
      );
    } else if (code === 'EADDRINUSE' || code === 'LISTEN_FAILED') {
      console.error(
        `[fugu-server-console] 起動失敗: ${code} port=${parsed.port} （ポートが使用中の場合は --port で変更してください）`,
      );
    } else {
      console.error(`[fugu-server-console] 起動拒否: ${code}`);
    }
    process.exit(1);
    return;
  }

  // 1 回目: graceful（実行中アクション完了待ち）、2 回目: 強制終了 exit 130。
  const shutdown = createShutdownHandler({
    close: () => started.close(),
  });
  process.on('SIGINT', () => {
    void shutdown();
  });
  process.on('SIGTERM', () => {
    void shutdown();
  });
  process.on('SIGHUP', () => {
    void shutdown();
  });
  process.once('exit', () => {
    try {
      const pointerPath = path.join(started.dataDir, `active-${started.target.slot}.json`);
      const parsed = JSON.parse(fs.readFileSync(pointerPath, 'utf8'));
      if (parsed && parsed.pid === process.pid && parsed.startedAt === started.startedAt) {
        fs.unlinkSync(pointerPath);
      }
    } catch {
      // ignore
    }
  });
  process.on('uncaughtException', (err) => {
    const code = err && typeof err.code === 'string' && err.code ? err.code : 'INTERNAL';
    console.error(`[fugu-server-console] fatal: ${code}`);
    void (async () => {
      try {
        await started.close();
      } catch {
        // ignore
      }
      process.exit(1);
    })();
  });
  process.on('unhandledRejection', (err) => {
    const code = err && typeof err.code === 'string' && err.code ? err.code : 'INTERNAL';
    console.error(`[fugu-server-console] fatal: ${code}`);
  });
}

export function isDirectRun() {
  try {
    if (!process.argv[1]) return false;
    const invoked = pathToFileURL(path.resolve(process.argv[1])).href;
    return invoked === import.meta.url;
  } catch {
    return false;
  }
}

if (isDirectRun()) {
  main(process.argv.slice(2)).catch((err) => {
    const code = err && typeof err.code === 'string' && err.code ? err.code : 'INTERNAL';
    console.error(`[fugu-server-console] fatal: ${code}`);
    process.exit(1);
  });
}
