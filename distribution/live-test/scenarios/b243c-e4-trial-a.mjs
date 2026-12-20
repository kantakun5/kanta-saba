// B-243c-e4 Trial A: no-build-limit isolated benchmark (Y=320 baseline / Y=2032 write /
// restart persistence / post-removal rollback facts). Bots: fugubot1 / fugubot2 only.
// Phase is selected by FUGU_B243C_E4_TRIAL_A_PHASE:
//   baseline | trial_a_write (default) | trial_a_verify_persist | trial_a_post_removal
// Quantitative metrics (spark heap / TPS / MSPT + OS WorkingSet/Private/CPU of the
// Paper JVM identified via the FUGU_MC_PORT LISTENING pid) are stored in the sidecar
// JSON `${FUGU_EVIDENCE}.trial-a.json`, rewritten atomically after every step.

import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";

export const budgetMs = 8 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const PHASES = ["baseline", "trial_a_write", "trial_a_verify_persist", "trial_a_post_removal"];
const BASE_PLUGINS = ["FuguCore", "FuguMap", "Chunky", "WorldEdit", "WorldGuard"];
const LOAD_FAIL_RE = /Could not load|Unknown dependency|Error occurred while enabling/i;
const UNKNOWN_COMMAND_RE =
  /Unknown command|Unknown verb|Unknown argument|No such command|is not a valid command|Unknown or incomplete command/i;

function stripColor(text) {
  return String(text ?? "")
    .replace(/\x1b\[[0-9;?]*[A-Za-z]/g, "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "")
    .replace(/[\u200b\u200c\u200d\ufeff]/g, "");
}

function oneLine(text, max = 300) {
  return String(text ?? "").replace(/\s+/g, " ").trim().slice(0, max);
}

function clip(text, max = 4000) {
  const value = String(text ?? "");
  return value.length <= max ? value : `${value.slice(0, max)}...[truncated ${value.length - max} chars]`;
}

function escapeRegExp(text) {
  return String(text).replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

function hasPluginInText(text, name) {
  const cleaned = stripColor(text);
  const body = String(name)
    .trim()
    .split(/\s+/)
    .filter(Boolean)
    .map(escapeRegExp)
    .join("\\s+");
  if (!body) return false;
  const re = new RegExp(`(?<![A-Za-z0-9_-])${body}(?![A-Za-z0-9_-])`, "i");
  return re.test(cleaned);
}

function joinPattern(name) {
  return new RegExp(`${name} joined the game|${name} がゲームに参加`);
}

function vec(bot, x, y, z) {
  const Position = bot.entity.position.constructor;
  return new Position(x, y, z);
}

function toMb(value, unit) {
  const num = Number(value);
  if (!Number.isFinite(num)) return null;
  const u = String(unit ?? "").toLowerCase();
  if (u === "tib" || u === "tb") return num * 1024 * 1024;
  if (u === "gib" || u === "gb") return num * 1024;
  if (u === "kib" || u === "kb") return num / 1024;
  if (u === "b") return num / 1048576;
  return num; // mib / mb
}

function extractUnitPairs(line) {
  const pairs = [];
  for (const match of String(line ?? "").matchAll(/(\d[\d,]*(?:\.\d+)?)\s*(TiB|GiB|MiB|KiB|TB|GB|MB|KB)\b/gi)) {
    pairs.push({
      value: Number(String(match[1]).replace(/,/g, "")),
      unit: match[2],
      mb: toMb(String(match[1]).replace(/,/g, ""), match[2]),
      raw: match[0],
    });
  }
  return pairs;
}

function parseSparkMemory(text) {
  const source = stripColor(text);
  const lines = source.split(/\r?\n/);
  const result = {
    rawLines: [],
    memoryUsage: null,
    heap: null,
  };
  for (let i = 0; i < lines.length; i += 1) {
    const line = lines[i];
    if (/memory usage/i.test(line) || /\bheap\b/i.test(line)) {
      result.rawLines.push(oneLine(line, 400));
    }
    if (/memory usage/i.test(line)) {
      let pairs = extractUnitPairs(line);
      let sourceLine = line;
      if (pairs.length === 0 && lines[i + 1]) {
        const nextPairs = extractUnitPairs(lines[i + 1]);
        if (nextPairs.length > 0) { pairs = nextPairs; sourceLine = lines[i + 1]; }
      }
      if (pairs.length === 0 && lines[i + 2]) {
        const nextPairs = extractUnitPairs(lines[i + 2]);
        if (nextPairs.length > 0) { pairs = nextPairs; sourceLine = lines[i + 2]; }
      }
      if (pairs.length > 0) {
        result.memoryUsage = {
          usedMb: pairs[0].mb,
          maxMb: pairs.length > 1 ? pairs[pairs.length - 1].mb : null,
          pairsMb: pairs.map((pair) => pair.mb),
          pairsRaw: pairs.map((pair) => pair.raw),
          rawLine: oneLine(sourceLine, 400),
        };
      }
    }
    if (/\bheap\b/i.test(line) && /used|allocated|memory|jvm/i.test(line)) {
      let pairs = extractUnitPairs(line);
      let sourceLine = line;
      if (pairs.length === 0 && lines[i + 1]) {
        const nextPairs = extractUnitPairs(lines[i + 1]);
        if (nextPairs.length > 0) { pairs = nextPairs; sourceLine = lines[i + 1]; }
      }
      if (pairs.length === 0 && lines[i + 2]) {
        const nextPairs = extractUnitPairs(lines[i + 2]);
        if (nextPairs.length > 0) { pairs = nextPairs; sourceLine = lines[i + 2]; }
      }
      if (pairs.length > 0 && !result.heap) {
        result.heap = {
          usedMb: pairs[0].mb,
          allocatedOrMaxMb: pairs.length > 1 ? pairs[1].mb : null,
          maxMb: pairs.length > 1 ? pairs[pairs.length - 1].mb : null,
          pairsMb: pairs.map((pair) => pair.mb),
          pairsRaw: pairs.map((pair) => pair.raw),
          rawLine: oneLine(sourceLine, 400),
        };
      }
    }
  }
  // Some spark builds print a bare "Memory: used / max" style line under a Heap
  // heading without the words above on the same line; fall back to any line that
  // carries at least two unit pairs and mentions memory/heap nearby.
  if (!result.memoryUsage) {
    for (const line of lines) {
      if (/memory/i.test(line)) {
        const pairs = extractUnitPairs(line);
        if (pairs.length >= 2) {
          result.memoryUsage = {
            usedMb: pairs[0].mb,
            maxMb: pairs[pairs.length - 1].mb,
            pairsMb: pairs.map((pair) => pair.mb),
            pairsRaw: pairs.map((pair) => pair.raw),
            rawLine: oneLine(line, 400),
          };
          break;
        }
      }
    }
  }
  return result;
}

function parseMspt(text) {
  const source = stripColor(text);
  const result = { windows: {}, rawLines: [] };
  for (const line of source.split(/\r?\n/)) {
    if (/mspt|avg\/min\/max/i.test(line)) result.rawLines.push(oneLine(line, 400));
  }
  const slashTripleRe = /(\d+(?:\.\d+)?)\s*\/\s*(\d+(?:\.\d+)?)\s*\/\s*(\d+(?:\.\d+)?)/g;
  const slashOrder = ["5s", "10s", "60s"];
  let slashIndex = 0;
  for (const match of source.matchAll(slashTripleRe)) {
    if (slashIndex >= slashOrder.length) break;
    result.windows[slashOrder[slashIndex]] = {
      avg: Number(match[1]),
      min: Number(match[2]),
      max: Number(match[3]),
    };
    slashIndex += 1;
  }
  if (Object.keys(result.windows).length === 0) {
    const fallbackSource = source
      .split(/\r?\n/)
      .filter((line) => !/from last 5s/i.test(line))
      .join("\n");
    const windowRe =
      /(5s|10s|60s)(?:\s+ago)?[^0-9\n]{0,30}?(\d+(?:\.\d+)?)(?:\s*\/\s*(\d+(?:\.\d+)?))?(?:\s*\/\s*(\d+(?:\.\d+)?))?/gi;
    for (const match of fallbackSource.matchAll(windowRe)) {
      const label = match[1].toLowerCase();
      if (result.windows[label]) continue;
      result.windows[label] = {
        avg: Number(match[2]),
        min: match[3] !== undefined ? Number(match[3]) : null,
        max: match[4] !== undefined ? Number(match[4]) : null,
      };
    }
    if (Object.keys(result.windows).length === 0) {
      const order = ["5s", "10s", "60s"];
      let index = 0;
      const tripleRe =
        /avg\/min\/max\s*:?\s*(\d+(?:\.\d+)?)\s*(?:ms)?\s*[\/,]\s*(\d+(?:\.\d+)?)\s*[\/,]\s*(\d+(?:\.\d+)?)/gi;
      for (const match of fallbackSource.matchAll(tripleRe)) {
        if (index >= order.length) break;
        result.windows[order[index]] = {
          avg: Number(match[1]),
          min: Number(match[2]),
          max: Number(match[3]),
        };
        index += 1;
      }
    }
    if (Object.keys(result.windows).length === 0) {
      const single = fallbackSource.match(/(\d+(?:\.\d+)?)\s*ms\b/i);
      if (single) {
        result.windows._single = { avg: Number(single[1]), min: null, max: null };
      }
    }
  }
  return result;
}

function parseTps(text) {
  const source = stripColor(text);
  const result = { values: [], first: null, rawLines: [] };
  for (const line of source.split(/\r?\n/)) {
    if (/tps/i.test(line)) result.rawLines.push(oneLine(line, 400));
  }
  const colon = source.match(/tps[^\n:]*:\s*([0-9][0-9\s,.\-]*)/i);
  if (colon) {
    const nums = (colon[1].match(/\d+(?:\.\d+)?/g) || [])
      .map((value) => Number(value))
      .filter((value) => Number.isFinite(value) && value >= 0 && value <= 100);
    if (nums.length > 0) {
      result.values = nums;
      result.first = nums[0];
      return result;
    }
  }
  for (const line of result.rawLines) {
    const nums = (line.match(/\d+(?:\.\d+)?/g) || [])
      .map((value) => Number(value))
      .filter((value) => value > 1 && value <= 100);
    if (nums.length > 0) {
      result.values = nums;
      result.first = nums[nums.length - 1];
      break;
    }
  }
  return result;
}

export async function run(ctx) {
  const phase = (process.env.FUGU_B243C_E4_TRIAL_A_PHASE || "trial_a_write").trim();
  if (!PHASES.includes(phase)) {
    throw new Error(`unknown FUGU_B243C_E4_TRIAL_A_PHASE='${phase}' (valid: ${PHASES.join(", ")})`);
  }
  const evidencePath = process.env.FUGU_EVIDENCE || "";
  const sidecarPath = evidencePath ? `${evidencePath}.trial-a.json` : "";
  // FUGU_LOG is <serverDir>/logs/latest.log, so the server dir is two levels up.
  const serverDir = process.env.FUGU_LOG ? path.dirname(path.dirname(process.env.FUGU_LOG)) : "";
  const latestLogPath = serverDir ? path.join(serverDir, "logs", "latest.log") : "";

  const sidecar = {
    scenario: "b243c-e4-trial-a",
    phase,
    startedAt: new Date().toISOString(),
    serverDir,
    latestLogPath,
    pluginsReplies: {},
    checks: {},
    blockChecks: {},
    metrics: {},
    logScans: {},
  };

  function flushSidecar() {
    if (!sidecarPath) return;
    try {
      fs.mkdirSync(path.dirname(sidecarPath), { recursive: true });
      const tmpPath = `${sidecarPath}.tmp-${process.pid}`;
      fs.writeFileSync(tmpPath, JSON.stringify(sidecar, null, 2), "utf8");
      fs.renameSync(tmpPath, sidecarPath);
    } catch (err) {
      ctx.note(`sidecar write failed: ${err.message}`);
    }
  }

  let bot1 = null;
  let bot2 = null;
  let blockTokenCounter = 0;

  function readLatestLogSince(byteOffset) {
    if (!latestLogPath || !fs.existsSync(latestLogPath)) return "";
    const size = fs.statSync(latestLogPath).size;
    let offset = Number(byteOffset);
    if (!Number.isFinite(offset) || offset < 0 || offset > size) offset = 0;
    if (size <= offset) return "";
    const fd = fs.openSync(latestLogPath, "r");
    try {
      const length = size - offset;
      const buf = Buffer.alloc(length);
      const read = fs.readSync(fd, buf, 0, length, offset);
      return buf.subarray(0, read).toString("utf8");
    } finally {
      fs.closeSync(fd);
    }
  }

  function getOsProcessMetrics() {
    const port = Number(process.env.FUGU_MC_PORT || 0);
    const escapedServerDir = String(serverDir || "").replace(/'/g, "''");
    // Primary identification: the PID LISTENING on FUGU_MC_PORT (100% the Paper JVM
    // for this run). Fallback: java.exe whose command line references this
    // serverDir's paper.jar.
    const psScript = `
$ErrorActionPreference = 'Continue'
$port = 0
$portTmp = 0
if ([int]::TryParse([string]$env:FUGU_MC_PORT, [ref]$portTmp)) { $port = $portTmp }
$pidFound = 0
$pidSource = 'none'
if ($port -gt 0) {
  try {
    $conn = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($conn) { $pidFound = [int]$conn.OwningProcess; $pidSource = 'FUGU_MC_PORT LISTENING (Get-NetTCPConnection)' }
  } catch { }
  if ($pidFound -le 0) {
    try {
      foreach ($line in (& netstat.exe -ano -p tcp)) {
        if ($line -match ('^\\s*TCP\\s+\\S+:' + $port + '\\s+\\S+\\s+LISTENING\\s+(\\d+)')) { $pidFound = [int]$Matches[1]; $pidSource = 'FUGU_MC_PORT LISTENING (netstat)'; break }
      }
    } catch { }
  }
}
if ($pidFound -le 0) {
  $serverDirPs = '${escapedServerDir}'
  try {
    $procs = Get-CimInstance Win32_Process -Filter "Name='java.exe'" -ErrorAction SilentlyContinue
    foreach ($p in $procs) {
      $cl = [string]$p.CommandLine
      if ($cl -and $serverDirPs -and $cl.ToLowerInvariant().Contains($serverDirPs.ToLowerInvariant()) -and $cl.ToLowerInvariant().Contains('paper.jar')) { $pidFound = [int]$p.ProcessId; $pidSource = 'java.exe commandline paper.jar fallback'; break }
    }
  } catch { }
}
if ($pidFound -le 0) { Write-Output '{"Pid":0,"WorkingSet64":0,"WorkingSetMB":0,"PrivateMemorySize64":0,"PrivateMemorySizeMB":0,"TotalProcessorTimeSeconds":0,"PidSource":"not-found","ExecutablePath":"","CommandLine":""}'; exit 0 }
$proc = Get-Process -Id $pidFound -ErrorAction Stop
$cmdLine = ''
$exePath = ''
try {
  $cim = Get-CimInstance Win32_Process -Filter ('ProcessId=' + $pidFound) -ErrorAction SilentlyContinue
  if ($cim) { $cmdLine = [string]$cim.CommandLine; $exePath = [string]$cim.ExecutablePath }
} catch { }
$obj = [ordered]@{
  Pid = [int]$pidFound
  PidSource = $pidSource
  WorkingSet64 = [long]$proc.WorkingSet64
  WorkingSetMB = [math]::Round($proc.WorkingSet64 / 1MB, 3)
  PrivateMemorySize64 = [long]$proc.PrivateMemorySize64
  PrivateMemorySizeMB = [math]::Round($proc.PrivateMemorySize64 / 1MB, 3)
  TotalProcessorTimeSeconds = [math]::Round($proc.TotalProcessorTime.TotalSeconds, 3)
  ExecutablePath = $exePath
  CommandLine = $cmdLine
}
$obj | ConvertTo-Json -Compress
`;
    void port;
    const stdout = execFileSync(
      "powershell.exe",
      ["-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", psScript],
      { encoding: "utf8", timeout: 45_000, maxBuffer: 4 * 1024 * 1024 }
    );
    const lines = String(stdout || "")
      .split(/\r?\n/)
      .map((line) => line.trim())
      .filter((line) => line.startsWith("{") && line.endsWith("}"));
    if (lines.length === 0) {
      throw new Error(`OS process metrics: no JSON from powershell: ${oneLine(stdout, 300)}`);
    }
    const parsed = JSON.parse(lines[lines.length - 1]);
    const workingSet64 = Number(parsed.WorkingSet64 || 0);
    const privateMemorySize64 = Number(parsed.PrivateMemorySize64 || 0);
    return {
      pid: Number(parsed.Pid || 0),
      pidSource: String(parsed.PidSource || ""),
      workingSet64,
      workingSetMB:
        parsed.WorkingSetMB !== undefined && parsed.WorkingSetMB !== null
          ? Number(parsed.WorkingSetMB)
          : workingSet64 / 1048576,
      privateMemorySize64,
      privateMemorySizeMB:
        parsed.PrivateMemorySizeMB !== undefined && parsed.PrivateMemorySizeMB !== null
          ? Number(parsed.PrivateMemorySizeMB)
          : privateMemorySize64 / 1048576,
      totalProcessorTimeSeconds: Number(parsed.TotalProcessorTimeSeconds || 0),
      executablePath: String(parsed.ExecutablePath || ""),
      commandLine: String(parsed.CommandLine || "").slice(0, 600),
      serverDir,
      mcPort: Number.isFinite(port) && port > 0 ? port : null,
    };
  }

  function getJvmHeapViaJcmd(pid) {
    const candidates = [];
    if (process.env.JAVA_HOME) {
      candidates.push(path.join(process.env.JAVA_HOME, "bin", "jcmd.exe"));
    }
    candidates.push("C:\\fugu-work\\tools\\jdk-25\\bin\\jcmd.exe");
    let jcmdExe = "jcmd";
    for (const candidate of candidates) {
      try {
        if (fs.existsSync(candidate)) {
          jcmdExe = candidate;
          break;
        }
      } catch {
        // Ignore candidate existence check failures.
      }
    }
    const stdout = execFileSync(jcmdExe, [String(pid), "GC.heap_info"], { encoding: "utf8", timeout: 15_000 });
    const output = stripColor(stdout);
    const lines = output
      .split(/\r?\n/)
      .map((line) => line.trim())
      .filter(Boolean);
    const heapLine =
      lines.find((line) => /heap/i.test(line) && /\bused\b/i.test(line)) ||
      lines.find((line) => /\bused\b/i.test(line) && /\d+\s*K\b/i.test(line)) ||
      lines.find((line) => /heap/i.test(line)) ||
      "";
    if (!heapLine) return null;
    const parseKb = (re) => {
      const match = heapLine.match(re);
      if (!match) return null;
      const kb = Number(String(match[1]).replace(/,/g, ""));
      return Number.isFinite(kb) ? kb : null;
    };
    const usedKb = parseKb(/\bused\s+(\d[\d,]*)\s*K\b/i);
    if (usedKb === null) return null;
    const committedKb = parseKb(/\bcommitted\s+(\d[\d,]*)\s*K\b/i);
    const reservedKb = parseKb(/\breserved\s+(\d[\d,]*)\s*K\b/i);
    const totalKb = parseKb(/\btotal(?:\s+reserved)?\s+(\d[\d,]*)\s*K\b/i);
    const toMiB = (kb) => (kb === null || kb === undefined ? null : Math.round((kb / 1024) * 1000) / 1000);
    const usedMb = toMiB(usedKb);
    const committedMb = toMiB(committedKb);
    const maxKb = reservedKb !== null ? reservedKb : totalKb;
    const maxMb = toMiB(maxKb);
    return {
      usedMb,
      committedMb,
      maxMb,
      rawLine: oneLine(heapLine, 400),
      rawLines: lines.map((line) => oneLine(line, 400)).filter(Boolean),
    };
  }

  async function sampleMetrics(ctx, serverDir, label) {
    if (!serverDir) throw new Error("sampleMetrics: serverDir unknown (FUGU_LOG unset)");
    let byteOffset = 0;
    try {
      byteOffset = fs.statSync(latestLogPath).size;
    } catch {
      byteOffset = 0;
    }
    const replies = {};
    for (const command of ["tps", "mspt", "spark health --memory"]) {
      try {
        replies[command] = stripColor(await ctx.rcon.command(command));
      } catch (err) {
        replies[command] = `ERROR ${err.message}`;
      }
    }
    await ctx.sleep(3000);
    let logTail = "";
    try {
      logTail = stripColor(readLatestLogSince(byteOffset));
    } catch (err) {
      logTail = `ERROR reading latest.log tail: ${err.message}`;
    }

    const msptRcon = parseMspt(replies.mspt || "");
    const msptLog = parseMspt(logTail);
    const msptWindows = { ...msptLog.windows, ...msptRcon.windows };
    if (Object.keys(msptWindows).length === 0 && msptLog.windows._single) {
      msptWindows._single = msptLog.windows._single;
    }

    const tpsRcon = parseTps(replies.tps || "");
    const tpsLog = tpsRcon.values.length > 0 ? { values: [], first: null, rawLines: [] } : parseTps(logTail);
    const tps = tpsRcon.values.length > 0 ? tpsRcon : tpsLog;

    let osProcess = null;
    try {
      osProcess = getOsProcessMetrics();
    } catch (err) {
      osProcess = { error: err.message, pid: 0, pidSource: "error" };
    }

    const sparkRcon = parseSparkMemory(replies["spark health --memory"] || "");
    const sparkLog = parseSparkMemory(logTail);
    const sparkMemory = {
      rawLines: [...sparkRcon.rawLines, ...sparkLog.rawLines].slice(0, 40),
      memoryUsage: sparkRcon.memoryUsage || sparkLog.memoryUsage,
      heap: sparkRcon.heap || sparkLog.heap,
    };

    if (osProcess && osProcess.pid > 0 && (!sparkMemory.memoryUsage || !sparkMemory.heap)) {
      try {
        const jcmdHeap = getJvmHeapViaJcmd(osProcess.pid);
        if (jcmdHeap && jcmdHeap.usedMb !== null && jcmdHeap.usedMb !== undefined) {
          if (!sparkMemory.memoryUsage) {
            sparkMemory.memoryUsage = {
              usedMb: jcmdHeap.usedMb,
              committedMb: jcmdHeap.committedMb,
              maxMb: jcmdHeap.maxMb,
              source: "jcmd GC.heap_info",
              rawLine: jcmdHeap.rawLine,
            };
          }
          if (!sparkMemory.heap) {
            sparkMemory.heap = {
              usedMb: jcmdHeap.usedMb,
              allocatedOrMaxMb: jcmdHeap.committedMb,
              maxMb: jcmdHeap.maxMb,
              source: "jcmd GC.heap_info",
              rawLine: jcmdHeap.rawLine,
            };
          }
          if (jcmdHeap.rawLine) sparkMemory.rawLines.push(jcmdHeap.rawLine);
        } else {
          ctx.note("jcmd GC.heap_info fallback failed: no heap usage parsed");
        }
      } catch (err) {
        ctx.note(`jcmd GC.heap_info fallback failed: ${err.message}`);
      }
    }

    const metrics = {
      label,
      sampledAt: new Date().toISOString(),
      serverDir,
      mcPort: process.env.FUGU_MC_PORT ? Number(process.env.FUGU_MC_PORT) : null,
      latestLogByteOffsetBefore: byteOffset,
      rconReplies: {
        tps: clip(replies.tps, 2000),
        mspt: clip(replies.mspt, 3000),
        "spark health --memory": clip(replies["spark health --memory"], 6000),
      },
      logTailSample: clip(logTail, 6000),
      tps: {
        values: tps.values,
        first: tps.first,
        rawLines: [...(tps.rawLines || []), ...tpsLog.rawLines].slice(0, 10),
      },
      mspt: {
        windows: msptWindows,
        avg5s: msptWindows["5s"] ? msptWindows["5s"].avg : null,
        avg10s: msptWindows["10s"] ? msptWindows["10s"].avg : null,
        avg60s: msptWindows["60s"] ? msptWindows["60s"].avg : null,
        rawLines: [...msptRcon.rawLines, ...msptLog.rawLines].slice(0, 20),
      },
      sparkMemory,
      osProcess,
    };
    sidecar.metrics[label] = metrics;
    flushSidecar();
    ctx.note(
      `metrics[${label}] tpsFirst=${metrics.tps.first} mspt5sAvg=${metrics.mspt.avg5s} ` +
        `heapUsedMb=${sparkMemory.heap ? sparkMemory.heap.usedMb : null} ` +
        `osWorkingSetMb=${osProcess && osProcess.workingSetMB !== undefined ? osProcess.workingSetMB : null} ` +
        `osCpuSec=${osProcess ? osProcess.totalProcessorTimeSeconds : null}`
    );
    return metrics;
  }

  async function collectCommand(bot, command, predicate, timeoutMs = 10_000) {
    const lines = [];
    const onMsg = (msg) => {
      lines.push(stripColor(String(msg ?? "")));
    };
    bot.on("messagestr", onMsg);
    try {
      bot.chat(command);
      const deadline = Date.now() + timeoutMs;
      while (Date.now() < deadline) {
        if (predicate && predicate(lines)) break;
        await ctx.sleep(200);
      }
      await ctx.sleep(500);
      return lines;
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
  }

  async function blockExistsAt(x, y, z, blockId, exactToken) {
    blockTokenCounter += 1;
    const token =
      exactToken || `E4_BLK_${y}_${blockTokenCounter}_${Date.now() % 100000}`;
    const from = ctx.log.length();
    await ctx.rcon.command(
      `execute in minecraft:overworld if block ${x} ${y} ${z} ${blockId} run say ${token}`
    );
    await ctx.sleep(300);
    try {
      await ctx.log.waitForSince(new RegExp(escapeRegExp(token)), 8000, from);
      return true;
    } catch {
      return false;
    }
  }

  async function setBlock(x, y, z, blockId) {
    return stripColor(
      await ctx.rcon.command(`execute in minecraft:overworld run setblock ${x} ${y} ${z} ${blockId}`)
    );
  }

  async function getPluginsText() {
    const replies = {};
    let combined = "";
    replies.plugins = stripColor(await ctx.rcon.command("plugins"));
    combined = replies.plugins;
    try {
      const alt = stripColor(await ctx.rcon.command("paper plugins"));
      replies["paper plugins"] = alt;
      if (alt && !UNKNOWN_COMMAND_RE.test(alt)) combined = `${combined}\n${alt}`;
    } catch (err) {
      replies["paper plugins"] = `ERROR ${err.message}`;
    }
    sidecar.pluginsReplies = {
      plugins: clip(replies.plugins, 20000),
      "paper plugins": clip(replies["paper plugins"], 20000),
    };
    flushSidecar();
    return combined;
  }

  async function assertPlugins({ present = [], absent = [] }, label) {
    const text = await getPluginsText();
    const missing = present.filter((name) => !hasPluginInText(text, name));
    const unexpectedlyPresent = absent.filter((name) => hasPluginInText(text, name));
    sidecar.checks[label] = {
      present,
      absent,
      missing,
      unexpectedlyPresent,
      presentConfirmed: present.filter((name) => hasPluginInText(text, name)),
      absentConfirmed: absent.filter((name) => !hasPluginInText(text, name)),
    };
    flushSidecar();
    if (!text.trim()) throw new Error(`${label}: empty plugins reply`);
    if (missing.length > 0) {
      throw new Error(`${label}: plugins missing [${missing.join(", ")}]`);
    }
    if (unexpectedlyPresent.length > 0) {
      throw new Error(`${label}: plugins unexpectedly present [${unexpectedlyPresent.join(", ")}]`);
    }
    return text;
  }

  async function joinBot(name) {
    const logWait = ctx.log.waitFor(joinPattern(name), 90_000);
    logWait.catch(() => {});
    const bot = await ctx.bots.join(name, 90_000);
    const line = await logWait;
    const state = ctx.bots.state(bot);
    return { bot, detail: `${oneLine(line, 160)} health=${state.health} food=${state.food}` };
  }

  async function chatBetweenBots() {
    const token = `fugu-e4-trial-a-${Date.now()}`;
    const heard = ctx.bots.waitMessage(bot2, (text) => text.includes(token), 20_000);
    const logged = ctx.log.waitFor(new RegExp(escapeRegExp(token)), 20_000);
    logged.catch(() => {});
    bot1.chat(token);
    const message = await heard;
    const line = await logged;
    return `bot2=${oneLine(message, 160)} log=${oneLine(line, 160)}`;
  }

  async function checkBalance(bot) {
    const heard = ctx.bots.waitMessage(
      bot,
      (text) => /残高|所持金|balance/i.test(text),
      20_000
    );
    bot.chat("/fugu balance");
    const reply = await heard;
    if (UNKNOWN_COMMAND_RE.test(reply)) {
      throw new Error(`/fugu balance looks unknown: ${oneLine(reply, 200)}`);
    }
    return oneLine(reply, 300);
  }

  async function checkMapStatus(bot, label) {
    const lines = await collectCommand(bot, "/map status", (ls) => ls.length > 0, 12_000);
    const joined = lines.join("\n");
    sidecar.checks[label] = { lines: lines.slice(0, 30) };
    flushSidecar();
    if (lines.length === 0) throw new Error(`/map status (${label}): no reply`);
    if (UNKNOWN_COMMAND_RE.test(joined)) {
      throw new Error(`/map status (${label}) looks unknown: ${oneLine(joined, 300)}`);
    }
    if (/権限がありません/.test(joined)) {
      throw new Error(`/map status (${label}) permission denied: ${oneLine(joined, 300)}`);
    }
    return oneLine(joined, 400);
  }

  function logScanCheck(label) {
    const scan = ctx.log.scanErrors();
    const blocks = Array.isArray(scan.lines) ? scan.lines : [];
    const loadFails = blocks.filter((block) => LOAD_FAIL_RE.test(String(block.text || "")));
    sidecar.logScans[label] = {
      total: scan.total,
      fuguOrViaCount: scan.fuguOrViaCount,
      loadFailCount: loadFails.length,
      loadFailSamples: loadFails.slice(0, 5).map((block) => oneLine(block.text, 400)),
      samples: blocks.slice(0, 10).map((block) => oneLine(block.text, 300)),
    };
    flushSidecar();
    if (loadFails.length > 0) {
      throw new Error(`log scan (${label}): load failures=${loadFails.length}: ${oneLine(loadFails[0].text, 300)}`);
    }
    if (scan.fuguOrViaCount > 0) {
      const sample = blocks
        .filter((block) => block.fuguOrVia)
        .slice(0, 3)
        .map((block) => oneLine(block.text, 200))
        .join(" || ");
      throw new Error(`log scan (${label}): fugu/via errors=${scan.fuguOrViaCount}: ${sample}`);
    }
    return scan;
  }

  async function runChunky64() {
    const CHUNKY_DONE_RE = /\[Chunky\][^\r\n]*(?:Task finished for|\u30bf\u30b9\u30af\u304c\u5b8c\u4e86\u3057\u307e\u3057\u305f|\(100\.00%\))/i;
    const from = ctx.log.length();
    const replies = {};
    for (const command of [
      "chunky world world",
      "chunky center 0 0",
      "chunky radius 64",
      "chunky start",
    ]) {
      replies[command] = stripColor(await ctx.rcon.command(command));
    }
    if (/chunky confirm/i.test(replies["chunky start"] || "")) replies["chunky confirm"] = stripColor(await ctx.rcon.command("chunky confirm"));
    await ctx.sleep(1000); if (!replies["chunky confirm"] && /chunky confirm/i.test(stripColor(ctx.log.textSince(from)))) replies["chunky confirm (log)"] = stripColor(await ctx.rcon.command("chunky confirm"));
    const finished = await ctx.log.waitForSince(CHUNKY_DONE_RE, 120_000, from);
    await ctx.rcon.command("execute in minecraft:overworld run forceload add -64 -64 63 63");
    await ctx.sleep(5000);
    return { replies, finishedText: oneLine(finished.text, 300) };
  }

  try {
    flushSidecar();

    if (phase === "baseline") {
      await ctx.step(
        "baseline plugins (no-build-limit absent, Y=320 standard)",
        async () => {
          await assertPlugins(
            { present: [...BASE_PLUGINS], absent: ["no-build-limit"] },
            "pluginsBaseline"
          );
          return BASE_PLUGINS.join(", ");
        },
        45_000
      );

      await ctx.step("baseline sampleMetrics before_chunks", async () => {
        const metrics = await sampleMetrics(ctx, serverDir, "before_chunks");
        return `osPid=${metrics.osProcess ? metrics.osProcess.pid : "null"}`;
      }, 60_000);

      await ctx.step("baseline chunky 64 + after_64_chunks metrics", async () => {
        const result = await runChunky64();
        sidecar.checks.chunkyBaseline = result;
        flushSidecar();
        const metrics = await sampleMetrics(ctx, serverDir, "after_64_chunks");
        return `${result.finishedText} osPid=${metrics.osProcess ? metrics.osProcess.pid : "null"}`;
      }, 240_000);

      await ctx.step("baseline Y=500 setblock is rejected", async () => {
        await ctx.rcon.command("execute in minecraft:overworld run forceload add 160 160");
        await setBlock(160, 500, 160, "minecraft:diamond_block");
        await ctx.sleep(1000);
        const hit = await blockExistsAt(160, 500, 160, "minecraft:diamond_block", "E4_Y500_BASELINE_HIT");
        sidecar.blockChecks.y500Baseline = { diamondAt500Exists: hit };
        flushSidecar();
        if (hit) {
          throw new Error("baseline unexpectedly placed diamond_block at Y=500 (E4_Y500_BASELINE_HIT seen)");
        }
        return "Y=500 placement rejected as expected (no E4_Y500_BASELINE_HIT)";
      }, 60_000);

      await ctx.step("baseline join bots", async () => {
        const first = await joinBot(BOT1);
        bot1 = first.bot;
        const second = await joinBot(BOT2);
        bot2 = second.bot;
        return `${first.detail} | ${second.detail}`;
      }, 240_000);

      await ctx.step("baseline chat + balance + map status", async () => {
        const chat = await chatBetweenBots();
        await ctx.rcon.command(`op ${BOT1}`);
        const balance = await checkBalance(bot1);
        const map = await checkMapStatus(bot1, "mapStatusBaseline");
        return `${chat} balance=${balance} map=${map}`;
      }, 120_000);

      await ctx.step("baseline cleanup + log scan", async () => {
        await ctx.rcon.command("execute in minecraft:overworld run forceload remove all");
        const scan = logScanCheck("baselineFinal");
        return `newErrorCount=${scan.total} loadFail=0 fuguVia=0`;
      }, 45_000);
    } else if (phase === "trial_a_write") {
      await ctx.step(
        "trial-a plugins (no-build-limit present)",
        async () => {
          await assertPlugins(
            { present: ["no-build-limit", ...BASE_PLUGINS], absent: [] },
            "pluginsTrialAWrite"
          );
          return "no-build-limit + baseline present";
        },
        45_000
      );

      await ctx.step("trial-a sampleMetrics before_chunks", async () => {
        const metrics = await sampleMetrics(ctx, serverDir, "before_chunks");
        return `osPid=${metrics.osProcess ? metrics.osProcess.pid : "null"}`;
      }, 60_000);

      await ctx.step("trial-a chunky 64 (same seed/chunks) + after metrics", async () => {
        const result = await runChunky64();
        sidecar.checks.chunkyTrialA = result;
        flushSidecar();
        const metrics = await sampleMetrics(ctx, serverDir, "after_64_chunks");
        return `${result.finishedText} osPid=${metrics.osProcess ? metrics.osProcess.pid : "null"}`;
      }, 240_000);

      await ctx.step("trial-a high blocks Y=500/1000/2031 + Y=2032 boundary", async () => {
        await ctx.rcon.command("execute in minecraft:overworld run forceload add 160 160");
        await setBlock(160, 500, 160, "minecraft:diamond_block");
        await setBlock(160, 1000, 160, "minecraft:emerald_block");
        await setBlock(160, 2031, 160, "minecraft:gold_block");
        await setBlock(160, 2032, 160, "minecraft:gold_block");
        await ctx.sleep(1500);
        const ok500 = await blockExistsAt(160, 500, 160, "minecraft:diamond_block", "E4_BLK_OK_500");
        const ok1000 = await blockExistsAt(160, 1000, 160, "minecraft:emerald_block", "E4_BLK_OK_1000");
        const ok2031 = await blockExistsAt(160, 2031, 160, "minecraft:gold_block", "E4_BLK_OK_2031");
        const at2032 = await blockExistsAt(160, 2032, 160, "minecraft:gold_block");
        sidecar.blockChecks.highBlocksWrite = {
          diamond500: ok500,
          emerald1000: ok1000,
          gold2031: ok2031,
          gold2032Exists: at2032,
          gold2032Absent: !at2032,
        };
        flushSidecar();
        // Scaffold + dig target at Y=500.
        await ctx.rcon.command(
          "execute in minecraft:overworld run fill 159 499 159 161 499 161 minecraft:stone"
        );
        await setBlock(161, 500, 160, "minecraft:iron_block");
        await ctx.sleep(1000);
        const missing = [];
        if (!ok500) missing.push("160,500,160 diamond_block");
        if (!ok1000) missing.push("160,1000,160 emerald_block");
        if (!ok2031) missing.push("160,2031,160 gold_block");
        if (at2032) missing.push("160,2032,160 must be absent (height 2032 ceiling)");
        if (missing.length > 0) throw new Error(`high block checks failed: ${missing.join("; ")}`);
        return "Y=500/1000/2031 confirmed, Y=2032 absent";
      }, 120_000);

      await ctx.step("trial-a join bots + op", async () => {
        const first = await joinBot(BOT1);
        bot1 = first.bot;
        const second = await joinBot(BOT2);
        bot2 = second.bot;
        await ctx.rcon.command(`op ${BOT1}`);
        return `${first.detail} | ${second.detail}`;
      }, 240_000);

      await ctx.step("trial-a dig iron_block at Y=500 with bot1", async () => {
        await ctx.rcon.command(`give ${BOT1} minecraft:iron_pickaxe 1`);
        await ctx.rcon.command(`tp ${BOT1} 160.5 500 160.5`);
        await ctx.sleep(2500);
        try {
          bot1.setControlState("jump", false);
        } catch {
          // ignore
        }
        const pick = (bot1.inventory.items() || []).find((item) => item && item.name === "iron_pickaxe");
        if (pick) {
          try {
            await bot1.equip(pick, "hand");
          } catch (err) {
            ctx.note(`equip iron_pickaxe failed (continuing): ${err.message}`);
          }
        } else {
          ctx.note("iron_pickaxe not found in bot1 inventory (continuing with bare hands)");
        }
        let block = null;
        let blockName = "";
        for (let attempt = 0; attempt < 20; attempt += 1) {
          block = bot1.blockAt(vec(bot1, 161, 500, 160));
          blockName = block && block.name ? block.name : "";
          if (blockName === "iron_block") break;
          await ctx.sleep(500);
        }
        if (blockName !== "iron_block") {
          throw new Error(`dig target 161,500,160 is '${blockName || "unknown"}', expected iron_block`);
        }
        try {
          await bot1.lookAt(block.position.offset(0.5, 0.5, 0.5), true);
        } catch {
          // lookAt is best-effort; dig() aims again internally.
        }
        await Promise.race([
          bot1.dig(block),
          ctx.sleep(30_000).then(() => {
            throw new Error("dig iron_block at Y=500 timed out after 30s");
          }),
        ]);
        await ctx.sleep(1000);
        const afterName = (() => {
          const after = bot1.blockAt(vec(bot1, 161, 500, 160));
          return after && after.name ? after.name : "unknown";
        })();
        const isAir = await blockExistsAt(161, 500, 160, "minecraft:air");
        sidecar.checks.digY500 = {
          before: blockName,
          afterBotView: afterName,
          airConfirmedByRcon: isAir,
        };
        flushSidecar();
        if (!isAir) {
          throw new Error(`161,500,160 is not air after dig (bot view=${afterName})`);
        }
        return `dug iron_block at Y=500, after=${afterName}, RCON air=true`;
      }, 180_000);

      await ctx.step("trial-a FuguMap high-altitude pin at Y=500", async () => {
        const status = await checkMapStatus(bot1, "mapStatusY500");
        const addLines = await collectCommand(
          bot1,
          "/map pin add HighPin500",
          (ls) => ls.some((line) => line.includes("HighPin500") || line.includes("ピン")),
          12_000
        );
        const listLines = await collectCommand(
          bot1,
          "/map pin list",
          (ls) => ls.some((line) => line.includes("HighPin500")),
          12_000
        );
        const removeLines = await collectCommand(
          bot1,
          "/map pin remove 1",
          (ls) => ls.length > 0,
          8_000
        );
        await ctx.sleep(4000);
        const scan = ctx.log.scanErrors();
        const blocks = Array.isArray(scan.lines) ? scan.lines : [];
        const fuguMapErrors = blocks.filter((block) => /FuguMap/.test(String(block.text || "")));
        sidecar.checks.fuguMapHighAltitude = {
          status: oneLine(status, 300),
          pinAddLines: addLines.slice(0, 20),
          pinListLines: listLines.slice(0, 20),
          pinListHasHighPin500: listLines.some((line) => line.includes("HighPin500")),
          pinRemoveLines: removeLines.slice(0, 20),
          fuguMapErrorCountAfterDebounce: fuguMapErrors.length,
          fuguMapErrorSamples: fuguMapErrors.slice(0, 5).map((block) => oneLine(block.text, 300)),
        };
        flushSidecar();
        const pinJoined = `${addLines.join("\n")}\n${listLines.join("\n")}`;
        if (UNKNOWN_COMMAND_RE.test(pinJoined)) {
          throw new Error(`/map pin looks unknown at Y=500: ${oneLine(pinJoined, 300)}`);
        }
        if (!sidecar.checks.fuguMapHighAltitude.pinListHasHighPin500) {
          throw new Error(`HighPin500 not in /map pin list at Y=500: ${oneLine(listLines.join(" | "), 300)}`);
        }
        if (fuguMapErrors.length > 0) {
          throw new Error(`FuguMap errors after Y=500 pin: ${oneLine(fuguMapErrors[0].text, 300)}`);
        }
        return `map status + HighPin500 add/list OK, FuguMap errors=0`;
      }, 180_000);

      await ctx.step("trial-a WorldEdit + WorldGuard at Y=1200", async () => {
        await setBlock(160, 1199, 160, "minecraft:stone");
        await ctx.rcon.command(`tp ${BOT1} 160.5 1200 160.5`);
        await ctx.sleep(2500);
        const pos1Lines = await collectCommand(bot1, "//pos1 162,1200,162", null, 3000);
        const pos2Lines = await collectCommand(bot1, "//pos2 163,1201,163", null, 3000);
        const setLines = await collectCommand(
          bot1,
          "//set sea_lantern",
          (ls) => ls.some((line) => /sea_lantern|set|設定/i.test(line)),
          8000
        );
        await ctx.sleep(1500);
        const seaLanternOk = await blockExistsAt(162, 1200, 162, "minecraft:sea_lantern", "E4_WE_OK_1200");
        const defineLines = await collectCommand(
          bot1,
          "/rg define high_e4_rg",
          (ls) => ls.some((line) => /high_e4_rg|region|リージョン/i.test(line)),
          12_000
        );
        const infoLines = await collectCommand(
          bot1,
          "/rg info high_e4_rg",
          (ls) => ls.some((line) => line.includes("high_e4_rg")),
          12_000
        );
        const saveLines = await collectCommand(bot1, "/rg save", (ls) => ls.some((line) => /save|\u4fdd\u5b58/i.test(line)), 8_000);
        let rconInfo = "";
        let rgOk = infoLines.some((line) => line.includes("high_e4_rg"));
        if (!rgOk) {
          rconInfo = stripColor(await ctx.rcon.command("rg info -w world high_e4_rg"));
          rgOk = rconInfo.includes("high_e4_rg");
        }
        sidecar.checks.worldEditGuardY1200 = {
          pos1Lines: pos1Lines.slice(0, 10),
          pos2Lines: pos2Lines.slice(0, 10),
          setLines: setLines.slice(0, 10),
          seaLanternAt162_1200_162: seaLanternOk,
          rgDefineLines: defineLines.slice(0, 20),
          rgInfoBotLines: infoLines.slice(0, 30),
          rgInfoRcon: clip(rconInfo, 2000),
          rgOk,
        };
        sidecar.checks.worldEditGuardY1200.rgSaveLines = saveLines.slice(0, 10);
        flushSidecar();
        if (!seaLanternOk) {
          throw new Error("WorldEdit //set sea_lantern did not place sea_lantern at 162,1200,162");
        }
        if (!rgOk) {
          throw new Error(
            `WorldGuard region high_e4_rg not confirmed (bot=${oneLine(infoLines.join(" | "), 300)} rcon=${oneLine(rconInfo, 300)})`
          );
        }
        return "WorldEdit selection/set at Y=1200 OK, WorldGuard high_e4_rg OK";
      }, 180_000);

      await ctx.step("trial-a unload/save + log scan", async () => {
        await ctx.rcon.command(`tp ${BOT1} 0.5 100 0.5`);
        await ctx.rcon.command(`tp ${BOT2} 2.5 100 0.5`);
        await ctx.rcon.command("execute in minecraft:overworld run forceload remove all");
        await ctx.rcon.command("save-all flush");
        await ctx.sleep(3000);
        const scan = logScanCheck("trialAWriteFinal");
        const blocks = Array.isArray(scan.lines) ? scan.lines : [];
        const namedErrors = blocks.filter((block) =>
          /Chunky|FuguMap|WorldEdit|WorldGuard/i.test(String(block.text || ""))
        );
        sidecar.logScans.trialAWriteNamedErrors = {
          count: namedErrors.length,
          samples: namedErrors.slice(0, 10).map((block) => oneLine(block.text, 300)),
        };
        flushSidecar();
        if (namedErrors.length > 0) {
          throw new Error(`Chunky/FuguMap/WorldEdit/WorldGuard error blocks=${namedErrors.length}: ${oneLine(namedErrors[0].text, 300)}`);
        }
        return `newErrorCount=${scan.total} loadFail=0 fuguVia=0 namedErrors=0`;
      }, 90_000);
    } else if (phase === "trial_a_verify_persist") {
      await ctx.step("verify-persist forceload + 4 blocks survive restart", async () => {
        await ctx.rcon.command("execute in minecraft:overworld run forceload add 160 160");
        await ctx.sleep(2000);
        const diamond500 = await blockExistsAt(160, 500, 160, "minecraft:diamond_block", "E4_PERSIST_500");
        const emerald1000 = await blockExistsAt(160, 1000, 160, "minecraft:emerald_block", "E4_PERSIST_1000");
        const gold2031 = await blockExistsAt(160, 2031, 160, "minecraft:gold_block", "E4_PERSIST_2031");
        const seaLantern = await blockExistsAt(162, 1200, 162, "minecraft:sea_lantern", "E4_PERSIST_WE1200");
        sidecar.blockChecks.persistAfterRestart = {
          diamond500,
          emerald1000,
          gold2031,
          seaLantern1200: seaLantern,
        };
        flushSidecar();
        const missing = [];
        if (!diamond500) missing.push("160,500,160 diamond_block");
        if (!emerald1000) missing.push("160,1000,160 emerald_block");
        if (!gold2031) missing.push("160,2031,160 gold_block");
        if (!seaLantern) missing.push("162,1200,162 sea_lantern");
        if (missing.length > 0) {
          throw new Error(`persist FAIL, missing after restart: ${missing.join("; ")}`);
        }
        return "all 4 high blocks persist after full restart";
      }, 120_000);

      await ctx.step("verify-persist join bots + chat + map status", async () => {
        const first = await joinBot(BOT1);
        bot1 = first.bot;
        const second = await joinBot(BOT2);
        bot2 = second.bot;
        const chat = await chatBetweenBots();
        await ctx.rcon.command(`op ${BOT1}`);
        const map = await checkMapStatus(bot1, "mapStatusPersist");
        return `${chat} map=${map}`;
      }, 240_000);

      await ctx.step("verify-persist WorldGuard region survives restart", async () => {
        const regionsYmlPath = serverDir ? path.join(serverDir, "plugins", "WorldGuard", "worlds", "world", "regions.yml") : "";
        const regionsYmlExists = regionsYmlPath ? fs.existsSync(regionsYmlPath) : false;
        const regionsYmlContent = regionsYmlExists ? fs.readFileSync(regionsYmlPath, "utf8") : "";
        const regionsYmlHasRegion = regionsYmlContent.includes("high_e4_rg");
        const regionsYmlHasY1200 = regionsYmlContent.includes("1200");
        const infoLines = await collectCommand(bot1, "/rg info high_e4_rg", (ls) => ls.some((line) => line.includes("high_e4_rg")), 12_000);
        const infoJoined = infoLines.join("\n");
        const botInfoHasRegion = infoJoined.includes("high_e4_rg");
        const botInfoHasY1200 = infoJoined.includes("1200");
        const ok =
          botInfoHasRegion &&
          botInfoHasY1200 &&
          (!serverDir || (regionsYmlHasRegion && regionsYmlHasY1200));
        sidecar.checks.regionPersist = { regionsYmlPath, regionsYmlExists, regionsYmlHasRegion, regionsYmlHasY1200, botInfoLines: infoLines.slice(0, 30), ok };
        flushSidecar();
        if (!ok) {
          throw new Error(
            `WorldGuard region high_e4_rg did not survive restart (regionsYmlPath=${regionsYmlPath} regionsYmlExists=${regionsYmlExists} regionsYmlHasRegion=${regionsYmlHasRegion} regionsYmlHasY1200=${regionsYmlHasY1200} botInfoHasRegion=${botInfoHasRegion} botInfoHasY1200=${botInfoHasY1200}): ${oneLine(infoJoined, 300)}`
          );
        }
        return `regions.yml high_e4_rg+Y1200 OK, bot /rg info high_e4_rg+Y1200 OK: ${oneLine(infoJoined, 300)}`;
      }, 45_000);

      await ctx.step("verify-persist cleanup + log scan", async () => {
        await ctx.rcon.command("execute in minecraft:overworld run forceload remove all");
        await ctx.rcon.command("save-all flush");
        const scan = logScanCheck("verifyPersistFinal");
        return `newErrorCount=${scan.total} loadFail=0 fuguVia=0`;
      }, 60_000);
    } else {
      // trial_a_post_removal: no-build-limit JAR removed. Facts are recorded, not
      // forced to PASS/FAIL for disappearing high blocks (expected rollback impact).
      await ctx.step(
        "post-removal plugins (no-build-limit absent)",
        async () => {
          const pluginsText = await assertPlugins(
            { present: [], absent: ["no-build-limit"] },
            "pluginsPostRemoval"
          );
          sidecar.checks.postRemovalBasePresent = Object.fromEntries(
            BASE_PLUGINS.map((name) => [name, hasPluginInText(pluginsText, name)])
          );
          flushSidecar();
          return "no-build-limit absent";
        },
        45_000
      );

      await ctx.step("post-removal fact checks (normal height + high blocks)", async () => {
        await ctx.rcon.command("execute in minecraft:overworld run forceload add 160 160");
        await ctx.sleep(3000);
        await setBlock(160, -64, 160, "minecraft:bedrock");
        await ctx.sleep(1000);
        const bedrockLow = await blockExistsAt(160, -64, 160, "minecraft:bedrock");
        const diamond500 = await blockExistsAt(160, 500, 160, "minecraft:diamond_block");
        const emerald1000 = await blockExistsAt(160, 1000, 160, "minecraft:emerald_block");
        const gold2031 = await blockExistsAt(160, 2031, 160, "minecraft:gold_block");
        sidecar.postRemoval = {
          recordedAt: new Date().toISOString(),
          note: "High blocks vanishing after JAR removal is the expected standard height=384 rollback impact; recorded as facts, not FAIL.",
          "normalHeightBedrockAt160_-64_160": bedrockLow,
          highBlocks: {
            diamond500: diamond500,
            emerald1000: emerald1000,
            gold2031: gold2031,
          },
        };
        flushSidecar();
        return `bedrockLow=${bedrockLow} diamond500=${diamond500} emerald1000=${emerald1000} gold2031=${gold2031}`;
      }, 120_000);

      await ctx.step("post-removal full latest.log scan (from byte 0)", async () => {
        let full = "";
        try {
          full = stripColor(fs.readFileSync(latestLogPath, "utf8"));
        } catch (err) {
          throw new Error(`cannot read full latest.log: ${err.message}`);
        }
        const lines = full.split(/\r?\n/);
        const warnErrorLines = lines.filter(
          (line) => /\b(WARN|ERROR|SEVERE)\b/.test(line) || /Exception/.test(line)
        );
        const relevantRe = /chunk|section|height|dimension|Poi|Region|WorldGuard|FuguMap/i;
        const relevant = warnErrorLines.filter((line) => relevantRe.test(line));
        sidecar.postRemovalFullLogScan = {
          totalLines: lines.length,
          warnErrorExceptionTotal: warnErrorLines.length,
          relevantCount: relevant.length,
          relevantSamples: relevant.slice(0, 30).map((line) => oneLine(line, 400)),
          warnErrorSamples: warnErrorLines.slice(0, 20).map((line) => oneLine(line, 400)),
        };
        flushSidecar();
        return `relevant=${relevant.length} warnErrorTotal=${warnErrorLines.length}`;
      }, 60_000);

      await ctx.step("post-removal join bots + chat (no crash)", async () => {
        const first = await joinBot(BOT1);
        bot1 = first.bot;
        const second = await joinBot(BOT2);
        bot2 = second.bot;
        const chat = await chatBetweenBots();
        return `${chat} | ${first.detail} | ${second.detail}`;
      }, 240_000);
    }
  } finally {
    // Always deop fugubot1, even if this run never op'ed it (idempotent on RCON).
    try {
      await ctx.rcon.command(`deop ${BOT1}`);
    } catch (err) {
      ctx.note(`deop ${BOT1} failed: ${err.message}`);
    }
    flushSidecar();
  }
}
