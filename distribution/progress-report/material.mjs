import { execFile } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { promisify } from "node:util";

const execFileAsync = promisify(execFile);

export const DEV_SHOT_LIMIT = 10;
export const FRIENDS_SHOT_LIMIT = 4;

export function parsePlan(markdown, id) {
  const text = String(markdown ?? "").replace(/^\uFEFF/, "");
  const lines = text.split(/\r?\n/);
  const heading = lines[0] ?? "";
  const title = heading.replace(/^#\s*/, "").replace(/^[A-Z][\w-]*\s*—\s*/, "").trim();
  let status = "";
  for (const line of lines) {
    const match = /^状態[:：]\s*(.*)$/.exec(line);
    if (match) {
      status = match[1].trim();
      break;
    }
  }
  return {
    id,
    title,
    status,
    goal: extractSection(lines, (line) => /^## ゴール(?:\s|$|（)/.test(line)),
    result: extractSection(lines, (line) => line.startsWith("## 結果")),
  };
}

function extractSection(lines, pred) {
  const start = lines.findIndex(pred);
  if (start < 0) return "";
  let end = lines.length;
  for (let i = start + 1; i < lines.length; i++) {
    if (lines[i].startsWith("## ")) {
      end = i;
      break;
    }
  }
  return lines.slice(start + 1, end).join("\n").trim();
}

export function findBatchFile(root, id) {
  if (!/^B-\d{3}$/.test(id)) throw new Error("Batch が不正です");
  const dir = path.join(root, "docs", "batches");
  let names = [];
  try {
    names = fs.readdirSync(dir).filter((name) => (name.startsWith(`${id}-`) && name.endsWith(".md")) || name === `${id}.md`);
  } catch {
    names = [];
  }
  if (names.length === 0) throw new Error(`計画書が見つかりません: docs/batches/${id}-*.md`);
  if (names.length > 1) throw new Error(`計画書が複数あります: ${names.sort().join(", ")}`);
  return path.join(dir, names[0]);
}

export function evidenceName(filename) {
  const match = /^(\d{8}-\d{6})-(.+)\.json$/.exec(filename);
  if (!match) return null;
  return { stamp: match[1], scenario: match[2] };
}

export function newestPassing(candidates) {
  const passing = candidates.filter((item) => item.pass === true);
  passing.sort((a, b) => {
    if (a.stamp !== b.stamp) return a.stamp < b.stamp ? 1 : -1;
    return a.file < b.file ? 1 : a.file > b.file ? -1 : 0;
  });
  return passing[0] || null;
}

export function gitArgs(batch, since) {
  if (!/^B-\d{3}$/.test(batch)) throw new Error("Batch が不正です");
  const args = ["log", `--grep=${batch}`, "--format=%h%x09%s", "-n", "20"];
  if (since) {
    const rev = String(since).trim();
    if (!/^[A-Za-z0-9_./~^@{}-]+$/.test(rev) || rev.startsWith("-")) {
      throw new Error("Since が不正です");
    }
    args.push(`${rev}..HEAD`);
  }
  return args;
}

export function parseGitLog(stdout) {
  return String(stdout ?? "")
    .split(/\r?\n/)
    .filter((line) => line.length > 0)
    .map((line) => {
      const tab = line.indexOf("\t");
      if (tab < 0) return { sha: line.trim(), subject: "" };
      return { sha: line.slice(0, tab).trim(), subject: line.slice(tab + 1).trim() };
    })
    .filter((commit) => commit.sha);
}

function gitChildEnv() {
  const env = { ...process.env };
  delete env.KIMI_API_KEY;
  delete env.FUGU_WEBHOOK_FRIENDS;
  delete env.FUGU_WEBHOOK_DEV;
  return env;
}

async function defaultGit(args, root) {
  const { stdout } = await execFileAsync("git", ["-c", "core.quotepath=false", ...args], {
    cwd: root,
    encoding: "utf8",
    windowsHide: true,
    timeout: 30_000,
    maxBuffer: 1_000_000,
    env: gitChildEnv(),
  });
  return stdout;
}

export async function loadCommits(root, batch, since, runner) {
  const args = gitArgs(batch, since);
  try {
    const stdout = runner ? await runner(args, root) : await defaultGit(args, root);
    return parseGitLog(stdout);
  } catch (error) {
    if (error?.message === "Batch が不正です" || error?.message === "Since が不正です") throw error;
    throw new Error("git log に失敗しました");
  }
}

function normalizeSteps(steps) {
  if (!Array.isArray(steps)) return [];
  return steps.map((step) => ({
    name: step?.name == null ? "" : String(step.name),
    pass: step?.pass === true,
    detail: step?.detail == null ? "" : String(step.detail),
  }));
}

function scenarioFromFile(file) {
  return evidenceName(path.basename(file))?.scenario || "";
}

function normalizeRun(json, file, fallbackScenario) {
  const shotNames = Array.isArray(json?.shots) ? json.shots.map((name) => String(name)) : [];
  return {
    scenario: json?.scenario ? String(json.scenario) : fallbackScenario || scenarioFromFile(file),
    pass: json?.pass === true,
    steps: normalizeSteps(json?.steps),
    shotNames,
    shotErrorCount: Array.isArray(json?.shotErrors) ? json.shotErrors.length : 0,
    file,
  };
}

export function resolveUserPath(root, given, cwd = process.cwd()) {
  if (path.isAbsolute(given)) return path.resolve(given);
  const fromCwd = path.resolve(cwd, given);
  if (fs.existsSync(fromCwd)) return fromCwd;
  return path.resolve(root, given);
}

function scenarioRequests(scenarios, runPaths, requests) {
  if (requests && requests.length) return requests;
  return [
    ...scenarios.map((value) => ({ type: "scenario", value })),
    ...runPaths.map((value) => ({ type: "run", value })),
  ];
}

export function selectRuns(root, { scenarios = [], runPaths = [], requests, cwd } = {}) {
  const evidenceDir = path.join(root, "distribution", "spikes", "evidence", "live-test");
  const warnings = [];
  const runs = [];
  const dirExists = fs.existsSync(evidenceDir);
  for (const request of scenarioRequests(scenarios, runPaths, requests)) {
    if (request.type === "scenario") {
      const scenario = request.value;
      if (!/^[A-Za-z0-9._-]+$/.test(scenario)) throw new Error("Scenario が不正です");
      if (!dirExists) {
        warnings.push(`no passing live-test for ${scenario}`);
        continue;
      }
      const candidates = [];
      for (const name of fs.readdirSync(evidenceDir)) {
        const parsed = evidenceName(name);
        if (!parsed || parsed.scenario !== scenario) continue;
        const file = path.join(evidenceDir, name);
        let stat;
        try {
          stat = fs.statSync(file);
        } catch {
          continue;
        }
        if (!stat.isFile()) continue;
        let json;
        try {
          json = JSON.parse(fs.readFileSync(file, "utf8"));
        } catch {
          warnings.push(`unreadable evidence: ${name}`);
          continue;
        }
        candidates.push({
          stamp: parsed.stamp,
          file,
          pass: json?.pass === true,
          json,
        });
      }
      const best = newestPassing(candidates);
      if (!best) {
        warnings.push(`no passing live-test for ${scenario}`);
        continue;
      }
      runs.push(normalizeRun(best.json, best.file, scenario));
      continue;
    }
    const given = request.value;
    const file = resolveUserPath(root, given, cwd);
    if (!fs.existsSync(file)) throw new Error(`Run が見つかりません: ${given}`);
    let json;
    try {
      json = JSON.parse(fs.readFileSync(file, "utf8"));
    } catch {
      throw new Error(`Run を読めません: ${given}`);
    }
    runs.push(normalizeRun(json, file, ""));
  }
  return { runs, warnings };
}

export function shotDirectory(jsonFile) {
  const base = path.basename(jsonFile, ".json");
  return path.join(path.dirname(jsonFile), `${base}-shots`);
}

export function shotNumber(name) {
  const match = /^(\d+)/.exec(name);
  return match ? Number(match[1]) : Number.MAX_SAFE_INTEGER;
}

export function compareShotNames(a, b) {
  const diff = shotNumber(a) - shotNumber(b);
  if (diff !== 0) return diff;
  return a < b ? -1 : a > b ? 1 : 0;
}

function uniqueSorted(names) {
  const sorted = [...names].sort(compareShotNames);
  const seen = new Set();
  const out = [];
  for (const name of sorted) {
    if (seen.has(name)) continue;
    seen.add(name);
    out.push(name);
  }
  return out;
}

function safeShotName(name) {
  const text = String(name);
  if (!text || text.includes("/") || text.includes("\\") || text.includes("..")) return null;
  return text;
}

function isInside(parent, child) {
  const rel = path.relative(path.resolve(parent), path.resolve(child));
  return rel === "" || (!rel.startsWith("..") && !path.isAbsolute(rel));
}

export function collectShotFiles(runs) {
  const warnings = [];
  const annotated = [];
  for (const run of runs) {
    const dir = shotDirectory(run.file);
    const shots = [];
    for (const name of uniqueSorted(run.shotNames || [])) {
      const safe = safeShotName(name);
      if (!safe) {
        warnings.push(`shot path rejected: ${run.scenario}/${name}`);
        continue;
      }
      const file = path.join(dir, safe);
      if (!isInside(dir, file)) {
        warnings.push(`shot path rejected: ${run.scenario}/${safe}`);
        continue;
      }
      let exists = false;
      try {
        exists = fs.existsSync(file) && fs.statSync(file).isFile();
      } catch {
        exists = false;
      }
      shots.push({ name: safe, file, exists });
    }
    if (run.shotErrorCount > 0) warnings.push(`shot errors: ${run.scenario} (${run.shotErrorCount})`);
    annotated.push({ ...run, shots });
  }
  return { runs: annotated, warnings };
}

export function parseFriendsShots(spec) {
  if (spec == null) return null;
  const raw = String(spec).trim();
  if (!raw) return null;
  const parts = raw.split(",").map((part) => part.trim()).filter((part) => part.length > 0);
  if (parts.length === 0) throw new Error("FriendsShots が不正です");
  const numbers = [];
  for (const part of parts) {
    if (!/^[1-9]\d*$/.test(part)) throw new Error("FriendsShots が不正です");
    numbers.push(Number(part));
  }
  return numbers;
}

export function chooseShots(runs, friendsIndexes) {
  const warnings = [];
  const existing = [];
  for (const run of runs) {
    const shots = [...(run.shots || [])].sort((a, b) => compareShotNames(a.name, b.name));
    for (const shot of shots) {
      if (!shot.exists) {
        warnings.push(`shot missing: ${run.scenario}/${shot.name}`);
        continue;
      }
      existing.push({ scenario: run.scenario, name: shot.name, file: shot.file });
    }
  }
  const dev = existing.slice(0, DEV_SHOT_LIMIT);
  if (existing.length > DEV_SHOT_LIMIT) {
    warnings.push(`dev shots capped at 10 (${existing.length} available)`);
  }
  let friends;
  if (friendsIndexes == null) {
    friends = existing.slice(0, FRIENDS_SHOT_LIMIT);
    if (existing.length > FRIENDS_SHOT_LIMIT) {
      warnings.push(`friends shots capped at 4 (${existing.length} available)`);
    }
  } else {
    friends = [];
    const seen = new Set();
    let capped = false;
    for (const index of friendsIndexes) {
      if (seen.has(index)) continue;
      seen.add(index);
      if (friends.length >= FRIENDS_SHOT_LIMIT) {
        capped = true;
        break;
      }
      const shot = existing[index - 1];
      if (!shot) {
        warnings.push(`friends shot index out of range: ${index}`);
        continue;
      }
      friends.push(shot);
    }
    if (capped) warnings.push("friends shots capped at 4");
  }
  return { ordered: existing, dev, friends, warnings };
}

export function buildMaterial(audience, input) {
  const batch = {
    id: input.batch.id,
    title: input.batch.title,
    status: input.batch.status,
    goal: input.batch.goal,
    result: input.batch.result,
  };
  const runs = (input.runs || []).map((run) => ({
    scenario: run.scenario,
    pass: run.pass === true,
    steps: (run.steps || []).map((step) => {
      const out = { name: step.name, pass: step.pass === true };
      if (audience !== "friends") out.detail = step.detail ?? "";
      return out;
    }),
    shots: [...(run.shots || [])],
  }));
  if (audience === "friends") return { audience, batch, runs };
  return {
    audience,
    batch,
    commits: (input.commits || []).map((commit) => ({ sha: commit.sha, subject: commit.subject })),
    runs,
  };
}

export function mechanicalDevText(material) {
  const lines = [
    `${material.batch.id} ${material.batch.title}`.trim(),
    `状態: ${material.batch.status}`,
    "",
    "テスト:",
  ];
  if (!material.runs.length) {
    lines.push("- (なし)");
  } else {
    for (const run of material.runs) {
      const total = run.steps.length;
      const passed = run.steps.filter((step) => step.pass).length;
      lines.push(`- ${run.scenario}: ${run.pass ? "PASS" : "FAIL"} (${passed}/${total})`);
    }
  }
  lines.push("", "コミット:");
  const commits = material.commits || [];
  if (!commits.length) lines.push("- (なし)");
  else {
    for (const commit of commits) lines.push(`- ${commit.sha} ${commit.subject}`);
  }
  return lines.join("\n");
}

export function repoRelative(root, file) {
  const rel = path.relative(root, file);
  if (!rel || rel.startsWith("..") || path.isAbsolute(rel)) return file;
  return rel.split(path.sep).join("/");
}
