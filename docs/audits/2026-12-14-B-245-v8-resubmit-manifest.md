# B-245 v8 再提出マニフェスト｜SHA-256 証明・V7-RECHECK 全 11 指摘対照台帳・凍結不変＆統一 5 段階独立判定票規約

- **作成日**: 2026-12-14 06:00 JST
- **申請対象**: **`B-245a-sandbox`（単体・隔離基盤）のみ**（sandbox として認め得るのはローカル合成 fixture・模擬状態・純計算のみ。実支給・実台帳・国庫・未承認の有料切替・ワンド実描画/実施工・実修理・既存提供者/ワールド/イベント/実通信への接続・サーバーロード・`ServicesManager` 実登録・実クライアント・検証/本番サーバー投入はすべて本申請の対象外・OFF 固定。オフライン実行を含む一切の実行権限は本提出では付与されない）
- **提出時点ステータス（凍結記録）**: **`設計審査提出・未承認・未着手`**（本提出書類一式は SHA-256 確定後 **永久不変［凍結］** とする。統一 5 段階［段階 1・2A・2B・3・4］の判定・承認・実装証跡は本ファイルへ一切追記せず、判定時点および対象 3 ファイル SHA-256 を明示紐付けした別判定票へ記録する）
- **実装係＆独立パトロール編成（承認後適用・最新 `main` `1189582b` `AGENTS.md` 既定と完全一致）**:
  - **実装係**: `meta/muse-ember-1.1#max`（Muse Ember 1.1-max・最新 `main` `1189582b` `AGENTS.md` 既定・ファイル非重複 3 担当並列・自己検証禁止）
  - **独立パトロール**: **`meta/muse-ember-1.1#max` × 並列 3 班**（Patrol A / Patrol B / Patrol C・最新 `main` `1189582b` `AGENTS.md` 既定・実装担当セッションと完全分離・モジュール/責務分割・変更ファイルと関連節限定）
- **証跡分離注記（起動前 vs 実行後・提出側セルフチェック vs 独立監査/RUN 証跡）**:
  - 本マニフェストの SHA-256 表、Golden 正常 9 本のバイト長（全型 `worldTransitionGen=1` 導入：**62 / 84 / 513 / 43 / 105 / 73 / 50 / 50 / 79 B**）、および依頼固定入力のシード 2 本・4 抽選ダイジェスト・剰余 `(0, 2, 1, 1)` は **提出資料の同一性および固定値の静的機械検算のみ** を示すものである。提出側の事前パトロール・インメモリセルフチェック（Python `sqlite3 :memory:` 検算等）は **独立監査（最終監査官）および将来の隔離環境 RUN 証跡の代用には一切しない**。設計 PASS・着工許可・実コーデック・セッション/世界切替・同意動作・SQLite 取引・Gradle 実行・JAR 実バイト・隔離安全性・製品動作の合格を一切示さない。
  - 起動前に証明できるのは固定ソース/未追跡 0/固定入力の事前目録（SHA-256・`toRealPath()`）と隔離制約（一時 VM 優先または同等 OS 強制境界）の実効適用・事前承認のみ。RO キャッシュ警告 0・27/30 回帰 PASS・ケース別必須出力表・4 欄分離 JAR 証跡・`:fugu-life:verifyLifeArtifacts` 内容検査はすべて実行後の証拠であり、ビルド成功や別タスクの結果で代用しない。
  - テスト・Gradle・設定変更・`fugu-coord.ps1` 書込・サーバー操作は未実施。旧 6 原本（v2.1 事前ログ・v3・v4・v5・v6・v7 原マニフェスト）の本文・ハッシュ・承認欄はすべて未改変のまま保持し、本 v8 へ転用しない。別票で再承認するまで何も有効化しない。
- **識別組（タイトル・機能名・レーン・作業木・基線で識別し、番号単体で混同しない）**:
  - **タイトル / 機能名**: `Fugu Life Reborn (FuguLife)`（※別作業木の `wt-b243-legacy-plugins/docs/audits/2026-12-13-B-243-master-ingredient-decisions.md:3,47–48,68` に記載の別企画［旧仮番 `B-245` → `TBD-AuctionPet` 改番済］とは無関係）
  - **レーン ID**: `ses-b245-life-jobs-revival`
  - **ブランチ / Worktree**: `feat/b245-life-jobs-revival` / `wt-b245-life-jobs-revival`
  - **基線コミット（作業枝 `HEAD`）**: `1189582bf0ce51ac61e553fb93e7179ac866f7d5`（2026-12-14 05:48 JST 提出前実測時点で `main` と完全一致確認済、`B-228a`・`B-235`・`B-242e`・`B-246`・`B-247`・`AGENTS.md` 既定モデル更新統合後。Core・Jobs・Enchant・Gradle 設定に差分なし、`settings.gradle.kts:21–72` 現行 50 モジュール → 新設 2 モジュール追加想定で 52、`fugu-core-api/src/test/java` 現行 12 クラス、`fugu-core-plugin/src/test/java` 現行 30 クラス。既存追跡ファイル変更 `0` 件、提出資料ファイルは未追跡［SHA-256 固定・不変凍結］。再提出・着工・統合の各時点で対象コミットと各モジュール所有を再確認する）

---

## 1. 提出ファイル＆実測 SHA-256 ハッシュ（`Get-FileHash -Algorithm SHA256`）

| 役割 | パス（worktree 相対 / 参照元） | SHA-256（実測） |
|---|---|---|
| **正本計画書 v8（審査主対象・凍結）** | `docs/batches/B-245-FUGU-LIFE-REBORN.md` | `A6ACA69013A96AA6B9B8903EEFC49F13758CC06ABBD6C6F1974AC0CB85BE6726` |
| **背景設計書（v8 同期・非正本・凍結）** | `docs/design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md` | `3F2078AF3530571252FA6B349DA8B83FB79486B5C12D53C52B039C0AF48C1CC5` |
| **経緯参考（旧 v2.1 事前ログ・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-plan-preaudit.md` | `A5DDEF121CB7401F8F60BFDC11659EA64EB4E51E93436E27BEACC7B78080AF06` |
| **経緯参考（旧 v3 原マニフェスト・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-v3-resubmit-manifest.md` | `04BBFC54E3B3FD277264611E4B65CD788B00C33D6E44F11F656331200E34B753` |
| **経緯参考（旧 v4 原マニフェスト・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-v4-resubmit-manifest.md` | `165C4111D4E01EEE7472BECF56812C800EEB94CC755EE24066CD1281F349AFE3` |
| **経緯参考（旧 v5 原マニフェスト・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-v5-resubmit-manifest.md` | `ECA367098DF41F76D3AB657D77D23187F209993474770E8FFA9C86F854A3F4DD` |
| **経緯参考（旧 v6 原マニフェスト・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-v6-resubmit-manifest.md` | `0258CA0D50879B5E5C33930FD1AD648207870FAF2D9753DA1DEE23D2DE0FA630` |
| **経緯参考（旧 v7 原マニフェスト・失効済・未改変保持）** | `docs/audits/2026-12-13-B-245-v7-resubmit-manifest.md` | `C2E1AA3C658F882C813B36E0D10783C08ED75FDC388FC050BA8F9B922C7C4EF5` |
| **参照元・最終監査官 V7-RECHECK（独立判定票）** | `C:/Users/12100f/Desktop/監査/B-245-FUGU-LIFE-REBORN-V7-RECHECK.md` | `A1B835F72E9D332EE2567A7191309442A6262621EA67191B71D4DC99BAF8C51B` |
| **参照元・最終監査官 V7-RECHECK（独立所見）** | `C:/Users/12100f/Desktop/監査/2026-12-13-B-245-v7-INDEPENDENT-FINDINGS.md` | `5BF02FEC2BD0A05DF7346A1DA7B7FFDEA794CAF1C508158B74AACDBDFADE6C96` |

> ※本 v8 マニフェスト自身の SHA-256 は自己参照欄を設けず、独立判定票側での実測 SHA-256 と提出時チャット提示値を明確に区別して記録する。

---

## 2. 監査指摘対照台帳（非合算規約：各版の台帳件数を互いに足し合わせない）

> **件数集計の非合算規約**: ① V7-RECHECK 指摘 11 件（P0 0 / P1 10［V6-1〜V6-8 残件 8＋独立新規 N1/N2］ / P2 1［N3］；V6-9 旧範囲は解消）、② V6-RECHECK 9 件、③ V5-RECHECK 7 件、④ V4-RECHECK 7 件、⑤ V3-RECHECK 8 群、⑥ A3 追加 6 行、⑦ 旧台帳 17 件は相互に別台帳であり、件数を通算・合算しない。

### 2.1 V7-RECHECK 指摘（P1 10 件・P2 1 件）の v8 反映対照

| 項目 | 区分 | 状態 | 正本 v8 反映箇所 | v8 反映内容（審査待ち・未実測） |
|---|---|---|---|---|
| **V6-1｜S1 最初の起動前と実行中の隔離** | P1 | v8 反映・審査待ち | §4.2「S1」2, §5.1, §6.3 | 構成 1（Windows Sandbox `.wsb` 実効無効化設定／Hyper-V 隔離 VM＋ゲスト内特権観測主体 B-Guest による開始/終了証明・監視断即停止 `FAIL`）と構成 2（非特権アカウント＋ACL＋Job Object＋WFP＋`CREATE_SUSPENDED`）の構成別定義を明示。Launcher↔Worker と Worker→非 Daemon 拒否を **単一許可表（エッジ表）** へ統一し、**追加 `fugu-core-api` 5 SPI 本体** もネットワーク API 静的確認に含めた。採用構成で実際に強制できない契約なら起動せず `ABORTED_PREFLIGHT`。固定ソース・未追跡 0・固定入力の事前目録と隔離内読取同一性ハッシュを `run-ledger.json` へ結合。二段目の設定変更・通信許可は本票に含めない。 |
| **V6-2｜S1/P2-2 ケース別アーカイブ・停止採点・成果物来歴** | P1 | v8 反映・審査待ち | §3.8(3), §4.2「S1」2, §5.1, §6.3 | `suite` と `jar-run1..3` の **ケース別必須出力表** を分離し非対象を明示 `N/A`（合格代用不可）。前段失敗停止時は「前段証跡 `FAIL`＋後続 `NOT_RUN`」で不合格確定、4 件全揃いは `PASS` 側のみ要求。**4 欄分離記録**（①キャッシュ復元出力ラベル、②本体 JAR・`processResources` 由来一致、③内容検査結果、④Gradle 依存キャッシュ vs build cache 分離）を固定。オフライン実行は今回未許可（段階 1・2A・2B 別承認後のみ）。 |
| **V6-3｜S2 期限観測未永続化中断＆手順 C `(E,A)` 限定** | P1 | v8 反映・審査待ち | §3.2.1(B2/B3), §3.2.4, §6.2, §6.3 | `life_pending_switches` の `quote_boot_epoch`（再起動跨ぎ）＋同一 boot 内 per-business 遮断集合 `unpersistedExpiryObservedBusinesses`（`ROLLBACK`/`OUTCOME_UNKNOWN` 後他取引挟み含む）の二重防壁により、期限失効観測が未永続化となり時計が高水位以上かつ期限手前へ戻った場合も変更前の行を新規手順 A/B 送出権の証拠にせず正当な未送信取消または保留に限定。手順 C ステップ 2 CAS 失敗時の隔離分岐 1 を `(business_id, active_fence_epoch=E, active_attempt_no=A)` 一致範囲に厳密限定。`life_audit_log` に `S2_EXPIRED_OBSERVED`（手順 A/B 双方）・`S2_QUARANTINE_BRANCH_*`（分岐 1a/1b/2/3）・`S2_DB_ERROR`（回復後独立取引）・`S2_QUERY_UNAVAILABLE`（独立診断取引）の別証拠行を全手順へ配線。 |
| **V6-4｜S3 `TxOutcome`・前後証跡・B1〜B5 完全許容組** | P1 | v8 反映・審査待ち | §3.2.1, §3.2.4, §3.9, §6.2 | `life_request_journal` へ `tx_attempt_token`・`prev_state_version`・`post_state_version` を追加し、ライタ終了前の不在判定禁止・Future 非依存耐久相関・前後証跡すり替え防止を明記。**B5** で既完了 `PAID_SWITCH_SINK` に未反映時の現在版一致条件を流用せず `committed_prev_main_jobs_version → committed_post_main_jobs_version` 不変証拠で照合（後続更新済みでも当時の結果を返却）。**B2** で `attempt_no=0` の送出権未確定を `attempt_no>=1` 必須の `UNKNOWN_PENDING` 制約へ押し込めず専用遮断規則および ①c 未送信取消センチネル組を B1〜B5 へ網羅。 |
| **V6-5｜S4 一時不明 vs 確定隔離・保全状態変更区別** | P1 | v8 反映・審査待ち | §3.4(1), §6.4 | 模擬正本の完了状態が未確認・障害・結果待ちの場合は一律確定隔離にせず **`PENDING_OUTCOME_UNKNOWN`**、信頼できる読取で確定した破損・出所不成立のみ **`UNKNOWN_QUARANTINED`/`QUARANTINED_CONFLICT`** へ統一。保全のための隔離状態変更・監査行記録を「業務付与ゼロ（保全状態変更あり）」と明確に区別し「完全な書込みゼロ」表現を排除。 |
| **V6-6｜S5 全 4 チャネル `worldTransitionGen` ＆受信世代** | P1 | v8 反映・審査待ち | §3.6.2–3.6.4, §6.4 | サーバー確定の単調増加 **`worldTransitionGen: i64 (>= 1)`** を全 4 チャネル全メッセージ型へ導入し、全 4 受信状態機械で 2 引数 `onWorldChanged(UUID, long)`（`newGen > currentGen || (newGen == currentGen && activeWorldId == null)` 受理）・SESSION 切替時の `currentWorldTransitionGen` 置換リセット・`(sessionGen, worldTransitionGen)` 閉鎖（切替前未観測旧世界フレームや `A→B→A` 帰属復活を構造封鎖）＋全 4 型の新世界完全状態送信契機（`HUD_SNAPSHOT` 再同期契機含む・未終端同意 0 件時非配信）を固定。`LifeStatePageAssembler` で新版断片組立中の同新版 `ACTION_RESULT` 受信時も入力閉鎖を一貫強制。Golden 正常 9 本を全件新バイト列（`62/84/513/43/105/73/50/50/79 B`）＆拒否 1〜20 へ同期し、Golden 2a の合成初期 fixture と通常 UI 到達条件（`qgen` 先行 `stateVersion=1`）を明確分離。 |
| **V6-7｜S5 術者通知・単一正準指紋・`CAST_SKILL` 冪等分離** | P1 | v8 反映・審査待ち | §3.6.5, §3.2.1, §6.4 | `CONSENT_RESPONSE`・`CAST_SKILL` の単一正準指紋（エンベロープ除外）を固定し、別 `requestId` 重複 `APPROVE`/`DENY`/`REVOKE` の応答を状態表と拒否ベクタで完全一致。確定済み同一 `CAST_SKILL` 要求の無変更再応答（評価順⓪・時計逆行中許可）と新規 `CAST_SKILL` 時計逆行ゲート（評価順⓪.5）を分離し §3.2.1 と同期。世界切替時はサーバー側で明示的に `worldTransitionGen` 増分＋未終端同意安全終端＋`effectBindingEpoch + 1` を確定し拘束。 |
| **V6-8｜S6 歴史カタログ不明分離＆純粋判定/隔離コマンド分離** | P1 | v8 反映・審査待ち | §3.2.3, §3.4(1), §6.4 | 副作用ゼロの純粋判定関数 `QuestSetIntegrityEvaluator#evaluate(...)` と独立ローカル隔離コマンド `quarantineQuestSet(...)` を分離し全入口（起動復旧・`QUEST_CLAIM`/`QUEST_REROLL`・S4 `recordActivity`/`backfillReservedBranches`）で単一状態表を使用。歴史カタログ解決不能（`CATALOG_UNAVAILABLE_INDETERMINATE`）は非破壊保留/拒否（S4 は閉集合 20 種 `TEMPORARILY_BLOCKED / QUEST_CATALOG_VERSION_UNAVAILABLE`、再抽選権・進捗・`quarantined` 不変）、同一版/台帳照合の確定矛盾（`CORRUPT_CONFIRMED`）のみ隔離（S4 初回/`backfill` とも `UNKNOWN_QUARANTINED / QUEST_SET_QUARANTINED` へ統一）。`reroll_used=0` 時 `quest_reroll` 台帳 0 件・`reroll_used=1` 時正規 1 件を固定。 |
| **N1｜完走ボーナス受理証跡テーブル分離（独立新規）** | P1 | v8 反映・審査待ち | §3.2.3, §3.2.4, §6.3, §6.4 | 支給状態（`life_payout_outbox`）と分離した不変の締切前受理証跡 **`life_quest_claim_acceptances`** と条件付き完走予約 **`life_quest_bonus_reservations`** の 2 テーブルを正式 DDL 追加（全 20 テーブル化）。1 枠が `UNKNOWN_PENDING` でも締切前受理証跡は存続し、3 枠目締切前受理と同一取引で 3 証跡を照合して旧日・旧税版・固定宛先へ `WAITING_SLOT_SETTLEMENT` 一意予約。発火点を明示配線（未確定待機、S2 隔離分岐 1/2/3 で 1 枠でも `UNPROVABLE_QUARANTINED` 確定時に `VOIDED`、B5 ローカル反映で全 3 枠 `CONFIRMED` 確定時のみ 1 回 `OUTBOX_ENQUEUED`）。 |
| **N2｜時計逆行・受付禁止と既存継続効果安全終端の分離（独立新規）** | P1 | v8 反映・審査待ち | §3.2.1, §3.6.5, §6.3, §6.4 | 新規受付停止（時計逆行・`MAINTENANCE`）と既存継続効果の安全終端（`REVOKE`・離脱・切断・死亡・ワールド移動・保護変更・プロバイダ異常）を分離。`CONSENT_RESPONSE(REVOKE)` は時計逆行ゲート ⓪.5 を免除し、時計非依存の単調テーブル **`life_consent_safety_revocations`**（`revocation_seq`）＋DB 保存不能時のインメモリ強制遮断集合 `inMemoryForceStoppedBindings`＋再起動時の全継続効果非アクティブ初期化＆`effectBindingEpoch` 前進でフェイルクローズ（時計復帰・再起動・旧通知再到達で再開不可、実効果は引き続き OFF）。時計逆行 5 許容操作を統一。 |
| **N3｜独立判定票の段階名・対象・実測区分統一（独立新規）** | P2 | v8 反映・審査待ち | 冒頭, §0.1, §5.1, §6.0, 本票 §1/§4 | 正本 §0.1 と本票 §4 の段階番号・名称を **統一 5 段階（段階 1・2A・2B・3・4）** へ完全統一し、各段階に「判定時点＋対象 3 ファイル SHA-256（正本 v8・背景設計書 v8・v8 マニフェスト）」紐付けを固定。提出時チャット提示 SHA と独立判定票実測 SHA の区別、提出側インメモリセルフチェックの非代用、別票再承認まで全機能非有効化を明記。 |

---

## 3. 作業木・稼働レーン実測スナップショット＆共有モジュール事前調整記録（正本 §4.1 完全統一）

> ※本節の稼働レーン・所有者記録は **2026-12-14 05:48 JST 提出前実測スナップショット**（静的監査・提出準備中に coord 台帳は未改変）であり、着工直前および `main` 統合直前に必ず `git --no-optional-locks rev-parse main HEAD`・`git --no-optional-locks status --short`・`fugu-coord.ps1 status` を再確認する。

- 作業枝 `feat/b245-life-jobs-revival` `HEAD`: **`1189582bf0ce51ac61e553fb93e7179ac866f7d5`**（2026-12-14 05:48 JST 時点で `main` と完全一致、`settings.gradle.kts` 現行 50 モジュール・`fugu-core-api/src/test/java` 現行 12 クラス・`fugu-core-plugin/src/test/java` 現行 30 クラス）。
- 作業木状態: 既存追跡ファイル変更 **`0` 件**。提出資料・経緯資料 9 ファイル（`B-245-FUGU-LIFE-REBORN.md`, `B-245-LIFE-JOBS-REVIVAL-DESIGN.md`, 旧 v2.1〜v7 の 6 ファイル, 本ファイル）のみ未追跡（SHA-256 固定・不変凍結）。
- `settings.gradle.kts`・`fugu-life-core`・`fugu-life` 実稼働競合レーン: **0 件**。
- **`fugu-core-api` 共有モジュール重複の事前確認＆ユーザー調整結果（`AGENTS.md L69` 準拠）**: 稼働中 1 件（`ses-b238-navigation-wave-c`）＋STALE 1 件（`ses-b215-tab-overhaul-pay`）。2026-12-13 21:35 JST に当該会話でユーザーへ事前確認・調整済（既存ファイル無変更・新規 5 SPI＋テスト限定並行所有、着工直前 `lane-register`・統合時 `merge` リース順次統合）。

---

## 4. 凍結提出物不変規約＆統一 5 段階独立判定票スキーマ（正本 §0.1 完全一致・本ファイルへの追記禁止）

> **凍結不変規約**: 本 v8 再提出マニフェスト、正本計画書 v8、および背景設計書 v8 同期版は **SHA-256 確定をもって凍結（永久不変）** とする。審査結果・承認日時・実装証跡は **本ファイルへ一切追記せず**、必ず **判定時点と対象 3 ファイル SHA-256（正本 v8・背景設計書 v8・本 v8 マニフェスト）を明示紐付けした独立判定票（別ファイル）** に記録する。過去版（v2.1〜v7）の記録は一切転用せず、別票で再承認するまで何も有効化しない。

| 統一段階 | 判定・許可主体 | 記録先（本ファイル外・別票） | 必須紐付けメタデータ | 提出時点の状態 |
|---|---|---|---|---|
| **段階 1｜設計審査** | **最終監査官** | 独立設計判定票（例：`B-245-FUGU-LIFE-REBORN-V8-RECHECK.md`） | 判定日時・対象 3 SHA-256（正本 v8・背景 v8・本票独立実測 SHA）・基線 `HEAD`・判定結果 | 未承認（審査提出） |
| **段階 2A｜ユーザー着工許可** | **ユーザー** | 独立着工許可票（段階 1 承認後、別票） | 許可日時・段階 1 承認票参照・対象 3 SHA-256・着工前 `fugu-coord.ps1 status`＆`lane-register` 証跡 | 未許可（未着手） |
| **段階 2B｜隔離環境 OS/VM/権限変更の事前承認（必要時）** | **ユーザー** | 独立隔離準備承認票（実行前、段階 1・2A とは別票） | 承認日時・対象 3 SHA-256・一時 VM / 代替構成・必要な管理者権限/変更範囲・ロールバック手順 | 未実施（必要時に個別取得） |
| **段階 3｜隔離実装・RUN 台帳証跡・独立パトロール 3 班** | **主体 B/C ＆ 独立パトロール 3 班（`meta/muse-ember-1.1#max` × 3 体）** | 主体 C 新規証跡（`docs/audits/YYYY-MM-DD-B-245-*.md`）・RUN 台帳・独立パトロール 3 班報告書（別ファイル） | 対象 `HEAD`・固定ソース/入力事前目録＆隔離内同一性ハッシュ・ケース別 `runId`（`suite`/`jar-run1..3`）・4 欄分離 JAR 証跡・Patrol A/B/C 結果 | 未着手・未実施 |
| **段階 4｜実サーバー試験および後続 Wave 承認** | **最終監査官 ＆ ユーザー** | 各 Wave（Core 拡張・保護 SPI・検証環境排他・Wave 2〜4）の専用別票 | 各別票の設計承認・対象 3 SHA-256・実機証跡・ロールバック確認（本票からの承認持越し一切禁止） | 本票対象外・全件 OFF |
