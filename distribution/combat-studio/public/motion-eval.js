export const BONE_NAMES = [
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

export const BONE_SPACES = ["hand", "root"];

export const CAMERA_MODES = [
  "hero_closeup",
  "dramatic_front",
  "low_hero",
  "orbit_slash",
  "overhead_drop",
  "side_dash",
  "shoulder",
  "normal",
];

export const EASINGS = [
  "linear",
  "easeInQuad",
  "easeOutQuad",
  "easeInCubic",
  "easeOutCubic",
  "easeInOutCubic",
  "easeInQuart",
  "easeOutQuart",
  "easeInExpo",
  "easeOutExpo",
  "easeInOutExpo",
  "easeInBack",
  "easeOutBack",
  "easeInOutBack",
  "easeOutElastic",
  "snapOut",
  "step",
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
  "leftWeapon",
  "rightForearm",
  "leftForearm",
  "rightArm",
  "leftArm",
  "rightShin",
  "leftShin",
  "body",
  "head",
  "feet",
  "root",
  "target",
  "origin",
];

export const TRAIL_STYLES = ["crescent", "ribbon", "ring", "thrust", "helix", "dome", "grid", "rain_bars"];

export const WEAPONS = ["SWORD", "CROSSBOW", "AXE", "STAFF", "DAGGER", "MACE", "SCYTHE"];

export const PARTICLE_ATLAS_INDEX = {
  pixel_spark: 0,
  pixel_cross: 1,
  pixel_slash: 2,
  pixel_ring: 3,
  pixel_arrows: 4,
  pixel_chains: 5,
  pixel_petals: 6,
  pixel_skulls: 7,
  pixel_runes: 8,
  pixel_shards: 9,
  pixel_trail_dust: 10,
  pixel_charge: 11,
  pixel_burst: 11,
  pixel_pillar: 12,
  pixel_vortex: 13,
  pixel_shockwave: 14,
  soft_glow: 15,
};

export const TRAIL_BANDS = {
  SLASH: { name: "SLASH", bandIndex: 0, scrollRate: 0.6, v0: 0.0, v1: 0.25 },
  FLAME: { name: "FLAME", bandIndex: 1, scrollRate: 1.8, v0: 0.25, v1: 0.50 },
  LIGHTNING: { name: "LIGHTNING", bandIndex: 2, scrollRate: 2.6, v0: 0.50, v1: 0.75 },
  ARCANE_HOLY: { name: "ARCANE_HOLY", bandIndex: 3, scrollRate: 1.2, v0: 0.75, v1: 1.0 },
};

export const DECAL_TILES = {
  MAGIC_CIRCLE: 0,
  CRACK_IMPACT: 1,
  FROST_STAR: 2,
  SANCTUM_SEAL: 3,
};

export function atlasIndexForKind(kind) {
  if (kind === undefined || kind === null) return 0;
  const key = String(kind).trim().toLowerCase();
  return Object.prototype.hasOwnProperty.call(PARTICLE_ATLAS_INDEX, key)
    ? PARTICLE_ATLAS_INDEX[key]
    : 0;
}

export function stretchForKind(kind) {
  if (kind === undefined || kind === null) return 1.0;
  switch (String(kind).trim().toLowerCase()) {
    case "pixel_arrows":
      return 2.6;
    case "pixel_spark":
    case "pixel_pillar":
      return 2.2;
    case "pixel_shards":
    case "pixel_chains":
      return 1.8;
    default:
      return 1.0;
  }
}

export function inferTrailBand(motion, trail) {
  const clipId = motion?.id ? String(motion.id).toLowerCase() : "";
  const job = motion?.job ? String(motion.job).toLowerCase() : "";
  const trId = trail?.id ? String(trail.id).toLowerCase() : "";
  const style = trail?.style ? String(trail.style).toLowerCase() : "crescent";
  const colorHex = trail?.color ? String(trail.color).trim().toUpperCase() : "";
  const rawArc = Number(trail?.arcDeg);
  const arcDeg = Number.isFinite(rawArc) ? rawArc : 0;
  const combined = `${clipId} ${trId}`;

  if (clipId === "warrior_guard") {
    return TRAIL_BANDS.ARCANE_HOLY;
  }
  if (
    combined.includes("lightning") ||
    (style === "thrust" && arcDeg >= 180) ||
    (job === "hunter" &&
      (clipId.includes("rapid") ||
        clipId.includes("net") ||
        clipId.includes("ult") ||
        trId.includes("rapid") ||
        trId.includes("net") ||
        style === "rain_bars")) ||
    (job === "mage" && style === "rain_bars")
  ) {
    return TRAIL_BANDS.LIGHTNING;
  }
  if (
    combined.includes("fire") ||
    combined.includes("flame") ||
    combined.includes("blast") ||
    combined.includes("whirlwind") ||
    combined.includes("charge") ||
    combined.includes("slam") ||
    combined.includes("meteor") ||
    colorHex === "#F97316" ||
    colorHex === "#EF4444" ||
    colorHex === "#FB923C"
  ) {
    return TRAIL_BANDS.FLAME;
  }
  if (
    job === "priest" ||
    job === "necromancer" ||
    ((job === "mage" || job === "priest" || job === "necromancer") &&
      (style === "dome" || style === "grid" || style === "helix"))
  ) {
    return TRAIL_BANDS.ARCANE_HOLY;
  }
  if (arcDeg >= 180) {
    return TRAIL_BANDS.LIGHTNING;
  }
  return TRAIL_BANDS.SLASH;
}

export function supportsAfterimage(motion) {
  if (!motion || !motion.id) return false;
  const id = String(motion.id).toLowerCase();
  return (
    id.endsWith("_dodge") ||
    id.endsWith("_just_dodge") ||
    id.endsWith("_dash_attack") ||
    id.endsWith("_plunge") ||
    id === "hunter_backstep" ||
    id === "assassin_shadow_step" ||
    id === "assassin_flurry" ||
    id.startsWith("assassin_ult") ||
    id === "mage_blink" ||
    id === "warrior_charge"
  );
}

export function smoothstep01(t) {
  const x = clamp(Number.isFinite(t) ? t : 0, 0, 1);
  return x * x * (3 - 2 * x);
}

function clampByte(v) {
  return Math.max(0, Math.min(255, Math.round(v)));
}

export function parseHexRgb(hex, fallbackRgb = 0x38bdf8) {
  const safeFallback = fallbackRgb & 0xffffff;
  if (hex === undefined || hex === null) return safeFallback;
  let trimmed = String(hex).trim();
  if (trimmed.startsWith("#")) trimmed = trimmed.slice(1);
  if (!/^[0-9a-fA-F]{6}$/.test(trimmed)) return safeFallback;
  return parseInt(trimmed, 16) & 0xffffff;
}

export function lerpRgb(rgbA, rgbB, t) {
  const k = clamp(t, 0, 1);
  const rA = (rgbA >>> 16) & 0xff;
  const gA = (rgbA >>> 8) & 0xff;
  const bA = rgbA & 0xff;
  const rB = (rgbB >>> 16) & 0xff;
  const gB = (rgbB >>> 8) & 0xff;
  const bB = rgbB & 0xff;
  const r = clampByte(rA + (rB - rA) * k);
  const g = clampByte(gA + (gB - gA) * k);
  const b = clampByte(bA + (bB - bA) * k);
  return (r << 16) | (g << 8) | b;
}

export function scaleRgb(rgb, factor) {
  const r = clampByte(((rgb >>> 16) & 0xff) * factor);
  const g = clampByte(((rgb >>> 8) & 0xff) * factor);
  const b = clampByte((rgb & 0xff) * factor);
  return (r << 16) | (g << 8) | b;
}

export function defaultJobRgb(job) {
  if (!job) return 0x38bdf8;
  switch (String(job).trim().toLowerCase()) {
    case "warrior":
      return 0xf97316;
    case "mage":
      return 0xa855f7;
    case "assassin":
      return 0xc084fc;
    case "priest":
      return 0xfde047;
    case "necromancer":
      return 0x34d399;
    default:
      return 0x38bdf8;
  }
}

export function sampleTrailGradient(u, bodyRgb, glowRgb, additive) {
  const clampedU = clamp(u, 0, 1);
  let rgb;
  let alphaFactor;
  if (!additive) {
    if (clampedU < 0.5) {
      const t = clampedU / 0.5;
      const tailRgb = scaleRgb(bodyRgb, 0.65);
      rgb = lerpRgb(tailRgb, bodyRgb, t);
      alphaFactor = 0.45 + 0.55 * t;
    } else {
      const t = (clampedU - 0.5) / 0.5;
      const tipRgb = lerpRgb(bodyRgb, glowRgb, 0.75);
      rgb = lerpRgb(bodyRgb, tipRgb, t);
      alphaFactor = 1.0;
    }
  } else {
    if (clampedU < 0.5) {
      const t = clampedU / 0.5;
      const tailRgb = lerpRgb(scaleRgb(bodyRgb, 0.70), glowRgb, 0.45);
      rgb = lerpRgb(tailRgb, glowRgb, t);
      alphaFactor = 0.45 + 0.55 * t;
    } else {
      const t = (clampedU - 0.5) / 0.5;
      const tipRgb = lerpRgb(glowRgb, 0xffffff, 0.55);
      rgb = lerpRgb(glowRgb, tipRgb, t);
      alphaFactor = 1.0;
    }
  }
  return { rgb, alphaFactor };
}

export function evaluateImpactFlash(motion, frame, inHitstop = false, reduceMotion = false) {
  if (reduceMotion || !motion || !Number.isFinite(frame)) {
    return { alpha: 0, rgb: 0xffffff };
  }
  const activeCutins = getActiveSpans(motion.cutin, frame);
  const activeTrails = getActiveSpans(motion.trails, frame);
  const activeHitboxes = getActiveSpans(motion.hitboxes, frame);

  let accentRgb;
  if (activeCutins.length > 0) {
    accentRgb = parseHexRgb(activeCutins[0].accentColor, 0xffb830);
  } else if (activeTrails.length > 0) {
    const tr = activeTrails[0];
    accentRgb = parseHexRgb(tr.glow, parseHexRgb(tr.color, defaultJobRgb(motion.job)));
  } else if (Array.isArray(motion.trails) && motion.trails.length > 0) {
    accentRgb = parseHexRgb(motion.trails[0].color, defaultJobRgb(motion.job));
  } else {
    accentRgb = defaultJobRgb(motion.job);
  }

  let maxAlpha = 0;
  if (inHitstop) {
    const hs = activeHitboxes.reduce((m, hb) => Math.max(m, Number(hb.hitstopFrames) || 0), 0);
    maxAlpha = hs >= 4 ? 0.18 : hs >= 2 ? 0.14 : 0.11;
  }

  const clipId = motion.id ? String(motion.id).toLowerCase() : "";
  const heavyClip = clipId.includes("heavy") || clipId.includes("ult");
  for (const hb of activeHitboxes) {
    const dt = frame - Number(hb.startFrame);
    if (dt < 0 || dt >= 3) continue;
    const hsFrames = Number(hb.hitstopFrames) || 0;
    const heavyHit =
      hsFrames >= 3 ||
      heavyClip ||
      String(hb.id || "").toLowerCase().includes("finisher");
    if (!heavyHit) continue;
    const peak = hsFrames >= 4 ? 0.17 : 0.13;
    const decay = 1.0 - (dt / 3.0) * 0.50;
    const a = Math.max(0.08, peak * decay);
    if (a > maxAlpha) maxAlpha = a;
  }

  for (const cutin of activeCutins) {
    const dt = frame - Number(cutin.startFrame);
    if (dt < 0 || dt >= 3) continue;
    const decay = 1.0 - (dt / 3.0) * 0.45;
    const a = Math.max(0.09, 0.16 * decay);
    if (a > maxAlpha) maxAlpha = a;
  }

  if (maxAlpha <= 0) {
    return { alpha: 0, rgb: accentRgb };
  }
  return { alpha: Math.max(0.08, Math.min(0.18, maxAlpha)), rgb: accentRgb };
}

export function resolveDecalSpecs(motion) {
  if (!motion || !motion.id) return [];
  const id = String(motion.id).toLowerCase();
  const tf = Number(motion.totalFrames) || 60;
  const { MAGIC_CIRCLE, CRACK_IMPACT, FROST_STAR, SANCTUM_SEAL } = DECAL_TILES;
  const d = (tile, radius, rotSpeed, anchor, rgb, startFrame, endFrame) => ({
    tile,
    radius,
    rotSpeed,
    anchor,
    rgb,
    startFrame,
    endFrame,
  });
  switch (id) {
    case "warrior_guard":
      return [d(SANCTUM_SEAL, 1.75, 0.55, "feet", 0xf59e0b, 5.0, Math.min(36.0, tf))];
    case "warrior_slam":
      return [d(CRACK_IMPACT, 2.20, 0.20, "target", 0xf97316, 14.0, Math.max(15.0, tf - 2.0))];
    case "warrior_whirlwind":
      return [d(CRACK_IMPACT, 2.10, 1.45, "feet", 0xf97316, 8.0, Math.max(9.0, tf - 4.0))];
    case "warrior_warcry":
      return [d(SANCTUM_SEAL, 2.15, 0.70, "feet", 0xfacc15, 6.0, Math.max(7.0, tf - 4.0))];
    case "warrior_counter":
      return [d(SANCTUM_SEAL, 1.60, 0.90, "feet", 0xfbbf24, 4.0, Math.max(5.0, tf - 2.0))];
    case "warrior_ult":
    case "warrior_ult_evolved":
      return [d(CRACK_IMPACT, 2.40, 0.30, "target", 0xef4444, 16.0, Math.max(17.0, tf - 4.0))];

    case "hunter_rapid":
      return [d(CRACK_IMPACT, 1.55, 0.35, "target", 0xfde047, 30.0, 40.0)];
    case "hunter_trap":
      return [d(MAGIC_CIRCLE, 1.65, 0.85, "feet", 0x38bdf8, 10.0, Math.max(11.0, tf - 2.0))];
    case "hunter_mark":
      return [d(MAGIC_CIRCLE, 1.50, 1.10, "target", 0xf43f5e, 8.0, Math.max(9.0, tf - 2.0))];
    case "hunter_rain":
      return [d(CRACK_IMPACT, 2.15, 0.25, "target", 0x10b981, 12.0, Math.max(13.0, tf - 2.0))];
    case "hunter_net":
      return [d(MAGIC_CIRCLE, 1.85, 0.65, "target", 0x22d3ee, 10.0, Math.max(11.0, tf - 2.0))];
    case "hunter_blast":
      return [d(CRACK_IMPACT, 2.05, 0.25, "target", 0xf97316, 13.0, Math.max(14.0, tf - 2.0))];
    case "hunter_ult":
      return [d(MAGIC_CIRCLE, 2.30, 0.90, "feet", 0xf59e0b, 6.0, Math.max(7.0, tf - 4.0))];
    case "hunter_ult_evolved":
      return [
        d(MAGIC_CIRCLE, 2.35, 0.95, "feet", 0xf59e0b, 6.0, Math.max(7.0, tf - 4.0)),
        d(CRACK_IMPACT, 2.25, 0.30, "target", 0xef4444, 28.0, Math.min(68.0, tf)),
      ];

    case "mage_frost_nova":
      return [d(FROST_STAR, 2.25, 0.65, "feet", 0x7dd3fc, 14.0, Math.min(39.0, tf))];
    case "mage_sanctuary":
      return [d(MAGIC_CIRCLE, 2.30, 0.70, "feet", 0x60a5fa, 6.0, Math.max(7.0, tf - 4.0))];
    case "mage_gravity":
      return [d(FROST_STAR, 2.10, -1.15, "target", 0xa855f7, 10.0, Math.max(11.0, tf - 4.0))];
    case "mage_fireball":
      return [d(CRACK_IMPACT, 1.75, 0.25, "target", 0xf97316, 16.0, Math.min(34.0, tf))];
    case "mage_chain_lightning":
      return [d(MAGIC_CIRCLE, 1.65, 1.40, "target", 0x38e8ff, 12.0, Math.min(33.0, tf))];
    case "mage_arcane_orb":
      return [d(MAGIC_CIRCLE, 1.80, 0.95, "target", 0xc084fc, 10.0, Math.max(11.0, tf - 4.0))];
    case "mage_ult":
    case "mage_ult_evolved":
      return [d(MAGIC_CIRCLE, 2.40, 0.90, "target", 0xa855f7, 10.0, Math.max(11.0, tf - 4.0))];

    case "assassin_smoke":
      return [d(MAGIC_CIRCLE, 1.95, 0.50, "feet", 0x94a3b8, 6.0, Math.max(7.0, tf - 4.0))];
    case "assassin_detonate":
      return [d(CRACK_IMPACT, 1.90, 0.30, "target", 0xf43f5e, 12.0, Math.max(13.0, tf - 2.0))];
    case "assassin_ult":
    case "assassin_ult_evolved":
      return [d(MAGIC_CIRCLE, 2.20, 1.35, "target", 0xa855f7, 10.0, Math.max(11.0, tf - 4.0))];

    case "priest_smite":
      return [d(CRACK_IMPACT, 2.05, 0.25, "target", 0xfde047, 14.0, Math.min(34.0, tf))];
    case "priest_aegis":
      return [d(MAGIC_CIRCLE, 1.90, 0.65, "feet", 0xfacc15, 6.0, Math.max(7.0, tf - 4.0))];
    case "priest_heal":
      return [d(MAGIC_CIRCLE, 2.10, 0.75, "feet", 0x86efac, 6.0, Math.max(7.0, tf - 4.0))];
    case "priest_bloom":
      return [d(MAGIC_CIRCLE, 2.15, 0.85, "feet", 0xfbcfe8, 6.0, Math.max(7.0, tf - 4.0))];
    case "priest_purify":
    case "priest_blessing":
      return [d(SANCTUM_SEAL, 1.85, 0.65, "feet", 0xfde047, 6.0, Math.max(7.0, tf - 4.0))];
    case "priest_ult":
    case "priest_ult_evolved":
      return [d(SANCTUM_SEAL, 2.40, 0.75, "target", 0xfde047, 12.0, Math.max(13.0, tf - 4.0))];

    case "necromancer_summon":
      return [d(MAGIC_CIRCLE, 2.05, 0.85, "feet", 0x34d399, 6.0, Math.max(7.0, tf - 4.0))];
    case "necromancer_curse":
      return [d(MAGIC_CIRCLE, 1.75, -0.90, "target", 0xa855f7, 8.0, Math.max(9.0, tf - 4.0))];
    case "necromancer_frost_scythe":
      return [d(FROST_STAR, 1.95, 0.80, "target", 0x38bdf8, 10.0, Math.max(11.0, tf - 4.0))];
    case "necromancer_bone_prison":
      return [d(CRACK_IMPACT, 1.90, 0.20, "target", 0xcbd5e1, 10.0, Math.max(11.0, tf - 4.0))];
    case "necromancer_corpse_burst":
      return [d(CRACK_IMPACT, 2.15, 0.25, "target", 0x34d399, 12.0, Math.max(13.0, tf - 4.0))];
    case "necromancer_wraith_armor":
      return [d(SANCTUM_SEAL, 1.70, -0.65, "feet", 0x34d399, 6.0, Math.max(7.0, tf - 4.0))];
    case "necromancer_ult":
    case "necromancer_ult_evolved":
      return [d(MAGIC_CIRCLE, 2.40, -0.95, "feet", 0x10b981, 8.0, Math.max(9.0, tf - 4.0))];
    default:
      return [];
  }
}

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
    case "easeincubic":
    case "ease_in_cubic":
      return x * x * x;
    case "easeinoutcubic":
    case "ease_in_out_cubic":
      return x < 0.5 ? 4 * x * x * x : 1 - Math.pow(-2 * x + 2, 3) / 2;
    case "easeoutcubic":
    case "ease_out_cubic":
      return 1 - Math.pow(1 - x, 3);
    case "easeinquart":
    case "ease_in_quart":
      return x * x * x * x;
    case "easeoutquart":
    case "ease_out_quart":
      return 1 - Math.pow(1 - x, 4);
    case "easeinexpo":
    case "ease_in_expo":
      return x <= 0 ? 0 : Math.pow(2, 10 * (x - 1));
    case "easeoutexpo":
    case "ease_out_expo":
      return x >= 1 ? 1 : 1 - Math.pow(2, -10 * x);
    case "easeinoutexpo":
    case "ease_in_out_expo":
      if (x <= 0) return 0;
      if (x >= 1) return 1;
      return x < 0.5
        ? Math.pow(2, 20 * x - 10) / 2
        : (2 - Math.pow(2, -20 * x + 10)) / 2;
    case "easeinback":
    case "ease_in_back": {
      const c1 = 1.70158;
      const c3 = c1 + 1;
      return c3 * x * x * x - c1 * x * x;
    }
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
    case "easeoutelastic":
    case "ease_out_elastic":
      if (x <= 0) return 0;
      if (x >= 1) return 1;
      return Math.pow(2, -10 * x) * Math.sin((x * 10 - 0.75) * ((2 * Math.PI) / 3)) + 1;
    case "snapout":
    case "snap_out":
      return 1 - Math.pow(1 - x, 5);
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

function normalizeVec3(raw, fallback = 0) {
  if (!Array.isArray(raw)) return [fallback, fallback, fallback];
  const x = Number(raw[0]);
  const y = Number(raw[1]);
  const z = Number(raw[2]);
  return [
    Number.isFinite(x) ? x : fallback,
    Number.isFinite(y) ? y : fallback,
    Number.isFinite(z) ? z : fallback,
  ];
}

function normalizeScale(raw) {
  if (!Array.isArray(raw)) return [1, 1, 1];
  const sx = Number(raw[0]);
  const sy = Number(raw[1]);
  const sz = Number(raw[2]);
  return [
    clamp(Number.isFinite(sx) ? sx : 1, 0.1, 4.0),
    clamp(Number.isFinite(sy) ? sy : 1, 0.1, 4.0),
    clamp(Number.isFinite(sz) ? sz : 1, 0.1, 4.0),
  ];
}

function normalizeSpace(raw) {
  return String(raw || "hand").trim().toLowerCase() === "root" ? "root" : "hand";
}

export function evaluateBoneTrack(keyframes, frame) {
  if (!Array.isArray(keyframes) || keyframes.length === 0) {
    return { pos: [0, 0, 0], rot: [0, 0, 0], scale: [1, 1, 1], space: "hand" };
  }
  const f = Number.isFinite(Number(frame)) ? Number(frame) : 0;
  const sorted = [...keyframes].sort((a, b) => Number(a.frame) - Number(b.frame));
  if (f <= Number(sorted[0].frame)) {
    return {
      pos: normalizeVec3(sorted[0].pos, 0),
      rot: normalizeVec3(sorted[0].rot, 0),
      scale: normalizeScale(sorted[0].scale),
      space: normalizeSpace(sorted[0].space),
    };
  }
  const last = sorted[sorted.length - 1];
  if (f >= Number(last.frame)) {
    return {
      pos: normalizeVec3(last.pos, 0),
      rot: normalizeVec3(last.rot, 0),
      scale: normalizeScale(last.scale),
      space: normalizeSpace(last.space),
    };
  }
  for (let i = 0; i < sorted.length - 1; i += 1) {
    const k0 = sorted[i];
    const k1 = sorted[i + 1];
    const f0 = Number(k0.frame);
    const f1 = Number(k1.frame);
    if (f >= f0 && f <= f1) {
      const span = f1 - f0;
      if (span <= 0) {
        return {
          pos: normalizeVec3(k1.pos, 0),
          rot: normalizeVec3(k1.rot, 0),
          scale: normalizeScale(k1.scale),
          space: normalizeSpace(k1.space),
        };
      }
      const u = (f - f0) / span;
      const e = applyEase(k0.ease || "linear", u);
      const s0 = normalizeScale(k0.scale);
      const s1 = normalizeScale(k1.scale);
      const rawScale = lerpVec3(s0, s1, e);
      return {
        pos: lerpVec3(normalizeVec3(k0.pos, 0), normalizeVec3(k1.pos, 0), e),
        rot: lerpVec3(normalizeVec3(k0.rot, 0), normalizeVec3(k1.rot, 0), e),
        scale: [
          clamp(rawScale[0], 0.1, 4.0),
          clamp(rawScale[1], 0.1, 4.0),
          clamp(rawScale[2], 0.1, 4.0),
        ],
        space: normalizeSpace(u >= 1 ? k1.space : k0.space),
      };
    }
  }
  return { pos: [0, 0, 0], rot: [0, 0, 0], scale: [1, 1, 1], space: "hand" };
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
    rollDelta: 0,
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
    acc.rollDelta += clamp(Number(cam.rollDelta) || 0, -45, 45) * env;
    acc.shake = Math.max(acc.shake, (Number(cam.shake) || 0) * (1 - u * 0.4));
  }
  acc.rollDelta = clamp(acc.rollDelta, -45, 45);
  return acc;
}

export function evaluateFrame(motion, frame) {
  const f = Number.isFinite(Number(frame)) ? Number(frame) : 0;
  const bones = evaluatePose(motion, f);
  const activeTrails = getActiveSpans(motion?.trails, f);
  const activeParticles = getActiveSpans(motion?.particles, f);
  const activeHitboxes = getActiveSpans(motion?.hitboxes, f);
  const activeCutins = getActiveSpans(motion?.cutin, f).map((c) => ({
    ...c,
    cameraMode: c?.cameraMode ? String(c.cameraMode) : "",
  }));
  const camFx = evaluateCameraFx(motion, f);
  const camera = camFx || {
    offset: [0, 0, 0],
    yawDelta: 0,
    pitchDelta: 0,
    fovDelta: 0,
    shake: 0,
    rollDelta: 0,
  };
  return {
    frame: f,
    bones,
    activeTrails,
    activeParticles,
    activeHitboxes,
    camera,
    hasCameraEffect: Boolean(camFx),
    activeCutins,
  };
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

function computeParticleLocalAndScale(
  kind,
  i,
  count,
  r1,
  r2,
  r3,
  r4,
  ox,
  oy,
  oz,
  speed,
  baseSize,
  gravity,
  age,
  dt
) {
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
  return [px, py, pz, scale];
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
  const atlasIndex = atlasIndexForKind(kind);
  const stretch = stretchForKind(kind);
  const epsDt = 1 / 60;
  const ageStep = (safeFps * epsDt) / Math.max(1, duration);

  const out = [];
  for (let i = 0; i < count; i += 1) {
    const rng = seededRand(hashString(`${emitter.id || "p"}_${i}`));
    const r1 = rng();
    const r2 = rng();
    const r3 = rng();
    const r4 = rng();

    const cur = computeParticleLocalAndScale(
      kind, i, count, r1, r2, r3, r4,
      ox, oy, oz, speed, baseSize, gravity, age, dt
    );
    const [px, py, pz, scale] = cur;

    if (!Number.isFinite(px) || !Number.isFinite(py) || !Number.isFinite(pz) || !Number.isFinite(scale)) {
      continue;
    }

    let vx = 0;
    let vy = 1;
    let vz = 0;
    if (kind === "pixel_pillar") {
      vx = 0;
      vy = gravity >= 0 ? 1 : -1;
      vz = 0;
    } else {
      const next = computeParticleLocalAndScale(
        kind, i, count, r1, r2, r3, r4,
        ox, oy, oz, speed, baseSize, gravity, age + ageStep, dt + epsDt
      );
      const dx = next[0] - px;
      const dy = next[1] - py;
      const dz = next[2] - pz;
      if (Number.isFinite(dx) && Number.isFinite(dy) && Number.isFinite(dz)) {
        const len = Math.hypot(dx, dy, dz);
        if (Number.isFinite(len) && len >= 1e-6) {
          vx = dx / len;
          vy = dy / len;
          vz = dz / len;
        }
      }
    }

    out.push({
      x: px,
      y: py,
      z: pz,
      size: Math.max(0.03, scale),
      rot: (r1 + age * 2) * Math.PI,
      atlasIndex,
      stretch,
      vx,
      vy,
      vz,
    });
  }
  return out;
}
