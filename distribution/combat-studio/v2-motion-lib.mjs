import { execFileSync } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

export const REPO_ROOT = path.resolve(__dirname, "..", "..");
export const STUDIO_MOTIONS_DIR = path.join(__dirname, "motions");
export const FABRIC_MOTIONS_DIR = path.join(
  REPO_ROOT,
  "fugu-companion-client",
  "src",
  "main",
  "resources",
  "fugu-companion",
  "motions"
);
export const BASELINE_COMMIT = "b25f5172";

export const BONES = [
  "root",
  "head",
  "body",
  "rightArm",
  "rightForearm",
  "leftArm",
  "leftForearm",
  "rightLeg",
  "rightShin",
  "leftLeg",
  "leftShin",
  "weapon",
  "leftWeapon",
];

export const VALID_EASINGS = new Set([
  "linear",
  "easeInQuad",
  "easeOutQuad",
  "easeInOutCubic",
  "easeOutCubic",
  "easeInExpo",
  "easeOutExpo",
  "easeOutBack",
  "easeInOutBack",
  "step",
  "easeInCubic",
  "easeInQuart",
  "easeOutQuart",
  "easeInBack",
  "easeInOutExpo",
  "easeOutElastic",
  "snapOut",
]);

const clamp = (v, lo, hi) => Math.max(lo, Math.min(hi, v));
const round3 = (v) => {
  if (!Number.isFinite(v)) throw new Error(`Non-finite numeric value: ${v}`);
  const r = Math.round(v * 1000) / 1000;
  return Object.is(r, -0) ? 0 : r;
};
const vec3 = (arr, def = [0, 0, 0]) => {
  const src = Array.isArray(arr) ? arr : def;
  return [round3(Number(src[0] ?? def[0])), round3(Number(src[1] ?? def[1])), round3(Number(src[2] ?? def[2]))];
};
const clone = (v) => (v === undefined ? [] : JSON.parse(JSON.stringify(v)));
const isUnitScale = (s) => Math.abs(s[0] - 1) <= 1e-4 && Math.abs(s[1] - 1) <= 1e-4 && Math.abs(s[2] - 1) <= 1e-4;

export function loadV1Baseline(id) {
  const rel = `distribution/combat-studio/motions/${id}.json`;
  try {
    const raw = execFileSync("git", ["show", `${BASELINE_COMMIT}:${rel}`], {
      cwd: REPO_ROOT,
      encoding: "utf8",
      stdio: ["ignore", "pipe", "pipe"],
    });
    return JSON.parse(raw);
  } catch {
    return JSON.parse(fs.readFileSync(path.join(STUDIO_MOTIONS_DIR, `${id}.json`), "utf8"));
  }
}

export function upgradeHitboxes(baseHitboxes, hitstopFrames) {
  const list = clone(baseHitboxes || []);
  return list.map((hb, idx) => {
    let hs = hb.hitstopFrames ?? 0;
    if (typeof hitstopFrames === "function") hs = hitstopFrames(hb, idx);
    else if (Array.isArray(hitstopFrames)) hs = hitstopFrames[Math.min(idx, hitstopFrames.length - 1)];
    else if (typeof hitstopFrames === "number") hs = hitstopFrames;
    return { ...hb, hitstopFrames: Math.max(0, Math.round(hs)) };
  });
}

export function upgradeCutins(baseCutins, cameraMode) {
  const list = clone(baseCutins || []);
  return list.map((c) => ({
    id: c.id,
    startFrame: c.startFrame,
    endFrame: c.endFrame,
    title: c.title,
    subtitle: c.subtitle,
    barRatio: c.barRatio,
    accentColor: c.accentColor,
    timeScale: c.timeScale,
    cameraMode: cameraMode || c.cameraMode || "hero_closeup",
  }));
}

export function upgradeCamera(baseCamera, patch) {
  const list = clone(baseCamera || []);
  if (!patch) return list;
  if (typeof patch === "function") return list.map((c, i) => patch(c, i, list));
  if (Array.isArray(patch)) {
    return list.map((c, i) => (patch[i] ? { ...c, ...patch[i] } : c));
  }
  if (list.length === 0) return list;
  const last = list.length - 1;
  list[last] = { ...list[last], ...patch };
  return list;
}

function sanitizeBoneKeyframe(bone, frame, raw, defaultEase) {
  const obj = Array.isArray(raw)
    ? { rot: raw }
    : raw && typeof raw === "object"
      ? raw
      : {};
  const pos = vec3(obj.pos, [0, 0, 0]);
  const rot = vec3(obj.rot, [0, 0, 0]);
  const ease = obj.ease || defaultEase;
  if (!VALID_EASINGS.has(ease)) {
    throw new Error(`Invalid easing "${ease}" on bone ${bone} at frame ${frame}`);
  }

  if (bone === "rightForearm" || bone === "leftForearm") rot[0] = round3(Math.min(15, rot[0]));
  if (bone === "rightShin" || bone === "leftShin") rot[0] = round3(Math.max(-10, rot[0]));
  if (bone === "root") {
    pos[0] = round3(clamp(pos[0], -3.2, 3.2));
    pos[1] = round3(clamp(pos[1], -3.2, 3.2));
    pos[2] = round3(clamp(pos[2], -3.2, 3.2));
  }

  const kf = { frame, pos, rot, ease };
  if (obj.scale !== undefined) {
    const [lo, hi] = bone === "root" ? [0.55, 1.85] : [0.25, 3.0];
    const sc = vec3(obj.scale, [1, 1, 1]).map((v) => round3(clamp(v, lo, hi)));
    if (!isUnitScale(sc)) kf.scale = sc;
  }
  if (obj.space === "root") kf.space = "root";
  return kf;
}

export function buildMotionFromKeyframes(spec) {
  const {
    id,
    name,
    job,
    weapon,
    totalFrames,
    fps = 60,
    poses,
    trails = [],
    particles = [],
    hitboxes = [],
    camera = [],
    cutin = [],
    sounds = [],
  } = spec;

  if (!Array.isArray(poses) || poses.length === 0) {
    throw new Error(`${id}: poses must be a non-empty array`);
  }
  const sorted = [...poses].sort((a, b) => a.f - b.f);
  const keyFrames = [];
  const seenFrames = new Set();
  for (const p of sorted) {
    const f = Math.round(p.f);
    if (seenFrames.has(f)) throw new Error(`${id}: duplicate pose frame ${f}`);
    seenFrames.add(f);
    keyFrames.push(f);
  }

  const bones = {};
  for (const bone of BONES) {
    bones[bone] = sorted.map((pose, idx) => {
      const f = keyFrames[idx];
      const fallbackEase = idx === sorted.length - 1 ? "linear" : "easeInOutCubic";
      return sanitizeBoneKeyframe(bone, f, pose[bone], pose.ease || fallbackEase);
    });
  }

  // Roster safety guard: prevent any clip from combining deep root drop with steep dive/body pitch (floor-clipping)
  for (let i = 0; i < keyFrames.length; i += 1) {
    const rKf = bones.root[i];
    const bKf = bones.body[i];
    const rxMod = ((rKf.rot[0] % 360) + 360) % 360;
    const rxDist = Math.min(rxMod, 360 - rxMod);
    if (rKf.pos[1] < -0.20) {
      rKf.pos[1] = -0.18;
    }
    if (rKf.pos[1] < -0.16 && rxDist > 12) {
      const baseFlip = Math.round(rKf.rot[0] / 360) * 360;
      rKf.rot[0] = round3(baseFlip + clamp(rKf.rot[0] - baseFlip, -10, 10));
    }
    if (rKf.pos[1] < -0.14 && bKf.rot[0] > 38) {
      bKf.rot[0] = 34;
    }
    if (rKf.pos[1] < -0.14 && rKf.scale && rKf.scale[1] < 0.86) {
      rKf.scale = [round3(Math.min(1.12, rKf.scale[0])), 0.88, round3(Math.min(1.12, rKf.scale[2]))];
    }
  }

  const cleanCamera = clone(camera).map((c) => {
    const out = { ...c, ease: c.ease || "easeInOutCubic" };
    if (out.rollDelta !== undefined) {
      const r = round3(clamp(Number(out.rollDelta), -45, 45));
      if (Math.abs(r) > 1e-4) out.rollDelta = r;
      else delete out.rollDelta;
    }
    return out;
  });

  return {
    schemaVersion: 1,
    id,
    name,
    job,
    fps,
    totalFrames,
    weapon,
    keyFrames,
    bones,
    trails: clone(trails),
    particles: clone(particles),
    hitboxes: clone(hitboxes),
    camera: cleanCamera,
    cutin: clone(cutin),
    sounds: clone(sounds),
  };
}

function assertAllFinite(val, where) {
  if (typeof val === "number") {
    if (!Number.isFinite(val)) throw new Error(`Non-finite number at ${where}: ${val}`);
    return;
  }
  if (Array.isArray(val)) {
    for (let i = 0; i < val.length; i += 1) assertAllFinite(val[i], `${where}[${i}]`);
  } else if (val && typeof val === "object") {
    for (const [k, v] of Object.entries(val)) assertAllFinite(v, `${where}.${k}`);
  }
}

export function validateClip(clip) {
  const id = clip?.id || "<unknown>";
  const fail = (msg) => { throw new Error(`validateClip(${id}): ${msg}`); };
  if (!clip || typeof clip !== "object") fail("clip must be an object");
  if (clip.schemaVersion !== 1) fail(`schemaVersion must be 1, got ${clip.schemaVersion}`);
  if (typeof clip.id !== "string" || !/^[a-z0-9_-]{1,48}$/.test(clip.id)) fail(`invalid id`);
  if (clip.fps !== 60) fail(`fps must be 60, got ${clip.fps}`);
  if (!Number.isInteger(clip.totalFrames) || clip.totalFrames <= 0) fail(`invalid totalFrames`);
  assertAllFinite(clip, id);

  if (!Array.isArray(clip.keyFrames) || clip.keyFrames.length < 14) {
    fail(`keyFrames must have >= 14 entries, got ${clip.keyFrames?.length}`);
  }
  for (let i = 0; i < clip.keyFrames.length; i += 1) {
    const f = clip.keyFrames[i];
    if (!Number.isInteger(f) || f < 0 || f > clip.totalFrames) fail(`keyFrame out of range: ${f}`);
    if (i > 0 && f <= clip.keyFrames[i - 1]) fail(`keyFrames not strictly ascending at ${f}`);
  }

  for (const bone of BONES) {
    const track = clip.bones?.[bone];
    if (!Array.isArray(track) || track.length < 14) {
      fail(`bone "${bone}" must have >= 14 keyframes, got ${track?.length}`);
    }
    let prev = -1;
    for (const kf of track) {
      if (kf.frame < 0 || kf.frame > clip.totalFrames || kf.frame <= prev) {
        fail(`${bone} frame order/range invalid: ${kf.frame}`);
      }
      prev = kf.frame;
      if (!VALID_EASINGS.has(kf.ease)) fail(`${bone}@F${kf.frame} invalid ease: ${kf.ease}`);
      if (!Array.isArray(kf.pos) || kf.pos.length !== 3) fail(`${bone}@F${kf.frame} bad pos`);
      if (!Array.isArray(kf.rot) || kf.rot.length !== 3) fail(`${bone}@F${kf.frame} bad rot`);
      if ((bone === "rightForearm" || bone === "leftForearm") && kf.rot[0] > 15) {
        fail(`${bone}@F${kf.frame} elbow rot.x=${kf.rot[0]} > 15`);
      }
      if ((bone === "rightShin" || bone === "leftShin") && kf.rot[0] < -10) {
        fail(`${bone}@F${kf.frame} knee rot.x=${kf.rot[0]} < -10`);
      }
      if (bone === "root" && kf.pos.some((v) => v < -3.2 || v > 3.2)) {
        fail(`root@F${kf.frame} pos out of [-3.2, 3.2]: ${kf.pos}`);
      }
      if (bone === "root") {
        const rxMod = ((kf.rot[0] % 360) + 360) % 360;
        const rxDist = Math.min(rxMod, 360 - rxMod);
        if (kf.pos[1] < -0.22 && rxDist > 12) {
          fail(`root@F${kf.frame} floor-clipping risk: pos.y=${kf.pos[1]} with rot.x=${kf.rot[0]}`);
        }
      }
      if (kf.scale !== undefined) {
        const [lo, hi] = bone === "root" ? [0.55, 1.85] : [0.25, 3.0];
        if (!Array.isArray(kf.scale) || kf.scale.length !== 3 || kf.scale.some((v) => v < lo || v > hi)) {
          fail(`${bone}@F${kf.frame} scale out of [${lo}, ${hi}]: ${kf.scale}`);
        }
      }
      if (kf.space !== undefined && kf.space !== "hand" && kf.space !== "root") {
        fail(`${bone}@F${kf.frame} invalid space: ${kf.space}`);
      }
    }
  }

  for (const cam of clip.camera || []) {
    if (!VALID_EASINGS.has(cam.ease || "easeInOutCubic")) fail(`camera ${cam.id} invalid ease`);
    if (cam.rollDelta !== undefined && (cam.rollDelta < -45 || cam.rollDelta > 45)) {
      fail(`camera ${cam.id} rollDelta out of [-45, 45]: ${cam.rollDelta}`);
    }
  }
  return true;
}

const sha256 = (buf) => crypto.createHash("sha256").update(buf).digest("hex");
const nonZero3 = (v) => Math.abs(v[0]) > 1e-4 || Math.abs(v[1]) > 1e-4 || Math.abs(v[2]) > 1e-4;

export function writeAndSyncClips(clips) {
  fs.mkdirSync(STUDIO_MOTIONS_DIR, { recursive: true });
  fs.mkdirSync(FABRIC_MOTIONS_DIR, { recursive: true });

  const hashes = {};
  const kfCounts = [];
  const feat = {
    rootMove: 0,
    rootSpinFlip: 0,
    rootScale: 0,
    elbows: 0,
    knees: 0,
    weaponScale: 0,
    leftWeapon: 0,
    detachWeapon: 0,
    cameraRoll: 0,
    cutinMode: 0,
    maxHitstop: 0,
  };

  for (const clip of clips) {
    validateClip(clip);
    const json = JSON.stringify(clip, null, 2) + "\n";
    const studioPath = path.join(STUDIO_MOTIONS_DIR, `${clip.id}.json`);
    const fabricPath = path.join(FABRIC_MOTIONS_DIR, `${clip.id}.json`);
    fs.writeFileSync(studioPath, json, "utf8");
    fs.writeFileSync(fabricPath, json, "utf8");

    const hStudio = sha256(fs.readFileSync(studioPath));
    const hFabric = sha256(fs.readFileSync(fabricPath));
    if (hStudio !== hFabric) {
      throw new Error(`SHA-256 mismatch for ${clip.id}: studio=${hStudio} fabric=${hFabric}`);
    }
    hashes[clip.id] = hStudio;
    kfCounts.push(clip.keyFrames.length);

    const b = clip.bones;
    if (b.root.some((k) => nonZero3(k.pos))) feat.rootMove += 1;
    if (b.root.some((k) => Math.abs(k.rot[0]) >= 90 || Math.abs(k.rot[1]) >= 90)) feat.rootSpinFlip += 1;
    if (b.root.some((k) => k.scale)) feat.rootScale += 1;
    if (b.rightForearm.some((k) => k.rot[0] < -10) || b.leftForearm.some((k) => k.rot[0] < -10)) feat.elbows += 1;
    if (b.rightShin.some((k) => k.rot[0] > 10) || b.leftShin.some((k) => k.rot[0] > 10)) feat.knees += 1;
    if (b.weapon.some((k) => k.scale)) feat.weaponScale += 1;
    if (b.leftWeapon.some((k) => nonZero3(k.pos) || nonZero3(k.rot) || k.scale)) feat.leftWeapon += 1;
    if (b.weapon.some((k) => k.space === "root") || b.leftWeapon.some((k) => k.space === "root")) feat.detachWeapon += 1;
    if ((clip.camera || []).some((c) => Math.abs(c.rollDelta || 0) > 1e-4)) feat.cameraRoll += 1;
    if ((clip.cutin || []).some((c) => Boolean(c.cameraMode))) feat.cutinMode += 1;
    for (const hb of clip.hitboxes || []) feat.maxHitstop = Math.max(feat.maxHitstop, hb.hitstopFrames || 0);
  }

  const minKf = Math.min(...kfCounts);
  const maxKf = Math.max(...kfCounts);
  const avgKf = round3(kfCounts.reduce((a, b) => a + b, 0) / kfCounts.length);
  const manifestHash = sha256(
    Buffer.from(Object.keys(hashes).sort().map((k) => `${k}:${hashes[k]}`).join("\n"))
  );
  console.log(
    `[v2-motion] Synced ${clips.length}/${clips.length} clips (SHA-256 100% parity) | ` +
    `KF min/max/avg=${minKf}/${maxKf}/${avgKf} | manifest=${manifestHash.slice(0, 16)}\n` +
    `[v2-motion] Features: rootMove=${feat.rootMove}, spinFlip=${feat.rootSpinFlip}, rootScale=${feat.rootScale}, ` +
    `elbows=${feat.elbows}, knees=${feat.knees}, weaponScale=${feat.weaponScale}, leftWeapon=${feat.leftWeapon}, ` +
    `detach=${feat.detachWeapon}, camRoll=${feat.cameraRoll}, cutinMode=${feat.cutinMode}, maxHitstop=${feat.maxHitstop}F`
  );
  return { count: clips.length, minKf, maxKf, avgKf, hashes, features: feat, manifestHash };
}
