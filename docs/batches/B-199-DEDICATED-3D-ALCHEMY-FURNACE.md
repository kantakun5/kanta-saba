# B-199: 専用 3D「禁断の錬金炉」（2×2 大型アトリエ錬金炉・小瓶棚＆魔導書台・動的液色・3D おたま攪拌・薬屋リラ販売）

作成: 2026-12-06  
状態: **CLOSED（完了・全ゲート PASS）**（2026-12-07 完了・設計メモ: [2026-12-06-B-199-design.md](../audits/2026-12-06-B-199-design.md) / 総合検証: [2026-12-07-B-199-verification.md](../audits/2026-12-07-B-199-verification.md)）  
対象モジュール: **`fugu-potions`** / **`fugu-villager-bridge`**（`PotionSoftDep.java` 最小更新）/ **`fugu-companion-fabric`**（`alchemy/` 2 ファイル最小更新）/ `distribution`（3D パック生成・ステージング・テスト）  
ブランチ / worktree: `feat/b199-alchemy-furnace-3d` / `b198-alchemy-furnace-3d`  
レーン ID: `ses-b199-alchemy-3d`

> **2026-12-06 ユーザー確定仕様**:
> 1. **外観テーマ**: 黒鉄×真鍮＋紫炎の魔導釜（鍛造黒鉄の重厚な丸釜・真鍮トリム・4 面発光ルーン・4 本脚・黒曜石＆アメジスト結晶＋紫炎の火床を一体造形）。
> 2. **サイズ＆アトリエ一体造形**: **2×2 ブロック専有の大型アトリエ錬金炉**（左〜中央に魔導大釜、右奥にカラフルな薬瓶が並ぶ 2 段木製＆真鍮の小瓶棚＋吊りランタン、右手前に開いた魔導書台＆乳鉢・すりこぎを一体造形）。
> 3. **動的 3D 演出**: 全 23 種 Fugu 霊薬＋バニラ全 19 種の予測 RGB に応じて釜内液面 3D モデルが無限色リアルタイム変色（MC 26.2 `minecraft:potion` tint）＆沸騰脈動＋攪拌時に 3D 木柄＆真鍮おたまが釜内で回転＋常時紫炎＆泡・ルーン粒子。
> 4. **完全一本化＆入手**: 旧「台座＋バニラ大釜」方式を完全廃止（`B-185` 料理鍋と見た目・仕組みとも 100% 分離）。作業台クラフト（アメジスト×4＋ネザーウォート×2＋ブレイズパウダー×2＋大釜×1）、OP 付与コマンド（`/fugupotion givecauldron` / `/alchemy givecauldron`）、および **薬屋リラでの販売（5,000 コイン・全商人売却不可）** に対応。
> 5. **設置上限**: **1 人 8 基まで**（`config.yml` 設定可・既定 8）。

---

## 1. ゴール / 非ゴール

### ゴール
- バニラ大釜（`WATER_CAULDRON`）への依存を完全に脱却し、`B-182`（Fugu Lounge 3D）と同じ **MC 26.2 `pack_format 88` `item_model`＋内蔵 HTTP 自動配信（`FuguPotions3D.zip`・バニラ＆Companion 共通表示）** で圧倒的存在感の 2×2 専用 3D「禁断の錬金炉」を構築する。
- B-187 で確立した全錬金機能（全 23 種 Fugu 霊薬・MC 26.2 バニラ全 19 種醸造＆強化・Q 投げ込み＆右クリック投入・タイミング攪拌＆自動攪拌・最大 3 本同時生成・濃縮 +30%・錬金ランク＆5,000C コンプ報酬・`FuguAlchemyScreen` 専用 UI）を 100% 維持したまま、専用 3D 錬金炉へ完全移行する。
- 薬屋リラ（`fugu-villager-bridge`）で「禁断の錬金炉」を **5,000 コイン**（買い切り・売却不可）で販売できるようにする。

### 非ゴール
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番プレイヤーデータには触れない。
- `companion-required: false` を厳守する（リソースパック未承諾時でも透明にならない安全フォールバックを維持）。

---

## 2. 完了条件

- [x] Art Director 3D プレビュー Visual QA（Gate #1）**PASS（P0=0 / P1=0）**（[2026-12-06-B-199-art-qa.md](../audits/2026-12-06-B-199-art-qa.md) Round 4）。
- [x] 触った全モジュール単体テスト全実行 PASS（4 モジュール 125 スイート / 600 件全緑、`BOT_HITS=0`）。
- [x] 独立コードパトロール（`agy-neon-xhigh`）**PASS（P0=0 / P1=0）**（[2026-12-06-B-199-patrol.md](../audits/2026-12-06-B-199-patrol.md) R1〜R9）。
- [x] 実 Paper 26.2 ライブテスト `b187-alchemy-potions` **連続 5 回 9/9 PASS**＋回帰 `potions` (10/10) / `potion-tuning` (6/6) PASS（`fuguVia=0`、薬屋リラ 5,000C 購入＆売却拒否・日次 5/5 上限・2×2 設置/8 基上限/撤去ゼロロスト・旧台座＆B-185 非反応確認）。
- [x] 実 Fabric クライアント OpenGL `alchemy-ui` 撮影（7/7 枚、`packLoaded=true`, `fuguErrors=0`）＆独立マルチモーダル Visual QA（Gate #2）**PASS（P0=0 / P1=0）**（[2026-12-06-B-199-visual-qa.md](../audits/2026-12-06-B-199-visual-qa.md) Round 5・[実機証跡](../audits/2026-12-07-B-199-evidence-shots/real-client/)）。
- [x] 総合検証レポート作成（[2026-12-07-B-199-verification.md](../audits/2026-12-07-B-199-verification.md)）・本計画書 `CLOSED` 化・`main` 統合＆後片付け完了。
