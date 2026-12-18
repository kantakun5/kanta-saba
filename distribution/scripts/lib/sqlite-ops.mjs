// B-221 Wave1 W1-A SQLite / canonical-config operations.
// Node.js v24 standard node:sqlite only. No external dependencies.
// Backup/restore call this file as a CLI; tests may also import the exported functions.
import { DatabaseSync } from 'node:sqlite';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

export function sha256Hex(data) {
  return crypto.createHash('sha256').update(data).digest('hex').toLowerCase();
}
export function sha256File(filePath) {
  return sha256Hex(fs.readFileSync(filePath));
}
function fail(code, message) {
  const e = new Error(message);
  e.code = code;
  return e;
}
function toNumOrNull(raw) {
  if (raw === null || raw === undefined) return null;
  if (typeof raw === 'string' && raw.trim() === '') return null;
  const n = Number(raw);
  return Number.isFinite(n) ? n : null;
}
function decodeEscapedText(raw, code) {
  let out = '';
  for (let i = 0; i < raw.length; i++) {
    const c = raw[i];
    if (c !== '\\') { out += c; continue; }
    if (i + 1 >= raw.length) throw fail(code, 'trailing escape');
    const n = raw[++i];
    if (n === 't') out += '\t';
    else if (n === 'n') out += '\n';
    else if (n === 'r') out += '\r';
    else if (n === 'f') out += '\f';
    else if (n === 'b') out += '\b';
    else if (n === 'u') {
      while (i + 1 < raw.length && raw[i + 1] === 'u') i++;
      const hex = raw.slice(i + 1, i + 5);
      if (!/^[0-9a-fA-F]{4}$/.test(hex)) throw fail(code, 'bad unicode escape');
      out += String.fromCharCode(parseInt(hex, 16));
      i += 4;
    } else out += n;
  }
  return out;
}
function openDb(dbPath, readOnly) {
  const db = new DatabaseSync(dbPath, { readOnly: !!readOnly });
  try { db.exec('PRAGMA busy_timeout=15000'); } catch (_) {}
  return db;
}
function qident(name) { return '"' + String(name).replace(/"/g, '""') + '"'; }
function tableExists(db, name) {
  return !!db.prepare("SELECT name FROM sqlite_master WHERE type='table' AND name=?").get(name);
}
function safeQuery(db, sql, params = []) {
  try { return db.prepare(sql).all(...params); } catch (_) { return null; }
}
function safeGet(db, sql, params = []) {
  try { return db.prepare(sql).get(...params); } catch (_) { return undefined; }
}

export function vacuumInto(srcDbPath, destDbPath) {
  if (!fs.existsSync(srcDbPath)) throw fail('SQLITE_SOURCE_MISSING', 'source db missing');
  fs.mkdirSync(path.dirname(destDbPath), { recursive: true });
  if (fs.existsSync(destDbPath)) fs.unlinkSync(destDbPath);
  for (const suf of ['-wal', '-shm', '-journal']) {
    try { if (fs.existsSync(destDbPath + suf)) fs.unlinkSync(destDbPath + suf); } catch (_) {}
  }
  const db = openDb(srcDbPath, true);
  try {
    const esc = String(destDbPath).replace(/'/g, "''");
    db.exec(`VACUUM INTO '${esc}'`);
  } finally { db.close(); }
  if (!fs.existsSync(destDbPath) || fs.statSync(destDbPath).size <= 0) {
    throw fail('VACUUM_INTO_FAILED', 'vacuum destination missing or empty');
  }
  return { ok: true, destDbPath, size: fs.statSync(destDbPath).size };
}

export function integrityCheck(dbPath) {
  const db = openDb(dbPath, true);
  try {
    const rows = db.prepare('PRAGMA integrity_check').all();
    const values = rows.map((r) => Object.values(r)[0]);
    const ok = values.length === 1 && values[0] === 'ok';
    return { ok, result: values };
  } finally { db.close(); }
}

export function structuralSnapshot(dbPath) {
  const db = openDb(dbPath, true);
  try {
    const objects = db.prepare("SELECT type,name,tbl_name,sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' ORDER BY type,name").all()
      .map((r) => ({ type: r.type, name: r.name, tbl_name: r.tbl_name, sql: r.sql ? String(r.sql).trim().replace(/;+\s*$/, '') : null }));
    const tables = [];
    for (const o of objects.filter((x) => x.type === 'table')) {
      const cols = db.prepare(`PRAGMA table_info(${qident(o.name)})`).all()
        .map((c) => ({ name: c.name, type: c.type, notnull: c.notnull, dflt_value: c.dflt_value, pk: c.pk }));
      const fks = db.prepare(`PRAGMA foreign_key_list(${qident(o.name)})`).all()
        .map((c) => ({ from: c.from, table: c.table, to: c.to, on_update: c.on_update, on_delete: c.on_delete }));
      const idxs = [];
      for (const ix of db.prepare(`PRAGMA index_list(${qident(o.name)})`).all()) {
        const icols = db.prepare(`PRAGMA index_info(${qident(ix.name)})`).all().map((x) => x.name);
        idxs.push({ name: ix.name, unique: ix.unique, origin: ix.origin, columns: icols });
      }
      tables.push({ name: o.name, sql: o.sql, columns: cols, foreignKeys: fks, indexes: idxs });
    }
    const ddlFingerprintSha256 = sha256Hex(canonicalStringifyValue({ objects }));
    return {
      objects,
      tables,
      triggers: objects.filter((x) => x.type === 'trigger'),
      views: objects.filter((x) => x.type === 'view'),
      ddlFingerprintSha256,
    };
  } finally { db.close(); }
}

export function getDbEpochs(dbPath) {
  if (!dbPath || !fs.existsSync(dbPath)) return { controlEpoch: null, dbEpoch: null, schemaHistoryMax: null, userVersion: null, schemaMetaVersion: null };
  const db = openDb(dbPath, true);
  try {
    let controlEpoch = null;
    const cc = safeGet(db, 'SELECT control_epoch FROM control_contract WHERE id=1');
    if (cc) controlEpoch = toNumOrNull(cc.control_epoch);
    let schemaHistoryMax = null;
    const sh = safeGet(db, 'SELECT MAX(version) AS v FROM schema_history');
    if (sh) schemaHistoryMax = toNumOrNull(sh.v);
    const uvRow = safeGet(db, 'PRAGMA user_version');
    const userVersion = uvRow ? toNumOrNull(Object.values(uvRow)[0]) : null;
    let schemaMetaVersion = null;
    if (tableExists(db, 'schema_meta')) {
      const byKey = safeGet(db, "SELECT v FROM schema_meta WHERE k='version'");
      const byKeyNum = byKey ? toNumOrNull(byKey.v) : null;
      if (byKeyNum !== null) schemaMetaVersion = byKeyNum;
      else {
        const byCol = safeGet(db, 'SELECT version FROM schema_meta ORDER BY version DESC LIMIT 1');
        if (byCol) schemaMetaVersion = toNumOrNull(byCol.version);
      }
    }
    // dbEpoch is the control epoch stored in the DB (control_contract), never the schema version.
    const dbEpoch = (controlEpoch !== null && Number.isFinite(controlEpoch)) ? controlEpoch : null;
    return { controlEpoch, dbEpoch, schemaHistoryMax, userVersion, schemaMetaVersion };
  } finally { db.close(); }
}

function namespaceValue(db, namespace, ddlFingerprintSha256) {
  const uvRow = safeGet(db, 'PRAGMA user_version');
  const userVersion = uvRow ? toNumOrNull(Object.values(uvRow)[0]) : null;
  if (namespace === 'fugu_core.schema_history') {
    const sh = safeGet(db, 'SELECT MAX(version) AS v FROM schema_history');
    const cc = safeGet(db, 'SELECT control_epoch FROM control_contract WHERE id=1');
    return { schemaHistoryMax: sh ? toNumOrNull(sh.v) : null, controlEpoch: cc ? toNumOrNull(cc.control_epoch) : null, userVersion };
  }
  if (namespace === 'fugu_map.schema_meta_version') {
    let v = null;
    if (tableExists(db, 'schema_meta')) {
      const byKey = safeGet(db, "SELECT v FROM schema_meta WHERE k='version'");
      if (byKey && byKey.v !== undefined && byKey.v !== null) v = toNumOrNull(byKey.v);
      else { const byCol = safeGet(db, 'SELECT version FROM schema_meta ORDER BY version DESC LIMIT 1'); if (byCol) v = toNumOrNull(byCol.version); }
    }
    return { schemaMetaVersion: v, userVersion };
  }
  if (namespace === 'fugu_fishing.user_version_and_kv_meta') {
    let kv = null;
    if (tableExists(db, 'schema_meta')) kv = safeQuery(db, 'SELECT * FROM schema_meta ORDER BY 1');
    return { userVersion, kv };
  }
  if (String(namespace || '').endsWith('.user_version')) return { userVersion };
  return { userVersion, ddlFingerprintSha256 };
}

export function inspectDb(dbPath, schemaNamespace) {
  const integ = integrityCheck(dbPath);
  const snap = structuralSnapshot(dbPath);
  const db = openDb(dbPath, true);
  let journalMode = null;
  let nsValue;
  try {
    const jm = safeGet(db, 'PRAGMA journal_mode');
    if (jm) journalMode = Object.values(jm)[0];
    nsValue = namespaceValue(db, schemaNamespace, snap.ddlFingerprintSha256);
  } finally { db.close(); }
  const epochs = getDbEpochs(dbPath);
  return {
    schemaNamespace: schemaNamespace || null,
    integrity: integ.ok ? 'ok' : 'failed',
    integrityOk: integ.ok,
    journalMode,
    userVersion: epochs.userVersion,
    schemaMetaVersion: epochs.schemaMetaVersion,
    schemaHistoryMax: epochs.schemaHistoryMax,
    controlEpoch: epochs.controlEpoch,
    dbEpoch: epochs.dbEpoch,
    namespaceValue: nsValue,
    ddlFingerprintSha256: snap.ddlFingerprintSha256,
    tables: snap.tables,
    triggers: snap.triggers,
    views: snap.views,
    objects: snap.objects,
  };
}

export function snapshotDb(srcDbPath, destDbPath, schemaNamespace) {
  vacuumInto(srcDbPath, destDbPath);
  const d = inspectDb(destDbPath, schemaNamespace);
  if (!d.integrityOk) throw fail('INTEGRITY_CHECK_FAILED', 'integrity_check not ok on snapshot');
  return d;
}

// --- WAL checkpoint -------------------------------------------------------
export function classifyCheckpoint(journalMode, row) {
  const mode = String(journalMode || '').toLowerCase();
  if (mode !== 'wal') {
    return { ok: false, code: 'CHECKPOINT_NOT_APPLICABLE', journalMode: journalMode || null, busy: row ? row.busy : null, log: row ? row.log : null, checkpointed: row ? row.checkpointed : null };
  }
  if (!row || row.busy === undefined || row.log === undefined || row.checkpointed === undefined) {
    return { ok: false, code: 'CHECKPOINT_INCOMPLETE', journalMode: mode, busy: null, log: null, checkpointed: null };
  }
  const busy = Number(row.busy), log = Number(row.log), checkpointed = Number(row.checkpointed);
  if (log < 0 || checkpointed < 0) {
    return { ok: false, code: 'CHECKPOINT_NOT_APPLICABLE', journalMode: mode, busy, log, checkpointed };
  }
  if (busy !== 0 || log !== checkpointed) {
    return { ok: false, code: 'CHECKPOINT_INCOMPLETE', journalMode: mode, busy, log, checkpointed };
  }
  return { ok: true, code: 'CHECKPOINT_OK', journalMode: mode, busy, log, checkpointed };
}

export function checkpointWal(dbPath, mode = 'PASSIVE') {
  const m = ['PASSIVE', 'FULL', 'RESTART', 'TRUNCATE'].includes(String(mode).toUpperCase()) ? String(mode).toUpperCase() : 'PASSIVE';
  const db = openDb(dbPath, false);
  try {
    const jmRow = db.prepare('PRAGMA journal_mode').get();
    const journalMode = jmRow ? Object.values(jmRow)[0] : null;
    if (String(journalMode || '').toLowerCase() !== 'wal') {
      return classifyCheckpoint(journalMode, null);
    }
    const row = db.prepare(`PRAGMA wal_checkpoint(${m})`).get();
    return classifyCheckpoint(journalMode, row);
  } finally { db.close(); }
}

// --- strict canonical JSON -------------------------------------------------
export function canonicalStringifyValue(v) {
  if (v === null) return 'null';
  if (typeof v === 'number') return JSON.stringify(v);
  if (typeof v === 'boolean') return v ? 'true' : 'false';
  if (typeof v === 'string') return JSON.stringify(v);
  if (Array.isArray(v)) return '[' + v.map(canonicalStringifyValue).join(',') + ']';
  if (typeof v === 'object') {
    const keys = Object.keys(v).sort();
    return '{' + keys.map((k) => JSON.stringify(k) + ':' + canonicalStringifyValue(v[k])).join(',') + '}';
  }
  throw fail('CANONICAL_UNSUPPORTED', 'unsupported value type');
}

export function canonicalJson(text) {
  const s = String(text);
  let i = 0;
  const err = (m) => fail('CANONICAL_JSON_INVALID', m + ' at offset ' + i);
  function ws() { while (i < s.length && (s[i] === ' ' || s[i] === '\t' || s[i] === '\n' || s[i] === '\r')) i++; }
  function parseString() {
    if (s[i] !== '"') throw err('expected string');
    i++;
    let out = '';
    while (i < s.length) {
      const c = s[i++];
      if (c === '"') return out;
      if (c === '\\') {
        if (i >= s.length) throw err('bad escape');
        const e = s[i++];
        if (e === '"' || e === '\\' || e === '/') out += e;
        else if (e === 'b') out += '\b';
        else if (e === 'f') out += '\f';
        else if (e === 'n') out += '\n';
        else if (e === 'r') out += '\r';
        else if (e === 't') out += '\t';
        else if (e === 'u') {
          const hex = s.slice(i, i + 4);
          if (!/^[0-9a-fA-F]{4}$/.test(hex)) throw err('bad unicode escape');
          out += String.fromCharCode(parseInt(hex, 16));
          i += 4;
        } else throw err('bad escape');
      } else {
        if (c.charCodeAt(0) < 0x20) throw err('control char in string');
        out += c;
      }
    }
    throw err('unterminated string');
  }
  function parseValue() {
    ws();
    if (i >= s.length) throw err('unexpected end');
    const c = s[i];
    if (c === '{') {
      i++; ws();
      const obj = {};
      const seen = new Set();
      if (s[i] === '}') { i++; return obj; }
      for (;;) {
        ws();
        const k = parseString();
        if (seen.has(k)) throw err('duplicate key');
        seen.add(k);
        ws(); if (s[i] !== ':') throw err('expected colon'); i++;
        obj[k] = parseValue();
        ws();
        if (s[i] === ',') { i++; continue; }
        if (s[i] === '}') { i++; return obj; }
        throw err('expected comma or brace');
      }
    }
    if (c === '[') {
      i++; ws();
      const arr = [];
      if (s[i] === ']') { i++; return arr; }
      for (;;) {
        arr.push(parseValue());
        ws();
        if (s[i] === ',') { i++; continue; }
        if (s[i] === ']') { i++; return arr; }
        throw err('expected comma or bracket');
      }
    }
    if (c === '"') return parseString();
    if (s.startsWith('true', i)) { i += 4; return true; }
    if (s.startsWith('false', i)) { i += 5; return false; }
    if (s.startsWith('null', i)) { i += 4; return null; }
    const m = /^-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?/.exec(s.slice(i));
    if (!m) throw err('invalid literal');
    i += m[0].length;
    return Number(m[0]);
  }
  ws();
  const v = parseValue();
  ws();
  if (i !== s.length) throw err('trailing content');
  return canonicalStringifyValue(v);
}

// --- canonical properties --------------------------------------------------
export function canonicalProperties(text, maskKeys = ['rcon.password']) {
  const masks = new Set(maskKeys);
  const map = new Map();
  const canonEscape = (s) => String(s).replace(/\\/g, '\\\\').replace(/\n/g, '\\n').replace(/\r/g, '\\r').replace(/\t/g, '\\t').replace(/\f/g, '\\f');
  for (const rawLine of String(text).split(/\r?\n/)) {
    const trimmed = rawLine.trim();
    if (trimmed === '' || trimmed.startsWith('#') || trimmed.startsWith('!')) continue;
    // continuation lines are ambiguous for this gate: refuse rather than guess
    const trailingBs = (rawLine.match(/\\+$/g) || [''])[0].length;
    if (trailingBs % 2 === 1) throw fail('CANONICAL_PROPERTIES_INVALID', 'continuation line unsupported');
    let sep = -1;
    for (let i = 0; i < rawLine.length; i++) {
      const c = rawLine[i];
      if (c === '\\') { i++; continue; }
      if (c === '=' || c === ':') { sep = i; break; }
    }
    if (sep < 0) throw fail('CANONICAL_PROPERTIES_INVALID', 'line without separator');
    const rawKey = rawLine.slice(0, sep).replace(/^[ \t]+/, '').replace(/(?<!\\)[ \t]+$/, '');
    const rawValue = rawLine.slice(sep + 1).replace(/^[ \t]+/, '');
    const key = decodeEscapedText(rawKey, 'CANONICAL_PROPERTIES_INVALID');
    let value = decodeEscapedText(rawValue, 'CANONICAL_PROPERTIES_INVALID');
    if (key === '') throw fail('CANONICAL_PROPERTIES_INVALID', 'bad key');
    if (masks.has(key)) value = '__RESUPPLY_REQUIRED__';
    if (map.has(key)) throw fail('CANONICAL_PROPERTIES_INVALID', 'duplicate key: ' + key);
    map.set(key, value);
  }
  return [...map.keys()].sort().map((k) => canonEscape(k) + '=' + canonEscape(map.get(k))).join('\n') + (map.size ? '\n' : '');
}

// --- canonical YAML (mapping subset, deterministic; fail-closed beyond it) -
function stripYamlComment(line) {
  let inS = false, inD = false;
  for (let idx = 0; idx < line.length; idx++) {
    const c = line[idx];
    if (inD) { if (c === '\\') idx++; else if (c === '"') inD = false; continue; }
    if (inS) { if (c === "'") inS = false; continue; }
    if (c === '"') inD = true;
    else if (c === "'") inS = true;
    else if (c === '#' && (idx === 0 || line[idx - 1] === ' ' || line[idx - 1] === '\t')) return line.slice(0, idx).replace(/\s+$/, '');
  }
  return line;
}
function yamlUnquote(k) {
  const t = k.trim();
  if (t.startsWith('"') && t.endsWith('"') && t.length >= 2) {
    return decodeEscapedText(t.slice(1, -1), 'CANONICAL_YAML_INVALID');
  }
  if (t.startsWith("'") && t.endsWith("'") && t.length >= 2) return t.slice(1, -1).replace(/''/g, "'");
  return t;
}
function splitYamlMapping(text) {
  if (!text) return null;
  const first = text[0];
  if (first === '"' || first === "'") {
    let i = 1;
    while (i < text.length) {
      const c = text[i];
      if (first === '"' && c === '\\') { i += 2; continue; }
      if (c === first) {
        if (first === "'" && text[i + 1] === "'") { i += 2; continue; }
        break;
      }
      i++;
    }
    if (i >= text.length) return null;
    const rest = text.slice(i + 1);
    if (!rest.startsWith(':')) return null;
    const after = rest.slice(1);
    if (after !== '' && after[0] !== ' ' && after[0] !== '\t') return null;
    return { keyRaw: text.slice(0, i + 1), value: after.trim() };
  }
  for (let i = 0; i < text.length; i++) {
    if (text[i] !== ':') continue;
    const next = text[i + 1];
    if (next === undefined || next === ' ' || next === '\t') {
      const keyRaw = text.slice(0, i);
      if (keyRaw.trim() === '') return null;
      return { keyRaw, value: text.slice(i + 1).trim() };
    }
  }
  return null;
}
function isCompleteQuotedScalar(v) {
  if (v.length < 2) return false;
  const q = v[0];
  if (q !== '"' && q !== "'") return false;
  let i = 1;
  while (i < v.length) {
    const c = v[i];
    if (q === '"' && c === '\\') { i += 2; continue; }
    if (c === q) {
      if (q === "'" && v[i + 1] === "'") { i += 2; continue; }
      return v.slice(i + 1).trim() === '';
    }
    i++;
  }
  return false;
}
function foldBlockScalarLines(allLines) {
  const out = [];
  let i = 0;
  while (i < allLines.length) {
    const line = allLines[i];
    const m = /^(\s*(?:-\s+)?(?:[^:\n]*?:[ \t]*)?)([|>][+-]?\d*)[ \t]*(?:#.*)?$/.exec(line);
    if (!m) { out.push(line); i++; continue; }
    const keyIndent = (line.match(/^ */) || [''])[0].length;
    const style = m[2][0];
    const collected = [];
    let j = i + 1;
    for (; j < allLines.length; j++) {
      const l = allLines[j];
      if (l.trim() === '') { collected.push(l); continue; }
      const ind = (l.match(/^ */) || [''])[0].length;
      if (ind > keyIndent) collected.push(l);
      else break;
    }
    while (collected.length && collected[collected.length - 1].trim() === '') collected.pop();
    let blockIndent = null;
    for (const l of collected) { if (l.trim() !== '') { blockIndent = (l.match(/^ */) || [''])[0].length; break; } }
    const contentLines = collected.map((l) => (blockIndent === null ? '' : l.slice(Math.min(blockIndent, l.length))));
    let content;
    if (style === '|') content = contentLines.join('\n');
    else {
      content = '';
      for (const cl of contentLines) {
        if (cl === '') content += '\n';
        else { if (content !== '' && !content.endsWith('\n')) content += ' '; content += cl; }
      }
    }
    out.push(m[1] + JSON.stringify(content));
    i = j;
  }
  return out;
}
export function canonicalYaml(text, maskKeys = []) {
  const masks = new Set(maskKeys);
  const pad = (n) => String(n).padStart(6, '0');
  const entries = [];
  const stack = []; // {indent, segment, kind}
  const listCounters = new Map();
  const seen = new Set();
  const sourceText = String(text).replace(/^\uFEFF/, '');
  const lines = foldBlockScalarLines(sourceText.split(/\r?\n/));
  const checkValue = (value) => {
    const v = value.trim();
    if (v.startsWith('"') || v.startsWith("'")) {
      if (isCompleteQuotedScalar(v)) return;
      throw fail('CANONICAL_YAML_INVALID', 'unterminated quote or trailing token after quoted scalar');
    }
    if (/^[|>][+-]?\d*\s*$/.test(v)) throw fail('CANONICAL_YAML_INVALID', 'block scalar unsupported');
    if (/^[&*][^\s]+/.test(v) || /\s[&*][A-Za-z0-9_-]+(\s|$)/.test(v)) throw fail('CANONICAL_YAML_INVALID', 'anchor/alias unsupported');
  };
  lines.forEach((rawLine, lineIdx) => {
    const lead = (rawLine.match(/^[ \t]*/) || [''])[0];
    if (lead.includes('\t')) throw fail('CANONICAL_YAML_INVALID', 'tab indentation at line ' + (lineIdx + 1));
    const noComment = stripYamlComment(rawLine).replace(/\s+$/, '');
    if (noComment.trim() === '' || noComment.trim() === '---' || noComment.trim() === '...') return;
    const indent = (noComment.match(/^ */) || [''])[0].length;
    const trimmed = noComment.trim();
    const spaces = ' '.repeat(indent);
    const isList = trimmed === '-' || trimmed.startsWith('- ');
    if (isList) {
      for (;;) {
        const top = stack[stack.length - 1];
        if (top && top.indent > indent) { stack.pop(); continue; }
        if (top && top.kind === 'listitem' && top.indent === indent) { stack.pop(); continue; }
        break;
      }
      const parentPath = stack.map((f) => f.segment).join('.');
      const parentSort = stack.map((f) => f.segment).join('\u0001');
      const counterKey = parentPath + '|list|' + indent;
      const idx = listCounters.get(counterKey) || 0;
      listCounters.set(counterKey, idx + 1);
      const itemSeg = '-' + pad(idx);
      const curPath = parentPath ? parentPath + '.' + itemSeg : itemSeg;
      const curSort = parentSort ? parentSort + '\u0001' + itemSeg : itemSeg;
      const sub = trimmed.slice(1).trim();
      const split = sub !== '' ? splitYamlMapping(sub) : null;
      if (split) {
        const key = yamlUnquote(split.keyRaw);
        if (/:[ \t]/.test(key)) throw fail('CANONICAL_YAML_INVALID', 'quoted key collides with plain scalar form at line ' + (lineIdx + 1));
        let value = split.value;
        checkValue(value);
        if (masks.has(key)) value = '__RESUPPLY_REQUIRED__';
        const dupKey = curPath + '|' + key;
        if (seen.has(dupKey)) throw fail('CANONICAL_YAML_INVALID', 'duplicate key at line ' + (lineIdx + 1));
        seen.add(dupKey);
        entries.push({ sortKey: curSort + '\u0001' + key + '\u0001' + pad(indent + 2), idx: entries.length, text: spaces + '- ' + key + ':' + (value ? ' ' + value : '') });
        stack.push({ indent, segment: itemSeg, kind: 'listitem' });
        stack.push({ indent: indent + 2, segment: key, kind: 'map' });
      } else {
        checkValue(sub);
        entries.push({ sortKey: curSort + '\u0001' + pad(indent), idx: entries.length, text: spaces + '-' + (sub ? ' ' + sub : '') });
        stack.push({ indent, segment: itemSeg, kind: 'listitem' });
      }
      return;
    }
    while (stack.length && stack[stack.length - 1].indent >= indent) stack.pop();
    const parentPath = stack.map((f) => f.segment).join('.');
    const parentSort = stack.map((f) => f.segment).join('\u0001');
    const split = splitYamlMapping(trimmed);
    if (!split) throw fail('CANONICAL_YAML_INVALID', 'unsupported line at line ' + (lineIdx + 1));
    const key = yamlUnquote(split.keyRaw);
    if (/:[ \t]/.test(key)) throw fail('CANONICAL_YAML_INVALID', 'quoted key collides with plain scalar form at line ' + (lineIdx + 1));
    let value = split.value;
    checkValue(value);
    if (masks.has(key)) value = '__RESUPPLY_REQUIRED__';
    const dupKey = parentPath + '|' + indent + '|' + key;
    if (seen.has(dupKey)) throw fail('CANONICAL_YAML_INVALID', 'duplicate key at line ' + (lineIdx + 1));
    seen.add(dupKey);
    entries.push({ sortKey: (parentSort ? parentSort + '\u0001' : '') + key + '\u0001' + pad(indent), idx: entries.length, text: spaces + key + ':' + (value ? ' ' + value : '') });
    stack.push({ indent, segment: key, kind: 'map' });
  });
  entries.sort((a, b) => (a.sortKey < b.sortKey ? -1 : a.sortKey > b.sortKey ? 1 : a.idx - b.idx));
  return entries.map((e) => e.text).join('\n') + (entries.length ? '\n' : '');
}

// --- effective config ------------------------------------------------------
function globSegmentToRegExp(seg) {
  return new RegExp('^' + seg.split('*').map((p) => p.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')).join('.*') + '$');
}
function assertNoSymlinkComponent(absPath) {
  const st = fs.lstatSync(absPath);
  if (st.isSymbolicLink()) throw fail('REPARSE_POINT_REFUSED', 'path component is a symbolic link / reparse point');
  return st;
}
export function expandRelPattern(root, pattern) {
  const parts = pattern.split('/');
  let currents = [{ abs: root, rel: '' }];
  for (let pi = 0; pi < parts.length; pi++) {
    const part = parts[pi];
    const last = pi === parts.length - 1;
    const next = [];
    if (part === '**') {
      for (const cur of currents) {
        const collectDirs = (absDir, relDir) => {
          next.push({ abs: absDir, rel: relDir });
          let names = [];
          try { names = fs.readdirSync(absDir); } catch (_) { return; }
          for (const name of names.sort()) {
            const abs = path.join(absDir, name);
            const st = assertNoSymlinkComponent(abs);
            if (st.isDirectory()) collectDirs(abs, relDir ? relDir + '/' + name : name);
          }
        };
        const collectFiles = (absDir, relDir) => {
          let names = [];
          try { names = fs.readdirSync(absDir); } catch (_) { return; }
          for (const name of names.sort()) {
            const abs = path.join(absDir, name);
            const st = assertNoSymlinkComponent(abs);
            const rel = relDir ? relDir + '/' + name : name;
            if (st.isDirectory()) collectFiles(abs, rel);
            else next.push({ abs, rel });
          }
        };
        if (last) collectFiles(cur.abs, cur.rel);
        else collectDirs(cur.abs, cur.rel);
      }
      currents = next;
      continue;
    }
    for (const cur of currents) {
      if (!part.includes('*')) {
        const abs = path.join(cur.abs, part);
        if (fs.existsSync(abs)) {
          assertNoSymlinkComponent(abs);
          next.push({ abs, rel: cur.rel ? cur.rel + '/' + part : part });
        }
      } else {
        const re = globSegmentToRegExp(part);
        let names = fs.readdirSync(cur.abs);
        for (const name of names.sort()) {
          if (!re.test(name)) continue;
          const abs = path.join(cur.abs, name);
          const st = assertNoSymlinkComponent(abs);
          const isDir = st.isDirectory();
          if (!last && !isDir) continue;
          if (last && isDir) continue;
          next.push({ abs, rel: cur.rel ? cur.rel + '/' + name : name });
        }
      }
    }
    currents = next;
  }
  return currents.map((c) => c.rel).sort();
}
export function effectiveConfigHash(root, registry) {
  const patterns = registry.effectiveConfigInputs || [];
  const maskKeys = registry.effectiveConfigYamlMaskKeys || [];
  const rels = new Set();
  for (const p of patterns) for (const r of expandRelPattern(root, p)) rels.add(r);
  const files = [...rels].sort().map((rel) => {
    const abs = path.join(root, ...rel.split('/'));
    const text = fs.readFileSync(abs, 'utf8');
    let canon;
    if (rel.endsWith('.json')) canon = canonicalJson(text);
    else if (rel.endsWith('.properties')) canon = canonicalProperties(text, ['rcon.password']);
    else if (rel.endsWith('.yml') || rel.endsWith('.yaml')) canon = canonicalYaml(text, maskKeys);
    else throw fail('EFFECTIVE_CONFIG_UNSUPPORTED', 'unsupported config type: ' + rel);
    return { relPath: rel, sha256: sha256Hex(canon), canonicalSha256: sha256Hex(canon) };
  });
  const combinedSha256 = sha256Hex(files.map((f) => f.relPath + ':' + f.sha256).join('\n') + (files.length ? '\n' : ''));
  return { files, combinedSha256 };
}

// --- consumed-jti ----------------------------------------------------------
export function validateConsumedJtiText(text) {
  const errors = [];
  const seen = new Set();
  const lines = String(text).split(/\r?\n/);
  lines.forEach((line, idx) => {
    if (line === '' && idx === lines.length - 1) return;
    if (line === '') { errors.push({ line: idx + 1, code: 'JTI_EMPTY_LINE' }); return; }
    const parts = line.split('\t');
    if (parts.length !== 2) { errors.push({ line: idx + 1, code: 'JTI_FIELD_COUNT' }); return; }
    const [jti, exp] = parts;
    if (!jti || jti.trim() !== jti || /\s/.test(jti)) { errors.push({ line: idx + 1, code: 'JTI_BAD_VALUE' }); return; }
    if (!/^\d+$/.test(exp) || Number(exp) <= 0 || !Number.isSafeInteger(Number(exp))) { errors.push({ line: idx + 1, code: 'JTI_BAD_EXPIRY' }); return; }
    if (seen.has(jti)) { errors.push({ line: idx + 1, code: 'JTI_DUPLICATE' }); return; }
    seen.add(jti);
  });
  return { valid: errors.length === 0, errors, count: seen.size };
}
export function validateConsumedJtiFile(filePath) {
  if (!fs.existsSync(filePath)) return { valid: true, absent: true, errors: [], count: 0 };
  const text = fs.readFileSync(filePath, 'utf8');
  if (text.length === 0) return { valid: true, zeroByte: true, errors: [], count: 0 };
  return { valid: validateConsumedJtiText(text).valid, absent: false, zeroByte: false, text, ...validateConsumedJtiText(text) };
}

// --- Cooking journal -------------------------------------------------------
function strictUnescape(raw, lineNo) {
  let out = '';
  for (let i = 0; i < raw.length; i++) {
    const c = raw[i];
    if (c === '\\') {
      if (i + 1 >= raw.length) throw fail('COOKING_JOURNAL_INVALID', 'trailing escape at line ' + lineNo);
      const n = raw[++i];
      if (n === '\\') out += '\\';
      else if (n === 't') out += '\t';
      else if (n === 'n') out += '\n';
      else if (n === 'r') out += '\r';
      else throw fail('COOKING_JOURNAL_INVALID', 'bad escape at line ' + lineNo);
    } else out += c;
  }
  return out;
}
function strictInt(raw, lineNo, field) {
  if (!/^-?\d+$/.test(String(raw).trim())) throw fail('COOKING_JOURNAL_INVALID', 'non-integer ' + field + ' at line ' + lineNo);
  const v = Number(raw);
  if (!Number.isSafeInteger(v)) throw fail('COOKING_JOURNAL_INVALID', 'unsafe integer at line ' + lineNo);
  return v;
}
export function getCookingDbCounts(dbPath) {
  if (!dbPath || !fs.existsSync(dbPath)) throw fail('COOKING_DB_MISSING', 'cooking db missing');
  const db = openDb(dbPath, true);
  try {
    for (const t of ['pending_deliveries', 'pending_ai_charges', 'pending_refunds']) {
      if (!tableExists(db, t)) throw fail('COOKING_DB_SCHEMA_MISSING', 'missing table ' + t);
    }
    const pendingDeliveries = db.prepare('SELECT id,player_uuid,item_kind,item_id,amount,coins_paid,created_at,delivered_count FROM pending_deliveries').all();
    const aiCharges = db.prepare('SELECT charge_key,refund_key,player_uuid,coins,reason,created_at FROM pending_ai_charges').all();
    const refunds = db.prepare('SELECT idempotency_key,player_uuid,coins,reason,created_at FROM pending_refunds').all();
    let seqLastId = 0;
    if (tableExists(db, 'pending_delivery_seq')) {
      const r = safeGet(db, 'SELECT last_id FROM pending_delivery_seq WHERE k=1');
      if (r) seqLastId = toNumOrNull(r.last_id) || 0;
    }
    return { pendingDeliveries, aiCharges, refunds, seqLastId };
  } finally { db.close(); }
}
const COOKING_FIELD_COUNTS = { DELIVERY_PROG: 3, DELIVERY_DONE: 2, PENDING_DELIVERY: 8, HIGH_WATER: 2, AI_CHARGE: 7, AI_CHARGE_RESOLVED: 2, REFUND: 6, REFUND_RESOLVED: 2 };
export function validateCookingJournal(journalPath, dbPath, evidence) {
  let dbInfo = null;
  let dbError = null;
  try { dbInfo = getCookingDbCounts(dbPath); } catch (e) { dbError = e; }
  const dbCounts = dbInfo ? { pendingDeliveries: dbInfo.pendingDeliveries.length, aiCharges: dbInfo.aiCharges.length, refunds: dbInfo.refunds.length } : { pendingDeliveries: null, aiCharges: null, refunds: null };
  const exists = journalPath ? fs.existsSync(journalPath) : false;
  const size = exists ? fs.statSync(journalPath).size : 0;
  if (!exists || size === 0) {
    const evOk = !!evidence && ['GENUINE_FIRST_RUN', 'CLEANUP_HISTORY'].includes(evidence.kind)
      && evidence.journalAbsentOrZeroConfirmed === true
      && evidence.journalOnlyPendingLossExcluded === true
      && evidence.validConsumptionHistoryPreserved === true
      && dbInfo && dbCounts.pendingDeliveries === 0 && dbCounts.aiCharges === 0 && dbCounts.refunds === 0;
    const evidenceEcho = evidence ? {
      kind: evidence.kind || null,
      journalAbsentOrZeroConfirmed: evidence.journalAbsentOrZeroConfirmed === true,
      journalOnlyPendingLossExcluded: evidence.journalOnlyPendingLossExcluded === true,
      validConsumptionHistoryPreserved: evidence.validConsumptionHistoryPreserved === true,
    } : null;
    return {
      valid: evOk,
      code: evOk ? 'COOKING_JOURNAL_EMPTY_CONDITIONALLY_VALID' : 'COOKING_JOURNAL_EMPTY_UNVERIFIED',
      empty: true, absent: !exists, zeroByte: exists && size === 0,
      dbUnresolvedCounts: dbCounts,
      dbError: dbError ? (dbError.code || 'COOKING_DB_ERROR') : null,
      evidenceKind: evidence ? (evidence.kind || null) : null,
      evidence: evidenceEcho,
      errors: dbError ? [{ code: dbError.code || 'COOKING_DB_ERROR' }] : [],
    };
  }
  const text = fs.readFileSync(journalPath, 'utf8');
  const errors = [];
  const countsByType = {};
  const progress = new Map();
  const completed = new Set();
  const completedFallback = new Set();
  const fallback = new Map();
  const charges = new Map();
  const resolvedCharges = new Set();
  const refunds = new Map();
  const resolvedRefunds = new Set();
  let highWaterLine = null;
  let maxNumericJournal = 0;
  const noteNumeric = (id) => { if (/^\d+$/.test(String(id))) { const v = Number(id); if (Number.isSafeInteger(v) && v > maxNumericJournal) maxNumericJournal = v; } };
  const lines = text.split('\n');
  lines.forEach((rawSeg, idx) => {
    const lineNo = idx + 1;
    const line = rawSeg.endsWith('\r') ? rawSeg.slice(0, -1) : rawSeg;
    if (line === '') return;
    try {
      const parts = line.split('\t');
      const type = parts[0];
      if (!(type in COOKING_FIELD_COUNTS)) throw fail('COOKING_JOURNAL_INVALID', 'unknown type at line ' + lineNo);
      if (parts.length !== COOKING_FIELD_COUNTS[type]) throw fail('COOKING_JOURNAL_INVALID', 'field count at line ' + lineNo);
      countsByType[type] = (countsByType[type] || 0) + 1;
      if (type === 'DELIVERY_PROG') {
        const id = strictUnescape(parts[1], lineNo);
        const delivered = strictInt(parts[2], lineNo, 'delivered');
        if (delivered < 0) throw fail('COOKING_JOURNAL_INVALID', 'negative delivered at line ' + lineNo);
        progress.set(id, Math.max(progress.get(id) || 0, delivered));
        noteNumeric(id);
      } else if (type === 'DELIVERY_DONE') {
        const id = strictUnescape(parts[1], lineNo);
        completed.add(id);
        if (fallback.delete(id)) completedFallback.add(id);
        noteNumeric(id);
      } else if (type === 'PENDING_DELIVERY') {
        const row = {
          id: strictUnescape(parts[1], lineNo), playerUuid: strictUnescape(parts[2], lineNo),
          itemKind: strictUnescape(parts[3], lineNo), itemId: strictUnescape(parts[4], lineNo),
          amount: strictInt(parts[5], lineNo, 'amount'), coinsPaid: strictInt(parts[6], lineNo, 'coinsPaid'),
          createdAtMs: strictInt(parts[7], lineNo, 'createdAtMs'),
        };
        if (row.amount <= 0) throw fail('COOKING_JOURNAL_INVALID', 'non-positive amount at line ' + lineNo);
        if (fallback.has(row.id)) throw fail('COOKING_JOURNAL_INVALID', 'duplicate fallback id at line ' + lineNo);
        if (!completed.has(row.id)) fallback.set(row.id, row);
        noteNumeric(row.id);
      } else if (type === 'HIGH_WATER') {
        const hw = strictInt(parts[1], lineNo, 'highWater');
        if (hw < 0) throw fail('COOKING_JOURNAL_INVALID', 'negative high water at line ' + lineNo);
        highWaterLine = highWaterLine === null ? hw : Math.max(highWaterLine, hw);
      } else if (type === 'AI_CHARGE') {
        const row = { chargeKey: strictUnescape(parts[1], lineNo), refundKey: strictUnescape(parts[2], lineNo), playerUuid: strictUnescape(parts[3], lineNo), coins: strictInt(parts[4], lineNo, 'coins'), reason: strictUnescape(parts[5], lineNo), createdAtMs: strictInt(parts[6], lineNo, 'createdAtMs') };
        if (row.coins < 0) throw fail('COOKING_JOURNAL_INVALID', 'negative coins at line ' + lineNo);
        if (!resolvedCharges.has(row.chargeKey)) charges.set(row.chargeKey, row);
      } else if (type === 'AI_CHARGE_RESOLVED') {
        const k = strictUnescape(parts[1], lineNo);
        resolvedCharges.add(k); charges.delete(k);
      } else if (type === 'REFUND') {
        const row = { idempotencyKey: strictUnescape(parts[1], lineNo), playerUuid: strictUnescape(parts[2], lineNo), coins: strictInt(parts[3], lineNo, 'coins'), reason: strictUnescape(parts[4], lineNo), createdAtMs: strictInt(parts[5], lineNo, 'createdAtMs') };
        if (row.coins < 0) throw fail('COOKING_JOURNAL_INVALID', 'negative coins at line ' + lineNo);
        if (!resolvedRefunds.has(row.idempotencyKey)) refunds.set(row.idempotencyKey, row);
      } else if (type === 'REFUND_RESOLVED') {
        const k = strictUnescape(parts[1], lineNo);
        resolvedRefunds.add(k); refunds.delete(k);
      }
    } catch (e) {
      errors.push({ line: lineNo, code: e.code || 'COOKING_JOURNAL_INVALID', message: String(e.message || e).slice(0, 160) });
    }
  });
  if (dbError) errors.push({ code: dbError.code || 'COOKING_DB_ERROR' });
  const dbPendingById = new Map();
  let dbMaxNumeric = 0;
  if (dbInfo) for (const r of dbInfo.pendingDeliveries) {
    dbPendingById.set(String(r.id), r);
    if (/^\d+$/.test(String(r.id))) dbMaxNumeric = Math.max(dbMaxNumeric, Number(r.id));
  }
  const dbChargeByKey = new Map(dbInfo ? dbInfo.aiCharges.map((r) => [String(r.charge_key), r]) : []);
  const dbRefundByKey = new Map(dbInfo ? dbInfo.refunds.map((r) => [String(r.idempotency_key), r]) : []);
  // DELIVERY_PROG: live DB row or journal-only fallback, incomplete, within amount
  for (const [id, delivered] of progress.entries()) {
    if (completed.has(id)) { errors.push({ code: 'DELIVERY_PROG_COMPLETED', id }); continue; }
    const fb = fallback.get(id);
    const dbRow = dbPendingById.get(id);
    if (!fb && !dbRow) { errors.push({ code: 'DELIVERY_PROG_ORPHAN', id }); continue; }
    const amount = fb ? fb.amount : Number(dbRow.amount);
    const dbDelivered = dbRow ? Number(dbRow.delivered_count || 0) : 0;
    if (delivered > amount) errors.push({ code: 'DELIVERY_PROG_EXCEEDS_AMOUNT', id });
    if (dbRow && dbDelivered > Number(dbRow.amount)) errors.push({ code: 'DB_DELIVERED_EXCEEDS_AMOUNT', id });
  }
  // fallback vs DB consistency
  for (const [id, fb] of fallback.entries()) {
    const dbRow = dbPendingById.get(id);
    if (dbRow) {
      if (String(dbRow.player_uuid) !== fb.playerUuid || Number(dbRow.amount) !== fb.amount || String(dbRow.item_kind) !== fb.itemKind || String(dbRow.item_id) !== fb.itemId) {
        errors.push({ code: 'FALLBACK_DB_MISMATCH', id });
      }
    }
  }
  // HIGH_WATER invariant
  const seqLastId = dbInfo ? dbInfo.seqLastId : 0;
  if (highWaterLine !== null) {
    if (highWaterLine < maxNumericJournal) errors.push({ code: 'HIGH_WATER_REGRESSION_JOURNAL', highWater: highWaterLine, maxNumericJournal });
    if (highWaterLine < seqLastId) errors.push({ code: 'HIGH_WATER_REGRESSION_SEQ', highWater: highWaterLine, seqLastId });
    if (highWaterLine < dbMaxNumeric) errors.push({ code: 'HIGH_WATER_REGRESSION_DB', highWater: highWaterLine, dbMaxNumeric });
  }
  // charges / refunds consistency (journal-only obligations remain valid pending state)
  for (const [k, row] of charges.entries()) {
    const dbRow = dbChargeByKey.get(k);
    if (dbRow && (String(dbRow.player_uuid) !== row.playerUuid || Number(dbRow.coins) !== row.coins)) errors.push({ code: 'AI_CHARGE_DB_MISMATCH', id: k });
  }
  for (const [k, row] of refunds.entries()) {
    const dbRow = dbRefundByKey.get(k);
    if (dbRow && (String(dbRow.player_uuid) !== row.playerUuid || Number(dbRow.coins) !== row.coins)) errors.push({ code: 'REFUND_DB_MISMATCH', id: k });
  }
  const replay = {
    completedDeliveriesWithDbRow: [...completed].filter((id) => dbPendingById.has(id)).length,
    completedFallbackDeliveries: completedFallback.size,
    resolvedChargesWithDbRow: [...resolvedCharges].filter((k) => dbChargeByKey.has(k)).length,
    resolvedRefundsWithDbRow: [...resolvedRefunds].filter((k) => dbRefundByKey.has(k)).length,
  };
  return {
    valid: errors.length === 0,
    code: errors.length === 0 ? 'COOKING_JOURNAL_VALID' : 'COOKING_JOURNAL_INVALID',
    empty: false,
    countsByType,
    dbUnresolvedCounts: dbCounts,
    unresolved: {
      deliveryProgress: progress.size,
      journalOnlyPendingDeliveries: [...fallback.keys()].sort(),
      aiCharges: [...charges.keys()].sort(),
      refunds: [...refunds.keys()].sort(),
    },
    replayGuards: replay,
    highWater: { line: highWaterLine, maxNumericJournal, seqLastId, dbMaxNumeric, effective: Math.max(highWaterLine || 0, maxNumericJournal, seqLastId, dbMaxNumeric) },
    errors,
  };
}

// --- CLI -------------------------------------------------------------------
function readJsonFile(p) { return JSON.parse(fs.readFileSync(p, 'utf8')); }
function runCli() {
  const [cmd, a, b, c, d] = process.argv.slice(2);
  let out;
  if (cmd === 'vacuum') out = vacuumInto(a, b);
  else if (cmd === 'integrity') out = integrityCheck(a);
  else if (cmd === 'inspect') out = inspectDb(a, b && b !== '-' ? b : null);
  else if (cmd === 'snapshot') out = snapshotDb(a, b, c && c !== '-' ? c : null);
  else if (cmd === 'checkpoint') out = checkpointWal(a, b && b !== '-' ? b : 'PASSIVE');
  else if (cmd === 'epoch') out = getDbEpochs(a);
  else if (cmd === 'cooking') {
    const evidence = c && c !== '-' ? readJsonFile(c) : null;
    out = validateCookingJournal(a, b, evidence);
  } else if (cmd === 'consumed') {
    const r = validateConsumedJtiFile(a);
    out = { valid: r.valid, absent: !!r.absent, zeroByte: !!r.zeroByte, count: r.count || 0, errors: r.errors || [] };
  } else if (cmd === 'effective-config') {
    out = effectiveConfigHash(a, readJsonFile(b));
  } else if (cmd === 'canonical-json') {
    out = { canonical: canonicalJson(fs.readFileSync(a, 'utf8')) };
  } else {
    throw fail('SQLITE_OPS_USAGE', 'unknown command: ' + String(cmd));
  }
  process.stdout.write(JSON.stringify(out) + '\n');
}
const isMain = process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;
if (isMain) {
  try { runCli(); } catch (e) {
    process.stderr.write(JSON.stringify({ code: e.code || 'SQLITE_OPS_ERROR', message: String(e.message || e).slice(0, 300) }) + '\n');
    process.exit(1);
  }
}
