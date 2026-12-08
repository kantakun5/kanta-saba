import * as THREE from "three";
import { OrbitControls } from "/vendor/three/OrbitControls.js";
import {
  BONE_NAMES,
  clamp,
  evaluatePose,
  evaluateCameraFx,
  getActiveSpans,
  computeDeterministicParticles,
  inferTrailBand,
  supportsAfterimage,
  evaluateImpactFlash,
  resolveDecalSpecs,
  parseHexRgb,
  lerpRgb,
  scaleRgb,
  smoothstep01,
  defaultJobRgb,
  sampleTrailGradient,
  hashString,
} from "/motion-eval.js";

export const PRESET_LABELS = {
  first_person: "一人称",
  right_shoulder: "右肩三人称",
  left_shoulder: "左肩三人称",
  front: "正面",
  side: "真横",
  top: "真上",
  free: "自由オービット",
};

function deg2rad(d) {
  return (Number(d) || 0) * (Math.PI / 180);
}

const _tmpColor = new THREE.Color();

function pushColorRgba(arr, rgb, alpha) {
  _tmpColor.setHex(rgb & 0xffffff);
  arr.push(_tmpColor.r, _tmpColor.g, _tmpColor.b, clamp(alpha, 0, 1));
}

function pushColorRgbScaled(arr, rgb, scale) {
  _tmpColor.setHex(rgb & 0xffffff);
  const k = clamp(scale, 0, 1);
  arr.push(_tmpColor.r * k, _tmpColor.g * k, _tmpColor.b * k);
}

const ROOT_ROTATION_PIVOT_Y = 0.90;

const STUDIO_CHAIN_TARGETS = [
  new THREE.Vector3(0.0, 1.18, 2.22),
  new THREE.Vector3(-1.25, 1.18, 1.97),
  new THREE.Vector3(-2.20, 1.18, 2.67),
];

const NORMAL_BLEND_ATLAS_INDICES = new Set([4, 6, 7, 9, 10]);

/**
 * Apply standard Minecraft 64x64 texture UV box mapping to a BoxGeometry.
 * Three.js BoxGeometry face order: +X(0), -X(1), +Y(2), -Y(3), +Z(4), -Z(5)
 */
function applyMcBoxUv(geometry, texW, texH, u, v, w, h, d) {
  const rect = (px, py, pw, ph, flipX = false) => {
    const u0 = px / texW;
    const u1 = (px + pw) / texW;
    const v1 = 1 - py / texH;
    const v0 = 1 - (py + ph) / texH;
    if (flipX) {
      return [
        [u1, v1],
        [u0, v1],
        [u1, v0],
        [u0, v0],
      ];
    }
    return [
      [u0, v1],
      [u1, v1],
      [u0, v0],
      [u1, v0],
    ];
  };

  // Note: Character faces +Z. Viewer looking at front (+Z): character's right is -X, left is +X.
  const faces = [
    rect(u, v + d, d, h),               // +X (character left)
    rect(u + d + w, v + d, d, h),       // -X (character right)
    rect(u + d, v, w, d),               // +Y (top)
    rect(u + d + w, v, w, d),           // -Y (bottom)
    rect(u + d, v + d, w, h),           // +Z (front)
    rect(u + d + w + d, v + d, w, h),   // -Z (back)
  ];

  const uvAttr = geometry.attributes.uv;
  let idx = 0;
  for (const face of faces) {
    for (const [uu, vv] of face) {
      uvAttr.setXY(idx, uu, vv);
      idx += 1;
    }
  }
  uvAttr.needsUpdate = true;
}

/**
 * Apply split-UV mapping for a 2-joint Minecraft limb (upper 6px / lower 6px).
 * Top and bottom joint seam caps sample adjacent seam pixels so bending up to 120deg
 * never stretches UVs or exposes mismatched texture edges.
 */
function applyMcSplitBoxUv(geometry, texW, texH, u, v, w, hTotal, d, isLower) {
  const halfH = Math.max(1, Math.round(hTotal / 2));
  const sideV = isLower ? v + d + halfH : v + d;
  const rect = (px, py, pw, ph) => {
    const u0 = px / texW;
    const u1 = (px + pw) / texW;
    const v1 = 1 - py / texH;
    const v0 = 1 - (py + ph) / texH;
    return [
      [u0, v1],
      [u1, v1],
      [u0, v0],
      [u1, v0],
    ];
  };

  const seamRow = isLower ? v + d + halfH : v + d + Math.max(0, halfH - 2);
  const seamBandH = Math.min(2, halfH);
  const topCap = isLower ? rect(u + d, seamRow, w, seamBandH) : rect(u + d, v, w, d);
  const botCap = isLower ? rect(u + d + w, v, w, d) : rect(u + d, seamRow, w, seamBandH);

  const faces = [
    rect(u, sideV, d, halfH),               // +X (character left)
    rect(u + d + w, sideV, d, halfH),       // -X (character right)
    topCap,                                 // +Y (top)
    botCap,                                 // -Y (bottom)
    rect(u + d, sideV, w, halfH),           // +Z (front)
    rect(u + d + w + d, sideV, w, halfH),   // -Z (back)
  ];

  const uvAttr = geometry.attributes.uv;
  let idx = 0;
  for (const face of faces) {
    for (const [uu, vv] of face) {
      uvAttr.setXY(idx, uu, vv);
      idx += 1;
    }
  }
  uvAttr.needsUpdate = true;
}

function applyMcJointCapUv(geometry, texW, texH, u, v, w, d, seamRowOffset = 5) {
  const u0 = (u + d) / texW;
  const u1 = (u + d + w) / texW;
  const v1 = 1 - (v + d + seamRowOffset) / texH;
  const v0 = 1 - (v + d + seamRowOffset + 2) / texH;
  const face = [
    [u0, v1],
    [u1, v1],
    [u0, v0],
    [u1, v0],
  ];
  const uvAttr = geometry.attributes.uv;
  let idx = 0;
  for (let f = 0; f < 6; f += 1) {
    for (const [uu, vv] of face) {
      uvAttr.setXY(idx, uu, vv);
      idx += 1;
    }
  }
  uvAttr.needsUpdate = true;
}

/**
 * Procedural 64x64 pixel-art Minecraft armor overlay atlas (Netherite-Cobalt + Gold Trim)
 * laid out on standard 64x64 UV coordinates so split-UV elbows & knees bend cleanly.
 */
function createProceduralArmorCanvas() {
  const c = document.createElement("canvas");
  c.width = 64;
  c.height = 64;
  const ctx = c.getContext("2d");
  ctx.clearRect(0, 0, 64, 64);

  const fill = (x, y, w, h, color) => {
    ctx.fillStyle = color;
    ctx.fillRect(x, y, w, h);
  };
  const clear = (x, y, w, h) => ctx.clearRect(x, y, w, h);

  // Helmet (0,0,8,8,8)
  fill(8, 0, 8, 8, "#24344d");       // top crown
  fill(11, 0, 2, 8, "#fbbf24");      // gold crest ridge
  fill(9, 1, 6, 6, "#2f4261");
  fill(11, 1, 2, 6, "#f59e0b");
  fill(11, 6, 2, 2, "#38bdf8");      // cyan forehead jewel
  fill(0, 8, 32, 8, "#1e2b40");      // helmet sides + back
  fill(0, 8, 32, 2, "#334766");      // upper bevel
  fill(0, 10, 32, 1, "#f59e0b");     // gold crown trim band
  fill(8, 8, 8, 3, "#283a56");       // brow plate
  fill(8, 10, 8, 1, "#fbbf24");      // gold visor brow
  fill(11, 9, 2, 1, "#38bdf8");      // cyan crest gem
  clear(9, 11, 6, 3);                // open face visor cutout so eyes stay visible
  clear(10, 14, 4, 2);               // open mouth/chin gap
  fill(8, 11, 1, 5, "#334766");      // right cheek guard
  fill(15, 11, 1, 5, "#334766");     // left cheek guard
  fill(27, 9, 2, 6, "#f59e0b");      // back crest stripe

  // Chestplate cuirass (16,16,8,12,4)
  fill(16, 16, 24, 16, "#1d293d");
  fill(20, 16, 8, 4, "#334766");     // shoulder yoke
  fill(20, 20, 8, 12, "#273852");    // front cuirass
  fill(20, 20, 8, 2, "#f59e0b");     // gold collar trim
  fill(21, 22, 6, 5, "#334766");     // raised breastplate
  fill(23, 22, 2, 5, "#38bdf8");     // glowing cyan chest emblem
  fill(22, 23, 4, 1, "#fbbf24");     // gold cross accent
  fill(20, 28, 8, 2, "#b45309");     // heavy waist belt
  fill(22, 28, 4, 2, "#fbbf24");     // gold belt buckle
  fill(20, 30, 8, 2, "#1e293b");     // lower fauld guard
  fill(32, 20, 8, 12, "#223149");    // backplate
  fill(35, 20, 2, 10, "#f59e0b");    // spine gold ridge
  fill(33, 22, 6, 4, "#334766");     // shoulder blades
  fill(16, 21, 4, 9, "#172233");     // left side maille
  fill(28, 21, 4, 9, "#172233");     // right side maille
  fill(16, 28, 4, 1, "#f59e0b");
  fill(28, 28, 4, 1, "#f59e0b");

  // Helper for split-UV arm armor (upper 6px pauldron / lower 6px elbow couter + bracer)
  const paintArmArmor = (u, v) => {
    // Top cap (shoulder pauldron dome)
    fill(u + 4, v, 4, 4, "#334766");
    fill(u + 5, v + 1, 2, 2, "#fbbf24");
    // Bottom cap (gauntlet cuff)
    fill(u + 8, v, 4, 4, "#1e293b");
    // Upper 6px (rows v+4 .. v+9): Pauldron + upper vambrace
    fill(u, v + 4, 16, 6, "#273852");
    fill(u, v + 4, 16, 1, "#fbbf24");       // gold shoulder rim
    fill(u, v + 5, 16, 2, "#3a5073");       // pauldron bevel
    fill(u, v + 8, 16, 1, "#f59e0b");       // lower pauldron trim
    fill(u, v + 9, 16, 1, "#162030");       // dark chainmail elbow seam
    // Lower 6px (rows v+10 .. v+15): Elbow couter + forearm bracer + gauntlet
    fill(u, v + 10, 16, 6, "#223149");
    fill(u, v + 10, 16, 1, "#fbbf24");      // gold elbow guard rim (clear bend line!)
    fill(u, v + 11, 16, 2, "#334766");      // armored forearm bracer
    fill(u, v + 13, 16, 1, "#38bdf8");      // glowing cyan cuff rune
    fill(u, v + 14, 16, 2, "#1a2436");      // armored gauntlet
    fill(u + 5, v + 14, 2, 1, "#fbbf24");   // gold knuckle stud
  };
  paintArmArmor(40, 16); // Right arm armor
  paintArmArmor(32, 48); // Left arm armor

  // Helper for split-UV leg armor (upper 6px tassets/cuisses / lower 6px knee poleyn + greaves/boots)
  const paintLegArmor = (u, v) => {
    // Top & bottom caps
    fill(u + 4, v, 4, 4, "#1e293b");
    fill(u + 8, v, 4, 4, "#111827");
    // Upper 6px (rows v+4 .. v+9): Armored tassets & thigh cuisses
    fill(u, v + 4, 16, 6, "#223149");
    fill(u, v + 4, 16, 1, "#f59e0b");       // gold waist tasset trim
    fill(u, v + 5, 16, 3, "#2e415e");       // thigh armor plate
    fill(u + 5, v + 6, 2, 2, "#38bdf8");    // front thigh accent
    fill(u, v + 9, 16, 1, "#162030");       // dark knee seam
    // Lower 6px (rows v+10 .. v+15): Knee poleyn + shin greaves + boots
    fill(u, v + 10, 16, 6, "#1e293b");
    fill(u, v + 10, 16, 1, "#fbbf24");      // gold knee guard top rim (clear bend line!)
    fill(u + 4, v + 10, 4, 2, "#475d80");   // sculpted front knee poleyn
    fill(u + 5, v + 10, 2, 1, "#fde047");   // knee highlight
    fill(u, v + 12, 16, 1, "#334766");      // shin greave plate
    fill(u, v + 13, 16, 1, "#38bdf8");      // cyan ankle cuff band
    fill(u, v + 14, 16, 2, "#172030");      // armored sabaton boot
    fill(u + 4, v + 15, 4, 1, "#f59e0b");   // gold toe cap
  };
  paintLegArmor(0, 16);  // Right leg armor
  paintLegArmor(16, 48); // Left leg armor

  return c;
}

function createProceduralHunterSkinCanvas() {
  const c = document.createElement("canvas");
  c.width = 64;
  c.height = 64;
  const ctx = c.getContext("2d");

  const fill = (x, y, w, h, color) => {
    ctx.fillStyle = color;
    ctx.fillRect(x, y, w, h);
  };

  ctx.clearRect(0, 0, 64, 64);

  // Head base (8,8,8,8,8)
  fill(0, 0, 32, 16, "#1c2536"); // hood / hair
  fill(8, 8, 8, 8, "#f2c6a0");   // face
  fill(8, 8, 8, 3, "#1e293b");   // hood shadow brow
  // Eyes / cyan visor accent
  fill(9, 11, 2, 2, "#38bdf8");
  fill(13, 11, 2, 2, "#38bdf8");
  fill(10, 11, 1, 1, "#e0f7ff");
  fill(14, 11, 1, 1, "#e0f7ff");
  // Mouth/scarf
  fill(8, 14, 8, 2, "#0f172a");

  // Body (16,16,8,12,4)
  fill(16, 16, 24, 16, "#1e293b");
  fill(20, 20, 8, 12, "#243247");  // chest plate
  fill(23, 21, 2, 6, "#38bdf8");   // cyan core stripe
  fill(20, 28, 8, 2, "#d97706");   // belt
  fill(23, 28, 2, 2, "#fbbf24");   // gold buckle
  fill(32, 20, 8, 12, "#0f172a");  // cloak back

  // Right Arm (40,16,4,12,4)
  fill(40, 16, 16, 16, "#334155");
  fill(44, 20, 4, 8, "#1e293b");
  fill(44, 28, 4, 4, "#78350f");   // glove
  fill(44, 27, 4, 1, "#38bdf8");   // cuff

  // Left Arm (32,48,4,12,4)
  fill(32, 48, 16, 16, "#334155");
  fill(36, 52, 4, 8, "#1e293b");
  fill(36, 60, 4, 4, "#78350f");
  fill(36, 59, 4, 1, "#fbbf24");

  // Right Leg (0,16,4,12,4)
  fill(0, 16, 16, 16, "#1e293b");
  fill(4, 27, 4, 5, "#451a03");   // boot
  fill(4, 26, 4, 1, "#64748b");

  // Left Leg (16,48,4,12,4)
  fill(16, 48, 16, 16, "#1e293b");
  fill(20, 59, 4, 5, "#451a03");
  fill(20, 58, 4, 1, "#64748b");

  return c;
}

function addVoxelBox(group, x, y, z, w, h, d, color, emissive = 0x000000, emissiveIntensity = 0) {
  const mesh = new THREE.Mesh(
    new THREE.BoxGeometry(w, h, d),
    new THREE.MeshLambertMaterial({ color, emissive, emissiveIntensity })
  );
  mesh.position.set(x, y, z);
  group.add(mesh);
  return mesh;
}

function buildVoxelDiamondSword() {
  const group = new THREE.Group();
  // Handle along +Z (forward from hand)
  addVoxelBox(group, 0, 0, -0.08, 0.06, 0.06, 0.22, 0x5c3a21);
  addVoxelBox(group, 0, 0, -0.20, 0.09, 0.09, 0.06, 0xfbbf24); // pommel
  // Crossguard
  addVoxelBox(group, 0, 0, 0.05, 0.08, 0.26, 0.07, 0x0ea5e9, 0x0284c7, 0.25);
  // Blade
  addVoxelBox(group, 0, 0, 0.42, 0.04, 0.13, 0.72, 0x38bdf8, 0x0ea5e9, 0.35);
  addVoxelBox(group, 0, 0, 0.44, 0.05, 0.05, 0.68, 0xe0f2fe, 0x7dd3fc, 0.45);
  addVoxelBox(group, 0, 0, 0.82, 0.035, 0.08, 0.12, 0x7dd3fc, 0x38bdf8, 0.4);
  return group;
}

function buildVoxelCrossbow() {
  const group = new THREE.Group();
  // Stock
  addVoxelBox(group, 0, 0.02, 0.16, 0.08, 0.09, 0.56, 0x6b4423);
  addVoxelBox(group, 0, -0.04, -0.06, 0.07, 0.12, 0.12, 0x4a2e16);
  // Prod / limbs
  addVoxelBox(group, 0, 0.04, 0.38, 0.62, 0.06, 0.08, 0x94a3b8);
  addVoxelBox(group, -0.30, 0.04, 0.32, 0.07, 0.07, 0.16, 0xfbbf24, 0xd97706, 0.2);
  addVoxelBox(group, 0.30, 0.04, 0.32, 0.07, 0.07, 0.16, 0xfbbf24, 0xd97706, 0.2);
  // Bowstring
  addVoxelBox(group, 0, 0.04, 0.20, 0.54, 0.02, 0.02, 0x38bdf8, 0x38bdf8, 0.5);
  // Loaded glowing bolt
  addVoxelBox(group, 0, 0.08, 0.26, 0.035, 0.035, 0.48, 0x67e8f9, 0x22d3ee, 0.65);
  addVoxelBox(group, 0, 0.08, 0.52, 0.07, 0.07, 0.07, 0xfef08a, 0xfacc15, 0.7);
  return group;
}

function buildVoxelBattleAxe() {
  const group = new THREE.Group();
  // Dark heavy shaft & pommel
  addVoxelBox(group, 0, 0, 0.28, 0.065, 0.065, 1.04, 0x291d18);
  addVoxelBox(group, 0, 0, -0.25, 0.095, 0.095, 0.08, 0xf59e0b, 0xb45309, 0.25);
  addVoxelBox(group, 0, 0, 0.06, 0.085, 0.085, 0.08, 0x475569);
  addVoxelBox(group, 0, 0, 0.60, 0.09, 0.14, 0.26, 0x334155);
  // Heavy double-bevel battleaxe head
  addVoxelBox(group, 0, -0.17, 0.64, 0.055, 0.24, 0.34, 0x475569);
  addVoxelBox(group, 0, -0.24, 0.68, 0.04, 0.16, 0.40, 0x1e293b);
  // Orange-gold edge trim
  addVoxelBox(group, 0, -0.32, 0.69, 0.045, 0.07, 0.42, 0xf97316, 0xea580c, 0.45);
  addVoxelBox(group, 0, -0.26, 0.90, 0.045, 0.18, 0.06, 0xfbbf24, 0xd97706, 0.4);
  // Upper dorsal spike
  addVoxelBox(group, 0, 0.13, 0.65, 0.05, 0.12, 0.20, 0x475569);
  addVoxelBox(group, 0, 0.20, 0.67, 0.04, 0.05, 0.24, 0xfbbf24, 0xd97706, 0.35);
  // Front spear tip
  addVoxelBox(group, 0, 0, 0.86, 0.05, 0.09, 0.14, 0xfbbf24, 0xd97706, 0.35);
  return group;
}

function buildVoxelArcaneStaff() {
  const group = new THREE.Group();
  // Tall arcane staff pole
  addVoxelBox(group, 0, 0, 0.25, 0.055, 0.055, 1.24, 0x312e81);
  addVoxelBox(group, 0, 0, -0.38, 0.08, 0.08, 0.07, 0xfbbf24, 0xd97706, 0.25);
  addVoxelBox(group, 0, 0, 0.72, 0.09, 0.09, 0.10, 0xfbbf24, 0xd97706, 0.3);
  // Arcane cradle prongs
  addVoxelBox(group, 0, 0.09, 0.88, 0.05, 0.05, 0.20, 0xfde047, 0xf59e0b, 0.35);
  addVoxelBox(group, 0, -0.09, 0.88, 0.05, 0.05, 0.20, 0xfde047, 0xf59e0b, 0.35);
  addVoxelBox(group, 0.09, 0, 0.88, 0.05, 0.05, 0.20, 0xfde047, 0xf59e0b, 0.35);
  addVoxelBox(group, -0.09, 0, 0.88, 0.05, 0.05, 0.20, 0xfde047, 0xf59e0b, 0.35);
  // Glowing crystal orb tip
  addVoxelBox(group, 0, 0, 0.98, 0.14, 0.14, 0.14, 0x38bdf8, 0x0284c7, 0.75);
  addVoxelBox(group, 0, 0, 0.98, 0.09, 0.20, 0.09, 0xc084fc, 0x9333ea, 0.8);
  addVoxelBox(group, 0, 0, 1.08, 0.06, 0.06, 0.08, 0xe0f2fe, 0x7dd3fc, 0.9);
  return group;
}

function buildVoxelShadowDagger() {
  const group = new THREE.Group();
  // Compact shadow hilt & guard
  addVoxelBox(group, 0, 0, -0.06, 0.05, 0.05, 0.18, 0x1e1b4b);
  addVoxelBox(group, 0, 0, -0.16, 0.075, 0.075, 0.05, 0xa855f7, 0x7e22ce, 0.35);
  addVoxelBox(group, 0, 0, 0.05, 0.07, 0.19, 0.055, 0x4c1d95, 0x6d28d9, 0.3);
  // Sleek curved shadow blade with glowing purple edge
  addVoxelBox(group, 0, 0.01, 0.22, 0.035, 0.09, 0.28, 0x0f172a);
  addVoxelBox(group, 0, 0.045, 0.22, 0.03, 0.03, 0.28, 0xc084fc, 0x9333ea, 0.65);
  addVoxelBox(group, 0, 0.04, 0.42, 0.032, 0.08, 0.20, 0x1e1b4b);
  addVoxelBox(group, 0, 0.075, 0.43, 0.028, 0.03, 0.20, 0xd8b4fe, 0xa855f7, 0.75);
  addVoxelBox(group, 0, 0.08, 0.56, 0.026, 0.055, 0.14, 0xe9d5ff, 0xa855f7, 0.8);
  return group;
}

function buildVoxelHolyMace() {
  const group = new THREE.Group();
  // Golden-oak handle & radiant cross guard
  addVoxelBox(group, 0, 0, 0.12, 0.06, 0.06, 0.62, 0x78350f);
  addVoxelBox(group, 0, 0, -0.20, 0.09, 0.09, 0.06, 0xfacc15, 0xd97706, 0.35);
  addVoxelBox(group, 0, 0, 0.06, 0.08, 0.24, 0.065, 0xfbbf24, 0xf59e0b, 0.4);
  addVoxelBox(group, 0, 0, 0.40, 0.10, 0.10, 0.08, 0xfef3c7, 0xfbbf24, 0.35);
  // Heavy golden-white flanged holy mace head
  addVoxelBox(group, 0, 0, 0.60, 0.18, 0.18, 0.30, 0xfef9c3, 0xfacc15, 0.45);
  addVoxelBox(group, 0, 0.14, 0.60, 0.06, 0.10, 0.26, 0xffffff, 0xfde047, 0.55);
  addVoxelBox(group, 0, -0.14, 0.60, 0.06, 0.10, 0.26, 0xffffff, 0xfde047, 0.55);
  addVoxelBox(group, 0.14, 0, 0.60, 0.10, 0.06, 0.26, 0xffffff, 0xfde047, 0.55);
  addVoxelBox(group, -0.14, 0, 0.60, 0.10, 0.06, 0.26, 0xffffff, 0xfde047, 0.55);
  addVoxelBox(group, 0, 0, 0.80, 0.10, 0.10, 0.10, 0xfef08a, 0xfacc15, 0.65);
  return group;
}

function buildVoxelReaperScythe() {
  const group = new THREE.Group();
  // Long dark reaper pole
  addVoxelBox(group, 0, 0, 0.24, 0.055, 0.055, 1.38, 0x1e293b);
  addVoxelBox(group, 0, 0, -0.45, 0.08, 0.08, 0.07, 0x34d399, 0x059669, 0.45);
  addVoxelBox(group, 0, 0, 0.12, 0.07, 0.07, 0.14, 0x64748b);
  addVoxelBox(group, 0, 0, 0.88, 0.09, 0.11, 0.14, 0x064e3b, 0x10b981, 0.35);
  // Dramatic curved spectral-emerald scythe blade
  addVoxelBox(group, 0, -0.12, 0.92, 0.045, 0.20, 0.12, 0x065f46);
  addVoxelBox(group, 0, -0.14, 0.85, 0.035, 0.20, 0.06, 0x34d399, 0x10b981, 0.65);
  addVoxelBox(group, 0, -0.28, 0.86, 0.042, 0.16, 0.16, 0x065f46);
  addVoxelBox(group, 0, -0.30, 0.78, 0.032, 0.16, 0.07, 0x6ee7b7, 0x10b981, 0.75);
  addVoxelBox(group, 0, -0.44, 0.74, 0.038, 0.14, 0.18, 0x064e3b);
  addVoxelBox(group, 0, -0.46, 0.65, 0.03, 0.14, 0.07, 0x6ee7b7, 0x34d399, 0.8);
  addVoxelBox(group, 0, -0.58, 0.56, 0.032, 0.10, 0.18, 0xa7f3d0, 0x10b981, 0.85);
  return group;
}

function buildOffhandTwinDagger() {
  const group = new THREE.Group();
  addVoxelBox(group, 0, 0, -0.05, 0.048, 0.048, 0.17, 0x1e1b4b);
  addVoxelBox(group, 0, 0, -0.15, 0.072, 0.072, 0.05, 0xc084fc, 0x9333ea, 0.45);
  addVoxelBox(group, 0, 0, 0.05, 0.068, 0.18, 0.052, 0x4c1d95, 0x7c3aed, 0.35);
  addVoxelBox(group, 0, -0.01, 0.21, 0.032, 0.085, 0.27, 0x0f172a);
  addVoxelBox(group, 0, -0.045, 0.21, 0.028, 0.028, 0.27, 0xd8b4fe, 0xa855f7, 0.72);
  addVoxelBox(group, 0, -0.04, 0.40, 0.030, 0.075, 0.19, 0x1e1b4b);
  addVoxelBox(group, 0, -0.072, 0.41, 0.026, 0.028, 0.19, 0xf0abfc, 0xc026d3, 0.80);
  addVoxelBox(group, 0, -0.075, 0.53, 0.024, 0.05, 0.13, 0xf5d0fe, 0xc084fc, 0.85);
  return group;
}

function buildOffhandKiteShield() {
  const group = new THREE.Group();
  // Heavy dark-iron kite shield with magma-gold trim & beveled core
  addVoxelBox(group, 0.04, 0, 0.06, 0.07, 0.64, 0.44, 0x263244);
  addVoxelBox(group, 0.04, -0.34, 0.06, 0.065, 0.16, 0.30, 0x1e293b);
  addVoxelBox(group, 0.04, -0.45, 0.06, 0.06, 0.10, 0.16, 0x334155);
  // Gold rim plates
  addVoxelBox(group, 0.055, 0.31, 0.06, 0.06, 0.05, 0.46, 0xf59e0b, 0xb45309, 0.35);
  addVoxelBox(group, 0.055, 0, 0.28, 0.06, 0.62, 0.05, 0xf59e0b, 0xb45309, 0.35);
  addVoxelBox(group, 0.055, 0, -0.16, 0.06, 0.62, 0.05, 0xf59e0b, 0xb45309, 0.35);
  // Glowing ember boss
  addVoxelBox(group, 0.085, 0.04, 0.06, 0.05, 0.22, 0.18, 0xf97316, 0xea580c, 0.65);
  addVoxelBox(group, 0.10, 0.04, 0.06, 0.03, 0.10, 0.08, 0xfef08a, 0xfacc15, 0.80);
  return group;
}

function buildOffhandHuntingBlade() {
  const group = new THREE.Group();
  // Sleek cyan-edged offhand ranger dirk
  addVoxelBox(group, 0, 0, -0.05, 0.05, 0.05, 0.18, 0x5c3a21);
  addVoxelBox(group, 0, 0, -0.15, 0.075, 0.075, 0.05, 0xfbbf24);
  addVoxelBox(group, 0, 0, 0.05, 0.065, 0.20, 0.055, 0x0284c7, 0x0ea5e9, 0.3);
  addVoxelBox(group, 0, 0, 0.30, 0.032, 0.095, 0.46, 0x38bdf8, 0x0ea5e9, 0.45);
  addVoxelBox(group, 0, 0, 0.32, 0.04, 0.04, 0.42, 0xe0f2fe, 0x7dd3fc, 0.6);
  addVoxelBox(group, 0, 0, 0.56, 0.026, 0.06, 0.10, 0xbae6fd, 0x38bdf8, 0.55);
  return group;
}

function buildOffhandArcaneGrimoire() {
  const group = new THREE.Group();
  // Open arcane spellbook + floating glowing rune crystal
  addVoxelBox(group, 0, 0, 0.10, 0.34, 0.05, 0.26, 0x312e81, 0x1e1b4b, 0.3);
  addVoxelBox(group, -0.09, 0.03, 0.10, 0.15, 0.035, 0.22, 0xfef3c7, 0xfde68a, 0.25);
  addVoxelBox(group, 0.09, 0.03, 0.10, 0.15, 0.035, 0.22, 0xfef3c7, 0xfde68a, 0.25);
  addVoxelBox(group, 0, 0.02, 0.10, 0.04, 0.05, 0.26, 0xfbbf24, 0xd97706, 0.45);
  addVoxelBox(group, 0, 0.17, 0.10, 0.11, 0.16, 0.11, 0xc084fc, 0x9333ea, 0.85);
  addVoxelBox(group, 0, 0.17, 0.10, 0.15, 0.07, 0.15, 0x38bdf8, 0x0ea5e9, 0.75);
  return group;
}

function buildOffhandSanctumShield() {
  const group = new THREE.Group();
  // Radiant golden-white holy sanctum buckler
  addVoxelBox(group, 0.04, 0, 0.06, 0.06, 0.52, 0.40, 0xfef9c3, 0xfde047, 0.35);
  addVoxelBox(group, 0.055, 0, 0.06, 0.05, 0.56, 0.10, 0xfbbf24, 0xf59e0b, 0.55);
  addVoxelBox(group, 0.055, 0.06, 0.06, 0.05, 0.10, 0.44, 0xfbbf24, 0xf59e0b, 0.55);
  addVoxelBox(group, 0.085, 0.06, 0.06, 0.045, 0.16, 0.16, 0xffffff, 0xfef08a, 0.85);
  return group;
}

function buildOffhandSoulLantern() {
  const group = new THREE.Group();
  // Wrought-iron soul lantern + jade sickle spur
  addVoxelBox(group, 0, 0.04, 0.08, 0.05, 0.18, 0.05, 0x1e293b);
  addVoxelBox(group, 0, -0.06, 0.10, 0.19, 0.045, 0.19, 0x334155);
  addVoxelBox(group, 0, -0.26, 0.10, 0.19, 0.045, 0.19, 0x334155);
  addVoxelBox(group, 0, -0.16, 0.10, 0.13, 0.17, 0.13, 0x34d399, 0x10b981, 0.88);
  addVoxelBox(group, 0, -0.16, 0.10, 0.07, 0.11, 0.07, 0xa7f3d0, 0x6ee7b7, 0.95);
  // Curved jade sickle blade spur
  addVoxelBox(group, 0, 0.02, 0.24, 0.03, 0.08, 0.24, 0x065f46);
  addVoxelBox(group, 0, 0.05, 0.34, 0.028, 0.05, 0.18, 0x6ee7b7, 0x10b981, 0.78);
  return group;
}

function resolveWeaponType(rawWeapon) {
  const key = String(rawWeapon || "SWORD").toUpperCase();
  switch (key) {
    case "CROSSBOW":
      return "CROSSBOW";
    case "AXE":
    case "NETHERITE_AXE":
      return "AXE";
    case "STAFF":
    case "BLAZE_ROD":
      return "STAFF";
    case "DAGGER":
      return "DAGGER";
    case "MACE":
      return "MACE";
    case "SCYTHE":
    case "NETHERITE_HOE":
      return "SCYTHE";
    case "SWORD":
    case "DIAMOND_SWORD":
    default:
      return "SWORD";
  }
}

function resolveLeftWeaponKey(job, weaponType) {
  const j = String(job || "").trim().toLowerCase();
  if (j === "assassin" || j === "warrior" || j === "hunter" || j === "mage" || j === "priest" || j === "necromancer") {
    return j;
  }
  switch (weaponType) {
    case "DAGGER": return "assassin";
    case "AXE": return "warrior";
    case "STAFF": return "mage";
    case "MACE": return "priest";
    case "SCYTHE": return "necromancer";
    default: return "hunter";
  }
}

function hasNonZeroBonePose(bonePose) {
  if (!bonePose) return false;
  if (bonePose.space === "root") return true;
  const p = bonePose.pos || [0, 0, 0];
  const r = bonePose.rot || [0, 0, 0];
  const s = bonePose.scale || [1, 1, 1];
  return (
    Math.abs(Number(p[0]) || 0) > 1e-4 ||
    Math.abs(Number(p[1]) || 0) > 1e-4 ||
    Math.abs(Number(p[2]) || 0) > 1e-4 ||
    Math.abs(Number(r[0]) || 0) > 1e-4 ||
    Math.abs(Number(r[1]) || 0) > 1e-4 ||
    Math.abs(Number(r[2]) || 0) > 1e-4 ||
    Math.abs((Number(s[0]) || 1) - 1) > 1e-4 ||
    Math.abs((Number(s[1]) || 1) - 1) > 1e-4 ||
    Math.abs((Number(s[2]) || 1) - 1) > 1e-4
  );
}

function shouldShowLeftWeapon(motion, leftWeaponPose) {
  if (hasNonZeroBonePose(leftWeaponPose)) return true;
  const job = String(motion?.job || "").trim().toLowerCase();
  const clipId = String(motion?.id || "").trim().toLowerCase();
  return job === "assassin" || clipId === "warrior_guard" || clipId === "priest_aegis";
}

function motionHasAnyRootPos(motion) {
  const rootTrack = motion?.bones?.root;
  if (!Array.isArray(rootTrack) || rootTrack.length === 0) return false;
  for (const kf of rootTrack) {
    const p = kf?.pos;
    if (
      Array.isArray(p) &&
      (Math.abs(Number(p[0]) || 0) > 1e-5 ||
        Math.abs(Number(p[1]) || 0) > 1e-5 ||
        Math.abs(Number(p[2]) || 0) > 1e-5)
    ) {
      return true;
    }
  }
  return false;
}

function createRigHierarchy(
  skinMaterial,
  isGhost = false,
  ghostColor = 0x38bdf8,
  ghostOpacity = 0.25,
  armorMaterial = null
) {
  const mat = isGhost
    ? new THREE.MeshBasicMaterial({
        color: ghostColor,
        transparent: true,
        opacity: ghostOpacity,
        depthWrite: false,
      })
    : skinMaterial;

  const armorMeshes = [];

  const makeFullPart = (w, h, d, offsetY, u, v, boneName, useMat = mat, isArmor = false) => {
    const geom = new THREE.BoxGeometry(w, h, d);
    if (!isGhost) {
      const pw = isArmor ? Math.round((w - 0.06) * 16) : Math.round(w * 16);
      const ph = isArmor ? Math.round((h - (boneName === "body" ? 0.03 : 0.06)) * 16) : Math.round(h * 16);
      const pd = isArmor ? Math.round((d - 0.06) * 16) : Math.round(d * 16);
      applyMcBoxUv(geom, 64, 64, u, v, Math.max(1, pw), Math.max(1, ph), Math.max(1, pd));
    }
    const mesh = new THREE.Mesh(geom, useMat);
    mesh.position.set(0, offsetY, 0);
    if (!isGhost && boneName) mesh.userData.boneName = boneName;
    if (isArmor) {
      mesh.userData.isArmor = true;
      armorMeshes.push(mesh);
    }
    return mesh;
  };

  const makeSplitPart = (w, h, d, offsetY, u, v, isLower, boneName, useMat = mat, isArmor = false) => {
    const geom = new THREE.BoxGeometry(w, h, d);
    if (!isGhost) {
      applyMcSplitBoxUv(geom, 64, 64, u, v, 4, 12, 4, isLower);
    }
    const mesh = new THREE.Mesh(geom, useMat);
    mesh.position.set(0, offsetY, 0);
    if (!isGhost && boneName) mesh.userData.boneName = boneName;
    if (isArmor) {
      mesh.userData.isArmor = true;
      armorMeshes.push(mesh);
    }
    return mesh;
  };

  const makeJointCap = (w, h, d, u, v, boneName, useMat = mat, isArmor = false) => {
    const geom = new THREE.BoxGeometry(w, h, d);
    if (!isGhost) {
      applyMcJointCapUv(geom, 64, 64, u, v, 4, 4, 5);
    }
    const mesh = new THREE.Mesh(geom, useMat);
    mesh.position.set(0, 0, 0);
    if (!isGhost && boneName) mesh.userData.boneName = boneName;
    if (isArmor) {
      mesh.userData.isArmor = true;
      armorMeshes.push(mesh);
    }
    return mesh;
  };

  // Actor root hierarchy: actorRoot (ground pos) -> rootPivot (y=0.90 rot/scale) -> rigOrigin (y=-0.90)
  const actorRoot = new THREE.Group();
  const rootPivot = new THREE.Group();
  rootPivot.position.set(0, ROOT_ROTATION_PIVOT_Y, 0);
  actorRoot.add(rootPivot);

  const rigOrigin = new THREE.Group();
  rigOrigin.position.set(0, -ROOT_ROTATION_PIVOT_Y, 0);
  rootPivot.add(rigOrigin);

  // Torso FK pivot at hips (y = 0.75): head, rightArm, leftArm are children so body rotation bends upper body cleanly
  const bodyPivot = new THREE.Group();
  bodyPivot.position.set(0, 0.75, 0);
  const bodyMesh = makeFullPart(0.5, 0.75, 0.25, 0.375, 16, 16, "body");
  bodyPivot.add(bodyMesh);
  if (!isGhost && armorMaterial) {
    bodyPivot.add(makeFullPart(0.56, 0.78, 0.31, 0.375, 16, 16, "body", armorMaterial, true));
  }
  rigOrigin.add(bodyPivot);

  // Head pivot at neck (y = +0.75 above hips)
  const headPivot = new THREE.Group();
  headPivot.position.set(0, 0.75, 0);
  const headMesh = makeFullPart(0.5, 0.5, 0.5, 0.25, 0, 0, "head");
  headPivot.add(headMesh);
  if (!isGhost && armorMaterial) {
    headPivot.add(makeFullPart(0.56, 0.56, 0.56, 0.25, 0, 0, "head", armorMaterial, true));
  }
  bodyPivot.add(headPivot);

  // Right Arm (Split-UV Upper Arm 6px + Child Forearm 6px at Elbow)
  const rightArmPivot = new THREE.Group();
  rightArmPivot.position.set(-0.375, 0.625, 0);
  const rightUpperArmMesh = makeSplitPart(0.25, 0.375, 0.25, -0.0625, 40, 16, false, "rightArm");
  rightArmPivot.add(rightUpperArmMesh);
  if (!isGhost && armorMaterial) {
    rightArmPivot.add(makeSplitPart(0.31, 0.375, 0.31, -0.0625, 40, 16, false, "rightArm", armorMaterial, true));
  }
  bodyPivot.add(rightArmPivot);

  const rightForearmPivot = new THREE.Group();
  rightForearmPivot.position.set(0, -0.25, 0);
  const rightForearmMesh = makeSplitPart(0.248, 0.400, 0.248, -0.175, 40, 16, true, "rightForearm");
  rightForearmPivot.add(rightForearmMesh);
  rightForearmPivot.add(makeJointCap(0.246, 0.210, 0.246, 40, 16, "rightForearm"));
  if (!isGhost && armorMaterial) {
    rightForearmPivot.add(makeSplitPart(0.308, 0.400, 0.308, -0.175, 40, 16, true, "rightForearm", armorMaterial, true));
    rightForearmPivot.add(makeJointCap(0.304, 0.215, 0.304, 40, 16, "rightForearm", armorMaterial, true));
  }
  rightArmPivot.add(rightForearmPivot);

  // Left Arm (Split-UV Upper Arm 6px + Child Forearm 6px at Elbow)
  const leftArmPivot = new THREE.Group();
  leftArmPivot.position.set(0.375, 0.625, 0);
  const leftUpperArmMesh = makeSplitPart(0.25, 0.375, 0.25, -0.0625, 32, 48, false, "leftArm");
  leftArmPivot.add(leftUpperArmMesh);
  if (!isGhost && armorMaterial) {
    leftArmPivot.add(makeSplitPart(0.31, 0.375, 0.31, -0.0625, 32, 48, false, "leftArm", armorMaterial, true));
  }
  bodyPivot.add(leftArmPivot);

  const leftForearmPivot = new THREE.Group();
  leftForearmPivot.position.set(0, -0.25, 0);
  const leftForearmMesh = makeSplitPart(0.248, 0.400, 0.248, -0.175, 32, 48, true, "leftForearm");
  leftForearmPivot.add(leftForearmMesh);
  leftForearmPivot.add(makeJointCap(0.246, 0.210, 0.246, 32, 48, "leftForearm"));
  if (!isGhost && armorMaterial) {
    leftForearmPivot.add(makeSplitPart(0.308, 0.400, 0.308, -0.175, 32, 48, true, "leftForearm", armorMaterial, true));
    leftForearmPivot.add(makeJointCap(0.304, 0.215, 0.304, 32, 48, "leftForearm", armorMaterial, true));
  }
  leftArmPivot.add(leftForearmPivot);

  // Right Leg (Split-UV Thigh 6px + Child Shin 6px at Knee)
  const rightLegPivot = new THREE.Group();
  rightLegPivot.position.set(-0.125, 0.75, 0);
  const rightThighMesh = makeSplitPart(0.25, 0.375, 0.25, -0.1875, 0, 16, false, "rightLeg");
  rightLegPivot.add(rightThighMesh);
  if (!isGhost && armorMaterial) {
    rightLegPivot.add(makeSplitPart(0.31, 0.375, 0.31, -0.1875, 0, 16, false, "rightLeg", armorMaterial, true));
  }
  rigOrigin.add(rightLegPivot);

  const rightShinPivot = new THREE.Group();
  rightShinPivot.position.set(0, -0.375, 0);
  const rightShinMesh = makeSplitPart(0.248, 0.400, 0.248, -0.175, 0, 16, true, "rightShin");
  rightShinPivot.add(rightShinMesh);
  rightShinPivot.add(makeJointCap(0.246, 0.210, 0.246, 0, 16, "rightShin"));
  if (!isGhost && armorMaterial) {
    rightShinPivot.add(makeSplitPart(0.308, 0.400, 0.308, -0.175, 0, 16, true, "rightShin", armorMaterial, true));
    rightShinPivot.add(makeJointCap(0.304, 0.215, 0.304, 0, 16, "rightShin", armorMaterial, true));
  }
  rightLegPivot.add(rightShinPivot);

  // Left Leg (Split-UV Thigh 6px + Child Shin 6px at Knee)
  const leftLegPivot = new THREE.Group();
  leftLegPivot.position.set(0.125, 0.75, 0);
  const leftThighMesh = makeSplitPart(0.25, 0.375, 0.25, -0.1875, 16, 48, false, "leftLeg");
  leftLegPivot.add(leftThighMesh);
  if (!isGhost && armorMaterial) {
    leftLegPivot.add(makeSplitPart(0.31, 0.375, 0.31, -0.1875, 16, 48, false, "leftLeg", armorMaterial, true));
  }
  rigOrigin.add(leftLegPivot);

  const leftShinPivot = new THREE.Group();
  leftShinPivot.position.set(0, -0.375, 0);
  const leftShinMesh = makeSplitPart(0.248, 0.400, 0.248, -0.175, 16, 48, true, "leftShin");
  leftShinPivot.add(leftShinMesh);
  leftShinPivot.add(makeJointCap(0.246, 0.210, 0.246, 16, 48, "leftShin"));
  if (!isGhost && armorMaterial) {
    leftShinPivot.add(makeSplitPart(0.308, 0.400, 0.308, -0.175, 16, 48, true, "leftShin", armorMaterial, true));
    leftShinPivot.add(makeJointCap(0.304, 0.215, 0.304, 16, 48, "leftShin", armorMaterial, true));
  }
  leftLegPivot.add(leftShinPivot);

  // Main Weapon Pivot (attached to rightForearm wrist by default; reparents to actorRoot when space === "root")
  const weaponPivot = new THREE.Group();
  weaponPivot.position.set(0, -0.3125, 0.08);
  rightForearmPivot.add(weaponPivot);

  // Offhand Left Weapon Pivot (attached to leftForearm wrist by default; reparents to actorRoot when space === "root")
  const leftWeaponPivot = new THREE.Group();
  leftWeaponPivot.position.set(0, -0.3125, 0.08);
  leftWeaponPivot.visible = false;
  leftForearmPivot.add(leftWeaponPivot);

  let weaponMeshes = null;
  let leftWeaponMeshes = null;
  if (!isGhost) {
    weaponMeshes = {
      SWORD: buildVoxelDiamondSword(),
      CROSSBOW: buildVoxelCrossbow(),
      AXE: buildVoxelBattleAxe(),
      STAFF: buildVoxelArcaneStaff(),
      DAGGER: buildVoxelShadowDagger(),
      MACE: buildVoxelHolyMace(),
      SCYTHE: buildVoxelReaperScythe(),
    };
    for (const [key, mesh] of Object.entries(weaponMeshes)) {
      mesh.visible = key === "SWORD";
      mesh.traverse((child) => {
        if (child.isMesh) child.userData.boneName = "weapon";
      });
      weaponPivot.add(mesh);
    }

    leftWeaponMeshes = {
      assassin: buildOffhandTwinDagger(),
      warrior: buildOffhandKiteShield(),
      hunter: buildOffhandHuntingBlade(),
      mage: buildOffhandArcaneGrimoire(),
      priest: buildOffhandSanctumShield(),
      necromancer: buildOffhandSoulLantern(),
    };
    for (const [key, mesh] of Object.entries(leftWeaponMeshes)) {
      mesh.visible = key === "hunter";
      mesh.traverse((child) => {
        if (child.isMesh) child.userData.boneName = "leftWeapon";
      });
      leftWeaponPivot.add(mesh);
    }
  } else {
    const ghostWeapon = new THREE.Mesh(
      new THREE.BoxGeometry(0.06, 0.08, 0.65),
      mat
    );
    ghostWeapon.position.set(0, 0, 0.32);
    weaponPivot.add(ghostWeapon);

    const ghostLeftWeapon = new THREE.Mesh(
      new THREE.BoxGeometry(0.05, 0.07, 0.45),
      mat
    );
    ghostLeftWeapon.position.set(0, 0, 0.22);
    leftWeaponPivot.add(ghostLeftWeapon);
  }

  return {
    root: actorRoot,
    rootPivot,
    rigOrigin,
    armorMeshes,
    pivots: {
      root: rootPivot,
      head: headPivot,
      body: bodyPivot,
      rightArm: rightArmPivot,
      rightForearm: rightForearmPivot,
      leftArm: leftArmPivot,
      leftForearm: leftForearmPivot,
      rightLeg: rightLegPivot,
      rightShin: rightShinPivot,
      leftLeg: leftLegPivot,
      leftShin: leftShinPivot,
      weapon: weaponPivot,
      leftWeapon: leftWeaponPivot,
    },
    boneVisuals: {
      root: rootPivot,
      head: headMesh,
      body: bodyMesh,
      rightArm: rightUpperArmMesh,
      rightForearm: rightForearmMesh,
      leftArm: leftUpperArmMesh,
      leftForearm: leftForearmMesh,
      rightLeg: rightThighMesh,
      rightShin: rightShinMesh,
      leftLeg: leftThighMesh,
      leftShin: leftShinMesh,
      weapon: weaponPivot,
      leftWeapon: leftWeaponPivot,
    },
    basePositions: {
      root: new THREE.Vector3(0, 0, 0),
      head: new THREE.Vector3(0, 0.75, 0),
      body: new THREE.Vector3(0, 0.75, 0),
      rightArm: new THREE.Vector3(-0.375, 0.625, 0),
      rightForearm: new THREE.Vector3(0, -0.25, 0),
      leftArm: new THREE.Vector3(0.375, 0.625, 0),
      leftForearm: new THREE.Vector3(0, -0.25, 0),
      rightLeg: new THREE.Vector3(-0.125, 0.75, 0),
      rightShin: new THREE.Vector3(0, -0.375, 0),
      leftLeg: new THREE.Vector3(0.125, 0.75, 0),
      leftShin: new THREE.Vector3(0, -0.375, 0),
      weapon: new THREE.Vector3(0, -0.3125, 0.08),
      leftWeapon: new THREE.Vector3(0, -0.3125, 0.08),
    },
    weaponMeshes,
    leftWeaponMeshes,
  };
}

function applyPoseToRig(rig, pose, opts = {}) {
  const rootBone = pose?.root || { pos: [0, 0, 0], rot: [0, 0, 0], scale: [1, 1, 1] };
  const bodyBone = pose?.body || { pos: [0, 0, 0], rot: [0, 0, 0], scale: [1, 1, 1] };
  const rawRootPos = rootBone.pos || [0, 0, 0];
  const rawBodyPos = bodyBone.pos || [0, 0, 0];
  const rootPosNonZero =
    Math.abs(Number(rawRootPos[0]) || 0) > 1e-5 ||
    Math.abs(Number(rawRootPos[1]) || 0) > 1e-5 ||
    Math.abs(Number(rawRootPos[2]) || 0) > 1e-5;
  const useBodyAsRootFallback = !rootPosNonZero && !opts.hasAnyRootPos;
  const srcRootPos = useBodyAsRootFallback ? rawBodyPos : rawRootPos;
  const effectiveRootPos = [
    clamp(Number(srcRootPos[0]) || 0, -3.2, 3.2),
    clamp(Number(srcRootPos[1]) || 0, -3.2, 3.2),
    clamp(Number(srcRootPos[2]) || 0, -3.2, 3.2),
  ];
  const worldOff = opts.worldOffset || [0, 0, 0];
  rig.root.position.set(
    (Number(worldOff[0]) || 0) + effectiveRootPos[0],
    (Number(worldOff[1]) || 0) + effectiveRootPos[1],
    (Number(worldOff[2]) || 0) + effectiveRootPos[2]
  );

  const rootRot = rootBone.rot || [0, 0, 0];
  const rootRotVec = [
    Number(rootRot[0]) || 0,
    Number(rootRot[1]) || 0,
    Number(rootRot[2]) || 0,
  ];
  rig.rootPivot.rotation.set(deg2rad(rootRotVec[0]), deg2rad(rootRotVec[1]), deg2rad(rootRotVec[2]), "YXZ");
  const rs = rootBone.scale || [1, 1, 1];
  rig.rootPivot.scale.set(
    clamp(Number(rs[0]) || 1, 0.55, 1.85),
    clamp(Number(rs[1]) || 1, 0.55, 1.85),
    clamp(Number(rs[2]) || 1, 0.55, 1.85)
  );

  let weaponSpace = "hand";
  let leftWeaponSpace = "hand";

  for (const name of BONE_NAMES) {
    if (name === "root") continue;
    const pivot = rig.pivots[name];
    const base = rig.basePositions[name];
    if (!pivot || !base) continue;
    const bone = pose?.[name] || { pos: [0, 0, 0], rot: [0, 0, 0], scale: [1, 1, 1], space: "hand" };
    const p = bone.pos || [0, 0, 0];
    const r = bone.rot || [0, 0, 0];
    const s = bone.scale || [1, 1, 1];

    if (name === "weapon" || name === "leftWeapon") {
      const sp = String(bone.space || "hand").trim().toLowerCase() === "root" ? "root" : "hand";
      if (name === "weapon") weaponSpace = sp;
      else leftWeaponSpace = sp;
      const targetParent = sp === "root"
        ? rig.root
        : (name === "weapon" ? rig.pivots.rightForearm : rig.pivots.leftForearm);
      if (pivot.parent !== targetParent) {
        targetParent.add(pivot);
      }
      if (sp === "root") {
        pivot.position.set(Number(p[0]) || 0, Number(p[1]) || 0, Number(p[2]) || 0);
      } else {
        pivot.position.set(
          base.x + (Number(p[0]) || 0),
          base.y + (Number(p[1]) || 0),
          base.z + (Number(p[2]) || 0)
        );
      }
      pivot.rotation.set(deg2rad(r[0]), deg2rad(r[1]), deg2rad(r[2]), "YXZ");
      pivot.scale.set(
        clamp(Number(s[0]) || 1, 0.25, 3.0),
        clamp(Number(s[1]) || 1, 0.25, 3.0),
        clamp(Number(s[2]) || 1, 0.25, 3.0)
      );
      continue;
    }

    if (name === "body" && useBodyAsRootFallback) {
      pivot.position.set(base.x, base.y, base.z);
    } else {
      pivot.position.set(
        base.x + (Number(p[0]) || 0),
        base.y + (Number(p[1]) || 0),
        base.z + (Number(p[2]) || 0)
      );
    }
    pivot.rotation.set(deg2rad(r[0]), deg2rad(r[1]), deg2rad(r[2]), "YXZ");
    pivot.scale.set(
      clamp(Number(s[0]) || 1, 0.25, 3.0),
      clamp(Number(s[1]) || 1, 0.25, 3.0),
      clamp(Number(s[2]) || 1, 0.25, 3.0)
    );
  }

  rig.root.updateMatrixWorld(true);
  return {
    rootOffset: effectiveRootPos,
    rootRot: rootRotVec,
    weaponSpace,
    leftWeaponSpace,
  };
}

function dampenAfterimageBone(bone, rotScale, posScale = 0) {
  const p = bone?.pos || [0, 0, 0];
  const r = bone?.rot || [0, 0, 0];
  const s = bone?.scale || [1, 1, 1];
  return {
    pos: [p[0] * posScale, p[1] * posScale, p[2] * posScale],
    rot: [r[0] * rotScale, r[1] * rotScale, r[2] * rotScale],
    scale: [...s],
    space: bone?.space || "hand",
  };
}

function stabilizeAfterimagePose(pose) {
  return {
    ...pose,
    root: dampenAfterimageBone(pose?.root, 0.85, 0.55),
    body: dampenAfterimageBone(pose?.body, 0.45, 0.15),
    head: dampenAfterimageBone(pose?.head, 0.55, 0),
    rightArm: dampenAfterimageBone(pose?.rightArm, 0.60, 0),
    rightForearm: dampenAfterimageBone(pose?.rightForearm, 0.75, 0),
    leftArm: dampenAfterimageBone(pose?.leftArm, 0.60, 0),
    leftForearm: dampenAfterimageBone(pose?.leftForearm, 0.75, 0),
    rightLeg: dampenAfterimageBone(pose?.rightLeg, 0.60, 0),
    rightShin: dampenAfterimageBone(pose?.rightShin, 0.75, 0),
    leftLeg: dampenAfterimageBone(pose?.leftLeg, 0.60, 0),
    leftShin: dampenAfterimageBone(pose?.leftShin, 0.75, 0),
    weapon: dampenAfterimageBone(pose?.weapon, 0.85, 0.85),
    leftWeapon: dampenAfterimageBone(pose?.leftWeapon, 0.85, 0.85),
  };
}

function createDummyTarget(x = 0, y = 0, z = 3.0) {
  const group = new THREE.Group();
  group.position.set(x, y, z);

  const postMat = new THREE.MeshLambertMaterial({ color: 0x334155 });
  const armorMat = new THREE.MeshLambertMaterial({ color: 0x475569 });
  const coreMat = new THREE.MeshBasicMaterial({ color: 0xf43f5e });

  const base = new THREE.Mesh(new THREE.BoxGeometry(0.7, 0.12, 0.7), postMat);
  base.position.set(0, 0.06, 0);
  group.add(base);

  const stand = new THREE.Mesh(new THREE.BoxGeometry(0.16, 0.85, 0.16), postMat);
  stand.position.set(0, 0.5, 0);
  group.add(stand);

  const torso = new THREE.Mesh(new THREE.BoxGeometry(0.55, 0.75, 0.3), armorMat);
  torso.position.set(0, 1.15, 0);
  group.add(torso);

  const core = new THREE.Mesh(new THREE.BoxGeometry(0.18, 0.18, 0.32), coreMat);
  core.position.set(0, 1.18, 0);
  group.add(core);

  const arms = new THREE.Mesh(new THREE.BoxGeometry(1.05, 0.18, 0.18), armorMat);
  arms.position.set(0, 1.32, 0);
  group.add(arms);

  const head = new THREE.Mesh(new THREE.BoxGeometry(0.46, 0.46, 0.46), armorMat);
  head.position.set(0, 1.78, 0);
  group.add(head);

  const eyeL = new THREE.Mesh(new THREE.BoxGeometry(0.08, 0.06, 0.02), coreMat);
  eyeL.position.set(-0.1, 1.80, -0.235);
  const eyeR = eyeL.clone();
  eyeR.position.x = 0.1;
  group.add(eyeL, eyeR);

  return group;
}

export class CombatViewer3D {
  constructor(canvas, cutinDom, hudDom, onUserOrbit, onSelectBone) {
    this.canvas = canvas;
    this.cutinDom = cutinDom;
    this.hudDom = hudDom;
    this.onUserOrbit = onUserOrbit;
    this.onSelectBone = onSelectBone;
    this.selectedBone = null;
    this.lastPose = null;
    this.lastWeaponType = "SWORD";
    this.lastLeftWeaponType = "hunter";
    this.armorVisible = true;
    this._leftWeaponVisible = false;
    this._weaponSpace = "hand";
    this._leftWeaponSpace = "hand";
    this._activeRollDelta = 0;
    this._activeCameraMode = "";
    this._lastRootOffset = [0, 0, 0];
    this._lastRootRot = [0, 0, 0];

    this.preset = "right_shoulder";
    this._customFreeCamera = false;
    this.showOnion = false;
    this.showHitbox = true;
    this.applyCameraFx = true;

    this.renderer = new THREE.WebGLRenderer({
      canvas,
      antialias: true,
      preserveDrawingBuffer: true,
      alpha: false,
    });
    this.renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));

    this.scene = new THREE.Scene();
    this.scene.background = new THREE.Color(0x0d131d);
    this.scene.fog = new THREE.Fog(0x0d131d, 10, 26);

    this.camera = new THREE.PerspectiveCamera(62, 16 / 9, 0.05, 60);
    this.controls = new OrbitControls(this.camera, canvas);
    this.controls.enableDamping = false;
    this.controls.target.set(0, 1.15, 1.2);
    this._onControlStart = () => {
      if (this.preset !== "free") {
        this.preset = "free";
        if (this.onUserOrbit) this.onUserOrbit("free");
      }
    };
    this.controls.addEventListener("start", this._onControlStart);

    // Studio lighting
    const hemi = new THREE.HemisphereLight(0xdbeafe, 0x1e293b, 0.95);
    const key = new THREE.DirectionalLight(0xffffff, 1.05);
    key.position.set(3.5, 6.0, 4.5);
    const rim = new THREE.DirectionalLight(0x38bdf8, 0.55);
    rim.position.set(-4.0, 3.0, -3.5);
    this.scene.add(hemi, key, rim);

    // Floor & Grid
    const floor = new THREE.Mesh(
      new THREE.PlaneGeometry(32, 32),
      new THREE.MeshLambertMaterial({ color: 0x0f1724 })
    );
    floor.rotation.x = -Math.PI / 2;
    floor.position.y = -0.005;
    this.scene.add(floor);

    const grid = new THREE.GridHelper(24, 24, 0x2a3b55, 0x182234);
    this.scene.add(grid);

    // Target dummy at z = +3.0 (z = +2.40 on mage_chain_lightning) + 2 secondary dummies visible only on mage_chain_lightning
    this.dummy = createDummyTarget(0, 0, 3.0);
    this.chainDummy2 = createDummyTarget(-1.25, 0, 2.15);
    this.chainDummy2.visible = false;
    this.chainDummy3 = createDummyTarget(-2.20, 0, 2.85);
    this.chainDummy3.visible = false;
    this.scene.add(this.dummy, this.chainDummy2, this.chainDummy3);

    // Procedural skin texture
    const defaultSkinCanvas = createProceduralHunterSkinCanvas();
    this.skinTexture = new THREE.CanvasTexture(defaultSkinCanvas);
    this.skinTexture.magFilter = THREE.NearestFilter;
    this.skinTexture.minFilter = THREE.NearestFilter;
    this.skinTexture.generateMipmaps = false;

    this.skinMaterial = new THREE.MeshLambertMaterial({
      map: this.skinTexture,
      transparent: false,
    });

    // Procedural Split-UV MC armor overlay texture (+0.03 inflation, no Z-fighting)
    const armorCanvas = createProceduralArmorCanvas();
    this.armorTexture = new THREE.CanvasTexture(armorCanvas);
    this.armorTexture.magFilter = THREE.NearestFilter;
    this.armorTexture.minFilter = THREE.NearestFilter;
    this.armorTexture.generateMipmaps = false;

    this.armorMaterial = new THREE.MeshLambertMaterial({
      map: this.armorTexture,
      transparent: true,
      alphaTest: 0.1,
      depthWrite: true,
      side: THREE.FrontSide,
      polygonOffset: true,
      polygonOffsetFactor: -1,
      polygonOffsetUnits: -1,
    });

    this.heroRig = createRigHierarchy(this.skinMaterial, false, 0x38bdf8, 0.25, this.armorMaterial);
    this.setArmorVisible(true);
    this.scene.add(this.heroRig.root);

    // Onion skin ghosts (-4, -2 cyan, +2, +4 amber)
    this.onionSpecs = [
      { offset: -4, color: 0x38bdf8, opacity: 0.18 },
      { offset: -2, color: 0x38bdf8, opacity: 0.34 },
      { offset: 2, color: 0xfbbf24, opacity: 0.34 },
      { offset: 4, color: 0xfbbf24, opacity: 0.18 },
    ].map((spec) => {
      const rig = createRigHierarchy(null, true, spec.color, spec.opacity);
      rig.root.visible = false;
      this.scene.add(rig.root);
      return { ...spec, rig };
    });

    // Dynamic VFX groups (V4 layered render order)
    this.decalGroup = new THREE.Group();
    this.decalGroup.renderOrder = 1;
    this.meshGroup = new THREE.Group();
    this.meshGroup.renderOrder = 2;
    this.afterimageGroup = new THREE.Group();
    this.afterimageGroup.renderOrder = 2;
    this.trailGroup = new THREE.Group();
    this.trailGroup.renderOrder = 3;
    this.particleGroup = new THREE.Group();
    this.particleGroup.renderOrder = 4;
    this.bloomGroup = new THREE.Group();
    this.bloomGroup.renderOrder = 5;
    this.hitboxGroup = new THREE.Group();
    this.hitboxGroup.renderOrder = 6;
    this.scene.add(
      this.decalGroup,
      this.meshGroup,
      this.afterimageGroup,
      this.trailGroup,
      this.particleGroup,
      this.bloomGroup,
      this.hitboxGroup
    );

    // V4 Lv3 afterimage ghost rig pool (3 crisp shaded depthWrite:true humanoid silhouettes, back-to-front renderOrder 10/11/12)
    this.afterimageRigs = [
      { opacity: 0.52, renderOrder: 12 },
      { opacity: 0.36, renderOrder: 11 },
      { opacity: 0.20, renderOrder: 10 },
    ].map(({ opacity, renderOrder }) => {
      const rig = createRigHierarchy(null, true, 0x38bdf8, opacity);
      rig.root.visible = false;
      rig.root.renderOrder = renderOrder;
      const oldMat = rig.boneVisuals.body.material;
      const ghostMat = new THREE.MeshLambertMaterial({
        color: 0x38bdf8,
        emissive: 0x38bdf8,
        emissiveIntensity: 0.45,
        transparent: true,
        opacity,
        depthWrite: true,
        side: THREE.FrontSide,
        blending: THREE.NormalBlending,
      });
      rig.root.traverse((obj) => {
        if (obj.isMesh) {
          obj.material = ghostMat;
          obj.renderOrder = renderOrder;
        }
      });
      if (oldMat) oldMat.dispose();
      rig.ghostMaterial = ghostMat;
      this.afterimageGroup.add(rig.root);
      return rig;
    });

    // Bone selection highlight & raycasting
    this.boneHighlight = new THREE.BoxHelper(this.heroRig.boneVisuals.head, 0x22d3ee);
    this.boneHighlight.visible = false;
    this.boneHighlight.material.transparent = true;
    this.boneHighlight.material.opacity = 0.78;
    this.scene.add(this.boneHighlight);
    this.raycaster = new THREE.Raycaster();
    this._bindBoneClickSelect();

    // V4 real pixel-art PNG atlas textures & stats
    this._v4TexturesLoaded = false;
    this._v4TexturesPending = 4;
    this._v4TextureErrors = [];
    this._lastRenderArgs = null;
    this._v4Stats = {
      decalCount: 0,
      meshCount: 0,
      bloomCount: 0,
      afterimageCount: 0,
      particleCount: 0,
      trailCount: 0,
    };
    this.impactFlashEl = typeof document !== "undefined" ? document.getElementById("impactFlashOverlay") : null;

    const texLoader = new THREE.TextureLoader();
    const loadV4Tex = (url, opts) => {
      const applyTexProps = (t) => {
        t.generateMipmaps = false;
        t.minFilter = opts.filter;
        t.magFilter = opts.filter;
        t.anisotropy = 1;
        t.wrapS = opts.wrapS ?? THREE.ClampToEdgeWrapping;
        t.wrapT = opts.wrapT ?? THREE.ClampToEdgeWrapping;
        if ("colorSpace" in t && THREE.SRGBColorSpace) {
          t.colorSpace = THREE.SRGBColorSpace;
        }
        t.needsUpdate = true;
      };
      const tex = texLoader.load(
        url,
        (loaded) => {
          applyTexProps(loaded);
          this._v4TexturesPending -= 1;
          if (this._v4TexturesPending <= 0 && this._v4TextureErrors.length === 0) {
            this._v4TexturesLoaded = true;
            if (this._lastRenderArgs && !this._disposed) {
              this.renderFrame(...this._lastRenderArgs);
            }
          }
        },
        undefined,
        (err) => {
          this._v4TextureErrors.push({ url, err });
          this._v4TexturesPending -= 1;
        }
      );
      applyTexProps(tex);
      return tex;
    };

    this.particleAtlasTexture = loadV4Tex("/textures/vfx/particle_atlas.png", {
      filter: THREE.NearestFilter,
    });
    this.trailAtlasTexture = loadV4Tex("/textures/vfx/trail_atlas.png", {
      filter: THREE.NearestFilter,
      wrapS: THREE.RepeatWrapping,
      wrapT: THREE.ClampToEdgeWrapping,
    });
    this.decalAtlasTexture = loadV4Tex("/textures/vfx/decal_atlas.png", {
      filter: THREE.NearestFilter,
    });
    this.glowHaloTexture = loadV4Tex("/textures/vfx/glow_halo.png", {
      filter: THREE.LinearFilter,
    });

    if (typeof window !== "undefined") {
      window.__studioViewer = this;
    }
    queueMicrotask(() => {
      if (typeof window !== "undefined") {
        window.__studioViewer = this;
        if (window.__COMBAT_STUDIO__) {
          window.__COMBAT_STUDIO__.getV4Stats = () => this.getV4Stats();
          window.__COMBAT_STUDIO__.getV2RigStats = () => this.getV2RigStats();
        }
      }
    });

    this.applyPreset("right_shoulder");
    this.resize();
  }

  _bindBoneClickSelect() {
    let downPos = null;
    this._onCanvasPointerDown = (e) => {
      if (e.button !== 0) {
        downPos = null;
        return;
      }
      downPos = { x: e.clientX, y: e.clientY };
    };
    this._onCanvasPointerUp = (e) => {
      if (e.button !== 0 || !downPos) return;
      const dist = Math.hypot(e.clientX - downPos.x, e.clientY - downPos.y);
      downPos = null;
      if (dist >= 5) return;

      const rect = this.canvas.getBoundingClientRect();
      if (rect.width <= 0 || rect.height <= 0) return;
      const ndc = new THREE.Vector2(
        ((e.clientX - rect.left) / rect.width) * 2 - 1,
        -((e.clientY - rect.top) / rect.height) * 2 + 1
      );
      this.raycaster.setFromCamera(ndc, this.camera);
      const hits = this.raycaster.intersectObject(this.heroRig.root, true);
      for (const hit of hits) {
        const boneName = hit.object?.userData?.boneName;
        if (!boneName) continue;
        let vis = true;
        let cur = hit.object;
        while (cur) {
          if (!cur.visible) { vis = false; break; }
          cur = cur.parent;
        }
        if (!vis) continue;
        this.setSelectedBone(boneName);
        if (this.onSelectBone) this.onSelectBone(boneName);
        return;
      }
    };
    this.canvas.addEventListener("pointerdown", this._onCanvasPointerDown);
    this.canvas.addEventListener("pointerup", this._onCanvasPointerUp);
  }

  setSelectedBone(boneName) {
    this.selectedBone = BONE_NAMES.includes(boneName) ? boneName : null;
    this._updateBoneHighlight();
  }

  setArmorVisible(visible) {
    this.armorVisible = Boolean(visible);
    if (this.heroRig?.armorMeshes) {
      for (const mesh of this.heroRig.armorMeshes) {
        mesh.visible = this.armorVisible;
      }
    }
    return this.armorVisible;
  }

  getV2RigStats() {
    return {
      boneCount: BONE_NAMES.length,
      splitLimbs: true,
      armorVisible: Boolean(this.armorVisible),
      hasLeftWeapon: Boolean(this._leftWeaponVisible),
      weaponSpace: this._weaponSpace || "hand",
      leftWeaponSpace: this._leftWeaponSpace || "hand",
      rollDelta: Number(this._activeRollDelta) || 0,
      activeCameraMode: this._activeCameraMode || "",
      rootOffset: [...this._lastRootOffset],
      rootRot: [...this._lastRootRot],
    };
  }

  _updateBoneHighlight() {
    if (!this.boneHighlight) return;
    if (!this.selectedBone) {
      this.boneHighlight.visible = false;
      return;
    }
    let target;
    if (this.selectedBone === "weapon") {
      target = this.heroRig.weaponMeshes?.[this.lastWeaponType] || this.heroRig.pivots.weapon;
    } else if (this.selectedBone === "leftWeapon") {
      target = this.heroRig.leftWeaponMeshes?.[this.lastLeftWeaponType] || this.heroRig.pivots.leftWeapon;
    } else {
      target = this.heroRig.boneVisuals?.[this.selectedBone];
    }
    if (!target) {
      this.boneHighlight.visible = false;
      return;
    }
    this.boneHighlight.setFromObject(target);
    this.boneHighlight.visible = true;
  }

  resize() {
    const rect = this.canvas.parentElement.getBoundingClientRect();
    const w = Math.max(64, Math.floor(rect.width));
    const h = Math.max(64, Math.floor(rect.height));
    this.renderer.setSize(w, h, false);
    this.camera.aspect = w / h;
    this.camera.updateProjectionMatrix();
  }

  setSkinFromImage(img) {
    const c = document.createElement("canvas");
    c.width = 64;
    c.height = 64;
    const ctx = c.getContext("2d");
    ctx.imageSmoothingEnabled = false;
    ctx.drawImage(img, 0, 0);
    // Legacy 64x32 skin conversion: mirror right leg/arm to left leg/arm areas
    if (img.height === 32) {
      ctx.drawImage(img, 0, 16, 16, 16, 16, 48, 16, 16);
      ctx.drawImage(img, 40, 16, 16, 16, 32, 48, 16, 16);
    }
    this.skinTexture.image = c;
    this.skinTexture.needsUpdate = true;
  }

  applyPreset(preset) {
    if (preset === "free" && this._customFreeCamera) {
      this.preset = "free";
      this.camera.updateProjectionMatrix();
      this.controls.update();
      return;
    }
    this.preset = preset;
    this._customFreeCamera = false;
    this.camera.up.set(0, 1, 0);
    this.camera.fov = 62;
    switch (preset) {
      case "first_person":
        this.camera.position.set(0, 1.56, 0.26);
        this.controls.target.set(0, 1.35, 3.0);
        break;
      case "right_shoulder":
        // Facing +Z: character right is -X
        this.camera.position.set(-0.95, 1.62, -3.25);
        this.controls.target.set(-0.05, 1.0, 2.4);
        break;
      case "left_shoulder":
        this.camera.position.set(0.95, 1.62, -3.25);
        this.controls.target.set(0.05, 1.0, 2.4);
        break;
      case "front":
        this.camera.position.set(0.35, 1.42, 2.35);
        this.controls.target.set(0, 1.15, 0.0);
        break;
      case "side":
        this.camera.position.set(-3.7, 1.35, 1.1);
        this.controls.target.set(0, 1.15, 1.1);
        break;
      case "top":
        this.camera.position.set(0, 5.4, 1.2);
        this.controls.target.set(0, 0.8, 1.25);
        break;
      case "free":
      default:
        this.camera.position.set(-2.5, 2.1, -2.9);
        this.controls.target.set(0, 1.15, 1.1);
        break;
    }
    this.camera.updateProjectionMatrix();
    this.controls.update();
  }

  setCameraView(pos, target) {
    const p = Array.isArray(pos) ? pos : [pos?.x, pos?.y, pos?.z];
    const t = Array.isArray(target) ? target : [target?.x, target?.y, target?.z];
    if (
      p.length < 3 ||
      t.length < 3 ||
      !p.slice(0, 3).every((v) => Number.isFinite(Number(v))) ||
      !t.slice(0, 3).every((v) => Number.isFinite(Number(v)))
    ) {
      return false;
    }
    this.preset = "free";
    this._customFreeCamera = true;
    this.camera.up.set(0, 1, 0);
    this.camera.fov = 62;
    this.camera.position.set(Number(p[0]), Number(p[1]), Number(p[2]));
    this.controls.target.set(Number(t[0]), Number(t[1]), Number(t[2]));
    this.camera.updateProjectionMatrix();
    this.controls.update();
    if (this.onUserOrbit) this.onUserOrbit("free");
    return true;
  }

  resolveWorldAnchor(anchor) {
    const v = new THREE.Vector3();
    const key = String(anchor || "weapon").trim().toLowerCase();
    if (key === "weapon") {
      this.heroRig.pivots.weapon.getWorldPosition(v);
      return [v.x, v.y, v.z];
    }
    if (key === "leftweapon" || key === "left_weapon") {
      this.heroRig.pivots.leftWeapon.getWorldPosition(v);
      return [v.x, v.y, v.z];
    }
    if (key === "rightforearm" || key === "right_forearm" || key === "righthand" || key === "right_hand" || key === "hand") {
      v.set(0, -0.3125, 0.08).applyMatrix4(this.heroRig.pivots.rightForearm.matrixWorld);
      return [v.x, v.y, v.z];
    }
    if (key === "rightarm" || key === "right_arm") {
      v.set(0, -0.3125, 0.08).applyMatrix4(this.heroRig.pivots.rightForearm.matrixWorld);
      return [v.x, v.y, v.z];
    }
    if (key === "leftarm" || key === "left_arm" || key === "leftforearm" || key === "left_forearm" || key === "lefthand" || key === "left_hand") {
      v.set(0, -0.3125, 0.08).applyMatrix4(this.heroRig.pivots.leftForearm.matrixWorld);
      return [v.x, v.y, v.z];
    }
    if (key === "rightshin" || key === "right_shin" || key === "rightfoot" || key === "right_foot") {
      v.set(0, -0.375, 0).applyMatrix4(this.heroRig.pivots.rightShin.matrixWorld);
      return [v.x, v.y, v.z];
    }
    if (key === "leftshin" || key === "left_shin" || key === "leftfoot" || key === "left_foot") {
      v.set(0, -0.375, 0).applyMatrix4(this.heroRig.pivots.leftShin.matrixWorld);
      return [v.x, v.y, v.z];
    }
    if (key === "rightleg" || key === "right_leg") {
      this.heroRig.pivots.rightShin.getWorldPosition(v);
      return [v.x, v.y, v.z];
    }
    if (key === "leftleg" || key === "left_leg") {
      this.heroRig.pivots.leftShin.getWorldPosition(v);
      return [v.x, v.y, v.z];
    }
    if (key === "head") {
      v.set(0, 0.25, 0).applyMatrix4(this.heroRig.pivots.head.matrixWorld);
      return [v.x, v.y, v.z];
    }
    if (key === "body" || key === "torso") {
      v.set(0, 0.375, 0).applyMatrix4(this.heroRig.pivots.body.matrixWorld);
      return [v.x, v.y, v.z];
    }
    if (key === "feet") {
      const rFoot = new THREE.Vector3(0, -0.375, 0).applyMatrix4(this.heroRig.pivots.rightShin.matrixWorld);
      const lFoot = new THREE.Vector3(0, -0.375, 0).applyMatrix4(this.heroRig.pivots.leftShin.matrixWorld);
      return [
        0.5 * (rFoot.x + lFoot.x),
        Math.max(0.05, 0.5 * (rFoot.y + lFoot.y)),
        0.5 * (rFoot.z + lFoot.z),
      ];
    }
    if (key === "root" || key === "actorroot" || key === "actor_root") {
      this.heroRig.rootPivot.getWorldPosition(v);
      return [v.x, v.y, v.z];
    }
    if (key === "target") {
      return this.dummy
        ? [this.dummy.position.x, 1.15, this.dummy.position.z]
        : [0, 1.15, 3.0];
    }
    return [0, 1.0, 0];
  }

  _getAnchorWorldPos(anchor) {
    return this.resolveWorldAnchor(anchor);
  }

  _clearGroup(group) {
    if (!group) return;
    while (group.children.length > 0) {
      const child = group.children[group.children.length - 1];
      group.remove(child);
      if (child.geometry) child.geometry.dispose();
      if (child.material) {
        if (Array.isArray(child.material)) {
          for (const mat of child.material) mat.dispose();
        } else {
          child.material.dispose();
        }
      }
    }
  }

  dispose() {
    if (this._disposed) return;
    this._disposed = true;
    if (this.controls && this._onControlStart) {
      this.controls.removeEventListener("start", this._onControlStart);
    }
    if (this.canvas) {
      if (this._onCanvasPointerDown) this.canvas.removeEventListener("pointerdown", this._onCanvasPointerDown);
      if (this._onCanvasPointerUp) this.canvas.removeEventListener("pointerup", this._onCanvasPointerUp);
    }
    if (this.controls) this.controls.dispose();
    this._clearGroup(this.decalGroup);
    this._clearGroup(this.meshGroup);
    this._clearGroup(this.trailGroup);
    this._clearGroup(this.particleGroup);
    this._clearGroup(this.bloomGroup);
    this._clearGroup(this.hitboxGroup);
    if (this.skinTexture) this.skinTexture.dispose();
    if (this.armorTexture) this.armorTexture.dispose();
    if (this.particleAtlasTexture) this.particleAtlasTexture.dispose();
    if (this.trailAtlasTexture) this.trailAtlasTexture.dispose();
    if (this.decalAtlasTexture) this.decalAtlasTexture.dispose();
    if (this.glowHaloTexture) this.glowHaloTexture.dispose();
    if (this.scene) {
      this.scene.traverse((obj) => {
        if (obj.geometry) obj.geometry.dispose();
        if (obj.material) {
          if (Array.isArray(obj.material)) {
            for (const mat of obj.material) mat.dispose();
          } else {
            obj.material.dispose();
          }
        }
      });
    }
    if (this.renderer) this.renderer.dispose();
  }

  getV4Stats() {
    return {
      texturesLoaded: Boolean(this._v4TexturesLoaded),
      decalCount: this._v4Stats.decalCount,
      meshCount: this._v4Stats.meshCount,
      bloomCount: this._v4Stats.bloomCount,
      afterimageCount: this._v4Stats.afterimageCount,
      particleCount: this._v4Stats.particleCount,
      trailCount: this._v4Stats.trailCount,
    };
  }

  renderFrame(motion, frame, trackVisibility = {}) {
    if (!motion) return;
    const vis = {
      bones: trackVisibility.bones !== false,
      trails: trackVisibility.trails !== false,
      particles: trackVisibility.particles !== false,
      hitboxes: trackVisibility.hitboxes !== false,
      camera: trackVisibility.camera !== false,
      cutin: trackVisibility.cutin !== false,
      sounds: trackVisibility.sounds !== false,
    };
    this._lastRenderArgs = [motion, frame, vis];
    if (typeof window !== "undefined") {
      window.__studioViewer = this;
      if (window.__COMBAT_STUDIO__) {
        window.__COMBAT_STUDIO__.getV4Stats = () => this.getV4Stats();
        window.__COMBAT_STUDIO__.getV2RigStats = () => this.getV2RigStats();
      }
    }

    const weaponType = resolveWeaponType(motion.weapon);
    this.lastWeaponType = weaponType;
    if (this.heroRig.weaponMeshes) {
      for (const [key, mesh] of Object.entries(this.heroRig.weaponMeshes)) {
        mesh.visible = key === weaponType;
      }
    }
    const leftWeaponKey = resolveLeftWeaponKey(motion.job, weaponType);
    this.lastLeftWeaponType = leftWeaponKey;
    if (this.heroRig.leftWeaponMeshes) {
      for (const [key, mesh] of Object.entries(this.heroRig.leftWeaponMeshes)) {
        mesh.visible = key === leftWeaponKey;
      }
    }
    const isChainLightning = String(motion.id || "").toLowerCase() === "mage_chain_lightning";
    if (this.dummy) this.dummy.position.set(0, 0, isChainLightning ? 2.40 : 3.0);
    if (this.chainDummy2) this.chainDummy2.visible = isChainLightning;
    if (this.chainDummy3) this.chainDummy3.visible = isChainLightning;

    // 0. Cut-in & Camera FIRST so camera-facing billboards use THIS frame's camera basis
    const activeCutins = vis.cutin ? getActiveSpans(motion.cutin, frame) : [];
    const activeCutin = activeCutins.length > 0 ? activeCutins[0] : null;
    this._updateCutinOverlay(activeCutin);
    this._applyFrameCamera(motion, frame, activeCutin, vis.camera);
    this.camera.updateMatrixWorld(true);

    // 1. Bones (13-bone V2 FK + Split-UV limbs + Dual/Detached/Scaled Weapons)
    const pose = vis.bones
      ? evaluatePose(motion, frame)
      : evaluatePose({ bones: {} }, 0);
    this.lastPose = pose;
    const hasAnyRootPos = vis.bones && motionHasAnyRootPos(motion);
    const showLeft = vis.bones && shouldShowLeftWeapon(motion, pose.leftWeapon);
    this._leftWeaponVisible = showLeft;
    if (this.heroRig.pivots.leftWeapon) {
      this.heroRig.pivots.leftWeapon.visible = showLeft;
    }
    const rigState = applyPoseToRig(this.heroRig, pose, { hasAnyRootPos });
    this._weaponSpace = rigState.weaponSpace;
    this._leftWeaponSpace = rigState.leftWeaponSpace;
    this._lastRootOffset = rigState.rootOffset;
    this._lastRootRot = rigState.rootRot;

    // 2. Onion skin
    for (const spec of this.onionSpecs) {
      const gf = frame + spec.offset;
      if (this.showOnion && vis.bones && gf >= 0 && gf <= motion.totalFrames) {
        const gPose = evaluatePose(motion, gf);
        spec.rig.root.visible = true;
        if (spec.rig.pivots.leftWeapon) {
          spec.rig.pivots.leftWeapon.visible = shouldShowLeftWeapon(motion, gPose.leftWeapon);
        }
        applyPoseToRig(spec.rig, gPose, { hasAnyRootPos });
      } else {
        spec.rig.root.visible = false;
      }
    }

    // 2b. V4 Lv3 Afterimage Ghost Clones (mobility clips, V2 13-bone articulated)
    const afterimageCount = this._renderAfterimages(motion, frame, vis, hasAnyRootPos);

    // 3. V4 Layer 1 Trails (+ Lv3 multi-target chain lightning preview)
    this._clearGroup(this.trailGroup);
    let trailCount = 0;
    if (vis.trails) {
      const activeTrails = getActiveSpans(motion.trails, frame);
      for (const tr of activeTrails) {
        trailCount += this._renderTrail(motion, tr, frame, hasAnyRootPos);
      }
      applyPoseToRig(this.heroRig, pose, { hasAnyRootPos });
    }

    // 4. V4 Layer 2 Atlas & Velocity-Stretched Particle Billboards (particle_atlas.png)
    this._clearGroup(this.particleGroup);
    const particleCount = vis.particles
      ? this._renderParticles(motion, frame)
      : 0;

    // 5. V4 Layer 3 Ground Decals (decal_atlas.png 2x2)
    this._clearGroup(this.decalGroup);
    const vfxEnabled = Boolean(vis.trails || vis.particles);
    const decalCount = vfxEnabled ? this._renderGroundDecals(motion, frame) : 0;

    // 6. V4 Layer 4 3D Volumetric Primitive Meshes
    this._clearGroup(this.meshGroup);
    const meshCount = vfxEnabled ? this._renderVolumetricMeshes(motion, frame) : 0;

    // 7. Hitboxes
    this._clearGroup(this.hitboxGroup);
    const activeHitboxes = vis.hitboxes ? getActiveSpans(motion.hitboxes, frame) : [];
    if (this.showHitbox && activeHitboxes.length > 0) {
      for (const hb of activeHitboxes) {
        const sz = hb.size || [1.5, 1.5, 2.0];
        const off = hb.offset || [0, 1.0, 2.0];
        const boxGeom = new THREE.BoxGeometry(sz[0], sz[1], sz[2]);
        const edges = new THREE.EdgesGeometry(boxGeom);
        const line = new THREE.LineSegments(
          edges,
          new THREE.LineBasicMaterial({ color: 0xfb7185 })
        );
        line.position.set(off[0], off[1], off[2]);
        const fillMesh = new THREE.Mesh(
          boxGeom,
          new THREE.MeshBasicMaterial({
            color: 0xf43f5e,
            transparent: true,
            opacity: 0.14,
            depthWrite: false,
          })
        );
        fillMesh.position.copy(line.position);
        this.hitboxGroup.add(line, fillMesh);
      }
    }

    // 8. V4 Layer 6 Soft Radial Bloom Halos (glow_halo.png)
    this._clearGroup(this.bloomGroup);
    const bloomCount = vfxEnabled ? this._renderBloomHalos(motion, frame, activeHitboxes) : 0;

    // 9. V4 Layer 6 Subtle Impact Flash Edge Vignette Overlay
    this._updateImpactFlash(motion, frame, activeHitboxes);

    // 10. Stats, Bone highlight, HUD & Render
    this._v4Stats = {
      decalCount,
      meshCount,
      bloomCount,
      afterimageCount,
      particleCount,
      trailCount,
    };
    this._updateBoneHighlight();
    this._updateHud(motion, frame, activeHitboxes, activeCutin);

    this.renderer.render(this.scene, this.camera);
  }

  _renderAfterimages(motion, frame, trackVisibility, hasAnyRootPos = false) {
    for (const rig of this.afterimageRigs) {
      rig.root.visible = false;
    }
    if (!trackVisibility.bones || !Number.isFinite(frame) || frame <= 0 || !supportsAfterimage(motion)) {
      return 0;
    }
    const clipId = String(motion.id || "").toLowerCase();
    const rawRgb = Array.isArray(motion.trails) && motion.trails.length > 0
      ? parseHexRgb(motion.trails[0].color, defaultJobRgb(motion.job))
      : defaultJobRgb(motion.job);
    const tintRgb = lerpRgb(rawRgb, 0xffffff, 0.12);
    if (clipId === "assassin_ult" || clipId === "assassin_ult_evolved" || clipId === "assassin_flurry") {
      const flankLags = [3, 6];
      const flankX = [-1.15, 1.15];
      const flankAlphas = [0.38, 0.30];
      let count = 0;
      for (let i = 0; i < flankLags.length; i += 1) {
        const ghostFrame = frame - flankLags[i];
        if (ghostFrame < 0) continue;
        const rig = this.afterimageRigs[i];
        rig.ghostMaterial.color.setHex(tintRgb);
        rig.ghostMaterial.emissive.setHex(rawRgb);
        rig.ghostMaterial.opacity = flankAlphas[i];
        const gPose = evaluatePose(motion, ghostFrame);
        if (rig.pivots.leftWeapon) {
          rig.pivots.leftWeapon.visible = shouldShowLeftWeapon(motion, gPose.leftWeapon);
        }
        applyPoseToRig(rig, stabilizeAfterimagePose(gPose), {
          hasAnyRootPos,
          worldOffset: [flankX[i], 0, -0.15],
        });
        rig.root.visible = true;
        count += 1;
      }
      return count;
    }
    const lags = [3, 6, 9];
    const alphas = [0.52, 0.36, 0.20];
    if (clipId.endsWith("_plunge")) {
      const riseY = [0.75, 1.50, 2.25];
      const backZ = [-0.25, -0.50, -0.75];
      let count = 0;
      for (let i = 0; i < lags.length; i += 1) {
        const ghostFrame = frame - lags[i];
        if (ghostFrame < 0) continue;
        const rig = this.afterimageRigs[i];
        rig.ghostMaterial.color.setHex(tintRgb);
        rig.ghostMaterial.emissive.setHex(rawRgb);
        rig.ghostMaterial.opacity = alphas[i];
        const gPose = evaluatePose(motion, ghostFrame);
        if (rig.pivots.leftWeapon) {
          rig.pivots.leftWeapon.visible = shouldShowLeftWeapon(motion, gPose.leftWeapon);
        }
        applyPoseToRig(rig, stabilizeAfterimagePose(gPose), {
          hasAnyRootPos,
          worldOffset: [0, riseY[i], backZ[i]],
        });
        rig.root.visible = true;
        count += 1;
      }
      return count;
    }
    const axisSign = clipId === "hunter_backstep" ? 1 : -1;
    const dists = [0.85, 1.70, 2.55];
    let count = 0;
    for (let i = 0; i < lags.length; i += 1) {
      const ghostFrame = frame - lags[i];
      if (ghostFrame < 0) continue;
      const rig = this.afterimageRigs[i];
      rig.ghostMaterial.color.setHex(tintRgb);
      rig.ghostMaterial.emissive.setHex(rawRgb);
      rig.ghostMaterial.opacity = alphas[i];
      const gPose = evaluatePose(motion, ghostFrame);
      if (rig.pivots.leftWeapon) {
        rig.pivots.leftWeapon.visible = shouldShowLeftWeapon(motion, gPose.leftWeapon);
      }
      applyPoseToRig(rig, stabilizeAfterimagePose(gPose), {
        hasAnyRootPos,
        worldOffset: [0, 0, axisSign * dists[i]],
      });
      rig.root.visible = true;
      count += 1;
    }
    return count;
  }

  _renderParticles(motion, frame) {
    const activeEmitters = getActiveSpans(motion.particles, frame);
    if (activeEmitters.length === 0) return 0;

    const camRight = new THREE.Vector3();
    const camUp = new THREE.Vector3();
    const camFwd = new THREE.Vector3();
    this.camera.matrixWorld.extractBasis(camRight, camUp, camFwd);
    camRight.normalize();
    camUp.normalize();

    const normPos = [];
    const normUv = [];
    const normCol = [];
    const addPos = [];
    const addUv = [];
    const addCol = [];
    let totalCount = 0;

    for (const em of activeEmitters) {
      const anchorPos = this._getAnchorWorldPos(em.anchor || "weapon");
      const items = computeDeterministicParticles(em, frame, motion.fps, anchorPos);
      if (items.length === 0) continue;

      const start = Number(em.startFrame) || 0;
      const end = Number(em.endFrame) || start + 1;
      const age = clamp((frame - start) / Math.max(1, end - start), 0, 1);
      const alpha = Math.max(0.32, 1.0 - age * 0.58);
      const rgb = parseHexRgb(em.color, 0x5ce1e6);

      for (const pt of items) {
        const idx = pt.atlasIndex & 15;
        const col = idx & 3;
        const row = (idx >>> 2) & 3;
        const u0 = col * 0.25 + 0.004;
        const u1 = (col + 1) * 0.25 - 0.004;
        const vTop = 1.0 - row * 0.25 - 0.004;
        const vBot = 1.0 - (row + 1) * 0.25 + 0.004;

        let visSize = Math.max(0.11, pt.size * 1.25);
        if (idx === 7) {
          // SKULL: unmistakably readable 16x16 pixel skull face, eyes & teeth
          visSize = Math.max(0.18, pt.size * 1.45) * 1.45;
        } else if (idx === 6) {
          // PETAL: crisp readable sakura petals
          visSize = Math.max(0.14, pt.size * 1.35);
        } else if (idx === 4) {
          // ARROW: crisp silhouette
          visSize = Math.max(0.12, pt.size * 1.28);
        }

        const half = visSize * 0.5;
        let halfW = half;
        let halfH = half;
        let rx;
        let ry;
        let rz;
        let ux;
        let uy;
        let uz;

        if (pt.stretch > 1.05) {
          halfH = half * pt.stretch;
          halfW = half * 0.65;
          const velR = pt.vx * camRight.x + pt.vy * camRight.y + pt.vz * camRight.z;
          const velU = pt.vx * camUp.x + pt.vy * camUp.y + pt.vz * camUp.z;
          const projLen = Math.hypot(velR, velU);
          if (projLen > 1e-4) {
            const nr = velR / projLen;
            const nu = velU / projLen;
            ux = camRight.x * nr + camUp.x * nu;
            uy = camRight.y * nr + camUp.y * nu;
            uz = camRight.z * nr + camUp.z * nu;
            rx = camRight.x * nu - camUp.x * nr;
            ry = camRight.y * nu - camUp.y * nr;
            rz = camRight.z * nu - camUp.z * nr;
          } else {
            rx = camRight.x; ry = camRight.y; rz = camRight.z;
            ux = camUp.x; uy = camUp.y; uz = camUp.z;
          }
        } else {
          const angle = idx === 7
            ? Math.sin(pt.rot) * 0.14
            : (idx === 6 ? pt.rot * 0.45 : (idx === 8 || idx === 3 ? pt.rot * 0.35 : pt.rot));
          const cs = Math.cos(angle);
          const sn = Math.sin(angle);
          rx = camRight.x * cs + camUp.x * sn;
          ry = camRight.y * cs + camUp.y * sn;
          rz = camRight.z * cs + camUp.z * sn;
          ux = -camRight.x * sn + camUp.x * cs;
          uy = -camRight.y * sn + camUp.y * cs;
          uz = -camRight.z * sn + camUp.z * cs;
        }

        const xTL = pt.x - rx * halfW + ux * halfH;
        const yTL = pt.y - ry * halfW + uy * halfH;
        const zTL = pt.z - rz * halfW + uz * halfH;

        const xTR = pt.x + rx * halfW + ux * halfH;
        const yTR = pt.y + ry * halfW + uy * halfH;
        const zTR = pt.z + rz * halfW + uz * halfH;

        const xBR = pt.x + rx * halfW - ux * halfH;
        const yBR = pt.y + ry * halfW - uy * halfH;
        const zBR = pt.z + rz * halfW - uz * halfH;

        const xBL = pt.x - rx * halfW - ux * halfH;
        const yBL = pt.y - ry * halfW - uy * halfH;
        const zBL = pt.z - rz * halfW - uz * halfH;

        const useNormal = NORMAL_BLEND_ATLAS_INDICES.has(idx);
        const posArr = useNormal ? normPos : addPos;
        const uvArr = useNormal ? normUv : addUv;
        const colArr = useNormal ? normCol : addCol;

        posArr.push(
          xTL, yTL, zTL,
          xBL, yBL, zBL,
          xTR, yTR, zTR,
          xTR, yTR, zTR,
          xBL, yBL, zBL,
          xBR, yBR, zBR
        );
        uvArr.push(
          u0, vTop,
          u0, vBot,
          u1, vTop,
          u1, vTop,
          u0, vBot,
          u1, vBot
        );
        const pAlpha = idx === 7 ? Math.max(0.86, alpha) : (idx === 10 ? alpha * 0.72 : alpha);
        if (useNormal) {
          for (let v = 0; v < 6; v += 1) pushColorRgba(colArr, rgb, pAlpha);
        } else {
          for (let v = 0; v < 6; v += 1) pushColorRgbScaled(colArr, rgb, pAlpha * 0.90);
        }
        totalCount += 1;
      }
    }

    if (normPos.length > 0) {
      const geom = new THREE.BufferGeometry();
      geom.setAttribute("position", new THREE.Float32BufferAttribute(normPos, 3));
      geom.setAttribute("uv", new THREE.Float32BufferAttribute(normUv, 2));
      geom.setAttribute("color", new THREE.Float32BufferAttribute(normCol, 4));
      const mat = new THREE.MeshBasicMaterial({
        map: this.particleAtlasTexture,
        vertexColors: true,
        transparent: true,
        alphaTest: 0.03,
        side: THREE.DoubleSide,
        depthWrite: false,
        blending: THREE.NormalBlending,
      });
      const mesh = new THREE.Mesh(geom, mat);
      mesh.renderOrder = 4;
      this.particleGroup.add(mesh);
    }
    if (addPos.length > 0) {
      const geom = new THREE.BufferGeometry();
      geom.setAttribute("position", new THREE.Float32BufferAttribute(addPos, 3));
      geom.setAttribute("uv", new THREE.Float32BufferAttribute(addUv, 2));
      geom.setAttribute("color", new THREE.Float32BufferAttribute(addCol, 3));
      const mat = new THREE.MeshBasicMaterial({
        map: this.particleAtlasTexture,
        vertexColors: true,
        transparent: true,
        side: THREE.DoubleSide,
        depthWrite: false,
        blending: THREE.AdditiveBlending,
      });
      const mesh = new THREE.Mesh(geom, mat);
      mesh.renderOrder = 4;
      this.particleGroup.add(mesh);
    }
    return totalCount;
  }

  _renderGroundDecals(motion, frame) {
    const specs = resolveDecalSpecs(motion);
    if (specs.length === 0) return 0;

    const bodyPos = [];
    const bodyUv = [];
    const bodyCol = [];
    const corePos = [];
    const coreUv = [];
    const coreCol = [];
    let quadCount = 0;

    const pushHorizontalQuad = (posArr, uvArr, colArr, isAdd, cx, y, cz, radius, angleRad, u0, vBot, u1, vTop, rgb, alpha) => {
      const c = Math.cos(angleRad) * radius;
      const s = Math.sin(angleRad) * radius;
      const x0 = cx - c + s, z0 = cz - s - c;
      const x1 = cx + c + s, z1 = cz + s - c;
      const x2 = cx + c - s, z2 = cz + s + c;
      const x3 = cx - c - s, z3 = cz - s + c;
      posArr.push(
        x0, y, z0,
        x1, y, z1,
        x3, y, z3,
        x1, y, z1,
        x2, y, z2,
        x3, y, z3
      );
      uvArr.push(
        u0, vTop,
        u1, vTop,
        u0, vBot,
        u1, vTop,
        u1, vBot,
        u0, vBot
      );
      if (isAdd) {
        for (let v = 0; v < 6; v += 1) pushColorRgbScaled(colArr, rgb, alpha);
      } else {
        for (let v = 0; v < 6; v += 1) pushColorRgba(colArr, rgb, alpha);
      }
    };

    for (const spec of specs) {
      if (quadCount >= 16) break;
      if (frame < spec.startFrame || frame > spec.endFrame) continue;
      const span = Math.max(1.0, spec.endFrame - spec.startFrame);
      const prog = clamp((frame - spec.startFrame) / span, 0, 1);
      const grow = 0.35 + 0.65 * smoothstep01(prog / 0.22);
      const env = Math.max(0.12, smoothstep01(prog / 0.16) * smoothstep01((1.0 - prog) / 0.24));
      const cx = spec.anchor === "target" ? 0 : (this.heroRig?.root?.position?.x || 0);
      const cz = spec.anchor === "target" ? 2.6 : (this.heroRig?.root?.position?.z || 0);

      const tile = spec.tile & 3;
      const col = tile & 1;
      const row = (tile >>> 1) & 1;
      const u0 = col * 0.5 + 0.004;
      const u1 = (col + 1) * 0.5 - 0.004;
      const vTop = 1.0 - row * 0.5 - 0.004;
      const vBot = 1.0 - (row + 1) * 0.5 + 0.004;

      const rBody = spec.radius * grow;
      const rCore = rBody * 0.72;
      const bodyAngle = prog * spec.rotSpeed * Math.PI;
      const coreAngle = bodyAngle - (prog * spec.rotSpeed * Math.PI * 0.65 + Math.PI * 0.25);

      const bodyAlpha = (210 / 255) * env;
      const coreAlpha = (165 / 255) * env;
      const coreRgb = lerpRgb(spec.rgb, 0xffffff, 0.45);

      pushHorizontalQuad(bodyPos, bodyUv, bodyCol, false, cx, 0.03, cz, rBody, bodyAngle, u0, vBot, u1, vTop, spec.rgb, bodyAlpha);
      pushHorizontalQuad(corePos, coreUv, coreCol, true, cx, 0.04, cz, rCore, coreAngle, u0, vBot, u1, vTop, coreRgb, coreAlpha);
      quadCount += 2;
    }

    if (bodyPos.length > 0) {
      const geom = new THREE.BufferGeometry();
      geom.setAttribute("position", new THREE.Float32BufferAttribute(bodyPos, 3));
      geom.setAttribute("uv", new THREE.Float32BufferAttribute(bodyUv, 2));
      geom.setAttribute("color", new THREE.Float32BufferAttribute(bodyCol, 4));
      const mat = new THREE.MeshBasicMaterial({
        map: this.decalAtlasTexture,
        vertexColors: true,
        transparent: true,
        alphaTest: 0.02,
        side: THREE.DoubleSide,
        depthWrite: false,
        blending: THREE.NormalBlending,
      });
      const mesh = new THREE.Mesh(geom, mat);
      mesh.renderOrder = 1;
      this.decalGroup.add(mesh);
    }
    if (corePos.length > 0) {
      const geom = new THREE.BufferGeometry();
      geom.setAttribute("position", new THREE.Float32BufferAttribute(corePos, 3));
      geom.setAttribute("uv", new THREE.Float32BufferAttribute(coreUv, 2));
      geom.setAttribute("color", new THREE.Float32BufferAttribute(coreCol, 3));
      const mat = new THREE.MeshBasicMaterial({
        map: this.decalAtlasTexture,
        vertexColors: true,
        transparent: true,
        side: THREE.DoubleSide,
        depthWrite: false,
        blending: THREE.AdditiveBlending,
      });
      const mesh = new THREE.Mesh(geom, mat);
      mesh.renderOrder = 1;
      this.decalGroup.add(mesh);
    }
    return quadCount;
  }

  _renderVolumetricMeshes(motion, frame) {
    const id = String(motion.id || "").toLowerCase();
    const tf = Number(motion.totalFrames) || 60;
    const cap = 256;
    const normPos = [];
    const normCol = [];
    const addPos = [];
    const addCol = [];
    const edgePos = [];
    const edgeCol = [];
    let quadCount = 0;

    const addQuad = (v0, v1, v2, v3, rgb, alpha, additive) => {
      if (quadCount >= cap) return;
      if (additive) {
        addPos.push(
          v0[0], v0[1], v0[2], v1[0], v1[1], v1[2], v2[0], v2[1], v2[2],
          v0[0], v0[1], v0[2], v2[0], v2[1], v2[2], v3[0], v3[1], v3[2]
        );
        const eff = alpha * 0.56;
        for (let i = 0; i < 6; i += 1) pushColorRgbScaled(addCol, rgb, eff);
      } else {
        normPos.push(
          v0[0], v0[1], v0[2], v1[0], v1[1], v1[2], v2[0], v2[1], v2[2],
          v0[0], v0[1], v0[2], v2[0], v2[1], v2[2], v3[0], v3[1], v3[2]
        );
        const eff = alpha * 0.68;
        for (let i = 0; i < 6; i += 1) pushColorRgba(normCol, rgb, eff);
      }
      // Crystalline faceted additive wireframe outline edges
      const edgeRgb = lerpRgb(rgb, 0xffffff, additive ? 0.65 : 0.45);
      const edgeAlpha = additive ? alpha * 0.52 : alpha * 0.48;
      edgePos.push(
        v0[0], v0[1], v0[2], v1[0], v1[1], v1[2],
        v1[0], v1[1], v1[2], v2[0], v2[1], v2[2],
        v2[0], v2[1], v2[2], v3[0], v3[1], v3[2],
        v3[0], v3[1], v3[2], v0[0], v0[1], v0[2]
      );
      for (let i = 0; i < 8; i += 1) pushColorRgbScaled(edgeCol, edgeRgb, edgeAlpha);
      quadCount += 1;
    };

    const appendCrystalSpikes = (startF, endF, targetAnchored, ringR, maxH, outwardLean, bodyRgb, specRgb) => {
      if (frame < startF || frame > endF) return;
      const span = Math.max(1.0, endF - startF);
      const prog = clamp((frame - startF) / span, 0, 1);
      const grow = 0.25 + 0.75 * smoothstep01(prog / 0.20);
      const env = Math.max(0.15, smoothstep01(prog / 0.14) * smoothstep01((1.0 - prog) / 0.24));
      const cz = targetAnchored ? 2.6 : 0.0;
      const spikeCount = 6;
      const bodyAlpha = (210 / 255) * env;
      const specAlpha = (195 / 255) * env;

      for (let s = 0; s < spikeCount; s += 1) {
        if (quadCount >= cap) return;
        const azim = (s / spikeCount) * Math.PI * 2 + 0.25;
        const dirX = Math.sin(azim);
        const dirZ = Math.cos(azim);
        const tanX = Math.cos(azim);
        const tanZ = -Math.sin(azim);

        const bx = dirX * ringR;
        const by = 0;
        const bz = cz + dirZ * ringR;
        const h = maxH * (0.82 + 0.30 * (s % 2)) * grow;
        const lean = outwardLean * (1.0 + 0.25 * (s % 2));
        const midH = h * 0.65;
        const mx = bx + dirX * (midH * lean);
        const my = by + midH;
        const mz = bz + dirZ * (midH * lean);
        const tx = bx + dirX * (h * lean);
        const ty = by + h;
        const tz = bz + dirZ * (h * lean);

        const rBase = 0.24;
        const rMid = 0.15;
        const rTip = 0.025;
        const ringBase = [];
        const ringMid = [];
        const ringTip = [];
        for (let f = 0; f < 4; f += 1) {
          const a = (f / 4) * Math.PI * 2 + Math.PI * 0.25;
          const ca = Math.cos(a);
          const sa = Math.sin(a);
          const ox = dirX * ca + tanX * sa;
          const oz = dirZ * ca + tanZ * sa;
          ringBase.push([bx + ox * rBase, by, bz + oz * rBase]);
          ringMid.push([mx + ox * rMid, my, mz + oz * rMid]);
          ringTip.push([tx + ox * rTip, ty, tz + oz * rTip]);
        }
        for (let f = 0; f < 4; f += 1) {
          const fn = (f + 1) & 3;
          const shade = 0.84 + 0.10 * (f % 3);
          addQuad(ringBase[f], ringBase[fn], ringMid[fn], ringMid[f], scaleRgb(bodyRgb, shade), bodyAlpha, false);
          addQuad(ringMid[f], ringMid[fn], ringTip[fn], ringTip[f], lerpRgb(bodyRgb, specRgb, 0.70), specAlpha, true);
        }
      }
    };

    const emitSphereShell = (cx, cy, cz, radius, latBands, lonSlices, spinRad, rgb, alpha, additive) => {
      for (let lat = 0; lat < latBands; lat += 1) {
        const p0 = -Math.PI * 0.5 + (lat / latBands) * Math.PI;
        const p1 = -Math.PI * 0.5 + ((lat + 1) / latBands) * Math.PI;
        const c0 = Math.cos(p0), s0 = Math.sin(p0);
        const c1 = Math.cos(p1), s1 = Math.sin(p1);
        const latShade = 0.80 + 0.25 * (lat / Math.max(1, latBands - 1));
        const fRgb = scaleRgb(rgb, latShade);
        for (let lon = 0; lon < lonSlices; lon += 1) {
          if (quadCount >= cap) return;
          const t0 = spinRad + (lon / lonSlices) * Math.PI * 2;
          const t1 = spinRad + ((lon + 1) / lonSlices) * Math.PI * 2;
          const v0 = [cx + radius * c0 * Math.cos(t0), cy + radius * s0, cz + radius * c0 * Math.sin(t0)];
          const v1 = [cx + radius * c0 * Math.cos(t1), cy + radius * s0, cz + radius * c0 * Math.sin(t1)];
          const v2 = [cx + radius * c1 * Math.cos(t1), cy + radius * s1, cz + radius * c1 * Math.sin(t1)];
          const v3 = [cx + radius * c1 * Math.cos(t0), cy + radius * s1, cz + radius * c1 * Math.sin(t0)];
          addQuad(v0, v1, v2, v3, fRgb, alpha, additive);
        }
      }
    };

    const appendShockSphere = (startF, endF, targetAnchored, maxR, yOff, bodyRgb, coreRgb) => {
      if (frame < startF || frame > endF) return;
      const span = Math.max(1.0, endF - startF);
      const prog = clamp((frame - startF) / span, 0, 1);
      const env = Math.max(0.15, smoothstep01(prog / 0.16) * smoothstep01((1.0 - prog) / 0.25));
      const pulse = 1.0 + 0.08 * Math.sin(prog * Math.PI * 4);
      const radius = maxR * (0.35 + 0.65 * smoothstep01(prog / 0.25)) * pulse;
      const cz = targetAnchored ? 2.5 : 0.0;
      const spin = prog * Math.PI * 1.2;
      emitSphereShell(0, yOff, cz, radius, 6, 10, spin, bodyRgb, (72 / 255) * env, false);
      emitSphereShell(0, yOff, cz, radius * 0.36, 4, 8, -spin * 1.3, coreRgb, (82 / 255) * env, true);
    };

    const emitOctagonalColumn = (cx, cz, yBot, yTop, radius, sides, vSlices, spinRad, rgb, alpha, additive) => {
      const spanY = Math.max(0.1, yTop - yBot);
      for (let v = 0; v < vSlices; v += 1) {
        const t0 = v / vSlices;
        const t1 = (v + 1) / vSlices;
        const y0 = yBot + t0 * spanY;
        const y1 = yBot + t1 * spanY;
        const r0 = radius * (1.22 - 0.30 * t0);
        const r1 = radius * (1.22 - 0.30 * t1);
        for (let s = 0; s < sides; s += 1) {
          if (quadCount >= cap) return;
          const a0 = spinRad + (s / sides) * Math.PI * 2;
          const a1 = spinRad + ((s + 1) / sides) * Math.PI * 2;
          const p0 = [cx + r0 * Math.cos(a0), y0, cz + r0 * Math.sin(a0)];
          const p1 = [cx + r0 * Math.cos(a1), y0, cz + r0 * Math.sin(a1)];
          const p2 = [cx + r1 * Math.cos(a1), y1, cz + r1 * Math.sin(a1)];
          const p3 = [cx + r1 * Math.cos(a0), y1, cz + r1 * Math.sin(a0)];
          addQuad(p0, p1, p2, p3, rgb, alpha, additive);
        }
      }
    };

    const appendJudgmentBeam = (startF, endF, outerR, height, bodyRgb, coreRgb) => {
      if (frame < startF || frame > endF) return;
      const span = Math.max(1.0, endF - startF);
      const prog = clamp((frame - startF) / span, 0, 1);
      const slam = smoothstep01(prog / 0.10);
      const env = Math.max(0.15, smoothstep01(prog / 0.12) * smoothstep01((1.0 - prog) / 0.24));
      const rScale = 0.55 + 0.45 * env;
      const cz = 2.5;
      const yTop = height;
      const yBot = 0.04 + (1.0 - slam) * height * 0.85;
      const spin = prog * Math.PI * 1.4;
      emitOctagonalColumn(0, cz, yBot, yTop, outerR * rScale, 8, 3, spin, bodyRgb, (88 / 255) * env, false);
      emitOctagonalColumn(0, cz, yBot, yTop, outerR * 0.22 * rScale, 8, 3, -spin * 1.5, coreRgb, (108 / 255) * env, true);
    };

    const appendShieldPrisms = (startF, endF, bodyRgb, coreRgb) => {
      if (frame < startF || frame > endF) return;
      const span = Math.max(1.0, endF - startF);
      const prog = clamp((frame - startF) / span, 0, 1);
      const grow = 0.45 + 0.55 * smoothstep01(prog / 0.16);
      const env = Math.max(0.18, smoothstep01(prog / 0.12) * smoothstep01((1.0 - prog) / 0.22));
      const azimDegs = [-54, 0, 54];
      const arcR = 1.12;
      const plateY = 0.92;
      const hexW = 0.36 * grow;
      const hexH = 0.34 * grow;
      const bevelDepth = 0.075;
      const bodyAlpha = (195 / 255) * env;
      const bevelAlpha = (215 / 255) * env;
      const coreAlpha = (190 / 255) * env;
      const bevelRgb = lerpRgb(bodyRgb, coreRgb, 0.45);
      const hx = [0.0, 0.866, 0.866, 0.0, -0.866, -0.866];
      const hy = [1.0, 0.5, -0.5, -1.0, -0.5, 0.5];

      for (const azDeg of azimDegs) {
        const azRad = deg2rad(azDeg);
        const nx = Math.sin(azRad);
        const nz = Math.cos(azRad);
        const tx = Math.cos(azRad);
        const tz = -Math.sin(azRad);
        const cx = nx * arcR;
        const cz = nz * arcR;
        const front = [];
        const back = [];
        const inner = [];
        for (let i = 0; i < 6; i += 1) {
          const lx = cx + tx * (hx[i] * hexW);
          const ly = plateY + hy[i] * hexH;
          const lz = cz + tz * (hx[i] * hexW);
          front.push([lx, ly, lz]);
          back.push([lx - nx * bevelDepth, ly, lz - nz * bevelDepth]);
          inner.push([
            cx + tx * (hx[i] * hexW * 0.62) + nx * 0.02,
            plateY + hy[i] * hexH * 0.62,
            cz + tz * (hx[i] * hexW * 0.62) + nz * 0.02,
          ]);
        }
        addQuad(front[5], front[0], front[1], front[2], bodyRgb, bodyAlpha, false);
        addQuad(front[5], front[2], front[3], front[4], bodyRgb, bodyAlpha, false);
        addQuad(inner[5], inner[0], inner[1], inner[2], coreRgb, coreAlpha, true);
        addQuad(inner[5], inner[2], inner[3], inner[4], coreRgb, coreAlpha, true);
        for (let i = 0; i < 6; i += 1) {
          const next = (i + 1) % 6;
          addQuad(front[i], front[next], back[next], back[i], bevelRgb, bevelAlpha, false);
        }
      }
    };

    switch (id) {
      case "mage_frost_nova":
        appendCrystalSpikes(15.0, Math.min(38.0, tf), false, 1.65, 1.85, 0.28, 0x7dd3fc, 0xe0f2fe);
        break;
      case "warrior_slam":
        appendCrystalSpikes(14.0, Math.max(15.0, tf - 2.0), true, 1.55, 1.65, 0.32, 0xf97316, 0xfef08a);
        break;
      case "necromancer_bone_prison":
        appendCrystalSpikes(10.0, Math.max(11.0, tf - 2.0), true, 1.35, 2.10, -0.14, 0xcbd5e1, 0x6ee7b7);
        break;
      case "hunter_trap":
        appendCrystalSpikes(10.0, Math.max(11.0, tf - 2.0), false, 1.20, 1.25, 0.24, 0x38bdf8, 0xfef08a);
        break;

      case "mage_arcane_orb":
        appendShockSphere(8.0, Math.max(9.0, tf - 2.0), true, 1.55, 1.10, 0xc084fc, 0xe0c3ff);
        break;
      case "mage_gravity":
        appendShockSphere(10.0, Math.max(11.0, tf - 2.0), true, 1.85, 1.05, 0x7c3aed, 0xc4b5fd);
        break;
      case "priest_aegis":
        appendShockSphere(6.0, Math.max(7.0, tf - 2.0), false, 1.55, 1.05, 0xfacc15, 0xfde68a);
        break;
      case "hunter_blast":
        appendShockSphere(13.0, Math.max(14.0, tf - 2.0), true, 1.85, 1.00, 0xf97316, 0xfdba74);
        break;
      case "necromancer_corpse_burst":
        appendShockSphere(12.0, Math.max(13.0, tf - 2.0), true, 1.80, 0.95, 0x10b981, 0x6ee7b7);
        break;
      case "assassin_smoke":
        appendShockSphere(6.0, Math.max(7.0, tf - 2.0), false, 1.65, 0.90, 0x64748b, 0x94a3b8);
        break;

      case "priest_smite":
        appendJudgmentBeam(12.0, Math.min(33.0, tf), 0.85, 7.5, 0xfde047, 0xfff0a8);
        break;
      case "priest_ult_evolved":
        appendJudgmentBeam(16.0, Math.max(17.0, tf - 4.0), 1.25, 9.0, 0xfde047, 0xfff0a8);
        break;
      case "hunter_ult_evolved":
        appendJudgmentBeam(28.0, Math.min(68.0, tf), 1.15, 8.5, 0xf59e0b, 0xfef3c7);
        break;
      case "mage_ult":
        appendJudgmentBeam(16.0, Math.max(17.0, tf - 4.0), 1.10, 8.5, 0xa855f7, 0xe0c3ff);
        break;
      case "mage_ult_evolved":
        appendJudgmentBeam(18.0, Math.max(19.0, tf - 4.0), 1.30, 9.5, 0x38bdf8, 0xbae6fd);
        break;

      case "warrior_guard":
        appendShieldPrisms(5.0, Math.min(36.0, tf), 0xf59e0b, 0xfef08a);
        break;
      default:
        break;
    }

    if (normPos.length > 0) {
      const geom = new THREE.BufferGeometry();
      geom.setAttribute("position", new THREE.Float32BufferAttribute(normPos, 3));
      geom.setAttribute("color", new THREE.Float32BufferAttribute(normCol, 4));
      const mat = new THREE.MeshBasicMaterial({
        vertexColors: true,
        transparent: true,
        side: THREE.DoubleSide,
        depthWrite: false,
        blending: THREE.NormalBlending,
      });
      const mesh = new THREE.Mesh(geom, mat);
      mesh.renderOrder = 2;
      this.meshGroup.add(mesh);
    }
    if (addPos.length > 0) {
      const geom = new THREE.BufferGeometry();
      geom.setAttribute("position", new THREE.Float32BufferAttribute(addPos, 3));
      geom.setAttribute("color", new THREE.Float32BufferAttribute(addCol, 3));
      const mat = new THREE.MeshBasicMaterial({
        vertexColors: true,
        transparent: true,
        side: THREE.DoubleSide,
        depthWrite: false,
        blending: THREE.AdditiveBlending,
      });
      const mesh = new THREE.Mesh(geom, mat);
      mesh.renderOrder = 2;
      this.meshGroup.add(mesh);
    }
    if (edgePos.length > 0) {
      const geom = new THREE.BufferGeometry();
      geom.setAttribute("position", new THREE.Float32BufferAttribute(edgePos, 3));
      geom.setAttribute("color", new THREE.Float32BufferAttribute(edgeCol, 3));
      const mat = new THREE.LineBasicMaterial({
        vertexColors: true,
        transparent: true,
        depthWrite: false,
        blending: THREE.AdditiveBlending,
      });
      const lines = new THREE.LineSegments(geom, mat);
      lines.renderOrder = 2;
      this.meshGroup.add(lines);
    }
    return quadCount;
  }

  _renderBloomHalos(motion, frame, activeHitboxes) {
    const cap = 16;
    const clipId = String(motion.id || "").toLowerCase();
    const isSelfDodge =
      clipId.endsWith("_dodge") ||
      clipId.endsWith("_just_dodge") ||
      clipId === "hunter_backstep";
    if (isSelfDodge) {
      return 0;
    }
    const isAssassinUlt = clipId === "assassin_ult" || clipId === "assassin_ult_evolved";
    const isPriestSmite = clipId === "priest_smite";
    const isArcaneOrb = clipId === "mage_arcane_orb";
    const clipHaloScale = isPriestSmite ? 0.52 : (isArcaneOrb ? 0.58 : (isAssassinUlt ? 0.78 : 1.0));
    const maxHaloOpacity = isPriestSmite ? 0.24 : (isArcaneOrb ? 0.28 : 0.54);

    const activeTrails = getActiveSpans(motion.trails, frame);
    const halos = [];
    const addHalo = (pos, radius, rgb, javaAlpha) => {
      if (halos.length >= cap || !pos || !Number.isFinite(radius) || radius <= 0) return;
      if (!Number.isFinite(pos[0]) || !Number.isFinite(pos[1]) || !Number.isFinite(pos[2])) return;
      const opacity = clamp((javaAlpha / 255) * 0.58, 0.06, maxHaloOpacity);
      halos.push({ pos, radius, rgb, opacity });
    };

    const bodyWorld = new THREE.Vector3();
    this.heroRig.pivots.body.getWorldPosition(bodyWorld);
    const centerY = Math.max(1.20, bodyWorld.y + 0.59);
    let emittedChainNodes = false;

    for (const tr of activeTrails) {
      if (halos.length >= cap) break;
      const span = Math.max(1.0, Number(tr.endFrame) - Number(tr.startFrame));
      const prog = clamp((frame - Number(tr.startFrame)) / span, 0, 1);
      const env = Math.max(0.15, smoothstep01(prog / 0.14) * smoothstep01((1.0 - prog) / 0.22));
      const bodyRgb = parseHexRgb(tr.color, defaultJobRgb(motion.job));
      const glowRgb = parseHexRgb(tr.glow, bodyRgb);
      const trId = String(tr.id || "").toLowerCase();
      const style = String(tr.style || "crescent").toLowerCase();
      const rawArc = Number(tr.arcDeg);
      const arcDeg = Number.isFinite(rawArc) ? rawArc : 90;

      // Rapid 5th gold finisher burst
      if (clipId === "hunter_rapid" && trId.includes("5")) {
        const wPos = this._getAnchorWorldPos("weapon");
        addHalo([wPos[0], wPos[1], wPos[2] + 0.45], 1.15, 0xfef08a, 210 * env);
        addHalo([0, 1.15, 2.8], 1.45, 0xfde047, 220 * env);
        continue;
      }

      // Lv3 Chain lightning preview nodes on all 3 dummies (crisp electric-cyan, offset cleanly in front of chest)
      if (clipId === "mage_chain_lightning" && style === "thrust" && arcDeg >= 180 && !emittedChainNodes) {
        emittedChainNodes = true;
        const toCam = new THREE.Vector3();
        for (let k = 0; k < STUDIO_CHAIN_TARGETS.length && halos.length < cap; k += 1) {
          const tp = STUDIO_CHAIN_TARGETS[k];
          toCam.subVectors(this.camera.position, tp);
          const dist = toCam.length();
          let hx = tp.x;
          let hy = tp.y;
          let hz = tp.z;
          if (dist > 0.8) {
            toCam.multiplyScalar(0.36 / dist);
            hx += toCam.x;
            hy += toCam.y;
            hz += toCam.z;
          }
          halos.push({
            pos: [hx, hy, hz],
            radius: 0.72,
            rgb: 0x38e8ff,
            opacity: clamp(0.52 * env, 0.10, maxHaloOpacity),
          });
        }
      }

      const trAnchorNorm = String(tr.anchor || "weapon").trim().toLowerCase();
      let trailPos;
      if (trAnchorNorm === "target") {
        trailPos = [0, 1.15, 2.6];
      } else if (
        trAnchorNorm === "weapon" ||
        trAnchorNorm === "leftweapon" ||
        trAnchorNorm === "left_weapon" ||
        trAnchorNorm === "leftarm" ||
        trAnchorNorm === "left_arm" ||
        trAnchorNorm === "leftforearm" ||
        trAnchorNorm === "left_forearm" ||
        trAnchorNorm === "lefthand" ||
        trAnchorNorm === "left_hand" ||
        trAnchorNorm === "rightforearm" ||
        trAnchorNorm === "right_forearm" ||
        trAnchorNorm === "righthand" ||
        trAnchorNorm === "right_hand" ||
        trAnchorNorm === "hand"
      ) {
        trailPos = this.resolveWorldAnchor(tr.anchor);
      } else {
        const fwd = style === "thrust" ? 1.4 : 0.75;
        trailPos = [bodyWorld.x, centerY, bodyWorld.z + 0.30 + fwd];
      }
      const width = Math.max(0.12, Number(tr.width) || 0.35);
      const rScale = Number.isFinite(Number(tr.radiusScale)) ? clamp(Number(tr.radiusScale), 0.5, 2.2) : 1.0;
      const radius = clamp((0.55 + width * 0.90) * rScale, 0.55, 1.85);
      const trailRgb = isAssassinUlt
        ? 0xf43f5e
        : (isPriestSmite ? 0xfde047 : (isArcaneOrb ? 0xc084fc : glowRgb));
      addHalo(trailPos, radius, trailRgb, 165 * env * clipHaloScale);
    }

    const accentRgb = isAssassinUlt
      ? 0xf43f5e
      : (activeTrails.length > 0
        ? parseHexRgb(activeTrails[0].glow, defaultJobRgb(motion.job))
        : defaultJobRgb(motion.job));
    for (const hb of activeHitboxes) {
      if (halos.length >= cap) break;
      const off = hb.offset || [0, 1.0, 2.0];
      const hs = Number(hb.hitstopFrames) || 0;
      const radius = clamp(0.75 + hs * 0.14, 0.75, 1.65);
      const hbRgb = isAssassinUlt
        ? 0xf43f5e
        : (isPriestSmite ? 0xfde047 : (isArcaneOrb ? 0xc084fc : lerpRgb(accentRgb, 0xffffff, 0.35)));
      addHalo([off[0] || 0, off[1] || 1.0, off[2] || 2.0], radius, hbRgb, 175 * clipHaloScale);
    }

    for (const spec of resolveDecalSpecs(motion)) {
      if (halos.length >= cap) break;
      if (frame < spec.startFrame || frame > spec.endFrame) continue;
      const center = spec.anchor === "target" ? [0, 0.12, 2.6] : [0, 0.12, 0];
      const radius = clamp(spec.radius * 0.55, 0.70, 1.50);
      const decalRgb = isAssassinUlt
        ? 0xf43f5e
        : (isPriestSmite ? 0xfde047 : (isArcaneOrb ? 0xc084fc : lerpRgb(spec.rgb, 0xffffff, 0.30)));
      addHalo(center, radius, decalRgb, 140 * clipHaloScale);
    }

    if (halos.length === 0) return 0;

    const camRight = new THREE.Vector3();
    const camUp = new THREE.Vector3();
    const camFwd = new THREE.Vector3();
    this.camera.matrixWorld.extractBasis(camRight, camUp, camFwd);
    camRight.normalize();
    camUp.normalize();

    const positions = [];
    const uvs = [];
    const colors = [];
    for (const h of halos) {
      const [cx, cy, cz] = h.pos;
      const r = h.radius;
      const xTL = cx - camRight.x * r + camUp.x * r;
      const yTL = cy - camRight.y * r + camUp.y * r;
      const zTL = cz - camRight.z * r + camUp.z * r;
      const xTR = cx + camRight.x * r + camUp.x * r;
      const yTR = cy + camRight.y * r + camUp.y * r;
      const zTR = cz + camRight.z * r + camUp.z * r;
      const xBR = cx + camRight.x * r - camUp.x * r;
      const yBR = cy + camRight.y * r - camUp.y * r;
      const zBR = cz + camRight.z * r - camUp.z * r;
      const xBL = cx - camRight.x * r - camUp.x * r;
      const yBL = cy - camRight.y * r - camUp.y * r;
      const zBL = cz - camRight.z * r - camUp.z * r;
      positions.push(
        xTL, yTL, zTL, xBL, yBL, zBL, xTR, yTR, zTR,
        xTR, yTR, zTR, xBL, yBL, zBL, xBR, yBR, zBR
      );
      uvs.push(0, 1, 0, 0, 1, 1, 1, 1, 0, 0, 1, 0);
      for (let v = 0; v < 6; v += 1) pushColorRgbScaled(colors, h.rgb, h.opacity);
    }

    const geom = new THREE.BufferGeometry();
    geom.setAttribute("position", new THREE.Float32BufferAttribute(positions, 3));
    geom.setAttribute("uv", new THREE.Float32BufferAttribute(uvs, 2));
    geom.setAttribute("color", new THREE.Float32BufferAttribute(colors, 3));
    const mat = new THREE.MeshBasicMaterial({
      map: this.glowHaloTexture,
      vertexColors: true,
      transparent: true,
      side: THREE.DoubleSide,
      depthWrite: false,
      blending: THREE.AdditiveBlending,
    });
    const mesh = new THREE.Mesh(geom, mat);
    mesh.renderOrder = 5;
    this.bloomGroup.add(mesh);
    return halos.length;
  }

  _updateImpactFlash(motion, frame, activeHitboxes) {
    if (!this.impactFlashEl) return;
    const inHitstop = activeHitboxes.some((hb) => {
      const hs = Number(hb.hitstopFrames) || 0;
      const dt = frame - Number(hb.startFrame);
      return hs > 0 && dt >= 0 && dt < hs;
    });
    const flash = evaluateImpactFlash(motion, frame, inHitstop, false);
    const alpha = Math.min(0.16, flash.alpha);
    if (alpha > 0.005) {
      const r = (flash.rgb >>> 16) & 0xff;
      const g = (flash.rgb >>> 8) & 0xff;
      const b = flash.rgb & 0xff;
      this.impactFlashEl.style.background = `radial-gradient(ellipse at center, rgba(${r},${g},${b},0) 48%, rgba(${r},${g},${b},${alpha.toFixed(3)}) 100%)`;
      this.impactFlashEl.style.opacity = "1";
    } else {
      this.impactFlashEl.style.opacity = "0";
    }
  }

  _renderTrail(motion, trail, frame, hasAnyRootPos = false) {
    const rawStyle = String(trail.style || "crescent").trim().toLowerCase();
    const style = ["crescent", "ribbon", "ring", "thrust", "helix", "dome", "grid", "rain_bars"].includes(rawStyle)
      ? rawStyle
      : "crescent";
    const rawScale = Number(trail.radiusScale);
    const radiusScale = (trail.radiusScale !== undefined && trail.radiusScale !== null && trail.radiusScale !== "" && Number.isFinite(rawScale))
      ? Math.min(2.2, Math.max(0.5, rawScale))
      : 1.0;
    const hasExplicitTilt = trail.tiltDeg !== undefined && trail.tiltDeg !== null && trail.tiltDeg !== "" && Number.isFinite(Number(trail.tiltDeg));
    const rawTilt = hasExplicitTilt ? Math.max(-90, Math.min(90, Number(trail.tiltDeg))) : NaN;
    const tiltRad = hasExplicitTilt ? deg2rad(rawTilt) : 0;
    const rawRoll = (trail.rollDeg !== undefined && trail.rollDeg !== null && trail.rollDeg !== "" && Number.isFinite(Number(trail.rollDeg)))
      ? Math.max(-180, Math.min(180, Number(trail.rollDeg)))
      : 0;
    const rollRad = deg2rad(rawRoll);

    const span = Math.max(1, Number(trail.endFrame) - Number(trail.startFrame));
    const prog = clamp((frame - Number(trail.startFrame)) / span, 0, 1);
    const band = inferTrailBand(motion, trail);
    const uScroll = prog * band.scrollRate;
    const vTop = 1.0 - band.bandIndex * 0.25 - 0.002;
    const vBot = 1.0 - (band.bandIndex + 1) * 0.25 + 0.002;
    const env = Math.max(0.12, smoothstep01(prog / 0.14) * smoothstep01((1.0 - prog) / 0.22));
    const bodyRgb = parseHexRgb(trail.color, defaultJobRgb(motion.job));
    const glowRgb = parseHexRgb(trail.glow, bodyRgb);
    const bodyAlpha = (238 / 255) * env;
    const glowAlpha = (182 / 255) * env;
    let totalQuads = 0;

    const addRibbonStrip = (posPts, negPts, isCore, useTexture = true, alphaScale = 1.0) => {
      const segs = Math.min(posPts.length, negPts.length) - 1;
      if (segs <= 0) return 0;
      const positions = [];
      const uvs = [];
      const colors = [];
      const baseAlpha = (isCore ? glowAlpha : bodyAlpha) * alphaScale;
      let validQuads = 0;
      for (let i = 0; i < segs; i += 1) {
        const p0 = posPts[i];
        const p1 = posPts[i + 1];
        const n0 = negPts[i];
        const n1 = negPts[i + 1];
        if (!p0 || !p1 || !n0 || !n1) continue;
        const rawU0 = i / segs;
        const rawU1 = (i + 1) / segs;
        const u0 = rawU0 - uScroll;
        const u1 = rawU1 - uScroll;
        const g0 = sampleTrailGradient(rawU0, bodyRgb, glowRgb, isCore);
        const g1 = sampleTrailGradient(rawU1, bodyRgb, glowRgb, isCore);
        const a0 = baseAlpha * g0.alphaFactor;
        const a1 = baseAlpha * g1.alphaFactor;
        positions.push(
          p0.x, p0.y, p0.z,
          p1.x, p1.y, p1.z,
          n0.x, n0.y, n0.z,
          p1.x, p1.y, p1.z,
          n1.x, n1.y, n1.z,
          n0.x, n0.y, n0.z
        );
        uvs.push(u0, vTop, u1, vTop, u0, vBot, u1, vTop, u1, vBot, u0, vBot);
        if (isCore) {
          pushColorRgbScaled(colors, g0.rgb, a0);
          pushColorRgbScaled(colors, g1.rgb, a1);
          pushColorRgbScaled(colors, g0.rgb, a0);
          pushColorRgbScaled(colors, g1.rgb, a1);
          pushColorRgbScaled(colors, g1.rgb, a1);
          pushColorRgbScaled(colors, g0.rgb, a0);
        } else {
          pushColorRgba(colors, g0.rgb, a0);
          pushColorRgba(colors, g1.rgb, a1);
          pushColorRgba(colors, g0.rgb, a0);
          pushColorRgba(colors, g1.rgb, a1);
          pushColorRgba(colors, g1.rgb, a1);
          pushColorRgba(colors, g0.rgb, a0);
        }
        validQuads += 1;
      }
      if (validQuads === 0) return 0;
      const geom = new THREE.BufferGeometry();
      geom.setAttribute("position", new THREE.Float32BufferAttribute(positions, 3));
      geom.setAttribute("uv", new THREE.Float32BufferAttribute(uvs, 2));
      geom.setAttribute("color", new THREE.Float32BufferAttribute(colors, isCore ? 3 : 4));
      const mat = new THREE.MeshBasicMaterial({
        map: useTexture ? this.trailAtlasTexture : null,
        vertexColors: true,
        side: THREE.DoubleSide,
        transparent: true,
        alphaTest: isCore ? 0 : 0.01,
        blending: isCore ? THREE.AdditiveBlending : THREE.NormalBlending,
        depthWrite: false,
      });
      const mesh = new THREE.Mesh(geom, mat);
      mesh.renderOrder = 3;
      this.trailGroup.add(mesh);
      totalQuads += validQuads;
      return validQuads;
    };

    const anchor = String(trail.anchor || "weapon").trim();
    const anchorNorm = anchor.toLowerCase();
    const isLimbAnchor =
      anchorNorm === "weapon" ||
      anchorNorm === "leftweapon" ||
      anchorNorm === "left_weapon" ||
      anchorNorm === "leftarm" ||
      anchorNorm === "left_arm" ||
      anchorNorm === "leftforearm" ||
      anchorNorm === "left_forearm" ||
      anchorNorm === "lefthand" ||
      anchorNorm === "left_hand" ||
      anchorNorm === "rightforearm" ||
      anchorNorm === "right_forearm" ||
      anchorNorm === "righthand" ||
      anchorNorm === "right_hand" ||
      anchorNorm === "hand";
    const sampleStart = Math.max(Number(trail.startFrame), frame - 8);
    const sampleEnd = frame;
    const points = [];
    const anchorPoints = [];
    let tipLocal;
    let baseLocal;
    let ribbonPivot;
    if (anchorNorm === "leftweapon" || anchorNorm === "left_weapon") {
      tipLocal = new THREE.Vector3(0, 0, 0.08 + 0.68 * radiusScale);
      baseLocal = new THREE.Vector3(0, 0, 0.08);
      ribbonPivot = this.heroRig.pivots.leftWeapon;
    } else if (
      anchorNorm === "leftarm" ||
      anchorNorm === "left_arm" ||
      anchorNorm === "leftforearm" ||
      anchorNorm === "left_forearm" ||
      anchorNorm === "lefthand" ||
      anchorNorm === "left_hand"
    ) {
      tipLocal = new THREE.Vector3(0, -0.3125, 0.08 + 0.74 * radiusScale);
      baseLocal = new THREE.Vector3(0, -0.3125, 0.08);
      ribbonPivot = this.heroRig.pivots.leftForearm;
    } else if (
      anchorNorm === "rightforearm" ||
      anchorNorm === "right_forearm" ||
      anchorNorm === "righthand" ||
      anchorNorm === "right_hand" ||
      anchorNorm === "hand"
    ) {
      tipLocal = new THREE.Vector3(0, -0.3125, 0.08 + 0.74 * radiusScale);
      baseLocal = new THREE.Vector3(0, -0.3125, 0.08);
      ribbonPivot = this.heroRig.pivots.rightForearm;
    } else {
      const tipDist = 0.10 + 0.78 * radiusScale;
      tipLocal = new THREE.Vector3(0, 0, tipDist);
      baseLocal = new THREE.Vector3(0, 0, 0.10);
      ribbonPivot = this.heroRig.pivots.weapon;
    }

    if ((style === "crescent" || style === "ribbon") && sampleEnd >= sampleStart) {
      const step = 0.25;
      const sampleAt = (f) => {
        applyPoseToRig(this.heroRig, evaluatePose(motion, f), { hasAnyRootPos });
        if (isLimbAnchor) {
          points.push({
            tip: tipLocal.clone().applyMatrix4(ribbonPivot.matrixWorld),
            base: baseLocal.clone().applyMatrix4(ribbonPivot.matrixWorld),
          });
        } else if (style === "ribbon") {
          const p = this.resolveWorldAnchor(anchor);
          anchorPoints.push(new THREE.Vector3(p[0], p[1], p[2]));
        }
      };
      for (let f = sampleStart; f < sampleEnd - 1e-4; f += step) {
        sampleAt(f);
      }
      sampleAt(sampleEnd);
    }

    const width = Math.max(0.12, Number(trail.width) || 0.35);

    // Dual-layer V4 swept ribbon (crescent & ribbon styles with weapon/leftArm anchor)
    if ((style === "crescent" || style === "ribbon") && isLimbAnchor && points.length >= 2) {
      const buildRibbon = (innerRatio, isCore) => {
        const posPts = [];
        const negPts = [];
        const denom = Math.max(1, points.length - 1);
        for (let i = 0; i < points.length; i += 1) {
          const p = points[i];
          const u = i / denom;
          const r = innerRatio * (0.25 + 0.75 * u);
          posPts.push(p.tip);
          negPts.push(p.tip.clone().lerp(p.base, r));
        }
        addRibbonStrip(posPts, negPts, isCore, true);
      };
      const bodyRatio = Math.min(0.95, Math.max(0.42, width * 1.55));
      const edgeRatio = Math.min(0.45, Math.max(0.18, width * 0.55));
      buildRibbon(bodyRatio, false);
      buildRibbon(edgeRatio, true);
    }

    if (style === "ribbon" && !isLimbAnchor && anchorPoints.length >= 2) {
      const halfH = Math.max(0.18, width * 0.55) * radiusScale;
      const buildAnchorBand = (layerHalfH, isCore) => {
        const posPts = [];
        const negPts = [];
        const denom = Math.max(1, anchorPoints.length - 1);
        for (let i = 0; i < anchorPoints.length; i += 1) {
          const p = anchorPoints[i];
          const u = i / denom;
          const hh = layerHalfH * (0.25 + 0.75 * u);
          posPts.push(new THREE.Vector3(p.x, p.y + hh, p.z));
          negPts.push(new THREE.Vector3(p.x, p.y - hh, p.z));
        }
        addRibbonStrip(posPts, negPts, isCore, true);
      };
      buildAnchorBand(halfH, false);
      buildAnchorBand(halfH * 0.42, true);
    }

    if (style === "ribbon") {
      return totalQuads;
    }

    const bodyWorld = new THREE.Vector3();
    this.heroRig.pivots.body.getWorldPosition(bodyWorld);
    const centerY = Math.max(1.12, bodyWorld.y + 0.50);
    const arcCenter = new THREE.Vector3(bodyWorld.x, centerY, bodyWorld.z);
    const poseNow = evaluatePose(motion, frame);
    const baseYaw = deg2rad(poseNow.body?.rot?.[1] || 0) * 0.25;

    const rotateZxy = (lx, ly, lz, tRad, rRad, yRad) => {
      const cz = Math.cos(tRad);
      const sz = Math.sin(tRad);
      const x1 = lx * cz - ly * sz;
      const y1 = lx * sz + ly * cz;
      const cx = Math.cos(rRad);
      const sx = Math.sin(rRad);
      const y2 = y1 * cx - lz * sx;
      const z2 = y1 * sx + lz * cx;
      const cy = Math.cos(yRad);
      const sy = Math.sin(yRad);
      return [x1 * cy + z2 * sy, y2, -x1 * sy + z2 * cy];
    };
    const toWorldWithRot = (lx, ly, lz, tRad, rRad, yRad) => {
      if (!Number.isFinite(lx) || !Number.isFinite(ly) || !Number.isFinite(lz)) return null;
      const r = rotateZxy(lx, ly, lz, tRad, rRad, yRad);
      const wx = arcCenter.x + r[0];
      const wy = arcCenter.y + r[1];
      const wz = arcCenter.z + r[2];
      if (!Number.isFinite(wx) || !Number.isFinite(wy) || !Number.isFinite(wz)) return null;
      return new THREE.Vector3(wx, wy, wz);
    };
    const toWorldSlash = (lx, ly, lz) => {
      const r = rotateZxy(lx, ly, lz, tiltRad, rollRad, baseYaw);
      return new THREE.Vector3(arcCenter.x + r[0], arcCenter.y + r[1], arcCenter.z + r[2]);
    };

    const addWorldZigzagBolt = (startW, endW, boltWidth, rScale, boltSeed, bowZ = 0) => {
      const dx = endW.x - startW.x;
      const dy = endW.y - startW.y;
      const dz = endW.z - startW.z;
      const len = Math.hypot(dx, dy, dz);
      if (!Number.isFinite(len) || len < 1e-4) return;
      const dirX = dx / len;
      const dirY = dy / len;
      const dirZ = dz / len;
      const refX = Math.abs(dirY) > 0.92 ? 1 : 0;
      const refY = Math.abs(dirY) > 0.92 ? 0 : 1;
      const refZ = 0;
      let rX = dirY * refZ - dirZ * refY;
      let rY = dirZ * refX - dirX * refZ;
      let rZ = dirX * refY - dirY * refX;
      const rLen = Math.hypot(rX, rY, rZ);
      if (rLen < 1e-6) return;
      rX /= rLen; rY /= rLen; rZ /= rLen;
      const uX = rY * dirZ - rZ * dirY;
      const uY = rZ * dirX - rX * dirZ;
      const uZ = rX * dirY - rY * dirX;

      const segs = 14;
      const halfW = Math.max(0.065, boltWidth * 0.24) * rScale;
      const coreHalfW = halfW * 0.45;
      const kinkAmp = clamp(len * 0.08, 0.14, 0.48);
      const phase = (boltSeed & 0xff) * 0.13;
      for (let layer = 0; layer < 2; layer += 1) {
        const isCore = layer === 1;
        const hw = isCore ? coreHalfW : halfW;
        for (let plane = 0; plane < 2; plane += 1) {
          const wX = (plane === 0 ? rX : uX) * hw;
          const wY = (plane === 0 ? rY : uY) * hw;
          const wZ = (plane === 0 ? rZ : uZ) * hw;
          const posPts = [];
          const negPts = [];
          for (let i = 0; i <= segs; i += 1) {
            const u = i / segs;
            const kEnv = Math.sin(u * Math.PI);
            const kinkR = (i === 0 || i === segs)
              ? 0
              : ((i % 2 === 0 ? 1 : -1) * (kinkAmp + 0.10 * Math.sin(i * 2.3 + prog * 14.0 + phase)) * kEnv);
            const kinkU = (i === 0 || i === segs)
              ? 0
              : ((i % 3 === 0 ? 1 : -0.65) * kinkAmp * 0.65 * kEnv);
            const cx = startW.x + dx * u + rX * kinkR + uX * kinkU;
            const cy = startW.y + dy * u + rY * kinkR + uY * kinkU;
            const cz = startW.z + dz * u + rZ * kinkR + uZ * kinkU + bowZ * kEnv;
            posPts.push(new THREE.Vector3(cx + wX, cy + wY, cz + wZ));
            negPts.push(new THREE.Vector3(cx - wX, cy - wY, cz - wZ));
          }
          addRibbonStrip(posPts, negPts, isCore, true);
        }
      }
    };

    const rawArc = (trail.arcDeg === undefined || trail.arcDeg === null || trail.arcDeg === "" || !Number.isFinite(Number(trail.arcDeg)))
      ? 90
      : Number(trail.arcDeg);
    const commonSweepFrac = Math.min(1, 0.45 + prog * 0.95);

    if (style === "thrust") {
      if (rawArc >= 180) {
        if (String(motion.id || "").toLowerCase() === "mage_chain_lightning") {
          applyPoseToRig(this.heroRig, this.lastPose || poseNow, { hasAnyRootPos });
          const startW = anchor === "weapon"
            ? new THREE.Vector3(0, 0, 0.98).applyMatrix4(this.heroRig.pivots.weapon.matrixWorld)
            : arcCenter.clone();
          const boltSeed = hashString(String(trail.id || "chain"));
          addWorldZigzagBolt(startW, STUDIO_CHAIN_TARGETS[0], width, radiusScale, boltSeed, 0);
          addWorldZigzagBolt(STUDIO_CHAIN_TARGETS[0], STUDIO_CHAIN_TARGETS[1], width * 0.88, radiusScale, boltSeed + 37, -0.35);
          addWorldZigzagBolt(STUDIO_CHAIN_TARGETS[1], STUDIO_CHAIN_TARGETS[2], width * 0.82, radiusScale, boltSeed + 74, -0.38);
          return totalQuads;
        }
        const segs = 14;
        const boltLen = 2.55 * radiusScale * Math.min(1.0, 0.55 + prog * 0.65);
        const halfW = Math.max(0.065, width * 0.24) * radiusScale;
        const coreHalfW = halfW * 0.45;
        for (let layer = 0; layer < 2; layer += 1) {
          const isCore = layer === 1;
          const hw = isCore ? coreHalfW : halfW;
          for (let plane = 0; plane < 2; plane += 1) {
            const dx = plane === 0 ? hw : 0;
            const dy = plane === 1 ? hw : 0;
            const posPts = [];
            const negPts = [];
            for (let i = 0; i <= segs; i += 1) {
              const u = i / segs;
              const z = 0.25 + u * boltLen;
              const kEnv = Math.sin(u * Math.PI);
              const kinkX = (i === 0 || i === segs)
                ? 0.0
                : ((i % 2 === 0 ? 1.0 : -1.0) * (0.28 + 0.12 * Math.sin(i * 2.3 + prog * 14.0)) * kEnv);
              const kinkY = (i === 0 || i === segs)
                ? 0.0
                : ((i % 3 === 0 ? 1.0 : -0.65) * 0.18 * kEnv);
              posPts.push(toWorldWithRot(kinkX + dx, kinkY + dy, z, tiltRad, rollRad, baseYaw));
              negPts.push(toWorldWithRot(kinkX - dx, kinkY - dy, z, tiltRad, rollRad, baseYaw));
            }
            addRibbonStrip(posPts, negPts, isCore, true);
          }
        }
        return totalQuads;
      }
      const sweepFrac = Math.min(1, 0.35 + prog * 0.85);
      const thrustLen = 2.35 * radiusScale * sweepFrac;
      const baseHalfW = Math.max(0.20, width * 0.60) * radiusScale;
      const segs = 12;
      const buildLance = (verticalPlane, wScale, isCore) => {
        const leftPts = [];
        const rightPts = [];
        for (let i = 0; i <= segs; i += 1) {
          const u = i / segs;
          const z = 0.25 + u * thrustLen;
          const taper = Math.max(0.03, Math.sin(Math.pow(u, 0.7) * Math.PI) * (1 - u * 0.22));
          const hw = baseHalfW * wScale * taper;
          if (verticalPlane) {
            leftPts.push(toWorldSlash(0, hw, z));
            rightPts.push(toWorldSlash(0, -hw, z));
          } else {
            leftPts.push(toWorldSlash(-hw, 0, z));
            rightPts.push(toWorldSlash(hw, 0, z));
          }
        }
        addRibbonStrip(leftPts, rightPts, isCore, true);
      };
      buildLance(false, 1.0, false);
      buildLance(true, 1.0, false);
      buildLance(false, 0.42, true);
      buildLance(true, 0.42, true);
      return totalQuads;
    }

    if (style === "helix") {
      const segs = 36;
      const verticalMode = rawArc > 90;
      const outerHalfW = Math.max(0.14, width * 0.48) * 0.5;
      const coreHalfW = outerHalfW * 0.42;
      const helixSpan = verticalMode ? 2.4 * radiusScale * commonSweepFrac : 2.6 * radiusScale * commonSweepFrac;
      const rad = verticalMode
        ? (0.85 + width * 0.55) * radiusScale
        : (0.38 + width * 0.45) * radiusScale;
      const turns = verticalMode ? 2.5 : 2.2;
      for (let strand = 0; strand < 2; strand += 1) {
        const phase = strand * Math.PI + prog * Math.PI * 1.5;
        for (let layer = 0; layer < 2; layer += 1) {
          const isCore = layer === 1;
          const layerHalfW = isCore ? coreHalfW : outerHalfW;
          const posPts = [];
          const negPts = [];
          for (let i = 0; i <= segs; i += 1) {
            const u = i / segs;
            const theta = phase + u * turns * Math.PI * 2;
            const ct = Math.cos(theta);
            const st = Math.sin(theta);
            const taper = 0.30 + 0.70 * Math.sin(u * Math.PI);
            const hw = layerHalfW * taper;
            let cx, cy, cz, wx, wy, wz;
            if (verticalMode) {
              cx = ct * rad;
              cy = -0.7 + u * helixSpan;
              cz = st * rad;
              wx = ct * 0.6 * hw;
              wy = 0.8 * hw;
              wz = st * 0.6 * hw;
            } else {
              cx = ct * rad;
              cy = st * rad;
              cz = 0.20 + u * helixSpan;
              wx = ct * 0.8 * hw;
              wy = st * 0.8 * hw;
              wz = 0.6 * hw;
            }
            posPts.push(toWorldWithRot(cx + wx, cy + wy, cz + wz, tiltRad, rollRad, baseYaw));
            negPts.push(toWorldWithRot(cx - wx, cy - wy, cz - wz, tiltRad, rollRad, baseYaw));
          }
          addRibbonStrip(posPts, negPts, isCore, true);
        }
      }
      return totalQuads;
    }

    if (style === "dome") {
      const r = Math.max(0.9, Math.min(2.8, (1.15 + width * 0.75) * radiusScale));
      const centerZ = anchor === "target" ? 2.4 : 0.0;
      const yBase = -Math.min(0.95, r * 0.55);
      const outerHalfW = Math.max(0.10, width * 0.34) * 0.5;
      const coreHalfW = outerHalfW * 0.42;
      const latSegs = 20;
      const archSegs = 8;
      const activeAz = Math.PI * 2 * commonSweepFrac;

      for (const latDeg of [18, 48, 74]) {
        const latRad = deg2rad(latDeg);
        const cosL = Math.cos(latRad);
        const sinL = Math.sin(latRad);
        for (let layer = 0; layer < 2; layer += 1) {
          const isCore = layer === 1;
          const rLayer = isCore ? Math.max(0.4, r - 0.02) : r;
          const hw = isCore ? coreHalfW : outerHalfW;
          const posPts = [];
          const negPts = [];
          for (let i = 0; i <= latSegs; i += 1) {
            const u = i / latSegs;
            const az = u * activeAz;
            const sa = Math.sin(az);
            const ca = Math.cos(az);
            const cx = rLayer * cosL * sa;
            const cy = yBase + rLayer * sinL;
            const cz = centerZ + rLayer * cosL * ca;
            const wx = -sinL * sa * hw;
            const wy = cosL * hw;
            const wz = -sinL * ca * hw;
            posPts.push(toWorldWithRot(cx + wx, cy + wy, cz + wz, tiltRad, rollRad, baseYaw));
            negPts.push(toWorldWithRot(cx - wx, cy - wy, cz - wz, tiltRad, rollRad, baseYaw));
          }
          addRibbonStrip(posPts, negPts, isCore, true);
        }
      }

      const maxElevRad = deg2rad(88 * commonSweepFrac);
      for (const lonDeg of [0, 45, 90, 135]) {
        for (let side = 0; side < 2; side += 1) {
          const azRad = deg2rad(lonDeg + side * 180);
          const sa = Math.sin(azRad);
          const ca = Math.cos(azRad);
          const tx = ca;
          const tz = -sa;
          for (let layer = 0; layer < 2; layer += 1) {
            const isCore = layer === 1;
            const rLayer = isCore ? Math.max(0.4, r - 0.02) : r;
            const hw = isCore ? coreHalfW : outerHalfW;
            const posPts = [];
            const negPts = [];
            for (let i = 0; i <= archSegs; i += 1) {
              const u = i / archSegs;
              const elev = u * maxElevRad;
              const ce = Math.cos(elev);
              const se = Math.sin(elev);
              const cx = rLayer * ce * sa;
              const cy = yBase + rLayer * se;
              const cz = centerZ + rLayer * ce * ca;
              const wx = tx * hw;
              const wz = tz * hw;
              posPts.push(toWorldWithRot(cx + wx, cy, cz + wz, tiltRad, rollRad, baseYaw));
              negPts.push(toWorldWithRot(cx - wx, cy, cz - wz, tiltRad, rollRad, baseYaw));
            }
            addRibbonStrip(posPts, negPts, isCore, true);
          }
        }
      }
      return totalQuads;
    }

    if (style === "grid") {
      const absTiltDeg = hasExplicitTilt ? Math.abs(rawTilt) : 0;
      const cageMode = anchor === "feet" || absTiltDeg >= 60;
      if (cageMode) {
        const r = 1.1 * radiusScale;
        const h = 2.1 * radiusScale * commonSweepFrac;
        const centerZ = anchor === "target" ? 2.4 : 0.0;
        const yBase = -0.95;
        const outerHalfW = Math.max(0.08, width * 0.24) * 0.5;
        const coreHalfW = outerHalfW * 0.42;
        const pillarSegs = 4;
        const ringSegs = 24;

        for (let k = 0; k < 6; k += 1) {
          const az = (k / 6) * Math.PI * 2;
          const sa = Math.sin(az);
          const ca = Math.cos(az);
          const px = r * sa;
          const pz = centerZ + r * ca;
          for (let plane = 0; plane < 2; plane += 1) {
            const dirX = plane === 0 ? ca : sa;
            const dirZ = plane === 0 ? -sa : ca;
            for (let layer = 0; layer < 2; layer += 1) {
              const isCore = layer === 1;
              const hw = isCore ? coreHalfW : outerHalfW;
              const dx = dirX * hw;
              const dz = dirZ * hw;
              const posPts = [];
              const negPts = [];
              for (let i = 0; i <= pillarSegs; i += 1) {
                const u = i / pillarSegs;
                const ly = yBase + u * h;
                posPts.push(toWorldWithRot(px + dx, ly, pz + dz, 0, rollRad, baseYaw));
                negPts.push(toWorldWithRot(px - dx, ly, pz - dz, 0, rollRad, baseYaw));
              }
              addRibbonStrip(posPts, negPts, isCore, true);
            }
          }
        }

        for (const rf of [0.30, 0.85]) {
          const ly = yBase + h * rf;
          for (let layer = 0; layer < 2; layer += 1) {
            const isCore = layer === 1;
            const rLayer = isCore ? Math.max(0.4, r - 0.02) : r;
            const hw = (isCore ? coreHalfW : outerHalfW) * 1.15;
            const posPts = [];
            const negPts = [];
            for (let i = 0; i <= ringSegs; i += 1) {
              const u = i / ringSegs;
              const az = u * Math.PI * 2;
              const lx = rLayer * Math.sin(az);
              const lz = centerZ + rLayer * Math.cos(az);
              posPts.push(toWorldWithRot(lx, ly + hw, lz, 0, rollRad, baseYaw));
              negPts.push(toWorldWithRot(lx, ly - hw, lz, 0, rollRad, baseYaw));
            }
            addRibbonStrip(posPts, negPts, isCore, true);
          }
        }
        return totalQuads;
      }

      const zFront = 0.7 + 1.4 * commonSweepFrac;
      const netW = 2.2 * radiusScale;
      const netH = 1.6 * radiusScale;
      const outerHalfW = Math.max(0.08, width * 0.26) * 0.5;
      const coreHalfW = outerHalfW * 0.42;
      const barSegs = 6;

      for (let k = 0; k < 4; k += 1) {
        const nx = -1 + (2 * k) / 3;
        const bx = nx * (netW * 0.5);
        for (let plane = 0; plane < 2; plane += 1) {
          for (let layer = 0; layer < 2; layer += 1) {
            const isCore = layer === 1;
            const hw = isCore ? coreHalfW : outerHalfW;
            const dx = plane === 0 ? hw : 0;
            const dz = plane === 1 ? hw : 0;
            const posPts = [];
            const negPts = [];
            for (let i = 0; i <= barSegs; i += 1) {
              const u = i / barSegs;
              const ny = -1 + 2 * u;
              const by = ny * (netH * 0.5);
              const bz = zFront - 0.16 * radiusScale * (nx * nx + ny * ny);
              posPts.push(toWorldWithRot(bx + dx, by, bz + dz, tiltRad, rollRad, baseYaw));
              negPts.push(toWorldWithRot(bx - dx, by, bz - dz, tiltRad, rollRad, baseYaw));
            }
            addRibbonStrip(posPts, negPts, isCore, true);
          }
        }
      }

      for (let k = 0; k < 4; k += 1) {
        const ny = -1 + (2 * k) / 3;
        const by = ny * (netH * 0.5);
        for (let plane = 0; plane < 2; plane += 1) {
          for (let layer = 0; layer < 2; layer += 1) {
            const isCore = layer === 1;
            const hw = isCore ? coreHalfW : outerHalfW;
            const dy = plane === 0 ? hw : 0;
            const dz = plane === 1 ? hw : 0;
            const posPts = [];
            const negPts = [];
            for (let i = 0; i <= barSegs; i += 1) {
              const u = i / barSegs;
              const nx = -1 + 2 * u;
              const bx = nx * (netW * 0.5);
              const bz = zFront - 0.16 * radiusScale * (nx * nx + ny * ny);
              posPts.push(toWorldWithRot(bx, by + dy, bz + dz, tiltRad, rollRad, baseYaw));
              negPts.push(toWorldWithRot(bx, by - dy, bz - dz, tiltRad, rollRad, baseYaw));
            }
            addRibbonStrip(posPts, negPts, isCore, true);
          }
        }
      }
      return totalQuads;
    }

    if (style === "rain_bars") {
      const barCount = 5;
      const barSegs = 6;
      const barLen = 2.05 * radiusScale;
      const outerHalfW = Math.max(0.12, width * 0.38) * 0.5;
      const coreHalfW = outerHalfW * 0.42;
      const surroundMode = anchor === "feet" || anchor === "body";

      for (let b = 0; b < barCount; b += 1) {
        let baseX;
        let baseZ;
        if (surroundMode) {
          const az = (b / barCount) * Math.PI * 2 + 0.35;
          const ringR = (0.85 + 0.65 * (b % 2 === 0 ? 1.0 : 0.65)) * radiusScale;
          baseX = Math.cos(az) * ringR;
          baseZ = Math.sin(az) * ringR;
        } else {
          const frac = barCount <= 1 ? 0.5 : b / (barCount - 1);
          baseX = (frac - 0.5) * 2.2 * radiusScale;
          const zOrder = ((b * 2) % barCount) / Math.max(1, barCount - 1);
          baseZ = 1.6 + zOrder * 1.6;
        }

        const stagger = ((b * 2) % barCount) * 0.05;
        const barProg = Math.max(0, Math.min(1, (prog - stagger * 0.5) / (1 - stagger * 0.5)));
        const yHead = 1.65 - barProg * 2.90;
        const dropLeadX = -(1 - barProg) * 1.6 * Math.sin(tiltRad);
        const dropLeadZ = (1 - barProg) * 1.0 * Math.sin(rollRad);
        const originX = baseX + dropLeadX;
        const originZ = baseZ + dropLeadZ;

        for (let plane = 0; plane < 2; plane += 1) {
          for (let layer = 0; layer < 2; layer += 1) {
            const isCore = layer === 1;
            const layerHalfW = isCore ? coreHalfW : outerHalfW;
            const posPts = [];
            const negPts = [];
            for (let i = 0; i <= barSegs; i += 1) {
              const s = i / barSegs;
              const taper = Math.max(0.08, Math.sin(Math.pow(s, 0.65) * Math.PI));
              const hw = layerHalfW * taper;
              const localY = s * barLen;
              const dx = plane === 0 ? hw : 0;
              const dz = plane === 1 ? hw : 0;
              const pRot = rotateZxy(dx, localY, dz, tiltRad, rollRad, 0);
              const nRot = rotateZxy(-dx, localY, -dz, tiltRad, rollRad, 0);
              posPts.push(toWorldWithRot(originX + pRot[0], yHead + pRot[1], originZ + pRot[2], 0, 0, baseYaw));
              negPts.push(toWorldWithRot(originX + nRot[0], yHead + nRot[1], originZ + nRot[2], 0, 0, baseYaw));
            }
            addRibbonStrip(posPts, negPts, isCore, true);
          }
        }
      }
      return totalQuads;
    }

    // Crescent & Ring slash arc around hero
    const arcDeg = style === "ring" ? 360 : rawArc;
    if (arcDeg > 0) {
      const arcRad = deg2rad(arcDeg);
      const sweepFrac = Math.min(1, 0.45 + prog * 0.95);
      const activeArc = arcRad * sweepFrac;
      const arcWidth = Math.max(0.48, width);
      const clampRange = (v, lo, hi) => Math.max(lo, Math.min(hi, v));
      const outerRadius = style === "ring"
        ? clampRange((1.55 + arcWidth * 0.65) * radiusScale, 1.0, 3.0)
        : (Math.abs(radiusScale - 1.0) < 1e-5
          ? clampRange(1.48 + arcWidth * 0.68, 1.50, 1.95)
          : clampRange((1.48 + arcWidth * 0.68) * radiusScale, 0.95, 2.85));

      let swingDy = 1.0;
      if (points.length >= 2) {
        swingDy = points[points.length - 1].tip.y - points[0].tip.y;
      } else if (!hasExplicitTilt && style !== "ring") {
        const prevPose = evaluatePose(motion, Math.max(Number(trail.startFrame), frame - 4));
        swingDy = ((poseNow.rightArm?.pos?.[1] || 0) - (prevPose.rightArm?.pos?.[1] || 0))
          + ((poseNow.weapon?.rot?.[0] || 0) - (prevPose.weapon?.rot?.[0] || 0)) * 0.01;
      }
      const tiltSign = Math.abs(swingDy) > 0.08 ? Math.sign(swingDy) : 1;
      const tiltSpan = (hasExplicitTilt || style === "ring") ? 0 : 0.28 * tiltSign;
      const bankY = style === "ring" ? 0.0 : (hasExplicitTilt ? 0.0 : 0.14 * tiltSign);
      const minTaper = style === "ring" && sweepFrac >= 0.98 ? 0.75 : 0.05;

      const crescentTaper = (u) => {
        const raw = Math.pow(Math.max(1e-4, u), 0.85) * Math.pow(Math.max(1e-4, 1 - u), 0.5);
        return Math.max(minTaper, Math.min(1, raw / 0.41));
      };

      const segs = style === "ring" ? 36 : 28;
      const buildCrescentRibbon = (offsetFromOuter, radialThick, bankScale, isCore, alphaScale = 1.0) => {
        const outerPts = [];
        const innerPts = [];
        for (let i = 0; i <= segs; i += 1) {
          const u = i / segs;
          const ang = (-0.5 + u) * activeArc;
          const sx = Math.sin(ang);
          const cz = Math.cos(ang);
          const taper = crescentTaper(u);
          const yMid = (u - 0.5) * tiltSpan;
          const rOut = outerRadius - offsetFromOuter * taper;
          const rIn = Math.max(0.45 * radiusScale, rOut - radialThick * taper);
          const bankOff = bankY * (0.5 + 0.5 * taper) * bankScale;
          outerPts.push(toWorldSlash(sx * rOut, yMid + bankOff, cz * rOut));
          innerPts.push(toWorldSlash(sx * rIn, yMid - bankOff, cz * rIn));
        }
        addRibbonStrip(outerPts, innerPts, isCore, true, alphaScale);
      };

      buildCrescentRibbon(0.0, arcWidth, 1.0, false, 1.0);
      buildCrescentRibbon(0.03, arcWidth * 0.44, 0.55, true, 0.95);
    }
    return totalQuads;
  }

  _updateCutinOverlay(cutin) {
    const { overlay, barTop, barBottom, accent, title, subtitle } = this.cutinDom;
    if (!cutin) {
      overlay.classList.add("hidden");
      overlay.setAttribute("aria-hidden", "true");
      return;
    }
    overlay.classList.remove("hidden");
    overlay.setAttribute("aria-hidden", "false");
    const ratioPct = Math.round((Number(cutin.barRatio) || 0.14) * 100);
    barTop.style.height = `${ratioPct}%`;
    barBottom.style.height = `${ratioPct}%`;
    const accentColor = cutin.accentColor || "#FFB830";
    accent.style.background = accentColor;
    barTop.style.borderBottomColor = accentColor;
    barBottom.style.borderTopColor = accentColor;
    title.textContent = cutin.title || "";
    subtitle.textContent = cutin.subtitle || "";
  }

  _applyFrameCamera(motion, frame, activeCutin, cameraTrackEnabled) {
    const fx = (this.applyCameraFx && cameraTrackEnabled) ? evaluateCameraFx(motion, frame) : null;
    const rollDelta = fx ? clamp(Number(fx.rollDelta) || 0, -45, 45) : 0;
    const cutinMode = (this.applyCameraFx && activeCutin && activeCutin.cameraMode)
      ? String(activeCutin.cameraMode).trim().toLowerCase()
      : "";
    this._activeRollDelta = rollDelta;
    this._activeCameraMode = cutinMode;

    if (this.preset === "free") {
      this.controls.update();
      return;
    }
    // Re-apply base preset before adding delta FX so scrubbing is 100% deterministic
    const prevPreset = this.preset;
    this.applyPreset(prevPreset);

    if (!this.applyCameraFx) return;

    if (cutinMode) {
      const cStart = Number(activeCutin.startFrame) || 0;
      const cEnd = Number(activeCutin.endFrame) || cStart + 1;
      const cSpan = Math.max(1, cEnd - cStart);
      const cProg = clamp((frame - cStart) / cSpan, 0, 1);
      switch (cutinMode) {
        case "hero_closeup":
          this.camera.position.set(-2.25, 1.55, 3.55);
          this.controls.target.set(0.0, 1.28, 0.10);
          this.camera.fov = 50;
          break;
        case "dramatic_front":
          this.camera.position.set(0.85, 1.28, 2.75);
          this.controls.target.set(0.0, 1.22, 0.05);
          this.camera.fov = 46;
          break;
        case "low_hero":
          this.camera.position.set(-1.45, 0.42, 2.35);
          this.controls.target.set(0.0, 1.38, 0.0);
          this.camera.fov = 52;
          break;
        case "orbit_slash": {
          const orbitAz = deg2rad(-55 + cProg * 125);
          const orbitR = 3.15;
          this.camera.position.set(
            Math.sin(orbitAz) * orbitR,
            1.35 + Math.sin(cProg * Math.PI) * 0.35,
            Math.cos(orbitAz) * orbitR
          );
          this.controls.target.set(0.0, 1.15, 0.35);
          this.camera.fov = 54;
          break;
        }
        case "overhead_drop":
          this.camera.position.set(-1.15, 4.35, -1.65);
          this.controls.target.set(0.0, 0.85, 1.15);
          this.camera.fov = 56;
          break;
        case "side_dash":
          this.camera.position.set(-3.35, 1.22, 0.45 + cProg * 1.15);
          this.controls.target.set(0.0, 1.10, 0.85 + cProg * 0.95);
          this.camera.fov = 52;
          break;
        default:
          break;
      }
    }

    if (fx) {
      this.camera.position.x += fx.offset[0];
      this.camera.position.y += fx.offset[1];
      this.camera.position.z += fx.offset[2];
      if (fx.shake > 0) {
        const sx = Math.sin(frame * 17.3) * fx.shake * 0.18;
        const sy = Math.cos(frame * 23.1) * fx.shake * 0.18;
        this.camera.position.x += sx;
        this.camera.position.y += sy;
      }
      // Apply yaw/pitch delta around target
      const rel = this.camera.position.clone().sub(this.controls.target);
      rel.applyAxisAngle(new THREE.Vector3(0, 1, 0), deg2rad(fx.yawDelta));
      rel.applyAxisAngle(new THREE.Vector3(1, 0, 0), deg2rad(fx.pitchDelta));
      this.camera.position.copy(this.controls.target).add(rel);
      this.camera.fov = Math.max(30, Math.min(100, this.camera.fov + fx.fovDelta));
    }

    this.camera.updateProjectionMatrix();
    this.controls.update();

    // Apply Dutch camera roll (Z tilt around view axis) AFTER controls.update() so lookAt does not overwrite it
    if (Math.abs(rollDelta) > 1e-4) {
      this.camera.rotateZ(deg2rad(rollDelta));
      this.camera.updateMatrixWorld(true);
    }
  }

  _updateHud(motion, frame, activeHitboxes, activeCutin) {
    const fps = Number(motion.fps) || 60;
    const sec = (frame / fps).toFixed(2);
    this.hudDom.frameText.textContent = `F ${Math.round(frame)} / ${motion.totalFrames} (${sec}s)`;
    this.hudDom.cameraMode.textContent = PRESET_LABELS[this.preset] || this.preset;

    if (activeCutin && Number(activeCutin.timeScale) > 0) {
      this.hudDom.timeScale.textContent = `演出速度 ${Number(activeCutin.timeScale).toFixed(2)}x`;
      this.hudDom.timeScale.classList.remove("hidden");
    } else {
      this.hudDom.timeScale.classList.add("hidden");
    }

    const hitstop = activeHitboxes.reduce((m, hb) => Math.max(m, Number(hb.hitstopFrames) || 0), 0);
    if (hitstop > 0) {
      this.hudDom.hitstop.textContent = `HITSTOP ${hitstop}F`;
      this.hudDom.hitstop.classList.remove("hidden");
    } else {
      this.hudDom.hitstop.classList.add("hidden");
    }
  }
}
