// B-243c-e4 Trial B: AdvancedReplay 1.8.20 + ProtocolLib #779 coexistence with the
// Fugu baseline (PacketEvents 2.15.1 + InteractiveChat + FuguDiscordHub). Bots:
// fugubot1 / fugubot2 only. Measures a ~20s two-bot /replay recording (file size,
// KB/min, Paper JVM CPU seconds delta, MSPT/spark heap before-during-after) into
// the sidecar JSON `${FUGU_EVIDENCE}.trial-b.json`, rewritten atomically per step.

import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";

export const budgetMs = 6 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const REQUIRED_PLUGINS = [
  "AdvancedReplay",
  "ProtocolLib",
  "packetevents",
  "InteractiveChat",
  "InteractiveChat-PacketEvents",
  "FuguDiscordHub",
  "FuguCore",
];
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
  const result = { rawLines: [], memoryUsage: null, heap: null };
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
  const evidencePath = process.env.FUGU_EVIDENCE || "";
  const sidecarPath = evidencePath ? `${evidencePath}.trial-b.json` : "";
  const serverDir = process.env.FUGU_LOG ? path.dirname(path.dirname(process.env.FUGU_LOG)) : "";
  const latestLogPath = serverDir ? path.join(serverDir, "logs", "latest.log") : "";

  const sidecar = {
    scenario: "b243c-e4-trial-b",
    startedAt: new Date().toISOString(),
    serverDir,
    latestLogPath,
    pluginsReplies: {},
    checks: {},
    metrics: {},
    logScans: {},
    recording: null,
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

  function readFullLatestLog() {
    if (!latestLogPath || !fs.existsSync(latestLogPath)) return "";
    return stripColor(fs.readFileSync(latestLogPath, "utf8"));
  }

  function getOsProcessMetrics() {
    const port = Number(process.env.FUGU_MC_PORT || 0);
    const escapedServerDir = String(serverDir || "").replace(/'/g, "''");
    // Primary identification: PID LISTENING on FUGU_MC_PORT (this run's Paper JVM).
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
    const javaHome = process.env.JAVA_HOME || "";
    const javaHomeJcmd = javaHome ? path.join(javaHome, "bin", "jcmd.exe") : "";
    let jcmdExe = "jcmd";
    if (javaHomeJcmd && fs.existsSync(javaHomeJcmd)) {
      jcmdExe = javaHomeJcmd;
    } else if (fs.existsSync("C:\\fugu-work\\tools\\jdk-25\\bin\\jcmd.exe")) {
      jcmdExe = "C:\\fugu-work\\tools\\jdk-25\\bin\\jcmd.exe";
    }
    const output = execFileSync(jcmdExe, [String(pid), "GC.heap_info"], {
      encoding: "utf8",
      timeout: 15_000,
    });
    const outputLines = String(output ?? "").split(/\r?\n/);
    const rawLine =
      outputLines.find((line) => /heap/i.test(line) && /used\s+[\d,]+\s*K\b/i.test(line)) ||
      outputLines.find((line) => /used\s+[\d,]+\s*K\b/i.test(line)) ||
      "";
    if (!rawLine) {
      throw new Error(`jcmd GC.heap_info: no heap used line found (output=${oneLine(output, 300)})`);
    }
    const parseKb = (re) => {
      const match = rawLine.match(re);
      return match ? Number(String(match[1]).replace(/,/g, "")) : null;
    };
    const usedKb = parseKb(/used\s+([\d,]+)\s*K\b/i);
    if (usedKb === null || !Number.isFinite(usedKb)) {
      throw new Error(`jcmd GC.heap_info: failed to parse used KiB from: ${oneLine(rawLine, 400)}`);
    }
    const committedKbRaw = parseKb(/committed\s+([\d,]+)\s*K\b/i);
    const reservedKbRaw = parseKb(/reserved\s+([\d,]+)\s*K\b/i);
    const totalKbRaw = parseKb(/\btotal\s+(?:reserved\s+)?([\d,]+)\s*K\b/i);
    const committedKb =
      committedKbRaw !== null ? committedKbRaw : reservedKbRaw === null ? totalKbRaw : null;
    const maxKb =
      reservedKbRaw !== null ? reservedKbRaw : totalKbRaw !== null ? totalKbRaw : committedKb;
    const kbToMb = (kb) =>
      kb === null || kb === undefined ? null : Math.round((kb / 1024) * 1000) / 1000;
    return {
      usedMb: kbToMb(usedKb),
      committedMb: kbToMb(committedKb),
      maxMb: kbToMb(maxKb),
      rawLine: oneLine(rawLine, 400),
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
        if (jcmdHeap) {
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
          sparkMemory.rawLines.push(oneLine(jcmdHeap.rawLine, 400));
        }
      } catch (err) {
        ctx.note(`jcmd GC.heap_info fallback failed (pid=${osProcess.pid}): ${err.message}`);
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

  async function joinBot(name) {
    const logWait = ctx.log.waitFor(joinPattern(name), 90_000);
    logWait.catch(() => {});
    const bot = await ctx.bots.join(name, 90_000);
    const line = await logWait;
    const state = ctx.bots.state(bot);
    return { bot, detail: `${oneLine(line, 160)} health=${state.health} food=${state.food}` };
  }

  function scanFullLogForProtocol() {
    const full = readFullLatestLog();
    const lines = full.split(/\r?\n/);
    const keywords = ["ProtocolLib", "AdvancedReplay", "Replay", "PacketEvents", "FuzzyReflection", "FieldAccessException", "Reflect"];
    const counts = {};
    for (const keyword of keywords) {
      const re = new RegExp(escapeRegExp(keyword), "i");
      counts[keyword] = lines.filter((line) => re.test(line) && /\b(INFO|WARN|ERROR|SEVERE)\b|Exception/.test(line)).length;
    }
    const relevant = lines.filter(
      (line) =>
        /ProtocolLib|AdvancedReplay|\bReplay\b|PacketEvents|FuzzyReflection|FieldAccessException|Reflect/i.test(line) &&
        (/\b(INFO|WARN|ERROR|SEVERE)\b/.test(line) || /Exception/.test(line))
    );
    const failLines = lines.filter(
      (line) =>
        /ProtocolLib|AdvancedReplay/i.test(line) &&
        (/\b(ERROR|SEVERE)\b/.test(line) || /Unhandled exception/i.test(line))
    );
    return {
      totalLines: lines.length,
      counts,
      relevantCount: relevant.length,
      relevantSamples: relevant.slice(0, 30).map((line) => oneLine(line, 400)),
      errorCount: failLines.length,
      errorSamples: failLines.slice(0, 30).map((line) => oneLine(line, 400)),
    };
  }

  try {
    flushSidecar();

    await ctx.step("trial-b plugins present", async () => {
      let combined = stripColor(await ctx.rcon.command("plugins"));
      const replies = { plugins: combined };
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
      const missing = REQUIRED_PLUGINS.filter((name) => !hasPluginInText(combined, name));
      sidecar.checks.pluginsTrialB = {
        required: REQUIRED_PLUGINS,
        missing,
      };
      flushSidecar();
      if (!combined.trim()) throw new Error("empty plugins reply");
      if (missing.length > 0) throw new Error(`plugins missing [${missing.join(", ")}]`);
      return REQUIRED_PLUGINS.join(", ");
    }, 45_000);

    await ctx.step("trial-b protocol version + full log protocol scan", async () => {
      let protocolVersion = "";
      try {
        protocolVersion = stripColor(await ctx.rcon.command("protocol version"));
      } catch (err) {
        protocolVersion = `ERROR ${err.message}`;
      }
      const scan = scanFullLogForProtocol();
      sidecar.checks.protocolVersionReply = clip(protocolVersion, 3000);
      sidecar.logScans.protocolFullLog = scan;
      flushSidecar();
      if (scan.errorCount > 0) {
        throw new Error(
          `ProtocolLib/AdvancedReplay ERROR or Unhandled exception count=${scan.errorCount}: ${oneLine(scan.errorSamples[0], 300)}`
        );
      }
      return `protocol version=${oneLine(protocolVersion, 160)} relevant=${scan.relevantCount} errors=0`;
    }, 90_000);

    await ctx.step("trial-b join bots + op + before_recording metrics", async () => {
      const first = await joinBot(BOT1);
      bot1 = first.bot;
      const second = await joinBot(BOT2);
      bot2 = second.bot;
      await ctx.rcon.command(`op ${BOT1}`);
      const metrics = await sampleMetrics(ctx, serverDir, "before_recording");
      return `${first.detail} | ${second.detail} osPid=${metrics.osProcess ? metrics.osProcess.pid : "null"}`;
    }, 240_000);

    await ctx.step("trial-b coexistence chat + [pos] + balance", async () => {
      const token = `fugu-e4-trial-b-${Date.now()}`;
      const heardChat = ctx.bots.waitMessage(bot2, (text) => text.includes(token), 20_000);
      await ctx.sleep(3500);
      bot1.chat(token);
      const chatReply = await heardChat;

      const heardPos = ctx.bots.waitMessage(
        bot2,
        (text) =>
          text.includes("座標") ||
          /-?\d+\s*,\s*-?\d+(?:\.\d+)?\s*,\s*-?\d+/.test(text) ||
          (text.includes("[pos]") && text.length > 12),
        20_000
      );
      await ctx.sleep(3500);
      bot1.chat("[pos]");
      const posReply = await heardPos;

      const heardBalance = ctx.bots.waitMessage(
        bot1,
        (text) => /残高|所持金|balance/i.test(text),
        20_000
      );
      await ctx.sleep(3500);
      bot1.chat("/fugu balance");
      const balanceReply = await heardBalance;
      if (UNKNOWN_COMMAND_RE.test(balanceReply)) {
        throw new Error(`/fugu balance looks unknown: ${oneLine(balanceReply, 200)}`);
      }
      sidecar.checks.coexistence = {
        chatTokenReply: oneLine(chatReply, 300),
        posReplyBot2: oneLine(posReply, 500),
        balanceReply: oneLine(balanceReply, 300),
      };
      flushSidecar();
      return `chat=${oneLine(chatReply, 100)} pos=${oneLine(posReply, 160)} balance=${oneLine(balanceReply, 120)}`;
    }, 120_000);

    await ctx.step("/replay start -> ~20s recording -> stop + file/metrics", async () => {
      await ctx.rcon.command(
        "execute in minecraft:overworld run fill 8 99 8 14 99 14 minecraft:stone"
      );
      await ctx.rcon.command(`tp ${BOT1} 10.5 100 10.5`);
      await ctx.rcon.command(`tp ${BOT2} 12.5 100 10.5`);
      await ctx.sleep(2000);

      const name = `e4rec_${Date.now() % 100000}`;
      const tStart = Date.now();
      let cpuStartSeconds = null;
      try {
        cpuStartSeconds = getOsProcessMetrics().totalProcessorTimeSeconds;
      } catch (err) {
        ctx.note(`recording start CPU sample failed: ${err.message}`);
      }
      const startReply = stripColor(await ctx.rcon.command(`replay start ${name}`));
      sidecar.recording = {
        name,
        tStartIso: new Date(tStart).toISOString(),
        cpuStartSeconds,
        startReply: clip(startReply, 2000),
      };
      flushSidecar();

      let sampledDuring = false;
      let iteration = 0;
      let inventoryGiven = false;
      try {
        while (Date.now() - tStart < 20_000) {
          iteration += 1;
          const elapsed = Date.now() - tStart;

          // Movement: short controlled bursts inside the 8..14 platform, then stop.
          try {
            bot1.setControlState("forward", true);
            bot1.look((iteration * 0.7) % (Math.PI * 2), 0, true);
            bot1.swingArm();
            await ctx.sleep(600);
            bot1.setControlState("forward", false);
            bot1.setControlState("back", true);
            await ctx.sleep(400);
            bot1.setControlState("back", false);
          } catch {
            // movement is best-effort inside the recording loop
          }
          try {
            bot2.setControlState("jump", true);
            bot2.look((iteration * -0.5) % (Math.PI * 2), 0, true);
            bot2.swingArm();
            await ctx.sleep(350);
            bot2.setControlState("jump", false);
          } catch {
            // best-effort
          }

          if (!inventoryGiven) {
            inventoryGiven = true;
            await ctx.rcon.command(`give ${BOT1} minecraft:bread 8`);
            await ctx.rcon.command(`give ${BOT1} minecraft:cobblestone 8`);
            await ctx.sleep(600);
            try {
              bot1.setQuickBarSlot(0);
              await ctx.sleep(300);
              bot1.setQuickBarSlot(1);
              await ctx.sleep(300);
              const stack = (bot1.inventory.items() || []).find(
                (item) => item && item.name === "cobblestone"
              );
              if (stack && typeof bot1.tossStack === "function") {
                await bot1.tossStack(stack);
              }
            } catch (err) {
              ctx.note(`inventory action during recording failed (continuing): ${err.message}`);
            }
          }

          if (iteration % 3 === 1) {
            try {
              await ctx.rcon.command("execute in minecraft:overworld run setblock 11 100 11 minecraft:dirt");
              await ctx.sleep(400);
              const block = bot1.blockAt(vec(bot1, 11, 100, 11));
              if (block && block.name === "dirt") {
                try {
                  await bot1.lookAt(block.position.offset(0.5, 0.5, 0.5), true);
                } catch {
                  // best-effort
                }
                await bot1.dig(block);
              }
            } catch (err) {
              ctx.note(`block place/dig during recording failed (continuing): ${err.message}`);
            }
          }

          if (iteration % 2 === 0) {
            const chatToken = `e4rec-chat-${name}-${iteration}`;
            try {
              const heard = ctx.bots.waitMessage(bot2, (text) => text.includes(chatToken), 4000);
              heard.catch(() => {});
              bot1.chat(chatToken);
              await heard;
            } catch {
              ctx.note(`recording chat ${iteration} not heard by bot2 within 4s (continuing)`);
            }
          }

          // Re-anchor on the platform periodically so bursts cannot walk off.
          if (iteration % 4 === 0) {
            try {
              await ctx.rcon.command(`tp ${BOT1} 10.5 100 10.5`);
              await ctx.rcon.command(`tp ${BOT2} 12.5 100 10.5`);
            } catch {
              // best-effort
            }
          }

          if (!sampledDuring && elapsed >= 14_000) {
            sampledDuring = true;
            await sampleMetrics(ctx, serverDir, "during_recording");
          } else {
            await ctx.sleep(700);
          }
        }
        if (!sampledDuring) {
          await sampleMetrics(ctx, serverDir, "during_recording");
          sampledDuring = true;
        }
      } finally {
        for (const bot of [bot1, bot2]) {
          if (!bot) continue;
          for (const control of ["forward", "back", "jump", "left", "right"]) {
            try {
              bot.setControlState(control, false);
            } catch {
              // ignore
            }
          }
        }
      }

      const stopReply = stripColor(await ctx.rcon.command(`replay stop ${name}`));
      const recordingDurationMs = Date.now() - tStart;
      const afterMetrics = await sampleMetrics(ctx, serverDir, "after_recording");

      let listReply = "";
      let infoReply = "";
      try {
        listReply = stripColor(await ctx.rcon.command("replay list"));
      } catch (err) {
        listReply = `ERROR ${err.message}`;
      }
      try {
        infoReply = stripColor(await ctx.rcon.command(`replay info ${name}`));
      } catch (err) {
        infoReply = `ERROR ${err.message}`;
      }

      const replayFilePath = path.join(
        serverDir,
        "plugins",
        "AdvancedReplay",
        "replays",
        `${name}.replay`
      );
      let fileBytes = 0;
      let fileFound = false;
      const pollDeadline = Date.now() + 10_000;
      while (Date.now() < pollDeadline) {
        try {
          const stat = fs.statSync(replayFilePath);
          fileBytes = stat.size;
          if (fileBytes > 0) {
            fileFound = true;
            break;
          }
        } catch {
          // not generated yet; keep polling
        }
        await ctx.sleep(500);
      }

      const before = sidecar.metrics.before_recording || {};
      const during = sidecar.metrics.during_recording || {};
      const after = sidecar.metrics.after_recording || {};
      const cpuEndSeconds =
        afterMetrics && afterMetrics.osProcess
          ? afterMetrics.osProcess.totalProcessorTimeSeconds
          : null;
      const cpuSecondsDelta =
        cpuStartSeconds !== null && cpuEndSeconds !== null && cpuEndSeconds !== undefined
          ? Number(cpuEndSeconds) - Number(cpuStartSeconds)
          : null;
      const fileKB = fileBytes / 1024;
      const kbPerMinute =
        recordingDurationMs > 0 ? (fileBytes / 1024) / (recordingDurationMs / 60000) : null;
      const avgCpuCoresEquivalent =
        cpuSecondsDelta !== null && recordingDurationMs > 0
          ? cpuSecondsDelta / (recordingDurationMs / 1000)
          : null;
      const msptAvg = (entry) => {
        const value = entry && entry.mspt ? entry.mspt.avg5s : null;
        return value === null || value === undefined ? null : Number(value);
      };
      const msptBefore = msptAvg(before);
      const msptDuring = msptAvg(during);
      const msptAfter = msptAvg(after);
      const msptDelta = (a, b) => (a === null || b === null ? null : Number(a) - Number(b));

      sidecar.recording = {
        ...(sidecar.recording || {}),
        name,
        replayFilePath,
        fileFound,
        fileBytes,
        fileKB,
        recordingDurationMs,
        kbPerMinute,
        cpuStartSeconds,
        cpuEndSeconds: cpuEndSeconds === undefined ? null : cpuEndSeconds,
        cpuSecondsDelta,
        avgCpuCoresEquivalent,
        cpuCoresEquivalent: avgCpuCoresEquivalent,
        msptBefore5sAvg: msptBefore,
        msptDuring5sAvg: msptDuring,
        msptAfter5sAvg: msptAfter,
        msptDuringMinusBefore: msptDelta(msptDuring, msptBefore),
        msptAfterMinusBefore: msptDelta(msptAfter, msptBefore),
        stopReply: clip(stopReply, 2000),
        replayListReply: clip(listReply, 4000),
        replayInfoReply: clip(infoReply, 4000),
        iterations: iteration,
        sampledDuring,
      };
      flushSidecar();

      if (!fileFound || fileBytes <= 0) {
        throw new Error(
          `replay file missing or empty after stop: ${replayFilePath} bytes=${fileBytes} list=${oneLine(listReply, 200)}`
        );
      }
      return (
        `name=${name} durationMs=${recordingDurationMs} bytes=${fileBytes} ` +
        `kbPerMin=${kbPerMinute} cpuDeltaSec=${cpuSecondsDelta} cpuCores=${avgCpuCoresEquivalent}`
      );
    }, 240_000);

    await ctx.step("trial-b final log scan", async () => {
      const scan = ctx.log.scanErrors();
      const blocks = Array.isArray(scan.lines) ? scan.lines : [];
      const loadFails = blocks.filter((block) => LOAD_FAIL_RE.test(String(block.text || "")));
      sidecar.logScans.finalScanErrors = {
        total: scan.total,
        fuguOrViaCount: scan.fuguOrViaCount,
        loadFailCount: loadFails.length,
        loadFailSamples: loadFails.slice(0, 5).map((block) => oneLine(block.text, 400)),
      };
      const full = readFullLatestLog();
      const logBlocks = [];
      for (const line of full.split(/\r?\n/)) {
        if (/^\[\d{2}:\d{2}:\d{2}/.test(line) || logBlocks.length === 0) {
          logBlocks.push(line);
        } else {
          logBlocks[logBlocks.length - 1] += `\n${line}`;
        }
      }
      const packetEventsUpdateCheckBlocks = logBlocks.filter(
        (blockText) =>
          (blockText.includes(
            "com.github.retrooper.packetevents.util.updatechecker.UpdateChecker"
          ) &&
            blockText.includes("Failed to parse packetevents version!")) ||
          /\[InteractiveChat(?:-PacketEvents)?\][^\r\n]*Failed to fetch latest version:/i.test(
            blockText
          )
      );
      const ignoredPacketEventsUpdateCheckSet = new Set(packetEventsUpdateCheckBlocks);
      const packetErrorBlocks = logBlocks.filter(
        (blockText) =>
          !ignoredPacketEventsUpdateCheckSet.has(blockText) &&
          /ProtocolLib|PacketEvents|AdvancedReplay|Netty/i.test(blockText) &&
          (/\b(ERROR|SEVERE)\b/.test(blockText) || /Exception|Unhandled exception/i.test(blockText))
      );
      sidecar.logScans.ignoredPacketEventsUpdateCheck = {
        count: packetEventsUpdateCheckBlocks.length,
        samples: packetEventsUpdateCheckBlocks
          .slice(0, 30)
          .map((blockText) => oneLine(blockText, 400)),
      };
      const packetErrors = packetErrorBlocks;
      sidecar.logScans.finalFullLogPacketErrors = {
        count: packetErrors.length,
        samples: packetErrors.slice(0, 30).map((blockText) => oneLine(blockText, 400)),
      };
      flushSidecar();
      if (loadFails.length > 0) {
        throw new Error(`final log scan: load failures=${loadFails.length}: ${oneLine(loadFails[0].text, 300)}`);
      }
      if (scan.fuguOrViaCount > 0) {
        throw new Error(`final log scan: fugu/via errors=${scan.fuguOrViaCount}`);
      }
      if (packetErrors.length > 0) {
        throw new Error(
          `final full-log packet exceptions=${packetErrors.length}: ${oneLine(packetErrors[0], 300)}`
        );
      }
      return `newErrorCount=${scan.total} loadFail=0 fuguVia=0 packetErrors=0`;
    }, 90_000);
  } finally {
    try {
      await ctx.rcon.command(`deop ${BOT1}`);
    } catch (err) {
      ctx.note(`deop ${BOT1} failed: ${err.message}`);
    }
    flushSidecar();
  }
}
