# B-278 検証記録: かんたラボ「注目と意見」並べ替えボタン（更新順デフォルト／プロジェクトわけ）追加

- **実施日**: 2026-12-19（JST）
- **計画書**: [B-278-KANTALAB-SORT-AND-PROJECT-GROUP.md](../batches/B-278-KANTALAB-SORT-AND-PROJECT-GROUP.md)
- **設計メモ**: [2026-12-19-B-278-kantalab-sort-design.md](2026-12-19-B-278-kantalab-sort-design.md)
- **対象**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / `https://knt5.com/progress/`、ローカル `127.0.0.1:8002`）
- **変更対象**: `src/mc_live_hub/web/index.html`、`src/mc_live_hub/web/lab.js`、`src/mc_live_hub/web/lab.css` の3ファイルのみ（バックエンド・API・DB・他ファイル未変更）
- **証跡フォルダ**: `docs/audits/2026-12-19-B-278-evidence-shots/`（PNG 13枚＋`report.json`＋`pytest.log`）
- **最終監査官（Dot）提出受付ID**: `b67513d5409fddc51e00c91d090f734ee8eface1c194ec966b5e292a6d75c84f`（計画書・設計メモ提出済み。検証時点で結果未返却）

---

## 1. 変更ファイルと最終 SHA-256（2026-12-19 12:12 JST 時点・実装完了後）

| ファイル（Platform\services\mc-live-hub 配下） | サイズ | SHA-256 |
|---|---:|---|
| `src/mc_live_hub/web/index.html` | 12,288 B | `4A961B0441BD6347DF91E2F7D548E4D68B4B00AA1448C30FD5363F3190332A27` |
| `src/mc_live_hub/web/lab.js` | 188,633 B | `ADE260BBAD4C6E8348E0837319596144751FBAA39E430475A5B68AB58E604971` |
| `src/mc_live_hub/web/lab.css` | 55,915 B | `C451AF835F8DA89AA4A54AE8E1A6123928C2CD2595400B2A1D0AAC885A7F3483` |

- 変更前スナップショット: `%LOCALAPPDATA%\Temp\opencode\b278-kantalab-sort-backup\`（`index.html.before` / `lab.js.before` / `lab.css.before`）。
- **並列編集の注意**: `mc-live-hub` は他レーンが同時に `collector.py`・`ai_search.py`・tests 等を編集中だった。本バッチの実装は上記3ファイルへの `edit` 最小差分のみで行い、他レーンの変更・他ファイルには触れていない（パトロール C がスナップショットとの差分を照合し、差分が B-278 箇所に限定され他レーン編集を保持していることを確認）。

---

## 2. 実装内容

1. **`index.html`**: `.controls-bar` 内を `.controls-primary`（`#playTabs` ＋ `hidden` 初期状態の `#sortTabs`）と右端 `#viewTabs` の2ブロックに変更。`#sortTabs` は `role="group" aria-label="注目と意見の並べ替え"`。
2. **`lab.js`**
   - `SORT_MODES`（`updated`「更新順」／`project`「プロジェクトわけ」）と `state.activeSort: "updated"`（デフォルト更新順、永続化なし）を追加。
   - `renderControls()` で `#sortTabs` を描画。`state.activeView === "unified"` のときだけ表示（他ビューでは `hidden`）。先頭に「並び」ラベル、各ボタンに `.is-active`・`aria-pressed`・`dataset.sortMode`。押下で `state.activeSort` 更新→`renderControls()`→`renderMainView()`。
   - 安定ソート／カテゴリ順グループ化ヘルパーを追加:
     - 更新順: 注目カードは `implemented_date` 降順（同値元順・未設定最後）、意見は `updated_at`（無ければ `created_at`）降順（同値 `created_at` 降順→元順）。
     - プロジェクトわけ: `play` / `category` ごとに `state.categories` のカテゴリ順（戦闘・レイド→お店・お金→ガチャ・装備→生活・便利→交流・音・画像→その他）で非空グループのみ。グループ内は更新順。カテゴリ絞り込み中はグループ見出しを出さない。
   - `renderUnifiedFeed()` を再構成し、既存カード生成を `buildFeatureCard(feat)` に抽出して注目カード（`.feature-groups > .feature-group`＋条件時 `.feature-group-head`、h3＋件数 `.pill`＋`.feature-grid`）と意見（`.opinion-groups > .opinion-group`＋条件時 `.opinion-group-head`＋`.opinion-list`）を描画。空状態・件数表示・種類チップ・リアクション・CTA・ドロワー等の既存挙動は不変。
3. **`lab.css`**: `.controls-primary`、`.sort-tabs`（`[hidden]` 含む）、`.sort-label`、`.sort-tab`（hover・active）、`.feature-groups`/`.opinion-groups`、`.feature-group-head`/`.opinion-group-head`（h3＋件数 pill）を追記。既存ルール変更なし。モバイル 640px 以下で gap/padding/文字サイズを微調整。`!important`・gradient・`box-shadow` は不使用。

---

## 3. 品質ゲート実測

### 3.1 静的検査・単体テスト（`mc-live-hub`）
- `node --check src/mc_live_hub/web/lab.js` → exit 0
- `tests/test_frontend_routes.py` → **3 passed**（2.47s）
- `tests/` 全件: `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider` → **254 passed in 48.03s**（失敗・スキップ 0。ログ: 証跡フォルダ `pytest.log`）
- 禁止スタイル確認: `lab.css` に `!important` 0件・`box-shadow` 0件・`-gradient(` 0件。`lab.js` に `innerHTML` 等の新規禁止 API なし（既存 `el()` のみ）。

### 3.2 実ブラウザ E2E（Chrome headless CDP・公開 URL `https://knt5.com/progress/`）
- スクリプト: `%LOCALAPPDATA%\Temp\opencode\b278-kantalab-sort-e2e.mjs`（Node v24 + Chrome `--headless=new`、Desktop 1440×900 / Mobile 390×844、実ボタンクリック・実 DOM/API 照合）
- 証跡: `docs/audits/2026-12-19-B-278-evidence-shots/report.json`（`startedAt=2026-12-19T03:14:20Z` / `finishedAt=2026-12-19T03:14:49Z`）＋PNG 13枚
- 結果: **pass=true / failureCount=0**
  - コンソールエラー0 / ページエラー0 / HTTP>=400 0 / リクエスト失敗0
  - **初期状態（デフォルト）**: `#sortTabs` 表示、ボタンは `更新順`（`.is-active`＋`aria-pressed="true"`）／`プロジェクトわけ`（`aria-pressed="false"`）。注目カード順が API の `implemented_date` 降順ソートと完全一致。意見カード順が API の `updated_at` 降順ソートと完全一致。グループ見出しなし。
  - **配置（Desktop 1440×900 実測）**: 「その他」ピル right=880 → 並べ替えバー left=892（**間隔 12px**）／right=1123。コントロールバー right=1296 まで **173px の余白**で右端まで伸びない。表示切替タブは次行（top=736）に回り込み重なりなし。
  - **プロジェクトわけ**: グループ見出しがカテゴリ順で一致 — 注目: 戦闘・レイド14件／お店・お金16件／ガチャ・装備5件／生活・便利15件／交流・音・画像17件。意見: 戦闘・レイド2件／お店・お金1件／ガチャ・装備4件／その他1件。件数・所属カテゴリ一致、グループ内日付降順を確認。
  - **カテゴリ絞り込み併用（生活・便利）**: 注目・意見とも該当カテゴリのみに絞られ、グループ見出しは非表示（重複なし）、`プロジェクトわけ` 選択状態を維持。
  - **`更新順` へ戻す**: グループ見出しが消え、注目・意見とも更新順の並びへ復帰。
  - **ビュー切替**: `コマンド一覧`・`確率・数値一覧` では `#sortTabs` 非表示。`注目と意見` へ戻すと表示され、選択中ソート（更新順／プロジェクトわけ）を保持・グループ表示復帰。
  - **モバイル 390×844**: 横溢れ 0px（`overflowing=0`）、並べ替えバーは left=16〜right=226 に収まり「その他」ピルとの重なりなし。プロジェクトわけ・カテゴリ絞り込みでも横溢れ0・グループ順一致・重複見出しなし。
- スクリーンショット13枚:
  - Desktop 7枚: `desktop-01-progress-top.png`、`desktop-02-default-updated-controls.png`、`desktop-03-project-controls.png`、`desktop-04-project-feature-groups.png`、`desktop-05-project-opinion-groups.png`、`desktop-06-project-life-filtered.png`、`desktop-07-commands-view-sort-hidden.png`
  - Mobile 6枚: `mobile-01-progress-top.png`、`mobile-02-default-updated-controls.png`、`mobile-03-project-controls.png`、`mobile-04-project-feature-groups.png`、`mobile-05-project-opinion-groups.png`、`mobile-06-project-life-filtered.png`

### 3.3 公開・ローカル反映
- `pages.py` は `web/` のファイルを毎リクエスト読み取り `no-store` 配信するため、`127.0.0.1:8002`（稼働中の既存プロセス）経由で `https://knt5.com/progress/` に即時反映済み。サービス再起動・他サービス・cloudflared は未操作。
- E2E は公開 URL `https://knt5.com/progress/` に対して実行し、新 UI・新並び順・グループ表示を確認（上記）。

---

## 4. 独立パトロール・Visual QA

| 担当 | 判定 | 主な確認・残指摘 |
|---|---|---|
| パトロール A（ember・JS ロジック） | **PASS（P0/P1=0）** | デフォルト更新順、`#sortTabs` 表示制御・aria、安定ソート（未設定最後・空値/NaN）、グループ順/非空/未知カテゴリ、フィルタ・種類チップ・空状態、`buildFeatureCard` の既存挙動維持、ライブ再描画/ビュー切替での選択保持を確認。P3 3件（カテゴリ一部欠損時の順、生カテゴリ値の理論差、不正日時文字列の理論差）は非ブロッキング。 |
| パトロール B（ember・UI/CSS/a11y） | **PASS（P0/P1/P2=0）** | HTML 差分は `controls-bar` のみ、CSS は追記のみで既存ルール不変。`その他` の右に 12px で収まり右端まで伸びない配置、デザイン整合、禁止スタイル0、`role=group`/`aria-label`/`aria-pressed`/hidden、モバイル折返しを確認。P3: 1440px で view-tabs が次行へ折返し（許容）、明示 focus-visible 未指定、タップ高約33px。 |
| パトロール C（ember・回帰/公開安全） | **PASS（P0/P1=0）** | 差分は3ファイル（index +4/−1、lab.js +182/−63 うち57行は関数化の逐語移動、lab.css +100/−0）に限定。`test_frontend_routes.py` 必須マーカー・禁止 API・禁止 CSS 維持。公開安全（内部パス/IP/秘密/バッチID 追加0）。既存ビュー・ドロワー・意見・コマンド等への干渉なし。P3: 他レーン同時編集ファイルの帰属確認は指揮官判断。 |
| パトロール D（Savant・回帰確認） | **PASS（P0/P1=0）** | `test_frontend_routes.py` 3 passed（1.57s）・`node --check` OK・証跡 `pytest.log` 254 passed・`report.json` 主要値（pass=true、エラー0、13枚、gap 12px、sort right 1123 vs bar right 1296、featureGroups 14/16/5/15/17、opinionGroups 2/1/4/1、mobile overflow 0・sort 16..226）を照合。3ファイルの差分が B-278 追加のみ（index +4/−1、lab.js +182/−63 中57行は逐語移設、lab.css +100/−0）で禁止スタイル0、`web` 内他ファイル・`test_frontend_routes.py` 未変更を確認。P2: 非対象4ファイル（collector/ai_search/tests）の同時更新は他レーン帰属と推定（B-278 差分は3ファイルに閉じる）。 |
| 独立 Visual QA（agy gemini-4-neon） | **PASS（P0=0 / P1=0）** | Desktop 7枚＋Mobile 6枚を目視。配置（その他ピル右・控えめ・右端まで伸びない）、デフォルト更新順の active、プロジェクトわけのグループ見出し＋件数、意見側グループ、絞り込み時の重複抑制、コマンド一覧での非表示、モバイル横溢れ0・文字切れ/重なりなし、既存デザインとの調和を確認。P2 2件: モバイルの並べ替えボタンのタップ高さ/間隔がややコンパクト、意見カードタグ行のカテゴリ重複表示（既存仕様由来）。P3 3件（注目カードの2グループ目以降の見切れは撮影範囲、メタ行折返し差、既存バッジのトーン差）。 |

---

## 5. 既知の残事項・制約

- **P2/P3（非ブロッキング）**: モバイルの並べ替えボタンのタップ領域拡大（任意）、意見カード上部の既存タグ行でカテゴリ名が重複して見える点（既存 `renderOpinionCard` 仕様）、各タブの明示 `:focus-visible`、1440px で `#viewTabs` が次行に折返す既存挙動。いずれも P0/P1 ではなく公開を妨げない。
- **他レーン同時編集**: `mc-live-hub` は並列で他レーンが `lab.js`/`lab.css`/`collector.py`/`ai_search.py`/tests を更新中。本バッチは対象3ファイルへの最小 edit のみで他レーン変更を上書きしていないことをスナップショット差分・パトロール C で確認。ただし `collector.py`/`ai_search.py` 等の同時更新は別レーン帰属であり、本記録では未変更をハッシュ証明しない。
- **Dot 監査**: 計画書・設計メモ提出済み（受付ID `b67513d5…c84f`）。検証時点で結果未返却のため、結果受領後に別途確認する。Git 統合・worktree 片付けは未実施（worktree `wt-b269-fugu-page-current` に B-269/B-270/B-278 の記録を保持）。
- バックエンド API・カタログ収集・DB・本番サーバー・`pins.json`・秘密・他サービス・cloudflared は未変更。
