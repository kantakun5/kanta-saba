# T-PARALLEL-COORD: 複数セッション完全並列開発＆予約キュー調整基盤

- **作成日**: 2026-12-05
- **状態**: **CLOSED PASS**（2026-12-05 `main` 統合完了・実 `slot-2`/`slot-3` 初期化＆実 Paper 2 台同時稼働 2/2 PASS 済み）
- **ゴール**: 複数の AI セッションを同時稼働させても、ビルド・単体テスト・2-Bot 検証サーバー・実クライアントテスト・`main` 統合が一切衝突せず、各モデルが自動的に worktree 隔離と予約キューによる譲り合いを行う仕組みを構築する。
- **非ゴール**:
  - 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` の変更（絶対非接触）。
  - UAC（管理者昇格）を要する操作（Windows サービス登録、HKLM 変更、`C:\` 直下への新規フォルダ作成等）。
  - デザイン・素材・既存通信プロトコル（`HelloC2S` / `FCS1` / `FCI1` / `FCM1` / `FCA1`）の変更。

---

## 1. ロックした設計判断

1. **ビルド出力の worktree 自動分離**:
   - `build.gradle.kts` と `distribution/scripts/fugu-env.ps1` が **完全に同一の決定論アルゴリズム** でビルド出力ルート `BuildRoot` を算出する。
   - 優先順位:
     1. 環境変数 `FUGU_BUILD_ROOT` が非空ならそのパスを正規化して使用。
     2. 環境変数 `FUGU_BUILD_LEGACY=1` なら旧パス `C:/Users/12100f/AppData/Local/Temp/fugu-build` を使用。
     3. 既定: ルートディレクトリの実体パス（ジャンクション/シンボリックリンク解決済み）を小文字化し、`\` を `/` に統一し、末尾 `/` を除いた文字列の UTF-8 SHA-256 先頭 8 文字（小文字 hex）を `<hash8>` とし、末尾ディレクトリ名から `[^a-zA-Z0-9_-]` を除去して小文字化・最大 24 文字（空なら `root`）にしたものを `<slug>` とする。
        出力先: `<LOCALAPPDATA>/Temp/fugu-build/<slug>-<hash8>`（各サブプロジェクトは `<BuildRoot>/<project.name>`）。
   - `build.gradle.kts` に `printBuildRoot` タスクを追加し、単体テストで Gradle と PowerShell の出力完全一致を自動検証する。
2. **検証サーバー 3 スロット体制（全 ASCII・UAC 不要）**:
   - `slot-1`: `C:\Users\12100f\Desktop\26.2`（既存、Paper `1123` / RCON `25575`、`priority=9` — ユーザー手動確認用に極力温存し、他が埋まっているときのみ AI 自動割当）
   - `slot-2`: `%LOCALAPPDATA%\fugu-verify\slot-2`（Paper `1124` / RCON `25576`、`priority=1`）
   - `slot-3`: `%LOCALAPPDATA%\fugu-verify\slot-3`（Paper `1125` / RCON `25577`、`priority=2`）
   - 補助シングルトンリソース（各同時 1 本）: `gui-client`（実 Minecraft 画面描画・スクショ）、`merge`（`main` 統合と `STATUS.md` 更新）、`media-gw`（ポート `8787` 共有テスト）。
3. **気を使い合う予約キュー＆調整台帳 (`fugu-coord.ps1`)**:
   - 状態ディレクトリ: 環境変数 `FUGU_COORD_DIR` があればそれ、無ければ `%LOCALAPPDATA%\fugu-coord`。
   - 排他ロック: `<CoordDir>\coordinator.lock` を `System.IO.FileStream(..., OpenOrCreate, ReadWrite, FileShare.None)` で取得（リトライ 50〜120ms、最大 30 秒）。OS 管理のためクラッシュ時も自動解放・UAC 不要。
   - 状態ファイル: `<CoordDir>\coordinator.json`（UTF-8 BOM なし、一時ファイル→置換でアトミック保存）。
   - **事前予約（`RESERVED`）と割り込み防止**:
     - 「あと N 分後から M 分間使いたい」という事前予約を登録可能。
     - `acquire` 時に別オーナーの事前予約 `[startAt, endAt]` に要求区間 `[now, now + duration]` が食い込むスロットには割り込まず、別スロットを選ぶか予約の後ろに回る。
     - 次の事前予約開始時刻までに `duration + 1分` 以内に確実に終わる短時間テストのみ「隙間利用」を許可し、リースの `expiresAt` を予約開始 30 秒前までに自動クランプする。
   - **自動回収（`reap`）**:
     - `ACTIVE` リース: `expiresAt` 超過、または `ownerPid` 死亡（PID 不在または `CreationDate` 不一致）で自動回収。
     - `RESERVED` 予約: `priority != "user"` かつ `startAt + noShowGraceMinutes`（既定 3 分）経過後も未チェックインなら自動失効。
     - `QUEUED`: `ownerPid` 死亡、または `queuedAt` から 60 分経過で自動除外。
     - `lanes`: worktree パスが存在しない、または `updatedAt` から 24 時間経過したものは `stale=true` マーク（明示削除は `lane-done` または `-PruneStale`）。
   - **ユーザー優先ブロック**: `block -Owner user -Slot slot-1 -Minutes <M>` は `priority="user"` で登録され、ノーショー自動失効せず終了時刻まで AI の割り込みを完全禁止する。
   - **オール・オア・ナッシング複数リソース確保**: `-Resources verify-server,gui-client` 等は全リソースを同時に確保できるときだけ `ACTIVE` 化し、デッドロックを防ぐ。
4. **既存セッションとの共存**:
   - `fugu-coord.ps1 check-main-clean` で `main` に未コミット変更（`FuguGachaTickets.zip` 除外）があるか自動判定。既存セッションが `main` 作業中なら新規セッションは別 worktree へ避け、マージも `main` がクリーンになるまで待機する。
   - 既存セッションは「最新 `AGENTS.md` を読んで並列ルールに切り替え」と伝えるか、`fugu-coord.ps1` が `main` に入った時点でビルド分離＆予約キューの物理ガードが即発動する。

---

## 2. インターフェース契約（レーン間固定仕様）

### 2-1. `distribution/scripts/fugu-env.ps1`（dot-source 関数一覧）
- `Get-FuguRepoRoot([string]$StartDir)` -> `[string]` 正規化ルートパス
- `Resolve-FuguRealPath([string]$PathText)` -> `[string]` ジャンクション/シンボリックリンク解決済み実体パス
- `Get-FuguBuildRoot([string]$RepoRoot)` -> `[string]` Gradle `build.gradle.kts` と完全一致するビルド出力ルート
- `Get-FuguJavaHome([string]$RepoRoot)` -> `[string]` JDK 25 パス（存在しなければ throw）
- `Get-FuguGradleUserHome()` -> `[string]` Gradle ホーム（既定 `C:\gradle-home-fugu`）
- `Assert-FuguNotProduction([string]$PathText)` -> 本番パスなら `REFUSAL: production path refused: ...` を throw

### 2-2. `distribution/scripts/fugu-coord.ps1` CLI 契約
- 共通オプション: `[-CoordDir <path>] [-Json]`
- サブコマンド (`-Action` または第 1 位置引数):
  - `status`
  - `init-slots`（既定 3 スロットとシングルトン定義を保証）
  - `reserve -Owner <id> [-Slot any|slot-1|slot-2|slot-3] [-Resource verify-server|gui-client|merge|media-gw] [-InMinutes 0] [-StartAt <iso>] [-DurationMinutes 10] [-NoShowGraceMinutes 3] [-Priority normal|user] [-Purpose <text>] [-StrictTime]`
  - `block -Owner user [-Slot slot-1] [-InMinutes 0] -Minutes <int> [-Purpose <text>]`
  - `unblock -Owner user [-Slot slot-1]`
  - `acquire -Owner <id> [-Slot any|slot-1|slot-2|slot-3] [-Resources verify-server] [-ReservationId <id>] [-DurationMinutes 10] [-TtlMinutes 20] [-Purpose <text>] [-OwnerPid <int>] [-Wait] [-WaitTimeoutSeconds 600]`
    - 成功時（exit 0）の `-Json` 出力必須キー: `ok`, `leaseId`, `slot`, `targetPath`, `serverPort`, `rconPort`, `resources`, `expiresAt`, `reservationId`
    - 取得不可時（`-Wait` なし・タイムアウト時）: exit 2、`-Json` 出力に `ok=false`, `reason`, `suggestedRetrySeconds`
  - `heartbeat -LeaseId <id> [-ExtendMinutes 5]`
  - `release -LeaseId <id>`
  - `cancel -ReservationId <id>`
  - `lane-register -Session <id> -Branch <name> -Worktree <path> -Modules <csv> [-Batch <id>] [-Status <text>] [-OwnerPid <int>]`
  - `lane-update -Session <id> [-Status <text>] [-Modules <csv>]`
  - `lane-done -Session <id>`
  - `reap [-PruneStale]`
  - `check-main-clean [-RepoRoot <path>]`

---

## 3. 並列実装レーン分割（ファイル重複ゼロ）

| レーン | 担当 | 対象ファイル |
|---|---|---|
| **Lane 1** | Hydrogen #1 | `build.gradle.kts`, `distribution/scripts/fugu-env.ps1`, `distribution/scripts/compute-deployment-id.ps1`, `distribution/scripts/run-preflight-local.ps1`, `distribution/scripts/build-client-installer.ps1`, `distribution/scripts/s9-1-upload-smoke.ps1`, `distribution/scripts/s9-3-ttl-smoke.ps1`, `distribution/scripts/security-smoke.ps1` |
| **Lane 2** | Hydrogen #2 | `distribution/scripts/fugu-coord.ps1`, `distribution/scripts/verify-slots-init.ps1`, `distribution/scripts/test-parallel-coord.ps1` |
| **Lane 3** | Hydrogen #3 | `distribution/scripts/live-test.ps1`, `distribution/scripts/stage-prod-26.2.ps1`, `AGENTS.md`, `docs/ops/PARALLEL-SESSIONS.md` |

---

## 4. 検証・完了条件（Definition of Done）

- [x] `distribution/scripts/test-parallel-coord.ps1` 全テストケース PASS（18/18 PASS: Gradle↔PS ビルドキー一致・スロット優先順・事前予約割り込み防止・隙間利用クランプ・ノーショー回収・死亡 PID 回収・ユーザー優先ブロック・6 プロセス同時競合重複 0 件・本番拒否・レーン競合検知・R1/R2 全回帰ケース）。
- [x] Gradle ビルド＆既存単体テスト一式（全 41 モジュールおよび `:printBuildRoot`）が worktree 固有の `fugu-build/parallel-coord-40dad922` へ出力され `BUILD SUCCESSFUL`。
- [x] 独立パトロール（`ag-local-bridge/gemini-4-neon`）によるコード・競合・エッジケース・PowerShell 5.1 互換性・安全ガード監査が Round 3 で最終 **PASS（P0: 0 / P1: 0 / P2: 4）**。
- [x] 全検証ログ・パトロール結果を `docs/audits/2026-12-05-T-PARALLEL-COORD-*.md` / `*.log` に記録（総括: [2026-12-05-T-PARALLEL-COORD-verification.md](../audits/2026-12-05-T-PARALLEL-COORD-verification.md)）。
- [x] 本番 `26.2 - コピー` 未変更、`main` の既存未コミット作業未干渉、UAC 要求ゼロ。
- [x] `main` へマージ、`real-client-test.ps1` への予約キュー（`verify-server,gui-client`）＆動的ポート統合完了、独立パトロール PASS。
- [x] `verify-slots-init.ps1` で実 `slot-2` / `slot-3` を複製し、実 Paper 2 台同時稼働検証（`slot-1` ユーザーブロック下で `tax`＋`money-top` を `-Target auto` 同時起動・全 10 ポート分離・2/2 PASS・スクショ 4 枚・終了後残留 0）を完了。
