import { BONE_NAMES, clamp, evaluatePose, getActiveSpans } from "/motion-eval.js";
import { CombatViewer3D } from "/viewer3d.js";
import { CombatTimelineUI } from "/timeline.js";
import { SidePanelController } from "/feedback.js";

const $ = (id) => document.getElementById(id);
const MAX_HISTORY = 50;

const state = {
  clips: [],
  jobFilter: "all",
  motion: null,
  currentFrame: 0,
  frameFloat: 0,
  playing: false,
  speed: 1,
  loopA: 0,
  loopB: 0,
  loopEnabled: false,
  selected: null,
  lastRafTs: 0,
  undoStack: [],
  redoStack: [],
  revision: 0,
  savedRevision: 0,
  dirty: false,
  lastSnapshotKey: null,
  lastSnapshotTime: 0,
};

function cloneData(obj) {
  return obj == null ? null : structuredClone(obj);
}

function roundTo(val, digits) {
  const p = Math.pow(10, digits);
  return Math.round((Number(val) || 0) * p) / p;
}

function setStatus(text, kind = "") {
  const el = $("statusMsg");
  el.textContent = text;
  el.className = `status-msg${kind ? ` ${kind}` : ""}`;
}

function setDirty(dirty) {
  state.dirty = Boolean(dirty);
  const btn = $("btnSaveJson");
  if (btn) {
    btn.textContent = state.dirty ? "JSON保存 *" : "JSON保存";
    btn.classList.toggle("dirty", state.dirty);
  }
}

function updateHistoryButtons() {
  const btnUndo = $("btnUndo");
  const btnRedo = $("btnRedo");
  if (btnUndo) btnUndo.disabled = state.undoStack.length === 0;
  if (btnRedo) btnRedo.disabled = state.redoStack.length === 0;
}

function pushHistorySnapshot(coalesceKey = null) {
  if (!state.motion) return;
  const now = Date.now();
  if (
    coalesceKey &&
    state.lastSnapshotKey === coalesceKey &&
    now - state.lastSnapshotTime < 600 &&
    state.undoStack.length > 0
  ) {
    state.lastSnapshotTime = now;
    setDirty(state.revision !== state.savedRevision);
    return;
  }
  state.undoStack.push({
    motion: cloneData(state.motion),
    selected: cloneData(state.selected),
    revision: state.revision,
  });
  if (state.undoStack.length > MAX_HISTORY) {
    state.undoStack.shift();
  }
  state.revision += 1;
  state.redoStack = [];
  state.lastSnapshotKey = coalesceKey;
  state.lastSnapshotTime = now;
  setDirty(state.revision !== state.savedRevision);
  updateHistoryButtons();
}

function syncMotionMetaUI() {
  if (!state.motion) return;
  $("weaponBadge").textContent = state.motion.weapon || "SWORD";
  const meta = state.clips.find((c) => c.id === state.motion.id);
  if (meta) {
    meta.name = state.motion.name;
    meta.weapon = state.motion.weapon;
    meta.totalFrames = state.motion.totalFrames;
    const opt = Array.from($("clipSelect").options).find((o) => o.value === state.motion.id);
    if (opt) opt.textContent = `${state.motion.id} — ${state.motion.name}`;
  }
}

function applyRestoredMotion() {
  if (!state.motion) return;
  state.currentFrame = clamp(state.currentFrame, 0, state.motion.totalFrames);
  state.frameFloat = state.currentFrame;
  state.loopB = clamp(state.loopB, 0, state.motion.totalFrames);
  syncMotionMetaUI();
  timeline.setMotion(state.motion);
  timeline.setSelected(state.selected);
  timeline.setAbLoop(state.loopA, state.loopB, state.loopEnabled);
  viewer.setSelectedBone(state.selected?.track === "bones" ? state.selected.bone : null);
  sidePanel.setContext(state.motion, state.currentFrame, state.selected);
  renderCurrentFrame();
  updateHistoryButtons();
}

function undo() {
  if (state.undoStack.length === 0 || !state.motion) return false;
  state.redoStack.push({
    motion: cloneData(state.motion),
    selected: cloneData(state.selected),
    revision: state.revision,
  });
  const prev = state.undoStack.pop();
  state.motion = prev.motion;
  state.selected = prev.selected;
  state.revision = prev.revision ?? 0;
  state.lastSnapshotKey = null;
  setDirty(state.revision !== state.savedRevision);
  applyRestoredMotion();
  setStatus("元に戻しました", "ok");
  return true;
}

function redo() {
  if (state.redoStack.length === 0 || !state.motion) return false;
  state.undoStack.push({
    motion: cloneData(state.motion),
    selected: cloneData(state.selected),
    revision: state.revision,
  });
  if (state.undoStack.length > MAX_HISTORY) {
    state.undoStack.shift();
  }
  const next = state.redoStack.pop();
  state.motion = next.motion;
  state.selected = next.selected;
  state.revision = next.revision ?? (state.revision + 1);
  state.lastSnapshotKey = null;
  setDirty(state.revision !== state.savedRevision);
  applyRestoredMotion();
  setStatus("やり直しました", "ok");
  return true;
}

function makeUniqueEventId(prefix, list) {
  const used = new Set((list || []).map((x) => x.id));
  let idx = (list || []).length + 1;
  let id = `${prefix}_${String(idx).padStart(2, "0")}`;
  while (used.has(id)) {
    idx += 1;
    id = `${prefix}_${String(idx).padStart(2, "0")}`;
  }
  return id;
}

function selectEvent(sel, jumpIfOutside = true) {
  state.selected = sel;
  viewer.setSelectedBone(sel?.track === "bones" ? sel.bone : null);
  timeline.setSelected(sel);
  sidePanel.setContext(state.motion, state.currentFrame, sel);
  if (sel && jumpIfOutside) {
    if (sel.track === "bones" || sel.track === "sounds") {
      if (Number.isFinite(Number(sel.frame)) && Number(sel.frame) !== state.currentFrame) {
        setFrame(Number(sel.frame));
        return;
      }
    } else if (
      sel.startFrame !== undefined &&
      (state.currentFrame < sel.startFrame || state.currentFrame > sel.endFrame)
    ) {
      setFrame(sel.startFrame);
      return;
    }
  }
  renderCurrentFrame();
}

function selectBone(boneName, targetFrame = null) {
  if (!state.motion || !BONE_NAMES.includes(boneName)) return null;
  const f = targetFrame !== null && targetFrame !== undefined
    ? clamp(Math.round(targetFrame), 0, state.motion.totalFrames)
    : state.currentFrame;
  const list = state.motion.bones?.[boneName] || [];
  const idx = list.findIndex((k) => Number(k.frame) === f);
  const sel = {
    track: "bones",
    id: boneName,
    bone: boneName,
    index: idx >= 0 ? idx : 0,
    frame: f,
  };
  selectEvent(sel, false);
  return sel;
}

function addEvent(trackKey, opts = {}) {
  if (!state.motion) return null;
  const m = state.motion;
  const total = Math.max(1, m.totalFrames);
  const f = clamp(Math.round(state.currentFrame), 0, total);
  pushHistorySnapshot(null);

  let sel = null;
  if (trackKey === "bones") {
    const bone = BONE_NAMES.includes(opts?.bone)
      ? opts.bone
      : (state.selected?.track === "bones" && BONE_NAMES.includes(state.selected.bone)
        ? state.selected.bone
        : "rightArm");
    if (!m.bones) m.bones = {};
    if (!Array.isArray(m.bones[bone])) m.bones[bone] = [];
    const pose = evaluatePose(m, f)[bone] || { pos: [0, 0, 0], rot: [0, 0, 0], scale: [1, 1, 1], space: "hand" };
    const hasCustomScale = Array.isArray(pose.scale) && pose.scale.some((v) => Math.abs((Number(v) || 1) - 1) > 1e-3);
    const isRootSpace = pose.space === "root";
    const existing = m.bones[bone].find((k) => Number(k.frame) === f);
    if (existing) {
      existing.pos = pose.pos.map((v) => roundTo(v, 3));
      existing.rot = pose.rot.map((v) => roundTo(v, 1));
      if (hasCustomScale) existing.scale = pose.scale.map((v) => roundTo(v, 2));
      if (isRootSpace) existing.space = "root";
    } else {
      const newKf = {
        frame: f,
        pos: pose.pos.map((v) => roundTo(v, 3)),
        rot: pose.rot.map((v) => roundTo(v, 1)),
        ease: "easeInOutCubic",
      };
      if (hasCustomScale) newKf.scale = pose.scale.map((v) => roundTo(v, 2));
      if (isRootSpace) newKf.space = "root";
      m.bones[bone].push(newKf);
      m.bones[bone].sort((a, b) => Number(a.frame) - Number(b.frame));
    }
    const idx = m.bones[bone].findIndex((k) => Number(k.frame) === f);
    sel = { track: "bones", id: bone, bone, index: Math.max(0, idx), frame: f };
  } else if (trackKey === "sounds") {
    if (!Array.isArray(m.sounds)) m.sounds = [];
    const item = {
      id: makeUniqueEventId("se", m.sounds),
      frame: f,
      sound: "minecraft:entity.player.attack.sweep",
      pitch: 1.0,
      volume: 0.9,
    };
    m.sounds.push(item);
    m.sounds.sort((a, b) => Number(a.frame) - Number(b.frame));
    const idx = m.sounds.indexOf(item);
    sel = { track: "sounds", id: item.id, index: idx, frame: f };
  } else if (trackKey === "trails") {
    if (!Array.isArray(m.trails)) m.trails = [];
    const sf = f;
    const ef = clamp(f + 10, sf, total);
    const item = {
      id: makeUniqueEventId("trail", m.trails),
      startFrame: sf,
      endFrame: ef,
      width: 0.45,
      color: "#38BDF8",
      glow: "#E0F7FF",
      pixelDensity: 10,
      anchor: "weapon",
      arcDeg: 140,
      style: "crescent",
      radiusScale: 1.0,
      rollDeg: 0,
    };
    m.trails.push(item);
    sel = { track: "trails", id: item.id, index: m.trails.length - 1, startFrame: sf, endFrame: ef };
  } else if (trackKey === "particles") {
    if (!Array.isArray(m.particles)) m.particles = [];
    const sf = f;
    const ef = clamp(f + 14, sf, total);
    const item = {
      id: makeUniqueEventId("pt", m.particles),
      startFrame: sf,
      endFrame: ef,
      kind: "pixel_spark",
      anchor: "weapon",
      offset: [0, 0, 0],
      count: 16,
      speed: 2.2,
      size: 0.14,
      color: "#38BDF8",
      gravity: 0.4,
    };
    m.particles.push(item);
    sel = { track: "particles", id: item.id, index: m.particles.length - 1, startFrame: sf, endFrame: ef };
  } else if (trackKey === "hitboxes") {
    if (!Array.isArray(m.hitboxes)) m.hitboxes = [];
    const sf = f;
    const ef = clamp(f + 6, sf, total);
    const item = {
      id: makeUniqueEventId("hb", m.hitboxes),
      startFrame: sf,
      endFrame: ef,
      shape: "box",
      offset: [0, 1.1, 2.0],
      size: [1.6, 1.5, 2.2],
      hitstopFrames: 3,
    };
    m.hitboxes.push(item);
    sel = { track: "hitboxes", id: item.id, index: m.hitboxes.length - 1, startFrame: sf, endFrame: ef };
  } else if (trackKey === "camera") {
    if (!Array.isArray(m.camera)) m.camera = [];
    const sf = f;
    const ef = clamp(f + 12, sf, total);
    const item = {
      id: makeUniqueEventId("cam", m.camera),
      startFrame: sf,
      endFrame: ef,
      offset: [0, 0, -0.35],
      yawDelta: 0,
      pitchDelta: 0,
      rollDelta: 0,
      fovDelta: -4,
      shake: 0.15,
      ease: "easeInOutCubic",
    };
    m.camera.push(item);
    sel = { track: "camera", id: item.id, index: m.camera.length - 1, startFrame: sf, endFrame: ef };
  } else if (trackKey === "cutin") {
    if (!Array.isArray(m.cutin)) m.cutin = [];
    const sf = f;
    const ef = clamp(f + 24, sf, total);
    const item = {
      id: makeUniqueEventId("cutin", m.cutin),
      startFrame: sf,
      endFrame: ef,
      title: m.name || "SKILL",
      subtitle: String(m.job || "FUGU").toUpperCase(),
      barRatio: 0.14,
      accentColor: "#FFB830",
      timeScale: 0.45,
      cameraMode: "hero_closeup",
    };
    m.cutin.push(item);
    sel = { track: "cutin", id: item.id, index: m.cutin.length - 1, startFrame: sf, endFrame: ef };
  }

  if (sel) {
    sidePanel.switchTab("inspector");
    selectEvent(sel, false);
    setStatus(`${trackKey} に ${sel.id} を追加しました (${f}F)`, "ok");
  }
  return sel;
}

const viewer = new CombatViewer3D(
  $("viewportCanvas"),
  {
    overlay: $("cutinOverlay"),
    barTop: $("cutinBarTop"),
    barBottom: $("cutinBarBottom"),
    accent: $("cutinAccent"),
    title: $("cutinTitle"),
    subtitle: $("cutinSubtitle"),
  },
  {
    frameText: $("hudFrameText"),
    cameraMode: $("hudCameraMode"),
    timeScale: $("hudTimeScale"),
    hitstop: $("hudHitstop"),
  },
  (preset) => syncPresetButtons(preset),
  (boneName) => {
    sidePanel.switchTab("inspector");
    selectBone(boneName);
    setStatus(`ボーン選択: ${boneName}`, "ok");
  }
);
window.__studioViewer = viewer;

const timeline = new CombatTimelineUI(
  {
    trackHeaders: $("trackHeaders"),
    frameRuler: $("frameRuler"),
    rulerTicks: $("rulerTicks"),
    abBracket: $("abBracket"),
    abRangeText: $("abRangeText"),
    trackLanes: $("trackLanes"),
    playhead: $("playhead"),
  },
  {
    onScrubFrame: (f) => {
      pausePlayback();
      setFrame(f);
    },
    onSelectEvent: (sel) => {
      selectEvent(sel, true);
    },
    onSelectBone: (boneName) => {
      sidePanel.switchTab("inspector");
      selectBone(boneName);
    },
    onAddEvent: (trackKey, opts) => {
      pausePlayback();
      addEvent(trackKey, opts);
    },
    onBeforeMutate: (coalesceKey) => {
      pushHistorySnapshot(coalesceKey);
    },
    onTimelineMutated: (sel, opts = {}) => {
      if (sel) state.selected = sel;
      if (!opts.live) {
        timeline.renderLanes();
      }
      sidePanel.setContext(state.motion, state.currentFrame, state.selected);
      renderCurrentFrame();
    },
    onVisibilityChange: () => {
      renderCurrentFrame();
    },
  }
);

const sidePanel = new SidePanelController(
  {
    tabInspectorBtn: $("tabInspectorBtn"),
    tabFeedbackBtn: $("tabFeedbackBtn"),
    tabInspector: $("tabInspector"),
    tabFeedback: $("tabFeedback"),
    inspectorEmpty: $("inspectorEmpty"),
    inspectorContent: $("inspectorContent"),
    feedbackTargetBadge: $("feedbackTargetBadge"),
    feedbackNoteInput: $("feedbackNoteInput"),
    btnAddFeedback: $("btnAddFeedback"),
    feedbackList: $("feedbackList"),
    feedbackPreview: $("feedbackPreview"),
    btnCopyFeedback: $("btnCopyFeedback"),
    feedbackCountBadge: $("feedbackCountBadge"),
  },
  {
    onStatus: (msg, kind) => setStatus(msg, kind),
    onBeforeMutate: (coalesceKey) => pushHistorySnapshot(coalesceKey),
    onSelectEvent: (sel) => selectEvent(sel, false),
    onSelectBone: (boneName, targetFrame) => selectBone(boneName, targetFrame),
    onMotionEdited: (opts = {}) => {
      if (opts.rebuildClipMeta) syncMotionMetaUI();
      if (opts.rebuildTimeline) {
        state.currentFrame = clamp(state.currentFrame, 0, state.motion.totalFrames);
        state.frameFloat = state.currentFrame;
        state.loopB = clamp(state.loopB, 0, state.motion.totalFrames);
        timeline.setMotion(state.motion);
        timeline.setAbLoop(state.loopA, state.loopB, state.loopEnabled);
      } else {
        timeline.renderLanes();
      }
      renderCurrentFrame();
    },
    onJumpFrame: (f) => {
      pausePlayback();
      setFrame(f);
    },
  }
);

function syncPresetButtons(activePreset) {
  for (const btn of document.querySelectorAll("#cameraPresets .preset-btn")) {
    const isAct = btn.dataset.preset === activePreset;
    btn.classList.toggle("active", isAct);
    btn.setAttribute("aria-pressed", String(isAct));
  }
}

function renderCurrentFrame() {
  if (!state.motion) return;
  const vis = timeline.getTrackVisibility();
  viewer.renderFrame(state.motion, state.currentFrame, vis);
  timeline.setPlayhead(state.currentFrame);
  const fps = Number(state.motion.fps) || 60;
  const sec = (state.currentFrame / fps).toFixed(2);
  $("transportFrameInfo").textContent = `${state.currentFrame}F / ${state.motion.totalFrames}F (${sec}s)`;
  sidePanel.updateFrame(state.currentFrame);
}

function setFrame(frame) {
  if (!state.motion) return;
  const f = clamp(Math.round(frame), 0, state.motion.totalFrames);
  state.currentFrame = f;
  state.frameFloat = f;
  renderCurrentFrame();
}

function pausePlayback() {
  state.playing = false;
  $("btnPlayPause").textContent = "▶ 再生";
  $("btnPlayPause").setAttribute("aria-pressed", "false");
}

function togglePlayback() {
  if (!state.motion) return;
  state.playing = !state.playing;
  $("btnPlayPause").textContent = state.playing ? "⏸ 一時停止" : "▶ 再生";
  $("btnPlayPause").setAttribute("aria-pressed", String(state.playing));
  if (state.playing) {
    if (state.loopEnabled) {
      const lo = Math.min(state.loopA, state.loopB);
      const hi = Math.max(state.loopA, state.loopB);
      if (state.currentFrame < lo || state.currentFrame > hi) {
        state.currentFrame = lo;
        state.frameFloat = lo;
      }
    }
    state.lastRafTs = performance.now();
  }
}

function tick(ts) {
  if (state.playing && state.motion) {
    const dtMs = Math.min(80, Math.max(0, ts - state.lastRafTs));
    state.lastRafTs = ts;
    const fps = Number(state.motion.fps) || 60;

    const vis = timeline.getTrackVisibility();
    let timeScale = 1.0;
    if (vis.cutin) {
      const activeCutins = getActiveSpans(state.motion.cutin, state.currentFrame);
      if (activeCutins.length > 0 && Number(activeCutins[0].timeScale) > 0) {
        timeScale = Number(activeCutins[0].timeScale);
      }
    }

    state.frameFloat += (dtMs / 1000) * fps * state.speed * timeScale;
    const total = Math.max(1, state.motion.totalFrames);
    if (state.loopEnabled) {
      const lo = Math.min(state.loopA, state.loopB);
      const hi = Math.max(state.loopA, state.loopB);
      if (state.frameFloat > hi || state.frameFloat < lo) {
        state.frameFloat = lo;
      }
    } else if (state.frameFloat > total) {
      state.frameFloat = 0;
    }
    const nextInt = Math.round(state.frameFloat);
    if (nextInt !== state.currentFrame) {
      state.currentFrame = clamp(nextInt, 0, total);
      renderCurrentFrame();
    }
  }
  requestAnimationFrame(tick);
}

function getFilteredClips(jobFilter = state.jobFilter) {
  if (!jobFilter || jobFilter === "all") return state.clips;
  return state.clips.filter((c) => c.job === jobFilter);
}

function populateClipSelect(jobFilter = state.jobFilter) {
  const filterEl = $("jobFilterSelect");
  const allOpt = filterEl?.querySelector('option[value="all"]');
  if (allOpt) {
    allOpt.textContent = `全職 (${state.clips.length})`;
  }
  const filtered = getFilteredClips(jobFilter);
  const sel = $("clipSelect");
  sel.innerHTML = "";
  for (const c of filtered) {
    const opt = document.createElement("option");
    opt.value = c.id;
    opt.textContent = `${c.id} — ${c.name}`;
    sel.appendChild(opt);
  }
  return filtered;
}

async function loadClip(id) {
  pausePlayback();
  setStatus(`読込中: ${id}...`);
  const res = await fetch(`/api/motions/${encodeURIComponent(id)}`);
  if (!res.ok) {
    setStatus(`読込失敗 (${res.status})`, "err");
    return;
  }
  const motion = await res.json();
  state.motion = motion;
  state.selected = null;
  state.currentFrame = 0;
  state.frameFloat = 0;
  state.loopA = 0;
  state.loopB = motion.totalFrames;
  state.undoStack = [];
  state.redoStack = [];
  state.revision = 0;
  state.savedRevision = 0;
  state.lastSnapshotKey = null;
  setDirty(false);
  updateHistoryButtons();

  const sel = $("clipSelect");
  if (!Array.from(sel.options).some((opt) => opt.value === motion.id)) {
    state.jobFilter = "all";
    if ($("jobFilterSelect")) $("jobFilterSelect").value = "all";
    populateClipSelect("all");
  }
  sel.value = motion.id;
  $("weaponBadge").textContent = motion.weapon || "DIAMOND_SWORD";
  viewer.setSelectedBone(null);
  timeline.setMotion(motion);
  timeline.setSelected(null);
  timeline.setAbLoop(state.loopA, state.loopB, state.loopEnabled);
  sidePanel.setContext(motion, 0, null);
  renderCurrentFrame();
  setStatus(`読込完了: ${motion.id}`, "ok");
}

async function init() {
  const res = await fetch("/api/motions");
  state.clips = await res.json();
  populateClipSelect(state.jobFilter);

  const params = new URLSearchParams(window.location.search);
  const initialId = params.get("clip") || state.clips[0]?.id;
  if (initialId) {
    await loadClip(initialId);
  }
}

// Bind Header & Viewport Controls
$("jobFilterSelect").addEventListener("change", async (e) => {
  state.jobFilter = e.target.value || "all";
  const filtered = populateClipSelect(state.jobFilter);
  if (filtered.length > 0) {
    await loadClip(filtered[0].id);
  }
});

$("clipSelect").addEventListener("change", (e) => loadClip(e.target.value));

$("skinUpload").addEventListener("change", (e) => {
  const file = e.target.files?.[0];
  if (!file) return;
  const url = URL.createObjectURL(file);
  const img = new Image();
  img.onload = () => {
    viewer.setSkinFromImage(img);
    URL.revokeObjectURL(url);
    renderCurrentFrame();
    setStatus(`スキン適用: ${file.name}`, "ok");
  };
  img.onerror = () => {
    URL.revokeObjectURL(url);
    setStatus("スキンPNGの読込に失敗しました", "err");
  };
  img.src = url;
});

function setArmorVisible(visible) {
  const next = viewer.setArmorVisible(Boolean(visible));
  const btn = $("toggleArmor");
  if (btn) {
    btn.textContent = next ? "Armor: ON" : "Armor: OFF";
    btn.classList.toggle("active", next);
    btn.setAttribute("aria-pressed", String(next));
  }
  renderCurrentFrame();
  return next;
}

if ($("toggleArmor")) {
  $("toggleArmor").addEventListener("click", () => {
    setArmorVisible(!viewer.armorVisible);
  });
}

$("toggleOnion").addEventListener("click", (e) => {
  viewer.showOnion = !viewer.showOnion;
  e.currentTarget.classList.toggle("active", viewer.showOnion);
  e.currentTarget.setAttribute("aria-pressed", String(viewer.showOnion));
  renderCurrentFrame();
});

$("toggleHitbox").addEventListener("click", (e) => {
  viewer.showHitbox = !viewer.showHitbox;
  e.currentTarget.classList.toggle("active", viewer.showHitbox);
  e.currentTarget.setAttribute("aria-pressed", String(viewer.showHitbox));
  renderCurrentFrame();
});

$("toggleCameraFx").addEventListener("click", (e) => {
  viewer.applyCameraFx = !viewer.applyCameraFx;
  e.currentTarget.classList.toggle("active", viewer.applyCameraFx);
  e.currentTarget.setAttribute("aria-pressed", String(viewer.applyCameraFx));
  renderCurrentFrame();
});

$("btnUndo").addEventListener("click", () => undo());
$("btnRedo").addEventListener("click", () => redo());
$("btnReloadClip").addEventListener("click", () => {
  if (state.motion) loadClip(state.motion.id);
});

$("btnSaveJson").addEventListener("click", async () => {
  if (!state.motion) return;
  const res = await fetch(`/api/motions/${encodeURIComponent(state.motion.id)}`, {
    method: "PUT",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(state.motion),
  });
  if (res.ok) {
    state.savedRevision = state.revision;
    state.lastSnapshotKey = null;
    setDirty(false);
    setStatus(`JSON保存完了: ${state.motion.id}.json`, "ok");
  } else {
    setStatus("JSON保存に失敗しました", "err");
  }
});

$("btnSyncMc").addEventListener("click", async () => {
  if (!state.motion) return;
  const saveRes = await fetch(
    `/api/motions/${encodeURIComponent(state.motion.id)}?syncClient=1&syncBundled=1`,
    {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(state.motion),
    }
  );
  const syncRes = await fetch("/api/sync-all?syncBundled=1", { method: "POST" });
  if (saveRes.ok && syncRes.ok) {
    const data = await syncRes.json();
    state.savedRevision = state.revision;
    state.lastSnapshotKey = null;
    setDirty(false);
    setStatus(`ゲーム＋リソース同期 (${data.syncedCount}/${data.bundledCount || 0}件)`, "ok");
  } else {
    setStatus("ゲーム反映に失敗しました", "err");
  }
});

// Camera Preset Buttons
for (const btn of document.querySelectorAll("#cameraPresets .preset-btn")) {
  btn.addEventListener("click", () => {
    const preset = btn.dataset.preset;
    viewer.applyPreset(preset);
    syncPresetButtons(preset);
    renderCurrentFrame();
  });
}

// Transport Controls
$("btnPlayPause").addEventListener("click", togglePlayback);
$("btnPrevFrame").addEventListener("click", () => {
  pausePlayback();
  setFrame(state.currentFrame - 1);
});
$("btnNextFrame").addEventListener("click", () => {
  pausePlayback();
  setFrame(state.currentFrame + 1);
});

for (const btn of document.querySelectorAll(".speed-btn")) {
  btn.addEventListener("click", () => {
    state.speed = Number(btn.dataset.speed) || 1;
    for (const b of document.querySelectorAll(".speed-btn")) {
      const act = b === btn;
      b.classList.toggle("active", act);
      b.setAttribute("aria-pressed", String(act));
    }
  });
}

$("btnSetA").addEventListener("click", () => {
  state.loopA = state.currentFrame;
  timeline.setAbLoop(state.loopA, state.loopB, state.loopEnabled);
});

$("btnSetB").addEventListener("click", () => {
  state.loopB = state.currentFrame;
  timeline.setAbLoop(state.loopA, state.loopB, state.loopEnabled);
});

$("btnToggleAbLoop").addEventListener("click", (e) => {
  state.loopEnabled = !state.loopEnabled;
  e.currentTarget.textContent = state.loopEnabled ? "A-Bループ ON" : "A-Bループ OFF";
  e.currentTarget.classList.toggle("active", state.loopEnabled);
  e.currentTarget.setAttribute("aria-pressed", String(state.loopEnabled));
  timeline.setAbLoop(state.loopA, state.loopB, state.loopEnabled);
});

window.addEventListener("keydown", (e) => {
  const active = document.activeElement;
  const tag = (active?.tagName || "").toUpperCase();
  const isTextEntry = tag === "TEXTAREA" || (tag === "INPUT" && active?.type === "text");

  if ((e.ctrlKey || e.metaKey) && !isTextEntry) {
    const key = e.key.toLowerCase();
    if (key === "z" && !e.shiftKey) {
      e.preventDefault();
      undo();
      return;
    }
    if (key === "y" || (key === "z" && e.shiftKey)) {
      e.preventDefault();
      redo();
      return;
    }
  }

  if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT") return;
  if (e.code === "Space") {
    e.preventDefault();
    togglePlayback();
  } else if (e.code === "ArrowLeft") {
    e.preventDefault();
    pausePlayback();
    setFrame(state.currentFrame - 1);
  } else if (e.code === "ArrowRight") {
    e.preventDefault();
    pausePlayback();
    setFrame(state.currentFrame + 1);
  }
});

const ro = new ResizeObserver(() => {
  viewer.resize();
  renderCurrentFrame();
});
ro.observe($("viewportWrap"));

window.__COMBAT_STUDIO__ = {
  getState: () => ({
    motionId: state.motion?.id || null,
    jobFilter: state.jobFilter,
    currentFrame: state.currentFrame,
    playing: state.playing,
    speed: state.speed,
    loopA: state.loopA,
    loopB: state.loopB,
    loopEnabled: state.loopEnabled,
    preset: viewer.preset,
    armorVisible: viewer.armorVisible,
    showOnion: viewer.showOnion,
    showHitbox: viewer.showHitbox,
    applyCameraFx: viewer.applyCameraFx,
    visibility: timeline.getTrackVisibility(),
    selected: state.selected,
    dirty: state.dirty,
    revision: state.revision,
    savedRevision: state.savedRevision,
    canUndo: state.undoStack.length > 0,
    canRedo: state.redoStack.length > 0,
    bonesExpanded: timeline.bonesExpanded,
  }),
  setFrame,
  loadClip,
  undo,
  redo,
  canUndo: () => state.undoStack.length > 0,
  canRedo: () => state.redoStack.length > 0,
  getMotion: () => cloneData(state.motion),
  addEvent,
  toggleBoneRows: (force) => timeline.toggleBoneRows(force),
  selectBone,
  setArmorVisible,
  getV4Stats: () => viewer.getV4Stats(),
  getV2RigStats: () => viewer.getV2RigStats(),
  setCameraView: (pos, target) => {
    const ok = viewer.setCameraView(pos, target);
    if (ok) {
      syncPresetButtons("free");
      renderCurrentFrame();
    }
    return ok;
  },
};

init().catch((err) => {
  console.error(err);
  setStatus(`初期化エラー: ${err.message}`, "err");
});
requestAnimationFrame(tick);
