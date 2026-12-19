# 2026-12-18 レイド（fugu-raid）徹底分析レポート

- 分析時点: 2026-12-18 JST / `main` HEAD `47fdde5a`
- 対象: `fugu-raid`（本番 Java 105 ファイル／テスト 61 ファイル＝テストクラス 58＋支援 3・`@Test` 444 件）＋レイド連携モジュール（`fugu-companion-client` / `fugu-companion-fabric` / `fugu-command-hub` / `fugu-combat` / `fugu-villager-bridge` / `fugu-map` ほか）＋ `distribution` 検証資産
- 手法: 現行ソース読解、計画書・監査台帳（B-149 / B-159 / B-173 / B-190 / B-197 / B-198 / B-213 / B-222）照合、単体テスト再実行、観点別 4 並列探索
- 状態: **分析のみ**（実装・仕様変更・数値決定は未着手。次タスクのユーザー指示待ち）

---

## 0. 結論サマリー

1. **レイドは既に大型コンテンツ**: Tier 1〜4（4 階層・4 固有ボス）、53 部屋テンプレート、16 モブ種（5 役割）、変異 8 種、遭遇イベント 3 種、戦術物資 5 種＋レイド鍵、遺物 25 種（5 ティア）、封印書報酬、Companion 専用 UI（4 タブ＋OP タブ）・HUD、`/menu` インライン 2 パネル、クラシック 54 枠 GUI、戦績・ランク・Top5・MVP、Map 連携まで実装済み。
2. **単体テストは健全**: 2026-12-18 に `:fugu-raid:test --rerun-tasks` を再実行し **58 スイート / 444 テスト 全 PASS**（失敗・エラー・スキップ 0、`BUILD SUCCESSFUL`）。
3. **既知欠陥は分析時点の静的所見**: B-222のレイド本体主要10件はP0×2/P1×6/P2×2。B-230の本体修復、B-257の横断保護、B-258の新モードは別判定。実装・実機確認・着工の証拠ではない。
4. **未マージのレイド強化資産**: `feat/b251-boss-life-circulation` にレイド残滓付与（Slice 1c・未検証）と **Wave B「レイド 4 ボス深化」の確定設計値**（弱点属性・体勢ゲージ・固有深化）、`feat/b243-legacy-plugins` に `RaidQolQueryBridge` があるが未マージ。
5. **強化の順序案**: まず経済・資産保全と公平性の欠陥修復（土台）→ 次にユーザーの狙いに応じて「新コンテンツ」「周回・やり込み」「ソロ／マッチング」「戦闘・ギミック深化」「バランス調整」「UI/導線改善」を選択。数値・新仕様は必ずユーザー確認のうえ決定する。

---

## 1. プレイヤー体験フロー（現行）

1. **入口**: `/menu` 冒険タブの `raid_ui`（ふぐレイド専用 UI）/ `raid_status`（インライン状況）/ `op_raid`（OP 用インライン）。`/raid` は従来 54 枠ロビー GUI、`/raid ui [sortie|party|stats|codex|op]` で Companion 専用 UI を起動。
2. **編成**: パーティ最大 4 人（作成・オンライン候補へ招待・承諾（招待 TTL あり）・Ready・リーダー委譲・キック・離脱）。ソロ出撃も可。
3. **出撃**: Tier 選択 → 入場料 SINK 課金（FuguCore `CurrencyService`・事前残高/同時決済・失敗時返金）・Tier 別 CD 確認 → 非同期でダンジョン生成（3ms/tick バッチ）→ 全員同時に `fugu_raid` ワールドへ。
4. **探索**: 階層ごとにテーマの異なる部屋を踏破。専用リフト盤の右クリック（2 秒演出）で昇降（中間階は右クリック＝上階／Shift+右クリック＝下階）。宝箱、施錠金庫、ブレーカー、呪いの祭壇、アンブッシュ、ランダム遭遇（行商人・黄金箱・深層ハンター）が存在。
5. **ボス**: 最上階のボスアリーナで固有ボスと戦闘。与ダメ 1% 以上の参加者へ「秘伝スキル封印書（ボス産）」を個別付与（T4 は 2 冊）。
6. **抽出**: 本抽出は 15 秒アラーム防衛戦（増援ウェーブあり）、予備抽出は 8 秒（条件付き）。被ダメでキャンセル。パーティ時は HP 0 で 15 秒ダウン、味方が接近救助で復帰、全滅で死亡確定。
7. **精算**: 抽出成功で戦利品を持ち帰り。死亡＝レイド戦利品全ロスト（自前装備は 100% 保護）、時間切れ＝所持戦利品の 50% 保持。`raid_loot` PDC タグで自前装備と分離し、Write-Ahead リカバリ・郵便フォールバック・再起動照合を備える。
8. **帰還後**: 鑑定お宝をロビーから 1 クリック換金（または闇市ザン査定買取）、封印書は帰還後右クリックで開封し `fugu-combat` 仮想倉庫へ。戦績・ランク・Top5（脱出数／最高 1 周お宝／ボス討伐数）・MVP リザルトを確認。

---

## 2. コンテンツ仕様（現行数値）

### 2.1 Tier 表（`RaidTier.java`）

| Tier | 表示名 | 階層 | 制限時間 | 入場料（SINK） | CD | 期待お宝 | ソロボス HP | 変異数 |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| `TIER_1` | Tier 1 偵察 | 2F | 900s（15 分） | 1,000 C | 600s（10 分） | 10,000〜15,000 C | 2,000 | 0 |
| `TIER_2` | Tier 2 潜入 | 3F | 1,200s（20 分） | 5,000 C | 900s（15 分） | 25,000〜40,000 C | 4,500 | 0 |
| `TIER_3` | Tier 3 深層 | 3F | 1,500s（25 分） | 15,000 C | 1,800s（30 分） | 50,000〜80,000 C | 8,000 | 1〜2 |
| `TIER_4` | Tier 4 深淵 | 4F | 1,800s（30 分） | 35,000 C | 2,700s（45 分） | 110,000〜180,000 C | 13,000 | 2〜3 |

- パーティ人数スケーリング（`RaidDifficultyMath`）: HP **+55%/人**（4 人で ×2.65）、攻撃力 **+10%/人**。
- フロアテーマ: T1 `FACILITY→VAULT_FORGE`、T2/T3 `FACILITY→ARCHIVE→VAULT_FORGE`、T4 `FACILITY→ARCHIVE→VAULT_FORGE→ABYSS_SANCTUM`（`RaidFloorTheme`）。
- 主要 config（`config.yml`）: 1 フロア最大モブ 12（上限 32）、生成バッチ予算 3.0ms/tick、最大 4,096 ブロック/tick、ワーカー自動 1〜4、フロア間隔 X 256、抽出半径 3.0、タイムアウト保持率 0.5、ボス予兆 T1 30t / T2 26t / T3 22t / T4 20t・高速 16t。
- 概算時給（期待お宝−入場料を CD で割った理論上限、失敗 0 前提）: T1 約 5.4〜8.4 万 C/h、T2 約 8〜14 万 C/h、T3 約 7〜13 万 C/h、T4 約 10〜19.3 万 C/h。※実収支は抽選・死亡・抽出失敗・変異倍率に依存。

### 2.2 ダンジョン生成・部屋

- 手続き型・決定論的生成（シード・`SplatRandom`/`SplitMix64`）。非同期合成＋メインスレッド 3ms バッチ適用、`BlockData` preflight、TileEntity 事前消去、チャンクチケット管理、Display Entity 上限 320 厳守。
- 部屋テンプレート **53 種**（`RaidRoomCatalog`）:
  - テーマ別: `FACILITY` 13 / `ARCHIVE` 13 / `VAULT_FORGE` 14 / `ABYSS_SANCTUM` 13
  - 種別: `ENTRANCE` 1 / `EXIT` 2 / `SECONDARY_EXIT` 3 / `ELEVATOR` 4 / `CORRIDOR` 12 / `JUNCTION` 12 / `LOOT` 15 / `BOSS_ARENA` 4
- 可変天井高（通路 5 / 通常 6 / 大広間 7 / ボスアリーナ 9）、専用ボスアリーナ 20×20×9。全 53 種×サイズ×接続ビットマスクの 274,752 通り幾何安全検証テストあり。
- 装飾: テーマ別 3D Display Entity 装飾（`RaidDecorPlan` / `RaidDecorDisplayService`）。

### 2.3 モブ・ボス

- モブ **16 種**（`RaidMobArchetype`）、役割 **5 種**（`RaidMobRole`）: 前衛（KB 耐性 0.45）/ 狙撃 / 術師（デバフ付与）/ 警報斥候（6 秒警報）/ 精鋭（KB 耐性 0.50）。内訳: FACILITY 3 / ARCHIVE 3 / VAULT 5（精鋭 2 含む）/ ABYSS 5（精鋭 2 含む）。
- Tier スケール（`RaidDifficultyMath`）: モブ HP T1 90〜150 / T2 180〜320 / T3 320〜550 / T4 460〜780、精鋭 HP T1 450〜600 / T2 900〜1,300 / T3 1,600〜2,400 / T4 2,400〜3,600、攻撃 T1 6〜14 / T2 10〜20 / T3 14〜28 / T4 18〜34。パーティ倍率 HP ×(1+0.55×(n−1))・攻撃 ×(1+0.10×(n−1))。
- 役割 AI: 警報斥候はターゲット/被弾から 6 秒で増援 2 体（1 ラン合計最大 6 体）、術師は 6 秒 CD の範囲デバフ（SLOWNESS+WEAKNESS、一部 WITHER/DARKNESS）、前衛/狙撃/精鋭はバニラ AI 中心。
- ボス **4 体**（`RaidBossArchetype`、BetterModel 3D `.bbmodel`＋B-197 AAA モーション＋`RaidBossFx` VFX＋赤い地面 AoE 予兆）:

| Tier | ボス | ソロ HP | 主な技・フェーズ（コード実測） |
|---|---|---:|---|
| T1 | 施設監督機「アイアン・ウォーデン」 | 2,000 | 技は「衝撃波」1 種のみ。CD 6 秒・半径 7.5m 円・予兆 30t（1.5s）・ダメージ `max(4, atk×0.7)`＋ノックバック。フェーズ・召喚・柱なし |
| T2 | 古書庫の司書長「アーク・リッチ」 | 4,500 | 「呪縛詠唱」半径 8.5m 円・予兆 26t・ダメージ `max(4.5, atk×0.6)`＋SLOWNESS/WEAKNESS 2.5s。HP 66%/33% で Blaze 封印柱 2 本ずつ召喚（柱生存中は被ダメ ×0.50、全破壊で 4 秒間 ×1.35＋スタン） |
| T3 | 炉心王「フォージ・タイタン」 | 8,000 | 「溶岩ハンマー強打」半径 6.5m・予兆 22t・ボス前方最大 4.5m 先の円・ダメージ `max(6, atk×0.85)`＋ノックバック。HP 50% で Phase2（属性攻撃力 ×1.15・VAULT_WITHER_SKELETON 2 体召喚）＋「過熱バースト」半径 8.5m・ダメージ `max(5.5, atk×0.75)`＋着火 60t |
| T4 | 深淵の監視者「ヴォイド・ソヴリン」 | 13,000 | 「虚空テレポ斬り」対象の背後 1.6m へワープ＋線分 AoE（半幅 1.8m・終点円 3.5m）・予兆高速 16t・ダメージ `max(6, atk×0.85)`＋DARKNESS 40t。「重力引き寄せパルス」半径 10.5m 円・予兆 20t・ダメージ `max(4.5, atk×0.55)`＋引き寄せ。HP 60% で Phase2（属性攻撃力 ×1.20・深淵水晶柱 2 本 HP `110×partyScale`・ABYSS_VOID_STALKER 2 体召喚・柱生存中 ×0.50／全破壊で 5 秒間 ×1.45 ブレイク窓）。Phase2 で新規技はなし |

- ボス攻撃力: `atkMax(tier) × partyAttackScale`（T1 14 / T2 20 / T3 28 / T4 34、4 人で ×1.30）。
- 物理 HP 上限 1024 を超える分は `hpScale = 物理上限 / 仮想HP` で換算する仮想 HP 方式。
- ボス与ダメ貢献 1% 以上で封印書付与。貢献記録は与ダメのみ（回復/タンク/ギミック役への配慮なし）。ボスドロップは共有地面ドロップ。
- **注意**: 現行の主技は 4 体中 3 体が「ボス中心の円 AoE」で、距離を取るだけで回避可能。T1 は技 1 種、T4 Phase2 は新技なし（§5.2e 参照）。

### 2.4 変異・遭遇・ギミック・戦術

- **変異（Mutator）8 種**（`RaidMutator`）: `SHADOW_VEIL`（暗闇強化 +15%）、`FRENZY`（敵迅速 +20%）、`ELITE_SURGE`（精鋭増量 +25%）、`VOLATILE_FLOOR`（トラップ増量 +20%）、`BLOOD_MOON`（攻撃 ×1.25 +25%）、`TREASURE_FEVER`（黄金箱 2 箇所化 +20%）、`TIME_WARP`（時間 −20% +30%）、`GLASS_CANNON`（与ダメ・被ダメ +35% +25%）。T3 は 1〜2 個、T4 は 2〜3 個を決定論抽選。合計ボーナスは `lootBonus` 加算（最大倍率 0.5〜2.0 クランプ）。
- **遭遇イベント 3 種**（`RaidEncounterService`）: ① 迷宮の行商人（1 周 1 回、未脱出鑑定品 1 点と物々交換・在庫上限）、② 呪いの黄金箱（1 周 1 箇所・TREASURE_FEVER で 2 箇所、65% 大当たり／35% ミミック）、③ 乱入中ボス「深層ハンター」（脅威度 60% 以上で 1 回、撃破でお宝倍率 +20%＋レイド鍵等）。
- **探索ギミック 4 種**（`RaidGimmickType`）: 施錠金庫（`LOCKED_VAULT`）、ブレーカー（`BREAKER`）、呪いの祭壇（`ALTAR_OF_GREED`）、アンブッシュ部屋（`AMBUSH`）。
- **戦術物資 5 種＋レイド鍵**（`RaidTacticalItems`、アイテム 31 種 = 遺物 25＋戦術 5＋鍵 1）: 応急回復キット（medkit）、脱出フレア（extract_flare）、スモークボム（smoke_bomb）、探知ソナー（sonar_compass・3 回使用可）、蘇生注射器（revive_syringe）。B-198 で全 31 種に専用 16×16 ピクセルテクスチャ。

### 2.5 報酬・経済

- **鑑定お宝 25 種（5 ティア）**（`RaidArtifactCatalog`）:
  - T1 5 種 ¥550〜2,000 / T2 5 種 ¥1,500〜4,500 / T3 5 種 ¥4,000〜10,000 / T4 5 種 ¥8,000〜20,000 / T5 5 種 ¥22,000〜38,000
- **抽選**: `planRunChestArtifacts` がランの宝箱へ合計目標額を配分（T1 `8,500〜11,000`＋ボス約 2.5k → 実測帯 10k〜15k、T2 `21,000〜27,500`＋ボス約 7.5k → 25k〜40k、T3 `34,000〜42,000`×変異→ 50k〜80k、T4 `48,000〜62,000`×変異→ 110k〜180k）。宝箱 1 個につき最低 1 点〜最大 4 点。遺物ティアはラン Tier×宝箱グレードで確率分岐（例: T4 ラン・ELITE_VAULT は 65% で T5／35% で T4、T4 ランの通常宝箱は 40% で T4／60% で T3）。
- **ボス遺物**: `rollBossArtifacts` — T1 は T2 確定＋条件付き T1 追加、T2 は T3 確定＋T2 追加、T3 は T4 確定＋T3 追加、T4 は T5 確定＋T4 追加（倍率条件で追加枠のティアが上がる）。
- **封印書**: ① ボス討伐で与ダメ 1% 以上の参加者へ個別付与（T1/T2/T3 はそれぞれ Tier 1/2/3 相当 1 冊、T4 は Tier 3 相当 2 冊。満杯時はラン内一時保管、脱出成功時のみ受取）。② 宝箱抽選: 施錠金庫・T4_ELITE 宝箱は T4 ラン 70% / T3 ラン 60% / 他 45%、T3_VAULT は T4 35% / 他 30%、T2_ARCHIVE 15%、通常 5%。③ エリートは確定 30%（`tier=min(3, runTier)`）。帰還後右クリック開封で `fugu-combat` 仮想倉庫へ（自職優先、ボス産はレアリティ・奥義率・Lv が優遇）。
- **宝箱のその他中身**（`RaidWave4LootPopulator`）: 封印書のほか、FuguPotions ポーション（施錠金庫・T3 以上 22%／他 6%）、戦術物資の独立抽選（medkit 20% / smoke_bomb 14% / sonar_compass 12% / revive_syringe 10%・T2 以上のみ / extract_flare 10%・T2 以上のみ）、キュレートド・レア（1 箱 T3 以上 2 個・T2 以下 1 個、TREASURE_FEVER で +1 個。金リンゴ・経験値瓶・エンダーパール・ダイヤ・エメラルド・エコーシャード・ネザライトスクラップ・トーテム・エンチャ本）。
- **モブドロップ**: エリート＝遺物 1 確定＋30% 封印書＋25% 戦術＋**確定レイド鍵 1 本**。通常モブ＝18% 遺物＋10% 戦術＋40% レア。バニラドロップは消去。
- **レイド鍵の供給**: 宝箱 1 個への保証配置（施錠金庫以外）＋エリート毎＋行商人＋深層ハンター。供給過多で鍵ゲート（施錠金庫・予備脱出）の希少性が薄れている。
- **入場課金の詳細**: 1 人ずつ逐次 `postSinkChargeAsync`（冪等キー `raid:entry:<runId>:<playerId>`、5 秒タイムアウト）。途中失敗時は既に COMMITTED の先行メンバーだけ自動返金し、当該者が `OUTCOME_UNKNOWN` の場合は二重付与防止のため返金を保留。突入確定時に CD＋出撃回数を 1 回の保存で記録。
- **換金**: ロビー一括換金は所持脱出済みお宝を 1 クリック換金（`RaidArtifactExchangeService`、非同期 `postSourceRewardAsync`・冪等 `idem`、5 秒タイムアウト）。闇市ザン買取（`fugu-villager-bridge`）は鑑定額の **100%**（売却レート割引なし）。抽出後は `raid_loot` が外れ、戦術物資・レイド鍵は使用不可・売却不能の「死にアイテム」になる。
- **迷宮の行商人の交換内容**（`RaidPeddlerGui`）: ① 応急回復キット×2＋スモークボム×1（下限 ¥1,000・在庫 2）② 探知ソナー×1＋蘇生注射器×1（下限 ¥2,000・在庫 2）③ レイド鍵×1（下限 ¥3,000・在庫 1）④ パーティ戦術バフ（耐性 I＋速度 I＋攻撃力 I 180 秒・下限 ¥2,500・在庫 1）。対価は現ラン未抽出遺物 1 点を自動消費。
- **脱出ボーナス**（`fugu-combat` 連携）: 抽出成功で XP 250/500/1,000/1,800＋証明 1/2/4/6（Tier 別、`RaidCombatSoftDep`）。**ボス討伐は抽出成功の条件ではない**（入口→出口直行でも「脱出成功」判定・最速更新）。
- **タイムアウト保持**: 戦利品の総ユニット数 × `timeout-keep-ratio`（既定 0.5）をユニット単位で一様無作為抽出して保持。カーソル/クラフト枠の自前品は 36 枠へ収容、溢れは郵便。現ラン外・孤児タグは削除。

### 2.6 戦績・ランク・やり込み

- `RaidStatsStore`（`raid-stats.yml` 原子保存、更新ごとに全件書換）: 開始回数・脱出回数・死亡・タイムアウト・ボス討伐数・累計お宝・最高 1 周お宝・Tier 別最速クリア・Tier 別 CD。
- ランク 4 段階（`RaidRank`）: 見習い探索者 → 熟練レイダー（脱出 5 **OR** お宝 50k。定義上の boss 1 は未使用）→ 深層踏破者（脱出 15 **OR** ボス 3 **OR** お宝 250k）→ 炉心の覇者（脱出 30 **AND**（ボス 10 **OR** お宝 1M））。**ランクに報酬・特典はない（表示のみ）**。
- ランキング Top5 3 種（脱出数 / 最高 1 周お宝 / ボス討伐数）、MVP トラッカー（与ダメ・獲得お宝・救助回数・討伐数。**報酬なし・表示のみ**）、図鑑 31 種（B-198 テクスチャ＋モデル、**閲覧専用で収集登録・コンプ報酬なし**）。
- 封印書抽選（`fugu-combat` `RaidSkillRollMath`）: レアリティ 4 段（COMMON/RARE/EPIC/LEGENDARY）。ボス産 T1 重み `{400,400,170,30}`・T2 `{250,430,250,70}`・T3 `{120,380,350,150}`、非ボス T1 `{650,280,60,10}`・T2 `{450,380,140,30}`・T3 `{300,420,220,60}`。奥義率はボス 10/15/25%・非ボス 5/8/12%。Lv 範囲はボス min 1/2/2・max 3/3/4、非ボス min 1/1/2・max 2/3/3。開封成功時のみ 1 冊消費、仮想倉庫満杯時は郵便フォールバック。
- **未実装のやり込み余地**: 図鑑の収集登録・コンプ報酬、デイリー/ウィークリー目標、実績・称号報酬、専用交換所、シーズン制など（現状は閲覧・記録・ランクのみ）。

### 2.7 導線・UI（詳細）

**コマンド（`RaidCommand`）**
- プレイヤー: `/raid`（54 枠ロビー GUI。レイド内/アクティブ中はステータス 1 行）、`/raid ui [sortie|party|stats|codex|op]`（Companion 専用 UI。`op` は要管理者。レイド内拒否）、`/raid party create|invite <player>|join <leader>|leave|ready|kick <player>`、`/raid start [tier1..tier4] [seed]`（seed は管理者のみ・パーティ時はリーダー＋全員 Ready 必須）、`/raid join`、`/raid leave`、`/raid status`。
- 管理者（`fugu.raid.admin`）: `/raid end`、`/raid resetcd <player>`、`/raid rebuild [seed]`、`/raid map [floor]`、`/raid metrics`、`/raid test [seed]`、`/raid test items [give]`（展示 9 種付与・換金不可）。
- タブ補完: ルート・`ui` タブ・`party` サブ・`start` tier・`map` floor・`resetcd` オンライン名。`party invite/join/kick` のプレイヤー名は補完なし、`ui` の数値 `0..4` は補完に出ない。
- レイド内コマンド制限（`RaidCommandGuard`）: 既定 allowlist `raid,msg,tell,w,r,reply,list`。OP も既定でブロック（`block-commands-for-op: true`）。`raid.run.allowed-commands` で置換可。`/raid ui`・`/raid party *` は個別ハンドラでも拒否。

**クラシック 54 枠 GUI（`RaidLobbyGui` / `RaidStatsGui` / `RaidPeddlerGui` / `RaidItemShowcaseGui`）**
- ロビー: スロット 10/12/14/16 = Tier1〜4、28〜31 = メンバー枠、33 = 戦績、38 = パーティ作成/離脱、40 = 準備完了、42 = 開始、44 = 鑑定お宝一括換金、53 = 閉じる。
- **欠落**: 招待送信・招待承諾・キック・途中参加ボタン・`/raid ui` 案内・OP メニュー・マップ表示が**存在しない**（lore のコマンド案内のみ）。ソロ時の準備完了ボタンは「ソロモードは常に準備完了です。」と返すだけ。
- 戦績 GUI: 個人戦績・Tier 別最速・Top5 3 種・ロビー戻り。行商人 GUI（27 枠）は `RaidEncounterService` 側で処理。展示 GUI（54 枠・OP 限定）は 31 種配置だが `give` サンプルは 9 種のみ。

**`/menu` 導線（`fugu-command-hub`）**
- ホームおすすめ（`HOME_RECOMMENDED`）: `raid_start` のみ。実行すると `/raid start`（引数なし）→ パーティ無しは既定 Tier 1 で**ロビー・Tier 選択・確認なしにソロ出撃＆1,000 コイン課金**。
- 冒険タブ: `raid`（/raid・54 枠）/ `raid_ui`（/raid ui）/ `raid_start`（/raid start）/ `raid_join`（/raid join）/ `raid_status`（インラインパネル）。管理タブ: `op_raid`（インライン）。
- `raid_status` インライン: 稼働状態・称号・パーティ/受信招待・所持お宝・通算戦績＋アクション `open_ui` / `join_run` / `cancel_wait` / `sell_artifacts` / `refresh`。
- `op_raid` インライン: メトリクス・稼働状況・参加者一覧・入力欄 1 個（シード or プレイヤー名）＋アクション `open_op_ui` / `open_codex_ui` / `op_end` / `op_rebuild` / `op_resetcd` / `refresh`。
- レイドワールド fail-closed: `HubSecurity` がワールド名 `fugu_raid` 完全一致で `/menu`・`/menu` チャネルを拒否（ワールド名を変えた場合は追従必要）。

**Companion 専用 UI（`FuguRaidScreen`・442×256 案C 石造り v2）**
- 左ドック: `← メニュー`（`HubClientMod.requestOpenMenuEntry` 経由で `/menu` へ）・残高ピル・称号/戦績・稼働状況＋クイックアクション（途中参加/待機中止）・所持お宝＋一括換金・旧 GUI 切替・更新。
- Tab0 出撃: Tier カード 4 枚（選択・CD 残り・短縮ボス名）、詳細井戸、出撃ボタン（可否理由: レイド中/他稼働/CD/非リーダー/未 Ready/ソロ・パーティ表記）。
- Tab1 パーティ: 作成/離脱・準備完了/解除・メンバー一覧（最大 4・リーダーは非リーダー追放可）・受信中招待（最大 4・承諾）・オンライン候補（4 件/ページ・招待）。
- Tab2 戦績: 個人戦績・Tier 別最速・ランキング 3 種切替＋上位 5。
- Tab3 図鑑: フィルタ 3 種（全 31 / お宝 25 / 戦術・鍵 6）＋9×4 バニラスロット棚（`ITEM_MODEL` 付き）＋詳細井戸。
- Tab4 OP 管理（管理者のみ）: 監視コンソール・入力欄 1 個（シード or 名前）・強制終了/マップ再生成/CD リセット/サンプル付与/最新化。
- 通知バー（`StickyNotice` 4.5 秒保持）、1 秒周期のスナップショット更新（`tickOpenViewers`）、`seq` 逆転ガード。レイド内は起動不可・入場時に `open=false` で強制クローズ。
- プロトコル: `fugu:raid_ui_s2c`（`FRU1` v1・上限 131,072 B）/ `fugu:raid_ui_c2s`（`FRA1` v1・上限 4,096 B・18 アクション・120ms レート制限、ただし `refresh`/`close` は除外）。

**HUD（`RaidHudOverlay` / `RaidHudBridge`、`FRH1` v1・`fugu:raid_hud_s2c`・上限 32,768 B、4Hz）**
- 表示: Tier 名＋残り時間（120 秒未満で赤）・フロア/テーマ/部屋名・変異ラベル・ミニマップ（訪問済みセルのみ・最大 64 セル・リンク線・出口/エレベーター/ボス/自位置マーカー）・所持推算「`¥n | 品n | 鍵n`」・脅威度バー・味方行（最大 4: 階/距離/ダウン残秒）・上部バナー（ボス HP/フェーズ「[激昂]」、抽出/警報/リフト進捗、ダウン残秒）。
- HUD 設定は `CombatClientSettings` の `HudPart.RAID_HUD` / `RAID_BANNER` で位置・スケール・不透明度を編集可。
- 制約: Tier 4 は wire 上 `tier=3` に丸めて `tierName`/`floorCount=4` で区別（v1 互換）。HUD 味方は「パーティ」ではなく「ラン参加者」から最大 4 名（途中参加で溢れ得る）。警報は抽出中ラベルのみ。HUD にイベント通知/トーストはない。

**Map 連携（`RaidMapEventProvider`）**
- レイド `ACTIVE` 中のみ `BOSS_RAID` カテゴリのバナーイベントを 1 件配信（`locationVisible=false`・座標秘匿、参加人数・Tier 名・期限のみ）。

**制約・未実装（導線/UI の要点）**
- 招待のリアルタイム通知なし（チャット 1 通のみ・TTL 60 秒）。受信招待行は `leaderName (残秒)` のみで、送信済みの `tierName`/人数/最大人数を描画に使っていない。残秒もクライアントでカウントダウンしない。
- `invite` の事前パーティ作成要件が経路で不一致（コマンドは `NOT_IN_PARTY`、Companion はソロ時に自動でパーティ作成）。
- UI を閉じている間は状態更新なし。他画面（チャット入力中など）に `open=true` が来ても `RaidUiNetworking` が無視する場合あり（サーバは open 済みとして扱う）。
- OP 入力欄が 1 個でシードとプレイヤー名を共用、最大長も Hub 32 文字 / Companion 64 文字で不統一。
- 表示中は 1 秒ごとに全項目（Top5 3 種・所持査定スキャン・オンライン候補走査）を再計算して最大 131KB 送信。`refresh` はレート制限外。
- `resetcd`/`rebuild`/`end` のロジックがコマンド・Companion ブリッジ・Hub パネルの 3 箇所に重複。
- `RaidUiWireCodec` の `MAX_PARTY_MEMBERS=8` と実パーティ上限 4 が不一致（将来拡張の予備）。
- `/raid status` は生の English キー列（`world=... built=... state=...`）。`/raid map` は管理者専用。
- 図鑑 31 種はサーバー（`RaidArtifactCatalog`/`RaidTacticalItems`/`RaidItemModels`）とクライアント（`RaidCodexCatalog`）で二重定義。展示 GUI は 31 種中 9 種のみ付与。

**検証資産**
- Mineflayer ライブ: `b149-raid-reborn.mjs`（2-Bot 5 ステップ）、`b173-raid-abyss-events.mjs`（T4 5 ステップ）、`b159-raid-decor-tour.mjs`（装飾ツアー）、`raidmap-p0/p1`（基盤）、`b140-wave0-stopbleed.mjs`・`b135-menu-hub.mjs`（拒否/レイド内 `/menu`）など。
- 実クライアント: `raid-menu-ui`（9 カット・`RaidMenuUiBotScenario`）、`raid-reborn`（10 カット・`RaidRebornBotScenario`）。
- 単体テスト: `fugu-raid` 58 スイート 444 件、`fugu-companion-client` raid 5 ファイル、`fugu-companion-fabric` `RaidUiFabricContractTest`。

### 2.8 ラン進行・抽出・ダウンの主要数値（実装確認）

- **状態機械**（`RaidRunState`）: `IDLE → STARTING → ACTIVE → FINISHING → ENDED`。参加者は `ACTIVE/SETTLING/EXTRACTED/DEAD/TIMED_OUT/LEFT/QUIT`。精算は 1 人 1 回限り（`tryBeginSettlement` で原子的に SETTLING）。
- **開始**: ソロ/パーティとも非同期決済 → 生成 → 全員同時突入。パーティは最大 4 人・全員 Ready・リーダーのみ開始可。開始者の `starters.size()` が `partySize` に固定される（途中参加で再計算しない）。
- **ティック**: ラン進行は 10 tick（0.5 秒）周期。ボス/警報/遭遇/脅威度/抽出を更新。
- **脅威度**（0〜100）: 経過割合×65 ＋ 警報 +25 ＋ ボスフロアに誰か +10 ＋ 呪いの祭壇 +30（主抽出警報中は 100）。深層ハンターは `>= 60` で 1 回出現。
- **抽出**（`RaidExtractionTracker`）:
  - 主抽出: EXIT 中心・**半径 4.0m**（`max(4.0, extractRadius)`）・15 秒・`|dy| <= 2.5`・同フロア。ダメージでは中断しない。
  - 予備抽出: SECONDARY_EXIT 中心・半径 3.0m・8 秒。ダメージでキャンセル。同階ブレーカー起動／予備フロア解放／レイド鍵 1 本の**自動消費**／脱出フレアで解放。
  - 主抽出防衛: 開始時に警報 15 秒＋`EVENT_RAID_HORN`。2 秒後ウェーブ 1（2 体）、8 秒後ウェーブ 2（3 体）。**1 ラン合計 6 体上限**。モブ種は Tier 別ペア。出現位置は exit に接続する非セーフ隣接セル中心（無ければ同階の非セーフセル先頭）＝出口から 1 セル（ストライド 25 ブロック）離れ得る。
- **ダウン/蘇生**（`RaidDownedService`）: ダウン 15 秒、救助 2.5 秒（しゃごみ継続 or 0.8 秒以内の右クリック連打）、救助半径 3.0m、蘇生後 HP 50%＋RESISTANCE II 3 秒。ダウン中は SLOWNESS X・JUMP_BOOST 128・GLOWING。他に生存中のオンライン参加者がいない場合は即全滅。蘇生注射器は半径 4.0m・HP 60%・3 秒無敵。
- **精算**: 抽出成功＝戦利品保持／死亡・離脱・切断＝戦利品全ロスト（自前装備は保護・カーソル/クラフト枠は収容 or 郵便）／タイムアウト＝所持数の 50% を無作為保持。`activeParticipants` が空になるとラン終了。

### 2.9 ダンジョン生成の主要仕様（実装確認）

- **グリッド**: 3×4 = 1 フロア 12 セル（全 Tier 共通）。総セル数 T1 24 / T2・T3 36 / T4 48。各階は DFS スパニングツリー＋未接続の東/南隣接ペアの **18%** でループ辺を追加。
- **エレベーター**: 全階で同一 (x,z) の 1 シャフトのみ。入口 (0,0) と出口 (W−1,D−1) は除外。階間連結はこの 1 点だけ。
- **特殊セル**: ENTRANCE=(0,0,0F)、EXIT=(W−1,D−1,最上階)。SECONDARY_EXIT は `floorCount−2` 階（T1 は 1F、他は 2F）にランダム 1 セル。BOSS_ARENA は最上階で **EXIT へのマンハッタン距離が最小のセル**（LOOT 以外優先）に配置。
- **部屋サイズ範囲**: CORRIDOR 8〜12 / ELEVATOR 10〜14 / LOOT 10〜15 / ENTRANCE・EXIT 14〜18 / SECONDARY_EXIT 12〜16 / JUNCTION 16〜25 / BOSS_ARENA 20〜25。`cellStride=25`。
- **1 セル = 1 部屋・1 セルテンプレート**（複数セル連結の大広間・L 字・中庭はなし）。53 テンプレートをテーマ×種別の重み付き抽選で割当（シード決定論）。
- **宝箱/モブ配置**: チェストは部屋外側角 3 アンカーから 1〜3 個（`RaidLootTier` でロール数 4〜7）。モブは内側角 3 アンカー（slot 0〜2）。フロア別モブ上限は config 12（最大 32）で、計画数約 16〜17 体を `(floor, cellZ, cellX, slotIndex)` 正準順に切り捨て。
- **テンプレート内訳**（§2.2 の通り 53 種）: VAULT_FORGE には T4 精鋭 `TIER_4_ELITE_VAULT` テンプレートが 2 種（重み合計 3／LOOT 重み合計 10）あり、T1・T2 の最上階でも抽選対象。
- **安全検証**: `RaidRoomTemplate.assertSafety` が P0 歩行/頭空間・ドア開口・アンカー障害物・禁止マテリアル・LAVA 密閉等を検査し、違反時は例外→生成失敗（fail-closed）。記録済みテストは 53 テンプレート×接続×サイズの 274,752 通り。
- **配置・装飾**: 非同期合成（ワーカー 1〜8・自動 1〜4）→ 3.0ms/tick・最大 4,096 ブロック/tick で適用。チャンクチケット管理、表示エンティティ上限 320（通常室 10・特別室 12・ボスアリーナ 20）。エレベーター/ギミック/チェスト/抽出ビームの表示は `RaidDecorDisplayService` が動的更新。

---

## 3. 実装構造

- 主要サービス（`FuguRaidPlugin` 配線）: `RaidRunService`（3,398 行・ラン進行/精算/保護の中枢）、`RaidRoomArchitecture`（2,724 行）、`RaidBossService`（2,483 行）、`RaidRoomTemplate`（2,284 行）、`RaidDecorPlan`（1,812 行）、`RaidEncounterService`（1,678 行）、`RaidRoomCatalog`（1,622 行）、`RaidMobService`（1,593 行）、`RaidWorldService`（1,394 行）、`RaidModuleSynthesizer`（1,335 行）、`RaidDecorDisplayService`（1,197 行）、`RaidBossFx`（1,038 行）、`RaidHubPanelProvider`（935 行）、`RaidUiWireCodec`（946 行）、`RaidGimmickService`（980 行）ほか。
- 依存（`build.gradle.kts`）: compileOnly で `fugu-contracts` / `fugu-core-api` / `fugu-rewards-bridge` / `fugu-bags` / `fugu-combat` / `fugu-potions` / Paper API。`plugin.yml` softdepend: FuguCore, FuguBags, FuguAuction, FuguPlayerUx, FuguCombat, FuguPotions, FuguGacha, FuguCrafting, FuguVillagerBridge, BetterModel。
- 永続化: プラグインデータフォルダ（`plugins/FuguRaid/`）の `raid-stats.yml`、`pending-recoveries.yml`（Write-Ahead リカバリ）、`config.yml`。`pending-recoveries.yml` は起動時読込＋`RaidRecoveryReconciler` で照合。
- 付随アセット: `distribution/resourcepack/fugu-gacha/assets/fugu_raid/` に 93 ファイル（items 31 / models/item 31 / textures/item 31）、`distribution/configs/bettermodel/models/raid_*.bbmodel` 4 体＋テクスチャ、`distribution/boss-models` 生成スクリプト群。
- テスト: `fugu-raid/src/test/java` 61 ファイル（テストクラス 58＋支援 3）。幾何全網羅（274,752 通り）、B-197 予兆/VFX、B-198 モデル/テクスチャ 31 種、遭遇/行商人/ミミック、変異/T4 ボス、P4/P5 保護/回復境界、UI/ワイヤ往復など。`@Test` 総数 444（パラメータ化・Nested なし）。テストが薄いクラス・未参照クラスは §5.2b 参照。

---

## 4. テスト・検証状況（2026-12-18 時点）

- **今回再実行**: `:fugu-raid:test --rerun-tasks --no-daemon` → **58 suites / 444 tests / 0 failures / 0 errors / 0 skipped**、`BUILD SUCCESSFUL`（ログ: `%LOCALAPPDATA%\Temp\fugu-analysis\b-raid-baseline-test.log`）。
- **既存検証資産**:
  - ライブ（Paper 26.2）: `b149-raid-reborn`（2-Bot 5 ステップ）、`b173-raid-abyss-events`（5 ステップ）、`raid-menu-ui` 実クライアント（9 カット）、`raid-reborn` 実クライアント（12 ステップ/10 枚）。
  - 過去の検証記録: B-149（単体 809 件全 PASS・パトロール・ライブ 2 連・Visual QA 10/10）、B-173（407 件・T4/遭遇 2 連・Visual QA 11 枚）、B-198（418 件・31 種テクスチャ・Visual QA）、B-213（1,013 件・専用 UI 2 連・Visual QA 13 枚）。
- **残る検証ギャップ**:
  - B-222 指摘の P0/P1 修正後の回帰テスト・検証は未実施（修正自体が未着手）。
  - ユーザー実機での最終手触り確認（T1〜T4 全体のテンポ・経済感）は未完了（B-092 本番配備も未承認）。
  - 既存ライブシナリオは T1 と T4 の特定経路が中心で、T2/T3 全体・全変異・全遭遇・全ボス技の網羅ではない。

---

## 5. 課題・リスク（コード・台帳で確認済み）

### 5.1 未修復の既知欠陥（B-222 / 2026-12-11・主なもの）

| ID | 重要度 | 内容 | 現行状態 |
|---|---|---|---|
| `B222-D026` (`G7-M40-01`) | **P0** | 脱出済み鑑定遺物（最大 ¥38,000）・レイド鍵・戦術物資・スキル封印書の地上ワールドでのブロック設置 / エンダーアイ投擲 / クラフト・醸造・金床消費による資産完全消失 | 未修復（`RaidProtectionListener` は `fugu_raid` ワールド限定のまま） |
| `B222-D027` (`G7-M40-02`) | **P0** | `RaidArtifactExchangeService` が非同期 `postSourceRewardAsync` 呼び出し前に Write-Ahead 永続化なしでアイテムを即時消去。シャットダウン競合・`OUTCOME_UNKNOWN` 時に鑑定お宝が補償不能ロスト | 未修復（コード 130〜270 行に事前退避なし） |
| `B222-D186` (`G7-M40-03`) | P1 | `RaidEntryBillingService` の返金非同期失敗時リトライ欠落（一発ロックアウト）＋`issuedRefundKeys` 無制限成長 | 未修復 |
| `B222-D187` (`G7-M40-04`) | P1 | `RaidDownedService` が `JUMP_BOOST` amplifier **128** を付与（超高高度ジャンプ可）。Q ドロップ漏れ・しゃがみ蘇生直後の無敵欠落・既ダウン者死亡時の全滅判定スキップ | 未修復（553 行に `JUMP_BOOST, 400, 128` を確認） |
| `B222-D188` (`G7-M40-05`) | P1 | `/raid join` にパーティ所属/招待チェックと最大人数（4 人）上限がない。第三者の無断乱入と「ソロ開始→後入り大人数」による HP スケーリング（最大 ×2.65）バイパス | 未修復（`RaidRunService.joinRun` 896〜997 行に招待/上限検証なし） |
| `B222-D189` (`G7-M40-06`) | P1 | ボス封印柱（T2/T4）の非死亡消滅時に被ダメ 50% 軽減が永続固定されるソフトロック。`persistent=false` の中ボスのチャンクアンロード無音消滅 | 未修復 |
| `B222-D190` (`G7-M40-07`) | P1 | 仮想 HP スケーリング `hpScale < 1.0` を防具軽減前の `event.getDamage()` に乗算し、実質耐久が約 2〜3 倍化・トドメ判定不発 | 未修復 |
| `B222-D191` (`G7-M40-08`) | P1 | 予備脱出エリア（半径 3.0m）を横切るだけで右クリック確認なしに所持レイド鍵が自動消費され、最上階の施錠金庫が解錠不能 | 未修復 |
| `B222-D192` (`G7-M40-09`) | P1 | `STARTING` フェーズ（決済中/生成中）での `/raid leave` キャンセル漏れ・全員離脱後のグローバル `STARTING` ロック残留・`deliveredExtractSlotSeq` 無制限リーク | 未修復 |
| `B222-D193` (`G7-M40-10`) | P1 | 空 `catch (Throwable ignored)` 多用（監査時 70 箇所 → 現行 71 箇所、`catch (Throwable` 全体 88 箇所）。アイテム補償ドロップ・ミミック鍵救出・行商人付与失敗などの重大経路を隠蔽 | 未修復 |
| `B222-D266` (`G7-M40-11`) | P2 | Companion 専用 UI の `start_run`/`join_run` が事前検証・決済完了前に画面を即時クローズし、エラー通知や待機キャンセル導線が画面上で機能しない | 未修復 |
| `B222-D267` (`G7-M40-12`) | P2 | `raid.run.extract-seconds` がデッド設定、`RaidRoomCatalog` Javadoc の旧件数表記（39 テンプレート）残存 | 未修復 |

### 5.2 レイドを跨ぐ保護・整合の残課題（B-222 他）

- `B222-D010` (`G5-M18-03`) **P0**: アレイペット自動回収が `raid_loot` 刻印・他ラン遺留品制限をバイパス（レイド内で回収させた戦利品が未刻印のまま持ち帰り可能）。`/pet call`・`/pet revive` にレイド制限なし。
- `B222-D036` (`G5-M44-02`) **P0**: `/fish`・Companion C2S・チェスト GUI がレイド内ガードを持たず、水槽召喚・換金で密輸可能。`FishDisplayManager.placeDisplay` に禁止ワールド検査があるだけで `removeDisplay`・`FishCommand`・`FishingCompanionBridge`・`FishingChestGui` は未ガード。
- `B222-D098` (`G5-M18-05`) P1: `/rtp`・`/mirror` がレイド制限を課金前に検証せず SINK→返金往復。`/menu` からは即時成功と誤通知。
- `B222-D118` (`G5-M21-03`) P1: `CrazyPackSpawner` がレイド等を除外せず召喚。
- `B222-D149` (`G7-M30-01`) P1: レイドワールド内リログで `/menu` (`fugu:hub_c2s`) の `HELLO` が無応答破棄。
- `B222-D150` (`G7-M30-02`) P1: `/kasegi` GUI に `fugu_raid` 隔離ガードなし。クリック時の `fugu.guide.use` 再検証漏れ・Companion `/menu` 復帰バイパス。
- `B222-D151` (`G7-M30-03`) P1: `HubDashboardService` の非同期フェッチ重複時コールバック消失＋世代カウンタ Map 無制限リーク。
- `B222-D152` (`G4-M31-01`) P1: `/trade` で取引禁止 PDC（未脱出戦利品・レイド鍵・封印書等）が移転可能。
- `B222-D155` (`G4-M32-02`) P1: ライブオークション `/auction sell` でレイド未脱出戦利品・禁制品の出品禁止バイパス。
- `B222-D148` (`G6-M29-03`) P1: `BagGuiListener.withdraw` が満杯時に足元ドロップ。`fugu-bags` 単体に `fugu_raid` 隔離ガードなし。
- `B222-D182` (`G6-M39-04`) P1: ネクロミニオンが別ワールド（`fugu_raid` 等）へ無制限追従ワープ。
- `B222-D184` (`G6-M39-06`) P1: `TrainingDummyService.onPlace` が保護領域・`fugu_raid` 未検証で ArmorStand 強制スポーン。
- `B222-D163` (`G5-M34-05`) P1: `PotionListener.onDamage` が `isHuntBoss` のみ参照しレイドボスに与ダメボス制限が効かない。
- `B222-D123` (`G5-M22-06`) P1: `JobSkillCastNet` が `isLiquid` 判定で溶岩も水扱い→魚＆ガチャ券湧出、レイド/保護区域検査なし。
- `B222-D025` (`G6-M39-02`) **P0**: `PlayerCombatStore` のメインスレッド同期全量 YAML 書込（レイド書開封・退出等）＋破損時空上書き。B-248 是正は D011/D014 のみ。
- `B222-D260` (`G6-M35-05`) P2: `/craftlevel` の権限未設定＋`CraftGuiListener` のレイド内継続クリック遮断漏れ。
- `B222-D230` (`G2-M11-16`) P2: `FuguRaidScreen` に状態変更系 C2S のクライアント側デバウンスなし（高速連打で出撃・招待等が重複送信）。
- `B-239` 計画: レイド内の `RaidDownedService` 右クリック救助を侵さない配慮が必要（未実装計画）。

### 5.2b 既存の強化構想・未マージ資産・テスト穴（棚卸し）

- **B-230**: 当時の割当記録。現在の範囲・承認は別提出の計画書で確認し、B-258は先行B-230/B-257の実装完了と統合証跡を待つ。
- **未マージブランチ `feat/b251-boss-life-circulation`（main より 1 コミット先行・未検証）**:
  - レイド残滓付与（Slice 1c）: 脱出成功で参加者全員 1 個＋MVP +1 個（`鉄心/霊骨/炉心/虚核の残滓`）、`RaidMailboxFallback` 配送、強制停止時は MVP 付与なし。`RaidResidueItems/Rules/Service/Store`＋`RaidRunService`/`FuguRaidPlugin` 変更（+1,616 行）。2-Bot ライブ・実クライアント・Visual QA 未実施。**前提とされた G7-M40-01/02 はブランチ内でも未修正**。
  - 計画書 `B-251-BOSS-LIFE-CIRCULATION.md` に **Wave B「レイド 4 ボス深化」の設計値が確定済み**: 弱点属性（アイアン・ウォーデン=雷／アーク・リッチ=光／フォージ・タイタン=氷／ヴォイド・ソヴリン=光）、体勢ゲージ 0〜100（崩し 3.0 秒・被ダメ 1.5 倍・崩し後 20 秒停止・蓄積 +2/+4/+12/+12/+25）、固有深化（鉄壁構え背面ヒット・詠唱中断・反撃窓 2 倍等）。既存柱ブレイク優先・既存遺物/報酬不変。Wave C は未着手。
- **未マージブランチ `feat/b243-legacy-plugins`（7 コミット先行）**: `RaidQolQueryBridge`（Q-17 復帰権利 7 条件 / Q-22 保護ブロック SPI）、`RaidRecoveryStore` loadGeneration 等、テスト 3 本。計画書上は「実装未着手」表記だがコミットは存在。
- 旧資産（参考のみ）: `b130-b132-complete`（旧 P2〜P5 完全実装・501 ファイル。B-149 で「丸ごとマージ禁止」）、`wip/jolly-wolf-tab-pay`・`wip/quiet-wolf-b135-b138-menu-hub-ui`（旧レイド/WIP 退避）。
- **B-222 監査が挙げたテスト穴 8 件（全件未着手）**: ① 抽出後アイテムの地上設置・投擲・クラフト拒否テスト ② 換金の停止中 `EXPLICIT_REJECTED`/`OUTCOME_UNKNOWN` 無損失リプレイテスト ③ 返金再試行・`issuedRefundKeys` 上限テスト ④ ダウン中のジャンプ抑止・Q ドロップ/スワップ拒否・蘇生後無敵テスト ⑤ `joinRun` 非パーティ拒否・4 人上限テスト ⑥ 封印柱無効化時の 0.50x 解除自己修復・防具込み `hpScale` 整合テスト ⑦ 予備脱出口通過のみで鍵非消費テスト ⑧ `STARTING` 中 `/raid leave` キャンセル・即時 IDLE 復帰テスト。
- **単体テストが薄いクラス**: `RaidDownedServiceTest` 1 件、`RaidGimmickServiceTest` 1 件、`RaidCompanionBridgeTest` 2 件、`RaidHudBridgeTest` 2 件、`RaidExtractionDefenseTest`/`RaidEscapeGuardRegressionTest`/`RaidMutatorTest`/`RaidLobbyInviteQueryTest` 各 2 件、`RaidProtectionTest` 3 件（述語のみ）、`RaidBossServiceTest` 5 件、`RaidEntryBillingTest` 6 件、`RaidArtifactCatalogTest` 5 件。テストから一切参照されない本番クラス 6/105（`RaidBagSoftDep`/`RaidGimmickType`/`RaidInventorySlots`/`RaidPotionSoftDep`/`RaidWave4LootPopulator`/`VoidChunkGenerator`）。
- 持ち越し小粒: `RaidBossFx` の eager `Sound.*` 評価（B-197 P2-2）、スキル封印書の専用テクスチャ化見送り（B-198）、中間階リフト方向ヒントの `FRH1` v2 案（B-149 任意メモ）、0 ダメ/非有限ダメ early return。

### 5.2c 新規検出（経済・保護・精算の深掘りで確認）

| 重要度 | 内容 | 根拠 |
|---|---|---|
| **P1** | **通貨スケール結合の不整合**: 遺物価値は `MINOR_PER_COIN=100` 固定（`RaidArtifactCatalog:17` / `RaidArtifactItems:132`）だが、ロビー換金は `config.minorPerCoin()`（`raid.entry.currency-scale` 0〜6）で除算（`RaidArtifactExchangeService:121-122,213`）。入場料・行商人下限は同設定を乗算、闇市ザンは独自 `currency-scale: 2`。設定を 2 以外にすると換金額が 10^(2−scale) 倍（scale=0 で 100 倍、scale=4 で 1/100）にずれる | `RaidConfig.java:236-248`, `RaidEntryBillingService:157-162`, `fugu-villager-bridge/config.yml:1-2` |
| **P1** | **オフライン参加者のタイムアウト/停止精算漏れで 100% ロスト**: `endRunTimeout` は `player == null || !player.isOnline()` を `continue`（`RaidRunService:2040-2043`）。再ログイン時は非参加者扱いで `stripNonParticipantOnRecovery` が旧ラン戦利品を全削除（`1541-1546, 2477-2528`）。50% 保持が適用されず戦績も未記録 | `RaidRunService.java` |
| **P1** | **決済中の `/raid leave` が無効**: 決済完了後に `enqueuePendingStarter` するため、決済待ち数秒間の離脱要求は状態 STARTING で失敗し無反応のまま引き込まれる | `RaidRunService:592-655, 818-870, 1024-1034` |
| **P1** | **`outcomeUnknown=true` の保留アイテムが恒久解決不能**: Reconciler は unknown が立つと再送結果が `EXPLICIT_REJECTED`/`CORE_UNAVAILABLE` でも常に保留し続け、インベントリ返却へ進まない。プレイヤーへの unknown 通知もない | `RaidRecoveryReconciler:190-201`, `RaidRunService:2670-2676` |
| **P2** | **タイムアウト時の一時保管ボス封印書が全損**: `settleTimeoutForPlayer` 冒頭で `pendingBossTomesByPlayer.remove(uuid)`。50% 保持対象外 | `RaidRunService:2071` |
| **P2** | **抽出後の戦術物資・レイド鍵が死にアイテム**: `isCurrentRunLoot` / `isCurrentRunKey` 必須のため次ランで使えず、闇市も拒否・換金 0 | `RaidTacticalListener:171-179,237-245`, `RaidGimmickService:180-188`, `RaidArtifactItems:114-122` |
| **P2** | **返金済みメンバーの同ラン `/raid join` 不能**: 初回課金と途中参加で同一冪等キー（reason のみ相違）のため `IDEMPOTENCY_CONFLICT` → 決済失敗 | `RaidEntryBillingService:201,238-239,301`, `CurrencyCore:695-706` |
| **P2** | **パーティ決済中の脱退・キック後も課金・突入**: 課金前スナップショットのまま処理し、完了後にメンバーシップ/Ready を再検証しない | `RaidRunService:804-807, 826-870` |
| **P2** | **郵便エラー分類の不整合（二重付与リスク）**: `mapErrorCode` は `INTERNAL` を `EXPLICIT_REJECTED` 扱い、`RaidEntryBillingService` / `RaidArtifactExchangeService` は `OUTCOME_UNKNOWN` 扱い。Reconciler が確定未払いとしてインベントリ返却する可能性 | `RaidMailboxFallback:193-201`, `RaidEntryBillingService:656-658`, `RaidArtifactExchangeService:434-437` |
| **P2** | **郵便先送り→クラッシュ窓の自前装備二重取得**: Write-Ahead 前にカーソル/クラフト枠溢れを郵便送信してからメモリ書換。落ちると郵便済み＋インベントリ残存の二重取得余地 | `RaidRunService:1857-1910`, `RaidSettlementPlanner:268-303` |
| **P2** | **`sumCarriedLootCoins` の過小評価**: 非遺物戦利品を既定 1 コイン評価。封印書・戦術・鍵・経験値瓶等が過小計上され、累計お宝・最高額・お宝 MVP・ランク進行に影響 | `RaidRunService:2947-2963`, `RaidTreasureGenerator:209-214` |
| **P2** | **ボス討伐なしでも「脱出成功」**: `settleExtract` が無条件に `recordExtraction`・最速更新・脱出ボーナス付与。入口→出口直行で最速記録可能 | `RaidRunService:1963-1966` |
| **P2** | **`RaidRank` 条件の不整合**: VETERAN の `minBossKills=1` が評価式で未使用。ABYSS は OR、FORGE は AND で一貫しない | `RaidRank:6,26-41` |
| **P2** | **`RaidRecoveryStore`/`RaidStatsStore` の 1 件破損→全件隔離**: スキーマ違反 1 件でファイル全体を `.corrupt-*` へ隔離し空で起動。自動再取込なし | `RaidRecoveryStore:163-282`, `RaidStatsStore:127-181` |
| **P2** | **P2 指摘の再確認**: `RaidTacticalListener` フレアが実在ポイントと無関係に階フラグだけで消費し得る / 行商人の空き枠 1 枠過大評価 / キャプチャ交換がオフハンド・カーソル未対象 ほか | `RaidGimmickService:641-657`, `RaidEncounterService:550`, `RaidArtifactExchangeService:161-181` |

### 5.2d 新規検出（導線・UI・Companion 連携の深掘りで確認）

| 重要度 | 内容 | 根拠 |
|---|---|---|
| **P1** | **`/menu` ホームおすすめの「レイド開始」が確認なしでソロ Tier 1 を即開始し 1,000 コインを課金**: ホームに出るレイド導線は `raid_start` のみ。`/raid start`（引数なし）→ 既定 Tier 1 で `startRun`。ロビー・Tier 選択・確認画面がない | `HubCatalog:78-79`, `HubChannelHandler:269-272`, `RaidCommand:355-391`, `RaidLobbyService:71-80` |
| **P1** | **クラシック 54 枠ロビー GUI に招待送信/承諾/キック/途中参加/`/raid ui` 案内/OP メニューがない**: lore のコマンド案内のみ。Companion 必須運用でも「旧 GUI」からここへ来るため操作が行き止まりになる | `RaidLobbyGui:34-45,182,195,307`, `RaidLobbyGuiListener:68-161` |
| **P1** | **パーティ招待のリアルタイム通知なし**: Companion UI を閉じているとチャット 1 通のみ。招待 TTL 60 秒に気づけない。UI を開いても受信招待行は `leaderName (残秒)` のみで、送信済みの `tierName`/人数/最大人数を未使用、残秒もカウントダウンしない | `RaidCompanionBridge:398-433,422-426`, `RaidParty:13`, `FuguRaidScreen:1012`, `RaidUiWireCodec:105-120` |
| **P1** | **`b149-raid-reborn.mjs` が現行 `/menu` ホーム配置と不整合（テスト資産の腐敗）**: シナリオはホーム slot 50 に「レイド」ボタンを期待するが、現行 `HubGui` は `HOME_SLOTS` の 7 番目（slot 32）に `raid_start` を置き slot 50 はページ送り用。B-173 以降シナリオ未更新で、再実行すると FAIL する（2026-12-18 直接確認済み） | `b149-raid-reborn.mjs:518-528`, `HubGui.java:35,208-230,281-302` |
| P2 | `/menu` 冒険タブにレイド 5 エントリ（`raid`/`raid_ui`/`raid_start`/`raid_join`/`raid_status`）＋OP `op_raid` と重複し、違いがタイトルだけでは分かりにくい | `HubCatalog:596-665,1316-1330` |
| P2 | Companion UI 表示中は 1 秒ごとに全項目（Top5 3 種・所持査定スキャン・オンライン候補走査）を再計算し最大 131KB 送信。`refresh` は 120ms レート制限対象外 | `RaidCompanionBridge:602-619,670-849,217-224` |
| P2 | OP 入力欄がシードとプレイヤー名で共用、最大長も Hub 32 文字 / Companion 64 文字で不統一 | `RaidHubPanelProvider:607-609`, `FuguRaidScreen:409-447,418` |
| P2 | HUD 味方欄はパーティではなくラン参加者ベースで最大 4 名（途中参加で溢れる）。警報は抽出中のみラベル接頭辞で表示。Tier 4 は wire `tier=3` 偽装＋表示名依存 | `RaidHudBridge:209-215,393-432`, `RaidHudOverlay:614-623`, `RaidHudProtocolCodec:25,131` |
| P2 | `resetcd`/`rebuild`/`end` がコマンド・Companion ブリッジ・Hub パネルの 3 箇所に重複実装（通知文・更新処理に差） | `RaidCommand:187-198,292-312,619-667`, `RaidCompanionBridge:326-333,547-600`, `RaidHubPanelProvider:907-983` |
| P2 | 図鑑 31 種がサーバーとクライアントで二重定義。展示 GUI のサンプル付与は 31 種中 9 種のみ（スモーク・フレアなし） | `RaidCodexCatalog`, `RaidItemShowcaseGui:119-144` |
| P3 | `RaidCommand.hasTestSeedPermission`/`canUseTestSubcommand` は本番未使用。`/raid status` は生 English キー。`/raid map` は管理者専用。`MAX_PARTY_MEMBERS` はワイヤ 8 に対し実パーティ 4 | `RaidCommand:75-85,604-617`, `RaidUiWireCodec:35`, `RaidParty:12` |
| 追加 | レイドワールド判定はワールド名 `fugu_raid` 完全一致（名称変更時の追従必要） | `HubSecurity:5-12` |
### 5.2e 新規検出（戦闘・進行・生成の深掘りで確認）

| 重要度 | 内容 | 根拠 |
|---|---|---|
| **致命的（P0 相当・戦闘進行）** | **主抽出（15 秒防衛戦）が EXIT セーフゾーン内で無効化される**: EXIT は `isSafeRoomType` に含まれ、セーフゾーンはセルスロット全域をカバー。主抽出点は EXIT セル中心。モブはセーフ内プレイヤーをターゲット不可・与ダメ無効・セーフ侵入で home 帰還するため、抽出中プレイヤーは安全。防衛ウェーブは隣接非セーフセル中心（exit から 1 セル＝ストライド 25 ブロック離れ得る）に湧き到達できない。**防衛の緊張感が実質ゼロ** | `RaidMobService:293-329, 964-977, 1034-1036, 1054-1060`／`RaidModuleSynthesizer:1222-1235`／`RaidRunService:3095-3192` |
| **致命的（P0 相当・搾取）** | **ボスアリーナが出口隣接に配置され、セーフゾーンから一方的にボスを攻撃できる**: BOSS_ARENA は EXIT へのマンハッタン距離最小のセルに配置。ボスは `isInsideArena` 外のプレイヤーをターゲット不可（AoE も当たらない）一方、プレイヤー→ボスのダメージにはセーフゾーン判定がない | `RaidLayoutGenerator:391-446`／`RaidBossService:700-733, 1567-1589, 2119-2140, 1623-1647` |
| **高・構造** | **Tier 2 と Tier 3 のダンジョン構成が完全同一**（3F・同テーマ配列・同グリッド・同テンプレート抽選。差は数値スケール・制限時間・変異・入場料のみ）。さらに **T1/T2 最上階の VAULT_FORGE に T4 精鋭 `TIER_4_ELITE_VAULT` テンプレートが 30% で混入**し、封印書率・curated rare 枠・精鋭種が T4 相当のまま適用される | `RaidFloorTheme:21-45`／`RaidLayoutGenerator:224-235`／`RaidRoomCatalog:1037-1090`／`RaidWave4LootPopulator:117-169` |
| **高・戦闘** | **ボス技が単調**: 4 体中 3 体の主技がボス中心の円 AoE（離れるだけで回避可）。T1 は技 1 種・フェーズ/召喚/柱なし。T4 Phase2 は柱・ミニオン・攻撃倍率のみで新技なし。位置予測を要求するのは Titan スラム（前方 4.5m）と Void ブリンク（対象の背後 1.6m）だけ | `RaidBossService:890-946, 979, 1055-1063, 1194-1213, 1305` |
| **高・難易度** | **フロア別モブ上限 12 と計画数（約 16〜17 体）の乖離**: `applyPerFloorMobCap` が `(floor, cellZ, cellX, slotIndex)` 正準順に切り捨てるため、南東（高 z/x）側の部屋のモブが計画的に消える | `RaidModuleSynthesizer:766-819` |
| 中〜高 | **主抽出防衛ウェーブが 1 ランに 1 回だけ**（`primaryDefenseWaveStage` がラン共有）。2 人目以降の主抽出は警報のみ。ウェーブ合計上限 6 体も固定 | `RaidRunService:3053-3061, 3095-3123, 3149-3151` |
| 中 | **T3 過熱（被ダメ 1.4 倍）がバースト着弾前から開始**（`overheatUntilNanos = now + 4s + windup`）。Phase2 攻撃倍率も不整合（Titan は属性のみ ×1.15・技は据え置き、Void は属性 ×1.20＋技 ×1.20） | `RaidBossService:1031-1034, 1055-1058, 1178-1190, 1198-1201` |
| 中 | **Void ブリンクの対象が `targets.get(0)` 固定**（近い/ランダムではなく偏る） | `RaidBossService:1219` |
| 中 | **呪いの祭壇がほぼ純リワード**: +35% 戦利品・敵攻撃 +20% はモブのみでボス/ミニボスには効かず、脅威 +30 で深層ハンター（+20%・鍵・高遺物）を早期召喚しやすい。行商人の下限 ¥1,000〜3,000 固定は T3/T4 では実質無料。ELITE_SURGE は各フロア 1 体のみ、VOLATILE_FLOOR は世界に 1 個・4 ダメージのみで弱い | `RaidGimmickService:696-719`／`RaidMobService:781-800`／`RaidEncounterService:887-965`／`RaidPeddlerGui:56-93`／`RaidMobService:442-453`／`RaidRunService:3217-3269` |
| 中 | **深層ハンターの出現閾値 60 が時間配分（経過割合×65）と噛み合わない**: 時間経過だけでは終了直前まで届かず、警報/祭壇/ボス階のボーナスが必要 | `RaidRunService:3037-3050` |
| 中 | **モブに部屋リーシュなし**: home へ戻るのはセーフゾーン侵入時のみ。モブが階全体を追跡でき、テンプレートの部屋ごとの遭遇設計が崩れ大群化しやすい | `RaidMobService:937-980` |
| 中 | **チェスト/遺物配分の偏り**: 遺物は宝箱をティア降順ソート＋先頭ラウンドロビンで最大 4 個/箱に配分するため、高ティア宝箱に偏り低ティア宝箱は 0 個になり得る。非遺物戦利品の評価は `oracleUnitPrice` 既定 1.0 コインで過小 | `RaidArtifactCatalog:204-234`／`RaidRunService:2947-2963`／`RaidTreasureGenerator:199-214` |
| 中 | **チェスト内容の二重生成**: ビルド時に旧 P5 テーブル（`rollChest`）で充填した後、ラン開始時に `populateRunChests` が `inv.clear()` で上書き。実害は小さいが無駄 | `PaperRaidBlockApplier:142-191`／`RaidWave4LootPopulator:82-103` |
| 中 | **設定のデッド化・旧表記**: `raid.module.interior-height` は無視され常に 9、`top-floor-y` 未使用、`extract-seconds` 実質デッド、`RaidRoomCatalog`（39/36 表記）・`RaidTier`（Three-tier）・`RaidArtifactCatalog`（20種/4ティア）の古い Javadoc | `RaidConfig:85-91, 129-143`／`RaidRoomCatalog:19`／`RaidTier:6`／`RaidArtifactCatalog:13` |
| 軽微（要確認） | **座標 1 段ずれ**: `playerFeetY(floorY)=floorY+2`、床ブロックは `floorY+0`、チェスト/検出器は `floorY+1`。行商人・入口テレポート・動的モブが歩行面より 1 ブロック上から出現し落下する | `RaidCoordinates:36-38, 50-52`／`RaidRoomTemplate:500, 513, 548-550`／`RaidEncounterService:430`／`RaidGimmickService:742`／`RaidRunService:3171`／`RaidWorldService:1425` |
| 軽微 | `/raid test`（tier == null）経路は `effectiveTier=TIER_1` なのに duration 1200s・3F と既定 T1（900s/2F）が不整合。`RaidRoomCatalog` はテーマ×種別欠落時に実行時例外、`appendSparseClearEdits` の旧構造掃除は 1 世代分のみ | `RaidWorldService:280`／`RaidRoomCatalog:1582-1586`／`RaidLayoutGenerator:379-384, 430-435`／`RaidModuleSynthesizer:1118` |

### 5.3 体験・構造上の観察（強化余地）

1. **コンテンツの反復性**: 1 Tier = 1 固定ボス・固定テーマ。変異と部屋構成の抽選はあるが、T1/T2 は変異なし、ボスは毎回同じ 1 体。T2/T3 は部屋構成まで同一、ボス技も円 AoE 中心で単調になりやすい（§5.2e）。高 Tier 向けのランダムボス・追加フェーズ・隠し部屋など横方向の広がりが薄い。
2. **メタ進行が薄い**: ランク 4 段階・Top5・戦績・図鑑閲覧はあるが、図鑑収集の報酬、デイリー/ウィークリー、実績、専用交換所、コスメ・称号などの長期動機づけがない。報酬は「換金遺物」「封印書」「戦術物資」で、レイド専用装備・収集品がない。
3. **マッチング/協力**: 招待はオンライン候補から手動のみ。野良募集・自動マッチング・途中参加の正式導線がない（しかも join に無断乱入バグ）。ソロ調整は HP のみで、ソロ専用の救済・ペース配慮は薄い。
4. **バランスの根拠**: 期待お宝は T1〜T4 でおおむね意図した帯に収まる設計だが、実測バランスは未検証（ユーザー実機手触りも未完了）。特筆点:
   - 入場料は全額 SINK、遺物換金は全額 SOURCE（100% 査定）。純コイン増は T1 が最も投資効率が高く（+9k〜14k / 10 分 CD）、T4 は高額だが 4 人パーティでは総入場 140,000 に対し遺物総額 110,000〜180,000 でほぼ拮抗し、1 人あたりでは入場料を下回り得る（UI に明示なし）。
   - CD は Tier 別独立。T1・T2 は滞在時間内に CD が消化される（T1 CD 600s < 制限 900s、T2 CD 900s < 制限 1,200s）ため実質 CD が弱い。
   - ボス封印書は寄与者全員に人数分付与される一方、ボス HP はソロ開始後の途中参加で再スケールされない → 人数を増やすほど封印書生産効率が上がる歪み（G7-M40-05 と関連）。
   - 遺物はすべて「価格付き換金アイテム」で、ランク・MVP・図鑑収集・ボス討伐に紐づく追加報酬や外見報酬がない。レイド専用装備・収集品もない。
5. **UI/導線**: 専用 UI は高機能だが、`/raid ui` 起動・`/menu` からの導線が複数あり、出撃前の準備情報（推奨装備/報酬プレビュー/パーティ募集）やリザルトの見返し・再出撃導線は限定的。Companion 側 start_run の即時クローズ問題（P2）もある。
6. **品質・保守**: 既知 P0 2 件を含む欠陥群が最優先。加えて空 `catch` 71 箇所は将来の不具合隠蔽の温床。さらに戦闘・進行面の重大バグ（セーフゾーン防衛無効・出口からの一方的ボス攻撃）が未検証のまま残っている。

### 5.4 検証・運用

- 単体テストは 444 件 PASS だが、今回の P0/P1 欠陥を直接検出するテストが不足していた（監査で発見された）。`RaidCompanionBridgeTest` 2 件・`RaidHudBridgeTest` 2 件のみで、UI 系の操作経路テストは薄い。
- T2/T3、全変異、全遭遇、全ボス技の実機ライブ検証は限定的。`b149-raid-reborn.mjs` は B-172 以降の `/menu` 変更に未追随で再実行 FAIL 状態。live-test に `/raid ui`・途中参加・待機キャンセル・`/menu` インラインの検証はない。
- 実クライアント `raid-menu-ui` はボットが OP 前提（`-NoAutoOp` では成立しない）で、ボタンの実クリック経路（Tier カード・追放・承諾・招待・OP 各ボタン・ランキング切替等）の多くが未カバー。
- ユーザーの実機手触り確認・本番配備（B-092）は未実施。

---

## 6. 強化の方向性（たたき台・仕様/数値は未確定）

| 軸 | 内容 | 既存資産・留意点 |
|---|---|---|
| **A. 安全性・既知欠陥の修復** | B-230本体、B-257横断、B-258新モードを別々に扱う。 | 当時の所見は別バッチの着工・実装・検証証明に流用しない。 |
| **B. 新コンテンツ** | 新 Tier / 新ボス（複数パターン・追加フェーズ）/ 新テーマ部屋 / 新変異 / 新遭遇 / 隠し部屋・分岐ルート / T2・T3 の構成差別化 | 既存の `RaidTier`・`RaidRoomCatalog`・`RaidBossArchetype`・BetterModel パイプライン・生成器を拡張可能。数値・BOSS デザインは要ユーザー確認。`B-251` Wave B（4 ボス弱点属性・体勢ゲージ）に確定設計値あり（未マージ） |
| **C. 周回・やり込み・メタ進行** | デイリー/ウィークリー目標、図鑑コレクション登録とコンプ報酬、実績・称号、専用交換所、シーズンランキング、自己ベスト更新報酬 | `RaidStatsStore`・`RaidMvpTracker`・`RaidRank`・図鑑 31 種・`RaidHubPanelProvider` が土台。`B-251` レイド残滓（未マージ）は専用素材/交換所の布石 |
| **D. ソロ / マッチング / 協力体験** | パーティ掲示板/自動マッチング、ソロ向け調整、途中参加ルール整備、ダウン救助 UX 改善、招待通知の即時化、クラシック GUI の操作補完 | `RaidLobbyService` / `RaidParty` / `RaidCompanionBridge` / `RaidLobbyGui` を拡張。join バグ修復とセット |
| **E. 戦闘・ギミック深化** | ボス技の単調さ解消（非円形 AoE・技ローテーション・第 3 フェーズ・B-251 Wave B）、祭壇のリスク強化、行商人の Tier 連動価格、ELITE_SURGE/VOLATILE_FLOOR 強化、モブの部屋リーシュ、深層ハンター閾値調整、チェスト配分適正化 | `RaidBossService` / `RaidEncounterService` / `RaidGimmickService` / `RaidMobService` / `RaidGroundAoE` / `RaidBossFx`。数値は要ユーザー確認 |
| **F. 経済・報酬バランス調整** | 入場料・CD・期待報酬・HP・変異倍率の再調整、実測に基づく時給均衡、パーティ分配の見直し、通貨スケール不整合の解消 | `RaidTier` / `RaidArtifactCatalog` / `RaidTreasureGenerator` / `RaidConfig`。数値はユーザー確認必須 |
| **G. UI/導線改善** | ホーム `raid_start` の即課金是正（ロビー/確認経由）、クラシック GUI の操作補完、招待プッシュ通知・残秒カウントダウン、OP 入力欄分離、UI 更新頻度/帯域適正化、再出撃・報酬プレビュー・リザルト強化、HUD 情報拡充（FRH1 v2 含む）、図鑑収集表示 | `FuguRaidScreen` / `RaidHudOverlay` / `RaidHubPanelProvider` / `RaidLobbyGui` / `HubCatalog` |
| **H. 検証・テスト基盤** | 既知テスト穴 8 件＋新規回帰テスト、`b149-raid-reborn.mjs` の現行 `/menu` 追随、`raid-menu-ui` の実クリック化・2 クライアント招待検証、`/raid ui`・途中参加・待機キャンセルのライブ検証、T2/T3・全変異・全遭遇の実機検証 | A〜G と並行または事前に実施可能。証拠規律（スクショ保存）に従う |

---

## 7. 要確認事項（次ステップ）

1. **強化の優先軸**: A〜H のどれを先に進めるか（複数選択可）。
2. **A を先にやる場合の範囲**:
   - B-258新モードは対応Companion必須、対象戦利品係数1.30倍（12/18本人決定）。実装範囲と受入は同梱B-258正本に従う。
   - 新規検出の重大バグ（セーフゾーン防衛無効・出口ボス攻撃・T2/T3 同一・モブ上限切り捨て等）を同じバッチに含めるか、別バッチに分けるか。
3. **B-251**: レイド残滓と依存レシピは後回し・OFF。Wave Bを含めB-258で再適用しない。
4. **B/F に進む場合の具体値**: 新 Tier・新ボス・入場料・CD・期待報酬・HP・倍率など。既存 Tier との関係。
5. **実装着手時**: 計画書（`docs/batches/`）を先に作成し、最終監査官へパス提出。本番・`pins.json`・`STATUS.md`/`NEXT-CONTEXT.md` は触らない（統合時のみ更新）。

---

## 付記: 分析手法と網羅範囲

- 本レポートは `main` `47fdde5a` 時点の現行コード読解、計画書・監査台帳（B-149 / B-159 / B-173 / B-190 / B-197 / B-198 / B-213 / B-222 / B-251 未マージ等）の照合、`:fugu-raid:test --rerun-tasks` の再実行（58 スイート / 444 テスト PASS）、および観点別 4 並列探索（戦闘・進行・生成／経済・報酬・保護／導線・UI・Companion／既知欠陥・残課題）に基づく。
- 重大な新規検出（EXIT セーフゾーンでの主抽出・出口隣接ボス・`b149` シナリオ不整合・返金/換金リスク）は指揮官が直接コードを再確認済み。その他の細部は各探索の報告に基づく（行番号は `fugu-raid/src/main/java/dev/fugu/raid/` 配下のファイルを指す）。
- 本レポートは分析のみであり、実装・数値決定・ファイル変更（本レポート作成を除く）は行っていない。
