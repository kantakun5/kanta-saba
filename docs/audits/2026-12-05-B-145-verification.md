# B-145 検証結果: ショップ専用 2 ペイン Companion 3D UI・AI 自由テキスト値切り・代表 3 商人 3D キャラデザ刷新（試作フェーズ）

- **検証日**: 2026-12-05
- **判定**: **PASS（試作フェーズ完了 — 残り 6 人の 3D キャラデザ展開はユーザー目視確認待ち）**
  - 統一クリーン単体テスト（`--rerun-tasks`）: **244/244 全 PASS（失敗 0・エラー 0・スキップ 0）** — [2026-12-05-B-145-gradle-test.log](2026-12-05-B-145-gradle-test.log)
    - `fugu-companion-client`: 119/119 PASS
    - `fugu-villager-bridge`: 59/59 PASS
    - `fugu-companion-fabric`: 66/66 PASS（`compileClientBotJava` PASS）
  - Companion 本番 JAR 汚染チェック: `FuguCompanion-0.1.6-S9.jar`（164 エントリ）**`BOT_HITS=0`**
  - 独立パトロール（Gemini 4 Neon）:
    - Patrol A（サーバー・プロトコル契約 Lane B）: Round 3 **完全 PASS（P0: 0 / P1: 0 / P2: 0）** — [patrol-server](2026-12-05-B-145-patrol-server.md)
    - Patrol B（クライアント Lane C・Lane A 整合）: Round 2 **完全 PASS（P0: 0 / P1: 0 / P2: 0）** — [patrol-client](2026-12-05-B-145-patrol-client.md)
  - 3D プレビューシート独立目視 Visual QA（Gemini 4 Neon `read_only`）: Round 2 **PASS**（代表 3 商人 4 角度すべて破綻ゼロ）— [preview-v2-3traders.png](../../distribution/spikes/villager-traders/v2/preview-v2-3traders.png)
  - 実 Minecraft 26.2 クライアント自動テスト `shop-ui-v2`（`distribution/scripts/real-client-test.ps1`・OpenGL 実描画＋ライブ Kimi AI 接続）: **2 回連続 PASS（`fuguErrors=0`・スクショ 6 枚・`properties`/`ops` SHA-256 復元一致）**
    - Run 1 (`20261205-165325-shop-ui-v2`): `EXIT 0`, `reportPass=True`, ライブ Kimi AI `trader ai ok trader=general latencyMs=6436`（`turns=1 haggleBps=100 emotion=DEAL`）
    - Run 2 (`20261205-165918-shop-ui-v2`): `EXIT 0`, `reportPass=True`, ライブ Kimi AI `trader ai ok trader=general latencyMs=8818`（`turns=1 haggleBps=50 emotion=DEAL`）
  - 実クライアント OpenGL スクショ 6 枚 独立目視 Visual QA（Gemini 4 Neon `read_only`）: Round 2 **PASS（P0: 0 / P1: 0 / P2: 1 任意 polish）**
  - 非 Companion フォールバック（mineflayer バニラチェスト GUI 回帰・`live-test.ps1`）:
    - `b142-shop-unification`: **PASS（6/6・`fuguVia=0`）**
    - `trader-progression`: **PASS（8/8・`fuguVia=0`）**
- **本番サーバー (`C:\Users\12100f\Desktop\26.2 - コピー`)**: **完全未変更**（`plugins` 最新更新 `FuguRpg.jar@2026-08-21 21:29:06` 維持）
- **残留環境チェック**: `PORT1123=0` / `MARKER=False` / `VIA=0` / `JAVAW_COUNT=0`

---

## 1. 実装サマリ

| レーン | 主な追加・変更ファイル | 内容 |
|---|---|---|
| **Lane A（単一ソース 3D キャラデザ刷新）** | `distribution/spikes/villager-traders/v2/generate_v2_traders.py`, `models/{general,blackmarket,potion}.bbmodel`, `fugu-companion-fabric/.../models/traders/*.json`, `textures/traders/*.png` | 代表 3 商人（ポッケ 41 cubes / ザン 38 cubes / リラ 37 cubes）を 128×128 RGBA 陰影テクスチャ＋`idle` アニメ付き BetterModel `.bbmodel` と Companion JSON へ単一ソース同時生成。残り 6 商人も共通 3D ジオメトリ＋既存テクスチャを同梱し全 9 人の 3D 描画を保証 |
| **Lane B（契約・サーバー橋渡し・AI 自由交渉）** | `fugu-companion-client/.../shop/{ShopSnapshot,ShopAction,ShopProtocolCodec,ShopClientState,TraderModelSpec,ShopLayoutMath}.java`, `fugu-villager-bridge/.../{ShopCompanionBridge,ShopWireCodec,TraderHaggleRules,TraderHaggleStore,TraderPersonality,TraderAiClient,TraderHaggleService}.java`, `config.yml`, `traders.yml`, `ShopCommand.java`, `FuguVillagerCommand.java` | 独立チャネル `fugu:shop_s2c`（`FSH1` v1）/ `fugu:shop_c2s`（`FSA1` v1）を追加し凍結プロトコル完全無変更。Kimi `/chat/completions` 非同期クライアント（`../FuguDiscordHub/kimi-api-key.txt` 再利用・`<player_utterance>` 隔離・同時 6 本制限・64KB 上限・オフライン時性格別フォールバック）＋サーバー権威の裁定防止ハード下限（Oracle ≥92%・固定 ≥85%・1 ターン `[-200,+400]` bps・日次累計 `[-300,+1000]` bps・02:00 JST 原子的保存）＋`/shop classic` ＆ `/fuguvillager hagglereset` |
| **Lane C（Companion 2 ペイン 3D UI & 実クライアント Bot）** | `fugu-companion-fabric/.../{ShopNetworking,TraderBbModelLoader,TraderShopScreen,FuguCompanionClient}.java`, `TraderBbModelLoaderTest.java`, `src/clientBot/.../ShopUiV2BotScenario.java`, `distribution/scripts/real-client-test.ps1` | MC 26.2 `GuiGraphicsExtractor.skin(Model.Simple, ...)` と右手系 $R_z(180^\circ)$ 変換により BetterModel と 1:1 一致する 3D プレビュー（360° ドラッグ・視線追従・感情ポーズ）＋機嫌バー＋吹き出しタイプライター＋IME 対応自由入力＆クイックチップ＋右ペイン（9 人ハブ／購入／売却／納品／検索／公式日本語名／取り消し線元価格→ゴールド割引価格）を実装 |

---

## 2. ビルド・配置物 SHA-256 とバックアップ

| 配置先 | ファイル | サイズ | SHA-256 |
|---|---|---:|---|
| 検証 `26.2\plugins\FuguVillagerBridge.jar` | `FuguVillagerBridge-0.1.0-VILLAGER.jar` | 313,974 B | `6D78825AEA128E550628475C4B0BDAB6ECC6C49AFD806B66DA684FCF484548FE` |
| `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` | `FuguCompanion-0.1.6-S9.jar`（`BOT_HITS=0`） | 881,234 B | `8182206EAF8E80E8E6E239AE996415A8915C9B6B8E3E630DD20644AC65B2A8C2` |
| 検証 `26.2\client-mods\FuguCompanion-B145-shop-ui.jar` | 同上アーカイブコピー | 881,234 B | `8182206EAF8E80E8E6E239AE996415A8915C9B6B8E3E630DD20644AC65B2A8C2` |
| 検証 `26.2\plugins\BetterModel\models\` | `general.bbmodel`, `blackmarket.bbmodel`, `potion.bbmodel`（＋`.png`） | — | `BetterModel model keys` に 3 種すべてロード確認済み |

- **退避バックアップ**:
  - サーバー側旧 JAR / `config.yml` / `traders.yml` / 旧 BetterModel `blackmarket`・`potion`: `C:\Users\12100f\Desktop\26.2\plugin-backups\20261205-pre-b145\`
  - クライアント旧 Mod: `%APPDATA%\.minecraft\mods-backup\FuguCompanion-0.1.6-S9-before-b145.jar`

---

## 3. 実 Minecraft 26.2 クライアント OpenGL スクリーンショット証跡（6 枚・Round 2 Visual QA PASS）

1. [01-shop-ui-pokke-buy.png](2026-12-05-B-145-evidence-shots/real-client-shop-ui-v2/01-shop-ui-pokke-buy.png) — 旅商人 ポッケ 2 ペイン購入画面（新 3D モデル・公式日本語アイテム名・ロック品 `要Lv.1〜3` 表示）
2. [02-shop-ui-pokke-haggle-deal.png](2026-12-05-B-145-evidence-shots/real-client-shop-ui-v2/02-shop-ui-pokke-haggle-deal.png) — ライブ Kimi AI 自由交渉成立画面（「ボクの常連なら特別に、まとめ買いで1%引きにしよう！」・商談成立バッジ・購入可能全カードで取り消し線元価格→ゴールド割引価格）
3. [03-shop-ui-zan-blackmarket-sell.png](2026-12-05-B-145-evidence-shots/real-client-shop-ui-v2/03-shop-ui-zan-blackmarket-sell.png) — 闇市 ザン 売却画面（新 3D フード＆単眼鏡モデル・エンチャント査定ツールチップ `+¥1,006.00`）
4. [04-shop-ui-lila-potion-extreme.png](2026-12-05-B-145-evidence-shots/real-client-shop-ui-v2/04-shop-ui-lila-potion-extreme.png) — 薬屋 リラ 極端ポーション画面（新 3D 魔女帽＆腰ポーション瓶モデル・全 12 種極端ポーション・暖色ゴールド残高統一）
5. [05-shop-ui-hub-9traders.png](2026-12-05-B-145-evidence-shots/real-client-shop-ui-v2/05-shop-ui-hub-9traders.png) — 全 9 商人ハブ 3×3 画面（ハブ時は左交渉入力・クイックチップ・タブを適切にミュート／無効化・ポッケの交渉割引ホバー反映）
6. [06-world-3-redesigned-traders.png](2026-12-05-B-145-evidence-shots/real-client-shop-ui-v2/06-world-3-redesigned-traders.png) — ワールド内 BetterModel 刷新 3 商人並び（リラ・ザン・ポッケが左ペイン 3D 表示と 1:1 完全一致、紫黒テクスチャ欠損ゼロ）

---

## 4. 次フェーズ引き継ぎ事項（ユーザー確認後）

1. **残り 6 商人の 3D キャラデザ展開（B-145 Phase 2）**: 代表 3 人（ポッケ・ザン・リラ）の方向性に OK が出次第、`weapons`（ガルド）・`armor`（ベルカ）・`food`（マロン）・`ores`（ドルガ）・`magic`（セラ）・`blocks`（トビ）の 6 人を同一パイプラインで刷新展開する。
2. **軽微な任意 Polish（Round 2 Visual QA P2: 1 件）**: `03` 売却カード上の `+300.00` 等に `¥` 記号を補う小改修（Phase 2 で併せて反映可能）。
3. **本番反映・git コミット**: いずれもユーザー承認後のみ実施（コミット時は `distribution/resourcepack/FuguGachaTickets.zip` を必ず除外）。
