import assert from 'node:assert/strict';
import fs from 'node:fs';
import { spawnSync } from 'node:child_process';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const appJsPath = fileURLToPath(new URL('../web/app.js', import.meta.url));
const indexHtmlPath = fileURLToPath(new URL('../web/index.html', import.meta.url));
const styleCssPath = fileURLToPath(new URL('../web/style.css', import.meta.url));

test('app.js に危険な描画 API が無い', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  for (const needle of [
    'innerHTML',
    'outerHTML',
    'insertAdjacentHTML',
    'document.write',
    'eval(',
    'new Function',
    '.style',
  ]) {
    assert.ok(!source.includes(needle), `app.js に ${needle} が含まれています`);
  }
  assert.ok(
    !/setAttribute\s*\(\s*['"]style['"]/.test(source),
    "app.js に setAttribute('style', ...) が含まれています",
  );
});

test('index.html にインライン script / on* 属性 / 外部参照が無い', () => {
  const html = fs.readFileSync(indexHtmlPath, 'utf8');
  const scriptTags = html.match(/<script\b[^>]*>/gi) || [];
  for (const tag of scriptTags) {
    assert.ok(/\bsrc\s*=/i.test(tag), `インライン script があります: ${tag}`);
  }
  assert.ok(!/<style\b/i.test(html), 'インライン style タグがあります');
  assert.ok(!/\son[a-z]+\s*=/i.test(html), 'on* 属性があります');
  assert.ok(!/\sstyle\s*=/i.test(html), 'style= 属性があります');
  assert.ok(!/https?:\/\//i.test(html), '外部 http(s) 参照があります');
});

test('app.js が参照する ID が index.html に存在する', () => {
  const html = fs.readFileSync(indexHtmlPath, 'utf8');
  const source = fs.readFileSync(appJsPath, 'utf8');
  const htmlIds = new Set([...html.matchAll(/\bid="([^"]+)"/g)].map((m) => m[1]));
  const refs = [...source.matchAll(/byId\("([^"]+)"\)/g)].map((m) => m[1]);
  assert.ok(refs.length > 0, 'byId 参照が見つかりません');
  for (const id of refs) {
    assert.ok(htmlIds.has(id), `index.html に ID ${id} がありません`);
  }
});

// 期待 ID 集合（固定）: 既存の主要な byId 参照 46 件＋新規 2 件
// （system-metrics / system-metrics-title）＋ B-318 の 2 件
// （btn-theme / system-charts）を含む index.html の全 ID 60 件。
// タブボタン tabbtn-* とタブパネル tab-* も含め、欠落・未知 ID を検出する。
const EXPECTED_HTML_IDS = [
  'meta-target', 'server-badge', 'player-count', 'meta-version', 'sse-dot', 'sse-text',
  'last-updated', 'btn-theme', 'btn-refresh', 'auth-banner', 'owner-banner', 'summary-banner',
  'banner-text', 'banner-top', 'tabbtn-overview', 'tabbtn-logs', 'tabbtn-errors',
  'tabbtn-actions', 'tabbtn-audit', 'tab-overview', 'overview-cards',
  'system-metrics-title', 'system-charts', 'system-metrics', 'overview-errors', 'overview-events',
  'tab-logs', 'log-source', 'log-search', 'log-errors-only', 'log-follow',
  'btn-log-refresh', 'log-pending', 'log-count', 'log-list', 'error-panel',
  'error-panel-body', 'btn-panel-close', 'tab-errors', 'btn-errors-refresh',
  'errors-count', 'error-list', 'error-detail', 'error-detail-title',
  'btn-detail-close', 'error-detail-body', 'tab-actions', 'btn-actions-refresh',
  'action-list', 'tab-audit', 'btn-audit-refresh', 'audit-list', 'live-region',
  'live-alert', 'dialog-overlay', 'dialog-title', 'dialog-body', 'dialog-result',
  'dialog-cancel', 'dialog-execute',
];

// app.js が byId("...") リテラルで参照する ID の固定集合。
// 既存 46 件＋新規 system-metrics の 47 件＋ B-318 の btn-theme / system-charts の
// 49 件（system-metrics-title は aria-labelledby 専用のため byId 参照には含まれない）。
const EXPECTED_LITERAL_BY_ID_REFS = [
  'meta-target', 'meta-version', 'server-badge', 'player-count', 'sse-dot', 'sse-text',
  'last-updated', 'btn-theme', 'btn-refresh', 'auth-banner', 'owner-banner', 'summary-banner',
  'banner-text', 'banner-top', 'overview-cards', 'system-charts', 'system-metrics', 'overview-errors',
  'overview-events', 'log-source', 'log-search', 'log-errors-only', 'log-follow',
  'btn-log-refresh', 'log-pending', 'log-count', 'log-list', 'error-panel',
  'error-panel-body', 'btn-panel-close', 'btn-errors-refresh', 'errors-count',
  'error-list', 'error-detail', 'error-detail-body', 'error-detail-title',
  'btn-detail-close', 'btn-actions-refresh', 'action-list', 'btn-audit-refresh',
  'audit-list', 'live-region', 'live-alert', 'dialog-overlay', 'dialog-title',
  'dialog-body', 'dialog-result', 'dialog-cancel', 'dialog-execute',
];

test('index.html の ID 集合と app.js の byId リテラル参照が期待集合と完全一致する', () => {
  const html = fs.readFileSync(indexHtmlPath, 'utf8');
  const source = fs.readFileSync(appJsPath, 'utf8');
  const htmlIds = [...html.matchAll(/\bid="([^"]+)"/g)].map((m) => m[1]);
  assert.equal(new Set(htmlIds).size, htmlIds.length, 'index.html に重複 ID があります');
  assert.deepEqual(
    [...htmlIds].sort(),
    [...EXPECTED_HTML_IDS].sort(),
    'index.html の ID 集合が期待値と一致しません（欠落・未知 ID があります）',
  );
  const refs = [...source.matchAll(/byId\("([^"]+)"\)/g)].map((m) => m[1]);
  assert.deepEqual(
    [...new Set(refs)].sort(),
    [...EXPECTED_LITERAL_BY_ID_REFS].sort(),
    'app.js の byId リテラル参照集合が期待値と一致しません（欠落・未知 ID があります）',
  );
  const htmlIdSet = new Set(htmlIds);
  for (const id of refs) {
    assert.ok(htmlIdSet.has(id), `index.html に ID ${id} がありません`);
  }
  assert.ok(EXPECTED_HTML_IDS.includes('system-metrics'));
  assert.ok(EXPECTED_HTML_IDS.includes('system-metrics-title'));
  assert.equal(EXPECTED_LITERAL_BY_ID_REFS.length, 49);
  assert.equal(EXPECTED_HTML_IDS.length, 60);
});

test('style.css に @import / url( が無い', () => {
  const css = fs.readFileSync(styleCssPath, 'utf8');
  assert.ok(!css.includes('@import'), '@import があります');
  assert.ok(!css.includes('url('), 'url( があります');
});

test('重要イベントは最新 10 件を表示する (slice(-10))', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  assert.ok(source.includes('recs.slice(-10)'), 'recs.slice(-10) がありません');
  assert.ok(!source.includes('recs.slice(0, 10)'), '最古側の slice(0, 10) が残っています');
});

test('renderLogRow が dataset.fingerprint を設定する', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  assert.ok(
    source.includes('row.dataset.fingerprint = String(rec.fingerprint)'),
    'row.dataset.fingerprint の設定がありません',
  );
  const css = fs.readFileSync(styleCssPath, 'utf8');
  assert.ok(css.includes('.log-row.row-selected'), '選択行ハイライトの CSS がありません');
});

test('.action-card のスタイルがある', () => {
  const css = fs.readFileSync(styleCssPath, 'utf8');
  assert.ok(css.includes('.action-card'), '.action-card の定義がありません');
});

test('確認ダイアログにフォーカストラップがある', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  assert.ok(source.includes('handleDialogKeydown'), 'handleDialogKeydown がありません');
  assert.ok(source.includes('"Tab"'), 'Tab キー処理がありません');
  assert.ok(source.includes('"Escape"'), 'Escape キー処理がありません');
  assert.ok(source.includes('dialogFocusableElements'), 'dialogFocusableElements がありません');
});

test('失敗後の再試行はトークンを再利用せず prepare からやり直す', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  assert.ok(source.includes('retryFromPrepare'), 'retryFromPrepare がありません');
  assert.ok(source.includes('dialogState.token = null'), '消費済みトークンのクリアがありません');
  assert.ok(source.includes('startActionFlow(retryActionId)'), 'prepare からの再試行がありません');
});

test('app.js の構文チェックが通る', () => {
  const result = spawnSync(process.execPath, ['--check', appJsPath], {
    encoding: 'utf8',
  });
  assert.equal(result.status, 0, result.stderr || result.stdout || 'syntax check failed');
});

function cssBlock(css, selector) {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const m = css.match(new RegExp(`${escaped}\\s*\\{([^}]*)\\}`));
  return m ? m[1] : '';
}

test('「新規」バッジは badge-new で badge-error ではない (レベル色は維持)', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  const css = fs.readFileSync(styleCssPath, 'utf8');
  assert.ok(!source.includes('"badge badge-error", "新規"'), '新規が badge-error のままです');
  const newCount = (source.match(/"badge badge-new", "新規"/g) || []).length;
  assert.ok(newCount >= 3, `新規の badge-new が 3 か所 (概要/詳細/カード) ありません: ${newCount}`);
  const block = cssBlock(css, '.badge-new');
  assert.ok(block.includes('background: var(--badge-new-bg)'), '.badge-new の背景がありません');
  assert.ok(block.includes('color: var(--badge-new-ink)'), '.badge-new の文字色がありません');
  assert.ok(block.includes('border: 1px solid var(--badge-new-border)'), '.badge-new の枠線がありません');
  // ライトテーマでは従来色を CSS カスタムプロパティで完全再現する（B-318）
  assert.ok(css.includes('--badge-new-bg: #e8f0fa'), '.badge-new ライト背景 #e8f0fa がありません');
  assert.ok(css.includes('--badge-new-ink: #0b4f8a'), '.badge-new ライト文字色 #0b4f8a がありません');
  assert.ok(css.includes('--badge-new-border: #b9d3ee'), '.badge-new ライト枠線 #b9d3ee がありません');
  assert.ok(cssBlock(css, '.badge-error').includes('background: var(--error-solid)'), 'ERROR バッジ色が変わっています');
  assert.ok(cssBlock(css, '.badge-warn').includes('background: var(--warn-solid)'), 'WARN バッジ色が変わっています');
  assert.ok(cssBlock(css, '.badge-info').includes('background: var(--badge-info-bg)'), 'INFO バッジ色が変わっています');
  assert.ok(css.includes('--badge-info-bg: #e9e7e4'), 'INFO バッジ ライト背景 #e9e7e4 がありません');
});

test('severity バッジは critical のときだけ重大を出し error/warn は出さない', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  assert.ok(source.includes('"critical"'), 'critical 判定がありません');
  assert.ok(!source.includes('"badge badge-error", "エラー"'), 'severity=error のバッジが残っています');
  assert.ok(!source.includes('"badge badge-warn", "警告"'), 'severity=warn のバッジが残っています');
  const guards = (source.match(/if \(severityBadgeNode\)/g) || []).length;
  assert.equal(guards, 2, '詳細パネルとエラーカードの両方で severityBadge の null をガードする');
});

test('エラー詳細の見出しは「エラー詳細」固定で本文タイトルと重複しない', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  assert.ok(
    source.includes('el.errorDetailTitle.textContent = "エラー詳細"'),
    '詳細カード見出しが固定文言ではありません',
  );
  assert.ok(
    !/errorDetailTitle\.textContent\s*=\s*textOr/.test(source),
    '詳細カード見出しへエラータイトルを入れています (本文と重複)',
  );
  assert.ok(
    source.includes('createEl("h3", "detail-title", titleText)'),
    '本文側のタイトル表示がありません',
  );
});

test('危険アクションは btn-danger を付け、disabled でも赤系を維持する', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  const css = fs.readFileSync(styleCssPath, 'utf8');
  assert.ok(source.includes('toLowerCase() === "danger"'), 'danger 判定がありません');
  assert.ok(source.includes('"btn btn-danger"'), 'btn-danger の付与がありません');
  assert.ok(cssBlock(css, '.btn-danger').includes('background: var(--error-solid)'), '.btn-danger が赤ではありません');
  const disabledIdx = css.indexOf('.btn-danger[disabled]');
  assert.ok(disabledIdx >= 0, 'disabled 用の .btn-danger ルールがありません');
  const disabledBlock = css.slice(disabledIdx, css.indexOf('}', disabledIdx));
  assert.ok(disabledBlock.includes('background: var(--error-solid)'), 'disabled でも赤系が維持されていません');
});

test('システムメトリクス section と新規 ID が index.html にあり app.js が参照する', () => {
  const html = fs.readFileSync(indexHtmlPath, 'utf8');
  const source = fs.readFileSync(appJsPath, 'utf8');
  assert.ok(html.includes('<section aria-labelledby="system-metrics-title">'), 'system-metrics section がありません');
  assert.ok(html.includes('id="system-metrics-title"'), 'system-metrics-title ID がありません');
  assert.ok(html.includes('id="system-metrics"'), 'system-metrics ID がありません');
  assert.ok(html.includes('class="section-title"'), 'section-title がありません');
  assert.ok(html.includes('システムメトリクス'), 'システムメトリクス見出しがありません');
  const htmlIds = new Set([...html.matchAll(/\bid="([^"]+)"/g)].map((m) => m[1]));
  assert.ok(htmlIds.size >= 48, `ID 件数が 48 未満です: ${htmlIds.size}`);
  assert.ok(source.includes('byId("system-metrics")'), 'app.js が system-metrics を参照していません');
});

test('システムメトリクスは progress バーと警告クラス・未取得文言を使う', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  const css = fs.readFileSync(styleCssPath, 'utf8');
  assert.ok(source.includes('createElement("progress")'), '<progress> の生成がありません');
  assert.ok(source.includes('metric-bar'), 'metric-bar がありません');
  assert.ok(source.includes('is-warn'), 'is-warn がありません');
  assert.ok(source.includes('is-high'), 'is-high がありません');
  assert.ok(source.includes('システムメトリクスを取得中…'), '取得中文言がありません');
  assert.ok(source.includes('LibreHardwareMonitor 未起動'), 'LHM 未起動文言がありません');
  assert.ok(source.includes('温度センサーなし'), 'NO_SENSORS 文言がありません');
  assert.ok(source.includes('LHM 応答不正'), 'LHM_INVALID 文言がありません');
  assert.ok(source.includes('前回値（更新失敗）'), 'stale 注記がありません');
  assert.ok(source.includes('metric-stale-note'), 'stale 全体注記がありません');
  assert.ok(source.includes('st.mspt'), 'MSPT (st.mspt) 表示がありません');
  assert.ok(!source.includes('style='), 'style= 属性が増えています');
  for (const cls of ['.metrics-grid', '.metric-card', '.metric-row', '.metric-label', '.metric-value', '.metric-note', '.metric-stale-note', '.metric-bar', '.metric-unavailable', '.metric-cores']) {
    assert.ok(css.includes(cls), `${cls} の定義がありません`);
  }
  const warnBlock = cssBlock(css, '.metric-bar.is-warn');
  assert.ok(warnBlock.includes('accent-color'), '.metric-bar.is-warn に accent-color がありません');
  const highBlock = cssBlock(css, '.metric-bar.is-high');
  assert.ok(highBlock.includes('accent-color'), '.metric-bar.is-high に accent-color がありません');
  assert.ok(!css.includes('@import'), '@import があります');
  assert.ok(!css.includes('url('), 'url( があります');
});

test('B-299: CPU温度のみ・ネットワーク・TPS・ログカードの表示文字列がある', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  assert.ok(source.includes('CPU温度'), 'CPU温度 がありません');
  assert.ok(source.includes('ネットワーク・TPS'), 'ネットワーク・TPS がありません');
  assert.ok(source.includes('st.mspt'), 'st.mspt がありません');
  assert.ok(source.includes('msptRow(st.mspt)'), 'msptRow(st.mspt) がありません');
  assert.ok(source.includes('renderSystemMetrics(sys, st)'), 'renderSystemMetrics(sys, st) がありません');
  assert.ok(source.includes('makeCard("ログ")'), 'makeCard("ログ") がありません');
  assert.ok(!source.includes('TPS・ログ'), '旧 TPS・ログ カードが残っています');
  assert.ok(!source.includes('CPU パッケージ'), '旧 CPU パッケージ行が残っています');
  assert.ok(!source.includes('マザーボード'), '旧マザーボード行が残っています');
});

test('MSPT は凡例付きラベルと pre-line の改行表示を使う', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  const css = fs.readFileSync(styleCssPath, 'utf8');
  assert.ok(source.includes('MSPT (avg/min/max, ms)'), 'MSPT の凡例・単位ラベルがありません');
  assert.ok(source.includes('mspt-value'), 'mspt-value の付与がありません');
  assert.ok(source.includes('formatMsptValue'), 'MSPT の改行整形がありません');
  assert.ok(source.includes('join("\\n")'), 'MSPT を改行で連結していません');
  const block = cssBlock(css, '.mspt-value');
  assert.ok(block.includes('white-space: pre-line'), '.mspt-value に pre-line がありません');
  assert.ok(block.includes('word-break: keep-all'), '.mspt-value に keep-all がありません');
  assert.ok(block.includes('text-align: right'), '.mspt-value に右寄せがありません');
  assert.ok(block.includes('monospace'), '.mspt-value に等幅フォントがありません');
});

test('チップ/ソース/ID の語中改行を避ける CSS とソース title がある', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  const css = fs.readFileSync(styleCssPath, 'utf8');
  const meta = cssBlock(css, '.meta-chip');
  assert.ok(meta.includes('word-break: keep-all'), '.meta-chip に keep-all がありません');
  assert.ok(meta.includes('white-space: nowrap'), '.meta-chip に nowrap がありません');
  const logSource = cssBlock(css, '.log-source');
  assert.ok(logSource.includes('word-break: keep-all'), '.log-source に keep-all がありません');
  assert.ok(logSource.includes('text-overflow: ellipsis'), '.log-source に ellipsis がありません');
  assert.ok(!logSource.includes('break-all'), '.log-source に break-all が残っています');
  const kv = cssBlock(css, '.kv-value');
  assert.ok(kv.includes('word-break: keep-all'), '.kv-value に keep-all がありません');
  assert.ok(!kv.includes('break-all'), '.kv-value に break-all が残っています');
  assert.ok(source.includes('sourceNode.title = String(rec.source)'), '省略表示用の title 属性がありません');
});

test('B-315: ベータ時の「対象外（ベータ環境）」文言があり HTML ID 60 件・禁止 API 0 件を維持する', () => {
  const source = fs.readFileSync(appJsPath, 'utf8');
  const html = fs.readFileSync(indexHtmlPath, 'utf8');

  assert.ok(source.includes('対象外（ベータ環境）'), '「対象外（ベータ環境）」の表示文言がありません');
  assert.ok(source.includes('予約台帳'), '「予約台帳」の行ラベルがありません');
  assert.ok(source.includes('coordManaged'), 'meta.target.coordManaged による判定がありません');

  const htmlIds = [...html.matchAll(/\bid="([^"]+)"/g)].map((m) => m[1]);
  assert.equal(new Set(htmlIds).size, htmlIds.length, 'index.html に重複 ID があります');
  assert.equal(htmlIds.length, 60, `index.html の ID は 60 件のはずです: ${htmlIds.length}`);
  assert.equal(EXPECTED_HTML_IDS.length, 60);

  const forbidden = [
    'innerHTML',
    'outerHTML',
    'insertAdjacentHTML',
    'document.write',
    'eval(',
    'new Function',
    '.style',
  ];
  for (const needle of forbidden) {
    const count = source.split(needle).length - 1;
    assert.equal(count, 0, `app.js に禁止 API ${needle} が ${count} 件あります`);
  }
  assert.ok(
    !/setAttribute\s*\(\s*['"]style['"]/.test(source),
    "app.js に setAttribute('style', ...) があります",
  );
});

test('B-318: data-theme="dark" 既定・テーマボタン・グラフ容器・SVG 構築がある', () => {
  const html = fs.readFileSync(indexHtmlPath, 'utf8');
  const source = fs.readFileSync(appJsPath, 'utf8');
  const css = fs.readFileSync(styleCssPath, 'utf8');

  assert.ok(html.includes('<html lang="ja" data-theme="dark">'), 'data-theme="dark" の初期属性がありません');
  assert.ok(html.includes('id="btn-theme"'), 'btn-theme ボタンがありません');
  assert.ok(html.includes('aria-pressed="false"'), 'btn-theme の aria-pressed="false" がありません');
  assert.ok(html.includes('ライト表示'), 'ライト表示の初期文言がありません');
  assert.ok(html.includes('id="system-charts"'), 'system-charts 容器がありません');
  assert.ok(html.includes('class="charts-grid"'), 'charts-grid クラスがありません');
  assert.ok(html.includes('aria-label="CPU・メモリ使用率グラフ"'), 'グラフ容器の aria-label がありません');

  assert.ok(source.includes('loadStoredTheme'), 'loadStoredTheme がありません');
  assert.ok(source.includes('applyTheme'), 'applyTheme がありません');
  assert.ok(source.includes('toggleTheme'), 'toggleTheme がありません');
  assert.ok(source.includes('fuguConsoleTheme'), 'localStorage キー fuguConsoleTheme がありません');
  assert.ok(source.includes('data-theme'), 'data-theme の切り替えがありません');
  assert.ok(source.includes('renderSystemCharts'), 'renderSystemCharts がありません');
  assert.ok(
    source.includes('createElementNS("http://www.w3.org/2000/svg"'),
    'SVG は createElementNS("http://www.w3.org/2000/svg", ...) のみで構築すること',
  );

  assert.ok(css.includes(':root[data-theme="light"]'), 'ライトテーマ定義がありません');
  assert.ok(css.includes('color-scheme: dark'), 'ダーク時の color-scheme がありません');
  assert.ok(css.includes('color-scheme: light'), 'ライト時の color-scheme がありません');
  assert.ok(css.includes('--bg: #0b0c0e'), 'ダーク背景 --bg: #0b0c0e がありません');
  for (const cls of [
    '.charts-grid', '.chart-card', '.chart-head', '.chart-current',
    '.chart-stats', '.usage-chart-svg', '.chart-grid-line',
    '.chart-line-cpu', '.chart-line-mem', '.chart-area-cpu', '.chart-area-mem',
    '.chart-dot-cpu', '.chart-dot-mem', '.chart-axis-text', '.chart-empty-text',
  ]) {
    assert.ok(css.includes(cls), `${cls} の定義がありません`);
  }
  assert.ok(!css.includes('@import'), '@import があります');
  assert.ok(!css.includes('url('), 'url( があります');
});
