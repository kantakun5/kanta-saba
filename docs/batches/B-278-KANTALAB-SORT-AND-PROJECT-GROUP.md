# B-278: かんたラボ「注目と意見」に並べ替えボタン（更新順デフォルト／プロジェクトわけ）追加

- **状態**: `CLOSED PASS`（2026-12-19 実装・検証完了。詳細は [検証記録](../audits/2026-12-19-B-278-verification.md)）
- **作成日**: 2026-12-19
- **対象**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / `https://knt5.com/progress/`、`127.0.0.1:8002`）
- **変更対象ファイル（最小・追記中心）**: `src/mc_live_hub/web/index.html`、`src/mc_live_hub/web/lab.js`、`src/mc_live_hub/web/lab.css`
- **設計メモ**: [2026-12-19-B-278-kantalab-sort-design.md](../audits/2026-12-19-B-278-kantalab-sort-design.md)
- **作業ブランチ / worktree**: `feat/b269-fugu-page-current` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b269-fugu-page-current`（同一レーンで継続）
- **並列セッション注意**: KantaLab は他レーン（`feat/b269-kantalab-web3d-motion`・`feat/b274-kantalab-life-combat-boss-showcase` 等）が `lab.js`/`lab.css`/`collector.py`/tests を同時編集中のため、**全体上書き禁止・対象箇所への最小 edit のみ**で実装し、編集直前の現物へ追記する。他レーンの変更・テストファイルは触らない。
- **保護境界**: 本番 `26.2 - コピー`・`pins.json`・秘密・他サービス・cloudflared・ゲーム本体・バックエンド API・DB は未変更。

---

## 1. ユーザー確定仕様（2026-12-19 確認済み）

| 項目 | 確定内容 |
|---|---|
| 追加する UI | 「その他」ピルの右（右端までは広がらない、左寄せの自然な位置）に **並べ替えボタン**（`更新順`／`プロジェクトわけ`）を追加 |
| デフォルト | **更新順** |
| プロジェクトわけの基準 | **遊びカテゴリごとにまとめる**（戦闘・レイド／お店・お金／ガチャ・装備／生活・便利／交流・音・画像／その他） |
| 並べ替えの適用範囲 | **「注目と意見」ビューの両方**（注目機能カード一覧＋意見・ツッコミ一覧）。コマンド一覧・確率一覧・まとめノート・アニメーション一覧は従来どおり |

### 非ゴール
- バックエンド API・カタログ収集ロジック・DB・認証・リアルタイム SSE の変更。
- 遊びカテゴリ（ピル）の追加・変更、表示モードタブの変更。
- コマンド一覧／確率一覧／まとめノート／アニメーション一覧の並びの変更。
- 「更新順」の永続化（再読込時は常にデフォルト = 更新順。セッション中の切替状態のみ保持）。

---

## 2. ロックした判断

| 項目 | 固定内容 |
|---|---|
| 配置 | `.controls-bar` 内で `#playTabs` の直後に `.sort-tabs` を置き、`#playTabs` とまとめて `.controls-primary`（flex-wrap）に格納。右端の `#viewTabs` とは分離し、並べ替えボタンは「その他」ピルの右に控えめな余白で続ける（右端まで伸ばさない）。 |
| 表示条件 | 並べ替えボタンは `state.activeView === "unified"`（注目と意見）のときだけ表示。他ビューでは `hidden`。ビューを戻すと選択中ソートを保持。 |
| 更新順 | 注目カード: `implemented_date`（YYYY-MM-DD）降順、同値はカタログ元順。意見: `updated_at`（無ければ `created_at`）降順、同値は `created_at` 降順→元順。 |
| プロジェクトわけ | 注目カードは `play`、意見は `category` を基準に、カタログのカテゴリ順（戦闘・レイド→お店・お金→ガチャ・装備→生活・便利→交流・音・画像→その他）で非空グループのみ表示。グループ内は更新順。`activePlay === "all"` のときだけグループ見出し（カテゴリ名＋件数ピル）を表示し、カテゴリ絞り込み中は重複見出しを出さない。 |
| アクセシビリティ | `.sort-tabs` は `role="group" aria-label="注目と意見の並べ替え"`。各ボタンは `type="button"`・`aria-pressed`・`.is-active`。ボタン表示文言は `更新順` / `プロジェクトわけ`、左に小さな見出し `並び`。 |
| 既存互換 | 既存の `_FORBIDDEN_DEV_WORDS`、`lab.css` の禁止スタイル（`!important`/gradient/`box-shadow`）、`test_frontend_routes.py` のマーカー、ピル絞り込み・種類チップ・空状態・ドロワー・リアクション・ライブ更新を維持。 |

---

## 3. 実装概要（詳細は設計メモ）

1. **`index.html`**: `.controls-bar` 内を `.controls-primary`（`#playTabs` ＋ `#sortTabs`）と `#viewTabs` の 2 ブロックに変更。`#sortTabs` は `hidden` 初期状態。
2. **`lab.js`**:
   - `SORT_MODES` 定数、`state.activeSort = "updated"` 追加。
   - `renderControls()` で `#sortTabs` を描画（unified のみ表示、ボタン押下で state 更新→`renderControls()`＋`renderMainView()`）。
   - 安定ソート／カテゴリ順グループ化ヘルパーを追加。
   - `renderUnifiedFeed()`: 注目カードと意見を「更新順」または「プロジェクトわけ」で並べ替え／グループ化して描画。グループ見出し（`.feature-group-head` / `.opinion-group-head`、カテゴリ名 h3＋件数 `.pill`）を追加。カード生成は既存挙動を保ったままヘルパー化またはループ構造化。
3. **`lab.css`**: `.controls-primary`・`.sort-tabs`・`.sort-label`・`.sort-tab`・`.feature-groups`/`.feature-group`/`.feature-group-head`・`.opinion-groups`/`.opinion-group`/`.opinion-group-head` のスタイルとモバイル調整。
4. **検証**: 既存 pytest 全件（他レーン並行編集のため実行前後の結果と対象範囲を記録）、Chrome headless E2E で実クリック検証（デフォルト更新順・日付降順・プロジェクトわけのグループ順/見出し/カテゴリ一致・ピル絞り込み・ビュー切替・モバイル横溢れ0）、証跡スクリーンショット、独立パトロール4体、Visual QA。

---

## 4. レーン分割（ファイル非重複・並列委譲）

| レーン | 担当 | 対象 |
|---|---|---|
| L1 | `ember-max` | `lab.js`（state/定数/renderControls/ソート・グループ化/renderUnifiedFeed）最小 edit |
| L2 | `ember-max` | `index.html`・`lab.css`（`.controls-primary`・`#sortTabs`・並べ替え/グループ見出しスタイル）最小 edit |
| L3 | 指揮官 | 最終確認・pytest・E2E クリック検証・証跡・パトロール・Visual QA・検証記録 |

---

## 5. 完了条件

- [x] 既存 `mc-live-hub` pytest 全件 PASS（**254 passed in 48.03s**、`test_frontend_routes.py` 3 passed。他レーンの同時編集状況を検証記録に記録）
- [x] E2E 実クリック検証 PASS（`report.json` pass=true・13枚・failureCount=0。デフォルト `更新順`、`プロジェクトわけ` グループ、カテゴリ絞り込み併用、ビュー切替で非表示/復帰、モバイル横溢れ0・エラー0）
- [x] 独立 Read-Only パトロール 4 体（A/B/C: ember、D: Savant）**全員 PASS（P0=0 / P1=0）**
- [x] 独立マルチモーダル Visual QA **PASS（P0=0 / P1=0）**
- [x] 証跡スクリーンショット保存（`docs/audits/2026-12-19-B-278-evidence-shots/`）、検証記録 `docs/audits/2026-12-19-B-278-verification.md` 作成、計画書完了更新
- [x] 対象3ファイルの差分が B-278 箇所に限定され、他レーン編集を保持・未上書きであることをスナップショット差分/パトロール C・D で確認（collector/ai_search/tests の同時更新は他レーン帰属として記録）
