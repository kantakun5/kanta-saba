# B-147: 案C（`/menu` 超忠実チェストスロット棚＋スリム 3D 商人ドック）本実装＆デザイン正本 v2 更新

- **作成日**: 2026-12-05
- **作業ブランチ / worktree**: `feat/b147-mc-ui-redesign`（`C:\Users\12100f\.local\share\opencode\worktree\779a04\b147-ui-mockups`）
- **状態**: **CLOSED PASS（2026-12-05、`main` 統合＆クライアント Mod 配置完了）**
- **ユーザー確定判断（2026-12-05）**:
  - 3 案モック（[00-compare-4way.png](../design/mockups/b147/00-compare-4way.png)）のうち **案C（[03-plan-c-menu-chest-dense.png](../design/mockups/b147/03-plan-c-menu-chest-dense.png)）** を採用。
  - 案C を基準に `TraderShopScreen`・共通 UI 基盤（`McUiPalette` / `McGuiChrome` / `ShopLayoutMath`）を改修し、[docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) も案C 基準 v2 へ更新する。

---

## 1. ゴール / 非ゴール

### ゴール
1. **コンパクト浮遊 2 コンテナ構成（`/menu` と同じ周囲ワールド透過感）**:
   - 画面全体を覆うフラット大板をやめ、`442×256` 論理 px（1280×720 / GUI Scale 2 で `884×512` 相当）のコンパクトな浮遊 2 コンテナ（左：スリム 3D 商人ドック、右：`/menu` 準拠チェスト棚）に刷新する。
2. **マイクラ 26.2 実テクスチャ＆実スプライトによる本物の質感（脱 Win95・脱ネオン）**:
   - 石目テクスチャ（`stone.png` 微細ブレンド）付き `#C6C6C6` 角落としコンテナ
   - トウヒ木材（`spruce_planks.png`）ヘッダーバー＋左端 2px 染料リボン
   - ランタン灯るダークオーク＆オーク木製露店 3D ステージ（`dark_oak_planks.png` / `spruce_planks.png` / `oak_planks.png` + `Items.LANTERN` + 暖色ランタン光ビネット、ネオンゼロ）
   - 純正村人 XP バー（`container/villager/experience_bar_*`）機嫌ゲージ
   - クリエイティブインベントリ式上端タブ（プロシージャル Mojang 石タブ（`McCreativeTabButton`）、`購入`/`売却`/`納品`/`全商人` の 4 タブ、`旧GUI` ボタンなし）
   - 右ヘッダーにエメラルドアイコン付き暗色残高ピル＋コンパクト `×` 閉じるボタン
3. **`/menu` 超忠実・高密度 20 スロット棚（5 列×4 段・文字切れゼロ）**:
   - 巨大な空白カードを廃止し、純正 `container/slot`（ホバー時は `slot_highlight_back`/`front`）＋下部コンパクト暗色値札ピル（`¥24.2k` / `¥180` / `+¥1.7k` / `売切`）の 20 スロット高密度棚へ刷新。
   - 割引価格は鮮やかな純正緑（`#55FF55`）、通常価格は純正ゴールド（`#FFAA00`）、ロック品は左肩 `Lv.X`＋サンゴ赤値札（`#FF6B6B`）、エンチャ査定は左肩 `★` で視認性を高め、詳細名称・内訳・割引前後は純正紫枠ツールチップで表示する。
4. **デザイン正本 `.md` の v2 更新**:
   - [docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) を案C 基準 v2 へ全面更新し、今後の他機能 UI でもそのまま再利用できる色・質感・レイアウト・スプライト実装テンプレートを残す。

### 非ゴール
- ショップ経済数値・AI 交渉仕様・プロトコル（`FSH1`/`FSA1`）・サーバー側 `/shop classic`・非 Mod チェストフォールバックの変更。
- 3D 商人モデル（`.bbmodel` / JSON / PNG）の変更。
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` および `distribution/client-installer/pins.json` の変更。

---

## 2. ロックした判断

1. **ワイヤー＆テスト互換**: 4 タブは `Button` 継承のカスタムタブウィジェット（`McCreativeTabButton`）として登録し、キーボード操作・クリック音・`ShopUiV2BotScenario.verifyShopTabChrome`（`旧GUI` 不在＆4 タブ存在）を完全維持する。
2. **コンパクト価格表記の純 Java 単体テスト**: `ShopLayoutMath.formatCompactPrice(minor, scale)` と新 2 コンテナ＋5×4 スロットレイアウトのゼロ重複を `ShopLayoutMathTest` で全解像度（1280×720〜360×220）検証する。
3. **WCAG AA コントラスト維持**: `McUiPaletteTest` で明石・羊皮紙・木製ヘッダ・暗色値札（サンゴ赤 `#FF6B6B` / 緑 `#55FF55` / 金 `#FFAA00`）のコントラスト比 ≥4.5:1 を自動保証する。
4. **作業ブランチ規律**: 本作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集せず、検証＆独立パトロール＆Visual QA 全 PASS 後に `merge` リース経由で `main` へ安全統合する。

---

## 3. 完了条件（Definition of Done）

- [x] `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` が案C 基準 v2 へ更新され、コード（`McUiPalette` / `McGuiChrome`）と 1:1 一致している。
- [x] 変更モジュール単体テスト全 PASS（196/196: client 130/130 + fabric 66/66、`compileClientBotJava` PASS、`--rerun-tasks`）＋ `BOT_HITS=0`（[2026-12-05-B-147-gradle-test.log](../audits/2026-12-05-B-147-gradle-test.log)）。
- [x] 独立パトロール（Gemini 4 Neon）Round 2 が **PASS（P0: 0 / P1: 0 / P2: 2）**（[2026-12-05-B-147-patrol.md](../audits/2026-12-05-B-147-patrol.md)）。
- [x] 実 Minecraft 26.2 クライアント自動テスト `real-client-test.ps1 -Scenario shop-ui-v2`（予約キュー経由 `slot-2`）が **2 回連続 PASS（`fuguErrors=0`・`旧GUI` 不在検証 PASS・SHA-256 復元一致）**（[2026-12-05-B-147-verification.md](../audits/2026-12-05-B-147-verification.md)）。
- [x] 実クライアント OpenGL スクショ 6 枚の独立目視 Visual QA（Gemini 4 Neon `read_only`）Round 2 が **PASS（P0: 0 / P1: 0 / P2: 3）** かつ案C モックと高忠実一致している（[2026-12-05-B-147-visual-qa.md](../audits/2026-12-05-B-147-visual-qa.md)）。
- [x] `merge` リース経由で `main` へ統合・`STATUS.md` / `NEXT-CONTEXT.md` 更新・検証用 `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` 更新（バックアップ付き）・worktree 片付け完了。本番 `26.2 - コピー` 完全未変更。
