# B-245a-sandbox 段階3 独立パトロール結果票（別票・旧系列 20261215-020304JST に対する履歴判定）

> **注記**: 本票は P1-1 是正前の旧系列（`20261215-020304JST`）に対する判定であり履歴として保存する。最終受入系列（`20261215-190937JST`）の再パトロール結果は `2026-12-15-B-245a-stage3-independent-patrol-recheck.md` を参照。

- **実施日時**: 2026-12-15 02:10〜02:37 JST
- **対象範囲**: `B-245a-sandbox` の段階3 最終受入系列（`seriesId = 20261215-020304JST`）および固定ソース・証跡アーカイブ・段階2B 適用記録
- **体制（Read-Only・実装担当および検証担当から完全独立）**:
  - **Patrol A**: `meta/muse-ember-1.1#max` — 隔離構成・RUN 台帳・不変アーカイブ・JAR 3 段階・固定入力/ソース・凍結保全
  - **Patrol B**: `meta/muse-ember-1.1#max` — 永続化（S2/S3/S4/S6）・`LifeDatabase`・`LifeSingleWriterSqliteEngine`・段階3是正コード
  - **Patrol C**: `meta/muse-ember-1.1#max` — `fugu-core-api` 5 SPI・`fugu-life-core` 契約/ワイヤ/状態機械・同意/N2・無接続証明
  - **Patrol D**: `opencode-go/subq-savant-1.4-free#max`（異種モデル） — 証跡・ハッシュ・隔離境界・単一許可表（エッジ表）の敵対的突合
  - **Patrol D2（補助再確認）**: `opencode-go/subq-savant-1.4-free#max` — 軽量な証跡ハッシュ突合のみ。D 本体の P1 は未解消。
- **実行禁止遵守**: 全 班ともファイル編集・`gradle` / `javac` / `git commit` / `fugu-coord.ps1` 実行なし（読取・ハッシュ再計算・JSON/XML 集計のみ）。

## 1. 最終判定

| 班 | 判定 | P0 | P1 | P2 | 備考 |
|---|---|---|---|---|---|
| Patrol A | PASS | 0 | 0 | 2 | 静的スキャン方法論（Errata 済み）・2B 申請文言との差分（要追補確認） |
| Patrol B | PASS | 0 | 0 | 1 | `createParent` 内の到達不能な重複ブロック（非ブロッキング） |
| Patrol C | PASS | 0 | 0 | 0 | SPI/中核クラス・JAR 実バイト・無接続・同意/状態機械すべて整合 |
| **Patrol D（異種）** | **FAIL** | **0** | **1** | **6** | **単一許可表のループバック両端所有・役割外検知の証跡不足（P1-1）** |
| Patrol D2（補助） | PASS | 0 | 0 | 0 | 台帳/アーカイブ/ハッシュ/必須出力の軽量突合のみ（Patrol D の P1-1 を代替しない） |

### 現時点の総合判定: **段階3 独立パトロール未合格（`P0=0 / P1=1`・要 P1 是正および再 RUN／再監査）**

- RUN 4 ケースの実測結果（`suite`＋JAR Run1/2/3）および証跡・ハッシュ・テスト・JAR ラベルはすべて PASS で、独立検算でも一致した。
- ただし Patrol D 本体が、正本 §4.2 の単一許可表（エッジ表、`B-245-FUGU-LIFE-REBORN.md:910-913`）が要求する「許可ループバックの両端 PID・バイナリ・コマンドライン・親子関係・ポート束縛の同時記録」および「役割外ループバック／独自 ServerSocket 待受の即時 FAIL 検知」の証跡が不足していると判定した（P1-1）。このため現時点で段階3完了（全パトロール `P0=0/P1=0`）とはしない。
- OS 隔離設定は既にロールバック済み（`2026-12-15-B-245-stage2b-rollback-record.md`）。P1 是正には隔離環境の再作成（UAC 承認 1 回）と 4 ケース再 RUN が必要。

## 2. P1-1（要修正）詳細

- **指摘**: 許可ループバックの実効証明が不足。
  - 正本 §4.2（`:910-913`）: 許可ループバックは「主体 B が両端 PID・バイナリ・コマンドライン・親子関係・ポート束縛を同時記録」「独自 `ServerSocket` 待受・役割外ループバックは即 FAIL」。
  - 実装の WFP ループバック許可はアドレス条件のみ（送信 17 ポート遮断以外のポート制限なし、受信はループバック全許可）。`analyze_etw.py` も「loopback かつ 17 ポート以外なら許可」で、接続先ポートの所有プロセスが Job 内か・待受プロセスが Job 内かを照合していない。
  - 証跡に listener/ポート束縛の所有者表・全 Job プロセスのコマンドライン記録・役割外ループバック即時検知ログが無い（`run-ledger.json` にも該当欄なし）。
  - 実害は未観測（4 RUN の network はすべて loopback エフェメラル・対称、Job イメージは Gradle 系のみ）だが、証跡上の実効証明不足として P1。
- **是正案**:
  1. 各 RUN の主体 B 待機ループ（例: 1 秒間隔）で、Job Object 所属 PID 一覧を取得し、各 PID の `Win32_Process.CommandLine`・`ExecutablePath`・親子関係、および `Get-NetTCPConnection`/`Get-NetUDPEndpoint`（または ETW プロセスイベント＋ソケット表）からローカル待受・接続端点のポート所有 PID を継続記録し、`audit/proofs/<runId>-endpoint-ownership.jsonl`（およびアーカイブ）へ固定する。
  2. 解析側で必須判定を追加: Job PID の全ループバック通信について、両端ポートの所有者 PID が Job ツリー内に存在し、待受 PID・役割（Launcher/Daemon/Worker）が許可表に一致すること。`ServerSocket` 等の想定外待受・役割外ループバック・非 loopback を検知したら即座に Job を停止し `runStatus=FAIL` とする。
  3. 上記を実装後、隔離環境を再適用して最終系列を新 `seriesId` で 4 ケース再 RUN し、更新した台帳・アーカイブに対して Patrol D を含む再パトロールを実施する。

## 3. P2 一覧（非ブロッキングだが記録・対応推奨）

1. **2B 承認スコープとの差分の追補確認**: Users 所属・`SeDenyInteractiveLogonRight` 未設定（対話ログオン可能）・WFP 受信ループバック許可・WinSta0/Default ACE・`org.gradle.problems.report=false` は 2B 適用記録 §2 に事後開示。隔離強度は維持されているが、2B 追補としてユーザー明示確認を推奨。
2. **WFP 実装状態の実測ダンプ未保存**: `wfp-filters.tsv` はフィルタ ID/名前のみ。`netsh wfp show filters` 出力等の重み・条件実測ダンプを監査領域へ保存すべき（今回のロールバック検証で `FUGU_B245A_SBX` ヒット 0 は確認済み）。
3. **受信側 17 ポート遮断なし**: WFP の実機 17 ポート遮断は送信のみ。双方向意図なら受信層にも同ポート block を追加すべき。
4. **`archiveFileCount` の定義**: 91/27/27/28 は `manifest-sha256.tsv` 自体を除く収載数（実体ファイル数は 92/28/28/29）。証跡文書に定義を明記すべき。
5. **台帳トップレベル `generatedAt`**: 初回作成時刻（02:05:55）のまま。初回作成時刻である旨を注記するか、仕様を見直すべき。
6. **2B 適用記録のプロファイル記述**: `C:\Users\fugu_sbx_a` の Deny 記載はロールバック後の現状（削除済み）と不一致。削除済み旨を追記済み（ロールバック記録票参照）。

## 4. Patrol A/B/C の確認結果（要約）

### Patrol A（隔離・台帳・JAR/契約） — PASS `0/0/2`
- 台帳 4 件 PASS/exit0/EventsLost0/BuffersLost0/残留0、台帳 SHA `c60f24d3...be151`。
- 4 アーカイブ `manifest-sha256.tsv` 再計算 SHA・全ファイルサイズ/SHA 一致（91/27/27/28 件、bad=0）。
- JAR ラベル Run1 全 EXECUTED / Run2 全 UP-TO-DATE / Run3 新設 2 FROM-CACHE＋既存 2 EXECUTED、`verifyLifeArtifacts` 全回 PASS（SHA `298250e2...`）。4 JAR SHA は 3 RUN 同一。
- suite XML 71 件 523 テスト全 PASS（core-plugin 27/30・120 テスト、除外 3 クラス 0）、RO 警告 0、enchant compile 2 タスク確認。
- 固定マニフェスト 13,337 行再計算 bad=0、identity 一致、凍結 3 文書 SHA 一致、追跡変更 `settings.gradle.kts` 2 行のみ、許可外未追跡 0。
- **P2-1（Errata 済み）**: 元の静的ネットワークスキャンスクリプトはパス一覧をパイプしており内容検索になっていなかった。独立再検査で 97 ファイルの真のネットワーク API は 0 件（raw 6 件は `LifeDatabase.openConnection` 3 行＋不在アサーション文字列 3 行）。補正結果 `C:/fugu-sandbox/b245a/audit/manifests/static-network-scan-corrected.json`（`rawHits=6, trueNetworkApiHits=0`）。固定ソースは不変。
- **P2-2**: 2B 申請文言との差分は適用記録 §2 に開示済み（P2 一覧 1 参照）。

### Patrol B（永続化・S2/S3/S4/S6） — PASS `0/0/1`
- `LifeActivityService.java:315-354` 初踏破重複チェック追加は SELECT のみで元 COMPLETED resultId 返却・新規書込ゼロ、既存 conflict 隔離不変、PK と整合。
- `ConsentService.java` の `bindingKey()` 呼出・USER_REVOKE ロック外永続化、`S3ClockAndJournalTest` 境界日付、`LifeDatabase` 23 表+6 トリガ無変更、`LifeSingleWriterSqliteEngine` 退行なしを確認。
- アーカイブ XML 集計 185/124/94/120 全 PASS、ETW 0 違反/0 ロスト、Job 残留 0、identity/manifest 一致、JAR 実体一致。
- **P2-3**: `LifeActivityService.java:383-422` の旧重複ブロックは到達不能な死コード（機能影響なし、後続 Wave の整理バックログ）。

### Patrol C（SPI・ワイヤ・状態機械・同意・無接続） — PASS `0/0/0`
- `LifeWireCodec.java:1430` `(int) row.rewardXp()` は正本 §3.6.4 `i32`・decode `readI32`・Golden 2a-2 190B と整合。テスト期待値修正・`fugu-life/build.gradle.kts` `destinationDir` 修正も整合。
- `verify-life-artifacts.txt` 3 回同一 stage A/B/C PASS。SPI 21＋`$1` 3（収集 24）、中核 11、`plugin.yml` 2、contracts 99 の実バイト一致。`FuguLifePlugin` は無接続（SANDBOX_MODE固定・空 onEnable/onDisable・登録なし）、無接続テスト 5 件 PASS。
- 同意/状態機械 XML（ConsentServiceTest 36、LifeConsentClientStateTest 12、LifeHudSyncStateTest 12、LifeVfxSyncStateTest 10、LifeStatePageAssemblerTest 19、LifeWireCodecTest 35）全 PASS。

### Patrol D（異種モデル） — FAIL `0/1/6`
- 上記 P1-1 および P2 一覧 1〜6 を指摘。証跡・ハッシュ・テスト・JAR の数値はすべて独立検算で一致し、文書への未検証範囲の明記も適切と確認。
- `LifeDatabase.java` は新規未追跡のため差分比較不能だが、正本列挙の 23 表・6 トリガ名と一致することを確認。

## 5. 境界・未検証の明示

- 本パトロールの対象は **`B-245a-sandbox`（単体・隔離基盤）** のみ。実サーバー・実クライアント・実経済/台帳・既存プラグイン登録・実ワールド/実通信は未接続・未検証（実作用合格ではない）。
- 4 RUN の最終受入系列は `C:/fugu-sandbox/b245a/evidence/run-ledger.json` および各アーカイブに不変保持。凍結 3 文書・旧原本・`LifeDatabase.java` DDL は不変。
- OS 隔離設定はロールバック済み（`2026-12-15-B-245-stage2b-rollback-record.md`）。P1 是正には隔離環境の再適用と再 RUN が必要。
