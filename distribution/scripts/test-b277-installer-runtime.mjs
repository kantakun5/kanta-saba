import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const REAL_CI = path.join(__dirname, '..', 'client-installer');
const PS_TIMEOUT_MS = 90000;

function chooseTempParent() {
  const candidates = [
    process.env.FUGU_TEST_TEMP,
    'C:\\Users\\12100f\\AppData\\Local\\Temp\\opencode',
    os.tmpdir()
  ].filter(Boolean);
  for (const c of candidates) {
    try {
      if (fs.existsSync(c) && fs.statSync(c).isDirectory()) return c;
    } catch { /* fall through */ }
  }
  return os.tmpdir();
}
const TEMP_PARENT = chooseTempParent();

function sha256Buf(buf) {
  return crypto.createHash('sha256').update(buf).digest('hex').toLowerCase();
}
function sha256File(p) {
  return sha256Buf(fs.readFileSync(p));
}
function writeFile(p, content) {
  fs.mkdirSync(path.dirname(p), { recursive: true });
  fs.writeFileSync(p, content);
}
function readJson(p) {
  return JSON.parse(fs.readFileSync(p, 'utf8'));
}
function combined(res) {
  return `${res.stdout ?? ''}\n${res.stderr ?? ''}`;
}
function parseLastJson(text) {
  const lines = String(text).split(/\r?\n/).map((s) => s.trim()).filter(Boolean);
  for (let i = lines.length - 1; i >= 0; i--) {
    if (lines[i].startsWith('{') && lines[i].endsWith('}')) {
      try { return JSON.parse(lines[i]); } catch { continue; }
    }
  }
  assert.fail(`no JSON line found in output:\n${text}`);
}

// ---- minimal stored ZIP writer (for synthetic mod jars) ----
const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
    table[n] = c >>> 0;
  }
  return table;
})();
function crc32(buf) {
  let c = 0xffffffff;
  for (const b of buf) c = CRC_TABLE[(c ^ b) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}
function createStoredZip(entries) {
  const chunks = [];
  const central = [];
  let offset = 0;
  for (const { name, data } of entries) {
    const nameBuf = Buffer.from(name, 'utf8');
    const crc = crc32(data);
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt16LE(0x0800, 6); // UTF-8 filename flag
    local.writeUInt16LE(0, 8); // stored
    local.writeUInt16LE(0, 10);
    local.writeUInt16LE(0x21, 12); // 1980-01-01
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(nameBuf.length, 26);
    local.writeUInt16LE(0, 28);
    chunks.push(local, nameBuf, data);
    const cen = Buffer.alloc(46);
    cen.writeUInt32LE(0x02014b50, 0);
    cen.writeUInt16LE(20, 4);
    cen.writeUInt16LE(20, 6);
    cen.writeUInt16LE(0x0800, 8);
    cen.writeUInt16LE(0, 10);
    cen.writeUInt16LE(0, 12);
    cen.writeUInt16LE(0x21, 14);
    cen.writeUInt32LE(crc, 16);
    cen.writeUInt32LE(data.length, 20);
    cen.writeUInt32LE(data.length, 24);
    cen.writeUInt16LE(nameBuf.length, 28);
    cen.writeUInt32LE(offset, 42);
    central.push(Buffer.concat([cen, nameBuf]));
    offset += 30 + nameBuf.length + data.length;
  }
  const centralBuf = Buffer.concat(central);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0);
  end.writeUInt16LE(entries.length, 8);
  end.writeUInt16LE(entries.length, 10);
  end.writeUInt32LE(centralBuf.length, 12);
  end.writeUInt32LE(offset, 16);
  return Buffer.concat([...chunks, centralBuf, end]);
}
function makeJarBytes(modId, marker) {
  if (modId === null || modId === undefined) return Buffer.from(String(marker), 'utf8');
  const fabricModJson = JSON.stringify({
    schemaVersion: 1,
    id: modId,
    name: marker,
    version: '1.0.0-test',
    environment: 'client'
  }, null, 2) + '\n';
  return createStoredZip([
    { name: 'fabric.mod.json', data: Buffer.from(fabricModJson, 'utf8') },
    { name: 'data.txt', data: Buffer.from(String(marker), 'utf8') }
  ]);
}
function writeModJar(p, modId, marker) {
  writeFile(p, makeJarBytes(modId, marker));
  return p;
}

// ---- minimal servers.dat writer/parser (independent of the PS implementation) ----
function nbtString(s) {
  const b = Buffer.from(String(s), 'utf8');
  const head = Buffer.alloc(2);
  head.writeUInt16BE(b.length, 0);
  return Buffer.concat([head, b]);
}
function writeServersDatNode(filePath, servers) {
  const chunks = [];
  chunks.push(Buffer.from([10]));
  chunks.push(nbtString(''));
  chunks.push(Buffer.from([9]));
  chunks.push(nbtString('servers'));
  chunks.push(Buffer.from([10]));
  const count = Buffer.alloc(4);
  count.writeInt32BE(servers.length, 0);
  chunks.push(count);
  for (const sv of servers) {
    chunks.push(Buffer.from([8])); chunks.push(nbtString('name')); chunks.push(nbtString(sv.name));
    chunks.push(Buffer.from([8])); chunks.push(nbtString('ip')); chunks.push(nbtString(sv.ip));
    chunks.push(Buffer.from([1])); chunks.push(nbtString('acceptTextures')); chunks.push(Buffer.from([sv.acceptTextures ?? 1]));
    chunks.push(Buffer.from([0]));
  }
  chunks.push(Buffer.from([0]));
  writeFile(filePath, Buffer.concat(chunks));
}
function readServersDatNode(filePath) {
  const buf = fs.readFileSync(filePath);
  let pos = 0;
  const u8 = () => buf[pos++];
  const u16 = () => { const v = buf.readUInt16BE(pos); pos += 2; return v; };
  const i32 = () => { const v = buf.readInt32BE(pos); pos += 4; return v; };
  const readStr = () => { const len = u16(); const s = buf.toString('utf8', pos, pos + len); pos += len; return s; };
  function skipValue(type) {
    if (type === 1) pos += 1;
    else if (type === 2) pos += 2;
    else if (type === 3 || type === 5) pos += 4;
    else if (type === 4 || type === 6) pos += 8;
    else if (type === 7) { const len = i32(); pos += len; }
    else if (type === 8) readStr();
    else if (type === 9) {
      const elem = u8(); const count = i32();
      for (let i = 0; i < count; i++) skipValue(elem);
    } else if (type === 10) {
      for (;;) { const t = u8(); if (t === 0) break; readStr(); skipValue(t); }
    } else if (type === 11) { const len = i32(); pos += len * 4; }
    else if (type === 12) { const len = i32(); pos += len * 8; }
    else throw new Error(`unsupported NBT type ${type} at ${pos}`);
  }
  function readCompound() {
    const out = {};
    for (;;) {
      const t = u8();
      if (t === 0) break;
      const name = readStr();
      if (t === 8) out[name] = readStr();
      else if (t === 1) out[name] = u8();
      else { skipValue(t); out[name] = undefined; }
    }
    return out;
  }
  const rootType = u8();
  assert.equal(rootType, 10, 'servers.dat root must be a compound');
  readStr();
  const servers = [];
  for (;;) {
    const t = u8();
    if (t === 0) break;
    const name = readStr();
    if (name === 'servers' && t === 9) {
      const elem = u8();
      const count = i32();
      assert.equal(elem, 10, 'servers list element type must be compound');
      for (let i = 0; i < count; i++) {
        const entry = readCompound();
        servers.push({ name: entry.name ?? '', ip: entry.ip ?? '', acceptTextures: entry.acceptTextures ?? 1 });
      }
    } else {
      skipValue(t);
    }
  }
  return servers;
}

// ---- filesystem helpers ----
function snapshotTree(rootDir) {
  const out = [];
  function walk(dir) {
    for (const name of fs.readdirSync(dir).sort()) {
      const full = path.join(dir, name);
      const st = fs.statSync(full);
      if (st.isDirectory()) walk(full);
      else out.push({ rel: path.relative(rootDir, full).replace(/\\/g, '/'), sha256: sha256File(full) });
    }
  }
  if (fs.existsSync(rootDir)) walk(rootDir);
  out.sort((a, b) => (a.rel < b.rel ? -1 : 1));
  return out;
}
function findFilesByName(rootDir, fileName) {
  const out = [];
  function walk(dir) {
    if (!fs.existsSync(dir)) return;
    for (const name of fs.readdirSync(dir)) {
      const full = path.join(dir, name);
      if (fs.statSync(full).isDirectory()) walk(full);
      else if (name === fileName) out.push(full);
    }
  }
  walk(rootDir);
  return out.sort();
}
function filesWithPrefix(dir, prefix) {
  if (!fs.existsSync(dir)) return [];
  return fs.readdirSync(dir).filter((n) => n.startsWith(prefix)).sort();
}

// ---- fixture installer (copy of the real templates + synthetic payload) ----
function makeInstallerFixture(installerDir) {
  fs.mkdirSync(installerDir, { recursive: true });
  for (const name of ['Install-FuguClient.ps1', 'FuguInstallerCore.ps1', 'Install.bat', 'Clean-Mods.bat', 'messages.ja.json']) {
    const src = path.join(REAL_CI, name);
    assert.ok(fs.existsSync(src), `real installer template missing: ${src}`);
    fs.copyFileSync(src, path.join(installerDir, name));
  }
  const apiName = 'fabric-api-9.9.9-test.jar';
  const compName = 'FuguCompanion-9.9.9-test.jar';
  const apiBytes = makeJarBytes('fabric-api', 'payload-api-new');
  const compBytes = makeJarBytes('fugu-companion', 'payload-companion-new');
  const installerBytes = Buffer.from('synthetic-fabric-installer-jar-bytes');
  writeFile(path.join(installerDir, 'payload', 'mods', apiName), apiBytes);
  writeFile(path.join(installerDir, 'payload', 'mods', compName), compBytes);
  writeFile(path.join(installerDir, 'payload', 'fabric-installer.jar'), installerBytes);
  const manifest = {
    schemaVersion: 1,
    packName: 'Fugu',
    packVersion: '0.1.0-S9',
    installerVersion: '9.9.9',
    channelUrl: 'https://example.invalid/client/latest.json',
    pageUrl: 'https://example.invalid/fugu#install',
    profileName: 'Fugu',
    profileId: 'fugu',
    instanceFolder: 'fugu-client',
    minecraft: '26.2',
    fabricLoader: '0.19.3',
    fabricVersionId: 'fabric-loader-0.19.3-26.2',
    javaMinimum: 25,
    clientContractId: 'cc-s0-s3-v1',
    fabricApi: { version: '9.9.9', filename: apiName, sha256: sha256Buf(apiBytes), license: 'Apache-2.0' },
    fabricInstaller: { version: '1.1.2', jarSha256: sha256Buf(installerBytes), license: 'Apache-2.0' },
    companion: { filename: compName, sha256: sha256Buf(compBytes), license: 'All-Rights-Reserved' },
    servers: [
      { name: 'Fugu', ip: '127.0.0.1', acceptTextures: 1 },
      { name: 'Fugu LAN', ip: '192.168.11.10', acceptTextures: 1 }
    ]
  };
  writeFile(path.join(installerDir, 'installer-manifest.json'), JSON.stringify(manifest, null, 2) + '\n');
  return {
    dir: installerDir,
    apiName,
    compName,
    apiSha: sha256Buf(apiBytes),
    compSha: sha256Buf(compBytes),
    manifest
  };
}

function placeFabricVersion(mcDir, loader = '0.19.3', mc = '26.2') {
  const id = `fabric-loader-${loader}-${mc}`;
  writeFile(path.join(mcDir, 'versions', id, `${id}.json`), JSON.stringify({ id, libraries: [] }, null, 2) + '\n');
  return id;
}
function writeProfiles(mcDir, profiles, selected = '') {
  writeFile(path.join(mcDir, 'launcher_profiles.json'),
    JSON.stringify({ profiles, ...(selected ? { selectedProfile: selected } : {}) }, null, 2) + '\n');
}

function makeScenario(root, slug) {
  const dir = path.join(root, slug);
  fs.mkdirSync(dir, { recursive: true });
  const fx = makeInstallerFixture(path.join(dir, 'installer'));
  const mcDir = path.join(dir, 'minecraft');
  const localAppData = path.join(dir, 'LocalAppData');
  const appData = path.join(dir, 'Roaming');
  const tempPs = path.join(dir, 'tmp');
  for (const d of [mcDir, localAppData, appData, tempPs]) fs.mkdirSync(d, { recursive: true });
  const busyFile = path.join(dir, 'busy.json');
  writeFile(busyFile, '[]\n');
  const baseEnv = {
    ...process.env,
    APPDATA: appData,
    LOCALAPPDATA: localAppData,
    TEMP: tempPs,
    TMP: tempPs,
    FUGU_INSTALLER_TEST_MODE: '1',
    FUGU_INSTALLER_TEST_BUSY_PROCESSES_FILE: busyFile
  };
  delete baseEnv.FUGU_OP_LOCK_TOKEN;
  function runInstaller(args = [], input = '', extraEnv = {}) {
    const res = spawnSync('powershell.exe', [
      '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', path.join(fx.dir, 'Install-FuguClient.ps1'),
      '-MinecraftDir', mcDir, '-SkipLauncherOpen', '-SkipDesktopShortcut', ...args
    ], { encoding: 'utf8', timeout: PS_TIMEOUT_MS, env: { ...baseEnv, ...extraEnv }, input });
    assert.ok(!res.error, `installer spawn failed: ${res.error?.message ?? ''}\n${combined(res)}`);
    return res;
  }
  function runCore(code, extraEnv = {}) {
    const scriptPath = path.join(dir, 'core-test.ps1');
    writeFile(scriptPath,
      '$ErrorActionPreference = "Stop"\n. $env:FUGU_CORE_PATH\n' + code + '\n');
    const res = spawnSync('powershell.exe', [
      '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', scriptPath
    ], { encoding: 'utf8', timeout: PS_TIMEOUT_MS, env: { ...baseEnv, FUGU_CORE_PATH: path.join(fx.dir, 'FuguInstallerCore.ps1'), ...extraEnv } });
    assert.ok(!res.error, `core spawn failed: ${res.error?.message ?? ''}`);
    return res;
  }
  return {
    dir, fx, mcDir, localAppData, appData, busyFile, baseEnv, runInstaller, runCore,
    setBusy(entries) { writeFile(busyFile, JSON.stringify(entries) + '\n'); },
    logDir() { return path.join(localAppData, 'FuguClient', 'logs'); }
  };
}

function assertFileSha(p, expectedSha, label) {
  assert.ok(fs.existsSync(p), `${label}: file missing: ${p}`);
  assert.equal(sha256File(p), expectedSha, `${label}: sha256 mismatch for ${p}`);
}
function assertRemovedContains(modsDir, fileName, expectedSha, label) {
  const removedRoot = path.join(modsDir, '_removed');
  const hits = findFilesByName(removedRoot, fileName);
  assert.ok(hits.length >= 1, `${label}: expected ${fileName} under ${removedRoot}, found none`);
  assert.ok(
    hits.some((h) => sha256File(h) === expectedSha),
    `${label}: no backed-up ${fileName} with expected sha under ${removedRoot} (hits: ${hits.join(', ')})`
  );
}

function runTests() {
  fs.mkdirSync(TEMP_PARENT, { recursive: true });
  const root = fs.mkdtempSync(path.join(TEMP_PARENT, 'fugu-b277-runtime-'));
  let passed = 0;
  function test(name, fn) {
    try {
      fn();
    } catch (err) {
      console.error(`FAIL after ${passed} passed: ${name}`);
      throw err;
    }
    passed += 1;
    console.log(`PASS [${passed}]: ${name}`);
  }

  try {
    test('1. core: semver (+/- cut, bump) and Fabric Loader comparison', () => {
      const scn = makeScenario(root, 't01-semver');
      const res = scn.runCore(`
$o = [ordered]@{
  partsPlus = @(Get-SemverParts '1.2.3+45')
  partsRc = @(Get-SemverParts '1.2.3-rc1')
  bumpPlus = Bump-PatchVersion '1.2.3+45'
  bumpRc = Bump-PatchVersion '1.2.3-rc1'
  newerPlusEq = Test-SemverNewer '1.2.3+45' '1.2.3'
  newerPatch = Test-SemverNewer '1.2.4' '1.2.3+99'
  cmpEq = Compare-Semver '1.2.3+45' '1.2.3'
  loader = Get-FabricLoaderVersion 'fabric-loader-0.19.3-26.2' '26.2'
  loaderNoMc = Get-FabricLoaderVersion 'fabric-loader-0.19.3-26.2'
  atLeastEq = Test-FabricLoaderAtLeast 'fabric-loader-0.19.3-26.2' '0.19.3' '26.2'
  atLeastLow = Test-FabricLoaderAtLeast 'fabric-loader-0.18.9-26.2' '0.19.3' '26.2'
  atLeastHigh = Test-FabricLoaderAtLeast '0.20.0' '0.19.3'
}
Write-Output ($o | ConvertTo-Json -Compress)
`);
      assert.equal(res.status, 0, combined(res));
      const o = parseLastJson(res.stdout);
      assert.deepEqual(o.partsPlus, [1, 2, 3], '1.2.3+45 must parse as 1.2.3');
      assert.deepEqual(o.partsRc, [1, 2, 3], '1.2.3-rc1 must parse as 1.2.3');
      assert.equal(o.bumpPlus, '1.2.4', 'patch bump of 1.2.3+45 must be 1.2.4');
      assert.equal(o.bumpRc, '1.2.4', 'patch bump of 1.2.3-rc1 must be 1.2.4');
      assert.equal(o.newerPlusEq, false, '1.2.3+45 must not be newer than 1.2.3');
      assert.equal(o.newerPatch, true, '1.2.4 must be newer than 1.2.3+99');
      assert.equal(o.cmpEq, 0, '1.2.3+45 and 1.2.3 must compare equal');
      assert.equal(o.loader, '0.19.3');
      assert.equal(o.loaderNoMc, '0.19.3');
      assert.equal(o.atLeastEq, true, 'loader 0.19.3 must satisfy >= 0.19.3');
      assert.equal(o.atLeastLow, false, 'loader 0.18.9 must not satisfy >= 0.19.3');
      assert.equal(o.atLeastHigh, true, 'loader 0.20.0 must satisfy >= 0.19.3');
    });

    test('2. core: profile resolution (missing gameDir rejected, old-MC Fugu rejected + renumbered, CleanOnly Fugu-only, ForceNewInstance, pending resume)', () => {
      // 2a: explicit missing gameDir is rejected (never falls back to .minecraft)
      {
        const scn = makeScenario(root, 't02a-missing-gamedir');
        const missing = path.join(scn.dir, 'does-not-exist-xyz');
        writeProfiles(scn.mcDir, {
          other: { name: 'Other', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2', gameDir: missing }
        }, 'other');
        const res = scn.runCore(`
$prof = [pscustomobject]@{ gameDir = $env:FUGU_MISSING_GAMEDIR }
$gd = Resolve-ProfileGameDir $prof $env:FUGU_MC
$t = Resolve-FuguInstallTarget -MinecraftDir $env:FUGU_MC -MinecraftVersion '26.2' -PinnedVersionId 'fabric-loader-0.19.3-26.2' -FabricLoaderMinimum '0.19.3'
$o = [ordered]@{ resolvedGameDir = $gd; mode = $t.Mode; gameDir = $t.GameDir; isDedicated = $t.IsDedicated; hasTarget = $t.HasTarget }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_MISSING_GAMEDIR: missing, FUGU_MC: scn.mcDir });
        assert.equal(res.status, 0, combined(res));
        const o = parseLastJson(res.stdout);
        assert.equal(o.resolvedGameDir, null, 'explicit missing gameDir must resolve to null, not .minecraft');
        assert.equal(o.mode, 'dedicated', 'missing-gameDir Fabric profile must not be reused');
        assert.equal(o.gameDir, path.join(scn.mcDir, 'fugu-client'), 'fallback must be the dedicated folder');
        assert.equal(o.isDedicated, true);
      }
      // 2b: old-MC Fugu profile is not reused and not overwritten; a fresh unused id is numbered
      {
        const scn = makeScenario(root, 't02b-oldmc-fugu');
        const oldFolder = path.join(scn.mcDir, 'fugu-client');
        fs.mkdirSync(oldFolder, { recursive: true });
        writeProfiles(scn.mcDir, {
          fugu: { name: 'Fugu', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.1', gameDir: oldFolder }
        }, 'fugu');
        const profilesPath = path.join(scn.mcDir, 'launcher_profiles.json');
        const before = fs.readFileSync(profilesPath);
        const res = scn.runCore(`
$t = Resolve-FuguInstallTarget -MinecraftDir $env:FUGU_MC -MinecraftVersion '26.2' -PinnedVersionId 'fabric-loader-0.19.3-26.2' -FabricLoaderMinimum '0.19.3'
$o = [ordered]@{ mode = $t.Mode; gameDir = $t.GameDir; profileId = $t.ProfileId; profileName = $t.ProfileName; isNew = $t.IsNew }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_MC: scn.mcDir });
        assert.equal(res.status, 0, combined(res));
        const o = parseLastJson(res.stdout);
        assert.equal(o.mode, 'dedicated');
        assert.equal(o.profileId, 'fugu-2', 'old-MC Fugu profile id must not be reused/overwritten');
        assert.equal(o.profileName, 'Fugu 2');
        assert.equal(o.gameDir, path.join(scn.mcDir, 'fugu-client-2'));
        assert.equal(o.isNew, true);
        assert.ok(fs.readFileSync(profilesPath).equals(before), 'resolution must not modify launcher_profiles.json');
      }
      // 2c: CleanOnly with only a non-Fugu Fabric profile has no target
      {
        const scn = makeScenario(root, 't02c-cleanonly-other');
        const otherHome = path.join(scn.mcDir, 'other-home');
        fs.mkdirSync(otherHome, { recursive: true });
        writeProfiles(scn.mcDir, {
          other: { name: 'Other', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2', gameDir: otherHome }
        }, 'other');
        const res = scn.runCore(`
$t = Resolve-FuguInstallTarget -MinecraftDir $env:FUGU_MC -MinecraftVersion '26.2' -PinnedVersionId 'fabric-loader-0.19.3-26.2' -FabricLoaderMinimum '0.19.3' -CleanOnly $true
$o = [ordered]@{ mode = $t.Mode; hasTarget = $t.HasTarget; gameDir = $t.GameDir }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_MC: scn.mcDir });
        assert.equal(res.status, 0, combined(res));
        const o = parseLastJson(res.stdout);
        assert.equal(o.hasTarget, false, 'CleanOnly must not select a non-Fugu Fabric profile');
        assert.equal(o.mode, 'none');
      }
      // 2d: ForceNewInstance numbering, and pending state takes priority over existing Fabric
      {
        const scn = makeScenario(root, 't02d-force');
        const folder = path.join(scn.mcDir, 'fugu-client');
        fs.mkdirSync(folder, { recursive: true });
        writeProfiles(scn.mcDir, {
          fugu: { name: 'Fugu', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2', gameDir: folder }
        }, 'fugu');
        const res = scn.runCore(`
$t = Resolve-FuguInstallTarget -MinecraftDir $env:FUGU_MC -MinecraftVersion '26.2' -PinnedVersionId 'fabric-loader-0.19.3-26.2' -FabricLoaderMinimum '0.19.3' -ForceNewInstance $true
$o = [ordered]@{ mode = $t.Mode; gameDir = $t.GameDir; profileId = $t.ProfileId; profileName = $t.ProfileName; isNew = $t.IsNew }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_MC: scn.mcDir });
        assert.equal(res.status, 0, combined(res));
        const o = parseLastJson(res.stdout);
        assert.equal(o.profileId, 'fugu-2');
        assert.equal(o.profileName, 'Fugu 2');
        assert.equal(o.gameDir, path.join(scn.mcDir, 'fugu-client-2'));
        assert.equal(o.isNew, true);
      }
      {
        const scn = makeScenario(root, 't02e-pending');
        const otherHome = path.join(scn.mcDir, 'other-home');
        fs.mkdirSync(otherHome, { recursive: true });
        writeProfiles(scn.mcDir, {
          other: { name: 'Other', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2', gameDir: otherHome }
        }, 'other');
        const pendingFolder = path.join(scn.mcDir, 'fugu-client-2');
        fs.mkdirSync(pendingFolder, { recursive: true });
        const res1 = scn.runCore(`
$st = Set-FuguInstallState -GameDir $env:FUGU_PENDING_DIR -Status 'profile_pending' -ProfileId 'fugu-2' -ProfileName 'Fugu 2' -VersionId 'fabric-loader-0.19.3-26.2' -InstanceFolder 'fugu-client-2'
Write-Output ($st | ConvertTo-Json -Compress)
`, { FUGU_PENDING_DIR: pendingFolder });
        assert.equal(res1.status, 0, combined(res1));
        const res2 = scn.runCore(`
$t = Resolve-FuguInstallTarget -MinecraftDir $env:FUGU_MC -MinecraftVersion '26.2' -PinnedVersionId 'fabric-loader-0.19.3-26.2' -FabricLoaderMinimum '0.19.3'
$o = [ordered]@{ mode = $t.Mode; gameDir = $t.GameDir; profileId = $t.ProfileId; resumed = $t.Resumed }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_MC: scn.mcDir });
        assert.equal(res2.status, 0, combined(res2));
        const o = parseLastJson(res2.stdout);
        assert.equal(o.resumed, true, 'profile_pending must take priority over existing Fabric search');
        assert.equal(o.gameDir, pendingFolder);
        assert.equal(o.profileId, 'fugu-2');
        assert.equal(o.mode, 'dedicated');
      }
      // 2f: pending resume with an old Loader falls back to the pinned versionId
      {
        const scn = makeScenario(root, 't02f-pending-old-loader');
        const pendingFolder = path.join(scn.mcDir, 'fugu-client');
        fs.mkdirSync(pendingFolder, { recursive: true });
        const res1 = scn.runCore(`
$st = Set-FuguInstallState -GameDir $env:FUGU_PENDING_DIR -Status 'profile_pending' -ProfileId 'fugu' -ProfileName 'Fugu' -VersionId 'fabric-loader-0.18.0-26.2' -InstanceFolder 'fugu-client'
Write-Output ($st | ConvertTo-Json -Compress)
`, { FUGU_PENDING_DIR: pendingFolder });
        assert.equal(res1.status, 0, combined(res1));
        const res2 = scn.runCore(`
$t = Resolve-FuguInstallTarget -MinecraftDir $env:FUGU_MC -MinecraftVersion '26.2' -PinnedVersionId 'fabric-loader-0.19.3-26.2' -FabricLoaderMinimum '0.19.3'
$o = [ordered]@{ mode = $t.Mode; gameDir = $t.GameDir; versionId = $t.VersionId; resumed = $t.Resumed }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_MC: scn.mcDir });
        assert.equal(res2.status, 0, combined(res2));
        const o = parseLastJson(res2.stdout);
        assert.equal(o.resumed, true, 'an old-Loader pending folder must still be resumed');
        assert.equal(o.gameDir, pendingFolder);
        assert.equal(o.versionId, 'fabric-loader-0.19.3-26.2',
          'a pending versionId below the pinned Loader minimum must be replaced with the pinned versionId');
      }
      // 2g: ForceNewInstance on an empty environment uses the base names (index 1)
      {
        const scn = makeScenario(root, 't02g-force-empty');
        const res = scn.runCore(`
$t = Resolve-FuguInstallTarget -MinecraftDir $env:FUGU_MC -MinecraftVersion '26.2' -PinnedVersionId 'fabric-loader-0.19.3-26.2' -FabricLoaderMinimum '0.19.3' -ForceNewInstance $true
$o = [ordered]@{ folder = $t.InstanceFolder; profileId = $t.ProfileId; profileName = $t.ProfileName; gameDir = $t.GameDir }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_MC: scn.mcDir });
        assert.equal(res.status, 0, combined(res));
        const o = parseLastJson(res.stdout);
        assert.equal(o.folder, 'fugu-client', 'ForceNewInstance on an empty environment must start at index 1');
        assert.equal(o.profileId, 'fugu');
        assert.equal(o.profileName, 'Fugu');
        assert.equal(o.gameDir, path.join(scn.mcDir, 'fugu-client'));
      }
      // 2h: CleanOnly must not target the base folder while an old-MC Fugu profile exists
      {
        const scn = makeScenario(root, 't02h-clean-oldmc-base');
        const baseFolder = path.join(scn.mcDir, 'fugu-client');
        fs.mkdirSync(baseFolder, { recursive: true });
        writeProfiles(scn.mcDir, {
          fugu: { name: 'Fugu', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.1', gameDir: baseFolder }
        }, 'fugu');
        const res = scn.runCore(`
$t = Resolve-FuguInstallTarget -MinecraftDir $env:FUGU_MC -MinecraftVersion '26.2' -PinnedVersionId 'fabric-loader-0.19.3-26.2' -FabricLoaderMinimum '0.19.3' -CleanOnly $true
$o = [ordered]@{ mode = $t.Mode; hasTarget = $t.HasTarget }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_MC: scn.mcDir });
        assert.equal(res.status, 0, combined(res));
        const o = parseLastJson(res.stdout);
        assert.equal(o.hasTarget, false, 'CleanOnly must not adopt the base folder of an existing old-MC Fugu profile');
        assert.equal(o.mode, 'none');
      }
      // 2i: CleanOnly excludes a Fugu profile resolving to .minecraft itself; normal install keeps it
      {
        const scn = makeScenario(root, 't02i-clean-default-gamedir');
        writeProfiles(scn.mcDir, {
          fugu: { name: 'Fugu', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2' }
        }, 'fugu');
        const resClean = scn.runCore(`
$t = Resolve-FuguInstallTarget -MinecraftDir $env:FUGU_MC -MinecraftVersion '26.2' -PinnedVersionId 'fabric-loader-0.19.3-26.2' -FabricLoaderMinimum '0.19.3' -CleanOnly $true
$o = [ordered]@{ mode = $t.Mode; hasTarget = $t.HasTarget }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_MC: scn.mcDir });
        assert.equal(resClean.status, 0, combined(resClean));
        const oc = parseLastJson(resClean.stdout);
        assert.equal(oc.hasTarget, false, 'CleanOnly must exclude a Fugu profile whose gameDir is .minecraft itself');
        const resNormal = scn.runCore(`
$t = Resolve-FuguInstallTarget -MinecraftDir $env:FUGU_MC -MinecraftVersion '26.2' -PinnedVersionId 'fabric-loader-0.19.3-26.2' -FabricLoaderMinimum '0.19.3'
$o = [ordered]@{ mode = $t.Mode; gameDir = $t.GameDir }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_MC: scn.mcDir });
        assert.equal(resNormal.status, 0, combined(resNormal));
        const on = parseLastJson(resNormal.stdout);
        assert.equal(on.mode, 'dedicated', 'normal install must keep reusing the default-gameDir Fugu profile');
        assert.equal(on.gameDir, scn.mcDir);
      }
      // 2j: untrusted pending states are ignored (kind / folder / gameDir / profileId mismatches)
      {
        const trustVariants = [
          ['kind', () => ({ kind: 'other' })],
          ['folder', () => ({ instanceFolder: 'fugu-client-99' })],
          ['gamedir', (scn2) => ({ gameDir: path.join(scn2.mcDir, 'elsewhere') })],
          ['profileid', () => ({ profileId: 'evil' })]
        ];
        for (const [slug, makePatch] of trustVariants) {
          const scn = makeScenario(root, 't02j-trust-' + slug);
          const otherHome = path.join(scn.mcDir, 'other-home');
          fs.mkdirSync(otherHome, { recursive: true });
          writeProfiles(scn.mcDir, {
            other: { name: 'Other', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2', gameDir: otherHome }
          }, 'other');
          const pendingFolder = path.join(scn.mcDir, 'fugu-client-2');
          fs.mkdirSync(pendingFolder, { recursive: true });
          const state = {
            status: 'profile_pending',
            kind: 'dedicated',
            instanceFolder: 'fugu-client-2',
            gameDir: pendingFolder,
            profileId: 'fugu-2',
            profileName: 'Fugu 2',
            versionId: 'fabric-loader-0.19.3-26.2',
            ...makePatch(scn)
          };
          writeFile(path.join(pendingFolder, '.fugu-install-state.json'), JSON.stringify(state) + '\n');
          const res = scn.runCore(`
$t = Resolve-FuguInstallTarget -MinecraftDir $env:FUGU_MC -MinecraftVersion '26.2' -PinnedVersionId 'fabric-loader-0.19.3-26.2' -FabricLoaderMinimum '0.19.3'
$o = [ordered]@{ mode = $t.Mode; gameDir = $t.GameDir; resumed = $t.Resumed }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_MC: scn.mcDir });
          assert.equal(res.status, 0, combined(res));
          const o = parseLastJson(res.stdout);
          assert.equal(o.resumed, false, `pending state with mismatched ${slug} must be ignored`);
          assert.equal(o.mode, 'reuse', `after ignoring the untrusted pending state (${slug}), the existing Fabric profile must be selected`);
          assert.equal(o.gameDir, otherHome);
        }
        // A pending state without gameDir (optional field) is still trusted.
        const scn = makeScenario(root, 't02j-trust-nogamedir');
        const pendingFolder = path.join(scn.mcDir, 'fugu-client-2');
        fs.mkdirSync(pendingFolder, { recursive: true });
        writeFile(path.join(pendingFolder, '.fugu-install-state.json'), JSON.stringify({
          status: 'profile_pending',
          kind: 'dedicated',
          instanceFolder: 'fugu-client-2',
          profileId: 'fugu-2',
          profileName: 'Fugu 2',
          versionId: 'fabric-loader-0.19.3-26.2'
        }) + '\n');
        const res = scn.runCore(`
$t = Resolve-FuguInstallTarget -MinecraftDir $env:FUGU_MC -MinecraftVersion '26.2' -PinnedVersionId 'fabric-loader-0.19.3-26.2' -FabricLoaderMinimum '0.19.3'
$o = [ordered]@{ mode = $t.Mode; gameDir = $t.GameDir; resumed = $t.Resumed }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_MC: scn.mcDir });
        assert.equal(res.status, 0, combined(res));
        const o = parseLastJson(res.stdout);
        assert.equal(o.resumed, true, 'a pending state without gameDir must still be resumed');
        assert.equal(o.gameDir, pendingFolder);
      }
    });

    test('3. core: Update-LauncherProfiles (invalid JSON leaves backup/file untouched, valid creates unique backup)', () => {
      const scn = makeScenario(root, 't03-profiles');
      const invalidPath = path.join(scn.mcDir, 'profiles-invalid.json');
      const validPath = path.join(scn.mcDir, 'launcher_profiles.json');
      const arrayPath = path.join(scn.mcDir, 'profiles-array.json');
      const scalarPath = path.join(scn.mcDir, 'profiles-scalar.json');
      writeFile(invalidPath, '{broken json\n');
      writeFile(arrayPath, '[1,2,3]\n');
      writeFile(scalarPath, '"just-a-string"\n');
      writeProfiles(scn.mcDir, {
        other: { name: 'Other', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2' }
      }, 'other');
      const invalidBefore = fs.readFileSync(invalidPath);
      const validBefore = fs.readFileSync(validPath);
      const arrayBefore = fs.readFileSync(arrayPath);
      const scalarBefore = fs.readFileSync(scalarPath);
      const res = scn.runCore(`
$prof = [pscustomobject]@{ name = 'Fugu'; type = 'custom'; lastVersionId = 'fabric-loader-0.19.3-26.2'; gameDir = $env:FUGU_MC }
$r1 = Update-LauncherProfiles $env:FUGU_INVALID 'fugu' $prof 'fugu'
$r2 = Update-LauncherProfiles $env:FUGU_VALID 'fugu' $prof 'fugu'
$r3 = Update-LauncherProfiles $env:FUGU_ARRAY 'fugu' $prof 'fugu'
$r4 = Update-LauncherProfiles $env:FUGU_SCALAR 'fugu' $prof 'fugu'
$o = [ordered]@{ invalidResult = [bool]$r1; validResult = [bool]$r2; arrayResult = [bool]$r3; scalarResult = [bool]$r4 }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_INVALID: invalidPath, FUGU_VALID: validPath, FUGU_ARRAY: arrayPath, FUGU_SCALAR: scalarPath, FUGU_MC: scn.mcDir });
      assert.equal(res.status, 0, combined(res));
      const o = parseLastJson(res.stdout);
      assert.equal(o.invalidResult, false, 'invalid profiles JSON must return false');
      assert.equal(o.validResult, true, 'valid profiles JSON must update');
      assert.equal(o.arrayResult, false, 'an array-root profiles file must return false');
      assert.equal(o.scalarResult, false, 'a scalar-root profiles file must return false');
      assert.ok(fs.readFileSync(arrayPath).equals(arrayBefore), 'array-root profiles file must be left unchanged');
      assert.ok(fs.readFileSync(scalarPath).equals(scalarBefore), 'scalar-root profiles file must be left unchanged');
      assert.equal(filesWithPrefix(scn.mcDir, 'profiles-array.json.fugu-bak').length, 0,
        'no backup may be created for an array-root profiles file');
      assert.equal(filesWithPrefix(scn.mcDir, 'profiles-scalar.json.fugu-bak').length, 0,
        'no backup may be created for a scalar-root profiles file');
      assert.ok(fs.readFileSync(invalidPath).equals(invalidBefore), 'invalid profiles file must be left unchanged');
      assert.equal(filesWithPrefix(scn.mcDir, 'profiles-invalid.json.fugu-bak').length, 0,
        'no backup may be created when the profiles file cannot be read');
      const parsed = readJson(validPath);
      assert.ok(parsed.profiles.other, 'existing profile must be preserved');
      assert.ok(parsed.profiles.fugu, 'new fugu profile must be added');
      assert.equal(parsed.selectedProfile, 'fugu');
      const backups = filesWithPrefix(scn.mcDir, 'launcher_profiles.json.fugu-bak-');
      assert.ok(backups.length >= 1, 'a unique .fugu-bak-<stamp> backup must be created');
      assert.ok(fs.readFileSync(path.join(scn.mcDir, backups[0])).equals(validBefore),
        'backup must contain the original profiles content');
      assert.equal(fs.readdirSync(scn.mcDir).filter((n) => n.includes('.tmp-')).length, 0,
        'no temporary files may be left behind');
    });

    test('4. core: servers.dat NBT merge preserves existing entries + backup, install.properties keeps updateCheck', () => {
      const scn = makeScenario(root, 't04-servers-props');
      const dedicated = path.join(scn.mcDir, 'fugu-client');
      const serversPath = path.join(dedicated, 'servers.dat');
      writeServersDatNode(serversPath, [
        { name: 'Existing', ip: '10.0.0.1', acceptTextures: 1 },
        { name: 'Fugu', ip: '127.0.0.1', acceptTextures: 1 }
      ]);
      const serversBeforeSha = sha256File(serversPath);
      const propsPath = path.join(dedicated, 'config', 'fugu-companion', 'install.properties');
      writeFile(propsPath, 'installerVersion=0.0.1\nupdateCheck=false\ncustomKey=keepme\n');
      const res = scn.runCore(`
$desired = @(
  [pscustomobject]@{ name = 'Fugu'; ip = '127.0.0.1'; acceptTextures = 1 },
  [pscustomobject]@{ name = 'Fugu LAN'; ip = '192.168.11.10'; acceptTextures = 1 }
)
$merged = @(Update-ServersDat $env:FUGU_SERVERS $desired)
Write-FuguInstallProperties -Path $env:FUGU_PROPS -InstallerVersion '9.9.9' -ChannelUrl 'https://example.invalid/client/latest.json' -PageUrl 'https://example.invalid/fugu#install' -PreserveUpdateCheck $true
$o = [ordered]@{ mergedNames = @($merged | ForEach-Object { $_.name }) }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_SERVERS: serversPath, FUGU_PROPS: propsPath });
      assert.equal(res.status, 0, combined(res));
      const o = parseLastJson(res.stdout);
      assert.deepEqual(o.mergedNames, ['Existing', 'Fugu', 'Fugu LAN'],
        'existing entries must be preserved, duplicates skipped, missing pins appended');
      const onDisk = readServersDatNode(serversPath);
      assert.deepEqual(onDisk.map((s) => s.name), ['Existing', 'Fugu', 'Fugu LAN']);
      assert.equal(onDisk[0].ip, '10.0.0.1', 'existing server ip must be preserved');
      const backups = filesWithPrefix(dedicated, 'servers.dat.fugu-bak-');
      assert.ok(backups.length >= 1, 'servers.dat backup must be created before rewriting');
      assert.equal(sha256File(path.join(dedicated, backups[0])), serversBeforeSha,
        'servers.dat backup must contain the original bytes');
      const props = fs.readFileSync(propsPath, 'utf8');
      assert.ok(props.includes('updateCheck=false'), `existing updateCheck=false must be preserved, got:\n${props}`);
      assert.ok(props.includes('installerVersion=9.9.9'), 'installerVersion must be updated');
      assert.ok(props.includes('customKey=keepme'), 'unknown install.properties keys must be preserved');

      // Unparseable servers.dat: original is backed up, fresh list written.
      const garbagePath = path.join(scn.mcDir, 'garbage-servers.dat');
      writeFile(garbagePath, Buffer.from('not-nbt-garbage'));
      const res2 = scn.runCore(`
$desired = @([pscustomobject]@{ name = 'Fugu'; ip = '127.0.0.1'; acceptTextures = 1 })
$merged = @(Update-ServersDat $env:FUGU_GARBAGE $desired)
$o = [ordered]@{ mergedNames = @($merged | ForEach-Object { $_.name }) }
Write-Output ($o | ConvertTo-Json -Compress)
`, { FUGU_GARBAGE: garbagePath });
      assert.equal(res2.status, 0, combined(res2));
      const o2 = parseLastJson(res2.stdout);
      assert.deepEqual(o2.mergedNames, ['Fugu'], 'unparseable servers.dat must fall back to a fresh list');
      const garbageBackups = filesWithPrefix(scn.mcDir, 'garbage-servers.dat.fugu-bak-');
      assert.ok(garbageBackups.length >= 1, 'unparseable servers.dat must be backed up first');
      assert.equal(fs.readFileSync(path.join(scn.mcDir, garbageBackups[0]), 'utf8'), 'not-nbt-garbage');
      assert.deepEqual(readServersDatNode(garbagePath).map((s) => s.name), ['Fugu']);
    });

    test('5. core: removed destinations keep relative paths and never overwrite; jar mod id comes from fabric.mod.json only', () => {
      const scn = makeScenario(root, 't05-removed-jarid');
      const modsDir = path.join(scn.mcDir, 'mods');
      const jarA = writeModJar(path.join(modsDir, 'a', 'same.jar'), 'other-a', 'marker-a');
      const jarB = writeModJar(path.join(modsDir, 'b', 'same.jar'), 'other-b', 'marker-b');
      const fake = writeModJar(path.join(modsDir, 'FuguCompanion-Fake.jar'), 'some-other-mod', 'fake-marker');
      const plain = writeModJar(path.join(modsDir, 'plain.jar'), null, 'plain-bytes');
      const shaA = sha256File(jarA);
      const shaB = sha256File(jarB);
      const res = scn.runCore(`
$modsDir = $env:FUGU_MODS
$idA = Get-JarModId $env:FUGU_JAR_A
$idFake = Get-JarModId $env:FUGU_JAR_FAKE
$idPlain = Get-JarModId $env:FUGU_JAR_PLAIN
$ownedFake = Test-FuguOwnedModId $idFake
$d1 = Get-UniqueRemovedDir $modsDir '20261219-120000'
New-Item -ItemType Directory -Force -Path $d1 | Out-Null
$d2 = Get-UniqueRemovedDir $modsDir '20261219-120000'
$dest = Get-RemovedDestinationPath $modsDir $d1 (Join-Path $modsDir 'a\\same.jar')
$files = @((Get-Item $env:FUGU_JAR_A), (Get-Item $env:FUGU_JAR_B))
$failed = Move-JarsToRemoved $modsDir $files
$o = [ordered]@{ idA = $idA; idFake = $idFake; idPlain = $idPlain; ownedFake = [bool]$ownedFake; d1 = $d1; d2 = $d2; dest = $dest; failed = [int]$failed }
Write-Output ($o | ConvertTo-Json -Compress)
`, {
        FUGU_MODS: modsDir,
        FUGU_JAR_A: jarA, FUGU_JAR_B: jarB, FUGU_JAR_FAKE: fake, FUGU_JAR_PLAIN: plain
      });
      assert.equal(res.status, 0, combined(res));
      const o = parseLastJson(res.stdout);
      assert.equal(o.idA, 'other-a');
      assert.equal(o.idFake, 'some-other-mod', 'mod id must come from fabric.mod.json, not the file name');
      assert.equal(o.ownedFake, false, 'a FuguCompanion-prefixed file of another mod must not be treated as ours');
      assert.equal(o.idPlain, null, 'a non-jar file must have no mod id');
      assert.ok(String(o.d1).endsWith('20261219-120000'), `first removed dir must use the stamp, got ${o.d1}`);
      assert.ok(String(o.d2).endsWith('20261219-120000-1'), `second removed dir must be uniquified, got ${o.d2}`);
      assert.equal(path.resolve(o.dest), path.resolve(path.join(String(o.d1), 'a', 'same.jar')),
        'removed destination must preserve the relative path');
      assert.equal(o.failed, 0, 'moving both same-name jars must succeed');
      const removedRoot = path.join(modsDir, '_removed');
      const movedA = findFilesByName(removedRoot, 'same.jar').filter((p) => p.endsWith(path.join('a', 'same.jar')));
      const movedB = findFilesByName(removedRoot, 'same.jar').filter((p) => p.endsWith(path.join('b', 'same.jar')));
      assert.equal(movedA.length, 1, `same-name jar from a/ must be preserved as a/same.jar under _removed: ${movedA.join(', ')}`);
      assert.equal(movedB.length, 1, `same-name jar from b/ must be preserved as b/same.jar under _removed: ${movedB.join(', ')}`);
      assert.equal(sha256File(movedA[0]), shaA, 'same-name jar in a/ must keep its content');
      assert.equal(sha256File(movedB[0]), shaB, 'same-name jar in b/ must keep its content (must not overwrite a/)');
      assert.equal(path.dirname(path.dirname(movedA[0])), path.dirname(path.dirname(movedB[0])),
        'both jars from one Move-JarsToRemoved call must land in the same batch directory');
      assert.ok(fs.existsSync(fake) && fs.existsSync(plain), 'unlisted jars must stay in place');
    });

    test('6. integration: fresh dedicated install (standard mods untouched, profile+state+servers written, log saved)', () => {
      const scn = makeScenario(root, 't06-fresh');
      writeFile(path.join(scn.mcDir, 'mods', 'sodium-synthetic.jar'), makeJarBytes('sodium', 'std-sodium'));
      writeFile(path.join(scn.mcDir, 'mods', 'fabric-api-default.jar'), makeJarBytes('fabric-api', 'std-api'));
      const stdBefore = snapshotTree(path.join(scn.mcDir, 'mods'));
      writeProfiles(scn.mcDir, {});
      placeFabricVersion(scn.mcDir);
      const res = scn.runInstaller([]);
      assert.equal(res.status, 0, combined(res));
      const dedicated = path.join(scn.mcDir, 'fugu-client');
      assertFileSha(path.join(dedicated, 'mods', scn.fx.apiName), scn.fx.apiSha, 'fresh Fabric API jar');
      assertFileSha(path.join(dedicated, 'mods', scn.fx.compName), scn.fx.compSha, 'fresh Companion jar');
      assert.deepEqual(snapshotTree(path.join(scn.mcDir, 'mods')), stdBefore,
        'standard .minecraft/mods must be completely unchanged on a fresh dedicated install');
      const profiles = readJson(path.join(scn.mcDir, 'launcher_profiles.json'));
      assert.ok(profiles.profiles.fugu, 'dedicated profile must be registered');
      assert.equal(profiles.profiles.fugu.lastVersionId, 'fabric-loader-0.19.3-26.2');
      assert.equal(path.resolve(profiles.profiles.fugu.gameDir), path.resolve(dedicated));
      const state = readJson(path.join(dedicated, '.fugu-install-state.json'));
      assert.equal(state.status, 'complete', 'install state must be complete');
      assert.equal(state.profileId, 'fugu');
      assert.deepEqual(readServersDatNode(path.join(dedicated, 'servers.dat')).map((s) => s.name),
        ['Fugu', 'Fugu LAN'], 'servers.dat must contain the pinned servers');
      const props = fs.readFileSync(path.join(dedicated, 'config', 'fugu-companion', 'install.properties'), 'utf8');
      assert.ok(props.includes('updateCheck=true'), `new install.properties must default updateCheck=true, got:\n${props}`);
      assert.ok(props.includes('installerVersion=9.9.9'));
      const logs = filesWithPrefix(scn.logDir(), 'install-');
      assert.ok(logs.length >= 1, `an install-<stamp>.log must be saved under LOCALAPPDATA\\FuguClient\\logs (dir: ${scn.logDir()})`);
      assert.ok(fs.statSync(path.join(scn.logDir(), logs[0])).size > 0, 'install log must not be empty');
      assert.ok(combined(res).includes('Version: v9.9.9'), 'stdout must show the installer version');
    });

    test('7. integration: existing Fabric reuse keeps extra/unknown/filename-alike mods, moves only our old jars', () => {
      const scn = makeScenario(root, 't07-reuse');
      writeProfiles(scn.mcDir, {
        mymodded: { name: 'MyModded', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2' }
      }, 'mymodded');
      placeFabricVersion(scn.mcDir);
      const modsDir = path.join(scn.mcDir, 'mods');
      const extraJar = writeModJar(path.join(modsDir, 'extra-sodium.jar'), 'sodium', 'extra-sodium');
      const fakeJar = writeModJar(path.join(modsDir, 'FuguCompanion-Fake.jar'), 'some-other-mod', 'fake-by-name');
      const unknownJar = writeModJar(path.join(modsDir, 'unknown.jar'), null, 'unknown-bytes');
      const oldComp = writeModJar(path.join(modsDir, 'FuguCompanion-old-test.jar'), 'fugu-companion', 'old-companion');
      const oldApi = writeModJar(path.join(modsDir, 'fabric-api-old-test.jar'), 'fabric-api', 'old-api');
      const shaExtra = sha256File(extraJar);
      const shaFake = sha256File(fakeJar);
      const shaUnknown = sha256File(unknownJar);
      const shaOldComp = sha256File(oldComp);
      const shaOldApi = sha256File(oldApi);
      const propsPath = path.join(scn.mcDir, 'config', 'fugu-companion', 'install.properties');
      writeFile(propsPath, 'installerVersion=0.0.1\nupdateCheck=false\n');
      const profilesBeforeSha = sha256File(path.join(scn.mcDir, 'launcher_profiles.json'));
      const res = scn.runInstaller([]);
      assert.equal(res.status, 0, combined(res));
      assertFileSha(path.join(modsDir, scn.fx.apiName), scn.fx.apiSha, 'reused Fabric API payload');
      assertFileSha(path.join(modsDir, scn.fx.compName), scn.fx.compSha, 'reused Companion payload');
      assertFileSha(extraJar, shaExtra, 'extra mod must be kept');
      assertFileSha(fakeJar, shaFake, 'filename-alike jar of another mod id must be kept');
      assertFileSha(unknownJar, shaUnknown, 'jar with unreadable mod id must be kept');
      assert.ok(!fs.existsSync(oldComp), 'old Companion jar must be moved out of mods root');
      assert.ok(!fs.existsSync(oldApi), 'old Fabric API jar must be moved out of mods root');
      assertRemovedContains(modsDir, 'FuguCompanion-old-test.jar', shaOldComp, 'old Companion backup');
      assertRemovedContains(modsDir, 'fabric-api-old-test.jar', shaOldApi, 'old Fabric API backup');
      assert.ok(!fs.existsSync(path.join(scn.mcDir, 'fugu-client')), 'no dedicated folder may be created on reuse');
      assert.equal(sha256File(path.join(scn.mcDir, 'launcher_profiles.json')), profilesBeforeSha,
        'launcher profiles must be untouched on reuse');
      assert.ok(!fs.existsSync(path.join(scn.mcDir, 'servers.dat')), 'servers.dat must be untouched on reuse');
      assert.ok(fs.readFileSync(propsPath, 'utf8').includes('updateCheck=false'),
        'existing updateCheck=false must be preserved on a normal install');
    });

    test('8. integration: same-name old jars are backed up before the new jars are placed; servers.dat merges', () => {
      const scn = makeScenario(root, 't08-samename');
      writeProfiles(scn.mcDir, {});
      placeFabricVersion(scn.mcDir);
      const dedicated = path.join(scn.mcDir, 'fugu-client');
      const modsDir = path.join(dedicated, 'mods');
      const wrongComp = writeModJar(path.join(modsDir, scn.fx.compName), null, 'same-name-wrong-companion');
      const wrongApi = writeModJar(path.join(modsDir, scn.fx.apiName), 'fabric-api', 'same-name-wrong-api');
      const shaWrongComp = sha256File(wrongComp);
      const shaWrongApi = sha256File(wrongApi);
      const serversPath = path.join(dedicated, 'servers.dat');
      writeServersDatNode(serversPath, [{ name: 'ExistingServer', ip: '10.9.9.9', acceptTextures: 1 }]);
      const serversBeforeSha = sha256File(serversPath);
      const res = scn.runInstaller([]);
      assert.equal(res.status, 0, combined(res));
      assertFileSha(path.join(modsDir, scn.fx.compName), scn.fx.compSha, 'new Companion must replace the same-name old file');
      assertFileSha(path.join(modsDir, scn.fx.apiName), scn.fx.apiSha, 'new Fabric API must replace the same-name old file');
      assertRemovedContains(modsDir, scn.fx.compName, shaWrongComp, 'same-name Companion backup');
      assertRemovedContains(modsDir, scn.fx.apiName, shaWrongApi, 'same-name Fabric API backup');
      assert.deepEqual(readServersDatNode(serversPath).map((s) => s.name),
        ['ExistingServer', 'Fugu', 'Fugu LAN'],
        'existing servers.dat entries must be preserved and pins appended');
      const backups = filesWithPrefix(dedicated, 'servers.dat.fugu-bak-');
      assert.ok(backups.length >= 1, 'a servers.dat backup must exist');
      assert.equal(sha256File(path.join(dedicated, backups[0])), serversBeforeSha);
      const state = readJson(path.join(dedicated, '.fugu-install-state.json'));
      assert.equal(state.status, 'complete');
    });

    test('9. integration: profile registration failure leaves profile_pending; re-run resumes the dedicated folder', () => {
      const scn = makeScenario(root, 't09-resume');
      writeFile(path.join(scn.mcDir, 'launcher_profiles.json'), '{broken json\n');
      placeFabricVersion(scn.mcDir);
      const res1 = scn.runInstaller([]);
      assert.notEqual(res1.status, 0, `first run with a broken profiles file must fail:\n${combined(res1)}`);
      assert.ok(combined(res1).includes('ランチャーの設定ファイルがまだありません'),
        `failure output must explain the profile problem:\n${combined(res1)}`);
      assert.ok(combined(res1).includes(scn.logDir()), `failure output must show the log path:\n${combined(res1)}`);
      const dedicated = path.join(scn.mcDir, 'fugu-client');
      const state1 = readJson(path.join(dedicated, '.fugu-install-state.json'));
      assert.equal(state1.status, 'profile_pending', 'state must stay profile_pending after registration failure');
      assertFileSha(path.join(dedicated, 'mods', scn.fx.compName), scn.fx.compSha, 'mods are placed before profile registration');
      const logs = filesWithPrefix(scn.logDir(), 'install-');
      assert.ok(logs.length >= 1, 'a log must be saved even on failure');

      // Fix the profiles file and add a competing existing Fabric profile pointing elsewhere.
      const otherHome = path.join(scn.mcDir, 'other-home');
      writeModJar(path.join(otherHome, 'sentinel.jar'), 'sodium', 'other-sentinel');
      const otherBefore = snapshotTree(otherHome);
      writeProfiles(scn.mcDir, {
        other: { name: 'Other', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2', gameDir: otherHome }
      }, 'other');
      const res2 = scn.runInstaller([]);
      assert.equal(res2.status, 0, combined(res2));
      const state2 = readJson(path.join(dedicated, '.fugu-install-state.json'));
      assert.equal(state2.status, 'complete', 'resumed run must complete the same dedicated instance');
      const profiles = readJson(path.join(scn.mcDir, 'launcher_profiles.json'));
      assert.ok(profiles.profiles.other, 'competing Fabric profile must be preserved');
      assert.ok(profiles.profiles.fugu, 'dedicated profile must be registered on resume');
      assert.equal(path.resolve(profiles.profiles.fugu.gameDir), path.resolve(dedicated));
      assert.deepEqual(snapshotTree(otherHome), otherBefore,
        'resume must not write into the competing Fabric profile folder');
      assert.ok(!fs.existsSync(path.join(scn.mcDir, 'mods', scn.fx.compName)),
        'resume must not divert the install into .minecraft');
    });

    test('10. integration: ForceNewInstance numbers folder/profile/name and leaves the existing instance untouched', () => {
      const scn = makeScenario(root, 't10-forcenew');
      const base = path.join(scn.mcDir, 'fugu-client');
      writeModJar(path.join(base, 'mods', 'sentinel.jar'), 'sodium', 'original-sentinel');
      writeServersDatNode(path.join(base, 'servers.dat'), [{ name: 'OriginalOnly', ip: '10.1.1.1', acceptTextures: 1 }]);
      writeProfiles(scn.mcDir, {
        fugu: { name: 'Fugu', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2', gameDir: base }
      }, 'fugu');
      placeFabricVersion(scn.mcDir);
      const baseBefore = snapshotTree(base);
      const res = scn.runInstaller(['-ForceNewInstance']);
      assert.equal(res.status, 0, combined(res));
      const second = path.join(scn.mcDir, 'fugu-client-2');
      assertFileSha(path.join(second, 'mods', scn.fx.compName), scn.fx.compSha, 'ForceNewInstance Companion jar');
      assertFileSha(path.join(second, 'mods', scn.fx.apiName), scn.fx.apiSha, 'ForceNewInstance Fabric API jar');
      assert.deepEqual(snapshotTree(base), baseBefore, 'existing dedicated instance must be completely unchanged');
      const profiles = readJson(path.join(scn.mcDir, 'launcher_profiles.json'));
      assert.ok(profiles.profiles.fugu, 'original profile must remain');
      assert.ok(profiles.profiles['fugu-2'], 'numbered profile fugu-2 must be created');
      assert.equal(profiles.profiles['fugu-2'].name, 'Fugu 2');
      assert.equal(path.resolve(profiles.profiles['fugu-2'].gameDir), path.resolve(second));
      assert.deepEqual(readServersDatNode(path.join(second, 'servers.dat')).map((s) => s.name),
        ['Fugu', 'Fugu LAN'], 'new instance servers.dat must contain only the pinned servers');
      const state = readJson(path.join(second, '.fugu-install-state.json'));
      assert.equal(state.status, 'complete');
      assert.equal(state.profileId, 'fugu-2');
    });

    test('11. integration: CleanOnly with no Fugu target exits 0 without touching processes', () => {
      const scn = makeScenario(root, 't11-clean-nothing');
      const otherHome = path.join(scn.mcDir, 'other-home');
      const oldJar = writeModJar(path.join(otherHome, 'mods', 'FuguCompanion-old.jar'), 'fugu-companion', 'other-old');
      writeProfiles(scn.mcDir, {
        other: { name: 'Other', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2', gameDir: otherHome }
      }, 'other');
      placeFabricVersion(scn.mcDir);
      const propsPath = path.join(otherHome, 'config', 'fugu-companion', 'install.properties');
      writeFile(propsPath, 'updateCheck=false\n');
      scn.setBusy([{ label: 'Minecraft', processId: 999001, name: 'javaw.exe' }]);
      const busyBefore = fs.readFileSync(scn.busyFile, 'utf8');
      const mcBefore = snapshotTree(scn.mcDir);
      const res = scn.runInstaller(['-CleanOnly'], '');
      assert.equal(res.status, 0, combined(res));
      assert.ok(combined(res).includes('掃除する対象がありません'),
        `CleanOnly with no target must report nothing to clean:\n${combined(res)}`);
      assert.equal(fs.readFileSync(scn.busyFile, 'utf8'), busyBefore,
        'CleanOnly with no target must not touch the (simulated) process list');
      assert.deepEqual(snapshotTree(scn.mcDir), mcBefore, 'nothing under .minecraft may change');
      assert.ok(fs.existsSync(oldJar), 'the other Fabric profile jar must be left alone');
      assert.ok(fs.readFileSync(propsPath, 'utf8').includes('updateCheck=false'), 'install.properties must be untouched');
      const logs = filesWithPrefix(scn.logDir(), 'clean-');
      assert.ok(logs.length >= 1, 'a clean-<stamp>.log must be saved');
    });

    test('12. integration: CleanOnly targets only the Fugu folder, keeps extra mods, leaves install.properties/profiles/servers untouched', () => {
      const scn = makeScenario(root, 't12-clean-fugu');
      const dedicated = path.join(scn.mcDir, 'fugu-client');
      const otherHome = path.join(scn.mcDir, 'other-home');
      writeProfiles(scn.mcDir, {
        fugu: { name: 'Fugu', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2', gameDir: dedicated },
        other: { name: 'Other', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2', gameDir: otherHome }
      }, 'fugu');
      placeFabricVersion(scn.mcDir);
      const modsDir = path.join(dedicated, 'mods');
      const oldComp = writeModJar(path.join(modsDir, 'FuguCompanion-old-test.jar'), 'fugu-companion', 'clean-old-comp');
      const shaOldComp = sha256File(oldComp);
      const extraJar = writeModJar(path.join(modsDir, 'extra-sodium.jar'), 'sodium', 'clean-extra');
      const unknownJar = writeModJar(path.join(modsDir, 'unknown.jar'), null, 'clean-unknown');
      const fakeJar = writeModJar(path.join(modsDir, 'FuguCompanion-Fake.jar'), 'some-other-mod', 'clean-fake');
      writeModJar(path.join(otherHome, 'mods', 'FuguCompanion-old-other.jar'), 'fugu-companion', 'other-old-comp');
      const otherBefore = snapshotTree(otherHome);
      const propsPath = path.join(dedicated, 'config', 'fugu-companion', 'install.properties');
      writeFile(propsPath, 'installerVersion=0.0.1\nupdateCheck=false\n');
      const propsBeforeSha = sha256File(propsPath);
      const serversPath = path.join(dedicated, 'servers.dat');
      writeFile(serversPath, Buffer.from('sentinel-servers-bytes'));
      const serversBeforeSha = sha256File(serversPath);
      const profilesBeforeSha = sha256File(path.join(scn.mcDir, 'launcher_profiles.json'));
      const res = scn.runInstaller(['-CleanOnly']);
      assert.equal(res.status, 0, combined(res));
      assert.ok(combined(res).includes('掃除が完了しました'), `CleanOnly success must be reported:\n${combined(res)}`);
      assert.ok(combined(res).includes('追加 MOD は残しています'),
        `CleanOnly without -WipeExtras must report that extra mods are kept:\n${combined(res)}`);
      assert.ok(!fs.existsSync(oldComp), 'old Fugu jar in the Fugu folder must be moved out');
      assertRemovedContains(modsDir, 'FuguCompanion-old-test.jar', shaOldComp, 'CleanOnly old jar backup');
      assert.ok(fs.existsSync(extraJar), 'extra mod must be kept by CleanOnly');
      assert.ok(fs.existsSync(unknownJar), 'unknown-id jar must be kept by CleanOnly');
      assert.ok(fs.existsSync(fakeJar), 'filename-alike jar of another mod must be kept by CleanOnly');
      assertFileSha(path.join(modsDir, scn.fx.compName), scn.fx.compSha, 'CleanOnly must leave the current Companion in place');
      assertFileSha(path.join(modsDir, scn.fx.apiName), scn.fx.apiSha, 'CleanOnly must leave the current Fabric API in place');
      assert.deepEqual(snapshotTree(otherHome), otherBefore, 'CleanOnly must never select the other Fabric folder');
      assert.equal(sha256File(propsPath), propsBeforeSha, 'CleanOnly must not rewrite install.properties');
      assert.equal(sha256File(serversPath), serversBeforeSha, 'CleanOnly must not rewrite servers.dat');
      assert.equal(sha256File(path.join(scn.mcDir, 'launcher_profiles.json')), profilesBeforeSha,
        'CleanOnly must not rewrite launcher profiles');
    });

    test('13. integration: CleanOnly with work prompts before closing; answering n aborts without changes', () => {
      const scn = makeScenario(root, 't13-clean-busy');
      const dedicated = path.join(scn.mcDir, 'fugu-client');
      writeProfiles(scn.mcDir, {
        fugu: { name: 'Fugu', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2', gameDir: dedicated }
      }, 'fugu');
      placeFabricVersion(scn.mcDir);
      writeModJar(path.join(dedicated, 'mods', 'FuguCompanion-old-test.jar'), 'fugu-companion', 'busy-clean-old');
      scn.setBusy([{ label: 'Minecraft', processId: 999002, name: 'javaw.exe' }]);
      const busyBefore = fs.readFileSync(scn.busyFile, 'utf8');
      const mcBefore = snapshotTree(scn.mcDir);
      const res = scn.runInstaller(['-CleanOnly'], 'n\n');
      assert.notEqual(res.status, 0, `answering n must abort:\n${combined(res)}`);
      assert.ok(combined(res).includes('中止しました'), `abort reason must be shown:\n${combined(res)}`);
      assert.deepEqual(snapshotTree(scn.mcDir), mcBefore, 'aborted CleanOnly must not change any file');
      assert.equal(fs.readFileSync(scn.busyFile, 'utf8'), busyBefore, 'simulated busy list must remain when aborted');
    });

    test('14. integration: CleanOnly -WipeExtras moves every jar in the Fugu mods folder', () => {
      const scn = makeScenario(root, 't14-clean-wipe');
      const dedicated = path.join(scn.mcDir, 'fugu-client');
      writeProfiles(scn.mcDir, {
        fugu: { name: 'Fugu', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2', gameDir: dedicated }
      }, 'fugu');
      placeFabricVersion(scn.mcDir);
      const modsDir = path.join(dedicated, 'mods');
      const extraJar = writeModJar(path.join(modsDir, 'extra-sodium.jar'), 'sodium', 'wipe-extra');
      const unknownJar = writeModJar(path.join(modsDir, 'unknown.jar'), null, 'wipe-unknown');
      const shaExtra = sha256File(extraJar);
      const shaUnknown = sha256File(unknownJar);
      const propsPath = path.join(dedicated, 'config', 'fugu-companion', 'install.properties');
      writeFile(propsPath, 'updateCheck=false\n');
      const propsBeforeSha = sha256File(propsPath);
      const res = scn.runInstaller(['-CleanOnly', '-WipeExtras']);
      assert.equal(res.status, 0, combined(res));
      assert.ok(!fs.existsSync(extraJar), 'WipeExtras must move the extra jar out');
      assert.ok(!fs.existsSync(unknownJar), 'WipeExtras must move the unknown jar out');
      assertRemovedContains(modsDir, 'extra-sodium.jar', shaExtra, 'WipeExtras extra backup');
      assertRemovedContains(modsDir, 'unknown.jar', shaUnknown, 'WipeExtras unknown backup');
      assertFileSha(path.join(modsDir, scn.fx.compName), scn.fx.compSha, 'WipeExtras still installs the current Companion');
      assert.ok(combined(res).includes('対象 mods の全 jar を'),
        `CleanOnly -WipeExtras must report that all jars were moved:\n${combined(res)}`);
      assert.ok(!combined(res).includes('追加 MOD は残しています'),
        `CleanOnly -WipeExtras must not claim extra mods were kept:\n${combined(res)}`);
      assert.equal(sha256File(propsPath), propsBeforeSha, 'CleanOnly -WipeExtras must not rewrite install.properties');
    });

    test('15. integration: running game confirmation (n/empty/other/EOF abort unchanged, y/YES/hai/-ForceClose continue in test mode)', () => {
      function busyFresh(slug) {
        const scn = makeScenario(root, slug);
        writeProfiles(scn.mcDir, {});
        placeFabricVersion(scn.mcDir);
        writeModJar(path.join(scn.mcDir, 'mods', 'sentinel-sodium.jar'), 'sodium', 'busy-sentinel');
        scn.setBusy([{ label: 'Minecraft', processId: 999003, name: 'javaw.exe' }]);
        return scn;
      }
      // n -> abort, no file changes
      {
        const scn = busyFresh('t15a-busy-n');
        const before = snapshotTree(scn.mcDir);
        const busyBefore = fs.readFileSync(scn.busyFile, 'utf8');
        const res = scn.runInstaller([], 'n\n');
        assert.notEqual(res.status, 0, `answering n must abort:\n${combined(res)}`);
        assert.ok(combined(res).includes('Minecraft'), 'busy processes must be listed');
        assert.ok(combined(res).includes('999003'), 'busy pid must be listed');
        assert.ok(combined(res).includes('中止しました'), `abort message must be shown:\n${combined(res)}`);
        assert.deepEqual(snapshotTree(scn.mcDir), before, 'aborting must not change any file');
        assert.equal(fs.readFileSync(scn.busyFile, 'utf8'), busyBefore, 'busy list must remain after abort');
        assert.ok(!fs.existsSync(path.join(scn.mcDir, 'fugu-client')), 'no dedicated folder may be created after abort');
      }
      // empty Enter -> abort, no file changes
      {
        const scn = busyFresh('t15b-busy-empty');
        const before = snapshotTree(scn.mcDir);
        const res = scn.runInstaller([], '\n');
        assert.notEqual(res.status, 0, `empty Enter must abort by default:\n${combined(res)}`);
        assert.deepEqual(snapshotTree(scn.mcDir), before, 'empty-Enter abort must not change any file');
        assert.ok(!fs.existsSync(path.join(scn.mcDir, 'fugu-client')));
      }
      // y -> simulated close, install continues
      {
        const scn = busyFresh('t15c-busy-y');
        const res = scn.runInstaller([], 'y\n');
        assert.equal(res.status, 0, combined(res));
        assert.deepEqual(readJson(scn.busyFile), [], 'simulated busy list must be cleared after a y confirmation (rescan shows nothing)');
        assertFileSha(path.join(scn.mcDir, 'fugu-client', 'mods', scn.fx.compName), scn.fx.compSha, 'install after y');
        const state = readJson(path.join(scn.mcDir, 'fugu-client', '.fugu-install-state.json'));
        assert.equal(state.status, 'complete');
      }
      // -ForceClose -> no prompt, continues
      {
        const scn = busyFresh('t15d-busy-force');
        const res = scn.runInstaller(['-ForceClose'], '');
        assert.equal(res.status, 0, combined(res));
        assert.ok(!combined(res).includes('終了して更新を続けますか'),
          `-ForceClose must skip the confirmation prompt:\n${combined(res)}`);
        assert.deepEqual(readJson(scn.busyFile), [], 'simulated busy list must be cleared after -ForceClose');
        assertFileSha(path.join(scn.mcDir, 'fugu-client', 'mods', scn.fx.compName), scn.fx.compSha, 'install after -ForceClose');
      }
      // '  YES  ' (trim + case-insensitive) -> continues; prompt shown exactly once
      {
        const scn = busyFresh('t15e-busy-yes');
        const res = scn.runInstaller([], '  YES  \n');
        assert.equal(res.status, 0, `'  YES  ' with surrounding spaces/uppercase must be accepted:\n${combined(res)}`);
        const promptCount = combined(res).split('終了して更新を続けますか').length - 1;
        assert.equal(promptCount, 1, `the confirmation prompt must be shown exactly once, got ${promptCount}:\n${combined(res)}`);
        assert.deepEqual(readJson(scn.busyFile), []);
        assertFileSha(path.join(scn.mcDir, 'fugu-client', 'mods', scn.fx.compName), scn.fx.compSha, 'install after YES');
      }
      // Japanese yes -> continues
      {
        const scn = busyFresh('t15f-busy-hai');
        const res = scn.runInstaller([], 'はい\n');
        assert.equal(res.status, 0, `answering the Japanese yes must continue:\n${combined(res)}`);
        assert.deepEqual(readJson(scn.busyFile), []);
        const state = readJson(path.join(scn.mcDir, 'fugu-client', '.fugu-install-state.json'));
        assert.equal(state.status, 'complete');
      }
      // anything else -> abort, no file changes
      {
        const scn = busyFresh('t15g-busy-other');
        const before = snapshotTree(scn.mcDir);
        const res = scn.runInstaller([], 'foo\n');
        assert.notEqual(res.status, 0, `answering foo must abort:\n${combined(res)}`);
        assert.deepEqual(snapshotTree(scn.mcDir), before, 'aborting on an unaccepted answer must not change any file');
        assert.ok(!fs.existsSync(path.join(scn.mcDir, 'fugu-client')));
      }
      // EOF (immediate end of input) -> non-interactive abort, no file changes
      {
        const scn = busyFresh('t15h-busy-eof');
        const before = snapshotTree(scn.mcDir);
        const res = scn.runInstaller([], '');
        assert.notEqual(res.status, 0, `EOF on the confirmation must abort:\n${combined(res)}`);
        assert.ok(combined(res).includes('確認できませんでした'),
          `EOF must use the non-interactive abort message:\n${combined(res)}`);
        assert.deepEqual(snapshotTree(scn.mcDir), before, 'EOF abort must not change any file');
      }
    });

    test('16. integration: existing Fabric below the pinned Loader version is not reused (dedicated fallback)', () => {
      const scn = makeScenario(root, 't16-old-loader');
      const otherHome = path.join(scn.mcDir, 'other-home');
      writeModJar(path.join(otherHome, 'mods', 'sentinel-old.jar'), 'fugu-companion', 'old-loader-sentinel');
      writeProfiles(scn.mcDir, {
        other: { name: 'Other', type: 'custom', lastVersionId: 'fabric-loader-0.18.0-26.2', gameDir: otherHome }
      }, 'other');
      placeFabricVersion(scn.mcDir, '0.19.3');
      const otherBefore = snapshotTree(otherHome);
      const res = scn.runInstaller([]);
      assert.equal(res.status, 0, combined(res));
      assertFileSha(path.join(scn.mcDir, 'fugu-client', 'mods', scn.fx.compName), scn.fx.compSha,
        'a too-old Loader profile must fall back to the dedicated path with the pinned Loader');
      assert.deepEqual(snapshotTree(otherHome), otherBefore, 'the too-old Fabric folder must be untouched');
      const profiles = readJson(path.join(scn.mcDir, 'launcher_profiles.json'));
      assert.ok(profiles.profiles.other, 'old profile must be preserved');
      assert.ok(profiles.profiles.fugu, 'dedicated profile must be added');
    });

    test('17. integration: -CleanDefaultMods explicitly moves only our jars out of the default mods', () => {
      const scn = makeScenario(root, 't17-cleandefault');
      writeProfiles(scn.mcDir, {});
      placeFabricVersion(scn.mcDir);
      const defaultMods = path.join(scn.mcDir, 'mods');
      const oursDefault = writeModJar(path.join(defaultMods, 'fabric-api-default.jar'), 'fabric-api', 'default-ours');
      const shaOurs = sha256File(oursDefault);
      const extraDefault = writeModJar(path.join(defaultMods, 'sodium-default.jar'), 'sodium', 'default-extra');
      const res = scn.runInstaller(['-CleanDefaultMods']);
      assert.equal(res.status, 0, combined(res));
      assert.ok(!fs.existsSync(oursDefault), 'our jar in default mods must be moved with -CleanDefaultMods');
      assertRemovedContains(defaultMods, 'fabric-api-default.jar', shaOurs, 'default mods backup');
      assert.ok(fs.existsSync(extraDefault), 'extra mods in default .minecraft/mods must be kept even with -CleanDefaultMods');
      assertFileSha(path.join(scn.mcDir, 'fugu-client', 'mods', scn.fx.compName), scn.fx.compSha, 'dedicated Companion jar');
    });

    test('18. integration: move/backup failures abort before overwriting (no success, originals preserved); missing core fails', () => {
      // (a) Clean-step move failure: mods/_removed is a regular file, so moving
      // an old our-id jar fails. The installer must abort before copying payloads.
      {
        const scn = makeScenario(root, 't19a-move-fail');
        writeProfiles(scn.mcDir, {
          mymodded: { name: 'MyModded', type: 'custom', lastVersionId: 'fabric-loader-0.19.3-26.2' }
        }, 'mymodded');
        placeFabricVersion(scn.mcDir);
        const modsDir = path.join(scn.mcDir, 'mods');
        const oldComp = writeModJar(path.join(modsDir, 'FuguCompanion-old-test.jar'), 'fugu-companion', 'move-fail-old');
        const shaOld = sha256File(oldComp);
        writeFile(path.join(modsDir, '_removed'), Buffer.from('blocking-file'));
        const res = scn.runInstaller([]);
        assert.notEqual(res.status, 0, `a failed move must abort non-zero:\n${combined(res)}`);
        assert.ok(combined(res).includes('一部の jar を退避できませんでした'),
          `move failure reason must be shown:\n${combined(res)}`);
        assertFileSha(oldComp, shaOld, 'old jar whose move failed must stay in place');
        assert.ok(!fs.existsSync(path.join(modsDir, scn.fx.compName)),
          'payload Companion must not be placed after a move failure');
        assert.ok(!fs.existsSync(path.join(modsDir, scn.fx.apiName)),
          'payload Fabric API must not be placed after a move failure');
      }
      // (b) Copy-step backup failure: a same-name old jar exists but the backup
      // directory cannot be created, so nothing may be overwritten.
      {
        const scn = makeScenario(root, 't19b-copy-backup-fail');
        writeProfiles(scn.mcDir, {});
        placeFabricVersion(scn.mcDir);
        const dedicated = path.join(scn.mcDir, 'fugu-client');
        const modsDir = path.join(dedicated, 'mods');
        const wrongComp = writeModJar(path.join(modsDir, scn.fx.compName), null, 'copy-fail-same-name');
        const shaWrong = sha256File(wrongComp);
        writeFile(path.join(modsDir, '_removed'), Buffer.from('blocking-file'));
        const res = scn.runInstaller([]);
        assert.notEqual(res.status, 0, `a failed backup/copy must abort non-zero:\n${combined(res)}`);
        assertFileSha(wrongComp, shaWrong, 'same-name old jar must not be overwritten when its backup fails');
        assert.ok(!fs.existsSync(path.join(modsDir, scn.fx.apiName)),
          'no payload may be placed when the copy transaction aborts');
        const state = readJson(path.join(dedicated, '.fugu-install-state.json'));
        assert.equal(state.status, 'profile_pending', 'aborted copy must leave the dedicated instance resumable');
      }
      // (c) Missing FuguInstallerCore.ps1 is a hard failure.
      {
        const scn = makeScenario(root, 't19c-core-missing');
        fs.rmSync(path.join(scn.fx.dir, 'FuguInstallerCore.ps1'));
        const res = scn.runInstaller([]);
        assert.notEqual(res.status, 0, `missing FuguInstallerCore.ps1 must fail:\n${combined(res)}`);
        assert.ok(combined(res).includes('FuguInstallerCore.ps1 is missing'),
          `missing-core failure must be reported:\n${combined(res)}`);
      }
    });

    test('19. static: PowerShell parse, BAT contract (chcp 65001, no -ForceClose), message keys superset, Java minimum from pins', () => {
      for (const name of ['FuguInstallerCore.ps1', 'Install-FuguClient.ps1']) {
        const target = path.join(REAL_CI, name);
        const env = { ...process.env, FUGU_PARSE_FILE: target };
        const res = spawnSync('powershell.exe', [
          '-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command',
          '$e=$null;$t=$null;[void][System.Management.Automation.Language.Parser]::ParseFile($env:FUGU_PARSE_FILE,[ref]$t,[ref]$e); if($e -and $e.Count -gt 0){ $e | ForEach-Object { Write-Host $_.Message }; exit 1 }'
        ], { encoding: 'utf8', timeout: PS_TIMEOUT_MS, env });
        assert.equal(res.status, 0, `${name} parse failed:\n${combined(res)}`);
      }
      const installBat = fs.readFileSync(path.join(REAL_CI, 'Install.bat'), 'utf8');
      assert.ok(installBat.includes('chcp 65001'), 'Install.bat must switch the console to UTF-8');
      assert.ok(installBat.includes('-ExecutionPolicy Bypass'), 'Install.bat must keep -ExecutionPolicy Bypass');
      assert.ok(!installBat.includes('-ForceClose'), 'Install.bat must never pass -ForceClose');
      const cleanBat = fs.readFileSync(path.join(REAL_CI, 'Clean-Mods.bat'), 'utf8');
      assert.ok(cleanBat.includes('chcp 65001'), 'Clean-Mods.bat must switch the console to UTF-8');
      assert.ok(cleanBat.includes('-CleanOnly'), 'Clean-Mods.bat must pass -CleanOnly');
      assert.ok(!cleanBat.includes('-ForceClose'), 'Clean-Mods.bat must never pass -ForceClose');
      assert.ok(cleanBat.includes('追加 MOD は残します'), 'Clean-Mods.bat guidance must describe keeping extra mods');
      const installerText = fs.readFileSync(path.join(REAL_CI, 'Install-FuguClient.ps1'), 'utf8');
      assert.ok(installerText.includes('function Find-JavaExe([int]$MinimumMajor'),
        'Find-JavaExe must take the pinned Java minimum');
      assert.ok(installerText.includes('binary/latest/" + $MinimumMajor'),
        'bootstrap JRE URL must use the pinned Java minimum');
      assert.ok(!installerText.includes('binary/latest/21/'), 'bootstrap JRE URL must not hardcode Java 21');
      assert.ok(!installerText.includes('-ge 17'), 'Java adoption floor must not be the legacy 17');
      assert.ok(installerText.includes('FUGU_INSTALLER_TEST_MODE'),
        'the test-mode seam must be present in the installer');
      assert.ok(installerText.indexOf('testModeFabricRequired') >= 0 &&
        installerText.indexOf('testModeFabricRequired') < installerText.indexOf('Find-JavaExe $javaMinimum'),
        'test mode must fail on a missing Fabric version JSON before any Java execution path');
      assert.ok(installerText.includes('if ((-not $SkipLauncherOpen) -and $env:FUGU_INSTALLER_TEST_MODE -ne "1")'),
        'launcher/explorer startup must be skipped in test mode');
      assert.ok(installerText.includes('(-not $SkipDesktopShortcut) -and $env:FUGU_INSTALLER_TEST_MODE -ne "1"'),
        'desktop shortcut creation must be skipped in test mode');
      assert.ok(!installerText.includes('Msg.ContainsKey("configFailed")'),
        'the unreachable configFailed branch must be removed');
      const coreText = fs.readFileSync(path.join(REAL_CI, 'FuguInstallerCore.ps1'), 'utf8');
      assert.ok(coreText.includes('Test-FabricLoaderAtLeast ([string]$st.versionId)'),
        'pending resume must enforce the pinned Loader minimum');
      assert.ok(coreText.includes('CleanOnly and ForceNewInstance cannot be combined'),
        'core resolver must reject the CleanOnly/ForceNewInstance combination');
      assert.ok(coreText.includes('ignoring untrusted profile_pending'),
        'pending trust validation with a warning must exist in core');
      const messages = readJson(path.join(REAL_CI, 'messages.ja.json'));
      const oldKeys = [
        'title', 'cleanTitle', 'needMinecraftFolder', 'needJava', 'downloadingJre', 'jreFailed',
        'payloadMissing', 'hashMismatch', 'fabricSkip', 'reuseFabric', 'fabricInstall', 'fabricFail',
        'copyMods', 'cleanMods', 'movedMods', 'lockedMods', 'globalModsWarn', 'cleanedGlobal',
        'fabricCache', 'writeServers', 'writeProfile', 'needProfileOpenOnce', 'shortcut', 'done',
        'doneReuse', 'doneReuseFugu', 'cleanNothing', 'keys', 'closeGame', 'gameRunning',
        'gameRunningList', 'gameClosing', 'gameClosed', 'updateAvailable', 'thisVersion', 'latestVersion'
      ];
      for (const k of oldKeys) {
        assert.ok(Object.prototype.hasOwnProperty.call(messages, k), `messages.ja.json must keep existing key: ${k}`);
      }
      const newKeys = [
        'confirmClosePrompt', 'confirmCloseYes', 'closeAborted', 'closeAbortedNonInteractive',
        'cleanDone', 'cleanDoneWipe', 'cleanForceNewConflict', 'testModeFabricRequired',
        'copyFailed', 'configFailed', 'rollbackDone', 'rollbackFailed', 'backupCreated',
        'moveFailed', 'logPath', 'updateCheckFailed', 'profileResume', 'serversParseFailed',
        'serversBackup', 'profileBackup', 'jreFailed', 'coreMissing', 'launcherFailed', 'stateWriteFailed'
      ];
      for (const k of newKeys) {
        assert.ok(Object.prototype.hasOwnProperty.call(messages, k), `messages.ja.json must define new key: ${k}`);
      }
    });

    test('20. integration: test mode refuses a missing Fabric version JSON without running Java or downloading', () => {
      const scn = makeScenario(root, 't20-fabric-guard');
      writeProfiles(scn.mcDir, {});
      // Deliberately no placeFabricVersion(): the pinned version is missing.
      const res = scn.runInstaller([]);
      assert.notEqual(res.status, 0, `test mode without a pre-placed Fabric version must fail:\n${combined(res)}`);
      assert.ok(combined(res).includes('テストモードでは Fabric バージョン JSON を事前配置してください'),
        `test-mode Fabric guard message must be shown:\n${combined(res)}`);
      assert.ok(!combined(res).includes('導入用の Java をダウンロードしています'),
        'test mode must not attempt a JRE download');
      assert.ok(!fs.existsSync(path.join(scn.mcDir, 'versions', 'fabric-loader-0.19.3-26.2', 'fabric-loader-0.19.3-26.2.json')),
        'no Fabric version JSON may be created in test mode');
      assert.ok(!fs.existsSync(path.join(scn.mcDir, 'fugu-client', 'mods', scn.fx.compName)),
        'no Companion payload may be placed when the Fabric guard fails');
    });

    test('21. integration: rollback restores the first same-name old jar when the second placement fails', () => {
      const scn = makeScenario(root, 't21-rollback');
      writeProfiles(scn.mcDir, {});
      placeFabricVersion(scn.mcDir);
      const dedicated = path.join(scn.mcDir, 'fugu-client');
      const modsDir = path.join(dedicated, 'mods');
      // First payload (Fabric API): a same-name old jar that gets backed up.
      const wrongApi = writeModJar(path.join(modsDir, scn.fx.apiName), 'fabric-api', 'rollback-wrong-api');
      const shaWrongApi = sha256File(wrongApi);
      // Second payload (Companion): its destination is a directory, so the
      // transaction fails while handling the second file.
      const compDestDir = path.join(modsDir, scn.fx.compName);
      fs.mkdirSync(compDestDir, { recursive: true });
      const res = scn.runInstaller([]);
      assert.notEqual(res.status, 0, `the injected placement failure must abort non-zero:\n${combined(res)}`);
      assert.ok(combined(res).includes('ロールバック完了'),
        `rollback completion must be reported:\n${combined(res)}`);
      assert.ok(!combined(res).includes('プレイしてください'),
        `no success message may be shown after a rollback:\n${combined(res)}`);
      assertFileSha(path.join(modsDir, scn.fx.apiName), shaWrongApi,
        'the first same-name old jar must be restored to its original place with its original SHA-256');
      assert.ok(fs.existsSync(compDestDir) && fs.statSync(compDestDir).isDirectory(),
        'the injected directory destination must remain untouched');
      const state = readJson(path.join(dedicated, '.fugu-install-state.json'));
      assert.equal(state.status, 'profile_pending', 'a rolled-back install must stay resumable');
    });

    test('22. integration: -CleanOnly combined with -ForceNewInstance is a clear non-zero error', () => {
      const scn = makeScenario(root, 't22-clean-force-conflict');
      writeProfiles(scn.mcDir, {});
      placeFabricVersion(scn.mcDir);
      const before = snapshotTree(scn.mcDir);
      const res = scn.runInstaller(['-CleanOnly', '-ForceNewInstance']);
      assert.notEqual(res.status, 0, `-CleanOnly -ForceNewInstance must fail:\n${combined(res)}`);
      assert.ok(combined(res).includes('併用できません'),
        `the combination error must be explained:\n${combined(res)}`);
      assert.deepEqual(snapshotTree(scn.mcDir), before, 'the rejected combination must not change any file');
    });

    console.log(`\nAll ${passed} tests passed.`);
    fs.rmSync(root, { recursive: true, force: true });
  } catch (err) {
    console.error(`\nFAIL after ${passed} passed. Fixture kept at: ${root}`);
    console.error(err);
    process.exit(1);
  }
}

runTests();
