import { clamp, getActiveSpans } from "/motion-eval.js";
import { CombatViewer3D } from "/viewer3d.js";
import { CombatTimelineUI } from "/timeline.js";
import { SidePanelController } from "/feedback.js";

const $ = (id) => document.getElementById(id);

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
};

function setStatus(text, kind = "") {
  const el = $("statusMsg");
  el.textContent = text;
  el.className = `status-msg${kind ? ` ${kind}` : ""}`;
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
  (preset) => syncPresetButtons(preset)
);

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
      state.selected = sel;
      timeline.setSelected(sel);
      sidePanel.setContext(state.motion, state.currentFrame, sel);
      // Jump to event start/frame only if outside its span
      if (sel.track === "bones" || sel.track === "sounds") {
        setFrame(sel.frame);
      } else if (sel.startFrame !== undefined && (state.currentFrame < sel.startFrame || state.currentFrame > sel.endFrame)) {
        setFrame(sel.startFrame);
      }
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
    onMotionEdited: () => {
      timeline.renderLanes();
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
  const sel = $("clipSelect");
  if (!Array.from(sel.options).some((opt) => opt.value === motion.id)) {
    state.jobFilter = "all";
    if ($("jobFilterSelect")) $("jobFilterSelect").value = "all";
    populateClipSelect("all");
  }
  sel.value = motion.id;
  $("weaponBadge").textContent = motion.weapon || "DIAMOND_SWORD";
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

$("btnSaveJson").addEventListener("click", async () => {
  if (!state.motion) return;
  const res = await fetch(`/api/motions/${encodeURIComponent(state.motion.id)}`, {
    method: "PUT",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(state.motion),
  });
  if (res.ok) setStatus(`JSON保存完了: ${state.motion.id}.json`, "ok");
  else setStatus("JSON保存に失敗しました", "err");
});

$("btnSyncMc").addEventListener("click", async () => {
  if (!state.motion) return;
  const saveRes = await fetch(`/api/motions/${encodeURIComponent(state.motion.id)}?syncClient=1`, {
    method: "PUT",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(state.motion),
  });
  const syncRes = await fetch("/api/sync-all", { method: "POST" });
  if (saveRes.ok && syncRes.ok) {
    const data = await syncRes.json();
    setStatus(`ゲームへ即反映 (${data.syncedCount}件)`, "ok");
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
  const tag = (document.activeElement?.tagName || "").toUpperCase();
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
    showOnion: viewer.showOnion,
    showHitbox: viewer.showHitbox,
    applyCameraFx: viewer.applyCameraFx,
    visibility: timeline.getTrackVisibility(),
    selected: state.selected,
  }),
  setFrame,
  loadClip,
};

init().catch((err) => {
  console.error(err);
  setStatus(`初期化エラー: ${err.message}`, "err");
});
requestAnimationFrame(tick);
