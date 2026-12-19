// B-221 Wave1 W1-A synthetic backup/restore acceptance test.
// 100% synthetic data in a fresh temp directory. Never touches slot-1 or production.
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { spawn, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { fileURLToPath } from 'node:url';
import * as sqliteOps from './lib/sqlite-ops.mjs';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const LIB = path.join(__dirname, 'lib');
const INFRA_PS1 = path.join(LIB, 'infra-common.ps1');
const BACKUP_PS1 = path.join(__dirname, 'backup-prod-26.2.ps1');
const RESTORE_PS1 = path.join(__dirname, 'restore-prod-26.2.ps1');
const RESUPPLY_PS1 = path.join(LIB, 'secret-resupply.ps1');
const APPLY_PS1 = path.join(__dirname, 'apply-discordsrv-secrets.ps1');
const REGISTRY = JSON.parse(fs.readFileSync(path.join(LIB, 'asset-registry.json'), 'utf8'));

const TEMP_PARENT = path.join(process.env.LOCALAPPDATA || 'C:\\Users\\12100f\\AppData\\Local', 'Temp', 'opencode');
fs.mkdirSync(TEMP_PARENT, { recursive: true });
const ROOT = fs.mkdtempSync(path.join(TEMP_PARENT, 'fugu-b221a-'));
const DEP_A = 'a'.repeat(64);
const PLAYER_UUID = '11111111-2222-3333-4444-555555555555';
const canaries = new Set();
function canary(s) { if (s && s.length >= 8) canaries.add(s); return s; }
const SRC = {
  rcon: canary('SRC-RCON-CANARY-1234567890'),
  daily: canary('SRC-DAILY-CANARY-1234567890'),
  bot: canary('SRC-BOTTOKEN-CANARY-1234567890'),
  mediaSecret: canary('SRC-MEDIA-SECRET-1234567890'),
  proposal: canary('SRC-PROPOSAL-SECRET-123456'),
  typesafe: canary('SRC-TYPESAFE-CANARY-12345'),
  sarashina: canary('SRC-SARASHINA-CANARY-12345'),
  kimi: canary('SRC-KIMI-CANARY-123456789'),
  soundboardBot: canary('SRC-SOUNDBOARD-BOT-CANARY1'),
  webhook: canary('SRC-WEBHOOK-CANARY-123456'),
  mapSecret: canary('SRC-MAP-SECRET-1234567890'),
  oauth: canary('SRC-OAUTH-SECRET-123456789'),
  cookie: canary('SRC-COOKIE-SECRET-123456789012345'),
  lastClaim: canary('SRC-LASTCLAIM-CANARY-12345'),
};
const SUP = {
  rcon: canary('SUPPLY-RCON-CANARY-123456789'),
  daily: canary('SUPPLY-DAILY-CANARY-12345678'),
  bot: canary('SUPPLY-BOTTOKEN-CANARY-123456'),
  mediaSecret: canary('SUPPLY-MEDIA-SECRET-1234567'),
  proposal: canary('SUPPLY-PROPOSAL-SECRET-1234'),
  typesafe: canary('SUPPLY-TYPESAFE-CANARY-1234'),
  sarashina: canary('SUPPLY-SARASHINA-CANARY-1234'),
  kimi: canary('SUPPLY-KIMI-CANARY-12345678'),
  soundboardBot: canary('SUPPLY-BOT-FILE-CANARY-12345'),
  webhook: canary('SUPPLY-WEBHOOK-CANARY-12345'),
  mapSecret: canary('SUPPLY-MAP-SECRET-123456789'),
  oauth: canary('SUPPLY-OAUTH-SECRET-12345678'),
  cookie: canary('SUPPLY-COOKIE-SECRET-12345678901234567890'),
  manualBot: canary('MANUAL-BOT-CANARY-12345678901'),
};
let portSeq = 0;
function nextPort() { portSeq++; return 29600 + portSeq * 17; }

function sha256File(p) { return crypto.createHash('sha256').update(fs.readFileSync(p)).digest('hex'); }
function sha256Text(t) { return crypto.createHash('sha256').update(t, 'utf8').digest('hex'); }
function assertNoCanary(text, label) {
  const s = String(text || '');
  for (const c of canaries) assert.ok(!s.includes(c), `canary leaked in ${label}`);
}
function runPsFile(script, args = []) {
  const res = spawnSync('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', script, ...args], { encoding: 'utf8', maxBuffer: 32 * 1024 * 1024 });
  assertNoCanary((res.stdout || '') + (res.stderr || ''), path.basename(script));
  return res;
}
function runPsCommand(command) {
  const res = spawnSync('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', command], { encoding: 'utf8', maxBuffer: 32 * 1024 * 1024 });
  assertNoCanary((res.stdout || '') + (res.stderr || ''), 'ps-command');
  return res;
}
function psQuote(s) { return "'" + String(s).replace(/'/g, "''") + "'"; }
function lastJson(text) {
  const lines = String(text || '').split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  for (let i = lines.length - 1; i >= 0; i--) {
    if (lines[i].startsWith('{')) { try { return JSON.parse(lines[i]); } catch (_) {} }
    if (lines[i].startsWith('[')) {
      try { const arr = JSON.parse(lines[i]); if (Array.isArray(arr) && arr.length) return arr[arr.length - 1]; } catch (_) {}
    }
  }
  return null;
}
function expectOk(res, label) {
  assert.equal(res.status, 0, `${label} failed:\n${res.stderr}\n${res.stdout}`);
  return lastJson(res.stdout);
}
function expectFail(res, label, pattern) {
  assert.notEqual(res.status, 0, `${label} unexpectedly succeeded:\n${res.stdout}`);
  if (pattern) assert.match((res.stderr || '') + (res.stdout || ''), pattern, `${label} output mismatch`);
}
function writeText(base, rel, content) {
  const abs = path.join(base, ...rel.split('/'));
  fs.mkdirSync(path.dirname(abs), { recursive: true });
  fs.writeFileSync(abs, content, 'utf8');
  return abs;
}
function writeBytes(base, rel, buf) {
  const abs = path.join(base, ...rel.split('/'));
  fs.mkdirSync(path.dirname(abs), { recursive: true });
  fs.writeFileSync(abs, buf);
  return abs;
}
function readText(base, rel) { return fs.readFileSync(path.join(base, ...rel.split('/')), 'utf8'); }
function exists(base, rel) { return fs.existsSync(path.join(base, ...rel.split('/'))); }
function instanceIdFor(target) {
  const real = fs.realpathSync.native(target).replace(/\\/g, '/').replace(/\/+$/, '').toLowerCase();
  const leaf = path.basename(target).replace(/[^a-zA-Z0-9_-]/g, '').toLowerCase().slice(0, 24) || 'target';
  return `${leaf}-${sha256Text(real).slice(0, 16)}`;
}
function snapshotTree(dir, excludeInfraLocks = true) {
  const out = {};
  if (!fs.existsSync(dir)) return out;
  const walk = (d) => {
    for (const ent of fs.readdirSync(d, { withFileTypes: true })) {
      const abs = path.join(d, ent.name);
      if (ent.isDirectory()) walk(abs);
      else if (ent.isFile()) {
        const rel = path.relative(dir, abs).replace(/\\/g, '/');
        if (excludeInfraLocks && (rel === '.fugu-infra/op.lock' || rel === '.fugu-infra/op.lock.owner.json')) continue;
        out[rel] = sha256File(abs);
      }
    }
  };
  walk(dir);
  return out;
}
function seedDb(dbPath, kind, opts = {}) {
  fs.mkdirSync(path.dirname(dbPath), { recursive: true });
  if (fs.existsSync(dbPath)) fs.unlinkSync(dbPath);
  const db = new DatabaseSync(dbPath);
  try {
    if (kind === 'sessions') db.exec('PRAGMA journal_mode=WAL');
    db.exec('CREATE TABLE marker(id TEXT PRIMARY KEY, note TEXT)');
    db.prepare('INSERT INTO marker VALUES (?,?)').run('m1', 'synthetic');
    if (kind === 'core') {
      db.exec(`CREATE TABLE control_contract(id INTEGER NOT NULL PRIMARY KEY CHECK(id=1), deployment_id TEXT NOT NULL, control_epoch INTEGER NOT NULL, core_local_state TEXT NOT NULL, updated_at_utc TEXT NOT NULL);
               CREATE TABLE schema_history(version INTEGER PRIMARY KEY, applied_at TEXT NOT NULL);
               CREATE TABLE player_marker(player_id TEXT PRIMARY KEY, balance_cents INTEGER NOT NULL, inventory_json TEXT)`);
      for (let v = 1; v <= 14; v++) db.prepare('INSERT INTO schema_history VALUES (?,?)').run(v, '2026-01-01T00:00:00Z');
      db.prepare('INSERT INTO control_contract VALUES (1,?,?,?,?)').run(opts.deploymentId || DEP_A, opts.epoch || 5, 'ACTIVE', '2026-01-01T00:00:00Z');
      if (opts.balance !== undefined) db.prepare('INSERT INTO player_marker VALUES (?,?,?)').run('fugubot1', opts.balance, '["bread"]');
      else db.prepare('INSERT INTO player_marker VALUES (?,?,?)').run('fugubot1', 12345, '["bread"]');
    } else if (kind === 'identity') {
      db.exec('CREATE TABLE identity_registry(uuid TEXT PRIMARY KEY, player TEXT)');
      db.prepare('INSERT INTO identity_registry VALUES (?,?)').run(PLAYER_UUID, 'fugubot1');
    } else if (kind === 'market') {
      db.exec('PRAGMA user_version=4'); db.exec('CREATE TABLE listings(id TEXT PRIMARY KEY, price INTEGER)');
    } else if (kind === 'auction') {
      db.exec('PRAGMA user_version=2'); db.exec('CREATE TABLE lots(id TEXT PRIMARY KEY, status TEXT)');
      db.prepare('INSERT INTO lots VALUES (?,?)').run('lot-1', 'SETTLING');
    } else if (kind === 'lounge') {
      db.exec('PRAGMA user_version=3');
      db.exec('CREATE TABLE lounge_wager_legs(id TEXT PRIMARY KEY, player TEXT, stake INTEGER)');
      db.exec('CREATE TABLE lounge_claims(id TEXT PRIMARY KEY, player TEXT, amount INTEGER)');
      db.prepare('INSERT INTO lounge_wager_legs VALUES (?,?,?)').run('wager-1', 'fugubot1', 500);
    } else if (kind === 'fishing') {
      db.exec('PRAGMA user_version=2'); db.exec('CREATE TABLE schema_meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)'); db.exec("INSERT INTO schema_meta(key, value) VALUES ('schema_version','2')");
      db.exec('CREATE TABLE catches(id TEXT PRIMARY KEY, player TEXT)');
    } else if (kind === 'gacha') {
      db.exec('CREATE TABLE spins(id TEXT PRIMARY KEY, player TEXT)');
    } else if (kind === 'cooking') {
      db.exec(`CREATE TABLE pending_deliveries(id TEXT PRIMARY KEY, player_uuid TEXT NOT NULL, item_kind TEXT NOT NULL, item_id TEXT NOT NULL, amount INTEGER NOT NULL, coins_paid INTEGER NOT NULL, created_at INTEGER NOT NULL, delivered_count INTEGER NOT NULL DEFAULT 0);
               CREATE TABLE pending_delivery_seq(k INTEGER PRIMARY KEY CHECK(k=1), last_id INTEGER NOT NULL);
               CREATE TABLE pending_ai_charges(charge_key TEXT PRIMARY KEY, refund_key TEXT NOT NULL, player_uuid TEXT NOT NULL, coins INTEGER NOT NULL, reason TEXT NOT NULL, created_at INTEGER NOT NULL);
               CREATE TABLE pending_refunds(idempotency_key TEXT PRIMARY KEY, player_uuid TEXT NOT NULL, coins INTEGER NOT NULL, reason TEXT NOT NULL, created_at INTEGER NOT NULL);
               CREATE TABLE cook_profile(player_uuid TEXT PRIMARY KEY, note TEXT)`);
      if (opts.cookingRows === 'valid') {
        db.prepare('INSERT INTO pending_deliveries VALUES (?,?,?,?,?,?,?,?)').run('7', PLAYER_UUID, 'FOOD', 'bread', 2, 500, 1700000000000, 1);
        db.prepare('INSERT INTO pending_deliveries VALUES (?,?,?,?,?,?,?,?)').run('8', PLAYER_UUID, 'FOOD', 'stew', 1, 300, 1700000000001, 0);
        db.prepare('INSERT INTO pending_delivery_seq VALUES (1,?)').run(8);
        db.prepare('INSERT INTO pending_ai_charges VALUES (?,?,?,?,?,?)').run('charge-1', 'refund-1', PLAYER_UUID, 100, 'reason-x', 1700000000001);
        db.prepare('INSERT INTO pending_refunds VALUES (?,?,?,?,?)').run('refund-2', PLAYER_UUID, 50, 'reason-y', 1700000000002);
      } else {
        db.prepare('INSERT INTO pending_delivery_seq VALUES (1,?)').run(0);
      }
    } else if (kind === 'jobs') {
      db.exec('CREATE TABLE jobs_data(id TEXT PRIMARY KEY, player TEXT)');
    } else if (kind === 'map') {
      db.exec('CREATE TABLE schema_meta(k TEXT PRIMARY KEY, v TEXT)'); db.exec("INSERT INTO schema_meta VALUES ('version','5')");
      db.exec('CREATE TABLE pins(id TEXT PRIMARY KEY, x INTEGER, z INTEGER)');
    } else if (kind === 'sessions') {
      db.exec('CREATE TABLE sessions(id TEXT PRIMARY KEY, player TEXT, expires INTEGER)');
      db.prepare('INSERT INTO sessions VALUES (?,?,?)').run('sess-1', 'fugubot1', 4102444800);
    }
  } finally { db.close(); }
}
const SQLITE_KIND_BY_ID = { 'fugu-core': 'core', 'fugu-discordhub-identity': 'identity', 'fugu-market': 'market', 'fugu-auction': 'auction', 'fugu-lounge': 'lounge', 'fugu-fishing': 'fishing', 'fugu-gacha': 'gacha', 'fugu-cooking': 'cooking', 'jobs': 'jobs', 'fugu-map': 'map', 'map-gateway-sessions': 'sessions' };

function createTarget(dir, opts = {}) {
  const deploymentId = opts.deploymentId || DEP_A;
  const epoch = opts.epoch || 5;
  const cooking = opts.cooking || 'valid';
  const consumed = opts.consumed || 'valid';
  const enableRcon = opts.enableRcon !== false;
  const serverPort = opts.serverPort || nextPort();
  const gatewayPort = opts.gatewayPort || nextPort();
  const workerPort = opts.workerPort || nextPort();
  const mapPublicPort = opts.mapPublicPort || nextPort();
  const mapPaperPort = opts.mapPaperPort || nextPort();
  fs.mkdirSync(dir, { recursive: true });
  // server.properties
  const propLines = ['motd=id-synthetic', 'server-port=' + serverPort, 'online-mode=true', 'enable-rcon=' + enableRcon, 'rcon.password=' + SRC.rcon, 'deployment-id=' + deploymentId];
  if (opts.levelName === null) { /* omit level-name */ }
  else if (opts.levelName === '') propLines.unshift('level-name=');
  else propLines.unshift('level-name=' + (opts.levelName || 'world'));
  writeText(dir, 'server.properties', propLines.join('\n') + '\n');
  writeText(dir, 'ops.json', JSON.stringify([{ uuid: PLAYER_UUID, name: 'fugubot1', level: 4 }]) + '\n');
  writeText(dir, 'whitelist.json', JSON.stringify([{ uuid: PLAYER_UUID, name: 'fugubot1' }]) + '\n');
  writeText(dir, 'banned-ips.json', '{}\n');
  writeText(dir, 'controller/desired-state.json', JSON.stringify({ deploymentId, controlEpoch: epoch, desiredState: 'ACTIVE' }, null, 2) + '\n');
  writeText(dir, 'controller/controller-epoch-proof.json', JSON.stringify({ schemaVersion: 1, controllerId: 'local-controller', instanceId: instanceIdFor(dir), controlEpoch: epoch, deploymentId, prevProofSha256: '0'.repeat(64), issuedAtUtc: '2026-01-01T00:00:00Z', maxAgeSeconds: 86400 }, null, 2) + '\n');
  writeText(dir, '.fugu-infra/generation-state.json', JSON.stringify({ schemaVersion: 1, instanceId: instanceIdFor(dir), state: 'COMMITTED', runId: 'seed-gen', deploymentId, generationId: 'e'.repeat(64), controlEpoch: epoch }, null, 2) + '\n');
  // DBs
  for (const e of REGISTRY.sqlite) seedDb(path.join(dir, ...e.relPath.split('/')), SQLITE_KIND_BY_ID[e.id], { deploymentId, epoch, cookingRows: cooking === 'valid' || cooking === 'invalid-prog' || cooking === 'highwater-bad' ? 'valid' : 'empty' });
  writeBytes(dir, 'plugins/AxMinions/data.mv.db', Buffer.from('H2-SYNTHETIC-MVDB\n'));
  // Non-DB registry files
  for (const e of REGISTRY.nonDb) {
    const rel = e.relPath;
    if (rel.includes('media-gateway/') || rel.includes('cooking-durability-journal')) continue;
    if (rel.includes('*')) {
      if (rel.endsWith('pending/*.txt')) writeText(dir, 'plugins/FuguMinionBridge/pending/op-seed.txt', 'operationId=op-minion-1\nplayer=fugubot1\namount=3\n');
      else if (rel.includes('/players/*/')) {
        const leaf = rel.split('/').pop();
        writeText(dir, `plugins/FuguJukebox/data/players/${PLAYER_UUID}/${leaf}`, 'synthetic-' + leaf + '\n');
      } else if (rel.endsWith('*.ogg')) writeBytes(dir, 'plugins/FuguSoundboard/custom/click.ogg', Buffer.from('OGG-SYNTHETIC\n'));
      continue;
    }
    let content = 'synthetic:' + rel + '\n';
    if (rel.toLowerCase().includes('pending')) content = `operationId=op-${path.basename(rel).replace(/[^a-zA-Z0-9-]/g, '-')}-1\nplayer=fugubot1\n`;
    writeText(dir, rel, content);
  }
  // Cooking journal
  const cookingRowsValid = cooking === 'valid' || cooking === 'invalid-prog' || cooking === 'highwater-bad';
  if (cooking === 'empty') writeText(dir, 'plugins/FuguCooking/cooking-durability-journal.jsonl', '');
  else {
    const lines = [];
    if (cooking === 'highwater-bad') lines.push('HIGH_WATER\t1', `DELIVERY_PROG\t7\t1`);
    else if (cooking === 'invalid-prog') lines.push('HIGH_WATER\t1000', `DELIVERY_PROG\t7\t1`, 'DELIVERY_PROG\t999\t1', `PENDING_DELIVERY\t9\t${PLAYER_UUID}\tFOOD\tbread\t1\t500\t1700000000000`);
    else lines.push('HIGH_WATER\t10', `DELIVERY_PROG\t7\t1`, `PENDING_DELIVERY\t9\t${PLAYER_UUID}\tFOOD\tbread\t1\t500\t1700000000000`, `AI_CHARGE\tcharge-1\trefund-1\t${PLAYER_UUID}\t100\treason-x\t1700000000001`, `REFUND\trefund-2\t${PLAYER_UUID}\t50\treason-y\t1700000000002`);
    writeText(dir, 'plugins/FuguCooking/cooking-durability-journal.jsonl', lines.join('\n') + '\n');
  }
  // Plugin configs + jars
  const genericPlugins = ['FuguDiscordHub', 'FuguMarket', 'FuguAuction', 'FuguLounge', 'FuguFishing', 'FuguGacha', 'FuguMinionBridge', 'FuguSignShop', 'FuguTrade', 'FuguCombat', 'FuguMobBridge', 'FuguRaid', 'FuguPlayerUx', 'FuguBags', 'FuguRpg', 'FuguPotions', 'FuguJobsBridge', 'FuguEnchantBridge', 'FuguCommandHub', 'FuguHoldings', 'FuguSoundboard', 'LuckPerms'];
  for (const p of genericPlugins) writeText(dir, `plugins/${p}/config.yml`, `enabled: true\ndeployment-id: ${deploymentId}\nname: ${p}\n`);
  writeText(dir, 'plugins/FuguCore/config.yml', `daily-challenge-secret: ${SRC.daily}\ndeployment-id: ${deploymentId}\ncompanion-required: true\n`);
  writeText(dir, 'plugins/DiscordSRV/config.yml', `BotToken: ${SRC.bot}\nChannels: {"global": "123456789012345678"}\nDiscordChatChannelDiscordToMinecraft: true\nDiscordChatChannelMinecraftToDiscord: true\ndeployment-id: ${deploymentId}\n`);
  writeText(dir, 'plugins/FuguMediaBridge/config.yml', `production: true\nshared-secret: ""\ndeployment-id: ${deploymentId}\n`);
  writeText(dir, 'plugins/FuguJukebox/config.yml', `media:\n  gateway-shared-secret: ""\n  media-root: plugins/FuguJukebox/media\ndeployment-id: ${deploymentId}\n`);
  writeText(dir, 'plugins/FuguProposalBridge/config.yml', `shared-secret: ""\nshared-secret-file: ai-worker/proposal-secret.txt\ndeployment-id: ${deploymentId}\n`);
  writeText(dir, 'plugins/FuguCooking/config.yml', `ai:\n  api-key-file: ai-worker/sarashina-api-key.txt\n  visual:\n    api-key-file: ai-worker/sarashina-api-key.txt\n    fallback-api-key-file: ai-worker/sarashina-api-key.txt\ndeployment-id: ${deploymentId}\n`);
  writeText(dir, 'plugins/FuguVillagerBridge/config.yml', `haggle:\n  ai:\n    api-key-file: ai-worker/sarashina-api-key.txt\ndeployment-id: ${deploymentId}\n`);
  writeText(dir, 'plugins/FuguDiscordHub/config.yml', `enabled: true\nkimi-api-key-file: kimi-api-key.txt\ndeployment-id: ${deploymentId}\nname: FuguDiscordHub\n`);
  writeText(dir, 'plugins/FuguMap/config.yml', `gateway:\n  host: 127.0.0.1\n  internal-port: 8790\ndeployment-id: ${deploymentId}\n`);
  writeText(dir, 'plugins/BetterModel/config.yml', `enabled: true\ndeployment-id: ${deploymentId}\n`);
  writeText(dir, 'plugins/BetterModel/models/model.bin', 'MODEL-SYNTHETIC\n');
  writeText(dir, 'plugins/LuckPerms/luckperms-data.yml', 'groups: {}\n');
  const jarPlugins = [...genericPlugins, 'FuguCore', 'FuguCooking', 'FuguVillagerBridge', 'FuguJukebox', 'FuguMap', 'FuguMediaBridge', 'FuguProposalBridge', 'AxMinions', 'BetterModel'];
  for (const p of new Set(jarPlugins)) writeBytes(dir, `plugins/${p}.jar`, Buffer.from('JAR-' + p + '\n'));
  writeBytes(dir, 'plugins/Jobs.jar', Buffer.from('JAR-Jobs\n'));
  writeBytes(dir, 'plugins/DiscordSRV-Build-1.30.5.jar', Buffer.from('JAR-DiscordSRV\n'));
  writeBytes(dir, 'paper.jar', Buffer.from('PAPER-SYNTHETIC\n'));
  writeBytes(dir, 'resourcepacks/FuguUnifiedPack.zip', Buffer.from('PK-SYNTHETIC-PACK\n'));
  writeText(dir, 'start.bat', `@echo off\r\njava -jar paper.jar nogui deployment-id=${deploymentId}\r\n`);
  writeText(dir, 'start.ps1', `# synthetic start\n# deployment-id: ${deploymentId}\n`);
  writeText(dir, 'media-gateway/start-gateway.bat', `@echo off\r\ncd /d "%~dp0"\r\njava -jar FuguMediaGateway.jar --port ${gatewayPort} --pack-root "%~dp0packs" deployment-id=${deploymentId}\r\n`);
  writeText(dir, 'ai-worker/start-worker.bat', `@echo off\r\njava -jar FuguEconomyProposalWorker.jar --port ${workerPort} deployment-id=${deploymentId}\r\n`);
  writeText(dir, 'map-gateway/start-map-gateway.bat', `@echo off\r\njava -jar FuguMapGateway.jar --public-port ${mapPublicPort} --paper-port ${mapPaperPort} --production true deployment-id=${deploymentId}\r\n`);
  writeBytes(dir, 'map-gateway/FuguMapGateway.jar', Buffer.from('JAR-MAPGW\n'));
  // Worlds
  const level = (typeof opts.levelName === 'string' && opts.levelName) ? opts.levelName : 'world';
  const omit = new Set(opts.omitWorlds || []);
  const worldNames = [level, level + '_nether', level + '_the_end', 'fugu_hunt_arena', ...(opts.extraWorlds || [])];
  for (const wn of new Set(worldNames)) {
    if (omit.has(wn)) continue;
    writeBytes(dir, `${wn}/level.dat`, Buffer.from('LEVEL:' + wn + '\n'));
    writeBytes(dir, `${wn}/playerdata/${PLAYER_UUID}.dat`, Buffer.from('PLAYERDATA:' + wn + ':fugubot1\n'));
    writeText(dir, `${wn}/advancements/a.json`, '{}\n');
    writeText(dir, `${wn}/stats/s.json`, '{}\n');
  }
  // Excluded scan dirs with level.dat must be ignored as worlds
  writeText(dir, 'plugins/level.dat', 'NOT-A-WORLD\n');
  writeText(dir, 'logs/level.dat', 'NOT-A-WORLD\n');
  writeText(dir, 'media-gateway/level.dat', 'NOT-A-WORLD\n');
  // Secret files (source values)
  writeText(dir, 'media-gateway/media-gateway.secret', SRC.mediaSecret + '\n');
  writeText(dir, 'plugins/FuguMediaBridge/media-gateway.secret', SRC.mediaSecret + '\n');
  writeText(dir, 'ai-worker/proposal-secret.txt', SRC.proposal + '\n');
  writeText(dir, 'ai-worker/typesafe-api-key.txt', SRC.typesafe + '\n');
  writeText(dir, 'ai-worker/sarashina-api-key.txt', SRC.sarashina + '\n');
  writeText(dir, 'plugins/FuguCooking/sarashina-api-key.txt', SRC.sarashina + '\n');
  writeText(dir, 'plugins/FuguVillagerBridge/sarashina-api-key.txt', SRC.sarashina + '\n');
  writeText(dir, 'plugins/FuguDiscordHub/kimi-api-key.txt', SRC.kimi + '\n');
  writeText(dir, 'plugins/FuguSoundboard/discord-bot-token.txt', SRC.soundboardBot + '\n');
  writeText(dir, 'media-gateway/discord-webhook.url', 'https://discord.com/api/webhooks/123456789/' + SRC.webhook + '\n');
  writeText(dir, 'map-gateway/map-gateway.secret', SRC.mapSecret + '\n');
  writeText(dir, 'plugins/FuguMap/map-gateway.secret', SRC.mapSecret + '\n');
  writeText(dir, 'map-gateway/discord-oauth.secret', SRC.oauth + '\n');
  writeText(dir, 'map-gateway/cookie-signing.secret', SRC.cookie + '\n');
  // Documented exclusions
  writeText(dir, 'plugins/FuguCore/evidence/last-claim.json', JSON.stringify({ diagnostic: SRC.lastClaim }) + '\n');
  writeBytes(dir, 'plugins/FuguJukebox/media/big.bin', Buffer.from('BIG-MEDIA\n'));
  writeText(dir, 'logs/latest.log', 'synthetic log\n');
  writeBytes(dir, 'map-gateway/cache/cache.bin', Buffer.from('CACHE\n'));
  writeBytes(dir, 'plugins/BetterModel/build.zip', Buffer.from('BUILDZIP\n'));
  writeText(dir, 'media-gateway/media-assets/temp-note.txt', 'ephemeral\n');
  writeBytes(dir, 'media-gateway/media-assets/blocks/block.bin', Buffer.from('BLOCK\n'));
  writeBytes(dir, 'media-gateway/packs/pack.zip', Buffer.from('PACKZIP\n'));
  if (consumed === 'valid') writeText(dir, 'media-gateway/media-assets/consumed-jti.tsv', 'jti-aaa\t4102444800\n');
  else if (consumed === 'zero') writeText(dir, 'media-gateway/media-assets/consumed-jti.tsv', '');
  else if (consumed === 'broken') writeText(dir, 'media-gateway/media-assets/consumed-jti.tsv', 'not-a-valid-tsv-line\n');
  // absent: write nothing
  return { dir, deploymentId, epoch, serverPort, gatewayPort, workerPort, mapPublicPort, mapPaperPort };
}
function createSupply(dir, opts = {}) {
  fs.mkdirSync(path.join(dir, 'files'), { recursive: true });
  const files = {
    'media-gateway.secret': SUP.mediaSecret, 'proposal-secret.txt': SUP.proposal, 'kimi-api-key.txt': SUP.kimi,
    'typesafe-api-key.txt': SUP.typesafe, 'sarashina-api-key.txt': SUP.sarashina, 'discord-bot-token.txt': SUP.soundboardBot,
    'discord-webhook.url': 'https://discord.com/api/webhooks/123456789/' + SUP.webhook, 'map-gateway.secret': SUP.mapSecret,
    'discord-oauth.secret': SUP.oauth, 'cookie-signing.secret': SUP.cookie,
  };
  for (const [k, v] of Object.entries(files)) writeText(dir, 'files/' + k, v + '\n');
  if (opts.includeDiscordSrvSecretsFile) writeText(dir, 'files/discordsrv.secrets.ps1', `$BotToken = "${SUP.bot}"\n$GlobalChannelId = "123456789012345678"\n`);
  const inline = { schemaVersion: 1, 'server.properties': {}, 'plugins/FuguCore/config.yml': { 'daily-challenge-secret': SUP.daily }, 'plugins/DiscordSRV/config.yml': { BotToken: SUP.bot } };
  if (!opts.omitRcon) inline['server.properties'] = { 'rcon.password': SUP.rcon };
  writeText(dir, 'inline-secrets.json', JSON.stringify(inline, null, 2) + '\n');
  return dir;
}
function initManaged(target, backupRoot, runId) {
  const cmd = `. ${psQuote(INFRA_PS1)}; $r = Initialize-FuguInfraState -Target ${psQuote(target)} -BackupRoot ${psQuote(backupRoot)} -RunId ${psQuote(runId)} -InitializeInfraState; $r | ConvertTo-Json -Compress`;
  const res = runPsCommand(cmd);
  return expectOk(res, 'Initialize-FuguInfraState ' + runId);
}
function inspectState(target, backupRoot) {
  const cmd = `. ${psQuote(INFRA_PS1)}; $r = Inspect-FuguInfraState -Target ${psQuote(target)} -BackupRoot ${psQuote(backupRoot)}; $r | ConvertTo-Json -Depth 20 -Compress`;
  const res = runPsCommand(cmd);
  return expectOk(res, 'Inspect-FuguInfraState');
}
function runBackup(target, backupRoot, opts = {}) {
  const args = ['-Target', target, '-BackupRoot', backupRoot, '-RunId', opts.runId || ('backup-' + Math.floor(Math.random() * 1e9)), '-CaptureId', opts.captureId || ('capture-' + Math.floor(Math.random() * 1e9))];
  if (opts.cookingEvidencePath) args.push('-CookingJournalEvidencePath', opts.cookingEvidencePath);
  return runPsFile(BACKUP_PS1, args);
}
function runRestore(target, backupRoot, opts = {}) {
  const args = ['-Target', target, '-BackupRoot', backupRoot, '-RunId', opts.runId || ('restore-' + Math.floor(Math.random() * 1e9))];
  if (opts.captureId) args.push('-CaptureId', opts.captureId);
  if (opts.archivePath) args.push('-ArchivePath', opts.archivePath);
  if (opts.supplyDir) args.push('-SupplyDir', opts.supplyDir);
  if (opts.initialize) args.push('-InitializeInfraState');
  if (opts.allowCrossInstance) args.push('-AllowCrossInstance');
  if (opts.recoveryMode) args.push('-RecoveryMode');
  if (opts.approvalId) args.push('-ApprovalId', opts.approvalId);
  return runPsFile(RESTORE_PS1, args);
}
function rewriteManifest(archiveDir, mutate) {
  const mp = path.join(archiveDir, 'backup-manifest.json');
  const manifest = JSON.parse(fs.readFileSync(mp, 'utf8'));
  mutate(manifest);
  fs.writeFileSync(mp, JSON.stringify(manifest, null, 2) + '\n', 'utf8');
  const sha = sha256File(mp);
  const sp = path.join(archiveDir, 'backup-manifest.sha256.json');
  const side = JSON.parse(fs.readFileSync(sp, 'utf8'));
  side.manifestSha256 = sha;
  if ('captureId' in side) side.captureId = manifest.captureId;
  fs.writeFileSync(sp, JSON.stringify(side, null, 2) + '\n', 'utf8');
  return manifest;
}
function mutateArchivedFile(archiveDir, rel, fn) {
  const abs = path.join(archiveDir, 'files', ...rel.split('/'));
  const before = fs.readFileSync(abs);
  const after = fn(before);
  fs.writeFileSync(abs, after);
  rewriteManifest(archiveDir, (m) => {
    for (const f of m.files) if (f.relPath === rel) { f.size = after.length; f.sha256 = sha256Text(after.toString('utf8')); if (Buffer.isBuffer(after)) f.sha256 = crypto.createHash('sha256').update(after).digest('hex'); }
  });
}
function canonicalProofSha(proof) {
  const ordered = {};
  for (const k of Object.keys(proof).sort()) ordered[k] = proof[k];
  return sha256Text(JSON.stringify(ordered));
}
function killProc(proc) {
  if (!proc || proc.killed) return;
  try { proc.kill('SIGKILL'); } catch (_) {}
  try { spawnSync('taskkill', ['/PID', String(proc.pid), '/F', '/T'], { encoding: 'utf8' }); } catch (_) {}
}
async function waitFor(fn, timeoutMs = 8000) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    if (fn()) return true;
    await new Promise((r) => setTimeout(r, 200));
  }
  return fn();
}

let passed = 0;
function test(name, fn) {
  const r = fn();
  if (r && typeof r.then === 'function') return r.then(() => { passed++; console.log(`PASS [${passed}]: ${name}`); });
  passed++;
  console.log(`PASS [${passed}]: ${name}`);
}

async function main() {
  try {
    await test('registry: sqlite 11 (Fugu8+Jobs+Map2), H2 1, secret systems 11, cooking 8/5, worlds 7 exclusions', () => {
      assert.equal(REGISTRY.sqlite.length, 11);
      assert.equal(new Set(REGISTRY.sqlite.map((s) => s.id)).size, 11);
      assert.ok(REGISTRY.sqlite.filter((s) => s.group === 'sidecar-map').length === 2);
      assert.equal(REGISTRY.h2.length, 1);
      const expectedSystems = ['SEC_MEDIA_GW', 'SEC_PROPOSAL', 'SEC_KIMI', 'SEC_TYPESAFE', 'SEC_SARASHINA', 'SEC_COOK_VISUAL', 'SEC_SOUNDBOARD', 'SEC_MEDIA_WEBHOOK', 'SEC_MAP_INTERNAL', 'SEC_MAP_WEB', 'SEC_CORE_MISC'];
      assert.deepEqual(REGISTRY.secretSystems.map((s) => s.id), expectedSystems);
      assert.equal(REGISTRY.secretSystemAggregator.countedAsSystem, false);
      assert.deepEqual(REGISTRY.cookingJournal.recordTypes, ['DELIVERY_PROG', 'DELIVERY_DONE', 'PENDING_DELIVERY', 'HIGH_WATER', 'AI_CHARGE', 'AI_CHARGE_RESOLVED', 'REFUND', 'REFUND_RESOLVED']);
      assert.equal(REGISTRY.cookingJournal.canonicalStates.length, 5);
      assert.deepEqual(REGISTRY.worlds.scanExcludedDirNames, ['plugins', 'logs', 'quarantine', 'plugin-backups', '.fugu-infra', 'media-gateway', 'map-gateway']);
      const nonDbPaths = REGISTRY.nonDb.map((e) => e.relPath);
      for (const must of ['plugins/FuguBags/bags.yml', 'plugins/FuguCooking/cooking-durability-journal.jsonl', 'plugins/FuguMinionBridge/pending/*.txt', 'plugins/FuguRpg/hunt-state.yml', 'plugins/FuguJukebox/data/players/*/settings.json', 'media-gateway/media-assets/consumed-jti.tsv']) {
        assert.ok(nonDbPaths.includes(must), must);
      }
      assert.ok(!nonDbPaths.includes('plugins/FuguCore/evidence/last-claim.json'), 'last-claim must not be a ledger asset');
      assert.ok(REGISTRY.excludedDocumented.entries.some((e) => e.pattern.includes('last-claim.json')));
      assert.equal(REGISTRY.excludedResupplySecret.inlineSecrets.length, 3);
      const consumed = REGISTRY.nonDb.find((e) => e.relPath.endsWith('consumed-jti.tsv'));
      assert.equal(consumed.allowEmptyWhenValid, true);
      const cooking = REGISTRY.nonDb.find((e) => e.relPath.endsWith('cooking-durability-journal.jsonl'));
      assert.equal(cooking.allowEmptyWhenValid, 'conditional');
    });

    await test('sqlite-ops: vacuum/descriptor/checkpoint classification incl. negative values', async () => {
      const dir = path.join(ROOT, 'sqlite-unit');
      fs.mkdirSync(dir, { recursive: true });
      const src = path.join(dir, 'src.db');
      seedDb(src, 'lounge', {});
      const dest = path.join(dir, 'vac.db');
      const snap = sqliteOps.snapshotDb(src, dest, 'fugu_lounge.user_version');
      assert.equal(snap.integrityOk, true);
      assert.equal(snap.userVersion, 3);
      assert.ok(snap.tables.some((t) => t.name === 'lounge_wager_legs'));
      assert.ok(/^[0-9a-f]{64}$/.test(snap.ddlFingerprintSha256));
      assert.equal(sqliteOps.classifyCheckpoint('delete', { busy: 0, log: 0, checkpointed: 0 }).code, 'CHECKPOINT_NOT_APPLICABLE');
      assert.equal(sqliteOps.classifyCheckpoint('wal', { busy: 0, log: -3, checkpointed: -3 }).code, 'CHECKPOINT_NOT_APPLICABLE');
      assert.equal(sqliteOps.classifyCheckpoint('wal', { busy: 2, log: 5, checkpointed: 5 }).code, 'CHECKPOINT_INCOMPLETE');
      assert.equal(sqliteOps.classifyCheckpoint('wal', { busy: 0, log: 5, checkpointed: 4 }).code, 'CHECKPOINT_INCOMPLETE');
      assert.equal(sqliteOps.classifyCheckpoint('wal', { busy: 0, log: 5, checkpointed: 5 }).ok, true);
      // Real WAL db: checkpoint API must apply journal_mode pre-check.
      const walDb = path.join(dir, 'wal.db');
      const wdb = new DatabaseSync(walDb);
      wdb.exec('PRAGMA journal_mode=WAL');
      wdb.exec('CREATE TABLE t(x TEXT)');
      wdb.prepare('INSERT INTO t VALUES (?)').run('hello');
      const cp = sqliteOps.checkpointWal(walDb, 'PASSIVE');
      wdb.close();
      assert.equal(cp.ok, true, JSON.stringify(cp));
      const mem = sqliteOps.classifyCheckpoint('memory', { busy: 0, log: -1, checkpointed: -1 });
      assert.equal(mem.ok, false);
    });

    await test('PowerShell 5.1 syntax parse for all owned ps1 files', () => {
      for (const f of [INFRA_PS1, RESUPPLY_PS1, APPLY_PS1, BACKUP_PS1, RESTORE_PS1]) {
        const cmd = `$errs=$null;$toks=$null;[System.Management.Automation.Language.Parser]::ParseFile(${psQuote(f)},[ref]$toks,[ref]$errs) | Out-Null; if($errs.Count -gt 0){ $errs | ForEach-Object { Write-Error $_.Message }; exit 1 }`;
        const res = runPsCommand(cmd);
        assert.equal(res.status, 0, f + ': ' + res.stderr);
      }
    });

    // ---- Build the principal source fixture ----
    const sourceTarget = path.join(ROOT, 'source-target');
    const backupRoot = path.join(ROOT, 'backup-main');
    const supplyMain = path.join(ROOT, 'supply-main');
    createTarget(sourceTarget, {});
    createSupply(supplyMain, {});
    // Pre-init copy for recovery-target construction later.
    const preInitSource = path.join(ROOT, 'preinit-source');
    fs.cpSync(sourceTarget, preInitSource, { recursive: true });

    await test('generationId: non-secret change differs, masked secret change stable, duplicate YAML refused', () => {
      const compute = () => {
        const cmd = `. ${psQuote(INFRA_PS1)}; $r = Get-FuguGenerationId -Target ${psQuote(sourceTarget)} -DeploymentId ${psQuote(DEP_A)}; $r | ConvertTo-Json -Compress`;
        const res = runPsCommand(cmd);
        return expectOk(res, 'Get-FuguGenerationId');
      };
      const base = compute().generationId;
      const serverPropsAbs = path.join(sourceTarget, 'server.properties');
      const propsBefore = fs.readFileSync(serverPropsAbs, 'utf8');
      fs.writeFileSync(serverPropsAbs, propsBefore.replace('motd=id-synthetic', 'motd=changed-motd'));
      const changed = compute().generationId;
      assert.notEqual(changed, base);
      fs.writeFileSync(serverPropsAbs, propsBefore);
      const coreCfgAbs = path.join(sourceTarget, 'plugins', 'FuguCore', 'config.yml');
      const coreBefore = fs.readFileSync(coreCfgAbs, 'utf8');
      fs.writeFileSync(coreCfgAbs, coreBefore.replace(SRC.daily, 'SRC-DAILY-CANARY-DIFFERENT-99'));
      const secretChanged = compute().generationId;
      assert.equal(secretChanged, base, 'masked secret value must not affect generationId');
      fs.writeFileSync(coreCfgAbs, coreBefore);
      fs.writeFileSync(coreCfgAbs, coreBefore + 'enabled: true\nenabled: true\n');
      const dupRes = runPsCommand(`. ${psQuote(INFRA_PS1)}; Get-FuguGenerationId -Target ${psQuote(sourceTarget)} -DeploymentId ${psQuote(DEP_A)} | ConvertTo-Json -Compress`);
      expectFail(dupRes, 'duplicate YAML generationId', /CANONICAL_YAML|DUPLICATE|duplicate/i);
      fs.writeFileSync(coreCfgAbs, coreBefore);
    });

    await test('inspect truth table: FRESH_INIT / LEGACY / E0B1H1 dirty / E0B1H0 / E0B0H1 / C1 corrupt', () => {
      const comboBackup = path.join(ROOT, 'combo-backup');
      fs.mkdirSync(comboBackup, { recursive: true });
      const fresh = path.join(ROOT, 'combo-fresh');
      fs.mkdirSync(fresh, { recursive: true });
      assert.equal(inspectState(fresh, comboBackup).classification, 'FRESH_INIT');
      const legacy = path.join(ROOT, 'combo-legacy');
      seedDb(path.join(legacy, 'plugins', 'FuguCore', 'fugu-core.db'), 'core', { deploymentId: DEP_A, epoch: 2 });
      assert.equal(inspectState(legacy, comboBackup).classification, 'LEGACY_ADOPT_CANDIDATE');
      const e0b1h1 = path.join(ROOT, 'combo-e0b1h1');
      fs.mkdirSync(e0b1h1, { recursive: true });
      initManaged(e0b1h1, comboBackup, 'combo-init-e0b1h1');
      const inspDirty = inspectState(e0b1h1, comboBackup);
      assert.equal(inspDirty.classification, 'DIRTY_ABORTED');
      assert.deepEqual([inspDirty.predicates.E, inspDirty.predicates.B, inspDirty.predicates.H], [0, 1, 1]);
      const e0b1h0 = path.join(ROOT, 'combo-e0b1h0');
      fs.mkdirSync(path.join(e0b1h0, '.fugu-infra'), { recursive: true });
      writeText(e0b1h0, '.fugu-infra/instance-bootstrap.json', JSON.stringify({ schemaVersion: 1, instanceId: instanceIdFor(e0b1h0), backupRoot: comboBackup, controllerMode: 'local-only', controllerId: 'local-controller', createdAtUtc: '2026-01-01T00:00:00Z' }) + '\n');
      assert.equal(inspectState(e0b1h0, comboBackup).classification, 'DIRTY_ABORTED');
      const e0b0h1 = path.join(ROOT, 'combo-e0b0h1');
      fs.mkdirSync(e0b0h1, { recursive: true });
      const hwmPath = path.join(comboBackup, 'state', instanceIdFor(e0b0h1) + '-epoch-hwm.json');
      fs.mkdirSync(path.dirname(hwmPath), { recursive: true });
      fs.writeFileSync(hwmPath, JSON.stringify({ schemaVersion: 1, instanceId: instanceIdFor(e0b0h1), committedEpoch: 0, state: 'IDLE', reservedEpoch: null, reservedRunId: null, reservedAtUtc: null, lastCommittedRunId: null, lastCommittedAtUtc: null, lastProofSha256: '0'.repeat(64), updatedAtUtc: '2026-01-01T00:00:00Z' }) + '\n');
      assert.equal(inspectState(e0b0h1, comboBackup).classification, 'DIRTY_ABORTED');
      // C1 corrupt desired-state on the (still pre-init) source fixture
      const desiredAbs = path.join(sourceTarget, 'controller', 'desired-state.json');
      const desiredBefore = fs.readFileSync(desiredAbs);
      fs.writeFileSync(desiredAbs, '{broken-json');
      const inspC1 = inspectState(sourceTarget, backupRoot);
      assert.ok(inspC1.corruptFiles.includes('desired-state.json'));
      assert.equal(inspC1.classification, 'DIRTY_ABORTED');
      fs.writeFileSync(desiredAbs, desiredBefore);
    });

    initManaged(sourceTarget, backupRoot, 'init-source-main');
    await test('post-init inspect is MANAGED', () => {
      const insp = inspectState(sourceTarget, backupRoot);
      assert.equal(insp.classification, 'MANAGED');
      assert.deepEqual([insp.predicates.E, insp.predicates.B, insp.predicates.H, insp.predicates.C], [1, 1, 1, 0]);
    });

    await test('backup refuses slot-1 and production paths without writing', () => {
      const r1 = runPsFile(BACKUP_PS1, ['-Target', 'C:\\Users\\12100f\\Desktop\\26.2', '-BackupRoot', backupRoot, '-RunId', 'backup-slot1-x', '-CaptureId', 'capture-slot1-x']);
      expectFail(r1, 'slot-1 backup', /VERIFY_SLOT_1_PROTECTED|TARGET_REFUSED/);
      const r2 = runPsFile(BACKUP_PS1, ['-Target', 'C:\\Users\\12100f\\Desktop\\26.2 - \u30B3\u30D4\u30FC', '-BackupRoot', backupRoot, '-RunId', 'backup-prod-x', '-CaptureId', 'capture-prod-x']);
      expectFail(r2, 'production backup', /PRODUCTION_PROTECTED|TARGET_REFUSED/);
    });

    let captureMain = null, manifestMain = null, manifestShaMain = null, archiveMain = null;
    await test('COMPLETE_COLD backup: manifest, masked inline secrets, descriptors, exclusions, cooking/consumed, ledger separation, canary scan', () => {
      const res = runBackup(sourceTarget, backupRoot, { runId: 'backup-main-1', captureId: 'capture-main-1' });
      const out = expectOk(res, 'backup main');
      assert.equal(out.generationClass, 'COMPLETE_COLD');
      captureMain = 'capture-main-1';
      archiveMain = path.join(backupRoot, 'captures', captureMain);
      manifestMain = JSON.parse(fs.readFileSync(path.join(archiveMain, 'backup-manifest.json'), 'utf8'));
      const side = JSON.parse(fs.readFileSync(path.join(archiveMain, 'backup-manifest.sha256.json'), 'utf8'));
      manifestShaMain = side.manifestSha256;
      assert.equal(manifestShaMain, sha256File(path.join(archiveMain, 'backup-manifest.json')));
      assert.equal(manifestMain.generationClass, 'COMPLETE_COLD');
      assert.equal(manifestMain.highestControlEpoch, 5);
      assert.ok(!('fullRestoreVerified' in manifestMain), 'manifest must not prewrite future facts');
      assert.ok(!('opLockReleasedAtUtc' in manifestMain));
      assert.ok(!('remoteReadbackVerified' in manifestMain));
      assert.ok(!('manifestEpoch' in manifestMain));
      const fileRels = manifestMain.files.map((f) => f.relPath);
      for (const e of REGISTRY.sqlite) assert.ok(fileRels.includes(e.relPath), 'sqlite in archive: ' + e.relPath);
      assert.ok(fileRels.includes('plugins/AxMinions/data.mv.db'));
      assert.ok(fileRels.includes('world/level.dat') && fileRels.includes('world_nether/level.dat') && fileRels.includes('world_the_end/level.dat') && fileRels.includes('fugu_hunt_arena/level.dat'));
      assert.ok(!fileRels.includes('plugins/FuguCore/evidence/last-claim.json'));
      assert.ok(!fileRels.some((r) => r.endsWith('.secret') || r.includes('proposal-secret') || r.startsWith('logs/')));
      const maskedKeys = manifestMain.maskedInlineSecrets.map((m) => m.key).sort();
      assert.deepEqual(maskedKeys, ['BotToken', 'daily-challenge-secret', 'rcon.password']);
      const archivedCore = readText(archiveMain, 'files/plugins/FuguCore/config.yml');
      assert.ok(archivedCore.includes('__RESUPPLY_REQUIRED__'));
      assert.equal(manifestMain.dbDescriptors.length, 11);
      const byId = {};
      for (const d of manifestMain.dbDescriptors) byId[d.id] = d;
      assert.equal(byId['fugu-lounge'].userVersion, 3);
      assert.equal(byId['fugu-market'].userVersion, 4);
      assert.equal(byId['fugu-auction'].userVersion, 2);
      assert.equal(byId['fugu-fishing'].userVersion, 2);
      assert.ok(byId['fugu-core'].schemaHistoryMax >= 14);
      assert.ok(byId['fugu-map'].schemaMetaVersion >= 1);
      assert.equal(manifestMain.cookingValidation.valid, true);
      assert.ok(manifestMain.cookingValidation.unresolved.journalOnlyPendingDeliveries.includes('9'));
      assert.equal(manifestMain.consumedJtiValidation.valid, true);
      assert.ok(manifestMain.excluded.some((x) => x.category === 'excluded-documented' && x.relPath.includes('last-claim.json')));
      assert.ok(manifestMain.excluded.some((x) => x.category === 'excluded-resupply-secret'));
      // Ledger separation
      const ledgerPath = path.join(backupRoot, 'verification-ledger', captureMain, 'backup', 'backup-main-1.json');
      const ledger = JSON.parse(fs.readFileSync(ledgerPath, 'utf8'));
      assert.equal(ledger.manifestEpoch, 5);
      assert.equal(ledger.manifestSha256, manifestShaMain);
      // Canary scan over the whole archive
      const walkAll = (d) => fs.readdirSync(d, { withFileTypes: true }).flatMap((e) => e.isDirectory() ? walkAll(path.join(d, e.name)) : [path.join(d, e.name)]);
      for (const abs of walkAll(archiveMain)) {
        const buf = fs.readFileSync(abs);
        for (const c of canaries) assert.ok(!buf.includes(Buffer.from(c)), `canary in archive file ${path.relative(archiveMain, abs)}`);
      }
    });

    await test('restore to FRESH_INIT isolated target with archiveEpoch > fresh HWM floor, 3-way checks, secrets, guarded start', () => {
      const freshTarget = path.join(ROOT, 'restore-fresh');
      fs.mkdirSync(freshTarget, { recursive: true });
      const res = runRestore(freshTarget, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-fresh-1' });
      const out = expectOk(res, 'restore fresh');
      assert.equal(out.controlEpoch, 6, 'fresh floor=5 then reserve=6');
      const freshId = instanceIdFor(freshTarget);
      const hwm = JSON.parse(fs.readFileSync(path.join(backupRoot, 'state', freshId + '-epoch-hwm.json'), 'utf8'));
      assert.equal(hwm.committedEpoch, 6);
      assert.equal(hwm.state, 'COMMITTED');
      const proofHist = path.join(backupRoot, 'state', freshId, 'proof-history', '6.json');
      const proof = JSON.parse(fs.readFileSync(proofHist, 'utf8'));
      assert.equal(proof.prevProofSha256, '0'.repeat(64));
      assert.equal(canonicalProofSha(proof), hwm.lastProofSha256);
      const desired = JSON.parse(readText(freshTarget, 'controller/desired-state.json'));
      assert.equal(desired.desiredState, 'ACTIVE');
      assert.equal(desired.controlEpoch, 6);
      assert.equal(desired.deploymentId, DEP_A);
      const genState = JSON.parse(readText(freshTarget, '.fugu-infra/generation-state.json'));
      assert.equal(genState.state, 'COMMITTED');
      assert.equal(genState.generationId, manifestMain.generationId);
      const maint = JSON.parse(readText(freshTarget, '.fugu-infra/maintenance.lock.json'));
      assert.equal(maint.state, 'CLEAR');
      // DB balance / world playerdata / pending ledger three-way
      const db = new DatabaseSync(path.join(freshTarget, 'plugins', 'FuguCore', 'fugu-core.db'), { readOnly: true });
      try {
        const row = db.prepare("SELECT balance_cents FROM player_marker WHERE player_id='fugubot1'").get();
        assert.equal(row.balance_cents, 12345);
      } finally { db.close(); }
      assert.equal(sha256File(path.join(freshTarget, 'world', 'playerdata', PLAYER_UUID + '.dat')), sha256File(path.join(sourceTarget, 'world', 'playerdata', PLAYER_UUID + '.dat')));
      assert.ok(readText(freshTarget, 'plugins/FuguMinionBridge/pending/op-seed.txt').includes('operationId=op-minion-1'));
      const cdb = new DatabaseSync(path.join(freshTarget, 'plugins', 'FuguCooking', 'cooking.db'), { readOnly: true });
      try {
        assert.equal(cdb.prepare('SELECT COUNT(*) AS c FROM pending_deliveries').get().c, 2);
        const lounge = new DatabaseSync(path.join(freshTarget, 'plugins', 'FuguLounge', 'lounge.db'), { readOnly: true });
        try { assert.equal(lounge.prepare('PRAGMA user_version').get().user_version ?? lounge.prepare('PRAGMA user_version').get()[Object.keys(lounge.prepare('PRAGMA user_version').get())[0]], 3); } finally { lounge.close(); }
      } finally { cdb.close(); }
      const journal = readText(freshTarget, 'plugins/FuguCooking/cooking-durability-journal.jsonl');
      assert.ok(journal.includes('PENDING_DELIVERY\t9\t'));
      // Secrets resupplied from supply (not source values)
      assert.ok(readText(freshTarget, 'plugins/DiscordSRV/config.yml').includes(SUP.bot));
      assert.ok(readText(freshTarget, 'plugins/FuguCore/config.yml').includes(SUP.daily));
      assert.ok(readText(freshTarget, 'server.properties').includes('rcon.password=' + SUP.rcon));
      assert.equal(readText(freshTarget, 'media-gateway/media-gateway.secret').trim(), SUP.mediaSecret);
      assert.equal(readText(freshTarget, 'map-gateway/map-gateway.secret').trim(), readText(freshTarget, 'plugins/FuguMap/map-gateway.secret').trim());
      assert.ok(!readText(freshTarget, 'plugins/FuguCore/config.yml').includes('__RESUPPLY_REQUIRED__'));
      // Guarded start with a synthetic short-lived process writing a marker
      const fakeServer = path.join(ROOT, 'fake-server.mjs');
      fs.writeFileSync(fakeServer, "import fs from 'node:fs'; fs.writeFileSync(process.argv[2], 'started'); console.log('fake-server');\n");
      const guardCmd = `. ${psQuote(INFRA_PS1)}; $r = Invoke-FuguGuardedStart -Target ${psQuote(freshTarget)} -FilePath ${psQuote(process.execPath)} -ArgumentList @(${psQuote(fakeServer)}, ${psQuote(path.join(freshTarget, 'guard-marker.txt'))}) -RunId 'guard-fresh-1' -RegistrationMarkerRelPath 'guard-marker.txt'; $r | ConvertTo-Json -Compress`;
      const gRes = runPsCommand(guardCmd);
      const gOut = expectOk(gRes, 'guarded start');
      assert.equal(gOut.registrationVerified, true);
      assert.ok(fs.existsSync(path.join(freshTarget, 'guard-marker.txt')));
    });

    await test('second restore of same capture keeps distinct ledger run and advances epoch', () => {
      const freshTarget = path.join(ROOT, 'restore-fresh');
      const res = runRestore(freshTarget, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-fresh-2', allowCrossInstance: true });
      const out = expectOk(res, 'restore second');
      assert.equal(out.controlEpoch, 7);
      const ledgerDir = path.join(backupRoot, 'verification-ledger', captureMain, 'restore');
      const files = fs.readdirSync(ledgerDir).sort();
      assert.deepEqual(files, ['restore-fresh-1.json', 'restore-fresh-2.json']);
    });

    await test('restore into existing MANAGED target reverts data and stays monotonic', () => {
      const target2 = path.join(ROOT, 'restore-managed-target');
      fs.cpSync(preInitSource, target2, { recursive: true });
      const gs = JSON.parse(readText(target2, '.fugu-infra/generation-state.json'));
      gs.instanceId = instanceIdFor(target2);
      writeText(target2, '.fugu-infra/generation-state.json', JSON.stringify(gs, null, 2) + '\n');
      initManaged(target2, backupRoot, 'init-target2');
      const db = new DatabaseSync(path.join(target2, 'plugins', 'FuguCore', 'fugu-core.db'));
      db.prepare("UPDATE player_marker SET balance_cents=999 WHERE player_id='fugubot1'").run();
      db.close();
      const res = runRestore(target2, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-managed-1', allowCrossInstance: true });
      const out = expectOk(res, 'restore managed');
      assert.ok(out.controlEpoch >= 6);
      const db2 = new DatabaseSync(path.join(target2, 'plugins', 'FuguCore', 'fugu-core.db'), { readOnly: true });
      try { assert.equal(db2.prepare("SELECT balance_cents FROM player_marker WHERE player_id='fugubot1'").get().balance_cents, 12345); } finally { db2.close(); }
    });

    // ---- Backup negative/positive variants ----
    function variantBackup(name, createOpts, mutate, backupOpts = {}) {
      const dir = path.join(ROOT, 'variant-' + name);
      createTarget(dir, createOpts);
      if (mutate) mutate(dir);
      const br = path.join(ROOT, 'backups-' + name);
      initManaged(dir, br, 'init-' + name);
      const res = runBackup(dir, br, { runId: 'backup-' + name, captureId: 'capture-' + name, ...backupOpts });
      return { dir, br, res };
    }
    await test('backup negatives: missing DB, zero-byte, unclassified, empty level-name, missing world', () => {
      let v = variantBackup('missingdb', {}, (d) => fs.unlinkSync(path.join(d, 'plugins', 'FuguMarket', 'market.db')));
      expectFail(v.res, 'missing market.db', /MISSING_REQUIRED/);
      assert.ok(!fs.existsSync(path.join(v.br, 'captures', 'capture-missingdb')));
      v = variantBackup('zerobyte', {}, (d) => fs.writeFileSync(path.join(d, 'plugins', 'FuguBags', 'bags.yml'), ''));
      expectFail(v.res, 'zero bags', /ZERO_BYTE/);
      v = variantBackup('unclassified', {}, (d) => writeText(d, 'plugins/FuguCore/mystery-state.yml', 'x: 1\n'));
      expectFail(v.res, 'unclassified', /UNCLASSIFIED_ASSET/);
      v = variantBackup('levelname', { levelName: '' }, null);
      expectFail(v.res, 'empty level-name', /LEVEL_NAME_INVALID/);
      v = variantBackup('missingworld', { omitWorlds: ['world_the_end'] }, null);
      expectFail(v.res, 'missing world_the_end', /MISSING_REQUIRED.*world_the_end/);
      // Variable effective root escaping the target must fail closed.
      const mapCfg = path.join(v.dir, 'plugins', 'FuguMap', 'config.yml');
      const before = fs.readFileSync(mapCfg, 'utf8');
      fs.writeFileSync(mapCfg, before + 'sessionsDbPath: C:/Windows/evil-sessions.db\n');
      const r2 = runBackup(v.dir, v.br, { runId: 'backup-varroot', captureId: 'capture-varroot' });
      expectFail(r2, 'variable root escape', /EFFECTIVE_PATH_UNRESOLVED/);
      fs.writeFileSync(mapCfg, before);
    });

    await test('consumed-jti absent/zero pass; broken fails', () => {
      let v = variantBackup('consumed-absent', { consumed: 'absent' }, null);
      expectOk(v.res, 'consumed absent backup');
      v = variantBackup('consumed-zero', { consumed: 'zero' }, null);
      expectOk(v.res, 'consumed zero backup');
      v = variantBackup('consumed-broken', { consumed: 'broken' }, null);
      expectFail(v.res, 'consumed broken', /CONSUMED_JTI_INVALID/);
    });

    await test('cooking journal: empty without evidence fails, with evidence passes, orphan prog and HIGH_WATER regression fail', () => {
      let v = variantBackup('cooking-empty-noev', { cooking: 'empty' }, null);
      expectFail(v.res, 'cooking empty no evidence', /COOKING_JOURNAL_INVALID|COOKING_JOURNAL_EMPTY_UNVERIFIED/);
      const evidencePath = path.join(ROOT, 'cooking-evidence.json');
      fs.writeFileSync(evidencePath, JSON.stringify({ kind: 'GENUINE_FIRST_RUN', journalAbsentOrZeroConfirmed: true, journalOnlyPendingLossExcluded: true, validConsumptionHistoryPreserved: true }) + '\n');
      v = variantBackup('cooking-empty-ev', { cooking: 'empty' }, null, { cookingEvidencePath: evidencePath });
      const out = expectOk(v.res, 'cooking empty with evidence');
      assert.equal(out.generationClass, 'COMPLETE_COLD');
      const man = JSON.parse(fs.readFileSync(path.join(v.br, 'captures', 'capture-cooking-empty-ev', 'backup-manifest.json'), 'utf8'));
      assert.equal(man.cookingValidation.code, 'COOKING_JOURNAL_EMPTY_CONDITIONALLY_VALID');
      v = variantBackup('cooking-orphan', { cooking: 'invalid-prog' }, null);
      expectFail(v.res, 'cooking orphan DELIVERY_PROG', /COOKING_JOURNAL_INVALID/);
      v = variantBackup('cooking-highwater', { cooking: 'highwater-bad' }, null);
      expectFail(v.res, 'cooking HIGH_WATER regression', /COOKING_JOURNAL_INVALID/);
    });

    await test('custom level-name derived worlds are captured', () => {
      const v = variantBackup('customlevel', { levelName: 'custom_world' }, null);
      expectOk(v.res, 'custom level backup');
      const man = JSON.parse(fs.readFileSync(path.join(v.br, 'captures', 'capture-customlevel', 'backup-manifest.json'), 'utf8'));
      const names = man.worlds.map((w) => w.name);
      assert.ok(names.includes('custom_world') && names.includes('custom_world_nether') && names.includes('custom_world_the_end'));
      assert.ok(!names.includes('plugins') && !names.includes('logs'));
    });

    await test('HWM_RECOVERY floor (preserved+independent), corrupt preserved refusal, reservation non-reuse', () => {
      const recTarget = path.join(ROOT, 'recovery-target');
      fs.cpSync(preInitSource, recTarget, { recursive: true });
      const gs = JSON.parse(readText(recTarget, '.fugu-infra/generation-state.json'));
      gs.instanceId = instanceIdFor(recTarget);
      writeText(recTarget, '.fugu-infra/generation-state.json', JSON.stringify(gs, null, 2) + '\n');
      const recBackup = path.join(ROOT, 'backup-recovery');
      initManaged(recTarget, recBackup, 'init-recovery');
      const recId = instanceIdFor(recTarget);
      fs.unlinkSync(path.join(recBackup, 'state', recId + '-epoch-hwm.json'));
      let insp = inspectState(recTarget, recBackup);
      assert.equal(insp.classification, 'HWM_RECOVERY');
      // Corrupt preserved source must refuse reconstruction.
      const preservedBadDir = path.join(recBackup, 'state', recId, 'preserved', 'run-bad');
      fs.mkdirSync(preservedBadDir, { recursive: true });
      fs.writeFileSync(path.join(preservedBadDir, 'pre-state.json'), '{broken');
      insp = inspectState(recTarget, recBackup);
      const badCmd = `. ${psQuote(INFRA_PS1)}; Reconstruct-FuguHwmFloor -Target ${psQuote(recTarget)} -BackupRoot ${psQuote(recBackup)} -ApprovalId 'approval-test-1' -InspectReportSha256 ${psQuote(insp.inspectReportSha256)} | ConvertTo-Json -Compress`;
      expectFail(runPsCommand(badCmd), 'corrupt preserved floor', /EPOCH_SOURCE_CORRUPT/);
      // Repair: valid preserved (8) and independent reservation (9).
      fs.rmSync(preservedBadDir, { recursive: true, force: true });
      writeText(recBackup, `state/${recId}/preserved/run-ok/pre-state.json`, JSON.stringify({ schemaVersion: 1, runId: 'run-ok', instanceId: recId, preMaxEpoch: 8 }) + '\n');
      writeText(recBackup, `state/${recId}/epoch-reservations/run-ind.json`, JSON.stringify({ schemaVersion: 1, instanceId: recId, runId: 'run-ind', reservedEpoch: 9, reservedAtUtc: '2026-01-01T00:00:00Z' }) + '\n');
      insp = inspectState(recTarget, recBackup);
      const okCmd = `. ${psQuote(INFRA_PS1)}; $r = Reconstruct-FuguHwmFloor -Target ${psQuote(recTarget)} -BackupRoot ${psQuote(recBackup)} -ApprovalId 'approval-test-1' -InspectReportSha256 ${psQuote(insp.inspectReportSha256)}; $r | ConvertTo-Json -Compress`;
      const recOut = expectOk(runPsCommand(okCmd), 'HWM floor reconstruction');
      assert.equal(recOut.floor, 9);
      const hwm = JSON.parse(fs.readFileSync(path.join(recBackup, 'state', recId + '-epoch-hwm.json'), 'utf8'));
      assert.equal(hwm.state, 'RECOVERED');
      assert.equal(hwm.committedEpoch, 9);
      // Reservation non-reuse: reserve, abandon (RESERVED remains), reserve again.
      const reserveOnce = (runId) => {
        const cmd = `. ${psQuote(INFRA_PS1)}; $op = Enter-FuguOpLock -Target ${psQuote(recTarget)} -RunId ${psQuote(runId)}; $hw = Enter-FuguHwmLock -BackupRoot ${psQuote(recBackup)} -InstanceId ${psQuote(recId)} -RunId ${psQuote(runId)}; try { $r = Reserve-FuguControlEpoch -Target ${psQuote(recTarget)} -BackupRoot ${psQuote(recBackup)} -RunId ${psQuote(runId)}; $r | ConvertTo-Json -Compress } finally { Release-FuguHwmLock -Lock $hw; Release-FuguOpLock -Lock $op }`;
        return expectOk(runPsCommand(cmd), 'reserve ' + runId);
      };
      const rA = reserveOnce('reserve-a');
      assert.equal(rA.reservedControlEpoch, 10);
      const rB = reserveOnce('reserve-b');
      assert.equal(rB.reservedControlEpoch, 11, 'abandoned RESERVED must not be reused');
      // Independent-only reservation at 20 raises the next candidate.
      writeText(recBackup, `state/${recId}/epoch-reservations/run-ind-only.json`, JSON.stringify({ schemaVersion: 1, instanceId: recId, runId: 'run-ind-only', reservedEpoch: 20, reservedAtUtc: '2026-01-01T00:00:00Z' }) + '\n');
      const rC = reserveOnce('reserve-c');
      assert.equal(rC.reservedControlEpoch, 21);
      // HWM-only RESERVED at 30 raises the next candidate.
      const hwmNow = JSON.parse(fs.readFileSync(path.join(recBackup, 'state', recId + '-epoch-hwm.json'), 'utf8'));
      hwmNow.state = 'RESERVED'; hwmNow.reservedEpoch = 30; hwmNow.reservedRunId = 'ghost-run';
      fs.writeFileSync(path.join(recBackup, 'state', recId + '-epoch-hwm.json'), JSON.stringify(hwmNow, null, 2) + '\n');
      const rD = reserveOnce('reserve-d');
      assert.equal(rD.reservedControlEpoch, 31);
    });

    await test('secret-resupply: missing/unknown keys fail closed without writes; enable-rcon=false cleanup; token inheritance', () => {
      const t = path.join(ROOT, 'resupply-target');
      fs.cpSync(preInitSource, t, { recursive: true });
      const gs = JSON.parse(readText(t, '.fugu-infra/generation-state.json'));
      gs.instanceId = instanceIdFor(t);
      writeText(t, '.fugu-infra/generation-state.json', JSON.stringify(gs, null, 2) + '\n');
      const br = path.join(ROOT, 'backups-resupply');
      initManaged(t, br, 'init-resupply');
      const before = snapshotTree(t);
      const supplyBad = path.join(ROOT, 'supply-bad-missing');
      fs.cpSync(supplyMain, supplyBad, { recursive: true });
      fs.unlinkSync(path.join(supplyBad, 'files', 'kimi-api-key.txt'));
      let res = runPsFile(RESUPPLY_PS1, ['-Target', t, '-SupplyDir', supplyBad, '-RunId', 'resupply-missing-1']);
      expectFail(res, 'resupply missing kimi', /RESUPPLY_KEY_MISSING/);
      assert.deepEqual(snapshotTree(t), before);
      const supplyUnknown = path.join(ROOT, 'supply-bad-unknown');
      fs.cpSync(supplyMain, supplyUnknown, { recursive: true });
      writeText(supplyUnknown, 'files/evil.txt', 'x\n');
      res = runPsFile(RESUPPLY_PS1, ['-Target', t, '-SupplyDir', supplyUnknown, '-RunId', 'resupply-unknown-1']);
      expectFail(res, 'resupply unknown file', /RESUPPLY_UNKNOWN_KEY/);
      assert.deepEqual(snapshotTree(t), before);
      const supplyUnknownInline = path.join(ROOT, 'supply-bad-inline');
      fs.cpSync(supplyMain, supplyUnknownInline, { recursive: true });
      const inlineBad = JSON.parse(readText(supplyUnknownInline, 'inline-secrets.json'));
      inlineBad['plugins/FuguCore/config.yml'].bogus = 'x';
      writeText(supplyUnknownInline, 'inline-secrets.json', JSON.stringify(inlineBad, null, 2) + '\n');
      res = runPsFile(RESUPPLY_PS1, ['-Target', t, '-SupplyDir', supplyUnknownInline, '-RunId', 'resupply-unknown-2']);
      expectFail(res, 'resupply unknown inline key', /RESUPPLY_UNKNOWN_KEY/);
      assert.deepEqual(snapshotTree(t), before);
      // enable-rcon=false: rcon supply not required, placeholder cleared to empty.
      const propsAbs = path.join(t, 'server.properties');
      const propsOrig = fs.readFileSync(propsAbs, 'utf8');
      fs.writeFileSync(propsAbs, propsOrig.replace('enable-rcon=true', 'enable-rcon=false').replace(new RegExp(SRC.rcon.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')), '__RESUPPLY_REQUIRED__'));
      res = runPsFile(RESUPPLY_PS1, ['-Target', t, '-SupplyDir', supplyMain, '-RunId', 'resupply-rconfalse-1']);
      expectFail(res, 'rcon supplied while disabled', /RESUPPLY_UNKNOWN_KEY/);
      const supplyNoRcon = path.join(ROOT, 'supply-nocon');
      createSupply(supplyNoRcon, { omitRcon: true });
      res = runPsFile(RESUPPLY_PS1, ['-Target', t, '-SupplyDir', supplyNoRcon, '-RunId', 'resupply-rconfalse-2']);
      expectOk(res, 'resupply enable-rcon=false');
      const propsAfter = fs.readFileSync(propsAbs, 'utf8');
      assert.ok(propsAfter.includes('rcon.password=\n') || propsAfter.includes('rcon.password=\r\n'));
      assert.ok(!propsAfter.includes('__RESUPPLY_REQUIRED__'));
      // slot-1 refusal
      res = runPsFile(RESUPPLY_PS1, ['-Target', 'C:\\Users\\12100f\\Desktop\\26.2', '-SupplyDir', supplyMain, '-RunId', 'resupply-slot1']);
      expectFail(res, 'resupply slot-1', /VERIFY_SLOT_1_PROTECTED|TARGET_REFUSED/);
      // Token inheritance within one session, then wrong token.
      fs.writeFileSync(propsAbs, propsOrig);
      const inheritCmd = `. ${psQuote(INFRA_PS1)}; $lock = Enter-FuguOpLock -Target ${psQuote(t)} -RunId 'token-holder-1'; try { & ${psQuote(RESUPPLY_PS1)} -Target ${psQuote(t)} -SupplyDir ${psQuote(supplyMain)} -RunId 'token-holder-1' } finally { Release-FuguOpLock -Lock $lock }`;
      const inhRes = runPsCommand(inheritCmd);
      expectOk(inhRes, 'resupply token inheritance');
      assert.ok(readText(t, 'plugins/FuguCore/config.yml').includes(SUP.daily));
      const wrongCmd = `. ${psQuote(INFRA_PS1)}; $lock = Enter-FuguOpLock -Target ${psQuote(t)} -RunId 'token-holder-2'; try { $env:FUGU_OP_LOCK_TOKEN = 'bogus:deadbeef'; & ${psQuote(RESUPPLY_PS1)} -Target ${psQuote(t)} -SupplyDir ${psQuote(supplyMain)} -RunId 'token-holder-2' } finally { Remove-Item Env:FUGU_OP_LOCK_TOKEN -ErrorAction SilentlyContinue; Release-FuguOpLock -Lock $lock }`;
      const wrongRes = runPsCommand(wrongCmd);
      expectFail(wrongRes, 'resupply wrong token', /OP_LOCK_BUSY/);
    });

    await test('apply-discordsrv-secrets: mandatory params, slot-1 refusal, manual positive without output leak', () => {
      const secretsFile = path.join(ROOT, 'discord-secrets-manual.ps1');
      fs.writeFileSync(secretsFile, `$BotToken = "${SUP.manualBot}"\n$GlobalChannelId = "123456789012345678"\n`);
      canary(SUP.manualBot);
      let res = spawnSync('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', APPLY_PS1, '-SecretsFile', secretsFile], { encoding: 'utf8' });
      assertNoCanary(res.stdout + res.stderr, 'apply mandatory');
      assert.notEqual(res.status, 0);
      res = runPsFile(APPLY_PS1, ['-Target', 'C:\\Users\\12100f\\Desktop\\26.2', '-SecretsFile', secretsFile, '-RunId', 'manual-slot1']);
      expectFail(res, 'apply slot-1', /VERIFY_SLOT_1_PROTECTED|TARGET_REFUSED/);
      const t = path.join(ROOT, 'resupply-target');
      res = runPsFile(APPLY_PS1, ['-Target', t, '-SecretsFile', secretsFile, '-RunId', 'manual-pos-1']);
      expectOk(res, 'apply discordsrv manual');
      assert.ok(readText(t, 'plugins/DiscordSRV/config.yml').includes(SUP.manualBot));
    });

    await test('Step2 crash closure: planned-state validation refuses crafted missing key pre-write; unknown surplus leaves maintenance closed; other run/different archive refused; same run resumes', () => {
      const craftedId = 'capture-crafted-1';
      const craftedDir = path.join(backupRoot, 'captures', craftedId);
      fs.cpSync(archiveMain, craftedDir, { recursive: true });
      rewriteManifest(craftedDir, (m) => { m.captureId = craftedId; });
      mutateArchivedFile(craftedDir, 'plugins/FuguCore/config.yml', (buf) => Buffer.from(buf.toString('utf8').split('\n').filter((l) => !l.startsWith('daily-challenge-secret')).join('\n')));
      const crashFresh = path.join(ROOT, 'crash-fresh-target');
      fs.mkdirSync(crashFresh, { recursive: true });
      const craftedRes = runRestore(crashFresh, backupRoot, { captureId: craftedId, supplyDir: supplyMain, runId: 'restore-crafted-1' });
      expectFail(craftedRes, 'crafted restore missing target key (planned final state)', /MISSING_TARGET_KEY/);
      assert.deepEqual(snapshotTree(crashFresh), {}, 'planned validation must fail before any target write');
      // A second valid archive copy for the different-capture continuation check.
      const altId = 'capture-alt-1';
      const altDir = path.join(backupRoot, 'captures', altId);
      fs.cpSync(archiveMain, altDir, { recursive: true });
      rewriteManifest(altDir, (m) => { m.captureId = altId; });
      // Crash closure via a managed target with an unknown surplus (Step 1 done, Step 2 stops).
      const crashTarget = path.join(ROOT, 'crash-target');
      fs.cpSync(preInitSource, crashTarget, { recursive: true });
      const gsCrash = JSON.parse(readText(crashTarget, '.fugu-infra/generation-state.json'));
      gsCrash.instanceId = instanceIdFor(crashTarget);
      writeText(crashTarget, '.fugu-infra/generation-state.json', JSON.stringify(gsCrash, null, 2) + '\n');
      initManaged(crashTarget, backupRoot, 'init-crash-target');
      writeText(crashTarget, 'plugins/FuguCore/unknown-crash.yml', 'x: 1\n');
      let res = runRestore(crashTarget, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-crash-1', allowCrossInstance: true });
      expectFail(res, 'crash restore unknown surplus', /UNKNOWN_SURPLUS_STOP/);
      const maint = JSON.parse(readText(crashTarget, '.fugu-infra/maintenance.lock.json'));
      assert.equal(maint.state, 'IN_PROGRESS_RESTORE');
      assert.equal(maint.runId, 'restore-crash-1');
      const desired = JSON.parse(readText(crashTarget, 'controller/desired-state.json'));
      assert.equal(desired.desiredState, 'MAINTENANCE');
      const guardCmd = `. ${psQuote(INFRA_PS1)}; Invoke-FuguGuardedStart -Target ${psQuote(crashTarget)} -FilePath ${psQuote(process.execPath)} -ArgumentList @('-e', 'console.log(1)') -RunId 'guard-crash-1'`;
      expectFail(runPsCommand(guardCmd), 'guard refuses during maintenance', /START_REFUSED_MAINTENANCE/);
      res = runRestore(crashTarget, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-other-run', allowCrossInstance: true });
      expectFail(res, 'new run after Step2 refused', /STEP2_NEW_RUN_REFUSED/);
      // Same run with a DIFFERENT archive must be refused by the preserved binding (no placement).
      res = runRestore(crashTarget, backupRoot, { captureId: altId, supplyDir: supplyMain, runId: 'restore-crash-1', allowCrossInstance: true });
      expectFail(res, 'different-capture continuation refused', /CONTINUATION_ARCHIVE_MISMATCH/);
      const maintMid = JSON.parse(readText(crashTarget, '.fugu-infra/maintenance.lock.json'));
      assert.equal(maintMid.state, 'IN_PROGRESS_RESTORE');
      // Same run with the SAME archive resumes and completes once the surplus is gone.
      fs.unlinkSync(path.join(crashTarget, 'plugins/FuguCore/unknown-crash.yml'));
      expectOk(runRestore(crashTarget, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-crash-1', allowCrossInstance: true }), 'same-capture continuation completes');
      const maint2 = JSON.parse(readText(crashTarget, '.fugu-infra/maintenance.lock.json'));
      assert.equal(maint2.state, 'CLEAR');
    });

    await test('concurrent Step0: op.lock holder blocks restore and creates no reservation for the blocked run', async () => {
      const holderScript = path.join(ROOT, 'lock-holder.ps1');
      const readyFlag = path.join(ROOT, 'lock-holder-ready.txt');
      fs.writeFileSync(holderScript, `param([string]$Target,[string]$RunId,[string]$ReadyPath,[string]$Infra)\n. $Infra\n$lock = Enter-FuguOpLock -Target $Target -RunId $RunId\n[System.IO.File]::WriteAllText($ReadyPath, 'ready')\nStart-Sleep -Seconds 60\nRelease-FuguOpLock -Lock $lock\n`);
      const holderTarget = path.join(ROOT, 'concurrent-target');
      fs.mkdirSync(holderTarget, { recursive: true });
      const proc = spawn('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', holderScript, '-Target', holderTarget, '-RunId', 'holder-run-1', '-ReadyPath', readyFlag, '-Infra', INFRA_PS1], { stdio: 'ignore' });
      try {
        const ready = await waitFor(() => fs.existsSync(readyFlag));
        assert.ok(ready, 'lock holder did not start');
        const res = runRestore(holderTarget, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-concurrent-1' });
        expectFail(res, 'concurrent restore blocked', /OP_LOCK_BUSY/);
        const concInstance = instanceIdFor(holderTarget);
        const resFile = path.join(backupRoot, 'state', concInstance, 'epoch-reservations', 'restore-concurrent-1.json');
        assert.ok(!fs.existsSync(resFile), 'blocked run must not create a reservation');
      } finally { killProc(proc); }
    });

    await test('running server (session.lock held) and non-participating writer both refuse COMPLETE_COLD', async () => {
      const sessionLock = path.join(sourceTarget, 'world', 'session.lock');
      fs.writeFileSync(sessionLock, '');
      const holderScript = path.join(ROOT, 'session-holder.ps1');
      const readyFlag = path.join(ROOT, 'session-holder-ready.txt');
      fs.writeFileSync(holderScript, `param([string]$LockPath,[string]$ReadyPath)\n$fs = New-Object System.IO.FileStream($LockPath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)\n[System.IO.File]::WriteAllText($ReadyPath, 'ready')\nStart-Sleep -Seconds 60\n$fs.Dispose()\n`);
      const proc = spawn('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', holderScript, '-LockPath', sessionLock, '-ReadyPath', readyFlag], { stdio: 'ignore' });
      try {
        assert.ok(await waitFor(() => fs.existsSync(readyFlag)), 'session holder did not start');
        const res = runBackup(sourceTarget, backupRoot, { runId: 'backup-running-1', captureId: 'capture-running-1' });
        expectFail(res, 'backup while session.lock held', /COLD_STOP_REQUIRED|SERVER_RUNNING/);
      } finally { killProc(proc); }
      try { fs.unlinkSync(sessionLock); } catch (_) {}
      const writer = spawn(process.execPath, ['-e', 'setInterval(()=>{},1000)', sourceTarget], { stdio: 'ignore' });
      try {
        await new Promise((r) => setTimeout(r, 600));
        const res = runBackup(sourceTarget, backupRoot, { runId: 'backup-writer-1', captureId: 'capture-writer-1' });
        expectFail(res, 'backup with non-participating writer', /NON_PARTICIPATING_WRITER_DETECTED/);
      } finally { killProc(writer); }
    });

    await test('tampered archive and HOT_DIAGNOSTIC archive are refused before target writes', () => {
      const tamperId = 'capture-tamper-1';
      const tamperDir = path.join(backupRoot, 'captures', tamperId);
      fs.cpSync(archiveMain, tamperDir, { recursive: true });
      rewriteManifest(tamperDir, (m) => { m.captureId = tamperId; });
      const bagsAbs = path.join(tamperDir, 'files', 'plugins', 'FuguBags', 'bags.yml');
      const bagsBuf = fs.readFileSync(bagsAbs);
      bagsBuf[0] = bagsBuf[0] ^ 0xff;
      fs.writeFileSync(bagsAbs, bagsBuf);
      const tamperTarget = path.join(ROOT, 'tamper-target');
      fs.mkdirSync(tamperTarget, { recursive: true });
      const before = snapshotTree(tamperTarget);
      let res = runRestore(tamperTarget, backupRoot, { captureId: tamperId, supplyDir: supplyMain, runId: 'restore-tamper-1' });
      expectFail(res, 'tampered archive', /ARCHIVE_FILE_MISMATCH/);
      assert.deepEqual(snapshotTree(tamperTarget), before);
      const hotId = 'capture-hot-1';
      const hotDir = path.join(backupRoot, 'captures', hotId);
      fs.cpSync(archiveMain, hotDir, { recursive: true });
      rewriteManifest(hotDir, (m) => { m.captureId = hotId; m.generationClass = 'HOT_DIAGNOSTIC'; });
      res = runRestore(tamperTarget, backupRoot, { captureId: hotId, supplyDir: supplyMain, runId: 'restore-hot-1' });
      expectFail(res, 'hot diagnostic archive', /ARCHIVE_NOT_COMPLETE_COLD/);
      assert.deepEqual(snapshotTree(tamperTarget), before);
    });

    await test('owned surplus world quarantined; unknown surplus stops restore', () => {
      const t5 = path.join(ROOT, 'surplus-target');
      fs.cpSync(preInitSource, t5, { recursive: true });
      const gs = JSON.parse(readText(t5, '.fugu-infra/generation-state.json'));
      gs.instanceId = instanceIdFor(t5);
      writeText(t5, '.fugu-infra/generation-state.json', JSON.stringify(gs, null, 2) + '\n');
      initManaged(t5, backupRoot, 'init-surplus');
      writeBytes(t5, 'extra_world/level.dat', Buffer.from('EXTRA-WORLD\n'));
      writeBytes(t5, 'extra_world/playerdata/x.dat', Buffer.from('X\n'));
      let res = runRestore(t5, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-surplus-ok', allowCrossInstance: true });
      expectOk(res, 'restore with owned surplus world');
      const t5Id = instanceIdFor(t5);
      assert.ok(fs.existsSync(path.join(backupRoot, 'state', t5Id, 'quarantine', 'restore-surplus-ok', 'extra_world', 'level.dat')));
      assert.ok(!fs.existsSync(path.join(t5, 'extra_world')));
      writeText(t5, 'plugins/FuguCore/unknown-surplus.yml', 'x: 1\n');
      res = runRestore(t5, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-surplus-unknown', allowCrossInstance: true });
      expectFail(res, 'unknown surplus', /UNKNOWN_SURPLUS_STOP/);
      const maint = JSON.parse(readText(t5, '.fugu-infra/maintenance.lock.json'));
      assert.equal(maint.state, 'IN_PROGRESS_RESTORE');
    });

    await test('GuardedStart fail-closed: generation missing, immediate-exit NoWait kills/releases, --token= value sanitized, env allowlist', async () => {
      const t = path.join(ROOT, 'restore-fresh');
      const genAbs = path.join(t, '.fugu-infra', 'generation-state.json');
      const genSaved = fs.readFileSync(genAbs);
      fs.renameSync(genAbs, genAbs + '.aside');
      try {
        const cmd0 = `. ${psQuote(INFRA_PS1)}; Invoke-FuguGuardedStart -Target ${psQuote(t)} -FilePath ${psQuote(process.execPath)} -ArgumentList @('-e', 'console.log(1)') -RunId 'guard-nogen-1'`;
        expectFail(runPsCommand(cmd0), 'guard generation missing', /START_REFUSED_GENERATION/);
      } finally { fs.renameSync(genAbs + '.aside', genAbs); }
      assert.ok(fs.readFileSync(genAbs).equals(genSaved));
      const cmdExit = `. ${psQuote(INFRA_PS1)}; Invoke-FuguGuardedStart -Target ${psQuote(t)} -FilePath ${psQuote(process.execPath)} -ArgumentList @('-e', 'process.exit(0)') -RunId 'guard-exit-1' -NoWait`;
      expectFail(runPsCommand(cmdExit), 'guard immediate exit NoWait', /GUARD_REGISTRATION_NOT_VERIFIED/);
      assert.ok(!fs.existsSync(path.join(t, '.fugu-infra', 'op.lock.owner.json')), 'op.lock must be released after failed guarded start');
      const tokCanary = canary('GUARDTOKEN-CANARY-123456789');
      const fakeServer2 = path.join(ROOT, 'fake-server-token.mjs');
      fs.writeFileSync(fakeServer2, "import fs from 'node:fs'; fs.writeFileSync(process.argv[2], 'started');\n");
      const markerRel2 = 'guard-token-marker.txt';
      const cmdTok = `. ${psQuote(INFRA_PS1)}; $r = Invoke-FuguGuardedStart -Target ${psQuote(t)} -FilePath ${psQuote(process.execPath)} -ArgumentList @(${psQuote(fakeServer2)}, ${psQuote(path.join(t, markerRel2))}, ${psQuote('--token=' + tokCanary)}) -RunId 'guard-token-1' -RegistrationMarkerRelPath ${psQuote(markerRel2)}; $r | ConvertTo-Json -Compress`;
      expectOk(runPsCommand(cmdTok), 'guard token= wait-mode with marker');
      const intentText = readText(t, '.fugu-infra/start-intents/guard-token-1.json');
      assert.ok(!intentText.includes(tokCanary), 'start intent leaked token value');
      assert.ok(intentText.includes('argumentFingerprintSha256'));
      const envCanary = canary('ENVKEY-CANARY-VALUE-123456789');
      const envCmd = `. ${psQuote(INFRA_PS1)}; $env:FUGU_SOME_KEY = ${psQuote(envCanary)}; $env:FUGU_REQUIRE_PRODUCTION = '0'; $inputs = @(Get-FuguStartupInputs -Target ${psQuote(t)}); $inputs -join ([char]10)`;
      const envRes = runPsCommand(envCmd);
      expectOk(envRes, 'startup inputs env allowlist');
      assert.ok((envRes.stdout || '').includes('FUGU_REQUIRE_PRODUCTION'));
      assert.ok(!(envRes.stdout || '').includes('FUGU_SOME_KEY'), 'non-allowlisted env leaked into startup inputs');
    });

    await test('Inspect negatives: E1B0H1, FRESH_INIT world/DB/pending/external only, duplicate JSON key', () => {
      const combo2 = path.join(ROOT, 'combo2-backup');
      fs.mkdirSync(combo2, { recursive: true });
      const e1b0h1 = path.join(ROOT, 'combo-e1b0h1');
      seedDb(path.join(e1b0h1, 'plugins', 'FuguCore', 'fugu-core.db'), 'core', { deploymentId: DEP_A, epoch: 2 });
      const e1hwm = path.join(combo2, 'state', instanceIdFor(e1b0h1) + '-epoch-hwm.json');
      fs.mkdirSync(path.dirname(e1hwm), { recursive: true });
      fs.writeFileSync(e1hwm, JSON.stringify({ schemaVersion: 1, instanceId: instanceIdFor(e1b0h1), committedEpoch: 0, state: 'IDLE', reservedEpoch: null, reservedRunId: null, reservedAtUtc: null, lastCommittedRunId: null, lastCommittedAtUtc: null, lastProofSha256: '0'.repeat(64), updatedAtUtc: '2026-01-01T00:00:00Z' }) + '\n');
      const inspE1 = inspectState(e1b0h1, combo2);
      assert.deepEqual([inspE1.predicates.E, inspE1.predicates.B, inspE1.predicates.H], [1, 0, 1]);
      assert.equal(inspE1.classification, 'DIRTY_ABORTED');
      const freshWorld = path.join(ROOT, 'fresh-world-only');
      writeText(freshWorld, 'world/level.dat', 'LEVEL\n');
      assert.equal(inspectState(freshWorld, combo2).classification, 'DIRTY_ABORTED');
      const freshDb = path.join(ROOT, 'fresh-db-only');
      seedDb(path.join(freshDb, 'plugins', 'FuguMarket', 'market.db'), 'market', {});
      assert.equal(inspectState(freshDb, combo2).classification, 'DIRTY_ABORTED');
      const freshPending = path.join(ROOT, 'fresh-pending-only');
      writeText(freshPending, 'plugins/FuguMinionBridge/pending/op-x.txt', 'operationId=op-x\n');
      assert.equal(inspectState(freshPending, combo2).classification, 'DIRTY_ABORTED');
      const freshExt = path.join(ROOT, 'fresh-external-only');
      fs.mkdirSync(freshExt, { recursive: true });
      writeText(combo2, `state/${instanceIdFor(freshExt)}/preserved/run-x/pre-state.json`, JSON.stringify({ schemaVersion: 1, runId: 'run-x', instanceId: instanceIdFor(freshExt), preMaxEpoch: 3 }) + '\n');
      assert.equal(inspectState(freshExt, combo2).classification, 'DIRTY_ABORTED');
      const dupT = path.join(ROOT, 'dup-json-target');
      fs.cpSync(preInitSource, dupT, { recursive: true });
      const gsDup = JSON.parse(readText(dupT, '.fugu-infra/generation-state.json'));
      gsDup.instanceId = instanceIdFor(dupT);
      writeText(dupT, '.fugu-infra/generation-state.json', JSON.stringify(gsDup, null, 2) + '\n');
      writeText(dupT, 'controller/desired-state.json', `{"deploymentId":"${DEP_A}","controlEpoch":5,"controlEpoch":6,"desiredState":"ACTIVE"}\n`);
      const inspDup = inspectState(dupT, combo2);
      assert.ok(inspDup.corruptFiles.includes('desired-state.json'), 'duplicate JSON key must be corrupt: ' + JSON.stringify(inspDup.corruptFiles));
      assert.equal(inspDup.classification, 'DIRTY_ABORTED');
    });

    await test('HWM_RECOVERY manifest sidecar SHA tamper refuses reconstruction', () => {
      const recT = path.join(ROOT, 'recovery-tamper-target');
      fs.cpSync(preInitSource, recT, { recursive: true });
      const gs = JSON.parse(readText(recT, '.fugu-infra/generation-state.json'));
      gs.instanceId = instanceIdFor(recT);
      writeText(recT, '.fugu-infra/generation-state.json', JSON.stringify(gs, null, 2) + '\n');
      const recBr = path.join(ROOT, 'backup-recovery-tamper');
      initManaged(recT, recBr, 'init-recovery-tamper');
      const recId = instanceIdFor(recT);
      fs.unlinkSync(path.join(recBr, 'state', recId + '-epoch-hwm.json'));
      const fakeCap = path.join(recBr, 'captures', 'capture-fakeepoch');
      fs.mkdirSync(fakeCap, { recursive: true });
      const fakeManifest = { schemaVersion: 1, captureId: 'capture-fakeepoch', generationClass: 'COMPLETE_COLD', instanceId: recId, highestControlEpoch: 99, files: [], dbDescriptors: [] };
      fs.writeFileSync(path.join(fakeCap, 'backup-manifest.json'), JSON.stringify(fakeManifest, null, 2) + '\n');
      fs.writeFileSync(path.join(fakeCap, 'backup-manifest.sha256.json'), JSON.stringify({ schemaVersion: 1, captureId: 'capture-fakeepoch', manifestSha256: '0'.repeat(64) }, null, 2) + '\n');
      const insp = inspectState(recT, recBr);
      assert.equal(insp.classification, 'HWM_RECOVERY');
      assert.equal(insp.manifestCorrupt, true);
      const cmd = `. ${psQuote(INFRA_PS1)}; Reconstruct-FuguHwmFloor -Target ${psQuote(recT)} -BackupRoot ${psQuote(recBr)} -ApprovalId 'approval-tamper-1' -InspectReportSha256 ${psQuote(insp.inspectReportSha256)} | ConvertTo-Json -Compress`;
      expectFail(runPsCommand(cmd), 'tampered manifest floor', /EPOCH_SOURCE_CORRUPT/);
    });

    await test('Restore entry refusals: LEGACY without flag, HWM_RECOVERY without mode, external-controller OFF (no writes)', () => {
      const mkCopy = (name) => {
        const dir = path.join(ROOT, name);
        fs.cpSync(preInitSource, dir, { recursive: true });
        const gs = JSON.parse(readText(dir, '.fugu-infra/generation-state.json'));
        gs.instanceId = instanceIdFor(dir);
        writeText(dir, '.fugu-infra/generation-state.json', JSON.stringify(gs, null, 2) + '\n');
        return dir;
      };
      const legacyT = mkCopy('entry-legacy-target');
      const legacyBefore = snapshotTree(legacyT);
      expectFail(runRestore(legacyT, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-entry-legacy' }), 'legacy entry', /LEGACY_ADOPT_REQUIRED/);
      assert.deepEqual(snapshotTree(legacyT), legacyBefore);
      const hwmT = mkCopy('entry-hwm-target');
      initManaged(hwmT, backupRoot, 'init-entry-hwm');
      fs.unlinkSync(path.join(backupRoot, 'state', instanceIdFor(hwmT) + '-epoch-hwm.json'));
      const hwmBefore = snapshotTree(hwmT);
      expectFail(runRestore(hwmT, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-entry-hwm' }), 'hwm entry', /HWM_RECOVERY_REQUIRED/);
      assert.deepEqual(snapshotTree(hwmT), hwmBefore);
      const extT = mkCopy('entry-external-target');
      initManaged(extT, backupRoot, 'init-entry-external');
      const boot = JSON.parse(readText(extT, '.fugu-infra/instance-bootstrap.json'));
      boot.controllerMode = 'external-controller';
      writeText(extT, '.fugu-infra/instance-bootstrap.json', JSON.stringify(boot, null, 2) + '\n');
      const extBefore = snapshotTree(extT);
      expectFail(runRestore(extT, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-entry-external' }), 'external entry', /EXTERNAL_CONTROLLER_OFF_IN_WAVE1/);
      assert.deepEqual(snapshotTree(extT), extBefore);
    });

    await test('slot-1/production backup+restore refusals leave backup root untouched', () => {
      const before = snapshotTree(backupRoot);
      const r1 = runPsFile(BACKUP_PS1, ['-Target', 'C:\\Users\\12100f\\Desktop\\26.2', '-BackupRoot', backupRoot, '-RunId', 'backup-slot1-nowrite', '-CaptureId', 'capture-slot1-nowrite']);
      expectFail(r1, 'slot-1 backup nowrite', /VERIFY_SLOT_1_PROTECTED|TARGET_REFUSED/);
      const r2 = runRestore('C:\\Users\\12100f\\Desktop\\26.2 - \u30B3\u30D4\u30FC', backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-prod-nowrite' });
      expectFail(r2, 'production restore nowrite', /PRODUCTION_PROTECTED|TARGET_REFUSED/);
      assert.deepEqual(snapshotTree(backupRoot), before);
    });

    await test('dynamic kimi secret file (keys/my-kimi.txt): backup excludes+classifies, restore resupplies supply key', () => {
      const v = variantBackup('dynkimi', {}, (d) => {
        writeText(d, 'plugins/FuguDiscordHub/keys/my-kimi.txt', SRC.kimi + '\n');
        fs.unlinkSync(path.join(d, 'plugins', 'FuguDiscordHub', 'kimi-api-key.txt'));
        const cfgAbs = path.join(d, 'plugins', 'FuguDiscordHub', 'config.yml');
        fs.writeFileSync(cfgAbs, fs.readFileSync(cfgAbs, 'utf8').replace('kimi-api-key-file: kimi-api-key.txt', 'kimi-api-key-file: keys/my-kimi.txt'));
      });
      expectOk(v.res, 'dynkimi backup');
      const man = JSON.parse(fs.readFileSync(path.join(v.br, 'captures', 'capture-dynkimi', 'backup-manifest.json'), 'utf8'));
      assert.ok(!man.files.some((f) => f.relPath.includes('my-kimi.txt')), 'dynamic secret must not be captured');
      assert.ok(man.excluded.some((x) => x.category === 'excluded-resupply-secret' && x.relPath === 'plugins/FuguDiscordHub/keys/my-kimi.txt'), 'dynamic secret must be classified excluded-resupply-secret');
      const freshDyn = path.join(ROOT, 'restore-dynkimi-target');
      fs.mkdirSync(freshDyn, { recursive: true });
      const res = runPsFile(RESTORE_PS1, ['-Target', freshDyn, '-BackupRoot', v.br, '-RunId', 'restore-dynkimi-1', '-CaptureId', 'capture-dynkimi', '-SupplyDir', supplyMain]);
      expectOk(res, 'dynkimi restore');
      assert.equal(readText(freshDyn, 'plugins/FuguDiscordHub/keys/my-kimi.txt').trim(), SUP.kimi);
    });

    await test('capture-window short-lived write detected; no manifest published', async () => {
      const dir = path.join(ROOT, 'capture-change-target');
      createTarget(dir, {});
      const br = path.join(ROOT, 'backup-capture-change');
      initManaged(dir, br, 'init-capture-change');
      const writerScript = path.join(ROOT, 'toggle-writer.mjs');
      fs.writeFileSync(writerScript, "import fs from 'node:fs';\nconst p = process.env.FUGU_TEST_BAGS;\nlet n = 0;\nsetInterval(() => { n++; try { fs.writeFileSync(p, 'synthetic:plugins/FuguBags/bags.yml:counter=' + n + '\\n'); } catch (_) {} }, 80);\n");
      const writer = spawn(process.execPath, [writerScript], { env: { ...process.env, FUGU_TEST_BAGS: path.join(dir, 'plugins', 'FuguBags', 'bags.yml') }, stdio: 'ignore' });
      try {
        await new Promise((r) => setTimeout(r, 400));
        const res = runBackup(dir, br, { runId: 'backup-change-1', captureId: 'capture-change-1' });
        expectFail(res, 'short-lived write during capture', /COLD_STOP_REQUIRED|SOURCE_CHANGED_DURING_CAPTURE/);
        assert.ok(!fs.existsSync(path.join(br, 'captures', 'capture-change-1')), 'drifted capture must not be published');
      } finally { killProc(writer); }
    });

    await test('ReparsePoint refused: backup junction under plugin dir, restore junction destination parent', () => {
      const makeJunction = (linkPath, targetDir) => {
        const r = spawnSync('cmd.exe', ['/c', 'mklink', '/J', linkPath, targetDir], { encoding: 'utf8' });
        assert.equal(r.status, 0, 'mklink failed: ' + r.stdout + r.stderr);
      };
      const outsideBak = path.join(ROOT, 'reparse-outside-bak');
      writeText(outsideBak, 'evil.yml', 'x: 1\n');
      const v = variantBackup('reparse', {}, (d) => { makeJunction(path.join(d, 'plugins', 'FuguCore', 'linkdir'), outsideBak); });
      expectFail(v.res, 'backup junction', /REPARSE_POINT/);
      const freshRep = path.join(ROOT, 'reparse-restore-target');
      fs.mkdirSync(path.join(freshRep, 'plugins'), { recursive: true });
      const outsideRes = path.join(ROOT, 'reparse-outside-restore');
      fs.mkdirSync(outsideRes, { recursive: true });
      makeJunction(path.join(freshRep, 'plugins', 'FuguCore'), outsideRes);
      const res = runRestore(freshRep, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-reparse-1' });
      expectFail(res, 'restore junction', /REPARSE_POINT/);
      assert.deepEqual(fs.readdirSync(outsideRes), [], 'nothing may be written through the junction');
    });

    await test('externalized shared-secret inline refused; missing known custom world refused', () => {
      const extCanary = canary('EXTSECRET-CANARY-123456789');
      const v1 = variantBackup('extsecret', {}, (d) => {
        const cfgAbs = path.join(d, 'plugins', 'FuguMediaBridge', 'config.yml');
        fs.writeFileSync(cfgAbs, fs.readFileSync(cfgAbs, 'utf8').replace('shared-secret: ""', 'shared-secret: "' + extCanary + '"'));
      });
      expectFail(v1.res, 'externalized inline secret', /EXTERNALIZED_SECRET_INLINE/);
      const v2 = variantBackup('noarena', { omitWorlds: ['fugu_hunt_arena'] }, null);
      expectFail(v2.res, 'missing known custom world', /MISSING_REQUIRED.*fugu_hunt_arena/);
    });

    await test('H2 sidecars: data.trace.db covered at backup, quarantined (not merged) at restore', () => {
      const v = variantBackup('h2trace', {}, (d) => {
        writeBytes(d, 'plugins/AxMinions/data.trace.db', Buffer.from('TRACE-SYNTHETIC\n'));
        writeBytes(d, 'plugins/AxMinions/data.lock.db', Buffer.from('LOCK-SYNTHETIC\n'));
      });
      expectOk(v.res, 'h2trace backup');
      const man = JSON.parse(fs.readFileSync(path.join(v.br, 'captures', 'capture-h2trace', 'backup-manifest.json'), 'utf8'));
      assert.ok(!man.files.some((f) => f.relPath.includes('data.trace.db')), 'trace sidecar must not be captured as canonical asset');
      const freshH2 = path.join(ROOT, 'restore-h2trace-target');
      writeBytes(freshH2, 'plugins/AxMinions/data.trace.db', Buffer.from('OLDTRACE\n'));
      const res = runPsFile(RESTORE_PS1, ['-Target', freshH2, '-BackupRoot', v.br, '-RunId', 'restore-h2trace-1', '-CaptureId', 'capture-h2trace', '-SupplyDir', supplyMain]);
      expectOk(res, 'h2trace restore');
      assert.ok(!fs.existsSync(path.join(freshH2, 'plugins', 'AxMinions', 'data.trace.db')), 'stale trace sidecar must be quarantined, not merged');
      assert.ok(fs.existsSync(path.join(v.br, 'state', instanceIdFor(freshH2), 'quarantine', 'restore-h2trace-1', 'plugins', 'AxMinions', 'data.trace.db')));
    });

    await test('same-capture continuation succeeds after transient unknown surplus; prior change-set preserved; world extra quarantined', () => {
      const t = path.join(ROOT, 'cont2-target');
      fs.cpSync(preInitSource, t, { recursive: true });
      const gs = JSON.parse(readText(t, '.fugu-infra/generation-state.json'));
      gs.instanceId = instanceIdFor(t);
      writeText(t, '.fugu-infra/generation-state.json', JSON.stringify(gs, null, 2) + '\n');
      initManaged(t, backupRoot, 'init-cont2');
      expectOk(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'cont2-1', allowCrossInstance: true }), 'cont2 first restore');
      const tId = instanceIdFor(t);
      writeText(t, 'plugins/FuguCore/unknown-cont.yml', 'x: 1\n');
      writeText(t, 'world/playerdata/extra-surplus.dat', 'EXTRA\n');
      expectFail(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'cont2-2', allowCrossInstance: true }), 'cont2 transient unknown surplus', /UNKNOWN_SURPLUS_STOP/);
      const maintMid = JSON.parse(readText(t, '.fugu-infra/maintenance.lock.json'));
      assert.equal(maintMid.state, 'IN_PROGRESS_RESTORE');
      fs.unlinkSync(path.join(t, 'plugins', 'FuguCore', 'unknown-cont.yml'));
      expectOk(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'cont2-2', allowCrossInstance: true }), 'cont2 same-capture continuation');
      const maintAfter = JSON.parse(readText(t, '.fugu-infra/maintenance.lock.json'));
      assert.equal(maintAfter.state, 'CLEAR');
      assert.ok(!fs.existsSync(path.join(t, 'world', 'playerdata', 'extra-surplus.dat')), 'world extra file must be quarantined, not merged');
      assert.ok(fs.existsSync(path.join(backupRoot, 'state', tId, 'quarantine', 'cont2-2', 'world', 'playerdata', 'extra-surplus.dat')));
      const priorPath = path.join(backupRoot, 'state', tId, 'preserved', 'cont2-2', 'prior-change-set.json');
      assert.ok(fs.existsSync(priorPath), 'prior change-set must be preserved at Step 0/1');
      assert.equal(JSON.parse(fs.readFileSync(priorPath, 'utf8')).runId, 'cont2-1');
    });

    await test('empty cooking journal with tampered stored evidence refused before writes; DiscordSRV ambiguous jar refused without writes', () => {
      const srcArchive = path.join(ROOT, 'backups-cooking-empty-ev', 'captures', 'capture-cooking-empty-ev');
      const tamperBr = path.join(ROOT, 'backup-cooking-tamper');
      const tamperDir = path.join(tamperBr, 'captures', 'capture-cooking-tamper');
      fs.cpSync(srcArchive, tamperDir, { recursive: true });
      rewriteManifest(tamperDir, (m) => { m.captureId = 'capture-cooking-tamper'; m.cookingValidation.evidence.journalAbsentOrZeroConfirmed = false; });
      const freshCook = path.join(ROOT, 'cooking-evidence-target');
      fs.mkdirSync(freshCook, { recursive: true });
      const beforeCook = snapshotTree(freshCook);
      expectFail(runRestore(freshCook, tamperBr, { captureId: 'capture-cooking-tamper', supplyDir: supplyMain, runId: 'restore-cooking-ev-1' }), 'tampered cooking evidence', /COOKING_EVIDENCE_INVALID/);
      assert.deepEqual(snapshotTree(freshCook), beforeCook);
      const ambT = path.join(ROOT, 'resupply-ambiguous-target');
      fs.cpSync(path.join(ROOT, 'resupply-target'), ambT, { recursive: true });
      writeBytes(ambT, 'plugins/DiscordSRV-Build-9.9.9.jar', Buffer.from('JAR-AMBIGUOUS\n'));
      const ambBefore = snapshotTree(ambT);
      expectFail(runPsFile(RESUPPLY_PS1, ['-Target', ambT, '-SupplyDir', supplyMain, '-RunId', 'resupply-ambiguous-1']), 'ambiguous discordsrv jar', /DISCORDSRV_JAR_AMBIGUOUS/);
      assert.deepEqual(snapshotTree(ambT), ambBefore);
    });

    await test('Step3 proof-history resume + Step4 one-sided completion idempotent; resupply rollback on mid-apply failure', () => {
      const stepT = path.join(ROOT, 'step34-target');
      fs.mkdirSync(stepT, { recursive: true });
      expectOk(runRestore(stepT, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'step34-1' }), 'step34 baseline restore');
      const stepId = instanceIdFor(stepT);
      const hwmPath = path.join(backupRoot, 'state', stepId + '-epoch-hwm.json');
      const hwm = JSON.parse(fs.readFileSync(hwmPath, 'utf8'));
      const epoch = hwm.committedEpoch;
      const proof = JSON.parse(readText(stepT, 'controller/controller-epoch-proof.json'));
      const resumeRun = 'step34-resume-1';
      const hwmCrash = { ...hwm, committedEpoch: epoch - 1, state: 'RESERVED', reservedEpoch: epoch, reservedRunId: resumeRun, reservedAtUtc: '2026-01-01T00:00:00Z', lastProofSha256: proof.prevProofSha256 };
      fs.writeFileSync(hwmPath, JSON.stringify(hwmCrash, null, 2) + '\n');
      writeText(backupRoot, `state/${stepId}/epoch-reservations/${resumeRun}.json`, JSON.stringify({ schemaVersion: 1, instanceId: stepId, runId: resumeRun, reservedEpoch: epoch, reservedAtUtc: '2026-01-01T00:00:00Z' }) + '\n');
      writeText(stepT, '.fugu-infra/maintenance.lock.json', JSON.stringify({ schemaVersion: 1, instanceId: stepId, state: 'IN_PROGRESS_RESTORE', runId: resumeRun, updatedAtUtc: '2026-01-01T00:00:00Z' }, null, 2) + '\n');
      writeText(stepT, '.fugu-infra/generation-state.json', JSON.stringify({ schemaVersion: 1, instanceId: stepId, state: 'IN_PROGRESS_RESTORE', runId: resumeRun, deploymentId: DEP_A, generationId: manifestMain.generationId, controlEpoch: epoch, updatedAtUtc: '2026-01-01T00:00:00Z' }, null, 2) + '\n');
      writeText(stepT, 'controller/desired-state.json', JSON.stringify({ deploymentId: DEP_A, controlEpoch: epoch, desiredState: 'MAINTENANCE' }, null, 2) + '\n');
      const stepCmd = `. ${psQuote(INFRA_PS1)}; $op = Enter-FuguOpLock -Target ${psQuote(stepT)} -RunId ${psQuote(resumeRun)}; $hw = Enter-FuguHwmLock -BackupRoot ${psQuote(backupRoot)} -InstanceId ${psQuote(stepId)} -RunId ${psQuote(resumeRun)}; try { $c = Commit-FuguControlEpoch -Target ${psQuote(stepT)} -BackupRoot ${psQuote(backupRoot)} -RunId ${psQuote(resumeRun)} -ReservedEpoch ${epoch} -DeploymentId ${DEP_A} -GenerationId ${manifestMain.generationId}; $null = Set-FuguMaintenanceDesiredState -Target ${psQuote(stepT)} -DesiredState ACTIVE; $done = Complete-FuguGenerationCommit -Target ${psQuote(stepT)} -BackupRoot ${psQuote(backupRoot)} -RunId ${psQuote(resumeRun)} -ReservedEpoch ${epoch} -DeploymentId ${DEP_A} -GenerationId ${manifestMain.generationId} -RecomputeGenerationId; $done | ConvertTo-Json -Compress } finally { Release-FuguHwmLock -Lock $hw; Release-FuguOpLock -Lock $op }`;
      expectOk(runPsCommand(stepCmd), 'step3/step4 idempotent resume');
      const maintFinal = JSON.parse(readText(stepT, '.fugu-infra/maintenance.lock.json'));
      assert.equal(maintFinal.state, 'CLEAR');
      const genFinal = JSON.parse(readText(stepT, '.fugu-infra/generation-state.json'));
      assert.equal(genFinal.state, 'COMMITTED');
      const rbT = path.join(ROOT, 'resupply-rollback-target');
      fs.cpSync(path.join(ROOT, 'resupply-target'), rbT, { recursive: true });
      const sbFile = path.join(rbT, 'plugins', 'FuguSoundboard', 'discord-bot-token.txt');
      fs.unlinkSync(sbFile);
      fs.mkdirSync(sbFile, { recursive: true });
      fs.writeFileSync(path.join(sbFile, 'keep.txt'), 'keep\n');
      const rbBefore = snapshotTree(rbT);
      expectFail(runPsFile(RESUPPLY_PS1, ['-Target', rbT, '-SupplyDir', supplyMain, '-RunId', 'resupply-rollback-1']), 'resupply mid-apply failure');
      assert.deepEqual(snapshotTree(rbT), rbBefore, 'mid-apply failure must roll back earlier writes');
    });

    await test('R2 sqlite-ops: empty-string version is null not 0, vacuum source untouched, properties \\uXXXX duplicate, YAML block scalars, \\u0061 JSON duplicate', () => {
      const dir = path.join(ROOT, 'sqlite-r2');
      fs.mkdirSync(dir, { recursive: true });
      const src = path.join(dir, 'v.db');
      seedDb(src, 'map', {});
      const dbv = new DatabaseSync(src);
      dbv.prepare("UPDATE schema_meta SET v='' WHERE k='version'").run();
      dbv.close();
      const insp = sqliteOps.inspectDb(src, 'fugu_map.schema_meta_version');
      assert.equal(insp.namespaceValue.schemaMetaVersion, null);
      const beforeHash = sha256File(src);
      sqliteOps.snapshotDb(src, path.join(dir, 'v-snap.db'), 'fugu_map.schema_meta_version');
      assert.equal(sha256File(src), beforeHash, 'readOnly VACUUM INTO must not modify source');
      assert.equal(sqliteOps.canonicalProperties('k=\\u0061\\n'), sqliteOps.canonicalProperties('k=a\\n'));
      assert.throws(() => sqliteOps.canonicalProperties('a=1\n\\u0061=2'), /duplicate/);
      const y1 = sqliteOps.canonicalYaml('msg: |\n  hello\n  world\nother: 1\n');
      assert.equal(y1, sqliteOps.canonicalYaml('msg: |\n  hello\n  world\nother: 1\n'));
      assert.ok(y1.includes('hello'));
      const yList = sqliteOps.canonicalYaml('items:\n  - |\n    line one\n    line two\n  - plain\n');
      assert.ok(yList.includes('line one'));
      const dupCmd = `. ${psQuote(INFRA_PS1)}; Test-FuguJsonTextHasDuplicateKey -Text '{"a":1,"\\u0061":2}'`;
      const dupRes = runPsCommand(dupCmd);
      expectOk(dupRes, 'decoded duplicate JSON probe');
      assert.ok((dupRes.stdout || '').includes('True'), 'decoded \\u0061 key must duplicate a');
    });

    await test('R2 restore control-path normalization: uppercase/dot/trailing-dot/lock segments refused pre-write', () => {
      const badRels = ['.FUGU-INFRA/evil.json', 'plugins/FuguCore/./sneaky.yml', 'plugins/FuguCore/../sneaky.yml', 'plugins/FuguCore/sneaky.yml.', 'plugins/FuguCore/sneaky.yml ', 'CONTROLLER/evil.json', 'plugins/FuguCore/OP.LOCK', 'plugins/FuguCore//double.yml'];
      for (const [idx, badRel] of badRels.entries()) {
        const capId = 'capture-badpath-' + idx;
        const capDir = path.join(backupRoot, 'captures', capId);
        fs.cpSync(archiveMain, capDir, { recursive: true });
        rewriteManifest(capDir, (m) => { m.captureId = capId; m.files.push({ relPath: badRel, size: 1, sha256: '0'.repeat(64) }); });
        const t = path.join(ROOT, 'badpath-target-' + idx);
        fs.mkdirSync(t, { recursive: true });
        const res = runRestore(t, backupRoot, { captureId: capId, supplyDir: supplyMain, runId: 'restore-badpath-' + idx });
        expectFail(res, 'bad control path ' + badRel, /ARCHIVE_PATH_INVALID|ARCHIVE_CONTROL_PATH_REFUSED/);
        assert.deepEqual(snapshotTree(t), {});
      }
    });

    await test('R2 backup fail-closed: unresolved dynamicSecret, map-gateway.properties = custom path and duplicate refusal', () => {
      let v = variantBackup('dynunres', {}, (d) => {
        const cfgAbs = path.join(d, 'plugins', 'FuguDiscordHub', 'config.yml');
        fs.writeFileSync(cfgAbs, fs.readFileSync(cfgAbs, 'utf8').replace('kimi-api-key-file: kimi-api-key.txt', 'kimi-api-key-file: C:/Windows/evil-kimi.txt'));
      });
      expectFail(v.res, 'unresolved dynamic secret backup', /EFFECTIVE_PATH_UNRESOLVED|DYNAMIC_SECRET/);
      assert.ok(!fs.existsSync(path.join(v.br, 'captures', 'capture-dynunres')));
      v = variantBackup('mapprops', {}, (d) => {
        seedDb(path.join(d, 'map-gateway', 'custom-sessions.db'), 'sessions', {});
        fs.unlinkSync(path.join(d, 'map-gateway', 'sessions.db'));
        writeText(d, 'map-gateway/map-gateway.properties', 'sessionsDbPath=custom-sessions.db\n');
      });
      expectOk(v.res, 'map-gateway.properties = custom sessionsDbPath backup');
      const man = JSON.parse(fs.readFileSync(path.join(v.br, 'captures', 'capture-mapprops', 'backup-manifest.json'), 'utf8'));
      assert.ok(man.files.some((f) => f.relPath === 'map-gateway/custom-sessions.db'));
      assert.ok(!man.files.some((f) => f.relPath === 'map-gateway/sessions.db'));
      v = variantBackup('mappropsdup', {}, (d) => {
        writeText(d, 'map-gateway/map-gateway.properties', 'sessionsDbPath=custom-sessions.db\nsessionsDbPath=other-sessions.db\n');
      });
      expectFail(v.res, 'map-gateway.properties duplicate', /EFFECTIVE_PATH_UNRESOLVED/);
    });

    await test('R2 duplicate JSON key via \\u escape is corrupt and backup refuses', () => {
      const dir = path.join(ROOT, 'dupjson-target');
      createTarget(dir, {});
      const br = path.join(ROOT, 'backups-dupjson');
      initManaged(dir, br, 'init-dupjson');
      const desiredAbs = path.join(dir, 'controller', 'desired-state.json');
      fs.writeFileSync(desiredAbs, '{"deploymentId":"' + DEP_A + '","controlEpoch":5,"\\u0063ontrolEpoch":6,"desiredState":"ACTIVE"}\n');
      const res = runBackup(dir, br, { runId: 'backup-dupjson-1', captureId: 'capture-dupjson-1' });
      expectFail(res, 'decoded duplicate JSON key backup', /BACKUP_REQUIRES_MANAGED|DESIRED|DUPLICATE/);
    });

    await test('R2 Step1 evacuation preserved/<runId>/files + instance binding refusal without switch', () => {
      const t = path.join(ROOT, 'preserve-target');
      fs.cpSync(preInitSource, t, { recursive: true });
      const gs = JSON.parse(readText(t, '.fugu-infra/generation-state.json'));
      gs.instanceId = instanceIdFor(t);
      writeText(t, '.fugu-infra/generation-state.json', JSON.stringify(gs, null, 2) + '\n');
      initManaged(t, backupRoot, 'init-preserve');
      writeText(t, 'plugins/FuguBags/bags.yml', 'PRE-RESTORE-BAGS-CONTENT\n');
      const tBefore = snapshotTree(t);
      expectFail(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-preserve-noswitch' }), 'cross-instance without switch', /INSTANCE_BINDING_MISMATCH/);
      assert.deepEqual(snapshotTree(t), tBefore);
      expectOk(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-preserve-1', allowCrossInstance: true }), 'preserve restore with switch');
      const tId = instanceIdFor(t);
      const preservedBags = path.join(backupRoot, 'state', tId, 'preserved', 'restore-preserve-1', 'files', 'plugins', 'FuguBags', 'bags.yml');
      assert.ok(fs.existsSync(preservedBags), 'modified file must be evacuated at Step 1');
      assert.equal(fs.readFileSync(preservedBags, 'utf8'), 'PRE-RESTORE-BAGS-CONTENT\n');
      assert.notEqual(readText(t, 'plugins/FuguBags/bags.yml'), 'PRE-RESTORE-BAGS-CONTENT\n');
    });

    await test('R2 prior-change-set tamper refused at consumption; untouched continuation succeeds', () => {
      const t = path.join(ROOT, 'priorcs-target');
      fs.cpSync(preInitSource, t, { recursive: true });
      const gs = JSON.parse(readText(t, '.fugu-infra/generation-state.json'));
      gs.instanceId = instanceIdFor(t);
      writeText(t, '.fugu-infra/generation-state.json', JSON.stringify(gs, null, 2) + '\n');
      initManaged(t, backupRoot, 'init-priorcs');
      expectOk(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'priorcs-1', allowCrossInstance: true }), 'priorcs first restore');
      writeText(t, 'plugins/FuguCore/unknown-priorcs.yml', 'x: 1\n');
      expectFail(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'priorcs-2', allowCrossInstance: true }), 'priorcs transient unknown', /UNKNOWN_SURPLUS_STOP/);
      const tId = instanceIdFor(t);
      const priorPath = path.join(backupRoot, 'state', tId, 'preserved', 'priorcs-2', 'prior-change-set.json');
      assert.ok(fs.existsSync(priorPath), 'prior change-set preserved at Step 0');
      const priorOrig = fs.readFileSync(priorPath);
      fs.writeFileSync(priorPath, Buffer.concat([priorOrig, Buffer.from(' ')]));
      fs.unlinkSync(path.join(t, 'plugins/FuguCore/unknown-priorcs.yml'));
      expectFail(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'priorcs-2', allowCrossInstance: true }), 'tampered prior change-set', /PRIOR_CHANGE_SET_MISMATCH/);
      fs.writeFileSync(priorPath, priorOrig);
      expectOk(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'priorcs-2', allowCrossInstance: true }), 'priorcs continuation after restore');
    });

    await test('R2 Step3->Step4 entry resume via restore continuation (already committed)', () => {
      const t = path.join(ROOT, 'step34-restore-target');
      fs.mkdirSync(t, { recursive: true });
      expectOk(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'step34r-base-1' }), 'step34r baseline fresh restore');
      const tId = instanceIdFor(t);
      const hwmPath = path.join(backupRoot, 'state', tId + '-epoch-hwm.json');
      const hwmBase = JSON.parse(fs.readFileSync(hwmPath, 'utf8'));
      const epochBase = hwmBase.committedEpoch;
      const epochNext = epochBase + 1;
      const proofBase = JSON.parse(readText(t, 'controller/controller-epoch-proof.json'));
      const nowIso = new Date().toISOString();
      const proofNext = { schemaVersion: 1, controllerId: 'local-controller', instanceId: tId, controlEpoch: epochNext, deploymentId: DEP_A, prevProofSha256: canonicalProofSha(proofBase), issuedAtUtc: nowIso, maxAgeSeconds: 86400 };
      const proofNextSha = canonicalProofSha(proofNext);
      const resumeRun = 'step34r-resume-1';
      writeText(backupRoot, `state/${tId}/proof-history/${epochNext}.json`, JSON.stringify(proofNext, null, 2) + '\n');
      writeText(t, 'controller/controller-epoch-proof.json', JSON.stringify(proofNext, null, 2) + '\n');
      const hwmCrash = { ...hwmBase, committedEpoch: epochNext, state: 'COMMITTED', reservedEpoch: null, reservedRunId: null, reservedAtUtc: null, lastCommittedRunId: resumeRun, lastCommittedAtUtc: nowIso, lastProofSha256: proofNextSha, updatedAtUtc: nowIso };
      fs.writeFileSync(hwmPath, JSON.stringify(hwmCrash, null, 2) + '\n');
      writeText(backupRoot, `state/${tId}/epoch-reservations/${resumeRun}.json`, JSON.stringify({ schemaVersion: 1, instanceId: tId, runId: resumeRun, reservedEpoch: epochNext, reservedAtUtc: nowIso }) + '\n');
      writeText(backupRoot, `state/${tId}/preserved/${resumeRun}/pre-state.json`, JSON.stringify({ schemaVersion: 1, runId: resumeRun, instanceId: tId, targetClass: 'SYNTHETIC_ISOLATED', captureId: captureMain, archiveManifestSha256: manifestShaMain, reservedControlEpoch: epochNext, preMaxEpoch: epochBase, priorChangeSetSha256: null }) + '\n');
      writeText(t, '.fugu-infra/maintenance.lock.json', JSON.stringify({ schemaVersion: 1, instanceId: tId, state: 'IN_PROGRESS_RESTORE', runId: resumeRun, updatedAtUtc: nowIso }, null, 2) + '\n');
      writeText(t, '.fugu-infra/generation-state.json', JSON.stringify({ schemaVersion: 1, instanceId: tId, state: 'IN_PROGRESS_RESTORE', runId: resumeRun, deploymentId: DEP_A, generationId: manifestMain.generationId, controlEpoch: epochNext, updatedAtUtc: nowIso }, null, 2) + '\n');
      writeText(t, 'controller/desired-state.json', JSON.stringify({ deploymentId: DEP_A, controlEpoch: epochNext, desiredState: 'MAINTENANCE' }, null, 2) + '\n');
      const out = expectOk(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: resumeRun, allowCrossInstance: true }), 'step3->step4 restore resume');
      assert.equal(out.controlEpoch, epochNext);
      const maint = JSON.parse(readText(t, '.fugu-infra/maintenance.lock.json'));
      assert.equal(maint.state, 'CLEAR');
      const gen = JSON.parse(readText(t, '.fugu-infra/generation-state.json'));
      assert.equal(gen.state, 'COMMITTED');
      assert.equal(gen.generationId, manifestMain.generationId);
    });

    await test('R2 target itself junction refused; surplus DB sidecars quarantined with db', () => {
      const makeJunction2 = (linkPath, targetDir) => {
        const r = spawnSync('cmd.exe', ['/c', 'mklink', '/J', linkPath, targetDir], { encoding: 'utf8' });
        assert.equal(r.status, 0, 'mklink failed: ' + r.stdout + r.stderr);
      };
      const outsideT = path.join(ROOT, 'junction-target-outside');
      fs.mkdirSync(outsideT, { recursive: true });
      const linkT = path.join(ROOT, 'junction-target-link');
      makeJunction2(linkT, outsideT);
      const jres = runPsFile(BACKUP_PS1, ['-Target', linkT, '-BackupRoot', backupRoot, '-RunId', 'backup-junction-self', '-CaptureId', 'capture-junction-self']);
      expectFail(jres, 'target itself junction', /REPARSE_POINT/);
      const t = path.join(ROOT, 'sidecar-target');
      fs.cpSync(preInitSource, t, { recursive: true });
      const gs = JSON.parse(readText(t, '.fugu-infra/generation-state.json'));
      gs.instanceId = instanceIdFor(t);
      writeText(t, '.fugu-infra/generation-state.json', JSON.stringify(gs, null, 2) + '\n');
      initManaged(t, backupRoot, 'init-sidecar');
      writeBytes(t, 'plugins/FuguMarket/market.db-wal', Buffer.from('STALE-WAL\n'));
      writeBytes(t, 'plugins/FuguMarket/market.db-shm', Buffer.from('STALE-SHM\n'));
      writeBytes(t, 'plugins/FuguMarket/market.db-journal', Buffer.from('STALE-JOURNAL\n'));
      expectOk(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'restore-sidecar-1', allowCrossInstance: true }), 'sidecar restore');
      for (const suf of ['-wal', '-shm', '-journal']) {
        assert.ok(!fs.existsSync(path.join(t, 'plugins', 'FuguMarket', 'market.db' + suf)), suf + ' must be quarantined');
        assert.ok(fs.existsSync(path.join(backupRoot, 'state', instanceIdFor(t), 'quarantine', 'restore-sidecar-1', 'plugins', 'FuguMarket', 'market.db' + suf)), suf + ' in quarantine');
      }
    });

    await test('R2 maintenance.flag refuses guarded start', () => {
      const t = path.join(ROOT, 'restore-fresh');
      const flagPath = path.join(t, '.fugu-infra', 'maintenance.flag');
      fs.writeFileSync(flagPath, '');
      try {
        const cmd = `. ${psQuote(INFRA_PS1)}; Invoke-FuguGuardedStart -Target ${psQuote(t)} -FilePath ${psQuote(process.execPath)} -ArgumentList @('-e', 'console.log(1)') -RunId 'guard-flag-1'`;
        expectFail(runPsCommand(cmd), 'guard maintenance.flag', /MAINTENANCE_FLAG_PRESENT/);
      } finally { fs.unlinkSync(flagPath); }
    });

    await test('R3 units: @REM stripping, registry inline mask keys, YAML comment strip + case-insensitive keys', () => {
      const batText = ['@REM --secret-file evil.txt', '@rem comment-two', ':: comment-three', '@REMARK keep-me', 'echo real', '--secret-file real.txt'].join('\n');
      const r1 = runPsCommand(`. ${psQuote(INFRA_PS1)}; $flags = @(Get-FuguBatFlagValues -Text ${psQuote(batText)} -Flag '--secret-file'); 'flags=' + ($flags -join ',')`);
      expectOk(r1, 'R3 @REM flag scan');
      assert.ok((r1.stdout || '').includes('flags=real.txt'), r1.stdout);
      assert.ok(!(r1.stdout || '').includes('evil.txt'));
      const r1b = runPsCommand(`. ${psQuote(INFRA_PS1)}; $stripped = Remove-FuguBatCommentLines -Text ${psQuote(batText)}; 'stripped=' + (($stripped -split [char]10) -join '|')`);
      expectOk(r1b, 'R3 @REM stripping');
      assert.ok((r1b.stdout || '').includes('keep-me'), r1b.stdout);
      assert.ok((r1b.stdout || '').includes('echo real'));
      assert.ok(!(r1b.stdout || '').includes('evil.txt'));
      assert.ok(!(r1b.stdout || '').includes('comment-two'));
      const r2 = runPsCommand(`. ${psQuote(INFRA_PS1)}; @('server.properties','plugins/FuguCore/config.yml','plugins/DiscordSRV/config.yml','plugins/FuguBags/bags.yml' | ForEach-Object { $_ + '=' + ((Get-FuguInlineMaskKeysForRelPath -RelPath $_) -join ',') }) -join ([char]10)`);
      expectOk(r2, 'R3 registry mask keys');
      assert.ok((r2.stdout || '').includes('server.properties=rcon.password'), r2.stdout);
      assert.ok((r2.stdout || '').includes('plugins/FuguCore/config.yml=daily-challenge-secret'));
      assert.ok((r2.stdout || '').includes('plugins/DiscordSRV/config.yml=BotToken'));
      assert.ok((r2.stdout || '').includes('plugins/FuguBags/bags.yml='));
      const yamlText = ['KIMI-API-KEY-FILE: keys/my-kimi.txt # inline comment', 'Discord:', '  Token-File: "plugins/FuguSoundboard/keys/my-token.txt" # rotated'].join('\n');
      const r3 = runPsCommand(`. ${psQuote(INFRA_PS1)}; $a = @(Get-FuguYamlDottedValues -Text ${psQuote(yamlText)} -DottedKey 'kimi-api-key-file') -join ','; $b = @(Get-FuguYamlDottedValues -Text ${psQuote(yamlText)} -DottedKey 'discord.token-file') -join ','; 'yaml1=' + $a; 'yaml2=' + $b`);
      expectOk(r3, 'R3 YAML dotted parse');
      assert.ok((r3.stdout || '').includes('yaml1=keys/my-kimi.txt'), r3.stdout);
      assert.ok((r3.stdout || '').includes('yaml2=plugins/FuguSoundboard/keys/my-token.txt'));
    });

    await test('R3 Commit-FuguControlEpoch -GenerationId mismatch refused before commit, correct id commits', () => {
      const t = path.join(ROOT, 'r3-commit-target');
      fs.cpSync(preInitSource, t, { recursive: true });
      const gs = JSON.parse(readText(t, '.fugu-infra/generation-state.json'));
      gs.instanceId = instanceIdFor(t);
      writeText(t, '.fugu-infra/generation-state.json', JSON.stringify(gs, null, 2) + '\n');
      initManaged(t, backupRoot, 'init-r3-commit');
      const tId = instanceIdFor(t);
      const cmd = `. ${psQuote(INFRA_PS1)}; $op = Enter-FuguOpLock -Target ${psQuote(t)} -RunId 'r3-commit-1'; $hw = Enter-FuguHwmLock -BackupRoot ${psQuote(backupRoot)} -InstanceId ${psQuote(tId)} -RunId 'r3-commit-1'; try { $res = Reserve-FuguControlEpoch -Target ${psQuote(t)} -BackupRoot ${psQuote(backupRoot)} -RunId 'r3-commit-1'; $null = Set-FuguMaintenanceLockState -Target ${psQuote(t)} -State IN_PROGRESS_RESTORE -RunId 'r3-commit-1'; $wrongMsg = ''; try { $null = Commit-FuguControlEpoch -Target ${psQuote(t)} -BackupRoot ${psQuote(backupRoot)} -RunId 'r3-commit-1' -ReservedEpoch $res.reservedControlEpoch -DeploymentId ${psQuote(DEP_A)} -GenerationId ('f' * 64) } catch { $wrongMsg = $_.Exception.Message }; $paths = Get-FuguInfraPaths -Target ${psQuote(t)} -BackupRoot ${psQuote(backupRoot)} -InstanceId ${psQuote(tId)}; $hwmAfterWrong = (Read-FuguJsonSafe -Path $paths.hwm).object.state; $ok = Commit-FuguControlEpoch -Target ${psQuote(t)} -BackupRoot ${psQuote(backupRoot)} -RunId 'r3-commit-1' -ReservedEpoch $res.reservedControlEpoch -DeploymentId ${psQuote(DEP_A)} -GenerationId ${psQuote(gs.generationId)}; [pscustomobject][ordered]@{ wrongMsg = $wrongMsg; stateAfterWrong = $hwmAfterWrong; epoch = [long]$res.reservedControlEpoch; committedEpoch = [long]$ok.controlEpoch } | ConvertTo-Json -Compress } finally { Release-FuguHwmLock -Lock $hw; Release-FuguOpLock -Lock $op }`;
      const out = expectOk(runPsCommand(cmd), 'R3 commit generation check');
      assert.match(out.wrongMsg, /GENERATION_ID_MISMATCH/);
      assert.equal(out.stateAfterWrong, 'RESERVED');
      assert.equal(out.committedEpoch, out.epoch);
    });

    await test('R3 Step1 evacuation-complete marker: interrupted evacuation redone on same-run continuation', () => {
      const t = path.join(ROOT, 'r3-evac-target');
      fs.cpSync(preInitSource, t, { recursive: true });
      const gs = JSON.parse(readText(t, '.fugu-infra/generation-state.json'));
      gs.instanceId = instanceIdFor(t);
      writeText(t, '.fugu-infra/generation-state.json', JSON.stringify(gs, null, 2) + '\n');
      initManaged(t, backupRoot, 'init-r3-evac');
      writeText(t, 'plugins/FuguBags/bags.yml', 'PRE-EVAC-BAGS-CONTENT\n');
      writeText(t, 'plugins/FuguCore/unknown-evac.yml', 'x: 1\n');
      expectFail(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'r3-evac-1', allowCrossInstance: true }), 'r3 evac first stop', /UNKNOWN_SURPLUS_STOP/);
      const tId = instanceIdFor(t);
      const preservedRun = path.join(backupRoot, 'state', tId, 'preserved', 'r3-evac-1');
      assert.ok(fs.existsSync(path.join(preservedRun, 'evacuation-complete')), 'marker after completed Step1');
      assert.equal(fs.readFileSync(path.join(preservedRun, 'files', 'plugins', 'FuguBags', 'bags.yml'), 'utf8'), 'PRE-EVAC-BAGS-CONTENT\n');
      // Simulate a crash mid-evacuation: marker, some preserved files and the
      // change-set are gone, and placement never started (unknown surplus stop).
      fs.unlinkSync(path.join(preservedRun, 'evacuation-complete'));
      fs.unlinkSync(path.join(preservedRun, 'files', 'plugins', 'FuguBags', 'bags.yml'));
      fs.unlinkSync(path.join(preservedRun, 'files', 'plugins', 'FuguCore', 'config.yml'));
      fs.unlinkSync(path.join(t, '.fugu-infra', 'change-set.json'));
      fs.unlinkSync(path.join(t, 'plugins', 'FuguCore', 'unknown-evac.yml'));
      expectOk(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'r3-evac-1', allowCrossInstance: true }), 'r3 evac continuation');
      assert.ok(fs.existsSync(path.join(preservedRun, 'evacuation-complete')), 'marker rewritten by redo');
      assert.equal(fs.readFileSync(path.join(preservedRun, 'files', 'plugins', 'FuguBags', 'bags.yml'), 'utf8'), 'PRE-EVAC-BAGS-CONTENT\n');
      const preservedCore = fs.readFileSync(path.join(preservedRun, 'files', 'plugins', 'FuguCore', 'config.yml'), 'utf8');
      assert.ok(preservedCore.includes('__RESUPPLY_REQUIRED__'));
      assert.ok(!preservedCore.includes(SRC.daily));
      const cs = JSON.parse(readText(t, '.fugu-infra/change-set.json'));
      assert.ok(cs.modified.includes('plugins/FuguBags/bags.yml'), 'change-set rewritten by redo');
      const maint = JSON.parse(readText(t, '.fugu-infra/maintenance.lock.json'));
      assert.equal(maint.state, 'CLEAR');
    });

    await test('R3 CRLF inline resupply preserves line endings through backup->restore Step3 rehash', () => {
      const toCrlf = (d, rel) => {
        const p = path.join(d, ...rel.split('/'));
        const txt = fs.readFileSync(p, 'utf8');
        fs.writeFileSync(p, txt.replace(/\r\n/g, '\n').split('\n').join('\r\n'), 'utf8');
      };
      const v = variantBackup('r3crlf', {}, (d) => {
        toCrlf(d, 'server.properties');
        toCrlf(d, 'plugins/FuguCore/config.yml');
        toCrlf(d, 'plugins/DiscordSRV/config.yml');
      });
      expectOk(v.res, 'r3 crlf backup');
      const man = JSON.parse(fs.readFileSync(path.join(v.br, 'captures', 'capture-r3crlf', 'backup-manifest.json'), 'utf8'));
      const archivedCore = readText(path.join(v.br, 'captures', 'capture-r3crlf'), 'files/plugins/FuguCore/config.yml');
      assert.ok(archivedCore.includes('\r\n'), 'archived masked config keeps CRLF');
      assert.ok(archivedCore.includes('__RESUPPLY_REQUIRED__'));
      const fresh = path.join(ROOT, 'r3-crlf-restore-target');
      fs.mkdirSync(fresh, { recursive: true });
      const res = runRestore(fresh, v.br, { captureId: 'capture-r3crlf', supplyDir: supplyMain, runId: 'r3-crlf-restore-1' });
      const out = expectOk(res, 'r3 crlf restore');
      assert.equal(out.generationId, man.generationId);
      for (const rel of ['server.properties', 'plugins/FuguCore/config.yml', 'plugins/DiscordSRV/config.yml']) {
        const txt = readText(fresh, rel);
        assert.ok(txt.includes('\r\n'), rel + ' keeps CRLF');
        assert.ok(!txt.replace(/\r\n/g, '').includes('\n'), rel + ' has no bare LF');
      }
      assert.ok(readText(fresh, 'server.properties').includes('rcon.password=' + SUP.rcon));
      assert.ok(readText(fresh, 'plugins/FuguCore/config.yml').includes(SUP.daily));
    });

    await test('R3 consumed-jti validated at effective (alt CWD) path, not hardcoded default', () => {
      const v = variantBackup('r3consumed', {}, (d) => {
        writeText(d, 'media-gateway/alt/media-assets/consumed-jti.tsv', 'jti-alt\t4102444800\n');
        writeBytes(d, 'media-gateway/alt/media-assets/blocks/block.bin', Buffer.from('ALTBLOCK\n'));
        const batAbs = path.join(d, 'media-gateway', 'start-gateway.bat');
        fs.writeFileSync(batAbs, fs.readFileSync(batAbs, 'utf8').replace('cd /d "%~dp0"', 'cd /d "%~dp0alt"'), 'utf8');
      });
      expectOk(v.res, 'r3 consumed alt backup');
      const man = JSON.parse(fs.readFileSync(path.join(v.br, 'captures', 'capture-r3consumed', 'backup-manifest.json'), 'utf8'));
      assert.ok(man.files.some((f) => f.relPath === 'media-gateway/alt/media-assets/consumed-jti.tsv'));
      const altId = 'capture-r3consumed-broken';
      const altDir = path.join(v.br, 'captures', altId);
      fs.cpSync(path.join(v.br, 'captures', 'capture-r3consumed'), altDir, { recursive: true });
      rewriteManifest(altDir, (m) => { m.captureId = altId; });
      mutateArchivedFile(altDir, 'media-gateway/alt/media-assets/consumed-jti.tsv', () => Buffer.from('broken-line\n'));
      const fresh = path.join(ROOT, 'r3-consumed-target');
      fs.mkdirSync(fresh, { recursive: true });
      expectFail(runRestore(fresh, v.br, { captureId: altId, supplyDir: supplyMain, runId: 'r3-consumed-restore-1' }), 'r3 consumed alt broken', /CONSUMED_JTI_INVALID/);
    });

    await test('R3 dynamic secrets: --jev-key-file, discord.token-file, --discord-webhook-file resupplied to custom paths', () => {
      const v = variantBackup('r3dyn3', {}, (d) => {
        writeText(d, 'ai-worker/keys/my-jev.txt', SRC.typesafe + '\n');
        fs.unlinkSync(path.join(d, 'ai-worker', 'typesafe-api-key.txt'));
        const workerBat = path.join(d, 'ai-worker', 'start-worker.bat');
        fs.writeFileSync(workerBat, fs.readFileSync(workerBat, 'utf8').replace(/\r\n$/, '') + ' --jev-key-file "%~dp0keys/my-jev.txt"\r\n', 'utf8');
        writeText(d, 'media-gateway/keys/my-webhook.url', 'https://discord.com/api/webhooks/123456789/' + SRC.webhook + '\n');
        fs.unlinkSync(path.join(d, 'media-gateway', 'discord-webhook.url'));
        const gwBat = path.join(d, 'media-gateway', 'start-gateway.bat');
        fs.writeFileSync(gwBat, fs.readFileSync(gwBat, 'utf8').replace(/\r\n$/, '') + ' --discord-webhook-file "%~dp0keys/my-webhook.url"\r\n', 'utf8');
        writeText(d, 'plugins/FuguSoundboard/keys/my-token.txt', SRC.soundboardBot + '\n');
        fs.unlinkSync(path.join(d, 'plugins', 'FuguSoundboard', 'discord-bot-token.txt'));
        const sbCfg = path.join(d, 'plugins', 'FuguSoundboard', 'config.yml');
        fs.writeFileSync(sbCfg, fs.readFileSync(sbCfg, 'utf8') + 'discord:\n  token-file: "keys/my-token.txt"\n', 'utf8');
      });
      expectOk(v.res, 'r3 dyn3 backup');
      const man = JSON.parse(fs.readFileSync(path.join(v.br, 'captures', 'capture-r3dyn3', 'backup-manifest.json'), 'utf8'));
      for (const rel of ['ai-worker/keys/my-jev.txt', 'media-gateway/keys/my-webhook.url', 'plugins/FuguSoundboard/keys/my-token.txt']) {
        assert.ok(!man.files.some((f) => f.relPath === rel), 'dynamic secret not captured: ' + rel);
      }
      const fresh = path.join(ROOT, 'r3-dyn3-restore-target');
      fs.mkdirSync(fresh, { recursive: true });
      expectOk(runRestore(fresh, v.br, { captureId: 'capture-r3dyn3', supplyDir: supplyMain, runId: 'r3-dyn3-restore-1' }), 'r3 dyn3 restore');
      assert.equal(readText(fresh, 'ai-worker/keys/my-jev.txt').trim(), SUP.typesafe);
      assert.equal(readText(fresh, 'media-gateway/keys/my-webhook.url').trim(), 'https://discord.com/api/webhooks/123456789/' + SUP.webhook);
      assert.equal(readText(fresh, 'plugins/FuguSoundboard/keys/my-token.txt').trim(), SUP.soundboardBot);
    });

    await test('R3 dynamic YAML inline comment + uppercase key resolves; control-segment target refused', () => {
      const v = variantBackup('r3dyncomment', {}, (d) => {
        writeText(d, 'plugins/FuguDiscordHub/keys/my-kimi.txt', SRC.kimi + '\n');
        fs.unlinkSync(path.join(d, 'plugins', 'FuguDiscordHub', 'kimi-api-key.txt'));
        const cfgAbs = path.join(d, 'plugins', 'FuguDiscordHub', 'config.yml');
        fs.writeFileSync(cfgAbs, fs.readFileSync(cfgAbs, 'utf8').replace('kimi-api-key-file: kimi-api-key.txt', 'KIMI-API-KEY-FILE: keys/my-kimi.txt # rotated quarterly'), 'utf8');
      });
      expectOk(v.res, 'r3 dyn comment backup');
      const fresh = path.join(ROOT, 'r3-dyncomment-restore-target');
      fs.mkdirSync(fresh, { recursive: true });
      expectOk(runRestore(fresh, v.br, { captureId: 'capture-r3dyncomment', supplyDir: supplyMain, runId: 'r3-dyncomment-restore-1' }), 'r3 dyn comment restore');
      assert.equal(readText(fresh, 'plugins/FuguDiscordHub/keys/my-kimi.txt').trim(), SUP.kimi);
      const vc = variantBackup('r3dyncontrol', {}, (d) => {
        writeText(d, 'controller/evil-secret.txt', SRC.kimi + '\n');
        const cfgAbs = path.join(d, 'plugins', 'FuguDiscordHub', 'config.yml');
        fs.writeFileSync(cfgAbs, fs.readFileSync(cfgAbs, 'utf8').replace('kimi-api-key-file: kimi-api-key.txt', 'kimi-api-key-file: controller/evil-secret.txt'), 'utf8');
      });
      expectFail(vc.res, 'r3 control segment dynamic secret', /EFFECTIVE_PATH_UNRESOLVED|DYNAMIC_SECRET/);
      assert.ok(!fs.existsSync(path.join(vc.br, 'captures', 'capture-r3dyncontrol')));
    });

    await test('R3 map-gateway/map-gateway.properties present captured and restored', () => {
      const v = variantBackup('r3mapprops', {}, (d) => {
        seedDb(path.join(d, 'map-gateway', 'custom-sessions.db'), 'sessions', {});
        fs.unlinkSync(path.join(d, 'map-gateway', 'sessions.db'));
        writeText(d, 'map-gateway/map-gateway.properties', 'sessionsDbPath=custom-sessions.db\n');
      });
      expectOk(v.res, 'r3 mapprops backup');
      const man = JSON.parse(fs.readFileSync(path.join(v.br, 'captures', 'capture-r3mapprops', 'backup-manifest.json'), 'utf8'));
      assert.ok(man.files.some((f) => f.relPath === 'map-gateway/map-gateway.properties'), 'properties captured when present');
      assert.ok(man.files.some((f) => f.relPath === 'map-gateway/custom-sessions.db'));
      assert.ok(!man.files.some((f) => f.relPath === 'map-gateway/sessions.db'));
      const fresh = path.join(ROOT, 'r3-mapprops-restore-target');
      fs.mkdirSync(fresh, { recursive: true });
      expectOk(runRestore(fresh, v.br, { captureId: 'capture-r3mapprops', supplyDir: supplyMain, runId: 'r3-mapprops-restore-1' }), 'r3 mapprops restore');
      assert.equal(readText(fresh, 'map-gateway/map-gateway.properties'), 'sessionsDbPath=custom-sessions.db\n');
      assert.ok(fs.existsSync(path.join(fresh, 'map-gateway', 'custom-sessions.db')));
      assert.ok(!fs.existsSync(path.join(fresh, 'map-gateway', 'sessions.db')));
    });

    await test('R3 manifest generationId mismatch refused (placement path and already-committed continuation)', () => {
      const capId = 'capture-r3genmis-1';
      const capDir = path.join(backupRoot, 'captures', capId);
      fs.cpSync(archiveMain, capDir, { recursive: true });
      rewriteManifest(capDir, (m) => { m.captureId = capId; m.generationId = '0'.repeat(64); });
      const tamperSha = sha256File(path.join(capDir, 'backup-manifest.json'));
      const fresh = path.join(ROOT, 'r3-genmis-target');
      fs.mkdirSync(fresh, { recursive: true });
      expectFail(runRestore(fresh, backupRoot, { captureId: capId, supplyDir: supplyMain, runId: 'r3-genmis-1' }), 'r3 gen mismatch placement', /GENERATION_ID_MISMATCH/);
      const t = path.join(ROOT, 'r3-genmis-committed-target');
      fs.mkdirSync(t, { recursive: true });
      expectOk(runRestore(t, backupRoot, { captureId: captureMain, supplyDir: supplyMain, runId: 'r3-genmis-base-1' }), 'r3 genmis baseline');
      const tId = instanceIdFor(t);
      const hwmPath = path.join(backupRoot, 'state', tId + '-epoch-hwm.json');
      const hwmBase = JSON.parse(fs.readFileSync(hwmPath, 'utf8'));
      const epochBase = hwmBase.committedEpoch;
      const resumeRun = 'r3-genmis-resume-1';
      writeText(backupRoot, `state/${tId}/epoch-reservations/${resumeRun}.json`, JSON.stringify({ schemaVersion: 1, instanceId: tId, runId: resumeRun, reservedEpoch: epochBase, reservedAtUtc: '2026-01-01T00:00:00Z' }) + '\n');
      writeText(backupRoot, `state/${tId}/preserved/${resumeRun}/pre-state.json`, JSON.stringify({ schemaVersion: 1, runId: resumeRun, instanceId: tId, targetClass: 'SYNTHETIC_ISOLATED', captureId: capId, archiveManifestSha256: tamperSha, reservedControlEpoch: epochBase, preMaxEpoch: epochBase, priorChangeSetSha256: null }) + '\n');
      const hwmCrash = { ...hwmBase, state: 'COMMITTED', reservedEpoch: null, reservedRunId: null, reservedAtUtc: null, lastCommittedRunId: resumeRun, lastCommittedAtUtc: '2026-01-01T00:00:00Z' };
      fs.writeFileSync(hwmPath, JSON.stringify(hwmCrash, null, 2) + '\n');
      writeText(t, '.fugu-infra/maintenance.lock.json', JSON.stringify({ schemaVersion: 1, instanceId: tId, state: 'IN_PROGRESS_RESTORE', runId: resumeRun, updatedAtUtc: '2026-01-01T00:00:00Z' }, null, 2) + '\n');
      writeText(t, '.fugu-infra/generation-state.json', JSON.stringify({ schemaVersion: 1, instanceId: tId, state: 'IN_PROGRESS_RESTORE', runId: resumeRun, deploymentId: DEP_A, generationId: manifestMain.generationId, controlEpoch: epochBase, updatedAtUtc: '2026-01-01T00:00:00Z' }, null, 2) + '\n');
      writeText(t, 'controller/desired-state.json', JSON.stringify({ deploymentId: DEP_A, controlEpoch: epochBase, desiredState: 'MAINTENANCE' }, null, 2) + '\n');
      expectFail(runRestore(t, backupRoot, { captureId: capId, supplyDir: supplyMain, runId: resumeRun, allowCrossInstance: true }), 'r3 gen mismatch already-committed', /GENERATION_ID_MISMATCH/);
      const maint = JSON.parse(readText(t, '.fugu-infra/maintenance.lock.json'));
      assert.equal(maint.state, 'IN_PROGRESS_RESTORE');
    });

    console.log(`ALL ${passed} TESTS PASSED`);
  } finally {
    fs.rmSync(ROOT, { recursive: true, force: true });
  }
}

main().catch((e) => {
  console.error(e && e.stack ? e.stack : e);
  process.exit(1);
});
