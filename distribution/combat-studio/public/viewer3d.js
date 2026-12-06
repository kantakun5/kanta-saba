import * as THREE from "three";
import { OrbitControls } from "/vendor/three/OrbitControls.js";
import {
  BONE_NAMES,
  evaluatePose,
  evaluateCameraFx,
  getActiveSpans,
  computeDeterministicParticles,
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

function createTrailPixelTexture() {
  const w = 48;
  const h = 16;
  const c = document.createElement("canvas");
  c.width = w;
  c.height = h;
  const ctx = c.getContext("2d");
  ctx.clearRect(0, 0, w, h);
  for (let x = 0; x < w; x += 1) {
    const u = (x + 0.5) / w;
    for (let y = 0; y < h; y += 1) {
      const v = (y + 0.5) / h;
      // Stepped pixel-art dither toward the tail and inner edge for crisp crescent blocks
      if (u < 0.14 && v < 0.55) continue;
      if ((v < 0.32 || u < 0.32) && (x + y) % 2 === 0 && v < 0.78) continue;
      if (v < 0.16 && x % 3 !== 0) continue;
      const edgeBoost = v >= 0.68 ? 1.0 : 0.45 + 0.55 * v;
      const headBoost = 0.45 + 0.55 * Math.min(1, u * 1.25);
      const alpha = Math.min(1, edgeBoost * headBoost * 1.15);
      const bright = v >= 0.72 || u >= 0.82 ? 255 : 230;
      ctx.fillStyle = `rgba(${bright}, ${bright}, 255, ${alpha.toFixed(2)})`;
      ctx.fillRect(x, h - 1 - y, 1, 1);
    }
  }
  const tex = new THREE.CanvasTexture(c);
  tex.magFilter = THREE.NearestFilter;
  tex.minFilter = THREE.NearestFilter;
  tex.generateMipmaps = false;
  tex.needsUpdate = true;
  return tex;
}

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

function createRigHierarchy(skinMaterial, isGhost = false, ghostColor = 0x38bdf8, ghostOpacity = 0.25) {
  const mat = isGhost
    ? new THREE.MeshBasicMaterial({
        color: ghostColor,
        transparent: true,
        opacity: ghostOpacity,
        depthWrite: false,
      })
    : skinMaterial;

  const makePart = (w, h, d, offsetY, u, v, tw = 64, th = 64) => {
    const geom = new THREE.BoxGeometry(w, h, d);
    if (!isGhost) {
      applyMcBoxUv(geom, tw, th, u, v, Math.round(w * 16), Math.round(h * 16), Math.round(d * 16));
    }
    const mesh = new THREE.Mesh(geom, mat);
    mesh.position.set(0, offsetY, 0);
    return mesh;
  };

  const root = new THREE.Group();

  const bodyPivot = new THREE.Group();
  bodyPivot.position.set(0, 0.75, 0);
  const bodyMesh = makePart(0.5, 0.75, 0.25, 0.375, 16, 16);
  if (!isGhost) bodyMesh.userData.boneName = "body";
  bodyPivot.add(bodyMesh);
  root.add(bodyPivot);

  const headPivot = new THREE.Group();
  headPivot.position.set(0, 0.75, 0);
  const headMesh = makePart(0.5, 0.5, 0.5, 0.25, 0, 0);
  if (!isGhost) headMesh.userData.boneName = "head";
  headPivot.add(headMesh);
  bodyPivot.add(headPivot);

  const rightArmPivot = new THREE.Group();
  rightArmPivot.position.set(-0.375, 0.68, 0);
  const rightArmMesh = makePart(0.25, 0.75, 0.25, -0.31, 40, 16);
  if (!isGhost) rightArmMesh.userData.boneName = "rightArm";
  rightArmPivot.add(rightArmMesh);
  bodyPivot.add(rightArmPivot);

  const leftArmPivot = new THREE.Group();
  leftArmPivot.position.set(0.375, 0.68, 0);
  const leftArmMesh = makePart(0.25, 0.75, 0.25, -0.31, 32, 48);
  if (!isGhost) leftArmMesh.userData.boneName = "leftArm";
  leftArmPivot.add(leftArmMesh);
  bodyPivot.add(leftArmPivot);

  const rightLegPivot = new THREE.Group();
  rightLegPivot.position.set(-0.125, 0.75, 0);
  const rightLegMesh = makePart(0.25, 0.75, 0.25, -0.375, 0, 16);
  if (!isGhost) rightLegMesh.userData.boneName = "rightLeg";
  rightLegPivot.add(rightLegMesh);
  root.add(rightLegPivot);

  const leftLegPivot = new THREE.Group();
  leftLegPivot.position.set(0.125, 0.75, 0);
  const leftLegMesh = makePart(0.25, 0.75, 0.25, -0.375, 16, 48);
  if (!isGhost) leftLegMesh.userData.boneName = "leftLeg";
  leftLegPivot.add(leftLegMesh);
  root.add(leftLegPivot);

  const weaponPivot = new THREE.Group();
  weaponPivot.position.set(0, -0.58, 0.08);
  rightArmPivot.add(weaponPivot);

  let weaponMeshes = null;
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
  } else {
    const ghostWeapon = new THREE.Mesh(
      new THREE.BoxGeometry(0.06, 0.08, 0.65),
      mat
    );
    ghostWeapon.position.set(0, 0, 0.32);
    weaponPivot.add(ghostWeapon);
  }

  return {
    root,
    pivots: {
      head: headPivot,
      body: bodyPivot,
      rightArm: rightArmPivot,
      leftArm: leftArmPivot,
      rightLeg: rightLegPivot,
      leftLeg: leftLegPivot,
      weapon: weaponPivot,
    },
    boneVisuals: {
      head: headMesh,
      body: bodyMesh,
      rightArm: rightArmMesh,
      leftArm: leftArmMesh,
      rightLeg: rightLegMesh,
      leftLeg: leftLegMesh,
      weapon: weaponPivot,
    },
    basePositions: {
      head: new THREE.Vector3(0, 0.75, 0),
      body: new THREE.Vector3(0, 0.75, 0),
      rightArm: new THREE.Vector3(-0.375, 0.68, 0),
      leftArm: new THREE.Vector3(0.375, 0.68, 0),
      rightLeg: new THREE.Vector3(-0.125, 0.75, 0),
      leftLeg: new THREE.Vector3(0.125, 0.75, 0),
      weapon: new THREE.Vector3(0, -0.58, 0.08),
    },
    weaponMeshes,
  };
}

function applyPoseToRig(rig, pose) {
  const bodyOffset = pose.body?.pos || [0, 0, 0];
  for (const name of BONE_NAMES) {
    const pivot = rig.pivots[name];
    const base = rig.basePositions[name];
    const bone = pose[name] || { pos: [0, 0, 0], rot: [0, 0, 0] };
    const p = bone.pos || [0, 0, 0];
    const r = bone.rot || [0, 0, 0];
    if (name === "rightLeg" || name === "leftLeg") {
      // Follow horizontal/vertical root displacement from body, plus leg offset
      pivot.position.set(base.x + p[0] + bodyOffset[0], base.y + p[1] + bodyOffset[1], base.z + p[2] + bodyOffset[2]);
    } else {
      pivot.position.set(base.x + p[0], base.y + p[1], base.z + p[2]);
    }
    pivot.rotation.set(deg2rad(r[0]), deg2rad(r[1]), deg2rad(r[2]), "YXZ");
  }
  rig.root.updateMatrixWorld(true);
}

function createDummyTarget() {
  const group = new THREE.Group();
  group.position.set(0, 0, 3.0);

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

    this.preset = "right_shoulder";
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

    // Target dummy at z = +3.0
    this.dummy = createDummyTarget();
    this.scene.add(this.dummy);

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

    this.heroRig = createRigHierarchy(this.skinMaterial, false);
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

    // Dynamic VFX groups
    this.trailGroup = new THREE.Group();
    this.particleGroup = new THREE.Group();
    this.hitboxGroup = new THREE.Group();
    this.scene.add(this.trailGroup, this.particleGroup, this.hitboxGroup);

    // Bone selection highlight & raycasting
    this.boneHighlight = new THREE.BoxHelper(this.heroRig.boneVisuals.head, 0x22d3ee);
    this.boneHighlight.visible = false;
    this.boneHighlight.material.transparent = true;
    this.boneHighlight.material.opacity = 0.78;
    this.scene.add(this.boneHighlight);
    this.raycaster = new THREE.Raycaster();
    this._bindBoneClickSelect();

    // Crisp pixel-art ribbon texture & particle voxel pool
    this.trailTexture = createTrailPixelTexture();
    this.particlePool = [];
    this.particleGeom = new THREE.BoxGeometry(1, 1, 1);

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

  _updateBoneHighlight() {
    if (!this.boneHighlight) return;
    if (!this.selectedBone) {
      this.boneHighlight.visible = false;
      return;
    }
    const target = this.selectedBone === "weapon"
      ? (this.heroRig.weaponMeshes?.[this.lastWeaponType] || this.heroRig.pivots.weapon)
      : this.heroRig.boneVisuals?.[this.selectedBone];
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
    this.preset = preset;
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

  _getAnchorWorldPos(anchor) {
    const v = new THREE.Vector3();
    if (anchor === "weapon") {
      this.heroRig.pivots.weapon.getWorldPosition(v);
      return [v.x, v.y, v.z];
    }
    if (anchor === "leftArm") {
      v.set(0, -0.58, 0.08).applyMatrix4(this.heroRig.pivots.leftArm.matrixWorld);
      return [v.x, v.y, v.z];
    }
    if (anchor === "head") {
      this.heroRig.pivots.head.getWorldPosition(v);
      return [v.x, v.y + 0.2, v.z];
    }
    if (anchor === "body") {
      this.heroRig.pivots.body.getWorldPosition(v);
      return [v.x, v.y + 0.35, v.z];
    }
    if (anchor === "feet") {
      this.heroRig.pivots.body.getWorldPosition(v);
      const bodyY = this.heroRig.pivots.body.position.y - this.heroRig.basePositions.body.y;
      return [v.x, Math.max(0.05, 0.08 + bodyY * 0.2), v.z];
    }
    if (anchor === "target") {
      return [0, 1.15, 3.0];
    }
    return [0, 1.0, 0];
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
    this._clearGroup(this.trailGroup);
    this._clearGroup(this.particleGroup);
    this._clearGroup(this.hitboxGroup);
    this.particlePool = [];
    if (this.skinTexture) this.skinTexture.dispose();
    if (this.trailTexture) this.trailTexture.dispose();
    if (this.particleGeom) this.particleGeom.dispose();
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

  renderFrame(motion, frame, trackVisibility) {
    if (!motion) return;
    const weaponType = resolveWeaponType(motion.weapon);
    this.lastWeaponType = weaponType;
    if (this.heroRig.weaponMeshes) {
      for (const [key, mesh] of Object.entries(this.heroRig.weaponMeshes)) {
        mesh.visible = key === weaponType;
      }
    }

    // 1. Bones
    const pose = trackVisibility.bones
      ? evaluatePose(motion, frame)
      : evaluatePose({ bones: {} }, 0);
    this.lastPose = pose;
    applyPoseToRig(this.heroRig, pose);

    // 2. Onion skin
    for (const spec of this.onionSpecs) {
      const gf = frame + spec.offset;
      if (this.showOnion && trackVisibility.bones && gf >= 0 && gf <= motion.totalFrames) {
        spec.rig.root.visible = true;
        applyPoseToRig(spec.rig, evaluatePose(motion, gf));
      } else {
        spec.rig.root.visible = false;
      }
    }

    // 3. Trails
    this._clearGroup(this.trailGroup);
    if (trackVisibility.trails) {
      const activeTrails = getActiveSpans(motion.trails, frame);
      for (const tr of activeTrails) {
        this._renderTrail(motion, tr, frame);
      }
      // Restore hero pose after sampling trail frames
      applyPoseToRig(this.heroRig, pose);
    }

    // 4. Particles (deterministic per-frame voxel cubes)
    let usedParticles = 0;
    if (trackVisibility.particles) {
      const activeEmitters = getActiveSpans(motion.particles, frame);
      for (const em of activeEmitters) {
        const anchorPos = this._getAnchorWorldPos(em.anchor || "weapon");
        const items = computeDeterministicParticles(em, frame, motion.fps, anchorPos);
        const color = new THREE.Color(em.color || "#5CE1E6");
        for (const pt of items) {
          let mesh = this.particlePool[usedParticles];
          if (!mesh) {
            mesh = new THREE.Mesh(
              this.particleGeom,
              new THREE.MeshBasicMaterial({ color: 0xffffff })
            );
            this.particlePool.push(mesh);
            this.particleGroup.add(mesh);
          }
          mesh.visible = true;
          mesh.material.color.copy(color);
          mesh.position.set(pt.x, pt.y, pt.z);
          mesh.scale.setScalar(pt.size);
          mesh.rotation.set(pt.rot, pt.rot * 0.7, 0);
          usedParticles += 1;
        }
      }
    }
    for (let i = usedParticles; i < this.particlePool.length; i += 1) {
      this.particlePool[i].visible = false;
    }

    // 5. Hitboxes
    this._clearGroup(this.hitboxGroup);
    const activeHitboxes = trackVisibility.hitboxes ? getActiveSpans(motion.hitboxes, frame) : [];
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

    // 6. Cut-in overlay & timeScale
    const activeCutins = trackVisibility.cutin ? getActiveSpans(motion.cutin, frame) : [];
    const activeCutin = activeCutins.length > 0 ? activeCutins[0] : null;
    this._updateCutinOverlay(activeCutin);

    // 7. Camera FX
    this._applyFrameCamera(motion, frame, activeCutin, trackVisibility.camera);

    // 8. Bone selection highlight & HUD
    this._updateBoneHighlight();
    this._updateHud(motion, frame, activeHitboxes, activeCutin);

    this.renderer.render(this.scene, this.camera);
  }

  _renderTrail(motion, trail, frame) {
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

    const anchor = trail.anchor || "weapon";
    const isLimbAnchor = anchor === "weapon" || anchor === "leftArm";
    const useLeftArm = anchor === "leftArm";
    const sampleStart = Math.max(Number(trail.startFrame), frame - 8);
    const sampleEnd = frame;
    const points = [];
    const anchorPoints = [];
    const tipDist = 0.10 + 0.78 * radiusScale;
    const tipLocal = useLeftArm
      ? new THREE.Vector3(0, -0.58, 0.08 + 0.74 * radiusScale)
      : new THREE.Vector3(0, 0, tipDist);
    const baseLocal = useLeftArm
      ? new THREE.Vector3(0, -0.58, 0.08)
      : new THREE.Vector3(0, 0, 0.10);
    const ribbonPivot = useLeftArm ? this.heroRig.pivots.leftArm : this.heroRig.pivots.weapon;

    if ((style === "crescent" || style === "ribbon") && sampleEnd >= sampleStart) {
      const step = 0.25;
      const sampleAt = (f) => {
        applyPoseToRig(this.heroRig, evaluatePose(motion, f));
        if (isLimbAnchor) {
          points.push({
            tip: tipLocal.clone().applyMatrix4(ribbonPivot.matrixWorld),
            base: baseLocal.clone().applyMatrix4(ribbonPivot.matrixWorld),
          });
        } else if (style === "ribbon") {
          const p = this._getAnchorWorldPos(anchor);
          anchorPoints.push(new THREE.Vector3(p[0], p[1], p[2]));
        }
      };
      for (let f = sampleStart; f < sampleEnd - 1e-4; f += step) {
        sampleAt(f);
      }
      sampleAt(sampleEnd);
    }

    const density = Math.max(6, Math.min(28, Number(trail.pixelDensity) || 8));
    const width = Math.max(0.12, Number(trail.width) || 0.35);
    const color = new THREE.Color(trail.color || "#38BDF8");
    const glow = new THREE.Color(trail.glow || "#E0F7FF");
    const coreWhite = glow.clone().lerp(new THREE.Color("#FFFFFF"), 0.45);

    // Dual-layer additive pixel-art swept ribbon (for crescent & ribbon styles with weapon/leftArm anchor)
    if ((style === "crescent" || style === "ribbon") && isLimbAnchor && points.length >= 2) {
      const buildRibbon = (innerRatio, tint, opacity) => {
        const positions = [];
        const uvs = [];
        const denom = Math.max(1, points.length - 1);
        for (let i = 0; i < points.length - 1; i += 1) {
          const a = points[i];
          const b = points[i + 1];
          const u0 = i / denom;
          const u1 = (i + 1) / denom;
          const r0 = innerRatio * (0.25 + 0.75 * u0);
          const r1 = innerRatio * (0.25 + 0.75 * u1);
          const aInner = a.tip.clone().lerp(a.base, r0);
          const bInner = b.tip.clone().lerp(b.base, r1);
          positions.push(
            a.tip.x, a.tip.y, a.tip.z,
            b.tip.x, b.tip.y, b.tip.z,
            aInner.x, aInner.y, aInner.z,
            b.tip.x, b.tip.y, b.tip.z,
            bInner.x, bInner.y, bInner.z,
            aInner.x, aInner.y, aInner.z
          );
          uvs.push(
            u0, 1, u1, 1, u0, 0,
            u1, 1, u1, 0, u0, 0
          );
        }
        const geom = new THREE.BufferGeometry();
        geom.setAttribute("position", new THREE.Float32BufferAttribute(positions, 3));
        geom.setAttribute("uv", new THREE.Float32BufferAttribute(uvs, 2));
        const mat = new THREE.MeshBasicMaterial({
          color: tint,
          map: this.trailTexture,
          side: THREE.DoubleSide,
          transparent: true,
          opacity,
          blending: THREE.AdditiveBlending,
          depthWrite: false,
        });
        this.trailGroup.add(new THREE.Mesh(geom, mat));
      };

      const bodyRatio = Math.min(0.95, Math.max(0.42, width * 1.55));
      const edgeRatio = Math.min(0.45, Math.max(0.18, width * 0.55));
      buildRibbon(bodyRatio, color, 0.92);
      buildRibbon(edgeRatio, glow, 0.98);
    }

    if (style === "ribbon" && !isLimbAnchor && anchorPoints.length >= 2) {
      const halfH = Math.max(0.18, width * 0.55) * radiusScale;
      const buildAnchorBand = (layerHalfH, tint, opacity) => {
        const positions = [];
        const uvs = [];
        const denom = Math.max(1, anchorPoints.length - 1);
        for (let i = 0; i < anchorPoints.length - 1; i += 1) {
          const p0 = anchorPoints[i];
          const p1 = anchorPoints[i + 1];
          const u0 = i / denom;
          const u1 = (i + 1) / denom;
          const hh0 = layerHalfH * (0.25 + 0.75 * u0);
          const hh1 = layerHalfH * (0.25 + 0.75 * u1);
          positions.push(
            p0.x, p0.y + hh0, p0.z,
            p1.x, p1.y + hh1, p1.z,
            p0.x, p0.y - hh0, p0.z,
            p1.x, p1.y + hh1, p1.z,
            p1.x, p1.y - hh1, p1.z,
            p0.x, p0.y - hh0, p0.z
          );
          uvs.push(u0, 1, u1, 1, u0, 0, u1, 1, u1, 0, u0, 0);
        }
        const geom = new THREE.BufferGeometry();
        geom.setAttribute("position", new THREE.Float32BufferAttribute(positions, 3));
        geom.setAttribute("uv", new THREE.Float32BufferAttribute(uvs, 2));
        const mat = new THREE.MeshBasicMaterial({
          color: tint,
          map: this.trailTexture,
          side: THREE.DoubleSide,
          transparent: true,
          opacity,
          blending: THREE.AdditiveBlending,
          depthWrite: false,
        });
        this.trailGroup.add(new THREE.Mesh(geom, mat));
      };
      buildAnchorBand(halfH, color, 0.92);
      buildAnchorBand(halfH * 0.42, glow, 0.98);
    }

    if (style === "ribbon") {
      return;
    }

    const span = Math.max(1, Number(trail.endFrame) - Number(trail.startFrame));
    const prog = Math.min(1, Math.max(0, (frame - Number(trail.startFrame)) / span));
    const bodyWorld = new THREE.Vector3();
    this.heroRig.pivots.body.getWorldPosition(bodyWorld);
    const centerY = Math.max(1.12, Math.min(1.44, bodyWorld.y + 0.50));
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
    const addRibbonStrip = (posPts, negPts, tint, opacity, useTexture = true) => {
      const segs = Math.min(posPts.length, negPts.length) - 1;
      if (segs <= 0) return;
      const positions = [];
      const uvs = [];
      for (let i = 0; i < segs; i += 1) {
        const p0 = posPts[i];
        const p1 = posPts[i + 1];
        const n0 = negPts[i];
        const n1 = negPts[i + 1];
        if (!p0 || !p1 || !n0 || !n1) continue;
        const u0 = i / segs;
        const u1 = (i + 1) / segs;
        positions.push(
          p0.x, p0.y, p0.z,
          p1.x, p1.y, p1.z,
          n0.x, n0.y, n0.z,
          p1.x, p1.y, p1.z,
          n1.x, n1.y, n1.z,
          n0.x, n0.y, n0.z
        );
        uvs.push(u0, 1, u1, 1, u0, 0, u1, 1, u1, 0, u0, 0);
      }
      if (positions.length === 0) return;
      const geom = new THREE.BufferGeometry();
      geom.setAttribute("position", new THREE.Float32BufferAttribute(positions, 3));
      geom.setAttribute("uv", new THREE.Float32BufferAttribute(uvs, 2));
      const mat = new THREE.MeshBasicMaterial({
        color: tint,
        map: useTexture ? this.trailTexture : null,
        side: THREE.DoubleSide,
        transparent: true,
        opacity,
        blending: THREE.AdditiveBlending,
        depthWrite: false,
      });
      this.trailGroup.add(new THREE.Mesh(geom, mat));
    };

    const rawArc = (trail.arcDeg === undefined || trail.arcDeg === null || trail.arcDeg === "" || !Number.isFinite(Number(trail.arcDeg)))
      ? 90
      : Number(trail.arcDeg);
    const commonSweepFrac = Math.min(1, 0.45 + prog * 0.95);

    if (style === "thrust") {
      if (rawArc >= 180) {
        const segs = 14;
        const boltLen = 2.55 * radiusScale * Math.min(1.0, 0.55 + prog * 0.65);
        const halfW = Math.max(0.045, width * 0.16) * radiusScale;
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
              const env = Math.sin(u * Math.PI);
              const kinkX = (i === 0 || i === segs)
                ? 0.0
                : ((i % 2 === 0 ? 1.0 : -1.0) * (0.28 + 0.12 * Math.sin(i * 2.3 + prog * 14.0)) * env);
              const kinkY = (i === 0 || i === segs)
                ? 0.0
                : ((i % 3 === 0 ? 1.0 : -0.65) * 0.18 * env);
              posPts.push(toWorldWithRot(kinkX + dx, kinkY + dy, z, tiltRad, rollRad, baseYaw));
              negPts.push(toWorldWithRot(kinkX - dx, kinkY - dy, z, tiltRad, rollRad, baseYaw));
            }
            addRibbonStrip(posPts, negPts, isCore ? glow : color, isCore ? 0.98 : 0.92, false);
          }
        }
        return;
      }
      const sweepFrac = Math.min(1, 0.35 + prog * 0.85);
      const thrustLen = 2.35 * radiusScale * sweepFrac;
      const baseHalfW = Math.max(0.20, width * 0.60) * radiusScale;
      const segs = 12;
      const buildLance = (verticalPlane, wScale, tint, opacity, useTexture) => {
        const positions = [];
        const uvs = [];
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
        for (let i = 0; i < segs; i += 1) {
          const u0 = i / segs;
          const u1 = (i + 1) / segs;
          const l0 = leftPts[i];
          const l1 = leftPts[i + 1];
          const r0 = rightPts[i];
          const r1 = rightPts[i + 1];
          positions.push(
            l0.x, l0.y, l0.z,
            l1.x, l1.y, l1.z,
            r0.x, r0.y, r0.z,
            l1.x, l1.y, l1.z,
            r1.x, r1.y, r1.z,
            r0.x, r0.y, r0.z
          );
          uvs.push(u0, 1, u1, 1, u0, 0, u1, 1, u1, 0, u0, 0);
        }
        const geom = new THREE.BufferGeometry();
        geom.setAttribute("position", new THREE.Float32BufferAttribute(positions, 3));
        geom.setAttribute("uv", new THREE.Float32BufferAttribute(uvs, 2));
        const mat = new THREE.MeshBasicMaterial({
          color: tint,
          map: useTexture ? this.trailTexture : null,
          side: THREE.DoubleSide,
          transparent: true,
          opacity,
          blending: THREE.AdditiveBlending,
          depthWrite: false,
        });
        this.trailGroup.add(new THREE.Mesh(geom, mat));
      };
      buildLance(false, 1.0, color, 0.92, true);
      buildLance(true, 1.0, color, 0.85, true);
      buildLance(false, 0.42, glow, 0.98, true);
      buildLance(true, 0.42, coreWhite, 0.9, false);
      for (let i = 0; i < density; i += 1) {
        const u = (i + 0.5) / density;
        const z = 0.25 + u * thrustLen;
        const spread = (i % 2 === 0 ? 1 : -1) * baseHalfW * 0.45 * (1 - u * 0.5);
        const sz = 0.065 + (1 - u) * 0.04;
        const vox = new THREE.Mesh(
          new THREE.BoxGeometry(sz, sz, sz),
          new THREE.MeshBasicMaterial({
            color: i % 2 === 0 ? coreWhite : glow,
            transparent: true,
            opacity: Math.max(0.55, 0.96 - Math.abs(u - prog) * 0.4),
            blending: THREE.AdditiveBlending,
            depthWrite: false,
          })
        );
        vox.position.copy(toWorldSlash(spread, ((i % 3) - 1) * 0.08, z));
        this.trailGroup.add(vox);
      }
      return;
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
          addRibbonStrip(posPts, negPts, isCore ? glow : color, isCore ? 0.98 : 0.92, true);
        }
      }
      return;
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
          addRibbonStrip(posPts, negPts, isCore ? glow : color, isCore ? 0.98 : 0.90, true);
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
            addRibbonStrip(posPts, negPts, isCore ? glow : color, isCore ? 0.98 : 0.90, true);
          }
        }
      }
      return;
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
              addRibbonStrip(posPts, negPts, isCore ? glow : color, isCore ? 0.98 : 0.90, true);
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
            addRibbonStrip(posPts, negPts, isCore ? glow : color, isCore ? 0.98 : 0.90, true);
          }
        }
        return;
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
            addRibbonStrip(posPts, negPts, isCore ? glow : color, isCore ? 0.98 : 0.90, true);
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
            addRibbonStrip(posPts, negPts, isCore ? glow : color, isCore ? 0.98 : 0.90, true);
          }
        }
      }
      return;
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
            addRibbonStrip(posPts, negPts, isCore ? glow : color, isCore ? 0.98 : 0.92, true);
          }
        }
      }
      return;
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
      const buildCrescentRibbon = (offsetFromOuter, radialThick, bankScale, tint, opacity, useTexture) => {
        const positions = [];
        const uvs = [];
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
        for (let i = 0; i < segs; i += 1) {
          const u0 = i / segs;
          const u1 = (i + 1) / segs;
          const o0 = outerPts[i];
          const o1 = outerPts[i + 1];
          const i0 = innerPts[i];
          const i1 = innerPts[i + 1];
          positions.push(
            o0.x, o0.y, o0.z,
            o1.x, o1.y, o1.z,
            i0.x, i0.y, i0.z,
            o1.x, o1.y, o1.z,
            i1.x, i1.y, i1.z,
            i0.x, i0.y, i0.z
          );
          uvs.push(
            u0, 1, u1, 1, u0, 0,
            u1, 1, u1, 0, u0, 0
          );
        }
        const geom = new THREE.BufferGeometry();
        geom.setAttribute("position", new THREE.Float32BufferAttribute(positions, 3));
        geom.setAttribute("uv", new THREE.Float32BufferAttribute(uvs, 2));
        const mat = new THREE.MeshBasicMaterial({
          color: tint,
          map: useTexture ? this.trailTexture : null,
          side: THREE.DoubleSide,
          transparent: true,
          opacity,
          blending: THREE.AdditiveBlending,
          depthWrite: false,
        });
        this.trailGroup.add(new THREE.Mesh(geom, mat));
      };

      buildCrescentRibbon(0.0, arcWidth, 1.0, color, 0.95, true);
      buildCrescentRibbon(0.03, arcWidth * 0.44, 0.55, glow, 1.0, true);
      buildCrescentRibbon(0.02, arcWidth * 0.16, 0.25, coreWhite, 0.88, false);

      const stepCount = density;
      for (let i = 0; i < stepCount; i += 1) {
        const u = (i + 0.5) / stepCount;
        const ang = (-0.5 + u) * activeArc;
        const taper = crescentTaper(u);
        const r = outerRadius + (i % 2 === 0 ? 0.04 : -0.06);
        const yMid = (u - 0.5) * tiltSpan;
        const sz = (0.075 + taper * 0.055) * (i % 2 === 0 ? 1.05 : 0.85);
        const vox = new THREE.Mesh(
          new THREE.BoxGeometry(sz, sz, sz),
          new THREE.MeshBasicMaterial({
            color: i % 2 === 0 ? coreWhite : glow,
            transparent: true,
            opacity: Math.max(0.65, 0.98 - Math.abs(u - prog) * 0.35),
            blending: THREE.AdditiveBlending,
            depthWrite: false,
          })
        );
        vox.position.copy(toWorldSlash(
          Math.sin(ang) * r,
          yMid + bankY * (0.4 + 0.4 * taper),
          Math.cos(ang) * r
        ));
        this.trailGroup.add(vox);
      }
    }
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
    if (this.preset === "free") {
      this.controls.update();
      return;
    }
    // Re-apply base preset before adding delta FX so scrubbing is 100% deterministic
    const prevPreset = this.preset;
    this.applyPreset(prevPreset);

    if (!this.applyCameraFx) return;

    if (activeCutin && activeCutin.cameraMode === "hero_closeup") {
      this.camera.position.set(-2.25, 1.55, 3.55);
      this.controls.target.set(0.0, 1.28, 0.10);
      this.camera.fov = 50;
    }

    if (cameraTrackEnabled) {
      const fx = evaluateCameraFx(motion, frame);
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
    }

    this.camera.updateProjectionMatrix();
    this.controls.update();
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
