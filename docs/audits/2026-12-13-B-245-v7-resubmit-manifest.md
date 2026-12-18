# B-245 v7 再提出マニフェスト｜SHA-256 証明・V6-RECHECK 全指摘対照台帳・凍結不変＆独立判定票規約

- **作成日**: 2026-12-13 22:55 JST
- **申請対象**: **`B-245a-sandbox`（単体・隔離基盤）のみ**（sandbox として認め得るのはローカル合成 fixture・模擬状態・純計算のみ。実支給・実台帳・国庫・未承認の有料切替・ワンド実描画/実施工・実修理・既存提供者/ワールド/イベント/実通信への接続・サーバーロード・`ServicesManager` 実登録・実クライアント・検証/本番サーバー投入はすべて本申請の対象外・OFF 固定）
- **提出時点ステータス（凍結記録）**: **`設計審査提出・未承認・未着手`**（本提出書類一式は SHA-256 確定後 **永久不変［凍結］** とする。設計承認・ユーザー着工許可・隔離環境準備の OS/VM/権限変更事前承認・実装後証跡は本ファイルへ一切追記せず、時点および対象 SHA-256 を明示紐付けした別判定票へ記録する）
- **実装係＆独立パトロール編成（承認後適用・最新 `main` `1189582b` `AGENTS.md` 既定と完全一致）**:
  - **実装係**: `meta/muse-ember-1.1#max`（Muse Ember 1.1-max・最新 `main` `1189582b` `AGENTS.md` 既定・ファイル非重複 3 担当並列・自己検証禁止）
  - **独立パトロール**: **`meta/muse-ember-1.1#max` × 並列 3 班**（Patrol A / Patrol B / Patrol C・最新 `main` `1189582b` `AGENTS.md` 既定・実装担当セッションと完全分離・モジュール/責務分割・変更ファイルと関連節限定）
- **証跡分離注記（起動前 vs 実行後・静的検算 vs 実測）**:
  - 本マニフェストの SHA-256 表、Golden 正常 9 本のバイト長（**54 / 76 / 505 / 35 / 97 / 65 / 42 / 42 / 71 B**）、および依頼固定入力のシード 2 本・4 抽選ダイジェスト・剰余 `(0, 2, 1, 1)` は **提出資料の同一性および固定値の静的機械検算のみ** を示すものであり、設計 PASS・着工許可・実コーデック・セッション切替/遅着・同意動作・SQLite 取引・Gradle 実行・JAR 実バイト・隔離安全性・製品動作の合格を一切示さない。
  - 起動前に証明できるのは固定入力目録（SHA-256・`toRealPath()`）と隔離制約（一時 VM 優先または同等 OS 強制境界）の事前適用・事前承認のみ。RO キャッシュ警告 0・27/30 回帰 PASS・JAR 個別結果ラベル・`:fugu-life:verifyLifeArtifacts` 実バイト照合はすべて実行後の証拠であり、ビルド成功や別タスクの結果で代用しない。
  - テスト・Gradle・設定変更・`fugu-coord.ps1` 書込・サーバー操作は未実施。旧 5 原本（v2.1 事前ログ・v3・v4・v5・v6 原マニフェスト）の本文・ハッシュ・承認欄はすべて未改変のまま保持し、本 v7 へ転用しない。
- **識別組（タイトル・機能名・レーン・作業木・基線で識別し、番号単体で混同しない）**:
  - **タイトル / 機能名**: `Fugu Life Reborn (FuguLife)`（※別作業木の `wt-b243-legacy-plugins/docs/audits/2026-12-13-B-243-master-ingredient-decisions.md:3,47–48,68` に記載の別企画［旧仮番 `B-245` → `TBD-AuctionPet` 改番済］とは無関係）
  - **レーン ID**: `ses-b245-life-jobs-revival`
  - **ブランチ / Worktree**: `feat/b245-life-jobs-revival` / `wt-b245-life-jobs-revival`
  - **基線コミット（作業枝 `HEAD`）**: `1189582bf0ce51ac61e553fb93e7179ac866f7d5`（2026-12-13 22:42 JST 提出スナップショット時点で `main` と完全一致確認済、`B-228a`・`B-235`・`B-242e`・`B-246`・`B-247`・`AGENTS.md` 既定モデル更新統合後。Core・Jobs・Enchant・Gradle 設定に差分なし、`settings.gradle.kts:21–72` 現行 50 モジュール → 新設 2 モジュール追加想定で 52、`fugu-core-api/src/test/java` 現行 12 クラス、`fugu-core-plugin/src/test/java` 現行 30 クラス。既存追跡ファイル変更 `0` 件、提出資料ファイルは未追跡［SHA-256 固定・不変凍結］。再提出・着工・統合の各時点で対象コミットと各モジュール所有を再確認する）

---

## 1. 提出ファイル＆実測 SHA-256 ハッシュ（`Get-FileHash -Algorithm SHA256`）

| 役割 | パス（worktree 相対 / 参照元） | SHA-256（実測） |
|---|---|---|
| **正本計画書 v7（審査主対象・凍結）** | `docs/batches/B-245-FUGU-LIFE-REBORN.md` | `6D18273F29914E7550EBFF1275A4763F71D7A4A19F135DBB7DB239226F03ED52` |
| **背景設計書（v7 同期・非正本・凍結）** | `docs/design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md` | `7FB67A5B9DAA20A3B52713B603CE113FA4B15A221F821667C1075A19A1D08A75` |
| **経緯参考（旧 v2.1 事前ログ・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-plan-preaudit.md` | `A5DDEF121CB7401F8F60BFDC11659EA64EB4E51E93436E27BEACC7B78080AF06` |
| **経緯参考（旧 v3 原マニフェスト・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-v3-resubmit-manifest.md` | `04BBFC54E3B3FD277264611E4B65CD788B00C33D6E44F11F656331200E34B753` |
| **経緯参考（旧 v4 原マニフェスト・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-v4-resubmit-manifest.md` | `165C4111D4E01EEE7472BECF56812C800EEB94CC755EE24066CD1281F349AFE3` |
| **経緯参考（旧 v5 原マニフェスト・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-v5-resubmit-manifest.md` | `ECA367098DF41F76D3AB657D77D23187F209993474770E8FFA9C86F854A3F4DD` |
| **経緯参考（旧 v6 原マニフェスト・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-v6-resubmit-manifest.md` | `0258CA0D50879B5E5C33930FD1AD648207870FAF2D9753DA1DEE23D2DE0FA630` |
| **参照元・最終監査官 V6-RECHECK（正本）** | `C:/Users/12100f/Desktop/監査/B-245-FUGU-LIFE-REBORN-V6-RECHECK.md` | `CAF58631E76B6A6491E671BE6F1276F1754457254587C24CCABE308A3B64FB44` |
| **参照元・最終監査官 V6-RECHECK（マニフェスト）** | `C:/Users/12100f/Desktop/監査/2026-12-13-B-245-v6-resubmit-manifest-V6-RECHECK.md` | `6F8D00234507B60845C920FF8C6E575DC1F1842D905D0F0744EB3DCD66ECC470` |

> ※本 v7 マニフェスト自身の SHA-256 は自己参照欄を設けず、提出メッセージにて独立記録する。

---

## 2. 監査指摘対照台帳（非合算規約：下記 6 表の件数を互いに足し合わせない）

> **件数集計の非合算規約**: ① V6-RECHECK 指摘 9 件（P1 7 件・P2 2 件＋追補詳細）、② V5-RECHECK 追跡 7 件（V6 判定：旧指摘範囲で解消 3・部分対応 4）、③ V4-RECHECK 追跡 7 件、④ V3-RECHECK 追跡 8 群、⑤ A3 追加 6 行、⑥ 旧台帳 17 件（旧 P0 3 件は後続票留保・旧 P2-01 は S6 承認まで未閉鎖）は相互に別台帳であり、件数を通算・合算しない。

### 2.1 V6-RECHECK 指摘（P1 7 件・P2 2 件＋追補）の v7 反映対照

| 項目 | 対象領域 | 状態 | 正本 v7 反映箇所 | v7 反映内容（審査待ち・未実測） |
|---|---|---|---|---|
| **V6-1｜S1 初回起動前隔離** | P1 | v7 反映・審査待ち | §4.2「S1」1–2, §5.1, §6.3 | **本機から分離した一時 VM（Windows Sandbox / 仮想スイッチ未接続 Hyper-V 等・NIC 無効・ホスト非接続・RO マウント・ホスト側バッキングディレクトリからの終了後収集）を第 1 優先**とし、VM 不可時のみ同等の外側強制分離を許容（2026-12-13 21:35 JST ユーザー方針確認済）。**隔離準備の権限・OS/VM 変更は本設計判定や着工許可で一括承認せず実行前に独立事前承認**。「TCP 両端が同一プロセスツリー内」単独条件を廃止し、①外側到達不能の起動前証明、②**`①GradleLauncher ↔ single-use GradleDaemon`（`--no-daemon` でも起動し得る別 JVM）および `②single-use GradleDaemon（または GradleLauncher）↔ GradleWorkerMain` の Gradle ブートストラップ内部エフェメラル TCP IPC のみ**をプロセス役割＆コマンドライン別に一意固定（Worker 独自 `ServerSocket`・Worker 間通信・非 Daemon 接続は即違反）、③新設コードの **`java.net.*` / `java.net.http.*` / `java.nio.channels.*` ネットワーク系 API** 静的 `0` 件の 3 層で用途を固定。launcher/single-use daemon/worker 全子孫を初命令（0 命令目）から隔離・監視下へ置き（代替構成は `CREATE_SUSPENDED`→割当→`ResumeThread`）、**監視断・証跡欠損・子残留時は無条件 `FAIL / 未達` 固定**。**全子孫終了の独立確認とホスト側主体 B による不変証跡収集完了まで隔離を絶対解除しない**。起動前証拠（入力目録・隔離制約・事前承認）と実行後証拠（警告 0・27/30 PASS・JAR ラベル・外側監査 0）の境界を明記。 |
| **V6-2｜S1/P2-2 ケース別 `runId`・不変証跡・`plugin.yml` 由来** | P1 / P2 追補 | v7 反映・審査待ち | §3.8(3), §4.2「S1」2–3, §5.1, §6.3 | **単体回帰 suite（`runId = suite-<id>`、専用実行根 `<SANDBOX_RUN_BASE>/suite-<id>/`、テスト XML 非消去）** と **JAR 3 段階（`jar-run1-<id>` / `jar-run2-<id>` / `jar-run3-<id>`、別実行根 `<SANDBOX_RUN_BASE>/jar-series-<seriesId>/`）** を完全分離し、段階間の維持／消去境界を固定（Run 3 は Run 2 収集＆`run-ledger.json` 確定完了後のみ、**主体 B が Run 3 起動前準備として** `jar-series/build/` 配下だけ削除；主体 A による削除禁止）。各回完了直後に親（主体 A）と別の収集主体（主体 B 証跡コレクタ）が **主体 A から読取・書込・削除不可な不変証跡アーカイブ `<SANDBOX_EVIDENCE_ARCHIVE>/<runId>/`** へテスト XML・stdout/stderr・`verify-life-artifacts.txt`・JAR ハッシュ・外側監査ログを即時保存＆SHA-256 固定し、追記専用 **RUN 台帳 `run-ledger.json`** へ記録（テスト XML 保存前の出力削除を全面禁止）。集計主体 C は対象 `HEAD`・入力ハッシュ・全 4 `runId` が一致する `run-ledger.json` のみで判定。**`:fugu-life:verifyLifeArtifacts` 実行証拠による JAR 復元ラベル代用を禁止**。固定必須 21 SPI（`<SpiBase>` 5 SPI パス明示定義）・11 中核クラス（`LifeConsentClientState.class` 追加）・両モジュールの **処理済み resource 出力（`processResources` 展開後 `plugin.yml`）**・および **`dev/fugu/contracts/**/*.class` の `:fugu-contracts:jar` との件数・相対パス・多重度 `1`・実バイト 100% 一致** を段階 A/B/C で実バイト照合。 |
| **V6-3｜S2 期限経過の不可逆化・隔離 3 分岐・時計逆行時手順 B 停止** | P1 | v7 反映・審査待ち | §3.1, §3.2.1, §3.2.4, §6.2, §6.3 | ①模擬有料見積の期限・業務日超過を単なる拒否で終わらせず、**不可逆状態（時計正常時の未送信手順 A 観測で `life_pending_switches.status = 'EXPIRED_PENDING_CANCEL'`＋`expired_observed_at_ms`、送信後手順 B 観測で `mock_fence_registry.state = 'EXPIRED_NO_NEW_CHARGE'`＋`expired_observed_at_ms`）を単一取引で永続化** し、新規受理 0 件のまま時計逆行しても再課金 0 を保証（全 17 テーブル完全 DDL［業務キー 16 表の明示 `NOT NULL PRIMARY KEY`・`life_audit_log.audit_id` サロゲート例外明記・UUID/hex/日付/CSV/種別状態複合 CHECK・DB vs アプリ層検証分界・統一 `row` 写像表・手順 A 全 17 列明示 INSERT］＋単調 3 トリガ［`BEFORE UPDATE`/`BEFORE DELETE`/`BEFORE INSERT`］＋`PRAGMA recursive_triggers=ON`＋`INSERT OR REPLACE` 禁止完備、未定義列 `attempt_id` なし）。②**時計逆行時は手順 A（失効マーク含む）・手順 B（新規模擬支給 `PAYOUT`・`PAID_SWITCH_SINK` 双方）・手順 C・未送信取消を全面停止** し、正本 §3.2.1 と完全統一の 4 許容操作（**①確定済み読取照会［S4 ステップ 0/① 含む］、②ローカル `IN_FLIGHT → UNKNOWN_PENDING` 正規化、③既確定 `FOUND_COMMITTED`［① 6 項目全一致］の不足ローカル完了反映のみ、④確定矛盾・破損のローカル隔離確定のみ［S2 分岐 2＋S6 読取復旧/事前検査；S4 活動/補完はステップ 0.5/①.5 時計逆行ゲート先行で新規親隔離書込を繰延；時計・版・外部状態非変更］**；`CoreLocalState.MAINTENANCE` 下も①〜④の 4 ローカル操作［手順 A/B/C・未送信取消禁止］で全節統一）のみ許可。③**S2 隔離を厳格 3 分岐へ分離**（分岐 1a/1b・分岐 2・分岐 3）。確定隔離 `COMMIT` と予期せぬ I/O 失敗 `ROLLBACK`/`OUTCOME_UNKNOWN` を分離。模擬 12 ケースへ拡充。 |
| **V6-4｜S3 排他的 4 状態 `TxOutcome` ＆失敗境界別耐久事実照合** | P1 | v7 反映・審査待ち | §3.2.1, §3.9, §6.1(4), §6.2 | `LifeSingleWriterSqliteEngine` を排他的 4 状態 **`TxOutcome { NOT_STARTED, COMMITTED, ROLLED_BACK, OUTCOME_UNKNOWN }`** へ改め（`BEGIN IMMEDIATE` 失敗は `NOT_STARTED`、待機タイムアウト③は呼出側暫定分類 `OUTCOME_UNKNOWN` ＆内部 `CompletableFuture<TxOutcome>` 最終分類を継続監視し、正常終結時は非 `POISONED` のまま B1〜B5 組照合へ進行）、**正常 `COMMITTED` 時に未実行の rollback が確認できないことをエラー・`POISONED` にしない**。最終分類 `OUTCOME_UNKNOWN` 時のみ `POISONED` 強制クローズし、必ず厳格 3 順序 **①新接続＋必須 PRAGMA（`foreign_keys=ON`・`recursive_triggers=ON`・`synchronous=FULL`・`busy_timeout=5000`・`journal_mode=WAL` 確認）＋WAL＋`integrity_check=ok` → ②失敗境界 5 境界（B1〜B5；B2/B4 は正規化・`EXPIRED_PENDING_CANCEL`/取消組、B5 は未正規化 `IN_FLIGHT`＋③後再照合＆`MAINTENANCE` 下許可まで網羅）×3 分類マトリクスで関連全表の耐久事実組照合 → ③`IN_FLIGHT→UNKNOWN_PENDING` 起動正規化** を実行する（②より前に③へ進めない）。`life_clock_state WITHOUT ROWID`＋単調 3 トリガ（`INSERT OR REPLACE` 禁止＆`recursive_triggers=ON/OFF` 双方での逆行 `REPLACE` 拒否）および `life_request_journal` 11 種操作（同意応答/発動含む）を完備。 |
| **V6-5｜S4 活動/補完ポートの未知結果型分離** | P1 / P2 | v7 反映・審査待ち | §3.4(1), §6.4 | `LifeSkillService` の `ActivityRecordStatus` へ **`PENDING_OUTCOME_UNKNOWN`**（一時的な結果不明：`LOCAL_COMMIT_OUTCOME_UNKNOWN` / `TEMPORARY_QUERY_UNAVAILABLE`）および **`TEMPORARILY_BLOCKED`**（取引前一時停止：`CLOCK_REGRESSION_BLOCKED` / `CORE_MAINTENANCE_BLOCKED`）を追加、`BranchState` へ `PENDING_OUTCOME_UNKNOWN` を追加、`BranchOutcome.resultId` nullability（`COMPLETED` のみ非空・他 6 状態 `null`）と `ActivityRecordResult.reasonCode` の閉集合 19 種・入口純検証/Step 0/Step 1 の非漏洩戻り値＆`MAINTENANCE` 免除範囲（既存親 Step 1〜5・`backfill` Step ①〜⑤免除）・Step ⑥ `QUEST_SET_QUARANTINED` 時の親状態不変（`parent_status='ACTIVE'` 維持・全枝 `RESERVED_UNFINISHED`）・活動帰属 3 テーブル完全 DDL（FK で未予約枝確定を DB 層封鎖）・S4 隔離語彙統一（`QUARANTINED_CONFLICT` / `UNKNOWN_QUARANTINED` のみ、`REQUEST_ID_CONFLICT` 禁止）を確定。**未知の結果を確定 `REJECTED`・自動再送許可・確定矛盾隔離へ一切変換せず**、失敗境界 B1 の耐久事実組照合へ分離。 |
| **V6-6｜S5 世代非混在・再同期下限維持・不明世界閉鎖・Golden 2a-2 整合** | P1 / P2 追補 | v7 反映・審査待ち | §3.6.3, §3.6.4, §6.4 | ①`LifeStatePageAssembler`・`LifeHudSyncState`・`LifeVfxSyncState`・`LifeConsentClientState` すべてで **現世代未確定・不明世界（`activeWorldId == null`）・セッション/世界変更時は表示を閉鎖（入力拒否ロック・旧画面/HUD/VFX/同意非復活）**。②`LifeStatePageAssembler` は `observedLatestStateVersion` を導入し、**世界変更後も観測済み版があれば `RESYNC_REQUIRED` へ強制遷移し全状態共通下限＋採用直前最終下限ガードで旧版すり抜けを 0 とし**、新セッション先頭フレーム即時組立・継続断片フォールスルー・`checkTimeout` 同一失敗式・サーバー側 5 契機 Liveness を明示。③`LifeHudSyncState` は欠番差分 `requiredSnapshotMinSeq` 非取下げ、**`LifeVfxSyncState` は `VFX_CLEAR` 非 `worldId` 処理＆`VFX_CLEAR(ALL)` 両種別独立評価・独立更新**、`LifeConsentClientState` は表示マップ `activeByBindingKey` と世界跨ぎ単調トゥームストーン `tombstoneByBindingKey` を分離。④Golden 2a-1/2a-2（76B/505B）を **業務到達可能整合例（`stateVersion=3`, `freeSwitchUsed=true`, `skillAssignVer(MINER, BLACKSMITH)=1`, `slot0.questSlotVersion=1`［`3/10` 進捗増分整合］）** へ改訂実計算し、構文検算と業務到達可能例を明示区別。 |
| **V6-7｜S5 術者向け `FLF1 0x04 CONSENT_STATUS` 新設・同意冪等 vs 重複・隔離 `LifeClock`** | P1 | v7 反映・審査待ち | §3.6.2, §3.6.3(5), §3.6.4, §3.6.5, §6.4 | ①ユーザー事前確認済みの案に従い **術者専用型付き通知 `FLF1 0x04 CONSENT_STATUS`（Golden 2c 97B 新規実計算）** を新設し、術者 `CAST_SKILL` 必須パラメータ `(consentId, consentGen, expectedEffectBindingEpoch)` の唯一の正規供給経路を確立（受益者のみ `APPROVE`/`DENY` 可能を維持）。②新設 **`LifeConsentClientState`** で表示マップと世界跨ぎ単調トゥームストーンを分離し、セッション/世界変更閉鎖・世界変更後の旧世界 `c1` 遅着ブロック・`consentGen` 逆行拒否・二回目再提示後の旧 `0x03`/`0x04` 遅着非干渉・補助的ローカル UI 期限閉鎖を保証。③`CONSENT_RESPONSE` 評価順⓪で **エンベロープ除外正準指紋の一致再送のみ元結果無変更返却・同 ID 内容差は `REQUEST_ID_CONFLICT`・別 `requestId` 重複承認は状態表判定** を固定し、直後の **評価順⓪.5 および `CAST_SKILL` 最入口へ時計逆行ゲート（状態不変・一時遮断の非ジャーナル化）** を配置。④全期限判定は隔離 `LifeClock` 固定 fixture＋`effectiveNow = max(now, max_accepted_at_ms)` のみ使用。 |
| **V6-8｜S6 SQLite 3 値論理 CHECK 封鎖＆読取復旧「事前ゲート＋5 条件検証」** | P1 | v7 反映・審査待ち | §3.1, §3.2.3, §3.4(1), §3.6.3, §6.4 | ①`life_daily_quest_sets` 複合 CHECK へ明示的な **`rerolled_slot IS NOT NULL`・`typeof`/UUID/日付厳格 CHECK・`quarantined` 列** を追加し、**全 17 テーブル完全 DDL（業務キー 16 表の全単一/複合主キー明示 `NOT NULL`・`life_audit_log.audit_id` サロゲート例外明記・UUID/hex/日付/CSV/種別状態複合 CHECK）＋単調 3 トリガ（`PRAGMA recursive_triggers=ON` 必須＆`INSERT OR REPLACE` 禁止）** について正本から DDL をそのまま抽出した Python `sqlite3 :memory:`（`PRAGMA foreign_keys=ON`・`recursive_triggers=0/1` 双方）で全件検証を完了（実在閏年暦日検証はアプリ層 `LocalDate.parse` 分担と明記）。②子テーブル `life_daily_quests` へ不変列 **`initial_template_id`** を明記し、読取復旧・`0x05 QUEST_CLAIM`/`0x06 QUEST_REROLL` 入口（固定評価順：**`⓪ journal 冪等 → ⓪.5 事前ゲート＋5 条件検証［時計逆行中でも許可④隔離可］ → ⓪.8 時計逆行ゲート → 締切日＆三重照合`**）・および S4 時計正常時 `QUEST_PROGRESS`/`backfill` 入口で **【事前ゲート】`quarantined == 1` 即遮断＋5 条件検証（①子 3 枠＆カタログ適合・②`bonus_target_job` 導出一致・③`life_request_journal` `qgen:`/`quest_reroll` 凍結 JSON アンカー照合・④`reroll_used=0` 全 3 枠不変・⑤`reroll_used=1` ちょうど 1 枠変更＆他 2 枠不変）** を厳格実行、**不整合行は自動修復・再実行せず `life_daily_quest_sets.quarantined = 1` へ機械隔離（`CORRUPT_QUEST_SET_QUARANTINED`）**。候補不足・旧カタログ不在時は進捗・権利不消費を維持。 |
| **V6-9｜共有モジュール事前調整＆凍結提出物/独立判定票分離** | P1 / P2 | v7 反映・審査待ち | 冒頭, §4.1, §4.2(3), §5.1, §6.0, M §3–§4 | ①`AGENTS.md L69` に従い `fugu-core-api` 重複レーン（21:30 JST 確認時は稼働 2 レーン、22:42 JST 再実測時は `ses-b242e-map-chat-dist` が `1189582b` 統合完了につき稼働 1 レーン `ses-b238-navigation-wave-c`＋STALE 1 レーン）を確認のうえ **2026-12-13 21:35 JST 当該会話にてユーザー事前調整（新規 5 SPI＋テスト限定並行所有・着工前 `lane-register`・`merge` リース順次統合）を実施** し、手順・許可主体を正本 §4.1 と本マニフェスト §3 で完全統一。②本 v7 提出物（正本・背景設計書・本マニフェスト）から書換用チェック欄・承認記入欄を排し、**SHA-256 確定後不変凍結＋時点・対象 SHA-256 紐付けの独立判定票へ完全分離**。 |

### 2.2 V5-RECHECK 7 件の追跡状況（V6-RECHECK 判定結果に基づく・別表非合算）

| 旧 V5 ID | V6-RECHECK 判定 | 今回 v7 での扱い |
|---|---|---|
| **S1** | 部分対応 | OS/一時 VM 境界・監視停止順・一意内部経路・実行単位証跡を v7 反映・審査待ち（§2.1 V6-1/V6-2 参照） |
| **S2** | 部分対応 | 不可逆期限・隔離 3 分岐・時計逆行時手順 B 停止・`OUTCOME_UNKNOWN` 組照合を v7 反映・審査待ち（§2.1 V6-3 参照） |
| **S3 追補** | 部分対応 | 排他 4 状態 `TxOutcome`・失敗境界 5 境界照合・S4 一時不明型を v7 反映・審査待ち（§2.1 V6-4/V6-5 参照） |
| **S4 追補** | **旧指摘の範囲で解消** | 旧範囲閉鎖済 / S3 中断時の一時不明型 `PENDING_OUTCOME_UNKNOWN` を追加反映・審査待ち（§2.1 V6-5 参照） |
| **S5** | 部分対応 | 観測済み最新版下限・HUD 欠番下限・不明世界閉鎖・術者 `FLF1 0x04 CONSENT_STATUS`・同意冪等を v7 反映・審査待ち（§2.1 V6-6/V6-7 参照） |
| **S6** | **旧指摘の範囲で解消** | 旧範囲閉鎖済 / 新規の SQLite CHECK `NULL` 制約＆読取復旧 3 枠履歴整合を v7 反映・審査待ち（§2.1 V6-8 参照） |
| **P2-2** | **旧指摘の範囲で解消** | 旧範囲閉鎖済 / ケース別 `runId`・不変証跡アーカイブ・`processResources` `plugin.yml` 由来照合を v7 反映・審査待ち（§2.1 V6-2 参照） |

### 2.3 V4-RECHECK 7 件 / V3-RECHECK 8 群の追跡状況（別表非合算）

| 旧 ID | V4/V5/V6 累計判定 | 今回 v7 での扱い |
|---|---|---|
| **S1 / S2 / S5** | V6 部分対応 | §2.1 V6-1/V6-2/V6-3/V6-6/V6-7 へ反映・審査待ち |
| **S3 / S4 / S6 / P2-2** | V5〜V6 旧範囲解消＋V6 新規追補 | 旧範囲閉鎖済 / V6 追補を §2.1 へ反映・審査待ち |
| **P2-1** | **解消（V4 閉鎖済）** | 閉鎖維持（出所・ゴースト範囲・提出 SHA・過去マニフェスト未改変保持・独立判定票分離） |

### 2.4 A3 追加 6 行の v7 反映確認（別表非合算）

| # | A3 論点 | 正本 v7 反映箇所 | 扱い（sandbox / 後続） |
|---|---|---|---|
| A3-1 | `B-245a-sandbox` 分離・段階審査順・S1 一時 VM 優先隔離＆不変証跡アーカイブ・共有モジュール調整 | 冒頭, §0.1, §4.1–4.2, §5.1, §6.0 | sandbox 範囲・共有モジュール調整・S1 隔離＆RUN 台帳＆必須回帰未達固定を反映（審査待ち・未実測） |
| A3-2 | 02:00 跨ぎ期限判定・旧日完走予約・S2 単一取引フェンス/不可逆失効/隔離 3 分岐・S3 排他 `TxOutcome`/失敗境界照合 | §3.1, §3.2.1, §3.2.3, §3.2.4, §6.1(4), §6.2 | S2/S3 を v7 反映・審査待ち（未実測）、有料 SINK は別審査まで OFF |
| A3-3 | `CoreLocalState.ACTIVE`/`MAINTENANCE` 独立・手取 0 6 項目一致・世代非依存ブースト・税日固定 | §3.2.4, §3.4(3), §6.1(3), §6.2, §6.3 | S2 照合・手取 0 6 項目照合を v7 反映（未実測）、実支給/ブーストは別審査まで OFF |
| A3-4 | ワンド/鍛造/修理/釣りの実作用 OFF＋S4 正準親 ID/未知結果型・S5 4 チャネルワイヤ＆術者通知＆状態機械 4 種＆同意冪等・S6 SQLite CHECK/復旧整合/抽選再現 | **§3.2.3**, §3.3, §3.4(1), §3.5, §3.6, §3.7, **§6.1(6)**, §6.4 | S4〜S6 を v7 反映・審査待ち（**全モデルの動作は未実測**）、実作用・実描画・実施工・実修理は全件 OFF |
| A3-5 | 委託エスクローの明細受領・分割履行・`holdOperationId` 終端・未定義加工開始禁止 | §3.11, §4.6, §5.3 | Wave 4 独立審査まで完全 OFF（本票で解禁しない） |
| A3-6 | 検証専用構成固定・親利用権一本化・未復旧永続印・復元予行・症例/証跡突合 | §4.5, §4.6, §5.2–5.3, §6.5 | sandbox 対象外（サーバー投入なし）、初回投入前に別票審査 |

### 2.5 旧台帳 17 件（P0 3 件・P1 11 件・P2 3 件）の対応・保留状況（別表非合算）

| ID | 概要 | 正本 v7 該当箇所 | 状態 | 残課題・解禁条件（Wave 2〜4 は別票閉鎖条件） | 担当 |
|---|---|---|---|---|---|
| **P0-01** | 日次所得・通貨・国庫予定の単一取引原子確定 | §0.2, §3.2.4, §6.2 | 後続票留保（実支給 OFF） | 別承認の Core 拡張で単一取引（または別ファイル間永続リレー照合）＋業務 ID 読取照会を実証 | Core 拡張別審査 |
| **P0-02** | 建築ワンドの純粋保護照会・副作用抑止・保存則 | §0.2, §3.5, §6.4 | 後続票留保（実描画/施工/修理 OFF） | 純粋保護照会 SPI・既存リスナー抑止・保存則証明（sandbox はゴースト枠純計算のみ） | 保護 SPI 別審査 |
| **P0-03** | Wave 4 安全委託工房の物品永続受領・決済分離 | §0.2, §3.11, §4.6 | 後続票留保（委託 OFF） | 未定義加工開始禁止・永続受領/分割残数・各資金脚・症例 ID/復元ハッシュ第三者照合 | Wave 4 独立審査 |
| **P1-01** | メイン切替（無料一意テーブル＋条件付 SINK 有料切替） | §3.1, §3.6, §6.2 | sandbox 審査待ち / 有料 OFF | 条件付 SINK 別承認まで有料切替 OFF（模擬通過は有効化根拠にしない） | Core 拡張別審査 |
| **P1-02** | `FuguJobsBridge` `Jobs` softdepend 化・旧支給分離 | §3.7 | 後続票留保（既存不変） | Wave 2 で共存/不在/切戻し実測 | Wave 2 |
| **P1-03** | `BulkMiningGuard` 全入口共通親上限・一致解放 | §3.4(2), §4.3, §6.4 | 後続票留保（実作用 OFF） | Wave 2 で全入口同一実 JVM 統一まで一括実作用 OFF | Wave 2 |
| **P1-04** | `CombatModeQuerySpi` 全登録 OR・提供者欠落合成拒否 | §3.4(4), §3.6.5, §6.4 | 後続票留保（実配線 OFF） | Wave 2 で Combat/RPG/Raid 実提供者＋許可世界 UUID 実証 | Wave 2 |
| **P1-05** | 鍛造表示純粋読取＋整数補間＋永続試行 ID 相関 | §3.3, §6.1(5), §6.4 | 後続票留保（`NOOP` 維持） | Wave 2 で永続試行契約合意＆OK 再生差異解消まで既存 `NOOP` 維持 | Wave 2 |
| **P1-06** | 活動 ID＋長さ付き正準親 ID/報酬枝重複排除・未知結果型分離 | §3.4(1), §6.4 | V6 旧範囲解消 / S3×S4 未知結果型 v7 反映・実接続は Wave 2 | Wave 2 で Fishing/Cooking/作物実経路と親 ID 相関実証 | sandbox → Wave 2 |
| **P1-07** | `TreasuryBoostSpi` `(basePayoutId, playerId)` 世代非依存 | §3.4(3) | 後続票留保（ブースト OFF） | Wave 2 で `TreasuryService`/`TreasuryStateStore` 改修＆最終枠検証 | Wave 2 |
| **P1-08** | `LifePlacedBlockTracker` 満杯時由来不明・かまど/醸造ロット | §3.10 | 後続票留保（イベント未登録） | Wave 2 で Chunk PDC・炉/醸造イベント実接続 | Wave 2 |
| **P1-09** | `LifeDatabase` PRAGMA・初踏破一括確定・非同期終了 | §3.9, §6.2 | sandbox 審査待ち / 実サーバーは Wave 2 | Wave 2 で実サーバー共存・起動時照合実証 | sandbox → Wave 2 |
| **P1-10** | Companion 4 チャネルワイヤ＆術者通知＆受信状態機械 4 種・同意冪等＆10 条件 | §3.6, §6.4 | S5 v7 反映・審査待ち / 実通信・描画は Wave 3 | Wave 3 で B-235/236/237/240/241/246 所有契約統合後に別票実証 | sandbox → Wave 3 |
| **P1-11** | 検証環境排他・専用構成・親利用権・未復旧印 | §4.5, §5.2, §6.5 | 後続票留保（サーバー投入禁止） | 初回サーバー投入前に専用票で別承認 | Wave 2 投入前別票 |
| **P2-01** | XP・減衰・数量×単価・レベル跨ぎ・抽選再現＆SQLite CHECK＆復旧整合・鍛造補間 | §3.1–3.3, §6.1 | **未閉鎖（S6 v7 反映・審査待ち）** | S6 最終監査承認＋単体検証 PASS で閉鎖（本番未合意値は Wave 2 前合意） | sandbox |
| **P2-02** | Wave 3 HUD 設定移行・キー/戻る所有者固定・同時発火禁止 | §3.7, §4.4, §5.3 | 後続票留保（Wave 3 待機） | B-235/236/237/240/241/246 所有契約統合後に別票確認 | Wave 3 |
| **P2-03** | 基線・別企画参照訂正・共有モジュール調整・地図共有分離・調理器具除外 | 冒頭, §3.7, §4.1 | sandbox 反映済 / 実接続は Wave 2 | 再提出・着工・統合の各時点で基線＆稼働レーン再確認、Wave 2 実接続検証 | sandbox → Wave 2 |

---

## 3. 作業木・稼働レーン実測スナップショット＆共有モジュール事前調整記録（正本 §4.1 完全統一）

> ※本節の稼働レーン・所有者記録は **2026-12-13 21:30–22:42 JST 提出前実測スナップショット**（静的監査・提出準備中に coord 台帳は未改変）であり、着工直前および `main` 統合直前に必ず `git --no-optional-locks rev-parse main HEAD`・`git --no-optional-locks status --short`・`fugu-coord.ps1 status` を再確認する。

- 作業枝 `feat/b245-life-jobs-revival` `HEAD`: **`1189582bf0ce51ac61e553fb93e7179ac866f7d5`**（2026-12-13 22:42 JST 時点で `main` と完全一致、`B-228a`・`B-235`・`B-242e`・`B-246`・`B-247`・`AGENTS.md` 既定モデル更新統合後。Core・Jobs・Enchant・Gradle 設定に差分なし、`settings.gradle.kts` 現行 50 モジュール・`fugu-core-api/src/test/java` 現行 12 クラス［`MapChatBridgeSpiTest` 含む］・`fugu-core-plugin/src/test/java` 現行 30 クラス）。
- 作業木状態: 既存追跡ファイル変更 **`0` 件**。提出資料・経緯資料 8 ファイル（`B-245-FUGU-LIFE-REBORN.md`, `B-245-LIFE-JOBS-REVIVAL-DESIGN.md`, `2026-12-13-B-245-plan-preaudit.md`, `2026-12-13-B-245-v3-resubmit-manifest.md`, `2026-12-13-B-245-v4-resubmit-manifest.md`, `2026-12-13-B-245-v5-resubmit-manifest.md`, `2026-12-13-B-245-v6-resubmit-manifest.md`, 本ファイル）のみ未追跡（SHA-256 固定・不変凍結）。
- `settings.gradle.kts` 実稼働競合レーン: **0 件**（`ses-b243-legacy-plugins` は現在 `[docs]` のみ）。
- **`fugu-core-api` 共有モジュール重複の事前確認＆ユーザー調整結果（`AGENTS.md L69` 準拠・正本 §4.1 統一）**:
  - 2026-12-13 21:30 JST 実測の `fugu-coord.ps1 status` で `fugu-core-api` 稼働中レーン 2 件との重複を確認し、**2026-12-13 22:42 JST 再実測** では `ses-b242e-map-chat-dist` が `main` `1189582b`（`dev/fugu/api/map/MapChatBridgeSpi.java`＋テスト追加、Life 側 5 SPI と完全非競合）へ統合完了・解除されたため、現在の重複は **稼働中 1 件（`ses-b238-navigation-wave-c`）＋STALE 1 件（`ses-b215-tab-overhaul-pay`）** に減少している。
  - ファイル非重複のみでの自己許可は行わず、**2026-12-13 21:35 JST に当該会話でユーザーへ事前確認・調整を実施し、「`fugu-core-api` は既存ファイル無変更・新規 5 SPI ファイルおよび新規テストのみに限定して並行所有許可」の方針がユーザーにより明示確認された**（なお本調整は重複調整の合意であり、最終監査官の設計承認や着工許可の代替ではない）。
  - **手順・許可主体の統一**: ①モジュール重複の並行所有調整＝**ユーザー**（確認済；着工・統合直前に再確認し新規重複発生時は再停止・再確認）、②設計承認＝**最終監査官**（別判定票）、③着工許可＝**ユーザー**（別判定票；着工直前に `fugu-coord.ps1 lane-register -Session ses-b245-life-jobs-revival -Branch feat/b245-life-jobs-revival -Worktree <path> -Modules fugu-core-api,fugu-life-core,fugu-life,docs -Batch B-245` 実行）、④隔離準備 OS/VM/権限変更（必要時）＝**ユーザー**（実行前に独立事前承認票）、⑤`main` 順次統合＝**ユーザー＋`merge` リース＋`check-main-clean`**。
- `fugu-life-core`・`fugu-life` 実稼働競合レーン: **0 件**。

---

## 4. 凍結提出物不変規約＆独立判定票スキーマ（本ファイルへの追記・チェック欄記入を禁止）

> **凍結不変規約**: 本 v7 再提出マニフェスト、正本計画書 v7、および背景設計書 v7 同期版は **SHA-256 確定をもって凍結（永久不変）** とする。審査結果・チェック状態・承認日時・実装証跡の更新は **本ファイルへ一切追記せず**、必ず **時点と対象提出物 SHA-256（正本 v7・背景設計書 v7・本 v7 マニフェスト）を明示紐付けした独立判定票（別ファイル）** に記録する。過去版（v2.1〜v6）の承認・パトロール記録は一切転用しない。

| 独立段階 | 判定・許可主体 | 記録先（本ファイル外・別票） | 必須紐付けメタデータ | 提出時点の状態 |
|---|---|---|---|---|
| **段階 1｜設計判定** | **最終監査官** | 監査側判定票（例：`B-245-FUGU-LIFE-REBORN-V7-RECHECK.md` 等） | 判定日時・対象正本 v7 SHA-256・本 v7 マニフェスト SHA-256・基線 `HEAD`・判定結果 | 未承認（審査提出） |
| **段階 2A｜ユーザー着工許可** | **ユーザー** | 独立着工許可票（設計承認後、本ファイル外へ別記） | 許可日時・設計承認票参照・対象正本 v7 SHA-256・着工前 `fugu-coord.ps1 status`＆`lane-register` 証跡 | 未許可（未着手） |
| **段階 2B｜隔離環境 OS/VM/権限変更の事前承認（必要時）** | **ユーザー** | 独立隔離準備承認票（実行前、設計判定・着工許可とは別票） | 承認日時・一時 VM / 代替 OS 境界の構成・必要な管理者権限/変更範囲・ロールバック手順 | 未実施（必要時に個別取得） |
| **段階 3｜隔離実装・RUN 台帳証跡・独立パトロール 3 班** | **主体 B/C ＆ 独立パトロール 3 班（`meta/muse-ember-1.1#max` × 3 体）** | 主体 C 新規証跡（`docs/audits/YYYY-MM-DD-B-245-*.md`）・RUN 台帳・独立パトロール 3 班報告書（別ファイル） | 対象 `HEAD`・固定入力ハッシュ・4 ケース全 `runId`（`suite`/`jar-run1..3`）・不変証跡ハッシュ・Patrol A/B/C 結果 | 未着手・未実施 |
| **段階 4｜実サーバー試験および後続 Wave 承認** | **最終監査官 ＆ ユーザー** | 各 Wave（Core 拡張・保護 SPI・検証環境排他・Wave 2〜4）の専用別票 | 各別票の設計承認・実機証跡・ロールバック確認（本票からの承認持越し一切禁止） | 本票対象外・全件 OFF |
