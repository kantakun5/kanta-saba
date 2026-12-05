# 独立パトロール再監査レポート（Patrol B Round 2：検証スクリプト統合・並列衝突・運用ドキュメント）

- **対象バッチ**: `T-PARALLEL-COORD`（ブランチ `feat/parallel-coord` / worktree `C:\Users\12100f\.local\share\opencode\worktree\779a04\parallel-coord`）
- **監査日**: 2026-12-05
- **前段レポート**: `docs/audits/2026-12-05-T-PARALLEL-COORD-patrol-integration.md`（Round 1: FAIL / P0: 2 / P1: 8 / P2: 5）
- **総合判定**: **FAIL**（`P0: 0件` / `P1: 2件` / `P2: 5件`）

> Round 1 の **P0 全 2 件は完全修正** を実測確認しました。P1 全 8 件のうち 7 件および P2 全 5 件も概ね解消されていますが、再監査で **P1 が 2 件**（Round 1 P1-2 の `npm ci` ロック素通り競合の修正漏れ 1 件、`docs/ops/PARALLEL-SESSIONS.md` L73 の `reserve -Minutes 20` 黙殺リグレッション 1 件）検出されたため、完了条件（`P0: 0 かつ P1: 0`）により厳格判定で **FAIL** とします。

---

## 1. Round 1 全指摘（15 件）の再検証結果

| Round 1 ID | 概要 | 再検証結果 | 確認根拠（コード・構文・実測プローブ） |
|---|---|---|---|
| **P0-1** | `check-main-clean` の worktree 誤検査 | **解消済** | `fugu-coord.ps1` L1910-2031 で `git worktree list --porcelain` から `branch refs/heads/main` を自動特定。本 worktree から実測し `repoRoot="C:\Users\12100f\Desktop\じさく"`, `checkedBranch="main"`, `clean=false`, `dirtyCount=650` を正常返却。 |
| **P0-2** | `live-test.ps1 -KeepServer` 終了直後のリース回収・起動前失敗時リーク | **解消済** | `live-test.ps1` L932 で `-OwnerPid 0` 取得→Paper 起動後 L1130-1143 で `heartbeat -OwnerPid $script:PaperPid` 更新→L1223/L1232 で未起動失敗時は `Invoke-Cleanup` & `release`。隔離 CoordDir で「子プロセス生存中は `reap` 回収 0、終了後は回収 1」「`-KeepServer` 起動前失敗で即 `COORD released` (`leases=[]`)」を実測確認。 |
| **P1-1** | `live-test.ps1` の同一秒証跡・`profiles-$stamp` 衝突 | **解消済** | `live-test.ps1` L1065-1076 で `$runId = "$stamp-$slotTag-p$PID"` 化し、`$stem` / `$profiles` すべてにスロット名＋PID を付与。 |
| **P1-2** | `live-test.ps1` の同時 `npm ci` / Playwright 無排他 | **一部未解消（P1-R2-2）** | `Invoke-WithExclusiveLock` は導入されたが、L1014 の `if (-not (Test-Path $nodeModulesDir))` を**ロック外**で判定しているため、`npm ci` がディレクトリを作成した直後の後発プロセスがロックを素通りする競合（Round 1 で明示指摘済）が残存。 |
| **P1-3** | 5 シナリオのフォルダ名 `"26.2"` ハードコード | **解消済** | `market-sales-signal.mjs` L32、`money-top.mjs` L141、`price-basket.mjs` L34、`price-table.mjs` L41、`tax.mjs` L263 すべてで `folder === "26.2" || /^slot-[1-9]\d*$/.test(folder)` へ拡張（`コピー` / `26.2 - ` 拒否維持）。他シナリオに同様の固定なしを grep 確認、`node --check` 全通過。 |
| **P1-4** | `ai-price`/`holdings`/`item-flows` の旧 `fugu-build` と固定ポート `8791`/`8792` | **解消済** | 3 シナリオの `workerJar()` が `process.env.FUGU_BUILD_ROOT` を優先参照し、`live-test.ps1` L1179 が `Get-FuguBuildRoot $Root` を受け渡し（L1202-1206 で復元）。さらに `live-test.ps1` L929 で 3 シナリオに `verify-server,media-gw` を要求し、`s9-3-ttl-smoke.ps1` L63-69 は `TcpListener(Loopback, 0)` の動的ポートへ変更。隔離 CoordDir で `verify-server,media-gw` の 2 本目ブロック（`resource_busy:media-gw`）・他シナリオ並列許可・`ReservationId` 併用成功を実測確認。 |
| **P1-5** | `Invoke-CoordJson` / `Invoke-StageCoordJson` の複数行 JSON フォールバック破綻 | **解消済** | `fugu-coord.ps1` L100 を `ConvertTo-Json -Depth 16 -Compress` 化。`live-test.ps1` L173-187 / `stage-prod-26.2.ps1` L196-210 も前後ノイズ混入の 1 行 JSON・複数行 JSON 双方を正しく抽出できることをプローブ確認。 |
| **P1-6** | `stage-prod-26.2.ps1` / `live-test.ps1` の相対パス `Set-Location` 無視 | **解消済** | 両スクリプトが `ConvertTo-FuguFullPath`（`GetUnresolvedProviderPathFromPSPath`）と `Resolve-FuguRealPath` を使用。`Set-Location 'C:\Users\12100f\Desktop\26.2 - コピー'` 下で `live-test.ps1 -Target '.'` が `EXIT 2 (REFUSAL)`、`stage` の `Test-ProductionPath('.') = True`、`Desktop` 下で `Resolve-StageCoordSlot('26.2') = slot-1` を実測確認。 |
| **P1-7** | `stage-prod-26.2.ps1` のビルド前短 TTL と並列競合 | **解消済（P2 残件あり）** | `stage-prod-26.2.ps1` L326-372 で Gradle ビルドを `acquire`（L382-417, `-DurationMinutes 5 -TtlMinutes 15`）前へ移動。`run-preflight-local.ps1` に `-EvidenceDir $script:PreflightEvidenceDir`（`s0-preflight-stage-$PID`）を渡し L980-988 でコピー・L1038-1040 で掃除。`live-test.ps1 -Stage` は見積に +5 分加算（L930）。`build-gacha-resourcepack.ps1` は排他ロック＋一時ファイル化済（ただし `File.Replace` の `$null` 引数不具合を P2-R2-1 として記録）。 |
| **P1-8** | `PARALLEL-SESSIONS.md` と実装の不一致（`stage` 既定・`-Refresh`） | **解消済（新規 P1-R2-1 発生）** | L17 に `stage-prod-26.2.ps1` 無指定=`slot-1` / `-Target auto`=自動確保を明記、L122-132 に初回作成と `-Refresh` 再同期＋前提警告を明記。ただし P2-5 対応で追記した L73 の `reserve -Minutes 20` に新規不一致（P1-R2-1）。 |
| **P2-1** | `FuguGacha` HTTP ポート `8165` 衝突 | **解消済** | `verify-slots-init.ps1` L188-236, L260-261, L372-374 で `slot-2=8166`, `slot-3=8167` に書換。`-DryRun` および `fugu-gacha/src/main/resources/config.yml` 複製への適用プローブで `  http-port: 8166` 反映を確認。 |
| **P2-2** | `build-client-installer.ps1` の非 ASCII `C:\fugu-work` 誤誘導 | **解消済** | L145-149 で `(Resolve-FuguRealPath 'C:\fugu-work').ToLowerInvariant() -eq (Resolve-FuguRealPath $Root).ToLowerInvariant()` を検証するよう修正。 |
| **P2-3** | BOM なし `live-test.ps1` の日本語リテラル `"コピー"` | **解消済** | `live-test.ps1` は `nonAsciiBytes=0` の完全 7-bit ASCII 化完了。`Test-HasProdCopyMarker`（UTF-8 バイト列照合）を L96-109, L138, L340, L485, L760 に適用済。 |
| **P2-4** | 補助スクリプト・`.bat` の固定値残存 | **解消済（軽微 P2 あり）** | `s9-3-ttl-smoke.ps1`（動的ポート・`$Work` 内 PNG・`$Work` 削除）、`s9-1-upload-smoke.ps1`（`--no-daemon`・一意 PNG & 削除）、`security-smoke.ps1`（`$Port+1`/`$Port+2`）、`stage-prod-26.2.ps1` L811/L864（`$JavaHome` 化）、`live-test.ps1`/`stage-prod-26.2.ps1` の `$env:FUGU_VERIFY_SLOTS_ROOT` 参照を確認。 |
| **P2-5** | `PARALLEL-SESSIONS.md`/`AGENTS.md` 手順・`real-client-test.ps1` 行番号ズレ | **概ね解消（L73 のみ P1-R2-1）** | `AGENTS.md` L1-19 無欠損（`git diff main -- AGENTS.md` 確認）・L32 `release` 追記完了。`PARALLEL-SESSIONS.md` の `git stash push -- <files>`＋`apply`/`drop`（L111-114）、クラッシュ復元 `-Target` 明示（L168）、セクション 7 の `main` 側 `real-client-test.ps1` 実ファイル行番号（L114-142, L181-194, L847-852, L863, L867, L899, L978, L1056-1090, L1059, L1065）すべて実ファイルと **1 行のズレもなく完全一致**。 |

---

## 2. 構文・文字コード・実測プローブ結果サマリ

1. **PowerShell 5.1 構文解析（`Language.Parser::ParseFile`）**: 対象 13 スクリプトすべて **`parseErrs=0`**。
   - Pure 7-bit ASCII（`bom=False`, `nonAsciiBytes=0`）: `live-test.ps1`, `build-gacha-resourcepack.ps1`, `build-client-installer.ps1`, `run-preflight-local.ps1`, `compute-deployment-id.ps1`, `s9-3-ttl-smoke.ps1`, `fugu-env.ps1`
   - UTF-8 BOM 付き（日本語メッセージ安全）: `fugu-coord.ps1`, `verify-slots-init.ps1`, `test-parallel-coord.ps1`
   - BOM なし＋コメント/出力メッセージのみ非 ASCII（主として `—` em-dash、条件分岐・パス判定への影響なし）: `stage-prod-26.2.ps1` (84B), `s9-1-upload-smoke.ps1` (3B), `security-smoke.ps1` (3B)
2. **Node.js 構文チェック（`node --check`）**: 対象 8 シナリオ `.mjs` すべて `exit=0`。
3. **実測プローブ（隔離 CoordDir 使用・本番/実スロット非接触）**:
   - `fugu-coord.ps1 check-main-clean -Json`（worktree 実行）→ `main` (`C:\Users\12100f\Desktop\じさく`) を正確に検査。
   - `acquire -Resources 'verify-server,media-gw'` → 1 本目成功・2 本目 `resource_busy:media-gw` で直列化・`verify-server` のみ別スロット並列許可・`ReservationId` チェックイン成功。
   - `heartbeat -OwnerPid <childPid>` → 生存中 `reap=0`、子終了後 `reap=1`。
   - `live-test.ps1 -KeepServer` 起動前エラー → `COORD released` でリース残存 0。
   - `Set-Location '26.2 - コピー'` + `-Target '.'` → `live-test.ps1` が `EXIT 2 (REFUSAL)`、`stage` の `Test-ProductionPath('.') = True`。
   - `fugu-coord.ps1 reserve ... -InMinutes 15 -Minutes 20` → **`startAt=08:30:02` / `endAt=08:40:02`（10 分予約になり `-Minutes 20` が黙殺されることを検出）**。
   - PowerShell 5.1 `[System.IO.File]::Replace($a, $b, $null, $true)` → **常に `MethodInvocationException`（「パスの形式が無効です。」）を送出、`$null` を `[NullString]::Value` にすると成功することを実測確認**。

---

## 3. 残存指摘事項一覧

### P0（致命的）

なし（**0 件**）

---

### P1（高重要度：マージ前に修正必須 — **2 件**）

#### [P1-R2-1] `docs/ops/PARALLEL-SESSIONS.md` L73 の `reserve -Minutes 20` が `fugu-coord.ps1` で黙殺され 10 分予約になる（新規リグレッション）
- **対象箇所**:
  - `docs/ops/PARALLEL-SESSIONS.md` L72-73
  - `distribution/scripts/fugu-coord.ps1` L20-22, L1135-1153
- **再現条件**:
  - `docs/ops/PARALLEL-SESSIONS.md` L73 のコマンド例をそのまま実行する:
    ```powershell
    powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 reserve -Owner ses-a -Slot slot-2 -InMinutes 15 -Minutes 20 -Purpose "live-test:tax" -Json
    ```
  - `fugu-coord.ps1` は `block` 用に `[int]$Minutes = 0` を宣言しているため未知パラメータエラーにならず `exit 0` で成功するが、`"reserve"` 分岐（L1135-1153）は `$DurationMinutes`（既定 `10`）のみを参照し `$Minutes` を参照しない。実測でも `startAt=08:30:02` に対し `endAt=08:40:02`（**20 分ではなく 10 分**）が登録された。
- **影響**:
  - `AGENTS.md` L31 に従ってドキュメント例から 20 分予約を入れたつもりでも 10 分しか確保されない。さらに予約チェックイン時の `acquire -ReservationId` はリースの `expiresAt` を予約 `endAt` に合わせるため、10 分超の実機シナリオ（`tax` / `holdings` 等）の途中でリースが期限切れ回収され、別セッションが同一スロットへ割り込んで検証サーバーを破壊する。
- **修正方針**:
  - `docs/ops/PARALLEL-SESSIONS.md` L73 を `-DurationMinutes 20` に修正する。
  - 併せて `distribution/scripts/fugu-coord.ps1` L1137 でも `block`（L1284）と同様に `$resDuration = if ($Minutes -gt 0) { $Minutes } else { $DurationMinutes }` を採用し、`-Minutes` 指定時にも黙殺されないようにする。

#### [P1-R2-2] `live-test.ps1` の `npm ci` / Playwright インストール排他がロック外事前判定により素通りする（Round 1 P1-2 の修正漏れ）
- **対象箇所**: `distribution/scripts/live-test.ps1` L1013-1054
- **再現条件**:
  1. 新規 worktree（`distribution/live-test/node_modules` 未存在）で 2 スロットが数秒差で `live-test.ps1` を起動する。
  2. 先発 A が L1014 を通過して `.npm-ci.lock` を取得し `npm ci` を開始すると、約 0.5 秒後に `node_modules` ディレクトリ自体が作成され、以降のパッケージ展開に 10〜20 秒かかる。
  3. 後発 B が L1014 に到達すると、`if (-not (Test-Path -LiteralPath $nodeModulesDir))` が **`$false`（ディレクトリ存在）と判定され、`.npm-ci.lock` を取得せず素通り**し、展開途中の不完全な `node_modules` に対して L1035（`import { chromium } from 'playwright'`）および `node .\run.mjs` を実行して `ERR_MODULE_NOT_FOUND` 等で失敗する。
  4. 同様に L1035 でも `playwright-install.lock` 外で `fs.existsSync(chromium.executablePath())` をチェックしているため、先発が `chrome.exe` を展開した直後（付随 DLL/リソース展開前）に後発がロックを素通りし得る。また `npm ci` が途中で異常終了した場合も空の `node_modules` が残るだけで次回以降スキップされる。
- **影響**:
  - Round 1 P1-2 で明示指摘した「`node_modules` 作成直後の後発素通り」競合が未解消のまま残存しており、初回並列起動で再現する。
- **修正方針**:
  - `npm ci` 正常完了後（`$LASTEXITCODE -eq 0`）にのみ作成する完了マーカー（例: `Join-Path $nodeModulesDir ".fugu-npm-ci-ok"`）を用い、ロック外・ロック内双方でその完了マーカーの存在を判定する（ロック取得後に `node_modules` があり完了マーカーが無い場合は不完全状態として `npm ci` を再実行する）。
  - Playwright についても同様に完了マーカー（例: `%LOCALAPPDATA%\fugu-coord\playwright-chromium.ok`＋実行ファイル実在確認）を用いるか、チェック自体を `playwright-install.lock` 内で実行する。

---

### P2（中〜低重要度：改善推奨 — **5 件**）

#### [P2-R2-1] `build-gacha-resourcepack.ps1` L81 の `[System.IO.File]::Replace` が PowerShell 5.1 で常に例外送出し `Move-Item` へフォールバックする
- **対象箇所**: `distribution/scripts/build-gacha-resourcepack.ps1` L31, L81, L98
- **詳細**:
  - Windows PowerShell 5.1 では .NET メソッドの `string` 引数に `$null` を渡すと空文字 `""` へ暗黙変換されるため、L81 の `[System.IO.File]::Replace($TmpZip, $Zip, $null, $true)` は毎回 `MethodInvocationException`（「パスの形式が無効です。」）を送出し（実測確認済）、常に `catch` 側の非アトミックな `Move-Item -Force` へ落ちる（排他ロック `$Zip.lock` 自体は効いているため同時書込衝突は防げるが、外部読取側へのアトミック置換になっていない）。
  - 加えて L98 で `$LockPath` を毎回 `Remove-Item` しているため、Windows NTFS の delete-pending 瞬間に後発の `File.Open` が `IOException` ではなく `UnauthorizedAccessException` を受ける可能性がある（L31 は `IOException` のみ捕捉）。
- **修正方針**: L81 の第 3 引数を `verify-slots-init.ps1` L132 と同様に `[NullString]::Value` に変更し、L31 は `UnauthorizedAccessException` もリトライ対象に含める（またはロックファイルを `$env:TEMP` 等へ逃がし削除不要とする）。

#### [P2-R2-2] `live-test.ps1` L27 / `stage-prod-26.2.ps1` L39 で `Ensure-FuguWorktreeArtifacts` の戻り値が標準出力へ漏出する
- **対象箇所**: `distribution/scripts/live-test.ps1` L27 / `distribution/scripts/stage-prod-26.2.ps1` L39
- **詳細**: `Ensure-FuguWorktreeArtifacts $Root` は `$dst` パスをパイプラインへ返すため、`live-test.ps1` / `stage-prod-26.2.ps1` 実行時の先頭行に `...\distribution\artifacts` が毎回生出力される（実測確認済）。
- **修正方針**: `[void](Ensure-FuguWorktreeArtifacts $Root)` または `| Out-Null` とする。

#### [P2-R2-3] `live-test.ps1 -KeepServer` で Paper 起動直後に `Wait-PaperReady` 失敗した場合の `finally` 挙動
- **対象箇所**: `distribution/scripts/live-test.ps1` L1223, L1232-1234
- **詳細**: `-KeepServer` 指定時に `Start-Process` 成功（`$script:PaperPid -gt 0`）直後に Paper がクラッシュして `Wait-PaperReady` が例外を投げた場合、Paper は既に終了しているのに `finally` が `Invoke-Cleanup` と即時 `release` をスキップし「release manually」と警告する（ただし `heartbeat` で `ownerPid` が Paper PID へ更新済のため次回 `reap` で自動回収され、設定も次回実行の `Restore-FromMarker` で復元はされる）。
- **修正方針**: L1223 / L1232 の判定に「Paper が生存中（`Test-OurPaperAlive` または `-not $script:PaperProc.HasExited`）」を加えるとなお安全。

#### [P2-R2-4] 補助スクリプトおよび同一 worktree 並列ステージ時の残存小課題
- **対象箇所**:
  - `distribution/scripts/s9-3-ttl-smoke.ps1` L48（`gradlew.bat` に `--no-daemon` 未指定）、L181（証跡ファイル名 `s9-3-ttl-smoke-$stamp.json` に `-p$PID` なし）
  - `distribution/scripts/stage-prod-26.2.ps1` L746（`build-gacha-resourcepack.ps1` 呼び出し後の `$LASTEXITCODE` 未確認）、および同一 worktree から 2 スロット同時に `stage-prod-26.2.ps1` を走らせた場合の同一 `$BuildRoot` に対する同時 `gradlew.bat` / `:fugu-preflight:installDist` 競合（通常運用では別 worktree で `$BuildRoot` 分離されるため影響は限定的）
  - `distribution/scripts/s9-1-upload-smoke.ps1`（ポート `8787` 利用時の `media-gw` リース未連携）
- **修正方針**: 余裕時に順次整備。

#### [P2-R2-5] `docs/ops/PARALLEL-SESSIONS.md` L33 の `media-gw` 用途説明
- **対象箇所**: `docs/ops/PARALLEL-SESSIONS.md` L33
- **詳細**: `media-gw` の説明が「MediaGateway 共有テスト（`8787`）」のみだが、実装上 `live-test.ps1` L929 で `ai-price` / `holdings` / `item-flows`（ポート `8791`/`8792`）の直列化にも兼用している。
- **修正方針**: 「MediaGateway（`8787`）および `ai-price`/`holdings`/`item-flows`（`8791`/`8792`）の共有ポート直列化」と追記すると運用上の誤解がなくなる。

---

## 4. 最終判定

- **残件数**: **`P0: 0 件` / `P1: 2 件` / `P2: 5 件`**
- **判定**: **FAIL**

Round 1 の致命的課題（P0 2 件）と主要課題の大半は確実に修正されています。残り **P1 2 件**（`P1-R2-1`: `PARALLEL-SESSIONS.md` L73 の `reserve -Minutes 20` → `-DurationMinutes 20` ＆ `fugu-coord.ps1` `reserve` の `-Minutes` 対応、`P1-R2-2`: `live-test.ps1` L1014-1054 の `npm ci` / Playwright ロック完了マーカー化）を修正すれば、`P0: 0 / P1: 0` で PASS 可能な状態です（併せて `P2-R2-1` の `[NullString]::Value` 化も 1 行修正のため同時対応を推奨します）。
