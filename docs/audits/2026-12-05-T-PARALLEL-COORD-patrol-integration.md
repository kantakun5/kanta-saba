# 独立パトロール監査レポート（Patrol B：検証スクリプト統合・並列衝突・運用ドキュメント）

- **対象バッチ**: `T-PARALLEL-COORD`（ブランチ `feat/parallel-coord` / worktree `parallel-coord`）
- **監査日**: 2026-12-05
- **担当範囲**: 検証スクリプト統合・マルチスロット並列衝突・ビルド分離漏れ・運用ドキュメント整合性
- **総合判定**: **FAIL**（`P0: 2件` / `P1: 8件` / `P2: 5件`）

---

## 1. 監査対象ファイルと確認サマリ

| ファイル | 確認結果 | 主な指摘 |
|---|---|---|
| `docs/batches/T-PARALLEL-COORD.md` | 仕様突合済 | DoD 要件（P0: 0 / P1: 0）未達 |
| `distribution/scripts/live-test.ps1` | 要修正 | P0-2, P1-1, P1-2, P1-4, P1-5, P1-6, P2-3, P2-4 |
| `distribution/scripts/stage-prod-26.2.ps1` | 要修正 | P1-5, P1-6, P1-7, P1-8, P2-4 |
| `distribution/scripts/compute-deployment-id.ps1` | 概ね良好 | ビルド分離 OK（`fugu-env.ps1` 経由） |
| `distribution/scripts/run-preflight-local.ps1` | 一部要修正 | ビルド分離 OK。同一 worktree 並列時の証跡固定出力（P1-7） |
| `distribution/scripts/build-client-installer.ps1` | 一部要修正 | ビルド分離 OK。非 ASCII 別 worktree 時の `C:\fugu-work` 誤誘導（P2-2） |
| `distribution/scripts/s9-1-upload-smoke.ps1` | 一部要修正 | ビルド分離 OK。一時ファイル固定名・`media-gw` 未連携（P2-4） |
| `distribution/scripts/s9-3-ttl-smoke.ps1` | 一部要修正 | ビルド分離 OK。固定ポート `8791` 衝突・一時ファイル固定名（P1-4 / P2-4） |
| `distribution/scripts/security-smoke.ps1` | 一部要修正 | ビルド分離 OK。補助ポート `18788`/`18789` 固定（P2-4） |
| `AGENTS.md` | 一部要修正 | 既存ルール 19 行は **1 行も欠損なし**。`check-main-clean` 実行仕様との不整合（P0-1）、`merge` 解放手順補足（P2-5） |
| `docs/ops/PARALLEL-SESSIONS.md` | 要修正 | P0-1, P1-8, P2-5 |
| （突合参照）`distribution/scripts/fugu-coord.ps1` | 要修正 | P0-1, P0-2, P1-5 |
| （突合参照）`distribution/scripts/fugu-env.ps1` | 良好 | Pure 7-bit ASCII・ジャンクション解決一致を実機確認済 |
| （関連確認）`distribution/live-test/scenarios/*.mjs` 等 | 要修正 | P1-3（5 シナリオの `26.2` 固定）、P1-4（3 シナリオの旧 `fugu-build` & `8791/8792` 固定）、P2-1（`FuguGacha` ポート `8165`） |

---

## 2. 重点監査観点ごとの総評

1. **マルチスロット同時実行時の隠れた衝突（最重要）**:
   - `live-test.ps1` 本体の Paper ポート・RCON ポート動的化は概ね実装されているが、**証跡 stem / `profiles-$stamp` の同一秒衝突**（P1-1）、**同時 `npm ci` とグローバル共有 `%LOCALAPPDATA%\ms-playwright` への同時インストール競合**（P1-2）、**`live-test` 側 5 シナリオのフォルダ名 `"26.2"` 固定**（P1-3）、**3 シナリオの旧 `Temp\fugu-build`・固定ポート `8791`/`8792` 衝突**（P1-4）、**`FuguGacha` HTTP ポート `8165` 衝突**（P2-1）が残存している。
   - `stage-prod-26.2.ps1` は Gradle ビルド前に短 TTL リースを取得しており、ビルド遅延時のリース失効および同一 worktree 並列時の `FuguGachaTickets.zip`・`preflight-local.json`・Gradle 競合がある（P1-7）。
2. **`fugu-coord.ps1` 呼び出しの堅牢性**:
   - `-KeepServer` 時に PowerShell 自身の `$PID` を `-OwnerPid` に渡すため、スクリプト終了と同時にリースが自動回収され稼働中 Paper の保護が破綻する（P0-2）。
   - `Invoke-CoordJson` / `Invoke-StageCoordJson` のフォールバックが複数行 JSON 非対応で、標準エラー等に 1 行でも混ざると常にパース失敗する（P1-5）。
   - 相対パス指定時に `[IO.Path]::GetFullPath` が PowerShell の `Set-Location` を無視するため、本番判定（`Test-ProductionPath`）やスロット照合（`Resolve-*CoordSlot*`）をすり抜ける（P1-6）。
   - 絶対パスで本番 `C:\Users\12100f\Desktop\26.2 - コピー` を `stage-prod-26.2.ps1` へ渡したケースでは `Test-ProductionPath` が先に反応して `fugu-coord.ps1` を呼ばず既存の本番チェックへ進むことを確認した（ただし相対パス `.` およびジャンクション経由は P1-6 で穴あり）。
   - `live-test.ps1 -Stage` から `stage-prod-26.2.ps1` への `-SkipCoord` 受け渡しと `finally` での cleanup→release 順序自体は適切。
3. **他 6 スクリプトのビルド分離漏れ**:
   - 6 スクリプト全てで `fugu-env.ps1` の `$PSScriptRoot` 経由 dot-source と `Get-FuguBuildRoot` への移行が完了しており、`Temp\fugu-build` や `C:\fugu-work` の直接ハードコードは除去されている。
   - 実機確認でも `parallel-coord` worktree が `.../Temp/fugu-build/parallel-coord-40dad922`、`C:\fugu-work` と `C:\Users\12100f\Desktop\じさく` が双方 `.../Temp/fugu-build/root-211d6cc4` に一致解決されることを確認した。
   - ただし `distribution/live-test/scenarios/{ai-price,holdings,item-flows}.mjs` に旧 `Temp\fugu-build` 参照が残存（P1-4）しており、`build-client-installer.ps1` には非 ASCII 別 worktree での `C:\fugu-work` 誤切替リスクがある（P2-2）。
4. **`AGENTS.md` と `docs/ops/PARALLEL-SESSIONS.md` の整合性**:
   - `git diff main -- AGENTS.md` により既存ルール（L1-19）が 1 行も失われていないことを確認した。
   - しかし `check-main-clean` の worktree 内動作不整合（P0-1）、`stage-prod-26.2.ps1` の既定 `-Target` とドキュメント記述の不一致、`verify-slots-init.ps1` の再同期 `-Refresh` 欠落（P1-8）、`reserve` 運用例・`real-client-test.ps1` 統合手順の行番号ズレと抜漏（P2-5）がある。

---

## 3. 指摘事項一覧

### P0（致命的：マージ前に修正必須）

#### [P0-1] `fugu-coord.ps1 check-main-clean` が worktree 内実行時に `main` ではなく自身の worktree を検査する
- **対象箇所**:
  - `distribution/scripts/fugu-coord.ps1` L1740-1750
  - `AGENTS.md` L27, L32
  - `docs/ops/PARALLEL-SESSIONS.md` L48
- **再現条件**:
  - 専用 worktree（例: `C:\Users\12100f\.local\share\opencode\worktree\779a04\parallel-coord`）から `AGENTS.md` L27 / L32 記載通りに `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 check-main-clean` を実行する。
  - 実際に本 worktree で実行したところ、`repoRoot` が `C:\Users\12100f\.local\share\opencode\worktree\779a04\parallel-coord` として検査されることを確認した。
- **影響**:
  - 作業ブランチをコミットした後に `AGENTS.md` 手順 5 に従って `check-main-clean` を実行すると、**`main`（`C:\Users\12100f\Desktop\じさく`）に未コミット変更（例: 開発中の `real-client-test.ps1` 等）が残っていても `clean=true` を誤返却**する。また worktree 内での起動確認でも `main` の汚れを検知できない。結果、未コミット作業中の `main` へ統合を試みる危険がある。
- **修正方針**:
  - `fugu-coord.ps1` の `check-main-clean` で `-RepoRoot` が未指定の場合、`git -C <scriptRepoRoot> worktree list --porcelain` を解析し、`branch refs/heads/main` をチェックアウトしている worktree（見つからなければ先頭のプライマリ worktree）を既定の検査対象にする。
  - 出力 JSON に `checkedBranch` や解決元を含め、`AGENTS.md` / `docs/ops/PARALLEL-SESSIONS.md` にも worktree から実行しても `main` 側を検査する仕様であることを明記する。

#### [P0-2] `live-test.ps1 -KeepServer` で `-OwnerPid $PID` を渡すため終了直後にリースが自動回収され、稼働中 Paper が別セッションに強制停止される
- **対象箇所**:
  - `distribution/scripts/live-test.ps1` L851, L1100-1102
  - `distribution/scripts/fugu-coord.ps1` L390-405
- **再現条件**:
  1. セッション A が `live-test.ps1 -Scenario smoke -KeepServer` を実行する。
  2. L851 で PowerShell 自身の `$PID` が `-OwnerPid` として `coordinator.json` に記録される。
  3. L1101-1102 で `KeepServer` のためリース解放をスキップして `exit 0` すると、直後にその PowerShell プロセス（`$PID`）が終了する。
  4. 直後にセッション B が `fugu-coord.ps1 status` または `acquire`（`live-test.ps1` 実行）を呼ぶと、`Invoke-ReapInternal`（L395 `Test-ProcessAlive`）が `$PID` の死亡を検知してリースを即回収し、稼働中 Paper のスロットをセッション B へ割り当てる。
- **影響**:
  - セッション B の `live-test.ps1` 先頭にある `Restore-FromMarker` が `.fugu-live-test-active` を検知し、**`-KeepServer` で意図的に残した Paper サーバーを強制停止・設定復元して破壊する**。
  - 加えて、Paper 起動前のエラー（`Assert-ViaPins` 失敗等）で `$script:SessionActive -eq $false` のまま `finally` に入った場合も、L1101 が `$KeepServer` のみを見ているため「リースを解放しない」と誤表示して解放をスキップする。
- **修正方針**:
  - `-KeepServer` 指定時は、(a) `acquire` 時に `-OwnerPid` を渡さない（TTL 管理とする）か、あるいは `fugu-coord.ps1` に `ownerPid` を Paper の PID（`$script:PaperPid`）へ更新する仕組みを追加する。
  - `live-test.ps1` L1101 の条件を `if ($KeepServer -and $script:SessionActive -and $script:PaperPid -gt 0)` に厳格化し、Paper 未起動時の失敗では確実に `release` する。

---

### P1（高重要度：並列運用前に修正必須）

#### [P1-1] `live-test.ps1` の証跡ファイル名・`profiles-$stamp` が同一秒並列実行で衝突する
- **対象箇所**: `distribution/scripts/live-test.ps1` L961-970
- **再現条件**:
  - 同一リポジトリ／worktree から 2 スロット（例: `slot-2` と `slot-3`）で同時に `live-test.ps1` を起動し、L961（`$stamp = Get-Date -Format "yyyyMMdd-HHmmss"`）が同一秒になる。
  - 特に L969 の `$profiles = Join-Path $evidenceDir "profiles-$stamp"` はシナリオ名を含まないため、**異なるシナリオ同士でも同一秒なら確実に衝突**する。同一シナリオ並列では `$paperOut` / `$paperErr` / `$nodeLog` / `$EvidencePath` / `$stem-shots` 全てが衝突する。
- **影響**:
  - `Start-Process -RedirectStandardOutput $paperOut` がファイル共有違反で失敗する、または証跡 JSON・ログ・スクリーンショット・mineflayer プロファイルが相互破壊される。
- **修正方針**:
  - スロット名と PID を含む一意識別子（例: `$slotTag = if ($script:CoordSlot) { $script:CoordSlot } else { "custom" }; $runId = "$stamp-$slotTag-p$PID"`）を作成し、`$stem = Join-Path $evidenceDir "$runId-$Scenario"` および `$profiles = Join-Path $evidenceDir "profiles-$runId"` とする。

#### [P1-2] `live-test.ps1` の同時 `npm ci` および共有 `%LOCALAPPDATA%\ms-playwright` への同時 `playwright install` が無排他
- **対象箇所**: `distribution/scripts/live-test.ps1` L923-950
- **再現条件**:
  1. 同一 worktree で `node_modules` 未存在時に複数スロット同時起動すると、双方が `npm ci` へ突入、または先発が `node_modules` ディレクトリを作成した直後に後発が `Test-Path` を通過して不完全な `node_modules` で `node .\run.mjs` を実行する。
  2. **別々の worktree 同士であっても** L935 の `PLAYWRIGHT_BROWSERS_PATH` は全セッション共通の `%LOCALAPPDATA%\ms-playwright` であり、Chromium 未導入／更新直後に 2 セッション以上が同時起動すると `npx --no-install playwright install chromium` が同一ディレクトリへ並列書き込みを行う。
- **影響**:
  - Windows ファイルロック（`EPERM`/`EBUSY`）による `npm ci` 失敗、`ERR_MODULE_NOT_FOUND`、または Playwright ブラウザバイナリ破損。
- **修正方針**:
  - `FileShare.None` のロックファイル（`npm ci` は `$LiveRoot\.npm-ci.lock`、Playwright は `%LOCALAPPDATA%\fugu-coord\playwright-install.lock`）で直列化し、ロック取得後に再判定するダブルチェックを行う。

#### [P1-3] `live-test` の 5 シナリオがフォルダ名 `"26.2"` をハードコードしており、既定の `slot-2` / `slot-3` で必ず失敗する
- **対象箇所**:
  - `distribution/live-test/scenarios/market-sales-signal.mjs` L31-32
  - `distribution/live-test/scenarios/money-top.mjs` L140-141
  - `distribution/live-test/scenarios/price-basket.mjs` L33-34
  - `distribution/live-test/scenarios/price-table.mjs` L40-41
  - `distribution/live-test/scenarios/tax.mjs` L262-263
- **再現条件**:
  - `live-test.ps1 -Scenario tax`（または上記 5 シナリオのいずれか）を既定（`-Target auto`）で実行する。`fugu-coord.ps1` は `priority=1` の `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`）を割り当てるが、5 シナリオはいずれも `if (folder !== "26.2" || serverHome.includes("コピー")) throw new Error(...)` を持つため、`slot-2` / `slot-3` で 100% 拒否終了する。
- **影響**:
  - マルチスロット環境で既定実行すると、上記 5 シナリオが全滅する。
- **修正方針**:
  - 本番拒否（`コピー` または `26.2 - ` を含むパスを拒否）を維持しつつ、許可フォルダ名を `folder === "26.2" || /^slot-[1-9]\d*$/.test(folder)` へ拡張する（共通ヘルパー化を推奨）。

#### [P1-4] `ai-price` / `holdings` / `item-flows` シナリオに旧 `Temp\fugu-build` パスと固定ポート `8791`/`8792` が残存
- **対象箇所**:
  - `distribution/live-test/scenarios/ai-price.mjs` L20-26, L76, L85, L91, L112, L150, L251
  - `distribution/live-test/scenarios/holdings.mjs` L35-41, L285-312, L525
  - `distribution/live-test/scenarios/item-flows.mjs` L34-40, L261-288, L434
  - `distribution/live-test/overlays/ai-price.yml` L2
  - `distribution/scripts/live-test.ps1` L1048-1059（`$env:FUGU_BUILD_ROOT` 未設定）
- **再現条件**:
  1. 専用 worktree でビルドして `live-test.ps1 -Scenario ai-price` 等を実行すると、3 シナリオの `workerJar()` が分離前の旧パス `%LOCALAPPDATA%\Temp\fugu-build\fugu-economy-proposal-worker\libs` を参照し、worktree のビルド成果物を読めない（旧ディレクトリ未存在時は即失敗、存在時は `main` の古い jar を誤使用）。
  2. 上記 3 シナリオのうち 2 本を 2 スロット同時実行、または `s9-3-ttl-smoke.ps1`（固定ポート `8791`）と同時実行すると、TCP `8791` / `8792` が衝突する。
- **影響**:
  - worktree ビルド分離の破綻（別ブランチの旧 Worker jar でテストされる／起動不能）および並列テスト時のポート競合失敗。
- **修正方針**:
  - `live-test.ps1` で `$env:FUGU_BUILD_ROOT = Get-FuguBuildRoot $Root` を設定して Node へ渡し、3 シナリオの `workerJar()` は `process.env.FUGU_BUILD_ROOT` を優先参照する。
  - ポート `8791` / `8792` についてはスロット別ポート割当（オーバーレイ動的生成）にするか、`fugu-coord.ps1` のシングルトンリソース（または専用リソース）で直列化する。

#### [P1-5] `Invoke-CoordJson` / `Invoke-StageCoordJson` のフォールバック解析が複数行 JSON で必ず失敗する
- **対象箇所**:
  - `distribution/scripts/live-test.ps1` L119-144
  - `distribution/scripts/stage-prod-26.2.ps1` L150-175
  - `distribution/scripts/fugu-coord.ps1` L93-96
- **再現条件**:
  - `fugu-coord.ps1` の `Write-JsonResult` は `ConvertTo-Json -Depth 16`（`-Compress` なし）のため複数行 JSON を出力する。`Invoke-CoordJson` / `Invoke-StageCoordJson` は `2>&1` で標準エラーも混ぜた後、全体パース失敗時のフォールバックで末尾から `$cand.StartsWith("{")` な **1 行だけ** を `ConvertFrom-Json` に渡す。そのため警告・エラーメッセージが 1 行でも混入すると、単一行 `"{"` のパースが 100% 失敗し `$obj = $null` になる。
- **影響**:
  - `acquire` 成功（exit 0、台帳にリース記録済）直後にノイズが 1 行混ざっただけで呼び出し側が失敗判定し、`$script:CoordLeaseId` を保持しないまま異常終了する（結果 `finally` で明示 `release` できない）。
- **修正方針**:
  - `fugu-coord.ps1` の `Write-JsonResult` を `ConvertTo-Json -Depth 16 -Compress` に変更して常に 1 行 JSON を出力させる。
  - 呼び出し側も `2>&1` でノイズと混ざる前提なら、最後の `{ ... }` ブロックまたは 1 行 JSON を安全に抽出する（さらに標準出力と標準エラーを分離すればより堅牢）。

#### [P1-6] `stage-prod-26.2.ps1` / `live-test.ps1` の相対パス評価が PowerShell の `Set-Location` を無視し、本番判定・スロット照合をすり抜ける
- **対象箇所**:
  - `distribution/scripts/stage-prod-26.2.ps1` L106-122 (`Test-ProductionPath`), L142-148 (`Normalize-StagePath`), L180 (`Resolve-StageCoordSlot`)
  - `distribution/scripts/live-test.ps1` L111-117 (`Normalize-CoordPath`), L149 (`Resolve-CoordSlotForPath`)
- **再現条件**:
  - PowerShell 5.1 で `Set-Location 'C:\Users\12100f\Desktop\26.2 - コピー'` した後に `stage-prod-26.2.ps1 -Target '.'` を実行、または `Set-Location 'C:\Users\12100f\Desktop'` した後に `live-test.ps1 -Target '26.2'` を実行する。
  - 実機確認済の通り、`[System.IO.Path]::GetFullPath('.')` は `.NET` の `[Environment]::CurrentDirectory` を返すため PowerShell の `Get-Location` と乖離する。また `stage-prod-26.2.ps1` の `Test-ProductionPath` はジャンクション解決（`Resolve-FuguRealPath`）も行わない。
- **影響**:
  - `stage-prod-26.2.ps1 -Target '.'`（本番フォルダ内カレント時）で `Test-ProductionPath` が `$false` になり、本番保護分岐（LevelledMobs 自動適用抑止・DiscordSRV `-AllowProduction`・`prod-public-base-url.txt` 反映・`fugu-coord` スキップ）が誤動作する。
  - `live-test.ps1 -Target '26.2'` 等でスロット照合に失敗し、`COORD skipped (unregistered custom target: 26.2)` となって排他キューを素通りする。
- **修正方針**:
  - `fugu-env.ps1` の `ConvertTo-FuguFullPath` と `Resolve-FuguRealPath` を `Test-ProductionPath` / `Normalize-CoordPath` / `Normalize-StagePath` / `$unresolvedTarget` 算出のすべてに使用する。

#### [P1-7] `stage-prod-26.2.ps1` のビルド前短 TTL リース取得による失効リスクと、同一 worktree 並列ステージ時の成果物・証跡競合
- **対象箇所**:
  - `distribution/scripts/stage-prod-26.2.ps1` L230-256, L351-354, L385, L690-696, L924-928
  - `distribution/scripts/build-gacha-resourcepack.ps1` L18-22
  - `distribution/scripts/run-preflight-local.ps1` L64
- **再現条件**:
  1. `stage-prod-26.2.ps1` は L244 で `-DurationMinutes 3 -TtlMinutes 10`（ハートビートなし）のリースを確保した後に、25 モジュール以上の Gradle ビルド（L353）＋ `run-preflight-local.ps1`（L385：内部で `compute-deployment-id.ps1` と `:fugu-preflight:test :fugu-preflight:installDist` を追加ビルド）を実行する。事前予約前の隙間利用で 3.5 分にクランプされた場合や複数並列ビルドの高負荷で 10 分を超えた場合、コピー中にリースが自動回収される。
  2. 同一 worktree から 2 スロット同時に `stage-prod-26.2.ps1 -StageNext`（または `live-test.ps1 -Stage`）を実行すると、以下が同時衝突する:
     - `build-gacha-resourcepack.ps1` L18-22 が `$Root\distribution\resourcepack\FuguGachaTickets.zip` を `Remove-Item` ＋ `FileMode.CreateNew` で競合書き込み。
     - `run-preflight-local.ps1` へ `-EvidenceDir` を渡していないため、両プロセスが固定パス `$Root\distribution\spikes\evidence\s0-preflight\preflight-local.json` を同時読み書き（L385, L924-926）。
     - 同一 `$Root` / `$BuildRoot` に対して `gradlew.bat`（特に `:fugu-preflight:installDist`）が並列実行される。
- **影響**:
  - リース失効によるスロット割り込み、および並列 `-Stage` 実行時の `IOException` / `preflight-local.json` 混線。
- **修正方針**:
  - Gradle ビルドは worktree 固有の `$BuildRoot` へ出力されるため、`acquire` の **前** に実行し、スロットリースは停止確認〜プレフライト〜ファイルコピーの短時間区間のみ保持する（`live-test.ps1 -Stage` でも `-Stage` 時は `-EstimateMinutes` にステージ所要時間を加算するか、`heartbeat` を導入する）。
  - `stage-prod-26.2.ps1` L385 で `run-preflight-local.ps1` に `-EvidenceDir $PreflightDir` を渡し、L924 は `$PreflightDir\preflight-local.json`（削除前）からコピーする。
  - `build-gacha-resourcepack.ps1` は一時ファイル作成＋アトミック置換またはロックファイル保護にする。

#### [P1-8] `docs/ops/PARALLEL-SESSIONS.md` と実装の重大不一致（`stage-prod-26.2.ps1` 既定 `-Target` / `verify-slots-init.ps1 -Refresh` 欠落）
- **対象箇所**:
  - `docs/ops/PARALLEL-SESSIONS.md` L17 vs `distribution/scripts/stage-prod-26.2.ps1` L5
  - `docs/ops/PARALLEL-SESSIONS.md` L101-106 vs `distribution/scripts/verify-slots-init.ps1` L225-228
- **再現条件**:
  1. ユーザーが `slot-1` を `block -Owner user -Slot slot-1` で占有した状態で、ドキュメント L17 を信じて `stage-prod-26.2.ps1` を引数なしで実行すると、L5 の既定値が `"C:\Users\12100f\Desktop\26.2"` のため `slot-2` / `slot-3` へ回らず `slot-1` 待ちで停止する。
  2. ドキュメント L101-105 通りに再同期目的で `verify-slots-init.ps1` をオプション無しで実行すると、L225-228 により既存スロットが全てスキップされ再同期されない。
- **影響**:
  - 運用手順通りに実行しても想定したスロット割当・再同期が動かない。
- **修正方針**:
  - `stage-prod-26.2.ps1` は後方互換のため既定 `26.2` を維持するなら、`PARALLEL-SESSIONS.md` L17 に「`stage-prod-26.2.ps1` は `-Target auto` 指定時に空きスロットを自動確保（無指定時は `slot-1` 対象）」と正確に明記する（あるいは既定を `auto` に統一する）。
  - `PARALLEL-SESSIONS.md` セクション 5 に、初回作成コマンド（オプションなし）と再同期コマンド（`-Refresh` 付き、かつ `slot-1` 停止・対象スロット未使用が前提・`robocopy /MIR` で差分削除される旨）を明記する。

---

### P2（中〜低重要度：改善推奨）

#### [P2-1] `FuguGacha` の内蔵 HTTP サーバーポート `8165` が `slot-2` / `slot-3` 同時起動で競合する
- **対象箇所**: `distribution/scripts/verify-slots-init.ps1` L184-187, L267 / `fugu-gacha/src/main/java/dev/fugu/gacha/GachaResourcePackService.java` L77-105
- **再現条件**: `slot-2` と `slot-3` で Paper を同時起動する（双方の `plugins/FuguGacha/config.yml` が `ticket-resource-pack.http-port: 8165` のまま）。
- **影響**: 後発スロットで `java.net.BindException` の `WARNING` が出力され、チケット用リソースパック配信が無効化される（起動ログは `live-test.ps1` の `logOffset` 計測前なので通常シナリオは通るが、リロード時やリソースパック検証では `Exception` 検知で失敗する）。
- **修正方針**: `verify-slots-init.ps1` で複製後に `plugins\FuguGacha\config.yml` の `http-port` をスロット別（例: `slot-2=8166`, `slot-3=8167`）へ書き換える。

#### [P2-2] `build-client-installer.ps1` の非 ASCII 判定が `C:\fugu-work` の実体一致を確認せずリダイレクトする
- **対象箇所**: `distribution/scripts/build-client-installer.ps1` L145
- **再現条件**: `main` 以外の非 ASCII パス配下に worktree を作り `build-client-installer.ps1` を実行すると、`C:\fugu-work\gradlew.bat` が存在する限り無条件で `C:\fugu-work`（実体は `main`）をビルドしてしまう。
- **修正方針**: `(Resolve-FuguRealPath "C:\fugu-work").ToLowerInvariant() -eq (Resolve-FuguRealPath $Root).ToLowerInvariant()` を条件に追加する。

#### [P2-3] BOM なし UTF-8 の `live-test.ps1` 内に日本語リテラル `"コピー"` が残存
- **対象箇所**: `distribution/scripts/live-test.ps1` L102, L288, L433, L708
- **再現条件**: 日本語 Windows の PowerShell 5.1 で BOM なしの `live-test.ps1` を実行すると、`"コピー"` が CP932 として誤読され、`Test-OurPaperAlive`（L288）・`Stop-MarkedPaper`（L433）・`Backup-ScenarioConfigs`（L708）・`fugu-env.ps1` 不在時フォールバック（L102）の本番文字列検知が機能しない（`Assert-NotProduction` は `fugu-env.ps1` 存在時は `Assert-FuguNotProduction` 経由で保護されている）。
- **修正方針**: `Assert-FuguNotProduction` / `stage-prod-26.2.ps1` 同様に UTF-8 バイト列比較ヘルパーへ統一するか、`live-test.ps1` を UTF-8 BOM 付きで保存する。

#### [P2-4] 補助スクリプトおよび生成 `.bat` の残存固定値（ポート・一時ファイル・環境変数）
- **対象箇所**:
  - `distribution/scripts/s9-3-ttl-smoke.ps1` L63（固定ポート `8791` が `ai-price` 等および並列実行と衝突）、L104（`$env:TEMP\s9-3-tiny.png` 固定名）、L198（`$Work` 未削除）
  - `distribution/scripts/s9-1-upload-smoke.ps1` L37（`$env:TEMP\s9-1-visible.png` 固定名）、L14（`--no-daemon` 未指定）、L26-50（共有 `8787` 利用時に `media-gw` リース未取得）
  - `distribution/scripts/security-smoke.ps1` L266 (`18788`), L284/297/303 (`18789`) が `-Port` パラメータを変更しても固定のまま
  - `distribution/scripts/stage-prod-26.2.ps1` L755, L808（`start-gateway.bat` / `start-worker.bat` 内の `JAVA_HOME=C:\fugu-work\tools\jdk-25` 固定。L865 の `start.bat` は `$JavaHome` 使用済）
  - `distribution/scripts/live-test.ps1` L176-180 / `stage-prod-26.2.ps1` L207-211（`$canonical` フォールバックが `$env:FUGU_VERIFY_SLOTS_ROOT` を未参照）
  - （参考・対象外）`distribution/spikes/run-s3-spike.ps1` L25 に旧 `Temp\fugu-build` 参照あり
- **修正方針**: `s9-3-ttl-smoke.ps1` / `security-smoke.ps1` は動的ポートまたは `-Port` 基準のオフセット・一時ファイルの一意化（`$Work` 配下）へ変更し、`stage-prod-26.2.ps1` L755/L808 も `$JavaHome` を埋め込む。

#### [P2-5] `docs/ops/PARALLEL-SESSIONS.md` / `AGENTS.md` の手順不足と `real-client-test.ps1` 統合手順の行番号ズレ・抜漏
- **対象箇所**: `docs/ops/PARALLEL-SESSIONS.md` L90-95, L142-143, L147-174 / `AGENTS.md` L31-32
- **詳細**:
  1. `AGENTS.md` L31 で必須化した `fugu-coord.ps1 reserve` の具体コマンド例、および予約チェックイン時に `live-test.ps1 -Owner <同じOwner> -ReservationId <resId>` で **`-Owner` を一致させる必要がある** 点（不一致時は `reservation_owner_mismatch`）が `PARALLEL-SESSIONS.md` に未記載。また `AGENTS.md` L32 の `acquire -Resources merge` 完了後の `release -LeaseId <id>` も省略されている。
  2. セクション 7（`real-client-test.ps1` 統合手順）の参照行番号が現行 `main`（`C:\Users\12100f\Desktop\じさく\distribution\scripts\real-client-test.ps1`）と約 18〜20 行ずれている（`829〜832`→実 L847-850、`845`→実 L863、`881`→実 L899、`958`→実 L978、`1036〜1070`→実 L1056-1085）。加えて、(a) `Get-ServerProp` / `Set-ServerProps` の `rcon.port` 欠落対応、(b) L848-850 の `25575` 固定チェック削除、(c) L867 `$EvidenceDir` へのスロット/PID 付与による同一秒衝突対策が手順から抜けている。
  3. セクション 4 ケース B 方法 2（L92）の `git stash push -u` は `FuguGachaTickets.zip` や大量の未追跡証跡ファイルを巻き込む恐れがあるため、変更ファイル限定（`git stash push -m "wip-handoff" -- <files>`）と `git stash apply`（確認後 `drop`）を推奨すべき。
  4. セクション 6（L143）で「同じスロットに対してもう一度 `live-test.ps1` を実行」とあるが、既定が `-Target auto` のため、該当スロットを確実に復元するには `-Target <スロットパス>` の指定が必要。
- **修正方針**: 上記 4 点を `docs/ops/PARALLEL-SESSIONS.md`（および `AGENTS.md` L32 の `release` 追記）へ反映する。

---

## 4. 最終判定

**判定: FAIL**

- `P0` が 2 件（`check-main-clean` の worktree 誤検査、`-KeepServer` 時の即時リース回収による稼働中 Paper 破壊）および `P1` が 8 件（同一秒証跡衝突、`npm ci`/Playwright 競合、5 シナリオの `26.2` 固定による `slot-2`/`slot-3` 全滅、3 シナリオの旧 `fugu-build`・ポート固定、複数行 JSON フォールバック破綻、相対パス評価の `Set-Location` 乖離、`stage-prod-26.2.ps1` のビルド前短 TTL と並列競合、運用ドキュメントと実装の不一致）検出されたため、`T-PARALLEL-COORD.md` の完了条件（`P0: 0 / P1: 0`）を満たしていません。
- 上記 `P0`・`P1` を全て解消した上で、再パトロールおよびマルチスロット並列実機テスト（少なくとも `slot-2` / `slot-3` 同時起動＋`tax` 等のシナリオ＋`-KeepServer` 挙動＋worktree 内からの `check-main-clean`）を実施してください。
