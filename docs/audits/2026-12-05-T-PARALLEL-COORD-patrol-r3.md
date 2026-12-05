# T-PARALLEL-COORD 独立パトロール最終監査レポート（Round 3）

- **監査日**: 2026-12-05
- **監査対象ブランチ / worktree**: `feat/parallel-coord` (`C:\Users\12100f\.local\share\opencode\worktree\779a04\parallel-coord`)
- **担当**: 独立パトロール（最終 Round 3 統合監査）
- **参照 Round 2 レポート**:
  - `docs/audits/2026-12-05-T-PARALLEL-COORD-patrol-coord-r2.md`（Patrol A Round 2: FAIL / P0: 0 / P1: 3 / P2: 5）
  - `docs/audits/2026-12-05-T-PARALLEL-COORD-patrol-integration-r2.md`（Patrol B Round 2: FAIL / P0: 0 / P1: 2 / P2: 5）
- **最終残件数**: **P0: 0 件 / P1: 0 件 / P2: 4 件**
- **最終合否判定**: **PASS**（完了条件 `P0: 0 かつ P1: 0` を完全充足）

> Round 2 で検出された **P1 全 5 件**（Patrol A 3 件 + Patrol B 2 件）および今回対応された **P2 全 6 件** について、実コード精査・PowerShell 5.1 構文検証・18 項目自動隔離テスト・Gradle 5 モジュール実ビルド・個別隔離プローブ実測のすべてで完全解消とリグレッション不在を確認しました。残存する P2（4 件）はいずれも軽微な堅牢化・運用改善候補であり、`main` 統合のブロッカーはありません。

---

## 1. Round 2 P1 全 5 件の最終解消確認

| ID | 区分 | Round 2 指摘概要 | Round 3 判定 | コード確認・実測プローブ根拠 |
|---|---|---|---|---|
| **R2-P1-1** | Patrol A | `verify-slots-init.ps1` の `slot-3` 用 `FuguGacha` ポート `8167` が実導入済み `FuguSoundboard` (`8167`) と衝突 | **完全解消** | `verify-slots-init.ps1` L195-244 (`Update-SlotPluginHttpPortConfig`), L267-270, L380-383 で `slot-2` (`FuguGacha=8265` / `FuguSoundboard=8267`)・`slot-3` (`FuguGacha=8365` / `FuguSoundboard=8367`) へ完全分離し、両プラグインの `config.yml`（`ticket-resource-pack` / `custom-pack`）をアトミック書換。実 `fugu-gacha` / `fugu-soundboard` の `config.yml` を複製元にした隔離プローブで `slot-2: 8265/8267`、`slot-3: 8365/8367` への正確な書換を確認。また `slot-1` (`26.2\plugins`) 内の他プラグイン（`FuguJukebox` 等）も読取専用走査し、`media.mode: "gateway"` のため追加の固定 HTTP ポート競合がないことを確認。全 6 ポート（`8165, 8167, 8265, 8267, 8365, 8367`）重複なし。 |
| **R2-P1-2** | Patrol A | `Get-FuguMainRepoRoot` が末尾 `\` 付きパスで `git -C` 引数エスケープを破壊し、`artifacts` 自動リンクを無言スキップ | **完全解消** | `fugu-env.ps1` L283-287 (`Get-FuguMainRepoRoot`) および L343-347 (`Ensure-FuguWorktreeArtifacts`) でドライブ直下 `^[A-Za-z]:[\\/]*$` を保護しつつ末尾 `\` / `/` を確実に `TrimEnd` する処理を追加。隔離プローブで現 worktree の末尾なし・末尾 `\`・末尾 `/`・末尾 `\\` の 4 パターンすべてが日本語パス `C:\Users\12100f\Desktop\じさく` へ正しく解決され、`C:\` は `C:\` のまま保持されることを実測確認。テスト #18 でも実 git worktree + 末尾 `\` での `worktree-prep` ジャンクション作成成功を確認。 |
| **R2-P1-3** | Patrol A | `verify-slots-init.ps1` に `[System.IO.Path]::GetFullPath` が残存し、`Set-Location` 後の相対パスで本番判定と実操作対象が乖離 | **完全解消** | `verify-slots-init.ps1` 全文を grep し `GetFullPath` 残存 **0 件**を確認。L23-29 に `GetUnresolvedProviderPathFromPSPath` フォールバック付き `ConvertTo-FuguFullPath` を備え、L38・L248・L251/253/255・L293 のすべてを `ConvertTo-FuguFullPath` に統一。隔離プローブで `Push-Location` 後の `-Source ..\src -SlotsRoot .\rel-out -DryRun` 正常解決と、擬似本番フォルダ (`26.2 - コピー`) 内での `-Source .` が `REFUSAL: production path refused: .` で即時拒否されることを実測確認。テスト #18 `(c)` でも実複製＋書換を確認。 |
| **P1-R2-1** | Patrol B | `docs/ops/PARALLEL-SESSIONS.md` L73 の `reserve -Minutes 20` が黙殺され 10 分予約になる | **完全解消** | `docs/ops/PARALLEL-SESSIONS.md` L73 を `-DurationMinutes 20` へ修正済。加えて `fugu-coord.ps1` L1137-1142 で `($Minutes -gt 0 -or $PSBoundParameters.ContainsKey('Minutes')) -and (-not $PSBoundParameters.ContainsKey('DurationMinutes'))` を導入し互換受理を実装。隔離 CoordDir プローブで (A) `-Minutes 20` → `20分`、(B) `-DurationMinutes 20` → `20分`、(C) `-DurationMinutes 25 -Minutes 10` → `25分`（明示 `-DurationMinutes` 優先）、(D) `-Minutes 0` → `exit=2 / {"ok":false,"reason":"invalid_duration"}` の全 4 境界条件を実測確認。 |
| **P1-R2-2** | Patrol B | `live-test.ps1` の `npm ci` / Playwright インストール排他がロック外事前判定により素通りする | **完全解消** | `live-test.ps1` L1013-1048 で `npm ci` 判定（`node_modules` 存在＋完了マーカー `.fugu-npm-ci-ok` の `package-lock.json` SHA-256 照合）を完全に `Invoke-WithExclusiveLock -LockFile $npmLockPath` 内へ移動。同様に L1050-1069 の Playwright Chromium 存在確認と `playwright install chromium` もすべて `Invoke-WithExclusiveLock -LockFile $pwLockPath` 内へ統一。2 プロセス並列競合プローブ（先発 A が `node_modules` 作成後・完了マーカー作成前に後発 B を起動）で、B がロックを素通りせず A 完了後に `markerOk=True` で安全に通過することをタイムスタンプ付きで実測確認（`BEFORE_B_NM_EXISTS=True MARKER_EXISTS=False` → `A_DONE` の 47ms 後に `B_ENTER markerOk=True`）。 |

---

## 2. Round 2 対応済み P2（6 項目）の最終確認・リグレッション検査

| 対象項目 | 対応箇所 | 判定 | 確認根拠 |
|---|---|---|---|
| `build-gacha-resourcepack.ps1` の `[NullString]::Value` | `distribution/scripts/build-gacha-resourcepack.ps1` L81 | **解消済** | `[System.IO.File]::Replace($TmpZip, $Zip, [NullString]::Value, $true)` へ修正済。PowerShell 5.1 実測プローブで例外なくアトミック置換（置換後内容一致・一時ファイル消失）を確認。 |
| `Ensure-FuguWorktreeArtifacts` 標準出力漏出抑止 | `distribution/scripts/live-test.ps1` L27、`distribution/scripts/stage-prod-26.2.ps1` L39 | **解消済** | 両箇所とも `Ensure-FuguWorktreeArtifacts $Root \| Out-Null` に修正済。全リポ grep で他の未抑止呼び出し 0 件を確認し、両スクリプトの隔離実行先頭行に `distribution\artifacts` パスが漏出しないことを実測確認。 |
| `worktree-prep` の `ensured` 実在検証 | `distribution/scripts/fugu-coord.ps1` L1895-1931 | **解消済** | `Test-Path -LiteralPath (Join-Path $wtTarget "distribution\artifacts")` の実在結果で `ensured` を決定し、未作成時は `ensured=false` + `reason="artifacts_not_created"` を返却。テスト #18 `(d-1)/(d-2)` および現 worktree 末尾 `\` 実行（`ok=True ensured=True`）で実測確認。 |
| `build.gradle.kts` の `commondir` / `isDirectory` / `isNonEmptyDirectory` | `build.gradle.kts` L11-67 | **解消済** | `isNonEmptyDirectory(File)` 導入、`resolveWorktreeMainRepo()` での `<gitDir>/commondir` 優先参照、`FUGU_ARTIFACTS_DIR` の `candidate.isDirectory` 判定を確認。`JAVA_HOME=C:\fugu-work\tools\jdk-25` / `GRADLE_USER_HOME=C:\gradle-home-fugu` 下で `gradlew.bat :printBuildRoot` + 5 モジュール（`:fugu-core-plugin`, `:fugu-minion-bridge`, `:fugu-jobs-bridge`, `:fugu-media-bridge`, `:fugu-discord-hub`）`:compileJava --no-daemon` が **BUILD SUCCESSFUL** であることを実測確認。 |
| `-KeepServer` の `Test-OurPaperAlive` 厳格化 | `distribution/scripts/live-test.ps1` L1238-1267 | **解消済** | `finally` で `$paperAliveForKeep` を `Test-OurPaperAlive $script:PaperPid $script:PaperCreated` により厳格判定し、Paper 起動直後クラッシュ等の死亡時は `-KeepServer` 指定下でも `Invoke-Cleanup`（設定復元）と即時 `release` を実行する実装を確認。 |
| `PARALLEL-SESSIONS.md` の `media-gw` ＆ポート分離記載 | `docs/ops/PARALLEL-SESSIONS.md` L28-30, L33, L73, L139-143 | **解消済** | `slot-1` (`8165`/`8167`)・`slot-2` (`8265`/`8267`)・`slot-3` (`8365`/`8367`) のポート表、両プラグイン `config.yml` 自動書換の明記、`media-gw` の `8787`＋`ai-price`/`holdings`/`item-flows` (`8791`/`8792`) 直列化記載、および `-DurationMinutes 20` 記載が実装と完全一致。 |

---

## 3. 構文チェック・自動テスト（18 項目）妥当性確認

### 3.1 PowerShell 5.1 構文解析＆Node.js 構文チェック

変更・新規追加された全 13 `.ps1` スクリプトに対し `[System.Management.Automation.Language.Parser]::ParseFile` を実行した結果、**全 13 ファイルで構文エラー 0 件（`TOTAL_PS_PARSE_ERRS=0`）** を確認しました。

| ファイル | PS 5.1 構文エラー | UTF-8 BOM | 非 ASCII バイト数 | 備考 |
|---|---:|---:|---:|---|
| `distribution/scripts/build-client-installer.ps1` | 0 | False | 0 | 純 7-bit ASCII |
| `distribution/scripts/build-gacha-resourcepack.ps1` | 0 | False | 0 | 純 7-bit ASCII |
| `distribution/scripts/compute-deployment-id.ps1` | 0 | False | 0 | 純 7-bit ASCII |
| `distribution/scripts/fugu-coord.ps1` | 0 | True | 1455 | UTF-8 BOM 付き（安全） |
| `distribution/scripts/fugu-env.ps1` | 0 | False | 0 | 純 7-bit ASCII |
| `distribution/scripts/live-test.ps1` | 0 | False | 0 | 純 7-bit ASCII |
| `distribution/scripts/run-preflight-local.ps1` | 0 | False | 0 | 純 7-bit ASCII |
| `distribution/scripts/s9-1-upload-smoke.ps1` | 0 | False | 3 | コメント/出力内記号のみ |
| `distribution/scripts/s9-3-ttl-smoke.ps1` | 0 | False | 0 | 純 7-bit ASCII |
| `distribution/scripts/security-smoke.ps1` | 0 | False | 3 | コメント/出力内記号のみ |
| `distribution/scripts/stage-prod-26.2.ps1` | 0 | False | 84 | コメント/出力内のみ（判定はバイト照合） |
| `distribution/scripts/test-parallel-coord.ps1` | 0 | True | 2736 | UTF-8 BOM 付き（安全） |
| `distribution/scripts/verify-slots-init.ps1` | 0 | True | 561 | UTF-8 BOM 付き（安全） |

併せて変更対象 8 シナリオ `.mjs`（`ai-price`, `holdings`, `item-flows`, `market-sales-signal`, `money-top`, `price-basket`, `price-table`, `tax`）すべてについて `node --check` 通過（`MJS_CHECK_FAIL=0`）を確認しました。

### 3.2 `test-parallel-coord.ps1 -RequireLane1` 18 項目テスト実測と妥当性評価

- **実行コマンド**: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\test-parallel-coord.ps1 -RequireLane1`
- **結果**: **`PASS=18 / SKIP=0 / FAIL=0`**
- **妥当性評価（偽陽性チェック）**:
  - テスト 1〜16 は Round 2 で精査済みの通り、実 Gradle `:printBuildRoot`・実並列プロセス 6 本・実 git worktree・生 JSON 文字列検証・実ジャンクションを用いており偽陽性なし。
  - テスト 17 は更新後の `FuguGacha` (`8265`/`8365`) と `FuguSoundboard` (`8267`/`8367`) の実ファイル書換結果と全 6 ポート重複ゼロ（`Select-Object -Unique` 件数 = 6）を直接アサートしており妥当。
  - 新設テスト 18 (`R2RegressionsMainRootReserveMinutesRelativeInitAndWorktreePrep`) は、実一時 git worktree での末尾 `\` / `/` 解決、`artifacts` 有無による `worktree-prep` の `ensured` false/true 双方、`reserve -InMinutes 15 -Minutes 20` の実時間差（`20.0 ± 0.01` 分）、および `Push-Location` 下の相対パス `-Source .\rel-src -SlotsRoot .\rel-slots` による実複製＋両プラグイン設定書換をすべて実ファイル・実出力で検証しており、偽陽性なしと評価する。

---

## 4. 最終残存指摘事項一覧

### P0（致命的）

- **0 件**（該当なし）

### P1（高重要度：マージ前修正必須）

- **0 件**（該当なし）

### P2（軽微・非ブロッカー：将来の堅牢化候補 — 4 件）

1. **[R3-P2-1]（R2-P2-4 継続）BOM なし `.ps1` 内非 ASCII 文字列**: `stage-prod-26.2.ps1` (84B)・`s9-1-upload-smoke.ps1` (3B)・`security-smoke.ps1` (3B) にコメント／メッセージ内の `—` 等が残存。パス判定や条件分岐には影響しないが、PS 5.1 出力の文字化け防止のため余裕時に純 7-bit ASCII 化または BOM 付与を推奨。
2. **[R3-P2-2]（P2-R2-1 軽微残件）`build-gacha-resourcepack.ps1` ロックファイル削除時の理論競合**: L81 の `[NullString]::Value` 修正によりアトミック置換自体は完全解消済み。L98 の `$LockPath` 削除に伴う NTFS delete-pending 瞬間の `UnauthorizedAccessException` のみ L31 のリトライ対象に未包含（実運用での発生確率は極めて低い）。
3. **[R3-P2-3]（P2-R2-4 継続）補助スクリプトの小整備項目**: `s9-3-ttl-smoke.ps1` L48 の `--no-daemon` 未指定・L181 の証跡ファイル名 `-p$PID` なし、`stage-prod-26.2.ps1` L746 の `build-gacha-resourcepack.ps1` 後 `$LASTEXITCODE` 未確認、`s9-1-upload-smoke.ps1` の `media-gw` リース未連携。
4. **[R3-P2-4]（R2-P2-5 継続＋微細エッジケース）複数リソース待機エイジング未実装 / `npm ci` 強制 kill 後復旧**: 複数リソース同時待機の理論上スターベーション（運用ガイドの事前予約併用で回避）および、`live-test.ps1` L1030-1034 の既存 `node_modules` 互換フォールバックが `mineflayer\package.json` のみを確認しているため、極端な強制 kill で `mineflayer` 展開直後・`playwright` 展開前に中断されたケースへのさらなる堅牢化余地（通常の並列起動競合は排他ロックにより完全解消済み）。

---

## 5. 最終合否判定

- **最終残件数**: **P0: 0 件 / P1: 0 件 / P2: 4 件**
- **最終合否判定**: **`PASS`**

`docs/batches/T-PARALLEL-COORD.md` の合格条件（P0 = 0 かつ P1 = 0、PS 5.1 構文エラー 0、`test-parallel-coord.ps1 -RequireLane1` 全項目 PASS、Gradle ビルド分離検証 PASS）をすべて満たしており、`main` への統合手続きへ進行可能です。

---

## 6. 追補監査（`FuguRpg` `hunt.model-pack-port` 分離差分）

- **監査対象未コミット差分**: `distribution/scripts/verify-slots-init.ps1` / `distribution/scripts/test-parallel-coord.ps1` / `docs/ops/PARALLEL-SESSIONS.md`
- **判定**: **`PASS`**（**P0: 0 件 / P1: 0 件 / P2: 2 件（追補分・非ブロッカー）**）

### 確認結果

1. **`Update-SlotPluginHttpPortConfig` と実 `FuguRpg/config.yml` YAML 整合性（3 パターン実測）**
   - **実ファイル（キーなし・`hunt:` あり・`catch-up:` 後続・CRLF/LF 混在）**: `C:\Users\12100f\Desktop\26.2\plugins\FuguRpg\config.yml` 複製に対する隔離プローブで、`hunt:` 直下に `  model-pack-port: 8266` / `8366` を 2 スペースインデントで安全挿入し、`reach:`・`hunt:` 既存キー（`enabled`〜`cue-command`）・`catch-up:` 全キーを一切破損せず CRLF へ統一（`LFONLY=0`、UTF-8 BOM なし、冪等性 `True`）することを確認。
   - **既存キーあり**: `fugu-rpg/src/main/resources/config.yml`（2 スペース）および 4 スペース疑似ファイル双方で重複キーを作らずインデント保持のまま値を置換（LF 専用ファイルは LF 維持）することを確認。
   - **セクションなし**: 末尾改行あり／末尾改行なし／空ファイルの 3 境界すべてで `hunt:` + `  model-pack-port: <port>` が改行崩れなく追記されることを確認。
   - なお `HttpServer` 全リポ grep により、Paper プラグイン内蔵 HTTP サーバは `FuguGacha` (`8165`)・`FuguRpg` (`8166`, `HuntModelPack.java` L56)・`FuguSoundboard` (`8167`) の 3 種のみであり、全 9 ポート（`8165-8167 / 8265-8267 / 8365-8367`）の重複がないことを確認。
2. **`FuguGacha` / `FuguSoundboard` 書き換えリグレッションなし**
   - 実 `26.2\plugins\FuguGacha\config.yml` (`8265`) および `FuguSoundboard\config.yml` (`8267`) に対する隔離プローブで日本語コメント・他セクションを損なわず `http-port` のみ正確に置換されることを確認。
   - `docs/ops/PARALLEL-SESSIONS.md` のポート表・手順記載も実装と完全一致。
3. **自動テスト・PS 5.1 構文検証**
   - `distribution/scripts/test-parallel-coord.ps1 -RequireLane1`: **`PASS=18 / SKIP=0 / FAIL=0`**（テスト #17・#18 で `FuguRpg` + 9 ポート非重複を実ファイル検証）。
   - PS 5.1 構文解析（`Parser::ParseFile`）: `verify-slots-init.ps1` / `test-parallel-coord.ps1` ともに **構文エラー 0 件（`TOTAL_ERR=0`）、UTF-8 BOM あり**。

### 追補 P2（軽微・非ブロッカー）

- **[R3-Add-P2-1] 非標準 YAML 書式の理論エッジケース**: `Update-SlotPluginHttpPortConfig` L239 のキー新規挿入は 2 スペース固定のため既存子が 4 スペースの特殊設定や `hunt: {}` インライン空マップには未対応（実 Fugu プラグイン設定は全件 2 スペース展開形式のため実害なし）。
- **[R3-Add-P2-2] 自動テストのカバレッジ補完余地**: `test-parallel-coord.ps1` の `FuguRpg` 検証は「セクションあり・キーなし」のみ（既存キー置換／セクションなしの 2 パターンは今回の隔離プローブで確認済み、将来的に自動テストへ追記可）。
