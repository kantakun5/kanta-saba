import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const ALLOWED_ENV_KEYS = ['SystemRoot', 'windir', 'PATH', 'TEMP', 'TMP'];
const MAX_PS_OUTPUT_BYTES = 1024 * 1024;
const MAX_LHM_RESPONSE_BYTES = 1024 * 1024;
const MAX_LHM_JSON_DEPTH = 32;
const NOTE_DEMAND_MIN_INTERVAL_MS = 1000;
const PS_EXIT_GRACE_MS = 300;
const LHM_FALLBACK_MARGIN_MS = 200;
const LHM_FALLBACK_MIN_MS = 200;

// 固定スクリプト。PID は埋め込まず $env:FUGU_METRICS_PID を実行時に検証する。
const POWERSHELL_SCRIPT = `$ProgressPreference = 'SilentlyContinue'
$ErrorActionPreference = 'Continue'
$result = [ordered]@{ memory = $null; disk = $null; network = $null; process = $null; lhmSensors = $null }
try {
  $m = Get-CimInstance Win32_PerfFormattedData_PerfOS_Memory -ErrorAction Stop | Select-Object -First 1
  if ($null -ne $m) {
    $result.memory = @{
      CommittedBytes = $m.CommittedBytes
      CommitLimit = $m.CommitLimit
      PercentCommittedBytesInUse = $m.PercentCommittedBytesInUse
      AvailableMBytes = $m.AvailableMBytes
      CacheBytes = $m.CacheBytes
      PagesPerSec = $m.PagesPerSec
      PageReadsPerSec = $m.PageReadsPerSec
      PageWritesPerSec = $m.PageWritesPerSec
    }
  }
} catch { $result.memory = $null }
try {
  $d = Get-CimInstance Win32_PerfFormattedData_PerfDisk_PhysicalDisk -ErrorAction Stop | Where-Object { $_.Name -eq '_Total' } | Select-Object -First 1
  if ($null -ne $d) {
    $result.disk = @{
      DiskReadBytesPerSec = $d.DiskReadBytesPerSec
      DiskWriteBytesPerSec = $d.DiskWriteBytesPerSec
    }
  }
} catch { $result.disk = $null }
try {
  $nets = @(Get-CimInstance Win32_PerfFormattedData_Tcpip_NetworkInterface -ErrorAction Stop | Where-Object { $_.Name -notmatch 'Loopback|isatap|Teredo|Pseudo' })
  if ($nets.Count -gt 0) {
    $rx = 0.0
    $tx = 0.0
    foreach ($n in $nets) {
      $rx += [double]$n.BytesReceivedPerSec
      $tx += [double]$n.BytesSentPerSec
    }
    $result.network = @{ BytesReceivedPerSec = $rx; BytesSentPerSec = $tx }
  }
} catch { $result.network = $null }
try {
  $pidText = $env:FUGU_METRICS_PID
  if ($pidText -match '^\\d+$') {
    $p = Get-Process -Id ([int]$pidText) -ErrorAction Stop
    $result.process = @{
      Id = [int]$p.Id
      WorkingSet64 = $p.WorkingSet64
      PrivateMemorySize64 = $p.PrivateMemorySize64
      CPU = [double]$p.CPU
    }
  }
} catch { $result.process = $null }
try {
  $sensors = @(Get-CimInstance -Namespace 'root\\LibreHardwareMonitor' -ClassName Sensor -ErrorAction Stop | Where-Object { $_.SensorType -eq 'Temperature' } | Select-Object Name, SensorType, Value)
  $result.lhmSensors = @($sensors | ForEach-Object { @{ Name = [string]$_.Name; SensorType = [string]$_.SensorType; Value = [double]$_.Value } })
} catch { $result.lhmSensors = $null }
$result | ConvertTo-Json -Compress -Depth 5`;

function toFiniteNumber(value) {
  if (typeof value === 'number') {
    return Number.isFinite(value) ? value : null;
  }
  if (typeof value === 'bigint') {
    const n = Number(value);
    return Number.isFinite(n) ? n : null;
  }
  if (typeof value === 'string') {
    const text = value.trim();
    if (!/^[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?$/.test(text)) {
      return null;
    }
    const n = Number(text);
    return Number.isFinite(n) ? n : null;
  }
  return null;
}

function round1(value) {
  if (value === null || value === undefined) {
    return null;
  }
  const n = toFiniteNumber(value);
  if (n === null) {
    return null;
  }
  return Math.round(n * 10) / 10;
}

function clampPercent(value) {
  const n = toFiniteNumber(value);
  if (n === null) {
    return null;
  }
  return round1(Math.min(100, Math.max(0, n)));
}

function bytesOrNull(value) {
  const n = toFiniteNumber(value);
  if (n === null) {
    return null;
  }
  return Math.round(Math.max(0, n));
}

function intOrNull(value) {
  const n = toFiniteNumber(value);
  if (n === null) {
    return null;
  }
  return Math.round(n);
}

function rateOrNull(value) {
  const n = toFiniteNumber(value);
  if (n === null) {
    return null;
  }
  return round1(Math.max(0, n));
}

function pick(obj, keys) {
  if (!obj || typeof obj !== 'object') {
    return undefined;
  }
  for (const key of keys) {
    if (Object.prototype.hasOwnProperty.call(obj, key) && obj[key] !== undefined) {
      return obj[key];
    }
  }
  return undefined;
}

function validatePid(value) {
  if (value === null || value === undefined) {
    return null;
  }
  if (typeof value === 'number') {
    return Number.isInteger(value) && value > 0 ? value : null;
  }
  if (typeof value === 'string') {
    const text = value.trim();
    if (!/^\d+$/.test(text)) {
      return null;
    }
    const n = Number(text);
    return Number.isInteger(n) && n > 0 ? n : null;
  }
  return null;
}

function validTempValue(value) {
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    return null;
  }
  if (value < -40 || value > 150) {
    return null;
  }
  return value;
}

function parseTempNumber(value) {
  if (typeof value === 'number') {
    return Number.isFinite(value) ? value : Number.NaN;
  }
  if (typeof value !== 'string') {
    return Number.NaN;
  }
  const text = value.trim();
  if (/^[+-]?(?:\d+(?:\.\d*)?|\.\d+)$/.test(text)) {
    return Number(text);
  }
  const celsius = /^([+-]?(?:\d+(?:\.\d*)?|\.\d+))\s*°C$/.exec(text);
  if (celsius) {
    return Number(celsius[1]);
  }
  return Number.NaN;
}

function sensorTempValue(sensor) {
  if (
    sensor &&
    typeof sensor === 'object' &&
    Object.prototype.hasOwnProperty.call(sensor, 'RawValue')
  ) {
    const raw = parseTempNumber(sensor.RawValue);
    if (Number.isFinite(raw)) {
      return raw;
    }
  }
  return parseTempNumber(sensor?.Value);
}

export function classifyTemps(sensors) {
  const empty = { cpuC: null, cpuPackageC: null, gpuC: null, motherboardC: null };
  if (!Array.isArray(sensors)) {
    return empty;
  }
  const candidates = [];
  for (const sensor of sensors) {
    if (!sensor || typeof sensor !== 'object') {
      continue;
    }
    const sensorType =
      sensor.SensorType !== undefined && sensor.SensorType !== null
        ? sensor.SensorType
        : sensor.Type;
    if (sensorType !== undefined && sensorType !== null) {
      if (String(sensorType).toLowerCase() !== 'temperature') {
        continue;
      }
    }
    const rawName =
      typeof sensor.Text === 'string' && sensor.Text.trim()
        ? sensor.Text
        : typeof sensor.Name === 'string'
          ? sensor.Name
          : '';
    const name = rawName.trim();
    if (!name) {
      continue;
    }
    const value = validTempValue(sensorTempValue(sensor));
    if (value === null) {
      continue;
    }
    candidates.push({ name, value: Math.round(value * 10) / 10 });
  }

  const isGpuName = (name) => /gpu/i.test(name);
  const isSocketName = (name) => /socket/i.test(name);
  const isCcdName = (name) => /ccd/i.test(name);
  const packageRe = /package|tctl|tdie/i;
  const cpuRe = /core max|core average|cores average|cpu core|cpu\b/i;
  const gpuRe = /gpu/i;
  // GPU VR SoC 等の電圧レギュレータ系は GPU コア温度として採用しない。
  const gpuExcludeRe =
    /hot ?spot|hotspot|memory|fan|clock|load|power|vram|junction|vr ?soc|vrm/i;
  const motherboardRe = /motherboard|mainboard|chipboard|system/i;

  // CCD (Tdie) は Package ではなく CPU 本体が無い場合の補助としてのみ扱う。
  const packageSensor = candidates.find(
    (c) =>
      packageRe.test(c.name) &&
      !isGpuName(c.name) &&
      !isSocketName(c.name) &&
      !isCcdName(c.name),
  );
  const cpuSensor = candidates.find(
    (c) =>
      cpuRe.test(c.name) &&
      !isGpuName(c.name) &&
      !isSocketName(c.name) &&
      !isCcdName(c.name),
  );
  const ccdSensor = candidates.find((c) => isCcdName(c.name) && !isGpuName(c.name));
  // 除外語を含む GPU センサー（Hot Spot/Memory 等）は採用しない。フォールバックもしない。
  const gpuSensor = candidates.find((c) => gpuRe.test(c.name) && !gpuExcludeRe.test(c.name));
  const motherboardSensor = candidates.find(
    (c) => motherboardRe.test(c.name) && !/cpu|gpu/i.test(c.name),
  );

  const cpuPackageC = packageSensor ? packageSensor.value : null;
  const cpuC = packageSensor
    ? packageSensor.value
    : cpuSensor
      ? cpuSensor.value
      : ccdSensor
        ? ccdSensor.value
        : null;
  return {
    cpuC,
    cpuPackageC,
    gpuC: gpuSensor ? gpuSensor.value : null,
    motherboardC: motherboardSensor ? motherboardSensor.value : null,
  };
}

function exceedsDepth(value, maxDepth = MAX_LHM_JSON_DEPTH) {
  const stack = [[value, 1]];
  while (stack.length > 0) {
    const [node, depth] = stack.pop();
    if (Array.isArray(node)) {
      if (depth > maxDepth) {
        return true;
      }
      for (const child of node) {
        stack.push([child, depth + 1]);
      }
    } else if (node && typeof node === 'object') {
      if (depth > maxDepth) {
        return true;
      }
      for (const child of Object.values(node)) {
        stack.push([child, depth + 1]);
      }
    }
  }
  return false;
}

function extractHttpTempValue(node) {
  const raw = parseTempNumber(node?.RawValue);
  if (Number.isFinite(raw)) {
    return raw;
  }
  const value = parseTempNumber(node?.Value);
  if (Number.isFinite(value)) {
    return value;
  }
  return Number.NaN;
}

function collectHttpTempSensors(root) {
  const sensors = [];
  const stack = [root];
  while (stack.length > 0) {
    const node = stack.pop();
    if (Array.isArray(node)) {
      for (const child of node) {
        stack.push(child);
      }
      continue;
    }
    if (!node || typeof node !== 'object') {
      continue;
    }
    if (node.Type === 'Temperature') {
      const textName = typeof node.Text === 'string' ? node.Text : '';
      const fallbackName = typeof node.Name === 'string' ? node.Name : '';
      sensors.push({
        Name: textName.trim() ? textName : fallbackName,
        SensorType: 'Temperature',
        Value: extractHttpTempValue(node),
      });
    }
    for (const child of Object.values(node)) {
      stack.push(child);
    }
  }
  return sensors;
}

function extractJsonObject(text) {
  if (typeof text !== 'string' || !text.trim()) {
    return null;
  }
  const cleaned = text.replace(/^\uFEFF/, '');
  const lines = cleaned.split(/\r?\n/);
  for (let i = lines.length - 1; i >= 0; i -= 1) {
    const line = lines[i].trim();
    if (!line.startsWith('{')) {
      continue;
    }
    try {
      const parsed = JSON.parse(line);
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        return parsed;
      }
    } catch {
      // 次の行/部分抽出を試す
    }
  }
  const first = cleaned.indexOf('{');
  const last = cleaned.lastIndexOf('}');
  if (first >= 0 && last > first) {
    try {
      const parsed = JSON.parse(cleaned.slice(first, last + 1));
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        return parsed;
      }
    } catch {
      return null;
    }
  }
  return null;
}

function cloneSnapshot(snapshot) {
  try {
    if (typeof structuredClone === 'function') {
      return structuredClone(snapshot);
    }
  } catch {
    // JSON 複製へフォールバック
  }
  return JSON.parse(JSON.stringify(snapshot));
}

function unavailableTemps(errorCode) {
  return {
    available: false,
    source: 'none',
    cpuC: null,
    cpuPackageC: null,
    gpuC: null,
    motherboardC: null,
    errorCode,
  };
}

function categorizeFetchError(err) {
  if (err && typeof err === 'object' && err.isLhmInvalid) {
    return 'invalid';
  }
  const message = String((err && err.message) || err || '');
  const name = String((err && err.name) || '');
  // undici の redirect 拒否は TypeError('fetch failed', { cause: Error('unexpected redirect status code') })
  const cause = err?.cause;
  const causeMessage =
    cause && typeof cause === 'object' ? String(cause.message || '') : cause ? String(cause) : '';
  const causeCode = cause && typeof cause === 'object' ? String(cause.code || '') : '';
  if (/redirect/i.test(message) || /redirect/i.test(causeMessage) || /redirect/i.test(causeCode)) {
    return 'invalid';
  }
  if (name === 'AbortError' || name === 'TimeoutError') {
    return 'not-running';
  }
  const codes = [err?.code, err?.cause?.code];
  const networkCodes = new Set([
    'ECONNREFUSED',
    'ECONNRESET',
    'ENOTFOUND',
    'ETIMEDOUT',
    'EHOSTUNREACH',
    'ENETUNREACH',
    'EAI_AGAIN',
    'UND_ERR_CONNECT_TIMEOUT',
    'UND_ERR_SOCKET',
  ]);
  if (codes.some((c) => networkCodes.has(String(c)))) {
    return 'not-running';
  }
  if (/ECONNREFUSED|ENOTFOUND|ETIMEDOUT|ECONNRESET|EHOSTUNREACH|ENETUNREACH|fetch failed|network|timeout|timed out|aborted|connect/i.test(message)) {
    return 'not-running';
  }
  if (/invalid|parse|json/i.test(message)) {
    return 'invalid';
  }
  return 'not-running';
}

export function createSystemMetrics({
  env = process.env,
  targetRoot = null,
  intervalMs = 5000,
  maxHistoryPoints = 60,
  powershellTimeoutMs = 3500,
  lhmHttpUrl = 'http://127.0.0.1:8085/data.json',
  lhmHttpTimeoutMs = 1000,
  demandTtlMs = 30000,
  noteDemandMinIntervalMs = NOTE_DEMAND_MIN_INTERVAL_MS,
  now = () => Date.now(),
  spawnImpl,
  osModule = os,
  fsModule = fs,
  fetchImpl = globalThis.fetch,
} = {}) {
  const spawnFn = typeof spawnImpl === 'function' ? spawnImpl : spawn;
  const intervalClamped = (() => {
    const n = toFiniteNumber(intervalMs);
    if (n === null) {
      return 5000;
    }
    return Math.round(Math.min(60000, Math.max(500, n)));
  })();
  const psTimeoutMs = (() => {
    // 100〜min(4000, interval-100) にクランプし、interval 内に収める。
    const upper = Math.min(4000, Math.max(100, intervalClamped - 100));
    const n = toFiniteNumber(powershellTimeoutMs);
    const raw = n !== null && n > 0 ? n : 3500;
    return Math.round(Math.min(upper, Math.max(100, raw)));
  })();
  const httpTimeoutMs = (() => {
    const n = toFiniteNumber(lhmHttpTimeoutMs);
    const raw = n !== null && n >= 0 ? n : 1000;
    return Math.round(Math.min(1000, Math.max(100, raw)));
  })();
  const demandTtl = (() => {
    const n = toFiniteNumber(demandTtlMs);
    return n !== null && n >= 0 ? n : 30000;
  })();
  const noteDemandMinInterval = (() => {
    const n = toFiniteNumber(noteDemandMinIntervalMs);
    return n !== null && n >= 0 ? Math.round(n) : NOTE_DEMAND_MIN_INTERVAL_MS;
  })();
  const maxHistory = (() => {
    const n = toFiniteNumber(maxHistoryPoints);
    if (n === null) {
      return 60;
    }
    return Math.round(Math.min(360, Math.max(1, n)));
  })();

  let timer = null;
  let stopped = false;
  let lastDemandAt = -Infinity;
  let lastAttemptAt = -Infinity;
  let lastSnapshot = null;
  let lastSuccessfulSampleMs = -Infinity;
  let inFlight = null;
  let prevCpuTimes = null;
  let prevProcess = null;
  let counterPrimed = false;
  let serverPid = null;
  let currentChild = null;
  let currentPsCancel = null;
  let currentFetchController = null;
  let historyPoints = [];

  function safeNowValue() {
    try {
      const v = toFiniteNumber(now());
      return v !== null ? v : Date.now();
    } catch {
      return Date.now();
    }
  }

  function historySnapshot() {
    return historyPoints.map((point) => ({
      at: point.at,
      cpuPercent: point.cpuPercent,
      memoryPercent: point.memoryPercent,
    }));
  }

  function appendHistoryPoint(point) {
    historyPoints.push(point);
    while (historyPoints.length > maxHistory) {
      historyPoints.shift();
    }
  }

  function safeCpus() {
    try {
      if (osModule && typeof osModule.cpus === 'function') {
        const value = osModule.cpus();
        if (Array.isArray(value)) {
          return value;
        }
      }
    } catch {
      // 空として扱う
    }
    return [];
  }

  function safeOsNumber(methodName) {
    try {
      if (osModule && typeof osModule[methodName] === 'function') {
        return toFiniteNumber(osModule[methodName]());
      }
    } catch {
      return null;
    }
    return null;
  }

  function buildCpu(currentCpus) {
    const cores = currentCpus.length;
    let model = null;
    if (cores > 0 && typeof currentCpus[0]?.model === 'string') {
      const text = currentCpus[0].model.trim();
      model = text ? text : null;
    }
    const currentTimes = currentCpus.map((cpu) => {
      const times = cpu && typeof cpu === 'object' && cpu.times && typeof cpu.times === 'object' ? cpu.times : {};
      const user = toFiniteNumber(times.user) ?? 0;
      const nice = toFiniteNumber(times.nice) ?? 0;
      const sys = toFiniteNumber(times.sys) ?? 0;
      const irq = toFiniteNumber(times.irq) ?? 0;
      const idle = toFiniteNumber(times.idle) ?? 0;
      const busy = Math.max(0, user + nice + sys + irq);
      const total = busy + Math.max(0, idle);
      return { busy, total };
    });

    let usagePercent = 0;
    let perCore = currentTimes.map(() => 0);

    if (prevCpuTimes && prevCpuTimes.length > 0 && cores > 0) {
      let busyDeltaSum = 0;
      let totalDeltaSum = 0;
      perCore = currentTimes.map((current, index) => {
        const prev = prevCpuTimes[index];
        if (!prev) {
          return 0;
        }
        const busyDelta = current.busy - prev.busy;
        const totalDelta = current.total - prev.total;
        busyDeltaSum += busyDelta;
        totalDeltaSum += totalDelta;
        if (totalDelta <= 0) {
          return 0;
        }
        return clampPercent((busyDelta / totalDelta) * 100) ?? 0;
      });
      usagePercent = totalDeltaSum > 0 ? clampPercent((busyDeltaSum / totalDeltaSum) * 100) ?? 0 : 0;
    }

    prevCpuTimes = currentTimes;
    return { model, cores, usagePercent: usagePercent ?? 0, perCore };
  }

  function statfsInfo() {
    const empty = { freeBytes: null, totalBytes: null, usedPercent: null };
    if (targetRoot === null || targetRoot === undefined || String(targetRoot) === '') {
      return empty;
    }
    try {
      if (!fsModule || typeof fsModule.statfsSync !== 'function') {
        return empty;
      }
      const root = path.parse(path.resolve(String(targetRoot))).root;
      const stats = fsModule.statfsSync(root);
      if (!stats || typeof stats !== 'object') {
        return empty;
      }
      const bsize = toFiniteNumber(stats.bsize);
      const blocks = toFiniteNumber(stats.blocks);
      const bavail = toFiniteNumber(stats.bavail ?? stats.bfree);
      if (bsize === null || blocks === null || bavail === null) {
        return empty;
      }
      const totalBytes = Math.round(Math.max(0, blocks * bsize));
      const freeBytes = Math.round(Math.max(0, bavail * bsize));
      if (!Number.isFinite(totalBytes) || !Number.isFinite(freeBytes)) {
        return empty;
      }
      return {
        freeBytes,
        totalBytes,
        usedPercent: totalBytes > 0 ? clampPercent((1 - freeBytes / totalBytes) * 100) : null,
      };
    } catch {
      return empty;
    }
  }

  function buildChildEnv() {
    const childEnv = {};
    const source = env && typeof env === 'object' ? env : {};
    const sourceKeys = Object.keys(source);
    for (const key of ALLOWED_ENV_KEYS) {
      const actual = sourceKeys.find((k) => k.toLowerCase() === key.toLowerCase());
      if (actual !== undefined && source[actual] !== null && source[actual] !== undefined) {
        childEnv[key] = String(source[actual]);
      }
    }
    childEnv.FUGU_METRICS_PID =
      serverPid !== null && /^\d+$/.test(String(serverPid)) ? String(serverPid) : '';
    return childEnv;
  }

  function executePowerShell() {
    return new Promise((resolve) => {
      let settled = false;
      let child = null;
      let timeoutTimer = null;
      let exitTimer = null;
      const chunks = [];
      let outputBytes = 0;

      const settle = (result) => {
        if (settled) {
          return;
        }
        settled = true;
        if (timeoutTimer) {
          clearTimeout(timeoutTimer);
        }
        if (exitTimer) {
          clearTimeout(exitTimer);
        }
        if (currentChild === child) {
          currentChild = null;
        }
        if (currentPsCancel === cancelFn) {
          currentPsCancel = null;
        }
        resolve(result);
      };

      const handleExit = (code) => {
        if (code !== null && code !== undefined && code !== 0) {
          settle({ ok: false });
          return;
        }
        let text = '';
        for (const chunk of chunks) {
          text += typeof chunk === 'string' ? chunk : String(chunk);
        }
        const data = extractJsonObject(text);
        settle(data ? { ok: true, data } : { ok: false });
      };

      const cancelFn = () => {
        try {
          if (child && typeof child.kill === 'function') {
            child.kill();
          }
        } catch {
          // ignore
        }
        settle({ ok: false });
      };

      timeoutTimer = setTimeout(() => {
        try {
          if (child && typeof child.kill === 'function') {
            child.kill();
          }
        } catch {
          // ignore
        }
        settle({ ok: false });
      }, psTimeoutMs);

      try {
        child = spawnFn(
          'powershell.exe',
          ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-Command', POWERSHELL_SCRIPT],
          { shell: false, windowsHide: true, env: buildChildEnv() },
        );
      } catch {
        settle({ ok: false });
        return;
      }

      currentChild = child;
      currentPsCancel = cancelFn;

      if (!child || typeof child.on !== 'function') {
        settle({ ok: false });
        return;
      }

      try {
        if (child.stdout && typeof child.stdout.on === 'function') {
          child.stdout.on('data', (chunk) => {
            const text = Buffer.isBuffer(chunk) ? chunk.toString('utf8') : String(chunk);
            outputBytes += Buffer.byteLength(text, 'utf8');
            if (outputBytes > MAX_PS_OUTPUT_BYTES) {
              try {
                if (typeof child.kill === 'function') {
                  child.kill();
                }
              } catch {
                // ignore
              }
              settle({ ok: false });
              return;
            }
            chunks.push(text);
          });
        }
        if (child.stderr && typeof child.stderr.on === 'function') {
          child.stderr.on('data', () => {
            // 秘密・例外本文を返さないため破棄する（パイプ詰まり防止にのみ消費）。
          });
        }
      } catch {
        settle({ ok: false });
        return;
      }

      child.on('error', () => {
        settle({ ok: false });
      });
      child.on('close', (code) => {
        handleExit(code);
      });
      child.on('exit', (code) => {
        if (exitTimer) {
          return;
        }
        // close が来ないモック向けの猶予。実子プロセスは通常 close で先に解決する。
        // stdout 取りこぼし対策として close 待ちを優先し、猶予は 300ms とする。
        exitTimer = setTimeout(() => {
          handleExit(code);
        }, PS_EXIT_GRACE_MS);
      });
    });
  }

  async function withAbort(promise, signal) {
    if (!signal || typeof signal.addEventListener !== 'function') {
      return await promise;
    }
    if (signal.aborted) {
      const err = new Error('aborted');
      err.name = 'AbortError';
      throw err;
    }
    return await new Promise((resolve, reject) => {
      let done = false;
      const onAbort = () => {
        if (done) {
          return;
        }
        done = true;
        const err = new Error('aborted');
        err.name = 'AbortError';
        reject(err);
      };
      signal.addEventListener('abort', onAbort, { once: true });
      Promise.resolve(promise).then(
        (value) => {
          if (done) {
            return;
          }
          done = true;
          try {
            signal.removeEventListener?.('abort', onAbort);
          } catch {
            // ignore
          }
          resolve(value);
        },
        (err) => {
          if (done) {
            return;
          }
          done = true;
          try {
            signal.removeEventListener?.('abort', onAbort);
          } catch {
            // ignore
          }
          reject(err);
        },
      );
    });
  }

  function contentLengthOf(response) {
    try {
      const headers = response.headers;
      if (!headers) {
        return null;
      }
      if (typeof headers.get === 'function') {
        const value = headers.get('content-length') ?? headers.get('Content-Length');
        return toFiniteNumber(value);
      }
      if (typeof headers === 'object') {
        for (const key of Object.keys(headers)) {
          if (key.toLowerCase() === 'content-length') {
            return toFiniteNumber(headers[key]);
          }
        }
      }
    } catch {
      return null;
    }
    return null;
  }

  async function fetchLhmViaHttp(timeoutOverrideMs = null) {
    const overrideMs = toFiniteNumber(timeoutOverrideMs);
    const effectiveHttpTimeoutMs =
      overrideMs !== null && overrideMs >= 0
        ? Math.min(httpTimeoutMs, Math.round(overrideMs))
        : httpTimeoutMs;
    let url;
    try {
      url = new URL(String(lhmHttpUrl));
    } catch {
      return { kind: 'invalid' };
    }
    if (url.hostname !== '127.0.0.1' || (url.protocol !== 'http:' && url.protocol !== 'https:')) {
      return { kind: 'invalid' };
    }
    if (typeof fetchImpl !== 'function') {
      return { kind: 'not-running' };
    }

    const controller = new AbortController();
    currentFetchController = controller;
    let timeoutSignal = null;
    try {
      if (typeof AbortSignal !== 'undefined' && typeof AbortSignal.timeout === 'function') {
        timeoutSignal = AbortSignal.timeout(effectiveHttpTimeoutMs);
      }
    } catch {
      timeoutSignal = null;
    }
    let signal = controller.signal;
    try {
      if (timeoutSignal && typeof AbortSignal !== 'undefined' && typeof AbortSignal.any === 'function') {
        signal = AbortSignal.any([timeoutSignal, controller.signal]);
      } else if (timeoutSignal) {
        signal = timeoutSignal;
      }
    } catch {
      signal = controller.signal;
    }
    const manualTimer = setTimeout(() => {
      try {
        controller.abort();
      } catch {
        // ignore
      }
    }, effectiveHttpTimeoutMs);

    try {
      const response = await withAbort(
        Promise.resolve().then(() => fetchImpl(url.toString(), { redirect: 'error', signal })),
        signal,
      );
      if (!response || typeof response !== 'object') {
        return { kind: 'invalid' };
      }
      const status = toFiniteNumber(response.status);
      if (response.ok === false || (status !== null && (status < 200 || status >= 300))) {
        return { kind: 'invalid' };
      }
      const contentLength = contentLengthOf(response);
      if (contentLength !== null && contentLength > MAX_LHM_RESPONSE_BYTES) {
        return { kind: 'invalid' };
      }

      let parsed;
      const body = response.body;
      const bodyIsStream =
        body &&
        (typeof body.getReader === 'function' ||
          (typeof body === 'object' && typeof body[Symbol.asyncIterator] === 'function'));
      if (bodyIsStream) {
        // 1MB 上限をストリーム読みで強制する（text() の後判定ではメモリを抑えられない）。
        const chunks = [];
        let totalBytes = 0;
        let exceeded = false;
        const toBuffer = (chunk) => {
          if (typeof chunk === 'string') {
            return Buffer.from(chunk, 'utf8');
          }
          if (chunk instanceof Uint8Array) {
            return Buffer.from(chunk);
          }
          if (ArrayBuffer.isView(chunk)) {
            return Buffer.from(chunk.buffer, chunk.byteOffset, chunk.byteLength);
          }
          if (chunk instanceof ArrayBuffer) {
            return Buffer.from(chunk);
          }
          return Buffer.from(String(chunk), 'utf8');
        };
        if (typeof body.getReader === 'function') {
          let reader = null;
          try {
            reader = body.getReader();
            for (;;) {
              // eslint-disable-next-line no-await-in-loop
              const { done, value } = await withAbort(reader.read(), signal);
              if (done) {
                break;
              }
              if (value === undefined || value === null) {
                continue;
              }
              const buf = toBuffer(value);
              totalBytes += buf.byteLength;
              if (totalBytes > MAX_LHM_RESPONSE_BYTES) {
                exceeded = true;
                try {
                  await reader.cancel();
                } catch {
                  // ignore
                }
                try {
                  controller.abort();
                } catch {
                  // ignore
                }
                break;
              }
              chunks.push(buf);
            }
          } finally {
            try {
              reader?.releaseLock?.();
            } catch {
              // ignore
            }
          }
        } else {
          for await (const chunk of body) {
            if (chunk === undefined || chunk === null) {
              continue;
            }
            const buf = toBuffer(chunk);
            totalBytes += buf.byteLength;
            if (totalBytes > MAX_LHM_RESPONSE_BYTES) {
              exceeded = true;
              try {
                await body.cancel?.();
              } catch {
                // ignore
              }
              try {
                controller.abort();
              } catch {
                // ignore
              }
              break;
            }
            chunks.push(buf);
          }
        }
        if (exceeded) {
          return { kind: 'invalid' };
        }
        try {
          parsed = JSON.parse(Buffer.concat(chunks).toString('utf8'));
        } catch {
          return { kind: 'invalid' };
        }
      } else if (typeof response.text === 'function') {
        const text = await withAbort(response.text(), signal);
        if (typeof text === 'string') {
          const byteLength =
            typeof Buffer !== 'undefined' ? Buffer.byteLength(text, 'utf8') : text.length;
          if (byteLength > MAX_LHM_RESPONSE_BYTES) {
            return { kind: 'invalid' };
          }
          try {
            parsed = JSON.parse(text);
          } catch {
            return { kind: 'invalid' };
          }
        } else if (typeof response.json === 'function') {
          parsed = await withAbort(response.json(), signal);
          let serializedLength = 0;
          try {
            serializedLength = JSON.stringify(parsed)?.length ?? 0;
          } catch {
            return { kind: 'invalid' };
          }
          if (serializedLength > MAX_LHM_RESPONSE_BYTES) {
            return { kind: 'invalid' };
          }
        } else {
          return { kind: 'invalid' };
        }
      } else if (typeof response.json === 'function') {
        parsed = await withAbort(response.json(), signal);
        let serializedLength = 0;
        try {
          serializedLength = JSON.stringify(parsed)?.length ?? 0;
        } catch {
          return { kind: 'invalid' };
        }
        if (serializedLength > MAX_LHM_RESPONSE_BYTES) {
          return { kind: 'invalid' };
        }
      } else {
        return { kind: 'invalid' };
      }

      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
        return { kind: 'invalid' };
      }
      if (exceedsDepth(parsed)) {
        return { kind: 'invalid' };
      }
      return { kind: 'ok', sensors: collectHttpTempSensors(parsed) };
    } catch (err) {
      return { kind: categorizeFetchError(err) };
    } finally {
      clearTimeout(manualTimer);
      if (currentFetchController === controller) {
        currentFetchController = null;
      }
    }
  }

  function tempsFromHttpResult(httpResult, { wmiResponded = false } = {}) {
    if (httpResult.kind === 'ok') {
      const httpClassified = classifyTemps(httpResult.sensors);
      if (
        httpClassified.cpuC !== null ||
        httpClassified.cpuPackageC !== null ||
        httpClassified.gpuC !== null ||
        httpClassified.motherboardC !== null
      ) {
        return {
          available: true,
          source: 'librehardwaremonitor-http',
          cpuC: httpClassified.cpuC,
          cpuPackageC: httpClassified.cpuPackageC,
          gpuC: httpClassified.gpuC,
          motherboardC: httpClassified.motherboardC,
          errorCode: null,
        };
      }
      return unavailableTemps('NO_SENSORS');
    }
    if (httpResult.kind === 'invalid') {
      return unavailableTemps('LHM_INVALID');
    }
    // 接続不可: WMI が応答済み（空配列含む）なら NO_SENSORS、未応答（null）なら LHM_NOT_RUNNING。
    return unavailableTemps(wmiResponded ? 'NO_SENSORS' : 'LHM_NOT_RUNNING');
  }

  async function resolveTemps(psData) {
    const wmiRaw = pick(psData, ['lhmSensors', 'sensors', 'LhmSensors']);
    const wmiResponded = Array.isArray(wmiRaw);
    const wmiSensors = wmiResponded ? wmiRaw : [];
    const classified = classifyTemps(wmiSensors);
    if (
      classified.cpuC !== null ||
      classified.cpuPackageC !== null ||
      classified.gpuC !== null ||
      classified.motherboardC !== null
    ) {
      return {
        available: true,
        source: 'librehardwaremonitor-wmi',
        cpuC: classified.cpuC,
        cpuPackageC: classified.cpuPackageC,
        gpuC: classified.gpuC,
        motherboardC: classified.motherboardC,
        errorCode: null,
      };
    }

    const httpResult = await fetchLhmViaHttp();
    return tempsFromHttpResult(httpResult, { wmiResponded });
  }

  function computeProcess(rawProcess, sampleNowMs, cores) {
    if (!rawProcess || typeof rawProcess !== 'object') {
      prevProcess = null;
      return null;
    }
    const pidValue = toFiniteNumber(
      pick(rawProcess, ['Id', 'id', 'pid', 'Pid', 'PID']),
    );
    const pid = pidValue !== null && Number.isInteger(pidValue) ? pidValue : serverPid;
    if (pid === null || pid === undefined) {
      prevProcess = null;
      return null;
    }
    const workingSetBytes = bytesOrNull(
      pick(rawProcess, ['WorkingSet64', 'workingSetBytes', 'WorkingSetBytes', 'workingSet64']),
    );
    const privateBytes = bytesOrNull(
      pick(rawProcess, [
        'PrivateMemorySize64',
        'privateBytes',
        'PrivateBytes',
        'privateMemorySize64',
      ]),
    );
    const cpuSeconds = toFiniteNumber(
      pick(rawProcess, ['CPU', 'cpuSeconds', 'CpuSeconds', 'CPUSeconds', 'cpuSec', 'cpu']),
    );

    let cpuPercent = 0;
    if (
      prevProcess &&
      prevProcess.pid === pid &&
      cpuSeconds !== null &&
      prevProcess.cpuSeconds !== null &&
      cores > 0 &&
      sampleNowMs > prevProcess.atMs
    ) {
      const elapsedSeconds = (sampleNowMs - prevProcess.atMs) / 1000;
      if (elapsedSeconds > 0) {
        cpuPercent =
          clampPercent(((cpuSeconds - prevProcess.cpuSeconds) / elapsedSeconds / cores) * 100) ?? 0;
      }
    }

    if (cpuSeconds !== null) {
      prevProcess = { pid, cpuSeconds, atMs: sampleNowMs };
    } else {
      prevProcess = null;
    }

    return { pid, workingSetBytes, privateBytes, cpuPercent };
  }

  function assembleSnapshot({
    sampleNowMs,
    cpuInfo,
    uptimeSeconds,
    totalMem,
    freeMem,
    diskFreeInfo,
    psData,
    temps,
    processSnapshot,
    stale,
    errorCode,
  }) {
    const sampledAt = (() => {
      try {
        return new Date(sampleNowMs).toISOString();
      } catch {
        return new Date(Date.now()).toISOString();
      }
    })();

    const totalBytes = totalMem !== null ? bytesOrNull(totalMem) : null;
    const freeBytes = freeMem !== null ? bytesOrNull(freeMem) : null;
    const usedBytes =
      totalBytes !== null && freeBytes !== null ? bytesOrNull(totalBytes - freeBytes) : null;

    const memoryPs = psData && typeof psData.memory === 'object' && psData.memory !== null ? psData.memory : null;
    const memory = {
      totalBytes,
      usedBytes,
      freeBytes,
      usedPercent:
        totalBytes !== null && totalBytes > 0 && usedBytes !== null
          ? clampPercent((usedBytes / totalBytes) * 100)
          : null,
      committedBytes: memoryPs ? bytesOrNull(pick(memoryPs, ['CommittedBytes', 'committedBytes'])) : null,
      commitLimitBytes: memoryPs ? bytesOrNull(pick(memoryPs, ['CommitLimit', 'commitLimitBytes', 'commitLimit'])) : null,
      percentCommitted: memoryPs
        ? clampPercent(pick(memoryPs, ['PercentCommittedBytesInUse', 'percentCommitted', 'PercentCommitted']))
        : null,
      availableMBytes: memoryPs ? intOrNull(pick(memoryPs, ['AvailableMBytes', 'availableMBytes'])) : null,
      cacheBytes: memoryPs ? bytesOrNull(pick(memoryPs, ['CacheBytes', 'cacheBytes'])) : null,
      pagesPerSec: memoryPs ? rateOrNull(pick(memoryPs, ['PagesPerSec', 'pagesPerSec'])) : null,
      pageReadsPerSec: memoryPs ? rateOrNull(pick(memoryPs, ['PageReadsPerSec', 'pageReadsPerSec'])) : null,
      pageWritesPerSec: memoryPs ? rateOrNull(pick(memoryPs, ['PageWritesPerSec', 'pageWritesPerSec'])) : null,
    };

    const diskPs = psData && typeof psData.disk === 'object' && psData.disk !== null ? psData.disk : null;
    let diskRead = diskPs
      ? rateOrNull(pick(diskPs, ['DiskReadBytesPerSec', 'readBytesPerSec', 'diskReadBytesPerSec']))
      : null;
    let diskWrite = diskPs
      ? rateOrNull(pick(diskPs, ['DiskWriteBytesPerSec', 'writeBytesPerSec', 'diskWriteBytesPerSec']))
      : null;
    if (!counterPrimed) {
      if (diskRead === 0) {
        diskRead = null;
      }
      if (diskWrite === 0) {
        diskWrite = null;
      }
    }
    const disk = {
      readBytesPerSec: diskRead,
      writeBytesPerSec: diskWrite,
      serverRootFreeBytes: diskFreeInfo ? diskFreeInfo.freeBytes : null,
      serverRootTotalBytes: diskFreeInfo ? diskFreeInfo.totalBytes : null,
      serverRootUsedPercent: diskFreeInfo ? diskFreeInfo.usedPercent : null,
    };

    const networkPs =
      psData && typeof psData.network === 'object' && psData.network !== null ? psData.network : null;
    let rx = networkPs
      ? rateOrNull(pick(networkPs, ['BytesReceivedPerSec', 'rxBytesPerSec', 'bytesReceivedPerSec']))
      : null;
    let tx = networkPs
      ? rateOrNull(pick(networkPs, ['BytesSentPerSec', 'txBytesPerSec', 'bytesSentPerSec']))
      : null;
    if (!counterPrimed) {
      if (rx === 0) {
        rx = null;
      }
      if (tx === 0) {
        tx = null;
      }
    }
    const network = { rxBytesPerSec: rx, txBytesPerSec: tx };

    if (!stale) {
      appendHistoryPoint({
        at: sampledAt,
        cpuPercent: cpuInfo?.usagePercent ?? null,
        memoryPercent: memory.usedPercent,
      });
    }

    return {
      sampledAt,
      stale,
      errorCode,
      host: { uptimeSeconds: uptimeSeconds },
      cpu: cpuInfo,
      memory,
      disk,
      network,
      process: processSnapshot,
      temps,
      history: {
        maxPoints: maxHistory,
        intervalMs: intervalClamped,
        points: historySnapshot(),
      },
    };
  }

  async function doRefresh() {
    const sampleNowMs = safeNowValue();
    // CPU は PowerShell 起動前に取得する。
    const capturedCpus = safeCpus();
    const cpuInfo = buildCpu(capturedCpus);
    const uptimeRaw = safeOsNumber('uptime');
    const uptimeSeconds = uptimeRaw !== null ? Math.max(0, Math.floor(uptimeRaw)) : null;
    const totalMem = safeOsNumber('totalmem');
    const freeMem = safeOsNumber('freemem');
    const diskFreeInfo = statfsInfo();

    const psResult = await executePowerShell();

    if (!psResult.ok) {
      if (lastSnapshot) {
        const staleSnapshot = cloneSnapshot(lastSnapshot);
        staleSnapshot.stale = true;
        staleSnapshot.errorCode = 'COUNTERS_UNAVAILABLE';
        staleSnapshot.history = {
          maxPoints: maxHistory,
          intervalMs: intervalClamped,
          points: historySnapshot(),
        };
        lastSnapshot = staleSnapshot;
        return staleSnapshot;
      }
      // 前回なし＋PS 失敗でも、残予算に余裕があれば LHM HTTP フォールバックを試す。
      let fallbackTemps = unavailableTemps('LHM_NOT_RUNNING');
      const elapsedMs = Math.max(0, safeNowValue() - sampleNowMs);
      const remainingMs = intervalClamped - elapsedMs - LHM_FALLBACK_MARGIN_MS;
      if (remainingMs >= LHM_FALLBACK_MIN_MS) {
        const fallbackTimeoutMs = Math.min(httpTimeoutMs, remainingMs);
        try {
          const httpResult = await fetchLhmViaHttp(fallbackTimeoutMs);
          fallbackTemps = tempsFromHttpResult(httpResult, { wmiResponded: false });
        } catch {
          fallbackTemps = unavailableTemps('LHM_NOT_RUNNING');
        }
      }
      const snapshot = assembleSnapshot({
        sampleNowMs,
        cpuInfo,
        uptimeSeconds,
        totalMem,
        freeMem,
        diskFreeInfo,
        psData: null,
        temps: fallbackTemps,
        processSnapshot: null,
        stale: true,
        errorCode: 'COUNTERS_UNAVAILABLE',
      });
      lastSnapshot = snapshot;
      return snapshot;
    }

    const psData = psResult.data;
    const temps = await resolveTemps(psData);
    const processSnapshot = computeProcess(
      pick(psData, ['process', 'Process']),
      sampleNowMs,
      cpuInfo.cores,
    );
    const snapshot = assembleSnapshot({
      sampleNowMs,
      cpuInfo,
      uptimeSeconds,
      totalMem,
      freeMem,
      diskFreeInfo,
      psData,
      temps,
      processSnapshot,
      stale: false,
      errorCode: null,
    });
    counterPrimed = true;
    lastSnapshot = snapshot;
    lastSuccessfulSampleMs = sampleNowMs;
    return snapshot;
  }

  function refresh() {
    if (inFlight) {
      return inFlight;
    }
    lastAttemptAt = safeNowValue();
    inFlight = (async () => {
      try {
        return await doRefresh();
      } catch {
        // doRefresh の想定外例外も stale スナップショットとして収束させる。
        if (lastSnapshot) {
          const staleSnapshot = cloneSnapshot(lastSnapshot);
          staleSnapshot.stale = true;
          staleSnapshot.errorCode = 'COUNTERS_UNAVAILABLE';
          staleSnapshot.history = {
            maxPoints: maxHistory,
            intervalMs: intervalClamped,
            points: historySnapshot(),
          };
          lastSnapshot = staleSnapshot;
          return staleSnapshot;
        }
        const fallbackNow = safeNowValue();
        const snapshot = assembleSnapshot({
          sampleNowMs: fallbackNow,
          cpuInfo: { model: null, cores: 0, usagePercent: 0, perCore: [] },
          uptimeSeconds: null,
          totalMem: null,
          freeMem: null,
          diskFreeInfo: { freeBytes: null, totalBytes: null, usedPercent: null },
          psData: null,
          temps: unavailableTemps('LHM_NOT_RUNNING'),
          processSnapshot: null,
          stale: true,
          errorCode: 'COUNTERS_UNAVAILABLE',
        });
        lastSnapshot = snapshot;
        return snapshot;
      } finally {
        inFlight = null;
      }
    })();
    return inFlight;
  }

  function noteDemand() {
    const t = safeNowValue();
    lastDemandAt = t;
    if (stopped) {
      return;
    }
    if (inFlight) {
      return;
    }
    const needsSample =
      !lastSnapshot ||
      !Number.isFinite(lastSuccessfulSampleMs) ||
      t - lastSuccessfulSampleMs >= demandTtl;
    if (needsSample) {
      // 失敗が速く返る場合の連打間引き。timer tick の再試行は従来どおり（間引きしない）。
      if (Number.isFinite(lastAttemptAt) && t - lastAttemptAt < noteDemandMinInterval) {
        return;
      }
      const pending = refresh();
      pending.catch(() => {});
    }
  }

  function start() {
    stopped = false;
    lastAttemptAt = -Infinity;
    if (timer) {
      return;
    }
    timer = setInterval(() => {
      try {
        if (stopped) {
          return;
        }
        if (inFlight) {
          return;
        }
        const t = safeNowValue();
        if (t - lastDemandAt <= demandTtl) {
          const pending = refresh();
          pending.catch(() => {});
        }
      } catch {
        // タイマー側で落とさない
      }
    }, intervalClamped);
    if (timer && typeof timer.unref === 'function') {
      timer.unref();
    }
  }

  function stop() {
    stopped = true;
    if (timer) {
      clearInterval(timer);
      timer = null;
    }
    try {
      currentPsCancel?.();
    } catch {
      // ignore
    }
    try {
      if (currentChild && typeof currentChild.kill === 'function') {
        currentChild.kill();
      }
    } catch {
      // ignore
    }
    try {
      currentFetchController?.abort();
    } catch {
      // ignore
    }
  }

  function setServerPid(pid) {
    const validated = validatePid(pid);
    if (validated !== serverPid) {
      serverPid = validated;
      prevProcess = null;
    }
    return serverPid;
  }

  function get() {
    return lastSnapshot;
  }

  function invalidate() {
    lastSnapshot = null;
    lastSuccessfulSampleMs = -Infinity;
    lastAttemptAt = -Infinity;
    prevCpuTimes = null;
    prevProcess = null;
    counterPrimed = false;
    historyPoints = [];
  }

  return { start, stop, refresh, noteDemand, setServerPid, get, invalidate };
}
