# B-148 検証結果: インベントリ UI のマイクラ純正石パネル統一＋数値表示 ON/OFF ボタン追加

- **検証日**: 2026-12-05
- **作業ブランチ**: `feat/b148-inventory-mc-ui-toggle`（専用 worktree `b148-inv-ui-toggle`、レーン `ses-b148-inv-ui`）
- **総合判定**: **PASS**（単体テスト **194/194 PASS**・`BOT_HITS=0`・独立 Patrol Round 3 **PASS（P0: 0 / P1: 0 / P2: 0）**・`slot-2` 実クライアント `combat-p6` **2 回連続 11/11 PASS**・独立 Visual QA Round 2 **PASS（P0: 0 / P1: 0）**）
- **本番サーバー (`C:\Users\12100f\Desktop\26.2 - コピー`) / `pins.json`**: **未変更**

---

## 1. 実装サマリー

1. **インベントリ横パネルの純正石パネル統一（`MINECRAFT-UI-DESIGN-SYSTEM.md` 準拠）**
   - `InventoryEnchantOverlay` / `InventoryRuneBuffOverlay` の黒紺背景（`#111827`）・暗スレート枠線（`#334155`）・蛍光系文字色を全廃。
   - `McGuiChrome.drawContainerPanel`（`#C6C6C6` 石面・4 隅カット `#000000` 外枠・左上白/右下暗灰 2px ベベル）へ統一。
   - 両パネルとも **等倍 `1.0x` ネイティブ描画**・行送り `9px`・`PAD_X = 6 / PAD_Y = 5 / STACK_GAP = 4 / LEFT_PANEL_X = 5`・明背景インク色（`McUiPalette` 6 色、すべて `shadow = false`・WCAG AA ≥ 4.5:1）へ統一し、漢字潰れとネオン表現を完全排除。
2. **インベントリ画面内の数値表示 ON/OFF ボタン追加＆永続化**
   - `CombatClientSettings` に `showInventoryStatsOverlay`（既定 `true`、`combat.properties` 永続化・スレッド安全・不正値フォールバック）を追加。
   - `InventoryCombatTabOverlay` にバニラ純正 `Button`（`数値: ON` / `数値: OFF`、ツールチップ付き、定数 `Component` によるゼロアロケーション同期）を追加。サバイバルでは `⚔ 戦闘画面` 左隣（レシピ本開閉追従・極小幅 2 段フォールバック）、クリエイティブでは上部 28px タブ列の上（低画面高時は右外/左外退避）へ非干渉配置。
   - OFF 時はエンチャント・ルーン両石パネルが即時非表示、ON 復帰で即時再表示。
3. **`B-147` 非競合**
   - `McUiPalette.java`・`McGuiChrome.java`・`MINECRAFT-UI-DESIGN-SYSTEM.md`・`TraderShopScreen.java`・`ShopLayoutMath.java` は一切未編集。

---

## 2. 品質ゲート結果

| ゲート | 結果 | 詳細・証跡 |
|---|---|---|
| 単体テスト (`fugu-companion-client`) | **PASS (128/128)** | 31 スイート・失敗 0・スキップ 0（`InventoryOverlayLayoutTest`・WCAG AA ≥ 4.5:1・`solveTopBarButtons`・`CombatClientSettingsTest` 含む） |
| 単体テスト (`fugu-companion-fabric`) | **PASS (66/66)** | 11 スイート + `compileClientBotJava` PASS、`BOT_HITS=0` |
| ビルド JAR（worktree 分離） | **PASS** | `FuguCompanion-0.1.6-S9.jar`（891,023 bytes / SHA-256 `67c5198e1fc2404295e035fa4c0cb4e3a5a2d4bd207d55c6c2dcfdd87f1e93b5` / `BOT_HITS=0`） |
| 独立パトロール（`agy-neon`） | **Round 2 & 3 PASS** | Round 1 P1×1/P2×3 全解消 → Round 2 **P0: 0 / P1: 0 / P2: 0** → 1.0x 化後 Round 3 **P0: 0 / P1: 0 / P2: 0** |
| 実クライアント `combat-p6` Run 1（1.0x 最終） | **PASS (11/11)** | `slot-2` (`127.0.0.1:1124`・`fugu-coord.ps1` 予約キュー)・8 枚撮影・`inventory_stats_toggle_off_on` PASS・`fuguErrors=0` |
| 実クライアント `combat-p6` Run 2（1.0x 最終） | **PASS (11/11)** | **2 回連続 PASS**・8 枚撮影・`fuguErrors=0`（`20261205-212248-slot-2-p444-combat-p6`） |
| 独立 Visual QA（Claude Opus 5.5 / Sonnet 5.5） | **Round 2 PASS** | **P0: 0 / P1: 0**（`05` PASS / `05b` PASS / `05c` PASS [P0/1/2 すべて 0]）→ [2026-12-05-B-148-visual-qa.md](2026-12-05-B-148-visual-qa.md) |
| 残留プロセス・環境整合 | **PASS** | `PORT1124=0` / `JAVAW=0` / リース自動解放 / `properties`・`ops` SHA-256 復元一致 / 本番未変更 |

---

## 3. 実クライアント証跡（主要 3 枚）

1. [05-inventory-rune-buff-debuff.png](2026-12-05-B-148-evidence-shots/real-client-p6/05-inventory-rune-buff-debuff.png) — ON・ポーション 0 件（左右 1.0x 純正石パネル＋上辺 `数値: ON` / `⚔ 戦闘画面`）
2. [05b-inventory-enchant-rune-potions4.png](2026-12-05-B-148-evidence-shots/real-client-p6/05b-inventory-enchant-rune-potions4.png) — ON・ポーション 4 件（左上 1.0x エンチャント石パネル＋左下 1.0x ルーン石パネル縦積み＋右ポーション 4 枠・チャット非干渉）
3. [05c-inventory-stats-toggle-off.png](2026-12-05-B-148-evidence-shots/real-client-p6/05c-inventory-stats-toggle-off.png) — OFF 切替後（上辺 `数値: OFF`・両石パネル完全非表示）
