import { MAGIC_FM3D, MAGIC_FMA2, decodeFm3d, decodeFma2, javaStringHash32 } from './codecs.js';
import { createRenderer3D } from './renderer3d.js';
import { createRenderer2D } from './renderer2d.js';
import { createJukeboxController } from './jukebox.js';

const MAX_SUBSCRIBE_RADIUS = 12;
const SUBSCRIBE_THROTTLE_MS = 320; // server allows max 4 requests/sec; headroom avoids boundary jitter
const MAX_CHAT_LINES = 120;
const MAX_KNOWN_ACTOR_NAMES = 512;
const WHISPER_TARGETS_DEBOUNCE_MS = 2000;

const state = {
  me: null,
  world: 'world',
  worlds: ['world', 'world_nether', 'world_the_end'],
  mode: '3D',
  webgl2Supported: true,
  actors: [],
  actorMeta: new Map(), // uuid -> { name, world, approximate, inParty, self }
  knownActorNames: new Map(), // uuid -> mcName (bounded LRU)
  parties: [],
  events: [],
  jukebox: [],
  chunkRevisions: {},
  pov: null, // { targetUuid, mode }
  chatMode: 'chat',
  emojis: [],
  emojiCatalogVersion: '',
  whisperTargets: [],
  whisperTargetsInFlight: false,
  whisperTargetsPending: false,
  whisperTargetsLastFetchMs: 0,
  whisperTargetsTimer: 0,
  lastWhisperFrom: '',
  activeTab: 'players',
  unreadChatCount: 0,
  chatHistoryLoaded: false,
  renderedChatKeys: new Set(),
  ws: null,
  wsRetries: 0,
  wsClosedIntentionally: false,
  lastSubscribeMs: 0,
  pendingSubscribeTimer: 0,
  pendingSubscribeTarget: null,
  lastSubscribeKey: '',
  subscribeRateLimitRetries: 0,
  subscribeRetryTimer: 0,
  pingSentAtMs: new Map(),
};

const els = {
  worldSelect: document.getElementById('world-select'),
  btnMode3d: document.getElementById('btn-mode-3d'),
  btnMode2d: document.getElementById('btn-mode-2d'),
  netherSliceWrap: document.getElementById('nether-slice-wrap'),
  netherYSlider: document.getElementById('nether-y-slider'),
  netherYValue: document.getElementById('nether-y-value'),
  coordsReadout: document.getElementById('coords-readout'),
  wsStatus: document.getElementById('ws-status'),
  viewerName: document.getElementById('viewer-name'),
  btnPanelToggle: document.getElementById('btn-panel-toggle'),
  btnLogout: document.getElementById('btn-logout'),
  viewport3d: document.getElementById('viewport-3d'),
  viewport2d: document.getElementById('viewport-2d'),
  hudBanner: document.getElementById('hud-banner'),
  povHud: document.getElementById('pov-hud'),
  povLabel: document.getElementById('pov-label'),
  btnPovExit: document.getElementById('btn-pov-exit'),
  renderStats: document.getElementById('render-stats'),
  mapGuideDrag: document.getElementById('map-guide-drag'),
  sidePanel: document.getElementById('side-panel'),
  playerCount: document.getElementById('player-count'),
  playerList: document.getElementById('player-list'),
  partySummary: document.getElementById('party-summary'),
  partyList: document.getElementById('party-list'),
  eventFilter: document.getElementById('event-filter'),
  eventList: document.getElementById('event-list'),
  jukeboxStatus: document.getElementById('jukebox-status'),
  jukeboxCover: document.getElementById('jukebox-cover'),
  jukeboxTitle: document.getElementById('jukebox-title'),
  jukeboxSub: document.getElementById('jukebox-sub'),
  jukeboxCompat: document.getElementById('jukebox-compat-note'),
  jukeboxToggle: document.getElementById('btn-jukebox-toggle'),
  jukeboxVolume: document.getElementById('jukebox-volume'),
  jukeboxList: document.getElementById('jukebox-list'),
  chatLog: document.getElementById('chat-log'),
  btnChatMode: document.getElementById('btn-chat-mode'),
  btnWhisperMode: document.getElementById('btn-whisper-mode'),
  chatForm: document.getElementById('chat-form'),
  whisperTarget: document.getElementById('whisper-target'),
  whisperTargetWrap: document.getElementById('whisper-target-wrap'),
  whisperTargetList: document.getElementById('whisper-target-list'),
  chatInput: document.getElementById('chat-input'),
  btnChatSend: document.getElementById('btn-chat-send'),
  btnEmojiPicker: document.getElementById('btn-emoji-picker'),
  emojiPickerPopover: document.getElementById('emoji-picker-popover'),
  emojiSearch: document.getElementById('emoji-search'),
  emojiGrid: document.getElementById('emoji-grid'),
  chatUnreadBadge: document.getElementById('chat-unread-badge'),
};

const dockTabEls = {
  players: document.getElementById('tab-players'),
  party: document.getElementById('tab-party'),
  events: document.getElementById('tab-events'),
  jukebox: document.getElementById('tab-jukebox'),
  chat: document.getElementById('tab-chat'),
};

const dockPaneEls = {
  players: document.getElementById('pane-players'),
  party: document.getElementById('pane-party'),
  events: document.getElementById('pane-events'),
  jukebox: document.getElementById('pane-jukebox'),
  chat: document.getElementById('pane-chat'),
};

let r3d = null;
let r2d = null;
let jukeboxCtrl = null;
let bannerTimer = 0;

function showBanner(message, timeoutMs = 5000) {
  if (!els.hudBanner) return;
  els.hudBanner.textContent = message;
  els.hudBanner.hidden = false;
  if (bannerTimer) window.clearTimeout(bannerTimer);
  if (timeoutMs > 0) {
    bannerTimer = window.setTimeout(() => {
      els.hudBanner.hidden = true;
    }, timeoutMs);
  }
}

function setWsBadge(kind, text) {
  if (!els.wsStatus) return;
  els.wsStatus.className = `status-pill is-${kind}`;
  els.wsStatus.textContent = text;
}

async function apiGetJson(url) {
  const res = await fetch(url, { credentials: 'same-origin' });
  if (res.status === 401 || res.status === 403) {
    window.location.assign('/map/login?error=unauthorized');
    throw new Error(`Auth required (${res.status})`);
  }
  if (!res.ok) {
    throw new Error(`HTTP ${res.status} for ${url}`);
  }
  return res.json();
}

async function apiPostJson(url, payload) {
  const res = await fetch(url, {
    method: 'POST',
    credentials: 'same-origin',
    headers: {
      'Content-Type': 'application/json',
      'X-Fugu-CSRF': '1',
    },
    body: JSON.stringify(payload),
  });
  if (res.status === 401) {
    window.location.assign('/map/login?error=revoked');
    throw new Error('Session revoked');
  }
  return res;
}

function isWebOnlyNotice(value) {
  return value === true || value === 'true';
}

function showChatError(status) {
  const messages = {
    429: '送信が集中しています。少し待ってから再試行してください（レート制限）。',
    403: '送信できません（ミュートまたは利用制限の可能性があります）。',
    404: '宛先プレイヤーが見つかりませんでした。',
    400: 'メッセージまたは宛先が不正です。内容を確認してください。',
    503: 'チャットサービスが利用できません。しばらく待ってから再試行してください。',
  };
  showBanner(messages[status] || `送信に失敗しました (${status})`);
}

function chatKeyOf(entry) {
  if (!entry || typeof entry !== 'object') return '';
  const source = entry.source || 'MC';
  const senderName = entry.senderName || 'Player';
  return `${source}|${senderName}|${entry.message || ''}|${entry.timestampMs ?? ''}`;
}

function rememberRenderedChatKey(key) {
  if (!key) return;
  while (state.renderedChatKeys.size >= 500) {
    const oldest = state.renderedChatKeys.values().next().value;
    if (oldest === undefined) break;
    state.renderedChatKeys.delete(oldest);
  }
  state.renderedChatKeys.add(key);
}

function syncWhisperTargetVisibility(visible) {
  if (els.whisperTargetWrap) els.whisperTargetWrap.hidden = !visible;
  if (els.whisperTarget) els.whisperTarget.hidden = !visible;
}

// B-242h W3: the submit button names the active mode (API/payload unchanged).
function syncChatSendLabel() {
  if (!els.btnChatSend) return;
  els.btnChatSend.textContent = state.chatMode === 'whisper' ? '囁き送信' : '送信';
}

function setSidePanelCollapsed(collapsed) {
  if (els.sidePanel) {
    els.sidePanel.classList.toggle('is-collapsed', collapsed);
    els.sidePanel.inert = collapsed;
    els.sidePanel.setAttribute('aria-hidden', String(collapsed));
  }
  if (els.btnPanelToggle) {
    els.btnPanelToggle.setAttribute('aria-expanded', String(!collapsed));
    els.btnPanelToggle.textContent = collapsed ? 'パネル開く' : 'パネル格納';
  }
}

function switchDockTab(tabName, { expandDock = false } = {}) {
  const tabOrder = ['players', 'party', 'events', 'jukebox', 'chat'];
  if (!tabOrder.includes(tabName)) return;
  state.activeTab = tabName;
  for (const name of tabOrder) {
    const isActive = name === tabName;
    const tabEl = dockTabEls[name];
    const paneEl = dockPaneEls[name];
    if (tabEl) {
      tabEl.classList.toggle('is-active', isActive);
      tabEl.setAttribute('aria-selected', String(isActive));
      tabEl.tabIndex = isActive ? 0 : -1;
    }
    if (paneEl) paneEl.hidden = !isActive;
  }
  if (tabName === 'chat') {
    state.unreadChatCount = 0;
    if (els.chatUnreadBadge) {
      els.chatUnreadBadge.hidden = true;
      els.chatUnreadBadge.textContent = '0';
    }
  } else if (els.emojiPickerPopover) {
    els.emojiPickerPopover.hidden = true;
  }
  if (expandDock) setSidePanelCollapsed(false);
}

function setWhisperModeTarget(name) {
  state.chatMode = 'whisper';
  els.btnWhisperMode?.classList.add('is-active');
  els.btnChatMode?.classList.remove('is-active');
  if (els.whisperTarget) {
    els.whisperTarget.value = name || '';
  }
  syncWhisperTargetVisibility(true);
  syncChatSendLabel();
  switchDockTab('chat', { expandDock: true });
  els.chatInput?.focus();
}

function renderWhisperTargetList() {
  const list = els.whisperTargetList;
  if (!list) return;
  const frag = document.createDocumentFragment();
  for (const target of state.whisperTargets) {
    if (!target || typeof target.name !== 'string' || !target.name.trim()) continue;
    const opt = document.createElement('option');
    opt.value = target.name;
    opt.textContent = target.viewingWeb
      ? `${target.name} (Web閲覧中)`
      : (target.onlineMc ? `${target.name} (MCオンライン)` : target.name);
    frag.appendChild(opt);
  }
  list.replaceChildren(frag);
}

function scheduleWhisperTargetsRefresh(delayMs) {
  if (state.whisperTargetsTimer) return;
  state.whisperTargetsTimer = window.setTimeout(() => {
    state.whisperTargetsTimer = 0;
    loadWhisperTargets();
  }, Math.max(0, delayMs));
}

async function loadWhisperTargets() {
  if (state.whisperTargetsInFlight) {
    state.whisperTargetsPending = true;
    return;
  }
  const now = Date.now();
  if (state.whisperTargetsLastFetchMs) {
    const elapsed = now - state.whisperTargetsLastFetchMs;
    if (elapsed < WHISPER_TARGETS_DEBOUNCE_MS) {
      scheduleWhisperTargetsRefresh(WHISPER_TARGETS_DEBOUNCE_MS - elapsed);
      return;
    }
  }
  state.whisperTargetsInFlight = true;
  state.whisperTargetsLastFetchMs = Date.now();
  try {
    const data = await apiGetJson('/map/api/whisper/targets');
    if (data && Array.isArray(data.targets)) {
      const seen = new Set();
      const targets = [];
      for (const t of data.targets) {
        if (!t || typeof t.name !== 'string') continue;
        const name = t.name.trim();
        if (!name || seen.has(name.toLowerCase())) continue;
        seen.add(name.toLowerCase());
        targets.push({ name, onlineMc: Boolean(t.onlineMc), viewingWeb: Boolean(t.viewingWeb) });
      }
      state.whisperTargets = targets;
      renderWhisperTargetList();
    }
  } catch (_err) {
    // Keep the previous candidate list when the refresh fails.
  } finally {
    state.whisperTargetsInFlight = false;
    if (state.whisperTargetsPending) {
      state.whisperTargetsPending = false;
      scheduleWhisperTargetsRefresh(0);
    }
  }
}

function insertEmojiAlias(alias) {
  const input = els.chatInput;
  if (!input || !alias) return;
  const token = `:${alias}:`;
  const value = input.value || '';
  const start = typeof input.selectionStart === 'number' ? input.selectionStart : value.length;
  const end = typeof input.selectionEnd === 'number' ? input.selectionEnd : value.length;
  const before = value.slice(0, start);
  const after = value.slice(end);
  const prefixSpace = before && !/\s$/.test(before) ? ' ' : '';
  const suffixSpace = after && !/^\s/.test(after) ? ' ' : '';
  const inserted = `${prefixSpace}${token}${suffixSpace}`;
  input.value = `${before}${inserted}${after}`;
  const cursor = before.length + inserted.length;
  try {
    input.setSelectionRange(cursor, cursor);
  } catch (_err) {
    // Cursor placement is best-effort.
  }
  input.focus();
}

function renderEmojiGrid(query) {
  const grid = els.emojiGrid;
  if (!grid) return;
  const q = String(query || '').trim().toLowerCase();
  const filtered = state.emojis.filter((e) => {
    if (!q) return true;
    return String(e.name || '').toLowerCase().includes(q) || String(e.alias || '').toLowerCase().includes(q);
  });
  const frag = document.createDocumentFragment();
  if (filtered.length === 0) {
    const empty = document.createElement('div');
    empty.className = 'emoji-empty';
    empty.textContent = state.emojis.length > 0 ? '検索条件に一致する絵文字はありません' : '利用可能な絵文字はありません';
    frag.appendChild(empty);
  } else {
    for (const entry of filtered) {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'emoji-picker-item';
      btn.title = `:${entry.alias}:`;
      // Full alias is also exposed to keyboard/screen-reader focus (title
      // alone is hover-only); the DOM contract (class/title) is unchanged.
      btn.setAttribute('aria-label', `絵文字 :${entry.alias}: を挿入`);
      const img = document.createElement('img');
      img.className = 'emoji-picker-img';
      img.alt = `:${entry.name}:`;
      img.loading = 'lazy';
      img.decoding = 'async';
      img.src = `/map/api/emojis/${encodeURIComponent(entry.id)}`;
      img.addEventListener('error', () => {
        const fallback = document.createElement('span');
        fallback.className = 'emoji-picker-fallback';
        fallback.setAttribute('aria-hidden', 'true');
        fallback.title = `未対応の絵文字 :${entry.alias}:`;
        fallback.textContent = '未対応';
        img.replaceWith(fallback);
      });
      const label = document.createElement('span');
      label.className = 'emoji-picker-label';
      label.title = `:${entry.alias}:`;
      label.textContent = `:${entry.alias}:`;
      btn.appendChild(img);
      btn.appendChild(label);
      btn.addEventListener('click', () => {
        insertEmojiAlias(entry.alias);
        if (els.emojiPickerPopover) els.emojiPickerPopover.hidden = true;
      });
      frag.appendChild(btn);
    }
  }
  grid.replaceChildren(frag);
}

async function loadEmojis() {
  try {
    const data = await apiGetJson('/map/api/emojis');
    if (!data || !Array.isArray(data.emojis)) return;
    const validated = [];
    for (const e of data.emojis) {
      if (!e || typeof e !== 'object') continue;
      const id = String(e.id || '');
      const name = String(e.name || '');
      const alias = String(e.alias || name);
      if (!/^\d{17,20}$/.test(id)) continue;
      if (!/^[A-Za-z0-9_]{2,32}$/.test(name) || !/^[A-Za-z0-9_]{2,32}$/.test(alias)) continue;
      validated.push({ id, name, alias, animated: Boolean(e.animated) });
    }
    state.emojis = validated;
    state.emojiCatalogVersion = typeof data.version === 'string' ? data.version : '';
    renderEmojiGrid(els.emojiSearch?.value || '');
  } catch (_err) {
    // Keep the previous emoji list when the refresh fails.
  }
}

function sendWsJson(obj) {
  if (state.ws && state.ws.readyState === WebSocket.OPEN) {
    state.ws.send(JSON.stringify(obj));
    return true;
  }
  return false;
}

function scheduleChunkSubscription(cx, cz, { isRetry = false } = {}) {
  const radius = state.mode === '3D' ? MAX_SUBSCRIBE_RADIUS : 8;
  const key = `${state.world}:${cx}:${cz}:${radius}`;
  if (!isRetry) {
    if (state.subscribeRetryTimer) {
      window.clearTimeout(state.subscribeRetryTimer);
      state.subscribeRetryTimer = 0;
    }
    if (key !== state.lastSubscribeKey) {
      state.subscribeRateLimitRetries = 0;
    }
  }
  if (key === state.lastSubscribeKey && !state.pendingSubscribeTimer) {
    return;
  }
  state.pendingSubscribeTarget = { world: state.world, cx, cz, radius, key };
  const emit = () => {
    state.pendingSubscribeTimer = 0;
    const target = state.pendingSubscribeTarget;
    state.pendingSubscribeTarget = null;
    if (!target || target.key === state.lastSubscribeKey) {
      return;
    }
    const sent = sendWsJson({
      type: 'subscribe_chunks',
      world: target.world,
      cx: target.cx,
      cz: target.cz,
      radius: target.radius,
    });
    if (sent) {
      state.lastSubscribeMs = Date.now();
      state.lastSubscribeKey = target.key;
    }
  };
  const elapsed = Date.now() - state.lastSubscribeMs;
  if (elapsed >= SUBSCRIBE_THROTTLE_MS) {
    if (state.pendingSubscribeTimer) {
      window.clearTimeout(state.pendingSubscribeTimer);
      state.pendingSubscribeTimer = 0;
    }
    emit();
  } else if (!state.pendingSubscribeTimer) {
    state.pendingSubscribeTimer = window.setTimeout(emit, SUBSCRIBE_THROTTLE_MS - elapsed);
  }
}

function updateWorldControls() {
  if (els.renderStats) els.renderStats.setAttribute('data-sections', '0');
  const isNether = state.world.toLowerCase().includes('nether');
  if (els.netherSliceWrap) { // manual Nether Y slice slider
    els.netherSliceWrap.hidden = !isNether || state.mode !== '3D';
  }
  if (r3d) {
    r3d.setWorld(state.world);
    r3d.setMaxSliceY(isNether ? Number(els.netherYSlider?.value || 122) : 1e6);
  }
  r2d?.setWorld(state.world);
  renderPlayers();
  r3d?.updateMarkers(state.events, state.jukebox);
  r2d?.updateState({ actors: state.actors, events: state.events, jukeboxes: state.jukebox });
  state.lastSubscribeKey = '';
  state.subscribeRateLimitRetries = 0;
  if (state.subscribeRetryTimer) {
    window.clearTimeout(state.subscribeRetryTimer);
    state.subscribeRetryTimer = 0;
  }
  const center = state.mode === '3D' && r3d ? r3d.getCenter() : r2d?.getCenter() || { x: 0, z: 0 };
  scheduleChunkSubscription(Math.floor(center.x / 16), Math.floor(center.z / 16));
}

function setViewMode(nextMode) {
  if (nextMode === '3D' && !state.webgl2Supported) {
    showBanner('この端末・ブラウザは WebGL2 に非対応のため 2D マップを表示しています。');
    nextMode = '2D';
  }
  state.mode = nextMode;
  const is3d = nextMode === '3D';
  els.btnMode3d?.classList.toggle('is-active', is3d);
  els.btnMode2d?.classList.toggle('is-active', !is3d);
  els.btnMode3d?.setAttribute('aria-pressed', String(is3d));
  els.btnMode2d?.setAttribute('aria-pressed', String(!is3d));
  if (!is3d && state.pov) {
    stopPov(true);
  }
  const center = is3d ? r2d?.getCenter() : r3d?.getCenter(); // sync viewport center across 2D/3D
  r3d?.setActive(is3d);
  r2d?.setActive(!is3d);
  if (center) {
    if (is3d) r3d?.setCenter(center.x, center.z);
    else r2d?.setCenter(center.x, center.z);
  }
  if (!is3d && els.coordsReadout) {
    // B-242i W1: show the 2D cursor label immediately on switching to 2D so a
    // stale 3D 視点 readout never lingers before the first cursor move.
    const cursorCenter = r2d?.getCenter();
    if (cursorCenter) {
      els.coordsReadout.textContent = `カーソル X: ${Math.round(cursorCenter.x)} Z: ${Math.round(cursorCenter.z)}`;
    }
  }
  // updateWorldControls re-renders the player list, so the 1P/3P disabled
  // state (B-242h W2) always follows the current 2D/3D mode.
  updateWorldControls();
  if (els.renderStats) {
    // B-242i W2: player-facing hint text; diagnostics live in data attributes.
    els.renderStats.setAttribute('data-mode', state.mode);
    els.renderStats.textContent = is3d
      ? 'ドラッグ: 回転 / ホイール: 拡大縮小'
      : 'ドラッグ: 移動 / ホイール: 拡大縮小';
  }
  if (els.mapGuideDrag) {
    els.mapGuideDrag.textContent = is3d
      ? 'ドラッグで回転、ホイールで拡大・縮小します。'
      : 'ドラッグで移動、ホイールで拡大・縮小します。';
  }
}

function startPov(targetUuid, mode) {
  if (state.mode !== '3D' || !r3d) {
    setViewMode('3D');
    if (state.mode !== '3D') return;
  }
  state.pov = { targetUuid, mode };
  r3d.setPov(targetUuid, mode);
  sendWsJson({ type: 'pov_start', targetUuid, mode });
  const meta = state.actorMeta.get(targetUuid);
  if (els.povLabel) { // display target name safely via textContent
    const labelName = meta?.name || state.knownActorNames.get(targetUuid) || targetUuid.slice(0, 8);
    els.povLabel.textContent = `${mode} 視点: ${labelName}`;
  }
  if (els.povHud) els.povHud.hidden = false;
}

function stopPov(notifyServer = true) {
  if (!state.pov) return;
  state.pov = null;
  r3d?.clearPov(true);
  if (els.povHud) els.povHud.hidden = true;
  if (notifyServer) { // send pov_stop when user exits POV
    sendWsJson({ type: 'pov_stop' });
  }
}

function povRevokedReasonLabel(reason) {
  const labels = {
    visibility_changed: '公開設定の変更',
    target_offline: '対象の退出',
    restricted_world: '制限ワールドへ移動',
    unauthorized: '権限不足',
    party_left: 'パーティ脱退',
    session_revoked: '認証失効',
  };
  return Object.hasOwn(labels, reason) ? labels[reason] : reason;
}

function handlePovRevoked(msg) {
  state.pov = null;
  r3d?.clearPov(true);
  if (els.povHud) els.povHud.hidden = true;
  const reason = msg?.reason ? `（${povRevokedReasonLabel(String(msg.reason))}）` : '';
  showBanner(`視点視聴の権限が解除されたため安全視点へ戻りました${reason}`);
}

function renderPlayers() {
  const list = els.playerList;
  if (!list) return;
  const visible = state.actors.filter(
    (a) => a.restrictedBadge || a.mappedWorld === false || !a.world || a.world === state.world
  );
  if (els.playerCount) els.playerCount.textContent = String(visible.length);
  const frag = document.createDocumentFragment();
  if (visible.length === 0) {
    const empty = document.createElement('li');
    empty.className = 'empty-note';
    empty.textContent = '表示可能なプレイヤーはいません';
    frag.appendChild(empty);
    list.replaceChildren(frag);
    return;
  }
  for (const actor of visible) {
    const li = document.createElement('li');
    li.className = 'list-row';

    const main = document.createElement('div');
    main.className = 'list-row-main';
    const title = document.createElement('div');
    title.className = 'list-row-title';
    const tags = [];
    if (actor.self || actor.flagBits?.self) tags.push('自分');
    if (actor.inParty || actor.flagBits?.inParty) tags.push('PT');
    if (actor.approximate || actor.flagBits?.approximate) tags.push('約100m');
    title.textContent = tags.length > 0 ? `${actor.name} [${tags.join('/')}]` : actor.name;

    const isRestricted = Boolean(actor.restrictedBadge || actor.mappedWorld === false);
    const sub = document.createElement('div');
    sub.className = 'list-row-sub';
    if (isRestricted) {
      sub.textContent = actor.restrictedBadge || '制限ワールド中';
    } else if (actor.approximate || actor.flagBits?.approximate) {
      sub.textContent = `X:${Math.round(actor.x)} Z:${Math.round(actor.z)} (Y非公開)`;
    } else {
      sub.textContent = `X:${Math.round(actor.x)} Y:${Math.round(actor.y)} Z:${Math.round(actor.z)}`;
    }
    main.appendChild(title);
    main.appendChild(sub);
    li.appendChild(main);

    const actions = document.createElement('div');
    actions.className = 'list-row-actions';
    const isSelfActor = Boolean(
      actor.self || actor.flagBits?.self || (state.me?.mcName && actor.name === state.me.mcName)
    );
    if (!isSelfActor && actor.name) {
      const whisperBtn = document.createElement('button');
      whisperBtn.type = 'button';
      whisperBtn.className = 'stone-btn btn-compact';
      whisperBtn.textContent = '囁き';
      whisperBtn.addEventListener('click', () => setWhisperModeTarget(actor.name));
      actions.appendChild(whisperBtn);
    }

    if (!isRestricted && !(actor.approximate || actor.flagBits?.approximate)) {
      const focusBtn = document.createElement('button');
      focusBtn.type = 'button';
      focusBtn.className = 'stone-btn btn-compact';
      focusBtn.textContent = '注目';
      focusBtn.addEventListener('click', () => {
        if (state.mode === '3D') {
          r3d?.focusActor(actor.uuid);
        } else {
          r2d?.setCenter(actor.x, actor.z);
          const cx = Math.floor(actor.x / 16);
          const cz = Math.floor(actor.z / 16);
          r2d?.pruneChunksOutside(cx, cz, 24);
          scheduleChunkSubscription(cx, cz);
        }
      });
      actions.appendChild(focusBtn);

      if (state.webgl2Supported && actor.allowPov !== false) {
        // B-242h W2: POV buttons only work in 3D. setViewMode re-renders this
        // list (via updateWorldControls), so returning to 3D re-enables them.
        const povDisabled = state.mode !== '3D';
        const b1p = document.createElement('button');
        b1p.type = 'button';
        b1p.className = 'stone-btn btn-compact';
        b1p.textContent = '1P';
        b1p.disabled = povDisabled;
        b1p.title = povDisabled ? '3D 表示で利用可能' : '1人称視点で表示';
        if (povDisabled) {
          b1p.setAttribute('aria-disabled', 'true');
        } else {
          b1p.removeAttribute('aria-disabled');
        }
        b1p.addEventListener('click', () => {
          if (state.mode !== '3D') return;
          startPov(actor.uuid, '1P');
        });

        const b3p = document.createElement('button');
        b3p.type = 'button';
        b3p.className = 'stone-btn btn-compact';
        b3p.textContent = '3P';
        b3p.disabled = povDisabled;
        b3p.title = povDisabled ? '3D 表示で利用可能' : '3人称視点で表示';
        if (povDisabled) {
          b3p.setAttribute('aria-disabled', 'true');
        } else {
          b3p.removeAttribute('aria-disabled');
        }
        b3p.addEventListener('click', () => {
          if (state.mode !== '3D') return;
          startPov(actor.uuid, '3P');
        });
        actions.appendChild(b1p);
        actions.appendChild(b3p);
      }
    }
    if (actions.childElementCount > 0) {
      li.appendChild(actions);
    }
    frag.appendChild(li);
  }
  list.replaceChildren(frag);
}

function renderParties() {
  const list = els.partyList;
  if (!list) return;
  const frag = document.createDocumentFragment();
  const myUuid = state.me?.mcUuid;
  const membersOf = (p) => Array.isArray(p.memberUuids) ? p.memberUuids : (Array.isArray(p.members) ? p.members : []);
  const myParty = state.parties.find((p) =>
    membersOf(p).some((m) => (m.uuid || m) === myUuid)
  );
  if (els.partySummary) {
    els.partySummary.textContent = myParty ? `所属 (${membersOf(myParty).length}/8)` : '未所属';
  }
  if (state.parties.length === 0) {
    const empty = document.createElement('li');
    empty.className = 'empty-note';
    empty.textContent = '稼働中のパーティはありません';
    frag.appendChild(empty);
    list.replaceChildren(frag);
    return;
  }
  for (const p of state.parties) {
    const li = document.createElement('li');
    li.className = 'list-row';
    const main = document.createElement('div');
    main.className = 'list-row-main';
    const title = document.createElement('div');
    title.className = 'list-row-title';
    const memberCount = membersOf(p).length || Number(p.memberCount || 0);
    title.textContent = `リーダー: ${p.leaderName || p.leaderUuid?.slice(0, 8) || '不明'}`;
    const sub = document.createElement('div');
    sub.className = 'list-row-sub';
    sub.textContent = `メンバー ${memberCount} 名`;
    main.appendChild(title);
    main.appendChild(sub);
    li.appendChild(main);
    frag.appendChild(li);
  }
  list.replaceChildren(frag);
}

function renderEvents() {
  const list = els.eventList;
  if (!list) return;
  const filter = els.eventFilter?.value || 'all';
  r2d?.setEventFilter(filter);
  const filtered = state.events.filter((ev) => {
    if (filter === 'all') return true;
    return String(ev.category || '').toLowerCase() === filter;
  });
  const frag = document.createDocumentFragment();
  if (filtered.length === 0) {
    const empty = document.createElement('li');
    empty.className = 'empty-note';
    empty.textContent = '該当するイベントはありません';
    frag.appendChild(empty);
    list.replaceChildren(frag);
    return;
  }
  for (const ev of filtered) {
    const li = document.createElement('li');
    li.className = 'list-row';
    const main = document.createElement('div');
    main.className = 'list-row-main';
    const evWorld = ev.worldName || ev.world || state.world;
    const title = document.createElement('div');
    title.className = 'list-row-title';
    title.textContent = ev.title || ev.category || 'イベント';
    const sub = document.createElement('div');
    sub.className = 'list-row-sub';
    sub.textContent = ev.locationVisible === false
      ? `${evWorld} (座標非公開)`
      : `${evWorld} (${Math.round(ev.x || 0)}, ${Math.round(ev.z || 0)})`;
    main.appendChild(title);
    main.appendChild(sub);
    li.appendChild(main);

    if (ev.locationVisible !== false) {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'stone-btn btn-compact';
      btn.textContent = '移動';
      btn.addEventListener('click', () => {
        if (evWorld && evWorld !== state.world && els.worldSelect) {
          if (state.pov) stopPov(true);
          state.world = evWorld;
          els.worldSelect.value = evWorld;
          updateWorldControls();
        }
        const ex = Number(ev.x || 0);
        const ez = Number(ev.z || 0);
        r3d?.setCenter(ex, ez);
        r2d?.setCenter(ex, ez);
        if (state.mode !== '3D') {
          const cx = Math.floor(ex / 16);
          const cz = Math.floor(ez / 16);
          r2d?.pruneChunksOutside(cx, cz, 24);
          scheduleChunkSubscription(cx, cz);
        }
      });
      li.appendChild(btn);
    }
    frag.appendChild(li);
  }
  list.replaceChildren(frag);
}

function appendChatMessage({
  senderName,
  source,
  message,
  kind = 'chat',
  timestampMs,
  fromName,
  webOnlyNotice,
  canReply = false,
  chatKey,
  isHistory = false,
}) {
  const log = els.chatLog;
  if (!log) return;
  const line = document.createElement('div');
  line.className = `chat-line${kind === 'whisper' ? ' is-whisper' : kind === 'system' ? ' is-system' : ''}`;

  const rawSource = source ? String(source) : '';
  let badgeText = '';
  let badgeClass = 'chat-source-badge';
  if (kind === 'whisper') {
    badgeText = '[囁き]';
    badgeClass += ' is-source-whisper';
  } else {
    const upper = rawSource.toUpperCase();
    if (upper === 'MC') {
      badgeText = '[MC]';
      badgeClass += ' is-source-mc';
    } else if (upper === 'DISCORD') {
      badgeText = '[Discord]';
      badgeClass += ' is-source-discord';
    } else if (upper === 'WEB') {
      badgeText = '[Web]';
      badgeClass += ' is-source-web';
    } else if (rawSource) {
      badgeText = `[${rawSource}]`;
    } else if (kind === 'chat') {
      badgeText = '[MC]';
      badgeClass += ' is-source-mc';
    }
  }
  if (badgeText) {
    const badge = document.createElement('span');
    badge.className = badgeClass;
    badge.textContent = badgeText;
    line.appendChild(badge);
  }

  const sender = document.createElement('span');
  sender.className = 'chat-sender';
  sender.textContent = `${senderName || ''}: `;
  line.appendChild(sender);

  // Safely render Discord custom emoji tokens (<:name:id> or <a:name:id>) via <img>, plain text via Text nodes
  const raw = String(message || '');
  const regex = /<a?:([a-zA-Z0-9_]{1,32}):(\d{17,20})>/g;
  let lastIdx = 0;
  let m;
  while ((m = regex.exec(raw)) !== null) {
    const emojiName = m[1];
    const emojiId = m[2];
    if (m.index > lastIdx) {
      line.appendChild(document.createTextNode(raw.slice(lastIdx, m.index)));
    }
    const img = document.createElement('img');
    img.className = 'chat-emoji';
    img.alt = `:${emojiName}:`;
    img.src = `/map/api/emojis/${encodeURIComponent(emojiId)}`;
    img.addEventListener('error', () => {
      const fallback = document.createElement('span');
      fallback.className = 'chat-emoji-fallback';
      fallback.title = '未対応の絵文字';
      fallback.textContent = `:${emojiName}:`;
      img.replaceWith(fallback);
    });
    line.appendChild(img);
    lastIdx = m.index + m[0].length;
  }
  if (lastIdx < raw.length) {
    line.appendChild(document.createTextNode(raw.slice(lastIdx)));
  }

  if (isWebOnlyNotice(webOnlyNotice)) {
    const webOnlyBadge = document.createElement('span');
    webOnlyBadge.className = 'chat-webonly-badge';
    webOnlyBadge.textContent = '[Web閲覧中へ送信]';
    line.appendChild(webOnlyBadge);
  }

  if (kind === 'whisper' && canReply && fromName) {
    const replyBtn = document.createElement('button');
    replyBtn.type = 'button';
    replyBtn.className = 'stone-btn btn-compact chat-reply-btn';
    replyBtn.textContent = '返信';
    replyBtn.addEventListener('click', () => setWhisperModeTarget(fromName));
    line.appendChild(replyBtn);
  }

  log.appendChild(line);
  const key = chatKey || (timestampMs != null
    ? chatKeyOf({ source: rawSource, senderName: senderName || '', message: raw, timestampMs })
    : '');
  rememberRenderedChatKey(key);
  while (log.childElementCount > MAX_CHAT_LINES) {
    log.firstElementChild?.remove();
  }
  log.scrollTop = log.scrollHeight;
  if (state.chatHistoryLoaded && state.activeTab !== 'chat' && !isHistory) {
    state.unreadChatCount += 1;
    if (els.chatUnreadBadge) {
      els.chatUnreadBadge.textContent = state.unreadChatCount > 99 ? '99+' : String(state.unreadChatCount);
      els.chatUnreadBadge.hidden = false;
    }
  }
}

function rememberActorName(uuid, name) {
  if (!uuid || typeof name !== 'string') return;
  const trimmed = name.trim();
  if (!trimmed) return;
  if (state.knownActorNames.has(uuid)) {
    state.knownActorNames.delete(uuid);
  } else if (state.knownActorNames.size >= MAX_KNOWN_ACTOR_NAMES) {
    const oldest = state.knownActorNames.keys().next().value;
    if (oldest !== undefined) state.knownActorNames.delete(oldest);
  }
  state.knownActorNames.set(uuid, trimmed);
}

function applyStateSnapshot(snapshot) {
  if (!snapshot || typeof snapshot !== 'object') return;
  if (Array.isArray(snapshot.worlds) && snapshot.worlds.length > 0 && els.worldSelect) {
    state.worlds = snapshot.worlds;
    const cur = state.world;
    const frag = document.createDocumentFragment();
    for (const w of snapshot.worlds) {
      const opt = document.createElement('option');
      opt.value = w;
      opt.textContent = w === 'world' ? 'Overworld' : w === 'world_nether' ? 'Nether' : w === 'world_the_end' ? 'The End' : w;
      frag.appendChild(opt);
    }
    els.worldSelect.replaceChildren(frag);
    if (snapshot.worlds.includes(cur)) els.worldSelect.value = cur;
    else { state.world = snapshot.worlds[0]; els.worldSelect.value = state.world; }
  }
  if (Array.isArray(snapshot.actors)) {
    state.actorMeta.clear();
    state.actors = snapshot.actors.map((a) => {
      const uuid = a.playerUuid || a.uuid;
      const rawName = a.name || a.mcName;
      rememberActorName(uuid, rawName);
      const name = rawName || state.knownActorNames.get(uuid) || (uuid ? uuid.slice(0, 8) : '');
      const restrictedBadge = a.mappedWorld === false ? '制限ワールド中' : a.restrictedBadge;
      const isRestricted = Boolean(restrictedBadge || a.mappedWorld === false);
      const world = isRestricted ? (a.worldName || a.world || '') : (a.worldName || a.world || state.world);
      const approx = Boolean(a.approximate);
      const allowPov = a.allowPov !== false && !approx && !isRestricted;
      const norm = { ...a, uuid, name, world, restrictedBadge, allowPov };
      if (uuid) state.actorMeta.set(uuid, norm);
      return norm;
    });
    renderPlayers();
  }
  if (Array.isArray(snapshot.parties)) {
    state.parties = snapshot.parties;
    renderParties();
  }
  if (Array.isArray(snapshot.events)) {
    state.events = snapshot.events;
    renderEvents();
  }
  if (Array.isArray(snapshot.jukebox)) {
    state.jukebox = snapshot.jukebox;
    jukeboxCtrl?.updateSessions(state.jukebox);
  }
  if (snapshot.chunkRevisions && typeof snapshot.chunkRevisions === 'object') {
    state.chunkRevisions = snapshot.chunkRevisions;
  }
  if (Array.isArray(snapshot.recentChats)) {
    for (const entry of snapshot.recentChats) {
      if (!entry || typeof entry !== 'object') continue;
      const key = chatKeyOf(entry);
      if (key && state.renderedChatKeys.has(key)) continue;
      appendChatMessage({
        senderName: entry.senderName || 'Player',
        source: entry.source || 'MC',
        message: entry.message || '',
        kind: 'chat',
        timestampMs: entry.timestampMs,
        chatKey: key,
        isHistory: true,
      });
    }
    state.chatHistoryLoaded = true;
  }
  loadWhisperTargets();
  r2d?.updateState({ actors: state.actors, events: state.events, jukeboxes: state.jukebox });
  r3d?.updateMarkers(state.events, state.jukebox);
}

function handleBinaryFrame(arrayBuffer) {
  if (!(arrayBuffer instanceof ArrayBuffer) || arrayBuffer.byteLength < 5) return;
  const view = new DataView(arrayBuffer);
  const magic = view.getUint32(0, false);
  if (magic === MAGIC_FM3D) {
    state.subscribeRateLimitRetries = 0;
    const worldAtReceive = state.world;
    decodeFm3d(arrayBuffer)
      .then((decoded) => {
        if (state.world !== worldAtReceive) return;
        r3d?.ingestFm3d(decoded);
        r2d?.ingestSectionForTile(decoded);
      })
      .catch(() => {});
  } else if (magic === MAGIC_FMA2) {
    try {
      const frame = decodeFma2(arrayBuffer);
      const expectedWorldHash = BigInt(javaStringHash32(state.world));
      if (frame.worldHash === 0n || frame.worldHash !== expectedWorldHash) {
        return;
      }
      const frameUuids = new Set();
      const frameActorsFor3d = [];
      for (const a of frame.actors) {
        frameUuids.add(a.uuid);
        const prev = state.actorMeta.get(a.uuid);
        const isRestrictedPrev = Boolean(prev && (prev.restrictedBadge || prev.mappedWorld === false));
        if (isRestrictedPrev) {
          continue;
        }
        const approx = Boolean(a.flagBits?.approximate);
        const inParty = Boolean(a.flagBits?.inParty);
        const self = Boolean(a.flagBits?.self);
        const resolvedName = prev?.name || state.knownActorNames.get(a.uuid) || a.uuid.slice(0, 8);
        if (prev?.name) rememberActorName(a.uuid, prev.name);
        const updated = {
          ...(prev || {}),
          ...a,
          name: resolvedName,
          world: state.world,
          approximate: approx,
          inParty,
          self,
          allowPov: !approx && !prev?.restrictedBadge && prev?.mappedWorld !== false,
        };
        state.actorMeta.set(a.uuid, updated);
        frameActorsFor3d.push(a);
      }
      for (const [uuid, existing] of state.actorMeta) {
        const isRestricted = Boolean(existing.restrictedBadge || existing.mappedWorld === false);
        if (!isRestricted && existing.world === state.world && !frameUuids.has(uuid)) {
          state.actorMeta.delete(uuid);
        }
      }
      state.actors = Array.from(state.actorMeta.values());
      r3d?.ingestFma2({ ...frame, actors: frameActorsFor3d });
      renderPlayers();
      r2d?.updateState({ actors: state.actors });
    } catch (_err) {
      // Ignore malformed frame
    }
  }
}

function handleWsJson(msg) {
  if (!msg || typeof msg.type !== 'string') return;
  switch (msg.type) {
    case 'hello':
      if (msg.world) state.world = msg.world;
      break;
    case 'state':
      applyStateSnapshot(msg);
      break;
    case 'pov_revoked':
      handlePovRevoked(msg);
      break;
    case 'motion':
      r3d?.applyMotionEvent(msg);
      break;
    case 'jukebox_sync':
      jukeboxCtrl?.handleSync(msg);
      break;
    case 'jukebox_revoke':
      jukeboxCtrl?.handleRevoke(msg);
      break;
    case 'chat': {
      const chatEntry = {
        source: msg.source || 'MC',
        senderName: msg.senderName || 'Player',
        message: msg.message || '',
        timestampMs: msg.timestampMs,
      };
      const key = msg.timestampMs != null ? chatKeyOf(chatEntry) : '';
      if (key && state.renderedChatKeys.has(key)) break;
      appendChatMessage({
        senderName: chatEntry.senderName,
        source: chatEntry.source,
        message: chatEntry.message,
        kind: 'chat',
        timestampMs: chatEntry.timestampMs,
        chatKey: key || undefined,
      });
      break;
    }
    case 'emoji_catalog':
      state.emojiCatalogVersion = typeof msg.version === 'string' ? msg.version : '';
      loadEmojis();
      break;
    case 'whisper':
      if (msg.fromName) state.lastWhisperFrom = String(msg.fromName);
      appendChatMessage({
        senderName: `${msg.fromName || '不明'} -> あなた`,
        source: '囁き',
        message: msg.message || '',
        kind: 'whisper',
        fromName: msg.fromName || '',
        webOnlyNotice: msg.webOnlyNotice,
        canReply: Boolean(msg.fromName),
      });
      break;
    case 'pong': {
      const sentAt = state.pingSentAtMs.get(msg.t);
      if (sentAt != null) {
        state.pingSentAtMs.delete(msg.t);
        const rtt = Date.now() - sentAt;
        jukeboxCtrl?.updateClockOffset(rtt, Number(msg.serverTimeMs));
      }
      break;
    }
    case 'error': {
      if (msg.code === 'rate_limited' || msg.error === 'rate_limited') {
        state.lastSubscribeKey = '';
        if (state.subscribeRateLimitRetries < 3) {
          state.subscribeRateLimitRetries += 1;
          if (state.subscribeRetryTimer) window.clearTimeout(state.subscribeRetryTimer);
          state.subscribeRetryTimer = window.setTimeout(() => {
            state.subscribeRetryTimer = 0;
            const center = state.mode === '3D' && r3d ? r3d.getCenter() : r2d?.getCenter() || { x: 0, z: 0 };
            scheduleChunkSubscription(Math.floor(center.x / 16), Math.floor(center.z / 16), { isRetry: true });
          }, 600);
        } else {
          showBanner('チャンク購読の再試行上限に達しました。しばらく待ってからワールドを切り替えてください。');
        }
        break;
      }
      showBanner(`サーバー通知: ${msg.code || msg.error || 'error'}`);
      break;
    }
    default:
      break;
  }
}

function connectWebSocket() {
  if (state.wsClosedIntentionally) return;
  const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  const wsUrl = `${proto}//${window.location.host}/map/ws`;
  setWsBadge('connecting', '接続中...');
  const ws = new WebSocket(wsUrl);
  ws.binaryType = 'arraybuffer';
  state.ws = ws;

  let pingTimer = 0;

  ws.addEventListener('open', () => {
    state.wsRetries = 0;
    setWsBadge('connected', '接続済み');
    state.lastSubscribeKey = '';
    state.subscribeRateLimitRetries = 0;
    if (state.subscribeRetryTimer) {
      window.clearTimeout(state.subscribeRetryTimer);
      state.subscribeRetryTimer = 0;
    }
    if (state.pov && state.pov.targetUuid) {
      sendWsJson({ type: 'pov_start', targetUuid: state.pov.targetUuid, mode: state.pov.mode });
    }
    const center = state.mode === '3D' && r3d ? r3d.getCenter() : r2d?.getCenter() || { x: 0, z: 0 };
    scheduleChunkSubscription(Math.floor(center.x / 16), Math.floor(center.z / 16));
    const sendPing = () => {
      const t = Date.now();
      state.pingSentAtMs.set(t, t);
      if (state.pingSentAtMs.size > 16) {
        const first = state.pingSentAtMs.keys().next().value;
        state.pingSentAtMs.delete(first);
      }
      sendWsJson({ type: 'ping', t });
    };
    sendPing();
    pingTimer = window.setInterval(sendPing, 15000);
  });

  ws.addEventListener('message', (ev) => {
    if (ev.data instanceof ArrayBuffer) {
      handleBinaryFrame(ev.data);
    } else if (typeof ev.data === 'string') {
      try {
        handleWsJson(JSON.parse(ev.data));
      } catch (_err) {
        // Ignore invalid JSON
      }
    }
  });

  ws.addEventListener('close', (ev) => {
    if (state.subscribeRetryTimer) {
      window.clearTimeout(state.subscribeRetryTimer);
      state.subscribeRetryTimer = 0;
    }
    if (state.pendingSubscribeTimer) {
      window.clearTimeout(state.pendingSubscribeTimer);
      state.pendingSubscribeTimer = 0;
    }
    state.pendingSubscribeTarget = null;
    if (pingTimer) window.clearInterval(pingTimer);
    if (ev.code === 4401) {
      state.wsClosedIntentionally = true;
      window.location.assign('/map/login?error=revoked');
      return;
    }
    if (state.wsClosedIntentionally) return;
    setWsBadge('error', '再接続待ち');
    const delay = Math.min(30000, 1000 * 2 ** Math.min(state.wsRetries, 5));
    state.wsRetries += 1;
    window.setTimeout(connectWebSocket, delay);
  });
}

function bindUiEvents() {
  syncChatSendLabel();
  els.worldSelect?.addEventListener('change', () => {
    if (state.pov) stopPov(true);
    state.world = els.worldSelect.value;
    updateWorldControls();
  });
  els.btnMode3d?.addEventListener('click', () => setViewMode('3D'));
  els.btnMode2d?.addEventListener('click', () => setViewMode('2D'));
  els.netherYSlider?.addEventListener('input', () => {
    const y = Number(els.netherYSlider.value);
    if (els.netherYValue) els.netherYValue.textContent = String(y);
    r3d?.setMaxSliceY(y);
  });
  els.btnPovExit?.addEventListener('click', () => stopPov(true));
  els.eventFilter?.addEventListener('change', renderEvents);
  els.btnPanelToggle?.addEventListener('click', () => {
    const currentlyCollapsed = Boolean(els.sidePanel?.classList.contains('is-collapsed'));
    setSidePanelCollapsed(!currentlyCollapsed);
  });
  const dockTabOrder = ['players', 'party', 'events', 'jukebox', 'chat'];
  for (const tabName of dockTabOrder) {
    const tabButton = dockTabEls[tabName];
    tabButton?.addEventListener('click', () => switchDockTab(tabName));
    tabButton?.addEventListener('keydown', (ev) => {
      if (ev.key !== 'ArrowLeft' && ev.key !== 'ArrowRight') return;
      ev.preventDefault();
      const currentIndex = dockTabOrder.indexOf(state.activeTab);
      const delta = ev.key === 'ArrowRight' ? 1 : -1;
      const nextIndex = (currentIndex + delta + dockTabOrder.length) % dockTabOrder.length;
      const nextTabName = dockTabOrder[nextIndex];
      switchDockTab(nextTabName);
      dockTabEls[nextTabName]?.focus();
    });
  }
  els.btnLogout?.addEventListener('click', async () => {
    state.wsClosedIntentionally = true;
    try { state.ws?.close(1000, 'logout'); } catch (_e) {}
    await apiPostJson('/map/auth/logout', {}).catch(() => {});
    window.location.assign('/map/login');
  });

  els.btnChatMode?.addEventListener('click', () => {
    state.chatMode = 'chat';
    els.btnChatMode.classList.add('is-active');
    els.btnWhisperMode?.classList.remove('is-active');
    syncWhisperTargetVisibility(false);
    syncChatSendLabel();
  });
  els.btnWhisperMode?.addEventListener('click', () => {
    state.chatMode = 'whisper';
    els.btnWhisperMode.classList.add('is-active');
    els.btnChatMode?.classList.remove('is-active');
    syncWhisperTargetVisibility(true);
    syncChatSendLabel();
  });

  els.btnEmojiPicker?.addEventListener('click', () => {
    if (!els.emojiPickerPopover) return;
    els.emojiPickerPopover.hidden = !els.emojiPickerPopover.hidden;
    if (!els.emojiPickerPopover.hidden) {
      loadEmojis();
      els.emojiSearch?.focus();
    }
  });
  els.emojiSearch?.addEventListener('input', () => {
    renderEmojiGrid(els.emojiSearch?.value || '');
  });
  document.addEventListener('click', (ev) => {
    if (!els.emojiPickerPopover || els.emojiPickerPopover.hidden) return;
    const target = ev.target;
    if (els.emojiPickerPopover.contains(target)) return;
    if (els.btnEmojiPicker && (target === els.btnEmojiPicker || els.btnEmojiPicker.contains(target))) return;
    els.emojiPickerPopover.hidden = true;
  });
  document.addEventListener('keydown', (ev) => {
    if (ev.key === 'Escape' && els.emojiPickerPopover && !els.emojiPickerPopover.hidden) {
      els.emojiPickerPopover.hidden = true;
      els.btnEmojiPicker?.focus();
    }
  });

  els.chatForm?.addEventListener('submit', async (ev) => {
    ev.preventDefault();
    const msg = (els.chatInput?.value || '').trim();
    if (!msg) return;
    try {
      if (state.chatMode === 'whisper') {
        const target = (els.whisperTarget?.value || '').trim();
        const useReply = !target && Boolean(state.lastWhisperFrom);
        if (!target && !useReply) {
          showBanner('囁きの宛先 MC 名を入力してください。');
          return;
        }
        const payload = useReply
          ? { reply: true, message: msg }
          : { targetName: target, message: msg };
        const res = await apiPostJson('/map/api/whisper', payload);
        let data = null;
        try {
          data = await res.json();
        } catch (_err) {
          data = null;
        }
        if (!res.ok) {
          showChatError(res.status);
          return;
        }
        const resolvedTarget = (typeof data?.targetName === 'string' && data.targetName.trim())
          ? data.targetName.trim()
          : (useReply ? state.lastWhisperFrom : target);
        if (resolvedTarget) state.lastWhisperFrom = resolvedTarget;
        appendChatMessage({
          senderName: `あなた -> ${resolvedTarget}`,
          source: '囁き',
          message: msg,
          kind: 'whisper',
          webOnlyNotice: data?.webOnlyNotice,
        });
      } else {
        const res = await apiPostJson('/map/api/chat', { message: msg });
        if (!res.ok) {
          showChatError(res.status);
          return;
        }
      }
      if (els.chatInput) els.chatInput.value = '';
    } catch (_err) {
      showBanner('メッセージ送信中に通信エラーが発生しました。');
    }
  });

  window.addEventListener('resize', () => {
    r3d?.resize();
    r2d?.resize();
  });
}

async function init() {
  jukeboxCtrl = createJukeboxController(
    {
      statusEl: els.jukeboxStatus,
      coverEl: els.jukeboxCover,
      titleEl: els.jukeboxTitle,
      subEl: els.jukeboxSub,
      compatEl: els.jukeboxCompat,
      toggleBtn: els.jukeboxToggle,
      volumeInput: els.jukeboxVolume,
      listEl: els.jukeboxList,
    },
    {
      onListenSession: (sessionId) => sendWsJson({ type: 'jukebox_listen', sessionId }),
      onNotify: (msg) => showBanner(msg),
    }
  );

  r2d = createRenderer2D(els.viewport2d, {
    onViewportMove: (x, z) => {
      const cx = Math.floor(x / 16);
      const cz = Math.floor(z / 16);
      r2d?.pruneChunksOutside(cx, cz, 24);
      scheduleChunkSubscription(cx, cz);
    },
    onCursorMove: (x, y, z) => {
      // B-242i W1: 2D shows only X/Z (no dummy Y) under the カーソル label.
      if (els.coordsReadout) els.coordsReadout.textContent = `カーソル X: ${x} Z: ${z}`;
    },
    onSelectActor: (uuid) => startPov(uuid, '3P'),
  });

  r3d = createRenderer3D(els.viewport3d, {
    onCameraChunkMove: (cx, cz) => scheduleChunkSubscription(cx, cz),
    onReadout: (x, y, z, chunkCount) => {
      if (state.mode !== '3D') return;
      if (els.coordsReadout) els.coordsReadout.textContent = `視点 X: ${x} Y: ${y} Z: ${z}`;
      // B-242i W2: diagnostics go to data-sections; the visible hint text is untouched.
      if (els.renderStats) els.renderStats.setAttribute('data-sections', String(chunkCount));
    },
    onAutoSwitch2D: () => {
      if (state.mode === '3D') {
        setViewMode('2D');
        showBanner('高高度俯瞰のため 2D マップへ自動切替しました（3D ボタンで戻せます）。', 3500);
      }
    },
  });

  if (!r3d) {
    state.webgl2Supported = false;
    setViewMode('2D');
  } else {
    setViewMode('3D');
  }

  bindUiEvents();
  switchDockTab('players');
  if (window.innerWidth <= 900) {
    setSidePanelCollapsed(true);
  } else {
    setSidePanelCollapsed(false);
  }

  try {
    const me = await apiGetJson('/map/api/me');
    state.me = me;
    rememberActorName(me?.mcUuid, me?.mcName);
    if (els.viewerName) { // render user identity safely
      els.viewerName.textContent = me.mcName || me.discordName || 'メンバー';
    }

    const [initialState, manifestRes, arrayRes] = await Promise.all([
      apiGetJson('/map/api/state'),
      fetch('/map/api/textures/manifest.json', { credentials: 'same-origin' }),
      fetch('/map/api/textures/array.bin', { credentials: 'same-origin' }),
    ]);
    applyStateSnapshot(initialState);
    state.chatHistoryLoaded = true;
    if (r3d && manifestRes.ok) {
      const manifest = await manifestRes.json();
      const arrayBuf = arrayRes.ok ? await arrayRes.arrayBuffer() : null;
      r3d.setTextures(manifest, arrayBuf);
    }
    updateWorldControls();
    loadEmojis();
    window.setInterval(() => {
      loadWhisperTargets();
    }, 30000);
    connectWebSocket();
  } catch (_err) {
    setWsBadge('error', '読込失敗');
    showBanner('初期データの取得に失敗しました。再読み込みまたは再ログインをお試しください。', 0);
  }
}

init();
