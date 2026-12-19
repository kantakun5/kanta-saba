// B-165 comprehensive 2-Bot live verification on the verify 26.2 server.
// Uses ONLY fugubot1 and fugubot2. Refuses any production-looking FUGU_SERVER.
//
// Coverage:
//   1. Plugin load, /jb status metrics, and zero secret/token leakage.
//   2. Synthetic 2-track stereo Ogg Opus (ffmpeg) + 2x 512x512 PNG covers +
//      2x valid .viz fixtures seeded into verify plugins/FuguJukebox/ + /jb reload,
//      SSRF guard (/jb add http://127.0.0.1:8787/secret rejected),
//      and 2-track album creation/rename/list.
//   3. Placed jukebox playback (fugubot1) + hologram (ItemDisplay/TextDisplay) +
//      0-second hash-sharing /jb grab (fugubot2).
//   4. B-165 Sync Listen (Listen Along) full lifecycle:
//      - fugubot2 starts own playback -> /jb listen fugubot1 auto-stops own playback
//        and syncs to fugubot1 with 3D spatial mode within 48m (/jb sync status).
//      - Teleport fugubot2 70m+ away -> auto-switches to 2D + PAPI / ListeningRoster
//        (%fugujukebox_listening% = true) retained.
//      - Host /jb next (album track 2), /jb pause, /jb resume -> fugubot2 follows.
//      - Host /jb stop -> fugubot2 sync immediately cancelled + Japanese TOAST.
//      - Host /jb sync deny -> /jb listen fugubot1 rejected -> /jb sync allow ->
//        sync succeeds -> /jb sync deny mid-sync -> immediately cancelled + TOAST.
//   5. 10-band EQ Copy-on-Write, others EQ override/bypass/reset, dual-channel volume sync.
//   6. Mob headbang default ON, /jb headbang status, ON/OFF pitch contrast (fall_distance
//      <= 0.25 / Y displacement <= 0.25 / health unchanged gates), unknown-arg safety,
//      invulnerable villager untouched, standing tamed wolf + named villager attempted,
//      sitting cat exclusion attempted (B-260 Step 7 extension).
//   7. Vanilla disc interrupt/resume during custom play + standalone passthrough.
//   8. Backpack hotbar-full guard (exact "「ホットバーを開けてください」"), slot 8 equip
//      with PDC + back ItemDisplay, unequip, and /jb admin cleanup zero-orphan check.
//   9. Non-MOD fallback Chest GUI (/jb fallback and /jb ui on non-MOD fugubot1;
//      /jb fallback and S2C OPEN_UI on MOD-HELLO fugubot2).
//  10. HTTP media delivery (/health 200 jukebox=true + 401 QUERY_TOKEN_FORBIDDEN) +
//      strict finally cleanup of blocks, mobs, sessions, items, displays, and fixtures.

import { execFileSync } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import zlib from "node:zlib";

export const budgetMs = 10 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const BOTS = [BOT1, BOT2];

const COMMAND_GAP_MS = 11_000;
const DEFAULT_FFMPEG = "C:\\fugu-work\\tools\\ffmpeg\\bin\\ffmpeg.exe";

const CHANNEL_S2C = "fugu:jb_s2c";
const CHANNEL_C2S = "fugu:jb_c2s";

const TRACK1_ID = "trk_livetest01";
const TRACK1_TITLE = "LiveBeat 440Hz";
const TRACK1_ARTIST = "FuguSynth";
const TRACK1_SOURCE_KEY = "livetest:fixture:440hz";

const TRACK2_ID = "trk_livetest02";
const TRACK2_TITLE = "LiveHarmony 554Hz";
const TRACK2_ARTIST = "FuguSynth2";
const TRACK2_SOURCE_KEY = "livetest:fixture:554hz";

const FIXTURE_DURATION_MS = 180_000;

const PIG_TAG = "jb_b165_pig";
const VIL_TAG = "jb_b165_vil";
const WOLF_TAG = "jb_b165_wolf";
const NAMED_VIL_TAG = "jb_b165_namedvil";
const CAT_TAG = "jb_b165_cat";

// B-260 Step 7 draft gates (plan section 3.8 "案" values, re-checkable; NOT the 12/19
// choreography numbers). fall_distance is gated on the observed maximum because the
// plugin never writes fallDistance (safe micro-hop only sets velocityY=0.18); a normal
// game fall value is never assumed to be 0.
const HEADBANG_MAX_FALL_DISTANCE = 0.25;
const HEADBANG_MAX_Y_DISPLACEMENT = 0.25;
const HEADBANG_HEALTH_TOLERANCE = 0.1;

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
  const folder = path.basename(full.replace(/[\\/]+$/, ""));
  if (
    home.includes("コピー") ||
    full.includes("コピー") ||
    /26\.2\s*-\s*/.test(home) ||
    /26\.2\s*-\s*/.test(full) ||
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder))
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

function uuidToNbtInts(uuidStr) {
  const hex = String(uuidStr || "")
    .replace(/-/g, "")
    .toLowerCase();
  if (!/^[0-9a-f]{32}$/.test(hex)) return "0,0,0,0";
  const parts = [];
  for (let i = 0; i < 4; i += 1) {
    parts.push(Buffer.from(hex.slice(i * 8, i * 8 + 8), "hex").readInt32BE(0));
  }
  return parts.join(",");
}

function parsePosY(nbtReply) {
  const match = String(nbtReply ?? "").match(/\[([-\d.]+)d?,\s*([-\d.]+)d?,\s*([-\d.]+)d?\]/);
  if (!match) return null;
  const y = Number(match[2]);
  return Number.isFinite(y) ? y : null;
}

function sha256Hex(buf) {
  return crypto.createHash("sha256").update(buf).digest("hex").toLowerCase();
}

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

function generateCoverPng512(variant = 0) {
  const width = 512;
  const height = 512;
  const stride = 1 + width * 3;
  const raw = Buffer.alloc(height * stride);
  const cx = 256;
  const cy = 256;
  const bg = variant === 0 ? [34, 96, 178] : [186, 108, 28];
  const ring = variant === 0 ? [245, 245, 245] : [255, 243, 214];
  const center = variant === 0 ? [220, 236, 252] : [250, 224, 184];
  for (let y = 0; y < height; y += 1) {
    const row = y * stride;
    raw[row] = 0;
    for (let x = 0; x < width; x += 1) {
      const dx = x - cx;
      const dy = y - cy;
      const dist = Math.hypot(dx, dy);
      let [r, g, b] = bg;
      if (dist >= 150 && dist <= 195) {
        [r, g, b] = ring;
      } else if (dist < 64) {
        [r, g, b] = center;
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
  ihdr[8] = 8;
  ihdr[9] = 2;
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

function generateVizBinary(durationMs, bpm = 120.0, energyOffset = 0) {
  const frameStepMs = 50;
  const bandCount = 16;
  const frameCount = Math.max(1, Math.ceil(durationMs / frameStepMs));
  const stepBeatMs = Math.max(200, Math.round(60_000 / bpm));
  const beats = [];
  for (let ms = 0; ms < durationMs; ms += stepBeatMs) {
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
    const phase = f % 10;
    const onBeat = phase === 0 || phase === 1;
    for (let b = 0; b < bandCount; b += 1) {
      const bass = b < 4;
      const base = onBeat ? (bass ? 225 : 165) : bass ? 105 : 85;
      buf[cursor] = Math.max(0, Math.min(255, base + energyOffset));
      cursor += 1;
    }
  }
  buf.writeUInt32BE(crc32(buf, 0, bodyLen), bodyLen);
  return buf;
}

function fallbackMinimalOggOpus(tagSuffix = "1") {
  const opusHead = Buffer.alloc(19);
  opusHead.write("OpusHead", 0, "ascii");
  opusHead[8] = 1;
  opusHead[9] = 2;
  opusHead.writeUInt16LE(312, 10);
  opusHead.writeUInt32LE(48000, 12);
  opusHead.writeInt16LE(0, 16);
  opusHead[18] = 0;

  const vendor = Buffer.from(`FuguLiveTest-${tagSuffix}`, "ascii");
  const opusTags = Buffer.alloc(8 + 4 + vendor.length + 4);
  opusTags.write("OpusTags", 0, "ascii");
  opusTags.writeUInt32LE(vendor.length, 8);
  vendor.copy(opusTags, 12);
  opusTags.writeUInt32LE(0, 12 + vendor.length);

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

function generateOggOpus(ffmpegPath, toneHz = 440, beatHz = 90, tagSuffix = "1") {
  if (ffmpegPath && fs.existsSync(ffmpegPath)) {
    const tmpFile = path.join(os.tmpdir(), `fugu-b165-${tagSuffix}-${Date.now()}-${process.pid}.ogg`);
    try {
      const expr = `0.25*sin(2*PI*${toneHz}*t)+0.45*sin(2*PI*${beatHz}*t)*exp(-12*mod(t,0.5))`;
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
          `aevalsrc='${expr}|${expr}':s=48000:d=10`,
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
  return { bytes: fallbackMinimalOggOpus(tagSuffix), generator: "fallback-synthetic" };
}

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
  const fileBackups = new Map();
  const createdFiles = [];

  const bot2S2c = {
    envelopes: [],
    vizCount: 0,
  };

  let mediaMode = "GATEWAY";
  let standalonePort = 28765;
  let gatewayLocalUrl = "http://127.0.0.1:8787";
  let mediaRoot = assertInsideDir(pluginDir, path.join(pluginDir, "media"), "mediaRoot");
  let ffmpegPath = DEFAULT_FFMPEG;
  let hasPapi = false;

  let platform = null;
  let forceload = null;
  let farPad = null;
  let jukeboxPos = null;
  let bot2TempPos = null;
  let placeSeq = 1;
  let digSeq = 1;

  let audioHash1 = "";
  let coverHash1 = "";
  let audioHash2 = "";
  let coverHash2 = "";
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

  function clearBot2S2cEvents() {
    bot2S2c.envelopes.length = 0;
    bot2S2c.vizCount = 0;
  }

  function sendJukeboxEnvelope(bot, op, payload = {}) {
    const msg = JSON.stringify({ v: 1, op, ...payload });
    bot._client.write("custom_payload", {
      channel: CHANNEL_C2S,
      data: Buffer.from(msg, "utf8"),
    });
  }

  async function waitBot2Envelope(op, pred = null, timeoutMs = 8_000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const found = bot2S2c.envelopes.find((env) => env.op === op && (!pred || pred(env)));
      if (found) return found;
      await ctx.sleep(100);
    }
    const opsSeen = bot2S2c.envelopes.map((e) => e.op).slice(-12).join(", ") || "(none)";
    throw new Error(`bot2 did not receive S2C ${op} within ${timeoutMs}ms; recent=${opsSeen}`);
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
      // server-side facing already set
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

  async function breakJukeboxAs(bot, pos) {
    if (!pos || !bot) return;
    const exists = passed(
      await rcon(overworld(`execute if block ${pos.x} ${pos.y} ${pos.z} minecraft:jukebox`))
    );
    if (!exists) return;
    try {
      await tpFacing(bot, pos.x - 2.5, pos.y, pos.z + 0.5, pos.x + 0.5, pos.y + 0.5, pos.z + 0.5);
      await rcon(`gamemode creative ${bot.username}`);
      await ctx.sleep(150);
      const Vec = bot.entity.position.constructor;
      digSeq = (digSeq + 1) & 65535;
      bot._client.write("block_dig", {
        status: 0,
        location: new Vec(pos.x, pos.y, pos.z),
        face: 1,
        sequence: digSeq,
      });
      const broke = await pollBlockType(pos.x, pos.y, pos.z, "minecraft:air", 2_500);
      ctx.note(`creative break jukebox (${bot.username}): broke=${broke}`);
    } finally {
      await rcon(`gamemode survival ${bot.username}`);
    }
    await rcon(overworld(`setblock ${pos.x} ${pos.y} ${pos.z} minecraft:air`));
  }

  function assertFallbackChestGui(win, label) {
    const title = windowTitle(win);
    if (!title.includes("Jukebox") || !title.includes("ライブラリ")) {
      throw new Error(`${label} unexpected fallback GUI title: ${title || "(empty)"}`);
    }
    const topSize = Number.isFinite(win.inventoryStart) ? win.inventoryStart : win.slots.length;
    if (topSize !== 54) {
      throw new Error(`${label} expected 54-slot fallback Chest GUI, got ${topSize}`);
    }
    const slot0 = win.slots[0];
    const slot46 = win.slots[46];
    const slot47 = win.slots[47];
    const slot53 = win.slots[53];
    if (!slot0 || slot0.name !== "music_disc_otherside") {
      throw new Error(`${label} slot 0 missing seeded track disc: ${slot0 ? slot0.name : "empty"}`);
    }
    if (!slot46 || slot46.name !== "bookshelf" || !slot47 || slot47.name !== "comparator" || !slot53 || slot53.name !== "barrier") {
      throw new Error(
        `${label} nav bar mismatch: 46=${slot46?.name} 47=${slot47?.name} 53=${slot53?.name}`
      );
    }
    return title;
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
      if (/activeSessions=[1-9]/.test(st)) {
        if (bots[BOT1] && bots[BOT1].entity) {
          await playerCommand(
            bots[BOT1],
            "/jb stop",
            (l) => l.includes("操作完了") || l.includes("セッションがありません"),
            12_000
          ).catch(() => {});
        }
        if (bots[BOT2] && bots[BOT2].entity) {
          await playerCommand(
            bots[BOT2],
            "/jb stop",
            (l) => l.includes("操作完了") || l.includes("セッションがありません"),
            12_000
          ).catch(() => {});
        }
      }
    } catch {
      // best effort
    }
    try {
      if (jukeboxPos) {
        await breakJukeboxAs(bots[BOT1], jukeboxPos);
      }
      if (bot2TempPos) {
        await breakJukeboxAs(bots[BOT2], bot2TempPos);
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
      await rcon(overworld(`kill @e[tag=${WOLF_TAG}]`));
      await rcon(overworld(`kill @e[tag=${NAMED_VIL_TAG}]`));
      await rcon(overworld(`kill @e[tag=${CAT_TAG}]`));
    } catch {
      // entities may already be gone
    }
    if (platform) {
      try {
        await rcon(
          overworld(
            `kill @e[type=minecraft:item,x=${platform.x},y=${platform.y},z=${platform.z},distance=..20]`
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
    if (farPad) {
      try {
        await rcon(
          overworld(
            `fill ${farPad.x - 2} ${farPad.y - 1} ${farPad.z - 2} ${farPad.x + 2} ${farPad.y + 3} ${farPad.z + 2} minecraft:air`
          )
        );
        await rcon(
          overworld(
            `forceload remove ${farPad.x - 2} ${farPad.z - 2} ${farPad.x + 2} ${farPad.z + 2}`
          )
        );
        farPad = null;
      } catch (err) {
        problems.push(`farPad clear: ${err.message}`);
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
    // Step 1: Plugin Load & /jb status + Zero Secret Leakage
    // -----------------------------------------------------------------------
    await ctx.step(
      "plugin load, /jb status & secret guard",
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
    // Step 2: Join fugubot1 (non-MOD) & fugubot2 (Companion HELLO) + Platform
    // -----------------------------------------------------------------------
    await ctx.step(
      "join bots, bot2 companion hello & platform",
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

        // Register S2C plugin channel on fugubot2 so it receives SYNC_STATE, SYNC_CLOCK,
        // SESSION_UPSERT/STOP, TOAST, OPEN_UI, SETTINGS_SYNC, and populates TAB_ROSTER / PAPI.
        // Keep fugubot1 as non-MOD so Step 9 verifies both /jb fallback and /jb ui Chest GUI.
        bots[BOT2]._client.registerChannel(CHANNEL_S2C, null, true);
        bots[BOT2]._client.registerChannel(CHANNEL_C2S, null, true);
        bots[BOT2]._client.on(CHANNEL_S2C, (buf) => {
          if (!Buffer.isBuffer(buf) || buf.length === 0) return;
          if (buf.length >= 2 && buf[0] === 0x4a && buf[1] === 0x56) {
            bot2S2c.vizCount += 1;
            return;
          }
          try {
            const parsed = JSON.parse(buf.toString("utf8"));
            if (parsed && typeof parsed.op === "string") {
              bot2S2c.envelopes.push(parsed);
              if (bot2S2c.envelopes.length > 250) {
                bot2S2c.envelopes.splice(0, bot2S2c.envelopes.length - 250);
              }
            }
          } catch {
            // ignore non-JSON payload
          }
        });
        await ctx.sleep(250);
        sendJukeboxEnvelope(bots[BOT2], "HELLO");
        const helloAck = await waitBot2Envelope("HELLO_ACK", null, 10_000);
        if (!helloAck.gatewayMode) {
          throw new Error(`HELLO_ACK missing gatewayMode: ${JSON.stringify(helloAck)}`);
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
        return `${BOT1}=${uuids[BOT1]} (non-MOD) ${BOT2}=${uuids[BOT2]} (HELLO_ACK=${helloAck.gatewayMode}) @ ${jukeboxPos.x},${jukeboxPos.y},${jukeboxPos.z}`;
      },
      120_000
    );

    // -----------------------------------------------------------------------
    // Step 3: Seed 2 Tracks + 2 PNG Covers + 2 .viz + /jb reload + SSRF + Album
    // -----------------------------------------------------------------------
    await ctx.step(
      "seed 2 tracks/covers/viz, ssrf guard & 2-track album",
      async () => {
        const audio1 = generateOggOpus(ffmpegPath, 440, 90, "1");
        const audio2 = generateOggOpus(ffmpegPath, 554.37, 110, "2");
        audioHash1 = sha256Hex(audio1.bytes);
        audioHash2 = sha256Hex(audio2.bytes);
        const coverPng1 = generateCoverPng512(0);
        const coverPng2 = generateCoverPng512(1);
        coverHash1 = sha256Hex(coverPng1);
        coverHash2 = sha256Hex(coverPng2);
        if (audioHash1 === audioHash2 || coverHash1 === coverHash2) {
          throw new Error("seeded fixtures must produce distinct audio/cover SHA-256 hashes");
        }
        const vizBytes1 = generateVizBinary(FIXTURE_DURATION_MS, 120.0, 0);
        const vizBytes2 = generateVizBinary(FIXTURE_DURATION_MS, 132.0, 8);

        writeFileTracked(path.join(mediaRoot, "audio", `${audioHash1}.ogg`), audio1.bytes);
        writeFileTracked(path.join(mediaRoot, "covers", `${coverHash1}.png`), coverPng1);
        writeFileTracked(path.join(mediaRoot, "viz", `${audioHash1}.viz`), vizBytes1);

        writeFileTracked(path.join(mediaRoot, "audio", `${audioHash2}.ogg`), audio2.bytes);
        writeFileTracked(path.join(mediaRoot, "covers", `${coverHash2}.png`), coverPng2);
        writeFileTracked(path.join(mediaRoot, "viz", `${audioHash2}.viz`), vizBytes2);

        const nowSec = Math.floor(Date.now() / 1000);
        const mediaIndexPath = path.join(dataDir, "media-index.ndjson");
        upsertNdjsonLine(
          mediaIndexPath,
          (row) => row && row.audioHash === audioHash1,
          {
            audioHash: audioHash1,
            format: "opus",
            sizeBytes: audio1.bytes.length,
            durationMs: FIXTURE_DURATION_MS,
            defaultCoverHash: coverHash1,
            firstAddedEpochSec: nowSec,
          }
        );
        upsertNdjsonLine(
          mediaIndexPath,
          (row) => row && row.audioHash === audioHash2,
          {
            audioHash: audioHash2,
            format: "opus",
            sizeBytes: audio2.bytes.length,
            durationMs: FIXTURE_DURATION_MS,
            defaultCoverHash: coverHash2,
            firstAddedEpochSec: nowSec,
          }
        );

        const bot1Dir = path.join(dataDir, "players", uuids[BOT1]);
        const bot2Dir = path.join(dataDir, "players", uuids[BOT2]);
        backupFileOnce(path.join(bot1Dir, "albums.ndjson"));
        backupFileOnce(path.join(bot1Dir, "settings.json"));
        backupFileOnce(path.join(bot2Dir, "tracks.ndjson"));
        backupFileOnce(path.join(bot2Dir, "albums.ndjson"));
        backupFileOnce(path.join(bot2Dir, "settings.json"));

        upsertNdjsonLine(
          path.join(bot1Dir, "tracks.ndjson"),
          (row) => row && row.trackId === TRACK1_ID,
          {
            trackId: TRACK1_ID,
            audioHash: audioHash1,
            coverHash: coverHash1,
            title: TRACK1_TITLE,
            artist: TRACK1_ARTIST,
            durationMs: FIXTURE_DURATION_MS,
            sourceKey: TRACK1_SOURCE_KEY,
            format: "opus",
            coverSource: "fixture",
            addedAtEpochSec: nowSec,
          }
        );
        upsertNdjsonLine(
          path.join(bot1Dir, "tracks.ndjson"),
          (row) => row && row.trackId === TRACK2_ID,
          {
            trackId: TRACK2_ID,
            audioHash: audioHash2,
            coverHash: coverHash2,
            title: TRACK2_TITLE,
            artist: TRACK2_ARTIST,
            durationMs: FIXTURE_DURATION_MS,
            sourceKey: TRACK2_SOURCE_KEY,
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
          `seeded 2 tracks (${audio1.generator}) t1=${audio1.bytes.length}B t2=${audio2.bytes.length}B covers=${coverPng1.length}/${coverPng2.length}B`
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

        // 2-track album create -> add x2 -> rename -> list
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

        const add1Reply = await playerCommand(
          bots[BOT1],
          `/jb album add ${albumId} ${TRACK1_ID}`,
          (line) => line.includes("曲を追加しました") || line.includes("エラー:"),
          15_000
        );
        if (!add1Reply.includes("曲を追加しました") || !add1Reply.includes("1曲")) {
          throw new Error(`album add track1 failed: ${add1Reply}`);
        }

        const add2Reply = await playerCommand(
          bots[BOT1],
          `/jb album add ${albumId} ${TRACK2_ID}`,
          (line) => line.includes("曲を追加しました") || line.includes("エラー:"),
          15_000
        );
        if (!add2Reply.includes("曲を追加しました") || !add2Reply.includes("2曲")) {
          throw new Error(`album add track2 failed: ${add2Reply}`);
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
          (line) => line.includes(albumId) && line.includes("LiveAlbum2") && line.includes("2曲")
        );
        if (!matched) {
          throw new Error(`album list missing LiveAlbum2 (${albumId}, 2曲): ${listLines.join(" | ")}`);
        }
        return `2 tracks(${audio1.generator}) + 2 covers + 2 viz; ssrf=rejected; album=${albumId} -> LiveAlbum2 (2曲)`;
      },
      110_000
    );

    // -----------------------------------------------------------------------
    // Step 4: Placed Jukebox Playback + Hologram + 0s Hash-Sharing /jb grab
    // -----------------------------------------------------------------------
    await ctx.step(
      "placed playback, hologram, papi & 0s grab",
      async () => {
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
          `/jb play ${TRACK1_ID}`,
          (line) => line.includes("再生開始") || line.includes("見つかりません"),
          15_000
        );
        if (!playReply.includes(`再生開始: ${TRACK1_TITLE}`)) {
          throw new Error(`/jb play failed: ${playReply}`);
        }

        await ctx.sleep(1_200);

        const status = await pollStatus(
          (text) => /activeSessions=[1-9]/.test(text) && text.includes(TRACK1_TITLE),
          4_000
        );
        assertNoSecrets(status, "/jb status during playback");
        if (!status.includes(`[PLACED] ${TRACK1_TITLE}`)) {
          throw new Error(`expected PLACED session in /jb status: ${clip(status, 240)}`);
        }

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
        const shotPlaced = await capture(bots[BOT1], "b165-placed-playing");

        let papiSummary = "papi-absent";
        if (hasPapi) {
          const listening = (await rcon(`papi parse ${BOT2} %fugujukebox_listening%`)).trim();
          const track = (await rcon(`papi parse ${BOT2} %fugujukebox_track%`)).trim();
          const owner = (await rcon(`papi parse ${BOT2} %fugujukebox_owner%`)).trim();
          const badge = (await rcon(`papi parse ${BOT2} %fugujukebox_tab_badge%`)).trim();
          if (!/\btrue\b/i.test(listening)) {
            throw new Error(`PAPI listening for ${BOT2} want true, got: ${listening}`);
          }
          if (!track.includes(TRACK1_TITLE)) {
            throw new Error(`PAPI track for ${BOT2} missing ${TRACK1_TITLE}: ${track}`);
          }
          if (!owner.includes(BOT1)) {
            throw new Error(`PAPI owner for ${BOT2} missing ${BOT1}: ${owner}`);
          }
          if (!badge.includes("♪")) {
            throw new Error(`PAPI tab_badge for ${BOT2} missing ♪: ${badge}`);
          }
          papiSummary = `listening=${listening} track=${track} owner=${owner}`;
        }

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
        if (!bot2TracksRaw.includes(audioHash1) || !bot2TracksRaw.includes(TRACK1_TITLE)) {
          throw new Error(`${BOT2} grabbed track missing shared audioHash/title`);
        }

        return `PLACED + hologram ok; ${shotPlaced}; ${papiSummary}; grab=${grabMs}ms`;
      },
      90_000
    );

    // -----------------------------------------------------------------------
    // Step 5: B-165 Sync Listen (Listen Along) Comprehensive Verification
    // -----------------------------------------------------------------------
    await ctx.step(
      "b165 sync listen (auto-stop, 3D->2D, next/pause/resume, host stop, allow/deny)",
      async () => {
        // 5a) Start 2-track album on host fugubot1
        const albumPlayReply = await playerCommand(
          bots[BOT1],
          `/jb album play ${albumId} 0`,
          (line) => line.includes("アルバム再生を開始しました") || line.includes("見つかりません") || line.includes("ありません"),
          15_000
        );
        if (!albumPlayReply.includes("アルバム再生を開始しました")) {
          throw new Error(`host /jb album play failed: ${albumPlayReply}`);
        }

        // 5b) fugubot2 looks AWAY from fugubot1's jukebox, equips own backpack, and starts own playback
        await tpFacing(
          bots[BOT2],
          jukeboxPos.x + 4.5,
          jukeboxPos.y,
          jukeboxPos.z + 0.5,
          jukeboxPos.x + 12.0,
          jukeboxPos.y + 1.5,
          jukeboxPos.z + 0.5
        );
        await ctx.sleep(200);
        const bp2Reply = await playerCommand(
          bots[BOT2],
          "/jb backpack",
          (line) =>
            line.includes("背負いジュークボックスを装備しました") ||
            line.includes("ジュークボックスを背負いました") ||
            line.includes("すでに背負いジュークボックスを装備中です"),
          15_000
        );
        if (
          !bp2Reply.includes("背負いジュークボックスを装備しました") &&
          !bp2Reply.includes("ジュークボックスを背負いました") &&
          !bp2Reply.includes("すでに背負いジュークボックスを装備中です")
        ) {
          throw new Error(`bot2 /jb backpack failed: ${bp2Reply}`);
        }

        const playOwnReply = await playerCommand(
          bots[BOT2],
          `/jb play ${TRACK1_TITLE}`,
          (line) => line.includes("再生開始") || line.includes("見つかりません"),
          15_000
        );
        if (!playOwnReply.includes(`再生開始: ${TRACK1_TITLE}`)) {
          throw new Error(`bot2 own /jb play failed: ${playOwnReply}`);
        }
        const bothPlayingStatus = await pollStatus(
          (text) => text.includes(`${BOT1} [PLACED]`) && text.includes(`${BOT2} [BACKPACK]`),
          4_000
        );
        if (!bothPlayingStatus.includes(`${BOT2} [BACKPACK]`)) {
          throw new Error(`expected bot2 BACKPACK session before sync listen: ${clip(bothPlayingStatus, 240)}`);
        }

        // 5c) fugubot2 runs /jb listen fugubot1 -> own playback auto-stopped, 3D sync <=48m
        clearBot2S2cEvents();
        const listenReply = await playerCommand(
          bots[BOT2],
          `/jb listen ${BOT1}`,
          (line) => line.includes("同期聴取を開始しました") || line.includes("許可していません") || line.includes("再生していません"),
          15_000
        );
        if (!listenReply.includes(`同期聴取を開始しました: ${BOT1}`)) {
          throw new Error(`bot2 /jb listen ${BOT1} failed: ${listenReply}`);
        }

        // Own session must have auto-stopped
        const postListenStatus = await pollStatus(
          (text) => text.includes(`${BOT1} [PLACED]`) && !text.includes(`${BOT2} [BACKPACK]`),
          4_000
        );
        if (postListenStatus.includes(`${BOT2} [BACKPACK]`)) {
          throw new Error(`bot2 own playback was NOT auto-stopped on /jb listen: ${clip(postListenStatus, 240)}`);
        }
        await waitBot2Envelope("SESSION_STOP", null, 6_000);
        const syncUpsert = await waitBot2Envelope(
          "SESSION_UPSERT",
          (e) => e.syncListen === true && e.syncHostName === BOT1,
          6_000
        );
        if (!syncUpsert.audioToken || !(syncUpsert.syncSeq > 0)) {
          throw new Error(`sync SESSION_UPSERT missing token/syncSeq: ${JSON.stringify(syncUpsert)}`);
        }
        await waitBot2Envelope(
          "SYNC_STATE",
          (e) => e.active === true && e.spatialMode === "3D" && e.hostName === BOT1,
          6_000
        );

        const syncStatus3d = await playerCommand(
          bots[BOT2],
          "/jb sync status",
          (line) => line.includes("同期中:"),
          15_000
        );
        if (!syncStatus3d.includes(`同期中: ${BOT1} [3D]`)) {
          throw new Error(`expected [3D] sync status within 48m, got: ${syncStatus3d}`);
        }

        // 5d) Teleport fugubot2 80m away (>48m) -> auto-switch to 2D + PAPI listening=true
        const farX = jukeboxPos.x + 80;
        const farY = jukeboxPos.y;
        const farZ = jukeboxPos.z;
        await rcon(overworld(`forceload add ${farX - 2} ${farZ - 2} ${farX + 2} ${farZ + 2}`));
        await rcon(overworld(`fill ${farX - 2} ${farY - 1} ${farZ - 2} ${farX + 2} ${farY - 1} ${farZ + 2} minecraft:stone`));
        await rcon(overworld(`fill ${farX - 2} ${farY} ${farZ - 2} ${farX + 2} ${farY + 3} ${farZ + 2} minecraft:air`));
        farPad = { x: farX, y: farY, z: farZ };
        clearBot2S2cEvents();
        await tpFacing(bots[BOT2], farX + 0.5, farY, farZ + 0.5, jukeboxPos.x + 0.5, jukeboxPos.y + 0.5, jukeboxPos.z + 0.5);
        await waitBot2Envelope(
          "SYNC_STATE",
          (e) => e.active === true && e.spatialMode === "2D" && e.hostName === BOT1,
          8_000
        );
        await waitBot2Envelope("SYNC_CLOCK", null, 6_000);

        const syncStatus2d = await playerCommand(
          bots[BOT2],
          "/jb sync status",
          (line) => line.includes("同期中:"),
          15_000
        );
        if (!syncStatus2d.includes(`同期中: ${BOT1} [2D]`)) {
          throw new Error(`expected [2D] sync status at 80m, got: ${syncStatus2d}`);
        }
        if (hasPapi) {
          const farListening = (await rcon(`papi parse ${BOT2} %fugujukebox_listening%`)).trim();
          const farOwner = (await rcon(`papi parse ${BOT2} %fugujukebox_owner%`)).trim();
          if (!/\btrue\b/i.test(farListening) || !farOwner.includes(BOT1)) {
            throw new Error(`PAPI far sync mismatch: listening=${farListening} owner=${farOwner}`);
          }
        }

        // 5e) Host /jb next -> Track 2, then /jb pause -> /jb resume while fugubot2 stays synced
        clearBot2S2cEvents();
        const nextReply = await playerCommand(
          bots[BOT1],
          "/jb next",
          (line) => line.includes("操作完了: NEXT") || line.includes("次の曲がありません"),
          15_000
        );
        if (!nextReply.includes("操作完了: NEXT")) {
          throw new Error(`host /jb next failed: ${nextReply}`);
        }
        await waitBot2Envelope(
          "SESSION_UPSERT",
          (e) => e.syncListen === true && e.track && e.track.title === TRACK2_TITLE,
          8_000
        );
        const syncStatusTrack2 = await playerCommand(
          bots[BOT2],
          "/jb sync status",
          (line) => line.includes("同期中:"),
          15_000
        );
        if (!syncStatusTrack2.includes(TRACK2_TITLE) || !syncStatusTrack2.includes("[2D]")) {
          throw new Error(`bot2 did not follow album track 2: ${syncStatusTrack2}`);
        }

        clearBot2S2cEvents();
        const pauseReply = await playerCommand(
          bots[BOT1],
          "/jb pause",
          (line) => line.includes("操作完了: PAUSE"),
          15_000
        );
        if (!pauseReply.includes("操作完了: PAUSE")) {
          throw new Error(`host /jb pause failed: ${pauseReply}`);
        }
        await waitBot2Envelope(
          "SESSION_UPSERT",
          (e) => e.syncListen === true && e.paused === true,
          6_000
        );

        clearBot2S2cEvents();
        const resumeReply = await playerCommand(
          bots[BOT1],
          "/jb resume",
          (line) => line.includes("操作完了: RESUME"),
          15_000
        );
        if (!resumeReply.includes("操作完了: RESUME")) {
          throw new Error(`host /jb resume failed: ${resumeReply}`);
        }
        await waitBot2Envelope(
          "SESSION_UPSERT",
          (e) => e.syncListen === true && e.paused === false,
          6_000
        );

        // 5f) Host /jb stop -> immediate cancel + Japanese TOAST notification
        clearBot2S2cEvents();
        const stopReply = await playerCommand(
          bots[BOT1],
          "/jb stop",
          (line) => line.includes("操作完了: STOP"),
          15_000
        );
        if (!stopReply.includes("操作完了: STOP")) {
          throw new Error(`host /jb stop failed: ${stopReply}`);
        }
        await waitBot2Envelope("SESSION_STOP", null, 6_000);
        await waitBot2Envelope(
          "SYNC_STATE",
          (e) => e.active === false && e.spatialMode === "NONE",
          6_000
        );
        const stopToast = await waitBot2Envelope(
          "TOAST",
          (e) => String(e.message || "").includes("ホストの再生が停止したため同期聴取を終了しました"),
          6_000
        );
        const afterStopSync = await playerCommand(
          bots[BOT2],
          "/jb sync status",
          (line) => line.includes("同期中:"),
          15_000
        );
        if (!afterStopSync.includes("同期中: なし")) {
          throw new Error(`bot2 sync was not cleared on host stop: ${afterStopSync}`);
        }

        // Return bot2 to platform and consume bot2's temporary backpack cleanly before Step 8/9
        await tpFacing(
          bots[BOT2],
          jukeboxPos.x + 2.5,
          jukeboxPos.y,
          jukeboxPos.z + 2.5,
          jukeboxPos.x + 3.5,
          jukeboxPos.y - 0.1,
          jukeboxPos.z + 3.5
        );
        const b2Held = bots[BOT2].inventory.items().find((i) => i.name === "jukebox");
        if (b2Held && b2Held.slot >= 36 && b2Held.slot <= 44) {
          bots[BOT2].setQuickBarSlot(b2Held.slot - 36);
          await waitHeldItem(bots[BOT2], "jukebox", 3_000);
          await ctx.sleep(200);
          bot2TempPos = { x: jukeboxPos.x + 3, y: jukeboxPos.y, z: jukeboxPos.z + 3 };
          await writeBlockPlace(bots[BOT2], bot2TempPos.x, bot2TempPos.y - 1, bot2TempPos.z, 1, 1);
          if (await pollBlockType(bot2TempPos.x, bot2TempPos.y, bot2TempPos.z, "minecraft:jukebox", 3_000)) {
            await breakJukeboxAs(bots[BOT2], bot2TempPos);
          }
          bot2TempPos = null;
        }
        await tpFacing(
          bots[BOT2],
          jukeboxPos.x + 4.5,
          jukeboxPos.y,
          jukeboxPos.z + 0.5,
          jukeboxPos.x + 0.5,
          jukeboxPos.y + 0.5,
          jukeboxPos.z + 0.5
        );

        // 5g) Host re-plays, /jb sync deny -> listen rejected -> /jb sync allow -> listen ok -> /jb sync deny mid-sync -> immediate cancel
        const replayReply = await playerCommand(
          bots[BOT1],
          `/jb play ${TRACK1_ID}`,
          (line) => line.includes("再生開始"),
          15_000
        );
        if (!replayReply.includes(`再生開始: ${TRACK1_TITLE}`)) {
          throw new Error(`host replay failed: ${replayReply}`);
        }

        const denyReply = await playerCommand(
          bots[BOT1],
          "/jb sync deny",
          (line) => line.includes("同期聴取の許可を"),
          15_000
        );
        if (!denyReply.includes("同期聴取の許可を OFF にしました")) {
          throw new Error(`host /jb sync deny failed: ${denyReply}`);
        }

        const rejectedListen = await playerCommand(
          bots[BOT2],
          `/jb listen ${BOT1}`,
          (line) => line.includes("許可していません") || line.includes("同期聴取を開始しました"),
          15_000
        );
        if (!rejectedListen.includes("相手プレイヤーは同期聴取を許可していません")) {
          throw new Error(`expected /jb listen rejection while denied, got: ${rejectedListen}`);
        }

        const allowReply = await playerCommand(
          bots[BOT1],
          "/jb sync allow",
          (line) => line.includes("同期聴取の許可を"),
          15_000
        );
        if (!allowReply.includes("同期聴取の許可を ON にしました")) {
          throw new Error(`host /jb sync allow failed: ${allowReply}`);
        }

        const acceptedListen = await playerCommand(
          bots[BOT2],
          `/jb listen ${BOT1}`,
          (line) => line.includes("同期聴取を開始しました") || line.includes("許可していません"),
          15_000
        );
        if (!acceptedListen.includes(`同期聴取を開始しました: ${BOT1}`)) {
          throw new Error(`expected /jb listen success after allow, got: ${acceptedListen}`);
        }

        clearBot2S2cEvents();
        const midDenyReply = await playerCommand(
          bots[BOT1],
          "/jb sync deny",
          (line) => line.includes("同期聴取の許可を"),
          15_000
        );
        if (!midDenyReply.includes("同期聴取の許可を OFF にしました")) {
          throw new Error(`host mid-sync /jb sync deny failed: ${midDenyReply}`);
        }
        await waitBot2Envelope("SESSION_STOP", null, 6_000);
        await waitBot2Envelope(
          "SYNC_STATE",
          (e) => e.active === false && e.spatialMode === "NONE",
          6_000
        );
        const denyToast = await waitBot2Envelope(
          "TOAST",
          (e) => String(e.message || "").includes("ホストが同期聴取をオフにしたため終了しました"),
          6_000
        );
        const afterDenySync = await playerCommand(
          bots[BOT2],
          "/jb sync status",
          (line) => line.includes("同期中:"),
          15_000
        );
        if (!afterDenySync.includes("同期中: なし")) {
          throw new Error(`bot2 sync was not cleared on mid-sync deny: ${afterDenySync}`);
        }

        const restoreAllow = await playerCommand(
          bots[BOT1],
          "/jb sync allow",
          (line) => line.includes("同期聴取の許可を"),
          15_000
        );
        if (!restoreAllow.includes("同期聴取の許可を ON にしました")) {
          throw new Error(`restore /jb sync allow failed: ${restoreAllow}`);
        }

        return `auto-stop own ok; 3D->2D ok; next/pause/resume ok; stop toast=${clip(stopToast.message, 40)}; deny/allow/mid-deny toast=${clip(denyToast.message, 40)}`;
      },
      260_000
    );

    // -----------------------------------------------------------------------
    // Step 6: 10-Band EQ CoW + Others EQ Override/Bypass + Dual-Channel Volume
    // -----------------------------------------------------------------------
    await ctx.step(
      "eq cow, others eq, bypass & dual-channel volume sync",
      async () => {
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

          clearBot2S2cEvents();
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
          await waitBot2Envelope(
            "SETTINGS_SYNC",
            (e) => e.settings && Math.abs(e.settings.ownVolume - 0.75) < 0.01 && Math.abs(e.settings.othersVolume - 0.4) < 0.01,
            6_000
          );
          return `bot2 others+bypass+reset + ${clip(volOthers, 80)}`;
        };

        const [r1, r2] = await Promise.all([bot1Work(), bot2Work()]);
        return `${r1}; ${r2}`;
      },
      110_000
    );

    // -----------------------------------------------------------------------
    // Step 7 (B-260 extension): Mob Headbang default ON / ON-OFF contrast /
    // /jb headbang status / unknown-arg safety / exclusions.
    // Draft gates: pig max fall_distance <= 0.25, Y displacement <= 0.25,
    // health unchanged within 0.1 (plan section 3.8 "案" values). Rationale: the
    // plugin only sets velocityY=0.18 for the safe micro-hop and never writes
    // fallDistance (MobHeadbangService.applyHeadbang), so the observed maximum is
    // gated instead of assuming fallDistance is 0 in normal play.
    // Standing tamed wolf / named villager / sitting cat are attempted when the
    // harness can summon+observe them; unobservable items are deferred to unit
    // tests and real-client CUT04 and noted below (trade GUI operation is not
    // required in this harness).
    // Explicitly NOT covered by this harness (deferred to unit tests / CUT04, per
    // B-260 section 3.8): duplicate-session handling, cold-cache/missing-.viz
    // behaviour, and normal trade / pet-behaviour contrast. Trade GUI operation is
    // not required here.
    // -----------------------------------------------------------------------
    await ctx.step(
      "mob headbang default on, exclusion, status & toggle (B-260)",
      async () => {
        const st = await rcon("jb status");
        if (!/activeSessions=[1-9]/.test(st)) {
          throw new Error(`expected active playback before headbang step: ${clip(st, 200)}`);
        }

        // Default-ON evidence (file): persisted BOT1 setting before any toggle in this step.
        let defaultSettingNote = "settings-file-unreadable";
        try {
          const settingsPath = path.join(dataDir, "players", uuids[BOT1], "settings.json");
          if (fs.existsSync(settingsPath)) {
            const parsed = JSON.parse(fs.readFileSync(settingsPath, "utf8"));
            defaultSettingNote = `mobHeadbangEnabled=${parsed.mobHeadbangEnabled}`;
            if (parsed.mobHeadbangEnabled !== true) {
              throw new Error(
                `expected default mobHeadbangEnabled=true at step start, got ${parsed.mobHeadbangEnabled}`
              );
            }
          }
        } catch (err) {
          if (String(err.message).includes("expected default")) throw err;
          defaultSettingNote = `settings-file-unreadable (${err.message})`;
        }
        ctx.note(`headbang default setting at step start: ${defaultSettingNote}`);
        ctx.note(
          "deferred to unit tests/CUT04 (not covered by this harness): duplicate-session, cold-cache/missing-.viz, normal trade/pet-behaviour contrast"
        );

        const ownerNbt = uuidToNbtInts(uuids[BOT1]);
        // AI ブタが中央のジュークボックス（高さ1）に自動ジャンプして Y 変位 1.000 になるフレーク（run5/runB）を防ぐ 1x1 ガラスペン。lookAt/ホップは 1x1 内でも検証可能
        const ix = jukeboxPos.x + 2;
        const iy = jukeboxPos.y;
        const iz = jukeboxPos.z + 2;
        for (const layerY of [iy, iy + 1]) {
          await rcon(overworld(`fill ${ix - 1} ${layerY} ${iz - 1} ${ix + 1} ${layerY} ${iz - 1} minecraft:glass`));
          await rcon(overworld(`fill ${ix - 1} ${layerY} ${iz + 1} ${ix + 1} ${layerY} ${iz + 1} minecraft:glass`));
          await rcon(overworld(`fill ${ix - 1} ${layerY} ${iz} ${ix - 1} ${layerY} ${iz} minecraft:glass`));
          await rcon(overworld(`fill ${ix + 1} ${layerY} ${iz} ${ix + 1} ${layerY} ${iz} minecraft:glass`));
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
        await rcon(
          overworld(
            `summon minecraft:wolf ${jukeboxPos.x + 3.5} ${jukeboxPos.y} ${jukeboxPos.z - 1.5} {Owner:[I;${ownerNbt}],Sitting:0b,PersistenceRequired:1b,Tags:["${WOLF_TAG}"]}`
          )
        );
        await rcon(
          overworld(
            `summon minecraft:villager ${jukeboxPos.x - 2.5} ${jukeboxPos.y} ${jukeboxPos.z - 1.5} {CustomName:'{"text":"B260NamedVillager"}',CustomNameVisible:1b,PersistenceRequired:1b,Tags:["${NAMED_VIL_TAG}"]}`
          )
        );
        await rcon(
          overworld(
            `summon minecraft:cat ${jukeboxPos.x + 0.5} ${jukeboxPos.y} ${jukeboxPos.z - 2.5} {Owner:[I;${ownerNbt}],Sitting:1b,PersistenceRequired:1b,Tags:["${CAT_TAG}"]}`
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

        const pitches = {
          pigA: [],
          pigB: [],
          pigC: [],
          pigD: [],
          wolf: [],
          namedVil: [],
          cat: [],
          vilInv: [],
        };
        let pigFallMax = 0;
        let pigYMin = Number.POSITIVE_INFINITY;
        let pigYMax = Number.NEGATIVE_INFINITY;
        let pigHealthFirst = null;
        let headbangCurrentlyOff = false;
        let noaiOnNote = "NoAI ON: not checked";
        let noaiOffNote = "NoAI OFF: not checked";
        let noaiReOnNote = "NoAI re-ON: not checked";
        let noaiFinalNote = "NoAI final: not checked";

        function pitchRange(list) {
          return list.length ? Math.max(...list) - Math.min(...list) : 0;
        }
        function pitchMoving(list) {
          return list.length >= 4 && (pitchRange(list) >= 8 || Math.max(...list) >= 15);
        }
        function fmtPitches(list) {
          return list.map((n) => n.toFixed(1)).join(",");
        }
        function readBot1HeadbangSetting() {
          try {
            const settingsPath = path.join(dataDir, "players", uuids[BOT1], "settings.json");
            if (!fs.existsSync(settingsPath)) return null;
            const parsed = JSON.parse(fs.readFileSync(settingsPath, "utf8"));
            return typeof parsed.mobHeadbangEnabled === "boolean" ? parsed.mobHeadbangEnabled : null;
          } catch {
            return null;
          }
        }
        // /jb headbang on|off only marks the in-memory setting dirty; the file is flushed
        // by an async 100-tick (5s) task, so an immediate read usually still shows the old
        // value. Poll (200ms x 35 = ~7s, covering one flush cycle with margin) until the
        // persisted value matches, and fail verification (never silently pass) if the file
        // stays unreadable (null) or never reaches the expected value.
        async function waitForHeadbangSetting(expected, label) {
          let last = null;
          for (let attempt = 0; attempt < 35; attempt += 1) {
            last = readBot1HeadbangSetting();
            if (last === expected) return last;
            await ctx.sleep(200);
          }
          last = readBot1HeadbangSetting();
          if (last === null) {
            throw new Error(
              `${label}: settings persistence unverifiable (settings.json unreadable after ~7s polling)`
            );
          }
          throw new Error(
            `${label}: settings.json did not reach mobHeadbangEnabled=${expected} within ~7s (last=${last})`
          );
        }

        async function readPitch(tag) {
          const rot = await rcon(overworld(`data get entity @e[tag=${tag},limit=1] Rotation`));
          return parseRotationPitch(rot);
        }
        // NoAI lifecycle (B-260 rev.4/5): a named villager is frozen (NoAI=1b) only
        // while headbang applies and released when it stops. Paper 26.2 writes the
        // NoAI tag only while isNoAi() is true, so an AI-on entity has no NoAI tag:
        // 1b = frozen / tag absent = AI on (false). For an existing entity the
        // absent-tag replies are "Can't get NoAI; tag doesn't exist", "has no data
        // tag" and "Found no elements"; a missing entity ("Found no entities" ...)
        // or any other uninterpretable reply must fail instead of reading as false.
        async function readNoAIWithReply(tag) {
          const reply = await rcon(overworld(`data get entity @e[tag=${tag},limit=1] NoAI`));
          const text = String(reply ?? "");
          if (/found no entities|no entities were found|no entity was found|no entity matches/i.test(text)) {
            throw new Error(
              `failed to read NoAI for tag=${tag} (entity not found): ${clip(text, 200)}`
            );
          }
          if (/has no data|no data tag|found no elements|tag doesn't exist/i.test(text)) {
            return { value: false, reply: text };
          }
          const matches = [...text.matchAll(/\b([01])b\b/g)];
          if (matches.length) {
            return { value: matches[matches.length - 1][1] === "1", reply: text };
          }
          throw new Error(`failed to parse NoAI reply for tag=${tag}: ${clip(text, 200)}`);
        }
        async function waitForNoAI(tag, expected, label) {
          let last = null;
          let lastReply = null;
          let lastError = null;
          for (let attempt = 0; attempt < 20; attempt += 1) {
            try {
              const observed = await readNoAIWithReply(tag);
              last = observed.value;
              lastReply = observed.reply;
              lastError = null;
              if (last === expected) return last;
            } catch (err) {
              // Entity-not-found, unparseable replies and transient RCON errors are
              // retried for ~3s (fail-safe: still throws below if never resolved).
              lastError = err;
            }
            await ctx.sleep(150);
          }
          const detailParts = [];
          if (last !== null) detailParts.push(`last=${last}`);
          if (lastReply) detailParts.push(`last reply: ${clip(String(lastReply), 200)}`);
          if (lastError) detailParts.push(`last error: ${lastError.message}`);
          const detail = detailParts.length ? detailParts.join("; ") : "no observation";
          throw new Error(
            `${label}: NoAI for tag=${tag} did not become ${expected} ` +
              `(${expected ? "1b (frozen)" : "tag absent (AI on/false)"}) within ~3s (${detail})`
          );
        }
        async function readPigHealth() {
          return parseSingleFloat(await rcon(overworld(`data get entity @e[tag=${PIG_TAG},limit=1] Health`)));
        }
        async function pollPigFallY() {
          let fallReply = await rcon(overworld(`data get entity @e[tag=${PIG_TAG},limit=1] fall_distance`));
          let fd = parseSingleFloat(fallReply);
          if (fd === null) {
            fallReply = await rcon(overworld(`data get entity @e[tag=${PIG_TAG},limit=1] FallDistance`));
            fd = parseSingleFloat(fallReply);
          }
          if (fd !== null && fd > pigFallMax) pigFallMax = fd;
          const y = parsePosY(await rcon(overworld(`data get entity @e[tag=${PIG_TAG},limit=1] Pos`)));
          if (y !== null) {
            if (y < pigYMin) pigYMin = y;
            if (y > pigYMax) pigYMax = y;
          }
        }
        async function pollPhase(rounds, pigKey, opts = {}) {
          const extras = Boolean(opts.extras);
          const side = Boolean(opts.side);
          for (let i = 0; i < rounds; i += 1) {
            await ctx.sleep(200);
            const pp = await readPitch(PIG_TAG);
            if (pp !== null) pitches[pigKey].push(pp);
            if (extras) await pollPigFallY();
            if (side) {
              const wp = await readPitch(WOLF_TAG);
              if (wp !== null) pitches.wolf.push(wp);
              const np = await readPitch(NAMED_VIL_TAG);
              if (np !== null) pitches.namedVil.push(np);
              const cp = await readPitch(CAT_TAG);
              if (cp !== null) pitches.cat.push(cp);
            }
            const vp = await readPitch(VIL_TAG);
            if (vp !== null) pitches.vilInv.push(vp);
          }
        }
        function pigYDisplacement() {
          return Number.isFinite(pigYMin) && Number.isFinite(pigYMax) ? pigYMax - pigYMin : 0;
        }
        function assertPigFallYHealth(pigHealthLast, label) {
          if (pigFallMax > HEADBANG_MAX_FALL_DISTANCE) {
            throw new Error(
              `${label}: pig max fall_distance=${pigFallMax} exceeds draft gate ${HEADBANG_MAX_FALL_DISTANCE}`
            );
          }
          if (pigYDisplacement() > HEADBANG_MAX_Y_DISPLACEMENT) {
            throw new Error(
              `${label}: pig Y displacement=${pigYDisplacement().toFixed(3)} exceeds draft gate ${HEADBANG_MAX_Y_DISPLACEMENT}`
            );
          }
          if (
            pigHealthFirst !== null &&
            pigHealthLast !== null &&
            Math.abs(pigHealthLast - pigHealthFirst) > HEADBANG_HEALTH_TOLERANCE
          ) {
            throw new Error(
              `${label}: pig health changed ${pigHealthFirst} -> ${pigHealthLast} (tolerance ${HEADBANG_HEALTH_TOLERANCE})`
            );
          }
        }

        try {
          // Phase A: default ON (no headbang command issued in this step yet).
          pigHealthFirst = await readPigHealth();
          await pollPhase(10, "pigA", { extras: true, side: true });
          const pigHealthAfterA = await readPigHealth();

          if (pitches.pigA.length < 4) {
            throw new Error(`failed to read pig Rotation samples: ${pitches.pigA.length}`);
          }
          if (!pitchMoving(pitches.pigA)) {
            throw new Error(`pig did not headbang by default (pitches=${fmtPitches(pitches.pigA)})`);
          }
          assertPigFallYHealth(pigHealthAfterA, "phase A (default ON)");

          if (pitches.vilInv.length < 4) {
            throw new Error(`failed to read invulnerable villager Rotation samples: ${pitches.vilInv.length}`);
          }
          if (pitches.vilInv.some((p) => Math.abs(p) > 0.01)) {
            throw new Error(
              `invulnerable villager was touched by headbang (pitches=${pitches.vilInv.map((n) => n.toFixed(2)).join(",")})`
            );
          }

          // Wolf/named-villager pitch gates deliberately use the pitch axis only: AI walking
          // mainly varies yaw, while pitch is the headbang signal. The relative ON/OFF
          // pitch contrast for walking mobs is provided by real-client CUT04.
          // Sitting cat is gated differently below: its natural look-up is negative pitch.
          ctx.note("wolf/named-villager gates use pitch axis (walking mainly varies yaw); relative contrast covered by CUT04");
          let wolfNote = "deferred to CUT04/unit tests (wolf not observable in harness)";
          if (pitches.wolf.length >= 4) {
            if (!pitchMoving(pitches.wolf)) {
              throw new Error(`standing tamed wolf did not headbang (pitches=${fmtPitches(pitches.wolf)})`);
            }
            wolfNote = `standing tamed wolf headbanged (pitch range=${pitchRange(pitches.wolf).toFixed(1)})`;
          } else {
            ctx.note(`wolf samples=${pitches.wolf.length}; ${wolfNote}`);
          }
          let namedVilNote = "deferred to CUT04/unit tests (named villager not observable in harness)";
          if (pitches.namedVil.length >= 4) {
            if (!pitchMoving(pitches.namedVil)) {
              throw new Error(`named villager did not headbang (pitches=${fmtPitches(pitches.namedVil)})`);
            }
            namedVilNote = `named villager headbanged (pitch range=${pitchRange(pitches.namedVil).toFixed(1)})`;
          } else {
            ctx.note(`named villager samples=${pitches.namedVil.length}; ${namedVilNote}`);
          }
          // Sitting tamed cat: it does not move and is excluded from headbang, but
          // Paper 26.2 Cat.registerGoals() includes LookAtPlayerGoal(Player, 10.0),
          // so a sitting cat naturally looks up at a nearby player, with pitch
          // down to -40 deg (default max head pitch: getMaxHeadXRot() = 40).
          // Natural look-up is always pitch <= 0, whereas the headbang SMALL-group
          // onBeat nod for cats is a downward (positive) pitch (26 + 14*energy,
          // amp 1.10, clamped to +40; >= +25 even when calm). Only a positive
          // pitch > 1 therefore counts as a headbang trace; negative pitch
          // (incl. -40 look-up) and near-zero jitter are allowed.
          let catNote = "deferred to CUT04/unit tests (sitting cat not observable in harness)";
          if (pitches.cat.length >= 4) {
            const catDown = pitches.cat.filter((p) => p > 1);
            if (catDown.length > 0) {
              throw new Error(
                `sitting tamed cat was touched by headbang (downward pitches=${catDown.map((p) => p.toFixed(1)).join(",")}; all=${fmtPitches(pitches.cat)})`
              );
            }
            catNote = "sitting tamed cat untouched (no downward headbang; natural look-up allowed)";
          } else {
            ctx.note(`sitting cat samples=${pitches.cat.length}; ${catNote}`);
          }

          // NoAI lifecycle, phase A (default ON, before any /jb headbang off):
          // the named villager must be frozen (1b) while headbang applies, the
          // unnamed villager keeps its summoned NoAI:1b, and the pig stays AI-on
          // (NoAI tag absent = false). Poll via waitForNoAI so transient reads retry.
          const namedNoAIA = await waitForNoAI(NAMED_VIL_TAG, true, "phase A default ON (named villager NoAI)");
          const unnamedNoAIA = await waitForNoAI(VIL_TAG, true, "phase A default ON (unnamed villager NoAI)");
          const pigNoAIA = await waitForNoAI(PIG_TAG, false, "phase A default ON (pig NoAI)");
          noaiOnNote = `NoAI ON: namedVillager=${namedNoAIA} unnamedVillager=${unnamedNoAIA} pig=${pigNoAIA}`;
          ctx.note(noaiOnNote);

          const shotHb = await capture(bots[BOT1], "b165-headbang");

          // OFF contrast.
          const hbOff = await playerCommand(
            bots[BOT1],
            "/jb headbang off",
            (line) => line.includes("モブヘドバンを"),
            15_000
          );
          if (!hbOff.includes("モブヘドバンを OFF にしました")) {
            throw new Error(`headbang off failed: ${hbOff}`);
          }
          headbangCurrentlyOff = true;
          const offSetting = await waitForHeadbangSetting(false, "headbang off");
          ctx.note(`headbang setting persisted after off: mobHeadbangEnabled=${offSetting}`);
          await pollPhase(8, "pigB");
          if (pitches.pigB.length < 4) {
            throw new Error(`failed to read pig Rotation samples after headbang off: ${pitches.pigB.length}`);
          }
          // Pig OFF gate: during the OFF poll the pig may wander randomly to
          // within 6 blocks of BOT1/BOT2 and look up at a nearby player.
          // Paper 26.2 Pig.registerGoals() includes LookAtPlayerGoal(Player, 6.0f),
          // so natural look-up is a negative pitch only (p <= 0; the pig's
          // RandomLookAroundGoal also keeps pitch 0). The B-260 headbang
          // QUAD-group downward nod for the pig is a positive pitch (onBeat
          // 26 + 14*energy, amp 1.00, >= ~+26.9 even when calm, clamped to +40;
          // offBeat sine can reach about -28.8). Only a downward positive
          // pitch > 1 therefore counts as a "still headbanging" trace; negative
          // natural look-up (e.g. -9..-17 seen in rev5 run3/run4) and near-zero
          // are allowed. A pitchRange > 2 gate would false-positive on that
          // natural look-up range.
          const pigOffDown = pitches.pigB.filter((p) => p > 1);
          if (pigOffDown.length > 0) {
            throw new Error(
              `pig did not stop headbanging after /jb headbang off (downward pitches=${pigOffDown.map((p) => p.toFixed(1)).join(",")}; all=${fmtPitches(pitches.pigB)})`
            );
          }

          // NoAI lifecycle after OFF: the named villager must be released (NoAI
          // tag absent = AI on/false) once the service tick stops applying
          // headbang; the pig stays AI-on (tag absent).
          const namedNoAIOff = await waitForNoAI(NAMED_VIL_TAG, false, "headbang off (NoAI release)");
          const pigNoAIOff = await waitForNoAI(PIG_TAG, false, "headbang off (pig NoAI)");
          noaiOffNote = `NoAI OFF: namedVillager=${namedNoAIOff} pig=${pigNoAIOff}`;
          ctx.note(noaiOffNote);

          // ON resume.
          const hbOn = await playerCommand(
            bots[BOT1],
            "/jb headbang on",
            (line) => line.includes("モブヘドバンを"),
            15_000
          );
          if (!hbOn.includes("モブヘドバンを ON にしました")) {
            throw new Error(`headbang on failed: ${hbOn}`);
          }
          headbangCurrentlyOff = false;
          const onSetting = await waitForHeadbangSetting(true, "headbang on");
          ctx.note(`headbang setting persisted after on: mobHeadbangEnabled=${onSetting}`);
          await pollPhase(8, "pigC", { extras: true });
          if (!pitchMoving(pitches.pigC)) {
            throw new Error(`pig did not resume headbang after /jb headbang on (pitches=${fmtPitches(pitches.pigC)})`);
          }
          const pigHealthLast = await readPigHealth();
          assertPigFallYHealth(pigHealthLast, "phase C (resumed ON)");

          // NoAI lifecycle after re-ON: the named villager must be re-frozen
          // (1b); the pig stays AI-on (NoAI tag absent = false).
          const namedNoAIReOn = await waitForNoAI(NAMED_VIL_TAG, true, "headbang on (NoAI re-freeze)");
          const pigNoAIReOn = await waitForNoAI(PIG_TAG, false, "headbang on (pig NoAI)");
          noaiReOnNote = `NoAI re-ON: namedVillager=${namedNoAIReOn} pig=${pigNoAIReOn}`;
          ctx.note(noaiReOnNote);
          ctx.note(
            `fallDistance rationale: plugin sets velocityY=0.18 only and never writes fallDistance; observed max gate ${HEADBANG_MAX_FALL_DISTANCE} applies (no zero assumption for normal play)`
          );

          // /jb headbang status output (read-only; must not change the setting).
          const statusLines = await collectChatCommand(bots[BOT1], "/jb headbang status", 2_500);
          const statusJoined = statusLines.join(" | ");
          assertNoSecrets(statusJoined, "/jb headbang status output");
          const headbangLine = statusLines.find((line) => line.includes("モブヘドバン"));
          if (!headbangLine || !headbangLine.includes("ON") || headbangLine.includes("OFF")) {
            throw new Error(`unexpected /jb headbang status output: ${clip(statusJoined, 300)}`);
          }
          ctx.note(`/jb headbang status: ${clip(statusJoined, 400)}`);

          // Unknown argument: usage shown, setting unchanged (pitch still moving in phase D).
          const bogusReply = await playerCommand(
            bots[BOT1],
            "/jb headbang bogus",
            (line) => line.includes("[Jukebox]"),
            15_000
          );
          if (!String(bogusReply).toLowerCase().includes("status")) {
            throw new Error(`unknown headbang arg did not show usage containing "status": ${bogusReply}`);
          }
          await pollPhase(6, "pigD");
          if (!pitchMoving(pitches.pigD)) {
            throw new Error(`headbang setting changed by unknown arg (pitches=${fmtPitches(pitches.pigD)})`);
          }
          if (pitches.vilInv.some((p) => Math.abs(p) > 0.01)) {
            throw new Error(
              `invulnerable villager was touched by headbang in a later phase (pitches=${pitches.vilInv.map((n) => n.toFixed(2)).join(",")})`
            );
          }

          // NoAI lifecycle, phase D (unknown arg must not change the setting):
          // headbang is still ON, so the named villager stays frozen (1b), the
          // unnamed villager keeps its summoned NoAI:1b unchanged, and the pig
          // stays AI-on (NoAI tag absent = false).
          const namedNoAID = await waitForNoAI(NAMED_VIL_TAG, true, "phase D (named villager NoAI)");
          const unnamedNoAID = await waitForNoAI(VIL_TAG, true, "phase D (unnamed villager NoAI unchanged)");
          const pigNoAID = await waitForNoAI(PIG_TAG, false, "phase D (pig NoAI)");
          noaiFinalNote = `NoAI final (phase D): namedVillager=${namedNoAID} unnamedVillager=${unnamedNoAID} pig=${pigNoAID}`;
          ctx.note(noaiFinalNote);

          const minPigA = Math.min(...pitches.pigA);
          const maxPigA = Math.max(...pitches.pigA);
          return (
            `default=${defaultSettingNote}; pigA=[${minPigA.toFixed(1)}..${maxPigA.toFixed(1)}] ` +
            `fallMax=${pigFallMax} yDisp=${pigYDisplacement().toFixed(3)} health=${pigHealthFirst}->${pigHealthLast}; ` +
            `offDown=${pitches.pigB.filter((p) => p > 1).length} (rawRange=${pitchRange(pitches.pigB).toFixed(1)}); resume+unknown-arg ok; status ok; ` +
            `NoAI lifecycle ok (ON frozen/OFF released/re-ON frozen, unnamed unchanged, pig unchanged): ${noaiOnNote}; ${noaiOffNote}; ${noaiReOnNote}; ${noaiFinalNote}; ` +
            `invulnerable villager untouched; ${wolfNote}; ${namedVilNote}; ${catNote}; ${shotHb}`
          );
        } finally {
          if (headbangCurrentlyOff) {
            try {
              await playerCommand(
                bots[BOT1],
                "/jb headbang on",
                (line) => line.includes("モブヘドバンを"),
                12_000
              );
            } catch {
              // best effort; outer cleanup restores backed-up settings files
            }
          }
          for (const tag of [PIG_TAG, VIL_TAG, WOLF_TAG, NAMED_VIL_TAG, CAT_TAG]) {
            try {
              await rcon(overworld(`kill @e[tag=${tag}]`));
            } catch {
              // entity already gone
            }
          }
          try {
            await rcon(overworld(`fill ${ix - 1} ${iy} ${iz - 1} ${ix + 1} ${iy + 3} ${iz + 1} minecraft:air`));
          } catch {
            // pen already gone (best effort)
          }
        }
      },
      240_000
    );

    // -----------------------------------------------------------------------
    // Step 8: Vanilla Disc Interrupt/Resume & Standalone Passthrough
    // -----------------------------------------------------------------------
    await ctx.step(
      "vanilla disc interrupt/resume & standalone passthrough",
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

        await writeBlockPlace(bots[BOT1], jukeboxPos.x, jukeboxPos.y, jukeboxPos.z, 1, 0.5);
        const interruptedStatus = await pollStatus((text) => text.includes("[VANILLA_DISC]"), 4_000);
        if (!interruptedStatus.includes("[VANILLA_DISC]")) {
          throw new Error(`vanilla disc did not interrupt custom playback: ${clip(interruptedStatus, 220)}`);
        }

        await writeBlockPlace(bots[BOT1], jukeboxPos.x, jukeboxPos.y, jukeboxPos.z, 1, 0.5);
        const resumedStatus = await pollStatus(
          (text) => text.includes(`[PLACED] ${TRACK1_TITLE}`),
          4_000
        );
        if (!resumedStatus.includes(`[PLACED] ${TRACK1_TITLE}`)) {
          throw new Error(`ejecting disc did not resume custom playback: ${clip(resumedStatus, 220)}`);
        }
        await rcon(
          overworld(
            `kill @e[type=minecraft:item,x=${jukeboxPos.x},y=${jukeboxPos.y},z=${jukeboxPos.z},distance=..8]`
          )
        );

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

        await writeBlockPlace(bots[BOT1], jukeboxPos.x, jukeboxPos.y, jukeboxPos.z, 1, 0.5);
        await ctx.sleep(300);
        await rcon(
          overworld(
            `kill @e[type=minecraft:item,x=${jukeboxPos.x},y=${jukeboxPos.y},z=${jukeboxPos.z},distance=..8]`
          )
        );

        return "interrupt->VANILLA_DISC->resume PLACED ok; stop->idle ok; standalone passthrough ok";
      },
      45_000
    );

    // -----------------------------------------------------------------------
    // Step 9: Backpack Hotbar-Full Rejection + Equip + Back Display + Cleanup
    // -----------------------------------------------------------------------
    await ctx.step(
      "backpack hotbar-full guard, equip, unequip & 0 orphans",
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
        await ctx.sleep(200);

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
        if (!fullReply.includes("「ホットバーを開けてください」")) {
          throw new Error(`hotbar-full /jb backpack did not emit exact message: ${fullReply}`);
        }
        const stillThere = passed(
          await rcon(overworld(`execute if block ${jukeboxPos.x} ${jukeboxPos.y} ${jukeboxPos.z} minecraft:jukebox`))
        );
        if (!stillThere) {
          throw new Error("placed jukebox block disappeared despite hotbar-full rejection");
        }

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
        const shotBp = await capture(bots[BOT2], "b165-backpack");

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

        await breakJukeboxAs(bots[BOT1], jukeboxPos);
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

        return `hotbar-full exact guard ok; slot8 PDC + back display ok; ${shotBp}; unequip & 0 orphans ok`;
      },
      60_000
    );

    // -----------------------------------------------------------------------
    // Step 10: Non-MOD Fallback Chest GUI (/jb fallback and /jb ui)
    // -----------------------------------------------------------------------
    await ctx.step(
      "fallback chest gui (/jb fallback & /jb ui)",
      async () => {
        // Non-MOD fugubot1: /jb fallback opens 54-slot Chest GUI
        await closeGui(bots[BOT1]);
        await pauseUntil(BOT1);
        const fbPending = waitWindow(bots[BOT1], 12_000);
        bots[BOT1].chat("/jb fallback");
        const fbWin = await fbPending;
        await ctx.sleep(300);
        const fbTitle = assertFallbackChestGui(fbWin, `${BOT1} /jb fallback`);
        const shotGui = await capture(bots[BOT1], "b165-fallback-gui");
        await closeGui(bots[BOT1]);

        // Non-MOD fugubot1: /jb ui also falls back to 54-slot Chest GUI
        await pauseUntil(BOT1);
        const uiPending = waitWindow(bots[BOT1], 12_000);
        bots[BOT1].chat("/jb ui");
        const uiWin = await uiPending;
        await ctx.sleep(300);
        const uiTitle = assertFallbackChestGui(uiWin, `${BOT1} /jb ui`);
        await closeGui(bots[BOT1]);

        // MOD-HELLO fugubot2: /jb fallback opens Chest GUI while /jb ui sends S2C OPEN_UI
        await closeGui(bots[BOT2]);
        await pauseUntil(BOT2);
        const b2FbPending = waitWindow(bots[BOT2], 12_000);
        bots[BOT2].chat("/jb fallback");
        const b2FbWin = await b2FbPending;
        await ctx.sleep(200);
        assertFallbackChestGui(b2FbWin, `${BOT2} /jb fallback`);
        await closeGui(bots[BOT2]);

        clearBot2S2cEvents();
        await pauseUntil(BOT2);
        bots[BOT2].chat("/jb ui");
        const openUiEnv = await waitBot2Envelope(
          "OPEN_UI",
          (e) => e.tab === "library" && e.isOwner === true,
          8_000
        );

        return `non-MOD /jb fallback ("${fbTitle}") & /jb ui ("${uiTitle}") 54-slot ok; MOD /jb ui OPEN_UI(tab=${openUiEnv.tab}) ok; ${shotGui}`;
      },
      65_000
    );

    // -----------------------------------------------------------------------
    // Step 11: HTTP Media Delivery (/health jukebox=true & 401 Auth) + Logs
    // -----------------------------------------------------------------------
    await ctx.step(
      "http media delivery (/health & 401 query-token guard) + log scan",
      async () => {
        const details = [];
        const probeOrigin = mediaMode === "STANDALONE" ? `http://127.0.0.1:${standalonePort}` : gatewayLocalUrl;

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
          if (!healthJson.ok || healthJson.service !== "MediaGateway" || healthJson.jukebox !== true) {
            throw new Error(`gateway /health unexpected body (require jukebox=true): ${clip(healthBody, 200)}`);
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

        const queryUrl = `${probeOrigin}/v1/jukebox/audio/${audioHash1}?token=fake`;
        const queryRes = await fetch(queryUrl, { signal: AbortSignal.timeout(5_000) });
        const queryBody = await queryRes.text();
        if (queryRes.status !== 401 || !queryBody.includes("QUERY_TOKEN_FORBIDDEN")) {
          throw new Error(
            `expected 401 QUERY_TOKEN_FORBIDDEN from ${queryUrl}, got ${queryRes.status}: ${clip(queryBody, 200)}`
          );
        }
        details.push("queryToken=401(QUERY_TOKEN_FORBIDDEN)");

        const noAuthUrl = `${probeOrigin}/v1/jukebox/audio/${audioHash1}`;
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
