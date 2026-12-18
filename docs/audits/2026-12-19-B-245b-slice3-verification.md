# B-245b Fugu Life Wave 2 Slice 3 検証記録

- **作成日**: 2026-12-19
- **状態**: **`CLOSED PASS`**（単体テスト・2-Bot ライブ 2 回連続・独立パトロール・検証スロット完全復元まで完了）
- **計画書**: [B-245b-SLICE3-OTHER-JOBS-REWARDS.md](../batches/B-245b-SLICE3-OTHER-JOBS-REWARDS.md)
- **親計画（凍結・未改変）**: [B-245-FUGU-LIFE-REBORN.md](../batches/B-245-FUGU-LIFE-REBORN.md) §3.2.2・§3.4・§3.9・§3.10・§4.3 Wave 2（`B-245b`）
- **前段**: [B-245b-SLICE2B-CONTAINER-REWARDS.md](../batches/B-245b-SLICE2B-CONTAINER-REWARDS.md)（`CLOSED PASS`・`main` 統合 `daa3526a`）
- **ブランチ / Worktree**: `feat/b245b-life-slice3a` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b245b-life-slice3a`（起点 `main` `8c95c460`）
- **レーン**: `ses_d920bc793ffeK2V1KxBu0yclXv`（modules=`fugu-life,fugu-companion-fabric,distribution,docs`）
- **ユーザー確認（2026-12-19）**:
  1. 範囲: **バニラ報酬 5 職すべて**（農林料理師・漁師・鍛冶職人・建築士・探検家）。
  2. 建築士: 対象は建材・装飾系ブロックのみ（原木・鉱石・土砂・食料・レッドストーン機器は除外）。同プレイヤー×同座標 15 分除外・同プレイヤー×同素材 60 秒自己破壊再設置相殺・同プレイヤー 35 ブロック/分上限（メモリ内スライディング窓）で確定。
  3. 探検家: 許可ワールドは **UUID ホワイトリスト既定空（フェイルクローズ）**。3 行動（初踏破・ルートチェスト・ブラシ）すべて含める。
  4. 鍛冶職人: 装備・ツール正規クラフトは **3 段階**（基本 15 C/20 XP・中級 30 C/40 XP・上級 50 C/65 XP、Shift は実績個数上限 16/回）。
  5. 漁師: **今回はバニラ釣果 12 C/18 XP を常時付与**（`FuguFishing` 35 種 SPI 接続スライスで専用釣獲時スキップを実装）。
  6. `RUNE_XP` 枝: **凍結 §3.4 準拠で LifeRuneListener 非カバー行動のみ 30% 付与**（作物・原木・バニラ釣果・ブロック設置は枝なし、竹・畜産 3 種・鍛冶クラフト・探検家 3 行動は枝あり）。

---

## 1. 結果サマリ

| ゲート | 結果 | 内容 |
|---|---|---|
| `:fugu-life:test` | **PASS** | **441 テスト / failures=0 / errors=0 / skipped=0**（53 クラス。Slice 2B の 353 件＋新規 88 件） |
| `:fugu-life:verifyLifeArtifacts` | **PASS** | `verdict: PASS failures=0` |
| 2-Bot ライブテスト（`b245b-life-slice3`・`slot-2`） | **PASS（2 回連続）** | Run1 `20261219-041325-custom-p4996` / Run2 `20261219-041656-custom-p21064`。各 `pass=true`・13/13 ステップ・`fuguOrViaErrorCount=0`・`newErrorCount=1`（`FuguProposalBridge` DEVELOPMENT secret 警告のみ） |
| 独立パトロール（ember×3＋subq-savant×1） | **PASS** | 初回は P1 指摘のため 4 班中 A/B/C/D すべて FAIL → 全 P1 修正 → 再パトロール 4 班全 PASS → 最終コードで最終パトロール 4 班 PASS。最終 P0=0 / P1=0 |
| 検証スロット復元（`slot-2`） | **PASS** | **3,463 ファイル SHA-256 一致（ok=3463 / diff=0 / missing=0 / extra=0）**。lease `lease-bb19964a2f49` 解放、一時バックアップ・台帳削除 |
| 保護対象 | **未接触** | 本番、`pins.json`、本番 Gateway/playit、本番プレイヤーデータ、凍結 3 文書、秘密情報、人 OP 名。検証ボットは `fugubot1`/`fugubot2` のみ、`slot-1`/本番未使用。`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` は作業ブランチでは未編集 |

### ビルド成果物（検証時ステージ JAR）

| JAR | Size | SHA-256 |
|---|---:|---|
| `FuguLife-0.1.0-LIFE.jar`（Slice 3 新規ビルド） | 635,276 B | `CD256C8E4ECB443FBFAB8F3A2492A1C228715E10F7AA579019822CC990CEF7CD` |

※ 検証 `slot-2` のベースラインは旧世代 `FuguCore`（`TabDataSource` 未搭載）のため、未変更モジュールは Slice 2A で実証済みの互換 JAR（`FuguCombat`/`FuguEnchantBridge`/`FuguRpg`）をステージし、`FuguLife.jar` のみ Slice 3 新規ビルドを配備した（`FuguCombat` は baseline に `LifeRuneXpSpi` 提供者が無いため必須）。本番・`pins.json` は未接触。

---

## 2. 実装内容

### 2.1 価格テーブル・受理メソッド（`fugu-life`）

- 新規 `LifeOtherJobsPricing`（12 キー、すべて `pricingVersion=1` / `taxPolicyVersion="v1"` / `byproduct=null`）:
  - 農林料理師: `farm_crop_harvest` 700/10/max1（3 枝）、`farm_log_break` 700/10/max1（3 枝）、`farm_bamboo_break` 100/2/max1（4 枝）、`farm_livestock` 1,000/15/max1（4 枝）
  - 漁師: `fish_vanilla_catch` 1,200/18/max1（3 枝・RUNE なし）
  - 鍛冶職人: `craft_equipment_basic` 1,500/20/max16、`craft_equipment_mid` 3,000/40/max16、`craft_equipment_high` 5,000/65/max16（いずれも 4 枝）
  - 建築士: `arch_modern_place` 300/5/max1（3 枝・RUNE なし）
  - 探検家: `explore_chunk` 1,500/20/max1/`firstDiscovery=true`、`explore_loot_chest` 7,000/90/max1、`explore_brush` 3,000/40/max1（いずれも 4 枝）
- 純 Java ルール・ガード:
  - `LifeHarvestRules` / `LifeHarvestGuard`（成熟作物・`NON_LOG_STEMS` 除外済み原木判定・竹・畜産 kind、竹 40 本/60 秒窓・搾乳 30 秒 CD per player×entity、時間ベース剪定）
  - `LifeAnglerRules` / `LifeAnglerGuard`（水限定真理表、既存 `AfkFishingGuard` 同一の 5 度バケット・15 回超停止・移動/回転リセット）
  - `LifeBlacksmithRules`（装備/ツール判定・3 Tier・`normalCraftCount`・`shiftCraftCount(matrixAmounts, resultAmount, freeCapacityItems)` 16 上限）
  - `LifeArchitectRules` / `LifeArchitectGuard`（建材・装飾系ブロック許可/資源・土砂・機能・加重感圧板除外、自己破壊 60 秒→同座標 15 分→35 件/分、拒否時も座標履歴更新）
  - `LifeExplorerRules`（許可ワールド UUID パース・loot table `minecraft:chests/*`・自然コンテナ・ブラシ遷移判定）
- `LifeCompanionUiService`: 12 キー登録、source registry へ `harvest_crop`/`harvest_log`/`harvest_bamboo`/`livestock`/`fish_catch`(2 成分)/`craft_batch`/`arch_place`/`loot_chest`/`brush_relic`/`explorer:chunk`(3 成分) を追加。受理メソッド 10 件（`recordCropHarvestActivity` / `recordLogBreakActivity` / `recordBambooBreakActivity` / `recordLivestockActivity` / `recordVanillaFishingActivity` / `recordCraftingActivity` / `recordArchitectPlacementActivity` / `recordFirstDiscoveryActivity` / `recordLootChestActivity` / `recordBrushActivity`）。`ACCEPTED` 時のみ `onOutboxChanged` と RUNE_XP 完了時の `grantReservedRuneXp`（sourceKey: `life_bamboo`/`life_livestock`/`life_craft`/`life_explore_chunk`/`life_explore_chest`/`life_explore_brush`）。決定系キー（釣り・探検家 3 行動）は parent/operation/evidence を決定的に構成し再付与なし（全枝完了時 `DUPLICATE`、QUEST 未完了時 `MIXED_PARTIAL_BRANCHES`）。

### 2.2 リスナー群（`fugu-life`）

- 新規 `LifeHarvestListener`: `BlockBreakEvent`（成熟作物→自然原木→自然竹＋40/分ガード）、`EntityBreedEvent`、`PlayerShearEntityEvent`、`PlayerInteractEntityEvent`（メインハンド BUCKET・成体 `Ageable#isAdult()`・30 秒 CD）。退出時クリアなし（再ログインで上限/CD リセット不可）。
- 新規 `LifeAnglerListener`: `PlayerFishEvent` CAUGHT_FISH・水限定・AFK ガード・フック UUID を castId として受理。`PlayerMoveEvent` で AFK リセット、退出時クリア。
- 新規 `LifeBlacksmithListener`: `CraftItemEvent`（MONITOR, `ignoreCancelled=false`）。非キャンセル時は通常/Shift 個数（空き容量考慮）、FuguCrafting が HIGHEST でキャンセルして自前処理する Shift 経路は 2 tick 後の所持数差分（実増分 > 0 のみ、上限 16）で記録。
- 新規 `LifeArchitectListener`: `BlockPlaceEvent`（`canBuild()` 必須・建材のみ・`guard.allowPlacement` true 時のみ記録）、`BlockBreakEvent`（建材の破壊履歴のみ記録・報酬なし）、退出時クリア。
- 新規 `LifeExplorerListener`: `PlayerMoveEvent`＋`PlayerTeleportEvent` 共有 `handleChunkEntry` による初踏破（許可ワールド・同一チャンク抑制、DB 側 15/分上限・永久一意）、`LootGenerateEvent`＋`InventoryOpenEvent`（Paper 26.2 は entity=開封 Player のため直接経路、entity null 時は両方向 2 秒 TTL・上限 1024 相関、自然コンテナ＋`originOf NATURAL`＋サバイバル限定）、`PlayerInteractEvent` ブラシ（単一ブロック所有・2 tick 間隔最大 200 tick 監視・同一ワールド/6 ブロック以内/サバイバル確認・完了遷移で 1 回のみ）。`shutdown()` で全タスク取消＋マップ clear。

### 2.3 プラグイン配線・設定（`fugu-life`）

- `LifePluginSettings`: 第 5 フィールド `Set<UUID> explorerAllowedWorlds`（null→空、null 要素除外、不変コピー、既存 2/4 引数互換維持）。
- `FuguLifePlugin`: 3 ガード生成・5 リスナー登録、`explorerListener` フィールド保持＋`onDisable` で `shutdown()`（既存解放順序の前）、不正 UUID 件数の警告ログ、起動ログ `Wave 2 Slice 3`、許可ワールド数 INFO。
- `config.yml`: `explorer-allowed-worlds: []` 追加・Slice 3 説明更新。`plugin.yml`: description を Slice 3 内容へ更新（commands/permissions 不変）。
- `FuguLifePluginConnectionProofTest` / リスナー契約テスト 5 件を新配線へ更新。

### 2.4 ライブ検証シナリオ・ハーネス（`distribution`）

- 新規 `distribution/live-test/scenarios/b245b-life-slice3.mjs`（13 ステップ）＋ `overlays/b245b-life-slice3.yml`（FuguCore 用）＋ `overlays/b245b-life-slice3-fugulife.yml`（FuguLife 用・固定検証ワールド UUID `0b245b00-0000-4000-8000-000000000003`）。
- `distribution/scripts/live-test.ps1` の `Get-ScenarioConfigSwaps` を修正: PowerShell 5.1 で JSON 配列が単一要素として扱われ 2 件の configSwaps が壊れていたため、`ConvertFrom-Json` 結果が配列ならそのまま返すようにした（FuguCore＋FuguLife の 2 swap 対応）。
- シナリオ実装上の確定事項:
  - Step 1: プラグイン有効（`FuguFishing` 必須）、`verification-fixture: false`、起動ログ、`explorer-allowed-worlds` 行の UUID 形式確認、life.db 基本確認、アリーナ準備（`forceload` + 床 stone + 上空 air）。
  - Step 2a〜2d: 農林料理師（`wheat[age=7]` 収穫、`oak_log`、`bamboo`、牛搾乳＋羊毛刈り＋牛繁殖）。各 `life_activity_parents` / `life_activity_branch_claims` / `life_payout_outbox`（CONFIRMED, treasury=0）/ job XP / RUNE_XP 枝の有無を検証。
  - Step 3: 漁師バニラ釣果。外周石壁＋中央足場柱の密閉水槽（x 50006..50012, z 50005..50010, y 151..152）でボットが流されないようにし、lure 3 付与、実キャスト→咬み検出→巻き上げ→所持品増加（魚・宝・ゴミ）で成功判定、失敗時は最大 6 キャスト再試行。`fish_vanilla_catch` 12 C/18 XP・RUNE なしを検証。
  - Step 4: 鍛冶職人。crafting table を開き手動ウィンドウクリック（板材 上段 3 枠＋棒 中央列 2 枠）で `wooden_pickaxe` を作成（fallback は `bot.craft`）。`craft_equipment_basic` 15 C/20 XP・count=1・RUNE_XP 6 を検証。
  - Step 5a/5b: 建築士。`stone_bricks` を `placeBlock` で設置→`arch_modern_place` 3 C/5 XP。直後に掘って 60 秒以内に同素材を再設置し、parents/LIFE_PAY/job XP が増えないことを検証（自己破壊同素材相殺）。
  - Step 6a: 探検家初踏破。固定 world UUID 許可下で別チャンク（3126,3125）へ `/tp`（PlayerTeleportEvent）＋前進 nudge。`explore_chunk` 15 C/20 XP・count=1・RUNE_XP 6、`life_first_discovery_chunks` 行・player_uuid・chunk・world_uuid 一致・config UUID 一致を検証。同一チャンク再訪は親/支給/XP が増えないことを確認。
  - Step 6b: ルートチェスト。`setblock chest` → `data merge block {LootTable:"minecraft:chests/simple_dungeon"}` → 実開封。`explore_loot_chest` 70 C/90 XP・RUNE_XP 27 を検証。
  - Step 6c: ブラシ。`suspicious_sand` へ `activateBlock` を 1 回だけ送り、追加パケットなしで使用を保持して約 5 秒待機（完了しなければもう 1 回だけ同様に再試行）。`explore_brush` 30 C/40 XP・RUNE_XP 12 を検証。
  - Step 7: 全 LIFE_PAY outbox CONFIRMED・`treasury_minor=0`・FuguLife/関連ログエラーなしを検証。finally でボット退出・タグ付きエンティティ kill・forceload 解除・アリーナ air 復旧。
- **ワールド UUID 固定手順（検証スロット用）**: Paper 26.2 の overworld ワールド UUID は `world/dimensions/minecraft/overworld/data/paper/metadata.dat`（gzip NBT: `DataVersion=0x1327`, `data.uuid` 4 int 配列）に保存される。検証ではベースライン復元後に同ファイルへ固定 UUID `0b245b00-0000-4000-8000-000000000003` を書き込み、`plugins/FuguLife/config.yml` をデフォルト設定で事前配置してから `live-test.ps1`（config swap で `explorer-allowed-worlds: ["0b245b00-0000-4000-8000-000000000003"]` を適用）を実行した。復元時に同ファイルは削除されベースラインに戻る。

---

## 3. 検証詳細

### 3.1 単体テスト

- `:fugu-life:test`: **441 tests / 53 classes / failures=0 / errors=0 / skipped=0**（既存 353 件＋新規 88 件）。主な新規: `LifeOtherJobsPricingTest` / `LifeHarvestRulesTest` / `LifeHarvestGuardTest` / `LifeAnglerRulesTest` / `LifeAnglerGuardTest` / `LifeBlacksmithRulesTest` / `LifeArchitectRulesTest` / `LifeArchitectGuardTest` / `LifeExplorerRulesTest` / `LifeOtherJobsActivityTest` / リスナー契約テスト 5 件。
- `:fugu-life:verifyLifeArtifacts`: `verdict: PASS failures=0`。

### 3.2 2-Bot ライブテスト（`b245b-life-slice3`・`slot-2`）

- 証跡: [live-test-run1.json](2026-12-19-B-245b-slice3-evidence/live-test-run1.json) / [live-test-run2.json](2026-12-19-B-245b-slice3-evidence/live-test-run2.json)（元ファイル `20261219-041325-custom-p4996-b245b-life-slice3.json` / `20261219-041656-custom-p21064-b245b-life-slice3.json`、gitignore 対象）。
- 両 Run 共通: `pass=true`・**13/13 ステップ PASS**・`fuguOrViaErrorCount=0`・`newErrorCount=1`（`FuguProposalBridge` DEVELOPMENT secret 警告のみ）・server.properties/ops.json/FuguCore・FuguLife config バイト一致復元。
- 実測（Run2 詳細。Run1 も同値傾向で全ステップ PASS）:
  - Step 1: `plugins ok (FuguFishing=true)`、`fugubot1`/`fugubot2` 参加、`verification-fixture: false`、`Wave 2 Slice 3` 起動ログ、life.db テーブル＋jobs=7。
  - Step 2a: `farm_crop_harvest` job=1 count=1 main_bps=10000 lv=1、claims COIN_PAYOUT/JOB_XP、`LIFE_PAY` gross=net=700 CONFIRMED treasury=0、HARVESTER_CHEF XP +10、RUNE 予約なし。
  - Step 2b: `farm_log_break` 700/10、claims 3 枝なし（COIN/JOB のみ＝QUEST 未設定日）、XP +10、RUNE なし。
  - Step 2c: `farm_bamboo_break` 100/2、claims COIN/JOB/RUNE_XP、XP +2、`reserved_rune_xp=0`。
  - Step 2d: `farm_livestock`（milk）1,000/15、claims 4 枝、XP +15→37、RUNE 予約 4、加えて shear（`life_pay:...:5` gross=1000 CONFIRMED）・breed（`:6` gross=1000 CONFIRMED）も実検証。
  - Step 3: `fish_vanilla_catch`（cast=1, caught=tropical_fish）1,200/18、claims COIN/JOB、XP +18、RUNE なし（life.db の予約行不在＋players.yml の別途 LifeRuneListener 付与は note）。
  - Step 4: `craft_equipment_basic`（wooden_pickaxe 手動ウィンドウクリック）1,500/20 count=1、claims 4 枝、XP +20、RUNE 予約 6。
  - Step 5a: `arch_modern_place`（stone_bricks 実設置）300/5、claims COIN/JOB/QUEST、XP +5、quest slot=0 progress=1/10、RUNE なし。
  - Step 5b: 設置ブロックを掘って 60 秒以内に同素材再設置 → parents 1→1、LIFE_PAY 11→11、job5 XP 5→5（反ファーム成立）。
  - Step 6a: `explore_chunk`（chunk 3126,3125）1,500/20、claims 4 枝、XP +20（累計 60）、RUNE 予約 6、`life_first_discovery_chunks` 行 world=0b245b00-... chunk=3126,3125、再訪で増加なし。
  - Step 6b: `explore_loot_chest`（simple_dungeon）7,000/90、claims 4 枝、XP +90、RUNE 予約 27。
  - Step 6c: `explore_brush`（suspicious_sand→sand、activate 1 回・待機 5,100ms）3,000/40、claims 4 枝、XP +40、RUNE 予約 12（EXPLORER Lv2 のレベル倍率により gross=net=3,036 minor）。
  - Step 7: outbox 14 行（LIFE_PAY 14）すべて CONFIRMED、`treasury_minor=0` 全行、FuguLife/FuguCombat ログエラーなし。
- ハーネス側の調整（製品コード起因ではない）: ①水槽を密閉化し釣りボットが流水で押されない配置へ変更（中央柱上から釣る）②釣りは咬み検出だけでなく所持品増加で成功判定＋再キャスト ③手動クラフトグリッドを正しい木ピッケル配置へ修正 ④`/tp` は `PlayerTeleportEvent` で検知するようリスナー側で対応（シナリオはテレポート＋前進 nudge）⑤ルートチェストは setblock→data merge の 2 段階 ⑥ブラシは単回 activateBlock 後に使用を保持して待機（連続送信は使用経過リセットのため NG）⑦検証ワールド UUID は正しい保存先 `world/dimensions/minecraft/overworld/data/paper/metadata.dat` に固定 UUID を事前配置 ⑧`live-test.ps1` の複数 configSwaps 対応修正。

### 3.3 独立パトロール

- **初回 4 班（ember×3＋subq-savant×1）**: 全 4 班 FAIL（P0=0）。
  - A: P1=1（原木判定にメロン/カボチャ等の茎混入）、P2=4。
  - B: P1=3（搾乳の成体判定なし、茎誤認、鍛冶 Shift の空き容量/ FuguCrafting 共存）、P2=3。
  - C: P1=1（ブラシ完了帰属の距離/ワールド/単一所有なし）、P2=5。
  - D: P1=3（ルートチェスト `getEntity()` が Paper 26.2 では開封 Player のため全滅、茎誤認、overlay UUID 仮置き）、P2=12。
- **修正後再パトロール 4 班**: A PASS（P2=1）・B PASS（P2=4）・C PASS（P2=2）・D PASS（P2=3）。全 P1 解消を確認。
- **最終パトロール 4 班（最終コード・ライブ証跡込み）**: A PASS（P2=1）・B PASS（P2=0）・C PASS（P2=2）・D PASS（既載 8 項＋追加 7 項）。最終 **P0=0 / P1=0**。詳細な残置 P2 は §4。

---

## 4. 残置 P2（非ブロッキング）

1. **Javadoc 表記**: `LifeCompanionUiService` の釣り・ルートチェスト・ブラシ受理メソッド Javadoc が決定的再送を無条件 `DUPLICATE` と記載（実際は QUEST 未完了時 `MIXED_PARTIAL_BRANCHES`、再付与なし）。動作・テストは正しい。
2. **鍛冶キャンセル Shift の差分計測**: `LifeBlacksmithListener` の 2 tick 后所持数差分は同種アイテムの拾得/投棄が挟まると過不足し得る（上限 16 で有界）。2 tick 以内の退出は取りこぼし（安全側）。文字列契約テスト中心で MockBukkit 行動テストはなし。
3. **二重チェスト**: `LifeExplorerListener` の entity=null 相関フォールバックは単一ブロック座標キーのため、二重チェストで両半分の解決座標が食い違うと相関が外れ得る（過少付与方向、通常の Player entity 直接経路が主）。直接経路で同キーの保留マップを消費しない小残りあり（TTL・上限・退出掃除あり）。
4. **ブラシ実装の前提**: Paper API に専用ブラシ完了イベントが無いため 2 tick 間隔監視で `SUSPICIOUS→SAND/GRAVEL` 遷移を検出する方式。実機では単回 `activateBlock` 後に約 5 秒で完了・報酬を確認済み。二重チェスト同様、他プラグインのイベント介入次第では検出感度が変わり得る。
5. **テレポート入域**: 仕様に明記していなかったが、`/tp` 等の `PlayerTeleportEvent` による新規チャンク入域も初踏破として計上するよう実装（ライブ検証で必要と判明・自然な挙動）。ポータル/テレポート移動も 1 プレイヤー 1 チャンク 1 回の原則は不変。
6. **FuguFishing 共存**: 今回はバニラ釣果報酬を常時付与（ユーザー確認済み）。`FuguFishing` 35 種 SPI 接続スライスで「専用釣獲時はバニラ報酬スキップ」を実装予定。
7. **検証ハーネス前提**: `b245b-life-slice3` は `FuguFishing` 有効・`plugins/FuguLife/config.yml` 事前配置・固定 world UUID の `metadata.dat` 事前配置・run 間の完全復元（life.db 含む）が前提。overlay の UUID は固定値のため、別ワールドで実行する際は差し替えが必要。
8. **継続残置（Slice 2A/2B から）**: `ORIGIN_UNKNOWN` 解除コマンド、drag 等操作網羅、`slot-1` 不使用、Wave 2 SPI 接続（FuguFishing 35 種・FuguCooking 調理/B-185 3D 作物・FuguPotions 3D 錬金炉・FuguCrafting アフィックス・`/forge` 鍛造・FuguBlocks・FuguMap 等）、実スキル 14 技・パッシブ実作用、`TreasuryBoostSpi`、Jobs/RPG 切替、Wave 4 委託は未着手（次スライス以降）。
9. **作物 RUNE_XP の過少付与**: `farm_crop_harvest` は RUNE 枝なし（`LifeRuneListener` がカバーする 5 種は二重付与防止で正しい）だが、対象作物のうち `COCOA`/`SWEET_BERRY_BUSH`/`TORCHFLOWER_CROP`/`PITCHER_CROP` は既存 `LifeRuneListener` の対象外（WHEAT/CARROTS/POTATOES/BEETROOTS/NETHER_WART のみ）のため、ルーン XP がどちらの経路からも付与されない（過少付与方向）。
10. **ガード消費が DB 確定前**: 竹 40/分・搾乳 30 秒 CD は `submitDbTask` 成功前に消費されるため、DB キュー飽和時も枠を消費する（過少付与方向・過大付与なし）。
11. **`LifeHarvestGuard.clear` は本番未使用**（テストのみ）。退出時クリアなしの仕様上は意図どおり。
12. **自然コンテナ判定の範囲**: `LifeExplorerRules.isNaturalContainerBlock` は CHEST/TRAPPED_CHEST/BARREL のみのため、`minecraft:chests/*` を持つ他の自然ブロック（例: ジャングル寺院のディスペンサー等）は対象外（過少付与方向）。
13. **ルートチェスト相関の座標キー**: 二重チェストの両半分正規化なし（上記 3 と同件）。直接 Player 経路が主で通常は問題ない。
14. **チャンクキャッシュ先行更新**: `LifeExplorerListener.handleChunkEntry` は submit 成否に関わらず `lastChunk` を更新するため、DB キュー飽和時は当該チャンクの初回記録を取りこぼす（過少付与方向・再訪で再試行されない）。
15. **許可ワールドの次元単位 UUID**: 許可リストはワールド UUID 単位のため、ネザー/エンド等で報酬を出すには各次元のワールド UUID も `explorer-allowed-worlds` に追記する必要がある（既定空は仕様どおりフェイルクローズ）。証跡 JSON の `coordLeaseId` は空欄で、lease 取得・解放は監査ログ記録と `fugu-coord status` で確認。
16. **検証シナリオの細部**: 6c ブラシは Lv2 到達後のため `gross=net=3,036`（3,000×レベル倍率 1.012）で、シナリオは `canonicalApplied=false` 時に予約値を正本として検証。overlay は固定 UUID 配布のため、新規スロットで使う場合は事前の `metadata.dat` 配置と UUID 差し替え手順が必要（§3.2 に明記）。

---

## 5. 検証環境の復元・保護対象

- **検証スロット**: `slot-2`（`C:\Users\12100f\AppData\Local\fugu-verify\slot-2`、Paper 26.2 / port 1124 / RCON 25576）。`slot-1`・`slot-3`・本番は未使用。coord lease `lease-bb19964a2f49`（verify-server）を取得し、終了時に解放。`slot-3` は他レーン使用中＋次予約のため使用しなかった。
- **バックアップ/復元**: 使用直前の `slot-2` を `%LOCALAPPDATA%\Temp\opencode\b245b-slice3-slot2-backup-20261219` へ robocopy `/MIR /COPY:DAT`＋SHA-256 マニフェスト（3,463 ファイル）。終了後 `robocopy /MIR` で復元し、**ok=3463 / total=3463 / diff=0 / missing=0 / extra=0** を確認。一時バックアップ・マニフェスト・一時台帳 `%LOCALAPPDATA%\fugu-verify\b245b-life-claim-ledger.jsonl` を削除。`slot-2` を参照する java プロセスなし。`plugins/FuguLife` ディレクトリなし（ベースライン通り）。
- **一時変更（検証スロットのみ）**: `FuguLife.jar`（Slice 3 ビルド）＋互換 `FuguCombat`/`FuguEnchantBridge`/`FuguRpg`（Slice 2A ビルド）配置、`plugins/FuguLife/config.yml` 事前配置と overlay 適用（ハーネスがバイト一致復元）、`world/dimensions/minecraft/overworld/data/paper/metadata.dat` 固定 UUID 事前配置（復元で削除）、life.db/FuguCombat players.yml 等の一時変更、claim-proofs/外部台帳クリーン化。すべて復元で解消。
- **保護対象**: 本番 `26.2 - コピー`、`pins.json`、本番 Gateway/playit、本番プレイヤーデータ、凍結 3 文書、秘密情報、人 OP 名への接触なし。検証ボットは `fugubot1`/`fugubot2` のみ、`slot-1` 未使用。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは未編集（`main` 統合後に `main` 側で更新）。UI/Companion は未変更のため実クライアント UI 検証・Visual QA は実施しない（Slice 2B の実クライアント CLAIMED 即時反映から変更なし）。

---

## 6. コミット・統合

- 最終パトロール（最終コード・証跡）4 班 PASS（P0=0 / P1=0）。
- 作業ブランチ `feat/b245b-life-slice3a`: `35e6d351 feat(B-245b): Fugu Life Wave 2 Slice 3 — 他職バニラ報酬導線（農林料理師・漁師・鍛冶職人・建築士・探検家）`。
- `main` 統合: `b91b9830 merge(B-245b): Fugu Life Wave 2 Slice 3 — 他職バニラ報酬導線（農林料理師・漁師・鍛冶職人・建築士・探検家）`（統合時の `main` 先端 `4f9b1fa6`、競合なし）。
- `main` 側 docs 更新: `docs/STATUS.md`「いまここ」・`docs/NEXT-CONTEXT.md` §1 先頭へ Slice 3 完了・検証結果を追記（本コミット）。`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` は作業ブランチでは未編集。
- 検証スロット `slot-2` は復元済み（3,463 ファイル SHA-256 一致）、lease `lease-bb19964a2f49` 解放済み、一時バックアップ・台帳削除済み。本番・`pins.json` 等の保護対象は未接触。
