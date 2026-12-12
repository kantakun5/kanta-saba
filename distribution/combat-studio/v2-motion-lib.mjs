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

const DEG2RAD = Math.PI / 180;
const ROOT_ROTATION_PIVOT_Y = 0.90;

const HEAVY_MELEE_SUFFIXES = new Set([
  "heavy",
  "heavy_combo",
  "slam",
  "cleave",
  "plunge",
  "ult",
  "ult_evolved",
  "basic_3",
  "dash_attack",
  "charge",
  "whirlwind",
  "warcry",
]);

const WARRIOR_HEAVY_STANCE_SUFFIXES = new Set([
  "heavy",
  "heavy_combo",
  "plunge",
  "slam",
  "cleave",
  "ult",
  "ult_evolved",
  "basic_3",
  "dash_attack",
  "whirlwind",
  "charge",
  "warcry",
]);

const WARRIOR_MID_STANCE_SUFFIXES = new Set(["basic_1", "basic_2", "counter", "guard"]);
const OTHER_HEAVY_STANCE_SUFFIXES = new Set([
  "heavy",
  "heavy_combo",
  "ult",
  "ult_evolved",
  "plunge",
  "dash_attack",
]);
const AGILE_MELEE_STANCE_SUFFIXES = new Set([
  "basic_1",
  "basic_2",
  "basic_3",
  "dodge",
  "just_dodge",
  "backstep",
  "flurry",
  "cull",
  "shadow_step",
  "shuriken",
  "smoke",
  "venom",
  "detonate",
  "blast",
  "rapid",
  "smite",
  "lance",
  "frost_scythe",
]);

const TRAIL_LIGHT_SUFFIXES = new Set([
  "basic_1",
  "basic_2",
  "basic_3",
  "dodge",
  "just_dodge",
  "backstep",
  "counter",
  "guard",
  "flurry",
  "shuriken",
  "rapid",
]);
const TRAIL_HEAVY_SUFFIXES = new Set([
  "heavy",
  "heavy_combo",
  "cleave",
  "dash_attack",
  "charge",
  "slam",
  "whirlwind",
  "blast",
  "cull",
  "frost_scythe",
  "smite",
  "warcry",
]);
const TRAIL_APEX_SUFFIXES = new Set(["plunge", "ult", "ult_evolved"]);

const GROUNDED_COMBAT_CLIP_IDS = new Set([
  "hunter_blast",
  "hunter_rapid",
  "hunter_mark",
  "hunter_trap",
  "priest_bloom",
  "priest_heal",
  "priest_blessing",
  "priest_purify",
  "priest_aegis",
  "mage_frost_nova",
  "mage_sanctuary",
  "mage_arcane_orb",
  "mage_chain_lightning",
  "mage_fireball",
  "necromancer_bone_prison",
  "necromancer_curse",
  "necromancer_drain",
  "necromancer_summon",
  "warrior_guard",
  "warrior_warcry",
]);

const SYMMETRIC_POWER_SQUAT_SUFFIXES = new Set([
  "warcry",
  "guard",
  "frost_nova",
  "bloom",
  "blessing",
  "heal",
  "purify",
  "aegis",
  "sanctuary",
]);

const HEAVY_SLAM_TORSO_IDS = new Set([
  "warrior_heavy",
  "warrior_heavy_combo",
  "warrior_plunge",
  "warrior_slam",
  "warrior_ult",
  "warrior_ult_evolved",
  "warrior_basic_3",
  "priest_plunge",
  "priest_smite",
  "priest_heavy",
  "priest_heavy_combo",
  "priest_basic_3",
  "priest_ult",
  "priest_ult_evolved",
  "necromancer_plunge",
  "necromancer_heavy",
  "necromancer_heavy_combo",
  "necromancer_basic_3",
  "necromancer_ult",
  "necromancer_ult_evolved",
  "assassin_plunge",
  "assassin_ult",
  "assassin_ult_evolved",
  "mage_plunge",
  "mage_ult",
  "mage_ult_evolved",
  "hunter_plunge",
  "hunter_ult",
  "hunter_ult_evolved",
]);

const MELEE_LUNGE_TORSO_IDS = new Set([
  "assassin_flurry",
  "assassin_heavy",
  "assassin_heavy_combo",
  "assassin_cull",
  "assassin_basic_1",
  "assassin_basic_2",
  "assassin_basic_3",
  "assassin_dash_attack",
  "assassin_shadow_step",
  "assassin_smoke",
  "assassin_venom",
  "assassin_detonate",
  "assassin_dodge",
  "assassin_just_dodge",
  "necromancer_bone_prison",
  "necromancer_dash_attack",
  "necromancer_frost_scythe",
  "necromancer_corpse_burst",
  "warrior_charge",
  "warrior_dash_attack",
  "warrior_counter",
  "warrior_dodge",
  "warrior_just_dodge",
  "priest_dash_attack",
  "priest_lance",
  "hunter_heavy",
  "hunter_heavy_combo",
  "hunter_dash_attack",
]);

const HAND_PARENTED_LEFT_WEAPON_ANGLES = {
  mage_frost_nova: [12, -14, 8],
  necromancer_bone_prison: [10, -10, 6],
  priest_bloom: [8, -18, 8],
};

const clamp = (v, lo, hi) => Math.max(lo, Math.min(hi, v));
const finite = (v, fallback = 0) => {
  const n = Number(v);
  return Number.isFinite(n) ? n : fallback;
};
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

function angleDistFromZero(deg) {
  const mod = ((deg % 360) + 360) % 360;
  return Math.min(mod, 360 - mod);
}

function rotateYxz(x, y, z, rotDeg) {
  const fx = finite(x, 0);
  const fy = finite(y, 0);
  const fz = finite(z, 0);
  const rx = finite(rotDeg?.[0], 0) * DEG2RAD;
  const ry = finite(rotDeg?.[1], 0) * DEG2RAD;
  const rz = finite(rotDeg?.[2], 0) * DEG2RAD;

  const cz = Math.cos(rz);
  const sz = Math.sin(rz);
  const x1 = fx * cz - fy * sz;
  const y1 = fx * sz + fy * cz;
  const z1 = fz;

  const cx = Math.cos(rx);
  const sx = Math.sin(rx);
  const x2 = x1;
  const y2 = y1 * cx - z1 * sx;
  const z2 = y1 * sx + z1 * cx;

  const cy = Math.cos(ry);
  const sy = Math.sin(ry);
  const x3 = x2 * cy + z2 * sy;
  const y3 = y2;
  const z3 = -x2 * sy + z2 * cy;
  return [x3, y3, z3];
}

function applyRootTransformYxz(rootPos, rootRot, rootScale, x, y, z) {
  const rpx = finite(rootPos?.[0], 0);
  const rpy = finite(rootPos?.[1], 0);
  const rpz = finite(rootPos?.[2], 0);
  const sx = clamp(finite(rootScale?.[0], 1), 0.55, 1.85);
  const sy = clamp(finite(rootScale?.[1], 1), 0.55, 1.85);
  const sz = clamp(finite(rootScale?.[2], 1), 0.55, 1.85);
  const fx = finite(x, 0);
  const fy = finite(y, 0);
  const fz = finite(z, 0);
  const rot = rotateYxz(fx * sx, (fy - ROOT_ROTATION_PIVOT_Y) * sy, fz * sz, rootRot);
  return [rpx + rot[0], ROOT_ROTATION_PIVOT_Y + rpy + rot[1], rpz + rot[2]];
}

export function computeFootWorldYxz(
  rootPos,
  rootRot,
  rootScale,
  hipX,
  legPos,
  legRot,
  shinPos,
  shinRot
) {
  const hx = finite(hipX, 0);
  const lpx = finite(legPos?.[0], 0);
  const lpy = finite(legPos?.[1], 0);
  const lpz = finite(legPos?.[2], 0);
  const spx = finite(shinPos?.[0], 0);
  const spy = finite(shinPos?.[1], 0);
  const spz = finite(shinPos?.[2], 0);

  const inShin = rotateYxz(0, -0.375, 0, shinRot);
  const kneeInThigh = rotateYxz(spx, -0.375 + spy, spz, legRot);
  const footInThigh = rotateYxz(
    spx + inShin[0],
    -0.375 + spy + inShin[1],
    spz + inShin[2],
    legRot
  );

  const knee = applyRootTransformYxz(
    rootPos,
    rootRot,
    rootScale,
    hx + lpx + kneeInThigh[0],
    0.75 + lpy + kneeInThigh[1],
    lpz + kneeInThigh[2]
  );
  const foot = applyRootTransformYxz(
    rootPos,
    rootRot,
    rootScale,
    hx + lpx + footInThigh[0],
    0.75 + lpy + footInThigh[1],
    lpz + footInThigh[2]
  );
  return { knee, foot };
}

function getClipSuffix(id, job) {
  const jobLower = String(job || "").toLowerCase();
  if (jobLower && typeof id === "string" && id.startsWith(`${jobLower}_`)) {
    return id.slice(jobLower.length + 1);
  }
  return String(id || "");
}

function getStanceTierMultiplier(jobLower, suffix) {
  if (jobLower === "warrior") {
    if (WARRIOR_HEAVY_STANCE_SUFFIXES.has(suffix)) return 1.0;
    if (WARRIOR_MID_STANCE_SUFFIXES.has(suffix)) return 0.95;
    return 0.90;
  }
  if (OTHER_HEAVY_STANCE_SUFFIXES.has(suffix)) return 0.95;
  if (AGILE_MELEE_STANCE_SUFFIXES.has(suffix)) return 0.92;
  return 0.88;
}

function getGroundedTorsoPitchBounds(id) {
  if (HEAVY_SLAM_TORSO_IDS.has(id)) return [-16, 34];
  if (MELEE_LUNGE_TORSO_IDS.has(id)) return [-14, 28];
  return [-14, 20];
}

function applyShowcaseWeaponAndHandPolish(bones, keyFrames, id) {
  const n = keyFrames.length;
  if (n < 3) return;

  const handBaseAngle = HAND_PARENTED_LEFT_WEAPON_ANGLES[id];
  if (handBaseAngle) {
    const f0 = keyFrames[0];
    const fEnd = keyFrames[n - 1];
    const startSpan = Math.max(1, keyFrames[Math.min(2, n - 1)] - f0);
    const endSpan = Math.max(1, fEnd - keyFrames[Math.max(0, n - 3)]);
    for (let i = 0; i < n; i += 1) {
      const lwKf = bones.leftWeapon[i];
      delete lwKf.space;
      delete lwKf.scale;
      lwKf.pos = [0, 0, 0];
      if (i === 0 || i === n - 1) {
        lwKf.rot = [0, 0, 0];
        continue;
      }
      const f = keyFrames[i];
      const env = Math.min(
        clamp((f - f0) / startSpan, 0, 1),
        clamp((fEnd - f) / endSpan, 0, 1)
      );
      lwKf.rot = [
        round3(handBaseAngle[0] * env),
        round3(handBaseAngle[1] * env),
        round3(handBaseAngle[2] * env),
      ];
    }
  }

  if (id === "warrior_basic_1") {
    // Broad camera-plane greatsword cleave sweep across F11..F20 (unmistakable full blade silhouette at F14)
    const cleaveOverrides = {
      11: { rArm: [-92, 16, -24], rFA: [-30, 4, -2], weapon: [44, -24, -44] },
      12: { rArm: [-80, 26, -30], rFA: [-24, 6, -4], weapon: [58, -36, -64] },
      14: { rArm: [-74, 32, -32], rFA: [-22, 6, -4], weapon: [64, -40, -72] },
      16: { rArm: [-70, 34, -34], rFA: [-24, 6, -4], weapon: [66, -40, -70] },
      18: { rArm: [-66, 34, -32], rFA: [-28, 6, -4], weapon: [60, -34, -58] },
      20: { rArm: [-54, 32, -28], rFA: [-38, 4, -2], weapon: [50, -24, -38] },
    };
    for (let i = 0; i < n; i += 1) {
      const ov = cleaveOverrides[keyFrames[i]];
      if (ov) {
        bones.rightArm[i].rot = [...ov.rArm];
        bones.rightForearm[i].rot = [...ov.rFA];
        bones.weapon[i].rot = [...ov.weapon];
      }
    }
  }

  if (id === "warrior_heavy") {
    // Elevated two-handed hilt & ~58-60 deg downward crater-drive blade silhouette cleanly above debris rim at F19
    const slamOverrides = {
      17: {
        body: [24, 12, 5],
        rArm: [-105, 20, -12],
        rFA: [-22, 4, -2],
        lArm: [-106, -42, -20],
        lFA: [-20, -4, 2],
        weapon: [162, 14, 12],
      },
      19: {
        body: [26, 14, 6],
        rArm: [-101, 22, -12],
        rFA: [-24, 4, -2],
        lArm: [-103, -46, -24],
        lFA: [-18, -4, 2],
        weapon: [164, 16, 12],
      },
      21: {
        body: [26, 14, 6],
        rArm: [-100, 22, -12],
        rFA: [-26, 4, -2],
        lArm: [-102, -44, -22],
        lFA: [-20, -4, 2],
        weapon: [162, 14, 10],
      },
      23: {
        body: [24, 12, 5],
        rArm: [-94, 20, -12],
        rFA: [-30, 4, -2],
        lArm: [-96, -38, -16],
        lFA: [-24, -4, 2],
        weapon: [150, 10, 6],
      },
      25: {
        body: [20, 12, 4],
        rArm: [-68, 16, -12],
        rFA: [-38, 4, 0],
        lArm: [-60, -22, 4],
        lFA: [-34, -4, 0],
        weapon: [104, 0, -2],
      },
    };
    for (let i = 0; i < n; i += 1) {
      const ov = slamOverrides[keyFrames[i]];
      if (ov) {
        bones.body[i].rot = [...ov.body];
        bones.rightArm[i].rot = [...ov.rArm];
        bones.rightForearm[i].rot = [...ov.rFA];
        bones.leftArm[i].rot = [...ov.lArm];
        bones.leftForearm[i].rot = [...ov.lFA];
        bones.weapon[i].rot = [...ov.weapon];
      }
    }
  }

  if (id === "assassin_flurry") {
    // Pull back -0.34m on peak finisher frames (F22..F38, feathered at F18..22 and F38..42)
    // for clean helmet-to-spark breathing room
    for (let i = 0; i < n; i += 1) {
      const f = keyFrames[i];
      let w = 0;
      if (f >= 22 && f <= 38) {
        w = 1;
      } else if (f > 18 && f < 22) {
        w = (f - 18) / 4;
      } else if (f > 38 && f < 42) {
        w = (42 - f) / 4;
      }
      if (w > 0) {
        bones.root[i].pos[2] = round3(clamp(bones.root[i].pos[2] - 0.34 * w, -3.2, 3.2));
      }
    }
  }

  if (id === "hunter_blast") {
    const recoilOverrides = {
      16: {
        body: [-12, 8, 2],
        head: [6, -8, -1],
        rArm: [-80, -18, 6],
        rFA: [-20, 0, 0],
        lArm: [-78, -24, 10],
        lFA: [-22, 0, 0],
        weapon: [92, 0, 0],
      },
      18: {
        body: [-14, 14, 4],
        head: [8, -14, -2],
        rArm: [-76, -24, 4],
        rFA: [-18, 0, 0],
        lArm: [-76, -28, 12],
        lFA: [-18, 0, 0],
        weapon: [96, 0, 0],
      },
      20: {
        body: [-14, 16, 4],
        head: [8, -16, -2],
        rArm: [-74, -24, 4],
        rFA: [-16, 0, 0],
        lArm: [-74, -28, 12],
        lFA: [-16, 0, 0],
        weapon: [98, 0, 0],
      },
      22: {
        body: [-13, 14, 4],
        head: [7, -14, -2],
        rArm: [-78, -22, 4],
        rFA: [-20, 0, 0],
        lArm: [-78, -26, 10],
        lFA: [-20, 0, 0],
        weapon: [94, 0, 0],
      },
      24: {
        body: [10, 12, 4],
        head: [4, -10, 0],
        rArm: [-82, -14, 4],
        rFA: [-30, 0, 0],
        lArm: [-80, -16, 8],
        lFA: [-28, 0, 0],
        weapon: [64, 0, 0],
      },
    };
    for (let i = 0; i < n; i += 1) {
      const f = keyFrames[i];
      const ov = recoilOverrides[f];
      if (ov) {
        bones.body[i].rot = [...ov.body];
        bones.head[i].rot = [...ov.head];
        bones.rightArm[i].rot = [...ov.rArm];
        bones.rightForearm[i].rot = [...ov.rFA];
        bones.leftArm[i].rot = [...ov.lArm];
        bones.leftForearm[i].rot = [...ov.lFA];
        bones.weapon[i].rot = [...ov.weapon];
      } else if (f === 26) {
        bones.weapon[i].rot[0] = 34;
      }
    }
  }
}

function normalizeHonestScales(bones, isHeavyMelee) {
  for (const weaponBone of ["weapon", "leftWeapon"]) {
    const track = bones[weaponBone];
    for (const kf of track) {
      if (!kf.scale) continue;
      const s = kf.scale;
      let next;
      if (kf.space === "root") {
        next = [
          round3(clamp(1 + (s[0] - 1) * 0.26, 0.92, 1.18)),
          round3(clamp(1 + (s[1] - 1) * 0.26, 0.92, 1.22)),
          round3(clamp(1 + (s[2] - 1) * 0.26, 0.92, 1.18)),
        ];
      } else if (isHeavyMelee) {
        next = [
          round3(clamp(1 + (s[0] - 1) * 0.15, 0.97, 1.08)),
          round3(clamp(1 + (s[1] - 1) * 0.15, 0.97, 1.14)),
          round3(clamp(1 + (s[2] - 1) * 0.15, 0.97, 1.08)),
        ];
      } else {
        next = [
          round3(clamp(1 + (s[0] - 1) * 0.09, 0.98, 1.04)),
          round3(clamp(1 + (s[1] - 1) * 0.09, 0.98, 1.07)),
          round3(clamp(1 + (s[2] - 1) * 0.09, 0.98, 1.04)),
        ];
      }
      if (isUnitScale(next)) delete kf.scale;
      else kf.scale = next;
    }
  }

  for (const kf of bones.root) {
    if (!kf.scale) continue;
    const s = kf.scale;
    const next = [
      round3(clamp(1 + (s[0] - 1) * 0.28, 0.93, 1.07)),
      round3(clamp(1 + (s[1] - 1) * 0.28, 0.93, 1.07)),
      round3(clamp(1 + (s[2] - 1) * 0.28, 0.93, 1.07)),
    ];
    if (isUnitScale(next)) delete kf.scale;
    else kf.scale = next;
  }
}

function blendTurnout(origY, targetY) {
  if (origY * targetY > 0) {
    return origY * 0.25 + targetY * 0.75;
  }
  return targetY;
}

function applyGroundedMartialArtsStance(bones, keyFrames, id, job, suffix) {
  const n = keyFrames.length;
  if (n < 3) return;

  const jobLower = String(job || "").toLowerCase();
  const tierMul = getStanceTierMultiplier(jobLower, suffix);
  const isForcedGrounded = GROUNDED_COMBAT_CLIP_IDS.has(id);
  const [minBodyX, maxBodyX] = getGroundedTorsoPitchBounds(id);

  const rawCommit = new Array(n).fill(0);
  for (let i = 0; i < n; i += 1) {
    const rKf = bones.root[i];
    const bKf = bones.body[i];
    const raKf = bones.rightArm[i];
    const laKf = bones.leftArm[i];
    const rlKf = bones.rightLeg[i];
    const llKf = bones.leftLeg[i];
    const torsoTwist = Math.abs(bKf.rot[1]) / 45;
    const torsoLean = Math.abs(bKf.rot[0]) / 24;
    const armReach =
      (Math.abs(raKf.rot[0]) + Math.abs(raKf.rot[1]) + Math.abs(laKf.rot[0]) + Math.abs(laKf.rot[1]) * 0.5) / 180;
    const stride = Math.hypot(rKf.pos[0], rKf.pos[2]) / 0.65;
    const legActivity = (Math.abs(rlKf.rot[0]) + Math.abs(llKf.rot[0])) / 60;
    rawCommit[i] = clamp(
      0.26 * torsoTwist + 0.20 * torsoLean + 0.34 * armReach + 0.22 * stride + 0.20 * legActivity,
      0,
      1
    );
  }

  const startSpan = Math.max(1, keyFrames[Math.min(2, n - 1)] - keyFrames[0]);
  const endSpan = Math.max(1, keyFrames[n - 1] - keyFrames[Math.max(0, n - 3)]);
  const commit = new Array(n).fill(0);
  for (let i = 0; i < n; i += 1) {
    if (i === 0 || i === n - 1) {
      commit[i] = 0;
      continue;
    }
    const prev = rawCommit[i - 1];
    const cur = rawCommit[i];
    const next = rawCommit[i + 1];
    const smoothed = 0.2 * prev + 0.6 * cur + 0.2 * next;
    const startEnv = clamp((keyFrames[i] - keyFrames[0]) / startSpan, 0, 1);
    const endEnv = clamp((keyFrames[n - 1] - keyFrames[i]) / endSpan, 0, 1);
    commit[i] = smoothed * Math.min(startEnv, endEnv);
  }

  for (let i = 1; i < n - 1; i += 1) {
    const rKf = bones.root[i];
    const bKf = bones.body[i];
    const hKf = bones.head[i];
    const rlKf = bones.rightLeg[i];
    const rsKf = bones.rightShin[i];
    const llKf = bones.leftLeg[i];
    const lsKf = bones.leftShin[i];

    const rxDist = angleDistFromZero(rKf.rot[0]);
    const rzDist = angleDistFromZero(rKf.rot[2]);
    // Grounded combat skills stay firmly planted; truly aerial flips/jumps separate legs dynamically
    const isAirborne =
      !isForcedGrounded &&
      (rKf.pos[1] > 0.30 ||
        rxDist > 45 ||
        rzDist > 45 ||
        (rKf.pos[1] > -0.10 && (rxDist > 22 || rzDist > 22)));

    if (isAirborne) {
      rlKf.rot[2] = round3(Math.min(-14, rlKf.rot[2] > 0 ? -Math.max(14, rlKf.rot[2]) : rlKf.rot[2]));
      llKf.rot[2] = round3(Math.max(14, llKf.rot[2] < 0 ? Math.max(14, -llKf.rot[2]) : llKf.rot[2]));
      const legDiff = rlKf.rot[0] - llKf.rot[0];
      if (Math.abs(legDiff) < 25) {
        const halfGap = (25 - Math.abs(legDiff)) * 0.5;
        if (legDiff <= 0) {
          rlKf.rot[0] = round3(rlKf.rot[0] - halfGap);
          llKf.rot[0] = round3(llKf.rot[0] + halfGap);
        } else {
          rlKf.rot[0] = round3(rlKf.rot[0] + halfGap);
          llKf.rot[0] = round3(llKf.rot[0] - halfGap);
        }
      }
      continue;
    }

    // Grounded posture control: level planted hips + archetype-clamped athletic torso + level gaze
    const baseFlipX = Math.round(rKf.rot[0] / 360) * 360;
    const minRootX = id === "hunter_blast" ? -5 : -4;
    rKf.rot[0] = round3(baseFlipX + clamp((rKf.rot[0] - baseFlipX) * 0.25, minRootX, 1));
    const baseRollZ = Math.round(rKf.rot[2] / 360) * 360;
    rKf.rot[2] = round3(baseRollZ + clamp((rKf.rot[2] - baseRollZ) * 0.25, -1.5, 1.5));

    bKf.rot[0] = round3(clamp(bKf.rot[0], minBodyX, maxBodyX));
    bKf.rot[1] = round3(clamp(bKf.rot[1], -54, 54));
    bKf.rot[2] = round3(clamp(bKf.rot[2], -12, 12));

    hKf.rot[2] = round3(clamp(hKf.rot[2], -8, 8));
    const maxHeadPitch = Math.max(-4, 28 - Math.max(0, bKf.rot[0]));
    hKf.rot[0] = round3(clamp(hKf.rot[0], -18, Math.min(14, maxHeadPitch)));

    const zeroRootPos = [rKf.pos[0], 0, rKf.pos[2]];
    const c = commit[i];
    if (c <= 0.05) {
      if (rlKf.rot[2] > 0) rlKf.rot[2] = round3(-rlKf.rot[2]);
      if (llKf.rot[2] < 0) llKf.rot[2] = round3(-llKf.rot[2]);
      if (isForcedGrounded || rKf.pos[1] > 0.02) {
        const rFoot = computeFootWorldYxz(
          zeroRootPos, rKf.rot, rKf.scale, -0.125,
          rlKf.pos, rlKf.rot, rsKf.pos, rsKf.rot
        );
        const lFoot = computeFootWorldYxz(
          zeroRootPos, rKf.rot, rKf.scale, 0.125,
          llKf.pos, llKf.rot, lsKf.pos, lsKf.rot
        );
        rKf.pos[1] = round3(clamp(-Math.min(rFoot.foot[1], lFoot.foot[1]), -0.275, 0.02));
      }
      continue;
    }

    const origRX = rlKf.rot[0];
    const origLX = llKf.rot[0];
    const origRY = rlKf.rot[1];
    const origLY = llKf.rot[1];
    const origRZ = rlKf.rot[2];
    const origLZ = llKf.rot[2];

    const bothForward = origRX <= -10 && origLX <= -10;
    const nearSymmetric = Math.abs(origRX - origLX) < 18;
    const forceSymmetric = SYMMETRIC_POWER_SQUAT_SUFFIXES.has(suffix);
    const isSymSquat = (bothForward || nearSymmetric || forceSymmetric) && id !== "hunter_blast";

    if (isSymSquat) {
      const symSplay = clamp((13 + 17 * c) * tierMul, 10, 30);
      const symTurnout = clamp((10 + 16 * c) * tierMul, 8, 26);
      const rSplay = -Math.min(30, Math.max(Math.abs(origRZ) * 0.5, symSplay));
      const lSplay = Math.min(30, Math.max(Math.abs(origLZ) * 0.5, symSplay));
      const rTurnY = blendTurnout(origRY, -symTurnout);
      const lTurnY = blendTurnout(origLY, symTurnout);

      const baseThigh = -clamp((22 + 28 * c) * tierMul, 18, 48);
      const asym = clamp((origRX - origLX) * 0.18, -3, 3);
      const shinMin = c >= 0.45 ? 38 : 20;
      let rThighX = clamp(baseThigh + asym * 0.5, -48, -14);
      let lThighX = clamp(baseThigh - asym * 0.5, -48, -14);
      let rShinX = clamp(Math.abs(rThighX) * 1.04, shinMin, 54);
      let lShinX = clamp(Math.abs(lThighX) * 1.04, shinMin, 54);

      rlKf.rot = [round3(rThighX), round3(rTurnY), round3(rSplay)];
      rsKf.rot = [round3(rShinX), round3(rsKf.rot[1]), round3(rsKf.rot[2])];
      llKf.rot = [round3(lThighX), round3(lTurnY), round3(lSplay)];
      lsKf.rot = [round3(lShinX), round3(lsKf.rot[1]), round3(lsKf.rot[2])];

      for (let iter = 0; iter < 8; iter += 1) {
        const rW = computeFootWorldYxz(
          zeroRootPos, rKf.rot, rKf.scale, -0.125,
          rlKf.pos, rlKf.rot, rsKf.pos, rsKf.rot
        );
        const lW = computeFootWorldYxz(
          zeroRootPos, rKf.rot, rKf.scale, 0.125,
          llKf.pos, llKf.rot, lsKf.pos, lsKf.rot
        );
        const diff = rW.foot[1] - lW.foot[1];
        if (Math.abs(diff) <= 0.008) break;
        const delta = clamp(diff * 85, -5, 5);
        rThighX = clamp(rThighX + delta, -52, -12);
        lThighX = clamp(lThighX - delta, -52, -12);
        rShinX = clamp(Math.abs(rThighX) * 1.04, shinMin, 54);
        lShinX = clamp(Math.abs(lThighX) * 1.04, shinMin, 54);
        rlKf.rot[0] = round3(rThighX);
        rsKf.rot[0] = round3(rShinX);
        llKf.rot[0] = round3(lThighX);
        lsKf.rot[0] = round3(lShinX);
      }
    } else {
      // Orthodox left-lead deep wide lunge: left leg plants boldly forward-outward (+X,+Z),
      // right leg braces far back-left (-X,-Z) into open dirt perpendicular to the 3/4 camera ray
      const frontLeg = llKf;
      const frontShin = lsKf;
      const backLeg = rlKf;
      const backShin = rsKf;
      const frontHipX = 0.125;
      const backHipX = -0.125;
      const frontSign = 1;
      const backSign = -1;
      const frontOrigY = origLY;
      const backOrigY = origRY;
      const frontOrigZ = origLZ;
      const backOrigZ = origRZ;

      const lungeSplay = clamp((18 + 13 * c) * tierMul, 12, 30);
      const lungeTurnout = clamp((7 + 8 * c) * tierMul, 5, 15);
      let frontSplayMag = Math.min(30, Math.max(Math.abs(frontOrigZ) * 0.5, lungeSplay));
      let backSplayMag = Math.min(30, Math.max(Math.abs(backOrigZ) * 0.5, lungeSplay * 0.98));
      const minSplayMag = Math.min(frontSplayMag, clamp((16 + 11 * c) * tierMul, 10, 26));
      const frontTurnY = blendTurnout(frontOrigY, frontSign * lungeTurnout);
      const backTurnY = blendTurnout(backOrigY, backSign * (lungeTurnout * 0.55));

      const frontShinMin = c >= 0.35 ? 34 : 20 + 14 * clamp(c / 0.35, 0, 1);
      const minFrontThighMag = clamp((28 + 27 * c) * tierMul, 24, 54);
      let frontThighX = -clamp((35 + 29 * c) * tierMul, 26, 62);
      let frontShinX = clamp(Math.abs(frontThighX) * 0.90, frontShinMin, 54);
      const minBackThigh = clamp((21 + 22 * c) * tierMul, 14, 42);
      let backThighX = clamp((26 + 25 * c) * tierMul, minBackThigh, 50);
      let backShinX = clamp(6 + backThighX * 0.14, 6, 12);

      const origRootRotX = rKf.rot[0];
      let rootRotOffset = origRootRotX - baseFlipX;

      frontLeg.rot = [round3(frontThighX), round3(frontTurnY), round3(frontSign * frontSplayMag)];
      frontShin.rot = [round3(frontShinX), round3(frontShin.rot[1]), round3(frontShin.rot[2])];
      backLeg.rot = [round3(backThighX), round3(backTurnY), round3(backSign * backSplayMag)];
      backShin.rot = [round3(backShinX), round3(backShin.rot[1]), round3(backShin.rot[2])];

      // Coupled foot-height equalizer: plants both boots cleanly on Y = 0.00 ± 0.025m while
      // preserving deep front lunge (-54..-62°), long rear brace (+42..+50°), and |root.rot[0]| <= 8°
      for (let iter = 0; iter < 16; iter += 1) {
        const fW = computeFootWorldYxz(
          zeroRootPos, rKf.rot, rKf.scale, frontHipX,
          frontLeg.pos, frontLeg.rot, frontShin.pos, frontShin.rot
        );
        const bW = computeFootWorldYxz(
          zeroRootPos, rKf.rot, rKf.scale, backHipX,
          backLeg.pos, backLeg.rot, backShin.pos, backShin.rot
        );
        const err = fW.foot[1] - bW.foot[1];
        const maxFootY = Math.max(fW.foot[1], bW.foot[1]);
        if (Math.abs(err) <= 0.008 && maxFootY <= 0.282) break;

        if (Math.abs(err) > 0.008) {
          const prevRootOff = rootRotOffset;
          rootRotOffset = clamp(rootRotOffset + clamp(err * 55, -2.5, 2.5), -8, 1);
          rKf.rot[0] = round3(baseFlipX + rootRotOffset);
          if (Math.abs(rootRotOffset - prevRootOff) < 0.05) {
            const prevBack = backThighX;
            backThighX = clamp(backThighX + clamp(err * 95, -5, 5), minBackThigh, 50);
            backShinX = clamp(6 + backThighX * 0.14, 6, 12);
            if (err < -0.008 && Math.abs(backThighX - prevBack) < 0.2) {
              frontThighX = clamp(frontThighX + clamp(err * 85, -4, 0), -62, -minFrontThighMag);
              frontShinX = clamp(Math.abs(frontThighX) * 0.90, frontShinMin, 54);
            }
          }
        }

        if (maxFootY > 0.282) {
          const excess = maxFootY - 0.275;
          frontSplayMag = Math.max(minSplayMag, frontSplayMag - clamp(excess * 45, 0.4, 2.0));
          backSplayMag = Math.max(minSplayMag, backSplayMag - clamp(excess * 45, 0.4, 2.0));
          frontThighX = clamp(frontThighX + clamp(excess * 35, 0.3, 1.5), -62, -minFrontThighMag);
          frontShinX = clamp(Math.abs(frontThighX) * 0.90, frontShinMin, 54);
          backThighX = clamp(backThighX - clamp(excess * 35, 0.3, 1.5), minBackThigh, 50);
          backShinX = clamp(6 + backThighX * 0.14, 6, 12);
        }

        frontLeg.rot[0] = round3(frontThighX);
        frontLeg.rot[2] = round3(frontSign * frontSplayMag);
        frontShin.rot[0] = round3(frontShinX);
        backLeg.rot[0] = round3(backThighX);
        backLeg.rot[2] = round3(backSign * backSplayMag);
        backShin.rot[0] = round3(backShinX);
      }

      const deltaRootX = rKf.rot[0] - origRootRotX;
      if (Math.abs(deltaRootX) > 1e-3) {
        bKf.rot[0] = round3(clamp(bKf.rot[0] - deltaRootX, minBodyX, Math.min(38, maxBodyX + 6)));
      }
    }

    // Exact ground-contact root.pos[1] solver
    const rFoot = computeFootWorldYxz(
      zeroRootPos, rKf.rot, rKf.scale, -0.125,
      rlKf.pos, rlKf.rot, rsKf.pos, rsKf.rot
    );
    const lFoot = computeFootWorldYxz(
      zeroRootPos, rKf.rot, rKf.scale, 0.125,
      llKf.pos, llKf.rot, lsKf.pos, lsKf.rot
    );
    const lowestFootY = Math.min(rFoot.foot[1], lFoot.foot[1]);
    rKf.pos[1] = round3(clamp(-lowestFootY, -0.275, 0.02));
  }
}

function moderateTrailSpecs(trails, suffix) {
  const list = clone(trails || []);
  let maxRadius = 1.32;
  let widthMul = 0.86;
  let minWidth = 0.36;
  if (TRAIL_LIGHT_SUFFIXES.has(suffix)) {
    maxRadius = 1.15;
    widthMul = 0.78;
    minWidth = 0.30;
  } else if (TRAIL_APEX_SUFFIXES.has(suffix)) {
    maxRadius = 1.45;
    widthMul = 0.90;
    minWidth = 0.40;
  } else if (TRAIL_HEAVY_SUFFIXES.has(suffix)) {
    maxRadius = 1.32;
    widthMul = 0.86;
    minWidth = 0.36;
  }
  return list.map((t) => {
    const out = { ...t };
    if (typeof out.radiusScale === "number" && Number.isFinite(out.radiusScale)) {
      out.radiusScale = round3(Math.min(out.radiusScale, maxRadius));
    }
    if (typeof out.width === "number" && Number.isFinite(out.width) && out.width > minWidth) {
      out.width = round3(Math.max(minWidth, out.width * widthMul));
    }
    return out;
  });
}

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

  const suffix = getClipSuffix(id, job);
  const isHeavyMelee = HEAVY_MELEE_SUFFIXES.has(suffix);

  // B-208 Phase 1.5 Round 3 Track A: Honest scales + weapon/hand polish + 3/4-camera wide lunge grounded FK solver
  normalizeHonestScales(bones, isHeavyMelee);
  applyShowcaseWeaponAndHandPolish(bones, keyFrames, id);
  applyGroundedMartialArtsStance(bones, keyFrames, id, job, suffix);

  // Roster safety guard: allow grounded deep-lunge stances down to -0.275 when rxDist <= 10, while preventing dive floor-clipping
  for (let i = 0; i < keyFrames.length; i += 1) {
    const rKf = bones.root[i];
    const bKf = bones.body[i];
    const rxDist = angleDistFromZero(rKf.rot[0]);
    if (rxDist <= 10) {
      if (rKf.pos[1] < -0.275) {
        rKf.pos[1] = -0.275;
      }
    } else if (rKf.pos[1] < -0.20) {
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
    trails: moderateTrailSpecs(trails, suffix),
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
