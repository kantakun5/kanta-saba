# B-296 L5 メモ（ClientBot 登録・real-client-test.ps1 検証基盤）— 2026-12-20

- 担当: L5 基盤側（`FuguClientBotMod` 登録＋`real-client-test.ps1` 新シナリオ配線）。シナリオ本体 `UiOverlapWave1BotScenario.java` は並列 L5A 担当の新規作成であり、本メモはその契約側（PS が渡すもの／PS が要求する report 側フィールド）の記録である。
- 正本: 追補 §8・§13.3・§14.4・§15.4・§16.4・§17.4・§18.2・§19.3・末尾 Dot 補記 1〜3、r9 §2.6・§2.7、承認記録、L3 メモ（必須代表 HUD 7 本の実観測は bot/L6 側の責務。PS ゲートは report 側の自己判定＋下記追加ゲートで担保する）、L4 配線メモ。
- 本メモは検証結果ではない。実クライアント実行・テスト実行・Gradle ビルドは本レーンでは実施していない（PS は構文パースのみ確認。コンパイル確認は指揮官が L5A 本体と合わせて最終実施）。

## 1. 変更内容（本レーン）

| ファイル | 変更 |
|---|---|
| `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FuguClientBotMod.java` | `ui-overlap-wave1` 分岐を `voice-input-settings-ui` の後・既定フォールバック（CombatP1）の前に追加のみ。コンストラクタ `(scenario, outDir, host, port, user)`、`END_CLIENT_TICK`→`onEndTick`、`DISCONNECT`→`onDisconnect(client)`。既存分岐は不変 |
| `distribution/scripts/real-client-test.ps1` | 新シナリオ `ui-overlap-wave1` の配線を追加（§2〜§5）。既存シナリオの挙動・`Write-SummaryJson` レガシー形式・timeout 既定は不変（新規コードは全て新シナリオ条件付き） |
| `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/client/B296L5ScriptContractTest.java` | 新規ソース契約テスト（未実行）。Mod 登録・PS 配線の文字列契約のみ。PS 自体は実行しない |
| 本メモ | 新規 |

触っていない: `UiOverlapWave1BotScenario.java`（L5A）、production ソース、`docs/STATUS.md`・`NEXT-CONTEXT.md`、`build.gradle.kts`、既存シナリオ。

## 2. runId・timeout・env 配線

- 正規 runId は PS 既存の `$runId`（`yyyyMMdd-HHmmss-<slot>-p<PID>`）。生成時に `$script:B296RunId` へ複写し、`startedAt` はスクリプト開始直後の ISO UTC（`$script:B296StartedAt`）。
- HEAD の独立固定: runId 生成直後（起動前）に `Invoke-B296CaptureGitHead` が読取専用で `git -C $Root rev-parse HEAD` を取得して `$script:B296Head` に固定し、`git -C $Root status --porcelain` から起動前 dirty 有無（`worktreeDirtyBeforeLaunch`）も記録する。最初の成功キャプチャだけが固定され（スナップショット時に未取得なら再試行する）、`candidate-modules.json` の `head` と summary の `head` に記録する。取得失敗時は `$script:B296HeadError`（summary の `headError`）を残し、当該シナリオのゲートで不合格に倒す（既存シナリオには影響しない）。
- 起動前に `$env:FUGU_BOT_RUN_ID = $script:B296RunId` と `$env:FUGU_BOT_CANDIDATE_MANIFEST = <EvidenceDir>/candidate-modules.json`（絶対パス）を設定する。両経路（direct java の `Start-Process java @argfile`／Gradle `runClientBot`）とも本 PS プロセスから環境を継承する（既存 `FUGU_BOT_OUT` と同じ経路。peer 経路でも main client 起動前に設定済みになる）。
- 互換チャネル: `New-ClientBotArgFile` は新シナリオ（または `FUGU_BOT_RUN_ID` 設定時）に `-Dfugu.bot.runId=<runId>` トークンを追加する（`-Dfugu.bot.runId=<B248>` の既存トークンの後ろ＝同値が優先される順序）。env が正規チャネル、-D は互換。
- PS timeout 既定: `-TimeoutSec` 未指定かつ既定 180 のときのみ当該シナリオは 600 秒（bot hard timeout 540,000ms より大きい）。明示指定は尊重する（短すぎる明示指定は §5 の hardTimeout ゲートで不合格になる）。
- 検証時は `botUser=fugubot1` のみ許可（他は REFUSAL で起動前に終了）。
- `FUGU_BOT_RUN_ID`／`FUGU_BOT_CANDIDATE_MANIFEST` は finally で環境から除去する（既存の `FUGU_BOT_OUT` 等と同じ扱い）。

## 3. 候補スナップショット（candidate-modules.json）

- 新シナリオでは単体（single-client）経路でもクライアント起動前に `Invoke-BuildClientBotLaunchSpec`（`writeClientBotLaunchSpec`）を実行し、その `classpath` 全エントリを起動前にハッシュ化して `<EvidenceDir>/candidate-modules.json` を書く（実行前スナップショット＝独立。起動直後記録の fallback は作らない）。生成失敗時は `$script:B296CandidateError` に記録したうえで例外を投げて起動を中止する（summary の `candidate.error` に残る）。
- スキーマ: `{schema:1, runId, head, source:"pre_launch_launch_spec", entries:[{pathHash, sha256, kind, label}]}`。`kind` は `dir|jar|file`。`label` は絶対パスを含まない末尾最大 3 セグメント（L5A bot の actual label と同規約。照合は pathHash 優先で label は補助）。`head` は左記 HEAD 固定値（未知フィールドは L5A パーサが無視するため互換）。
- ハッシュ規約（L5A の `report.moduleAudit` 照合と一致させること）:
  - ファイル/JAR: バイト列の SHA-256 hex 小文字。
  - ディレクトリ: 再帰全通常ファイルを相対パス（`/` 区切り）ordinal 昇順にソートし、`relPath + "\n" + fileSha256 + "\n"` を UTF-8 連結して SHA-256（hex 小文字）。PowerShell は `[Text.Encoding]::UTF8.GetBytes` と `System.Security.Cryptography.SHA256` を使用（`Get-B296EntrySha256`）。
  - `pathHash`: `[IO.Path]::GetFullPath(p).TrimEnd('\','/').Replace('\','/').ToLowerInvariant()` の UTF-8 SHA-256 hex 小文字（`Get-B296PathHash`）。エントリが存在しない場合は `sha256=""` となり §5 の candidateUsable ゲートで不合格になる。
- bot 側は `FUGU_BOT_CANDIDATE_MANIFEST` を読み、実ロード元（FabricLoader mod origin／CodeSource）を実測して `report.moduleAudit` を出す。manifest 未使用・読取不能時は bot が `candidateSource:"fallback"`・`moduleAudit.passed:false` とする契約のため、fallback の Run は診断のみで G4 合格に数えない（r9 §2.6）。
- manifest 自身の SHA-256: `candidate-modules.json` を書き終えた直後にファイル全体の SHA-256（hex 小文字）を計算し、`$script:B296CandidateManifestSha256` に保持して summary の `candidate.manifestSha256`（別名 `candidate.sha256`。値は同一で、manifest ファイル自身のハッシュを指す）として記録する。各 `candidate.entries[].sha256`（エントリ内容ハッシュ）とは別物であり、L6 は evidence コピー後のファイル再計算値とこの値を突合する。summary が manifest ファイルを読み直す場合も同じ値を保持する（保持値が無い場合のみファイルから再計算）。

## 4. summary.json（新シナリオのみ PS 単一所有）

`Write-SummaryJson` の冒頭で `$Scenario -eq "ui-overlap-wave1"` のときだけ新形式を書き、他シナリオは従来形式のまま（`report = $script:ReportObj` の埋め込み等はレガシー側に温存）。新形式の要点:

- 所有者: `summaryOwner:"ps"`、`reportOwner:"bot"`。report は埋め込まず `report:{path:"report.json", sha256, pass}` の参照のみ。
- 同一性: `runId`、`startedAt`（＋既存の `finishedAt`）、起動前固定の `head`（＋`headError`・`worktreeDirtyBeforeLaunch`）。`candidate`（manifest の安全な要約＝schema/runId/head/manifestSha256（別名 sha256）/source/entryCount/entries の pathHash・sha256・kind・label）と `actualLoad`（`report.moduleAudit` のコピー、文字列は絶対パス保護を通したもの）を分けて記録し、突合結果を `candidateVersusActualPass` と `b296Gates` に残す。
- 必須項目: `scenario/runId/startedAt/finishedAt/head/headError/worktreeDirtyBeforeLaunch/slot/target（slot 名。custom は "custom"）/serverPort/rconPort/botUser/timeoutSec/pass/timedOut/clientExitCode/report 参照/reportFound/reportPass/reportError/candidate/actualLoad/candidateVersusActualPass/configSummary/targetProperties/companionGateVerified/companionGateNote/fuguErrorCounts/screenshotCount+screenshots/serverErrorCount/serverErrorLines/restoredFromPrevious・previousRestoreOk・restoredFromCurrent（=本 Run の restoreOk の別名）・restore（安全化コピー）/fatalError/summaryOwner/reportOwner`。
- `configSummary`: run dir の `options.txt` から guiScale・overrideWidth/Height・論理寸法（override÷guiScale の床）・物理寸法（override）・renderDistance・simulationDistance・resourcePacks・fov・maxFps を読む（実測寸法は bot report 側が正）。文字列値（resourcePacks・fov・数値変換に失敗した値）は `Protect-B296Text` を通し、既知の絶対プレフィックス／ユーザーパスを除去する。
- `targetProperties`: `server.properties`・`ops.json`・`plugins/FuguCore/config.yml`（存在分）の相対名＋SHA-256 のみ（値・秘密は書かない）。
- `fuguErrorCounts` 3 系統: `botReport`（report の `fuguErrors`。数値でない場合は null で記録しゲートには使わない＝bot の `pass` 自己判定に委ねる）／`clientLog`（`client.stdout.log`＋`client.stderr.log` を走査した Fugu 系 ERROR/SEVERE/Exception 行数。行単位計数）／`serverLog`（既存 `LogScan` のブロック計数）。既知除外（`FuguProposalBridge is using the DEVELOPMENT shared secret`）は系統ごとに `excludedKnownVerifyErrorCount` として分離記録する。
- パス相対化（新シナリオ限定）: `target` は slot 名、`fatalError`・`reportError`・`serverErrorLines`・`restore`・`b239FreshState`・スクショ相対パス等から既知の絶対プレフィックス（evidence/target/backup/repo/user）を除去し、残った Windows 絶対パスも `<abs-path>` に置換する。report/peerReport の埋め込みなし。スクショ一覧は既存 `Collect-Screenshots` の `name/relativePath/bytes` 構造をそのまま相対で使う。
- 既存の暫定 summary（Run 終了直後の `pass=false` 書き込み）→ finally での最終上書きという流れは不変（最終形が正）。

## 5. overallPass 追加ゲート（新シナリオのみ）

既存ゲート（fatalError なし・timeout なし・exit 0・reportPass・peer ゲート・server fuguErrors 0・restoreOk・CompanionGateVerified 等）に加え、以下を要求する（`Get-B296GateResults`。明細は `b296Gates` に記録）:

1. `report.runId == runId`（PS 生成値と一致）。
2. `report.moduleAudit.passed == true`。
3. `report.candidateSource == "independent"`（moduleAudit 内の同名フィールドも代替として参照）。
4. `report.hardTimeoutMs` が数値で `0 < hardTimeoutMs < TimeoutSec*1000`（下限 0 超過も要求。0・負値・欠落は不合格。`hardTimeoutMs` と `hardTimeoutPositiveOk`／`hardTimeoutOk` を `b296Gates` に記録）。
5. HEAD 固定＋candidate/actual 整合（`candidateVersusActualPass`）: HEAD が起動前に取得済みで manifest の `head` と一致すること（`headOk`。candidateUsable に含む）。そのうえで manifest が本 Run・`pre_launch_launch_spec`・全エントリ SHA あり（candidateUsable）かつ、bot が示す全 actual エントリが候補に解決し内容 SHA が一致すること。actual の取り方は両形式に対応する: フラット形式（`moduleAudit` 直下の `entries`/`actualEntries`/`classpathEntries`/`actual`）と、L5A 実形式のネスト形式（`modules[].actual[]` へ降下して平坦化。`modules[].candidate[]` は候補側であり actual として扱わない）。`actualEntryCount` は平坦化後の実件数、`modulesActualEntryCount` は `modules[].actual[]` 由来の件数として `b296Gates` に記録する。`modules[]` が存在するのに平坦化後の actual が 0 件の場合は不合格（空虚合格にしない）。エントリ源自体が無い場合のみ bot 側の `moduleAudit.passed` を権威とする。`moduleAudit.runId` が本 Run と異なる場合は不一致。
6. クライアントログ走査の Fugu 系エラー 0（server 側と合わせて §14.4 の 3 系統ゲート）。bot 側 `fuguErrors` が数値で取得できる場合は 0 も要求する（取得できない場合は記録のみ）。

必須 HUD 代表 7 本の実描画観測（r9 §2.6）は bot report の項目＋スクショで L5A/L6 が担保する。PS 側はプローブ計数を実描画とみなさない（ゲートは report/moduleAudit の自己申告＋上記突合に限定される旨を L6 記録に明記すること）。

## 6. 予約運用（Run1/Run2）

- Run1: `fugu-coord.ps1 reserve -Owner <同一オーナー> -Resource verify-server -Slot slot-2 -DurationMinutes <600 秒シナリオ＋起動余裕（30 前後）> -Purpose <理由>` と `-Resource gui-client` を予約し、`real-client-test.ps1 -Scenario ui-overlap-wave1 -Owner <同一オーナー> -ReservationId <id> -RequireCompanion ...` で実行する（`ReservationId` は acquire 成功時に消費される）。
- Run2: 同一 `-Owner` で `-Target <slot パス>` を付けて再 acquire する（`-ReservationId` は再利用しない）。残余予約があれば終了後に release する。
- 実行する場合は予約キュー経由（`reserve` 事前予約）で `slot-2`/`slot-3` を使い、`-NoCoord` でも §2〜§3 の env・候補スナップショット・summary 新形式・ゲートは機能する（ただしその場合は予約なしの実行として記録に明記する）。

## 7. L6 への引き継ぎ

1. L5A の `report.json` 構造は確定済み: `moduleAudit = {passed, candidateSource, modules:[{module, status, reason, candidate:[...], actual:[{pathHash, sha256, kind, label}]}]}`。PS は `modules[].actual[]` を平坦化して照合する（`candidate[]` は照合対象にしない）。PS が要求するのは `runId`・`moduleAudit.passed`・`candidateSource`・`hardTimeoutMs`・（あれば）`fuguErrors`・上記 actual 一覧。label は両側とも末尾最大 3 セグメントに統一済み（照合は pathHash 優先・label 補助）。
2. 候補ハッシュの再計算手順は §3 の規約が正本。L5A 側のディレクトリ内容ハッシュ実装とバイト単位で一致させること（区切り `\n`、相対パス `/`、ordinal 順）。
3. 必須 HUD 7 本（Money/Combat/MapNav/Minimap/Raid/PetStatus/OnboardingMini）の実描画スクショ＋状態読取は L5A/L6 の証跡手順で担保する。プローブ計数だけでは overallPass を主張しない。
4. 証跡コピー時は `candidate-modules.json` と `report.json` の SHA を summary の参照（`report.sha256`／`candidate.manifestSha256`）と突合し、runId で結び付けること（L6 の manifest 比較は run1/run2 の安定フィールドのみ）。`candidate.manifestSha256` は manifest ファイル自身の SHA であり、`candidate.entries[].sha256`（個別エントリ内容）とは別物として比較すること（別名 `candidate.sha256` は同一値）。
5. 本レーンの確認は PS 構文パース（`Parser::ParseFile` でエラーなし）のみ。加えて修正ラウンドでは、実ファイルから抽出したゲート関数だけをインライン模擬 report（L5A 実形式 `modules[].actual[]`＋`candidate[]` decoy／modules あり actual 空／フラット形式／SHA 不一致の 4 ケース）に対して式検証し、正常形式で `candidateVersusActualPass=true`、空・不一致で `false` になることを確認した（スクリプト本体・実クライアントは実行していない）。Java 側のコンパイル確認は `UiOverlapWave1BotScenario`（L5A）の到着後に指揮官が実施する想定であり、本メモは合格判定ではない。
