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
      { timeout: 2000, windowsHide: true },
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

export function createStateCollector({
  target,
  serverProps,
  masker,
  getCoordStatus,
  env = process.env,
  cacheMs = 5000,
  coordCacheMs = 30000,
  rconFactory = createRconClient,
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
      effectiveServerPort ? lookupPidByPort(effectiveServerPort) : Promise.resolve(null),
    ]);

    // 実仕様は <target>/<level-name>/session.lock（start-all.ps1 Test-ServerWorldLocked と同解決）。
    // level-name が props にあればそれを（不正値は world へ倒す）、無ければ既定 world。
    function resolveLevelName() {
      const raw = props?.['level-name'] ?? props?.levelName ?? target?.levelName;
      if (raw === undefined || raw === null) return 'world';
      const v = String(raw).trim();
      if (!/^[A-Za-z0-9._-]+$/.test(v) || v === '.' || v === '..' || v.includes('..')) return 'world';
      return v;
    }

    let sessionLock = false;
    let sessionLockAt = null;
    if (target?.path) {
      try {
        const st = fs.statSync(path.join(target.path, resolveLevelName(), 'session.lock'));
        sessionLock = true;
        sessionLockAt = st.mtime.toISOString();
      } catch {
        sessionLock = false;
        sessionLockAt = null;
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
            tps = applyMask(tpsResp).slice(0, 200);
          } else {
            tps = null;
          }
        } catch {
          tps = null;
        }
        rconState = { enabled: true, ok: true, error: null };
      } catch (err) {
        const message = err && typeof err.message === 'string' && err.message !== ''
          ? err.message
          : 'RCON unavailable';
        rconState = { enabled: true, ok: false, error: applyMask(message) };
        players = { online: null, max: null, names: [] };
        tps = null;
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
    const coordRaw = await fetchCoordRaw();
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
