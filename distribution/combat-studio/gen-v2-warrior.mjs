import {
  buildMotionFromKeyframes,
  loadV1Baseline,
  upgradeCamera,
  upgradeCutins,
  upgradeHitboxes,
  writeAndSyncClips,
} from "./v2-motion-lib.mjs";

const R = (pos, rot = [0, 0, 0], scale) => (scale ? { pos, rot, scale } : { pos, rot });
const W = (rot, scale, pos = [0, 0, 0]) => (scale ? { pos, rot, scale } : { pos, rot });
const SH = (pos, rot, scale = [1.18, 1.22, 1.18]) => ({ pos, rot, scale });

function overhaul(id, { poses, hitstop, cameraPatch, cutinMode }) {
  const base = loadV1Baseline(id);
  return buildMotionFromKeyframes({
    id: base.id,
    name: base.name,
    job: base.job,
    weapon: base.weapon,
    totalFrames: base.totalFrames,
    poses,
    trails: base.trails,
    particles: base.particles,
    hitboxes: hitstop !== undefined ? upgradeHitboxes(base.hitboxes, hitstop) : base.hitboxes,
    camera: cameraPatch !== undefined ? upgradeCamera(base.camera, cameraPatch) : base.camera,
    cutin: cutinMode !== undefined ? upgradeCutins(base.cutin, cutinMode) : base.cutin,
    sounds: base.sounds,
  });
}

// 1. warrior_basic_1 — Heavy overhead-to-diagonal Monster Hunter cleave (30F, 16 KF)
function buildBasic1() {
  return overhaul("warrior_basic_1", {
    hitstop: 4,
    cameraPatch: { rollDelta: -7, fovDelta: -6, shake: 0.15, ease: "snapOut" },
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [4, -6, 0], body: [6, -12, 0], rightArm: [-20, -14, 16], rightForearm: [-28, 0, 0], leftArm: [-24, 16, -14], leftForearm: [-34, 0, 0], rightLeg: [8, -6, 4], rightShin: [18, 0, 0], leftLeg: [-8, 6, -4], leftShin: [16, 0, 0], weapon: W([14, 0, 6]) },
      { f: 2, ease: "easeInBack", root: R([0.03, -0.07, -0.08], [0, -6, -2], [1.04, 0.95, 1.04]), head: [8, -14, -4], body: [12, -26, -6], rightArm: [-52, -28, 28], rightForearm: [-52, -8, 0], leftArm: [-54, -22, 10], leftForearm: [-58, 10, 0], rightLeg: [18, -10, 6], rightShin: [34, 0, 0], leftLeg: [-18, 10, -6], leftShin: [30, 0, 0], weapon: W([22, -8, 18]) },
      { f: 4, ease: "easeInQuart", root: R([0.05, -0.12, -0.16], [2, -12, -4], [1.07, 0.91, 1.07]), head: [10, -22, -6], body: [16, -44, -10], rightArm: [-106, -38, 34], rightForearm: [-68, -12, 4], leftArm: [-92, -46, 22], leftForearm: [-74, 14, -4], rightLeg: [26, -16, 8], rightShin: [48, 0, 0], leftLeg: [-24, 16, -8], leftShin: [42, 0, 0], weapon: W([30, -14, 28]) },
      { f: 6, ease: "easeInBack", root: R([0.07, -0.16, -0.22], [4, -16, -5], [1.10, 0.88, 1.10]), head: [12, -28, -8], body: [18, -56, -12], rightArm: [-138, -42, 36], rightForearm: [-76, -14, 6], leftArm: [-116, -54, 26], leftForearm: [-82, 16, -6], rightLeg: [32, -20, 10], rightShin: [56, 0, 0], leftLeg: [-28, 20, -10], leftShin: [48, 0, 0], weapon: W([-26, -16, 36]) },
      { f: 8, ease: "easeInExpo", root: R([0.08, -0.18, -0.24], [5, -18, -6], [1.12, 0.86, 1.12]), head: [14, -32, -9], body: [20, -62, -14], rightArm: [-152, -44, 38], rightForearm: [-82, -14, 6], leftArm: [-126, -58, 28], leftForearm: [-86, 16, -6], rightLeg: [34, -22, 10], rightShin: [60, 0, 0], leftLeg: [-30, 22, -10], leftShin: [52, 0, 0], weapon: W([-38, -18, 42]) },
      { f: 9, ease: "snapOut", root: R([0.04, -0.08, -0.06], [4, -8, -4], [1.02, 0.98, 1.02]), head: [6, -16, -4], body: [12, -28, -6], rightArm: [-134, -18, 22], rightForearm: [-62, -8, 0], leftArm: [-108, -32, 14], leftForearm: [-68, 10, 0], rightLeg: [16, -12, 6], rightShin: [44, 0, 0], leftLeg: [-14, 12, -6], leftShin: [38, 0, 0], weapon: W([-18, -10, 24], [1.12, 1.32, 1.12]) },
      { f: 11, ease: "easeOutExpo", root: R([-0.02, 0.04, 0.24], [6, 8, 2], [0.95, 1.07, 0.95]), head: [-6, 14, 4], body: [10, 26, 8], rightArm: [-92, 34, -28], rightForearm: [-36, 6, -4], leftArm: [-42, 18, -10], leftForearm: [-48, -6, 4], rightLeg: [-24, 10, -6], rightShin: [42, 0, 0], leftLeg: [24, -10, 6], leftShin: [36, 0, 0], weapon: W([48, -22, -24], [1.22, 1.56, 1.22]) },
      { f: 12, ease: "snapOut", root: R([-0.04, 0.02, 0.38], [8, 14, 4], [0.96, 1.06, 0.96]), head: [-8, 24, 7], body: [16, 48, 12], rightArm: [-62, 58, -48], rightForearm: [-24, 10, -6], leftArm: [24, -16, 26], leftForearm: [-42, -10, 6], rightLeg: [-36, 16, -8], rightShin: [56, 0, 0], leftLeg: [36, -16, 8], leftShin: [44, 0, 0], weapon: W([72, -30, -44], [1.25, 1.62, 1.25]) },
      { f: 14, ease: "easeOutBack", root: R([-0.05, -0.10, 0.46], [8, 18, 5], [1.08, 0.90, 1.08]), head: [-10, 30, 9], body: [22, 62, 14], rightArm: [-48, 70, -58], rightForearm: [-26, 12, -8], leftArm: [46, -30, 42], leftForearm: [-52, -12, 8], rightLeg: [-42, 18, -8], rightShin: [66, 0, 0], leftLeg: [42, -18, 8], leftShin: [52, 0, 0], weapon: W([82, -34, -52], [1.22, 1.54, 1.22]) },
      { f: 16, ease: "easeOutQuad", root: R([-0.06, -0.12, 0.48], [8, 20, 6], [1.10, 0.89, 1.10]), head: [-10, 32, 9], body: [24, 66, 15], rightArm: [-44, 74, -62], rightForearm: [-30, 12, -8], leftArm: [50, -34, 46], leftForearm: [-56, -12, 8], rightLeg: [-44, 18, -8], rightShin: [68, 0, 0], leftLeg: [44, -18, 8], leftShin: [54, 0, 0], weapon: W([86, -36, -54], [1.12, 1.30, 1.12]) },
      { f: 18, ease: "easeOutQuad", root: R([-0.05, -0.11, 0.46], [7, 18, 5], [1.07, 0.92, 1.07]), head: [-9, 30, 8], body: [22, 62, 14], rightArm: [-48, 70, -58], rightForearm: [-34, 10, -6], leftArm: [46, -30, 42], leftForearm: [-54, -10, 6], rightLeg: [-42, 16, -8], rightShin: [64, 0, 0], leftLeg: [42, -16, 8], leftShin: [50, 0, 0], weapon: W([80, -32, -48]) },
      { f: 20, ease: "easeOutCubic", root: R([-0.04, -0.09, 0.38], [6, 14, 4], [1.04, 0.95, 1.04]), head: [-6, 24, 6], body: [18, 48, 10], rightArm: [-52, 54, -44], rightForearm: [-42, 8, -4], leftArm: [32, -22, 30], leftForearm: [-48, -8, 4], rightLeg: [-34, 12, -6], rightShin: [54, 0, 0], leftLeg: [34, -12, 6], leftShin: [44, 0, 0], weapon: W([64, -24, -34]) },
      { f: 22, ease: "easeInOutCubic", root: R([-0.02, -0.06, 0.24], [4, 8, 2]), head: [-2, 14, 3], body: [12, 28, 6], rightArm: [-42, 32, -24], rightForearm: [-46, 4, 0], leftArm: [12, -10, 14], leftForearm: [-42, -4, 0], rightLeg: [-22, 8, -4], rightShin: [40, 0, 0], leftLeg: [22, -8, 4], leftShin: [34, 0, 0], weapon: W([42, -14, -18]) },
      { f: 25, ease: "easeOutCubic", root: R([0, -0.03, 0.10], [2, 3, 0]), head: [2, 6, 0], body: [6, 10, 2], rightArm: [-24, 12, -8], rightForearm: [-34, 0, 0], leftArm: [-10, -4, 4], leftForearm: [-28, 0, 0], rightLeg: [-10, 4, -2], rightShin: [22, 0, 0], leftLeg: [10, -4, 2], leftShin: [18, 0, 0], weapon: W([18, -6, -6]) },
      { f: 28, ease: "easeOutQuad", root: R([0, -0.01, 0.02]), head: [1, 2, 0], body: [2, 3, 0], rightArm: [-8, 4, -2], rightForearm: [-12, 0, 0], leftArm: [-4, 0, 0], leftForearm: [-10, 0, 0], rightLeg: [-3, 1, 0], rightShin: [8, 0, 0], leftLeg: [3, -1, 0], leftShin: [6, 0, 0], weapon: W([6, -2, -2]) },
      { f: 30, ease: "linear", root: R([0, 0, 0]) },
    ],
  });
}

// 2. warrior_basic_2 — Low cross-sweep rising reverse-kesa (32F, 16 KF)
function buildBasic2() {
  return overhaul("warrior_basic_2", {
    hitstop: 5,
    cameraPatch: { rollDelta: 8, fovDelta: -7, shake: 0.17, ease: "snapOut" },
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [4, 8, 0], body: [8, 16, 4], rightArm: [-36, 26, -22], rightForearm: [-38, 0, 0], leftArm: [-22, -12, 16], leftForearm: [-36, 0, 0], rightLeg: [-10, 6, -4], rightShin: [20, 0, 0], leftLeg: [10, -6, 4], leftShin: [18, 0, 0], weapon: W([34, -12, -16]) },
      { f: 2, ease: "easeInBack", root: R([0.06, -0.10, -0.06], [4, 12, 4], [1.06, 0.93, 1.06]), head: [10, 20, 5], body: [16, 36, 8], rightArm: [-28, 44, -36], rightForearm: [-48, 8, 0], leftArm: [-36, -28, 28], leftForearm: [-58, -8, 0], rightLeg: [-22, 12, -6], rightShin: [44, 0, 0], leftLeg: [22, -12, 6], leftShin: [38, 0, 0], weapon: W([52, -18, -28]) },
      { f: 4, ease: "easeInQuart", root: R([0.10, -0.18, -0.12], [8, 18, 8], [1.10, 0.88, 1.10]), head: [14, 30, 8], body: [24, 54, 12], rightArm: [-18, 60, -48], rightForearm: [-58, 12, -4], leftArm: [-48, -42, 36], leftForearm: [-72, -12, 4], rightLeg: [-36, 16, -8], rightShin: [64, 0, 0], leftLeg: [34, -16, 8], leftShin: [56, 0, 0], weapon: W([70, -24, -40]) },
      { f: 6, ease: "easeInBack", root: R([0.12, -0.22, -0.14], [10, 22, 10], [1.13, 0.85, 1.13]), head: [16, 36, 10], body: [28, 64, 14], rightArm: [-14, 68, -54], rightForearm: [-66, 14, -6], leftArm: [-54, -48, 40], leftForearm: [-78, -14, 6], rightLeg: [-44, 18, -10], rightShin: [74, 0, 0], leftLeg: [40, -18, 10], leftShin: [66, 0, 0], weapon: W([82, -28, -48]) },
      { f: 8, ease: "easeInExpo", root: R([0.14, -0.24, -0.16], [12, 24, 11], [1.15, 0.84, 1.15]), head: [18, 38, 10], body: [30, 68, 15], rightArm: [-10, 72, -58], rightForearm: [-70, 14, -6], leftArm: [-58, -52, 42], leftForearm: [-82, -14, 6], rightLeg: [-48, 20, -10], rightShin: [78, 0, 0], leftLeg: [44, -20, 10], leftShin: [70, 0, 0], weapon: W([88, -30, -52]) },
      { f: 10, ease: "snapOut", root: R([0.06, -0.06, 0.14], [4, 8, 4], [1.00, 1.00, 1.00]), head: [4, 12, 4], body: [12, 22, 6], rightArm: [-54, 34, -26], rightForearm: [-48, 6, 0], leftArm: [-44, -18, 18], leftForearm: [-58, -6, 0], rightLeg: [-24, 10, -6], rightShin: [50, 0, 0], leftLeg: [24, -10, 6], leftShin: [44, 0, 0], weapon: W([46, -12, -18], [1.15, 1.38, 1.15]) },
      { f: 12, ease: "easeOutExpo", root: R([-0.04, 0.10, 0.42], [-4, -10, -6], [0.94, 1.09, 0.94]), head: [-10, -16, -6], body: [-10, -28, -8], rightArm: [-112, -24, 18], rightForearm: [-34, -8, 4], leftArm: [-18, 24, -22], leftForearm: [-44, 8, -4], rightLeg: [18, -12, 6], rightShin: [38, 0, 0], leftLeg: [-28, 12, -6], leftShin: [44, 0, 0], weapon: W([-18, 16, 26], [1.26, 1.64, 1.26]) },
      { f: 14, ease: "snapOut", root: R([-0.08, 0.18, 0.56], [-8, -18, -9], [0.92, 1.11, 0.92]), head: [-16, -28, -9], body: [-18, -54, -14], rightArm: [-148, -46, 36], rightForearm: [-32, -12, 6], leftArm: [32, 32, -38], leftForearm: [-48, 10, -6], rightLeg: [30, -16, 8], rightShin: [48, 0, 0], leftLeg: [-40, 16, -8], leftShin: [54, 0, 0], weapon: W([-46, 28, 42], [1.28, 1.68, 1.28]) },
      { f: 16, ease: "easeOutBack", root: R([-0.09, 0.14, 0.62], [-8, -22, -10], [0.95, 1.07, 0.95]), head: [-18, -32, -10], body: [-20, -62, -16], rightArm: [-156, -52, 42], rightForearm: [-38, -12, 6], leftArm: [42, 36, -44], leftForearm: [-54, 12, -8], rightLeg: [34, -18, 8], rightShin: [54, 0, 0], leftLeg: [-44, 18, -8], leftShin: [62, 0, 0], weapon: W([-54, 32, 48], [1.24, 1.56, 1.24]) },
      { f: 18, ease: "easeOutQuad", root: R([-0.08, 0.02, 0.60], [-5, -20, -8], [1.04, 0.96, 1.04]), head: [-14, -30, -8], body: [-16, -58, -14], rightArm: [-150, -50, 40], rightForearm: [-44, -10, 4], leftArm: [38, 34, -40], leftForearm: [-52, 10, -6], rightLeg: [36, -18, 8], rightShin: [60, 0, 0], leftLeg: [-44, 18, -8], leftShin: [64, 0, 0], weapon: W([-48, 28, 44], [1.10, 1.28, 1.10]) },
      { f: 20, ease: "easeOutQuad", root: R([-0.06, -0.06, 0.52], [-2, -16, -6], [1.06, 0.94, 1.06]), head: [-10, -24, -6], body: [-10, -46, -10], rightArm: [-136, -40, 32], rightForearm: [-50, -8, 4], leftArm: [28, 26, -32], leftForearm: [-48, 8, -4], rightLeg: [30, -14, 6], rightShin: [56, 0, 0], leftLeg: [-36, 14, -6], leftShin: [56, 0, 0], weapon: W([-36, 20, 32]) },
      { f: 23, ease: "easeOutCubic", root: R([-0.04, -0.06, 0.36], [0, -10, -4]), head: [-4, -14, -4], body: [-2, -28, -6], rightArm: [-96, -24, 20], rightForearm: [-48, -4, 0], leftArm: [12, 14, -16], leftForearm: [-40, 4, 0], rightLeg: [20, -10, 4], rightShin: [42, 0, 0], leftLeg: [-24, 10, -4], leftShin: [42, 0, 0], weapon: W([-18, 10, 16]) },
      { f: 25, ease: "easeInOutCubic", root: R([-0.02, -0.04, 0.22], [0, -6, -2]), head: [0, -8, -2], body: [2, -14, -2], rightArm: [-62, -12, 10], rightForearm: [-40, 0, 0], leftArm: [-4, 6, -6], leftForearm: [-32, 0, 0], rightLeg: [12, -6, 2], rightShin: [30, 0, 0], leftLeg: [-14, 6, -2], leftShin: [28, 0, 0], weapon: W([-6, 4, 6]) },
      { f: 27, ease: "easeOutCubic", root: R([0, -0.02, 0.10], [0, -2, 0]), head: [1, -4, 0], body: [2, -6, 0], rightArm: [-30, -4, 4], rightForearm: [-24, 0, 0], leftArm: [-8, 2, -2], leftForearm: [-20, 0, 0], rightLeg: [6, -2, 0], rightShin: [16, 0, 0], leftLeg: [-6, 2, 0], leftShin: [14, 0, 0], weapon: W([4, 0, 2]) },
      { f: 30, ease: "easeOutQuad", root: R([0, 0, 0.02]), head: [0, -1, 0], body: [1, -2, 0], rightArm: [-8, 0, 2], rightForearm: [-8, 0, 0], leftArm: [-2, 0, 0], leftForearm: [-6, 0, 0], rightLeg: [2, 0, 0], rightShin: [6, 0, 0], leftLeg: [-2, 0, 0], leftShin: [5, 0, 0], weapon: W([2, 0, 0]) },
      { f: 32, ease: "linear", root: R([0, 0, 0]) },
    ],
  });
}

// 3. warrior_basic_3 — Earth-splitting 3rd finisher (40F, 18 KF)
function buildBasic3() {
  return overhaul("warrior_basic_3", {
    hitstop: 6,
    cameraPatch: { rollDelta: 10, fovDelta: -10, shake: 0.34, ease: "snapOut" },
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [4, -4, 0], body: [8, -8, 0], rightArm: [-24, -10, 12], rightForearm: [-34, 0, 0], leftArm: [-22, 12, -12], leftForearm: [-36, 0, 0], rightLeg: [6, -4, 4], rightShin: [18, 0, 0], leftLeg: [-6, 4, -4], leftShin: [18, 0, 0], weapon: W([12, 0, 4]) },
      { f: 2, ease: "easeInBack", root: R([0, -0.12, -0.10], [6, -6, 0], [1.08, 0.90, 1.08]), head: [10, -8, -3], body: [18, -14, -4], rightArm: [-68, -16, 18], rightForearm: [-58, -8, 0], leftArm: [-64, 16, -18], leftForearm: [-60, 8, 0], rightLeg: [-24, -6, 6], rightShin: [52, 0, 0], leftLeg: [-22, 6, -6], leftShin: [48, 0, 0], weapon: W([-10, 0, 10]) },
      { f: 5, ease: "easeInQuart", root: R([0, -0.22, -0.18], [10, -10, -2], [1.14, 0.84, 1.14]), head: [16, -10, -4], body: [28, -18, -6], rightArm: [-108, -18, 20], rightForearm: [-76, -10, 4], leftArm: [-102, 18, -20], leftForearm: [-78, 10, -4], rightLeg: [-40, -8, 6], rightShin: [78, 0, 0], leftLeg: [-36, 8, -6], leftShin: [74, 0, 0], weapon: W([-26, 0, 14]) },
      { f: 8, ease: "easeInBack", root: R([0, -0.26, -0.22], [12, -10, -2], [1.16, 0.82, 1.16]), head: [18, -10, -4], body: [32, -20, -6], rightArm: [-126, -18, 20], rightForearm: [-84, -10, 4], leftArm: [-120, 18, -20], leftForearm: [-86, 10, -4], rightLeg: [-44, -8, 6], rightShin: [84, 0, 0], leftLeg: [-40, 8, -6], leftShin: [78, 0, 0], weapon: W([-34, 0, 14]) },
      { f: 11, ease: "easeOutExpo", root: R([0, 0.42, 0.14], [-8, 0, 0], [0.92, 1.13, 0.92]), head: [-18, 0, 0], body: [-18, -6, 0], rightArm: [-168, -14, 16], rightForearm: [-68, -8, 0], leftArm: [-162, 16, -18], leftForearm: [-70, 8, 0], rightLeg: [20, -6, 6], rightShin: [64, 0, 0], leftLeg: [10, 6, -6], leftShin: [54, 0, 0], weapon: W([-46, 0, 6], [1.14, 1.32, 1.14]) },
      { f: 13, ease: "easeOutCubic", root: R([0, 0.72, 0.34], [-14, 0, 0], [0.90, 1.15, 0.90]), head: [-24, 0, 0], body: [-24, -4, 0], rightArm: [-176, -12, 16], rightForearm: [-62, -6, 0], leftArm: [-170, 14, -18], leftForearm: [-66, 6, 0], rightLeg: [28, -6, 6], rightShin: [70, 0, 0], leftLeg: [16, 6, -6], leftShin: [58, 0, 0], weapon: W([-52, 0, 0], [1.22, 1.50, 1.22]) },
      { f: 15, ease: "easeInExpo", root: R([0, 0.66, 0.48], [-10, 0, 0], [0.92, 1.12, 0.92]), head: [-20, 0, 0], body: [-20, 0, 0], rightArm: [-178, -10, 14], rightForearm: [-58, -4, 0], leftArm: [-172, 12, -16], leftForearm: [-62, 4, 0], rightLeg: [22, -6, 6], rightShin: [66, 0, 0], leftLeg: [12, 6, -6], leftShin: [54, 0, 0], weapon: W([-48, 0, 0], [1.28, 1.66, 1.28]) },
      { f: 17, ease: "snapOut", root: R([0, 0.22, 0.72], [8, 4, 2], [0.95, 1.08, 0.95]), head: [8, 4, 0], body: [18, 6, 2], rightArm: [-102, 4, -4], rightForearm: [-30, 0, 0], leftArm: [-96, -4, 4], leftForearm: [-34, 0, 0], rightLeg: [-32, 6, -4], rightShin: [56, 0, 0], leftLeg: [24, -6, 4], leftShin: [48, 0, 0], weapon: W([44, 0, 0], [1.35, 1.85, 1.35]) },
      { f: 19, ease: "snapOut", root: R([0, -0.26, 0.88], [14, 6, 4], [1.16, 0.82, 1.16]), head: [26, 8, 3], body: [48, 10, 4], rightArm: [-24, 10, -10], rightForearm: [-28, 4, -4], leftArm: [-22, -10, 10], leftForearm: [-32, -4, 4], rightLeg: [-50, 8, -4], rightShin: [88, 0, 0], leftLeg: [44, -8, 4], leftShin: [78, 0, 0], weapon: W([94, 0, 0], [1.35, 1.85, 1.35]) },
      { f: 21, ease: "easeOutBack", root: R([0, -0.30, 0.92], [16, 8, 4], [1.20, 0.79, 1.20]), head: [30, 10, 4], body: [52, 12, 4], rightArm: [-18, 12, -12], rightForearm: [-32, 4, -4], leftArm: [-16, -12, 12], leftForearm: [-36, -4, 4], rightLeg: [-54, 8, -4], rightShin: [92, 0, 0], leftLeg: [46, -8, 4], leftShin: [82, 0, 0], weapon: W([100, 0, 0], [1.35, 1.85, 1.35]) },
      { f: 23, ease: "easeOutQuad", root: R([0, -0.26, 0.90], [14, 8, 3], [1.14, 0.85, 1.14]), head: [28, 8, 3], body: [48, 10, 4], rightArm: [-22, 10, -10], rightForearm: [-34, 4, -4], leftArm: [-20, -10, 10], leftForearm: [-38, -4, 4], rightLeg: [-50, 8, -4], rightShin: [86, 0, 0], leftLeg: [44, -8, 4], leftShin: [76, 0, 0], weapon: W([94, 0, 0], [1.22, 1.52, 1.22]) },
      { f: 25, ease: "easeOutQuad", root: R([0, -0.24, 0.86], [12, 6, 2], [1.10, 0.89, 1.10]), head: [24, 6, 2], body: [44, 8, 3], rightArm: [-26, 8, -8], rightForearm: [-38, 4, 0], leftArm: [-24, -8, 8], leftForearm: [-40, -4, 0], rightLeg: [-46, 6, -4], rightShin: [80, 0, 0], leftLeg: [40, -6, 4], leftShin: [70, 0, 0], weapon: W([88, 0, 0], [1.08, 1.20, 1.08]) },
      { f: 28, ease: "easeOutCubic", root: R([0, -0.16, 0.66], [8, 4, 2], [1.05, 0.95, 1.05]), head: [14, 6, 2], body: [28, 10, 2], rightArm: [-36, 12, -10], rightForearm: [-48, 4, 0], leftArm: [-18, -6, 8], leftForearm: [-44, -4, 0], rightLeg: [-32, 6, -2], rightShin: [60, 0, 0], leftLeg: [28, -6, 2], leftShin: [52, 0, 0], weapon: W([62, -6, -6]) },
      { f: 31, ease: "easeInOutCubic", root: R([0, -0.08, 0.42], [4, 2, 0]), head: [8, 6, 0], body: [16, 10, 2], rightArm: [-34, 12, -8], rightForearm: [-44, 0, 0], leftArm: [-14, -6, 6], leftForearm: [-38, 0, 0], rightLeg: [-20, 4, -2], rightShin: [42, 0, 0], leftLeg: [18, -4, 2], leftShin: [36, 0, 0], weapon: W([36, -6, -6]) },
      { f: 34, ease: "easeOutCubic", root: R([0, -0.04, 0.20], [2, 0, 0]), head: [4, 4, 0], body: [8, 6, 0], rightArm: [-24, 8, -4], rightForearm: [-32, 0, 0], leftArm: [-10, -4, 4], leftForearm: [-26, 0, 0], rightLeg: [-10, 2, 0], rightShin: [24, 0, 0], leftLeg: [10, -2, 0], leftShin: [20, 0, 0], weapon: W([18, -4, -4]) },
      { f: 36, ease: "easeOutQuad", root: R([0, -0.02, 0.08]), head: [2, 2, 0], body: [4, 2, 0], rightArm: [-12, 4, -2], rightForearm: [-18, 0, 0], leftArm: [-6, -2, 2], leftForearm: [-14, 0, 0], rightLeg: [-5, 1, 0], rightShin: [12, 0, 0], leftLeg: [5, -1, 0], leftShin: [10, 0, 0], weapon: W([8, -2, -2]) },
      { f: 38, ease: "easeOutQuad", root: R([0, 0, 0.02]), head: [1, 0, 0], body: [1, 0, 0], rightArm: [-4, 0, 0], rightForearm: [-6, 0, 0], leftArm: [-2, 0, 0], leftForearm: [-4, 0, 0], rightLeg: [-2, 0, 0], rightShin: [4, 0, 0], leftLeg: [2, 0, 0], leftShin: [4, 0, 0], weapon: W([2, 0, 0]) },
      { f: 40, ease: "linear", root: R([0, 0, 0]) },
    ],
  });
}

// 4. warrior_heavy — True Charged Slash (真・溜め斬り): double coil + 360° somersault (38F, 20 KF)
function buildHeavy() {
  return overhaul("warrior_heavy", {
    hitstop: 9,
    cameraPatch: [
      { rollDelta: -6, fovDelta: -6, ease: "easeInOutCubic" },
      { rollDelta: 14, fovDelta: -12, shake: 0.38, ease: "snapOut" },
    ],
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [4, -4, 0], body: [6, -10, 0], rightArm: [-16, -8, 10], rightForearm: [-30, 0, 0], leftArm: [-14, 8, -10], leftForearm: [-32, 0, 0], rightLeg: [6, -4, 4], rightShin: [18, 0, 0], leftLeg: [-6, 4, -4], leftShin: [16, 0, 0], weapon: W([10, 0, 4]) },
      { f: 2, ease: "easeInBack", root: R([0.04, -0.14, -0.14], [6, -10, -4], [1.08, 0.90, 1.08]), head: [10, -16, -4], body: [18, -28, -6], rightArm: [-44, -24, 24], rightForearm: [-64, -10, 0], leftArm: [-48, -20, 16], leftForearm: [-68, 10, 0], rightLeg: [-24, -10, 6], rightShin: [56, 0, 0], leftLeg: [-18, 10, -6], leftShin: [48, 0, 0], weapon: W([22, -10, 22]) },
      { f: 4, ease: "easeInOutBack", root: R([0.06, -0.22, -0.24], [10, -16, -6], [1.13, 0.85, 1.13]), head: [14, -24, -6], body: [24, -42, -10], rightArm: [-78, -32, 30], rightForearm: [-82, -12, 4], leftArm: [-76, -34, 24], leftForearm: [-86, 12, -4], rightLeg: [-36, -14, 8], rightShin: [72, 0, 0], leftLeg: [-28, 14, -8], leftShin: [64, 0, 0], weapon: W([-18, -14, 30], [1.10, 1.24, 1.10]) },
      { f: 6, ease: "easeInBack", root: R([0.04, -0.18, -0.22], [8, -14, -5], [1.10, 0.88, 1.10]), head: [12, -20, -5], body: [20, -36, -8], rightArm: [-92, -28, 28], rightForearm: [-88, -12, 4], leftArm: [-88, -30, 22], leftForearm: [-90, 12, -4], rightLeg: [-32, -12, 8], rightShin: [68, 0, 0], leftLeg: [-26, 12, -8], leftShin: [60, 0, 0], weapon: W([-26, -12, 26], [1.15, 1.35, 1.15]) },
      { f: 8, ease: "easeInQuart", root: R([0.06, -0.28, -0.34], [14, -20, -6], [1.18, 0.80, 1.18]), head: [18, -28, -8], body: [30, -48, -10], rightArm: [-122, -32, 32], rightForearm: [-96, -14, 6], leftArm: [-116, -36, 26], leftForearm: [-98, 14, -6], rightLeg: [-48, -14, 8], rightShin: [88, 0, 0], leftLeg: [-40, 14, -8], leftShin: [82, 0, 0], weapon: W([-38, -14, 28], [1.24, 1.56, 1.24]) },
      { f: 10, ease: "easeInBack", root: R([0.06, -0.32, -0.38], [18, -22, -6], [1.20, 0.78, 1.20]), head: [20, -30, -8], body: [34, -50, -10], rightArm: [-138, -32, 32], rightForearm: [-100, -14, 6], leftArm: [-132, -36, 26], leftForearm: [-102, 14, -6], rightLeg: [-52, -14, 8], rightShin: [94, 0, 0], leftLeg: [-44, 14, -8], leftShin: [88, 0, 0], weapon: W([-46, -14, 26], [1.30, 1.72, 1.30]) },
      { f: 12, ease: "easeOutExpo", root: R([0, 1.12, 0.14], [95, -8, 0], [0.90, 1.16, 0.90]), head: [-20, -6, 0], body: [-20, -12, 0], rightArm: [-174, -14, 16], rightForearm: [-66, -6, 0], leftArm: [-168, 16, -18], leftForearm: [-70, 6, 0], rightLeg: [-46, -6, 6], rightShin: [96, 0, 0], leftLeg: [-38, 6, -6], leftShin: [90, 0, 0], weapon: W([-52, 0, 0], [1.38, 1.92, 1.38]) },
      { f: 14, ease: "linear", root: R([0, 1.70, 0.52], [195, 0, 0], [0.88, 1.18, 0.88]), head: [-24, 0, 0], body: [-24, 0, 0], rightArm: [-178, -10, 14], rightForearm: [-58, -4, 0], leftArm: [-172, 12, -16], leftForearm: [-62, 4, 0], rightLeg: [-52, -6, 6], rightShin: [100, 0, 0], leftLeg: [-44, 6, -6], leftShin: [94, 0, 0], weapon: W([-48, 0, 0], [1.45, 2.08, 1.45]) },
      { f: 15, ease: "easeInExpo", root: R([0, 1.34, 0.88], [278, 4, 2], [0.92, 1.12, 0.92]), head: [-6, 6, 2], body: [8, 10, 4], rightArm: [-136, 8, -8], rightForearm: [-36, 0, 0], leftArm: [-130, -8, 8], leftForearm: [-40, 0, 0], rightLeg: [-36, 4, -4], rightShin: [74, 0, 0], leftLeg: [16, -4, 4], leftShin: [64, 0, 0], weapon: W([22, -6, -8], [1.50, 2.18, 1.50]) },
      { f: 17, ease: "snapOut", root: R([0, -0.28, 1.24], [360, 10, 4], [1.22, 0.76, 1.22]), head: [26, 14, 5], body: [52, 24, 8], rightArm: [-28, 22, -20], rightForearm: [-28, 6, -4], leftArm: [-24, -16, 18], leftForearm: [-34, -6, 4], rightLeg: [-54, 10, -6], rightShin: [96, 0, 0], leftLeg: [46, -10, 6], leftShin: [86, 0, 0], weapon: W([98, -14, -18], [1.55, 2.25, 1.55]) },
      { f: 19, ease: "easeOutBack", root: R([0, -0.32, 1.30], [360, 12, 5], [1.24, 0.74, 1.24]), head: [30, 18, 6], body: [56, 28, 10], rightArm: [-20, 26, -24], rightForearm: [-32, 8, -4], leftArm: [-18, -18, 20], leftForearm: [-38, -8, 4], rightLeg: [-56, 12, -6], rightShin: [98, 0, 0], leftLeg: [48, -12, 6], leftShin: [88, 0, 0], weapon: W([102, -16, -20], [1.55, 2.25, 1.55]) },
      { f: 21, ease: "easeOutQuad", root: R([0, -0.28, 1.28], [360, 12, 4], [1.18, 0.80, 1.18]), head: [28, 16, 5], body: [52, 26, 8], rightArm: [-24, 24, -22], rightForearm: [-34, 6, -4], leftArm: [-22, -16, 18], leftForearm: [-40, -6, 4], rightLeg: [-54, 10, -6], rightShin: [94, 0, 0], leftLeg: [46, -10, 6], leftShin: [84, 0, 0], weapon: W([96, -14, -18], [1.40, 1.92, 1.40]) },
      { f: 23, ease: "easeOutQuad", root: R([0, -0.26, 1.24], [360, 10, 4], [1.14, 0.85, 1.14]), head: [26, 14, 4], body: [48, 22, 8], rightArm: [-28, 20, -18], rightForearm: [-38, 6, -4], leftArm: [-24, -14, 16], leftForearm: [-42, -6, 4], rightLeg: [-50, 10, -4], rightShin: [88, 0, 0], leftLeg: [42, -10, 4], leftShin: [78, 0, 0], weapon: W([90, -12, -16], [1.22, 1.52, 1.22]) },
      { f: 25, ease: "easeOutCubic", root: R([0, -0.22, 1.12], [360, 8, 3], [1.09, 0.90, 1.09]), head: [20, 12, 3], body: [38, 18, 6], rightArm: [-36, 16, -14], rightForearm: [-44, 4, 0], leftArm: [-22, -10, 12], leftForearm: [-44, -4, 0], rightLeg: [-42, 8, -4], rightShin: [76, 0, 0], leftLeg: [36, -8, 4], leftShin: [66, 0, 0], weapon: W([76, -10, -12], [1.08, 1.20, 1.08]) },
      { f: 27, ease: "easeInOutCubic", root: R([0, -0.14, 0.88], [360, 6, 2], [1.04, 0.96, 1.04]), head: [12, 10, 2], body: [24, 16, 4], rightArm: [-42, 14, -10], rightForearm: [-48, 4, 0], leftArm: [-18, -8, 10], leftForearm: [-42, -4, 0], rightLeg: [-30, 6, -2], rightShin: [58, 0, 0], leftLeg: [26, -6, 2], leftShin: [50, 0, 0], weapon: W([52, -8, -8]) },
      { f: 30, ease: "easeOutCubic", root: R([0, -0.08, 0.52], [360, 4, 1]), head: [6, 6, 1], body: [14, 10, 2], rightArm: [-34, 10, -8], rightForearm: [-40, 0, 0], leftArm: [-14, -4, 6], leftForearm: [-34, 0, 0], rightLeg: [-18, 4, -2], rightShin: [38, 0, 0], leftLeg: [16, -4, 2], leftShin: [34, 0, 0], weapon: W([30, -6, -6]) },
      { f: 32, ease: "easeOutQuad", root: R([0, -0.04, 0.28], [360, 2, 0]), head: [4, 4, 0], body: [8, 6, 0], rightArm: [-22, 6, -4], rightForearm: [-28, 0, 0], leftArm: [-10, -2, 4], leftForearm: [-24, 0, 0], rightLeg: [-10, 2, 0], rightShin: [22, 0, 0], leftLeg: [10, -2, 0], leftShin: [18, 0, 0], weapon: W([16, -4, -4]) },
      { f: 34, ease: "easeOutQuad", root: R([0, -0.02, 0.12], [360, 0, 0]), head: [2, 2, 0], body: [4, 2, 0], rightArm: [-12, 2, -2], rightForearm: [-16, 0, 0], leftArm: [-6, 0, 2], leftForearm: [-12, 0, 0], rightLeg: [-5, 0, 0], rightShin: [12, 0, 0], leftLeg: [5, 0, 0], leftShin: [10, 0, 0], weapon: W([8, -2, -2]) },
      { f: 36, ease: "easeOutQuad", root: R([0, 0, 0.03], [360, 0, 0]), head: [1, 0, 0], body: [1, 0, 0], rightArm: [-4, 0, 0], rightForearm: [-6, 0, 0], leftArm: [-2, 0, 0], leftForearm: [-4, 0, 0], rightLeg: [-2, 0, 0], rightShin: [4, 0, 0], leftLeg: [2, 0, 0], leftShin: [4, 0, 0], weapon: W([2, 0, 0]) },
      { f: 38, ease: "linear", root: R([0, 0, 0], [360, 0, 0]) },
    ],
  });
}

// 5. warrior_heavy_combo — Strong Cleave -> 360° Somersault True Charged Finisher (44F, 20 KF)
function buildHeavyCombo() {
  return overhaul("warrior_heavy_combo", {
    hitstop: [6, 9],
    cameraPatch: { rollDelta: 14, fovDelta: -11, shake: 0.36, ease: "snapOut" },
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [4, -6, 0], body: [8, -14, 0], rightArm: [-18, -14, 14], rightForearm: [-32, 0, 0], leftArm: [-18, 14, -14], leftForearm: [-34, 0, 0], rightLeg: [6, -6, 4], rightShin: [18, 0, 0], leftLeg: [-6, 6, -4], leftShin: [16, 0, 0], weapon: W([12, 0, 6]) },
      { f: 3, ease: "easeInBack", root: R([0.08, -0.14, -0.14], [4, -14, -5], [1.08, 0.90, 1.08]), head: [10, -24, -6], body: [18, -42, -10], rightArm: [24, -44, 48], rightForearm: [-64, -12, 4], leftArm: [-46, 32, -26], leftForearm: [-72, 12, -4], rightLeg: [26, -14, 8], rightShin: [54, 0, 0], leftLeg: [-24, 14, -8], leftShin: [48, 0, 0], weapon: W([30, -14, 34]) },
      { f: 6, ease: "easeInQuart", root: R([0.12, -0.22, -0.22], [8, -22, -8], [1.14, 0.84, 1.14]), head: [14, -34, -9], body: [24, -62, -14], rightArm: [48, -58, 66], rightForearm: [-76, -14, 6], leftArm: [-62, 46, -34], leftForearm: [-82, 14, -6], rightLeg: [36, -20, 10], rightShin: [70, 0, 0], leftLeg: [-32, 20, -10], leftShin: [62, 0, 0], weapon: W([42, -20, 48], [1.12, 1.28, 1.12]) },
      { f: 10, ease: "easeInBack", root: R([0.14, -0.24, -0.26], [10, -24, -8], [1.16, 0.83, 1.16]), head: [16, -38, -10], body: [26, -68, -15], rightArm: [54, -62, 70], rightForearm: [-80, -14, 6], leftArm: [-68, 50, -38], leftForearm: [-86, 14, -6], rightLeg: [38, -22, 10], rightShin: [74, 0, 0], leftLeg: [-34, 22, -10], leftShin: [66, 0, 0], weapon: W([46, -22, 52], [1.18, 1.42, 1.18]) },
      { f: 12, ease: "snapOut", root: R([0, -0.06, 0.16], [4, 4, 2], [0.98, 1.04, 0.98]), head: [-4, 10, 4], body: [12, 18, 6], rightArm: [-52, 24, -22], rightForearm: [-36, 6, 0], leftArm: [-12, 8, 6], leftForearm: [-52, -6, 0], rightLeg: [-18, 8, -4], rightShin: [48, 0, 0], leftLeg: [20, -8, 4], leftShin: [42, 0, 0], weapon: W([64, -24, -24], [1.28, 1.68, 1.28]) },
      { f: 15, ease: "easeOutExpo", root: R([-0.08, -0.10, 0.46], [8, 18, 6], [1.08, 0.90, 1.08]), head: [-10, 32, 9], body: [18, 62, 14], rightArm: [-102, 64, -66], rightForearm: [-26, 10, -6], leftArm: [46, -32, 44], leftForearm: [-50, -10, 6], rightLeg: [-40, 18, -8], rightShin: [66, 0, 0], leftLeg: [42, -18, 8], leftShin: [56, 0, 0], weapon: W([84, -34, -50], [1.32, 1.78, 1.32]) },
      { f: 17, ease: "easeInBack", root: R([-0.06, -0.18, 0.52], [12, 12, 4], [1.14, 0.84, 1.14]), head: [8, 14, 4], body: [24, 28, 6], rightArm: [-114, 24, -22], rightForearm: [-72, 4, 0], leftArm: [-68, -14, 14], leftForearm: [-76, -4, 0], rightLeg: [-46, 12, -6], rightShin: [82, 0, 0], leftLeg: [36, -12, 6], leftShin: [74, 0, 0], weapon: W([-18, -12, -14], [1.26, 1.64, 1.26]) },
      { f: 19, ease: "easeInQuart", root: R([0, -0.28, 0.56], [18, 0, 0], [1.20, 0.78, 1.20]), head: [18, 0, 0], body: [34, -8, -4], rightArm: [-144, -18, 22], rightForearm: [-96, -10, 4], leftArm: [-138, 18, -22], leftForearm: [-98, 10, -4], rightLeg: [-52, -8, 6], rightShin: [94, 0, 0], leftLeg: [-42, 8, -6], leftShin: [86, 0, 0], weapon: W([-46, 0, 10], [1.36, 1.84, 1.36]) },
      { f: 21, ease: "easeOutExpo", root: R([0, 1.32, 0.86], [128, 0, 0], [0.89, 1.17, 0.89]), head: [-22, 0, 0], body: [-24, 0, 0], rightArm: [-176, -12, 16], rightForearm: [-64, -6, 0], leftArm: [-170, 14, -18], leftForearm: [-68, 6, 0], rightLeg: [-50, -6, 6], rightShin: [98, 0, 0], leftLeg: [-42, 6, -6], leftShin: [92, 0, 0], weapon: W([-52, 0, 0], [1.46, 2.08, 1.46]) },
      { f: 23, ease: "easeInExpo", root: R([0, 1.72, 1.18], [254, 0, 0], [0.90, 1.16, 0.90]), head: [-14, 0, 0], body: [-8, 4, 2], rightArm: [-156, -4, 6], rightForearm: [-44, -2, 0], leftArm: [-150, 4, -6], leftForearm: [-48, 2, 0], rightLeg: [-46, -4, 4], rightShin: [92, 0, 0], leftLeg: [-34, 4, -4], leftShin: [84, 0, 0], weapon: W([-18, 0, 0], [1.52, 2.18, 1.52]) },
      { f: 25, ease: "snapOut", root: R([0, -0.28, 1.48], [360, 10, 4], [1.24, 0.75, 1.24]), head: [28, 12, 5], body: [54, 20, 8], rightArm: [-24, 18, -16], rightForearm: [-28, 6, -4], leftArm: [-20, -14, 16], leftForearm: [-34, -6, 4], rightLeg: [-56, 10, -6], rightShin: [98, 0, 0], leftLeg: [48, -10, 6], leftShin: [88, 0, 0], weapon: W([100, -12, -16], [1.55, 2.25, 1.55]) },
      { f: 27, ease: "easeOutBack", root: R([0, -0.32, 1.54], [360, 14, 5], [1.26, 0.74, 1.26]), head: [32, 16, 6], body: [58, 24, 10], rightArm: [-18, 22, -20], rightForearm: [-32, 8, -4], leftArm: [-16, -16, 18], leftForearm: [-38, -8, 4], rightLeg: [-58, 10, -6], rightShin: [100, 0, 0], leftLeg: [50, -10, 6], leftShin: [90, 0, 0], weapon: W([104, -14, -18], [1.55, 2.25, 1.55]) },
      { f: 29, ease: "easeOutQuad", root: R([0, -0.28, 1.50], [360, 12, 4], [1.18, 0.80, 1.18]), head: [28, 14, 5], body: [52, 22, 8], rightArm: [-22, 20, -18], rightForearm: [-34, 6, -4], leftArm: [-20, -14, 16], leftForearm: [-40, -6, 4], rightLeg: [-54, 10, -6], rightShin: [94, 0, 0], leftLeg: [46, -10, 6], leftShin: [84, 0, 0], weapon: W([96, -12, -16], [1.38, 1.88, 1.38]) },
      { f: 31, ease: "easeOutQuad", root: R([0, -0.24, 1.42], [360, 10, 3], [1.12, 0.87, 1.12]), head: [24, 12, 4], body: [46, 18, 6], rightArm: [-28, 16, -14], rightForearm: [-40, 4, 0], leftArm: [-24, -12, 14], leftForearm: [-42, -4, 0], rightLeg: [-48, 8, -4], rightShin: [84, 0, 0], leftLeg: [42, -8, 4], leftShin: [76, 0, 0], weapon: W([88, -10, -14], [1.18, 1.44, 1.18]) },
      { f: 34, ease: "easeOutCubic", root: R([0, -0.16, 1.08], [360, 6, 2], [1.05, 0.94, 1.05]), head: [14, 10, 2], body: [30, 14, 4], rightArm: [-40, 14, -10], rightForearm: [-48, 4, 0], leftArm: [-18, -8, 10], leftForearm: [-44, -4, 0], rightLeg: [-34, 6, -2], rightShin: [64, 0, 0], leftLeg: [30, -6, 2], leftShin: [56, 0, 0], weapon: W([60, -8, -8]) },
      { f: 37, ease: "easeInOutCubic", root: R([0, -0.08, 0.64], [360, 4, 1]), head: [8, 6, 1], body: [16, 10, 2], rightArm: [-32, 10, -8], rightForearm: [-40, 0, 0], leftArm: [-14, -6, 6], leftForearm: [-34, 0, 0], rightLeg: [-20, 4, -2], rightShin: [42, 0, 0], leftLeg: [18, -4, 2], leftShin: [36, 0, 0], weapon: W([34, -6, -6]) },
      { f: 40, ease: "easeOutCubic", root: R([0, -0.04, 0.28], [360, 2, 0]), head: [4, 4, 0], body: [8, 6, 0], rightArm: [-20, 6, -4], rightForearm: [-26, 0, 0], leftArm: [-8, -2, 4], leftForearm: [-22, 0, 0], rightLeg: [-10, 2, 0], rightShin: [22, 0, 0], leftLeg: [10, -2, 0], leftShin: [18, 0, 0], weapon: W([16, -4, -4]) },
      { f: 42, ease: "easeOutQuad", root: R([0, -0.01, 0.08], [360, 0, 0]), head: [2, 1, 0], body: [3, 2, 0], rightArm: [-8, 2, -2], rightForearm: [-10, 0, 0], leftArm: [-4, 0, 2], leftForearm: [-8, 0, 0], rightLeg: [-4, 0, 0], rightShin: [8, 0, 0], leftLeg: [4, 0, 0], leftShin: [8, 0, 0], weapon: W([6, -1, -1]) },
      { f: 43, ease: "easeOutQuad", root: R([0, 0, 0.02], [360, 0, 0]), head: [1, 0, 0], body: [1, 0, 0], rightArm: [-2, 0, 0], rightForearm: [-4, 0, 0], leftArm: [-1, 0, 0], leftForearm: [-3, 0, 0], rightLeg: [-1, 0, 0], rightShin: [3, 0, 0], leftLeg: [1, 0, 0], leftShin: [3, 0, 0], weapon: W([2, 0, 0]) },
      { f: 44, ease: "linear", root: R([0, 0, 0], [360, 0, 0]) },
    ],
  });
}

// 6. warrior_plunge (NEW) — 兜割り: High aerial back-arch -> razor-fast snapOut drop -> brutal knee-drop slam (46F, 18 KF)
function buildPlunge() {
  return buildMotionFromKeyframes({
    id: "warrior_plunge",
    name: "兜割り",
    job: "warrior",
    weapon: "SWORD",
    totalFrames: 46,
    poses: [
      { f: 0, ease: "easeOutExpo", root: R([0, 0.65, -0.15], [-8, -6, 0], [0.94, 1.08, 0.94]), head: [-14, -4, 0], body: [-12, -8, -3], rightArm: [-122, -16, 18], rightForearm: [-68, -8, 0], leftArm: [-116, 16, -18], leftForearm: [-70, 8, 0], rightLeg: [16, -6, 6], rightShin: [52, 0, 0], leftLeg: [6, 6, -6], leftShin: [44, 0, 0], weapon: W([-22, 0, 8]) },
      { f: 3, ease: "easeOutCubic", root: R([0, 1.38, 0.02], [-14, -8, -2], [0.91, 1.13, 0.91]), head: [-20, -6, -2], body: [-18, -12, -4], rightArm: [-156, -16, 18], rightForearm: [-70, -8, 0], leftArm: [-150, 16, -20], leftForearm: [-74, 8, 0], rightLeg: [24, -8, 6], rightShin: [64, 0, 0], leftLeg: [12, 8, -6], leftShin: [54, 0, 0], weapon: W([-36, 0, 6], [1.14, 1.34, 1.14]) },
      { f: 6, ease: "easeOutCubic", root: R([0, 1.96, 0.18], [-18, -10, -4], [0.90, 1.15, 0.90]), head: [-24, -8, -3], body: [-22, -14, -5], rightArm: [-170, -14, 18], rightForearm: [-68, -8, 0], leftArm: [-164, 16, -20], leftForearm: [-72, 8, 0], rightLeg: [30, -8, 6], rightShin: [72, 0, 0], leftLeg: [16, 8, -6], leftShin: [60, 0, 0], weapon: W([-46, 0, 4], [1.22, 1.54, 1.22]) },
      { f: 9, ease: "easeInBack", root: R([0, 2.24, 0.28], [-20, -10, -4], [0.89, 1.16, 0.89]), head: [-26, -8, -4], body: [-24, -14, -6], rightArm: [-176, -14, 18], rightForearm: [-66, -8, 0], leftArm: [-170, 16, -20], leftForearm: [-70, 8, 0], rightLeg: [34, -8, 6], rightShin: [76, 0, 0], leftLeg: [18, 8, -6], leftShin: [64, 0, 0], weapon: W([-52, 0, 0], [1.28, 1.70, 1.28]) },
      { f: 12, ease: "easeInQuart", root: R([0, 2.30, 0.36], [-22, -10, -4], [0.89, 1.16, 0.89]), head: [-28, -8, -4], body: [-24, -16, -6], rightArm: [-178, -14, 18], rightForearm: [-64, -8, 0], leftArm: [-172, 16, -20], leftForearm: [-68, 8, 0], rightLeg: [36, -8, 6], rightShin: [78, 0, 0], leftLeg: [20, 8, -6], leftShin: [66, 0, 0], weapon: W([-56, 0, 0], [1.34, 1.84, 1.34]) },
      { f: 15, ease: "easeInExpo", root: R([0, 2.26, 0.44], [-18, -6, -2], [0.90, 1.15, 0.90]), head: [-22, -4, -2], body: [-22, -10, -4], rightArm: [-178, -12, 16], rightForearm: [-60, -6, 0], leftArm: [-172, 14, -18], leftForearm: [-64, 6, 0], rightLeg: [28, -6, 6], rightShin: [72, 0, 0], leftLeg: [14, 6, -6], leftShin: [60, 0, 0], weapon: W([-50, 0, 0], [1.40, 1.98, 1.40]) },
      { f: 17, ease: "snapOut", root: R([0, 1.36, 0.68], [4, 2, 0], [0.90, 1.16, 0.90]), head: [-2, 2, 0], body: [12, 4, 0], rightArm: [-122, -8, -14], rightForearm: [-32, 0, 0], leftArm: [-108, 10, 16], leftForearm: [-36, 0, 0], rightLeg: [-28, 4, -4], rightShin: [66, 0, 0], leftLeg: [22, -4, 4], leftShin: [56, 0, 0], weapon: W([26, 0, -6], [1.45, 2.10, 1.45]) },
      { f: 19, ease: "snapOut", root: R([0, 0.14, 0.94], [2, 6, 0], [1.02, 0.97, 1.02]), head: [-8, 4, 0], body: [22, 8, 0], rightArm: [-74, -14, -22], rightForearm: [-24, 0, 0], leftArm: [-54, 16, 24], leftForearm: [-32, 0, 0], rightLeg: [-52, 6, -4], rightShin: [86, 0, 0], leftLeg: [34, -6, 4], leftShin: [72, 0, 0], weapon: W([48, -6, -10], [1.45, 2.10, 1.45]) },
      { f: 20, ease: "easeOutBack", root: R([0, -0.14, 1.05], [0, 8, 0], [1.06, 0.93, 1.06]), head: [-12, 6, 0], body: [26, 12, 0], rightArm: [-62, -16, -26], rightForearm: [-22, 0, 0], leftArm: [-44, 18, 28], leftForearm: [-34, 0, 0], rightLeg: [-58, 8, -4], rightShin: [90, 0, 0], leftLeg: [36, -8, 4], leftShin: [76, 0, 0], weapon: W([68, -8, -12], [1.45, 2.10, 1.45]) },
      { f: 22, ease: "easeOutQuad", root: R([0, -0.15, 1.08], [0, 10, 0], [1.06, 0.92, 1.06]), head: [-14, 8, 0], body: [28, 14, 0], rightArm: [-58, -18, -28], rightForearm: [-22, 0, 0], leftArm: [-40, 22, 32], leftForearm: [-36, 0, 0], rightLeg: [-60, 8, -4], rightShin: [92, 0, 0], leftLeg: [38, -8, 4], leftShin: [78, 0, 0], weapon: W([70, -10, -14], [1.45, 2.10, 1.45]) },
      { f: 24, ease: "easeOutQuad", root: R([0, -0.14, 1.06], [0, 8, 0], [1.05, 0.94, 1.05]), head: [-12, 6, 0], body: [26, 12, 0], rightArm: [-60, -16, -24], rightForearm: [-26, 0, 0], leftArm: [-38, 18, 28], leftForearm: [-36, 0, 0], rightLeg: [-56, 6, -4], rightShin: [88, 0, 0], leftLeg: [36, -6, 4], leftShin: [74, 0, 0], weapon: W([52, -8, -10], [1.34, 1.82, 1.34]) },
      { f: 27, ease: "easeOutCubic", root: R([0, -0.12, 0.98], [0, 6, 0], [1.03, 0.96, 1.03]), head: [-8, 4, 0], body: [22, 10, 0], rightArm: [-54, -12, -18], rightForearm: [-34, 0, 0], leftArm: [-32, 14, 20], leftForearm: [-38, 0, 0], rightLeg: [-48, 6, -4], rightShin: [80, 0, 0], leftLeg: [32, -6, 4], leftShin: [70, 0, 0], weapon: W([46, -6, -8], [1.14, 1.36, 1.14]) },
      { f: 30, ease: "easeInOutCubic", root: R([0, -0.09, 0.78], [0, 4, 0], [1.02, 0.98, 1.02]), head: [-4, 4, 0], body: [16, 8, 0], rightArm: [-44, -8, -12], rightForearm: [-42, 0, 0], leftArm: [-24, 10, 12], leftForearm: [-40, 0, 0], rightLeg: [-34, 6, -2], rightShin: [64, 0, 0], leftLeg: [24, -6, 2], leftShin: [56, 0, 0], weapon: W([34, -4, -4]) },
      { f: 34, ease: "easeOutCubic", root: R([0, -0.10, 0.50], [6, 2, 0]), head: [10, 4, 0], body: [18, 6, 0], rightArm: [-36, 8, -6], rightForearm: [-44, 0, 0], leftArm: [-18, -4, 6], leftForearm: [-38, 0, 0], rightLeg: [-22, 4, -2], rightShin: [46, 0, 0], leftLeg: [18, -4, 2], leftShin: [40, 0, 0], weapon: W([34, -4, -4]) },
      { f: 38, ease: "easeOutCubic", root: R([0, -0.05, 0.24], [3, 0, 0]), head: [5, 2, 0], body: [10, 4, 0], rightArm: [-24, 4, -4], rightForearm: [-30, 0, 0], leftArm: [-12, -2, 4], leftForearm: [-26, 0, 0], rightLeg: [-12, 2, 0], rightShin: [26, 0, 0], leftLeg: [10, -2, 0], leftShin: [22, 0, 0], weapon: W([16, -2, -2]) },
      { f: 41, ease: "easeOutQuad", root: R([0, -0.02, 0.08]), head: [2, 1, 0], body: [4, 1, 0], rightArm: [-12, 2, -2], rightForearm: [-16, 0, 0], leftArm: [-6, 0, 2], leftForearm: [-12, 0, 0], rightLeg: [-5, 0, 0], rightShin: [12, 0, 0], leftLeg: [4, 0, 0], leftShin: [10, 0, 0], weapon: W([6, 0, 0]) },
      { f: 44, ease: "easeOutQuad", root: R([0, 0, 0.02]), head: [1, 0, 0], body: [1, 0, 0], rightArm: [-4, 0, 0], rightForearm: [-6, 0, 0], leftArm: [-2, 0, 0], leftForearm: [-4, 0, 0], rightLeg: [-2, 0, 0], rightShin: [4, 0, 0], leftLeg: [2, 0, 0], leftShin: [4, 0, 0], weapon: W([2, 0, 0]) },
      { f: 46, ease: "linear", root: R([0, 0, 0]) },
    ],
    trails: [
      { id: "warrior_plunge_vertical_crescent", startFrame: 14, endFrame: 32, width: 0.78, color: "#EF4444", glow: "#FACC15", pixelDensity: 14, anchor: "weapon", arcDeg: 185, tiltDeg: 88, rollDeg: 0, style: "crescent", radiusScale: 1.58 },
      { id: "warrior_plunge_drop_ribbon", startFrame: 15, endFrame: 29, width: 0.50, color: "#F97316", glow: "#FACC15", pixelDensity: 12, anchor: "weapon", arcDeg: 150, tiltDeg: 90, rollDeg: 12, style: "ribbon", radiusScale: 1.35 },
    ],
    particles: [
      { id: "warrior_plunge_ground_shards", startFrame: 20, endFrame: 40, kind: "pixel_shards", anchor: "target", offset: [0, -0.95, -0.2], count: 34, speed: 4.2, size: 0.21, color: "#EF4444", gravity: 0.45 },
      { id: "warrior_plunge_gold_sparks", startFrame: 20, endFrame: 38, kind: "pixel_spark", anchor: "weapon", offset: [0, 0.12, 1.05], count: 28, speed: 3.6, size: 0.18, color: "#FACC15", gravity: 0.3 },
      { id: "warrior_plunge_shockwave", startFrame: 20, endFrame: 39, kind: "pixel_shockwave", anchor: "feet", offset: [0, 0.06, 1.1], count: 36, speed: 4.4, size: 0.21, color: "#F97316", gravity: 0 },
      { id: "warrior_plunge_dust", startFrame: 19, endFrame: 36, kind: "pixel_trail_dust", anchor: "feet", offset: [0, 0.05, 0.5], count: 20, speed: 2.5, size: 0.17, color: "#D6D3D1", gravity: 0.25 },
    ],
    hitboxes: [
      { id: "warrior_plunge_impact_box", startFrame: 19, endFrame: 26, shape: "box", offset: [0, 0.9, 1.8], size: [3.4, 2.2, 3.4], hitstopFrames: 9 },
    ],
    camera: [
      { id: "warrior_plunge_aerial_cam", startFrame: 4, endFrame: 17, offset: [0.18, 0.36, -0.45], yawDelta: -6, pitchDelta: -8, fovDelta: 7, shake: 0, ease: "easeOutCubic", rollDelta: 5 },
      { id: "warrior_plunge_slam_cam", startFrame: 18, endFrame: 36, offset: [-0.16, -0.24, -0.58], yawDelta: 7, pitchDelta: 7, fovDelta: -12, shake: 0.44, ease: "snapOut", rollDelta: -13 },
    ],
    cutin: [],
    sounds: [
      { id: "se_plunge_leap", frame: 6, sound: "entity.iron_golem.attack", pitch: 1.15, volume: 0.85 },
      { id: "se_plunge_drop", frame: 17, sound: "entity.player.attack.sweep", pitch: 0.72, volume: 1 },
      { id: "se_plunge_explode", frame: 20, sound: "entity.generic.explode", pitch: 0.72, volume: 1 },
      { id: "se_plunge_anvil", frame: 21, sound: "block.anvil.land", pitch: 0.68, volume: 0.95 },
    ],
  });
}

// 7. warrior_dash_attack (NEW) — 突進薙ぎ払い: Low forward knee-skid -> explosive rising diagonal rip (36F, 18 KF)
function buildDashAttack() {
  return buildMotionFromKeyframes({
    id: "warrior_dash_attack",
    name: "突進薙ぎ払い",
    job: "warrior",
    weapon: "SWORD",
    totalFrames: 36,
    poses: [
      { f: 0, ease: "easeInQuart", root: R([0, -0.06, 0], [6, -12, -4]), head: [8, -12, -3], body: [16, -24, -6], rightArm: [18, -24, 22], rightForearm: [-44, -8, 0], leftArm: [-36, 16, -14], leftForearm: [-52, 8, 0], rightLeg: [-20, -6, 4], rightShin: [42, 0, 0], leftLeg: [18, 6, -4], leftShin: [34, 0, 0], weapon: W([28, -10, 18]) },
      { f: 2, ease: "easeOutExpo", root: R([0.04, -0.14, 0.42], [12, -18, -8], [1.06, 0.92, 1.08]), head: [14, -22, -6], body: [28, -42, -10], rightArm: [42, -40, 34], rightForearm: [-54, -10, 4], leftArm: [-52, 26, -22], leftForearm: [-72, 10, -4], rightLeg: [-40, -10, 6], rightShin: [68, 0, 0], leftLeg: [34, 10, -6], leftShin: [56, 0, 0], weapon: W([46, -16, 30]) },
      { f: 4, ease: "easeOutExpo", root: R([0.06, -0.16, 0.96], [14, -24, -10], [1.08, 0.90, 1.10]), head: [18, -28, -8], body: [34, -52, -12], rightArm: [54, -48, 40], rightForearm: [-60, -12, 4], leftArm: [-60, 34, -28], leftForearm: [-82, 12, -4], rightLeg: [-50, -12, 6], rightShin: [82, 0, 0], leftLeg: [42, 12, -6], leftShin: [72, 0, 0], weapon: W([58, -20, 38]) },
      { f: 6, ease: "easeOutQuad", root: R([0.08, -0.18, 1.48], [16, -28, -12], [1.10, 0.87, 1.12]), head: [20, -34, -9], body: [36, -60, -14], rightArm: [60, -54, 44], rightForearm: [-66, -12, 6], leftArm: [-64, 40, -32], leftForearm: [-86, 14, -6], rightLeg: [-56, -12, 6], rightShin: [88, 0, 0], leftLeg: [46, 12, -6], leftShin: [80, 0, 0], weapon: W([66, -24, 44]) },
      { f: 8, ease: "easeInBack", root: R([0.08, -0.18, 1.88], [16, -30, -12], [1.12, 0.86, 1.12]), head: [20, -36, -10], body: [38, -64, -14], rightArm: [64, -58, 48], rightForearm: [-70, -14, 6], leftArm: [-68, 44, -36], leftForearm: [-90, 14, -6], rightLeg: [-58, -12, 6], rightShin: [92, 0, 0], leftLeg: [48, 12, -6], leftShin: [84, 0, 0], weapon: W([72, -26, 48], [1.12, 1.28, 1.12]) },
      { f: 10, ease: "easeInExpo", root: R([0.06, -0.18, 2.10], [16, -32, -12], [1.14, 0.85, 1.12]), head: [22, -38, -10], body: [40, -68, -15], rightArm: [66, -60, 50], rightForearm: [-72, -14, 6], leftArm: [-70, 46, -38], leftForearm: [-92, 14, -6], rightLeg: [-60, -14, 6], rightShin: [94, 0, 0], leftLeg: [50, 14, -6], leftShin: [86, 0, 0], weapon: W([76, -28, 52], [1.20, 1.48, 1.20]) },
      { f: 12, ease: "snapOut", root: R([0.02, -0.04, 2.10], [4, -6, -2], [1.00, 1.00, 1.00]), head: [4, -10, -2], body: [12, -14, -4], rightArm: [-44, -14, 14], rightForearm: [-44, -6, 0], leftArm: [-46, 12, -10], leftForearm: [-64, 6, 0], rightLeg: [-36, -6, 4], rightShin: [68, 0, 0], leftLeg: [30, 6, -4], leftShin: [58, 0, 0], weapon: W([42, -10, 12], [1.30, 1.72, 1.30]) },
      { f: 14, ease: "snapOut", root: R([-0.04, 0.12, 2.08], [-6, 14, 6], [0.93, 1.11, 0.93]), head: [-12, 22, 6], body: [-12, 42, 10], rightArm: [-118, 40, -34], rightForearm: [-32, 8, -4], leftArm: [-96, 30, -24], leftForearm: [-48, -8, 4], rightLeg: [-24, 12, -6], rightShin: [48, 0, 0], leftLeg: [30, -12, 6], leftShin: [44, 0, 0], weapon: W([60, -22, -34], [1.35, 1.90, 1.35]) },
      { f: 16, ease: "easeOutExpo", root: R([-0.06, 0.16, 2.04], [-10, 22, 9], [0.92, 1.13, 0.92]), head: [-16, 32, 9], body: [-16, 62, 14], rightArm: [-144, 58, -48], rightForearm: [-32, 10, -6], leftArm: [-112, 42, -32], leftForearm: [-46, -10, 6], rightLeg: [-30, 16, -8], rightShin: [54, 0, 0], leftLeg: [36, -16, 8], leftShin: [50, 0, 0], weapon: W([64, -26, -42], [1.35, 1.90, 1.35]) },
      { f: 18, ease: "easeOutBack", root: R([-0.08, 0.08, 1.98], [-8, 24, 10], [0.98, 1.04, 0.98]), head: [-16, 34, 10], body: [-14, 66, 15], rightArm: [-150, 64, -52], rightForearm: [-36, 12, -6], leftArm: [-104, 40, -30], leftForearm: [-50, -10, 6], rightLeg: [-36, 18, -8], rightShin: [64, 0, 0], leftLeg: [40, -18, 8], leftShin: [58, 0, 0], weapon: W([66, -28, -46], [1.30, 1.76, 1.30]) },
      { f: 20, ease: "easeOutQuad", root: R([-0.07, -0.06, 1.88], [-2, 20, 8], [1.06, 0.93, 1.06]), head: [-10, 30, 8], body: [-6, 58, 12], rightArm: [-140, 58, -46], rightForearm: [-42, 10, -4], leftArm: [-84, 32, -24], leftForearm: [-52, -8, 4], rightLeg: [-40, 16, -8], rightShin: [72, 0, 0], leftLeg: [42, -16, 8], leftShin: [64, 0, 0], weapon: W([56, -22, -36], [1.15, 1.38, 1.15]) },
      { f: 22, ease: "easeOutQuad", root: R([-0.06, -0.08, 1.66], [0, 16, 6], [1.06, 0.94, 1.06]), head: [-6, 24, 6], body: [0, 46, 10], rightArm: [-122, 46, -36], rightForearm: [-46, 8, -4], leftArm: [-60, 22, -16], leftForearm: [-48, -6, 4], rightLeg: [-36, 14, -6], rightShin: [66, 0, 0], leftLeg: [36, -14, 6], leftShin: [58, 0, 0], weapon: W([44, -16, -26]) },
      { f: 24, ease: "easeOutCubic", root: R([-0.04, -0.06, 1.32], [2, 12, 4]), head: [-2, 18, 4], body: [4, 32, 6], rightArm: [-92, 32, -24], rightForearm: [-46, 4, 0], leftArm: [-36, 12, -10], leftForearm: [-42, -4, 0], rightLeg: [-28, 10, -4], rightShin: [54, 0, 0], leftLeg: [28, -10, 4], leftShin: [48, 0, 0], weapon: W([30, -10, -16]) },
      { f: 27, ease: "easeInOutCubic", root: R([-0.02, -0.04, 0.86], [2, 8, 2]), head: [2, 10, 2], body: [6, 18, 4], rightArm: [-58, 18, -14], rightForearm: [-40, 0, 0], leftArm: [-20, 6, -6], leftForearm: [-34, 0, 0], rightLeg: [-18, 6, -2], rightShin: [38, 0, 0], leftLeg: [18, -6, 2], leftShin: [34, 0, 0], weapon: W([18, -6, -8]) },
      { f: 30, ease: "easeOutCubic", root: R([-0.01, -0.02, 0.42], [1, 4, 0]), head: [2, 5, 0], body: [4, 8, 2], rightArm: [-30, 8, -6], rightForearm: [-28, 0, 0], leftArm: [-10, 2, -2], leftForearm: [-22, 0, 0], rightLeg: [-10, 3, 0], rightShin: [22, 0, 0], leftLeg: [10, -3, 0], leftShin: [18, 0, 0], weapon: W([10, -3, -4]) },
      { f: 32, ease: "easeOutQuad", root: R([0, -0.01, 0.16]), head: [1, 2, 0], body: [2, 4, 0], rightArm: [-14, 4, -2], rightForearm: [-16, 0, 0], leftArm: [-6, 0, 0], leftForearm: [-12, 0, 0], rightLeg: [-5, 1, 0], rightShin: [12, 0, 0], leftLeg: [5, -1, 0], leftShin: [10, 0, 0], weapon: W([4, -1, -2]) },
      { f: 34, ease: "easeOutQuad", root: R([0, 0, 0.04]), head: [0, 1, 0], body: [1, 1, 0], rightArm: [-5, 1, 0], rightForearm: [-6, 0, 0], leftArm: [-2, 0, 0], leftForearm: [-4, 0, 0], rightLeg: [-2, 0, 0], rightShin: [4, 0, 0], leftLeg: [2, 0, 0], leftShin: [4, 0, 0], weapon: W([2, 0, 0]) },
      { f: 36, ease: "linear", root: R([0, 0, 0]) },
    ],
    trails: [
      { id: "warrior_dash_crimson_crescent", startFrame: 11, endFrame: 26, width: 0.7, color: "#EF4444", glow: "#FACC15", pixelDensity: 14, anchor: "weapon", arcDeg: 175, tiltDeg: -34, rollDeg: 10, style: "crescent", radiusScale: 1.48 },
      { id: "warrior_dash_skid_ribbon", startFrame: 5, endFrame: 18, width: 0.44, color: "#F97316", glow: "#FDE047", pixelDensity: 11, anchor: "feet", arcDeg: 120, tiltDeg: 0, rollDeg: 0, style: "ribbon", radiusScale: 1.15 },
    ],
    particles: [
      { id: "warrior_dash_skid_dust", startFrame: 6, endFrame: 20, kind: "pixel_trail_dust", anchor: "feet", offset: [0, 0.05, -0.2], count: 24, speed: 2.8, size: 0.17, color: "#D6D3D1", gravity: 0.25 },
      { id: "warrior_dash_rip_sparks", startFrame: 13, endFrame: 29, kind: "pixel_spark", anchor: "weapon", offset: [0, 0.22, 1.25], count: 30, speed: 3.8, size: 0.18, color: "#FACC15", gravity: 0.25 },
      { id: "warrior_dash_slash_burst", startFrame: 15, endFrame: 27, kind: "pixel_burst", anchor: "weapon", offset: [0, 0.25, 1.4], count: 22, speed: 3.1, size: 0.17, color: "#EF4444", gravity: 0.15 },
    ],
    hitboxes: [
      { id: "warrior_dash_rip_box", startFrame: 13, endFrame: 20, shape: "box", offset: [0, 1.1, 2.35], size: [3.2, 2.0, 3.4], hitstopFrames: 7 },
    ],
    camera: [
      { id: "warrior_dash_rush_cam", startFrame: 4, endFrame: 13, offset: [0.16, -0.1, -0.3], yawDelta: -6, pitchDelta: 3, fovDelta: 9, shake: 0.08, ease: "easeOutQuad", rollDelta: -6 },
      { id: "warrior_dash_rip_cam", startFrame: 13, endFrame: 28, offset: [-0.22, 0.12, -0.48], yawDelta: 9, pitchDelta: -4, fovDelta: -10, shake: 0.3, ease: "snapOut", rollDelta: 11 },
    ],
    cutin: [],
    sounds: [
      { id: "se_dash_skid", frame: 5, sound: "item.trident.riptide_3", pitch: 1.05, volume: 0.85 },
      { id: "se_dash_sweep", frame: 13, sound: "entity.player.attack.sweep", pitch: 0.82, volume: 1 },
      { id: "se_dash_rip", frame: 16, sound: "entity.player.attack.strong", pitch: 0.78, volume: 1 },
    ],
  });
}

// 8. warrior_whirlwind — 720° tornado cyclone spin with stretched greatsword/axe (54F, 19 KF)
function buildWhirlwind() {
  return overhaul("warrior_whirlwind", {
    hitstop: [4, 7],
    cameraPatch: { rollDelta: 12, fovDelta: 10, shake: 0.3, ease: "easeOutCubic" },
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [4, -6, 0], body: [8, -12, 0], rightArm: [-18, -12, 12], rightForearm: [-32, 0, 0], leftArm: [-18, 12, -12], leftForearm: [-34, 0, 0], rightLeg: [8, -4, 4], rightShin: [20, 0, 0], leftLeg: [-8, 4, -4], leftShin: [18, 0, 0], weapon: W([10, 0, 6]) },
      { f: 3, ease: "easeInBack", root: R([0.08, -0.16, -0.12], [6, -24, -6], [1.10, 0.88, 1.10]), head: [10, -24, -6], body: [18, -46, -10], rightArm: [24, -48, 56], rightForearm: [-64, -10, 4], leftArm: [-44, 34, -26], leftForearm: [-72, 10, -4], rightLeg: [24, -14, 8], rightShin: [56, 0, 0], leftLeg: [-24, 14, -8], leftShin: [50, 0, 0], weapon: W([28, -14, 36]) },
      { f: 6, ease: "easeInQuart", root: R([0.10, -0.24, -0.16], [10, -42, -10], [1.16, 0.82, 1.16]), head: [14, -34, -8], body: [26, -66, -14], rightArm: [44, -62, 72], rightForearm: [-74, -12, 6], leftArm: [-58, 46, -34], leftForearm: [-82, 12, -6], rightLeg: [34, -18, 10], rightShin: [74, 0, 0], leftLeg: [-32, 18, -10], leftShin: [68, 0, 0], weapon: W([42, -20, 50], [1.18, 1.44, 1.18]) },
      { f: 9, ease: "snapOut", root: R([0, 0.14, 0.18], [8, 58, 10], [0.94, 1.08, 0.94]), head: [4, 24, 6], body: [18, 34, 12], rightArm: [-86, -10, -82], rightForearm: [-24, 6, -4], leftArm: [-78, 22, 48], leftForearm: [-52, -8, 4], rightLeg: [-28, 12, -8], rightShin: [58, 0, 0], leftLeg: [32, -12, 8], leftShin: [52, 0, 0], weapon: W([82, -14, -76], [1.34, 1.85, 1.34]) },
      { f: 13, ease: "linear", root: R([0, 0.28, 0.36], [10, 168, 14], [0.92, 1.10, 0.92]), head: [6, 26, 8], body: [22, 40, 14], rightArm: [-88, -12, -86], rightForearm: [-22, 6, -4], leftArm: [-80, 26, 54], leftForearm: [-56, -8, 4], rightLeg: [-34, 14, -8], rightShin: [64, 0, 0], leftLeg: [38, -14, 8], leftShin: [58, 0, 0], weapon: W([86, -16, -82], [1.40, 2.00, 1.40]) },
      { f: 17, ease: "linear", root: R([0, 0.34, 0.48], [12, 278, 16], [0.92, 1.10, 0.92]), head: [6, 28, 8], body: [24, 42, 16], rightArm: [-90, -12, -88], rightForearm: [-20, 6, -4], leftArm: [-82, 28, 58], leftForearm: [-58, -8, 4], rightLeg: [-36, 16, -10], rightShin: [68, 0, 0], leftLeg: [40, -16, 10], leftShin: [60, 0, 0], weapon: W([88, -18, -84], [1.42, 2.05, 1.42]) },
      { f: 21, ease: "linear", root: R([0, 0.30, 0.56], [12, 386, 15], [0.94, 1.08, 0.94]), head: [6, 28, 8], body: [22, 42, 15], rightArm: [-88, -12, -88], rightForearm: [-22, 6, -4], leftArm: [-80, 28, 56], leftForearm: [-56, -8, 4], rightLeg: [-34, 16, -10], rightShin: [66, 0, 0], leftLeg: [38, -16, 10], leftShin: [58, 0, 0], weapon: W([88, -18, -84], [1.42, 2.05, 1.42]) },
      { f: 25, ease: "linear", root: R([0, 0.36, 0.64], [12, 494, 16], [0.92, 1.10, 0.92]), head: [6, 30, 9], body: [24, 44, 16], rightArm: [-90, -14, -90], rightForearm: [-20, 6, -4], leftArm: [-82, 30, 60], leftForearm: [-60, -8, 4], rightLeg: [-38, 16, -10], rightShin: [70, 0, 0], leftLeg: [42, -16, 10], leftShin: [62, 0, 0], weapon: W([90, -18, -86], [1.45, 2.12, 1.45]) },
      { f: 29, ease: "linear", root: R([0, 0.32, 0.72], [12, 598, 14], [0.94, 1.08, 0.94]), head: [6, 30, 8], body: [22, 44, 14], rightArm: [-88, -14, -88], rightForearm: [-22, 6, -4], leftArm: [-80, 28, 56], leftForearm: [-58, -8, 4], rightLeg: [-36, 16, -10], rightShin: [68, 0, 0], leftLeg: [40, -16, 10], leftShin: [60, 0, 0], weapon: W([88, -18, -84], [1.45, 2.12, 1.45]) },
      { f: 33, ease: "snapOut", root: R([0, 0.16, 0.80], [10, 678, 10], [1.00, 1.00, 1.00]), head: [-4, 28, 8], body: [20, 56, 14], rightArm: [-96, 48, -68], rightForearm: [-24, 8, -4], leftArm: [34, -26, 38], leftForearm: [-50, -8, 4], rightLeg: [-40, 16, -8], rightShin: [72, 0, 0], leftLeg: [42, -16, 8], leftShin: [64, 0, 0], weapon: W([86, -28, -56], [1.42, 2.02, 1.42]) },
      { f: 36, ease: "easeOutBack", root: R([-0.06, -0.22, 0.88], [12, 720, 6], [1.16, 0.82, 1.16]), head: [-8, 34, 10], body: [26, 68, 16], rightArm: [-106, 66, -72], rightForearm: [-28, 10, -6], leftArm: [50, -36, 48], leftForearm: [-54, -10, 6], rightLeg: [-48, 20, -10], rightShin: [84, 0, 0], leftLeg: [46, -20, 10], leftShin: [72, 0, 0], weapon: W([90, -34, -54], [1.38, 1.92, 1.38]) },
      { f: 39, ease: "easeOutQuad", root: R([-0.08, -0.24, 0.88], [10, 720, 6], [1.14, 0.84, 1.14]), head: [-8, 34, 9], body: [24, 66, 15], rightArm: [-104, 66, -70], rightForearm: [-34, 10, -6], leftArm: [48, -34, 46], leftForearm: [-54, -10, 6], rightLeg: [-46, 18, -10], rightShin: [80, 0, 0], leftLeg: [44, -18, 10], leftShin: [68, 0, 0], weapon: W([84, -32, -50], [1.22, 1.54, 1.22]) },
      { f: 42, ease: "easeOutCubic", root: R([-0.06, -0.16, 0.72], [6, 720, 4], [1.06, 0.93, 1.06]), head: [-4, 24, 6], body: [16, 46, 10], rightArm: [-84, 48, -50], rightForearm: [-44, 8, -4], leftArm: [32, -22, 32], leftForearm: [-48, -8, 4], rightLeg: [-36, 14, -8], rightShin: [64, 0, 0], leftLeg: [34, -14, 8], leftShin: [56, 0, 0], weapon: W([62, -22, -34]) },
      { f: 45, ease: "easeInOutCubic", root: R([-0.04, -0.09, 0.46], [4, 720, 2]), head: [0, 14, 3], body: [10, 26, 6], rightArm: [-56, 28, -28], rightForearm: [-42, 4, 0], leftArm: [12, -10, 14], leftForearm: [-40, -4, 0], rightLeg: [-24, 8, -4], rightShin: [46, 0, 0], leftLeg: [22, -8, 4], leftShin: [40, 0, 0], weapon: W([38, -12, -18]) },
      { f: 48, ease: "easeOutCubic", root: R([-0.02, -0.04, 0.22], [2, 720, 0]), head: [2, 6, 1], body: [6, 12, 2], rightArm: [-30, 12, -12], rightForearm: [-30, 0, 0], leftArm: [-6, -4, 6], leftForearm: [-26, 0, 0], rightLeg: [-12, 4, -2], rightShin: [26, 0, 0], leftLeg: [12, -4, 2], leftShin: [22, 0, 0], weapon: W([18, -6, -8]) },
      { f: 50, ease: "easeOutQuad", root: R([0, -0.02, 0.10], [1, 720, 0]), head: [1, 3, 0], body: [3, 6, 0], rightArm: [-16, 6, -4], rightForearm: [-18, 0, 0], leftArm: [-4, -2, 2], leftForearm: [-14, 0, 0], rightLeg: [-6, 2, 0], rightShin: [14, 0, 0], leftLeg: [6, -2, 0], leftShin: [12, 0, 0], weapon: W([8, -2, -2]) },
      { f: 52, ease: "easeOutQuad", root: R([0, 0, 0.03], [0, 720, 0]), head: [0, 1, 0], body: [1, 2, 0], rightArm: [-6, 2, -2], rightForearm: [-8, 0, 0], leftArm: [-2, 0, 0], leftForearm: [-6, 0, 0], rightLeg: [-2, 0, 0], rightShin: [6, 0, 0], leftLeg: [2, 0, 0], leftShin: [5, 0, 0], weapon: W([2, 0, 0]) },
      { f: 53, ease: "easeOutQuad", root: R([0, 0, 0.01], [0, 720, 0]), head: [0, 0, 0], body: [0, 1, 0], rightArm: [-2, 0, 0], rightForearm: [-3, 0, 0], leftArm: [-1, 0, 0], leftForearm: [-2, 0, 0], rightLeg: [-1, 0, 0], rightShin: [2, 0, 0], leftLeg: [1, 0, 0], leftShin: [2, 0, 0] },
      { f: 54, ease: "linear", root: R([0, 0, 0], [0, 720, 0]) },
    ],
  });
}

// 9. warrior_guard — Heavy raised leftWeapon kite shield brace with mid-guard impact shock (42F, 16 KF)
function buildGuard() {
  return overhaul("warrior_guard", {
    cameraPatch: { rollDelta: -6, fovDelta: 8, shake: 0.08, ease: "easeInOutCubic" },
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [0, 4, 0], body: [4, -6, 0], rightArm: [-14, -4, 8], rightForearm: [-28, 0, 0], leftArm: [-26, -12, 10], leftForearm: [-36, 0, 0], rightLeg: [6, -4, 4], rightShin: [16, 0, 0], leftLeg: [-6, 4, -4], leftShin: [16, 0, 0], weapon: W([10, 0, 4]), leftWeapon: SH([0.02, 0.02, 0.04], [4, -24, 4], [1.05, 1.05, 1.05]) },
      { f: 3, ease: "easeOutExpo", root: R([0.04, -0.10, -0.06], [4, -8, -3], [1.06, 0.93, 1.06]), head: [-6, 10, 2], body: [10, -18, -4], rightArm: [12, -16, 20], rightForearm: [-64, -8, 0], leftArm: [-68, -28, 22], leftForearm: [-56, -12, 8], rightLeg: [22, -12, 6], rightShin: [46, 0, 0], leftLeg: [-22, 12, -6], leftShin: [42, 0, 0], weapon: W([14, 8, 22]), leftWeapon: SH([0.05, 0.06, 0.12], [6, -56, 10], [1.14, 1.18, 1.14]) },
      { f: 6, ease: "snapOut", root: R([0.06, -0.18, -0.12], [6, -14, -5], [1.10, 0.89, 1.10]), head: [-8, 14, 3], body: [14, -26, -6], rightArm: [-52, 22, -20], rightForearm: [-76, -6, 4], leftArm: [-88, -38, 28], leftForearm: [-64, -18, 12], rightLeg: [34, -16, 8], rightShin: [66, 0, 0], leftLeg: [-32, 16, -8], leftShin: [60, 0, 0], weapon: W([-18, 18, 52]), leftWeapon: SH([0.06, 0.07, 0.16], [8, -70, 12], [1.20, 1.24, 1.20]) },
      { f: 9, ease: "easeOutBack", root: R([0.06, -0.20, -0.14], [6, -16, -5], [1.12, 0.87, 1.12]), head: [-10, 16, 3], body: [16, -28, -6], rightArm: [-64, 26, -24], rightForearm: [-78, -6, 4], leftArm: [-92, -40, 30], leftForearm: [-66, -20, 12], rightLeg: [36, -18, 8], rightShin: [70, 0, 0], leftLeg: [-34, 18, -8], leftShin: [64, 0, 0], weapon: W([-20, 20, 58]), leftWeapon: SH([0.06, 0.08, 0.16], [8, -72, 12], [1.22, 1.26, 1.22]) },
      { f: 12, ease: "easeInOutCubic", root: R([0.06, -0.18, -0.14], [6, -16, -5], [1.10, 0.89, 1.10]), head: [-10, 16, 3], body: [15, -28, -6], rightArm: [-66, 28, -24], rightForearm: [-76, -6, 4], leftArm: [-90, -40, 30], leftForearm: [-66, -20, 12], rightLeg: [36, -18, 8], rightShin: [68, 0, 0], leftLeg: [-34, 18, -8], leftShin: [62, 0, 0], weapon: W([-18, 20, 56]), leftWeapon: SH([0.06, 0.08, 0.16], [8, -72, 12], [1.22, 1.26, 1.22]) },
      { f: 15, ease: "snapOut", root: R([0.08, -0.24, -0.26], [10, -20, -7], [1.16, 0.83, 1.16]), head: [-6, 18, 4], body: [22, -32, -8], rightArm: [-58, 24, -22], rightForearm: [-84, -8, 4], leftArm: [-96, -42, 32], leftForearm: [-72, -22, 14], rightLeg: [42, -20, 10], rightShin: [78, 0, 0], leftLeg: [-38, 20, -10], leftShin: [70, 0, 0], weapon: W([-14, 18, 50]), leftWeapon: SH([0.07, 0.09, 0.18], [12, -74, 14], [1.28, 1.32, 1.28]) },
      { f: 18, ease: "easeOutBack", root: R([0.06, -0.20, -0.18], [8, -16, -5], [1.12, 0.88, 1.12]), head: [-10, 16, 3], body: [16, -28, -6], rightArm: [-64, 26, -24], rightForearm: [-78, -6, 4], leftArm: [-92, -40, 30], leftForearm: [-66, -20, 12], rightLeg: [38, -18, 8], rightShin: [72, 0, 0], leftLeg: [-34, 18, -8], leftShin: [64, 0, 0], weapon: W([-18, 20, 56]), leftWeapon: SH([0.06, 0.08, 0.16], [8, -72, 12], [1.22, 1.26, 1.22]) },
      { f: 22, ease: "easeInOutCubic", root: R([0.06, -0.18, -0.15], [6, -15, -5], [1.10, 0.89, 1.10]), head: [-10, 16, 3], body: [15, -26, -6], rightArm: [-66, 26, -24], rightForearm: [-76, -6, 4], leftArm: [-90, -38, 28], leftForearm: [-64, -18, 12], rightLeg: [36, -16, 8], rightShin: [68, 0, 0], leftLeg: [-34, 16, -8], leftShin: [62, 0, 0], weapon: W([-18, 18, 54]), leftWeapon: SH([0.06, 0.08, 0.16], [8, -70, 12], [1.20, 1.24, 1.20]) },
      { f: 26, ease: "easeInOutCubic", root: R([0.05, -0.16, -0.14], [6, -14, -4], [1.08, 0.91, 1.08]), head: [-8, 14, 2], body: [14, -24, -5], rightArm: [-64, 24, -22], rightForearm: [-74, -6, 4], leftArm: [-88, -36, 26], leftForearm: [-62, -18, 10], rightLeg: [34, -16, 8], rightShin: [64, 0, 0], leftLeg: [-32, 16, -8], leftShin: [58, 0, 0], weapon: W([-16, 16, 50]), leftWeapon: SH([0.06, 0.07, 0.14], [8, -68, 10], [1.18, 1.22, 1.18]) },
      { f: 29, ease: "easeOutQuad", root: R([0.04, -0.12, -0.10], [4, -10, -3], [1.05, 0.94, 1.05]), head: [-6, 12, 2], body: [10, -18, -4], rightArm: [-54, 20, -18], rightForearm: [-64, -4, 0], leftArm: [-74, -30, 22], leftForearm: [-54, -14, 8], rightLeg: [28, -12, 6], rightShin: [54, 0, 0], leftLeg: [-26, 12, -6], leftShin: [48, 0, 0], weapon: W([-10, 12, 38]), leftWeapon: SH([0.05, 0.06, 0.12], [6, -56, 8], [1.14, 1.16, 1.14]) },
      { f: 32, ease: "easeOutCubic", root: R([0.02, -0.08, -0.06], [2, -6, -2]), head: [-4, 8, 1], body: [8, -10, -2], rightArm: [-40, 14, -12], rightForearm: [-48, 0, 0], leftArm: [-52, -20, 14], leftForearm: [-42, -10, 4], rightLeg: [20, -8, 4], rightShin: [40, 0, 0], leftLeg: [-18, 8, -4], leftShin: [36, 0, 0], weapon: W([4, 6, 20]), leftWeapon: SH([0.04, 0.04, 0.08], [4, -40, 6], [1.08, 1.10, 1.08]) },
      { f: 35, ease: "easeOutCubic", root: R([0.01, -0.04, -0.02], [1, -3, 0]), head: [-2, 4, 0], body: [4, -4, 0], rightArm: [-24, 8, -6], rightForearm: [-32, 0, 0], leftArm: [-30, -10, 8], leftForearm: [-28, -4, 0], rightLeg: [12, -4, 2], rightShin: [24, 0, 0], leftLeg: [-10, 4, -2], leftShin: [22, 0, 0], weapon: W([10, 0, 8]), leftWeapon: SH([0.02, 0.02, 0.04], [2, -22, 2], [1.04, 1.04, 1.04]) },
      { f: 37, ease: "easeOutQuad", root: R([0, -0.02, 0]), head: [-1, 2, 0], body: [2, -2, 0], rightArm: [-14, 4, -2], rightForearm: [-18, 0, 0], leftArm: [-16, -4, 4], leftForearm: [-16, 0, 0], rightLeg: [6, -2, 0], rightShin: [12, 0, 0], leftLeg: [-5, 2, 0], leftShin: [12, 0, 0], weapon: W([6, 0, 4]), leftWeapon: SH([0.01, 0.01, 0.02], [1, -10, 1], [1.01, 1.01, 1.01]) },
      { f: 39, ease: "easeOutQuad", root: R([0, -0.01, 0]), head: [0, 1, 0], body: [1, -1, 0], rightArm: [-6, 1, 0], rightForearm: [-8, 0, 0], leftArm: [-8, -2, 2], leftForearm: [-8, 0, 0], rightLeg: [3, 0, 0], rightShin: [6, 0, 0], leftLeg: [-2, 0, 0], leftShin: [6, 0, 0], weapon: W([2, 0, 2]), leftWeapon: SH([0, 0, 0.01], [0, -4, 0], [1, 1, 1]) },
      { f: 41, ease: "easeOutQuad", root: R([0, 0, 0]), rightArm: [-2, 0, 0], rightForearm: [-3, 0, 0], leftArm: [-3, 0, 0], leftForearm: [-3, 0, 0], rightShin: [2, 0, 0], leftShin: [2, 0, 0], leftWeapon: SH([0, 0, 0], [0, -1, 0], [1, 1, 1]) },
      { f: 42, ease: "linear", root: R([0, 0, 0]), leftWeapon: SH([0, 0, 0], [0, 0, 0], [1, 1, 1]) },
    ],
  });
}

// 10. warrior_counter — Heavy kite shield brace + explosive counter cleave (40F, 18 KF)
function buildCounter() {
  return overhaul("warrior_counter", {
    hitstop: 8,
    cameraPatch: [
      { rollDelta: -7, fovDelta: -6, ease: "easeInQuad" },
      { rollDelta: 12, fovDelta: -11, shake: 0.36, ease: "snapOut" },
    ],
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [2, -4, 0], body: [6, -10, 0], rightArm: [-16, -6, 8], rightForearm: [-30, 0, 0], leftArm: [-28, -14, 12], leftForearm: [-40, 0, 0], rightLeg: [6, -6, 4], rightShin: [18, 0, 0], leftLeg: [-6, 6, -4], leftShin: [18, 0, 0], weapon: W([10, 0, 4]), leftWeapon: SH([0.02, 0.02, 0.06], [4, -32, 6], [1.08, 1.10, 1.08]) },
      { f: 3, ease: "easeOutExpo", root: R([0.05, -0.14, -0.10], [5, -10, -4], [1.08, 0.90, 1.08]), head: [6, -10, -3], body: [14, -22, -6], rightArm: [-48, 18, -16], rightForearm: [-68, -6, 4], leftArm: [-78, -32, 24], leftForearm: [-62, -16, 10], rightLeg: [24, -12, 6], rightShin: [54, 0, 0], leftLeg: [-24, 12, -6], leftShin: [48, 0, 0], weapon: W([-10, 14, 38]), leftWeapon: SH([0.06, 0.07, 0.14], [8, -66, 10], [1.18, 1.22, 1.18]) },
      { f: 6, ease: "snapOut", root: R([0.07, -0.20, -0.18], [8, -16, -6], [1.12, 0.87, 1.12]), head: [10, -16, -5], body: [18, -34, -8], rightArm: [-74, 24, -22], rightForearm: [-78, -8, 4], leftArm: [-94, -40, 30], leftForearm: [-68, -20, 12], rightLeg: [34, -16, 8], rightShin: [68, 0, 0], leftLeg: [-32, 16, -8], leftShin: [62, 0, 0], weapon: W([-16, 18, 54]), leftWeapon: SH([0.07, 0.08, 0.16], [10, -72, 12], [1.22, 1.26, 1.22]) },
      { f: 9, ease: "snapOut", root: R([0.10, -0.26, -0.32], [12, -22, -8], [1.18, 0.80, 1.18]), head: [14, -22, -6], body: [24, -42, -10], rightArm: [-68, 20, -18], rightForearm: [-86, -10, 4], leftArm: [-98, -42, 32], leftForearm: [-74, -22, 14], rightLeg: [42, -18, 10], rightShin: [82, 0, 0], leftLeg: [-38, 18, -10], leftShin: [74, 0, 0], weapon: W([-8, 12, 46]), leftWeapon: SH([0.08, 0.09, 0.18], [14, -76, 14], [1.28, 1.32, 1.28]) },
      { f: 11, ease: "easeOutBack", root: R([0.09, -0.24, -0.28], [10, -20, -8], [1.15, 0.83, 1.15]), head: [14, -22, -6], body: [22, -40, -10], rightArm: [-52, 8, -4], rightForearm: [-82, -10, 4], leftArm: [-92, -38, 28], leftForearm: [-70, -20, 12], rightLeg: [40, -18, 10], rightShin: [78, 0, 0], leftLeg: [-36, 18, -10], leftShin: [70, 0, 0], weapon: W([6, 4, 42]), leftWeapon: SH([0.07, 0.08, 0.16], [10, -70, 12], [1.24, 1.28, 1.24]) },
      { f: 14, ease: "easeInBack", root: R([0.10, -0.22, -0.26], [8, -24, -8], [1.14, 0.84, 1.14]), head: [14, -28, -8], body: [22, -52, -12], rightArm: [-102, -26, 30], rightForearm: [-82, -12, 6], leftArm: [-64, 12, -12], leftForearm: [-64, 4, -4], rightLeg: [38, -20, 10], rightShin: [76, 0, 0], leftLeg: [-34, 20, -10], leftShin: [68, 0, 0], weapon: W([-22, -10, 34]), leftWeapon: SH([0.04, 0.04, 0.08], [4, -36, 6], [1.16, 1.18, 1.16]) },
      { f: 17, ease: "easeInExpo", root: R([0.12, -0.20, -0.22], [6, -28, -10], [1.16, 0.82, 1.16]), head: [16, -34, -10], body: [24, -66, -14], rightArm: [-152, -40, 44], rightForearm: [-76, -14, 6], leftArm: [-36, 38, -42], leftForearm: [-52, 12, -8], rightLeg: [36, -22, 10], rightShin: [74, 0, 0], leftLeg: [-32, 22, -10], leftShin: [66, 0, 0], weapon: W([-42, -16, 36], [1.20, 1.48, 1.20]), leftWeapon: SH([0.02, 0.02, 0.04], [0, -18, 0], [1.10, 1.12, 1.10]) },
      { f: 19, ease: "snapOut", root: R([0.04, -0.02, 0.22], [4, -2, 0], [0.96, 1.06, 0.96]), head: [-2, 4, 2], body: [12, 4, 2], rightArm: [-112, 8, -8], rightForearm: [-42, 0, 0], leftArm: [-10, 42, -48], leftForearm: [-48, 10, -6], rightLeg: [-14, 4, -4], rightShin: [52, 0, 0], leftLeg: [18, -4, 4], leftShin: [46, 0, 0], weapon: W([28, -14, -10], [1.34, 1.82, 1.34]), leftWeapon: SH([0.02, 0.02, 0.04], [0, -14, 0], [1.08, 1.10, 1.08]) },
      { f: 21, ease: "snapOut", root: R([-0.04, 0.06, 0.68], [8, 16, 6], [0.94, 1.08, 0.94]), head: [-8, 24, 7], body: [22, 48, 12], rightArm: [-54, 44, -46], rightForearm: [-26, 8, -4], leftArm: [34, -22, 34], leftForearm: [-48, -8, 6], rightLeg: [-40, 16, -8], rightShin: [68, 0, 0], leftLeg: [42, -16, 8], leftShin: [58, 0, 0], weapon: W([82, -24, -38], [1.42, 2.00, 1.42]), leftWeapon: SH([0.02, 0.02, 0.04], [0, -12, 0], [1.08, 1.10, 1.08]) },
      { f: 23, ease: "easeOutBack", root: R([-0.08, -0.14, 0.88], [12, 24, 8], [1.14, 0.84, 1.14]), head: [-10, 32, 10], body: [28, 66, 15], rightArm: [-36, 58, -58], rightForearm: [-28, 10, -6], leftArm: [48, -32, 46], leftForearm: [-54, -10, 6], rightLeg: [-48, 20, -8], rightShin: [80, 0, 0], leftLeg: [48, -20, 8], leftShin: [68, 0, 0], weapon: W([94, -30, -44], [1.42, 2.00, 1.42]), leftWeapon: SH([0.02, 0.02, 0.04], [0, -12, 0], [1.08, 1.10, 1.08]) },
      { f: 25, ease: "easeOutQuad", root: R([-0.09, -0.18, 0.92], [12, 26, 9], [1.16, 0.83, 1.16]), head: [-10, 34, 10], body: [30, 70, 16], rightArm: [-32, 62, -62], rightForearm: [-32, 10, -6], leftArm: [52, -34, 48], leftForearm: [-56, -10, 6], rightLeg: [-50, 20, -8], rightShin: [82, 0, 0], leftLeg: [50, -20, 8], leftShin: [70, 0, 0], weapon: W([98, -32, -46], [1.32, 1.78, 1.32]), leftWeapon: SH([0.02, 0.02, 0.04], [0, -12, 0], [1.06, 1.08, 1.06]) },
      { f: 27, ease: "easeOutQuad", root: R([-0.08, -0.14, 0.86], [10, 22, 7], [1.10, 0.89, 1.10]), head: [-8, 30, 8], body: [26, 62, 14], rightArm: [-38, 56, -56], rightForearm: [-36, 8, -4], leftArm: [46, -30, 42], leftForearm: [-52, -8, 4], rightLeg: [-46, 18, -8], rightShin: [76, 0, 0], leftLeg: [46, -18, 8], leftShin: [64, 0, 0], weapon: W([88, -28, -40], [1.14, 1.34, 1.14]), leftWeapon: SH([0.02, 0.02, 0.04], [0, -12, 0], [1.05, 1.06, 1.05]) },
      { f: 30, ease: "easeOutCubic", root: R([-0.05, -0.10, 0.66], [6, 14, 4], [1.05, 0.94, 1.05]), head: [-4, 20, 5], body: [18, 42, 10], rightArm: [-44, 38, -38], rightForearm: [-44, 6, 0], leftArm: [28, -18, 26], leftForearm: [-46, -6, 0], rightLeg: [-34, 12, -6], rightShin: [60, 0, 0], leftLeg: [34, -12, 6], leftShin: [52, 0, 0], weapon: W([62, -18, -26]), leftWeapon: SH([0.02, 0.02, 0.04], [0, -10, 0], [1.04, 1.04, 1.04]) },
      { f: 33, ease: "easeInOutCubic", root: R([-0.02, -0.05, 0.38], [3, 8, 2]), head: [0, 10, 2], body: [10, 22, 4], rightArm: [-36, 20, -18], rightForearm: [-40, 2, 0], leftArm: [6, -6, 10], leftForearm: [-36, -2, 0], rightLeg: [-20, 6, -4], rightShin: [40, 0, 0], leftLeg: [20, -6, 4], leftShin: [34, 0, 0], weapon: W([34, -10, -12]), leftWeapon: SH([0.01, 0.01, 0.02], [0, -6, 0], [1.02, 1.02, 1.02]) },
      { f: 36, ease: "easeOutCubic", root: R([0, -0.02, 0.16], [1, 3, 0]), head: [2, 4, 0], body: [4, 8, 2], rightArm: [-22, 8, -6], rightForearm: [-26, 0, 0], leftArm: [-8, -2, 4], leftForearm: [-22, 0, 0], rightLeg: [-10, 3, 0], rightShin: [22, 0, 0], leftLeg: [10, -3, 0], leftShin: [18, 0, 0], weapon: W([16, -4, -4]), leftWeapon: SH([0, 0, 0.01], [0, -3, 0], [1, 1, 1]) },
      { f: 38, ease: "easeOutQuad", root: R([0, -0.01, 0.05]), head: [1, 1, 0], body: [2, 3, 0], rightArm: [-10, 3, -2], rightForearm: [-12, 0, 0], leftArm: [-4, 0, 2], leftForearm: [-10, 0, 0], rightLeg: [-4, 1, 0], rightShin: [10, 0, 0], leftLeg: [4, -1, 0], leftShin: [8, 0, 0], weapon: W([6, -2, -2]), leftWeapon: SH([0, 0, 0], [0, -1, 0], [1, 1, 1]) },
      { f: 39, ease: "easeOutQuad", root: R([0, 0, 0.01]), head: [0, 0, 0], body: [1, 1, 0], rightArm: [-3, 1, 0], rightForearm: [-4, 0, 0], leftArm: [-1, 0, 0], leftForearm: [-3, 0, 0], rightLeg: [-1, 0, 0], rightShin: [3, 0, 0], leftLeg: [1, 0, 0], leftShin: [3, 0, 0], weapon: W([2, 0, 0]), leftWeapon: SH([0, 0, 0], [0, 0, 0], [1, 1, 1]) },
      { f: 40, ease: "linear", root: R([0, 0, 0]), leftWeapon: SH([0, 0, 0], [0, 0, 0], [1, 1, 1]) },
    ],
  });
}

// 11. warrior_slam — Thunderous high-arc battleaxe leap & earth-cratering slam (48F, 18 KF)
function buildSlam() {
  return overhaul("warrior_slam", {
    hitstop: 8,
    cameraPatch: [
      { rollDelta: -5, fovDelta: 6, ease: "easeInQuad" },
      { rollDelta: 13, fovDelta: -12, shake: 0.46, ease: "snapOut" },
    ],
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [4, 0, 0], body: [8, 0, 0], rightArm: [-16, -6, 8], rightForearm: [-30, 0, 0], leftArm: [-14, 6, -8], leftForearm: [-32, 0, 0], rightLeg: [-6, 0, 4], rightShin: [18, 0, 0], leftLeg: [-6, 0, -4], leftShin: [18, 0, 0], weapon: W([10, 0, 0]) },
      { f: 3, ease: "easeInBack", root: R([0, -0.14, -0.08], [6, 0, 0], [1.10, 0.88, 1.10]), head: [10, 0, 0], body: [18, 0, 0], rightArm: [18, -10, 14], rightForearm: [-58, -6, 0], leftArm: [14, 10, -14], leftForearm: [-60, 6, 0], rightLeg: [-28, 0, 6], rightShin: [58, 0, 0], leftLeg: [-26, 0, -6], leftShin: [54, 0, 0], weapon: W([18, 0, 0]) },
      { f: 6, ease: "easeInQuart", root: R([0, -0.24, -0.16], [10, 0, 0], [1.16, 0.82, 1.16]), head: [16, 0, 0], body: [28, 0, 0], rightArm: [34, -14, 18], rightForearm: [-74, -8, 4], leftArm: [30, 14, -18], leftForearm: [-76, 8, -4], rightLeg: [-44, 0, 6], rightShin: [82, 0, 0], leftLeg: [-42, 0, -6], leftShin: [78, 0, 0], weapon: W([26, 0, 0]) },
      { f: 9, ease: "easeInBack", root: R([0, -0.28, -0.20], [12, 0, 0], [1.18, 0.80, 1.18]), head: [18, 0, 0], body: [32, 0, 0], rightArm: [42, -14, 20], rightForearm: [-82, -8, 4], leftArm: [38, 14, -20], leftForearm: [-84, 8, -4], rightLeg: [-48, 0, 8], rightShin: [88, 0, 0], leftLeg: [-46, 0, -8], leftShin: [84, 0, 0], weapon: W([30, 0, 0]) },
      { f: 11, ease: "easeOutExpo", root: R([0, 0.42, 0.08], [-10, 0, 0], [0.90, 1.16, 0.90]), head: [-16, 0, 0], body: [-18, 0, 0], rightArm: [-138, -14, 16], rightForearm: [-72, -6, 0], leftArm: [-132, 14, -16], leftForearm: [-74, 6, 0], rightLeg: [-28, 0, 6], rightShin: [72, 0, 0], leftLeg: [18, 0, -6], leftShin: [56, 0, 0], weapon: W([-28, 0, 0], [1.15, 1.35, 1.15]) },
      { f: 14, ease: "easeOutCubic", root: R([0, 1.24, 0.34], [-18, 0, 0], [0.89, 1.17, 0.89]), head: [-24, 0, 0], body: [-26, 0, 0], rightArm: [-170, -14, 16], rightForearm: [-70, -6, 0], leftArm: [-164, 14, -16], leftForearm: [-72, 6, 0], rightLeg: [-42, 0, 6], rightShin: [82, 0, 0], leftLeg: [28, 0, -6], leftShin: [64, 0, 0], weapon: W([-46, 0, 0], [1.26, 1.62, 1.26]) },
      { f: 18, ease: "easeInBack", root: R([0, 1.66, 0.56], [-22, 0, 0], [0.88, 1.18, 0.88]), head: [-28, 0, 0], body: [-30, 0, 0], rightArm: [-178, -14, 16], rightForearm: [-68, -6, 0], leftArm: [-172, 14, -16], leftForearm: [-70, 6, 0], rightLeg: [-46, 0, 6], rightShin: [86, 0, 0], leftLeg: [34, 0, -6], leftShin: [68, 0, 0], weapon: W([-54, 0, 0], [1.36, 1.86, 1.36]) },
      { f: 21, ease: "easeInExpo", root: R([0, 1.36, 0.82], [-8, 0, 0], [0.90, 1.16, 0.90]), head: [-10, 0, 0], body: [-6, 0, 0], rightArm: [-156, -8, 10], rightForearm: [-48, -4, 0], leftArm: [-150, 8, -10], leftForearm: [-52, 4, 0], rightLeg: [-36, 0, 4], rightShin: [74, 0, 0], leftLeg: [24, 0, -4], leftShin: [60, 0, 0], weapon: W([-18, 0, 0], [1.44, 2.02, 1.44]) },
      { f: 23, ease: "snapOut", root: R([0, 0.42, 1.08], [10, 0, 0], [0.96, 1.06, 0.96]), head: [14, 0, 0], body: [28, 0, 0], rightArm: [-78, 4, -4], rightForearm: [-28, 0, 0], leftArm: [-74, -4, 4], leftForearm: [-32, 0, 0], rightLeg: [-44, 0, -4], rightShin: [78, 0, 0], leftLeg: [36, 0, 4], leftShin: [70, 0, 0], weapon: W([64, 0, 0], [1.50, 2.15, 1.50]) },
      { f: 25, ease: "snapOut", root: R([0, -0.32, 1.25], [18, 0, 0], [1.24, 0.75, 1.24]), head: [30, 0, 0], body: [54, 0, 0], rightArm: [-22, 8, -8], rightForearm: [-28, 4, -4], leftArm: [-20, -8, 8], leftForearm: [-32, -4, 4], rightLeg: [-54, 0, -4], rightShin: [98, 0, 0], leftLeg: [48, 0, 4], leftShin: [88, 0, 0], weapon: W([96, 0, 0], [1.50, 2.15, 1.50]) },
      { f: 28, ease: "easeOutBack", root: R([0, -0.36, 1.30], [20, 0, 0], [1.26, 0.74, 1.26]), head: [34, 0, 0], body: [58, 0, 0], rightArm: [-16, 10, -10], rightForearm: [-32, 4, -4], leftArm: [-14, -10, 10], leftForearm: [-36, -4, 4], rightLeg: [-56, 0, -4], rightShin: [100, 0, 0], leftLeg: [50, 0, 4], leftShin: [90, 0, 0], weapon: W([102, 0, 0], [1.50, 2.15, 1.50]) },
      { f: 31, ease: "easeOutQuad", root: R([0, -0.30, 1.26], [16, 0, 0], [1.16, 0.82, 1.16]), head: [28, 0, 0], body: [50, 0, 0], rightArm: [-22, 8, -8], rightForearm: [-36, 4, 0], leftArm: [-20, -8, 8], leftForearm: [-40, -4, 0], rightLeg: [-52, 0, -4], rightShin: [92, 0, 0], leftLeg: [46, 0, 4], leftShin: [84, 0, 0], weapon: W([94, 0, 0], [1.30, 1.72, 1.30]) },
      { f: 34, ease: "easeOutCubic", root: R([0, -0.24, 1.14], [12, 2, 0], [1.10, 0.88, 1.10]), head: [22, 2, 0], body: [42, 4, 0], rightArm: [-30, 8, -8], rightForearm: [-44, 2, 0], leftArm: [-26, -6, 6], leftForearm: [-46, -2, 0], rightLeg: [-44, 2, -2], rightShin: [80, 0, 0], leftLeg: [40, -2, 2], leftShin: [72, 0, 0], weapon: W([80, -2, -2], [1.10, 1.26, 1.10]) },
      { f: 38, ease: "easeInOutCubic", root: R([0, -0.14, 0.82], [6, 4, 0], [1.04, 0.95, 1.04]), head: [12, 6, 0], body: [24, 10, 2], rightArm: [-40, 12, -8], rightForearm: [-50, 0, 0], leftArm: [-22, -6, 6], leftForearm: [-44, 0, 0], rightLeg: [-30, 4, -2], rightShin: [58, 0, 0], leftLeg: [26, -4, 2], leftShin: [50, 0, 0], weapon: W([48, -6, -6]) },
      { f: 41, ease: "easeOutCubic", root: R([0, -0.06, 0.44], [3, 2, 0]), head: [6, 4, 0], body: [12, 8, 1], rightArm: [-30, 10, -6], rightForearm: [-38, 0, 0], leftArm: [-14, -4, 4], leftForearm: [-32, 0, 0], rightLeg: [-16, 2, 0], rightShin: [34, 0, 0], leftLeg: [14, -2, 0], leftShin: [30, 0, 0], weapon: W([24, -4, -4]) },
      { f: 44, ease: "easeOutQuad", root: R([0, -0.02, 0.16]), head: [3, 2, 0], body: [5, 4, 0], rightArm: [-16, 4, -2], rightForearm: [-20, 0, 0], leftArm: [-8, -2, 2], leftForearm: [-16, 0, 0], rightLeg: [-8, 1, 0], rightShin: [16, 0, 0], leftLeg: [7, -1, 0], leftShin: [14, 0, 0], weapon: W([10, -2, -2]) },
      { f: 46, ease: "easeOutQuad", root: R([0, 0, 0.04]), head: [1, 0, 0], body: [2, 1, 0], rightArm: [-6, 1, 0], rightForearm: [-8, 0, 0], leftArm: [-3, 0, 0], leftForearm: [-6, 0, 0], rightLeg: [-3, 0, 0], rightShin: [6, 0, 0], leftLeg: [3, 0, 0], leftShin: [6, 0, 0], weapon: W([3, 0, 0]) },
      { f: 48, ease: "linear", root: R([0, 0, 0]) },
    ],
  });
}

// 12. warrior_cleave — 220° horizontal lumberjack battleaxe cleave (36F, 17 KF)
function buildCleave() {
  return overhaul("warrior_cleave", {
    hitstop: 8,
    cameraPatch: { rollDelta: -12, fovDelta: -10, shake: 0.34, ease: "snapOut" },
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [4, -6, 0], body: [6, -12, 0], rightArm: [-18, -12, 14], rightForearm: [-32, 0, 0], leftArm: [-16, 12, -12], leftForearm: [-34, 0, 0], rightLeg: [6, -6, 4], rightShin: [18, 0, 0], leftLeg: [-6, 6, -4], leftShin: [16, 0, 0], weapon: W([10, 0, 8]) },
      { f: 2, ease: "easeInBack", root: R([0.06, -0.10, -0.10], [4, -14, -5], [1.07, 0.91, 1.07]), head: [10, -22, -6], body: [14, -36, -8], rightArm: [12, -38, 42], rightForearm: [-52, -10, 4], leftArm: [-40, 28, -22], leftForearm: [-64, 10, -4], rightLeg: [20, -12, 6], rightShin: [44, 0, 0], leftLeg: [-18, 12, -6], leftShin: [38, 0, 0], weapon: W([22, -12, 28]) },
      { f: 5, ease: "easeInQuart", root: R([0.12, -0.18, -0.18], [8, -24, -8], [1.12, 0.86, 1.12]), head: [14, -34, -9], body: [20, -58, -14], rightArm: [28, -56, 60], rightForearm: [-62, -14, 6], leftArm: [-58, 44, -34], leftForearm: [-76, 14, -6], rightLeg: [32, -18, 10], rightShin: [64, 0, 0], leftLeg: [-28, 18, -10], leftShin: [56, 0, 0], weapon: W([34, -20, 44], [1.14, 1.32, 1.14]) },
      { f: 8, ease: "easeInBack", root: R([0.15, -0.22, -0.24], [10, -30, -10], [1.16, 0.83, 1.16]), head: [16, -40, -11], body: [24, -72, -16], rightArm: [34, -64, 70], rightForearm: [-66, -14, 6], leftArm: [-68, 52, -40], leftForearm: [-82, 14, -6], rightLeg: [38, -22, 10], rightShin: [74, 0, 0], leftLeg: [-34, 22, -10], leftShin: [64, 0, 0], weapon: W([40, -24, 54], [1.22, 1.52, 1.22]) },
      { f: 11, ease: "easeInExpo", root: R([0.16, -0.24, -0.26], [10, -34, -10], [1.18, 0.81, 1.18]), head: [18, -42, -12], body: [24, -76, -16], rightArm: [36, -66, 72], rightForearm: [-68, -14, 6], leftArm: [-72, 54, -42], leftForearm: [-84, 14, -6], rightLeg: [40, -24, 10], rightShin: [76, 0, 0], leftLeg: [-36, 24, -10], leftShin: [66, 0, 0], weapon: W([44, -26, 58], [1.28, 1.66, 1.28]) },
      { f: 13, ease: "snapOut", root: R([0.04, -0.06, 0.14], [4, -4, -2], [0.98, 1.03, 0.98]), head: [0, -6, -2], body: [12, -10, -2], rightArm: [-48, -8, 8], rightForearm: [-36, -4, 0], leftArm: [-24, 12, -6], leftForearm: [-52, 4, 0], rightLeg: [-10, 2, -2], rightShin: [50, 0, 0], leftLeg: [14, -2, 2], leftShin: [44, 0, 0], weapon: W([64, -18, 6], [1.38, 1.90, 1.38]) },
      { f: 15, ease: "snapOut", root: R([-0.08, 0.04, 0.58], [4, 18, 6], [0.94, 1.08, 0.94]), head: [-8, 24, 7], body: [12, 48, 12], rightArm: [-88, 52, -58], rightForearm: [-24, 8, -4], leftArm: [34, -24, 34], leftForearm: [-48, -8, 4], rightLeg: [-36, 16, -8], rightShin: [60, 0, 0], leftLeg: [38, -16, 8], leftShin: [52, 0, 0], weapon: W([86, -32, -48], [1.45, 2.05, 1.45]) },
      { f: 17, ease: "easeOutBack", root: R([-0.14, -0.10, 0.78], [6, 28, 8], [1.10, 0.88, 1.10]), head: [-12, 36, 10], body: [14, 74, 16], rightArm: [-94, 72, -76], rightForearm: [-26, 10, -6], leftArm: [52, -36, 48], leftForearm: [-54, -10, 6], rightLeg: [-46, 20, -10], rightShin: [74, 0, 0], leftLeg: [48, -20, 10], leftShin: [64, 0, 0], weapon: W([92, -38, -56], [1.45, 2.05, 1.45]) },
      { f: 19, ease: "easeOutQuad", root: R([-0.16, -0.14, 0.82], [6, 30, 9], [1.14, 0.85, 1.14]), head: [-12, 38, 11], body: [16, 78, 18], rightArm: [-96, 76, -80], rightForearm: [-30, 12, -6], leftArm: [56, -38, 52], leftForearm: [-56, -12, 6], rightLeg: [-48, 22, -10], rightShin: [78, 0, 0], leftLeg: [50, -22, 10], leftShin: [66, 0, 0], weapon: W([96, -40, -60], [1.38, 1.88, 1.38]) },
      { f: 21, ease: "easeOutQuad", root: R([-0.14, -0.12, 0.78], [5, 26, 8], [1.10, 0.89, 1.10]), head: [-10, 34, 9], body: [14, 72, 16], rightArm: [-92, 72, -74], rightForearm: [-34, 10, -4], leftArm: [50, -34, 46], leftForearm: [-52, -10, 4], rightLeg: [-46, 20, -8], rightShin: [74, 0, 0], leftLeg: [48, -20, 8], leftShin: [62, 0, 0], weapon: W([90, -36, -54], [1.22, 1.52, 1.22]) },
      { f: 23, ease: "easeOutCubic", root: R([-0.10, -0.10, 0.68], [4, 20, 6], [1.06, 0.93, 1.06]), head: [-8, 28, 7], body: [12, 58, 12], rightArm: [-84, 58, -60], rightForearm: [-40, 8, -4], leftArm: [40, -26, 36], leftForearm: [-48, -8, 4], rightLeg: [-40, 16, -8], rightShin: [66, 0, 0], leftLeg: [40, -16, 8], leftShin: [56, 0, 0], weapon: W([76, -28, -42], [1.08, 1.20, 1.08]) },
      { f: 26, ease: "easeInOutCubic", root: R([-0.06, -0.07, 0.48], [3, 12, 4]), head: [-4, 18, 4], body: [10, 36, 8], rightArm: [-64, 38, -38], rightForearm: [-44, 4, 0], leftArm: [20, -14, 20], leftForearm: [-42, -4, 0], rightLeg: [-28, 10, -4], rightShin: [50, 0, 0], leftLeg: [28, -10, 4], leftShin: [44, 0, 0], weapon: W([48, -16, -24]) },
      { f: 29, ease: "easeOutCubic", root: R([-0.03, -0.04, 0.26], [2, 6, 2]), head: [0, 10, 2], body: [6, 18, 4], rightArm: [-40, 18, -18], rightForearm: [-36, 0, 0], leftArm: [4, -6, 8], leftForearm: [-32, 0, 0], rightLeg: [-16, 6, -2], rightShin: [32, 0, 0], leftLeg: [16, -6, 2], leftShin: [28, 0, 0], weapon: W([26, -8, -12]) },
      { f: 31, ease: "easeOutQuad", root: R([-0.01, -0.02, 0.12], [1, 2, 0]), head: [2, 4, 0], body: [4, 8, 2], rightArm: [-22, 8, -6], rightForearm: [-24, 0, 0], leftArm: [-6, -2, 4], leftForearm: [-20, 0, 0], rightLeg: [-8, 2, 0], rightShin: [18, 0, 0], leftLeg: [8, -2, 0], leftShin: [16, 0, 0], weapon: W([12, -4, -4]) },
      { f: 33, ease: "easeOutQuad", root: R([0, -0.01, 0.04]), head: [1, 2, 0], body: [2, 3, 0], rightArm: [-10, 3, -2], rightForearm: [-12, 0, 0], leftArm: [-3, 0, 2], leftForearm: [-10, 0, 0], rightLeg: [-4, 1, 0], rightShin: [8, 0, 0], leftLeg: [4, -1, 0], leftShin: [8, 0, 0], weapon: W([4, -1, -2]) },
      { f: 35, ease: "easeOutQuad", root: R([0, 0, 0.01]), head: [0, 0, 0], body: [1, 1, 0], rightArm: [-3, 1, 0], rightForearm: [-4, 0, 0], leftArm: [-1, 0, 0], leftForearm: [-3, 0, 0], rightLeg: [-1, 0, 0], rightShin: [3, 0, 0], leftLeg: [1, 0, 0], leftShin: [3, 0, 0], weapon: W([1, 0, 0]) },
      { f: 36, ease: "linear", root: R([0, 0, 0]) },
    ],
  });
}

// 13. warrior_charge — Monster Hunter Shoulder Tackle -> Driving Bull-Charge Thrust (38F, 18 KF)
function buildCharge() {
  return overhaul("warrior_charge", {
    hitstop: 7,
    cameraPatch: { rollDelta: -10, fovDelta: 11, shake: 0.28, ease: "easeOutExpo" },
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [4, -4, 0], body: [10, -8, 0], rightArm: [-16, -8, 10], rightForearm: [-32, 0, 0], leftArm: [-24, -14, 12], leftForearm: [-44, 0, 0], rightLeg: [-10, -4, 4], rightShin: [24, 0, 0], leftLeg: [10, 4, -4], leftShin: [20, 0, 0], weapon: W([12, 0, 4]) },
      { f: 2, ease: "easeInBack", root: R([0, -0.14, -0.16], [8, -10, -4], [1.09, 0.89, 1.09]), head: [12, -12, -4], body: [24, -18, -6], rightArm: [18, -22, 18], rightForearm: [-64, -8, 0], leftArm: [-52, -32, 26], leftForearm: [-82, -12, 6], rightLeg: [-32, -8, 6], rightShin: [64, 0, 0], leftLeg: [28, 8, -6], leftShin: [54, 0, 0], weapon: W([34, -8, 10]) },
      { f: 5, ease: "easeInQuart", root: R([0, -0.24, -0.32], [14, -18, -8], [1.15, 0.83, 1.15]), head: [18, -18, -6], body: [34, -26, -10], rightArm: [34, -30, 24], rightForearm: [-82, -10, 4], leftArm: [-68, -42, 34], leftForearm: [-98, -16, 8], rightLeg: [-48, -10, 6], rightShin: [86, 0, 0], leftLeg: [40, 10, -6], leftShin: [76, 0, 0], weapon: W([52, -12, 14]) },
      { f: 7, ease: "easeInExpo", root: R([0, -0.26, -0.36], [16, -20, -10], [1.18, 0.81, 1.18]), head: [20, -20, -8], body: [38, -28, -12], rightArm: [38, -32, 26], rightForearm: [-88, -10, 4], leftArm: [-72, -46, 38], leftForearm: [-102, -16, 8], rightLeg: [-52, -12, 6], rightShin: [90, 0, 0], leftLeg: [44, 12, -6], leftShin: [80, 0, 0], weapon: W([58, -14, 14]) },
      { f: 9, ease: "snapOut", root: R([0, -0.10, 0.36], [14, -24, -10], [0.94, 1.06, 1.12]), head: [14, -22, -8], body: [38, -28, -12], rightArm: [-72, 4, -6], rightForearm: [-26, 0, 0], leftArm: [-66, -42, 34], leftForearm: [-98, -14, 8], rightLeg: [36, -8, 6], rightShin: [64, 0, 0], leftLeg: [-48, 8, -6], leftShin: [72, 0, 0], weapon: W([88, 0, 0], [1.22, 1.64, 1.22]) },
      { f: 11, ease: "easeOutExpo", root: R([0, -0.06, 1.08], [14, -26, -12], [0.92, 1.06, 1.16]), head: [14, -24, -9], body: [40, -30, -12], rightArm: [-88, 6, -8], rightForearm: [-18, 0, 0], leftArm: [-66, -44, 36], leftForearm: [-100, -14, 8], rightLeg: [-46, -8, 6], rightShin: [74, 0, 0], leftLeg: [46, 8, -6], leftShin: [68, 0, 0], weapon: W([92, 0, 0], [1.30, 1.92, 1.30]) },
      { f: 13, ease: "linear", root: R([0, -0.08, 1.66], [14, -28, -12], [0.93, 1.05, 1.16]), head: [14, -26, -9], body: [42, -30, -12], rightArm: [-92, 6, -8], rightForearm: [-18, 0, 0], leftArm: [-68, -44, 36], leftForearm: [-100, -14, 8], rightLeg: [40, -8, 6], rightShin: [68, 0, 0], leftLeg: [-50, 8, -6], leftShin: [76, 0, 0], weapon: W([94, 0, 0], [1.32, 1.98, 1.32]) },
      { f: 15, ease: "linear", root: R([0, -0.10, 2.18], [14, -28, -12], [0.94, 1.04, 1.15]), head: [14, -26, -9], body: [42, -30, -12], rightArm: [-92, 6, -8], rightForearm: [-18, 0, 0], leftArm: [-68, -44, 36], leftForearm: [-100, -14, 8], rightLeg: [-48, -8, 6], rightShin: [76, 0, 0], leftLeg: [48, 8, -6], leftShin: [70, 0, 0], weapon: W([94, 0, 0], [1.32, 1.98, 1.32]) },
      { f: 18, ease: "snapOut", root: R([0, -0.10, 2.55], [12, -26, -10], [0.96, 1.04, 1.12]), head: [12, -22, -8], body: [38, -24, -10], rightArm: [-94, 12, -14], rightForearm: [-20, 4, -4], leftArm: [-58, -36, 30], leftForearm: [-92, -12, 6], rightLeg: [-52, 8, -6], rightShin: [84, 0, 0], leftLeg: [50, -8, 6], leftShin: [76, 0, 0], weapon: W([92, -8, -10], [1.35, 2.04, 1.35]) },
      { f: 20, ease: "easeOutBack", root: R([-0.06, -0.16, 2.58], [6, 18, 8], [1.10, 0.89, 1.10]), head: [-8, 22, 6], body: [18, 44, 10], rightArm: [-122, 48, -44], rightForearm: [-30, 8, -4], leftArm: [34, -24, 34], leftForearm: [-52, -8, 4], rightLeg: [-50, 14, -8], rightShin: [86, 0, 0], leftLeg: [48, -14, 8], leftShin: [76, 0, 0], weapon: W([62, -24, -36], [1.28, 1.72, 1.28]) },
      { f: 22, ease: "easeOutQuad", root: R([-0.08, -0.18, 2.50], [4, 22, 8], [1.12, 0.88, 1.12]), head: [-10, 26, 7], body: [16, 50, 12], rightArm: [-130, 54, -48], rightForearm: [-36, 10, -4], leftArm: [40, -28, 38], leftForearm: [-54, -10, 4], rightLeg: [-48, 16, -8], rightShin: [84, 0, 0], leftLeg: [46, -16, 8], leftShin: [74, 0, 0], weapon: W([56, -26, -40], [1.14, 1.34, 1.14]) },
      { f: 24, ease: "easeOutQuad", root: R([-0.06, -0.14, 2.26], [4, 18, 6], [1.08, 0.92, 1.08]), head: [-8, 22, 6], body: [14, 42, 10], rightArm: [-118, 46, -40], rightForearm: [-42, 8, 0], leftArm: [32, -22, 30], leftForearm: [-48, -8, 0], rightLeg: [-42, 14, -6], rightShin: [74, 0, 0], leftLeg: [40, -14, 6], leftShin: [64, 0, 0], weapon: W([46, -20, -30]) },
      { f: 27, ease: "easeOutCubic", root: R([-0.04, -0.10, 1.72], [2, 12, 4]), head: [-4, 14, 4], body: [10, 28, 6], rightArm: [-88, 30, -26], rightForearm: [-44, 4, 0], leftArm: [14, -12, 16], leftForearm: [-42, -4, 0], rightLeg: [-30, 10, -4], rightShin: [56, 0, 0], leftLeg: [30, -10, 4], leftShin: [48, 0, 0], weapon: W([30, -12, -18]) },
      { f: 30, ease: "easeInOutCubic", root: R([-0.02, -0.06, 1.06], [2, 6, 2]), head: [0, 8, 2], body: [6, 14, 4], rightArm: [-54, 16, -14], rightForearm: [-36, 0, 0], leftArm: [-4, -4, 6], leftForearm: [-32, 0, 0], rightLeg: [-18, 6, -2], rightShin: [38, 0, 0], leftLeg: [18, -6, 2], leftShin: [34, 0, 0], weapon: W([18, -6, -8]) },
      { f: 33, ease: "easeOutCubic", root: R([-0.01, -0.03, 0.46], [1, 3, 0]), head: [2, 4, 0], body: [4, 6, 1], rightArm: [-26, 6, -6], rightForearm: [-24, 0, 0], leftArm: [-8, -2, 4], leftForearm: [-20, 0, 0], rightLeg: [-10, 2, 0], rightShin: [20, 0, 0], leftLeg: [10, -2, 0], leftShin: [18, 0, 0], weapon: W([10, -2, -4]) },
      { f: 35, ease: "easeOutQuad", root: R([0, -0.01, 0.16]), head: [1, 2, 0], body: [2, 2, 0], rightArm: [-12, 2, -2], rightForearm: [-12, 0, 0], leftArm: [-4, 0, 2], leftForearm: [-10, 0, 0], rightLeg: [-4, 1, 0], rightShin: [10, 0, 0], leftLeg: [4, -1, 0], leftShin: [8, 0, 0], weapon: W([4, -1, -2]) },
      { f: 37, ease: "easeOutQuad", root: R([0, 0, 0.03]), head: [0, 0, 0], body: [1, 1, 0], rightArm: [-4, 1, 0], rightForearm: [-4, 0, 0], leftArm: [-1, 0, 0], leftForearm: [-4, 0, 0], rightLeg: [-1, 0, 0], rightShin: [4, 0, 0], leftLeg: [1, 0, 0], leftShin: [4, 0, 0], weapon: W([1, 0, 0]) },
      { f: 38, ease: "linear", root: R([0, 0, 0]) },
    ],
  });
}

// 14. warrior_warcry — Conqueror's Roar: deep fist-clench gather -> skyward roar pulse (44F, 17 KF)
function buildWarcry() {
  return overhaul("warrior_warcry", {
    hitstop: 5,
    cameraPatch: { rollDelta: 8, fovDelta: 10, shake: 0.34, ease: "easeOutCubic" },
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [4, 0, 0], body: [6, 0, 0], rightArm: [-16, -6, 8], rightForearm: [-30, 0, 0], leftArm: [-16, 6, -8], leftForearm: [-30, 0, 0], rightLeg: [-4, -4, 4], rightShin: [16, 0, 0], leftLeg: [-4, 4, -4], leftShin: [16, 0, 0], weapon: W([8, 0, 0]) },
      { f: 3, ease: "easeInBack", root: R([0, -0.10, -0.06], [4, 0, 0], [1.06, 0.92, 1.06]), head: [12, 0, 0], body: [16, 0, 0], rightArm: [-42, 22, -16], rightForearm: [-68, -10, 6], leftArm: [-42, -22, 16], leftForearm: [-72, 10, -6], rightLeg: [-22, -8, 6], rightShin: [48, 0, 0], leftLeg: [-22, 8, -6], leftShin: [48, 0, 0], weapon: W([18, 10, -14]) },
      { f: 6, ease: "easeInQuart", root: R([0, -0.18, -0.10], [8, 0, 0], [1.12, 0.86, 1.12]), head: [18, 0, 0], body: [24, 0, 0], rightArm: [-58, 34, -24], rightForearm: [-90, -14, 8], leftArm: [-58, -34, 24], leftForearm: [-94, 14, -8], rightLeg: [-36, -12, 8], rightShin: [70, 0, 0], leftLeg: [-36, 12, -8], leftShin: [70, 0, 0], weapon: W([26, 14, -22]) },
      { f: 9, ease: "easeInBack", root: R([0, -0.24, -0.12], [10, 0, 0], [1.16, 0.83, 1.16]), head: [22, 0, 0], body: [30, 0, 0], rightArm: [-66, 38, -28], rightForearm: [-98, -16, 10], leftArm: [-66, -38, 28], leftForearm: [-102, 16, -10], rightLeg: [-42, -14, 10], rightShin: [82, 0, 0], leftLeg: [-42, 14, -10], leftShin: [82, 0, 0], weapon: W([30, 16, -26]) },
      { f: 12, ease: "easeInExpo", root: R([0, -0.26, -0.14], [12, 0, 0], [1.18, 0.81, 1.18]), head: [24, 0, 0], body: [32, 0, 0], rightArm: [-68, 40, -30], rightForearm: [-102, -16, 10], leftArm: [-68, -40, 30], leftForearm: [-104, 16, -10], rightLeg: [-44, -14, 10], rightShin: [86, 0, 0], leftLeg: [-44, 14, -10], leftShin: [86, 0, 0], weapon: W([32, 18, -28], [1.12, 1.24, 1.12]) },
      { f: 14, ease: "snapOut", root: R([0, 0.06, 0.04], [-6, 0, 0], [1.02, 1.06, 1.02]), head: [-14, 0, 0], body: [-12, 0, 0], rightArm: [-126, -16, -34], rightForearm: [-48, 0, 0], leftArm: [-112, 18, 38], leftForearm: [-64, 0, 0], rightLeg: [-14, -12, 10], rightShin: [34, 0, 0], leftLeg: [-14, 12, -10], leftShin: [34, 0, 0], weapon: W([-24, -12, -18], [1.26, 1.50, 1.26]) },
      { f: 16, ease: "easeOutElastic", root: R([0, 0.16, 0.12], [-10, 0, 0], [1.08, 1.15, 1.08]), head: [-34, 0, 0], body: [-26, 0, 0], rightArm: [-158, -24, -46], rightForearm: [-34, 6, -4], leftArm: [-140, 28, 52], leftForearm: [-56, -6, 4], rightLeg: [-10, -14, 12], rightShin: [28, 0, 0], leftLeg: [-10, 14, -12], leftShin: [28, 0, 0], weapon: W([-46, -18, -26], [1.36, 1.68, 1.36]) },
      { f: 18, ease: "easeOutBack", root: R([0, 0.12, 0.10], [-8, -4, -3], [1.10, 1.12, 1.10]), head: [-36, -6, -4], body: [-28, -6, -4], rightArm: [-162, -26, -50], rightForearm: [-30, 8, -4], leftArm: [-144, 30, 56], leftForearm: [-52, -8, 4], rightLeg: [-14, -14, 12], rightShin: [36, 0, 0], leftLeg: [-14, 14, -12], leftShin: [36, 0, 0], weapon: W([-50, -20, -28], [1.38, 1.72, 1.38]) },
      { f: 21, ease: "easeOutQuad", root: R([0, 0.14, 0.12], [-9, 4, 3], [1.09, 1.13, 1.09]), head: [-34, 6, 4], body: [-26, 6, 4], rightArm: [-156, -24, -48], rightForearm: [-34, 6, -4], leftArm: [-138, 28, 54], leftForearm: [-56, -6, 4], rightLeg: [-12, -14, 12], rightShin: [34, 0, 0], leftLeg: [-12, 14, -12], leftShin: [34, 0, 0], weapon: W([-46, -18, -26], [1.34, 1.62, 1.34]) },
      { f: 24, ease: "easeOutQuad", root: R([0, 0.08, 0.10], [-6, 0, 0], [1.06, 1.08, 1.06]), head: [-28, 0, 0], body: [-22, 0, 0], rightArm: [-148, -20, -42], rightForearm: [-38, 4, 0], leftArm: [-130, 24, 48], leftForearm: [-58, -4, 0], rightLeg: [-16, -12, 10], rightShin: [38, 0, 0], leftLeg: [-16, 12, -10], leftShin: [38, 0, 0], weapon: W([-38, -14, -22], [1.20, 1.38, 1.20]) },
      { f: 27, ease: "easeOutBack", root: R([0, -0.14, 0.08], [6, 0, 0], [1.10, 0.90, 1.10]), head: [-10, 0, 0], body: [8, 0, 0], rightArm: [-112, -12, -26], rightForearm: [-48, 0, 0], leftArm: [-96, 16, 32], leftForearm: [-60, 0, 0], rightLeg: [-30, -10, 8], rightShin: [60, 0, 0], leftLeg: [-30, 10, -8], leftShin: [60, 0, 0], weapon: W([-16, -6, -10], [1.06, 1.12, 1.06]) },
      { f: 30, ease: "easeOutCubic", root: R([0, -0.10, 0.06], [4, 0, 0], [1.05, 0.94, 1.05]), head: [-4, 0, 0], body: [8, 0, 0], rightArm: [-80, -8, -14], rightForearm: [-46, 0, 0], leftArm: [-68, 10, 20], leftForearm: [-50, 0, 0], rightLeg: [-24, -8, 6], rightShin: [48, 0, 0], leftLeg: [-24, 8, -6], leftShin: [48, 0, 0], weapon: W([0, 0, -4]) },
      { f: 34, ease: "easeInOutCubic", root: R([0, -0.06, 0.03], [2, 0, 0]), head: [0, 0, 0], body: [4, 0, 0], rightArm: [-48, -4, -6], rightForearm: [-36, 0, 0], leftArm: [-40, 6, 10], leftForearm: [-36, 0, 0], rightLeg: [-14, -4, 4], rightShin: [32, 0, 0], leftLeg: [-14, 4, -4], leftShin: [32, 0, 0], weapon: W([6, 0, 0]) },
      { f: 37, ease: "easeOutCubic", root: R([0, -0.03, 0.01]), head: [1, 0, 0], body: [2, 0, 0], rightArm: [-24, -2, -2], rightForearm: [-22, 0, 0], leftArm: [-20, 2, 4], leftForearm: [-22, 0, 0], rightLeg: [-8, -2, 2], rightShin: [18, 0, 0], leftLeg: [-8, 2, -2], leftShin: [18, 0, 0], weapon: W([4, 0, 0]) },
      { f: 40, ease: "easeOutQuad", root: R([0, -0.01, 0]), head: [0, 0, 0], body: [1, 0, 0], rightArm: [-10, 0, 0], rightForearm: [-10, 0, 0], leftArm: [-8, 0, 2], leftForearm: [-10, 0, 0], rightLeg: [-4, 0, 0], rightShin: [8, 0, 0], leftLeg: [-4, 0, 0], leftShin: [8, 0, 0], weapon: W([2, 0, 0]) },
      { f: 42, ease: "easeOutQuad", root: R([0, 0, 0]), rightArm: [-3, 0, 0], rightForearm: [-4, 0, 0], leftArm: [-3, 0, 0], leftForearm: [-4, 0, 0], rightShin: [3, 0, 0], leftShin: [3, 0, 0] },
      { f: 44, ease: "linear", root: R([0, 0, 0]) },
    ],
  });
}

// 15. warrior_dodge — Heavy Armored Sidestep-Slide (重装ステップ) (22F, 15 KF)
function buildDodge() {
  return overhaul("warrior_dodge", {
    cameraPatch: { rollDelta: -11, fovDelta: 6, shake: 0.1, ease: "snapOut" },
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [4, -4, 0], body: [8, -8, 0], rightArm: [-16, -8, 10], rightForearm: [-34, 0, 0], leftArm: [-20, 8, -10], leftForearm: [-38, 0, 0], rightLeg: [-8, -4, 4], rightShin: [22, 0, 0], leftLeg: [8, 4, -4], leftShin: [20, 0, 0], weapon: W([12, 0, 6]) },
      { f: 2, ease: "easeInBack", root: R([-0.14, -0.22, 0.10], [10, -12, 10], [1.12, 0.86, 1.12]), head: [10, -12, 6], body: [24, -18, 12], rightArm: [24, -26, 26], rightForearm: [-74, -8, 4], leftArm: [-52, -32, 26], leftForearm: [-88, -10, 6], rightLeg: [-42, -10, 8], rightShin: [82, 0, 0], leftLeg: [30, 10, -8], leftShin: [68, 0, 0], weapon: W([34, -12, 24]) },
      { f: 3, ease: "snapOut", root: R([-0.42, 0.14, 0.34], [14, -20, 16], [0.92, 1.10, 0.96]), head: [10, -16, 10], body: [28, -24, 16], rightArm: [36, -34, 34], rightForearm: [-82, -10, 4], leftArm: [-62, -38, 30], leftForearm: [-94, -12, 6], rightLeg: [-48, -12, 10], rightShin: [88, 0, 0], leftLeg: [42, 12, -10], leftShin: [74, 0, 0], weapon: W([44, -16, 32]) },
      { f: 5, ease: "easeOutExpo", root: R([-0.82, 0.24, 0.64], [16, -26, 20], [0.90, 1.12, 0.96]), head: [12, -20, 12], body: [32, -30, 18], rightArm: [44, -40, 40], rightForearm: [-88, -12, 6], leftArm: [-68, -42, 34], leftForearm: [-98, -12, 8], rightLeg: [-54, -14, 12], rightShin: [92, 0, 0], leftLeg: [48, 14, -12], leftShin: [78, 0, 0], weapon: W([52, -18, 38]) },
      { f: 7, ease: "easeOutCubic", root: R([-1.06, 0.08, 0.82], [16, -28, 18], [0.98, 1.02, 0.98]), head: [12, -22, 10], body: [34, -32, 16], rightArm: [46, -42, 42], rightForearm: [-88, -12, 6], leftArm: [-68, -42, 34], leftForearm: [-96, -12, 8], rightLeg: [-56, -14, 12], rightShin: [94, 0, 0], leftLeg: [50, 14, -12], leftShin: [80, 0, 0], weapon: W([54, -20, 40]) },
      { f: 8, ease: "snapOut", root: R([-1.14, -0.18, 0.88], [14, -26, 14], [1.14, 0.84, 1.14]), head: [10, -20, 8], body: [30, -28, 14], rightArm: [42, -38, 38], rightForearm: [-84, -10, 4], leftArm: [-64, -38, 30], leftForearm: [-92, -10, 6], rightLeg: [-54, -12, 10], rightShin: [92, 0, 0], leftLeg: [48, 12, -10], leftShin: [78, 0, 0], weapon: W([50, -18, 36]) },
      { f: 10, ease: "easeOutBack", root: R([-1.12, -0.22, 0.86], [12, -22, 10], [1.14, 0.85, 1.14]), head: [8, -18, 6], body: [26, -24, 10], rightArm: [34, -32, 32], rightForearm: [-78, -8, 4], leftArm: [-56, -32, 26], leftForearm: [-84, -8, 4], rightLeg: [-48, -10, 8], rightShin: [84, 0, 0], leftLeg: [42, 10, -8], leftShin: [72, 0, 0], weapon: W([42, -14, 30]) },
      { f: 11, ease: "easeOutQuad", root: R([-1.06, -0.18, 0.80], [10, -18, 8], [1.09, 0.90, 1.09]), head: [6, -14, 4], body: [22, -20, 8], rightArm: [24, -26, 26], rightForearm: [-70, -6, 0], leftArm: [-46, -26, 20], leftForearm: [-74, -6, 0], rightLeg: [-42, -8, 6], rightShin: [74, 0, 0], leftLeg: [36, 8, -6], leftShin: [64, 0, 0], weapon: W([34, -12, 24]) },
      { f: 13, ease: "easeOutCubic", root: R([-0.88, -0.12, 0.64], [6, -14, 6], [1.05, 0.95, 1.05]), head: [4, -10, 3], body: [16, -14, 6], rightArm: [10, -18, 18], rightForearm: [-58, -4, 0], leftArm: [-34, -18, 14], leftForearm: [-60, -4, 0], rightLeg: [-32, -6, 4], rightShin: [58, 0, 0], leftLeg: [28, 6, -4], leftShin: [50, 0, 0], weapon: W([24, -8, 16]) },
      { f: 14, ease: "easeInOutCubic", root: R([-0.70, -0.09, 0.50], [4, -10, 4]), head: [3, -8, 2], body: [12, -10, 4], rightArm: [-4, -12, 12], rightForearm: [-48, 0, 0], leftArm: [-24, -12, 10], leftForearm: [-48, 0, 0], rightLeg: [-24, -4, 4], rightShin: [46, 0, 0], leftLeg: [22, 4, -4], leftShin: [40, 0, 0], weapon: W([18, -6, 12]) },
      { f: 16, ease: "easeOutCubic", root: R([-0.42, -0.05, 0.28], [2, -6, 2]), head: [2, -4, 1], body: [8, -6, 2], rightArm: [-10, -6, 6], rightForearm: [-34, 0, 0], leftArm: [-14, -6, 4], leftForearm: [-34, 0, 0], rightLeg: [-14, -2, 2], rightShin: [30, 0, 0], leftLeg: [14, 2, -2], leftShin: [26, 0, 0], weapon: W([12, -4, 6]) },
      { f: 18, ease: "easeOutQuad", root: R([-0.20, -0.02, 0.12], [1, -2, 0]), head: [1, -2, 0], body: [4, -2, 0], rightArm: [-8, -2, 2], rightForearm: [-20, 0, 0], leftArm: [-8, -2, 2], leftForearm: [-20, 0, 0], rightLeg: [-8, 0, 0], rightShin: [16, 0, 0], leftLeg: [8, 0, 0], leftShin: [14, 0, 0], weapon: W([6, -2, 2]) },
      { f: 19, ease: "easeOutQuad", root: R([-0.10, -0.01, 0.06]), head: [0, -1, 0], body: [2, -1, 0], rightArm: [-5, -1, 1], rightForearm: [-12, 0, 0], leftArm: [-5, -1, 1], leftForearm: [-12, 0, 0], rightLeg: [-4, 0, 0], rightShin: [10, 0, 0], leftLeg: [4, 0, 0], leftShin: [8, 0, 0], weapon: W([3, -1, 1]) },
      { f: 21, ease: "easeOutQuad", root: R([-0.02, 0, 0.01]), head: [0, 0, 0], body: [1, 0, 0], rightArm: [-2, 0, 0], rightForearm: [-4, 0, 0], leftArm: [-2, 0, 0], leftForearm: [-4, 0, 0], rightLeg: [-1, 0, 0], rightShin: [3, 0, 0], leftLeg: [1, 0, 0], leftShin: [3, 0, 0], weapon: W([1, 0, 0]) },
      { f: 22, ease: "linear", root: R([0, 0, 0]) },
    ],
  });
}

// 16. warrior_just_dodge — Foresight Deflect & Snap-Counter (金剛見切り) (30F, 16 KF)
function buildJustDodge() {
  return overhaul("warrior_just_dodge", {
    hitstop: 6,
    cameraPatch: { rollDelta: 12, fovDelta: -9, shake: 0.24, ease: "snapOut" },
    poses: [
      { f: 0, ease: "snapOut", root: R([0, 0, 0]), head: [2, -4, 0], body: [6, -10, 0], rightArm: [-22, 6, -6], rightForearm: [-36, 0, 0], leftArm: [-22, -6, 6], leftForearm: [-38, 0, 0], rightLeg: [-6, -4, 4], rightShin: [18, 0, 0], leftLeg: [6, 4, -4], leftShin: [18, 0, 0], weapon: W([10, 0, 8]) },
      { f: 2, ease: "snapOut", root: R([0.24, -0.14, -0.44], [6, -18, -10], [1.08, 0.90, 1.08]), head: [8, -22, -6], body: [16, -34, -10], rightArm: [-76, 26, -30], rightForearm: [-74, -8, 4], leftArm: [-68, -28, 22], leftForearm: [-76, 8, -4], rightLeg: [28, -12, 8], rightShin: [64, 0, 0], leftLeg: [-32, 12, -8], leftShin: [56, 0, 0], weapon: W([-18, 22, 54]) },
      { f: 4, ease: "easeOutExpo", root: R([0.40, -0.20, -0.74], [8, -26, -14], [1.14, 0.84, 1.14]), head: [12, -30, -8], body: [22, -48, -14], rightArm: [-94, 34, -38], rightForearm: [-86, -10, 6], leftArm: [-80, -34, 28], leftForearm: [-84, 10, -6], rightLeg: [38, -16, 10], rightShin: [78, 0, 0], leftLeg: [-40, 16, -10], leftShin: [68, 0, 0], weapon: W([-26, 28, 64], [1.16, 1.38, 1.16]) },
      { f: 5, ease: "easeOutBack", root: R([0.44, -0.22, -0.82], [10, -28, -14], [1.16, 0.83, 1.16]), head: [12, -32, -9], body: [24, -52, -15], rightArm: [-98, 36, -40], rightForearm: [-88, -10, 6], leftArm: [-84, -36, 30], leftForearm: [-86, 10, -6], rightLeg: [40, -18, 10], rightShin: [82, 0, 0], leftLeg: [-42, 18, -10], leftShin: [72, 0, 0], weapon: W([-28, 30, 68], [1.22, 1.50, 1.22]) },
      { f: 7, ease: "easeInBack", root: R([0.38, -0.20, -0.72], [8, -26, -12], [1.14, 0.85, 1.14]), head: [10, -28, -8], body: [22, -50, -14], rightArm: [-122, -16, 20], rightForearm: [-82, -12, 6], leftArm: [-68, 22, -20], leftForearm: [-78, 10, -6], rightLeg: [36, -16, 10], rightShin: [76, 0, 0], leftLeg: [-38, 16, -10], leftShin: [68, 0, 0], weapon: W([-34, -12, 34], [1.26, 1.58, 1.26]) },
      { f: 9, ease: "snapOut", root: R([0.12, -0.02, -0.10], [4, -4, -2], [0.96, 1.06, 0.96]), head: [0, -4, -2], body: [8, -8, -4], rightArm: [-106, 14, -12], rightForearm: [-44, 0, 0], leftArm: [-28, 18, -14], leftForearm: [-54, 0, 0], rightLeg: [-10, 2, -2], rightShin: [50, 0, 0], leftLeg: [14, -2, 2], leftShin: [44, 0, 0], weapon: W([34, -16, -12], [1.32, 1.72, 1.32]) },
      { f: 11, ease: "snapOut", root: R([-0.14, 0.10, 0.54], [-4, 16, 8], [0.93, 1.09, 0.93]), head: [-8, 24, 7], body: [-8, 44, 10], rightArm: [-66, 52, -48], rightForearm: [-26, 8, -4], leftArm: [34, -24, 34], leftForearm: [-48, -8, 4], rightLeg: [-36, 14, -8], rightShin: [60, 0, 0], leftLeg: [38, -14, 8], leftShin: [52, 0, 0], weapon: W([78, -28, -44], [1.36, 1.82, 1.36]) },
      { f: 13, ease: "easeOutExpo", root: R([-0.18, 0.08, 0.72], [-6, 22, 10], [0.95, 1.07, 0.95]), head: [-10, 30, 9], body: [-10, 56, 12], rightArm: [-54, 64, -58], rightForearm: [-26, 10, -6], leftArm: [46, -32, 44], leftForearm: [-52, -10, 6], rightLeg: [-42, 18, -8], rightShin: [68, 0, 0], leftLeg: [44, -18, 8], leftShin: [58, 0, 0], weapon: W([86, -32, -50], [1.32, 1.75, 1.32]) },
      { f: 15, ease: "easeOutBack", root: R([-0.18, -0.06, 0.74], [-4, 24, 10], [1.08, 0.91, 1.08]), head: [-10, 32, 9], body: [-6, 60, 14], rightArm: [-50, 68, -62], rightForearm: [-30, 10, -6], leftArm: [50, -34, 46], leftForearm: [-54, -10, 6], rightLeg: [-44, 18, -8], rightShin: [72, 0, 0], leftLeg: [44, -18, 8], leftShin: [62, 0, 0], weapon: W([88, -34, -52], [1.22, 1.50, 1.22]) },
      { f: 17, ease: "easeOutQuad", root: R([-0.16, -0.08, 0.68], [-2, 20, 8], [1.07, 0.92, 1.07]), head: [-8, 28, 7], body: [-2, 52, 12], rightArm: [-54, 62, -56], rightForearm: [-36, 8, -4], leftArm: [44, -30, 40], leftForearm: [-50, -8, 4], rightLeg: [-40, 16, -8], rightShin: [66, 0, 0], leftLeg: [40, -16, 8], leftShin: [56, 0, 0], weapon: W([78, -28, -44], [1.08, 1.20, 1.08]) },
      { f: 19, ease: "easeOutCubic", root: R([-0.12, -0.06, 0.54], [0, 14, 5]), head: [-4, 20, 5], body: [2, 38, 8], rightArm: [-56, 46, -40], rightForearm: [-42, 6, 0], leftArm: [28, -20, 26], leftForearm: [-44, -6, 0], rightLeg: [-32, 12, -6], rightShin: [54, 0, 0], leftLeg: [32, -12, 6], leftShin: [46, 0, 0], weapon: W([58, -20, -30]) },
      { f: 21, ease: "easeInOutCubic", root: R([-0.08, -0.04, 0.36], [1, 8, 3]), head: [-1, 12, 3], body: [4, 22, 5], rightArm: [-44, 28, -24], rightForearm: [-40, 2, 0], leftArm: [10, -10, 12], leftForearm: [-38, -2, 0], rightLeg: [-22, 8, -4], rightShin: [40, 0, 0], leftLeg: [22, -8, 4], leftShin: [34, 0, 0], weapon: W([36, -12, -18]) },
      { f: 24, ease: "easeOutCubic", root: R([-0.04, -0.02, 0.18], [1, 4, 1]), head: [1, 6, 1], body: [4, 10, 2], rightArm: [-26, 12, -10], rightForearm: [-30, 0, 0], leftArm: [-4, -4, 6], leftForearm: [-26, 0, 0], rightLeg: [-12, 4, -2], rightShin: [24, 0, 0], leftLeg: [12, -4, 2], leftShin: [20, 0, 0], weapon: W([18, -6, -8]) },
      { f: 26, ease: "easeOutQuad", root: R([-0.01, -0.01, 0.08]), head: [1, 2, 0], body: [2, 4, 0], rightArm: [-14, 5, -4], rightForearm: [-18, 0, 0], leftArm: [-6, -1, 2], leftForearm: [-14, 0, 0], rightLeg: [-6, 2, 0], rightShin: [12, 0, 0], leftLeg: [6, -2, 0], leftShin: [10, 0, 0], weapon: W([8, -2, -4]) },
      { f: 28, ease: "easeOutQuad", root: R([0, 0, 0.02]), head: [0, 1, 0], body: [1, 1, 0], rightArm: [-5, 2, -1], rightForearm: [-6, 0, 0], leftArm: [-2, 0, 0], leftForearm: [-5, 0, 0], rightLeg: [-2, 0, 0], rightShin: [5, 0, 0], leftLeg: [2, 0, 0], leftShin: [4, 0, 0], weapon: W([2, -1, -1]) },
      { f: 30, ease: "linear", root: R([0, 0, 0]) },
    ],
  });
}

// 17. warrior_ult — 天裂・覇王断: low_hero cutin + skyward leap + 360° somersault + colossal execution (72F, 21 KF)
function buildUlt() {
  return overhaul("warrior_ult", {
    hitstop: 10,
    cutinMode: "low_hero",
    cameraPatch: [
      { rollDelta: -8, fovDelta: -7, ease: "easeInOutCubic" },
      { rollDelta: 16, fovDelta: 10, shake: 0.52, ease: "snapOut" },
    ],
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [4, -4, 0], body: [8, -8, 0], rightArm: [-18, -8, 10], rightForearm: [-34, 0, 0], leftArm: [-16, 8, -10], leftForearm: [-34, 0, 0], rightLeg: [-6, -4, 4], rightShin: [20, 0, 0], leftLeg: [-6, 4, -4], leftShin: [20, 0, 0], weapon: W([10, 0, 4]) },
      { f: 4, ease: "easeInBack", root: R([0, -0.14, -0.14], [6, -10, -4], [1.09, 0.89, 1.09]), head: [12, -12, -4], body: [18, -18, -6], rightArm: [-72, -18, 22], rightForearm: [-68, -10, 4], leftArm: [-68, 18, -22], leftForearm: [-70, 10, -4], rightLeg: [-28, -8, 6], rightShin: [60, 0, 0], leftLeg: [-24, 8, -6], leftShin: [56, 0, 0], weapon: W([-14, 0, 10], [1.14, 1.32, 1.14]) },
      { f: 8, ease: "easeInQuart", root: R([0, -0.24, -0.26], [10, -16, -6], [1.14, 0.84, 1.14]), head: [16, -18, -6], body: [26, -26, -8], rightArm: [-112, -22, 26], rightForearm: [-84, -12, 6], leftArm: [-106, 22, -26], leftForearm: [-86, 12, -6], rightLeg: [-42, -10, 8], rightShin: [80, 0, 0], leftLeg: [-36, 10, -8], leftShin: [74, 0, 0], weapon: W([-28, 0, 14], [1.26, 1.58, 1.26]) },
      { f: 12, ease: "easeInBack", root: R([0, -0.28, -0.32], [14, -18, -6], [1.18, 0.80, 1.18]), head: [-14, -14, -4], body: [22, -24, -8], rightArm: [-132, -22, 26], rightForearm: [-90, -12, 6], leftArm: [-126, 22, -26], leftForearm: [-92, 12, -6], rightLeg: [-48, -12, 8], rightShin: [88, 0, 0], leftLeg: [-42, 12, -8], leftShin: [82, 0, 0], weapon: W([-38, 0, 14], [1.38, 1.84, 1.38]) },
      { f: 16, ease: "easeOutExpo", root: R([0, 0.82, -0.04], [-10, -10, -4], [0.91, 1.14, 0.91]), head: [-24, -8, -2], body: [-22, -14, -4], rightArm: [-166, -16, 18], rightForearm: [-68, -8, 0], leftArm: [-160, 16, -18], leftForearm: [-72, 8, 0], rightLeg: [24, -8, 6], rightShin: [68, 0, 0], leftLeg: [14, 8, -6], leftShin: [58, 0, 0], weapon: W([-48, 0, 6], [1.48, 2.04, 1.48]) },
      { f: 20, ease: "easeOutCubic", root: R([0, 1.72, 0.14], [-18, -8, -3], [0.89, 1.16, 0.89]), head: [-28, -6, -2], body: [-28, -12, -4], rightArm: [-176, -14, 16], rightForearm: [-64, -6, 0], leftArm: [-170, 14, -16], leftForearm: [-68, 6, 0], rightLeg: [32, -8, 6], rightShin: [76, 0, 0], leftLeg: [18, 8, -6], leftShin: [64, 0, 0], weapon: W([-54, 0, 0], [1.58, 2.22, 1.58]) },
      { f: 24, ease: "easeInBack", root: R([0, 2.12, 0.28], [-22, -6, -2], [0.88, 1.18, 0.88]), head: [-32, -4, 0], body: [-32, -10, -2], rightArm: [-178, -12, 16], rightForearm: [-62, -6, 0], leftArm: [-172, 14, -18], leftForearm: [-66, 6, 0], rightLeg: [36, -8, 6], rightShin: [80, 0, 0], leftLeg: [22, 8, -6], leftShin: [68, 0, 0], weapon: W([-58, 0, 0], [1.66, 2.38, 1.66]) },
      { f: 27, ease: "linear", root: R([0, 2.16, 0.56], [108, 0, 0], [0.88, 1.18, 0.88]), head: [-22, 0, 0], body: [-24, 0, 0], rightArm: [-176, -10, 14], rightForearm: [-58, -4, 0], leftArm: [-170, 12, -16], leftForearm: [-62, 4, 0], rightLeg: [-50, -6, 6], rightShin: [96, 0, 0], leftLeg: [-42, 6, -6], leftShin: [90, 0, 0], weapon: W([-52, 0, 0], [1.72, 2.48, 1.72]) },
      { f: 29, ease: "linear", root: R([0, 1.94, 0.86], [216, 0, 0], [0.89, 1.16, 0.89]), head: [-18, 0, 0], body: [-18, 0, 0], rightArm: [-170, -8, 10], rightForearm: [-52, -2, 0], leftArm: [-164, 10, -12], leftForearm: [-56, 2, 0], rightLeg: [-52, -6, 6], rightShin: [98, 0, 0], leftLeg: [-44, 6, -6], leftShin: [92, 0, 0], weapon: W([-40, 0, 0], [1.76, 2.54, 1.76]) },
      { f: 31, ease: "easeInExpo", root: R([0, 1.24, 1.16], [304, 4, 2], [0.92, 1.12, 0.92]), head: [4, 4, 0], body: [12, 6, 2], rightArm: [-124, 4, -4], rightForearm: [-34, 0, 0], leftArm: [-118, -4, 4], leftForearm: [-38, 0, 0], rightLeg: [-36, 4, -4], rightShin: [72, 0, 0], leftLeg: [20, -4, 4], leftShin: [64, 0, 0], weapon: W([34, 0, 0], [1.80, 2.60, 1.80]) },
      { f: 33, ease: "snapOut", root: R([0, 0.08, 1.44], [360, 8, 4], [1.08, 0.90, 1.08]), head: [22, 8, 2], body: [42, 10, 4], rightArm: [-44, 10, -10], rightForearm: [-26, 4, -4], leftArm: [-40, -10, 10], leftForearm: [-30, -4, 4], rightLeg: [-50, 8, -4], rightShin: [88, 0, 0], leftLeg: [42, -8, 4], leftShin: [80, 0, 0], weapon: W([88, 0, 0], [1.80, 2.60, 1.80]) },
      { f: 35, ease: "snapOut", root: R([0, -0.34, 1.56], [360, 10, 4], [1.26, 0.74, 1.26]), head: [30, 10, 4], body: [56, 12, 4], rightArm: [-20, 12, -12], rightForearm: [-26, 4, -4], leftArm: [-18, -12, 12], leftForearm: [-30, -4, 4], rightLeg: [-56, 8, -4], rightShin: [100, 0, 0], leftLeg: [48, -8, 4], leftShin: [90, 0, 0], weapon: W([102, 0, 0], [1.80, 2.60, 1.80]) },
      { f: 38, ease: "easeOutBack", root: R([0, -0.38, 1.60], [360, 12, 5], [1.28, 0.72, 1.28]), head: [34, 12, 4], body: [60, 14, 5], rightArm: [-14, 14, -14], rightForearm: [-30, 6, -4], leftArm: [-12, -14, 14], leftForearm: [-34, -6, 4], rightLeg: [-58, 10, -4], rightShin: [102, 0, 0], leftLeg: [50, -10, 4], leftShin: [92, 0, 0], weapon: W([106, 0, 0], [1.80, 2.60, 1.80]) },
      { f: 41, ease: "easeOutQuad", root: R([0, -0.34, 1.58], [360, 10, 4], [1.20, 0.78, 1.20]), head: [30, 10, 3], body: [54, 12, 4], rightArm: [-18, 12, -12], rightForearm: [-34, 4, -4], leftArm: [-16, -12, 12], leftForearm: [-38, -4, 4], rightLeg: [-54, 8, -4], rightShin: [96, 0, 0], leftLeg: [48, -8, 4], leftShin: [86, 0, 0], weapon: W([100, 0, 0], [1.62, 2.24, 1.62]) },
      { f: 45, ease: "easeOutQuad", root: R([0, -0.28, 1.50], [360, 10, 4], [1.14, 0.85, 1.14]), head: [26, 8, 2], body: [48, 12, 4], rightArm: [-24, 12, -12], rightForearm: [-40, 4, 0], leftArm: [-20, -10, 10], leftForearm: [-42, -4, 0], rightLeg: [-48, 8, -4], rightShin: [86, 0, 0], leftLeg: [44, -8, 4], leftShin: [78, 0, 0], weapon: W([90, -4, -4], [1.38, 1.78, 1.38]) },
      { f: 49, ease: "easeOutCubic", root: R([-0.04, -0.18, 1.24], [360, 16, 5], [1.06, 0.93, 1.06]), head: [14, 22, 5], body: [24, 36, 8], rightArm: [-68, 36, -38], rightForearm: [-46, 6, 0], leftArm: [20, -14, 20], leftForearm: [-46, -6, 0], rightLeg: [-36, 10, -4], rightShin: [68, 0, 0], leftLeg: [34, -10, 4], leftShin: [60, 0, 0], weapon: W([66, -18, -26], [1.16, 1.34, 1.16]) },
      { f: 54, ease: "easeInOutCubic", root: R([-0.04, -0.10, 0.86], [360, 12, 4]), head: [8, 18, 4], body: [16, 28, 6], rightArm: [-62, 30, -30], rightForearm: [-44, 4, 0], leftArm: [14, -10, 16], leftForearm: [-40, -4, 0], rightLeg: [-26, 8, -4], rightShin: [50, 0, 0], leftLeg: [24, -8, 4], leftShin: [44, 0, 0], weapon: W([46, -14, -20]) },
      { f: 59, ease: "easeOutCubic", root: R([-0.02, -0.05, 0.46], [360, 6, 2]), head: [4, 10, 2], body: [10, 14, 3], rightArm: [-38, 16, -14], rightForearm: [-34, 0, 0], leftArm: [-4, -4, 6], leftForearm: [-30, 0, 0], rightLeg: [-14, 4, -2], rightShin: [30, 0, 0], leftLeg: [14, -4, 2], leftShin: [26, 0, 0], weapon: W([24, -6, -8]) },
      { f: 64, ease: "easeOutQuad", root: R([0, -0.02, 0.18], [360, 2, 0]), head: [2, 4, 0], body: [4, 6, 1], rightArm: [-18, 6, -4], rightForearm: [-20, 0, 0], leftArm: [-6, -2, 2], leftForearm: [-16, 0, 0], rightLeg: [-7, 2, 0], rightShin: [14, 0, 0], leftLeg: [7, -2, 0], leftShin: [12, 0, 0], weapon: W([10, -2, -4]) },
      { f: 68, ease: "easeOutQuad", root: R([0, 0, 0.04], [360, 0, 0]), head: [1, 1, 0], body: [2, 2, 0], rightArm: [-6, 2, -1], rightForearm: [-8, 0, 0], leftArm: [-2, 0, 0], leftForearm: [-6, 0, 0], rightLeg: [-2, 0, 0], rightShin: [6, 0, 0], leftLeg: [2, 0, 0], leftShin: [5, 0, 0], weapon: W([3, 0, -1]) },
      { f: 72, ease: "linear", root: R([0, 0, 0], [360, 0, 0]) },
    ],
  });
}

// 18. warrior_ult_evolved — 終焉・紅蓮覇王斬: low_hero cutin + skyward leap + cross-cleave + 360° somersault finale (80F, 22 KF)
function buildUltEvolved() {
  return overhaul("warrior_ult_evolved", {
    hitstop: [8, 10],
    cutinMode: "low_hero",
    cameraPatch: [
      { rollDelta: -9, fovDelta: -8, ease: "easeInOutCubic" },
      { rollDelta: 16, fovDelta: 11, shake: 0.55, ease: "snapOut" },
    ],
    poses: [
      { f: 0, ease: "easeInQuad", root: R([0, 0, 0]), head: [4, -4, 0], body: [8, -10, 0], rightArm: [-18, -10, 10], rightForearm: [-34, 0, 0], leftArm: [-16, 10, -10], leftForearm: [-34, 0, 0], rightLeg: [-6, -4, 4], rightShin: [20, 0, 0], leftLeg: [-6, 4, -4], leftShin: [20, 0, 0], weapon: W([10, 0, 4]) },
      { f: 4, ease: "easeInBack", root: R([0.04, -0.14, -0.14], [6, -12, -4], [1.09, 0.89, 1.09]), head: [12, -14, -4], body: [18, -22, -6], rightArm: [-78, -20, 24], rightForearm: [-70, -10, 4], leftArm: [-72, 20, -24], leftForearm: [-72, 10, -4], rightLeg: [-30, -8, 6], rightShin: [62, 0, 0], leftLeg: [-26, 8, -6], leftShin: [56, 0, 0], weapon: W([-16, 0, 12], [1.15, 1.34, 1.15]) },
      { f: 8, ease: "easeInQuart", root: R([0.06, -0.24, -0.26], [10, -18, -6], [1.15, 0.84, 1.15]), head: [16, -22, -6], body: [26, -34, -8], rightArm: [-118, -26, 28], rightForearm: [-86, -12, 6], leftArm: [-110, 26, -28], leftForearm: [-88, 12, -6], rightLeg: [-44, -10, 8], rightShin: [82, 0, 0], leftLeg: [-38, 10, -8], leftShin: [76, 0, 0], weapon: W([-30, 0, 16], [1.28, 1.62, 1.28]) },
      { f: 12, ease: "easeInBack", root: R([0.08, -0.28, -0.32], [14, -22, -8], [1.18, 0.80, 1.18]), head: [-14, -20, -6], body: [24, -38, -10], rightArm: [-136, -30, 32], rightForearm: [-92, -14, 6], leftArm: [-126, 28, -30], leftForearm: [-94, 14, -6], rightLeg: [-48, -12, 8], rightShin: [88, 0, 0], leftLeg: [-42, 12, -8], leftShin: [82, 0, 0], weapon: W([-38, -6, 20], [1.40, 1.88, 1.40]) },
      { f: 16, ease: "easeOutExpo", root: R([0.04, 0.86, -0.02], [-10, -16, -6], [0.91, 1.14, 0.91]), head: [-24, -18, -6], body: [-24, -28, -8], rightArm: [-156, -36, 40], rightForearm: [-70, -10, 4], leftArm: [-144, 30, -30], leftForearm: [-74, 10, -4], rightLeg: [24, -10, 6], rightShin: [70, 0, 0], leftLeg: [14, 10, -6], leftShin: [60, 0, 0], weapon: W([-42, -12, 28], [1.50, 2.08, 1.50]) },
      { f: 20, ease: "easeOutCubic", root: R([0.04, 1.76, 0.16], [-18, -20, -8], [0.89, 1.16, 0.89]), head: [-28, -24, -8], body: [-30, -40, -10], rightArm: [-164, -42, 48], rightForearm: [-64, -12, 4], leftArm: [-150, 34, -34], leftForearm: [-68, 12, -4], rightLeg: [32, -12, 8], rightShin: [78, 0, 0], leftLeg: [18, 12, -8], leftShin: [66, 0, 0], weapon: W([-46, -16, 36], [1.58, 2.24, 1.58]) },
      { f: 24, ease: "easeInBack", root: R([0.04, 2.14, 0.28], [-20, -24, -8], [0.88, 1.18, 0.88]), head: [-30, -28, -8], body: [-34, -48, -12], rightArm: [-168, -46, 54], rightForearm: [-62, -12, 4], leftArm: [-152, 38, -36], leftForearm: [-66, 12, -4], rightLeg: [36, -14, 8], rightShin: [82, 0, 0], leftLeg: [22, 14, -8], leftShin: [70, 0, 0], weapon: W([-48, -18, 42], [1.64, 2.36, 1.64]) },
      { f: 28, ease: "easeInExpo", root: R([0.02, 1.82, 0.50], [-10, -18, -6], [0.90, 1.14, 0.90]), head: [-18, -20, -6], body: [-18, -38, -10], rightArm: [-158, -38, 44], rightForearm: [-54, -8, 4], leftArm: [-140, 32, -30], leftForearm: [-58, 8, -4], rightLeg: [26, -10, 6], rightShin: [72, 0, 0], leftLeg: [14, 10, -6], leftShin: [62, 0, 0], weapon: W([-34, -14, 34], [1.68, 2.42, 1.68]) },
      { f: 31, ease: "snapOut", root: R([-0.04, 0.72, 0.80], [6, 8, 4], [0.95, 1.08, 0.95]), head: [4, 12, 4], body: [14, 22, 6], rightArm: [-114, 26, -24], rightForearm: [-32, 4, 0], leftArm: [-52, 10, -4], leftForearm: [-48, -4, 0], rightLeg: [-24, 10, -6], rightShin: [56, 0, 0], leftLeg: [24, -10, 6], leftShin: [48, 0, 0], weapon: W([42, -20, -22], [1.70, 2.46, 1.70]) },
      { f: 34, ease: "snapOut", root: R([-0.08, -0.14, 1.02], [12, 22, 8], [1.14, 0.84, 1.14]), head: [14, 32, 8], body: [26, 60, 14], rightArm: [-92, 60, -64], rightForearm: [-26, 10, -6], leftArm: [44, -30, 42], leftForearm: [-50, -10, 6], rightLeg: [-44, 16, -8], rightShin: [78, 0, 0], leftLeg: [44, -16, 8], leftShin: [68, 0, 0], weapon: W([86, -32, -48], [1.72, 2.48, 1.72]) },
      { f: 36, ease: "easeOutBack", root: R([-0.10, -0.22, 1.08], [14, 26, 9], [1.18, 0.80, 1.18]), head: [16, 36, 9], body: [30, 66, 15], rightArm: [-88, 66, -68], rightForearm: [-30, 10, -6], leftArm: [48, -34, 46], leftForearm: [-54, -10, 6], rightLeg: [-48, 18, -8], rightShin: [84, 0, 0], leftLeg: [46, -18, 8], leftShin: [74, 0, 0], weapon: W([90, -34, -52], [1.70, 2.44, 1.70]) },
      { f: 39, ease: "easeInBack", root: R([0, -0.26, 1.06], [16, -8, -4], [1.20, 0.78, 1.20]), head: [18, -14, -6], body: [32, -26, -8], rightArm: [-152, -22, 24], rightForearm: [-88, -10, 4], leftArm: [-144, 22, -24], leftForearm: [-90, 10, -4], rightLeg: [-50, -10, 6], rightShin: [92, 0, 0], leftLeg: [-42, 10, -6], leftShin: [84, 0, 0], weapon: W([-46, 0, 10], [1.72, 2.46, 1.72]) },
      { f: 42, ease: "easeOutExpo", root: R([0, 1.84, 1.20], [118, -6, -2], [0.88, 1.18, 0.88]), head: [-24, -6, -2], body: [-26, -12, -4], rightArm: [-176, -14, 18], rightForearm: [-62, -6, 0], leftArm: [-170, 14, -18], leftForearm: [-66, 6, 0], rightLeg: [-50, -6, 6], rightShin: [96, 0, 0], leftLeg: [-42, 6, -6], leftShin: [90, 0, 0], weapon: W([-54, 0, 0], [1.76, 2.54, 1.76]) },
      { f: 45, ease: "linear", root: R([0, 2.18, 1.40], [228, -4, 0], [0.88, 1.18, 0.88]), head: [-18, -4, 0], body: [-16, -8, -2], rightArm: [-166, -10, 12], rightForearm: [-52, -4, 0], leftArm: [-160, 10, -12], leftForearm: [-56, 4, 0], rightLeg: [-52, -6, 6], rightShin: [98, 0, 0], leftLeg: [-44, 6, -6], leftShin: [92, 0, 0], weapon: W([-36, 0, 0], [1.80, 2.60, 1.80]) },
      { f: 47, ease: "easeInExpo", root: R([0, 1.22, 1.62], [312, -10, -4], [0.92, 1.12, 0.92]), head: [8, -10, -4], body: [16, -16, -6], rightArm: [-118, -18, 18], rightForearm: [-34, -4, 0], leftArm: [-112, 14, -14], leftForearm: [-38, 4, 0], rightLeg: [-36, -6, 4], rightShin: [74, 0, 0], leftLeg: [24, 6, -4], leftShin: [64, 0, 0], weapon: W([36, 10, 16], [1.80, 2.60, 1.80]) },
      { f: 49, ease: "snapOut", root: R([0.04, -0.34, 1.84], [360, -16, -6], [1.26, 0.74, 1.26]), head: [30, -14, -6], body: [56, -24, -8], rightArm: [-24, -26, 22], rightForearm: [-26, -6, 4], leftArm: [-20, 16, -16], leftForearm: [-30, 6, -4], rightLeg: [-56, -10, 6], rightShin: [100, 0, 0], leftLeg: [50, 10, -6], leftShin: [90, 0, 0], weapon: W([100, 18, 28], [1.80, 2.60, 1.80]) },
      { f: 52, ease: "easeOutBack", root: R([0.06, -0.38, 1.90], [360, -18, -7], [1.28, 0.72, 1.28]), head: [34, -16, -7], body: [60, -28, -10], rightArm: [-18, -30, 24], rightForearm: [-30, -6, 4], leftArm: [-16, 18, -18], leftForearm: [-34, 6, -4], rightLeg: [-58, -12, 6], rightShin: [102, 0, 0], leftLeg: [52, 12, -6], leftShin: [92, 0, 0], weapon: W([106, 20, 30], [1.80, 2.60, 1.80]) },
      { f: 56, ease: "easeOutQuad", root: R([0.05, -0.32, 1.84], [360, -16, -6], [1.18, 0.80, 1.18]), head: [30, -14, -6], body: [54, -24, -8], rightArm: [-24, -26, 22], rightForearm: [-36, -6, 4], leftArm: [-20, 16, -16], leftForearm: [-40, 6, -4], rightLeg: [-54, -10, 6], rightShin: [94, 0, 0], leftLeg: [48, 10, -6], leftShin: [84, 0, 0], weapon: W([98, 18, 26], [1.56, 2.12, 1.56]) },
      { f: 61, ease: "easeOutCubic", root: R([0.03, -0.20, 1.48], [360, -10, -4], [1.08, 0.91, 1.08]), head: [18, -8, -3], body: [36, -14, -4], rightArm: [-36, -14, 12], rightForearm: [-46, -4, 0], leftArm: [-22, 10, -10], leftForearm: [-44, 4, 0], rightLeg: [-40, -6, 4], rightShin: [74, 0, 0], leftLeg: [36, 6, -4], leftShin: [64, 0, 0], weapon: W([70, 10, 14], [1.24, 1.52, 1.24]) },
      { f: 67, ease: "easeInOutCubic", root: R([0.01, -0.10, 0.84], [360, -4, -1]), head: [8, 4, 0], body: [16, 8, 2], rightArm: [-36, 8, -6], rightForearm: [-42, 0, 0], leftArm: [-16, -4, 4], leftForearm: [-36, 0, 0], rightLeg: [-22, 2, -2], rightShin: [46, 0, 0], leftLeg: [20, -2, 2], leftShin: [40, 0, 0], weapon: W([34, -4, -4]) },
      { f: 74, ease: "easeOutCubic", root: R([0, -0.03, 0.24], [360, 0, 0]), head: [3, 2, 0], body: [6, 4, 0], rightArm: [-18, 4, -2], rightForearm: [-22, 0, 0], leftArm: [-8, -2, 2], leftForearm: [-18, 0, 0], rightLeg: [-8, 1, 0], rightShin: [18, 0, 0], leftLeg: [8, -1, 0], leftShin: [16, 0, 0], weapon: W([12, -2, -2]) },
      { f: 80, ease: "linear", root: R([0, 0, 0], [360, 0, 0]) },
    ],
  });
}

export function generateWarriorClips() {
  return [
    buildBasic1(),
    buildBasic2(),
    buildBasic3(),
    buildHeavy(),
    buildHeavyCombo(),
    buildPlunge(),
    buildDashAttack(),
    buildWhirlwind(),
    buildGuard(),
    buildCounter(),
    buildSlam(),
    buildCleave(),
    buildCharge(),
    buildWarcry(),
    buildDodge(),
    buildJustDodge(),
    buildUlt(),
    buildUltEvolved(),
  ];
}

const clips = generateWarriorClips();
writeAndSyncClips(clips);
