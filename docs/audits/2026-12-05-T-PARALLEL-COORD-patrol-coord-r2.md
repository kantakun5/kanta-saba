# T-PARALLEL-COORD 独立パトロール再監査レポート（Patrol A Round 2）

- **監査日**: 2026-12-05
- **監査対象ブランチ / worktree**: `feat/parallel-coord` (`C:\Users\12100f\.local\share\opencode\worktree\779a04\parallel-coord`)
- **担当**: Patrol A（予約キュー・ビルド分離・競合安全性・PowerShell 5.1 互換性・安全制約 — Round 2 再監査）
- **参照 Round 1 レポート**: `docs/audits/2026-12-05-T-PARALLEL-COORD-patrol-coord.md`
- **総合判定**: **FAIL**（**P0: 0 件 / P1: 3 件 / P2: 5 件**）
  - Round 1 の **P0 全 3 件・P1 全 7 件・P2 5/7 件はすべて正しく修正されたことをソース確認＋隔離プローブ実測で確認**。
  - 一方で、Round 2 で追加された新規機能・修正箇所から **新規 P1 が 3 件**（実導入済み `FuguSoundboard` とのポート `8167` 衝突、`Get-FuguMainRepoRoot` の末尾 `\` 引数破壊、`verify-slots-init.ps1` の相対パス解決乖離）検出されたため、`docs/batches/T-PARALLEL-COORD.md` の完了条件（P0: 0 かつ P1: 0）に基づき **FAIL** と判定する。

---

## 1. 実測検証サマリー

1. **統合隔離テスト（17 項目）**:
   - `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\test-parallel-coord.ps1 -RequireLane1`
   - 結果: **PASS=17 / SKIP=0 / FAIL=0**（全 17 項目についてアサーションの妥当性をコード確認し、偽陽性がないことを確認。ただしテスト 17 の `slot-3` Gacha ポート期待値 `8167` は後述の R2-P1-1 と連動して見直しが必要）。
2. **Gradle 5 モジュール `fuguArtifactsDir` 実ビルド検証**:
   - `.\gradlew.bat :fugu-core-plugin:compileJava :fugu-minion-bridge:compileJava :fugu-jobs-bridge:compileJava :fugu-media-bridge:compileJava :fugu-discord-hub:compileJava --no-daemon`
   - 結果: **BUILD SUCCESSFUL**（`exit=0`）。全 `*.gradle.kts` を grep し、`distribution/artifacts` 直書き残存が 0 件であることを確認。
   - 現 worktree の `distribution\artifacts` が `C:\Users\12100f\Desktop\じさく\distribution\artifacts` へのジャンクション（`Directory, ReparsePoint`）として機能していることも確認。
3. **隔離プローブ実測（`%TEMP%\opencode` 配下、本番・実台帳・ソース非接触）**:
   - `check-main-clean` の worktree 内直接実行・`Start-Process -WindowStyle Hidden -RedirectStandardOutput`（非コンソール環境）の双方で、日本語パス `C:\Users\12100f\Desktop\じさく` を UTF-8 文字化けなしで解決し `checkedBranch="main", clean=false` を返すことを確認。
   - 連続予約の猶予時間内遅刻チェックイン・`heartbeat` クランプ・複数リソース予約チェックイン・`release`/`status` の配列 JSON シリアライズ・`verify-slots-init.ps1 -Refresh` の予約中/ユーザーブロック中/RCON ポート使用中拒否とエラー時リース未リークを確認。
   - 併せて R2-P1-1〜R2-P1-3・R2-P2-1 を 100% 再現確認。

---

## 2. Round 1 全指摘（P0-1〜P0-3 / P1-1〜P1-7 / P2-1〜P2-7）の修正確認結果

### P0（3 件 → 残 0 件）

| ID | Round 1 指摘概要 | Round 2 判定 | 確認根拠（ソース＋実測） |
|---|---|---|---|
| **P0-1** | 連続予約・猶予内チェックインが `+1分バッファ` に自己衝突 | **解消済** | `fugu-coord.ps1` L592-643（`Get-SlotReservationBounds` に `$CheckinEndAt` 導入しチェックイン時はバッファ/クランプ除外）・L674-691（`expiresAt` を予約 `endAt` 以下に調整）。テスト #11 および隔離プローブ（1 分遅刻チェックイン・`heartbeat` クランプ・複数リソース併用）で全 PASS。 |
| **P0-2** | 未来予約 `acquire -ReservationId -Wait` による全他スロット飢餓 | **解消済** | `fugu-coord.ps1` L1445（`if ($Wait -and [string]::IsNullOrWhiteSpace($ReservationId))`）で予約待機を FIFO キューに登録しないよう修正。テスト #12 で待機中 `queue.Count=0` かつ `slot-3`/`slot-1` 確保成功を実測確認。 |
| **P0-3** | `verify-slots-init.ps1 -Refresh` のリース未取得 TOCTOU | **解消済** | `verify-slots-init.ps1` L299-392 でスロットごとに `fugu-coord.ps1 acquire ... -AllowMissingSlotDir -Json` で排他リースを取得し、`try ... finally` で確実に `release`。テスト #9（リース中拒否）＋隔離プローブ（予約中拒否・ユーザーブロック中拒否・失敗時 `leakedLeases=0`）で実測確認。 |

### P1（7 件 → 残 0 件）

| ID | Round 1 指摘概要 | Round 2 判定 | 確認根拠（ソース＋実測） |
|---|---|---|---|
| **P1-1** | PS 5.1 配列スカラー化バグ（0 件 `{}` / 1 件オブジェクト化 / `4件` 誤表示） | **解消済** | `fugu-coord.ps1` L580 (`Get-SortedSlots`), L890 (`Get-LaneConflicts`), L895/L919 (`Get-ConflictsForSession`) に単項カンマ `,` を追加、`status` L1114-1117 も `@($snapshot.laneConflicts)` 化。テスト #15 で生 JSON（`[]` / `[{`）・`[System.Array]`・テキスト `(1件)` を確認。隔離プローブで `release.resources`・`lanes.*.modules`（0/1 件）も配列を確認。 |
| **P1-2** | 別スロット固定待機者による偽 `queued_ahead` | **解消済** | `fugu-coord.ps1` L811-856 (`Get-QueueHeadBlockType`) でシングルトン重複と `verify-server` 選定スロット一致を分離し、L1477-1505 で `-Slot any` 時の `$excludedSlots` 再選択を実装。テスト #13 で `slot-2` 固定待機中の `slot-3` 直接確保および `-Slot any` 再選択を実測確認。 |
| **P1-3** | `acquire -ReservationId` のリソース種別未検証 | **解消済** | `fugu-coord.ps1` L665-668 で `$ReqResources -notcontains $checkinResource` を `reservation_resource_mismatch`（`fatal=$true`）で拒否。テスト #14 で予約未消費・exit 2 を確認。 |
| **P1-4** | `check-main-clean` の `-RepoRoot` 省略時に現 worktree を検査 | **解消済** | `fugu-coord.ps1` L1928-1985 で `git worktree list --porcelain` から `branch refs/heads/main` の worktree を自動解決し、`targetWorktree`・`checkedBranch` を JSON 返却。テスト #16 ＋本 worktree からの直接/Hidden リダイレクト実測（日本語パス `じさく` 正常解決）を確認。 |
| **P1-5** | `live-test.ps1 -KeepServer` 終了後の `OwnerPid` 死亡即回収 | **解消済** | `live-test.ps1` L932 で `-KeepServer` 時は `-OwnerPid 0` で確保、L1130-1143 で Paper 起動後に `heartbeat -OwnerPid $script:PaperPid` 更新、L1232 の解放抑止条件を厳格化。`fugu-coord.ps1` L28 (`[int]$OwnerPid = -1`)・L1680-1691 で PID 更新/省略時保持をテスト #17 で確認。 |
| **P1-6** | `verify-slots-init.ps1` の `.fugu-live-test-active` ファイル誤複製 | **解消済** | `verify-slots-init.ps1` L357 `/XF` に `".fugu-live-test-*"` を追加。テスト #17 で `slot-2`/`slot-3` 双方への除外を確認。 |
| **P1-7** | 未作成サブパス配下のジャンクション経由本番パス検出漏れ | **解消済** | `fugu-env.ps1` L118-153 (`Resolve-FuguRealPath`) で既存祖先まで遡って `GetFinalPath` 後に未存在相対パスを再結合、`Test-FuguIsProductionPath` (L236-267) で常時実体パス検査。テスト #17 ＋隔離プローブ（末尾 `\` 付き・`Set-Location` 相対パス）で確認。 |

### P2（7 件 → 5 件解消 / 2 件残存）

| ID | Round 1 指摘概要 | Round 2 判定 | 確認根拠 |
|---|---|---|---|
| **P2-1** | `-Json` 時未捕捉 `throw` の非 JSON / exit 1 | **解消済** | `fugu-coord.ps1` L929-2039 を `try ... catch { Fail-Coord ... 2 }` でラップ＋`-Compress` 単一行化（テスト #14 確認）。 |
| **P2-2** | `heartbeat` の `slot="any"` 予約未考慮・`clamped` 欠落 | **解消済** | `fugu-coord.ps1` L1663 で `($rSlot -ne $lSlot) -and ($rSlot -ne "any")` 対応、`clamped` 返却（テスト #17＋隔離プローブ確認）。 |
| **P2-3** | `acquire -Wait` 強制終了時のキュー 60 分残留 | **解消済** | `fugu-coord.ps1` L1425-1428, L1460-1461 で `waiterPid` / `waiterPidCreation` を記録し、L469-481 で即回収（テスト #14 確認）。 |
| **P2-4** | 複数リソース待機の理論上のスターベーション | **残存 (→ R2-P2-5)** | コード側エイジング未実装（運用ガイドでの事前予約併用のみ）。 |
| **P2-5** | BOM なし UTF-8 内非 ASCII 文字列 | **一部残存 (→ R2-P2-4)** | `live-test.ps1` は完全 7-bit ASCII（非 ASCII 0 バイト）に解消済み。`stage-prod-26.2.ps1` に BOM なし・非 ASCII 84 バイト（`—` 等）が残存。 |
| **P2-6** | `reserve` の過去時刻未検証 | **解消済** | `fugu-coord.ps1` L1154-1156 で `invalid_start_time` 拒否（テスト #14 確認）。 |
| **P2-7** | `verify-slots-init.ps1` の `rcon.port` 検査・アトミック書換 | **解消済** | `Assert-ServerStopped` L110-122 で `rcon.port` 検査（隔離プローブ確認）、`Write-BytesAtomic` L125-141 で一時ファイル＋`[IO.File]::Replace(..., [NullString]::Value)` を実装。 |

---

## 3. Round 2 新規検出事項

### P0 指摘事項

- **0 件**（該当なし）

### P1 指摘事項（3 件：マージ前修正必須）

#### [R2-P1-1] `verify-slots-init.ps1` の `slot-3` 用 `FuguGacha` ポート `8167` が実導入済み `FuguSoundboard` ポート `8167` と正面衝突する
- **対象ファイル・行番号**:
  - `distribution/scripts/verify-slots-init.ps1` L259-262, L372-373
  - `distribution/scripts/test-parallel-coord.ps1` L940
  - （参照）`fugu-soundboard/src/main/resources/config.yml` L46、`fugu-soundboard/src/main/java/dev/fugu/soundboard/ResourcePackHost.java` L62、`C:\Users\12100f\Desktop\26.2\plugins\FuguSoundboard\config.yml` L43
- **実測確認した事実**:
  - 複製元 `slot-1`（`C:\Users\12100f\Desktop\26.2\plugins`）には `FuguGacha`（`ticket-resource-pack.http-port: 8165`）に加えて **`FuguSoundboard.jar` と `FuguSoundboard\config.yml`（`custom-pack.enabled: true`, `http-port: 8167`）・`custom\*.ogg`（24 ファイル）** が実導入されている。
  - `FuguSoundboard` の `ResourcePackHost.java` L62 はサーバー起動時に `HttpServer.create(new InetSocketAddress(settings.httpPort()), 0)` で TCP `8167` をバインドする。
  - しかし `verify-slots-init.ps1` L260-261 は `slot-2` の `GachaHttpPort = 8166`、`slot-3` の **`GachaHttpPort = 8167`** を設定しつつ、`plugins\FuguSoundboard\config.yml` の `http-port` を書き換えていない。
- **影響**:
  1. `slot-3` は **単独起動しただけでも自スロット内の `FuguGacha` (`8167`) と `FuguSoundboard` (`8167`) が 100% ポート衝突**し、後発プラグインが `java.net.BindException` で HTTP 配信起動に失敗する。
  2. `slot-1` / `slot-2` / `slot-3` の並列起動時も全スロットの `FuguSoundboard` が `8167` で衝突する。
- **修正方針**:
  - `slot-1` の既存ポート（`FuguGacha=8165`, `FuguSoundboard=8167`）と被らないよう、`verify-slots-init.ps1` のスロット定義を分離する（例: `slot-2`: `GachaHttpPort = 8172`, `SoundboardHttpPort = 8182` / `slot-3`: `GachaHttpPort = 8173`, `SoundboardHttpPort = 8183`、あるいは `8166/8168` と `8169/8170`）。
  - `Update-SlotFuguGachaConfig` と同様に `plugins\FuguSoundboard\config.yml` の `custom-pack:` 配下 `http-port` もアトミック書換し、`test-parallel-coord.ps1` テスト 17 に両プラグインの非重複ポート検証を追加する。

#### [R2-P1-2] `fugu-env.ps1` の `Get-FuguMainRepoRoot` が末尾 `\` 付きパスで `git -C` 引数エスケープを破壊し、`artifacts` 自動リンクを無言スキップする
- **対象ファイル・行番号**:
  - `distribution/scripts/fugu-env.ps1` L276-286 (`Get-FuguMainRepoRoot`), L331-353 (`Ensure-FuguWorktreeArtifacts`)
- **再現条件（隔離プローブで 100% 再現済）**:
  - L281 `$RepoRoot = ConvertTo-FuguFullPath $RepoRoot` は末尾の `\` を除去しない。
  - L286 `$psi.Arguments = "-c core.quotepath=false -C `"$RepoRoot`" worktree list --porcelain"` に末尾 `\` 付きパス（例: `C:\Users\12100f\.local\share\opencode\worktree\779a04\parallel-coord\`）が渡ると、Windows の引数解析で `\"` がエスケープされた引用符となり `git` が失敗、L300 で `$RepoRoot`（worktree 自身）を返す。
  - 実測結果:
    - `Get-FuguMainRepoRoot "...\parallel-coord"` → `C:\Users\12100f\Desktop\じさく`（正常）
    - `Get-FuguMainRepoRoot "...\parallel-coord\"` → `C:\Users\12100f\.local\share\opencode\worktree\779a04\parallel-coord\`（誤返却）
- **影響**:
  - PowerShell のタブ補完やスクリプト経由で末尾 `\` 付きの `-Worktree` パスを `Ensure-FuguWorktreeArtifacts` / `fugu-coord.ps1 worktree-prep` / `lane-register` に渡すと、`$realRepo -eq $realMain` が真になり、**エラーも警告も出さずに `distribution\artifacts` ジャンクション作成が無言スキップ**される。
- **修正方針**:
  - `Get-FuguMainRepoRoot` L281 および `Ensure-FuguWorktreeArtifacts` L336 で `if ($RepoRoot.Length -gt 3) { $RepoRoot = $RepoRoot.TrimEnd('\', '/') }` を適用する。

#### [R2-P1-3] `verify-slots-init.ps1` に `[System.IO.Path]::GetFullPath` が残存し、`Set-Location` 後の相対パスで本番判定と実操作対象が乖離する
- **対象ファイル・行番号**:
  - `distribution/scripts/verify-slots-init.ps1` L31, L240, L243, L245, L247, L285
- **再現条件（隔離プローブで 100% 再現済）**:
  - `verify-slots-init.ps1` は L21 で `fugu-env.ps1` を dot-source しており、`Assert-SafeNonProductionPath` L29 の `Assert-FuguNotProduction` は `ConvertTo-FuguFullPath`（PowerShell の `Set-Location` 基準）で相対パスを解決する。
  - 一方で L240 `$resolvedSource = [System.IO.Path]::GetFullPath($Source)` や L243 `$resolvedRoot = [System.IO.Path]::GetFullPath($SlotsRoot)` は .NET プロセス CWD（`[Environment]::CurrentDirectory`）基準のままである。
  - 隔離プローブで `Push-Location` 後に `-Source ..\vsrc -SlotsRoot .\rel-out -DryRun` を実行したところ、`Assert-FuguNotProduction` を通過した直後に L240 が別のプロセス CWD 側パスへ誤解決して失敗することを確認。
- **影響**:
  - `Push-Location` / `Set-Location` を用いる PowerShell セッションから相対パスで呼び出した際、安全ガード（ジャンクション解決を含む `Assert-FuguNotProduction`）が検査するパスと、実際に `robocopy` が読み書きするパスが食い違う（Patrol B P1-6 と同種の安全ガード欠陥）。
- **修正方針**:
  - `verify-slots-init.ps1` 内の `[System.IO.Path]::GetFullPath(...)` を `ConvertTo-FuguFullPath`（未読込時フォールバックは `$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath(...)`）へ統一する。

---

### P2 指摘事項（5 件：軽微な改善・堅牢化）

#### [R2-P2-1] `fugu-coord.ps1 worktree-prep` が `distribution\artifacts` 未作成でも `ensured: true` を返す
- **対象**: `distribution/scripts/fugu-coord.ps1` L1890-1901
- **内容**: `main` 側に `distribution\artifacts` が存在しない（または空）場合、`Ensure-FuguWorktreeArtifacts` はリンクを作らず予定パス文字列を返すが、`worktree-prep` は無条件に `$ensured = $true` を返す（隔離プローブで `exists=False` なのに `ensured: true` を確認）。
- **修正方針**: `$ensured = (-not [string]::IsNullOrWhiteSpace($artifactsPath)) -and (Test-Path -LiteralPath $artifactsPath)` に変更する。

#### [R2-P2-2] `fugu-coord.ps1 reserve` が共通パラメータ `-Minutes` を無言無視する（ドキュメント例との不整合）
- **対象**: `distribution/scripts/fugu-coord.ps1` L20, L22, L1135-1153（および参照 `docs/ops/PARALLEL-SESSIONS.md` L73）
- **内容**: `-Minutes` はスクリプト共通パラメータのため `reserve -Minutes 20` が構文エラーにならず受理されるが、`reserve` 側は `$DurationMinutes`（既定 `10`）のみを参照して `-Minutes 20` を無言無視する。実際に `docs/ops/PARALLEL-SESSIONS.md` L73 のコマンド例が `-Minutes 20` を使用しており、コピー実行すると意図せず 10 分予約になる。
- **修正方針**: `reserve` で `$Minutes -gt 0` のときは `$DurationMinutes` の別名として採用する（または未指定時フォールバック）とともに、`PARALLEL-SESSIONS.md` L73 を `-DurationMinutes 20` に揃える。

#### [R2-P2-3] `build.gradle.kts` `resolveFuguArtifactsDir()` のファイル誤判定防止・空ディレクトリ除外・`commondir` 対応
- **対象**: `build.gradle.kts` L11-53
- **内容**: L15 の `candidate.exists()` は通常ファイルでも真になるため `candidate.isDirectory` が望ましい。また L39 (`mainArtifacts`)・L48 (`fuguWorkArtifacts`) は L21 と同様に空ディレクトリを除外（`listFiles()?.isNotEmpty() == true`）し、L35-36 の worktree 親推定は `<gitDir>/commondir` が存在すればそれを参照するとより堅牢。

#### [R2-P2-4]（Round 1 P2-5 残存）`stage-prod-26.2.ps1` の BOM なし UTF-8 内非 ASCII 84 バイト
- **対象**: `distribution/scripts/stage-prod-26.2.ps1`（L11, L109, L442 等に `—` やコメント内 `コピー` 計 84 バイト）
- **内容**: 本番判定ロジック自体は ASCII＋UTF-8 バイト比較のため実害はないが、PowerShell 5.1 ではエラーメッセージ中の em-dash（`—`）が文字化けする。`live-test.ps1` と同様に純 7-bit ASCII 化（`--` 置換）または UTF-8 BOM 付与が望ましい。

#### [R2-P2-5]（Round 1 P2-4 継続）複数リソース待機の理論上のスターベーション
- **対象**: `distribution/scripts/fugu-coord.ps1` L811-856
- **内容**: 単一リソース要求が絶え間なく割り込む極端な負荷下で `verify-server,gui-client` 同時待機者が後回しになり続ける理論上の可能性が残る（現在は運用ガイドの事前予約併用で回避）。

---

## 4. 新規追加機能の観点別評価

| 検証対象 | 評価 | 所見 |
|---|---|---|
| `build.gradle.kts` (`resolveFuguArtifactsDir`) + 5 モジュール | **PASS（P2 軽微のみ）** | 5 モジュールすべての参照統一・直書きゼロ・Gradle コンパイル成功を確認。空ディレクトリ判定等のみ軽微改善余地（R2-P2-3）。 |
| `distribution/scripts/fugu-env.ps1` | **要修正（P1: 1 件）** | `ConvertTo-FuguFullPath`, `Resolve-FuguRealPath`（未存在サブパス＋末尾 `\`＋ジャンクション）, `Test-FuguIsProductionPath`, `Ensure-FuguWorktreeArtifacts`（スペース・日本語パス含む）は良好。`Get-FuguMainRepoRoot` の末尾 `\` エスケープ破壊のみ修正要（R2-P1-2）。 |
| `distribution/scripts/fugu-coord.ps1` | **PASS（P2: 2 件）** | Round 1 の全 P0/P1/P2 指摘を完全解消。単一行圧縮 JSON・UTF-8 出力（非コンソール環境含む）・`heartbeat -OwnerPid`・`check-main-clean` の `main` worktree 解決はすべて実測 PASS。`worktree-prep` の `ensured` 判定（R2-P2-1）と `reserve -Minutes` 無言無視（R2-P2-2）のみ軽微改善余地。 |
| `distribution/scripts/verify-slots-init.ps1` | **要修正（P1: 2 件）** | 排他リース取得・`try...finally` 解放・`.fugu-live-test-*` 除外・`rcon.port` 検査・アトミック書換は良好。一方で `slot-3` の `GachaHttpPort=8167` が実導入済み `FuguSoundboard` と衝突（R2-P1-1）、および相対パス解決の `[IO.Path]::GetFullPath` 残存（R2-P1-3）を修正要。 |
| `distribution/scripts/test-parallel-coord.ps1` (17 項目) | **良好（R2-P1-1 連動更新要）** | 17/17 PASS。配列型/生 JSON チェック・実プロセス並列競合・実 git worktree・実ジャンクションを使っており偽陽性なし。R2-P1-1/2/3 の修正に合わせ、ポート非重複・末尾 `\`・`Set-Location` 相対パスの回帰ケース追加を推奨。 |

---

## 5. 最終判定

- **判定**: **FAIL**
- **残件数**: **P0: 0 件 / P1: 3 件 / P2: 5 件**
- **マージ前必須対応**: **R2-P1-1・R2-P1-2・R2-P1-3** の 3 件を修正し、`test-parallel-coord.ps1` へ回帰検証を追加したうえで再確認（Round 3）すること。
