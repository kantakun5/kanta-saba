// B-221 Wave2 Lane W2-B (B-221b) network/pack acceptance.
// Real MediaGateway processes: acceptance A (default-closed) and B (split dedicated
// listener), CLI refusal codes, Soundboard 3-way SHA-256 (built-in HTTP vs mirror file
// vs Gateway /packs/), and the Cloudflare template regression. Synthetic temp data
// only; never touches production, slot-1, or any live slot server.
//
// Soundboard built-in: by default a synthetic loopback HTTP server reproduces
// ResourcePackHost.serve (GET /FuguSoundboardPack.zip) with deterministic pack bytes.
// Set B221B_SOUNDBOARD_BUILTIN_URL + B221B_SOUNDBOARD_MIRROR_FILE to check a real
// running soundboard built-in and its real mirror file instead (missing = FAIL).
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
const LOCALAPPDATA = process.env.LOCALAPPDATA || 'C:\\Users\\12100f\\AppData\\Local';
const TEMP_PARENT = path.join(LOCALAPPDATA, 'Temp', 'opencode');
fs.mkdirSync(TEMP_PARENT, { recursive: true });
const ROOT = fs.mkdtempSync(path.join(TEMP_PARENT, 'fugu-b221b-'));
const DEPLOYMENT = 'b221b-test';
const SUB = '11111111-2222-3333-4444-555555555555';
const HASH = '0123456789abcdef'.repeat(4);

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
function sha256(buf) {
  return crypto.createHash('sha256').update(buf).digest('hex');
}
function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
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
function javaExe() {
  const homes = [process.env.FUGU_JAVA_HOME, 'C:\\fugu-work\\tools\\jdk-25', process.env.JAVA_HOME]
    .filter(Boolean)
    .map((h) => String(h).trim())
    .filter(Boolean);
  for (const home of homes) {
    const exe = path.join(home, 'bin', 'java.exe');
    if (fs.existsSync(exe)) return exe;
  }
  throw new Error('JDK 25 java.exe not found (checked FUGU_JAVA_HOME, C:\\fugu-work\\tools\\jdk-25, JAVA_HOME)');
}

// --- Gateway jar discovery (same build-root rule as fugu-env.ps1 Get-FuguBuildRoot) ---
function buildRoot() {
  if (process.env.FUGU_BUILD_ROOT) return process.env.FUGU_BUILD_ROOT;
  const local = LOCALAPPDATA.replace(/\\/g, '/').replace(/\/+$/, '');
  if (process.env.FUGU_BUILD_LEGACY && process.env.FUGU_BUILD_LEGACY.trim() === '1') {
    return `${local}/Temp/fugu-build`;
  }
  let real = REPO_ROOT;
  try {
    real = fs.realpathSync.native(REPO_ROOT);
  } catch {
    // fall back to the unresolved path
  }
  const normalized = real.replace(/\\/g, '/').replace(/\/+$/, '').toLowerCase();
  const hash8 = crypto.createHash('sha256').update(normalized, 'utf8').digest('hex').slice(0, 8);
  const leaf = normalized.slice(normalized.lastIndexOf('/') + 1);
  let slug = leaf.replace(/[^a-z0-9_-]/g, '') || 'root';
  if (slug.length > 24) slug = slug.slice(0, 24);
  return `${local}/Temp/fugu-build/${slug}-${hash8}`;
}
function findGatewayJar(ignoreEnvJar = false) {
  if (process.env.B221B_GATEWAY_JAR && !ignoreEnvJar) {
    return fs.existsSync(process.env.B221B_GATEWAY_JAR) ? process.env.B221B_GATEWAY_JAR : null;
  }
  const dirs = [
    path.join(buildRoot(), 'fugu-media-gateway', 'libs'),
    path.join(REPO_ROOT, 'fugu-media-gateway', 'build', 'libs'),
  ];
  let best = null;
  for (const dir of dirs) {
    if (!fs.existsSync(dir)) continue;
    for (const name of fs.readdirSync(dir)) {
      if (!/^FuguMediaGateway.*\.jar$/.test(name)) continue;
      const candidate = path.join(dir, name);
      const mtime = fs.statSync(candidate).mtimeMs;
      if (!best || mtime > best.mtime) best = { candidate, mtime };
    }
  }
  return best ? best.candidate : null;
}
function newestSourceMtimeMs(dir) {
  let newest = 0;
  const stack = [dir];
  while (stack.length > 0) {
    const current = stack.pop();
    let entries;
    try {
      entries = fs.readdirSync(current, { withFileTypes: true });
    } catch {
      continue;
    }
    for (const entry of entries) {
      const full = path.join(current, entry.name);
      if (entry.isDirectory()) {
        stack.push(full);
      } else if (entry.isFile()) {
        try {
          newest = Math.max(newest, fs.statSync(full).mtimeMs);
        } catch {
          // raced deletion; ignore
        }
      }
    }
  }
  return newest;
}
function newestGatewaySourceMtimeMs() {
  // Freshness covers every file under src/main/java and, when present, src/main/resources.
  const mainDir = path.join(REPO_ROOT, 'fugu-media-gateway', 'src', 'main');
  let newest = newestSourceMtimeMs(path.join(mainDir, 'java'));
  const resourcesDir = path.join(mainDir, 'resources');
  if (fs.existsSync(resourcesDir)) {
    newest = Math.max(newest, newestSourceMtimeMs(resourcesDir));
  }
  return newest;
}
function ensureGatewayJar() {
  // Freshness is judged against every source under src/main/java and src/main/resources,
  // and an env-specified jar that is stale is rebuilt rather than accepted
  // (never pass on an old jar).
  const sourceMtime = newestGatewaySourceMtimeMs();
  let jar = findGatewayJar();
  if (jar && fs.statSync(jar).mtimeMs >= sourceMtime) return jar;
  console.log('INFO building :fugu-media-gateway:jar (missing or stale jar)');
  const env = {
    ...process.env,
    JAVA_HOME: path.dirname(path.dirname(javaExe())),
    GRADLE_USER_HOME: process.env.GRADLE_USER_HOME || 'C:\\gradle-home-fugu',
  };
  const res = spawnSync('cmd.exe', ['/c', path.join(REPO_ROOT, 'gradlew.bat'), ':fugu-media-gateway:jar', '--no-daemon'], {
    cwd: REPO_ROOT,
    env,
    encoding: 'utf8',
    timeout: 420_000,
    maxBuffer: 64 * 1024 * 1024,
  });
  if (res.status !== 0) {
    throw new Error(`gradle jar failed status=${res.status}: ${String(res.stderr || res.stdout || '').slice(-800)}`);
  }
  jar = findGatewayJar(true);
  if (!jar) throw new Error('FuguMediaGateway jar still missing after build');
  if (fs.statSync(jar).mtimeMs < newestGatewaySourceMtimeMs()) {
    throw new Error(`FuguMediaGateway jar is still stale after build: ${jar}`);
  }
  return jar;
}

// --- Jukebox read token (mirrors JukeboxReadToken wire format) ---
function b64url(buf) {
  return Buffer.from(buf).toString('base64url');
}
function hmac(key, data) {
  return crypto.createHmac('sha256', key).update(data).digest();
}
function jukeboxToken(secret, hash, kind) {
  const derived = hmac(Buffer.from(secret, 'utf8'), Buffer.from('fugu-jukebox-read-v1', 'utf8'));
  const payload = JSON.stringify({
    sub: SUB,
    aud: 'jukebox-read',
    dep: DEPLOYMENT,
    hash,
    kind,
    exp: Math.floor(Date.now() / 1000) + 300,
    jti: crypto.randomUUID(),
  });
  const encoded = b64url(Buffer.from(payload, 'utf8'));
  return `${encoded}.${b64url(hmac(derived, Buffer.from(encoded, 'utf8')))}`;
}

// --- Deterministic zip (stored entries) for the soundboard pack bytes ---
const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    table[n] = c >>> 0;
  }
  return table;
})();
function crc32(buf) {
  let c = 0xffffffff;
  for (const byte of buf) c = CRC_TABLE[(c ^ byte) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}
function makeZip(entries) {
  const locals = [];
  const centrals = [];
  let offset = 0;
  for (const { name, data } of entries) {
    const nameBuf = Buffer.from(name, 'utf8');
    const crc = crc32(data);
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt16LE(0x800, 6); // UTF-8 filename flag
    local.writeUInt16LE(0, 8); // stored
    local.writeUInt16LE(0, 10);
    local.writeUInt16LE(0x21, 12);
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(nameBuf.length, 26);
    locals.push(local, nameBuf, data);
    const central = Buffer.alloc(46);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt16LE(0x800, 8);
    central.writeUInt16LE(0, 10);
    central.writeUInt16LE(0, 12);
    central.writeUInt16LE(0x21, 14);
    central.writeUInt32LE(crc, 16);
    central.writeUInt32LE(data.length, 20);
    central.writeUInt32LE(data.length, 24);
    central.writeUInt16LE(nameBuf.length, 28);
    central.writeUInt32LE(offset, 42);
    centrals.push(central, nameBuf);
    offset += local.length + nameBuf.length + data.length;
  }
  const centralSize = centrals.reduce((sum, b) => sum + b.length, 0);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0);
  end.writeUInt16LE(entries.length, 8);
  end.writeUInt16LE(entries.length, 10);
  end.writeUInt32LE(centralSize, 12);
  end.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, ...centrals, end]);
}

// --- HTTP helpers ---
async function req(method, url, { token, secret, body } = {}) {
  const headers = {};
  if (token) headers.Authorization = `Bearer ${token}`;
  if (secret) headers['X-Fugu-Media-Secret'] = secret;
  if (body && typeof body === 'string') headers['Content-Type'] = 'application/json';
  const res = await fetch(url, { method, headers, body });
  const buf = Buffer.from(await res.arrayBuffer());
  return { status: res.status, buf, text: buf.toString('utf8'), headers: res.headers };
}
function codeOf(text) {
  try {
    return JSON.parse(text).code || '';
  } catch {
    return '';
  }
}

// --- Gateway process management ---
const liveChildren = new Set();
function startGateway({ jar, java, port, secretFile, packRoot, cwd, jukeboxPort = null, jukeboxRoot = null }) {
  const args = [
    '-jar', jar,
    '--port', String(port),
    '--secret-file', secretFile,
    '--deployment-id', DEPLOYMENT,
    '--pack-root', packRoot,
    '--asset-ttl-seconds', '120',
  ];
  if (jukeboxPort != null) {
    args.push('--jukebox-port', String(jukeboxPort), '--jukebox-root', jukeboxRoot);
  }
  const env = { ...process.env };
  delete env.FUGU_REQUIRE_PRODUCTION;
  const proc = spawn(java, args, { cwd, env, windowsHide: true });
  let out = '';
  let err = '';
  proc.stdout.on('data', (d) => { out = (out + d.toString()).slice(-8192); });
  proc.stderr.on('data', (d) => { err = (err + d.toString()).slice(-8192); });
  liveChildren.add(proc);
  return { proc, output: () => out + err };
}
async function stopProcess(child) {
  if (!child || child.exitCode !== null) return;
  liveChildren.delete(child.proc || child);
  try {
    child.kill();
  } catch {
    return;
  }
  const done = await Promise.race([
    new Promise((resolve) => child.once('exit', () => resolve(true))),
    sleep(5000).then(() => false),
  ]);
  if (!done) {
    try {
      child.kill('SIGKILL');
    } catch {
      // already gone
    }
    await Promise.race([new Promise((resolve) => child.once('exit', resolve)), sleep(2000)]);
  }
}
async function waitHealth(child, port, label) {
  const deadline = Date.now() + 25_000;
  while (Date.now() < deadline) {
    if (child.proc.exitCode !== null) {
      throw new Error(`${label} gateway exited early code=${child.proc.exitCode}: ${child.output().slice(-500)}`);
    }
    try {
      const res = await fetch(`http://127.0.0.1:${port}/health`);
      if (res.status === 200) {
        const json = await res.json();
        if (json.ok === true) return json;
      }
    } catch {
      // not ready yet
    }
    await sleep(250);
  }
  throw new Error(`${label} gateway did not become healthy: ${child.output().slice(-500)}`);
}
async function waitOutput(child, marker, timeoutMs = 3000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (child.output().includes(marker)) return true;
    await sleep(100);
  }
  return child.output().includes(marker);
}

// --- Cloudflare template regression ---
function cloudflareChecks() {
  const file = path.join(REPO_ROOT, 'distribution', 'patchnotes-site', 'cloudflare', 'config.yml.example');
  const text = fs.readFileSync(file, 'utf8');
  const lines = text.split(/\r?\n/);
  const entries = [];
  let current = null;
  let terminalLine = -1;
  lines.forEach((line, idx) => {
    const trimmed = line.trim();
    if (trimmed.startsWith('#')) return;
    const host = trimmed.match(/^- hostname:\s*(\S+)\s*$/);
    if (host) {
      current = { hostname: host[1], path: '', service: '', line: idx };
      entries.push(current);
      return;
    }
    if (trimmed.startsWith('path:') && current) {
      current.path = trimmed.slice('path:'.length).trim();
      return;
    }
    if (trimmed.startsWith('service:') && current) {
      current.service = trimmed.slice('service:'.length).trim();
      return;
    }
    const bare = trimmed.match(/^- service:\s*(\S+)\s*$/);
    if (bare) {
      entries.push({ hostname: '', path: '', service: bare[1], line: idx });
      if (bare[1] === 'http_status:404') terminalLine = idx;
      current = null;
    }
  });
  const count = (hostname, pathPart, service) =>
    entries.filter(
      (e) => e.hostname === hostname && e.service === service && (pathPart === null || e.path.includes(pathPart)),
    ).length;
  check('cloudflare knt5 /progress -> 3847', count('knt5.com', '/progress', 'http://127.0.0.1:3847') === 1);
  check('cloudflare www /progress -> 3847', count('www.knt5.com', '/progress', 'http://127.0.0.1:3847') === 1);
  check(
    'cloudflare knt5 app group -> 8000',
    count('knt5.com', '(app|api|auth|ws|static', 'http://127.0.0.1:8000') === 1,
  );
  check(
    'cloudflare www app group -> 8000',
    count('www.knt5.com', '(app|api|auth|ws|static', 'http://127.0.0.1:8000') === 1,
  );
  check('cloudflare knt5 /map -> 8789', count('knt5.com', '^/map(/.*)?$', 'http://127.0.0.1:8789') === 1);
  check('cloudflare www /map -> 8789 (symmetric pair)', count('www.knt5.com', '^/map(/.*)?$', 'http://127.0.0.1:8789') === 1);
  const defaults = entries.filter((e) => e.service === 'http://127.0.0.1:8780' && e.path === '');
  check('cloudflare default -> 8780 (apex + www)', defaults.length === 2);
  check('cloudflare active ingress count unchanged (9)', entries.length === 9, `entries=${entries.length}`);

  const nonEmpty = lines.map((l, i) => [l.trim(), i]).filter(([t]) => t !== '');
  check(
    'cloudflare terminal 404 is the last entry',
    terminalLine >= 0 && nonEmpty[nonEmpty.length - 1][1] === terminalLine,
  );

  // Commented jukebox block: three consecutive commented lines in order, before terminal 404.
  let jukeboxLine = -1;
  for (let i = 0; i + 2 < lines.length; i++) {
    if (
      lines[i].trim() === '# - hostname: jukebox.knt5.com' &&
      lines[i + 1].trim() === "#   path: '^/v1/jukebox/(audio|cover)/[0-9a-f]{64}$'" &&
      lines[i + 2].trim() === '#   service: http://127.0.0.1:8786'
    ) {
      jukeboxLine = i;
      break;
    }
  }
  check('cloudflare commented jukebox.knt5.com block present', jukeboxLine >= 0);
  check(
    'cloudflare jukebox block sits before terminal 404 and is not active',
    jukeboxLine >= 0 &&
      terminalLine > jukeboxLine &&
      defaults.every((e) => e.line < jukeboxLine) &&
      !entries.some((e) => e.hostname === 'jukebox.knt5.com'),
  );
}

async function main() {
  const java = javaExe();
  const jar = ensureGatewayJar();
  check('gateway jar resolved', fs.existsSync(jar), jar);

  const secret = crypto.randomBytes(32).toString('hex');
  const secretFile = path.join(ROOT, 'gateway.secret');
  fs.writeFileSync(secretFile, secret, 'utf8');

  // Jukebox media fixtures (deterministic bytes).
  const jukeboxRoot = path.join(ROOT, 'jukebox-root');
  fs.mkdirSync(path.join(jukeboxRoot, 'audio'), { recursive: true });
  fs.mkdirSync(path.join(jukeboxRoot, 'covers'), { recursive: true });
  const audioBytes = Buffer.alloc(1024);
  for (let i = 0; i < audioBytes.length; i++) audioBytes[i] = (i * 31 + 17) & 0xff;
  fs.writeFileSync(path.join(jukeboxRoot, 'audio', `${HASH}.ogg`), audioBytes);
  const coverBytes = Buffer.from(
    'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVQI12P4z8AAAAADAAEABf7U7w==',
    'base64',
  );
  fs.writeFileSync(path.join(jukeboxRoot, 'covers', `${HASH}.png`), coverBytes);

  // Soundboard pack: synthetic built-in + mirror, or a real external built-in/mirror.
  const extBuiltinUrl = process.env.B221B_SOUNDBOARD_BUILTIN_URL || '';
  const extMirrorFile = process.env.B221B_SOUNDBOARD_MIRROR_FILE || '';
  const externalMode = Boolean(extBuiltinUrl || extMirrorFile);
  const packName = externalMode && extMirrorFile ? path.basename(extMirrorFile) : 'FuguSoundboardPack.zip';
  const packRoot = path.join(ROOT, 'packs');
  fs.mkdirSync(packRoot, { recursive: true });
  let builtinServer = null;
  let mirrorFile;
  let syntheticBuiltinUrl = null;
  if (externalMode) {
    check('soundboard external config complete (builtin URL + mirror file)', Boolean(extBuiltinUrl && extMirrorFile));
    mirrorFile = extMirrorFile;
    check('soundboard external mirror file exists (absent = FAIL)', fs.existsSync(mirrorFile), mirrorFile);
  } else {
    const packBytes = makeZip([
      { name: 'pack.mcmeta', data: Buffer.from('{"pack":{"pack_format":48}}', 'utf8') },
      { name: 'assets/fugu/sound.ogg', data: Buffer.from('b221b-synthetic-soundboard-pack', 'utf8') },
    ]);
    mirrorFile = path.join(packRoot, packName);
    fs.writeFileSync(mirrorFile, packBytes);
    builtinServer = http.createServer((req, res) => {
      if (req.method === 'GET' && req.url === '/FuguSoundboardPack.zip') {
        res.writeHead(200, { 'Content-Type': 'application/zip', 'Cache-Control': 'no-store' });
        res.end(packBytes);
      } else {
        res.writeHead(404);
        res.end();
      }
    });
    await new Promise((resolve) => builtinServer.listen(0, '127.0.0.1', resolve));
    syntheticBuiltinUrl = `http://127.0.0.1:${builtinServer.address().port}/FuguSoundboardPack.zip`;
    // Gateway packRoot in external mode is the mirror's own directory.
  }
  const gatewayPackRoot = externalMode ? path.dirname(path.resolve(mirrorFile)) : packRoot;
  const builtinUrl = externalMode ? extBuiltinUrl : syntheticBuiltinUrl;

  const tokenAudio = jukeboxToken(secret, HASH, 'audio');
  const tokenCover = jukeboxToken(secret, HASH, 'cover');

  // ---- Acceptance A: default closed (no --production, no jukebox args) ----
  {
    const dirA = path.join(ROOT, 'case-a');
    fs.mkdirSync(path.join(dirA, 'media-assets'), { recursive: true });
    const portA = await freePort();
    const child = startGateway({
      jar, java, port: portA, secretFile, packRoot: gatewayPackRoot, cwd: dirA,
    });
    try {
      const health = await waitHealth(child, portA, 'A');
      check('A health jukebox=false mode=disabled', health.jukebox === false && health.jukeboxMode === 'disabled', JSON.stringify(health));
      check('A startup log reports disabled mode', await waitOutput(child, 'jukeboxMode=disabled'));
      for (const p of ['/v1/jukebox', '/v1/jukebox/', `/v1/jukebox/audio/${HASH}`, `/v1/jukebox/cover/${HASH}`]) {
        const rsp = await req('GET', `http://127.0.0.1:${portA}${p}`, { token: tokenAudio });
        check(`A GET ${p} -> 404 JUKEBOX_PATH_ISOLATED`, rsp.status === 404 && codeOf(rsp.text) === 'JUKEBOX_PATH_ISOLATED', `status=${rsp.status} body=${rsp.text.slice(0, 80)}`);
      }
      const post = await req('POST', `http://127.0.0.1:${portA}/v1/jukebox/audio/${HASH}`, { token: tokenAudio });
      check('A POST /v1/jukebox/audio/* -> 404 JUKEBOX_PATH_ISOLATED', post.status === 404 && codeOf(post.text) === 'JUKEBOX_PATH_ISOLATED', `status=${post.status}`);
      const pack = await req('GET', `http://127.0.0.1:${portA}/packs/${packName}`);
      check('A /packs/* general route unaffected (200)', pack.status === 200 && pack.buf.length > 0, `status=${pack.status}`);
      const minted = await req('POST', `http://127.0.0.1:${portA}/v1/token`, {
        secret,
        body: JSON.stringify({ sub: SUB }),
      });
      let mintedOk = false;
      try {
        mintedOk = minted.status === 200 && Boolean(JSON.parse(minted.text).token);
      } catch {
        mintedOk = false;
      }
      check('A /v1/token general route unaffected (200)', mintedOk, `status=${minted.status}`);
    } finally {
      await stopProcess(child);
    }
  }

  // ---- Acceptance B: split dedicated listener enabled ----
  const portB = await freePort();
  const dedicatedPort = await freePort();
  {
    const dirB = path.join(ROOT, 'case-b');
    fs.mkdirSync(path.join(dirB, 'media-assets'), { recursive: true });
    const child = startGateway({
      jar, java, port: portB, secretFile, packRoot: gatewayPackRoot, cwd: dirB,
      jukeboxPort: dedicatedPort, jukeboxRoot,
    });
    const mainBase = `http://127.0.0.1:${portB}`;
    const dedicatedBase = `http://127.0.0.1:${dedicatedPort}`;
    try {
      const health = await waitHealth(child, portB, 'B');
      check('B health jukebox=true mode=split-loopback', health.jukebox === true && health.jukeboxMode === 'split-loopback', JSON.stringify(health));
      check('B startup log reports split mode + dedicated port', (await waitOutput(child, 'jukeboxMode=split-loopback')) && child.output().includes(`jukeboxPort=${dedicatedPort}`));
      for (const p of ['/v1/jukebox', `/v1/jukebox/audio/${HASH}`]) {
        const rsp = await req('GET', `${mainBase}${p}`, { token: tokenAudio });
        check(`B main ${p} -> 404 JUKEBOX_PATH_ISOLATED`, rsp.status === 404 && codeOf(rsp.text) === 'JUKEBOX_PATH_ISOLATED', `status=${rsp.status}`);
      }

      const audio = await req('GET', `${dedicatedBase}/v1/jukebox/audio/${HASH}`, { token: tokenAudio });
      check(
        'B dedicated audio 200 with exact bytes',
        audio.status === 200 && audio.buf.equals(audioBytes) && (audio.headers.get('content-type') || '').includes('audio/ogg'),
        `status=${audio.status}`,
      );
      const head = await req('HEAD', `${dedicatedBase}/v1/jukebox/audio/${HASH}`, { token: tokenAudio });
      check(
        'B dedicated HEAD 200 empty body content-length=1024',
        head.status === 200 && head.buf.length === 0 && head.headers.get('content-length') === '1024',
        `status=${head.status} len=${head.headers.get('content-length')}`,
      );
      const rangeRes = await fetch(`${dedicatedBase}/v1/jukebox/audio/${HASH}`, {
        headers: { Authorization: `Bearer ${tokenAudio}`, Range: 'bytes=0-9' },
      });
      const rangeBuf = Buffer.from(await rangeRes.arrayBuffer());
      check(
        'B dedicated Range 206 exact slice',
        rangeRes.status === 206 &&
          rangeRes.headers.get('content-range') === 'bytes 0-9/1024' &&
          rangeBuf.equals(audioBytes.subarray(0, 10)),
        `status=${rangeRes.status} range=${rangeRes.headers.get('content-range')}`,
      );
      const cover = await req('GET', `${dedicatedBase}/v1/jukebox/cover/${HASH}`, { token: tokenCover });
      check(
        'B dedicated cover 200 exact bytes',
        cover.status === 200 && cover.buf.equals(coverBytes),
        `status=${cover.status}`,
      );
      const noToken = await req('GET', `${dedicatedBase}/v1/jukebox/audio/${HASH}`);
      check('B dedicated no-token -> 401 NO_TOKEN', noToken.status === 401 && codeOf(noToken.text) === 'NO_TOKEN', `status=${noToken.status} body=${noToken.text.slice(0, 80)}`);
      const badHash = await req('GET', `${dedicatedBase}/v1/jukebox/audio/_probe`);
      check('B dedicated _probe -> 400 BAD_HASH', badHash.status === 400 && codeOf(badHash.text) === 'BAD_HASH', `status=${badHash.status} body=${badHash.text.slice(0, 80)}`);
      const wrongKind = await req('GET', `${dedicatedBase}/v1/jukebox/cover/${HASH}`, { token: tokenAudio });
      check('B dedicated wrong-kind token -> 401', wrongKind.status === 401, `status=${wrongKind.status}`);
      for (const p of ['/v1/jukebox', '/v1/jukebox/', '/health', '/v1/token', '/packs/FuguSoundboardPack.zip', '/v1/assets/some-id']) {
        const rsp = await req('GET', `${dedicatedBase}${p}`, { token: tokenAudio });
        check(`B dedicated GET ${p} -> 404`, rsp.status === 404, `status=${rsp.status}`);
      }
      const postToken = await req('POST', `${dedicatedBase}/v1/token`, { secret, body: JSON.stringify({ sub: SUB }) });
      check('B dedicated POST /v1/token -> 404', postToken.status === 404, `status=${postToken.status}`);

      // ---- Soundboard 3-way SHA-256: built-in HTTP vs mirror file vs Gateway /packs/ ----
      const builtinRsp = await fetch(builtinUrl);
      const builtinBytes = Buffer.from(await builtinRsp.arrayBuffer());
      check('soundboard built-in HTTP 200 non-empty', builtinRsp.status === 200 && builtinBytes.length > 0, `status=${builtinRsp.status} url=${builtinUrl}`);
      const mirrorExists = fs.existsSync(mirrorFile);
      check('soundboard mirror file exists (absent = FAIL)', mirrorExists, mirrorFile);
      const mirrorBytes = mirrorExists ? fs.readFileSync(mirrorFile) : Buffer.alloc(0);
      const gatewayPack = await req('GET', `${mainBase}/packs/${packName}`);
      check('soundboard gateway /packs/ 200', gatewayPack.status === 200 && gatewayPack.buf.length > 0, `status=${gatewayPack.status}`);
      const hashBuiltin = sha256(builtinBytes);
      const hashMirror = sha256(mirrorBytes);
      const hashGateway = sha256(gatewayPack.buf);
      check(
        'soundboard 3-way SHA-256 identical (builtin == mirror == gateway)',
        hashBuiltin === hashMirror && hashMirror === hashGateway && mirrorBytes.length > 0,
        `builtin=${hashBuiltin.slice(0, 12)} mirror=${hashMirror.slice(0, 12)} gateway=${hashGateway.slice(0, 12)}`,
      );

      if (!externalMode) {
        // Negative control on our own synthetic mirror: a corrupted mirror must be detected
        // as a mismatch, then the restored mirror must match again.
        const corrupted = Buffer.from(mirrorBytes);
        corrupted[0] ^= 0xff;
        fs.writeFileSync(mirrorFile, corrupted);
        const badGatewayPack = await req('GET', `${mainBase}/packs/${packName}`);
        check(
          'soundboard mismatch negative control is detected (hash differs)',
          sha256(badGatewayPack.buf) !== hashBuiltin,
          `recomputed=${sha256(badGatewayPack.buf).slice(0, 12)}`,
        );
        fs.writeFileSync(mirrorFile, mirrorBytes);
        const restoredPack = await req('GET', `${mainBase}/packs/${packName}`);
        check(
          'soundboard restored mirror matches built-in again',
          sha256(restoredPack.buf) === hashBuiltin,
        );
      } else {
        console.log('INFO soundboard external mode: mismatch negative control skipped (real mirror is read-only here)');
      }
      const absent = await req('GET', `${mainBase}/packs/definitely-absent-b221b.zip`);
      check('gateway absent pack -> 404 (nothing stale served)', absent.status === 404, `status=${absent.status}`);
    } finally {
      await stopProcess(child);
    }
  }

  // ---- CLI refusal codes (real short-lived processes, expect exit 1 + stderr code) ----
  async function refusal(name, { env = {}, extraArgs, expectedCode }) {
    const port = await freePort();
    const args = [
      '-jar', jar,
      '--port', String(port),
      '--secret-file', secretFile,
      '--deployment-id', DEPLOYMENT,
      '--pack-root', packRoot,
      ...extraArgs(port),
    ];
    const runEnv = { ...process.env };
    delete runEnv.FUGU_REQUIRE_PRODUCTION;
    Object.assign(runEnv, env);
    const res = spawnSync(java, args, {
      cwd: ROOT,
      env: runEnv,
      encoding: 'utf8',
      timeout: 20_000,
      windowsHide: true,
    });
    // The refusal code must appear in stderr alone (never only via combined output).
    const stderrText = res.stderr || '';
    check(name, res.status === 1 && stderrText.includes(expectedCode), `status=${res.status} expected=${expectedCode} stderrTail=${stderrText.trim().slice(-160)}`);
  }
  await refusal('CLI row1 require-production without --production', {
    env: { FUGU_REQUIRE_PRODUCTION: '1' },
    extraArgs: () => [],
    expectedCode: 'PRODUCTION_MODE_REQUIRED',
  });
  await refusal('CLI row2 production + legacy flag', {
    extraArgs: () => ['--production', '--jukebox-root', jukeboxRoot, '--unsafe-allow-legacy-shared-jukebox-for-test-only'],
    expectedCode: 'LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCTION',
  });
  await refusal('CLI row3 --jukebox-port 0 explicit', {
    extraArgs: () => ['--jukebox-port', '0', '--jukebox-root', jukeboxRoot],
    expectedCode: 'INVALID_JUKEBOX_PORT',
  });
  await refusal('CLI row3 --jukebox-port -1 explicit (not the unset sentinel)', {
    extraArgs: () => ['--jukebox-port', '-1', '--jukebox-root', jukeboxRoot],
    expectedCode: 'INVALID_JUKEBOX_PORT',
  });
  await refusal('CLI row3 --jukebox-port equals --port', {
    extraArgs: (port) => ['--jukebox-port', String(port), '--jukebox-root', jukeboxRoot],
    expectedCode: 'INVALID_JUKEBOX_PORT',
  });
  await refusal('CLI row4 valid split port + legacy flag', {
    extraArgs: () => ['--jukebox-port', '18786', '--jukebox-root', jukeboxRoot, '--unsafe-allow-legacy-shared-jukebox-for-test-only'],
    expectedCode: 'LEGACY_AND_SPLIT_CONFLICT',
  });
  await refusal('CLI row5 split port without root', {
    extraArgs: () => ['--jukebox-port', '18786'],
    expectedCode: 'JUKEBOX_ROOT_REQUIRED',
  });
  await refusal('CLI row6 legacy flag without root/port', {
    extraArgs: () => ['--unsafe-allow-legacy-shared-jukebox-for-test-only'],
    expectedCode: 'LEGACY_JUKEBOX_ROOT_REQUIRED',
  });
  await refusal('CLI row7 root without port', {
    extraArgs: () => ['--jukebox-root', jukeboxRoot],
    expectedCode: 'JUKEBOX_SPLIT_PORT_REQUIRED',
  });
  await refusal('CLI row10 legacy flag in product CLI is refused (no transition)', {
    extraArgs: () => ['--jukebox-root', jukeboxRoot, '--unsafe-allow-legacy-shared-jukebox-for-test-only'],
    expectedCode: 'LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCT_CLI',
  });

  cloudflareChecks();

  if (builtinServer) {
    await new Promise((resolve) => builtinServer.close(resolve));
  }
}

let fatal = null;
try {
  await main();
} catch (e) {
  fatal = e;
  failed++;
  console.log(`FAIL fatal — ${String(e && e.message ? e.message : e).slice(0, 600)}`);
} finally {
  for (const proc of [...liveChildren]) {
    try {
      proc.kill();
    } catch {
      // already gone
    }
  }
  try {
    fs.rmSync(ROOT, { recursive: true, force: true });
  } catch {
    // temp cleanup best-effort
  }
}
console.log(failed === 0 ? `B221B NETWORK PACK PASS checks=${passed}` : `B221B NETWORK PACK FAIL passed=${passed} failed=${failed}`);
process.exit(failed === 0 ? 0 : 1);
