# B-245b Slice 4: Wave 2 SPI 接続第 1 弾 — FuguFishing 双方向接続（67 種報酬・専用優先・鮮魚目利き売却ボーナス・売却監査）計画書

- **作成日**: 2026-12-19
- **状態**: **`CLOSED PASS`**（2026-12-19・単体テスト・2-Bot ライブ 2 回連続・独立パトロール・検証スロット完全復元まで完了）
- **親計画（凍結・未改変）**: [B-245-FUGU-LIFE-REBORN.md](B-245-FUGU-LIFE-REBORN.md) §3.2.2・§3.4・§3.7・§4.3 Wave 2（`B-245b`）
- **背景設計（凍結・未改変）**: [B-245-LIFE-JOBS-REVIVAL-DESIGN.md](../design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md) §2.2・§4・§5
- **前段**: [B-245b-SLICE3-OTHER-JOBS-REWARDS.md](B-245b-SLICE3-OTHER-JOBS-REWARDS.md)（`CLOSED PASS`・`main` 統合 `b91b9830`）
- **ユーザー確認（2026-12-19）**:
  1. 範囲: **FuguFishing SPI 接続（推奨）** — 現行 FuguFishing **67 種**（Common20/Uncommon19/Rare14/Epic11/Legendary3）を対象に、①カスタム釣果の ANGLER 報酬（レア度別・RUNE なし）＋専用優先でバニラ釣果報酬スキップ ②売却ボーナス（鮮魚目利き Lv1 +5%→Lv100 +20%・25,000 C/日上限内・自己採捕魚のみ・UI/決済一致・売却監査証跡） ③FuguLife が `LifeSkillService` を ServicesManager 登録し FuguFishing が参照、を実装。
  2. カスタム釣果報酬: **5 段階案 A** — Common 12 C/18 XP、Uncommon 25 C/38 XP、Rare 55 C/82 XP、Epic 100 C/150 XP、Legendary 180 C/220 XP。枝は `COIN_PAYOUT`/`JOB_XP`/`QUEST_PROGRESS` の 3 枝で **RUNE_XP なし**（`LifeRuneListener` が釣りをカバー済みのため二重付与防止、Slice 3 バニラ釣果と同様）。
  3. 鮮魚目利き売却ボーナス: **提案式で OK** — 売却者自身が釣獲者（`catcher_uuid == seller`）の魚のみ加算。`sellBonusBps(lv) = 500 + (1500 * (clamp(lv,1,100) - 1)) / 99`（整数切捨て。Lv1 +5.00%、Lv50 +12.42%、Lv100 +20.00%）。1 匹あたり `floor(基本単価 × bonusBps / 10000)` を加算してから匹数掛け。メイン職ボーナス加算なし。`LifeSkillService` 未接続/失敗時は +0% で基本売値のみ（加算 OFF）。既存 25,000 C/日上限はボーナス込みの売却額でカウント（上限は据え置き）。
  4. 売却監査証跡: **売却監査テーブルを追加** — `FishingDatabase` に `fish_sell_audit` を追加し、単品/一括の売却 ID・プレイヤー・業務日・採捕者・魚明細（species/size/catcher/minigame/基本額/加算率/加算額/合計）・見積時 bonusBps・予約額（minor）・状態（PREPARED/SOLD/RESTORED/ROLLBACK_FAILED/COMMIT_UNKNOWN/FAILED）・operationId を記録。失敗時は返却/枠戻しを記録し COMMIT_UNKNOWN は fail-closed 維持。
- **ブランチ / Worktree**: `feat/b245b-life-slice4-fishing` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b245b-life-slice4-fishing`（起点 `main` `c627cacf`）
- **レーン**: `ses_d920bc793ffeK2V1KxBu0yclXv`（modules=`fugu-life,fugu-fishing,distribution,docs`）

---

## 1. 目的

Slice 3 までで 5 職のバニラ行動報酬導線を実装した。本スライスは凍結設計 Wave 2 の **既存 Fugu 生活プラグイン SPI 接続第 1 弾**として、`FuguFishing`（現行 67 種）と `FuguLife` を双方向接続する:
- `FuguLife` が `dev.fugu.api.skill.LifeSkillService` の実提供者を Bukkit `ServicesManager` へ登録し、`FuguFishing` がカスタム釣果を生活職活動として記録できるようにする（`FuguFishing` は `LifeSkillService` の既存シグネチャのみ使用し、`fugu-core-api` 変更なし・`FuguLife` 不在時は完全 no-op で従来動作）。
- `FuguFishing` のカスタム釣果にレア度別の ANGLER 報酬（3 枝・RUNE なし）を付与し、同一投で `FuguLife` のバニラ釣果報酬が二重付与されないよう **専用優先**（カスタム釣果が処理する投ではバニラ報酬をスキップ、専用不在確証時のみバニラ 1 回）を成立させる。
- `FuguLife` の ANGLER レベルに応じた鮮魚目利き売却ボーナス（自己採捕魚限定、UI/決済一致、25,000 C/日上限内）と、単品/一括売却の監査証跡テーブルを追加する。

## 2. スコープ

### 2.1 FuguLife の `LifeSkillService` 提供者登録（`fugu-life`）

- `LifeCompanionUiService`:
  - 既存の `LifeActivityService`（`implements LifeSkillService`）を外部公開するため、`public LifeSkillService externalSkillService()` を追加（返す実装はクエリを `activityService` に委譲し、`recordActivity` は新設 `recordExternalActivity(LifeActivityEvent)`、`backfillReservedBranches` は新設 `backfillExternalBranches(BackfillRequest)` に委譲）。
  - `recordExternalActivity(LifeActivityEvent event)`: `requireOpen()` のうえ `activityService.recordActivity(event)` を呼び、`ACCEPTED` のときのみ `onOutboxChanged.run()`（例外握り潰し）を実行。`RUNE_XP` 枝が `COMPLETED` かつ `reserved_rune_xp > 0` の場合は既存 `grantReservedRuneXp` で `sourceKey = "life_" + event.actionKey()` として還元（本スライスの釣果イベントは RUNE 枝なしのため実発火なし・将来の外部接続用に汎用化）。結果は `ActivityRecordResult` をそのまま返す。
  - 外部プロバイダの `getJobLevel` は `LifeActivityService.getJobLevelOrZero`（未初期化=1、正常=`row.level()`、DB 例外/クローズ時=0 fail-closed）へ委譲する（内部既存 `getJobLevel` の例外時 Lv1 契約は不変）。
  - `backfillExternalBranches(BackfillRequest request)`: `activityService.backfillReservedBranches(request)` を呼び、`ACCEPTED` 時のみ `onOutboxChanged.run()`。結果を返す。
- `FuguLifePlugin`:
  - `onEnable` で `LifeSkillService` 提供者を `getServer().getServicesManager().register(LifeSkillService.class, provider, this, ServicePriority.Normal)` で登録し、フィールドに保持。既存の起動ログ/Slice 3 説明に「LifeSkillService 登録」を追記する（設定キー不変）。
  - `onDisable` で既存のリソース解放前に `unregister(LifeSkillService.class, provider)`（例外は FINE 握り潰し）→ フィールド null 化。既存の解放順序（retry task → explorer shutdown → placedBlockStore → channels → runtime → service）は壊さない。
  - `FuguLifePluginConnectionProofTest` を更新（登録/解除の必須文字列、`LifeSkillService` 参照、禁止参照維持）。`:fugu-life:verifyLifeArtifacts` が引き続き PASS すること（`fugu-core-api` 既存クラス・`fugu-life-core` 固定 11 クラスは不変、新規クラスは fugu-life 側のみ）。

### 2.2 釣果報酬テーブル・共通投 ID・バニラ釣果の専用優先（`fugu-life`）

- 新規 `LifeFishingPricing`（純 Java）:
  - 5 キーを登録（すべて `pricingVersion=1` / `taxPolicyVersion="v1"` / `byproduct=null` / `firstDiscovery=false` / `maxCount=1` / `eligibleBranches={COIN_PAYOUT, JOB_XP, QUEST_PROGRESS}`（RUNE なし））:
    - `fish_species_common`: `unitBaseMinor=1_200`（12 C） / `unitBaseXp=18`
    - `fish_species_uncommon`: `2_500`（25 C） / `38`
    - `fish_species_rare`: `5_500`（55 C） / `82`
    - `fish_species_epic`: `10_000`（100 C） / `150`
    - `fish_species_legendary`: `18_000`（180 C） / `220`
  - `LifeCompanionUiService` の `productionPricing` に `LifeFishingPricing.registerInto(...)` を追加（既存採掘/精錬・醸造/他 5 職キーは不変）。
- `RegisteredSourceRegistry` 追加:
  - `("fugu_fishing", new AllowedParentSpec("fishing", "cast", 1))`
  - `("fugu_life", new AllowedParentSpec("fishing", "cast", 1))`
- **共通投 ID の正準親**: `CanonicalParentId("fishing", "cast", List.of(castUuid))`（`fishing:cast:v1:1:<castUuid>`、castUuid は釣り針エンティティ `FishHook#getUniqueId()` の UUID 文字列）。Slice 3 のバニラ釣果 `recordVanillaFishingActivity` も `fish_catch` 2 成分からこの共通形へ移行（`operationId` は既存 `fish:<player>:<castId>`、evidenceDigest は決定的のまま）。旧 `fish_catch` registry 仕様は未使用化（互換登録は不要、関連テストは新形へ更新）。
- **専用優先（バニラ報酬スキップ）**:
  - `LifeAnglerListener`（バニラ釣果 `fish_vanilla_catch` 担当）に判定を追加: `PlayerFishEvent.State.CAUGHT_FISH` の捕獲物がバニラ魚素材（`COD`/`SALMON`/`TROPICAL_FISH`/`PUFFERFISH`）かつ `Bukkit.getPluginManager().isPluginEnabled("FuguFishing")` かつ `player.hasPermission("fugu.fishing.use")` の場合は、その投は FuguFishing の専用カスタム釣果が処理するため **バニラ報酬の記録をスキップ**する（FuguFishing 側の AFK 停止は FuguLife 側 `LifeAnglerGuard` も同一規則・同一イベント列で停止するため二重付与なし。FuguFishing が未導入/無効・権限なし・宝/ゴミ等の非魚素材の場合は従来どおりバニラ報酬を 1 回記録する）。バニラ釣果の AFK ガード・水限定・castId 決定性は維持。
  - `LifeCompanionUiService.recordVanillaFishingActivity` の Javadoc・テスト（`LifeOtherJobsActivityTest` / `LifeAnglerListenerContractTest`）を共通投 ID・スキップ条件に合わせて更新。

### 2.3 FuguFishing カスタム釣果の ANGLER 報酬接続（`fugu-fishing`）

- **castId の伝播**:
  - `FishingListener` で釣り針 UUID を castId として捕捉（`FISHING` 状態で `hook.getUniqueId()` をプレイヤー別 active cast として保持、または `REEL_IN`/`CAUGHT_FISH` の hook UUID を使用。`triggerCustomCatch` に castId を渡す）。
  - `FishingGameplayService.deliverCaughtFish` に castId 付きオーバーロードを追加（既存 4 引数は castId=null で互換維持）。`PullMinigameService.begin` のコールバック（`gameplayService::deliverCaughtFish`）は castId を捕捉して 5 引数版を呼ぶ（ミニゲーム完了/タイムアウト時の遅延配送でも同じ投 ID で 1 回だけ記録）。管理コマンド `/fish admin ...` の付与は castId=null のため生活報酬対象外。
- 新規 `FishingLifeBridge`（FuguFishing 内、純 Java テスト可能な形）:
  - `LifeSkillService` を `Bukkit.getServicesManager().getRegistration(LifeSkillService.class)` から都度解決（`FuguLife` 不在/無効/例外は no-op・FINE 握り潰し。`FishingLifeBridge` はサービス供給関数と非同期実行エグゼキュータを注入可能にする）。
  - `recordCustomCatch(UUID playerId, UUID castId, String speciesId, FishRarity rarity, Instant completedAt)`:
    - `LifeActivityEvent` を構築: `sourceId="fugu_fishing"`, `operationId="fish:"+playerId+":"+castId`, parent `fishing:cast` [castId], branches `{COIN_PAYOUT, JOB_XP, QUEST_PROGRESS}`, `playerId`, job `ANGLER`, `actionKey=FishingLifeBridge.actionKeyFor(rarity)`（`fish_species_common` 等）, `count=1`, `completedAt=Instant.now()`, `evidenceVersion=1`, `evidenceDigest=lowercase sha256 hex("fishing:catch:v1:"+playerId+":"+speciesId+":"+rarity+":"+castId)`（いずれか null は no-op）。
    - メインスレッドの SQLite 待機を避けるため、非同期エグゼキュータ（既定: Bukkit async scheduler）へ投入し、`LifeSkillService.recordActivity` を呼ぶ。結果が `ACCEPTED`/`DUPLICATE`/`DUPLICATE_CROSS_SOURCE` 以外なら FINE ログ（fail-closed、釣り本体は成功継続。DUPLICATE 系は無言許容）。provider 不在時は何もしない。
    - `deliverCaughtFish` の成功後（カスタム魚アイテム付与・fishing.db 記録後）に 1 回だけ呼ぶ（castId 非 null 時のみ）。同一 castId の再送は parent 決定的重複で追加付与なし。
- `FuguFishingPlugin`: `FishingLifeBridge` を生成し `FishingGameplayService` へ注入（既存コンストラクタ互換維持）。起動ログに Life 接続状態（provider 検出有無）を INFO で簡潔に出す。`plugin.yml` に `softdepend: [FuguLife]` を追加（無くても ServicesManager 解決は動くが、ロード順の明示と任意依存の意思表示。必須依存ではない）。説明を Slice 4 内容へ更新。

### 2.4 鮮魚目利き売却ボーナス＋売却監査テーブル（`fugu-fishing`）

- 新規 `FishingSellBonus`（純 Java）:
  - `public static int sellBonusBps(int level)`: `clamped = max(1, min(100, level))`、`500 + (1500 * (clamped - 1)) / 99`（整数切捨て）。Lv1=500（+5.00%）、Lv50=1242（+12.42%）、Lv100=2000（+20.00%）。
  - `public static long bonusCoins(long baseUnitCoins, int bonusBps)`: `baseUnitCoins <= 0 || bonusBps <= 0 ? 0 : (baseUnitCoins * bonusBps) / 10000`（`Math.multiplyExact` 等で桁あふれ安全、上限有界）。
  - `public static long unitSellCoins(long baseUnitCoins, boolean selfCaught, int bonusBps)`: 自己採捕時のみ `base + bonus`、非自己採捕時は `base`。
- `FishingLifeBridge` に `sellBonusBps(UUID playerId)` を追加:
  - `LifeSkillService` provider が存在する場合のみ `getJobLevel(playerId, LifeJobKey.ANGLER)` を取得。provider 不在・例外・取得レベル `<= 0`（FuguLife 外部プロバイダの DB 失敗/クローズ時 0）は **0 bps**（加算 OFF）。Lv1..100 は式へ、100 超はクランプ。
- 価格計算の一元化（UI/決済一致）:
  - `FishingGameplayService` に `bonusBps` スナップショットと共通計算を持たせる:
    - `listInventoryFish(Player player)`: 冒頭で `int bonusBps = lifeBridge.sellBonusBps(player.getUniqueId())` を 1 回取得し、各スロットの `unitSellCoins = FishingSellBonus.unitSellCoins(baseUnit, fish.catcherUuid().equals(playerId), bonusBps)` を返す（FishingChestGui / FishingCompanionBridge の既存表示がそのまま一致）。
    - `executeSellSlot` / `executeSellAll`: 冒頭で同じ `bonusBps` スナップショットを 1 回取得し、`SellSlotItem` の基本単価から自己採捕判定込みで実売単価を計算（`SellInventoryAdapter` の基本単価計算は従来の `FishCatalog.calculateSellCoins` のまま＝テスト互換）。`sellAll` の日次上限フィット計算・部分売却・`FishingEconomy.sellFishAtomic` への合計額・返却/枠戻し判定はすべてボーナス込み合計額で一貫させる。
    - 売却成功メッセージ（単品/一括）の合計額も同じ計算値を表示。ボーナス内訳（基本額＋ボーナス額）を必要なら文言に含める（既存テストのメッセージ完全一致がある場合は互換に配慮しつつ更新）。
  - 基本単価のロア「査定額」は釣獲時点の基本額のまま（売却画面の実額は listInventoryFish / 売却結果で一致）。必要なら「基本査定額」表記へ調整可。
- 売却監査テーブル（`FishingDatabase`）:
  - スキーマを **v2** へ更新（既存 DB v1 からの追加マイグレーション: `fish_sell_audit` テーブルを `CREATE TABLE IF NOT EXISTS` で作成し `schema_version`/`user_version` を 2 へ。新規 DB は最初から v2。`FishingDatabaseTest` 更新）。
  - `fish_sell_audit` 列（実装確定）: `sale_id TEXT PRIMARY KEY`（UUID）、`player_uuid TEXT NOT NULL`、`player_name TEXT NOT NULL`、`day_key TEXT NOT NULL`、`mode TEXT NOT NULL`（`SINGLE`/`BULK`）、`status TEXT NOT NULL`（`PREPARED`/`SOLD`/`RESTORED`/`ROLLBACK_FAILED`/`COMMIT_UNKNOWN`/`FAILED`）、`total_base_coins INTEGER NOT NULL`、`bonus_bps INTEGER NOT NULL`、`total_bonus_coins INTEGER NOT NULL`、`total_coins INTEGER NOT NULL`、`reserved_minor INTEGER NOT NULL`、`operation_id TEXT`、`error_code TEXT`、`items_json TEXT NOT NULL`（各魚: `fishId`（種 ID 兼任）, `jaName`, `catcherUuid`, `amount`, `sizeCm`, `minigameBonus`, `baseUnitCoins`, `bonusUnitCoins`, `unitSellCoins`, `selfCaught` の配列 JSON。個別 `slot` は保持しない）、`created_at_ms INTEGER NOT NULL`、`updated_at_ms INTEGER NOT NULL`。
  - 記録手順（単品/一括共通）:
    1. 売却 ID（既存 `operationKey` UUID）を発行し、基本額・bonusBps・加算額・合計・魚明細・予約予定額（`config.coinsToMinor(totalCoins)`）を確定した `PREPARED` 行を、アイテム除去前に SQLite へ保存（保存失敗時はアイテム未除去・未課金のまま danger 返却。この時点では監査行なし）。
    2. アイテム除去 → `FishingEconomy.sellFishAtomic` 実行（既存の日次予約→CurrencyService→確定的失敗時の枠戻し/返却、`COMMIT_UNKNOWN` は fail-closed でアイテム未返却・枠維持）。
    3. 結果に応じ監査行を更新: `SOLD`（`operation_id` 記録）、確定的失敗＋返却成功は `RESTORED`、返却失敗を伴う場合は `ROLLBACK_FAILED`（一括はスロット毎に返却を継続し 1 件でも失敗なら `ROLLBACK_FAILED`）、SQLite IOException 時は返却結果に応じ `RESTORED`/`ROLLBACK_FAILED`、`COMMIT_UNKNOWN` は `COMMIT_UNKNOWN`（`operation_id` があれば記録）。監査更新の失敗は本処理の成否を覆さず WARNING ログ（証跡は既存の返却/枠処理が正本）。CHECK の `FAILED` は将来用に予約し、`PREPARED` 後の除去前 Runtime 例外は `PREPARED` 残留（監査ログ §4 に残置 P2 記載）。
  - 既存 `FishingDatabase` 公開メソッドへ監査用 record と `insertSellAudit`/`updateSellAuditOutcome`/`getSellAudit`（テスト・検証用）を追加。既存の `player_daily_sell`・`fish_dex`・`world_records` 等の挙動・スキーマは不変。
- `FishingGameplayServiceTest` / `FishingDatabaseTest` / `FishingEconomyTest` を更新・追加: ボーナス 0%（未接続・他人の魚）／Lv1 5%／Lv50 12.42%／Lv100 20% の端数・複数匹、UI `listInventoryFish` と `sellSlot`/`sellAll` の一致、25,000 C/日上限がボーナス込みで判定されること、単品/一括の監査行（PREPARED→SOLD/RESTORED/COMMIT_UNKNOWN/ROLLBACK_FAILED、返却継続）と item 明細、COMMIT_UNKNOWN の fail-closed 維持。

### 2.5 ライブ検証（`distribution`）

- 新規 `distribution/live-test/scenarios/b245b-life-slice4-fishing.mjs`＋overlay（FuguCore 用 `b245b-life-slice4.yml`）: 検証スロット（`slot-2` 優先、状況により `slot-3`）で:
  - 起動/参加、FuguFishing・FuguLife・FuguCombat・FuguEnchantBridge・FuguRpg 有効、`verification-fixture: false`、FuguLife 起動ログ（Slice 4）・LifeSkillService 登録確認。
  - 密閉水槽で実釣りキャスト（Slice 3 の実証済み水槽・lure 3 付き実キャスト方式）→ FuguFishing カスタム釣獲を発生させ、`life_activity_parents` に `action_key='fish_species_<rarity>'`, job=2, count=1, parent `fishing:cast`（castId 一致）が記録され、claims が COIN/JOB（＋当日 ACTIVE ANGLER 依頼があれば QUEST）、RUNE_XP なし、`LIFE_PAY` gross=net=レア度単価×100 minor（非メイン Lv1 等の倍率は予約値正本で検証）・CONFIRMED・treasury=0、ANGLER `total_xp` がレア度 XP 分増加、を確認。同一キャストで `fish_vanilla_catch` 親が重複作成されないこと（専用優先）を確認。
  - 入手したカスタム魚を `/fish sell all`（または `sell` コマンド）で売却 → `plugins/FuguFishing/fishing.db` の `fish_sell_audit` が `BULK`/`SOLD`、`bonus_bps=500`（Lv1、初回捕獲で Lv が上がらない場合）または実レベルに応じた式の値、`total_bonus_coins == floor(基本額×bps/10000)` の合計、`total_coins == total_base + total_bonus`、items 明細に `catcherUuid == seller`/`selfCaught=true`、`player_daily_sell.sold_minor == total_coins×100`、Core 残高増加が `total_coins×100 minor` と一致（既存シナリオの Core DB/RCON 確認手段を調査して採用）を確認。売却結果メッセージに合計額が含まれ、UI 表示単価（`listInventoryFish` と同一計算）と一致することを単体テスト＋実測で確認。
  - すべての outbox 行 CONFIRMED・treasury_minor=0・FuguLife/FuguFishing ログエラーなし（既知の ProposalBridge 警告のみ）を確認。finally でボット退出・エンティティ kill・forceload 解除・アリーナ復旧。
- 2 回連続実行は run 間に検証スロットの完全バックアップ復元（life.db・fishing.db・FuguLife/Fishing データ含む）を行う（Slice 3 と同じ運用）。overlay の専用 `external-ledger-path` を使うため、各 Run の起動前に検証スロットの `plugins/FuguCore/claim-proofs-anchor.json`・`claim-proofs.db`（-wal/-shm）と専用外部台帳 `%LOCALAPPDATA%\fugu-verify\b245b-life-slice4-claim-ledger.jsonl` を削除して新規 lineage を初期化し、最終復元でベースラインの claim-proofs ファイルを戻す。必要なら FuguLife config.yml 事前配置（config swap を使う場合）。
- 本スライスは UI/Companion クライアント側のコード変更なし（サーバー側の単価計算・表示データ更新のみ）のため、実クライアント OpenGL 検証・Visual QA は実施しない（必要なら既存 `/fish` 画面の回帰はユーザー確認に委ねる）。

### 2.6 ドキュメント・監査・配備ゲート

- 計画書 `docs/batches/B-245b-SLICE4-FISHING-SPI.md`（本ファイル）、完了後 CLOSED 化。
- 監査ログ `docs/audits/2026-12-19-B-245b-slice4-verification.md` と証跡ディレクトリ `docs/audits/2026-12-19-B-245b-slice4-evidence/`（ライブ Run1/Run2 JSON 等）。
- 配備ゲート: スキーマ v2 化に伴い `distribution/scripts/lib/asset-registry.json` の `fugu-fishing.expectedUserVersion` を `2` へ更新、`distribution/scripts/test-b221a-backup-restore.mjs` の fishing フィクスチャ/断言を v2 化、`docs/ops/INFRASTRUCTURE-MASTER-PLAN.md` の `fishing.db` 表記と v1→v2 一方通行・旧 JAR ロールバック時の移行前バックアップ復元注意を更新（初回パトロール D P2-1 対応）。本番配備時は旧 JAR が v2 DB を開けないためロールバック時に `fishing.db` 復元が必要。
- 既存回帰ライブシナリオ追随: `b184-fishing.mjs` の `user_version` 断言を `>=2`・必須テーブルに `fish_sell_audit` 追加。`b245b-life-slice3.mjs` は起動ログ断言を `FuguLife Wave 2 Slice \d+` へ緩和し、Step 3 のバニラ釣果検証を専用優先フォールバック対応（`fish_vanilla_catch` が記録された場合は従来検証、`fish_species_*` が記録された場合は Slice 4 期待値で検証する二経路）へ更新（再パトロール D P1 対応）。
- `main` 統合後に `main` 側で `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 更新。

## 3. 非ゴール（本スライスでやらない）

- 他プラグイン SPI 接続: `FuguCooking`（調理/B-185 3D 作物）、`FuguPotions` 3D 錬金炉、`FuguCrafting` アフィックス厳選・`/forge` 鍛造、`FuguBlocks`、`FuguMap`、`FuguVillagerBridge` 等。
- `FuguFishing` の既存機能変更（売値基本計算・魚カタログ・図鑑・ミニゲーム・トーナメント・ナブラ・水槽・表示・レア率・投網等の既存挙動）。ただし本スライスで必要な `FishingGameplayService` の売却価格計算・監査・castId 伝播・`LifeSkillService` 接続のみ変更。
- `fugu-core-api` / `fugu-life-core` の変更、`fugu-life` の既存 Slice 1〜3 報酬値・機能の変更（共通投 ID 化に伴うバニラ釣果の parent 形更新と専用優先スキップを除く）。
- 実スキル 14 技・パッシブ実作用、売却ボーナス以外の ANGLER パッシブ（潮読み・希少魚嗅覚）、共有ミニナブラ別枠管理の追加変更、`TreasuryBoostSpi`、Jobs/RPG 切替、Wave 4 委託、本番配備、`pins.json`、本番プレイヤーデータ、`slot-1` 使用。

## 4. 実装分担（ファイル非重複・`opencode-go/muse-ember-1.1#max` へ委譲）

- **Lane A（FuguLife 側）**:
  - `LifeFishingPricing`（新規）、`LifeCompanionUiService`（価格登録・registry 追加・`recordVanillaFishingActivity` 共通投 ID 化・`externalSkillService`/`recordExternalActivity`/`backfillExternalBranches`）、`LifeAnglerListener`（専用優先スキップ・契約テスト）、`FuguLifePlugin`（ServicesManager 登録/解除）、`FuguLifePluginConnectionProofTest`、`LifeOtherJobsPricingTest`/`LifeOtherJobsActivityTest`/`LifeAnglerListenerContractTest` 等の関連テスト。
- **Lane B（FuguFishing コア接続・報酬）**:
  - `FishingLifeBridge`（新規）、`FishingSellBonus`（新規）、`FishingListener`（castId 捕捉・ミニゲーム callback 伝播）、`FishingGameplayService`（`deliverCaughtFish` overload・life bridge 注入・listInventoryFish/sell 単価統一・監査記録）、`FuguFishingPlugin`（bridge 生成・注入・ログ・plugin.yml）、関連テスト（`FishingGameplayServiceTest` 等）。
- **Lane C（FuguFishing 売却監査 DB）**:
  - `FishingDatabase`（v2 migration・`fish_sell_audit` DDL・record/insert/update/get メソッド）、`FishingDatabaseTest`、`FishingEconomy` 必要なら監査連携の最小変更（Lane B とメソッド境界を事前固定）、`FishingGameplayService` の監査呼び出しは Lane B が担当するため、Lane C は DB 層 API を先に提供またはシグネチャ固定。ファイル重複を避けるため、Lane A/C は先行し、Lane B は提供された API を利用。テストは各レーンで追加。
- **Lane D（ライブ検証シナリオ）**: `distribution/live-test/scenarios/b245b-life-slice4-fishing.mjs`＋overlay。Lane A/B/C の API/仕様に基づき作成。
- 実装はすべてサブエージェントへ委譲、独立パトロールは ember×3＋subq-savant×1（Read-Only・新規）。

## 5. 検証・完了条件

- 単体テスト: `:fugu-life:test` 全件 PASS、`:fugu-fishing:test` 全件 PASS、`:fugu-life:verifyLifeArtifacts` PASS。必要なら関連モジュールのコンパイル確認。
- 独立パトロール 4 班（ember×3＋subq-savant×1）全 **P0=0 / P1=0**（P2 は監査ログ記録）。
- 2-Bot ライブ `b245b-life-slice4-fishing` **2 回連続 PASS**（カスタム釣果報酬・レア度別値・専用優先・売却ボーナス・監査テーブル・`treasury_minor=0`・`fuguOrViaErrorCount=0`）。
- 検証スロット完全復元（SHA-256 一致）、lease 解放、一時バックアップ・台帳・worktree 片付け、`main` 統合、`STATUS.md`/`NEXT-CONTEXT.md` 更新（main 側）、本計画書 CLOSED 化、監査ログ・証跡作成。
- 保護対象（本番・`pins.json`・本番 Gateway/playit・本番プレイヤーデータ・凍結 3 文書・秘密情報・人 OP 名）未接触、検証ボット `fugubot1`/`fugubot2` のみ、`slot-1` 未使用。

---

## 6. 完了結果（2026-12-19）

- **単体テスト**: `:fugu-life:test` **452 tests / 53 classes PASS**、`:fugu-fishing:test` **85 tests / 17 classes PASS**、`:fugu-life:verifyLifeArtifacts` **PASS（failures=0）**。
- **2-Bot ライブ（`slot-2`）**: `b245b-life-slice4-fishing` **2 回連続 PASS**（Run1 `20261219-111525-slot-2-p30204` / Run2 `20261219-111819-slot-2-p34404`、各 4/4 ステップ・`fuguOrViaErrorCount=0`・`newErrorCount=1` は ProposalBridge 警告のみ）。
  - 両 Run 共通: 実釣り cast で `fish_species_common`（12C/18XP、COIN/JOB、RUNE なし、専用優先で `fish_vanilla_catch` 0 件）、`LIFE_PAY gross=net=1200 minor CONFIRMED`・`treasury_minor=0`、ANGLER XP +18、`fish_dex` +1、claim-proof は専用台帳パスのため各 Run 前にベースライン復元＋claim-proofs クリーン化を実施。
  - Run1 売却: `/fish sell all` 1 匹 合計 59C（base 57 + bonus 2、Lv1 bonusBps=500）、監査 SOLD/BULK、reserved/daily=5900 minor、残高 +59C、fishItems 2→1。
  - Run2 売却: 同 86C（base 82 + bonus 4）、監査 SOLD/BULK、reserved/daily=8600 minor、残高 +86C、fishItems 2→1。
- **独立パトロール（ember×3＋subq-savant×1）**: 初回 C FAIL（P1: 一括返却の部分失敗）→修正→再パトロール A/B/C PASS・D FAIL（P1: 既存回帰シナリオ 2 本の追随不足）→シナリオ修正→最終 4 班 **全 PASS（P0=0 / P1=0）**＋シナリオ修正差分の最終 D 再確認 PASS（P0=0/P1=0）。残置 P2 は監査ログ §4 に記録。
- **検証スロット復元**: `slot-2` **3,562 ファイル SHA-256 一致（ok=3562 / diff=0 / missing=0 / extra=0）**、ベースラインの claim-proofs 復元、一時バックアップ・マニフェスト・専用外部台帳削除、lease 解放、`slot-2` FREE 確認。`slot-1`・本番未使用。
- **ドキュメント**: 詳細・証跡は [監査ログ](../audits/2026-12-19-B-245b-slice4-verification.md) と [証跡ディレクトリ](../audits/2026-12-19-B-245b-slice4-evidence/)（`live-test-run1.json` / `live-test-run2.json`）。`main` 統合後に `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` を更新。
