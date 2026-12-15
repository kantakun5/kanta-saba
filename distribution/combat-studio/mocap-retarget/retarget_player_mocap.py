"""B-247: deterministic Blender 4.5.17 LTS CLI Mixamo -> Fugu Companion 13-bone retarget.

Reads warrior_pilot_manifest.json (chosen FBX, active window, peak anchors, mirror flag),
imports each Mixamo FBX, measures the armature rest pose to build the Blender->Studio basis,
extracts anatomical frames, time-warps speed peaks onto the existing hitbox start frames,
grounds feet with the exact computeFootWorldYxz FK, aligns the weapon cutting edge with
hand velocity, and writes byte-identical motion JSONs to both the bundled resources and
Combat Studio directories plus the numerical audit metrics file.

Hardened (B-247 patrol fixes):
- True spatial X-mirroring (yaw0 removed on the UNMIRRORED skeleton first, then Sx
  conjugation + full L/R label swap); mirror allowed on two-handed clips and,
  since B-249c, on one-hand profiles (left hand is a balance hand; grip exempt).
- Bone matrices converted by LEFT multiplication only (M_studio = ref @ M_b2s @ m).
- Head world-delta = R_cur_norm @ R_rest_norm.T (rest -> identity, no yaw/roll swap).
- Pure-hinge forearms [rx, 0, 0]; blade axis auto-calibrated per clip against the
  two-hand grip line; axe edge sign uses a positive-direction transport (no flips).
- Non-keyframe metadata read ONLY from the immutable pre-mocap backup directory.
- Guard-pose lead-in: F0 is the mild hand-authored guard pose from the
  immutable backup, easing (smoothstep) into live mocap over leadInFrames;
  recovery to exact rest [0,0,0] by totalFrames (euler-space per-bone
  progress, or quat-slerp for recoveryMode=quat clips).
- Principal-range eulerisation (zero +-360deg residuals) with hinge-form restriction
  for forearms/shins, plus strict verify gates (global tip peak inside hitbox,
  windup/recovery slower than hitbox, wrist/tip in front, knees forward, head not
  pinned, blade never back up the forearm, grounded on every integer frame).

Run:
  blender.exe -b --factory-startup --python distribution/combat-studio/mocap-retarget/retarget_player_mocap.py
  blender.exe -b --factory-startup --python ... -- --backup-dir <path>
"""

import sys; sys.dont_write_bytecode = True

import json
import math
import os
from hashlib import sha256
from pathlib import Path

import bpy
from mathutils import Matrix, Quaternion, Vector

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.abspath(os.path.join(SCRIPT_DIR, "..", "..", ".."))
MANIFEST_PATH = os.path.join(SCRIPT_DIR, "warrior_pilot_manifest.json")
CLIENT_MOTIONS = os.path.join(
    REPO_ROOT, "fugu-companion-client", "src", "main", "resources", "fugu-companion", "motions"
)
STUDIO_MOTIONS = os.path.join(REPO_ROOT, "distribution", "combat-studio", "motions")
METRICS_PATH = os.path.join(REPO_ROOT, "docs", "audits", "2026-12-13-B-247-retarget-metrics.json")
DEFAULT_BACKUP_DIR = (
    r"C:\Users\12100f\AppData\Local\Temp\opencode\b247-mocap-pilot-backup"
    r"\20261213-pre-mocap\client-motions"
)

BONES = [
    "root", "head", "body", "rightArm", "rightForearm", "leftArm", "leftForearm",
    "rightLeg", "rightShin", "leftLeg", "leftShin", "weapon", "leftWeapon",
]
ROOT_PIVOT_Y = 0.90
WEAPON_OFFSET = Vector((0.0, -0.3125, 0.08))

JOINTS = [
    "mixamorig:Hips", "mixamorig:Spine2", "mixamorig:Neck",
    "mixamorig:RightShoulder", "mixamorig:LeftShoulder",
    "mixamorig:RightArm", "mixamorig:LeftArm",
    "mixamorig:RightForeArm", "mixamorig:LeftForeArm",
    "mixamorig:RightHand", "mixamorig:LeftHand",
    "mixamorig:RightUpLeg", "mixamorig:LeftUpLeg",
    "mixamorig:RightLeg", "mixamorig:LeftLeg",
    "mixamorig:RightFoot", "mixamorig:LeftFoot",
]
SWAP_PAIRS = [
    ("mixamorig:RightArm", "mixamorig:LeftArm"),
    ("mixamorig:RightForeArm", "mixamorig:LeftForeArm"),
    ("mixamorig:RightHand", "mixamorig:LeftHand"),
    ("mixamorig:RightShoulder", "mixamorig:LeftShoulder"),
    ("mixamorig:RightUpLeg", "mixamorig:LeftUpLeg"),
    ("mixamorig:RightLeg", "mixamorig:LeftLeg"),
    ("mixamorig:RightFoot", "mixamorig:LeftFoot"),
]
SWAP_MAP = {}
for _a, _b in SWAP_PAIRS:
    SWAP_MAP[_a] = _b
    SWAP_MAP[_b] = _a
BONE_MATS = [
    "mixamorig:Head", "mixamorig:RightForeArm", "mixamorig:LeftForeArm",
    "mixamorig:RightHand", "mixamorig:LeftHand",
]
HINGE_BONES = ("rightForearm", "leftForearm", "rightShin", "leftShin")


def parse_cli_args():
    """B-249b: multi-manifest CLI. Defaults preserve B-249a exactly
    (warrior_pilot_manifest.json + B-247 backup dir + B-247 metrics path)."""
    argv = sys.argv
    tail = argv[argv.index("--") + 1:] if "--" in argv else []
    backup_dir = DEFAULT_BACKUP_DIR
    fbx_dir = None
    manifest_path = MANIFEST_PATH
    metrics_path = METRICS_PATH
    _valued_flags = ("--backup-dir", "--fbx-dir", "--manifest", "--metrics-out")
    i = 0
    while i < len(tail):
        tok = tail[i]
        if tok in _valued_flags:
            if i + 1 >= len(tail) or tail[i + 1].startswith("--"):
                raise SystemExit(f"CLI flag {tok} requires a value (got none)")
            if tok == "--backup-dir":
                backup_dir = tail[i + 1]
            elif tok == "--fbx-dir":
                fbx_dir = tail[i + 1]
            elif tok == "--manifest":
                manifest_path = tail[i + 1]
            else:
                metrics_path = tail[i + 1]
            i += 2
        else:
            raise SystemExit(f"Unknown CLI argument: {tok} (known flags: {' '.join(_valued_flags)})")
    return backup_dir, fbx_dir, manifest_path, metrics_path


# B-249b clip archetypes: profile defaults (applied only when the manifest
# spec does not set the field) + profile-aware verify gates. Clips without
# a "profile" field (all B-249a pilot specs) see NO behaviour change.
PROFILE_DEFAULTS = {
    "swing": {},
    "jump_slam": {"overheadSlam": True},
    "spin": {"bodyRzMaxAbs": 45.0},
    "dash_strike": {"rootPosCap": 0.85},
    "warcry": {},
    "counter": {},
    "ult_heavy": {},
    "ult_combo": {},
    # B-249c one-hand DAGGER profiles. Only defaults that the B-249b
    # profiles already established are mirrored here: the dash root cap
    # (0.85m, strictly verified) and the jump-slam overhead tip-apex
    # timing. Grip/blade-line exemption for one-hand clips is enforced in
    # verify_clip (telemetry only); it is not a numeric default.
    "one_hand_swing": {},
    "one_hand_combo": {},
    "one_hand_flurry": {},
    "one_hand_dash": {"rootPosCap": 0.85},
    "one_hand_jump_slam": {"overheadSlam": True},
    "one_hand_throw": {},
    "one_hand_utility": {},
    "one_hand_ult_combo": {},
    "one_hand_ult_flurry": {},
    # B-249d SCYTHE (necromancer) profiles. scythe_cast: hitbox-timed
    # casting / curse / detonation / summon skills verified by the
    # whole-body/right-hand action score inside the hitbox windows
    # (blade-tip speed ratios, edge dot and two-hand grip are telemetry).
    # scythe_buff: non-hitbox self-buff verified by the same action score
    # inside the manifest actionWindow (generic for future priest/mage
    # buff/heal clips). No numeric defaults: gates route on the profile
    # name in verify_clip, exactly like warcry / one_hand_utility.
    "scythe_cast": {},
    "scythe_buff": {},
    # B-249e one-hand MACE (priest) cast/buff profiles. one_hand_cast:
    # hitbox-timed casting skills verified by the whole-body/right-hand
    # action score inside the hitbox windows (same gates as scythe_cast;
    # blade-tip speed ratios, edge dot and two-hand grip are telemetry).
    # one_hand_buff: non-hitbox heal/buff clips verified by the same
    # action score inside the manifest actionWindow (same gates as
    # scythe_buff). No numeric defaults: gates route on the profile name
    # in verify_clip, exactly like scythe_cast / scythe_buff /
    # one_hand_utility. MACE clips on swing profiles keep the strict
    # tip-speed gates; only the edge dot is telemetry (see verify_clip).
    "one_hand_cast": {},
    "one_hand_buff": {},
    # B-249g CROSSBOW (hunter) reuses the B-249e one_hand_* profiles
    # (one_hand_swing / one_hand_combo / one_hand_dash / one_hand_cast /
    # one_hand_jump_slam / one_hand_ult_combo, etc.); no new profile name
    # is needed. CROSSBOW edge-dot exemption is weapon-based in
    # verify_clip (see _is_crossbow), exactly like MACE/STAFF.
}


# ---------------------------------------------------------------------------
# Small math helpers (tuples for euler work, mathutils for scene work)
# ---------------------------------------------------------------------------

def clamp(v, lo, hi):
    return lo if v < lo else hi if v > hi else v


def smoothstep(t):
    t = clamp(t, 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def round3(v):
    r = round(float(v) * 1000.0) / 1000.0
    return 0.0 if r == 0 else r


def fmt_num(v):
    r = round3(v)
    if r == int(r) and abs(r) < 1e15:
        return int(r)
    return r


def wrap180(v):
    """Wrap degrees to [-180, 180) — kills every +-360 residual by construction."""
    return ((float(v) + 180.0) % 360.0) - 180.0


def easing_apply(ease_name, t):
    """B-249g: exact port of Java MotionTimeline.Easing.apply (double math).

    ease names accepted case-insensitively, with underscores removed, so
    both JSON names (easeInQuad) and enum/snake names (EASE_IN_QUAD /
    ease_in_quad) resolve. Unknown/blank names fall back to LINEAR,
    mirroring Easing.fromString's default branch.
    """
    x = clamp(float(t) if t is not None else 0.0, 0.0, 1.0)
    raw = str(ease_name or "linear").strip().lower().replace("_", "").replace(" ", "")
    if raw in ("", "linear"):
        return x
    if raw == "easeinquad":
        return x * x
    if raw == "easeoutquad":
        return 1.0 - (1.0 - x) * (1.0 - x)
    if raw == "easeincubic":
        return x * x * x
    if raw == "easeinoutcubic":
        return 4.0 * x * x * x if x < 0.5 else (2.0 - math.pow(-2.0 * x + 2.0, 3.0)) / 2.0
    if raw == "easeoutcubic":
        return 1.0 - math.pow(1.0 - x, 3.0)
    if raw == "easeinquart":
        return x * x * x * x
    if raw == "easeoutquart":
        return 1.0 - math.pow(1.0 - x, 4.0)
    if raw == "easeinexpo":
        return 0.0 if x <= 0.0 else math.pow(2.0, 10.0 * (x - 1.0))
    if raw == "easeoutexpo":
        return 1.0 if x >= 1.0 else 1.0 - math.pow(2.0, -10.0 * x)
    if raw == "easeinoutexpo":
        if x <= 0.0:
            return 0.0
        if x >= 1.0:
            return 1.0
        return (math.pow(2.0, 20.0 * x - 10.0) / 2.0 if x < 0.5
                else (2.0 - math.pow(2.0, -20.0 * x + 10.0)) / 2.0)
    if raw == "easeinback":
        c1 = 1.70158
        c3 = c1 + 1.0
        return c3 * x * x * x - c1 * x * x
    if raw == "easeoutback":
        c1 = 1.70158
        c3 = c1 + 1.0
        return 1.0 + c3 * math.pow(x - 1.0, 3.0) + c1 * math.pow(x - 1.0, 2.0)
    if raw == "easeinoutback":
        c1 = 1.70158
        c2 = c1 * 1.525
        if x < 0.5:
            return (math.pow(2.0 * x, 2.0) * ((c2 + 1.0) * 2.0 * x - c2)) / 2.0
        return (math.pow(2.0 * x - 2.0, 2.0) * ((c2 + 1.0) * (x * 2.0 - 2.0) + c2) + 2.0) / 2.0
    if raw == "easeoutelastic":
        if x <= 0.0:
            return 0.0
        if x >= 1.0:
            return 1.0
        return math.pow(2.0, -10.0 * x) * math.sin((x * 10.0 - 0.75) * ((2.0 * math.pi) / 3.0)) + 1.0
    if raw == "snapout":
        return 1.0 - math.pow(1.0 - x, 5.0)
    if raw == "step":
        return 1.0 if x >= 1.0 else 0.0
    return x


def _norm_space(space):
    return "root" if str(space or "").strip().lower() == "root" else "hand"


def _kf_vec3(kf, key, default):
    v = kf.get(key) if isinstance(kf, dict) else None
    if v is None:
        return list(default)
    return [float(v[0]), float(v[1]), float(v[2])]


def sample_backup_track(track, frame_f):
    """B-249g: runtime evaluateBoneTrack sampling of a hand-authored backup
    track at an integer frame. Mirrors MotionTimelineEvaluator exactly:
    before-first / after-last clamp to the end key; inside a segment the
    k0 ease is applied to u and pos/rot/scale lerp; space is k1 only when
    u>=1 else k0 (so an exact interior key yields that key's values for
    every easing whose apply(1)==1, which is all of them). Missing scale
    defaults to [1,1,1] and missing space to "hand", as at runtime.
    """
    f = float(frame_f)
    first, last = track[0], track[-1]
    if f <= float(first["frame"]):
        return (_kf_vec3(first, "pos", (0.0, 0.0, 0.0)), _kf_vec3(first, "rot", (0.0, 0.0, 0.0)),
                _kf_vec3(first, "scale", (1.0, 1.0, 1.0)), _norm_space(first.get("space")))
    if f >= float(last["frame"]):
        return (_kf_vec3(last, "pos", (0.0, 0.0, 0.0)), _kf_vec3(last, "rot", (0.0, 0.0, 0.0)),
                _kf_vec3(last, "scale", (1.0, 1.0, 1.0)), _norm_space(last.get("space")))
    for i in range(len(track) - 1):
        k0, k1 = track[i], track[i + 1]
        f0, f1 = float(k0["frame"]), float(k1["frame"])
        if f0 <= f <= f1:
            span = f1 - f0
            if span <= 0.0:
                return (_kf_vec3(k1, "pos", (0.0, 0.0, 0.0)), _kf_vec3(k1, "rot", (0.0, 0.0, 0.0)),
                        _kf_vec3(k1, "scale", (1.0, 1.0, 1.0)), _norm_space(k1.get("space")))
            u = (f - f0) / span
            e = easing_apply(k0.get("ease"), u)
            space = _norm_space(k1.get("space")) if u >= 1.0 else _norm_space(k0.get("space"))
            out = []
            for key, default in (("pos", (0.0, 0.0, 0.0)), ("rot", (0.0, 0.0, 0.0)), ("scale", (1.0, 1.0, 1.0))):
                a = _kf_vec3(k0, key, default)
                b = _kf_vec3(k1, key, default)
                out.append([a[j] + (b[j] - a[j]) * e for j in range(3)])
            return out[0], out[1], out[2], space
    return (_kf_vec3(last, "pos", (0.0, 0.0, 0.0)), _kf_vec3(last, "rot", (0.0, 0.0, 0.0)),
            _kf_vec3(last, "scale", (1.0, 1.0, 1.0)), _norm_space(last.get("space")))


def mat3_rows(m):
    return [[m[i][j] for j in range(3)] for i in range(3)]


def mat_from_rows(rows):
    return Matrix((tuple(rows[0]), tuple(rows[1]), tuple(rows[2])))


def mat_from_columns(c0, c1, c2):
    return mat_from_rows(
        [(c0[0], c1[0], c2[0]), (c0[1], c1[1], c2[1]), (c0[2], c1[2], c2[2])]
    )


def euler_yxz_matrix(rx_deg, ry_deg, rz_deg):
    """R = Ry(ry) * Rx(rx) * Rz(rz), intrinsic YXZ, degrees (matches v2-motion-lib)."""
    rx, ry, rz = (math.radians(a) for a in (rx_deg, ry_deg, rz_deg))
    cx, sx = math.cos(rx), math.sin(rx)
    cy, sy = math.cos(ry), math.sin(ry)
    cz, sz = math.cos(rz), math.sin(rz)
    a00, a01, a02 = cz, -sz, 0.0
    a10, a11, a12 = cx * sz, cx * cz, -sx
    a20, a21, a22 = sx * sz, sx * cz, cx
    return mat_from_rows(
        [
            [cy * a00 + sy * a20, cy * a01 + sy * a21, cy * a02 + sy * a22],
            [a10, a11, a12],
            [-sy * a00 + cy * a20, -sy * a01 + cy * a21, -sy * a02 + cy * a22],
        ]
    )


def _euler_candidates(rows):
    """Canonical YXZ euler triple plus the 180-flip equivalent (degrees)."""
    m12 = clamp(rows[1][2], -1.0, 1.0)
    rx0 = math.degrees(math.asin(clamp(-m12, -1.0, 1.0)))
    if abs(m12) < 0.999999:
        ry0 = math.degrees(math.atan2(rows[0][2], rows[2][2]))
        rz0 = math.degrees(math.atan2(rows[1][0], rows[1][1]))
    else:
        rz0 = 0.0
        ry0 = math.degrees(math.atan2(-rows[2][0], rows[0][0]))
    return [(rx0, ry0, rz0), (180.0 - rx0, ry0 + 180.0, rz0 + 180.0)]


def euler_roundtrip_error(rows, euler_deg):
    rec = mat3_rows(euler_yxz_matrix(*euler_deg))
    err = 0.0
    for i in range(3):
        for j in range(3):
            err = max(err, abs(rec[i][j] - rows[i][j]))
    return err


def eulerize_series(mats, hinge=False, principal_only=False, box_end=True):
    """Globally smooth YXZ euler series via DP over equivalent triples.

    Candidates include per-component +-360deg shifts so genuinely winding paths
    stay continuous, but a unary penalty on |component| > 180deg plus F0/terminal
    magnitude costs keep the series principal unless continuity requires travel
    (no gratuitous +-360 residuals; F0 is re-based into [-180, 180] afterwards by
    the caller). Hinge bones (pure Rx) use direct atan2 extraction so ry/rz = 0.
    """
    frames_candidates = []
    for m in mats:
        rows = mat3_rows(m)
        if hinge:
            rx = math.degrees(math.atan2(-rows[1][2], rows[2][2]))
            bases = [(rx, 0.0, 0.0)]
            shift_sets = [(0.0, 0.0, 0.0)]
        else:
            # Wave-3: principal_only restricts to the principal base plus
            # +-360 shifts. The flip base creates whole segments in the
            # flipped form that cannot be converted back within any small
            # rotation tolerance; principal lifts may jump at true gimbal
            # crossings, which steer_euler_series then repairs into
            # transfer ramps at the crossing (where they are free).
            bases = _euler_candidates(rows)[:1] if principal_only else _euler_candidates(rows)
            shift_sets = [
                (kx, ky, kz)
                for kx in (-360.0, 0.0, 360.0)
                for ky in (-360.0, 0.0, 360.0)
                for kz in (-360.0, 0.0, 360.0)
            ]
        cands = []
        seen = set()
        for base in bases:
            for sh in shift_sets:
                cand = (base[0] + sh[0], base[1] + sh[1], base[2] + sh[2])
                key = tuple(round(v, 3) for v in cand)
                if key in seen:
                    continue
                seen.add(key)
                if euler_roundtrip_error(rows, cand) < 5e-3:
                    cands.append(cand)
        if not cands:
            _best = min(
                (euler_roundtrip_error(rows, cand) for base in bases for cand in [base]),
                default=-1.0,
            )
            raise AssertionError(
                f"No valid euler candidate for a frame matrix (frame idx {len(frames_candidates)}, "
                f"hinge={hinge}, principal={principal_only}, bestErr={_best:.4f}, rows={rows})"
            )
        frames_candidates.append(cands)
    # Wave-3: NO boxed-end constraints. Boxing the final frame forced DP to
    # pay one ~360deg branch switch somewhere mid-clip on winding paths
    # (e.g. basic_2 weapon rz -307deg jump). Continuity (transition cost)
    # plus the small F0 magnitude cost keep the series principal at F0 and
    # smoothly wound afterwards; the recovery tail is built separately and
    # lands on exact [0,0,0] by construction.

    def unary(cand):
        # Wave-3: no mid-clip magnitude penalty. The boxed principal ends
        # plus transition-step cost already govern winding; penalising
        # |v|>180 per frame incentivised DP to flip euler branches mid-clip
        # (180deg component jumps) on genuinely winding weapon paths.
        return 0.0

    n = len(mats)
    INF = float("inf")
    dp = [[INF] * len(c) for c in frames_candidates]
    parent = [[-1] * len(c) for c in frames_candidates]
    def _box_penalty(cand):
        # Soft principal-box penalty used at BOTH series ends: the lift must
        # start and end in [-180,180] per component (guard F0 / exact rest),
        # but a hard box forces a 360deg branch-switch jump mid-clip on
        # winding paths. With a soft penalty DP instead unwinds the wound
        # component gradually over the recovery tail (steps stay small).
        return 20.0 * sum(max(0.0, abs(v) - 180.001) ** 2 for v in cand)

    for j, cand in enumerate(frames_candidates[0]):
        dp[0][j] = 0.001 * sum(v * v for v in cand) + unary(cand) + _box_penalty(cand)
    for i in range(1, n):
        for j, cand in enumerate(frames_candidates[i]):
            best = INF
            best_k = -1
            for k, prev_cand in enumerate(frames_candidates[i - 1]):
                if dp[i - 1][k] == INF:
                    continue
                cost = dp[i - 1][k] + sum((cand[c] - prev_cand[c]) ** 2 for c in range(3))
                if cost < best:
                    best = cost
                    best_k = k
            dp[i][j] = best + unary(cand)
            parent[i][j] = best_k
    last = min(
        range(len(frames_candidates[-1])),
        key=lambda j: dp[-1][j]
        + 0.001 * sum(v * v for v in frames_candidates[-1][j])
        + (_box_penalty(frames_candidates[-1][j]) if box_end else 0.0),
    )
    chosen = [None] * n
    idx = last
    for i in range(n - 1, -1, -1):
        chosen[i] = frames_candidates[i][idx]
        idx = parent[i][idx] if i > 0 else idx
    return [list(c) for c in chosen]


def steer_euler_series(target_rows, e_list, tol_list=None, max_iter=200, convert_flip=True, pin_last_zero=True):
    """Guided-diffusion steering of an exact euler lift (Wave-3).

    DP lifts can contain ~180deg branch-switch jumps at YXZ gimbal
    crossings (|rx| ~ 90deg), where ry/rz are degenerate (only ry-rz
    matters at rx=+90, only ry+rz at rx=-90). Componentwise diffusion
    spreads such a jump into a gradual (ry,rz) transfer ramp across the
    crossing frames, but every accepted move must keep the rotation
    within tol_deg of the target matrix at that frame (bisection on the
    diffusion step). Near the singularity the transfer is (nearly)
    rotation-free, so the ramp forms there; far from it moves are
    rejected. Endpoints are pinned: frame 0 to its principal triple,
    final frame to exact [0,0,0]. Returns (steered_eulers, max_dev_deg).
    """
    n = len(e_list)
    if n < 3:
        return [list(e) for e in e_list], 0.0
    if tol_list is None:
        tol_list = [16.0] * n
    E = [list(e) for e in e_list]
    # Convert flip-form triples (|rx|>90) to principal form (exact same
    # rotations): DP lifts may run in flip form for whole segments, and
    # the principal F0 pin then creates a ~180deg boundary jump that
    # diffusion cannot ramp within tolerance. Principal init leaves only
    # genuine pole-crossing jumps, which ramp freely (transfer direction).
    for i in range(n):
        if convert_flip and abs(E[i][0]) > 90.0:
            E[i] = [
                wrap180(180.0 - E[i][0]),
                wrap180(E[i][1] + 180.0),
                wrap180(E[i][2] + 180.0),
            ]
    E[0] = [wrap180(v) for v in _euler_candidates(target_rows[0])[0]]
    if pin_last_zero:
        E[-1] = [0.0, 0.0, 0.0]
    # Forward-unwrap +-360 shifts from the pinned principal F0: converted
    # principal triples jump at ry/rz wraps; unwrapping makes the lift
    # continuous (windings preserved, terminal triple may be wound like
    # (0,0,360) when pin_last_zero is False for the quat-mode weapon).
    for i in range(1, n):
        for c in range(3):
            while E[i][c] - E[i - 1][c] > 180.0:
                E[i][c] -= 360.0
            while E[i][c] - E[i - 1][c] < -180.0:
                E[i][c] += 360.0

    def angle_at(e, rows):
        rec = mat3_rows(euler_yxz_matrix(*e))
        trc = sum(rec[k][j] * rows[k][j] for k in range(3) for j in range(3))
        return math.degrees(math.acos(clamp((trc - 1.0) / 2.0, -1.0, 1.0)))

    for _ in range(max_iter):
        src = [list(e) for e in E]
        max_change = 0.0
        for i in range(1, n - 1):
            i0 = max(0, i - 2)
            i4 = min(n - 1, i + 2)
            sm = [
                (src[i0][c] + 4.0 * src[i - 1][c] + 6.0 * src[i][c] + 4.0 * src[i + 1][c] + src[i4][c]) / 16.0
                for c in range(3)
            ]
            if max(abs(sm[c] - src[i][c]) for c in range(3)) < 1e-9:
                continue
            tol_i = tol_list[i]
            if tol_i <= 0.0:
                continue
            if angle_at(sm, target_rows[i]) <= tol_i:
                best = sm
            else:
                lo, hi = 0.0, 1.0
                for _b in range(10):
                    t = 0.5 * (lo + hi)
                    cand = [src[i][c] + t * (sm[c] - src[i][c]) for c in range(3)]
                    if angle_at(cand, target_rows[i]) <= tol_i:
                        lo = t
                    else:
                        hi = t
                best = [src[i][c] + lo * (sm[c] - src[i][c]) for c in range(3)]
            max_change = max(max_change, max(abs(best[c] - src[i][c]) for c in range(3)))
            E[i] = best
        if max_change < 0.02:
            break
    max_dev = 0.0
    for i in range(n):
        max_dev = max(max_dev, angle_at(E[i], target_rows[i]))
    return E, max_dev


def quat_of(m):
    q = m.to_quaternion()
    q.normalize()
    return q


def quat_slerp(qa, qb, t):
    if qa.dot(qb) < 0:
        qb = Quaternion((-qb.w, -qb.x, -qb.y, -qb.z))
    return qa.slerp(qb, clamp(t, 0.0, 1.0))


IDENTITY_Q = Quaternion((1.0, 0.0, 0.0, 0.0))


def norm_vec(v):
    n = v.length
    if n < 1e-12:
        return Vector((0.0, 0.0, 0.0))
    return v / n


def angle_between_deg(a, b):
    d = clamp(a.dot(b), -1.0, 1.0)
    return math.degrees(math.acos(d))


def median(vals):
    s = sorted(vals)
    return s[len(s) // 2] if s else 0.0


# ---------------------------------------------------------------------------
# Blender scene helpers
# ---------------------------------------------------------------------------

def clean_scene():
    bpy.ops.object.select_all(action="SELECT")
    bpy.ops.object.delete(use_global=False)
    for act in list(bpy.data.actions):
        bpy.data.actions.remove(act)
    for arm in list(bpy.data.armatures):
        bpy.data.armatures.remove(arm)
    for mesh in list(bpy.data.meshes):
        bpy.data.meshes.remove(mesh)


def find_armature():
    for obj in bpy.context.scene.objects:
        if obj.type == "ARMATURE":
            return obj
    raise RuntimeError("No armature after FBX import")


def collect_pose(arm):
    """Joint world positions (Blender) + pose-bone world rotation matrices.

    Bone matrices map bone-local axes to Blender world (columns are the local
    axes). They are converted to Studio space by LEFT multiplication only.
    """
    joints = {}
    mw = arm.matrix_world
    for name in JOINTS:
        pb = arm.pose.bones.get(name)
        if pb is not None:
            joints[name] = mw @ pb.head
    tail = arm.pose.bones.get("mixamorig:Spine2")
    if tail is not None:
        joints["SPINE2TAIL"] = mw @ tail.tail
    mats = {}
    for name in BONE_MATS:
        pb = arm.pose.bones.get(name)
        if pb is not None:
            m3 = (mw @ pb.matrix).to_3x3()
            try:
                m3 = m3.normalized()
            except Exception:
                pass
            mats[name] = m3
    return joints, mats


class ClipContext:
    """Per-clip conversion: dynamic M_b2s basis, TRUE mirror, yaw0 normalisation.

    Order (patrol P0-1): Studio coords on the UNMIRRORED skeleton -> ref_mat
    removes yaw0 -> optional Sx = diag(-1,+1,+1) reflection with full L/R label
    swap (SWAP_PAIRS). Bone matrices are LEFT-multiplied only:
      M_norm = ref_mat @ M_b2s @ m        (m: local axes -> Blender world)
    Mirrored bone matrices: Sx @ M_norm of the swapped partner bone.
    """

    def __init__(self, arm, mirror):
        self.arm = arm
        self.mirror = mirror
        mw = arm.matrix_world
        arm.data.pose_position = "REST"
        bpy.context.view_layer.update()

        def rest_head(name):
            b = arm.data.bones[name]
            return mw @ b.head_local

        hips = rest_head("mixamorig:Hips")
        head = rest_head("mixamorig:Head")
        la = rest_head("mixamorig:LeftArm")
        ra = rest_head("mixamorig:RightArm")
        x_axis = norm_vec(la - ra)
        y_axis = norm_vec(head - hips)
        z_axis = norm_vec(x_axis.cross(y_axis))
        x_axis = norm_vec(y_axis.cross(z_axis))
        self.m_b2s = mat_from_rows(
            [
                [x_axis.x, x_axis.y, x_axis.z],
                [y_axis.x, y_axis.y, y_axis.z],
                [z_axis.x, z_axis.y, z_axis.z],
            ]
        )
        det = self.m_b2s.determinant()
        assert det > 0.999, f"Invalid Blender->Studio basis determinant {det}"
        self.rest_basis = {"x": list(x_axis), "y": list(y_axis), "z": list(z_axis)}

        head_tail = mw @ arm.data.bones["mixamorig:Head"].tail_local
        fmin_proj = min(
            (mw @ arm.data.bones["mixamorig:LeftFoot"].head_local).dot(y_axis),
            (mw @ arm.data.bones["mixamorig:RightFoot"].head_local).dot(y_axis),
        )
        self.height_m = max(head_tail.dot(y_axis) - fmin_proj, 0.1)
        self.scale = 1.80 / self.height_m

        hb = arm.data.bones["mixamorig:Head"]
        rest_head_world = (mw @ hb.matrix_local).to_3x3()
        try:
            rest_head_world = rest_head_world.normalized()
        except Exception:
            pass
        self.head_rest_blender = rest_head_world

        arm.data.pose_position = "POSE"
        bpy.context.view_layer.update()
        self.mirror_mat = Matrix(((-1.0, 0.0, 0.0), (0.0, 1.0, 0.0), (0.0, 0.0, 1.0)))
        self.yaw0 = 0.0
        self.ref_mat = Matrix.Identity(3)
        self.head_rest_converted = None

    def studio_unorm(self, joints_b, mats_b):
        joints = {name: self.m_b2s @ p for name, p in joints_b.items()}
        mats = {name: self.m_b2s @ m for name, m in mats_b.items()}
        return joints, mats

    def set_yaw0_from_joints(self, joints_studio_unorm):
        """yaw0 from the UNMIRRORED pelvis at window start (patrol P0-1)."""
        hips = joints_studio_unorm["mixamorig:Hips"]
        up = norm_vec(joints_studio_unorm["mixamorig:Spine2"] - hips)
        left = norm_vec(
            joints_studio_unorm["mixamorig:LeftUpLeg"] - joints_studio_unorm["mixamorig:RightUpLeg"]
        )
        fwd = left.cross(up)
        # B-249c: yaw-spin sources (360 attacks) legitimately turn the
        # pelvis past 90deg at the yaw-reference peak frame; those clips
        # opt in via allowTurnedYawRef (assert stays strict by default).
        assert getattr(self, "allow_turned_yaw0", False) or left.dot(Vector((1.0, 0.0, 0.0))) > 0, "Studio +X must be character LEFT"
        self.yaw0 = math.atan2(fwd.x, fwd.z)
        self.ref_mat = euler_yxz_matrix(0.0, -math.degrees(self.yaw0), 0.0)
        rest_norm = self.ref_mat @ self.m_b2s @ self.head_rest_blender
        if self.mirror:
            rest_norm = self.mirror_mat @ rest_norm
        self.head_rest_converted = rest_norm

    def convert(self, joints_b, mats_b):
        """Blender world -> Studio (left-only) -> yaw0-normalised -> optional TRUE mirror."""
        joints_s, mats_s = self.studio_unorm(joints_b, mats_b)
        joints_n = {k: self.ref_mat @ v for k, v in joints_s.items()}
        mats_n = {k: self.ref_mat @ m for k, m in mats_s.items()}
        if not self.mirror:
            return joints_n, mats_n
        joints = {}
        for name, v in joints_n.items():
            out_name = SWAP_MAP.get(name, name)
            joints[out_name] = self.mirror_mat @ v
        mats = {}
        for name, m in mats_n.items():
            out_name = SWAP_MAP.get(name, name)
            mats[out_name] = self.mirror_mat @ m
        return joints, mats

    def head_world_delta(self, mats_converted):
        """World orientation delta of the head: R_cur @ R_rest.T (rest -> identity)."""
        return mats_converted["mixamorig:Head"] @ self.head_rest_converted.transposed()


# ---------------------------------------------------------------------------
# Anatomical local-frame extraction
# ---------------------------------------------------------------------------

class LimbState:
    def __init__(self):
        self.prev_x = {"rightArm": None, "leftArm": None, "rightLeg": None, "leftLeg": None}
        self.prev_yaw = None
        self.signs = {"rightArm": 1.0, "leftArm": 1.0, "rightLeg": 1.0, "leftLeg": 1.0}
        self.root_ref_yaw = None
        self.root_yaw_gain = 1.0


def _bend_x_axis(u_from, u_to, prev_x, fallback_x, sign, bone_hint=None):
    """Bend-plane axis. bone_hint (forearm bone-matrix X axis, converted) carries
    the anatomical humeral twist when the elbow straightens and the position-
    derived bend plane degenerates; blending toward it keeps the forearm frame
    locked to real pronation so the weapon-local path cannot wind a full turn.
    """
    cr = u_to.cross(u_from)
    mag = cr.length
    if prev_x is None:
        prev_x = fallback_x * sign
    if mag > 1e-9:
        xc = (cr / mag) * sign
        if xc.dot(prev_x) < 0:
            xc = -xc
        if bone_hint is not None:
            xb = bone_hint - u_from * bone_hint.dot(u_from)
            if xb.length > 1e-6:
                xb = norm_vec(xb)
                if xb.dot(prev_x) < 0:
                    xb = -xb
                w_pos = smoothstep((mag - 0.06) / 0.34)
                xc = norm_vec(xc * w_pos + xb * (1.0 - w_pos))
                if xc.length < 1e-9:
                    xc = xb
        w = smoothstep((mag - 0.08) / 0.17)
        x = norm_vec(xc * w + prev_x * (1.0 - w))
        if x.length < 1e-9:
            x = xc
    elif bone_hint is not None:
        xb = bone_hint - u_from * bone_hint.dot(u_from)
        if xb.length > 1e-6:
            xb = norm_vec(xb)
            if xb.dot(prev_x) < 0:
                xb = -xb
            x = xb
            if x.length < 1e-9:
                x = prev_x.copy()
        else:
            x = prev_x.copy()
    else:
        x = prev_x.copy()
    return x


def pose_locals(J, M, ctx, state, weapon_world_mat=None):
    """Returns dict bone -> local Matrix3 (pre-blend), plus helpers for weapon/recon."""
    hips = J["mixamorig:Hips"]
    spine_target = J.get("SPINE2TAIL", J["mixamorig:Neck"])
    y_body = norm_vec(spine_target - hips)
    x_raw = norm_vec(J["mixamorig:LeftShoulder"] - J["mixamorig:RightShoulder"])
    z_body = norm_vec(x_raw.cross(y_body))
    x_body = y_body.cross(z_body)
    r_body_w = mat_from_columns(x_body, y_body, z_body)

    yaw = math.atan2(r_body_w[0][2], r_body_w[2][2])
    if state.prev_yaw is not None:
        while yaw - state.prev_yaw > math.pi:
            yaw -= 2.0 * math.pi
        while yaw - state.prev_yaw < -math.pi:
            yaw += 2.0 * math.pi
    state.prev_yaw = yaw
    # Root-yaw repartition (Wave-3 knee gate): the root bone follows only
    # root_yaw_gain of the torso yaw travel from the ref frame; the body
    # bone absorbs the remainder (body-local ry). World poses of body,
    # arms and legs are unchanged (locals are recomputed against the
    # damped root), but leg-local forward measures (kneecap root-frame
    # z / advance) are taken against the damped root facing.
    if state.root_ref_yaw is None:
        state.root_ref_yaw = yaw
    yaw_root = state.root_ref_yaw + state.root_yaw_gain * (yaw - state.root_ref_yaw)
    r_root_w = euler_yxz_matrix(0.0, math.degrees(yaw_root), 0.0)
    body_local = r_root_w.transposed() @ r_body_w

    # Head: world delta (rest -> identity), local to body (patrol P0-3).
    d_head = ctx.head_world_delta(M)
    head_local = r_body_w.transposed() @ d_head

    locals_out = {"root": r_root_w, "body": body_local, "head": head_local}
    recon = {}

    for side, arm_name, fore_name, hand_name in (
        ("rightArm", "mixamorig:RightArm", "mixamorig:RightForeArm", "mixamorig:RightHand"),
        ("leftArm", "mixamorig:LeftArm", "mixamorig:LeftForeArm", "mixamorig:LeftHand"),
    ):
        sh, el, wr = J[arm_name], J[fore_name], J[hand_name]
        u_up = norm_vec(el - sh)
        u_fore = norm_vec(wr - el)
        bend = angle_between_deg(u_up, u_fore)
        fallback = Vector((r_body_w[0][0], r_body_w[1][0], r_body_w[2][0]))
        fore_bone_mat = M.get(fore_name)
        bone_hint = None
        if fore_bone_mat is not None:
            bone_hint = Vector((fore_bone_mat[0][0], fore_bone_mat[1][0], fore_bone_mat[2][0]))
        x_arm = _bend_x_axis(u_up, u_fore, state.prev_x[side], fallback, state.signs[side], bone_hint)
        state.prev_x[side] = x_arm.copy()
        y_arm = -u_up
        z_arm = norm_vec(x_arm.cross(y_arm))
        x_arm2 = y_arm.cross(z_arm)
        r_arm_w = mat_from_columns(x_arm2, y_arm, z_arm)
        locals_out[side] = r_body_w.transposed() @ r_arm_w

        # Pure hinge elbow (patrol P1-3): twist stays on the humerus / weapon.
        rx = -min(bend, 132.0)
        r_fore_local = euler_yxz_matrix(rx, 0.0, 0.0)
        fore_key = "rightForearm" if side == "rightArm" else "leftForearm"
        locals_out[fore_key] = r_fore_local
        recon_dir = r_arm_w @ (r_fore_local @ Vector((0.0, -1.0, 0.0)))
        recon[fore_key] = {"bend": bend, "dot": recon_dir.dot(u_fore)}
        if side == "rightArm":
            r_fore_w_right = r_arm_w @ r_fore_local

    root_x = Vector((r_root_w[0][0], r_root_w[1][0], r_root_w[2][0]))
    for side, up_name, leg_name, foot_name in (
        ("rightLeg", "mixamorig:RightUpLeg", "mixamorig:RightLeg", "mixamorig:RightFoot"),
        ("leftLeg", "mixamorig:LeftUpLeg", "mixamorig:LeftLeg", "mixamorig:LeftFoot"),
    ):
        hip, knee, ank = J[up_name], J[leg_name], J[foot_name]
        u_th = norm_vec(knee - hip)
        u_sh = norm_vec(ank - knee)
        bend = angle_between_deg(u_th, u_sh)
        x_th = _bend_x_axis(u_th, u_sh, state.prev_x[side], root_x, state.signs[side])
        state.prev_x[side] = x_th.copy()
        y_th = -u_th
        z_th = norm_vec(x_th.cross(y_th))
        x_th2 = y_th.cross(z_th)
        r_leg_w = mat_from_columns(x_th2, y_th, z_th)
        locals_out[side] = r_root_w.transposed() @ r_leg_w
        knee_rx = min(bend, 125.0)
        r_shin_local = euler_yxz_matrix(knee_rx, 0.0, 0.0)
        shin_key = "rightShin" if side == "rightLeg" else "leftShin"
        locals_out[shin_key] = r_shin_local
        recon_dir = r_leg_w @ (r_shin_local @ Vector((0.0, -1.0, 0.0)))
        recon[shin_key] = {"bend": bend, "dot": recon_dir.dot(u_sh)}

    if weapon_world_mat is not None:
        locals_out["weapon"] = r_fore_w_right.transposed() @ weapon_world_mat
    return locals_out, recon, r_body_w


# ---------------------------------------------------------------------------
# Weapon world-frame precompute (blade axis + cutting edge) per integer frame
# ---------------------------------------------------------------------------

def calibrate_blade_axis(series):
    """Pick the signed RightHand local axis that best matches the two-hand grip
    line while never pointing back up the forearm (patrol P0-2). Deterministic:
    score = median(axis.gripDir) - 0.5*max(0, median(axis.elbowUpDir)) over
    grip-close frames of the CONVERTED (normalised, possibly mirrored) series.
    """
    grip_dots = {a: [] for a in ("+X", "-X", "+Y", "-Y", "+Z", "-Z")}
    elbow_dots = {a: [] for a in grip_dots}
    for J, M in series:
        rh = J["mixamorig:RightHand"]
        lh = J["mixamorig:LeftHand"]
        el = J["mixamorig:RightForeArm"]
        gripv = rh - lh
        if gripv.length >= 0.45 or gripv.length < 1e-9:
            continue
        grip = norm_vec(gripv)
        elbow_up = norm_vec(el - rh)
        hm = M["mixamorig:RightHand"]
        for ci, cn in enumerate(("X", "Y", "Z")):
            ax = Vector((hm[0][ci], hm[1][ci], hm[2][ci]))
            grip_dots["+" + cn].append(ax.dot(grip))
            grip_dots["-" + cn].append(-ax.dot(grip))
            elbow_dots["+" + cn].append(ax.dot(elbow_up))
            elbow_dots["-" + cn].append(-ax.dot(elbow_up))
    best_label, best_score, best_stats = "+X", None, {}
    for label in grip_dots:
        if not grip_dots[label]:
            continue
        g = median(grip_dots[label])
        e = median(elbow_dots[label])
        score = g - 0.5 * max(0.0, e)
        best_stats[label] = {"gripMed": round(g, 3), "elbowUpMed": round(e, 3), "score": round(score, 3)}
        if best_score is None or score > best_score:
            best_label, best_score = label, score
    return best_label, best_stats


def calibrate_blade_axis_anatomical(series):
    """B-249c one-hand blade calibration: pick the signed RightHand axis
    most aligned with the forearm extension (wrist - elbow) by median dot.
    This is the anatomical finger/forearm axis for a one-hand dagger grip;
    it never points back up the forearm by construction (the winning axis
    maximises median(axis . awayDir)). Deterministic order on ties.
    """
    away_dots = {a: [] for a in ("+X", "-X", "+Y", "-Y", "+Z", "-Z")}
    for J, M in series:
        rh = J["mixamorig:RightHand"]
        el = J["mixamorig:RightForeArm"]
        away = rh - el
        if away.length < 1e-9:
            continue
        away = norm_vec(away)
        hm = M["mixamorig:RightHand"]
        for ci, cn in enumerate(("X", "Y", "Z")):
            ax = Vector((hm[0][ci], hm[1][ci], hm[2][ci]))
            away_dots["+" + cn].append(ax.dot(away))
            away_dots["-" + cn].append(-ax.dot(away))
    best_label, best_score = "+Y", None
    stats = {}
    for label in ("+X", "-X", "+Y", "-Y", "+Z", "-Z"):
        if not away_dots[label]:
            continue
        score = median(away_dots[label])
        stats[label] = {"awayMed": round(score, 3)}
        if best_score is None or score > best_score:
            best_label, best_score = label, score
    return best_label, stats


def blade_axis_vector(hand_mat, label):
    ci = "XYZ".index(label[1])
    ax = Vector((hand_mat[0][ci], hand_mat[1][ci], hand_mat[2][ci]))
    return ax if label[0] == "+" else -ax


def weapon_world_quats(series, is_axe, critical_idx=None, edge_mode="anatomical", world_cap=62.0, blade_mode="grip"):
    """series: list of (J, M) converted. Returns (quats, rh_positions, blade_label, edge_label).

    Blade: calibrated signed hand axis, blended toward the grip line when both
    hands are close (grip sign anchored to the previous blade, frame 0: axis).
    Edge: anatomical hand-bone axis (calibrated), pulled at most 35% toward the
    tip-velocity direction. prev_edge stores the POSITIVE (pre-axe) direction.
    blade_mode="anatomical" (B-249c one-hand sources): forearm-extension
    calibration with no grip-line blending (the left hand is a balance hand,
    never a second grip). Default "grip" preserves B-249a/B-249b exactly.
    """
    n = len(series)
    if blade_mode == "anatomical":
        blade_label, _stats = calibrate_blade_axis_anatomical(series)
    else:
        blade_label, _stats = calibrate_blade_axis(series)
    rh_positions = [J["mixamorig:RightHand"] for J, _ in series]
    blades = []
    prev_blade = None
    for J, M in series:
        axis = blade_axis_vector(M["mixamorig:RightHand"], blade_label)
        gripv = J["mixamorig:RightHand"] - J["mixamorig:LeftHand"]
        dist = gripv.length
        blade = axis.copy()
        if blade_mode != "anatomical" and dist < 0.45 and dist > 1e-9:
            grip = norm_vec(gripv)
            # Sign anchored to the previous blade (frame 0: the calibrated axis)
            # so the grip line can never flip against the blade mid-swing.
            ref = prev_blade if prev_blade is not None else axis
            if grip.dot(ref) < 0:
                grip = -grip
            w_grip = 0.55 * smoothstep((0.45 - dist) / 0.35)
            blade = norm_vec(axis * (1.0 - w_grip) + grip * w_grip)
            if blade.length < 1e-9:
                blade = axis.copy()
        if prev_blade is not None and blade.dot(prev_blade) < 0:
            blade = -blade
        blades.append(blade)
        prev_blade = blade.copy()
    tip_positions = [rh_positions[i] + blades[i] * 1.0 for i in range(n)]

    def tip_at(t):
        t = clamp(t, 0.0, float(n - 1))
        lo = int(math.floor(t))
        hi = min(lo + 1, n - 1)
        return tip_positions[lo] * (1.0 - (t - lo)) + tip_positions[hi] * (t - lo)

    # Per-frame tip velocities and edge-axis calibration (anatomical hand edge).
    vel_perps = []
    for i in range(n):
        tv = (tip_at(i + 0.5) - tip_at(i - 0.5)) * 30.0
        vel_perps.append(tv - blades[i] * tv.dot(blades[i]))
    edge_candidates = [s + a for a in "XYZ" if a != blade_label[1] for s in "+-"]
    edge_dots = {lab: [] for lab in edge_candidates}
    for i, (J, M) in enumerate(series):
        vp = vel_perps[i]
        if vp.length < 0.8:
            continue
        vdir = norm_vec(vp)
        for lab in edge_candidates:
            ax = blade_axis_vector(M["mixamorig:RightHand"], lab)
            perp = ax - blades[i] * ax.dot(blades[i])
            if perp.length > 1e-9:
                edge_dots[lab].append(norm_vec(perp).dot(vdir))
    edge_label = max(edge_candidates, key=lambda lab: median(edge_dots[lab]) if edge_dots[lab] else -9.0)

    quats = []
    prev_edge = None
    for i in range(n):
        blade = blades[i]
        vel_perp = vel_perps[i]
        hand_mat = series[i][1]["mixamorig:RightHand"]
        if edge_mode == "transport":
            # Parallel-transport edge fully aligned to tip velocity at speed
            # (proven geometry for the mirrored wide sweep).
            if prev_edge is None:
                base_edge = Vector((0.0, 1.0, 0.0))
                if abs(base_edge.dot(blade)) > 0.9:
                    base_edge = Vector((1.0, 0.0, 0.0))
                transported = norm_vec(base_edge - blade * base_edge.dot(blade))
            else:
                transported = norm_vec(prev_edge - blade * prev_edge.dot(blade))
                if transported.length < 1e-9:
                    transported = prev_edge.copy()
            if vel_perp.length > 1e-9:
                vel_dir = norm_vec(vel_perp)
                w = smoothstep((vel_perp.length - 0.15) / 0.6)
                edge = norm_vec(transported * (1.0 - w) + vel_dir * w)
                if edge.length < 1e-9:
                    edge = transported
            else:
                edge = transported
            y_pos = norm_vec(edge - blade * edge.dot(blade))
            if y_pos.length < 1e-9:
                y_pos = transported.copy()
        else:
            e_ax = blade_axis_vector(hand_mat, edge_label)
            e_hand = norm_vec(e_ax - blade * e_ax.dot(blade))
            if prev_edge is not None and e_hand.length > 1e-9 and e_hand.dot(prev_edge) < 0:
                e_hand = -e_hand
            if e_hand.length < 1e-9:
                e_hand = prev_edge.copy() if prev_edge is not None else Vector((0.0, 1.0, 0.0))
            if vel_perp.length > 1e-9:
                # Positive convention: y_pos (pre-axe-negation) tracks the tip
                # velocity direction for both weapons; the axe flips at y_w.
                vel_dir = norm_vec(vel_perp)
                # Anatomical anchor (<=35% pull), with a velocity rescue only on
                # fast hitbox-critical frames where the hand edge lags velocity.
                w_vel = 0.35 * smoothstep((vel_perp.length - 0.15) / 0.6)
                if (
                    critical_idx is not None
                    and i in critical_idx
                    and e_hand.dot(vel_dir) < 0.5
                    and vel_perp.length > 2.5
                ):
                    w_vel = max(w_vel, 1.0 * smoothstep((vel_perp.length - 0.15) / 0.6))
                edge = norm_vec(e_hand * (1.0 - w_vel) + vel_dir * w_vel)
                if edge.length < 1e-9:
                    edge = e_hand.copy()
            else:
                edge = e_hand.copy()
            y_pos = norm_vec(edge - blade * edge.dot(blade))
            if y_pos.length < 1e-9:
                y_pos = e_hand.copy()
        y_w = -y_pos if is_axe else y_pos
        x_w = y_w.cross(blade)
        y_w2 = blade.cross(x_w)
        w_mat = mat_from_columns(x_w, y_w2, blade)
        q = quat_of(w_mat)
        if quats and q.dot(quats[-1]) < 0:
            q = Quaternion((-q.w, -q.x, -q.y, -q.z))
        quats.append(q)
        prev_edge = y_pos.copy()
    # SO(3) rate limiter: cap per-integer-frame world rotation so edge-
    # alignment turnarounds can never whip the blade (lag <=1 frame at
    # isolated peaks, zero lag during constant-direction sweeps). The decode
    # local limiter below is the binding gate for output SO(3) steps.
    limited = quats[:]
    for i in range(1, n):
        d = clamp(abs(limited[i - 1].dot(quats[i])), 0.0, 1.0)
        ang = math.degrees(2.0 * math.acos(d))
        if ang > world_cap:
            limited[i] = quat_slerp(limited[i - 1], quats[i], world_cap / ang)
    smoothed = limited
    for _pass in range(2):
        prev_pass = smoothed[:]
        for i in range(n):
            q = prev_pass[i]
            if i > 0:
                q = quat_slerp(q, prev_pass[i - 1], 0.12)
            if i < n - 1:
                q = quat_slerp(q, prev_pass[i + 1], 0.12)
            smoothed[i] = q
    return smoothed, rh_positions, blade_label, edge_label


def quat_at(quats, frames, t):
    if t <= frames[0]:
        return quats[0]
    if t >= frames[-1]:
        return quats[-1]
    for i in range(len(frames) - 1):
        if frames[i] <= t <= frames[i + 1]:
            span = max(1e-9, frames[i + 1] - frames[i])
            return quat_slerp(quats[i], quats[i + 1], (t - frames[i]) / span)
    return quats[-1]


# ---------------------------------------------------------------------------
# FK port (metrics + grounding) — mirrors v2-motion-lib.mjs exactly
# ---------------------------------------------------------------------------

def _mv(m, v):
    return [
        m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2],
        m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2],
        m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2],
    ]


def _mul(a, b):
    return [
        [sum(a[i][k] * b[k][j] for k in range(3)) for j in range(3)]
        for i in range(3)
    ]


def _rot_yxz(rot_deg):
    return mat3_rows(euler_yxz_matrix(rot_deg[0], rot_deg[1], rot_deg[2]))


def _add(a, b):
    return [a[0] + b[0], a[1] + b[1], a[2] + b[2]]


def apply_root_transform(root_pos, root_rot, x, y, z):
    rot = _mv(_rot_yxz(root_rot), [x, y - ROOT_PIVOT_Y, z])
    return [root_pos[0] + rot[0], ROOT_PIVOT_Y + root_pos[1] + rot[1], root_pos[2] + rot[2]]


def compute_foot_world(root_pos, root_rot, hip_x, leg_rot, shin_rot):
    r_shin = _rot_yxz(shin_rot)
    r_leg = _rot_yxz(leg_rot)
    in_shin = _mv(r_shin, [0.0, -0.375, 0.0])
    foot_in_thigh = _mv(r_leg, [in_shin[0], -0.375 + in_shin[1], in_shin[2]])
    return apply_root_transform(
        root_pos, root_rot, hip_x + foot_in_thigh[0], 0.75 + foot_in_thigh[1], foot_in_thigh[2]
    )


def eval_clip_bone(clip, bone, frame_f):
    track = clip["bones"][bone]
    if frame_f <= track[0]["frame"]:
        k = track[0]
        return list(k["pos"]), list(k["rot"])
    if frame_f >= track[-1]["frame"]:
        k = track[-1]
        return list(k["pos"]), list(k["rot"])
    for i in range(len(track) - 1):
        a, b = track[i], track[i + 1]
        if a["frame"] <= frame_f <= b["frame"]:
            t = (frame_f - a["frame"]) / max(1, b["frame"] - a["frame"])
            pos = [a["pos"][j] + (b["pos"][j] - a["pos"][j]) * t for j in range(3)]
            rot = [a["rot"][j] + (b["rot"][j] - a["rot"][j]) * t for j in range(3)]
            return pos, rot
    k = track[-1]
    return list(k["pos"]), list(k["rot"])


def _chain(clip, frame_f):
    rp, rr = eval_clip_bone(clip, "root", frame_f)
    bp, br = eval_clip_bone(clip, "body", frame_f)
    ap, ar = eval_clip_bone(clip, "rightArm", frame_f)
    fp, fr = eval_clip_bone(clip, "rightForearm", frame_f)
    wp, wr = eval_clip_bone(clip, "weapon", frame_f)
    r_root = _rot_yxz(rr)
    r_body = _mul(r_root, _rot_yxz(br))
    r_arm = _mul(r_body, _rot_yxz(ar))
    r_fore = _mul(r_arm, _rot_yxz(fr))
    r_weap = _mul(r_fore, _rot_yxz(wr))
    return rp, rr, bp, ap, ar, fp, fr, wp, wr, r_root, r_body, r_arm, r_fore, r_weap


def _to_world(rp, rr, p_rootframe):
    return apply_root_transform(rp, rr, p_rootframe[0], p_rootframe[1], p_rootframe[2])


def fk_weapon_tip_and_edge(clip, frame_f):
    rp, rr, bp, ap, ar, fp, fr, wp, wr, r_root, r_body, r_arm, r_fore, r_weap = _chain(clip, frame_f)

    def chain(p_weapon):
        p_fore = _add(_add([WEAPON_OFFSET[0], WEAPON_OFFSET[1], WEAPON_OFFSET[2]], wp), _mv(_rot_yxz(wr), p_weapon))
        p_arm = _add(_add([0.0, -0.25, 0.0], fp), _mv(_rot_yxz(fr), p_fore))
        p_body = _add(_add([-0.375, 0.625, 0.0], ap), _mv(_rot_yxz(ar), p_arm))
        p_root = _add(_add([0.0, 0.75, 0.0], bp), _mv(_rot_yxz(br_of(clip, frame_f)), p_body))
        return _to_world(rp, rr, p_root)

    tip = chain([0.0, 0.0, 1.05])
    edge_y = _mv(r_weap, [0.0, 1.0, 0.0])
    return tip, [1.0, 0.0, 0.0], edge_y, r_weap


def br_of(clip, frame_f):
    _, br = eval_clip_bone(clip, "body", frame_f)
    return br


def fk_wrist_elbow_body(clip, frame_f):
    """Returns (wristWorld, elbowWorld, bodyOriginWorld, bodyFwdWorld, r_weap, bladeWorld)."""
    rp, rr, bp, ap, ar, fp, fr, wp, wr, r_root, r_body, r_arm, r_fore, r_weap = _chain(clip, frame_f)
    _, br = eval_clip_bone(clip, "body", frame_f)
    # elbow (forearm origin) in arm space, then to root frame.
    p_arm_elbow = _add([0.0, -0.25, 0.0], fp)
    p_body_elbow = _add(_add([-0.375, 0.625, 0.0], ap), _mv(_rot_yxz(ar), p_arm_elbow))
    p_root_elbow = _add(_add([0.0, 0.75, 0.0], bp), _mv(_rot_yxz(br), p_body_elbow))
    elbow_w = _to_world(rp, rr, p_root_elbow)
    # wrist (hand origin = weapon anchor) in forearm space.
    p_fore_wrist = _add([WEAPON_OFFSET[0], WEAPON_OFFSET[1], WEAPON_OFFSET[2]], wp)
    p_arm_wrist = _add(p_arm_elbow, _mv(_rot_yxz(fr), p_fore_wrist))
    p_body_wrist = _add(_add([-0.375, 0.625, 0.0], ap), _mv(_rot_yxz(ar), p_arm_wrist))
    p_root_wrist = _add(_add([0.0, 0.75, 0.0], bp), _mv(_rot_yxz(br), p_body_wrist))
    wrist_w = _to_world(rp, rr, p_root_wrist)
    body_origin_w = _to_world(rp, rr, _add([0.0, 0.75, 0.0], bp))
    body_fwd_w = _mv(_mul(r_root, _rot_yxz(br)), [0.0, 0.0, 1.0])
    blade_w = _mv(r_weap, [0.0, 0.0, 1.0])
    return wrist_w, elbow_w, body_origin_w, body_fwd_w, r_weap, blade_w


def fk_left_wrist(clip, frame_f):
    """Left wrist (hand origin) world position via the left arm chain."""
    rp, rr = eval_clip_bone(clip, "root", frame_f)
    bp, br = eval_clip_bone(clip, "body", frame_f)
    ap, ar = eval_clip_bone(clip, "leftArm", frame_f)
    fp, fr = eval_clip_bone(clip, "leftForearm", frame_f)
    p_fore_wrist = [WEAPON_OFFSET[0], WEAPON_OFFSET[1], WEAPON_OFFSET[2]]
    p_arm_wrist = _add(_add([0.0, -0.25, 0.0], fp), _mv(_rot_yxz(fr), p_fore_wrist))
    p_body_wrist = _add(_add([0.375, 0.625, 0.0], ap), _mv(_rot_yxz(ar), p_arm_wrist))
    p_root_wrist = _add(_add([0.0, 0.75, 0.0], bp), _mv(_rot_yxz(br), p_body_wrist))
    return _to_world(rp, rr, p_root_wrist)


def fk_knee_z_rootframe(clip, frame_f):
    rp, rr = eval_clip_bone(clip, "root", frame_f)
    out = {}
    for side, hip_x, leg_bone, shin_bone in (
        ("right", -0.125, "rightLeg", "rightShin"),
        ("left", 0.125, "leftLeg", "leftShin"),
    ):
        _, lr = eval_clip_bone(clip, leg_bone, frame_f)
        thigh = _mv(_rot_yxz(lr), [0.0, -0.375, 0.0])
        out[side] = thigh[2]
    return out


def fk_knee_minus_foot_rootframe(clip, frame_f):
    """Per-leg (kneeZ - footZ) in root frame: how far the kneecap drives ahead
    of its own foot — the backwards-leg detector (patrol threshold 0.15)."""
    out = {}
    for side, leg_bone, shin_bone in (
        ("right", "rightLeg", "rightShin"),
        ("left", "leftLeg", "leftShin"),
    ):
        _, lr = eval_clip_bone(clip, leg_bone, frame_f)
        _, sr = eval_clip_bone(clip, shin_bone, frame_f)
        thigh = _mv(_rot_yxz(lr), [0.0, -0.375, 0.0])
        in_shin = _mv(_rot_yxz(sr), [0.0, -0.375, 0.0])
        foot_thigh = _mv(_rot_yxz(lr), [in_shin[0], -0.375 + in_shin[1], in_shin[2]])
        out[side] = thigh[2] - foot_thigh[2]
    return out


def fk_tip_root_z(clip, frame_f):
    tip, _, _, _ = fk_weapon_tip_and_edge(clip, frame_f)
    rp, rr = eval_clip_bone(clip, "root", frame_f)
    r_root = _rot_yxz(rr)
    rel = [tip[i] - [rp[0], ROOT_PIVOT_Y + rp[1], rp[2]][i] for i in range(3)]
    # R_root is orthonormal: transpose = inverse.
    rt = [[r_root[j][i] for j in range(3)] for i in range(3)]
    local = _mv(rt, rel)
    return local[2], tip[2]


def fk_min_foot_y(clip, frame_f):
    rp, rr = eval_clip_bone(clip, "root", frame_f)
    _, rlr = eval_clip_bone(clip, "rightLeg", frame_f)
    _, rsr = eval_clip_bone(clip, "rightShin", frame_f)
    _, llr = eval_clip_bone(clip, "leftLeg", frame_f)
    _, lsr = eval_clip_bone(clip, "leftShin", frame_f)
    fr = compute_foot_world(rp, rr, -0.125, rlr, rsr)
    fl = compute_foot_world(rp, rr, 0.125, llr, lsr)
    return min(fr[1], fl[1]), fr, fl


# ---------------------------------------------------------------------------
# Per-clip retarget
# ---------------------------------------------------------------------------

def warp_mapping(win0, win1, anchors, total):
    """anchors: [(src, dst)] refined. Returns list src_t for dst frames 0..total."""
    pts = [(win0, 0)]
    pts += sorted(anchors)
    pts.append((win1, total))
    src_series = []
    for f in range(total + 1):
        val = float(win1)
        for i in range(len(pts) - 1):
            s0, d0 = pts[i]
            s1, d1 = pts[i + 1]
            if d0 <= f <= d1:
                t = 0.0 if d1 == d0 else (f - d0) / (d1 - d0)
                val = s0 + (s1 - s0) * t
                break
        src_series.append(val)
    for _ in range(2):
        sm = src_series[:]
        for i in range(1, len(sm) - 1):
            sm[i] = 0.25 * src_series[i - 1] + 0.5 * src_series[i] + 0.25 * src_series[i + 1]
        for s_anchor, d_anchor in pts:
            if 0 <= d_anchor <= total:
                err = s_anchor - sm[d_anchor]
                for j in range(total + 1):
                    dist = abs(j - d_anchor)
                    span = 6
                    if dist < span:
                        sm[j] += err * (1.0 - dist / span)
        src_series = sm
    out = []
    prev = float(win0)
    for v in src_series:
        v = clamp(v, float(win0), float(win1))
        v = max(v, prev)
        out.append(v)
        prev = v
    out[0] = float(win0)
    out[-1] = float(win1)
    return out


def retarget_clip(spec_in, manifest_cfg, fbx_dir, backup_dir):
    spec = dict(spec_in)
    profile = spec.get("profile", "")
    assert profile == "" or profile in PROFILE_DEFAULTS, f"{spec.get('clipId', '?')}: unknown profile {profile!r}"
    for _k, _v in PROFILE_DEFAULTS.get(profile, {}).items():
        spec.setdefault(_k, _v)
    clip_id = spec["clipId"]
    fbx_path = os.path.join(fbx_dir, spec["fbx"])
    assert os.path.isfile(fbx_path), f"Missing FBX {fbx_path}"
    win0, win1 = int(spec["window"][0]), int(spec["window"][1])
    mirror = bool(spec["mirror"])

    # Immutable original (hand-authored) — NEVER the output file (patrol P0-4).
    orig_path = os.path.join(backup_dir, f"{clip_id}.json")
    assert os.path.isfile(orig_path), f"Missing immutable backup {orig_path}"
    with open(orig_path, "r", encoding="utf-8") as fh:
        original = json.load(fh)
    total = int(original["totalFrames"])
    weapon_kind = original.get("weapon", "")
    # B-249d: the SCYTHE blade is -Y like the AXE edge (viewer3d.js
    # buildVoxelReaperScythe: pole +Z real -0.45..+0.93 / hub +0.95; curved
    # blade box centres y=-0.12..-0.58, solid -0.02..-0.63 on the -Y side).
    # is_axe was True only for AXE before, so every existing AXE /
    # GREATSWORD / DAGGER path stays bit-identical; SCYTHE now joins the
    # positive-direction (pre-negation) edge transport + -Y verify edge.
    # B-249e MACE: symmetric blunt head, no single edge; is_axe stays
    # False (edge roll is telemetry in verify_clip via _is_mace) and
    # the +Z tip axis is calibrated per clip as for every weapon.
    # B-249f STAFF: buildVoxelArcaneStaff is a +Z shaft (centre z=+0.25,
    # base -0.38, collar +0.72) with +-X/+-Y symmetric cradle prongs
    # (+-0.09 at z=0.88) around a crystal orb (0.14 cube at z=0.98, tip
    # z=1.08) - no single cutting edge either. is_axe stays False (edge
    # roll is telemetry in verify_clip via _is_staff); is_axe remains
    # ("AXE", "SCYTHE") only.
    # B-249g CROSSBOW: viewer3d.js buildVoxelCrossbow is a symmetric
    # limbed body with no single cutting edge (+Z stock centre z=0.16,
    # +-X prod 0.62 wide at z=0.38, string along +-X, loaded bolt +Z tip
    # z=0.52) - is_axe stays False and the edge dot is telemetry in
    # verify_clip via _is_crossbow (same treatment as MACE/STAFF).
    # DIAMOND_SWORD keeps is_axe=False with the strict +Y edge gate.
    is_axe = weapon_kind in ("AXE", "SCYTHE")
    hb_frames = [(int(h["startFrame"]), int(h["endFrame"])) for h in original["hitboxes"]]
    # B-249d scythe_buff: hitboxes=[] self-buff clips carry an explicit
    # manifest actionWindow [start, end] that substitutes the hitbox
    # windows for rec_start / critical frames / boost tapers / steering
    # tolerances (verify_clip re-derives it from info). Empty for every
    # hitbox clip: hb_frames_eff == hb_frames, so no behaviour change.
    _action_window = spec.get("actionWindow")
    if _action_window is not None:
        assert len(_action_window) == 2, f"{clip_id}: actionWindow must be [start, end]"
        _action_window = [int(_action_window[0]), int(_action_window[1])]
        assert 0 <= _action_window[0] <= _action_window[1] <= total, \
            f"{clip_id}: actionWindow {_action_window} outside [0, {total}]"
    hb_frames_eff = hb_frames if hb_frames else (
        [(_action_window[0], _action_window[1])] if _action_window else []
    )
    assert hb_frames_eff, f"{clip_id}: no hitboxes and no actionWindow (profile {profile!r})"
    min_hb_start = min(s for s, _ in hb_frames_eff)
    max_hb_end = max(e for _, e in hb_frames_eff)
    rec_start = max_hb_end + int(spec.get("recStartOffset", 2))
    assert rec_start < total, f"{clip_id}: recovery start {rec_start} >= total {total}"

    clean_scene()
    bpy.ops.import_scene.fbx(filepath=fbx_path)
    arm = find_armature()
    scene = bpy.context.scene
    native_fps = scene.render.fps / max(1.0, scene.render.fps_base)
    ctx = ClipContext(arm, mirror)
    ctx.allow_turned_yaw0 = bool(spec.get("allowTurnedYawRef", False))

    act = arm.animation_data.action if arm.animation_data else None
    fmin, fmax = [int(round(v)) for v in act.frame_range]
    assert win0 >= fmin and win1 <= fmax, f"{clip_id}: window outside action range"

    pad_lo, pad_hi = max(fmin, win0 - 2), min(fmax, win1 + 2)
    int_frames = list(range(pad_lo, pad_hi + 1))
    raw_series = []
    for f in int_frames:
        scene.frame_set(f)
        bpy.context.view_layer.update()
        raw_series.append(collect_pose(arm))
    idx0 = int_frames.index(win0)
    # B-249b jump_slam grounded takeoff: the window may start at the grounded
    # pre-takeoff stance while the yaw reference stays at the leap apex frame
    # (yawRefSrcFrame), preserving the hitbox-interval world orientation of
    # the apex-start warp. Default: yaw reference = win0 (B-249a behaviour).
    _yaw_ref_src = int(spec.get("yawRefSrcFrame", win0))
    assert _yaw_ref_src in int_frames, f"{clip_id}: yawRefSrcFrame {_yaw_ref_src} outside sampled frames"
    prelim_joints, _ = raw_series[int_frames.index(_yaw_ref_src)]
    studio_unorm_win0, _ = ctx.studio_unorm(prelim_joints, {})
    ctx.set_yaw0_from_joints(studio_unorm_win0)

    series = []
    for jb, mb in raw_series:
        series.append(ctx.convert(jb, mb))

    # Mirror eligibility: true two-handed clips only (gripDist < 0.40 everywhere).
    grip_dists = [
        (J["mixamorig:RightHand"] - J["mixamorig:LeftHand"]).length
        for f, (J, _) in zip(int_frames, series)
        if win0 <= f <= win1
    ]
    grip_max = max(grip_dists) if grip_dists else 0.0
    # B-249c: true spatial mirroring stays available to one-hand clips
    # (the left hand is a balance hand, so grip distance is meaningless
    # there); two-handed clips keep the strict gripMax < 0.40 eligibility.
    _is_one_hand_profile = profile.startswith("one_hand_")
    if mirror:
        assert _is_one_hand_profile or grip_max < 0.40, f"{clip_id}: mirror on non-two-handed clip gripMax={grip_max:.3f}"

    rh = [J["mixamorig:RightHand"] for J, _ in series]
    speeds_raw = {}
    for i, f in enumerate(int_frames):
        a = rh[max(0, i - 1)]
        b = rh[min(len(rh) - 1, i + 1)]
        speeds_raw[f] = (b - a).length * native_fps / (2.0 if 0 < i < len(rh) - 1 else 1.0)
    smoothed = {}
    for f in int_frames:
        vals = [speeds_raw[g] for g in (f - 1, f, f + 1) if g in speeds_raw]
        smoothed[f] = sum(vals) / len(vals)

    refined_anchors = []
    for anchor in spec["peakAnchors"]:
        src_nom = int(anchor["srcFrame"])
        if anchor.get("exact"):
            # Exact warp anchor (Wave-3): no peak re-refinement, dst timing is
            # placed deliberately (apex/peak/settle phasing per clip).
            refined_anchors.append((src_nom, int(anchor["dstFrame"])))
            continue
        best_f, best_v = src_nom, -1.0
        for f in range(src_nom - 3, src_nom + 4):
            if f in smoothed and smoothed[f] > best_v:
                best_f, best_v = f, smoothed[f]
        refined_anchors.append((best_f, int(anchor["dstFrame"])))
    refined_anchors.sort(key=lambda p: p[1])

    src_series = warp_mapping(win0, win1, refined_anchors, total)
    critical_idx = set()
    for idx_f, f in enumerate(int_frames):
        for dst in range(max(0, min_hb_start - 2), min(total, max_hb_end + 2) + 1):
            if abs(src_series[dst] - f) <= 1.5:
                critical_idx.add(idx_f)
                break
    blade_mode = str(spec.get("bladeAxisMode", "grip"))
    assert blade_mode in ("grip", "anatomical"), f"{clip_id}: unknown bladeAxisMode {blade_mode!r}"
    weap_quats, _, blade_label, edge_label = weapon_world_quats(
        series, is_axe, critical_idx,
        edge_mode=spec.get("edgeMode", "anatomical"),
        world_cap=float(spec.get("worldCapDeg", 62.0)),
        blade_mode=blade_mode,
    )
    min_foot_series = {
        f: min(J["mixamorig:RightFoot"].y, J["mixamorig:LeftFoot"].y)
        for f, (J, _) in zip(int_frames, series)
        if win0 <= f <= win1
    }
    sorted_feet = sorted(min_foot_series.values())
    ground0 = sorted_feet[max(0, int(0.05 * len(sorted_feet)))] if sorted_feet else 0.0
    hips_ref = series[idx0][0]["mixamorig:Hips"].copy()

    # Sign selection for limb bend axes (maximise median reconstruction).
    root_gain = float(spec.get("rootYawGain", 1.0))
    recon_samples = {"rightForearm": [], "leftForearm": [], "rightShin": [], "leftShin": []}
    sign_state = LimbState()
    sign_state.root_yaw_gain = root_gain
    for (J, M) in series:
        _, recon, _ = pose_locals(J, M, ctx, sign_state)
        for k, v in recon.items():
            if v["bend"] > 15.0:
                recon_samples[k].append(v["dot"])
    limb_of = {
        "rightForearm": "rightArm", "leftForearm": "leftArm",
        "rightShin": "rightLeg", "leftShin": "leftLeg",
    }
    chosen_signs = dict(sign_state.signs)
    for bone_key, samples in recon_samples.items():
        if samples and median(samples) < 0.5:
            chosen_signs[limb_of[bone_key]] = -1.0
    if any(v < 0 for v in chosen_signs.values()):
        final_state = LimbState()
        final_state.root_yaw_gain = root_gain
        final_state.signs = dict(chosen_signs)
        recon_samples = {"rightForearm": [], "leftForearm": [], "rightShin": [], "leftShin": []}
        for (J, M) in series:
            _, recon2, _ = pose_locals(J, M, ctx, final_state)
            for k, v in recon2.items():
                if v["bend"] > 15.0:
                    recon_samples[k].append(v["dot"])

    # Snapshot bend-axis/yaw state just BEFORE win0 with the chosen signs.
    snap_state = LimbState()
    snap_state.root_yaw_gain = root_gain
    snap_state.signs = dict(chosen_signs)
    state0_snapshot = None
    for idx, (J, M) in enumerate(series):
        if int_frames[idx] == win0:
            state0_snapshot = {
                "prev_x": dict(snap_state.prev_x),
                "prev_yaw": snap_state.prev_yaw,
                "root_ref_yaw": snap_state.root_ref_yaw,
            }
            break
        pose_locals(J, M, ctx, snap_state)
    if state0_snapshot is None:
        state0_snapshot = {"prev_x": {k: None for k in snap_state.prev_x}, "prev_yaw": None, "root_ref_yaw": None}

    # Wave-3: keyframe EVERY integer frame (runtime interpolates linearly in
    # euler components, so 1-frame intervals keep linear-vs-SLERP deviation
    # and component steps small even through gimbal neighbourhoods).
    dst_frames = list(range(0, total + 1))
    decode_frames = dst_frames
    root_cap = float(spec.get("rootPosCap", 0.55))
    # Radial horizontal cap (pre-rounding): hypot(x, z) <= cap-0.002 guarantees
    # the post-3-decimal-rounding hypot stays <= cap strictly. For the
    # B-249a default cap (0.55) this is exactly the historical 0.548 bound.
    root_radial_cap = root_cap - 0.002 if root_cap > 0.55 else min(root_cap, 0.548)

    out_state = LimbState()
    out_state.root_yaw_gain = root_gain
    out_state.root_ref_yaw = state0_snapshot.get("root_ref_yaw")
    out_state.signs = dict(chosen_signs)
    out_state.prev_x = dict(state0_snapshot["prev_x"])
    out_state.prev_yaw = state0_snapshot["prev_yaw"]

    bone_mats_series = {b: [] for b in BONES}
    root_xz_series = []
    lift_series = []
    speed_at_dst = []

    for df in decode_frames:
        src_t = src_series[df]
        base = int(math.floor(src_t))
        frac = src_t - base
        scene.frame_set(int(clamp(base, fmin, fmax)), subframe=float(frac))
        bpy.context.view_layer.update()
        jb, mb = collect_pose(arm)
        J, M = ctx.convert(jb, mb)
        wq = quat_at(weap_quats, int_frames, src_t)
        locals_d, _, _ = pose_locals(J, M, ctx, out_state, weapon_world_mat=wq.to_matrix())
        for bone in BONES:
            if bone == "leftWeapon":
                bone_mats_series[bone].append(Matrix.Identity(3))
            else:
                bone_mats_series[bone].append(locals_d[bone])
        hips_now = J["mixamorig:Hips"]
        dxz = Vector((hips_now.x - hips_ref.x, 0.0, hips_now.z - hips_ref.z)) * ctx.scale
        _xz = [clamp(dxz.x, -root_cap, root_cap), clamp(dxz.z, -root_cap, root_cap)]
        _xz_mag = math.hypot(_xz[0], _xz[1])
        if _xz_mag > root_radial_cap:
            _xz = [_xz[0] * root_radial_cap / _xz_mag, _xz[1] * root_radial_cap / _xz_mag]
        root_xz_series.append(_xz)
        min_foot = min(J["mixamorig:RightFoot"].y, J["mixamorig:LeftFoot"].y)
        lift_m = max(0.0, (min_foot - ground0) * ctx.scale)
        # Per-clip lift ramp (default = historical 0.10/0.08): jump_slam
        # grounded-takeoff warps sharpen the ramp so transition keys skip
        # the (0.002, 0.015)m lift band the keyframe grounded gate samples.
        w_lift = smoothstep(
            (lift_m - float(spec.get("liftRampLo", 0.10))) / float(spec.get("liftRampHi", 0.08))
        )
        lift_series.append(lift_m * w_lift)
        lo = int(clamp(math.floor(src_t), int_frames[0], int_frames[-1]))
        hi = min(lo + 1, int_frames[-1])
        t01 = clamp(src_t - lo, 0.0, 1.0)
        sp = smoothed.get(lo, 0.0) * (1 - t01) + smoothed.get(hi, 0.0) * t01
        speed_at_dst.append(sp)

    # Wave-3: guard-pose lead-in at F0 + euler-space recovery to exact rest
    # from rec_start to totalFrames (see the euler construction below).
    def _trap_profile(t):
        # Trapezoid-velocity ease (peak 1.25x mean vs smoothstep 1.5x).
        t = clamp(t, 0.0, 1.0)
        a = 0.2
        if t <= 0.0:
            return 0.0
        if t >= 1.0:
            return 1.0
        if t < a:
            integ = t * t / (2.0 * a)
        elif t <= 1.0 - a:
            integ = a / 2.0 + (t - a)
        else:
            u = t - (1.0 - a)
            integ = a / 2.0 + (1.0 - 2.0 * a) + (u - u * u / (2.0 * a))
        return integ / (1.0 - a)

    def rec_weight(df):
        if df <= rec_start:
            return 0.0
        return _trap_profile((df - rec_start) / max(1, total - rec_start))

    def rec_t(df):
        # Simultaneous linear recovery progress (peak velocity = mean rate;
        # the componentwise blend into the representative path in the
        # recovery construction smooths the onset at rec_start).
        return clamp((df - rec_start) / max(1, total - rec_start), 0.0, 1.0)

    def bone_rec_w(bone, df):
        if spec.get("recLinear", False):
            return rec_t(df)
        # Per-bone trapezoid recovery progress. Default: staggered windows
        # (weapon first, arms, body/legs, root last) to avoid simultaneous
        # tip-velocity alignment; clips with spec recStagger=false use the
        # simultaneous trapezoid (short recovery spans where window
        # compression would spike rates).
        if not spec.get("recStagger", True):
            return rec_weight(df)
        if bone == "weapon" and spec.get("weaponWindowFull", False):
            wa, wb = 0.0, 1.0
        elif bone == "weapon":
            wa, wb = 0.0, 0.65
        elif bone in ("rightArm", "leftArm", "rightForearm", "leftForearm"):
            wa, wb = (0.0, 1.0) if spec.get("armWindowFull", False) else (0.25, 1.0)
        elif bone == "root":
            # rootWindowFull (B-249b spin): unwind a wound root yaw over
            # the FULL recovery instead of the last 45% (tip-speed whip).
            wa, wb = (0.0, 1.0) if spec.get("rootWindowFull", False) else (0.55, 1.0)
        else:
            wa, wb = 0.35, 1.0
        t = (df - rec_start) / max(1, total - rec_start)
        if t <= wa:
            return 0.0
        if t >= wb:
            return 1.0
        return _trap_profile((t - wa) / (wb - wa))

    eulers = {}
    max_roundtrip = 0.0
    steer_max_dev = 0.0
    weapon_smooth_iters = 0
    # localCapDeg is per 2-frame step in the manifest; decode is every frame.
    local_cap = float(spec.get("localCapDeg", 64.0)) / 2.0
    lead_end = int(spec.get("leadInFrames", min_hb_start))
    # Wave-3 guard lead-in: every clip starts from the mild hand-authored
    # guard pose of the immutable backup and eases (smoothstep) into live
    # mocap over the windup. This replaces the raw mocap F0 (138-180deg SO(3)
    # snap-in) with a clean forward guard entry while avoiding the Round-1
    # short-blend whip: the blend spans the whole windup.
    guard_qs = {
        bname: quat_of(euler_yxz_matrix(*original["bones"][bname][0]["rot"]))
        for bname in BONES
    }
    rec_idx = decode_frames.index(rec_start)
    for bone in BONES:
        mocap_qs = [quat_of(m) for m in bone_mats_series[bone]]
        if bone == "weapon":
            # Bidirectional SO(3) rate limiter on the MOCAP segment only
            # (endpoints pinned to the mocap ends; recovery is built in euler
            # space below). Forward/backward projection caps every keyframe
            # step at local_cap while distributing lag across neighbours.
            def _step_deg(qa, qb):
                d = clamp(abs(qa.dot(qb)), 0.0, 1.0)
                return math.degrees(2.0 * math.acos(d))

            pin_first, pin_last = mocap_qs[0], mocap_qs[-1]
            blended_qs = mocap_qs
            for _it in range(10):
                weapon_smooth_iters = _it + 1
                blended_qs[0], blended_qs[-1] = pin_first, pin_last
                worst = max(
                    (_step_deg(blended_qs[i - 1], blended_qs[i]) for i in range(1, len(blended_qs))),
                    default=0.0,
                )
                if worst <= local_cap + 0.5:
                    break
                for i in range(1, len(blended_qs) - 1):
                    ang = _step_deg(blended_qs[i - 1], blended_qs[i])
                    if ang > local_cap:
                        blended_qs[i] = quat_slerp(blended_qs[i - 1], blended_qs[i], local_cap / ang)
                for i in range(len(blended_qs) - 2, 0, -1):
                    ang = _step_deg(blended_qs[i], blended_qs[i + 1])
                    if ang > local_cap:
                        blended_qs[i] = quat_slerp(blended_qs[i + 1], blended_qs[i], local_cap / ang)
            blended_qs[0], blended_qs[-1] = pin_first, pin_last
            # Gentle diffusion polish (interior only; per-clip overrideable).
            polish = float(spec.get("weaponPolish", 0.12))
            for _pass in range(1):
                src_qs = blended_qs[:]
                for i in range(1, len(src_qs) - 1):
                    mid = quat_slerp(src_qs[i - 1], src_qs[i + 1], 0.5)
                    blended_qs[i] = quat_slerp(src_qs[i], mid, polish)
            mocap_qs = blended_qs
        # Wave-3 euler-space guard blend + mocap lift: principal lift of the
        # mocap quats, unwrapped from the guard triple. The blend segment
        # lerps guard -> lift componentwise (smoothstep; df=0 is the guard
        # exactly); afterwards the lift itself is the euler series (exact
        # rotations, jumps only at true gimbal crossings, which steering
        # then ramps). Quat-slerp blending would wind the lift a full turn
        # through the blend singularity; DP eulerisation with boxed ends
        # forced mid-clip branch switches. The unwrapped lift avoids both.
        e_guard = [float(v) for v in original["bones"][bone][0]["rot"]]
        if bone in HINGE_BONES:
            # Hinge-form restriction: some hand-authored guards carry a small
            # forearm twist (e.g. ry=-8deg); the lift/blend must stay pure Rx.
            # No-op for pure-hinge guards (all B-249a pilot guards).
            e_guard = [e_guard[0], 0.0, 0.0]
        # Optional guard-pose scale (B-249b plunge): the plunge backup guard
        # is an extreme lunge whose limb SO(3) distance from rest exceeds
        # the 115deg F0 gate; scaling the guard triple toward rest keeps
        # the entry pose proportional. Default 1.0 = exact backup guard.
        _guard_scale = float(spec.get("guardPoseScale", 1.0))
        if _guard_scale != 1.0:
            e_guard = [v * _guard_scale for v in e_guard]
        e_lift = []
        for q in mocap_qs:
            rows_q = mat3_rows(q.to_matrix())
            if bone in HINGE_BONES:
                e_q = [math.degrees(math.atan2(-rows_q[1][2], rows_q[2][2])), 0.0, 0.0]
            else:
                e_q = list(_euler_candidates(rows_q)[0])
            ref = e_guard if not e_lift else e_lift[-1]
            e_q = [e_q[c] + 360.0 * round((ref[c] - e_q[c]) / 360.0) for c in range(3)]
            e_lift.append(e_q)
        lift_e = []
        lead_qs = []
        for idx, df in enumerate(decode_frames):
            q = mocap_qs[idx]
            if lead_end > 0 and df < lead_end:
                u = smoothstep(df / float(lead_end))
                e_blend = [e_guard[c] + (e_lift[idx][c] - e_guard[c]) * u for c in range(3)]
                lift_e.append(e_blend)
                q = quat_of(euler_yxz_matrix(*e_blend))
            else:
                lift_e.append(list(e_lift[idx]))
            lead_qs.append(q)
        mocap_qs = lead_qs
        # Wave-3 recovery (direct euler construction): the mocap segment is
        # DP-eulerised (principal-only, no end box: the mocap tail is free)
        # + steering. The recovery segment scales a freeze REPRESENTATIVE
        # triple to exact rest under the per-bone trapezoid progress,
        # blended componentwise from the mocap DP lift over the first
        # recBlendFrames recovery frames. Representatives minimise weighted
        # travel (weapon: rx*0.7+ry+rz*0.15 over principal/flip equivalents;
        # arms/body/legs: principal form; root: yaw-only wrap; head/hinge:
        # lift). The rz component additionally carries a switch term
        # (lift-prin)*(1-w)*(1-w^2) so it starts at the mocap lift value
        # and converges to the representative path without a step jump.
        mocap_mats = [q.to_matrix() for q in mocap_qs]
        series_e = eulerize_series(
            mocap_mats, hinge=bone in HINGE_BONES, principal_only=bone not in HINGE_BONES, box_end=False
        )
        e_freeze_lift = list(series_e[rec_idx])
        freeze_rows = mat3_rows(mocap_mats[rec_idx])
        if bone in HINGE_BONES or bone == "head" or (bone in ("rightArm", "leftArm") and spec.get("armRepLift", False)):
            e_rep = list(e_freeze_lift)
        elif bone == "root":
            # B-249b: keep the WOUND freeze yaw as the representative.
            # wrap180 here made the recovery blend rotate a full -360deg
            # turn inside ~10 frames on spin clips (tip-speed whip);
            # unwinding the lift yaw linearly is continuous. Identical
            # for B-249a pilots (freeze root ry within +/-180deg).
            e_rep = [0.0, e_freeze_lift[1], 0.0]
        elif bone == "weapon" and spec.get("weaponRepPrincipal", False):
            e_rep = [wrap180(v) for v in _euler_candidates(freeze_rows)[0]]
        elif bone == "weapon":
            _wt = (0.7, 1.0, 0.15)
            _cands = []
            for _base in _euler_candidates(freeze_rows):
                for _kx in (-360.0, 0.0, 360.0):
                    for _ky in (-360.0, 0.0, 360.0):
                        for _kz in (-360.0, 0.0, 360.0):
                            _cand = [_base[0] + _kx, _base[1] + _ky, _base[2] + _kz]
                            if euler_roundtrip_error(freeze_rows, _cand) < 5e-3:
                                _cands.append(_cand)

            def _rep_key(cand):
                return (
                    sum(_wt[c] * abs(cand[c]) for c in range(3)),
                    sum(abs(v) for v in cand),
                    tuple(cand),
                )

            e_rep = min(_cands, key=_rep_key) if _cands else list(e_freeze_lift)
        else:
            e_rep = [wrap180(v) for v in _euler_candidates(freeze_rows)[0]]
        k_rz = e_freeze_lift[2] - e_rep[2]
        rec_blend = float(spec.get("recBlendFrames", 8))
        if spec.get("recoveryMode") == "quat" or (bone == "weapon" and spec.get("weaponRecoveryMode") == "quat"):
            # Quat-slerp recovery: principal freeze scaled in quat space,
            # DP-eulerised over the full quat series (both bases, boxed
            # principal ends); steering (tol 30 on the tail) repairs the
            # branch switch. Measured-best shape for basic_3 (run14).
            if bone in HINGE_BONES or bone == "head":
                _e_qf = list(e_freeze_lift)
            elif bone == "root":
                _e_qf = [0.0, e_freeze_lift[1], 0.0]  # wound-yaw unwind (see e_rep)
            else:
                _e_qf = [wrap180(v) for v in _euler_candidates(freeze_rows)[0]]
            _final_qs = []
            for idx, df in enumerate(decode_frames):
                if df <= rec_start:
                    _final_qs.append(mocap_qs[idx])
                else:
                    _w = bone_rec_w(bone, df)
                    _q_rec = quat_of(euler_yxz_matrix(*[v * (1.0 - _w) for v in _e_qf]))
                    # Per-bone recovery-blend delays: weapon / arms /
                    # forearms have dedicated fields; every other bone
                    # (body, head, legs, shins, root) uses the generic
                    # recBlendDelayFrames. Setting all three to the
                    # hitbox-tail length keeps the FULL body chain on
                    # 100% live mocap through the hitbox (cleave df16-22)
                    # instead of blending non-weapon bones toward the
                    # frozen rec_start pose mid-hitbox.
                    _bd = (
                        float(spec.get("weaponBlendDelayFrames", 0.0)) if bone == "weapon"
                        else float(spec.get("armBlendDelayFrames", 0.0)) if bone in ("rightArm", "leftArm", "rightForearm", "leftForearm")
                        else float(spec.get("recBlendDelayFrames", 0.0))
                    )
                    _u = smoothstep((df - rec_start - _bd) / rec_blend)
                    _final_qs.append(quat_slerp(mocap_qs[idx], _q_rec, _u) if _u < 1.0 else _q_rec)
            _final_mats = [q.to_matrix() for q in _final_qs]
            final_e = eulerize_series(
                _final_mats, hinge=bone in HINGE_BONES, principal_only=False,
                box_end=bone != "weapon",
            )
            target_rows = [mat3_rows(m) for m in _final_mats]
        else:
            final_e = []
            for idx, df in enumerate(decode_frames):
                if df <= rec_start:
                    final_e.append(list(series_e[idx]))
                else:
                    w = bone_rec_w(bone, df)
                    e_rec = [e_rep[c] * (1.0 - w) for c in range(3)]
                    if bone == "weapon":
                        # Weapon rz is edge roll only (blade direction is
                        # rz-independent): unwind the lift rz linearly instead
                        # of switching to the representative rz path (the switch
                        # derivative spikes the euler step: basic_2 f25-27).
                        e_rec[2] = e_freeze_lift[2] * (1.0 - rec_t(df))
                    elif spec.get("rzSwitch", False):
                        # rz switch term: start at lift value, converge to the
                        # representative path (derivative shaped by (1-w)(1-w^2)).
                        e_rec[2] += k_rz * (1.0 - w) * (1.0 - w * w)
                    # Blend from mocap lift into the representative path; skip
                    # the blend entirely when rep == lift (blending a scaled
                    # path back toward the frozen lift amplifies rates ~1.7x).
                    if all(abs(e_rep[c] - e_freeze_lift[c]) < 1e-9 for c in range(3)):
                        u = 1.0
                    else:
                        u = smoothstep((df - rec_start) / rec_blend)
                    e_m = series_e[idx]
                    final_e.append([e_m[c] * (1.0 - u) + e_rec[c] * u for c in range(3)])
            target_rows = [
                mat3_rows(mocap_mats[idx]) if df <= rec_start
                else mat3_rows(euler_yxz_matrix(*final_e[idx]))
                for idx, df in enumerate(decode_frames)
            ]
        if bone not in HINGE_BONES:
            # Steering tolerance: frozen (0) on the directly-built recovery
            # segment, tight early (F1 spike budget), tight inside hitboxes
            # (edge alignment), generous on windup crossings.
            hb_tol = 8.0 if bone == "weapon" else (float(spec.get("legTol", 6.0)) if bone in ("rightLeg", "leftLeg") else float(spec.get("armTol", 6.0)))
            early_tol = 3.0
            _is_quat_rec = spec.get("recoveryMode") == "quat" or (bone == "weapon" and spec.get("weaponRecoveryMode") == "quat")
            _rec_tol = (
                (float(spec.get("armRecTol", 20.0)) if bone in ("rightArm", "leftArm")
                 else float(spec.get("weaponRecTol", 30.0)) if bone == "weapon" else 30.0)
                if _is_quat_rec else 0.0
            )
            tol_list = [
                _rec_tol if df > rec_start
                else 25.0 if (bone == "rightArm" and df in spec.get("tolBoostFrames", ()))
                else early_tol if df <= 4
                else 12.0 if df <= 8
                else (hb_tol if any(s - 1 <= df <= e + 1 for s, e in hb_frames_eff)
                      else (float(spec.get("windupTol", 30.0)) if bone != "weapon" else 30.0))
                for df in decode_frames
            ]
            # Ramp tol increases forward (+3deg/frame): abrupt tol jumps at
            # segment boundaries let steering deviation jump in one frame,
            # spiking tip speed at the boundary (basic_1 f8.5, cleave f4.5).
            for _ti in range(1, len(tol_list)):
                tol_list[_ti] = min(tol_list[_ti], tol_list[_ti - 1] + 3.0)
            if bone == "rightArm":
                for _ti, _df in enumerate(decode_frames):
                    if _df in spec.get("tolBoostFrames", ()):
                        tol_list[_ti] = 25.0
            _quat_weapon = bone == "weapon" and (spec.get("recoveryMode") == "quat" or spec.get("weaponRecoveryMode") == "quat")
            final_e, bone_steer_dev = steer_euler_series(
                target_rows, final_e, tol_list=tol_list,
                max_iter=300 if (spec.get("recoveryMode") == "quat" or (bone == "weapon" and spec.get("weaponRecoveryMode") == "quat")) else 200,
                convert_flip=True,
                pin_last_zero=not _quat_weapon,
            )
            steer_max_dev = max(steer_max_dev, bone_steer_dev)
        for idx in range(rec_idx + 1):
            err = euler_roundtrip_error(mat3_rows(mocap_mats[idx]), final_e[idx])
            max_roundtrip = max(max_roundtrip, err)
        eulers[bone] = final_e
    for idx, df in enumerate(decode_frames):
        w = bone_rec_w("root", df)
        if w > 0.0:
            root_xz_series[idx] = [root_xz_series[idx][0] * (1.0 - w), root_xz_series[idx][1] * (1.0 - w)]
            lift_series[idx] *= (1.0 - w)

    # Hinge clamps (hinge-form only) + head soft bounds.
    for bone in ("rightForearm", "leftForearm"):
        for e in eulers[bone]:
            if abs(e[1]) < 90.0 and abs(e[2]) < 90.0:
                e[0] = clamp(e[0], -132.0, 0.0)
    for bone in ("rightShin", "leftShin"):
        for e in eulers[bone]:
            if abs(e[1]) < 90.0 and abs(e[2]) < 90.0:
                e[0] = clamp(e[0], 0.0, 125.0)
    # Optional shin-bend boost inside hitboxes (Wave-3 knee gate): a few
    # degrees of extra knee flexion folds the foot back and raises the
    # kneecap-advance measure at turnaround frames without moving the
    # thigh (front measure unchanged); tapered over 3 frames at hb edges.
    # Optional weapon-rx clamp (Wave-3 blade-fold gate): blade-vs-forearm
    # dot ~= -sin(weapon rx) (plus a small ry-cos offset from the wrist
    # offset); the mirrored cleave sweep winds rx through -280deg in
    # follow-through (blade folds toward the elbow). Clamping the
    # continuous (unwrapped) rx component to a small bound on every
    # frame keeps the blade off the forearm hitbox- and clip-wide
    # (rx=0 gives |dot| <= 0.248 from the offset term alone).
    _weap_rx_clamp = spec.get("weaponRxClampDeg")
    if _weap_rx_clamp is not None:
        _weap_rx_clamp = float(_weap_rx_clamp)
        for idx in range(len(decode_frames)):
            eulers["weapon"][idx][0] = clamp(
                eulers["weapon"][idx][0], -_weap_rx_clamp, _weap_rx_clamp
            )
    # Optional left-forearm bend boost inside hitboxes (Wave-3 grip-line
    # gate): folds the left elbow deeper so the left wrist tracks the
    # blade line through the strike (tapered like the shin boost).
    _lfore_boost = float(spec.get("leftForearmBoostDeg", 0.0))
    if _lfore_boost:
        for idx, df in enumerate(decode_frames):
            _dist = min(0 if s <= df <= e else min(abs(df - s), abs(df - e)) for s, e in hb_frames_eff)
            _t = smoothstep(1.0 - _dist / 3.0)
            if _t > 0.0:
                eulers["leftForearm"][idx][0] = clamp(
                    eulers["leftForearm"][idx][0] + _lfore_boost * _t, -132.0, 0.0
                )
    # B-249c mirror of the left-forearm boost for the right elbow
    # (one-hand wrist-front gate at settle poses, tapered likewise).
    # Absent in every B-249a/B-249b spec: no behaviour change there.
    _rfore_boost = float(spec.get("rightForearmBoostDeg", 0.0))
    if _rfore_boost:
        for idx, df in enumerate(decode_frames):
            _dist = min(0 if s <= df <= e else min(abs(df - s), abs(df - e)) for s, e in hb_frames_eff)
            _t = smoothstep(1.0 - _dist / 3.0)
            if _t > 0.0:
                eulers["rightForearm"][idx][0] = clamp(
                    eulers["rightForearm"][idx][0] + _rfore_boost * _t, -132.0, 0.0
                )
    _shin_boost = float(spec.get("shinBoostDeg", 0.0))
    if _shin_boost or "shinBoostLeftDeg" in spec or "shinBoostRightDeg" in spec:
        for bone in ("rightShin", "leftShin"):
            _shin_boost_bone = _shin_boost + (
                float(spec.get("shinBoostLeftDeg", 0.0)) if bone == "leftShin"
                else float(spec.get("shinBoostRightDeg", 0.0))
            )
            for idx, df in enumerate(decode_frames):
                _dist = min(0 if s <= df <= e else min(abs(df - s), abs(df - e)) for s, e in hb_frames_eff)
                _t = smoothstep(1.0 - _dist / 3.0)
                if _t > 0.0:
                    eulers[bone][idx][0] = clamp(
                        eulers[bone][idx][0] + _shin_boost_bone * _t, 0.0, 125.0
                    )
    # Optional thigh-pitch boost inside hitboxes (Wave-3 knee gate): shifts
    # the kneecap root-frame z at turnaround frames (sign per spec; cleave
    # uses -4deg: d(kneeZ)/d(rx) < 0 there, +0.021 front at the worst frame).
    _thigh_boost = float(spec.get("thighBoostDeg", 0.0))
    if _thigh_boost or "thighBoostLeftDeg" in spec:
        for bone in ("rightLeg", "leftLeg"):
            if bone == "leftLeg" and "thighBoostLeftDeg" in spec:
                _thigh_boost_bone = float(spec["thighBoostLeftDeg"])
            else:
                _thigh_boost_bone = _thigh_boost
            for idx, df in enumerate(decode_frames):
                _dist = min(0 if s <= df <= e else min(abs(df - s), abs(df - e)) for s, e in hb_frames_eff)
                _t = smoothstep(1.0 - _dist / 3.0)
                if _t > 0.0:
                    eulers[bone][idx][0] = clamp(
                        eulers[bone][idx][0] + _thigh_boost_bone * _t, -120.0, 120.0
                    )
    for e in eulers["head"]:
        e[0] = clamp(e[0], -30.0, 40.0)
        # Wave-3 gaze-stabilising yaw gain: identity below 35deg, then a
        # saturating exponential gain (asymptote 63deg) so extreme torso
        # twists keep the head visually tracking the target direction
        # without ever pinning on a hard cap (raw 70deg -> ~51deg,
        # raw 90deg -> ~56deg, raw 150deg -> ~61deg, no plateau).
        mag = abs(e[1])
        if mag > 35.0:
            soft = 35.0 + 28.0 * (1.0 - math.exp(-(mag - 35.0) / 40.0))
            e[1] = math.copysign(min(soft, 63.0), e[1])
        e[2] = clamp(e[2], -30.0, 30.0)

    # Conditional component smoothing only where SO(3)/euler steps are large.
    for bone in BONES:
        if bone == "weapon":
            continue
        series_e = eulers[bone]
        if bone in ("rightLeg", "leftLeg"):
            # Value-peak diffusion: keep thigh twist (rot.y) below the 95deg
            # backwards-leg gate without touching step-calm tracks.
            for _pass in range(3):
                if max(abs(e[1]) for e in series_e) <= 85.0:
                    break
                smoothed_e = [list(e) for e in series_e]
                for i in range(1, len(series_e) - 1):
                    for c in range(3):
                        smoothed_e[i][c] = (
                            0.25 * series_e[i - 1][c] + 0.5 * series_e[i][c] + 0.25 * series_e[i + 1][c]
                        )
                series_e = smoothed_e
            eulers[bone] = series_e
        # Localised repair: diffuse only within +-6 frames of the worst
        # step frame (global diffusion wrecks hitbox rotations far away,
        # e.g. cleave hb arms pulled toward a windup pole-crossing ramp).
        _worst_i = 1
        _worst_v = -1.0
        for i in range(1, len(series_e)):
            _v = max(abs(series_e[i][c] - series_e[i - 1][c]) for c in range(3))
            if _v > _worst_v:
                _worst_v = _v
                _worst_i = i
        _lo = max(1, _worst_i - 6)
        _hi = min(len(series_e) - 2, _worst_i + 6)
        for _ in range(30):
            max_step = 0.0
            for i in range(1, len(series_e)):
                for c in range(3):
                    max_step = max(max_step, abs(series_e[i][c] - series_e[i - 1][c]))
                max_step = max(max_step, _quat_dot_angle_deg(series_e[i - 1], series_e[i]) * 1.25)
            if max_step <= 55.0:
                break
            smoothed_e = [list(e) for e in series_e]
            for i in range(_lo, _hi + 1):
                if any(s - 1 <= decode_frames[i] <= e + 1 for s, e in hb_frames_eff):
                    continue
                for c in range(3):
                    smoothed_e[i][c] = (
                        0.25 * series_e[i - 1][c] + 0.5 * series_e[i][c] + 0.25 * series_e[i + 1][c]
                    )
            series_e = smoothed_e
        eulers[bone] = series_e

    # NOTE: no post-eulerize smoothing for weapon — the quat-space rate limiter
    # already bounds SO(3) steps, and euler-space diffusion corrupts flip-form
    # triples near the gimbal region (components jump while SO(3) stays calm).
    # Thigh-twist safety clamp (backwards-leg gate is on |ry| value, steps are
    # already calm): plateau twists above 85deg are pulled to the bound.
    for bone in ("rightLeg", "leftLeg"):
        for e in eulers[bone]:
            e[1] = clamp(e[1], -85.0, 85.0)

    # Exact rest at the final frame (recovery already lands on identity;
    # a wound-but-equivalent terminal triple, e.g. weapon (0,0,360), is
    # kept as-is: forcing it to [0,0,0] would tear a 360deg final step).
    for bone in BONES:
        if max(abs(v) for v in eulers[bone][-1]) <= 180.001:
            eulers[bone][-1] = [0.0, 0.0, 0.0]

    root_pos_series = []
    for idx, df in enumerate(decode_frames):
        root_pos_series.append([root_xz_series[idx][0], 0.0, root_xz_series[idx][1]])
    for idx in range(len(decode_frames)):
        rp = root_pos_series[idx]
        rr = eulers["root"][idx]
        fr = compute_foot_world(
            [rp[0], 0.0, rp[2]], rr, -0.125,
            eulers["rightLeg"][idx], eulers["rightShin"][idx],
        )
        fl = compute_foot_world(
            [rp[0], 0.0, rp[2]], rr, 0.125,
            eulers["leftLeg"][idx], eulers["leftShin"][idx],
        )
        foot_y0 = min(fr[1], fl[1])
        rp[1] = clamp(-foot_y0 + lift_series[idx], -0.6, 0.9)
    # Optional root-Z bias (Wave-3 tip-worldZ gate): shifts the whole
    # clip forward in world Z during the action (tapered at both ends,
    # final frame stays exact rest). Foot Y is unaffected (solver above).
    _root_z_bias = float(spec.get("rootZBias", 0.0))
    if _root_z_bias:
        for idx, df in enumerate(decode_frames):
            _tb = smoothstep(df / 10.0) * (1.0 - smoothstep((df - (total - 10)) / 10.0))
            root_pos_series[idx][2] += _root_z_bias * _tb
        # Keep the biased root inside the radial horizontal cap (verify
        # gate, pre-rounding 0.548): scale XZ back where bias would exceed
        # it (tipZ gains survive at frames whose mocap root sits inside).
        for idx in range(len(decode_frames)):
            _rp = root_pos_series[idx]
            _mag = math.hypot(_rp[0], _rp[2])
            if _mag > root_radial_cap:
                _rp[0] *= root_radial_cap / _mag
                _rp[2] *= root_radial_cap / _mag
    root_pos_series[-1] = [0.0, 0.0, 0.0]
    for bone in BONES:
        if max(abs(v) for v in eulers[bone][-1]) <= 180.001:
            eulers[bone][-1] = [0.0, 0.0, 0.0]

    peak_spd = max(speed_at_dst) if speed_at_dst else 0.0
    weapon_scales = []
    for idx, df in enumerate(decode_frames):
        k = 0.0
        if peak_spd > 1e-9:
            k = clamp((speed_at_dst[idx] - 0.5 * peak_spd) / (0.5 * peak_spd), 0.0, 1.0)
        k *= smoothstep(df / 3.0)
        k *= 1.0 - bone_rec_w("weapon", df)
        weapon_scales.append([1.0 + 0.10 * k, 1.0 + 0.28 * k, 1.0 + 0.10 * k])
    sm = weapon_scales[:]
    for i in range(1, len(sm) - 1):
        sm[i] = [
            0.25 * weapon_scales[i - 1][c] + 0.5 * weapon_scales[i][c] + 0.25 * weapon_scales[i + 1][c]
            for c in range(3)
        ]
    weapon_scales = sm
    weapon_scales[-1] = [1.0, 1.0, 1.0]

    out = dict(original)
    bones_out = {}
    bone_order = list(original["bones"].keys())
    for bone in bone_order:
        track = []
        for idx, df in enumerate(decode_frames):
            pos = root_pos_series[idx] if bone == "root" else [0.0, 0.0, 0.0]
            kf = {
                "frame": int(df),
                "pos": [fmt_num(v) for v in pos],
                "rot": [fmt_num(v) for v in eulers[bone][idx]],
                "ease": "linear",
            }
            if bone == "weapon":
                sc = weapon_scales[idx]
                if max(abs(sc[c] - 1.0) for c in range(3)) > 0.002:
                    kf["scale"] = [fmt_num(v) for v in sc]
            # B-249g (spec-gated, hunter only): preserve the full
            # hand-authored leftWeapon off-hand/projectile choreography
            # (pos/rot/scale/space) sampled on the dst integer-frame axis
            # with the runtime Easing (MotionTimeline.Easing.apply port
            # above; see sample_backup_track). Output keys are dense
            # linear keys, values fmt_num-rounded; scale is emitted only
            # when it deviates from 1 by >0.002 and space only for root,
            # matching the runtime defaults (ONE / hand) so F0/final match
            # the backup exactly. Spec-gated: every non-flagged clip keeps
            # the historical generated leftWeapon track byte-identically.
            if bone == "leftWeapon" and spec.get("preserveLeftWeaponChoreography", False):
                _sp_pos, _sp_rot, _sp_scale, _sp_space = sample_backup_track(
                    original["bones"]["leftWeapon"], df
                )
                kf["pos"] = [fmt_num(v) for v in _sp_pos]
                kf["rot"] = [fmt_num(v) for v in _sp_rot]
                if max(abs(_sp_scale[c] - 1.0) for c in range(3)) > 0.002:
                    kf["scale"] = [fmt_num(v) for v in _sp_scale]
                if _sp_space == "root":
                    kf["space"] = "root"
            # B-249f (spec-gated, mage only): preserve the hand-authored
            # detached left-weapon choreography (space="root" grimoire
            # orbit) VERBATIM on the clip/dst frame axis. Backup
            # leftWeapon keys live on the dst axis (0..totalFrames), NOT
            # the FBX source axis, so pos/space are sampled at df (never
            # src_series[df]): exact backup keys keep their exact
            # pos/space (F0/final therefore match the backup F0/final
            # pos), intermediate frames lerp linearly between the
            # surrounding backup keys and adopt a space only when BOTH
            # segment ends agree on it (mixed-space segments are never
            # interpolated into root). rot/ease stay on the writer path
            # (guard-decay to rest), so every python gate (which never
            # reads leftWeapon pos/space) and every non-flagged clip
            # are bit-identical. Mage backups author space="root" on
            # all 15/16 leftWeapon tracks (frost_nova attached ->
            # no-op); the runtime coverage guard
            # (CombatSixJobsMotionsTest >=20 detached clips) depends
            # on this preservation.
            if bone == "leftWeapon" and spec.get("preserveLeftWeaponDetached", False):
                _bk = original["bones"]["leftWeapon"]
                _st = float(df)
                _bp = None
                _bsp = None
                if _st <= float(_bk[0]["frame"]):
                    _bp = list(_bk[0]["pos"])
                    _bsp = _bk[0].get("space")
                elif _st >= float(_bk[-1]["frame"]):
                    _bp = list(_bk[-1]["pos"])
                    _bsp = _bk[-1].get("space")
                else:
                    for _bi in range(len(_bk) - 1):
                        _ba, _bb = _bk[_bi], _bk[_bi + 1]
                        _fa, _fb = float(_ba["frame"]), float(_bb["frame"])
                        if _fa <= _st <= _fb:
                            if _st == _fa:
                                _bp = list(_ba["pos"])
                                _bsp = _ba.get("space")
                            elif _st == _fb:
                                _bp = list(_bb["pos"])
                                _bsp = _bb.get("space")
                            elif _ba.get("space") == _bb.get("space"):
                                _bt = (_st - _fa) / max(1.0, _fb - _fa)
                                _bp = [_ba["pos"][j] + (_bb["pos"][j] - _ba["pos"][j]) * _bt for j in range(3)]
                                _bsp = _ba.get("space")
                            # else: mixed-space segment -> leave _bp/_bsp
                            # None (never interpolate into root space).
                            break
                if _bsp == "root" and _bp is not None:
                    kf["pos"] = [fmt_num(v) for v in _bp]
                    kf["space"] = "root"
            track.append(kf)
        bones_out[bone] = track
    out["keyFrames"] = [int(f) for f in decode_frames]
    out["bones"] = bones_out

    # Edge-alignment roll correction (Wave-3): rotate the weapon about its
    # blade axis (local Z; blade direction and tip path unchanged) so the
    # cutting edge tracks tip velocity through the hitboxes, tapered to
    # zero outside. Fixes reconstruction-twist edge drift at hb boundary
    # frames (heavy f20/f31) without touching blade direction or grip.
    # B-249d: no hitboxes (scythe_buff) -> no edge-fix deltas (edge exempt);
    # hitbox clips keep the historical path bit-identically.
    if spec.get("edgeFix", True) and hb_frames:
        _deltas = [0.0] * len(decode_frames)
        for idx, df in enumerate(decode_frames):
            if not any(s <= df <= e for s, e in hb_frames):
                continue
            _t0 = fk_weapon_tip_and_edge(out, max(0.0, df - 1.0))[0]
            _t1 = fk_weapon_tip_and_edge(out, min(float(total), df + 1.0))[0]
            _, _, _ey_c, _rw = fk_weapon_tip_and_edge(out, float(df))
            _vel = [_t1[i] - _t0[i] for i in range(3)]
            _sp = math.sqrt(sum(v * v for v in _vel))
            if _sp < 1e-9:
                continue
            _blade = _mv(_rw, [0.0, 0.0, 1.0])
            _evec = [-v for v in _ey_c] if is_axe else list(_ey_c)
            _vd = sum(_vel[i] * _blade[i] for i in range(3))
            _vperp = [_vel[i] - _blade[i] * _vd for i in range(3)]
            _vn = math.sqrt(sum(v * v for v in _vperp))
            if _vn < 1e-9:
                continue
            _vperp = [v / _vn for v in _vperp]
            _cross = [
                _evec[1] * _vperp[2] - _evec[2] * _vperp[1],
                _evec[2] * _vperp[0] - _evec[0] * _vperp[2],
                _evec[0] * _vperp[1] - _evec[1] * _vperp[0],
            ]
            _phi = math.degrees(math.atan2(
                sum(_cross[i] * _blade[i] for i in range(3)),
                sum(_evec[i] * _vperp[i] for i in range(3)),
            ))
            _deltas[idx] = _phi
        # Unwrap delta series (continuity across the +-180 seam at landing
        # frames), clamp, taper-extend decays after each hitbox end, then a
        # single causal forward rate-limit pass (guarantees |delta step|
        # <= 20deg/frame) and one light smoothing pass. Raw angles are only
        # measured inside hitboxes (out-of-hitbox velocities are irrelevant
        # to the gate and would poison the rate-limit chain).
        # Unwrap per hitbox interval only (inactive zeros outside must not
        # be shifted: a global unwrap cascades -360 into the trailing
        # inactive frames and corrupts the terminal delta).
        for s, e in hb_frames:
            _si = decode_frames.index(s)
            _ei = decode_frames.index(e)
            for _i in range(_si + 1, _ei + 1):
                while _deltas[_i] - _deltas[_i - 1] > 180.0:
                    _deltas[_i] -= 360.0
                while _deltas[_i] - _deltas[_i - 1] < -180.0:
                    _deltas[_i] += 360.0
        # B-249b: barrel-spin clips (Slash_4) need the edge roll to wind a
        # full turn inside one hitbox; the historical +/-170 clamp left the
        # seam frames anti-aligned. Widening is inactive for pilot-scale
        # deltas (all B-249a deltas stay within +/-170 by construction).
        _deltas = [clamp(v, -400.0, 400.0) for v in _deltas]
        _snap = _deltas[:]
        for s, e in hb_frames:
            _e_idx = decode_frames.index(e)
            for _k in range(1, 7):
                _j = _e_idx + _k
                if _j < len(_deltas) and not any(ss <= decode_frames[_j] <= ee for ss, ee in hb_frames):
                    _deltas[_j] = _snap[_e_idx] * smoothstep(1.0 - _k / 6.0)
            # Anticipation ramp in the 4 gap frames before hitbox start so
            # the forward rate-limit can reach the entry delta in time.
            _s_idx = decode_frames.index(s)
            # B-249c: when the delta chain has wound past a full turn by the
            # previous hitbox end (multi-spin/multi-swing clips), ramping
            # via 0 forces a >360deg unwind the rate limit cannot finish
            # before the entry frame. Ramp instead from the pre-ramp chain
            # value to the nearest 360deg-equivalent of the entry snap
            # (shortest rotational path). Gated on |chain_ref| > 360 so
            # every B-249a/B-249b entry (winding <= one turn) keeps the
            # historical via-0 ramp byte-identically.
            _ref = _deltas[_s_idx - 5] if _s_idx >= 5 else 0.0
            _snap_eq = _snap[_s_idx] + 360.0 * round((_ref - _snap[_s_idx]) / 360.0)
            _via_chain = abs(_ref) > 360.0 and abs(_snap_eq - _ref) < abs(_ref) + abs(_snap[_s_idx])
            for _k in range(1, 5):
                _j = _s_idx - _k
                if _j >= 0 and not any(ss <= decode_frames[_j] <= ee for ss, ee in hb_frames):
                    if _via_chain:
                        _deltas[_j] = _ref + (_snap_eq - _ref) * smoothstep(1.0 - _k / 4.0)
                    else:
                        _deltas[_j] = _snap[_s_idx] * smoothstep(1.0 - _k / 4.0)
        for _i in range(1, len(_deltas)):
            _erl = float(spec.get("edgeRateLimitDeg", 20.0))
            # B-249c: shortest-path rate limit on the 360deg-equivalent
            # target. Edge-roll deltas are angles mod 360; when the chain
            # has wound multiple turns through earlier hitboxes, the
            # numeric distance to the next entry snap can exceed 180deg
            # even though the ROTATION distance is small. Clamping toward
            # the nearest equivalent target keeps the applied rotation
            # (Rz(delta)) on the short path. Rotations are unchanged
            # whenever the numeric distance is already <= 180deg (every
            # B-249a/B-249b clip path is verified byte-identical).
            _tgt = _deltas[_i] + 360.0 * round((_deltas[_i - 1] - _deltas[_i]) / 360.0)
            _deltas[_i] = clamp(_tgt, _deltas[_i - 1] - _erl, _deltas[_i - 1] + _erl)
        _src_d = _deltas[:]
        for _i in range(1, len(_deltas) - 1):
            _deltas[_i] = 0.25 * _src_d[_i - 1] + 0.5 * _src_d[_i] + 0.25 * _src_d[_i + 1]
        _wq = []
        for idx, df in enumerate(decode_frames):
            # Matrix post-multiply (unambiguous order): R_new = R_old @ Rz(delta)
            # rotates the edge about the blade (local Z), blade dir unchanged.
            _m_old = euler_yxz_matrix(*eulers["weapon"][idx])
            _m_new = _m_old @ Matrix.Rotation(math.radians(_deltas[idx]), 3, "Z")
            _wq.append(quat_of(_m_new))
        _we = eulerize_series(
            [q.to_matrix() for q in _wq], hinge=False, principal_only=False, box_end=True
        )
        # Re-lift through the steering conversion (flip -> principal +
        # forward unwrap) so the terminal triple stays principal at F0
        # while the series remains step-smooth; rotations are unchanged.
        _wtol = [
            ((float(spec.get("edgeWeaponRecTol", 30.0)) if df <= 22 else float(spec.get("edgeWeaponRecTolLate", 30.0))) if spec.get("recoveryMode") == "quat" else 0.0) if df > rec_start
            else 6.0 if df <= 4
            else 12.0 if df <= 8
            else (8.0 if any(s - 1 <= df <= e + 1 for s, e in hb_frames) else 30.0)
            for df in decode_frames
        ]
        for _ti in range(1, len(_wtol)):
            _wtol[_ti] = min(_wtol[_ti], _wtol[_ti - 1] + 3.0)
        _we, _wdev = steer_euler_series(
            [mat3_rows(q.to_matrix()) for q in _wq], _we, tol_list=_wtol,
            convert_flip=True, pin_last_zero=False,
        )
        for idx, kf in enumerate(bones_out["weapon"]):
            kf["rot"] = [fmt_num(v) for v in _we[idx]]
        out["bones"] = bones_out

    ordered = {}
    for key in ["schemaVersion", "id", "name", "job", "fps", "totalFrames", "weapon",
                "keyFrames", "bones", "trails", "particles", "hitboxes", "camera", "cutin", "sounds"]:
        ordered[key] = out[key]
    text = json.dumps(ordered, ensure_ascii=False, indent=2) + "\n"
    data_bytes = text.encode("utf-8")
    for path in (
        os.path.join(CLIENT_MOTIONS, f"{clip_id}.json"),
        os.path.join(STUDIO_MOTIONS, f"{clip_id}.json"),
    ):
        with open(path, "wb") as fh:
            fh.write(data_bytes)

    info = {
        "clipId": clip_id,
        "fbx": spec["fbx"],
        "weapon": weapon_kind,
        "window": [win0, win1],
        "mirror": mirror,
        "gripDistWindowMax": round(grip_max, 3),
        "bladeAxisSigned": blade_label,
        "edgeAxisSigned": edge_label,
        "nativeFps": native_fps,
        "heightM": round(ctx.height_m, 4),
        "scale": round(ctx.scale, 4),
        "restBasisBlender": {k: [round(v, 4) for v in vals] for k, vals in ctx.rest_basis.items()},
        "yaw0Deg": round(math.degrees(ctx.yaw0), 2),
        "peakAnchorsRefined": [{"srcFrame": s, "dstFrame": d} for s, d in refined_anchors],
        "totalFrames": total,
        "decodeFrames": decode_frames,
        "liftSeries": [round(v, 4) for v in lift_series],
        "peakHandSpeedMps": round(peak_spd, 3),
        "eulerRoundtripMaxErr": round(max_roundtrip, 8),
        "steerMaxDevDeg": round(steer_max_dev, 3),
        "reconMedian": {
            k: (round(median(v), 4) if v else None) for k, v in recon_samples.items()
        },
        "recStart": rec_start,
        "leadInFrames": lead_end,
        "windupRatioMax": float(spec.get("windupRatioMax", 0.78)),
        "recoveryRatioMax": float(spec.get("recoveryRatioMax", 0.68)),
        "overheadSlam": bool(spec.get("overheadSlam", False)),
        "profile": profile,
        "actionWindow": _action_window,
        "isOneHand": bool(profile.startswith("one_hand_")),
        "bladeAxisMode": blade_mode,
        "allowTurnedYawRef": bool(spec.get("allowTurnedYawRef", False)),
        "yawRefSrcFrame": int(spec.get("yawRefSrcFrame", win0)),
        "rootPosCap": root_cap,
        "bodyRzMaxAbs": float(spec.get("bodyRzMaxAbs", 35.0)),
        "bodyRxMaxAbs": float(spec.get("bodyRxMaxAbs", 55.0)),
        "bladeLineMaxAbs": float(spec.get("bladeLineMaxAbs", 0.38)),
        "tipZMeanMin": float(spec.get("tipZMeanMin", 0.25)),
        "gripOutMaxAbs": float(spec.get("gripOutMaxAbs", 0.58)),
        "weaponSmoothIters": weapon_smooth_iters,
        # B-249g: internal-only flag for verify_clip's leftWeapon
        # choreography-preservation gate (never written to motion JSON;
        # verify_clip records it in metrics as plain telemetry).
        "preserveLeftWeaponChoreography": bool(spec.get("preserveLeftWeaponChoreography", False)),
        "_preserveLeftWeaponChoreography": bool(spec.get("preserveLeftWeaponChoreography", False)),
        "sha256": sha256(data_bytes).hexdigest(),
        "_clip": ordered,
        "_backup": original,
    }
    return info


# ---------------------------------------------------------------------------
# Verification metrics (from the written output JSON via FK port) — patrol gates
# ---------------------------------------------------------------------------

def _quat_dot_angle_deg(ra, rb):
    qa = quat_of(euler_yxz_matrix(*ra))
    qb = quat_of(euler_yxz_matrix(*rb))
    d = clamp(abs(qa.dot(qb)), 0.0, 1.0)
    return math.degrees(2.0 * math.acos(d))


def verify_clip(info):
    cid = info["clipId"]
    # Wave-3.1 (patrol P1-2): verify the SERIALIZED JSON on disk, not the
    # unrounded in-memory clip. Both written files must be byte-identical
    # (and BOM-free); every metric/assertion below uses written_clip so
    # results match any independent JSON audit exactly.
    client_path = Path(CLIENT_MOTIONS) / f"{cid}.json"
    studio_path = Path(STUDIO_MOTIONS) / f"{cid}.json"
    client_bytes = client_path.read_bytes()
    studio_bytes = studio_path.read_bytes()
    assert client_bytes == studio_bytes, f"{cid}: client/studio writes differ"
    assert not client_bytes.startswith(b"\xef\xbb\xbf"), f"{cid}: written JSON has BOM"
    written_clip = json.loads(client_path.read_text(encoding="utf-8"))
    clip = written_clip
    backup = info["_backup"]
    total = int(clip["totalFrames"])
    m = {"clipId": cid, "fbx": info["fbx"], "mirror": info["mirror"],
         "window": info["window"], "peakAnchorsRefined": info["peakAnchorsRefined"],
         "bladeAxisSigned": info.get("bladeAxisSigned"),
         "edgeAxisSigned": info.get("edgeAxisSigned"),
         "yawRefSrcFrame": info.get("yawRefSrcFrame"),
         "gripDistWindowMax": info.get("gripDistWindowMax")}
    assert sorted(clip["bones"].keys()) == sorted(BONES), f"{cid}: bone set mismatch"
    assert len(clip["keyFrames"]) >= 14, f"{cid}: <14 keyframes"
    for bone in BONES:
        assert len(clip["bones"][bone]) == len(clip["keyFrames"]), f"{cid}.{bone}: track length"
    rx_min, rx_max = {}, {}
    for bone in BONES:
        vals = []
        for kf in clip["bones"][bone]:
            for v in kf["pos"] + kf["rot"]:
                assert math.isfinite(v), f"{cid}.{bone}@{kf['frame']}: non-finite"
            vals.append(kf["rot"][0])
        rx_min[bone], rx_max[bone] = min(vals), max(vals)
    m["forearmRxMin"] = {"rightForearm": rx_min["rightForearm"], "leftForearm": rx_min["leftForearm"]}
    m["forearmRxMax"] = {"rightForearm": rx_max["rightForearm"], "leftForearm": rx_max["leftForearm"]}
    m["shinRxMin"] = {"rightShin": rx_min["rightShin"], "leftShin": rx_min["leftShin"]}
    m["shinRxMax"] = {"rightShin": rx_max["rightShin"], "leftShin": rx_max["leftShin"]}
    for b in ("rightForearm", "leftForearm"):
        assert rx_max[b] <= 15.0, f"{cid}.{b} rx max {rx_max[b]} > 15"
        assert rx_min[b] < -10.0, f"{cid}.{b} rx min {rx_min[b]} >= -10"
        for kf in clip["bones"][b]:
            assert abs(kf["rot"][1]) <= 0.01 and abs(kf["rot"][2]) <= 0.01, \
                f"{cid}.{b}@{kf['frame']}: forearm not pure hinge {kf['rot']}"
    for b in ("rightShin", "leftShin"):
        assert rx_min[b] >= -10.0, f"{cid}.{b} rx min {rx_min[b]} < -10"
        assert rx_max[b] > 10.0, f"{cid}.{b} rx max {rx_max[b]} <= 10"
        for kf in clip["bones"][b]:
            assert abs(kf["rot"][1]) <= 0.01 and abs(kf["rot"][2]) <= 0.01, \
                f"{cid}.{b}@{kf['frame']}: shin not pure hinge {kf['rot']}"
    root_max = max(abs(v) for kf in clip["bones"]["root"] for v in kf["pos"])
    root_radial_max = max(math.hypot(kf["pos"][0], kf["pos"][2]) for kf in clip["bones"]["root"])
    m["rootPosMaxAbs"] = root_max
    m["rootPosHorizRadialMax"] = round(root_radial_max, 4)
    m["profile"] = info.get("profile", "")
    # B-249c one-hand profile flags (telemetry + gate routing). Two-hand
    # profiles (incl. all B-249a/B-249b clips) keep every historical gate.
    _profile = info.get("profile", "")
    _is_one_hand = bool(_profile.startswith("one_hand_"))
    _is_jump_profile = _profile in ("jump_slam", "one_hand_jump_slam")
    _is_utility = _profile == "one_hand_utility"
    _is_throw = _profile == "one_hand_throw"
    # B-249d SCYTHE cast/buff profiles: non-swing skills verified by the
    # whole-body/right-hand action score (see the cast/buff block below).
    # scythe_buff has hitboxes=[]; its manifest actionWindow (carried in
    # info) substitutes the hitbox windows everywhere below.
    _is_scythe_cast = _profile == "scythe_cast"
    _is_scythe_buff = _profile == "scythe_buff"
    # B-249e: one_hand_cast / one_hand_buff share the scythe_cast /
    # scythe_buff action-score gates exactly (new profile names only;
    # existing scythe behaviour is unchanged).
    _is_cast_buff = _profile in (
        "scythe_cast", "scythe_buff", "one_hand_cast", "one_hand_buff"
    )
    _is_buff_profile = _profile in ("scythe_buff", "one_hand_buff")
    # B-249e: the holy MACE (viewer3d.js buildVoxelHolyMace) is a
    # symmetric +-X/+-Y four-flange blunt head on a +Z shaft with no
    # single cutting edge, so the edge dot is telemetry only for MACE
    # clips on every profile. No pre-existing clip uses MACE, so all
    # B-249a..d edge gates are unchanged.
    _is_mace = clip.get("weapon") == "MACE"
    # B-249f: the arcane STAFF (viewer3d.js buildVoxelArcaneStaff) is a
    # +Z shaft with +-X/+-Y symmetric cradle prongs (+-0.09 at z=0.88)
    # around a centre crystal orb (0.14 cube at z=0.98, tip z=1.08):
    # rotationally symmetric about the blade axis with no single
    # cutting edge, so the edge dot is telemetry only for STAFF clips
    # on every profile (same treatment as MACE above). No pre-existing
    # clip uses STAFF, so all B-249a..e edge gates are unchanged.
    _is_staff = clip.get("weapon") == "STAFF"
    # B-249g CROSSBOW (viewer3d.js buildVoxelCrossbow): +Z stock (centre
    # z=0.16), +-X symmetric prod (0.62 wide at z=0.38) + +-X string and a
    # loaded +Z bolt (tip z=0.52). There is no single cutting edge, so
    # the edge dot is telemetry only for CROSSBOW clips on every profile
    # (same treatment as MACE/STAFF above; is_axe stays ("AXE","SCYTHE")).
    # No pre-existing clip uses CROSSBOW, so B-249a..f gates are unchanged.
    # DIAMOND_SWORD is deliberately NOT exempted: it keeps the strict
    # SWORD +Y edge gate (is_axe=False, edge dot >= 0.70).
    _is_crossbow = clip.get("weapon") == "CROSSBOW"
    # B-249g leftWeapon choreography preservation (hunter only): the
    # backup leftWeapon track is an intentional multi-turn VFX dance
    # (root-space projectile orbit/spin/scale), not skeleton motion, so
    # for flagged clips it leaves the continuity/SLERP loops and is
    # checked by the dedicated preservation gate below instead.
    _preserve_lw = bool(info.get("_preserveLeftWeaponChoreography", info.get("preserveLeftWeaponChoreography", False)))
    _is_multi_stage = _profile in (
        "one_hand_combo", "one_hand_ult_combo", "one_hand_flurry", "one_hand_ult_flurry"
    ) or (
        # B-249d Wave-2 (patrol P1): two-hand ult_combo clips with >=2
        # hitboxes (necromancer_heavy_combo / necromancer_ult /
        # necromancer_ult_evolved; also warrior_ult_evolved) must clear
        # the same inter-hitbox speed-valley gate (<= 0.85) and record
        # tipSpeedValleysBetweenHitboxes metrics as the one-hand
        # multi-stage profiles above. Generation is unchanged (this
        # only routes verify_clip); a single-hitbox ult_combo, if ever
        # authored, is not multi-stage and stays valley-exempt.
        _profile == "ult_combo" and len(clip.get("hitboxes") or []) >= 2
    )
    m["isOneHand"] = _is_one_hand
    m["bladeAxisMode"] = info.get("bladeAxisMode", "grip")
    m["allowTurnedYawRef"] = bool(info.get("allowTurnedYawRef", False))
    m["gripBladeLineExemptOneHand"] = _is_one_hand
    m["isScytheCastBuff"] = _is_cast_buff
    m["isMace"] = _is_mace
    m["isStaff"] = _is_staff
    m["isCrossbow"] = _is_crossbow
    m["preserveLeftWeaponChoreography"] = _preserve_lw
    m["actionWindow"] = info.get("actionWindow")
    m["edgeDotExempt"] = _is_mace or _is_staff or _is_crossbow or _profile in ("warcry", "one_hand_utility", "one_hand_throw", "scythe_cast", "scythe_buff") or _is_cast_buff
    m["tipSpeedRatioExempt"] = _profile in ("warcry", "one_hand_utility", "scythe_cast", "scythe_buff") or _is_cast_buff
    _root_cap = float(info.get("rootPosCap", 0.55))
    m["rootPosCap"] = _root_cap
    # Strict radial cap (plan section 4: dash <= 0.85m with no tolerance;
    # pre-rounding clamp at cap-0.002 keeps the rounded JSON inside).
    assert root_max <= _root_cap, f"{cid}: root pos {root_max} > {_root_cap}"
    assert root_radial_max <= _root_cap, f"{cid}: root horizontal radial {root_radial_max} > {_root_cap}"
    for bone in BONES:
        last = clip["bones"][bone][-1]
        assert last["frame"] == total, f"{cid}.{bone}: last frame != total"
        _fm = euler_yxz_matrix(*last["rot"])
        _ftr = _fm[0][0] + _fm[1][1] + _fm[2][2]
        _fang = math.degrees(math.acos(clamp((_ftr - 1.0) / 2.0, -1.0, 1.0)))
        assert _fang < 0.01, f"{cid}.{bone}: final rot not identity (angle {_fang}) {last['rot']}"
    assert all(abs(v) < 1e-9 for v in clip["bones"]["root"][-1]["pos"]), f"{cid}: final root pos"
    # F0 principal-range gates (zero +-360 residuals).
    f0_max = 0.0
    for bone in BONES:
        if bone == "leftWeapon" and _preserve_lw:
            continue  # B-249g dedicated gate asserts its F0 principal range
        for v in clip["bones"][bone][0]["rot"]:
            f0_max = max(f0_max, abs(v))
    m["f0MaxAbsEuler"] = round(f0_max, 3)
    assert f0_max <= 180.0, f"{cid}: F0 euler {f0_max} > 180"
    f0_root_ry = abs(clip["bones"]["root"][0]["rot"][1])
    m["f0RootRyAbs"] = round(f0_root_ry, 3)
    assert f0_root_ry <= 60.0, f"{cid}: F0 root ry {f0_root_ry} > 60"
    # Continuity: max euler component step (limb bones; the weapon bone is
    # governed by its SO(3) step gate because weapon-local euler components
    # pass through the YXZ chart singularity during slash rolls, where
    # component steps are representation artifacts while SO(3) stays calm)
    # + SO(3) steps for limbs and weapon.
    max_step = 0.0
    max_weapon_euler = 0.0
    max_limb_so3 = 0.0
    max_weapon_so3 = 0.0
    for bone in BONES:
        tr = clip["bones"][bone]
        for i in range(1, len(tr)):
            comp_step = max(abs(tr[i]["rot"][c] - tr[i - 1]["rot"][c]) for c in range(3))
            if bone == "weapon":
                max_weapon_euler = max(max_weapon_euler, comp_step)
            elif bone == "leftWeapon" and _preserve_lw:
                # B-249g: intentional multi-turn VFX spin (may exceed the
                # 55deg skeleton step bound); covered by the dedicated
                # preservation gate below instead.
                pass
            else:
                max_step = max(max_step, comp_step)
            ang = _quat_dot_angle_deg(tr[i - 1]["rot"], tr[i]["rot"])
            if bone == "weapon":
                max_weapon_so3 = max(max_weapon_so3, ang)
            elif bone != "leftWeapon":
                max_limb_so3 = max(max_limb_so3, ang)
    m["maxEulerStepDeg"] = round(max_step, 2)
    m["maxLimbEulerStepDeg"] = round(max_step, 2)
    m["maxWeaponEulerStepDeg"] = round(max_weapon_euler, 2)
    m["maxLimbSo3StepDeg"] = round(max_limb_so3, 2)
    m["maxWeaponSo3StepDeg"] = round(max_weapon_so3, 2)
    assert max_step <= 55.0, f"{cid}: limb euler step {max_step} > 55"
    assert max_weapon_euler <= 65.0, f"{cid}: weapon euler step {max_weapon_euler} > 65"
    assert max_limb_so3 <= 55.0, f"{cid}: limb SO3 step {max_limb_so3} > 55"
    assert max_weapon_so3 <= 65.0, f"{cid}: weapon SO3 step {max_weapon_so3} > 65"
    # Wave-3 F0 snap-in gate: SO(3) angle of every bone at F0 from rest.
    def _so3_from_rest(rot):
        mm = euler_yxz_matrix(*rot)
        tr = mm[0][0] + mm[1][1] + mm[2][2]
        return math.degrees(math.acos(clamp((tr - 1.0) / 2.0, -1.0, 1.0)))

    f0_weapon_so3 = _so3_from_rest(clip["bones"]["weapon"][0]["rot"])
    f0_limb_so3 = max(
        _so3_from_rest(clip["bones"][b][0]["rot"])
        for b in BONES if b not in ("weapon", "leftWeapon")
    )
    m["f0WeaponSo3FromRestDeg"] = round(f0_weapon_so3, 2)
    m["f0LimbSo3FromRestDeg"] = round(f0_limb_so3, 2)
    assert f0_weapon_so3 <= 115.0, f"{cid}: F0 weapon SO3 {f0_weapon_so3} > 115"
    assert f0_limb_so3 <= 115.0, f"{cid}: F0 limb SO3 {f0_limb_so3} > 115"
    # Wave-3 runtime parity: raw linear euler lerp (as the runtime does) vs
    # quaternion SLERP deviation at u=0.25/0.5/0.75 of EVERY keyframe
    # interval, EVERY bone including weapon.
    max_dev = 0.0
    for bone in BONES:
        if bone == "leftWeapon" and _preserve_lw:
            continue  # B-249g: intentional multi-turn spin; dedicated gate below
        trk = clip["bones"][bone]
        for i in range(1, len(trk)):
            ra, rb = trk[i - 1]["rot"], trk[i]["rot"]
            qa = quat_of(euler_yxz_matrix(*ra))
            qb = quat_of(euler_yxz_matrix(*rb))
            for u in (0.25, 0.5, 0.75):
                lin = [ra[c] + (rb[c] - ra[c]) * u for c in range(3)]
                r_lin = euler_yxz_matrix(*lin)
                r_s = quat_slerp(qa, qb, u).to_matrix()
                trc = sum(r_lin[k][j] * r_s[k][j] for k in range(3) for j in range(3))
                dev = math.degrees(math.acos(clamp((trc - 1.0) / 2.0, -1.0, 1.0)))
                max_dev = max(max_dev, dev)
    m["maxLinearVsSlerpDevDeg"] = round(max_dev, 3)
    assert max_dev <= 10.0, f"{cid}: linear-vs-slerp dev {max_dev} > 10"
    if _preserve_lw:
        # B-249g dedicated gate: every dense integer frame of leftWeapon
        # must reproduce the backup track sampled with the runtime
        # Easing (sample_backup_track) in pos/rot/scale/space within
        # rounding (<= 0.002), stay finite, be frame-aligned with
        # keyFrames, start in the principal box and end at rest.
        _lw_trk = clip["bones"]["leftWeapon"]
        assert [kf["frame"] for kf in _lw_trk] == list(clip["keyFrames"]), \
            f"{cid}.leftWeapon: frame alignment vs keyFrames"
        _lw_max_diff = 0.0
        _lw_root_frames = 0
        for kf in _lw_trk:
            _ep, _er, _es, _esp = sample_backup_track(backup["bones"]["leftWeapon"], kf["frame"])
            _wp = [float(v) for v in kf["pos"]]
            _wr = [float(v) for v in kf["rot"]]
            _ws = [float(v) for v in kf.get("scale", [1.0, 1.0, 1.0])]
            for _v in _wp + _wr + _ws:
                assert math.isfinite(_v), f"{cid}.leftWeapon@{kf['frame']}: non-finite preserved value {_v}"
            _lw_max_diff = max(_lw_max_diff, max(abs(_wp[j] - _ep[j]) for j in range(3)))
            _lw_max_diff = max(_lw_max_diff, max(abs(_wr[j] - _er[j]) for j in range(3)))
            _lw_max_diff = max(_lw_max_diff, max(abs(_ws[j] - _es[j]) for j in range(3)))
            _wsp = _norm_space(kf.get("space"))
            assert _wsp == _esp, f"{cid}.leftWeapon@{kf['frame']}: space {_wsp} != backup {_esp}"
            if _wsp == "root":
                _lw_root_frames += 1
        m["leftWeaponPreserveMaxAbsDiff"] = round(_lw_max_diff, 4)
        m["leftWeaponPreserveFrameCount"] = len(_lw_trk)
        m["leftWeaponRootSpaceFrameCount"] = _lw_root_frames
        assert _lw_max_diff <= 0.002, f"{cid}: leftWeapon preservation diff {_lw_max_diff} > 0.002"
        _lw_f0_max = max(abs(v) for v in _lw_trk[0]["rot"])
        m["leftWeaponF0MaxAbsEuler"] = round(_lw_f0_max, 3)
        assert _lw_f0_max <= 180.0, f"{cid}: leftWeapon F0 euler {_lw_f0_max} > 180"
        assert all(abs(v) < 1e-9 for v in _lw_trk[-1]["rot"]), f"{cid}: leftWeapon final rot not rest {_lw_trk[-1]['rot']}"
        assert all(abs(v) < 1e-9 for v in _lw_trk[-1]["pos"]), f"{cid}: leftWeapon final pos not rest {_lw_trk[-1]['pos']}"
    # Body pitch/roll ranges + head clamp pinning.
    body_rx = [kf["rot"][0] for kf in clip["bones"]["body"]]
    body_rz_max = max(abs(kf["rot"][2]) for kf in clip["bones"]["body"])
    m["bodyRxRange"] = [round(min(body_rx), 2), round(max(body_rx), 2)]
    m["bodyRzMaxAbs"] = round(body_rz_max, 2)
    _body_rx_cap = float(info.get("bodyRxMaxAbs", 55.0))
    m["bodyRxCap"] = _body_rx_cap
    assert min(body_rx) >= -25.0 and max(body_rx) <= _body_rx_cap, f"{cid}: body rx range {m['bodyRxRange']}"
    _body_rz_cap = float(info.get("bodyRzMaxAbs", 35.0))
    m["bodyRzCap"] = _body_rz_cap
    assert body_rz_max <= _body_rz_cap, f"{cid}: body rz {body_rz_max} > {_body_rz_cap}"
    # Wave-3 honest head gate: checked against the actual 63deg soft-clamp
    # ceiling (35 + 28*(1-exp(...)) saturating gain, capped at 63), with a
    # consecutive-keyframe run limit at the >=60deg near-ceiling band.
    head_ry_max = max(abs(kf["rot"][1]) for kf in clip["bones"]["head"])
    run = best_run = 0
    for kf in clip["bones"]["head"]:
        if abs(kf["rot"][1]) >= 60.0:
            run += 1
            best_run = max(best_run, run)
        else:
            run = 0
    m["headRyMaxAbs"] = round(head_ry_max, 3)
    m["headRyRunAtLeast60"] = best_run
    m["headClampPinnedMaxRun"] = best_run
    assert head_ry_max <= 63.0, f"{cid}: head ry max {head_ry_max} > 63"
    assert best_run <= 2, f"{cid}: head ry>=60 run {best_run} > 2"
    # Legs: ry magnitude + knee forward (no backwards legs).
    leg_ry_max = 0.0
    for bone in ("rightLeg", "leftLeg"):
        for kf in clip["bones"][bone]:
            leg_ry_max = max(leg_ry_max, abs(kf["rot"][1]))
    m["legRyMaxAbs"] = round(leg_ry_max, 2)
    assert leg_ry_max <= 85.001, f"{cid}: leg ry {leg_ry_max} > 85"
    # Wave-3 knee-forward gate over HITBOX half frames: BOTH sub-measures
    # reported and asserted cleanly — per sample, front = max root-frame
    # knee z over legs, advance = max knee-ahead-of-foot over legs; the
    # mins over all hitbox samples must satisfy front >= 0.12,
    # advance >= 0.12, and combined max(front, advance) >= 0.18.
    rec_start = info["recStart"]
    hb_list = [(int(h["startFrame"]), int(h["endFrame"])) for h in clip["hitboxes"]]
    # B-249d: effective verification windows. Identical to hb_list for
    # every hitbox clip; scythe_buff (hitboxes=[]) verifies its manifest
    # actionWindow instead (generic for future priest/mage buff/heal).
    if _is_buff_profile:
        assert info.get("actionWindow") is not None, f"{cid}: buff profile without actionWindow"
    _hb_eff = hb_list or (
        [(int(info["actionWindow"][0]), int(info["actionWindow"][1]))]
        if info.get("actionWindow") else []
    )
    knee_combined_min_hb = None
    knee_adv_min_hb = None
    knee_front_min_hb = None
    knee_front_min_action = None
    for k in range(0, 2 * total + 1):
        f = k / 2.0
        adv = fk_knee_minus_foot_rootframe(clip, f)
        kz = fk_knee_z_rootframe(clip, f)
        front = max(kz["right"], kz["left"])
        if f <= rec_start:
            knee_front_min_action = front if knee_front_min_action is None else min(knee_front_min_action, front)
        if any(s <= f <= e for s, e in _hb_eff):
            lead = max(adv["right"], adv["left"])
            combined = max(front, lead)
            knee_combined_min_hb = combined if knee_combined_min_hb is None else min(knee_combined_min_hb, combined)
            knee_adv_min_hb = lead if knee_adv_min_hb is None else min(knee_adv_min_hb, lead)
            knee_front_min_hb = front if knee_front_min_hb is None else min(knee_front_min_hb, front)
    m["kneecapZMin"] = round(knee_combined_min_hb, 4)
    m["kneecapAdvanceMinHitbox"] = round(knee_adv_min_hb, 4)
    m["kneecapZFrontRootMinHitbox"] = round(knee_front_min_hb, 4)
    m["kneecapZMinFrontAction"] = round(knee_front_min_action, 4)
    assert knee_front_min_hb >= 0.12, f"{cid}: kneecap rootZ (hitbox) {knee_front_min_hb} < 0.12"
    assert knee_adv_min_hb >= 0.12, f"{cid}: kneecap advance (hitbox) {knee_adv_min_hb} < 0.12"
    assert knee_combined_min_hb >= 0.18, f"{cid}: kneecap combined (hitbox) {knee_combined_min_hb} < 0.18"
    # Grounded on EVERY integer frame (lift-interpolated) + strict keyframes.
    lift = info["liftSeries"]
    decode = info["decodeFrames"]

    def lift_at(f):
        if f <= decode[0]:
            return lift[0]
        if f >= decode[-1]:
            return lift[-1]
        for i in range(len(decode) - 1):
            if decode[i] <= f <= decode[i + 1]:
                span = max(1, decode[i + 1] - decode[i])
                return lift[i] + (lift[i + 1] - lift[i]) * (f - decode[i]) / span
        return lift[-1]

    # jump_slam: grounded band applies before takeoff / after landing
    # (lift ~ 0); airborne transition frames are covered by the separate
    # no-penetration gate below (plan gate 2).
    _ground_lift_thr = 0.015 if _is_jump_profile else 0.05
    worst_all = 0.0
    for k in range(0, 2 * total + 1):
        f = k / 2.0
        if lift_at(f) < _ground_lift_thr:
            fy, _, _ = fk_min_foot_y(clip, f)
            worst_all = max(worst_all, abs(fy))
    # Keyframe gate = solver exactness on EXACTLY grounded keys (lift == 0):
    # there the written footY must reproduce the solver target to <= 0.002m.
    # Lift-ramp transition keys (0 < lift < 0.015, jump takeoff/landing) are
    # not solver errors by construction (footY == lift_series); they remain
    # covered by the all-frames +/-0.015m gate above and, for jump_slam, by
    # the explicit pre-takeoff/post-landing band asserts below.
    worst_kf = 0.0
    for idx, df in enumerate(decode):
        if lift[idx] == 0.0:
            fy, _, _ = fk_min_foot_y(clip, float(df))
            worst_kf = max(worst_kf, abs(fy))
    m["allFramesGroundedMaxAbsMinFootY"] = round(worst_all, 4)
    m["groundedKeyframesMaxAbsMinFootY"] = round(worst_kf, 4)
    assert worst_all <= 0.015, f"{cid}: all-frames grounded err {worst_all} > 0.015"
    assert worst_kf <= 0.002, f"{cid}: keyframe grounded err {worst_kf} > 0.002"
    # B-249b jump_slam explicit grounded-takeoff gates (plan section 4):
    # (a) F0 and the whole pre-takeoff interval grounded [-0.015, +0.015]m,
    # (b) a real leap (maxFootY >= 0.15m), (c) the post-landing interval
    # grounded [-0.015, +0.015]m, (d) zero floor penetration on every 0.5F
    # sample (minFootY >= -0.015m). Airborne interval = lift >= 0.015 lane.
    if _is_jump_profile:
        _footy = {k / 2.0: fk_min_foot_y(clip, k / 2.0)[0] for k in range(0, 2 * total + 1)}
        _min_foot_all = min(_footy.values())
        _max_foot_all = max(_footy.values())
        _max_foot_f = max(_footy, key=lambda kk: _footy[kk])
        _air = [f for f in sorted(_footy) if lift_at(f) >= 0.015]
        assert _air, f"{cid}: jump_slam has no airborne interval"
        _first_air, _last_air = min(_air), max(_air)
        _pre = [f for f in sorted(_footy) if f < _first_air]
        _post = [f for f in sorted(_footy) if f > _last_air]
        m["minFootYAllFrames"] = round(_min_foot_all, 4)
        m["jumpF0FootY"] = round(_footy[0.0], 4)
        m["jumpMaxFootY"] = round(_max_foot_all, 4)
        m["jumpMaxFootYFrame"] = _max_foot_f
        m["jumpTakeoffLastGroundedFrame"] = max(_pre) if _pre else None
        m["jumpLandingFirstGroundedFrame"] = (_last_air + 0.5) if _post else None
        m["jumpPreTakeoffMaxAbsFootY"] = round(max((abs(_footy[f]) for f in _pre), default=0.0), 4)
        m["jumpPostLandingMaxAbsFootY"] = round(max((abs(_footy[f]) for f in _post), default=0.0), 4)
        assert -0.015 <= _footy[0.0] <= 0.015, f"{cid}: jump F0 footY {_footy[0.0]} outside [-0.015, +0.015]"
        assert all(-0.015 <= _footy[f] <= 0.015 for f in _pre), \
            f"{cid}: jump pre-takeoff footY outside [-0.015, +0.015] (maxAbs {m['jumpPreTakeoffMaxAbsFootY']})"
        assert _max_foot_all >= 0.15, f"{cid}: jump maxFootY {_max_foot_all} < 0.15 (no real leap)"
        assert _post and all(-0.015 <= _footy[f] <= 0.015 for f in _post), \
            f"{cid}: jump post-landing footY outside [-0.015, +0.015] (maxAbs {m['jumpPostLandingMaxAbsFootY']})"
        assert _min_foot_all >= -0.015, f"{cid}: jump floor penetration {_min_foot_all} < -0.015"
    # Tip speed structure (Wave-3, half-frame sampled span-1 speeds): the
    # GLOBAL peak must lie strictly inside a hitbox (zero tolerance), every
    # outside sample strictly below the hitbox max, windup bounded to
    # windupRatioMax, recovery settle (from hb_end+3) bounded to
    # recoveryRatioMax of the settle base (min per-hit max for multi-hit
    # clips), and no F1 spike. Legacy integer span-2 speeds are reported.
    tip_speed_int = {}
    for f in range(0, total + 1):
        t0, _, _, _ = fk_weapon_tip_and_edge(clip, max(0.0, f - 1.0))
        t1, _, _, _ = fk_weapon_tip_and_edge(clip, min(float(total), f + 1.0))
        tip_speed_int[f] = math.dist(t0, t1)
    hb = [(int(h["startFrame"]), int(h["endFrame"])) for h in clip["hitboxes"]] or ([(int(info["actionWindow"][0]), int(info["actionWindow"][1]))] if info.get("actionWindow") else [])
    min_hb_start = min(s for s, _ in hb)
    max_hb_end = max(e for _, e in hb)
    hb_max_int = max(tip_speed_int[f] for s, e in hb for f in range(s, e + 1))
    windup_int = [tip_speed_int[f] for f in range(0, min_hb_start - 3)]
    recovery_int = [tip_speed_int[f] for f in range(max_hb_end + 4, total + 1)]
    m["tipSpeedHitboxMax"] = round(hb_max_int, 4)
    m["tipSpeedWindupMax"] = round(max(windup_int) if windup_int else 0.0, 4)
    m["tipSpeedRecoveryMax"] = round(max(recovery_int) if recovery_int else 0.0, 4)

    tip_speed = {}
    tip_world_y = {}
    for k in range(0, 2 * total + 1):
        f = k / 2.0
        t0, _, _, _ = fk_weapon_tip_and_edge(clip, max(0.0, f - 0.5))
        t1, _, _, _ = fk_weapon_tip_and_edge(clip, min(float(total), f + 0.5))
        tip_speed[f] = math.dist(t0, t1)
        tip_world_y[f] = fk_weapon_tip_and_edge(clip, f)[0][1]

    def _in_hb(f):
        return any(s <= f <= e for s, e in hb)

    hb_half_max = max(v for f, v in tip_speed.items() if _in_hb(f))
    global_peak = max(tip_speed, key=lambda kk: tip_speed[kk])
    m["globalTipSpeedPeakFrame"] = global_peak
    if info.get("profile") == "warcry":
        # B-249b warcry: the roar pose (upper-body/head/arm surge), not the
        # blade tip, carries the hitbox-window peak. Roar score = right +
        # left wrist travel (m per half frame) + 0.01 * (body+head SO(3)
        # travel in degrees) over the same half-frame span (0.01 m/deg is
        # the arc length at a ~0.57m torso/head lever - physical scale).
        _roar = {}
        for k in range(0, 2 * total + 1):
            f = k / 2.0
            _wa0 = fk_wrist_elbow_body(clip, max(0.0, f - 0.5))[0]
            _wa1 = fk_wrist_elbow_body(clip, min(float(total), f + 0.5))[0]
            _wl0 = fk_left_wrist(clip, max(0.0, f - 0.5))
            _wl1 = fk_left_wrist(clip, min(float(total), f + 0.5))
            _, _rb0 = eval_clip_bone(clip, "body", max(0.0, f - 0.5))
            _, _rb1 = eval_clip_bone(clip, "body", min(float(total), f + 0.5))
            _, _rh0 = eval_clip_bone(clip, "head", max(0.0, f - 0.5))
            _, _rh1 = eval_clip_bone(clip, "head", min(float(total), f + 0.5))
            _roar[f] = (
                math.dist(_wa0, _wa1) + math.dist(_wl0, _wl1)
                + 0.01 * (_quat_dot_angle_deg(_rb0, _rb1) + _quat_dot_angle_deg(_rh0, _rh1))
            )
        # Live-segment scoping: the recovery return-to-rest is pose decay,
        # not a competing roar gesture, so it is bounded separately
        # (<= 1.5x the hitbox roar peak) instead of entering the peak race.
        _live = {f: v for f, v in _roar.items() if f <= rec_start}
        _roar_peak = max(_live, key=lambda kk: _live[kk])
        _roar_hb = max(v for f, v in _roar.items() if _in_hb(f))
        _roar_windup = max((v for f, v in _live.items() if f < min_hb_start), default=0.0)
        _roar_rec = max((v for f, v in _roar.items() if f > rec_start), default=0.0)
        m["roarScorePeakFrame"] = _roar_peak
        m["roarScoreHitboxMax"] = round(_roar_hb, 4)
        m["roarScoreWindupMax"] = round(_roar_windup, 4)
        m["roarScoreRecoveryMax"] = round(_roar_rec, 4)
        assert _in_hb(_roar_peak), f"{cid}: roar peak @{_roar_peak} outside hitboxes {hb}"
        assert _roar_windup < _roar_hb, f"{cid}: roar windup {_roar_windup} >= hitbox {_roar_hb}"
        assert _roar_rec <= 1.5 * _roar_hb, f"{cid}: roar recovery {_roar_rec} > 1.5*hitbox {_roar_hb}"
    if _is_utility:
        # B-249c one_hand_utility (smoke/detonate): non-swing skills, so the
        # blade-tip speed ratios and edge dot are exempt (telemetry). The
        # whole-body/right-hand action score (same physical definition as
        # the warcry roar score: both wrists + body/head travel) must peak
        # inside the hitbox on the live segment, stay below the hitbox max
        # in windup, and stay within 1.5x in recovery return motion.
        _action = {}
        for k in range(0, 2 * total + 1):
            f = k / 2.0
            _wa0 = fk_wrist_elbow_body(clip, max(0.0, f - 0.5))[0]
            _wa1 = fk_wrist_elbow_body(clip, min(float(total), f + 0.5))[0]
            _wl0 = fk_left_wrist(clip, max(0.0, f - 0.5))
            _wl1 = fk_left_wrist(clip, min(float(total), f + 0.5))
            _, _rb0 = eval_clip_bone(clip, "body", max(0.0, f - 0.5))
            _, _rb1 = eval_clip_bone(clip, "body", min(float(total), f + 0.5))
            _, _rh0 = eval_clip_bone(clip, "head", max(0.0, f - 0.5))
            _, _rh1 = eval_clip_bone(clip, "head", min(float(total), f + 0.5))
            _action[f] = (
                math.dist(_wa0, _wa1) + math.dist(_wl0, _wl1)
                + 0.01 * (_quat_dot_angle_deg(_rb0, _rb1) + _quat_dot_angle_deg(_rh0, _rh1))
            )
        _live_a = {f: v for f, v in _action.items() if f <= rec_start}
        _action_peak = max(_live_a, key=lambda kk: _live_a[kk])
        _action_hb = max(v for f, v in _action.items() if _in_hb(f))
        _action_windup = max((v for f, v in _live_a.items() if f < min_hb_start), default=0.0)
        _action_rec = max((v for f, v in _action.items() if f > rec_start), default=0.0)
        m["utilityActionPeakFrame"] = _action_peak
        m["utilityActionHitboxMax"] = round(_action_hb, 4)
        m["utilityActionWindupMax"] = round(_action_windup, 4)
        m["utilityActionRecoveryMax"] = round(_action_rec, 4)
        assert _in_hb(_action_peak), f"{cid}: utility action peak @{_action_peak} outside hitboxes {hb}"
        assert _action_windup < _action_hb, f"{cid}: utility windup {_action_windup} >= hitbox {_action_hb}"
        assert _action_rec <= 1.5 * _action_hb, f"{cid}: utility recovery {_action_rec} > 1.5*hitbox {_action_hb}"
    if _is_cast_buff:
        # B-249d scythe_cast / scythe_buff: non-swing casting and self-buff
        # skills, so blade-tip speed ratios, edge dot and two-hand grip are
        # telemetry only. The whole-body/right-hand action score (same
        # physical definition as warcry/one_hand_utility: both wrists +
        # body/head travel) must peak inside the verification window
        # (hitboxes for scythe_cast, manifest actionWindow for
        # scythe_buff) on the live segment, stay below the window max in
        # windup, and stay within 1.5x in recovery return motion.
        # Grounding, pure-hinge joints, blade-forearm and SLERP gates
        # above/below stay strict for these profiles.
        _action_cb = {}
        for k in range(0, 2 * total + 1):
            f = k / 2.0
            _wa0 = fk_wrist_elbow_body(clip, max(0.0, f - 0.5))[0]
            _wa1 = fk_wrist_elbow_body(clip, min(float(total), f + 0.5))[0]
            _wl0 = fk_left_wrist(clip, max(0.0, f - 0.5))
            _wl1 = fk_left_wrist(clip, min(float(total), f + 0.5))
            _, _rb0 = eval_clip_bone(clip, "body", max(0.0, f - 0.5))
            _, _rb1 = eval_clip_bone(clip, "body", min(float(total), f + 0.5))
            _, _rh0 = eval_clip_bone(clip, "head", max(0.0, f - 0.5))
            _, _rh1 = eval_clip_bone(clip, "head", min(float(total), f + 0.5))
            _action_cb[f] = (
                math.dist(_wa0, _wa1) + math.dist(_wl0, _wl1)
                + 0.01 * (_quat_dot_angle_deg(_rb0, _rb1) + _quat_dot_angle_deg(_rh0, _rh1))
            )
        _live_cb = {f: v for f, v in _action_cb.items() if f <= rec_start}
        _cb_peak = max(_live_cb, key=lambda kk: _live_cb[kk])
        _cb_win = max(v for f, v in _action_cb.items() if _in_hb(f))
        _cb_windup = max((v for f, v in _live_cb.items() if f < min_hb_start), default=0.0)
        _cb_rec = max((v for f, v in _action_cb.items() if f > rec_start), default=0.0)
        m["castBuffActionPeakFrame"] = _cb_peak
        m["castBuffActionWindowMax"] = round(_cb_win, 4)
        m["castBuffActionWindupMax"] = round(_cb_windup, 4)
        m["castBuffActionRecoveryMax"] = round(_cb_rec, 4)
        m["castBuffActionPeakInWindow"] = bool(_in_hb(_cb_peak))
        assert _in_hb(_cb_peak), f"{cid}: cast/buff action peak @{_cb_peak} outside window {hb}"
        assert _cb_windup < _cb_win, f"{cid}: cast/buff windup {_cb_windup} >= window {_cb_win}"
        assert _cb_rec <= 1.5 * _cb_win, f"{cid}: cast/buff recovery {_cb_rec} > 1.5*window {_cb_win}"
        if len(hb) >= 2:
            # B-249g multi-window cast gate (general _is_cast_buff route;
            # every B-249a-f cast clip has a single window, so this block
            # is inactive there and no existing metric changes). Each
            # hitbox window must carry its own action peak, windup must
            # stay below the SMALLEST per-window peak, recovery within
            # 1.5x that minimum, and adjacent windows must be separated
            # by an action valley <= 0.85x the smaller adjacent peak.
            _per_win_cb = []
            _per_win_cb_frames = []
            for _s, _e in hb:
                _seg = {f: v for f, v in _action_cb.items() if _s <= f <= _e}
                _pf = max(_seg, key=lambda kk: _seg[kk])
                _per_win_cb.append(_seg[_pf])
                _per_win_cb_frames.append(_pf)
            _cb_win_min = min(_per_win_cb)
            m["castBuffActionPerWindowMax"] = [round(v, 4) for v in _per_win_cb]
            m["castBuffActionPerWindowPeakFrames"] = _per_win_cb_frames
            assert _cb_windup < _cb_win_min, \
                f"{cid}: cast/buff windup {_cb_windup} >= min per-window peak {_cb_win_min}"
            assert _cb_rec <= 1.5 * _cb_win_min, \
                f"{cid}: cast/buff recovery {_cb_rec} > 1.5*min per-window peak {_cb_win_min}"
            _action_valleys = []
            for _hi in range(len(hb) - 1):
                _e1 = hb[_hi][1]
                _s2 = hb[_hi + 1][0]
                _gap_a = {f: v for f, v in _action_cb.items() if _e1 < f < _s2}
                assert _gap_a, f"{cid}: cast/buff windows {_hi}/{_hi + 1} have no gap frames"
                _vf = min(_gap_a, key=lambda kk: _gap_a[kk])
                _vv = _gap_a[_vf]
                _adj_a = min(_per_win_cb[_hi], _per_win_cb[_hi + 1])
                _action_valleys.append({
                    "betweenHitboxes": [_hi, _hi + 1],
                    "valleyFrame": _vf,
                    "valleyAction": round(_vv, 4),
                    "adjacentPeakMin": round(_adj_a, 4),
                    "valleyRatioToAdjacentMin": round(_vv / _adj_a, 4) if _adj_a > 0 else None,
                })
                assert _vv <= 0.85 * _adj_a, \
                    f"{cid}: cast/buff action valley between hitboxes {_hi}/{_hi + 1} not clear (valley {_vv} > 0.85*adjacent {_adj_a})"
            m["actionValleysBetweenHitboxes"] = _action_valleys
            m["actionValleyMaxRatio"] = round(max(v["valleyRatioToAdjacentMin"] for v in _action_valleys), 4)
    if _is_throw:
        # B-249c one_hand_throw (shuriken): edge dot exempt (telemetry), but
        # the right-wrist speed peak on the live segment must sit inside the
        # hitbox together with the tip peak (tip gates below stay strict).
        _wrist_spd = {}
        for k in range(0, 2 * total + 1):
            f = k / 2.0
            _w0 = fk_wrist_elbow_body(clip, max(0.0, f - 0.5))[0]
            _w1 = fk_wrist_elbow_body(clip, min(float(total), f + 0.5))[0]
            _wrist_spd[f] = math.dist(_w0, _w1)
        _live_w = {f: v for f, v in _wrist_spd.items() if f <= rec_start}
        _wrist_peak = max(_live_w, key=lambda kk: _live_w[kk])
        m["throwRightWristPeakFrame"] = _wrist_peak
        m["throwRightWristHitboxMax"] = round(max(v for f, v in _wrist_spd.items() if _in_hb(f)), 4)
        assert _in_hb(_wrist_peak), f"{cid}: throw right-wrist peak @{_wrist_peak} outside hitboxes {hb}"
    assert _in_hb(global_peak) or info.get("profile") == "warcry" or _is_utility or _is_cast_buff, f"{cid}: global tip peak @{global_peak} outside hitboxes {hb}"
    _is_warcry = info.get("profile") == "warcry"
    outside_max = max((v for f, v in tip_speed.items() if not _in_hb(f)), default=0.0)
    m["tipSpeedOutsideHitboxMax"] = round(outside_max, 4)
    assert _is_warcry or _is_utility or _is_cast_buff or outside_max < hb_half_max, f"{cid}: outside tip speed {outside_max} >= hitbox {hb_half_max}"
    windup_ratio_max = float(info.get("windupRatioMax", 0.78))
    recovery_ratio_max = float(info.get("recoveryRatioMax", 0.68))
    m["windupRatioMax"] = windup_ratio_max
    m["recoveryRatioMax"] = recovery_ratio_max
    windup_half = [v for f, v in tip_speed.items() if f <= min_hb_start - 1.5]
    windup_half_max = max(windup_half) if windup_half else 0.0
    m["tipSpeedWindupHalfMax"] = round(windup_half_max, 4)
    m["tipSpeedWindupRatio"] = round(windup_half_max / hb_half_max, 4) if hb_half_max > 0 else None
    assert _is_warcry or _is_utility or _is_cast_buff or windup_half_max <= windup_ratio_max * hb_half_max, \
        f"{cid}: windup {windup_half_max} > {windup_ratio_max}*hitbox {hb_half_max}"
    pre_hb_max = max((v for f, v in tip_speed.items() if f <= min_hb_start - 0.5), default=0.0)
    assert _is_warcry or _is_utility or _is_cast_buff or pre_hb_max < hb_half_max, f"{cid}: pre-hitbox tip speed {pre_hb_max} >= hitbox {hb_half_max}"
    f1_max = max(v for f, v in tip_speed.items() if f <= 2.0)
    m["tipSpeedF1Max"] = round(f1_max, 4)
    m["tipSpeedF1Ratio"] = round(f1_max / hb_half_max, 4) if hb_half_max > 0 else None
    assert f1_max <= 0.55 * hb_half_max, f"{cid}: F1 spike {f1_max} > 0.55*hitbox {hb_half_max}"
    per_hit_half = [max(v for f, v in tip_speed.items() if s <= f <= e) for s, e in hb]
    m["tipSpeedPerHitboxHalfMax"] = [round(v, 4) for v in per_hit_half]
    settle_base = min(per_hit_half) if len(per_hit_half) >= 2 else hb_half_max
    settle = [v for f, v in tip_speed.items() if f >= max_hb_end + 3.0]
    settle_max = max(settle) if settle else 0.0
    m["tipSpeedHitboxHalfMax"] = round(hb_half_max, 4)
    m["tipSpeedRecoverySettleHalfMax"] = round(settle_max, 4)
    m["tipSpeedRecoverySettleRatio"] = round(settle_max / settle_base, 4) if settle_base > 0 else None
    assert _is_warcry or _is_utility or _is_cast_buff or settle_max <= recovery_ratio_max * settle_base, \
        f"{cid}: recovery settle {settle_max} > {recovery_ratio_max}*base {settle_base}"
    post_hb_max = max((v for f, v in tip_speed.items() if f >= max_hb_end + 0.5), default=0.0)
    assert _is_warcry or _is_utility or _is_cast_buff or post_hb_max < hb_half_max, f"{cid}: post-hitbox tip speed {post_hb_max} >= hitbox {hb_half_max}"
    if len(per_hit_half) >= 2:
        m["tipSpeedPerHitboxMax"] = m["tipSpeedPerHitboxHalfMax"]
        assert _is_warcry or _is_utility or _is_cast_buff or min(per_hit_half) > windup_half_max, \
            f"{cid}: per-hit min {min(per_hit_half)} <= windup {windup_half_max}"
        assert _is_warcry or _is_utility or _is_cast_buff or min(per_hit_half) > settle_max, \
            f"{cid}: per-hit min {min(per_hit_half)} <= settle {settle_max}"
    if _is_multi_stage:
        # B-249c multi-stage one-hand profiles + B-249d ult_combo (>=2
        # hitboxes): EVERY hitbox window must
        # carry its own tip-speed peak (already bounded below by the
        # windup/settle asserts above) AND adjacent hitboxes must be
        # separated by a clear speed valley in the gap between them:
        # the gap minimum (strictly between the windows) must dip to at
        # most 85% of the smaller adjacent per-window peak.
        assert len(hb) >= 2, f"{cid}: multi-stage profile with <2 hitboxes {hb}"
        _valleys = []
        for _hi in range(len(hb) - 1):
            _s1, _e1 = hb[_hi]
            _s2, _e2 = hb[_hi + 1]
            _gap = {f: v for f, v in tip_speed.items() if _e1 < f < _s2}
            assert _gap, f"{cid}: multi-stage windows {_hi}/{_hi + 1} have no gap frames"
            _vf = min(_gap, key=lambda kk: _gap[kk])
            _vv = _gap[_vf]
            _adj = min(per_hit_half[_hi], per_hit_half[_hi + 1])
            _valleys.append({
                "betweenHitboxes": [_hi, _hi + 1],
                "valleyFrame": _vf,
                "valleySpeed": round(_vv, 4),
                "adjacentPeakMin": round(_adj, 4),
                "valleyRatioToAdjacentMin": round(_vv / _adj, 4) if _adj > 0 else None,
            })
            assert _vv < _adj, f"{cid}: no speed valley between hitboxes {_hi}/{_hi + 1} (valley {_vv} >= adjacent peak {_adj})"
            assert _vv <= 0.85 * _adj, f"{cid}: speed valley between hitboxes {_hi}/{_hi + 1} not clear (valley {_vv} > 0.85*adjacent {_adj})"
        m["tipSpeedValleysBetweenHitboxes"] = _valleys
        m["tipSpeedValleyMaxRatio"] = round(max(v["valleyRatioToAdjacentMin"] for v in _valleys), 4)
    # Overhead-slam timing (basic_3): tip-height apex before the hitbox.
    tip_y_peak_frame = max(tip_world_y, key=lambda kk: tip_world_y[kk])
    m["tipWorldYMax"] = round(tip_world_y[tip_y_peak_frame], 4)
    m["tipWorldYPeakFrame"] = tip_y_peak_frame
    if info.get("overheadSlam"):
        assert tip_y_peak_frame < min_hb_start, \
            f"{cid}: tip apex @{tip_y_peak_frame} not before hitbox start {min_hb_start}"
    # Wrist-in-front (windup+hitbox half frames, right wrist gated; left
    # wrist reported), blade-vs-forearm fold (hitbox <= 0.30 AND every half
    # frame of the whole clip <= 0.45), tip sweep into the hitbox, and
    # output-side two-hand grip telemetry (wrist distance + left wrist to
    # the blade line, computed from the written JSON via FK).
    wrist_zs, tip_rzs, tip_wzs = [], [], []
    blade_up_hb, blade_up_all = [], []
    f0_wrist_z = None
    wrist_z_windup_hb_min = None
    left_wrist_z_windup_hb_min = None
    grip_dists_out, left_blade_line_dists = [], []
    for k in range(0, 2 * total + 1):
        f = k / 2.0
        wr, el, bo, bf, _, blade_w = fk_wrist_elbow_body(clip, f)
        up = [el[i] - wr[i] for i in range(3)]
        n = math.sqrt(sum(v * v for v in up)) or 1.0
        bn = math.sqrt(sum(v * v for v in blade_w)) or 1.0
        bdot = sum((up[i] / n) * (blade_w[i] / bn) for i in range(3))
        blade_up_all.append(bdot)
        if f <= max_hb_end:
            wz = sum((wr[i] - bo[i]) * bf[i] for i in range(3))
            if f == 0.0:
                f0_wrist_z = wz
            wrist_z_windup_hb_min = wz if wrist_z_windup_hb_min is None else min(wrist_z_windup_hb_min, wz)
            lw0 = fk_left_wrist(clip, f)
            lwz = sum((lw0[i] - bo[i]) * bf[i] for i in range(3))
            left_wrist_z_windup_hb_min = lwz if left_wrist_z_windup_hb_min is None else min(left_wrist_z_windup_hb_min, lwz)
        if _in_hb(f):
            blade_up_hb.append(bdot)
            wrist_zs.append(sum((wr[i] - bo[i]) * bf[i] for i in range(3)))
            trz, twz = fk_tip_root_z(clip, f)
            tip_rzs.append(trz)
            tip_wzs.append(twz)
            lw = fk_left_wrist(clip, f)
            grip_dists_out.append(math.dist(lw, wr))
            bw = [blade_w[i] / bn for i in range(3)]
            rel = [lw[i] - wr[i] for i in range(3)]
            along = sum(rel[i] * bw[i] for i in range(3))
            perp = [rel[i] - bw[i] * along for i in range(3)]
            left_blade_line_dists.append(math.sqrt(sum(v * v for v in perp)))
    m["f0WristBodyZ"] = round(f0_wrist_z, 4)
    m["wristBodyZMinWindupHitbox"] = round(wrist_z_windup_hb_min, 4)
    m["leftWristBodyZMinWindupHitbox"] = round(left_wrist_z_windup_hb_min, 4)
    m["hitboxWristBodyZMin"] = round(min(wrist_zs), 4)
    m["hitboxTipRootZMax"] = round(max(tip_rzs), 4)
    m["hitboxTipRootZMean"] = round(sum(tip_rzs) / len(tip_rzs), 4)
    m["hitboxTipWorldZMax"] = round(max(tip_wzs), 4)
    m["hitboxTipWorldZMean"] = round(sum(tip_wzs) / len(tip_wzs), 4)
    m["bladeUpForearmDotMaxHitbox"] = round(max(blade_up_hb), 4)
    m["bladeUpForearmDotMaxAllFrames"] = round(max(blade_up_all), 4)
    m["bladeUpForearmDotMax"] = m["bladeUpForearmDotMaxHitbox"]
    m["outputWristDistHitboxMax"] = round(max(grip_dists_out), 4)
    m["outputLeftWristToBladeLineMax"] = round(max(left_blade_line_dists), 4)
    assert f0_wrist_z >= 0.0, f"{cid}: F0 wrist behind torso {f0_wrist_z}"
    # All profiles: wrist must stay at/above the chest plane (0.0 floor;
    # warrior_ult measures +0.0404 so the historical -0.12 relaxation is dead).
    _wrist_z_floor = 0.0
    m["wristZFloor"] = _wrist_z_floor
    assert wrist_z_windup_hb_min >= _wrist_z_floor, f"{cid}: wrist behind torso in windup/hitbox {wrist_z_windup_hb_min}"
    # Tip-forward gate on WORLD z (patrol wTipWorld): the blade must sweep
    # into the space in front of the character during the hitbox.
    assert max(tip_wzs) >= 0.45, f"{cid}: tip worldZ max {max(tip_wzs)} < 0.45"
    # tipZMeanMin: per-clip override (default 0.25). Full 360deg spin clips
    # average the tip circle's z toward the root height; the max gate above
    # still binds forward reach.
    _tipz_mean_min = float(info.get("tipZMeanMin", 0.25))
    m["tipZMeanMin"] = _tipz_mean_min
    assert (sum(tip_wzs) / len(tip_wzs)) >= _tipz_mean_min, f"{cid}: tip worldZ mean < {_tipz_mean_min}"
    assert max(blade_up_hb) <= 0.30, f"{cid}: blade up forearm (hitbox) {max(blade_up_hb)} > 0.30"
    assert max(blade_up_all) <= 0.45, f"{cid}: blade up forearm (all frames) {max(blade_up_all)} > 0.45"
    # warcry (Roar source): one-hand raised roar + claw, not a two-hand grip;
    # wrist distance / blade-line are reported telemetry for this profile.
    # B-249c: every one-hand profile exempts the two-hand grip/blade-line
    # gates the same way (telemetry recorded above as outputWristDist /
    # outputLeftWristToBladeLine maxima plus isOneHand/gripBladeLineExempt).
    _is_warcry_g = info.get("profile") == "warcry"
    _grip_cap = float(info.get("gripOutMaxAbs", 0.58))
    m["gripOutCap"] = _grip_cap
    assert _is_warcry_g or _is_one_hand or _is_cast_buff or max(grip_dists_out) <= _grip_cap, f"{cid}: output wrist dist {max(grip_dists_out)} > {_grip_cap}"
    # bladeLineMaxAbs: per-clip override (default 0.38) for overhead-hold /
    # barrel-spin poses where the left hand stacks along the forearm axis
    # rather than the blade axis (wrist distance stays gated at 0.58).
    _blade_line_cap = float(info.get("bladeLineMaxAbs", 0.38))
    m["bladeLineCap"] = _blade_line_cap
    assert _is_warcry_g or _is_one_hand or _is_cast_buff or max(left_blade_line_dists) <= _blade_line_cap, f"{cid}: left wrist to blade line {max(left_blade_line_dists)} > {_blade_line_cap}"
    # Edge alignment (signed; axe edge is local -Y).
    is_axe = clip["weapon"] in ("AXE", "SCYTHE")
    edge_dots = []
    for s, e in hb:
        for f in range(s, e + 1):
            t0, _, _, _ = fk_weapon_tip_and_edge(clip, max(0.0, f - 1.0))
            t1, _, _, _ = fk_weapon_tip_and_edge(clip, min(float(total), f + 1.0))
            _, _, edge_y_center, _ = fk_weapon_tip_and_edge(clip, float(f))
            vel = [t1[i] - t0[i] for i in range(3)]
            sp = math.sqrt(sum(v * v for v in vel))
            if sp < 1e-9:
                continue
            veln = [v / sp for v in vel]
            evec = [-v for v in edge_y_center] if is_axe else list(edge_y_center)
            en = math.sqrt(sum(v * v for v in evec)) or 1.0
            edge_dots.append(sum((evec[i] / en) * veln[i] for i in range(3)))
    m["hitboxEdgeDotMin"] = round(min(edge_dots), 4) if edge_dots else None
    m["hitboxEdgeDotMean"] = round(sum(edge_dots) / len(edge_dots), 4) if edge_dots else None
    assert (info.get("profile") == "warcry" or _is_utility or _is_throw or _is_cast_buff or _is_mace or _is_staff or _is_crossbow) or (edge_dots and min(edge_dots) >= 0.70), f"{cid}: edge dot min {m['hitboxEdgeDotMin']} < 0.70"
    # Non-keyframe metadata identical to the immutable backup + SHA parity.
    def strip(c):
        return {k: v for k, v in c.items() if k not in ("bones", "keyFrames")}
    m["nonKeyframeIdenticalToBackup"] = strip(clip) == strip(backup)
    assert m["nonKeyframeIdenticalToBackup"], f"{cid}: non-keyframe metadata drifted from backup"
    h_client = sha256(open(os.path.join(CLIENT_MOTIONS, f"{cid}.json"), "rb").read()).hexdigest()
    h_studio = sha256(open(os.path.join(STUDIO_MOTIONS, f"{cid}.json"), "rb").read()).hexdigest()
    m["sha256Client"] = h_client
    m["sha256Studio"] = h_studio
    m["sha256Match"] = h_client == h_studio == info["sha256"]
    assert m["sha256Match"], f"{cid}: SHA-256 mismatch"
    m["pass"] = True
    return m


def diag_clip(info):
    """Non-asserting metric dump used only when verify_clip fails, so one
    run surfaces every gate value at once (tuning aid; PASS runs identical)."""
    clip = info["_clip"]
    total = int(clip["totalFrames"])
    hb = [(int(h["startFrame"]), int(h["endFrame"])) for h in clip["hitboxes"]] or ([(int(info["actionWindow"][0]), int(info["actionWindow"][1]))] if info.get("actionWindow") else [])
    lift = info["liftSeries"]
    decode = info["decodeFrames"]
    d = {}

    def lift_at(f):
        if f <= decode[0]:
            return lift[0]
        if f >= decode[-1]:
            return lift[-1]
        for i in range(len(decode) - 1):
            if decode[i] <= f <= decode[i + 1]:
                span = max(1, decode[i + 1] - decode[i])
                return lift[i] + (lift[i + 1] - lift[i]) * (f - decode[i]) / span
        return lift[-1]

    def so3_rest(rot):
        mm = euler_yxz_matrix(*rot)
        tr = mm[0][0] + mm[1][1] + mm[2][2]
        return math.degrees(math.acos(clamp((tr - 1.0) / 2.0, -1.0, 1.0)))

    max_step = max_we = max_lso3 = max_wso3 = 0.0
    max_dev = 0.0
    for bone in BONES:
        tr = clip["bones"][bone]
        for i in range(1, len(tr)):
            cs = max(abs(tr[i]["rot"][c] - tr[i - 1]["rot"][c]) for c in range(3))
            ang = _quat_dot_angle_deg(tr[i - 1]["rot"], tr[i]["rot"])
            if bone == "weapon":
                max_we = max(max_we, cs)
                max_wso3 = max(max_wso3, ang)
            else:
                max_step = max(max_step, cs)
                if bone != "leftWeapon":
                    max_lso3 = max(max_lso3, ang)
            qa = quat_of(euler_yxz_matrix(*tr[i - 1]["rot"]))
            qb = quat_of(euler_yxz_matrix(*tr[i]["rot"]))
            for u in (0.25, 0.5, 0.75):
                lin = [tr[i - 1]["rot"][c] + (tr[i]["rot"][c] - tr[i - 1]["rot"][c]) * u for c in range(3)]
                r_lin = euler_yxz_matrix(*lin)
                r_s = quat_slerp(qa, qb, u).to_matrix()
                trc = sum(r_lin[k][j] * r_s[k][j] for k in range(3) for j in range(3))
                max_dev = max(max_dev, math.degrees(math.acos(clamp((trc - 1.0) / 2.0, -1.0, 1.0))))
    d["diagMaxLimbEulerStep"] = round(max_step, 2)
    d["diagMaxWeaponEulerStep"] = round(max_we, 2)
    d["diagMaxLimbSo3Step"] = round(max_lso3, 2)
    d["diagMaxWeaponSo3Step"] = round(max_wso3, 2)
    d["diagMaxLinearVsSlerpDev"] = round(max_dev, 3)
    d["diagF0WeaponSo3"] = round(so3_rest(clip["bones"]["weapon"][0]["rot"]), 2)
    d["diagF0LimbSo3Max"] = round(max(so3_rest(clip["bones"][b][0]["rot"]) for b in BONES if b not in ("weapon", "leftWeapon")), 2)
    d["diagF0MaxAbsEuler"] = round(max(abs(v) for b in BONES for v in clip["bones"][b][0]["rot"]), 3)
    d["diagF0RootRy"] = round(abs(clip["bones"]["root"][0]["rot"][1]), 3)
    d["diagFinalRestMaxAngle"] = round(max(so3_rest(clip["bones"][b][-1]["rot"]) for b in BONES), 4)
    brx = [k["rot"][0] for k in clip["bones"]["body"]]
    d["diagBodyRxRange"] = [round(min(brx), 2), round(max(brx), 2)]
    d["diagBodyRzMax"] = round(max(abs(k["rot"][2]) for k in clip["bones"]["body"]), 2)
    d["diagLegRyMax"] = round(max(abs(k["rot"][1]) for b in ("rightLeg", "leftLeg") for k in clip["bones"][b]), 2)
    d["diagHeadRyMax"] = round(max(abs(k["rot"][1]) for k in clip["bones"]["head"]), 2)
    d["diagForearmRxR"] = [round(min(k["rot"][0] for k in clip["bones"]["rightForearm"]), 1), round(max(k["rot"][0] for k in clip["bones"]["rightForearm"]), 1)]
    d["diagShinRxR"] = [round(min(k["rot"][0] for k in clip["bones"]["rightShin"]), 1), round(max(k["rot"][0] for k in clip["bones"]["rightShin"]), 1)]
    d["diagRootRadialMax"] = round(max(math.hypot(k["pos"][0], k["pos"][2]) for k in clip["bones"]["root"]), 4)
    # knees + grounding + tips at half frames
    kf_min = ka_min = kc_min = None
    worst_g = 0.0
    min_foot = 1e9
    tip_speed = {}
    tip_y = {}
    for k in range(0, 2 * total + 1):
        f = k / 2.0
        adv = fk_knee_minus_foot_rootframe(clip, f)
        kz = fk_knee_z_rootframe(clip, f)
        front = max(kz["right"], kz["left"])
        if any(s <= f <= e for s, e in hb):
            lead = max(adv["right"], adv["left"])
            kc_min = max(front, lead) if kc_min is None else min(kc_min, max(front, lead))
            ka_min = lead if ka_min is None else min(ka_min, lead)
            kf_min = front if kf_min is None else min(kf_min, front)
        fy = fk_min_foot_y(clip, f)[0]
        min_foot = min(min_foot, fy)
        if lift_at(f) < (0.015 if info.get("profile") in ("jump_slam", "one_hand_jump_slam") else 0.05):
            worst_g = max(worst_g, abs(fy))
        t0 = fk_weapon_tip_and_edge(clip, max(0.0, f - 0.5))[0]
        t1 = fk_weapon_tip_and_edge(clip, min(float(total), f + 0.5))[0]
        tip_speed[f] = math.dist(t0, t1)
        tip_y[f] = fk_weapon_tip_and_edge(clip, f)[0][1]
    d["diagKneeFrontMinHb"] = round(kf_min, 4) if kf_min is not None else None
    d["diagKneeAdvanceMinHb"] = round(ka_min, 4) if ka_min is not None else None
    d["diagKneeCombinedMinHb"] = round(kc_min, 4) if kc_min is not None else None
    d["diagGroundedWorstLift004"] = round(worst_g, 4)
    d["diagMinFootYAll"] = round(min_foot, 4)
    d["diagF0FootY"] = round(fk_min_foot_y(clip, 0.0)[0], 4)
    _foot_peak_f = max(range(0, 2 * total + 1), key=lambda kk: fk_min_foot_y(clip, kk / 2.0)[0])
    d["diagMaxFootY"] = round(fk_min_foot_y(clip, _foot_peak_f / 2.0)[0], 4)
    d["diagMaxFootYFrame"] = _foot_peak_f / 2.0
    hb_max = max(v for f, v in tip_speed.items() if any(s <= f <= e for s, e in hb))
    peak_f = max(tip_speed, key=lambda kk: tip_speed[kk])
    d["diagTipPeakFrame"] = peak_f
    d["diagTipHbMax"] = round(hb_max, 4)
    d["diagTipOutsideMax"] = round(max((v for f, v in tip_speed.items() if not any(s <= f <= e for s, e in hb)), default=0.0), 4)
    minhb = min(s for s, _ in hb)
    maxhb = max(e for _, e in hb)
    wmax = max((v for f, v in tip_speed.items() if f <= minhb - 1.5), default=0.0)
    d["diagTipWindupMax"] = round(wmax, 4)
    d["diagTipWindupRatio"] = round(wmax / hb_max, 4) if hb_max > 0 else None
    d["diagTipF1Ratio"] = round(max(v for f, v in tip_speed.items() if f <= 2.0) / hb_max, 4) if hb_max > 0 else None
    per_hit = [max(v for f, v in tip_speed.items() if s <= f <= e) for s, e in hb]
    d["diagTipPerHitMax"] = [round(v, 4) for v in per_hit]
    settle = max((v for f, v in tip_speed.items() if f >= maxhb + 3.0), default=0.0)
    base = min(per_hit)
    d["diagTipSettleMax"] = round(settle, 4)
    d["diagTipSettleRatio"] = round(settle / base, 4) if base > 0 else None
    _tpy = max(tip_y, key=lambda kk: tip_y[kk])
    d["diagTipYPeakFrame"] = _tpy
    d["diagTipYMax"] = round(tip_y[_tpy], 4)
    # wrist / blade gates
    wz_min = None
    blade_hb, blade_all = [], []
    tipwz = []
    grip_out, blade_line = [], []
    edge_dots = []
    is_axe = clip["weapon"] in ("AXE", "SCYTHE")
    for k in range(0, 2 * total + 1):
        f = k / 2.0
        wr, el, bo, bf, _, blade_w = fk_wrist_elbow_body(clip, f)
        up = [el[i] - wr[i] for i in range(3)]
        n = math.sqrt(sum(v * v for v in up)) or 1.0
        bn = math.sqrt(sum(v * v for v in blade_w)) or 1.0
        bdot = sum((up[i] / n) * (blade_w[i] / bn) for i in range(3))
        blade_all.append(bdot)
        if f <= maxhb:
            wz = sum((wr[i] - bo[i]) * bf[i] for i in range(3))
            wz_min = wz if wz_min is None else min(wz_min, wz)
        if any(s <= f <= e for s, e in hb):
            blade_hb.append(bdot)
            tipwz.append(fk_tip_root_z(clip, f)[1])
            lw = fk_left_wrist(clip, f)
            grip_out.append(math.dist(lw, wr))
            bw = [blade_w[i] / bn for i in range(3)]
            rel = [lw[i] - wr[i] for i in range(3)]
            along = sum(rel[i] * bw[i] for i in range(3))
            perp = [rel[i] - bw[i] * along for i in range(3)]
            blade_line.append(math.sqrt(sum(v * v for v in perp)))
    d["diagWristZMinWindupHb"] = round(wz_min, 4) if wz_min is not None else None
    d["diagTipWorldZMaxHb"] = round(max(tipwz), 4) if tipwz else None
    d["diagTipWorldZMeanHb"] = round(sum(tipwz) / len(tipwz), 4) if tipwz else None
    d["diagBladeUpHb"] = round(max(blade_hb), 4) if blade_hb else None
    d["diagBladeUpAll"] = round(max(blade_all), 4)
    d["diagGripOutHbMax"] = round(max(grip_out), 4) if grip_out else None
    d["diagBladeLineHbMax"] = round(max(blade_line), 4) if blade_line else None
    for s, e in hb:
        for f in range(s, e + 1):
            t0 = fk_weapon_tip_and_edge(clip, max(0.0, f - 1.0))[0]
            t1 = fk_weapon_tip_and_edge(clip, min(float(total), f + 1.0))[0]
            _, _, ey, _ = fk_weapon_tip_and_edge(clip, float(f))
            vel = [t1[i] - t0[i] for i in range(3)]
            sp = math.sqrt(sum(v * v for v in vel))
            if sp < 1e-9:
                continue
            evec = [-v for v in ey] if is_axe else list(ey)
            en = math.sqrt(sum(v * v for v in evec)) or 1.0
            edge_dots.append(sum((evec[i] / en) * (vel[i] / sp) for i in range(3)))
    d["diagEdgeDotMin"] = round(min(edge_dots), 4) if edge_dots else None
    d["diagEdgeDotMean"] = round(sum(edge_dots) / len(edge_dots), 4) if edge_dots else None
    if info.get("profile") == "warcry":
        roar = {}
        for k in range(0, 2 * total + 1):
            f = k / 2.0
            wa0 = fk_wrist_elbow_body(clip, max(0.0, f - 0.5))[0]
            wa1 = fk_wrist_elbow_body(clip, min(float(total), f + 0.5))[0]
            wl0 = fk_left_wrist(clip, max(0.0, f - 0.5))
            wl1 = fk_left_wrist(clip, min(float(total), f + 0.5))
            _, rb0 = eval_clip_bone(clip, "body", max(0.0, f - 0.5))
            _, rb1 = eval_clip_bone(clip, "body", min(float(total), f + 0.5))
            _, rh0 = eval_clip_bone(clip, "head", max(0.0, f - 0.5))
            _, rh1 = eval_clip_bone(clip, "head", min(float(total), f + 0.5))
            roar[f] = math.dist(wa0, wa1) + math.dist(wl0, wl1) + 0.01 * (_quat_dot_angle_deg(rb0, rb1) + _quat_dot_angle_deg(rh0, rh1))
        _live = {f: v for f, v in roar.items() if f <= info.get("recStart", 10**9)}
        rp = max(_live, key=lambda kk: _live[kk])
        d["diagRoarPeakFrame"] = rp
        d["diagRoarHbMax"] = round(max(v for f, v in roar.items() if any(s <= f <= e for s, e in hb)), 4)
        d["diagRoarWindupMax"] = round(max((v for f, v in _live.items() if f < min(s for s, _ in hb)), default=0.0), 4)
        d["diagRoarRecoveryMax"] = round(max((v for f, v in roar.items() if f > info.get("recStart", 10**9)), default=0.0), 4)
        d["diagRoarOutsideMax"] = d["diagRoarWindupMax"]
    if info.get("profile") in ("one_hand_utility", "one_hand_throw", "scythe_cast", "scythe_buff", "one_hand_cast", "one_hand_buff"):
        _act = {}
        _wr = {}
        for k in range(0, 2 * total + 1):
            f = k / 2.0
            wa0 = fk_wrist_elbow_body(clip, max(0.0, f - 0.5))[0]
            wa1 = fk_wrist_elbow_body(clip, min(float(total), f + 0.5))[0]
            wl0 = fk_left_wrist(clip, max(0.0, f - 0.5))
            wl1 = fk_left_wrist(clip, min(float(total), f + 0.5))
            _, rb0 = eval_clip_bone(clip, "body", max(0.0, f - 0.5))
            _, rb1 = eval_clip_bone(clip, "body", min(float(total), f + 0.5))
            _, rh0 = eval_clip_bone(clip, "head", max(0.0, f - 0.5))
            _, rh1 = eval_clip_bone(clip, "head", min(float(total), f + 0.5))
            _act[f] = math.dist(wa0, wa1) + math.dist(wl0, wl1) + 0.01 * (_quat_dot_angle_deg(rb0, rb1) + _quat_dot_angle_deg(rh0, rh1))
            _wr[f] = math.dist(wa0, wa1)
        _live_u = {f: v for f, v in _act.items() if f <= info.get("recStart", 10**9)}
        _live_wr = {f: v for f, v in _wr.items() if f <= info.get("recStart", 10**9)}
        d["diagActionPeakFrame"] = max(_live_u, key=lambda kk: _live_u[kk])
        d["diagActionHbMax"] = round(max(v for f, v in _act.items() if any(s <= f <= e for s, e in hb)), 4)
        d["diagActionWindupMax"] = round(max((v for f, v in _live_u.items() if f < min(s for s, _ in hb)), default=0.0), 4)
        d["diagActionRecoveryMax"] = round(max((v for f, v in _act.items() if f > info.get("recStart", 10**9)), default=0.0), 4)
        d["diagRightWristPeakFrame"] = max(_live_wr, key=lambda kk: _live_wr[kk])
        d["diagRightWristHbMax"] = round(max(v for f, v in _wr.items() if any(s <= f <= e for s, e in hb)), 4)
    return d


def main():
    backup_dir, fbx_override, manifest_path, metrics_path = parse_cli_args()
    assert os.path.isdir(backup_dir), f"Backup dir missing: {backup_dir}"
    with open(manifest_path, "r", encoding="utf-8") as fh:
        manifest = json.load(fh)
    for _spec in manifest.get("clips", []):
        _p = _spec.get("profile", "")
        if _p and _p not in PROFILE_DEFAULTS:
            raise SystemExit(
                f"Unknown profile {_p!r} in clip {_spec.get('clipId', '?')} "
                f"(known: {', '.join(sorted(PROFILE_DEFAULTS))})"
            )
    batch_label = str(manifest.get("batch", "B-247"))
    fbx_dir = fbx_override or os.environ.get("B247_FBX_DIR", manifest["characters"]["fbxDir"])
    results = []
    all_pass = True
    for spec in manifest["clips"]:
        try:
            info = retarget_clip(spec, manifest, fbx_dir, backup_dir)
        except Exception as exc:  # per-clip isolation: record FAIL, keep going
            import traceback

            traceback.print_exc()
            all_pass = False
            results.append({"clipId": spec.get("clipId", "?"), "pass": False, "error": f"retarget: {exc}"})
            print(f"{batch_label}_CLIP_CRASH {spec.get('clipId', '?')}: {exc}", flush=True)
            continue
        try:
            metrics = verify_clip(info)
        except AssertionError as exc:
            all_pass = False
            metrics = {"clipId": info["clipId"], "pass": False, "error": str(exc)}
            try:
                metrics.update(diag_clip(info))
            except Exception as _dexc:  # diag must never mask the real failure
                metrics["diagError"] = str(_dexc)
            print(f"{batch_label}_CLIP_FAIL {info['clipId']}: {exc}", flush=True)
        metrics.update(
            {
                "heightM": info["heightM"],
                "scale": info["scale"],
                "nativeFps": info["nativeFps"],
                "restBasisBlender": info["restBasisBlender"],
                "yaw0Deg": info["yaw0Deg"],
                "peakHandSpeedMps": info["peakHandSpeedMps"],
                "eulerRoundtripMaxErr": info["eulerRoundtripMaxErr"],
                "steerMaxDevDeg": info.get("steerMaxDevDeg"),
                "reconMedian": info["reconMedian"],
                "totalFrames": info["totalFrames"],
                "keyframeCount": len(info["decodeFrames"]),
                "recStart": info["recStart"],
                "leadInFrames": info.get("leadInFrames"),
                "overheadSlam": info.get("overheadSlam"),
            }
        )
        results.append(metrics)
        print(
            f"{batch_label}_CLIP_DONE {info['clipId']} fbx={info['fbx']} window={info['window']} "
            f"mirror={info['mirror']} blade={info.get('bladeAxisSigned')} "
            f"anchors={info['peakAnchorsRefined']} pass={metrics.get('pass')}",
            flush=True,
        )
    audit = {
        "batch": batch_label,
        "description": manifest.get(
            "purpose",
            "Deterministic Blender 4.5.17 LTS CLI Mixamo retarget metrics (patrol-hardened gates).",
        ),
        "pass": all_pass and all(r.get("pass") for r in results),
        "backupDir": backup_dir,
        "manifest": manifest_path,
        "clips": results,
    }
    _metrics_dir = os.path.dirname(metrics_path)
    if _metrics_dir:
        os.makedirs(_metrics_dir, exist_ok=True)
    with open(metrics_path, "w", encoding="utf-8") as fh:
        json.dump(audit, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    print(f"{batch_label}_RESULT {'PASS' if audit['pass'] else 'FAIL'} metrics={metrics_path}", flush=True)
    if not audit["pass"]:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
