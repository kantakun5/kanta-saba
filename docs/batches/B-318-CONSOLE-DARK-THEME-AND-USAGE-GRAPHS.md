# B-318: Web 運営コンソール ブラック基調ダークテーマ＆CPU・メモリ使用率グラフ化

- **状態**: `CLOSED PASS`（検証・Visual QA・独立パトロール記録: [2026-12-21-B-318-verification.md](../audits/2026-12-21-B-318-verification.md)）
- **作成日**: 2026-12-21
- **作業ブランチ / worktree**: `feat/b318-console-dark-graphs` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\b318-console-dark-graphs`
- **レーン ID**: `ses_d73665bddffeP0LJEzmlILecty`
- **担当モジュール**: `distribution/server-console`（`lib/system-metrics.mjs`, `web/index.html`, `web/style.css`, `web/app.js`, `test/system-metrics.test.mjs`, `test/ui-guard.test.mjs`, `test/web-behavior.test.mjs`）、`docs`（本計画書・検証記録・Visual QA 記録・`docs/ops/SERVER-CONSOLE.md`。作業ブランチ上では `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 非編集）
- **関連**: [B-282](B-282-SERVER-ADMIN-CONSOLE.md) / [B-293](B-293-CONSOLE-SYSTEM-METRICS.md) / [B-299](B-299-CONSOLE-METRICS-UI-SIMPLIFY.md) / [B-315](B-315-CONSOLE-TARGETS-AND-AUTOSTART.md) / [SERVER-CONSOLE.md](../ops/SERVER-CONSOLE.md)

---

## 1. ゴール / 非ゴール

### ユーザー確定仕様（2026-12-21 質問ツール回答）
1. **ブラック基調の扱い**: **ブラック既定＋ライト切替**。既定をブラック〜ダークチャコール基調の落ち着いた非ネオン UI とし、ヘッダーのテーマ切替ボタンでライト表示へも切替可能（`localStorage` 永続化）。
2. **グラフの履歴幅**: **直近 5 分・60 点**（既存 5 秒間隔サンプリング × 60 点 = 300 秒）。サーバー側リングバッファで履歴を保持し、ブラウザを開いた直後から過去推移を描画する。
3. **グラフのレイアウト**: **CPU・メモリ個別 2 枚並べ**。概要タブのシステムメトリクス領域上部に CPU 使用率グラフ・メモリ使用率グラフを 2 列（狭幅 1 列）で配置し、現在値・ピーク値・平均値・サンプル点数を併記する。
4. **非管理者（UAC 不要）制約**: 出先からの依頼のため UAC 昇格が必要な操作（Windows Firewall 規則追加等）は一切実施しない。

### ゴール
1. **サーバー側履歴リングバッファ（`lib/system-metrics.mjs`）**:
   - `createSystemMetrics` に `maxHistoryPoints` オプション（既定 `60`、整数 `1..360` クランプ）を追加。
   - 正常サンプル（`stale: false`）確定時に `{ at: sampledAt, cpuPercent, memoryPercent }` をリングバッファへ追加（上限超過時は先頭破棄）。
   - `stale: true`（更新失敗の前回値コピー）時は履歴へ重複追加せず、既存履歴の浅い複製をスナップショットへ付与。
   - スナップショットへ後方互換の純増フィールド `history: { maxPoints, intervalMs, points }` を追加（外部ミューテーション耐性あり）。`invalidate()` で履歴もリセット。
2. **ブラック既定＋ライト切替テーマ（`web/index.html`, `web/style.css`, `web/app.js`）**:
   - `<html lang="ja" data-theme="dark">` を既定にし、初期ロード時の白フラッシュを防止。
   - ハードコード色を CSS カスタムプロパティへ完全整理し、ダーク（既定・純黒〜チャコール `#0b0c0e` / `#14171c` / `#1a1e26`・非ネオン）とライト（`:root[data-theme="light"]`、従来の白系パレット）の全タブ・ログ・バッジ・入力・ダイアログ・`<progress>`・グラフで高コントラスト（WCAG AA 準拠）を確保。
   - ヘッダーに `#btn-theme` ボタンを追加し、`localStorage` キー `fuguConsoleTheme`（`'dark' | 'light'`、失敗時は既定 `'dark'` へフォールバック）と `aria-pressed` / ライブアナウンスを連動。
3. **CPU・メモリ使用率グラフ UI（`web/index.html`, `web/style.css`, `web/app.js`）**:
   - 概要タブのシステムメトリクスセクション上部へ `#system-charts`（`.charts-grid`、2 列・`<=900px` で 1 列）を配置。
   - CPU 使用率（左）とメモリ使用率（右）の折れ線＋薄塗りエリア SVG グラフを `document.createElementNS("http://www.w3.org/2000/svg", ...)` のみで描画（CSP 完全準拠・`innerHTML` / `.style` / `setAttribute('style', ...)` 禁止維持）。
   - 右詰め 60 スロット時間軸（最新値が右端、左端「5分前」／右端に最新時刻）、Y 軸グリッド（`0% / 25% / 50% / 75% / 100%`）、現在値（75%↑注意・90%↑高負荷の色分け）・ピーク値・平均値・点数表示、最新点ハイライトドット、0 点時プレースホルダー、欠損 `null` 点の安全なスキップ（`NaN` 座標出力ゼロ）。
   - `sys.history` 未提供の旧スナップショット入力でも安全にフォールバック動作する。
4. **テスト・UI ガード・実機スクリーンショット Visual QA**:
   - `test/system-metrics.test.mjs`、`test/ui-guard.test.mjs`、`test/web-behavior.test.mjs` を更新・拡充し、全 Node テスト 2 回連続 PASS。
   - 実機 `slot-2`（または一時コンソール）起動下で Chrome headless によりダーク（1440px / 800px / ログタブ）・ライト（1440px）の実データグラフ描画スクリーンショット（トークン非露出）を撮影し目視 Visual QA 合格。
   - 独立パトロール 4 体（`muse-ember-1.1#max` × 3 ＋ `subq-savant-1.4-free#max` × 1）全員 PASS（`P0=0 / P1=0`）。

### 非ゴール
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`stage-prod-26.2.ps1`・実 `Desktop\26.2 beta` への直接変更。
- UAC 昇格を要する作業（ファイアウォール規則追加等）。
- 外部チャートライブラリ・CDN の導入（Node.js ゼロ依存・CSP `default-src 'self'` を維持）。
- GPU 使用率・VRAM・メモリ帯域など B-293 で対象外としたメトリクスの追加。

---

## 2. ロックした判断

| 項目 | ロック内容 |
|---|---|
| 既定テーマ | `data-theme="dark"`（ブラック基調・非ネオン）。ヘッダー `#btn-theme` で `light` へ切替可、`localStorage`（`fuguConsoleTheme`）保存 |
| 履歴仕様 | サーバー側 `system-metrics.mjs` リングバッファ最大 60 点（5 秒 × 60 = 直近 5 分）、`stale: true` では追加しない、`invalidate()` で空化 |
| スナップショット契約 | `system.history = { maxPoints, intervalMs, points: [{ at, cpuPercent, memoryPercent }] }`（純増・後方互換） |
| グラフ描画方式 | 純 SVG（`createElementNS` のみ・`<linearGradient>` URL 参照やインライン `style` 不使用・CSS 変数でダーク/ライト連動・右詰め時間軸） |
| セキュリティ・UI ガード | `SECURITY_HEADERS`（CSP）不変、`app.js` 禁止 API ゼロ、`index.html` インライン script/style ゼロ、`style.css` `@import`/`url(` ゼロ、`ui-guard.test.mjs` の固定 ID 集合へ `#btn-theme` / `#system-charts` を明示登録 |

---

## 3. 手順 / レーン分割

1. **並列実装（`opencode-go/muse-ember-1.1#max` × 2 レーン・ファイル完全非重複）**:
   - **Lane A**: `distribution/server-console/lib/system-metrics.mjs`, `distribution/server-console/test/system-metrics.test.mjs`
   - **Lane B**: `distribution/server-console/web/{index.html,style.css,app.js}`, `distribution/server-console/test/{ui-guard,web-behavior}.test.mjs`, `docs/ops/SERVER-CONSOLE.md`
2. **単体テスト＆実機ブラウザ Visual QA**:
   - `node --check` 全件、`cd distribution/server-console && FUGU_COORD_REAL_STATUS_TEST=1 node --test` 2 回連続 PASS。
   - 検証用コンソール起動＋複数サンプル取得後にダーク（1440px / 800px / ログタブ）・ライト（1440px）を撮影（トークン非露出確認）し、画像目視 Visual QA。
3. **独立パトロール 4 体（新規セッション・Read-Only）**:
   - `muse-ember-1.1#max` × 3（バックエンド履歴 / フロントエンド JS・SVG・CSP・テスト / CSS ダーク&ライト配色・レスポンシブ・保護対象）＋ `subq-savant-1.4-free#max` × 1（クロスレビュー＆テスト実行 GO/NO-GO）。
4. **仕上げ＆`main` 統合**:
   - 計画書 `CLOSED PASS` 化、検証記録 `docs/audits/2026-12-21-B-318-verification.md` 作成 → `merge` リース＆`check-main-clean` で `main` 統合 → `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新 → `lane-done`・worktree 片付け。

---

## 4. 完了条件

- [x] `system-metrics.mjs` に 60 点リングバッファ（`history: { maxPoints, intervalMs, points }`）が実装され、`stale` 非追加・`invalidate` リセット・クローン安全性がテストで検証済み。
- [x] 初期表示がブラック基調（`data-theme="dark"`）、ヘッダー `#btn-theme` でライト切替・`localStorage` 永続化が動作し、全タブで視認性・コントラストが確保されている。
- [x] 概要タブに CPU 使用率・メモリ使用率の 2 枚並べ折れ線＋塗りつぶし SVG グラフが表示され、現在値・ピーク値・平均値・時間軸・欠損安全・狭幅 1 列化が動作する。
- [x] `ui-guard.test.mjs` を含む全単体テストが 2 回連続 PASS し、CSP / 禁止 API / 保護対象への違反がゼロ。
- [x] 実機ブラウザ撮影スクリーンショット（ダーク 1440px・800px・ログ、ライト 1440px、トークン非写り）の目視 Visual QA が PASS。
- [x] 独立パトロール 4 体全員 PASS（`P0=0 / P1=0`）。
