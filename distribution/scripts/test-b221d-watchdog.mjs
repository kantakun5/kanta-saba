// B-221 Wave3 Lane W3-D (B-221d) Watchdog acceptance.
// Synthetic temp targets, ephemeral loopback ports, and short-lived mock
// processes only. Never touches slot-1, production, real services, or OS tasks.
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import net from 'node:net';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const WATCHDOG = path.join(__dirname, 'watchdog-prod.ps1');
const REGISTER = path.join(__dirname, 'register-user-tasks.ps1');
const TEMPLATE = path.join(__dirname, 'lib', 'watchdog-services.example.json');
const INFRA_PS1 = path.join(__dirname, 'lib', 'infra-common.ps1');
const LOCALAPPDATA = process.env.LOCALAPPDATA || 'C:\\Users\\12100f\\AppData\\Local';
const TEMP_PARENT = path.join(LOCALAPPDATA, 'Temp', 'opencode');
fs.mkdirSync(TEMP_PARENT, { recursive: true });
const ROOT = fs.mkdtempSync(path.join(TEMP_PARENT, 'fugu-b221d-'));
process.on('exit', () => {
  try { fs.rmSync(ROOT, { recursive: true, force: true }); } catch {}
});
const NODE_EXE = process.execPath;
const CANARY = 'WD-CANARY-SECRET-9f27b3d1-live';

let passed = 0;
let failed = 0;
function check(name, ok, detail = '') {
  if (ok) {
    passed++;
    console.log(`PASS ${name}`);
  } else {
    failed++;
    console.log(`FAIL ${name}${detail ? ` — ${detail}` : ''}`);
  }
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
  throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr.message}` : ''}`);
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
async function waitHttpOk(port, urlPath) {
  const r = await waitFor(async () => {
    try {
      const res = await httpGetJson(port, urlPath);
      return res.json && res.json.ok === true ? res : false;
    } catch {
      return false;
    }
  }, 8000, `http ok ${urlPath}`);
  return !!r;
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
  if (res.status !== 0) throw new Error(`psCimIdentity(${pid}) failed: ${res.stderr}`);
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
  // File stdio (not pipes): Watchdog-started mock grandchildren can inherit
  // stdio handles, which would keep a pipe-based spawnSync waiting forever.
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
      env: { ...process.env, FUGU_WD_FAKE_NOW_UTC: '', ...envExtra },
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
function runWatchdog(target, extraArgs = [], envExtra = {}) {
  return runScript(WATCHDOG, ['-Target', target, ...extraArgs], envExtra);
}
function svcById(result, id) {
  if (!result || !Array.isArray(result.services)) return null;
  return result.services.find((s) => s.id === id) || null;
}
function instanceIdFor(target) {
  const real = fs.realpathSync.native(target).replace(/\\/g, '/').replace(/\/+$/, '').toLowerCase();
  const leaf = path.basename(target).replace(/[^a-zA-Z0-9_-]/g, '').toLowerCase().slice(0, 24) || 'target';
  return `${leaf}-${sha256Text(real).slice(0, 16)}`;
}
function writeJsonFile(abs, obj) {
  fs.mkdirSync(path.dirname(abs), { recursive: true });
  fs.writeFileSync(abs, JSON.stringify(obj, null, 2) + '\n', 'utf8');
}
function readJsonFile(abs) {
  return JSON.parse(fs.readFileSync(abs, 'utf8'));
}
const FIX_DEP = 'a'.repeat(64);
const FIX_GEN = 'b'.repeat(64);
function makeTarget(label, opts = {}) {
  const dir = fs.mkdtempSync(path.join(ROOT, label + '-'));
  fs.mkdirSync(path.join(dir, '.fugu-infra'), { recursive: true });
  fs.mkdirSync(path.join(dir, 'controller'), { recursive: true });
  writeJsonFile(path.join(dir, '.fugu-infra', 'maintenance.lock.json'), { schemaVersion: 1, state: 'CLEAR', runId: 'fixture' });
  if (opts.managed === false) return dir;
  // MANAGED fixture: bootstrap + external HWM (COMMITTED) + desired ACTIVE + generation COMMITTED.
  const inst = instanceIdFor(dir);
  const backupRoot = path.join(dir, 'backup');
  const nowIso = new Date().toISOString();
  writeJsonFile(path.join(dir, '.fugu-infra', 'instance-bootstrap.json'), {
    schemaVersion: 1, instanceId: inst, controllerMode: 'local-only', controllerId: 'local-controller', backupRoot,
  });
  if (!opts.noHwm) {
    writeJsonFile(path.join(backupRoot, 'state', `${inst}-epoch-hwm.json`), {
      schemaVersion: 1, instanceId: inst, committedEpoch: 1, state: 'COMMITTED',
      reservedEpoch: null, reservedRunId: null, reservedAtUtc: null,
      lastCommittedRunId: 'fixture-run', lastCommittedAtUtc: nowIso,
      lastProofSha256: '0'.repeat(64), updatedAtUtc: nowIso,
    });
  }
  writeJsonFile(path.join(dir, 'controller', 'desired-state.json'), {
    deploymentId: FIX_DEP, controlEpoch: 1, desiredState: 'ACTIVE',
  });
  writeJsonFile(path.join(dir, '.fugu-infra', 'generation-state.json'), {
    schemaVersion: 1, instanceId: inst, state: 'COMMITTED', generationId: FIX_GEN,
    deploymentId: FIX_DEP, controlEpoch: 1, runId: 'fixture-run', updatedAtUtc: nowIso,
  });
  return dir;
}
function writeServices(target, services, extra = {}) {
  const cfg = {
    schemaVersion: 1,
    pollSeconds: 5,
    httpTimeoutMs: extra.httpTimeoutMs || 1200,
    circuit: extra.circuit || { windowSeconds: 600, maxRestarts: 3 },
    excludedServices: [{ id: 'FuguMapGateway' }, { id: 'BlockGenWorker' }],
    services,
  };
  writeJsonFile(path.join(target, '.fugu-infra', 'watchdog-services.json'), cfg);
  return cfg;
}
function writeState(target, servicesMap) {
  const state = {
    schemaVersion: 1,
    instanceId: instanceIdFor(target),
    updatedAtUtc: new Date().toISOString(),
    services: servicesMap,
  };
  writeJsonFile(path.join(target, '.fugu-infra', 'watchdog-state.json'), state);
  return state;
}
function readState(target) {
  return readJsonFile(path.join(target, '.fugu-infra', 'watchdog-state.json'));
}
function stateRecord(target, id) {
  const st = readState(target);
  return st.services ? st.services[id] : null;
}
function ownedRecord(serviceId, pid, extra = {}) {
  const ident = psCimIdentity(pid);
  return {
    serviceId,
    intentId: extra.intentId || ('intent-fixture-' + serviceId),
    intentState: 'OWNED_RUNNING',
    deploymentId: FIX_DEP,
    generationId: FIX_GEN,
    pid: Number(pid),
    processStartTimeUtc: ident.startTimeUtc,
    commandLineSha256: ident.sha256,
    replacingPid: null,
    failureCount: 0,
    windowStartUtc: new Date().toISOString(),
    circuitOpen: false,
    lastAttemptAtUtc: new Date().toISOString(),
    ...extra.overrides,
  };
}
function markerLines(file) {
  if (!fs.existsSync(file)) return [];
  return fs.readFileSync(file, 'utf8').split(/\r?\n/).filter((l) => l.trim().length > 0);
}

// ---------- mock scripts (written once under ROOT) ----------
const MOCK_SERVER = path.join(ROOT, 'mock-server.mjs');
const MOCK_SLEEPER = path.join(ROOT, 'mock-sleeper.mjs');
fs.writeFileSync(MOCK_SERVER, `
import fs from 'node:fs';
import http from 'node:http';
const args = {};
const argv = process.argv.slice(2);
for (let i = 0; i < argv.length; i += 2) { if (argv[i].startsWith('--')) args[argv[i].slice(2)] = argv[i + 1]; }
const port = Number(args.port || 0);
const mode = args.mode || 'ok';
const zeros = '0'.repeat(64);
if (args['state-path'] && args['snapshot-out']) {
  try { if (fs.existsSync(args['state-path'])) fs.copyFileSync(args['state-path'], args['snapshot-out']); } catch {}
}
const server = http.createServer((req, res) => {
  if (mode === 'hang') { setTimeout(() => {}, 60000); return; }
  const url = req.url || '/';
  const json = (code, obj) => { res.writeHead(code, { 'content-type': 'application/json' }); res.end(JSON.stringify(obj)); };
  if (url === '/health') {
    if (args.split) return json(404, { ok: false, code: 'NOT_FOUND' });
    if (mode === 'badstatus') return json(500, { ok: false });
    if (mode === 'slowbad') { if (args['hit-marker']) { try { fs.appendFileSync(args['hit-marker'], 'hit\\n'); } catch {} } setTimeout(() => json(200, { ok: false }), 10000); return; }
    if (mode === 'badhealth') return json(200, { ok: false });
    return json(200, { ok: true });
  }
  if (url === '/client/latest.json') return json(200, { version: 'synthetic' });
  if (url === '/v1/jukebox/audio/' + zeros) {
    if (args.split) return json(401, { ok: false, code: 'NO_TOKEN' });
    if (mode === 'badjukebox') return json(200, { code: 'WRONG' });
    return json(404, { ok: false, code: 'JUKEBOX_PATH_ISOLATED' });
  }
  if (url === '/v1/jukebox/audio/_probe') return json(400, { ok: false, code: 'BAD_HASH' });
  if (url === '/v1/token') return json(404, { ok: false, code: 'NOT_FOUND' });
  return json(404, { ok: false, code: 'NOT_FOUND' });
});
server.listen(port, '127.0.0.1', () => {
  if (args.marker) { try { fs.appendFileSync(args.marker, String(process.pid) + '\\n'); } catch {} }
});
setInterval(() => {}, 1000);
`, 'utf8');
fs.writeFileSync(MOCK_SLEEPER, `
import fs from 'node:fs';
import net from 'node:net';
const args = {};
const argv = process.argv.slice(2);
for (let i = 0; i < argv.length; i += 2) { if (argv[i].startsWith('--')) args[argv[i].slice(2)] = argv[i + 1]; }
if (args.marker) { try { fs.appendFileSync(args.marker, String(process.pid) + '\\n'); } catch {} }
if (args['state-path'] && args['snapshot-out']) {
  try { if (fs.existsSync(args['state-path'])) fs.copyFileSync(args['state-path'], args['snapshot-out']); } catch {}
}
if (args['listen-port']) {
  const srv = net.createServer(() => {});
  srv.listen(Number(args['listen-port']), '127.0.0.1');
}
setInterval(() => {}, 1000);
`, 'utf8');
function cmdNode(scriptAbs, args, target) {
  return { filePath: NODE_EXE, args: [scriptAbs, ...args], workingDirectory: target };
}
function startExternalServer(args) {
  const child = spawn(NODE_EXE, [MOCK_SERVER, ...args], { stdio: 'ignore', windowsHide: true });
  return child;
}
function startExternalSleeper(args) {
  const child = spawn(NODE_EXE, [MOCK_SLEEPER, ...args], { stdio: 'ignore', windowsHide: true });
  return child;
}
async function deadPid() {
  const child = startExternalSleeper([]);
  const pid = child.pid;
  await waitFor(() => pidAlive(pid), 5000, 'sleeper start');
  killPid(pid);
  await waitPidDead(pid, 'sleeper kill');
  return pid;
}

// ---------- static template / script checks ----------
{
  const templateText = fs.readFileSync(TEMPLATE, 'utf8');
  const tpl = JSON.parse(templateText);
  const excludedIds = (tpl.excludedServices || []).map((e) => (typeof e === 'string' ? e : e.id));
  check('static template excludes FuguMapGateway+BlockGenWorker', excludedIds.includes('FuguMapGateway') && excludedIds.includes('BlockGenWorker'));
  const svcIds = (tpl.services || []).map((s) => s.id);
  check('static template has no excluded service entries', !svcIds.includes('FuguMapGateway') && !svcIds.includes('BlockGenWorker'));
  const kinds = new Set((tpl.services || []).map((s) => s.kind));
  check('static template kinds paper/media/proposal/site/playit/tunnel', ['paper', 'media-gateway', 'proposal-worker', 'patchnotes-site', 'playit', 'tunnel'].every((k) => kinds.has(k)), [...kinds].join(','));
  const cf = (tpl.services || []).find((s) => s.id === 'cloudflared');
  check('static template cloudflared monitor-only no autoRestart', !!cf && cf.autoRestart === false && cf.monitorOnly === true);
  const playit = (tpl.services || []).find((s) => s.id === 'playit');
  const playitArgs = playit && playit.command ? (playit.command.args || []) : [];
  check('static template playit --secret-path gated', !!playit && !!playit.requiredSecretPath && playitArgs.includes('--secret-path') && playitArgs[playitArgs.indexOf('--secret-path') + 1] === playit.requiredSecretPath);
  const proposalTpl = (tpl.services || []).find((s) => s.id === 'proposal-worker');
  const proposalArgs = proposalTpl && proposalTpl.command ? (proposalTpl.command.args || []) : [];
  check('static template proposal real jar+args', !!proposalTpl && proposalArgs.join(' ').includes('FuguEconomyProposalWorker.jar') && proposalArgs.includes('--jev-key-file') && proposalArgs.includes('--secret-file') && proposalArgs.includes('--port') && proposalArgs[proposalArgs.indexOf('--port') + 1] === '8788');
  const mediaTpl = (tpl.services || []).find((s) => s.id === 'media-gateway');
  const mediaArgs = mediaTpl && mediaTpl.command ? (mediaTpl.command.args || []) : [];
  check('static template media --production + env requirement', !!mediaTpl && mediaArgs.includes('--production') && !!mediaTpl.command.environment && mediaTpl.command.environment.FUGU_REQUIRE_PRODUCTION === '1');
  check('static template java via JAVA_HOME token', !!mediaTpl && String(mediaTpl.command.filePath).startsWith('{{JAVA_HOME}}') && !!proposalTpl && String(proposalTpl.command.filePath).startsWith('{{JAVA_HOME}}'));
  check('static template playit WinGet layout path', !!playit && String(playit.command.filePath).includes('WinGet\\Packages\\DevelopedMethods.playit'));
  const siteTpl = (tpl.services || []).find((s) => s.id === 'patchnotes-site');
  const siteArgs = siteTpl && siteTpl.command ? (siteTpl.command.args || []) : [];
  check('static template site serve.ps1 via REPO_ROOT token', !!siteTpl && siteArgs.join(' ').includes('{{REPO_ROOT}}') && siteArgs.join(' ').includes('patchnotes-site\\scripts\\serve.ps1'));
  check('static template runtime copy notes documented', Array.isArray(tpl._runtimeCopyNotes) && tpl._runtimeCopyNotes.length >= 3);
  check('static template has no interactive command tokens', !/"pause"|Read-Host/.test(templateText));

  const wdText = fs.readFileSync(WATCHDOG, 'utf8');
  check('static watchdog no interactive prompt token', !/Read-Host/.test(wdText));
  check('static watchdog no bare pause command line', !/^[ \t]*pause\b/m.test(wdText));
  const stopLines = wdText.split(/\r?\n/).filter((l) => l.includes('Stop-Process'));
  check('static watchdog Stop-Process only targeted by Id', stopLines.length >= 1 && stopLines.every((l) => l.includes('-Id')), stopLines.join(' | '));
  check('static watchdog Start-Process -PassThru', /Start-Process[^\r\n]*-PassThru/.test(wdText));
  check('static watchdog session.lock exclusive open contract', wdText.includes('session.lock') && wdText.includes('[System.IO.FileShare]::None') && wdText.includes('[System.IO.FileMode]::Open'));
  check('static watchdog short-window op.lock functions', wdText.includes('Enter-FuguOpLock') && wdText.includes('Release-FuguOpLock'));
  check('static watchdog local health codes present', wdText.includes('JUKEBOX_PATH_ISOLATED') && wdText.includes('BAD_HASH') && wdText.includes('NO_TOKEN'));
  check('static watchdog excluded hard list', wdText.includes('FuguMapGateway') && wdText.includes('BlockGenWorker'));
  check('static watchdog atomic state persist via infra helper', wdText.includes('Write-FuguJsonAtomicReplace') && wdText.includes('watchdogState'));

  const regText = fs.readFileSync(REGISTER, 'utf8');
  check('static register DryRun ONLOGON LIMITED watchdog', regText.includes('-DryRun') && regText.includes('ONLOGON') && regText.includes('LIMITED') && regText.includes('watchdog-prod.ps1'));
  check('static register never invokes schtasks', !/schtasks/i.test(regText));
}

// ---------- target refusal ----------
{
  const slot1 = 'C:\\Users\\12100f\\Desktop\\26.2';
  const slot1State = path.join(slot1, '.fugu-infra', 'watchdog-state.json');
  const beforeExists = fs.existsSync(slot1State);
  const beforeMtime = beforeExists ? fs.statSync(slot1State).mtimeMs : null;
  const r1 = runWatchdog(slot1, ['-Once']);
  check('slot-1 refused exit!=0', r1.status !== 0 && /VERIFY_SLOT_1_PROTECTED|TARGET_REFUSED/.test(r1.stdout + r1.stderr), `status=${r1.status} out=${r1.stdout}`);
  const afterExists = fs.existsSync(slot1State);
  const afterMtime = afterExists ? fs.statSync(slot1State).mtimeMs : null;
  check('slot-1 watchdog-state untouched', beforeExists === afterExists && beforeMtime === afterMtime);

  const r2 = runWatchdog('C:\\Users\\12100f\\Desktop\\26.2 - COPYTEST', ['-Once']);
  check('production-like refused without -AllowProduction', r2.status !== 0 && /PRODUCTION_PROTECTED/.test(r2.stdout + r2.stderr), `status=${r2.status} out=${r2.stdout}`);

  const r3 = runWatchdog('C:\\fugu-b221d-nonexistent-xyz', ['-Once']);
  check('unknown target class refused', r3.status !== 0 && /UNKNOWN_REFUSED|TARGET_REFUSED/.test(r3.stdout + r3.stderr), `status=${r3.status} out=${r3.stdout}`);
}

// ---------- real start, intent-before-start, adopt, restart, canary ----------
{
  const target = makeTarget('start');
  const port = await freePort();
  const marker = path.join(target, 'mock-marker.txt');
  const snapshot = path.join(target, 'snapshot-state.json');
  const statePath = path.join(target, '.fugu-infra', 'watchdog-state.json');
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker, '--state-path', statePath, '--snapshot-out', snapshot, '--canary', CANARY], target),
  }]);
  const run1 = runWatchdog(target, ['-Once']);
  const s1 = svcById(run1.json, 'media-gateway');
  check('real start: action STARTED', !!s1 && s1.action === 'STARTED' && run1.status === 0, JSON.stringify(run1.json));
  const rec1 = stateRecord(target, 'media-gateway');
  check('real start: owner persisted OWNED_RUNNING', !!rec1 && rec1.intentState === 'OWNED_RUNNING' && Number(rec1.pid) === Number(s1.ownerPid) && /^[0-9a-f]{64}$/.test(rec1.commandLineSha256 || '') && !!rec1.intentId);
  check('real start: budget persisted count=1 window present circuit closed', !!rec1 && rec1.failureCount === 1 && !!rec1.windowStartUtc && rec1.circuitOpen === false, JSON.stringify(rec1));
  const snap = fs.existsSync(snapshot) ? readJsonFile(snapshot) : null;
  const snapRec = snap && snap.services ? snap.services['media-gateway'] : null;
  check('intent-before-start: mock startup snapshot shows recorded intent', !!snapRec && snapRec.intentState === 'START_INTENT_RECORDED' && snapRec.intentId === rec1.intentId && (snapRec.pid === null || snapRec.pid === undefined), JSON.stringify(snapRec));
  check('real start: canary absent from output/state/notify', !(run1.stdout + run1.stderr).includes(CANARY) && !fs.readFileSync(statePath, 'utf8').includes(CANARY) && !fs.readFileSync(path.join(target, '.fugu-infra', 'watchdog-notifications.jsonl'), 'utf8').includes(CANARY));
  const pid1 = Number(rec1.pid);
  check('real start: mock alive and health ok', pidAlive(pid1) && !!(await waitHttpOk(port, '/health')));
  const lines1 = markerLines(marker);
  check('real start: single launch marker', lines1.length === 1 && Number(lines1[0]) === pid1, lines1.join(','));

  const run2 = runWatchdog(target, ['-Once']);
  const s2 = svcById(run2.json, 'media-gateway');
  check('adopt after watchdog restart: NORMAL adopted same pid no new launch', !!s2 && s2.classification === 'NORMAL' && s2.detailCode === 'ADOPTED_3_POINT_MATCH' && Number(s2.ownerPid) === pid1 && markerLines(marker).length === 1, JSON.stringify(s2));

  killPid(pid1);
  await waitPidDead(pid1, 'mock gateway kill');
  const run3 = runWatchdog(target, ['-Once']);
  const s3 = svcById(run3.json, 'media-gateway');
  const rec3 = stateRecord(target, 'media-gateway');
  check('restart after owned death: STARTED new pid budget=2 new intent', !!s3 && s3.action === 'STARTED' && Number(s3.ownerPid) !== pid1 && !!rec3 && rec3.failureCount === 2 && rec3.intentId !== rec1.intentId, JSON.stringify(s3));
  check('restart: new mock healthy', pidAlive(Number(rec3.pid)) && !!(await waitHttpOk(port, '/health')));
  killPid(Number(rec3.pid));
  await waitPidDead(Number(rec3.pid), 'mock gateway cleanup');
}

// ---------- circuit carry-over + window expiry ----------
{
  const target = makeTarget('circuit');
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  const dp = await deadPid();
  const base = new Date();
  writeState(target, {
    'media-gateway': {
      serviceId: 'media-gateway', intentId: 'intent-circuit-fixture', intentState: 'OWNED_RUNNING',
      deploymentId: FIX_DEP, generationId: FIX_GEN, pid: dp, processStartTimeUtc: new Date(base.getTime() - 60000).toISOString(),
      commandLineSha256: '0'.repeat(64), replacingPid: null, failureCount: 3,
      windowStartUtc: new Date(base.getTime() - 10000).toISOString(), circuitOpen: true,
      lastAttemptAtUtc: base.toISOString(),
    },
  });
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SLEEPER, ['--marker', marker, '--listen-port', String(port)], target),
  }], { circuit: { windowSeconds: 600, maxRestarts: 3 } });
  const runOpen = runWatchdog(target, ['-Once'], { FUGU_WD_FAKE_NOW_UTC: base.toISOString(), FUGU_WD_TEST_MODE: '1' });
  const so = svcById(runOpen.json, 'media-gateway');
  check('circuit: CIRCUIT_OPEN carried over after watchdog restart, no start', !!so && so.classification === 'CIRCUIT_OPEN' && so.action === 'NONE' && so.restartAttempted === false && markerLines(marker).length === 0, JSON.stringify(so));

  const later = new Date(base.getTime() + 700000);
  const runExpired = runWatchdog(target, ['-Once'], { FUGU_WD_FAKE_NOW_UTC: later.toISOString(), FUGU_WD_TEST_MODE: '1' });
  const se = svcById(runExpired.json, 'media-gateway');
  const recE = stateRecord(target, 'media-gateway');
  check('circuit: expired window allows restart with reset budget', !!se && se.action === 'STARTED' && !!recE && recE.failureCount === 1 && pidAlive(Number(recE.pid)), JSON.stringify(se));
  if (recE && recE.pid) { killPid(Number(recE.pid)); await waitPidDead(Number(recE.pid), 'circuit cleanup'); }
}

// ---------- UNOWNED_PROCESS (no record / 3-point mismatch) + intent pending ----------
{
  const target = makeTarget('unowned');
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker], target),
  }]);
  const ext = startExternalServer(['--port', String(port), '--mode', 'ok']);
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'external mock listen');
    const run = runWatchdog(target, ['-Once']);
    const s = svcById(run.json, 'media-gateway');
    check('unowned no-record listening: UNOWNED_PROCESS no action', !!s && s.classification === 'UNOWNED_PROCESS' && s.action === 'NONE' && s.restartAttempted === false, JSON.stringify(s));
    check('unowned no-record: watchdog did not start second process', markerLines(marker).length === 0);
    check('unowned no-record: original process untouched healthy', !!(await waitHttpOk(port, '/health')));
  } finally {
    killPid(ext.pid);
    await waitPidDead(ext.pid, 'unowned external cleanup').catch(() => {});
  }
}
{
  const target = makeTarget('mismatch');
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker], target),
  }]);
  const ext = startExternalServer(['--port', String(port), '--mode', 'ok']);
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'mismatch mock listen');
    const rec = ownedRecord('media-gateway', ext.pid, { overrides: { commandLineSha256: 'f'.repeat(64) } });
    writeState(target, { 'media-gateway': rec });
    const run = runWatchdog(target, ['-Once']);
    const s = svcById(run.json, 'media-gateway');
    check('unowned 3-point mismatch: UNOWNED_PROCESS no stop/start', !!s && s.classification === 'UNOWNED_PROCESS' && s.action === 'NONE' && s.restartAttempted === false && markerLines(marker).length === 0, JSON.stringify(s));
    check('unowned mismatch: original process still healthy', !!(await waitHttpOk(port, '/health')));
  } finally {
    killPid(ext.pid);
    await waitPidDead(ext.pid, 'mismatch cleanup').catch(() => {});
  }
}
{
  const target = makeTarget('intent');
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker], target),
  }]);
  const ext = startExternalServer(['--port', String(port), '--mode', 'ok']);
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'intent mock listen');
    writeState(target, {
      'media-gateway': {
        serviceId: 'media-gateway', intentId: 'intent-pending-fixture', intentState: 'START_INTENT_RECORDED',
        deploymentId: FIX_DEP, generationId: FIX_GEN, pid: null, processStartTimeUtc: '', commandLineSha256: '',
        replacingPid: null, failureCount: 1, windowStartUtc: new Date().toISOString(), circuitOpen: false,
        lastAttemptAtUtc: new Date().toISOString(),
      },
    });
    const run = runWatchdog(target, ['-Once']);
    const s = svcById(run.json, 'media-gateway');
    check('intent pending unresolved: preserved no action', !!s && s.classification === 'START_INTENT_PENDING' && s.action === 'NONE' && markerLines(marker).length === 0, JSON.stringify(s));
    check('intent pending: original process untouched', !!(await waitHttpOk(port, '/health')));
  } finally {
    killPid(ext.pid);
    await waitPidDead(ext.pid, 'intent cleanup').catch(() => {});
  }
}

// ---------- 4-state separation with DryRun decisions ----------
{
  // local fault (definitive bad health)
  const target = makeTarget('localfault');
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  const ext = startExternalServer(['--port', String(port), '--mode', 'badhealth']);
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'badhealth listen');
    writeState(target, { 'media-gateway': ownedRecord('media-gateway', ext.pid) });
    writeServices(target, [{
      id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker], target),
    }]);
    const run = runWatchdog(target, ['-Once', '-DryRun']);
    const s = svcById(run.json, 'media-gateway');
    check('local fault: LOCAL_FAULT WOULD_RESTART in DryRun, no launch', !!s && s.classification === 'LOCAL_FAULT' && s.action === 'WOULD_RESTART' && s.local === 'FAULT' && s.restartAttempted === false && markerLines(marker).length === 0, JSON.stringify(s));
  } finally {
    killPid(ext.pid);
    await waitPidDead(ext.pid, 'localfault cleanup').catch(() => {});
  }
}
{
  // dependency fault blocks dependent restart
  const target = makeTarget('depfault');
  const port = await freePort();
  const paperPort = await freePort();
  const ext = startExternalServer(['--port', String(port), '--mode', 'ok']);
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'dep media listen');
    const dp = await deadPid();
    const paperRec = {
      serviceId: 'paper', intentId: 'intent-paper-dead', intentState: 'OWNED_RUNNING',
      deploymentId: FIX_DEP, generationId: FIX_GEN, pid: dp, processStartTimeUtc: new Date().toISOString(),
      commandLineSha256: '1'.repeat(64), replacingPid: null, failureCount: 1,
      windowStartUtc: new Date().toISOString(), circuitOpen: false, lastAttemptAtUtc: new Date().toISOString(),
    };
    writeState(target, {
      paper: paperRec,
      'media-gateway': ownedRecord('media-gateway', ext.pid),
    });
    writeServices(target, [
      {
        id: 'paper', kind: 'paper', port: paperPort, autoRestart: true, dependsOn: [], externalDependsOn: [],
        command: cmdNode(MOCK_SLEEPER, ['--marker', path.join(target, 'paper-marker.txt')], target),
      },
      {
        id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: ['paper'], externalDependsOn: [],
        command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok'], target),
      },
    ]);
    const run = runWatchdog(target, ['-Once', '-DryRun']);
    const s = svcById(run.json, 'media-gateway');
    check('dependency fault: dependent DEPENDENCY_FAULT no restart', !!s && s.classification === 'DEPENDENCY_FAULT' && s.action === 'NONE' && s.dependency === 'FAULT', JSON.stringify(s));
    const sp = svcById(run.json, 'paper');
    check('dependency target itself dead-eligible', !!sp && sp.survival === 'DEAD_CONFIRMED', JSON.stringify(sp));
  } finally {
    killPid(ext.pid);
    await waitPidDead(ext.pid, 'depfault cleanup').catch(() => {});
  }
}
{
  // external unknown blocks restart (tunnel dep dead, local healthy)
  const target = makeTarget('extunknown');
  const port = await freePort();
  const ext = startExternalServer(['--port', String(port), '--mode', 'ok']);
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'ext media listen');
    const dp = await deadPid();
    writeState(target, {
      playit: {
        serviceId: 'playit', intentId: 'intent-playit-dead', intentState: 'OWNED_RUNNING',
        deploymentId: FIX_DEP, generationId: FIX_GEN, pid: dp, processStartTimeUtc: new Date().toISOString(),
        commandLineSha256: '2'.repeat(64), replacingPid: null, failureCount: 1,
        windowStartUtc: new Date().toISOString(), circuitOpen: false, lastAttemptAtUtc: new Date().toISOString(),
      },
      'media-gateway': ownedRecord('media-gateway', ext.pid),
    });
    writeServices(target, [
      {
        id: 'playit', kind: 'playit', port: null, autoRestart: true, dependsOn: [], externalDependsOn: [],
        command: cmdNode(MOCK_SLEEPER, ['--marker', path.join(target, 'playit-marker.txt')], target),
      },
      {
        id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: ['playit'],
        command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok'], target),
      },
    ]);
    const run = runWatchdog(target, ['-Once', '-DryRun']);
    const s = svcById(run.json, 'media-gateway');
    check('external unknown: EXTERNAL_UNKNOWN no restart despite healthy local', !!s && s.classification === 'EXTERNAL_UNKNOWN' && s.action === 'NONE' && (s.external === 'UNKNOWN' || s.external === 'FAULT'), JSON.stringify(s));
  } finally {
    killPid(ext.pid);
    await waitPidDead(ext.pid, 'extunknown cleanup').catch(() => {});
  }
}
{
  // unknown observation (HTTP timeout) blocks restart
  const target = makeTarget('unknownobs');
  const port = await freePort();
  const ext = startExternalServer(['--port', String(port), '--mode', 'hang']);
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'hang listen');
    writeState(target, { 'media-gateway': ownedRecord('media-gateway', ext.pid) });
    writeServices(target, [{
      id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok'], target),
    }]);
    const run = runWatchdog(target, ['-Once', '-DryRun', '-HttpTimeoutMs', '300']);
    const s = svcById(run.json, 'media-gateway');
    check('unknown observation: timeout UNKNOWN_OBSERVATION no restart', !!s && s.classification === 'UNKNOWN_OBSERVATION' && s.action === 'NONE' && s.local === 'UNKNOWN', JSON.stringify(s));
  } finally {
    killPid(ext.pid);
    await waitPidDead(ext.pid, 'unknownobs cleanup').catch(() => {});
  }
}
{
  // dedicated split listener checks (only when configured)
  const target = makeTarget('split');
  const port = await freePort();
  const splitPort = await freePort();
  const ext = startExternalServer(['--port', String(port), '--mode', 'ok']);
  let split = startExternalServer(['--port', String(splitPort), '--split', '1']);
  try {
    await waitFor(async () => (await tcpConnectable(port) && (await tcpConnectable(splitPort))), 8000, 'split listen');
    writeState(target, { 'media-gateway': ownedRecord('media-gateway', ext.pid) });
    writeServices(target, [{
      id: 'media-gateway', kind: 'media-gateway', port, jukeboxSplitPort: splitPort, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--jukebox-port', String(splitPort), '--jukebox-root', path.join(target, 'jukebox-root')], target),
    }]);
    const runOk = runWatchdog(target, ['-Once', '-DryRun']);
    const sOk = svcById(runOk.json, 'media-gateway');
    check('split listener healthy: NORMAL', !!sOk && sOk.classification === 'NORMAL' && sOk.local === 'HEALTHY', JSON.stringify(sOk));
    killPid(split.pid);
    await waitPidDead(split.pid, 'split kill');
    split = startExternalServer(['--port', String(splitPort), '--mode', 'ok']);
    await waitFor(async () => (await tcpConnectable(splitPort)), 6000, 'split bad listen');
    const runBad = runWatchdog(target, ['-Once', '-DryRun']);
    const sBad = svcById(runBad.json, 'media-gateway');
    check('split listener wrong codes: LOCAL_FAULT', !!sBad && sBad.classification === 'LOCAL_FAULT' && sBad.local === 'FAULT', JSON.stringify(sBad));
  } finally {
    killPid(ext.pid);
    if (split) killPid(split.pid);
    await waitPidDead(ext.pid, 'split cleanup').catch(() => {});
  }
}

// ---------- Paper session.lock ----------
function startSessionLockHolder(lockPath) {
  const cmd = `$fs=New-Object System.IO.FileStream(${psSingleQuote(lockPath)},[System.IO.FileMode]::Open,[System.IO.FileAccess]::ReadWrite,[System.IO.FileShare]::None); Start-Sleep -Seconds 90; $fs.Dispose()`;
  return spawn('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', cmd], { stdio: 'ignore', windowsHide: true });
}
{
  const target = makeTarget('paperlock');
  const port = await freePort();
  const levelDir = path.join(target, 'world');
  fs.mkdirSync(levelDir, { recursive: true });
  const lockPath = path.join(levelDir, 'session.lock');
  fs.writeFileSync(lockPath, '');
  writeServices(target, [{
    id: 'paper', kind: 'paper', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SLEEPER, ['--listen-port', String(port)], target),
  }]);
  const listener = startExternalSleeper(['--listen-port', String(port)]);
  let holder = null;
  let sleeper2 = null;
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'paper listener');
    writeState(target, { paper: ownedRecord('paper', listener.pid) });
    holder = startSessionLockHolder(lockPath);
    await sleep(1200);
    const runHeld = runWatchdog(target, ['-Once', '-DryRun']);
    const sHeld = svcById(runHeld.json, 'paper');
    check('paper session.lock held + TCP: NORMAL local HEALTHY', !!sHeld && sHeld.classification === 'NORMAL' && sHeld.local === 'HEALTHY', JSON.stringify(sHeld));

    killPid(holder.pid);
    holder = null;
    await sleep(800);
    const runFree = runWatchdog(target, ['-Once', '-DryRun']);
    const sFree = svcById(runFree.json, 'paper');
    check('paper session.lock free + TCP: LOCAL_FAULT', !!sFree && sFree.classification === 'LOCAL_FAULT' && sFree.local === 'FAULT' && sFree.action === 'WOULD_RESTART', JSON.stringify(sFree));

    // lock held but TCP closed, owned sleeper without listener
    killPid(listener.pid);
    await waitPidDead(listener.pid, 'paper listener kill');
    sleeper2 = startExternalSleeper([]);
    await waitFor(() => pidAlive(sleeper2.pid), 5000, 'paper sleeper2');
    writeState(target, { paper: ownedRecord('paper', sleeper2.pid) });
    holder = startSessionLockHolder(lockPath);
    await sleep(1200);
    const runStarting = runWatchdog(target, ['-Once', '-DryRun']);
    const sStarting = svcById(runStarting.json, 'paper');
    check('paper lock held + TCP closed: UNKNOWN no restart', !!sStarting && sStarting.classification === 'UNKNOWN_OBSERVATION' && sStarting.action === 'NONE' && sStarting.local === 'UNKNOWN', JSON.stringify(sStarting));
  } finally {
    if (holder) killPid(holder.pid);
    killPid(listener.pid);
    if (sleeper2) killPid(sleeper2.pid);
  }
}

// ---------- :8780 down must not misfire cloudflared ----------
{
  const target = makeTarget('cfonly');
  const sitePort = await freePort();
  const siteMarker = path.join(target, 'site-marker.txt');
  const cfMarker = path.join(target, 'cf-marker.txt');
  writeServices(target, [
    {
      id: 'patchnotes-site', kind: 'patchnotes-site', port: sitePort, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SERVER, ['--port', String(sitePort), '--mode', 'ok', '--marker', siteMarker], target),
    },
    {
      id: 'cloudflared', kind: 'tunnel', port: null, autoRestart: true, dependsOn: ['patchnotes-site'], externalDependsOn: [],
      command: cmdNode(MOCK_SLEEPER, ['--marker', cfMarker], target),
    },
  ]);
  const run1 = runWatchdog(target, ['-Once']);
  const siteRec1 = stateRecord(target, 'patchnotes-site');
  // Same-cycle snapshot: the site was absent at cycle start, so cloudflared
  // is dependency-blocked this cycle and starts on the next cycle.
  const run1b = runWatchdog(target, ['-Once']);
  const cf1 = svcById(run1b.json, 'cloudflared');
  const cfRec1 = stateRecord(target, 'cloudflared');
  check('cloudflared setup: owned sleeper started', !!cf1 && cf1.action === 'STARTED' && !!cfRec1 && pidAlive(Number(cfRec1.pid)), JSON.stringify(cf1));
  check('cloudflared setup: site started', !!siteRec1 && pidAlive(Number(siteRec1.pid)));
  const cfPid = cfRec1 ? Number(cfRec1.pid) : null;
  try {
    if (siteRec1) {
      killPid(Number(siteRec1.pid));
      await waitPidDead(Number(siteRec1.pid), 'site kill');
    }
    const run2 = runWatchdog(target, ['-Once', '-DryRun']);
    const cf2 = svcById(run2.json, 'cloudflared');
    check('8780 down: cloudflared DEPENDENCY_FAULT no misfire restart', !!cf2 && cf2.classification === 'DEPENDENCY_FAULT' && cf2.action === 'NONE' && cf2.restartAttempted === false && Number(cf2.ownerPid) === cfPid && markerLines(cfMarker).length === 1 && pidAlive(cfPid), JSON.stringify(cf2));
  } finally {
    if (cfPid) killPid(cfPid);
    if (siteRec1) killPid(Number(siteRec1.pid));
  }
}

// ---------- maintenance 3 systems ----------
async function maintenanceCase(label, mutate) {
  const target = makeTarget(label);
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  mutate(target);
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker], target),
  }]);
  const run = runWatchdog(target, ['-Once']);
  const s = svcById(run.json, 'media-gateway');
  check(`maintenance ${label}: MAINTENANCE_HOLD no start`, !!s && s.classification === 'MAINTENANCE_HOLD' && s.action === 'NONE' && run.json.maintenanceHold === true && markerLines(marker).length === 0, JSON.stringify(s));
}
await maintenanceCase('lock-in-progress', (t) => {
  writeJsonFile(path.join(t, '.fugu-infra', 'maintenance.lock.json'), { schemaVersion: 1, state: 'IN_PROGRESS_STAGE', runId: 'fixture2' });
});
await maintenanceCase('lock-corrupt', (t) => {
  fs.writeFileSync(path.join(t, '.fugu-infra', 'maintenance.lock.json'), 'not-json{{{', 'utf8');
});
await maintenanceCase('desired-maintenance', (t) => {
  writeJsonFile(path.join(t, 'controller', 'desired-state.json'), { deploymentId: 'a'.repeat(64), controlEpoch: 7, desiredState: 'MAINTENANCE' });
});
await maintenanceCase('flag-present', (t) => {
  fs.writeFileSync(path.join(t, '.fugu-infra', 'maintenance.flag'), '', 'utf8');
});

// ---------- op.lock short window ----------
{
  const target = makeTarget('oplockbusy');
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  const dp = await deadPid();
  writeState(target, {
    'media-gateway': {
      serviceId: 'media-gateway', intentId: 'intent-oplock', intentState: 'OWNED_RUNNING',
      deploymentId: FIX_DEP, generationId: FIX_GEN, pid: dp, processStartTimeUtc: new Date().toISOString(),
      commandLineSha256: '3'.repeat(64), replacingPid: null, failureCount: 0,
      windowStartUtc: new Date().toISOString(), circuitOpen: false, lastAttemptAtUtc: new Date().toISOString(),
    },
  });
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker], target),
  }]);
  const holderCmd = `. ${psSingleQuote(INFRA_PS1)}; $lock=Enter-FuguOpLock -Target ${psSingleQuote(target)} -RunId 'holder-run'; Start-Sleep -Seconds 90`;
  const holder = spawn('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', holderCmd], { stdio: 'ignore', windowsHide: true });
  try {
    const ownerPath = path.join(target, '.fugu-infra', 'op.lock.owner.json');
    await waitFor(() => fs.existsSync(ownerPath), 8000, 'op.lock holder owner');
    const run = runWatchdog(target, ['-Once']);
    const s = svcById(run.json, 'media-gateway');
    check('op.lock held externally: OP_LOCK_BUSY deferred no restart', !!s && s.classification === 'OP_LOCK_BUSY' && s.action === 'DEFERRED' && s.restartAttempted === false && markerLines(marker).length === 0, JSON.stringify(s));
  } finally {
    killPid(holder.pid);
  }
  await sleep(500);
  const probeCmd = `. ${psSingleQuote(INFRA_PS1)}; $l=Enter-FuguOpLock -Target ${psSingleQuote(target)} -RunId 'probe-run'; Release-FuguOpLock -Lock $l; 'ACQUIRED'`;
  const probe = spawnSync('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', probeCmd], { encoding: 'utf8' });
  check('op.lock released after holder exit', String(probe.stdout).includes('ACQUIRED'), probe.stderr || '');
}
{
  const target = makeTarget('pollfree');
  const port = await freePort();
  const ext = startExternalServer(['--port', String(port), '--mode', 'ok']);
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'pollfree listen');
    writeState(target, { 'media-gateway': ownedRecord('media-gateway', ext.pid) });
    writeServices(target, [{
      id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok'], target),
    }]);
    const loop = spawn('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', WATCHDOG, '-Target', target, '-PollSeconds', '1'], { stdio: 'pipe', windowsHide: true, env: { ...process.env, FUGU_WD_FAKE_NOW_UTC: '' } });
    loop.stdout.on('data', () => {});
    loop.stderr.on('data', () => {});
    try {
      await sleep(2200);
      const probeCmd = `. ${psSingleQuote(INFRA_PS1)}; $l=Enter-FuguOpLock -Target ${psSingleQuote(target)} -RunId 'probe-run2'; Release-FuguOpLock -Lock $l; 'ACQUIRED'`;
      let acquired = false;
      for (let i = 0; i < 10 && !acquired; i++) {
        const probe = spawnSync('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', probeCmd], { encoding: 'utf8' });
        acquired = String(probe.stdout).includes('ACQUIRED');
        if (!acquired) await sleep(500);
      }
      check('polling loop does not hold op.lock', acquired);
      const stateBefore = fs.readFileSync(path.join(target, '.fugu-infra', 'watchdog-state.json'), 'utf8');
      const second = runWatchdog(target, ['-Once']);
      check('single-instance: second watchdog refused while first running', second.status !== 0 && /WD_ALREADY_RUNNING/.test(second.stdout + second.stderr), `status=${second.status} out=${second.stdout}`);
      check('single-instance: state unchanged by refused instance', fs.readFileSync(path.join(target, '.fugu-infra', 'watchdog-state.json'), 'utf8') === stateBefore);
    } finally {
      killPid(loop.pid);
    }
  } finally {
    killPid(ext.pid);
    await waitPidDead(ext.pid, 'pollfree cleanup').catch(() => {});
  }
}

// ---------- playit secret-path gate (execution) ----------
{
  const target = makeTarget('playitgate');
  const marker = path.join(target, 'marker.txt');
  const secretAbs = path.join(target, 'playit', 'secret-path.txt');
  const dp = await deadPid();
  writeState(target, {
    playit: {
      serviceId: 'playit', intentId: 'intent-playit-gate', intentState: 'OWNED_RUNNING',
      deploymentId: FIX_DEP, generationId: FIX_GEN, pid: dp, processStartTimeUtc: new Date().toISOString(),
      commandLineSha256: '4'.repeat(64), replacingPid: null, failureCount: 0,
      windowStartUtc: new Date().toISOString(), circuitOpen: false, lastAttemptAtUtc: new Date().toISOString(),
    },
  });
  writeServices(target, [{
    id: 'playit', kind: 'playit', port: null, autoRestart: true, dependsOn: [], externalDependsOn: [],
    requiredSecretPath: secretAbs,
    command: cmdNode(MOCK_SLEEPER, ['--marker', marker, '--secret-path', secretAbs], target),
  }]);
  const runMissing = runWatchdog(target, ['-Once']);
  const sMiss = svcById(runMissing.json, 'playit');
  check('playit secret missing: no direct exe start', !!sMiss && sMiss.action === 'NONE' && sMiss.detailCode === 'SECRET_PATH_MISSING' && sMiss.restartAttempted === false && markerLines(marker).length === 0, JSON.stringify(sMiss));
  fs.mkdirSync(path.dirname(secretAbs), { recursive: true });
  fs.writeFileSync(secretAbs, CANARY + '\n', 'utf8');
  const runOk = runWatchdog(target, ['-Once']);
  const sOk = svcById(runOk.json, 'playit');
  const recOk = stateRecord(target, 'playit');
  check('playit secret present: STARTED', !!sOk && sOk.action === 'STARTED' && !!recOk && pidAlive(Number(recOk.pid)), JSON.stringify(sOk));
  check('playit secret canary absent from output/state/notify', !(runOk.stdout + runOk.stderr).includes(CANARY) && !fs.readFileSync(path.join(target, '.fugu-infra', 'watchdog-state.json'), 'utf8').includes(CANARY) && !fs.readFileSync(path.join(target, '.fugu-infra', 'watchdog-notifications.jsonl'), 'utf8').includes(CANARY));
  if (recOk && recOk.pid) {
    killPid(Number(recOk.pid));
    await waitPidDead(Number(recOk.pid), 'playit cleanup').catch(() => {});
  }
}

// ---------- excluded services in runtime config ----------
{
  const target = makeTarget('excludedcfg');
  const marker = path.join(target, 'marker.txt');
  writeServices(target, [
    {
      id: 'FuguMapGateway', kind: 'map-gateway', port: null, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SLEEPER, ['--marker', marker], target),
    },
    {
      id: 'BlockGenWorker', kind: 'blockgen-worker', port: null, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SLEEPER, ['--marker', marker], target),
    },
  ]);
  const run = runWatchdog(target, ['-Once', '-DryRun']);
  const m = svcById(run.json, 'FuguMapGateway');
  const b = svcById(run.json, 'BlockGenWorker');
  check('runtime config excluded services never targeted', !!m && m.classification === 'EXCLUDED_SERVICE' && m.action === 'NONE' && !!b && b.classification === 'EXCLUDED_SERVICE' && markerLines(marker).length === 0, JSON.stringify(run.json?.services));
}

// ---------- R1 additions ----------
function deadOwnedRecord(serviceId, deadPidValue, extra = {}) {
  return {
    serviceId, intentId: 'intent-' + serviceId + '-dead', intentState: 'OWNED_RUNNING',
    deploymentId: FIX_DEP, generationId: FIX_GEN, pid: deadPidValue,
    processStartTimeUtc: new Date().toISOString(), commandLineSha256: '0'.repeat(64),
    replacingPid: null, failureCount: 1, windowStartUtc: new Date().toISOString(),
    circuitOpen: false, lastAttemptAtUtc: new Date().toISOString(), ...extra,
  };
}
{
  // F1: Paper session.lock HELD with no owner record must block (UNKNOWN), never eligible.
  const target = makeTarget('paperheld');
  const port = await freePort();
  const levelDir = path.join(target, 'world');
  fs.mkdirSync(levelDir, { recursive: true });
  const lockPath = path.join(levelDir, 'session.lock');
  fs.writeFileSync(lockPath, '');
  const marker = path.join(target, 'marker.txt');
  writeServices(target, [{
    id: 'paper', kind: 'paper', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SLEEPER, ['--listen-port', String(port), '--marker', marker], target),
  }]);
  const listener = startExternalSleeper(['--listen-port', String(port)]);
  let holder = null;
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'paperheld listener');
    holder = startSessionLockHolder(lockPath);
    await sleep(1200);
    const run1 = runWatchdog(target, ['-Once', '-DryRun']);
    const s1 = svcById(run1.json, 'paper');
    check('F1 paper lock HELD+TCP+no owner: UNKNOWN blocked', !!s1 && s1.classification === 'UNKNOWN_OBSERVATION' && s1.detailCode === 'PAPER_SESSION_LOCK_HELD_NOT_OWNED' && s1.sessionLock === 'HELD' && s1.action === 'NONE' && markerLines(marker).length === 0, JSON.stringify(s1));
    killPid(listener.pid);
    await waitPidDead(listener.pid, 'paperheld listener kill');
    const run2 = runWatchdog(target, ['-Once', '-DryRun']);
    const s2 = svcById(run2.json, 'paper');
    check('F1 paper lock HELD+TCP refused+no owner: UNKNOWN blocked', !!s2 && s2.classification === 'UNKNOWN_OBSERVATION' && s2.action === 'NONE' && markerLines(marker).length === 0, JSON.stringify(s2));
  } finally {
    if (holder) killPid(holder.pid);
    killPid(listener.pid);
  }
}
{
  // F2: jukeboxSplitPort without matching start args is rejected fail-closed.
  const target = makeTarget('splitinvalid');
  const port = await freePort();
  const splitPort = await freePort();
  const marker = path.join(target, 'marker.txt');
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, jukeboxSplitPort: splitPort, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--jukebox-port', String(splitPort), '--marker', marker], target),
  }]);
  const run = runWatchdog(target, ['-Once', '-DryRun']);
  check('F2 splitPort without --jukebox-root rejected', run.status !== 0 && /WD_CONFIG_INVALID/.test(run.stdout + run.stderr) && markerLines(marker).length === 0, `status=${run.status} out=${run.stdout}`);
  const target2 = makeTarget('splitmismatch');
  const marker2 = path.join(target2, 'marker.txt');
  writeServices(target2, [{
    id: 'media-gateway', kind: 'media-gateway', port, jukeboxSplitPort: splitPort, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--jukebox-port', String(splitPort + 1), '--jukebox-root', path.join(target2, 'jr'), '--marker', marker2], target2),
  }]);
  const run2 = runWatchdog(target2, ['-Once', '-DryRun']);
  check('F2 splitPort value mismatch rejected', run2.status !== 0 && /WD_CONFIG_INVALID/.test(run2.stdout + run2.stderr) && markerLines(marker2).length === 0, `status=${run2.status} out=${run2.stdout}`);
  const target3 = makeTarget('splitdupbad');
  const marker3 = path.join(target3, 'marker.txt');
  writeServices(target3, [{
    id: 'media-gateway', kind: 'media-gateway', port, jukeboxSplitPort: splitPort, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--jukebox-port', String(splitPort), '--jukebox-root', path.join(target3, 'jr'), '--jukebox-port', '1', '--marker', marker3], target3),
  }]);
  const run3 = runWatchdog(target3, ['-Once', '-DryRun']);
  check('R2-P2-01 duplicate conflicting --jukebox-port rejected', run3.status !== 0 && /WD_CONFIG_INVALID/.test(run3.stdout + run3.stderr) && markerLines(marker3).length === 0, `status=${run3.status} out=${run3.stdout}`);
  const target4 = makeTarget('splitdupok');
  writeServices(target4, [{
    id: 'media-gateway', kind: 'media-gateway', port, jukeboxSplitPort: splitPort, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--jukebox-port', String(splitPort), '--jukebox-root', path.join(target4, 'jr'), '--jukebox-port', String(splitPort)], target4),
  }]);
  const run4 = runWatchdog(target4, ['-Once', '-DryRun']);
  check('R2-P2-01 duplicate identical --jukebox-port accepted', run4.status === 0 && !!svcById(run4.json, 'media-gateway'), `status=${run4.status} out=${run4.stdout}`);
}
{
  // F3: alive-owned local fault performs a real restart (old stopped, new started).
  const target = makeTarget('realrestart');
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  const ext = startExternalServer(['--port', String(port), '--mode', 'badhealth']);
  let newPid = 0;
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'realrestart listen');
    writeState(target, { 'media-gateway': ownedRecord('media-gateway', ext.pid) });
    writeServices(target, [{
      id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker], target),
    }]);
    const run = runWatchdog(target, ['-Once']);
    const s = svcById(run.json, 'media-gateway');
    const rec = stateRecord(target, 'media-gateway');
    newPid = rec && rec.pid ? Number(rec.pid) : 0;
    check('F3 alive-owned local fault real RESTARTED', !!s && s.action === 'RESTARTED' && s.classification === 'LOCAL_FAULT' && newPid > 0 && newPid !== ext.pid && !pidAlive(ext.pid) && pidAlive(newPid), JSON.stringify(s));
    check('F3 restarted mock healthy', !!(await waitHttpOk(port, '/health')));
  } finally {
    killPid(ext.pid);
    if (newPid) killPid(newPid);
  }
}
{
  // F3: badjukebox definitive fault (DryRun decision).
  const target = makeTarget('badjuke');
  const port = await freePort();
  const ext = startExternalServer(['--port', String(port), '--mode', 'badjukebox']);
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'badjuke listen');
    writeState(target, { 'media-gateway': ownedRecord('media-gateway', ext.pid) });
    writeServices(target, [{
      id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok'], target),
    }]);
    const run = runWatchdog(target, ['-Once', '-DryRun']);
    const s = svcById(run.json, 'media-gateway');
    check('F3 badjukebox: LOCAL_FAULT WOULD_RESTART', !!s && s.classification === 'LOCAL_FAULT' && s.local === 'FAULT' && s.action === 'WOULD_RESTART', JSON.stringify(s));
  } finally {
    killPid(ext.pid);
    await waitPidDead(ext.pid, 'badjuke cleanup').catch(() => {});
  }
}
{
  // F4: generation binding strictness (wrong value and one-side-empty both block).
  const target = makeTarget('genmis');
  const port = await freePort();
  const ext = startExternalServer(['--port', String(port), '--mode', 'ok']);
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'genmis listen');
    writeServices(target, [{
      id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok'], target),
    }]);
    writeState(target, { 'media-gateway': ownedRecord('media-gateway', ext.pid, { overrides: { deploymentId: 'c'.repeat(64) } }) });
    const runWrong = runWatchdog(target, ['-Once', '-DryRun']);
    const sWrong = svcById(runWrong.json, 'media-gateway');
    check('F4 generation wrong deployment blocks', !!sWrong && sWrong.classification === 'UNKNOWN_OBSERVATION' && sWrong.detailCode === 'GENERATION_MISMATCH' && sWrong.action === 'NONE', JSON.stringify(sWrong));
    writeState(target, { 'media-gateway': ownedRecord('media-gateway', ext.pid, { overrides: { deploymentId: '' } }) });
    const runEmpty = runWatchdog(target, ['-Once', '-DryRun']);
    const sEmpty = svcById(runEmpty.json, 'media-gateway');
    check('F4 generation one-side-empty blocks', !!sEmpty && sEmpty.classification === 'UNKNOWN_OBSERVATION' && sEmpty.detailCode === 'GENERATION_MISMATCH' && sEmpty.action === 'NONE', JSON.stringify(sEmpty));
    writeState(target, { 'media-gateway': ownedRecord('media-gateway', ext.pid, { overrides: { generationId: '' } }) });
    const runGenEmpty = runWatchdog(target, ['-Once', '-DryRun']);
    const sGenEmpty = svcById(runGenEmpty.json, 'media-gateway');
    check('F4 generationId one-side-empty blocks', !!sGenEmpty && sGenEmpty.classification === 'UNKNOWN_OBSERVATION' && sGenEmpty.detailCode === 'GENERATION_MISMATCH' && sGenEmpty.action === 'NONE', JSON.stringify(sGenEmpty));
  } finally {
    killPid(ext.pid);
    await waitPidDead(ext.pid, 'genmis cleanup').catch(() => {});
  }
}
{
  // F6: proposal-worker healthy / bad-status behavior.
  const target = makeTarget('proposal');
  const port = await freePort();
  const ext = startExternalServer(['--port', String(port), '--mode', 'ok']);
  let ext2 = null;
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'proposal listen');
    writeServices(target, [{
      id: 'proposal-worker', kind: 'proposal-worker', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok'], target),
    }]);
    writeState(target, { 'proposal-worker': ownedRecord('proposal-worker', ext.pid) });
    const runOk = runWatchdog(target, ['-Once', '-DryRun']);
    const sOk = svcById(runOk.json, 'proposal-worker');
    check('F6 proposal healthy NORMAL', !!sOk && sOk.classification === 'NORMAL' && sOk.local === 'HEALTHY', JSON.stringify(sOk));
    killPid(ext.pid);
    await waitPidDead(ext.pid, 'proposal kill');
    ext2 = startExternalServer(['--port', String(port), '--mode', 'badstatus']);
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'proposal bad listen');
    writeState(target, { 'proposal-worker': ownedRecord('proposal-worker', ext2.pid) });
    const runBad = runWatchdog(target, ['-Once', '-DryRun']);
    const sBad = svcById(runBad.json, 'proposal-worker');
    check('F6 proposal bad status LOCAL_FAULT', !!sBad && sBad.classification === 'LOCAL_FAULT' && sBad.action === 'WOULD_RESTART', JSON.stringify(sBad));
  } finally {
    killPid(ext.pid);
    if (ext2) killPid(ext2.pid);
  }
}
{
  // F6: hard exclusion operates even when excludedServices is omitted from runtime config.
  const target = makeTarget('hardxcl');
  const marker = path.join(target, 'marker.txt');
  writeJsonFile(path.join(target, '.fugu-infra', 'watchdog-services.json'), {
    schemaVersion: 1, pollSeconds: 5, httpTimeoutMs: 1200,
    circuit: { windowSeconds: 600, maxRestarts: 3 },
    services: [{
      id: 'FuguMapGateway', kind: 'generic', port: null, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SLEEPER, ['--marker', marker], target),
    }],
  });
  const run = runWatchdog(target, ['-Once', '-DryRun']);
  const s = svcById(run.json, 'FuguMapGateway');
  check('F6 hard exclusion without excludedServices key', !!s && s.classification === 'EXCLUDED_SERVICE' && s.action === 'NONE' && markerLines(marker).length === 0, JSON.stringify(s));
}
{
  // F6: id/kind normalization excludes separator/case/space variants.
  const target = makeTarget('normxcl');
  const marker = path.join(target, 'marker.txt');
  writeServices(target, [
    {
      id: 'fugu-map-gateway', kind: 'generic', port: null, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SLEEPER, ['--marker', marker], target),
    },
    {
      id: 'BLOCK GEN WORKER', kind: 'generic', port: null, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SLEEPER, ['--marker', marker], target),
    },
  ]);
  const run = runWatchdog(target, ['-Once', '-DryRun']);
  const m = svcById(run.json, 'fugu-map-gateway');
  const b = svcById(run.json, 'BLOCK GEN WORKER');
  check('F6 normalized excluded ids (separators/case/spaces)', !!m && m.classification === 'EXCLUDED_SERVICE' && !!b && b.classification === 'EXCLUDED_SERVICE' && markerLines(marker).length === 0, JSON.stringify(run.json?.services));
}
async function depRejectCheck(label, buildServices) {
  const target = makeTarget(label);
  const marker = path.join(target, 'marker.txt');
  writeServices(target, buildServices(target, marker));
  const run = runWatchdog(target, ['-Once', '-DryRun']);
  check(`F6 dep graph ${label} rejected`, run.status !== 0 && /WD_CONFIG_INVALID/.test(run.stdout + run.stderr) && markerLines(marker).length === 0, `status=${run.status} out=${run.stdout}`);
}
await depRejectCheck('depmissing', (t, marker) => [{
  id: 'a-svc', kind: 'generic', port: null, autoRestart: true, dependsOn: ['ghost'], externalDependsOn: [],
  command: cmdNode(MOCK_SLEEPER, ['--marker', marker], t),
}]);
await depRejectCheck('depdup', (t, marker) => [
  {
    id: 'a-svc', kind: 'generic', port: null, autoRestart: true, dependsOn: ['b-svc', 'b-svc'], externalDependsOn: [],
    command: cmdNode(MOCK_SLEEPER, ['--marker', marker], t),
  },
  {
    id: 'b-svc', kind: 'generic', port: null, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SLEEPER, ['--marker', marker], t),
  },
]);
await depRejectCheck('depcycle', (t, marker) => [
  {
    id: 'a-svc', kind: 'generic', port: null, autoRestart: true, dependsOn: ['b-svc'], externalDependsOn: [],
    command: cmdNode(MOCK_SLEEPER, ['--marker', marker], t),
  },
  {
    id: 'b-svc', kind: 'generic', port: null, autoRestart: true, dependsOn: ['a-svc'], externalDependsOn: [],
    command: cmdNode(MOCK_SLEEPER, ['--marker', marker], t),
  },
]);
{
  // F7: fake clock honored only in test mode; ignored otherwise (even on prod path env).
  const target = makeTarget('fakegate');
  const port = await freePort();
  const dp = await deadPid();
  const base = new Date(Date.now() - 700000);
  writeState(target, {
    'media-gateway': deadOwnedRecord('media-gateway', dp, {
      failureCount: 3, circuitOpen: true, windowStartUtc: base.toISOString(),
    }),
  });
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SLEEPER, ['--marker', path.join(target, 'marker.txt')], target),
  }]);
  const fakeInside = new Date(base.getTime() + 60000).toISOString();
  const runNoTest = runWatchdog(target, ['-Once', '-DryRun'], { FUGU_WD_FAKE_NOW_UTC: fakeInside });
  const sNo = svcById(runNoTest.json, 'media-gateway');
  check('F7 fake clock ignored without test mode', !!sNo && sNo.classification === 'SURVIVAL_DEAD' && sNo.action === 'WOULD_RESTART', JSON.stringify(sNo));
  const runTest = runWatchdog(target, ['-Once', '-DryRun'], { FUGU_WD_FAKE_NOW_UTC: fakeInside, FUGU_WD_TEST_MODE: '1' });
  const sYes = svcById(runTest.json, 'media-gateway');
  check('F7 fake clock honored with test mode (circuit open)', !!sYes && sYes.classification === 'CIRCUIT_OPEN' && sYes.action === 'NONE', JSON.stringify(sYes));
}
{
  // Infra gate: HWM_RECOVERY (E1B1H0) holds all actions.
  const target = makeTarget('gatehwm', { noHwm: true });
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  const dp = await deadPid();
  writeState(target, { 'media-gateway': deadOwnedRecord('media-gateway', dp) });
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker], target),
  }]);
  const run = runWatchdog(target, ['-Once']);
  const s = svcById(run.json, 'media-gateway');
  check('infra gate HWM_RECOVERY holds', !!s && s.classification === 'INFRA_NOT_MANAGED' && s.detailCode === 'INFRA_HWM_RECOVERY' && s.action === 'NONE' && run.json.infraGate?.hold === true && markerLines(marker).length === 0, JSON.stringify(s));
}
{
  // Infra gate: corrupt bootstrap (DIRTY_ABORTED) holds all actions.
  const target = makeTarget('gatecorrupt');
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  const dp = await deadPid();
  fs.writeFileSync(path.join(target, '.fugu-infra', 'instance-bootstrap.json'), 'not-json{{{', 'utf8');
  writeState(target, { 'media-gateway': deadOwnedRecord('media-gateway', dp) });
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker], target),
  }]);
  const run = runWatchdog(target, ['-Once']);
  const s = svcById(run.json, 'media-gateway');
  check('infra gate corrupt bootstrap holds', !!s && s.classification === 'INFRA_NOT_MANAGED' && /^INFRA_(DIRTY_ABORTED|.*BOOTSTRAP.*)$/.test(s.detailCode) && s.action === 'NONE' && markerLines(marker).length === 0, JSON.stringify(s));
}
{
  // Infra gate: FRESH_INIT requires explicit -AllowFreshInit.
  const target = makeTarget('gatefresh', { managed: false });
  const backupDir = path.join(target, 'backup');
  fs.mkdirSync(backupDir, { recursive: true });
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker], target),
  }]);
  const runHold = runWatchdog(target, ['-Once', '-BackupRoot', backupDir]);
  const sHold = svcById(runHold.json, 'media-gateway');
  check('infra gate FRESH_INIT without flag holds', !!sHold && sHold.classification === 'INFRA_NOT_MANAGED' && sHold.action === 'NONE' && markerLines(marker).length === 0, JSON.stringify(sHold));
  const runAllow = runWatchdog(target, ['-Once', '-BackupRoot', backupDir, '-AllowFreshInit']);
  const sAllow = svcById(runAllow.json, 'media-gateway');
  const recAllow = stateRecord(target, 'media-gateway');
  check('infra gate FRESH_INIT with flag starts', !!sAllow && sAllow.action === 'STARTED' && !!recAllow && pidAlive(Number(recAllow.pid)), JSON.stringify(sAllow));
  if (recAllow && recAllow.pid) {
    killPid(Number(recAllow.pid));
    await waitPidDead(Number(recAllow.pid), 'gatefresh cleanup').catch(() => {});
  }
}
{
  // Unresolved {{DEPLOYMENT_ID}} token fails closed at start (FreshInit snapshot has no deployment).
  const target = makeTarget('tokengate', { managed: false });
  const backupDir = path.join(target, 'backup');
  fs.mkdirSync(backupDir, { recursive: true });
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker, '--deployment-id', '{{DEPLOYMENT_ID}}'], target),
  }]);
  const run = runWatchdog(target, ['-Once', '-BackupRoot', backupDir, '-AllowFreshInit']);
  const s = svcById(run.json, 'media-gateway');
  check('unresolved deployment token fails closed', !!s && s.action === 'START_FAILED' && s.detailCode === 'TOKEN_UNRESOLVED' && markerLines(marker).length === 0, JSON.stringify(s));
}
{
  // server.properties unparseable level-name: paper local observation stays UNKNOWN.
  const target = makeTarget('badprops');
  const port = await freePort();
  fs.writeFileSync(path.join(target, 'server.properties'), `level-name=../evil\nserver-port=${port}\n`, 'utf8');
  const ext = startExternalSleeper(['--listen-port', String(port)]);
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'badprops listen');
    writeState(target, { paper: ownedRecord('paper', ext.pid) });
    writeServices(target, [{
      id: 'paper', kind: 'paper', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SLEEPER, ['--listen-port', String(port)], target),
    }]);
    const run = runWatchdog(target, ['-Once', '-DryRun']);
    const s = svcById(run.json, 'paper');
    check('bad server.properties: paper UNKNOWN no restart', !!s && s.classification === 'UNKNOWN_OBSERVATION' && s.local === 'UNKNOWN' && s.sessionLock === 'UNKNOWN' && s.action === 'NONE', JSON.stringify(s));
  } finally {
    killPid(ext.pid);
    await waitPidDead(ext.pid, 'badprops cleanup').catch(() => {});
  }
}
{
  // Stale-snapshot race: cycle snapshot sees owned pid1 with local fault
  // (slow probes); during probing another starter replaces the record with
  // owned pid2. In-lock revalidation must adopt/no-op: never stop pid2,
  // never start a third process, never overwrite the fresh record.
  const target = makeTarget('race');
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  const hitPath = path.join(target, 'slowbad-hit.txt');
  const ext1 = startExternalServer(['--port', String(port), '--mode', 'slowbad', '--hit-marker', hitPath]);
  const ext2 = startExternalSleeper([]);
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'race listen');
    await waitFor(() => pidAlive(ext2.pid), 5000, 'race ext2');
    writeState(target, { 'media-gateway': ownedRecord('media-gateway', ext1.pid) });
    writeServices(target, [{
      id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker], target),
    }], { httpTimeoutMs: 15000 });
    const child = spawn('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', WATCHDOG, '-Target', target, '-Once'], {
      stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true,
      env: { ...process.env, FUGU_WD_FAKE_NOW_UTC: '' },
    });
    let out = '';
    child.stdout.on('data', (d) => { out += d; });
    child.stderr.on('data', (d) => { out += d; });
    // Synchronize on the mock's probe-hit marker instead of a fixed sleep:
    // a hit proves survival was already computed and local probing is in flight.
    await waitFor(() => fs.existsSync(hitPath) && markerLines(hitPath).length > 0, 25000, 'slowbad probe hit');
    await sleep(300);
    writeState(target, { 'media-gateway': ownedRecord('media-gateway', ext2.pid) });
    const exited = await Promise.race([
      new Promise((resolve) => child.once('exit', (c) => resolve(c))),
      sleep(45000).then(() => 'timeout'),
    ]);
    const s = svcById(lastJson(out), 'media-gateway');
    check('race revalidated in lock: adopt/no-op no restart', exited !== 'timeout' && !!s && s.classification === 'NORMAL' && s.action === 'NONE' && markerLines(marker).length === 0 && pidAlive(ext1.pid) && pidAlive(ext2.pid), JSON.stringify(s));
    const rec = stateRecord(target, 'media-gateway');
    check('race: fresh owner record not overwritten', !!rec && Number(rec.pid) === ext2.pid);
  } finally {
    killPid(ext1.pid);
    killPid(ext2.pid);
    await waitPidDead(ext1.pid, 'race cleanup1').catch(() => {});
    await waitPidDead(ext2.pid, 'race cleanup2').catch(() => {});
  }
}

// ---------- R2 additions ----------
await depRejectCheck('depself', (t, marker) => [{
  id: 'a-svc', kind: 'generic', port: null, autoRestart: true, dependsOn: ['a-svc'], externalDependsOn: [],
  command: cmdNode(MOCK_SLEEPER, ['--marker', marker], t),
}]);
{
  // R2-P2-02: paper without explicit port must resolve from server.properties, never silent 25565.
  const target = makeTarget('paperportmissing');
  const marker = path.join(target, 'marker.txt');
  writeServices(target, [{
    id: 'paper', kind: 'paper', port: null, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SLEEPER, ['--marker', marker], target),
  }]);
  const run = runWatchdog(target, ['-Once', '-DryRun']);
  check('R2-P2-02 paper port unresolved without server.properties rejected', run.status !== 0 && /WD_CONFIG_INVALID/.test(run.stdout + run.stderr) && markerLines(marker).length === 0, `status=${run.status} out=${run.stdout}`);
}
{
  const target = makeTarget('paperportnokey');
  fs.writeFileSync(path.join(target, 'server.properties'), 'level-name=world\n', 'utf8');
  const marker = path.join(target, 'marker.txt');
  writeServices(target, [{
    id: 'paper', kind: 'paper', port: null, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SLEEPER, ['--marker', marker], target),
  }]);
  const run = runWatchdog(target, ['-Once', '-DryRun']);
  check('R2-P2-02 paper port unresolved without server-port key rejected', run.status !== 0 && /WD_CONFIG_INVALID/.test(run.stdout + run.stderr) && markerLines(marker).length === 0, `status=${run.status} out=${run.stdout}`);
}
{
  const target = makeTarget('paperportok');
  const port = await freePort();
  fs.writeFileSync(path.join(target, 'server.properties'), `level-name=world\nserver-port=${port}\n`, 'utf8');
  writeServices(target, [{
    id: 'paper', kind: 'paper', port: null, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SLEEPER, ['--listen-port', String(port)], target),
  }]);
  const run = runWatchdog(target, ['-Once', '-DryRun']);
  const s = svcById(run.json, 'paper');
  check('R2-P2-02 paper port resolved from server.properties accepted', run.status === 0 && !!s && s.action === 'WOULD_START', JSON.stringify(s));
}
{
  // R2-P2-06: desired-state deploymentId vs generation-state deploymentId mismatch is corrupt.
  const target = makeTarget('gendepmis');
  const genPath = path.join(target, '.fugu-infra', 'generation-state.json');
  const genObj = readJsonFile(genPath);
  genObj.deploymentId = 'c'.repeat(64);
  writeJsonFile(genPath, genObj);
  const port = await freePort();
  const ext = startExternalServer(['--port', String(port), '--mode', 'ok']);
  try {
    await waitFor(async () => (await tcpConnectable(port)), 6000, 'gendepmis listen');
    writeState(target, { 'media-gateway': ownedRecord('media-gateway', ext.pid) });
    writeServices(target, [{
      id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok'], target),
    }]);
    const run = runWatchdog(target, ['-Once', '-DryRun']);
    const s = svcById(run.json, 'media-gateway');
    check('R2-P2-06 desired/generation deploymentId mismatch blocked', !!s && s.classification === 'UNKNOWN_OBSERVATION' && s.detailCode === 'GENERATION_STATE_CORRUPT' && s.action === 'NONE', JSON.stringify(s));
  } finally {
    killPid(ext.pid);
    await waitPidDead(ext.pid, 'gendepmis cleanup').catch(() => {});
  }
}
{
  // LEGACY_ADOPT_CANDIDATE (E1B0H0) is preserved: no start without explicit infra initialization.
  const target = makeTarget('gatelegacy', { managed: false });
  const backupDir = path.join(target, 'backup');
  fs.mkdirSync(backupDir, { recursive: true });
  const inst = instanceIdFor(target);
  const nowIso = new Date().toISOString();
  writeJsonFile(path.join(target, 'controller', 'desired-state.json'), { deploymentId: FIX_DEP, controlEpoch: 1, desiredState: 'ACTIVE' });
  writeJsonFile(path.join(target, '.fugu-infra', 'generation-state.json'), {
    schemaVersion: 1, instanceId: inst, state: 'COMMITTED', generationId: FIX_GEN,
    deploymentId: FIX_DEP, controlEpoch: 1, runId: 'fixture-run', updatedAtUtc: nowIso,
  });
  const port = await freePort();
  const marker = path.join(target, 'marker.txt');
  const dp = await deadPid();
  writeState(target, { 'media-gateway': deadOwnedRecord('media-gateway', dp) });
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok', '--marker', marker], target),
  }]);
  const run = runWatchdog(target, ['-Once', '-BackupRoot', backupDir]);
  const s = svcById(run.json, 'media-gateway');
  check('LEGACY_ADOPT_CANDIDATE preserved (no start)', !!s && s.classification === 'INFRA_NOT_MANAGED' && s.detailCode === 'INFRA_LEGACY_ADOPT_CANDIDATE' && s.action === 'NONE' && markerLines(marker).length === 0, JSON.stringify(s));
}
{
  // Child log pruning: newest 5 per service kept before a new start.
  const target = makeTarget('logprune');
  const port = await freePort();
  const logDir = path.join(target, '.fugu-infra', 'watchdog-logs');
  fs.mkdirSync(logDir, { recursive: true });
  for (let i = 1; i <= 8; i++) {
    for (const ext of ['out.log', 'err.log']) {
      const p = path.join(logDir, `media-gateway-old0${i}.${ext}`);
      fs.writeFileSync(p, 'old\n', 'utf8');
      const atime = new Date(Date.now() - (9 - i) * 60000);
      fs.utimesSync(p, atime, atime);
    }
  }
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok'], target),
  }]);
  const run = runWatchdog(target, ['-Once']);
  const s = svcById(run.json, 'media-gateway');
  const rec = stateRecord(target, 'media-gateway');
  const outCount = fs.readdirSync(logDir).filter((n) => n.startsWith('media-gateway-') && n.endsWith('.out.log')).length;
  const errCount = fs.readdirSync(logDir).filter((n) => n.startsWith('media-gateway-') && n.endsWith('.err.log')).length;
  check('log pruning keeps newest 5 + new (6/6)', !!s && s.action === 'STARTED' && outCount === 6 && errCount === 6, `out=${outCount} err=${errCount} s=${JSON.stringify(s)}`);
  if (rec && rec.pid) {
    killPid(Number(rec.pid));
    await waitPidDead(Number(rec.pid), 'logprune cleanup').catch(() => {});
  }
}
{
  // Notification rotation past 1 MiB.
  const target = makeTarget('notifyrot');
  const port = await freePort();
  const notifyPath = path.join(target, '.fugu-infra', 'watchdog-notifications.jsonl');
  fs.writeFileSync(notifyPath, 'x'.repeat(1200000), 'utf8');
  const dp = await deadPid();
  writeState(target, { 'media-gateway': deadOwnedRecord('media-gateway', dp) });
  writeServices(target, [{
    id: 'media-gateway', kind: 'media-gateway', port, autoRestart: true, dependsOn: [], externalDependsOn: [],
    command: cmdNode(MOCK_SERVER, ['--port', String(port), '--mode', 'ok'], target),
  }]);
  const run = runWatchdog(target, ['-Once']);
  const s = svcById(run.json, 'media-gateway');
  const rec = stateRecord(target, 'media-gateway');
  const rotExists = fs.existsSync(notifyPath + '.1') && fs.statSync(notifyPath + '.1').size >= 1200000;
  const newSize = fs.existsSync(notifyPath) ? fs.statSync(notifyPath).size : -1;
  const newText = fs.existsSync(notifyPath) ? fs.readFileSync(notifyPath, 'utf8') : '';
  check('notification rotation past 1MiB', !!s && s.action === 'STARTED' && rotExists && newSize >= 0 && newSize < 65536 && newText.includes('media-gateway'), `rot=${rotExists} newSize=${newSize}`);
  if (rec && rec.pid) {
    killPid(Number(rec.pid));
    await waitPidDead(Number(rec.pid), 'notifyrot cleanup').catch(() => {});
  }
}
{
  // R2-P2-03: top-level catch outputs reason code only; a canary-bearing
  // exception message (here via service id) must not leak to stdout/stderr.
  const target = makeTarget('exccanary');
  const marker = path.join(target, 'marker.txt');
  writeJsonFile(path.join(target, '.fugu-infra', 'watchdog-services.json'), {
    schemaVersion: 1, pollSeconds: 5, httpTimeoutMs: 1200,
    circuit: { windowSeconds: 600, maxRestarts: 3 },
    services: [{
      id: CANARY, kind: 'generic', port: 'abc', autoRestart: true, dependsOn: [], externalDependsOn: [],
      command: cmdNode(MOCK_SLEEPER, ['--marker', marker], target),
    }],
  });
  const run = runWatchdog(target, ['-Once']);
  check('R2-P2-03 exception canary not leaked, code only', run.status !== 0 && !(run.stdout + run.stderr).includes(CANARY) && (run.stdout + run.stderr).includes('WD_CONFIG_INVALID') && markerLines(marker).length === 0, `status=${run.status} out=${run.stdout}`);
}

// ---------- register-user-tasks -DryRun ----------
{
  const target = makeTarget('register');
  const dry = runScript(REGISTER, ['-Target', target, '-DryRun']);
  check('register -DryRun ok with ONLOGON LIMITED warning', dry.status === 0 && dry.json && dry.json.dryRun === true && dry.json.registered === false && Array.isArray(dry.json.tasks) && dry.json.tasks.length === 1 && dry.json.tasks[0].trigger === 'ONLOGON' && dry.json.tasks[0].runLevel === 'LIMITED' && /before sign-in/i.test((dry.json.warnings || []).join(' ')), dry.stdout);
  check('register -DryRun task targets watchdog non-interactively', !!dry.json && dry.json.tasks[0].commandLine.includes('watchdog-prod.ps1') && dry.json.tasks[0].commandLine.includes('-NoProfile') && dry.json.tasks[0].commandLine.includes(target));
  const taskName = dry.json && dry.json.tasks[0] ? dry.json.tasks[0].name : '';
  if (taskName) {
    const q = spawnSync('schtasks.exe', ['/Query', '/TN', taskName], { encoding: 'utf8' });
    check('register -DryRun created no real OS task', q.status !== 0);
  } else {
    check('register -DryRun created no real OS task', false, 'no task name parsed');
  }
  const noDry = runScript(REGISTER, ['-Target', target]);
  check('register without -DryRun refused', noDry.status !== 0 && /REFUSAL_DRYRUN_REQUIRED/.test(noDry.stdout + noDry.stderr), `status=${noDry.status}`);
  const slot1 = runScript(REGISTER, ['-Target', 'C:\\Users\\12100f\\Desktop\\26.2', '-DryRun']);
  check('register slot-1 refused', slot1.status !== 0 && /VERIFY_SLOT_1_PROTECTED|TARGET_REFUSED/.test(slot1.stdout + slot1.stderr), `status=${slot1.status}`);
}

// Final sweep: kill any recorded mock pids, then remove the whole temp ROOT.
{
  const stack = [ROOT];
  const stateFiles = [];
  while (stack.length > 0) {
    const d = stack.pop();
    let ents = [];
    try { ents = fs.readdirSync(d, { withFileTypes: true }); } catch { continue; }
    for (const e of ents) {
      const p = path.join(d, e.name);
      if (e.isDirectory()) stack.push(p);
      else if (e.name === 'watchdog-state.json') stateFiles.push(p);
    }
  }
  for (const sf of stateFiles) {
    try {
      const st = readJsonFile(sf);
      for (const rec of Object.values(st.services || {})) {
        if (rec && rec.pid) killPid(Number(rec.pid));
      }
    } catch {}
  }
  await sleep(600);
  try { fs.rmSync(ROOT, { recursive: true, force: true }); } catch {}
  check('temp ROOT cleaned after test', !fs.existsSync(ROOT));
}
console.log(`\nB-221d watchdog: ${passed} passed, ${failed} failed (temp root ${ROOT})`);
process.exit(failed === 0 ? 0 : 1);
