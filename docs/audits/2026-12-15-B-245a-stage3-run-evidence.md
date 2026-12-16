# B-245a-sandbox 段階3 隔離RUN 証跡（最終受入系列・Subject C 集計）

- **作成日時**: 2026-12-15 19:18 JST
- **作成主体**: 主体 C（集計・証跡転記。`run-ledger.json` と `SANDBOX_EVIDENCE_ARCHIVE/<runId>/` の不変証跡のみを根拠に作成）
- **対象範囲**: **`B-245a-sandbox`（単体・隔離基盤）のみ**。実サーバー・実クライアント・実経済・検証/本番スロットは未接続・未実行（OFF 固定）。
- **最終受入系列**: **`seriesId = 20261215-190937JST`**（P1-1 是正・隔離再適用後の公式系列）。全 4 ケース `PASS`。
- **対象凍結 3 文書 SHA-256（全 RUN の事前/事後/隔離内マニフェストと一致）**:
  - `docs/audits/2026-12-14-B-245-v9-resubmit-manifest.md`: `55DF49F2124D7605DBE04C43CAF45F75AC63C9D724681FF5FCC2D1DD4A17249F`
  - `docs/batches/B-245-FUGU-LIFE-REBORN.md`: `2A0D2A0986CA08874DE9131BC4A45FE6274420177333A3EF8C87F254AD4050A2`
  - `docs/design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md`: `660E9584B80C81D1D74F6A360AC13A6828A846CB418A6E6F5CB51BD7797CB3A8`
- **先行独立判定票（参照のみ）**:
  - 段階1 設計審査: Dot 独立再監査 受付 `80fbdad0c5bfbfad0d047ab47a9610a7da834a3d7eb8557c5efcec26246cb7ab`
  - 段階2A 着工許可: `docs/audits/2026-12-14-B-245-stage2a-start-approval.md`
  - 段階2A 静的パトロール最終サマリ: `docs/audits/2026-12-14-B-245a-static-patrol-summary.md`
  - 段階2B 事前承認申請票: `docs/audits/2026-12-15-B-245-stage2b-preapproval-request.md`
  - 段階2B 承認・適用記録票: `docs/audits/2026-12-15-B-245-stage2b-approval-and-application.md` / `2026-12-15-B-245-stage2b-application-record.md`
  - 段階2B 追補承認票（P1-1 是正・再隔離）: `docs/audits/2026-12-15-B-245-stage2b-supplement-approval.md`
  - 旧系列（`20261215-020304JST`）の段階3パトロール D 判定（P1-1 指摘）: `docs/audits/2026-12-15-B-245a-stage3-independent-patrol.md`（履歴保存）
  - 最終系列の再パトロール結果: `docs/audits/2026-12-15-B-245a-stage3-independent-patrol-recheck.md`
  - 段階2B ロールバック記録票: `docs/audits/2026-12-15-B-245-stage2b-rollback-record.md`（初回）および本系列分は同票へ追記

## 1. 最終受入系列判定サマリ

- **RUN 台帳**: `C:/fugu-sandbox/b245a/evidence/run-ledger.json`（append-only、最終 SHA-256 `da2f8eaa11ec666569878f3dfe1edec87d88fbcee67e8facca5b9d4e522461aa`）
- 固定ソース/入力事前マニフェスト SHA-256: `6416beac87fd78b94332b9df1f1a47b9c2592e7582a703a6090f6139984bf6e3`（13342 行、対象 HEAD `a241d972f969632f58383b407791665952fa5243`）
- 入力 `SANDBOX_INPUTS_RO` 6 点事前マニフェスト SHA-256: `2b507cc8fbb509c55e00643841fa56abd6378802ddc0b4e52f7eb51c322444ae`
- 4 RUN 共通: exitCode=0、ETW EventsLost=0 / BuffersLost=0、ファイル/ネットワーク違反 0、Endpoint ownership issues 0、Job Object 残留 0、事前/事後/隔離内固定マニフェスト一致（13,342 行）、RO キャッシュ無効化警告 0。
- 台帳トップレベル `generatedAt` は初回作成時刻（初回 RUN 完了時）を示す（P2-5 注記）。
- `archiveFileCount` は `manifest-sha256.tsv` 自体を除く収載ファイル数（実体ファイル数は +1）（P2-4 定義）。

| runId | ケース | 判定 | exit | ETW EventsLost/BuffersLost | ファイル/ネットワーク違反 | Job 残留 | 隔離内同一性行数 | Endpoint サンプル (PS/fast) | 待受観測 | Endpoint 違反 | アーカイブ収載数 | アーカイブ manifest SHA-256 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| `suite-20261215-190937JST` | suite | **PASS** | 0 | 0 / 0 | 0 / 0 | 0 | 13342 | 52 / 997 | 7 | 0 | 94 | `2cda02d82e5bb23fe961f80e875e590c6ae6b8106c3eec9d9f443a946fc78ab0` |
| `jar-run1-20261215-190937JST` | jar1 | **PASS** | 0 | 0 / 0 | 0 / 0 | 0 | 13342 | 33 / 668 | 3 | 0 | 30 | `1c576f504272231ccbaf6be9413200f30c7236fd0d1e18cb0f1317bbc0daec28` |
| `jar-run2-20261215-190937JST` | jar2 | **PASS** | 0 | 0 / 0 | 0 / 0 | 0 | 13342 | 16 / 212 | 3 | 0 | 30 | `72500a0e060d1a85b637912b3d1ec07a4c34ce22f4e79c186812ca6592d2afaf` |
| `jar-run3-20261215-190937JST` | jar3 | **PASS** | 0 | 0 / 0 | 0 / 0 | 0 | 13342 | 18 / 243 | 3 | 0 | 31 | `82905f5db25cd66d60e7a016aeaf156f712d0cd6cd4a85cc54b2f7c6023bb4ca` |

### 1.1 `suite-20261215-190937JST`（単体回帰 suite）

- 実行書込根: `C:/fugu-sandbox/b245a/runs/suite-20261215-190937JST/`（テスト XML は非消去保持、アーカイブにも全件保存）。

| モジュール | クラス数 | テスト件数 | failures | errors | skipped |
|---|---|---|---|---|---|
| `:fugu-core-api:test` | 17 | 94 | 0 | 0 | 0 |
| `:fugu-life-core:test` | 9 | 124 | 0 | 0 | 0 |
| `:fugu-life:test` | 18 | 185 | 0 | 0 | 0 |
| `:fugu-core-plugin:test` | 27 | 120 | 0 | 0 | 0 |

- 合計 **71 クラス / 523 テスト・failures=0 / errors=0 / skipped=0**。`:fugu-core-plugin:test` は差分なし `--tests` 指定の **27/30 クラス（必須隔離回帰セット）**のみ実行し、除外固定 3 クラス（`PhaseAClaimOrchestrationEvidenceTest` / `PlayerdataPathsTest` / `UnifiedResourcePackHostTest`）の実行 0 件、27 クラスと 1:1 一致、合計 120 テストを確認。「Core 全件 PASS」とは記載しない。
- `:fugu-enchant-bridge:compileJava :fugu-enchant-bridge:compileTestJava` の実行および非 FAILED を Gradle 出力で確認（互換コンパイル確認のみ）。
- 明示 `N/A`: `verify-life-artifacts.txt`・4 JAR 実体・JAR 復元ラベル（suite ケース必須出力外、合格代用不可）。

### 1.2 `jar-run1/2/3-20261215-190937JST`（JAR 3 段階実バイト検証）

- 実行書込根: `C:/fugu-sandbox/b245a/runs/jar-series-20261215-190937JST/`（suite とは分離した専用系列根）。
- Run 1: 4 JAR すべて `EXECUTED`、`:fugu-life:verifyLifeArtifacts` `EXECUTED` PASS。
- Run 2: 4 JAR すべて `UP-TO-DATE`、`:fugu-life:verifyLifeArtifacts` `EXECUTED` PASS。
- Run 3: 新設 2 JAR（`:fugu-life-core:jar` / `:fugu-life:jar`）**`FROM-CACHE`**、既存無変更 2 JAR（`:fugu-core-api:jar` / `:fugu-core-plugin:jar`）実測 **`EXECUTED`**（`FROM-CACHE` 未実証を個別明記）、`:fugu-life:verifyLifeArtifacts` `EXECUTED` PASS。
- `verify-life-artifacts.txt`: 3 回とも `stageA/B/C PASS-CHECK-DONE`・`verdict: PASS failures=0`（21 SPI＋11 中核クラス＋両 `plugin.yml`＋contracts 実バイト照合 PASS、禁止プレフィックス 0）。

| runId | `:fugu-life-core:jar` | `:fugu-core-api:jar` | `:fugu-life:jar` | `:fugu-core-plugin:jar` | `:fugu-life:verifyLifeArtifacts` |
|---|---|---|---|---|---|
| `jar-run1-20261215-190937JST` | EXECUTED | EXECUTED | EXECUTED | EXECUTED | EXECUTED |
| `jar-run2-20261215-190937JST` | UP-TO-DATE | UP-TO-DATE | UP-TO-DATE | UP-TO-DATE | EXECUTED |
| `jar-run3-20261215-190937JST` | FROM-CACHE | EXECUTED | FROM-CACHE | EXECUTED | EXECUTED |

4 JAR 実体（Run1/2/3 で同一 SHA-256、アーカイブにも実体を保存）:

| 論理名 | 実測 archiveFile パス | サイズ (bytes) | SHA-256 |
|---|---|---|---|
| coreApiJar | `C:\fugu-sandbox\b245a\runs\jar-series-20261215-190937JST\build\fugu-core-api\libs\fugu-core-api-0.1.0-S0.jar` | 175281 | `3010b89c81f4e737256f2f4234d5d80b4027387fc035bf939fca0a776b30e2e4` |
| lifeCoreJar | `C:\fugu-sandbox\b245a\runs\jar-series-20261215-190937JST\build\fugu-life-core\libs\fugu-life-core-0.1.0-LIFE.jar` | 130261 | `c510b60a894af2ff47ef95c3cadb17b19b594113ce88f8cbfb5a4b94ff90e489` |
| lifeJar | `C:\fugu-sandbox\b245a\runs\jar-series-20261215-190937JST\build\fugu-life\libs\FuguLife-0.1.0-LIFE.jar` | 405044 | `1943c0bc0c0e0ec524a60a0989eae7d45c7ec7847fedd4942425d3a3ae8ebef6` |
| corePluginJar | `C:\fugu-sandbox\b245a\runs\jar-series-20261215-190937JST\build\fugu-core-plugin\libs\FuguCore-0.1.0-S3.jar` | 17790803 | `7e23a1c5572e48193bd7b3f27c6b1b473687a17c11b10d9b187ff5ff408f5c83` |

- 明示 `N/A`: テスト XML 全件（jar ケース必須出力外、合格代用不可）。

## 2. P1-1 是正：単一許可表（エッジ表）のループバック端点所有・役割検証

- 各 RUN で主体 B は以下を常時記録・判定し、`proofs/<runId>-endpoint-ownership.json`・`.jsonl`・`-fast-tcp-endpoint-monitor.tsv` として不変アーカイブへ保存した。
  1. **Job プロセス完全記録**: 1 秒毎に Job Object 所属 PID の `Win32_Process`（PID、親 PID、イメージ名、コマンドライン、実行パス、作成時刻）を記録し、役割を分類（`GRADLE_LAUNCHER` / `GRADLE_DAEMON` / `GRADLE_WORKER` / `LAUNCHER_CMD` / `IDENTITY_HASH_SCRIPT` / `CONSOLE_HOST`）。許可イメージは `java.exe` / `cmd.exe` / `conhost.exe` / `powershell.exe` のみ。Java は Gradle 3 役割（`gradle-gradle-cli-main` ランチャー、`GradleDaemon`、`GradleWorkerMain`）のみ許可。
  2. **待受・接続所有者表**: PowerShell サンプリング（`Get-NetTCPConnection` / `Get-NetUDPEndpoint`）に加え、主体 B の C# 高速モニタ（`iphlpapi GetExtendedTcpTable` を約 100ms 間隔、Job ハンドルから直接 PID 列挙）を併用し、短命なワーカー待受ポートも捕捉。TCP 待受は `127.0.0.1` かつ実機サービス 17 ポート以外のみ許可。UDP のワイルドカード待受（`::`）は Java Gradle 役割のソケットに限り許容し、ETW 上で当該ポートに非ループバック通信が 0 件であることを必須確認。
  3. **両端照合**: Job PID の確立済みループバック接続について、宛先ポートの待受所有 PID を照合し、Job 外 PID の待受へ接続した場合は即時違反。ETW の全ループバックポート対が「観測された Job 所有 TCP 待受ポート」に被覆されることを事後解析で必須判定。
  4. **即時停止**: 想定外イメージ、未分類 Java 役割、非ループバック待受/接続、実機 17 ポート待受/接続、Job 外待受への接続を検知した時点で `TerminateJob` し `FAIL`。
- **最終系列の結果**: 全 4 RUN で Endpoint 違反 **0**、即時停止 **0**、ETW ループバックポート対の未被覆 **0**。

| runId | 役割別プロセス数（記録） | Job 所有 TCP 待受ポート（観測） | ETW ループバックポート対（全被覆） | 許容ワイルドカード UDP（非ループバック通信 0） |
|---|---|---|---|---|
| `suite-20261215-190937JST` | CONSOLE_HOST=5, GRADLE_DAEMON=1, GRADLE_LAUNCHER=1, GRADLE_WORKER=4, IDENTITY_HASH_SCRIPT=1, LAUNCHER_CMD=1 | 54471, 55989, 56315, 63076, 63570 | 54471<->54472, 55989<->55993, 56315<->56327, 63076<->63084, 63570<->63578 | 2 |
| `jar-run1-20261215-190937JST` | CONSOLE_HOST=1, GRADLE_DAEMON=1, GRADLE_LAUNCHER=1, IDENTITY_HASH_SCRIPT=1, LAUNCHER_CMD=1 | 55880 | 55880<->55881 | 2 |
| `jar-run2-20261215-190937JST` | CONSOLE_HOST=1, GRADLE_DAEMON=1, GRADLE_LAUNCHER=1, IDENTITY_HASH_SCRIPT=1, LAUNCHER_CMD=1 | 62743 | 62743<->62744 | 2 |
| `jar-run3-20261215-190937JST` | CONSOLE_HOST=1, GRADLE_DAEMON=1, GRADLE_LAUNCHER=1, IDENTITY_HASH_SCRIPT=1, LAUNCHER_CMD=1 | 63299 | 63299<->63301 | 2 |

- 参考: `suite` では Gradle Worker（`GRADLE_WORKER`）4 プロセスを確認し、Daemon の複数エフェメラル待受ポート（5 ポート）を高速モニタで捕捉。全 5 対の ETW ループバックポート対が Job 所有待受ポートに被覆された。

## 3. P2 対応（前回パトロール指摘）

1. **P2-1 静的スキャン方法論**: `prepare-preflight.ps1` を内容走査へ修正。97 ファイルを走査し raw ヒット 6 件（すべて無害: `LifeDatabase.openConnection` ローカル SQLite 接続メソッド 3 行、`FuguLifePluginConnectionProofTest` の不在アサーション文字列 3 行）、真のネットワーク API 参照・呼出 **0 件**。記録 `audit/manifests/static-network-scan.json`（rawHitCount=6 / trueNetworkApiHitCount=0 / benignRawHits 6）。
2. **P2-2 WFP 実測ダンプ**: 隔離再適用時（`isolation-state-v3.json`、SID `S-1-5-21-3631633792-3511938818-1826089601-1009`）に WFP フィルタ **144 件**（従来 76＋受信 17 ポート×TCP/UDP×V4/V6 68 件）を登録し、`netsh wfp show filters` 実測ダンプ `audit/wfp-filters-dump.xml`（8006283 bytes、SHA-256 `909fda13f50890d8e74de7f101320710a5db0469cb84c79fce177ac779c58533`）を保存。記録 `audit/wfp-filters.tsv` SHA-256 `336895afdb9436b66083b7c4ae34a68657f57aacb79d670569f248600e85687c`。
3. **P2-3 受信側 17 ポート遮断**: 受信層（ALE_AUTH_RECV_ACCEPT V4/V6）に実機サービス 17 ポートの TCP/UDP 遮断フィルタ（weight 0x3000、ループバック許可 0x2000 より高優先）を追加。
4. **P2-4 `archiveFileCount` 定義**: 本票 §1 に明記（manifest 自身を除く収載数、実体は +1）。
5. **P2-5 台帳 `generatedAt`**: 初回作成時刻である旨を §1 に明記。
6. **P2-6 プロファイル記述**: 今回はプロファイルディレクトリ `C:\Users\fugu_sbx_a` は生成されず（`CreateProcessWithLogonW` flags=0）、適用記録に現状を記載。前回分はロールバック記録票に削除済みを記載。
7. **P2-7（到達不能重複ブロック）**: `LifeActivityService.java:383-422` の旧重複ブロックは固定ソース保護のため未変更（後続 Wave 保守バックログ）。

## 4. 隔離構成・プリフライト（再適用 v3）

- 隔離構成: 構成2（非 VM・ホスト OS 強制隔離、`B-Guest = N/A`）。適用状態 `audit/isolation-state-v3.json`、ログ `audit/logs/reisolate-*.log`・`finalize-reisolate.log`。
- 主体 A: ローカル非管理者 `fugu_sbx_a`（SID `S-1-5-21-3631633792-3511938818-1826089601-1009`、`BUILTIN\Users` のみ、Administrators 非所属）。LSA: `SeBatchLogonRight`＋`SeDenyNetworkLogonRight`＋`SeDenyRemoteInteractiveLogonRight`。
- NTFS ACL: 作業木・`inputs-ro` は Allow RX ＋ Deny `0x00010156`（SYNCHRONIZE 非包含）、`audit`/`evidence`/禁止 23 パスは Deny FullControl（継承）、`sandbox root`/`runs` はフォルダ自身に書込 Deny、`C:\Windows\assembly` は RX 許可。各実行根のみ Modify 許可。
- WinSta0 / Default デスクトップ: `fugu_sbx_a` SID へ最小 ACE（`0x103` / `0x41`）を追加。
- Windows Firewall `FUGU_B245A_SBX_*` 4 ルール（OUT_ALL / IN_ALL / SERVICE_PORTS_TCP / SERVICE_PORTS_UDP、SID SDDL 指定）。
- WFP 144 フィルタ（OUT/IN block-all 4、ループバック許可 4、OUT サービス 17 ポート 68、IN サービス 17 ポート 68）＋実測ダンプ保存。
- 開始/監視/終了: `CreateProcessWithLogonW`＋`CREATE_SUSPENDED`→Job Object（`KILL_ON_JOB_CLOSE`）→ETW セッション `FuguB245aSbxAudit`（Kernel-Process / Kernel-Network / Kernel-File keywords 0x1C00）開始証明→`ResumeThread`。終了時は「launcher 終了→Job PID 0 件確認→ETW 停止・解析→不変アーカイブ＆RUN 台帳固定→Job 解放」。
- プリフライト再実測（`audit/logs/preflight-probe-20261215-185534.log`）: WHOAMI `fugu_sbx_a`。作業木/inputs 読取可・書込拒否、audit/evidence/禁止パスすべて拒否、runRoot R/W 可、ループバック許可ポート可、8787/外部/LAN 遮断。

## 5. 経緯（透明性のため保持）

- 初回隔離（SID `...-1008`）の公式系列 `20261215-020304JST` はテスト 523 件・JAR・ETW 要約すべて PASS だったが、Patrol D が単一許可表のループバック両端所有・役割検知証跡不足を **P1-1** として指摘。当該系列は `audit/aborted-attempts/pre-p1-fix/` に README 付きで未改変保存した。
- P1-1 是正後の開発試行 `suite-20261215-190315JST` はテスト PASS だが、PowerShell 2 秒間隔サンプリングが短命 Worker 待受ポート 3 件を取り逃し Endpoint 被覆解析 FAIL。C# 高速 TCP モニタを追加し、`audit/aborted-attempts/p1-fix-dev-attempts/` に未改変保存した。
- 本最終系列 `20261215-190937JST` は上記是正と再隔離（SID `...-1009`、WFP 144 フィルタ＋ダンプ）後の公式系列であり、4 ケースすべて PASS・Endpoint 被覆 100%。

## 6. 境界・未検証・固定保全

- 本 RUN は単体・隔離基盤のみ。実サーバー・実クライアント・既存プラグインサービス登録・実経済/台帳・実ワールド・実通信は未接続・未実行（実作用合格ではない）。
- `pins.json`、凍結 3 文書、旧原本、`LifeDatabase.java` DDL、検証スロット (`slot-1/2/3`)、本番サーバー、本番プレイヤーデータ、秘密情報、人 OP 名には未接触。
- 追跡変更は `settings.gradle.kts` の 2 行追加のみ。許可外未追跡ファイル混入 0（未追跡はすべて許可済み新規モジュール・`docs/audits/2026-12-*` 証跡文書）。
- 注記（再パトロール P2 反映）: 固定マニフェスト `6416beac...` は最終系列 RUN の事前・事後・隔離内で完全一致（13,342 行）。最終 RUN 完了後、Subject C が監査文書 4 件（本 `2026-12-15-B-245a-stage3-run-evidence.md`、`2026-12-15-B-245-stage2b-application-record.md`、旧パトロール票 `2026-12-15-B-245a-stage3-independent-patrol.md` 冒頭注記、`2026-12-15-B-245-stage2b-rollback-record.md` への追記）を更新し、新規に再パトロール票 `2026-12-15-B-245a-stage3-independent-patrol-recheck.md` を作成した。現在の作業木でマニフェストと差分があるのはこれら監査文書のみである（ソース・設定・固定入力・凍結文書は不変）。
- 注記（再パトロール P2 反映）: ETW プロセスイベントが捉えた Job 所属 PID 数（suite 16 / jar 各 8）は、1 秒毎のプロセス概要記録の件数（suite 13 / jar 各 5）より各 RUN 3 件多い。内訳は短命な `cmd.exe`×2 と `conhost.exe`×1 で、すべて許可イメージ・非 Java・待受なし・ETW ネットワーク違反 0 に含まれる（概要記録は 1 秒未満で終了したこれらを補足記録できなかったもの）。
- 注記（再パトロール P2 反映）: suite の `GRADLE_DAEMON`（pid 32236）の `executablePath` は 1 件空欄だが、`commandLine` 先頭に完全パス（`C:\fugu-sandbox\b245a\inputs-ro\jdk-25\bin\java.exe`）があり役割判定・隔離検証は成立している（将来版でコマンドライン先頭からの補完を推奨）。
- OS 隔離設定は最終系列の独立再パトロール完了後（2026-12-15 19:25〜19:28 JST）に完全ロールバック済み（アカウント・LSA 権限・WFP 144 フィルタ・Firewall 4 ルール・WinSta0/Default ACE・全 NTFS ACE 除去、検証残存 0。`docs/audits/2026-12-15-B-245-stage2b-rollback-record.md` §4 に記録）。

