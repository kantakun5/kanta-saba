#!/usr/bin/env node
// B-301: Git追跡ファイルの総行数・言語別内訳を集計する（Node.js 標準モジュールのみ）。
// 使い方:
//   node distribution/scripts/measure-loc.mjs            … 人間向けサマリー
//   node distribution/scripts/measure-loc.mjs --markdown … README貼り付け用Markdown
//   node distribution/scripts/measure-loc.mjs --json     … JSON出力
import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..", "..");

const BINARY_EXT = new Set([
  ".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".ico", ".tga",
  ".glb", ".gltf", ".bin", ".dat", ".nbt", ".zip", ".jar", ".gz", ".tgz", ".7z", ".rar",
  ".ogg", ".wav", ".mp3", ".flac", ".mp4", ".webm", ".mov",
  ".ttf", ".otf", ".woff", ".woff2", ".eot",
  ".db", ".sqlite", ".sqlite3", ".class", ".exe", ".dll", ".so", ".dylib",
  ".pdf", ".psd", ".blend", ".fbx", ".obj", ".mtl", ".wasm",
]);

const LANG_BY_EXT = new Map(Object.entries({
  ".java": "Java",
  ".kt": "Kotlin", ".kts": "Kotlin",
  ".js": "JavaScript", ".mjs": "JavaScript", ".cjs": "JavaScript", ".jsx": "JavaScript",
  ".ts": "TypeScript", ".tsx": "TypeScript",
  ".py": "Python",
  ".ps1": "PowerShell", ".psm1": "PowerShell", ".psd1": "PowerShell",
  ".sh": "Shell", ".bash": "Shell",
  ".bat": "Batch", ".cmd": "Batch",
  ".html": "HTML", ".htm": "HTML",
  ".css": "CSS", ".scss": "SCSS", ".sass": "SCSS",
  ".json": "JSON", ".jsonc": "JSON",
  ".yml": "YAML", ".yaml": "YAML",
  ".md": "Markdown", ".markdown": "Markdown",
  ".txt": "Text",
  ".xml": "XML", ".svg": "XML",
  ".properties": "Properties",
  ".toml": "TOML",
  ".gradle": "Gradle",
  ".groovy": "Groovy",
  ".sql": "SQL",
  ".fsh": "GLSL", ".vsh": "GLSL", ".glsl": "GLSL",
  ".lua": "Lua",
  ".conf": "Config", ".cfg": "Config", ".ini": "Config",
  ".csv": "CSV", ".tsv": "CSV",
  ".bbmodel": ".bbmodel",
  ".log": ".log",
}));

const LANG_BY_NAME = new Map(Object.entries({
  ".gitignore": "Config", ".gitattributes": "Config", ".editorconfig": "Config", ".dockerignore": "Config",
  ".env": "Config",
  "gradlew": "Shell", "gradlew.bat": "Batch",
  "license": "Text", "readme": "Text", "notice": "Text",
}));

const CODE_LANGS = new Set([
  "Java", "Kotlin", "JavaScript", "TypeScript", "Python", "PowerShell", "Shell", "Batch",
  "SQL", "GLSL", "Lua", "Gradle", "Groovy",
]);

function classify(relPath) {
  const base = path.basename(relPath).toLowerCase();
  const ext = path.extname(base);
  if (BINARY_EXT.has(ext)) return null;
  if (LANG_BY_EXT.has(ext)) return LANG_BY_EXT.get(ext);
  if (LANG_BY_NAME.has(base)) return LANG_BY_NAME.get(base);
  if (ext === "") return "Other (no ext)";
  return `Other (${ext})`;
}

const utf16leDecoder = new TextDecoder("utf-16le");
const utf16beDecoder = new TextDecoder("utf-16be");

function countStringLines(str) {
  let lines = 0;
  let nonEmpty = 0;
  let start = 0;
  const isNonWs = (from, to) => {
    for (let i = from; i < to; i++) {
      const c = str.charCodeAt(i);
      if (c !== 9 && c !== 10 && c !== 11 && c !== 12 && c !== 13 && c !== 32) return true;
    }
    return false;
  };
  for (let i = 0; i < str.length; i++) {
    if (str.charCodeAt(i) === 10) {
      lines++;
      if (isNonWs(start, i)) nonEmpty++;
      start = i + 1;
    }
  }
  if (start < str.length) {
    lines++;
    if (isNonWs(start, str.length)) nonEmpty++;
  }
  return { lines, nonEmpty };
}

function countLines(buf) {
  let lines = 0;
  let nonEmpty = 0;
  let start = 0;
  const isNonWs = (from, to) => {
    for (let i = from; i < to; i++) {
      const b = buf[i];
      if (b !== 9 && b !== 10 && b !== 11 && b !== 12 && b !== 13 && b !== 32) return true;
    }
    return false;
  };
  for (let i = 0; i < buf.length; i++) {
    if (buf[i] === 0x0a) {
      lines++;
      if (isNonWs(start, i)) nonEmpty++;
      start = i + 1;
    }
  }
  if (start < buf.length) {
    lines++;
    if (isNonWs(start, buf.length)) nonEmpty++;
  }
  return { lines, nonEmpty };
}

function analyzeBuffer(buf) {
  // UTF-16 BOM 付きテキスト（Windows PowerShell のログ等）は NUL を含むため先に判定する。
  if (buf.length >= 2 && buf[0] === 0xff && buf[1] === 0xfe) {
    return countStringLines(utf16leDecoder.decode(buf));
  }
  if (buf.length >= 2 && buf[0] === 0xfe && buf[1] === 0xff) {
    return countStringLines(utf16beDecoder.decode(buf));
  }
  // 既知のバイナリ拡張子は classify で除外済み。ここでは先頭 8KB の NUL バイトで
  // 拡張子を持たないバイナリ等を除外する（UTF-8/CP932 混在ログも行数対象にする）。
  if (buf.subarray(0, 8192).includes(0)) return null;
  return countLines(buf);
}

function listTrackedFiles() {
  const raw = execFileSync("git", ["ls-files", "-z"], {
    cwd: repoRoot,
    maxBuffer: 512 * 1024 * 1024,
  });
  return raw.toString("utf8").split("\0").filter(Boolean);
}

function collect() {
  const tracked = listTrackedFiles();
  const stats = new Map();
  let binaryOrSkipped = 0;
  let missing = 0;
  let textFiles = 0;

  for (const rel of tracked) {
    const lang = classify(rel);
    if (!lang) {
      binaryOrSkipped++;
      continue;
    }
    let buf;
    try {
      buf = readFileSync(path.join(repoRoot, rel));
    } catch (err) {
      if (err && (err.code === "ENOENT" || err.code === "EISDIR")) {
        missing++;
        continue;
      }
      throw err;
    }
    const analyzed = analyzeBuffer(buf);
    if (!analyzed) {
      binaryOrSkipped++;
      continue;
    }
    const { lines, nonEmpty } = analyzed;
    const entry = stats.get(lang) ?? { files: 0, lines: 0, nonEmpty: 0, bytes: 0 };
    entry.files++;
    entry.lines += lines;
    entry.nonEmpty += nonEmpty;
    entry.bytes += buf.length;
    stats.set(lang, entry);
    textFiles++;
  }

  const rows = [...stats.entries()]
    .map(([language, v]) => ({ language, ...v }))
    .sort((a, b) => b.lines - a.lines || a.language.localeCompare(b.language));

  const totals = {
    trackedFiles: tracked.length,
    textFiles,
    binaryOrSkipped,
    missing,
    lines: rows.reduce((s, r) => s + r.lines, 0),
    nonEmpty: rows.reduce((s, r) => s + r.nonEmpty, 0),
    bytes: rows.reduce((s, r) => s + r.bytes, 0),
    codeLines: rows.filter((r) => CODE_LANGS.has(r.language)).reduce((s, r) => s + r.lines, 0),
  };
  return { rows, totals };
}

function fmt(n) {
  return n.toLocaleString("en-US");
}

function shortCommit() {
  try {
    return execFileSync("git", ["rev-parse", "--short", "HEAD"], { cwd: repoRoot, encoding: "utf8" }).trim();
  } catch {
    return "unknown";
  }
}

function currentRefLabel() {
  try {
    const branch = execFileSync("git", ["rev-parse", "--abbrev-ref", "HEAD"], { cwd: repoRoot, encoding: "utf8" }).trim();
    const dirty = execFileSync("git", ["status", "--porcelain", "--untracked-files=no"], { cwd: repoRoot, encoding: "utf8" }).trim().length > 0;
    const name = branch === "HEAD" ? "detached" : branch;
    return dirty ? `${name}（作業ツリー変更あり）` : name;
  } catch {
    return "unknown";
  }
}

function todayJst() {
  return new Intl.DateTimeFormat("sv-SE", { timeZone: "Asia/Tokyo" }).format(new Date());
}

const TOP_N = 15;

function groupedRows(rows) {
  const top = rows.slice(0, TOP_N);
  const rest = rows.slice(TOP_N);
  if (rest.length === 0) return top;
  const other = rest.reduce(
    (acc, r) => ({
      files: acc.files + r.files,
      lines: acc.lines + r.lines,
      nonEmpty: acc.nonEmpty + r.nonEmpty,
      bytes: acc.bytes + r.bytes,
    }),
    { files: 0, lines: 0, nonEmpty: 0, bytes: 0 },
  );
  return [...top, { language: "その他", ...other }];
}

function renderMarkdown(rows, totals) {
  const totalLinesForShare = totals.lines || 1;
  const display = groupedRows(rows);
  const lines = [];
  lines.push("## 実装規模（LOC）");
  lines.push("");
  lines.push(`最終集計: ${todayJst()}（\`${currentRefLabel()}\` / \`${shortCommit()}\` 時点、空行込みの物理行数）`);
  lines.push("");
  lines.push(`- **テキスト合計: ${fmt(totals.lines)} 行**（${fmt(totals.textFiles)} ファイル）`);
  lines.push(`- **実装コード: ${fmt(totals.codeLines)} 行**（Java / JavaScript / PowerShell / Python / Kotlin(.kts) / SQL / Shell / Batch / ビルド設定 等）`);
  lines.push("- 集計方法: Git 追跡テキストファイルを物理行数で集計（画像・音声・3D バイナリ・JAR/ZIP・DB 等は除外、空行込み、UTF-16 BOM 付きテキストは含む）。基準コミット時点のスナップショットで、その後のコミットや作業ツリー差分により再集計値は変動します。再集計は `node distribution/scripts/measure-loc.mjs`（`--markdown` でこの形式を出力）。");
  lines.push("");
  lines.push("| 言語 | ファイル数 | 行数 | 割合 |");
  lines.push("|---|---:|---:|---:|");
  for (const r of display) {
    const pct = ((r.lines / totalLinesForShare) * 100).toFixed(2);
    lines.push(`| ${r.language} | ${fmt(r.files)} | ${fmt(r.lines)} | ${pct}% |`);
  }
  lines.push("");
  lines.push("※ JSON はモーション・リソースパック・モデル定義・監査データを多く含み、`.bbmodel` は JSON 形式の 3D モデル（Blockbench）です。");
  return lines.join("\n");
}

function renderText(rows, totals) {
  const totalLinesForShare = totals.lines || 1;
  const width = Math.max(22, ...rows.map((r) => r.language.length));
  const out = [];
  out.push(`tracked=${totals.trackedFiles} text_files=${totals.textFiles} binary_or_skipped=${totals.binaryOrSkipped} missing=${totals.missing}`);
  out.push(`TOTAL lines=${totals.lines} nonempty=${totals.nonEmpty} code_lines=${totals.codeLines} bytes=${totals.bytes}`);
  out.push("");
  out.push(`${"Language".padEnd(width)} ${"Files".padStart(7)} ${"Lines".padStart(10)} ${"NonEmpty".padStart(10)} ${"Share%".padStart(7)} ${"Bytes".padStart(12)}`);
  for (const r of rows) {
    const pct = (r.lines / totalLinesForShare) * 100;
    out.push(`${r.language.padEnd(width)} ${String(r.files).padStart(7)} ${String(r.lines).padStart(10)} ${String(r.nonEmpty).padStart(10)} ${pct.toFixed(2).padStart(6)}% ${String(r.bytes).padStart(12)}`);
  }
  return out.join("\n");
}

const { rows, totals } = collect();

if (process.argv.includes("--json")) {
  console.log(JSON.stringify({ totals, rows }, null, 2));
} else if (process.argv.includes("--markdown")) {
  console.log(renderMarkdown(rows, totals));
} else {
  console.log(renderText(rows, totals));
}
