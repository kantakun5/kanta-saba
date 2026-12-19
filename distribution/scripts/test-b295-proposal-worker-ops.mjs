// B-295 1D acceptance for proposal-worker-ops / provision / supervisor / install-task.
// Synthetic temp fixtures, ephemeral loopback ports, and test-started mock
// processes only. Never touches real slots, real OS tasks, or port 8798.
// Secrets used here are fixed dummies and are never printed by this test.
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import net from 'node:net';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const REPO_ROOT = path.resolve(__dirname, '..', '..');
const OPS = path.join(__dirname, 'lib', 'proposal-worker-ops.ps1');
const INFRA = path.join(__dirname, 'lib', 'infra-common.ps1');
const PROVISION = path.join(__dirname, 'provision-verify-proposal-worker.ps1');
const SUPERVISOR = path.join(__dirname, 'verify-proposal-worker-supervisor.ps1');
const INSTALLER = path.join(__dirname, 'install-verify-worker-task.ps1');
const STAGE = path.join(__dirname, 'stage-prod-26.2.ps1');
const LOCALAPPDATA = process.env.LOCALAPPDATA || 'C:\\Users\\12100f\\AppData\\Local';
const TEMP_PARENT = path.join(LOCALAPPDATA, 'Temp', 'opencode');
fs.mkdirSync(TEMP_PARENT, { recursive: true });
const ROOT = fs.mkdtempSync(path.join(TEMP_PARENT, 'fugu-b295-'));
const trackedChildren = new Set();
function track(child) {
  if (child && child.pid) trackedChildren.add(child.pid);
  return child;
}
process.on('exit', () => {
  for (const pid of trackedChildren) killPid(pid);
  try { fs.rmSync(ROOT, { recursive: true, force: true }); } catch {}
});
const NODE_EXE = process.execPath;
const SECRET_DUMMY = 'b295-dummy-secret-0123456789';
const SECRET_OTHER = 'b295-other-secret-9876543210';
const JEV_DUMMY = 'b295-dummy-jev-key-abcdef-0123456789';
const OWNER = 'b295-test-owner';
const DEP = 'dep-fixed-b295-001';

let passed = 0;
let failed = 0;
function check(name, ok, detail = '') {
  if (ok) {
    passed++;
    console.log(`PASS ${name}`);
  } else {
    failed++;
    console.log(`FAIL ${name}${detail ? ` - ${detail}` : ''}`);
  }
}
function sha256File(p) {
  return crypto.createHash('sha256').update(fs.readFileSync(p)).digest('hex');
}
function sha256Text(t) {
  return crypto.createHash('sha256').update(String(t), 'utf8').digest('hex');
}
function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}
async function waitFor(fn, timeoutMs, label) {
  const deadline = Date.now() + timeoutMs;
  let lastErr = null;
  while (Date.now() < deadline) {
    try {
      const v = await fn();
      if (v) return v;
    } catch (e) {
      lastErr = e;
    }
    await sleep(120);
  }
  throw new Error(`timeout waiting for ${label}`);
}
async function freePort() {
  return new Promise((resolve, reject) => {
    const srv = net.createServer();
    srv.once('error', reject);
    srv.listen(0, '127.0.0.1', () => {
      const port = srv.address().port;
      srv.close(() => resolve(port));
    });
  });
}
function tcpConnectable(port) {
  return new Promise((resolve) => {
    const sock = net.connect({ host: '127.0.0.1', port });
    const done = (v) => {
      try { sock.destroy(); } catch {}
      resolve(v);
    };
    sock.once('connect', () => done(true));
    sock.once('error', () => done(false));
    sock.setTimeout(600, () => done(false));
  });
}
function httpGetJson(port, urlPath) {
  return new Promise((resolve, reject) => {
    const req = http.get({ host: '127.0.0.1', port, path: urlPath, timeout: 1500 }, (res) => {
      let body = '';
      res.on('data', (d) => { body += d; });
      res.on('end', () => {
        let json = null;
        try { json = JSON.parse(body); } catch {}
        resolve({ status: res.statusCode, body, json });
      });
    });
    req.once('error', reject);
    req.once('timeout', () => { req.destroy(new Error('timeout')); });
  });
}
function pidAlive(pid) {
  if (!pid || pid <= 0) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch (e) {
    return e && e.code === 'EPERM';
  }
}
function killPid(pid) {
  if (!pid) return;
  try {
    spawnSync('taskkill.exe', ['/PID', String(pid), '/F', '/T'], { encoding: 'utf8' });
  } catch {}
  trackedChildren.delete(pid);
}
async function waitPidDead(pid, label) {
  await waitFor(() => !pidAlive(pid), 8000, label || `pid ${pid} exit`);
}
function psSingleQuote(s) {
  return "'" + String(s).replace(/'/g, "''") + "'";
}
function psCimIdentity(pid) {
  const cmd =
    '$ErrorActionPreference="Stop";' +
    `$cim=Get-CimInstance Win32_Process -Filter "ProcessId=${Number(pid)}";` +
    `$proc=Get-Process -Id ${Number(pid)} -ErrorAction Stop;` +
    '$sha="";' +
    'if($cim.CommandLine){$h=[System.Security.Cryptography.SHA256]::Create();try{$b=[System.Text.Encoding]::UTF8.GetBytes([string]$cim.CommandLine);$sha=([System.BitConverter]::ToString($h.ComputeHash($b)) -replace "-","").ToLowerInvariant()}finally{$h.Dispose()}};' +
    '[pscustomobject]@{pid=' + Number(pid) + ';startTimeUtc=$proc.StartTime.ToUniversalTime().ToString("o");sha256=$sha} | ConvertTo-Json -Compress';
  const res = spawnSync('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', cmd], { encoding: 'utf8', maxBuffer: 8 * 1024 * 1024 });
  if (res.status !== 0) throw new Error(`psCimIdentity(${pid}) failed`);
  const line = String(res.stdout).split(/\r?\n/).map((l) => l.trim()).filter(Boolean).pop();
  return JSON.parse(line);
}
function lastJson(text) {
  const lines = String(text || '').split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  for (let i = lines.length - 1; i >= 0; i--) {
    if (lines[i].startsWith('{')) {
      try { return JSON.parse(lines[i]); } catch {}
    }
  }
  return null;
}
let runSeq = 0;
function runScript(script, args, envExtra = {}) {
  runSeq++;
  const runDir = path.join(ROOT, 'runs');
  fs.mkdirSync(runDir, { recursive: true });
  const outFile = path.join(runDir, `run-${runSeq}.out.log`);
  const errFile = path.join(runDir, `run-${runSeq}.err.log`);
  const outFd = fs.openSync(outFile, 'w');
  const errFd = fs.openSync(errFile, 'w');
  let res;
  try {
    res = spawnSync('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', script, ...args], {
      stdio: ['ignore', outFd, errFd],
      timeout: 180000,
      env: { ...process.env, ...envExtra },
    });
  } finally {
    try { fs.closeSync(outFd); } catch {}
    try { fs.closeSync(errFd); } catch {}
  }
  const stdout = fs.existsSync(outFile) ? fs.readFileSync(outFile, 'utf8') : '';
  const stderr = fs.existsSync(errFile) ? fs.readFileSync(errFile, 'utf8') : '';
  const status = res && typeof res.status === 'number' ? res.status : -1;
  return { status, stdout, stderr, json: lastJson(stdout) };
}
function writeFile(abs, text) {
  fs.mkdirSync(path.dirname(abs), { recursive: true });
  fs.writeFileSync(abs, text, 'utf8');
}
function writeJson(abs, obj) {
  writeFile(abs, JSON.stringify(obj, null, 2) + '\n');
}
function readJson(abs) {
  return JSON.parse(fs.readFileSync(abs, 'utf8'));
}
function assertNoSecrets(name, run) {
  const combined = `${run.stdout || ''}\n${run.stderr || ''}`;
  check(`${name}: no dummy secret in output`, !combined.includes(SECRET_DUMMY) && !combined.includes(SECRET_OTHER) && !combined.includes(JEV_DUMMY));
}
function makeJunction(link, target) {
  try {
    fs.symlinkSync(target, link, 'junction');
    return true;
  } catch {
    return false;
  }
}
function runGit(repoDir, args) {
  return spawnSync('git', ['-C', repoDir, ...args], { encoding: 'utf8', maxBuffer: 8 * 1024 * 1024 });
}

// ---------- mock scripts (test-started processes only) ----------
const MOCK_SERVER = path.join(ROOT, 'mock-server.mjs');
const MOCK_SLEEPER = path.join(ROOT, 'mock-sleeper.mjs');
fs.writeFileSync(MOCK_SERVER, `
import http from 'node:http';
const args = {};
const argv = process.argv.slice(2);
for (let i = 0; i < argv.length; i += 2) { if (argv[i].startsWith('--')) args[argv[i].slice(2)] = argv[i + 1]; }
const port = Number(args.port || 0);
const mode = args.mode || 'ok';
const server = http.createServer((req, res) => {
  const json = (code, obj) => { res.writeHead(code, { 'content-type': 'application/json' }); res.end(JSON.stringify(obj)); };
  if ((req.url || '/') === '/health') {
    if (mode === 'badhealth') return json(200, { ok: false });
    return json(200, { ok: true });
  }
  return json(404, { ok: false });
});
server.listen(port, '127.0.0.1');
setInterval(() => {}, 1000);
`, 'utf8');
fs.writeFileSync(MOCK_SLEEPER, `
setInterval(() => {}, 1000);
`, 'utf8');
function startMockServer(port, mode) {
  const child = track(spawn(NODE_EXE, [MOCK_SERVER, '--port', String(port), '--mode', mode], { stdio: 'ignore', windowsHide: true }));
  return child;
}
function startSleeper() {
  return track(spawn(NODE_EXE, [MOCK_SLEEPER], { stdio: 'ignore', windowsHide: true }));
}

// ---------- lib harness fixtures ----------
const LIBFIX = path.join(ROOT, 'libfix');
function depFixture(name, configText) {
  const dir = path.join(LIBFIX, name);
  fs.mkdirSync(dir, { recursive: true });
  if (configText !== null) writeFile(path.join(dir, 'plugins', 'FuguProposalBridge', 'config.yml'), configText);
  return name;
}
depFixture('dep-double', 'deployment-id: "abc-double-123"\nworker-base-url: "http://127.0.0.1:8788"\n');
depFixture('dep-single', "deployment-id: 'abc-single-123'\n");
depFixture('dep-comment', 'deployment-id: abc-inline-123   # note\n');
depFixture('dep-quoted-comment', 'deployment-id: "abc-quoted-123" # note\n');
depFixture('dep-nested-top', 'deployment-id: top-value-1\nnested:\n  deployment-id: nested-value\n');
depFixture('dep-nested-only', 'nested:\n  deployment-id: nested-only-value\n');
depFixture('dep-empty', 'deployment-id:\n');
depFixture('dep-empty-quotes', 'deployment-id: ""\n');
depFixture('dep-comment-only', 'deployment-id: # just a comment\n');
depFixture('dep-token', 'deployment-id: "{{DEPLOYMENT_ID}}"\n');
depFixture('dep-missing', null);

const SECFIX = path.join(ROOT, 'secfix');
function secFixture(name, configText, files = {}) {
  const dir = path.join(SECFIX, name);
  writeFile(path.join(dir, 'plugins', 'FuguProposalBridge', 'config.yml'), configText);
  for (const [rel, content] of Object.entries(files)) {
    const abs = path.join(dir, ...rel.split('/'));
    if (Buffer.isBuffer(content)) {
      fs.mkdirSync(path.dirname(abs), { recursive: true });
      fs.writeFileSync(abs, content);
    } else {
      writeFile(abs, content);
    }
  }
  return name;
}
secFixture('sec-file-priority', 'shared-secret-file: ai-worker\\proposal-secret.txt\nshared-secret: "inline-other-value"\n', {
  'ai-worker/proposal-secret.txt': SECRET_DUMMY + '\nsecond-line\n',
});
const bomSecret = Buffer.concat([Buffer.from([0xEF, 0xBB, 0xBF]), Buffer.from(SECRET_DUMMY + '\r\nsecond-line\r\n', 'utf8')]);
secFixture('sec-file-bom', 'shared-secret-file: ai-worker\\secret2.txt\n', {
  'ai-worker/secret2.txt': bomSecret,
});
secFixture('sec-inline-quoted', `shared-secret: "${SECRET_DUMMY}" # note\n`);
secFixture('sec-inline-plain', `shared-secret: ${SECRET_DUMMY}\n`);
secFixture('sec-allow-dev', 'allow-dev-secret: true\nproduction: false\n');
secFixture('sec-allow-dev-prod', 'allow-dev-secret: true\nproduction: true\n');
secFixture('sec-file-outside', 'shared-secret-file: ..\\outside-secret.txt\n');
writeFile(path.join(SECFIX, 'outside-secret.txt'), SECRET_DUMMY + '\n');
const outsideDir = path.join(SECFIX, 'outside-dir');
writeFile(path.join(outsideDir, 'secret.txt'), SECRET_DUMMY + '\n');
secFixture('sec-file-symlink', 'shared-secret-file: linkdir\\secret.txt\n');
const secSymlinkCreated = makeJunction(path.join(SECFIX, 'sec-file-symlink', 'linkdir'), outsideDir);
secFixture('sec-nested-ignored', 'nested:\n  shared-secret-file: ai-worker\\proposal-secret.txt\nshared-secret: "' + SECRET_DUMMY + '"\n', {
  'ai-worker/proposal-secret.txt': SECRET_OTHER + '\n',
});

{
  const harnessLines = [
    '$ErrorActionPreference = "Stop"',
    '. __INFRA__',
    '. __OPS__',
    "$root = $env:B295_LIB_FIXTURE_ROOT",
    "function Get-Code($msg) { if ($msg -match '^([A-Z][A-Z0-9_]{2,})') { return $Matches[1] } return 'ERROR' }",
    '$results = [ordered]@{}',
    "function CaseDep($name, $rel) { try { $v = Get-FuguProposalBridgeDeploymentId -TargetPath (Join-Path $root $rel); $results[$name] = [pscustomobject]@{ value = $v; error = $null } } catch { $results[$name] = [pscustomobject]@{ value = $null; error = (Get-Code $_.Exception.Message) } } }",
    "function CaseSecret($name, $rel) { try { $v = Get-FuguSlotEffectiveBridgeSecret -TargetPath (Join-Path $root $rel); $results[$name] = [pscustomobject]@{ value = $v; error = $null } } catch { $results[$name] = [pscustomobject]@{ value = $null; error = (Get-Code $_.Exception.Message) } } }",
    "CaseDep 'depDouble' 'libfix/dep-double'",
    "CaseDep 'depSingle' 'libfix/dep-single'",
    "CaseDep 'depComment' 'libfix/dep-comment'",
    "CaseDep 'depQuotedComment' 'libfix/dep-quoted-comment'",
    "CaseDep 'depNestedTop' 'libfix/dep-nested-top'",
    "CaseDep 'depNestedOnly' 'libfix/dep-nested-only'",
    "CaseDep 'depEmpty' 'libfix/dep-empty'",
    "CaseDep 'depEmptyQuotes' 'libfix/dep-empty-quotes'",
    "CaseDep 'depCommentOnly' 'libfix/dep-comment-only'",
    "CaseDep 'depToken' 'libfix/dep-token'",
    "CaseDep 'depMissing' 'libfix/dep-missing'",
    "$results.depFallback = [pscustomobject]@{ value = (Get-FuguProposalWorkerDeploymentId -TargetPath (Join-Path $root 'libfix/dep-nested-only') -Fallback 'deploy-s3-paper-26.2-87'); error = $null }",
    "$results.depPresentWins = [pscustomobject]@{ value = (Get-FuguProposalWorkerDeploymentId -TargetPath (Join-Path $root 'libfix/dep-double') -Fallback 'deploy-s3-paper-26.2-87'); error = $null }",
    "$results.batContent = Get-FuguStartWorkerBatContent -JavaHome 'C:\\jdk-test' -DeploymentId 'abc-double-123' -GateLines 'rem GATE_MARKER_LINE'",
    "$results.taskXml = New-FuguVerifyWorkerTaskXml -SupervisorPath 'C:\\b295 & test\\supervisor.ps1' -Root 'D:\\shared & root' -PollSeconds 15 -UserId 'S-1-5-TEST'",
    "$results.configObj = Get-FuguVerifyProposalWorkerConfigObject -Root 'C:\\shared-root-test' -BridgeSlot 'slot-2' -DeploymentId 'dep-fixed-b295-001' -BridgeConfigs @('C:\\slot2\\config.yml', 'C:\\slot3\\config.yml')",
    "CaseSecret 'secFilePriority' 'secfix/sec-file-priority'",
    "CaseSecret 'secFileBom' 'secfix/sec-file-bom'",
    "CaseSecret 'secInlineQuoted' 'secfix/sec-inline-quoted'",
    "CaseSecret 'secInlinePlain' 'secfix/sec-inline-plain'",
    "CaseSecret 'secAllowDev' 'secfix/sec-allow-dev'",
    "CaseSecret 'secAllowDevProd' 'secfix/sec-allow-dev-prod'",
    "CaseSecret 'secFileOutside' 'secfix/sec-file-outside'",
    "CaseSecret 'secFileSymlink' 'secfix/sec-file-symlink'",
    "CaseSecret 'secNestedIgnored' 'secfix/sec-nested-ignored'",
    '$results.debugRoot = [string]$root',
    "$results.debugDirect = Get-FuguProposalBridgeDeploymentId -TargetPath (Join-Path $root 'libfix/dep-double')",
    "$results.debugExists = Test-Path -LiteralPath (Join-Path (Join-Path $root 'libfix/dep-double') 'plugins\\FuguProposalBridge\\config.yml')",
    'Write-Host ([pscustomobject]$results | ConvertTo-Json -Depth 8 -Compress)',
  ];
  const harnessPath = path.join(ROOT, 'lib-harness.ps1');
  const harnessText = harnessLines.join('\n').replaceAll('__INFRA__', psSingleQuote(INFRA)).replaceAll('__OPS__', psSingleQuote(OPS));
  fs.writeFileSync(harnessPath, harnessText, 'utf8');
  const run = runScript(harnessPath, [], { B295_LIB_FIXTURE_ROOT: ROOT });
  check('lib harness runs', run.status === 0 && !!run.json, `status=${run.status} debugRoot=${run.json && run.json.debugRoot} debugExists=${run.json && run.json.debugExists} debugDirect=${run.json && run.json.debugDirect} depDoubleErr=${run.json && run.json.depDouble && run.json.depDouble.error}`);
  const r = run.json || {};
  const depVal = (k) => (r[k] ? r[k].value : undefined);
  check('lib debug direct dep-double', r.debugDirect === 'abc-double-123' && r.debugExists === true, `root=${r.debugRoot} exists=${r.debugExists} direct=${r.debugDirect} depErr=${r.depDouble && r.depDouble.error}`);
  check('deployment-id double quoted', depVal('depDouble') === 'abc-double-123');
  check('deployment-id single quoted', depVal('depSingle') === 'abc-single-123');
  check('deployment-id unquoted + comment', depVal('depComment') === 'abc-inline-123');
  check('deployment-id quoted + comment', depVal('depQuotedComment') === 'abc-quoted-123');
  check('deployment-id top-level wins over nested', depVal('depNestedTop') === 'top-value-1');
  check('deployment-id nested only is null', depVal('depNestedOnly') === null);
  check('deployment-id empty is null', depVal('depEmpty') === null);
  check('deployment-id empty quotes is null', depVal('depEmptyQuotes') === null);
  check('deployment-id comment only is null', depVal('depCommentOnly') === null);
  check('deployment-id unresolved token is null', depVal('depToken') === null);
  check('deployment-id missing file is null', depVal('depMissing') === null);
  check('deployment-id fallback used when missing', depVal('depFallback') === 'deploy-s3-paper-26.2-87');
  check('deployment-id present wins over fallback', depVal('depPresentWins') === 'abc-double-123');
  const bat = String(r.batContent || '');
  check('bat content deployment-id', bat.includes('--deployment-id "abc-double-123"'));
  check('bat content java home', bat.includes('set "JAVA_HOME=C:\\jdk-test"'));
  check('bat content gate lines', bat.includes('rem GATE_MARKER_LINE'));
  check('bat content secret gate', bat.includes('proposal-secret.txt is missing'));
  check('bat content port 8788 + jev key', bat.includes('--port 8788') && bat.includes('--jev-key-file'));
  const xml = String(r.taskXml || '');
  check('task xml version 1.2', xml.includes('<Task version="1.2"'));
  check('task xml PT0S', xml.includes('<ExecutionTimeLimit>PT0S</ExecutionTimeLimit>'));
  check('task xml IgnoreNew', xml.includes('<MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>'));
  check('task xml batteries false', xml.includes('<DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>') && xml.includes('<StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>'));
  check('task xml start when available + restart', xml.includes('<StartWhenAvailable>true</StartWhenAvailable>') && xml.includes('<Interval>PT1M</Interval>') && xml.includes('<Count>3</Count>'));
  check('task xml logon + principal', xml.includes('<LogonTrigger>') && xml.includes('<LogonType>InteractiveToken</LogonType>') && xml.includes('<RunLevel>LeastPrivilege</RunLevel>') && xml.includes('S-1-5-TEST'));
  check('task xml hidden window + command', xml.includes('<Command>powershell.exe</Command>') && xml.includes('-WindowStyle Hidden'));
  check('task xml escaping', xml.includes('b295 &amp; test') && xml.includes('shared &amp; root') && !xml.includes('shared & root'));
  const cfg = r.configObj || {};
  check('worker config object schema', cfg.schemaVersion === 1 && cfg.port === 8798 && cfg.host === '127.0.0.1' && cfg.deploymentId === DEP && cfg.bridgeSlot === 'slot-2' && cfg.unhealthyCycles === 3);
  check('worker config object paths', String(cfg.jar).endsWith('FuguEconomyProposalWorker.jar') && String(cfg.secretFile).endsWith('proposal-secret.txt') && Array.isArray(cfg.bridgeConfigs) && cfg.bridgeConfigs.length === 2);
  const secVal = (k) => (r[k] ? r[k].value : undefined);
  const secErr = (k) => (r[k] ? r[k].error : undefined);
  check('effective secret file priority', secVal('secFilePriority') === SECRET_DUMMY);
  check('effective secret file BOM first line', secVal('secFileBom') === SECRET_DUMMY);
  check('effective secret inline quoted comment', secVal('secInlineQuoted') === SECRET_DUMMY);
  check('effective secret inline plain', secVal('secInlinePlain') === SECRET_DUMMY);
  check('effective secret allow-dev dev value', secVal('secAllowDev') === 'dev-only-change-me');
  check('effective secret allow-dev refused in production', secErr('secAllowDevProd') === 'SECRET_RESOLUTION_FAILED');
  check('effective secret file outside refused', secErr('secFileOutside') === 'SECRET_PATH_OUTSIDE_ROOT');
  if (secSymlinkCreated) {
    check('effective secret symlink component refused', secErr('secFileSymlink') === 'SECRET_PATH_OUTSIDE_ROOT');
  } else {
    check('effective secret symlink component refused (junction unavailable, skipped)', true);
  }
  check('effective secret nested file key ignored', secVal('secNestedIgnored') === SECRET_DUMMY);
}

// ---------- stage-prod static checks ----------
{
  const stageText = fs.readFileSync(STAGE, 'utf8');
  check('stage-prod loads proposal-worker-ops', stageText.includes('lib\\proposal-worker-ops.ps1') && stageText.includes('$ProposalWorkerOpsScript'));
  check('stage-prod worker deployment from bridge config', stageText.includes('Get-FuguProposalWorkerDeploymentId -TargetPath $Target -Fallback "deploy-s3-paper-26.2-87"'));
  check('stage-prod bat uses workerDeploymentId variable', stageText.includes('--deployment-id "$workerDeploymentId"'));
  check('stage-prod bat no longer hardcodes deployment in java line', !stageText.includes('--deployment-id "deploy-s3-paper-26.2-87"'));
  for (const scriptPath of [OPS, PROVISION, SUPERVISOR, INSTALLER]) {
    check(`static exists ${path.basename(scriptPath)}`, fs.existsSync(scriptPath));
  }
}

// ---------- provision fixtures ----------
function makeProvisionPair(label, opts = {}) {
  const base = path.join(ROOT, `prov-${label}`);
  const slot2 = path.join(base, 'slot2area');
  const slot3 = path.join(base, 'slot3area');
  const shared = path.join(base, 'shared');
  const jarSrc = path.join(base, 'src', 'FuguEconomyProposalWorker.jar');
  writeFile(jarSrc, `B295FAKEJAR-${label}\n`);
  const makeSlot = (slotDir, slotName, dep, secret, proposalFile, otherKey) => {
    const configText = [
      `deployment-id: "${dep}"`,
      'worker-base-url: "http://127.0.0.1:8788"',
      `shared-secret: "${secret}"`,
      'allow-dev-secret: true',
      'production: false',
      `other-key: ${otherKey}`,
      '',
    ].join('\n');
    writeFile(path.join(slotDir, 'plugins', 'FuguProposalBridge', 'config.yml'), configText);
    writeFile(path.join(slotDir, 'ai-worker', 'proposal-secret.txt'), proposalFile + '\n');
    writeFile(path.join(slotDir, 'ai-worker', 'typesafe-api-key.txt'), JEV_DUMMY + '\n');
    writeJson(path.join(slotDir, '.fugu-infra', 'maintenance.lock.json'), { schemaVersion: 1, state: opts.maintenance || 'CLEAR', runId: 'b295-fixture' });
    writeFile(path.join(slotDir, '.fugu-infra', 'op.lock'), '');
    return configText;
  };
  const config2Before = makeSlot(slot2, 'slot-2', opts.dep2 || DEP, opts.secret2 || SECRET_DUMMY, opts.proposal2 || SECRET_DUMMY, 'keep-slot2');
  const config3Before = makeSlot(slot3, 'slot-3', opts.dep3 || DEP, opts.secret3 || SECRET_DUMMY, opts.proposal3 || SECRET_DUMMY, 'keep-slot3');
  if (opts.maintenanceSlot3) {
    writeJson(path.join(slot3, '.fugu-infra', 'maintenance.lock.json'), { schemaVersion: 1, state: opts.maintenanceSlot3, runId: 'b295-fixture' });
  }
  if (opts.port2 || opts.port3) {
    writeFile(path.join(slot2, 'server.properties'), `server-port=${opts.port2}\nlevel-name=world\n`);
    writeFile(path.join(slot3, 'server.properties'), `server-port=${opts.port3}\nlevel-name=world\n`);
  }
  const coordFile = path.join(base, 'coord-status.json');
  const fx = { base, slot2, slot3, shared, jarSrc, coordFile, config2Before, config3Before };
  writeCoord(fx, OWNER, OWNER);
  return fx;
}
function writeCoord(fx, owner2, owner3) {
  writeJson(fx.coordFile, {
    ok: true,
    slots: {
      'slot-2': { activeLease: owner2 ? { owner: owner2, slot: 'slot-2' } : null },
      'slot-3': { activeLease: owner3 ? { owner: owner3, slot: 'slot-3' } : null },
    },
    leases: [],
  });
}
function runProvision(fx, args, envExtra = {}) {
  return runScript(PROVISION, args, {
    FUGU_B295_TEST_MODE: '1',
    FUGU_B295_TEST_SLOT2: fx.slot2,
    FUGU_B295_TEST_SLOT3: fx.slot3,
    FUGU_B295_COORD_STATUS_JSON_FILE: fx.coordFile,
    ...envExtra,
  });
}

{
  const fx = makeProvisionPair('main');
  const bridge2 = path.join(fx.slot2, 'plugins', 'FuguProposalBridge', 'config.yml');
  const bridge3 = path.join(fx.slot3, 'plugins', 'FuguProposalBridge', 'config.yml');

  const dry = runProvision(fx, ['-Root', fx.shared, '-BridgeSlot', 'slot-2', '-JarPath', fx.jarSrc]);
  check('provision DryRun ok', dry.status === 0 && dry.json && dry.json.dryRun === true && dry.json.action === 'DRY_RUN', `status=${dry.status}`);
  check('provision DryRun deployment + changes', dry.json && dry.json.deploymentId === DEP && Array.isArray(dry.json.changes) && dry.json.changes.some((c) => String(c).includes('worker-config')) && dry.json.changes.some((c) => String(c).includes('bridge-config:slot-2')));
  check('provision DryRun infra notApplicable', dry.json && dry.json.infraBefore && dry.json.infraBefore['slot-2'].classification === 'notApplicable' && dry.json.infraBefore['slot-2'].generationRecomputeOk === 'skipped');
  check('provision DryRun secretChecks booleans only', dry.json && dry.json.secretChecks && dry.json.secretChecks.slotsMatch === true && dry.json.secretChecks.proposalSecretFileMatch === true);
  check('provision DryRun writes nothing', !fs.existsSync(path.join(fx.shared, 'FuguEconomyProposalWorker.jar')) && fs.readFileSync(bridge2, 'utf8').includes('127.0.0.1:8788'));
  assertNoSecrets('provision DryRun', dry);

  const noOwner = runProvision(fx, ['-Root', fx.shared, '-Apply', '-JarPath', fx.jarSrc]);
  check('provision Apply without CoordOwner refused', noOwner.status === 2 && noOwner.json && noOwner.json.error === 'SLOT_NOT_RESERVED', `status=${noOwner.status} err=${noOwner.json && noOwner.json.error}`);
  check('provision Apply without CoordOwner writes nothing', !fs.existsSync(path.join(fx.shared, 'FuguEconomyProposalWorker.jar')));

  writeCoord(fx, null, null);
  const noLease = runProvision(fx, ['-Root', fx.shared, '-Apply', '-CoordOwner', OWNER, '-JarPath', fx.jarSrc]);
  check('provision Apply without leases refused', noLease.status === 2 && noLease.json && noLease.json.error === 'SLOT_NOT_RESERVED');
  writeCoord(fx, OWNER, OWNER);

  const applied = runProvision(fx, ['-Root', fx.shared, '-Apply', '-CoordOwner', OWNER, '-JarPath', fx.jarSrc]);
  check('provision Apply ok', applied.status === 0 && applied.json && applied.json.action === 'APPLIED', `status=${applied.status} out=${applied.stdout.slice(0, 200)}`);
  assertNoSecrets('provision Apply', applied);
  check('provision Apply jar deployed sha', fs.existsSync(path.join(fx.shared, 'FuguEconomyProposalWorker.jar')) && sha256File(path.join(fx.shared, 'FuguEconomyProposalWorker.jar')) === sha256File(fx.jarSrc));
  const workerCfg = fs.existsSync(path.join(fx.shared, 'worker-config.json')) ? readJson(path.join(fx.shared, 'worker-config.json')) : {};
  check('provision Apply worker-config fields', workerCfg.port === 8798 && workerCfg.deploymentId === DEP && workerCfg.bridgeSlot === 'slot-2' && workerCfg.unhealthyCycles === 3 && Array.isArray(workerCfg.bridgeConfigs) && workerCfg.bridgeConfigs.length === 2);
  check('provision Apply secret+key deployed', fs.existsSync(path.join(fx.shared, 'proposal-secret.txt')) && fs.existsSync(path.join(fx.shared, 'typesafe-api-key.txt')));
  const after2 = fs.readFileSync(bridge2, 'utf8');
  const after3 = fs.readFileSync(bridge3, 'utf8');
  check('provision Apply bridge url updated only', after2.includes('worker-base-url: "http://127.0.0.1:8798"') && after2.includes('other-key: keep-slot2') && after3.includes('worker-base-url: "http://127.0.0.1:8798"') && after3.includes('other-key: keep-slot3'));
  const bak2 = path.join(fx.shared, 'backups', 'slot-2-FuguProposalBridge-config.yml.bak');
  const bak3 = path.join(fx.shared, 'backups', 'slot-3-FuguProposalBridge-config.yml.bak');
  check('provision Apply backups hold originals', fs.existsSync(bak2) && fs.readFileSync(bak2, 'utf8') === fx.config2Before && fs.existsSync(bak3) && fs.readFileSync(bak3, 'utf8') === fx.config3Before);
  const bridgeChanges = applied.json ? applied.json.bridgeConfigChanges : null;
  const bc2 = Array.isArray(bridgeChanges) ? bridgeChanges.find((c) => c.slot === 'slot-2') : null;
  const bc3 = Array.isArray(bridgeChanges) ? bridgeChanges.find((c) => c.slot === 'slot-3') : null;
  check('provision Apply bridge sha before/after', !!bc2 && !!bc3 && bc2.changed === true && bc3.changed === true && bc2.beforeSha256 === sha256Text(fx.config2Before) && bc3.beforeSha256 === sha256Text(fx.config3Before) && bc2.beforeSha256 !== bc2.afterSha256 && bc2.afterSha256 === sha256File(bridge2) && bc2.beforeSha256 === sha256File(bak2));

  const noop = runProvision(fx, ['-Root', fx.shared, '-Apply', '-CoordOwner', OWNER, '-JarPath', fx.jarSrc]);
  check('provision Apply idempotent NOOP', noop.status === 0 && noop.json && noop.json.action === 'NOOP' && Array.isArray(noop.json.changedFiles) && noop.json.changedFiles.length === 0, `status=${noop.status}`);

  const cfgPath = path.join(fx.shared, 'worker-config.json');
  const mutated = readJson(cfgPath);
  mutated.port = 9999;
  writeJson(cfgPath, mutated);
  const differs = runProvision(fx, ['-Root', fx.shared, '-Apply', '-CoordOwner', OWNER, '-JarPath', fx.jarSrc]);
  check('provision existing differs refused without Force', differs.status !== 0 && differs.json && differs.json.error === 'EXISTING_DIFFERS');
  const forced = runProvision(fx, ['-Root', fx.shared, '-Apply', '-Force', '-CoordOwner', OWNER, '-JarPath', fx.jarSrc]);
  check('provision existing differs Force applies', forced.status === 0 && forced.json && forced.json.action === 'APPLIED' && readJson(cfgPath).port === 8798);
  assertNoSecrets('provision Force', forced);

  const rootInSlot = runProvision(fx, ['-Root', path.join(fx.slot2, 'sharedsub'), '-JarPath', fx.jarSrc]);
  check('provision root inside slot refused', rootInSlot.status === 2 && rootInSlot.json && rootInSlot.json.error === 'ROOT_REFUSED');
  const badRootInRepo = path.join(REPO_ROOT, 'b295-should-not-exist');
  const rootInRepo = runProvision(fx, ['-Root', badRootInRepo, '-JarPath', fx.jarSrc]);
  check('provision root inside repo refused', rootInRepo.status === 2 && rootInRepo.json && rootInRepo.json.error === 'ROOT_REFUSED' && !fs.existsSync(badRootInRepo));

  const junctionTarget = path.join(fx.base, 'junction-target');
  fs.mkdirSync(junctionTarget, { recursive: true });
  const junctionLink = path.join(fx.base, 'shared-link');
  if (makeJunction(junctionLink, junctionTarget)) {
    const rootLink = runProvision(fx, ['-Root', junctionLink, '-JarPath', fx.jarSrc]);
    check('provision root reparse refused', rootLink.status === 2 && rootLink.json && rootLink.json.error === 'ROOT_REFUSED');
  } else {
    check('provision root reparse refused (junction unavailable, skipped)', true);
  }

  const slot1 = runProvision(fx, ['-Root', fx.shared, '-BridgeSlot', 'slot-1', '-JarPath', fx.jarSrc]);
  check('provision BridgeSlot slot-1 refused', slot1.status === 2 && slot1.json && slot1.json.error === 'TARGET_REFUSED');
}

{
  const fxDrift = makeProvisionPair('depdrift', { dep3: 'dep-other-b295-002' });
  const drift = runProvision(fxDrift, ['-Root', fxDrift.shared, '-JarPath', fxDrift.jarSrc]);
  check('provision deployment drift refused', drift.status === 2 && drift.json && drift.json.error === 'DEPLOYMENT_ID_DRIFT');

  const fxSecDrift = makeProvisionPair('secdrift', { secret3: SECRET_OTHER, proposal3: SECRET_OTHER });
  const secDrift = runProvision(fxSecDrift, ['-Root', fxSecDrift.shared, '-JarPath', fxSecDrift.jarSrc]);
  check('provision secret drift refused', secDrift.status === 2 && secDrift.json && secDrift.json.error === 'SECRET_DRIFT');
  assertNoSecrets('provision secret drift', secDrift);

  const fxMismatch = makeProvisionPair('secmismatch', { proposal2: SECRET_OTHER });
  const mismatch = runProvision(fxMismatch, ['-Root', fxMismatch.shared, '-JarPath', fxMismatch.jarSrc]);
  check('provision secret mismatch refused', mismatch.status === 2 && mismatch.json && mismatch.json.error === 'SECRET_MISMATCH');
  assertNoSecrets('provision secret mismatch', mismatch);

  const fxNoJar = makeProvisionPair('nojar');
  const noJar = runProvision(fxNoJar, ['-Root', fxNoJar.shared]);
  check('provision jar source required', noJar.status !== 0 && noJar.json && noJar.json.error === 'JAR_SOURCE_REQUIRED');

  const fxMaint = makeProvisionPair('maint', { maintenanceSlot3: 'IN_PROGRESS_STAGE' });
  const maint = runProvision(fxMaint, ['-Root', fxMaint.shared, '-Apply', '-CoordOwner', OWNER, '-JarPath', fxMaint.jarSrc]);
  check('provision maintenance not clear refused', maint.status === 2 && maint.json && maint.json.error === 'INFRA_NOT_CLEAR');

  const freeForSlot2 = await freePort();
  const listener = net.createServer(() => {});
  await new Promise((resolve) => listener.listen(0, '127.0.0.1', resolve));
  const listeningPort = listener.address().port;
  try {
    const fxPort = makeProvisionPair('portbusy', { port2: freeForSlot2, port3: listeningPort });
    const portRun = runProvision(fxPort, ['-Root', fxPort.shared, '-Apply', '-CoordOwner', OWNER, '-JarPath', fxPort.jarSrc]);
    check('provision startup port listening refused', portRun.status === 2 && portRun.json && portRun.json.error === 'SLOT_NOT_STOPPED');
  } finally {
    await new Promise((resolve) => listener.close(resolve));
  }

  const fxLock = makeProvisionPair('oplock');
  const lockPath = path.join(fxLock.slot2, '.fugu-infra', 'op.lock');
  const holderCmd = `$fs=New-Object System.IO.FileStream(${psSingleQuote(lockPath)},[System.IO.FileMode]::OpenOrCreate,[System.IO.FileAccess]::ReadWrite,[System.IO.FileShare]::None); Start-Sleep -Seconds 60; $fs.Dispose()`;
  const holder = track(spawn('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', holderCmd], { stdio: 'ignore', windowsHide: true }));
  try {
    await sleep(1500);
    const lockRun = runProvision(fxLock, ['-Root', fxLock.shared, '-Apply', '-CoordOwner', OWNER, '-JarPath', fxLock.jarSrc]);
    check('provision op.lock busy refused', lockRun.status === 2 && lockRun.json && lockRun.json.error === 'OP_LOCK_BUSY', `status=${lockRun.status}`);
  } finally {
    killPid(holder.pid);
  }
}

// ---------- supervisor fixtures ----------
function makeSupRoot(label, configOverrides = {}) {
  const dir = path.join(ROOT, `sup-${label}`);
  fs.mkdirSync(dir, { recursive: true });
  writeFile(path.join(dir, 'FuguEconomyProposalWorker.jar'), 'B295SUPFAKEJAR\n');
  writeFile(path.join(dir, 'proposal-secret.txt'), SECRET_DUMMY + '\n');
  writeFile(path.join(dir, 'typesafe-api-key.txt'), JEV_DUMMY + '\n');
  const cfg = {
    schemaVersion: 1,
    port: configOverrides.port,
    host: '127.0.0.1',
    deploymentId: DEP,
    bridgeSlot: 'slot-2',
    unhealthyCycles: configOverrides.unhealthyCycles !== undefined ? configOverrides.unhealthyCycles : 3,
    jar: path.join(dir, 'FuguEconomyProposalWorker.jar'),
    secretFile: path.join(dir, 'proposal-secret.txt'),
    jevKeyFile: path.join(dir, 'typesafe-api-key.txt'),
    javaHome: configOverrides.javaHome !== undefined ? configOverrides.javaHome : 'C:\\b295-nonexistent-jdk',
    ...(configOverrides.extra || {}),
  };
  writeJson(path.join(dir, 'worker-config.json'), cfg);
  return dir;
}
function writeSupState(dir, overrides = {}) {
  const state = {
    schemaVersion: 1,
    updatedAtUtc: new Date().toISOString(),
    pid: null,
    processStartTimeUtc: '',
    commandLineSha256: '',
    generation: 0,
    unhealthyConsecutiveCycles: 0,
    startHistoryUtc: [],
    lastAction: '',
    ...overrides,
  };
  writeJson(path.join(dir, 'state.json'), state);
  return state;
}
function runSupervisor(dir, args = ['-Once']) {
  return runScript(SUPERVISOR, ['-Root', dir, ...args], { FUGU_B295_TEST_MODE: '1' });
}

{
  const emptyDir = path.join(ROOT, 'sup-config-missing');
  fs.mkdirSync(emptyDir, { recursive: true });
  const missing = runSupervisor(emptyDir);
  check('supervisor CONFIG_MISSING', missing.status !== 0 && missing.json && missing.json.error === 'CONFIG_MISSING', `status=${missing.status}`);

  const healthyPort = await freePort();
  const supHealthy = makeSupRoot('healthy', { port: healthyPort });
  const mockHealthy = startMockServer(healthyPort, 'ok');
  try {
    await waitFor(() => tcpConnectable(healthyPort), 6000, 'healthy mock listen');
    const run = runSupervisor(supHealthy);
    check('supervisor healthy NORMAL', run.status === 0 && run.json && run.json.classification === 'NORMAL' && run.json.healthy === true, `status=${run.status}`);
    assertNoSecrets('supervisor healthy', run);
    check('supervisor healthy state+log written', fs.existsSync(path.join(supHealthy, 'state.json')) && fs.existsSync(path.join(supHealthy, 'logs', 'supervisor.jsonl')));
    const healthNow = await httpGetJson(healthyPort, '/health');
    check('supervisor healthy mock untouched', healthNow.json && healthNow.json.ok === true);
  } finally {
    killPid(mockHealthy.pid);
    await waitPidDead(mockHealthy.pid, 'healthy mock cleanup').catch(() => {});
  }

  const holdPort = await freePort();
  const supHold = makeSupRoot('hold', { port: holdPort });
  const mockBad = startMockServer(holdPort, 'badhealth');
  try {
    await waitFor(() => tcpConnectable(holdPort), 6000, 'badhealth mock listen');
    const run = runSupervisor(supHold);
    check('supervisor non-owned unhealthy HOLD', run.status === 0 && run.json && run.json.classification === 'UNHEALTHY_HOLD' && run.json.action === 'NONE' && Number(run.json.listeningPid) === Number(mockBad.pid), `status=${run.status} cls=${run.json && run.json.classification}`);
    check('supervisor HOLD mock still alive', pidAlive(mockBad.pid) && (await tcpConnectable(holdPort)));
  } finally {
    killPid(mockBad.pid);
    await waitPidDead(mockBad.pid, 'hold mock cleanup').catch(() => {});
  }

  const ownedPort = await freePort();
  const supOwned = makeSupRoot('owned', { port: ownedPort, unhealthyCycles: 1 });
  const mockOwned = startMockServer(ownedPort, 'badhealth');
  try {
    await waitFor(() => tcpConnectable(ownedPort), 6000, 'owned mock listen');
    const ident = psCimIdentity(mockOwned.pid);
    writeSupState(supOwned, {
      pid: Number(mockOwned.pid),
      processStartTimeUtc: ident.startTimeUtc,
      commandLineSha256: ident.sha256,
      generation: 3,
    });
    const run = runSupervisor(supOwned);
    check('supervisor owned unhealthy restart attempt', run.status === 0 && run.json && run.json.classification === 'RESTARTED_AFTER_UNHEALTHY', `status=${run.status} cls=${run.json && run.json.classification}`);
    await waitPidDead(mockOwned.pid, 'owned mock stopped by supervisor');
    check('supervisor owned unhealthy mock stopped', !pidAlive(mockOwned.pid));
    const st = readJson(path.join(supOwned, 'state.json'));
    const hist = Array.isArray(st.startHistoryUtc) ? st.startHistoryUtc : [st.startHistoryUtc];
    check('supervisor owned unhealthy circuit counted + ownership cleared', hist.length >= 1 && Number(st.pid || 0) !== Number(mockOwned.pid));
    assertNoSecrets('supervisor owned unhealthy', run);
  } finally {
    killPid(mockOwned.pid);
  }

  const circuitPort = await freePort();
  const supCircuit = makeSupRoot('circuit', { port: circuitPort });
  const nowIso = Date.now();
  writeSupState(supCircuit, {
    generation: 4,
    startHistoryUtc: [new Date(nowIso - 20000).toISOString(), new Date(nowIso - 10000).toISOString(), new Date(nowIso).toISOString()],
  });
  const circuitRun = runSupervisor(supCircuit);
  check('supervisor circuit open blocks start', circuitRun.status === 0 && circuitRun.json && circuitRun.json.classification === 'CIRCUIT_OPEN' && circuitRun.json.action === 'NONE' && circuitRun.json.circuitStartCount === 3);

  const prunePort = await freePort();
  const supPrune = makeSupRoot('prune', { port: prunePort });
  const pruneLogs = path.join(supPrune, 'logs');
  fs.mkdirSync(pruneLogs, { recursive: true });
  for (let i = 1; i <= 7; i++) {
    for (const ext of ['out.log', 'err.log']) {
      const p = path.join(pruneLogs, `worker-${i}-${ext}`);
      writeFile(p, `gen ${i}\n`);
      const t = new Date(Date.now() - (7 - i) * 60000);
      fs.utimesSync(p, t, t);
    }
  }
  const pruneRun = runSupervisor(supPrune);
  const outCount = fs.readdirSync(pruneLogs).filter((f) => f.endsWith('-out.log')).length;
  const errCount = fs.readdirSync(pruneLogs).filter((f) => f.endsWith('-err.log')).length;
  check('supervisor start attempt prunes to 5 generations', pruneRun.json && pruneRun.json.action === 'START_FAILED' && outCount <= 5 && errCount <= 5, `out=${outCount} err=${errCount} action=${pruneRun.json && pruneRun.json.action}`);

  const alivePort = await freePort();
  const supAlive = makeSupRoot('alive', { port: alivePort, unhealthyCycles: 3 });
  const sleeper = startSleeper();
  try {
    await waitFor(() => pidAlive(sleeper.pid), 5000, 'sleeper alive');
    const ident2 = psCimIdentity(sleeper.pid);
    writeSupState(supAlive, { pid: Number(sleeper.pid), processStartTimeUtc: ident2.startTimeUtc, commandLineSha256: ident2.sha256, generation: 2 });
    const aliveRun = runSupervisor(supAlive);
    check('supervisor owned alive not listening waits', aliveRun.json && aliveRun.json.classification === 'ALIVE_UNHEALTHY_WAIT' && pidAlive(sleeper.pid));
    const st2 = readJson(path.join(supAlive, 'state.json'));
    check('supervisor alive wait increments consecutive counter', Number(st2.unhealthyConsecutiveCycles) === 1);
  } finally {
    killPid(sleeper.pid);
    await waitPidDead(sleeper.pid, 'sleeper cleanup').catch(() => {});
  }

  const lockPort = await freePort();
  const supLock = makeSupRoot('lock', { port: lockPort });
  const loop = track(spawn('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', SUPERVISOR, '-Root', supLock, '-PollSeconds', '1'], { stdio: 'pipe', windowsHide: true, env: { ...process.env, FUGU_B295_TEST_MODE: '1' } }));
  loop.stdout.on('data', () => {});
  loop.stderr.on('data', () => {});
  try {
    await waitFor(() => fs.existsSync(path.join(supLock, 'supervisor.lock')), 8000, 'supervisor loop lock');
    await sleep(900);
    const second = runSupervisor(supLock);
    check('supervisor single instance refused', second.status !== 0 && second.json && second.json.error === 'SUPERVISOR_ALREADY_RUNNING', `status=${second.status}`);
  } finally {
    killPid(loop.pid);
    await sleep(500);
  }
}

// ---------- install-task fixtures (independent git repo copy) ----------
const TMPPREPO = path.join(ROOT, 'trepo-main');
const TMP_SCRIPTS = path.join(TMPPREPO, 'distribution', 'scripts');
{
  fs.mkdirSync(path.join(TMP_SCRIPTS, 'lib'), { recursive: true });
  const copyFile = (src, dst) => {
    fs.mkdirSync(path.dirname(dst), { recursive: true });
    fs.copyFileSync(src, dst);
  };
  copyFile(INSTALLER, path.join(TMP_SCRIPTS, 'install-verify-worker-task.ps1'));
  copyFile(SUPERVISOR, path.join(TMP_SCRIPTS, 'verify-proposal-worker-supervisor.ps1'));
  copyFile(OPS, path.join(TMP_SCRIPTS, 'lib', 'proposal-worker-ops.ps1'));
  copyFile(INFRA, path.join(TMP_SCRIPTS, 'lib', 'infra-common.ps1'));
  copyFile(path.join(__dirname, 'lib', 'asset-registry.json'), path.join(TMP_SCRIPTS, 'lib', 'asset-registry.json'));
  copyFile(path.join(__dirname, 'fugu-env.ps1'), path.join(TMP_SCRIPTS, 'fugu-env.ps1'));
  const gitInit = spawnSync('git', ['init', '-q', TMPPREPO], { encoding: 'utf8' });
  check('install fixture git init', gitInit.status === 0);
  runGit(TMPPREPO, ['config', 'user.email', 'b295@example.invalid']);
  runGit(TMPPREPO, ['config', 'user.name', 'B295 Fixture']);
  const addRes = runGit(TMPPREPO, ['add', '-A']);
  const commitRes = runGit(TMPPREPO, ['commit', '-qm', 'b295 fixture']);
  check('install fixture git commit', addRes.status === 0 && commitRes.status === 0);
}
const WTREPO = path.join(ROOT, 'trepo-wt');
let worktreeCreated = false;
{
  const wtRes = runGit(TMPPREPO, ['worktree', 'add', WTREPO, 'HEAD']);
  worktreeCreated = wtRes.status === 0 && fs.existsSync(path.join(WTREPO, 'distribution', 'scripts', 'install-verify-worker-task.ps1'));
  check('install fixture git worktree add', worktreeCreated, worktreeCreated ? '' : String(wtRes.stderr || '').slice(0, 200));
}

const STUB_DIR = path.join(ROOT, 'stub');
fs.mkdirSync(STUB_DIR, { recursive: true });
const STUB_STATE = path.join(ROOT, 'stub-state.json');
const STUB_LOG = path.join(ROOT, 'stub-log.jsonl');
writeJson(STUB_STATE, { tasks: {} });
fs.writeFileSync(STUB_LOG, '', 'utf8');
const STUB_PS1 = path.join(STUB_DIR, 'stub-schtasks.ps1');
{
  const deniedWordExpr = "(([char]0x62D2).ToString() + ([char]0x5426).ToString())";
  const accessWordExpr = "(([char]0x30A2).ToString() + ([char]0x30AF).ToString() + ([char]0x30BB).ToString() + ([char]0x30B9).ToString())";
  const stubLines = [
    '$ErrorActionPreference = "Stop"',
    'try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false } catch {}',
    '$A = @($args)',
    '$log = $env:FUGU_B295_STUB_LOG',
    "if (-not [string]::IsNullOrWhiteSpace($log)) { [System.IO.File]::AppendAllText($log, (($A -join '|') + \"`n\"), (New-Object System.Text.UTF8Encoding $false)) }",
    'function Read-StubState {',
    '  $p = $env:FUGU_B295_TASK_STUB_STATE',
    "  if (Test-Path -LiteralPath $p -PathType Leaf) { $raw = [System.IO.File]::ReadAllText($p, [System.Text.Encoding]::UTF8); if (-not [string]::IsNullOrWhiteSpace($raw)) { return ($raw | ConvertFrom-Json) } }",
    '  return [pscustomobject]@{ tasks = [pscustomobject]@{} }',
    '}',
    'function Save-StubState($s) {',
    '  $p = $env:FUGU_B295_TASK_STUB_STATE',
    '  $json = $s | ConvertTo-Json -Depth 10',
    '  [System.IO.File]::WriteAllText($p, $json, (New-Object System.Text.UTF8Encoding $false))',
    '}',
    'function Get-ArgValue($flag) { for ($i = 0; $i -lt $A.Count; $i++) { if ($A[$i] -eq $flag -and ($i + 1) -lt $A.Count) { return [string]$A[$i + 1] } } return "" }',
    "$cmd = $(if ($A.Count -gt 0) { [string]$A[0] } else { '' })",
    '$name = Get-ArgValue "/TN"',
    '$state = Read-StubState',
    'function Get-TaskProp($n) { if ($null -eq $state.tasks) { return $null }; return $state.tasks.PSObject.Properties[$n] }',
    "if ($cmd -eq '/Create') {",
    "  if ($env:FUGU_B295_STUB_FORCE_DENIED -eq '1') { [Console]::Error.WriteLine(" + accessWordExpr + " + ' ' + " + deniedWordExpr + "); exit 1 }",
    '  $xmlPath = Get-ArgValue "/XML"',
    '  $xml = [System.IO.File]::ReadAllText($xmlPath)',
    "  $entry = [pscustomobject]@{ xml = $xml; state = 'Ready'; taskPath = '\\'; lastRunTime = $null; lastTaskResult = $null }",
    '  $existing = Get-TaskProp $name',
    '  if ($null -ne $existing) { $existing.Value = $entry } else { $state.tasks | Add-Member -NotePropertyName $name -NotePropertyValue $entry }',
    '  Save-StubState $state',
    '  exit 0',
    '}',
    "if ($cmd -eq '/Run') {",
    '  $prop = Get-TaskProp $name',
    "  if ($null -ne $prop) { $prop.Value.state = 'Running'; $prop.Value.lastRunTime = [System.DateTime]::UtcNow.ToString('o'); Save-StubState $state; exit 0 }",
    "  [Console]::Error.WriteLine('ERROR: task not found'); exit 1",
    '}',
    "if ($cmd -eq '/Delete') {",
    '  $prop2 = Get-TaskProp $name',
    "  if ($null -ne $prop2) { $state.tasks.PSObject.Properties.Remove($name); Save-StubState $state; exit 0 }",
    "  [Console]::Error.WriteLine('ERROR: task not found'); exit 1",
    '}',
    "[Console]::Error.WriteLine('unsupported stub command')",
    'exit 9',
  ];
  fs.writeFileSync(STUB_PS1, stubLines.join('\n'), 'utf8');
}
function runInstall(scriptPath, args, envExtra = {}) {
  return runScript(scriptPath, args, {
    FUGU_B295_TEST_MODE: '1',
    FUGU_B295_TASK_STUB_STATE: STUB_STATE,
    FUGU_B295_STUB_LOG: STUB_LOG,
    FUGU_B295_STUB_FORCE_DENIED: '',
    ...envExtra,
  });
}
function readStubTasks() {
  const st = readJson(STUB_STATE);
  return st && st.tasks ? st.tasks : {};
}

{
  const installRoot = path.join(ROOT, 'install-shared-&-root');
  const mainInstaller = path.join(TMP_SCRIPTS, 'install-verify-worker-task.ps1');
  const taskName = 'FuguVerifyWorkerTestB295';
  const reg = runInstall(mainInstaller, ['-Root', installRoot, '-TaskName', taskName, '-Register', '-SchtasksExe', STUB_PS1]);
  check('install Register via stub ok', reg.status === 0 && reg.json && reg.json.registered === true && reg.json.executionTimeLimit === 'PT0S' && reg.json.multipleInstances === 'IgnoreNew' && reg.json.runLevel === 'Limited' && reg.json.worktreePathDetected === false, `status=${reg.status} out=${reg.stdout.slice(0, 300)}`);
  const tasksAfterReg = readStubTasks();
  const storedXml = tasksAfterReg[taskName] && tasksAfterReg[taskName].xml ? String(tasksAfterReg[taskName].xml) : '';
  check('install stub XML settings', storedXml.includes('<Task version="1.2"') && storedXml.includes('<ExecutionTimeLimit>PT0S</ExecutionTimeLimit>') && storedXml.includes('<MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>') && storedXml.includes('<DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>') && storedXml.includes('<StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>') && storedXml.includes('<StartWhenAvailable>true</StartWhenAvailable>') && storedXml.includes('<Interval>PT1M</Interval>') && storedXml.includes('<Count>3</Count>'));
  check('install stub XML trigger/principal/action', storedXml.includes('<LogonTrigger>') && storedXml.includes('<InteractiveToken>') === false && storedXml.includes('InteractiveToken') && storedXml.includes('LeastPrivilege') && storedXml.includes('<Command>powershell.exe</Command>') && storedXml.includes('-WindowStyle Hidden') && storedXml.includes('verify-proposal-worker-supervisor.ps1') && storedXml.includes('-PollSeconds 15'));
  check('install stub XML escaping for ampersand root', storedXml.includes('install-shared-&amp;-root') && !storedXml.includes('install-shared-&-root'));
  const stubLogText = fs.existsSync(STUB_LOG) ? fs.readFileSync(STUB_LOG, 'utf8') : '';
  check('install schtasks array args recorded', stubLogText.includes('/Create') && stubLogText.includes('/XML') && stubLogText.includes('/F') && stubLogText.includes(taskName));

  const statusRun = runInstall(mainInstaller, ['-Root', installRoot, '-TaskName', taskName, '-Status']);
  check('install Status registered', statusRun.status === 0 && statusRun.json && statusRun.json.registered === true && statusRun.json.executionTimeLimit === 'PT0S' && statusRun.json.execute === 'powershell.exe' && String(statusRun.json.arguments || '').includes('-WindowStyle Hidden') && statusRun.json.worktreePathDetected === false);
  check('install Status battery fields', statusRun.json && statusRun.json.disallowStartIfOnBatteries === 'false' && statusRun.json.stopIfGoingOnBatteries === 'false' && statusRun.json.multipleInstances === 'IgnoreNew');

  const startRun = runInstall(mainInstaller, ['-Root', installRoot, '-TaskName', taskName, '-Start', '-SchtasksExe', STUB_PS1]);
  const tasksAfterStart = readStubTasks();
  check('install Start via stub ok', startRun.status === 0 && startRun.json && startRun.json.started === true && tasksAfterStart[taskName] && tasksAfterStart[taskName].state === 'Running');

  const task2 = 'FuguVerifyWorkerTestB295Two';
  const regStart = runInstall(mainInstaller, ['-Root', installRoot, '-TaskName', task2, '-Register', '-Start', '-SchtasksExe', STUB_PS1]);
  check('install Register+Start combo ok', regStart.status === 0 && regStart.json && regStart.json.registered === true && regStart.json.started === true);

  const noAction = runInstall(mainInstaller, ['-Root', installRoot, '-TaskName', taskName]);
  check('install no action refused', noAction.status === 2 && noAction.json && noAction.json.error === 'TASK_ACTION_REQUIRED');

  const deniedTask = 'FuguVerifyWorkerTestDenied';
  const denied = runInstall(mainInstaller, ['-Root', installRoot, '-TaskName', deniedTask, '-Register', '-SchtasksExe', STUB_PS1], { FUGU_B295_STUB_FORCE_DENIED: '1' });
  check('install access denied (Japanese stub) refused', denied.status === 2 && denied.json && denied.json.error === 'TASK_REGISTER_ACCESS_DENIED', `status=${denied.status} err=${denied.json && denied.json.error}`);
  check('install access denied task absent in stub', !readStubTasks()[deniedTask]);

  const unreg = runInstall(mainInstaller, ['-Root', installRoot, '-TaskName', task2, '-Unregister', '-SchtasksExe', STUB_PS1]);
  check('install Unregister via stub ok', unreg.status === 0 && unreg.json && unreg.json.unregistered === true && !readStubTasks()[task2]);
  const statusAfterUnreg = runInstall(mainInstaller, ['-Root', installRoot, '-TaskName', task2, '-Status']);
  check('install Status after unregister false', statusAfterUnreg.status === 0 && statusAfterUnreg.json && statusAfterUnreg.json.registered === false);

  const noTestMode = runInstall(mainInstaller, ['-Root', installRoot, '-TaskName', 'FuguVerifyWorkerTestNoTm', '-Register', '-SchtasksExe', STUB_PS1], { FUGU_B295_TEST_MODE: '' });
  check('install SchtasksExe without test mode refused', noTestMode.status === 2 && noTestMode.json && noTestMode.json.error === 'SCHTASKS_EXE_TEST_MODE_ONLY');

  if (worktreeCreated) {
    const wtInstaller = path.join(WTREPO, 'distribution', 'scripts', 'install-verify-worker-task.ps1');
    const wtTask = 'FuguVerifyWorkerTestWt';
    const wtReg = runInstall(wtInstaller, ['-Root', installRoot, '-TaskName', wtTask, '-Register', '-SchtasksExe', STUB_PS1]);
    check('install Register from worktree refused', wtReg.status === 2 && wtReg.json && wtReg.json.error === 'WORKTREE_SCRIPT_PATH_REFUSED', `status=${wtReg.status} err=${wtReg.json && wtReg.json.error}`);
    check('install worktree refused task absent in stub', !readStubTasks()[wtTask]);
    const wtStatus = runInstall(wtInstaller, ['-Root', installRoot, '-TaskName', wtTask, '-Status']);
    check('install Status from worktree shows detection', wtStatus.status === 0 && wtStatus.json && wtStatus.json.registered === false && wtStatus.json.worktreePathDetected === true);
  } else {
    check('install Register from worktree refused (worktree unavailable, skipped)', true);
    check('install Status from worktree shows detection (skipped)', true);
  }

  // Direct Test-FuguScriptPathIsWorktree checks on the copied main/wt layout.
  const wtHarnessLines = [
    '$ErrorActionPreference = "Stop"',
    '. __OPS_C__',
    '$results = [ordered]@{}',
    "$results.mainIsWorktree = Test-FuguScriptPathIsWorktree -Path '__MAIN_SCRIPTS__'",
    "$results.wtIsWorktree = Test-FuguScriptPathIsWorktree -Path '__WT_SCRIPTS__'",
    '$results.missingIsWorktree = Test-FuguScriptPathIsWorktree -Path $env:B295_MISSING_DIR',
    'Write-Host ([pscustomobject]$results | ConvertTo-Json -Depth 4 -Compress)',
  ];
  const wtHarnessPath = path.join(ROOT, 'worktree-harness.ps1');
  const wtOpsCopy = path.join(TMP_SCRIPTS, 'lib', 'proposal-worker-ops.ps1');
  const wtText = wtHarnessLines.join('\n')
    .replaceAll('__OPS_C__', psSingleQuote(wtOpsCopy))
    .replaceAll('__MAIN_SCRIPTS__', TMP_SCRIPTS.replace(/'/g, "''"))
    .replaceAll('__WT_SCRIPTS__', path.join(WTREPO, 'distribution', 'scripts').replace(/'/g, "''"));
  fs.writeFileSync(wtHarnessPath, wtText, 'utf8');
  const wtRun = runScript(wtHarnessPath, [], { B295_MISSING_DIR: path.join(ROOT, 'does-not-exist-b295') });
  check('worktree detection harness runs', wtRun.status === 0 && !!wtRun.json, `status=${wtRun.status}`);
  if (worktreeCreated) {
    check('worktree detection main is false', wtRun.json && wtRun.json.mainIsWorktree === false);
    check('worktree detection linked worktree is true', wtRun.json && wtRun.json.wtIsWorktree === true);
  } else {
    check('worktree detection main is false (wt skipped)', wtRun.json && wtRun.json.mainIsWorktree === false);
  }
  check('worktree detection missing dir fail-closed true', wtRun.json && wtRun.json.missingIsWorktree === true);
}

console.log(`\nB295 RESULT passed=${passed} failed=${failed}`);
process.exit(failed === 0 ? 0 : 1);
