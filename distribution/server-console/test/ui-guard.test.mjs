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
