function isOggSupported(audioEl) {
  const opus = audioEl.canPlayType('audio/ogg; codecs="opus"');
  const vorbis = audioEl.canPlayType('audio/ogg; codecs="vorbis"');
  const generic = audioEl.canPlayType('audio/ogg');
  return Boolean(opus || vorbis || generic);
}

export function createJukeboxController(elements, callbacks = {}) {
  const {
    statusEl,
    coverEl,
    titleEl,
    subEl,
    compatEl,
    toggleBtn,
    volumeInput,
    listEl,
  } = elements;

  const audio = new Audio();
  audio.preload = 'none';
  audio.volume = Number(volumeInput?.value ?? 65) / 100;

  let sessions = [];
  let activeSessionId = null;
  let userUnlocked = false;
  let playingSync = false;
  let clockOffsetMs = 0; // estimatedServerTime = Date.now() + clockOffsetMs
  let lastSync = null;
  let driftTimer = 0;

  if (compatEl && !isOggSupported(audio)) {
    compatEl.textContent =
      'お使いのブラウザ（Safari 等）は Ogg 音声の同期再生に対応していない場合があります。Chromium / Firefox を推奨します。';
    compatEl.hidden = false;
  }

  function setStatus(text) {
    if (statusEl) {
      statusEl.textContent = text;
    }
  }

  function clearAudioSource() {
    audio.pause();
    audio.removeAttribute('src');
    audio.load();
  }

  function stopPlayback(reasonText) {
    playingSync = false;
    lastSync = null;
    if (driftTimer) {
      window.clearInterval(driftTimer);
      driftTimer = 0;
    }
    clearAudioSource();
    if (toggleBtn) {
      toggleBtn.textContent = '同期開始';
    }
    setStatus(reasonText || '停止中');
  }

  function findSession(sessionId) {
    return sessions.find((s) => s.sessionId === sessionId) || null;
  }

  function updateNowPlayingMeta(session) {
    if (!session) {
      if (titleEl) titleEl.textContent = '再生中の曲はありません';
      if (subEl) subEl.textContent = 'セッションを選択すると同期再生できます';
      if (coverEl) { coverEl.hidden = true; coverEl.removeAttribute('src'); }
      if (toggleBtn) toggleBtn.disabled = true;
      return;
    }
    const kind = String(session.mode || session.sourceType || session.kind || 'PLACED').toUpperCase();
    const title = session.trackTitle || session.title || '無題のトラック';
    const artist = session.artist ? ` — ${session.artist}` : '';
    if (titleEl) {
      titleEl.textContent = kind === 'VANILLA_DISC' ? `♪ ${title}（レコード）` : title;
    }
    if (subEl) {
      if (kind === 'VANILLA_DISC') {
        subEl.textContent = `バニラレコード（マップ表示のみ・音声同期対象外）${artist}`;
      } else {
        subEl.textContent = `${kind === 'BACKPACK' ? '携帯 Jukebox' : '設置 Jukebox'}${artist}`;
      }
    }
    if (coverEl) {
      if (kind === 'VANILLA_DISC') {
        coverEl.hidden = true;
        coverEl.removeAttribute('src');
      } else {
        coverEl.src = `/map/api/jukebox/cover/${encodeURIComponent(session.sessionId)}`;
        coverEl.hidden = false;
      }
    }
    if (toggleBtn) {
      toggleBtn.disabled = kind === 'VANILLA_DISC';
      toggleBtn.textContent = playingSync && activeSessionId === session.sessionId ? '停止' : '同期開始';
    }
  }

  function applyDriftCorrection() {
    const isPaused = !lastSync || lastSync.playing === false || lastSync.paused === true;
    if (!playingSync || isPaused) {
      return;
    }
    if (!Number.isFinite(audio.duration) || audio.readyState < 1) {
      return;
    }
    const estimatedServerNow = Date.now() + clockOffsetMs;
    const elapsedMs = Math.max(0, estimatedServerNow - Number(lastSync.serverTimeMs || estimatedServerNow));
    const expectedSec = (Number(lastSync.positionMs || 0) + elapsedMs) / 1000;
    if (Number.isFinite(expectedSec) && expectedSec >= 0 && expectedSec < audio.duration) {
      const drift = Math.abs(audio.currentTime - expectedSec);
      if (drift > 0.35) {
        audio.currentTime = expectedSec;
      }
    }
  }

  async function startSessionPlayback(sessionId) {
    const session = findSession(sessionId);
    if (!session) {
      return;
    }
    const kind = String(session.mode || session.sourceType || session.kind || 'PLACED').toUpperCase();
    if (kind === 'VANILLA_DISC') {
      stopPlayback('レコード表示のみ');
      return;
    }
    activeSessionId = sessionId;
    updateNowPlayingMeta(session);
    userUnlocked = true;
    playingSync = true;
    const initPaused = session.playing === false || session.paused === true;
    lastSync = {
      sessionId,
      positionMs: Number(session.positionMs || 0),
      serverTimeMs: Number(session.serverTimeMs || (Date.now() + clockOffsetMs)),
      playing: !initPaused,
      paused: initPaused,
    };
    audio.src = `/map/api/jukebox/audio/${encodeURIComponent(sessionId)}`;
    setStatus('同期中...');
    if (toggleBtn) toggleBtn.textContent = '停止';
    callbacks.onListenSession?.(sessionId);
    if (initPaused) {
      audio.pause();
      setStatus('一時停止中');
    } else {
      try {
        await audio.play();
        setStatus('同期再生中');
        applyDriftCorrection();
      } catch (_err) {
        setStatus('再生ボタンを押してください');
      }
    }
    if (!driftTimer) {
      driftTimer = window.setInterval(applyDriftCorrection, 1000);
    }
    renderList();
  }

  function renderList() {
    if (!listEl) {
      return;
    }
    const frag = document.createDocumentFragment();
    if (sessions.length === 0) {
      const empty = document.createElement('li');
      empty.className = 'empty-note';
      empty.textContent = '現在再生中の Jukebox はありません';
      frag.appendChild(empty);
      listEl.replaceChildren(frag);
      return;
    }
    for (const s of sessions) {
      const li = document.createElement('li');
      li.className = 'list-row';

      const main = document.createElement('div');
      main.className = 'list-row-main';
      const title = document.createElement('div');
      title.className = 'list-row-title';
      const kind = String(s.mode || s.sourceType || s.kind || 'PLACED').toUpperCase();
      title.textContent = `♪ ${s.trackTitle || s.title || 'Track'}`;
      const sub = document.createElement('div');
      sub.className = 'list-row-sub';
      sub.textContent = kind === 'VANILLA_DISC' ? 'バニラレコード（表示のみ）' : `${kind} / ${s.ownerName || 'Server'}`;
      main.appendChild(title);
      main.appendChild(sub);
      li.appendChild(main);

      const actions = document.createElement('div');
      actions.className = 'list-row-actions';
      if (kind !== 'VANILLA_DISC') {
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = activeSessionId === s.sessionId && playingSync ? 'stone-btn btn-compact is-active' : 'stone-btn btn-compact';
        btn.textContent = activeSessionId === s.sessionId && playingSync ? '再生中' : '聴く';
        btn.addEventListener('click', () => {
          startSessionPlayback(s.sessionId);
        });
        actions.appendChild(btn);
      }
      li.appendChild(actions);
      frag.appendChild(li);
    }
    listEl.replaceChildren(frag);
  }

  if (coverEl) {
    coverEl.addEventListener('error', () => {
      coverEl.hidden = true;
    });
  }

  audio.addEventListener('loadedmetadata', () => {
    if (playingSync && lastSync && (lastSync.playing === false || lastSync.paused === true)) {
      const pausedSec = Number(lastSync.positionMs || 0) / 1000;
      if (Number.isFinite(audio.duration) && Number.isFinite(pausedSec) && pausedSec >= 0 && pausedSec < audio.duration) {
        audio.currentTime = pausedSec;
      }
      return;
    }
    applyDriftCorrection();
  });

  audio.addEventListener('error', () => {
    if (playingSync) {
      setStatus('音声の読み込みに失敗しました');
    }
  });

  if (volumeInput) {
    volumeInput.addEventListener('input', () => {
      audio.volume = Math.max(0, Math.min(1, Number(volumeInput.value) / 100));
    });
  }

  if (toggleBtn) {
    toggleBtn.addEventListener('click', () => {
      if (playingSync) {
        stopPlayback('停止中');
        callbacks.onListenSession?.('');
        renderList();
        return;
      }
      const target = activeSessionId || sessions.find((s) => String(s.mode || s.sourceType || s.kind || '').toUpperCase() !== 'VANILLA_DISC')?.sessionId;
      if (target) {
        startSessionPlayback(target);
      }
    });
  }

  return {
    updateClockOffset(rttMs, serverTimeMs) {
      if (Number.isFinite(serverTimeMs)) {
        const oneWay = Number.isFinite(rttMs) ? Math.max(0, rttMs * 0.5) : 0;
        clockOffsetMs = serverTimeMs + oneWay - Date.now();
      }
    },
    updateSessions(nextSessions) {
      sessions = Array.isArray(nextSessions) ? nextSessions : [];
      if (activeSessionId && !findSession(activeSessionId)) {
        activeSessionId = null;
        if (playingSync) {
          stopPlayback('配信終了');
        }
      }
      if (!activeSessionId && sessions.length > 0) {
        activeSessionId = sessions[0].sessionId;
      }
      updateNowPlayingMeta(activeSessionId ? findSession(activeSessionId) : null);
      renderList();
    },
    handleSync(msg) {
      if (!msg || !msg.sessionId) {
        return;
      }
      const listed = findSession(msg.sessionId);
      const kind = String(
        msg.mode || msg.sourceType || msg.kind || listed?.mode || listed?.sourceType || listed?.kind || ''
      ).toUpperCase();
      if (kind === 'VANILLA_DISC') {
        return;
      }
      if (activeSessionId && msg.sessionId !== activeSessionId) {
        return;
      }
      const isPaused = msg.playing === false || msg.paused === true;
      lastSync = {
        ...msg,
        playing: !isPaused,
        paused: isPaused,
      };
      if (!activeSessionId) {
        activeSessionId = msg.sessionId;
      }
      const session = listed || msg;
      updateNowPlayingMeta(session);
      if (!playingSync || !userUnlocked) {
        return;
      }
      if (isPaused) {
        audio.pause();
        setStatus('一時停止中');
        return;
      }
      const expectedSrc = `/map/api/jukebox/audio/${encodeURIComponent(msg.sessionId)}`;
      if (!audio.getAttribute('src') || !audio.getAttribute('src').endsWith(expectedSrc)) {
        audio.src = expectedSrc;
      }
      if (audio.paused) {
        audio.play().catch(() => {});
      }
      applyDriftCorrection();
      setStatus('同期再生中');
    },
    handleRevoke(msg) {
      if (!msg) {
        return;
      }
      if (!msg.sessionId || msg.sessionId === activeSessionId) {
        activeSessionId = null;
        stopPlayback('再生権限が解除されました');
        updateNowPlayingMeta(null);
        callbacks.onNotify?.(`Jukebox 同期を停止しました（${msg.reason || 'revoked'}）`);
      }
      renderList();
    },
    dispose() {
      stopPlayback('終了');
    },
  };
}
