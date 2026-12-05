import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const SET_DESIRED_PS1 = path.join(__dirname, 'controller-set-desired.ps1');
const STAGE_PS1 = path.join(__dirname, 'stage-prod-26.2.ps1');
const ROLLBACK_PS1 = path.join(__dirname, 'rollback-26.2.ps1');

const TEMP_PARENT = 'C:\\Users\\12100f\\AppData\\Local\\Temp\\opencode';

const DEP_A = 'a'.repeat(64);
const DEP_B = 'b'.repeat(64);
const DEP_C = 'c'.repeat(64);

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

function readDesiredState(targetDir) {
  const p = path.join(targetDir, 'controller', 'desired-state.json');
  assertNoUtf8Bom(p);
  return JSON.parse(fs.readFileSync(p, 'utf8'));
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

function runTests() {
  fs.mkdirSync(TEMP_PARENT, { recursive: true });
  const root = fs.mkdtempSync(path.join(TEMP_PARENT, 'fugu-wave4-test-'));
  let passed = 0;

  function test(name, fn) {
    fn();
    passed += 1;
    console.log(`PASS [${passed}]: ${name}`);
  }

  try {
    const tDesired = path.join(root, 'target-desired');
    fs.mkdirSync(tDesired, { recursive: true });

    test('1. controller-set-desired initial -> controlEpoch=1 and no UTF-8 BOM', () => {
      const res = runPsFile(SET_DESIRED_PS1, [
        '-Target', tDesired,
        '-DeploymentId', DEP_A,
        '-DesiredState', 'ACTIVE'
      ]);
      assert.equal(res.status, 0, `stderr=${res.stderr}\nstdout=${res.stdout}`);
      const ds = readDesiredState(tDesired);
      assert.equal(ds.deploymentId, DEP_A);
      assert.equal(ds.controlEpoch, 1);
      assert.equal(ds.desiredState, 'ACTIVE');
    });

    test('2. controller-set-desired same deploymentId -> controlEpoch stays 1', () => {
      const res = runPsFile(SET_DESIRED_PS1, [
        '-Target', tDesired,
        '-DeploymentId', DEP_A,
        '-DesiredState', 'ACTIVE'
      ]);
      assert.equal(res.status, 0, `stderr=${res.stderr}\nstdout=${res.stdout}`);
      const ds = readDesiredState(tDesired);
      assert.equal(ds.deploymentId, DEP_A);
      assert.equal(ds.controlEpoch, 1);
    });

    test('3. controller-set-desired changed deploymentId -> auto-increment to 2', () => {
      const res = runPsFile(SET_DESIRED_PS1, [
        '-Target', tDesired,
        '-DeploymentId', DEP_B,
        '-DesiredState', 'ACTIVE'
      ]);
      assert.equal(res.status, 0, `stderr=${res.stderr}\nstdout=${res.stdout}`);
      const ds = readDesiredState(tDesired);
      assert.equal(ds.deploymentId, DEP_B);
      assert.equal(ds.controlEpoch, 2);
    });

    const dbPath = seedControlContractDb(tDesired, DEP_A, 6);
    const dbHashBefore = sha256File(dbPath);

    test('4. controller-set-desired stale JSON=2 vs DB=6 (OP-01) -> advances to 7', () => {
      const res = runPsFile(SET_DESIRED_PS1, [
        '-Target', tDesired,
        '-DeploymentId', DEP_B,
        '-DesiredState', 'ACTIVE'
      ]);
      assert.equal(res.status, 0, `stderr=${res.stderr}\nstdout=${res.stdout}`);
      const ds = readDesiredState(tDesired);
      assert.equal(ds.deploymentId, DEP_B);
      assert.equal(ds.controlEpoch, 7);
      assert.equal(sha256File(dbPath), dbHashBefore, 'fugu-core.db must remain read-only');
    });

    test('5. controller-set-desired explicit downgrade (-ControlEpoch 5 < DB 6) -> rejected & JSON intact', () => {
      const desiredPath = path.join(tDesired, 'controller', 'desired-state.json');
      const beforeRaw = fs.readFileSync(desiredPath);
      const res = runPsFile(SET_DESIRED_PS1, [
        '-Target', tDesired,
        '-DeploymentId', DEP_B,
        '-ControlEpoch', '5',
        '-DesiredState', 'ACTIVE'
      ]);
      assert.notEqual(res.status, 0, 'Expected non-zero exit on epoch downgrade');
      assert.deepEqual(fs.readFileSync(desiredPath), beforeRaw);
    });

    test('6. controller-set-desired explicit same epoch=6 with changed deploymentId -> rejected', () => {
      const tSameEpoch = path.join(root, 'target-same-epoch');
      fs.mkdirSync(tSameEpoch, { recursive: true });
      seedControlContractDb(tSameEpoch, DEP_A, 6);
      const res = runPsFile(SET_DESIRED_PS1, [
        '-Target', tSameEpoch,
        '-DeploymentId', DEP_C,
        '-ControlEpoch', '6',
        '-DesiredState', 'ACTIVE'
      ]);
      assert.notEqual(res.status, 0, 'Expected non-zero exit for same epoch with changed deploymentId');
      assert.equal(fs.existsSync(path.join(tSameEpoch, 'controller', 'desired-state.json')), false);
    });

    test('7. rollback-26.2 DryRun + real restore + epoch advance + DB untouched', () => {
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

      const rbRes = runPsFile(ROLLBACK_PS1, ['-Target', tRollback]);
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

    test('8. rollback-26.2 tampered backup JAR -> SHA-256 rejection & target untouched', () => {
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

    test('9. rollback-26.2 production-like path ("26.2 - ") without -AllowProduction -> rejected', () => {
      const prodLike = path.join(root, '26.2 - dummyprod');
      fs.mkdirSync(prodLike, { recursive: true });
      const res = runPsFile(ROLLBACK_PS1, ['-Target', prodLike]);
      assert.notEqual(res.status, 0, 'Production path without -AllowProduction must be refused');
    });

    test('10. PowerShell AST parser check (0 syntax errors on all 3 scripts)', () => {
      const scripts = [SET_DESIRED_PS1, STAGE_PS1, ROLLBACK_PS1];
      for (const s of scripts) {
        const escaped = s.replace(/'/g, "''");
        const cmd = `$errs = $null; $toks = $null; [System.Management.Automation.Language.Parser]::ParseFile('${escaped}', [ref]$toks, [ref]$errs) | Out-Null; if ($errs.Count -gt 0) { $errs | ForEach-Object { Write-Error $_.Message }; exit 1 }`;
        const res = runPsCommand(cmd);
        assert.equal(res.status, 0, `Parse error in ${s}: ${res.stderr}\n${res.stdout}`);
      }
    });

    test('11. stage-prod-26.2 Backup-TargetRuntime whitelist & rollback integration', () => {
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
      const rbRes = runPsFile(ROLLBACK_PS1, ['-Target', tBak]);
      assert.equal(rbRes.status, 0, `rollback after Backup-TargetRuntime failed: ${rbRes.stderr}\n${rbRes.stdout}`);
      assert.equal(fs.readFileSync(path.join(tBak, 'plugins', 'FuguCore.jar')).toString('utf8'), 'JAR-CORE-V1');
    });

    test('12. P0-1 Set-Location split-brain: "26.2 - コピー" and "コピーのみ" with -Target "." rejected; relative controller-set-desired writes to $PWD', () => {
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
      const relCmd = `Set-Location -LiteralPath '${relEsc}'; & '${sdEsc}' -Target '.' -DeploymentId '${DEP_A}' -DesiredState ACTIVE`;
      const relRes = runPsCommand(relCmd);
      assert.equal(relRes.status, 0, `relative controller-set-desired failed: ${relRes.stderr}\n${relRes.stdout}`);
      assert.equal(readDesiredState(relTargetDir).deploymentId, DEP_A);
      assert.equal(fs.existsSync(path.join(root, 'controller', 'desired-state.json')), false, 'must not write to process cwd');
    });

    test('13. P1-1 & P2-2 rollback-26.2 rejects ADS (:), traversal (..), rooted, forbidden files, and empty manifest', () => {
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

    test('14. P1-2 controller-set-desired normalizes uppercase hex and uses case-sensitive -ceq', () => {
      const tCase = path.join(root, 'target-case');
      fs.mkdirSync(tCase, { recursive: true });
      const upperA = DEP_A.toUpperCase();
      const r1 = runPsFile(SET_DESIRED_PS1, ['-Target', tCase, '-DeploymentId', upperA, '-DesiredState', 'ACTIVE']);
      assert.equal(r1.status, 0, `r1 failed: ${r1.stderr}\n${r1.stdout}`);
      const ds1 = readDesiredState(tCase);
      assert.equal(ds1.deploymentId, DEP_A, 'output deploymentId must be canonical lowercase');
      assert.equal(ds1.controlEpoch, 1);

      const r2 = runPsFile(SET_DESIRED_PS1, ['-Target', tCase, '-DeploymentId', DEP_A, '-DesiredState', 'ACTIVE']);
      assert.equal(r2.status, 0, `r2 failed: ${r2.stderr}\n${r2.stdout}`);
      assert.equal(readDesiredState(tCase).controlEpoch, 1);

      const tCaseDb = path.join(root, 'target-case-db');
      seedControlContractDb(tCaseDb, upperA, 6);
      const r3 = runPsFile(SET_DESIRED_PS1, ['-Target', tCaseDb, '-DeploymentId', upperA, '-DesiredState', 'ACTIVE']);
      assert.equal(r3.status, 0, `r3 failed: ${r3.stderr}\n${r3.stdout}`);
      const ds3 = readDesiredState(tCaseDb);
      assert.equal(ds3.deploymentId, DEP_A);
      assert.equal(ds3.controlEpoch, 7, 'DB uppercase vs normalized lowercase differs under ControlPlane.equals so epoch must increment');
    });

    test('15. P1-3 controller-set-desired empty control_contract table & corrupt desired-state.json fail-closed', () => {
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
      const resOk = runPsFile(SET_DESIRED_PS1, ['-Target', tEmptyDb, '-DeploymentId', DEP_A, '-DesiredState', 'ACTIVE']);
      assert.equal(resOk.status, 0, `empty control_contract failed: ${resOk.stderr}\n${resOk.stdout}`);
      assert.equal(readDesiredState(tEmptyDb).controlEpoch, 1);

      const tCorrupt = path.join(root, 'target-corrupt-json');
      fs.mkdirSync(path.join(tCorrupt, 'controller'), { recursive: true });
      fs.writeFileSync(path.join(tCorrupt, 'controller', 'desired-state.json'), '{broken-json', 'utf8');
      const resFail = runPsFile(SET_DESIRED_PS1, ['-Target', tCorrupt, '-DeploymentId', DEP_A, '-DesiredState', 'ACTIVE']);
      assert.notEqual(resFail.status, 0, 'Corrupt desired-state.json must fail closed');
    });

    console.log(`ALL ${passed} TESTS PASSED`);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
}

runTests();
