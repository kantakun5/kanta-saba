export const BONE_NAMES = [
  "head",
  "body",
  "rightArm",
  "leftArm",
  "rightLeg",
  "leftLeg",
  "weapon",
];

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
  return Math.max(min, Math.min(max, val));
}

export function applyEase(ease, t) {
  const x = clamp(t, 0, 1);
  switch (ease) {
    case "easeInQuad":
      return x * x;
    case "easeOutQuad":
      return 1 - (1 - x) * (1 - x);
    case "easeInOutCubic":
      return x < 0.5 ? 4 * x * x * x : 1 - Math.pow(-2 * x + 2, 3) / 2;
    case "easeOutCubic":
      return 1 - Math.pow(1 - x, 3);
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
      const e = applyEase(k0.ease || k1.ease || "linear", u);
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
    // Bell-like envelope for smooth blend-out near span end if needed, or ramp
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
  const start = Number(emitter.startFrame);
  const end = Number(emitter.endFrame);
  if (frame < start || frame > end) return [];
  const duration = Math.max(1, end - start);
  const age = clamp((frame - start) / duration, 0, 1);
  const dt = Math.max(0, (frame - start) / Math.max(1, fps || 60));
  const count = clamp(Math.round(Number(emitter.count) || 12), 1, 120);
  const speed = Number(emitter.speed) || 1.5;
  const baseSize = Number(emitter.size) || 0.12;
  const gravity = Number(emitter.gravity) || 0;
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
    } else {
      // pixel_spark default
      const theta = r1 * Math.PI * 2;
      const elev = (r2 - 0.35) * Math.PI * 0.8;
      const spd = speed * (0.55 + r3 * 0.9);
      px += Math.cos(theta) * Math.cos(elev) * spd * dt;
      py += Math.sin(elev) * spd * dt - 0.5 * gravity * dt * dt * 9.8;
      pz += (Math.sin(theta) * Math.cos(elev) * 0.7 + 0.4) * spd * dt;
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
