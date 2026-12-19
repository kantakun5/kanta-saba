// B-277 build/publish tests for build-client-installer.ps1.
// Everything runs against synthetic repositories under a temp directory:
// the real repository tree is never written. No network is used
// (-SkipBuild -SkipDownload with synthetic payload fixtures).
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
const REQUIRED_TEMPLATES = [
  'Install.bat',
  'Clean-Mods.bat',
  'Install-FuguClient.ps1',
  'FuguInstallerCore.ps1',
  'messages.ja.json',
  'LICENSES.txt',
  'README.txt',
  'README-ja.txt',
  STARTER_GUIDE_NAME
];
const TEMP_PARENT = 'C:\\Users\\12100f\\AppData\\Local\\Temp\\opencode';
const PS_TIMEOUT_MS = 180000;

function sha256Buf(buf) {
  return crypto.createHash('sha256').update(buf).digest('hex').toLowerCase();
}
function sha1Buf(buf) {
  return crypto.createHash('sha1').update(buf).digest('hex').toLowerCase();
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
    for (const name of fs.readdirSync(dir).sort()) {
      const full = path.join(dir, name);
      const st = fs.statSync(full);
      if (st.isDirectory()) {
        walk(full);
      } else {
        out.push({
          rel: path.relative(rootDir, full).replace(/\\/g, '/'),
          size: st.size,
          sha256: sha256File(full)
        });
      }
    }
  }
  if (fs.existsSync(rootDir)) walk(rootDir);
  out.sort((a, b) => (a.rel < b.rel ? -1 : 1));
  return out;
}

function snapshotRepoDocs(fx) {
  // Directory entries (baseline-dir fixtures, test 4 latest.json blocker
  // tree) snapshot as '[dir]' instead of EISDIR from sha256File.
  const shaIfExists = (p) => {
    if (!fs.existsSync(p)) return null;
    return fs.statSync(p).isDirectory() ? '[dir]' : sha256File(p);
  };
  return {
    manifest: shaIfExists(path.join(fx.ciDir, 'installer-manifest.json')),
    version: shaIfExists(path.join(fx.ciDir, 'version.json')),
    releases: shaIfExists(path.join(fx.ciDir, 'releases.json')),
    pins: shaIfExists(path.join(fx.ciDir, 'pins.json')),
    payload: snapshotTree(path.join(fx.ciDir, 'payload')),
    // out/ except candidate-<ver>/ subtrees, which candidate mode owns.
    outNonCandidate: snapshotTree(path.join(fx.ciDir, 'out'))
      .filter((e) => !e.rel.startsWith('candidate-')),
    packwiz: snapshotTree(path.join(fx.dist, 'packwiz')),
    site: snapshotTree(path.join(fx.dist, 'patchnotes-site'))
  };
}

function stagePathFromOutput(res) {
  const m = combined(res).match(/PUBLISH mode: staging under ([^\r\n]+)/);
  return m ? m[1].trim() : null;
}

function makeSyntheticRepo(rootDir) {
  const dist = path.join(rootDir, 'distribution');
  const scriptsDir = path.join(dist, 'scripts');
  fs.mkdirSync(scriptsDir, { recursive: true });
  for (const f of ['build-client-installer.ps1', 'fugu-env.ps1']) {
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

  const pins = {
    schemaVersion: 1,
    packName: 'Fugu',
    // packVersion deliberately differs from the installer release version
    // so tests prove the .mrpack name/versionId follow releaseVer.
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
  for (const name of REQUIRED_TEMPLATES) {
    writeFile(path.join(ciDir, name), `synthetic ${name}\n`);
  }
  writeFile(path.join(ciDir, 'pins.json'), JSON.stringify(pins, null, 2) + '\n');
  writeFile(path.join(ciDir, 'version.json'), JSON.stringify({
    installerVersion: '1.0.5',
    channelUrl: 'https://www.knt5.com/client/latest.json',
    pageUrl: 'https://www.knt5.com/fugu#install',
    updatedAt: '2026-01-01T00:00:00Z'
  }, null, 2) + '\n');
  writeFile(path.join(ciDir, 'installer-manifest.json'), JSON.stringify({
    schemaVersion: 1,
    installerVersion: '1.0.5',
    fabricApi: { filename: pins.fabricApi.filename, sha256: fabricApiSha },
    companion: { filename: companionFilename, sha256: sha256Buf(Buffer.from('baseline-companion-not-candidate')) }
  }, null, 2) + '\n');
  writeFile(path.join(ciDir, 'releases.json'), JSON.stringify([{
    installerVersion: '1.0.5',
    releasedAt: '2026-01-01T00:00:00Z',
    notes: 'baseline',
    sha256: '0'.repeat(64),
    downloadName: 'FuguClientInstaller-1.0.5.zip',
    sizeBytes: 123
  }], null, 2) + '\n');

  const payloadDir = path.join(ciDir, 'payload');
  writeFile(path.join(payloadDir, 'fabric-installer.jar'), installerJarBytes);
  writeFile(path.join(payloadDir, 'fabric-installer.exe'), installerExeBytes);
  writeFile(path.join(payloadDir, 'mods', pins.fabricApi.filename), fabricApiBytes);
  writeFile(path.join(payloadDir, '.gitkeep'), '');

  const packwizDir = path.join(dist, 'packwiz');
  writeFile(path.join(packwizDir, 'pack.toml'), 'name = "fugu-client"\n');
  writeFile(path.join(packwizDir, 'index.toml'), 'hash-format = "sha256"\n');
  writeFile(path.join(packwizDir, 'mods', 'fabric-api.pw.toml'), 'name = "Fabric API"\n');
  writeFile(path.join(packwizDir, 'mods', 'fugu-companion.pw.toml'), 'name = "Fugu Companion"\n');
  writeFile(path.join(packwizDir, 'mods', 'StalePackwiz.jar'), Buffer.from('stale repo packwiz jar'));

  const siteDir = path.join(dist, 'patchnotes-site');
  writeFile(path.join(siteDir, 'client', 'latest.json'), JSON.stringify({
    schemaVersion: 1,
    installerVersion: '1.0.5',
    companionFilename,
    sha256: '0'.repeat(64),
    sizeBytes: 123
  }, null, 2) + '\n');
  writeFile(path.join(siteDir, 'downloads', '.gitkeep'), '');

  // JDK dummy so Get-FuguJavaHome succeeds without a real JDK in the fixture.
  writeFile(path.join(rootDir, 'tools', 'jdk-25', 'bin', 'java.exe'), Buffer.from('dummy'));

  const buildRoot = path.join(rootDir, 'build-root');
  writeFile(path.join(buildRoot, 'fugu-companion-fabric', 'libs', companionFilename), candidateBytes);

  return {
    rootDir, dist, ciDir, scriptsDir, buildRoot, pins,
    fabricApiBytes, fabricApiSha, candidateSha, companionFilename
  };
}

function runBuild(fx, args) {
  return runPsFile(
    path.join(fx.scriptsDir, 'build-client-installer.ps1'),
    args,
    { FUGU_BUILD_ROOT: fx.buildRoot }
  );
}

function runTests() {
  fs.mkdirSync(TEMP_PARENT, { recursive: true });
  const root = fs.mkdtempSync(path.join(TEMP_PARENT, 'fugu-b277-build-'));
  let passed = 0;
  function test(name, fn) {
    fn();
    passed += 1;
    console.log(`PASS [${passed}]: ${name}`);
  }

  try {
    test('1. missing required template fails before packaging and leaves no artifacts', () => {
      const fx = makeSyntheticRepo(path.join(root, 'repo-missing-template'));
      fs.rmSync(path.join(fx.ciDir, 'Clean-Mods.bat'));
      const before = snapshotRepoDocs(fx);
      const res = runBuild(fx, ['-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.6']);
      assert.notEqual(res.status, 0, 'missing Clean-Mods.bat must fail the build');
      assert.ok(combined(res).includes('MISSING_REQUIRED_TEMPLATE'), combined(res));
      assert.ok(combined(res).includes('Clean-Mods.bat'), combined(res));
      assert.ok(!fs.existsSync(path.join(fx.ciDir, 'out', 'candidate-1.0.6')), 'no candidate output may be generated');
      assert.deepEqual(snapshotRepoDocs(fx), before, 'repository documents must stay untouched');

      // B-282 patrol P2-1: baseline manifest/releases present as
      // directories must fail closed (never pass the same-version gate
      // as if absent) before any candidate output is written. Only
      // latest.json keeps the lenient path (see test 4 rollback).
      for (const [label, fileName, code] of [
        ['manifest', 'installer-manifest.json', 'BASELINE_MANIFEST_INVALID'],
        ['releases', 'releases.json', 'BASELINE_RELEASES_INVALID']
      ]) {
        const fxD = makeSyntheticRepo(path.join(root, `repo-baseline-dir-${label}`));
        const dirPath = path.join(fxD.ciDir, fileName);
        fs.rmSync(dirPath, { force: true });
        fs.mkdirSync(dirPath, { recursive: true });
        const beforeDir = snapshotRepoDocs(fxD);
        const resDir = runBuild(fxD, ['-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.6']);
        assert.notEqual(resDir.status, 0, `baseline ${label} directory must fail closed`);
        assert.ok(combined(resDir).includes(code), combined(resDir));
        assert.ok(!fs.existsSync(path.join(fxD.ciDir, 'out', 'candidate-1.0.6')), `no candidate output may be generated for baseline ${label} directory`);
        assert.ok(!fs.existsSync(path.join(fxD.ciDir, 'out')), `no out/ may be created for baseline ${label} directory`);
        assert.deepEqual(snapshotRepoDocs(fxD), beforeDir, `repository must stay untouched for baseline ${label} directory`);
      }
    });

    const fx = makeSyntheticRepo(path.join(root, 'repo-main'));
    const mainBefore = snapshotRepoDocs(fx);

    test('2. candidate mode (-SkipSiteCopy): repo untouched, complete zip/mrpack under out/candidate-<ver>', () => {
      const res = runBuild(fx, ['-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.6']);
      assert.equal(res.status, 0, combined(res));
      assert.deepEqual(snapshotRepoDocs(fx), mainBefore, 'candidate mode must not change repo manifest/version/releases/packwiz/patchnotes-site');

      const cand = path.join(fx.ciDir, 'out', 'candidate-1.0.6');
      for (const rel of [
        'FuguClientInstaller-1.0.6.zip',
        'FuguClientInstaller.zip',
        'Fugu-1.0.6.mrpack',
        'installer-manifest.json',
        'version.json',
        'pins.json',
        'releases.json',
        'site-preview/client/latest.json',
        'site-preview/downloads/FuguClientInstaller-1.0.6.zip',
        'site-preview/downloads/FuguClientInstaller.zip',
        'site-preview/downloads/Fugu-1.0.6.mrpack',
        `site-preview/downloads/${fx.companionFilename}`,
        `site-preview/downloads/${fx.pins.fabricApi.filename}`
      ]) {
        assert.ok(fs.existsSync(path.join(cand, rel)), `candidate artifact missing: ${rel}`);
      }

      const zipPath = path.join(cand, 'FuguClientInstaller-1.0.6.zip');
      const zipSha = sha256File(zipPath);
      const entries = readZipEntries(zipPath);
      for (const name of REQUIRED_TEMPLATES) {
        assert.ok(entries.has(name), `zip missing required template ${name}`);
      }
      for (const name of ['installer-manifest.json', 'version.json', 'pins.json', 'payload/fabric-installer.jar', `payload/mods/${fx.pins.fabricApi.filename}`, `payload/mods/${fx.companionFilename}`]) {
        assert.ok(entries.has(name), `zip missing ${name}`);
      }
      assert.equal(sha256Buf(entries.get(`payload/mods/${fx.companionFilename}`)), fx.candidateSha);
      assert.equal(sha256Buf(entries.get(`payload/mods/${fx.pins.fabricApi.filename}`)), fx.fabricApiSha);
      // B-282: candidate preview downloads/ carries the verified jars.
      const candCompanionJar = path.join(cand, 'site-preview', 'downloads', fx.companionFilename);
      const candApiJar = path.join(cand, 'site-preview', 'downloads', fx.pins.fabricApi.filename);
      assert.equal(sha256File(candCompanionJar), fx.candidateSha, 'candidate preview companion jar sha mismatch');
      assert.equal(fs.statSync(candCompanionJar).size, entries.get(`payload/mods/${fx.companionFilename}`).length, 'candidate preview companion jar size mismatch');
      assert.equal(sha256File(candApiJar), fx.fabricApiSha, 'candidate preview fabricApi jar sha mismatch');
      assert.equal(fs.statSync(candApiJar).size, fx.fabricApiBytes.length, 'candidate preview fabricApi jar size mismatch');
      const zipManifest = JSON.parse(entries.get('installer-manifest.json').toString('utf8'));
      assert.equal(zipManifest.installerVersion, '1.0.6');
      assert.equal(zipManifest.companion.sha256, fx.candidateSha);
      assert.equal(zipManifest.fabricApi.sha256, fx.fabricApiSha);
      assert.equal(JSON.parse(entries.get('version.json').toString('utf8')).installerVersion, '1.0.6');

      // .mrpack follows releaseVer (not packVersion 0.1.0-S9) and ships install.properties.
      const mrEntries = readZipEntries(path.join(cand, 'Fugu-1.0.6.mrpack'));
      assert.equal(sha256Buf(mrEntries.get(`overrides/mods/${fx.companionFilename}`)), fx.candidateSha, 'mrpack companion sha mismatch');
      const mrIndex = JSON.parse(mrEntries.get('modrinth.index.json').toString('utf8'));
      assert.equal(mrIndex.versionId, '1.0.6');
      assert.equal(mrIndex.files[0].hashes.sha256, fx.fabricApiSha);
      assert.equal(mrIndex.files[0].hashes.sha1, sha1Buf(fx.fabricApiBytes));
      assert.equal(mrIndex.files[0].fileSize, fx.fabricApiBytes.length);
      const props = mrEntries.get('overrides/config/fugu-companion/install.properties').toString('utf8');
      assert.ok(!props.includes('\r'), 'install.properties must use LF endings');
      assert.deepEqual(props.trimEnd('\n').split('\n'), [
        'installerVersion=1.0.6',
        'channelUrl=https://www.knt5.com/client/latest.json',
        'pageUrl=https://www.knt5.com/fugu#install',
        'updateCheck=true'
      ]);

      const latest = readJson(path.join(cand, 'site-preview', 'client', 'latest.json'));
      assert.equal(latest.installerVersion, '1.0.6');
      assert.equal(latest.sha256, zipSha);
      assert.equal(latest.sizeBytes, fs.statSync(zipPath).size);
      assert.equal(latest.companionFilename, fx.companionFilename);
      assertSelfUpdateLatestFields(latest, {
        companionVersion: '0.1.0-S9',
        companionFilename: fx.companionFilename,
        companionSha256: fx.candidateSha,
        companionSizeBytes: fs.statSync(candCompanionJar).size,
        fabricApiVersion: fx.pins.fabricApi.version,
        fabricApiFilename: fx.pins.fabricApi.filename,
        fabricApiSha256: fx.fabricApiSha,
        fabricApiSizeBytes: fx.fabricApiBytes.length
      });
      const candReleases = readJson(path.join(cand, 'releases.json'));
      assert.ok(candReleases.some((r) => r.installerVersion === '1.0.6' && r.sha256 === zipSha));
      assert.ok(candReleases.some((r) => r.installerVersion === '1.0.5'), 'candidate history keeps baseline');

      // A trial candidate build must not pollute the repository history.
      const trial = runBuild(fx, ['-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.9']);
      assert.equal(trial.status, 0, combined(trial));
      assert.deepEqual(snapshotRepoDocs(fx), mainBefore, 'trial candidate must not change repository documents');
      const repoReleases = readJson(path.join(fx.ciDir, 'releases.json'));
      assert.ok(!repoReleases.some((r) => r.installerVersion === '1.0.9'), 'trial version leaked into repo releases');

      // B-282 isolated preview: site-preview/downloads carries both jars
      // and latest.json describes them; the repository stays untouched.
      const iso = path.join(root, 'iso-b277-preview');
      writeFile(
        path.join(iso, 'build-root', 'fugu-companion-fabric', 'libs', fx.companionFilename),
        fs.readFileSync(path.join(fx.buildRoot, 'fugu-companion-fabric', 'libs', fx.companionFilename))
      );
      const isoRes = runBuild(fx, ['-OutputBaseDir', iso, '-SkipBuild', '-SkipDownload', '-InstallerVersion', '1.0.6']);
      assert.equal(isoRes.status, 0, combined(isoRes));
      assert.deepEqual(snapshotRepoDocs(fx), mainBefore, 'isolated preview must not change repository documents');
      const isoCompanionJar = path.join(iso, 'site-preview', 'downloads', fx.companionFilename);
      const isoApiJar = path.join(iso, 'site-preview', 'downloads', fx.pins.fabricApi.filename);
      assert.equal(sha256File(isoCompanionJar), fx.candidateSha, 'isolated preview companion jar sha mismatch');
      assert.equal(sha256File(isoApiJar), fx.fabricApiSha, 'isolated preview fabricApi jar sha mismatch');
      assertSelfUpdateLatestFields(readJson(path.join(iso, 'site-preview', 'client', 'latest.json')), {
        companionVersion: '0.1.0-S9',
        companionFilename: fx.companionFilename,
        companionSha256: fx.candidateSha,
        companionSizeBytes: fs.statSync(isoCompanionJar).size,
        fabricApiVersion: fx.pins.fabricApi.version,
        fabricApiFilename: fx.pins.fabricApi.filename,
        fabricApiSha256: fx.fabricApiSha,
        fabricApiSizeBytes: fs.statSync(isoApiJar).size
      });
    });

    test('3. publish mode: transactional update verified, trial version absent from history', () => {
      const res = runBuild(fx, ['-SkipBuild', '-SkipDownload', '-InstallerVersion', '1.0.6']);
      assert.equal(res.status, 0, combined(res));

      const manifest = readJson(path.join(fx.ciDir, 'installer-manifest.json'));
      assert.equal(manifest.installerVersion, '1.0.6');
      assert.equal(manifest.companion.sha256, fx.candidateSha);
      assert.equal(manifest.fabricApi.sha256, fx.fabricApiSha);
      assert.equal(readJson(path.join(fx.ciDir, 'version.json')).installerVersion, '1.0.6');

      const dlDir = path.join(fx.dist, 'patchnotes-site', 'downloads');
      const versionedZip = path.join(dlDir, 'FuguClientInstaller-1.0.6.zip');
      const zipSha = sha256File(versionedZip);
      const releases = readJson(path.join(fx.ciDir, 'releases.json'));
      assert.equal(releases[0].installerVersion, '1.0.6');
      assert.equal(releases[0].sha256, zipSha);
      assert.equal(releases[0].sizeBytes, fs.statSync(versionedZip).size);
      assert.equal(releases.filter((r) => r.installerVersion === '1.0.6').length, 1);
      assert.ok(releases.some((r) => r.installerVersion === '1.0.5'), 'baseline history preserved');
      assert.ok(!releases.some((r) => r.installerVersion === '1.0.9'), 'trial candidate must not enter publish history');

      const latest = readJson(path.join(fx.dist, 'patchnotes-site', 'client', 'latest.json'));
      assert.equal(latest.installerVersion, '1.0.6');
      assert.equal(latest.sha256, zipSha);
      assert.equal(latest.sizeBytes, fs.statSync(versionedZip).size);
      assert.equal(latest.companionFilename, fx.companionFilename);

      // B-282: published downloads/ carries the verified jars and
      // latest.json describes them exactly (version/url/path/sha/size).
      const publishedCompanionJar = path.join(dlDir, fx.companionFilename);
      const publishedApiJar = path.join(dlDir, fx.pins.fabricApi.filename);
      assert.equal(sha256File(publishedCompanionJar), fx.candidateSha, 'published downloads companion jar sha mismatch');
      assert.equal(sha256File(publishedApiJar), fx.fabricApiSha, 'published downloads fabricApi jar sha mismatch');
      assertSelfUpdateLatestFields(latest, {
        companionVersion: '0.1.0-S9',
        companionFilename: fx.companionFilename,
        companionSha256: fx.candidateSha,
        companionSizeBytes: fs.statSync(publishedCompanionJar).size,
        fabricApiVersion: fx.pins.fabricApi.version,
        fabricApiFilename: fx.pins.fabricApi.filename,
        fabricApiSha256: fx.fabricApiSha,
        fabricApiSizeBytes: fs.statSync(publishedApiJar).size
      });

      assert.equal(sha256File(path.join(dlDir, 'FuguClientInstaller.zip')), zipSha, 'fixed-name download must equal versioned zip');
      const mrpackPath = path.join(dlDir, 'Fugu-1.0.6.mrpack');
      assert.ok(fs.existsSync(mrpackPath), 'downloads mrpack missing');
      const outDir = path.join(fx.ciDir, 'out');
      assert.equal(sha256File(path.join(outDir, 'FuguClientInstaller-1.0.6.zip')), zipSha, 'out versioned zip must match');
      assert.equal(sha256File(path.join(outDir, 'FuguClientInstaller.zip')), zipSha, 'out fixed zip must match');
      assert.equal(sha256File(path.join(outDir, 'Fugu-1.0.6.mrpack')), sha256File(mrpackPath), 'out mrpack must match downloads');

      const packwizDir = path.join(fx.dist, 'packwiz');
      for (const rel of ['pack.toml', 'index.toml', 'mods/fabric-api.pw.toml', 'mods/fugu-companion.pw.toml', `mods/${fx.companionFilename}`]) {
        assert.ok(fs.existsSync(path.join(packwizDir, rel)), `packwiz file missing after publish: ${rel}`);
      }
      assert.equal(sha256File(path.join(packwizDir, 'mods', fx.companionFilename)), fx.candidateSha);
      assert.ok(!fs.existsSync(path.join(packwizDir, 'mods', 'StalePackwiz.jar')), 'stale packwiz jar must be removed by publish mirror');
      assert.ok(fs.readFileSync(path.join(packwizDir, 'mods', 'fugu-companion.pw.toml'), 'utf8').includes(fx.candidateSha));
      const indexSha = sha256File(path.join(packwizDir, 'index.toml'));
      assert.ok(fs.readFileSync(path.join(packwizDir, 'pack.toml'), 'utf8').includes(indexSha), 'pack.toml must reference index hash');

      // P3-1: a successful publish cleans up its temp stage.
      const stage = stagePathFromOutput(res);
      assert.ok(stage, 'publish staging path must be logged');
      assert.ok(!fs.existsSync(stage), 'temp publish stage must be cleaned after success');
    });

    test('4. publish mid-failure rolls back manifest/version/releases/packwiz/site/out/downloads jars', () => {
      const fxR = makeSyntheticRepo(path.join(root, 'repo-rollback'));
      // B-282: fail at the LAST publish operation (latest.json dest is a
      // directory), after both download jars have been applied, so the
      // rollback really has to remove/restore them (not just never copy).
      const blocker = path.join(fxR.dist, 'patchnotes-site', 'client', 'latest.json');
      fs.rmSync(blocker, { force: true });
      fs.mkdirSync(blocker, { recursive: true });
      // Pre-existing Fabric API jar sentinel must be restored byte-for-byte;
      // the Companion jar intentionally starts absent and must be gone again.
      const apiSentinel = 'sentinel-old-downloads-fabric-api-jar';
      writeFile(path.join(fxR.dist, 'patchnotes-site', 'downloads', fxR.pins.fabricApi.filename), apiSentinel);
      assert.ok(!fs.existsSync(path.join(fxR.dist, 'patchnotes-site', 'downloads', fxR.companionFilename)), 'fixture companion jar must start absent');
      // P2-1 sentinels: pre-existing out/ artifacts must survive a failed
      // publish byte-for-byte (out/ is part of the transaction).
      const outSentinels = {
        'FuguClientInstaller-1.0.6.zip': 'sentinel-out-versioned-zip',
        'FuguClientInstaller.zip': 'sentinel-out-fixed-zip',
        'Fugu-1.0.6.mrpack': 'sentinel-out-mrpack'
      };
      for (const [name, content] of Object.entries(outSentinels)) {
        writeFile(path.join(fxR.ciDir, 'out', name), content);
      }
      const before = snapshotRepoDocs(fxR);
      const res = runBuild(fxR, ['-SkipBuild', '-SkipDownload', '-InstallerVersion', '1.0.6']);
      assert.notEqual(res.status, 0, 'directory-blocked latest.json destination must fail publish');
      assert.ok(combined(res).includes('PUBLISH_DEST_IS_DIRECTORY'), combined(res));
      assert.ok(combined(res).includes('PUBLISH_FAILED_ROLLED_BACK'), combined(res));
      assert.deepEqual(snapshotRepoDocs(fxR), before, 'all repository files must be restored after rollback');
      for (const [name, content] of Object.entries(outSentinels)) {
        assert.equal(fs.readFileSync(path.join(fxR.ciDir, 'out', name), 'utf8'), content, `out sentinel must be unchanged after rollback: ${name}`);
      }
      assert.ok(fs.statSync(blocker).isDirectory(), 'blocker directory must remain');
      assert.ok(!fs.existsSync(path.join(fxR.dist, 'patchnotes-site', 'downloads', 'FuguClientInstaller-1.0.6.zip')), 'created downloads must be rolled back');
      assert.ok(!fs.existsSync(path.join(fxR.dist, 'patchnotes-site', 'downloads', 'Fugu-1.0.6.mrpack')), 'created mrpack download must be rolled back');
      assert.ok(!fs.existsSync(path.join(fxR.dist, 'patchnotes-site', 'downloads', fxR.companionFilename)), 'newly published companion jar must be removed by rollback');
      assert.equal(
        fs.readFileSync(path.join(fxR.dist, 'patchnotes-site', 'downloads', fxR.pins.fabricApi.filename), 'utf8'),
        apiSentinel,
        'pre-existing downloads fabricApi jar must be restored after rollback'
      );
      assert.ok(fs.existsSync(path.join(fxR.dist, 'packwiz', 'mods', 'StalePackwiz.jar')), 'packwiz deletion must be rolled back');
      assert.equal(readJson(path.join(fxR.ciDir, 'version.json')).installerVersion, '1.0.5');
      // P3-1: rollback completed, so the temp publish stage is cleaned up.
      const stage = stagePathFromOutput(res);
      assert.ok(stage, 'publish staging path must be logged');
      assert.ok(!fs.existsSync(stage), 'temp publish stage must be cleaned after complete rollback');
    });

    test('5. Bump-PatchVersion cuts both - and + (1.2.3+45 -> 1.2.4), functional bump via version.json', () => {
      const buildText = fs.readFileSync(path.join(REAL_SCRIPTS, 'build-client-installer.ps1'), 'utf8');
      const match = buildText.match(/function Bump-PatchVersion[\s\S]*?\n\}/);
      assert.ok(match, 'Bump-PatchVersion function not found');
      const bumpScript = path.join(root, 'bump-check.ps1');
      writeFile(bumpScript, [
        match[0],
        "Write-Host (Bump-PatchVersion '1.2.3+45')",
        "Write-Host (Bump-PatchVersion '1.2.3-rc1')",
        "Write-Host (Bump-PatchVersion '1.2.3')",
        "Write-Host (Bump-PatchVersion '1.2.3-rc1+45')"
      ].join('\r\n'));
      const unit = runPsFile(bumpScript, []);
      assert.equal(unit.status, 0, combined(unit));
      const lines = combined(unit).split(/\r?\n/).map((s) => s.trim()).filter(Boolean);
      assert.deepEqual(lines.slice(-4), ['1.2.4', '1.2.4', '1.2.4', '1.2.4']);

      const fxB = makeSyntheticRepo(path.join(root, 'repo-bump'));
      const versionPath = path.join(fxB.ciDir, 'version.json');
      const v = readJson(versionPath);
      v.installerVersion = '1.2.3+45';
      writeFile(versionPath, JSON.stringify(v, null, 2) + '\n');
      const res = runBuild(fxB, ['-SkipBuild', '-SkipDownload', '-SkipSiteCopy']);
      assert.equal(res.status, 0, combined(res));
      const cand = path.join(fxB.ciDir, 'out', 'candidate-1.2.4');
      assert.ok(fs.existsSync(path.join(cand, 'FuguClientInstaller-1.2.4.zip')), 'functional bump must produce 1.2.4 candidate zip');
      assert.equal(readJson(path.join(cand, 'version.json')).installerVersion, '1.2.4');
    });

    test('6. invalid release version fails before packaging and creates no candidate output', () => {
      const fxI = makeSyntheticRepo(path.join(root, 'repo-invalid-version'));
      const before = snapshotRepoDocs(fxI);
      // B-282 patrol P3-1: strict MAJOR.MINOR.PATCH only - traversal,
      // separators and surrounding whitespace are all refused (valid
      // shapes such as 1.2.3+45 / 1.2.3-rc1 stay accepted, see test 5).
      for (const badVersion of ['../evil', '1.0.6/x', '1.0.6 ', ' 1.0.6']) {
        const res = runBuild(fxI, ['-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', badVersion]);
        assert.notEqual(res.status, 0, `malformed installer version must fail: ${JSON.stringify(badVersion)}`);
        assert.ok(combined(res).includes('INVALID_INSTALLER_VERSION'), combined(res));
        assert.ok(!fs.existsSync(path.join(fxI.ciDir, 'out')), 'no out/candidate output may be created for an invalid version');
        assert.deepEqual(snapshotRepoDocs(fxI), before, 'repository must stay untouched for an invalid version');
      }

      // B-282 fail-closed: a pinned Companion filename that does not
      // match FuguCompanion-<version>.jar aborts before packaging.
      const fxBadName = makeSyntheticRepo(path.join(root, 'repo-bad-companion-name'));
      const badPinsPath = path.join(fxBadName.ciDir, 'pins.json');
      const badPins = readJson(badPinsPath);
      badPins.companion.filename = 'Companion-0.1.0-S9.jar';
      writeFile(badPinsPath, JSON.stringify(badPins, null, 2) + '\n');
      const badBefore = snapshotRepoDocs(fxBadName);
      const resBadName = runBuild(fxBadName, ['-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.6']);
      assert.notEqual(resBadName.status, 0, 'malformed companion filename must fail closed');
      assert.ok(combined(resBadName).includes('INVALID_COMPANION_FILENAME'), combined(resBadName));
      assert.ok(!fs.existsSync(path.join(fxBadName.ciDir, 'out', 'candidate-1.0.6')), 'no candidate output may be generated for a malformed companion filename');
      assert.deepEqual(snapshotRepoDocs(fxBadName), badBefore, 'repository must stay untouched for a malformed companion filename');

      // B-282 patrol P3-1: empty/malformed fabricApiVersion fails closed
      // before packaging (it is emitted to latest.json for self-update).
      for (const [label, badApiVersion] of [['empty', ''], ['slash', 'bad/version']]) {
        const fxBadApi = makeSyntheticRepo(path.join(root, `repo-bad-fabricapi-${label}`));
        const badApiPinsPath = path.join(fxBadApi.ciDir, 'pins.json');
        const badApiPins = readJson(badApiPinsPath);
        badApiPins.fabricApi.version = badApiVersion;
        writeFile(badApiPinsPath, JSON.stringify(badApiPins, null, 2) + '\n');
        const badApiBefore = snapshotRepoDocs(fxBadApi);
        const resBadApi = runBuild(fxBadApi, ['-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.6']);
        assert.notEqual(resBadApi.status, 0, `malformed fabricApiVersion must fail closed: ${JSON.stringify(badApiVersion)}`);
        assert.ok(combined(resBadApi).includes('INVALID_FABRIC_API_VERSION'), combined(resBadApi));
        assert.ok(!fs.existsSync(path.join(fxBadApi.ciDir, 'out')), 'no out/ may be created for a malformed fabricApiVersion');
        assert.deepEqual(snapshotRepoDocs(fxBadApi), badApiBefore, 'repository must stay untouched for a malformed fabricApiVersion');
      }

      // B-282 patrol D P2-5/C2 P3: companionVersion captured from the
      // pins filename must itself be strict MAJOR.MINOR.PATCH[...]
      // (FuguCompanion-v1.2.3.jar -> INVALID_COMPANION_VERSION).
      const fxBadVer = makeSyntheticRepo(path.join(root, 'repo-bad-companion-version'));
      const badVerPinsPath = path.join(fxBadVer.ciDir, 'pins.json');
      const badVerPins = readJson(badVerPinsPath);
      badVerPins.companion.filename = 'FuguCompanion-v1.2.3.jar';
      writeFile(badVerPinsPath, JSON.stringify(badVerPins, null, 2) + '\n');
      const badVerBefore = snapshotRepoDocs(fxBadVer);
      const resBadVer = runBuild(fxBadVer, ['-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.6']);
      assert.notEqual(resBadVer.status, 0, 'malformed companionVersion must fail closed');
      assert.ok(combined(resBadVer).includes('INVALID_COMPANION_VERSION'), combined(resBadVer));
      assert.ok(!fs.existsSync(path.join(fxBadVer.ciDir, 'out')), 'no out/ may be created for a malformed companionVersion');
      assert.deepEqual(snapshotRepoDocs(fxBadVer), badVerBefore, 'repository must stay untouched for a malformed companionVersion');

      // B-282 patrol D P2-5: the selected build jar name must equal the
      // pins companion filename; a renamed snapshot jar is refused
      // before packaging (no zip/latest artifacts are produced).
      const fxJarName = makeSyntheticRepo(path.join(root, 'repo-companion-jar-name-mismatch'));
      const jarLibsDir = path.join(fxJarName.buildRoot, 'fugu-companion-fabric', 'libs');
      fs.renameSync(
        path.join(jarLibsDir, fxJarName.companionFilename),
        path.join(jarLibsDir, 'FuguCompanion-0.1.1-S9.jar')
      );
      const jarNameBefore = snapshotRepoDocs(fxJarName);
      const resJarName = runBuild(fxJarName, ['-SkipBuild', '-SkipDownload', '-SkipSiteCopy', '-InstallerVersion', '1.0.6']);
      assert.notEqual(resJarName.status, 0, 'renamed build jar must fail closed');
      assert.ok(combined(resJarName).includes('COMPANION_JAR_NAME_MISMATCH'), combined(resJarName));
      assert.ok(!fs.existsSync(path.join(fxJarName.ciDir, 'out', 'candidate-1.0.6', 'FuguClientInstaller-1.0.6.zip')), 'no zip may be packaged for a build jar name mismatch');
      assert.ok(!fs.existsSync(path.join(fxJarName.ciDir, 'out', 'candidate-1.0.6', 'site-preview', 'client', 'latest.json')), 'no latest.json may be generated for a build jar name mismatch');
      assert.deepEqual(snapshotRepoDocs(fxJarName), jarNameBefore, 'repository must stay untouched for a build jar name mismatch');
    });

    test('7. publish rollback removes out/ artifacts that did not exist before', () => {
      const fxN = makeSyntheticRepo(path.join(root, 'repo-rollback-no-out'));
      const blocker = path.join(fxN.dist, 'patchnotes-site', 'downloads', 'FuguClientInstaller.zip');
      fs.mkdirSync(blocker, { recursive: true });
      const before = snapshotRepoDocs(fxN);
      const res = runBuild(fxN, ['-SkipBuild', '-SkipDownload', '-InstallerVersion', '1.0.6']);
      assert.notEqual(res.status, 0, 'directory-blocked fixed zip destination must fail publish');
      assert.ok(combined(res).includes('PUBLISH_FAILED_ROLLED_BACK'), combined(res));
      for (const name of ['FuguClientInstaller-1.0.6.zip', 'FuguClientInstaller.zip', 'Fugu-1.0.6.mrpack']) {
        assert.ok(!fs.existsSync(path.join(fxN.ciDir, 'out', name)), `rolled-back out artifact must not remain: ${name}`);
      }
      // B-282: no new download jar may remain after a failed publish.
      assert.ok(!fs.existsSync(path.join(fxN.dist, 'patchnotes-site', 'downloads', fxN.companionFilename)), 'rolled-back companion jar must not remain in downloads');
      assert.ok(!fs.existsSync(path.join(fxN.dist, 'patchnotes-site', 'downloads', fxN.pins.fabricApi.filename)), 'rolled-back fabricApi jar must not remain in downloads');
      assert.deepEqual(snapshotRepoDocs(fxN), before, 'all repository files must be restored after rollback');
      const stage = stagePathFromOutput(res);
      assert.ok(stage, 'publish staging path must be logged');
      assert.ok(!fs.existsSync(stage), 'temp publish stage must be cleaned after complete rollback');
    });

    test('8. PowerShell parse check for build-client-installer.ps1', () => {
      const target = path.join(REAL_SCRIPTS, 'build-client-installer.ps1');
      const env = { ...process.env, FUGU_PARSE_FILE: target };
      delete env.FUGU_OP_LOCK_TOKEN;
      const res = spawnSync('powershell.exe', [
        '-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command',
        '$e=$null;$t=$null;[void][System.Management.Automation.Language.Parser]::ParseFile($env:FUGU_PARSE_FILE,[ref]$t,[ref]$e); if($e -and $e.Count -gt 0){ $e | ForEach-Object { Write-Host $_.Message }; exit 1 }'
      ], { encoding: 'utf8', timeout: PS_TIMEOUT_MS, env });
      assert.equal(res.status, 0, `${res.stdout}\n${res.stderr}`);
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
