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

function makeDocument() {
  const doc = {
    readyState: 'loading',
    activeElement: null,
    _listeners: {},
    addEventListener(type, fn) {
      if (!this._listeners[type]) this._listeners[type] = [];
      this._listeners[type].push(fn);
    },
    createElement(tag) {
      return new StubEl(tag, doc);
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
  '  loadOverviewEvents: loadOverviewEvents,',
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

function loadApp(fetchImpl) {
  const doc = makeDocument();
  const sandbox = {
    console,
    document: doc,
    fetch: fetchImpl,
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
  'lastUpdated', 'btnRefresh', 'authBanner', 'ownerBanner', 'summaryBanner',
  'bannerText', 'bannerTop', 'overviewCards', 'overviewErrors', 'overviewEvents',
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
