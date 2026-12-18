# B-234b ゲート 2（専用自己完結ハーネス）実施計画

- **作成日**: 2026-12-15
- **親計画**: [B-234b-FUGU-TV-PAPER-PLUGIN.md](B-234b-FUGU-TV-PAPER-PLUGIN.md) v11 §3.3 ゲート 2
- **詳細設計**: [../audits/2026-12-13-B-234b-design.md](../audits/2026-12-13-B-234b-design.md) §6.3
- **承認**: 承認③ 受領済み（2026-12-15 ユーザー「1A」＝選択肢 1・**方式 A**）
- **状態**: **完了（2026-12-16）** — ハーネス 3 ファイル実装・`-SelfTest` 94/94 PASS・独立パトロール Round 6 全 4 体 `P0=0 / P1=0`（記録: [../audits/2026-12-13-B-234b-gate2-patrol.md](../audits/2026-12-13-B-234b-gate2-patrol.md)）・本コミット後の clean HEAD で最終マニフェスト `build/fugu-tv-artifacts.json` を固定（実 Paper 起動 0・試験資金給付 0・実 FW 変更 0・共有スロット/共有スクリプト接触 0）

## 1. 目的と境界

ゲート 3（実機 5 起動）で使う専用自己完結ハーネス 3 ファイルを作成し、ダミー依存のみの `-SelfTest` 全 PASS と、ゲート 2 末尾の最終 clean HEAD 固定（`build/fugu-tv-artifacts.json`）までを完了する。

- **編集対象（新規 3 ファイルのみ）**
  1. `distribution/scripts/stage-tv-verify.ps1`
  2. `distribution/live-test/scenarios/b234b-fugu-tv.mjs`
  3. `distribution/live-test/overlays/b234b-tv-verify-purchase.yml`
- **禁止**: 既存共有スクリプト（`live-test.ps1` / `run.mjs` / `config-swap.mjs` / `fugu-coord.ps1` / `stage-prod-26.2.ps1` / `build-unified-resourcepack.ps1`）の改変、ハーネスからのそれら呼出（0 呼出）、共有スロット `slot-1..3` 書込、実 Paper 起動、資金給付、`main` 変更、本番接触。
- **端末外遮断方式**: **方式 A（隔離合格モード）**。UAC は実機実行時にユーザーへ事前確認する。ゲート 2 の `-SelfTest` は FW 変更をダミー化（実 FW 非接触）。

## 2. 成果物の内部契約

### 2.1 `stage-tv-verify.ps1` のモード

| モード | 用途 | 実 Paper |
|---|---|---|
| `-SelfTest` | ダミー依存のみの全異常経路立証（`%TEMP%\fugu-tv-selftest-<guid>` のみ） | 0 |
| `-FinalizeManifest` | ゲート 2 末尾の clean HEAD 単一来歴 `build/fugu-tv-artifacts.json` 固定 | 0 |
| `-Run`（ゲート 3 用・本計画では実走しない） | 4 環境 5 起動の通し実行 | ゲート 3 承認後のみ |

### 2.2 PowerShell ⇄ Node の受け渡し契約

`stage-tv-verify.ps1` は各起動で以下を環境変数＋`launch-context.json` で `b234b-fugu-tv.mjs` へ渡す。

- `B234B_STAGE_REAL_PATH`, `B234B_OUTER_RUN_ID`, `B234B_STAGE`, `B234B_BOOT_LABEL_OR_PHASE`, `B234B_LAUNCH_NONCE`
- `B234B_EXPECTED_BOOT_INSTANCE_ID`, `B234B_DEPLOYMENT_ID`, `B234B_PAPER_PID`
- `B234B_RCON_HOST=127.0.0.1`, `B234B_RCON_PORT=25578`, `B234B_GAME_PORT=1126`
- `B234B_EVIDENCE_DIR`, `B234B_SCENARIO_BUDGET_MS`, `B234B_ISOLATION_MODE=A|B`
- `B234B_BOT1=fugubot1`, `B234B_BOT2=fugubot2`
- `B234B_RCON_PASSWORD`（PS が起動ごとに生成する RCON パスワード。Node は RCON 認証専用とし、証拠・ログ・報告へ出力しない）
- `B234B_HARNESS_SCRIPT`（`stage-tv-verify.ps1` のフルパス。Node は `-VerifySocketOwnership` 子プロセス呼出先としてのみ使用する）
- restart-check 時追加: `B234B_T0_SHA256`, `B234B_T1_SHA256`（**Round 2 固定契約**: いずれも 64 hex の `plugins/FuguTv/tv.db` の SHA-256 であり、`snapshot-T0.json` / `snapshot-T1.json` に記録された同エントリの値。`launch-context.json` の `t0Sha256` / `t1Sha256` も同値を指す。スナップショット**ファイル**自体の SHA-256 ではなく、スナップショット全体の等価比較は従来どおり `protected-snapshots-manifest.json` の `t0EqT1EqT2EqT3` で別途実施する）
- 出力: `<evidence>/scenario-result-<label>-<launchNonce>.json`（`writeReport` 使用）

`assertTargetOwnershipBeforeConnect` は PowerShell 側（`Get-NetTCPConnection` + `Get-CimInstance Win32_Process`）で実装し、Node 側は起動直前に `stage-tv-verify.ps1 -VerifySocketOwnership -Json` を子プロセスとして 1 回だけ呼ぶ（共有スクリプト 0 呼出）。

#### 固定契約（ゲート 2 Round 1 修正・PS⇄Node）

- **子プロセス呼出**: `powershell.exe ... -File <B234B_HARNESS_SCRIPT> -VerifySocketOwnership -Json -Port <1126|25578> -PaperPid <pid> -ExpectedBootInstanceId <id> -LaunchNonce <nonce> -DeploymentId <dep>`
- **子プロセス戻り JSON**: `ok`, `mode`, `port`, `freshnessMs`, `freshnessLimitMs`, `owningProcess`, `expectedProcess`, `localAddress`, `wildcardCount`, `stageRealPath`, `errors` を必ず含める。鮮度上限は 2,000ms 強制。必須入力欠落・PID 解決不能・Java/Node 実パス解決不能・鮮度超過・宛先不一致・wildcard>0 はすべて `ok=false`（fail-closed）。
- **`socketSessions` 契約**（scenario-result の記録配列名は `socketSessions` とし、旧名は使用しない。各要素）:
  `{socketSessionId, role:"rcon"|"bot1"|"bot2", host, port, localAddress, localPort, remoteAddress, remotePort, connectStartedAtEpochMs, monitorAttachedAtEpochMs, connectedAtEpochMs, closedAtEpochMs, plannedClose:bool, regated:bool, unexpectedClose:bool}`
- **PS 側 `socketSessions` 検証**: 非空・各時刻が非 null・`connectStartedAtEpochMs <= monitorAttachedAtEpochMs <= connectedAtEpochMs`・`remoteAddress=="127.0.0.1"`・役割とポートの一致（rcon=25578、bot1/bot2=1126）・`unexpectedClose==false`・同一役割の 2 セッション目以降は `regated==true`。いずれか違反は不合格。

#### 固定契約（ゲート 2 Round 2 修正・PS⇄Node 両側同一）

- **T0/T1 SHA の意味統一（上記 §2.2）**: `B234B_T0_SHA256` / `B234B_T1_SHA256` と launch-context の `t0Sha256` / `t1Sha256` は **`plugins/FuguTv/tv.db` の SHA-256（スナップショット T0/T1 に記録された値・64hex）**。PS は snapshot 内の当該エントリ SHA を設定し、欠落・非 64hex の場合は起動しない（fail-closed）。スナップショット全体の等価比較は `protected-snapshots-manifest.json` の `t0EqT1EqT2EqT3` で別途実施する。
- **方式 A FW の起動単位適用（Round 2 固定）**: 各起動ごとに「適用 → 検証（`Test-TvIsolationVerdict` のルール部分）→ 証拠 B 判定（`receiptB` の `outboundIsolationVerdict`）→ 当該起動のルール削除 → 再列挙 0 件確認 → 次起動で再適用」を通しで行う（`-Run` の 5 起動を通しで扱う構造でも起動単位で適用/除去する）。各起動の証拠 B `firewallRestoredOrNotApplied` は、起動内で実際に適用→削除され再列挙 0 件となった場合のみ実測 `true`。方式 A でない場合（方式 B）は `notApplied` として `true`（適用なし・再列挙 0 件で実測）。
- **点④直接検査（`Test-TvFourPointStop`）**: 証拠 B に対し `exitCode==0`・`forcedKill==false`・`nodeExitCode==0`・`firewallRestoredOrNotApplied==true`・`outboundIsolationVerdict`（方式 A: `VERIFIED_PASS`／方式 B: `OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION`）を直接検査項目として必須化する。

#### 固定契約（ゲート 2 Round 3 修正・PS 側）

- **初回 `/tv admin status` の実出力キー**: プラグイン実出力（`bootInstanceId`/`launchNonce`/`releaseChannel`/`verifyHarnessCompiled`/`dbMode`/`startupRecoveryPhase`/`shutdownPhase`/`shutdownWinner`/`unresolvedCoreCallsRemaining`/`trackedActiveOpsRemaining`）を厳密照合する（`Test-TvFirstStatusIdentity`）。`paperPid`/`deploymentId` は status に出力されないため、`paperPid` は boot-identity 実測＋OS 所有観測、`deploymentId` は boot-identity＋launch-context で担保する。
- **方式 A FW の順序と原状記録**: 起動単位で「適用（内部検証含む）→ 判定（`verdict`/`receiptB` 判定オブジェクト）→ 当該起動ルール削除→再列挙 → receiptB 書出」を実施し、起動前件数 `firewallRuleCountBeforeLaunch`・状態 `firewallApplicationState`（方式 B は `notApplied`）・削除後件数 `firewallRuleCountAfterRemoval` を原状マニフェスト（`pre-run-originals-<id>.json`）と証拠 B（receiptB）の同一欄へ実測記録し、点④で起動前 0・削除後 0・状態一致を直接検査する。
- **IPv6 カバー範囲**: `RemoteAddress` の IPv6 合格トークンは全範囲 `::2-ffff(:ffff){5,7}` 形式のみ。部分範囲・単一アドレスは不合格。
- **stop の計画的終端**: `stop` パケット送信済みセッションは、サーバーが sentinel 前に閉じても計画的終端（`plannedClose=true`/`unexpectedClose=false`）。送信前の切断は従来どおり予期せぬ切断。
- **方式 B の verdict**: 四点不成立時は `FAIL` を優先表示し、限定観測値は `outboundIsolationVerdict`/`limitedObservation` 結果欄に残す。
- **T1 ACL**: restart-check の T1 時点でデータ領域（`plugins\FuguTv`）の ACL を `t1-acl-assessment.json` へ記録・照合する（現行ユーザー書込可、他ユーザー（Everyone/Users 等）書込不可）。
- **fail-closed 境界**: 協調スナップショットはファイル不在のみ `null`（存在下の解析失敗は開始拒否）、JDK 前提不一致・ロック取得失敗は `RUN_REFUSED`（exit 2）、原子的書出は `File.Replace` のみ（読戻し失敗時は不良マニフェストを隔離/削除して終了）、起動予算は finally 完了後に再判定する。

#### 固定契約（ゲート 2 Round 4 修正・PS 側）

- **T1 ACL の `currentUserWriteAllowed`**: 現行ユーザー名または現行ユーザー SID の一致時のみ真。SYSTEM/Administrators は他ユーザーに数えないだけであり、`currentWrite` を立てない。書込相当トークン（`DeleteSubdirectoriesAndFiles`/`ChangePermissions`/`TakeOwnership`/`WriteAttributes` 等）と、同一主体への Deny による無効化も判定に含める。
- **IPv4/IPv6 `RemoteAddress`**: IPv4 は完全範囲トークン（`0.0.0.0-126.255.255.255`/`128.0.0.0-255.255.255.255`）の厳密一致のみ。IPv6 の `::1` トークンはカバー範囲と併存しても無条件不合格。
- **T0/T1 64hex の起動前検証**: T0 捕捉直後と T1 preHook（Paper 起動前）で tv.db エントリ SHA の 64hex・一致を検証し、不備は起動前に中断する。
- **JSON配列保持**: 原子的書出と深い複写は `ConvertTo-Json -InputObject` を使い、1要素配列・空配列（`[]`）・単一オブジェクトの形を保持する。
- **初回 status の期待値**: 起動直後は `shutdownPhase=RUNNING`/`shutdownWinner=NONE`/`unresolvedCoreCallsRemaining=0`/`trackedActiveOpsRemaining=0` を必須とし、`releaseChannel`/`verifyHarnessCompiled`/`startupRecoveryPhase` は起動種別プロファイル（general=`wave2a-general/false/READY_NORMAL`、verify main=`wave2a-verify-only/true/READY_NORMAL`、restart-check=`wave2a-verify-only/true/READY_READONLY`）と必須照合する。停止前RCONの直前ゲートでも boot-identity/launch-context の照合を行う。
- **協調lease実スキーマ**: lease は `serverPort`/`rconPort`/`expiresAt`（statusなし）で判定する。期限切れは競合なし、期限欠落・解析不能は競合として扱う（fail-closed）。
- **計測失敗と0件の区別**: CIM/FW列挙の失敗は例外として伝播し、0件とみなさない（呼出側は不合格/開始拒否）。
- **trio再同期・1020秒**: 退避trio（`isolation-verdict.json`/`budget.json`/`.fugu-tv-run-ownership.json`）の再書出時は3点全てを両側同期する。restart-check後に1020秒超過を検出したら即中断し run2 へ進まない。起動内 `budget.json` は finally 後経過で常時更新する。

#### 固定契約（ゲート 2 Round 5 修正・PS 側）

- **FW列挙の0件と失敗の区別**: `Get-TvFirewallRulesForPrefix` は全件列挙（`-ErrorAction Stop`）＋ローカルprefix絞り込みとし、正当な0件（該当なし）は `@()`、権限/プロバイダ等の失敗は例外伝播する。footprintのFW件数も列挙失敗時は `-1`（計測不能）として不合格側に倒し、0件と混同しない。
- **方式B終了コード**: 方式Bのexit 4はpost-finally正常経路でのみ確定する。finally/post-finallyで予算超過等のFAILが確定した場合は、内部エラー(3)を除き必ず exit 2 とする。
- **計測失敗のfail-closed**: `Get-NetTCPConnection` 列挙失敗は例外伝播し、参加ソケット観測・停止後 `tcp*Closed` 判定を不合格側へ倒す。緊急停止証跡の列挙失敗とViaログの読取失敗は `-1` として不合格側へ倒し、0件扱いしない。
- **prepare-shutdown polling**: 期限は停止準備15秒予算に揃えて15秒とする。
- **退避対象**: `coord-snapshot.json` を退避（ArchiveDir複写）対象に含める。
- **稼働JAR厳密集合**: 配置後 `plugins\` の実JAR集合は期待6本と完全一致（余剰なし）を検査する。
- **stop直前ゲートの再読込**: 停止前identityゲートはメモリ値でなく、boot-identityファイルと `launch-context.json` をdiskから再読込して照合する。
- **予算期限の導出**: `deadlineSum` は `LaunchDefs` の `fixedDeadlineSec`/`sharedWindowSec` から導出して検算する（ハードコードしない）。起動内 `budget.json` のpost-finally再書出失敗はエラーとして記録する。
- **Finalize名称集合**: 本番経路（依存50本）では成果物4 JAR名と依存50本の名称集合が期待集合と一致することを検証する。

#### 固定契約（ゲート 3 Fix-G3-A 修正・PS⇄Node⇄verify JAR）

- **T1 書込元帰属**: restart-check の T1 時点では全 java/node 0 を要求しない。書込候補は「現プロセス＋祖先＋子孫の自ツリー外」かつ「保護対象（stageRoot / runRoot / repoRoot / archiveDir 設定時）のいずれかを commandLine が参照する」プロセス、または commandLine 不明（空）で無関係と証明できないプロセス（fail-closed）。候補が 1 件でもあれば起動前に不合格とし、judge できない列挙失敗は例外で伝播する。commandLine が判明し保護対象を参照しない外部 java/node は不合格にせず、証跡 `evidence\restart-check\t1-writer-check.json`（`checkedAtEpochMs` / `totalJavaNodeObserved` / `selfTreePids` / `writerCandidates` / `unrelated` / `protectedPaths`）へ記録のみとする（共有 PC の他セッションの無関係プロセスは正当な活動として扱う）。T0==T1 保護スナップショット照合は従来どおり維持する。
- **RCON ログミラー**: `/tv verify` のコンソール（RCON 含む）宛メッセージは verify JAR 内で Bukkit ログへもミラー出力する（元の sender への送信は従来どおり1回のみ。プレイヤー宛はラッパーなしで従来どおり）。RCON 応答はブロッキング実行直後のバッファのみを返すため、非同期の verify 応答は RCON クライアントへ届かず、ログ（`logs/latest.log`）経由でのみ観測できるため。
- **Node 成否判定**: PS はNode起動直後に `.Handle` を取得して終了後の `.ExitCode` を正しく取得し、`scenario-result` の `pass` が真でない場合・`failures` が空でない場合・`cleanup.unclosedSocketSessionIds` が空でない場合は不合格とする。Node は `main()` 解決後に `process.exit(process.exitCode ?? 0)` で即終了し（`--self-check` は従来の exitCode 終了）、mineflayer タイマーによる残留を防ぐ。
- **Paper spam上限（検証使い捨てステージ限定）**: ステージ内 `config\paper-global.yml` の `spam-limiter.incoming-packet-threshold: 1500` / `recipe-spam-limit: 200` / `tab-spam-limit: 1500` へ緩和する（mineflayer Botの短時間集中送信による誤切断回避のため）。`config\paper-global.yml` は起動別原状マニフェスト（`$targetRels`）対象とし、元不在時は停止後に削除して原状復元する。
- **起動時外部通信の抑止（検証使い捨てステージ限定）**: 隔離判定で接続試行自体を不合格としないため、ステージ内でのみ Paper `update-checker.enabled: false`、bStats（`enabled: false`・固定ダミーserverUuid・`logFailedRequests: false`）、faststats（`enabled=false`/`debug=false`/`submitAdditionalMetrics=false`/`submitErrors=false`）、ViaVersion `check-for-updates: false`、Vault `update-check: false` を書出す。いずれも原状マニフェスト（`$targetRels`）対象とし、停止後に復元する。隔離判定の参加ソケット観測は、接続直前の一時的な `Bound` 状態行（0.0.0.0間）を除外する（確立済みソケットのみを判定対象とする）。

#### 固定契約（ゲート 3 Fix-G3-H 修正・PS⇄Node）

- **方式 A ファイアウォール program の実パス解決**: 起動プロセス同一性（正規化した論理パス。`RunCtx.javaExe`/`nodeExe`、WMI `ExecutablePath` 照合、Node への環境変数受け渡し）とは別に、方式 A のファイアウォール `program=` はカーネルの実イメージパスへ解決して適用・検証する。`Resolve-TvRealProgramPath`（`GetFinalPathNameByHandle` で junction/symlink の祖先を最終実パスへ解決し `\\?\` 接頭辞を剥がして正規化、存在しないパスは例外で fail-closed）で解決した同一リスト（`expectedFwPrograms`）を `Add-TvFirewallBlockReal` による適用と `Test-TvIsolationVerdict` による検証の両方に用いる。存在しない・解決不能のプログラムパスで起動しない。
- **ブート待ちソケット採取を含む非ループバック 0 判定**: `boot-identity` 待ち期間中の参加ソケット採取（boot-wait。コミット `a7a9bfef`）も含めて蓄積した参加ソケットを最終判定に用い、非ループバック接続が 0 件であることを要求する（起動直後の短命な外部接続も見逃さない）。
- **方式 A 実行シードのオフライン起動ブートストラップ事前配置**: 方式 A で実行するシードには Paperclip のオフライン起動用ブートストラップ成果物（`cache/mojang_26.2.jar`、`libraries/`、`versions/`）を `seed-manifest.json` 付きで事前配置し、起動時の外部ダウンロードを発生させない（シード検証で manifest どおりの配置を起動前に確認する）。
- **Node 致命エラーの同期 stderr 出力**: `writeReport` 失敗時と `main()` の致命的例外時は、直後の `process.exit` で非同期出力が消失しないよう `fs.writeSync(2, ...)`（末尾改行付き）による同期 stderr 出力を行う。成否挙動と report スキーマは不変。

#### 固定契約（ゲート 4 Fix-H 修正・PS 側：B-238 claim 台帳）

- **検証ステージ専用の外部台帳パス**: マージ後 main の B-238 では `FuguCorePlugin.resolveLedgerPath()` が JVM システムプロパティ `fugu.core.restore.ledger.path`（または config `claim-proofs.external-ledger-path`）を要求し、未設定だと `/fugu claim` が fail-closed（受取停止）になる。その保護は無効化せず、本ハーネスは各 Paper 起動で `-Dfugu.core.restore.ledger.path=<runRoot>\.claim-proofs-ledger\<stage>\restore-ledger.jsonl` を渡す。パスは deployment（stageRoot）外かつ runRoot 配下で `ExternalRestoreLedgerStore.isExternalPath` を満たし、同一ステージ（`verify-run1` main／restart-check）は同一パスを再利用・別ステージは別パスとし、起動前に親ディレクトリを作成する。台帳は runRoot 配下のため `-CleanupStale` で消え、原状復元 `$targetRels` は変更しない。

### 2.3 `-SelfTest` 立証マトリクス（設計 §6.3 行617 の全項目）

1. 禁止経路（共有スクリプト名の呼出検出・共有スロットパス書込検出で即失敗）
2. 3 層排他ロック（`runner.lock` / `port-1126-25578.lock` / `<stage>\.verify-stage.lock` の二重取得失敗）
3. `gitWorktreeDirty` 不一致・最終 clean HEAD／4 JAR／検査 A/B 対象 2 JAR／依存構成／ハーネス 3 ファイル SHA-256 不一致
4. JDK/Node 実パス不一致
5. 2 系統起動意図混在＆`boot-identity` 非循環検証失敗
6. 全ソケット直前 OS 所有不一致／鮮度 > 2,000ms／開設瞬間監視途切れ／予期せぬ切断の再接続拒否／計画再接続の再ゲート（Round 2: 再ゲート必須判定を純関数 `Test-TvPlannedReconnectRegate` 化し Node セッション／親 RCON セッション検証経路で実配線。親 RCON の `monitorAttachedAtEpochMs` は実測時刻とし、例外時は `unexpectedClose` を実測記録する。`localPort` 必須検査含む）
7. `FuguCore` 報酬 8 キー実効値不一致（Round 2: 初回 status の `dbMode` を起動種別別期待値 general=`rw_normal`／verify main=`rw_verify_main`／restart-check=`ro` と完全一致照合）
8. 起動別原状復元（元ファイル不在含む）不一致（Round 2: 起動ごとに `<evidence>/pre-run-originals-<id>.json` を永続化し、復元照合と突合する）
9. 4 点同時成立停止証跡欠落または `unresolvedCoreCalls > 0` 時の再利用・削除停止（Round 2: 証拠 A/B の数値フィールド欠落・非数値は fail-closed。`prepare-shutdown`／`stop` 送信前に緊急停止証跡 0 件を必須化。点④へ `exitCode==0`・`forcedKill==false`・`nodeExitCode==0`・`firewallRestoredOrNotApplied==true`・`outboundIsolationVerdict` の直接検査を追加。40 分超過時は verdict/ownership 書込前に最終経過チェックし、書込後に跨いだ場合は `completed=false` で再書込みする）
10. 名前付きパイプ HMAC 異常
11. 退避読み戻し失敗時の非削除
12. `-CleanupStale` 不明時非削除
13. 方式 A/B 判定分離（方式 B は `OUTBOUND_ISOLATION_UNVERIFIED_LIMITED_OBSERVATION` で隔離合格に昇格しない。Round 2: 方式 B の終了コードは **4**＝限定観測（隔離合格ではない）。方式 A の FW は起動単位で適用→検証→証拠 B 判定→削除→再列挙 0 件確認→次起動で再適用し、`RemoteAddress` は `::1` を含まず非ループバック IPv6 範囲をカバーするトークンを必須とする。退避（ArchiveDir 複写）前に累積秘密（起動ごとの RCON パスワード・パイプ秘密・トークン）で元証跡をスキャンし、検出時は退避を中止する）

## 3. 分担（ファイル非重複）

| レーン | 担当 | 対象 |
|---|---|---|
| H1 | `meta/muse-ember-1.1#max` | `stage-tv-verify.ps1`（モード骨格・ロック・マニフェスト照合・復元・証拠 A/B・`-SelfTest`・`-FinalizeManifest`） |
| H2 | `meta/muse-ember-1.1#max` | `b234b-fugu-tv.mjs`（自己完結 RCON・ソケット開設瞬間監視・4 環境シナリオ・期待表） |
| H3 | `meta/muse-ember-1.1#max` | `b234b-tv-verify-purchase.yml`（物理封止 7 キー反転 overlay）＋ H1/H2 のレビュー補助（書込なし） |

H1 と H2 は §2.2 の契約にのみ依存し、相互ファイルを編集しない。

## 4. 受入基準

1. `-SelfTest` 全 PASS（`%TEMP%` 完全隔離・実 Paper 0・実ポート 0・共有スロット 0）。
2. ハーネス領域 独立パトロール（新規セッション Read-Only・異種モデル混成）で `P0=0 / P1=0`。
3. ゲート 2 末尾: パトロール追記コミット後の clean HEAD で
   `:fugu-tv-core:test :fugu-tv:test :fugu-tv:check :fugu-core-plugin:jar :fugu-villager-bridge:jar :fugu-tv:jar :fugu-tv:verifyJar --rerun-tasks --no-daemon` を実行し、
   `build/fugu-tv-artifacts.json`（4 JAR・検査 A/B 対象 2 JAR・`verifyIsolationRuntimeDeps`・ハーネス 3 ファイル SHA-256・`finalCleanHeadSha`）を固定。
4. 実 Paper 起動 0・資金給付 0・共有スクリプト改変 0 を証跡で明示。

## 5. 非対象（ゲート 3 以降）

- 実 Paper 5 起動、非 MOD 2-Bot 実測、試験資金給付、方式 A の実 FW 適用、4 点同時成立停止証跡の実測、`本作業枝 → main` 統合。
