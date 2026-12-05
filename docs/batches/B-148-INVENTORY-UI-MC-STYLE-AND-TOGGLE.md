# B-148: インベントリ UI のマイクラ純正石パネル統一（`MINECRAFT-UI-DESIGN-SYSTEM` 準拠）＋数値表示 ON/OFF ボタン追加

- **作成日**: 2026-12-05
- **状態**: **CLOSED PASS**（2026-12-05 検証＆独立パトロール Round 3＆Visual QA Round 2 全 PASS → [検証結果](../audits/2026-12-05-B-148-verification.md) / [Visual QA](../audits/2026-12-05-B-148-visual-qa.md)）
- **作業ブランチ / worktree**: `feat/b148-inventory-mc-ui-toggle`（`C:\Users\12100f\.local\share\opencode\worktree\779a04\b148-inv-ui-toggle`）
- **レーン ID**: `ses-b148-inv-ui`（`fugu-coord.ps1 lane-register` 登録済み）
- **ユーザー確定仕様（2026-12-05）**:
  1. 並列進め方: 別レーン `B-147` と編集ファイル非重複のため、専用 worktree へ隔離して並列着手（`McUiPalette` / `McGuiChrome` / `MINECRAFT-UI-DESIGN-SYSTEM.md` は触らない）。
  2. 見た目スタイル: **純正石コンテナパネル**（`#C6C6C6`・4 隅カット黒枠・2px 立体ベベル、`McGuiChrome.drawContainerPanel`）＋明背景インク色（`shadow=false`・WCAG AA ≥ 4.5:1）。現行の黒紺背景（`#111827`）および蛍光系文字色を完全撤廃。
  3. 数値表示 ON/OFF ボタン: インベントリ上辺（「⚔ 戦闘画面」ボタン左隣、レシピブック開閉追従・クリエイティブ対応）へバニラ純正 `Button`（`数値: ON` / `数値: OFF`）を配置し、装備エンチャント一覧＋ルーン効果一覧を一括 ON/OFF。初期値 ON・`combat.properties` へ永続保存。

---

## 1. ゴール / 非ゴール

### ゴール
1. **インベントリ横オーバーレイの非ネオン化・純正石パネル統一**:
   - `InventoryEnchantOverlay`（装備エンチャント）と `InventoryRuneBuffOverlay`（ルーン効果）の黒紺パネル（`#111827`）・暗スレート枠線（`#334155`）・蛍光系文字色を全廃。
   - `McGuiChrome.drawContainerPanel`（バニラ `/menu`・インベントリ同一の `#C6C6C6` 角落とし 2px ベベル石パネル）および `McUiPalette` 明背景インク色（`TEXT_TITLE`, `TEXT_PRIMARY`, `TEXT_PRICE_GOLD`, `TEXT_SELL_GREEN`, `TEXT_ACCENT_BLUE`, `TEXT_DANGER`、すべて `shadow=false`）へ統一する。
   - 4px ベベルに合わせパディングを `PAD_X = 7` / `PAD_Y = 7` へ統一し、左縦積み時の外枠左端（`x = 6`）・文字左端（`x = 13`）を両パネルで完全一致させつつ、4 行チャット・インベントリ枠・ポーション 4 枠・画面端とのゼロ重複を維持する。
2. **インベントリ画面内の数値表示 ON/OFF ボタン追加と永続化**:
   - `CombatClientSettings` に `showInventoryStatsOverlay`（既定 `true`、`combat.properties` 永続化）を追加。
   - `InventoryCombatTabOverlay` に純正 `Button`（`数値: ON` / `数値: OFF`、ツールチップ付き）を追加。サバイバル画面では `⚔ 戦闘画面` 左隣（レシピ本開閉追従）、クリエイティブ画面では上部タブ列の上へ非干渉配置する。
   - ボタン座標計算を純 Java ヘルパー `InventoryOverlayLayout.solveTopBarButtons(...)` へ切り出し、全解像度・レシピ本開閉・クリエイティブでのゼロ重複を JUnit で担保する。
3. **実クライアント検証（ON / 4 ポーション縦積み / OFF 切替）＋目視 Visual QA**:
   - `CombatP6BotScenario` に `inventory_stats_toggle_off_on` ステップを追加し、`05`（ON・0 ポーション）・`05b`（ON・4 ポーション縦積み）・`05c-inventory-stats-toggle-off.png`（OFF 切替）を `slot-2`（`-Target auto` 予約キュー経由）で実撮影・独立 Visual QA する。

### 非ゴール
- `B-147` 担当ファイル（`McUiPalette.java` / `McGuiChrome.java` / `TraderShopScreen.java` / `ShopLayoutMath.java` / `MINECRAFT-UI-DESIGN-SYSTEM.md`）の編集。
- サーバー側 `FuguCore` / `FuguCombat` のプロトコルや数値計算仕様の変更。
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` の編集（作業ブランチ規律遵守）。

---

## 2. ロックした判断

1. **ファイル非重複（`B-147` 競合ゼロ）**: 本ブランチでは `InventoryOverlayLayout*`, `CombatClientSettings*`, `InventoryEnchantOverlay`, `InventoryRuneBuffOverlay`, `InventoryCombatTabOverlay`, `CombatP6BotScenario`, `docs/batches/B-148-*`, `docs/audits/2026-12-05-B-148-*` のみ編集する。
2. **明背景コントラスト保証**: `InventoryEnchantOverlay` / `InventoryRuneBuffOverlay` が `#C6C6C6` 上で使用する全インク色は `McUiPalette.contrastRatio(fg, McUiPalette.PANEL_BG) >= 4.5` を単体テストで検証し、ドロップシャドウはすべて `false` とする。
3. **クリエイティブ上部タブ非干渉**: `CreativeModeInventoryScreen` では上部バニラタブ（高さ 28px）と被らないよう `invTop - 28 - 22`（下限 4）へ `数値: ON/OFF` ボタンを配置する。
4. **本番 JAR 汚染ゼロ**: `FuguCompanion-0.1.6-S9.jar` に `clientBot` が混入しないこと（`BOT_HITS=0`）。

---

## 3. 手順

1. 実装担当（Gemini 4 Hydrogen）へ `fugu-companion-client`・`fugu-companion-fabric`（本体＋`clientBot`）の実装と単体テスト追加を委譲。
2. 司令官が worktree 分離ビルド（`:fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar`）と `BOT_HITS=0` を検証。
3. 独立パトロール（`agy-neon`・読み取り専用）でコード・レイアウト・コントラスト・例外安全を監査（P0/P1 ゼロまで修正）。
4. `real-client-test.ps1 -Scenario combat-p6`（`-Target auto` 予約キュー経由で `slot-2` / `gui-client` 確保）を 2 回連続実行し、`05` / `05b` / `05c` を取得。
5. 独立ビジュアル QA（Claude Opus 5.5 / Sonnet 5.5）で `MINECRAFT-UI-DESIGN-SYSTEM.md` §6 チェックリスト（非ネオン・ベベル・影なし明背景コントラスト・ゼロ重複・ON/OFF 動作）を全 PASS 確認。
6. 監査レポート（`docs/audits/2026-12-05-B-148-verification.md`・`2026-12-05-B-148-visual-qa.md`）を記録し、本計画書を `CLOSED` 化、ユーザーへ写真確認を依頼（および `merge` 統合方針確認）。

---

## 4. 完了条件

- `fugu-companion-client` / `fugu-companion-fabric` 全単体テスト PASS・`BOT_HITS=0`
- 独立パトロール PASS（P0: 0 / P1: 0）
- 実クライアント `combat-p6` 2 回連続 PASS（`05` / `05b` / `05c` 撮影・`fuguErrors=0`）
- 独立ビジュアル QA PASS（P0: 0 / P1: 0、非ネオン・石パネル統一・ボタン非干渉・OFF 非表示の証跡付き）
- 監査レポート・証拠スクショ保存完了
