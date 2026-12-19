# B-283: B-251 Wave C — 生活職エンドゲーム（達人マスタリー M1〜M10・週次巨匠試練・達人図鑑）

- **状態**: `CLOSED PASS`（2026-12-19 単体 2,096 tests PASS・独立パトロール 4 体＋再パトロール/SubQ 再確認 PASS・2-Bot ライブ 2 連続 PASS・実クライアント 2 連続 9 枚＋既存回帰 PASS・独立 Visual QA 3 ラウンド目 PASS・スロット復元一致。検証記録: [2026-12-19-B-283-verification.md](../audits/2026-12-19-B-283-verification.md)）
- **作成日**: 2026-12-19
- **基準 `main`**: `4146c12e`（B-251 Wave A / 追補① / Wave B = B-275 統合済み）
- **親計画**: [B-251-BOSS-LIFE-CIRCULATION.md](B-251-BOSS-LIFE-CIRCULATION.md) §3.3 / §3.5 / §3.6 / §4.3 / §4.4 / §5 Wave C
- **設計参考**: [2026-12-15-BOSS-LIFE-CIRCULATION-DESIGN-DRAFT.md](../design/2026-12-15-BOSS-LIFE-CIRCULATION-DESIGN-DRAFT.md) §3 / [B-245-FUGU-LIFE-REBORN.md](B-245-FUGU-LIFE-REBORN.md) v9（既存 20 テーブル・6 トリガ・CHECK 不変）/ [B-245c-LIFE-UI-HUD-WAVE3.md](B-245c-LIFE-UI-HUD-WAVE3.md) / [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md)
- **関連**: `B-245` / `B-245b` / `B-245c`（Life 基盤・単一 `LifeSkillService` プロバイダ・5 タブ UI）/ `B-268`（ボス加工 XP・`/lifeadmin`）/ `B-275`（検証ハーネス注意点）
- **作業ブランチ / Worktree**: `feat/b283-life-wave-c` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b283-life-wave-c`（レーン `ses_d76b1186effe0wZKjSHOzXnzy5`・Batch `B-283`）
- **保護**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 Gateway/playit/DB・`secrets/`・人 OP 名 5 名は触らない。検証ボットは `fugubot1`〜`fugubot3` のみ。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは編集しない（`main` 統合後のみ）。
- **他レーン重複（2026-12-19 着手時）**: `distribution` / `docs` は複数レーンと共有（警告のみ）。`fugu-companion-client` / `fugu-companion-fabric` は B-260 / B-277 / B-279 と共有だが、本バッチの変更は `life/` 配下・新規 Bot シナリオ・登録 1 行に限定する。`fugu-life` / `fugu-life-core` は他レーン未使用。**`fugu-core-api`・`fugu-cooking`・`fugu-potions`・`fugu-crafting`・`fugu-fishing` は触らない**（極意パッシブは判定・表示・CD 補正の純ロジックまで。外部モジュール配線は既存スキル効果 OFF のため対象外）。

---

## 1. ゴール / 非ゴール

### ゴール
1. **達人マスタリー M1〜M10**: Lv100 後の当該職の作業 XP を 1:1 で別テーブル `life_mastery_progress` へ蓄積（25,000 XP/ランク・M1〜M10 計 250,000 XP）。`life_job_progress` の CHECK・既存 20 テーブル・6 トリガは不変更。
2. **ランク特典**: 生活アクティブ技 CD −1%/ランク（最大 −10%）。コイン・XP 倍率は増やさない。
3. **マイルストーン**: M1 達人バッジ／M2 極意パッシブ I／M5 極意パッシブ II／M8 極意レシピ／M10「究極」称号＋非ネオン・`F9`（`FovClientSettings.reduceMotion()`）低モーション演出。極意パッシブ判定表（7 職）を単体テストで固定。
4. **週次「巨匠の試練」**: メイン職ごとに週 1 枠（最大 2 枠/週）、月曜 02:00 JST リセット。①ボス加工品 1 個納品（王殺しの霊薬/ボス料理/砥石/補強、サーバー側 PDC 検証・消費）または②当該職の作業 XP 2,000 相当、を選択（再抽選なし）。報酬はマスタリー XP 5,000＋「巨匠の証」1 のみ（コイン・通常 XP なし）。
5. **達人図鑑**: 7 職 × 5 枠 = 35 枠（ボス加工品 3＋極意品 1＋週次納品 1）。報酬は称号・バッジ・生活モード粒子の装飾のみ（コイン・XP なし）。
6. **UI 統合**: 既存 `FuguLifeScreen` の既存タブ 2（スキル＆熟練）へマスタリー・極意・週次試練、既存タブ 5（実績＆マルチ特典）へ達人図鑑 35 枠を統合。**新規タブ・新規画面・新規 HUD・新モジュールなし**。非ネオン・`McUiPalette` / `McGuiChrome` 準拠。
7. 既存ゲート（`boss-dishes` / `boss-potions` / `boss-tools`）は既定 OFF 維持。単体テスト・独立パトロール 4 体・2-Bot ライブ 2 回連続・実クライアント 2 回連続＋独立 Visual QA を通過し `main` 統合。

### 非ゴール
- 新規モジュール・新規タブ・新規画面・新規 HUD パーツ・新規チャネル・新規ボス/Tier/3D モデル・`settings.gradle.kts` 変更。
- `fugu-core-api` の SPI 変更、`fugu-cooking` / `fugu-potions` / `fugu-crafting` / `fugu-fishing` の実効果配線（極意パッシブの各外部システムへの適用は本バッチのレーン外。数値判定・表示・CD 補正までを固定する。既存 14 技の実効果は引続き OFF）。
- `life_job_progress` / `life_profiles` 等の既存テーブル DDL・CHECK・6 トリガ変更、既存 5 タブ・依頼・税・マイルストーン・同意の挙動変更。
- コイン・XP 倍率・新規通貨アイテム・新規報酬経済の追加（マスタリー XP / 巨匠の証はコイン・通常 XP と非交換）。
- 本番データ・本番サーバー・`pins.json` の操作。

---

## 2. ロックした仕様（B-251 §3.3 確定値＋本計画で固定する実装既定）

### 2.1 達人マスタリー（数値・境界）

| 項目 | 確定値 |
|---|---|
| 解放 | 対象職が **Lv100**（`life_job_progress.level = 100`） |
| XP 源 | `JOB_XP` クレームで得た XP のうち Lv100 到達分を超える部分（既存職がすでに Lv100 なら gained 全量）。`total_xp` の増分から `max(0, afterTotal - max(beforeTotal, 340915))` で算出（`340915 = LifeXpCurve.TOTAL_XP_LV1_TO_LV100`） |
| 蓄積 | 1:1（`life_mastery_progress.mastery_xp`、上限 250,000 で打ち止め。上限後も週次進捗用に獲得実績は台帳へ記録） |
| ランク | `rank = min(10, mastery_xp / 25000)`。25,000 XP で M1、50,000 で M2 … 250,000 で M10 |
| CD 特典 | 生活アクティブ技 CD −1%/ランク（−100 bps/ランク、最大 −1,000 bps/−10%）。`effectiveCooldownMs = baseMs - baseMs * (rank * 100) / 10000`。コイン・XP 倍率なし |
| マイルストーン | M1 達人バッジ／M2 極意パッシブ I／M5 極意パッシブ II／M8 極意レシピ（極意品枠解禁）／M10「究極」称号＋UI 演出（非ネオン・`reduceMotion` 時は静止）。自動解禁（受取操作なし・報酬は装飾と判定のみ） |
| 冪等性 | `life_mastery_ledger.source_key` UNIQUE。`job_xp:<canonicalParentId>`、週次報酬は `weekly_claim:<playerUuid>:<weekKey>:<jobId>` でプレイヤー別・週別・職別に二重付与なし |

**極意パッシブ判定表**（M2=ティア I は例示値の半分、M5=ティア II で例示値全量。ティア II は置換・加算しない。単体テストで固定）:

| 職 (id) | パッシブ名 | 単位 | 極意 I (M2) | 極意 II (M5) | 上限・安全ガード |
|---|---|---|---|---|---|
| MINER (0) | 鉱脈ソナー持続 | ミリ秒 | +1,000 ms | +2,000 ms | 例示値 +2 秒以内 |
| HARVESTER_CHEF (1) | 料理★率 | bp（100=+1%pt） | +50 bp (+0.5%pt) | +100 bp (+1%pt) | 例示値 +1%pt 以内 |
| ANGLER (2) | 撒き餌・ナブラ持続 | ミリ秒 | +5,000 ms | +10,000 ms | 例示値 +10 秒以内 |
| BLACKSMITH (3) | 砥石持続 | ミリ秒 | +150,000 ms | +300,000 ms | 例示値 +5 分以内 |
| ALCHEMIST (4) | ボス霊薬持続 | ミリ秒 | +15,000 ms | +30,000 ms | 例示値 +30 秒以内 |
| ARCHITECT (5) | 空中足場持続 | ミリ秒 | +1,000 ms | +2,000 ms | 例示値 +2 秒以内 |
| EXPLORER (6) | 秘宝コンパス範囲 | m | +2 m | +4 m | 例示値 +4 m 以内 |

- 実装は `fugu-life-core` の純 Java `LifeMasteryCatalog`（ランク・マイルストーン・CD 補正・週次週キー計算）と `LifeMasteryPassives`（上表）に固定。`fugu-life` の `LifeSkillCatalog` に `effectiveCooldownMs` 判定を追加して単体テストで固定する（既存 `cooldownMs(boolean evolved)` は不変更）。外部モジュールへの効果適用は行わないことを明記（既存の実スキル効果は OFF 固定）。

### 2.2 週次「巨匠の試練」

- **週キー**: `LifePayoutCalculator.weekKey(Instant)` = 東京 02:00 業務日（`businessDay`）の属する週の **月曜日** を `YYYY-MM-DD` 形式で返す（月曜 02:00 JST 切替）。`LifePayoutCalculator.isValidWeekKey` と `LifeClock.weekKey(Instant)` を追加。
- **対象**: 現在の **メイン職** かつ **Lv100** の職。1 プレイヤー・1 週につき最大 2 行（`life_weekly_trials` の行数上限 2）。メイン職でなくなった既存行は保持し、完了済みなら受取可能。
- **選択**: 職ごとに 1 回限り（`choice = BOSS_ITEM` または `JOB_XP`、再抽選・変更不可）。行は選択時に作成。
  - **① ボス加工品納品** (`action=0`): メインスロットのクライアント（`LifeClientState` / `LifeClientNetworking.sendWeeklyTrialAction`）から C2S 送信。`LifeCompanionBridge` がメインスレッドでインベントリ先頭の有効なボス加工品 1 個を検証・一時除去し、DB タスクで `life_weekly_trials` を作成（`choice=BOSS_ITEM, status=COMPLETED, delivered_kind=0|1|2`）＋台帳/図鑑枠を更新→成功時のみ消費確定、拒否時はメインスレッドで同アイテムを返却。リプレイ時（台帳/リクエストジャーナル一致）は再消費しない。
  - **② 当該職の作業 XP 2,000 相当** (`action=1`): 行を作成（`choice=JOB_XP`）。進捗は同一週キーの `life_mastery_ledger`（`entry_kind='JOB_XP'`）の `earned_job_xp` 合計（`min(2000, sum)`）。選択時点で既に 2,000 以上なら即 `COMPLETED`。以後の JOB_XP クレームで 2,000 到達時に `COMPLETED` へ更新。
- **受取** (`action=2`): `status=COMPLETED` のみ許可。マスタリー XP **5,000**（上限 250,000 でクランプ、超えた分は加算せず台帳に実加算のみ記録）＋「巨匠の証」**1**（`life_mastery_progress.proof_count` +1）を同一トランザクションで付与し `CLAIMED`。コイン・通常 XP・依頼進捗・ルーン XP は付与しない。図鑑スロット 4（週次納品）を解禁。
- **有効なボス加工品**（サーバー側 PDC 厳密判定・`fugu_bosslife` 保護体系と同一。クライアント申告は信用しない）:
  - 砥石/補強（`BOSS_TOOL=2`）: `fugu_bosslife:tool_id` が `boss_whetstone` または `boss_reinforce_kit`。
  - 王殺しの霊薬（`BOSS_POTION=0`）: `Material.POTION` かつ `fugu_bosslife:boss_prep_item`=Byte 1 かつ `fugupotions:kind` が `boss_slayer_guard` / `boss_slayer_focus` / `boss_slayer_purge` / `abyss_elixir`。
  - ボス料理（`BOSS_DISH=1`）: `fugu_bosslife:boss_prep_item`=Byte 1 かつ `fugu_cooking:dish_id` が `boss_ignis_grill` / `boss_glacies_soup` / `boss_ashvald_course` / `boss_void_feast`。
  - 上記以外・通常素材・不正 PDC は拒否（`NO_VALID_BOSS_ITEM`、状態変更なし）。
- **理由コード（新規）**: `INVALID_TRIAL_JOB` / `TRIAL_JOB_NOT_MAIN` / `TRIAL_MASTERY_LOCKED` / `TRIAL_MAX_SLOTS_REACHED` / `TRIAL_ALREADY_CHOSEN` / `TRIAL_NOT_CHOSEN` / `TRIAL_NOT_COMPLETE` / `TRIAL_ALREADY_CLAIMED` / `NO_VALID_BOSS_ITEM` / `INVALID_TRIAL_ACTION` / `INVALID_DELIVERY_KIND`。成功は `OK`。既存の `STALE_STATE_VERSION` / `REQUEST_ID_CONFLICT` / `CLOCK_REGRESSION_BLOCKED` は既存流儀を踏襲。

### 2.3 達人図鑑（35 枠・装飾のみ）

- 7 職 × 5 スロット。スロット種別は固定:
  - 0 `BOSS_POTION`（王殺しの霊薬）/ 1 `BOSS_DISH`（ボス料理）/ 2 `BOSS_TOOL`（砥石・補強）: 週次試練①でそのカテゴリを納品完了した職へ解禁。
  - 3 `MASTERY_ITEM`（極意品）: その職のマスタリーが M8（極意レシピ）到達時に解禁（M8 到達を伴う全マスタリー付与経路で冪等に挿入）。
  - 4 `WEEKLY_DELIVERY`（週次納品）: その職の週次試練を初回受取（`CLAIMED`）したとき解禁。
- 装飾（コイン・XP なし）: 職ごとの解禁数に応じて **3/5 で称号「〈職〉の達人」／4/5 でバッジ／5/5 で生活モード粒子** を表示（クライアントはスロットマスクから導出、サーバーはマスクを正本とする）。巨匠の証は職別カウントとして表示し、交換先は上記装飾のみ（経済・アイテムと非交換）。

### 2.4 追加永続化（4 テーブルのみ追加・既存 23 テーブル/6 トリガ/CHECK は不変）

`LifeDatabase.SCHEMA_STATEMENTS` 末尾へ追加（`TABLE_NAMES` は 27 件へ。既存 6 トリガ名・本体は不変）。`uuidCheck` / `dayCheck` / `hex64Check` は既存ヘルパーを再利用。

```sql
CREATE TABLE life_mastery_progress(
  player_uuid TEXT NOT NULL CHECK(<uuidCheck>),
  job_id INTEGER NOT NULL CHECK(typeof(job_id)='integer' AND job_id BETWEEN 0 AND 6),
  mastery_xp INTEGER NOT NULL DEFAULT 0 CHECK(typeof(mastery_xp)='integer' AND mastery_xp BETWEEN 0 AND 250000),
  mastery_rank INTEGER NOT NULL DEFAULT 0 CHECK(typeof(mastery_rank)='integer' AND mastery_rank BETWEEN 0 AND 10),
  proof_count INTEGER NOT NULL DEFAULT 0 CHECK(typeof(proof_count)='integer' AND proof_count BETWEEN 0 AND 1000000),
  updated_at_ms INTEGER NOT NULL CHECK(typeof(updated_at_ms)='integer' AND updated_at_ms>=0),
  CHECK(mastery_rank = CASE WHEN mastery_xp >= 250000 THEN 10 ELSE mastery_xp / 25000 END),
  PRIMARY KEY (player_uuid, job_id),
  FOREIGN KEY (player_uuid) REFERENCES life_profiles(player_uuid));

CREATE TABLE life_mastery_ledger(
  ledger_id INTEGER PRIMARY KEY AUTOINCREMENT,
  player_uuid TEXT NOT NULL CHECK(<uuidCheck>),
  job_id INTEGER NOT NULL CHECK(typeof(job_id)='integer' AND job_id BETWEEN 0 AND 6),
  entry_kind TEXT NOT NULL CHECK(entry_kind IN ('JOB_XP','WEEKLY_TRIAL')),
  source_key TEXT NOT NULL UNIQUE CHECK(length(source_key) BETWEEN 1 AND 512),
  week_key TEXT NOT NULL CHECK(<dayCheck と同型の YYYY-MM-DD 構文チェック>),
  earned_job_xp INTEGER NOT NULL DEFAULT 0 CHECK(typeof(earned_job_xp)='integer' AND earned_job_xp BETWEEN 0 AND 1000000),
  mastery_xp_delta INTEGER NOT NULL DEFAULT 0 CHECK(typeof(mastery_xp_delta)='integer' AND mastery_xp_delta BETWEEN 0 AND 250000),
  proof_delta INTEGER NOT NULL DEFAULT 0 CHECK(typeof(proof_delta)='integer' AND proof_delta IN (0,1)),
  recorded_at_ms INTEGER NOT NULL CHECK(typeof(recorded_at_ms)='integer' AND recorded_at_ms>=0),
  evidence_sha256 TEXT NOT NULL CHECK(<hex64Check>),
  CHECK((entry_kind='JOB_XP' AND earned_job_xp>=1 AND proof_delta=0)
     OR (entry_kind='WEEKLY_TRIAL' AND earned_job_xp=0 AND proof_delta=1)));

CREATE TABLE life_weekly_trials(
  player_uuid TEXT NOT NULL CHECK(<uuidCheck>),
  week_key TEXT NOT NULL CHECK(<YYYY-MM-DD 構文チェック>),
  job_id INTEGER NOT NULL CHECK(typeof(job_id)='integer' AND job_id BETWEEN 0 AND 6),
  choice TEXT NOT NULL CHECK(choice IN ('BOSS_ITEM','JOB_XP')),
  status TEXT NOT NULL CHECK(status IN ('ACTIVE','COMPLETED','CLAIMED')),
  delivered_kind INTEGER NULL CHECK(delivered_kind IS NULL OR (typeof(delivered_kind)='integer' AND delivered_kind IN (0,1,2))),
  progress_xp INTEGER NOT NULL DEFAULT 0 CHECK(typeof(progress_xp)='integer' AND progress_xp BETWEEN 0 AND 2000),
  chosen_at_ms INTEGER NOT NULL CHECK(typeof(chosen_at_ms)='integer' AND chosen_at_ms>=0),
  completed_at_ms INTEGER NULL CHECK(completed_at_ms IS NULL OR (typeof(completed_at_ms)='integer' AND completed_at_ms>=0)),
  claimed_at_ms INTEGER NULL CHECK(claimed_at_ms IS NULL OR (typeof(claimed_at_ms)='integer' AND claimed_at_ms>=0)),
  CHECK((choice='BOSS_ITEM' AND delivered_kind IS NOT NULL AND progress_xp=0 AND status IN ('COMPLETED','CLAIMED') AND completed_at_ms IS NOT NULL)
     OR (choice='JOB_XP' AND delivered_kind IS NULL AND (
          (status='ACTIVE' AND progress_xp<2000 AND completed_at_ms IS NULL)
       OR (status IN ('COMPLETED','CLAIMED') AND progress_xp=2000 AND completed_at_ms IS NOT NULL)))),
  CHECK((status='CLAIMED' AND claimed_at_ms IS NOT NULL) OR (status IN ('ACTIVE','COMPLETED') AND claimed_at_ms IS NULL)),
  PRIMARY KEY (player_uuid, week_key, job_id),
  FOREIGN KEY (player_uuid) REFERENCES life_profiles(player_uuid));

CREATE TABLE life_mastery_collection(
  player_uuid TEXT NOT NULL CHECK(<uuidCheck>),
  job_id INTEGER NOT NULL CHECK(typeof(job_id)='integer' AND job_id BETWEEN 0 AND 6),
  slot INTEGER NOT NULL CHECK(typeof(slot)='integer' AND slot BETWEEN 0 AND 4),
  entry_kind TEXT NOT NULL CHECK(entry_kind IN ('BOSS_POTION','BOSS_DISH','BOSS_TOOL','MASTERY_ITEM','WEEKLY_DELIVERY')),
  unlocked_at_ms INTEGER NOT NULL CHECK(typeof(unlocked_at_ms)='integer' AND unlocked_at_ms>=0),
  CHECK((slot=0 AND entry_kind='BOSS_POTION') OR (slot=1 AND entry_kind='BOSS_DISH')
     OR (slot=2 AND entry_kind='BOSS_TOOL') OR (slot=3 AND entry_kind='MASTERY_ITEM')
     OR (slot=4 AND entry_kind='WEEKLY_DELIVERY')),
  PRIMARY KEY (player_uuid, job_id, slot),
  FOREIGN KEY (player_uuid) REFERENCES life_profiles(player_uuid));
```

- 実装配置: `fugu-life-core` に `LifeMasteryCatalog` / `LifeMasteryPassives`、`LifePayoutCalculator.weekKey` 追加。`fugu-life` に `dev.fugu.life.mastery.LifeMasteryRepository`（`Connection` を受ける静的 DB ヘルパー）＋ `LifeMasteryService`（トランザクション内判定補助）。`LifeActivityService.applyBranchClaim` の `JOB_XP` 分岐で、`life_job_progress` UPDATE と同一トランザクション内にマスタリー/台帳/週次進捗/M8 図鑑を反映。`LifeCompanionUiService` のスナップショット読み取りへ 3 セクション分を追加し、C2S 週次ハンドラを追加（既存 `executeMutation` / `RequestJournalService` / `framesWithState` 流儀準拠、時計逆行ガード・`STALE_STATE_VERSION`・リプレイ対応）。既存 `handleSwitch` の主職変更でも週次の対象判定は次回スナップショットで自動反映（追加書込みなし）。

### 2.5 通信（既存コーデック拡張・新規チャネルなし）

- `LifeWireCodec.WIRE_VERSION = 1` 不変。**S2C/HUD/VFX の既存メッセージ型・フィールドは不変**。既存 `STATE_PAGE`（FLF1 0x01）へ **任意セクション 7/8/9** を追加（サーバーは常に 1/2/3/5/6/7/8/9 を送る。4 は従来どおり省略可）。`LifeStatePageAssembler.validateAggregate` は新セクションを「各最大 1 件・省略可」で検証し、旧 6 セクション検証は不変。**新クライアントはセクション 7/8/9 欠落時、従来表示へフォールバック**（マスタリー欄は「Lv100 で解放」、図鑑は空グリッド）。旧クライアントは Companion 必須・契約不一致ゲート（B-200）で入場前に切断される既存方針のため対象外（旧 `Codec` の厳格検証は変更しない）。
  - Section 7 `MasteryList`: 7 行固定昇順（jobId 0..6）/ 各行 `jobId u8`, `masteryXp u32 (0..250000)`, `masteryRank u8 (0..10)`, `proofCount u32 (0..1000000)`。`rank == rankForXp(xp)` を検証。
  - Section 8 `WeeklyTrialList`: `weekKey`（10 文字・`isValidWeekKey`）, 行数 `0..2`: 各行 `jobId u8`, `choice u8 (0=NONE,1=BOSS_ITEM,2=JOB_XP)`, `status u8 (0=ACTIVE,1=COMPLETED,2=CLAIMED)`, `progressXp u16 (0..2000)`, `eligible bool`。NONE は status=0/progress=0、BOSS_ITEM は status>=1/progress=0、JOB_XP は progress と status の整合を厳格検証。行は jobId 昇順・重複不可。
  - Section 9 `CodexList`: 7 行固定昇順 / 各行 `jobId u8`, `slotMask u8 (0..31)`。
- **C2S 0x0B `WeeklyTrialAction`**（既存 `fugu:life_c2s`、`isKnownMsgType` の C2S 範囲を 0x01..0x0B へ拡張）: 既存 `MilestoneClaim` と同じエンベロープ（`sessionGen`, `worldTransitionGen`, `requestId`, `expectedVersion`, `clientDeadlineEpochMs`）＋ `jobId u8 (0..6)` ＋ `action u8 (0..2)`。`requestIdOf` 追加、検証・Golden テスト追加。**専用チャネル・S2C 新型なし**。
- **物品納品ブリッジ**: `LifeCompanionBridge.submitIncoming` はメインスレッドでフレームをデコードし、`WeeklyTrialAction(action=0)` のときのみ `LifeBossProcessedItems.classify(ItemStack)`（純判定は `String materialName` + PDC マップを受ける形で単体テスト可能）で有効アイテム 1 個を検証・一時除去してから DB タスクへ `deliveryKind` を渡す。`LifeCompanionUiService.handleC2SDetailed(playerId, worldId, frame, deliveryKind)` が `deliveryAccepted` を返し、確定時のみ消費を維持、拒否・リプレイ・queue 飽和時はメインスレッドで返却（インベントリ満杯なら足元ドロップ、オフライン時はログ）。`handleC2S(playerId, worldId, frame)` は互換ラッパとして維持。**コミット成否不明（`LOCAL_COMMIT_OUTCOME_UNKNOWN` / `OutcomeUnknownException`）は拒否と同一視せず、`C2SReply.deliveryOutcomeUnknown=true` としてアイテムを返却しない**（成否が確定した拒否・リプレイ・queue 飽和時のみ返却。B-251 §3.6 準拠）。

### 2.6 検証専用 `/lifeadmin` 追加（権限 `fugu.life.admin`・ユーザー名バイパスなし）

既存 `status` / `setlevel` / `giveboss` の出力・挙動は不変。追加サブコマンドのみ:
- `mastery <player>`: 7 職の `m=<rank> xp=<xp> proof=<n>` ＋ `week=<weekKey>` ＋ 今週試練（`job:choice:status:progress`）を 1 行出力。
- `setmasteryxp <player> <JOB> <0..250000>`: 検証用シード（`life_mastery_progress` を整合更新、rank>=8 なら図鑑 slot3 解禁、台帳は書かない）。
- `grantxp <player> <JOB> <1..25000>`: 検証用に Lv100 限定で JOB_XP 台帳相当（`source_key=admin_grant:<uuid>:<一意>`、現週キー、mastery XP 加算・上限クランプ・週次進捗・M8 図鑑反映）を 1 件記録。
- `resetmastery <player>`: 検証後片付け用に 4 新テーブルの当該プレイヤー行のみ削除。
- `setmain <player> <JOB> [JOB2]`: 検証用にメイン職を最大 2 職へ設定（`life_profiles.main_job_0/1`、`state_version`/`main_jobs_version` 整合、Lv25 以上のスキルスロット ord 整合）。
- `giveprep <player> <tool|potion|dish> [count]`: 検証用に本番 PDC 目印付きボス加工品を付与（`tool`=`IRON_INGOT` + `fugu_bosslife:tool_id=boss_whetstone`、`potion`=`POTION` + `boss_prep_item` + `fugupotions:kind=boss_slayer_guard`、`dish`=`COOKED_BEEF` + `boss_prep_item` + `fugu_cooking:dish_id=boss_ignis_grill`。本番生成物の分類テストは既存 B-268 シナリオ/実物 PDC 契約で担保）。

### 2.7 UI（既存タブ 2 / 5 内・新規タブなし）

- **タブ 2「スキル＆熟練」** レイアウト再構成（`LifeUiLayoutMath.SkillTabLayout` 拡張、既存の `headerWell` / `passiveWell` / `activeWell` は保持しつつ新領域を追加。全リージョンが `contentRect` 内・相互非重複・ヒットテスト可能。既存レイアウトテストは新仕様へ更新）:
  - `masteryWell`: 選択中職のマスタリー（`M{rank}/10`・XP バー `xp/25,000`（M10 は MAX）・`CD -{rank}%`・M1/M2/M5/M8/M10 の解禁チップ・極意パッシブ I/II の名称と値）。M10 は `称号『究極』` を表示し、非ネオン金色の静かな明滅演出（`FovClientSettings.reduceMotion()` 時は完全静止）。
  - `weeklyWell`: 全幅見出し帯（`weeklyHeadingRect()`）に「週次 巨匠の試練」現週キーと「月02:00更新」を省略せず表示し、その下へ最大 2 行（メイン Lv100 の未選択行＋既存行）。未選択行は `①納品` / `②XP 2,000` チップ、JOB_XP 進行中は `進捗 x/2,000` バー、完了行は `受取` チップ。クリックで `LifeClientNetworking.sendWeeklyTrialAction(jobId, 0|1|2)`、既存 `setFeedback` 流儀。
  - `passiveWell`（既存 3 行の職パッシブ名）と `activeWell`（既存 2 スキルスロット・割当クリック）は既存機能を維持。密に収まる行高へ調整可。
  - 週次行の `eligible` はサーバー値を使用（クライアント推測なし）。ボタン活性はサーバー提供の choice/status/eligible と `TRIAL_*` 結果で決まる。
- **タブ 5「実績＆マルチ特典」**（`LifeUiLayoutMath.MilestoneTabLayout` 拡張）:
  - 上部/下部に `codexWell` を追加し、既存マイルストーン一覧（`listWell`＋ホイールスクロール）と `footerBar` を維持。`codexWell` に「達人図鑑 {解禁数}/35・巨匠の証 {合計}」ヘッダ、列見出し `霊薬 / 料理 / 砥具 / 極意 / 週次`、7 職行 × 5 セル（合計 35 セル）を `McGuiChrome` カード/チップで描画（解禁=金色系・未解禁=抑制色、非ネオン）。`LifeMilestoneScrollMath` と連動し、現在ページ表示を維持。
  - 装飾表示（3/5 称号・4/5 バッジ・5/5 粒子）は職行またはフッターの集計で明示。
- `LifeScreenModel` へ `mastery` / `weeklyTrial` / `codex` を追加（既存 8 引数コンストラクタは互換オーバーロードで維持）。`LifeClientState.buildScreenModel` でセクション 7/8/9 を変換（欠落時デフォルト）。`LifeClientState` に `buildWeeklyTrialAction` 追加、`LifeClientNetworking` に `sendWeeklyTrialAction` 追加。Bot シナリオは `FuguClientBotMod` へ新規 `life-mastery` 登録（`LifeMasteryBotScenario`）。

---

## 3. レーン分割（ファイル非重複・Muse Ember Max 委譲）

| レーン | 担当ファイル範囲 | 内容 |
|---|---|---|
| **C1 サーバー/コア** | `fugu-life-core/src/**`、`fugu-life/src/**` | 4 テーブル DDL・`LifeDatabase` ヘルパー・`LifeMasteryCatalog`/`Passives`/`weekKey`・Repository・`LifeActivityService` JOB_XP 連携・`LifeCompanionUiService` スナップショット/週次 C2S・`LifeWireCodec` セクション 7-9/0x0B・`LifeCompanionBridge` 物品納品・`LifeBossProcessedItems`・`LifeAdminCommandExecutor` 追加コマンド・`LifeSkillCatalog` CD 補正・全単体テスト |
| **C2 クライアント UI/通信/Bot** | `fugu-companion-client/src/main/java/dev/fugu/companion/client/life/**`＋対応テスト、`fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/life/**`＋対応テスト、`fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/LifeMasteryBotScenario.java`（新規）＋`FuguClientBotMod.java`（登録 1 箇所） | `LifeScreenModel` 拡張・`LifeUiLayoutMath` タブ 2/5 拡張・`LifeClientState` 変換/送信・`LifeClientNetworking`・`FuguLifeScreen` 描画/クリック・`LifeMasteryBotScenario`（`life-mastery`） |
| **C3 検証シナリオ** | `distribution/live-test/scenarios/b283-life-mastery.mjs`（新規） | 2-Bot ライブ検証シナリオ（`/lifeadmin`・実精錬クラフト・DB 検証）。`distribution/scripts` 変更は原則不要（必要時のみ最小） |
| **検証** | 統合・単体実行・独立パトロール 4 体・ライブ/実クライアント/Visual QA・復元・`main` 統合 | 指揮官＋独立パトロール（Ember×3＋SubQ Savant×1） |

- 契約は本計画書 §2 を正本とする。C1→C2 は wire/model 契約が固定済みのため並列着手可。競合時は C1 のコードを唯一のソースとして C2 がモデルを追随する。

---

## 4. 検証手順・ゲート（B-251 §4.4 / B-275 ハーネス注意点準拠）

1. **単体テスト**: `fugu-life-core` / `fugu-life` / `fugu-companion-client` / `fugu-companion-fabric` を `--rerun-tasks --no-daemon` で全実行（`JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`）。既知環境依存 2 件（`PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`、`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`）以外失敗 0。新規テスト必須: DDL/CHECK/既存 23 テーブル・6 トリガ不変、rank/CD/台帳冪等/上限、JOB_XP 100 跨ぎ・Lv100 蓄積、週次（週キー境界・最大 2 枠・選択固定・納品 PDC 分類・XP 2,000・受取 5,000+証 1・コイン 0・再取得不可・リプレイ）、図鑑 35 枠・装飾導出、wire 7-9/0x0B の Golden・不正値拒否・欠落フォールバック、bridge 納品の消費/返却、管理コマンド権限/入力、UI レイアウト非重複/ヒットテスト、reduceMotion 静止。
2. **独立パトロール 4 体**（新規セッション・Read-Only・Ember Max×3＋SubQ Savant×1、観点分割: ①コア/DDL/マスタリー/台帳 ②週次/納品/ブリッジ/管理コマンド ③UI/通信/Bot ④SubQ 横断仕様・経済・保護・後方互換）。P0/P1=0 必須、P2 も解消を原則（残 P3 は記録）。
3. **2-Bot ライブ** `b283-life-mastery` を 2 回連続 PASS（`slot-2`/`slot-3` を coord 予約・リース取得。B-275 手順: スロット使用前バックアップ→ `stage-prod-26.2.ps1 -Target <slot> -StageNext -StageS5 -StageS6F -StageS9 -StageS10 -SkipCoord` → `live-test.ps1 -NoCoord`。`-Stage` 頼みは op.lock 不整合で失敗するため使わない）。既存回帰 `b245c-life` を実行。
4. **実クライアント OpenGL** `life-mastery -RequireCompanion`（FuguClientBotMod 登録名）を 2 回連続 PASS（`reportPass=true`, `clientExitCode=0`, `serverFuguErrorCount=0`, Companion ゲート verified）。撮影 9 枚: タブ 2（M5/M10・極意・週次未選択/完了/受取後）、M10 `reduceMotion` 有効静止（`09-skills-m10-reduced-motion.png`・撮影後元値へ復元）、納品消費後の状態、タブ 5（達人図鑑 35 枠・解禁/装飾）。既存 `b245c-life-ui` 回帰 1 回。`slot-2` 使用時 FuguSoundboard 外部パック起因リロードや FuguMap port 8890 衝突は B-268/B-275 手順で回避・復元。
5. **独立 Visual QA**（画像入力対応モデル・Gemini 4 Neon High 等）: 実クライアント 2 回分の画像を目視、非ネオン・デザインシステム・文字切れ/重なり/コントラスト・`F9` 低モーション方針・既存レイアウト回帰を確認し **P0/P1/P2=0**（既知 P3 は記録）。
6. **証跡・記録**: `docs/audits/<実施日>-B-283-verification.md`、`docs/audits/<実施日>-B-283-evidence/`（live JSON・実クライアント PNG/report/summary・Visual QA 記録）、`docs/audits/<実施日>-B-283-unit-tests.txt`。計画書を `CLOSED PASS` 化。
7. **復元・統合・片付け**: 検証スロット使用前バックアップへ SHA-256 完全復元（ファイル数・diff/missing/extra=0、外部 claim-proof 台帳も原状回復）→ coord リース解放。`fugu-coord.ps1 merge` リース取得＋`check-main-clean` 確認後、`main` 取り込み（競合解消）→ 単体再実行 → `main` へ merge。統合後のみ `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新。`lane-done`・worktree/ブランチ削除・リース全解放。本番・`pins.json`・秘密・人 OP 名未接触を確認。検証時点のブランチでは、FuguCore.jar ソース未変更ながら B-272 統合後のビルド SHA-256（`e30baae2…`）へ manifest を一時同期し deploymentId `ba0e7485…` で stage/preflight PASS を確認した。`main` 取り込み時（main は B-279 が FuguCore を更新済み）は競合を main 側の manifest（`f3a31fb7…` / deploymentId `b7c5bced…`）採用で解消し、最終ビルド・stage 対象を main の正本に一致させた。

---

## 5. 完了条件（B-251 §5 Wave C）

- [x] M1〜M10（25,000 XP/ランク・250,000 上限・CD −1%/ランク max −10%・M1/M2/M5/M8/M10 マイルストーン・極意パッシブ判定表・極意レシピ・究極称号＋F9 低モーション演出）が動作し単体テストで固定。
- [x] 週次「巨匠の試練」（メイン Lv100 ごと週 1・最大 2 枠/週・月曜 02:00 JST・①PDC 検証付きボス加工品 1 個消費/②作業 XP 2,000・報酬マスタリー XP 5,000＋巨匠の証 1・コイン/通常 XP なし・再抽選なし・冪等）が動作。
- [x] 達人図鑑 35 枠（7 職×5: ボス加工品 3＋極意品 1＋週次納品 1）・装飾報酬のみ（コイン/XP なし）が動作。
- [x] 追加 4 テーブルのみで既存 20 テーブル・6 トリガ・CHECK・Lv1〜100・14 技・依頼・5 タブの既存仕様不変。既存ゲート 3 種は既定 OFF 維持。
- [x] UI は既存タブ 2/5 統合・新規タブ/画面/HUD/チャネル/モジュールなし・非ネオン・`F9` 低モーション・新クライアントの欠落フォールバック。
- [x] 単体テスト（触った 4 モジュール 2,096 tests / failures 0 / errors 0 / skipped 1）・独立パトロール 4 体＋再確認・2-Bot ライブ 2 連続・実クライアント 2 連続＋既存回帰＋Visual QA PASS、証跡・検証記録・計画書 CLOSED、スロット復元、`main` 統合・片付け。

---

## 6. 参照文書

- [B-251-BOSS-LIFE-CIRCULATION.md](B-251-BOSS-LIFE-CIRCULATION.md)
- [2026-12-15-BOSS-LIFE-CIRCULATION-DESIGN-DRAFT.md](../design/2026-12-15-BOSS-LIFE-CIRCULATION-DESIGN-DRAFT.md)
- [B-245-FUGU-LIFE-REBORN.md](B-245-FUGU-LIFE-REBORN.md) / [B-245c-LIFE-UI-HUD-WAVE3.md](B-245c-LIFE-UI-HUD-WAVE3.md)
- [2026-12-19-B-268-BOSS-LIFE-verification.md](../audits/2026-12-19-B-268-BOSS-LIFE-verification.md) / [2026-12-19-B-275-verification.md](../audits/2026-12-19-B-275-verification.md)
- [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) / [PARALLEL-SESSIONS.md](../ops/PARALLEL-SESSIONS.md)

## 7. 改訂履歴

- 2026-12-19 初版作成（B-251 Wave C を B-283 として分離着手。4 テーブル・マスタリー/週次/図鑑/極意判定・wire/UI/検証手順を固定）。
- 2026-12-19 独立パトロール・SubQ Savant 監査の指摘を反映: 週次受取 source_key を `weekly_claim:<playerUuid>:<weekKey>:<jobId>` へプレイヤー別化、週次見出し帯 `weeklyHeadingRect()`・行の 2 行表示、`COMMIT_UNKNOWN` 時は納品アイテムを返却しない（`deliveryOutcomeUnknown`）、`reduceMotion` 静止証跡（9 枚目）追加、ライブシナリオの RCON 非同期コマンドを DB/状態ポーリング化・2 回連続実行対応、Visual QA P2（行余白・AA コントラスト・週次行高 21〜22px）、`LifeBossProcessedItemsTest` の環境前提 1 skip を既知として記録。
- 2026-12-19 検証完了につき `CLOSED PASS` 化。実装・修正コミット: `64b55a61`→`8330d606`→`da50e711`→`1bb9804f`→`28b5421c`→`467c87bb`→`688318d0`→`307cb14c`→`77cd9f9d`。検証記録は `docs/audits/2026-12-19-B-283-verification.md`、証跡 `docs/audits/2026-12-19-B-283-evidence/`、単体一覧 `docs/audits/2026-12-19-B-283-unit-tests.txt`。
