import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { spawn, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { fileURLToPath } from 'node:url';
import { canonicalYaml } from './lib/sqlite-ops.mjs';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const SET_DESIRED_PS1 = path.join(__dirname, 'controller-set-desired.ps1');
const STAGE_PS1 = path.join(__dirname, 'stage-prod-26.2.ps1');
const ROLLBACK_PS1 = path.join(__dirname, 'rollback-26.2.ps1');
const INFRA_PS1 = path.join(__dirname, 'lib', 'infra-common.ps1');

const TEMP_PARENT = 'C:\\Users\\12100f\\AppData\\Local\\Temp\\opencode';

const DEP_A = 'a'.repeat(64);
const DEP_B = 'b'.repeat(64);
const DEP_C = 'c'.repeat(64);
const GEN_E = 'e'.repeat(64);

function runPsFile(scriptPath, args = []) {
  const res = spawnSync(
    'powershell.exe',
    ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', scriptPath, ...args],
    { encoding: 'utf8' }
  );
  return res;
}

function runPsCommand(command) {
  const res = spawnSync(
    'powershell.exe',
    ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', command],
    { encoding: 'utf8' }
  );
  return res;
}

function psQuote(s) {
  return "'" + String(s).replace(/'/g, "''") + "'";
}

function parseLastJsonLine(text) {
  const lines = String(text || '').trim().split(/\r?\n/).filter((l) => l.trim().length > 0);
  assert.ok(lines.length > 0, 'expected JSON output line');
  return JSON.parse(lines[lines.length - 1]);
}

function sha256File(filePath) {
  const buf = fs.readFileSync(filePath);
  return crypto.createHash('sha256').update(buf).digest('hex').toLowerCase();
}

function assertNoUtf8Bom(filePath) {
  const buf = fs.readFileSync(filePath);
  assert.ok(buf.length >= 3, `Expected ${filePath} to be at least 3 bytes`);
  assert.ok(
    !(buf[0] === 0xef && buf[1] === 0xbb && buf[2] === 0xbf),
    `Unexpected UTF-8 BOM in ${filePath}`
  );
}

function assertCrlfNoBom(filePath) {
  assertNoUtf8Bom(filePath);
  const text = fs.readFileSync(filePath, 'utf8');
  const lfOnly = text.split('\n').length - 1 - (text.match(/\r\n/g) || []).length;
  assert.equal(lfOnly, 0, `Expected CRLF-only line endings in ${filePath}`);
}

function readDesiredState(targetDir) {
  const p = path.join(targetDir, 'controller', 'desired-state.json');
  assertNoUtf8Bom(p);
  return JSON.parse(fs.readFileSync(p, 'utf8'));
}

function readJsonFile(p) {
  return JSON.parse(fs.readFileSync(p, 'utf8'));
}

function writeJsonFile(p, obj) {
  fs.mkdirSync(path.dirname(p), { recursive: true });
  fs.writeFileSync(p, JSON.stringify(obj, null, 2) + '\n', 'utf8');
}

// Canonical proof hash: 8 fields, UTF-8 LF, sorted keys, compact JSON (B-221 §3.4).
function canonicalProofSha256(proof) {
  const ordered = {
    controlEpoch: proof.controlEpoch,
    controllerId: proof.controllerId,
    deploymentId: proof.deploymentId,
    instanceId: proof.instanceId,
    issuedAtUtc: proof.issuedAtUtc,
    maxAgeSeconds: proof.maxAgeSeconds,
    prevProofSha256: proof.prevProofSha256,
    schemaVersion: proof.schemaVersion,
  };
  const parts = Object.keys(ordered).sort().map((k) => JSON.stringify(k) + ':' + JSON.stringify(ordered[k]));
  const canonical = '{' + parts.join(',') + '}';
  return crypto.createHash('sha256').update(canonical, 'utf8').digest('hex').toLowerCase();
}

function seedControlContractDb(targetDir, deploymentId, controlEpoch) {
  const dbDir = path.join(targetDir, 'plugins', 'FuguCore');
  fs.mkdirSync(dbDir, { recursive: true });
  const dbPath = path.join(dbDir, 'fugu-core.db');
  const db = new DatabaseSync(dbPath);
  try {
    db.exec(`
      CREATE TABLE IF NOT EXISTS control_contract (
        id INTEGER NOT NULL PRIMARY KEY CHECK (id = 1),
        deployment_id TEXT NOT NULL,
        control_epoch INTEGER NOT NULL CHECK (control_epoch >= 1),
        core_local_state TEXT NOT NULL,
        updated_at_utc TEXT NOT NULL
      );
      CREATE TABLE IF NOT EXISTS player_marker (
        player_id TEXT PRIMARY KEY,
        balance_cents INTEGER NOT NULL
      );
    `);
    db.prepare(`
      INSERT INTO control_contract (id, deployment_id, control_epoch, core_local_state, updated_at_utc)
      VALUES (1, ?, ?, 'ACTIVE', '2026-12-05T00:00:00Z')
      ON CONFLICT(id) DO UPDATE SET
        deployment_id = excluded.deployment_id,
        control_epoch = excluded.control_epoch,
        updated_at_utc = excluded.updated_at_utc
    `).run(deploymentId, controlEpoch);
    db.prepare(`
      INSERT INTO player_marker (player_id, balance_cents)
      VALUES ('player-1', 12345)
      ON CONFLICT(player_id) DO UPDATE SET balance_cents = excluded.balance_cents
    `).run();
  } finally {
    db.close();
  }
  return dbPath;
}

function writeFileWithHash(baseDir, relPath, content) {
  const full = path.join(baseDir, relPath);
  fs.mkdirSync(path.dirname(full), { recursive: true });
  const buf = Buffer.isBuffer(content) ? content : Buffer.from(content, 'utf8');
  fs.writeFileSync(full, buf);
  return {
    relPath: relPath.replace(/\\/g, '/'),
    size: buf.length,
    sha256: crypto.createHash('sha256').update(buf).digest('hex').toLowerCase()
  };
}

function getInstanceId(targetDir) {
  const cmd = `. ${psQuote(INFRA_PS1)}; (Resolve-FuguTargetIdentity -Target ${psQuote(targetDir)} | ConvertTo-Json -Compress)`;
  const res = runPsCommand(cmd);
  assert.equal(res.status, 0, `Resolve-FuguTargetIdentity failed: ${res.stderr}\n${res.stdout}`);
  return parseLastJsonLine(res.stdout).instanceId;
}

// Bootstrap + external HWM via Initialize-FuguInfraState (legacy adopt when a DB
// is seeded first, fresh init otherwise). Returns { instanceId, committedEpoch }.
function setupManagedTarget(targetDir, backupRoot, deploymentId, dbEpoch) {
  fs.mkdirSync(backupRoot, { recursive: true });
  if (dbEpoch !== null && dbEpoch !== undefined) {
    seedControlContractDb(targetDir, deploymentId, dbEpoch);
  }
  const cmd = `. ${psQuote(INFRA_PS1)}; $init = Initialize-FuguInfraState -Target ${psQuote(targetDir)} -BackupRoot ${psQuote(backupRoot)} -RunId 'setup-init-1' -InitializeInfraState; [pscustomobject][ordered]@{ instanceId = [string]$init.instanceId; committedEpoch = [long]$init.committedEpoch } | ConvertTo-Json -Compress`;
  const res = runPsCommand(cmd);
  assert.equal(res.status, 0, `setupManagedTarget failed: ${res.stderr}\n${res.stdout}`);
  return parseLastJsonLine(res.stdout);
}

// Classic pre-stage plugin-backups/stage-* fixture (rollback input shape).
function makeStageBackup(targetDir, backupName, opts) {
  const backupDir = path.join(targetDir, 'plugin-backups', backupName);
  const files = [];
  if (opts.jarBytes !== undefined) {
    files.push(writeFileWithHash(backupDir, 'plugins/FuguCore.jar', opts.jarBytes));
  }
  if (opts.tradersText !== undefined) {
    files.push(writeFileWithHash(backupDir, 'plugins/FuguVillagerBridge/traders.yml', opts.tradersText));
  }
  if (opts.desired !== undefined && opts.desired !== null) {
    const desiredText = JSON.stringify(opts.desired, null, 2) + '\n';
    files.push(writeFileWithHash(backupDir, 'controller/desired-state.json', desiredText));
  }
  fs.writeFileSync(
    path.join(backupDir, 'manifest.json'),
    JSON.stringify({
      createdAtUtc: '2026-12-05T03:00:00Z',
      target: targetDir,
      deploymentId: opts.desired ? opts.desired.deploymentId : DEP_A,
      controlEpoch: opts.desired ? opts.desired.controlEpoch : 2,
      files
    }, null, 2) + '\n',
    'utf8'
  );
  return backupDir;
}

function infraPaths(targetDir, backupRoot, instanceId) {
  return {
    hwm: path.join(backupRoot, 'state', instanceId + '-epoch-hwm.json'),
    proofHistory: (epoch) => path.join(backupRoot, 'state', instanceId, 'proof-history', epoch + '.json'),
    bootstrap: path.join(targetDir, '.fugu-infra', 'instance-bootstrap.json'),
    maintenanceLock: path.join(targetDir, '.fugu-infra', 'maintenance.lock.json'),
    generationState: path.join(targetDir, '.fugu-infra', 'generation-state.json'),
    changeSet: path.join(targetDir, '.fugu-infra', 'change-set.json'),
  };
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function runTests() {
  fs.mkdirSync(TEMP_PARENT, { recursive: true });
  const root = fs.mkdtempSync(path.join(TEMP_PARENT, 'fugu-wave4-test-'));
  let passed = 0;

  async function test(name, fn) {
    await fn();
    passed += 1;
    console.log(`PASS [${passed}]: ${name}`);
  }

  try {
    const tDesired = path.join(root, 'target-desired');
    fs.mkdirSync(tDesired, { recursive: true });

    await test('1. controller-set-desired initial -> controlEpoch=1 and no UTF-8 BOM', () => {
      const res = runPsFile(SET_DESIRED_PS1, [
        '-Target', tDesired,
        '-DeploymentId', DEP_A,
        '-DesiredState', 'ACTIVE',
        '-AllowUnbootstrappedSynthetic'
      ]);
      assert.equal(res.status, 0, `stderr=${res.stderr}\nstdout=${res.stdout}`);
      const ds = readDesiredState(tDesired);
      assert.equal(ds.deploymentId, DEP_A);
      assert.equal(ds.controlEpoch, 1);
      assert.equal(ds.desiredState, 'ACTIVE');
    });

    await test('2. controller-set-desired same deploymentId -> controlEpoch stays 1', () => {
      const res = runPsFile(SET_DESIRED_PS1, [
        '-Target', tDesired,
        '-DeploymentId', DEP_A,
        '-DesiredState', 'ACTIVE',
        '-AllowUnbootstrappedSynthetic'
      ]);
      assert.equal(res.status, 0, `stderr=${res.stderr}\nstdout=${res.stdout}`);
      const ds = readDesiredState(tDesired);
      assert.equal(ds.deploymentId, DEP_A);
      assert.equal(ds.controlEpoch, 1);
    });

    await test('3. controller-set-desired changed deploymentId -> auto-increment to 2', () => {
      const res = runPsFile(SET_DESIRED_PS1, [
        '-Target', tDesired,
        '-DeploymentId', DEP_B,
        '-DesiredState', 'ACTIVE',
        '-AllowUnbootstrappedSynthetic'
      ]);
      assert.equal(res.status, 0, `stderr=${res.stderr}\nstdout=${res.stdout}`);
      const ds = readDesiredState(tDesired);
      assert.equal(ds.deploymentId, DEP_B);
      assert.equal(ds.controlEpoch, 2);
    });

    const dbPath = seedControlContractDb(tDesired, DEP_A, 6);
    const dbHashBefore = sha256File(dbPath);

    await test('4. controller-set-desired stale JSON=2 vs DB=6 (OP-01) -> advances to 7', () => {
      const res = runPsFile(SET_DESIRED_PS1, [
        '-Target', tDesired,
        '-DeploymentId', DEP_B,
        '-DesiredState', 'ACTIVE',
        '-AllowUnbootstrappedSynthetic'
      ]);
      assert.equal(res.status, 0, `stderr=${res.stderr}\nstdout=${res.stdout}`);
      const ds = readDesiredState(tDesired);
      assert.equal(ds.deploymentId, DEP_B);
      assert.equal(ds.controlEpoch, 7);
      assert.equal(sha256File(dbPath), dbHashBefore, 'fugu-core.db must remain read-only');
    });

    await test('5. controller-set-desired explicit downgrade (-ControlEpoch 5 < DB 6) -> rejected & JSON intact', () => {
      const desiredPath = path.join(tDesired, 'controller', 'desired-state.json');
      const beforeRaw = fs.readFileSync(desiredPath);
      const res = runPsFile(SET_DESIRED_PS1, [
        '-Target', tDesired,
        '-DeploymentId', DEP_B,
        '-ControlEpoch', '5',
        '-DesiredState', 'ACTIVE',
        '-AllowUnbootstrappedSynthetic'
      ]);
      assert.notEqual(res.status, 0, 'Expected non-zero exit on epoch downgrade');
      assert.deepEqual(fs.readFileSync(desiredPath), beforeRaw);
    });

    await test('6. controller-set-desired explicit same epoch=6 with changed deploymentId -> rejected', () => {
      const tSameEpoch = path.join(root, 'target-same-epoch');
      fs.mkdirSync(tSameEpoch, { recursive: true });
      seedControlContractDb(tSameEpoch, DEP_A, 6);
      const res = runPsFile(SET_DESIRED_PS1, [
        '-Target', tSameEpoch,
        '-DeploymentId', DEP_C,
        '-ControlEpoch', '6',
        '-DesiredState', 'ACTIVE',
        '-AllowUnbootstrappedSynthetic'
      ]);
      assert.notEqual(res.status, 0, 'Expected non-zero exit for same epoch with changed deploymentId');
      assert.equal(fs.existsSync(path.join(tSameEpoch, 'controller', 'desired-state.json')), false);
    });

    await test('7. rollback-26.2 DryRun + real restore + epoch advance + DB untouched', () => {
      const tRollback = path.join(root, 'target-rollback');
      const rbDbPath = seedControlContractDb(tRollback, DEP_B, 6);
      const rbDbHash = sha256File(rbDbPath);

      const playerDatPath = path.join(tRollback, 'world', 'playerdata', 'p1.dat');
      fs.mkdirSync(path.dirname(playerDatPath), { recursive: true });
      fs.writeFileSync(playerDatPath, Buffer.from([1, 2, 3, 4, 5]));
      const playerDatHash = sha256File(playerDatPath);

      const bagsPath = path.join(tRollback, 'plugins', 'FuguBags', 'bags.yml');
      fs.mkdirSync(path.dirname(bagsPath), { recursive: true });
      fs.writeFileSync(bagsPath, 'bags: {}\n', 'utf8');
      const bagsHash = sha256File(bagsPath);

      const backupDir = path.join(tRollback, 'plugin-backups', 'stage-20261205-120000');
      const origJarBytes = Buffer.from('ORIGINAL-FUGU-CORE-JAR-BYTES');
      const origTradersText = 'traders:\n  fisherman: true\n';
      const origDesiredText = JSON.stringify({ deploymentId: DEP_A, controlEpoch: 2, desiredState: 'ACTIVE' }, null, 2) + '\n';

      const manifestFiles = [
        writeFileWithHash(backupDir, 'plugins/FuguCore.jar', origJarBytes),
        writeFileWithHash(backupDir, 'plugins/FuguVillagerBridge/traders.yml', origTradersText),
        writeFileWithHash(backupDir, 'controller/desired-state.json', origDesiredText)
      ];
      fs.writeFileSync(
        path.join(backupDir, 'manifest.json'),
        JSON.stringify({
          createdAtUtc: '2026-12-05T03:00:00Z',
          target: tRollback,
          deploymentId: DEP_A,
          controlEpoch: 2,
          files: manifestFiles
        }, null, 2) + '\n',
        'utf8'
      );

      const liveJarPath = path.join(tRollback, 'plugins', 'FuguCore.jar');
      const liveTradersPath = path.join(tRollback, 'plugins', 'FuguVillagerBridge', 'traders.yml');
      const liveDesiredPath = path.join(tRollback, 'controller', 'desired-state.json');
      fs.writeFileSync(liveJarPath, Buffer.from('BROKEN-STAGE-JAR'));
      fs.mkdirSync(path.dirname(liveTradersPath), { recursive: true });
      fs.writeFileSync(liveTradersPath, 'traders: broken\n', 'utf8');
      fs.mkdirSync(path.dirname(liveDesiredPath), { recursive: true });
      fs.writeFileSync(liveDesiredPath, JSON.stringify({ deploymentId: DEP_B, controlEpoch: 6, desiredState: 'ACTIVE' }) + '\n', 'utf8');

      const dryRes = runPsFile(ROLLBACK_PS1, ['-Target', tRollback, '-DryRun']);
      assert.equal(dryRes.status, 0, `dryRun stderr=${dryRes.stderr}\nstdout=${dryRes.stdout}`);
      assert.equal(fs.readFileSync(liveJarPath).toString('utf8'), 'BROKEN-STAGE-JAR', 'DryRun must not touch JAR');
      assert.equal(fs.readFileSync(liveTradersPath, 'utf8'), 'traders: broken\n', 'DryRun must not touch traders.yml');
      assert.equal(readDesiredState(tRollback).controlEpoch, 6, 'DryRun must not touch desired-state.json');

      const rbBackupRoot = path.join(root, 'backup-t7');
      const rbRes = runPsFile(ROLLBACK_PS1, [
        '-Target', tRollback,
        '-BackupRoot', rbBackupRoot,
        '-InitializeInfraState',
        '-RunId', 'rollback-t7'
      ]);
      assert.equal(rbRes.status, 0, `rollback stderr=${rbRes.stderr}\nstdout=${rbRes.stdout}`);

      assert.deepEqual(fs.readFileSync(liveJarPath), origJarBytes, 'JAR must be restored');
      assert.equal(fs.readFileSync(liveTradersPath, 'utf8'), origTradersText, 'traders.yml must be restored');
      const restoredDesired = readDesiredState(tRollback);
      assert.equal(restoredDesired.deploymentId, DEP_A);
      assert.equal(restoredDesired.controlEpoch, 7, 'desired-state epoch must advance past DB=6');
      assert.equal(restoredDesired.desiredState, 'ACTIVE');
      assert.equal(sha256File(rbDbPath), rbDbHash, 'fugu-core.db must remain byte-for-byte identical');
      assert.equal(sha256File(playerDatPath), playerDatHash, 'playerdata must remain identical');
      assert.equal(sha256File(bagsPath), bagsHash, 'bags.yml must remain identical');
    });

    await test('8. rollback-26.2 tampered backup JAR -> SHA-256 rejection & target untouched', () => {
      const tTamper = path.join(root, 'target-tamper');
      fs.mkdirSync(path.join(tTamper, 'plugins'), { recursive: true });
      const liveJar = path.join(tTamper, 'plugins', 'FuguCore.jar');
      fs.writeFileSync(liveJar, Buffer.from('CURRENT-LIVE-JAR'));

      const backupDir = path.join(tTamper, 'plugin-backups', 'stage-20261205-120001');
      const entry = writeFileWithHash(backupDir, 'plugins/FuguCore.jar', Buffer.from('GOOD-BACKUP-JAR'));
      fs.writeFileSync(
        path.join(backupDir, 'manifest.json'),
        JSON.stringify({ createdAtUtc: '2026-12-05T03:00:01Z', target: tTamper, files: [entry] }, null, 2),
        'utf8'
      );
      const bakJar = path.join(backupDir, 'plugins', 'FuguCore.jar');
      const tampered = fs.readFileSync(bakJar);
      tampered[0] = tampered[0] ^ 0xff;
      fs.writeFileSync(bakJar, tampered);

      const res = runPsFile(ROLLBACK_PS1, ['-Target', tTamper]);
      assert.notEqual(res.status, 0, 'Tampered backup must fail SHA-256 check');
      assert.equal(fs.readFileSync(liveJar).toString('utf8'), 'CURRENT-LIVE-JAR', 'Target must remain untouched');
    });

    await test('9. rollback-26.2 production-like path ("26.2 - ") without -AllowProduction -> rejected', () => {
      const prodLike = path.join(root, '26.2 - dummyprod');
      fs.mkdirSync(prodLike, { recursive: true });
      const res = runPsFile(ROLLBACK_PS1, ['-Target', prodLike]);
      assert.notEqual(res.status, 0, 'Production path without -AllowProduction must be refused');
    });

    await test('10. PowerShell AST parser check (0 syntax errors) + CRLF/no-BOM on all 3 scripts', () => {
      const scripts = [SET_DESIRED_PS1, STAGE_PS1, ROLLBACK_PS1];
      for (const s of scripts) {
        assertCrlfNoBom(s);
        const escaped = s.replace(/'/g, "''");
        const cmd = `$errs = $null; $toks = $null; [System.Management.Automation.Language.Parser]::ParseFile('${escaped}', [ref]$toks, [ref]$errs) | Out-Null; if ($errs.Count -gt 0) { $errs | ForEach-Object { Write-Error $_.Message }; exit 1 }`;
        const res = runPsCommand(cmd);
        assert.equal(res.status, 0, `Parse error in ${s}: ${res.stderr}\n${res.stdout}`);
      }
    });

    await test('11. stage-prod-26.2 Backup-TargetRuntime whitelist & rollback integration', () => {
      const tBak = path.join(root, 'target-backup-fn');
      seedControlContractDb(tBak, DEP_A, 3);
      fs.mkdirSync(path.join(tBak, 'plugins', 'FuguVillagerBridge'), { recursive: true });
      fs.mkdirSync(path.join(tBak, 'plugins', 'FuguBags'), { recursive: true });
      fs.mkdirSync(path.join(tBak, 'world', 'playerdata'), { recursive: true });
      fs.mkdirSync(path.join(tBak, 'secrets'), { recursive: true });
      fs.mkdirSync(path.join(tBak, 'ai-worker'), { recursive: true });
      fs.mkdirSync(path.join(tBak, 'controller'), { recursive: true });

      fs.writeFileSync(path.join(tBak, 'plugins', 'FuguCore.jar'), Buffer.from('JAR-CORE-V1'));
      fs.writeFileSync(path.join(tBak, 'plugins', 'FuguServerShop.jar.disabled'), Buffer.from('DISABLED-JAR'));
      fs.writeFileSync(path.join(tBak, 'plugins', 'FuguCombat-0.1.0.jar.disabled'), Buffer.from('DISABLED-COMBAT'));
      fs.writeFileSync(path.join(tBak, 'plugins', 'OtherPlugin.jar'), Buffer.from('NON-FUGU-JAR'));
      fs.writeFileSync(path.join(tBak, 'plugins', 'FuguVillagerBridge', 'traders.yml'), 'traders: v1\n', 'utf8');
      fs.writeFileSync(path.join(tBak, 'controller', 'desired-state.json'), JSON.stringify({ deploymentId: DEP_A, controlEpoch: 3, desiredState: 'ACTIVE' }) + '\n', 'utf8');
      fs.writeFileSync(path.join(tBak, 'plugins', 'FuguBags', 'bags.yml'), 'secret-bags\n', 'utf8');
      fs.writeFileSync(path.join(tBak, 'world', 'playerdata', 'p1.dat'), Buffer.from([9, 9, 9]));
      fs.writeFileSync(path.join(tBak, 'secrets', 'api.secret'), 'DO-NOT-COPY\n', 'utf8');
      fs.writeFileSync(path.join(tBak, 'ai-worker', 'proposal-secret.txt'), 'DO-NOT-COPY\n', 'utf8');

      const stageEsc = STAGE_PS1.replace(/'/g, "''");
      const tBakEsc = tBak.replace(/'/g, "''");
      const cmd = `$errs=$null;$toks=$null;$ast=[System.Management.Automation.Language.Parser]::ParseFile('${stageEsc}',[ref]$toks,[ref]$errs);$fn=$ast.Find({param($n) $n -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'Backup-TargetRuntime'},$true);if(-not $fn){throw 'Missing Backup-TargetRuntime'};. ([ScriptBlock]::Create($fn.Extent.Text));Backup-TargetRuntime '${tBakEsc}' | Out-Null`;
      const res = runPsCommand(cmd);
      assert.equal(res.status, 0, `Backup-TargetRuntime stderr=${res.stderr}\nstdout=${res.stdout}`);

      const backupsRoot = path.join(tBak, 'plugin-backups');
      const dirs = fs.readdirSync(backupsRoot).filter((d) => d.startsWith('stage-'));
      assert.equal(dirs.length, 1);
      const bakDir = path.join(backupsRoot, dirs[0]);
      const manifestPath = path.join(bakDir, 'manifest.json');
      assertNoUtf8Bom(manifestPath);
      const manifest = JSON.parse(fs.readFileSync(manifestPath, 'utf8'));
      const relPaths = manifest.files.map((f) => f.relPath).sort();
      assert.deepEqual(relPaths, [
        'controller/desired-state.json',
        'plugins/FuguCore.jar',
        'plugins/FuguVillagerBridge/traders.yml'
      ]);
      assert.equal(fs.existsSync(path.join(bakDir, 'plugins', 'FuguServerShop.jar.disabled')), false, '.jar.disabled must not be backed up via 8.3 short name');
      assert.equal(fs.existsSync(path.join(bakDir, 'plugins', 'FuguCombat-0.1.0.jar.disabled')), false, 'FuguCombat-*.jar.disabled must not be backed up');
      assert.equal(fs.existsSync(path.join(bakDir, 'plugins', 'FuguCore', 'fugu-core.db')), false);
      assert.equal(fs.existsSync(path.join(bakDir, 'plugins', 'FuguBags', 'bags.yml')), false);
      assert.equal(fs.existsSync(path.join(bakDir, 'world', 'playerdata', 'p1.dat')), false);
      assert.equal(fs.existsSync(path.join(bakDir, 'secrets', 'api.secret')), false);
      assert.equal(fs.existsSync(path.join(bakDir, 'ai-worker', 'proposal-secret.txt')), false);

      fs.writeFileSync(path.join(tBak, 'plugins', 'FuguCore.jar'), Buffer.from('JAR-CORE-BROKEN'));
      const rbRes = runPsFile(ROLLBACK_PS1, [
        '-Target', tBak,
        '-BackupRoot', path.join(root, 'backup-t11'),
        '-InitializeInfraState',
        '-RunId', 'rollback-t11'
      ]);
      assert.equal(rbRes.status, 0, `rollback after Backup-TargetRuntime failed: ${rbRes.stderr}\n${rbRes.stdout}`);
      assert.equal(fs.readFileSync(path.join(tBak, 'plugins', 'FuguCore.jar')).toString('utf8'), 'JAR-CORE-V1');
    });

    await test('12. P0-1 Set-Location split-brain: "26.2 - コピー" and "コピーのみ" with -Target "." rejected; relative controller-set-desired writes to $PWD', () => {
      const prodCopyDir = path.join(root, '26.2 - コピー');
      const copyOnlyDir = path.join(root, 'コピーのみ');
      const relTargetDir = path.join(root, 'rel-target');
      fs.mkdirSync(prodCopyDir, { recursive: true });
      fs.mkdirSync(copyOnlyDir, { recursive: true });
      fs.mkdirSync(relTargetDir, { recursive: true });

      const rbEsc = ROLLBACK_PS1.replace(/'/g, "''");
      const stageEsc = STAGE_PS1.replace(/'/g, "''");
      const sdEsc = SET_DESIRED_PS1.replace(/'/g, "''");

      for (const dir of [prodCopyDir, copyOnlyDir]) {
        const dirEsc = dir.replace(/'/g, "''");
        const cmd = `Set-Location -LiteralPath '${dirEsc}'; & '${rbEsc}' -Target '.'`;
        const res = runPsCommand(cmd);
        assert.notEqual(res.status, 0, `Expected refusal for Set-Location '${dir}' + -Target '.'`);
        assert.match(res.stderr + res.stdout, /AllowProduction/i);

        const stageCheckCmd = `$errs=$null;$toks=$null;$ast=[System.Management.Automation.Language.Parser]::ParseFile('${stageEsc}',[ref]$toks,[ref]$errs);$fn=$ast.Find({param($n) $n -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'Test-ProductionPath'},$true);. ([ScriptBlock]::Create($fn.Extent.Text));Set-Location -LiteralPath '${dirEsc}';if(-not (Test-ProductionPath '.')){throw 'Test-ProductionPath missed relative dot'}`;
        const stageRes = runPsCommand(stageCheckCmd);
        assert.equal(stageRes.status, 0, `stage Test-ProductionPath failed for ${dir}: ${stageRes.stderr}\n${stageRes.stdout}`);
      }

      const relEsc = relTargetDir.replace(/'/g, "''");
      const relCmd = `Set-Location -LiteralPath '${relEsc}'; & '${sdEsc}' -Target '.' -DeploymentId '${DEP_A}' -DesiredState ACTIVE -AllowUnbootstrappedSynthetic`;
      const relRes = runPsCommand(relCmd);
      assert.equal(relRes.status, 0, `relative controller-set-desired failed: ${relRes.stderr}\n${relRes.stdout}`);
      assert.equal(readDesiredState(relTargetDir).deploymentId, DEP_A);
      assert.equal(fs.existsSync(path.join(root, 'controller', 'desired-state.json')), false, 'must not write to process cwd');
    });

    await test('13. P1-1 & P2-2 rollback-26.2 rejects ADS (:), traversal (..), rooted, forbidden files, and empty manifest', () => {
      const tSec = path.join(root, 'target-security');
      fs.mkdirSync(path.join(tSec, 'plugins'), { recursive: true });
      const liveJar = path.join(tSec, 'plugins', 'FuguCore.jar');
      fs.writeFileSync(liveJar, Buffer.from('LIVE-SECURE'));

      const badCases = [
        { name: 'ADS colon', relPath: 'plugins/FuguCore.jar:evil.jar' },
        { name: 'traversal', relPath: '../evil.jar' },
        { name: 'rooted', relPath: 'C:/Windows/win.ini' },
        { name: 'fugu-core.db', relPath: 'plugins/FuguCore/fugu-core.db' },
        { name: 'playerdata', relPath: 'world/playerdata/p1.dat' },
        { name: 'bags.yml', relPath: 'plugins/FuguBags/bags.yml' }
      ];
      for (let i = 0; i < badCases.length; i++) {
        const bDir = path.join(tSec, 'plugin-backups', `stage-bad-${i}`);
        fs.mkdirSync(bDir, { recursive: true });
        fs.writeFileSync(
          path.join(bDir, 'manifest.json'),
          JSON.stringify({
            createdAtUtc: '2026-12-05T03:00:00Z',
            target: tSec,
            files: [{ relPath: badCases[i].relPath, size: 1, sha256: 'a'.repeat(64) }]
          }, null, 2),
          'utf8'
        );
        const res = runPsFile(ROLLBACK_PS1, ['-Target', tSec, '-BackupDir', bDir]);
        assert.notEqual(res.status, 0, `Expected rejection for ${badCases[i].name}`);
      }

      const emptyBak = path.join(tSec, 'plugin-backups', 'stage-empty');
      fs.mkdirSync(emptyBak, { recursive: true });
      fs.writeFileSync(
        path.join(emptyBak, 'manifest.json'),
        JSON.stringify({ createdAtUtc: '2026-12-05T03:00:00Z', target: tSec, files: [] }, null, 2),
        'utf8'
      );
      const emptyRes = runPsFile(ROLLBACK_PS1, ['-Target', tSec, '-BackupDir', emptyBak]);
      assert.notEqual(emptyRes.status, 0, 'Empty manifest.files must be rejected');
      assert.equal(fs.readFileSync(liveJar).toString('utf8'), 'LIVE-SECURE', 'Target must stay intact');
    });

    await test('14. P1-2 controller-set-desired normalizes uppercase hex and uses case-sensitive -ceq', () => {
      const tCase = path.join(root, 'target-case');
      fs.mkdirSync(tCase, { recursive: true });
      const upperA = DEP_A.toUpperCase();
      const r1 = runPsFile(SET_DESIRED_PS1, ['-Target', tCase, '-DeploymentId', upperA, '-DesiredState', 'ACTIVE', '-AllowUnbootstrappedSynthetic']);
      assert.equal(r1.status, 0, `r1 failed: ${r1.stderr}\n${r1.stdout}`);
      const ds1 = readDesiredState(tCase);
      assert.equal(ds1.deploymentId, DEP_A, 'output deploymentId must be canonical lowercase');
      assert.equal(ds1.controlEpoch, 1);

      const r2 = runPsFile(SET_DESIRED_PS1, ['-Target', tCase, '-DeploymentId', DEP_A, '-DesiredState', 'ACTIVE', '-AllowUnbootstrappedSynthetic']);
      assert.equal(r2.status, 0, `r2 failed: ${r2.stderr}\n${r2.stdout}`);
      assert.equal(readDesiredState(tCase).controlEpoch, 1);

      const tCaseDb = path.join(root, 'target-case-db');
      seedControlContractDb(tCaseDb, upperA, 6);
      const r3 = runPsFile(SET_DESIRED_PS1, ['-Target', tCaseDb, '-DeploymentId', upperA, '-DesiredState', 'ACTIVE', '-AllowUnbootstrappedSynthetic']);
      assert.equal(r3.status, 0, `r3 failed: ${r3.stderr}\n${r3.stdout}`);
      const ds3 = readDesiredState(tCaseDb);
      assert.equal(ds3.deploymentId, DEP_A);
      assert.equal(ds3.controlEpoch, 7, 'DB uppercase vs normalized lowercase differs under ControlPlane.equals so epoch must increment');
    });

    await test('15. P1-3 controller-set-desired empty control_contract table & corrupt desired-state.json fail-closed', () => {
      const tEmptyDb = path.join(root, 'target-empty-db');
      const dbDir = path.join(tEmptyDb, 'plugins', 'FuguCore');
      fs.mkdirSync(dbDir, { recursive: true });
      const emptyDbPath = path.join(dbDir, 'fugu-core.db');
      const db = new DatabaseSync(emptyDbPath);
      try {
        db.exec(`
          CREATE TABLE control_contract (
            id INTEGER NOT NULL PRIMARY KEY CHECK (id = 1),
            deployment_id TEXT NOT NULL,
            control_epoch INTEGER NOT NULL CHECK (control_epoch >= 1),
            core_local_state TEXT NOT NULL,
            updated_at_utc TEXT NOT NULL
          );
        `);
      } finally {
        db.close();
      }
      const resOk = runPsFile(SET_DESIRED_PS1, ['-Target', tEmptyDb, '-DeploymentId', DEP_A, '-DesiredState', 'ACTIVE', '-AllowUnbootstrappedSynthetic']);
      assert.equal(resOk.status, 0, `empty control_contract failed: ${resOk.stderr}\n${resOk.stdout}`);
      assert.equal(readDesiredState(tEmptyDb).controlEpoch, 1);

      const tCorrupt = path.join(root, 'target-corrupt-json');
      fs.mkdirSync(path.join(tCorrupt, 'controller'), { recursive: true });
      fs.writeFileSync(path.join(tCorrupt, 'controller', 'desired-state.json'), '{broken-json', 'utf8');
      const resFail = runPsFile(SET_DESIRED_PS1, ['-Target', tCorrupt, '-DeploymentId', DEP_A, '-DesiredState', 'ACTIVE', '-AllowUnbootstrappedSynthetic']);
      assert.notEqual(resFail.status, 0, 'Corrupt desired-state.json must fail closed');
    });

    await test('16. controller-set-desired -ForceEpoch abolished (param absent; invocation refused, desired intact)', () => {
      const escaped = SET_DESIRED_PS1.replace(/'/g, "''");
      const cmd = `$errs=$null;$toks=$null;$ast=[System.Management.Automation.Language.Parser]::ParseFile('${escaped}',[ref]$toks,[ref]$errs);(($ast.ParamBlock.Parameters | ForEach-Object { $_.Name.VariablePath.UserPath }) -join ',')`;
      const res = runPsCommand(cmd);
      assert.equal(res.status, 0, `AST param read failed: ${res.stderr}\n${res.stdout}`);
      const names = res.stdout.trim().split(',').map((s) => s.trim());
      assert.ok(!names.includes('ForceEpoch'), `-ForceEpoch must be abolished (params: ${names.join(',')})`);
      assert.ok(names.includes('RunId') && names.includes('BackupRoot') && names.includes('AllowUnbootstrappedSynthetic'));

      const desiredPath = path.join(tDesired, 'controller', 'desired-state.json');
      const beforeRaw = fs.readFileSync(desiredPath);
      const invoke = runPsFile(SET_DESIRED_PS1, ['-Target', tDesired, '-DeploymentId', DEP_A, '-ForceEpoch', '-AllowUnbootstrappedSynthetic']);
      assert.notEqual(invoke.status, 0, 'Passing -ForceEpoch must fail parameter binding');
      assert.deepEqual(fs.readFileSync(desiredPath), beforeRaw);
    });

    await test('17. bare synthetic without -AllowUnbootstrappedSynthetic refused (no desired-state written)', () => {
      const tBare = path.join(root, 'target-bare-noflag');
      fs.mkdirSync(tBare, { recursive: true });
      const res = runPsFile(SET_DESIRED_PS1, ['-Target', tBare, '-DeploymentId', DEP_A, '-DesiredState', 'ACTIVE']);
      assert.notEqual(res.status, 0, 'Bare synthetic auto-numbering without the explicit opt-in must be refused');
      assert.match(res.stderr + res.stdout, /LEGACY_ADOPT_REQUIRED|AllowUnbootstrappedSynthetic/);
      assert.equal(fs.existsSync(path.join(tBare, 'controller', 'desired-state.json')), false);
    });

    await test('18. MANAGED standalone lifecycle: same-dep epoch preserved, dep change reserves/commits/proof-history chain', () => {
      const tMan = path.join(root, 'target-managed');
      const brMan = path.join(root, 'backup-managed');
      const setup = setupManagedTarget(tMan, brMan, DEP_A, 1);
      const paths = infraPaths(tMan, brMan, setup.instanceId);
      assert.equal(Number(setup.committedEpoch), 1);

      const unreserved = runPsFile(SET_DESIRED_PS1, ['-Target', tMan, '-DeploymentId', DEP_B, '-ControlEpoch', '99', '-DesiredState', 'ACTIVE']);
      assert.notEqual(unreserved.status, 0, 'Standalone arbitrary -ControlEpoch must be rejected');
      assert.match(unreserved.stderr + unreserved.stdout, /UNRESERVED_EPOCH_REJECTED/);
      assert.equal(fs.existsSync(path.join(tMan, 'controller', 'desired-state.json')), false);

      const same = runPsFile(SET_DESIRED_PS1, ['-Target', tMan, '-DeploymentId', DEP_A, '-DesiredState', 'ACTIVE']);
      assert.equal(same.status, 0, `same-dep standalone failed: ${same.stderr}\n${same.stdout}`);
      let ds = readDesiredState(tMan);
      assert.equal(ds.deploymentId, DEP_A);
      assert.equal(ds.controlEpoch, 1, 'same deployment must preserve committedEpoch');
      assert.equal(ds.desiredState, 'ACTIVE');

      const toB = runPsFile(SET_DESIRED_PS1, ['-Target', tMan, '-DeploymentId', DEP_B, '-DesiredState', 'ACTIVE']);
      assert.equal(toB.status, 0, `dep-change standalone failed: ${toB.stderr}\n${toB.stdout}`);
      ds = readDesiredState(tMan);
      assert.equal(ds.deploymentId, DEP_B);
      assert.equal(ds.controlEpoch, 2);
      assert.equal(ds.desiredState, 'ACTIVE');
      const proof2 = readJsonFile(paths.proofHistory(2));
      assert.equal(proof2.prevProofSha256, '0'.repeat(64));
      assert.equal(proof2.controlEpoch, 2);
      let hwm = readJsonFile(paths.hwm);
      assert.equal(hwm.state, 'COMMITTED');
      assert.equal(hwm.committedEpoch, 2);
      assert.equal(hwm.lastProofSha256, canonicalProofSha256(proof2));
      const genB = readJsonFile(paths.generationState);
      assert.equal(genB.state, 'COMMITTED');
      assert.equal(genB.deploymentId, DEP_B);
      assert.equal(genB.controlEpoch, 2);

      const toC = runPsFile(SET_DESIRED_PS1, ['-Target', tMan, '-DeploymentId', DEP_C, '-DesiredState', 'ACTIVE']);
      assert.equal(toC.status, 0, `second dep-change failed: ${toC.stderr}\n${toC.stdout}`);
      ds = readDesiredState(tMan);
      assert.equal(ds.controlEpoch, 3);
      const proof3 = readJsonFile(paths.proofHistory(3));
      assert.equal(proof3.prevProofSha256, canonicalProofSha256(proof2), 'proof chain must link epoch 3 to epoch 2');
      hwm = readJsonFile(paths.hwm);
      assert.equal(hwm.lastProofSha256, canonicalProofSha256(proof3));

      const toMaint = runPsFile(SET_DESIRED_PS1, ['-Target', tMan, '-DeploymentId', DEP_C, '-DesiredState', 'MAINTENANCE']);
      assert.equal(toMaint.status, 0, `same-dep MAINTENANCE failed: ${toMaint.stderr}\n${toMaint.stdout}`);
      ds = readDesiredState(tMan);
      assert.equal(ds.controlEpoch, 3, 'state-only switch must not burn an epoch');
      assert.equal(ds.desiredState, 'MAINTENANCE');
    });

    await test('19. stage Step 3 via controller child: strict HWM RESERVED match commits; wrong epoch refused', () => {
      function stageModeFixture(name, controlEpochDelta) {
        const tStage = path.join(root, name);
        const brStage = path.join(root, name + '-backup');
        const setup = setupManagedTarget(tStage, brStage, DEP_A, 1);
        const paths = infraPaths(tStage, brStage, setup.instanceId);
        const run = 'stage-run-test';
        const genId = GEN_E;
        const cmd = `
. ${psQuote(INFRA_PS1)}
$ErrorActionPreference = 'Stop'
$run = ${psQuote(run)}
$op = Enter-FuguOpLock -Target ${psQuote(tStage)} -RunId $run
$hw = $null
try {
  $hw = Enter-FuguHwmLock -BackupRoot ${psQuote(brStage)} -InstanceId ${psQuote(setup.instanceId)} -RunId $run
  $res = Reserve-FuguControlEpoch -Target ${psQuote(tStage)} -BackupRoot ${psQuote(brStage)} -RunId $run
  $null = Set-FuguMaintenanceLockState -Target ${psQuote(tStage)} -State IN_PROGRESS_STAGE -RunId $run
  $desiredPath = (${psQuote(tStage)} + '\\controller\\desired-state.json')
  if (Test-Path -LiteralPath $desiredPath) {
    $null = Set-FuguMaintenanceDesiredState -Target ${psQuote(tStage)} -DesiredState MAINTENANCE
  } else {
    $null = Set-FuguMaintenanceDesiredState -Target ${psQuote(tStage)} -DesiredState MAINTENANCE -InitialDeploymentId ${q(DEP_A)} -InitialEpoch 1
  }
  $paths2 = Get-FuguInfraPaths -Target ${psQuote(tStage)} -BackupRoot ${psQuote(brStage)} -InstanceId ${psQuote(setup.instanceId)}
  $genObj = [pscustomobject][ordered]@{ schemaVersion = 1; instanceId = ${psQuote(setup.instanceId)}; state = 'IN_PROGRESS_STAGE'; runId = $run; deploymentId = ${q(DEP_B)}; generationId = ${q(genId)}; controlEpoch = [long]$res.reservedControlEpoch; updatedAtUtc = (Get-FuguUtcNowText) }
  Write-FuguJsonAtomicReplace -Path $paths2.generationState -Object $genObj
  Release-FuguHwmLock -Lock $hw
  $hw = $null
  $epochToPass = [long]$res.reservedControlEpoch + ${controlEpochDelta}
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = 'Continue'
  $childOut = & powershell -NoProfile -ExecutionPolicy Bypass -File ${psQuote(SET_DESIRED_PS1)} -Target ${psQuote(tStage)} -RunId $run -ControlEpoch $epochToPass -DeploymentId ${q(DEP_B)} -DesiredState MAINTENANCE -BackupRoot ${psQuote(brStage)} -GenerationId ${q(genId)} 2>&1 | Out-String
  $code = $LASTEXITCODE
  $ErrorActionPreference = $prevEap
  [pscustomobject][ordered]@{ exit = $code; reserved = [long]$res.reservedControlEpoch; text = $childOut } | ConvertTo-Json -Compress
} finally {
  if ($null -ne $hw) { Release-FuguHwmLock -Lock $hw }
  Release-FuguOpLock -Lock $op
}
`;
        const res = runPsCommand(cmd);
        assert.equal(res.status, 0, `stage-mode parent script failed: ${res.stderr}\n${res.stdout}`);
        return { tStage, brStage, setup, paths, result: parseLastJsonLine(res.stdout) };
      }
      function q(s) { return psQuote(s); }

      const ok = stageModeFixture('target-stage-mode', 0);
      assert.equal(ok.result.exit, 0, `Step3 child failed: ${ok.result.text}`);
      const ds = readDesiredState(ok.tStage);
      assert.equal(ds.deploymentId, DEP_B);
      assert.equal(ds.controlEpoch, Number(ok.result.reserved));
      assert.equal(ds.desiredState, 'MAINTENANCE', 'Step 3 must commit under MAINTENANCE (Step 4 opens)');
      const hwm = readJsonFile(ok.paths.hwm);
      assert.equal(hwm.state, 'COMMITTED');
      assert.equal(hwm.committedEpoch, Number(ok.result.reserved));
      const proof = readJsonFile(ok.paths.proofHistory(Number(ok.result.reserved)));
      assert.equal(hwm.lastProofSha256, canonicalProofSha256(proof));
      assert.equal(proof.prevProofSha256, '0'.repeat(64));

      const bad = stageModeFixture('target-stage-mode-bad', 5);
      assert.notEqual(bad.result.exit, 0, 'Wrong -ControlEpoch must be refused at Step 3');
      assert.match(bad.result.text, /UNRESERVED_EPOCH_REJECTED|HWM_RESERVED_MISMATCH/);
      const badHwm = readJsonFile(bad.paths.hwm);
      assert.equal(badHwm.state, 'RESERVED');
      assert.equal(badHwm.reservedRunId, 'stage-run-test');
      const badDs = readDesiredState(bad.tStage);
      assert.equal(badDs.deploymentId, DEP_A, 'refused Step 3 must not rewrite deploymentId');
    });

    await test('20. generationId includes effective-config hash (config change changes id; dep change changes id)', () => {
      const tGen = path.join(root, 'target-gen');
      const brGen = path.join(root, 'backup-gen');
      setupManagedTarget(tGen, brGen, DEP_A, 1);
      const computeGen = (dep) => {
        const cmd = `. ${psQuote(INFRA_PS1)}; $g = Get-FuguGenerationId -Target ${psQuote(tGen)} -DeploymentId ${psQuote(dep)}; [pscustomobject][ordered]@{ generationId = [string]$g.generationId; effectiveConfigSha256 = [string]$g.effectiveConfigSha256 } | ConvertTo-Json -Compress`;
        const res = runPsCommand(cmd);
        assert.equal(res.status, 0, `Get-FuguGenerationId failed: ${res.stderr}\n${res.stdout}`);
        return parseLastJsonLine(res.stdout);
      };
      const g1 = computeGen(DEP_A);
      const cfgPath = path.join(tGen, 'plugins', 'FuguCore', 'config.yml');
      fs.mkdirSync(path.dirname(cfgPath), { recursive: true });
      fs.writeFileSync(cfgPath, 'fugu-core:\n  marker: v1\n', 'utf8');
      const g2 = computeGen(DEP_A);
      assert.notEqual(g2.generationId, g1.generationId, 'effective config change must change generationId');
      assert.notEqual(g2.effectiveConfigSha256, g1.effectiveConfigSha256);
      fs.rmSync(cfgPath);
      const g3 = computeGen(DEP_A);
      assert.equal(g3.generationId, g1.generationId, 'generationId must be stable for identical inputs');
      const gB = computeGen(DEP_B);
      assert.notEqual(gB.generationId, g1.generationId, 'deploymentId change must change generationId');
    });

    await test('21. rollback removes stage-created files (prior change-set) to quarantine and commits proof-history', () => {
      const tRb = path.join(root, 'target-rb-created');
      seedControlContractDb(tRb, DEP_B, 6);
      const liveJarPath = path.join(tRb, 'plugins', 'FuguCore.jar');
      fs.mkdirSync(path.dirname(liveJarPath), { recursive: true });
      fs.writeFileSync(liveJarPath, Buffer.from('BROKEN-STAGE-JAR'));
      const extraJarPath = path.join(tRb, 'plugins', 'FuguRpg.jar');
      fs.writeFileSync(extraJarPath, Buffer.from('STAGE-CREATED-JAR'));
      fs.mkdirSync(path.join(tRb, 'controller'), { recursive: true });
      fs.writeFileSync(path.join(tRb, 'controller', 'desired-state.json'),
        JSON.stringify({ deploymentId: DEP_B, controlEpoch: 6, desiredState: 'ACTIVE' }) + '\n', 'utf8');
      const instanceId = getInstanceId(tRb);
      writeJsonFile(path.join(tRb, '.fugu-infra', 'change-set.json'), {
        schemaVersion: 1, instanceId, state: 'COMMITTED', runId: 'stage-prev-1',
        modified: ['plugins/FuguCore.jar'],
        created: [{ relPath: 'plugins/FuguRpg.jar', existedBefore: false }],
        removed: []
      });
      const backupDir = makeStageBackup(tRb, 'stage-created-1', {
        jarBytes: Buffer.from('ORIGINAL-JAR'),
        desired: { deploymentId: DEP_A, controlEpoch: 2, desiredState: 'ACTIVE' }
      });
      const brRb = path.join(root, 'backup-rb-created');
      const res = runPsFile(ROLLBACK_PS1, [
        '-Target', tRb, '-BackupDir', backupDir,
        '-BackupRoot', brRb, '-InitializeInfraState', '-RunId', 'rollback-created-1'
      ]);
      assert.equal(res.status, 0, `rollback failed: ${res.stderr}\n${res.stdout}`);
      assert.equal(fs.readFileSync(liveJarPath).toString('utf8'), 'ORIGINAL-JAR');
      assert.equal(fs.existsSync(extraJarPath), false, 'stage-created jar must leave the target tree');
      const quarantined = path.join(brRb, 'state', instanceId, 'quarantine', 'rollback-created-1', 'plugins', 'FuguRpg.jar');
      assert.equal(fs.existsSync(quarantined), true, 'removed file must be quarantined under the run');
      const ds = readDesiredState(tRb);
      assert.equal(ds.deploymentId, DEP_A);
      assert.equal(ds.controlEpoch, 7);
      assert.equal(ds.desiredState, 'ACTIVE');
      const paths = infraPaths(tRb, brRb, instanceId);
      assert.equal(fs.existsSync(paths.proofHistory(7)), true, 'proof-history/<epoch>.json must be archived');
      const maint = readJsonFile(paths.maintenanceLock);
      assert.equal(maint.state, 'CLEAR');
      const gen = readJsonFile(paths.generationState);
      assert.equal(gen.state, 'COMMITTED');
      assert.equal(gen.deploymentId, DEP_A);
    });

    await test('22. rollback interruption leaves persistent closure; other run refused; same run resumes', () => {
      const tRs = path.join(root, 'target-rb-resume');
      seedControlContractDb(tRs, DEP_B, 6);
      const liveJarPath = path.join(tRs, 'plugins', 'FuguCore.jar');
      const liveTradersPath = path.join(tRs, 'plugins', 'FuguVillagerBridge', 'traders.yml');
      fs.mkdirSync(path.dirname(liveTradersPath), { recursive: true });
      fs.writeFileSync(liveTradersPath, 'traders: broken\n', 'utf8');
      // A directory where the jar file belongs forces a Step 2 failure after Step 1.
      fs.mkdirSync(liveJarPath, { recursive: true });
      fs.mkdirSync(path.join(tRs, 'controller'), { recursive: true });
      fs.writeFileSync(path.join(tRs, 'controller', 'desired-state.json'),
        JSON.stringify({ deploymentId: DEP_B, controlEpoch: 6, desiredState: 'ACTIVE' }) + '\n', 'utf8');
      const backupDir = makeStageBackup(tRs, 'stage-resume-1', {
        jarBytes: Buffer.from('ORIGINAL-JAR'),
        tradersText: 'traders: orig\n',
        desired: { deploymentId: DEP_A, controlEpoch: 2, desiredState: 'ACTIVE' }
      });
      const brRs = path.join(root, 'backup-rb-resume');
      const runArgs = ['-Target', tRs, '-BackupDir', backupDir, '-BackupRoot', brRs, '-InitializeInfraState'];
      const first = runPsFile(ROLLBACK_PS1, [...runArgs, '-RunId', 'rollback-resume-1']);
      assert.notEqual(first.status, 0, 'Injected Step 2 failure must abort the run');
      const maintPath = path.join(tRs, '.fugu-infra', 'maintenance.lock.json');
      const maint1 = readJsonFile(maintPath);
      assert.equal(maint1.state, 'IN_PROGRESS_ROLLBACK', 'interruption must leave persistent closure');
      assert.equal(maint1.runId, 'rollback-resume-1');
      assert.equal(readDesiredState(tRs).desiredState, 'MAINTENANCE');

      const other = runPsFile(ROLLBACK_PS1, [...runArgs, '-RunId', 'rollback-other-1']);
      assert.notEqual(other.status, 0, 'A new run must not take over an unfinished frame');
      assert.match(other.stderr + other.stdout, /STEP2_NEW_RUN_REFUSED|DIRTY_ABORTED/);
      assert.equal(readJsonFile(maintPath).runId, 'rollback-resume-1');

      fs.rmSync(liveJarPath, { recursive: true, force: true });
      fs.writeFileSync(liveJarPath, Buffer.from('BROKEN-STAGE-JAR'));
      const resumed = runPsFile(ROLLBACK_PS1, [...runArgs, '-RunId', 'rollback-resume-1']);
      assert.equal(resumed.status, 0, `same-run resume failed: ${resumed.stderr}\n${resumed.stdout}`);
      assert.equal(fs.readFileSync(liveJarPath).toString('utf8'), 'ORIGINAL-JAR');
      const ds = readDesiredState(tRs);
      assert.equal(ds.deploymentId, DEP_A);
      assert.equal(ds.controlEpoch, 7);
      assert.equal(ds.desiredState, 'ACTIVE');
      assert.equal(readJsonFile(maintPath).state, 'CLEAR');
    });

    await test('23. concurrent Step 0 refused while op.lock is held (OP_LOCK_BUSY, target untouched)', () => {
      const tCc = path.join(root, 'target-concurrent');
      seedControlContractDb(tCc, DEP_B, 6);
      const liveJarPath = path.join(tCc, 'plugins', 'FuguCore.jar');
      fs.mkdirSync(path.dirname(liveJarPath), { recursive: true });
      fs.writeFileSync(liveJarPath, Buffer.from('BROKEN-STAGE-JAR'));
      fs.mkdirSync(path.join(tCc, 'controller'), { recursive: true });
      fs.writeFileSync(path.join(tCc, 'controller', 'desired-state.json'),
        JSON.stringify({ deploymentId: DEP_B, controlEpoch: 6, desiredState: 'ACTIVE' }) + '\n', 'utf8');
      const backupDir = makeStageBackup(tCc, 'stage-conc-1', {
        jarBytes: Buffer.from('ORIGINAL-JAR'),
        desired: { deploymentId: DEP_A, controlEpoch: 2, desiredState: 'ACTIVE' }
      });
      const brCc = path.join(root, 'backup-concurrent');
      const cmd = `
. ${psQuote(INFRA_PS1)}
$ErrorActionPreference = 'Stop'
$op = Enter-FuguOpLock -Target ${psQuote(tCc)} -RunId 'holder-run-1'
try {
  Remove-Item Env:FUGU_OP_LOCK_TOKEN -ErrorAction SilentlyContinue
  $prevEap = $ErrorActionPreference
  $ErrorActionPreference = 'Continue'
  $out = & powershell -NoProfile -ExecutionPolicy Bypass -File ${psQuote(ROLLBACK_PS1)} -Target ${psQuote(tCc)} -BackupDir ${psQuote(backupDir)} -BackupRoot ${psQuote(brCc)} -InitializeInfraState -RunId 'contender-1' 2>&1 | Out-String
  $code = $LASTEXITCODE
  $ErrorActionPreference = $prevEap
  [pscustomobject][ordered]@{ exit = $code; text = $out } | ConvertTo-Json -Compress
} finally {
  Release-FuguOpLock -Lock $op
}
`;
      const res = runPsCommand(cmd);
      assert.equal(res.status, 0, `concurrency harness failed: ${res.stderr}\n${res.stdout}`);
      const parsed = parseLastJsonLine(res.stdout);
      assert.notEqual(parsed.exit, 0, 'Contender must be refused while op.lock is held');
      assert.match(parsed.text, /OP_LOCK_BUSY/);
      assert.equal(fs.readFileSync(liveJarPath).toString('utf8'), 'BROKEN-STAGE-JAR');
      assert.equal(readDesiredState(tCc).controlEpoch, 6);
    });

    await test('24. dirty closure: corrupt maintenance refused; missing HWM -> HWM_RECOVERY_REQUIRED', () => {
      const tDirty = path.join(root, 'target-dirty-maint');
      const brDirty = path.join(root, 'backup-dirty-maint');
      const setupDirty = setupManagedTarget(tDirty, brDirty, DEP_A, 1);
      const pathsDirty = infraPaths(tDirty, brDirty, setupDirty.instanceId);
      fs.writeFileSync(pathsDirty.maintenanceLock, '{broken-json', 'utf8');
      const backupDirDirty = makeStageBackup(tDirty, 'stage-dirty-1', {
        jarBytes: Buffer.from('ORIGINAL-JAR'),
        desired: { deploymentId: DEP_A, controlEpoch: 1, desiredState: 'ACTIVE' }
      });
      const resDirty = runPsFile(ROLLBACK_PS1, ['-Target', tDirty, '-BackupDir', backupDirDirty, '-BackupRoot', brDirty, '-RunId', 'rollback-dirty-1']);
      assert.notEqual(resDirty.status, 0, 'Corrupt maintenance lock must fail closed');
      assert.match(resDirty.stderr + resDirty.stdout, /DIRTY_ABORTED_REFUSED/);
      const ctrlDirty = runPsFile(SET_DESIRED_PS1, ['-Target', tDirty, '-DeploymentId', DEP_A, '-DesiredState', 'ACTIVE']);
      assert.notEqual(ctrlDirty.status, 0, 'Standalone controller must refuse a corrupt maintenance lock');

      const tNoHwm = path.join(root, 'target-no-hwm');
      const brNoHwm = path.join(root, 'backup-no-hwm');
      const setupNoHwm = setupManagedTarget(tNoHwm, brNoHwm, DEP_A, 1);
      const pathsNoHwm = infraPaths(tNoHwm, brNoHwm, setupNoHwm.instanceId);
      fs.rmSync(pathsNoHwm.hwm);
      const backupDirNoHwm = makeStageBackup(tNoHwm, 'stage-nohwm-1', {
        jarBytes: Buffer.from('ORIGINAL-JAR'),
        desired: { deploymentId: DEP_A, controlEpoch: 1, desiredState: 'ACTIVE' }
      });
      const resNoHwm = runPsFile(ROLLBACK_PS1, ['-Target', tNoHwm, '-BackupDir', backupDirNoHwm, '-BackupRoot', brNoHwm, '-RunId', 'rollback-nohwm-1']);
      assert.notEqual(resNoHwm.status, 0, 'Missing HWM must refuse normal rollback');
      assert.match(resNoHwm.stderr + resNoHwm.stdout, /HWM_RECOVERY_REQUIRED/);
    });

    await test('25. generated launchers: .fugu-infra gate functional + gateway production/jukebox defaults', async () => {
      const fx = path.join(root, 'launcher-fx');
      fs.mkdirSync(fx, { recursive: true });
      const stageEsc = STAGE_PS1.replace(/'/g, "''");
      const fxEsc = fx.replace(/'/g, "''");
      const genCmd = `
$errs = $null; $toks = $null
$ast = [System.Management.Automation.Language.Parser]::ParseFile('${stageEsc}', [ref]$toks, [ref]$errs)
if ($errs.Count -gt 0) { throw 'stage parse errors' }
foreach ($n in @('Get-StageInfraGateBatLines','Get-StageInfraGatePs1Lines','Get-StageGatewayBatText')) {
  $fn = $ast.Find({param($x) $x -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $x.Name -eq $n}, $true)
  if (-not $fn) { throw ('missing function ' + $n) }
  . ([ScriptBlock]::Create($fn.Extent.Text))
}
function Write-FixtureFile([string]$Rel, [string]$Text) {
  $p = Join-Path '${fxEsc}' ($Rel.Replace('/', '\\'))
  New-Item -ItemType Directory -Force -Path (Split-Path -Parent $p) | Out-Null
  [System.IO.File]::WriteAllText($p, $Text, (New-Object System.Text.UTF8Encoding $false))
}
$gwDefault = Get-StageGatewayBatText -JavaHomePath 'C:\\JavaHome'
$gwProd = Get-StageGatewayBatText -JavaHomePath 'C:\\JavaHome' -ProductionMode
$gwJuke = Get-StageGatewayBatText -JavaHomePath 'C:\\JavaHome' -EnableJukeboxSplitListener -JukeboxPort 8786
foreach ($case in @('gw-clear','gw-prog','gw-bad','gw-flag','gw-lock')) {
  Write-FixtureFile ($case + '/media-gateway/start-gateway.bat') $gwDefault
}
Write-FixtureFile 'gw-prod-ok/media-gateway/start-gateway.bat' $gwProd
Write-FixtureFile 'gw-prod-missing/media-gateway/start-gateway.bat' ($gwProd.Replace(' --production', ''))
Write-FixtureFile 'gw-legacy/media-gateway/start-gateway.bat' ($gwProd.Replace(' --secret-file', ' --unsafe-allow-legacy-shared-jukebox-for-test-only --secret-file'))
Write-FixtureFile 'gw-juke/media-gateway/start-gateway.bat' $gwJuke
$psGate = Get-StageInfraGatePs1Lines
Write-FixtureFile 'ps-clear/start.ps1' ($psGate + [Environment]::NewLine + "Write-Host 'GATE_PASSED_PS1'" + [Environment]::NewLine)
Write-FixtureFile 'ps-prog/start.ps1' ($psGate + [Environment]::NewLine + "Write-Host 'GATE_PASSED_PS1'" + [Environment]::NewLine)
[pscustomobject][ordered]@{ ok = $true; gwDefault = $gwDefault; gwProd = $gwProd; gwJuke = $gwJuke } | ConvertTo-Json -Compress -Depth 4
`;
      const genRes = runPsCommand(genCmd);
      assert.equal(genRes.status, 0, `launcher generation failed: ${genRes.stderr}\n${genRes.stdout.slice(0, 2000)}`);
      const gen = parseLastJsonLine(genRes.stdout);

      // Static defaults: Jukebox OFF unless explicitly enabled; production flags only in ProductionMode.
      assert.ok(!gen.gwDefault.includes('--jukebox-port'), 'default gateway bat must not pass --jukebox-port');
      assert.ok(!gen.gwDefault.includes('--jukebox-root'), 'default gateway bat must not pass --jukebox-root');
      assert.ok(!gen.gwDefault.includes('set "FUGU_REQUIRE_PRODUCTION=1"'), 'default gateway bat must not require production');
      assert.ok(!gen.gwDefault.includes(' --production'), 'default gateway bat must not pass --production');
      assert.ok(gen.gwProd.includes('set "FUGU_REQUIRE_PRODUCTION=1"'), 'ProductionMode bat must set FUGU_REQUIRE_PRODUCTION=1');
      assert.ok(gen.gwProd.includes(' --production'), 'ProductionMode bat must pass --production');
      assert.ok(gen.gwJuke.includes('--jukebox-port 8786'), 'explicit split listener must pass --jukebox-port');
      assert.ok(gen.gwJuke.includes('--jukebox-root'), 'explicit split listener must pass --jukebox-root');

      function writeMaint(caseDir, content, extraFlag) {
        const infraDir = path.join(fx, caseDir, '.fugu-infra');
        fs.mkdirSync(infraDir, { recursive: true });
        fs.writeFileSync(path.join(infraDir, 'maintenance.lock.json'), content, 'utf8');
        if (extraFlag) {
          fs.writeFileSync(path.join(infraDir, 'maintenance.flag'), '', 'utf8');
        }
      }
      const clearMaint = JSON.stringify({ schemaVersion: 1, instanceId: 'x', state: 'CLEAR', runId: 'r', updatedAtUtc: '2026-12-15T00:00:00Z' }, null, 2);
      const progMaint = JSON.stringify({ schemaVersion: 1, instanceId: 'x', state: 'IN_PROGRESS_STAGE', runId: 'r', updatedAtUtc: '2026-12-15T00:00:00Z' }, null, 2);
      writeMaint('gw-clear', clearMaint);
      writeMaint('gw-prog', progMaint);
      writeMaint('gw-bad', '{broken');
      writeMaint('gw-flag', clearMaint, true);
      writeMaint('gw-lock', clearMaint);
      writeMaint('gw-prod-ok', clearMaint);
      writeMaint('gw-prod-missing', clearMaint);
      writeMaint('gw-legacy', clearMaint);
      writeMaint('ps-clear', clearMaint);
      writeMaint('ps-prog', progMaint);

      function prepBat(caseDir) {
        fs.writeFileSync(path.join(fx, caseDir, 'media-gateway', 'media-gateway.secret'), 'fixture-secret\n', 'utf8');
        const batPath = path.join(fx, caseDir, 'media-gateway', 'start-gateway.bat');
        const text = fs.readFileSync(batPath, 'utf8').replace('java -Dsun', 'echo GATE_PASSED_JAVA_REACHED & exit /b 0 & rem java -Dsun');
        fs.writeFileSync(batPath, text, 'utf8');
        return batPath;
      }
      function runBat(caseDir) {
        const batPath = prepBat(caseDir);
        return spawnSync('cmd.exe', ['/c', batPath], { cwd: path.dirname(batPath), encoding: 'utf8', timeout: 120000 });
      }

      const rClear = runBat('gw-clear');
      assert.equal(rClear.status, 0, `CLEAR gate must pass: ${rClear.stderr}\n${rClear.stdout}`);
      assert.match(rClear.stdout, /GATE_PASSED_JAVA_REACHED/);

      for (const [caseDir, label] of [['gw-prog', 'IN_PROGRESS'], ['gw-bad', 'corrupt'], ['gw-flag', 'flag present']]) {
        const r = runBat(caseDir);
        assert.notEqual(r.status, 0, `${label} must be refused by the gate`);
        assert.match(r.stdout + (r.stderr || ''), /FUGU_INFRA_CLOSED/);
        assert.ok(!(r.stdout || '').includes('GATE_PASSED_JAVA_REACHED'), `${label} must not reach java`);
      }

      // op.lock held by another process -> gate refuses.
      const lockTarget = path.join(fx, 'gw-lock');
      const holderCmd = `. ${psQuote(INFRA_PS1)}; $null = Enter-FuguOpLock -Target ${psQuote(lockTarget)} -RunId 'gate-holder-1'; Start-Sleep -Seconds 25`;
      const holder = spawn('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', holderCmd], { stdio: 'ignore' });
      try {
        const ownerPath = path.join(lockTarget, '.fugu-infra', 'op.lock.owner.json');
        let held = false;
        for (let i = 0; i < 50 && !held; i++) {
          await sleep(200);
          held = fs.existsSync(ownerPath);
        }
        assert.ok(held, 'lock holder did not take op.lock in time');
        const rLock = runBat('gw-lock');
        assert.notEqual(rLock.status, 0, 'op.lock held must be refused by the gate');
        assert.match(rLock.stdout + (rLock.stderr || ''), /FUGU_INFRA_CLOSED/);
      } finally {
        holder.kill();
      }

      // ProductionMode self-checks: missing flag and legacy flag both stop startup.
      const rProdOk = runBat('gw-prod-ok');
      assert.equal(rProdOk.status, 0, `ProductionMode CLEAR must pass: ${rProdOk.stderr}\n${rProdOk.stdout}`);
      assert.match(rProdOk.stdout, /GATE_PASSED_JAVA_REACHED/);
      const rProdMissing = runBat('gw-prod-missing');
      assert.notEqual(rProdMissing.status, 0, 'Missing --production must stop ProductionMode bat');
      assert.match(rProdMissing.stdout + (rProdMissing.stderr || ''), /PRODUCTION_MODE_REQUIRED/);
      const rLegacy = runBat('gw-legacy');
      assert.notEqual(rLegacy.status, 0, 'Legacy shared-jukebox flag must stop ProductionMode bat');
      assert.match(rLegacy.stdout + (rLegacy.stderr || ''), /LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCTION/);

      // start.ps1 gate (same lines stage embeds).
      const psClear = runPsFile(path.join(fx, 'ps-clear', 'start.ps1'), []);
      assert.equal(psClear.status, 0, `ps1 CLEAR gate must pass: ${psClear.stderr}\n${psClear.stdout}`);
      assert.match(psClear.stdout, /GATE_PASSED_PS1/);
      const psProg = runPsFile(path.join(fx, 'ps-prog', 'start.ps1'), []);
      assert.notEqual(psProg.status, 0, 'ps1 IN_PROGRESS gate must refuse');
      assert.match(psProg.stderr + psProg.stdout, /FUGU_INFRA_CLOSED/);
    });

    await test('26. pack build failure is blocking (Invoke-StagePackBuild throws on non-zero exit)', () => {
      const stageText = fs.readFileSync(STAGE_PS1, 'utf8');
      const packCalls = (stageText.match(/Invoke-StageIsolatedSimplePackBuild -ScriptName "build-/g) || []).length
        + (stageText.match(/Invoke-StagePackBuild \(Join-Path \$PSScriptRoot "build-unified-resourcepack\.ps1"\)/g) || []).length;
      assert.ok(packCalls >= 5, `expected >=5 pack build call sites (4 isolated + unified), got ${packCalls}`);
      assert.match(stageText, /throw "FuguUnifiedPack\.zip missing after build-unified-resourcepack\.ps1/);

      const packFx = path.join(root, 'pack-fx');
      fs.mkdirSync(packFx, { recursive: true });
      fs.writeFileSync(path.join(packFx, 'pass.ps1'), "Write-Host 'pack ok'\n", 'utf8');
      fs.writeFileSync(path.join(packFx, 'fail.ps1'), "Write-Host 'pack broken'\nexit 3\n", 'utf8');
      const stageEsc = STAGE_PS1.replace(/'/g, "''");
      const fxEsc = packFx.replace(/'/g, "''");
      const cmd = `
$errs = $null; $toks = $null
$ast = [System.Management.Automation.Language.Parser]::ParseFile('${stageEsc}', [ref]$toks, [ref]$errs)
$fn = $ast.Find({param($x) $x -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $x.Name -eq 'Invoke-StagePackBuild'}, $true)
if (-not $fn) { throw 'missing Invoke-StagePackBuild' }
. ([ScriptBlock]::Create($fn.Extent.Text))
Invoke-StagePackBuild (Join-Path '${fxEsc}' 'pass.ps1')
$failMsg = ''
try { Invoke-StagePackBuild (Join-Path '${fxEsc}' 'fail.ps1') } catch { $failMsg = $_.Exception.Message }
[pscustomobject][ordered]@{ ok = $true; failMsg = $failMsg } | ConvertTo-Json -Compress
`;
      const res = runPsCommand(cmd);
      assert.equal(res.status, 0, `pack helper harness failed: ${res.stderr}\n${res.stdout}`);
      const parsed = parseLastJsonLine(res.stdout);
      assert.match(parsed.failMsg, /PACK_BUILD_FAILED/);
    });

    await test('27. stage Step 0-4 static order and launcher gate wiring', () => {
      const stageText = fs.readFileSync(STAGE_PS1, 'utf8');
      const idx = (needle) => stageText.indexOf(needle);
      const iEnter = idx('Enter-FuguOpLock -Target $Target -RunId $script:StageRunId');
      const iReserve = idx('Reserve-FuguControlEpoch -Target $Target -BackupRoot $script:StageBackupCanonical -RunId $script:StageRunId');
      const iStep1 = idx('Set-FuguMaintenanceLockState -Target $Target -State IN_PROGRESS_STAGE');
      const iStep3 = idx('Invoke-StageControllerStep3 -TargetPath $Target');
      const iStep4 = idx('Complete-FuguGenerationCommit -Target $Target -BackupRoot $script:StageBackupCanonical -RunId $script:StageRunId');
      for (const [label, i] of [['Enter-FuguOpLock', iEnter], ['Reserve', iReserve], ['Step1', iStep1], ['Step3', iStep3], ['Step4', iStep4]]) {
        assert.ok(i >= 0, `stage text missing ${label}`);
      }
      assert.ok(iEnter < iReserve && iReserve < iStep1 && iStep1 < iStep3 && iStep3 < iStep4,
        'stage Step 0-4 order must be lock -> reserve -> maintenance -> controller commit -> open');
      assert.ok(stageText.includes('STEP2_NEW_RUN_REFUSED'), 'stage must refuse a new Step 0 over an unfinished frame');
      assert.ok(stageText.includes('Set-FuguMaintenanceDesiredState -Target $Target -DesiredState MAINTENANCE'),
        'Step 1 must close via Set-FuguMaintenanceDesiredState at current epoch/deployment');
      assert.ok(stageText.includes('Get-FuguGenerationId -Target $Target -DeploymentId $script:StagePlannedDeploymentId'), 'stage must compute the frozen unfiltered generationId');
      assert.ok(!stageText.includes('-ManagedRelPaths'), 'stage must not narrow generationId by change-set');
      assert.ok(stageText.includes('-GenerationId $script:StageGenerationId -RecomputeGenerationId'), 'stage Step 4 must recompute-cross-check generationId');
      assert.ok(stageText.includes('Assert-StageDeploymentIdConsistency'), 'stage must verify planned BOM deploymentId consistency');
      assert.ok(!stageText.includes('-Target $Target -DesiredState ACTIVE'), 'old pre-placement ACTIVE controller call must be gone');
      assert.match(stageText, /\[string\]\$Target = "auto"/, 'stage default target must not be slot-1');
      assert.ok(stageText.includes('TARGET_AUTO_UNRESOLVED'), 'slot-1 auto fallback must be abolished');
      // Generated launcher gates: bat gates in map/worker/start templates, ps1 gate, gateway builder.
      const gateBatCalls = (stageText.match(/Get-StageInfraGateBatLines/g) || []).length;
      assert.ok(gateBatCalls >= 4, `expected gate builder definition + >=3 call sites, got ${gateBatCalls}`);
      assert.ok(stageText.includes('$mapGateLines') && stageText.includes('$workerGateLines') && stageText.includes('$startBatGateLines'));
      assert.ok(stageText.includes('Get-StageGatewayBatText') && stageText.includes('Get-StageInfraGatePs1Lines') && stageText.includes('$startPs1GateLines'));
      const rbText = fs.readFileSync(ROLLBACK_PS1, 'utf8');
      assert.ok(rbText.includes('IN_PROGRESS_ROLLBACK') && rbText.includes('STEP2_NEW_RUN_REFUSED'));
      assert.ok(!rbText.includes('-ManagedRelPaths'), 'rollback must not narrow generationId by change-set');
      assert.ok(rbText.includes('-GenerationId $genIdFinal -RecomputeGenerationId'), 'rollback Step 4 must recompute-cross-check generationId');
      assert.ok(rbText.includes('controller-set-desired'), 'rollback Step 3 must go through controller-set-desired.ps1');
      assert.ok(!rbText.includes('-ForceEpoch'), 'rollback must not reference the abolished -ForceEpoch');
    });

    await test('28. canonicalYaml accepts BOM / colon-keys / quoted color codes, still rejects alias+duplicates', () => {
      // UTF-8 BOM-prefixed YAML must parse and the BOM must not leak into output.
      const bomOut = canonicalYaml('\uFEFFbridge:\n  enabled: true\n');
      assert.match(bomOut, /bridge:/);
      assert.match(bomOut, /enabled: true/);
      assert.ok(!bomOut.includes('\uFEFF'));

      // Colon inside a plain key (advancements-shaped) keeps key and nested value.
      const colonOut = canonicalYaml('advancements:\n  possessions:\n    minecraft:story/mine_stone:\n      done: true\n');
      assert.match(colonOut, /minecraft:story\/mine_stone:/);
      assert.match(colonOut, /done: true/);
      const maskedOut = canonicalYaml('minecraft:story/mine_stone: secretvalue\n', ['minecraft:story/mine_stone']);
      assert.match(maskedOut, /__RESUPPLY_REQUIRED__/);
      assert.ok(!maskedOut.includes('secretvalue'));

      // Quoted color codes (Minecraft &) are literals: double-quoted value, single-quoted value, list forms.
      const ampDouble = canonicalYaml('name: "* &eCurrent World&7: ..."\n');
      assert.match(ampDouble, /&eCurrent World&7/);
      const ampSingle = canonicalYaml("hint: '&9Left click: ...'\n");
      assert.match(ampSingle, /&9Left click/);
      const ampList = canonicalYaml('lore:\n  - "* &eCurrent World&7: ..."\n  - \'&9Left click: ...\'\n');
      assert.match(ampList, /&eCurrent World&7/);
      assert.match(ampList, /&9Left click/);

      // Quoted scalar list item containing ": " stays a scalar; URL scalar is not a key.
      const quotedScalar = canonicalYaml('items:\n  - "foo: bar"\n');
      assert.match(quotedScalar, /- "foo: bar"/);
      const urlOut = canonicalYaml('links:\n  - http://example.com/path\n');
      assert.match(urlOut, /- http:\/\/example\.com\/path/);

      // Rejections preserved: unquoted alias/anchor, duplicate keys, tab indentation.
      const invalid = (e) => e && e.code === 'CANONICAL_YAML_INVALID';
      assert.throws(() => canonicalYaml('key: *alias\n'), invalid);
      assert.throws(() => canonicalYaml('key: &anchor value\n'), invalid);
      assert.throws(() => canonicalYaml('a: 1\na: 2\n'), invalid);
      assert.throws(() => canonicalYaml('a:\n\tb: 1\n'), invalid);

      // Trailing tokens after a complete quoted scalar must not slip through.
      assert.throws(() => canonicalYaml('k: "x" &anchor\n'), invalid);
      assert.throws(() => canonicalYaml("k: 'x' &a\n"), invalid);
      assert.throws(() => canonicalYaml('items:\n  - "x" *alias\n'), invalid);
      assert.throws(() => canonicalYaml('- name: "x" &a\n'), invalid);
      assert.throws(() => canonicalYaml('k: "x" |\n'), invalid);
      assert.throws(() => canonicalYaml('k: "unterminated\n'), invalid);
      assert.throws(() => canonicalYaml("k: 'unterminated\n"), invalid);

      // Quoted key whose unquoted form contains ": " collides with the plain
      // scalar canonical form and must be rejected; colon-without-space keys stay.
      assert.throws(() => canonicalYaml('"foo: bar": 1\n'), invalid);
      assert.match(canonicalYaml('foo: bar: 1\n'), /^foo: bar: 1$/m);
      assert.match(canonicalYaml('minecraft:story/mine_stone: true\n'), /minecraft:story\/mine_stone: true/);

      // Invalid escapes inside double-quoted keys are rejected (no raw fallback).
      assert.throws(() => canonicalYaml('"bad\\u12xz": 1\n'), invalid);
      assert.match(canonicalYaml('"a\\u0041key": 1\n'), /aAkey: 1/);
      assert.match(canonicalYaml('"a\\"b": 1\n'), /a"b: 1/);
    });

    await test('29. stage duplicate-jar cleanup: pattern-strict removal generalized beyond FuguCombat', () => {
      const stageText = fs.readFileSync(STAGE_PS1, 'utf8');
      assert.ok(!stageText.includes('$entry.Name -eq "FuguCombat.jar"'), 'FuguCombat-only special case must be gone');
      const callIdx = stageText.indexOf('Remove-StageDuplicatePluginJars -PluginsPath $Plugins -EntryName $entry.Name -EntryPattern $entry.Pattern');
      const copyIdx = stageText.indexOf('Copy-Item $jar.FullName (Join-Path $Plugins $entry.Name) -Force');
      assert.ok(callIdx >= 0 && copyIdx > callIdx, 'duplicate cleanup must run before staging each jar');

      const pluginsFx = path.join(root, 'plugins-dup-fx');
      fs.mkdirSync(path.join(pluginsFx, 'sub'), { recursive: true });
      const keep = ['FuguRpg.jar', 'FuguRpg.jar.disabled', 'FuguMap.jar', 'FuguCombat.jar', 'OtherPlugin.jar'];
      const drop = ['FuguRpg-0.1.0-S8.jar', 'fugurpg-old.jar', 'FuguRpg2.jar'];
      for (const n of [...keep, ...drop]) {
        fs.writeFileSync(path.join(pluginsFx, n), 'x');
      }
      fs.writeFileSync(path.join(pluginsFx, 'sub', 'FuguRpg-nested.jar'), 'x');

      const stageEsc = STAGE_PS1.replace(/'/g, "''");
      const fxEsc = pluginsFx.replace(/'/g, "''");
      const cmd = `$errs=$null;$toks=$null;$ast=[System.Management.Automation.Language.Parser]::ParseFile('${stageEsc}',[ref]$toks,[ref]$errs);$fn=$ast.Find({param($n) $n -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'Remove-StageDuplicatePluginJars'},$true);if(-not $fn){throw 'Missing Remove-StageDuplicatePluginJars'};. ([ScriptBlock]::Create($fn.Extent.Text));Remove-StageDuplicatePluginJars -PluginsPath '${fxEsc}' -EntryName 'FuguRpg.jar' -EntryPattern 'FuguRpg*.jar'; 'DONE'`;
      const res = runPsCommand(cmd);
      assert.equal(res.status, 0, `duplicate cleanup failed: ${res.stderr}\n${res.stdout}`);
      for (const n of drop) {
        assert.equal(fs.existsSync(path.join(pluginsFx, n)), false, `${n} must be removed`);
      }
      for (const n of keep) {
        assert.equal(fs.existsSync(path.join(pluginsFx, n)), true, `${n} must be kept`);
      }
      assert.equal(fs.existsSync(path.join(pluginsFx, 'sub', 'FuguRpg-nested.jar')), true, 'subdirectory jars must be kept');
    });

    await test('31. P1-1 wedge: change-set-bearing MANAGED target completes standalone deployment change', () => {
      const tWedge = path.join(root, 'target-wedge');
      const brWedge = path.join(root, 'backup-wedge');
      const setup = setupManagedTarget(tWedge, brWedge, DEP_A, 1);
      const same = runPsFile(SET_DESIRED_PS1, ['-Target', tWedge, '-DeploymentId', DEP_A, '-DesiredState', 'ACTIVE']);
      assert.equal(same.status, 0, `setup same-dep failed: ${same.stderr}\n${same.stdout}`);
      // Stage-shaped change-set (diff subset) must not wedge the unified generationId.
      writeJsonFile(path.join(tWedge, '.fugu-infra', 'change-set.json'), {
        schemaVersion: 1, instanceId: setup.instanceId, state: 'COMMITTED', runId: 'stage-prev-1',
        modified: ['plugins/FuguCore/config.yml'],
        created: [{ relPath: 'controller/desired-state.json', existedBefore: false }],
        removed: []
      });
      const paths = infraPaths(tWedge, brWedge, setup.instanceId);
      const res = runPsFile(SET_DESIRED_PS1, ['-Target', tWedge, '-DeploymentId', DEP_B, '-DesiredState', 'ACTIVE']);
      assert.equal(res.status, 0, `standalone dep change with change-set present failed (GENERATION_ID_RECOMPUTE_MISMATCH?): ${res.stderr}\n${res.stdout}`);
      const ds = readDesiredState(tWedge);
      assert.equal(ds.deploymentId, DEP_B);
      assert.equal(ds.controlEpoch, 2);
      assert.equal(ds.desiredState, 'ACTIVE');
      assert.equal(fs.existsSync(paths.proofHistory(2)), true, 'proof-history must be archived');
      const hwm = readJsonFile(paths.hwm);
      assert.equal(hwm.state, 'COMMITTED');
      assert.equal(hwm.committedEpoch, 2);
    });

    await test('32. P1-1 unfiltered generationId tracks non-change-set registry effective configs', () => {
      const tGen2 = path.join(root, 'target-gen2');
      const brGen2 = path.join(root, 'backup-gen2');
      const setup = setupManagedTarget(tGen2, brGen2, DEP_A, 1);
      writeJsonFile(path.join(tGen2, '.fugu-infra', 'change-set.json'), {
        schemaVersion: 1, instanceId: setup.instanceId, state: 'COMMITTED', runId: 'stage-prev-1',
        modified: ['plugins/FuguCore/config.yml'], created: [], removed: []
      });
      const rpgCfg = path.join(tGen2, 'plugins', 'FuguRpg', 'config.yml');
      const computeGen = () => {
        const cmd = `. ${psQuote(INFRA_PS1)}; $g = Get-FuguGenerationId -Target ${psQuote(tGen2)} -DeploymentId ${psQuote(DEP_A)}; [pscustomobject][ordered]@{ generationId = [string]$g.generationId } | ConvertTo-Json -Compress`;
        const res = runPsCommand(cmd);
        assert.equal(res.status, 0, `Get-FuguGenerationId failed: ${res.stderr}\n${res.stdout}`);
        return parseLastJsonLine(res.stdout).generationId;
      };
      const before = computeGen();
      fs.mkdirSync(path.dirname(rpgCfg), { recursive: true });
      fs.writeFileSync(rpgCfg, 'hunt:\n  marker: changed\n', 'utf8');
      const after = computeGen();
      assert.notEqual(after, before, 'plugins/FuguRpg/config.yml change must change unfiltered generationId even though it is outside the change-set');
      fs.rmSync(rpgCfg);
      assert.equal(computeGen(), before);
    });

    await test('33. stage Jukebox x MediaBridge URL cross-check (ok/skip/collide/invalid/local/default-closed)', () => {
      const fxRoot = path.join(root, 'jukebox-url-fx');
      const bridgeOk = 'public-gateway-url: "https://media.knt5.com"\ngateway-base-url: "https://media.knt5.com"\n';
      function writeCase(name, jukeboxCfg, bridgeCfg, batText) {
        const dir = path.join(fxRoot, name);
        if (jukeboxCfg !== null && jukeboxCfg !== undefined) {
          fs.mkdirSync(path.join(dir, 'plugins', 'FuguJukebox'), { recursive: true });
          fs.writeFileSync(path.join(dir, 'plugins', 'FuguJukebox', 'config.yml'), jukeboxCfg, 'utf8');
        }
        if (bridgeCfg !== null && bridgeCfg !== undefined) {
          fs.mkdirSync(path.join(dir, 'plugins', 'FuguMediaBridge'), { recursive: true });
          fs.writeFileSync(path.join(dir, 'plugins', 'FuguMediaBridge', 'config.yml'), bridgeCfg, 'utf8');
        }
        if (batText !== null && batText !== undefined) {
          fs.mkdirSync(path.join(dir, 'media-gateway'), { recursive: true });
          fs.writeFileSync(path.join(dir, 'media-gateway', 'start-gateway.bat'), batText, 'utf8');
        }
        return dir;
      }
      const jukeOk = 'media:\n  mode: gateway\n  gateway-base-url: "https://jukebox.knt5.com"\n  gateway-local-url: "http://127.0.0.1:8786"\n';
      const cases = {
        ok: writeCase('ok', jukeOk, bridgeOk),
        skip: writeCase('skip', 'media:\n  mode: standalone\n  gateway-base-url: "http://invalid"\n', bridgeOk),
        collideInherit: writeCase('collide-inherit', 'media:\n  mode: gateway\n  gateway-local-url: "http://127.0.0.1:8786"\n', bridgeOk),
        collideExplicit: writeCase('collide-explicit', 'media:\n  mode: gateway\n  gateway-base-url: "https://media.knt5.com"\n  gateway-local-url: "http://127.0.0.1:8786"\n', bridgeOk),
        invalidHttp: writeCase('invalid-http', 'media:\n  mode: gateway\n  gateway-base-url: "http://jukebox.knt5.com"\n  gateway-local-url: "http://127.0.0.1:8786"\n', bridgeOk),
        invalidEmpty: writeCase('invalid-empty', 'media:\n  mode: gateway\n  gateway-local-url: "http://127.0.0.1:8786"\n', ''),
        localMismatch: writeCase('local-mismatch', 'media:\n  mode: gateway\n  gateway-base-url: "https://jukebox.knt5.com"\n  gateway-local-url: "http://127.0.0.1:9999"\n', bridgeOk),
        localMissing: writeCase('local-missing', 'media:\n  mode: gateway\n  gateway-base-url: "https://jukebox.knt5.com"\n', bridgeOk),
        decoyOtherParent: writeCase('decoy-other-parent', 'other:\n  gateway-base-url: "http://decoy.invalid"\nmedia:\n  mode: gateway\n  gateway-base-url: "https://jukebox.knt5.com"\n  gateway-local-url: "http://127.0.0.1:8786"\n', bridgeOk),
        decoyOnly: writeCase('decoy-only', 'other:\n  gateway-base-url: "http://decoy.invalid"\n  gateway-local-url: "http://127.0.0.1:9999"\nmedia:\n  mode: gateway\n  gateway-local-url: "http://127.0.0.1:8786"\n', bridgeOk),
        defaultClean: writeCase('default-clean', null, null, '@echo off\r\njava -jar FuguMediaGateway.jar --port 8787\r\n'),
        defaultDirty: writeCase('default-dirty', null, null, '@echo off\r\njava -jar FuguMediaGateway.jar --port 8787 --jukebox-port 8786\r\n'),
      };
      const stageEsc = STAGE_PS1.replace(/'/g, "''");
      const caseLines = Object.entries(cases).map(([name, dir]) => {
        const enable = name.startsWith('default') ? '' : ' -EnableJukeboxSplitListener';
        return `Run-JukeCase '${name}' '${dir.replace(/'/g, "''")}'${enable}`;
      }).join('\n');
      const cmd = `
. ${psQuote(INFRA_PS1)}
$ErrorActionPreference = 'Stop'
$errs = $null; $toks = $null
$ast = [System.Management.Automation.Language.Parser]::ParseFile('${stageEsc}', [ref]$toks, [ref]$errs)
foreach ($n in @('Get-StageUrlHostPort','Get-StageYamlDottedSingle','Assert-StageJukeboxUrlConsistency')) {
  $fn = $ast.Find({param($x) $x -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $x.Name -eq $n}, $true)
  if (-not $fn) { throw ('missing function ' + $n) }
  . ([ScriptBlock]::Create($fn.Extent.Text))
}
function Run-JukeCase([string]$Name, [string]$Dir, [switch]$EnableJukeboxSplitListener) {
  try {
    Assert-StageJukeboxUrlConsistency -TargetPath $Dir -JukeboxPort 8786 -EnableJukeboxSplitListener:$EnableJukeboxSplitListener
    Write-Host ($Name + '=OK')
  } catch {
    $msg = [string]$_.Exception.Message
    $code = ($msg -split ':')[0]
    Write-Host ($Name + '=' + $code)
  }
}
${caseLines}
`;
      const res = runPsCommand(cmd);
      assert.equal(res.status, 0, `jukebox URL harness failed: ${res.stderr}\n${res.stdout}`);
      const resultOf = (name) => {
        const line = res.stdout.split(/\r?\n/).find((l) => l.startsWith(name + '='));
        assert.ok(line, `missing result for ${name} in:\n${res.stdout}`);
        return line.slice(name.length + 1).trim();
      };
      assert.equal(resultOf('ok'), 'OK');
      assert.equal(resultOf('skip'), 'OK');
      assert.equal(resultOf('collideInherit'), 'JUKEBOX_EXTERNAL_URL_COLLIDES_BRIDGE');
      assert.equal(resultOf('collideExplicit'), 'JUKEBOX_EXTERNAL_URL_COLLIDES_BRIDGE');
      assert.equal(resultOf('invalidHttp'), 'JUKEBOX_EXTERNAL_URL_INVALID');
      assert.equal(resultOf('invalidEmpty'), 'JUKEBOX_EXTERNAL_URL_INVALID');
      assert.equal(resultOf('localMismatch'), 'JUKEBOX_LOCAL_URL_MISMATCH');
      assert.equal(resultOf('localMissing'), 'JUKEBOX_LOCAL_URL_MISMATCH');
      assert.equal(resultOf('decoyOtherParent'), 'OK', 'same-leaf keys under a different parent must be ignored');
      assert.equal(resultOf('decoyOnly'), 'JUKEBOX_EXTERNAL_URL_COLLIDES_BRIDGE', 'decoy-only external URL must fall back to bridge inheritance (exact-path only)');
      assert.equal(resultOf('defaultClean'), 'OK');
      assert.equal(resultOf('defaultDirty'), 'UNEXPECTED_JUKEBOX_FLAGS');
    });

    await test('34. stage preserved server.properties masks Paper management credentials (live target untouched)', () => {
      const fxDir = path.join(root, 'mgmt-mask-fx');
      const preservedDir = path.join(fxDir, 'preserved');
      fs.mkdirSync(preservedDir, { recursive: true });
      const secretValue = 'MANAGEMENT-SECRET-VALUE-1234';
      const keystoreValue = 'KEYSTORE-PASSWORD-5678';
      const propsText = [
        'motd=fixture',
        'management-server-secret=' + secretValue,
        'management-server-tls-keystore-password=' + keystoreValue,
        'server-port=25565',
        ''
      ].join('\n');
      const preservedPath = path.join(preservedDir, 'server.properties');
      const livePath = path.join(fxDir, 'live-server.properties');
      fs.writeFileSync(preservedPath, propsText, 'utf8');
      fs.writeFileSync(livePath, propsText, 'utf8');
      const liveBefore = fs.readFileSync(livePath);

      const stageText = fs.readFileSync(STAGE_PS1, 'utf8');
      const maskCalls = (stageText.match(/Mask-StagePreservedServerProperties -PreservedPath/g) || []).length;
      assert.ok(maskCalls >= 2, `expected masking at both preserved-copy sites, got ${maskCalls}`);

      const stageEsc = STAGE_PS1.replace(/'/g, "''");
      const cmd = `$errs=$null;$toks=$null;$ast=[System.Management.Automation.Language.Parser]::ParseFile('${stageEsc}',[ref]$toks,[ref]$errs);$fn=$ast.Find({param($n) $n -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'Mask-StagePreservedServerProperties'},$true);if(-not $fn){throw 'Missing Mask-StagePreservedServerProperties'};. ([ScriptBlock]::Create($fn.Extent.Text));Mask-StagePreservedServerProperties -PreservedPath '${preservedPath.replace(/'/g, "''")}'; 'DONE'`;
      const res = runPsCommand(cmd);
      assert.equal(res.status, 0, `mask helper failed: ${res.stderr}\n${res.stdout}`);
      const preservedText = fs.readFileSync(preservedPath, 'utf8');
      assert.ok(!preservedText.includes(secretValue), 'management secret must not survive in preserved copy');
      assert.ok(!preservedText.includes(keystoreValue), 'keystore password must not survive in preserved copy');
      assert.match(preservedText, /management-server-secret=__RESUPPLY_REQUIRED__/);
      assert.match(preservedText, /management-server-tls-keystore-password=__RESUPPLY_REQUIRED__/);
      assert.match(preservedText, /motd=fixture/);
      assert.match(preservedText, /server-port=25565/);
      assert.deepEqual(fs.readFileSync(livePath), liveBefore, 'live target properties must remain untouched');

      // Same masking must hold for rollback pre-state preserved copies.
      const rbText = fs.readFileSync(ROLLBACK_PS1, 'utf8');
      const rbMaskCalls = (rbText.match(/Mask-RollbackPreservedServerProperties -PreservedPath/g) || []).length;
      assert.ok(rbMaskCalls >= 2, `expected rollback masking at Step0 + evacuation sites, got ${rbMaskCalls}`);
      const tRbMask = path.join(root, 'target-rb-mgmtmask');
      seedControlContractDb(tRbMask, DEP_B, 6);
      const rbPropsText = [
        'motd=fixture',
        'management-server-secret=' + secretValue,
        'management-server-tls-keystore-password=' + keystoreValue,
        'rcon.password=fixture-rcon-secret',
        'server-port=25565',
        ''
      ].join('\n');
      fs.writeFileSync(path.join(tRbMask, 'server.properties'), rbPropsText, 'utf8');
      const rbLiveJar = path.join(tRbMask, 'plugins', 'FuguCore.jar');
      fs.mkdirSync(path.dirname(rbLiveJar), { recursive: true });
      fs.writeFileSync(rbLiveJar, Buffer.from('BROKEN-STAGE-JAR'));
      fs.mkdirSync(path.join(tRbMask, 'controller'), { recursive: true });
      fs.writeFileSync(path.join(tRbMask, 'controller', 'desired-state.json'),
        JSON.stringify({ deploymentId: DEP_B, controlEpoch: 6, desiredState: 'ACTIVE' }) + '\n', 'utf8');
      const rbBackupDir = makeStageBackup(tRbMask, 'stage-mgmtmask-1', {
        jarBytes: Buffer.from('ORIGINAL-JAR'),
        desired: { deploymentId: DEP_A, controlEpoch: 2, desiredState: 'ACTIVE' }
      });
      const brRbMask = path.join(root, 'backup-rb-mgmtmask');
      const rbRes = runPsFile(ROLLBACK_PS1, [
        '-Target', tRbMask, '-BackupDir', rbBackupDir,
        '-BackupRoot', brRbMask, '-InitializeInfraState', '-RunId', 'rollback-mgmtmask-1'
      ]);
      assert.equal(rbRes.status, 0, `rollback masking run failed: ${rbRes.stderr}\n${rbRes.stdout}`);
      const rbInstanceId = getInstanceId(tRbMask);
      const rbPreservedProps = path.join(brRbMask, 'state', rbInstanceId, 'preserved', 'rollback-mgmtmask-1', 'files', 'server.properties');
      const rbPreservedText = fs.readFileSync(rbPreservedProps, 'utf8');
      assert.ok(!rbPreservedText.includes(secretValue), 'rollback preserved copy must not contain the management secret');
      assert.ok(!rbPreservedText.includes(keystoreValue), 'rollback preserved copy must not contain the keystore password');
      assert.ok(!rbPreservedText.includes('fixture-rcon-secret'), 'rollback preserved copy must mask rcon.password via inline masking');
      assert.match(rbPreservedText, /management-server-secret=__RESUPPLY_REQUIRED__/);
      assert.match(rbPreservedText, /management-server-tls-keystore-password=__RESUPPLY_REQUIRED__/);
      assert.match(rbPreservedText, /motd=fixture/);
      assert.equal(fs.readFileSync(path.join(tRbMask, 'server.properties'), 'utf8'), rbPropsText, 'rollback must not modify the live server.properties');
    });

    await test('36. stage pack builds are isolated outside the repo (no repo resourcepack writes or stale-zip reads)', () => {
      const stageText = fs.readFileSync(STAGE_PS1, 'utf8');
      // Static: no remaining repo-zip reads for pack outputs; isolated call sites only.
      assert.ok(!/Join-Path \$Root "distribution\\resourcepack\\Fugu/.test(stageText), 'repo resourcepack ZIP paths must not be read as pack outputs');
      assert.ok(!/Invoke-StagePackBuild \(Join-Path \$PSScriptRoot "build-(gacha|lounge|cooking|potions)-resourcepack/.test(stageText), 'simple builders must not run from the repo path');
      assert.ok(stageText.includes('fugu-stage-packs-'), 'isolated pack root must be created per run');
      assert.ok(stageText.includes('Remove-Item -LiteralPath $script:StagePackIsoRoot -Recurse -Force'), 'isolated pack root must be cleaned in finally');
      const iRunId = stageText.indexOf('$script:StageRunId = if');
      const iIso = stageText.indexOf('fugu-stage-packs-');
      const iFirstPack = stageText.indexOf('Invoke-StageIsolatedSimplePackBuild -ScriptName "build-gacha-resourcepack.ps1"');
      assert.ok(iRunId >= 0 && iIso > iRunId && iFirstPack > iIso, 'iso root must be created after RunId and before pack builds');
      for (const [script, packDir] of [['build-gacha-resourcepack.ps1', 'fugu-gacha'], ['build-lounge-resourcepack.ps1', 'fugu-lounge'], ['build-cooking-resourcepack.ps1', 'fugu-cooking'], ['build-potions-resourcepack.ps1', 'fugu-potions']]) {
        assert.ok(stageText.includes(`Invoke-StageIsolatedSimplePackBuild -ScriptName "${script}" -SourcePackDirName "${packDir}"`), `missing isolated build for ${script}`);
      }
      assert.ok(stageText.includes('-ArgumentList @("-OutDir", $stageUnifiedOutDir)'), 'unified build must use -OutDir isolation');
      assert.ok(stageText.includes('Join-Path $RpDir "FuguUnifiedPack.manifest.json"'), 'unified manifest must be linked into resourcepacks/');
      assert.ok(stageText.includes('Join-Path (Join-Path $GwDir "packs") "FuguUnifiedPack.manifest.json"'), 'unified manifest must be linked into media-gateway/packs/');
      assert.ok(stageText.includes('"resourcepacks/FuguUnifiedPack.manifest.json"'), 'managed patterns must include resourcepacks manifest');
      assert.ok(stageText.includes('"media-gateway/packs/FuguUnifiedPack.manifest.json"'), 'managed patterns must include gateway packs manifest');

      // Functional: run the extracted isolation helpers against a fake repo layout.
      const fx = path.join(root, 'pack-iso-fx');
      const repoScripts = path.join(fx, 'repo', 'distribution', 'scripts');
      const repoPackSrc = path.join(fx, 'repo', 'distribution', 'resourcepack', 'fugu-fake');
      const isoRoot = path.join(fx, 'iso');
      fs.mkdirSync(repoScripts, { recursive: true });
      fs.mkdirSync(repoPackSrc, { recursive: true });
      fs.writeFileSync(path.join(repoPackSrc, 'pack.mcmeta'), '{"pack":{"pack_format":48}}\n', 'utf8');
      const assetBytes = Buffer.from('FAKE-PACK-ASSET-BYTES');
      fs.writeFileSync(path.join(repoPackSrc, 'asset.bin'), assetBytes);
      fs.writeFileSync(path.join(repoScripts, 'fake-build.ps1'), [
        '$ErrorActionPreference = "Stop"',
        '$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\\..")).Path',
        '$Src = Join-Path $Root "distribution\\resourcepack\\fugu-fake"',
        '$OutDir = Join-Path $Root "distribution\\resourcepack"',
        'if (-not (Test-Path (Join-Path $Src "pack.mcmeta"))) { throw "Missing pack at $Src" }',
        'New-Item -ItemType Directory -Force -Path $OutDir | Out-Null',
        '[System.IO.File]::WriteAllBytes((Join-Path $OutDir "FuguFake.zip"), [System.IO.File]::ReadAllBytes((Join-Path $Src "asset.bin")))',
        ''
      ].join('\n'), 'utf8');
      fs.writeFileSync(path.join(repoScripts, 'fake-unified.ps1'), [
        'param([string]$OutDir = "")',
        '$ErrorActionPreference = "Stop"',
        'if ([string]::IsNullOrWhiteSpace($OutDir)) { exit 9 }',
        'New-Item -ItemType Directory -Force -Path $OutDir | Out-Null',
        '[System.IO.File]::WriteAllText((Join-Path $OutDir "marker.txt"), "forwarded")',
        ''
      ].join('\n'), 'utf8');

      const stageEsc = STAGE_PS1.replace(/'/g, "''");
      const helpersPath = path.join(repoScripts, 'helpers.ps1');
      const extractCmd = `
$errs = $null; $toks = $null
$ast = [System.Management.Automation.Language.Parser]::ParseFile('${stageEsc}', [ref]$toks, [ref]$errs)
if ($errs.Count -gt 0) { throw 'stage parse errors' }
$helperPath = ${psQuote(helpersPath)}
[System.IO.File]::WriteAllText($helperPath, '', (New-Object System.Text.UTF8Encoding $false))
foreach ($n in @('Invoke-StagePackBuild','Invoke-StageIsolatedSimplePackBuild')) {
  $fn = $ast.Find({param($x) $x -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $x.Name -eq $n}, $true)
  if (-not $fn) { throw ('missing function ' + $n) }
  [System.IO.File]::AppendAllText($helperPath, $fn.Extent.Text + [Environment]::NewLine + [Environment]::NewLine, (New-Object System.Text.UTF8Encoding $false))
}
'DONE'
`;
      const extractRes = runPsCommand(extractCmd);
      assert.equal(extractRes.status, 0, `helper extraction failed: ${extractRes.stderr}\n${extractRes.stdout}`);

      const runnerPath = path.join(repoScripts, 'runner.ps1');
      fs.writeFileSync(runnerPath, [
        '. (Join-Path $PSScriptRoot "helpers.ps1")',
        '$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\\..")).Path',
        `$script:StagePackIsoRoot = ${psQuote(isoRoot)}`,
        'Invoke-StageIsolatedSimplePackBuild -ScriptName "fake-build.ps1" -SourcePackDirName "fugu-fake"',
        'Invoke-StagePackBuild (Join-Path $PSScriptRoot "fake-unified.ps1") -ArgumentList @("-OutDir", (Join-Path $script:StagePackIsoRoot "unified"))',
        'Write-Host "RUNNER_DONE"',
        ''
      ].join('\n'), 'utf8');
      const runnerRes = runPsFile(runnerPath, []);
      assert.equal(runnerRes.status, 0, `isolated pack runner failed: ${runnerRes.stderr}\n${runnerRes.stdout}`);
      const isoZip = path.join(isoRoot, 'distribution', 'resourcepack', 'FuguFake.zip');
      assert.equal(fs.existsSync(isoZip), true, 'isolated simple-pack ZIP must land in the iso root');
      assert.deepEqual(fs.readFileSync(isoZip), assetBytes);
      assert.equal(fs.existsSync(path.join(fx, 'repo', 'distribution', 'resourcepack', 'FuguFake.zip')), false, 'repo resourcepack tree must stay untouched');
      assert.equal(fs.existsSync(path.join(isoRoot, 'distribution', 'resourcepack', 'fugu-fake', 'pack.mcmeta')), true, 'source pack copy must exist in iso root');
      assert.equal(fs.existsSync(path.join(isoRoot, 'unified', 'marker.txt')), true, 'unified -OutDir argument must be forwarded');
    });

    await test('37. rollback resume rejects unsafe removed entries in change-set', () => {
      const tRsBad = path.join(root, 'target-rb-resume-bad');
      seedControlContractDb(tRsBad, DEP_B, 6);
      const liveJarPath = path.join(tRsBad, 'plugins', 'FuguCore.jar');
      const liveTradersPath = path.join(tRsBad, 'plugins', 'FuguVillagerBridge', 'traders.yml');
      fs.mkdirSync(path.dirname(liveTradersPath), { recursive: true });
      fs.writeFileSync(liveTradersPath, 'traders: broken\n', 'utf8');
      fs.mkdirSync(liveJarPath, { recursive: true });
      fs.mkdirSync(path.join(tRsBad, 'controller'), { recursive: true });
      fs.writeFileSync(path.join(tRsBad, 'controller', 'desired-state.json'),
        JSON.stringify({ deploymentId: DEP_B, controlEpoch: 6, desiredState: 'ACTIVE' }) + '\n', 'utf8');
      const backupDir = makeStageBackup(tRsBad, 'stage-resume-bad-1', {
        jarBytes: Buffer.from('ORIGINAL-JAR'),
        tradersText: 'traders: orig\n',
        desired: { deploymentId: DEP_A, controlEpoch: 2, desiredState: 'ACTIVE' }
      });
      const brRsBad = path.join(root, 'backup-rb-resume-bad');
      const runArgs = ['-Target', tRsBad, '-BackupDir', backupDir, '-BackupRoot', brRsBad, '-InitializeInfraState'];
      const first = runPsFile(ROLLBACK_PS1, [...runArgs, '-RunId', 'rollback-resume-bad-1']);
      assert.notEqual(first.status, 0, 'Setup interruption must abort the first run');
      const csPath = path.join(tRsBad, '.fugu-infra', 'change-set.json');
      const cs = readJsonFile(csPath);
      cs.removed = ['plugins/FuguCore/fugu-core.db'];
      writeJsonFile(csPath, cs);
      fs.rmSync(liveJarPath, { recursive: true, force: true });
      fs.writeFileSync(liveJarPath, Buffer.from('BROKEN-STAGE-JAR'));
      const dbBefore = sha256File(path.join(tRsBad, 'plugins', 'FuguCore', 'fugu-core.db'));
      const resumed = runPsFile(ROLLBACK_PS1, [...runArgs, '-RunId', 'rollback-resume-bad-1']);
      assert.notEqual(resumed.status, 0, 'Unsafe removed entry on resume must be refused');
      assert.match(resumed.stderr + resumed.stdout, /REFUSAL: unsafe removed relPath/);
      assert.equal(sha256File(path.join(tRsBad, 'plugins', 'FuguCore', 'fugu-core.db')), dbBefore, 'fugu-core.db must never be quarantined away');
      const maint = readJsonFile(path.join(tRsBad, '.fugu-infra', 'maintenance.lock.json'));
      assert.equal(maint.state, 'IN_PROGRESS_ROLLBACK', 'refused resume must keep the persistent closure');
    });

    await test('38. C2 harness static gates (start-all/live/real/verify-slots-init/smoke/phase-a/formats/map-gateway)', () => {
      const scriptsDir = __dirname;
      const harnessFiles = [
        'start-all.ps1',
        'start-map-gateway.ps1',
        'live-test.ps1',
        'real-client-test.ps1',
        'verify-slots-init.ps1',
        'smoke-companion-required.ps1',
        'verify-phase-a-claim-path.ps1',
        'apply-discordsrv-chat-formats.ps1'
      ];
      const gateRe = /(maintenance\.lock\.json|Get-FuguMaintenanceLockState|Assert-FuguMaintenanceFlagAbsent|Enter-FuguOpLock|FUGU_INFRA_CLOSED|op\.lock)/;
      const identityRe = /(Resolve-FuguTargetIdentity|VERIFY_SLOT_1|SLOT1_REFUSED|Assert-FuguTargetAllowed)/;
      const missing = [];
      for (const name of harnessFiles) {
        const p = path.join(scriptsDir, name);
        if (!fs.existsSync(p)) {
          missing.push(name + ' (missing file)');
          continue;
        }
        const text = fs.readFileSync(p, 'utf8');
        if (!gateRe.test(text)) missing.push(name + ' (no .fugu-infra gate token)');
        // verify-slots-init keeps the read-only slot-1 clone Source by frozen design;
        // its contract is the coord lease + destination gate instead of identity refusal.
        if (name === 'verify-slots-init.ps1') {
          if (!/(fugu-coord\.ps1|coordLease|leaseId)/.test(text)) missing.push(name + ' (no fugu-coord lease token)');
        } else if (!identityRe.test(text)) {
          missing.push(name + ' (no target identity/slot-1 refusal token)');
        }
      }
      const vsText = fs.existsSync(path.join(scriptsDir, 'verify-slots-init.ps1'))
        ? fs.readFileSync(path.join(scriptsDir, 'verify-slots-init.ps1'), 'utf8') : '';
      if (!/\/XD[^\r\n]*\.fugu-infra/.test(vsText)) {
        missing.push('verify-slots-init.ps1 (robocopy /XD .fugu-infra exclusion absent)');
      }
      assert.equal(missing.length, 0, `C2_WAIT: harness gate gaps remain: ${missing.join('; ')}`);
    });

    console.log(`ALL ${passed} TESTS PASSED`);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
}

runTests().catch((err) => {
  console.error(err);
  process.exitCode = 1;
});
