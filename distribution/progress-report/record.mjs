import fs from "node:fs";
import path from "node:path";

export function redactString(value, needles) {
  let text = String(value ?? "");
  const list = [...(needles || [])].filter((needle) => typeof needle === "string" && needle.length >= 8);
  list.sort((a, b) => b.length - a.length);
  for (const needle of list) {
    text = text.split(needle).join("[redacted]");
    const escaped = JSON.stringify(needle).slice(1, -1);
    if (escaped && escaped !== needle) text = text.split(escaped).join("[redacted]");
  }
  return text.replace(/sk-[A-Za-z0-9]{16,}/g, "[redacted]");
}

export function recordStamp(date) {
  const pad = (n) => String(n).padStart(2, "0");
  return (
    `${date.getFullYear()}${pad(date.getMonth() + 1)}${pad(date.getDate())}` +
    `-${pad(date.getHours())}${pad(date.getMinutes())}${pad(date.getSeconds())}`
  );
}

function strippedRecord(record) {
  return {
    at: record.at,
    batch: record.batch,
    dryRun: record.dryRun,
    onlyDev: record.onlyDev,
    ok: { dev: false, friends: false },
    warnings: [...(record.warnings || []), "record redacted because a secret could not be removed"],
    errors: ["redaction-failed"],
    texts: {
      dev: { source: "skipped", text: "" },
      friends: { source: "skipped", text: "", skipReason: "redacted" },
    },
    material: { dev: null, friends: null },
    guards: {
      friends: { hits: [], rewritten: false, hitsAfter: [], blocked: false },
      secrets: {
        dev: { blocked: true, rules: ["redaction"] },
        friends: { blocked: true, rules: ["redaction"] },
      },
    },
    attachments: {
      dev: { planned: [], sent: [] },
      friends: { planned: [], sent: [] },
    },
    messages: { dev: [], friends: [] },
  };
}

export function safeRecordJson(record, needles) {
  const list = [...(needles || [])].filter((needle) => typeof needle === "string" && needle.length >= 8);
  const json = redactString(JSON.stringify(record, null, 2), list);
  if (list.some((needle) => json.includes(needle))) {
    const fallback = JSON.stringify(strippedRecord(record), null, 2);
    if (list.some((needle) => fallback.includes(needle))) {
      throw new Error("redaction failed");
    }
    return fallback;
  }
  return json;
}

export function allocateRecordPath(root, batchId, now = new Date()) {
  const dir = path.join(root, "distribution", "spikes", "evidence", "progress-report");
  fs.mkdirSync(dir, { recursive: true });
  const stamp = recordStamp(now);
  const safeId = /^B-\d{3}$/.test(batchId) ? batchId : "B-000";
  let name = `${stamp}-${safeId}.json`;
  let full = path.join(dir, name);
  let n = 2;
  while (fs.existsSync(full)) {
    name = `${stamp}-${safeId}-${n}.json`;
    full = path.join(dir, name);
    n += 1;
    if (n > 1000) throw new Error("record path collision");
  }
  return { full, name };
}

export function writeRecordFile(root, batchId, record, needles, now = new Date()) {
  const { full, name } = allocateRecordPath(root, batchId, now);
  const json = safeRecordJson(record, needles);
  fs.writeFileSync(full, `${json}\n`, "utf8");
  return { full, name, json };
}
