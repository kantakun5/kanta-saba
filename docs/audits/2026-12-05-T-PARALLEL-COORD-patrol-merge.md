# T-PARALLEL-COORD 独立パトロール監査レポート（`main` マージ差分・`real-client-test.ps1` 統合）

- **監査日**: 2026-12-05
- **監査対象ブランチ / worktree**: `feat/parallel-coord`（`main` コミット `2d6dcc9` マージ中 / `C:\Users\12100f\.local\share\opencode\worktree\779a04\parallel-coord`）
- **担当**: 独立パトロール（マージ差分・`real-client-test.ps1` 統合監査）
- **監査対象ファイル**:
  1. `distribution/scripts/stage-prod-26.2.ps1`
  2. `distribution/scripts/real-client-test.ps1`
  3. `docs/ops/PARALLEL-SESSIONS.md`（セクション 7）
- **Round 1 判定**: `FAIL`（P0: 0 件 / P1: 1 件 / P2: 4 件）
- **最終指摘件数（Round 2 再監査後）**: **P0: 0 件 / P1: 0 件 / P2: 4 件**
- **最終合否判定**: **`PASS`**（完了条件 `P0: 0 かつ P1: 0` を完全充足）

> `stage-prod-26.2.ps1` の 3-way マージ内容、`real-client-test.ps1` の予約キュー・動的ポート統合、`PARALLEL-SESSIONS.md` セクション 7 の整合性は概ね高品質に仕上がっており、PowerShell 5.1 構文エラー 0 件・`test-parallel-coord.ps1` 18/18 PASS・隔離プローブ全項目 PASS を確認しました。ただし、`stage-prod-26.2.ps1` の `Test-ProductionPath` が内部ヘルパー `ConvertTo-StageFullPath` にハード依存しているため、`main` 側の既存自動回帰テスト `node distribution/scripts/test-stage-epoch-rollback.mjs` の **Test 12 が失敗（exit=1）** します。この P1（1 件）を修正して全テスト通過を確認した上でマージ完了へ進む必要があります。

---

## 1. 監査対象別チェック結果

### 1.1 `distribution/scripts/stage-prod-26.2.ps1`

共通祖先 `81c5ada` からの両側差分（`81c5ada..main` および `81c5ada..HEAD`）と現在の作業ツリーを全ハンク突合した結果です。

| 検査観点 | 判定 | 確認根拠 |
|---|---|---|
| `main` 側新機能の両立（B-142 / B-144 等） | **OK** | `[switch]$SkipBackup`（L32）・`Backup-TargetRuntime`（L182-274, 呼出 L542-544）・`controller-set-desired.ps1` 終了コード検査（L555）・`FuguServerShop` 廃止（ビルド/ステージ/削除リストから除外＋常時削除 L905-910）・重複バージョン付き `FuguCombat-*.jar` 削除（L833-838）・非本番時 `FuguVillagerBridge/traders.yml` 自動同期（L845-853）のすべてが欠落なく統合済み。 |
| `feat/parallel-coord` 側並列・予約キュー機能の両立 | **OK** | `-Owner`/`-ReservationId`/`-SkipCoord`/`-CoordDir`（L27-30）・`fugu-env.ps1` 連携（L36-47）・`verify-server` 予約キュー確保（L477-516）と `finally` 解放（L1162-1175）・PID 別 `$script:PreflightEvidenceDir` 作成と `finally` 掃除（L524, L536, L1101-1109, L1159-1161）・`start-gateway.bat`/`start-worker.bat` の `JAVA_HOME=$JavaHome`（L932, L985）をすべて保持。 |
| コンフリクトマーカー残存 | **OK** | `distribution/scripts` 全体 grep で `<<<<<<<`/`=======`/`>>>>>>>`/`|||||||` は **0 件**（L1079 の README 装飾線 `============` のみ）。※作業ツリー上は未 `git add`（`UU` 状態）のためコミット前ステージング要。 |
| `$BuildRoot` 漏れ | **OK** | 全 11 箇所の jar 参照（`FuguCore`, `FuguDiscordHub`×2, `FuguMobBridge`, `FuguCompanion`, `FuguJobsBridge`, `FuguSignShop`, `$nextJars`, `FuguMediaBridge`, `FuguMediaGateway`, `FuguProposalBridge`, `FuguEconomyProposalWorker`）が `$BuildRoot` を参照。`LOCALAPPDATA` 直参照は L46（`fugu-env.ps1` 不在時フォールバック）と L345（`fugu-verify` 既定パス）のみで漏れなし。 |
| PowerShell 5.1 構文チェック | **OK** | Windows PowerShell `5.1.26100.8875` の `Parser::ParseFile` で **構文エラー 0 件**。 |
| `main` 側既存回帰テスト（`test-stage-epoch-rollback.mjs`） | **NG (P1)** | Tests 1〜11 は PASS したものの、**Test 12（`stage-prod-26.2.ps1` の `Test-ProductionPath` 単独抽出・相対 `.` 判定テスト）が `ConvertTo-StageFullPath` 未定義で失敗（exit=1）**。詳細は後述 **[P1-1]**。 |

### 1.2 `distribution/scripts/real-client-test.ps1`

静的精査に加え、一時 `-CoordDir`・一時 `FUGU_VERIFY_SLOTS_ROOT`・一時ジャンクションを用いた隔離プローブ（T1〜T7）で実動作を検証しました。

| 検査観点 | 判定 | 確認根拠・隔離プローブ実測 |
|---|---|---|
| `verify-server,gui-client` 同時確保（オール・オア・ナッシング） | **OK** | L1011-1023 で `-Slot $requestedSlot -Resources "verify-server,gui-client"` を指定。隔離プローブ T3 で `-Target auto` が `slot-2` (`1124`/`25576`) を確保することを確認。T6 で `gui-client` が他オーナー占有中なら `resource_busy:gui-client` で失敗し、`slot-2` が片側確保されないことを確認（`T6_ALL_OR_NOTHING_OK=True SLOT2_BUSY=False`）。 |
| カスタムパス時 `gui-client` 単独確保 | **OK** | L1024-1036 で未登録カスタム `-Target` 時は `-Resources "gui-client"` のみ確保。隔離プローブ T4 で `slot-2` を別オーナーが占有中でもカスタムパスが即座に `gui-client` を確保し、終了後に `gui-client` のみ解放して `slot-2` リースを破壊しないことを確認（`T4_LEASES_COUNT=1 GUI_LEASE=False`）。 |
| `finally` での確実な `release` | **OK** | L1306-1336 で `Stop-ClientProcessTree`・`Invoke-Cleanup` をそれぞれ `try/catch` で保護した後に `fugu-coord.ps1 release -LeaseId $script:CoordLeaseId -Json` を実行。T3/T4 とも `missing server.properties` 例外発生時に `COORD released` が出力され、残存リース 0 を確認。 |
| `1123` / `25575` 固定チェック撤廃 | **OK** | `Assert-ServerStopped`（L351-361）を 3 引数 `($LockPath, $Port, $RconPort)` に変更し、旧 `1123`/`25575` 固定チェックおよび旧 L848-850・L863 の `25575` 上書きを撤廃。T7 で別ポート待ち受け中でも無関係な空きポート検証が通過し、指定 RCON ポート待ち受け時のみ `REFUSAL: rcon port ...` で拒否されることを確認（`T7_FREE_PORTS_PASS=True T7_BUSY_RCON_REFUSED=True`）。 |
| `Set-ServerProps` の `rcon.port` 追記・更新 | **OK** | L283-312 で既存 `rcon.port` はインプレース更新、未存在時は元の改行コード（CRLF/LF）を維持して末尾追記（他必須キー欠落時は引き続き例外送出）。T5 で CRLF 末尾追記・LF インプレース更新ともに完全一致を確認（`T5_APPEND_CRLF=True T5_UPDATE_LF=True`）。 |
| `-PfuguBotPort` 動的連携 | **OK** | L1228 で `"""-PfuguBotPort=$($script:ServerPort)"""` を Gradle に渡しており、`fugu-companion-fabric/build.gradle.kts` L17/39/45/50 および `FuguClientBotMod.java` L24 で `-Dfugu.bot.port` と `--quickPlayMultiplayer` へそのまま伝播することを確認。 |
| 同一秒証跡衝突防止 | **OK** | L1107-1112 で `distribution\spikes\evidence\real-client\$stamp-$slotTag-p$PID-$Scenario`（`$slotTag` はスロット名または `custom`）を生成しており、並列・同一秒実行でも衝突しない。 |
| 本番パス拒否 | **OK** | L150-168 (`Assert-NotProduction`), L979（確保前）, L1061（`auto` 解決後）, L1066（`Resolve-Path` 後）で `Test-FuguIsProductionPath`（UTF-8 バイト列照合＋`GetFinalPathNameByHandleW` 実パス解決）を実行。T1（`26.2 - コピー` 直接指定）および T2（本番名ディレクトリへのジャンクション経由）の両方でファイルを開く前に `REFUSAL:`・`EXIT 2` で拒否されることを実測確認。 |
| PowerShell 5.1 互換性 | **OK** | `#Requires -Version 5.1`、純 7-bit ASCII（`BOM=False`, `NON_ASCII_BYTES=0`）、PS `5.1.26100.8875` 構文エラー 0 件。`§.` 置換を `"\u00A7."` へ置換済みで、T5 にて PS 5.1 実動作（`T5_SECTION_STRIP=True`）を確認。 |

### 1.3 `docs/ops/PARALLEL-SESSIONS.md` セクション 7

L172-193 の全記載を `real-client-test.ps1` の実装と 1 項目ずつ突合しました。

- 項目 1（既定 `-Target "auto"`、空文字時 `"auto"`、追加パラメータ 5 種と `-EstimateMinutes` 既定 `10`）: **完全一致**
- 項目 2（`fugu-env.ps1` の利用関数 6 種・フォールバック・UTF-8 バイト列＋実パス解決による本番 `REFUSAL:` 拒否）: **完全一致**
- 項目 3（`verify-server,gui-client` 同時確保コマンド・カスタム `-Target` 時 `gui-client` 単独確保・`finally` での `Stop-ClientProcessTree` → `Invoke-Cleanup` → `release` 順）: **完全一致**
- 項目 4（`1123`/`25575` 固定撤廃、`server.properties` → `acquire.rconPort` → `25575` の動的解決、`Set-ServerProps` 追記、`-PfuguBotPort`、証跡フォルダ `<timestamp>-<slotTag>-p<PID>-<Scenario>`）: **完全一致**

---

## 2. 実行した自動テスト・構文検査サマリー

| コマンド / 検証 | 結果 | 詳細 |
|---|---|---|
| PowerShell 5.1 `Parser::ParseFile`（対象 4 スクリプト） | **PASS** | `stage-prod-26.2.ps1` (0 err) / `real-client-test.ps1` (0 err, 7-bit ASCII) / `fugu-coord.ps1` (0 err, BOM=True) / `fugu-env.ps1` (0 err, 7-bit ASCII) |
| `powershell.exe ... -File distribution\scripts\test-parallel-coord.ps1` | **PASS** | `PASS=18 / SKIP=0 / FAIL=0` |
| `node distribution\scripts\test-stage-epoch-rollback.mjs` | **FAIL** | Tests 1〜11 PASS / **Test 12 FAIL（exit=1）**（**[P1-1]**） |
| `real-client-test.ps1` 隔離プローブ T1〜T7 | **PASS** | T1/T2 本番拒否 (`EXIT 2`)、T3 `auto` 同時確保＆`finally` 解放、T4 カスタムパス `gui-client` 単独確保＆解放、T5 `Set-ServerProps` 追記/更新＆`\u00A7` 正規表現、T6 オール・オア・ナッシング、T7 動的ポート `Assert-ServerStopped` すべて PASS |

---

## 3. 指摘事項一覧

### P0（致命的）

- **0 件**（該当なし）

### P1（高重要度：マージ前修正必須 — 1 件）

1. **[P1-1] `stage-prod-26.2.ps1` の `Test-ProductionPath` が `ConvertTo-StageFullPath` にハード依存しており、`main` 側既存回帰テスト `test-stage-epoch-rollback.mjs` Test 12 が失敗する**
   - **箇所**: `distribution/scripts/stage-prod-26.2.ps1` L124-133（特に L129 `$full = ConvertTo-StageFullPath $PathText`）および `distribution/scripts/test-stage-epoch-rollback.mjs` L384
   - **再現結果**:
     ```text
     node distribution\scripts\test-stage-epoch-rollback.mjs
     PASS [1] 〜 PASS [11]
     AssertionError [ERR_ASSERTION]: stage Test-ProductionPath failed for ...\26.2 - コピー:
       CommandNotFoundException: ConvertTo-StageFullPath
       Test-Path : 引数が null であるため、パラメーター 'LiteralPath' にバインドできません。
       Test-ProductionPath missed relative dot
     Exit code: 1
     ```
   - **原因**: `main` 側の `Test-ProductionPath` は関数単体で `$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($PathText)` を呼んで完結しており、`test-stage-epoch-rollback.mjs` Test 12 は AST から `Test-ProductionPath` のみを抽出して `Set-Location` 下で `.` 判定を検証している。マージ後の `Test-ProductionPath` は `ConvertTo-StageFullPath` の存在を確認せずに直接呼び出しているため、単独抽出時に未定義エラーで失敗する。
   - **修正案**: `stage-prod-26.2.ps1` の `Test-ProductionPath` L129 を以下のように自己完結フォールバック付きにする（併せて `ConvertTo-StageFullPath` L117-121 のフォールバックも `GetUnresolvedProviderPathFromPSPath` に揃えるとより堅牢）:
     ```powershell
     $full = if (Get-Command ConvertTo-StageFullPath -ErrorAction SilentlyContinue) {
       ConvertTo-StageFullPath $PathText
     } else {
       [System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($PathText))
     }
     ```
   - **完了確認条件**: 修正後、`node distribution\scripts\test-stage-epoch-rollback.mjs` の全項目（Tests 1〜14）が PASS し、かつ `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\test-parallel-coord.ps1` が引き続き 18/18 PASS すること。

### P2（軽微・非ブロッカー — 4 件）

1. **[P2-1] `real-client-test.ps1` L1162-1168 の `GRADLE_USER_HOME` 優先順**: `if (-not $env:GRADLE_USER_HOME)` で囲われているため、`FUGU_GRADLE_USER_HOME` と `GRADLE_USER_HOME` の双方が設定済みの場合に `fugu-env.ps1` の `Get-FuguGradleUserHome`（`FUGU_GRADLE_USER_HOME` 優先）が効かない。`stage-prod-26.2.ps1` L409-413 と同様に `Get-FuguGradleUserHome` を無条件反映すると一貫性が高まる。
2. **[P2-2] `real-client-test.ps1` L1146-1150 の書込後チェック**: `online-mode`/`server-ip`/`enforce-secure-profile`/`enable-rcon` は書込直後に再読込検証しているが、`rcon.port` についても `(Get-ServerProp $check "rcon.port") -ne [string]$script:RconPort` の検証を追加するとより堅牢。
3. **[P2-3] `stage-prod-26.2.ps1` L587 の CWD 変更＆BOM なし非 ASCII 文字（既存継続）**: DiscordHub フォールバックビルド（L587）が `Push-Location`/`Pop-Location` ではなく `Set-Location $Root` のまま残存。また BOM なしファイル内にコメント・例外メッセージ用 em-dash 等 84B が含まれる（動作・判定への影響なし、Round 3 R3-P2-1 と同一）。
4. **[P2-4] `docs/ops/PARALLEL-SESSIONS.md` セクション 1 との軽微な文言整合**: セクション 7 は実装と完全一致しているが、セクション 1 の L17（「`live-test.ps1`（既定 `-Target auto`）および `stage-prod-26.2.ps1 -Target auto` は自動で空きスロット〜」）にも `real-client-test.ps1`（既定 `-Target auto`）を併記するとドキュメント全体の案内がさらに分かりやすくなる。

---

## 4. Round 1 判定

- **P0**: **0 件**
- **P1**: **1 件**（`[P1-1]` `stage-prod-26.2.ps1` の `Test-ProductionPath` による `test-stage-epoch-rollback.mjs` Test 12 失敗）
- **P2**: **4 件**
- **Round 1 合否判定**: **`FAIL`**

---

## 5. Round 2 再監査（`[P1-1]` 修正確認・最終判定）

### 5.1 `[P1-1]` 修正内容の確認

- **修正箇所**: `distribution/scripts/stage-prod-26.2.ps1` L129-133
- **実コード確認**: `Test-ProductionPath` 内で `Get-Command ConvertTo-StageFullPath -ErrorAction SilentlyContinue` を検査し、未定義時（AST 単独抽出実行時を含む）は `[System.IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($PathText))` へ自己完結フォールバックする実装を確認しました。
- **PS 5.1 構文確認**: `Parser::ParseFile` で **`PARSE_ERRORS=0`** を再確認。

### 5.2 再実行テスト結果

| コマンド | 結果 | 詳細 |
|---|---|---|
| `node distribution\scripts\test-stage-epoch-rollback.mjs` | **PASS** | **`ALL 15 TESTS PASSED`**（Tests 1〜15 全通過。Test 12 の `Set-Location` 下相対 `.` 本番判定も完全通過） |
| `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\test-parallel-coord.ps1` | **PASS** | **`PASS=18 / SKIP=0 / FAIL=0`**（リグレッションなし） |
| PowerShell 5.1 `Parser::ParseFile` (`stage-prod-26.2.ps1`) | **PASS** | `PARSE_ERRORS=0` |

### 5.3 最終残件数・合否判定

- **P0**: **0 件**
- **P1**: **0 件**（`[P1-1]` 完全解消）
- **P2**: **4 件**（軽微・非ブロッカー）
- **最終合否判定**: **`PASS`**

全監査対象（`stage-prod-26.2.ps1` マージ差分、`real-client-test.ps1` 予約キュー・動的ポート統合、`docs/ops/PARALLEL-SESSIONS.md` セクション 7）についてブロッカーなしを確認しました。マージコミットへ進行可能です。
