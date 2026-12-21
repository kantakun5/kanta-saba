import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const appJsPath = fileURLToPath(new URL('../web/app.js', import.meta.url));

class StubEl {
  constructor(tagName, ownerDocument) {
    this.tagName = String(tagName).toUpperCase();
    this._doc = ownerDocument || null;
    this.children = [];
    this.dataset = {};
    this._attrs = {};
    this._listeners = {};
    this.textContent = '';
    this.hidden = false;
    this.disabled = false;
    this.value = '';
    this.title = '';
    this.scrollTop = 0;
    this.scrollHeight = 0;
    const classes = new Set();
    Object.defineProperty(this, 'className', {
      enumerable: true,
      get: () => [...classes].join(' '),
      set: (v) => {
        classes.clear();
        String(v || '').split(/\s+/).filter(Boolean).forEach((c) => classes.add(c));
      },
    });
    this.classList = {
      add: (...cs) => cs.forEach((c) => classes.add(c)),
      remove: (...cs) => cs.forEach((c) => classes.delete(c)),
      contains: (c) => classes.has(c),
    };
  }

  get firstChild() {
    return this.children[0] || null;
  }

  appendChild(child) {
    child.parentNode = this;
    this.children.push(child);
    return child;
  }

  removeChild(child) {
    const idx = this.children.indexOf(child);
    if (idx >= 0) this.children.splice(idx, 1);
    return child;
  }

  setAttribute(name, value) {
    this._attrs[name] = String(value);
    if (name === 'value') this.value = String(value);
    if (name === 'max') this.max = String(value);
    if (name === 'class') this.className = String(value);
  }

  getAttribute(name) {
    return Object.prototype.hasOwnProperty.call(this._attrs, name) ? this._attrs[name] : null;
  }

  addEventListener(type, fn) {
    if (!this._listeners[type]) this._listeners[type] = [];
    this._listeners[type].push(fn);
  }

  focus() {
    this.focused = true;
    if (this._doc) this._doc.activeElement = this;
  }

  scrollIntoView() {}

  select() {}
}

function makeMemoryStorage(initial) {
  const map = new Map(Object.entries(initial || {}));
  return {
    getItem(key) {
      return map.has(key) ? map.get(key) : null;
    },
    setItem(key, value) {
      map.set(key, String(value));
    },
    removeItem(key) {
      map.delete(key);
    },
  };
}

function makeDocument(localStorageImpl) {
  const doc = {
    readyState: 'loading',
    activeElement: null,
    localStorage: localStorageImpl || null,
    _listeners: {},
    addEventListener(type, fn) {
      if (!this._listeners[type]) this._listeners[type] = [];
      this._listeners[type].push(fn);
    },
    createElement(tag) {
      return new StubEl(tag, doc);
    },
    createElementNS(namespaceURI, tag) {
      const node = new StubEl(tag, doc);
      node._namespaceURI = namespaceURI;
      return node;
    },
    createTextNode(text) {
      const node = new StubEl('#text', doc);
      node.textContent = String(text);
      return node;
    },
    getElementById() {
      return null;
    },
    querySelectorAll() {
      return [];
    },
    body: null,
  };
  doc.body = new StubEl('body', doc);
  doc.documentElement = new StubEl('html', doc);
  return doc;
}

function jsonResponse(body, ok = true, status = 200) {
  return {
    ok,
    status,
    text: async () => JSON.stringify(body),
  };
}

const EXPOSE = [
  'globalThis.__app = {',
  '  el: el,',
  '  applyMeta: applyMeta,',
  '  loadOverviewEvents: loadOverviewEvents,',
  '  renderOverview: renderOverview,',
  '  renderSystemMetrics: renderSystemMetrics,',
  '  renderSystemCharts: renderSystemCharts,',
  '  loadStoredTheme: loadStoredTheme,',
  '  applyTheme: applyTheme,',
  '  toggleTheme: toggleTheme,',
  '  renderLogRow: renderLogRow,',
  '  renderErrorDetailInto: renderErrorDetailInto,',
  '  renderErrorList: renderErrorList,',
  '  renderActions: renderActions,',
  '  openErrorDetail: openErrorDetail,',
  '  openErrorPanel: openErrorPanel,',
  '  openConfirmDialog: openConfirmDialog,',
  '  executeAction: executeAction,',
  '  handleDialogExecuteClick: handleDialogExecuteClick,',
  '  handleDialogKeydown: handleDialogKeydown,',
  '  handleDialogOverlayClick: handleDialogOverlayClick,',
  '  dialogFocusableElements: dialogFocusableElements,',
  '  showDialog: showDialog,',
  '  getDialogState: function () { return dialogState; },',
  '  setActionsCache: function (v) { actionsCache = v; },',
  '  setErrorsCache: function (v) { errorsCache = v; },',
  '  getActionBusy: function () { return actionBusy; },',
  '  setActionBusy: function (v) { actionBusy = v; }',
  '};',
].join('\n');

function loadApp(fetchImpl, options) {
  const storage = (options && options.localStorage) ? options.localStorage : makeMemoryStorage();
  const doc = makeDocument(storage);
  const sandbox = {
    console,
    document: doc,
    fetch: fetchImpl,
    localStorage: storage,
    setTimeout,
    clearTimeout,
    setInterval,
    clearInterval,
    EventSource: undefined,
    navigator: {},
  };
  vm.createContext(sandbox);
  const source = fs.readFileSync(appJsPath, 'utf8') + '\n' + EXPOSE;
  vm.runInContext(source, sandbox, { filename: 'app.js' });
  return { app: sandbox.__app, doc };
}

const EL_IDS = [
  'metaTarget', 'metaVersion', 'serverBadge', 'playerCount', 'sseDot', 'sseText',
  'lastUpdated', 'btnTheme', 'btnRefresh', 'authBanner', 'ownerBanner', 'summaryBanner',
  'bannerText', 'bannerTop', 'overviewCards', 'systemCharts', 'systemMetrics', 'overviewErrors', 'overviewEvents',
  'logSource', 'logSearch', 'logErrorsOnly', 'logFollow', 'btnLogRefresh',
  'logPending', 'logCount', 'logList', 'errorPanel', 'errorPanelBody',
  'btnPanelClose', 'btnErrorsRefresh', 'errorsCount', 'errorList', 'errorDetail',
  'errorDetailBody', 'errorDetailTitle', 'btnDetailClose', 'btnActionsRefresh',
  'actionList', 'btnAuditRefresh', 'auditList', 'liveRegion', 'liveAlert',
  'dialogOverlay', 'dialogTitle', 'dialogBody', 'dialogResult',
  'dialogCancel', 'dialogExecute',
];

function setupEls(app, doc) {
  for (const name of EL_IDS) {
    app.el[name] = new StubEl('div', doc);
  }
  app.el.dialogOverlay.hidden = true;
  app.el.dialogResult.hidden = true;
  return app.el;
}

function leafTexts(node) {
  const out = [];
  const walk = (n) => {
    if (!n) return;
    if (n.textContent) out.push(String(n.textContent));
    (n.children || []).forEach(walk);
  };
  walk(node);
  return out;
}

function walkAll(node, out = []) {
  if (!node) return out;
  out.push(node);
  (node.children || []).forEach((c) => walkAll(c, out));
  return out;
}

function findNodes(node, pred) {
  return walkAll(node).filter(pred);
}

function hasClass(node, cls) {
  return String(node.className || '').split(/\s+/).filter(Boolean).includes(cls);
}

function badgeNodes(node) {
  return findNodes(node, (n) => hasClass(n, 'badge'));
}

async function flush(times = 5) {
  for (let i = 0; i < times; i++) {
    await new Promise((resolve) => setTimeout(resolve, 0));
  }
}

async function waitFor(predicate, label) {
  for (let i = 0; i < 50; i++) {
    if (predicate()) return;
    await new Promise((resolve) => setTimeout(resolve, 2));
  }
  assert.fail(`待機タイムアウト: ${label}`);
}

test('重要イベントは最新 10 件を表示する', async () => {
  const records = [];
  for (let i = 0; i < 30; i++) {
    records.push({
      id: i,
      time: '12:00:00',
      level: 'ERROR',
      source: 'TestSrc',
      message: `msg-${i}`,
    });
  }
  const fetchImpl = async (url) => {
    if (String(url).includes('/api/logs')) return jsonResponse({ ok: true, records, total: 30 });
    return jsonResponse({ ok: true });
  };
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);

  await app.loadOverviewEvents();

  assert.equal(el.overviewEvents.children.length, 10, '表示行は 10 件');
  const msgs = leafTexts(el.overviewEvents).filter((t) => t.startsWith('msg-'));
  assert.deepEqual(
    msgs,
    Array.from({ length: 10 }, (_, i) => `msg-${20 + i}`),
    '最古側でなく最新 10 件 (msg-20..29) が表示される',
  );
});

test('renderLogRow は fingerprint を付け、選択行ハイライトが効く', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true, error: {}, pattern: {}, samples: [] });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);

  const row = app.renderLogRow({
    id: 42,
    time: '01:02:03',
    level: 'ERROR',
    source: 'TestSrc',
    message: 'boom',
    fingerprint: 'fp123abc',
  });
  assert.equal(row.dataset.fingerprint, 'fp123abc');
  assert.equal(row.dataset.logId, '42');

  el.logList.appendChild(row);
  app.openErrorPanel('fp123abc');
  await flush();
  assert.ok(row.classList.contains('row-selected'), '同 fingerprint の行が選択状態になる');
});

test('失敗後の再試行は消費済みトークンを再利用せず prepare からやり直す', async () => {
  const actionDef = {
    id: 'rcon-list',
    nameJa: 'プレイヤー一覧を取得',
    available: true,
    requiresConfirm: true,
    danger: 'info',
  };
  const calls = [];
  const fetchImpl = async (url, options) => {
    const u = String(url);
    calls.push({ url: u, options });
    if (u.includes('/execute')) {
      return jsonResponse(
        { ok: false, errorCode: 'CONFIRM_REQUIRED', messageJa: '確認トークンが無効です' },
        false,
        409,
      );
    }
    if (u.includes('/prepare')) {
      return jsonResponse({
        ok: true,
        confirmToken: 'token-2',
        descriptionJa: 'もう一度確認してください',
        expiresAt: null,
      });
    }
    if (u === '/api/actions') return jsonResponse({ ok: true, actions: [actionDef] });
    return jsonResponse({ ok: true });
  };
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  app.setActionsCache([actionDef]);

  const trigger = new StubEl('button', doc);
  doc.activeElement = trigger;
  app.openConfirmDialog('rcon-list', actionDef, {
    confirmToken: 'token-1',
    descriptionJa: '実行しますか',
  });
  assert.equal(app.getDialogState().token, 'token-1');

  await app.executeAction('rcon-list', 'token-1', true);
  await flush();

  assert.equal(app.getDialogState().token, null, '失敗時は消費済みトークンをクリアする');
  assert.equal(app.getDialogState().retryFromPrepare, true, '再試行フラグが立つ');
  assert.equal(el.dialogExecute.textContent, '再試行する');
  assert.equal(calls.filter((c) => c.url.includes('/execute')).length, 1);
  assert.equal(calls.filter((c) => c.url.includes('/prepare')).length, 0);

  app.handleDialogExecuteClick();
  await waitFor(() => app.getDialogState().token === 'token-2', 'prepare 後の token-2');

  assert.equal(calls.filter((c) => c.url.includes('/prepare')).length, 1, 'prepare を 1 回呼ぶ');
  assert.equal(
    calls.filter((c) => c.url.includes('/execute')).length,
    1,
    '再試行は execute を直接呼ばない（旧トークン再利用なし）',
  );
  const state = app.getDialogState();
  assert.equal(state.actionId, 'rcon-list');
  assert.equal(state.mode, 'confirm');
  assert.equal(state.retryFromPrepare, false);
  assert.equal(el.dialogExecute.textContent, '実行する');
  assert.equal(el.dialogExecute.disabled, false);
  assert.equal(el.dialogOverlay.hidden, false);
});

test('確認ダイアログのフォーカストラップ (Tab 循環 / ESC / 復帰)', () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);

  const trigger = new StubEl('button', doc);
  doc.activeElement = trigger;

  app.showDialog();
  assert.equal(el.dialogOverlay.hidden, false);
  assert.equal(doc.activeElement, el.dialogCancel, '開いたら最初のボタンへフォーカス');

  const key = (keyName, shiftKey = false) => {
    const ev = {
      key: keyName,
      shiftKey,
      defaultPrevented: false,
      preventDefault() {
        this.defaultPrevented = true;
      },
    };
    app.handleDialogKeydown(ev);
    return ev;
  };

  let ev = key('Tab');
  assert.ok(ev.defaultPrevented, 'Tab はダイアログ内で処理する');
  assert.equal(doc.activeElement, el.dialogExecute, 'Tab で次へ');

  ev = key('Tab');
  assert.equal(doc.activeElement, el.dialogCancel, 'Tab で先頭へ循環');

  ev = key('Tab', true);
  assert.equal(doc.activeElement, el.dialogExecute, 'Shift+Tab で末尾へ循環');

  // 実行ボタンが隠れている結果表示ではキャンセルのみに循環する
  el.dialogExecute.hidden = true;
  const focusable = app.dialogFocusableElements();
  assert.equal(focusable.length, 1);
  assert.equal(focusable[0], el.dialogCancel);
  doc.activeElement = el.dialogExecute;
  key('Tab');
  assert.equal(doc.activeElement, el.dialogCancel);

  key('Escape');
  assert.equal(el.dialogOverlay.hidden, true, 'ESC で閉じる');
  assert.equal(doc.activeElement, trigger, '閉じたら元のボタンへフォーカスを戻す');
});

test('実行中は ESC・背景クリックで閉じず actionBusy も解けない（完了後は ESC で閉じる）', async () => {
  const actionDef = {
    id: 'rcon-list',
    nameJa: 'プレイヤー一覧を取得',
    available: true,
    requiresConfirm: true,
    danger: 'info',
  };
  let resolveExecute;
  const executePromise = new Promise((resolve) => {
    resolveExecute = resolve;
  });
  const fetchImpl = async (url) => {
    const u = String(url);
    if (u.includes('/execute')) return executePromise;
    if (u === '/api/actions') return jsonResponse({ ok: true, actions: [actionDef] });
    return jsonResponse({ ok: true, actions: [], entries: [], records: [], total: 0, errors: [] });
  };
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  app.setActionsCache([actionDef]);

  const trigger = new StubEl('button', doc);
  doc.activeElement = trigger;
  app.openConfirmDialog('rcon-list', actionDef, {
    confirmToken: 'token-1',
    descriptionJa: '実行しますか',
  });
  // startActionFlow が prepare 時に立てる状態を再現してから実行を開始する
  app.setActionBusy(true);
  app.handleDialogExecuteClick();
  await flush();

  assert.equal(el.dialogCancel.disabled, true, '実行中はキャンセルが disabled');
  assert.equal(el.dialogExecute.textContent, '実行中…', '実行中表示になる');
  assert.equal(app.getActionBusy(), true);

  app.handleDialogKeydown({ key: 'Escape' });
  assert.equal(el.dialogOverlay.hidden, false, '実行中は ESC で閉じない');
  assert.equal(app.getActionBusy(), true, '実行中は ESC でも actionBusy が解けない');

  app.handleDialogOverlayClick({ target: el.dialogOverlay });
  assert.equal(el.dialogOverlay.hidden, false, '実行中は背景クリックで閉じない');
  assert.equal(app.getActionBusy(), true, '実行中は背景クリックでも actionBusy が解けない');

  resolveExecute(jsonResponse({
    ok: true,
    result: { ok: true, actionId: 'rcon-list', summaryJa: '完了しました' },
  }));
  await waitFor(
    () => app.getActionBusy() === false && el.dialogCancel.disabled === false,
    '実行完了後の状態',
  );
  assert.equal(app.getDialogState().mode, 'result');
  assert.equal(el.dialogCancel.textContent, '閉じる');

  app.handleDialogKeydown({ key: 'Escape' });
  assert.equal(el.dialogOverlay.hidden, true, '実行完了後は ESC で閉じられる');
});

test('確認表示中は ESC・背景クリックでキャンセルでき、失敗後も ESC で閉じられる', async () => {
  const actionDef = {
    id: 'rcon-list',
    nameJa: 'プレイヤー一覧を取得',
    available: true,
    requiresConfirm: true,
    danger: 'info',
  };
  const fetchImpl = async (url) => {
    const u = String(url);
    if (u.includes('/execute')) {
      return jsonResponse(
        { ok: false, errorCode: 'CONFIRM_REQUIRED', messageJa: '確認トークンが無効です' },
        false,
        409,
      );
    }
    if (u === '/api/actions') return jsonResponse({ ok: true, actions: [actionDef] });
    return jsonResponse({ ok: true, actions: [], entries: [], records: [], total: 0, errors: [] });
  };
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  app.setActionsCache([actionDef]);

  const openConfirm = () => {
    app.openConfirmDialog('rcon-list', actionDef, {
      confirmToken: 'token-1',
      descriptionJa: '実行しますか',
    });
    // startActionFlow が prepare 時に立てる状態（確認表示中も actionBusy は true）
    app.setActionBusy(true);
  };

  // ダイアログ内クリックでは閉じない
  openConfirm();
  app.handleDialogOverlayClick({ target: el.dialogBody });
  assert.equal(el.dialogOverlay.hidden, false, 'ダイアログ内クリックでは閉じない');

  // 確認表示中（未実行）の背景クリックでキャンセルできる
  app.handleDialogOverlayClick({ target: el.dialogOverlay });
  assert.equal(el.dialogOverlay.hidden, true, '確認表示中は背景クリックでキャンセルできる');
  assert.equal(app.getActionBusy(), false, 'キャンセルで actionBusy が解ける');

  // 確認表示中の ESC でもキャンセルできる
  openConfirm();
  app.handleDialogKeydown({ key: 'Escape' });
  assert.equal(el.dialogOverlay.hidden, true, '確認表示中は ESC でキャンセルできる');
  assert.equal(app.getActionBusy(), false);

  // 失敗後は再試行状態になり、ESC で閉じられる
  openConfirm();
  await app.executeAction('rcon-list', 'token-1', true);
  await flush();
  assert.equal(app.getDialogState().retryFromPrepare, true, '失敗時は再試行（prepare やり直し）状態');
  assert.equal(el.dialogCancel.disabled, false, '失敗後はキャンセルが有効');
  assert.equal(el.dialogExecute.textContent, '再試行する');

  app.handleDialogKeydown({ key: 'Escape' });
  assert.equal(el.dialogOverlay.hidden, true, '失敗後は ESC で閉じられる');
});

test('エラー詳細はタイトル1回・新規は badge-new・severity 非critical はバッジなし', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  setupEls(app, doc);
  const titleJa = 'DBがロックされています';

  const container = new StubEl('div', doc);
  app.renderErrorDetailInto(container, {
    error: {
      level: 'ERROR', isNew: true, severity: 'error',
      titleJa, count: 3, source: 'FuguCore',
    },
    pattern: { severity: 'error', titleJa },
    samples: [],
    suggestedActions: [],
  }, 'fpdetail00000001', false);

  assert.equal(
    leafTexts(container).filter((t) => t === titleJa).length,
    1,
    '日本語タイトルは本文に 1 回だけ表示される',
  );
  const badges = badgeNodes(container);
  const newBadges = badges.filter((b) => b.textContent === '新規');
  assert.equal(newBadges.length, 1, '新規バッジが 1 件ある');
  assert.ok(hasClass(newBadges[0], 'badge-new'), '新規は badge-new');
  assert.ok(!hasClass(newBadges[0], 'badge-error'), '新規が badge-error (ERROR と同色) ではない');
  const badgeTexts = badges.map((b) => b.textContent);
  assert.ok(badgeTexts.includes('ERROR'), 'レベルバッジ ERROR がある');
  assert.ok(!badgeTexts.includes('エラー'), 'severity=error のバッジがレベルバッジと重複しない');
  assert.ok(!badgeTexts.includes('警告'), 'severity=warn のバッジがない');
  assert.ok(!badgeTexts.includes('重大'), '非critical では重大バッジがない');

  const criticalContainer = new StubEl('div', doc);
  app.renderErrorDetailInto(criticalContainer, {
    error: {
      level: 'FATAL', isNew: false, severity: 'critical',
      titleJa, count: 1, source: 'FuguCore',
    },
    pattern: { severity: 'critical', titleJa },
    samples: [],
    suggestedActions: [],
  }, 'fpdetail00000002', false);
  assert.equal(
    badgeNodes(criticalContainer).filter((b) => b.textContent === '重大').length,
    1,
    'critical のときだけ重大バッジが 1 件ある',
  );
});

test('エラーカードは新規 badge-new・severity 非critical なし・critical のみ重大', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  app.setErrorsCache([
    {
      fingerprint: 'fp00000000000001', level: 'ERROR', isNew: true, severity: 'error',
      titleJa: 'DBがロックされています', source: 'FuguCore', count: 2, lastSeen: '2026-12-19T01:02:03',
    },
    {
      fingerprint: 'fp00000000000002', level: 'WARN', isNew: false, severity: 'warn',
      titleJa: '設定の警告です', source: 'FuguCore', count: 1, lastSeen: '2026-12-19T01:02:04',
    },
    {
      fingerprint: 'fp00000000000003', level: 'ERROR', isNew: false, severity: 'critical',
      titleJa: '領域が破損しています', source: 'FuguCore', count: 1, lastSeen: '2026-12-19T01:02:05',
    },
  ]);

  app.renderErrorList();

  const badges = badgeNodes(el.errorList);
  const badgeTexts = badges.map((b) => b.textContent);
  const newBadges = badges.filter((b) => b.textContent === '新規');
  assert.equal(newBadges.length, 1, '新規バッジが 1 件ある');
  assert.ok(hasClass(newBadges[0], 'badge-new'), '新規は badge-new');
  assert.ok(!hasClass(newBadges[0], 'badge-error'), '新規が badge-error ではない');
  assert.equal(badgeTexts.filter((t) => t === 'ERROR').length, 2, 'ERROR レベルバッジが 2 件');
  assert.equal(badgeTexts.filter((t) => t === 'WARN').length, 1, 'WARN レベルバッジが 1 件');
  assert.ok(!badgeTexts.includes('エラー'), 'severity=error のバッジがない');
  assert.ok(!badgeTexts.includes('警告'), 'severity=warn のバッジがない');
  assert.equal(badgeTexts.filter((t) => t === '重大').length, 1, 'critical のカードだけ重大バッジがある');
});

test('openErrorDetail の見出しは「エラー詳細」固定でタイトルは本文に 1 回', async () => {
  const titleJa = 'DBがロックされています';
  const fetchImpl = async (url) => {
    if (String(url).includes('/api/errors/')) {
      return jsonResponse({
        ok: true,
        error: {
          level: 'ERROR', isNew: true, severity: 'error',
          titleJa, count: 1, source: 'FuguCore',
        },
        pattern: { severity: 'error', titleJa },
        samples: [],
        suggestedActions: [],
      });
    }
    return jsonResponse({ ok: true });
  };
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  app.setErrorsCache([]);

  app.openErrorDetail('fpdetail00000001');
  await waitFor(
    () => leafTexts(el.errorDetailBody).includes(titleJa),
    'エラー詳細本文のタイトル',
  );

  assert.equal(el.errorDetailTitle.textContent, 'エラー詳細', '詳細カード見出しは固定文言');
  assert.equal(
    leafTexts(el.errorDetailBody).filter((t) => t === titleJa).length,
    1,
    '本文に日本語タイトルが 1 回だけ表示される',
  );
});

test('renderActions は danger のとき btn-danger、disabled でもクラスを維持する', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  const restart = {
    id: 'server-restart', nameJa: 'サーバーを再起動', danger: 'danger',
    available: true, descriptionJa: '再起動します',
  };
  app.setActionsCache([
    restart,
    {
      id: 'server-restart-off', nameJa: 'サーバーを再起動（不可）', danger: 'danger',
      available: false, unavailableReason: '使用中です', descriptionJa: '再起動します',
    },
    {
      id: 'rcon-list', nameJa: 'プレイヤー一覧を取得', danger: 'info',
      available: true, descriptionJa: '一覧を取得します',
    },
  ]);

  app.renderActions();

  const buttons = findNodes(el.actionList, (n) => n.tagName === 'BUTTON');
  assert.equal(buttons.length, 3, 'アクションボタンが 3 件ある');
  assert.ok(hasClass(buttons[0], 'btn-danger'), 'danger アクションは btn-danger');
  assert.ok(!hasClass(buttons[0], 'btn-primary'), 'danger アクションは btn-primary ではない');
  assert.equal(buttons[0].disabled, false);
  assert.ok(hasClass(buttons[1], 'btn-danger'), 'disabled な danger も btn-danger を維持する');
  assert.equal(buttons[1].disabled, true);
  assert.ok(hasClass(buttons[2], 'btn-primary'), 'info アクションは btn-primary');
  assert.ok(!hasClass(buttons[2], 'btn-danger'), 'info アクションは btn-danger ではない');

  const trigger = new StubEl('button', doc);
  doc.activeElement = trigger;
  app.openConfirmDialog('server-restart', restart, {
    confirmToken: 'token-1',
    descriptionJa: '再起動します',
  });
  assert.ok(hasClass(el.dialogExecute, 'btn-danger'), '確認ダイアログの実行ボタンも danger は btn-danger');
});

test('renderLogRow のソースは省略表示のため title を持つ', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  setupEls(app, doc);

  const row = app.renderLogRow({
    id: 7,
    time: '01:02:03',
    level: 'INFO',
    source: 'VeryLongSourceNameForEllipsis',
    message: 'hello',
  });

  const sourceNodes = findNodes(row, (n) => hasClass(n, 'log-source'));
  assert.equal(sourceNodes.length, 1, 'log-source が 1 件ある');
  assert.equal(sourceNodes[0].textContent, 'VeryLongSourceNameForEllipsis');
  assert.equal(
    sourceNodes[0].title,
    'VeryLongSourceNameForEllipsis',
    '省略表示でも全体を確認できるよう title を持つ',
  );
});

function rowValue(root, label) {
  const rows = findNodes(root, (n) => hasClass(n, 'metric-row') || hasClass(n, 'kv-row'));
  for (const r of rows) {
    if (r.children.length >= 2 && r.children[0].textContent === label) {
      return r.children[1].textContent;
    }
  }
  return null;
}

function makeSystemState(systemOverrides = {}, topOverrides = {}) {
  const GiB = 1024 * 1024 * 1024;
  const system = {
    sampledAt: '2026-12-19T12:00:00.000Z',
    stale: false,
    errorCode: null,
    host: { uptimeSeconds: 90061 },
    cpu: {
      model: 'AMD Ryzen Test CPU',
      cores: 8,
      usagePercent: 82.5,
      perCore: [10, 80, 95, 20],
    },
    memory: {
      totalBytes: 16 * GiB,
      usedBytes: 8 * GiB,
      freeBytes: 8 * GiB,
      usedPercent: 95,
      committedBytes: 10 * GiB,
      commitLimitBytes: 20 * GiB,
      percentCommitted: 50,
      availableMBytes: 9506,
      cacheBytes: GiB,
      pagesPerSec: 79,
      pageReadsPerSec: 30,
      pageWritesPerSec: 0,
    },
    disk: {
      readBytesPerSec: 1024 * 1024,
      writeBytesPerSec: 512 * 1024,
      serverRootFreeBytes: 25 * GiB,
      serverRootTotalBytes: 100 * GiB,
      serverRootUsedPercent: 75,
    },
    network: {
      rxBytesPerSec: 2048,
      txBytesPerSec: 1024,
    },
    process: {
      pid: 12345,
      workingSetBytes: 2 * 1024 * 1024,
      privateBytes: 4 * 1024 * 1024,
      cpuPercent: 4.2,
    },
    temps: {
      available: true,
      source: 'librehardwaremonitor-wmi',
      cpuC: 62,
      cpuPackageC: 65,
      gpuC: 48,
      motherboardC: 38,
      errorCode: null,
    },
    ...systemOverrides,
  };
  return {
    server: { running: true, pid: 12345, rcon: { enabled: true, ok: true } },
    players: { online: 1, max: 20, names: ['Alice'] },
    tps: '1m 20.0 / 5m 19.9 / 15m 19.8',
    mspt: '5s 12.3 / 1m 10.4 / 5m 9.8',
    system,
    errors: { top: [] },
    generatedAt: '2026-12-19T12:00:00',
    ...topOverrides,
  };
}

test('renderOverview は system の CPU/メモリ/ディスク/ネット/温度/プロセスと MSPT を表示する', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);

  app.renderOverview(makeSystemState());

  const sysTexts = leafTexts(el.systemMetrics);
  const sysJoined = sysTexts.join(' | ');
  // CPU
  assert.equal(rowValue(el.systemMetrics, '合計使用率'), '82.5%');
  assert.equal(rowValue(el.systemMetrics, 'モデル'), 'AMD Ryzen Test CPU');
  assert.equal(rowValue(el.systemMetrics, 'コア数'), '8');
  // メモリ
  assert.equal(rowValue(el.systemMetrics, '使用量'), '8 GB / 16 GB');
  assert.equal(rowValue(el.systemMetrics, '使用率'), '95%');
  assert.equal(rowValue(el.systemMetrics, 'コミット'), '10 GB / 20 GB (50%)');
  assert.equal(rowValue(el.systemMetrics, '利用可能'), '9506 MB');
  assert.equal(rowValue(el.systemMetrics, 'キャッシュ'), '1 GB');
  assert.equal(rowValue(el.systemMetrics, 'Pages/sec'), '79/秒');
  assert.equal(rowValue(el.systemMetrics, 'Page Read/sec'), '30/秒');
  assert.equal(rowValue(el.systemMetrics, 'Page Write/sec'), '0/秒');
  // ディスク
  assert.equal(rowValue(el.systemMetrics, '読み取り速度'), '1 MB/秒');
  assert.equal(rowValue(el.systemMetrics, '書き込み速度'), '512 KB/秒');
  assert.equal(rowValue(el.systemMetrics, 'サーバードライブ空き'), '25 GB / 100 GB');
  assert.equal(rowValue(el.systemMetrics, 'サーバードライブ使用率'), '75%');
  // ネットワーク・TPS
  assert.ok(leafTexts(el.systemMetrics).includes('ネットワーク・TPS'), 'ネットワーク・TPS カードがある');
  assert.equal(rowValue(el.systemMetrics, '受信速度'), '2 KB/秒');
  assert.equal(rowValue(el.systemMetrics, '送信速度'), '1 KB/秒');
  assert.equal(rowValue(el.systemMetrics, 'TPS'), '1m 20.0 / 5m 19.9 / 15m 19.8');
  assert.equal(rowValue(el.systemMetrics, 'MSPT (avg/min/max, ms)'), '5s 12.3\n1m 10.4\n5m 9.8');
  // 温度は CPU温度 1 行のみ（Package 優先、GPU/マザーボードは非表示）
  assert.equal(rowValue(el.systemMetrics, 'CPU温度'), '65℃');
  assert.equal(rowValue(el.systemMetrics, 'CPU パッケージ'), null, 'CPU パッケージ行は出ない');
  assert.equal(rowValue(el.systemMetrics, 'CPU'), null, 'CPU 行は出ない（完全一致）');
  assert.equal(rowValue(el.systemMetrics, 'GPU'), null, 'GPU 行は出ない');
  assert.equal(rowValue(el.systemMetrics, 'マザーボード'), null, 'マザーボード行は出ない');
  assert.ok(sysJoined.includes('取得元: librehardwaremonitor-wmi'));
  assert.ok(!sysJoined.includes('前回値（更新失敗）'));
  // プロセス・稼働時間
  assert.equal(rowValue(el.systemMetrics, 'PID'), '12345');
  assert.equal(rowValue(el.systemMetrics, 'ワーキングセット'), '2 MB');
  assert.equal(rowValue(el.systemMetrics, 'プライベート'), '4 MB');
  assert.equal(rowValue(el.systemMetrics, 'CPU使用率'), '4.2%');
  assert.equal(rowValue(el.systemMetrics, 'ホスト稼働時間'), '1d 1h 1m');

  // progress バー: 合計 (CPU warn / メモリ high / ディスク warn 境界)
  const bars = findNodes(el.systemMetrics, (n) => n.tagName === 'PROGRESS');
  const mainBars = bars.filter((b) => !hasClass(b, 'metric-mini-bar'));
  assert.equal(mainBars.length, 3, '合計バーは CPU/メモリ/ディスクの 3 件');
  for (const b of mainBars) {
    assert.equal(b.getAttribute('max'), '100');
    assert.ok(hasClass(b, 'metric-bar'));
  }
  assert.equal(mainBars[0].getAttribute('value'), '82.5');
  assert.equal(Number(mainBars[0].value), 82.5);
  assert.ok(hasClass(mainBars[0], 'is-warn'), 'CPU 82.5% は is-warn');
  assert.ok(!hasClass(mainBars[0], 'is-high'));
  assert.equal(mainBars[1].getAttribute('value'), '95');
  assert.ok(hasClass(mainBars[1], 'is-high'), 'メモリ 95% は is-high');
  assert.equal(mainBars[2].getAttribute('value'), '75');
  assert.ok(hasClass(mainBars[2], 'is-warn'), 'ディスク 75% は is-warn (境界含む)');
  assert.ok(mainBars[0].getAttribute('aria-label').includes('82.5%'));

  // コア別ミニバー
  const minis = bars.filter((b) => hasClass(b, 'metric-mini-bar'));
  assert.equal(minis.length, 4, 'perCore 4 件分のミニバー');
  assert.equal(minis[0].getAttribute('value'), '10');
  assert.equal(minis[0].getAttribute('aria-label'), 'コア1使用率 10%');
  assert.equal(minis[0].title, '10%');
  assert.ok(hasClass(minis[1], 'is-warn'));
  assert.ok(hasClass(minis[2], 'is-high'));

  // TPS / MSPT はネットワーク・TPS カード側（上部カードには出ない）
  assert.equal(rowValue(el.overviewCards, 'TPS'), null, '概要上部カードに TPS は無い');
  assert.equal(rowValue(el.overviewCards, 'MSPT (avg/min/max, ms)'), null, '概要上部カードに MSPT は無い');
  // 上部はログカードのみ
  assert.ok(leafTexts(el.overviewCards).includes('ログ'), '上部カードは「ログ」');
  assert.ok(rowValue(el.overviewCards, '最終ログ時刻') !== null, '最終ログ時刻がある');
  assert.ok(rowValue(el.overviewCards, 'ログバッファ件数') !== null, 'ログバッファ件数がある');
  assert.equal(rowValue(el.overviewCards, 'プレイヤー名'), 'Alice');
});

test('temps.available=false は errorCode 別に未取得を表示する', async () => {
  const cases = [
    ['LHM_NOT_RUNNING', '未取得（LibreHardwareMonitor 未起動）'],
    ['NO_SENSORS', '未取得（温度センサーなし）'],
    ['LHM_INVALID', '未取得（LHM 応答不正）'],
    ['SOMETHING_ELSE', '未取得'],
    [null, '未取得'],
  ];
  for (const [code, expected] of cases) {
    const fetchImpl = async () => jsonResponse({ ok: true });
    const { app, doc } = loadApp(fetchImpl);
    const el = setupEls(app, doc);
    app.renderOverview(makeSystemState({
      temps: {
        available: false,
        source: 'none',
        cpuC: null,
        cpuPackageC: null,
        gpuC: null,
        motherboardC: null,
        errorCode: code,
      },
    }));
    const unavailable = findNodes(el.systemMetrics, (n) => hasClass(n, 'metric-unavailable'));
    assert.ok(
      unavailable.some((n) => n.textContent === expected),
      `${code} のとき「${expected}」が表示されること: ${leafTexts(el.systemMetrics).join(' | ')}`,
    );
    assert.ok(
      !leafTexts(el.systemMetrics).some((t) => t.includes('℃')),
      `${code} のとき温度値 (℃) は表示されないこと`,
    );
  }
});

test('温度は CPU温度 1 行で Package 優先・cpuC へのフォールバック・-- 表示になる', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const cases = [
    [{ cpuPackageC: 65, cpuC: 62 }, '65℃'],
    [{ cpuPackageC: '65', cpuC: 62 }, '65℃'],
    [{ cpuPackageC: null, cpuC: 62 }, '62℃'],
    [{ cpuPackageC: NaN, cpuC: 62 }, '62℃'],
    [{ cpuPackageC: 'abc', cpuC: 62 }, '62℃'],
    [{ cpuPackageC: null, cpuC: null }, '--'],
    [{ cpuPackageC: 'abc', cpuC: null }, '--'],
    [{ cpuPackageC: NaN, cpuC: undefined }, '--'],
  ];
  for (const [tempsPart, expected] of cases) {
    const { app, doc } = loadApp(fetchImpl);
    const el = setupEls(app, doc);
    app.renderOverview(makeSystemState({
      temps: {
        available: true,
        source: 'librehardwaremonitor-wmi',
        gpuC: 48,
        motherboardC: 38,
        errorCode: null,
        ...tempsPart,
      },
    }));
    assert.equal(rowValue(el.systemMetrics, 'CPU温度'), expected, `${JSON.stringify(tempsPart)} のとき CPU温度=${expected}`);
    assert.equal(rowValue(el.systemMetrics, 'CPU パッケージ'), null, 'CPU パッケージ行は出ない');
    assert.equal(rowValue(el.systemMetrics, 'CPU'), null, 'CPU 行は出ない（完全一致）');
    assert.equal(rowValue(el.systemMetrics, 'GPU'), null, 'GPU 行は出ない');
    assert.equal(rowValue(el.systemMetrics, 'マザーボード'), null, 'マザーボード行は出ない');
  }
});

test('system:null は取得中表示、mspt:null は --、stale は前回値注記、コア別は最大32件', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  {
    const { app, doc } = loadApp(fetchImpl);
    const el = setupEls(app, doc);
    const st = makeSystemState({}, { system: null, mspt: null });
    app.renderOverview(st);
    assert.ok(leafTexts(el.systemMetrics).includes('システムメトリクスを取得中…'));
    assert.ok(leafTexts(el.systemMetrics).includes('ネットワーク・TPS'), 'system:null でもネットワーク・TPS カードが出る');
    assert.equal(rowValue(el.systemMetrics, '受信速度'), '--');
    assert.equal(rowValue(el.systemMetrics, '送信速度'), '--');
    assert.equal(rowValue(el.systemMetrics, 'TPS'), '1m 20.0 / 5m 19.9 / 15m 19.8');
    assert.equal(rowValue(el.systemMetrics, 'MSPT (avg/min/max, ms)'), '--', 'mspt:null は --');
    assert.equal(rowValue(el.overviewCards, 'TPS'), null, '概要上部カードに TPS は無い');
    assert.equal(rowValue(el.overviewCards, 'MSPT (avg/min/max, ms)'), null, '概要上部カードに MSPT は無い');
    // 他のメトリクスカードは system:null では出ない
    for (const title of ['CPU', 'メモリ', 'ディスク', '温度', 'サーバープロセス']) {
      assert.ok(!leafTexts(el.systemMetrics).includes(title), `${title} カードは出ない`);
    }
    assert.equal(rowValue(el.systemMetrics, '合計使用率'), null, 'CPU カードの行は出ない');
    assert.equal(rowValue(el.systemMetrics, 'CPU温度'), null, '温度カードは出ない');
  }
  {
    const { app, doc } = loadApp(fetchImpl);
    const el = setupEls(app, doc);
    const st = makeSystemState({}, { system: null });
    app.renderOverview(st);
    assert.ok(leafTexts(el.systemMetrics).includes('システムメトリクスを取得中…'));
    assert.equal(rowValue(el.systemMetrics, '受信速度'), '--');
    assert.equal(rowValue(el.systemMetrics, '送信速度'), '--');
    assert.equal(rowValue(el.systemMetrics, 'TPS'), '1m 20.0 / 5m 19.9 / 15m 19.8');
    assert.equal(rowValue(el.systemMetrics, 'MSPT (avg/min/max, ms)'), '5s 12.3\n1m 10.4\n5m 9.8', 'system:null でも MSPT 実値（3 行）が出る');
    const unavailable = findNodes(el.systemMetrics, (n) => hasClass(n, 'metric-unavailable'));
    assert.ok(unavailable.some((n) => n.textContent === 'システムメトリクスを取得中…'), '取得中表示は metric-unavailable');
  }
  {
    const { app, doc } = loadApp(fetchImpl);
    const el = setupEls(app, doc);
    const perCore = Array.from({ length: 40 }, (_, i) => i);
    const st = makeSystemState({
      stale: true,
      cpu: { model: 'X', cores: 40, usagePercent: 10, perCore },
    });
    app.renderOverview(st);
    const staleNotes = findNodes(el.systemMetrics, (n) => hasClass(n, 'metric-stale-note'));
    assert.equal(staleNotes.length, 1, 'stale の全体注記は 1 件だけある');
    assert.ok(staleNotes[0].textContent.includes('前回値（更新失敗）'), 'stale の注記文言がある');
    assert.equal(el.systemMetrics.children[0], staleNotes[0], 'stale 注記は #system-metrics の先頭にある');
    assert.equal(
      leafTexts(el.systemMetrics).filter((t) => t.includes('前回値（更新失敗）')).length,
      1,
      '温度カード側と重複しない',
    );
    const minis = findNodes(el.systemMetrics, (n) => n.tagName === 'PROGRESS' && hasClass(n, 'metric-mini-bar'));
    assert.equal(minis.length, 32, 'コア別バーは最大 32 件');
  }
});

test('MSPT は単位・凡例付きで3期間を改行表示し、null/空は -- になる', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  const label = 'MSPT (avg/min/max, ms)';

  app.renderOverview(makeSystemState({}, {
    mspt: '5s 0.5/0.1/1.9 / 10s 0.6/0.1/3.1 / 1m 0.6/0.1/3.3',
  }));

  const value = rowValue(el.systemMetrics, label);
  assert.ok(value !== null, 'MSPT 行がある（#system-metrics）');
  assert.equal(rowValue(el.overviewCards, label), null, 'MSPT は #overview-cards に無い');
  assert.ok(label.includes('avg/min/max'), 'ラベルに avg/min/max の凡例が入る');
  assert.ok(label.includes('ms'), 'ラベルに単位 ms が入る');
  assert.equal(value, '5s 0.5/0.1/1.9\n10s 0.6/0.1/3.1\n1m 0.6/0.1/3.3');
  assert.equal(value.split('\n').length, 3, '値は3期間の改行（\\n）を含む');
  const msptValues = findNodes(el.systemMetrics, (n) => hasClass(n, 'mspt-value'));
  assert.equal(msptValues.length, 1, 'mspt-value が 1 件ある');
  assert.equal(msptValues[0].textContent, value);

  app.renderOverview(makeSystemState({}, { mspt: null }));
  assert.equal(rowValue(el.systemMetrics, label), '--', 'mspt:null は -- になる');

  app.renderOverview(makeSystemState({}, { mspt: '' }));
  assert.equal(rowValue(el.systemMetrics, label), '--', 'mspt が空なら -- になる');
});

test('数値 null と process:null でも -- 表示で落ちない', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  app.renderOverview(makeSystemState({
    host: { uptimeSeconds: null },
    cpu: { model: null, cores: null, usagePercent: null, perCore: [] },
    memory: {
      totalBytes: null, usedBytes: null, freeBytes: null, usedPercent: null,
      committedBytes: null, commitLimitBytes: null, percentCommitted: null,
      availableMBytes: null, cacheBytes: null,
      pagesPerSec: null, pageReadsPerSec: null, pageWritesPerSec: null,
    },
    disk: {
      readBytesPerSec: null, writeBytesPerSec: null,
      serverRootFreeBytes: null, serverRootTotalBytes: null, serverRootUsedPercent: null,
    },
    network: { rxBytesPerSec: null, txBytesPerSec: null },
    process: null,
    temps: { available: true, source: null, cpuC: null, cpuPackageC: null, gpuC: null, motherboardC: null, errorCode: null },
  }));
  assert.equal(rowValue(el.systemMetrics, '合計使用率'), '--');
  assert.equal(rowValue(el.systemMetrics, 'モデル'), '--');
  assert.equal(rowValue(el.systemMetrics, '使用量'), '--');
  assert.equal(rowValue(el.systemMetrics, 'PID'), '--');
  assert.equal(rowValue(el.systemMetrics, 'ワーキングセット'), '--');
  assert.equal(rowValue(el.systemMetrics, 'ホスト稼働時間'), '--');
  assert.equal(rowValue(el.systemMetrics, 'CPU温度'), '--');
  const bars = findNodes(el.systemMetrics, (n) => n.tagName === 'PROGRESS' && !hasClass(n, 'metric-mini-bar'));
  assert.ok(bars.length >= 3);
  assert.ok(bars.every((b) => b.getAttribute('max') === '100' && b.getAttribute('value') === '0'));
  assert.ok(bars[0].getAttribute('aria-label').includes('--'));
});

test('B-315 beta（coordManaged:false / coord:null）は「予約台帳: 対象外（ベータ環境）」を表示し不明表示を出さない', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  app.applyMeta({
    tool: 'fugu-server-console',
    version: '0.1.0',
    coordOwner: 'user',
    target: { slot: 'beta', coordManaged: false, restartSupported: false },
  });

  app.renderOverview(makeSystemState({}, { coord: null }));

  assert.ok(leafTexts(el.overviewCards).includes('スロット予約・所有権'), 'スロット予約・所有権カードがある');
  assert.equal(rowValue(el.overviewCards, '予約台帳'), '対象外（ベータ環境）');
  assert.ok(
    !leafTexts(el.overviewCards).includes('取得できません（不明）'),
    'beta では「取得できません（不明）」が出ない',
  );
});

test('B-315 slot-2（coord:null）は従来どおり「取得できません（不明）」を表示する', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  app.applyMeta({
    tool: 'fugu-server-console',
    version: '0.1.0',
    coordOwner: 'test-owner',
    target: { slot: 'slot-2', coordManaged: true, restartSupported: true },
  });

  app.renderOverview(makeSystemState({}, { coord: null }));

  assert.ok(leafTexts(el.overviewCards).includes('スロット予約・所有権'), 'スロット予約・所有権カードがある');
  assert.equal(rowValue(el.overviewCards, '予約情報'), '取得できません（不明）');
  assert.equal(rowValue(el.overviewCards, '予約台帳'), null, 'slot-2 では予約台帳（対象外）行は出ない');
});

test('ホスト稼働時間が1日未満のとき Xh Ym 形式になる', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  app.renderOverview(makeSystemState({ host: { uptimeSeconds: 3661 } }));
  assert.equal(rowValue(el.systemMetrics, 'ホスト稼働時間'), '1h 1m');
});

/* ---------- B-318 テーマ＆使用率グラフ ---------- */
function chartCards(root) {
  return (root.children || []).filter((c) => hasClass(c, 'chart-card'));
}

function chartSvgs(root) {
  return findNodes(root, (n) => n.tagName === 'SVG' && hasClass(n, 'usage-chart-svg'));
}

function chartPaths(root, cls) {
  return findNodes(root, (n) => n.tagName === 'PATH' && hasClass(n, cls));
}

function chartCircles(root, cls) {
  return findNodes(root, (n) => n.tagName === 'CIRCLE' && hasClass(n, cls));
}

function chartTextValues(root) {
  return findNodes(root, (n) => n.tagName === 'TEXT').map((n) => n.textContent);
}

function assertNoNaNCoords(root) {
  for (const node of walkAll(root)) {
    const attrs = node._attrs || {};
    for (const value of Object.values(attrs)) {
      assert.ok(!String(value).includes('NaN'), `座標に NaN がある: ${JSON.stringify(attrs)}`);
      assert.ok(!String(value).includes('Infinity'), `座標に Infinity がある: ${JSON.stringify(attrs)}`);
    }
  }
}

function chartCurrent(card) {
  const found = findNodes(card, (n) => hasClass(n, 'chart-current'));
  return found.length ? found[0] : null;
}

test('B-318 テーマは既定 dark で toggleTheme が light/dark を切り替え保存・ボタンを更新する', async () => {
  const storage = makeMemoryStorage();
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl, { localStorage: storage });
  const el = setupEls(app, doc);

  assert.equal(app.loadStoredTheme(), 'dark', '未設定時は既定 dark');
  app.applyTheme(app.loadStoredTheme(), false);
  assert.equal(doc.documentElement.getAttribute('data-theme'), 'dark');
  assert.equal(el.btnTheme.textContent, 'ライト表示');
  assert.equal(el.btnTheme.getAttribute('aria-pressed'), 'false');
  assert.equal(el.btnTheme.title, 'ライトテーマに切替');

  assert.equal(app.toggleTheme(), 'light');
  assert.equal(doc.documentElement.getAttribute('data-theme'), 'light');
  assert.equal(storage.getItem('fuguConsoleTheme'), 'light', 'light が保存される');
  assert.equal(el.btnTheme.textContent, 'ダーク表示');
  assert.equal(el.btnTheme.getAttribute('aria-pressed'), 'true');
  assert.equal(el.btnTheme.title, 'ブラック基調（ダークテーマ）に切替');

  assert.equal(app.toggleTheme(), 'dark');
  assert.equal(doc.documentElement.getAttribute('data-theme'), 'dark');
  assert.equal(storage.getItem('fuguConsoleTheme'), 'dark', 'dark が保存される');
  assert.equal(el.btnTheme.textContent, 'ライト表示');
  assert.equal(el.btnTheme.getAttribute('aria-pressed'), 'false');
});

test('B-318 テーマは保存済み light を読み、破損・例外 storage でも dark へフォールバックする', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  {
    const { app, doc } = loadApp(fetchImpl, {
      localStorage: makeMemoryStorage({ fuguConsoleTheme: 'light' }),
    });
    const el = setupEls(app, doc);
    assert.equal(app.loadStoredTheme(), 'light');
    app.applyTheme(app.loadStoredTheme(), false);
    assert.equal(doc.documentElement.getAttribute('data-theme'), 'light');
    assert.equal(el.btnTheme.textContent, 'ダーク表示');
    assert.equal(el.btnTheme.getAttribute('aria-pressed'), 'true');
  }
  {
    const { app, doc } = loadApp(fetchImpl, {
      localStorage: makeMemoryStorage({ fuguConsoleTheme: 'blue' }),
    });
    setupEls(app, doc);
    assert.equal(app.loadStoredTheme(), 'dark', '不正値は dark');
    app.applyTheme(app.loadStoredTheme(), false);
    assert.equal(doc.documentElement.getAttribute('data-theme'), 'dark');
  }
  {
    const throwing = {
      getItem() { throw new Error('blocked'); },
      setItem() { throw new Error('blocked'); },
    };
    const { app, doc } = loadApp(fetchImpl, { localStorage: throwing });
    const el = setupEls(app, doc);
    assert.equal(app.loadStoredTheme(), 'dark', '例外時は dark');
    app.applyTheme('dark', false);
    assert.equal(app.toggleTheme(), 'light', '保存失敗でも切替できる');
    assert.equal(doc.documentElement.getAttribute('data-theme'), 'light');
    assert.equal(el.btnTheme.textContent, 'ダーク表示');
  }
});

test('B-318 グラフは history 複数点から CPU/メモリ 2 枚・現在値・ピーク・平均・点数を描く', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  const points = [
    { at: '2026-12-19T11:55:00.000Z', cpuPercent: 10, memoryPercent: 20 },
    { at: '2026-12-19T11:56:00.000Z', cpuPercent: 30, memoryPercent: 40 },
    { at: '2026-12-19T11:57:00.000Z', cpuPercent: 50, memoryPercent: 60 },
    { at: '2026-12-19T11:58:00.000Z', cpuPercent: 80, memoryPercent: 70 },
  ];
  app.renderOverview(makeSystemState({
    history: { maxPoints: 60, intervalMs: 5000, points },
  }));

  const cards = chartCards(el.systemCharts);
  assert.equal(cards.length, 2, 'グラフカードは 2 枚');
  assert.ok(leafTexts(cards[0]).includes('CPU 使用率（直近 5 分）'));
  assert.ok(leafTexts(cards[1]).includes('メモリ使用率（直近 5 分）'));

  const cpuCurrent = chartCurrent(cards[0]);
  assert.equal(cpuCurrent.textContent, '80%');
  assert.ok(hasClass(cpuCurrent, 'is-warn'), 'CPU 80% は is-warn');
  assert.ok(!hasClass(cpuCurrent, 'is-high'));
  const memCurrent = chartCurrent(cards[1]);
  assert.equal(memCurrent.textContent, '70%');
  assert.ok(!hasClass(memCurrent, 'is-warn'));

  const cpuTexts = leafTexts(cards[0]);
  assert.ok(cpuTexts.includes('ピーク: 80%'), `CPU ピーク: ${cpuTexts.join('|')}`);
  assert.ok(cpuTexts.includes('平均: 42.5%'), `CPU 平均: ${cpuTexts.join('|')}`);
  assert.ok(cpuTexts.includes('サンプル: 4 / 60 点'));
  const memTexts = leafTexts(cards[1]);
  assert.ok(memTexts.includes('ピーク: 70%'));
  assert.ok(memTexts.includes('平均: 47.5%'));
  assert.ok(memTexts.includes('サンプル: 4 / 60 点'));

  const svgs = chartSvgs(el.systemCharts);
  assert.equal(svgs.length, 2, 'SVG は 2 件');
  for (const svg of svgs) {
    assert.equal(svg.getAttribute('viewBox'), '0 0 420 144');
    assert.equal(svg.getAttribute('role'), 'img');
  }
  assert.ok(svgs[0].getAttribute('aria-label').includes('80%'), 'CPU aria-label に現在値');
  assert.ok(svgs[0].getAttribute('aria-label').includes('ピーク 80%'), 'CPU aria-label にピーク');

  assert.equal(chartPaths(el.systemCharts, 'chart-line-cpu').length, 1);
  assert.equal(chartPaths(el.systemCharts, 'chart-area-cpu').length, 1);
  assert.equal(chartPaths(el.systemCharts, 'chart-line-mem').length, 1);
  assert.equal(chartPaths(el.systemCharts, 'chart-area-mem').length, 1);
  const gridLines = findNodes(el.systemCharts, (n) => n.tagName === 'LINE' && hasClass(n, 'chart-grid-line'));
  assert.equal(gridLines.length, 10, 'グリッド線は 2 枚で 10 本 (0/25/50/75/100%)');

  const cpuDots = chartCircles(el.systemCharts, 'chart-dot-cpu');
  assert.equal(cpuDots.length, 1, 'CPU 最新ドットは 1 件');
  assert.equal(cpuDots[0].getAttribute('cx'), '410', '最新点は右端');
  assert.equal(cpuDots[0].getAttribute('cy'), '33.2');
  assert.equal(cpuDots[0].getAttribute('r'), '3.5');
  const memDots = chartCircles(el.systemCharts, 'chart-dot-mem');
  assert.equal(memDots.length, 1);
  assert.equal(memDots[0].getAttribute('cx'), '410');
  assert.equal(memDots[0].getAttribute('cy'), '43.8');

  const texts = chartTextValues(el.systemCharts);
  for (const expected of ['100%', '50%', '0%', '5分前', '2.5分前']) {
    assert.ok(texts.includes(expected), `軸ラベル ${expected} がある: ${texts.join('|')}`);
  }
  assert.ok(texts.some((t) => /^\d{2}:\d{2}:\d{2}$/.test(t)), '右端に最新時刻ラベルがある');
  assertNoNaNCoords(el.systemCharts);
});

test('B-318 グラフは null 混在点を安全にスキップし NaN を出さず高負荷色分けをする', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  const points = [
    { at: '2026-12-19T11:55:00.000Z', cpuPercent: 10, memoryPercent: null },
    { at: '2026-12-19T11:56:00.000Z', cpuPercent: null, memoryPercent: 60 },
    { at: '2026-12-19T11:57:00.000Z', cpuPercent: 50, memoryPercent: null },
    { at: '2026-12-19T11:58:00.000Z', cpuPercent: null, memoryPercent: null },
    { at: '2026-12-19T11:59:00.000Z', cpuPercent: 95, memoryPercent: null },
  ];
  app.renderSystemMetrics(makeSystemState({
    history: { maxPoints: 60, intervalMs: 5000, points },
  }).system, {});

  const cards = chartCards(el.systemCharts);
  assert.equal(cards.length, 2);
  const cpuCurrent = chartCurrent(cards[0]);
  assert.equal(cpuCurrent.textContent, '95%');
  assert.ok(hasClass(cpuCurrent, 'is-high'), 'CPU 95% は is-high');
  assert.ok(leafTexts(cards[0]).includes('ピーク: 95%'));
  assert.ok(leafTexts(cards[0]).includes('平均: 51.7%'));
  assert.ok(leafTexts(cards[0]).includes('サンプル: 5 / 60 点'));

  const memCurrent = chartCurrent(cards[1]);
  assert.equal(memCurrent.textContent, '60%', '末尾 null でも最新有効値を現在値にする');
  assert.ok(leafTexts(cards[1]).includes('ピーク: 60%'));
  assert.ok(leafTexts(cards[1]).includes('平均: 60%'));

  assert.equal(chartPaths(el.systemCharts, 'chart-line-cpu').length, 0, '孤立点のみでは折れ線なし');
  assert.equal(chartCircles(el.systemCharts, 'chart-dot-cpu').length, 3, 'CPU 孤立点と最新点を描く');
  assert.equal(chartCircles(el.systemCharts, 'chart-dot-mem').length, 1);
  assertNoNaNCoords(el.systemCharts);
});

test('B-318 グラフは 1 点のみ・0 点・history 欠落旧形式・sys:null を安全に描く', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);

  // 1 点のみ（右端にドット）
  app.renderSystemMetrics(makeSystemState({
    history: {
      maxPoints: 60,
      intervalMs: 5000,
      points: [{ at: '2026-12-19T11:59:00.000Z', cpuPercent: 42, memoryPercent: 99 }],
    },
  }).system, {});
  {
    const cards = chartCards(el.systemCharts);
    assert.equal(cards.length, 2);
    assert.equal(chartCurrent(cards[0]).textContent, '42%');
    assert.ok(!hasClass(chartCurrent(cards[0]), 'is-warn'));
    assert.equal(chartCurrent(cards[1]).textContent, '99%');
    assert.ok(hasClass(chartCurrent(cards[1]), 'is-high'));
    assert.ok(leafTexts(cards[0]).includes('サンプル: 1 / 60 点'));
    assert.equal(chartCircles(el.systemCharts, 'chart-dot-cpu').length, 1);
    assert.equal(chartCircles(el.systemCharts, 'chart-dot-cpu')[0].getAttribute('cx'), '410');
    assert.equal(chartCircles(el.systemCharts, 'chart-dot-mem').length, 1);
    assertNoNaNCoords(el.systemCharts);
  }

  // 0 点（空状態）
  app.renderSystemMetrics(makeSystemState({
    history: { maxPoints: 60, intervalMs: 5000, points: [] },
  }).system, {});
  {
    const texts = chartTextValues(el.systemCharts);
    assert.equal(texts.filter((t) => t === 'データ収集中…').length, 2, '空状態を 2 枚表示');
    const cards = chartCards(el.systemCharts);
    assert.equal(chartCurrent(cards[0]).textContent, '--');
    assert.ok(leafTexts(cards[0]).includes('ピーク: --'));
    assert.ok(leafTexts(cards[0]).includes('サンプル: 0 / 60 点'));
    assert.equal(chartCircles(el.systemCharts, 'chart-dot-cpu').length, 0);
    assertNoNaNCoords(el.systemCharts);
  }

  // history 欠落の旧形式（現在値 1 点フォールバック）
  app.renderSystemMetrics(makeSystemState().system, {});
  {
    const cards = chartCards(el.systemCharts);
    assert.equal(chartCurrent(cards[0]).textContent, '82.5%');
    assert.ok(hasClass(chartCurrent(cards[0]), 'is-warn'));
    assert.equal(chartCurrent(cards[1]).textContent, '95%');
    assert.ok(hasClass(chartCurrent(cards[1]), 'is-high'));
    assert.ok(leafTexts(cards[0]).includes('サンプル: 1 / 60 点'));
    assert.equal(chartCircles(el.systemCharts, 'chart-dot-cpu').length, 1);
    assertNoNaNCoords(el.systemCharts);
  }

  // sys:null（未取得）
  app.renderSystemMetrics(null, {});
  {
    const cards = chartCards(el.systemCharts);
    assert.equal(cards.length, 2, 'sys:null でも 2 枚の空状態カード');
    assert.equal(chartTextValues(el.systemCharts).filter((t) => t === 'データ収集中…').length, 2);
    assert.equal(chartCurrent(cards[0]).textContent, '--');
    assertNoNaNCoords(el.systemCharts);
  }
});

test('B-318 グラフは maxPoints 超の入力を最新 maxPoints 件へ切り詰める (8 点→5 点)', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  const cpuValues = [0, 10, 20, 30, 40, 50, 60, 70];
  const memValues = [5, 15, 25, 35, 45, 55, 65, 75];
  const points = cpuValues.map((cpuPercent, i) => ({
    at: `2026-12-19T11:52:0${i}.000Z`,
    cpuPercent,
    memoryPercent: memValues[i],
  }));
  app.renderSystemMetrics(makeSystemState({
    history: { maxPoints: 5, intervalMs: 5000, points },
  }).system, {});

  const cards = chartCards(el.systemCharts);
  assert.equal(cards.length, 2);
  // 最新 5 点 (CPU 30..70 / メモリ 35..75) のみで集計する
  assert.equal(chartCurrent(cards[0]).textContent, '70%');
  assert.ok(leafTexts(cards[0]).includes('ピーク: 70%'), `CPU ピーク: ${leafTexts(cards[0]).join('|')}`);
  assert.ok(leafTexts(cards[0]).includes('平均: 50%'), `CPU 平均: ${leafTexts(cards[0]).join('|')}`);
  assert.ok(leafTexts(cards[0]).includes('サンプル: 5 / 5 点'), 'サンプル表示は maxPoints 以下');
  assert.equal(chartCurrent(cards[1]).textContent, '75%');
  assert.ok(hasClass(chartCurrent(cards[1]), 'is-warn'), 'メモリ 75% は境界で is-warn');
  assert.ok(leafTexts(cards[1]).includes('ピーク: 75%'));
  assert.ok(leafTexts(cards[1]).includes('平均: 55%'));
  assert.ok(leafTexts(cards[1]).includes('サンプル: 5 / 5 点'));

  // 左端重畳なし: CPU 折れ線の x 座標は 5 スロットとも相異なり左端 38 から始まる
  const cpuLines = chartPaths(el.systemCharts, 'chart-line-cpu');
  assert.equal(cpuLines.length, 1, '最新 5 点の連続区間は折れ線 1 本');
  const xs = [...cpuLines[0].getAttribute('d').matchAll(/[ML] ([0-9.]+),/g)].map((m) => Number(m[1]));
  assert.deepEqual(xs, [38, 131, 224, 317, 410], `x 座標が重畳していない: ${xs.join(',')}`);
  assert.equal(new Set(xs).size, xs.length, 'x 座標に重複 (左端重畳) がない');
  assertNoNaNCoords(el.systemCharts);
});

test('B-318 グラフは負値・100 超・Infinity 混在でも 0..100 クランプ/スキップし NaN/Infinity を出さない', async () => {
  const fetchImpl = async () => jsonResponse({ ok: true });
  const { app, doc } = loadApp(fetchImpl);
  const el = setupEls(app, doc);
  const points = [
    { at: '2026-12-19T11:55:00.000Z', cpuPercent: -20, memoryPercent: 150 },
    { at: '2026-12-19T11:56:00.000Z', cpuPercent: Infinity, memoryPercent: -Infinity },
    { at: '2026-12-19T11:57:00.000Z', cpuPercent: 120, memoryPercent: -5 },
    { at: '2026-12-19T11:58:00.000Z', cpuPercent: NaN, memoryPercent: 50 },
    { at: '2026-12-19T11:59:00.000Z', cpuPercent: 40, memoryPercent: 60 },
  ];
  app.renderSystemMetrics(makeSystemState({
    history: { maxPoints: 60, intervalMs: 5000, points },
  }).system, {});

  const cards = chartCards(el.systemCharts);
  assert.equal(cards.length, 2);
  // CPU: -20→0 / Infinity→skip / 120→100 / NaN→skip / 40
  assert.equal(chartCurrent(cards[0]).textContent, '40%');
  assert.ok(leafTexts(cards[0]).includes('ピーク: 100%'), `CPU ピーク: ${leafTexts(cards[0]).join('|')}`);
  assert.ok(leafTexts(cards[0]).includes('平均: 46.7%'), `CPU 平均: ${leafTexts(cards[0]).join('|')}`);
  assert.ok(leafTexts(cards[0]).includes('サンプル: 5 / 60 点'));
  // メモリ: 150→100 / -Infinity→skip / -5→0 / 50 / 60
  assert.equal(chartCurrent(cards[1]).textContent, '60%');
  assert.ok(leafTexts(cards[1]).includes('ピーク: 100%'));
  assert.ok(leafTexts(cards[1]).includes('平均: 52.5%'), `メモリ平均: ${leafTexts(cards[1]).join('|')}`);
  assert.ok(leafTexts(cards[1]).includes('サンプル: 5 / 60 点'));

  // クランプ端点の座標: CPU 最古ドットは 0% (cy=118)、メモリ連続区間に 100% (y=12) を含む
  const cpuDots = chartCircles(el.systemCharts, 'chart-dot-cpu')
    .slice()
    .sort((a, b) => Number(a.getAttribute('cx')) - Number(b.getAttribute('cx')));
  assert.equal(cpuDots.length, 3, 'CPU 有効点 3 件は孤立ドットになる');
  assert.equal(cpuDots[0].getAttribute('cy'), '118', '負値は 0% へクランプ');
  const memLines = chartPaths(el.systemCharts, 'chart-line-mem');
  assert.equal(memLines.length, 1, 'メモリ末尾の連続区間は折れ線になる');
  const memDots = chartCircles(el.systemCharts, 'chart-dot-mem');
  assert.ok(
    memDots.some((d) => d.getAttribute('cy') === '12'),
    '100% 超は 100% へクランプ (孤立ドットの y=12)',
  );
  assertNoNaNCoords(el.systemCharts);
});
