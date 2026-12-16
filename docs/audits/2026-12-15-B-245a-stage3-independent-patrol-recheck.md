# B-245a-sandbox 段階3 独立再パトロール結果票（P1-1 是正後・最終系列 20261215-190937JST）

- **実施日時**: 2026-12-15 19:19〜19:34 JST
- **対象範囲**: `B-245a-sandbox` 最終受入系列 `20261215-190937JST`（P1-1 是正・再隔離 v3 後）および固定ソース・証跡アーカイブ・2B 追補承認
- **体制（Read-Only・実装担当および検証担当から完全独立）**:
  - **Patrol A**: `meta/muse-ember-1.1#max` — 隔離構成・RUN 台帳・不変アーカイブ・JAR 3 段階・固定入力/ソース・P1-1 解消
  - **Patrol B**: `meta/muse-ember-1.1#max` — 永続化（S2/S3/S4/S6）・テスト XML 集計・証跡分離
  - **Patrol C**: `meta/muse-ember-1.1#max` — SPI/ワイヤ/状態機械/同意/無接続
  - **Patrol D**: `opencode-go/subq-savant-1.4-free#max`（異種モデル） — P1-1 の敵対的再検証・証跡・境界・文書突合（前回 P1-1 を指摘した班）
- **実行禁止遵守**: 全 4 班ともファイル編集・`gradle` / `javac` / `git commit` / `fugu-coord.ps1` 実行なし（読取・ハッシュ再計算・JSON/XML/TSV 集計のみ）。

## 1. 最終判定

| 班 | 判定 | P0 | P1 | P2 |
|---|---|---|---|---|
| Patrol A | **PASS** | 0 | 0 | 4 |
| Patrol B | **PASS** | 0 | 0 | 2 |
| Patrol C | **PASS** | 0 | 0 | 0 |
| Patrol D（異種） | **PASS** | 0 | 0 | 3 |

- **全 4 班合格: `P0=0 / P1=0`**。前回 Patrol D の **P1-1 は解消**と判定。
- P2 はすべて非ブロッキングの記録・将来改善項目（下記 §3）。うち文書注記の件数ずれ（2→3 件）は本票作成時に証跡文書へ反映済み。

## 2. 主要確認結果

### 2.1 P1-1 解消（Patrol A・D 独立検証）
- 全 4 RUN の `endpoint-ownership.json` に Job 全プロセスの `pid / ppid / image / commandLine / role` と待受所有表（pid・port・address・protocol・role）が記録され、許可イメージ（java.exe / cmd.exe / conhost.exe / powershell.exe）外 0、未分類 Java 役割 0。Java は `GRADLE_LAUNCHER` / `GRADLE_DAEMON` / `GRADLE_WORKER`（suite で 4 件）のみ。
- 各 RUN の `etwLoopbackPortPairs` 全対（suite 5 対、jar 各 1 対）が観測 Job 所有 TCP 待受ポートに **100% 被覆**、`uncoveredPortPairs=[]`。TCP 待受はすべて `127.0.0.1`・Job PID・非サービス 17 ポート。
- C# 高速 TCP モニタ（`iphlpapi GetExtendedTcpTable` 約 100ms）の TSV が実在（TICKS 997/668/212/243、LISTEN 5/1/1/1）、PowerShell 1 秒サンプリングの短命ポート欠落を補完。
- ワイルドカード UDP `::` は各 RUN 2 件ですべて `java.exe`（Gradle 役割）、ETW 非ループバック通信 0（全 RUN で `network_total == allowed_loopback_ephemeral`、違反 0）。
- 全 RUN で `endpoint_ownership.status=PASS`、`issuesCount=0`、`violationsCount=0`、即時停止 0。`run-case.ps1`・`SandboxHost.cs`（FastTcpMonitor）に即時違反化＋`TerminateJob` 実装を確認。

### 2.2 証跡・台帳（Patrol A・B・D）
- 台帳 `run-ledger.json` 4 件すべて `PASS / exitCode=0 / eventsLost=0 / buffersLost=0 / 残留 PID 0`。台帳 SHA-256 `da2f8eaa11ec666569878f3dfe1edec87d88fbcee67e8facca5b9d4e522461aa`。
- 各アーカイブ `manifest-sha256.tsv` 再計算 SHA と全行検算 bad=0（収載 94/30/30/31 件、実体 +1）。必須出力（suite: TEST XML 71 件・stdout/stderr・proofs・ETW analysis・endpoint-ownership・fast-tcp TSV、jar: 4 欄記録・verify-life-artifacts.txt・4 JAR 実体）すべて実在。
- 固定マニフェスト `6416beac...`（13,342 行）が 4 RUN の事前/事後/隔離内 identity で一致。inputs manifest `2b507cc8...` 一致。凍結 3 文書 SHA 一致。追跡変更 `settings.gradle.kts` 2 行のみ。
- `aborted-attempts` に旧系列（`pre-p1-fix`）、P1-fix dev 試行（`p1-fix-dev-attempts`）、初回中断（`pre-final`）が分離保存され、最終台帳は 4 件のみ。

### 2.3 テスト・JAR・契約・無接続（Patrol B・C）
- suite XML 独立再集計: 71 クラス / 523 テスト（core-api 17/94、life-core 9/124、life 18/185、core-plugin 27/120）、全件 fail=0/error=0/skip=0。除外 3 クラス 0。enchant compile 2 タスク確認。
- JAR ラベル: Run1 4 `EXECUTED`、Run2 4 `UP-TO-DATE`、Run3 新設 2 `FROM-CACHE`＋既存 2 `EXECUTED`、全回 `verifyLifeArtifacts` `EXECUTED` PASS（verify-life-artifacts.txt 3 回同一 SHA `e43af154...`）。4 JAR SHA は 3 回同一（core-api `3010b89c...`、life-core `c510b60a...`、life `1943c0bc...`、core-plugin `7e23a1c5...`）。
- SPI 21＋`$1` 3（収集 24）・中核 11・plugin.yml 2・contracts 99 実バイト一致。`FuguLifePlugin` 無接続（SANDBOX_MODE 固定・空 onEnable/onDisable・登録なし）、無接続テスト 5 件 PASS。静的スキャン修正 JSON（rawHits=6 / trueNetworkApiHits=0、無害 6 の内訳妥当）。
- 既存是正（LifeWireCodec `(int)` キャスト、LifeStatePageAssemblerTest、LifeVfxSyncStateTest、ConsentService `bindingKey()`/USER_REVOKE、build.gradle.kts `destinationDir`、LifeDatabase 23 表+6 トリガ、LifeSingleWriterSqliteEngine submitGate、LifeActivityService 初踏破重複）の維持を確認。

### 2.4 隔離再適用 v3（Patrol A・D）
- WFP 144 フィルタ（OUT/IN block-all 4、loopback permit 4、OUT サービス 17 ポート×TCP/UDP×V4/V6 68、IN 同 68）、記録 SHA `336895af...`、実測ダンプ `audit/wfp-filters-dump.xml` 8,006,283 bytes SHA `909fda13...`（SID `-1009` 出現、OUT/IN port block 各 68 行を確認）。
- Firewall 4 ルール、ACL 実測（作業木・inputs-ro Allow RX + Deny `0x00010156`、audit/evidence/禁止パス Deny、各実行根 Modify）、アカウント SID `...-1009`・`BUILTIN\Users` のみ・非管理者、WinSta0 `0x103` / Default `0x41`、`CreateProcessWithLogonW`＋`CREATE_SUSPENDED`→Job Object→ETW 開始→Resume→終了後 PID 0 確認→ETW 停止→アーカイブ/台帳固定を確認。
- プリフライト実測（`audit/logs/preflight-probe-20261215-185534.log`）: 保護パス拒否・実行根のみ R/W・ループバック許可ポート可・8787/外部/LAN 遮断。

## 3. P2 一覧（非ブロッキング・記録／一部対応済み）

1. **事後差分の文書件数（A-1 / B-1 / D-3）**: 証跡文書の注記が「2 件」だったが実際は 3 件（run-evidence、application-record、旧パトロール票冒頭注記）。**本票作成時に証跡文書・適用記録の注記を 3 件へ訂正済み**（ソース・設定・固定入力・凍結文書の不変は全班確認）。
2. **ETW のみ捕捉の短命プロセス（A-2）**: ETW の Job PID 数（16/8/8/8）が 1 秒概要記録（13/5/5/5）より各 3 件多い（短命 `cmd.exe`×2・`conhost.exe`×1、すべて許可イメージ・非 Java・待受なし・違反 0）。**証跡文書へ注記追加済み**。
3. **`executablePath` 1 件空欄（A-3 / D-1）**: suite の `GRADLE_DAEMON` pid 32236 のみ `executablePath=""`（`commandLine` 先頭に完全パスがあり役割判定・隔離検証は成立）。将来版でコマンドライン先頭からの補完を推奨。**証跡文書へ注記追加済み**。
4. **LSA 記録の旧 SID 残存（A-4）**: `isolation-state-v3.json` の `lsaRights` 文字列に旧 SID `...-1008` が併記（`fugu_sbx_a` 名による現行 `-1009` への付与で実効性あり）。ロールバック時に旧 SID 分の不要権限も除去する。
5. **ワイルドカード UDP の役割ゲート（D-2）**: 実行時実測は Java Gradle 役割 2 件のみで非ループバック通信 0 だが、`run-case.ps1` の UDP 検査は `::` を役割不問で許容していた。次回 RUN 向けに UDP ワイルドカードは `role in GRADLE_*` 限定を強制するハードニングを推奨（今回の固定証跡は変更しない）。
6. **到達不能な旧重複ブロック（B-2 / 既知 P2-7）**: `LifeActivityService.java:383-422` の旧重複処理は固定ソース保護のため未変更（後続 Wave 保守バックログ）。

## 4. 境界・未検証の明示

- 本合格は **`B-245a-sandbox`（単体・隔離基盤）** の範囲のみ。実サーバー・実クライアント・実経済/台帳・既存プラグイン登録・実ワールド/実通信は未接続・未実行（実作用合格ではない）。
- 最終系列の証跡は `C:/fugu-sandbox/b245a/evidence/run-ledger.json` および各アーカイブに不変保持。凍結 3 文書・`LifeDatabase.java` DDL は不変。
- OS 隔離設定は本再パトロール完了後（2026-12-15 19:25〜19:28 JST）に完全ロールバック済み（アカウント・LSA 権限（旧 SID 分含む）・WFP 144 フィルタ・Firewall 4 ルール・WinSta0/Default ACE・全 NTFS ACE 除去、残存 0 検証済み。`docs/audits/2026-12-15-B-245-stage2b-rollback-record.md` §4 に記録）。
