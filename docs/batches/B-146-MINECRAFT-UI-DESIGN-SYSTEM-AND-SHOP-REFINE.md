# B-146: マイクラ純正風（`/menu` 準拠）UI デザインシステム標準化・ショップ UI 刷新・旧 GUI ボタン撤去

- **作成日**: 2026-12-05
- **状態**: **CLOSED PASS（2026-12-05 検証完了）** → [検証結果](../audits/2026-12-05-B-146-verification.md) / [パトロール](../audits/2026-12-05-B-146-patrol.md) / [Visual QA](../audits/2026-12-05-B-146-visual-qa.md)
- **前提**: `B-145`（ショップ 2 ペイン 3D UI・AI 自由交渉・代表 3 商人刷新）CLOSED PASS、`T-OPENCODE-RULES-RESET`（入口文書 3 本構成刷新）CLOSED PASS。

---

## 1. ゴール / 非ゴール

### ゴール
1. **再利用可能なマイクラ純正風 UI デザイン基準の文書化**:
   - `/menu`（バニラ 54 スロットチェスト `generic_54.png`）・`InventoryScreen`・`MerchantScreen`・書見台/本 UI を基準とした色トークン・ピクセルベベル幾何・タイポグラフィ・禁止事項・Java 実装ガイドを [docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) に定義し、`AGENTS.md`・`docs/README.md` から参照可能にする。
2. **共通 UI 描画基盤の抽出**:
   - `fugu-companion-client`: 純 Java パレット＆コントラスト定数 `dev.fugu.companion.client.ui.McUiPalette`＋単体テスト `McUiPaletteTest`。
   - `fugu-companion-fabric`: 任意画面から再利用可能なマイクラ純正風描画ヘルパー `dev.fugu.companion.fabric.client.McGuiChrome`。
3. **`TraderShopScreen` の非ネオン化・マイクラ純正風刷新＆「旧GUI」ボタン撤去**:
   - Tailwind/ネオン紺背景・蛍光ボーダー・発光足元リングを全廃し、`#C6C6C6` 石コンテナ・`#8B8B8B` 凹みグリッド井戸・18×18 純正凹みアイテムスロット・`InventoryScreen` 風暗石 3D ステージ・羊皮紙吹き出し・`ChatFormatting` 準拠の落ち着いた色設計へ刷新する。
   - 右ペインの「旧GUI」ボタン（`classicBtn`）を撤去し、4 タブ（購入 / 売却 / 納品 / 全商人）をタブバー全幅へ均等配置する。
   - `B-145` Visual QA の軽微 P2（売却カードの `+300.00` に `¥` 記号付与）も併せて解消する。

### 非ゴール
- ショップの経済数値・割引下限・AI 交渉仕様・プロトコル（`FSH1`/`FSA1`）・サーバー側 `/shop classic` コマンドおよび非 Mod チェスト自動フォールバックの変更。
- 3D 商人モデル（`.bbmodel` / JSON / PNG）の変更（残り 6 商人の展開は `B-145 Phase 2` 扱い）。
- 既存戦闘 UI（`CombatMenuScreen` / `CombatRuneTreeScreen` 等）の一括改修（本バッチで標準化・共通基盤を確立し、必要時に別バッチで展開する）。
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` および `distribution/client-installer/pins.json` の変更。

---

## 2. ロックした判断

1. **ワイヤー互換・フォールバック維持**: `ShopProtocolCodec` / `ShopAction.classic()` / サーバー `/shop classic` および非 Companion クライアントの自動チェスト GUI フォールバックは維持し、UI 上の「旧GUI」ボタンのみを撤去する。
2. **コントラスト品質基準**: 明石面（`#C6C6C6`）および羊皮紙面（`#ECE4D0`）上の文字はドロップシャドウなし・WCAG AA（4.5:1 以上）相当のコントラスト比を単体テストで自動保証する。暗面（`#262626` 残高ピル・暗石ステージ等）では白/純正ゴールド＋ドロップシャドウを用いる。
3. **ネオン禁止の機械検証**: `McUiPalette` の商人アクセント 9 色（マイクラ羊毛・旗染料準拠）および基本トークンは高彩度ネオンへ逸脱しない範囲を `McUiPaletteTest` で固定化する。
4. **`src/clientBot/` 隔離厳守**: 本番 Companion JAR（`FuguCompanion-0.1.6-S9.jar`）に `clientBot` クラスを一切混入させない（`BOT_HITS=0`）。

---

## 3. 実装レーン分割

| レーン | 担当 | 対象ファイル |
|---|---|---|
| **Lane 1（設計正本＆入口リンク）** | オーケストレーター | `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`, `AGENTS.md`, `docs/README.md`, `docs/batches/B-146-MINECRAFT-UI-DESIGN-SYSTEM-AND-SHOP-REFINE.md` |
| **Lane 2（共通 UI 基盤・ショップ刷新・テスト）** | Hydrogen (`#high`) | `fugu-companion-client/.../ui/McUiPalette.java`, `McUiPaletteTest.java`, `fugu-companion-fabric/.../client/McGuiChrome.java`, `TraderShopScreen.java`, `ShopUiV2BotScenario.java` |

---

## 4. 完了条件（Definition of Done）

- [x] `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` が作成され、`AGENTS.md`・`docs/README.md`・`docs/NEXT-CONTEXT.md` からリンクされている（`McUiPalette` と 55/55 定数＋9 染料色が完全一致）。
- [x] 変更モジュール単体テスト全 PASS（**192/192 PASS**: `fugu-companion-client` 126/126、`fugu-companion-fabric` 66/66、`compileClientBotJava` PASS）＋ `BOT_HITS=0`。
- [x] 独立パトロール（Gemini 4 Neon）Round 2 が **完全 PASS（P0: 0 / P1: 0 / P2: 0）**。
- [x] 実 Minecraft 26.2 クライアント自動テスト `real-client-test.ps1 -Scenario shop-ui-v2`（予約キュー経由 `slot-2` 初回実走）が **2 回連続 PASS（`fuguErrors=0`・「旧GUI」ボタン不在＆4 タブ存在検証 PASS・SHA-256 復元一致）**。
- [x] 実クライアント OpenGL スクショ 6 枚の独立目視 Visual QA（Gemini 4 Neon `read_only`）Round 2 が **完全 PASS（P0: 0 / P1: 0 / P2: 0）**。
- [x] 検証用クライアント Mod（`%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar`・バックアップ付き）へ配置完了、本番 `26.2 - コピー` 完全未変更、残留プロセス 0、検証報告 `docs/audits/2026-12-05-B-146-verification.md` 作成。
