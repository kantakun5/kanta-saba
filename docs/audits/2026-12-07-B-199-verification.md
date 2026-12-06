# B-199 総合検証レポート（専用 3D「禁断の錬金炉」2×2 大型アトリエモデル）

- **実施日**: 2026-12-07
- **対象バッチ**: [B-199-DEDICATED-3D-ALCHEMY-FURNACE.md](../batches/B-199-DEDICATED-3D-ALCHEMY-FURNACE.md)（`feat/b199-alchemy-furnace-3d` / `ses-b199-alchemy-3d`）
- **最終判定**: **全ゲート PASS（`P0=0 / P1=0`）・`main` 統合承認済み**

---

## 1. 実装サマリー

1. **専用 2×2 3D アトリエ錬金炉モデル＆リソースパック (`FuguPotions3D.zip`)**
   - Python 単一ソース生成器 [generate_alchemy_models.py](../../distribution/spikes/alchemy-models/generate_alchemy_models.py) ＋パックビルドスクリプト [build-potions-resourcepack.ps1](../../distribution/scripts/build-potions-resourcepack.ps1)。
   - MC 26.2 (`min_format=88, max_format=88`) 向け 5 モデル・6 カスタムテクスチャ・17 エントリ（SHA-1: `947f7d678b38b95cd3184d0c6fbeff99eabb254f`, `23,594 B`）：
     - `alchemy_furnace_body`（200 要素：黒鉄×真鍮八角釜・紫発光ルーン 4 面・4 本獣脚＆金爪・黒曜石＆アメジスト火床・2 段オーク＆真鍮ポーション棚 7 瓶＆吊りランタン・斜め書見台＆開いた魔導書＆石乳鉢・すりこぎ）
     - `alchemy_furnace_liquid`（16 要素・`minecraft:potion` `tintindex: 0` 動的無限色液面＋渦テクスチャ）
     - `alchemy_furnace_flame`（4 要素・炉底常時紫炎）
     - `alchemy_ladle`（17 要素・攪拌中回転 3D 真鍮＆木柄おたま）
     - `alchemy_furnace_item`（40 要素・手持ち/GUI 用 3D ミニアイコン）
   - [stage-prod-26.2.ps1](../../distribution/scripts/stage-prod-26.2.ps1) に `resourcepacks/FuguPotions3D.zip` ステージングを追加。
2. **サーバー本体 (`fugu-potions`)**
   - `PotionResourcePackService`: 内蔵 HTTP 自動配信（ポート自動解決 `1123→8169 / 1124→8269 / 1125→8369`、UUID `fugu-potions-pack-v1`、`required: false`）。MC 26.2 `ServerPackManager#onDownload` の兄弟パック失敗時 `DISCARDED` 一括破棄に対して 1 セッション最大 1 回・30 tick 後単独再送する耐障害リカバリを実装。
   - `AlchemyFurnaceGeometry` / `AlchemyFurnaceVisuals` / `AlchemyCauldronStore` / `AlchemyCauldronManager` / `AlchemyCauldronListener`: 2×2 専有設置（`BARRIER×4`＋`ItemDisplay×3`＋`Interaction×1`＋1 人 8 基上限・床破壊保護・エンティティ衝突保護・Shift+左クリック素材返却→2 回目回収ゼロロスト・旧台座＆B-185 料理鍋完全分離・全 23 種 Fugu＋19 種バニラ動的 RGB 液面・高コントラスト色分け ActionBar 攪拌ゲージ・Paper 26.2 `Particle.DRAGON_BREATH` `Float` 引数対応）。
3. **薬屋リラ販売＆売却拒否 (`fugu-villager-bridge`)**
   - `PotionCatalog`・`PotionSoftDep`・`ShopCompanionBridge`・`TraderEnchantments`: 薬屋リラで「禁断の錬金炉」を **5,000 コイン**（買い切り）で販売し、クラフト→売却ループ防止のため全村人商人（`FuguPotions` 停止時含む）で売却拒否。
4. **Companion UI (`fugu-companion-fabric`)**
   - `FuguAlchemyScreen`: `禁断の錬金炉`・2×2・`7m内` 文言統一およびガイド 3 ステップの自動折り返し表示（`drawWrappedLines`・省略 0）。
   - `AlchemyUiBotScenario`: MC 26.2 実クライアント OpenGL 7 カット自動撮影＆厳格 `packLoaded=true`／全 4 マス AIR＆0 エンティティ撤去検証。

---

## 2. ゲート別検証結果

| ゲート | 実施内容 | 結果 | 監査記録 |
|---|---|---|---|
| **Gate #1 Art Director QA** | 3D モデル・6 テクスチャ・`preview-alchemy-furnace-3d.png`・ZIP 整合性（Round 1〜4、`gemini-4-neon-high` `read_only` 直接目視） | **PASS (`P0=0, P1=0, P2=1`)** | [2026-12-06-B-199-art-qa.md](2026-12-06-B-199-art-qa.md) |
| **単体テスト＆ビルド（4 モジュール）** | `:fugu-potions` (8 suites / 58)・`:fugu-villager-bridge` (19 / 100)・`:fugu-companion-client` (65 / 300)・`:fugu-companion-fabric` (33 / 142)＋`compileClientBotJava`＋`jar` | **PASS（125 スイート / 600 件、fail=0, err=0, skip=0、`BOT_HITS=0`）** | 本レポート |
| **独立コードパトロール（R1〜R9）** | `agy-neon-xhigh` によるフルレビュー＋全修正差分パトロール | **PASS (`P0=0, P1=0, P2=1`)** | [2026-12-06-B-199-patrol.md](2026-12-06-B-199-patrol.md) |
| **実 Paper 26.2 ライブテスト** | `slot-2` にて `b187-alchemy-potions` 連続 5 回 9/9 PASS（うち最終 JAR 検証含・6 回目は 5/5 日次購入上限の正常作動を確認）＋既存回帰 `potions` (10/10)・`potion-tuning` (6/6) | **PASS（`fuguVia=0`、`properties`/`ops` バイト一致、`viaJarsRemoved=true`）** | `slot-2` 証跡 JSON 記録済 |
| **実 Minecraft 26.2 Fabric OpenGL** | `real-client-test.ps1 -Scenario alchemy-ui`（`slot-2`、`20261207-015233-slot-2-p36340-alchemy-ui`） | **PASS（7/7 枚、`packLoaded=true`、`fuguErrors=0`、`cleanup=PASS`）** | [curated real-client shots](2026-12-07-B-199-evidence-shots/real-client/) |
| **Gate #2 独立ビジュアル QA（R1〜R5）** | `agy-neon-xhigh`＋`gemini-4-neon-high` (`read_only`) による実機 OpenGL 全 7 カット直接マルチモーダル目視審査 | **PASS（7/7 枚、`P0=0, P1=0, P2=4`、`05b` は `P0/P1/P2=0`）** | [2026-12-06-B-199-visual-qa.md](2026-12-06-B-199-visual-qa.md) |

---

## 3. キュレーション済み実機 OpenGL 証跡スクリーンショット

保存先: [docs/audits/2026-12-07-B-199-evidence-shots/real-client/](2026-12-07-B-199-evidence-shots/real-client/)
1. `01-dex.png` — 錬金図鑑タブ（Fugu 23 種・発見済 4 種・`禁断の錬金炉` 表記）
2. `02-vanilla.png` — 通常醸造タブ（バニラ 19 種・動的液色連動・強化切替）
3. `03-active.png` — 発動中エフェクトタブ（`虹色オーラの霊薬`・ゲージ・解除ボタン）
4. `04-cauldron.png` — 炉状況タブ（`7m内・2/6`・`2×2`・ガイド全文折り返し表示）
5. `05-world-furnace.png` — 実ワールド 2×2 専用 3D 禁断の錬金炉（黒鉄×真鍮・紫ルーン・4 本獣脚接地・紫炎・赤系動的渦液面・2 段棚 7 瓶＆吊りランタン・魔導書＆乳鉢＆アメジスト結晶・4 行ホログラム）
6. `05b-world-furnace-stir.png` — 攪拌中状態（3D 真鍮＆木柄おたま液面浸漬＋左右分離浮遊 2 素材＋高コントラスト色分け ActionBar タイミングゲージ）
7. `06-world-effects.png` — `rainbow_aura` 斜め 7 色虹リボン＋Glowing `decoy_clone` 分身演出（錬金炉非混入）

---

## 4. 本番反映時の運用メモ（非ブロッキング P2-4）

- 本番サーバーへステージングする際は `stage-prod-26.2.ps1` で `FuguPotions.jar`・`FuguVillagerBridge.jar`・`resourcepacks/FuguPotions3D.zip` を一括配置し、外部インターネット越しにプレイするプレイヤー向けに `plugins/FuguPotions/config.yml` の `resource-pack.public-base-url`（および公開ポート開放 / トンネル）を既存の `FuguLounge` / `FuguGacha` と同様に設定してください（未設定時は LAN IP 自動解決）。
- 最終的なプレイ感・見た目の主観承認はユーザー実機確認に委ねます。
