# B-245 v6 再提出マニフェスト｜SHA-256 証明・V5-RECHECK 全指摘対照台帳・独立承認履歴

- **作成日**: 2026-12-13 21:16 JST
- **申請対象**: **`B-245a-sandbox`（単体・隔離基盤）のみ**（sandbox として認め得るのはローカル合成 fixture・模擬状態・純計算のみ。実支給・実台帳・国庫・未承認の有料切替・ワンド実描画/実施工・実修理・既存提供者/ワールド/イベント/実通信への接続・サーバーロード・`ServicesManager` 実登録・実クライアント・検証/本番サーバー投入はすべて本申請の対象外・OFF 固定）
- **承認状態**: **`設計審査待ち・未承認・未着手`**（最終監査官の設計承認およびユーザーの着工許可がそれぞれ記録されるまで一切の実装・ビルド・配備・環境操作を行わない）
- **実装係（承認後着手）**: `opencode/muse-ember-1.1-free#max`（Muse Ember 1.1-max・`AGENTS.md` 既定モデルと一致・ファイル非重複並列・自己検証禁止）
- **証跡分離注記**: 本マニフェストの SHA-256 表および Golden 記載長・SHA-256 検算一致は **提出ファイルの同一性および静的設計整合のみ** を確認するものであり、設計 PASS・着工許可・単体試験実測合格・順不同/遅着/ページ全体/版競合/同意技競合の実測合格・モデル動作実測・安全性合格を示さない。単体試験・既存 Gradle は未実行。旧 v3 原マニフェスト（`04BBFC54E3B3FD277264611E4B65CD788B00C33D6E44F11F656331200E34B753`）・旧 v4 原マニフェスト（`165C4111D4E01EEE7472BECF56812C800EEB94CC755EE24066CD1281F349AFE3`）・旧 v5 原マニフェスト（`ECA367098DF41F76D3AB657D77D23187F209993474770E8FFA9C86F854A3F4DD`）・旧 v2.1 事前ログ（`A5DDEF121CB7401F8F60BFDC11659EA64EB4E51E93436E27BEACC7B78080AF06`）の本文・ハッシュ・承認欄はすべて未改変のまま保持し、本 v6 へ転用しない。
- **識別組（タイトル・機能名・レーン・作業木・基線で識別し、番号単体で混同しない）**:
  - **タイトル / 機能名**: `Fugu Life Reborn (FuguLife)`（※別作業木の `wt-b243-legacy-plugins/docs/audits/2026-12-13-B-243-master-ingredient-decisions.md:3,47–48,68` に記載の別企画［旧仮番 `B-245` → `TBD-AuctionPet` 改番済］とは無関係）
  - **レーン ID**: `ses-b245-life-jobs-revival`
  - **ブランチ / Worktree**: `feat/b245-life-jobs-revival` / `wt-b245-life-jobs-revival`
  - **基線コミット（作業枝 `HEAD`）**: `93a73b92fb8fdd0573c3d21da6fd56737925d423`（2026-12-13 21:00 JST 提出スナップショット時点で `main` と一致確認済、`B-228a`・`B-235`・`B-246`・`B-247` 統合後。Core・Jobs・Enchant・Gradle 設定に差分なし、`settings.gradle.kts:21–72` 現行 50 モジュール → 新設 2 モジュール追加想定で 52。提出資料ファイルは未追跡［SHA-256 固定］。並列他レーン統合により提出後に `main` が前進した場合は着工直前・統合直前に再同期・差分確認）

---

## 1. 提出ファイル＆実測 SHA-256 ハッシュ（`Get-FileHash -Algorithm SHA256`）

| 役割 | パス（worktree 相対 / 参照元） | SHA-256（実測） |
|---|---|---|
| **正本計画書 v6（審査主対象）** | `docs/batches/B-245-FUGU-LIFE-REBORN.md` | `D8A23F2DF402F9BD84BBD1BE541F7A6ACB5F0B543BED8DD7DD0DED9D19A674E3` |
| **背景設計書（v6 同期・非正本）** | `docs/design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md` | `D612A81AD8A6962E83DA165D94D185AF49D811A6D1618C4FF1FCD107D92D5E51` |
| **経緯参考（旧 v2.1 事前ログ・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-plan-preaudit.md` | `A5DDEF121CB7401F8F60BFDC11659EA64EB4E51E93436E27BEACC7B78080AF06` |
| **経緯参考（旧 v3 原マニフェスト・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-v3-resubmit-manifest.md` | `04BBFC54E3B3FD277264611E4B65CD788B00C33D6E44F11F656331200E34B753` |
| **経緯参考（旧 v4 原マニフェスト・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-v4-resubmit-manifest.md` | `165C4111D4E01EEE7472BECF56812C800EEB94CC755EE24066CD1281F349AFE3` |
| **経緯参考（旧 v5 原マニフェスト・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-v5-resubmit-manifest.md` | `ECA367098DF41F76D3AB657D77D23187F209993474770E8FFA9C86F854A3F4DD` |
| **参照元・最終監査官 V5-RECHECK（正本）** | `C:/Users/12100f/Desktop/監査/B-245-FUGU-LIFE-REBORN-V5-RECHECK.md` | `3943ADEA528A6CA283C9308A65B4E51FB2A64607EF27E9F0821BA61BEA03FBAA` |
| **参照元・最終監査官 V5-RECHECK（マニフェスト）** | `C:/Users/12100f/Desktop/監査/2026-12-13-B-245-v5-resubmit-manifest-V5-RECHECK.md` | `C4FCBAFBABE7EE7CF86D32A7B1F95CE176FCCCD6FA37C4DD14950FBB259D96AE` |

> ※本 v6 マニフェスト自身の SHA-256 は自己参照欄を設けず、提出メッセージにて独立記録する。

---

## 2. 監査指摘対照台帳（非合算規約：下記 5 表の件数を互いに足し合わせない）

> **件数集計の非合算規約**: ① V5-RECHECK 指摘 7 件（sandbox P1 4 件［S1/S2/S5/S6］＋P2 3 件［S3 追補/S4 追補/P2-2］）およびマニフェスト追記証拠 6 項目、② V4-RECHECK 追跡 7 件、③ V3-RECHECK 追跡 8 群、④ A3 追加 6 行、⑤ 旧台帳 17 件（旧 P0 3 件は後続票留保・旧 P2-01 は S6 承認まで未閉鎖）は相互に別台帳であり、件数を通算・合算しない。各表で「閉鎖済み（最終監査官確認済）」「v6 反映・審査待ち（未閉鎖）」「後続票留保」を明確に区別する。

### 2.1 V5-RECHECK 指摘 7 件（sandbox P1 4 件＋P2 3 件）およびマニフェスト追記証拠の v6 反映対照

| ID | V5 判定種別 | 状態 | 正本 v6 反映箇所 | v6 反映内容（審査待ち・未実測） |
|---|---|---|---|---|
| **S1** | P1 残 | v6 反映・審査待ち | §4.2「S1 初回 Gradle 起動前からの完全隔離契約＆3 主体権限分離＆必須回帰セット」, §5.1, §6.3 | Wrapper 不使用で **事前展開済み Gradle 9.5.1 直起動（`--offline --no-daemon -I <SANDBOX_INPUTS_RO>/sandbox-cache.init.gradle.kts` 固定、`beforeSettings` 契約明記）** の 1 方式に固定。`SANDBOX_INPUTS_RO` 全 6 点（`modules-2/files-2.1`・`metadata-2.107`・`resources-2.1`、現行 50→52 モジュール設定フェーズ依存［プラグインマーカー `net.fabricmc.fabric-loom:net.fabricmc.fabric-loom.gradle.plugin:1.17.19` 記述子のみと本体 `net.fabricmc:fabric-loom:1.17.19` JAR/記述子を分離、`fabric-loader`/`fabric-api`/`concentus` 含む］、sandbox 実行対象＋全推移モジュール依存［`jackson-databind:2.19.2`・`slf4j-api:2.0.17` 含む］、**`com.mojang:minecraft:26.2` 実体＋Loom 合成済み JAR 群を含む `<SANDBOX_INPUTS_RO>/fabric-loom-cache` の起動前シード配置**、`FUGU_ARTIFACTS_DIR` 固定 2 JAR［`VaultUnlocked-2.20.2.jar`/`PlaceholderAPI-2.12.3.jar`］`toRealPath()` 検証、RO キャッシュ無効化警告 0 件）を起動前検証し、不足時は最初の Gradle すら未実行停止（`ABORTED_PREFLIGHT`）。**3 主体権限分離＆OS 強制境界と環境変数の厳格分離**（主体 A：`SANDBOX_RUN_ROOT` のみ R/W［自己再読可］・作業木/`SANDBOX_INPUTS_RO` は RO・`C:/gradle-home-fugu` 読取/書込とも禁止・非ループバック外部通信 OS 全遮断＆Gradle↔Worker 内部 TCP IPC のみ限定ループバック、主体 B：NTFS ACL＋Job Object＋Firewall/WFP の全子孫継承監査［UAC 事前確認準拠］を `<SANDBOX_AUDIT_ROOT>` へ証拠化、主体 C：終了後に `git --no-optional-locks status --short`＋worktree 背後 `.git` RO 読取のみで新規 `docs/audits/YYYY-MM-DD-B-245-*.md` 作成）。27/30 回帰セットはクラス集合＋各 `tests>0, failures=0, errors=0, skipped=0`・総実行件数・外側 I/O 違反 0 を比較。**1 点でも違反・失敗時は即停止し `FAIL / 未達` 固定（コンパイル縮退 PASS や無断繰延を全面禁止）**。 |
| **S2** | P1 残 | v6 反映・審査待ち | §3.1, §3.2.4, §6.1(3), §6.2, §6.3 | SQLite `ATTACH` 非原子制約を踏まえ、sandbox 模擬正本（`entry_kind`［`PAYOUT`/`PAID_SWITCH_SINK`］・`expires_at_ms`・`proof_state`［`ISSUED`/`CONSUMED`/`REJECTED_QUARANTINED`］完備の `mock_fence_registry`・`mock_ledger_entries`・`mock_absent_proofs`［`UNIQUE(business_id, fenced_epoch)`・`UNIQUE(business_id, terminated_attempt_no)`］、発行主体 `MockLedgerAuthority`、`PAID_SWITCH_SINK` の `tax_policy_version="NONE"` 統一）と Life 側表を **同一使い捨て SQLite ファイル（`LifeSingleWriterSqliteEngine`）** へ配置。起動時 `IN_FLIGHT → UNKNOWN_PENDING` 正規化、`CoreLocalState.ACTIVE` 前提の手順 A・手順 B（対称拒否＋`PAID_SWITCH_SINK` 期限/業務日・`!CLOCK_REGRESSION_BLOCKED`・高水位線再検証）・手順 C（ステップ 1 遅着確定競合→無更新中止＆`FOUND_COMMITTED` 照合移行、ステップ 2 `active_attempt_no = A` CAS 影響 0 行→残留 `OPEN` フェンスも `QUARANTINED_FENCED` 封鎖しつつ隔離、ステップ 3 `proof_state='ISSUED', consumed=0` 仮挿入→ステップ 4 ② 6 項目照合［不一致時は `REJECTED_QUARANTINED/consumed=0`＋`QUARANTINED_FENCED`＋`UNPROVABLE_QUARANTINED` 同取引確定］→ステップ 5 通過後のみ `CONSUMED/consumed=1` 更新＋次試行 `dispatched_at=NULL` 初期化/未課金確定取消）を **単一 SQLite 取引** で原子結合。`FOUND_COMMITTED` は 3 通り種別排他（`PAID_SWITCH_SINK` / `PAYOUT(net>0)` / `PAYOUT(net==0)`）＋6 項目照合（旧名 `profile_version` 廃止・支給 `origin_state_version` と有料切替 `main_jobs_version` 分離）。一時照会不能（`UNKNOWN_PENDING`）と確定欠損/矛盾（`UNPROVABLE_QUARANTINED`）を分離。**2 種の取消**：①未送信取消（`CoreLocalState.ACTIVE`・採用済み世代一致・`!CLOCK_REGRESSION_BLOCKED` 下 5 条件同時確認＋`CANCELLED_NEVER_DISPATCHED` センチネル挿入）、②全試行未課金確定取消（`IN_FLIGHT` 後は `dispatched_at=null` 非証明・手順 C 確定時のみ `CANCELLED_PROVEN_UNCHARGED`）。模擬 11 ケースへ拡充。 |
| **S3 追補** | P2（旧 S3 解消＋追補） | v6 反映・審査待ち | §3.1, §3.2.1, §3.9, §6.1(4), §6.2 | 既存 `SingleWriterSqliteEngine.java:118–142` の `ROLLBACK` 例外握り潰しと乖離しないよう `fugu-life` 専用 **`LifeSingleWriterSqliteEngine`**（`commitAttempted`/`committed`/`rollbackConfirmed` 厳密追跡・`ROLLBACK` 非握り潰し・**`(commitAttempted && !committed)` / `(!rollbackConfirmed)` 時の即時 `POISONED` 遮断→汚染 JDBC 接続強制 `close()` →新規再オープン＋§3.9(1) コネクション単位必須 PRAGMA 再適用＋WAL リカバリ＋`PRAGMA integrity_check` 完了後再開**）を採用。**①時刻逆行（旧日戻り・再起動跨ぎ）**：永続高水位線 `life_clock_state(max_accepted_at_ms, max_day_key)` で逆行検知時は全 10 受理書込（`backfill_reserved_branches`・`ASSIGN_SKILL`/`TOGGLE_SETTING` 含む）および手順 A/C/`CANCEL_NEVER_DISPATCHED` を `CLOCK_REGRESSION_BLOCKED` で全差分 `0` 停止（読取照会・ローカル正規化・既 `FOUND_COMMITTED` 不足反映のみ許可、高水位線以上復帰で自動再開；逆行中未生成プレイヤーへは不完全 `STATE_PAGE` 非送信・`ACTION_RESULT(REJECTED, CLOCK_REGRESSION_BLOCKED)` 応答）、無料枠は **`life_free_switch_usage(player_uuid, day_key)` 主キー一意制約（`PROFILE_HEADER.freeSwitchUsedToday` 導出元）＋逆行停止の二重防壁**。**②`COMMIT` 成否不明（`LOCAL_COMMIT_OUTCOME_UNKNOWN`）**：`life_request_journal` を複合主キー **`PRIMARY KEY (player_uuid, request_id)`**（他プレイヤー DoS 衝突封鎖）・**4 名前空間完全非交差（`c2s:<FLK1.requestId>` / `qgen:<dayKey>` / `act:<sourceId>:<operationId>` / `backfill:<sourceId>:<canonicalParentId>:<sortedMissingBranchesCsv>`、`sourceId` は `:` 禁止、3 枠目完走予約は `quest_claim` 1 行内包）** へ固定し、**最優先冪等照合は C2S 状態変更系 ③〜⑨ および `qgen:` へ限定**、S4 活動系 ①⑩ のジャーナルは `LOCAL_COMMIT_OUTCOME_UNKNOWN` 耐久判別専用として通常呼出・再送正本を §3.4(1) へ分離。境界試験 8 系統。 |
| **S4 追補** | P2（旧 S4 解消＋追補） | v6 反映・審査待ち | §3.4(1), §6.4 | `fugu-life` 内部の 1 対多発行元カタログ（`RegisteredSourceRegistry`、`sourceId` は `^[a-z][a-z0-9_-]{1,23}$`［`:` 禁止］、`BackfillRequest.sourceId` も検証）と構造化型 **`CanonicalParentId(domain, entityKind, components)`**・**長さプレフィックス付き単射正準表現（最大 326 ASCII 文字）** を採用。初回 `recordActivity` で不適格枝混入を全差分 0 拒否しつつ、初回親受理取引で **凍結適格枝 `frozenEligibleBranches` および全適格枝の算定出力を確定凍結（`QUEST_PROGRESS` は単一スカラー廃止・`List<QuestProgressReservation(dayKey, slot, templateId, delta)>` で枠/依頼束縛、`carryRem`/`xpCarryRem`/60 秒窓を 1 回原子進行し遅延補完による繰越破壊を防止）**・`RESERVED_UNFINISHED` vs `PENDING_NOT_APPLIED` を厳格分離。活動系の通常呼出・再送・異発行元照合の唯一正本として、既存親 `recordActivity` 再送は既存隔離保全→矛盾隔離→凍結 `frozenEligibleBranches` 参照の不適格拒否→全枝既済→混在→0 枝既済 `REJECTED` の 6 段階優先順、`backfillReservedBranches` も事前検証後に **①既存隔離保全→②`(playerId, expectedEvidenceDigest)` 矛盾隔離（他者 `resultId` 非漏洩）→③未予約枝拒否→④全枝既済（全枝同 `sourceId`=`DUPLICATE` / 1 枝でも異=`DUPLICATE_CROSS_SOURCE`）→⑤混在→⑥全枝未済確定（`reserved_payout_minor==0` は `zero_payout_skipped:...`、`QUEST_PROGRESS` は同一 `(dayKey, slot, templateId)` が `ACTIVE`＆`dayKey` 一致のみ反映［進捗増各枠 `quest_slot_version+1`・1 枠以上反映で `state_version+1`・到達時 `COMPLETED`・`quest_applied:`/`quest_skipped:`］・他は非破壊スキップ）** の番号付き厳格優先順を固定。受理ポート戻り値を **`ActivityRecordResult`** へ統一、補完キーは `backfill:<sourceId>:...`（CSV `RewardBranch.name()` ASCII 昇順＆非適用時非消費）。 |
| **S5** | P1 残 | v6 反映・審査待ち | §3.6.1–3.6.5, §6.4 | **ワイヤ仕様（§3.6.1–3.6.2）と受信状態機械契約（§3.6.3）を明確分離**。全 9 `FLK1` `msgType` の版照合（`0x03 CAST_SKILL` 含む・`resolvedSkillId = jobId*2+skillOrdinal`・`!hasTargetPlayer && hasConsent` 拒否・`FLF1 0x03` 自己同意拒否・`lv<25` `slot1SkillOrd==0`＆`lv>=25` 異枠スワップ・`FLK1 0x01` 順序不問 vs S2C 昇順・XP 値域厳格化・`QUEST_CLAIM`/`QUEST_REROLL` の最優先ジャーナル→`STALE_STATE_VERSION`→`STALE_QUEST_DEF_VERSION`→`STALE_QUEST_SLOT_VERSION` 優先順）を一意化。**`FLF1` `LifeStatePageAssembler`** は初期/切替 `-1L` センチネル（`stateVersion=0` 受理）・**`resyncMinStateVersion` 下限（新 `sessionGen` `ACTION_RESULT` での `msg.latestVersion` 設定および同一 `sessionGen` 進行中組立時の無条件先行更新により、同版再同期デッドロック防止と全経路の遅着旧版誤復帰封鎖を両立）**・バッファ破棄時 `-1L` リセット・生フレーム 256 KiB 上限・`checkTimeout(nowMonoMs)`・`QUEST_LIST` `dayKey`/`questDefVersion` 整合・`0x02`/`0x03` 世代分岐を確定。**`FLH1` `LifeHudSyncState`** は新 `sessionGen` `HUD_DELTA` で旧 HUD 即消去＆旧 `sessionGen` 遅着復活遮断・`HUD_SNAPSHOT` `(0,0)` 拒否・`baseSeq < Long.MAX_VALUE`・`APPEND_FLOATS` FIFO 8 件保持を確定。**`FLV1` `LifeVfxSyncState`** は送信側セッション共通単調 `vfxSeq`・SESSION 切替時両 watermark `0` リセット・TTL 失効非リセット・`worldId` 不一致/0 件処理を確定。Golden 正常 8 本独立 1B 復号・再符号化一致（54/76/505/35/65/42/42/71 B）。同意は `(casterUuid, beneficiaryUuid, jobId, slot)` スコープ＆**単一未終端同意不変条件＋入口期限清算 `reconcileExpired`（`CAST_SKILL`/`expireDue` 入口で期限切れを原子終端化し永久デッドロック根絶、期限内重複発行のみ `CONSENT_ALREADY_ACTIVE_OR_PENDING` 拒否）** のもと、**`effectBindingEpoch`**＋`consentGen`＋正準 `membershipSnapshotHash`＋sandbox 定義済み **`eligibilityEpoch`/`protectionEpoch`**＋`evolved` へ 10 条件束縛し、**`APPROVED → EXPIRED`/`COMPLETED_EXPIRED`/`CONSUMED` 含む全終端遷移での `effectBindingEpoch + 1` 統一**・全トリガ原子終端（撤回ロックアウト根絶）・**`CONSENT_RESPONSE` 共通 4 段階評価順（①`consentId` 照会→②送信主体権限→③レコード属性一致→④対象レコード限定期限清算＆`APPROVE`/`DENY`/`REVOKE` 全状態網羅表）**・遅着 `REVOKE` の新同意非干渉を固定。書込・実通信は未接続。 |
| **S6** | P1 残 | v6 反映・審査待ち | §3.2.2, §3.2.3, §3.6.2(`QUEST_LIST`), §6.1(6) | 親レコード `life_daily_quest_sets(player_uuid, day_key)`（職範囲・テーブルレベル昇順 CHECK・`reroll_used`/`rerolled_slot`/`reroll_used_at_ms` 相互 CHECK ＆子テーブル FK 付き）へ `quest_def_version`・**初回メイン職スロット `(initial_main_job_0, initial_main_job_1)`**・`bonus_target_job` を永続凍結（初回生成時に `state_version + 1`・`life_clock_state`・`life_request_journal`［`qgen:<dayKey>`］も同取引記録）。日内メイン切替・再起動後も元候補制約を維持し、凍結カタログ不在時は新版フォールバック厳禁で `QUEST_CATALOG_VERSION_UNAVAILABLE` 非破壊拒否。`QUEST_CLAIM`/`QUEST_REROLL` 双方で最優先ジャーナル→`STALE_STATE_VERSION`→`STALE_QUEST_DEF_VERSION`→`STALE_QUEST_SLOT_VERSION` の固定順検証。共通権 `reroll_used: 0 → 1` を単一取引 CAS 確定。Golden fixture（seed 2 本・draw SHA 4 本）は独立再計算一致、モデルの動作は未実測。 |
| **P2-2** | P2 残 | v6 反映・審査待ち | §3.8(1)–(3), §4.2, §5.1, §6.3 | `fugu-core-api` 固定必須 **21 クラス**（5 SPI 本体＋全契約必須ネスト 16 種）および `fugu-life-core` 固定必須 **10 中核クラス** を曖昧語「等」なしで完全ハードコード列挙（動的抽出のみの自己循環禁止）。新設 2 モジュール（`fugu-life-core`/`fugu-life`）は `tasks.jar { outputs.cacheIf { true } }` ＆ **Gradle 9.5.1 単一引数 API 準拠の個別 3 呼出 `evaluationDependsOn(...)`** を明示設定。`:fugu-life:verifyLifeArtifacts`（`upToDateWhen{false}`＋`cacheIf{false}`）で **3 段階実バイト完全照合**（段階 A 入力内部重複 0・必須欠落 0、段階 B 展開前重複 0［`fugu-core-plugin` 外部ランタイム JAR 4 件由来 `META-INF/**`/`module-info.class` 除外明記］・唯一由来確定、段階 C 出力 JAR 全ファイル多重度 1・実バイト `Arrays.equals`/SHA-256 100% 一致）を実施。Run 3 合否基準を一意固定：**新設 2 JAR は両方 `FROM-CACHE` 必須（未復元は `FAIL / 未達`）**、既存無変更 2 JAR は実測 `EXECUTED` と「`FROM-CACHE` 未実証（Gradle 9.5.1 `Jar` `@DisableCachingByDefault`＋既存無変更制約）」を個別明記＆他タスクラベル置換禁止で PASS 許容。 |

> **V5 マニフェスト監査「追記する証拠（M40 / M41–42 / M43–45 / M68 / M46 / M108 以降）」の反映確認**:
> - `M40`: 専用実行根 `SANDBOX_RUN_ROOT` 内の自己再読許可（主体 A R/W）・外側監視（主体 B）・終了後証跡転記（主体 C）の 3 主体境界、および回帰失敗時の `FAIL/未達` 固定を本表 S1・正本 §4.2/§5.1 へ反映。
> - `M41–42`: 論理時刻 `accepted_at`・同一 SQLite 単一取引模擬正本＆発行主体 `MockLedgerAuthority`・一時照会障害 vs 確定証拠欠損・不明 `COMMIT` 耐久事実照合、および **未送信取消（初回 `PENDING_SEND`・過去試行 0・送信権未取得）** vs **全試行未課金確定取消（`IN_FLIGHT` 後は `dispatched_at=null` 非証明・単一取引フェンス＋`AbsentProof`）** の区別を本表 S2/S3・正本 §3.1/§3.2.1/§3.2.4 へ反映。
> - `M43–45`: Golden 正常 8 本の記載長（54 / 76 / 505 / 35 / 65 / 42 / 42 / 71 B）および依頼 seed 2 本・draw SHA 4 本の静的計算一致を確認済みだが、**繰返し・遅着・ページ全体組立・受理版・同意技競合時の仕様動作や単体実測合格まで確認したことにはしない** 旨を冒頭証跡分離注記・§2.1・§2.4・正本 §3.6.4/§6.1(6) へ明記。
> - `M68`: §2.4 A3-4 の参照先へ **`§3.2.3・§6.1(6)`** を追加し、**モデルの動作は未実測** である旨を明記。
> - `M46`: 3 種 Gradle 結果ラベルを 4 JAR 個別分離し、入力/展開前/出力 JAR の必須 `.class` を実バイトで 3 段階照合する規約を本表 P2-2・正本 §3.8(3) へ反映。
> - `M108 以降`: 提出原本（旧 v2.1/v3/v4/v5）の凍結・未改変保持を維持し、本 v6 を新規作成＆ハッシュ新規計測、§4 で 4 段階を独立欄へ分離記録。

### 2.2 V4-RECHECK 7 件の追跡状況（V5-RECHECK 判定結果に基づく）

| 旧 ID | V5-RECHECK 判定 | 今回 v6 での扱い |
|---|---|---|
| **S1** | 部分対応（P1 残） | v6 反映・審査待ち（§2.1 参照） |
| **S2** | 部分対応（P1 残） | v6 反映・審査待ち（§2.1 参照） |
| **S3** | **旧要件解消**（P2 追補あり） | 旧要件閉鎖済 / V5 P2 追補（時刻逆行・不明 `COMMIT`）を v6 反映・審査待ち（§2.1 参照） |
| **S5** | 部分対応（P1 残） | v6 反映・審査待ち（§2.1 参照） |
| **S6** | 部分対応（P1 残） | v6 反映・審査待ち（§2.1 参照） |
| **S4** | **旧要件解消**（P2 追補あり） | 旧要件閉鎖済 / V5 P2 追補（長さ付き正準親 ID・`ActivityRecordResult` 統一・未予約枝拒否・交差補完封鎖）を v6 反映・審査待ち（§2.1 参照） |
| **P2-2** | 部分対応（P2 残） | v6 反映・審査待ち（§2.1 参照） |

### 2.3 V3-RECHECK 8 群の追跡状況

| 旧 ID | V4/V5 判定 | 今回 v6 での扱い |
|---|---|---|
| **S1** | P1 残 | v6 反映・審査待ち（§2.1 参照） |
| **S2** | P1 残 | v6 反映・審査待ち（§2.1 参照） |
| **S3** | V5 旧要件解消＋P2 追補 | V5 追補を v6 反映・審査待ち（§2.1 参照） |
| **S4** | V4/V5 旧要件解消＋P2 追補 | V5 追補を v6 反映・審査待ち（§2.1 参照） |
| **S5** | P1 残 | v6 反映・審査待ち（§2.1 参照） |
| **S6** | P1 残 | v6 反映・審査待ち（§2.1 参照） |
| **P2-1** | **解消（V4 閉鎖済）** | 閉鎖維持（出所・ゴースト範囲・提出 SHA・独立 4 段階承認履歴・過去マニフェスト未改変保持） |
| **P2-2** | P2 残 | v6 反映・審査待ち（§2.1 参照） |

### 2.4 A3 追加 6 行の v6 反映確認

| # | A3 論点 | 正本 v6 反映箇所 | 扱い（sandbox / 後続） |
|---|---|---|---|
| A3-1 | `B-245a-sandbox` 分離・段階審査順・S1 初回起動前隔離/3 主体分離・`B-243A`/`B-242e` 調整 | 冒頭, §0.1, §4.1–4.2, §5.1, §6.0 | sandbox 範囲・許可差分/既存不変・S1 起動前隔離＆必須回帰未達固定を反映（審査待ち・未実測） |
| A3-2 | 02:00 跨ぎ期限判定・旧日完走予約・S2 単一取引フェンス＆2 種取消・S3 論理時刻/時刻逆行/不明 `COMMIT` | §3.1, §3.2.1, §3.2.3, §3.2.4, §6.1(4), §6.2 | S2/S3 を v6 反映・審査待ち（未実測）、有料 SINK は別審査まで OFF |
| A3-3 | `CoreLocalState.ACTIVE`/`MAINTENANCE` 独立・手取 0 6 項目一致・世代非依存ブースト・税日固定 | §3.2.4, §3.4(3), §6.1(3), §6.2, §6.3 | S2 照合・手取 0 6 項目照合を v6 反映（未実測）、実支給/ブーストは別審査まで OFF |
| A3-4 | ワンド/鍛造/修理/釣りの実作用 OFF＋S4 正準親 ID/交差補完・S5 4 チャネルワイヤ＆受信状態機械＆同意 10 条件・S6 抽選再現＆初回メイン束縛＆1 日 1 回共通権 | **§3.2.3**, §3.3, §3.4(1), §3.5, §3.6, §3.7, **§6.1(6)**, §6.4 | S4〜S6 を v6 反映・審査待ち（**全モデルの動作は未実測**）、実作用・実描画・実施工・実修理は全件 OFF |
| A3-5 | 委託エスクローの明細受領・分割履行・`holdOperationId` 終端・未定義加工開始禁止 | §3.11, §4.6, §5.3 | Wave 4 独立審査まで完全 OFF（本票で解禁しない） |
| A3-6 | 検証専用構成固定・親利用権一本化・未復旧永続印・復元予行・症例/証跡突合 | §4.5, §4.6, §5.2–5.3, §6.5 | sandbox 対象外（サーバー投入なし）、初回投入前に別票審査 |

### 2.5 旧台帳 17 件（P0 3 件・P1 11 件・P2 3 件）の対応・保留状況

| ID | 概要 | 正本 v6 該当箇所 | 状態 | 残課題・解禁条件（Wave 2〜4 は別票閉鎖条件） | 担当 |
|---|---|---|---|---|---|
| **P0-01** | 日次所得・通貨・国庫予定の単一取引原子確定 | §0.2, §3.2.4, §6.2 | 後続票留保（実支給 OFF） | 別承認の Core 拡張で単一取引（または別ファイル間永続リレー照合）＋業務 ID 読取照会を実証 | Core 拡張別審査 |
| **P0-02** | 建築ワンドの純粋保護照会・副作用抑止・保存則 | §0.2, §3.5, §6.4 | 後続票留保（実描画/施工/修理 OFF） | 純粋保護照会 SPI・既存リスナー抑止・保存則証明（sandbox はゴースト枠純計算のみ） | 保護 SPI 別審査 |
| **P0-03** | Wave 4 安全委託工房の物品永続受領・決済分離 | §0.2, §3.11, §4.6 | 後続票留保（委託 OFF） | 未定義加工開始禁止・永続受領/分割残数・各資金脚・症例 ID/復元ハッシュ第三者照合 | Wave 4 独立審査 |
| **P1-01** | メイン切替（無料一意テーブル＋条件付 SINK 有料切替） | §3.1, §3.6, §6.2 | sandbox 審査待ち / 有料 OFF | 条件付 SINK 別承認まで有料切替 OFF（模擬通過は有効化根拠にしない） | Core 拡張別審査 |
| **P1-02** | `FuguJobsBridge` `Jobs` softdepend 化・旧支給分離 | §3.7 | 後続票留保（既存不変） | Wave 2 で共存/不在/切戻し実測 | Wave 2 |
| **P1-03** | `BulkMiningGuard` 全入口共通親上限・一致解放 | §3.4(2), §4.3, §6.4 | 後続票留保（実作用 OFF） | Wave 2 で全入口同一実 JVM 統一まで一括実作用 OFF | Wave 2 |
| **P1-04** | `CombatModeQuerySpi` 全登録 OR・提供者欠落合成拒否 | §3.4(4), §3.6.5, §6.4 | 後続票留保（実配線 OFF） | Wave 2 で Combat/RPG/Raid 実提供者＋許可世界 UUID 実証 | Wave 2 |
| **P1-05** | 鍛造表示純粋読取＋整数補間＋永続試行 ID 相関 | §3.3, §6.1(5), §6.4 | 後続票留保（`NOOP` 維持） | Wave 2 で永続試行契約合意＆OK 再生差異解消まで既存 `NOOP` 維持 | Wave 2 |
| **P1-06** | 活動 ID＋長さ付き正準親 ID/報酬枝重複排除・交差補完封鎖 | §3.4(1), §6.4 | V5 旧要件解消 / V5 P2 追補 v6 反映・実接続は Wave 2 | Wave 2 で Fishing/Cooking/作物実経路と親 ID 相関実証 | sandbox → Wave 2 |
| **P1-07** | `TreasuryBoostSpi` `(basePayoutId, playerId)` 世代非依存 | §3.4(3) | 後続票留保（ブースト OFF） | Wave 2 で `TreasuryService`/`TreasuryStateStore` 改修＆最終枠検証 | Wave 2 |
| **P1-08** | `LifePlacedBlockTracker` 満杯時由来不明・かまど/醸造ロット | §3.10 | 後続票留保（イベント未登録） | Wave 2 で Chunk PDC・炉/醸造イベント実接続 | Wave 2 |
| **P1-09** | `LifeDatabase` PRAGMA・初踏破一括確定・非同期終了 | §3.9, §6.2 | sandbox 審査待ち / 実サーバーは Wave 2 | Wave 2 で実サーバー共存・起動時照合実証 | sandbox → Wave 2 |
| **P1-10** | Companion 4 チャネルワイヤ＆受信状態機械・同意 10 条件 | §3.6, §6.4 | S5 v6 反映・審査待ち / 実通信・描画は Wave 3 | Wave 3 で B-235/236/237/240/241/246 所有契約統合後に別票実証 | sandbox → Wave 3 |
| **P1-11** | 検証環境排他・専用構成・親利用権・未復旧印 | §4.5, §5.2, §6.5 | 後続票留保（サーバー投入禁止） | 初回サーバー投入前に専用票で別承認 | Wave 2 投入前別票 |
| **P2-01** | XP・減衰・数量×単価・レベル跨ぎ・抽選再現＆初回メイン束縛＆1日1回共通権・鍛造補間 | §3.1–3.3, §6.1 | **未閉鎖（S6 v6 反映・審査待ち）** | S6 最終監査承認＋単体検証 PASS で閉鎖（本番未合意値は Wave 2 前合意） | sandbox |
| **P2-02** | Wave 3 HUD 設定移行・キー/戻る所有者固定・同時発火禁止 | §3.7, §4.4, §5.3 | 後続票留保（Wave 3 待機） | B-235/236/237/240/241/246 所有契約統合後に別票確認 | Wave 3 |
| **P2-03** | 基線・別企画参照訂正・地図共有分離・調理器具除外 | 冒頭, §3.7, §4.1 | sandbox 反映済 / 実接続は Wave 2 | 着工直前/統合前の基線＆稼働レーン（`ses-b242e-map-chat-dist`・`ses-b238-navigation-wave-c` 含む）再確認、Wave 2 実接続検証 | sandbox → Wave 2 |

---

## 3. 作業木・稼働レーン提出前スナップショット（2026-12-13 21:00 JST 確認）

> ※本節の稼働レーン・所有者記録は **提出前スナップショット**（最終監査官による独立スクリプト再実行ではない）であり、着工直前および `main` 統合直前に必ず `git --no-optional-locks rev-parse main HEAD`・`git --no-optional-locks status --short`・`fugu-coord.ps1 status` を再確認する。

- 作業枝 `feat/b245-life-jobs-revival` `HEAD`: **`93a73b92fb8fdd0573c3d21da6fd56737925d423`**（2026-12-13 21:00 JST スナップショット時点で `main` と一致確認済、`B-228a`・`B-235`・`B-246`・`B-247` 統合後。Core・Jobs・Enchant・Gradle 設定に差分なし、`settings.gradle.kts` 現行 50 モジュール・`fugu-core-plugin/src/test/java` 現行 30 クラス変わらず。提出後に並列他レーン統合で `main` が前進した場合は着工直前・統合直前に再同期・差分確認）。
- 作業木状態: 既存追跡ファイル変更 **`0` 件**。提出資料 7 ファイル（`B-245-FUGU-LIFE-REBORN.md`, `B-245-LIFE-JOBS-REVIVAL-DESIGN.md`, `2026-12-13-B-245-plan-preaudit.md`, `2026-12-13-B-245-v3-resubmit-manifest.md`, `2026-12-13-B-245-v4-resubmit-manifest.md`, `2026-12-13-B-245-v5-resubmit-manifest.md`, 本ファイル）は **未追跡ファイル（SHA-256 固定）**。
- `settings.gradle.kts` 実稼働競合レーン: **0 件**（`ses-b243-legacy-plugins` は現在 `[docs]` のみ。Wave 2 統合前に `B-243A` と修理・保護・`fugu-core-api` 所有範囲を固定する）。
- **`fugu-core-api` 稼働レーン観測（要着工前・統合前非重複確認）**: `ses-b242e-map-chat-dist`（`feat/b242e-map-chat-dist`, `modules=[fugu-core-api, fugu-discord-hub, fugu-map, fugu-map-gateway, distribution]`）および **`ses-b238-navigation-wave-c`**（`feat/b238-navigation-wave-c`, `modules=[fugu-core-api, fugu-villager-bridge, fugu-lounge, fugu-fishing, fugu-market, fugu-potions, fugu-cooking, fugu-combat, fugu-minion-bridge, fugu-companion-client, fugu-companion-fabric, distribution]`）の 2 レーンが稼働中（STALE の `ses-b215` 除く）。`B-245a-sandbox` は `fugu-core-api` 既存ファイルを変更せず新規 5 SPI ファイル（`dev.fugu.api.skill.*` / `dev.fugu.api.economy.TreasuryBoostSpi` / `dev.fugu.api.combat.*`）および新規テストのみ追加だが、着工直前・統合直前に両レーンとパッケージ/ファイル非重複を必ず確認し、重複があればユーザー確認・調整してから進める。
- `fugu-life-core`・`fugu-life` 実稼働競合レーン: **0 件**。
- 社内事前整合パトロール（非承認根拠・提出前セルフチェック）: 実施後に本ファイルへ追記せず、提出報告へ別記する（本ファイルの SHA-256 確定後は無改変保持）。

---

## 4. 独立記録・承認履歴欄（4 段階を分離記録・過去版からの転用禁止）

### 4.1 段階 1：設計判定（最終監査官）
- [ ] 正本 v6（SHA-256 上記一致）・背景設計書 v6 同期版・本 v6 マニフェストに矛盾がないこと
- [ ] V5-RECHECK の P1 4 件（S1/S2/S5/S6）・P2 3 件（S3 追補/S4 追補/P2-2）およびマニフェスト追記証拠 6 項目が漏れなく閉じており、`B-245a-sandbox` の初回起動前隔離・3 主体権限分離・必須回帰未達固定・禁止操作が妥当であること
- **設計判定**: `未記入（承認 / 差戻し）` / **監査者**: `最終監査官（未記入）` / **日時**: `未記入`

### 4.2 段階 2：ユーザーによる着工許可（設計判定とは別記録）
- **着工許可**: `未記入（許可 / 保留）` / **許可者**: `ユーザー（未記入）` / **日時**: `未記入`

### 4.3 段階 3：単体実装後の独立パトロール結果（別ファイルへ記録）
- **Patrol A / Patrol B 結果**: `未実施（実装未着手）` / **証跡パス**: `未作成`

### 4.4 段階 4：実サーバー試験および後続 Wave 承認（本票対象外・別票）
- **Wave 2〜4 / Core 拡張 / 保護 SPI / 検証環境排他 / 委託独立審査**: `すべて本票対象外（別票で個別承認）`
