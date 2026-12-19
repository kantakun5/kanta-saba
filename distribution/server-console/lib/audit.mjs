// B-282 Phase 1: 監査ログ（JSONL 追記＋ローテーション）
// 保存先: <dataDir>/audit-YYYYMMDD.jsonl、5MiB 超で .1/.2/.3 世代へローテーション（最大3世代）。
import { existsSync, mkdirSync, appendFileSync, readFileSync, readdirSync, renameSync, rmSync, statSync } from 'node:fs';
import { join } from 'node:path';

export const AUDIT_DEFAULT_MAX_BYTES = 5 * 1024 * 1024;
export const AUDIT_DEFAULT_MAX_GENERATIONS = 3;

function pad2(n) {
  return String(n).padStart(2, '0');
}

export function auditDateStamp(dateLike) {
  const d = dateLike instanceof Date ? dateLike : new Date(dateLike);
  const base = Number.isNaN(d.getTime()) ? new Date() : d;
  return `${base.getFullYear()}${pad2(base.getMonth() + 1)}${pad2(base.getDate())}`;
}

export function auditFileName(stamp) {
  return `audit-${stamp}.jsonl`;
}

// audit-YYYYMMDD.jsonl -> audit-YYYYMMDD.<gen>.jsonl （gen>=1）
export function auditGenerationPath(filePath, generation) {
  if (generation <= 0) return filePath;
  if (filePath.endsWith('.jsonl')) {
    return `${filePath.slice(0, -'.jsonl'.length)}.${generation}.jsonl`;
  }
  return `${filePath}.${generation}`;
}

function clampInt(value, fallback, min, max) {
  const n = Number(value);
  if (!Number.isFinite(n)) return fallback;
  return Math.min(max, Math.max(min, Math.trunc(n)));
}

/**
 * サイズ上限を超えたら世代をずらす。超過分は最古世代を削除する。
 * 例: audit-20261219.jsonl -> .1 -> .2 -> .3（maxGenerations=3）
 */
export function rotateIfNeeded(filePath, { maxBytes = AUDIT_DEFAULT_MAX_BYTES, maxGenerations = AUDIT_DEFAULT_MAX_GENERATIONS } = {}) {
  const limit = clampInt(maxBytes, AUDIT_DEFAULT_MAX_BYTES, 1, Number.MAX_SAFE_INTEGER);
  const gens = clampInt(maxGenerations, AUDIT_DEFAULT_MAX_GENERATIONS, 0, 100);
  let size;
  try {
    size = statSync(filePath).size;
  } catch {
    return;
  }
  if (size <= limit) return;
  if (gens <= 0) {
    try { rmSync(filePath, { force: true }); } catch { /* ignore */ }
    return;
  }
  // 最古世代を削除し、.2->.3, .1->.2, 現在->.1 の順にずらす
  try { rmSync(auditGenerationPath(filePath, gens), { force: true }); } catch { /* ignore */ }
  for (let g = gens - 1; g >= 1; g -= 1) {
    const src = auditGenerationPath(filePath, g);
    const dst = auditGenerationPath(filePath, g + 1);
    if (existsSync(src)) {
      try { renameSync(src, dst); } catch { /* ignore */ }
    }
  }
  try { renameSync(filePath, auditGenerationPath(filePath, 1)); } catch { /* ignore */ }
}

/**
 * 1行 JSON を追記する。entry は呼び出し側で maskDeep 済みを渡す想定。
 * 日付は entry.at があればそれを使い、無ければ現在。
 */
export function appendAudit(dataDir, entry) {
  if (!dataDir) return;
  mkdirSync(dataDir, { recursive: true });
  const stamp = entry && entry.at ? auditDateStamp(entry.at) : auditDateStamp(new Date());
  const filePath = join(dataDir, auditFileName(stamp));
  rotateIfNeeded(filePath);
  appendFileSync(filePath, `${JSON.stringify(entry)}\n`, 'utf8');
}

function parseAuditFile(filePath, out) {
  let text;
  try {
    text = readFileSync(filePath, 'utf8');
  } catch {
    return;
  }
  const lines = text.split(/\r?\n/);
  for (let i = lines.length - 1; i >= 0; i -= 1) {
    const line = lines[i].trim();
    if (!line) continue;
    try {
      out.push(JSON.parse(line));
    } catch {
      // 破損行は読み飛ばす
    }
  }
}

function generationOf(name) {
  const m = /^audit-(\d{8})(?:\.(\d+))?\.jsonl$/.exec(name);
  if (!m) return null;
  return { stamp: m[1], generation: m[2] ? Number(m[2]) : 0 };
}

/**
 * 新しい順に entry[] を返す。limit は 1..2000 にクランプ。
 * ファイルは日付降順・世代昇順（現在ファイル→.1→.2→.3）、行は新しい順。
 */
export function readAudit(dataDir, { limit = 100 } = {}) {
  const lim = clampInt(limit, 100, 1, 2000);
  if (!dataDir || !existsSync(dataDir)) return [];
  let names;
  try {
    names = readdirSync(dataDir);
  } catch {
    return [];
  }
  const files = names
    .map((name) => ({ name, info: generationOf(name) }))
    .filter((x) => x.info)
    .sort((a, b) => {
      if (a.info.stamp !== b.info.stamp) return a.info.stamp < b.info.stamp ? 1 : -1;
      return a.info.generation - b.info.generation;
    });
  const out = [];
  for (const f of files) {
    parseAuditFile(join(dataDir, f.name), out);
    if (out.length >= lim) break;
  }
  return out.slice(0, lim);
}
