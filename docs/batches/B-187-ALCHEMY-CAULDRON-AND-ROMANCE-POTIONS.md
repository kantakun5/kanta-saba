# B-187: 禁断の錬金釜＆ロマンポーション大幅拡張（`fugu-potions` 単独拡張）

作成: 2026-12-06  
完了: 2026-12-06  
状態: **CLOSED（ALL GATES PASS）**（設計メモ: [2026-12-06-B-187-design.md](../audits/2026-12-06-B-187-design.md) / 総合検証: [2026-12-06-B-187-verification.md](../audits/2026-12-06-B-187-verification.md)）  
対象モジュール: **`fugu-potions` ＋ `fugu-companion-client` / `fugu-companion-fabric`**（新パッケージ `alchemy` 隔離＋`FuguCompanionClient.java` 最小フック・ユーザー並列許可取得済み）  
ブランチ / worktree: `feat/b187-alchemy-romance-potions` / `b187-alchemy-romance-potions`  
レーン ID: `ses-b187-potions`

> **2026-12-06 ユーザー確定仕様反映**:
> 1. §2.1 新 10 種は計画値どおり採用・全 10 種を薬屋リラでも販売（`shop-price > 0`）。
> 2. 禁断の錬金釜は **専用台座（`MAGMA_BLOCK` / `AMETHYST_BLOCK` / `CRYING_OBSIDIAN`）＋水入り大釜** および **専用設置アイテム「禁断の錬金釜」** の両方に対応（`B-185` 焚き火＋大釜と 100% 競合回避）。
> 3. **普通の醸造台と完全同等のバニラ全ポーション醸造＋強化** に加え、Fugu 全 23 種の **投げ込み（Q/右クリック）＋3D 浮遊 Display＋タイミングかき混ぜ（棒/ブレイズロッド/空き手・最大 3 本同時完成・濃縮ボーナス）** を実装。
> 4. GUI はチェスト風ではなく **専用 Companion UI（`FuguAlchemyScreen`・`FAL1`/`FAK1` v1・`MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠・4 タブ＋ライブ 2D 沸騰釜ステージ）** を構築（`companion-required: false` 維持）。

---

## 1. ゴール / 非ゴール

### ゴール
- 既存の極端ポーション 13 種（`amplify` / `low_gravity` / `high_gravity` / `shrink` / `grow` / `dealt_up` / `taken_up` / `food_double` / `food_half` / `poop_smell` / `poop_slip` / `fov_wide` / `fov_narrow`）および薬屋リラとの `PotionItemService` 連携を **100% 後方互換維持** したまま、`fugu-potions` を一気に強化する。
- 実用＆ロマンあふれる **新ポーション 10 種**（計 23 種）を追加し、大釜で素材を煮込んで作る **「禁断の錬金釜」** と、全 23 種の効果・レシピ・自分の錬金ランクを確認できる **54 枠 `/alchemy` 図鑑＆調合 GUI** を実装する。

### 非ゴール（このバッチでやらないこと）
- `fugu-villager-bridge` / `fugu-combat` / `fugu-raid` / `fugu-command-hub` / `fugu-companion-*` 等、他モジュールのコードは一切編集しない（既存 `PotionItemService` 経由で店売り許可分は自動連携、大釜限定品は `shop-price: 0` で自動除外される）。
- 無敵化・壁抜け・他人の保護領域破壊・レイドギミック破壊につながる効果は絶対に実装しない。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番プレイヤーデータには触れない。

---

## 2. 仕様案と数値テーブル（提案値：着手前にユーザー最終確認）

### 2.1 新規ポーション 10 種（既存 13 種＋新規 10 種＝全 23 種）
| # | ID (`PotionKind`) | 日本語名 | 効果（安全ガード込み） | 既定秒数 | 錬金素材（大釜/醸造） | 店売り価格案 |
|---|---|---|---|---:|---|---:|
| 1 | `magnet` | **回収マグネットの霊薬** | 半径 8m 以内の地上ドロップアイテムを足元へ穏やかに吸い寄せ（他人のピックアップ遅延中アイテムは除外） | 60s | `redstone_block` ＋ `iron_ingot` | 300 コイン |
| 2 | `ore_sonar` | **鉱脈ソナーの霊薬** | 4 秒ごとに半径 12m の最寄り希少鉱石（ダイヤ/エメラルド/古代の残骸/金）への方角＆距離を ActionBar＋粒子トレイルで案内 | 45s | `echo_shard` ＋ `glowstone_dust` | 450 コイン |
| 3 | `moon_leap` | **月面跳躍の霊薬** | 跳躍力大幅強化（Jump Boost III 相当）＋落下安全距離 +12m（既存の `low_gravity` と棲み分けるハイジャンプ特化） | 60s | `rabbit_foot` ＋ `slime_ball` | 250 コイン |
| 4 | `dash_wind` | **疾風ダッシュの霊薬** | 移動速度 +25%・ステップ高 1.0 ブロック＋スニーク右クリック（素手/任意）で前方小ダッシュ（CD 4 秒・壁貫通なし・レイド安全圏保護） | 45s | `breeze_rod` ＋ `sugar` | 400 コイン |
| 5 | `decoy_clone` | **幻影デコイの霊薬** | 飲用時に自分の位置へ 5 秒間の光る幻影デコイ（`ArmorStand` / PDC 所有・無敵・非干渉）を残し、周囲 10m の通常モブのタゲを逸らしつつ 5 秒間透明化（ボス除外） | 30s | `ender_pearl` ＋ `phantom_membrane` | 500 コイン |
| 6 | `rainbow_aura` | **虹色オーラの霊薬** | 足元と背後に鮮やかな 7 色パーティクル軌跡＋幸運 I（建築・街歩き・スクショ映え枠） | 90s | `prismarine_crystals` ＋ `amethyst_shard` | 200 コイン |
| 7 | `titan_reach` | **巨人の手の霊薬** | ブロック設置・採掘リーチ +2.5m（`BLOCK_INTERACTION_RANGE` 属性、建築・高所作業に超便利。攻撃リーチは不変で PvP/戦闘バランス保護） | 60s | `copper_block` ＋ `spyglass` | 350 コイン |
| 8 | `feather_step` | **氷上疾走の霊薬** | 水面直上に立つと足元へ 2 秒間だけ一時氷床（元 `WATER` ソースのみ復元・溶岩不可・チェスト/建築非破壊）を展開し水上を走れる | 45s | `blue_ice` ＋ `feather` | 350 コイン |
| 9 | `double_xp` | **知恵の霊薬** | 効果中のバニラ経験値オーブ取得量を **1.5 倍** に増加（上限クランプ付き・無限増殖防止） | 90s | `lapis_block` ＋ `experience_bottle` | 500 コイン |
| 10 | `mystery_brew` | **禁断の闇鍋ポーション** | 全 22 種（既存 13＋新規 9）からランダムに **2 効果** が同時発動する完全ネタ＆ロマン枠（大釜調合または高額購入） | 45s | `dragon_breath`（または大釜で任意 3 素材投入） | 600 コイン（大釜限定も可） |

### 2.2 禁断の錬金釜（大釜調合システム）
- **発動条件**: 点火中の `CAMPFIRE` または `SOUL_CAMPFIRE` の上に置いた水入り `WATER_CAULDRON` を **スニーク＋右クリック（ガラス瓶または空き手）** すると錬金調合 GUI（27 枠）が開く（大釜の水位を 1 段階消費、空になったら水バケツで補充）。※ `B-185`（料理鍋）は通常右クリック担当のため、操作競合ゼロで共存可能。
- **錬金演出＆濃縮ボーナス**:
  - 調合実行すると紫/緑の沸騰パーティクル＋泡音が発生し、2 秒後に完成ポーションを受け取り（空き枠不足時はドロップ/事前チェックでロスト防止）。
  - 錬金ランク（Lv1 見習い〜Lv10 大錬金術師）が上がるほど、低確率（最大 **25%**）で **「濃縮ポーション」（効果時間 +30%）** が完成！
- **既存醸造台互換**: 既存 13 種の `PotionBrewListener`（醸造台レシピ）はそのまま維持し、新規 10 種は錬金釜＋設定で店売り（`config.yml` `kinds.<id>.shop-price`）の両方に対応。

### 2.3 錬金図鑑＆調合ガイド GUI（`/alchemy`）
- プレイヤー向け新コマンド **`/alchemy`**（エイリアス `/renkin`）を追加し、54 枠 `/menu` 準拠チェスト GUI で以下を一覧表示：
  - 全 23 種のポーション図鑑（発見済み/未発見・効果説明・持続時間・必要素材・店売り価格）。
  - 自分の現在発動中の独自ポーション一覧＆残り秒数・一括解除ボタン（牛乳互換）。
  - 錬金ランク進捗＆コンプ称号（全 23 種調合で称号「禁断の大錬金術師」＋5,000 コイン 1 回限り）。

---

## 3. ロックした判断（契約・互換性・安全制約）

1. **既存 13 種＆`PotionItemService` 完全後方互換**:
   - 既存 `PotionKind` 13 個の `id`・`config.yml` キー・既存 PDC キー・既存 4 テストスイート（`PotionTuningTest` / `PotionTextsTest` / `PotionOfferTest` / `PotionLogicTest`）を 1 件も壊さない。
   - 既存 `config.yml` に新規 10 種のキーが無い環境（本番移行時）でも安全な既定値へフォールバックする。
2. **属性＆一時ブロックの完全後始末（最重要）**:
   - `titan_reach`（`BLOCK_INTERACTION_RANGE`）や `dash_wind`（`STEP_HEIGHT` / `MOVEMENT_SPEED`）は既存 `PotionAttributes` の修飾子管理へ統合し、効果切れ・牛乳飲用・死亡・ログアウト・`onDisable()` で **100% 確実に属性修飾子を除去** する（属性リーク 0）。
   - `feather_step` の一時氷床は元々 `WATER` ソースだった座標のみ変換し、2 秒後および `onDisable()` で **100% `WATER` へ復元** する（レイドワールド・保護地形では安全ガード）。
   - `decoy_clone` の幻影エンティティは PDC 所有タグ＋`setPersistent(false)`＋最大 5 秒自動消滅＋`onDisable()` / `EntitiesLoadEvent` 全掃討で残留 0。
3. **PvP・ボス・レイド安全バランス**:
   - `decoy_clone` はボスエンティティ（`BossSignals` / レイドボス）のタゲを奪わない。
   - `magnet` は `Item#getPickupDelay() > 0` の他者直後ドロップを吸わない。
   - `titan_reach` はブロック操作距離のみ拡張し、攻撃リーチ（`ENTITY_INTERACTION_RANGE`）は変更しない。
4. **永続化**: `plugins/FuguPotions/alchemy-progress.yml`（または SQLite WAL `alchemy.db`、原子的 tmp→replace 保存）でプレイヤー別発見図鑑・錬金ランクを保存。
5. **GUI デザイン**: [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) 準拠（54 枠 `/alchemy` GUI・27 枠錬金釜 GUI、`#3F3F3F` タイトル、非ネオン）。
6. **コマンド設計**: プレイヤー向け `/alchemy [dex|active|clear|help]`（`fugu.potions.use` `default: true`）、既存 OP コマンド `/fugupotion give/clear` は全 23 種対応へ拡張（`fugu.potions.admin` `default: op` 維持）。

---

## 4. 手順 / レーン分割

1. **事前準備**:
   - `fugu-coord.ps1 status` / `check-main-clean` 確認 → 専用 worktree（`wt-b187-potions`, `feat/b187-alchemy-romance-potions`）を作成し `fugu-coord.ps1 lane-register -Session ses-b187-potions -Modules fugu-potions -Batch B-187` を登録。
   - 着手前に §2 の新 10 種効果・秒数・価格・大釜限定有無をユーザーへ確認。
2. **Wave 1 — `PotionKind` 拡張＆属性/一時ブロック安全基盤**:
   - 新規 10 種を `PotionKind` / `PotionOffers` / `PotionTexts` / `PotionTuningConfig` / `config.yml` へ追加（既存 13 種完全互換）。
   - `PotionAttributes` へ `titan_reach` / `dash_wind` のクリーン修飾子管理を追加。
3. **Wave 2 — 新 10 種効果エグゼキュータ＆安全ガード**:
   - `magnet`（pickupDelay 保護）、`ore_sonar`（半径 12m スキャン＋粒子）、`moon_leap`、`dash_wind`（CD 4s＆壁安全）、`decoy_clone`（ボス除外＆PDC 清掃）、`rainbow_aura`、`titan_reach`、`feather_step`（元 WATER のみ復元保証）、`double_xp`（上限クランプ）、`mystery_brew`（2 種ランダム合成）。
4. **Wave 3 — 禁断の錬金釜＆`/alchemy` 54 枠図鑑 GUI**:
   - `AlchemyCauldronListener`（焚き火＋水入り大釜・27 枠調合 GUI・水位消費・濃縮ボーナス・インベ満杯保護）、`AlchemyProgressStore`、`AlchemyGui`（54 枠図鑑＆発動中効果＆ランク）。
5. **Wave 4 — 単体テスト・独立パトロール・実機ライブ検証・Visual QA**:
   - `:fugu-potions:test :fugu-potions:jar --rerun-tasks --no-daemon` 全 PASS（既存 4 スイート＋新規テスト）。
   - 独立コードパトロール（`P0:0 / P1:0`）。
   - ライブシナリオ `distribution/live-test/scenarios/b187-alchemy-potions.mjs` 新設＆空きスロットで **2 回連続 PASS**（大釜調合・`/alchemy` 図鑑 GUI・新ポーション実飲用＆属性復元・`feather_step` 水復元・`decoy_clone` 残留 0・既存 `shrink`/`grow` 回帰・`fuguVia=0`）。
   - スクショ撮影＆独立マルチモーダル Visual QA PASS（錬金釜演出・虹色オーラ/デコイ・`/alchemy` 54 枠図鑑 GUI・豆腐 0）。
6. **Wave 5 — `main` 統合＆片付け**:
   - `merge` リース取得 → `main` マージ → `STATUS.md` / `NEXT-CONTEXT.md` / 本計画書 `CLOSED` 更新 → マージ後 `:fugu-potions:test` → リース解放・`lane-done`・worktree 片付け。

---

## 5. 完了条件

- [x] `:fugu-potions:test`（47/47）・`:fugu-companion-client:test`（266/266）・`:fugu-companion-fabric:test`（136/136）全 95 スイート **449/449 PASS**＆`BOT_HITS=0`。
- [x] 独立コードパトロール **PASS（P0: 0 / P1: 0）**（サーバー R2＋Delta R2.5: [2026-12-06-B-187-patrol-server.md](../audits/2026-12-06-B-187-patrol-server.md) / クライアント R2: [2026-12-06-B-187-patrol-client.md](../audits/2026-12-06-B-187-patrol-client.md)）。
- [x] 実 Paper ライブテスト `b187-alchemy-potions` **2 回連続 PASS**（`fuguVia=0`）＋既存回帰 `potion-tuning`（6/6）・`potions`（10/10）PASS。
- [x] 独立マルチモーダル Visual QA **PASS（P0: 0 / P1: 0）**（[2026-12-06-B-187-visual-qa.md](../audits/2026-12-06-B-187-visual-qa.md) ＋ 精選 6 枚 [real-client/](../audits/2026-12-06-B-187-evidence-shots/real-client/) 保存）。
- [x] [2026-12-06-B-187-verification.md](../audits/2026-12-06-B-187-verification.md) 作成、`main` 統合＆後片付け完了。

---

## 6. 実装チャットへの依頼文（別セッション開始用コピペ）

```text
docs/batches/B-187-ALCHEMY-CAULDRON-AND-ROMANCE-POTIONS.md に従って B-187（fugu-potions 単独：禁断の錬金釜＆ロマンポーション大幅拡張）を進めてください。
最初に AGENTS.md の並列ルールに従い fugu-coord.ps1 status と check-main-clean を確認し、専用 worktree とレーン ses-b187-potions を作成してください。
着手前に §2 の新 10 種ポーションの数値提案（秒数・価格・効果・大釜限定有無）を確認し、OK が出たら実装→単体テスト→独立パトロール→空きスロットで実機ライブ 2 回連続 PASS→Visual QA PASS→main 統合まで完結させてください。
既存 13 種と PotionItemService 後方互換を厳守し、他モジュール・本番サーバー・pins.json には一切触れないこと。
```
