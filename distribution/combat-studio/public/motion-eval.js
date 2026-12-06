export const BONE_NAMES = [
  "head",
  "body",
  "rightArm",
  "leftArm",
  "rightLeg",
  "leftLeg",
  "weapon",
];

export const EASINGS = [
  "linear",
  "easeInQuad",
  "easeOutQuad",
  "easeInOutCubic",
  "easeOutCubic",
  "step",
  "easeInExpo",
  "easeOutExpo",
  "easeOutBack",
  "easeInOutBack",
];

export const PARTICLE_KINDS = [
  "pixel_spark",
  "pixel_slash",
  "pixel_ring",
  "pixel_cross",
  "pixel_charge",
  "pixel_burst",
  "pixel_shockwave",
  "pixel_pillar",
  "pixel_vortex",
  "pixel_trail_dust",
  "pixel_arrows",
  "pixel_chains",
  "pixel_petals",
  "pixel_skulls",
  "pixel_runes",
  "pixel_shards",
];

export const ANCHORS = [
  "weapon",
  "leftArm",
  "body",
  "head",
  "feet",
  "root",
  "target",
  "origin",
];

export const TRAIL_STYLES = ["crescent", "ribbon", "ring", "thrust", "helix", "dome", "grid", "rain_bars"];

export const WEAPONS = ["SWORD", "CROSSBOW", "AXE", "STAFF", "DAGGER", "MACE", "SCYTHE"];

export const TRACK_DEFS = [
  { key: "bones", label: "骨格", color: "#60a5fa" },
  { key: "trails", label: "武器軌跡", color: "#38bdf8" },
  { key: "particles", label: "パーティクル", color: "#22d3ee" },
  { key: "hitboxes", label: "判定・停止", color: "#fb7185" },
  { key: "camera", label: "カメラ", color: "#a78bfa" },
  { key: "cutin", label: "カットイン", color: "#ffb830" },
  { key: "sounds", label: "SE", color: "#34d399" },
];

export function clamp(val, min, max) {
  if (!Number.isFinite(val)) return min;
  return Math.max(min, Math.min(max, val));
}

export function applyEase(ease, t) {
  const x = clamp(t, 0, 1);
  const key = String(ease || "linear").trim().toLowerCase();
  switch (key) {
    case "easeinquad":
    case "ease_in_quad":
      return x * x;
    case "easeoutquad":
    case "ease_out_quad":
      return 1 - (1 - x) * (1 - x);
    case "easeinoutcubic":
    case "ease_in_out_cubic":
      return x < 0.5 ? 4 * x * x * x : 1 - Math.pow(-2 * x + 2, 3) / 2;
    case "easeoutcubic":
    case "ease_out_cubic":
      return 1 - Math.pow(1 - x, 3);
    case "easeinexpo":
    case "ease_in_expo":
      return x <= 0 ? 0 : Math.pow(2, 10 * (x - 1));
    case "easeoutexpo":
    case "ease_out_expo":
      return x >= 1 ? 1 : 1 - Math.pow(2, -10 * x);
    case "easeoutback":
    case "ease_out_back": {
      const c1 = 1.70158;
      const c3 = c1 + 1;
      return 1 + c3 * Math.pow(x - 1, 3) + c1 * Math.pow(x - 1, 2);
    }
    case "easeinoutback":
    case "ease_in_out_back": {
      const c1 = 1.70158;
      const c2 = c1 * 1.525;
      return x < 0.5
        ? (Math.pow(2 * x, 2) * ((c2 + 1) * 2 * x - c2)) / 2
        : (Math.pow(2 * x - 2, 2) * ((c2 + 1) * (2 * x - 2) + c2) + 2) / 2;
    }
    case "step":
      return x >= 1 ? 1 : 0;
    case "linear":
    default:
      return x;
  }
}

function lerpVec3(a, b, t) {
  const ax = a?.[0] ?? 0;
  const ay = a?.[1] ?? 0;
  const az = a?.[2] ?? 0;
  const bx = b?.[0] ?? 0;
  const by = b?.[1] ?? 0;
  const bz = b?.[2] ?? 0;
  return [
    ax + (bx - ax) * t,
    ay + (by - ay) * t,
    az + (bz - az) * t,
  ];
}

export function evaluateBoneTrack(keyframes, frame) {
  if (!Array.isArray(keyframes) || keyframes.length === 0) {
    return { pos: [0, 0, 0], rot: [0, 0, 0] };
  }
  const sorted = [...keyframes].sort((a, b) => a.frame - b.frame);
  if (frame <= sorted[0].frame) {
    return {
      pos: [...(sorted[0].pos || [0, 0, 0])],
      rot: [...(sorted[0].rot || [0, 0, 0])],
    };
  }
  const last = sorted[sorted.length - 1];
  if (frame >= last.frame) {
    return {
      pos: [...(last.pos || [0, 0, 0])],
      rot: [...(last.rot || [0, 0, 0])],
    };
  }
  for (let i = 0; i < sorted.length - 1; i += 1) {
    const k0 = sorted[i];
    const k1 = sorted[i + 1];
    if (frame >= k0.frame && frame <= k1.frame) {
      const span = k1.frame - k0.frame;
      if (span <= 0) {
        return {
          pos: [...(k1.pos || [0, 0, 0])],
          rot: [...(k1.rot || [0, 0, 0])],
        };
      }
      const u = (frame - k0.frame) / span;
      const e = applyEase(k0.ease || "linear", u);
      return {
        pos: lerpVec3(k0.pos, k1.pos, e),
        rot: lerpVec3(k0.rot, k1.rot, e),
      };
    }
  }
  return { pos: [0, 0, 0], rot: [0, 0, 0] };
}

export function evaluatePose(motion, frame) {
  const pose = {};
  const bones = motion?.bones || {};
  for (const bone of BONE_NAMES) {
    pose[bone] = evaluateBoneTrack(bones[bone], frame);
  }
  return pose;
}

export function getActiveSpans(items, frame) {
  if (!Array.isArray(items)) return [];
  return items.filter((it) => frame >= Number(it.startFrame) && frame <= Number(it.endFrame));
}

export function evaluateCameraFx(motion, frame) {
  const active = getActiveSpans(motion?.camera, frame);
  if (active.length === 0) return null;
  const acc = {
    offset: [0, 0, 0],
    yawDelta: 0,
    pitchDelta: 0,
    fovDelta: 0,
    shake: 0,
  };
  for (const cam of active) {
    const span = Math.max(1, Number(cam.endFrame) - Number(cam.startFrame));
    const u = clamp((frame - Number(cam.startFrame)) / span, 0, 1);
    const e = applyEase(cam.ease || "easeInOutCubic", u);
    const env = u < 0.85 ? e : e * (1 - (u - 0.85) / 0.15);
    const off = cam.offset || [0, 0, 0];
    acc.offset[0] += (off[0] || 0) * env;
    acc.offset[1] += (off[1] || 0) * env;
    acc.offset[2] += (off[2] || 0) * env;
    acc.yawDelta += (Number(cam.yawDelta) || 0) * env;
    acc.pitchDelta += (Number(cam.pitchDelta) || 0) * env;
    acc.fovDelta += (Number(cam.fovDelta) || 0) * env;
    acc.shake = Math.max(acc.shake, (Number(cam.shake) || 0) * (1 - u * 0.4));
  }
  return acc;
}

export function hashString(str) {
  let h = 2166136261;
  for (let i = 0; i < str.length; i += 1) {
    h ^= str.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  return h >>> 0;
}

export function seededRand(seed) {
  let s = seed >>> 0;
  return () => {
    s = (s + 0x6d2b79f5) >>> 0;
    let t = Math.imul(s ^ (s >>> 15), 1 | s);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

export function computeDeterministicParticles(emitter, frame, fps, anchorWorldPos) {
  if (!emitter || !Number.isFinite(frame)) return [];
  const start = Number(emitter.startFrame);
  const end = Number(emitter.endFrame);
  if (!Number.isFinite(start) || !Number.isFinite(end) || frame < start || frame > end) return [];
  if (emitter.count !== undefined && emitter.count !== null && Number(emitter.count) <= 0) return [];
  const duration = Math.max(1, end - start);
  const age = clamp((frame - start) / duration, 0, 1);
  const safeFps = Number.isFinite(Number(fps)) && Number(fps) >= 1 ? Number(fps) : 60;
  const dt = Math.max(0, (frame - start) / safeFps);
  const rawCount = Number(emitter.count);
  const count = clamp(
    Math.round(emitter.count !== undefined && emitter.count !== null && Number.isFinite(rawCount) ? rawCount : 12),
    1,
    120
  );
  const rawSpeed = Number(emitter.speed);
  const speed = Number.isFinite(rawSpeed) && rawSpeed > 0 ? rawSpeed : 1.5;
  const rawSize = Number(emitter.size);
  const baseSize = Number.isFinite(rawSize) && rawSize > 0 ? rawSize : 0.12;
  const rawGravity = Number(emitter.gravity);
  const gravity = Number.isFinite(rawGravity) ? rawGravity : 0;
  const off = emitter.offset || [0, 0, 0];
  const ox = (anchorWorldPos?.[0] ?? 0) + (off[0] || 0);
  const oy = (anchorWorldPos?.[1] ?? 1.0) + (off[1] || 0);
  const oz = (anchorWorldPos?.[2] ?? 0) + (off[2] || 0);
  const kind = emitter.kind || "pixel_spark";

  const out = [];
  for (let i = 0; i < count; i += 1) {
    const rng = seededRand(hashString(`${emitter.id || "p"}_${i}`));
    const r1 = rng();
    const r2 = rng();
    const r3 = rng();
    const r4 = rng();

    let px = ox;
    let py = oy;
    let pz = oz;
    let scale = baseSize * (1 - age * 0.55) * (0.75 + r4 * 0.5);

    if (kind === "pixel_ring") {
      const angle = (i / count) * Math.PI * 2 + r1 * 0.2;
      const radius = 0.25 + speed * dt * 1.1;
      px += Math.cos(angle) * radius;
      py += Math.sin(angle) * radius * 0.45 + (r2 - 0.5) * 0.12;
      pz += Math.sin(angle) * radius * 0.35;
    } else if (kind === "pixel_slash") {
      const arc = ((i / Math.max(1, count - 1)) - 0.5) * 2.2;
      const radius = 0.45 + speed * dt * 0.65;
      px += Math.sin(arc) * radius;
      py += (arc * 0.55 + (r1 - 0.5) * 0.25) * radius * 0.7;
      pz += Math.cos(arc) * radius * 0.6;
    } else if (kind === "pixel_cross") {
      const arm = i % 4;
      const dirAngle = (arm * Math.PI) / 2;
      const dist = (0.15 + r1 * 0.85) * speed * dt * 1.2;
      px += Math.cos(dirAngle) * dist + (r2 - 0.5) * 0.08;
      py += Math.sin(dirAngle) * dist + (r3 - 0.5) * 0.08 - 0.5 * gravity * dt * dt * 9.8;
      pz += (r4 - 0.5) * 0.25;
    } else if (kind === "pixel_charge") {
      const theta = r1 * Math.PI * 2;
      const phi = (r2 - 0.5) * Math.PI;
      const startR = 0.65 + speed * 0.65;
      const curR = startR * (1 - age * 0.92);
      px += Math.cos(theta) * Math.cos(phi) * curR;
      py += Math.sin(phi) * curR;
      pz += Math.sin(theta) * Math.cos(phi) * curR;
      scale = baseSize * (0.4 + age * 0.75);
    } else if (kind === "pixel_burst") {
      const theta = r1 * Math.PI * 2;
      const phi = (r2 - 0.5) * Math.PI;
      const spd = speed * (0.65 + r3 * 0.85);
      const dist = spd * dt;
      px += Math.cos(theta) * Math.cos(phi) * dist;
      py += Math.sin(phi) * dist - 0.5 * gravity * dt * dt * 9.8;
      pz += Math.sin(theta) * Math.cos(phi) * dist;
      scale = baseSize * (1.15 - age * 0.65) * (0.8 + r4 * 0.4);
    } else if (kind === "pixel_shockwave") {
      const angle = (i / count) * Math.PI * 2 + r1 * 0.18;
      const radius = 0.30 + speed * dt * (1.35 - age * 0.35);
      px += Math.cos(angle) * radius;
      py += (r2 - 0.5) * 0.10 + age * 0.12;
      pz += Math.sin(angle) * radius;
      scale = baseSize * (1.15 - age * 0.60) * (0.8 + r4 * 0.4);
    } else if (kind === "pixel_pillar") {
      const angle = r1 * Math.PI * 2;
      const r = (0.12 + r2 * 0.45) * (1 - age * 0.3);
      const heightSpan = Math.max(1.8, speed * 1.15);
      const hProg = ((i / count) + dt * 1.6) % 1;
      const dir = gravity >= 0 ? 1 : -1;
      px += Math.cos(angle) * r;
      py += dir > 0 ? hProg * heightSpan : (1 - hProg) * heightSpan;
      pz += Math.sin(angle) * r;
      scale = baseSize * (0.95 + r3 * 0.45) * (1 - age * 0.45);
    } else if (kind === "pixel_vortex") {
      const baseAngle = (i / count) * Math.PI * 2;
      const spin = baseAngle + dt * speed * 3.4 + r1 * 0.3;
      const radius = (0.35 + r2 * 0.55) * (1 - age * 0.25) + 0.15 * Math.sin(age * Math.PI);
      px += Math.cos(spin) * radius;
      py += (age * (0.9 + speed * 0.45) + (r3 - 0.5) * 0.35) - 0.5 * gravity * dt * dt * 2;
      pz += Math.sin(spin) * radius;
      scale = baseSize * (0.85 + 0.4 * Math.sin(age * Math.PI)) * (0.75 + r4 * 0.5);
    } else if (kind === "pixel_trail_dust") {
      px += (r1 - 0.5) * (0.55 + speed * dt * 0.45);
      py += Math.max(0, r2 * 0.45 + age * 0.35 - 0.5 * gravity * dt * dt * 4);
      pz += -(0.2 + r3 * 0.9) * speed * dt;
      scale = baseSize * (1.05 - age * 0.65) * (0.7 + r4 * 0.5);
    } else if (kind === "pixel_arrows") {
      if (gravity < 0) {
        px += (r1 - 0.5) * 2.2;
        pz += (r2 - 0.5) * 2.2 + age * speed * 0.45;
        py += (3.0 + r3 * 1.4) * (1 - age);
      } else {
        px += (r1 - 0.5) * 0.55;
        py += (r2 - 0.5) * 0.45;
        pz += 0.25 + r3 * 0.8 + dt * speed * 2.2;
      }
      scale = baseSize * (1.1 - age * 0.4) * (0.8 + r4 * 0.4);
    } else if (kind === "pixel_chains") {
      const t = i / Math.max(1, count - 1);
      const len = 1.85 + speed * dt * 1.8;
      const zig = ((i % 2 === 0 ? 1 : -1) * (0.28 + r1 * 0.28)) * Math.sin(t * Math.PI);
      px += zig;
      py += (r2 - 0.5) * 0.30 * Math.sin(t * Math.PI);
      pz += t * len;
      scale = baseSize * (1.15 - age * 0.45) * (0.85 + r4 * 0.3);
    } else if (kind === "pixel_petals") {
      const angle = r1 * Math.PI * 2 + dt * 1.8;
      const radius = 0.35 + r2 * 1.25 + age * 0.35;
      px += Math.cos(angle) * radius + Math.sin(dt * 4.5 + i) * 0.18;
      py += gravity >= 0 ? (age * (1.2 + speed * 0.5) + r3 * 0.6) : (2.2 * (1 - age) + r3 * 0.5);
      pz += Math.sin(angle) * radius + Math.cos(dt * 4.0 + i) * 0.18;
      scale = baseSize * (0.85 + 0.35 * Math.sin(age * Math.PI)) * (0.75 + r4 * 0.5);
    } else if (kind === "pixel_skulls") {
      const angle = (i / count) * Math.PI * 2 + dt * 1.2 + r1 * 0.4;
      const radius = 0.55 + r2 * 0.95;
      px += Math.cos(angle) * radius;
      py += 0.2 + age * (1.3 + speed * 0.4) + Math.sin(dt * 5.0 + r3 * 6.28) * 0.22;
      pz += Math.sin(angle) * radius;
      scale = baseSize * (1.25 - age * 0.35) * (0.85 + r4 * 0.4);
    } else if (kind === "pixel_runes") {
      const r = (0.85 + speed * 0.25) * Math.min(1.0, 0.35 + age * 1.4);
      const angle = (i / count) * Math.PI * 2 + dt * 0.9;
      const rad = i % 2 === 0 ? r : r * 0.55;
      if (gravity >= 0) {
        px += Math.cos(angle) * rad;
        py += 0.06 + (r2 - 0.5) * 0.04;
        pz += Math.sin(angle) * rad;
      } else {
        px += Math.cos(angle) * rad;
        py += Math.sin(angle) * rad;
        pz += (r2 - 0.5) * 0.06;
      }
      scale = baseSize * (0.95 + 0.3 * Math.sin(age * Math.PI)) * (0.85 + r4 * 0.3);
    } else if (kind === "pixel_shards") {
      const theta = (i / count) * Math.PI * 2 + (r1 - 0.5) * 0.35;
      const elev = 0.2 + r2 * 0.95;
      const spd = speed * (0.85 + r3 * 0.75);
      px += Math.cos(theta) * Math.cos(elev) * spd * dt;
      py += Math.max(0.0, Math.sin(elev) * spd * dt - 0.5 * Math.max(0.2, Math.abs(gravity)) * dt * dt * 8.5);
      pz += Math.sin(theta) * Math.cos(elev) * spd * dt;
      scale = baseSize * (1.3 - age * 0.55) * (0.8 + r4 * 0.5);
    } else {
      // pixel_spark default
      const theta = r1 * Math.PI * 2;
      const elev = (r2 - 0.35) * Math.PI * 0.8;
      const spd = speed * (0.55 + r3 * 0.9);
      px += Math.cos(theta) * Math.cos(elev) * spd * dt;
      py += Math.sin(elev) * spd * dt - 0.5 * gravity * dt * dt * 9.8;
      pz += (Math.sin(theta) * Math.cos(elev) * 0.7 + 0.4) * spd * dt;
    }

    if (!Number.isFinite(px) || !Number.isFinite(py) || !Number.isFinite(pz) || !Number.isFinite(scale)) {
      continue;
    }
    out.push({
      x: px,
      y: py,
      z: pz,
      size: Math.max(0.03, scale),
      rot: (r1 + age * 2) * Math.PI,
    });
  }
  return out;
}
