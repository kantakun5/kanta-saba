# B-151: 残り 6 商人 3D キャラデザ刷新（Phase 2）＋ショップ下ヒント撤去＋商人 AI の Sarashina 切替

- **作成日**: 2026-12-05
- **作業ブランチ / worktree**: `feat/b151-traders-v2-sarashina`（`C:\Users\12100f\.local\share\opencode\worktree\779a04\b151-traders-v2-sarashina`）
- **状態**: **CLOSED PASS（2026-12-05、`main` 統合＆検証クライアント／検証スロット配置完了）**
- **ユーザー確定判断（2026-12-05）**:
  - 残り 6 商人（`weapons` ガルド / `armor` ベルカ / `food` マロン / `ores` ドルガ / `magic` セラ / `blocks` トビ）をポッケ・ザン・リラ同等の v2 立体 3D モデルへ刷新する。
  - ショップ UI 左ドック下端のヒント表記（`3D回転 · 交渉最大-10%` / `3Dドラッグで回転`）を完全撤去し、3D ドラッグ回転や最大値切り幅は明記せずプレイヤーに発見して楽しんでもらう（機能自体は維持）。
  - 商人 AI 受け答え先を Moonshot Kimi から **Sarashina API（`https://api.sarashina.ai/v1/chat/completions`・既定モデル `sarashina3-nano`）** へ切り替え、キーは `plugins/FuguVillagerBridge/sarashina-api-key.txt`（＋環境変数 `SARASHINA_API_KEY` フォールバック）で読み込む。

---

## 1. ゴール / 非ゴール

### ゴール
1. **残り 6 商人の v2 3D モデル刷新（全 9 商人 v2 統一）**:
   - 単一ソース生成器 `distribution/spikes/villager-traders/v2/generate_v2_traders.py` へ以下 6 商人の高密度立体設計（各 35〜48 キューブ・128×128 Box-UV 0 重複・BetterModel 4.10 `.bbmodel`＋`idle` アニメーション＋Companion JSON＋128×128 PNG）を追加する。
     - `weapons`（武器屋ガルド）: 鍛冶師ヘッドバンド/ゴーグル・髭・革エプロン・片肩鉄防具・背負い大剣・腰ハンマー
     - `armor`（防具屋ベルカ）: 鋼サークレット＆編み込みポニーテール・鋼鉄胸当て＆両肩ポールロン・紺タabbard・背負い紋章タワーシールド
     - `food`（食料品マロン）: りんご/麦穂飾り麦わら帽子・栗色ヘア・リネンエプロン＆暖色チュニック・パン＆りんご入り背負い籐かご・腰木べら
     - `ores`（鉱石商ドルガ）: 暖光ヘッドランプ付き坑夫ヘルム・豪快な髭・ティール作業ベスト＆サスペンダー・鉱石満載パック＆背負い鉄ツルハシ
     - `magic`（魔術師セラ）: 銀装飾サークレット＆学士フードマント・銀髪ロング＆丸眼鏡・藍色＆アメジスト魔導司書ローブ・装丁魔導書＆結晶オーブ
     - `blocks`（建築士トビ）: 大工鉢巻き/キャップ・モスグリーン作業ベスト＆工具腰袋・背負い青写真設計図ロール＆木材束
   - 既存 3 商人（`general` / `blackmarket` / `potion`）のジオメトリ・テクスチャ・既存テストは完全無変更維持。
   - 6 商人多角度プレビューシート `preview-v2-6traders.png` を生成し、実機投入前に独立マルチモーダル Art Director Visual QA を通す。
2. **ショップ UI 左ドック下ヒント撤去**:
   - `ShopLayoutMath` で `dockHint` 高さを `0` とし、空いた縦 12px を `modelPreview` ステージ側へ還元。
   - `TraderShopScreen` から `renderDockHint` を完全撤去（3D ドラッグ回転・AI 交渉機能はそのまま維持）。
   - [docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) の左ドック記載を同期。
3. **商人 AI クライアントの Sarashina API 切替**:
   - `fugu-villager-bridge/src/main/resources/config.yml` と `TraderHaggleRules.HaggleConfig.defaults()` を `https://api.sarashina.ai/v1` / `sarashina3-nano` / `sarashina-api-key.txt` / `SARASHINA_API_KEY` へ更新。
   - `TraderAiClient` を Sarashina Chat Completions 厳格互換化（`max_completion_tokens` 対応・禁止パラメータ `max_tokens`/`temperature`/`logprobs` 非送信・思考モデル用 `reasoning_effort` 条件付き送信・環境変数フォールバック・`429`/キー不在時の安全な性格別フォールバック・秘密非出力）。

### 非ゴール
- 交渉の経済数値ルール（下限 Oracle ≥92% / 固定 ≥85%・1 ターン `[-200,+400]` bps・日次上限 `[-300,+1000]` bps・4 ターン上限）の変更。
- プロトコル（`FSH1` / `FSA1`）・ショップ棚レイアウト（5×4＝20 スロット・4 タブ・`旧GUI` 不在）の変更。
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` および `distribution/client-installer/pins.json` の変更。

---

## 2. ロックした判断

1. **標準ボーン＆ピボット契約**: 全 9 商人が `root(0,0,0)` / `body(0,10,0)` / `head(0,22,0)` / `right_arm(6,22,0)` / `left_arm(-6,22,0)` / `right_leg(2,10,0)` / `left_leg(-2,10,0)` を厳守し、`TraderBbModelLoader.applyPose` と BetterModel `idle` が全 9 人で崩れず動作する。
2. **Sarashina 400 防止**: `sarashina3-nano` 等の非思考モデルに対して `reasoning_effort` を決して送らない（モデル名に `thinking` を含む場合のみ設定値を送信）。`max_tokens`・`logprobs`・`temperature` は一切送らない。
3. **秘密保護**: `sarashina-api-key.txt` や `SARASHINA_API_KEY` の中身をログ・例外・テスト出力・git へ一切出さない。検証スロットにキー未配置時はオフライン性格別フォールバックがエラー 0 件で動作することを保証する。
4. **並列作業規律**: 作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集せず、全検証＆独立パトロール＆Visual QA PASS 後に `merge` リース経由で `main` へ統合する。

---

## 3. レーン分割（ファイル完全非重複）

- **Lane A（6 商人 3D モデル刷新）**: `distribution/spikes/villager-traders/v2/generate_v2_traders.py`、v2 `.bbmodel`/`.png`/プレビュー、`fugu-companion-fabric/src/client/resources/assets/fugu-companion/{models,textures}/traders/{weapons,armor,food,ores,magic,blocks}.*`、`TraderBbModelLoaderTest.java`。
- **Lane B（Sarashina AI 切替＋下ヒント撤去＋Bot 検証拡張）**: `fugu-villager-bridge/.../{TraderHaggleRules,TraderAiClient}.java`、`config.yml`、`TraderAiClientTest.java`、`ShopCompanionBridgeTest.java`、`ShopLayoutMath.java`、`ShopLayoutMathTest.java`、`TraderShopScreen.java`、`ShopUiV2BotScenario.java`、`docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`。

---

## 4. 完了条件（Definition of Done）

- [x] 新規 6 商人の多角度プレビュー（`preview-v2-6traders.png`）が独立 Art Director Visual QA PASS（`P0: 0 / P1: 0 / P2: 3`）（[2026-12-05-B-151-visual-qa.md](../audits/2026-12-05-B-151-visual-qa.md)）。
- [x] 変更全モジュール単体テスト全 PASS（262/262: villager 63/63 + client 132/132 + fabric 67/67、`compileClientBotJava` PASS、`--rerun-tasks`）＋ `BOT_HITS=0`（[2026-12-05-B-151-gradle-test.log](../audits/2026-12-05-B-151-gradle-test.log)）。
- [x] 独立パトロール（`agy-neon`）PASS（`P0: 0 / P1: 0 / P2: 2`）（[2026-12-05-B-151-patrol.md](../audits/2026-12-05-B-151-patrol.md)）。
- [x] 検証スロットへ最新 `FuguVillagerBridge` JAR・6 商人 `.bbmodel`/`.png` を反映し、`real-client-test.ps1 -Scenario shop-ui-v2`（予約キュー `slot-2`）が **2 回連続 PASS（`fuguErrors=0`・8 枚撮影・SHA-256 復元一致）**（[2026-12-05-B-151-verification.md](../audits/2026-12-05-B-151-verification.md)）。
- [x] 実クライアント OpenGL スクショ全 8 枚の独立マルチモーダル Visual QA（`gemini-4-neon-high`）が **PASS（`P0: 0 / P1: 0 / P2: 1`）**（[2026-12-05-B-151-visual-qa.md](../audits/2026-12-05-B-151-visual-qa.md)）。
- [x] `merge` リース経由で `main` 統合・`STATUS.md` / `NEXT-CONTEXT.md` 更新・検証クライアント Mod 配置（バックアップ付き）・worktree 片付け完了。本番 `26.2 - コピー` 完全未変更。

---

## 5. 追記（2026-12-06: Sarashina API キー既定パスを `ai-worker/` へ統一）

- ユーザー判断（2026-12-06）により、`fugu-villager-bridge` の既定 `api-key-file` を `../../ai-worker/sarashina-api-key.txt`（＝`<サーバー直下>/ai-worker/sarashina-api-key.txt`）へ変更。
- 探索優先順: (1) `config.yml` 指定パス（既定 `../../ai-worker/sarashina-api-key.txt`） → (2) `plugins/FuguVillagerBridge/sarashina-api-key.txt` → (3) 環境変数 `SARASHINA_API_KEY`。
- 検証 3 スロット（`slot-1` / `slot-2` / `slot-3`）へ更新済み `FuguVillagerBridge-0.1.0-VILLAGER.jar`・`config.yml`・`ai-worker/sarashina-api-key.txt.example` を反映（本番 `26.2 - コピー` 完全未変更）。
