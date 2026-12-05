# B-151 検証ログ（残り 6 商人 3D 刷新 Phase 2 ＋ショップ下ヒント撤去＋商人 AI Sarashina 切替）

- **検証日**: 2026-12-05
- **ブランチ**: `feat/b151-traders-v2-sarashina`（並列隔離 worktree `b151-traders-v2-sarashina`）
- **最終判定**: **CLOSED PASS**（単体 262/262 PASS、6 体プレビュー QA PASS、独立パトロール PASS、実機 2 連続 PASS、OpenGL 8 枚 Visual QA PASS）

---

## 1. 実装サマリ

- **計画書**: [docs/batches/B-151-TRADER-PHASE2-6MODELS-SARASHINA-AI.md](../batches/B-151-TRADER-PHASE2-6MODELS-SARASHINA-AI.md)
- **残り 6 商人の v2 3D キャラデザ刷新（全 9 商人 v2 統一）**:
  - `distribution/spikes/villager-traders/v2/generate_v2_traders.py` へ `weapons`(38c) / `armor`(38c) / `food`(40c) / `ores`(41c) / `magic`(41c) / `blocks`(39c) を追加し、BetterModel 4.10 `.bbmodel`（埋込 128×128 PNG・`idle` アニメ付き）・Companion 3D JSON・128×128 RGBA PNG を単一ソース生成（既存 3 商人 `general` / `blackmarket` / `potion` は無変更維持）。
- **ショップ左ドック下ヒント撤去**:
  - `ShopLayoutMath` で `dockHintH = 0`（空いた +12px を 3D 屋台ステージへ還元）、`TraderShopScreen` から `renderDockHint` を完全撤去（3D ドラッグ回転・値切り機能自体はそのまま維持）。
- **商人 AI を Sarashina API へ切替**:
  - `fugu-villager-bridge/src/main/resources/config.yml`・`TraderHaggleRules.HaggleConfig`・`TraderAiClient` を **`https://api.sarashina.ai/v1`** / **`sarashina3-nano`** / **`sarashina-api-key.txt`**（＋環境変数 `SARASHINA_API_KEY` フォールバック）へ切替。
  - Sarashina 厳格互換: `max_completion_tokens: 512`、禁止フィールド（`max_tokens`/`temperature`/`logprobs`/`stream_options`）非送信、`reasoning_effort` は思考モデル（名前に `thinking` を含む場合）かつ有効値時のみ送信、HTTP 429 `Retry-After` 数字サニタイズ、キー不在・エラー時は性格別フォールバック。

---

## 2. クリーンビルド・単体テスト・JAR 隔離

- **実行コマンド**: `:fugu-villager-bridge:test :fugu-villager-bridge:jar :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon`
- **ログ**: [2026-12-05-B-151-gradle-test.log](2026-12-05-B-151-gradle-test.log)
- **単体テスト結果**: **262 / 262 PASS**（failures=0, errors=0, skipped=0）
  - `:fugu-villager-bridge:test`: **63 / 63 PASS**（16 ファイル）
  - `:fugu-companion-client:test`: **132 / 132 PASS**（31 ファイル）
  - `:fugu-companion-fabric:test`: **67 / 67 PASS**（11 ファイル）
  - `:fugu-companion-fabric:compileClientBotJava`: **BUILD SUCCESSFUL**
- **生成 JAR**:
  - `FuguCompanion-0.1.6-S9.jar`（936,479 bytes / SHA-256 `091BC617CAE6CB37D900FCA0C172485B0A53DB7B95603DE850F0963576D9CB48` / **`BOT_HITS=0`・`JIJ_BOT_HITS=0`**）
  - `FuguVillagerBridge-0.1.0-VILLAGER.jar`（316,329 bytes / SHA-256 `6B567451CBD1C2107E2C3A6174DE3511BE926B2DCCEA6219468066FDBB3FF186` / **`BOT_HITS=0`**）

---

## 3. 実 Minecraft 26.2 クライアント試験（2 回連続 PASS）

| 回 | スロット | ランディレクトリ | Exit | reportPass | screenshots | fuguErrors | properties / ops 復元 SHA-256 | リース解放 |
|---|---|---|---|---|---|---|---|---|
| Run 1 | `slot-2` | `20261205-230749-slot-2-p37064-shop-ui-v2` | `0` | `True` | `8` | `0` | `match=True` / `match=True` | 解放済み |
| Run 2 | `slot-2` | `20261205-230909-slot-2-p34664-shop-ui-v2` | `0` | `True` | `8` | `0` | `match=True` / `match=True` | 解放済み |

※ 検証スロットでは `sarashina-api-key.txt` 未配置のためオフライン性格別フォールバックがエラー 0 件で動作。実運用でライブ Sarashina AI 応答を使う際は `plugins/FuguVillagerBridge/sarashina-api-key.txt` 配置または環境変数 `SARASHINA_API_KEY` を設定する。

### コミット済み OpenGL 実機エビデンス（Run 2・全 8 枚）

- [01-shop-ui-pokke-buy.png](2026-12-05-B-151-evidence-shots/real-client-shop-ui-v2/01-shop-ui-pokke-buy.png)
- [02-shop-ui-pokke-haggle-deal.png](2026-12-05-B-151-evidence-shots/real-client-shop-ui-v2/02-shop-ui-pokke-haggle-deal.png)
- [03-shop-ui-zan-blackmarket-sell.png](2026-12-05-B-151-evidence-shots/real-client-shop-ui-v2/03-shop-ui-zan-blackmarket-sell.png)
- [04-shop-ui-lila-potion-extreme.png](2026-12-05-B-151-evidence-shots/real-client-shop-ui-v2/04-shop-ui-lila-potion-extreme.png)
- [05-shop-ui-hub-9traders.png](2026-12-05-B-151-evidence-shots/real-client-shop-ui-v2/05-shop-ui-hub-9traders.png)
- [06-world-3-redesigned-traders.png](2026-12-05-B-151-evidence-shots/real-client-shop-ui-v2/06-world-3-redesigned-traders.png)
- [07-shop-ui-garudo-weapons.png](2026-12-05-B-151-evidence-shots/real-client-shop-ui-v2/07-shop-ui-garudo-weapons.png)
- [08-world-6-new-redesigned-traders.png](2026-12-05-B-151-evidence-shots/real-client-shop-ui-v2/08-world-6-new-redesigned-traders.png)

---

## 4. 独立監査結果

- **独立パトロール（`agy-neon`）**: **PASS（`P0: 0 / P1: 0 / P2: 2`）** — [2026-12-05-B-151-patrol.md](2026-12-05-B-151-patrol.md)
- **独立マルチモーダル Visual QA（`gemini-4-neon-high`）**: **PASS（6 体プレビュー `P0:0/P1:0/P2:3`・実機 8 枚 `P0:0/P1:0/P2:1`）** — [2026-12-05-B-151-visual-qa.md](2026-12-05-B-151-visual-qa.md)

---

## 5. 安全境界確認

- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`・`distribution/client-installer/pins.json`・`secrets/`・プレイヤー DB は完全未変更。
