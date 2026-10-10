import fs from "node:fs";
import path from "node:path";
import { pathToFileURL, fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(here, "..");

function newlineOf(text) {
  return text.includes("\r\n") ? "\r\n" : "\n";
}

function assertRelative(value, label) {
  if (typeof value !== "string" || value.length === 0) {
    throw new Error(`${label} is required`);
  }
  if (value.includes("..") || path.isAbsolute(value)) {
    throw new Error(`${label} must stay inside its root: ${value}`);
  }
  if (value.includes("コピー")) {
    throw new Error(`${label} looks like production: ${value}`);
  }
}

/**
 * Set dotted section.key values from an overlay into YAML text.
 * Other lines, including comments, stay in order.
 */
export function applyOverlay(original, overlayText) {
  if (String(original).charCodeAt(0) === 0xfeff) {
    original = String(original).slice(1);
  }
  const sets = [];
  for (const raw of String(overlayText).split(/\r?\n/)) {
    const line = raw.trim();
    if (!line || line.startsWith("#")) continue;
    const eq = line.indexOf(":");
    if (eq < 0) throw new Error(`bad overlay line: ${raw}`);
    const key = line.slice(0, eq).trim();
    const value = line.slice(eq + 1).trim();
    const parts = key.split(".");
    if (parts.some((part) => !part)) {
      throw new Error(`bad overlay key: ${key}`);
    }
    if (parts.length === 1) {
      sets.push({ section: null, field: parts[0], value });
    } else if (parts.length === 2) {
      sets.push({ section: parts[0], field: parts[1], value });
    } else {
      throw new Error(`overlay key must be field or section.field: ${key}`);
    }
  }
  if (sets.length === 0) throw new Error("overlay set nothing");

  const nl = newlineOf(original);
  let lines = String(original).split(/\r?\n/);
  for (const set of sets) {
    if (!set.section) {
      const fieldRe = new RegExp(
        "^" + set.field.replace(/[.*+?^${}()|[\]\\]/g, "\\$&") + "\\s*:"
      );
      let found = -1;
      for (let i = 0; i < lines.length; i++) {
        if (fieldRe.test(lines[i])) {
          found = i;
          break;
        }
      }
      if (found < 0) throw new Error(`missing yaml key ${set.field}`);
      lines[found] = `${set.field}: ${set.value}`;
      continue;
    }
    let sectionAt = -1;
    for (let i = 0; i < lines.length; i++) {
      if (lines[i] === `${set.section}:` || lines[i].startsWith(`${set.section}:`)) {
        if (/^\S/.test(lines[i])) {
          sectionAt = i;
          break;
        }
      }
    }
    if (sectionAt < 0) throw new Error(`missing yaml section ${set.section}`);
    let end = lines.length;
    for (let i = sectionAt + 1; i < lines.length; i++) {
      if (/^[A-Za-z0-9_-]+:\s*(#.*)?$/.test(lines[i]) || /^[A-Za-z0-9_-]+:\s+\S/.test(lines[i])) {
        end = i;
        break;
      }
    }
    const fieldRe = new RegExp(
      "^(\\s+)" + set.field.replace(/[.*+?^${}()|[\]\\]/g, "\\$&") + "\\s*:"
    );
    let found = -1;
    for (let i = sectionAt + 1; i < end; i++) {
      if (fieldRe.test(lines[i])) {
        found = i;
        break;
      }
    }
    if (found >= 0) {
      const indent = lines[found].match(/^\s+/)[0];
      lines[found] = `${indent}${set.field}: ${set.value}`;
    } else {
      lines.splice(sectionAt + 1, 0, `  ${set.field}: ${set.value}`);
    }
  }
  return lines.join(nl);
}

function inside(parent, child) {
  const rel = path.relative(parent, child);
  return rel === "" || (!rel.startsWith("..") && !path.isAbsolute(rel));
}

async function readSwaps(scenario) {
  if (!/^[a-z0-9-]+$/.test(scenario)) throw new Error("bad scenario");
  const scenarioPath = path.join(root, "scenarios", `${scenario}.mjs`);
  const mod = await import(pathToFileURL(scenarioPath).href);
  const swaps = Array.isArray(mod.configSwaps) ? mod.configSwaps : [];
  const out = [];
  for (const swap of swaps) {
    assertRelative(swap && swap.target, "target");
    assertRelative(swap && swap.overlay, "overlay");
    const overlayPath = path.resolve(root, swap.overlay);
    if (!inside(root, overlayPath)) throw new Error("overlay escapes live-test");
    if (!fs.existsSync(overlayPath)) throw new Error(`missing overlay ${swap.overlay}`);
    out.push({
      target: swap.target.replaceAll("/", path.sep),
      overlay: path.relative(root, overlayPath),
    });
  }
  process.stdout.write(`${JSON.stringify(out)}\n`);
}

function applyFile(targetFile, overlayFile) {
  const original = fs.readFileSync(targetFile, "utf8");
  const overlay = fs.readFileSync(overlayFile, "utf8");
  const next = applyOverlay(original, overlay);
  fs.writeFileSync(targetFile, next, "utf8");
}

function selftest() {
  const once = applyOverlay("hunt:\r\n  kit: chogath\r\n  min-players: 1\r\n", "hunt.debug-log: true\n");
  if (!once.includes("debug-log: true")) throw new Error("insert failed");
  if (!once.includes("kit: chogath")) throw new Error("kit dropped");
  if (!once.includes("min-players: 1")) throw new Error("min-players dropped");
  if (!once.includes("\r\n")) throw new Error("newline changed");
  const twice = applyOverlay(once, "hunt.debug-log: false\n");
  if (!twice.includes("debug-log: false")) throw new Error("replace failed");
  if (twice.split("debug-log").length !== 2) throw new Error("duplicated key");
  const silent = applyOverlay("other:\n  a: 1\nhunt:\n  enabled: true\n", "# note\nhunt.debug-log: true\n");
  if (!silent.includes("  debug-log: true")) throw new Error("section insert failed");
  if (!silent.includes("other:")) throw new Error("other section dropped");
  const flat = applyOverlay(
    'worker-base-url: "http://127.0.0.1:8788"\r\nschedule-enabled: true\r\n',
    'worker-base-url: "http://127.0.0.1:8791"\nschedule-enabled: false\n'
  );
  if (!flat.includes('worker-base-url: "http://127.0.0.1:8791"')) throw new Error("flat url");
  if (!flat.includes("schedule-enabled: false")) throw new Error("flat schedule");
  if (flat.split("worker-base-url").length !== 2) throw new Error("flat duplicated");
  if (!flat.includes("\r\n")) throw new Error("flat newline");
  const bom = applyOverlay(
    "\uFEFFworker-base-url: \"http://127.0.0.1:8788\"\r\nschedule-enabled: true\r\n",
    "worker-base-url: \"http://127.0.0.1:8791\"\nschedule-enabled: false\n"
  );
  if (bom.charCodeAt(0) === 0xfeff) throw new Error("bom kept");
  if (!bom.includes('worker-base-url: "http://127.0.0.1:8791"')) throw new Error("bom url");
  if (!bom.includes("schedule-enabled: false")) throw new Error("bom schedule");
  process.stdout.write("selftest ok\n");
}

const cmd = process.argv[2];
try {
  if (cmd === "read") {
    await readSwaps(process.argv[3]);
  } else if (cmd === "apply") {
    applyFile(process.argv[3], process.argv[4]);
  } else if (cmd === "selftest") {
    selftest();
  } else {
    throw new Error("usage: config-swap.mjs read|apply|selftest");
  }
} catch (err) {
  console.error(err && err.stack ? err.stack : err);
  process.exit(1);
}
