import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import {
  buildMaterial,
  chooseShots,
  collectShotFiles,
  evidenceName,
  gitArgs,
  mechanicalDevText,
  newestPassing,
  parseFriendsShots,
  parseGitLog,
  selectRuns,
} from "../material.mjs";

test("parses evidence file names", () => {
  assert.deepEqual(evidenceName("20261010-221205-day-mobs.json"), {
    stamp: "20261010-221205",
    scenario: "day-mobs",
  });
  assert.equal(evidenceName("20261010-221205-day-mobs-shots"), null);
  assert.equal(evidenceName("notes.json"), null);
});

test("picks the newest passing candidate and skips failures", () => {
  const picked = newestPassing([
    { stamp: "20261010-100000", pass: true, file: "a" },
    { stamp: "20261010-120000", pass: false, file: "b" },
    { stamp: "20261010-110000", pass: true, file: "c" },
    { stamp: "20261010-130000", pass: "true", file: "d" },
  ]);
  assert.equal(picked.file, "c");
});

test("selectRuns keeps the newest pass, then an explicit run, in request order", () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), "fugu-pr-"));
  try {
    const dir = path.join(root, "distribution", "spikes", "evidence", "live-test");
    fs.mkdirSync(dir, { recursive: true });
    const write = (name, value) => fs.writeFileSync(path.join(dir, name), JSON.stringify(value));
    write("20261010-090000-alpha.json", { scenario: "alpha", pass: true, steps: [{ name: "older-pass", pass: true }] });
    write("20261010-100000-alpha.json", { scenario: "alpha", pass: false, steps: [{ name: "newer-fail", pass: false }] });
    write("20261010-110000-alpha.json", { scenario: "alpha", pass: "true", steps: [{ name: "string-pass", pass: true }] });
    fs.writeFileSync(path.join(dir, "20261010-120000-alpha.json"), "not-json");
    write("20261010-130000-beta.json", { scenario: "beta", pass: true, steps: [{ name: "beta", pass: true }] });
    const explicit = path.join(dir, "explicit.json");
    fs.writeFileSync(explicit, JSON.stringify({ scenario: "custom", pass: false, steps: [{ name: "from-run", pass: false }] }));

    const selected = selectRuns(root, {
      requests: [
        { type: "scenario", value: "alpha" },
        { type: "run", value: explicit },
        { type: "scenario", value: "missing" },
      ],
    });
    assert.deepEqual(selected.runs.map((run) => run.scenario), ["alpha", "custom"]);
    assert.equal(selected.runs[0].steps[0].name, "older-pass");
    assert.equal(selected.runs[0].pass, true);
    assert.equal(selected.runs[1].pass, false);
    assert.ok(selected.warnings.some((warning) => warning.includes("unreadable evidence")));
    assert.ok(selected.warnings.some((warning) => warning.includes("no passing live-test for missing")));
    assert.throws(() => selectRuns(root, { runPaths: ["C:\\no\\such\\run.json"] }), /Run が見つかりません/);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test("orders shots by run then number, caps dev at 10, and indexes friends into that order", () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), "fugu-pr-"));
  try {
    const dir = path.join(root, "distribution", "spikes", "evidence", "live-test");
    const alphaDir = path.join(dir, "20261010-090000-alpha-shots");
    const betaDir = path.join(dir, "beta-shots");
    fs.mkdirSync(alphaDir, { recursive: true });
    fs.mkdirSync(betaDir, { recursive: true });
    const alphaNames = [];
    for (const n of [1, 2, 4, 5, 6, 7, 8, 9, 10]) {
      const name = `${String(n).padStart(2, "0")}-a.png`;
      alphaNames.push(name);
      fs.writeFileSync(path.join(alphaDir, name), "a");
    }
    fs.writeFileSync(path.join(betaDir, "02-b.png"), "b");
    fs.writeFileSync(path.join(betaDir, "01-売却前.png"), "b");
    const collected = collectShotFiles([
      {
        scenario: "alpha",
        pass: true,
        steps: [],
        shotNames: ["10-a.png", "02-a.png", "01-a.png", "03-gone.png", "..\\secret.png", ...alphaNames],
        shotErrorCount: 1,
        file: path.join(dir, "20261010-090000-alpha.json"),
      },
      {
        scenario: "beta",
        pass: true,
        steps: [],
        shotNames: ["02-b.png", "01-売却前.png"],
        shotErrorCount: 0,
        file: path.join(dir, "beta.json"),
      },
    ]);
    assert.ok(collected.warnings.some((warning) => warning.includes("shot path rejected")));
    assert.ok(collected.warnings.some((warning) => warning.includes("shot errors: alpha (1)")));
    const capped = chooseShots(collected.runs, null);
    assert.equal(capped.ordered.length, 11);
    assert.equal(capped.dev.length, 10);
    assert.equal(capped.friends.length, 4);
    assert.deepEqual(capped.friends.map((shot) => shot.name), ["01-a.png", "02-a.png", "04-a.png", "05-a.png"]);
    assert.equal(capped.dev[9].name, "01-売却前.png");
    assert.equal(capped.dev[9].scenario, "beta");
    assert.ok(capped.warnings.some((warning) => warning.includes("shot missing: alpha/03-gone.png")));
    assert.ok(capped.warnings.some((warning) => warning.includes("dev shots capped at 10")));

    const picked = chooseShots(collected.runs, parseFriendsShots("1, 3"));
    assert.deepEqual(
      picked.friends.map((shot) => `${shot.scenario}/${shot.name}`),
      ["alpha/01-a.png", "alpha/04-a.png"],
    );
    const tooMany = chooseShots(collected.runs, parseFriendsShots("1,2,3,4,5"));
    assert.equal(tooMany.friends.length, 4);
    assert.ok(tooMany.warnings.some((warning) => warning.includes("friends shots capped at 4")));
    assert.equal(chooseShots(collected.runs, parseFriendsShots("2")).friends[0].name, "02-a.png");
    const outOfRange = chooseShots(collected.runs, [99]);
    assert.equal(outOfRange.friends.length, 0);
    assert.ok(outOfRange.warnings.some((warning) => warning.includes("friends shot index out of range: 99")));
    assert.throws(() => parseFriendsShots("0"), /FriendsShots が不正です/);
    assert.throws(() => parseFriendsShots("1,a"), /FriendsShots が不正です/);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test("friends material omits commits and step detail", () => {
  const input = {
    batch: { id: "B-001", title: "題", status: "CLOSED", goal: "g", result: "r" },
    commits: [{ sha: "abc", subject: "UNIQUE_COMMIT" }],
    runs: [
      {
        scenario: "alpha",
        pass: true,
        steps: [{ name: "step", pass: true, detail: "UNIQUE_DETAIL" }],
        shots: ["01-売却前.png"],
      },
    ],
  };
  const friends = buildMaterial("friends", input);
  const dev = buildMaterial("dev", input);
  assert.equal(Object.hasOwn(friends, "commits"), false);
  assert.equal(Object.hasOwn(friends.runs[0].steps[0], "detail"), false);
  assert.equal(friends.audience, "friends");
  assert.deepEqual(friends.runs[0].shots, ["01-売却前.png"]);
  assert.equal(JSON.stringify(friends).includes("UNIQUE_DETAIL"), false);
  assert.equal(JSON.stringify(friends).includes("UNIQUE_COMMIT"), false);
  assert.deepEqual(dev.commits, [{ sha: "abc", subject: "UNIQUE_COMMIT" }]);
  assert.equal(dev.runs[0].steps[0].detail, "UNIQUE_DETAIL");
  assert.deepEqual(Object.keys(dev), ["audience", "batch", "commits", "runs"]);
});

test("builds mechanical dev text and git log args", () => {
  const text = mechanicalDevText({
    batch: { id: "B-001", title: "B — 題", status: "CLOSED" },
    commits: [{ sha: "abc1234", subject: "fix the thing" }],
    runs: [
      {
        scenario: "alpha",
        pass: true,
        steps: [
          { name: "a", pass: true },
          { name: "b", pass: false },
        ],
      },
      { scenario: "beta", pass: false, steps: [] },
    ],
  });
  assert.match(text, /^B-001 B — 題/);
  assert.match(text, /状態: CLOSED/);
  assert.match(text, /alpha: PASS \(1\/2\)/);
  assert.match(text, /beta: FAIL \(0\/0\)/);
  assert.match(text, /abc1234 fix the thing/);
  assert.deepEqual(gitArgs("B-062", ""), ["log", "--grep=B-062", "--format=%h%x09%s", "-n", "20"]);
  assert.equal(gitArgs("B-062", "abc1234").at(-1), "abc1234..HEAD");
  assert.throws(() => gitArgs("B-062", "--all"), /Since が不正です/);
  assert.deepEqual(parseGitLog("abc\tfix (B-062)\r\n\ndef\tother\n"), [
    { sha: "abc", subject: "fix (B-062)" },
    { sha: "def", subject: "other" },
  ]);
});
