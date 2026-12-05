# T-PARALLEL-COORD 独立パトロール監査レポート（Patrol A：予約キュー・ビルド分離・競合安全性）

- **監査日**: 2026-12-05
- **監査対象ブランチ / worktree**: `feat/parallel-coord` (`C:\Users\12100f\.local\share\opencode\worktree\779a04\parallel-coord`)
- **担当**: Patrol A（予約キュー・ビルド分離・競合安全性・PowerShell 5.1 互換性・安全制約）
- **総合判定**: **FAIL**（P0: 3 件 / P1: 7 件 / P2: 7 件）
  - ※ `docs/batches/T-PARALLEL-COORD.md` 完了条件（P0: 0 / P1: 0）を未達のため FAIL。

---

## 1. 監査対象・実測検証サマリー

### 対象ファイル
- `docs/batches/T-PARALLEL-COORD.md`
- `build.gradle.kts`
- `distribution/scripts/fugu-env.ps1`
- `distribution/scripts/fugu-coord.ps1`
- `distribution/scripts/verify-slots-init.ps1`
- `distribution/scripts/test-parallel-coord.ps1`
- 突合参照: `distribution/scripts/live-test.ps1`、`distribution/scripts/stage-prod-26.2.ps1`、Lane 1 呼び出しスクリプト群、`docs/ops/PARALLEL-SESSIONS.md`

### 実測確認結果
- `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\test-parallel-coord.ps1 -RequireLane1`: **10/10 PASS**（`PASS=10 / SKIP=0 / FAIL=0`）
- **ビルド出力分離（実体パス・ジャンクション一致検証）**:
  - worktree 実体パス vs 一時ジャンクション経由で `Get-FuguBuildRoot` と `gradlew.bat :printBuildRoot --no-daemon -q` を突合 → いずれも `C:/Users/12100f/AppData/Local/Temp/fugu-build/parallel-coord-40dad922` で **完全一致**。
  - `C:\fugu-work`（ジャンクション）vs 実体パス `C:\Users\12100f\Desktop\じさく` → いずれも `C:/Users/12100f/AppData/Local/Temp/fugu-build/root-211d6cc4` で **完全一致**。
- **隔離プローブによる不具合再現確認**:
  - 以下の P0-1 / P0-2 / P1-1 / P1-2 / P1-3 / P1-4 について `%TEMP%\opencode` 配下の隔離環境で 100% 再現を確認済み（本番・実 `fugu-coord`・ソースファイル非接触）。

### 観点別評価
| 監査観点 | 結果 | 要約 |
|---|---|---|
| 1. レーン間インターフェース突合 | 要修正 | 主要 CLI 引数・JSON キー・終了コードは一致。ただし `live-test.ps1 -KeepServer` の `OwnerPid` 連携（P1-5）、`check-main-clean` の既定対象（P1-4）、`conflicts`/`laneConflicts` の JSON 型（P1-1）、`throw` 時 exit 1（P2-1）に不整合あり |
| 2. PowerShell 5.1 固有バグ | 要修正 | `Get-LaneConflicts` / `Get-ConflictsForSession` に配列スカラー化バグ（0 件時 `{}`、1 件時オブジェクト化＆「4件」誤表示）（P1-1）。主要ファイル群の BOM・`ConvertTo-Json -Depth 16`・`[IO.File]::Replace(..., [NullString]::Value)`・UTC 日時パース自体は良好 |
| 3. スケジューリング＆競合の穴 | **致命的不具合あり** | 連続予約チェックイン自己ブロック（P0-1）、未来予約 `-Wait` による全他スロット飢餓（P0-2）、別スロット固定待機者による偽 `queued_ahead`（P1-2）、`ReservationId` リソース種別未検証（P1-3）、`-Refresh` TOCTOU（P0-3） |
| 4. ビルド出力分離の厳密性 | **PASS** | `build.gradle.kts` と `fugu-env.ps1` の実体パス解決・ジャンクション・大文字小文字・末尾スラッシュ・`slug`・SHA-256 は 1 文字の差もなく完全一致 |
| 5. 安全制約 | 要修正 | 本番 `26.2 - コピー` 拒否・稼働中複製拒否・UAC 不要・`coordinator.json` アトミック保存は良好。ただし未作成子パス配下のジャンクション経由本番検出漏れ（P1-7）と `.fugu-live-test-active` マーカー誤複製（P1-6）あり |

---

## 2. P0 指摘事項（致命的・確実失敗・競合破綻）

### [P0-1] 連続予約（バックツーバック）や猶予時間内チェックインが `+1分バッファ` に自己衝突して永続失敗する
- **対象ファイル・行番号**:
  - `distribution/scripts/fugu-coord.ps1` L572-610（`Get-SlotReservationBounds`）
  - `distribution/scripts/fugu-coord.ps1` L625-650（`Try-EvaluateAcquire`）
  - `distribution/scripts/fugu-coord.ps1` L1114-1163（`reserve`）
- **再現条件（実測済）**:
  1. `a1` が `reserve -Owner a1 -Slot slot-2 -InMinutes 0 -DurationMinutes 10` を実行し、`[T+0, T+10]` の `resA` を作成。
  2. `a2` が `reserve -Owner a2 -Slot slot-2 -InMinutes 0 -DurationMinutes 10` を実行すると、`reserve` L1158 が `$testStart = $conflictEnd` として隙間ゼロの `[T+10, T+20]`（`resB`）を作成する。
  3. `a1` が自分の予約枠へチェックインするため `acquire -Owner a1 -ReservationId resA -DurationMinutes 10` を実行する。
  4. `Get-SlotReservationBounds` L574 が無条件に `$bufEnd = $Now.AddMinutes($DurMinutes).AddMinutes(1)`（`T+11`）を算出し、L599 の `($resEnd -gt $Now) -and ($resStart -lt $bufEnd)` が `resB.startAt (T+10) < T+11` にヒットするため、**`exit=2`, `reason="slot_reserved:slot-2"`, `suggestedRetrySeconds=1200`** で拒否される。
  5. `-Wait` 付きでもチェックインできず、3 分後に `reap` が `resA` をノーショー回収した時点で `reservation_not_found`（`fatal=$true`）となり確実失敗する。
  6. 同様に、5 分間の予約に対して `-DurationMinutes` 省略（既定 10 分）でチェックインした場合や、開始時刻から数秒〜1 分遅れて猶予内チェックインした場合も、予約本来の `endAt` を無視して `$Now + $DurationMinutes + 1分` で評価するため後続予約と衝突しチェックイン不能になる。
- **修正方針**:
  1. `reserve` の衝突回避シフト（L1158）および重複判定（L1131, L1142）と `acquire` のバッファ仕様を統一する（推奨: 連続予約間にも最低 1 分バッファを置くか、予約枠自身のチェックイン時は割り込み用 `+1分` バッファを適用しない）。
  2. `Try-EvaluateAcquire` で有効な `$consumedRes` をチェックインする場合は、要求終了時刻の上限を予約本来の `$resEndDt = Parse-IsoUtc $consumedRes["endAt"]`（かつ `$Now` より後）に揃え、他予約との判定も予約枠の実区間 `[Now, $effectiveEnd]`（重複 `($resEnd -gt $Now) -and ($resStart -lt $effectiveEnd)`）で評価する。併せて `expiresAt` クランプが予約チェックイン時に自枠と矛盾しないよう整理する。
  3. `test-parallel-coord.ps1` に「同一スロットの連続予約 → 先行予約チェックイン → 解放 → 後続予約チェックイン」の回帰テストを追加する。

### [P0-2] 未来の予約に対する `acquire -ReservationId -Wait` が、開始時刻まで他の全セッションの空きスロット確保を完全ブロックする
- **対象ファイル・行番号**:
  - `distribution/scripts/fugu-coord.ps1` L1370-1398（`acquire` 待機キュー登録）
  - `distribution/scripts/fugu-coord.ps1` L763-795（`Test-QueueHeadBlocked`）
- **再現条件（実測済）**:
  1. `a1` が `slot-2` を 5 分後から予約する（`reserve -Owner a1 -Slot slot-2 -InMinutes 5 -DurationMinutes 10`）。
  2. `a1` が開始時刻待ちとして `acquire -Owner a1 -ReservationId <id> -Wait` を実行する。
  3. L1370-1398 は `ReservationId` 指定時でも無条件に `$state["queue"]` へ `slot="any"`, `resources=["verify-server"]` で登録し（`reservationId` は未保存）、ポーリングのたびに `lastSeenAt` を更新する。
  4. その間に別セッション `b1` が完全に空いている `slot-3` に対して `acquire -Owner b1 -Slot slot-3` を実行すると、`Test-QueueHeadBlocked` L789 がキュー先頭の `a1` を **`ResId = ""`** で `Try-EvaluateAcquire` 評価する。
  5. `ResId` が空のため `reservation_not_started` 判定がスキップされ、さらに `Get-SlotReservationBounds` L593 が `a1` 自身の予約を除外するため `$qEval["ok"] = $true` となり、`b1` が **`exit=2`, `reason="queued_ahead"`** で弾かれる。結果として `a1` の予約開始までの全時間、他の全セッションが `slot-3`・`slot-1` を含め一切確保不能になる。
- **修正方針**:
  - `ReservationId` が指定されている場合は通常 FIFO キュー（`$state["queue"]`）へ登録しない（予約枠自体が優先権を持ち、L1404 でも予約チェックインはキューをバイパスするため不要）。もし可視化目的でキューに残す場合は `reservationId` をキューエントリに保存し、`Test-QueueHeadBlocked` から `Try-EvaluateAcquire` へ必ず渡す（未来予約は `reservation_not_started` となり他者をブロックしなくなる）。

### [P0-3] `verify-slots-init.ps1 -Refresh` が調整台帳のリースを取得せずに `robocopy /MIR` するため TOCTOU 競合が起きる
- **対象ファイル・行番号**:
  - `distribution/scripts/verify-slots-init.ps1` L205-269
- **再現条件**:
  1. `verify-slots-init.ps1 -Refresh` はループ開始前に `fugu-coord.ps1 status -Json` を 1 回だけ取得し（L212）、`activeLease` が無いことだけを見て（L231）、リースを取らずに `robocopy /MIR`（L259）と `Update-SlotServerProperties`（L267）を実行する。
  2. `status` 確認直後〜`robocopy /MIR` 実行中（ワールド容量次第で数秒〜数十秒）に別セッションの `live-test.ps1` や `stage-prod-26.2.ps1` が `acquire -Slot any` を実行すると、同じ `slot-2` / `slot-3` が空き扱いとして即座に払い出され、Paper 起動・設定書換と `robocopy /MIR` によるファイル削除・上書きが正面衝突する。
  3. また、L231 は `activeLease` のみ確認しており、該当スロットの進行中 `RESERVED` や `user` ブロックを無視して上書きしてしまう。
- **修正方針**:
  - 対象スロットごとに `fugu-coord.ps1 acquire -Owner "verify-slots-init-$PID" -Slot $slotName -Resources verify-server -DurationMinutes 5 -TtlMinutes 15 -Purpose "verify-slots-init" -OwnerPid $PID -AllowMissingSlotDir -Json`（非 `-Wait`）で排他リースを取得し、`try ... finally` で確実に `release` する。確保失敗時（リース中・予約中・ユーザーブロック中）は `REFUSAL:` で中断する。

---

## 3. P1 指摘事項（重大なエッジケース・仕様不一致・PS 5.1 バグ）

### [P1-1] PowerShell 5.1 の配列スカラー化バグ：`Get-LaneConflicts` / `Get-ConflictsForSession` が 0 件時 `{}`・1 件時オブジェクト化・「4件」誤表示を起こす
- **対象ファイル・行番号**:
  - `distribution/scripts/fugu-coord.ps1` L825（`Get-LaneConflicts`）
  - `distribution/scripts/fugu-coord.ps1` L830, L854（`Get-ConflictsForSession`）
  - `distribution/scripts/fugu-coord.ps1` L983, L1048-1054（`status`）、L1669-1670（`lane-register`）、L1712-1713（`lane-update`）
- **再現条件（実測済）**:
  - 関数末尾が `return @($conflicts.ToArray())` / `return @()` と単項カンマ `,` 無しで返しているため、PS 5.1 が戻り値配列を展開してしまう。
  - **0 件時**: `AutomationNull` が返り、`-Json` で `"conflicts": {}` / `"laneConflicts": {}`（`[]` ではなく空オブジェクト `{}`）が出力される。
  - **1 件時**: 単一 `[OrderedDictionary]` が返り、`-Json` で `"conflicts": { "session": "s1", ... }` / `"laneConflicts": { "laneA": "s1", ... }` とオブジェクト化する。さらに `status` テキスト出力 L1050 の `$snapshot.laneConflicts.Count` がハッシュテーブルのキー数 **4** を返し、**`[警告: レーン競合検知 (4件)]`** と誤表示される。
  - `test-parallel-coord.ps1` L551 の `$lb.Json.conflicts[0]` は PS 5.1 がスカラー `PSCustomObject` への `[0]` アクセスを許容するため検知できていなかった。
- **修正方針**:
  - `Get-LaneConflicts`（L825）・`Get-ConflictsForSession`（L830, L854）・`Get-SortedSlots`（L560）の戻り値をすべて単項カンマ付き `return ,@(...)` に修正する（または `ArrayList` を `,$list` で返し、出力辞書生成時に `@($list.ToArray())` を明示する）。
  - `test-parallel-coord.ps1` で 0 件時・1 件時双方について `$obj -is [System.Array]` および `.Count` を厳密検証するテストを追加する。

### [P1-2] `Test-QueueHeadBlocked` が別スロット固定待機者に対しても偽の `queued_ahead` を返し空きスロット利用を阻害する
- **対象ファイル・行番号**:
  - `distribution/scripts/fugu-coord.ps1` L763-795, L1405
- **再現条件（実測済）**:
  1. `h2` が `slot-2` をリース中、`w2` が `-Slot slot-2 -Wait -PollMs 5000` で待機。
  2. `h2` が `slot-2` を解放した直後（`w2` が次ポーリングまでスリープ中）に、`b7` が完全に空いている別スロット `slot-3` を `acquire -Owner b7 -Slot slot-3` で要求する。
  3. `Test-QueueHeadBlocked` はリソース名（`verify-server`）の重複しか見ず、待機者が獲得するスロット（`slot-2`）と要求側が獲得するスロット（`slot-3`）が一致するかを確認しないため、`b7` は **`exit=2`, `reason="queued_ahead"`** で拒否される。
  4. 同様に、`slot-2` と `slot-3` の両方が空いている状態で先頭待機者（`-Slot any`）がポーリング間隔中にあると、後続の `-Slot any` 呼び出しも `slot-3` を取れず `queued_ahead` で弾かれる。
- **修正方針**:
  - `Test-QueueHeadBlocked` に要求側が選定したスロット名（`$SelfChosenSlotName`）を渡し、以下いずれかに該当する場合のみ譲るように限定する：
    - シングルトンリソース（`verify-server` 以外）に重複がある。
    - `verify-server` を含み、かつ先頭待機者の `$qEval["chosenSlot"]["name"]` が `$SelfChosenSlotName` と一致する。
  - さらに `-Slot any` 要求時に先頭待機者の選定スロット（例: `slot-2`）と衝突する場合は、他に空いている別スロット（例: `slot-3`）を候補として再選択できるようにすると並列スループットが大幅に向上する。

### [P1-3] `acquire -ReservationId` が予約の `resource` 種別と `-Resources` の一致を検証していない
- **対象ファイル・行番号**:
  - `distribution/scripts/fugu-coord.ps1` L625-650, L1404-1421
- **再現条件（実測済）**:
  1. `a1` が `reserve -Owner a1 -Resource media-gw -InMinutes 0 -DurationMinutes 10` で `media-gw` の予約を作成。
  2. `a1` が `acquire -Owner a1 -Resources verify-server -ReservationId <media-gwの予約ID>` を実行。
  3. リソース一致チェックが無いため **`exit=0` で `verify-server`（`slot-2`）が取得できてしまい**、無関係な `media-gw` 予約を消費したうえ、L1404 の条件により `verify-server` の FIFO 待機キューまでバイパスする。
- **修正方針**:
  - `Try-EvaluateAcquire` L637 の直後に `if ($ReqResources -notcontains [string]$consumedRes["resource"]) { return [ordered]@{ ok = $false; fatal = $true; reason = "reservation_resource_mismatch"; retrySeconds = 0 } }` を追加する。

### [P1-4] `check-main-clean` が `-RepoRoot` 省略時に `main` ではなく「現在の worktree」を検査してしまう
- **対象ファイル・行番号**:
  - `distribution/scripts/fugu-coord.ps1` L1740-1789
- **再現条件（実測済）**:
  - `AGENTS.md` ルール 1・5 では worktree 作業中や `main` マージ直前に引数なしで `fugu-coord.ps1 check-main-clean` を実行する契約になっている。
  - しかし L1742 は `[System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot "..\.."))` を使うため、worktree（`...\worktree\779a04\parallel-coord`）から実行すると `refs/heads/main` の worktree（`C:/Users/12100f/Desktop/じさく`）ではなく **自分自身の worktree** の `git status` を返してしまう。
  - 自分の worktree をコミットしてクリーンにした直後に実行すると、`main` が未コミット変更で汚れていても `clean=true` と誤判定する。
- **修正方針**:
  - `-RepoRoot` 未指定時は `git -C <scriptRepoRoot> worktree list --porcelain` を解析して `branch refs/heads/main` をチェックアウトしている worktree のパスを自動特定し、そのパスに対して `git status --porcelain=v1` を実行する（`main` worktree が見つからない場合はエラーまたは現在ブランチを明示して `clean=$false` 扱いとする）。また JSON 応答に `branch` と `targetWorktree` を含める。

### [P1-5] `live-test.ps1 -KeepServer` 終了後に `OwnerPid` 死亡でリースが即回収され、後続セッションが稼働中 Paper を強制停止・復元してしまう
- **対象ファイル・行番号**:
  - `distribution/scripts/live-test.ps1` L851, L894-896, L1100-1102
  - `distribution/scripts/fugu-coord.ps1` L385-400
- **再現条件**:
  1. `live-test.ps1 -KeepServer` は `-OwnerPid $PID`（`live-test.ps1` 自身の PID）でリースを取得し、Paper を起動したままリースを解放せず終了する（L1102）。
  2. `live-test.ps1` が終了した瞬間に `$PID` が死亡するため、直後の任意の `fugu-coord.ps1` 呼び出し（`status` / `acquire`）で `reap` がリースを自動回収してしまう。
  3. 直後に別セッションの `live-test.ps1` が同じスロットを取得すると、L894 の `Restore-FromMarker` が発火し、保持していた Paper を強制停止して設定を復元してしまう。
- **修正方針**:
  - `live-test.ps1` で `-KeepServer` 指定時は `acquire` の `-OwnerPid` を `0` とする（または Paper 起動後に `fugu-coord.ps1 heartbeat -LeaseId <id> -OwnerPid $script:PaperPid` のようにリース所有 PID を生存中の Paper PID へ更新できるオプションを追加する）。

### [P1-6] `verify-slots-init.ps1` の `robocopy` が `.fugu-live-test-active` ファイルを除外せず、残留マーカーを複製スロットへ誤コピーする
- **対象ファイル・行番号**:
  - `distribution/scripts/verify-slots-init.ps1` L252-253
- **再現条件**:
  - L252 の `"/XD", ..., ".fugu-live-test-*"` はディレクトリ（`.fugu-live-test-backup`）しか除外せず、ファイルである `.fugu-live-test-active` は除外しない。
  - `slot-1` にクラッシュ残留した `.fugu-live-test-active` が存在する状態で `verify-slots-init.ps1` を実行すると、バックアップフォルダは除外されるのにマーカーファイルだけ `slot-2` / `slot-3` へコピーされる。
  - 次回 `slot-2` / `slot-3` で `live-test.ps1` を実行した際、`Restore-FromMarker` が `slot-1` の絶対パスを含むマーカーを処理して失敗、または `slot-1` 側ファイルへ意図せずアクセスする。
- **修正方針**:
  - L253 の `/XF` に `".fugu-live-test-*"` を追加する。

### [P1-7] `Assert-FuguNotProduction` が未作成サブパス配下のジャンクション経由本番パスを検出できない
- **対象ファイル・行番号**:
  - `distribution/scripts/fugu-env.ps1` L215-248
- **再現条件**:
  - 例えば `C:\tmp\link-prod` が本番 `C:\Users\12100f\Desktop\26.2 - コピー` へのジャンクションであり、引数として未作成のサブパス `C:\tmp\link-prod\slots` が渡された場合、L220 の `Test-Path -LiteralPath $full` が `$false` となるため `Resolve-FuguRealPath` が実行されず、本番拒否をすり抜ける。
- **修正方針**:
  - `$full` 自体が存在しない場合でも、親ディレクトリを遡って最初に見つかる既存祖先に対して `Resolve-FuguRealPath` を実行し、末尾の未作成相対パスを再結合した実体パスで本番判定を行う。

---

## 4. P2 指摘事項（軽微な改善・堅牢化）

### [P2-1] `fugu-coord.ps1` の `-Json` 指定時に未捕捉 `throw` が非 JSON 出力かつ exit 1 になる
- **対象**: `distribution/scripts/fugu-coord.ps1` L80, L82, L352, L529 等
- **内容**: 不正な `-Resources` 値、不正な `-StartAt` 形式、`coordinator.lock` タイムアウト等が `Fail-Coord` を経由せず `throw` されるため、`-Json` 呼び出し側（例: `test-parallel-coord.ps1` の `ConvertFrom-Json`）が JSON パース例外を起こし、終了コードも契約の `2` ではなく `1` になる。
- **修正方針**: メインの `switch ($act)` 全体を `try { ... } catch { Fail-Coord $_.Exception.Message 2 }` でラップする。

### [P2-2] `heartbeat` が `slot = "any"` 予約を未考慮かつクランプ発生の有無を返さない
- **対象**: `distribution/scripts/fugu-coord.ps1` L1558, L1567-1579
- **内容**: `Get-SlotReservationBounds`（L586）は `slot == "any"` を考慮するが、`heartbeat` L1558 は `$r["slot"] -ne $lSlot` のみ比較している。また、次予約により延長がクランプされた場合でも `clamped` フラグが無い。
- **修正方針**: `([string]$r["slot"] -ne $lSlot) -and ([string]$r["slot"] -ne "any")` に揃え、応答に `clamped` ブール値を追加する。

### [P2-3] `acquire -Wait` で `-OwnerPid` 省略時に強制終了された待機エントリが最大 60 分キューに残る
- **対象**: `distribution/scripts/fugu-coord.ps1` L1383-1384, L450-462
- **内容**: `Test-QueueHeadBlocked` は `lastSeenAt <= 20秒` で絞るため実害は小さいが、`-OwnerPid` 未指定（`0`）で強制終了（`taskkill /F` 等）されると `status` 上の待ちキューに 60 分残る。
- **修正方針**: キューエントリには待機プロセス自身の `waiterPid = $PID` / `waiterPidCreation` を別フィールドまたは既定値として記録し、`reap` で即回収できるようにする。

### [P2-4] 複数リソース待機（`verify-server,gui-client`）の理論上のスターベーション
- **対象**: `distribution/scripts/fugu-coord.ps1` L763-795
- **内容**: `verify-server,gui-client` の同時確保を待つ先頭待機者に対し、単一リソース（`verify-server` 単独・`gui-client` 単独）のジョブが交互に絶え間なく来ると、両方が同時に空く瞬間が来ず `$qEval["ok"]` が常に `$false` となり、後続に追い越され続ける可能性がある。
- **修正方針**: 一定時間（例: 60 秒）以上待機中の複数リソース先頭待機者がいる場合は重複リソースへの新規非予約確保を抑止するエイジング導入、または `real-client-test.ps1` では事前予約（`reserve`）併用を推奨運用とする。

### [P2-5] `live-test.ps1` / `stage-prod-26.2.ps1` の BOM なし UTF-8 内にある非 ASCII 文字列
- **対象**: `distribution/scripts/live-test.ps1` L102（BOM なし・非 ASCII 36 バイト）、`distribution/scripts/stage-prod-26.2.ps1`（BOM なし・非 ASCII 84 バイト）
- **内容**: `live-test.ps1` L102 のフォールバック `if ($piece -like "*コピー*")` は `fugu-env.ps1` 不在時に PowerShell 5.1 が CP932 として読むため一致しない（直下の `StartsWith("26.2 - ")` は ASCII のため機能する）。
- **修正方針**: `fugu-env.ps1` / `stage-prod-26.2.ps1` と同様に UTF-8 バイト列比較（`0xE3, 0x82, 0xB3, ...`）へ統一するか、UTF-8 BOM を付与する。

### [P2-6] `reserve` が過去の時刻を検証せず登録する
- **対象**: `distribution/scripts/fugu-coord.ps1` L1082-1086
- **内容**: `-InMinutes -10` や過去の `-StartAt` でも登録が通り、直後の `reap` で消滅する。
- **修正方針**: `$endDt -le $now` や `$startDt -lt $now.AddMinutes(-1)` を `invalid_start_time` で拒否する。

### [P2-7] `verify-slots-init.ps1` の `rcon.port` 停止確認と `server.properties` アトミック書き込み
- **対象**: `distribution/scripts/verify-slots-init.ps1` L103-116, L160
- **内容**: `Assert-ServerStopped` が `rcon.port` のリッスン確認を行っておらず、`Update-SlotServerProperties` が一時ファイル経由の置換ではなく直接 `WriteAllBytes` を行っている。
- **修正方針**: `rcon.port` チェック追加と、一時ファイル＋`[IO.File]::Replace` によるアトミック更新へ改善する。

---

## 5. 最終判定

- **判定**: **FAIL**
- **内訳**: **P0: 3 件 / P1: 7 件 / P2: 7 件**
- **マージ前必須対応**: P0-1〜P0-3 および P1-1〜P1-7 をすべて修正し、`test-parallel-coord.ps1` に上記再現ケース（連続予約チェックイン・未来予約 `-Wait` の他スロット非ブロック・予約リソース不一致拒否・1 件競合時の JSON 配列型＆件数表示・別スロット固定待機時の非ブロック・worktree からの `check-main-clean`）を追加して再パトロールすること。
