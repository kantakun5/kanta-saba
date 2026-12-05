let THREE = null;
let OrbitControls = null;

const $ = (selector) => document.querySelector(selector);
const $$ = (selector) => [...document.querySelectorAll(selector)];
const INTRO_KEY = "fugu-progress-intro-v1";
const DATA_URL = "./data.json";
const REDUCED = window.matchMedia("(prefers-reduced-motion: reduce)");
const NARROW = window.matchMedia("(max-width: 700px)");

const STATUS = {
  closed: { label: "完了", shape: "●", color: "#ffe9b0", order: 0 },
  verified: { label: "実装済み", shape: "◆", color: "#62d9ff", order: 1 },
  visual: { label: "確認待ち", shape: "▲", color: "#ff7ad9", order: 2 },
  prod: { label: "公開待ち", shape: "⬡", color: "#ff9a3c", order: 3 },
  planned: { label: "これから", shape: "○", color: "#a78bfa", order: 4 },
  review: { label: "レビュー完了", shape: "◈", color: "#c7d2fe", order: 5 },
  inProgress: { label: "実装中", shape: "◐", color: "#f0a93c", order: 6 },
  unknown: { label: "未分類", shape: "·", color: "#8f98c0", order: 7 },
  scenario: { label: "検証", shape: "◇", color: "#6fffb0", order: 8 },
};

const STATUS_2D = {
  closed: { fill: "#ffe9b0", stroke: "#b58b2a" },
  verified: { fill: "#62d9ff", stroke: "#0b6f8f" },
  visual: { fill: "#ff7ad9", stroke: "#a31976" },
  prod: { fill: "#ff9a3c", stroke: "#a34a00" },
  planned: { fill: "#c4b5fd", stroke: "#6d4bd0" },
  review: { fill: "#c7d2fe", stroke: "#6b7fa8" },
  inProgress: { fill: "#f0a93c", stroke: "#a36a00" },
  unknown: { fill: "#d7dbe8", stroke: "#6b7280" },
  scenario: { fill: "#6fffb0", stroke: "#0f6b3e" },
};

let introToken = 0;

const state = {
  data: null,
  view: "map",
  selected: null,
  status: new Set(),
  region: new Set(),
  query: "",
  timeFrom: 0,
  timeTo: 100,
  timeStart: 0,
  timeEnd: 1,
  roadmapMonth: null,
  roadmapLayout: null,
  roadmap: null,
  scene: null,
  batchById: new Map(),
  moduleById: new Map(),
  scenarioById: new Map(),
  introPlaying: false,
};

boot().catch(showFatal);

async function boot() {
  const response = await fetch(`${DATA_URL}?v=${Date.now()}`, { cache: "no-store" });
  if (!response.ok) throw new Error(`data.json: ${response.status}`);
  const data = await response.json();
  state.data = data;
  state.timeStart = Date.parse(`${data.timeline.min}T00:00:00Z`);
  state.timeEnd = Date.parse(`${data.timeline.max}T00:00:00Z`);
  state.batchById = new Map(data.batches.map((b) => [b.id, b]));
  state.moduleById = new Map(data.modules.map((m) => [m.id, m]));
  state.scenarioById = new Map(data.scenarios.map((s) => [s.id, s]));

  document.body.classList.toggle("is-local", data.mode === "local");
  setupL0(data);
  setupFilters(data);
  setupLegend(data);
  setupEvents();
  setupHelp();
  setupTimeline();
  renderList();
  renderTests();
  applyUrlState();
  await loadScene(data);
  if (state.selected) state.scene?.setSelected(state.selected);
  if (shouldPlayIntro(data)) playIntro();
}

async function loadScene(data) {
  try {
    THREE = await import("three");
    ({ OrbitControls } = await import("./vendor/OrbitControls.js"));
    state.scene = createScene(data);
  } catch (error) {
    showFallback(data, error);
    state.scene = null;
  }
}

function setupL0(data) {
  const s = data.summary;
  $("#closedValue").textContent = String(s.closed);
  $("#totalValue").textContent = String(s.batches);
  $("#remainingValue").textContent = String(s.actionable);
  $("#foundationValue").textContent = s.foundation.label;
  $("#foundationSub").textContent =
    s.foundation.done >= s.foundation.total
      ? "完了"
      : `${s.foundation.done} / ${s.foundation.total}`;
  $("#dataStamp").textContent = `資料 ${formatDate(data.timeline.max)}`;
  $("#modeLabel").textContent = data.mode === "local" ? "ローカル版（共有しない）" : "公開版";
  $("#gateLabel").textContent = `B-092 ${data.gate.statusLabel}`;

  const chips = $("#remainingChips");
  const breakdown = [
    ["visual", "確認待ち"],
    ["verified", "実装済み"],
    ["prod", "公開待ち"],
    ["planned", "これから"],
    ["inProgress", "実装中"],
  ];
  for (const [key, label] of breakdown) {
    const count = s.remaining[key] || 0;
    if (!count) continue;
    const meta = STATUS[key] || STATUS.unknown;
    const chip = el("span", "l0-chip");
    const shape = el("span", "shape", meta.shape);
    shape.style.color = meta.color;
    chip.append(shape, document.createTextNode(`${label} ${count}`));
    chips.append(chip);
  }
  if (!chips.children.length) chips.textContent = "残りなし";
  if (s.review) {
    chips.parentElement.append(el("p", "l0-note", `別枠: レビュー完了 ${s.review}`));
  }

  const stats = $("#nowStats");
  stats.append(
    stat("アップデート", `${s.closed} / ${s.batches}`),
    stat("これから", String(s.actionable)),
    stat("検証", `${s.tests.currentPass} / ${s.tests.scenarios} PASS`),
    stat("実行", String(s.tests.runs)),
  );
}

function stat(label, value) {
  const wrap = el("div");
  wrap.append(el("dt", null, label), el("dd", null, value));
  return wrap;
}

function setupFilters(data) {
  const statusCounts = new Map();
  const regionCounts = new Map();
  for (const batch of data.batches) {
    statusCounts.set(batch.status, (statusCounts.get(batch.status) || 0) + 1);
    regionCounts.set(batch.region, (regionCounts.get(batch.region) || 0) + 1);
  }

  const statusWrap = $("#statusFilters");
  for (const key of Object.keys(STATUS)) {
    if (key === "scenario") continue;
    const count = statusCounts.get(key) || 0;
    if (!count) continue;
    const meta = STATUS[key];
    const button = el("button", "filter-chip");
    button.type = "button";
    button.dataset.status = key;
    const shape = el("span", "shape", meta.shape);
    shape.style.color = meta.color;
    const label = el("span", null, meta.label);
    const num = el("span", "count", String(count));
    button.append(shape, label, num);
    button.addEventListener("click", () => {
      toggleSet(state.status, key);
      button.classList.toggle("is-on", state.status.has(key));
      applyFilters();
    });
    statusWrap.append(button);
  }

  const regionWrap = $("#regionFilters");
  for (const region of data.regions) {
    const count = regionCounts.get(region.id) || 0;
    if (!count) continue;
    const button = el("button", "filter-chip region-chip");
    button.type = "button";
    button.dataset.region = region.id;
    button.style.setProperty("--chip-color", region.color);
    const dot = el("span", "dot");
    const label = el("span", null, region.name);
    const num = el("span", "count", String(count));
    button.append(dot, label, num);
    button.addEventListener("click", () => {
      toggleSet(state.region, region.id);
      button.classList.toggle("is-on", state.region.has(region.id));
      applyFilters();
    });
    regionWrap.append(button);
  }

  $("#resetFilters").addEventListener("click", () => {
    state.status.clear();
    state.region.clear();
    state.query = "";
    state.timeFrom = 0;
    state.timeTo = 100;
    state.roadmapMonth = null;
    $("#searchInput").value = "";
    $("#timeFrom").value = "0";
    $("#timeTo").value = "100";
    $$(".filter-chip.is-on").forEach((el) => el.classList.remove("is-on"));
    applyFilters();
  });

  $("#searchInput").addEventListener("input", (event) => {
    state.query = event.target.value.trim().toLowerCase();
    applyFilters();
  });

  $$(".view-tabs button").forEach((button) => {
    button.addEventListener("click", () => setView(button.dataset.view));
  });

  $("#diveBtn").addEventListener("click", () => {
    setView("map");
    $("#explorer").scrollIntoView({ behavior: REDUCED.matches ? "auto" : "smooth", block: "start" });
  });
  $("#listBtn").addEventListener("click", () => {
    setView("list");
    $("#explorer").scrollIntoView({ behavior: REDUCED.matches ? "auto" : "smooth", block: "start" });
  });
}

function setupLegend(data) {
  const legend = $("#stageLegend");
  const statusCounts = new Map();
  for (const batch of data.batches) {
    statusCounts.set(batch.status, (statusCounts.get(batch.status) || 0) + 1);
  }
  for (const key of ["closed", "verified", "visual", "prod", "planned"]) {
    const meta = STATUS[key];
    const chip = el("span", "legend-chip");
    const shape = el("span", "shape", meta.shape);
    shape.style.color = meta.color;
    chip.append(shape, document.createTextNode(`${meta.label} ${statusCounts.get(key) || 0}`));
    legend.append(chip);
  }
  const pass = el("span", "legend-chip");
  const passShape = el("span", "shape", "◇");
  passShape.style.color = "#6fffb0";
  pass.append(passShape, document.createTextNode("検証"));
  legend.append(pass);
}

function setupEvents() {
  $("#zoomIn").addEventListener("click", () => state.scene?.zoomBy(0.8));
  $("#zoomOut").addEventListener("click", () => state.scene?.zoomBy(1.25));
  $("#resetCamera").addEventListener("click", () => state.scene?.resetCamera());
  $("#helpBtn").addEventListener("click", openHelp);
  $("#skipIntro").addEventListener("click", skipIntro);

  $("#timelineReset").addEventListener("click", () => {
    state.timeFrom = 0;
    state.timeTo = 100;
    $("#timeFrom").value = "0";
    $("#timeTo").value = "100";
    applyFilters();
  });
  $("#timeFrom").addEventListener("input", (event) => {
    state.timeFrom = Number(event.target.value);
    if (state.timeFrom > state.timeTo) {
      state.timeTo = state.timeFrom;
      $("#timeTo").value = String(state.timeTo);
    }
    applyFilters();
  });
  $("#timeTo").addEventListener("input", (event) => {
    state.timeTo = Number(event.target.value);
    if (state.timeTo < state.timeFrom) {
      state.timeFrom = state.timeTo;
      $("#timeFrom").value = String(state.timeFrom);
    }
    applyFilters();
  });

  document.addEventListener("keydown", (event) => {
    const tag = event.target?.tagName;
    const typing = tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT";
    if (event.key === "Escape") {
      const dialog = $("#helpDialog");
      if (dialog?.open) {
        dialog.close();
        return;
      }
      if (state.introPlaying) {
        skipIntro();
        return;
      }
      if (state.selected) {
        clearSelection();
        return;
      }
      state.scene?.resetCamera();
      return;
    }
    if (typing) return;
    if (event.key === "?") {
      event.preventDefault();
      openHelp();
    } else if (event.key === "/") {
      event.preventDefault();
      $("#searchInput").focus();
    } else if (event.key.toLowerCase() === "r") {
      state.scene?.resetCamera();
    } else if (event.key.toLowerCase() === "l") {
      setView("list");
    } else if (event.key === "ArrowRight" || event.key === "ArrowLeft") {
      if (state.view !== "map") return;
      event.preventDefault();
      cycleSelection(event.key === "ArrowRight" ? 1 : -1);
    }
  });
}

function setupHelp() {
  const dialog = $("#helpDialog");
  const close = () => dialog.close();
  $("#closeHelp").addEventListener("click", close);
  $("#closeHelpBottom").addEventListener("click", close);
  $("#replayIntro").addEventListener("click", () => {
    close();
    localStorage.removeItem(INTRO_KEY);
    playIntro();
  });
}

function setupTimeline() {
  $("#timeFrom").value = "0";
  $("#timeTo").value = "100";
  NARROW.addEventListener?.("change", () => {
    if (state.view === "time") renderTime();
  });
}

function setupDetailEmpty() {
  // The L0 setup already fills the stats; this is kept as a hook for future copy.
}

function setView(view, { updateUrl: syncUrl = true } = {}) {
  if (!["map", "list", "tests", "time"].includes(view)) return;
  state.view = view;
  $$(".view-tabs button").forEach((button) => {
    const on = button.dataset.view === view;
    button.classList.toggle("is-on", on);
    button.setAttribute("aria-selected", on ? "true" : "false");
  });
  $("#stageLayout").hidden = view !== "map";
  $("#timeline").hidden = view !== "map";
  $("#listView").hidden = view !== "list";
  $("#testsView").hidden = view !== "tests";
  $("#timeView").hidden = view !== "time";
  if (view === "list") renderList();
  if (view === "tests") renderTests();
  if (view === "time") renderTime();
  if (view !== "time") state.roadmap = null;
  if (view === "map" && state.selected) {
    renderDetail(state.selected);
    state.scene?.setSelected(state.selected);
  }
  if (view === "map") state.scene?.resize();
  if (syncUrl) updateUrl();
}

function applyFilters({ syncUrl = true } = {}) {
  updateTimelineLabel();
  if (state.view === "list") renderList();
  if (state.view === "tests") renderTests();
  if (state.view === "time") renderTime();
  state.scene?.updateAlphas();
  state.scene?.updateLabels();
  if (syncUrl) updateUrl();
}

function updateTimelineLabel() {
  const label = $("#timelineLabel");
  if (state.timeFrom <= 0 && state.timeTo >= 100) label.textContent = "すべて";
  else label.textContent = `${formatDate(dateAt(state.timeFrom))} — ${formatDate(dateAt(state.timeTo))}`;
}

// ---------------------------------------------------------------------------
// filters
// ---------------------------------------------------------------------------

function matchesStar(star) {
  if (!star) return false;
  if (star.kind === "region") return true;
  if (star.kind === "pastPlan") return !hasActiveFilter() && !state.query;
  if (state.status.size) {
    if (star.kind === "scenario") {
      if (!scenarioBatches(star.ref).some((b) => state.status.has(b.status))) return false;
    } else if (star.kind === "gate") {
      if (!state.status.has("prod")) return false;
    } else if (star.kind === "now") {
      // always
    } else if (star.kind === "milestone") {
      if (!state.status.has("closed")) return false;
    } else if (!state.status.has(star.status)) return false;
  }
  if (state.region.size) {
    if (star.kind === "scenario") {
      if (!scenarioBatches(star.ref).some((b) => state.region.has(b.region))) return false;
    } else if (star.kind === "milestone") {
      if (!state.region.has("foundation") && !state.region.has("server")) return false;
    } else if (star.kind === "gate" || star.kind === "now") {
      // always
    } else if (!state.region.has(star.region)) return false;
  }
  if (state.query) {
    const hay = starHaystack(star);
    if (!hay.includes(state.query)) return false;
  }
  if (star.kind === "scenario") {
    if (!scenarioBatches(star.ref).some((b) => dateInRange(b.date))) return false;
  } else if (star.date && !dateInRange(star.date)) {
    return false;
  }
  return true;
}

function matchesBatch(batch) {
  if (state.status.size && !state.status.has(batch.status)) return false;
  if (state.region.size && !state.region.has(batch.region)) return false;
  if (state.query) {
    const hay = [
      batch.id,
      batch.title,
      batch.publicTitle,
      batch.statusLabel,
      batch.region,
      ...batch.modules,
      ...batch.scenarios,
    ]
      .join(" ")
      .toLowerCase();
    if (!hay.includes(state.query)) return false;
  }
  if (!dateInRange(batch.date)) return false;
  return true;
}

function matchesScenario(scenario) {
  if (state.status.size) {
    if (!scenarioBatches(scenario).some((b) => state.status.has(b.status))) return false;
  }
  if (state.region.size) {
    if (!scenarioBatches(scenario).some((b) => state.region.has(b.region))) return false;
  }
  if (state.query) {
    const hay = [scenario.id, ...scenario.batches].join(" ").toLowerCase();
    if (!hay.includes(state.query)) return false;
  }
  if (!scenarioBatches(scenario).some((b) => dateInRange(b.date))) return false;
  return true;
}

function scenarioBatches(scenario) {
  return (scenario?.batches || []).map((id) => state.batchById.get(id)).filter(Boolean);
}

function starHaystack(star) {
  if (star.kind === "batch") {
    const b = star.ref;
    return [b.id, b.title, b.publicTitle, b.statusLabel, b.region, ...b.modules, ...b.scenarios]
      .join(" ")
      .toLowerCase();
  }
  if (star.kind === "module") {
    const m = star.ref;
    return [m.id, m.label, m.regionName].join(" ").toLowerCase();
  }
  if (star.kind === "scenario") {
    return [star.ref.id, ...star.ref.batches].join(" ").toLowerCase();
  }
  if (star.kind === "milestone") {
    return [star.ref.id, star.ref.title, star.ref.detail].join(" ").toLowerCase();
  }
  if (star.kind === "gate") return "b-092 本番 公開 ゲート";
  if (star.kind === "now") return "いま 現在地";
  if (star.kind === "pastPlan") return String(star.label || "").toLowerCase();
  return String(star.label || "").toLowerCase();
}

function hasActiveFilter() {
  return Boolean(state.status.size || state.region.size || state.query || state.timeFrom > 0 || state.timeTo < 100);
}

function dateInRange(date) {
  if (!date) return true;
  const t = Date.parse(`${date}T00:00:00Z`);
  if (Number.isNaN(t)) return true;
  const span = Math.max(1, state.timeEnd - state.timeStart);
  const pct = ((t - state.timeStart) / span) * 100;
  return pct >= state.timeFrom - 0.01 && pct <= state.timeTo + 0.01;
}

function dateAt(pct) {
  const t = state.timeStart + (state.timeEnd - state.timeStart) * (pct / 100);
  return new Date(t).toISOString().slice(0, 10);
}

function toggleSet(set, value) {
  if (set.has(value)) set.delete(value);
  else set.add(value);
}

// ---------------------------------------------------------------------------
// list / tests / time
// ---------------------------------------------------------------------------

function renderList() {
  const root = $("#listView");
  clear(root);
  const batches = state.data.batches.filter(matchesBatch);
  if (!batches.length) {
    root.append(el("div", "empty-state", "条件に合う計画がありません。"));
    return;
  }
  const regionOrder = new Map(state.data.regions.map((r, index) => [r.id, index]));
  const groups = new Map();
  for (const batch of batches) {
    if (!groups.has(batch.region)) groups.set(batch.region, []);
    groups.get(batch.region).push(batch);
  }
  const regions = [...groups.keys()].sort((a, b) => (regionOrder.get(a) || 0) - (regionOrder.get(b) || 0));
  for (const regionId of regions) {
    const region = state.data.regions.find((r) => r.id === regionId);
    const items = groups.get(regionId).sort((a, b) => {
      const sa = STATUS[a.status]?.order ?? 99;
      const sb = STATUS[b.status]?.order ?? 99;
      if (sa !== sb) return sa - sb;
      return String(b.date || "").localeCompare(String(a.date || ""));
    });
    const section = el("section", "list-region");
    const heading = el("h3");
    const dot = el("span", "region-dot");
    dot.style.setProperty("--chip-color", region?.color || "#8f98c0");
    heading.append(dot, document.createTextNode(region?.name || regionId), el("span", "count", String(items.length)));
    section.append(heading);
    const list = el("div", "list-items");
    for (const batch of items) {
      const button = el("button", "list-item");
      button.type = "button";
      if (batch.status !== "closed") button.classList.add("is-open");
      const left = el("span");
      left.append(el("span", "list-title", batch.publicTitle || batch.title));
      const meta = el("span", "list-meta");
      meta.append(
        document.createTextNode(formatDate(batch.date)),
        document.createTextNode(batch.modules.slice(0, 2).map((id) => moduleLabel(id)).join(" / ") || "未分類"),
        document.createTextNode(`${batch.scenarios.length} 検証`),
      );
      left.append(meta);
      const status = el("span", "list-status", batch.statusLabel);
      button.append(left, status);
      button.addEventListener("click", () => {
        setView("map");
        selectById(batch.id, { focus: true, scroll: true });
      });
      list.append(button);
    }
    section.append(list);
    root.append(section);
  }
}

function renderTests() {
  const root = $("#testsView");
  clear(root);
  const scenarios = state.data.scenarios.filter(matchesScenario).sort((a, b) => b.runs - a.runs || a.id.localeCompare(b.id));
  if (!scenarios.length) {
    root.append(el("div", "empty-state", "条件に合う検証がありません。"));
    return;
  }
  const note = el("p", "kicker", "PASS / FAIL は実行履歴。FAIL も残しています。");
  root.append(note);
  const grid = el("div", "test-grid");
  for (const scenario of scenarios) {
    const card = el("article", "test-card");
    card.tabIndex = 0;
    card.setAttribute("role", "button");
    card.setAttribute("aria-label", `${scenario.id} の検証を見る`);
    const header = el("header");
    header.append(el("h3", null, scenario.id));
    const stateBadge = el(
      "span",
      `test-state ${scenario.lastPass === true ? "pass" : scenario.lastPass === false ? "fail" : "none"}`,
      scenario.lastPass === true ? "PASS" : scenario.lastPass === false ? "FAIL" : "未実行",
    );
    header.append(stateBadge);
    card.append(header);
    card.append(
      el("p", null, `${scenario.runs} 回 / PASS ${scenario.pass} / FAIL ${scenario.fail}`),
      el("p", null, `連続 ${scenario.currentStreak} / 最大 ${scenario.maxStreak}`),
    );
    const runs = state.data.runs.filter((run) => run.scenario === scenario.id).slice(-24);
    const bar = el("div", "test-bar");
    for (const run of runs) {
      const segment = el("span", run.pass ? "pass" : "fail");
      segment.title = `${formatDate(run.at?.slice(0, 10))} ${run.pass ? "PASS" : "FAIL"}`;
      bar.append(segment);
    }
    card.append(bar);
    card.append(el("p", null, scenario.batches.length ? `関連: ${scenario.batches.join(", ")}` : "関連する計画なし"));
    const activate = () => {
      setView("map");
      selectById(`scenario:${scenario.id}`, { focus: true, scroll: true });
    };
    card.addEventListener("click", activate);
    card.addEventListener("keydown", (event) => {
      if (event.key === "Enter" || event.key === " ") {
        event.preventDefault();
        activate();
      }
    });
    grid.append(card);
  }
  root.append(grid);
}

function renderTime() {
  if (!state.data) return;
  if (!state.roadmapLayout) state.roadmapLayout = buildRoadmapLayout(state.data);
  const forceMobile = new URLSearchParams(location.search).get("roadmapMobile") === "1";
  if (NARROW.matches || forceMobile) renderMobileRoadmap();
  else renderConnections();
}

function buildRoadmapLayout(data) {
  const centerX = 700;
  const centerY = 480;
  const regions = data.regions.map((region, index) => {
    const angle = -Math.PI / 2 + (index * Math.PI * 2) / data.regions.length;
    const radiusX = 430 + (hashFloat(region.id, 1) - 0.5) * 30;
    const radiusY = 300 + (hashFloat(region.id, 2) - 0.5) * 20;
    return {
      ...region,
      cx: centerX + Math.cos(angle) * radiusX,
      cy: centerY + Math.sin(angle) * radiusY,
    };
  });

  const modules = data.modules.map((module) => {
    const region = regions.find((item) => item.id === module.region);
    const siblings = data.modules.filter((item) => item.region === module.region);
    const index = siblings.findIndex((item) => item.id === module.id);
    const count = Math.max(1, siblings.length);
    const angle = -Math.PI / 2 + (index * Math.PI * 2) / count + (hashFloat(region.id, 8) - 0.5) * 0.15;
    const radius = 68 + (hashFloat(module.id, 9) - 0.5) * 14;
    return {
      ...module,
      x: region.cx + Math.cos(angle) * radius,
      y: region.cy + Math.sin(angle) * radius,
    };
  });
  const moduleById = new Map(modules.map((module) => [module.id, module]));

  const batches = data.batches.map((batch) => {
    const module = moduleById.get(batch.modules[0]);
    const region = regions.find((item) => item.id === batch.region);
    let x;
    let y;
    if (module) {
      const siblings = data.batches
        .filter((item) => item.modules[0] === module.id)
        .sort((a, b) => String(a.date || "").localeCompare(String(b.date || "")));
      const index = siblings.findIndex((item) => item.id === batch.id);
      const angle = index * 2.399963 + hashFloat(batch.id, 5) * 0.7;
      const radius = 15 + 7.5 * Math.sqrt(index + 1);
      x = module.x + Math.cos(angle) * radius;
      y = module.y + Math.sin(angle) * radius;
    } else {
      const angle = hashFloat(batch.id, 6) * Math.PI * 2;
      const radius = 36 + hashFloat(batch.id, 7) * 24;
      x = region.cx + Math.cos(angle) * radius;
      y = region.cy + Math.sin(angle) * radius;
    }
    return { ...batch, x, y };
  });

  const regionLayouts = regions.map((region) => {
    const points = [
      ...modules.filter((module) => module.region === region.id).map((module) => [module.x, module.y]),
      ...batches.filter((batch) => batch.region === region.id).map((batch) => [batch.x, batch.y]),
    ];
    const hull = padHull(convexHull(points), 26);
    const top = hull.length ? Math.min(...hull.map((point) => point[1])) : region.cy - 80;
    return {
      ...region,
      hull,
      labelX: region.cx,
      labelY: top - 16,
    };
  });

  return { regions: regionLayouts, modules, batches };
}

function renderConnections() {
  const root = $("#timeView");
  clear(root);
  const layout = state.roadmapLayout;
  const wrap = el("div", "roadmap-layout");
  const main = el("div", "roadmap-main");
  const breadcrumb = el("div", "roadmap-breadcrumb");
  breadcrumb.id = "roadmapBreadcrumb";
  main.append(breadcrumb);
  main.append(buildRoadmapTimeBar());
  main.append(buildRoadmapFoundation());
  const canvas = el("div", "roadmap-canvas");
  const roadmap = {
    svg: null,
    layout,
    nodes: new Map(),
    hulls: new Map(),
    regionLabels: new Map(),
    edgesLayer: null,
    overlayLayer: null,
    labelsLayer: null,
    viewBox: { x: 0, y: 0, w: 1400, h: 900 },
    moved: false,
    drag: null,
    refresh: updateRoadmapHighlight,
    resetView: null,
    zoomBy: null,
    zoomTo: zoomRoadmapToNode,
  };
  state.roadmap = roadmap;
  const svg = createRoadmapSvg(layout, roadmap);
  roadmap.svg = svg;
  canvas.append(svg);
  main.append(canvas);

  const detail = el("aside", "detail roadmap-detail");
  detail.id = "roadmapDetail";
  detail.setAttribute("aria-live", "polite");
  const empty = el("div", "detail-empty");
  empty.id = "roadmapDetailEmpty";
  empty.append(
    el("p", "kicker", "つながりマップ"),
    el("h3", null, "星を選ぶ"),
    el("p", null, "星をクリックすると、モジュール・検証・関連する計画書のつながりが出ます。"),
    buildRoadmapStats(),
  );
  const body = el("div", "detail-body");
  body.id = "roadmapDetailBody";
  body.hidden = true;
  detail.append(empty, body);
  wrap.append(main, detail);
  root.append(wrap);
  renderRoadmapDetail();
  updateRoadmapHighlight(state.selected);
}

function renderMobileRoadmap() {
  const root = $("#timeView");
  clear(root);
  const wrap = el("div", "roadmap-mobile");
  wrap.append(buildRoadmapTimeBar());
  wrap.append(buildRoadmapFoundation());
  const list = el("div", "roadmap-mobile-list");
  let any = false;
  for (const month of monthList()) {
    const batches = state.data.batches
      .filter((batch) => matchesBatch(batch) && String(batch.date || "").startsWith(month))
      .sort((a, b) => {
        const orderA = STATUS[a.status]?.order ?? 99;
        const orderB = STATUS[b.status]?.order ?? 99;
        if (orderA !== orderB) return orderA - orderB;
        return String(b.date || "").localeCompare(String(a.date || ""));
      });
    if (!batches.length) continue;
    any = true;
    const section = el("section", "roadmap-mobile-month");
    section.append(el("h3", null, formatMonth(month)));
    const groups = new Map();
    for (const batch of batches) {
      if (!groups.has(batch.region)) groups.set(batch.region, []);
      groups.get(batch.region).push(batch);
    }
    for (const [regionId, items] of groups) {
      const region = state.data.regions.find((item) => item.id === regionId);
      const group = el("div", "roadmap-mobile-region");
      const heading = el("h4");
      heading.append(
        el("span", "region-dot"),
        document.createTextNode(region?.name || regionId),
        el("span", "count", String(items.length)),
      );
      heading.querySelector(".region-dot").style.setProperty("--chip-color", region?.color || "#8f98c0");
      group.append(heading);
      for (const batch of items) {
        const button = el("button", "roadmap-mobile-item");
        button.type = "button";
        button.dataset.id = batch.id;
        const dot = el("span", "roadmap-mobile-dot");
        const status2d = STATUS_2D[batch.status] || STATUS_2D.unknown;
        dot.style.background = status2d.fill;
        dot.style.borderColor = status2d.stroke;
        const size = 8 + 10 * batch.size;
        dot.style.width = `${size}px`;
        dot.style.height = `${size}px`;
        const copy = el("span", "roadmap-mobile-copy");
        copy.append(el("span", "roadmap-mobile-title", batch.publicTitle || batch.title));
        const meta = el("span", "roadmap-mobile-meta");
        meta.append(
          document.createTextNode(`${batch.statusLabel} / ${formatDate(batch.date)}`),
          document.createTextNode(batch.modules.length ? moduleLabel(batch.modules[0]) : "未分類"),
          document.createTextNode(`${batch.scenarios.length} 検証`),
        );
        copy.append(meta);
        button.append(dot, copy);
        button.addEventListener("click", () => selectById(batch.id, { scroll: true }));
        group.append(button);
      }
      section.append(group);
    }
    list.append(section);
  }
  if (!any) list.append(el("div", "empty-state", "条件に合う計画がありません。"));
  wrap.append(list);

  const detail = el("aside", "detail roadmap-detail");
  detail.id = "roadmapDetail";
  detail.setAttribute("aria-live", "polite");
  const empty = el("div", "detail-empty");
  empty.id = "roadmapDetailEmpty";
  empty.append(
    el("p", "kicker", "つながりマップ"),
    el("h3", null, "星を選ぶ"),
    el("p", null, "計画書をタップすると、つながりと詳細が出ます。"),
    buildRoadmapStats(),
  );
  const body = el("div", "detail-body");
  body.id = "roadmapDetailBody";
  body.hidden = true;
  detail.append(empty, body);
  wrap.append(detail);
  root.append(wrap);
  state.roadmap = null;
  renderRoadmapDetail();
}

function buildRoadmapStats() {
  const summary = state.data.summary;
  const dl = el("dl", "now-stats");
  dl.append(
    stat("アップデート", `${summary.closed} / ${summary.batches}`),
    stat("これから", String(summary.actionable)),
    stat("検証", `${summary.tests.currentPass} / ${summary.tests.scenarios} PASS`),
    stat("実行", String(summary.tests.runs)),
  );
  return dl;
}

function buildRoadmapTimeBar() {
  const bar = el("div", "roadmap-time");
  const head = el("div", "roadmap-time-head");
  head.append(el("span", "kicker", "時間"));
  const label = state.roadmapMonth
    ? formatMonth(state.roadmapMonth)
    : state.timeFrom <= 0 && state.timeTo >= 100
      ? "すべて"
      : `${formatDate(dateAt(state.timeFrom))} — ${formatDate(dateAt(state.timeTo))}`;
  head.append(el("span", "roadmap-time-label", label));
  bar.append(head);

  const months = el("div", "roadmap-months");
  const all = el("button", "roadmap-month", "すべて");
  all.type = "button";
  all.classList.toggle("is-on", !state.roadmapMonth);
  all.addEventListener("click", () => setRoadmapMonth(null));
  months.append(all);
  for (const month of monthList()) {
    if (!state.data.batches.some((batch) => String(batch.date || "").startsWith(month))) continue;
    const button = el("button", "roadmap-month", formatMonth(month));
    button.type = "button";
    button.classList.toggle("is-on", state.roadmapMonth === month);
    button.addEventListener("click", () => setRoadmapMonth(month));
    months.append(button);
  }
  bar.append(months);

  const controls = el("div", "roadmap-controls");
  const allButton = el("button", "roadmap-control", "全体");
  allButton.type = "button";
  allButton.addEventListener("click", () => {
    clearSelection();
    state.roadmap?.resetView?.();
  });
  const plus = el("button", "roadmap-control", "＋");
  plus.type = "button";
  plus.setAttribute("aria-label", "拡大");
  plus.addEventListener("click", () => state.roadmap?.zoomBy?.(1.25));
  const minus = el("button", "roadmap-control", "−");
  minus.type = "button";
  minus.setAttribute("aria-label", "縮小");
  minus.addEventListener("click", () => state.roadmap?.zoomBy?.(0.8));
  controls.append(allButton, plus, minus);
  bar.append(controls);
  return bar;
}

function buildRoadmapFoundation() {
  const strip = el("div", "roadmap-foundation");
  strip.append(el("span", "roadmap-foundation-label", "土台"));
  const nodes = el("div", "roadmap-foundation-nodes");
  for (const milestone of state.data.milestones) {
    const button = el("button", "roadmap-snode");
    button.type = "button";
    button.dataset.id = milestone.id;
    button.title = `${milestone.id} ${milestone.title}`;
    button.classList.toggle(
      "is-on",
      state.selected?.kind === "milestone" && state.selected.id === milestone.id,
    );
    const dot = el("span", "roadmap-sdot");
    button.append(dot, el("span", null, milestone.id));
    button.addEventListener("click", () => selectById(milestone.id, { scroll: true }));
    nodes.append(button);
  }
  strip.append(nodes);
  return strip;
}

function createRoadmapSvg(layout, roadmap) {
  const svg = svgEl("svg", {
    viewBox: "0 0 1400 900",
    class: "roadmap-svg",
    role: "img",
    "aria-label": "Fugu の2Dつながりマップ",
  });
  const hulls = svgEl("g", { class: "roadmap-hulls" });
  const edges = svgEl("g", { class: "roadmap-edges" });
  const nodes = svgEl("g", { class: "roadmap-nodes" });
  const labels = svgEl("g", { class: "roadmap-labels" });
  const overlay = svgEl("g", { class: "roadmap-overlay" });
  svg.append(hulls, edges, nodes, labels, overlay);
  roadmap.hullsLayer = hulls;
  roadmap.edgesLayer = edges;
  roadmap.labelsLayer = labels;
  roadmap.overlayLayer = overlay;

  for (const region of layout.regions) {
    const hull = svgEl("path", {
      d: hullPath(region.hull),
      class: "roadmap-hull",
      fill: region.color,
      "data-region": region.id,
    });
    hull.addEventListener("click", (event) => {
      if (roadmap.moved) return;
      event.stopPropagation();
      selectById(`region:${region.id}`, { scroll: true });
    });
    hulls.append(hull);
    roadmap.hulls.set(region.id, hull);

    const label = svgEl("g", {
      class: "roadmap-region-label",
      "data-region": region.id,
      transform: `translate(${region.labelX},${region.labelY})`,
      role: "button",
      tabindex: "0",
      "aria-label": `${region.name}を開く`,
    });
    label.append(svgEl("circle", { cx: 0, cy: -13, r: 4, fill: region.color, stroke: "#fff", "stroke-width": 1 }));
    const text = svgEl("text", { x: 0, y: 4, "text-anchor": "middle" });
    text.textContent = region.name;
    label.append(text);
    label.addEventListener("click", (event) => {
      event.stopPropagation();
      selectById(`region:${region.id}`, { scroll: true });
    });
    label.addEventListener("keydown", (event) => {
      if (event.key === "Enter" || event.key === " ") {
        event.preventDefault();
        selectById(`region:${region.id}`, { scroll: true });
      }
    });
    labels.append(label);
    roadmap.regionLabels.set(region.id, label);
  }

  const addNode = (star, x, y, radius, shape, className, labelText) => {
    const group = svgEl("g", {
      class: `roadmap-node ${className}`,
      "data-id": star.id,
      "data-kind": star.kind,
      "data-region": star.ref?.region || "",
      transform: `translate(${x},${y})`,
      role: "button",
      tabindex: "0",
      "aria-label": `${star.label}`,
    });
    group.append(shape);
    const title = svgEl("title");
    title.textContent = `${star.label}\n${detailStatus(star)}`;
    group.append(title);
    const label = svgEl("text", {
      class: `roadmap-label ${className}-label`,
      x: 0,
      y: -radius - 7,
      "text-anchor": "middle",
    });
    label.textContent = shortLabel(labelText, 17);
    group.append(label);
    group.addEventListener("click", (event) => {
      event.stopPropagation();
      if (roadmap.moved) return;
      selectById(star.id, { scroll: true });
    });
    group.addEventListener("dblclick", (event) => {
      event.stopPropagation();
      selectById(star.id, { scroll: true });
      zoomRoadmapToNode(star.id);
    });
    group.addEventListener("mouseenter", () => {
      if (!state.selected) updateRoadmapHighlight(findItem(star.id), { hover: true });
    });
    group.addEventListener("mouseleave", () => {
      if (!state.selected) updateRoadmapHighlight(null);
    });
    group.addEventListener("keydown", (event) => {
      if (event.key === "Enter" || event.key === " ") {
        event.preventDefault();
        selectById(star.id, { scroll: true });
      }
    });
    nodes.append(group);
    roadmap.nodes.set(star.id, { el: group, star, x, y });
    return group;
  };

  for (const module of layout.modules) {
    const star = findItem(module.id);
    const status2d = STATUS_2D[module.status] || STATUS_2D.unknown;
    const radius = 8 + 14 * module.size;
    const shape = svgEl("g");
    shape.append(
      svgEl("circle", {
        r: radius,
        fill: "#fff",
        stroke: module.color,
        "stroke-width": 2.5,
      }),
      svgEl("circle", {
        r: radius * 0.42,
        fill: status2d.fill,
        stroke: status2d.stroke,
        "stroke-width": 1,
      }),
    );
    addNode(star, module.x, module.y, radius, shape, "roadmap-module", module.label);
  }

  for (const batch of layout.batches) {
    const star = findItem(batch.id);
    const status2d = STATUS_2D[batch.status] || STATUS_2D.unknown;
    const radius = 4 + 14 * batch.size;
    const shape = createNodeShape(STATUS[batch.status]?.shape, radius, status2d.fill, status2d.stroke);
    const group = addNode(star, batch.x, batch.y, radius, shape, "roadmap-batch", batch.publicTitle || batch.title);
    group.classList.toggle("is-open", batch.status !== "closed");
    group.dataset.date = batch.date || "";
  }

  function setViewBox(x, y, w, h) {
    const nw = clamp(w, 360, 1400);
    const nh = (nw * 900) / 1400;
    const nx = clamp(x, -120, 1400 - nw + 120);
    const ny = clamp(y, -120, 900 - nh + 120);
    roadmap.viewBox = { x: nx, y: ny, w: nw, h: nh };
    svg.setAttribute("viewBox", `${nx} ${ny} ${nw} ${nh}`);
  }

  function zoomBy(factor) {
    const vb = roadmap.viewBox;
    const nw = clamp(vb.w / factor, 360, 1400);
    const nh = (nw * 900) / 1400;
    setViewBox(vb.x + (vb.w - nw) / 2, vb.y + (vb.h - nh) / 2, nw, nh);
  }

  function resetView() {
    setViewBox(0, 0, 1400, 900);
  }

  function zoomAt(event) {
    const rect = svg.getBoundingClientRect();
    const px = clamp((event.clientX - rect.left) / rect.width, 0, 1);
    const py = clamp((event.clientY - rect.top) / rect.height, 0, 1);
    const vb = roadmap.viewBox;
    const factor = event.deltaY < 0 ? 1.18 : 0.85;
    const nw = clamp(vb.w / factor, 360, 1400);
    const nh = (nw * 900) / 1400;
    setViewBox(vb.x + (vb.w - nw) * px, vb.y + (vb.h - nh) * py, nw, nh);
  }

  roadmap.resetView = resetView;
  roadmap.zoomBy = zoomBy;
  roadmap.zoomTo = zoomRoadmapToNode;

  svg.addEventListener("wheel", (event) => {
    event.preventDefault();
    zoomAt(event);
  }, { passive: false });
  svg.addEventListener("pointerdown", (event) => {
    if (event.button !== 0) return;
    roadmap.drag = {
      x: event.clientX,
      y: event.clientY,
      view: { ...roadmap.viewBox },
    };
    roadmap.moved = false;
    svg.classList.add("is-dragging");
    try { svg.setPointerCapture(event.pointerId); } catch { /* ignore */ }
  });
  svg.addEventListener("pointermove", (event) => {
    const drag = roadmap.drag;
    if (!drag) return;
    const rect = svg.getBoundingClientRect();
    const dx = ((event.clientX - drag.x) / rect.width) * drag.view.w;
    const dy = ((event.clientY - drag.y) / rect.height) * drag.view.h;
    if (Math.abs(dx) > 3 || Math.abs(dy) > 3) roadmap.moved = true;
    setViewBox(drag.view.x - dx, drag.view.y - dy, drag.view.w, drag.view.h);
  });
  svg.addEventListener("pointerup", (event) => {
    if (!roadmap.drag) return;
    roadmap.drag = null;
    svg.classList.remove("is-dragging");
    try { svg.releasePointerCapture(event.pointerId); } catch { /* ignore */ }
    if (roadmap.moved) window.setTimeout(() => { roadmap.moved = false; }, 0);
  });
  svg.addEventListener("pointercancel", () => {
    roadmap.drag = null;
    svg.classList.remove("is-dragging");
  });
  svg.addEventListener("click", (event) => {
    if (roadmap.moved) return;
    if (event.target.closest?.(".roadmap-node, .roadmap-region-label, .roadmap-hull, .roadmap-scenario-node")) return;
    clearSelection();
  });

  return svg;
}

function zoomRoadmapToNode(id) {
  const roadmap = state.roadmap;
  if (!roadmap) return;
  const entry = roadmap.nodes.get(id);
  if (!entry) return;
  const w = 520;
  const h = 334;
  const nx = clamp(entry.x - w / 2, 0, 1400 - w);
  const ny = clamp(entry.y - h / 2, 0, 900 - h);
  roadmap.viewBox = { x: nx, y: ny, w, h };
  roadmap.svg?.setAttribute("viewBox", `${nx} ${ny} ${w} ${h}`);
}

function updateRoadmapHighlight(item, { hover = false } = {}) {
  const roadmap = state.roadmap;
  if (!roadmap) return;
  const related = item ? roadmapRelatedIds(item) : null;
  const regionIds = item ? roadmapRegionIds(item) : null;
  for (const [id, entry] of roadmap.nodes) {
    const matched = roadmapMatch(entry.star) || Boolean(item && item.id === id);
    const inFocus = !item || related.has(id);
    entry.el.classList.toggle("is-dim", !matched || Boolean(item && !inFocus));
    entry.el.classList.toggle("is-selected", Boolean(!hover && item && item.id === id));
    entry.el.classList.toggle("is-hovered", Boolean(hover && item && item.id === id));
    entry.el.classList.toggle("is-near", Boolean(item && inFocus && item.id !== id));
  }
  for (const [regionId, hull] of roadmap.hulls) {
    const matched = roadmapRegionMatch(regionId);
    const inFocus = !item || regionIds.has(regionId);
    hull.classList.toggle("is-dim", !matched || Boolean(item && !inFocus));
    roadmap.regionLabels.get(regionId)?.classList.toggle("is-dim", !matched || Boolean(item && !inFocus));
  }
  for (const button of document.querySelectorAll("#timeView .roadmap-snode")) {
    button.classList.toggle("is-on", item?.kind === "milestone" && item.id === button.dataset.id);
  }
  drawRoadmapEdges(item);
  drawRoadmapScenarios(item);
  if (!hover) updateRoadmapBreadcrumb(item);
}

function roadmapMatch(star) {
  if (!star) return true;
  if (star.kind === "batch") return matchesBatch(star.ref);
  if (star.kind === "module") {
    const module = star.ref;
    if (state.region.size && !state.region.has(module.region)) return false;
    if (state.status.size) {
      const has = state.status.has(module.status)
        || state.data.batches.some((batch) => batch.modules.includes(module.id) && state.status.has(batch.status));
      if (!has) return false;
    }
    if (state.query && !starHaystack(star).includes(state.query)) return false;
    if ((state.timeFrom > 0 || state.timeTo < 100)
      && !state.data.batches.some((batch) => batch.modules.includes(module.id) && matchesBatch(batch))) {
      return false;
    }
    return true;
  }
  return true;
}

function roadmapRegionMatch(regionId) {
  const region = state.data.regions.find((item) => item.id === regionId);
  if (!region) return true;
  if (state.region.size && !state.region.has(regionId)) return false;
  if (state.query) {
    const hay = [
      region.name,
      ...state.data.modules.filter((module) => module.region === regionId).map((module) => module.label),
      ...state.data.batches.filter((batch) => batch.region === regionId).map((batch) => batch.publicTitle || batch.title),
    ].join(" ").toLowerCase();
    if (!hay.includes(state.query)) return false;
  }
  if (state.status.size) {
    const has = state.data.batches.some((batch) => batch.region === regionId && matchesBatch(batch));
    if (!has) return false;
  }
  if ((state.timeFrom > 0 || state.timeTo < 100)
    && !state.data.batches.some((batch) => batch.region === regionId && matchesBatch(batch))) {
    return false;
  }
  return true;
}

function roadmapRelatedBatches(item) {
  const found = new Set();
  if (!item) return found;
  if (item.kind === "batch") {
    const modules = new Set(item.ref.modules);
    const scenarios = new Set(item.ref.scenarios);
    for (const batch of state.data.batches) {
      if (batch.id === item.ref.id) continue;
      if (batch.modules.some((module) => modules.has(module)) || batch.scenarios.some((scenario) => scenarios.has(scenario))) {
        found.add(batch.id);
      }
    }
  } else if (item.kind === "module") {
    for (const batch of state.data.batches.filter((batch) => batch.modules.includes(item.ref.id))) found.add(batch.id);
  } else if (item.kind === "scenario") {
    for (const id of item.ref.batches) found.add(id);
  } else if (item.kind === "region") {
    for (const batch of state.data.batches.filter((batch) => batch.region === item.ref.id)) found.add(batch.id);
  }
  return found;
}

function roadmapRelatedIds(item) {
  const ids = new Set();
  if (!item) return ids;
  ids.add(item.id);
  if (item.kind === "batch") {
    for (const id of item.ref.modules) ids.add(id);
    for (const id of item.ref.scenarios) ids.add(`scenario:${id}`);
    for (const id of roadmapRelatedBatches(item)) ids.add(id);
  } else if (item.kind === "module") {
    for (const batch of state.data.batches.filter((batch) => batch.modules.includes(item.ref.id))) ids.add(batch.id);
  } else if (item.kind === "scenario") {
    for (const id of item.ref.batches) ids.add(id);
  } else if (item.kind === "region") {
    for (const module of state.data.modules.filter((module) => module.region === item.ref.id)) ids.add(module.id);
    for (const batch of state.data.batches.filter((batch) => batch.region === item.ref.id)) ids.add(batch.id);
  } else if (item.kind === "milestone") {
    const index = state.data.milestones.findIndex((milestone) => milestone.id === item.id);
    for (const offset of [-1, 0, 1]) {
      const other = state.data.milestones[index + offset];
      if (other) ids.add(other.id);
    }
  }
  return ids;
}

function roadmapRegionIds(item) {
  const ids = new Set();
  if (!item) return ids;
  if (item.kind === "batch") {
    ids.add(item.ref.region);
    for (const id of item.ref.modules) {
      const module = state.moduleById.get(id);
      if (module) ids.add(module.region);
    }
  } else if (item.kind === "module") {
    ids.add(item.ref.region);
  } else if (item.kind === "scenario") {
    for (const id of item.ref.batches) {
      const batch = state.batchById.get(id);
      if (batch) ids.add(batch.region);
    }
  } else if (item.kind === "region") {
    ids.add(item.ref.id);
  }
  return ids;
}

function drawRoadmapEdges(item) {
  const roadmap = state.roadmap;
  if (!roadmap) return;
  clear(roadmap.edgesLayer);
  if (!item) return;
  const add = (a, b, className, color) => {
    if (!a || !b) return;
    roadmap.edgesLayer.append(svgEl("line", {
      x1: a.x,
      y1: a.y,
      x2: b.x,
      y2: b.y,
      class: `roadmap-edge ${className}`,
      stroke: color,
    }));
  };
  if (item.kind === "batch") {
    const node = roadmap.nodes.get(item.id);
    for (const moduleId of item.ref.modules) {
      const moduleNode = roadmap.nodes.get(moduleId);
      if (moduleNode) add(node, moduleNode, "roadmap-edge-module", regionColor(moduleNode.star.ref.region));
    }
    let count = 0;
    for (const relatedId of roadmapRelatedBatches(item)) {
      if (count >= 18) break;
      const relatedNode = roadmap.nodes.get(relatedId);
      if (relatedNode) add(node, relatedNode, "roadmap-edge-related", "#8f98c0");
      count += 1;
    }
  } else if (item.kind === "module") {
    const node = roadmap.nodes.get(item.id);
    for (const batch of state.data.batches.filter((batch) => batch.modules.includes(item.ref.id))) {
      const batchNode = roadmap.nodes.get(batch.id);
      if (batchNode) add(node, batchNode, "roadmap-edge-module", regionColor(item.ref.region));
    }
  } else if (item.kind === "region") {
    for (const batch of state.data.batches.filter((batch) => batch.region === item.ref.id)) {
      const batchNode = roadmap.nodes.get(batch.id);
      const moduleNode = roadmap.nodes.get(batch.modules[0]);
      if (batchNode && moduleNode) add(moduleNode, batchNode, "roadmap-edge-module", item.ref.color);
    }
  }
}

function drawRoadmapScenarios(item) {
  const roadmap = state.roadmap;
  if (!roadmap) return;
  clear(roadmap.overlayLayer);
  if (!item) return;

  const addScenarioNode = (scenario, x, y) => {
    const group = svgEl("g", {
      class: "roadmap-scenario-node",
      transform: `translate(${x},${y})`,
      role: "button",
      tabindex: "0",
      "aria-label": scenario.id,
    });
    group.append(svgEl("path", {
      d: "M 0 -8 L 8 0 L 0 8 L -8 0 Z",
      fill: "#6fffb0",
      stroke: "#0f6b3e",
      "stroke-width": 1.5,
    }));
    const label = svgEl("text", {
      class: "roadmap-label roadmap-scenario-label",
      x: 0,
      y: -12,
      "text-anchor": "middle",
    });
    label.textContent = scenario.id;
    group.append(label);
    const title = svgEl("title");
    title.textContent = `${scenario.id}\n${scenario.runs}回 / PASS ${scenario.pass} / FAIL ${scenario.fail}`;
    group.append(title);
    group.addEventListener("click", (event) => {
      event.stopPropagation();
      selectById(`scenario:${scenario.id}`, { scroll: true });
    });
    group.addEventListener("keydown", (event) => {
      if (event.key === "Enter" || event.key === " ") {
        event.preventDefault();
        selectById(`scenario:${scenario.id}`, { scroll: true });
      }
    });
    roadmap.overlayLayer.append(group);
    return { x, y };
  };

  if (item.kind === "batch") {
    const node = roadmap.nodes.get(item.id);
    if (!node) return;
    const scenarios = item.ref.scenarios.map((id) => state.scenarioById.get(id)).filter(Boolean);
    scenarios.forEach((scenario, index) => {
      const angle = -Math.PI / 2 + (index * Math.PI * 2) / Math.max(1, scenarios.length);
      const scenarioPos = addScenarioNode(scenario, node.x + Math.cos(angle) * 66, node.y + Math.sin(angle) * 66);
      roadmap.overlayLayer.append(svgEl("line", {
        x1: node.x,
        y1: node.y,
        x2: scenarioPos.x,
        y2: scenarioPos.y,
        class: "roadmap-edge roadmap-edge-scenario",
      }));
    });
  } else if (item.kind === "scenario") {
    const positions = item.ref.batches.map((id) => roadmap.nodes.get(id)).filter(Boolean);
    if (!positions.length) return;
    const bx = positions.reduce((sum, node) => sum + node.x, 0) / positions.length;
    const by = positions.reduce((sum, node) => sum + node.y, 0) / positions.length;
    const scenarioPos = addScenarioNode(item.ref, bx, by - 56);
    for (const node of positions) {
      roadmap.overlayLayer.append(svgEl("line", {
        x1: node.x,
        y1: node.y,
        x2: scenarioPos.x,
        y2: scenarioPos.y,
        class: "roadmap-edge roadmap-edge-scenario",
      }));
    }
  }
}

function updateRoadmapBreadcrumb(item) {
  const root = $("#roadmapBreadcrumb");
  if (!root) return;
  clear(root);
  const all = el("button", "roadmap-crumb", "全体");
  all.type = "button";
  all.classList.toggle("is-current", !item);
  all.addEventListener("click", () => {
    clearSelection();
    state.roadmap?.resetView?.();
  });
  root.append(all);
  if (!item) return;

  const separator = () => el("span", "roadmap-crumb-sep", "›");
  if (item.kind === "batch") {
    const region = state.data.regions.find((entry) => entry.id === item.ref.region);
    if (region) {
      root.append(separator());
      const button = el("button", "roadmap-crumb", region.name);
      button.type = "button";
      button.addEventListener("click", () => selectById(`region:${region.id}`, { scroll: true }));
      root.append(button);
    }
    const primary = item.ref.modules[0];
    if (primary) {
      root.append(separator());
      const button = el("button", "roadmap-crumb", moduleLabel(primary));
      button.type = "button";
      button.addEventListener("click", () => selectById(primary, { scroll: true }));
      root.append(button);
    }
    root.append(separator(), el("span", "roadmap-crumb is-current", item.ref.publicTitle || item.ref.title));
  } else if (item.kind === "module") {
    const region = state.data.regions.find((entry) => entry.id === item.ref.region);
    if (region) {
      root.append(separator());
      const button = el("button", "roadmap-crumb", region.name);
      button.type = "button";
      button.addEventListener("click", () => selectById(`region:${region.id}`, { scroll: true }));
      root.append(button);
    }
    root.append(separator(), el("span", "roadmap-crumb is-current", item.ref.label));
  } else if (item.kind === "scenario") {
    root.append(separator(), el("span", "roadmap-crumb", "検証"), separator(), el("span", "roadmap-crumb is-current", item.ref.id));
  } else if (item.kind === "region") {
    root.append(separator(), el("span", "roadmap-crumb is-current", item.ref.name));
  } else if (item.kind === "milestone") {
    root.append(separator(), el("span", "roadmap-crumb", "土台"), separator(), el("span", "roadmap-crumb is-current", item.ref.id));
  }
}

function roadmapDetailTarget() {
  const empty = $("#roadmapDetailEmpty");
  const body = $("#roadmapDetailBody");
  if (!empty || !body) return null;
  return { empty, body };
}

function renderRoadmapDetail() {
  const target = roadmapDetailTarget();
  if (!target) return;
  if (state.selected) {
    renderDetail(state.selected, target);
  } else {
    target.empty.hidden = false;
    target.body.hidden = true;
  }
}

function setRoadmapMonth(month) {
  state.roadmapMonth = month;
  if (month) {
    const range = monthRange(month);
    state.timeFrom = range.from;
    state.timeTo = range.to;
  } else {
    state.timeFrom = 0;
    state.timeTo = 100;
  }
  $("#timeFrom").value = String(Math.round(state.timeFrom));
  $("#timeTo").value = String(Math.round(state.timeTo));
  applyFilters();
}

function monthList() {
  const months = [];
  const date = new Date(state.timeStart);
  date.setUTCDate(1);
  while (date.getTime() <= state.timeEnd) {
    months.push(`${date.getUTCFullYear()}-${String(date.getUTCMonth() + 1).padStart(2, "0")}`);
    date.setUTCMonth(date.getUTCMonth() + 1);
  }
  return months;
}

function monthRange(month) {
  const start = Date.parse(`${month}-01T00:00:00Z`);
  const next = new Date(start);
  next.setUTCMonth(next.getUTCMonth() + 1);
  const end = next.getTime() - 86400000;
  const span = Math.max(1, state.timeEnd - state.timeStart);
  return {
    from: clamp(((start - state.timeStart) / span) * 100, 0, 100),
    to: clamp(((end - state.timeStart) / span) * 100, 0, 100),
  };
}

function formatMonth(month) {
  return String(month).replace("-", ".");
}

function regionColor(regionId) {
  return state.data.regions.find((region) => region.id === regionId)?.color || "#8f98c0";
}

function shortLabel(text, max) {
  const value = String(text || "");
  return value.length > max ? `${value.slice(0, max)}…` : value;
}

function createNodeShape(shape, radius, fill, stroke) {
  if (shape === "◆") {
    return svgEl("path", {
      d: `M 0 ${-radius} L ${radius} 0 L 0 ${radius} L ${-radius} 0 Z`,
      fill,
      stroke,
      "stroke-width": 1.5,
    });
  }
  if (shape === "▲") {
    return svgEl("path", {
      d: `M 0 ${-radius} L ${radius * 0.95} ${radius * 0.75} L ${-radius * 0.95} ${radius * 0.75} Z`,
      fill,
      stroke,
      "stroke-width": 1.5,
    });
  }
  if (shape === "⬡") {
    return svgEl("polygon", {
      points: hexPoints(radius),
      fill,
      stroke,
      "stroke-width": 1.5,
    });
  }
  if (shape === "○") {
    return svgEl("circle", {
      r: radius,
      fill: "#fff",
      stroke,
      "stroke-width": 2,
    });
  }
  if (shape === "◈") {
    return svgEl("path", {
      d: `M 0 ${-radius} L ${radius} 0 L 0 ${radius} L ${-radius} 0 Z`,
      fill: "#fff",
      stroke,
      "stroke-width": 2,
    });
  }
  return svgEl("circle", {
    r: radius,
    fill,
    stroke,
    "stroke-width": 1.5,
  });
}

function hexPoints(radius) {
  const points = [];
  for (let index = 0; index < 6; index += 1) {
    const angle = (Math.PI / 3) * index - Math.PI / 2;
    points.push(`${Math.cos(angle) * radius},${Math.sin(angle) * radius}`);
  }
  return points.join(" ");
}

function convexHull(points) {
  const sorted = points
    .filter((point) => Number.isFinite(point[0]) && Number.isFinite(point[1]))
    .map((point) => [point[0], point[1]])
    .sort((a, b) => a[0] - b[0] || a[1] - b[1]);
  if (sorted.length <= 2) return sorted;
  const cross = (origin, a, b) => (a[0] - origin[0]) * (b[1] - origin[1]) - (a[1] - origin[1]) * (b[0] - origin[0]);
  const lower = [];
  for (const point of sorted) {
    while (lower.length >= 2 && cross(lower[lower.length - 2], lower[lower.length - 1], point) <= 0) lower.pop();
    lower.push(point);
  }
  const upper = [];
  for (let index = sorted.length - 1; index >= 0; index -= 1) {
    const point = sorted[index];
    while (upper.length >= 2 && cross(upper[upper.length - 2], upper[upper.length - 1], point) <= 0) upper.pop();
    upper.push(point);
  }
  lower.pop();
  upper.pop();
  return lower.concat(upper);
}

function padHull(hull, padding) {
  if (!hull.length) return hull;
  const cx = hull.reduce((sum, point) => sum + point[0], 0) / hull.length;
  const cy = hull.reduce((sum, point) => sum + point[1], 0) / hull.length;
  return hull.map(([x, y]) => {
    const dx = x - cx;
    const dy = y - cy;
    const distance = Math.hypot(dx, dy) || 1;
    return [x + (dx / distance) * padding, y + (dy / distance) * padding];
  });
}

function hullPath(hull) {
  if (!hull.length) return "";
  return `M ${hull.map((point) => `${point[0]} ${point[1]}`).join(" L ")} Z`;
}

function svgEl(tag, attrs = {}) {
  const node = document.createElementNS("http://www.w3.org/2000/svg", tag);
  for (const [key, value] of Object.entries(attrs)) {
    if (value != null) node.setAttribute(key, value);
  }
  return node;
}

function hashString(value) {
  let hash = 2166136261;
  for (let index = 0; index < value.length; index += 1) {
    hash ^= value.charCodeAt(index);
    hash = Math.imul(hash, 16777619);
  }
  return hash >>> 0;
}

function hashFloat(value, salt = 0) {
  return (hashString(`${value}:${salt}`) % 100000) / 100000;
}

// ---------------------------------------------------------------------------
// detail
// ---------------------------------------------------------------------------

function selectById(id, { focus = false, scroll = false, updateUrlFlag = true } = {}) {
  const item = findItem(id);
  if (!item) return;
  state.selected = item;
  for (const button of document.querySelectorAll("#timeView .roadmap-snode")) {
    button.classList.toggle("is-on", item.kind === "milestone" && item.id === button.dataset.id);
  }
  if (state.view === "time" && !roadmapDetailTarget()) renderTime();
  const target = state.view === "time" ? roadmapDetailTarget() : null;
  renderDetail(item, target);
  state.scene?.setSelected(item);
  state.roadmap?.refresh?.(item);
  if (focus && state.view !== "time") state.scene?.focusOn(item);
  if (updateUrlFlag) updateUrl();
  const panel = state.view === "time" ? $("#roadmapDetail") : $("#detail");
  if (scroll && NARROW.matches) {
    panel?.scrollIntoView({ behavior: REDUCED.matches ? "auto" : "smooth", block: "start" });
  }
}

function findItem(id) {
  if (!id) return null;
  if (id === "now") return { kind: "now", id: "now", ref: state.data.now, label: "いま", position: state.data.now.position, size: 1.2, color: "#e8ecff", status: "closed" };
  if (id === "gate") return { kind: "gate", id: "gate", ref: state.data.gate, label: "公開への扉", position: state.data.gate.position, size: 1.05, color: "#ff9a3c", status: "prod" };
  if (id.startsWith("scenario:")) {
    const scenario = state.scenarioById.get(id.slice("scenario:".length));
    if (scenario) return { kind: "scenario", id, ref: scenario, label: scenario.id, position: scenario.position, size: scenario.size, color: scenario.color, status: "scenario" };
  }
  if (id.startsWith("region:")) {
    const region = state.data.regions.find((r) => r.id === id.slice("region:".length));
    if (region) return { kind: "region", id, ref: region, label: region.name, position: region.center, size: 1, color: region.color, status: "closed" };
  }
  const batch = state.batchById.get(id);
  if (batch) return { kind: "batch", id, ref: batch, label: batch.publicTitle || batch.title, position: batch.position, size: batch.size, color: STATUS[batch.status]?.color || "#8f98c0", status: batch.status, date: batch.date };
  const module = state.moduleById.get(id);
  if (module) return { kind: "module", id, ref: module, label: module.label, position: module.position, size: module.size, color: module.color, status: module.status };
  const milestone = state.data.milestones.find((m) => m.id === id);
  if (milestone) return { kind: "milestone", id, ref: milestone, label: milestone.id, position: milestone.position, size: 1.35, color: "#ffcf8a", status: "closed", date: milestone.date };
  const past = state.data.pastPlans.find((p) => p.id === id);
  if (past) return { kind: "pastPlan", id, ref: past, label: past.title || "これまでの設計", position: past.position, size: past.size, color: past.color, status: "closed", date: past.date };
  return null;
}

function renderDetail(item, target = null) {
  const empty = target?.empty || $("#detailEmpty");
  const body = target?.body || $("#detailBody");
  if (!empty || !body) return;
  empty.hidden = true;
  body.hidden = false;
  clear(body);

  const head = el("div", "detail-head");
  const title = el("h3", null, detailTitle(item));
  head.append(title);
  const meta = item.kind === "region"
    ? { shape: "◎", color: "#8f98c0" }
    : STATUS[item.status] || (item.kind === "scenario" ? STATUS.scenario : STATUS.unknown);
  const pill = el("span", "status-pill");
  const shape = el("span", "shape", meta.shape);
  shape.style.color = meta.color;
  pill.append(shape, document.createTextNode(detailStatus(item)));
  head.append(pill);
  body.append(head);

  const metaLine = el("div", "detail-meta");
  if (item.kind === "batch") {
    metaLine.append(document.createTextNode(formatDate(item.ref.date)), document.createTextNode(item.ref.statusLabel));
    if (item.ref.device) metaLine.append(document.createTextNode(item.ref.device));
  } else if (item.kind === "module") {
    metaLine.append(document.createTextNode(item.ref.regionName), document.createTextNode(`${item.ref.loc.toLocaleString()} 行`));
  } else if (item.kind === "scenario") {
    metaLine.append(document.createTextNode(`${item.ref.runs} 回実行`), document.createTextNode(`最終 ${formatDate(item.ref.lastRun?.slice(0, 10))}`));
  } else if (item.kind === "milestone") {
    metaLine.append(document.createTextNode(formatDate(item.ref.date)), document.createTextNode("土台"));
  } else if (item.kind === "gate") {
    metaLine.append(document.createTextNode("本番は未変更"), document.createTextNode("B-092"));
  } else if (item.kind === "now") {
    metaLine.append(document.createTextNode("現在地"), document.createTextNode("Fugu"));
  } else if (item.kind === "pastPlan") {
    metaLine.append(document.createTextNode(formatDate(item.ref.date)), document.createTextNode("これまでの設計"));
  } else if (item.kind === "region") {
    const count = state.data.batches.filter((batch) => batch.region === item.ref.id).length;
    metaLine.append(document.createTextNode("星域"), document.createTextNode(`${count} 計画書`));
  }
  body.append(metaLine);

  const summary = el("p", "detail-summary", detailSummary(item));
  body.append(summary);

  if (item.kind === "batch") renderBatchDetail(body, item.ref);
  else if (item.kind === "module") renderModuleDetail(body, item.ref);
  else if (item.kind === "scenario") renderScenarioDetail(body, item.ref);
  else if (item.kind === "milestone") renderMilestoneDetail(body, item.ref);
  else if (item.kind === "gate") renderGateDetail(body);
  else if (item.kind === "now") renderNowDetail(body);
  else if (item.kind === "pastPlan") renderPastPlanDetail(body, item.ref);
  else if (item.kind === "region") renderRegionDetail(body, item.ref);
}

function detailTitle(item) {
  if (item.kind === "batch") return item.ref.publicTitle || item.ref.title;
  if (item.kind === "module") return item.ref.label;
  if (item.kind === "scenario") return item.ref.id;
  if (item.kind === "milestone") return `${item.ref.id} ${item.ref.title}`;
  if (item.kind === "gate") return "公開への扉";
  if (item.kind === "now") return "いま";
  if (item.kind === "pastPlan") return state.data.mode === "local" ? item.ref.title || "これまでの設計" : "これまでの設計";
  if (item.kind === "region") return item.ref.name;
  return "詳細";
}

function detailStatus(item) {
  if (item.kind === "batch") return item.ref.statusLabel;
  if (item.kind === "module") return STATUS[item.ref.status]?.label || item.ref.status;
  if (item.kind === "scenario") return item.ref.lastPass === true ? "PASS" : item.ref.lastPass === false ? "FAIL" : "未実行";
  if (item.kind === "milestone") return "完了";
  if (item.kind === "gate") return "公開待ち";
  if (item.kind === "now") return "現在地";
  if (item.kind === "pastPlan") return "これまで";
  if (item.kind === "region") return "星域";
  return "";
}

function detailSummary(item) {
  if (item.kind === "batch") {
    if (item.ref.publicSummary) return item.ref.publicSummary;
    if (state.data.mode === "local" && item.ref.goal) return firstParagraph(item.ref.goal);
    return "計画書の詳細は「開発情報」にあります。";
  }
  if (item.kind === "module") return "この機能に関わる計画と検証。星の大きさは、計画書・証拠・関連数の合成です。";
  if (item.kind === "scenario") return "検証シナリオの実行履歴。FAIL も履歴として残しています。";
  if (item.kind === "milestone") return item.ref.detail;
  if (item.kind === "gate") return "検証ずみの機能を本番へ載せる、最後のゲートです。本番はまだ変更していません。";
  if (item.kind === "now") return "Fugu のこれまでの積み上げと、いま開いている作業。";
  if (item.kind === "pastPlan") return "これまでの設計メモ。公開版では題名を出さず、星だけを残しています。";
  if (item.kind === "region") return "この星域に集まる機能。";
  return "";
}

function renderBatchDetail(body, batch) {
  const modules = el("div", "detail-section");
  modules.append(el("h4", null, "関連する機能"));
  const moduleWrap = el("div", "chip-list");
  for (const id of batch.modules) {
    const label = moduleLabel(id);
    const chip = el("button", "mini-chip", label);
    chip.type = "button";
    chip.addEventListener("click", () => selectById(id, { focus: true, scroll: true }));
    moduleWrap.append(chip);
  }
  if (!batch.modules.length) moduleWrap.append(el("span", "mini-chip", "未分類"));
  modules.append(moduleWrap);
  body.append(modules);

  const tests = el("div", "detail-section");
  tests.append(el("h4", null, "検証"));
  const scenarioWrap = el("div", "chip-list");
  for (const id of batch.scenarios) {
    const chip = el("button", "mini-chip", id);
    chip.type = "button";
    chip.addEventListener("click", () => selectById(`scenario:${id}`, { focus: true, scroll: true }));
    scenarioWrap.append(chip);
  }
  if (!batch.scenarios.length) scenarioWrap.append(el("span", "mini-chip", "関連する検証なし"));
  tests.append(scenarioWrap);
  const stats = el("dl", "detail-stats");
  stats.append(
    stat("実行", String(batch.evidenceRuns || 0)),
    stat("PASS / FAIL", `${batch.evidencePass || 0} / ${batch.evidenceFail || 0}`),
    stat("スクショ", String(batch.shots || 0)),
    stat("計画書", `${batch.docLines || 0} 行`),
  );
  tests.append(stats);
  body.append(tests);

  body.append(devInfo(batch));
  if (state.data.mode === "local") body.append(localBatchInfo(batch));
}

function renderModuleDetail(body, module) {
  const stats = el("dl", "detail-stats");
  stats.append(
    stat("Java", `${module.loc.toLocaleString()} 行`),
    stat("ファイル", String(module.files)),
    stat("計画書", String(module.batchCount)),
    stat("証拠", String(module.evidenceRuns)),
  );
  body.append(stats);

  const batches = state.data.batches.filter((b) => b.modules.includes(module.id));
  if (batches.length) {
    const section = el("div", "detail-section");
    section.append(el("h4", null, "この機能の計画"));
    const wrap = el("div", "chip-list");
    for (const batch of batches.slice(0, 12)) {
      const chip = el("button", "mini-chip", batch.publicTitle || batch.title);
      chip.type = "button";
      chip.addEventListener("click", () => selectById(batch.id, { focus: true, scroll: true }));
      wrap.append(chip);
    }
    if (batches.length > 12) wrap.append(el("span", "mini-chip", `ほか ${batches.length - 12} 件`));
    section.append(wrap);
    body.append(section);
  }
}

function renderScenarioDetail(body, scenario) {
  const stats = el("dl", "detail-stats");
  stats.append(
    stat("実行", String(scenario.runs)),
    stat("PASS / FAIL", `${scenario.pass} / ${scenario.fail}`),
    stat("連続", String(scenario.currentStreak)),
    stat("最大連続", String(scenario.maxStreak)),
  );
  body.append(stats);

  const runs = state.data.runs.filter((run) => run.scenario === scenario.id).slice(-24);
  if (runs.length) {
    const section = el("div", "detail-section");
    section.append(el("h4", null, "直近の実行"));
    const bar = el("div", "test-bar");
    for (const run of runs) {
      const segment = el("span", run.pass ? "pass" : "fail");
      segment.title = `${formatDate(run.at?.slice(0, 10))} ${run.pass ? "PASS" : "FAIL"}`;
      bar.append(segment);
    }
    section.append(bar);
    for (const run of runs.slice(-5).reverse()) {
      section.append(el("p", null, `${formatDate(run.at?.slice(0, 10))} ${run.pass ? "PASS" : "FAIL"}`));
    }
    body.append(section);
  }

  if (scenario.batches.length) {
    const section = el("div", "detail-section");
    section.append(el("h4", null, "関連する計画"));
    const wrap = el("div", "chip-list");
    for (const id of scenario.batches) {
      const batch = state.batchById.get(id);
      const chip = el("button", "mini-chip", batch?.publicTitle || id);
      chip.type = "button";
      chip.addEventListener("click", () => selectById(id, { focus: true, scroll: true }));
      wrap.append(chip);
    }
    section.append(wrap);
    body.append(section);
  }
}

function renderMilestoneDetail(body, milestone) {
  const section = el("div", "detail-section");
  section.append(el("h4", null, "記録"));
  section.append(el("p", null, milestone.detail));
  body.append(section);
}

function renderGateDetail(body) {
  const section = el("div", "detail-section");
  section.append(el("h4", null, "状態"));
  section.append(el("p", null, "本番は未変更。B-092 の本番配備は、ユーザーの明示 OK 待ちです。"));
  const button = el("button", "cta ghost", "B-092 の計画を見る");
  button.type = "button";
  button.addEventListener("click", () => selectById("B-092", { focus: true, scroll: true }));
  section.append(button);
  body.append(section);
}

function renderNowDetail(body) {
  const open = state.data.batches.filter((b) => b.status !== "closed");
  const section = el("div", "detail-section");
  section.append(el("h4", null, "いま開いているもの"));
  const wrap = el("div", "chip-list");
  for (const batch of open) {
    const chip = el("button", "mini-chip", `${batch.statusLabel}: ${batch.publicTitle || batch.title}`);
    chip.type = "button";
    chip.addEventListener("click", () => selectById(batch.id, { focus: true, scroll: true }));
    wrap.append(chip);
  }
  section.append(wrap);
  body.append(section);
}

function renderRegionDetail(body, region) {
  const batches = state.data.batches.filter((batch) => batch.region === region.id);
  const modules = state.data.modules.filter((module) => module.region === region.id);
  const open = batches.filter((batch) => batch.status !== "closed").length;
  const evidence = batches.reduce((sum, batch) => sum + (batch.evidenceRuns || 0), 0);
  const stats = el("dl", "detail-stats");
  stats.append(
    stat("計画書", String(batches.length)),
    stat("未クローズ", String(open)),
    stat("モジュール", String(modules.length)),
    stat("証拠", String(evidence)),
  );
  body.append(stats);

  if (modules.length) {
    const section = el("div", "detail-section");
    section.append(el("h4", null, "モジュール"));
    const wrap = el("div", "chip-list");
    for (const module of modules) {
      const chip = el("button", "mini-chip", module.label);
      chip.type = "button";
      chip.addEventListener("click", () => selectById(module.id, { scroll: true }));
      wrap.append(chip);
    }
    section.append(wrap);
    body.append(section);
  }

  if (batches.length) {
    const section = el("div", "detail-section");
    section.append(el("h4", null, "この星域の計画"));
    const wrap = el("div", "chip-list");
    const sorted = batches
      .slice()
      .sort((a, b) => {
        const orderA = STATUS[a.status]?.order ?? 99;
        const orderB = STATUS[b.status]?.order ?? 99;
        if (orderA !== orderB) return orderA - orderB;
        return String(b.date || "").localeCompare(String(a.date || ""));
      });
    for (const batch of sorted.slice(0, 24)) {
      const chip = el("button", "mini-chip", batch.publicTitle || batch.title);
      chip.type = "button";
      chip.addEventListener("click", () => selectById(batch.id, { scroll: true }));
      wrap.append(chip);
    }
    if (sorted.length > 24) wrap.append(el("span", "mini-chip", `ほか ${sorted.length - 24} 件`));
    section.append(wrap);
    body.append(section);
  }
}

function renderPastPlanDetail(body, plan) {
  if (state.data.mode !== "local") {
    body.append(el("p", "detail-summary", "公開版では題名を出していません。ローカル版で題名と日付が見られます。"));
    return;
  }
  const section = el("div", "detail-section");
  section.append(el("h4", null, "設計メモ"));
  section.append(el("p", null, plan.title || ""));
  section.append(el("p", null, `${formatDate(plan.date)} / ${plan.lines || 0} 行`));
  body.append(section);
}

function devInfo(batch) {
  const details = el("details");
  details.append(el("summary", null, "開発情報"));
  const list = el("ul", "dev-list");
  list.append(devRow("ID", batch.id));
  if (state.data.mode === "local") list.append(devRow("状態の原文", batch.statusRaw || "—"));
  list.append(devRow("計画書", `${batch.docLines || 0} 行`));
  list.append(devRow("関連モジュール", batch.modules.join(", ") || "未分類"));
  list.append(devRow("関連シナリオ", batch.scenarios.join(", ") || "なし"));
  if (state.data.mode === "local" && batch.docPath) list.append(devRow("計画書パス", batch.docPath));
  details.append(list);
  return details;
}

function localBatchInfo(batch) {
  const details = el("details");
  details.append(el("summary", null, "計画と結果（ローカル）"));
  if (batch.goal) {
    details.append(el("h4", null, "ゴール"));
    details.append(el("p", null, firstParagraph(batch.goal, 700)));
  }
  if (batch.result) {
    details.append(el("h4", null, "結果"));
    details.append(el("p", null, firstParagraph(batch.result, 900)));
  }
  const shots = collectShots(batch);
  if (shots.length) {
    details.append(el("h4", null, "スクショ"));
    const ul = el("ul", "shot-list");
    for (const shot of shots.slice(0, 24)) ul.append(el("li", null, `${shot.scenario}: ${shot.file}`));
    if (shots.length > 24) ul.append(el("li", null, `ほか ${shots.length - 24} 枚`));
    details.append(ul);
  }
  if (state.data.source?.evidenceRoot) {
    details.append(el("p", null, `証拠: ${state.data.source.evidenceRoot}`));
  }
  return details;
}

function collectShots(batch) {
  const out = [];
  for (const run of state.data.runs) {
    if (!batch.scenarios.includes(run.scenario)) continue;
    for (const file of run.shots || []) out.push({ scenario: run.scenario, file });
  }
  return out;
}

function devRow(label, value) {
  const row = el("li");
  row.append(el("span", null, label), el("code", null, value));
  return row;
}

// ---------------------------------------------------------------------------
// URL / intro
// ---------------------------------------------------------------------------

function updateUrl() {
  const params = new URLSearchParams();
  if (state.view !== "map") params.set("view", state.view);
  if (state.selected) {
    const item = state.selected;
    if (item.kind === "batch") params.set("batch", item.ref.id);
    else if (item.kind === "module") params.set("module", item.ref.id);
    else if (item.kind === "scenario") params.set("scenario", item.ref.id);
    else if (item.kind === "milestone") params.set("milestone", item.ref.id);
    else if (item.kind === "gate") params.set("batch", "B-092");
    else if (item.kind === "now") params.set("now", "1");
    else if (item.kind === "region") params.set("regionFocus", item.ref.id);
  }
  if (state.query) params.set("q", state.query);
  if (state.status.size) params.set("status", [...state.status].join(","));
  if (state.region.size) params.set("region", [...state.region].join(","));
  if (new URLSearchParams(location.search).get("roadmapMobile") === "1") params.set("roadmapMobile", "1");
  if (state.roadmapMonth) params.set("month", state.roadmapMonth);
  if (state.timeFrom > 0) params.set("from", String(Math.round(state.timeFrom)));
  if (state.timeTo < 100) params.set("to", String(Math.round(state.timeTo)));
  const query = params.toString();
  const path = location.pathname === "/progress" ? "/progress/" : location.pathname;
  const url = `${path}${query ? `?${query}` : ""}`;
  history.replaceState(null, "", url);
}

function applyUrlState() {
  const params = new URLSearchParams(location.search);
  const view = params.get("view");
  if (["list", "tests", "time"].includes(view)) setView(view, { updateUrl: false });
  const status = params.get("status");
  if (status) {
    for (const key of status.split(",").filter(Boolean)) {
      if (!STATUS[key]) continue;
      state.status.add(key);
      const chip = document.querySelector(`.filter-chip[data-status="${key}"]`);
      chip?.classList.add("is-on");
    }
  }
  const region = params.get("region");
  if (region) {
    for (const key of region.split(",").filter(Boolean)) {
      state.region.add(key);
      const chip = document.querySelector(`.filter-chip[data-region="${key}"]`);
      chip?.classList.add("is-on");
    }
  }
  const q = params.get("q");
  if (q) {
    state.query = q.toLowerCase();
    $("#searchInput").value = q;
  }
  const from = Number(params.get("from"));
  const to = Number(params.get("to"));
  if (Number.isFinite(from) && params.has("from")) state.timeFrom = clamp(from, 0, 100);
  if (Number.isFinite(to) && params.has("to")) state.timeTo = clamp(to, 0, 100);
  const month = params.get("month");
  if (month) {
    state.roadmapMonth = month;
    if (!params.has("from") && !params.has("to")) {
      const range = monthRange(month);
      state.timeFrom = range.from;
      state.timeTo = range.to;
    }
  }
  $("#timeFrom").value = String(Math.round(state.timeFrom));
  $("#timeTo").value = String(Math.round(state.timeTo));
  const id =
    params.get("batch") ||
    (params.get("module") ? params.get("module") : null) ||
    (params.get("scenario") ? `scenario:${params.get("scenario")}` : null) ||
    (params.get("milestone") ? params.get("milestone") : null) ||
    (params.get("regionFocus") ? `region:${params.get("regionFocus")}` : null) ||
    (params.get("now") ? "now" : null);
  if (id) selectById(id, { updateUrlFlag: false });
  applyFilters({ syncUrl: false });
}

function shouldPlayIntro(data) {
  if (data.mode !== "public") return false;
  if (REDUCED.matches) return false;
  if (new URLSearchParams(location.search).get("intro") === "1") return true;
  try {
    return localStorage.getItem(INTRO_KEY) !== "1";
  } catch {
    return false;
  }
}

function playIntro() {
  if (state.introPlaying) return;
  const data = state.data;
  if (!data || !state.scene) {
    finishIntro();
    return;
  }
  state.introPlaying = true;
  $("#intro").hidden = false;
  const token = ++introToken;
  const done = () => {
    finishIntro();
  };
  state.scene.playIntro({ onDone: done });
  // A background tab may suspend requestAnimationFrame. Do not leave the
  // overlay covering the page forever.
  window.setTimeout(() => {
    if (state.introPlaying && token === introToken) skipIntro();
  }, 4600);
}

function skipIntro() {
  state.scene?.skipIntro();
  finishIntro();
}

function finishIntro() {
  state.introPlaying = false;
  $("#intro").hidden = true;
  try {
    localStorage.setItem(INTRO_KEY, "1");
  } catch {
    // ignore
  }
  const url = new URL(location.href);
  if (url.searchParams.has("intro")) {
    url.searchParams.delete("intro");
    const search = url.searchParams.toString();
    history.replaceState(null, "", `${url.pathname}${search ? `?${search}` : ""}`);
  }
}

// ---------------------------------------------------------------------------
// 3D scene
// ---------------------------------------------------------------------------

function createScene(data) {
  const stage = $("#stage");
  const canvas = $("#starCanvas");
  const labelLayer = $("#labels");
  let renderer;
  try {
    renderer = new THREE.WebGLRenderer({
      canvas,
      antialias: true,
      alpha: false,
      powerPreference: "high-performance",
    });
  } catch (error) {
    showFallback(data, error);
    return null;
  }

  const scene = new THREE.Scene();
  scene.background = new THREE.Color("#050818");
  scene.fog = new THREE.FogExp2("#050818", 0.0017);
  const camera = new THREE.PerspectiveCamera(45, 1, 0.1, 1200);
  camera.position.set(0, 34, 190);
  const controls = new OrbitControls(camera, canvas);
  controls.target.set(0, 0, 0);
  controls.enableDamping = !REDUCED.matches;
  controls.dampingFactor = 0.07;
  controls.minDistance = 45;
  controls.maxDistance = 340;
  controls.minPolarAngle = Math.PI * 0.08;
  controls.maxPolarAngle = Math.PI * 0.88;
  controls.enablePan = true;
  controls.screenSpacePanning = true;
  controls.rotateSpeed = 0.55;
  controls.zoomSpeed = 0.8;
  controls.update();

  const starData = buildStarData(data);
  const groups = buildPointGroups(starData.stars);
  for (const group of groups) scene.add(group.points);
  const lines = buildLines(data);
  scene.add(lines.weak, lines.strong);
  const nebula = buildNebula(data);
  for (const sprite of nebula) scene.add(sprite);
  const halo = buildHalos(starData.stars);
  for (const sprite of halo) scene.add(sprite);
  const pulsar = buildPulsar(data.now, starData);
  scene.add(pulsar.sprite);

  const labels = createLabelLayer(labelLayer, starData);
  const highlight = { group: null, sprite: null };
  let selected = null;
  let cameraAnim = null;
  let introAnim = null;
  let needsResize = true;
  let lastFrame = 0;
  let hovered = null;
  let initialFit = true;

  function homePosition() {
    const aspect = Math.max(0.55, camera.aspect || 1);
    const distance = Math.min(330, Math.max(190, 190 * (1.12 / aspect)));
    return new THREE.Vector3(0, distance * 0.18, distance);
  }

  function resize() {
    const width = Math.max(1, stage.clientWidth);
    const height = Math.max(1, stage.clientHeight);
    if (width === 0 || height === 0) return;
    camera.aspect = width / height;
    camera.updateProjectionMatrix();
    if (initialFit) {
      camera.position.copy(homePosition());
      controls.target.set(0, 0, 0);
      controls.update();
      initialFit = false;
    }
    const pixelRatio = Math.min(window.devicePixelRatio || 1, NARROW.matches ? 1.25 : 2);
    renderer.setPixelRatio(pixelRatio);
    renderer.setSize(width, height, false);
    for (const group of groups) {
      group.points.material.uniforms.uPixelRatio.value = pixelRatio;
    }
    needsResize = false;
    updateLabels();
  }

  function updateAlphas() {
    const related = relatedIds(selected);
    for (const group of groups) {
      const alpha = group.points.geometry.getAttribute("alpha");
      for (let i = 0; i < group.stars.length; i += 1) {
        const star = group.stars[i];
        let value = star.era === "past" ? 0.55 : 1.0;
        if (star.kind === "pastPlan") value = 0.32;
        if (!matchesStar(star)) value = 0.045;
        else if (selected && !related.has(star.id) && star.kind !== "pastPlan") value = 0.16;
        if (hovered && hovered.id === star.id) value = 1;
        alpha.array[i] = value;
      }
      alpha.needsUpdate = true;
    }
    lines.weak.material.opacity = hasActiveFilter() || selected ? 0.08 : 0.18;
    lines.strong.material.opacity = hasActiveFilter() ? 0.28 : 0.55;
    updateLabels();
  }

  function updateLabels() {
    if (!labels) return;
    const width = stage.clientWidth;
    const height = stage.clientHeight;
    if (!width || !height) return;
    const distance = camera.position.distanceTo(controls.target);
    const projected = [];
    for (const star of starData.all) {
      const screen = project(star, width, height);
      star._screen = screen;
      if (!screen) continue;
      if (!star.label) continue;
      if (!matchesStar(star) && !(selected && selected.id === star.id) && !(hovered && hovered.id === star.id)) continue;
      const tier = star.labelTier ?? 2;
      const force = (selected && selected.id === star.id) || (hovered && hovered.id === star.id);
      if (!force) {
        if (tier === 1 && distance > 170) continue;
        if (tier === 2 && distance > 120) continue;
        if (tier === 3 && distance > 90) continue;
        if (tier === 4) continue;
      }
      projected.push({ star, x: screen.x, y: screen.y, priority: force ? 1000 : star.priority ?? 10 });
    }
    projected.sort((a, b) => b.priority - a.priority);
    const placed = [];
    const max = NARROW.matches ? 18 : 60;
    const offsets = [
      [0, 0],
      [0, -24],
      [0, 24],
      [0, -48],
      [0, 48],
      [0, -72],
      [0, 72],
    ];
    for (const item of projected) {
      if (placed.length >= max) break;
      const text = item.star.label;
      const w = Math.min(240, Math.max(40, text.length * 7 + 18));
      const h = 22;
      let chosen = null;
      for (const [dx, dy] of offsets) {
        const rect = { x: item.x - w / 2 + dx, y: item.y - h / 2 + dy, w, h };
        if (!placed.some((other) => overlap(other, rect))) {
          chosen = { rect, dx, dy };
          break;
        }
      }
      if (!chosen) continue;
      placed.push(chosen.rect);
      labels.assign(item.star, item.x + chosen.dx, item.y + chosen.dy, item.star.id === selected?.id);
    }
    labels.clearFrom(placed.length);
  }

  function project(star, width, height) {
    return projectPoint(star.position, width, height);
  }

  function projectPoint(position, width, height) {
    const v = new THREE.Vector3(position[0], position[1], position[2]).project(camera);
    if (v.z < -1 || v.z > 1) return null;
    return { x: (v.x * 0.5 + 0.5) * width, y: (-v.y * 0.5 + 0.5) * height, z: v.z };
  }

  function setSelected(item) {
    selected = item;
    updateHighlight(item);
    updateAlphas();
  }

  function updateHighlight(item) {
    if (highlight.group) {
      scene.remove(highlight.group);
      highlight.group.geometry.dispose();
      highlight.group.material.dispose();
      highlight.group = null;
    }
    if (highlight.sprite) {
      scene.remove(highlight.sprite);
      highlight.sprite.material.map?.dispose();
      highlight.sprite.material.dispose();
      highlight.sprite = null;
    }
    if (!item) return;
    const pos = item.position;
    const ring = makeRingSprite(1.2, "#ffffff", 0.9);
    ring.position.set(pos[0], pos[1], pos[2]);
    scene.add(ring);
    highlight.sprite = ring;

    const positions = [];
    const colors = [];
    const add = (a, b, color) => {
      positions.push(a[0], a[1], a[2], b[0], b[1], b[2]);
      const c = new THREE.Color(color);
      colors.push(c.r, c.g, c.b, c.r, c.g, c.b);
    };
    if (item.kind === "batch") {
      for (const moduleId of item.ref.modules) {
        const module = state.moduleById.get(moduleId);
        if (module) add(item.position, module.position, "#ffffff");
      }
      for (const scenarioId of item.ref.scenarios) {
        const scenario = state.scenarioById.get(scenarioId);
        if (scenario) add(item.position, scenario.position, "#6fffb0");
      }
    } else if (item.kind === "module") {
      for (const batch of state.data.batches.filter((b) => b.modules.includes(item.ref.id))) {
        add(item.position, batch.position, batch.color);
      }
    } else if (item.kind === "scenario") {
      for (const batchId of item.ref.batches) {
        const batch = state.batchById.get(batchId);
        if (batch) add(item.position, batch.position, "#6fffb0");
      }
    } else if (item.kind === "gate") {
      add(item.position, data.now.position, "#ff9a3c");
    } else if (item.kind === "milestone") {
      const index = data.milestones.findIndex((m) => m.id === item.id);
      for (const offset of [-1, 1]) {
        const other = data.milestones[index + offset];
        if (other) add(item.position, other.position, "#ffcf8a");
      }
    }
    if (!positions.length) return;
    const geometry = new THREE.BufferGeometry();
    geometry.setAttribute("position", new THREE.Float32BufferAttribute(positions, 3));
    geometry.setAttribute("color", new THREE.Float32BufferAttribute(colors, 3));
    const material = new THREE.LineBasicMaterial({
      vertexColors: true,
      transparent: true,
      opacity: 0.9,
      blending: THREE.AdditiveBlending,
      depthWrite: false,
    });
    const group = new THREE.LineSegments(geometry, material);
    scene.add(group);
    highlight.group = group;
  }

  function focusOn(item) {
    if (!item) return;
    const target = new THREE.Vector3(item.position[0], item.position[1], item.position[2]);
    const offset = new THREE.Vector3(0, 14, 42);
    if (item.kind === "module") offset.set(0, 18, 52);
    if (item.kind === "milestone") offset.set(0, 18, 52);
    if (item.kind === "now") offset.set(0, 26, 78);
    const destination = target.clone().add(offset);
    animateCamera(destination, target, 620);
  }

  function resetCamera() {
    animateCamera(homePosition(), new THREE.Vector3(0, 0, 0), 620);
  }

  function zoomBy(factor) {
    const offset = camera.position.clone().sub(controls.target);
    offset.multiplyScalar(factor);
    const distance = offset.length();
    if (distance < controls.minDistance || distance > controls.maxDistance) return;
    camera.position.copy(controls.target).add(offset);
    controls.update();
  }

  function animateCamera(position, target, duration) {
    if (REDUCED.matches || duration <= 0) {
      camera.position.copy(position);
      controls.target.copy(target);
      controls.update();
      return;
    }
    cameraAnim = {
      start: performance.now(),
      duration,
      fromPos: camera.position.clone(),
      fromTarget: controls.target.clone(),
      toPos: position.clone(),
      toTarget: target.clone(),
    };
  }

  function playIntro({ onDone }) {
    if (REDUCED.matches) {
      onDone?.();
      return;
    }
    const milestones = data.milestones;
    const first = milestones[0]?.position || [-38, 0, -155];
    const mid = milestones[Math.floor(milestones.length / 2)]?.position || [-20, 10, -80];
    const last = milestones[milestones.length - 1]?.position || [-8, 0, -20];
    const now = data.now.position;
    const startPos = new THREE.Vector3(first[0], first[1] + 16, first[2] + 42);
    const midPos = new THREE.Vector3(mid[0], mid[1] + 16, mid[2] + 44);
    const lastPos = new THREE.Vector3(last[0], last[1] + 18, last[2] + 48);
    const nowPos = new THREE.Vector3(now[0], now[1] + 20, now[2] + 56);
    const endPos = homePosition();
    const curve = new THREE.CatmullRomCurve3([startPos, midPos, lastPos, nowPos, endPos]);
    const targetCurve = new THREE.CatmullRomCurve3([
      new THREE.Vector3(first[0], first[1], first[2]),
      new THREE.Vector3(mid[0], mid[1], mid[2]),
      new THREE.Vector3(last[0], last[1], last[2]),
      new THREE.Vector3(now[0], now[1], now[2]),
      new THREE.Vector3(0, 0, 0),
    ]);
    controls.enabled = false;
    introAnim = {
      start: performance.now(),
      duration: 2800,
      curve,
      targetCurve,
      onDone,
    };
  }

  function skipIntro() {
    if (!introAnim) return;
    const anim = introAnim;
    introAnim = null;
    controls.enabled = true;
    camera.position.copy(homePosition());
    controls.target.set(0, 0, 0);
    controls.update();
    anim.onDone?.();
  }

  function animate(time) {
    requestAnimationFrame(animate);
    if (document.hidden || state.view !== "map") return;
    if (NARROW.matches && time - lastFrame < 32) return;
    lastFrame = time;

    if (cameraAnim) {
      const t = clamp((time - cameraAnim.start) / cameraAnim.duration, 0, 1);
      const e = easeInOutCubic(t);
      camera.position.lerpVectors(cameraAnim.fromPos, cameraAnim.toPos, e);
      controls.target.lerpVectors(cameraAnim.fromTarget, cameraAnim.toTarget, e);
      if (t >= 1) cameraAnim = null;
    }
    if (introAnim) {
      const t = clamp((time - introAnim.start) / introAnim.duration, 0, 1);
      const e = easeInOutCubic(t);
      const pos = introAnim.curve.getPoint(e);
      const target = introAnim.targetCurve.getPoint(e);
      camera.position.copy(pos);
      controls.target.copy(target);
      if (t >= 1) {
        const done = introAnim.onDone;
        introAnim = null;
        controls.enabled = true;
        controls.target.set(0, 0, 0);
        camera.position.copy(homePosition());
        controls.update();
        done?.();
      }
    }
    if (needsResize) resize();
    controls.update();
    updatePulsar(time);
    updateLabels();
    renderer.render(scene, camera);
  }

  function updatePulsar(time) {
    if (REDUCED.matches) return;
    const pulse = 1 + Math.sin(time / 700) * 0.08;
    pulsar.sprite.scale.setScalar(18 * pulse);
    pulsar.sprite.material.opacity = 0.42 + Math.sin(time / 700) * 0.08;
  }

  function handlePointerMove(event) {
    const width = stage.clientWidth;
    const height = stage.clientHeight;
    const rect = stage.getBoundingClientRect();
    if (!width || !height) return;
    const x = event.clientX - rect.left;
    const y = event.clientY - rect.top;
    const star = pick(x, y, 14);
    if (star?.id !== hovered?.id) {
      hovered = star || null;
      canvas.style.cursor = star ? "pointer" : "grab";
      updateAlphas();
    }
  }

  function pick(x, y, radius) {
    let best = null;
    let bestDistance = radius;
    for (const star of starData.all) {
      if (!star._screen) continue;
      if (star.kind === "region") continue;
      if (star.kind === "pastPlan" && !star.label) continue;
      const dx = star._screen.x - x;
      const dy = star._screen.y - y;
      const distance = Math.hypot(dx, dy);
      if (distance < bestDistance) {
        bestDistance = distance;
        best = star;
      }
    }
    return best;
  }

  let down = null;
  canvas.addEventListener("pointerdown", (event) => {
    down = { x: event.clientX, y: event.clientY };
  });
  canvas.addEventListener("pointerup", (event) => {
    if (!down) return;
    const moved = Math.hypot(event.clientX - down.x, event.clientY - down.y);
    down = null;
    if (moved > 6) return;
    const rect = stage.getBoundingClientRect();
    const star = pick(event.clientX - rect.left, event.clientY - rect.top, 18);
    if (star) selectById(star.id);
    else clearSelection();
  });
  canvas.addEventListener("dblclick", (event) => {
    const rect = stage.getBoundingClientRect();
    const star = pick(event.clientX - rect.left, event.clientY - rect.top, 20);
    if (star) selectById(star.id, { focus: true });
  });
  canvas.addEventListener("pointermove", handlePointerMove);
  canvas.addEventListener("pointerleave", () => {
    hovered = null;
    canvas.style.cursor = "grab";
    updateAlphas();
  });
  canvas.addEventListener("webglcontextlost", (event) => {
    event.preventDefault();
    showFallback(data, new Error("WebGL context lost"));
  });

  const observer = new ResizeObserver(() => {
    needsResize = true;
  });
  observer.observe(stage);
  window.addEventListener("resize", () => {
    needsResize = true;
  });
  NARROW.addEventListener?.("change", () => {
    needsResize = true;
  });

  resize();
  updateAlphas();
  renderer.render(scene, camera);
  requestAnimationFrame(animate);

  return {
    resize,
    updateAlphas,
    updateLabels,
    setSelected,
    focusOn,
    resetCamera,
    zoomBy,
    playIntro,
    skipIntro,
  };
}

// ---------------------------------------------------------------------------
// scene data / primitives
// ---------------------------------------------------------------------------

function buildStarData(data) {
  const stars = [];
  const moduleById = new Map(data.modules.map((m) => [m.id, m]));
  const scenarioRegion = new Map();
  for (const batch of data.batches) {
    for (const scenarioId of batch.scenarios) {
      if (!scenarioRegion.has(scenarioId)) scenarioRegion.set(scenarioId, batch.region);
    }
  }

  for (const batch of data.batches) {
    const status = batch.status;
    const meta = STATUS[status] || STATUS.unknown;
    stars.push({
      kind: "batch",
      id: batch.id,
      ref: batch,
      position: batch.position,
      size: batch.size * (batch.era === "current" ? 1.0 : 0.82),
      color: meta.color,
      label: batch.publicTitle || batch.title,
      priority: status !== "closed" ? 120 : batch.era === "current" ? 55 : 20,
      status,
      region: batch.region,
      date: batch.date,
      era: batch.era,
      labelTier: status !== "closed" ? 0 : batch.era === "current" ? 1 : 3,
    });
  }

  for (const module of data.modules) {
    stars.push({
      kind: "module",
      id: module.id,
      ref: module,
      position: module.position,
      size: Math.min(1.6, module.size * 1.55),
      color: module.color,
      label: module.label,
      priority: 100,
      status: module.status,
      region: module.region,
      date: null,
      era: "current",
      labelTier: 1,
    });
  }

  for (const milestone of data.milestones) {
    stars.push({
      kind: "milestone",
      id: milestone.id,
      ref: milestone,
      position: milestone.position,
      size: 1.35,
      color: "#ffcf8a",
      label: milestone.id,
      priority: 110,
      status: "closed",
      region: "foundation",
      date: milestone.date,
      era: "past",
      labelTier: milestone.id === "S0" || milestone.id === "S10" ? 0 : 1,
    });
  }

  for (const scenario of data.scenarios) {
    stars.push({
      kind: "scenario",
      id: `scenario:${scenario.id}`,
      ref: scenario,
      position: scenario.position,
      size: scenario.size * 1.05,
      color: scenario.color,
      label: scenario.id,
      priority: 45,
      status: "scenario",
      region: scenarioRegion.get(scenario.id) || "server",
      date: null,
      era: "current",
      labelTier: 2,
    });
  }

  for (const plan of data.pastPlans) {
    stars.push({
      kind: "pastPlan",
      id: plan.id,
      ref: plan,
      position: plan.position,
      size: plan.size,
      color: plan.color,
      label: data.mode === "local" ? plan.title || "" : "",
      priority: 5,
      status: "closed",
      region: "foundation",
      date: plan.date,
      era: "past",
      labelTier: 4,
    });
  }

  stars.push({
    kind: "now",
    id: "now",
    ref: data.now,
    position: data.now.position,
    size: 1.8,
    color: "#e8ecff",
    label: "いま",
    priority: 130,
    status: "closed",
    region: "server",
    date: null,
    era: "current",
    labelTier: 0,
  });

  stars.push({
    kind: "gate",
    id: "gate",
    ref: data.gate,
    position: data.gate.position,
    size: 1.45,
    color: data.gate.color,
    label: "公開への扉",
    priority: 125,
    status: "prod",
    region: "server",
    date: null,
    era: "current",
    labelTier: 0,
  });

  const regionLabels = data.regions.map((region) => {
    const foundation = region.id === "foundation";
    return {
      kind: "region",
      id: `region:${region.id}`,
      ref: region,
      position: [
        region.center[0] + (foundation ? -26 : 0),
        region.center[1] + (foundation ? 6 : 18),
        region.center[2],
      ],
    size: 0,
    color: region.color,
    label: region.name,
    priority: 70,
      status: "closed",
      region: region.id,
      date: null,
      era: "current",
      labelTier: 0,
    };
  });

  return { stars, all: [...stars, ...regionLabels], regionLabels };
}

function buildPointGroups(stars) {
  const groups = new Map();
  for (const star of stars) {
    const key = groupKey(star);
    if (!groups.has(key)) {
      groups.set(key, { key, stars: [], texture: makeShapeTexture(key) });
    }
    groups.get(key).stars.push(star);
  }
  const out = [];
  for (const group of groups.values()) {
    const count = group.stars.length;
    const positions = new Float32Array(count * 3);
    const colors = new Float32Array(count * 3);
    const sizes = new Float32Array(count);
    const alphas = new Float32Array(count);
    for (let i = 0; i < count; i += 1) {
      const star = group.stars[i];
      positions[i * 3] = star.position[0];
      positions[i * 3 + 1] = star.position[1];
      positions[i * 3 + 2] = star.position[2];
      const color = new THREE.Color(star.color);
      colors[i * 3] = color.r;
      colors[i * 3 + 1] = color.g;
      colors[i * 3 + 2] = color.b;
      sizes[i] = star.size;
      alphas[i] = star.era === "past" ? 0.55 : 1;
    }
    const geometry = new THREE.BufferGeometry();
    geometry.setAttribute("position", new THREE.BufferAttribute(positions, 3));
    geometry.setAttribute("color", new THREE.BufferAttribute(colors, 3));
    geometry.setAttribute("size", new THREE.BufferAttribute(sizes, 1));
    geometry.setAttribute("alpha", new THREE.BufferAttribute(alphas, 1));
    const material = new THREE.ShaderMaterial({
      uniforms: {
        uMap: { value: group.texture },
        uPixelRatio: { value: Math.min(window.devicePixelRatio || 1, 2) },
      },
      vertexShader: `
        attribute float size;
        attribute float alpha;
        attribute vec3 color;
        varying vec3 vColor;
        varying float vAlpha;
        uniform float uPixelRatio;
        void main() {
          vColor = color;
          vAlpha = alpha;
          vec4 mv = modelViewMatrix * vec4(position, 1.0);
          gl_PointSize = clamp(size * 18.0 * uPixelRatio * (200.0 / max(1.0, -mv.z)), 1.0, 64.0 * uPixelRatio);
          gl_Position = projectionMatrix * mv;
        }
      `,
      fragmentShader: `
        uniform sampler2D uMap;
        varying vec3 vColor;
        varying float vAlpha;
        void main() {
          vec4 tex = texture2D(uMap, gl_PointCoord);
          float a = tex.a * vAlpha;
          if (a < 0.02) discard;
          gl_FragColor = vec4(vColor, a);
        }
      `,
      transparent: true,
      depthWrite: false,
      blending: THREE.AdditiveBlending,
    });
    const points = new THREE.Points(geometry, material);
    out.push({ key: group.key, stars: group.stars, points, texture: group.texture });
  }
  return out;
}

function groupKey(star) {
  if (star.kind === "scenario") return "scenario";
  if (star.kind === "pastPlan") return "small";
  if (star.kind === "gate" || star.kind === "now") return "circle";
  return star.status || "unknown";
}

function makeShapeTexture(key) {
  const size = 128;
  const canvas = document.createElement("canvas");
  canvas.width = size;
  canvas.height = size;
  const ctx = canvas.getContext("2d");
  const cx = size / 2;
  const cy = size / 2;
  const glow = ctx.createRadialGradient(cx, cy, 2, cx, cy, 58);
  glow.addColorStop(0, "rgba(255,255,255,0.95)");
  glow.addColorStop(0.25, "rgba(255,255,255,0.55)");
  glow.addColorStop(0.6, "rgba(255,255,255,0.12)");
  glow.addColorStop(1, "rgba(255,255,255,0)");
  ctx.fillStyle = glow;
  ctx.fillRect(0, 0, size, size);
  ctx.strokeStyle = "rgba(255,255,255,0.95)";
  ctx.fillStyle = "rgba(255,255,255,0.95)";
  ctx.lineWidth = 8;
  ctx.lineJoin = "round";
  if (key === "closed" || key === "circle" || key === "small") {
    ctx.beginPath();
    ctx.arc(cx, cy, key === "small" ? 18 : 30, 0, Math.PI * 2);
    ctx.fill();
  } else if (key === "verified" || key === "scenario") {
    ctx.beginPath();
    ctx.moveTo(cx, 24);
    ctx.lineTo(104, cy);
    ctx.lineTo(cx, 104);
    ctx.lineTo(24, cy);
    ctx.closePath();
    if (key === "scenario") ctx.stroke();
    else ctx.fill();
  } else if (key === "visual") {
    ctx.beginPath();
    ctx.moveTo(cx, 20);
    ctx.lineTo(106, 102);
    ctx.lineTo(22, 102);
    ctx.closePath();
    ctx.fill();
  } else if (key === "prod") {
    ctx.beginPath();
    for (let i = 0; i < 6; i += 1) {
      const a = (Math.PI / 3) * i - Math.PI / 2;
      const x = cx + Math.cos(a) * 34;
      const y = cy + Math.sin(a) * 34;
      if (i === 0) ctx.moveTo(x, y);
      else ctx.lineTo(x, y);
    }
    ctx.closePath();
    ctx.stroke();
    ctx.beginPath();
    ctx.arc(cx, cy, 10, 0, Math.PI * 2);
    ctx.fill();
  } else if (key === "planned") {
    ctx.beginPath();
    ctx.arc(cx, cy, 30, 0, Math.PI * 2);
    ctx.stroke();
  } else if (key === "review") {
    ctx.beginPath();
    ctx.moveTo(cx, 20);
    ctx.lineTo(104, 64);
    ctx.lineTo(cx, 108);
    ctx.lineTo(24, 64);
    ctx.closePath();
    ctx.stroke();
  } else if (key === "inProgress") {
    ctx.beginPath();
    ctx.arc(cx, cy, 30, 0, Math.PI * 2);
    ctx.stroke();
    ctx.beginPath();
    ctx.arc(cx, cy, 12, 0, Math.PI * 2);
    ctx.fill();
  } else {
    ctx.beginPath();
    ctx.arc(cx, cy, 20, 0, Math.PI * 2);
    ctx.fill();
  }
  const texture = new THREE.CanvasTexture(canvas);
  texture.colorSpace = THREE.SRGBColorSpace;
  texture.minFilter = THREE.LinearFilter;
  texture.magFilter = THREE.LinearFilter;
  texture.needsUpdate = true;
  return texture;
}

function buildLines(data) {
  const weakPositions = [];
  const weakColors = [];
  const strongPositions = [];
  const strongColors = [];
  const add = (arr, colors, a, b, color) => {
    arr.push(a[0], a[1], a[2], b[0], b[1], b[2]);
    const c = new THREE.Color(color);
    colors.push(c.r, c.g, c.b, c.r, c.g, c.b);
  };
  const moduleById = new Map(data.modules.map((m) => [m.id, m]));
  for (const batch of data.batches) {
    if (batch.era !== "current") continue;
    const module = moduleById.get(batch.modules[0]);
    if (module) add(weakPositions, weakColors, module.position, batch.position, batch.color);
  }
  for (const region of data.regions) {
    const modules = data.modules.filter((module) => module.region === region.id);
    for (let i = 0; i < modules.length; i += 1) {
      const next = modules[(i + 1) % modules.length];
      add(weakPositions, weakColors, modules[i].position, next.position, region.color);
    }
  }
  for (let i = 0; i < data.milestones.length - 1; i += 1) {
    add(strongPositions, strongColors, data.milestones[i].position, data.milestones[i + 1].position, "#ffcf8a");
  }
  const last = data.milestones[data.milestones.length - 1];
  if (last) add(strongPositions, strongColors, last.position, data.now.position, "#62d9ff");
  add(strongPositions, strongColors, data.now.position, data.gate.position, "#ff9a3c");

  const make = (positions, colors, opacity) => {
    const geometry = new THREE.BufferGeometry();
    geometry.setAttribute("position", new THREE.Float32BufferAttribute(positions, 3));
    geometry.setAttribute("color", new THREE.Float32BufferAttribute(colors, 3));
    const material = new THREE.LineBasicMaterial({
      vertexColors: true,
      transparent: true,
      opacity,
      blending: THREE.AdditiveBlending,
      depthWrite: false,
    });
    return new THREE.LineSegments(geometry, material);
  };
  return {
    weak: make(weakPositions, weakColors, 0.18),
    strong: make(strongPositions, strongColors, 0.55),
  };
}

function buildNebula(data) {
  const out = [];
  const texture = makeGlowTexture();
  for (const region of data.regions) {
    const material = new THREE.SpriteMaterial({
      map: texture,
      color: new THREE.Color(region.color),
      transparent: true,
      opacity: 0.11,
      blending: THREE.AdditiveBlending,
      depthWrite: false,
    });
    const sprite = new THREE.Sprite(material);
    sprite.position.set(region.center[0], region.center[1], region.center[2]);
    sprite.scale.set(92, 92, 1);
    out.push(sprite);
  }
  const pastColors = ["#ffb86b", "#a78bfa", "#d6b36a", "#7c6bd6"];
  const pastZ = [-145, -112, -78, -44];
  for (let i = 0; i < pastZ.length; i += 1) {
    const material = new THREE.SpriteMaterial({
      map: texture,
      color: new THREE.Color(pastColors[i]),
      transparent: true,
      opacity: 0.08,
      blending: THREE.AdditiveBlending,
      depthWrite: false,
    });
    const sprite = new THREE.Sprite(material);
    sprite.position.set(-24 + i * 5, 6 + i * 2, pastZ[i]);
    sprite.scale.set(110, 110, 1);
    out.push(sprite);
  }
  return out;
}

function buildHalos(stars) {
  const out = [];
  const texture = makeGlowTexture();
  for (const star of stars) {
    if (!["module", "milestone", "gate", "now"].includes(star.kind)) continue;
    const material = new THREE.SpriteMaterial({
      map: texture,
      color: new THREE.Color(star.color),
      transparent: true,
      opacity: star.kind === "now" ? 0.24 : 0.14,
      blending: THREE.AdditiveBlending,
      depthWrite: false,
    });
    const sprite = new THREE.Sprite(material);
    sprite.position.set(star.position[0], star.position[1], star.position[2]);
    const scale = star.kind === "now" ? 30 : 16 + star.size * 8;
    sprite.scale.set(scale, scale, 1);
    out.push(sprite);
  }
  return out;
}

function buildPulsar(now, starData) {
  const texture = makeRingTexture();
  const material = new THREE.SpriteMaterial({
    map: texture,
    color: new THREE.Color("#e8ecff"),
    transparent: true,
    opacity: 0.46,
    blending: THREE.AdditiveBlending,
    depthWrite: false,
  });
  const sprite = new THREE.Sprite(material);
  sprite.position.set(now.position[0], now.position[1], now.position[2]);
  sprite.scale.set(18, 18, 1);
  return { sprite };
}

function makeGlowTexture() {
  const size = 256;
  const canvas = document.createElement("canvas");
  canvas.width = size;
  canvas.height = size;
  const ctx = canvas.getContext("2d");
  const gradient = ctx.createRadialGradient(size / 2, size / 2, 2, size / 2, size / 2, size / 2);
  gradient.addColorStop(0, "rgba(255,255,255,0.9)");
  gradient.addColorStop(0.25, "rgba(255,255,255,0.28)");
  gradient.addColorStop(0.6, "rgba(255,255,255,0.06)");
  gradient.addColorStop(1, "rgba(255,255,255,0)");
  ctx.fillStyle = gradient;
  ctx.fillRect(0, 0, size, size);
  const texture = new THREE.CanvasTexture(canvas);
  texture.colorSpace = THREE.SRGBColorSpace;
  texture.minFilter = THREE.LinearFilter;
  texture.magFilter = THREE.LinearFilter;
  return texture;
}

function makeRingTexture() {
  const size = 256;
  const canvas = document.createElement("canvas");
  canvas.width = size;
  canvas.height = size;
  const ctx = canvas.getContext("2d");
  const cx = size / 2;
  const cy = size / 2;
  ctx.strokeStyle = "rgba(255,255,255,0.9)";
  ctx.lineWidth = 3;
  ctx.beginPath();
  ctx.arc(cx, cy, 72, 0, Math.PI * 2);
  ctx.stroke();
  ctx.strokeStyle = "rgba(255,255,255,0.3)";
  ctx.lineWidth = 14;
  ctx.beginPath();
  ctx.arc(cx, cy, 72, 0, Math.PI * 2);
  ctx.stroke();
  const texture = new THREE.CanvasTexture(canvas);
  texture.colorSpace = THREE.SRGBColorSpace;
  texture.minFilter = THREE.LinearFilter;
  texture.magFilter = THREE.LinearFilter;
  return texture;
}

function makeRingSprite(scale, color, opacity) {
  const material = new THREE.SpriteMaterial({
    map: makeRingTexture(),
    color: new THREE.Color(color),
    transparent: true,
    opacity,
    blending: THREE.AdditiveBlending,
    depthWrite: false,
  });
  const sprite = new THREE.Sprite(material);
  sprite.scale.set(scale * 10, scale * 10, 1);
  return sprite;
}

function createLabelLayer(layer, starData) {
  const pool = [];
  const byId = new Map(starData.all.map((star) => [star.id, star]));
  for (let i = 0; i < 90; i += 1) {
    const node = document.createElement("button");
    node.type = "button";
    node.className = "star-label";
    node.tabIndex = -1;
    node.style.display = "none";
    node.addEventListener("click", (event) => {
      event.stopPropagation();
      const star = byId.get(node.dataset.id);
      if (!star) return;
      if (star.kind === "region") {
        const id = star.region;
        toggleSet(state.region, id);
        const chip = document.querySelector(`.filter-chip[data-region="${id}"]`);
        chip?.classList.toggle("is-on", state.region.has(id));
        applyFilters();
        return;
      }
      selectById(star.id, { focus: false, scroll: true });
    });
    layer.append(node);
    pool.push(node);
  }
  let used = 0;
  return {
    assign(star, x, y, isSelected) {
      if (used >= pool.length) return;
      const node = pool[used];
      used += 1;
      node.style.display = "block";
      node.dataset.id = star.id;
      node.dataset.kind = star.kind;
      node.textContent = star.label;
      node.style.transform = `translate(${x}px, ${y}px) translate(-50%, -50%)`;
      node.classList.toggle("is-selected", Boolean(isSelected));
    },
    clearFrom(count) {
      for (let i = Math.max(0, count); i < pool.length; i += 1) {
        pool[i].style.display = "none";
        pool[i].classList.remove("is-selected");
      }
      used = 0;
    },
  };
}

function showFallback(data, error) {
  console.error(error);
  const canvas = $("#starCanvas");
  const fallback = $("#stageFallback");
  if (!fallback) return;
  canvas.hidden = true;
  fallback.hidden = false;
  clear(fallback);
  const svg = buildFallbackSvg(data);
  fallback.append(svg, el("p", null, "3Dを表示できない環境のため、簡易表示にしています。一覧タブで全項目を読めます。"));
}

function buildFallbackSvg(data) {
  const svgNS = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(svgNS, "svg");
  svg.setAttribute("viewBox", "-120 -120 240 240");
  svg.setAttribute("role", "img");
  svg.setAttribute("aria-label", "Fugu の進捗の簡易星図");
  const lines = document.createElementNS(svgNS, "g");
  lines.setAttribute("stroke", "rgba(200,215,255,0.18)");
  lines.setAttribute("stroke-width", "0.4");
  const moduleById = new Map(data.modules.map((m) => [m.id, m]));
  for (const batch of data.batches) {
    if (batch.era !== "current") continue;
    const module = moduleById.get(batch.modules[0]);
    if (!module) continue;
    const line = document.createElementNS(svgNS, "line");
    line.setAttribute("x1", module.position[0]);
    line.setAttribute("y1", -module.position[1]);
    line.setAttribute("x2", batch.position[0]);
    line.setAttribute("y2", -batch.position[1]);
    lines.append(line);
  }
  svg.append(lines);
  const all = [
    ...data.batches.map((b) => ({ ...b, kind: "batch", color: STATUS[b.status]?.color || "#8f98c0", label: b.publicTitle || b.title })),
    ...data.modules.map((m) => ({ ...m, kind: "module", color: m.color, label: m.label })),
    ...data.milestones.map((m) => ({ ...m, kind: "milestone", color: "#ffcf8a", label: m.id })),
    ...data.scenarios.map((s) => ({ ...s, kind: "scenario", color: s.color, label: s.id })),
  ];
  for (const item of all) {
    const circle = document.createElementNS(svgNS, "circle");
    circle.setAttribute("cx", item.position[0]);
    circle.setAttribute("cy", -item.position[1]);
    circle.setAttribute("r", Math.max(0.5, (item.size || 0.4) * 1.6));
    circle.setAttribute("fill", item.color);
    circle.setAttribute("opacity", item.kind === "batch" && item.era === "past" ? "0.5" : "0.9");
    circle.append(titleNode(item.label));
    svg.append(circle);
  }
  return svg;
}

function titleNode(text) {
  const title = document.createElementNS("http://www.w3.org/2000/svg", "title");
  title.textContent = text;
  return title;
}

// ---------------------------------------------------------------------------
// small helpers
// ---------------------------------------------------------------------------

function el(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text != null) node.textContent = text;
  return node;
}

function clear(node) {
  while (node.firstChild) node.removeChild(node.firstChild);
}

function moduleLabel(id) {
  return state.moduleById.get(id)?.label || id;
}

function formatDate(date) {
  if (!date) return "日付なし";
  const [y, m, d] = String(date).split("-");
  return `${y}.${m}.${d}`;
}

function firstParagraph(text, max = 400) {
  return String(text || "")
    .replace(/\r/g, "")
    .replace(/^#+\s*/gm, "")
    .replace(/\n{3,}/g, "\n\n")
    .trim()
    .slice(0, max);
}

function overlap(a, b) {
  return a.x < b.x + b.w && a.x + a.w > b.x && a.y < b.y + b.h && a.y + a.h > b.y;
}

function clamp(n, min, max) {
  return Math.max(min, Math.min(max, n));
}

function easeInOutCubic(t) {
  return t < 0.5 ? 4 * t * t * t : 1 - (-2 * t + 2) ** 3 / 2;
}

function relatedIds(item) {
  const ids = new Set();
  if (!item) return ids;
  ids.add(item.id);
  if (item.kind === "batch") {
    for (const id of item.ref.modules) ids.add(id);
    for (const id of item.ref.scenarios) ids.add(`scenario:${id}`);
  } else if (item.kind === "module") {
    for (const batch of state.data.batches.filter((b) => b.modules.includes(item.ref.id))) ids.add(batch.id);
    ids.add(`region:${item.ref.region}`);
  } else if (item.kind === "scenario") {
    for (const id of item.ref.batches) ids.add(id);
  } else if (item.kind === "gate") {
    for (const batch of state.data.batches.filter((b) => b.status !== "closed")) ids.add(batch.id);
  } else if (item.kind === "now") {
    for (const batch of state.data.batches.filter((b) => b.status !== "closed")) ids.add(batch.id);
  } else if (item.kind === "milestone") {
    const index = state.data.milestones.findIndex((m) => m.id === item.id);
    for (const offset of [-1, 0, 1]) {
      const other = state.data.milestones[index + offset];
      if (other) ids.add(other.id);
    }
  } else if (item.kind === "region") {
    for (const batch of state.data.batches.filter((b) => b.region === item.ref.id)) ids.add(batch.id);
    for (const module of state.data.modules.filter((m) => m.region === item.ref.id)) ids.add(module.id);
  }
  return ids;
}

function cycleSelection(direction) {
  const visible = state.data.batches.filter(matchesBatch).sort((a, b) => String(a.date || "").localeCompare(String(b.date || "")));
  if (!visible.length) return;
  const current = state.selected?.kind === "batch" ? visible.findIndex((b) => b.id === state.selected.ref.id) : -1;
  const next = (current + direction + visible.length) % visible.length;
  selectById(visible[next].id, { focus: true, scroll: true });
}

function clearSelection() {
  state.selected = null;
  for (const button of document.querySelectorAll("#timeView .roadmap-snode")) {
    button.classList.remove("is-on");
  }
  for (const [emptyId, bodyId] of [
    ["#detailEmpty", "#detailBody"],
    ["#roadmapDetailEmpty", "#roadmapDetailBody"],
  ]) {
    const empty = $(emptyId);
    const body = $(bodyId);
    if (empty) empty.hidden = false;
    if (body) body.hidden = true;
  }
  state.scene?.setSelected(null);
  state.roadmap?.refresh?.(null);
  updateUrl();
}

function openHelp() {
  const dialog = $("#helpDialog");
  if (!dialog) return;
  if (typeof dialog.showModal === "function") dialog.showModal();
  else dialog.setAttribute("open", "open");
}

function showFatal(error) {
  console.error(error);
  const fallback = $("#stageFallback");
  if (fallback) {
    fallback.hidden = false;
    fallback.textContent = "進捗データを読み込めませんでした。ローカルサーバーで /progress/ を開いてください。";
  }
  const l0 = $("#l0");
  if (l0) l0.classList.add("is-error");
}
