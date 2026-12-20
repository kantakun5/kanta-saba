// B-317 Lane C test: beta-only one-click client installer (FuguBetaInstaller.zip).
// Safety contract: every writable path lives under
//   %LOCALAPPDATA%\Temp\opencode\test-b317-<unique>\
// and is removed in a finally block. This test only uses synthetic .minecraft
// fixtures plus FUGU_BETA_INSTALLER_TEST_MODE=1 seams. It never writes to a real
// .minecraft, the real Desktop\26.2 beta folder, production, slot-1, or
// distribution/client-installer (the last is hash-snapshotted read-only).
// Only node:assert / node:child_process / node:crypto / node:fs / node:os /
// node:path are imported. Synthetic JARs are made with a pure-JS stored-ZIP
// writer (fabric.mod.json inside), so the test matches the plan section 3
// contract even before a full build exists. Environment variable
// B317_SKIP_BUILD_E2E=1 skips only the real-build E2E section (case 9).
// Sole exception: the Patrol C junction tests (case 8) place a sentinel file
// in a %LOCALAPPDATA%\Temp\b317-ext-sentinel-* folder outside Temp\opencode
// and always remove it in a finally block (junctions are unlinked first), so
// no external folder can be deleted through a junction by the build script.
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const PS_EXE = 'powershell.exe';
const PS_TIMEOUT_MS = 180000;
const BUILD_TIMEOUT_MS = 900000;
const REQUIRED_TEMPLATES = [
  'Install-Beta.bat',
  'Clean-BetaMods.bat',
  'Install-FuguBetaClient.ps1',
  'FuguBetaInstallerCore.ps1',
  'messages.ja.json',
  'beta-installer-manifest.json',
  'はじめにお読みください.txt',
  'README-ja.txt',
  'LICENSES.txt'
];
const STATIC_TEMPLATES = REQUIRED_TEMPLATES.filter((n) => n !== 'beta-installer-manifest.json');
const MODS12 = [
  { modId: 'fugu-companion', id: 'fugu-companion', filename: 'FuguCompanion-0.1.6-S9.jar', version: '0.1.6-S9', source: 'fugu-built' },
  { modId: 'fabric_api', id: 'fabric-api', filename: 'fabric-api-0.156.0+26.2.jar', version: '0.156.0+26.2', source: 'fabricmc-maven' },
  { modId: 'sodium', id: 'sodium', filename: 'sodium-fabric-0.9.4+mc26.2.jar', version: '0.9.4+mc26.2', source: 'modrinth' },
  { modId: 'yet_another_config_lib_v3', id: 'yet_another_config_lib_v3', filename: 'yet_another_config_lib_v3-3.9.12+26.2-fabric.jar', version: '3.9.12+26.2-fabric', source: 'modrinth' },
  { modId: 'fabric-language-kotlin', id: 'fabric-language-kotlin', filename: 'fabric-language-kotlin-1.14.4+kotlin.2.5.0.jar', version: '1.14.4+kotlin.2.5.0', source: 'modrinth' },
  { modId: 'swinginglanterns', id: 'swinginglanterns', filename: 'swinginglanterns-fabric-26.2-2.1.3.jar', version: '26.2-2.1.3', source: 'modrinth' },
  { modId: 'bbm', id: 'better-boat-movement', filename: 'better-boat-movement-3.2.0-26.1+fabric.jar', version: '3.2.0-26.1+fabric', source: 'modrinth' },
  { modId: 'legacyfreecam', id: 'legacyfreecam', filename: 'legacyfreecam-fabric-2.0.0+mc26.2.jar', version: '2.0.0', source: 'modrinth' },
  { modId: 'not_enough_glints', id: 'not-enough-glints', filename: 'NotEnoughGlints-1.5.5-mc26.2-Fabric.jar', version: '1.5.5', source: 'modrinth' },
  { modId: 'voxy', id: 'voxy', filename: 'voxy-0.2.19-beta.jar', version: '0.2.19-beta', source: 'modrinth' },
  { modId: 'lss', id: 'voxy-server-side-fabric', filename: 'voxy-server-side-fabric-0.24.0.jar', version: '0.24.0', source: 'modrinth' },
  { modId: 'fugu-voxy-sodium094-compat', id: 'fugu-voxy-sodium094-compat', filename: 'fugu-voxy-sodium094-compat-1.0.0.jar', version: '1.0.0', source: 'fugu-built-compat-shim' }
];
const BETA_SERVERS = [
  { name: 'Fugu Beta', ip: 'mc.knt5.com', acceptTextures: 1 },
  { name: 'Fugu Beta LAN', ip: '192.168.11.10', acceptTextures: 1 }
];
const FABRIC_VERSION_ID = 'fabric-loader-0.19.3-26.2';

function resolveRepoRoot() {
  const scriptPath = process.argv[1] ? path.resolve(process.argv[1]) : '';
  const candidates = [];
  if (scriptPath) candidates.push(path.resolve(path.dirname(scriptPath), '..', '..'));
  candidates.push(path.resolve(process.cwd()));
  for (const c of candidates) {
    if (fs.existsSync(path.join(c, 'distribution', 'scripts')) && fs.existsSync(path.join(c, 'settings.gradle.kts'))) {
      return c;
    }
  }
  return candidates[0] || process.cwd();
}
const REPO_ROOT = resolveRepoRoot();
const BETA_DIR = path.join(REPO_ROOT, 'distribution', 'beta-client-installer');
const CORE_PS = path.join(BETA_DIR, 'FuguBetaInstallerCore.ps1');
const INSTALLER_PS = path.join(BETA_DIR, 'Install-FuguBetaClient.ps1');
const BUILD_PS = path.join(REPO_ROOT, 'distribution', 'scripts', 'build-beta-client-installer.ps1');
const CLIENT_INSTALLER_DIR = path.join(REPO_ROOT, 'distribution', 'client-installer');
const TEMP_BASE = process.env.LOCALAPPDATA
  ? path.join(process.env.LOCALAPPDATA, 'Temp', 'opencode')
  : path.join(os.tmpdir(), 'opencode');
const SKIP_BUILD_E2E = process.env.B317_SKIP_BUILD_E2E === '1';

let testRoot = '';
let logCounter = 0;
let packCtx = null;
let packError = null;
let probeCtx = null;
let probeError = null;
let fixture3 = null;
let fixture7 = null;
let buildCtx = null;
let clientInstallerBefore = null;
const updateState = {};

function normKey(p) {
  return path.resolve(p).replace(/\\/g, '/').toLowerCase().replace(/\/+$/, '');
}
function isStrictlyUnder(child, base) {
  const c = normKey(child);
  const b = normKey(base);
  return c.length > b.length && c.startsWith(b + '/');
}
function sha256Buf(buf) {
  return crypto.createHash('sha256').update(buf).digest('hex').toLowerCase();
}
function sha512Buf(buf) {
  return crypto.createHash('sha512').update(buf).digest('hex').toLowerCase();
}
function sha256File(p) {
  return sha256Buf(fs.readFileSync(p));
}
function writeFileBytes(p, content) {
  fs.mkdirSync(path.dirname(p), { recursive: true });
  fs.writeFileSync(p, content);
}
function writeText(p, text) {
  writeFileBytes(p, Buffer.from(String(text), 'utf8'));
}
function readJson(p) {
  return JSON.parse(fs.readFileSync(p, 'utf8'));
}
function combined(res) {
  return `${res.stdout ?? ''}\n${res.stderr ?? ''}`;
}
function shortText(s, max = 1200) {
  const t = String(s ?? '');
  return t.length > max ? `${t.slice(0, max)}...[truncated ${t.length - max} chars]` : t;
}
function walkFiles(root, maxDepth = Infinity) {
  const out = [];
  function rec(dir, depth) {
    let entries;
    try {
      entries = fs.readdirSync(dir, { withFileTypes: true });
    } catch {
      return;
    }
    entries.sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0));
    for (const e of entries) {
      const full = path.join(dir, e.name);
      if (e.isDirectory()) {
        if (depth < maxDepth) rec(full, depth + 1);
      } else if (e.isFile() || e.isSymbolicLink()) {
        out.push(full);
      }
    }
  }
  if (root && fs.existsSync(root)) rec(root, 0);
  return out;
}
function relSlash(root, full) {
  return path.relative(root, full).replace(/\\/g, '/');
}
function snapshotTree(root) {
  return walkFiles(root).map((full) => ({
    rel: relSlash(root, full),
    sha256: sha256File(full)
  }));
}
function snapshotTopLevel(dir) {
  // Patrol D: for large real folders (production / slot-1 / real beta) the
  // refusal tests snapshot only the top level: entry names, kinds, sizes,
  // mtimes and hashes of top-level files. Any create/delete/modify inside
  // the folder by a refused build changes this snapshot.
  if (!dir || !fs.existsSync(dir)) return { exists: false, dirMtimeMs: null, entries: [] };
  let dirMtimeMs = null;
  try {
    dirMtimeMs = Math.round(fs.statSync(dir).mtimeMs);
  } catch { /* recorded below via readdir failure */ }
  let names;
  try {
    names = fs.readdirSync(dir).sort();
  } catch (err) {
    return { exists: true, dirMtimeMs, error: String(err && err.message ? err.message : err), entries: [] };
  }
  const entries = names.map((name) => {
    const full = path.join(dir, name);
    let st;
    try {
      st = fs.statSync(full);
    } catch {
      return { name, missing: true };
    }
    const entry = {
      name,
      isDirectory: st.isDirectory(),
      size: st.isFile() ? st.size : null,
      mtimeMs: Math.round(st.mtimeMs)
    };
    if (st.isFile() && st.size <= 64 * 1024 * 1024) {
      try {
        entry.sha256 = sha256File(full);
      } catch { /* hash recorded as absent */ }
    }
    return entry;
  });
  return { exists: true, dirMtimeMs, entries };
}
function findFiles(root, predicate) {
  return walkFiles(root).filter((full) => predicate(relSlash(root, full), full));
}
function findFileByContentHash(root, hash, excludeAbs) {
  const excluded = excludeAbs ? normKey(excludeAbs) : '';
  return findFiles(root, (rel, full) => normKey(full) !== excluded && sha256File(full) === hash);
}
function copyFile(src, dest) {
  fs.mkdirSync(path.dirname(dest), { recursive: true });
  fs.copyFileSync(src, dest);
}
function copyDirRecursive(src, dest) {
  for (const full of walkFiles(src)) {
    copyFile(full, path.join(dest, relSlash(src, full)));
  }
}
function asArray(v) {
  if (v === null || v === undefined) return [];
  return Array.isArray(v) ? v : [v];
}

// ---- CRC32 + stored-ZIP writer for synthetic JARs ----
const CRC_TABLE = (() => {
  const table = [];
  for (let n = 0; n < 256; n += 1) {
    let c = n;
    for (let k = 0; k < 8; k += 1) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    table[n] = c >>> 0;
  }
  return table;
})();
function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i += 1) {
    c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  }
  return (c ^ 0xffffffff) >>> 0;
}
function createStoredZip(entries) {
  const localChunks = [];
  const centralChunks = [];
  let offset = 0;
  for (const entry of entries) {
    const nameBuf = Buffer.from(entry.name, 'utf8');
    const data = Buffer.isBuffer(entry.data) ? entry.data : Buffer.from(String(entry.data), 'utf8');
    const crc = crc32(data);
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt16LE(0x0800, 6);
    local.writeUInt16LE(0, 8);
    local.writeUInt16LE(0, 10);
    local.writeUInt16LE(0x21, 12);
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(nameBuf.length, 26);
    local.writeUInt16LE(0, 28);
    localChunks.push(local, nameBuf, data);
    const central = Buffer.alloc(46);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt16LE(0x0800, 8);
    central.writeUInt16LE(0, 10);
    central.writeUInt16LE(0, 12);
    central.writeUInt16LE(0x21, 14);
    central.writeUInt32LE(crc, 16);
    central.writeUInt32LE(data.length, 20);
    central.writeUInt32LE(data.length, 24);
    central.writeUInt16LE(nameBuf.length, 28);
    central.writeUInt32LE(offset, 42);
    centralChunks.push(central, nameBuf);
    offset += local.length + nameBuf.length + data.length;
  }
  const centralSize = centralChunks.reduce((s, b) => s + b.length, 0);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(entries.length, 8);
  eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(centralSize, 12);
  eocd.writeUInt32LE(offset, 16);
  return Buffer.concat([...localChunks, ...centralChunks, eocd]);
}
function syntheticJarBuffer(modId, version, marker = 'synthetic') {
  const fabricJson = `${JSON.stringify({ schemaVersion: 1, id: modId, version, name: modId, depends: {} }, null, 2)}\n`;
  return createStoredZip([
    { name: 'fabric.mod.json', data: Buffer.from(fabricJson, 'utf8') },
    { name: 'data.txt', data: Buffer.from(`${modId}@${version}:${marker}\n`, 'utf8') }
  ]);
}
function jarWithoutFabricBuffer() {
  return createStoredZip([{ name: 'readme.txt', data: Buffer.from('no fabric.mod.json here\n', 'utf8') }]);
}
function writeSyntheticJar(p, modId, version, marker) {
  writeFileBytes(p, syntheticJarBuffer(modId, version, marker));
}

// ---- Minimal NBT writer/reader for servers.dat ----
function nbtName(s) {
  const b = Buffer.from(String(s), 'utf8');
  const h = Buffer.alloc(2);
  h.writeUInt16BE(b.length, 0);
  return Buffer.concat([h, b]);
}
function beInt32(v) {
  const b = Buffer.alloc(4);
  b.writeInt32BE(v, 0);
  return b;
}
function writeServersDatBuffer(servers) {
  const parts = [Buffer.from([10]), nbtName(''), Buffer.from([9]), nbtName('servers'), Buffer.from([10]), beInt32(servers.length)];
  for (const sv of servers) {
    parts.push(Buffer.from([8]), nbtName('name'), nbtName(sv.name));
    parts.push(Buffer.from([8]), nbtName('ip'), nbtName(sv.ip));
    parts.push(Buffer.from([1]), nbtName('acceptTextures'), Buffer.from([Number(sv.acceptTextures ?? 1) & 0xff]));
    parts.push(Buffer.from([0]));
  }
  parts.push(Buffer.from([0]));
  return Buffer.concat(parts);
}
class NbtReader {
  constructor(buf) {
    this.buf = buf;
    this.pos = 0;
  }
  u8() {
    const v = this.buf.readUInt8(this.pos);
    this.pos += 1;
    return v;
  }
  i8() {
    const v = this.buf.readInt8(this.pos);
    this.pos += 1;
    return v;
  }
  i16() {
    const v = this.buf.readInt16BE(this.pos);
    this.pos += 2;
    return v;
  }
  i32() {
    const v = this.buf.readInt32BE(this.pos);
    this.pos += 4;
    return v;
  }
  i64() {
    const v = Number(this.buf.readBigInt64BE(this.pos));
    this.pos += 8;
    return v;
  }
  f32() {
    const v = this.buf.readFloatBE(this.pos);
    this.pos += 4;
    return v;
  }
  f64() {
    const v = this.buf.readDoubleBE(this.pos);
    this.pos += 8;
    return v;
  }
  utf() {
    const len = this.buf.readUInt16BE(this.pos);
    this.pos += 2;
    const s = this.buf.toString('utf8', this.pos, this.pos + len);
    this.pos += len;
    return s;
  }
  bytes(n) {
    const b = this.buf.subarray(this.pos, this.pos + n);
    this.pos += n;
    return Buffer.from(b);
  }
}
function readNbtPayload(r, tagId) {
  switch (tagId) {
    case 1: return r.i8();
    case 2: return r.i16();
    case 3: return r.i32();
    case 4: return r.i64();
    case 5: return r.f32();
    case 6: return r.f64();
    case 7: return r.bytes(r.i32());
    case 8: return r.utf();
    case 9: {
      const elem = r.u8();
      const len = r.i32();
      const out = [];
      for (let i = 0; i < len; i += 1) out.push(readNbtPayload(r, elem));
      return out;
    }
    case 10: {
      const obj = {};
      for (;;) {
        const id = r.u8();
        if (id === 0) break;
        const name = r.utf();
        obj[name] = readNbtPayload(r, id);
      }
      return obj;
    }
    case 11: {
      const len = r.i32();
      const out = [];
      for (let i = 0; i < len; i += 1) out.push(r.i32());
      return out;
    }
    case 12: {
      const len = r.i32();
      const out = [];
      for (let i = 0; i < len; i += 1) out.push(r.i64());
      return out;
    }
    default: throw new Error(`unsupported NBT tag ${tagId} at ${r.pos}`);
  }
}
function parseServersDat(filePath) {
  const buf = fs.readFileSync(filePath);
  const r = new NbtReader(buf);
  const rootId = r.u8();
  assert.equal(rootId, 10, `servers.dat root tag must be compound, got ${rootId}`);
  r.utf();
  const root = readNbtPayload(r, 10);
  const list = Array.isArray(root.servers) ? root.servers : [];
  return list.map((s) => ({
    name: s && s.name !== undefined ? String(s.name) : '',
    ip: s && s.ip !== undefined ? String(s.ip) : '',
    acceptTextures: s && s.acceptTextures !== undefined ? Number(s.acceptTextures) : undefined
  }));
}
function parseServersDatRawEntries(filePath) {
  // Generic NBT parse keeping every tag (used for the empty IntArray /
  // LongArray round-trip regression: tag 11/12 payloads stay JS arrays).
  const buf = fs.readFileSync(filePath);
  const r = new NbtReader(buf);
  const rootId = r.u8();
  assert.equal(rootId, 10, `servers.dat root tag must be compound, got ${rootId}`);
  r.utf();
  const root = readNbtPayload(r, 10);
  return Array.isArray(root.servers) ? root.servers : [];
}
function writeServersDatWithEmptyArrays(servers) {
  // Same layout as writeServersDatBuffer, plus per-entry custom tags
  // 11 "customInts" (IntArray, length 0) and 12 "customLongs" (LongArray,
  // length 0) written after acceptTextures, in that order.
  const parts = [Buffer.from([10]), nbtName(''), Buffer.from([9]), nbtName('servers'), Buffer.from([10]), beInt32(servers.length)];
  for (const sv of servers) {
    parts.push(Buffer.from([8]), nbtName('name'), nbtName(sv.name));
    parts.push(Buffer.from([8]), nbtName('ip'), nbtName(sv.ip));
    parts.push(Buffer.from([1]), nbtName('acceptTextures'), Buffer.from([Number(sv.acceptTextures ?? 1) & 0xff]));
    parts.push(Buffer.from([11]), nbtName('customInts'), beInt32((sv.customInts || []).length));
    for (const v of sv.customInts || []) parts.push(beInt32(v));
    parts.push(Buffer.from([12]), nbtName('customLongs'), beInt32((sv.customLongs || []).length));
    for (const v of sv.customLongs || []) {
      const b = Buffer.alloc(8);
      b.writeBigInt64BE(BigInt(v), 0);
      parts.push(b);
    }
    parts.push(Buffer.from([0]));
  }
  parts.push(Buffer.from([0]));
  return Buffer.concat(parts);
}

// ---- Test harness ----
const results = [];
function test(name, fn) {
  try {
    fn();
    results.push({ name, pass: true, skipped: false });
    console.log(`PASS ${name}`);
  } catch (err) {
    results.push({ name, pass: false, skipped: false });
    console.log(`FAIL ${name}: ${shortText(err && err.message ? err.message : err, 900)}`);
  }
}
function testOrSkip(name, fn) {
  if (SKIP_BUILD_E2E) {
    results.push({ name, pass: true, skipped: true });
    console.log(`SKIP ${name} (B317_SKIP_BUILD_E2E=1)`);
    return;
  }
  test(name, fn);
}
function cleanEnv(extra = {}) {
  const env = { ...process.env };
  for (const k of [
    'FUGU_BETA_INSTALLER_TEST_MODE',
    'FUGU_BETA_INSTALLER_TEST_PROCESSES',
    'FUGU_BETA_INSTALLER_TEST_FAIL_COPY',
    'FUGU_BETA_INSTALLER_TEST_LOG_DIR'
  ]) {
    delete env[k];
  }
  Object.assign(env, extra);
  return env;
}
function runPsFile(scriptPath, args = [], opts = {}) {
  return spawnSync(PS_EXE, ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', scriptPath, ...args], {
    encoding: 'utf8',
    timeout: opts.timeoutMs ?? PS_TIMEOUT_MS,
    input: opts.input ?? '',
    env: cleanEnv(opts.envExtra ?? {}),
    maxBuffer: 16 * 1024 * 1024
  });
}
function runPsParser(filePath) {
  const env = cleanEnv({ FUGU_PARSE_FILE: filePath });
  const command = '$e=$null;$t=$null;[void][System.Management.Automation.Language.Parser]::ParseFile($env:FUGU_PARSE_FILE,[ref]$t,[ref]$e); if($e -and $e.Count -gt 0){ $e | ForEach-Object { Write-Host $_.Message }; exit 1 }';
  return spawnSync(PS_EXE, ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', command], {
    encoding: 'utf8',
    timeout: PS_TIMEOUT_MS,
    env,
    maxBuffer: 8 * 1024 * 1024
  });
}
function nextLogDir() {
  logCounter += 1;
  return path.join(testRoot, 'logs', `run-${logCounter}-${crypto.randomBytes(3).toString('hex')}`);
}
function runInstaller(packDir, mcDir, args = [], opts = {}) {
  const script = path.join(packDir, 'Install-FuguBetaClient.ps1');
  assert.ok(fs.existsSync(script), `installer script missing in pack: ${script}`);
  const envExtra = {
    FUGU_BETA_INSTALLER_TEST_MODE: '1',
    FUGU_BETA_INSTALLER_TEST_LOG_DIR: opts.logDir ?? nextLogDir()
  };
  if (opts.processes !== null) {
    envExtra.FUGU_BETA_INSTALLER_TEST_PROCESSES = opts.processes ?? 'javaw,Minecraft';
  }
  if (opts.failCopy) {
    envExtra.FUGU_BETA_INSTALLER_TEST_FAIL_COPY = opts.failCopy;
  }
  Object.assign(envExtra, opts.envExtra ?? {});
  const argv = [
    '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', script,
    '-MinecraftDir', mcDir, '-SkipLauncherOpen', '-SkipDesktopShortcut', ...args
  ];
  return spawnSync(PS_EXE, argv, {
    encoding: 'utf8',
    timeout: opts.timeoutMs ?? PS_TIMEOUT_MS,
    input: opts.input ?? 'y\n',
    env: cleanEnv(envExtra),
    maxBuffer: 16 * 1024 * 1024
  });
}
function assertRunOk(res, label) {
  assert.equal(res.status, 0, `${label} exit=${res.status} signal=${res.signal ?? ''}\n${shortText(combined(res), 2400)}`);
}
function assertRunFail(res, label) {
  assert.notEqual(res.status, 0, `${label} unexpectedly succeeded\n${shortText(combined(res), 1600)}`);
}

// ---- Synthetic pack / fixture builders ----
function realConfigBytes(filename, fallbackText) {
  const p = path.join(REPO_ROOT, 'distribution', 'configs', 'b243d-beta-client', filename);
  if (fs.existsSync(p)) return fs.readFileSync(p);
  return Buffer.from(fallbackText, 'utf8');
}
function createSyntheticPack(label) {
  const packDir = path.join(testRoot, 'pack', label);
  fs.mkdirSync(packDir, { recursive: true });
  for (const name of STATIC_TEMPLATES) {
    const src = path.join(BETA_DIR, name);
    assert.ok(fs.existsSync(src), `repo template missing (Lane A/C file): ${src}`);
    copyFile(src, path.join(packDir, name));
  }
  const modsDir = path.join(packDir, 'payload', 'mods');
  const modsByFilename = new Map();
  const manifestMods = [];
  for (const m of MODS12) {
    const buf = syntheticJarBuffer(m.modId, m.version, `payload-${m.modId}`);
    const dest = path.join(modsDir, m.filename);
    writeFileBytes(dest, buf);
    const entry = {
      id: m.id,
      modId: m.modId,
      filename: m.filename,
      payloadRelPath: `payload/mods/${m.filename}`,
      version: m.version,
      sha256: sha256Buf(buf),
      sha512: sha512Buf(buf),
      size: buf.length,
      source: m.source
    };
    manifestMods.push(entry);
    modsByFilename.set(m.filename, entry);
  }
  const installerBuf = syntheticJarBuffer('fabric-installer', '1.1.2', 'fabric-installer-payload');
  writeFileBytes(path.join(packDir, 'payload', 'fabric-installer-1.1.2.jar'), installerBuf);
  const depsBytes = realConfigBytes('fabric_loader_dependencies.json', '{"version":1,"overrides":{}}\n');
  const voxyBytes = realConfigBytes('voxy-config.json', '{"enabled":true,"enable_rendering":true,"ingest_enabled":true,"section_render_distance":12.0}\n');
  writeFileBytes(path.join(packDir, 'payload', 'config', 'fabric_loader_dependencies.json'), depsBytes);
  writeFileBytes(path.join(packDir, 'payload', 'config', 'voxy-config.json'), voxyBytes);
  const templateFiles = STATIC_TEMPLATES.map((name) => {
    const p = path.join(packDir, name);
    const buf = fs.readFileSync(p);
    return { path: name, sha256: sha256Buf(buf), size: buf.length };
  });
  const manifest = {
    schemaVersion: 1,
    batch: 'B-317',
    packChannel: 'beta',
    packName: 'Fugu Beta',
    packVersion: '0.1.0-beta.20261221',
    builtAt: '2026-12-21T00:00:00Z',
    sourceCommit: '0'.repeat(40),
    profileName: 'Fugu Beta',
    profileId: 'fugu-beta',
    instanceFolder: 'fugu-beta-client',
    minecraft: '26.2',
    fabricLoader: '0.19.3',
    fabricVersionId: FABRIC_VERSION_ID,
    javaMinimum: 25,
    memoryGb: 6,
    includeVoxy: true,
    fabricInstaller: {
      version: '1.1.2',
      filename: 'fabric-installer-1.1.2.jar',
      payloadRelPath: 'payload/fabric-installer-1.1.2.jar',
      sha256: sha256Buf(installerBuf),
      size: installerBuf.length
    },
    mods: manifestMods,
    configs: [
      {
        filename: 'fabric_loader_dependencies.json',
        payloadRelPath: 'payload/config/fabric_loader_dependencies.json',
        destRelPath: 'config/fabric_loader_dependencies.json',
        syncPolicy: 'always',
        sha256: sha256Buf(depsBytes),
        size: depsBytes.length
      },
      {
        filename: 'voxy-config.json',
        payloadRelPath: 'payload/config/voxy-config.json',
        destRelPath: 'config/voxy-config.json',
        syncPolicy: 'if_missing',
        sha256: sha256Buf(voxyBytes),
        size: voxyBytes.length
      }
    ],
    servers: BETA_SERVERS.map((s) => ({ ...s })),
    templateFiles
  };
  writeText(path.join(packDir, 'beta-installer-manifest.json'), `${JSON.stringify(manifest, null, 2)}\n`);
  return {
    packDir,
    manifest,
    modsByFilename,
    depsSha256: sha256Buf(depsBytes),
    voxySha256: sha256Buf(voxyBytes),
    depsBytes,
    voxyBytes
  };
}
function ensurePack() {
  if (packCtx) return packCtx;
  if (packError) throw packError;
  try {
    packCtx = createSyntheticPack('main');
    return packCtx;
  } catch (err) {
    packError = err;
    throw err;
  }
}
function makeMinecraftFixture(label) {
  const base = path.join(testRoot, 'mc', label);
  const mcDir = path.join(base, '.minecraft');
  const existingDir = path.join(mcDir, 'existing-fabric-client');
  fs.mkdirSync(path.join(existingDir, 'mods'), { recursive: true });
  fs.mkdirSync(path.join(mcDir, 'mods'), { recursive: true });
  fs.mkdirSync(path.join(mcDir, 'versions', FABRIC_VERSION_ID), { recursive: true });
  writeText(path.join(existingDir, 'options.txt'), 'existing-options-sentinel\n');
  writeSyntheticJar(path.join(existingDir, 'mods', 'existing-keep.jar'), 'existing-keep', '1.0.0', 'keep-me');
  writeFileBytes(path.join(mcDir, 'mods', 'vanilla-extra.jar'), Buffer.from('vanilla sentinel bytes\n', 'utf8'));
  writeText(path.join(mcDir, 'options.txt'), 'root-options-sentinel\n');
  writeFileBytes(path.join(mcDir, 'servers.dat'), writeServersDatBuffer([{ name: 'Root Sentinel', ip: '203.0.113.1', acceptTextures: 0 }]));
  const versionJson = {
    id: FABRIC_VERSION_ID,
    libraries: [
      { name: 'net.fabricmc:fabric-loader:0.19.3' },
      { name: 'net.fabricmc:sponge-mixin:0.17.0' }
    ]
  };
  writeText(path.join(mcDir, 'versions', FABRIC_VERSION_ID, `${FABRIC_VERSION_ID}.json`), `${JSON.stringify(versionJson, null, 2)}\n`);
  writeFileBytes(path.join(mcDir, 'versions', FABRIC_VERSION_ID, `${FABRIC_VERSION_ID}.jar`), Buffer.from('loader sentinel jar\n', 'utf8'));
  const existingProfile = {
    name: 'Existing Fabric 26.2',
    type: 'custom',
    created: '2026-01-01T00:00:00.000Z',
    lastUsed: '2026-01-01T00:00:00.000Z',
    icon: 'Dirt_Stone',
    lastVersionId: FABRIC_VERSION_ID,
    gameDir: existingDir,
    javaArgs: '-Xmx2G'
  };
  const profilesDoc = { profiles: { 'existing-fabric': existingProfile }, selectedProfile: 'existing-fabric' };
  writeText(path.join(mcDir, 'launcher_profiles.json'), `${JSON.stringify(profilesDoc, null, 2)}\n`);
  const fx = {
    label,
    base,
    mcDir,
    existingDir,
    existingProfile: JSON.parse(JSON.stringify(existingProfile)),
    beforeExistingTree: snapshotTree(existingDir),
    beforeVanillaSha: sha256File(path.join(mcDir, 'mods', 'vanilla-extra.jar')),
    beforeRootServersSha: sha256File(path.join(mcDir, 'servers.dat')),
    beforeRootOptionsSha: sha256File(path.join(mcDir, 'options.txt'))
  };
  return fx;
}
function readLauncherProfiles(mcDir) {
  for (const name of ['launcher_profiles.json', 'launcher_profiles_microsoft_store.json']) {
    const p = path.join(mcDir, name);
    if (fs.existsSync(p)) return { file: p, doc: readJson(p) };
  }
  throw new Error(`launcher profiles file not found under ${mcDir}`);
}
function assertExistingUntouched(fx) {
  assert.deepEqual(snapshotTree(fx.existingDir), fx.beforeExistingTree, 'existing Fabric instance must be untouched');
  assert.equal(sha256File(path.join(fx.mcDir, 'mods', 'vanilla-extra.jar')), fx.beforeVanillaSha, 'vanilla .minecraft/mods/vanilla-extra.jar changed');
  assert.equal(sha256File(path.join(fx.mcDir, 'servers.dat')), fx.beforeRootServersSha, 'root servers.dat changed');
  assert.equal(sha256File(path.join(fx.mcDir, 'options.txt')), fx.beforeRootOptionsSha, 'root options.txt changed');
  const { doc } = readLauncherProfiles(fx.mcDir);
  assert.deepEqual(doc.profiles && doc.profiles['existing-fabric'], fx.existingProfile, 'existing Fabric profile object changed');
}
function javaArgTokens(profile) {
  return String((profile && profile.javaArgs) || '').split(/\s+/).filter(Boolean);
}
function findInstallState(instanceDir) {
  const hits = findFiles(instanceDir, (rel, full) => path.basename(full) === '.fugu-beta-install-state.json');
  return hits.length > 0 ? hits[0] : '';
}
function collectStrings(value, out) {
  if (typeof value === 'string') {
    out.push(value);
  } else if (Array.isArray(value)) {
    for (const v of value) collectStrings(v, out);
  } else if (value && typeof value === 'object') {
    for (const v of Object.values(value)) collectStrings(v, out);
  }
  return out;
}
function stateHasComplete(stateFile) {
  if (!stateFile || !fs.existsSync(stateFile)) return false;
  const text = fs.readFileSync(stateFile, 'utf8');
  try {
    return collectStrings(JSON.parse(text), []).some((s) => s === 'complete');
  } catch {
    return text.includes('complete');
  }
}
function parseInstallProperties(p) {
  const map = {};
  for (const line of fs.readFileSync(p, 'utf8').split(/\r?\n/)) {
    const m = line.match(/^\s*([^=\s][^=]*?)\s*=\s*(.*)\s*$/);
    if (m) map[m[1].trim()] = m[2].trim();
  }
  return map;
}
function assertInstalled(mcDir, expected, opts = {}) {
  const instanceName = opts.instanceName ?? 'fugu-beta-client';
  const instanceDir = path.join(mcDir, instanceName);
  assert.ok(fs.existsSync(instanceDir), `beta instance dir missing: ${instanceDir}`);
  const { doc } = readLauncherProfiles(mcDir);
  const profiles = doc.profiles || {};
  if (!opts.skipProfileCheck) {
    const profile = profiles['fugu-beta'];
    assert.ok(profile, 'launcher profile fugu-beta (Fugu Beta) was not created');
    assert.equal(profile.name, 'Fugu Beta', 'profile name must be Fugu Beta');
    assert.ok(profile.gameDir, 'profile gameDir is empty');
    assert.equal(normKey(profile.gameDir), normKey(instanceDir), `profile gameDir must point at ${instanceDir}, got ${profile.gameDir}`);
    assert.equal(profile.lastVersionId, FABRIC_VERSION_ID, 'profile lastVersionId must be the pinned Fabric version');
    assert.ok(javaArgTokens(profile).includes('-Xmx6G'), `profile javaArgs must contain -Xmx6G, got: ${profile.javaArgs}`);
  }
  for (const [filename, sha] of expected.modsByFilename) {
    const p = path.join(instanceDir, 'mods', filename);
    assert.ok(fs.existsSync(p), `installed mod missing: ${p}`);
    assert.equal(sha256File(p), sha, `installed mod hash mismatch: ${filename}`);
  }
  const depsPath = path.join(instanceDir, 'config', 'fabric_loader_dependencies.json');
  assert.ok(fs.existsSync(depsPath), `config missing: ${depsPath}`);
  assert.equal(sha256File(depsPath), expected.depsSha256, 'fabric_loader_dependencies.json hash mismatch');
  const voxyPath = path.join(instanceDir, 'config', 'voxy-config.json');
  assert.ok(fs.existsSync(voxyPath), `config missing: ${voxyPath}`);
  assert.equal(sha256File(voxyPath), expected.voxySha256, 'voxy-config.json hash mismatch');
  const servers = parseServersDat(path.join(instanceDir, 'servers.dat'));
  for (const want of BETA_SERVERS) {
    const hits = servers.filter((s) => s.ip === want.ip);
    assert.equal(hits.length, 1, `servers.dat must have exactly one ${want.ip}, got ${JSON.stringify(servers)}`);
    assert.equal(hits[0].name, want.name, `server name for ${want.ip}`);
    assert.equal(hits[0].acceptTextures, 1, `acceptTextures for ${want.ip}`);
  }
  const propsPath = path.join(instanceDir, 'config', 'fugu-companion', 'install.properties');
  assert.ok(fs.existsSync(propsPath), `install.properties missing: ${propsPath}`);
  if (opts.expectUpdateCheck !== undefined) {
    assert.equal(parseInstallProperties(propsPath).updateCheck, opts.expectUpdateCheck, 'install.properties updateCheck mismatch');
  }
  const stateFile = findInstallState(instanceDir);
  assert.ok(stateFile, `.fugu-beta-install-state.json not found under ${instanceDir}`);
  assert.ok(stateHasComplete(stateFile), `install state must be complete: ${fs.readFileSync(stateFile, 'utf8')}`);
  return { instanceDir, profile: profiles['fugu-beta'], servers, stateFile };
}
function expectedFromSyntheticPack(pack) {
  const modsByFilename = new Map();
  for (const [fn, e] of pack.modsByFilename) modsByFilename.set(fn, e.sha256);
  return { modsByFilename, depsSha256: pack.depsSha256, voxySha256: pack.voxySha256 };
}
function expectedFromManifest(manifest) {
  const modsByFilename = new Map();
  for (const m of manifest.mods || []) modsByFilename.set(m.filename, String(m.sha256).toLowerCase());
  const deps = (manifest.configs || []).find((c) => c.filename === 'fabric_loader_dependencies.json');
  const voxy = (manifest.configs || []).find((c) => c.filename === 'voxy-config.json');
  assert.ok(deps && voxy, 'manifest must list both configs');
  return { modsByFilename, depsSha256: String(deps.sha256).toLowerCase(), voxySha256: String(voxy.sha256).toLowerCase() };
}

// ---- Core probe (PowerShell, adaptive to documented function signatures) ----
const PROBE_PS = String.raw`
param(
  [string]$CorePath = '',
  [string]$WorkDir = '',
  [string]$JarSodium = '',
  [string]$JarCompanion = '',
  [string]$JarNoFabric = '',
  [string]$ExistingServersDat = '',
  [string]$McFixtureDir = ''
)
$ErrorActionPreference = 'Continue'
try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch { }
function Plain($v) {
  if ($null -eq $v) { return $null }
  if ($v -is [bool] -or $v -is [int] -or $v -is [long]) { return $v }
  if ($v -is [string]) { return $v }
  if ($v -is [System.Collections.IDictionary]) {
    $o = [ordered]@{}
    foreach ($k in $v.Keys) { $o[[string]$k] = Plain $v[$k] }
    return $o
  }
  if ($v -is [System.Collections.IEnumerable]) {
    $arr = @()
    foreach ($i in $v) { $arr += ,(Plain $i) }
    return $arr
  }
  if ($v.PSObject -and $v.PSObject.Properties -and @($v.PSObject.Properties).Count -gt 0) {
    $o = [ordered]@{}
    foreach ($p in $v.PSObject.Properties) { $o[$p.Name] = Plain $p.Value }
    return $o
  }
  return [string]$v
}
function Get-Params([string]$Fn) {
  $cmd = Get-Command $Fn -ErrorAction SilentlyContinue
  if (-not $cmd) { return @() }
  if ($cmd.Parameters) { return @($cmd.Parameters.Keys) }
  return @()
}
function Has-Fn([string]$Fn) { return [bool](Get-Command $Fn -ErrorAction SilentlyContinue) }
function Find-Param([string]$Fn, [string[]]$Keywords, [string[]]$Exclude) {
  $names = @(Get-Params $Fn)
  foreach ($kw in $Keywords) {
    $want = $kw.ToLowerInvariant()
    foreach ($p in $names) {
      if ($Exclude -contains $p) { continue }
      if (([string]$p).ToLowerInvariant() -eq $want) { return [string]$p }
    }
  }
  foreach ($kw in $Keywords) {
    $want = $kw.ToLowerInvariant()
    foreach ($p in $names) {
      if ($Exclude -contains $p) { continue }
      if (([string]$p).ToLowerInvariant().Contains($want)) { return [string]$p }
    }
  }
  return ''
}
function Try-Pos {
  param([string]$Fn, [object[]]$ArgsList)
  try {
    $v = & $Fn @ArgsList
    return @{ ok = $true; value = (Plain $v); error = '' }
  } catch {
    return @{ ok = $false; value = $null; error = $_.Exception.Message }
  }
}
function Try-Named {
  param([string]$Fn, [hashtable]$Map)
  try {
    $splat = @{}
    foreach ($k in $Map.Keys) { $splat[$k] = $Map[$k] }
    $v = & $Fn @splat
    return @{ ok = $true; value = (Plain $v); error = '' }
  } catch {
    return @{ ok = $false; value = $null; error = $_.Exception.Message }
  }
}
function Invoke-Two {
  param([string]$Fn, [string]$AName, [string]$BName, [string]$X, [string]$Y)
  if ([string]::IsNullOrEmpty($AName)) { return (Try-Pos $Fn @($X, $Y)) }
  $map = @{}
  $map[$AName] = $X
  $map[$BName] = $Y
  return (Try-Named $Fn $map)
}
function Call-ReadServers([string]$Fn, [string]$PathText) {
  $pp = Find-Param $Fn @('path', 'filepath', 'file', 'dat', 'location') @()
  if ($pp -ne '') {
    $m = @{}
    $m[$pp] = $PathText
    $r = Try-Named $Fn $m
    if ($r.ok) { $r['via'] = 'named:' + $pp; return $r }
  }
  try {
    $v = & $Fn $PathText
    return @{ ok = $true; value = (Plain $v); error = ''; via = 'positional' }
  } catch {
    return @{ ok = $false; value = $null; error = $_.Exception.Message; via = 'positional' }
  }
}
function Call-WriteServers([string]$Fn, [string]$PathText, $Servers) {
  $pp = Find-Param $Fn @('path', 'filepath', 'file', 'dat', 'destination') @()
  $sp = Find-Param $Fn @('servers', 'serverlist', 'serverslist', 'list') @($pp)
  if ($pp -ne '' -and $sp -ne '') {
    $m = @{}
    $m[$pp] = $PathText
    $m[$sp] = $Servers
    $r = Try-Named $Fn $m
    if ($r.ok) { $r['via'] = 'named'; return $r }
  }
  try {
    $null = & $Fn $PathText $Servers
    return @{ ok = $true; value = $null; error = ''; via = 'positional' }
  } catch {
    return @{ ok = $false; value = $null; error = $_.Exception.Message; via = 'positional' }
  }
}
function Call-MergePure([string]$Fn, $Existing, $Desired) {
  $ep = Find-Param $Fn @('existing', 'current', 'old', 'left', 'base', 'source') @()
  $dp = Find-Param $Fn @('desired', 'incoming', 'beta', 'newservers', 'new', 'add', 'target') @($ep)
  $pathLike = Find-Param $Fn @('path', 'filepath', 'file', 'dat') @()
  if ($ep -ne '' -and $dp -ne '' -and $ep -ne $pathLike) {
    $m = @{}
    $m[$ep] = $Existing
    $m[$dp] = $Desired
    $r = Try-Named $Fn $m
    if ($r.ok) { $r['via'] = 'named'; return $r }
  }
  try {
    $v = & $Fn $Existing $Desired
    return @{ ok = $true; value = (Plain $v); error = ''; via = 'positional' }
  } catch {
    return @{ ok = $false; value = $null; error = $_.Exception.Message; via = 'positional' }
  }
}
function Call-MergeFile([string]$Fn, [string]$PathText, $Desired) {
  $pp = Find-Param $Fn @('path', 'filepath', 'file', 'dat', 'serversdatpath') @()
  $dp = Find-Param $Fn @('desired', 'incoming', 'beta', 'newservers', 'servers', 'new', 'add', 'target') @($pp)
  if ($pp -ne '' -and $dp -ne '') {
    $m = @{}
    $m[$pp] = $PathText
    $m[$dp] = $Desired
    $r = Try-Named $Fn $m
    if ($r.ok) { $r['via'] = 'named'; return $r }
  }
  try {
    $null = & $Fn $PathText $Desired
    return @{ ok = $true; value = $null; error = ''; via = 'positional' }
  } catch {
    return @{ ok = $false; value = $null; error = $_.Exception.Message; via = 'positional' }
  }
}
$ProbeResult = [ordered]@{}
$ProbeResult['coreLoaded'] = $false
try {
  . $CorePath
  $ProbeResult['coreLoaded'] = $true
} catch {
  $ProbeResult['coreLoaded'] = $false
  $ProbeResult['coreError'] = $_.Exception.Message
}
$fnNames = @('Get-SemverParts', 'Compare-Semver', 'Get-FabricLoaderVersion', 'Test-FabricLoaderAtLeast', 'Test-FabricVersionId', 'Find-FabricVersionId', 'Build-BetaJavaArgs', 'Read-ServersDat', 'Write-ServersDat', 'Merge-ServerLists', 'Merge-ServersDat', 'Merge-ServersList', 'Get-JarModId', 'Test-ConfirmYes', 'Read-InstallProperties', 'Write-InstallProperties')
$fnInfo = [ordered]@{}
foreach ($n in $fnNames) { $fnInfo[$n] = @{ exists = (Has-Fn $n); params = @(Get-Params $n) } }
$ProbeResult['functions'] = $fnInfo
if (Has-Fn 'Get-SemverParts') {
  $sp = [ordered]@{}
  $sp['positional1'] = Try-Pos 'Get-SemverParts' @('1.2.3')
  $sp['positional2'] = Try-Pos 'Get-SemverParts' @('0.19.3')
  $pp = Find-Param 'Get-SemverParts' @('raw', 'version', 'semver', 'string', 'value', 'input') @()
  if ($pp -ne '') {
    $m1 = @{}
    $m1[$pp] = '1.2.3'
    $sp['named1'] = Try-Named 'Get-SemverParts' $m1
    $m2 = @{}
    $m2[$pp] = '0.19.3'
    $sp['named2'] = Try-Named 'Get-SemverParts' $m2
  }
  $ProbeResult['semverParts'] = $sp
}
$twoConvs = @(
  [pscustomobject]@{ name = 'positional'; a = ''; b = '' },
  [pscustomobject]@{ name = 'A/B'; a = 'A'; b = 'B' },
  [pscustomobject]@{ name = 'Left/Right'; a = 'Left'; b = 'Right' },
  [pscustomobject]@{ name = 'Version1/Version2'; a = 'Version1'; b = 'Version2' },
  [pscustomobject]@{ name = 'VersionA/VersionB'; a = 'VersionA'; b = 'VersionB' },
  [pscustomobject]@{ name = 'First/Second'; a = 'First'; b = 'Second' },
  [pscustomobject]@{ name = 'Remote/Local'; a = 'Remote'; b = 'Local' },
  [pscustomobject]@{ name = 'LoaderVersion/MinimumVersion'; a = 'LoaderVersion'; b = 'MinimumVersion' },
  [pscustomobject]@{ name = 'LoaderVersion/Minimum'; a = 'LoaderVersion'; b = 'Minimum' },
  [pscustomobject]@{ name = 'Current/Minimum'; a = 'Current'; b = 'Minimum' },
  [pscustomobject]@{ name = 'Version/Minimum'; a = 'Version'; b = 'Minimum' },
  [pscustomobject]@{ name = 'Current/Required'; a = 'Current'; b = 'Required' }
)
if (Has-Fn 'Compare-Semver') {
  $cmpPairs = @(
    [pscustomobject]@{ a = '1.2.4'; b = '1.2.3' },
    [pscustomobject]@{ a = '1.2.3'; b = '1.2.4' },
    [pscustomobject]@{ a = '1.2.3'; b = '1.2.3' },
    [pscustomobject]@{ a = '0.19.3'; b = '0.19.10' }
  )
  $cmpParams = @(Get-Params 'Compare-Semver')
  $cmpResults = @()
  foreach ($conv in $twoConvs) {
    $skip = $false
    if ($conv.a -ne '' -and ($cmpParams -notcontains $conv.a -or $cmpParams -notcontains $conv.b)) { $skip = $true }
    $vals = @()
    if (-not $skip) {
      foreach ($pair in $cmpPairs) {
        $r = Invoke-Two 'Compare-Semver' $conv.a $conv.b $pair.a $pair.b
        if ($r.ok) { $vals += ,(Plain $r.value) } else { $vals += ,$null }
      }
    }
    $cmpResults += ,@{ name = $conv.name; skipped = $skip; values = @($vals) }
  }
  $ProbeResult['compare'] = $cmpResults
}
if (Has-Fn 'Test-FabricLoaderAtLeast') {
  $plainPairs = @(
    [pscustomobject]@{ a = '0.19.3'; b = '0.19.3' },
    [pscustomobject]@{ a = '0.20.0'; b = '0.19.3' },
    [pscustomobject]@{ a = '0.19.2'; b = '0.19.3' },
    [pscustomobject]@{ a = '0.18.9'; b = '0.19.3' }
  )
  $vidPairs = @(
    [pscustomobject]@{ a = 'fabric-loader-0.19.3-26.2'; b = '0.19.3' },
    [pscustomobject]@{ a = 'fabric-loader-0.20.0-26.2'; b = '0.19.3' },
    [pscustomobject]@{ a = 'fabric-loader-0.19.2-26.2'; b = '0.19.3' }
  )
  $laParams = @(Get-Params 'Test-FabricLoaderAtLeast')
  $laResults = @()
  foreach ($conv in $twoConvs) {
    $skip = $false
    if ($conv.a -ne '' -and ($laParams -notcontains $conv.a -or $laParams -notcontains $conv.b)) { $skip = $true }
    $plainVals = @()
    $vidVals = @()
    if (-not $skip) {
      foreach ($pair in $plainPairs) {
        $r = Invoke-Two 'Test-FabricLoaderAtLeast' $conv.a $conv.b $pair.a $pair.b
        if ($r.ok) { $plainVals += ,(Plain $r.value) } else { $plainVals += ,$null }
      }
      foreach ($pair in $vidPairs) {
        $r = Invoke-Two 'Test-FabricLoaderAtLeast' $conv.a $conv.b $pair.a $pair.b
        if ($r.ok) { $vidVals += ,(Plain $r.value) } else { $vidVals += ,$null }
      }
    }
    $laResults += ,@{ name = $conv.name; skipped = $skip; plain = @($plainVals); versionId = @($vidVals) }
  }
  $ProbeResult['loaderAtLeast'] = $laResults
}
if (Has-Fn 'Get-FabricLoaderVersion') {
  $vid = 'fabric-loader-0.19.3-26.2'
  $jsonPath = Join-Path $McFixtureDir 'versions\fabric-loader-0.19.3-26.2\fabric-loader-0.19.3-26.2.json'
  $lvAttempts = @()
  $r1 = Try-Pos 'Get-FabricLoaderVersion' @($vid)
  $lvAttempts += ,@{ name = 'positional-versionId'; ok = $r1.ok; value = (Plain $r1.value); error = $r1.error }
  $r2 = Try-Pos 'Get-FabricLoaderVersion' @($McFixtureDir)
  $lvAttempts += ,@{ name = 'positional-minecraftDir'; ok = $r2.ok; value = (Plain $r2.value); error = $r2.error }
  $r3 = Try-Pos 'Get-FabricLoaderVersion' @($jsonPath)
  $lvAttempts += ,@{ name = 'positional-jsonPath'; ok = $r3.ok; value = (Plain $r3.value); error = $r3.error }
  $lvNamedDefs = @(
    [pscustomobject]@{ p = 'VersionId'; v = $vid },
    [pscustomobject]@{ p = 'Id'; v = $vid },
    [pscustomobject]@{ p = 'Version'; v = $vid },
    [pscustomobject]@{ p = 'MinecraftDir'; v = $McFixtureDir },
    [pscustomobject]@{ p = 'MinecraftDirectory'; v = $McFixtureDir },
    [pscustomobject]@{ p = 'Path'; v = $jsonPath },
    [pscustomobject]@{ p = 'JsonPath'; v = $jsonPath },
    [pscustomobject]@{ p = 'FilePath'; v = $jsonPath }
  )
  $lvParams = @(Get-Params 'Get-FabricLoaderVersion')
  foreach ($def in $lvNamedDefs) {
    if ($lvParams -contains $def.p) {
      $m = @{}
      $m[$def.p] = $def.v
      $rr = Try-Named 'Get-FabricLoaderVersion' $m
      $lvAttempts += ,@{ name = ('named:' + $def.p); ok = $rr.ok; value = (Plain $rr.value); error = $rr.error }
    }
  }
  $ProbeResult['loaderVersion'] = $lvAttempts
}
if (Has-Fn 'Build-BetaJavaArgs') {
  function JavaCase([string]$Existing, [int]$Mem) {
    $named = Try-Named 'Build-BetaJavaArgs' @{ ExistingArgs = $Existing; MemoryGb = $Mem }
    if ($named.ok) { return $named }
    return (Try-Pos 'Build-BetaJavaArgs' @($Existing, [string]$Mem))
  }
  $ProbeResult['javaArgs'] = [ordered]@{
    newEmpty = (JavaCase '' 6)
    replace = (JavaCase '-Xmx4G -Dfriend.custom=1 -XX:+UseG1GC' 6)
    xmsOver = (JavaCase '-Xms8G -Xmx4G -Dfriend.custom=1' 6)
    xmsUnder = (JavaCase '-Xms2G -Xmx4G -Dfriend.custom=1' 6)
    memory8 = (JavaCase '' 8)
  }
}
$betaServers = @(
  [pscustomobject]@{ name = 'Fugu Beta'; ip = 'mc.knt5.com'; acceptTextures = 1 },
  [pscustomobject]@{ name = 'Fugu Beta LAN'; ip = '192.168.11.10'; acceptTextures = 1 }
)
$existingServers = @(
  [pscustomobject]@{ name = 'Other Server'; ip = '192.0.2.10'; acceptTextures = 0 },
  [pscustomobject]@{ name = 'Fugu Beta'; ip = 'mc.knt5.com'; acceptTextures = 1 }
)
$desiredServers = @(
  [pscustomobject]@{ name = 'Fugu Beta'; ip = 'mc.knt5.com'; acceptTextures = 1 },
  [pscustomobject]@{ name = 'Fugu Beta LAN'; ip = '192.168.11.10'; acceptTextures = 1 }
)
$sv = [ordered]@{}
if (Has-Fn 'Write-ServersDat') {
  $wPath = Join-Path $WorkDir 'written-servers.dat'
  $wr = Call-WriteServers 'Write-ServersDat' $wPath $betaServers
  $sv['write'] = @{ ok = $wr.ok; error = $wr.error; via = $wr.via }
  $sv['writtenPath'] = $wPath
  $sv['writtenExists'] = [bool](Test-Path -LiteralPath $wPath)
}
if (Has-Fn 'Read-ServersDat') {
  $wPath2 = Join-Path $WorkDir 'written-servers.dat'
  $rr2 = Call-ReadServers 'Read-ServersDat' $wPath2
  $sv['read'] = @{ ok = $rr2.ok; value = $rr2.value; error = $rr2.error; via = $rr2.via }
}
$mergeFn = ''
foreach ($cand in @('Merge-ServerLists', 'Merge-ServersDat', 'Merge-ServersList')) {
  if (Has-Fn $cand) { $mergeFn = $cand; break }
}
$sv['mergeFn'] = $mergeFn
if ($mergeFn -ne '') {
  $mp = Call-MergePure $mergeFn $existingServers $desiredServers
  $sv['mergePure'] = @{ ok = $mp.ok; value = $mp.value; error = $mp.error; via = $mp.via }
  $mfPath = Join-Path $WorkDir 'merged-servers.dat'
  Copy-Item -LiteralPath $ExistingServersDat -Destination $mfPath -Force
  $mf = Call-MergeFile $mergeFn $mfPath $desiredServers
  $sv['mergeFile'] = @{ ok = $mf.ok; error = $mf.error; via = $mf.via; path = $mfPath }
}
$cDir = Join-Path $WorkDir 'corrupt'
New-Item -ItemType Directory -Force -Path $cDir | Out-Null
$cPath = Join-Path $cDir 'servers.dat'
[IO.File]::WriteAllBytes($cPath, [Text.Encoding]::ASCII.GetBytes('garbage-not-nbt'))
$corrupt = [ordered]@{}
if (Has-Fn 'Read-ServersDat') {
  $cr = Call-ReadServers 'Read-ServersDat' $cPath
  $corrupt['readOk'] = $cr.ok
  $corrupt['readValue'] = $cr.value
  $corrupt['readError'] = $cr.error
}
if ($mergeFn -ne '') {
  $cm = Call-MergeFile $mergeFn $cPath $desiredServers
  $corrupt['mergeOk'] = $cm.ok
  $corrupt['mergeError'] = $cm.error
}
if (Has-Fn 'Write-ServersDat') {
  $cw = Call-WriteServers 'Write-ServersDat' $cPath $desiredServers
  $corrupt['writeOk'] = $cw.ok
  $corrupt['writeError'] = $cw.error
}
$corrupt['dirFiles'] = @(Get-ChildItem -LiteralPath $cDir -File -Force | ForEach-Object { $_.Name })
$corrupt['backupFiles'] = @($corrupt['dirFiles'] | Where-Object { $_ -ne 'servers.dat' })
$sv['corrupt'] = $corrupt
$ProbeResult['servers'] = $sv
if (Has-Fn 'Get-JarModId') {
  $jm = [ordered]@{}
  $jarCases = @(
    [pscustomobject]@{ k = 'sodium'; p = $JarSodium },
    [pscustomobject]@{ k = 'companion'; p = $JarCompanion },
    [pscustomobject]@{ k = 'noFabric'; p = $JarNoFabric },
    [pscustomobject]@{ k = 'missing'; p = (Join-Path $WorkDir 'no-such.jar') }
  )
  foreach ($jc in $jarCases) {
    try {
      $v = & 'Get-JarModId' $jc.p
      $jm[$jc.k] = @{ ok = $true; value = (Plain $v); error = '' }
    } catch {
      $jm[$jc.k] = @{ ok = $false; value = $null; error = $_.Exception.Message }
    }
  }
  $ProbeResult['jarModId'] = $jm
}
if (Has-Fn 'Test-ConfirmYes') {
  $hai = -join @([char]0x306F, [char]0x3044)
  $inputs = @('y', 'yes', $hai, '  y  ', 'YES', 'Y', '', 'n', 'no', ($hai + ' '), 'true', '1', 'yeah', 'yess')
  $cyVals = @()
  foreach ($inp in $inputs) {
    try {
      $v = & 'Test-ConfirmYes' $inp
      $cyVals += ,(Plain $v)
    } catch {
      $cyVals += ,$null
    }
  }
  $nullOk = $false
  $nullValue = $null
  $nullErr = ''
  try {
    $nv = & 'Test-ConfirmYes' $null
    $nullOk = $true
    $nullValue = Plain $nv
  } catch {
    $nullErr = $_.Exception.Message
  }
  $ProbeResult['confirmYes'] = @{ values = @($cyVals); nullOk = $nullOk; nullValue = $nullValue; nullError = $nullErr }
}
$json = $ProbeResult | ConvertTo-Json -Depth 10 -Compress
Write-Host ('__B317_PROBE__' + $json)
`;
function ensureProbe() {
  if (probeCtx) return probeCtx;
  if (probeError) throw probeError;
  try {
    assert.ok(fs.existsSync(CORE_PS), `core script missing (Lane A): ${CORE_PS}`);
    const work = path.join(testRoot, 'probe-work');
    fs.mkdirSync(path.join(work, 'loader-fixture', 'versions', FABRIC_VERSION_ID), { recursive: true });
    const loaderJson = { id: FABRIC_VERSION_ID, libraries: [{ name: 'net.fabricmc:fabric-loader:0.19.3' }] };
    writeText(path.join(work, 'loader-fixture', 'versions', FABRIC_VERSION_ID, `${FABRIC_VERSION_ID}.json`), `${JSON.stringify(loaderJson, null, 2)}\n`);
    writeFileBytes(path.join(work, 'existing-servers.dat'), writeServersDatBuffer([
      { name: 'Other Server', ip: '192.0.2.10', acceptTextures: 0 },
      { name: 'Fugu Beta', ip: 'mc.knt5.com', acceptTextures: 1 }
    ]));
    const jarSodium = path.join(work, 'probe-sodium.jar');
    const jarCompanion = path.join(work, 'probe-companion.jar');
    const jarNoFabric = path.join(work, 'probe-nofabric.jar');
    writeSyntheticJar(jarSodium, 'sodium', '0.9.4+mc26.2', 'probe');
    writeSyntheticJar(jarCompanion, 'fugu-companion', '0.1.6-S9', 'probe');
    writeFileBytes(jarNoFabric, jarWithoutFabricBuffer());
    const probePath = path.join(testRoot, 'probe-core.ps1');
    writeText(probePath, PROBE_PS);
    const res = spawnSync(PS_EXE, [
      '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', probePath,
      '-CorePath', CORE_PS, '-WorkDir', work,
      '-JarSodium', jarSodium, '-JarCompanion', jarCompanion, '-JarNoFabric', jarNoFabric,
      '-ExistingServersDat', path.join(work, 'existing-servers.dat'),
      '-McFixtureDir', path.join(work, 'loader-fixture')
    ], { encoding: 'utf8', timeout: PS_TIMEOUT_MS, env: cleanEnv(), maxBuffer: 16 * 1024 * 1024 });
    const out = combined(res);
    const line = out.split(/\r?\n/).find((l) => l.startsWith('__B317_PROBE__'));
    assert.ok(line, `core probe produced no JSON (exit=${res.status})\n${shortText(out, 2400)}`);
    const data = JSON.parse(line.slice('__B317_PROBE__'.length));
    probeCtx = { data, work, raw: out, status: res.status };
    return probeCtx;
  } catch (err) {
    probeError = err;
    throw err;
  }
}
function probeData() {
  return ensureProbe().data;
}
function toBoolLoose(v) {
  if (typeof v === 'boolean') return v;
  if (typeof v === 'number') return v !== 0;
  if (typeof v === 'string') {
    const t = v.trim().toLowerCase();
    if (t === 'true' || t === '1') return true;
    if (t === 'false' || t === '0' || t === '') return false;
  }
  return null;
}
function patternsEqual(values, pattern) {
  const got = asArray(values).map(toBoolLoose);
  return got.length === pattern.length && got.every((v, i) => v === pattern[i]);
}
function normalizeServerList(v) {
  return asArray(v).map((x) => ({
    name: x && x.name !== undefined && x.name !== null ? String(x.name) : '',
    ip: x && x.ip !== undefined && x.ip !== null ? String(x.ip) : '',
    acceptTextures: x && x.acceptTextures !== undefined && x.acceptTextures !== null ? Number(x.acceptTextures) : undefined
  }));
}
function assertServerSet(servers, label) {
  const ips = servers.map((s) => s.ip);
  assert.equal(new Set(ips).size, ips.length, `${label}: duplicate server IPs ${JSON.stringify(servers)}`);
  for (const want of BETA_SERVERS) {
    const hits = servers.filter((s) => s.ip === want.ip);
    assert.equal(hits.length, 1, `${label}: expected exactly one ${want.ip} in ${JSON.stringify(servers)}`);
    assert.equal(hits[0].name, want.name, `${label}: name mismatch for ${want.ip}`);
  }
}
function javaArgsString(v) {
  if (Array.isArray(v)) return v.map((x) => String(x)).join(' ');
  if (v === null || v === undefined) return '';
  return String(v);
}
function javaTokens(v) {
  return javaArgsString(v).split(/\s+/).filter(Boolean);
}

// ---- Patrol B/C helpers: PS function extraction + junction handling ----
function extractPsFunctionBlock(text, funcName) {
  const re = new RegExp(`function\\s+${funcName}\\b`, 'i');
  const m = re.exec(text);
  if (!m) return '';
  const start = m.index;
  const braceStart = text.indexOf('{', start);
  if (braceStart < 0) return '';
  let depth = 0;
  let inSingle = false;
  let inDouble = false;
  for (let i = braceStart; i < text.length; i += 1) {
    const ch = text[i];
    if (inSingle) {
      if (ch === "'") {
        if (text[i + 1] === "'") { i += 1; continue; }
        inSingle = false;
      }
      continue;
    }
    if (inDouble) {
      if (ch === '"') {
        if (text[i + 1] === '"') { i += 1; continue; }
        inDouble = false;
      }
      continue;
    }
    if (ch === "'") { inSingle = true; continue; }
    if (ch === '"') { inDouble = true; continue; }
    if (ch === '{') depth += 1;
    if (ch === '}') {
      depth -= 1;
      if (depth === 0) return text.slice(start, i + 1);
    }
  }
  return '';
}
function makeCmdJunction(linkPath, targetPath) {
  fs.mkdirSync(path.dirname(linkPath), { recursive: true });
  const res = spawnSync('cmd.exe', ['/c', 'mklink', '/J', linkPath, targetPath], {
    encoding: 'utf8', timeout: 60000, env: cleanEnv(), maxBuffer: 4 * 1024 * 1024
  });
  assert.equal(res.status, 0, `mklink /J failed (${linkPath} -> ${targetPath})\n${shortText(combined(res), 1200)}`);
  assert.ok(fs.existsSync(linkPath), `junction was not created: ${linkPath}`);
}
function removeJunctionLink(linkPath) {
  if (!linkPath) return;
  try {
    const res = spawnSync('cmd.exe', ['/c', 'rmdir', linkPath], { encoding: 'utf8', timeout: 60000, env: cleanEnv() });
    if (res.status === 0) return;
  } catch { /* fall through to fs.rmdirSync */ }
  try {
    fs.rmdirSync(linkPath);
  } catch { /* junction may already be gone; testRoot cleanup handles the rest */ }
}
function cleanupExternalSentinelDir(dir) {
  if (!dir) return;
  const tempBase = process.env.LOCALAPPDATA ? path.join(process.env.LOCALAPPDATA, 'Temp') : os.tmpdir();
  if (!path.basename(dir).startsWith('b317-ext-sentinel-')) return;
  if (!isStrictlyUnder(dir, tempBase)) return;
  try {
    if (fs.existsSync(dir)) fs.rmSync(dir, { recursive: true, force: true });
  } catch (err) {
    console.log(`WARN external sentinel cleanup failed for ${dir}: ${err && err.message ? err.message : err}`);
  }
}
function makeExternalSentinelDir() {
  const tempBase = process.env.LOCALAPPDATA ? path.join(process.env.LOCALAPPDATA, 'Temp') : os.tmpdir();
  const dir = path.join(tempBase, `b317-ext-sentinel-${process.pid}-${crypto.randomBytes(4).toString('hex')}`);
  assert.ok(isStrictlyUnder(dir, tempBase), `external sentinel must stay under the Temp folder: ${dir}`);
  assert.ok(!normKey(dir).startsWith(`${normKey(path.join(tempBase, 'opencode'))}/`), `external sentinel must be outside Temp\\opencode: ${dir}`);
  fs.mkdirSync(dir, { recursive: true });
  const sentinel = path.join(dir, 'sentinel.txt');
  writeText(sentinel, 'external-sentinel-do-not-delete\n');
  return { dir, sentinel, sha256: sha256File(sentinel) };
}

// ---- Case 9 helpers ----
function findCompanionJar() {
  const roots = [];
  if (process.env.FUGU_BUILD_ROOT) roots.push(process.env.FUGU_BUILD_ROOT);
  if (process.env.LOCALAPPDATA) roots.push(path.join(process.env.LOCALAPPDATA, 'Temp', 'fugu-build'));
  roots.push(path.join(REPO_ROOT, 'fugu-companion-fabric', 'build', 'libs'));
  roots.push(path.join(REPO_ROOT, 'fugu-companion-fabric', 'libs'));
  let best = '';
  let bestMtime = -1;
  for (const root of roots) {
    for (const full of walkFiles(root, 6)) {
      const name = path.basename(full);
      if (!name.startsWith('FuguCompanion-') || !name.endsWith('.jar')) continue;
      if (name.includes('-sources') || name.includes('-dev') || name.includes('javadoc')) continue;
      const mt = fs.statSync(full).mtimeMs;
      if (mt > bestMtime) {
        bestMtime = mt;
        best = full;
      }
    }
  }
  return best;
}
function expandZip(zipPath, destDir) {
  fs.mkdirSync(path.dirname(destDir), { recursive: true });
  const env = cleanEnv({ B317_ZIP: zipPath, B317_DEST: destDir });
  const command = 'Add-Type -AssemblyName System.IO.Compression.FileSystem; [IO.Compression.ZipFile]::ExtractToDirectory($env:B317_ZIP, $env:B317_DEST)';
  const res = spawnSync(PS_EXE, ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', command], {
    encoding: 'utf8', timeout: PS_TIMEOUT_MS, env, maxBuffer: 8 * 1024 * 1024
  });
  assertRunOk(res, 'zip expand');
}

function runAllTests() {
  // ---------- Case 1: syntax + encoding ----------
  for (const [label, file] of [
    ['FuguBetaInstallerCore.ps1', CORE_PS],
    ['Install-FuguBetaClient.ps1', INSTALLER_PS],
    ['build-beta-client-installer.ps1', BUILD_PS]
  ]) {
    test(`1. syntax+ascii ${label}`, () => {
      assert.ok(fs.existsSync(file), `script missing: ${file}`);
      const bytes = fs.readFileSync(file);
      const nonAscii = [...bytes].filter((b) => b > 127).length;
      assert.equal(nonAscii, 0, `${label} must be pure 7-bit ASCII, non-ASCII bytes=${nonAscii}`);
      const res = runPsParser(file);
      assert.equal(res.status, 0, `PowerShell parser failed for ${label}\n${shortText(combined(res), 1600)}`);
    });
  }
  for (const batName of ['Install-Beta.bat', 'Clean-BetaMods.bat']) {
    test(`1. bat encoding ${batName}`, () => {
      const p = path.join(BETA_DIR, batName);
      assert.ok(fs.existsSync(p), `bat missing: ${p}`);
      const bytes = fs.readFileSync(p);
      assert.ok(!(bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf), `${batName} must have no UTF-8 BOM`);
      const text = bytes.toString('utf8');
      assert.ok(text.includes('\r\n'), `${batName} must use CRLF`);
      assert.ok(!/(^|[^\r])\n/.test(text), `${batName} contains a lone LF`);
      assert.ok(text.includes('chcp 65001'), `${batName} must contain chcp 65001`);
      assert.ok(!text.includes('-ForceClose'), `${batName} must never pass -ForceClose`);
    });
  }
  test('1. docs encoding and required keywords (3 txt)', () => {
    const docs = ['はじめにお読みください.txt', 'README-ja.txt', 'LICENSES.txt'];
    for (const name of docs) {
      const p = path.join(BETA_DIR, name);
      assert.ok(fs.existsSync(p), `doc missing: ${p}`);
      const bytes = fs.readFileSync(p);
      assert.ok(!(bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf), `${name} must have no UTF-8 BOM`);
      const text = bytes.toString('utf8');
      assert.ok(text.includes('\r\n'), `${name} must use CRLF`);
      assert.ok(!/(^|[^\r])\n/.test(text), `${name} contains a lone LF`);
    }
    const guide = fs.readFileSync(path.join(BETA_DIR, 'はじめにお読みください.txt'), 'utf8');
    for (const kw of ['Install-Beta.bat', 'Fugu Beta', 'mc.knt5.com', '192.168.11.10', '6GB', '-Xmx6G', 'fugu-beta-client', 'Voxy', 'Clean-BetaMods.bat', 'FuguBetaClient']) {
      assert.ok(guide.includes(kw), `guide missing keyword: ${kw}`);
    }
    assert.ok(guide.includes('β') || guide.includes('ベータ'), 'guide must mark the pack as beta-only');
    const readme = fs.readFileSync(path.join(BETA_DIR, 'README-ja.txt'), 'utf8');
    for (const kw of ['-MemoryGb', '-OverwriteConfig', '-WipeExtras', '-ForceNewInstance', '-CleanOnly', 'build-beta-client-installer.ps1', 'fugu-voxy-sodium094-compat', 'fabric_loader_dependencies.json', 'voxy-config.json']) {
      assert.ok(readme.includes(kw), `README-ja missing keyword: ${kw}`);
    }
    const licenses = fs.readFileSync(path.join(BETA_DIR, 'LICENSES.txt'), 'utf8');
    for (const kw of ['Fugu Companion', 'Fabric Loader', 'Fabric API', 'Sodium', 'Voxy']) {
      assert.ok(licenses.includes(kw), `LICENSES missing keyword: ${kw}`);
    }
  });

  // ---------- Case 2: FuguBetaInstallerCore.ps1 units via probe ----------
  test('2. core semver parts', () => {
    const data = probeData();
    assert.equal(data.coreLoaded, true, `core dot-source failed: ${data.coreError ?? ''}`);
    const sp = data.semverParts || {};
    const grab = (r) => {
      if (!r || r.ok !== true) return null;
      const v = r.value;
      if (Array.isArray(v)) return v.map((x) => Number(x));
      const nums = String(v ?? '').match(/\d+/g);
      return nums ? nums.slice(0, 3).map(Number) : null;
    };
    const first = grab(sp.positional1) || grab(sp.named1);
    const second = grab(sp.positional2) || grab(sp.named2);
    assert.deepEqual(first, [1, 2, 3], `Get-SemverParts('1.2.3') = ${JSON.stringify(first)}`);
    assert.deepEqual(second, [0, 19, 3], `Get-SemverParts('0.19.3') = ${JSON.stringify(second)}`);
  });
  test('2. core Compare-Semver ordering', () => {
    const data = probeData();
    const convs = asArray(data.compare).filter((c) => c && !c.skipped);
    assert.ok(convs.length > 0, 'no callable Compare-Semver convention found');
    const numOf = (v) => {
      if (typeof v === 'number') return v;
      if (typeof v === 'boolean') return null;
      const n = Number(v);
      return Number.isFinite(n) && String(v).trim() !== '' ? n : null;
    };
    const ok = convs.some((c) => {
      const vals = asArray(c.values);
      if (vals.length !== 4) return false;
      const nums = vals.map(numOf);
      if (nums.every((n) => n !== null)) {
        return nums[0] > 0 && nums[1] < 0 && nums[2] === 0 && nums[3] < 0;
      }
      const bools = vals.map(toBoolLoose);
      const pats = [
        [true, false, false, false],
        [true, false, true, false],
        [false, true, false, true],
        [false, true, true, true]
      ];
      return pats.some((p) => bools.every((b, i) => b === p[i]));
    });
    assert.ok(ok, `Compare-Semver conventions did not show numeric ordering: ${JSON.stringify(convs).slice(0, 1200)}`);
  });
  test('2. core loader at-least and version extraction', () => {
    const data = probeData();
    const convs = asArray(data.loaderAtLeast).filter((c) => c && !c.skipped);
    const okPlain = convs.some((c) => patternsEqual(c.plain, [true, true, false, false]));
    const okPlainRev = convs.some((c) => c.name === 'positional' && patternsEqual(c.plain, [true, false, true, true]));
    const okVid = convs.some((c) => patternsEqual(c.versionId, [true, true, false]));
    const okVidRev = convs.some((c) => c.name === 'positional' && patternsEqual(c.versionId, [true, false, true]));
    assert.ok((okPlain || okPlainRev) && (okVid || okVidRev) || okPlain || okVid,
      `Test-FabricLoaderAtLeast matrix not satisfied (plain=${okPlain}/${okPlainRev} vid=${okVid}/${okVidRev})`);
    const attempts = asArray(data.loaderVersion);
    const hit = attempts.some((a) => {
      if (!a || a.ok !== true) return false;
      const v = Array.isArray(a.value) ? a.value.join(' ') : String(a.value ?? '');
      return v.trim() === '0.19.3' || /(^|\D)0\.19\.3(\D|$)/.test(v);
    });
    assert.ok(hit, `Get-FabricLoaderVersion never returned 0.19.3: ${JSON.stringify(attempts).slice(0, 1200)}`);
  });
  test('2. core Build-BetaJavaArgs new profile', () => {
    const data = probeData();
    const r = (data.javaArgs || {}).newEmpty;
    assert.ok(r && r.ok === true, `Build-BetaJavaArgs new failed: ${r ? r.error : 'no result'}`);
    const toks = javaTokens(r.value);
    assert.ok(toks.includes('-Xmx6G'), `-Xmx6G missing in: ${javaArgsString(r.value)}`);
    assert.ok(toks.includes('-XX:+UnlockExperimentalVMOptions'), `new-profile GC flags missing: ${javaArgsString(r.value)}`);
    assert.ok(toks.includes('-XX:+UseG1GC'), `new-profile G1GC flag missing: ${javaArgsString(r.value)}`);
    const r8 = (data.javaArgs || {}).memory8;
    assert.ok(r8 && r8.ok === true && javaTokens(r8.value).includes('-Xmx8G'), `MemoryGb=8 must yield -Xmx8G: ${JSON.stringify(r8)}`);
  });
  test('2. core Build-BetaJavaArgs replace Xmx, keep custom, drop oversized Xms', () => {
    const data = probeData();
    const rep = (data.javaArgs || {}).replace;
    assert.ok(rep && rep.ok === true, `replace case failed: ${rep ? rep.error : 'no result'}`);
    let toks = javaTokens(rep.value);
    assert.ok(toks.includes('-Xmx6G'), `old -Xmx4G must be replaced by -Xmx6G: ${javaArgsString(rep.value)}`);
    assert.ok(!toks.includes('-Xmx4G'), `stale -Xmx4G remains: ${javaArgsString(rep.value)}`);
    assert.ok(toks.includes('-Dfriend.custom=1'), `custom flag lost: ${javaArgsString(rep.value)}`);
    const over = (data.javaArgs || {}).xmsOver;
    assert.ok(over && over.ok === true, `xmsOver case failed: ${over ? over.error : 'no result'}`);
    toks = javaTokens(over.value);
    assert.ok(!toks.includes('-Xms8G'), `oversized -Xms8G must be removed: ${javaArgsString(over.value)}`);
    assert.ok(toks.includes('-Xmx6G') && toks.includes('-Dfriend.custom=1'), `xmsOver result wrong: ${javaArgsString(over.value)}`);
    const under = (data.javaArgs || {}).xmsUnder;
    assert.ok(under && under.ok === true, `xmsUnder case failed: ${under ? under.error : 'no result'}`);
    toks = javaTokens(under.value);
    assert.ok(toks.includes('-Xms2G'), `reasonable -Xms2G must be kept: ${javaArgsString(under.value)}`);
  });
  test('2. core servers.dat write/read/merge', () => {
    const data = probeData();
    const sv = data.servers || {};
    assert.ok(sv.write && sv.write.ok === true && sv.writtenExists === true, `Write-ServersDat failed: ${JSON.stringify(sv.write)}`);
    const written = parseServersDat(sv.writtenPath);
    assertServerSet(written, 'written servers.dat');
    assert.ok(sv.read && sv.read.ok === true, `Read-ServersDat failed: ${JSON.stringify(sv.read)}`);
    assertServerSet(normalizeServerList(sv.read.value), 'read servers.dat');
    let merged = null;
    if (sv.mergePure && sv.mergePure.ok === true) {
      merged = normalizeServerList(sv.mergePure.value);
    } else if (sv.mergeFile && sv.mergeFile.ok === true && fs.existsSync(sv.mergeFile.path)) {
      merged = parseServersDat(sv.mergeFile.path);
    }
    assert.ok(merged, `no working merge (pure or file): pure=${JSON.stringify(sv.mergePure)} file=${JSON.stringify(sv.mergeFile)}`);
    assertServerSet(merged, 'merged servers');
    assert.ok(merged.some((s) => s.ip === '192.0.2.10'), `existing other server lost in merge: ${JSON.stringify(merged)}`);
  });
  test('2. core servers.dat corrupt read fails (pure function)', () => {
    // Read-ServersDat is a pure function: a corrupt servers.dat must make it
    // fail (throw), not return servers and not create backups. Backing up a
    // corrupt servers.dat (.fugu-bak-*) and regenerating it is the installer
    // runtime's job, verified by the Case 6 runtime test below.
    const data = probeData();
    const corrupt = (data.servers || {}).corrupt || {};
    assert.equal(corrupt.readOk, false,
      `Read-ServersDat on a corrupt servers.dat must fail (readOk===false), got: ${JSON.stringify(corrupt)}`);
    assert.ok(normalizeServerList(corrupt.readValue).length === 0,
      `corrupt read must not return servers: ${JSON.stringify(corrupt.readValue)}`);
  });
  test('2. servers.dat empty IntArray/LongArray round-trip (Patrol A)', () => {
    // A server entry carrying empty customIntArray/customLongArray tags must
    // survive Read-ServersDat -> Write-ServersDat as still-empty arrays
    // (length 0, never inflated to [0]) with identical total byte length.
    const workDir = path.join(testRoot, 'nbt-roundtrip');
    fs.mkdirSync(workDir, { recursive: true });
    const inPath = path.join(workDir, 'in-servers.dat');
    const outPath = path.join(workDir, 'out-servers.dat');
    writeFileBytes(inPath, writeServersDatWithEmptyArrays([
      { name: 'Fugu Beta', ip: 'mc.knt5.com', acceptTextures: 1, customInts: [], customLongs: [] }
    ]));
    const inRaw = parseServersDatRawEntries(inPath);
    assert.equal(inRaw.length, 1, 'fixture servers.dat must hold one entry');
    assert.deepEqual(inRaw[0].customInts, [], 'fixture customInts must start empty');
    assert.deepEqual(inRaw[0].customLongs, [], 'fixture customLongs must start empty');
    const snippet = String.raw`
param([string]$CorePath = '', [string]$InPath = '', [string]$OutPath = '')
$ErrorActionPreference = 'Stop'
. $CorePath
$roundTripServers = @(Read-ServersDat $InPath)
Write-ServersDat $OutPath $roundTripServers
Write-Host '__B317_ROUNDTRIP_OK__'
`;
    const snippetPath = path.join(workDir, 'roundtrip.ps1');
    writeText(snippetPath, snippet);
    const res = runPsFile(snippetPath, ['-CorePath', CORE_PS, '-InPath', inPath, '-OutPath', outPath]);
    assertRunOk(res, 'servers.dat Read->Write round-trip');
    assert.ok(combined(res).includes('__B317_ROUNDTRIP_OK__'), `round-trip marker missing\n${shortText(combined(res), 1200)}`);
    assert.ok(fs.existsSync(outPath), 'round-tripped servers.dat was not written');
    assert.equal(fs.statSync(outPath).size, fs.statSync(inPath).size,
      `round-tripped byte length must match input (in=${fs.statSync(inPath).size} out=${fs.statSync(outPath).size})`);
    const outRaw = parseServersDatRawEntries(outPath);
    assert.equal(outRaw.length, 1, 'round-tripped servers.dat must hold one entry');
    assert.deepEqual(outRaw[0].customInts, [], `empty IntArray inflated on round-trip: ${JSON.stringify(outRaw[0].customInts)}`);
    assert.deepEqual(outRaw[0].customLongs, [], `empty LongArray inflated on round-trip: ${JSON.stringify(outRaw[0].customLongs)}`);
    assert.equal(outRaw[0].name, 'Fugu Beta', 'round-tripped server name changed');
    assert.equal(outRaw[0].ip, 'mc.knt5.com', 'round-tripped server ip changed');
  });
  test('2. core Get-JarModId', () => {
    const data = probeData();
    const jm = data.jarModId || {};
    assert.ok(jm.sodium && jm.sodium.ok === true && jm.sodium.value === 'sodium', `sodium jar modId wrong: ${JSON.stringify(jm.sodium)}`);
    assert.ok(jm.companion && jm.companion.ok === true && jm.companion.value === 'fugu-companion', `companion jar modId wrong: ${JSON.stringify(jm.companion)}`);
    for (const key of ['noFabric', 'missing']) {
      const r = jm[key];
      assert.ok(r, `Get-JarModId case ${key} missing from probe`);
      assert.ok(r.ok === false || r.value === null || r.value === '', `Get-JarModId ${key} must be empty/fail without throwing away the probe: ${JSON.stringify(r)}`);
    }
  });
  test('2. core Test-ConfirmYes matrix', () => {
    const data = probeData();
    const cy = data.confirmYes || {};
    const vals = asArray(cy.values).map(toBoolLoose);
    const expected = [true, true, true, true, true, true, false, false, false, true, false, false, false, false];
    assert.deepEqual(vals, expected, `confirm-yes matrix (y/yes/hai/spaced/YES/Y/empty/n/no/hai-space/true/1/yeah/yess): ${JSON.stringify(cy)}`);
    assert.ok(!(cy.nullOk === true && toBoolLoose(cy.nullValue) === true), 'Test-ConfirmYes($null) must be false');
  });

  test('2. java -version major detection under Stop + Continue localization (Patrol B)', () => {
    // PS 5.1 writes `java -version` to stderr; under
    // $ErrorActionPreference='Stop' that is a terminating/native error unless
    // the version probe localizes it to Continue first. Static part: the
    // installer probe function must set Continue before invoking -version.
    assert.ok(fs.existsSync(INSTALLER_PS), `installer script missing: ${INSTALLER_PS}`);
    const installerText = fs.readFileSync(INSTALLER_PS, 'utf8');
    const installerBlock = extractPsFunctionBlock(installerText, 'Get-JavaMajorVersion') || extractPsFunctionBlock(installerText, 'Get-JavaMajor');
    assert.ok(installerBlock, 'Install-FuguBetaClient.ps1 must define Get-JavaMajor/Get-JavaMajorVersion');
    const contMatch = installerBlock.match(/\$ErrorActionPreference\s*=\s*["']Continue["']/);
    const verIdx = installerBlock.indexOf('-version');
    assert.ok(contMatch && verIdx >= 0 && contMatch.index < verIdx,
      `Get-JavaMajor must localize $ErrorActionPreference="Continue" before java -version\n${shortText(installerBlock, 800)}`);
    const javaExe = 'C:\\fugu-work\\tools\\jdk-25\\bin\\java.exe';
    if (!fs.existsSync(javaExe)) {
      console.log('NOTE Patrol B java runtime check skipped: JDK25 java.exe not found');
      return;
    }
    const coreText = fs.readFileSync(CORE_PS, 'utf8');
    const coreFn = /function\s+Get-JavaMajorVersion\b/i.test(coreText)
      ? 'Get-JavaMajorVersion'
      : (/function\s+Get-JavaMajor\b/i.test(coreText) ? 'Get-JavaMajor' : '');
    const workDir = path.join(testRoot, 'java-major');
    fs.mkdirSync(workDir, { recursive: true });
    let funcName = coreFn;
    let funcFile = '';
    if (!coreFn) {
      const m = installerBlock.match(/function\s+(Get-JavaMajor\w*)/i);
      assert.ok(m, 'could not determine the installer java-probe function name');
      funcName = m[1];
      funcFile = path.join(workDir, 'java-func.ps1');
      writeText(funcFile, `${installerBlock}\n`);
    }
    const snippet = String.raw`
param([string]$CorePath = '', [string]$FuncFile = '', [string]$FuncName = '', [string]$JavaExe = '')
$ErrorActionPreference = 'Stop'
if ($CorePath) { . $CorePath }
if ($FuncFile) { . $FuncFile }
$detectedMajor = & $FuncName $JavaExe
Write-Host ('__JAVA_MAJOR__' + [string]$detectedMajor)
`;
    const snippetPath = path.join(workDir, 'java-major.ps1');
    writeText(snippetPath, snippet);
    const res = runPsFile(snippetPath, [
      '-CorePath', coreFn ? CORE_PS : '',
      '-FuncFile', funcFile,
      '-FuncName', funcName,
      '-JavaExe', javaExe
    ]);
    assertRunOk(res, 'java major detection under Stop');
    const line = combined(res).split(/\r?\n/).find((l) => l.startsWith('__JAVA_MAJOR__'));
    assert.ok(line, `java major marker missing\n${shortText(combined(res), 1600)}`);
    assert.equal(line.slice('__JAVA_MAJOR__'.length).trim(), '25',
      `detected java major must be 25 under Stop, got line: ${line}`);
  });

  // ---------- Case 3: first install ----------
  test('3. first install exits 0 (existing Fabric profile + vanilla mods present)', () => {
    const pack = ensurePack();
    fixture3 = makeMinecraftFixture('first-install');
    const res = runInstaller(pack.packDir, fixture3.mcDir);
    fixture3.firstRun = res;
    assertRunOk(res, 'first install');
  });
  test('3. dedicated Fugu Beta profile created, existing Fabric not reused', () => {
    assert.ok(fixture3 && fixture3.firstRun, 'first-install context missing');
    assertRunOk(fixture3.firstRun, 'first install (prerequisite)');
    const pack = ensurePack();
    assertInstalled(fixture3.mcDir, expectedFromSyntheticPack(pack), { expectUpdateCheck: 'false' });
  });
  test('3. existing Fabric instance, vanilla mods and root files untouched', () => {
    assert.ok(fixture3, 'first-install context missing');
    assertExistingUntouched(fixture3);
  });
  test('3. all 12 mods and both configs placed with payload hashes', () => {
    assert.ok(fixture3, 'first-install context missing');
    const instanceDir = path.join(fixture3.mcDir, 'fugu-beta-client');
    const pack = ensurePack();
    const modsOnDisk = fs.readdirSync(path.join(instanceDir, 'mods')).filter((n) => n.toLowerCase().endsWith('.jar'));
    assert.equal(modsOnDisk.length, 12, `instance mods must hold the 12 payload jars, got: ${modsOnDisk.join(',')}`);
    assertInstalled(fixture3.mcDir, expectedFromSyntheticPack(pack), { expectUpdateCheck: 'false' });
  });

  // ---------- Case 4: update re-run ----------
  test('4. update preserves extra mod and user voxy-config', () => {
    assert.ok(fixture3, 'first-install context missing');
    const pack = ensurePack();
    const instanceDir = path.join(fixture3.mcDir, 'fugu-beta-client');
    const modsDir = path.join(instanceDir, 'mods');
    // friend extra mod
    const friendJar = path.join(modsDir, 'friend-extra.jar');
    writeSyntheticJar(friendJar, 'friend-extra', '9.9.9', 'friend-keep-me');
    updateState.friendSha = sha256File(friendJar);
    // user-modified voxy-config
    const voxyPath = path.join(instanceDir, 'config', 'voxy-config.json');
    const userVoxy = JSON.parse(fs.readFileSync(voxyPath, 'utf8'));
    userVoxy.enabled = false;
    userVoxy.userCustomVoxy = true;
    writeText(voxyPath, `${JSON.stringify(userVoxy, null, 2)}\n`);
    updateState.userVoxySha = sha256File(voxyPath);
    // stale fabric_loader_dependencies (must be backed up + synced)
    const depsPath = path.join(instanceDir, 'config', 'fabric_loader_dependencies.json');
    writeText(depsPath, '{"version":1,"stale":"old-dependencies"}\n');
    updateState.staleDepsSha = sha256File(depsPath);
    // servers.dat with an extra other server (Node-written standard NBT)
    writeFileBytes(path.join(instanceDir, 'servers.dat'), writeServersDatBuffer([
      { name: 'Other Server', ip: '192.0.2.10', acceptTextures: 0 },
      { name: 'Fugu Beta', ip: 'mc.knt5.com', acceptTextures: 1 }
    ]));
    // install.properties updateCheck=true must be preserved
    const propsPath = path.join(instanceDir, 'config', 'fugu-companion', 'install.properties');
    const propsText = fs.readFileSync(propsPath, 'utf8').replace(/updateCheck\s*=\s*false/, 'updateCheck=true');
    writeText(propsPath, propsText);
    // old managed sodium jar under a different filename
    for (const f of fs.readdirSync(modsDir)) {
      if (f.toLowerCase().startsWith('sodium')) fs.rmSync(path.join(modsDir, f), { force: true });
    }
    const oldSodium = path.join(modsDir, 'sodium-fabric-0.8.0+mc26.2.jar');
    writeSyntheticJar(oldSodium, 'sodium', '0.8.0+mc26.2', 'old-sodium');
    updateState.oldSodiumSha = sha256File(oldSodium);
    updateState.oldSodiumName = path.basename(oldSodium);
    // custom javaArgs in the beta profile
    const { file: profilesFile, doc } = readLauncherProfiles(fixture3.mcDir);
    doc.profiles['fugu-beta'].javaArgs = '-Xmx4G -Dfriend.custom=1 -XX:+UseG1GC';
    writeText(profilesFile, `${JSON.stringify(doc, null, 2)}\n`);
    // default update (no -OverwriteConfig)
    const res = runInstaller(pack.packDir, fixture3.mcDir);
    updateState.defaultRun = res;
    assertRunOk(res, 'default update');
    assert.equal(sha256File(friendJar), updateState.friendSha, 'friend-extra.jar must be preserved by default update');
    assert.equal(sha256File(voxyPath), updateState.userVoxySha, 'user voxy-config.json must be preserved without -OverwriteConfig');
  });
  test('4. update retires only managed old jar and places the new one', () => {
    assert.ok(updateState.defaultRun, 'default update context missing');
    assertRunOk(updateState.defaultRun, 'default update (prerequisite)');
    const pack = ensurePack();
    const instanceDir = path.join(fixture3.mcDir, 'fugu-beta-client');
    const modsDir = path.join(instanceDir, 'mods');
    const newSodium = path.join(modsDir, 'sodium-fabric-0.9.4+mc26.2.jar');
    assert.ok(fs.existsSync(newSodium), 'new sodium jar was not placed');
    assert.equal(sha256File(newSodium), pack.modsByFilename.get('sodium-fabric-0.9.4+mc26.2.jar').sha256, 'new sodium hash mismatch');
    assert.ok(!fs.existsSync(path.join(modsDir, updateState.oldSodiumName)), 'old sodium jar must leave mods root');
    const retired = findFileByContentHash(path.join(modsDir, '_removed'), updateState.oldSodiumSha);
    assert.ok(retired.length >= 1, 'old managed sodium jar must be retired under mods\\_removed with its old bytes');
  });
  test('4. update backs up stale fabric_loader_dependencies and syncs latest', () => {
    assert.ok(updateState.defaultRun, 'default update context missing');
    const pack = ensurePack();
    const instanceDir = path.join(fixture3.mcDir, 'fugu-beta-client');
    const depsPath = path.join(instanceDir, 'config', 'fabric_loader_dependencies.json');
    assert.equal(sha256File(depsPath), pack.depsSha256, 'fabric_loader_dependencies.json must be synced to payload');
    const backups = findFileByContentHash(instanceDir, updateState.staleDepsSha, depsPath);
    assert.ok(backups.length >= 1, 'stale fabric_loader_dependencies backup (old bytes) not found under the instance');
  });
  test('4. update keeps existing servers and avoids duplicates', () => {
    assert.ok(fixture3, 'first-install context missing');
    const servers = parseServersDat(path.join(fixture3.mcDir, 'fugu-beta-client', 'servers.dat'));
    assertServerSet(servers, 'after update servers.dat');
    assert.ok(servers.some((s) => s.ip === '192.0.2.10' && s.name === 'Other Server'), `other server lost: ${JSON.stringify(servers)}`);
  });
  test('4. update preserves install.properties updateCheck=true', () => {
    assert.ok(fixture3, 'first-install context missing');
    const props = parseInstallProperties(path.join(fixture3.mcDir, 'fugu-beta-client', 'config', 'fugu-companion', 'install.properties'));
    assert.equal(props.updateCheck, 'true', `existing updateCheck=true must be preserved, got: ${JSON.stringify(props)}`);
  });
  test('4. update keeps custom javaArgs and applies -Xmx6G', () => {
    assert.ok(fixture3, 'first-install context missing');
    const { doc } = readLauncherProfiles(fixture3.mcDir);
    const toks = javaArgTokens(doc.profiles['fugu-beta']);
    assert.ok(toks.includes('-Xmx6G'), `javaArgs must contain -Xmx6G: ${doc.profiles['fugu-beta'].javaArgs}`);
    assert.ok(!toks.includes('-Xmx4G'), `stale -Xmx4G remains: ${doc.profiles['fugu-beta'].javaArgs}`);
    assert.ok(toks.includes('-Dfriend.custom=1'), `custom javaArgs lost: ${doc.profiles['fugu-beta'].javaArgs}`);
  });
  test('4. -OverwriteConfig backs up and overwrites voxy-config', () => {
    assert.ok(fixture3 && updateState.userVoxySha, 'update context missing');
    const pack = ensurePack();
    const res = runInstaller(pack.packDir, fixture3.mcDir, ['-OverwriteConfig']);
    assertRunOk(res, 'overwrite-config update');
    const instanceDir = path.join(fixture3.mcDir, 'fugu-beta-client');
    const voxyPath = path.join(instanceDir, 'config', 'voxy-config.json');
    assert.equal(sha256File(voxyPath), pack.voxySha256, 'voxy-config must equal payload after -OverwriteConfig');
    const backups = findFileByContentHash(instanceDir, updateState.userVoxySha, voxyPath);
    assert.ok(backups.length >= 1, 'user voxy-config backup (old bytes) not found under the instance');
  });

  // ---------- Case 5: process confirmation ----------
  const procCases = [
    { label: 'empty-eof', input: '', args: [], shouldPass: false },
    { label: 'blank-line', input: '\n', args: [], shouldPass: false },
    { label: 'answer-n', input: 'n\n', args: [], shouldPass: false },
    { label: 'answer-y', input: 'y\n', args: [], shouldPass: true },
    { label: 'answer-hai', input: 'はい\n', args: [], shouldPass: true },
    { label: 'forceclose', input: '', args: ['-ForceClose'], shouldPass: true }
  ];
  for (const pc of procCases) {
    test(`5. processes=${pc.label} ${pc.shouldPass ? 'continues' : 'aborts without changes'}`, () => {
      const pack = ensurePack();
      const fx = makeMinecraftFixture(`proc-${pc.label}`);
      const before = snapshotTree(fx.mcDir);
      const res = runInstaller(pack.packDir, fx.mcDir, pc.args, {
        input: pc.input,
        processes: 'javaw,Minecraft'
      });
      if (pc.shouldPass) {
        assertRunOk(res, `process case ${pc.label}`);
        assert.ok(fs.existsSync(path.join(fx.mcDir, 'fugu-beta-client')), 'beta instance must exist after confirmed/forced run');
      } else {
        assertRunFail(res, `process case ${pc.label}`);
        assert.deepEqual(snapshotTree(fx.mcDir), before, 'aborted run must not change any fixture file');
      }
    });
  }

  // ---------- Case 6: tamper / rollback / pending resume ----------
  test('6. tampered payload jar aborts before placement', () => {
    const pack = ensurePack();
    const fx = makeMinecraftFixture('tamper');
    const tamperPackDir = path.join(testRoot, 'pack', 'tampered');
    copyDirRecursive(pack.packDir, tamperPackDir);
    const target = path.join(tamperPackDir, 'payload', 'mods', 'sodium-fabric-0.9.4+mc26.2.jar');
    const buf = fs.readFileSync(target);
    const idx = Math.min(100, buf.length - 1);
    buf[idx] = buf[idx] ^ 0xff;
    fs.writeFileSync(target, buf);
    const res = runInstaller(tamperPackDir, fx.mcDir, [], { input: 'y\n' });
    assertRunFail(res, 'tampered payload');
    const instanceDir = path.join(fx.mcDir, 'fugu-beta-client');
    const placed = path.join(instanceDir, 'mods', 'sodium-fabric-0.9.4+mc26.2.jar');
    assert.ok(!fs.existsSync(placed), 'tampered jar must not be placed into the instance');
    const stateFile = findInstallState(instanceDir);
    assert.ok(!stateHasComplete(stateFile), 'tampered run must not leave a complete install state');
  });
  test('6. empty fabricInstaller.sha256 in manifest fails closed before placement (Patrol B)', () => {
    const pack = ensurePack();
    const fx = makeMinecraftFixture('empty-fi-sha');
    const emptyShaPackDir = path.join(testRoot, 'pack', 'empty-fi-sha');
    copyDirRecursive(pack.packDir, emptyShaPackDir);
    const manifestPath = path.join(emptyShaPackDir, 'beta-installer-manifest.json');
    const manifest = readJson(manifestPath);
    assert.ok(manifest.fabricInstaller, 'fixture manifest must carry fabricInstaller');
    manifest.fabricInstaller.sha256 = '';
    writeText(manifestPath, `${JSON.stringify(manifest, null, 2)}\n`);
    const res = runInstaller(emptyShaPackDir, fx.mcDir, [], { input: 'y\n' });
    assertRunFail(res, 'empty fabricInstaller.sha256');
    const instanceDir = path.join(fx.mcDir, 'fugu-beta-client');
    assert.ok(!fs.existsSync(path.join(instanceDir, 'mods', 'FuguCompanion-0.1.6-S9.jar')),
      'no payload mod may be placed when fabricInstaller.sha256 is empty (fail-closed before placement)');
    const stateFile = findInstallState(instanceDir);
    assert.ok(!stateHasComplete(stateFile), 'empty-sha run must not leave a complete install state');
  });
  test('6. failed copy rolls back retired old jar to its original place', () => {
    assert.ok(fixture3, 'first-install context missing');
    const pack = ensurePack();
    const instanceDir = path.join(fixture3.mcDir, 'fugu-beta-client');
    const modsDir = path.join(instanceDir, 'mods');
    const newSodium = path.join(modsDir, 'sodium-fabric-0.9.4+mc26.2.jar');
    fs.rmSync(newSodium, { force: true });
    const oldPath = path.join(modsDir, 'sodium-fabric-0.8.0+mc26.2.jar');
    writeSyntheticJar(oldPath, 'sodium', '0.8.0+mc26.2', 'rollback-old');
    updateState.rollbackOldSha = sha256File(oldPath);
    const res = runInstaller(pack.packDir, fixture3.mcDir, [], {
      input: 'y\n',
      failCopy: 'sodium-fabric-0.9.4+mc26.2.jar'
    });
    updateState.rollbackRun = res;
    assertRunFail(res, 'forced copy failure');
    assert.ok(fs.existsSync(oldPath), 'old sodium jar must be restored to mods root after rollback');
    assert.equal(sha256File(oldPath), updateState.rollbackOldSha, 'restored old sodium bytes changed');
  });
  test('6. pending install state resumes into the same instance', () => {
    assert.ok(fixture3 && updateState.rollbackRun, 'rollback context missing');
    const pack = ensurePack();
    const instanceDir = path.join(fixture3.mcDir, 'fugu-beta-client');
    // Force a pending marker on the existing state file when one is present:
    // replace the exact string "complete" with "profile_pending" (schema-agnostic).
    const stateFile = findInstallState(instanceDir);
    if (stateFile && fs.existsSync(stateFile)) {
      const text = fs.readFileSync(stateFile, 'utf8');
      if (text.includes('complete')) {
        writeText(stateFile, text.replace(/complete/g, 'profile_pending'));
      }
    }
    const res = runInstaller(pack.packDir, fixture3.mcDir, [], { input: 'y\n' });
    assertRunOk(res, 'pending resume');
    const numbered = fs.readdirSync(fixture3.mcDir).filter((n) => /^fugu-beta-client-\d+$/.test(n));
    assert.deepEqual(numbered, [], `resume must reuse fugu-beta-client, found numbered dirs: ${numbered.join(',')}`);
    assertInstalled(fixture3.mcDir, expectedFromSyntheticPack(pack), {});
  });
  test('6. corrupt servers.dat is backed up (.fugu-bak-*) and regenerated by installer', () => {
    // Runtime responsibility (not the pure Read-ServersDat core function):
    // a corrupt servers.dat in the beta instance must be backed up as
    // servers.dat.fugu-bak-<stamp> and regenerated with the beta servers.
    assert.ok(fixture3, 'first-install context missing');
    const pack = ensurePack();
    const instanceDir = path.join(fixture3.mcDir, 'fugu-beta-client');
    const serversPath = path.join(instanceDir, 'servers.dat');
    const corruptBytes = Buffer.from('garbage-not-nbt-corrupt-servers-dat\n', 'utf8');
    writeFileBytes(serversPath, corruptBytes);
    const corruptSha = sha256Buf(corruptBytes);
    const res = runInstaller(pack.packDir, fixture3.mcDir, [], { input: 'y\n' });
    assertRunOk(res, 'corrupt servers.dat runtime recovery');
    const backups = findFiles(instanceDir, (rel, full) => path.basename(full).includes('.fugu-bak-'));
    assert.ok(backups.length >= 1,
      `corrupt servers.dat must be backed up as .fugu-bak-*, instance files: ${walkFiles(instanceDir).map((f) => relSlash(instanceDir, f)).join(',')}`);
    assert.ok(backups.some((b) => sha256File(b) === corruptSha),
      `a .fugu-bak-* backup must preserve the corrupt bytes, backups: ${backups.join(',')}`);
    const regenerated = parseServersDat(serversPath);
    assertServerSet(regenerated, 'regenerated servers.dat');
    assertInstalled(fixture3.mcDir, expectedFromSyntheticPack(pack), {});
  });

  // ---------- Case 7: CleanOnly / WipeExtras / ForceNewInstance / invalid ----------
  test('7. -CleanOnly before any install exits 0 without process prompt', () => {
    const pack = ensurePack();
    const fx = makeMinecraftFixture('clean-before');
    const res = runInstaller(pack.packDir, fx.mcDir, ['-CleanOnly'], { input: '', processes: 'javaw,Minecraft' });
    assertRunOk(res, 'clean-only before install');
    assert.ok(!fs.existsSync(path.join(fx.mcDir, 'fugu-beta-client')), 'clean-only before install must not create an instance');
  });
  test('7. setup install for clean/wipe cases', () => {
    const pack = ensurePack();
    fixture7 = makeMinecraftFixture('clean-wipe');
    const res = runInstaller(pack.packDir, fixture7.mcDir);
    fixture7.firstRun = res;
    assertRunOk(res, 'clean/wipe setup install');
  });
  test('7. -CleanOnly retires old managed jar, keeps current 12 jars, extra mod, props, vanilla mods', () => {
    assert.ok(fixture7, 'clean/wipe fixture missing');
    const pack = ensurePack();
    const instanceDir = path.join(fixture7.mcDir, 'fugu-beta-client');
    const modsDir = path.join(instanceDir, 'mods');
    const friendJar = path.join(modsDir, 'friend-extra.jar');
    writeSyntheticJar(friendJar, 'friend-extra', '9.9.9', 'clean-keep-me');
    fixture7.friendSha = sha256File(friendJar);
    const oldCompanion = path.join(modsDir, 'FuguCompanion-0.1.0-S9.jar');
    writeSyntheticJar(oldCompanion, 'fugu-companion', '0.1.0-S9', 'old-companion');
    fixture7.oldCompanionSha = sha256File(oldCompanion);
    const propsPath = path.join(instanceDir, 'config', 'fugu-companion', 'install.properties');
    fixture7.propsSha = sha256File(propsPath);
    const res = runInstaller(pack.packDir, fixture7.mcDir, ['-CleanOnly'], { input: 'y\n' });
    assertRunOk(res, 'clean-only after install');
    assert.ok(!fs.existsSync(oldCompanion), 'old managed companion jar must leave mods root on -CleanOnly');
    const retired = findFileByContentHash(path.join(modsDir, '_removed'), fixture7.oldCompanionSha);
    assert.ok(retired.length >= 1, 'retired old managed jar not found under mods\\_removed');
    // -CleanOnly retires stale managed jars (the old companion above) but the
    // current 12 payload jars must remain in place with their correct hashes.
    for (const [filename, entry] of pack.modsByFilename) {
      const p = path.join(modsDir, filename);
      assert.ok(fs.existsSync(p), `current managed jar ${filename} must remain after -CleanOnly`);
      assert.equal(sha256File(p), entry.sha256, `current managed jar ${filename} hash changed by -CleanOnly`);
    }
    assert.ok(fs.existsSync(friendJar) && sha256File(friendJar) === fixture7.friendSha, 'friend-extra.jar must survive -CleanOnly');
    assert.equal(sha256File(propsPath), fixture7.propsSha, 'install.properties must be unchanged by -CleanOnly');
    assert.equal(sha256File(path.join(fixture7.mcDir, 'mods', 'vanilla-extra.jar')), fixture7.beforeVanillaSha, 'vanilla mods must be unchanged by -CleanOnly');
    assertExistingUntouched(fixture7);
  });
  test('7. -WipeExtras retires extra mods and re-places managed jars', () => {
    assert.ok(fixture7, 'clean/wipe fixture missing');
    const pack = ensurePack();
    const instanceDir = path.join(fixture7.mcDir, 'fugu-beta-client');
    const modsDir = path.join(instanceDir, 'mods');
    const res = runInstaller(pack.packDir, fixture7.mcDir, ['-WipeExtras'], { input: 'y\n' });
    assertRunOk(res, 'wipe-extras install');
    assert.ok(!fs.existsSync(path.join(modsDir, 'friend-extra.jar')), 'friend-extra.jar must be retired by -WipeExtras');
    const retired = findFileByContentHash(path.join(modsDir, '_removed'), fixture7.friendSha);
    assert.ok(retired.length >= 1, 'wiped extra jar not found under mods\\_removed');
    for (const [filename, entry] of pack.modsByFilename) {
      const p = path.join(modsDir, filename);
      assert.ok(fs.existsSync(p), `managed jar ${filename} must be re-placed after -WipeExtras`);
      assert.equal(sha256File(p), entry.sha256, `managed jar hash mismatch after wipe: ${filename}`);
    }
  });
  test('7. -CleanOnly with -ForceNewInstance is rejected', () => {
    assert.ok(fixture7, 'clean/wipe fixture missing');
    const pack = ensurePack();
    const res = runInstaller(pack.packDir, fixture7.mcDir, ['-CleanOnly', '-ForceNewInstance'], { input: 'y\n' });
    assertRunFail(res, '-CleanOnly -ForceNewInstance');
  });
  test('7. -MemoryGb 1 is rejected', () => {
    assert.ok(fixture7, 'clean/wipe fixture missing');
    const pack = ensurePack();
    const res = runInstaller(pack.packDir, fixture7.mcDir, ['-MemoryGb', '1'], { input: 'y\n' });
    assertRunFail(res, '-MemoryGb 1');
  });
  test('7. -MemoryGb 64 is rejected', () => {
    assert.ok(fixture7, 'clean/wipe fixture missing');
    const pack = ensurePack();
    const res = runInstaller(pack.packDir, fixture7.mcDir, ['-MemoryGb', '64'], { input: 'y\n' });
    assertRunFail(res, '-MemoryGb 64');
  });
  test('7. unknown installer argument is rejected', () => {
    assert.ok(fixture7, 'clean/wipe fixture missing');
    const pack = ensurePack();
    const res = runInstaller(pack.packDir, fixture7.mcDir, ['-B317Bogus'], { input: 'y\n' });
    assertRunFail(res, 'unknown argument');
  });
  test('7. -ForceNewInstance creates a numbered instance and profile', () => {
    assert.ok(fixture7, 'clean/wipe fixture missing');
    const pack = ensurePack();
    const { doc: beforeDoc } = readLauncherProfiles(fixture7.mcDir);
    const beforeIds = Object.keys(beforeDoc.profiles || {});
    const res = runInstaller(pack.packDir, fixture7.mcDir, ['-ForceNewInstance'], { input: 'y\n' });
    assertRunOk(res, '-ForceNewInstance install');
    const numberedDirs = fs.readdirSync(fixture7.mcDir).filter((n) => /^fugu-beta-client-\d+$/.test(n));
    assert.ok(numberedDirs.length >= 1, `numbered instance dir not created, mc entries: ${fs.readdirSync(fixture7.mcDir).join(',')}`);
    const { doc: afterDoc } = readLauncherProfiles(fixture7.mcDir);
    const afterIds = Object.keys(afterDoc.profiles || {});
    const newIds = afterIds.filter((id) => !beforeIds.includes(id));
    assert.ok(newIds.length >= 1, `no new launcher profile created (before=${beforeIds} after=${afterIds})`);
    const newProfile = afterDoc.profiles[newIds[0]];
    assert.ok(/^fugu-beta-\d+$/.test(newIds[0]) || /^Fugu Beta \d+$/.test(String(newProfile.name || '')), `new profile must be numbered, got id=${newIds[0]} name=${newProfile.name}`);
    const newInstanceMods = path.join(fixture7.mcDir, numberedDirs[0], 'mods');
    const jarCount = fs.readdirSync(newInstanceMods).filter((n) => n.toLowerCase().endsWith('.jar')).length;
    assert.ok(jarCount >= 12, `numbered instance must hold the managed mods, jars=${jarCount}`);
    assert.ok(fs.existsSync(path.join(fixture7.mcDir, 'fugu-beta-client')), 'original fugu-beta-client must remain');
  });

  // ---------- Case 8: build script refusal guards ----------
  const desktopDir = path.join(os.homedir(), 'Desktop');
  const refusalCases = [
    // Patrol D: production is checked both as the real Desktop folder and as
    // a simulated path; every real folder is snapshotted before/after.
    { label: 'production simulated C:\\fake\\26.2 - コピー', outDir: path.join('C:\\fake', '26.2 - コピー'), simulated: true },
    { label: 'production Desktop\\26.2 - コピー', outDir: path.join(desktopDir, '26.2 - コピー') },
    { label: 'slot-1 Desktop\\26.2', outDir: path.join(desktopDir, '26.2') },
    { label: 'distribution\\client-installer', outDir: CLIENT_INSTALLER_DIR, fullTree: true },
    { label: 'repository root', outDir: REPO_ROOT },
    { label: 'Desktop\\26.2 beta direct', outDir: path.join(desktopDir, '26.2 beta') }
  ];
  for (const rc of refusalCases) {
    test(`8. build refuses ${rc.label}`, () => {
      assert.ok(fs.existsSync(BUILD_PS), `build script missing: ${BUILD_PS}`);
      const existedBefore = fs.existsSync(rc.outDir);
      const before = rc.simulated
        ? { exists: existedBefore }
        : (rc.fullTree ? snapshotTree(rc.outDir) : snapshotTopLevel(rc.outDir));
      const res = runPsFile(BUILD_PS, ['-OutputDir', rc.outDir, '-SkipBuild', '-SkipDownload'], { timeoutMs: PS_TIMEOUT_MS });
      assertRunFail(res, `build refusal ${rc.label}`);
      assert.ok(combined(res).includes('REFUSAL'), `build refusal output must contain REFUSAL for ${rc.label}\n${shortText(combined(res), 1600)}`);
      if (rc.simulated) {
        assert.equal(fs.existsSync(rc.outDir), existedBefore, `simulated refused path must not be created: ${rc.outDir}`);
      } else if (rc.fullTree) {
        assert.deepEqual(snapshotTree(rc.outDir), before, 'distribution/client-installer changed during refused build');
      } else {
        // Patrol D: real protected folders must be byte-identical at the top
        // level (names/kinds/sizes/mtimes/hashes) after a refused build.
        assert.deepEqual(snapshotTopLevel(rc.outDir), before, `protected folder top level changed during refused build: ${rc.outDir}`);
      }
    });
  }
  test('8. -CleanOutputDir refuses junction to external temp, sentinel intact (Patrol C)', () => {
    assert.ok(fs.existsSync(BUILD_PS), `build script missing: ${BUILD_PS}`);
    const ext = makeExternalSentinelDir();
    const junctionPath = path.join(testRoot, 'case8-junction', 'eval-out');
    try {
      makeCmdJunction(junctionPath, ext.dir);
      const beforeExt = snapshotTree(ext.dir);
      const res = runPsFile(BUILD_PS, ['-OutputDir', junctionPath, '-CleanOutputDir', '-SkipBuild', '-SkipDownload'], { timeoutMs: BUILD_TIMEOUT_MS });
      assertRunFail(res, 'junction output with -CleanOutputDir');
      assert.ok(combined(res).includes('REFUSAL'), `junction output must be refused with REFUSAL\n${shortText(combined(res), 1600)}`);
      assert.deepEqual(snapshotTree(ext.dir), beforeExt, 'external sentinel folder changed through the output junction');
      assert.equal(sha256File(ext.sentinel), ext.sha256, 'external sentinel file bytes changed');
    } finally {
      removeJunctionLink(junctionPath);
      cleanupExternalSentinelDir(ext.dir);
    }
  });
  test('8. -CleanOutputDir refuses descendant junction inside output, sentinel intact (Patrol C)', () => {
    assert.ok(fs.existsSync(BUILD_PS), `build script missing: ${BUILD_PS}`);
    const ext = makeExternalSentinelDir();
    const outDir = path.join(testRoot, 'case8-junction-desc', 'out');
    const junctionPath = path.join(outDir, 'sub', 'link');
    try {
      fs.mkdirSync(path.join(outDir, 'sub'), { recursive: true });
      writeText(path.join(outDir, 'regular.txt'), 'regular output file\n');
      makeCmdJunction(junctionPath, ext.dir);
      const beforeExt = snapshotTree(ext.dir);
      const res = runPsFile(BUILD_PS, ['-OutputDir', outDir, '-CleanOutputDir', '-SkipBuild', '-SkipDownload'], { timeoutMs: BUILD_TIMEOUT_MS });
      assertRunFail(res, 'output containing a descendant junction with -CleanOutputDir');
      assert.ok(combined(res).includes('REFUSAL'), `output with a descendant junction must be refused with REFUSAL\n${shortText(combined(res), 1600)}`);
      assert.deepEqual(snapshotTree(ext.dir), beforeExt, 'external sentinel folder changed through a descendant junction');
      assert.equal(sha256File(ext.sentinel), ext.sha256, 'external sentinel file bytes changed');
    } finally {
      removeJunctionLink(junctionPath);
      cleanupExternalSentinelDir(ext.dir);
    }
  });

  // ---------- Case 9: real build -> expand -> runtime E2E ----------
  testOrSkip('9. real build produces zip+sha256, expands to 9 templates + 12 jars + 2 configs', () => {
    clientInstallerBefore = snapshotTree(CLIENT_INSTALLER_DIR);
    assert.ok(fs.existsSync(BUILD_PS), `build script missing: ${BUILD_PS}`);
    const outDir = path.join(testRoot, 'build-e2e', 'out');
    const companionJar = findCompanionJar();
    const args = ['-OutputDir', outDir];
    if (companionJar) args.push('-SkipBuild');
    const res = runPsFile(BUILD_PS, args, { timeoutMs: BUILD_TIMEOUT_MS });
    assertRunOk(res, `real build (companion prebuilt=${companionJar || 'no - building'})`);
    const zipPath = path.join(outDir, 'FuguBetaInstaller.zip');
    assert.ok(fs.existsSync(zipPath), `built zip missing: ${zipPath}`);
    const shaPath = `${zipPath}.sha256`;
    assert.ok(fs.existsSync(shaPath), `zip sha256 file missing: ${shaPath}`);
    const shaText = fs.readFileSync(shaPath, 'utf8');
    const m = shaText.match(/[0-9a-f]{64}/i);
    assert.ok(m, `no sha256 hash in ${shaPath}: ${shortText(shaText, 200)}`);
    assert.equal(m[0].toLowerCase(), sha256File(zipPath), 'FuguBetaInstaller.zip.sha256 does not match the zip');
    const expandDir = path.join(testRoot, 'build-e2e', 'expanded');
    expandZip(zipPath, expandDir);
    const installerHits = findFiles(expandDir, (rel, full) => path.basename(full) === 'Install-FuguBetaClient.ps1');
    assert.ok(installerHits.length >= 1, 'expanded zip has no Install-FuguBetaClient.ps1');
    installerHits.sort((a, b) => a.length - b.length);
    const packRoot = path.dirname(installerHits[0]);
    for (const name of REQUIRED_TEMPLATES) {
      assert.ok(fs.existsSync(path.join(packRoot, name)), `expanded pack missing template: ${name} (packRoot=${packRoot})`);
    }
    const modsDir = path.join(packRoot, 'payload', 'mods');
    assert.ok(fs.existsSync(modsDir), `expanded pack missing payload/mods: ${modsDir}`);
    const jarNames = fs.readdirSync(modsDir).filter((n) => n.toLowerCase().endsWith('.jar'));
    assert.equal(jarNames.length, 12, `expanded payload must hold 12 jars, got ${jarNames.length}: ${jarNames.join(',')}`);
    for (const wantName of MODS12.map((x) => x.filename).filter((n) => !n.startsWith('FuguCompanion-'))) {
      assert.ok(jarNames.includes(wantName), `expanded payload missing jar: ${wantName}`);
    }
    assert.ok(jarNames.some((n) => n.startsWith('FuguCompanion-')), 'expanded payload missing FuguCompanion jar');
    assert.ok(fs.existsSync(path.join(packRoot, 'payload', 'config', 'fabric_loader_dependencies.json')), 'expanded payload missing fabric_loader_dependencies.json');
    assert.ok(fs.existsSync(path.join(packRoot, 'payload', 'config', 'voxy-config.json')), 'expanded payload missing voxy-config.json');
    const manifest = readJson(path.join(packRoot, 'beta-installer-manifest.json'));
    assert.equal(manifest.schemaVersion, 1, 'manifest schemaVersion');
    assert.equal(manifest.batch, 'B-317', 'manifest batch');
    assert.equal(manifest.packChannel, 'beta', 'manifest packChannel');
    assert.equal(manifest.profileName, 'Fugu Beta', 'manifest profileName');
    assert.equal(manifest.profileId, 'fugu-beta', 'manifest profileId');
    assert.equal(manifest.instanceFolder, 'fugu-beta-client', 'manifest instanceFolder');
    assert.equal(Number(manifest.memoryGb), 6, 'manifest memoryGb must default to 6');
    assert.equal((manifest.mods || []).length, 12, 'manifest mods must list 12 entries');
    assert.equal((manifest.configs || []).length, 2, 'manifest configs must list 2 entries');
    assertServerSet((manifest.servers || []).map((s) => ({ name: String(s.name), ip: String(s.ip), acceptTextures: Number(s.acceptTextures) })), 'manifest servers');
    const installerEntry = path.join(packRoot, String(manifest.fabricInstaller.payloadRelPath).replace(/\//g, path.sep));
    assert.ok(fs.existsSync(installerEntry), `fabric installer jar from manifest missing: ${installerEntry}`);
    buildCtx = { outDir, zipPath, expandDir, packRoot, manifest, companionJar };
  });
  testOrSkip('9. expanded real pack installs into a synthetic .minecraft', () => {
    assert.ok(buildCtx, 'build context missing (previous case 9 test failed)');
    const fx = makeMinecraftFixture('build-e2e-runtime');
    const res = runInstaller(buildCtx.packRoot, fx.mcDir);
    assertRunOk(res, 'expanded-pack runtime install');
    assertInstalled(fx.mcDir, expectedFromManifest(buildCtx.manifest), { expectUpdateCheck: 'false' });
    assertExistingUntouched(fx);
  });
  testOrSkip('9. distribution/client-installer is byte-identical after the real build', () => {
    assert.ok(clientInstallerBefore, 'client-installer baseline snapshot missing');
    const after = snapshotTree(CLIENT_INSTALLER_DIR);
    assert.deepEqual(after, clientInstallerBefore, 'distribution/client-installer changed during build E2E');
  });
}

function initRoot() {
  fs.mkdirSync(TEMP_BASE, { recursive: true });
  const unique = `${process.pid}-${Date.now().toString(36)}-${crypto.randomBytes(4).toString('hex')}`;
  testRoot = path.join(TEMP_BASE, `test-b317-${unique}`);
  assert.ok(isStrictlyUnder(testRoot, TEMP_BASE), `test root escaped temp base: ${testRoot}`);
  assert.ok(path.basename(testRoot).startsWith('test-b317-'), `test root name must start with test-b317-: ${testRoot}`);
  fs.mkdirSync(testRoot, { recursive: true });
  console.log(`B-317 test root: ${testRoot}`);
}
function safeRemoveRoot() {
  try {
    if (!testRoot) return;
    if (!isStrictlyUnder(testRoot, TEMP_BASE)) return;
    if (!path.basename(testRoot).startsWith('test-b317-')) return;
    if (fs.existsSync(testRoot)) fs.rmSync(testRoot, { recursive: true, force: true });
  } catch (err) {
    console.log(`WARN cleanup failed for ${testRoot}: ${err && err.message ? err.message : err}`);
  }
}

let fatalError = null;
try {
  initRoot();
  runAllTests();
} catch (err) {
  fatalError = err;
  console.log(`FAIL harness: ${shortText(err && err.stack ? err.stack : err, 1600)}`);
} finally {
  safeRemoveRoot();
}
if (fatalError) {
  results.push({ name: 'harness fatal error', pass: false, skipped: false });
}
const passed = results.filter((r) => r.pass && !r.skipped).length;
const failed = results.filter((r) => !r.pass && !r.skipped).length;
const skippedCount = results.filter((r) => r.skipped).length;
const total = passed + failed;
console.log(`PASS ${passed}/${total}${skippedCount > 0 ? ` (skipped ${skippedCount})` : ''}`);
process.exitCode = failed > 0 ? 1 : 0;
