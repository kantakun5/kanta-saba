import { spawn } from "node:child_process";
import { createRequire } from "node:module";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const repoRoot = path.resolve(__dirname, "..", "..");

const require = createRequire(path.join(repoRoot, "distribution", "live-test", "package.json"));
const { chromium } = require("playwright");

const GL_ARG_SETS = [
  ["--use-angle=swiftshader", "--enable-unsafe-swiftshader", "--ignore-gpu-blocklist", "--enable-webgl", "--disable-gpu-sandbox"],
  ["--use-gl=swiftshader", "--enable-unsafe-swiftshader", "--ignore-gpu-blocklist", "--enable-webgl", "--disable-gpu-sandbox"],
  ["--enable-webgl", "--ignore-gpu-blocklist"],
];

const JOB_ORDER = ["hunter", "warrior", "mage", "assassin", "priest", "necromancer"];
const REPRESENTATIVE_ULTS = [
  { id: "hunter_ult", job: "hunter", weapon: "CROSSBOW", frame: 14 },
  { id: "warrior_ult", job: "warrior", weapon: "AXE", frame: 20 },
  { id: "mage_ult", job: "mage", weapon: "STAFF", frame: 20 },
  { id: "assassin_ult", job: "assassin", weapon: "DAGGER", frame: 20 },
  { id: "priest_ult", job: "priest", weapon: "MACE", frame: 20 },
  { id: "necromancer_ult", job: "necromancer", weapon: "SCYTHE", frame: 20 },
];

function parseArgs(argv) {
  let outDir = path.join(repoRoot, "distribution", "spikes", "evidence", "combat-studio");
  for (let i = 0; i < argv.length; i += 1) {
    if (argv[i] === "--out" && i + 1 < argv.length) {
      outDir = path.resolve(argv[++i]);
    }
  }
  return { outDir };
}

function assert(cond, msg) {
  if (!cond) throw new Error(`Assertion failed: ${msg}`);
}

function categoryRank(id, job) {
  const suffix = id.startsWith(`${job}_`) ? id.slice(job.length + 1) : id;
  if (suffix.startsWith("basic")) return 0;
  if (suffix.startsWith("heavy")) return 1;
  if (suffix === "dodge" || suffix === "just_dodge") return 2;
  if (suffix === "ult") return 4;
  if (suffix === "ult_evolved") return 5;
  return 3;
}

function startServerProcess() {
  return new Promise((resolve, reject) => {
    const serverPath = path.join(__dirname, "server.mjs");
    const child = spawn(process.execPath, [serverPath, "--host", "127.0.0.1", "--port", "0"], {
      cwd: repoRoot,
      stdio: ["ignore", "pipe", "pipe"],
    });

    let stdoutBuf = "";
    let stderrBuf = "";
    let settled = false;

    const timer = setTimeout(() => {
      if (!settled) {
        settled = true;
        child.kill();
        reject(new Error(`Server startup timeout. stdout=${stdoutBuf} stderr=${stderrBuf}`));
      }
    }, 10000);

    child.stdout.on("data", (chunk) => {
      stdoutBuf += chunk.toString("utf8");
      const m = stdoutBuf.match(/COMBAT_STUDIO_READY\s+(http:\/\/127\.0\.0\.1:\d+)/);
      if (m && !settled) {
        settled = true;
        clearTimeout(timer);
        resolve({ child, baseUrl: m[1] });
      }
    });

    child.stderr.on("data", (chunk) => {
      stderrBuf += chunk.toString("utf8");
    });

    child.on("exit", (code) => {
      if (!settled) {
        settled = true;
        clearTimeout(timer);
        reject(new Error(`Server exited early with code ${code}. stderr=${stderrBuf}`));
      }
    });
  });
}

async function launchWebglBrowser() {
  let lastErr = "none";
  for (const args of GL_ARG_SETS) {
    const browser = await chromium.launch({ headless: true, args });
    try {
      const page = await browser.newPage({ viewport: { width: 1280, height: 720 } });
      await page.setContent("<!doctype html><canvas id='probe'></canvas>");
      const ok = await page.evaluate(() => {
        const c = document.getElementById("probe");
        return Boolean(c.getContext("webgl2") || c.getContext("webgl"));
      });
      await page.close();
      if (ok) {
        return browser;
      }
      lastErr = `WebGL probe failed for ${args.join(" ")}`;
    } catch (err) {
      lastErr = err?.message || String(err);
    }
    await browser.close().catch(() => {});
  }
  throw new Error(`Unable to launch Chromium with WebGL: ${lastErr}`);
}

async function checkCanvasNonUniform(page) {
  return page.evaluate(() => {
    const glCanvas = document.getElementById("viewportCanvas");
    if (!glCanvas || glCanvas.width < 100 || glCanvas.height < 100) {
      return { ok: false, reason: "canvas too small" };
    }
    const tmp = document.createElement("canvas");
    tmp.width = 64;
    tmp.height = 36;
    const ctx = tmp.getContext("2d");
    ctx.drawImage(glCanvas, 0, 0, tmp.width, tmp.height);
    const data = ctx.getImageData(0, 0, tmp.width, tmp.height).data;
    const colors = new Set();
    for (let i = 0; i < data.length; i += 4) {
      const key = `${data[i] >> 3},${data[i + 1] >> 3},${data[i + 2] >> 3}`;
      colors.add(key);
    }
    return { ok: colors.size >= 8, distinctBuckets: colors.size, width: glCanvas.width, height: glCanvas.height };
  });
}

async function main() {
  const { outDir } = parseArgs(process.argv.slice(2));
  fs.mkdirSync(outDir, { recursive: true });

  const { child, baseUrl } = await startServerProcess();
  let browser = null;

  try {
    console.log(`[verify-studio] Server listening at ${baseUrl}`);

    // 0. Verify loopback-only host guard rejects non-loopback bind
    await new Promise((resolve, reject) => {
      const serverPath = path.join(__dirname, "server.mjs");
      const guardChild = spawn(process.execPath, [serverPath, "--host", "0.0.0.0", "--port", "0"], {
        cwd: repoRoot,
        stdio: ["ignore", "pipe", "pipe"],
      });
      let errBuf = "";
      guardChild.stderr.on("data", (chunk) => { errBuf += chunk.toString("utf8"); });
      guardChild.on("exit", (code) => {
        if (code !== 0 && errBuf.includes("Refusing non-loopback host")) resolve();
        else reject(new Error(`Loopback guard check failed: code=${code} stderr=${errBuf}`));
      });
    });

    // 1. Verify API endpoints, 96 clips across 6 jobs (16 each), sort order, and schema integrity
    const healthRes = await fetch(`${baseUrl}/api/health`);
    assert(healthRes.ok, "GET /api/health failed");
    const health = await healthRes.json();
    assert(
      health.ok === true && health.count === 96,
      `Unexpected health count (expected 96): ${JSON.stringify(health)}`
    );

    const allowedEasings = new Set([
      "linear", "easeInQuad", "easeOutQuad", "easeInOutCubic", "easeOutCubic", "step",
      "easeInExpo", "easeOutExpo", "easeOutBack", "easeInOutBack",
    ]);
    const allowedKinds = new Set([
      "pixel_spark", "pixel_slash", "pixel_ring", "pixel_cross", "pixel_charge", "pixel_burst",
      "pixel_shockwave", "pixel_pillar", "pixel_vortex", "pixel_trail_dust",
      "pixel_arrows", "pixel_chains", "pixel_petals", "pixel_skulls", "pixel_runes", "pixel_shards",
    ]);
    const allowedTrailStyles = new Set([
      "crescent", "ribbon", "ring", "thrust", "helix", "dome", "grid", "rain_bars",
    ]);
    const requiredBones = ["head", "body", "rightArm", "leftArm", "rightLeg", "leftLeg", "weapon"];

    const listRes = await fetch(`${baseUrl}/api/motions`);
    assert(listRes.ok, "GET /api/motions failed");
    const list = await listRes.json();
    assert(
      Array.isArray(list) && list.length === 96,
      `Expected 96 motions in /api/motions, got ${Array.isArray(list) ? list.length : typeof list}`
    );

    const jobCounts = Object.fromEntries(JOB_ORDER.map((j) => [j, 0]));
    let prevJobIdx = -1;
    let prevCatRank = -1;
    for (const item of list) {
      assert(typeof item.id === "string" && item.id.length > 0, `Invalid item.id: ${JSON.stringify(item)}`);
      assert(typeof item.job === "string" && JOB_ORDER.includes(item.job), `Invalid item.job in /api/motions: ${JSON.stringify(item)}`);
      assert(typeof item.weapon === "string" && item.weapon.length > 0, `Missing item.weapon in /api/motions: ${JSON.stringify(item)}`);
      jobCounts[item.job] += 1;

      const jobIdx = JOB_ORDER.indexOf(item.job);
      const catRank = categoryRank(item.id, item.job);
      assert(jobIdx >= prevJobIdx, `Job sort order violated at ${item.id} (job=${item.job})`);
      if (jobIdx !== prevJobIdx) {
        prevJobIdx = jobIdx;
        prevCatRank = catRank;
      } else {
        assert(catRank >= prevCatRank, `Category sort order violated at ${item.id} (${catRank} < ${prevCatRank})`);
        prevCatRank = catRank;
      }
    }
    for (const job of JOB_ORDER) {
      assert(jobCounts[job] === 16, `Expected 16 clips for ${job}, got ${jobCounts[job]}`);
    }

    for (const item of list) {
      const detailRes = await fetch(`${baseUrl}/api/motions/${encodeURIComponent(item.id)}`);
      assert(detailRes.ok, `GET /api/motions/${item.id} failed`);
      const detail = await detailRes.json();
      assert(detail.schemaVersion === 1 && detail.id === item.id && detail.fps === 60, `Invalid schema for ${item.id}`);
      assert(detail.job === item.job && detail.weapon === item.weapon, `Metadata mismatch for ${item.id}`);
      for (const bone of requiredBones) {
        assert(Array.isArray(detail.bones?.[bone]) && detail.bones[bone].length >= 2, `Missing bone ${bone} in ${item.id}`);
        for (const kf of detail.bones[bone]) {
          assert(allowedEasings.has(kf.ease || "linear"), `Disallowed ease ${kf.ease} in ${item.id}.${bone}`);
        }
      }
      for (const pt of detail.particles || []) {
        assert(allowedKinds.has(pt.kind), `Disallowed particle kind ${pt.kind} in ${item.id}`);
      }
      for (const tr of detail.trails || []) {
        if (tr.style !== undefined) {
          assert(allowedTrailStyles.has(tr.style), `Disallowed trail style ${tr.style} in ${item.id}`);
        }
        if (tr.tiltDeg !== undefined && tr.tiltDeg !== null) {
          assert(typeof tr.tiltDeg === "number" && Number.isFinite(tr.tiltDeg), `Invalid tiltDeg in ${item.id}`);
        }
        if (tr.rollDeg !== undefined && tr.rollDeg !== null) {
          assert(typeof tr.rollDeg === "number" && Number.isFinite(tr.rollDeg), `Invalid rollDeg in ${item.id}`);
        }
        if (tr.radiusScale !== undefined && tr.radiusScale !== null) {
          assert(typeof tr.radiusScale === "number" && Number.isFinite(tr.radiusScale), `Invalid radiusScale in ${item.id}`);
        }
      }
      for (const cam of detail.camera || []) {
        assert(allowedEasings.has(cam.ease || "linear"), `Disallowed camera ease ${cam.ease} in ${item.id}`);
      }
    }
    console.log(`[verify-studio] Verified all ${list.length} clips across 6 jobs (16 each) via /api/motions`);

    const traversalRes = await fetch(`${baseUrl}/api/motions/..%2Fserver`);
    assert(traversalRes.status === 400 || traversalRes.status === 404, `Traversal check failed: ${traversalRes.status}`);
    const malformedPctRes = await fetch(`${baseUrl}/api/motions/%E0%A4%A`);
    assert(malformedPctRes.status === 400, `Malformed URL encoding check failed: ${malformedPctRes.status}`);

    // 1b. Verify all 4 V4 VFX PNG texture atlases return HTTP 200 + image/png
    const v4Textures = [
      "/textures/vfx/particle_atlas.png",
      "/textures/vfx/trail_atlas.png",
      "/textures/vfx/decal_atlas.png",
      "/textures/vfx/glow_halo.png",
    ];
    for (const texUrl of v4Textures) {
      const texRes = await fetch(`${baseUrl}${texUrl}`);
      assert(texRes.status === 200, `Expected HTTP 200 for ${texUrl}, got ${texRes.status}`);
      const ct = texRes.headers.get("content-type") || "";
      assert(ct.toLowerCase().includes("image/png"), `Expected image/png for ${texUrl}, got ${ct}`);
      const buf = new Uint8Array(await texRes.arrayBuffer());
      assert(
        buf.length > 100 && buf[0] === 137 && buf[1] === 80 && buf[2] === 78 && buf[3] === 71,
        `Invalid PNG payload for ${texUrl} (len=${buf.length})`
      );
    }
    console.log(`[verify-studio] Verified all 4 V4 VFX PNG atlases (HTTP 200 + image/png)`);

    // 2. Launch Playwright Chromium (1280x720)
    browser = await launchWebglBrowser();
    const context = await browser.newContext({ viewport: { width: 1280, height: 720 } });
    const page = await context.newPage();

    const errors = [];
    page.on("console", (msg) => {
      if (msg.type() === "error") errors.push(`console.error: ${msg.text()}`);
    });
    page.on("pageerror", (err) => {
      errors.push(`pageerror: ${err.message}`);
    });

    await page.goto(baseUrl, { waitUntil: "networkidle" });
    await page.waitForFunction(() => Boolean(window.__COMBAT_STUDIO__?.getState().motionId));

    // 2b. Verify 1280x720 layout fit (no horizontal/vertical overflow, all sections visible)
    const layout = await page.evaluate(() => {
      const doc = document.documentElement;
      const top = document.querySelector(".top-bar").getBoundingClientRect();
      const vp = document.getElementById("viewportWrap").getBoundingClientRect();
      const side = document.getElementById("sidePanel").getBoundingClientRect();
      const tl = document.getElementById("timelineSection").getBoundingClientRect();
      return {
        scrollWidth: doc.scrollWidth,
        clientWidth: doc.clientWidth,
        scrollHeight: doc.scrollHeight,
        clientHeight: doc.clientHeight,
        topBottom: top.bottom,
        vpWidth: vp.width,
        vpHeight: vp.height,
        sideWidth: side.width,
        tlTop: tl.top,
        tlBottom: tl.bottom,
      };
    });
    assert(layout.scrollWidth <= layout.clientWidth, `Horizontal overflow: ${JSON.stringify(layout)}`);
    assert(layout.scrollHeight <= layout.clientHeight, `Vertical overflow: ${JSON.stringify(layout)}`);
    assert(layout.vpWidth >= 700 && layout.vpHeight >= 350, `Viewport too small: ${JSON.stringify(layout)}`);
    assert(layout.tlBottom <= 720, `Timeline clipped bottom: ${JSON.stringify(layout)}`);

    // 3. Test switching #jobFilterSelect across all 6 jobs + back to all
    const initialOptionCount = await page.evaluate(() => document.getElementById("clipSelect").options.length);
    assert(initialOptionCount === 96, `Expected 96 options initially in #clipSelect, got ${initialOptionCount}`);

    for (const job of ["warrior", "mage", "assassin", "priest", "necromancer", "hunter"]) {
      await page.selectOption("#jobFilterSelect", job);
      await page.waitForFunction(
        (targetJob) => window.__COMBAT_STUDIO__.getState().motionId?.startsWith(`${targetJob}_`),
        job
      );
      const filterInfo = await page.evaluate(() => {
        const sel = document.getElementById("clipSelect");
        return {
          jobFilter: window.__COMBAT_STUDIO__.getState().jobFilter,
          motionId: window.__COMBAT_STUDIO__.getState().motionId,
          options: Array.from(sel.options).map((o) => o.value),
        };
      });
      assert(filterInfo.jobFilter === job, `Expected jobFilter=${job}, got ${filterInfo.jobFilter}`);
      assert(filterInfo.options.length === 16, `Expected 16 filtered clips for ${job}, got ${filterInfo.options.length}`);
      assert(filterInfo.options.every((id) => id.startsWith(`${job}_`)), `Non-${job} option in filtered list: ${filterInfo.options}`);
      assert(filterInfo.motionId === `${job}_basic_1`, `Expected first clip ${job}_basic_1, got ${filterInfo.motionId}`);
    }

    await page.selectOption("#jobFilterSelect", "all");
    await page.waitForFunction(() => document.getElementById("clipSelect").options.length === 96);
    console.log("[verify-studio] Job filter (#jobFilterSelect) verified for all 6 jobs + all (96)");

    // 3b. Render representative Ult clip from each of the 6 jobs & verify weapon badge + WebGL pixels
    for (const rep of REPRESENTATIVE_ULTS) {
      await page.selectOption("#clipSelect", rep.id);
      await page.waitForFunction((targetId) => window.__COMBAT_STUDIO__.getState().motionId === targetId, rep.id);
      await page.evaluate((f) => window.__COMBAT_STUDIO__.setFrame(f), rep.frame);
      await page.waitForTimeout(80);
      const badge = await page.textContent("#weaponBadge");
      assert(badge?.trim() === rep.weapon, `Expected weaponBadge=${rep.weapon} for ${rep.id}, got ${badge}`);
      const canvasCheck = await checkCanvasNonUniform(page);
      assert(canvasCheck.ok, `Canvas uniform or empty on ${rep.id}: ${JSON.stringify(canvasCheck)}`);
    }
    console.log(`[verify-studio] Rendered representative clips for all 6 jobs: ${REPRESENTATIVE_ULTS.map((r) => `${r.id}(${r.weapon})`).join(", ")}`);

    // 4. Frame stepping (ArrowLeft / ArrowRight) on hunter_basic_1
    await page.selectOption("#clipSelect", "hunter_basic_1");
    await page.waitForFunction(() => window.__COMBAT_STUDIO__.getState().motionId === "hunter_basic_1");
    await page.evaluate(() => window.__COMBAT_STUDIO__.setFrame(10));
    await page.keyboard.press("ArrowRight");
    assert((await page.evaluate(() => window.__COMBAT_STUDIO__.getState().currentFrame)) === 11, "ArrowRight did not advance to 11F");
    await page.keyboard.press("ArrowLeft");
    assert((await page.evaluate(() => window.__COMBAT_STUDIO__.getState().currentFrame)) === 10, "ArrowLeft did not step back to 10F");

    // 5. Speed 0.25x toggle
    await page.click('.speed-btn[data-speed="0.25"]');
    assert((await page.evaluate(() => window.__COMBAT_STUDIO__.getState().speed)) === 0.25, "Speed 0.25x toggle failed");

    // 6. Camera presets (右肩三人称, 左肩三人称, 一人称) + Onion Skin toggle
    await page.click('.preset-btn[data-preset="left_shoulder"]');
    assert((await page.evaluate(() => window.__COMBAT_STUDIO__.getState().preset)) === "left_shoulder", "left_shoulder preset failed");
    await page.click('.preset-btn[data-preset="first_person"]');
    assert((await page.evaluate(() => window.__COMBAT_STUDIO__.getState().preset)) === "first_person", "first_person preset failed");
    await page.click('.preset-btn[data-preset="right_shoulder"]');
    assert((await page.evaluate(() => window.__COMBAT_STUDIO__.getState().preset)) === "right_shoulder", "right_shoulder preset failed");

    await page.click("#toggleOnion");
    assert((await page.evaluate(() => window.__COMBAT_STUDIO__.getState().showOnion)) === true, "Onion skin toggle ON failed");

    // Screenshot 2: hunter_basic_1 at slash peak frame (12F) with right_shoulder + Onion Skin ON + hitbox ON
    await page.evaluate(() => window.__COMBAT_STUDIO__.setFrame(12));
    await page.waitForTimeout(100);
    const shot2 = path.join(outDir, "02-studio-right-shoulder-onion.png");
    await page.screenshot({ path: shot2 });

    // Turn off onion skin before next checks
    await page.click("#toggleOnion");
    assert((await page.evaluate(() => window.__COMBAT_STUDIO__.getState().showOnion)) === false, "Onion skin toggle OFF failed");

    // 7. A-B loop constrains playback
    await page.click('.speed-btn[data-speed="1"]');
    await page.evaluate(() => window.__COMBAT_STUDIO__.setFrame(4));
    await page.click("#btnSetA");
    await page.evaluate(() => window.__COMBAT_STUDIO__.setFrame(14));
    await page.click("#btnSetB");
    await page.evaluate(() => window.__COMBAT_STUDIO__.setFrame(5));
    await page.click("#btnToggleAbLoop");
    assert((await page.evaluate(() => window.__COMBAT_STUDIO__.getState().loopEnabled)) === true, "A-B loop toggle failed");
    await page.click("#btnPlayPause");
    await page.waitForTimeout(350);
    await page.click("#btnPlayPause");
    const abState = await page.evaluate(() => window.__COMBAT_STUDIO__.getState());
    assert(abState.currentFrame >= 4 && abState.currentFrame <= 14, `A-B loop escaped bounds: ${abState.currentFrame}`);
    await page.click("#btnToggleAbLoop");

    // 8. Track Mute / Solo updates state
    await page.click('.ms-btn.mute[data-track="particles"]');
    assert((await page.evaluate(() => window.__COMBAT_STUDIO__.getState().visibility.particles)) === false, "Mute particles failed");
    await page.click('.ms-btn.mute[data-track="particles"]');
    await page.click('.ms-btn.solo[data-track="trails"]');
    const soloVis = await page.evaluate(() => window.__COMBAT_STUDIO__.getState().visibility);
    assert(soloVis.trails === true && soloVis.particles === false, `Solo trails failed: ${JSON.stringify(soloVis)}`);
    await page.click('.ms-btn.solo[data-track="trails"]');

    // 9. Switch to hunter_ult, jump to cut-in peak frame 14 -> Screenshot 1
    await page.selectOption("#clipSelect", "hunter_ult");
    await page.waitForFunction(() => window.__COMBAT_STUDIO__.getState().motionId === "hunter_ult");
    await page.evaluate(() => window.__COMBAT_STUDIO__.setFrame(14));
    await page.waitForTimeout(100);
    const cutinVisible = await page.evaluate(() => !document.getElementById("cutinOverlay").classList.contains("hidden"));
    assert(cutinVisible, "Cut-in overlay should be visible at hunter_ult frame 14");
    const shot1 = path.join(outDir, "01-studio-ult-cutin.png");
    await page.screenshot({ path: shot1 });

    // 10. Select electric_arc_01 on particles track, switch to レビュー指摘 tab, add feedback -> Screenshot 3
    await page.click('.track-bar[data-track="particles"][data-id="electric_arc_01"]');
    await page.click("#tabFeedbackBtn");
    const targetText = await page.textContent("#feedbackTargetBadge");
    assert(targetText.includes("[6F〜38F][particles: electric_arc_01]"), `Unexpected target badge: ${targetText}`);

    await page.fill("#feedbackNoteInput", "電撃粒子の発光と広がりをあと15%強める");
    await page.click("#btnAddFeedback");

    const previewVal = await page.inputValue("#feedbackPreview");
    assert(
      previewVal.includes("[6F〜38F][particles: electric_arc_01] 電撃粒子の発光と広がりをあと15%強める"),
      `Unexpected feedback preview: ${previewVal}`
    );

    const shot3 = path.join(outDir, "03-studio-feedback-panel.png");
    await page.screenshot({ path: shot3 });

    // 11. V2 Interactive Editor Checks (in-memory only, no disk save)
    await page.click("#tabInspectorBtn");
    await page.evaluate(() => window.__COMBAT_STUDIO__.setFrame(10));
    const beforeMotion = await page.evaluate(() => window.__COMBAT_STUDIO__.getMotion());
    const origTrails = (beforeMotion.trails || []).length;
    const origParticles = (beforeMotion.particles || []).length;

    // Add trail via '+' button
    await page.click('.track-add-btn[data-track="trails"]');
    const afterAddTrail = await page.evaluate(() => window.__COMBAT_STUDIO__.getMotion().trails.length);
    assert(afterAddTrail === origTrails + 1, `Expected trails=${origTrails + 1}, got ${afterAddTrail}`);

    // Duplicate via #btnDuplicateEvent
    await page.click("#btnDuplicateEvent");
    const afterDupTrail = await page.evaluate(() => window.__COMBAT_STUDIO__.getMotion().trails.length);
    assert(afterDupTrail === origTrails + 2, `Expected trails=${origTrails + 2} after duplicate, got ${afterDupTrail}`);

    // Delete via #btnDeleteEvent
    await page.click("#btnDeleteEvent");
    const afterDelTrail = await page.evaluate(() => window.__COMBAT_STUDIO__.getMotion().trails.length);
    assert(afterDelTrail === origTrails + 1, `Expected trails=${origTrails + 1} after delete, got ${afterDelTrail}`);

    // Add particle via '+' button
    await page.click('.track-add-btn[data-track="particles"]');
    const afterAddParticle = await page.evaluate(() => window.__COMBAT_STUDIO__.getMotion().particles.length);
    assert(afterAddParticle === origParticles + 1, `Expected particles=${origParticles + 1}, got ${afterAddParticle}`);

    // Undo & Redo restores cleanly
    await page.evaluate(() => window.__COMBAT_STUDIO__.undo());
    const afterUndo1 = await page.evaluate(() => ({
      particles: window.__COMBAT_STUDIO__.getMotion().particles.length,
      trails: window.__COMBAT_STUDIO__.getMotion().trails.length,
      canRedo: window.__COMBAT_STUDIO__.canRedo(),
    }));
    assert(afterUndo1.particles === origParticles && afterUndo1.canRedo === true, `Undo 1 failed: ${JSON.stringify(afterUndo1)}`);

    await page.evaluate(() => window.__COMBAT_STUDIO__.redo());
    const afterRedo1 = await page.evaluate(() => window.__COMBAT_STUDIO__.getMotion().particles.length);
    assert(afterRedo1 === origParticles + 1, `Redo failed: expected ${origParticles + 1}, got ${afterRedo1}`);

    // Undo all 4 mutations back to original counts
    for (let u = 0; u < 4; u += 1) {
      await page.evaluate(() => window.__COMBAT_STUDIO__.undo());
    }
    const restored = await page.evaluate(() => ({
      trails: window.__COMBAT_STUDIO__.getMotion().trails.length,
      particles: window.__COMBAT_STUDIO__.getMotion().particles.length,
    }));
    assert(restored.trails === origTrails && restored.particles === origParticles, `Undo restore mismatch: ${JSON.stringify(restored)}`);

    // Toggle bone sub-lanes expand & collapse and check 1280x720 zero-overflow
    await page.click("#btnToggleBoneRows");
    const expandedCount = await page.locator(".bone-sub-lane").count();
    assert(expandedCount === 7, `Expected 7 expanded bone sub-lanes, got ${expandedCount}`);
    const expandedLayout = await page.evaluate(() => ({
      scrollWidth: document.documentElement.scrollWidth,
      clientWidth: document.documentElement.clientWidth,
      scrollHeight: document.documentElement.scrollHeight,
      clientHeight: document.documentElement.clientHeight,
      tlBottom: document.getElementById("timelineSection").getBoundingClientRect().bottom,
    }));
    assert(expandedLayout.scrollWidth <= expandedLayout.clientWidth, `Expanded horizontal overflow: ${JSON.stringify(expandedLayout)}`);
    assert(expandedLayout.scrollHeight <= expandedLayout.clientHeight, `Expanded vertical overflow: ${JSON.stringify(expandedLayout)}`);
    assert(expandedLayout.tlBottom <= 720, `Expanded timeline clipped bottom: ${JSON.stringify(expandedLayout)}`);

    await page.click("#btnToggleBoneRows");
    const collapsedCount = await page.locator(".bone-sub-lane").count();
    assert(collapsedCount === 0, `Expected 0 bone sub-lanes after collapse, got ${collapsedCount}`);

    // Select bone via __COMBAT_STUDIO__.selectBone
    await page.evaluate(() => window.__COMBAT_STUDIO__.selectBone("rightArm"));
    const boneSelState = await page.evaluate(() => window.__COMBAT_STUDIO__.getState().selected);
    assert(boneSelState?.track === "bones" && boneSelState?.bone === "rightArm", `selectBone failed: ${JSON.stringify(boneSelState)}`);
    const hasBoneInspector = await page.evaluate(() => Boolean(document.getElementById("btnInsertBoneKey") || document.getElementById("btnResetBonePose")));
    assert(hasBoneInspector, "Bone inspector controls missing after selectBone");

    // Verify all 10 easings, 8 trail styles, and 16 particle kinds evaluate cleanly in browser (V3 parity)
    const mathParityOk = await page.evaluate(async () => {
      const mod = await import("/motion-eval.js");
      const easings = ["linear", "easeInQuad", "easeOutQuad", "easeInOutCubic", "easeOutCubic", "step", "easeInExpo", "easeOutExpo", "easeOutBack", "easeInOutBack"];
      const expectedStyles = ["crescent", "ribbon", "ring", "thrust", "helix", "dome", "grid", "rain_bars"];
      const kinds = [
        "pixel_spark", "pixel_slash", "pixel_ring", "pixel_cross", "pixel_charge", "pixel_burst",
        "pixel_shockwave", "pixel_pillar", "pixel_vortex", "pixel_trail_dust",
        "pixel_arrows", "pixel_chains", "pixel_petals", "pixel_skulls", "pixel_runes", "pixel_shards",
      ];
      if (mod.TRAIL_STYLES.length !== expectedStyles.length || !expectedStyles.every((s) => mod.TRAIL_STYLES.includes(s))) {
        return `TRAIL_STYLES mismatch: ${JSON.stringify(mod.TRAIL_STYLES)}`;
      }
      if (mod.PARTICLE_KINDS.length !== kinds.length || !kinds.every((k) => mod.PARTICLE_KINDS.includes(k))) {
        return `PARTICLE_KINDS mismatch: ${JSON.stringify(mod.PARTICLE_KINDS)}`;
      }
      for (const e of easings) {
        const v0 = mod.applyEase(e, 0);
        const v1 = mod.applyEase(e, 1);
        const vm = mod.applyEase(e, 0.5);
        if (!Number.isFinite(v0) || !Number.isFinite(v1) || !Number.isFinite(vm)) return `easing ${e} non-finite`;
      }
      for (const k of kinds) {
        for (const g of [0.5, -0.5]) {
          const ptsA = mod.computeDeterministicParticles({ id: "test_v3", startFrame: 0, endFrame: 20, kind: k, count: 10, speed: 2.2, size: 0.14, gravity: g }, 10, 60, [0, 1, 0]);
          const ptsB = mod.computeDeterministicParticles({ id: "test_v3", startFrame: 0, endFrame: 20, kind: k, count: 10, speed: 2.2, size: 0.14, gravity: g }, 10, 60, [0, 1, 0]);
          if (!Array.isArray(ptsA) || ptsA.length !== 10) return `kind ${k} g=${g} bad len`;
          if (JSON.stringify(ptsA) !== JSON.stringify(ptsB)) return `kind ${k} g=${g} non-deterministic`;
          if (ptsA.some((p) => !Number.isFinite(p.x) || !Number.isFinite(p.y) || !Number.isFinite(p.z) || !Number.isFinite(p.size) || p.size <= 0)) {
            return `kind ${k} g=${g} non-finite`;
          }
        }
      }
      return "ok";
    });
    assert(mathParityOk === "ok", `V3 easing/trail/particle parity failed: ${mathParityOk}`);

    // Render all 4 V3 trail styles in WebGL via Inspector (in-memory only, then undo)
    await page.evaluate(() => window.__COMBAT_STUDIO__.setFrame(10));
    await page.click('.track-add-btn[data-track="trails"]');
    const styleSelect = page.locator("#inspectorContent select.insp-input").first();
    const styleOpts = await styleSelect.locator("option").evaluateAll((els) => els.map((o) => o.value));
    assert(styleOpts.length === 8 && ["helix", "dome", "grid", "rain_bars"].every((s) => styleOpts.includes(s)), `Inspector trail style options missing V3 styles: ${JSON.stringify(styleOpts)}`);
    for (const v3Style of ["helix", "dome", "grid", "rain_bars"]) {
      await styleSelect.selectOption(v3Style);
      await page.waitForTimeout(40);
      const canvasOk = await checkCanvasNonUniform(page);
      assert(canvasOk.ok, `V3 trail style ${v3Style} failed WebGL render: ${JSON.stringify(canvasOk)}`);
    }
    await page.click('.track-add-btn[data-track="particles"]');
    const kindSelect = page.locator("#inspectorContent select.insp-input").first();
    const kindOpts = await kindSelect.locator("option").evaluateAll((els) => els.map((o) => o.value));
    assert(kindOpts.length === 16 && ["pixel_arrows", "pixel_chains", "pixel_petals", "pixel_skulls", "pixel_runes", "pixel_shards"].every((k) => kindOpts.includes(k)), `Inspector particle kind options missing V3 kinds: ${JSON.stringify(kindOpts)}`);
    for (const v3Kind of ["pixel_arrows", "pixel_chains", "pixel_petals", "pixel_skulls", "pixel_runes", "pixel_shards"]) {
      await kindSelect.selectOption(v3Kind);
      await page.waitForTimeout(25);
    }
    while (await page.evaluate(() => window.__COMBAT_STUDIO__.canUndo())) {
      await page.evaluate(() => window.__COMBAT_STUDIO__.undo());
    }

    console.log("[verify-studio] V2/V3 interactive editor, undo/redo, bone sub-lanes, and V3 trail/particle parity checks passed");

    // 12. Patrol Round 1 Regression Checks (in-memory only)
    // (b) motion-eval.js Java parity: count=0, NaN guards, snake_case easings, k0.ease precedence
    const patrolMathOk = await page.evaluate(async () => {
      const mod = await import("/motion-eval.js");
      if (mod.clamp(NaN, 0, 1) !== 0) return "clamp NaN failed";
      if (mod.applyEase("linear", NaN) !== 0) return "applyEase linear NaN failed";
      if (mod.applyEase("easeOutBack", NaN) !== mod.applyEase("easeOutBack", 0) || Math.abs(mod.applyEase("easeOutBack", NaN)) > 1e-12) return "applyEase easeOutBack NaN failed";
      const zeroPts = mod.computeDeterministicParticles(
        { id: "t", startFrame: 0, endFrame: 10, kind: "pixel_spark", count: 0, speed: 2, size: 0.12, gravity: 0 },
        5, 60, [0, 1, 0]
      );
      if (!Array.isArray(zeroPts) || zeroPts.length !== 0) return `count=0 returned ${zeroPts?.length}`;
      const negPts = mod.computeDeterministicParticles(
        { id: "t", startFrame: 0, endFrame: 10, kind: "pixel_spark", count: -3 },
        5, 60, [0, 1, 0]
      );
      if (!Array.isArray(negPts) || negPts.length !== 0) return `count=-3 returned ${negPts?.length}`;
      const nanFramePts = mod.computeDeterministicParticles(
        { id: "t", startFrame: 0, endFrame: 10, count: 4 },
        NaN, 60, [0, 1, 0]
      );
      if (!Array.isArray(nanFramePts) || nanFramePts.length !== 0) return "NaN frame returned non-empty";
      const nanParamPts = mod.computeDeterministicParticles(
        { id: "t", startFrame: 0, endFrame: 10, count: 4, speed: NaN, size: NaN, gravity: NaN },
        5, 60, [0, 1, 0]
      );
      if (nanParamPts.length !== 4 || nanParamPts.some((p) => !Number.isFinite(p.x) || !Number.isFinite(p.y) || !Number.isFinite(p.z) || !Number.isFinite(p.size))) {
        return "NaN params produced invalid particles";
      }
      const pairs = [
        ["ease_in_quad", "easeInQuad"],
        ["ease_out_quad", "easeOutQuad"],
        ["ease_in_out_cubic", "easeInOutCubic"],
        ["ease_out_cubic", "easeOutCubic"],
        ["ease_in_expo", "easeInExpo"],
        ["ease_out_expo", "easeOutExpo"],
        ["ease_out_back", "easeOutBack"],
        ["ease_in_out_back", "easeInOutBack"],
      ];
      for (const [snake, camel] of pairs) {
        if (Math.abs(mod.applyEase(snake, 0.37) - mod.applyEase(camel, 0.37)) > 1e-12) {
          return `snake_case mismatch: ${snake} vs ${camel}`;
        }
        if (Math.abs(mod.applyEase(snake.toUpperCase(), 0.37) - mod.applyEase(camel, 0.37)) > 1e-12) {
          return `UPPER_SNAKE mismatch: ${snake} vs ${camel}`;
        }
      }
      const trackRes = mod.evaluateBoneTrack([
        { frame: 0, pos: [0, 0, 0], rot: [0, 0, 0], ease: "step" },
        { frame: 10, pos: [10, 0, 0], rot: [0, 0, 0], ease: "linear" },
      ], 5);
      if (trackRes.pos[0] !== 0) return `evaluateBoneTrack used k1.ease instead of k0.ease: ${trackRes.pos[0]}`;
      return "ok";
    });
    assert(patrolMathOk === "ok", `Patrol motion-eval parity failed: ${patrolMathOk}`);

    // (a) Inspector header XSS escaping & (c) startFrame <= endFrame & clamping
    await page.selectOption("#clipSelect", "hunter_basic_1");
    await page.waitForFunction(() => window.__COMBAT_STUDIO__.getState().motionId === "hunter_basic_1");
    await page.click("#tabInspectorBtn");
    await page.evaluate(() => window.__COMBAT_STUDIO__.setFrame(4));
    await page.click('.track-add-btn[data-track="trails"]');

    const xssPayload = "<img src=x onerror=alert(1)>";
    const idInput = page.locator('#inspectorContent input[type="text"]').first();
    await idInput.fill(xssPayload);
    // Re-select the newly added trail bar to force full renderInspector() with the HTML-like id
    await page.locator('.track-bar[data-track="trails"]').last().click();
    const headerCheck = await page.evaluate((expected) => {
      const hdr = document.querySelector("#inspectorContent .insp-header");
      if (!hdr) return { ok: false, reason: "missing header" };
      const injected = hdr.querySelectorAll("img, script, svg, iframe").length;
      const muted = hdr.querySelector(".label-muted");
      return {
        ok: injected === 0 && hdr.children.length === 2 && muted?.textContent === expected,
        injected,
        childrenCount: hdr.children.length,
        mutedText: muted?.textContent,
      };
    }, xssPayload);
    assert(headerCheck.ok, `Inspector header XSS escape check failed: ${JSON.stringify(headerCheck)}`);

    const startInp = page.locator('#inspectorContent input[data-field="startFrame"]');
    const endInp = page.locator('#inspectorContent input[data-field="endFrame"]');
    await startInp.fill("22");
    await startInp.dispatchEvent("change");
    const afterPushEnd = await page.evaluate(() => {
      const m = window.__COMBAT_STUDIO__.getMotion();
      const tr = m.trails[m.trails.length - 1];
      return {
        sf: tr.startFrame,
        ef: tr.endFrame,
        sfVal: document.querySelector('#inspectorContent input[data-field="startFrame"]').value,
        efVal: document.querySelector('#inspectorContent input[data-field="endFrame"]').value,
      };
    });
    assert(
      afterPushEnd.sf === 22 && afterPushEnd.ef === 22 && afterPushEnd.efVal === "22",
      `startFrame > endFrame did not push endFrame: ${JSON.stringify(afterPushEnd)}`
    );

    await endInp.fill("8");
    await endInp.dispatchEvent("change");
    const afterPullStart = await page.evaluate(() => {
      const m = window.__COMBAT_STUDIO__.getMotion();
      const tr = m.trails[m.trails.length - 1];
      return {
        sf: tr.startFrame,
        ef: tr.endFrame,
        sfVal: document.querySelector('#inspectorContent input[data-field="startFrame"]').value,
        efVal: document.querySelector('#inspectorContent input[data-field="endFrame"]').value,
      };
    });
    assert(
      afterPullStart.sf === 8 && afterPullStart.ef === 8 && afterPullStart.sfVal === "8",
      `endFrame < startFrame did not pull startFrame: ${JSON.stringify(afterPullStart)}`
    );

    await endInp.fill("999");
    await endInp.dispatchEvent("change");
    const afterClampEnd = await page.evaluate(() => {
      const m = window.__COMBAT_STUDIO__.getMotion();
      const tr = m.trails[m.trails.length - 1];
      return { ef: tr.endFrame, total: m.totalFrames };
    });
    assert(afterClampEnd.ef === afterClampEnd.total, `endFrame not clamped to totalFrames: ${JSON.stringify(afterClampEnd)}`);

    // Empty undo guard on missing bone keyframe + revision/dirty reset after undo
    await page.evaluate(() => {
      window.__COMBAT_STUDIO__.setFrame(3);
      window.__COMBAT_STUDIO__.selectBone("leftLeg", 3);
    });
    const disabledStates = await page.evaluate(() => ({
      dup: document.getElementById("btnDuplicateEvent")?.disabled,
      del: document.getElementById("btnDeleteEvent")?.disabled,
      mov: document.getElementById("btnMoveToCurrentFrame")?.disabled,
    }));
    assert(disabledStates.dup && disabledStates.del && disabledStates.mov, `Expected action buttons disabled for missing bone kf: ${JSON.stringify(disabledStates)}`);

    while (await page.evaluate(() => window.__COMBAT_STUDIO__.canUndo())) {
      await page.evaluate(() => window.__COMBAT_STUDIO__.undo());
    }
    assert((await page.evaluate(() => window.__COMBAT_STUDIO__.getState().dirty)) === false, "dirty should be false after undoing back to saved revision");

    // (d) Aggregate bone drag across another keyframe preserves distinct keyframe counts
    const dragSetup = await page.evaluate(() => {
      const m = window.__COMBAT_STUDIO__.getMotion();
      const counts = {};
      for (const [b, arr] of Object.entries(m.bones || {})) {
        counts[b] = arr.length;
      }
      const diamonds = Array.from(document.querySelectorAll('.track-lane[data-track="bones"] .track-diamond'))
        .map((el) => {
          const r = el.getBoundingClientRect();
          return { frame: Number(el.dataset.frame), x: r.left + r.width / 2, y: r.top + r.height / 2 };
        })
        .sort((a, b) => a.frame - b.frame);
      return { counts, diamonds, totalFrames: m.totalFrames };
    });
    assert(dragSetup.diamonds.length >= 3, `Need >= 3 aggregate bone diamonds for drag test, got ${dragSetup.diamonds.length}`);
    const dSrc = dragSetup.diamonds[1];
    const dCross = dragSetup.diamonds[2];
    const laneRect = await page.locator('.track-lane[data-track="bones"] .track-lane-inner').boundingBox();
    const targetX = Math.min(laneRect.x + laneRect.width - 8, dCross.x + Math.max(24, (dCross.x - dSrc.x) * 0.6));

    await page.mouse.move(dSrc.x, dSrc.y);
    await page.mouse.down();
    await page.mouse.move(dCross.x, dSrc.y, { steps: 6 });
    await page.mouse.move(targetX, dSrc.y, { steps: 6 });
    await page.mouse.up();
    await page.waitForTimeout(80);

    const afterDrag = await page.evaluate(() => {
      const m = window.__COMBAT_STUDIO__.getMotion();
      const counts = {};
      for (const [b, arr] of Object.entries(m.bones || {})) {
        counts[b] = arr.length;
      }
      return counts;
    });
    for (const [b, c] of Object.entries(dragSetup.counts)) {
      assert(afterDrag[b] === c, `Aggregate bone drag corrupted keyframe count for ${b}: before=${c}, after=${afterDrag[b]}`);
    }
    await page.evaluate(() => window.__COMBAT_STUDIO__.undo());
    assert((await page.evaluate(() => window.__COMBAT_STUDIO__.getState().dirty)) === false, "dirty should be false after undoing aggregate drag");
    console.log("[verify-studio] Patrol Round 1 checks (XSS, motion-eval parity, clamp/span, aggregate drag) passed");

    // 13. V4 AAA VFX Engine Checks (motion-eval exports, texturesLoaded, decals, meshes, bloom, afterimages)
    const v4MathOk = await page.evaluate(async () => {
      const mod = await import("/motion-eval.js");
      if (!mod.PARTICLE_ATLAS_INDEX || mod.atlasIndexForKind("pixel_skulls") !== 7) return "atlasIndexForKind skull mismatch";
      if (mod.atlasIndexForKind("pixel_arrows") !== 4) return "atlasIndexForKind arrow mismatch";
      if (mod.atlasIndexForKind("soft_glow") !== 15) return "atlasIndexForKind soft_glow mismatch";
      if (Math.abs(mod.stretchForKind("pixel_arrows") - 2.6) > 1e-5) return "stretchForKind arrow mismatch";
      if (Math.abs(mod.stretchForKind("pixel_spark") - 2.2) > 1e-5) return "stretchForKind spark mismatch";
      if (Math.abs(mod.stretchForKind("pixel_skulls") - 1.0) > 1e-5) return "stretchForKind skull mismatch";
      if (!mod.TRAIL_BANDS || mod.TRAIL_BANDS.LIGHTNING?.bandIndex !== 2) return "TRAIL_BANDS mismatch";
      if (mod.inferTrailBand({ id: "warrior_guard", job: "warrior" }, { id: "t", style: "crescent" }).name !== "ARCANE_HOLY") return "inferTrailBand warrior_guard mismatch";
      if (mod.inferTrailBand({ id: "mage_chain_lightning", job: "mage" }, { id: "bolt", style: "thrust", arcDeg: 240 }).name !== "LIGHTNING") return "inferTrailBand lightning mismatch";
      if (mod.inferTrailBand({ id: "mage_fireball", job: "mage" }, { id: "f", style: "crescent", color: "#F97316" }).name !== "FLAME") return "inferTrailBand fireball mismatch";
      if (mod.inferTrailBand({ id: "hunter_basic_1", job: "hunter" }, { id: "b", style: "crescent" }).name !== "SLASH") return "inferTrailBand basic1 mismatch";
      if (!mod.supportsAfterimage({ id: "hunter_dodge" }) || !mod.supportsAfterimage({ id: "assassin_shadow_step" })) return "supportsAfterimage true case failed";
      if (mod.supportsAfterimage({ id: "hunter_basic_1" })) return "supportsAfterimage false case failed";
      const trapDecals = mod.resolveDecalSpecs({ id: "hunter_trap", totalFrames: 40 });
      if (trapDecals.length !== 1 || trapDecals[0].anchor !== "feet") return "hunter_trap decal anchor mismatch";
      const rainDecals = mod.resolveDecalSpecs({ id: "hunter_rain", totalFrames: 46 });
      if (rainDecals.length !== 1 || rainDecals[0].tile !== mod.DECAL_TILES.CRACK_IMPACT || rainDecals[0].rgb !== 0x10b981) return "hunter_rain decal mismatch";
      const flashNone = mod.evaluateImpactFlash({ id: "hunter_basic_1", job: "hunter", trails: [], hitboxes: [], cutin: [] }, 5, false, true);
      if (flashNone.alpha !== 0) return "evaluateImpactFlash reduceMotion not zero";
      const flashHit = mod.evaluateImpactFlash({ id: "priest_smite", job: "priest", trails: [], hitboxes: [{ id: "smite", startFrame: 15, endFrame: 23, hitstopFrames: 4 }], cutin: [] }, 15, true, false);
      if (flashHit.alpha < 0.08 || flashHit.alpha > 0.18) return `evaluateImpactFlash out of range: ${flashHit.alpha}`;
      const pts = mod.computeDeterministicParticles({ id: "v4_vel", startFrame: 0, endFrame: 20, kind: "pixel_arrows", count: 6, speed: 3.0, size: 0.12, gravity: 0 }, 10, 60, [0, 1, 0]);
      if (pts.length !== 6) return "v4 particles count mismatch";
      for (const p of pts) {
        const vLen = Math.hypot(p.vx, p.vy, p.vz);
        if (p.atlasIndex !== 4 || Math.abs(p.stretch - 2.6) > 1e-5 || Math.abs(vLen - 1.0) > 1e-3) {
          return `v4 particle metadata invalid: ${JSON.stringify(p)}`;
        }
      }
      return "ok";
    });
    assert(v4MathOk === "ok", `V4 motion-eval parity failed: ${v4MathOk}`);

    await page.waitForFunction(() => window.__COMBAT_STUDIO__?.getV4Stats?.().texturesLoaded === true, { timeout: 10000 });

    const v4ProbeCases = [
      { id: "priest_smite", frame: 21, expect: (s) => s.texturesLoaded && s.decalCount > 0 && s.meshCount > 0 && s.bloomCount > 0 },
      { id: "mage_frost_nova", frame: 18, expect: (s) => s.texturesLoaded && s.decalCount > 0 && s.meshCount > 0 },
      { id: "warrior_guard", frame: 16, expect: (s) => s.texturesLoaded && s.decalCount > 0 && s.meshCount > 0 },
      { id: "mage_arcane_orb", frame: 18, expect: (s) => s.texturesLoaded && s.decalCount > 0 && s.meshCount > 0 },
      { id: "hunter_rapid", frame: 34, expect: (s) => s.texturesLoaded && s.bloomCount > 0 && s.decalCount > 0 && s.particleCount > 0 && s.trailCount > 0 },
      { id: "hunter_dodge", frame: 10, expect: (s) => s.texturesLoaded && s.afterimageCount > 0 },
      { id: "assassin_shadow_step", frame: 12, expect: (s) => s.texturesLoaded && s.afterimageCount > 0 },
      { id: "mage_chain_lightning", frame: 18, expect: (s) => s.texturesLoaded && s.trailCount > 0 && s.bloomCount > 0 && s.decalCount > 0 },
      { id: "necromancer_wraith_armor", frame: 18, expect: (s) => s.texturesLoaded && s.particleCount > 0 && s.decalCount > 0 },
    ];
    const v4Samples = {};
    for (const probe of v4ProbeCases) {
      await page.evaluate((id) => window.__COMBAT_STUDIO__.loadClip(id), probe.id);
      await page.waitForFunction((targetId) => window.__COMBAT_STUDIO__.getState().motionId === targetId, probe.id);
      await page.evaluate((f) => window.__COMBAT_STUDIO__.setFrame(f), probe.frame);
      await page.waitForTimeout(50);
      const stats = await page.evaluate(() => window.__COMBAT_STUDIO__.getV4Stats());
      v4Samples[`${probe.id}@F${probe.frame}`] = stats;
      assert(probe.expect(stats), `V4 stats check failed on ${probe.id}@F${probe.frame}: ${JSON.stringify(stats)}`);
      const canvasOk = await checkCanvasNonUniform(page);
      assert(canvasOk.ok, `V4 canvas check failed on ${probe.id}@F${probe.frame}: ${JSON.stringify(canvasOk)}`);
    }
    console.log(`[verify-studio] V4 AAA renderer checks passed: ${JSON.stringify(v4Samples)}`);

    assert(errors.length === 0, `Browser errors detected:\n${errors.join("\n")}`);

    for (const p of [shot1, shot2, shot3]) {
      const st = fs.statSync(p);
      assert(st.isFile() && st.size > 1000, `Screenshot missing or empty: ${p}`);
      console.log(`[verify-studio] Screenshot OK: ${p} (${st.size} bytes)`);
    }
    console.log("[verify-studio] ALL CHECKS PASSED");
  } finally {
    if (browser) await browser.close().catch(() => {});
    if (child && !child.killed) {
      child.kill();
    }
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
