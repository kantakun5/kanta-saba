import path from "node:path";
import { pathToFileURL, fileURLToPath } from "node:url";
import { createRcon } from "./lib/rcon.mjs";
import { createBots } from "./lib/bots.mjs";
import { openLog } from "./lib/log.mjs";
import { writeReport } from "./lib/report.mjs";
import { createShots } from "./lib/shots.mjs";

const here = path.dirname(fileURLToPath(import.meta.url));

function env(name) {
  const value = process.env[name];
  if (!value) throw new Error(`missing env ${name}`);
  return value;
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

const scenarioName = process.argv[2];
if (!scenarioName || !/^[a-z0-9-]+$/.test(scenarioName)) {
  console.error("usage: node run.mjs <scenario>");
  process.exit(2);
}

const startedAt = new Date();
const steps = [];
const notes = [];
let failed = false;

const rcon = createRcon({
  host: env("FUGU_RCON_HOST"),
  port: Number(env("FUGU_RCON_PORT")),
  password: env("FUGU_RCON_PASSWORD"),
});
const bots = createBots({
  host: env("FUGU_MC_HOST"),
  port: Number(env("FUGU_MC_PORT")),
  profilesFolder: process.env.FUGU_PROFILES || undefined,
});
const log = openLog(env("FUGU_LOG"), process.env.FUGU_LOG_OFFSET || "0");
const evidencePath = env("FUGU_EVIDENCE");
const keepServer = process.env.FUGU_KEEP_SERVER === "1";
const shotsOff = process.env.FUGU_NO_SHOTS === "1";
const shots = createShots({ evidencePath, disabled: shotsOff });
if (shotsOff) notes.push("shots disabled");

async function step(name, fn, timeoutMs = 45_000) {
  const t0 = Date.now();
  let timer;
  try {
    const work = Promise.resolve().then(fn);
    work.catch(() => {});
    const detail = await Promise.race([
      work,
      new Promise((_, reject) => {
        timer = setTimeout(() => reject(new Error(`timeout ${timeoutMs}ms`)), timeoutMs);
      }),
    ]);
    const text = detail == null ? "" : String(detail);
    steps.push({
      name,
      pass: true,
      durationMs: Date.now() - t0,
      detail: text.slice(0, 500),
    });
    return detail;
  } catch (err) {
    failed = true;
    steps.push({
      name,
      pass: false,
      durationMs: Date.now() - t0,
      detail: String(err && err.stack ? err.stack : err).slice(0, 2000),
    });
    throw err;
  } finally {
    clearTimeout(timer);
  }
}

const ctx = {
  rcon,
  bots,
  log,
  step,
  sleep,
  note(message) {
    notes.push(String(message));
  },
  shot: shots.shot,
};

let exitCode = 1;
try {
  await rcon.connect();
  const scenarioPath = path.join(here, "scenarios", `${scenarioName}.mjs`);
  const mod = await import(pathToFileURL(scenarioPath).href);
  const budgetMs =
    Number.isFinite(mod.budgetMs) && mod.budgetMs > 0 ? mod.budgetMs : 5 * 60 * 1000;
  let budgetTimer;
  const scenarioPromise = mod.run(ctx);
  scenarioPromise.catch(() => {});
  try {
    await Promise.race([
      scenarioPromise,
      new Promise((_, reject) => {
        budgetTimer = setTimeout(
          () => reject(new Error(`scenario budget exceeded ${budgetMs}ms`)),
          budgetMs
        );
      }),
    ]);
  } finally {
    clearTimeout(budgetTimer);
  }
} catch (err) {
  failed = true;
  if (!steps.some((item) => item.pass === false)) {
    steps.push({
      name: "scenario",
      pass: false,
      durationMs: Date.now() - startedAt.getTime(),
      detail: String(err && err.stack ? err.stack : err).slice(0, 2000),
    });
  }
  console.error(err && err.stack ? err.stack : err);
} finally {
  try {
    await shots.close();
  } catch (err) {
    notes.push(`shots close: ${err.message}`);
  }
  try {
    await bots.disconnect();
  } catch (err) {
    notes.push(`disconnect: ${err.message}`);
  }
  try {
    rcon.close();
  } catch (err) {
    notes.push(`rcon close: ${err.message}`);
  }
  let scan = { total: 0, fuguOrViaCount: 0, lines: [] };
  try {
    scan = log.scanErrors();
  } catch (err) {
    notes.push(`log scan: ${err.message}`);
    failed = true;
  }
  log.close();
  const stepsPass = steps.length > 0 && steps.every((item) => item.pass);
  const pass = stepsPass && scan.fuguOrViaCount === 0 && !failed;
  const finishedAt = new Date();
  writeReport(evidencePath, {
    scenario: scenarioName,
    startedAt: startedAt.toISOString(),
    finishedAt: finishedAt.toISOString(),
    durationMs: finishedAt.getTime() - startedAt.getTime(),
    pass,
    keepServer,
    steps,
    notes,
    shots: shots.files,
    shotErrors: shots.errors,
    newErrorCount: scan.total,
    fuguOrViaErrorCount: scan.fuguOrViaCount,
    newErrorLines: scan.lines,
  });
  console.log(
    `evidence=${evidencePath} pass=${pass} steps=${steps.length} errors=${scan.total} fuguVia=${scan.fuguOrViaCount}`
  );
  exitCode = pass ? 0 : 1;
}

setTimeout(() => process.exit(exitCode), 300);
