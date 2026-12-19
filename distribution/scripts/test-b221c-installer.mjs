import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const REAL_SCRIPTS = __dirname;

const STARTER_GUIDE_NAME = 'はじめにお読みください.txt';
const BUILD_INSTALLER = path.join(REAL_SCRIPTS, 'build-client-installer.ps1');
const BUILD_UNIFIED = path.join(REAL_SCRIPTS, 'build-unified-resourcepack.ps1');
const TEMP_PARENT = 'C:\\Users\\12100f\\AppData\\Local\\Temp\\opencode';
const PS_TIMEOUT_MS = 180000;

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
function runPsFile(scriptPath, args = [], extraEnv = {}) {
  const env = { ...process.env, ...extraEnv };
  delete env.FUGU_OP_LOCK_TOKEN;
  const res = spawnSync(
    'powershell.exe',
    ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', scriptPath, ...args],
    { encoding: 'utf8', timeout: PS_TIMEOUT_MS, env }
  );
  return res;
}
function runPsFileRaw(scriptPath, args = [], extraEnv = {}) {
  // Like runPsFile but keeps an explicitly supplied FUGU_OP_LOCK_TOKEN
  // (used to prove that an invalid token string alone cannot pass the gate).
  const env = { ...process.env, ...extraEnv };
  if (!Object.prototype.hasOwnProperty.call(extraEnv, 'FUGU_OP_LOCK_TOKEN')) {
    delete env.FUGU_OP_LOCK_TOKEN;
  }
  return spawnSync(
    'powershell.exe',
    ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', scriptPath, ...args],
    { encoding: 'utf8', timeout: PS_TIMEOUT_MS, env }
  );
}
function combined(res) {
  return `${res.stdout ?? ''}\n${res.stderr ?? ''}`;
}

// B-282: every flat self-update field in latest.json must describe the
// verified Companion/Fabric API jars placed in downloads/.
function assertSelfUpdateLatestFields(latest, exp) {
  assert.equal(latest.companionVersion, exp.companionVersion, 'latest companionVersion mismatch');
  assert.equal(latest.companionFilename, exp.companionFilename, 'latest companionFilename mismatch');
  assert.equal(latest.companionUrl, `https://www.knt5.com/downloads/${exp.companionFilename}`, 'latest companionUrl mismatch');
  assert.equal(latest.companionPath, `downloads/${exp.companionFilename}`, 'latest companionPath mismatch');
  assert.equal(latest.companionSha256, exp.companionSha256, 'latest companionSha256 mismatch');
  assert.equal(latest.companionSizeBytes, exp.companionSizeBytes, 'latest companionSizeBytes mismatch');
  assert.equal(latest.fabricApiVersion, exp.fabricApiVersion, 'latest fabricApiVersion mismatch');
  assert.equal(latest.fabricApiFilename, exp.fabricApiFilename, 'latest fabricApiFilename mismatch');
  assert.equal(latest.fabricApiUrl, `https://www.knt5.com/downloads/${exp.fabricApiFilename}`, 'latest fabricApiUrl mismatch');
  assert.equal(latest.fabricApiPath, `downloads/${exp.fabricApiFilename}`, 'latest fabricApiPath mismatch');
  assert.equal(latest.fabricApiSha256, exp.fabricApiSha256, 'latest fabricApiSha256 mismatch');
  assert.equal(latest.fabricApiSizeBytes, exp.fabricApiSizeBytes, 'latest fabricApiSizeBytes mismatch');
}

// Minimal ZIP reader (central directory) for synthetic artifacts.
function readZipEntries(zipPath) {
  const buf = fs.readFileSync(zipPath);
  let eocd = -1;
  for (let i = buf.length - 22; i >= 0; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
  }
  assert.ok(eocd >= 0, `EOCD not found in ${zipPath}`);
  const count = buf.readUInt16LE(eocd + 10);
  let offset = buf.readUInt32LE(eocd + 16);
  const entries = new Map();
  for (let n = 0; n < count; n++) {
    assert.equal(buf.readUInt32LE(offset), 0x02014b50, 'bad central header');
    const method = buf.readUInt16LE(offset + 10);
    const compSize = buf.readUInt32LE(offset + 20);
    const nameLen = buf.readUInt16LE(offset + 28);
    const extraLen = buf.readUInt16LE(offset + 30);
    const commentLen = buf.readUInt16LE(offset + 32);
    const localOffset = buf.readUInt32LE(offset + 42);
    const name = buf.toString('utf8', offset + 46, offset + 46 + nameLen);
    const lNameLen = buf.readUInt16LE(localOffset + 26);
    const lExtraLen = buf.readUInt16LE(localOffset + 28);
    const dataStart = localOffset + 30 + lNameLen + lExtraLen;
    const comp = buf.subarray(dataStart, dataStart + compSize);
    const data = method === 8 ? zlib.inflateRawSync(comp) : Buffer.from(comp);
    entries.set(name, data);
    offset += 46 + nameLen + extraLen + commentLen;
  }
  return entries;
}

function snapshotTree(rootDir) {
  const out = [];
  function walk(dir) {
    const names = fs.readdirSync(dir).sort();
    for (const name of names) {
      const full = path.join(dir, name);
      const st = fs.statSync(full);
      if (st.isDirectory()) {
        walk(full);
      } else {
        out.push({
          rel: path.relative(rootDir, full).replace(/\\/g, '/'),
          size: st.size,
          mtimeMs: Math.round(st.mtimeMs),
          sha256: sha256File(full)
        });
      }
    }
  }
  if (fs.existsSync(rootDir)) walk(rootDir);
  out.sort((a, b) => (a.rel < b.rel ? -1 : 1));
  return out;
}

function makeInstallerRepo(rootDir, opts = {}) {
  const dist = path.join(rootDir, 'distribution');
  const scriptsDir = path.join(dist, 'scripts');
  fs.mkdirSync(scriptsDir, { recursive: true });
  for (const f of ['build-client-installer.ps1', 'build-unified-resourcepack.ps1', 'fugu-env.ps1']) {
    fs.copyFileSync(path.join(REAL_SCRIPTS, f), path.join(scriptsDir, f));
  }
  writeFile(path.join(rootDir, 'settings.gradle.kts'), '// synthetic fixture\n');

  const fabricApiBytes = Buffer.from('synthetic-fabric-api-jar-bytes');
  const fabricApiSha = sha256Buf(fabricApiBytes);
  const installerJarBytes = Buffer.from('synthetic-fabric-installer-jar');
  const installerExeBytes = Buffer.from('synthetic-fabric-installer-exe');
  const companionFilename = 'FuguCompanion-0.1.0-S9.jar';
  const candidateBytes = Buffer.from('candidate-companion-jar-bytes-v2');
  const candidateSha = sha256Buf(candidateBytes);
  const baselineCompanionSha = opts.matchBaseline ? candidateSha : sha256Buf(Buffer.from('baseline-companion-not-candidate'));

  const pins = {
    schemaVersion: 1,
    packName: 'Fugu',
    packVersion: '0.1.0-S9',
    profileName: 'Fugu',
    profileId: 'fugu',
    instanceFolder: 'fugu-client',
    minecraft: '26.2',
    fabricLoader: '0.19.3',
    fabricVersionId: 'fabric-loader-0.19.3-26.2',
    javaMinimum: 25,
    clientContractId: 'cc-s0-s3-v1',
    fabricApi: {
      version: '9.9.9',
      filename: 'fabric-api-9.9.9.jar',
      url: 'https://example.invalid/fabric-api.jar',
      sha256: fabricApiSha,
      license: 'Apache-2.0'
    },
    fabricInstaller: {
      version: '1.1.2',
      jarUrl: 'https://example.invalid/fabric-installer.jar',
      jarSha256: sha256Buf(installerJarBytes),
      exeUrl: 'https://example.invalid/fabric-installer.exe',
      exeSha256: sha256Buf(installerExeBytes),
      license: 'Apache-2.0'
    },
    companion: { filename: companionFilename, gradleTask: ':fugu-companion-fabric:jar', license: 'All-Rights-Reserved' },
    servers: [{ name: 'Fugu', ip: '127.0.0.1', acceptTextures: 1 }]
  };

  const ciDir = path.join(dist, 'client-installer');
  for (const [name, content] of [
    ['Install.bat', '@echo off\r\n'],
    ['Clean-Mods.bat', '@echo off\r\n'],
    ['Install-FuguClient.ps1', '# synthetic\n'],
    ['FuguInstallerCore.ps1', '# synthetic core\n'],
    ['messages.ja.json', '{}\n'],
    ['LICENSES.txt', 'synthetic licenses\n'],
    ['README.txt', 'synthetic readme\n'],
    ['README-ja.txt', 'synthetic readme ja\n'],
    [STARTER_GUIDE_NAME, 'synthetic starter guide\n']
  ]) {
    writeFile(path.join(ciDir, name), content);
  }
  writeFile(path.join(ciDir, 'pins.json'), JSON.stringify(pins, null, 2) + '\n');
  writeFile(path.join(ciDir, 'version.json'), JSON.stringify({
    installerVersion: '1.0.5',
    channelUrl: 'https://www.knt5.com/client/latest.json',
    pageUrl: 'https://www.knt5.com/fugu#install',
    updatedAt: '2026-01-01T00:00:00Z'
  }, null, 2) + '\n');
  if (!opts.omitBaselineManifest) {
    writeFile(path.join(ciDir, 'installer-manifest.json'), JSON.stringify({
      schemaVersion: 1,
      installerVersion: opts.manifestVersion || '1.0.5',
      fabricApi: { filename: pins.fabricApi.filename, sha256: fabricApiSha },
      companion: { filename: companionFilename, sha256: baselineCompanionSha }
    }, null, 2) + '\n');
  }
  writeFile(path.join(ciDir, 'releases.json'), JSON.stringify([{
    installerVersion: '1.0.5',
    releasedAt: '2026-01-01T00:00:00Z',
    notes: 'baseline',
    sha256: '0'.repeat(64),
    downloadName: 'FuguClientInstaller-1.0.5.zip',
    sizeBytes: 123
  }], null, 2) + '\n');

  const payloadDir = path.join(ciDir, 'payload');
  writeFile(path.join(payloadDir, 'fabric-installer.jar'), opts.corruptBaselineJar ? Buffer.from('corrupted-jar') : installerJarBytes);
  writeFile(path.join(payloadDir, 'fabric-installer.exe'), installerExeBytes);
  if (!opts.omitBaselineApi) {
    writeFile(path.join(payloadDir, 'mods', pins.fabricApi.filename), fabricApiBytes);
  }
  writeFile(path.join(payloadDir, 'mods', 'StaleLegacy-1.0.0.jar'), Buffer.from('stale repo jar must survive'));
  writeFile(path.join(payloadDir, '.gitkeep'), '');

  const packwizDir = path.join(dist, 'packwiz');
  writeFile(path.join(packwizDir, 'pack.toml'), 'name = "fugu-client"\n');
  writeFile(path.join(packwizDir, 'index.toml'), 'hash-format = "sha256"\n');
  writeFile(path.join(packwizDir, 'mods', 'fabric-api.pw.toml'), 'name = "Fabric API"\n');
  writeFile(path.join(packwizDir, 'mods', 'fugu-companion.pw.toml'), 'name = "Fugu Companion"\n');
  writeFile(path.join(packwizDir, 'mods', 'StalePackwiz.jar'), Buffer.from('stale repo packwiz jar must survive'));

  const siteDir = path.join(dist, 'patchnotes-site');
  writeFile(path.join(siteDir, 'client', 'latest.json'), JSON.stringify({
    schemaVersion: 1,
    installerVersion: opts.latestVersion || '1.0.5',
    companionFilename: opts.latestCompanionFilename || companionFilename,
    sha256: '0'.repeat(64),
    sizeBytes: 123
  }, null, 2) + '\n');
  writeFile(path.join(siteDir, 'downloads', '.gitkeep'), '');

  const rpRoot = path.join(dist, 'resourcepack');
  writeFile(path.join(rpRoot, 'fugu-cooking', 'assets', 'minecraft', 'items', 'paper.json'), '{}\n');
  writeFile(path.join(rpRoot, 'fugu-raid', 'assets', 'fugu_raid', 'items', 'raid_key.json'), '{}\n');
  writeFile(path.join(rpRoot, 'fugu-lounge', 'assets', 'fugu_lounge', 'items', 'billiard_table_west_green.json'), '{}\n');
  writeFile(path.join(rpRoot, 'fugu-potions', 'assets', 'fugu_potions', 'items', 'alchemy_furnace_body.json'), '{}\n');
  writeFile(path.join(rpRoot, 'fugu-cooking', 'assets', 'fugu_cooking', 'dummy.txt'), 'dummy\n');

  // JDK dummy so Get-FuguJavaHome succeeds without a real JDK in the fixture.
  writeFile(path.join(rootDir, 'tools', 'jdk-25', 'bin', 'java.exe'), Buffer.from('dummy'));

  const buildRoot = path.join(rootDir, 'build-root');
  writeFile(path.join(buildRoot, 'fugu-companion-fabric', 'libs', companionFilename), candidateBytes);

  return {
    rootDir,
    dist,
    ciDir,
    scriptsDir,
    buildRoot,
    pins,
    fabricApiSha,
    candidateSha,
    baselineCompanionSha,
    companionFilename
  };
}

// Isolated builds always redirect FUGU_BUILD_ROOT under the isolation root
// (even with -SkipBuild), so pre-place the companion snapshot jar there.
function seedIsoSnapshot(fxLike, iso) {
  const srcJar = path.join(fxLike.buildRoot, 'fugu-companion-fabric', 'libs', fxLike.companionFilename);
  const dstJar = path.join(iso, 'build-root', 'fugu-companion-fabric', 'libs', fxLike.companionFilename);
  writeFile(dstJar, fs.readFileSync(srcJar));
}

function snapshotFourTrees(fx) {
  const snap = {};
  for (const tree of ['client-installer', 'packwiz', 'patchnotes-site', 'resourcepack']) {
    snap[tree] = snapshotTree(path.join(fx.dist, tree));
  }
  return snap;
}

function runTests() {
  fs.mkdirSync(TEMP_PARENT, { recursive: true });
  const root = fs.mkdtempSync(path.join(TEMP_PARENT, 'fugu-b221c-'));
  let passed = 0;
  function test(name, fn) {
    fn();
    passed += 1;
    console.log(`PASS [${passed}]: ${name}`);
  }

  try {
    const fx = makeInstallerRepo(path.join(root, 'repo-main'));
    const envFx = { FUGU_BUILD_ROOT: fx.buildRoot };
    const isoBase = path.join(root, 'iso');
    fs.mkdirSync(isoBase, { recursive: true });

    test('1. static: legacy gacha pack call abolished, isolation params present', () => {
      const installerText = fs.readFileSync(BUILD_INSTALLER, 'utf8');
      assert.ok(!installerText.includes('build-gacha-resourcepack'), 'build-client-installer must not call the legacy gacha pack builder');
      assert.ok(installerText.includes('[string]$OutputBaseDir'), 'missing -OutputBaseDir parameter');
      assert.ok(installerText.includes('[string]$PinsPath'), 'missing -PinsPath parameter');
      const unifiedText = fs.readFileSync(BUILD_UNIFIED, 'utf8');
      assert.ok(unifiedText.includes('[string]$OutDir'), 'build-unified missing -OutDir parameter');
      assert.ok(unifiedText.includes('buildId'), 'build-unified manifest must carry buildId');
      assert.ok(unifiedText.includes('sha256'), 'build-unified manifest must carry sha256');
    });

    const beforeSnap = snapshotFourTrees(fx);

    test('2. unified pack: -OutDir isolated build emits buildId + sha256 matching the zip', () => {
      const outDir = path.join(isoBase, 'unified-out');
      const res = runPsFile(path.join(fx.scriptsDir, 'build-unified-resourcepack.ps1'), ['-OutDir', outDir], envFx);
      assert.equal(res.status, 0, combined(res));
      const zipPath = path.join(outDir, 'FuguUnifiedPack.zip');
      const manifest = readJson(path.join(outDir, 'FuguUnifiedPack.manifest.json'));
      assert.ok(manifest.buildId && manifest.buildId.length > 0, 'manifest buildId missing');
      assert.equal(manifest.sha256, sha256File(zipPath), 'manifest sha256 must equal zip sha256');
      assert.ok(manifest.entryCount >= 5, 'entryCount too small');
      const entries = readZipEntries(zipPath);
      for (const req of ['pack.mcmeta', 'assets/minecraft/items/paper.json', 'assets/fugu_raid/items/raid_key.json']) {
        assert.ok(entries.has(req), `zip missing ${req}`);
      }
      assert.ok(!fs.existsSync(path.join(fx.dist, 'resourcepack', 'FuguUnifiedPack.zip')), 'repository resourcepack tree must stay untouched');
    });

    test('3. unified pack: duplicate asset fails closed and removes stale artifacts', () => {
      const miniRoot = path.join(root, 'repo-dup');
      const miniScripts = path.join(miniRoot, 'distribution', 'scripts');
      fs.mkdirSync(miniScripts, { recursive: true });
      fs.copyFileSync(BUILD_UNIFIED, path.join(miniScripts, 'build-unified-resourcepack.ps1'));
      writeFile(path.join(miniRoot, 'distribution', 'resourcepack', 'pack-a', 'assets', 'dup.txt'), 'a\n');
      writeFile(path.join(miniRoot, 'distribution', 'resourcepack', 'pack-b', 'assets', 'dup.txt'), 'b\n');
      const outDir = path.join(root, 'iso-dup-out');
      writeFile(path.join(outDir, 'FuguUnifiedPack.zip'), Buffer.from('stale'));
      writeFile(path.join(outDir, 'FuguUnifiedPack.manifest.json'), '{}\n');
      const res = runPsFile(path.join(miniScripts, 'build-unified-resourcepack.ps1'), ['-OutDir', outDir], envFx);
      assert.notEqual(res.status, 0, 'duplicate assets must fail');
      assert.ok(!fs.existsSync(path.join(outDir, 'FuguUnifiedPack.zip')), 'stale zip must be removed on failure');
      assert.ok(!fs.existsSync(path.join(outDir, 'FuguUnifiedPack.manifest.json')), 'stale manifest must be removed on failure');
    });

    test('4. installer isolated new version: full isolation, type-wise hashes, jar sweep', () => {
      const iso = path.join(isoBase, 'inst-106');
      // Pre-seed stale jars that the sweep must remove from both mods dirs.
      writeFile(path.join(iso, 'payload', 'mods', 'StaleIso.jar'), Buffer.from('stale iso'));
      writeFile(path.join(iso, 'packwiz', 'mods', 'StalePackwizIso.jar'), Buffer.from('stale pw iso'));
      seedIsoSnapshot(fx, iso);
      const res = runPsFile(path.join(fx.scriptsDir, 'build-client-installer.ps1'), [
        '-OutputBaseDir', iso, '-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.6'
      ], envFx);
      assert.equal(res.status, 0, combined(res));
      // Even with -SkipBuild, TEMP/GRADLE_USER_HOME/FUGU_BUILD_ROOT are isolated.
      assert.ok(combined(res).includes(path.join(iso, 'tmp')), 'isolated TEMP must be logged under OutputBaseDir');
      assert.ok(combined(res).includes(path.join(iso, 'gradle-home')), 'isolated GRADLE_USER_HOME must be logged under OutputBaseDir');
      assert.ok(combined(res).includes(path.join(iso, 'build-root')), 'isolated FUGU_BUILD_ROOT must be logged under OutputBaseDir');
      assert.ok(fs.existsSync(path.join(iso, 'tmp')), 'isolated tmp dir must be created');

      const zipPath = path.join(iso, 'out', 'FuguClientInstaller-1.0.6.zip');
      assert.ok(fs.existsSync(zipPath), 'versioned zip missing');
      assert.equal(sha256File(path.join(iso, 'out', 'FuguClientInstaller.zip')), sha256File(zipPath), 'latest zip copy must equal versioned zip');
      const zipSha = sha256File(zipPath);
      const entries = readZipEntries(zipPath);
      assert.equal(sha256Buf(entries.get(`payload/mods/${fx.companionFilename}`)), fx.candidateSha, 'zip companion jar sha mismatch');
      assert.equal(sha256Buf(entries.get(`payload/mods/${fx.pins.fabricApi.filename}`)), fx.fabricApiSha, 'zip fabricApi sha mismatch');
      const zipManifest = JSON.parse(entries.get('installer-manifest.json').toString('utf8'));
      assert.equal(zipManifest.installerVersion, '1.0.6');
      assert.equal(zipManifest.companion.sha256, fx.candidateSha);
      assert.equal(zipManifest.fabricApi.sha256, fx.fabricApiSha);
      const zipVersion = JSON.parse(entries.get('version.json').toString('utf8'));
      assert.equal(zipVersion.installerVersion, '1.0.6');
      const zipPins = JSON.parse(entries.get('pins.json').toString('utf8'));
      assert.equal(zipPins.companion.filename, fx.companionFilename);

      const mrpackEntries = readZipEntries(path.join(iso, 'out', 'Fugu-1.0.6.mrpack'));
      assert.equal(sha256Buf(mrpackEntries.get(`overrides/mods/${fx.companionFilename}`)), fx.candidateSha, 'mrpack companion sha mismatch');
      const mrIndex = JSON.parse(mrpackEntries.get('modrinth.index.json').toString('utf8'));
      assert.equal(mrIndex.versionId, '1.0.6');
      assert.equal(mrIndex.files[0].hashes.sha256, fx.fabricApiSha);
      const mrInstallProps = mrpackEntries.get('overrides/config/fugu-companion/install.properties').toString('utf8');
      for (const line of ['installerVersion=1.0.6', 'channelUrl=https://www.knt5.com/client/latest.json', 'pageUrl=https://www.knt5.com/fugu#install', 'updateCheck=true']) {
        assert.ok(mrInstallProps.includes(line), `mrpack install.properties missing line: ${line}`);
      }

      const latest = readJson(path.join(iso, 'site-preview', 'client', 'latest.json'));
      assert.equal(latest.installerVersion, '1.0.6');
      assert.equal(latest.sha256, zipSha, 'isolated latest sha256 must equal final zip');
      assert.equal(latest.sizeBytes, fs.statSync(zipPath).size);
      assert.ok(fs.existsSync(path.join(iso, 'site-preview', 'downloads', 'FuguClientInstaller-1.0.6.zip')), 'site-preview download zip missing');
      assert.ok(fs.existsSync(path.join(iso, 'site-preview', 'downloads', 'Fugu-1.0.6.mrpack')), 'site-preview mrpack missing');
      // B-282: isolated preview downloads also carry the verified jars
      // described by latest.json (companion/fabricApi flat fields).
      const isoCompanionJar = path.join(iso, 'site-preview', 'downloads', fx.companionFilename);
      const isoApiJar = path.join(iso, 'site-preview', 'downloads', fx.pins.fabricApi.filename);
      assert.equal(sha256File(isoCompanionJar), fx.candidateSha, 'isolated preview companion jar sha mismatch');
      assert.equal(sha256File(isoApiJar), fx.fabricApiSha, 'isolated preview fabricApi jar sha mismatch');
      assert.equal(latest.companionFilename, fx.companionFilename);
      assertSelfUpdateLatestFields(latest, {
        companionVersion: '0.1.0-S9',
        companionFilename: fx.companionFilename,
        companionSha256: fx.candidateSha,
        companionSizeBytes: fs.statSync(isoCompanionJar).size,
        fabricApiVersion: fx.pins.fabricApi.version,
        fabricApiFilename: fx.pins.fabricApi.filename,
        fabricApiSha256: fx.fabricApiSha,
        fabricApiSizeBytes: fs.statSync(isoApiJar).size
      });

      const releases = readJson(path.join(iso, 'releases.json'));
      const rel106 = releases.find((r) => r.installerVersion === '1.0.6');
      assert.ok(rel106 && rel106.sha256 === zipSha, 'isolated releases entry must match final zip');
      assert.ok(releases.some((r) => r.installerVersion === '1.0.5'), 'baseline release history must be preserved');

      const isoManifest = readJson(path.join(iso, 'installer-manifest.json'));
      assert.equal(isoManifest.installerVersion, '1.0.6');
      assert.equal(isoManifest.companion.sha256, fx.candidateSha);
      assert.equal(readJson(path.join(iso, 'version.json')).installerVersion, '1.0.6');
      assert.equal(sha256File(path.join(iso, 'packwiz', 'mods', fx.companionFilename)), fx.candidateSha, 'packwiz companion jar sha mismatch');

      assert.ok(!fs.existsSync(path.join(iso, 'payload', 'mods', 'StaleIso.jar')), 'stale payload jar must be swept');
      assert.ok(!fs.existsSync(path.join(iso, 'packwiz', 'mods', 'StalePackwizIso.jar')), 'stale packwiz jar must be swept');
      assert.ok(fs.existsSync(path.join(fx.ciDir, 'payload', 'mods', 'StaleLegacy-1.0.0.jar')), 'repository payload must remain untouched');
    });

    test('5. installer isolated without -SkipSiteCopy still writes only site-preview', () => {
      const iso = path.join(isoBase, 'inst-107');
      seedIsoSnapshot(fx, iso);
      const res = runPsFile(path.join(fx.scriptsDir, 'build-client-installer.ps1'), [
        '-OutputBaseDir', iso, '-SkipBuild', '-SkipDownload', '-InstallerVersion', '1.0.7'
      ], envFx);
      assert.equal(res.status, 0, combined(res));
      const latest = readJson(path.join(iso, 'site-preview', 'client', 'latest.json'));
      assert.equal(latest.installerVersion, '1.0.7');
      // B-282: the preview is generated even without -SkipSiteCopy,
      // including both verified download jars and their latest.json fields.
      const iso107CompanionJar = path.join(iso, 'site-preview', 'downloads', fx.companionFilename);
      const iso107ApiJar = path.join(iso, 'site-preview', 'downloads', fx.pins.fabricApi.filename);
      assert.equal(sha256File(iso107CompanionJar), fx.candidateSha, 'isolated (no SkipSiteCopy) companion jar sha mismatch');
      assert.equal(sha256File(iso107ApiJar), fx.fabricApiSha, 'isolated (no SkipSiteCopy) fabricApi jar sha mismatch');
      assertSelfUpdateLatestFields(latest, {
        companionVersion: '0.1.0-S9',
        companionFilename: fx.companionFilename,
        companionSha256: fx.candidateSha,
        companionSizeBytes: fs.statSync(iso107CompanionJar).size,
        fabricApiVersion: fx.pins.fabricApi.version,
        fabricApiFilename: fx.pins.fabricApi.filename,
        fabricApiSha256: fx.fabricApiSha,
        fabricApiSizeBytes: fs.statSync(iso107ApiJar).size
      });
    });

    test('6. installer -PinsPath override is honoured in isolation', () => {
      const altPins = { ...fx.pins, companion: { ...fx.pins.companion, filename: 'FuguCompanion-9.9.9.jar' } };
      const altPath = path.join(root, 'alt-pins.json');
      writeFile(altPath, JSON.stringify(altPins, null, 2) + '\n');
      const iso = path.join(isoBase, 'inst-108');
      // B-282 patrol D P2-5: the snapshot jar name must equal the
      // effective pins filename, so seed it under the alt name (the
      // candidate bytes are unchanged, keeping the override intent).
      writeFile(
        path.join(iso, 'build-root', 'fugu-companion-fabric', 'libs', 'FuguCompanion-9.9.9.jar'),
        fs.readFileSync(path.join(fx.buildRoot, 'fugu-companion-fabric', 'libs', fx.companionFilename))
      );
      const res = runPsFile(path.join(fx.scriptsDir, 'build-client-installer.ps1'), [
        '-OutputBaseDir', iso, '-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.8', '-PinsPath', altPath
      ], envFx);
      assert.equal(res.status, 0, combined(res));
      const entries = readZipEntries(path.join(iso, 'out', 'FuguClientInstaller-1.0.8.zip'));
      assert.equal(sha256Buf(entries.get('payload/mods/FuguCompanion-9.9.9.jar')), fx.candidateSha);
      const isoManifest = readJson(path.join(iso, 'installer-manifest.json'));
      assert.equal(isoManifest.companion.filename, 'FuguCompanion-9.9.9.jar');
      // B-282: companionVersion is captured from the effective (-PinsPath)
      // filename, and the preview downloads carry that exact jar name.
      const altLatest = readJson(path.join(iso, 'site-preview', 'client', 'latest.json'));
      const altCompanionJar = path.join(iso, 'site-preview', 'downloads', 'FuguCompanion-9.9.9.jar');
      assert.equal(sha256File(altCompanionJar), fx.candidateSha, 'alt-pins preview companion jar sha mismatch');
      assertSelfUpdateLatestFields(altLatest, {
        companionVersion: '9.9.9',
        companionFilename: 'FuguCompanion-9.9.9.jar',
        companionSha256: fx.candidateSha,
        companionSizeBytes: fs.statSync(altCompanionJar).size,
        fabricApiVersion: fx.pins.fabricApi.version,
        fabricApiFilename: fx.pins.fabricApi.filename,
        fabricApiSha256: fx.fabricApiSha,
        fabricApiSizeBytes: fs.statSync(path.join(iso, 'site-preview', 'downloads', fx.pins.fabricApi.filename)).size
      });
    });

    test('7. same-version foreign artifact refused before packaging (VERSION_ARTIFACT_MISMATCH)', () => {
      const iso = path.join(isoBase, 'inst-same');
      seedIsoSnapshot(fx, iso);
      const resNoBump = runPsFile(path.join(fx.scriptsDir, 'build-client-installer.ps1'), [
        '-OutputBaseDir', iso, '-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-NoBump'
      ], envFx);
      assert.notEqual(resNoBump.status, 0, '-NoBump regeneration must be refused');
      assert.ok(combined(resNoBump).includes('VERSION_ARTIFACT_MISMATCH'), combined(resNoBump));
      assert.ok(!fs.existsSync(path.join(iso, 'out', 'FuguClientInstaller-1.0.5.zip')), 'no zip may be packaged for refused same-version build');

      const resExplicit = runPsFile(path.join(fx.scriptsDir, 'build-client-installer.ps1'), [
        '-OutputBaseDir', iso, '-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.5'
      ], envFx);
      assert.notEqual(resExplicit.status, 0, 'existing -InstallerVersion must be refused');
      assert.ok(combined(resExplicit).includes('VERSION_ARTIFACT_MISMATCH'), combined(resExplicit));
    });

    test('8. releases entry without baseline manifest refused (BASELINE_MANIFEST_MISSING)', () => {
      const fx2 = makeInstallerRepo(path.join(root, 'repo-nomanifest'), { omitBaselineManifest: true });
      const iso = path.join(isoBase, 'inst-nomanifest');
      seedIsoSnapshot(fx2, iso);
      const res = runPsFile(path.join(fx2.scriptsDir, 'build-client-installer.ps1'), [
        '-OutputBaseDir', iso, '-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-NoBump'
      ], { FUGU_BUILD_ROOT: fx2.buildRoot });
      assert.notEqual(res.status, 0);
      assert.ok(combined(res).includes('BASELINE_MANIFEST_MISSING'), combined(res));
    });

    test('9. -SkipDownload baseline SHA mismatch and missing file fail closed', () => {
      const fx3 = makeInstallerRepo(path.join(root, 'repo-badsha'), { corruptBaselineJar: true });
      seedIsoSnapshot(fx3, path.join(isoBase, 'inst-badsha'));
      const resBad = runPsFile(path.join(fx3.scriptsDir, 'build-client-installer.ps1'), [
        '-OutputBaseDir', path.join(isoBase, 'inst-badsha'), '-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.6'
      ], { FUGU_BUILD_ROOT: fx3.buildRoot });
      assert.notEqual(resBad.status, 0, 'baseline SHA mismatch must fail closed');

      const fx4 = makeInstallerRepo(path.join(root, 'repo-missing'), { omitBaselineApi: true });
      seedIsoSnapshot(fx4, path.join(isoBase, 'inst-missing'));
      const resMiss = runPsFile(path.join(fx4.scriptsDir, 'build-client-installer.ps1'), [
        '-OutputBaseDir', path.join(isoBase, 'inst-missing'), '-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.6'
      ], { FUGU_BUILD_ROOT: fx4.buildRoot });
      assert.notEqual(resMiss.status, 0, 'missing baseline fabricApi must fail closed');
      assert.ok(combined(resMiss).includes('BASELINE_PAYLOAD_MISSING'), combined(resMiss));
    });

    // Fixture-tree snapshot (synthetic repo). The real-repository primary
    // evidence (4-tree diff 0 incl. ignored files) is the external G2A run.
    test('10. fixture four trees unchanged after isolated generation (real-repo primary evidence is external G2A)', () => {
      const afterSnap = snapshotFourTrees(fx);
      assert.deepEqual(afterSnap, beforeSnap);
    });

    test('11. harness/start gates present, slot-1 defaults removed (static)', () => {
      const read = (name) => fs.readFileSync(path.join(REAL_SCRIPTS, name), 'utf8');
      const startAll = read('start-all.ps1');
      assert.ok(startAll.includes('[string]$Target'), 'start-all must take -Target');
      assert.ok(startAll.includes('Resolve-FuguTargetIdentity'), 'start-all must classify the target');
      assert.ok(startAll.includes('Enter-FuguOpLock'), 'start-all must join the .fugu-infra gate');
      assert.ok(!startAll.includes('Desktop\\26.2'), 'start-all must not hardcode slot-1');

      for (const name of ['live-test.ps1', 'real-client-test.ps1']) {
        const text = read(name);
        assert.ok(text.includes('Enter-FuguOpLock'), `${name} must join the .fugu-infra gate`);
        assert.ok(text.includes('Resolve-FuguTargetIdentity'), `${name} must classify the target`);
        // Intent: no target/slot fallback. The only tolerated fallback line
        // is the B-239 level-name sanitize warning (falling back to world).
        for (const line of text.split(/\r?\n/).filter((l) => l.includes('falling back to'))) {
          assert.ok(
            line.includes('level-name') && line.includes('falling back to world'),
            `${name} must not fall back (only the level-name warning may): ${line.trim()}`
          );
        }
        assert.ok(!text.includes('Desktop\\26.2'), `${name} must not reference slot-1 directly`);
      }

      const slotsInit = read('verify-slots-init.ps1');
      assert.ok(slotsInit.includes('"/XD"') || slotsInit.includes('"/XD",'), 'verify-slots-init must use robocopy /XD');
      assert.ok(slotsInit.includes('".fugu-infra"'), 'verify-slots-init must exclude .fugu-infra from robocopy');
      assert.ok(slotsInit.includes('Enter-FuguOpLock'), 'verify-slots-init must join the destination gate');
      assert.ok(slotsInit.includes('lease is mandatory'), 'verify-slots-init must require a coord lease');

      for (const name of ['smoke-companion-required.ps1', 'verify-phase-a-claim-path.ps1', 'apply-discordsrv-chat-formats.ps1']) {
        const text = read(name);
        assert.ok(text.includes('Resolve-FuguTargetIdentity'), `${name} must classify the target`);
        assert.ok(text.includes('Enter-FuguOpLock'), `${name} must join the .fugu-infra gate`);
        assert.ok(!text.includes('Desktop\\26.2'), `${name} must not default to slot-1`);
      }

      const mapGw = read('start-map-gateway.ps1');
      assert.ok(mapGw.includes('Enter-FuguOpLock'), 'start-map-gateway must join the gate for managed targets');
      assert.ok(mapGw.includes('-AllowProduction'), 'start-map-gateway production refusal must remain');
    });

    test('12. PowerShell parse check for all owned scripts', () => {
      const owned = [
        'build-unified-resourcepack.ps1', 'build-client-installer.ps1', 'start-all.ps1',
        'start-map-gateway.ps1', 'live-test.ps1', 'real-client-test.ps1', 'verify-slots-init.ps1',
        'smoke-companion-required.ps1', 'verify-phase-a-claim-path.ps1', 'apply-discordsrv-chat-formats.ps1'
      ];
      for (const name of owned) {
        const target = path.join(REAL_SCRIPTS, name);
        const env = { ...process.env, FUGU_PARSE_FILE: target };
        delete env.FUGU_OP_LOCK_TOKEN;
        const res = spawnSync('powershell.exe', [
          '-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command',
          '$e=$null;$t=$null;[void][System.Management.Automation.Language.Parser]::ParseFile($env:FUGU_PARSE_FILE,[ref]$t,[ref]$e); if($e -and $e.Count -gt 0){ $e | ForEach-Object { Write-Host $_.Message }; exit 1 }'
        ], { encoding: 'utf8', timeout: PS_TIMEOUT_MS, env });
        assert.equal(res.status, 0, `${name}: ${res.stdout}\n${res.stderr}`);
      }
    });

    test('13. apply-discordsrv-chat-formats: maintenance re-entry + production separation', () => {
      const applyScript = path.join(REAL_SCRIPTS, 'apply-discordsrv-chat-formats.ps1');
      const applyText = fs.readFileSync(applyScript, 'utf8');
      assert.ok(applyText.includes('Get-FuguInheritedOpLockInfo'), 'parent inheritance must be validated via infra-common, not by token string alone');
      assert.ok(applyText.includes('PRODUCTION_PROTECTED'), 'production class branch missing');
      assert.ok(applyText.includes('-not $AllowProduction'), 'production must require explicit -AllowProduction');

      const oldMessages = 'MinecraftChatToDiscordMessageFormat: "old"\nDiscordToMinecraftChatMessageFormat: "old"\n';
      const patchedMarker = 'MinecraftChatToDiscordMessageFormat: "%message%"';

      // Synthetic isolated target held in IN_PROGRESS_STAGE maintenance.
      const tgt = path.join(root, 'apply-target');
      const messagesPath = path.join(tgt, 'plugins', 'DiscordSRV', 'messages.yml');
      writeFile(messagesPath, oldMessages);
      writeFile(path.join(tgt, '.fugu-infra', 'maintenance.lock.json'), JSON.stringify({
        schemaVersion: 1,
        instanceId: 'apply-test',
        state: 'IN_PROGRESS_STAGE',
        runId: 'stage-test-run',
        updatedAtUtc: '2026-01-01T00:00:00Z'
      }, null, 2) + '\n');

      // (a) Standalone run without a parent token -> refused, file untouched.
      const resAlone = runPsFile(applyScript, ['-Target', tgt]);
      assert.notEqual(resAlone.status, 0, 'IN_PROGRESS_STAGE without parent token must be refused');
      assert.ok(combined(resAlone).includes('REFUSAL'), combined(resAlone));
      assert.equal(fs.readFileSync(messagesPath, 'utf8'), oldMessages, 'refused run must not modify messages.yml');

      // (c) Bogus token string alone -> still refused (ownership validated).
      const resBogus = runPsFileRaw(applyScript, ['-Target', tgt], { FUGU_OP_LOCK_TOKEN: 'bogus-token:0000000000000000' });
      assert.notEqual(resBogus.status, 0, 'invalid parent token must not pass the maintenance gate');
      assert.equal(fs.readFileSync(messagesPath, 'utf8'), oldMessages, 'bogus-token run must not modify messages.yml');

      // (b) Valid parent Enter-FuguOpLock inheritance (child process via
      // holder) -> success even during IN_PROGRESS_STAGE.
      const infraCommon = path.join(REAL_SCRIPTS, 'lib', 'infra-common.ps1');
      const holderPath = path.join(root, 'apply-holder.ps1');
      writeFile(holderPath, [
        'param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$ChildScript)',
        '. ' + infraCommon.replace(/\\/g, '/'),
        '$lock = Enter-FuguOpLock -Target $Target -RunId "apply-parent-holder"',
        'try {',
        '  & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $ChildScript -Target $Target',
        '  exit $LASTEXITCODE',
        '} finally {',
        '  Release-FuguOpLock -Lock $lock',
        '}',
        ''
      ].join('\r\n'));
      const resParent = runPsFile(holderPath, ['-Target', tgt, '-ChildScript', applyScript]);
      assert.equal(resParent.status, 0, combined(resParent));
      assert.ok(fs.readFileSync(messagesPath, 'utf8').includes(patchedMarker), 'inherited run must patch messages.yml');

      // Production-named synthetic target: refused without the flag,
      // allowed with explicit -AllowProduction (gate still applies).
      const prodDir = path.join(root, '26.2 - synth-prod');
      const prodMessages = path.join(prodDir, 'plugins', 'DiscordSRV', 'messages.yml');
      writeFile(prodMessages, oldMessages);
      const resProdNoFlag = runPsFile(applyScript, ['-Target', prodDir]);
      assert.notEqual(resProdNoFlag.status, 0, 'production target without -AllowProduction must be refused');
      assert.ok(combined(resProdNoFlag).includes('production'), combined(resProdNoFlag));
      assert.equal(fs.readFileSync(prodMessages, 'utf8'), oldMessages);
      const resProdFlag = runPsFile(applyScript, ['-Target', prodDir, '-AllowProduction']);
      assert.equal(resProdFlag.status, 0, combined(resProdFlag));
      assert.ok(fs.readFileSync(prodMessages, 'utf8').includes(patchedMarker), 'explicit -AllowProduction run must patch');
    });

    test('14. OutputBaseDir bidirectional refusal (real-path) + same-version entry via manifest/latest', () => {
      const ancestor = path.join(fx.rootDir, 'distribution');
      const resAncestor = runPsFile(path.join(fx.scriptsDir, 'build-client-installer.ps1'), [
        '-OutputBaseDir', ancestor, '-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '9.9.9'
      ], envFx);
      assert.notEqual(resAncestor.status, 0, 'ancestor OutputBaseDir must be refused');
      assert.ok(combined(resAncestor).includes('REFUSAL'), combined(resAncestor));
      assert.ok(combined(resAncestor).includes('overlaps'), combined(resAncestor));

      const descendant = path.join(fx.dist, 'packwiz', 'iso-out');
      const resDescendant = runPsFile(path.join(fx.scriptsDir, 'build-client-installer.ps1'), [
        '-OutputBaseDir', descendant, '-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '9.9.9'
      ], envFx);
      assert.notEqual(resDescendant.status, 0, 'descendant OutputBaseDir must be refused');

      // Junction into a protected tree must be caught by real-path resolution.
      let junctionMade = false;
      const junctionPath = path.join(root, 'junction-to-packwiz');
      try {
        fs.symlinkSync(path.join(fx.dist, 'packwiz'), junctionPath, 'junction');
        junctionMade = true;
      } catch { junctionMade = false; }
      if (junctionMade) {
        const resJunction = runPsFile(path.join(fx.scriptsDir, 'build-client-installer.ps1'), [
          '-OutputBaseDir', path.join(junctionPath, 'iso-out'), '-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '9.9.9'
        ], envFx);
        assert.notEqual(resJunction.status, 0, 'junction into a protected tree must be refused');
        assert.ok(combined(resJunction).includes('overlaps'), combined(resJunction));
      }

      // Baseline manifest at the bump target version (1.0.6) with a foreign
      // companion SHA: default bump must enter the same-version gate and refuse.
      const fxM = makeInstallerRepo(path.join(root, 'repo-manifest-same'), { manifestVersion: '1.0.6' });
      const isoM = path.join(isoBase, 'inst-manifest-same');
      seedIsoSnapshot(fxM, isoM);
      const resManifest = runPsFile(path.join(fxM.scriptsDir, 'build-client-installer.ps1'), [
        '-OutputBaseDir', isoM, '-SkipBuild', '-SkipDownload', '-SkipSiteCopy'
      ], { FUGU_BUILD_ROOT: fxM.buildRoot });
      assert.notEqual(resManifest.status, 0, 'manifest same-version foreign artifact must be refused');
      assert.ok(combined(resManifest).includes('VERSION_ARTIFACT_MISMATCH'), combined(resManifest));
      assert.ok(combined(resManifest).includes('companion.sha256'), combined(resManifest));

      // Baseline latest.json at the bump target with a foreign companion
      // filename (manifest/version.json still say 1.0.5): must also refuse.
      const fxL = makeInstallerRepo(path.join(root, 'repo-latest-same'), {
        latestVersion: '1.0.6',
        latestCompanionFilename: 'FuguCompanion-FOREIGN.jar'
      });
      const isoL = path.join(isoBase, 'inst-latest-same');
      seedIsoSnapshot(fxL, isoL);
      const resLatest = runPsFile(path.join(fxL.scriptsDir, 'build-client-installer.ps1'), [
        '-OutputBaseDir', isoL, '-SkipBuild', '-SkipDownload', '-SkipSiteCopy'
      ], { FUGU_BUILD_ROOT: fxL.buildRoot });
      assert.notEqual(resLatest.status, 0, 'latest same-version foreign artifact must be refused');
      assert.ok(combined(resLatest).includes('VERSION_ARTIFACT_MISMATCH'), combined(resLatest));
      assert.ok(combined(resLatest).includes('companionFilename'), combined(resLatest));

      // B-282 patrol P2-1: baseline manifest present as a directory must
      // fail closed with an explicit code (not bypass the gate as absent)
      // and must not package a zip. (latest.json as a directory stays
      // lenient here; the publish transaction rejects it - see b277 test 4.)
      const fxDir = makeInstallerRepo(path.join(root, 'repo-manifest-dir'));
      fs.rmSync(path.join(fxDir.ciDir, 'installer-manifest.json'), { force: true });
      fs.mkdirSync(path.join(fxDir.ciDir, 'installer-manifest.json'), { recursive: true });
      const isoDir = path.join(isoBase, 'inst-manifest-dir');
      seedIsoSnapshot(fxDir, isoDir);
      const resDir = runPsFile(path.join(fxDir.scriptsDir, 'build-client-installer.ps1'), [
        '-OutputBaseDir', isoDir, '-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.6'
      ], { FUGU_BUILD_ROOT: fxDir.buildRoot });
      assert.notEqual(resDir.status, 0, 'baseline manifest directory must fail closed');
      assert.ok(combined(resDir).includes('BASELINE_MANIFEST_INVALID'), combined(resDir));
      assert.ok(!fs.existsSync(path.join(isoDir, 'out', 'FuguClientInstaller-1.0.6.zip')), 'no zip may be packaged when baseline manifest is a directory');
    });

    test('15. harness functional gates on synthetic fixtures (smoke/start-all/live/real/mapgw/phase-a)', () => {
      const S = (n) => path.join(REAL_SCRIPTS, n);
      const ownerGone = (tgt) => !fs.existsSync(path.join(tgt, '.fugu-infra', 'op.lock.owner.json'));

      // smoke-companion-required: real toggle, refusals, lock release.
      const smokeTgt = path.join(root, 'harness-smoke-target');
      const smokeCfg = path.join(smokeTgt, 'plugins', 'FuguCore', 'config.yml');
      writeFile(smokeCfg, 'companion-required: false\n');
      const resEnable = runPsFile(S('smoke-companion-required.ps1'), ['-Target', smokeTgt, '-Enable']);
      assert.equal(resEnable.status, 0, combined(resEnable));
      assert.ok(fs.readFileSync(smokeCfg, 'utf8').includes('companion-required: true'));
      assert.ok(ownerGone(smokeTgt), 'smoke must release op.lock owner after Enable');
      const resRestore = runPsFile(S('smoke-companion-required.ps1'), ['-Target', smokeTgt, '-Restore']);
      assert.equal(resRestore.status, 0, combined(resRestore));
      assert.ok(fs.readFileSync(smokeCfg, 'utf8').includes('companion-required: false'));
      assert.ok(ownerGone(smokeTgt), 'smoke must release op.lock owner after Restore');
      assert.notEqual(runPsFile(S('smoke-companion-required.ps1'), ['-Enable']).status, 0, 'smoke without -Target must be refused');
      assert.notEqual(runPsFile(S('smoke-companion-required.ps1'), ['-Target', 'C:\\Users\\12100f\\Desktop\\26.2', '-Enable']).status, 0, 'smoke on slot-1 must be refused');

      // start-all: refusals + all-skip success + short-window lock release.
      const startAllText = fs.readFileSync(S('start-all.ps1'), 'utf8');
      // Lock order: acquire -> Paper launch+confirm -> release (finally) -> gateway.
      const paperSection = startAllText.slice(startAllText.indexOf('# 1. Paper'), startAllText.indexOf('# 2. MediaGateway'));
      assert.ok(startAllText.indexOf('Enter-FuguOpLock') < startAllText.indexOf('# 1. Paper'), 'start-all must acquire op.lock before the Paper section');
      assert.ok(paperSection.includes('Start-PaperServer -Root'), 'Paper must launch while op.lock is held (inside the Paper section)');
      assert.ok(paperSection.includes('Release-FuguOpLock'), 'op.lock must be released in the Paper section (before gateway launch)');
      assert.ok(paperSection.includes('finally'), 'Paper-section op.lock release must be in finally');
      assert.ok(startAllText.includes('Get-FuguBatFlagValues'), 'gateway port must resolve --port from start-gateway.bat via infra bat helpers');
      assert.ok(!startAllText.includes('@(Get-FuguStartupPorts'), 'gateway port must not use the first-non-server-port heuristic');
      assert.notEqual(runPsFile(S('start-all.ps1'), []).status, 0, 'start-all without -Target must be refused');
      assert.notEqual(runPsFile(S('start-all.ps1'), ['-Target', path.join(root, 'unknown-target')]).status, 0, 'start-all unknown target must be refused');
      const noPropsTgt = path.join(root, 'startall-noprops');
      fs.mkdirSync(noPropsTgt, { recursive: true });
      const resNoProps = runPsFile(S('start-all.ps1'), ['-Target', noPropsTgt]);
      assert.notEqual(resNoProps.status, 0, 'start-all without server.properties must be refused (no port fallback)');
      const noBatTgt = path.join(root, 'startall-nobat');
      writeFile(path.join(noBatTgt, 'server.properties'), 'server-port=1199\nlevel-name=world\n');
      const resNoBat = runPsFile(S('start-all.ps1'), ['-Target', noBatTgt]);
      assert.notEqual(resNoBat.status, 0, 'start-all without start-gateway.bat must refuse (named --port resolution)');
      assert.ok(combined(resNoBat).includes('start-gateway.bat'), combined(resNoBat));
      const saTgt = path.join(root, 'startall-target');
      writeFile(path.join(saTgt, 'server.properties'), 'server-port=1199\nlevel-name=world\n');
      writeFile(path.join(saTgt, 'media-gateway', 'start-gateway.bat'), '@echo off\njava -jar FuguMediaGateway.jar --port 18787\n');
      const resSkipAll = runPsFile(S('start-all.ps1'), [
        '-Target', saTgt, '-SkipPaper', '-SkipGateway', '-SkipApp', '-SkipSite', '-SkipTunnel'
      ]);
      assert.equal(resSkipAll.status, 0, combined(resSkipAll));
      assert.ok(combined(resSkipAll).includes('ENTRY GATE ok'), combined(resSkipAll));
      assert.ok(ownerGone(saTgt), 'start-all entry lock must be released before launch');

      // live-test / real-client-test: auto without coord must refuse.
      assert.notEqual(runPsFile(S('live-test.ps1'), ['-Scenario', 'ai-price', '-Target', 'auto', '-NoCoord']).status, 0, 'live-test auto/NoCoord must be refused');
      assert.notEqual(runPsFile(S('real-client-test.ps1'), ['-Target', 'auto', '-NoCoord']).status, 0, 'real-client-test auto/NoCoord must be refused');

      // start-map-gateway status: works without acquiring op.lock.
      const mgTgt = path.join(root, 'mapgw-target');
      writeFile(path.join(mgTgt, 'map-gateway', 'placeholder.txt'), 'x\n');
      const resMg = runPsFile(S('start-map-gateway.ps1'), ['-Action', 'status', '-Target', mgTgt, '-PublicPort', '18899', '-PaperPort', '18890']);
      assert.equal(resMg.status, 1, combined(resMg));
      assert.ok(!fs.existsSync(path.join(mgTgt, '.fugu-infra', 'op.lock')), 'mapgw status must not create/acquire op.lock');
      assert.ok(ownerGone(mgTgt), 'mapgw status must not leave an op.lock owner');
      const resMgNoTarget = runPsFile(S('start-map-gateway.ps1'), ['-Action', 'status']);
      assert.notEqual(resMgNoTarget.status, 0, 'mapgw without -Target (Slot auto) must refuse (slot-1 fallback removed)');
      assert.ok(combined(resMgNoTarget).includes('slot-1 fallback removed'), combined(resMgNoTarget));
      const resMgSlot1 = runPsFile(S('start-map-gateway.ps1'), ['-Action', 'status', '-Slot', 'slot-1']);
      assert.notEqual(resMgSlot1.status, 0, 'mapgw -Slot slot-1 without -Target must refuse');
      assert.ok(combined(resMgSlot1).includes('slot-1 fallback removed'), combined(resMgSlot1));

      // verify-phase-a: normal evidence path + corrupt last-claim release path.
      const uuid = '7f6ea1ec-386e-3cbd-a126-cc5c3d13273f';
      const jarExeCandidates = [
        'C:\\fugu-work\\tools\\jdk-25\\bin\\jar.exe',
        process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', 'jar.exe') : ''
      ].filter(Boolean);
      const jarExe = jarExeCandidates.find((p) => fs.existsSync(p)) || null;
      const paTgt = path.join(root, 'phasea-target');
      writeFile(path.join(paTgt, 'world', 'players', 'data', `${uuid}.dat`), Buffer.from('x'));
      writeFile(path.join(paTgt, 'logs', 'latest.log'), 'claimStatus=CLAIMED\n');
      writeFile(path.join(paTgt, 'plugins', 'FuguCore', 'evidence', 'last-claim.json'), JSON.stringify({ forceNosave: true, claimStatus: 'QUARANTINED' }) + '\n');
      let jarCreated = false;
      if (jarExe) {
        const stageDir = path.join(root, 'phasea-jar-stage');
        writeFile(path.join(stageDir, 'dev', 'fugu', 'paper', 'claim', 'PlayerdataPaths.class'), Buffer.from('xx players yy data zz'));
        const jarRes = spawnSync(jarExe, ['cf', path.join(paTgt, 'plugins', 'FuguCore.jar'), '-C', stageDir, '.'], { encoding: 'utf8', timeout: PS_TIMEOUT_MS });
        jarCreated = jarRes.status === 0 && fs.existsSync(path.join(paTgt, 'plugins', 'FuguCore.jar'));
      }
      const paEnv = jarExe ? { PATH: path.dirname(jarExe) + ';' + (process.env.PATH || '') } : {};
      const paEv = path.join(root, 'phasea-evidence');
      const resPa = runPsFileRaw(S('verify-phase-a-claim-path.ps1'), ['-Target', paTgt, '-EvidenceDir', paEv], paEnv);
      assert.ok(fs.existsSync(path.join(paEv, 'phase-a-claim-path.json')), 'phase-a normal path must write evidence: ' + combined(resPa));
      assert.ok(ownerGone(paTgt), 'phase-a must release op.lock on the normal path');
      assert.equal(resPa.status, jarCreated ? 0 : 1, combined(resPa));

      const paBadTgt = path.join(root, 'phasea-bad-target');
      writeFile(path.join(paBadTgt, 'world', 'players', 'data', `${uuid}.dat`), Buffer.from('x'));
      writeFile(path.join(paBadTgt, 'logs', 'latest.log'), 'started\n');
      writeFile(path.join(paBadTgt, 'plugins', 'FuguCore', 'evidence', 'last-claim.json'), '{broken json');
      const resPaBad = runPsFile(S('verify-phase-a-claim-path.ps1'), ['-Target', paBadTgt, '-EvidenceDir', path.join(root, 'phasea-evidence-bad')]);
      assert.equal(resPaBad.status, 1, combined(resPaBad));
      assert.ok(ownerGone(paBadTgt), 'phase-a must release op.lock even on the corrupt-evidence exception path');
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
