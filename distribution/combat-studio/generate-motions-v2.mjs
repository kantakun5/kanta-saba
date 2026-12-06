import { execFileSync } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { FABRIC_MOTIONS_DIR, REPO_ROOT, STUDIO_MOTIONS_DIR } from "./v2-motion-lib.mjs";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const GENERATOR_JOBS = ["warrior", "assassin", "hunter", "mage", "priest", "necromancer"];
const EXPECTED_TOTAL = 108;
const EXPECTED_PER_JOB = 18;

function sha256File(filePath) {
  return crypto.createHash("sha256").update(fs.readFileSync(filePath)).digest("hex");
}

function listJsonFiles(dir) {
  if (!fs.existsSync(dir)) return [];
  return fs
    .readdirSync(dir, { withFileTypes: true })
    .filter((entry) => entry.isFile() && entry.name.endsWith(".json"))
    .map((entry) => entry.name)
    .sort();
}

function main() {
  for (const job of GENERATOR_JOBS) {
    const scriptPath = path.join(__dirname, `gen-v2-${job}.mjs`);
    if (!fs.existsSync(scriptPath)) {
      throw new Error(`Missing generator script: ${scriptPath}`);
    }
    console.log(`[generate-motions-v2] Running gen-v2-${job}.mjs ...`);
    execFileSync(process.execPath, [scriptPath], { cwd: REPO_ROOT, stdio: "inherit" });
  }

  const studioFiles = listJsonFiles(STUDIO_MOTIONS_DIR);
  const fabricFiles = listJsonFiles(FABRIC_MOTIONS_DIR);

  if (studioFiles.length !== EXPECTED_TOTAL) {
    throw new Error(
      `Expected ${EXPECTED_TOTAL} JSON files in studio motions dir, found ${studioFiles.length}`
    );
  }
  if (fabricFiles.length !== EXPECTED_TOTAL) {
    throw new Error(
      `Expected ${EXPECTED_TOTAL} JSON files in bundled fabric motions dir, found ${fabricFiles.length}`
    );
  }

  const fabricSet = new Set(fabricFiles);
  const jobCounts = Object.fromEntries(GENERATOR_JOBS.map((j) => [j, 0]));
  const manifestLines = [];
  let matched = 0;

  for (const fileName of studioFiles) {
    if (!fabricSet.has(fileName)) {
      throw new Error(`Missing bundled file matching studio clip: ${fileName}`);
    }
    const studioPath = path.join(STUDIO_MOTIONS_DIR, fileName);
    const fabricPath = path.join(FABRIC_MOTIONS_DIR, fileName);
    const studioHash = sha256File(studioPath);
    const fabricHash = sha256File(fabricPath);
    if (studioHash !== fabricHash) {
      throw new Error(
        `SHA-256 mismatch for ${fileName}: studio=${studioHash} fabric=${fabricHash}`
      );
    }
    matched += 1;
    manifestLines.push(`${fileName}:${studioHash}`);

    const parsed = JSON.parse(fs.readFileSync(studioPath, "utf8"));
    const job = String(parsed.job || "").toLowerCase();
    if (!(job in jobCounts)) {
      throw new Error(`Unexpected job "${job}" in ${fileName}`);
    }
    jobCounts[job] += 1;
  }

  for (const job of GENERATOR_JOBS) {
    if (jobCounts[job] !== EXPECTED_PER_JOB) {
      throw new Error(`Expected ${EXPECTED_PER_JOB} clips for ${job}, found ${jobCounts[job]}`);
    }
    for (const suffix of ["plunge", "dash_attack"]) {
      const required = `${job}_${suffix}.json`;
      if (!fabricSet.has(required)) {
        throw new Error(`Missing required V2 clip: ${required}`);
      }
    }
  }

  const manifestSha = crypto
    .createHash("sha256")
    .update(manifestLines.join("\n"))
    .digest("hex");
  console.log(
    `[generate-motions-v2] VERIFIED ${matched}/${EXPECTED_TOTAL} clips byte-for-byte SHA-256 identical ` +
      `(per-job=${JSON.stringify(jobCounts)}) | manifest=${manifestSha}`
  );
}

main();
