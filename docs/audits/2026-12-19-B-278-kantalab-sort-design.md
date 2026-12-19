# B-278 設計メモ: かんたラボ「注目と意見」並べ替え（更新順デフォルト／プロジェクトわけ）

- 日付: 2026-12-19
- 計画書: [B-278-KANTALAB-SORT-AND-PROJECT-GROUP.md](../batches/B-278-KANTALAB-SORT-AND-PROJECT-GROUP.md)
- 対象: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub\src\mc_live_hub\web\`（KantaLab / `https://knt5.com/progress/`）
- 本書は実装担当 L1/L2 とパトロールの契約正本。ユーザー確定: その他ピルの右（右端まで広がらない自然な位置）に並べ替えボタン、デフォルト更新順、プロジェクトわけは遊びカテゴリごとにまとめる、適用範囲は注目機能カード＋意見・ツッコミの両方。

---

## 1. 現行コード確認（接続点）

- `index.html`: `<section class="controls-bar">` 内に `#playTabs`（遊びカテゴリ pills）と `#viewTabs`（表示モード tabs）が並ぶ。
- `lab.js`
  - `DEFAULT_PLAY_CATEGORIES`（`all`, `combat`, `economy`, `gacha`, `life`, `social`, `other`）、`VIEW_MODES`。
  - `state`: `activePlay: "all"`, `activeView: "unified"`, `activeKindFilter: "all"`, `features`, `opinions`, `categories` 等。
  - `applyCatalog()`: `state.categories = [{id:"all", label:"すべて"}].concat(catalog.categories)`、`state.features` 等を格納。
  - `renderControls()`: `#playTabs` と `#viewTabs` を再描画。タブ押下で state 更新→`renderControls()`＋`renderMainView()`。
  - `renderUnifiedFeed(root)`: `filterByPlay(state.features, "play")` の順で注目カードを描画し、その後 `filterByPlay(state.opinions, "category")` ＋ `activeKindFilter` で意見を絞って `.opinion-list` に描画。
  - `playLabel(id)`, `validCategory(raw)`（`VALID_CATEGORIES` = combat/economy/gacha/life/social/other）。
  - 意見オブジェクト: `category`, `created_at`, `updated_at`, `kind`, `status`, `votes_count` 等。機能: `play`, `implemented_date`（YYYY-MM-DD）等。
- `lab.css`: `.controls-bar`（flex, wrap, space-between）, `.play-tabs`/`.play-tab`, `.view-tabs`/`.view-tab`, `.feature-grid`, `.opinion-list`（flex column gap 10px） 等。`!important`・gradient・`box-shadow` は禁止（テスト固定）。

---

## 2. 確定仕様

### 2.1 配置・見た目
- `.controls-bar` を次の 2 ブロック構成へ変更:
```html
<section class="controls-bar" aria-label="遊びカテゴリと表示切替">
  <div class="controls-primary">
    <div class="play-tabs" id="playTabs" role="tablist" aria-label="遊びで絞り込む"></div>
    <div class="sort-tabs" id="sortTabs" role="group" aria-label="注目と意見の並べ替え" hidden></div>
  </div>
  <div class="view-tabs" id="viewTabs" role="tablist" aria-label="表示モード"></div>
</section>
```
- `.controls-primary`: `display:flex; flex-wrap:wrap; align-items:center; gap:8px 12px; min-width:0;`。`#playTabs` の末尾「その他」ピルの**右に 8〜16px 程度の間隔**で `.sort-tabs` が続き、右端の `#viewTabs` やページ右端までは伸びない（`flex:0 1 auto` の左寄せクラスタ）。`#viewTabs` は従来どおり右寄せ（既存 `justify-content: space-between` を維持）。
- `.sort-tabs`: 白地＋ヘアラインの小さなセグメント型コントロール（`display:inline-flex; align-items:center; gap:2px; padding:3px; background:var(--color-pure-white); border:var(--hairline); border-radius:var(--radius-buttons); flex:0 0 auto;`）。`[hidden]` は非表示（`.sort-tabs[hidden] { display:none; }`）。
  - 先頭に小さなラベル `<span class="sort-label" aria-hidden="true">並び</span>`（11px・graphite・font-weight 600 程度）。
  - ボタン `.sort-tab`: `appearance:none; background:transparent; border:0; border-radius:6px; padding:5px 10px; font-size:13px; font-weight:500; line-height:1.4; white-space:nowrap; color:var(--color-graphite); cursor:pointer;`。hover で `color:var(--color-ink-black);`。`.sort-tab.is-active` は `background:var(--color-sky-tint); color:var(--color-notion-blue); font-weight:600;`（既存 `.view-tab.is-active` と統一）。
  - 文言は `更新順`・`プロジェクトわけ`。`aria-pressed="true|false"` を付与。
- モバイル（既存メディアクエリ）: `.controls-primary` は折り返し自然に。`並び` ラベルは維持でよいが狭幅で邪魔なら `.sort-label { display:none; }` 可（ボタン文言は維持）。横溢れ 0 を維持。
- 既存の `test_frontend_routes.py` 禁止・必須マーカーを壊さない。`lab.css` に `!important`・`-gradient(`・`box-shadow` を入れない。

### 2.2 表示条件・状態
- `const SORT_MODES = [{ id: "updated", label: "更新順" }, { id: "project", label: "プロジェクトわけ" }];`
- `state.activeSort: "updated"`（初期値・**デフォルト更新順**、localStorage 等の永続化はしない）。
- `renderControls()` で `#sortTabs` を描画:
  - `const showSort = state.activeView === "unified"; sortTabs.hidden = !showSort;`
  - 表示時: `sort-label` ＋ `SORT_MODES` の各ボタン（`.sort-tab`、active 時 `.is-active`、`aria-pressed`、`dataset.sortMode`）。
  - クリック時: `state.activeSort = mode.id; state.openInlineKey = null; state.pendingRenderAfterInline = false; renderControls(); renderMainView();`
  - 既存の `renderControls()` 呼び出し箇所（カテゴリタブ、ビュータブ、リアクション更新、ライブ更新等）で自動反映されること。ビューを `unified` 以外にすると `hidden=true`、戻すと選択中ソートで再表示。

### 2.3 更新順（`activeSort === "updated"`）
- 注目機能カード: `implemented_date` 降順（`"2026-12-19"` 形式の文字列比較で可）。同値は元配列順（安定）。未設定は最後。
- 意見・ツッコミ: 更新日時降順。`Date.parse(o.updated_at || o.created_at || "") || 0` を比較し、同値は `created_at` 降順→元配列順。
- カテゴリピル絞り込み（`activePlay`）・意見の種類チップ（`activeKindFilter`）は従来どおり先に適用し、その結果を並べ替える。
- グループ見出しは出さない（従来レイアウトと同じ 1 グリッド／1 リスト）。

### 2.4 プロジェクトわけ（`activeSort === "project"`）
- グループ基準: 注目カードは `feat.play`、意見は `op.category`（`VALID_CATEGORIES` 外は `other` 扱い）。
- グループ順: `state.categories`（`all` を除く）の並び順（通常: `combat` → `economy` → `gacha` → `life` → `social` → `other`）。カテゴリ未取得時は `DEFAULT_PLAY_CATEGORIES` の同順。非空グループのみ表示。ラベルは `playLabel(id)`（カテゴリ見出しに使用）。
- グループ内の並び: **更新順と同じ**（注目カードは実装日降順、意見は更新日時降順）。
- 見出し: `activePlay === "all"` のときだけ各グループ先頭に表示。
  - 注目: `<div class="feature-group-head"><h3>戦闘・レイド</h3><span class="pill">14件</span></div>`（h3 は `textContent`、件数はグループ内件数）。
  - 意見: `<div class="opinion-group-head"><h3>お店・お金</h3><span class="pill">3件</span></div>`。
  - `activePlay !== "all"` のときは 1 カテゴリに絞られているためグループ見出しを出さず、従来レイアウトで更新順表示。
- 意見の種類チップ（`activeKindFilter`）適用後の件数でグループ化・件数表示。0 件時の既存空状態はそのまま。
- 実装の構造例:
  - `sortFeaturesUpdated(list)` / `sortOpinionsUpdated(list)`（元インデックス保持の安定ソート）
  - `groupByCategory(items, keyName)` → `[{ id, label, items }]`
  - `renderUnifiedFeed`: `featureGroups = state.activeSort === "project" ? groupByCategory(filteredFeatures, "play").map(g => ({ ...g, items: sortFeaturesUpdated(g.items) })) : [{ id: null, label: null, items: sortFeaturesUpdated(filteredFeatures) }]`。同様に `opinionGroups`。
  - 既存のカード生成処理（`bodyChildren`, リアクション、`feature-card-cta-row` 等）は関数化（例: `buildFeatureCard(feat)`）して各グループで同じものを描画し、挙動・クラス名・dataset を完全維持。
  - コンテナ: 注目は `.feature-groups` 内に `.feature-group`（必要時 head ＋ `.feature-grid`）。意見は `.opinion-groups` 内に `.opinion-group`（必要時 head ＋ `.opinion-list`）。単一グループ時も同じ wrapper で可（余分な余白が出ないよう CSS 調整）。

### 2.5 追加 CSS（グループ見出し）
```css
.feature-groups,
.opinion-groups {
  display: flex;
  flex-direction: column;
  gap: 28px;
}
.feature-group-head,
.opinion-group-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 0 0 12px;
}
.feature-group-head h3,
.opinion-group-head h3 {
  margin: 0;
  font-size: 18px;
  font-weight: var(--font-weight-bold);
  letter-spacing: -0.02em;
  color: var(--color-ink-black);
}
```
- 既存の `.feature-grid` / `.opinion-list` はそのまま。単一グループ（更新順）時に従来との余分な余白差が出ないよう、`.feature-groups`/`.opinion-groups` の gap はグループ間のみに効く。`.feature-group-head .pill` は既存 pill スタイル。
- モバイルで見出し・ピルが折り返しても横溢れしないこと。

### 2.6 変更禁止・注意
- **他レーンが同一ファイルを同時編集している**（`lab.js` は 2026-12-19 12:04 時点で他変更あり）。必ず `edit` ツールで該当箇所のみ最小差分にし、ファイル全体を `write` で上書きしない。編集直前に現物を再読し、対象文字列が現物と一致することを確認する。
- 変更対象は `index.html`・`lab.js`・`lab.css` の 3 ファイルのみ。`collector.py`/`ai_search.py`/`tests/*`/`anim-*.js`/`three.module.js` 等には触らない。
- バックエンド API・データ形式・既存機能（絞り込み、ドロワー、リアクション、SSE 更新、AI 検索、アニメーション一覧）を変更しない。
- 追加テストファイルは作らない（既存 pytest と実ブラウザ E2E で検証）。`tests/test_frontend_routes.py` の既存マーカー・禁止語は維持。

---

## 3. 検証計画

- 既存 pytest: `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider tests/test_frontend_routes.py` を最低限、可能なら `tests/` 全件（他レーンが同時編集中のため失敗が自分の変更由来かを切り分けて記録）。
- Chrome headless CDP E2E（新規スクリプト `%LOCALAPPDATA%\Temp\opencode\b278-kantalab-sort-e2e.mjs`、公開 `https://knt5.com/progress/` とローカル `http://127.0.0.1:8002/progress/`）:
  - 初期表示: `#sortTabs` が見える、`更新順` が `.is-active`＋`aria-pressed="true"`、`プロジェクトわけ` は false。注目カードの `実装 YYYY-MM-DD` が降順。意見カード順が API の `updated_at` 降順と一致。
  - レイアウト: 「その他」ピルの右に `.sort-tabs` があり、右端の `#viewTabs` まで伸びていない（バウンディングボックス実測）。モバイル 390px で横溢れ 0。
  - `プロジェクトわけ` クリック: グループ見出しがカテゴリ順で非空のみ、件数一致、各カードのカテゴリが親見出しと一致、グループ内日付降順。意見側も同様。
  - カテゴリピル（例: `生活・便利`）選択時: 該当カード／意見のみ、グループ見出しの重複なし、`プロジェクトわけ` 状態維持。`すべて` に戻すと全グループ再表示。
  - `更新順` に戻す: グループ見出しが消え、降順に戻る。
  - ビュー切替（`コマンド一覧`）: `#sortTabs` 非表示。`注目と意見` に戻すと表示・選択状態維持。
  - コンソールエラー0・HTTP>=400 0・画像/リンクエラーなし。
- 証跡: `docs/audits/2026-12-19-B-278-evidence-shots/` に Desktop 1440×900 / Mobile 390×844 のスクリーンショット（更新順デフォルト、プロジェクトわけ注目、プロジェクトわけ意見、カテゴリ絞り込み、ビュー切替時非表示、モバイル）と `report.json`。
- 独立パトロール 4 体（Ember×3＋Savant×1）: JS ロジック正しさ／配置・レスポンシブ・既存機能非回帰／公開安全・テスト制約／総合回帰。
- 独立 Visual QA（agy gemini-4-neon）: スクリーンショット目視で P0/P1=0。
