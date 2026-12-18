// Verify-server-only fixture seeder & restorer for real-client-test.ps1 -Scenario jukebox-v2.
// Strictly refuses any production-looking server directory before touching any file.

import { execFileSync } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import zlib from "node:zlib";

const DEFAULT_FFMPEG = "C:\\fugu-work\\tools\\ffmpeg\\bin\\ffmpeg.exe";
const TRACK_DURATION_SEC = 180;
const TRACK_DURATION_MS = TRACK_DURATION_SEC * 1000;

const TRACK1 = {
  trackId: "trk_v2shot01",
  title: "Midnight Groove",
  artist: "FuguSynth",
  sourceKey: "v2shot:fixture:midnight_groove",
  freqL: 440,
  freqR: 554.37,
  bpm: 124.0,
};

const TRACK2 = {
  trackId: "trk_v2shot02",
  title: "Starlight Horizon",
  artist: "FuguWave",
  sourceKey: "v2shot:fixture:starlight_horizon",
  freqL: 523.25,
  freqR: 659.25,
  bpm: 132.0,
};

// B-260 CUT04 dedicated probe track (separate trackId; TRACK1/TRACK2 .viz are unchanged).
// Pre-analysis (2026-12-19, replicating generateVizBinary(TRACK1) frames and the B-260
// hype/calm definitions): TRACK1 overallEnergy01 ranges 0.361..0.771, so hype (2s-window
// average >= 0.62) never holds and calm (overall < 0.35) never holds. A dedicated probe
// .viz is therefore seeded instead of changing the shared TRACK1 .viz (which would force
// regression runs of jukebox-menu / jukebox-hud-customizer / jukebox-sub-import /
// jukebox-discover). Probe .viz layout (frameStepMs=50, bpm=120):
//   [0, 20000)     calm section  (overall ~= 0.162, bass ~= 0.118)
//   [20000, 44000) hype section  (overall ~= 0.863, bass ~= 0.922)
//   [44000, 180000) normal pattern (same generator as generateVizBinary)
// Stable hype (>=2s of past-window average >=0.62) starts at ~22000ms (window fully inside
// the hype section) and ends ~45500ms; its centre is ~33750ms. The calm centre is 10000ms.
// JukeboxV2BotScenario mirrors these constants and also accepts env overrides
// (FUGU_CUT04_TRACK_ID / FUGU_CUT04_CALM_START_MS / FUGU_CUT04_HYPE_START_MS).
const CUT04_TRACK = {
  trackId: "trk_v2cut04",
  title: "Headbang CUT04 Probe",
  artist: "FuguSynth",
  sourceKey: "v2cut04:fixture:headbang_probe",
  freqL: 392,
  freqR: 523.25,
  bpm: 120.0,
};
const CUT04_CALM_SECTION_END_MS = 20_000;
const CUT04_HYPE_SECTION_START_MS = 20_000;
const CUT04_HYPE_SECTION_END_MS = 44_000;
const CUT04_CALM_CENTER_MS = 10_000;
const CUT04_HYPE_CENTER_MS = 33_750;
const CUT04_OBSERVE_MS = 3_000;
// real-client-test.ps1 invokes this seed with identical arguments for the 5 jukebox
// scenarios (jukebox-v2 / -menu / -hud-customizer / -sub-import / -discover) and that
// script is out of B-260 scope, so a scenario CLI flag cannot be added from here.
// As an exclusion lever instead: set FUGU_SEED_EXCLUDE_CUT04=1 in the environment to
// skip the CUT04 probe track (other scenarios then seed exactly TRACK1+TRACK2 as
// before). Default (unset) keeps the probe track so jukebox-v2 CUT04 works unchanged.
const CUT04_SEED_INCLUDED = process.env.FUGU_SEED_EXCLUDE_CUT04 !== "1";

const ALBUM = {
  albumId: "alb_v2shot01",
  name: "Visual QA Mix",
};

function parseArgs(argv) {
  const mode = argv[2];
  const opts = {};
  for (let i = 3; i < argv.length; i += 1) {
    const key = argv[i];
    if (key === "--empty-library") {
      opts["empty-library"] = "true";
    } else if (key.startsWith("--")) {
      const val = argv[i + 1];
      opts[key.slice(2)] = val ?? "";
      i += 1;
    }
  }
  return { mode, opts };
}

function assertVerifyServerHome(rawPath) {
  if (!rawPath || !String(rawPath).trim()) {
    throw new Error("REFUSAL: --server is required");
  }
  const raw = String(rawPath).trim();
  const full = path.resolve(raw);
  const folder = path.basename(full.replace(/[\\/]+$/, ""));
  if (
    raw.includes("コピー") ||
    full.includes("コピー") ||
    /26\.2\s*-\s*/.test(raw) ||
    /26\.2\s*-\s*/.test(full) ||
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder))
  ) {
    throw new Error(`REFUSAL: production-looking server path refused: ${raw}`);
  }
  return full;
}

function assertInsideDir(rootDir, targetPath, label) {
  const rootFull = path.resolve(rootDir);
  const targetFull = path.resolve(targetPath);
  if (targetFull.includes("コピー") || /26\.2\s*-\s*/.test(targetFull)) {
    throw new Error(`REFUSAL: ${label} points to production-looking path: ${targetFull}`);
  }
  const rel = path.relative(rootFull, targetFull);
  if (rel.startsWith("..") || path.isAbsolute(rel)) {
    throw new Error(`REFUSAL: ${label} escapes verify root (${targetFull})`);
  }
  return targetFull;
}

function resolveStandalonePort(slot, serverPort) {
  const s = String(slot || "").trim().toLowerCase();
  if (s === "slot-1") return 8168;
  if (s === "slot-2") return 8268;
  if (s === "slot-3") return 8368;
  const sp = Number(serverPort || 0);
  if (sp === 1123) return 8168;
  if (sp === 1124) return 8268;
  if (sp === 1125) return 8368;
  return 28768;
}

function offlineUuid(name) {
  const hash = crypto.createHash("md5").update(`OfflinePlayer:${name}`, "utf8").digest();
  hash[6] = (hash[6] & 0x0f) | 0x30;
  hash[8] = (hash[8] & 0x3f) | 0x80;
  const hex = hash.toString("hex").toLowerCase();
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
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

/**
 * Generates vibrant asymmetric 512x512 RGB PNG covers so front/back rotation & orientation are unmistakable.
 */
function generateAsymmetricCoverPng512(variant) {
  const width = 512;
  const height = 512;
  const stride = 1 + width * 3;
  const raw = Buffer.alloc(height * stride);
  const cx = 280;
  const cy = 264;

  for (let y = 0; y < height; y += 1) {
    const row = y * stride;
    raw[row] = 0;
    const ny = y / height;
    for (let x = 0; x < width; x += 1) {
      const nx = x / width;
      let r;
      let g;
      let b;
      if (variant === 0) {
        // Royal cobalt -> magenta sunset gradient with left gold bar & asymmetric top-left triangle
        r = Math.round(28 + 165 * ny + 45 * (1 - nx));
        g = Math.round(44 + 62 * (1 - ny) + 32 * nx);
        b = Math.round(188 - 70 * ny + 40 * nx);
        if (x < 46) {
          r = 242;
          g = 186;
          b = 48;
        } else if (x + y < 210) {
          r = 250;
          g = 112;
          b = 64;
        }
      } else {
        // Emerald teal -> deep indigo with left crimson bar & bottom-left wedge
        r = Math.round(18 + 42 * nx + 80 * ny);
        g = Math.round(145 - 65 * ny + 40 * (1 - nx));
        b = Math.round(132 + 78 * nx);
        if (x < 46) {
          r = 224;
          g = 72;
          b = 92;
        } else if (x < 190 && y > 320 + Math.round((x - 46) * 0.9)) {
          r = 246;
          g = 204;
          b = 76;
        }
      }

      // Asymmetric off-center vinyl record + bright accent ring
      const dx = x - cx;
      const dy = y - cy;
      const dist = Math.hypot(dx, dy);
      if (dist >= 134 && dist <= 166) {
        r = variant === 0 ? 250 : 255;
        g = variant === 0 ? 242 : 244;
        b = variant === 0 ? 225 : 210;
      } else if (dist < 48) {
        r = variant === 0 ? 74 : 244;
        g = variant === 0 ? 214 : 158;
        b = variant === 0 ? 255 : 44;
      } else if (dist < 134) {
        const groove = ((Math.floor(dist / 7) % 2) === 0) ? 26 : 38;
        r = groove;
        g = groove;
        b = groove + 6;
      }

      // Distinct top-right corner emblem (keeps L/R asymmetry super obvious)
      if (x >= 384 && x <= 472 && y >= 36 && y <= 124) {
        r = variant === 0 ? 255 : 72;
        g = variant === 0 ? 226 : 236;
        b = variant === 0 ? 96 : 164;
      }

      const px = row + 1 + x * 3;
      raw[px] = Math.max(0, Math.min(255, r));
      raw[px + 1] = Math.max(0, Math.min(255, g));
      raw[px + 2] = Math.max(0, Math.min(255, b));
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

function generateVizBinary(durationMs, bpm, energyOffset) {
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
    const beatPhase = f % 10;
    const onBeat = beatPhase === 0 || beatPhase === 1;
    for (let b = 0; b < bandCount; b += 1) {
      const wave = Math.round(45 * Math.sin(f * 0.28 + b * 0.55));
      const base = onBeat ? (b < 4 ? 228 : 176) : (b < 4 ? 120 : 96);
      buf[cursor] = Math.max(24, Math.min(255, base + wave + energyOffset));
      cursor += 1;
    }
  }
  buf.writeUInt32BE(crc32(buf, 0, bodyLen), bodyLen);
  return buf;
}

/** B-260 CUT04 probe .viz: calm first section, hype second section, then the normal pattern. */
function generateCut04ProbeVizBinary(durationMs, bpm = 120.0) {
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
    const tMs = f * frameStepMs;
    const beatPhase = f % 10;
    const onBeat = beatPhase === 0 || beatPhase === 1;
    for (let b = 0; b < bandCount; b += 1) {
      let value;
      if (tMs < CUT04_CALM_SECTION_END_MS) {
        // calm: overall ~= (4*30 + 12*45) / 16 / 255 ~= 0.162 (< 0.35)
        value = b < 4 ? 30 : 45;
      } else if (tMs >= CUT04_HYPE_SECTION_START_MS && tMs < CUT04_HYPE_SECTION_END_MS) {
        // hype: overall ~= (4*235 + 12*215) / 16 / 255 ~= 0.863 (>= 0.62), bass ~= 0.922
        value = b < 4 ? 235 : 215;
      } else {
        // normal tail: identical pattern to generateVizBinary (TRACK1, offset 0)
        const wave = Math.round(45 * Math.sin(f * 0.28 + b * 0.55));
        const base = onBeat ? (b < 4 ? 228 : 176) : (b < 4 ? 120 : 96);
        value = Math.max(24, Math.min(255, base + wave));
      }
      buf[cursor] = Math.max(0, Math.min(255, value));
      cursor += 1;
    }
  }
  buf.writeUInt32BE(crc32(buf, 0, bodyLen), bodyLen);
  return buf;
}

function generateStereoOggOpus(ffmpegPath, freqL, freqR, tagSuffix) {
  if (!ffmpegPath || !fs.existsSync(ffmpegPath)) {
    throw new Error(`ffmpeg not found at ${ffmpegPath}`);
  }
  const tmpFile = path.join(os.tmpdir(), `fugu-v2seed-${tagSuffix}-${Date.now()}-${process.pid}.ogg`);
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
        `sine=frequency=${freqL}:sample_rate=48000:duration=${TRACK_DURATION_SEC}`,
        "-f",
        "lavfi",
        "-i",
        `sine=frequency=${freqR}:sample_rate=48000:duration=${TRACK_DURATION_SEC}`,
        "-filter_complex",
        "[0:a][1:a]amerge=inputs=2,volume=0.25[a]",
        "-map",
        "[a]",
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
      { timeout: 60_000, windowsHide: true }
    );
    const bytes = fs.readFileSync(tmpFile);
    if (bytes.length <= 64 || bytes.subarray(0, 4).toString("ascii") !== "OggS") {
      throw new Error(`ffmpeg produced invalid Ogg Opus (${bytes.length} bytes)`);
    }
    return bytes;
  } finally {
    try {
      if (fs.existsSync(tmpFile)) fs.unlinkSync(tmpFile);
    } catch {
      // best effort
    }
  }
}

function buildStandaloneConfigYaml(port) {
  return `# Temporary verify config generated by jukebox-v2-seed.mjs
tools:
  yt-dlp: "C:/fugu-work/tools/yt-dlp.exe"
  ffmpeg: "C:/fugu-work/tools/ffmpeg/bin/ffmpeg.exe"
  ffprobe: "C:/fugu-work/tools/ffmpeg/bin/ffprobe.exe"
audio:
  format: "opus"
  bitrate-kbps: 192
  loudnorm: false
media:
  mode: "standalone"
  gateway-base-url: ""
  gateway-local-url: "http://127.0.0.1:8787"
  gateway-shared-secret-file: ""
  gateway-shared-secret: ""
  production: false
  allow-dev-secret: true
  allow-insecure-remote-http: false
  deployment-id: "deploy-s3-paper-26.2-87"
  media-root: "media"
  standalone-bind-host: "127.0.0.1"
  standalone-http-port: ${port}
  standalone-public-url: ""
  token-ttl-seconds: 900
  token-refresh-seconds: 600
playback:
  max-range-meters: 48.0
  mob-headbang-default: true
  mob-headbang-radius: 24.0
  mob-headbang-max-per-session: 32
  mob-headbang-global-tick-cap: 64
  mob-headbang-allow-tamed-pets: true
  mob-headbang-allow-named-villagers: true
  mob-headbang-hype-threshold: 0.62
  mob-headbang-phase-spread-ms: 90
  mob-headbang-groups:
    quad: true
    humanoid: true
    arthropod: true
    small: true
    slime: true
    floating: true
    heavy: true
    default: true
  hologram-enabled: true
`;
}

const STANDARD_EQ_FREQUENCIES = [
  32.0,
  64.0,
  125.0,
  250.0,
  500.0,
  1000.0,
  2000.0,
  4000.0,
  8000.0,
  16000.0,
];
const EQ_SHELF_Q = 0.7071067811865476;
const EQ_PEAKING_Q = 1.4;

function buildFlatEqBands() {
  return STANDARD_EQ_FREQUENCIES.map((freqHz, idx) => ({
    freqHz,
    gainDb: 0.0,
    q: idx === 0 || idx === STANDARD_EQ_FREQUENCIES.length - 1 ? EQ_SHELF_Q : EQ_PEAKING_Q,
    type: idx === 0 ? "LOW_SHELF" : idx === STANDARD_EQ_FREQUENCIES.length - 1 ? "HIGH_SHELF" : "PEAKING",
  }));
}

function buildDefaultSettingsObject() {
  return {
    ownVolume: 0.8,
    othersVolume: 0.65,
    volumeRevision: 1,
    eq: {
      revision: 0,
      activeProfileId: "flat",
      customProfiles: [],
      othersOverrideEnabled: false,
      othersProfile: {
        id: "others_override",
        name: "Others",
        builtIn: false,
        preampDb: 0.0,
        bands: buildFlatEqBands(),
      },
      bypassEmitterEq: false,
    },
    mobHeadbangEnabled: true,
    allowSyncListen: true,
  };
}

function buildDefaultSettingsJson() {
  return JSON.stringify(buildDefaultSettingsObject(), null, 2) + "\n";
}

function buildTrackObject(track, audioHash, coverHash, addedAtEpochSec) {
  return {
    trackId: track.trackId,
    audioHash,
    coverHash,
    title: track.title,
    artist: track.artist,
    durationMs: TRACK_DURATION_MS,
    sourceKey: track.sourceKey,
    format: "opus",
    coverSource: "fixture",
    addedAtEpochSec,
  };
}

function buildAlbumObject(coverHash, nowSec) {
  return {
    albumId: ALBUM.albumId,
    name: ALBUM.name,
    trackIds: [TRACK1.trackId, TRACK2.trackId],
    coverHash,
    createdAtEpochSec: nowSec,
    updatedAtEpochSec: nowSec,
  };
}

function listExistingMediaFiles(mediaDir) {
  const out = [];
  for (const sub of ["audio", "covers", "viz"]) {
    const subDir = path.join(mediaDir, sub);
    if (!fs.existsSync(subDir)) continue;
    for (const name of fs.readdirSync(subDir)) {
      out.push(`${sub}/${name}`);
    }
  }
  return out;
}

function seed(serverHome, statePath, slot, serverPort, emptyLibrary = false) {
  const pluginDir = assertInsideDir(serverHome, path.join(serverHome, "plugins", "FuguJukebox"), "pluginDir");
  const dataDir = assertInsideDir(pluginDir, path.join(pluginDir, "data"), "dataDir");
  const mediaDir = assertInsideDir(pluginDir, path.join(pluginDir, "media"), "mediaDir");

  const standalonePort = resolveStandalonePort(slot, serverPort);
  const backups = [];
  const backedUpSet = new Set();
  const createdFiles = [];
  const existingMediaFiles = listExistingMediaFiles(mediaDir);

  function backupOnce(absPath) {
    const safe = assertInsideDir(pluginDir, absPath, "backup target");
    if (backedUpSet.has(safe)) return;
    backedUpSet.add(safe);
    if (fs.existsSync(safe)) {
      backups.push({
        path: safe,
        existed: true,
        contentBase64: fs.readFileSync(safe).toString("base64"),
      });
    } else {
      backups.push({
        path: safe,
        existed: false,
        contentBase64: null,
      });
    }
  }

  function writeTracked(absPath, bufOrText) {
    const safe = assertInsideDir(pluginDir, absPath, "seed file");
    fs.mkdirSync(path.dirname(safe), { recursive: true });
    if (fs.existsSync(safe)) {
      backupOnce(safe);
    } else {
      createdFiles.push(safe);
    }
    fs.writeFileSync(safe, bufOrText);
    return safe;
  }

  const audio1 = generateStereoOggOpus(DEFAULT_FFMPEG, TRACK1.freqL, TRACK1.freqR, "t1");
  const audio2 = generateStereoOggOpus(DEFAULT_FFMPEG, TRACK2.freqL, TRACK2.freqR, "t2");
  const audio3 = CUT04_SEED_INCLUDED
    ? generateStereoOggOpus(DEFAULT_FFMPEG, CUT04_TRACK.freqL, CUT04_TRACK.freqR, "t3")
    : Buffer.alloc(0);
  const audioHash1 = sha256Hex(audio1);
  const audioHash2 = sha256Hex(audio2);
  const audioHash3 = sha256Hex(audio3);
  const cover1 = generateAsymmetricCoverPng512(0);
  const cover2 = generateAsymmetricCoverPng512(1);
  const coverHash1 = sha256Hex(cover1);
  const coverHash2 = sha256Hex(cover2);
  if (audioHash1 === audioHash2 || audioHash1 === audioHash3 || audioHash2 === audioHash3 || coverHash1 === coverHash2) {
    throw new Error("Seeded fixtures produced identical hashes");
  }
  const viz1 = generateVizBinary(TRACK_DURATION_MS, TRACK1.bpm, 0);
  const viz2 = generateVizBinary(TRACK_DURATION_MS, TRACK2.bpm, 6);
  const viz3 = CUT04_SEED_INCLUDED ? generateCut04ProbeVizBinary(TRACK_DURATION_MS, CUT04_TRACK.bpm) : null;

  writeTracked(path.join(mediaDir, "audio", `${audioHash1}.ogg`), audio1);
  writeTracked(path.join(mediaDir, "covers", `${coverHash1}.png`), cover1);
  writeTracked(path.join(mediaDir, "viz", `${audioHash1}.viz`), viz1);

  writeTracked(path.join(mediaDir, "audio", `${audioHash2}.ogg`), audio2);
  writeTracked(path.join(mediaDir, "covers", `${coverHash2}.png`), cover2);
  writeTracked(path.join(mediaDir, "viz", `${audioHash2}.viz`), viz2);

  // B-260 CUT04 probe track: audio + probe .viz only (cover reuses coverHash1; not added to the album).
  if (CUT04_SEED_INCLUDED) {
    writeTracked(path.join(mediaDir, "audio", `${audioHash3}.ogg`), audio3);
    writeTracked(path.join(mediaDir, "viz", `${audioHash3}.viz`), viz3);
  }

  // Backup and write temporary STANDALONE config.yml
  const configPath = path.join(pluginDir, "config.yml");
  backupOnce(configPath);
  fs.mkdirSync(pluginDir, { recursive: true });
  fs.writeFileSync(configPath, buildStandaloneConfigYaml(standalonePort), "utf8");

  // Backup and reset jukebox-registry.ndjson so no stale instance conflicts
  const registryPath = path.join(dataDir, "jukebox-registry.ndjson");
  backupOnce(registryPath);
  fs.mkdirSync(dataDir, { recursive: true });
  fs.writeFileSync(registryPath, "", "utf8");

  // Upsert media-index.ndjson
  const nowSec = Math.floor(Date.now() / 1000);
  const mediaIndexPath = path.join(dataDir, "media-index.ndjson");
  backupOnce(mediaIndexPath);
  const existingMediaRows = fs.existsSync(mediaIndexPath)
    ? fs.readFileSync(mediaIndexPath, "utf8").split(/\r?\n/).map((l) => l.trim()).filter(Boolean)
    : [];
  const keptMedia = existingMediaRows.filter((line) => {
    try {
      const parsed = JSON.parse(line);
      return parsed.audioHash !== audioHash1 && parsed.audioHash !== audioHash2 && parsed.audioHash !== audioHash3;
    } catch {
      return true;
    }
  });
  keptMedia.push(JSON.stringify({
    audioHash: audioHash1,
    format: "opus",
    sizeBytes: audio1.length,
    durationMs: TRACK_DURATION_MS,
    defaultCoverHash: coverHash1,
    firstAddedEpochSec: nowSec,
  }));
  keptMedia.push(JSON.stringify({
    audioHash: audioHash2,
    format: "opus",
    sizeBytes: audio2.length,
    durationMs: TRACK_DURATION_MS,
    defaultCoverHash: coverHash2,
    firstAddedEpochSec: nowSec,
  }));
  if (CUT04_SEED_INCLUDED) {
    keptMedia.push(JSON.stringify({
      audioHash: audioHash3,
      format: "opus",
      sizeBytes: audio3.length,
      durationMs: TRACK_DURATION_MS,
      defaultCoverHash: coverHash1,
      firstAddedEpochSec: nowSec,
    }));
  }
  fs.writeFileSync(mediaIndexPath, `${keptMedia.join("\n")}\n`, "utf8");

  const tracksNdjson = emptyLibrary
    ? ""
    : [
        JSON.stringify(buildTrackObject(TRACK1, audioHash1, coverHash1, nowSec)),
        JSON.stringify(buildTrackObject(TRACK2, audioHash2, coverHash2, nowSec)),
        // B-260 CUT04 probe track (library only; the shared album still contains TRACK1+TRACK2).
        // Skipped entirely when FUGU_SEED_EXCLUDE_CUT04=1 (see CUT04_SEED_INCLUDED above).
        ...(CUT04_SEED_INCLUDED
          ? [JSON.stringify(buildTrackObject(CUT04_TRACK, audioHash3, coverHash1, nowSec))]
          : []),
      ].join("\n") + "\n";

  const albumsNdjson = emptyLibrary ? "" : JSON.stringify(buildAlbumObject(coverHash1, nowSec)) + "\n";

  const settingsJson = buildDefaultSettingsJson();
  for (const botName of ["fugubot1", "fugubot2"]) {
    const uuid = offlineUuid(botName);
    const playerDir = assertInsideDir(dataDir, path.join(dataDir, "players", uuid), `playerDir(${botName})`);
    fs.mkdirSync(playerDir, { recursive: true });
    for (const [fileName, content] of [
      ["tracks.ndjson", tracksNdjson],
      ["albums.ndjson", albumsNdjson],
      ["settings.json", settingsJson],
    ]) {
      const target = path.join(playerDir, fileName);
      backupOnce(target);
      fs.writeFileSync(target, content, "utf8");
    }
  }

  const stateDoc = {
    version: 2,
    serverHome,
    standalonePort,
    emptyLibrary,
    audioHash1,
    audioHash2,
    audioHash3: CUT04_SEED_INCLUDED ? audioHash3 : null,
    coverHash1,
    coverHash2,
    cut04Included: CUT04_SEED_INCLUDED,
    cut04TrackId: CUT04_TRACK.trackId,
    cut04CalmCenterMs: CUT04_CALM_CENTER_MS,
    cut04HypeCenterMs: CUT04_HYPE_CENTER_MS,
    cut04ObserveMs: CUT04_OBSERVE_MS,
    existingMediaFiles,
    backups,
    createdFiles,
  };
  fs.mkdirSync(path.dirname(path.resolve(statePath)), { recursive: true });
  fs.writeFileSync(path.resolve(statePath), JSON.stringify(stateDoc, null, 2), "utf8");
  console.log(
    `JUKEBOX_SEED ok port=${standalonePort} t1=${TRACK1.trackId}(${audio1.length}B) t2=${TRACK2.trackId}(${audio2.length}B) ` +
      (CUT04_SEED_INCLUDED
        ? `t3=${CUT04_TRACK.trackId}(${audio3.length}B)`
        : "t3=excluded(FUGU_SEED_EXCLUDE_CUT04=1)")
  );
}

function cleanup(serverHome, statePath) {
  if (!statePath || !fs.existsSync(statePath)) {
    console.log("JUKEBOX_CLEANUP skip (no state file)");
    return;
  }
  const raw = fs.readFileSync(statePath, "utf8");
  const doc = JSON.parse(raw);
  const pluginDir = assertInsideDir(serverHome, path.join(serverHome, "plugins", "FuguJukebox"), "pluginDir");
  if (doc.serverHome && path.resolve(doc.serverHome) !== path.resolve(serverHome)) {
    throw new Error(`REFUSAL: seed state serverHome mismatch (${doc.serverHome} vs ${serverHome})`);
  }
  let removedNewMedia = 0;
  if (Array.isArray(doc.existingMediaFiles)) {
    const mediaDir = assertInsideDir(pluginDir, path.join(pluginDir, "media"), "mediaDir");
    const beforeSet = new Set(doc.existingMediaFiles);
    for (const rel of listExistingMediaFiles(mediaDir)) {
      if (beforeSet.has(rel)) continue;
      const safe = assertInsideDir(mediaDir, path.join(mediaDir, rel), "cleanup ingested media");
      try {
        if (fs.existsSync(safe)) {
          fs.unlinkSync(safe);
          removedNewMedia += 1;
        }
      } catch {
        // best effort
      }
    }
  }
  for (const created of doc.createdFiles || []) {
    const safe = assertInsideDir(pluginDir, created, "cleanup created file");
    try {
      if (fs.existsSync(safe)) fs.unlinkSync(safe);
    } catch {
      // best effort
    }
  }
  for (const item of doc.backups || []) {
    const safe = assertInsideDir(pluginDir, item.path, "cleanup restore file");
    if (item.existed) {
      fs.mkdirSync(path.dirname(safe), { recursive: true });
      fs.writeFileSync(safe, Buffer.from(item.contentBase64 || "", "base64"));
    } else if (fs.existsSync(safe)) {
      fs.unlinkSync(safe);
    }
  }
  try {
    fs.unlinkSync(statePath);
  } catch {
    // best effort
  }
  console.log(`JUKEBOX_CLEANUP ok restored=${(doc.backups || []).length} removed=${(doc.createdFiles || []).length}`);
}

const { mode, opts } = parseArgs(process.argv);
if (mode === "print-json") {
  // Intentionally still TRACK1+TRACK2 only: JukeboxSyncListenClientTest asserts this
  // strict-protocol fixture has exactly 2 tracks. The B-260 CUT04 probe track is seeded
  // only by the "seed" mode above (tracks.ndjson / media-index), never here.
  const nowSec = Math.floor(Date.now() / 1000);
  const coverHash1 = "a".repeat(64);
  const coverHash2 = "b".repeat(64);
  const audioHash1 = "1".repeat(64);
  const audioHash2 = "2".repeat(64);
  console.log(
    JSON.stringify(
      {
        settings: buildDefaultSettingsObject(),
        album: buildAlbumObject(coverHash1, nowSec),
        tracks: [
          buildTrackObject(TRACK1, audioHash1, coverHash1, nowSec),
          buildTrackObject(TRACK2, audioHash2, coverHash2, nowSec),
        ],
      },
      null,
      2
    )
  );
} else {
  const serverHome = assertVerifyServerHome(opts.server || process.env.FUGU_SERVER);
  if (mode === "seed") {
    if (!opts.state) throw new Error("--state is required for seed");
    seed(serverHome, opts.state, opts.slot || "", opts["server-port"] || "", opts["empty-library"] === "true");
  } else if (mode === "cleanup") {
    cleanup(serverHome, opts.state || "");
  } else {
    throw new Error(`Unknown mode: ${mode} (expected seed|cleanup|print-json)`);
  }
}
