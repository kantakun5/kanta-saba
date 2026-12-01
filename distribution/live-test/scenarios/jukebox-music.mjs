// B-131 Music Jukebox live verification on the verify 26.2 server.
// Uses ONLY fugubot1 and fugubot2. Refuses any production-looking FUGU_SERVER.
//
// Coverage:
//   1. Plugin load, /jb status metrics, and zero secret/token leakage.
//   2. Synthetic 10s 440Hz+beat stereo Ogg Opus (ffmpeg) + 512x512 PNG cover +
//      valid .viz fixture seeded into verify plugins/FuguJukebox/ + /jb reload,
//      SSRF/allowlist guard (/jb add http://127.0.0.1:8787/secret rejected),
//      and post-import album management (create/add/rename/list).
//   3. Placed jukebox playback, +1.35m ItemDisplay & +1.85m TextDisplay world
//      hologram, screenshot (jukebox-placed-playing), PlaceholderAPI listening
//      roster for non-playing fugubot2, and 0-second hash-sharing /jb grab.
//   4. 10-band EQ Copy-on-Write (bass_boost -> Bass Boost (Custom)), others EQ
//      override + emitter EQ bypass + reset, and dual-channel /jb volume sync.
//   5. Mob headbang default ON, pig nod with zero fall damage, invulnerable
//      villager exclusion safety, screenshot (jukebox-headbang), and toggle.
//   6. Vanilla disc interrupt/resume during custom play + standalone passthrough
//      when idle.
//   7. Backpack hotbar-full guard (exact "ホットバーを開けてください"), equip into
//      slot 8 with PDC + back ItemDisplay, screenshot (jukebox-backpack), clean
//      place-back/unequip, and /jb admin cleanup zero-orphan check.
//   8. Non-MOD fallback Chest GUI (/jb ui) screenshot (jukebox-fallback-gui).
//   9. HTTP media delivery (/health 200 + header-only 401 QUERY_TOKEN_FORBIDDEN).
//  10. Strict finally cleanup of blocks, mobs, sessions, items, displays, and
//      seeded verify-only fixture files.

import { execFileSync } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import zlib from "node:zlib";

export const budgetMs = 6 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const BOTS = [BOT1, BOT2];

const COMMAND_GAP_MS = 11_000;
const DEFAULT_FFMPEG = "C:\\fugu-work\\tools\\ffmpeg\\bin\\ffmpeg.exe";

const FIXTURE_TRACK_ID = "trk_livetest01";
const FIXTURE_TITLE = "LiveBeat 440Hz";
const FIXTURE_ARTIST = "FuguSynth";
const FIXTURE_SOURCE_KEY = "livetest:fixture:440hz";
const FIXTURE_DURATION_MS = 180_000;

const PIG_TAG = "jb_live_pig";
const VIL_TAG = "jb_live_vil";

const SPOTS = [
  [25200, 250, 26200],
  [25200, 230, 25200],
  [-16200, 250, -16200],
  [12200, 250, -20200],
];

const SECRET_LEAK_RE =
  /dev-only-change-me|shared[-_]?secret|authorization\s*:|bearer\s+[a-z0-9._-]{8,}|\bjb1\.[a-z0-9_-]+|token=[a-z0-9._-]{8,}/i;

// ---- Pure helpers ---------------------------------------------------------

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function clip(text, max = 240) {
  const flat = String(text ?? "").replace(/\s+/g, " ").trim();
  return flat.length <= max ? flat : `${flat.slice(0, max)}…`;
}

function textOf(value) {
  if (value == null) return "";
  if (typeof value === "string") return value;
  if (typeof value.toString === "function") {
    const plain = value.toString();
    if (plain && plain !== "[object Object]") return plain;
  }
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
}

function passed(reply) {
  const raw = String(reply ?? "");
  return /passed|成功/i.test(raw) && !/failed|失敗/i.test(raw);
}

function cmdFailed(reply) {
  return /error|unknown|expected|incorrect|invalid|couldn't|could not|not a valid|cannot|out of/i.test(
    String(reply ?? "")
  );
}

function assertNoSecrets(text, label) {
  const clean = strip(text);
  if (SECRET_LEAK_RE.test(clean)) {
    throw new Error(`${label} leaked secret/token-like content`);
  }
}

function assertVerifyServerHome() {
  const home = process.env.FUGU_SERVER;
  if (!home) throw new Error("FUGU_SERVER is not set");
  const full = path.resolve(home);
  if (
    home.includes("コピー") ||
    full.includes("コピー") ||
    /26\.2\s*-\s*/.test(home) ||
    /26\.2\s*-\s*/.test(full)
  ) {
    throw new Error(`REFUSAL: production-looking FUGU_SERVER refused: ${home}`);
  }
  return full;
}

function assertInsideDir(rootDir, targetPath, label) {
  const rootFull = path.resolve(rootDir);
  const targetFull = path.resolve(targetPath);
  if (targetFull.includes("コピー") || /26\.2\s*-\s*/.test(targetFull)) {
    throw new Error(`REFUSAL: ${label} points to production-looking path`);
  }
  const rel = path.relative(rootFull, targetFull);
  if (rel.startsWith("..") || path.isAbsolute(rel)) {
    throw new Error(`REFUSAL: ${label} escapes verify root (${targetFull})`);
  }
  return targetFull;
}

function normalizeUuid(value) {
  const hex = String(value || "")
    .replace(/-/g, "")
    .toLowerCase();
  if (!/^[0-9a-f]{32}$/.test(hex)) return "";
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

function offlineUuid(name) {
  const hash = crypto.createHash("md5").update(`OfflinePlayer:${name}`, "utf8").digest();
  hash[6] = (hash[6] & 0x0f) | 0x30;
  hash[8] = (hash[8] & 0x3f) | 0x80;
  return normalizeUuid(hash.toString("hex"));
}

function intsToUuid(reply) {
  const match = String(reply ?? "").match(/\[I;\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*\]/);
  if (!match) return "";
  const buf = Buffer.alloc(16);
  for (let i = 0; i < 4; i += 1) {
    buf.writeInt32BE(Number(match[i + 1]), i * 4);
  }
  return normalizeUuid(buf.toString("hex"));
}

function sha256Hex(buf) {
  return crypto.createHash("sha256").update(buf).digest("hex").toLowerCase();
}

// Standard IEEE 802.3 CRC32 (matches PNG spec and java.util.zip.CRC32 for .viz)
const CRC32_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n += 1) {
    let c = n;
    for (let k = 0; k < 8; k += 1) {
      c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    table[n] = c >>> 0;
  }
  return table;
})();

function crc32(buf, start = 0, end = buf.length) {
  let c = 0xffffffff;
  for (let i = start; i < end; i += 1) {
    c = CRC32_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  }
  return (c ^ 0xffffffff) >>> 0;
}

function pngChunk(type, data) {
  const typeBuf = Buffer.from(type, "ascii");
  const body = Buffer.concat([typeBuf, data]);
  const out = Buffer.alloc(8 + data.length + 4);
  out.writeUInt32BE(data.length, 0);
  typeBuf.copy(out, 4);
  data.copy(out, 8);
  out.writeUInt32BE(crc32(body), 8 + data.length);
  return out;
}

function generateCoverPng512() {
  const width = 512;
  const height = 512;
  const stride = 1 + width * 3;
  const raw = Buffer.alloc(height * stride);
  const cx = 256;
  const cy = 256;
  for (let y = 0; y < height; y += 1) {
    const row = y * stride;
    raw[row] = 0; // filter None
    for (let x = 0; x < width; x += 1) {
      const dx = x - cx;
      const dy = y - cy;
      const dist = Math.hypot(dx, dy);
      let r = 0;
      let g = 117;
      let b = 222; // Notion blue #0075DE
      if (dist >= 150 && dist <= 195) {
        r = 255;
        g = 255;
        b = 255;
      } else if (dist < 64) {
        r = 230;
        g = 243;
        b = 254;
      } else if (dist < 150) {
        r = 26;
        g = 26;
        b = 26;
      }
      const px = row + 1 + x * 3;
      raw[px] = r;
      raw[px + 1] = g;
      raw[px + 2] = b;
    }
  }
  const sig = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 2; // RGB
  ihdr[10] = 0;
  ihdr[11] = 0;
  ihdr[12] = 0;
  const idat = zlib.deflateSync(raw, { level: 6 });
  return Buffer.concat([
    sig,
    pngChunk("IHDR", ihdr),
    pngChunk("IDAT", idat),
    pngChunk("IEND", Buffer.alloc(0)),
  ]);
}

function generateVizBinary(durationMs) {
  const bpm = 120.0;
  const frameStepMs = 50;
  const bandCount = 16;
  const frameCount = Math.max(1, Math.ceil(durationMs / frameStepMs));
  const beats = [];
  for (let ms = 0; ms < durationMs; ms += 500) {
    beats.push(ms);
  }
  const headerBytes = 28;
  const bodyLen = headerBytes + beats.length * 4 + frameCount * bandCount;
  const buf = Buffer.alloc(bodyLen + 4);
  buf.write("FGVZ", 0, "ascii");
  buf.writeInt32BE(1, 4);
  buf.writeFloatBE(bpm, 8);
  buf.writeInt32BE(frameStepMs, 12);
  buf.writeInt32BE(bandCount, 16);
  buf.writeInt32BE(frameCount, 20);
  buf.writeInt32BE(beats.length, 24);
  let cursor = headerBytes;
  for (const ms of beats) {
    buf.writeInt32BE(ms, cursor);
    cursor += 4;
  }
  for (let f = 0; f < frameCount; f += 1) {
    const phase = f % 10; // 10 * 50ms = 500ms beat period
    const onBeat = phase === 0 || phase === 1;
    for (let b = 0; b < bandCount; b += 1) {
      const bass = b < 4;
      const energy = onBeat ? (bass ? 225 : 165) : bass ? 105 : 85;
      buf[cursor] = energy;
      cursor += 1;
    }
  }
  buf.writeUInt32BE(crc32(buf, 0, bodyLen), bodyLen);
  return buf;
}

// Fallback minimal valid OggS Opus header container when ffmpeg.exe is unavailable.
function fallbackMinimalOggOpus() {
  const opusHead = Buffer.alloc(19);
  opusHead.write("OpusHead", 0, "ascii");
  opusHead[8] = 1; // version
  opusHead[9] = 2; // stereo channels
  opusHead.writeUInt16LE(312, 10); // pre-skip
  opusHead.writeUInt32LE(48000, 12); // input sample rate
  opusHead.writeInt16LE(0, 16); // output gain
  opusHead[18] = 0; // mapping family

  const vendor = Buffer.from("FuguLiveTest", "ascii");
  const opusTags = Buffer.alloc(8 + 4 + vendor.length + 4);
  opusTags.write("OpusTags", 0, "ascii");
  opusTags.writeUInt32LE(vendor.length, 8);
  vendor.copy(opusTags, 12);
  opusTags.writeUInt32LE(0, 12 + vendor.length);

  // Minimal OggS framing (valid magic + segment headers)
  function oggPage(headerType, granulePos, serial, seqNo, payload) {
    const header = Buffer.alloc(27 + 1 + payload.length);
    header.write("OggS", 0, "ascii");
    header[4] = 0;
    header[5] = headerType;
    header.writeBigInt64LE(BigInt(granulePos), 6);
    header.writeUInt32LE(serial, 14);
    header.writeUInt32LE(seqNo, 18);
    header.writeUInt32LE(0, 22);
    header[26] = 1;
    header[27] = payload.length;
    payload.copy(header, 28);
    return header;
  }
  const silentFrame = Buffer.from([0xf8, 0xff, 0xfe]);
  return Buffer.concat([
    oggPage(0x02, 0, 0x46554755, 0, opusHead),
    oggPage(0x00, 0, 0x46554755, 1, opusTags),
    oggPage(0x04, 960, 0x46554755, 2, silentFrame),
  ]);
}

function generateOggOpus(ffmpegPath) {
  if (ffmpegPath && fs.existsSync(ffmpegPath)) {
    const tmpFile = path.join(os.tmpdir(), `fugu-jb-fixture-${Date.now()}-${process.pid}.ogg`);
    try {
      execFileSync(
        ffmpegPath,
        [
          "-y",
          "-hide_banner",
          "-loglevel",
          "error",
          "-f",
          "lavfi",
          "-i",
          "aevalsrc='0.25*sin(2*PI*440*t)+0.45*sin(2*PI*90*t)*exp(-12*mod(t,0.5))|0.25*sin(2*PI*440*t)+0.45*sin(2*PI*90*t)*exp(-12*mod(t,0.5))':s=48000:d=10",
          "-c:a",
          "libopus",
          "-b:a",
          "128k",
          "-ar",
          "48000",
          "-ac",
          "2",
          tmpFile,
        ],
        { timeout: 30_000, windowsHide: true }
      );
      const bytes = fs.readFileSync(tmpFile);
      if (bytes.length > 64 && bytes.subarray(0, 4).toString("ascii") === "OggS") {
        return { bytes, generator: "ffmpeg" };
      }
    } finally {
      try {
        if (fs.existsSync(tmpFile)) fs.unlinkSync(tmpFile);
      } catch {
        // best-effort temp cleanup
      }
    }
  }
  return { bytes: fallbackMinimalOggOpus(), generator: "fallback-synthetic" };
}

// Reads ONLY non-secret operational values from plugins/FuguJukebox/config.yml.
function readPublicPluginConfig(pluginDir) {
  const out = {
    ffmpeg: DEFAULT_FFMPEG,
    mediaMode: "gateway",
    gatewayLocalUrl: "http://127.0.0.1:8787",
    mediaRoot: "media",
    standaloneBindHost: "127.0.0.1",
    standaloneHttpPort: 28765,
  };
  const cfgPath = path.join(pluginDir, "config.yml");
  if (!fs.existsSync(cfgPath)) return out;
  const lines = fs.readFileSync(cfgPath, "utf8").split(/\r?\n/);
  let section = "";
  for (const raw of lines) {
    if (/^\s*#/.test(raw) || !raw.trim()) continue;
    const secMatch = raw.match(/^([A-Za-z0-9_-]+):\s*$/);
    if (secMatch) {
      section = secMatch[1];
      continue;
    }
    const kv = raw.match(/^\s+([A-Za-z0-9_-]+):\s*(.*?)\s*$/);
    if (!kv) continue;
    const key = kv[1];
    // Never parse or touch any secret key
    if (/secret|token|password|webhook/i.test(key)) continue;
    let val = kv[2].replace(/\s+#.*$/, "").trim();
    if ((val.startsWith('"') && val.endsWith('"')) || (val.startsWith("'") && val.endsWith("'"))) {
      val = val.slice(1, -1);
    }
    if (section === "tools" && key === "ffmpeg" && val) out.ffmpeg = val;
    if (section === "media" && key === "mode" && val) out.mediaMode = val.toLowerCase();
    if (section === "media" && key === "gateway-local-url" && val) out.gatewayLocalUrl = val.replace(/\/+$/, "");
    if (section === "media" && key === "media-root" && val) out.mediaRoot = val;
    if (section === "media" && key === "standalone-bind-host" && val) out.standaloneBindHost = val;
    if (section === "media" && key === "standalone-http-port" && /^\d+$/.test(val)) {
      out.standaloneHttpPort = Number(val);
    }
  }
  return out;
}

function parseRotationPitch(nbtReply) {
  const match = String(nbtReply ?? "").match(/\[\s*(-?[\d.]+)f\s*,\s*(-?[\d.]+)f\s*\]/i);
  if (!match) return null;
  const pitch = Number(match[2]);
  return Number.isFinite(pitch) ? pitch : null;
}

function parseSingleFloat(nbtReply) {
  const match = String(nbtReply ?? "").match(/(-?[\d.]+)[fd]?\s*$/i);
  if (!match) return null;
  const num = Number(match[1]);
  return Number.isFinite(num) ? num : null;
}

function windowTitle(window) {
  if (!window) return "";
  return strip(textOf(window.title));
}

// ---- Main scenario --------------------------------------------------------

export async function run(ctx) {
  const serverHome = assertVerifyServerHome();
  const pluginDir = assertInsideDir(serverHome, path.join(serverHome, "plugins", "FuguJukebox"), "pluginDir");
  const dataDir = assertInsideDir(pluginDir, path.join(pluginDir, "data"), "dataDir");

  const bots = {};
  const uuids = {};
  const lastCmd = new Map();
  const fileBackups = new Map(); // absPath -> Buffer | null (null means did not exist)
  const createdFiles = [];

  let mediaMode = "GATEWAY";
  let standalonePort = 28765;
  let gatewayLocalUrl = "http://127.0.0.1:8787";
  let mediaRoot = assertInsideDir(pluginDir, path.join(pluginDir, "media"), "mediaRoot");
  let ffmpegPath = DEFAULT_FFMPEG;
  let hasPapi = false;

  let platform = null;
  let forceload = null;
  let jukeboxPos = null;
  let placeSeq = 1;
  let digSeq = 1;

  let audioHash = "";
  let coverHash = "";
  let albumId = "";
  let testError = null;

  function overworld(command) {
    return `execute in minecraft:overworld run ${command}`;
  }

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  function backupFileOnce(absPath) {
    const safe = assertInsideDir(pluginDir, absPath, "backup target");
    if (fileBackups.has(safe)) return;
    if (fs.existsSync(safe)) {
      fileBackups.set(safe, fs.readFileSync(safe));
    } else {
      fileBackups.set(safe, null);
    }
  }

  function writeFileTracked(absPath, content) {
    const safe = assertInsideDir(pluginDir, absPath, "fixture file");
    fs.mkdirSync(path.dirname(safe), { recursive: true });
    if (!fs.existsSync(safe)) {
      createdFiles.push(safe);
    } else {
      backupFileOnce(safe);
    }
    fs.writeFileSync(safe, content);
    return safe;
  }

  function upsertNdjsonLine(absPath, matchFn, obj) {
    const safe = assertInsideDir(pluginDir, absPath, "ndjson file");
    backupFileOnce(safe);
    fs.mkdirSync(path.dirname(safe), { recursive: true });
    const existingLines = fs.existsSync(safe)
      ? fs
          .readFileSync(safe, "utf8")
          .split(/\r?\n/)
          .map((line) => line.trim())
          .filter(Boolean)
      : [];
    const kept = [];
    for (const line of existingLines) {
      try {
        const parsed = JSON.parse(line);
        if (matchFn(parsed)) continue;
      } catch {
        // preserve unparsed lines as-is
      }
      kept.push(line);
    }
    kept.push(JSON.stringify(obj));
    fs.writeFileSync(safe, `${kept.join("\n")}\n`, "utf8");
  }

  async function pauseUntil(name) {
    const target = (lastCmd.get(name) || 0) + COMMAND_GAP_MS;
    const wait = target - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(name, Date.now());
  }

  async function playerCommand(bot, cmd, pred, timeoutMs = 15_000) {
    await pauseUntil(bot.username);
    const seen = [];
    const onMsg = (line) => seen.push(strip(line));
    bot.on("messagestr", onMsg);
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeoutMs) : null;
    if (heard) heard.catch(() => {});
    bot.chat(cmd);
    try {
      return heard ? strip(await heard) : "";
    } catch (err) {
      throw new Error(`${bot.username} ${cmd}: ${err.message}; saw=${seen.join(" | ") || "(none)"}`);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
  }

  async function collectChatCommand(bot, cmd, waitMs = 2_000) {
    await pauseUntil(bot.username);
    const lines = [];
    const onMsg = (line) => {
      const clean = strip(line).trim();
      if (clean) lines.push(clean);
    };
    bot.on("messagestr", onMsg);
    try {
      bot.chat(cmd);
      await ctx.sleep(waitMs);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
    return lines;
  }

  async function capture(bot, name) {
    const file = await ctx.shot(bot, name);
    if (process.env.FUGU_NO_SHOTS === "1") {
      return `${name} (shots disabled)`;
    }
    if (!file) throw new Error(`screenshot ${name} was not written`);
    const stat = fs.statSync(file);
    if (!stat.isFile() || stat.size <= 0) {
      throw new Error(`screenshot ${name} is empty (${stat.size} bytes)`);
    }
    return `${name} (${stat.size} bytes)`;
  }

  async function closeGui(bot) {
    if (!bot || !bot.currentWindow) return;
    try {
      bot.closeWindow(bot.currentWindow);
    } catch {
      // already closed
    }
    const start = Date.now();
    while (bot.currentWindow && Date.now() - start < 2_000) {
      await ctx.sleep(50);
    }
  }

  function waitWindow(bot, timeoutMs = 10_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error("windowOpen timeout"));
      }, timeoutMs);
      function onOpen(window) {
        clearTimeout(timer);
        resolve(window);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  function posOf(bot) {
    const p = bot && bot.entity && bot.entity.position;
    return p ? { x: p.x, y: p.y, z: p.z } : null;
  }

  async function tpFacing(bot, x, y, z, lookX, lookY, lookZ) {
    const cmd = overworld(`tp ${bot.username} ${x} ${y} ${z} facing ${lookX} ${lookY} ${lookZ}`);
    const reply = await rcon(cmd);
    if (cmdFailed(reply)) {
      throw new Error(`tp ${bot.username} failed: ${clip(reply, 180)}`);
    }
    const deadline = Date.now() + 8_000;
    while (Date.now() < deadline) {
      const pos = posOf(bot);
      if (pos && Math.abs(pos.x - x) < 1.5 && Math.abs(pos.y - y) < 2.0 && Math.abs(pos.z - z) < 1.5) {
        bot.physicsEnabled = false;
        break;
      }
      await ctx.sleep(100);
    }
    try {
      const Vec = bot.entity.position.constructor;
      await bot.lookAt(new Vec(lookX, lookY, lookZ), true);
    } catch {
      // server-side facing is already set by tp ... facing
    }
  }

  async function waitBlockLoaded(x, y, z) {
    const start = Date.now();
    let last = "";
    while (Date.now() - start < 20_000) {
      last = await rcon(overworld(`execute if block ${x} ${y} ${z} minecraft:air`));
      if (!/not loaded/i.test(last)) return last;
      await ctx.sleep(300);
    }
    return last;
  }

  async function preparePlatformAt(x, y, z) {
    const x1 = x - 6;
    const x2 = x + 6;
    const z1 = z - 6;
    const z2 = z + 6;
    const forced = await rcon(overworld(`forceload add ${x1} ${z1} ${x2} ${z2}`));
    const probe = await waitBlockLoaded(x, y, z);
    if (/not loaded/i.test(probe)) {
      await rcon(overworld(`forceload remove ${x1} ${z1} ${x2} ${z2}`));
      return { ok: false, reason: `unloaded (${clip(forced, 40)})` };
    }
    const floor = await rcon(overworld(`fill ${x1} ${y - 1} ${z1} ${x2} ${y - 1} ${z2} minecraft:stone`));
    const clear = await rcon(overworld(`fill ${x1} ${y} ${z1} ${x2} ${y + 6} ${z2} minecraft:air`));
    if (cmdFailed(floor) || cmdFailed(clear)) {
      await rcon(overworld(`forceload remove ${x1} ${z1} ${x2} ${z2}`));
      return { ok: false, reason: `fill failed (${clip(floor, 40)} / ${clip(clear, 40)})` };
    }
    // Low glass perimeter keeps the test pig safely on the platform without blocking views
    await rcon(overworld(`fill ${x1} ${y} ${z1} ${x2} ${y} ${z1} minecraft:glass`));
    await rcon(overworld(`fill ${x1} ${y} ${z2} ${x2} ${y} ${z2} minecraft:glass`));
    await rcon(overworld(`fill ${x1} ${y} ${z1} ${x1} ${y} ${z2} minecraft:glass`));
    await rcon(overworld(`fill ${x2} ${y} ${z1} ${x2} ${y} ${z2} minecraft:glass`));
    const centerAir = await rcon(overworld(`execute if block ${x} ${y} ${z} minecraft:air`));
    if (!passed(centerAir)) {
      await rcon(overworld(`forceload remove ${x1} ${z1} ${x2} ${z2}`));
      return { ok: false, reason: `center not air (${clip(centerAir, 40)})` };
    }
    return { ok: true, x, y, z, x1, x2, z1, z2 };
  }

  async function waitHeldItem(bot, itemName, timeoutMs = 4_000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const held = bot.heldItem;
      if (held && held.name === itemName) return held;
      await ctx.sleep(100);
    }
    return bot.heldItem;
  }

  async function writeBlockPlace(bot, x, y, z, direction = 1, cursorY = 1) {
    const Vec = bot.entity.position.constructor;
    placeSeq += 1;
    // Paper 26.2 + ViaVersion 5.12.1 + mineflayer 26.1 requires hand: "main_hand"
    bot._client.write("block_place", {
      hand: "main_hand",
      location: new Vec(x, y, z),
      direction,
      cursorX: 0.5,
      cursorY,
      cursorZ: 0.5,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSeq,
    });
  }

  async function pollBlockType(x, y, z, blockId, timeoutMs = 4_000) {
    const deadline = Date.now() + timeoutMs;
    let last = "";
    while (Date.now() < deadline) {
      last = await rcon(overworld(`execute if block ${x} ${y} ${z} ${blockId}`));
      if (passed(last)) return true;
      await ctx.sleep(150);
    }
    ctx.note(`pollBlockType ${x},${y},${z} want=${blockId}: ${clip(last, 120)}`);
    return false;
  }

  async function pollEntityNear(typeId, x, y, z, radius, shouldExist, timeoutMs = 4_000) {
    const deadline = Date.now() + timeoutMs;
    let last = "";
    while (Date.now() < deadline) {
      last = await rcon(
        overworld(
          `execute positioned ${x} ${y} ${z} if entity @e[type=${typeId},distance=..${radius}]`
        )
      );
      const exists = passed(last);
      if (exists === shouldExist) return true;
      await ctx.sleep(150);
    }
    ctx.note(
      `pollEntityNear ${typeId} @ ${x},${y},${z} r=${radius} want=${shouldExist}: ${clip(last, 120)}`
    );
    return false;
  }

  async function pollStatus(pred, timeoutMs = 4_000) {
    const deadline = Date.now() + timeoutMs;
    let last = "";
    while (Date.now() < deadline) {
      last = await rcon("jb status");
      if (pred(last)) return last;
      await ctx.sleep(200);
    }
    return last;
  }

  async function breakJukeboxAsBot1(pos) {
    if (!pos || !bots[BOT1]) return;
    const exists = passed(
      await rcon(overworld(`execute if block ${pos.x} ${pos.y} ${pos.z} minecraft:jukebox`))
    );
    if (!exists) return;
    try {
      await tpFacing(bots[BOT1], pos.x - 2.5, pos.y, pos.z + 0.5, pos.x + 0.5, pos.y + 0.5, pos.z + 0.5);
      await rcon(`gamemode creative ${BOT1}`);
      await ctx.sleep(150);
      const Vec = bots[BOT1].entity.position.constructor;
      digSeq = (digSeq + 1) & 65535;
      bots[BOT1]._client.write("block_dig", {
        status: 0,
        location: new Vec(pos.x, pos.y, pos.z),
        face: 1,
        sequence: digSeq,
      });
      const broke = await pollBlockType(pos.x, pos.y, pos.z, "minecraft:air", 2_500);
      ctx.note(`creative break jukebox: broke=${broke}`);
    } finally {
      await rcon(`gamemode survival ${BOT1}`);
    }
    // Fallback block clear if creative dig packet missed
    await rcon(overworld(`setblock ${pos.x} ${pos.y} ${pos.z} minecraft:air`));
  }

  async function cleanup() {
    const problems = [];
    for (const name of BOTS) {
      try {
        await closeGui(bots[name]);
      } catch {
        // ignore
      }
    }
    try {
      const st = await rcon("jb status");
      if (/activeSessions=[1-9]/.test(st) && bots[BOT1] && bots[BOT1].entity) {
        await playerCommand(bots[BOT1], "/jb stop", (l) => l.includes("操作完了") || l.includes("セッションがありません"), 12_000).catch(
          () => {}
        );
      }
    } catch {
      // best effort
    }
    try {
      if (jukeboxPos) {
        await breakJukeboxAsBot1(jukeboxPos);
      }
    } catch (err) {
      problems.push(`break jukebox: ${err.message}`);
    }
    try {
      await rcon("jb admin cleanup");
    } catch (err) {
      problems.push(`admin cleanup: ${err.message}`);
    }
    try {
      await rcon(overworld(`kill @e[tag=${PIG_TAG}]`));
      await rcon(overworld(`kill @e[tag=${VIL_TAG}]`));
    } catch {
      // entities may already be gone
    }
    if (platform) {
      try {
        await rcon(
          overworld(
            `kill @e[type=minecraft:item,x=${platform.x},y=${platform.y},z=${platform.z},distance=..15]`
          )
        );
      } catch {
        // no dropped items
      }
    }
    for (const name of BOTS) {
      try {
        await rcon(`gamemode survival ${name}`);
        await rcon(`clear ${name}`);
        await rcon(`effect clear ${name}`);
      } catch (err) {
        problems.push(`reset ${name}: ${err.message}`);
      }
    }
    if (platform) {
      try {
        await rcon(
          overworld(
            `fill ${platform.x1} ${platform.y - 1} ${platform.z1} ${platform.x2} ${platform.y + 3} ${platform.z2} minecraft:air`
          )
        );
        platform = null;
      } catch (err) {
        problems.push(`platform clear: ${err.message}`);
      }
    }
    if (forceload) {
      try {
        await rcon(
          overworld(`forceload remove ${forceload.x1} ${forceload.z1} ${forceload.x2} ${forceload.z2}`)
        );
        forceload = null;
      } catch (err) {
        problems.push(`forceload remove: ${err.message}`);
      }
    }
    // Restore verify-only plugins/FuguJukebox fixture files cleanly
    for (const file of createdFiles) {
      try {
        if (fs.existsSync(file)) fs.unlinkSync(file);
      } catch (err) {
        problems.push(`unlink ${path.basename(file)}: ${err.message}`);
      }
    }
    for (const [absPath, original] of fileBackups.entries()) {
      try {
        if (original === null) {
          if (fs.existsSync(absPath)) fs.unlinkSync(absPath);
        } else {
          fs.mkdirSync(path.dirname(absPath), { recursive: true });
          fs.writeFileSync(absPath, original);
        }
      } catch (err) {
        problems.push(`restore ${path.basename(absPath)}: ${err.message}`);
      }
    }
    try {
      await rcon("jb reload");
    } catch {
      // best effort
    }
    if (problems.length) {
      ctx.note(`cleanup warnings: ${problems.join("; ")}`);
    }
  }

  try {
    // -----------------------------------------------------------------------
    // Step 1: Plugin Load & Status Check
    // -----------------------------------------------------------------------
    await ctx.step(
      "plugin load & status",
      async () => {
        const enabledLine = await ctx.log.waitFor(
          /FuguJukebox enabled mode=(GATEWAY|STANDALONE)[^\r\n]*/,
          30_000
        );
        assertNoSecrets(enabledLine, "startup enable log");
        const modeMatch = enabledLine.match(/mode=(GATEWAY|STANDALONE)/);
        if (modeMatch) mediaMode = modeMatch[1];

        const fullLog = ctx.log.textSince(0);
        const standaloneMatch = fullLog.match(/FuguJukebox standalone HTTP server listening on port (\d+)/);
        if (standaloneMatch) standalonePort = Number(standaloneMatch[1]);

        const fatalLines = fullLog
          .split(/\r?\n/)
          .filter((row) => /FuguJukebox (disabled|failed)/i.test(row));
        if (fatalLines.length) {
          throw new Error(`FuguJukebox startup error: ${fatalLines.slice(0, 2).join(" | ")}`);
        }

        const plugins = await rcon("plugins");
        if (!plugins.includes("FuguJukebox")) {
          throw new Error(`plugins list missing FuguJukebox: ${clip(plugins, 240)}`);
        }
        hasPapi = plugins.includes("PlaceholderAPI");

        const cfg = readPublicPluginConfig(pluginDir);
        ffmpegPath = cfg.ffmpeg;
        gatewayLocalUrl = cfg.gatewayLocalUrl;
        if (!standaloneMatch) standalonePort = cfg.standaloneHttpPort;
        mediaRoot = path.isAbsolute(cfg.mediaRoot)
          ? assertInsideDir(serverHome, cfg.mediaRoot, "mediaRoot")
          : assertInsideDir(pluginDir, path.join(pluginDir, cfg.mediaRoot), "mediaRoot");

        const status = await rcon("jb status");
        assertNoSecrets(status, "/jb status");
        if (
          !/FuguJukebox 稼働中\s*\|\s*mode=(GATEWAY|STANDALONE)\s*\|\s*activeSessions=\d+\s*\|\s*ingestJobs=\d+\s*\|\s*diskUsed=[\d.]+MB/.test(
            status
          )
        ) {
          throw new Error(`unexpected /jb status output: ${clip(status, 240)}`);
        }
        ctx.note(`status=${clip(status, 200)} papi=${hasPapi} mediaRoot=${mediaRoot}`);
        return `mode=${mediaMode} papi=${hasPapi} ${clip(status, 140)}`;
      },
      45_000
    );

    // -----------------------------------------------------------------------
    // Step 2: Join fugubot1 & fugubot2 + Prepare Clean Platform
    // -----------------------------------------------------------------------
    await ctx.step(
      "join bots & prepare platform",
      async () => {
        for (const name of BOTS) {
          bots[name] = await ctx.bots.join(name, 90_000);
          bots[name].physicsEnabled = false;
          await rcon(`gamemode survival ${name}`);
          await rcon(`effect clear ${name}`);
          await rcon(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
          await rcon(`clear ${name}`);
          const fromPlayer = normalizeUuid(bots[name].player && bots[name].player.uuid);
          const fromNbt = intsToUuid(await rcon(`data get entity ${name} UUID`));
          uuids[name] = fromPlayer || fromNbt || offlineUuid(name);
        }
        let spot = null;
        for (const [x, y, z] of SPOTS) {
          const built = await preparePlatformAt(x, y, z);
          ctx.note(`platform ${x},${y},${z}: ${built.ok ? "ok" : built.reason}`);
          if (built.ok) {
            spot = built;
            break;
          }
        }
        if (!spot) throw new Error("no clear elevated spot for jukebox test platform");
        platform = spot;
        forceload = { x1: spot.x1, z1: spot.z1, x2: spot.x2, z2: spot.z2 };
        jukeboxPos = { x: spot.x, y: spot.y, z: spot.z };

        await tpFacing(
          bots[BOT1],
          jukeboxPos.x - 2.5,
          jukeboxPos.y,
          jukeboxPos.z + 0.5,
          jukeboxPos.x + 0.5,
          jukeboxPos.y + 0.5,
          jukeboxPos.z + 0.5
        );
        await tpFacing(
          bots[BOT2],
          jukeboxPos.x + 4.5,
          jukeboxPos.y,
          jukeboxPos.z + 0.5,
          jukeboxPos.x + 0.5,
          jukeboxPos.y + 0.5,
          jukeboxPos.z + 0.5
        );
        await rcon("jb admin cleanup");
        return `${BOT1}=${uuids[BOT1]} ${BOT2}=${uuids[BOT2]} @ ${jukeboxPos.x},${jukeboxPos.y},${jukeboxPos.z}`;
      },
      120_000
    );

    // -----------------------------------------------------------------------
    // Step 3: Fixture Track Seed + SSRF Guard + Post-Import Album Management
    // -----------------------------------------------------------------------
    await ctx.step(
      "fixture seed, ssrf guard & albums",
      async () => {
        const audio = generateOggOpus(ffmpegPath);
        audioHash = sha256Hex(audio.bytes);
        const coverPng = generateCoverPng512();
        coverHash = sha256Hex(coverPng);
        const vizBytes = generateVizBinary(FIXTURE_DURATION_MS);

        writeFileTracked(path.join(mediaRoot, "audio", `${audioHash}.ogg`), audio.bytes);
        writeFileTracked(path.join(mediaRoot, "covers", `${coverHash}.png`), coverPng);
        writeFileTracked(path.join(mediaRoot, "viz", `${audioHash}.viz`), vizBytes);

        const nowSec = Math.floor(Date.now() / 1000);
        upsertNdjsonLine(
          path.join(dataDir, "media-index.ndjson"),
          (row) => row && row.audioHash === audioHash,
          {
            audioHash,
            format: "opus",
            sizeBytes: audio.bytes.length,
            durationMs: FIXTURE_DURATION_MS,
            defaultCoverHash: coverHash,
            firstAddedEpochSec: nowSec,
          }
        );

        const bot1Dir = path.join(dataDir, "players", uuids[BOT1]);
        const bot2Dir = path.join(dataDir, "players", uuids[BOT2]);
        backupFileOnce(path.join(bot1Dir, "albums.ndjson"));
        backupFileOnce(path.join(bot1Dir, "settings.json"));
        backupFileOnce(path.join(bot2Dir, "tracks.ndjson"));
        backupFileOnce(path.join(bot2Dir, "settings.json"));

        upsertNdjsonLine(
          path.join(bot1Dir, "tracks.ndjson"),
          (row) => row && row.trackId === FIXTURE_TRACK_ID,
          {
            trackId: FIXTURE_TRACK_ID,
            audioHash,
            coverHash,
            title: FIXTURE_TITLE,
            artist: FIXTURE_ARTIST,
            durationMs: FIXTURE_DURATION_MS,
            sourceKey: FIXTURE_SOURCE_KEY,
            format: "opus",
            coverSource: "fixture",
            addedAtEpochSec: nowSec,
          }
        );

        const reloadReply = await rcon("jb reload");
        if (!reloadReply.includes("設定をリロードしました")) {
          throw new Error(`jb reload unexpected reply: ${clip(reloadReply, 200)}`);
        }
        ctx.note(
          `seeded audio(${audio.generator})=${audio.bytes.length}B sha=${audioHash.slice(0, 12)} cover=${coverPng.length}B viz=${vizBytes.length}B`
        );

        // SSRF / allowlist rejection check
        const ssrfReply = await playerCommand(
          bots[BOT1],
          "/jb add http://127.0.0.1:8787/secret",
          (line) => line.includes("[Jukebox]"),
          15_000
        );
        if (!ssrfReply.includes("URL検証エラー") || ssrfReply.includes("取り込みを開始しました")) {
          throw new Error(`SSRF URL was not rejected cleanly: ${ssrfReply}`);
        }
        assertNoSecrets(ssrfReply, "SSRF rejection reply");

        // Post-import album management: create -> add -> rename -> list
        const createReply = await playerCommand(
          bots[BOT1],
          "/jb album create LiveAlbum",
          (line) => line.includes("アルバムを作成しました"),
          15_000
        );
        const idMatch = createReply.match(/アルバムを作成しました:\s*LiveAlbum\s*\((alb_[a-z0-9]+)\)/i);
        if (!idMatch) {
          throw new Error(`could not parse albumId from create reply: ${createReply}`);
        }
        albumId = idMatch[1];

        const addReply = await playerCommand(
          bots[BOT1],
          `/jb album add ${albumId} ${FIXTURE_TRACK_ID}`,
          (line) => line.includes("曲を追加しました") || line.includes("エラー:"),
          15_000
        );
        if (!addReply.includes("曲を追加しました") || !addReply.includes("1曲")) {
          throw new Error(
            `album add failed (${addReply}). Note: ensure FuguJukeboxPlugin.reloadJukeboxConfig() reloads LibraryStore on /jb reload.`
          );
        }

        const renameReply = await playerCommand(
          bots[BOT1],
          `/jb album rename ${albumId} LiveAlbum2`,
          (line) => line.includes("アルバム名を変更しました") || line.includes("エラー:"),
          15_000
        );
        if (!renameReply.includes("アルバム名を変更しました: LiveAlbum2")) {
          throw new Error(`album rename failed: ${renameReply}`);
        }

        const listLines = await collectChatCommand(bots[BOT1], "/jb album list", 2_000);
        const matched = listLines.find(
          (line) => line.includes(albumId) && line.includes("LiveAlbum2") && line.includes("1曲")
        );
        if (!matched) {
          throw new Error(`album list missing LiveAlbum2 (${albumId}): ${listLines.join(" | ")}`);
        }
        return `audio(${audio.generator})=${audio.bytes.length}B; ssrf=rejected; album=${albumId} -> LiveAlbum2 (1曲)`;
      },
      90_000
    );

    // -----------------------------------------------------------------------
    // Step 4: Placed Jukebox Playback + Hologram + PAPI Roster + Grab
    // -----------------------------------------------------------------------
    await ctx.step(
      "placed playback, hologram, papi & grab",
      async () => {
        // Place a real minecraft:jukebox as fugubot1 so BlockPlaceEvent registers ownership
        await rcon(`item replace entity ${BOT1} hotbar.0 with minecraft:jukebox 1`);
        bots[BOT1].setQuickBarSlot(0);
        await waitHeldItem(bots[BOT1], "jukebox", 4_000);
        await tpFacing(
          bots[BOT1],
          jukeboxPos.x - 2.5,
          jukeboxPos.y,
          jukeboxPos.z + 0.5,
          jukeboxPos.x + 0.5,
          jukeboxPos.y - 0.1,
          jukeboxPos.z + 0.5
        );
        await ctx.sleep(250);
        await writeBlockPlace(bots[BOT1], jukeboxPos.x, jukeboxPos.y - 1, jukeboxPos.z, 1, 1);
        let placed = await pollBlockType(jukeboxPos.x, jukeboxPos.y, jukeboxPos.z, "minecraft:jukebox", 3_500);
        if (!placed) {
          // Fallback: setblock + sneak empty-hand right-click registers ownership via onPlayerInteract
          ctx.note("direct block_place did not place jukebox; using sneak-interact registration fallback");
          await rcon(overworld(`setblock ${jukeboxPos.x} ${jukeboxPos.y} ${jukeboxPos.z} minecraft:jukebox`));
          await rcon(`clear ${BOT1}`);
          await tpFacing(
            bots[BOT1],
            jukeboxPos.x - 2.5,
            jukeboxPos.y,
            jukeboxPos.z + 0.5,
            jukeboxPos.x + 0.5,
            jukeboxPos.y + 0.5,
            jukeboxPos.z + 0.5
          );
          bots[BOT1].setControlState("sneak", true);
          await ctx.sleep(200);
          await writeBlockPlace(bots[BOT1], jukeboxPos.x, jukeboxPos.y, jukeboxPos.z, 1, 0.5);
          await ctx.sleep(500);
          bots[BOT1].setControlState("sneak", false);
          await closeGui(bots[BOT1]);
          placed = await pollBlockType(jukeboxPos.x, jukeboxPos.y, jukeboxPos.z, "minecraft:jukebox", 2_000);
        }
        if (!placed) throw new Error("failed to place minecraft:jukebox on platform");

        const playReply = await playerCommand(
          bots[BOT1],
          `/jb play ${FIXTURE_TRACK_ID}`,
          (line) => line.includes("再生開始") || line.includes("見つかりません"),
          15_000
        );
        if (!playReply.includes(`再生開始: ${FIXTURE_TITLE}`)) {
          throw new Error(`/jb play failed: ${playReply}`);
        }

        // Allow 10Hz playback tick to spawn hologram and populate ListeningRosterService
        await ctx.sleep(1_200);

        const status = await pollStatus(
          (text) => /activeSessions=[1-9]/.test(text) && text.includes(FIXTURE_TITLE),
          4_000
        );
        assertNoSecrets(status, "/jb status during playback");
        if (!status.includes(`[PLACED] ${FIXTURE_TITLE}`)) {
          throw new Error(`expected PLACED session in /jb status: ${clip(status, 240)}`);
        }

        // Verify +1.35m ItemDisplay and +1.85m TextDisplay hologram
        const itemDispOk = await pollEntityNear(
          "minecraft:item_display",
          jukeboxPos.x + 0.5,
          jukeboxPos.y + 1.35,
          jukeboxPos.z + 0.5,
          2,
          true,
          4_000
        );
        const textDispOk = await pollEntityNear(
          "minecraft:text_display",
          jukeboxPos.x + 0.5,
          jukeboxPos.y + 1.85,
          jukeboxPos.z + 0.5,
          2,
          true,
          4_000
        );
        if (!itemDispOk || !textDispOk) {
          throw new Error(`hologram missing: itemDisplay=${itemDispOk} textDisplay=${textDispOk}`);
        }
        const holoTag = await rcon(
          overworld(
            `data get entity @e[type=minecraft:item_display,x=${jukeboxPos.x + 0.5},y=${jukeboxPos.y + 1.35},z=${jukeboxPos.z + 0.5},distance=..2,limit=1] BukkitValues`
          )
        );
        if (!holoTag.includes("fugu_jb_display")) {
          throw new Error(`hologram ItemDisplay missing fugu_jb_display PDC: ${clip(holoTag, 200)}`);
        }

        // Aim bot1 at the jukebox + hologram and capture screenshot
        await tpFacing(
          bots[BOT1],
          jukeboxPos.x - 3.0,
          jukeboxPos.y,
          jukeboxPos.z + 0.5,
          jukeboxPos.x + 0.5,
          jukeboxPos.y + 1.2,
          jukeboxPos.z + 0.5
        );
        await ctx.sleep(300);
        const shotPlaced = await capture(bots[BOT1], "jukebox-placed-playing");

        // PlaceholderAPI check for non-playing listener fugubot2
        let papiSummary = "papi-absent";
        if (hasPapi) {
          const listening = (await rcon(`papi parse ${BOT2} %fugujukebox_listening%`)).trim();
          const track = (await rcon(`papi parse ${BOT2} %fugujukebox_track%`)).trim();
          const owner = (await rcon(`papi parse ${BOT2} %fugujukebox_owner%`)).trim();
          const badge = (await rcon(`papi parse ${BOT2} %fugujukebox_tab_badge%`)).trim();
          if (!/\btrue\b/i.test(listening)) {
            throw new Error(`PAPI listening for ${BOT2} want true, got: ${listening}`);
          }
          if (!track.includes(FIXTURE_TITLE)) {
            throw new Error(`PAPI track for ${BOT2} missing ${FIXTURE_TITLE}: ${track}`);
          }
          if (!owner.includes(BOT1)) {
            throw new Error(`PAPI owner for ${BOT2} missing ${BOT1}: ${owner}`);
          }
          if (!badge.includes("♪")) {
            throw new Error(`PAPI tab_badge for ${BOT2} missing ♪: ${badge}`);
          }
          papiSummary = `listening=${listening} track=${track} owner=${owner}`;
        } else {
          ctx.note("PlaceholderAPI not installed on verify server; PAPI assertion skipped");
        }

        // Requirement 17: fugubot2 grabs fugubot1's currently playing track in 0 seconds
        const tGrab0 = Date.now();
        const grabReply = await playerCommand(
          bots[BOT2],
          `/jb grab ${BOT1}`,
          (line) => line.includes("自分のライブラリへ取得しました") || line.includes("見つかりません") || line.includes("失敗"),
          15_000
        );
        const grabMs = Date.now() - tGrab0;
        if (!grabReply.includes("再生中の曲を自分のライブラリへ取得しました！")) {
          throw new Error(`${BOT2} /jb grab ${BOT1} failed: ${grabReply}`);
        }
        const bot2TracksFile = path.join(dataDir, "players", uuids[BOT2], "tracks.ndjson");
        if (!fs.existsSync(bot2TracksFile)) {
          throw new Error(`${BOT2} tracks.ndjson not created after /jb grab`);
        }
        const bot2TracksRaw = fs.readFileSync(bot2TracksFile, "utf8");
        if (!bot2TracksRaw.includes(audioHash) || !bot2TracksRaw.includes(FIXTURE_TITLE)) {
          throw new Error(`${BOT2} grabbed track missing shared audioHash/title`);
        }

        return `PLACED + hologram ok; ${shotPlaced}; ${papiSummary}; grab=${grabMs}ms (hash-shared)`;
      },
      90_000
    );

    // -----------------------------------------------------------------------
    // Step 5: EQ Copy-on-Write + Others EQ Override + Emitter Bypass + Volume
    // -----------------------------------------------------------------------
    await ctx.step(
      "eq cow, others eq, bypass & volume",
      async () => {
        // Run fugubot1 and fugubot2 command sequences concurrently (per-bot 11s spacing)
        const bot1Work = async () => {
          const sel = await playerCommand(
            bots[BOT1],
            "/jb eq select bass_boost",
            (line) => line.includes("EQを更新しました") || line.includes("EQエラー"),
            15_000
          );
          if (!sel.includes("EQを更新しました: Bass Boost")) {
            throw new Error(`bot1 eq select bass_boost failed: ${sel}`);
          }

          const cow = await playerCommand(
            bots[BOT1],
            "/jb eq set 0 6.0",
            (line) => line.includes("EQを更新しました") || line.includes("EQエラー"),
            15_000
          );
          if (!cow.includes("Bass Boost (Custom)")) {
            throw new Error(`bot1 eq CoW did not create personal copy: ${cow}`);
          }

          const listLines = await collectChatCommand(bots[BOT1], "/jb eq list", 2_000);
          const joined = listLines.join(" | ");
          if (!joined.includes("Bass Boost (Custom)") || !joined.includes("custom_bass_boost")) {
            throw new Error(`bot1 eq list missing active CoW profile: ${joined}`);
          }
          if (!joined.includes("bass_boost,") && !joined.includes(", bass_boost")) {
            throw new Error(`bot1 eq list missing immutable built-in bass_boost: ${joined}`);
          }
          return `bot1 CoW=${clip(cow, 80)}`;
        };

        const bot2Work = async () => {
          // JukeboxCommand syntax: /jb eq others <profileId|reset>
          const oth = await playerCommand(
            bots[BOT2],
            "/jb eq others vocal_clear",
            (line) => line.includes("EQを更新しました") || line.includes("EQエラー"),
            15_000
          );
          if (!oth.includes("EQを更新しました")) {
            throw new Error(`bot2 eq others vocal_clear failed: ${oth}`);
          }

          const byp = await playerCommand(
            bots[BOT2],
            "/jb eq bypass on",
            (line) => line.includes("EQを更新しました") || line.includes("EQエラー"),
            15_000
          );
          if (!byp.includes("EQを更新しました")) {
            throw new Error(`bot2 eq bypass on failed: ${byp}`);
          }

          const listLines = await collectChatCommand(bots[BOT2], "/jb eq list", 2_000);
          const joined = listLines.join(" | ");
          if (!joined.includes("他人用EQ: Vocal Clear") || !joined.includes("再生者EQバイパス: ON")) {
            throw new Error(`bot2 eq list state mismatch: ${joined}`);
          }

          const rst = await playerCommand(
            bots[BOT2],
            "/jb eq others reset",
            (line) => line.includes("EQを更新しました") || line.includes("EQエラー"),
            15_000
          );
          if (!rst.includes("EQを更新しました")) {
            throw new Error(`bot2 eq others reset failed: ${rst}`);
          }

          const volOwn = await playerCommand(
            bots[BOT2],
            "/jb volume own 75",
            (line) => line.includes("音量を更新しました"),
            15_000
          );
          if (!volOwn.includes("own=75%")) {
            throw new Error(`bot2 volume own 75 failed: ${volOwn}`);
          }

          const volOthers = await playerCommand(
            bots[BOT2],
            "/jb volume others 40",
            (line) => line.includes("音量を更新しました"),
            15_000
          );
          if (!volOthers.includes("own=75%") || !volOthers.includes("others=40%")) {
            throw new Error(`bot2 volume others 40 failed: ${volOthers}`);
          }
          return `bot2 others+bypass+reset + ${clip(volOthers, 80)}`;
        };

        const [r1, r2] = await Promise.all([bot1Work(), bot2Work()]);
        return `${r1}; ${r2}`;
      },
      110_000
    );

    // -----------------------------------------------------------------------
    // Step 6: Mob Headbang (Default ON + Exclusion Safety + Toggle)
    // -----------------------------------------------------------------------
    await ctx.step(
      "mob headbang, exclusion & toggle",
      async () => {
        const st = await rcon("jb status");
        if (!/activeSessions=[1-9]/.test(st)) {
          throw new Error(`expected active playback before headbang step: ${clip(st, 200)}`);
        }

        await rcon(
          overworld(
            `summon minecraft:pig ${jukeboxPos.x + 2.5} ${jukeboxPos.y} ${jukeboxPos.z + 2.5} {PersistenceRequired:1b,Tags:["${PIG_TAG}"]}`
          )
        );
        await rcon(
          overworld(
            `summon minecraft:villager ${jukeboxPos.x - 1.5} ${jukeboxPos.y} ${jukeboxPos.z + 2.5} {Invulnerable:1b,NoAI:1b,PersistenceRequired:1b,Rotation:[0.0f,0.0f],Tags:["${VIL_TAG}"]}`
          )
        );

        await tpFacing(
          bots[BOT1],
          jukeboxPos.x + 0.5,
          jukeboxPos.y,
          jukeboxPos.z - 3.5,
          jukeboxPos.x + 0.5,
          jukeboxPos.y + 0.8,
          jukeboxPos.z + 2.0
        );

        // Sample pig and invulnerable villager over ~1.6s while music is playing
        const pigPitches = [];
        const vilPitches = [];
        let maxPigFall = 0;
        for (let i = 0; i < 8; i += 1) {
          await ctx.sleep(200);
          const pigRot = await rcon(overworld(`data get entity @e[tag=${PIG_TAG},limit=1] Rotation`));
          let pigFall = await rcon(overworld(`data get entity @e[tag=${PIG_TAG},limit=1] fall_distance`));
          let fd = parseSingleFloat(pigFall);
          if (fd === null) {
            pigFall = await rcon(overworld(`data get entity @e[tag=${PIG_TAG},limit=1] FallDistance`));
            fd = parseSingleFloat(pigFall);
          }
          const vilRot = await rcon(overworld(`data get entity @e[tag=${VIL_TAG},limit=1] Rotation`));
          const pp = parseRotationPitch(pigRot);
          const vp = parseRotationPitch(vilRot);
          if (pp !== null) pigPitches.push(pp);
          if (vp !== null) vilPitches.push(vp);
          if (fd !== null && fd > maxPigFall) maxPigFall = fd;
        }
        const pigHealth = parseSingleFloat(
          await rcon(overworld(`data get entity @e[tag=${PIG_TAG},limit=1] Health`))
        );

        if (pigPitches.length < 4) {
          throw new Error(`failed to read pig Rotation samples: ${pigPitches.length}`);
        }
        const minPig = Math.min(...pigPitches);
        const maxPig = Math.max(...pigPitches);
        if (maxPig - minPig < 8 && maxPig < 15) {
          throw new Error(`pig did not headbang (pitches=${pigPitches.map((n) => n.toFixed(1)).join(",")})`);
        }
        if (maxPigFall > 0.01) {
          throw new Error(`pig accumulated fall_distance=${maxPigFall} during headbang micro-hop`);
        }
        if (pigHealth !== null && pigHealth < 10) {
          throw new Error(`pig lost health during headbang micro-hop: health=${pigHealth}`);
        }

        if (vilPitches.length < 4) {
          throw new Error(`failed to read invulnerable villager Rotation samples: ${vilPitches.length}`);
        }
        const vilMoved = vilPitches.some((p) => Math.abs(p) > 0.01);
        if (vilMoved) {
          throw new Error(
            `invulnerable villager was touched by headbang (pitches=${vilPitches.map((n) => n.toFixed(2)).join(",")})`
          );
        }

        const shotHb = await capture(bots[BOT1], "jukebox-headbang");

        const hbOff = await playerCommand(
          bots[BOT1],
          "/jb headbang off",
          (line) => line.includes("モブヘドバンを"),
          15_000
        );
        if (!hbOff.includes("モブヘドバンを OFF にしました")) {
          throw new Error(`headbang off failed: ${hbOff}`);
        }
        const hbOn = await playerCommand(
          bots[BOT1],
          "/jb headbang on",
          (line) => line.includes("モブヘドバンを"),
          15_000
        );
        if (!hbOn.includes("モブヘドバンを ON にしました")) {
          throw new Error(`headbang on failed: ${hbOn}`);
        }

        await rcon(overworld(`kill @e[tag=${PIG_TAG}]`));
        await rcon(overworld(`kill @e[tag=${VIL_TAG}]`));

        return `pig pitch=[${minPig.toFixed(1)}..${maxPig.toFixed(1)}] fall=${maxPigFall}; villager untouched; toggle OFF/ON ok; ${shotHb}`;
      },
      60_000
    );

    // -----------------------------------------------------------------------
    // Step 7: Vanilla Disc Interrupt/Resume & Idle Standalone Passthrough
    // -----------------------------------------------------------------------
    await ctx.step(
      "vanilla disc interrupt & standalone",
      async () => {
        await tpFacing(
          bots[BOT1],
          jukeboxPos.x - 2.5,
          jukeboxPos.y,
          jukeboxPos.z + 0.5,
          jukeboxPos.x + 0.5,
          jukeboxPos.y + 0.5,
          jukeboxPos.z + 0.5
        );
        await rcon(`item replace entity ${BOT1} hotbar.0 with minecraft:music_disc_cat 1`);
        bots[BOT1].setQuickBarSlot(0);
        await waitHeldItem(bots[BOT1], "music_disc_cat", 4_000);
        await ctx.sleep(200);

        // Insert disc while custom PLACED session is active -> VANILLA_DISC interrupt
        await writeBlockPlace(bots[BOT1], jukeboxPos.x, jukeboxPos.y, jukeboxPos.z, 1, 0.5);
        const interruptedStatus = await pollStatus((text) => text.includes("[VANILLA_DISC]"), 4_000);
        if (!interruptedStatus.includes("[VANILLA_DISC]")) {
          throw new Error(`vanilla disc did not interrupt custom playback: ${clip(interruptedStatus, 220)}`);
        }

        // Eject disc -> resumes PLACED custom playback
        await writeBlockPlace(bots[BOT1], jukeboxPos.x, jukeboxPos.y, jukeboxPos.z, 1, 0.5);
        const resumedStatus = await pollStatus(
          (text) => text.includes(`[PLACED] ${FIXTURE_TITLE}`),
          4_000
        );
        if (!resumedStatus.includes(`[PLACED] ${FIXTURE_TITLE}`)) {
          throw new Error(`ejecting disc did not resume custom playback: ${clip(resumedStatus, 220)}`);
        }
        await rcon(
          overworld(
            `kill @e[type=minecraft:item,x=${jukeboxPos.x},y=${jukeboxPos.y},z=${jukeboxPos.z},distance=..8]`
          )
        );

        // Explicitly stop custom playback
        const stopReply = await playerCommand(
          bots[BOT1],
          "/jb stop",
          (line) => line.includes("操作完了: STOP") || line.includes("セッションがありません"),
          15_000
        );
        if (!stopReply.includes("操作完了: STOP")) {
          throw new Error(`/jb stop failed: ${stopReply}`);
        }
        const idleStatus = await pollStatus((text) => text.includes("activeSessions=0"), 4_000);
        if (!idleStatus.includes("activeSessions=0")) {
          throw new Error(`session still active after /jb stop: ${clip(idleStatus, 220)}`);
        }
        const holoGone = await pollEntityNear(
          "minecraft:item_display",
          jukeboxPos.x + 0.5,
          jukeboxPos.y + 1.35,
          jukeboxPos.z + 0.5,
          2,
          false,
          3_000
        );
        if (!holoGone) throw new Error("world hologram remained after /jb stop");

        // Requirement 14: standalone vanilla disc insertion while idle -> 100% passthrough
        await rcon(`item replace entity ${BOT1} hotbar.0 with minecraft:music_disc_cat 1`);
        bots[BOT1].setQuickBarSlot(0);
        await waitHeldItem(bots[BOT1], "music_disc_cat", 4_000);
        await ctx.sleep(200);
        await writeBlockPlace(bots[BOT1], jukeboxPos.x, jukeboxPos.y, jukeboxPos.z, 1, 0.5);
        await ctx.sleep(500);
        let recordData = await rcon(
          overworld(`data get block ${jukeboxPos.x} ${jukeboxPos.y} ${jukeboxPos.z} RecordItem.id`)
        );
        if (!recordData.includes("music_disc_cat")) {
          recordData = await rcon(
            overworld(`data get block ${jukeboxPos.x} ${jukeboxPos.y} ${jukeboxPos.z} RecordItem`)
          );
        }
        if (!recordData.includes("music_disc_cat")) {
          throw new Error(`standalone vanilla disc was not inserted: ${clip(recordData, 200)}`);
        }
        const standaloneStatus = await rcon("jb status");
        if (!standaloneStatus.includes("activeSessions=0")) {
          throw new Error(
            `standalone vanilla disc created unexpected FuguJukebox session: ${clip(standaloneStatus, 200)}`
          );
        }

        // Eject standalone disc & clear dropped item
        await writeBlockPlace(bots[BOT1], jukeboxPos.x, jukeboxPos.y, jukeboxPos.z, 1, 0.5);
        await ctx.sleep(300);
        await rcon(
          overworld(
            `kill @e[type=minecraft:item,x=${jukeboxPos.x},y=${jukeboxPos.y},z=${jukeboxPos.z},distance=..8]`
          )
        );

        return "interrupt->VANILLA_DISC->resume PLACED ok; stop->idle ok; standalone disc passthrough ok";
      },
      45_000
    );

    // -----------------------------------------------------------------------
    // Step 8: Backpack Hotbar-Full Rejection & Equip + Unequip + Cleanup
    // -----------------------------------------------------------------------
    await ctx.step(
      "backpack hotbar-full guard, equip & cleanup",
      async () => {
        // Aim fugubot1 directly at the placed jukebox within 6 blocks
        await tpFacing(
          bots[BOT1],
          jukeboxPos.x - 2.5,
          jukeboxPos.y,
          jukeboxPos.z + 0.5,
          jukeboxPos.x + 0.5,
          jukeboxPos.y + 0.5,
          jukeboxPos.z + 0.5
        );
        await ctx.sleep(200);

        // Fill ALL 9 hotbar slots 0..8
        for (let slot = 0; slot < 9; slot += 1) {
          await rcon(`item replace entity ${BOT1} hotbar.${slot} with minecraft:stone 1`);
        }
        await ctx.sleep(250);

        const fullReply = await playerCommand(
          bots[BOT1],
          "/jb backpack",
          (line) => line.includes("ホットバーを開けてください") || line.includes("[Jukebox]"),
          15_000
        );
        if (!fullReply.includes("ホットバーを開けてください")) {
          throw new Error(`hotbar-full /jb backpack did not emit required message: ${fullReply}`);
        }
        // Placed jukebox block must NOT have been removed on hotbar-full rejection
        const stillThere = passed(
          await rcon(overworld(`execute if block ${jukeboxPos.x} ${jukeboxPos.y} ${jukeboxPos.z} minecraft:jukebox`))
        );
        if (!stillThere) {
          throw new Error("placed jukebox block disappeared despite hotbar-full rejection");
        }

        // Clear slot 8 only -> /jb backpack must succeed into slot 8
        await rcon(`item replace entity ${BOT1} hotbar.8 with minecraft:air`);
        await ctx.sleep(250);

        const equipReply = await playerCommand(
          bots[BOT1],
          "/jb backpack",
          (line) =>
            line.includes("ジュークボックスを背負いました") ||
            line.includes("背負いジュークボックスを装備しました") ||
            line.includes("回収ボックスからジュークボックスを復元しました") ||
            line.includes("ホットバーを開けてください"),
          15_000
        );
        if (
          !equipReply.includes("ジュークボックスを背負いました") &&
          !equipReply.includes("背負いジュークボックスを装備しました") &&
          !equipReply.includes("回収ボックスからジュークボックスを復元しました")
        ) {
          throw new Error(`/jb backpack equip failed after clearing slot 8: ${equipReply}`);
        }

        // Verify PDC backpack item in slot 8 using Paper 26.2 leaf paths (whole-item data get collapses lore items)
        const slot8Id = await rcon(`data get entity ${BOT1} Inventory[{Slot:8b}].id`);
        const slot8Pdc = await rcon(
          `data get entity ${BOT1} Inventory[{Slot:8b}].components."minecraft:custom_data".PublicBukkitValues`
        );
        if (
          !slot8Id.includes("minecraft:jukebox") ||
          !slot8Pdc.includes("fugu_jb_instance") ||
          !slot8Pdc.includes("fugu_jb_version") ||
          !slot8Pdc.includes("fugu_jb_nonce")
        ) {
          throw new Error(
            `slot 8 missing PDC backpack jukebox item: id=${clip(slot8Id, 120)} pdc=${clip(slot8Pdc, 200)}`
          );
        }

        // Verify back ItemDisplay spawned behind fugubot1
        const b1Pos = posOf(bots[BOT1]) || { x: jukeboxPos.x - 2.5, y: jukeboxPos.y, z: jukeboxPos.z + 0.5 };
        const backDispOk = await pollEntityNear(
          "minecraft:item_display",
          b1Pos.x,
          b1Pos.y + 1.15,
          b1Pos.z,
          2.5,
          true,
          4_000
        );
        if (!backDispOk) {
          throw new Error("back ItemDisplay did not spawn after equipping backpack");
        }

        // Position fugubot2 behind fugubot1 looking at fugubot1's back for screenshot
        await tpFacing(
          bots[BOT2],
          b1Pos.x - 2.8,
          b1Pos.y,
          b1Pos.z,
          b1Pos.x,
          b1Pos.y + 1.15,
          b1Pos.z
        );
        await ctx.sleep(400);
        const shotBp = await capture(bots[BOT2], "jukebox-backpack");

        // Unequip cleanly by placing the carried backpack item back onto the platform
        bots[BOT1].setQuickBarSlot(8);
        await waitHeldItem(bots[BOT1], "jukebox", 4_000);
        await tpFacing(
          bots[BOT1],
          jukeboxPos.x - 2.5,
          jukeboxPos.y,
          jukeboxPos.z + 0.5,
          jukeboxPos.x + 0.5,
          jukeboxPos.y - 0.1,
          jukeboxPos.z + 0.5
        );
        await ctx.sleep(250);
        await writeBlockPlace(bots[BOT1], jukeboxPos.x, jukeboxPos.y - 1, jukeboxPos.z, 1, 1);
        const placedBack = await pollBlockType(
          jukeboxPos.x,
          jukeboxPos.y,
          jukeboxPos.z,
          "minecraft:jukebox",
          4_000
        );
        if (!placedBack) {
          throw new Error("carried backpack jukebox failed to place back onto platform");
        }
        const backDispGone = await pollEntityNear(
          "minecraft:item_display",
          jukeboxPos.x,
          jukeboxPos.y + 1,
          jukeboxPos.z,
          8,
          false,
          3_000
        );
        if (!backDispGone) {
          throw new Error("back ItemDisplay remained after placing backpack down");
        }
        const slot8After = await rcon(`data get entity ${BOT1} Inventory[{Slot:8b}].id`);
        if (slot8After.includes("minecraft:jukebox")) {
          throw new Error(`backpack item remained in slot 8 after placing down: ${clip(slot8After, 160)}`);
        }

        // Break placed jukebox cleanly to consume registry instance, then check /jb admin cleanup
        await breakJukeboxAsBot1(jukeboxPos);
        await rcon(`clear ${BOT1}`);
        const cleanupReply = await rcon("jb admin cleanup");
        if (!cleanupReply.includes("孤児ディスプレイを回収しました: 0件")) {
          throw new Error(`expected 0 orphan displays in /jb admin cleanup, got: ${cleanupReply}`);
        }
        const lingeringItem = await pollEntityNear(
          "minecraft:item_display",
          jukeboxPos.x,
          jukeboxPos.y,
          jukeboxPos.z,
          20,
          false,
          2_000
        );
        const lingeringText = await pollEntityNear(
          "minecraft:text_display",
          jukeboxPos.x,
          jukeboxPos.y,
          jukeboxPos.z,
          20,
          false,
          2_000
        );
        if (!lingeringItem || !lingeringText) {
          throw new Error(`orphan displays remained: itemClean=${lingeringItem} textClean=${lingeringText}`);
        }

        return `hotbar-full rejected; slot8 PDC + back display ok; ${shotBp}; unequip & 0 orphans ok`;
      },
      60_000
    );

    // -----------------------------------------------------------------------
    // Step 9: Non-MOD Fallback Chest GUI Screenshot (/jb ui)
    // -----------------------------------------------------------------------
    await ctx.step(
      "fallback chest gui screenshot",
      async () => {
        await closeGui(bots[BOT1]);
        await pauseUntil(BOT1);
        const pendingWin = waitWindow(bots[BOT1], 12_000);
        bots[BOT1].chat("/jb ui");
        const win = await pendingWin;
        await ctx.sleep(300);

        const title = windowTitle(win);
        if (!title.includes("Jukebox") || !title.includes("ライブラリ")) {
          throw new Error(`unexpected fallback GUI title: ${title || "(empty)"}`);
        }
        const topSize = Number.isFinite(win.inventoryStart) ? win.inventoryStart : win.slots.length;
        if (topSize !== 54) {
          throw new Error(`expected 54-slot fallback Chest GUI, got ${topSize}`);
        }
        const slot0 = win.slots[0];
        const slot46 = win.slots[46];
        const slot47 = win.slots[47];
        const slot53 = win.slots[53];
        if (!slot0 || slot0.name !== "music_disc_otherside") {
          throw new Error(`fallback GUI slot 0 missing seeded track disc: ${slot0 ? slot0.name : "empty"}`);
        }
        if (!slot46 || slot46.name !== "bookshelf" || !slot47 || slot47.name !== "comparator" || !slot53 || slot53.name !== "barrier") {
          throw new Error(
            `fallback GUI nav bar mismatch: 46=${slot46?.name} 47=${slot47?.name} 53=${slot53?.name}`
          );
        }

        const shotGui = await capture(bots[BOT1], "jukebox-fallback-gui");
        await closeGui(bots[BOT1]);
        return `title="${title}" 54 slots + nav bar + seeded track; ${shotGui}`;
      },
      45_000
    );

    // -----------------------------------------------------------------------
    // Step 10: HTTP Media Delivery & Header-Only Auth Check
    // -----------------------------------------------------------------------
    await ctx.step(
      "http media delivery & header-only auth",
      async () => {
        const details = [];
        const probeOrigin = mediaMode === "STANDALONE" ? `http://127.0.0.1:${standalonePort}` : gatewayLocalUrl;

        // Verify /health on FuguMediaGateway (always required in GATEWAY mode; optional note in STANDALONE)
        if (mediaMode === "GATEWAY") {
          const healthRes = await fetch(`${gatewayLocalUrl}/health`, { signal: AbortSignal.timeout(5_000) });
          const healthBody = await healthRes.text();
          if (healthRes.status !== 200) {
            throw new Error(`gateway /health returned ${healthRes.status}: ${clip(healthBody, 200)}`);
          }
          let healthJson;
          try {
            healthJson = JSON.parse(healthBody);
          } catch {
            throw new Error(`gateway /health non-JSON: ${clip(healthBody, 200)}`);
          }
          if (!healthJson.ok || healthJson.service !== "MediaGateway") {
            throw new Error(`gateway /health unexpected body: ${clip(healthBody, 200)}`);
          }
          details.push(`health=200(jukebox=${Boolean(healthJson.jukebox)})`);
        } else {
          try {
            const gwRes = await fetch(`${gatewayLocalUrl}/health`, { signal: AbortSignal.timeout(2_500) });
            details.push(`gateway-health=${gwRes.status}`);
          } catch {
            details.push("standalone-mode");
          }
        }

        // Header-only auth check: ?token=fake MUST return 401 QUERY_TOKEN_FORBIDDEN
        const queryUrl = `${probeOrigin}/v1/jukebox/audio/${audioHash}?token=fake`;
        const queryRes = await fetch(queryUrl, { signal: AbortSignal.timeout(5_000) });
        const queryBody = await queryRes.text();
        if (queryRes.status !== 401 || !queryBody.includes("QUERY_TOKEN_FORBIDDEN")) {
          throw new Error(
            `expected 401 QUERY_TOKEN_FORBIDDEN from ${queryUrl}, got ${queryRes.status}: ${clip(queryBody, 200)}`
          );
        }
        details.push("queryToken=401(QUERY_TOKEN_FORBIDDEN)");

        // Missing Authorization header MUST return 401 NO_TOKEN
        const noAuthUrl = `${probeOrigin}/v1/jukebox/audio/${audioHash}`;
        const noAuthRes = await fetch(noAuthUrl, { signal: AbortSignal.timeout(5_000) });
        const noAuthBody = await noAuthRes.text();
        if (noAuthRes.status !== 401 || !noAuthBody.includes("NO_TOKEN")) {
          throw new Error(
            `expected 401 NO_TOKEN from ${noAuthUrl}, got ${noAuthRes.status}: ${clip(noAuthBody, 200)}`
          );
        }
        details.push("noAuth=401(NO_TOKEN)");

        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          throw new Error(
            `detected ${scan.fuguOrViaCount} Fugu/Via log errors: ${scan.lines
              .filter((l) => l.fuguOrVia)
              .slice(0, 2)
              .map((l) => clip(l.text, 180))
              .join(" || ")}`
          );
        }
        details.push("fuguViaErrors=0");
        return `${probeOrigin}: ${details.join(", ")}`;
      },
      30_000
    );
  } catch (err) {
    testError = err;
  } finally {
    try {
      await cleanup();
    } catch (cleanupErr) {
      if (!testError) testError = cleanupErr;
      else ctx.note(`cleanup error after failure: ${cleanupErr.message}`);
    }
  }
  if (testError) throw testError;
}
