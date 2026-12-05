# B-144 Wave 4 配備基盤安全化 独立パトロール報告書

- **実施日**: 2026-12-05
- **担当**: パトロール担当（Gemini 4 Neon）
- **対象ファイル**:
  1. `distribution/scripts/controller-set-desired.ps1`
  2. `distribution/scripts/stage-prod-26.2.ps1`
  3. `distribution/scripts/rollback-26.2.ps1`
  4. `distribution/scripts/test-stage-epoch-rollback.mjs`
- **照合計画書**: `docs/batches/B-144-ECONOMY-WAVE4-DEPLOY-AND-FINAL-VERIFY.md`
- **照合実装**: `fugu-core-paper/src/main/java/dev/fugu/core/control/ControlPlane.java` / `fugu-contracts/src/main/java/dev/fugu/contracts/ids/DeploymentId.java` / `fugu-controller/src/main/java/dev/fugu/controller/DesiredStateSnapshot.java`
- **総合判定**: **PASS**（Round 2 再検証完了: 残存 P0: 0件 / P1: 0件 / P2: 0件。Round 1 指摘 P0: 1件 / P1: 3件 / P2: 3件すべて解消確認）

---

## 1. 指摘件数サマリ

| 重要度 | 件数 | 概要 |
| --- | ---: | --- |
| **P0** | 1 | 相対パス指定時の `$PWD` と `[Environment]::CurrentDirectory` 乖離による本番ガード突破＆読書き先ズレ |
| **P1** | 3 | `rollback-26.2.ps1` の NTFS 代替データストリーム（ADS）許可 / `controller-set-desired.ps1` の `deploymentId` 大小文字比較と Java 側の不一致 / Node.js DB 読取の `process.exit(0)` と空 stdout サイレントフォールバック |
| **P2** | 3 | NTFS 8.3 短縮名による `.jar.disabled` 誤バックアップ＆ロールバック失敗 / 空 `manifest.files` 許容と事前検証順序 / 自動テストのセキュリティ・境界カバレッジ不足 |

---

## 2. 指摘事項詳細

### [P0-1] 相対パス指定時の `$PWD` と `[Environment]::CurrentDirectory` 乖離により本番ガードを突破・別ディレクトリへ読書きする

- **対象箇所**:
  - `distribution/scripts/rollback-26.2.ps1:62-67, 114-120, 142, 189, 225`
  - `distribution/scripts/stage-prod-26.2.ps1:94-99, 192, 219, 306`
  - `distribution/scripts/controller-set-desired.ps1:28-29, 136-151`
- **問題内容**:
  Windows PowerShell 5.1 では `Set-Location`（`cd`）を実行しても .NET の `[System.Environment]::CurrentDirectory` は更新されない。一方、`[System.IO.Path]::GetFullPath(...)` および `[System.IO.File]::ReadAllText / WriteAllText / Replace / Move` は `[Environment]::CurrentDirectory` 基準で相対パスを解決し、`Test-Path` / `Get-ChildItem` / `Copy-Item` / `New-Item` は PowerShell の `$PWD` 基準で解決する。
  1. **本番ガードの完全突破（最悪ケース）**: 運用者が PowerShell で `cd "C:\Users\12100f\Desktop\26.2 - コピー"` へ移動した状態で `rollback-26.2.ps1 -Target "."` を実行すると、`Test-ProductionPath "."` 内の `[System.IO.Path]::GetFullPath(".")` がプロセス起動時のディレクトリ（例: `C:\Users\12100f\Desktop\じさく`）を返すため、`"26.2 - "` にも `"コピー"` にも一致せず **`$false` を返して `-AllowProduction` なしで本番ガードをすり抜ける**。続く `Test-Path` / `Get-ChildItem` / `Copy-Item` は `$PWD`（本番 `26.2 - コピー`）に対して実行されるため、本番ファイルが無断上書きされる。
  2. **コマンドレットと .NET API のスプリットブレイン**: `controller-set-desired.ps1`、`stage-prod-26.2.ps1`、`rollback-26.2.ps1` のいずれでも、相対パスの `-Target` や `-BackupDir` を渡すと `Test-Path` / `New-Item` と `[System.IO.File]::*` が別ディレクトリを参照する。さらに `stage-prod-26.2.ps1:306` ではスクリプト自身が `Set-Location $Root` を実行するため、ビルドあり実行時の相対 `-Target` は途中からリポジトリルート基準へずれる。
- **修正方針**:
  - 3 スクリプトすべての先頭で、受け取ったパス引数（`$Target`、`$BackupDir`、`$Manifest` 等、空文字でないもの）を PowerShell の実現在地ベースで即時正規化する:
    ```powershell
    $Target = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Target)
    ```
  - `Test-ProductionPath` 内でも `[System.IO.Path]::GetFullPath($PathText)` ではなく `$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($PathText)` を使用し、相対パス・`.`・`..`・末尾スラッシュのいずれも `$PWD` 基準の実パスで確実に判定する。

---

### [P1-1] `rollback-26.2.ps1` の `Test-AllowedRollbackRelPath` が NTFS 代替データストリーム（ADS: `:`）を拒否できない

- **対象箇所**:
  - `distribution/scripts/rollback-26.2.ps1:100-112`
- **問題内容**:
  ```powershell
  if ($RelPath -match '^plugins/Fugu[^/]*\.jar$') { return $true }
  ```
  `[^/]*` がコロン `:` を許容するため、`manifest.json` に `"relPath": "plugins/FuguCore.jar:evil.jar"` のような NTFS 代替データストリーム（ADS）パスが書かれていた場合:
  - `Contains('\0')`・`Contains('\')`・`[Path]::IsPathRooted(...)`・`.`/`..` チェックをすべて通過する。
  - `^plugins/Fugu[^/]*\.jar$` にマッチして `$true` となり、`Copy-Item -LiteralPath ... -Destination "...\plugins\FuguCore.jar:evil.jar"` で NTFS 代替データストリーム書込が許可されてしまう。
- **修正方針**:
  - `Test-AllowedRollbackRelPath` でコロン `:` を明示拒否する（`if ($RelPath.Contains(':')) { return $false }`）。
  - JAR ファイル名の許可文字を `^plugins/Fugu[A-Za-z0-9._-]*\.jar$` に限定し、さらに `..` や末尾ドット/空白を拒否する。
  - 併せて、解決後の `$srcPath` / `$dstPath` がそれぞれ正規化済み `$BackupDir + "\"` / `$Target + "\"` の厳密な配下であることを前方一致検証（`StartsWith(..., StringComparison.OrdinalIgnoreCase)`）して多層防御する。

---

### [P1-2] `controller-set-desired.ps1` と `ControlPlane.adoptTx` の `deploymentId` 大文字小文字判定が不一致

- **対象箇所**:
  - `distribution/scripts/controller-set-desired.ps1:19, 112, 128, 140`
  - `distribution/scripts/rollback-26.2.ps1:195`
  - （比較対象: `fugu-core-paper/src/main/java/dev/fugu/core/control/ControlPlane.java:82-84`, `fugu-contracts/src/main/java/dev/fugu/contracts/ids/DeploymentId.java:5`）
- **問題内容**:
  - `ControlPlane.adoptTx` の `request.deploymentId().equals(current.deploymentId())` は Java `record DeploymentId(String value)` の `String.equals` による**大文字小文字を区別する完全一致**である。
  - 一方、`controller-set-desired.ps1` は 19 行目で大文字 16 進（`^[0-9a-fA-F]{64}$`）を受け入れ、112 行目・128 行目で `.ToLowerInvariant()` による**大文字小文字無視比較**を行いながら、140 行目では `$DeploymentId` を**小文字化せずそのまま JSON 出力**している。
  - DB に小文字 `aaaa...`（`control_epoch = 6`）がある状態で大文字 `-DeploymentId AAAA...` が渡された場合（または `rollback-26.2.ps1` 経由でバックアップ内が大文字だった場合）、`controller-set-desired.ps1` は同一とみなして `controlEpoch = 6` のまま `"deploymentId": "AAAA..."` を書き込み、起動時の `ControlPlane.adoptTx` が `INVALID_ARGUMENT` を返して `FuguCore` がプラグイン無効化（起動失敗）する。
  - 明示 `-ControlEpoch 6 -DeploymentId AAAA...` でも拒否されず同様の起動失敗を引き起こす。
- **修正方針**:
  - バリデーション直後に `$DeploymentId = $DeploymentId.ToLowerInvariant()` で正規化（canonical 小文字 64 hex 化）した上で、既存 `$curDeployment` との比較を大文字小文字区別の `-ceq` / `-cne` で行う（万一 DB に大文字が残っていても正規化小文字への切替時に必ず `epoch + 1` されるため `ControlPlane.adoptTx` と 100% 一致する）。

---

### [P1-3] `controller-set-desired.ps1` の Node.js DB 読取における `process.exit(0)`（`finally` スキップ）と空 stdout 時のサイレントフォールバック

- **対象箇所**:
  - `distribution/scripts/controller-set-desired.ps1:58-66, 81-92`
- **問題内容**:
  1. 埋め込み Node スクリプトの 60 行目・65 行目で `try` ブロック内から `process.exit(0)` を呼んでいるため、`finally { db.close(); }` が実行されず、かつパイプ出力された `process.stdout.write(...)` のフラッシュ完了を待たずに終了するリスクがある。
  2. PowerShell 側 82 行目が `if (-not [string]::IsNullOrWhiteSpace($dbInfoText))` となっており、`$dbPath` が存在するにもかかわらず `$dbInfoText` が空だった場合（パイプ途切れ・予期しない `node` シム挙動等）に**例外を投げず `$dbEpoch = $null` のまま処理を継続**してしまう。その結果、DB が `epoch = 6` でもサイレントに `1`（または古い JSON の値）へ巻き戻る余地があり、フェイルクローズになっていない。
- **修正方針**:
  - Node スクリプトから `process.exit(0)` を廃止し、`if/else` で分岐して `finally { db.close(); }` を必ず通してから自然終了させる。
  - PowerShell 側で `$dbPath` が存在するときに `[string]::IsNullOrWhiteSpace($dbInfoText)` または `$null -eq $dbInfo` となった場合は即座に `throw` して安全停止する。

---

### [P2-1] `stage-prod-26.2.ps1` の `-Filter "Fugu*.jar"` / `"FuguCombat-*.jar"` が NTFS 8.3 短縮名経由で `.jar.disabled` 等に誤一致しうる

- **対象箇所**:
  - `distribution/scripts/stage-prod-26.2.ps1:149, 637`
- **問題内容**:
  Windows の `Get-ChildItem -Filter "*.jar"`（Win32 `FindFirstFile`）は、NTFS の 8.3 短縮名が有効なドライブ（既定の `C:`）では 3 文字拡張子の前方一致により `FuguServerShop.jar.disabled` や `FuguCombat-0.1.0.jar.bak`（短縮名 `FUGUS~1.JAR` 等）にも一致する。リポジトリ運用上 `.disabled` リネームは実在パターンであり（378 行目 `DiscordSRV-Build-1.30.5.jar.disabled` 等）、149 行目が `.jar.disabled` を拾って `manifest.json` に記録すると、`rollback-26.2.ps1` の `^plugins/Fugu[^/]*\.jar$` に弾かれて**バックアップ全体のロールバックが不能になる**。また 637 行目でも `FuguCombat-*.jar.disabled` 等を誤削除しうる。
- **修正方針**:
  - 149 行目に `| Where-Object { $_.Name -match '^Fugu[A-Za-z0-9._-]*\.jar$' }`、637 行目に `| Where-Object { $_.Name -match '^FuguCombat-.*\.jar$' }` を追加して実ファイル名の拡張子が `.jar` で終わるものだけを厳密選別する。

---

### [P2-2] `rollback-26.2.ps1` の空 `manifest.files` 許容と、`Copy-Item` 後の `controller-set-desired.ps1` 存在チェック

- **対象箇所**:
  - `distribution/scripts/rollback-26.2.ps1:143-145, 220-239`
- **問題内容**:
  1. `manifest.files` が空配列 `[]` の場合、検証を通過して 1 ファイルも復元しないまま `ROLLBACK-OK`（終了コード 0）で完了してしまう。
  2. `controller-set-desired.ps1` の存在確認（230-233 行目）が `Copy-Item` ループ（220-227 行目）より後に置かれているため、万一スクリプト欠損や `node` 不在で失敗すると、JAR だけ旧版に戻り `desired-state.json` が新版のまま残る半復元状態になる。
- **修正方針**:
  - `@($manifest.files).Count -eq 0` の場合は空マニフェストとして拒否（`throw`）する。
  - `$null -ne $desiredEntry` の場合は `Copy-Item` 開始前（`-DryRun` 分岐前）に `controller-set-desired.ps1` の存在（および `fugu-core.db` 存在時の `node` 存在）を事前確認する。

---

### [P2-3] `test-stage-epoch-rollback.mjs` の境界・セキュリティ回帰テスト不足

- **対象箇所**:
  - `distribution/scripts/test-stage-epoch-rollback.mjs:110-365`
- **問題内容**:
  基本フロー（11 ケース）は良く書けているが、今回検出した不具合や厳格観点に対応する以下のケースが未検証。
  1. 相対パス本番ガード（`Set-Location` 後の `-Target "."`、末尾スラッシュ、日本語 `コピー` のみを含むパス）
  2. `rollback-26.2.ps1` の `manifest.json` への悪性パス注入（`../` パストラバーサル、絶対パス、NTFS ADS `plugins/FuguCore.jar:evil.jar`、禁止対象 `plugins/FuguCore/fugu-core.db` / `world/playerdata/p1.dat` / `plugins/FuguBags/bags.yml`）の拒否＆ターゲット無傷検証
  3. `controller-set-desired.ps1` の大文字 16 進 `deploymentId` 正規化、破損 `desired-state.json` 拒否、空 `control_contract` テーブル DB 読取
- **修正方針**:
  - 上記修正（P0-1 / P1-1 / P1-2 / P1-3）と合わせて回帰テストを `test-stage-epoch-rollback.mjs` に追加する。

---

## 3. 確認済み OK 項目

1. **UTF-8 BOM なし書出＆`File::Replace` 初回分岐**:
   - `controller-set-desired.ps1`（145-151 行目）および `stage-prod-26.2.ps1`（217-219 行目）が `New-Object System.Text.UTF8Encoding $false` で BOM なし UTF-8 を出力している。
   - `controller-set-desired.ps1:147-151` で `Test-Path -LiteralPath $path` により、既存ファイル時は `[System.IO.File]::Replace($tmpPath, $path, [NullString]::Value)`（PowerShell 5.1 で `$null` が `""` に変換される罠を `[NullString]::Value` で正しく回避）、初回作成時は `[System.IO.File]::Move($tmpPath, $path)` に正しく分岐している。
   - `controller-set-desired.ps1` と `rollback-26.2.ps1` に非 ASCII 文字が一切含まれておらず、PowerShell 5.1 の Shift-JIS 誤解釈リスクがない（`Test-ProductionPath` も `"26.2 - "` と `コピー` の UTF-8 バイト列 `0xE3..0xBC` で判定しており日本語リテラルに依存していない）。
2. **`controller-set-desired.ps1` の `controlEpoch` 算出・保護ロジック**:
   - `node:sqlite` が `{ readOnly: true }` で開かれ、`fugu-core.db` へ一切書き込まない。
   - 破損 JSON・`node` 実行失敗（`$LASTEXITCODE -ne 0`）・`node` 不在時は例外で停止し、勝手に `1` へ巻き戻さない（空 stdout のみ P1-3 で要補強）。
   - DB 不在時は JSON 基準、両方不在時は `1`、同一 `deploymentId` は維持、変化時は `max(dbEpoch, jsonEpoch) + 1`、明示 `-ControlEpoch` のダウングレード・別 `deploymentId` 同 epoch 拒否（`-ForceEpoch` なし時）が正しく実装されている（大小文字一致のみ P1-2 で要修正）。
3. **`stage-prod-26.2.ps1` の事前バックアップ・重複 JAR 掃除・既存保護の維持**:
   - 事前バックアップがロック検証・ビルド・プリフライト完了後、かつターゲットへの最初の書込（349 行目）の直前に実行される。
   - 退避対象は `plugins/Fugu*.jar`・`controller/desired-state.json`・`plugins/FuguVillagerBridge/traders.yml` に限定され、プレイヤー DB（`fugu-core.db`）・`playerdata`・`bags.yml`・`secrets/`・`ai-worker/` をコピー・上書きしない。
   - `FuguCombat-*.jar` 削除（636-641 行目）はハイフン付きプレフィックス指定のため `FuguMobBridge-*.jar` や `FuguCombat.jar` 等を誤削除しない（8.3 短縮名対策のみ P2-1 で要補強）。
   - 既存の `Assert-TargetServerStopped`、`FuguServerShop.jar` 自動削除、非本番限定 `traders.yml` 同期、`FuguCore/config.yml` 保持、`-ControlEpoch 1` 固定撤廃が正常に維持されている。
4. **`rollback-26.2.ps1` の事前検証・`-DryRun`・ロールバック後 epoch 前進**:
   - サーバー停止確認（`session.lock`・`fugu-core.db` ロック・`server-port` リッスン確認）を復元前に実施している。
   - `manifest.json` 内全ファイルのサイズ・SHA-256 事前照合および `desired-state.json` 妥当性検証を、ターゲットへ 1 ファイルも書き込む前に完結させており、1 件でも破損していればターゲット無傷で中止する。
   - `-DryRun` 時はファイル書込・コピー・`controller-set-desired.ps1` 呼出を一切行わず終了コード 0 で戻る。
   - 復元時は `desired-state.json` を直接コピーせず `controller-set-desired.ps1` 経由で `controlEpoch` を前進させるため、ロールバック後の `STALE_CONTROL_EPOCH` 起動失敗を防げる構造になっている。
5. **`test-stage-epoch-rollback.mjs` の一時ディレクトリ隔離＆クリーンアップ**:
   - `C:\Users\12100f\AppData\Local\Temp\opencode` 配下に `mkdtempSync` で一時ディレクトリを作成し、`finally` で `fs.rmSync(..., { recursive: true, force: true })` による後始末を徹底しており、本番 `26.2 - コピー` や検証 `26.2` には一切触れない。

---

## Round 2 再検証結果

- **再検証判定**: **PASS**（残存 P0: 0件 / P1: 0件 / P2: 0件）
- **検証詳細**:
  1. **`[P0-1]` 解消 OK**（`controller-set-desired.ps1:14-19`, `stage-prod-26.2.ps1:32-34, 97-100`, `rollback-26.2.ps1:11-16, 68-71, 150`）
     - 3 スクリプトすべての先頭で `$Target`（および `$Manifest` / `$BackupDir`）を `$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath(...)` + `[System.IO.Path]::GetFullPath(...)` で即時正規化済み。
     - `stage-prod-26.2.ps1` および `rollback-26.2.ps1` の `Test-ProductionPath` も `GetUnresolvedProviderPathFromPSPath` 経由で解決するよう修正されており、`Set-Location` 後の `-Target "."` でも本番ガード突破・読書き先ズレが起きないことを確認。
  2. **`[P1-1]` 解消 OK**（`rollback-26.2.ps1:107-130, 180-200`）
     - `Test-AllowedRollbackRelPath` が `:`（NTFS ADS）・制御文字（`[\x00-\x1F\x7F]`）・`\`・`..`・末尾ドット/空白をすべて拒否し、JAR 許可を `^plugins/Fugu[A-Za-z0-9._-]*\.jar$` へ厳格化済み。
     - `Test-PathUnderRoot` により `$srcPath`（`$BackupDir` 配下）と `$dstPath`（`$Target` 配下）の双方を正規化後パスで多層検証していることを確認。
  3. **`[P1-2]` 解消 OK**（`controller-set-desired.ps1:26-30, 123, 139`, `rollback-26.2.ps1:224-228`）
     - `deploymentId` をバリデーション直後に `.ToLowerInvariant()` で canonical 小文字へ正規化し、既存 `$curDeployment` との比較を大文字小文字区別の `-ceq` / `-cne` へ統一済み。Java `ControlPlane.adoptTx`（`DeploymentId.equals`）と 100% 一致している。
  4. **`[P1-3]` 解消 OK**（`controller-set-desired.ps1:60-104`）
     - 埋め込み Node スクリプトから `process.exit(0)` を撤去し、`if/else` 分岐で `finally { db.close(); }` の確実な実行と stdout 自然フラッシュを保証済み。
     - PowerShell 側も `$dbPath` 存在時に `$dbInfoText` が空または `ConvertFrom-Json` 結果が `$null` の場合は即 `throw` するフェイルクローズ実装へ修正済み。
  5. **`[P2-1〜3]` 解消 OK**（`stage-prod-26.2.ps1:153, 641`, `rollback-26.2.ps1:164-167, 217, 237-244`, `test-stage-epoch-rollback.mjs:322-323, 351-352, 365-490`）
     - `stage-prod-26.2.ps1` のバックアップ収集および `FuguCombat-*.jar` 掃除に `$_.Extension -ieq ".jar"` と正規表現フィルタを追加し、NTFS 8.3 短縮名による `.jar.disabled` 誤一致を解消。
     - `rollback-26.2.ps1` が空 `manifest.files` を拒否し、かつ `Copy-Item` 実行前（`-DryRun` 分岐前）に `controller-set-desired.ps1` の存在と `fugu-core.db` 存在時の `node` 存在を事前検証する順序へ改善済み。
     - `test-stage-epoch-rollback.mjs` に全 15 ケースの回帰テスト（Test 11 の `.jar.disabled` 除外、Test 12 の `Set-Location` + `-Target "."` 本番ガード＆相対パス書込、Test 13 の ADS/traversal/rooted/禁止ファイル/空マニフェスト拒否、Test 14 の大文字 hex 正規化＆`-ceq`、Test 15 の空 `control_contract` テーブル＆破損 JSON フェイルクローズ）が網羅されていることを確認。
  6. **新規リグレッション**: なし（`controller-set-desired.ps1` / `rollback-26.2.ps1` は引き続き純 ASCII、テスト一時領域も `Temp\opencode` 隔離＆`finally` 掃除維持）。
