# B-245b Fugu Life Wave 2 Slice 4 検証記録

- **作成日**: 2026-12-19
- **状態**: **`CLOSED PASS`**（単体テスト・2-Bot ライブ 2 回連続・独立パトロール・検証スロット完全復元まで完了）
- **計画書**: [B-245b-SLICE4-FISHING-SPI.md](../batches/B-245b-SLICE4-FISHING-SPI.md)
- **親計画（凍結・未改変）**: [B-245-FUGU-LIFE-REBORN.md](../batches/B-245-FUGU-LIFE-REBORN.md) §3.2.2・§3.4・§3.7・§4.3 Wave 2（`B-245b`）
- **背景設計（凍結・未改変）**: [B-245-LIFE-JOBS-REVIVAL-DESIGN.md](../design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md) §2.2・§4・§5
- **前段**: [B-245b-SLICE3-OTHER-JOBS-REWARDS.md](../batches/B-245b-SLICE3-OTHER-JOBS-REWARDS.md)（`CLOSED PASS`・`main` 統合 `b91b9830`）
- **ブランチ / Worktree**: `feat/b245b-life-slice4-fishing` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b245b-life-slice4-fishing`（起点 `main` `c627cacf`）
- **レーン**: `ses_d920bc793ffeK2V1KxBu0yclXv`（modules=`fugu-life,fugu-fishing,distribution,docs`）
- **ユーザー確認（2026-12-19）**:
  1. 範囲: **FuguFishing SPI 接続** — 現行 67 種対象、カスタム釣果 ANGLER 報酬（レア度別・RUNE なし）＋専用優先、鮮魚目利き売却ボーナス（自己採捕のみ・UI/決済一致・25,000 C/日上限内・監査証跡）、FuguLife の `LifeSkillService` ServicesManager 登録。
  2. カスタム釣果報酬: **5 段階案 A** — Common 12 C/18 XP、Uncommon 25 C/38 XP、Rare 55 C/82 XP、Epic 100 C/150 XP、Legendary 180 C/220 XP。3 枝（`COIN_PAYOUT`/`JOB_XP`/`QUEST_PROGRESS`）で **RUNE_XP なし**。
  3. 鮮魚目利き売却ボーナス: `sellBonusBps(lv) = 500 + (1500 * (clamp(lv,1,100) - 1)) / 99`（整数切捨て。Lv1 +5.00%、Lv50 +12.42%、Lv100 +20.00%）。1 匹あたり `floor(基本単価 × bonusBps / 10000)` 加算後に匹数掛け。自己採捕魚（`catcher_uuid == seller`）のみ。メイン職加算なし。`LifeSkillService` 未接続/失敗時は +0%。既存 25,000 C/日上限はボーナス込みでカウント。
  4. 売却監査: `FishingDatabase` に `fish_sell_audit` を追加（v1→v2 マイグレーション）。単品/一括の売却 ID・プレイヤー・業務日・採捕者・魚明細・bonusBps・予約額（minor）・状態・operationId を記録。

---

## 1. 結果サマリ

| ゲート | 結果 | 内容 |
|---|---|---|
| `:fugu-life:test` | **PASS** | **452 テスト / failures=0 / errors=0 / skipped=0**（53 クラス。Slice 3 の 441 件＋新規 11 件） |
| `:fugu-fishing:test` | **PASS** | **85 テスト / failures=0 / errors=0 / skipped=0**（17 クラス。既存＋新規） |
| `:fugu-life:verifyLifeArtifacts` | **PASS** | `verdict: PASS failures=0` |
| 2-Bot ライブテスト（`b245b-life-slice4-fishing`・`slot-2`） | **PASS（2 回連続）** | Run1 `20261219-111525-slot-2-p30204-b245b-life-slice4-fishing` / Run2 `20261219-111819-slot-2-p34404-b245b-life-slice4-fishing`。各 `pass=true`・4/4 ステップ・`fuguOrViaErrorCount=0`・`newErrorCount=1`（`FuguProposalBridge` DEVELOPMENT secret 警告のみ） |
| 独立パトロール（ember×3＋subq-savant×1） | **PASS** | 初回: A PASS / B PASS / C FAIL（P1=1: 一括返却の部分失敗）/ D PASS → P1・P2 修正 → 再パトロール: A/B/C PASS・D FAIL（P1=3: 既存回帰シナリオ 2 本の追随不足）→ シナリオ修正 → 最終 4 班 PASS（A/B/C/D すべて P0=0/P1=0）＋最終 D シナリオ修正差分再確認 PASS（P0=0/P1=0）。残置 P2 は §4 |
| 検証スロット復元（`slot-2`） | **PASS** | **3,562 ファイル SHA-256 一致（ok=3562 / diff=0 / missing=0 / extra=0）**。claim-proofs ベースライン復元、一時バックアップ・マニフェスト・専用外部台帳削除、lease `lease-a9c40fc0025a` 解放、`slot-2` FREE 確認 |
| 保護対象 | **未接触** | 本番、`pins.json`、本番 Gateway/playit、本番プレイヤーデータ、凍結 3 文書、秘密情報、人 OP 名。検証ボットは `fugubot1`/`fugubot2` のみ、`slot-1`/本番未使用。`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` は作業ブランチでは未編集 |

### ビルド成果物（検証時ステージ JAR）

| JAR | Size | SHA-256 |
|---|---:|---|
| `FuguLife-0.1.0-LIFE.jar`（Slice 4 新規ビルド） | 639,560 B | `89DCB9AF0B4EF1D6CF7834C8D9624AE3F535BFBA942C58AB8325E1503CD3CB4C` |
| `FuguFishing-0.1.0-FISHING.jar`（Slice 4 新規ビルド） | 337,120 B | `D45DA7B103F3F2D844FC091C8D6CCA4DEE205A984B8FCCBE4C0446A0287ECCD9` |
| `FuguCombat.jar`（互換・Slice 2A ビルド） | 842,091 B | `FAFF8FEDB6DE8FF36747E7A2778A3FEC1981B33C7C3E8A3E7315FB6A975A3805` |
| `FuguEnchantBridge.jar`（互換・Slice 2A ビルド） | 399,798 B | `480DE878222DC00504A9910A65E84A19FD4023697AB9C774F689BFEB4C364880` |
| `FuguRpg.jar`（互換・Slice 2A ビルド） | 464,909 B | `DF7C7205B866247469CC08D0C1A726A1494247F623A246B80AEA125DF494C8EB` |

※ 検証 `slot-2` のベースラインは旧世代 `FuguCore` のため、未変更モジュールは Slice 2A で実証済みの互換 JAR（`FuguCombat`/`FuguEnchantBridge`/`FuguRpg`）をステージし、`FuguLife.jar` と `FuguFishing.jar` を新規ビルドへ差し替えた。本番・`pins.json` は未接触。

---

## 2. 実装内容

### 2.1 FuguLife（`fugu-life`）

- 新規 `LifeFishingPricing`（5 キー、すべて `pricingVersion=1`/`taxPolicyVersion="v1"`/`byproduct=null`/`firstDiscovery=false`/`maxCount=1`、3 枝・RUNE なし）:
  - `fish_species_common` 1,200 minor / 18 XP、`fish_species_uncommon` 2,500 / 38、`fish_species_rare` 5,500 / 82、`fish_species_epic` 10,000 / 150、`fish_species_legendary` 18,000 / 220。
- `LifeCompanionUiService`:
  - `productionPricing` へ `LifeFishingPricing.registerInto` 追加（既存キー不変）。source registry に `fugu_fishing`/`fugu_life` の `fishing:cast`（1 成分）を登録し、旧 `fugu_life:fish_catch`（2 成分）を撤去。
  - `recordVanillaFishingActivity` の正準親を `fishing:cast` [castUuid] へ共通化（operationId/evidence は決定的維持、空 worldId 拒否）。
  - 外部 SPI プロバイダ `externalSkillService()` を追加。`recordExternalActivity`（ACCEPTED 時のみ outbox 通知＋RUNE 完了時の `life_<actionKey>` 還元）、`backfillExternalBranches`（ACCEPTED 時のみ通知）。`getJobLevel` は新設 `LifeActivityService.getJobLevelOrZero` へ委譲し **DB 例外/クローズ時 0**（内部既存 `getJobLevel` の例外時 Lv1 契約は不変）。
- 新規 `LifeActivityService.getJobLevelOrZero`: 未初期化=1、正常=`row.level()`、例外=0（`requireNonNull` は維持）。
- `LifeAnglerListener`: AFK ガード記録の後、捕獲物がバニラ魚素材 4 種（`COD`/`SALMON`/`TROPICAL_FISH`/`PUFFERFISH`）かつ `fugu.fishing.use` 権限かつ `FuguFishing` 有効のとき専用優先でバニラ報酬記録をスキップ（例外時は fail-open でバニラ記録継続）。宝/ゴミ・未導入/無効・権限なしは従来どおり 1 回記録。
- `FuguLifePlugin`: onEnable で `ServicesManager.register(LifeSkillService.class, provider, this, ServicePriority.Normal)`（失敗時 WARNING＋継続）、onDisable で既存解放順序の先頭に `unregister`（FINE 握り潰し＋null 化）。起動ログを Slice 4 文言へ更新。`config.yml`/`plugin.yml` は説明文のみ更新（設定キー・commands/permissions 不変）。配線テスト・価格/活動/アングラー契約テスト更新。

### 2.2 FuguFishing（`fugu-fishing`）

- 新規 `FishingSellBonus`: `sellBonusBps(int)`（`500 + (1500 * (clamp(lv,1,100)-1))/99`。Lv1=500/Lv50=1242/Lv100=2000）、`bonusCoins`（`multiplyExact` で桁あふれ安全、`<=0` は 0）、`unitSellCoins`（自己採捕時のみ加算）。
- 新規 `FishingLifeBridge`: ServicesManager を呼び出しごとに解決（不在/例外は fail-closed）。`sellBonusBps(UUID)` は provider 不在・例外・取得レベル `<=0` で **0**、Lv1..100 は式へ、100 超はクランプ。`recordCustomCatch` は `sourceId=fugu_fishing`、`operationId=fish:<player>:<castId>`、親 `fishing:cast` [castId]、3 枝（RUNE なし）、`actionKey=fish_species_<rarity>`、`count=1`、`evidenceDigest=sha256("fishing:catch:v1:<player>:<species>:<rarity>:<castId>")` を構築し非同期ランナー（既定 Bukkit async scheduler）へ投入。結果が ACCEPTED/DUPLICATE 系以外・例外は FINE 握り潰し。
- `FishingListener`: `activeCasts`（hook UUID）を保持し、各ターミナル状態（溶岩分岐・通常 `CAUGHT_FISH`）で consume しつつ hook UUID 優先で castId を伝播。ミニゲーム開始コールバックは castId を捕捉して 5 引数 `deliverCaughtFish` を呼ぶ。管理コマンド `/fish admin` は 4 引数（castId=null）で報酬対象外。quit でクリア。
- `FishingGameplayService`:
  - `deliverCaughtFish` 5 引数版追加（4 引数は castId=null 互換）。配送成功後、castId 非 null のとき 1 回だけ `FishingLifeBridge.recordCustomCatch` を呼ぶ。
  - 鮮魚目利きボーナスを `listInventoryFish`/`executeSellSlot`/`executeSellAll` で冒頭 1 回スナップショット。自己採捕魚のみ 1 匹単位 floor 加算。一括の日次上限フィット計算・部分売却・合計・メッセージ・`FishingEconomy` 予約はすべてボーナス込み実額で一貫。既存 5 引数コンストラクタ互換維持（bridge=null は 0%・記録なし）。
  - 売却監査: アイテム除去前に `PREPARED` を保存し失敗時は未除去・未課金で danger。成功 `SOLD`、確定的失敗＋返却成功 `RESTORED`、返却失敗 `ROLLBACK_FAILED`、COMMIT_UNKNOWN は未返却・枠維持で `COMMIT_UNKNOWN`、SQLite IOException 時は返却＋`RESTORED`（返却失敗時 `ROLLBACK_FAILED`）。監査更新失敗は WARNING のみで売却結果を覆さない。
  - 一括返却 `restoreBatchOrMark` はスロット毎に `try/catch (RuntimeException|LinkageError)` で継続し、1 件でも失敗なら `ROLLBACK_FAILED`、全件成功なら `RESTORED`（初回パトロール P1 修正）。
- 新規スキーマ v2（`FishingDatabase`）: `SCHEMA_VERSION=2`、`fish_sell_audit` テーブル＋index 追加。新規 DB は v2、既存 v1 は単一トランザクションで `fish_sell_audit` 作成・`schema_version="2"`・`PRAGMA user_version=2` へ移行、v2 は冪等 self-heal、その他バージョンは fail-closed。`SellAuditItem`/`SellAuditRecord`、`encodeSellAuditItems`（JSON 配列・null/エスケープ安全）、`insertSellAudit`/`updateSellAuditOutcome`/`getSellAudit` を追加。既存テーブル・既存メソッド不変。
- `FuguFishingPlugin`: `FishingLifeBridge` 生成・注入、起動ログに `lifeSpi=` 出力、onDisable で参照 null 化。`plugin.yml` に `softdepend: [FuguLife]`・description 更新（commands/permissions 不変）。

### 2.3 配備ゲート・ドキュメント（`distribution`/`docs`）

- `distribution/scripts/lib/asset-registry.json`: `fugu-fishing` の `expectedUserVersion` を `1 → 2` へ更新（v2 移行後の本番 DB で `backup-prod-26.2.ps1` が `SCHEMA_VERSION_MISMATCH` を投げないため。初回パトロール D P2-1 対応）。本番配備時は旧 JAR が v2 DB を開けないためロールバック時に `fishing.db` 復元が必要。
- `distribution/scripts/test-b221a-backup-restore.mjs`: fishing フィクスチャを v2（`PRAGMA user_version=2`、`schema_meta(key,value)` に `schema_version=2`）へ更新し、`byId['fugu-fishing'].userVersion === 2` 断言へ追随。`node --check` PASS。初回実行はテスト [13] まで PASS（fishing 断言を含む）後に検証環境の C ドライブ空き容量 0 による `ENOSPC` で後続失敗、再実行は環境タイムアウト。当該スクリプトの完全完走は本スライス品質ゲート外（計画書の必須ゲートは `:fugu-life:test`/`:fugu-fishing:test`/`verifyLifeArtifacts`）。
- `docs/ops/INFRASTRUCTURE-MASTER-PLAN.md`: `fishing.db` 表記を `user_version=2`＋KV `schema_meta`（`fish_sell_audit`）へ更新。

### 2.4 ライブ検証シナリオ・ハーネス（`distribution`）

- 新規 `distribution/live-test/scenarios/b245b-life-slice4-fishing.mjs`（4 ステップ、`budgetMs=13 分`）＋ `overlays/b245b-life-slice4.yml`（FuguCore 用: `companion-required: false`＋`claim-proofs.external-ledger-path: ../b245b-life-slice4-claim-ledger.jsonl`）。configSwaps は FuguCore のみ。
- Step 1: 5 プラグイン有効（`FuguLife`/`FuguFishing`/`FuguCombat`/`FuguEnchantBridge`/`FuguRpg`）、ボット参加、`verification-fixture: false`、FuguLife 起動ログ `Wave 2 Slice 4`＋`LifeSkillService`、FuguFishing 起動ログ `lifeSpi=true`、life.db 基本テーブル＋7 職、fishing.db `user_version>=2`＋`fish_sell_audit`、アリーナ準備。
- Step 2: 密閉水槽で実釣りキャスト（lure 3、lookAt→単発 activateItem→水中ボバー確認→咬み検知→巻き上げ→所持品増加、最大 6 キャスト）。`/fish admin catch` は不使用。`fish_dex` の `caught_count` 増加で FuguFishing カスタム釣獲を確認し、`life_activity_parents` の新規 `fish_species_<rarity>` 1 件（`source_id=fugu_fishing`、job=2、count=1、ACTIVE、正準親 `fishing:cast:v1:1:36/<uuid>`）、COIN/JOB クレーム（ACTIVE ANGLER 依頼がある日のみ QUEST 必須）、RUNE_XP 予約・クレーム不在、LIFE_PAY CONFIRMED（非メイン Lv1 は表値 1,200 minor×倍率、予約値正本）、`treasury_minor=0`、ANGLER XP 増分、`fish_vanilla_catch` 新規 0 件・同一正準親 1 行（専用優先）を検証。
- Step 3: `fish admin resetdaily` 後、`/fugu balance`（b184 実証ヘルパー）で残高取得、売却前 ANGLER レベルから期待 bonusBps を算出、`/fish sell all` をチャット実行。売却応答の匹数・合計額、`fish_sell_audit` 最新行（SOLD/BULK、bonus_bps、items_json の全件 selfCaught=true・catcherUuid=seller・bonusUnit=floor(base*bps/10000)・unitSell=base+bonus、合計/予約額 total×100、operation_id 非空）、`player_daily_sell` の total×100 増加、Core 残高差分一致、魚素材数の soldCount 分減少を厳密検証。
- Step 4: 全 outbox 行 CONFIRMED・`treasury_minor=0`、LIFE_PAY CONFIRMED 1 件以上、監査 SOLD 1 件以上、FuguLife/FuguFishing/FuguCombat ログエラーなし。finally でウィンドウ閉鎖・forceload 解除・アリーナ air 復旧・退出/disconnect。

---

## 3. 検証詳細

### 3.1 単体テスト

- `:fugu-life:test`: **452 tests / 53 classes / failures=0 / errors=0 / skipped=0**（Slice 3 の 441 件＋新規 11 件: `LifeOtherJobsPricingTest`・`LifeOtherJobsActivityTest`・`LifeAnglerListenerContractTest`・`FuguLifePluginConnectionProofTest` 更新を含む）。
- `:fugu-fishing:test`: **85 tests / 17 classes / failures=0 / errors=0 / skipped=0**（新規 `FishingSellBonusTest`・`FishingLifeBridgeTest`・`FishingGameplayServiceTest` 追加、`FishingDatabaseTest` v2 対応）。
- `:fugu-life:verifyLifeArtifacts`: `verdict: PASS failures=0`。

### 3.2 2-Bot ライブテスト（`b245b-life-slice4-fishing`・`slot-2`）

- 証跡: [live-test-run1.json](2026-12-19-B-245b-slice4-evidence/live-test-run1.json) / [live-test-run2.json](2026-12-19-B-245b-slice4-evidence/live-test-run2.json)（元ファイル `distribution/spikes/evidence/live-test/20261219-111525-slot-2-p30204-b245b-life-slice4-fishing.json` / `20261219-111819-slot-2-p34404-b245b-life-slice4-fishing.json`、gitignored）。
- 両 Run 共通: `pass=true`・**4/4 ステップ PASS**・`fuguOrViaErrorCount=0`・`newErrorCount=1`（`FuguProposalBridge` DEVELOPMENT secret 警告のみ）・server.properties/ops.json/FuguCore config バイト一致復元。所要 59.4 秒（Run1）/68.4 秒（Run2）。
- **Run1 実測**:
  - Step 1: `plugins ok (FuguFishing lifeSpi=true)`、`FuguLife` config `verification-fixture: false`、`Wave 2 Slice 4`＋`LifeSkillService` 起動ログ、life.db 7 職、fishing.db v2＋`fish_sell_audit`、ANGLER Lv1、audit total=0、fish_dex caughtSum=334。
  - Step 2: 実釣り cast=1（bite=y-drop、caughtItem=cod、水槽吹き出しなし）で `action=fish_species_common` job=2 count=1 ACTIVE `main_bps=10000 lv=1 canonical=true`、claims=`COIN_PAYOUT,JOB_XP`（当日 ANGLER 依頼なし）、`LIFE_PAY ... CONFIRMED gross=1200 net=1200 treasury=0`、ANGLER xp=18（+18）、runeReserved=0、fish_dex caughtSum 334→335、vanilla parents unchanged=0。castId の正準親 `fishing:cast:v1:1:36/<uuid>` 検証済み。
  - Step 3: 売却前 balance=16731.02、ANGLER Lv1（expectedBonusBps=500）、`/fish sell all` 応答「1匹の魚を合計 59 コインで売却しました」。監査 `0c04898b` SOLD/BULK bonusBps=500（Lv1）base=57 bonus=2 total=59 reservedMinor=5900 op=`e22bd4fe-158...`、dailySold[2026-12-19]=5900、balance 16731.02→16790.02（+59C）、fishItems 2→1（カスタム魚 1 匹＋同時配布バニラ魚 1 匹のうちカスタム魚のみ売却）。
  - Step 4: outbox rows=1（LIFE_PAY 1）全 CONFIRMED、全行 `treasury_minor=0`、LIFE_PAY CONFIRMED=1、fish_sell_audit SOLD=1、対象ログエラーなし。
- **Run2 実測**（Run1 後に `slot-2` をベースラインへ完全復元＋claim-proof クリーン化＋JAR 再ステージ後）:
  - Step 1: 同様に `lifeSpi=true`、Wave 2 Slice 4、7 職、fishing.db v2、ANGLER Lv1、audit total=0、fish_dex caughtSum=334。
  - Step 2: 実釣り cast=1（bite=y-drop、caughtItem=cod）で `fish_species_common` 12C/18XP、claims=COIN_PAYOUT,JOB_XP、LIFE_PAY CONFIRMED gross=1200 net=1200 treasury=0、ANGLER xp=18、runeReserved=0、fish_dex 334→335、vanilla parents unchanged=0（専用優先）。
  - Step 3: 売却前 balance=16731.02、期待BonusBps=500、`/fish sell all` 応答「1匹の魚を合計 86 コインで売却しました」。監査 `bc8feb60` SOLD/BULK bonusBps=500 base=82 bonus=4 total=86 reservedMinor=8600 op=`f9d63ad9-792...`、dailySold=8600、balance 16731.02→16817.02（+86C）、fishItems 2→1。
  - Step 4: outbox rows=1 全 CONFIRMED、`treasury_minor=0`、LIFE_PAY CONFIRMED=1、fish_sell_audit SOLD=1、対象ログエラーなし。
- **ライブ運用上の注意（環境要因）**:
  1. ベースライン `slot-2` には旧 `claim-proofs-anchor.json`/`claim-proofs.db`（既存 `restore-ledger.jsonl` 系）が残っているため、overlay の新規 `claim-proofs.external-ledger-path` と不整合になり初回試行が `fuguOrViaErrorCount=1`（claim-proof lineage partial）で失敗した。Slice 1/3 と同様、各 Run 前に `slot-2` をベースライン復元後、`plugins/FuguCore/claim-proofs-anchor.json`・`claim-proofs.db`（-wal/-shm）と専用外部台帳 `%LOCALAPPDATA%\fugu-verify\b245b-life-slice4-claim-ledger.jsonl` を削除して新規 lineage を初期化し、Run 後に外部台帳を削除した。最終復元でベースラインの claim-proofs ファイルを戻す。
  2. 初回 npm ci が C ドライブ空き容量 0（`ENOSPC`）で失敗し node_modules が部分破損したため、容量確保後に `distribution/live-test/node_modules` を削除して再 npm ci を実施（9 分）。検証スロットのバックアップは `D:\fugu-temp\` へ退避して実施した。
  3. 別レーンの予約・リースが `slot-2` に存在する時間帯を避け、事前予約（`fugu-coord reserve`）で空き枠を確保して実行した。

### 3.3 独立パトロール

- **初回 4 班（ember×3＋subq-savant×1）**:
  - A: **PASS**（P0=0/P1=0/P2=5）— 価格・registry・専用優先・ServicesManager 登録/解除は仕様通り。P2 は backfill RUNE 未還元（現行キー到達不能）、専用優先の予測述語、クローズ後クエリ、テスト空白等。
  - B: **PASS**（P0=0/P1=0/P2=3）— ボーナス式・キュー非同期・castId 伝播・監査記録は仕様通り。P2 は activeCasts 未 consume、DB 例外時 Lv1 フォールバックによる +5% 残存、テストギャップ。
  - C: **FAIL**（P0=0/P1=1/P2=5）— **P1**: `restoreBatch` が先頭例外で残りスロットの返却を放棄し得る（`ROLLBACK_FAILED` テストなし）。
  - D: **PASS**（P0=0/P1=0/P2=10）— 仕様・境界・クロスプラグイン整合は良好。P2-1 として asset-registry `expectedUserVersion=1` の配備ゲート不整合を指摘、ほかに getJobLevel fail-closed 逸脱、メインスレッド同期読み、activeCasts stale 等。
- **修正（P1＋主要 P2）**:
  1. `FishingGameplayService.restoreBatchOrMark` をスロット毎 try/catch 継続へ変更し、全件成功 `RESTORED`／1 件でも失敗 `ROLLBACK_FAILED`。単品/一括の `ROLLBACK_FAILED`・返却継続テスト追加（F1）。
  2. `LifeActivityService.getJobLevelOrZero` 新設＋外部プロバイダ `getJobLevel` 委譲で DB 失敗/クローズ時 0（内部既存 `getJobLevel` は Lv1 契約不変）。`FishingLifeBridge.sellBonusBps` は取得レベル `<=0` で 0 bps（L1）。
  3. `FishingListener.activeCasts` をターミナル状態で consume、hook UUID 優先へ統一（F1）。
  4. `asset-registry.json` `expectedUserVersion=2`、`test-b221a-backup-restore.mjs` v2 fixture/断言、`INFRASTRUCTURE-MASTER-PLAN.md` 更新（D1）。
  5. テスト追加: 非同期キュー遅延（実行前 events=0→実行後1件）、`deliverCaughtFish` 5引数→FakeLifeBridge 記録1回/4引数0回、クローズ後外部 `getJobLevel=0`、Lv0/負値=0。
- **再パトロール 4 班**:
  - A: **PASS**（P0=0/P1=0/P2=2）
  - B: **PASS**（P0=0/P1=0/P2=3）
  - C: **PASS**（P0=0/P1=0/P2=4）— 前回 P1 解消を確認。
  - D: **FAIL**（P0=0/P1=3/P2=8）— 既存回帰シナリオの追随不足を指摘: ①`b184-fishing.mjs` が `user_version=1` 固定、②`b245b-life-slice3.mjs` が起動ログ `Wave 2 Slice 3` 固定、③同 Step 3 が FuguFishing 有効環境でバニラ釣果のみ期待。→ 修正: `b184` を `uv < 2`＋`fish_sell_audit` 必須へ、`slice3` を `/FuguLife Wave 2 Slice \d+/` へ緩和し Step 3 を `fish_vanilla_catch`／`fish_species_*` の二経路検証（専用優先経路は Slice 4 期待値表）へ更新。両ファイル `node --check` PASS。D 追加 P2 は §4 に反映。
- **最終パトロール 4 班（コード＋ライブ証跡・Run1/Run2）**:
  - A: **PASS**（P0=0/P1=0/P2=2）— FuguLife 側の仕様・外部失敗時 0・ライブ証跡 2 Run の整合を確認。P2 は計画書/監査ログのクローズ作業（本記録で解消）と Step1 `lifeSpi=` 断言が false も許容する点（両 Run 実測 true、Step2 親記録を主証拠とする設計）。
  - B: **PASS**（P0=0/P1=0/P2=5）— ボーナス式・自己採捕限定・未接続/失敗時 0%・castId 伝播・監査・上限を確認。Run1/Run2 の監査算術（57+2=59 / 82+4=86、floor 計算、reserved/daily/balance 一致）を確認。P2 は FAILED 未使用、items_json slot、メインスレッド同期読み、部分スタック復元テスト不足、activeCasts 陳腐化（軽微）。
  - C: **PASS**（P0=0/P1=0/P2=5）— P1 修正の回帰なし、PREPARED→終端・COMMIT_UNKNOWN fail-closed・v1→v2 migration・asset-registry/b221a/INFRA 更新・ライブ Step3 断言を確認。P2 は FAILED 未使用、items_json slot、監査経路の LinkageError 捕捉漏れ、v1 migration fixture の既存行保持未検証、証跡 detail に items_json 検証の明示なし。
  - D（1 回目）: **PASS**（P0=0/P1=0/P2=23〔既存 16＋追記 7〕）— 仕様・ライブ証跡の真正性（原本 SHA-256 一致）・クロスプラグイン整合・保護対象を確認。追記 P2 はシナリオ finally 掃除範囲・SPI javadoc と失敗時 0 の乖離・`now=null` 時 NPE・overflow fallback の不一致・魚 lore の基本額表記・B-221 計画書の旧 v1 表記等。
  - D 差分再確認（シナリオ修正・docs 追記後）: **PASS**（P0=0/P1=0/P2=5〔新規のみ〕）— `b184-fishing.mjs` の `uv < 2`＋`fish_sell_audit` 必須が v2 と整合し売却上限断言も維持、`b245b-life-slice3.mjs` の起動ログ緩和・二経路検証（既存 species 親を baseline へ追加、新規親 1 件検出、vanilla 1200/18 または Slice 4 表、他キー FAIL）が構文・変数・分岐とも整合することを確認。`INFRASTRUCTURE-MASTER-PLAN.md` 追記と計画書/監査ログの実装確定表記も整合。新規 P2 は旧コメント表記と狭いフレーク可能性（§4）。

---

## 4. 残置 P2（非ブロッキング）

1. **`FAILED` 状態未使用**: `fish_sell_audit` CHECK は `FAILED` を許容するが書込経路はない。`PREPARED` 後の除去前 Runtime 例外は `PREPARED` 残留（計画書文言は「FAILED」だったため、監査ログ・計画書で `PREPARED` 残留を正本と明記）。事前の台帳不可・上限 0 等は監査行なしで danger 返却（単品の確定的失敗は除去後 RESTORED 行あり）。
2. **`items_json` に `slot` なし**: 実装は `fishId`（種 ID 兼任）・`jaName`・`catcherUuid`・`amount`・`sizeCm`・`minigameBonus`・`baseUnitCoins`・`bonusUnitCoins`・`unitSellCoins`・`selfCaught`。計画書の提案列から `slot`/明示 `speciesId` を省略（ユーザー確認の必須明細 species/size/catcher/minigame/基本額/加算率/加算額/合計は充足）。
3. **メインスレッド同期待ち**: `listInventoryFish`/`sellSlot`/`sellAll` は `LifeSkillService.getJobLevel` 経由で `engine.read().get()` を同期的に待つ。SPI 契約上やむを得ないが、ライタキュー混雑時はメインスレッド停止リスク。
4. **アクションキー対応表の二重定義**: `FishingLifeBridge.actionKeyFor` と `LifeFishingPricing` がレア度→キーを別々に保持（計画の `LifeFishingActionKeys` 共用クラスは未実装）。改名時は両方の更新が必要。
5. **AFK ガード非対称**: FuguFishing の `afk-streak-limit` は設定可変（既定 15）でカスタム釣果時のみ加算、FuguLife `LifeAnglerGuard` は固定 15 で宝/ゴミ等も加算。設定変更や縁ケースで専用優先スキップと FuguFishing AFK 停止のタイミングがずれる可能性（既定運用では同期）。
6. **専用優先は予測述語**: `LifeAnglerListener` は「FuguFishing 有効＋権限＋バニラ魚素材」でスキップするため、FuguFishing 側が実際には処理しない例外状況ではその投が無報酬になり得る（fail-open は例外時のみ）。
7. **`FishingListener` の `CAUGHT_ENTITY`/クリエイティブ早期 return/BROKEN 等**: activeCasts の stale が残り得るが、1 プレイヤー 1 件・次キャスト上書き・quit 除去・hook UUID 優先で実害は低い。
8. **`FishingLifeBridge.asyncRunner==null`**: テスト用コンストラクタで null を渡すと同期 `Runnable::run` にフォールバック（本番は Bukkit async scheduler 固定）。
9. **テストギャップ**: 内部 `getJobLevel` 例外時=1/null NPE/Lv>1 外部値の直接断言、一括部分スタック（`setSlot`）復元失敗ケース、`PREPARED` 挿入失敗・監査更新失敗経路、v1 移行 fixture の既存行保持、スクエア外監査更新の `LinkageError` 捕捉（catch は IOException|RuntimeException）など。
10. **`FishingEconomy` 既存挙動**: `rollbackDailySell` の IOException 握り潰し・失敗時 operationId 欠落（既存経路。二重支給にはならず、監査は RESTORED だが枠消費が残る場合あり）。
11. **`backfillExternalBranches` の RUNE 未還元**: 現行釣りキーは RUNE 枝なしで到達不能。将来 RUNE 枝付き外部キーを backfill する場合の考慮が必要。
12. **`getProfile` の失敗時 NOOP スナップショット**: 外部 `getJobLevel` は失敗時 0 だが `getProfile` は NOOP（Lv1）。現行 FuguFishing は `getJobLevel` のみ使用で影響なし。
13. **`verifyLifeArtifacts` 外の b221a テスト**: `test-b221a-backup-restore.mjs` は初回実行で fishing v2 断言を含むテスト [13] まで PASS 後に環境 `ENOSPC` で失敗、再実行は環境タイムアウト。`node --check` は PASS。
14. **ライブシナリオ運用前提・断言**: `slot-2` の `claim-proofs-anchor.json`/`claim-proofs.db` 削除と専用外部台帳削除を各 Run 前に実施し、run 間・最終でベースライン復元する（§3.2 注意）。Step1 の `lifeSpi=` 断言はマーカー存在必須で false も許容する設計（両 Run 実測 true、Step2 の親記録を主証拠とする）。証跡 detail 文字列には `items_json` の selfCaught/catcher 断言通過は明示されないが、シナリオ実装で assert 済みかつ `pass=true`。既存 `plugins/FuguFishing/fishing.db` は v1→v2 自動移行をライブで確認（v2 化後の旧 JAR ロールバックには DB 復元が必要）。
15. **実クライアント UI 検証**: 本スライスは UI/Companion クライアント側のコード変更なし（サーバー側の表示データ・単価計算のみ）のため、実クライアント OpenGL 検証・Visual QA は実施しない。`/fish` 画面の実機回帰はユーザー確認に委ねる。
16. **継続残置（Slice 1〜3 から）**: 他プラグイン SPI 接続（FuguCooking・FuguPotions・FuguCrafting・`/forge`・FuguBlocks・FuguMap・FuguVillagerBridge 等）、実スキル 14 技・パッシブ実作用、`TreasuryBoostSpi`、Jobs/RPG 切替、Wave 4 委託は未着手。
17. **外部 SPI `getJobLevel` の失敗時 0 と SPI javadoc**: インターフェース javadoc は 1..100 を記載するが、外部プロバイダは DB 失敗/クローズ時 0（意図的 fail-closed、現行消費者は FuguFishing のボーナス判定のみ）。他消費者が現れた場合は 0 の扱いを契約化する必要。
18. **`now=null` のパッケージ内テスト API**: `executeSellSlot`/`executeSellAll` は `FishingDatabase.dayKey(now)` のため `now=null` で NPE（本番呼出しは `Instant.now()` 固定、テストは非 null）。
19. **表示 overflow フォールバックの不一致**: `inventorySlotWithBonus` は桁あふれ時に基本額表示へフォールバックするが、売却側は拒否 warn。価格上限上有界で到達不能。
20. **魚アイテム lore の査定額**: 釣獲時点の基本額表示のまま（売却画面の実額とはボーナス分異なる。計画で任意対応とした範囲）。
21. **`LifeActivityService.getJobLevelOrZero` の割込み**: `InterruptedException` 捕捉時にスレッド割込みフラグを復元しない（`get()` 経由の例外を `Exception` 一括捕捉）。
22. **B-221 バッチ計画書の旧表記**: `docs/batches/B-221-IMPL-INFRA-FOUNDATION.md:106` に `user_version=1` が残る（履歴バッチ計画。現行運用の `INFRASTRUCTURE-MASTER-PLAN.md` は v2 へ更新済み）。
23. **既存回帰シナリオの修正は構文確認のみ**: `b184-fishing.mjs`（v2＋`fish_sell_audit` 必須）と `b245b-life-slice3.mjs`（起動ログ緩和＋専用優先二経路検証）は `node --check` PASS と最終 D 差分再確認 PASS まで確認。本スライスで両シナリオのライブ再実行は行っていない。シナリオ finally の掃除 fill は `ARENA_FILL.z1=50010` までで水槽南壁 `z=50011` を含まないが、外側のスロット完全復元が正本。
24. **既存回帰シナリオの旧表記・狭いフレーク**: `b184-fishing.mjs` 冒頭コメントに「schema v1」が残る。`b245b-life-slice3.mjs` の Step 3 見出し・冒頭コメントはバニラ限定の旧文言のまま。同 Step 3 の新規親 1 件検出は、RARE+ ミニゲームの遅延配送と次キャスト成功が重なると新規親 2 件で誤 FAIL し得る（狭いタイミング窓。スライス 4 の対象外）。
25. **計画書/監査ログのクローズ順序**: 計画書・監査ログの `CLOSED PASS` 化と最終 D 再確認結果の反映は `main` 統合後 docs コミットで実施（本項更新時点で最終 D 再確認 PASS・`slot-2` 復元完了）。

---

## 5. 検証環境の復元・保護対象

- **検証スロット**: `slot-2`（`C:\Users\12100f\AppData\Local\fugu-verify\slot-2`、Paper 26.2 / port 1124 / RCON 25576）。`slot-1`・本番は未使用。
- **バックアップ/復元**: 使用直前の `slot-2` を一時的に `D:\fugu-temp\b245b-slice4-slot2-backup-20261219` へ robocopy `/MIR /COPY:DAT`＋SHA-256 マニフェスト（3,562 ファイル）を保存（C ドライブ空き容量逼迫のため D へ退避）。Run 間は完全復元＋claim-proof クリーン化＋JAR 再ステージ。最終復元は予約枠 `res-94a0d2389937`（lease `lease-a9c40fc0025a`）で実施し、**3,562 ファイル全件 SHA-256 一致（ok=3562 / diff=0 / missing=0 / extra=0）**を確認。一時バックアップ・マニフェスト・専用外部台帳 `%LOCALAPPDATA%\fugu-verify\b245b-life-slice4-claim-ledger.jsonl` を削除し、lease 解放・`slot-2` FREE を確認。`D:\fugu-temp` には他レーンの既存 7 項目が残るため未接触。
- **一時変更（検証スロットのみ）**: `FuguLife.jar`・`FuguFishing.jar`（Slice 4 ビルド）＋互換 `FuguCombat`/`FuguEnchantBridge`/`FuguRpg`、`FuguCore/config.yml` overlay 適用（ハーネスがバイト一致復元）、`plugins/FuguLife/config.yml` 自動生成、`life.db`/`fishing.db`（v1→v2 含む）等の検証データ、`claim-proofs-anchor.json`/`claim-proofs.db` 削除＋専用外部台帳、すべて最終復元で解消。
- **保護対象**: 本番 `26.2 - コピー`、`pins.json`、本番 Gateway/playit、本番プレイヤーデータ、凍結 3 文書、秘密情報、人 OP 名への接触なし。検証ボットは `fugubot1`/`fugubot2` のみ、`slot-1` 未使用。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは未編集（`main` 統合後に `main` 側で更新）。

---

## 6. コミット・統合

- 最終パトロール（最終コード・ライブ証跡）4 班 PASS（P0=0 / P1=0）。
- 作業ブランチ `feat/b245b-life-slice4-fishing`: `48a07edf feat(B-245b): Fugu Life Wave 2 Slice 4 — FuguFishing SPI 接続（67種報酬・専用優先・鮮魚目利き売却ボーナス・売却監査）`。
- `main` 統合: `358e096f merge(B-245b): Fugu Life Wave 2 Slice 4 — FuguFishing SPI 接続（67種報酬・専用優先・鮮魚目利き売却ボーナス・売却監査）`（統合時の `main` 先端 `d6558d8a`、競合なし。main に他レーンの未コミット docs 5 件が残っていたが未接触のまま統合）。
- `main` 側 docs 更新: `docs/STATUS.md`「いまここ」・`docs/NEXT-CONTEXT.md` §1 先頭へ Slice 4 完了・検証結果を追記し、本書 §6 を更新（本 docs コミット）。
- 検証スロット `slot-2` は復元済み（3,562 ファイル SHA-256 一致）、lease 解放済み、一時バックアップ・マニフェスト・専用外部台帳削除済み。本番・`pins.json` 等の保護対象は未接触。
