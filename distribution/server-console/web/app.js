"use strict";

/* Fugu サーバー運営コンソール (B-282 Phase 1)
   DOM 構築は createElement / textContent / appendChild のみで行う。
   ログ文字列・ユーザー入力は必ず textContent で描画する（XSS 回避）。
   fetch 先は同オリジンの固定パスのみとし、パラメータは encodeURIComponent で付与する。 */

/* ---------------- 状態 ---------------- */
var stateData = null;
var metaData = null;
var actionsCache = [];
var errorsCache = [];
var lastActionResults = {};
var sourcesSet = new Set();
var knownLogIds = new Set();
var currentTab = "overview";
var logsLoadedOnce = false;
var pendingCount = 0;
var currentPanelFp = null;
var selectedErrorFp = null;
var actionBusy = false;
var authExpired = false;
var searchTimer = null;

var filters = {
  level: "",
  source: "",
  q: "",
  errorsOnly: false,
  follow: true
};

/* SSE / ポーリング */
var sse = null;
var sseConnected = false;
var pollTimer = null;
var reconnectTimer = null;
var lastSSEMessageAt = 0;

/* ダイアログ */
var dialogState = { actionId: null, token: null, mode: "result", retryFromPrepare: false };
var dialogReturnFocus = null;
var currentTheme = "dark";

/* DOM 参照（init で束ねる） */
var byId = function (id) { return document.getElementById(id); };
var el = {};
var tabButtons = [];
var levelButtons = [];

/* ---------------- 小さなヘルパー ---------------- */
function createEl(tag, className, text) {
  var node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined && text !== null) node.textContent = String(text);
  return node;
}

function clearNode(node) {
  while (node && node.firstChild) node.removeChild(node.firstChild);
}

function isBlank(v) {
  return v === null || v === undefined || v === "";
}

function textOr(v, fallback) {
  return isBlank(v) ? fallback : String(v);
}

function numOr(v, fallback) {
  return (v === null || v === undefined) ? fallback : String(v);
}

function pick(obj, keys) {
  if (!obj || typeof obj !== "object") return null;
  for (var i = 0; i < keys.length; i++) {
    var v = obj[keys[i]];
    if (v !== undefined && v !== null && v !== "") return v;
  }
  return null;
}

function pad2(n) {
  return (n < 10 ? "0" : "") + String(n);
}

function fmtTime(v) {
  if (isBlank(v)) return "--";
  var s = String(v);
  if (/^\d{2}:\d{2}:\d{2}$/.test(s)) return s;
  var d = new Date(s);
  if (isNaN(d.getTime())) return s;
  return d.getFullYear() + "-" + pad2(d.getMonth() + 1) + "-" + pad2(d.getDate()) +
    " " + pad2(d.getHours()) + ":" + pad2(d.getMinutes()) + ":" + pad2(d.getSeconds());
}

function fmtLogTime(v) {
  if (isBlank(v)) return "--";
  var s = String(v);
  if (/^\d{2}:\d{2}:\d{2}$/.test(s)) return s;
  var d = new Date(s);
  if (isNaN(d.getTime())) return s.length > 19 ? s.slice(0, 19) : s;
  return pad2(d.getHours()) + ":" + pad2(d.getMinutes()) + ":" + pad2(d.getSeconds());
}

function firstLine(text) {
  var s = textOr(text, "");
  var idx = s.indexOf("\n");
  return idx >= 0 ? s.slice(0, idx) : s;
}

function announce(message, assertive) {
  var region = assertive ? el.liveAlert : el.liveRegion;
  if (!region) return;
  var text = String(message);
  region.textContent = "";
  setTimeout(function () { region.textContent = text; }, 30);
}

function errorMessageOf(err) {
  if (err && err.messageJa) return String(err.messageJa);
  if (err && err.message) return String(err.message);
  return "通信エラーが発生しました";
}

/* ---------------- テーマ（ブラック既定＋ライト切替, B-318） ---------------- */
function loadStoredTheme() {
  try {
    var stored = null;
    if (typeof localStorage !== "undefined" && localStorage) {
      stored = localStorage.getItem("fuguConsoleTheme");
    }
    if (stored === "dark" || stored === "light") return stored;
  } catch (e) { /* 保存値が読めない場合は既定へ */ }
  return "dark";
}

function getCurrentThemeName() {
  try {
    if (document && document.documentElement && document.documentElement.getAttribute) {
      var attr = document.documentElement.getAttribute("data-theme");
      if (attr === "dark" || attr === "light") return attr;
    }
  } catch (e) { /* ignore */ }
  return currentTheme === "light" ? "light" : "dark";
}

function applyTheme(theme, persist) {
  var next = theme === "light" ? "light" : "dark";
  currentTheme = next;
  try {
    if (document && document.documentElement && document.documentElement.setAttribute) {
      document.documentElement.setAttribute("data-theme", next);
    }
  } catch (e) { /* ignore */ }
  var btn = el.btnTheme || null;
  if (!btn) {
    try { btn = byId("btn-theme"); } catch (e) { btn = null; }
  }
  if (btn) {
    if (next === "dark") {
      btn.textContent = "ライト表示";
      btn.setAttribute("aria-pressed", "false");
      btn.title = "ライトテーマに切替";
    } else {
      btn.textContent = "ダーク表示";
      btn.setAttribute("aria-pressed", "true");
      btn.title = "ブラック基調（ダークテーマ）に切替";
    }
  }
  if (persist) {
    try {
      if (typeof localStorage !== "undefined" && localStorage) {
        localStorage.setItem("fuguConsoleTheme", next);
      }
    } catch (e) { /* 保存できない場合は表示だけ切り替える */ }
  }
  return next;
}

function toggleTheme() {
  var next = getCurrentThemeName() === "light" ? "dark" : "light";
  applyTheme(next, true);
  announce(next === "light" ? "ライトテーマに切替しました。" : "ダークテーマに切替しました。");
  return next;
}

/* ---------------- API ---------------- */
function parseJsonSafe(text) {
  if (!text) return null;
  try {
    return JSON.parse(text);
  } catch (e) {
    return null;
  }
}

function apiRequest(method, path, body) {
  var options = {
    method: method,
    credentials: "same-origin",
    headers: { "Accept": "application/json" }
  };
  if (body !== undefined && body !== null) {
    options.headers["Content-Type"] = "application/json";
    options.body = JSON.stringify(body);
  }
  return fetch(path, options).then(function (res) {
    return res.text().then(function (text) {
      var data = parseJsonSafe(text);
      if (!res.ok || (data && data.ok === false)) {
        var err = new Error((data && data.messageJa) ? data.messageJa : ("HTTP " + res.status));
        err.status = res.status;
        err.errorCode = (data && data.errorCode) ? String(data.errorCode) : null;
        err.messageJa = err.message;
        err.data = data;
        if (res.status === 401) showAuthExpired();
        throw err;
      }
      return data || {};
    });
  });
}

function apiGet(path) {
  return apiRequest("GET", path, null);
}

function apiPost(path, body) {
  return apiRequest("POST", path, body);
}

function showAuthExpired() {
  if (authExpired) return;
  authExpired = true;
  if (el.authBanner) el.authBanner.hidden = false;
  announce("認証切れ。起動コンソールに表示された URL を開き直してください", true);
  stopPolling();
  stopReconnect();
  if (sse) {
    try { sse.close(); } catch (e) { /* ignore */ }
    sse = null;
  }
  sseConnected = false;
  updateSseStatus("off", "SSE: 認証切れ");
}

/* ---------------- 共通部品 ---------------- */
function kvRow(label, value) {
  var row = createEl("div", "kv-row");
  row.appendChild(createEl("span", "kv-label", label));
  row.appendChild(createEl("span", "kv-value", value));
  return row;
}

function formatMsptValue(v) {
  if (isBlank(v)) return "--";
  var s = String(v).trim();
  if (!s) return "--";
  var parts = s.split(" / ");
  var lines = [];
  for (var i = 0; i < parts.length; i++) {
    var line = parts[i].trim();
    if (line) lines.push(line);
  }
  return lines.length ? lines.join("\n") : "--";
}

function msptRow(v) {
  var row = createEl("div", "kv-row mspt-row");
  row.appendChild(createEl("span", "kv-label mspt-label", "MSPT (avg/min/max, ms)"));
  row.appendChild(createEl("span", "kv-value mspt-value", formatMsptValue(v)));
  return row;
}

function makeCard(title) {
  var card = createEl("div", "card");
  card.appendChild(createEl("h3", "card-title", title));
  return card;
}

function levelBadgeClass(level) {
  var lv = String(level || "").toUpperCase();
  if (lv === "ERROR" || lv === "FATAL") return "badge-error";
  if (lv === "WARN" || lv === "WARNING") return "badge-warn";
  if (lv === "INFO") return "badge-info";
  return "badge-gray";
}

function levelBadge(level) {
  var lv = String(level || "?").toUpperCase();
  return createEl("span", "badge " + levelBadgeClass(lv), lv);
}

function severityBadge(severity) {
  /* レベルバッジ（ERROR/WARN）で判別できるため、severity は critical のときだけ出す。 */
  var s = String(severity || "").toLowerCase();
  if (s === "critical") return createEl("span", "badge badge-error", "重大");
  return null;
}

function findAction(actionId) {
  for (var i = 0; i < actionsCache.length; i++) {
    if (actionsCache[i] && actionsCache[i].id === actionId) return actionsCache[i];
  }
  return null;
}

function findActionName(actionId) {
  var found = findAction(actionId);
  return found && found.nameJa ? String(found.nameJa) : String(actionId);
}

function dangerLabel(danger) {
  var d = String(danger || "info").toLowerCase();
  if (d === "danger") return "危険";
  if (d === "warn") return "注意";
  if (d === "info") return "情報";
  return String(danger);
}

function dangerBadgeClass(danger) {
  var d = String(danger || "info").toLowerCase();
  if (d === "danger") return "badge danger-danger";
  if (d === "warn") return "badge danger-warn";
  return "badge danger-info";
}

/* lease / reservation の未知スキーマにも耐える行抽出 */
function leaseLines(obj) {
  if (!obj || typeof obj !== "object") return null;
  var lines = [];
  var owner = pick(obj, ["owner", "ownerName", "holder"]);
  var lid = pick(obj, ["leaseId", "id"]);
  var start = pick(obj, ["startsAt", "startAt", "beginAt", "startedAt"]);
  var end = pick(obj, ["endsAt", "endAt", "endedAt", "finishedAt"]);
  var exp = pick(obj, ["expiresAt", "expireAt", "expiryAt", "expires_at", "expiry"]);
  var purpose = pick(obj, ["purpose", "note"]);
  if (owner !== null) lines.push(["所有者", String(owner)]);
  if (lid !== null) lines.push(["リースID", String(lid)]);
  if (start !== null) lines.push(["開始", fmtTime(start)]);
  if (end !== null) lines.push(["終了", fmtTime(end)]);
  if (exp !== null) lines.push(["期限", fmtTime(exp)]);
  if (purpose !== null) lines.push(["目的", String(purpose)]);
  if (lines.length === 0) {
    var s = "";
    try { s = JSON.stringify(obj); } catch (e) { s = ""; }
    if (s) lines.push(["詳細", s.length > 220 ? s.slice(0, 220) + "…" : s]);
  }
  return lines.length ? lines : null;
}

/* ---------------- メタ・状態 ---------------- */
function applyMeta(meta) {
  if (!meta || typeof meta !== "object") return;
  metaData = meta;
  if (meta.target && typeof meta.target === "object") {
    el.metaTarget.textContent = "対象: " + textOr(meta.target.slot, "--");
    el.metaTarget.title = textOr(meta.target.path, "");
  }
  var ver = meta.version ? String(meta.version).replace(/^v/, "") : "";
  var toolName = textOr(meta.tool, "Fugu Console");
  el.metaVersion.textContent = ver ? (toolName + " v" + ver) : toolName;
  if (meta.startedAt) {
    el.metaVersion.title = "起動時刻: " + fmtTime(meta.startedAt);
  }
  updateOwnerBanner(meta.coordOwner);
}

function updateOwnerBanner(ownerValue) {
  var owner = ownerValue;
  if (owner === undefined && stateData) owner = stateData.coordOwner;
  if (owner === undefined && metaData) owner = metaData.coordOwner;
  el.ownerBanner.hidden = !(owner === null || owner === undefined || owner === "");
}

function fetchMeta() {
  return apiGet("/api/meta").then(function (data) {
    applyMeta(data);
  }).catch(function (err) {
    if (!err || err.status !== 401) {
      announce("メタ情報の取得に失敗しました: " + errorMessageOf(err));
    }
  });
}

function fetchState() {
  return apiGet("/api/state").then(function (data) {
    applyState(data);
  }).catch(function (err) {
    if (!err || err.status !== 401) {
      announce("状態の取得に失敗しました: " + errorMessageOf(err));
    }
  });
}

function renderBanner(errors) {
  if (!errors || typeof errors !== "object" || !errors.banner) {
    el.bannerText.textContent = "エラー情報を取得できませんでした";
    el.bannerTop.textContent = "";
    el.summaryBanner.className = "summary-banner banner-unknown";
    return;
  }
  var b = errors.banner;
  var total = b.totalErrors;
  var nw = b.newErrors;
  var known = b.knownErrors;
  var win = (b.windowMinutes !== null && b.windowMinutes !== undefined) ? b.windowMinutes : 15;

  var hasCritical = false;
  var topList = Array.isArray(errors.top) ? errors.top : [];
  for (var i = 0; i < topList.length; i++) {
    var item = topList[i] || {};
    if (String(item.level || "").toUpperCase() === "FATAL" ||
        String(item.severity || "").toLowerCase() === "critical") {
      hasCritical = true;
      break;
    }
  }

  var cls = "banner-ok";
  if ((nw || 0) > 0) cls = "banner-danger";
  else if ((total || 0) > 0) cls = "banner-warn";
  el.summaryBanner.className = "summary-banner " + cls;

  var txt = "直近 " + win + " 分のエラー: 合計 " + numOr(total, "--") +
    " 件（新規 " + numOr(nw, "--") + " / 既知 " + numOr(known, "--") + "）";
  if (hasCritical) txt += " / 重大エラーあり";
  if (b.lastErrorAt) txt += " / 最終発生: " + fmtTime(b.lastErrorAt);
  el.bannerText.textContent = txt;

  if (b.topError && b.topError.titleJa) {
    el.bannerTop.textContent = "最頻エラー: " + String(b.topError.titleJa) +
      "（" + numOr(b.topError.count, "--") + " 件）";
  } else {
    el.bannerTop.textContent = "";
  }
}

/* ---------------- システムメトリクス表示 ---------------- */
function isFiniteNumberValue(v) {
  if (v === null || v === undefined || v === "") return false;
  return isFinite(Number(v));
}

function formatScaledNumber(n) {
  var num = Number(n);
  if (!isFinite(num)) return "--";
  var abs = Math.abs(num);
  var rounded;
  if (abs >= 100) rounded = Math.round(num);
  else if (abs >= 10) rounded = Math.round(num * 10) / 10;
  else rounded = Math.round(num * 100) / 100;
  return String(rounded);
}

function fmtBytesValue(v) {
  if (!isFiniteNumberValue(v)) return "--";
  var n = Number(v);
  if (n < 0) return "--";
  var units = ["B", "KB", "MB", "GB", "TB", "PB"];
  var idx = 0;
  while (n >= 1024 && idx < units.length - 1) {
    n /= 1024;
    idx++;
  }
  if (idx === 0) return String(Math.round(n)) + " B";
  return formatScaledNumber(n) + " " + units[idx];
}

function fmtRatePerSec(v) {
  if (!isFiniteNumberValue(v)) return "--";
  return fmtBytesValue(v) + "/秒";
}

function fmtCountPerSec(v) {
  if (!isFiniteNumberValue(v)) return "--";
  return formatScaledNumber(Number(v)) + "/秒";
}

function fmtPercentValue(v) {
  if (!isFiniteNumberValue(v)) return "--";
  return formatScaledNumber(Number(v)) + "%";
}

function fmtTempValue(v) {
  if (!isFiniteNumberValue(v)) return "--";
  return String(Math.round(Number(v) * 10) / 10) + "℃";
}

function fmtUptimeSeconds(v) {
  if (!isFiniteNumberValue(v)) return "--";
  var totalMinutes = Math.floor(Number(v) / 60);
  if (totalMinutes < 0) return "--";
  var days = Math.floor(totalMinutes / 1440);
  var hours = Math.floor((totalMinutes % 1440) / 60);
  var mins = totalMinutes % 60;
  if (days > 0) return days + "d " + hours + "h " + mins + "m";
  return hours + "h " + mins + "m";
}

function fmtMbFromBytes(v) {
  if (!isFiniteNumberValue(v)) return "--";
  return formatScaledNumber(Number(v) / 1048576) + " MB";
}

function fmtMbValue(v) {
  if (!isFiniteNumberValue(v)) return "--";
  return formatScaledNumber(Number(v)) + " MB";
}

function clampPercentValue(v) {
  if (!isFiniteNumberValue(v)) return null;
  var n = Number(v);
  if (n < 0) n = 0;
  if (n > 100) n = 100;
  return n;
}

function makeMetricCard(title) {
  var card = makeCard(title);
  card.className = card.className + " metric-card";
  return card;
}

function metricRow(label, value) {
  var row = createEl("div", "metric-row");
  row.appendChild(createEl("span", "metric-label", label));
  row.appendChild(createEl("span", "metric-value", value));
  return row;
}

function makeMetricBar(value, ariaLabel) {
  var pct = clampPercentValue(value);
  var bar = document.createElement("progress");
  var cls = "metric-bar";
  if (pct !== null && pct >= 90) cls += " is-high";
  else if (pct !== null && pct >= 75) cls += " is-warn";
  bar.className = cls;
  bar.setAttribute("max", "100");
  bar.setAttribute("value", String(pct === null ? 0 : pct));
  bar.setAttribute("aria-label", ariaLabel);
  bar.setAttribute("aria-valuemin", "0");
  bar.setAttribute("aria-valuemax", "100");
  if (pct !== null) bar.setAttribute("aria-valuenow", String(pct));
  bar.max = 100;
  bar.value = pct === null ? 0 : pct;
  return bar;
}

function tempsUnavailableText(code) {
  if (code === "LHM_NOT_RUNNING") return "未取得（LibreHardwareMonitor 未起動）";
  if (code === "NO_SENSORS") return "未取得（温度センサーなし）";
  if (code === "LHM_INVALID") return "未取得（LHM 応答不正）";
  return "未取得";
}

/* ---------------- 使用率グラフ（直近 5 分・60 点, B-318） ---------------- */
function clampHistoryMaxPoints(v) {
  var n = Math.floor(Number(v));
  if (!isFinite(n)) return 60;
  if (n < 1) n = 1;
  if (n > 360) n = 360;
  return n;
}

function fmtChartCoord(n) {
  var v = Math.round(Number(n) * 100) / 100;
  if (!isFinite(v)) return "0";
  return String(v);
}

function svgNode(tag, className, attrs, text) {
  var node = document.createElementNS("http://www.w3.org/2000/svg", tag);
  if (className) node.setAttribute("class", className);
  if (attrs) {
    for (var key in attrs) {
      if (Object.prototype.hasOwnProperty.call(attrs, key)) {
        node.setAttribute(key, String(attrs[key]));
      }
    }
  }
  if (text !== undefined && text !== null) node.textContent = String(text);
  return node;
}

function fmtMinutesAgoLabel(msValue) {
  var mins = Number(msValue) / 60000;
  if (!isFinite(mins) || mins < 0) mins = 5;
  var rounded = Math.round(mins * 10) / 10;
  var label = String(rounded);
  if (label.slice(-2) === ".0") label = label.slice(0, -2);
  return label + "分前";
}

function chartPointValue(point, kind) {
  if (!point || typeof point !== "object") return null;
  if (kind === "cpu") return clampPercentValue(point.cpuPercent);
  return clampPercentValue(point.memoryPercent);
}

function buildUsageChartCard(title, kind, points, maxPoints, intervalMs) {
  var left = 38;
  var right = 410;
  var top = 12;
  var bottom = 118;
  var plotWidth = right - left;
  var plotHeight = bottom - top;
  var list = Array.isArray(points) ? points : [];
  maxPoints = clampHistoryMaxPoints(maxPoints);
  if (list.length > maxPoints) list = list.slice(-maxPoints);
  var lineClass = kind === "cpu" ? "chart-line chart-line-cpu" : "chart-line chart-line-mem";
  var areaClass = kind === "cpu" ? "chart-area chart-area-cpu" : "chart-area chart-area-mem";
  var dotClass = kind === "cpu" ? "chart-dot chart-dot-cpu" : "chart-dot chart-dot-mem";

  var coords = [];
  var validValues = [];
  var latestValidIndex = -1;
  var latestValid = null;
  var i;
  var slot;
  var x;
  var y;
  var value;
  for (i = 0; i < list.length; i++) {
    value = chartPointValue(list[i], kind);
    slot = maxPoints - list.length + i;
    if (slot < 0) slot = 0;
    if (slot > maxPoints - 1) slot = maxPoints - 1;
    if (maxPoints === 1) {
      x = right;
    } else {
      x = left + (slot / Math.max(1, maxPoints - 1)) * plotWidth;
    }
    if (value === null) {
      coords.push(null);
    } else {
      y = bottom - (value / 100) * plotHeight;
      var coord = { index: i, x: x, y: y, value: value };
      coords.push(coord);
      validValues.push(value);
      latestValidIndex = i;
      latestValid = coord;
    }
  }

  var current = latestValid ? latestValid.value : null;
  var peak = null;
  var total = 0;
  for (i = 0; i < validValues.length; i++) {
    total += validValues[i];
    if (peak === null || validValues[i] > peak) peak = validValues[i];
  }
  var average = validValues.length ? total / validValues.length : null;

  var card = createEl("div", "card chart-card");
  var head = createEl("div", "chart-head");
  head.appendChild(createEl("h3", "chart-title", title));
  var currentClass = "chart-current";
  if (current !== null && current >= 90) currentClass += " is-high";
  else if (current !== null && current >= 75) currentClass += " is-warn";
  head.appendChild(createEl("span", currentClass, fmtPercentValue(current)));
  card.appendChild(head);

  var stats = createEl("div", "chart-stats");
  stats.appendChild(createEl("span", null, "ピーク: " + fmtPercentValue(peak)));
  stats.appendChild(createEl("span", null, "平均: " + fmtPercentValue(average)));
  stats.appendChild(createEl("span", null,
    "サンプル: " + list.length + " / " + maxPoints + " 点"));
  card.appendChild(stats);

  var ariaLabel = title + " 現在値 " + fmtPercentValue(current) +
    " ピーク " + fmtPercentValue(peak);
  var svg = svgNode("svg", "usage-chart-svg", {
    "viewBox": "0 0 420 144",
    "role": "img",
    "aria-label": ariaLabel
  });

  var gridPcts = [0, 25, 50, 75, 100];
  for (i = 0; i < gridPcts.length; i++) {
    var gy = bottom - (gridPcts[i] / 100) * plotHeight;
    var gyText = fmtChartCoord(gy);
    var lineCls = gridPcts[i] === 75 ? "chart-grid-line chart-grid-line-threshold" : "chart-grid-line";
    svg.appendChild(svgNode("line", lineCls, {
      "x1": fmtChartCoord(left),
      "x2": fmtChartCoord(right),
      "y1": gyText,
      "y2": gyText
    }));
  }
  var yLabels = [
    { pct: 100, text: "100%" },
    { pct: 50, text: "50%" },
    { pct: 0, text: "0%" }
  ];
  for (i = 0; i < yLabels.length; i++) {
    var ly = bottom - (yLabels[i].pct / 100) * plotHeight;
    svg.appendChild(svgNode("text", "chart-axis-text", {
      "x": fmtChartCoord(left - 6),
      "y": fmtChartCoord(ly + 4),
      "text-anchor": "end"
    }, yLabels[i].text));
  }

  if (!validValues.length) {
    svg.appendChild(svgNode("text", "chart-empty-text", {
      "x": fmtChartCoord(left + plotWidth / 2),
      "y": fmtChartCoord(top + plotHeight / 2),
      "text-anchor": "middle"
    }, "データ収集中…"));
  } else {
    var runs = [];
    var run = [];
    for (i = 0; i < coords.length; i++) {
      if (coords[i]) {
        run.push(coords[i]);
      } else if (run.length) {
        runs.push(run);
        run = [];
      }
    }
    if (run.length) runs.push(run);
    for (i = 0; i < runs.length; i++) {
      var seg = runs[i];
      if (seg.length >= 2) {
        var lineParts = [];
        var areaParts = [];
        areaParts.push("M " + fmtChartCoord(seg[0].x) + "," + fmtChartCoord(bottom));
        for (var j = 0; j < seg.length; j++) {
          var pt = fmtChartCoord(seg[j].x) + "," + fmtChartCoord(seg[j].y);
          lineParts.push(j === 0 ? ("M " + pt) : ("L " + pt));
          areaParts.push("L " + pt);
        }
        areaParts.push("L " + fmtChartCoord(seg[seg.length - 1].x) + "," + fmtChartCoord(bottom) + " Z");
        svg.appendChild(svgNode("path", areaClass, { "d": areaParts.join(" ") }));
        svg.appendChild(svgNode("path", lineClass, { "d": lineParts.join(" ") }));
      } else if (seg.length === 1 && seg[0].index !== latestValidIndex) {
        svg.appendChild(svgNode("circle", dotClass, {
          "cx": fmtChartCoord(seg[0].x),
          "cy": fmtChartCoord(seg[0].y),
          "r": "3"
        }));
      }
    }
    if (latestValid) {
      svg.appendChild(svgNode("circle", dotClass, {
        "cx": fmtChartCoord(latestValid.x),
        "cy": fmtChartCoord(latestValid.y),
        "r": "3.5"
      }));
    }
  }

  var axisY = fmtChartCoord(bottom + 16);
  var leftLabelText = fmtMinutesAgoLabel(intervalMs * maxPoints);
  var midLabelText = fmtMinutesAgoLabel((intervalMs * maxPoints) / 2);
  var lastPoint = list.length ? list[list.length - 1] : null;
  var rightLabelText = "現在";
  if (lastPoint && typeof lastPoint === "object" && lastPoint.at !== undefined && lastPoint.at !== null) {
    var formattedAt = fmtLogTime(lastPoint.at);
    if (formattedAt && formattedAt !== "--") rightLabelText = formattedAt;
  }
  svg.appendChild(svgNode("text", "chart-axis-text", {
    "x": fmtChartCoord(left),
    "y": axisY,
    "text-anchor": "start"
  }, leftLabelText));
  svg.appendChild(svgNode("text", "chart-axis-text", {
    "x": fmtChartCoord(left + plotWidth / 2),
    "y": axisY,
    "text-anchor": "middle"
  }, midLabelText));
  svg.appendChild(svgNode("text", "chart-axis-text", {
    "x": fmtChartCoord(right),
    "y": axisY,
    "text-anchor": "end"
  }, rightLabelText));

  card.appendChild(svg);
  return card;
}

function renderSystemCharts(sys) {
  var root = el.systemCharts || byId("system-charts");
  if (!root) return;
  clearNode(root);
  var points = [];
  var maxPoints = 60;
  var intervalMs = 5000;
  if (sys && typeof sys === "object") {
    if (sys.history && Array.isArray(sys.history.points)) {
      points = sys.history.points;
      maxPoints = clampHistoryMaxPoints(sys.history.maxPoints);
      if (isFiniteNumberValue(sys.history.intervalMs) && Number(sys.history.intervalMs) > 0) {
        intervalMs = Number(sys.history.intervalMs);
      }
    } else {
      var fallbackCpu = (sys.cpu && sys.cpu.usagePercent !== undefined && sys.cpu.usagePercent !== null) ?
        sys.cpu.usagePercent : null;
      var fallbackMem = (sys.memory && sys.memory.usedPercent !== undefined && sys.memory.usedPercent !== null) ?
        sys.memory.usedPercent : null;
      points = [{
        at: sys.sampledAt || null,
        cpuPercent: fallbackCpu,
        memoryPercent: fallbackMem
      }];
    }
  }
  if (points.length > maxPoints) points = points.slice(-maxPoints);
  root.appendChild(buildUsageChartCard("CPU 使用率（直近 5 分）", "cpu", points, maxPoints, intervalMs));
  root.appendChild(buildUsageChartCard("メモリ使用率（直近 5 分）", "mem", points, maxPoints, intervalMs));
}

function renderSystemMetrics(sys, st) {
  var root = el.systemMetrics || byId("system-metrics");
  if (!root) return;
  if (!st || typeof st !== "object") st = {};
  renderSystemCharts(sys);
  clearNode(root);
  if (!sys || typeof sys !== "object") {
    var loadingNetCard = makeMetricCard("ネットワーク・TPS");
    loadingNetCard.appendChild(metricRow("受信速度", "--"));
    loadingNetCard.appendChild(metricRow("送信速度", "--"));
    loadingNetCard.appendChild(metricRow("TPS", textOr(st.tps, "--")));
    loadingNetCard.appendChild(msptRow(st.mspt));
    loadingNetCard.appendChild(createEl("p", "metric-unavailable", "システムメトリクスを取得中…"));
    root.appendChild(loadingNetCard);
    return;
  }

  if (sys.stale === true) {
    root.appendChild(createEl("p", "metric-stale-note", "前回値（更新失敗）: 全メトリクスは前回取得した値です"));
  }

  /* CPU */
  var cpu = (sys.cpu && typeof sys.cpu === "object") ? sys.cpu : {};
  var cpuCard = makeMetricCard("CPU");
  cpuCard.appendChild(metricRow("合計使用率", fmtPercentValue(cpu.usagePercent)));
  cpuCard.appendChild(makeMetricBar(cpu.usagePercent, "CPU 合計使用率 " + fmtPercentValue(cpu.usagePercent)));
  cpuCard.appendChild(metricRow("モデル", textOr(cpu.model, "--")));
  cpuCard.appendChild(metricRow("コア数", numOr(cpu.cores, "--")));
  if (Array.isArray(cpu.perCore) && cpu.perCore.length) {
    var coresWrap = createEl("div", "metric-cores");
    var limit = Math.min(cpu.perCore.length, 32);
    for (var ci = 0; ci < limit; ci++) {
      (function (idx, val) {
        var pctText = fmtPercentValue(val);
        var wrap = createEl("span", "metric-core");
        var mini = makeMetricBar(val, "コア" + (idx + 1) + "使用率 " + pctText);
        mini.className = mini.className + " metric-mini-bar";
        mini.title = pctText;
        wrap.appendChild(mini);
        coresWrap.appendChild(wrap);
      })(ci, cpu.perCore[ci]);
    }
    cpuCard.appendChild(coresWrap);
  } else {
    cpuCard.appendChild(metricRow("コア別使用率", "--"));
  }
  root.appendChild(cpuCard);

  /* メモリ */
  var mem = (sys.memory && typeof sys.memory === "object") ? sys.memory : {};
  var memCard = makeMetricCard("メモリ");
  var memPair = (!isFiniteNumberValue(mem.usedBytes) && !isFiniteNumberValue(mem.totalBytes)) ?
    "--" : (fmtBytesValue(mem.usedBytes) + " / " + fmtBytesValue(mem.totalBytes));
  memCard.appendChild(metricRow("使用量", memPair));
  memCard.appendChild(metricRow("使用率", fmtPercentValue(mem.usedPercent)));
  memCard.appendChild(makeMetricBar(mem.usedPercent, "メモリ使用率 " + fmtPercentValue(mem.usedPercent)));
  var commitPair = (!isFiniteNumberValue(mem.committedBytes) && !isFiniteNumberValue(mem.commitLimitBytes)) ?
    "--" : (fmtBytesValue(mem.committedBytes) + " / " + fmtBytesValue(mem.commitLimitBytes));
  if (commitPair !== "--" && isFiniteNumberValue(mem.percentCommitted)) {
    commitPair += " (" + fmtPercentValue(mem.percentCommitted) + ")";
  }
  memCard.appendChild(metricRow("コミット", commitPair));
  memCard.appendChild(metricRow("コミット率", fmtPercentValue(mem.percentCommitted)));
  memCard.appendChild(metricRow("利用可能", fmtMbValue(mem.availableMBytes)));
  memCard.appendChild(metricRow("キャッシュ", fmtBytesValue(mem.cacheBytes)));
  memCard.appendChild(metricRow("Pages/sec", fmtCountPerSec(mem.pagesPerSec)));
  memCard.appendChild(metricRow("Page Read/sec", fmtCountPerSec(mem.pageReadsPerSec)));
  memCard.appendChild(metricRow("Page Write/sec", fmtCountPerSec(mem.pageWritesPerSec)));
  root.appendChild(memCard);

  /* ディスク */
  var disk = (sys.disk && typeof sys.disk === "object") ? sys.disk : {};
  var diskCard = makeMetricCard("ディスク");
  diskCard.appendChild(metricRow("読み取り速度", fmtRatePerSec(disk.readBytesPerSec)));
  diskCard.appendChild(metricRow("書き込み速度", fmtRatePerSec(disk.writeBytesPerSec)));
  var diskPair = (!isFiniteNumberValue(disk.serverRootFreeBytes) && !isFiniteNumberValue(disk.serverRootTotalBytes)) ?
    "--" : (fmtBytesValue(disk.serverRootFreeBytes) + " / " + fmtBytesValue(disk.serverRootTotalBytes));
  diskCard.appendChild(metricRow("サーバードライブ空き", diskPair));
  diskCard.appendChild(metricRow("サーバードライブ使用率", fmtPercentValue(disk.serverRootUsedPercent)));
  diskCard.appendChild(makeMetricBar(disk.serverRootUsedPercent,
    "サーバードライブ使用率 " + fmtPercentValue(disk.serverRootUsedPercent)));
  root.appendChild(diskCard);

  /* ネットワーク・TPS */
  var net = (sys.network && typeof sys.network === "object") ? sys.network : {};
  var netCard = makeMetricCard("ネットワーク・TPS");
  netCard.appendChild(metricRow("受信速度", fmtRatePerSec(net.rxBytesPerSec)));
  netCard.appendChild(metricRow("送信速度", fmtRatePerSec(net.txBytesPerSec)));
  netCard.appendChild(metricRow("TPS", textOr(st.tps, "--")));
  netCard.appendChild(msptRow(st.mspt));
  root.appendChild(netCard);

  /* 温度 */
  var temps = (sys.temps && typeof sys.temps === "object") ? sys.temps : {};
  var tempCard = makeMetricCard("温度");
  if (temps.available === true) {
    var tempValue = "--";
    if (isFiniteNumberValue(temps.cpuPackageC)) {
      tempValue = fmtTempValue(temps.cpuPackageC);
    } else if (isFiniteNumberValue(temps.cpuC)) {
      tempValue = fmtTempValue(temps.cpuC);
    }
    tempCard.appendChild(metricRow("CPU温度", tempValue));
  } else {
    tempCard.appendChild(createEl("div", "metric-unavailable", tempsUnavailableText(temps.errorCode)));
  }
  if (temps.source) {
    tempCard.appendChild(createEl("div", "metric-note", "取得元: " + String(temps.source)));
  }
  root.appendChild(tempCard);

  /* サーバープロセス・稼働時間 */
  var proc = (sys.process && typeof sys.process === "object") ? sys.process : null;
  var host = (sys.host && typeof sys.host === "object") ? sys.host : {};
  var procCard = makeMetricCard("サーバープロセス");
  procCard.appendChild(metricRow("PID", proc ? numOr(proc.pid, "--") : "--"));
  procCard.appendChild(metricRow("ワーキングセット", proc ? fmtMbFromBytes(proc.workingSetBytes) : "--"));
  procCard.appendChild(metricRow("プライベート", proc ? fmtMbFromBytes(proc.privateBytes) : "--"));
  procCard.appendChild(metricRow("CPU使用率", proc ? fmtPercentValue(proc.cpuPercent) : "--"));
  procCard.appendChild(metricRow("ホスト稼働時間", fmtUptimeSeconds(host.uptimeSeconds)));
  root.appendChild(procCard);
}

function renderOverview(st) {
  clearNode(el.overviewCards);
  clearNode(el.overviewErrors);

  var srv = (st.server && typeof st.server === "object") ? st.server : {};
  var rcon = (srv.rcon && typeof srv.rcon === "object") ? srv.rcon : {};
  var players = (st.players && typeof st.players === "object") ? st.players : {};
  var acts = (st.actions && typeof st.actions === "object") ? st.actions : null;
  var coord = (st.coord && typeof st.coord === "object") ? st.coord : null;
  var owner = (st.coordOwner !== undefined) ? st.coordOwner :
    (metaData ? metaData.coordOwner : null);

  /* サーバー状態 */
  var c1 = makeCard("サーバー状態");
  c1.appendChild(kvRow("状態", srv.running === true ? "稼働中" : (srv.running === false ? "停止" : "不明")));
  c1.appendChild(kvRow("プロセス PID", numOr(srv.pid, "--")));
  c1.appendChild(kvRow("ポート待ち受け",
    srv.portListening === true ? "待ち受け中" : (srv.portListening === false ? "なし" : "不明")));
  var lockText = "なし";
  if (srv.sessionLock === true) {
    lockText = srv.sessionLockAt ? ("あり（" + fmtTime(srv.sessionLockAt) + "）") : "あり";
  } else if (srv.sessionLock === false) {
    lockText = "なし";
  } else {
    lockText = "不明";
  }
  c1.appendChild(kvRow("セッションロック", lockText));
  el.overviewCards.appendChild(c1);

  /* RCON */
  var c2 = makeCard("RCON");
  c2.appendChild(kvRow("有効",
    rcon.enabled === true ? "有効" : (rcon.enabled === false ? "無効" : "不明")));
  c2.appendChild(kvRow("接続",
    rcon.ok === true ? "接続可" : (rcon.ok === false ? "接続不可" : "不明")));
  if (typeof rcon.error === "string" && rcon.error) {
    c2.appendChild(kvRow("エラー", rcon.error));
  }
  el.overviewCards.appendChild(c2);

  /* プレイヤー */
  var c3 = makeCard("プレイヤー");
  var onlineText = "--";
  if (players.online !== null && players.online !== undefined) {
    onlineText = String(players.online) +
      ((players.max !== null && players.max !== undefined) ? (" / 最大 " + players.max) : "");
  }
  c3.appendChild(kvRow("オンライン", onlineText));
  var names = Array.isArray(players.names) ? players.names : [];
  var namesText = names.length ? names.join(", ") :
    ((players.online === 0) ? "なし" : "取得不可");
  c3.appendChild(kvRow("プレイヤー名", namesText));
  el.overviewCards.appendChild(c3);

  /* ログ */
  var c4 = makeCard("ログ");
  c4.appendChild(kvRow("最終ログ時刻", st.lastLogAt ? fmtTime(st.lastLogAt) : "--"));
  c4.appendChild(kvRow("ログバッファ件数",
    (st.logBufferSize === null || st.logBufferSize === undefined) ? "--" : (String(st.logBufferSize) + " 件")));
  el.overviewCards.appendChild(c4);

  /* スロット予約・所有権 */
  var c5 = makeCard("スロット予約・所有権");
  c5.appendChild(kvRow("coord 所有者",
    (owner === null || owner === undefined || owner === "") ? "未設定（閲覧のみ）" : String(owner)));
  if (!coord) {
    if (metaData && metaData.target && (metaData.target.coordManaged === false || metaData.target.slot === "beta")) {
      c5.appendChild(kvRow("予約台帳", "対象外（ベータ環境）"));
    } else {
      c5.appendChild(kvRow("予約情報", "取得できません（不明）"));
    }
  } else {
    var activeLines = leaseLines(coord.activeLease);
    if (activeLines) {
      for (var a = 0; a < activeLines.length; a++) {
        c5.appendChild(kvRow("アクティブリース：" + activeLines[a][0], activeLines[a][1]));
      }
    } else {
      c5.appendChild(kvRow("アクティブリース", "なし"));
    }
    var nextLines = leaseLines(coord.nextReservation);
    if (nextLines) {
      for (var n = 0; n < nextLines.length; n++) {
        c5.appendChild(kvRow("次回予約：" + nextLines[n][0], nextLines[n][1]));
      }
    } else {
      c5.appendChild(kvRow("次回予約", "なし"));
    }
    if (Array.isArray(coord.reservations)) {
      c5.appendChild(kvRow("予約一覧件数", String(coord.reservations.length) + " 件"));
    }
  }
  el.overviewCards.appendChild(c5);

  /* アクション */
  var c6 = makeCard("実行可能アクション");
  if (acts) {
    c6.appendChild(kvRow("実行可能", numOr(acts.availableCount, "--") + " 件"));
    c6.appendChild(kvRow("合計", numOr(acts.totalCount, "--") + " 件"));
  } else {
    c6.appendChild(kvRow("実行可能", "--"));
  }
  c6.appendChild(kvRow("生成時刻", st.generatedAt ? fmtTime(st.generatedAt) : "--"));
  el.overviewCards.appendChild(c6);

  renderSystemMetrics(st.system, st);

  /* 直近エラー上位 */
  var top = (st.errors && Array.isArray(st.errors.top)) ? st.errors.top : [];
  if (!top.length) {
    el.overviewErrors.appendChild(createEl("p", "muted-text", "直近エラーはありません。"));
  } else {
    for (var t = 0; t < top.length; t++) {
      (function (item) {
        var row = createEl("div", "mini-row clickable-row");
        row.setAttribute("tabindex", "0");
        row.appendChild(levelBadge(item.level));
        if (item.isNew === true) {
          row.appendChild(createEl("span", "badge badge-new", "新規"));
        }
        var titleSpan = createEl("span", "is-strong", textOr(item.titleJa, "（タイトル不明）"));
        row.appendChild(titleSpan);
        row.appendChild(createEl("span", null, numOr(item.count, "--") + " 件"));
        row.appendChild(createEl("span", "muted-text", textOr(item.source, "--")));
        row.appendChild(createEl("span", "muted-text", fmtTime(item.lastSeen)));
        var fp = item.fingerprint ? String(item.fingerprint) : null;
        if (fp) {
          row.title = "クリックでエラー詳細を表示";
          row.addEventListener("click", function () {
            switchTab("errors");
            openErrorDetail(fp);
          });
          row.addEventListener("keydown", function (ev) {
            if (ev.key === "Enter" || ev.key === " ") {
              ev.preventDefault();
              switchTab("errors");
              openErrorDetail(fp);
            }
          });
        }
        el.overviewErrors.appendChild(row);
      })(top[t]);
    }
  }
}

function applyState(st) {
  if (!st || typeof st !== "object") return;
  stateData = st;

  el.lastUpdated.textContent = "最終更新: " +
    (st.generatedAt ? fmtTime(st.generatedAt) : fmtTime(new Date().toISOString()));

  /* プレイヤー数（ヘッダ） */
  var pl = (st.players && typeof st.players === "object") ? st.players : {};
  if (pl.online === null || pl.online === undefined) {
    el.playerCount.textContent = "プレイヤー: --";
    el.playerCount.title = "";
  } else {
    el.playerCount.textContent = "プレイヤー: " + pl.online +
      ((pl.max !== null && pl.max !== undefined) ? (" / " + pl.max) : "");
    el.playerCount.title = (Array.isArray(pl.names) && pl.names.length) ?
      pl.names.join(", ") : "";
  }

  /* サーバー状態バッジ */
  var srv = (st.server && typeof st.server === "object") ? st.server : {};
  var badgeClass = "badge badge-unknown";
  var badgeText = "状態不明";
  if (srv.running === true) {
    var rcon = (srv.rcon && typeof srv.rcon === "object") ? srv.rcon : {};
    if (rcon.ok === true) {
      badgeClass = "badge badge-running";
      badgeText = "稼働中";
    } else if (rcon.enabled === true) {
      badgeClass = "badge badge-rcon-warn";
      badgeText = "稼働中（RCON不可）";
    } else {
      badgeClass = "badge badge-rcon-warn";
      badgeText = "稼働中（RCON無効）";
    }
  } else if (srv.running === false) {
    badgeClass = "badge badge-stopped";
    badgeText = "停止";
  }
  el.serverBadge.className = badgeClass;
  el.serverBadge.textContent = badgeText;

  renderBanner((st.errors && typeof st.errors === "object") ? st.errors : null);
  updateOwnerBanner(st.coordOwner);
  renderOverview(st);
}

/* ---------------- 概要：重要イベント ---------------- */
function loadOverviewEvents() {
  return apiGet("/api/logs?limit=30&level=&source=&q=&errorsOnly=1").then(function (data) {
    var recs = Array.isArray(data.records) ? data.records : [];
    var changed = false;
    for (var i = 0; i < recs.length; i++) {
      if (addSource(recs[i])) changed = true;
    }
    if (changed) rebuildSourceSelect();
    /* API は古い→新しい順のため、最新 10 件は末尾 */
    renderOverviewEvents(recs.slice(-10));
  }).catch(function (err) {
    clearNode(el.overviewEvents);
    el.overviewEvents.appendChild(
      createEl("p", "muted-text", "重要イベントを取得できませんでした。"));
    if (!err || err.status !== 401) {
      announce("重要イベントの取得に失敗しました: " + errorMessageOf(err));
    }
  });
}

function renderOverviewEvents(recs) {
  clearNode(el.overviewEvents);
  if (!recs.length) {
    el.overviewEvents.appendChild(
      createEl("p", "muted-text", "直近の重要イベント（ERROR 等）はありません。"));
    return;
  }
  for (var i = 0; i < recs.length; i++) {
    (function (rec) {
      var row = createEl("div", "mini-row");
      row.appendChild(createEl("span", "log-time", fmtLogTime(rec.time)));
      row.appendChild(levelBadge(rec.level));
      row.appendChild(createEl("span", "muted-text", textOr(rec.source, "--")));
      var msg = createEl("span", "is-break-word", firstLine(rec.message || rec.exceptionClass || ""));
      row.appendChild(msg);
      if (rec.fingerprint) {
        var fp = String(rec.fingerprint);
        row.classList.add("clickable-row");
        row.setAttribute("tabindex", "0");
        row.title = "クリックでログタブのエラー詳細を表示";
        row.addEventListener("click", function () {
          switchTab("logs");
          openErrorPanel(fp);
        });
        row.addEventListener("keydown", function (ev) {
          if (ev.key === "Enter" || ev.key === " ") {
            ev.preventDefault();
            switchTab("logs");
            openErrorPanel(fp);
          }
        });
      }
      el.overviewEvents.appendChild(row);
    })(recs[i]);
  }
}

/* ---------------- ログ ---------------- */
function addSource(rec) {
  if (rec && rec.source) {
    var s = String(rec.source);
    if (!sourcesSet.has(s)) {
      sourcesSet.add(s);
      return true;
    }
  }
  return false;
}

function idKey(rec) {
  if (rec && rec.id !== undefined && rec.id !== null) return String(rec.id);
  return null;
}

function rebuildSourceSelect() {
  var current = filters.source || "";
  clearNode(el.logSource);
  var allOpt = document.createElement("option");
  allOpt.value = "";
  allOpt.textContent = "すべてのソース";
  el.logSource.appendChild(allOpt);
  var arr = [];
  sourcesSet.forEach(function (s) { arr.push(s); });
  arr.sort();
  for (var i = 0; i < arr.length; i++) {
    var opt = document.createElement("option");
    opt.value = arr[i];
    opt.textContent = arr[i];
    el.logSource.appendChild(opt);
  }
  if (current && sourcesSet.has(current)) {
    el.logSource.value = current;
  } else {
    el.logSource.value = "";
    filters.source = "";
  }
}

function buildLogsQuery(limit) {
  var parts = [];
  parts.push("limit=" + encodeURIComponent(String(limit)));
  parts.push("level=" + encodeURIComponent(filters.level || ""));
  parts.push("source=" + encodeURIComponent(filters.source || ""));
  parts.push("q=" + encodeURIComponent(filters.q || ""));
  parts.push("errorsOnly=" + (filters.errorsOnly ? "1" : "0"));
  return "/api/logs?" + parts.join("&");
}

function scrollLogsBottom() {
  el.logList.scrollTop = el.logList.scrollHeight;
}

function updatePendingText() {
  el.logPending.textContent = pendingCount > 0 ?
    ("新着 " + pendingCount + " 件（自動追尾OFF中）") : "";
}

function removeLogEmptyIfPresent() {
  for (var i = 0; i < el.logList.children.length; i++) {
    var child = el.logList.children[i];
    if (child.className && child.className.indexOf("log-empty") >= 0) {
      el.logList.removeChild(child);
      return;
    }
  }
}

function passesFilters(rec) {
  var lvl = String(rec.level || "").toUpperCase();
  if (filters.level && lvl !== filters.level) return false;
  if (filters.errorsOnly && lvl !== "ERROR" && lvl !== "FATAL") return false;
  if (filters.source && String(rec.source || "") !== filters.source) return false;
  if (filters.q) {
    var hay = (String(rec.message || "") + " " + String(rec.exceptionMessage || "") +
      " " + String(rec.source || "")).toLowerCase();
    if (hay.indexOf(filters.q.toLowerCase()) === -1) return false;
  }
  return true;
}

function renderLogRow(rec) {
  var level = String(rec.level || "?").toUpperCase();
  var row = createEl("div", "log-row level-" + level.toLowerCase() + "-row");
  row.appendChild(createEl("span", "log-time", fmtLogTime(rec.time)));
  var badge = levelBadge(level);
  badge.classList.add("log-badge");
  row.appendChild(badge);
  var sourceNode = createEl("span", "log-source", textOr(rec.source, "--"));
  if (rec.source) sourceNode.title = String(rec.source);
  row.appendChild(sourceNode);

  var body = createEl("div", "log-body");
  var mainText = rec.message ? String(rec.message) : "";
  var excText = "";
  if (rec.exceptionClass) {
    excText = String(rec.exceptionClass) +
      (rec.exceptionMessage ? (": " + String(rec.exceptionMessage)) : "");
  }
  if (!mainText && excText) mainText = excText;
  if (!mainText) mainText = "(本文なし)";
  body.appendChild(createEl("div", "log-message", mainText));
  if (excText && String(rec.message || "").indexOf(String(rec.exceptionClass)) === -1) {
    body.appendChild(createEl("div", "log-exc", excText));
  }

  var stackLines = null;
  if (Array.isArray(rec.stack) && rec.stack.length) {
    stackLines = rec.stack;
  } else if (Array.isArray(rec.rawLines) && rec.rawLines.length && rec.exceptionClass) {
    stackLines = rec.rawLines;
  }
  if (stackLines) {
    var pre = createEl("pre", "stack-pre", stackLines.join("\n"));
    pre.hidden = true;
    var toggleBtn = createEl("button", "btn btn-ghost btn-small stack-toggle", "スタックを開く");
    toggleBtn.type = "button";
    (function (btn, preNode) {
      btn.addEventListener("click", function (ev) {
        ev.stopPropagation();
        preNode.hidden = !preNode.hidden;
        btn.textContent = preNode.hidden ? "スタックを開く" : "スタックを閉じる";
      });
    })(toggleBtn, pre);
    body.appendChild(toggleBtn);
    body.appendChild(pre);
  }
  row.appendChild(body);

  var k = idKey(rec);
  if (k !== null) row.dataset.logId = k;
  if (rec.fingerprint) row.dataset.fingerprint = String(rec.fingerprint);

  if (rec.fingerprint && (level === "ERROR" || level === "FATAL")) {
    var fp = String(rec.fingerprint);
    row.classList.add("clickable-row");
    row.setAttribute("tabindex", "0");
    row.setAttribute("aria-label", "エラー詳細を表示");
    row.addEventListener("click", function () {
      openErrorPanel(fp);
    });
    row.addEventListener("keydown", function (ev) {
      if (ev.key === "Enter" || ev.key === " ") {
        ev.preventDefault();
        openErrorPanel(fp);
      }
    });
  }
  return row;
}

function fetchLogs() {
  el.btnLogRefresh.disabled = true;
  return apiGet(buildLogsQuery(500)).then(function (data) {
    var recs = Array.isArray(data.records) ? data.records : [];
    clearNode(el.logList);
    knownLogIds = new Set();
    for (var i = 0; i < recs.length; i++) {
      addSource(recs[i]);
      var k = idKey(recs[i]);
      if (k !== null) knownLogIds.add(k);
      el.logList.appendChild(renderLogRow(recs[i]));
    }
    rebuildSourceSelect();
    logsLoadedOnce = true;
    pendingCount = 0;
    updatePendingText();
    el.logCount.textContent = (data.total !== null && data.total !== undefined ?
      ("全 " + data.total + " 件中 ") : "") + recs.length + " 件を表示";
    if (filters.follow) scrollLogsBottom();
  }).catch(function (err) {
    if (!err || err.status !== 401) {
      announce("ログの取得に失敗しました: " + errorMessageOf(err));
    }
  }).then(function () {
    el.btnLogRefresh.disabled = false;
  });
}

function appendLogRecords(records) {
  if (!Array.isArray(records) || !records.length) return;
  var sourcesChanged = false;
  var appended = 0;
  for (var i = 0; i < records.length; i++) {
    var rec = records[i];
    if (addSource(rec)) sourcesChanged = true;
    var k = idKey(rec);
    if (k !== null) {
      if (knownLogIds.has(k)) continue;
      knownLogIds.add(k);
    }
    if (!passesFilters(rec)) continue;
    if (filters.follow) {
      removeLogEmptyIfPresent();
      el.logList.appendChild(renderLogRow(rec));
      appended++;
    } else {
      pendingCount++;
    }
  }
  if (sourcesChanged) rebuildSourceSelect();
  if (appended > 0) {
    while (el.logList.children.length > 600) {
      el.logList.removeChild(el.logList.firstChild);
    }
    el.logCount.textContent = el.logList.children.length + " 件を表示中";
    if (filters.follow) scrollLogsBottom();
  }
  updatePendingText();
  if (knownLogIds.size > 4000) trimKnownLogIds();
}

function trimKnownLogIds() {
  var fresh = new Set();
  for (var i = 0; i < el.logList.children.length; i++) {
    var id = el.logList.children[i].dataset ? el.logList.children[i].dataset.logId : null;
    if (id) fresh.add(id);
  }
  knownLogIds = fresh;
}

function pollAppendLogs() {
  return apiGet(buildLogsQuery(100)).then(function (data) {
    appendLogRecords(Array.isArray(data.records) ? data.records : []);
  }).catch(function () { /* ポーリング失敗は次回に再試行 */ });
}

/* ---------------- エラー詳細（共通描画） ---------------- */
function errorCountFor(fp) {
  for (var i = 0; i < errorsCache.length; i++) {
    if (errorsCache[i] && String(errorsCache[i].fingerprint) === String(fp)) {
      return errorsCache[i].count;
    }
  }
  return null;
}

function renderSuggestedActions(container, suggestedObjects, fallbackIds) {
  var wrap = createEl("div", "suggested-actions");
  var list = null;
  if (Array.isArray(suggestedObjects) && suggestedObjects.length) {
    list = suggestedObjects;
  } else if (Array.isArray(fallbackIds) && fallbackIds.length) {
    list = fallbackIds;
  }
  if (!list) {
    container.appendChild(createEl("p", "muted-text", "推奨アクションはありません。"));
    return;
  }
  for (var i = 0; i < list.length; i++) {
    (function (item) {
      var isObj = item && typeof item === "object";
      var aid = isObj ? String(item.id || "") : String(item);
      if (!aid) return;
      var meta = findAction(aid);
      var name = "";
      if (isObj && item.nameJa) name = String(item.nameJa);
      else if (meta && meta.nameJa) name = String(meta.nameJa);
      else name = aid;
      var available = isObj ? item.available : (meta ? meta.available : undefined);
      var reason = isObj ? item.unavailableReason :
        (meta ? meta.unavailableReason : null);

      var btn = createEl("button", "btn btn-ghost", name + " を実行");
      btn.type = "button";
      if (available === false) btn.disabled = true;
      if (reason) btn.title = String(reason);
      btn.addEventListener("click", function () {
        startActionFlow(aid);
      });
      wrap.appendChild(btn);
      if (reason) {
        wrap.appendChild(createEl("span", "unavailable-text", String(reason)));
      } else if (available === false) {
        wrap.appendChild(createEl("span", "unavailable-text", "このアクションは現在実行できません。"));
      }
    })(list[i]);
  }
  container.appendChild(wrap);
}

function buildCopyText(fp, errObj, pattern, titleText) {
  var lines = [];
  lines.push("fingerprint: " + fp);
  if (titleText) lines.push("タイトル: " + titleText);
  if (errObj.level) lines.push("レベル: " + String(errObj.level));
  var count = (errObj.count !== null && errObj.count !== undefined) ?
    errObj.count : errorCountFor(fp);
  if (count !== null && count !== undefined) lines.push("発生件数: " + String(count));
  if (errObj.source) lines.push("ソース: " + String(errObj.source));
  if (errObj.exceptionClass) lines.push("例外: " + String(errObj.exceptionClass));
  var cause = pattern.causeJa || errObj.causeJa;
  var recText = pattern.recommendationJa || errObj.recommendationJa;
  if (cause) lines.push("原因: " + String(cause));
  if (recText) lines.push("推奨対処: " + String(recText));
  var sample = errObj.messageSample || errObj.exceptionMessage || "";
  if (sample) lines.push("メッセージ: " + String(sample));
  return lines.join("\n");
}

function copyTextToClipboard(text) {
  function fallback() {
    try {
      var ta = document.createElement("textarea");
      ta.value = text;
      ta.setAttribute("readonly", "");
      ta.className = "clipboard-fallback";
      document.body.appendChild(ta);
      ta.select();
      var ok = document.execCommand("copy");
      document.body.removeChild(ta);
      if (ok) {
        announce("コピーしました。");
      } else {
        announce("コピーできませんでした。コピー用テキストを手動で選択してください。", true);
      }
    } catch (e) {
      announce("コピーできませんでした。コピー用テキストを手動で選択してください。", true);
    }
  }
  if (navigator.clipboard && navigator.clipboard.writeText) {
    navigator.clipboard.writeText(text).then(function () {
      announce("コピーしました。");
    }, function () {
      fallback();
    });
  } else {
    fallback();
  }
}

function renderErrorDetailInto(container, data, fp, withCopy) {
  clearNode(container);
  var errObj = (data && data.error && typeof data.error === "object") ? data.error : {};
  var pattern = (data && data.pattern && typeof data.pattern === "object") ? data.pattern : {};

  function field(key) {
    if (pattern[key] !== undefined && pattern[key] !== null && pattern[key] !== "") {
      return pattern[key];
    }
    return errObj[key];
  }

  var titleText = textOr(field("titleJa") || errObj.titleJa, "エラー詳細");
  container.appendChild(createEl("h3", "detail-title", titleText));

  var badges = createEl("div", "detail-badges");
  if (errObj.level) badges.appendChild(levelBadge(errObj.level));
  if (errObj.isNew === true) badges.appendChild(createEl("span", "badge badge-new", "新規"));
  var severityBadgeNode = severityBadge(field("severity"));
  if (severityBadgeNode) badges.appendChild(severityBadgeNode);
  if (badges.children.length) container.appendChild(badges);

  container.appendChild(kvRow("fingerprint", fp));
  var count = (errObj.count !== null && errObj.count !== undefined) ?
    errObj.count : errorCountFor(fp);
  if (count !== null && count !== undefined) {
    container.appendChild(kvRow("発生件数", String(count) + " 件"));
  }
  if (errObj.source) container.appendChild(kvRow("ソース", String(errObj.source)));
  if (errObj.thread) container.appendChild(kvRow("スレッド", String(errObj.thread)));
  if (errObj.exceptionClass) {
    container.appendChild(kvRow("例外クラス", String(errObj.exceptionClass)));
  }
  if (errObj.lastSeen) container.appendChild(kvRow("最終発生", fmtTime(errObj.lastSeen)));
  if (errObj.firstSeen) container.appendChild(kvRow("初回発生", fmtTime(errObj.firstSeen)));
  var category = field("category");
  if (category) container.appendChild(kvRow("カテゴリ", String(category)));
  var patternId = field("patternId") || field("id");
  if (patternId) container.appendChild(kvRow("パターン", String(patternId)));

  var cause = field("causeJa");
  if (cause) {
    container.appendChild(createEl("h4", null, "原因"));
    container.appendChild(createEl("p", null, String(cause)));
  }
  var recommendation = field("recommendationJa");
  if (recommendation) {
    container.appendChild(createEl("h4", null, "推奨対処"));
    container.appendChild(createEl("p", null, String(recommendation)));
  }
  var sampleMsg = errObj.messageSample || errObj.exceptionMessage || "";
  if (sampleMsg) {
    container.appendChild(createEl("h4", null, "メッセージ例"));
    container.appendChild(createEl("div", "log-message", String(sampleMsg)));
  }

  var samples = (data && Array.isArray(data.samples)) ? data.samples : [];
  if (samples.length) {
    container.appendChild(createEl("h4", null, "サンプルログ"));
    var limit = Math.min(samples.length, 5);
    for (var i = 0; i < limit; i++) {
      var srec = samples[i] || {};
      var srow = createEl("div", "sample-row");
      srow.appendChild(createEl("span", "log-time", fmtLogTime(srec.time)));
      srow.appendChild(document.createTextNode(" "));
      srow.appendChild(createEl("span", null,
        firstLine(srec.message || srec.exceptionMessage || "")));
      container.appendChild(srow);
    }
  }

  container.appendChild(createEl("h4", null, "推奨アクション"));
  renderSuggestedActions(container, data ? data.suggestedActions : null,
    errObj.suggestedActions);

  if (withCopy) {
    var copyText = buildCopyText(fp, errObj, pattern, titleText);
    container.appendChild(createEl("h4", null, "コピー用テキスト"));
    container.appendChild(createEl("pre", "copy-text", copyText));
    var copyBtn = createEl("button", "btn btn-ghost", "コピー");
    copyBtn.type = "button";
    (function (text) {
      copyBtn.addEventListener("click", function () {
        copyTextToClipboard(text);
      });
    })(copyText);
    container.appendChild(copyBtn);
  }
}

function fetchErrorDetail(fp, onOk) {
  return apiGet("/api/errors/" + encodeURIComponent(fp)).then(function (data) {
    onOk(data);
  }).catch(function (err) {
    if (!err || err.status !== 401) {
      announce("エラー詳細の取得に失敗しました: " + errorMessageOf(err), true);
    }
    throw err;
  });
}

function clearSelectedLogRow() {
  for (var i = 0; i < el.logList.children.length; i++) {
    el.logList.children[i].classList.remove("row-selected");
  }
}

function openErrorPanel(fp) {
  currentPanelFp = fp;
  el.errorPanel.hidden = false;
  clearNode(el.errorPanelBody);
  el.errorPanelBody.appendChild(createEl("p", "muted-text", "読み込み中…"));
  clearSelectedLogRow();
  for (var i = 0; i < el.logList.children.length; i++) {
    var child = el.logList.children[i];
    if (child.dataset && child.dataset.fingerprint === fp) {
      child.classList.add("row-selected");
    }
  }
  fetchErrorDetail(fp, function (data) {
    renderErrorDetailInto(el.errorPanelBody, data, fp, true);
  }).catch(function (err) {
    clearNode(el.errorPanelBody);
    el.errorPanelBody.appendChild(createEl("p", "error-text",
      "詳細の取得に失敗しました: " + errorMessageOf(err)));
  });
}

/* ---------------- エラータブ ---------------- */
function loadErrors() {
  return apiGet("/api/errors").then(function (data) {
    errorsCache = Array.isArray(data.errors) ? data.errors : [];
    if (data.banner) {
      renderBanner({
        banner: data.banner,
        top: (stateData && stateData.errors) ? stateData.errors.top : []
      });
    }
    el.errorsCount.textContent = errorsCache.length + " 件";
    renderErrorList();
  }).catch(function (err) {
    if (!err || err.status !== 401) {
      announce("エラーの取得に失敗しました: " + errorMessageOf(err));
    }
  });
}

function renderErrorList() {
  clearNode(el.errorList);
  if (!errorsCache.length) {
    el.errorList.appendChild(
      createEl("p", "muted-text", "集約されたエラーはありません。"));
    return;
  }
  for (var i = 0; i < errorsCache.length; i++) {
    (function (errItem) {
      var card = createEl("div", "card error-card");
      if (selectedErrorFp === String(errItem.fingerprint)) card.classList.add("selected");
      card.setAttribute("tabindex", "0");
      card.setAttribute("aria-label", "エラー詳細を表示");

      var head = createEl("div", "error-card-head");
      head.appendChild(levelBadge(errItem.level));
      if (errItem.isNew === true) {
        head.appendChild(createEl("span", "badge badge-new", "新規"));
      }
      var severityBadgeNode = severityBadge(errItem.severity);
      if (severityBadgeNode) head.appendChild(severityBadgeNode);
      head.appendChild(createEl("span", "error-count",
        numOr(errItem.count, "--") + " 件"));
      card.appendChild(head);

      card.appendChild(createEl("div", "error-card-title",
        textOr(errItem.titleJa, "（タイトル不明）")));
      card.appendChild(createEl("div", "muted-text",
        textOr(errItem.source, "--") + " / 最終発生 " + fmtTime(errItem.lastSeen)));
      var sampleText = errItem.messageSample || errItem.exceptionMessage || "";
      if (sampleText) {
        card.appendChild(createEl("div", "error-sample", firstLine(String(sampleText))));
      }
      if (errItem.fingerprint) {
        card.appendChild(createEl("div", "error-fp mono", "fp: " + String(errItem.fingerprint)));
      }

      var fp = errItem.fingerprint ? String(errItem.fingerprint) : null;
      if (fp) {
        card.addEventListener("click", function () {
          openErrorDetail(fp);
        });
        card.addEventListener("keydown", function (ev) {
          if (ev.key === "Enter" || ev.key === " ") {
            ev.preventDefault();
            openErrorDetail(fp);
          }
        });
      }
      el.errorList.appendChild(card);
    })(errorsCache[i]);
  }
}

function openErrorDetail(fp) {
  selectedErrorFp = fp;
  renderErrorList();
  el.errorDetailTitle.textContent = "エラー詳細";
  el.errorDetail.hidden = false;
  clearNode(el.errorDetailBody);
  el.errorDetailBody.appendChild(createEl("p", "muted-text", "読み込み中…"));
  fetchErrorDetail(fp, function (data) {
    /* 見出しは「エラー詳細」固定。本文側のタイトルを 1 回だけ表示する。 */
    renderErrorDetailInto(el.errorDetailBody, data, fp, false);
  }).catch(function (err) {
    clearNode(el.errorDetailBody);
    el.errorDetailBody.appendChild(createEl("p", "error-text",
      "詳細の取得に失敗しました: " + errorMessageOf(err)));
  }).then(function () {
    try {
      el.errorDetail.scrollIntoView({ block: "start" });
    } catch (e) { /* ignore */ }
  });
}

/* ---------------- アクション ---------------- */
function renderResultBox(result) {
  var res = result || {};
  var box = createEl("div", "result-box");
  var head = createEl("div", null);
  if (res.ok === true) {
    head.appendChild(createEl("span", "badge badge-ok-tint", "成功"));
  } else if (res.ok === false) {
    head.appendChild(createEl("span", "badge badge-error", "失敗"));
  }
  head.appendChild(document.createTextNode(" "));
  head.appendChild(createEl("span", null, textOr(res.summaryJa, "(結果メッセージなし)")));
  if (res.errorCode) {
    head.appendChild(createEl("span", "muted-text", " / " + String(res.errorCode)));
  }
  box.appendChild(head);
  if (res.output) {
    box.appendChild(createEl("pre", "result-output", String(res.output)));
  }
  if (res.startedAt || res.finishedAt) {
    box.appendChild(createEl("p", "muted-text",
      "開始: " + fmtTime(res.startedAt) + " / 終了: " + fmtTime(res.finishedAt)));
  }
  return box;
}

function loadActions() {
  return apiGet("/api/actions").then(function (data) {
    actionsCache = Array.isArray(data.actions) ? data.actions : [];
    renderActions();
  }).catch(function (err) {
    if (!err || err.status !== 401) {
      announce("アクションの取得に失敗しました: " + errorMessageOf(err));
    }
  });
}

function renderActions() {
  clearNode(el.actionList);
  if (!actionsCache.length) {
    el.actionList.appendChild(
      createEl("p", "muted-text", "アクションを取得できませんでした。再読込してください。"));
    return;
  }
  for (var i = 0; i < actionsCache.length; i++) {
    (function (act) {
      var card = createEl("div", "card action-card");
      var head = createEl("div", "action-head");
      head.appendChild(createEl("span", "action-name", textOr(act.nameJa, String(act.id || "--"))));
      head.appendChild(createEl("span", "mono muted-text", String(act.id || "")));
      head.appendChild(createEl("span", dangerBadgeClass(act.danger), dangerLabel(act.danger)));
      card.appendChild(head);

      if (act.descriptionJa) {
        card.appendChild(createEl("p", "action-desc", String(act.descriptionJa)));
      }

      if (act.available === true) {
        card.appendChild(createEl("div", "available-text", "実行可能"));
      } else {
        card.appendChild(createEl("div", "unavailable-text", "実行不可"));
      }
      if (act.unavailableReason) {
        /* サーバーが返す理由をそのまま表示する（閲覧のみ／使用中等） */
        card.appendChild(createEl("div", "unavailable-text", String(act.unavailableReason)));
      }

      var btn = createEl("button", "btn", "実行する");
      btn.type = "button";
      if (String(act.danger || "").toLowerCase() === "danger") {
        btn.className = "btn btn-danger";
      } else {
        btn.className = "btn btn-primary";
      }
      if (act.available !== true) {
        btn.disabled = true;
        if (act.unavailableReason) btn.title = String(act.unavailableReason);
      }
      var aid = act.id ? String(act.id) : null;
      if (aid) {
        btn.addEventListener("click", function () {
          startActionFlow(aid);
        });
      } else {
        btn.disabled = true;
      }
      card.appendChild(btn);

      var last = aid ? lastActionResults[aid] : null;
      if (last) {
        card.appendChild(renderResultBox(last));
      }
      el.actionList.appendChild(card);
    })(actionsCache[i]);
  }
}

function refreshAfterAction() {
  fetchState();
  loadActions();
  loadErrors();
  loadAudit();
}

/* ---------------- ダイアログ ---------------- */
function dialogFocusableElements() {
  var candidates = [el.dialogCancel, el.dialogExecute];
  var focusable = [];
  for (var i = 0; i < candidates.length; i++) {
    var btn = candidates[i];
    if (btn && !btn.hidden && !btn.disabled) focusable.push(btn);
  }
  return focusable;
}

function isDialogExecuting() {
  /* 実行中は executeAction がキャンセルを実行ボタンともども disabled にする。
     actionBusy は準備〜確認表示中も true のため、単独では実行中とみなさない
     （確認表示中の ESC・背景クリックによるキャンセルを維持する）。 */
  if (el.dialogCancel && el.dialogCancel.disabled) return true;
  return actionBusy === true &&
    !!(el.dialogExecute && el.dialogExecute.textContent === "実行中…");
}

function handleDialogKeydown(ev) {
  if (!el.dialogOverlay || el.dialogOverlay.hidden) return;
  if (!ev) return;
  if (ev.key === "Escape") {
    if (isDialogExecuting()) return;
    closeDialog();
    return;
  }
  if (ev.key !== "Tab") return;
  var focusable = dialogFocusableElements();
  if (ev.preventDefault) ev.preventDefault();
  if (!focusable.length) return;
  var index = focusable.indexOf(document.activeElement);
  var nextIndex = 0;
  if (index === -1) {
    nextIndex = ev.shiftKey ? focusable.length - 1 : 0;
  } else if (ev.shiftKey) {
    nextIndex = (index - 1 + focusable.length) % focusable.length;
  } else {
    nextIndex = (index + 1) % focusable.length;
  }
  try { focusable[nextIndex].focus(); } catch (e) { /* ignore */ }
}

function handleDialogOverlayClick(ev) {
  if (!ev || ev.target !== el.dialogOverlay) return;
  if (isDialogExecuting()) return;
  closeDialog();
}

function showDialog() {
  if (el.dialogOverlay.hidden) {
    dialogReturnFocus = document.activeElement || null;
  }
  el.dialogOverlay.hidden = false;
  var focusable = dialogFocusableElements();
  var target = focusable.length ? focusable[0] : el.dialogCancel;
  if (target && target.focus) {
    try { target.focus(); } catch (e) { /* ignore */ }
  }
}

function closeDialog() {
  el.dialogOverlay.hidden = true;
  el.dialogExecute.disabled = false;
  el.dialogCancel.disabled = false;
  if (dialogState && dialogState.mode === "confirm") {
    actionBusy = false;
  }
  dialogState = { actionId: null, token: null, mode: "result", retryFromPrepare: false };
  if (dialogReturnFocus && dialogReturnFocus.focus) {
    try { dialogReturnFocus.focus(); } catch (e) { /* ignore */ }
  }
  dialogReturnFocus = null;
}

function openConfirmDialog(actionId, meta, prep) {
  dialogState = { actionId: actionId, token: prep.confirmToken || null, mode: "confirm", retryFromPrepare: false };
  el.dialogTitle.textContent = findActionName(actionId) + " の実行確認";
  clearNode(el.dialogBody);
  clearNode(el.dialogResult);
  el.dialogResult.hidden = true;

  var desc = prep.descriptionJa || (meta && meta.descriptionJa) ||
    "この操作を実行します。";
  el.dialogBody.appendChild(createEl("p", null, String(desc)));
  if (prep.riskJa) {
    el.dialogBody.appendChild(createEl("p", "risk-text", "リスク: " + String(prep.riskJa)));
  }
  if (meta && meta.danger) {
    el.dialogBody.appendChild(createEl("p", "muted-text", "危険度: " + dangerLabel(meta.danger)));
  }
  if (prep.expiresAt) {
    el.dialogBody.appendChild(createEl("p", "muted-text",
      "確認トークンの有効期限: " + fmtTime(prep.expiresAt)));
  }
  el.dialogBody.appendChild(createEl("p", "muted-text",
    "実行すると監査ログに記録されます。内容と影響を確認してから実行してください。"));

  el.dialogExecute.hidden = false;
  el.dialogExecute.disabled = false;
  el.dialogExecute.textContent = "実行する";
  el.dialogExecute.className =
    (meta && String(meta.danger || "").toLowerCase() === "danger") ? "btn btn-danger" : "btn btn-primary";
  el.dialogCancel.disabled = false;
  el.dialogCancel.textContent = "キャンセル";
  showDialog();
}

function openResultDialog(titleText, result, errorText, errorCode) {
  dialogState = { actionId: null, token: null, mode: "result", retryFromPrepare: false };
  el.dialogTitle.textContent = titleText;
  clearNode(el.dialogBody);
  clearNode(el.dialogResult);
  el.dialogResult.hidden = true;
  if (result) {
    el.dialogBody.appendChild(renderResultBox(result));
  } else {
    el.dialogBody.appendChild(createEl("p", "error-text", textOr(errorText, "不明なエラーです")));
    if (errorCode) {
      el.dialogBody.appendChild(createEl("p", "muted-text", "エラーコード: " + String(errorCode)));
    }
  }
  el.dialogExecute.hidden = true;
  el.dialogCancel.disabled = false;
  el.dialogCancel.textContent = "閉じる";
  showDialog();
}

function handleDialogExecuteClick() {
  if (!dialogState.actionId) return;
  if (dialogState.retryFromPrepare) {
    /* 消費済みトークンは再利用せず、prepare からやり直す */
    var retryActionId = dialogState.actionId;
    closeDialog();
    startActionFlow(retryActionId);
    return;
  }
  if (!dialogState.token) return;
  executeAction(dialogState.actionId, dialogState.token, true);
}

function executeAction(actionId, token, fromDialog) {
  if (fromDialog) {
    el.dialogExecute.disabled = true;
    el.dialogExecute.textContent = "実行中…";
    el.dialogCancel.disabled = true;
  }
  return apiPost("/api/actions/" + encodeURIComponent(actionId) + "/execute", {
    confirmToken: token
  }).then(function (data) {
    var result = (data && data.result && typeof data.result === "object") ? data.result : {
      ok: true,
      actionId: actionId,
      summaryJa: "完了しました"
    };
    if (!result.actionId) result.actionId = actionId;
    lastActionResults[actionId] = result;
    actionBusy = false;
    if (fromDialog) {
      dialogState.mode = "result";
      dialogState.token = null;
      dialogState.retryFromPrepare = false;
      el.dialogTitle.textContent = findActionName(actionId) + " の実行結果";
      clearNode(el.dialogBody);
      clearNode(el.dialogResult);
      el.dialogResult.hidden = true;
      el.dialogBody.appendChild(renderResultBox(result));
      el.dialogExecute.hidden = true;
      el.dialogCancel.disabled = false;
      el.dialogCancel.textContent = "閉じる";
      try { el.dialogCancel.focus(); } catch (e) { /* ignore */ }
    } else {
      openResultDialog(findActionName(actionId) + " の実行結果", result, null, null);
    }
    announce(textOr(result.summaryJa, "アクションが完了しました"), result.ok === false);
    renderActions();
    refreshAfterAction();
  }).catch(function (err) {
    actionBusy = false;
    var msg = errorMessageOf(err);
    if (fromDialog) {
      dialogState.mode = "confirm";
      /* トークンは実行前に消費済みのため再利用しない。再試行は prepare からやり直す。 */
      dialogState.token = null;
      dialogState.retryFromPrepare = true;
      el.dialogExecute.disabled = false;
      el.dialogExecute.textContent = "再試行する";
      el.dialogCancel.disabled = false;
      clearNode(el.dialogResult);
      el.dialogResult.hidden = false;
      el.dialogResult.appendChild(createEl("p", "error-text", "実行に失敗しました: " + msg));
      el.dialogResult.appendChild(createEl("p", "muted-text", "再試行する場合は確認をやり直します。"));
      if (err && err.errorCode) {
        el.dialogResult.appendChild(createEl("p", "muted-text",
          "エラーコード: " + String(err.errorCode)));
      }
    } else {
      openResultDialog("実行に失敗しました", null, msg, err ? err.errorCode : null);
    }
    announce("実行に失敗しました: " + msg, true);
    refreshAfterAction();
  });
}

function startActionFlow(actionId) {
  if (!actionId) return;
  if (actionBusy) {
    announce("別のアクションを実行中です。完了後に再試行してください。", true);
    return;
  }
  /* 実行可否を再確認（キャッシュが古い場合に備える） */
  var meta = findAction(actionId);
  if (meta && meta.available === false) {
    announce("このアクションは現在実行できません。" +
      (meta.unavailableReason ? (" " + String(meta.unavailableReason)) : ""), true);
    return;
  }
  actionBusy = true;
  announce("アクションの準備中です: " + findActionName(actionId));
  apiPost("/api/actions/" + encodeURIComponent(actionId) + "/prepare", {}).then(function (prep) {
    var requiresConfirm = meta ? (meta.requiresConfirm === true) : true;
    if (!requiresConfirm) {
      executeAction(actionId, prep.confirmToken || null, false);
      return;
    }
    openConfirmDialog(actionId, meta, prep);
  }).catch(function (err) {
    actionBusy = false;
    var msg = errorMessageOf(err);
    openResultDialog("実行できませんでした", null, msg, err ? err.errorCode : null);
    announce("実行できませんでした: " + msg, true);
    refreshAfterAction();
  });
}

/* ---------------- 監査 ---------------- */
function loadAudit() {
  return apiGet("/api/audit?limit=100").then(function (data) {
    var entries = Array.isArray(data.entries) ? data.entries : [];
    renderAudit(entries);
  }).catch(function (err) {
    if (!err || err.status !== 401) {
      announce("監査ログの取得に失敗しました: " + errorMessageOf(err));
    }
  });
}

function renderAudit(entries) {
  clearNode(el.auditList);
  if (!entries.length) {
    el.auditList.appendChild(createEl("p", "muted-text", "監査ログはまだありません。"));
    return;
  }
  for (var i = 0; i < entries.length; i++) {
    (function (entry) {
      var e = entry || {};
      var row = createEl("div", "audit-row");
      row.appendChild(createEl("span", "log-time", fmtTime(e.at)));
      row.appendChild(createEl("span", "mono", textOr(e.actionId, "--")));
      row.appendChild(createEl("span", "badge badge-info", textOr(e.phase, "--")));
      if (e.ok === true) {
        row.appendChild(createEl("span", "badge badge-ok-tint", "成功"));
      } else if (e.ok === false) {
        row.appendChild(createEl("span", "badge badge-error", "失敗"));
      } else {
        row.appendChild(createEl("span", "badge badge-gray", "不明"));
      }
      row.appendChild(createEl("span", "muted-text",
        (e.durationMs === null || e.durationMs === undefined) ? "--" : (String(e.durationMs) + " ms")));
      if (e.leaseId) {
        row.appendChild(createEl("span", "muted-text mono", "lease: " + String(e.leaseId)));
      }
      if (e.errorCode) {
        row.appendChild(createEl("span", "error-text", String(e.errorCode)));
      }
      if (e.summaryJa) {
        row.appendChild(createEl("div", "audit-summary", String(e.summaryJa)));
      }
      var subParts = [];
      if (e.actor) subParts.push("actor: " + String(e.actor));
      if (e.coordOwner) subParts.push("owner: " + String(e.coordOwner));
      if (e.leaseAcquired !== undefined && e.leaseAcquired !== null) {
        subParts.push("lease取得: " + (e.leaseAcquired ? "あり" : "なし"));
      }
      if (e.leaseReleased !== undefined && e.leaseReleased !== null) {
        subParts.push("lease解放: " + (e.leaseReleased ? "あり" : "なし"));
      }
      if (subParts.length) {
        row.appendChild(createEl("div", "audit-sub muted-text", subParts.join(" / ")));
      }
      el.auditList.appendChild(row);
    })(entries[i]);
  }
}

/* ---------------- SSE / ポーリング ---------------- */
function updateSseStatus(kind, text) {
  if (!el.sseDot || !el.sseText) return;
  el.sseDot.className = "dot " + (kind === "on" ? "dot-on" :
    (kind === "wait" ? "dot-wait" : "dot-off"));
  el.sseText.textContent = text;
}

function parseEvent(ev) {
  return parseJsonSafe(ev ? ev.data : null);
}

function unwrapState(data) {
  if (data && typeof data === "object" && data.server === undefined &&
      data.state && typeof data.state === "object") {
    return data.state;
  }
  return data;
}

function pollTick() {
  if (authExpired) {
    stopPolling();
    return;
  }
  fetchState();
  pollAppendLogs();
}

function startPolling() {
  if (pollTimer || authExpired) return;
  pollTimer = setInterval(pollTick, 5000);
  pollTick();
}

function stopPolling() {
  if (pollTimer) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
}

function scheduleReconnect() {
  if (reconnectTimer || authExpired) return;
  reconnectTimer = setTimeout(function () {
    reconnectTimer = null;
    connectSSE();
  }, 5000);
}

function stopReconnect() {
  if (reconnectTimer) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
}

function handleSSEError() {
  sseConnected = false;
  if (!authExpired) {
    updateSseStatus("off", "SSE: 切断（ポーリング中）");
  }
  if (sse) {
    try { sse.close(); } catch (e) { /* ignore */ }
    sse = null;
  }
  startPolling();
  scheduleReconnect();
}

function connectSSE() {
  if (authExpired || sse) return;
  if (typeof EventSource === "undefined") {
    updateSseStatus("wait", "SSE: ポーリング中");
    startPolling();
    return;
  }
  try {
    sse = new EventSource("/api/events");
  } catch (e) {
    updateSseStatus("off", "SSE: 切断（ポーリング中）");
    startPolling();
    scheduleReconnect();
    return;
  }
  sse.addEventListener("open", function () {
    sseConnected = true;
    lastSSEMessageAt = Date.now();
    updateSseStatus("on", "SSE: 接続中");
    stopPolling();
  });
  sse.addEventListener("state", function (ev) {
    lastSSEMessageAt = Date.now();
    var data = parseEvent(ev);
    if (data) applyState(unwrapState(data));
  });
  sse.addEventListener("log", function (ev) {
    lastSSEMessageAt = Date.now();
    var data = parseEvent(ev);
    if (!data) return;
    var recs = Array.isArray(data) ? data :
      (Array.isArray(data.records) ? data.records : []);
    if (recs.length) appendLogRecords(recs);
  });
  sse.addEventListener("action", function (ev) {
    lastSSEMessageAt = Date.now();
    var data = parseEvent(ev);
    if (!data) return;
    var msg = "アクション: " + textOr(data.actionId, "--") + " " +
      (data.ok === true ? "成功" : (data.ok === false ? "失敗" : "")) +
      (data.summaryJa ? (" - " + String(data.summaryJa)) : "");
    announce(msg, data.ok === false);
    loadAudit();
  });
  sse.onerror = function () {
    handleSSEError();
  };
}

/* ---------------- タブ ---------------- */
function switchTab(name) {
  currentTab = name;
  for (var i = 0; i < tabButtons.length; i++) {
    var btn = tabButtons[i];
    var selected = btn.dataset.tab === name;
    btn.setAttribute("aria-selected", selected ? "true" : "false");
    if (selected) btn.classList.add("is-active");
    else btn.classList.remove("is-active");
    var panel = byId("tab-" + btn.dataset.tab);
    if (panel) panel.hidden = !selected;
  }
  if (name === "errors") loadErrors();
  else if (name === "actions") loadActions();
  else if (name === "audit") loadAudit();
  else if (name === "overview") loadOverviewEvents();
  else if (name === "logs" && !logsLoadedOnce) fetchLogs();
}

/* ---------------- 全体更新 ---------------- */
function refreshAll(manual) {
  fetchMeta();
  fetchState();
  fetchLogs();
  loadErrors();
  loadActions();
  loadAudit();
  loadOverviewEvents();
  if (manual) announce("最新状態に更新しました。");
}

/* ---------------- 初期化 ---------------- */
function init() {
  el.metaTarget = byId("meta-target");
  el.metaVersion = byId("meta-version");
  el.serverBadge = byId("server-badge");
  el.playerCount = byId("player-count");
  el.sseDot = byId("sse-dot");
  el.sseText = byId("sse-text");
  el.lastUpdated = byId("last-updated");
  el.btnTheme = byId("btn-theme");
  el.btnRefresh = byId("btn-refresh");
  el.authBanner = byId("auth-banner");
  el.ownerBanner = byId("owner-banner");
  el.summaryBanner = byId("summary-banner");
  el.bannerText = byId("banner-text");
  el.bannerTop = byId("banner-top");
  el.overviewCards = byId("overview-cards");
  el.systemCharts = byId("system-charts");
  el.systemMetrics = byId("system-metrics");
  el.overviewErrors = byId("overview-errors");
  el.overviewEvents = byId("overview-events");
  el.logSource = byId("log-source");
  el.logSearch = byId("log-search");
  el.logErrorsOnly = byId("log-errors-only");
  el.logFollow = byId("log-follow");
  el.btnLogRefresh = byId("btn-log-refresh");
  el.logPending = byId("log-pending");
  el.logCount = byId("log-count");
  el.logList = byId("log-list");
  el.errorPanel = byId("error-panel");
  el.errorPanelBody = byId("error-panel-body");
  el.btnPanelClose = byId("btn-panel-close");
  el.btnErrorsRefresh = byId("btn-errors-refresh");
  el.errorsCount = byId("errors-count");
  el.errorList = byId("error-list");
  el.errorDetail = byId("error-detail");
  el.errorDetailBody = byId("error-detail-body");
  el.errorDetailTitle = byId("error-detail-title");
  el.btnDetailClose = byId("btn-detail-close");
  el.btnActionsRefresh = byId("btn-actions-refresh");
  el.actionList = byId("action-list");
  el.btnAuditRefresh = byId("btn-audit-refresh");
  el.auditList = byId("audit-list");
  el.liveRegion = byId("live-region");
  el.liveAlert = byId("live-alert");
  el.dialogOverlay = byId("dialog-overlay");
  el.dialogTitle = byId("dialog-title");
  el.dialogBody = byId("dialog-body");
  el.dialogResult = byId("dialog-result");
  el.dialogCancel = byId("dialog-cancel");
  el.dialogExecute = byId("dialog-execute");

  var tabNodeList = document.querySelectorAll(".tab-btn");
  tabButtons = [];
  for (var ti = 0; ti < tabNodeList.length; ti++) tabButtons.push(tabNodeList[ti]);

  var levelNodeList = document.querySelectorAll(".level-btn");
  levelButtons = [];
  for (var li = 0; li < levelNodeList.length; li++) levelButtons.push(levelNodeList[li]);

  /* タブ */
  for (var t = 0; t < tabButtons.length; t++) {
    (function (btn) {
      btn.addEventListener("click", function () {
        switchTab(btn.dataset.tab);
      });
      btn.addEventListener("keydown", function (ev) {
        if (ev.key !== "ArrowRight" && ev.key !== "ArrowLeft") return;
        var idx = tabButtons.indexOf(btn);
        var next = ev.key === "ArrowRight" ?
          (idx + 1) % tabButtons.length :
          (idx - 1 + tabButtons.length) % tabButtons.length;
        switchTab(tabButtons[next].dataset.tab);
        tabButtons[next].focus();
      });
    })(tabButtons[t]);
  }

  /* テーマ（保存済みを適用し、ボタンで切替） */
  applyTheme(loadStoredTheme(), false);
  if (el.btnTheme) {
    el.btnTheme.addEventListener("click", function () {
      toggleTheme();
    });
  }

  /* ヘッダ更新 */
  el.btnRefresh.addEventListener("click", function () {
    refreshAll(true);
  });

  /* ログ絞り込み */
  for (var b = 0; b < levelButtons.length; b++) {
    (function (btn) {
      btn.addEventListener("click", function () {
        filters.level = btn.dataset.level || "";
        for (var j = 0; j < levelButtons.length; j++) {
          if (levelButtons[j] === btn) levelButtons[j].classList.add("is-active");
          else levelButtons[j].classList.remove("is-active");
        }
        fetchLogs();
      });
    })(levelButtons[b]);
  }

  el.logSource.addEventListener("change", function () {
    filters.source = el.logSource.value;
    fetchLogs();
  });

  el.logSearch.addEventListener("input", function () {
    if (searchTimer) clearTimeout(searchTimer);
    searchTimer = setTimeout(function () {
      filters.q = el.logSearch.value.trim().slice(0, 256);
      fetchLogs();
    }, 300);
  });

  el.logErrorsOnly.addEventListener("change", function () {
    filters.errorsOnly = el.logErrorsOnly.checked;
    fetchLogs();
  });

  el.logFollow.addEventListener("change", function () {
    filters.follow = el.logFollow.checked;
    if (filters.follow) {
      pendingCount = 0;
      updatePendingText();
      fetchLogs();
    }
  });

  el.btnLogRefresh.addEventListener("click", function () {
    fetchLogs();
  });

  el.btnPanelClose.addEventListener("click", function () {
    el.errorPanel.hidden = true;
    currentPanelFp = null;
    clearSelectedLogRow();
  });

  /* エラー・操作・監査の再読込 */
  el.btnErrorsRefresh.addEventListener("click", function () {
    loadErrors();
  });
  el.btnDetailClose.addEventListener("click", function () {
    el.errorDetail.hidden = true;
    selectedErrorFp = null;
    renderErrorList();
  });
  el.btnActionsRefresh.addEventListener("click", function () {
    loadActions();
  });
  el.btnAuditRefresh.addEventListener("click", function () {
    loadAudit();
    announce("操作履歴を更新しました。");
  });

  /* ダイアログ */
  el.dialogCancel.addEventListener("click", function () {
    closeDialog();
  });
  el.dialogExecute.addEventListener("click", handleDialogExecuteClick);
  el.dialogOverlay.addEventListener("click", handleDialogOverlayClick);
  document.addEventListener("keydown", handleDialogKeydown);

  /* 初期読込と SSE 接続 */
  refreshAll(false);
  connectSSE();

  /* SSE 無音時の見張り（state イベントが長く途絶えたらポーリングへ） */
  setInterval(function () {
    if (sseConnected && lastSSEMessageAt > 0 &&
        (Date.now() - lastSSEMessageAt) > 30000) {
      handleSSEError();
    }
  }, 5000);
}

if (document.readyState === "loading") {
  document.addEventListener("DOMContentLoaded", init);
} else {
  init();
}
