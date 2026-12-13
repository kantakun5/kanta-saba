import { MAGIC_FM3D, MAGIC_FMA2, decodeFm3d, decodeFma2, javaStringHash32 } from './codecs.js';
import { createRenderer3D } from './renderer3d.js';
import { createRenderer2D } from './renderer2d.js';
import { createJukeboxController } from './jukebox.js';

const MAX_SUBSCRIBE_RADIUS = 12;
const SUBSCRIBE_THROTTLE_MS = 250; // max 4 requests/sec
const MAX_CHAT_LINES = 120;
const MAX_KNOWN_ACTOR_NAMES = 512;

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
  ws: null,
  wsRetries: 0,
  wsClosedIntentionally: false,
  lastSubscribeMs: 0,
  pendingSubscribeTimer: 0,
  pendingSubscribeTarget: null,
  lastSubscribeKey: '',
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
  chatInput: document.getElementById('chat-input'),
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

function sendWsJson(obj) {
  if (state.ws && state.ws.readyState === WebSocket.OPEN) {
    state.ws.send(JSON.stringify(obj));
    return true;
  }
  return false;
}

function scheduleChunkSubscription(cx, cz) {
  const radius = state.mode === '3D' ? MAX_SUBSCRIBE_RADIUS : 8;
  const key = `${state.world}:${cx}:${cz}:${radius}`;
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
  updateWorldControls();
  if (els.renderStats) {
    els.renderStats.textContent = `モード: ${state.mode}`;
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

function handlePovRevoked(msg) {
  state.pov = null;
  r3d?.clearPov(true);
  if (els.povHud) els.povHud.hidden = true;
  const reason = msg?.reason ? `（${msg.reason}）` : '';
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

    if (!isRestricted && !(actor.approximate || actor.flagBits?.approximate)) {
      const actions = document.createElement('div');
      actions.className = 'list-row-actions';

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
        const b1p = document.createElement('button');
        b1p.type = 'button';
        b1p.className = 'stone-btn btn-compact';
        b1p.textContent = '1P';
        b1p.addEventListener('click', () => startPov(actor.uuid, '1P'));

        const b3p = document.createElement('button');
        b3p.type = 'button';
        b3p.className = 'stone-btn btn-compact';
        b3p.textContent = '3P';
        b3p.addEventListener('click', () => startPov(actor.uuid, '3P'));
        actions.appendChild(b1p);
        actions.appendChild(b3p);
      }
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

function appendChatMessage({ senderName, source, message, kind = 'chat' }) {
  const log = els.chatLog;
  if (!log) return;
  const line = document.createElement('div');
  line.className = `chat-line${kind === 'whisper' ? ' is-whisper' : kind === 'system' ? ' is-system' : ''}`;

  const prefix = document.createElement('span');
  prefix.textContent = source ? `[${source}] ${senderName}: ` : `${senderName}: `;
  line.appendChild(prefix);

  // Safely render Discord custom emoji tokens (<:name:id> or <a:name:id>) via <img>, plain text via Text nodes
  const raw = String(message || '');
  const regex = /<a?:([a-zA-Z0-9_]{1,32}):(\d{17,20})>/g;
  let lastIdx = 0;
  let m;
  while ((m = regex.exec(raw)) !== null) {
    if (m.index > lastIdx) {
      line.appendChild(document.createTextNode(raw.slice(lastIdx, m.index)));
    }
    const img = document.createElement('img');
    img.className = 'chat-emoji';
    img.alt = `:${m[1]}:`;
    img.src = `/map/api/emojis/${encodeURIComponent(m[2])}`;
    line.appendChild(img);
    lastIdx = m.index + m[0].length;
  }
  if (lastIdx < raw.length) {
    line.appendChild(document.createTextNode(raw.slice(lastIdx)));
  }

  log.appendChild(line);
  while (log.childElementCount > MAX_CHAT_LINES) {
    log.firstElementChild?.remove();
  }
  log.scrollTop = log.scrollHeight;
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
  r2d?.updateState({ actors: state.actors, events: state.events, jukeboxes: state.jukebox });
  r3d?.updateMarkers(state.events, state.jukebox);
}

function handleBinaryFrame(arrayBuffer) {
  if (!(arrayBuffer instanceof ArrayBuffer) || arrayBuffer.byteLength < 5) return;
  const view = new DataView(arrayBuffer);
  const magic = view.getUint32(0, false);
  if (magic === MAGIC_FM3D) {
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
    case 'chat':
      appendChatMessage({
        senderName: msg.senderName || 'Player',
        source: msg.source || 'MC',
        message: msg.message || '',
        kind: 'chat',
      });
      break;
    case 'whisper':
      appendChatMessage({
        senderName: `${msg.fromName || '不明'} -> あなた`,
        source: '囁き',
        message: msg.message || '',
        kind: 'whisper',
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
    case 'error':
      showBanner(`サーバー通知: ${msg.code || 'error'}`);
      break;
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
    els.sidePanel?.classList.toggle('is-collapsed');
  });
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
    if (els.whisperTarget) els.whisperTarget.hidden = true;
  });
  els.btnWhisperMode?.addEventListener('click', () => {
    state.chatMode = 'whisper';
    els.btnWhisperMode.classList.add('is-active');
    els.btnChatMode?.classList.remove('is-active');
    if (els.whisperTarget) els.whisperTarget.hidden = false;
  });

  els.chatForm?.addEventListener('submit', async (ev) => {
    ev.preventDefault();
    const msg = (els.chatInput?.value || '').trim();
    if (!msg) return;
    try {
      if (state.chatMode === 'whisper') {
        const target = (els.whisperTarget?.value || '').trim();
        if (!target) {
          showBanner('ウィスパーの宛先 MC 名を入力してください。');
          return;
        }
        const res = await apiPostJson('/map/api/whisper', { targetName: target, message: msg });
        if (!res.ok) {
          showBanner(`ウィスパー送信に失敗しました (${res.status})`);
          return;
        }
        appendChatMessage({
          senderName: `あなた -> ${target}`,
          source: '囁き',
          message: msg,
          kind: 'whisper',
        });
      } else {
        const res = await apiPostJson('/map/api/chat', { message: msg });
        if (!res.ok) {
          showBanner(`チャット送信に失敗しました (${res.status})`);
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
      if (els.coordsReadout) els.coordsReadout.textContent = `X: ${x} Y: ${y} Z: ${z}`;
    },
    onSelectActor: (uuid) => startPov(uuid, '3P'),
  });

  r3d = createRenderer3D(els.viewport3d, {
    onCameraChunkMove: (cx, cz) => scheduleChunkSubscription(cx, cz),
    onReadout: (x, y, z, chunkCount) => {
      if (els.coordsReadout) els.coordsReadout.textContent = `X: ${x} Y: ${y} Z: ${z}`;
      if (els.renderStats) els.renderStats.textContent = `セクション: ${chunkCount} / モード: ${state.mode}`;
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
    if (r3d && manifestRes.ok) {
      const manifest = await manifestRes.json();
      const arrayBuf = arrayRes.ok ? await arrayRes.arrayBuffer() : null;
      r3d.setTextures(manifest, arrayBuf);
    }
    updateWorldControls();
    connectWebSocket();
  } catch (_err) {
    setWsBadge('error', '読込失敗');
    showBanner('初期データの取得に失敗しました。再読み込みまたは再ログインをお試しください。', 0);
  }
}

init();
