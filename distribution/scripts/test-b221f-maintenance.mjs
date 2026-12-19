// B-221 Wave3 Lane W3-F (B-221f) maintenance-prod.ps1 acceptance test.
// 100% synthetic fixtures in a fresh temp directory. Never touches slot-1,
// production, real captures, or the real %LOCALAPPDATA%\Temp\fugu-build.
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { spawn, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { fileURLToPath } from 'node:url';
import * as sqliteOps from './lib/sqlite-ops.mjs';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const MAINT_PS1 = path.join(__dirname, 'maintenance-prod.ps1');
const INFRA_PS1 = path.join(__dirname, 'lib', 'infra-common.ps1');

const TEMP_PARENT = path.join(process.env.LOCALAPPDATA || 'C:\\Users\\12100f\\AppData\\Local', 'Temp', 'opencode');
fs.mkdirSync(TEMP_PARENT, { recursive: true });
const ROOT = fs.mkdtempSync(path.join(TEMP_PARENT, 'fugu-b221f-'));
const DEP = 'a'.repeat(64);
const canaries = new Set();
function canary(s) { if (s && s.length >= 8) canaries.add(s); return s; }
const RCON_CANARY = canary('MAINT-RCON-CANARY-1234567890');
const CIM_CANARY = canary('MAINT-CIM-CANARY-12345678901');

let checkCount = 0;
function ok(cond, label) { checkCount++; assert.ok(cond, label); console.log('PASS ' + label); }
function eq(a, b, label) { checkCount++; assert.equal(a, b, label + ' (got ' + JSON.stringify(a) + ')'); console.log('PASS ' + label); }
function setEq(actual, expected, label) {
  checkCount++;
  const a = [...actual].sort(); const e = [...expected].sort();
  assert.deepEqual(a, e, label + ' actual=' + JSON.stringify(a) + ' expected=' + JSON.stringify(e));
  console.log('PASS ' + label);
}

let portSeq = 0;
function nextPort() { portSeq++; return 29700 + portSeq * 13; }
function sha256File(p) { return crypto.createHash('sha256').update(fs.readFileSync(p)).digest('hex'); }
function sha256Text(t) { return crypto.createHash('sha256').update(t, 'utf8').digest('hex'); }
function assertNoCanary(text, label) {
  const s = String(text || '');
  for (const c of canaries) assert.ok(!s.includes(c), `canary leaked in ${label}`);
}
function runPsFile(script, args = []) {
  const res = spawnSync('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', script, ...args], { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 });
  assertNoCanary((res.stdout || '') + (res.stderr || ''), path.basename(script));
  return res;
}
function runMaint(args) { return runPsFile(MAINT_PS1, args); }
function runMaintWithEnv(args, overrides = {}) {
  const env = { ...process.env };
  for (const [k, v] of Object.entries(overrides)) { if (v === null) delete env[k]; else env[k] = v; }
  const res = spawnSync('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', MAINT_PS1, ...args], { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024, env });
  assertNoCanary((res.stdout || '') + (res.stderr || ''), 'maintenance-env');
  return res;
}
// Deterministic clean-temp env: the host must not leak FUGU_BUILD_ROOT into
// ordinary runs; env-specific cases pass it explicitly via runMaintWithEnv.
delete process.env.FUGU_BUILD_ROOT;
delete process.env.FUGU_BUILD_LEGACY;
function runPsCommand(command) {
  const res = spawnSync('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', command], { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 });
  assertNoCanary((res.stdout || '') + (res.stderr || ''), 'ps-command');
  return res;
}
function psQuote(s) { return "'" + String(s).replace(/'/g, "''") + "'"; }
function lastJson(text) {
  const lines = String(text || '').split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  for (let i = lines.length - 1; i >= 0; i--) {
    if (lines[i].startsWith('{')) { try { return JSON.parse(lines[i]); } catch (_) {} }
  }
  return null;
}
function expectOk(res, label) {
  assert.equal(res.status, 0, `${label} failed status=${res.status}:\n${res.stderr}\n${res.stdout}`);
  const j = lastJson(res.stdout);
  assert.ok(j, `${label} produced no JSON:\n${res.stdout}`);
  return j;
}
function expectFail(res, label, pattern) {
  assert.notEqual(res.status, 0, `${label} unexpectedly succeeded:\n${res.stdout}`);
  if (pattern) assert.match((res.stderr || '') + '\n' + (res.stdout || ''), pattern, `${label} output mismatch status=${res.status}`);
}
function writeText(base, rel, content) {
  const abs = path.join(base, ...rel.split('/'));
  fs.mkdirSync(path.dirname(abs), { recursive: true });
  fs.writeFileSync(abs, content, 'utf8');
  return abs;
}
function existsAbs(p) { return fs.existsSync(p); }
function instanceIdFor(target) {
  const real = fs.realpathSync.native(target).replace(/\\/g, '/').replace(/\/+$/, '').toLowerCase();
  const leaf = path.basename(target).replace(/[^a-zA-Z0-9_-]/g, '').toLowerCase().slice(0, 24) || 'target';
  return `${leaf}-${sha256Text(real).slice(0, 16)}`;
}
function buildDirNameFor(worktreePath) {
  const norm = fs.realpathSync.native(worktreePath).replace(/\\/g, '/').replace(/\/+$/, '').toLowerCase();
  const hash8 = sha256Text(norm).slice(0, 8);
  let slug = path.basename(worktreePath).replace(/[^a-zA-Z0-9_-]/g, '').toLowerCase().slice(0, 24);
  if (!slug) slug = 'root';
  return `${slug}-${hash8}`;
}
function snapshotTree(dir) {
  const out = {};
  if (!fs.existsSync(dir)) return out;
  const walk = (d) => {
    for (const ent of fs.readdirSync(d, { withFileTypes: true })) {
      const abs = path.join(d, ent.name);
      if (ent.isDirectory()) walk(abs);
      else if (ent.isFile()) out[path.relative(dir, abs).replace(/\\/g, '/')] = sha256File(abs);
    }
  };
  walk(dir);
  return out;
}
function sha256FileRetry(p) {
  let lastErr = null;
  for (let i = 0; i < 5; i++) {
    try { return sha256File(p); } catch (e) { lastErr = e; Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 60); }
  }
  throw lastErr;
}
function snapshotTreeFull(dir) {
  const out = {};
  if (!fs.existsSync(dir)) return out;
  const walk = (d) => {
    for (const ent of fs.readdirSync(d, { withFileTypes: true })) {
      const abs = path.join(d, ent.name);
      if (ent.isDirectory()) walk(abs);
      else if (ent.isFile()) {
        const st = fs.statSync(abs);
        let sha = null;
        try { sha = sha256FileRetry(abs); } catch (_) { sha = 'EBUSY_UNREADABLE_WHILE_LIVE'; }
        out[path.relative(dir, abs).replace(/\\/g, '/')] = { sha256: sha, size: st.size, mtimeMs: st.mtimeMs };
      }
    }
  };
  walk(dir);
  return out;
}
function makeDb(dbPath, kind, opts = {}) {
  fs.mkdirSync(path.dirname(dbPath), { recursive: true });
  if (fs.existsSync(dbPath)) fs.unlinkSync(dbPath);
  for (const suf of ['-wal', '-shm', '-journal']) { try { fs.unlinkSync(dbPath + suf); } catch (_) {} }
  const db = new DatabaseSync(dbPath);
  try {
    if (opts.journal === 'wal') db.exec('PRAGMA journal_mode=WAL');
    db.exec('CREATE TABLE marker(id TEXT PRIMARY KEY, note TEXT)');
    db.prepare('INSERT INTO marker VALUES (?,?)').run('m1', 'synthetic');
    if (kind === 'core') {
      db.exec(`CREATE TABLE control_contract(id INTEGER NOT NULL PRIMARY KEY CHECK(id=1), deployment_id TEXT NOT NULL, control_epoch INTEGER NOT NULL, core_local_state TEXT NOT NULL, updated_at_utc TEXT NOT NULL);
               CREATE TABLE schema_history(version INTEGER PRIMARY KEY, applied_at TEXT NOT NULL)`);
      for (let v = 1; v <= 14; v++) db.prepare('INSERT INTO schema_history VALUES (?,?)').run(v, '2026-01-01T00:00:00Z');
      db.prepare('INSERT INTO control_contract VALUES (1,?,?,?,?)').run(DEP, opts.epoch || 5, 'ACTIVE', '2026-01-01T00:00:00Z');
    } else if (kind === 'market') {
      db.exec('PRAGMA user_version=4');
    }
  } finally { db.close(); }
  return dbPath;
}
function makeTarget(dir) {
  fs.mkdirSync(dir, { recursive: true });
  const port = nextPort();
  writeText(dir, 'server.properties', `server-port=${port}\nlevel-name=world\nenable-rcon=false\nrcon.password=${RCON_CANARY}\n`);
  writeText(dir, 'controller/desired-state.json', JSON.stringify({ deploymentId: DEP, controlEpoch: 5, desiredState: 'ACTIVE' }, null, 2) + '\n');
  makeDb(path.join(dir, 'plugins', 'FuguCore', 'fugu-core.db'), 'core', { journal: 'wal', epoch: 5 });
  makeDb(path.join(dir, 'plugins', 'FuguMarket', 'market.db'), 'market', {});
  return { dir, instanceId: instanceIdFor(dir), port };
}
function makeCapture(backupRoot, captureId, opts = {}) {
  const capDir = path.join(backupRoot, 'captures', captureId);
  const filesRoot = path.join(capDir, 'files');
  fs.mkdirSync(filesRoot, { recursive: true });
  for (const f of (opts.files || [])) writeText(filesRoot, f.rel, f.content);
  let dbDescriptors = [];
  if (opts.withDb) {
    const dbAbs = path.join(filesRoot, 'plugins', 'FuguCore', 'fugu-core.db');
    makeDb(dbAbs, 'core', { journal: opts.dbJournal || 'delete', epoch: opts.epoch || 5 });
    const insp = sqliteOps.inspectDb(dbAbs, 'fugu_core.schema_history');
    insp.relPath = 'plugins/FuguCore/fugu-core.db';
    insp.id = 'fugu-core';
    dbDescriptors = [insp];
  }
  if (opts.dbDescriptors) dbDescriptors = opts.dbDescriptors;
  const inventory = [];
  const walk = (d) => {
    for (const ent of fs.readdirSync(d, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name))) {
      const abs = path.join(d, ent.name);
      if (ent.isDirectory()) walk(abs);
      else if (ent.isFile()) inventory.push({ relPath: path.relative(filesRoot, abs).replace(/\\/g, '/'), size: fs.statSync(abs).size, sha256: sha256File(abs) });
    }
  };
  walk(filesRoot);
  inventory.sort((a, b) => a.relPath.localeCompare(b.relPath));
  const manifest = {
    schemaVersion: 1,
    captureId,
    generationClass: opts.generationClass || 'COMPLETE_COLD',
    mode: 'cold',
    targetClass: 'SYNTHETIC_ISOLATED',
    instanceId: opts.instanceId,
    canonicalTargetPath: opts.targetDir || '',
    generationId: sha256Text(captureId + ':' + (opts.instanceId || '')),
    deploymentId: DEP,
    highestControlEpoch: opts.epoch || 5,
    captureCompletedAtUtc: opts.completed || '2026-01-01T00:00:00Z',
    files: inventory,
    dbDescriptors,
    ...(opts.manifestPinned ? { pinned: true } : {}),
    localSyncCopyStatus: 'disabled',
    cloudSyncMode: 'disabled',
  };
  const manifestPath = path.join(capDir, 'backup-manifest.json');
  fs.writeFileSync(manifestPath, JSON.stringify(manifest, null, 2) + '\n', 'utf8');
  let sidecarSha = sha256File(manifestPath);
  if (opts.corruptSidecar) sidecarSha = '0'.repeat(64);
  const sidecar = { schemaVersion: 1, captureId, manifestSha256: sidecarSha, generationId: manifest.generationId, highestControlEpoch: manifest.highestControlEpoch };
  fs.writeFileSync(path.join(capDir, 'backup-manifest.sha256.json'), JSON.stringify(sidecar, null, 2) + '\n', 'utf8');
  if (opts.pinMarker) fs.writeFileSync(path.join(capDir, 'maintenance.pin'), 'pinned\n', 'utf8');
  if (opts.manifestMutator) {
    const mutated = opts.manifestMutator(JSON.parse(fs.readFileSync(manifestPath, 'utf8')));
    fs.writeFileSync(manifestPath, JSON.stringify(mutated, null, 2) + '\n', 'utf8');
  }
  return { capDir, filesRoot, manifest, manifestSha: sha256File(manifestPath), manifestPath };
}
function writeLedger(backupRoot, captureId, kind, runId, fields) {
  const dir = path.join(backupRoot, 'verification-ledger', captureId, kind);
  fs.mkdirSync(dir, { recursive: true });
  const entry = Object.assign({
    schemaVersion: 1, captureId, kind, runId,
    targetClass: 'SYNTHETIC_ISOLATED',
    createdAtUtc: '2026-01-02T00:00:00Z',
  }, fields);
  if (entry.__omitKind) { delete entry.kind; delete entry.__omitKind; }
  const fileRunId = entry.__fileRunId || runId;
  delete entry.__fileRunId;
  const p = path.join(dir, fileRunId + '.json');
  fs.writeFileSync(p, JSON.stringify(entry, null, 2) + '\n', 'utf8');
  return p;
}
function backupLedger(backupRoot, cap, instanceId) {
  return writeLedger(backupRoot, cap.capDir ? path.basename(cap.capDir) : cap.captureId, 'backup', 'backup-' + (cap.captureId || path.basename(cap.capDir)), {
    instanceId, manifestSha256: cap.manifestSha, manifestEpoch: cap.manifest.highestControlEpoch, generationClass: 'COMPLETE_COLD',
  });
}
async function waitForFile(p, timeoutMs = 15000) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    if (fs.existsSync(p)) return true;
    await new Promise((r) => setTimeout(r, 120));
  }
  return false;
}
function startLockHolder(targetDir) {
  const cmd = `. ${psQuote(INFRA_PS1)}; Enter-FuguOpLock -Target ${psQuote(targetDir)} -RunId 'holder-1' | Out-Null; Start-Sleep -Seconds 60`;
  const child = spawn('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', cmd], { stdio: 'ignore' });
  return child;
}
async function stopChild(child) {
  if (!child || child.exitCode !== null) return;
  try { child.kill(); } catch (_) {}
  await new Promise((r) => {
    const t = setTimeout(r, 3000);
    child.once('exit', () => { clearTimeout(t); r(); });
  });
}
const SLOT1 = path.join(os.homedir(), 'Desktop', '26.2');
const PROD = path.join(os.homedir(), 'Desktop', '26.2 - コピー');

async function main() {
  // ---------- Static / syntax / CRLF ----------
  {
    const buf = fs.readFileSync(MAINT_PS1);
    const text = buf.toString('utf8');
    ok(!/(?<!\r)\n/.test(text), 'maintenance-prod.ps1 is CRLF');
    ok(!buf.includes(0xfeff) || text.charCodeAt(0) === 0xfeff, 'maintenance-prod.ps1 encoding readable (ASCII expected)');
    ok(buf.every((b) => b < 128), 'maintenance-prod.ps1 is 7-bit ASCII (PS5.1 safe)');
    ok(text.includes('$StageKeepNewest = 10'), 'stage keep default 10 documented in param');
    ok(text.includes('$TempMinAgeHours = 24'), 'temp min age default 24 documented in param');
    ok(text.includes('retired-ledger'), 'ledger evacuation (retired-ledger) implemented');
    ok(text.includes('VERIFY_ONLY_NOT_RESTORE_EVIDENCE'), 'VerifyOnly non-evidence marking present');
    ok(text.includes('TestFixtureOnly'), 'TestFixtureOnly gate present (R1 F-06)');
    ok(text.includes('MIN_FREE_BYTES_REQUIRED'), 'apply MinFreeBytes-required gate present (SubQ P2-07)');
    ok(text.includes('manifest-createdAtUtc'), 'stage order key documents manifest createdAtUtc priority (R1 F-01)');
    ok(text.includes('DB_DESCRIPTORS_MISSING'), 'VerifyOnly descriptor-missing failure present (R1 F-04)');
    const res = runPsCommand(`$tok=$null; $errs=$null; [void][System.Management.Automation.Language.Parser]::ParseFile(${psQuote(MAINT_PS1)},[ref]$tok,[ref]$errs); if($errs -and $errs.Count -gt 0){ ($errs | ForEach-Object { $_.Message }) -join ';'; exit 1 }; 'PS_PARSE_OK'`);
    eq(res.status, 0, 'PowerShell 5.1 parser accepts maintenance-prod.ps1');
    ok(String(res.stdout).includes('PS_PARSE_OK'), 'PS parse result output');
  }

  // ---------- Guard rails (slot-1 / production, no contact) ----------
  {
    const gTarget = makeTarget(path.join(ROOT, 'guard-target'));
    const gBackup = path.join(ROOT, 'guard-backup');
    fs.mkdirSync(gBackup, { recursive: true });
    let res = runMaint(['-Action', 'checkpoint', '-Target', SLOT1, '-DbRelPath', 'plugins/FuguCore/fugu-core.db']);
    expectFail(res, 'checkpoint slot-1', /SLOT1_REFUSED/);
    ok(true, 'checkpoint refuses slot-1');
    res = runMaint(['-Action', 'checkpoint', '-Target', PROD, '-DbRelPath', 'plugins/FuguCore/fugu-core.db']);
    expectFail(res, 'checkpoint production', /PRODUCTION_REFUSED/);
    ok(true, 'checkpoint refuses production without -AllowProduction');
    res = runMaint(['-Action', 'rotate-cold', '-Target', SLOT1, '-BackupRoot', gBackup]);
    expectFail(res, 'rotate-cold slot-1', /SLOT1_REFUSED/);
    ok(true, 'rotate-cold refuses slot-1');
    res = runMaint(['-Action', 'rotate-cold', '-Target', PROD, '-BackupRoot', gBackup]);
    expectFail(res, 'rotate-cold production', /PRODUCTION_REFUSED/);
    ok(true, 'rotate-cold refuses production without -AllowProduction');
    res = runMaint(['-Action', 'verify-only', '-Target', SLOT1, '-BackupRoot', gBackup, '-CaptureId', 'cap-x']);
    expectFail(res, 'verify-only slot-1', /SLOT1_REFUSED/);
    ok(true, 'verify-only refuses slot-1');
    res = runMaint(['-Action', 'clean-temp', '-TestFixtureOnly', '-BuildRoot', path.join(PROD, 'Temp', 'fugu-build'), '-WorktreeListPath', path.join(ROOT, 'no-such-porcelain.txt')]);
    expectFail(res, 'clean-temp production build root', /PRODUCTION_REFUSED/);
    ok(true, 'clean-temp refuses production build root');
    // R1 F-06: fixture-injection params without -TestFixtureOnly are refused.
    res = runMaint(['-Action', 'rotate-cold', '-Target', gTarget.dir, '-BackupRoot', gBackup, '-FreeBytesOverride', '1024']);
    expectFail(res, 'FreeBytesOverride without TestFixtureOnly', /TEST_FIXTURE_ONLY_REQUIRED/);
    ok(true, 'fixture injection without -TestFixtureOnly refused (F-06)');
    res = runMaint(['-Action', 'clean-temp', '-NowUtc', new Date(Date.now() + 2 * 86400000).toISOString()]);
    expectFail(res, 'future NowUtc without TestFixtureOnly', /TEST_FIXTURE_ONLY_REQUIRED/);
    ok(true, 'future NowUtc gated by TestFixtureOnly first (F-06)');
    res = runMaint(['-Action', 'clean-temp', '-TestFixtureOnly', '-NowUtc', new Date(Date.now() + 2 * 86400000).toISOString()]);
    expectFail(res, 'future NowUtc with TestFixtureOnly', /NOW_UTC_FUTURE_REFUSED/);
    ok(true, 'future NowUtc refused (F-06/F-08)');
    res = runMaint(['-Action', 'clean-temp', '-TestFixtureOnly']);
    expectFail(res, 'TestFixtureOnly clean-temp without BuildRoot', /TEST_FIXTURE_ONLY_REFUSED/);
    ok(true, 'fixture clean-temp without synthetic BuildRoot refused (real root protected)');
    ok(existsAbs(gTarget.dir), 'guard fixture target untouched');
  }

  // ---------- sqlite-ops classify unit (WAL 3-column / negative / non-WAL) ----------
  {
    eq(sqliteOps.classifyCheckpoint('wal', { busy: 0, log: 3, checkpointed: 3 }).code, 'CHECKPOINT_OK', 'classify wal ok');
    eq(sqliteOps.classifyCheckpoint('wal', { busy: 1, log: 3, checkpointed: 3 }).code, 'CHECKPOINT_INCOMPLETE', 'classify busy=1 incomplete');
    eq(sqliteOps.classifyCheckpoint('wal', { busy: 0, log: 5, checkpointed: 3 }).code, 'CHECKPOINT_INCOMPLETE', 'classify log!=checkpointed incomplete');
    eq(sqliteOps.classifyCheckpoint('wal', { busy: 0, log: -1, checkpointed: -1 }).code, 'CHECKPOINT_NOT_APPLICABLE', 'classify negative not-applicable');
    eq(sqliteOps.classifyCheckpoint('delete', { busy: 0, log: 0, checkpointed: 0 }).code, 'CHECKPOINT_NOT_APPLICABLE', 'classify non-wal (0,0,0) not-applicable (no fake success)');
    eq(sqliteOps.classifyCheckpoint('wal', null).code, 'CHECKPOINT_INCOMPLETE', 'classify missing row incomplete');
  }

  // ---------- Checkpoint integration ----------
  const cpt = makeTarget(path.join(ROOT, 'checkpoint-target'));
  {
    let res = runMaint(['-Action', 'checkpoint', '-Target', cpt.dir, '-DbRelPath', 'plugins/FuguCore/fugu-core.db', '-CheckpointMode', 'PASSIVE']);
    let j = expectOk(res, 'checkpoint WAL PASSIVE');
    eq(j.code, 'CHECKPOINT_OK', 'WAL PASSIVE checkpoint ok');
    eq(String(j.journalMode).toLowerCase(), 'wal', 'WAL journal_mode reported');
    eq(j.busy, 0, 'WAL checkpoint busy=0');
    ok(j.log === j.checkpointed, 'WAL checkpoint log==checkpointed');

    res = runMaint(['-Action', 'checkpoint', '-Target', cpt.dir, '-DbRelPath', 'plugins/FuguMarket/market.db']);
    expectFail(res, 'checkpoint non-WAL', /CHECKPOINT_NOT_APPLICABLE/);
    j = lastJson(res.stdout);
    ok(j && j.code === 'CHECKPOINT_NOT_APPLICABLE', 'non-WAL checkpoint NOT_APPLICABLE via maintenance script');
    ok(j && String(j.journalMode).toLowerCase() !== 'wal', 'non-WAL journal_mode is not wal');

    // sqlite-ops API direct: non-WAL -> NOT_APPLICABLE, WAL -> OK
    eq(sqliteOps.checkpointWal(path.join(cpt.dir, 'plugins', 'FuguMarket', 'market.db'), 'PASSIVE').code, 'CHECKPOINT_NOT_APPLICABLE', 'sqlite-ops checkpointWal non-WAL NOT_APPLICABLE');
    eq(sqliteOps.checkpointWal(path.join(cpt.dir, 'plugins', 'FuguCore', 'fugu-core.db'), 'PASSIVE').code, 'CHECKPOINT_OK', 'sqlite-ops checkpointWal WAL OK');

    res = runMaint(['-Action', 'checkpoint', '-Target', cpt.dir, '-DbRelPath', 'plugins/FuguCore/fugu-core.db', '-CheckpointMode', 'TRUNCATE']);
    expectFail(res, 'TRUNCATE without allow', /TRUNCATE_REFUSED/);
    ok(true, 'TRUNCATE refused without -AllowTruncate (maintenance window gate)');

    res = runMaint(['-Action', 'checkpoint', '-Target', cpt.dir, '-DbRelPath', 'plugins/FuguCore/fugu-core.db', '-CheckpointMode', 'TRUNCATE', '-AllowTruncate']);
    j = expectOk(res, 'TRUNCATE stopped+allow');
    eq(j.code, 'CHECKPOINT_OK', 'TRUNCATE in stopped maintenance window ok');
    // R1 F-08: TRUNCATE+AllowTruncate while server appears running (held
    // session.lock) must be refused by the stopped proof, not executed.
    {
      const worldDir = path.join(cpt.dir, 'world');
      fs.mkdirSync(worldDir, { recursive: true });
      const lockFile = path.join(worldDir, 'session.lock');
      fs.writeFileSync(lockFile, '', 'utf8');
      const lh = fs.openSync(lockFile, 'r+');
      try {
        const rres = runMaint(['-Action', 'checkpoint', '-Target', cpt.dir, '-DbRelPath', 'plugins/FuguCore/fugu-core.db', '-CheckpointMode', 'TRUNCATE', '-AllowTruncate']);
        expectFail(rres, 'TRUNCATE while session.lock held', /TRUNCATE_REQUIRES_STOPPED/);
        ok(true, 'TRUNCATE refused while running (stopped-proof negative, F-08)');
      } finally {
        try { fs.closeSync(lh); } catch (_) {}
        fs.rmSync(worldDir, { recursive: true, force: true });
      }
    }
    // R2 SubQ P2-16: non-CLEAR / corrupt maintenance.lock.json blocks checkpoint.
    {
      const maintLockPath = path.join(cpt.dir, '.fugu-infra', 'maintenance.lock.json');
      fs.mkdirSync(path.dirname(maintLockPath), { recursive: true });
      fs.writeFileSync(maintLockPath, JSON.stringify({ schemaVersion: 1, instanceId: cpt.instanceId, state: 'IN_PROGRESS_STAGE', runId: 'someone-else', updatedAtUtc: '2026-01-01T00:00:00Z' }) + '\n', 'utf8');
      let lres = runMaint(['-Action', 'checkpoint', '-Target', cpt.dir, '-DbRelPath', 'plugins/FuguCore/fugu-core.db']);
      expectFail(lres, 'checkpoint maintenance.lock IN_PROGRESS', /MAINTENANCE_LOCK_REFUSED/);
      ok(true, 'checkpoint refused while maintenance.lock non-CLEAR (P2-16)');
      fs.writeFileSync(maintLockPath, '{corrupt json', 'utf8');
      lres = runMaint(['-Action', 'checkpoint', '-Target', cpt.dir, '-DbRelPath', 'plugins/FuguCore/fugu-core.db']);
      expectFail(lres, 'checkpoint maintenance.lock corrupt', /MAINTENANCE_LOCK_REFUSED/);
      ok(true, 'checkpoint refused while maintenance.lock corrupt (P2-16)');
      fs.unlinkSync(maintLockPath);
    }

    // Unregistered DB inside target
    const evilDb = path.join(cpt.dir, 'plugins', 'FuguCore', 'evil.db');
    makeDb(evilDb, 'market', { journal: 'wal' });
    res = runMaint(['-Action', 'checkpoint', '-Target', cpt.dir, '-DbRelPath', 'plugins/FuguCore/evil.db']);
    expectFail(res, 'checkpoint unregistered db', /DB_NOT_REGISTERED/);
    ok(true, 'unregistered DB checkpoint refused (registry ownership)');

    // DbPath outside target
    const outsideDb = makeDb(path.join(ROOT, 'outside.db'), 'market', { journal: 'wal' });
    res = runMaint(['-Action', 'checkpoint', '-Target', cpt.dir, '-DbPath', outsideDb]);
    expectFail(res, 'checkpoint DbPath outside', /DB_OUTSIDE_TARGET/);
    ok(true, 'DbPath outside target refused');
  }
  // Busy WAL checkpoint via a held write transaction in a child process
  {
    const walDb = path.join(cpt.dir, 'plugins', 'FuguCore', 'fugu-core.db');
    const ready = path.join(ROOT, 'busy-ready.txt');
    const holderScript = path.join(ROOT, 'busy-holder.mjs');
    fs.writeFileSync(holderScript, `
import { DatabaseSync } from 'node:sqlite';
import fs from 'node:fs';
const reader = new DatabaseSync(process.argv[2]);
reader.exec('BEGIN');
reader.prepare('SELECT id FROM marker').all();
const writer = new DatabaseSync(process.argv[2]);
writer.prepare('INSERT INTO marker VALUES (?,?)').run('busy-row', 'held');
writer.close();
fs.writeFileSync(process.argv[3], 'ready');
setInterval(() => {}, 1000);
`, 'utf8');
    const child = spawn(process.execPath, [holderScript, walDb, ready], { stdio: 'ignore' });
    try {
      ok(await waitForFile(ready, 15000), 'busy holder child started');
      const res = runMaint(['-Action', 'checkpoint', '-Target', cpt.dir, '-DbRelPath', 'plugins/FuguCore/fugu-core.db', '-CheckpointMode', 'PASSIVE']);
      const j = lastJson(res.stdout);
      ok(j && j.code === 'CHECKPOINT_INCOMPLETE', 'busy WAL checkpoint is CHECKPOINT_INCOMPLETE ' + JSON.stringify(j));
      ok(res.status !== 0, 'busy WAL checkpoint exits non-zero');
    } finally { await stopChild(child); }
  }
  // op.lock busy for checkpoint
  {
    const holder = startLockHolder(cpt.dir);
    try {
      const ownerPath = path.join(cpt.dir, '.fugu-infra', 'op.lock.owner.json');
      ok(await waitForFile(ownerPath, 20000), 'op.lock holder acquired lock');
      const res = runMaint(['-Action', 'checkpoint', '-Target', cpt.dir, '-DbRelPath', 'plugins/FuguCore/fugu-core.db']);
      expectFail(res, 'checkpoint op.lock busy', /OP_LOCK_BUSY/);
      ok(true, 'checkpoint refuses while op.lock held (immediate)');
    } finally { await stopChild(holder); }
  }

  // ---------- VerifyOnly ----------
  {
    const vTarget = makeTarget(path.join(ROOT, 'verify-target'));
    const vBackup = path.join(ROOT, 'verify-backup');
    fs.mkdirSync(vBackup, { recursive: true });
    const cap = makeCapture(vBackup, 'cap-verify-1', {
      instanceId: vTarget.instanceId, targetDir: vTarget.dir, epoch: 5,
      completed: '2026-01-03T00:00:00Z', withDb: true,
      files: [{ rel: 'plugins/FuguCore/config.yml', content: 'synthetic: true\n' }],
    });
    const cfgAbs = path.join(cap.filesRoot, 'plugins', 'FuguCore', 'config.yml');
    const cfgOrig = fs.readFileSync(cfgAbs, 'utf8');
    const manOrig = fs.readFileSync(cap.manifestPath, 'utf8');
    const snapBefore = snapshotTree(cap.capDir);

    let res = runMaint(['-Action', 'verify-only', '-Target', vTarget.dir, '-BackupRoot', vBackup, '-CaptureId', 'cap-verify-1']);
    let j = expectOk(res, 'verify-only PASS');
    eq(j.result, 'PASS', 'VerifyOnly PASS on intact capture');
    eq(j.manifestSha256, cap.manifestSha, 'VerifyOnly manifestSha256 matches');
    eq(j.generationId, cap.manifest.generationId, 'VerifyOnly generationId matches');
    eq(j.highEpoch, 5, 'VerifyOnly highEpoch matches');
    eq(j.restoreEvidence, false, 'VerifyOnly declares restoreEvidence=false');
    eq(j.fullRestoreVerified, false, 'VerifyOnly never claims fullRestoreVerified');
    eq(j.evidenceClass, 'VERIFY_ONLY_NOT_RESTORE_EVIDENCE', 'VerifyOnly evidence class explicit');
    ok(!existsAbs(path.join(vBackup, 'verification-ledger', 'cap-verify-1')), 'VerifyOnly writes no ledger entry (read-only)');
    assert.deepEqual(snapshotTree(cap.capDir), snapBefore);
    ok(true, 'VerifyOnly leaves capture tree byte-identical (no start, no write)');
    ok(!existsAbs(path.join(vTarget.dir, '.fugu-infra', 'op.lock')), 'VerifyOnly creates/takes no op.lock (read-only design, P2-17)');

    fs.writeFileSync(cfgAbs, cfgOrig + 'tampered\n', 'utf8');
    res = runMaint(['-Action', 'verify-only', '-Target', vTarget.dir, '-BackupRoot', vBackup, '-CaptureId', 'cap-verify-1']);
    expectFail(res, 'verify-only tampered file', /FAIL/);
    j = lastJson(res.stdout);
    ok(j && j.result === 'FAIL' && j.errors.includes('FILE_SHA_MISMATCH'), 'VerifyOnly tampered file FAIL FILE_SHA_MISMATCH');
    fs.writeFileSync(cfgAbs, cfgOrig, 'utf8');

    fs.unlinkSync(cfgAbs);
    res = runMaint(['-Action', 'verify-only', '-Target', vTarget.dir, '-BackupRoot', vBackup, '-CaptureId', 'cap-verify-1']);
    j = lastJson(res.stdout);
    ok(j && j.result === 'FAIL' && j.errors.includes('FILE_MISSING'), 'VerifyOnly missing file FAIL FILE_MISSING');
    fs.writeFileSync(cfgAbs, cfgOrig, 'utf8');

    const mutated = JSON.parse(manOrig);
    mutated.highestControlEpoch = 6;
    fs.writeFileSync(cap.manifestPath, JSON.stringify(mutated, null, 2) + '\n', 'utf8');
    res = runMaint(['-Action', 'verify-only', '-Target', vTarget.dir, '-BackupRoot', vBackup, '-CaptureId', 'cap-verify-1']);
    j = lastJson(res.stdout);
    ok(j && j.result === 'FAIL' && j.errors.some((e) => e.includes('SIDECAR')), 'VerifyOnly tampered manifest FAIL sidecar mismatch');
    fs.writeFileSync(cap.manifestPath, manOrig, 'utf8');

    res = runMaint(['-Action', 'verify-only', '-Target', vTarget.dir, '-BackupRoot', vBackup, '-CaptureId', 'cap-missing-9']);
    j = lastJson(res.stdout);
    ok(j && j.result === 'FAIL', 'VerifyOnly missing capture FAIL');

    // R1 F-04/F-08: instance mismatch, capture-root extra file, descriptor
    // missing, and descriptor relPath traversal/rooted negatives.
    const vOther = makeTarget(path.join(ROOT, 'verify-other-target'));
    res = runMaint(['-Action', 'verify-only', '-Target', vOther.dir, '-BackupRoot', vBackup, '-CaptureId', 'cap-verify-1']);
    j = lastJson(res.stdout);
    ok(j && j.result === 'FAIL' && j.errors.includes('INSTANCE_MISMATCH'), 'VerifyOnly instance mismatch FAIL (F-08)');
    const evilRoot = path.join(cap.capDir, 'evil.txt');
    fs.writeFileSync(evilRoot, 'evil\n', 'utf8');
    res = runMaint(['-Action', 'verify-only', '-Target', vTarget.dir, '-BackupRoot', vBackup, '-CaptureId', 'cap-verify-1']);
    j = lastJson(res.stdout);
    ok(j && j.result === 'FAIL' && j.errors.includes('EXTRA_FILE'), 'VerifyOnly capture-root extra file FAIL EXTRA_FILE (F-04)');
    fs.unlinkSync(evilRoot);
    const capDescMissing = makeCapture(vBackup, 'cap-desc-missing', {
      instanceId: vTarget.instanceId, targetDir: vTarget.dir, epoch: 5,
      completed: '2026-01-03T00:00:00Z',
      files: [{ rel: 'plugins/FuguCore/config.yml', content: 'synthetic: true\n' }],
      manifestMutator: (m) => { delete m.dbDescriptors; return m; },
    });
    ok(capDescMissing !== null, 'descriptor-missing capture fixture built');
    res = runMaint(['-Action', 'verify-only', '-Target', vTarget.dir, '-BackupRoot', vBackup, '-CaptureId', 'cap-desc-missing']);
    j = lastJson(res.stdout);
    ok(j && j.result === 'FAIL' && j.errors.includes('DB_DESCRIPTORS_MISSING'), 'VerifyOnly missing dbDescriptors FAIL DB_DESCRIPTORS_MISSING (F-04)');
    makeCapture(vBackup, 'cap-desc-trav', {
      instanceId: vTarget.instanceId, targetDir: vTarget.dir, epoch: 5,
      completed: '2026-01-03T00:00:00Z',
      files: [{ rel: 'plugins/FuguCore/config.yml', content: 'synthetic: true\n' }],
      dbDescriptors: [{ relPath: '../../outside.db', schemaNamespace: 'fugu_core.schema_history', ddlFingerprintSha256: '0'.repeat(64), userVersion: 14 }],
    });
    res = runMaint(['-Action', 'verify-only', '-Target', vTarget.dir, '-BackupRoot', vBackup, '-CaptureId', 'cap-desc-trav']);
    j = lastJson(res.stdout);
    ok(j && j.result === 'FAIL' && j.errors.includes('DB_RELPATH_INVALID'), 'VerifyOnly descriptor traversal relPath FAIL DB_RELPATH_INVALID (F-04)');
    makeCapture(vBackup, 'cap-desc-rooted', {
      instanceId: vTarget.instanceId, targetDir: vTarget.dir, epoch: 5,
      completed: '2026-01-03T00:00:00Z',
      files: [{ rel: 'plugins/FuguCore/config.yml', content: 'synthetic: true\n' }],
      dbDescriptors: [{ relPath: 'C:/outside.db', schemaNamespace: 'fugu_core.schema_history', ddlFingerprintSha256: '0'.repeat(64), userVersion: 14 }],
    });
    res = runMaint(['-Action', 'verify-only', '-Target', vTarget.dir, '-BackupRoot', vBackup, '-CaptureId', 'cap-desc-rooted']);
    j = lastJson(res.stdout);
    ok(j && j.result === 'FAIL' && j.errors.includes('DB_RELPATH_INVALID'), 'VerifyOnly descriptor rooted relPath FAIL DB_RELPATH_INVALID (F-04)');
    // R2 P2-18: stray file directly under files/ is also EXTRA_FILE.
    writeText(cap.filesRoot, 'stray-direct.txt', 'stray\n');
    res = runMaint(['-Action', 'verify-only', '-Target', vTarget.dir, '-BackupRoot', vBackup, '-CaptureId', 'cap-verify-1']);
    j = lastJson(res.stdout);
    ok(j && j.result === 'FAIL' && j.errors.includes('EXTRA_FILE'), 'VerifyOnly files/ direct stray FAIL EXTRA_FILE (P2-18)');
    fs.unlinkSync(path.join(cap.filesRoot, 'stray-direct.txt'));
    // R2 P1: WAL-mode capture DB must verify idempotently; opening it in place
    // would create -shm/-wal in the capture (2nd run EXTRA_FILE). Copy-based
    // inspect keeps list/SHA/size/mtime identical across two consecutive runs.
    {
      const walCap = makeCapture(vBackup, 'cap-verify-wal', {
        instanceId: vTarget.instanceId, targetDir: vTarget.dir, epoch: 5,
        completed: '2026-01-03T00:00:00Z', withDb: true, dbJournal: 'wal',
        files: [{ rel: 'plugins/FuguCore/config.yml', content: 'synthetic: true\n' }],
      });
      const walArgs = ['-Action', 'verify-only', '-Target', vTarget.dir, '-BackupRoot', vBackup, '-CaptureId', 'cap-verify-wal'];
      const snap0 = snapshotTreeFull(walCap.capDir);
      let wres = runMaint(walArgs);
      let wj = expectOk(wres, 'verify-only WAL first run');
      eq(wj.result, 'PASS', 'VerifyOnly WAL capture PASS (run 1, R2 P1)');
      eq(String(wj.dbDescriptors[0].journalMode).toLowerCase(), 'wal', 'VerifyOnly WAL descriptor journalMode wal via copy');
      assert.deepEqual(snapshotTreeFull(walCap.capDir), snap0);
      ok(true, 'WAL capture tree identical after run 1 (list/sha/size/mtime, R2 P1)');
      wres = runMaint(walArgs);
      wj = expectOk(wres, 'verify-only WAL second run');
      eq(wj.result, 'PASS', 'VerifyOnly WAL capture PASS (run 2 consecutive, R2 P1)');
      assert.deepEqual(snapshotTreeFull(walCap.capDir), snap0);
      ok(true, 'WAL capture tree identical after run 2 (idempotent, R2 P1)');
      // Bundled -wal/-shm variant: a child process commits a write and holds a
      // read snapshot (real sidecars in the capture), then is killed so the
      // sidecars remain at rest (readable, like a real bundled capture).
      const walDbAbs = path.join(walCap.filesRoot, 'plugins', 'FuguCore', 'fugu-core.db');
      const walHolderScript = path.join(ROOT, 'wal-holder.mjs');
      const walReady = path.join(ROOT, 'wal-ready.txt');
      fs.writeFileSync(walHolderScript, `
import { DatabaseSync } from 'node:sqlite';
import fs from 'node:fs';
const db = new DatabaseSync(process.argv[2]);
db.prepare('INSERT INTO marker VALUES (?,?)').run('wal-live', 'held');
db.exec('BEGIN');
db.prepare('SELECT id FROM marker').all();
fs.writeFileSync(process.argv[3], 'ready');
setInterval(() => {}, 1000);
`, 'utf8');
      const walChild = spawn(process.execPath, [walHolderScript, walDbAbs, walReady], { stdio: 'ignore' });
      ok(await waitForFile(walReady, 15000), 'WAL sidecar holder child started');
      await stopChild(walChild);
      {
        ok(fs.existsSync(walDbAbs + '-wal') || fs.existsSync(walDbAbs + '-shm'), 'bundled WAL sidecars present in capture fixture');
        const manNow = JSON.parse(fs.readFileSync(walCap.manifestPath, 'utf8'));
        for (const suf of ['-wal', '-shm']) {
          const sp = walDbAbs + suf;
          if (fs.existsSync(sp)) {
            const relSide = 'plugins/FuguCore/fugu-core.db' + suf;
            manNow.files = manNow.files.filter((f) => f.relPath !== relSide);
            manNow.files.push({ relPath: relSide, size: fs.statSync(sp).size, sha256: sha256FileRetry(sp) });
          }
        }
        manNow.files.sort((a, b) => a.relPath.localeCompare(b.relPath));
        fs.writeFileSync(walCap.manifestPath, JSON.stringify(manNow, null, 2) + '\n', 'utf8');
        const sideNow = JSON.parse(fs.readFileSync(path.join(walCap.capDir, 'backup-manifest.sha256.json'), 'utf8'));
        sideNow.manifestSha256 = sha256File(walCap.manifestPath);
        fs.writeFileSync(path.join(walCap.capDir, 'backup-manifest.sha256.json'), JSON.stringify(sideNow, null, 2) + '\n', 'utf8');
        const snapB = snapshotTreeFull(walCap.capDir);
        wres = runMaint(walArgs);
        wj = expectOk(wres, 'verify-only bundled-sidecar run 1');
        eq(wj.result, 'PASS', 'VerifyOnly bundled -wal/-shm capture PASS (run 1, R2 P1)');
        wres = runMaint(walArgs);
        wj = expectOk(wres, 'verify-only bundled-sidecar run 2');
        eq(wj.result, 'PASS', 'VerifyOnly bundled -wal/-shm capture PASS (run 2, R2 P1)');
        assert.deepEqual(snapshotTreeFull(walCap.capDir), snapB);
        ok(true, 'bundled-sidecar capture identical after 2 verifies (shm not rewritten, R2 P1)');
      }
    }
  }

  // ---------- COMPLETE_COLD rotation ----------
  {
    const t = makeTarget(path.join(ROOT, 'cold-target'));
    const backup = path.join(ROOT, 'cold-backup');
    fs.mkdirSync(backup, { recursive: true });
    const inst = t.instanceId;
    const baseOpts = { instanceId: inst, targetDir: t.dir, files: [{ rel: 'data.txt', content: 'x\n' }] };
    const cOld1 = makeCapture(backup, 'cap-old-1', { ...baseOpts, epoch: 3, completed: '2026-01-01T00:00:00Z', pinMarker: true });
    const cOld2 = makeCapture(backup, 'cap-old-2', { ...baseOpts, epoch: 4, completed: '2026-01-02T00:00:00Z' });
    const cMid3 = makeCapture(backup, 'cap-mid-3', { ...baseOpts, epoch: 5, completed: '2026-01-03T00:00:00Z' });
    const cNew4 = makeCapture(backup, 'cap-new-4', { ...baseOpts, epoch: 6, completed: '2026-01-04T00:00:00Z' });
    const cNew5 = makeCapture(backup, 'cap-new-5', { ...baseOpts, epoch: 7, completed: '2026-01-05T00:00:00Z' });
    const cOther = makeCapture(backup, 'cap-other-0', { ...baseOpts, instanceId: 'otherinst-0000000000000000', epoch: 99, completed: '2026-01-06T00:00:00Z' });
    // R1 SubQ P2-08 pins: pre-deploy-* captureId and manifest pinned:true.
    const cPreDeploy = makeCapture(backup, 'pre-deploy-20260101', { ...baseOpts, epoch: 4, completed: '2026-01-02T12:00:00Z' });
    const cPinManifest = makeCapture(backup, 'cap-pinman-6', { ...baseOpts, epoch: 5, completed: '2026-01-03T12:00:00Z', manifestPinned: true });
    for (const c of [cOld1, cOld2, cMid3, cNew4, cNew5, cPreDeploy, cPinManifest]) backupLedger(backup, c, inst);
    backupLedger(backup, cOther, 'otherinst-0000000000000000');
    // Successor proof: cap-new-4 restore-verified. cap-new-5 has ONLY a verify-only ledger trap.
    writeLedger(backup, 'cap-new-4', 'restore', 'restore-new4', { instanceId: inst, manifestSha256: cNew4.manifestSha, manifestEpoch: 6, generationId: cNew4.manifest.generationId, fullRestoreVerified: true });
    writeLedger(backup, 'cap-new-5', 'verify-only', 'verify-new5', { instanceId: inst, manifestSha256: cNew5.manifestSha, manifestEpoch: 7, fullRestoreVerified: true });
    fs.mkdirSync(path.join(backup, 'captures', '.staging-junk'), { recursive: true });
    const quarKeep = writeText(path.join(backup, 'state', inst, 'quarantine', 'run-q'), 'keep.txt', 'quarantine-keep\n');

    const auditArgs = ['-Action', 'rotate-cold', '-Target', t.dir, '-BackupRoot', backup, '-ColdKeepNewest', '1', '-MinFreeBytes', '1'];
    let res = runMaint(auditArgs);
    let j = expectOk(res, 'rotate-cold audit');
    eq(j.mode, 'audit', 'rotate-cold audit mode without -Apply');
    eq(j.policy.coldKeepNewest, 1, 'rotate-cold policy echoed (coldKeepNewest=1)');
    setEq(j.deletableCaptureIds, ['cap-old-2', 'cap-mid-3'], 'audit deletable = only successor-verified excess');
    const byId = Object.fromEntries(j.entries.map((e) => [e.captureId, e]));
    ok(byId['cap-old-1'].reasons.includes('PINNED'), 'pinned old-1 protected');
    ok(byId['cap-new-4'].reasons.includes('NO_VERIFIED_SUCCESSOR'), 'new-4 protected: successor only VerifyOnly trap');
    ok(byId['cap-new-5'].reasons.includes('LAST_HEALTHY'), 'new-5 protected as last healthy');
    ok(byId['cap-new-5'].reasons.includes('NEWEST_AWAITING_CONFIRMATION'), 'new-5 protected as newest awaiting confirmation');
    ok(byId['cap-mid-3'].successorVerified === true && byId['cap-mid-3'].successorCaptureId === 'cap-new-4', 'mid-3 successor is restore-verified new-4');
    ok(byId['cap-other-0'].reasons.includes('OTHER_INSTANCE_IGNORED'), 'other-instance capture ignored');
    ok(byId['pre-deploy-20260101'].reasons.includes('PINNED'), 'pre-deploy-* captureId pin protected (SubQ P2-08)');
    ok(byId['cap-pinman-6'].reasons.includes('PINNED'), 'manifest pinned:true protected (SubQ P2-08)');
    ok(byId['.staging-junk'] && byId['.staging-junk'].reasons.includes('STAGING_PROTECTED'), '.staging protected');
    for (const id of ['cap-old-1', 'cap-old-2', 'cap-mid-3', 'cap-new-4', 'cap-new-5', 'cap-other-0', 'pre-deploy-20260101', 'cap-pinman-6']) {
      ok(existsAbs(path.join(backup, 'captures', id)), 'audit deleted nothing: ' + id);
    }

    res = runMaint([...auditArgs, '-Apply', '-DryRun']);
    j = expectOk(res, 'rotate-cold DryRun overrides Apply');
    eq(j.mode, 'audit', 'DryRun wins over Apply');
    ok(existsAbs(path.join(backup, 'captures', 'cap-old-2')), 'DryRun+Apply deleted nothing');

    // op.lock busy: apply must refuse immediately and delete nothing
    const holder = startLockHolder(t.dir);
    try {
      ok(await waitForFile(path.join(t.dir, '.fugu-infra', 'op.lock.owner.json'), 20000), 'cold holder lock acquired');
      res = runMaint([...auditArgs, '-Apply']);
      expectFail(res, 'rotate-cold apply op.lock busy', /OP_LOCK_BUSY/);
      ok(existsAbs(path.join(backup, 'captures', 'cap-old-2')), 'op.lock busy apply deleted nothing');
    } finally { await stopChild(holder); }

    // R1 F-07 preflight: a retired-ledger destination conflict must abort
    // before ANY mutation (all candidates and active ledgers intact).
    {
      const conflictDir = path.join(backup, 'state', inst, 'retired-ledger', 'cap-old-2');
      fs.mkdirSync(conflictDir, { recursive: true });
      const cres = runMaint([...auditArgs, '-Apply']);
      expectFail(cres, 'retired-ledger conflict preflight', /LEDGER_RETIRE_CONFLICT/);
      ok(existsAbs(path.join(backup, 'captures', 'cap-old-2')) && existsAbs(path.join(backup, 'captures', 'cap-mid-3')), 'retired conflict deleted nothing (preflight, F-07)');
      ok(existsAbs(path.join(backup, 'verification-ledger', 'cap-old-2', 'backup', 'backup-cap-old-2.json')), 'retired conflict kept active ledger intact');
      fs.rmSync(conflictDir, { recursive: true, force: true });
    }
    res = runMaint([...auditArgs, '-Apply']);
    j = expectOk(res, 'rotate-cold apply');
    setEq(j.deletedCaptureIds, ['cap-old-2', 'cap-mid-3'], 'apply deleted exactly successor-verified excess');
    setEq(j.retiredLedgerCaptureIds, ['cap-mid-3', 'cap-old-2'], 'deleted captures ledgers evacuated to retired-ledger');
    ok(!existsAbs(path.join(backup, 'captures', 'cap-old-2')), 'cap-old-2 deleted');
    ok(!existsAbs(path.join(backup, 'captures', 'cap-mid-3')), 'cap-mid-3 deleted');
    for (const id of ['cap-old-1', 'cap-new-4', 'cap-new-5', 'cap-other-0', 'pre-deploy-20260101', 'cap-pinman-6']) ok(existsAbs(path.join(backup, 'captures', id)), 'protected remains after apply: ' + id);
    ok(existsAbs(path.join(backup, 'captures', '.staging-junk')), '.staging-junk remains after apply');
    ok(existsAbs(quarKeep), 'quarantine remains after apply');
    ok(!existsAbs(path.join(backup, 'verification-ledger', 'cap-old-2')), 'active ledger for deleted capture evacuated (old-2)');
    ok(existsAbs(path.join(backup, 'state', inst, 'retired-ledger', 'cap-old-2', 'backup', 'backup-cap-old-2.json')), 'retired ledger preserved on disk (old-2)');
    ok(existsAbs(path.join(backup, 'verification-ledger', 'cap-new-4', 'restore', 'restore-new4.json')), 'successor restore ledger still active');

    const inspRes = runPsCommand(`. ${psQuote(INFRA_PS1)}; $r = Inspect-FuguInfraState -Target ${psQuote(t.dir)} -BackupRoot ${psQuote(backup)}; [pscustomobject][ordered]@{ manifestCorrupt = [bool]$r.manifestCorrupt; ledgerCorrupt = [bool]$r.ledgerCorrupt; classification = [string]$r.classification; manifestCount = $r.manifestCount; ledgerCount = $r.ledgerCount } | ConvertTo-Json -Compress`);
    const insp = expectOk(inspRes, 'post-delete Inspect');
    eq(insp.manifestCorrupt, false, 'post-delete Inspect manifestCorrupt=false');
    eq(insp.ledgerCorrupt, false, 'post-delete Inspect ledgerCorrupt=false (retired ledger evacuation works)');
  }
  // Free-space fail-closed (separate fixture)
  {
    const t = makeTarget(path.join(ROOT, 'free-target'));
    const backup = path.join(ROOT, 'free-backup');
    fs.mkdirSync(backup, { recursive: true });
    const inst = t.instanceId;
    const bOpts = { instanceId: inst, targetDir: t.dir, files: [{ rel: 'data.txt', content: 'x\n' }] };
    const fOld = makeCapture(backup, 'cap-free-old', { ...bOpts, epoch: 3, completed: '2026-01-01T00:00:00Z' });
    const fNew = makeCapture(backup, 'cap-free-new', { ...bOpts, epoch: 4, completed: '2026-01-02T00:00:00Z' });
    backupLedger(backup, fOld, inst); backupLedger(backup, fNew, inst);
    writeLedger(backup, 'cap-free-new', 'restore', 'restore-free', { instanceId: inst, manifestSha256: fNew.manifestSha, manifestEpoch: 4, fullRestoreVerified: true });
    // SubQ P2-07: apply without explicit -MinFreeBytes is refused.
    let mres = runMaint(['-Action', 'rotate-cold', '-Target', t.dir, '-BackupRoot', backup, '-ColdKeepNewest', '1', '-Apply']);
    expectFail(mres, 'apply without MinFreeBytes', /MIN_FREE_BYTES_REQUIRED/);
    ok(existsAbs(path.join(backup, 'captures', 'cap-free-old')), 'MIN_FREE_BYTES_REQUIRED deleted nothing (P2-07)');
    // R1 F-05: audit also reports blockedCode/CRITICAL/ok=false under shortage.
    mres = runMaint(['-Action', 'rotate-cold', '-Target', t.dir, '-BackupRoot', backup, '-ColdKeepNewest', '1', '-MinFreeBytes', '1099511627776', '-FreeBytesOverride', '1024', '-TestFixtureOnly']);
    expectFail(mres, 'audit free-space blocked', /FREE_SPACE_INSUFFICIENT/);
    const aj = lastJson(mres.stdout);
    ok(aj && aj.ok === false && aj.severity === 'CRITICAL' && aj.blockedCode === 'FREE_SPACE_INSUFFICIENT' && aj.mode === 'audit', 'audit free-space shortage blockedCode/CRITICAL/ok=false (F-05)');
    ok(existsAbs(path.join(backup, 'captures', 'cap-free-old')), 'audit blocked deleted nothing');
    const res = runMaint(['-Action', 'rotate-cold', '-Target', t.dir, '-BackupRoot', backup, '-ColdKeepNewest', '1', '-MinFreeBytes', '1099511627776', '-FreeBytesOverride', '1024', '-TestFixtureOnly', '-Apply']);
    expectFail(res, 'free-space fail-closed', /CRITICAL|FREE_SPACE_INSUFFICIENT/);
    const j = lastJson(res.stdout);
    ok(j && j.severity === 'CRITICAL' && j.blockedCode === 'FREE_SPACE_INSUFFICIENT', 'free-space shortage is CRITICAL fail-closed');
    ok(existsAbs(path.join(backup, 'captures', 'cap-free-old')), 'free-space fail-closed deleted nothing');
    ok(!existsAbs(path.join(backup, 'state', inst, 'retired-ledger', 'cap-free-old')), 'free-space fail-closed moved no ledger');
    // R2 SubQ P2-16: rotate-cold apply refused while maintenance.lock non-CLEAR.
    {
      const mlPath = path.join(t.dir, '.fugu-infra', 'maintenance.lock.json');
      fs.mkdirSync(path.dirname(mlPath), { recursive: true });
      fs.writeFileSync(mlPath, JSON.stringify({ schemaVersion: 1, instanceId: inst, state: 'IN_PROGRESS_ROTATE', runId: 'other-run', updatedAtUtc: '2026-01-01T00:00:00Z' }) + '\n', 'utf8');
      const lres = runMaint(['-Action', 'rotate-cold', '-Target', t.dir, '-BackupRoot', backup, '-ColdKeepNewest', '1', '-MinFreeBytes', '1', '-Apply']);
      expectFail(lres, 'rotate-cold apply maintenance.lock non-CLEAR', /MAINTENANCE_LOCK_REFUSED/);
      ok(existsAbs(path.join(backup, 'captures', 'cap-free-old')), 'maintenance.lock refused cold apply deleted nothing (P2-16)');
      fs.unlinkSync(mlPath);
    }
  }
  // Manifest-invalid fail-closed (separate fixture)
  {
    const t = makeTarget(path.join(ROOT, 'badman-target'));
    const backup = path.join(ROOT, 'badman-backup');
    fs.mkdirSync(backup, { recursive: true });
    const inst = t.instanceId;
    const bOpts = { instanceId: inst, targetDir: t.dir, files: [{ rel: 'data.txt', content: 'x\n' }] };
    const cBad = makeCapture(backup, 'cap-bad-0', { ...bOpts, epoch: 2, completed: '2025-12-31T00:00:00Z', corruptSidecar: true });
    const cOld = makeCapture(backup, 'cap-good-old', { ...bOpts, epoch: 3, completed: '2026-01-01T00:00:00Z' });
    const cNew = makeCapture(backup, 'cap-good-new', { ...bOpts, epoch: 4, completed: '2026-01-02T00:00:00Z' });
    backupLedger(backup, cOld, inst); backupLedger(backup, cNew, inst);
    writeLedger(backup, 'cap-good-new', 'restore', 'restore-good', { instanceId: inst, manifestSha256: cNew.manifestSha, manifestEpoch: 4, fullRestoreVerified: true });
    let res = runMaint(['-Action', 'rotate-cold', '-Target', t.dir, '-BackupRoot', backup, '-ColdKeepNewest', '1']);
    let j = expectOk(res, 'bad-manifest audit');
    const badEntry = j.entries.find((e) => e.captureId === 'cap-bad-0');
    ok(badEntry && badEntry.reasons.includes('MANIFEST_INVALID'), 'corrupt manifest capture protected MANIFEST_INVALID in audit');
    res = runMaint(['-Action', 'rotate-cold', '-Target', t.dir, '-BackupRoot', backup, '-ColdKeepNewest', '1', '-MinFreeBytes', '1', '-Apply']);
    expectFail(res, 'bad-manifest apply fail-closed', /MANIFEST_INVALID_FAIL_CLOSED/);
    ok(existsAbs(cBad.capDir) && existsAbs(cOld.capDir), 'manifest-invalid apply fail-closed deleted nothing');
  }

  // ---------- Successor ledger binding negatives (R1 F-03/F-08, SubQ P2-10) ----------
  {
    function makeColdPair(rootName, opts = {}) {
      const t = makeTarget(path.join(ROOT, rootName + '-target'));
      const backup = path.join(ROOT, rootName + '-backup');
      fs.mkdirSync(backup, { recursive: true });
      const inst = t.instanceId;
      const bOpts = { instanceId: inst, targetDir: t.dir, files: [{ rel: 'data.txt', content: 'x\n' }] };
      const cand = makeCapture(backup, 'cap-cand', { ...bOpts, epoch: opts.candEpoch ?? 5, completed: opts.candCompleted || '2026-01-04T01:00:00Z' });
      const succ = makeCapture(backup, 'cap-succ', { ...bOpts, epoch: opts.succEpoch ?? 6, completed: opts.succCompleted || '2026-01-05T00:00:00Z' });
      backupLedger(backup, cand, inst);
      backupLedger(backup, succ, inst);
      return { t, backup, inst, cand, succ };
    }
    function auditPair(pair) {
      const res = runMaint(['-Action', 'rotate-cold', '-Target', pair.t.dir, '-BackupRoot', pair.backup, '-ColdKeepNewest', '1']);
      const j = expectOk(res, 'successor-variant audit');
      return Object.fromEntries(j.entries.map((e) => [e.captureId, e]));
    }
    const variants = [
      ['sha', (p) => writeLedger(p.backup, 'cap-succ', 'restore', 'restore-1', { instanceId: p.inst, manifestSha256: '0'.repeat(64), manifestEpoch: 6, fullRestoreVerified: true })],
      ['epoch', (p) => writeLedger(p.backup, 'cap-succ', 'restore', 'restore-1', { instanceId: p.inst, manifestSha256: p.succ.manifestSha, manifestEpoch: 999, fullRestoreVerified: true })],
      ['instance', (p) => writeLedger(p.backup, 'cap-succ', 'restore', 'restore-1', { instanceId: 'otherinst-0000000000000000', manifestSha256: p.succ.manifestSha, manifestEpoch: 6, fullRestoreVerified: true })],
      ['kindfield', (p) => writeLedger(p.backup, 'cap-succ', 'restore', 'restore-1', { instanceId: p.inst, manifestSha256: p.succ.manifestSha, manifestEpoch: 6, fullRestoreVerified: true, kind: 'verify-only' })],
      ['kindmissing', (p) => writeLedger(p.backup, 'cap-succ', 'restore', 'restore-1', { instanceId: p.inst, manifestSha256: p.succ.manifestSha, manifestEpoch: 6, fullRestoreVerified: true, __omitKind: true })],
      ['runidfile', (p) => writeLedger(p.backup, 'cap-succ', 'restore', 'restore-1', { instanceId: p.inst, manifestSha256: p.succ.manifestSha, manifestEpoch: 6, fullRestoreVerified: true, __fileRunId: 'restore-other' })],
      ['runidempty', (p) => writeLedger(p.backup, 'cap-succ', 'restore', '', { instanceId: p.inst, manifestSha256: p.succ.manifestSha, manifestEpoch: 6, runId: '', fullRestoreVerified: true })],
    ];
    for (const [name, writer] of variants) {
      const pair = makeColdPair('succ-' + name);
      writer(pair);
      const byId = auditPair(pair);
      ok(byId['cap-cand'].successorVerified === false && byId['cap-cand'].deletable === false, 'successor ledger mismatch rejected: ' + name + ' (F-03/F-08)');
    }
    // TZ: successor string looks newer (+09:00 wall clock) but UTC is older.
    {
      const pair = makeColdPair('succ-tz', { candEpoch: 5, succEpoch: 5, candCompleted: '2026-01-04T01:00:00Z', succCompleted: '2026-01-04T05:00:00+09:00' });
      writeLedger(pair.backup, 'cap-succ', 'restore', 'restore-1', { instanceId: pair.inst, manifestSha256: pair.succ.manifestSha, manifestEpoch: 5, fullRestoreVerified: true });
      const byId = auditPair(pair);
      ok(byId['cap-cand'].successorVerified === false, 'TZ-offset successor not newer in UTC (P2-10)');
    }
    // Invalid successor date (same epoch): never a successor; successor itself protected.
    {
      const pair = makeColdPair('succ-baddate', { candEpoch: 5, succEpoch: 5, candCompleted: '2026-01-04T01:00:00Z', succCompleted: 'not-a-date' });
      writeLedger(pair.backup, 'cap-succ', 'restore', 'restore-1', { instanceId: pair.inst, manifestSha256: pair.succ.manifestSha, manifestEpoch: 5, fullRestoreVerified: true });
      const byId = auditPair(pair);
      ok(byId['cap-cand'].successorVerified === false, 'invalid-date successor never counts (P2-10)');
      ok(byId['cap-succ'].reasons.includes('DATE_INVALID_PROTECTED'), 'invalid-date generation protected DATE_INVALID_PROTECTED (P2-10)');
    }
  }
  // ---------- Ledger rollback on mid-loop delete failure (R1 F-07) ----------
  {
    const t = makeTarget(path.join(ROOT, 'rollback-target'));
    const backup = path.join(ROOT, 'rollback-backup');
    fs.mkdirSync(backup, { recursive: true });
    const inst = t.instanceId;
    const bOpts = { instanceId: inst, targetDir: t.dir, files: [{ rel: 'data.txt', content: 'rb\n' }] };
    const rbOld = makeCapture(backup, 'cap-rb-old', { ...bOpts, epoch: 3, completed: '2026-01-01T00:00:00Z' });
    const rbMid = makeCapture(backup, 'cap-rb-mid', { ...bOpts, epoch: 4, completed: '2026-01-02T00:00:00Z' });
    const rbNew = makeCapture(backup, 'cap-rb-new', { ...bOpts, epoch: 5, completed: '2026-01-03T00:00:00Z' });
    backupLedger(backup, rbOld, inst); backupLedger(backup, rbMid, inst); backupLedger(backup, rbNew, inst);
    writeLedger(backup, 'cap-rb-new', 'restore', 'restore-rb', { instanceId: inst, manifestSha256: rbNew.manifestSha, manifestEpoch: 5, fullRestoreVerified: true });
    const midLocked = path.join(rbMid.filesRoot, 'data.txt');
    const lh = fs.openSync(midLocked, 'r+');
    try {
      const res = runMaint(['-Action', 'rotate-cold', '-Target', t.dir, '-BackupRoot', backup, '-ColdKeepNewest', '1', '-MinFreeBytes', '1', '-Apply']);
      expectFail(res, 'rollback on locked mid candidate', /ROTATE_DELETE_FAILED_ROLLBACK/);
      ok(true, 'mid-loop delete failure triggers rollback path (F-07)');
      ok(!existsAbs(rbOld.capDir), 'rollback fixture: oldest candidate deleted before failure');
      ok(existsAbs(rbMid.capDir), 'rollback fixture: locked candidate capture intact');
      ok(existsAbs(path.join(backup, 'verification-ledger', 'cap-rb-mid', 'backup', 'backup-cap-rb-mid.json')), 'rollback restored surviving candidate ledger to active root (F-07)');
      ok(!existsAbs(path.join(backup, 'state', inst, 'retired-ledger', 'cap-rb-mid')), 'rollback left no retired ledger for surviving candidate');
      ok(existsAbs(path.join(backup, 'state', inst, 'retired-ledger', 'cap-rb-old', 'backup', 'backup-cap-rb-old.json')), 'deleted candidate ledger stays retired');
    } finally { try { fs.closeSync(lh); } catch (_) {} }
    const inspRes = runPsCommand(`. ${psQuote(INFRA_PS1)}; $r = Inspect-FuguInfraState -Target ${psQuote(t.dir)} -BackupRoot ${psQuote(backup)}; [pscustomobject][ordered]@{ manifestCorrupt = [bool]$r.manifestCorrupt; ledgerCorrupt = [bool]$r.ledgerCorrupt } | ConvertTo-Json -Compress`);
    const insp = expectOk(inspRes, 'post-rollback Inspect');
    eq(insp.manifestCorrupt, false, 'post-rollback Inspect manifestCorrupt=false');
    eq(insp.ledgerCorrupt, false, 'post-rollback Inspect ledgerCorrupt=false (rollback keeps survivors consistent)');
  }

  // ---------- stage-* rotation ----------
  {
    const t = makeTarget(path.join(ROOT, 'stage-target'));
    const stageRoot = path.join(t.dir, 'plugin-backups');
    fs.mkdirSync(stageRoot, { recursive: true });
    const stageNames = [];
    for (let d = 1; d <= 12; d++) {
      const name = 'stage-20260101-' + String(d).padStart(6, '0');
      stageNames.push(name);
      const dir = path.join(stageRoot, name);
      fs.mkdirSync(dir, { recursive: true });
      fs.writeFileSync(path.join(dir, 'payload.txt'), 'payload-' + name + '\n', 'utf8');
      if (d === 1) {
        fs.writeFileSync(path.join(dir, 'manifest.json'), '{invalid json', 'utf8');
      } else if (d === 4) {
        fs.writeFileSync(path.join(dir, 'manifest.json'), JSON.stringify({ createdAtUtc: '2026-01-04T00:00:00Z', pinned: true, files: [] }) + '\n', 'utf8');
      } else {
        fs.writeFileSync(path.join(dir, 'manifest.json'), JSON.stringify({ createdAtUtc: '2026-01-' + String(d).padStart(2, '0') + 'T00:00:00Z', files: [{ relPath: 'payload.txt', size: 10, sha256: '0'.repeat(64) }] }) + '\n', 'utf8');
      }
      if (d === 3) fs.writeFileSync(path.join(dir, 'maintenance.pin'), 'pin\n', 'utf8');
      const mt = new Date(2026, 0, d, 12, 0, 0);
      fs.utimesSync(dir, mt, mt);
    }
    const outsideStage = path.join(ROOT, 'outside-stage-target');
    fs.mkdirSync(outsideStage, { recursive: true });
    fs.writeFileSync(path.join(outsideStage, 'keep.txt'), 'outside-keep\n', 'utf8');
    const juncName = 'stage-20251231-000000';
    fs.symlinkSync(outsideStage, path.join(stageRoot, juncName), 'junction');
    try { const old = new Date(2025, 11, 31, 12, 0, 0); fs.utimesSync(path.join(stageRoot, juncName), old, old); } catch (_) {}

    const pinArg = 'stage-20260101-000005';
    let res = runMaint(['-Action', 'rotate-stage', '-Target', t.dir, '-StageKeepNewest', '10', '-PinnedStageNames', pinArg]);
    let j = expectOk(res, 'rotate-stage audit keep10');
    eq(j.policy.stageKeepNewest, 10, 'stage policy echoed keep=10');
    eq(j.instanceId, t.instanceId, 'stage audit instanceId present and correct (R2 P2-01)');
    setEq(j.deletableStageNames, ['stage-20260101-000002'], 'stage audit keep10 deletable only oldest valid excess');
    const byName = Object.fromEntries(j.entries.map((e) => [e.name, e]));
    ok(byName['stage-20260101-000001'].reasons.includes('MANIFEST_INVALID'), 'corrupt stage manifest protected');
    ok(byName[juncName].reasons.includes('REPARSE_POINT_PROTECTED'), 'reparse stage junction protected');
    ok(byName['stage-20260101-000012'].reasons.includes('CURRENT'), 'newest stage is CURRENT protected');
    ok(byName['stage-20260101-000011'].reasons.includes('PREVIOUS'), 'second stage is PREVIOUS protected');
    eq(byName['stage-20260101-000012'].orderKeySource, 'manifest-createdAtUtc', 'stage rank source is manifest createdAtUtc (F-01)');
    // R1 F-05: stage audit under free-space shortage reports CRITICAL blocked.
    {
      const fres = runMaint(['-Action', 'rotate-stage', '-Target', t.dir, '-StageKeepNewest', '10', '-MinFreeBytes', '1099511627776', '-FreeBytesOverride', '1024', '-TestFixtureOnly']);
      expectFail(fres, 'stage audit free-space blocked', /FREE_SPACE_INSUFFICIENT/);
      const fj = lastJson(fres.stdout);
      ok(fj && fj.ok === false && fj.severity === 'CRITICAL' && fj.mode === 'audit', 'stage audit free-space CRITICAL blocked (F-05)');
    }

    res = runMaint(['-Action', 'rotate-stage', '-Target', t.dir, '-StageKeepNewest', '3', '-PinnedStageNames', pinArg]);
    j = expectOk(res, 'rotate-stage audit keep3');
    setEq(j.deletableStageNames, ['stage-20260101-000002', 'stage-20260101-000006', 'stage-20260101-000007', 'stage-20260101-000008', 'stage-20260101-000009'], 'stage audit keep3+pins deletable set');
    const byName3 = Object.fromEntries(j.entries.map((e) => [e.name, e]));
    ok(byName3['stage-20260101-000003'].reasons.includes('PINNED'), 'marker-file pin protected');
    ok(byName3['stage-20260101-000004'].reasons.includes('PINNED'), 'manifest pinned=true protected');
    ok(byName3[pinArg].reasons.includes('PINNED'), 'param pin protected');
    for (const n of stageNames) ok(existsAbs(path.join(stageRoot, n)), 'stage audit deleted nothing: ' + n);

    const holder = startLockHolder(t.dir);
    try {
      ok(await waitForFile(path.join(t.dir, '.fugu-infra', 'op.lock.owner.json'), 20000), 'stage holder lock acquired');
      res = runMaint(['-Action', 'rotate-stage', '-Target', t.dir, '-StageKeepNewest', '3', '-PinnedStageNames', pinArg, '-MinFreeBytes', '1', '-Apply']);
      expectFail(res, 'rotate-stage apply op.lock busy', /OP_LOCK_BUSY/);
      ok(existsAbs(path.join(stageRoot, 'stage-20260101-000002')), 'stage op.lock busy deleted nothing');
    } finally { await stopChild(holder); }

    // SubQ P2-07 negative + stage apply free-space blocked (F-08), before real apply.
    res = runMaint(['-Action', 'rotate-stage', '-Target', t.dir, '-StageKeepNewest', '3', '-PinnedStageNames', pinArg, '-Apply']);
    expectFail(res, 'stage apply without MinFreeBytes', /MIN_FREE_BYTES_REQUIRED/);
    res = runMaint(['-Action', 'rotate-stage', '-Target', t.dir, '-StageKeepNewest', '3', '-PinnedStageNames', pinArg, '-MinFreeBytes', '1099511627776', '-FreeBytesOverride', '1024', '-TestFixtureOnly', '-Apply']);
    expectFail(res, 'stage apply free-space blocked', /FREE_SPACE_INSUFFICIENT/);
    ok(existsAbs(path.join(stageRoot, 'stage-20260101-000002')), 'stage apply blocked variants deleted nothing');
    res = runMaint(['-Action', 'rotate-stage', '-Target', t.dir, '-StageKeepNewest', '3', '-PinnedStageNames', pinArg, '-MinFreeBytes', '1', '-Apply']);
    j = expectOk(res, 'rotate-stage apply keep3');
    setEq(j.deletedStageNames, ['stage-20260101-000002', 'stage-20260101-000006', 'stage-20260101-000007', 'stage-20260101-000008', 'stage-20260101-000009'], 'stage apply deleted only unpinned excess');
    for (const n of ['stage-20260101-000001', 'stage-20260101-000003', 'stage-20260101-000004', 'stage-20260101-000005', 'stage-20260101-000010', 'stage-20260101-000011', 'stage-20260101-000012']) {
      ok(existsAbs(path.join(stageRoot, n)), 'stage protected remains: ' + n);
    }
    ok(existsAbs(path.join(stageRoot, juncName)), 'stage junction remains');
    ok(existsAbs(path.join(outsideStage, 'keep.txt')), 'junction target outside stageRoot untouched');
  }

  // ---------- Stage order key: createdAtUtc priority (R1 F-01) ----------
  {
    const t = makeTarget(path.join(ROOT, 'stageorder-target'));
    const stageRoot = path.join(t.dir, 'plugin-backups');
    fs.mkdirSync(stageRoot, { recursive: true });
    function mkStage(name, createdUtc, mtime) {
      const dir = path.join(stageRoot, name);
      fs.mkdirSync(dir, { recursive: true });
      fs.writeFileSync(path.join(dir, 'payload.txt'), 'p\n', 'utf8');
      fs.writeFileSync(path.join(dir, 'manifest.json'), JSON.stringify({ createdAtUtc: createdUtc, files: [] }) + '\n', 'utf8');
      fs.utimesSync(dir, mtime, mtime);
      return dir;
    }
    // mtimes are fully reversed against createdAtUtc (newest created = oldest mtime).
    mkStage('stage-20260101-120000', '2026-01-01T00:00:00Z', new Date(2026, 0, 22, 12));
    mkStage('stage-20260102-120000', '2026-01-02T00:00:00Z', new Date(2026, 0, 21, 12));
    mkStage('stage-20260103-120000', '2026-01-03T00:00:00Z', new Date(2026, 0, 20, 12));
    mkStage('stage-20260104-120000', '2026-01-04T00:00:00Z', new Date(2026, 0, 19, 12));
    let res = runMaint(['-Action', 'rotate-stage', '-Target', t.dir, '-StageKeepNewest', '2']);
    let j = expectOk(res, 'stage-order audit keep2');
    let byName = Object.fromEntries(j.entries.map((e) => [e.name, e]));
    ok(byName['stage-20260104-120000'].reasons.includes('CURRENT'), 'CURRENT follows createdAtUtc, not newest mtime (F-01)');
    ok(byName['stage-20260103-120000'].reasons.includes('PREVIOUS'), 'PREVIOUS follows createdAtUtc (F-01)');
    eq(byName['stage-20260104-120000'].orderKeySource, 'manifest-createdAtUtc', 'orderKeySource manifest-createdAtUtc (F-01)');
    setEq(j.deletableStageNames, ['stage-20260101-120000', 'stage-20260102-120000'], 'keep2 protects createdAtUtc-newest two despite reversed mtimes (F-01)');
    // Pin-marker creation updates dir mtime to now; rank must NOT change.
    fs.writeFileSync(path.join(stageRoot, 'stage-20260101-120000', 'maintenance.pin'), 'pin\n', 'utf8');
    res = runMaint(['-Action', 'rotate-stage', '-Target', t.dir, '-StageKeepNewest', '2']);
    j = expectOk(res, 'stage-order audit after pin marker');
    byName = Object.fromEntries(j.entries.map((e) => [e.name, e]));
    ok(byName['stage-20260104-120000'].reasons.includes('CURRENT'), 'CURRENT unchanged after pin-marker mtime bump (F-01)');
    ok(byName['stage-20260103-120000'].reasons.includes('PREVIOUS'), 'PREVIOUS unchanged after pin-marker mtime bump (F-01)');
    ok(byName['stage-20260101-120000'].reasons.includes('PINNED'), 'pin-marker stage protected after mtime bump (F-01)');
    setEq(j.deletableStageNames, ['stage-20260102-120000'], 'pin mtime bump does not change retention set (F-01)');
  }

  // ---------- Stage corrupt-newest rank + -N tie-break + fallbacks (R2) ----------
  {
    const t = makeTarget(path.join(ROOT, 'stagevalid-target'));
    const stageRoot = path.join(t.dir, 'plugin-backups');
    fs.mkdirSync(stageRoot, { recursive: true });
    function mkStageV(name, manifestText, createdForMtime) {
      const dir = path.join(stageRoot, name);
      fs.mkdirSync(dir, { recursive: true });
      fs.writeFileSync(path.join(dir, 'payload.txt'), 'p\n', 'utf8');
      fs.writeFileSync(path.join(dir, 'manifest.json'), manifestText, 'utf8');
      const mt = new Date(createdForMtime);
      fs.utimesSync(dir, mt, mt);
      return dir;
    }
    mkStageV('stage-20260104-120000', '{corrupt', '2026-01-04T12:00:00Z');
    mkStageV('stage-20260103-120000', JSON.stringify({ createdAtUtc: '2026-01-03T00:00:00Z', files: [] }) + '\n', '2026-01-03T12:00:00Z');
    mkStageV('stage-20260102-120000', JSON.stringify({ createdAtUtc: '2026-01-02T00:00:00Z', files: [] }) + '\n', '2026-01-02T12:00:00Z');
    mkStageV('stage-20260101-120000', JSON.stringify({ createdAtUtc: '2026-01-01T00:00:00Z', files: [] }) + '\n', '2026-01-01T12:00:00Z');
    let res = runMaint(['-Action', 'rotate-stage', '-Target', t.dir, '-StageKeepNewest', '2']);
    let j = expectOk(res, 'stage corrupt-newest audit keep2');
    let byName = Object.fromEntries(j.entries.map((e) => [e.name, e]));
    ok(byName['stage-20260104-120000'].reasons.includes('MANIFEST_INVALID') && !byName['stage-20260104-120000'].reasons.includes('CURRENT'), 'corrupt newest stage protected without CURRENT (R2 P2-02)');
    ok(byName['stage-20260103-120000'].reasons.includes('CURRENT'), 'newest VALID stage is CURRENT (corrupt consumes no rank, P2-02)');
    ok(byName['stage-20260102-120000'].reasons.includes('PREVIOUS'), 'second VALID stage is PREVIOUS (P2-02)');
    setEq(j.deletableStageNames, ['stage-20260101-120000'], 'keep2 protects two newest valid despite corrupt newest (P2-02)');
    // R2 SubQ P2-16: stage apply refused while maintenance.lock non-CLEAR.
    const mlPath = path.join(t.dir, '.fugu-infra', 'maintenance.lock.json');
    fs.mkdirSync(path.dirname(mlPath), { recursive: true });
    fs.writeFileSync(mlPath, JSON.stringify({ schemaVersion: 1, instanceId: t.instanceId, state: 'IN_PROGRESS_STAGE', runId: 'other-run', updatedAtUtc: '2026-01-01T00:00:00Z' }) + '\n', 'utf8');
    res = runMaint(['-Action', 'rotate-stage', '-Target', t.dir, '-StageKeepNewest', '2', '-MinFreeBytes', '1', '-Apply']);
    expectFail(res, 'rotate-stage apply maintenance.lock non-CLEAR', /MAINTENANCE_LOCK_REFUSED/);
    ok(existsAbs(path.join(stageRoot, 'stage-20260101-120000')), 'maintenance.lock refused stage apply deleted nothing (P2-16)');
    fs.unlinkSync(mlPath);
  }
  {
    const t = makeTarget(path.join(ROOT, 'stagetie-target'));
    const stageRoot = path.join(t.dir, 'plugin-backups');
    fs.mkdirSync(stageRoot, { recursive: true });
    for (const suf of ['2', '10', '3']) {
      const dir = path.join(stageRoot, 'stage-20260101-120000-' + suf);
      fs.mkdirSync(dir, { recursive: true });
      fs.writeFileSync(path.join(dir, 'payload.txt'), 'p\n', 'utf8');
      fs.writeFileSync(path.join(dir, 'manifest.json'), JSON.stringify({ createdAtUtc: '2026-01-05T00:00:00Z', files: [] }) + '\n', 'utf8');
    }
    const res = runMaint(['-Action', 'rotate-stage', '-Target', t.dir, '-StageKeepNewest', '1']);
    const j = expectOk(res, 'stage -N tie audit keep1');
    const byName = Object.fromEntries(j.entries.map((e) => [e.name, e]));
    ok(byName['stage-20260101-120000-10'].reasons.includes('CURRENT'), '-10 suffix wins numeric tie-break over -2 (R2 P2-04)');
    setEq(j.deletableStageNames, ['stage-20260101-120000-2'], 'createdAtUtc tie broken numerically (P2-04)');
  }
  {
    // Fallback rank sources (P2-18): name timestamp, then mtime last resort.
    const t = makeTarget(path.join(ROOT, 'stagefb-target'));
    const stageRoot = path.join(t.dir, 'plugin-backups');
    fs.mkdirSync(stageRoot, { recursive: true });
    function mkFb(name, mtime) {
      const dir = path.join(stageRoot, name);
      fs.mkdirSync(dir, { recursive: true });
      fs.writeFileSync(path.join(dir, 'payload.txt'), 'p\n', 'utf8');
      fs.writeFileSync(path.join(dir, 'manifest.json'), JSON.stringify({ files: [] }) + '\n', 'utf8');
      fs.utimesSync(dir, mtime, mtime);
    }
    mkFb('stage-20260102-120000', new Date('2026-01-01T12:00:00Z'));
    mkFb('stage-20260101-120000', new Date('2026-01-03T12:00:00Z'));
    let res = runMaint(['-Action', 'rotate-stage', '-Target', t.dir, '-StageKeepNewest', '1']);
    let j = expectOk(res, 'stage name-timestamp fallback audit');
    let byName = Object.fromEntries(j.entries.map((e) => [e.name, e]));
    ok(byName['stage-20260102-120000'].reasons.includes('CURRENT') && byName['stage-20260102-120000'].orderKeySource === 'name-timestamp', 'name-timestamp fallback beats reversed mtime (P2-18)');
    const t2 = makeTarget(path.join(ROOT, 'stagefb2-target'));
    const stageRoot2 = path.join(t2.dir, 'plugin-backups');
    fs.mkdirSync(stageRoot2, { recursive: true });
    function mkFb2(name, mtime) {
      const dir = path.join(stageRoot2, name);
      fs.mkdirSync(dir, { recursive: true });
      fs.writeFileSync(path.join(dir, 'payload.txt'), 'p\n', 'utf8');
      fs.writeFileSync(path.join(dir, 'manifest.json'), JSON.stringify({ files: [] }) + '\n', 'utf8');
      fs.utimesSync(dir, mtime, mtime);
    }
    mkFb2('stage-custom-a', new Date('2026-01-01T12:00:00Z'));
    mkFb2('stage-custom-b', new Date('2026-01-03T12:00:00Z'));
    res = runMaint(['-Action', 'rotate-stage', '-Target', t2.dir, '-StageKeepNewest', '1']);
    j = expectOk(res, 'stage mtime fallback audit');
    byName = Object.fromEntries(j.entries.map((e) => [e.name, e]));
    ok(byName['stage-custom-b'].reasons.includes('CURRENT') && byName['stage-custom-b'].orderKeySource === 'mtime', 'mtime last-resort fallback orders custom names (P2-18)');
  }

  // ---------- Temp\fugu-build sweep ----------
  {
    const buildRoot = path.join(ROOT, 'cleanroot', 'fugu-build');
    fs.mkdirSync(buildRoot, { recursive: true });
    const wtAlpha = path.join(ROOT, 'worktrees', 'wt-alpha');
    const wtBeta = path.join(ROOT, 'worktrees', 'wt-beta');
    fs.mkdirSync(wtAlpha, { recursive: true });
    fs.mkdirSync(wtBeta, { recursive: true });
    const alphaBuild = buildDirNameFor(wtAlpha);
    const betaBuild = buildDirNameFor(wtBeta);
    const now = Date.now();
    const H = 3600 * 1000;
    function mkBuildDir(name, ageHours, withFile = true) {
      const dir = path.join(buildRoot, name);
      fs.mkdirSync(dir, { recursive: true });
      if (withFile) fs.writeFileSync(path.join(dir, 'artifact.txt'), 'data-' + name + '\n', 'utf8');
      const mt = new Date(now - ageHours * H);
      fs.utimesSync(dir, mt, mt);
      return dir;
    }
    mkBuildDir(alphaBuild, 72);
    mkBuildDir(betaBuild, 72);
    mkBuildDir('oldone-abcdef12', 48);
    mkBuildDir('oldtwo-12345678', 25);
    mkBuildDir('cimsafe-dddd4444', 48);
    mkBuildDir('freshrone-87654321', 1);
    mkBuildDir('rollout-2026010', 72);
    mkBuildDir('procref-cccc3333', 72);
    const lockedDir = mkBuildDir('lockedold-aaaabbbb', 72);
    mkBuildDir('insideold-1234abcd', 72);
    const outsideBuild = path.join(ROOT, 'outside-build-target');
    fs.mkdirSync(outsideBuild, { recursive: true });
    fs.writeFileSync(path.join(outsideBuild, 'keep.txt'), 'outside-build-keep\n', 'utf8');
    fs.symlinkSync(outsideBuild, path.join(buildRoot, 'reparseold-99999999'), 'junction');
    fs.symlinkSync(outsideBuild, path.join(buildRoot, 'insideold-1234abcd', 'inner-link'), 'junction');
    // Re-set mtimes after junction creation (junction creation updates parent dir time only for insideold).
    for (const [nm, age] of [['insideold-1234abcd', 72], ['reparseold-99999999', 72]]) {
      try { const mt = new Date(now - age * H); fs.utimesSync(path.join(buildRoot, nm), mt, mt); } catch (_) {}
    }
    const porcelainPath = path.join(ROOT, 'porcelain.txt');
    fs.writeFileSync(porcelainPath, `worktree ${wtAlpha}\nbranch refs/heads/main\n\nworktree ${wtBeta}\nbranch refs/heads/feature-x\n\n`, 'utf8');
    const procFixturePath = path.join(ROOT, 'proc-fixture.json');
    const procRefAbs = path.join(buildRoot, 'procref-cccc3333');
    fs.writeFileSync(procFixturePath, JSON.stringify([
      { Name: 'java.exe', CommandLine: `java -jar ${procRefAbs}\\app.jar ${CIM_CANARY}`, ProcessId: 424242 },
      { Name: 'powershell.exe', CommandLine: 'powershell -File other-script.ps1', ProcessId: 111 },
      { Name: 'node.exe', CommandLine: `node ${procRefAbs}\\tool.mjs`, ProcessId: 222 },
    ]) + '\n', 'utf8');
    const lockedFile = path.join(lockedDir, 'artifact.txt');
    const lockedHandle = fs.openSync(lockedFile, 'r+');
    const nowIso = new Date().toISOString();
    const cleanArgs = ['-Action', 'clean-temp', '-TestFixtureOnly', '-BuildRoot', buildRoot, '-WorktreeListPath', porcelainPath, '-ProcessCommandLinesPath', procFixturePath, '-NowUtc', nowIso, '-TempMinAgeHours', '24'];
    try {
      let res = runMaint(cleanArgs);
      let j = expectOk(res, 'clean-temp audit synthetic CIM');
      eq(j.policy.tempMinAgeHours, 24, 'clean-temp policy echoed 24h');
      eq(j.enumerateOnly, true, 'clean-temp audit enumerateOnly');
      eq(j.cimOk, true, 'clean-temp synthetic CIM ok');
      ok(j.excludedBuildDirNames.includes(alphaBuild) && j.excludedBuildDirNames.includes(betaBuild), 'active worktree build dirs reverse-computed and excluded');
      const byName = Object.fromEntries(j.entries.map((e) => [e.name, e]));
      ok(byName[alphaBuild].reasons.includes('ACTIVE_WORKTREE_PROTECTED'), 'active alpha build protected');
      ok(byName['freshrone-87654321'].reasons.includes('TOO_NEW'), 'fresh (<24h) protected');
      ok(byName['rollout-2026010'].reasons.includes('NAME_FORMAT_PROTECTED'), 'rollout/format-out protected');
      ok(byName['reparseold-99999999'].reasons.includes('REPARSE_POINT_PROTECTED'), 'reparse build dir protected');
      ok(byName['procref-cccc3333'].reasons.includes('PROCESS_REFERENCE_PROTECTED'), 'java-referenced build dir protected (node reference ignored)');
      ok(byName['lockedold-aaaabbbb'].reasons.includes('LOCKED_PROTECTED'), 'locked build dir protected');
      ok(byName['insideold-1234abcd'].reasons.some((r) => r.includes('REPARSE')), 'build dir containing inner reparse protected');
      ok(byName['oldone-abcdef12'].deletable === true, 'old safe dir deletable in audit');
      for (const nm of [alphaBuild, 'oldone-abcdef12', 'procref-cccc3333']) ok(existsAbs(path.join(buildRoot, nm)), 'clean audit deleted nothing: ' + nm);

      // CIM failure: enumerate only even with -Apply
      res = runMaint([...cleanArgs, '-Apply', '-ForceCimFailure']);
      j = expectOk(res, 'clean-temp CIM failure apply');
      eq(j.enumerateOnly, true, 'CIM failure forces enumerateOnly');
      eq(j.cimOk, false, 'CIM failure reported');
      ok(j.enumerateReasons.includes('CIM_FAILED_ENUMERATE_ONLY'), 'CIM failure reason explicit');
      eq(j.deletedNames.length, 0, 'CIM failure deleted zero');
      ok(existsAbs(path.join(buildRoot, 'oldone-abcdef12')), 'CIM failure: otherwise-deletable dir remains');
      ok(j.entries.find((e) => e.name === 'oldone-abcdef12').deletable === false, 'CIM failure entries deletable=false (F-02)');

      // Worktree list failure: enumerate only
      res = runMaint(['-Action', 'clean-temp', '-TestFixtureOnly', '-BuildRoot', buildRoot, '-WorktreeListPath', path.join(ROOT, 'missing-porcelain.txt'), '-ProcessCommandLinesPath', procFixturePath, '-NowUtc', nowIso, '-Apply']);
      j = expectOk(res, 'clean-temp worktree-list failure apply');
      eq(j.worktreeListOk, false, 'worktree list failure reported');
      eq(j.deletedNames.length, 0, 'worktree list failure deleted zero');

      // R1 F-06: same fixture args without the explicit switch are refused.
      {
        const gres = runMaint(cleanArgs.filter((a) => a !== '-TestFixtureOnly'));
        expectFail(gres, 'clean fixture args without TestFixtureOnly', /TEST_FIXTURE_ONLY_REQUIRED/);
        ok(true, 'clean fixture injection without switch refused (F-06)');
      }
      // R1 F-02: empty porcelain (0 worktrees) is a list failure -> enumerate only.
      {
        const emptyPorcelain = path.join(ROOT, 'porcelain-empty.txt');
        fs.writeFileSync(emptyPorcelain, '', 'utf8');
        const eres = runMaint(['-Action', 'clean-temp', '-TestFixtureOnly', '-BuildRoot', buildRoot, '-WorktreeListPath', emptyPorcelain, '-ProcessCommandLinesPath', procFixturePath, '-NowUtc', nowIso, '-TempMinAgeHours', '24', '-Apply']);
        const ej = expectOk(eres, 'clean empty porcelain apply');
        eq(ej.worktreeListOk, false, 'empty porcelain is WORKTREE_LIST_FAILED (F-02)');
        eq(ej.enumerateOnly, true, 'empty porcelain enumerateOnly');
        eq(ej.deletedNames.length, 0, 'empty porcelain deleted zero (F-02)');
        ok(ej.entries.find((e) => e.name === 'oldone-abcdef12').deletable === false, 'empty porcelain entries deletable=false (F-02)');
      }
      // R1 F-02: related process with empty CommandLine = CIM unproven.
      {
        const procEmptyPath = path.join(ROOT, 'proc-empty.json');
        fs.writeFileSync(procEmptyPath, JSON.stringify([
          { Name: 'java.exe', CommandLine: '', ProcessId: 777 },
          { Name: 'pwsh.exe', CommandLine: 'pwsh -File other.ps1', ProcessId: 778 },
        ]) + '\n', 'utf8');
        const eres = runMaint(['-Action', 'clean-temp', '-TestFixtureOnly', '-BuildRoot', buildRoot, '-WorktreeListPath', porcelainPath, '-ProcessCommandLinesPath', procEmptyPath, '-NowUtc', nowIso, '-TempMinAgeHours', '24', '-Apply']);
        const ej = expectOk(eres, 'clean empty commandline apply');
        eq(ej.enumerateOnly, true, 'empty related CommandLine enumerateOnly (F-02)');
        ok(ej.enumerateReasons.includes('CIM_EMPTY_COMMANDLINE_ENUMERATE_ONLY'), 'empty CommandLine reason explicit (F-02)');
        ok(ej.cimEmptyRelatedCount >= 1, 'empty related count reported (F-02)');
        eq(ej.deletedNames.length, 0, 'empty CommandLine deleted zero (F-02)');
        ok(ej.entries.find((e) => e.name === 'oldone-abcdef12').deletable === false, 'empty CommandLine entries deletable=false (F-02)');
      }
      // SubQ P2-12: FUGU_BUILD_ROOT env root excludes matching candidate;
      // uninterpretable (relative) env forces enumerate-only.
      {
        const eres = runMaintWithEnv(cleanArgs, { FUGU_BUILD_ROOT: path.join(buildRoot, 'oldone-abcdef12') });
        const ej = expectOk(eres, 'clean env build root audit');
        ok(ej.entries.find((e) => e.name === 'oldone-abcdef12').reasons.includes('ENV_BUILD_ROOT_PROTECTED'), 'FUGU_BUILD_ROOT env excludes candidate (P2-12)');
        eq(ej.fuguBuildRootEnvApplied, true, 'FUGU_BUILD_ROOT env applied flag (P2-12)');
        // R2 P2-03: env root inside scan root/a candidate overlaps globally.
        eq(ej.fuguBuildRootEnvOverlap, true, 'env root inside scan root is global overlap (P2-03)');
        ok(ej.enumerateReasons.includes('FUGU_BUILD_ROOT_OVERLAP_ENUMERATE_ONLY'), 'env overlap enumerateOnly reason (P2-03)');
        ok(ej.entries.find((e) => e.name === 'cimsafe-dddd4444').deletable === false, 'env overlap makes all entries deletable=false (P2-03)');
        // Disjoint env root: safe-side exclusion only, no global block.
        const dres = runMaintWithEnv(cleanArgs, { FUGU_BUILD_ROOT: path.join(ROOT, 'env-elsewhere-root') });
        const dj = expectOk(dres, 'clean env disjoint audit');
        eq(dj.fuguBuildRootEnvOverlap, false, 'disjoint env root is not overlap (P2-03)');
        ok(!dj.enumerateReasons.includes('FUGU_BUILD_ROOT_OVERLAP_ENUMERATE_ONLY'), 'disjoint env root does not force enumerateOnly (P2-03)');
        ok(dj.entries.find((e) => e.name === 'cimsafe-dddd4444').deletable === true, 'disjoint env root keeps audit deletable candidates (P2-03)');
        // R2 SubQ P2-15: legacy shared-root mode forces enumerate-only.
        const lres = runMaintWithEnv([...cleanArgs, '-Apply'], { FUGU_BUILD_LEGACY: '1' });
        const lj = expectOk(lres, 'clean legacy env apply');
        eq(lj.fuguBuildLegacyMode, true, 'FUGU_BUILD_LEGACY=1 detected (P2-15)');
        ok(lj.enumerateReasons.includes('FUGU_BUILD_LEGACY_ENUMERATE_ONLY'), 'legacy env enumerateOnly reason (P2-15)');
        eq(lj.deletedNames.length, 0, 'legacy env deleted zero (P2-15)');
        ok(lj.entries.find((e) => e.name === 'oldone-abcdef12').deletable === false, 'legacy env entries deletable=false (P2-15)');
        const ures = runMaintWithEnv([...cleanArgs, '-Apply'], { FUGU_BUILD_ROOT: 'relative/uninterpretable' });
        const uj = expectOk(ures, 'clean env uninterpretable apply');
        eq(uj.enumerateOnly, true, 'uninterpretable FUGU_BUILD_ROOT enumerateOnly (P2-12)');
        eq(uj.deletedNames.length, 0, 'uninterpretable FUGU_BUILD_ROOT deleted zero (P2-12)');
      }

      // Real apply with synthetic CIM success
      res = runMaint([...cleanArgs, '-Apply']);
      j = expectOk(res, 'clean-temp apply synthetic CIM');
      setEq(j.deletedNames, ['cimsafe-dddd4444', 'oldone-abcdef12', 'oldtwo-12345678'], 'clean apply deleted only safe old dirs');
      for (const nm of ['cimsafe-dddd4444', 'oldone-abcdef12', 'oldtwo-12345678']) ok(!existsAbs(path.join(buildRoot, nm)), 'clean deleted: ' + nm);
      for (const nm of [alphaBuild, betaBuild, 'freshrone-87654321', 'rollout-2026010', 'reparseold-99999999', 'procref-cccc3333', 'lockedold-aaaabbbb', 'insideold-1234abcd']) {
        ok(existsAbs(path.join(buildRoot, nm)), 'clean protected remains: ' + nm);
      }
      ok(existsAbs(path.join(outsideBuild, 'keep.txt')), 'reparse target outside build root untouched');
    } finally {
      try { fs.closeSync(lockedHandle); } catch (_) {}
    }
  }

  console.log(`B-221f maintenance: ALL PASS (${checkCount} checks, root=${ROOT})`);
  fs.rmSync(ROOT, { recursive: true, force: true });
}

main().catch((e) => {
  console.error('B-221f maintenance: FAIL');
  console.error(e && e.stack ? e.stack : String(e));
  console.error('fixture root kept for diagnosis: ' + ROOT);
  process.exit(1);
});
