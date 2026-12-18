# B-221 Wave 3（G3）実行計画 — Watchdog 4 状態分離・所有永続化と安全保守・復元訓練証跡

## 1. 状態

**CLOSED**（2026-12-18 完了。R3 独立パトロール 4 体すべて `PASS`・`P0=0 / P1=0`、G3 訓練 PASS、証跡作成済み。残存は非ブロッキング P2 観察のみ。詳細は §7 完了記録）。

- 親計画（凍結原本）: [B-221-IMPL-INFRA-FOUNDATION.md](B-221-IMPL-INFRA-FOUNDATION.md) Rev5 §3.8・§3.9・§4.2 Wave 3・§5.1 G3
- 親設計（凍結原本）: [../ops/INFRASTRUCTURE-MASTER-PLAN.md](../ops/INFRASTRUCTURE-MASTER-PLAN.md) Rev5（**書き込まない**）
- G0 監査: Dot 受付 `dcb3451480b20f5ba33a0176c3a0c50e93f1c341348c9bbab656fa28f43596a5`
- 前提: [../audits/2026-12-13-B-221-w2-verification.md](../audits/2026-12-13-B-221-w2-verification.md)（G2A PASS）

## 2. ゴール / 非ゴール

### ゴール（G3 技術線・合成隔離のみ）

1. **Lane W3-D（`B-221d`）**: `watchdog-prod.ps1`・`watchdog-services.example.json`・`register-user-tasks.ps1`・`test-b221d-watchdog.mjs` を構築。
   - 4 状態分離（生存／局所異常／依存先異常／外部不明）、外部不明・依存先異常は再起動せず通知維持
   - ローカル健全性（Paper loopback TCP＋`session.lock` 非破壊排他オープン、MediaGateway `/health`＋`/v1/jukebox/audio/<64桁0>` 404、専用 `:8786` 有効時の 401/400/token 404、ProposalWorker `/health`、patchnotes-site `/client/latest.json`）
   - 所有取得（`Start-Process -PassThru` PID/StartTimeUtc＋CIM `CommandLine` SHA-256 指紋＋`watchdog-state.json` 原子置換＋fsync、起動前開始意図固定 `CIRCUIT_OPEN`/失敗回数/窓時刻/世代/意図 ID、起動後同一意図照合）、再起動後 3 点一致 adopt、`UNOWNED_PROCESS` 非作用
   - `op.lock` 短窓取得（ポーリング中は非保持、保守中は即退避・再起動しない）
   - 非対話独立起動口（`pause`/`Read-Host`/広域 `Stop-Process` ゼロ、`playit` は `--secret-path` 存在時のみ直接 exe 起動）、`FuguMapGateway`/`BlockGenWorker` 対象外維持
   - 3 系統永続保守抑止（`maintenance.lock.json`/`desired-state.json MAINTENANCE`/`maintenance.flag`）優先、秘密非露出モック通知、`register-user-tasks.ps1 -DryRun`（実 OS 登録なし、`/SC ONLOGON /RL LIMITED` のサインイン前非保証を明記）
2. **Lane W3-F（`B-221f`）**: `maintenance-prod.ps1`・`test-b221f-maintenance.mjs` を構築。
   - WAL チェックポイント: 対象識別＋registry 所有確認＋`op.lock` 下、`PRAGMA journal_mode` 事前照会（`wal` 以外は `CHECKPOINT_NOT_APPLICABLE`）、`PRAGMA wal_checkpoint(...)` 3 列検証（`busy!=0`/`log!=checkpointed`/負値は非成功）、稼働中 `TRUNCATE` 強制禁止（保守窓のみ）
   - 分離ローテーション: `COMPLETE_COLD` 世代は後継の同一対象実復元＋実読戻し独立判定済み（`fullRestoreVerified` 後続証跡、`VerifyOnly` 単独は不可）を削除必須条件、`stage-*` はピン/現行/直前＋直近 10 世代保持、最終健全・ピン・確認待ち最新・`quarantine/`・`.staging`/`.tmp` 絶対保護、保護後も空き不足なら Fail-Closed＋CRITICAL 警告、監査（削除なし）モード
   - `Temp\fugu-build` 掃除: `git worktree list --porcelain` から全アクティブ worktree の `Get-FuguBuildRoot` 逆算を完全除外、正規 `<slug>-<hash8>` 形式・非 ReparsePoint・24h 超・ロック検査通過のみ対象、`Win32_Process` の java/gradle/powershell/pwsh 参照一致または CIM 取得失敗時は列挙のみ（削除禁止）
3. **G3 独立証跡**: 凍結原本へ書かず `docs/audits/2026-12-13-B-221-restore-drill-log.md` に合成 `VerifyOnly`・起動復元・合成秘密再供給・残高/物品/未決済実照合を記録（指揮官実施）。
4. 独立パトロール（`Muse Ember 1.1 ×3` ＋ `SubQ Savant 1.4 ×1`）で `P0=0 / P1=0` 収束。

### 非ゴール（明示禁止）

- 実 OS タスクスケジューラ登録（`register-user-tasks.ps1` は `-DryRun` 検証のみ）、FW 設定、実外部通知、実トンネル/playit 操作、本番配備（G4）。
- `FuguMapGateway` / `BlockGenWorker` の自動起動・Watchdog 対象化（別バッチ）。
- 本番 `Desktop\26.2 - コピー`・`slot-1` `Desktop\26.2`・`pins.json`・`packwiz`・公開先への接触。
- 凍結原本（`B-221-IMPL-INFRA-FOUNDATION.md` / `docs/ops/INFRASTRUCTURE-MASTER-PLAN.md`）への書き込み。
- 実クライアントでのパック適用・実トンネル・実 Discord 連携。
- 計画外ファイル（W1/W2 所有ファイル・`infra-common.ps1`・`sqlite-ops.mjs` 等）の変更（必要になった場合は §4.1 の再合意手続きに従う）。

## 3. ロックした判断

| # | 判断 | 根拠 |
|---|---|---|
| L1 | 凍結原本 2 本はバイト不変（SHA-256 `45ACEC48…` / `764920A5…`） | 凍結原本保護 |
| L2 | 実装は `meta/muse-ember-1.1#max` へファイル非重複の 2 レーン並列委譲。指揮官は実装しない | AGENTS 実装係運用 |
| L3 | W3-D と W3-F の所有ファイルは完全非重複（親 §4.2 の表どおりの新規 4 本＋テスト 2 本） | 並列安全 |
| L4 | Watchdog はポーリング中 `op.lock` を保持せず、起動・停止・状態遷移の短窓のみ取得。保守 3 系統のいずれか有効時は再開しない | 親 §3.8 |
| L5 | Watchdog は開始意図（対象・世代・予算・一意意図 ID）を起動前に `watchdog-state.json` へ永続化し、起動後 3 点一致＋意図 ID 一致時のみ所有確定。不明は保全 | 親 §3.8・Rev5-R1 |
| L6 | 外部不明・依存先異常は再起動しない。`UNOWNED_PROCESS` は停止/強制終了/二重起動を一切せず警告・停止維持 | 親 §3.8 |
| L7 | `COMPLETE_COLD` 削除は後継の `fullRestoreVerified` 後続証跡必須。`VerifyOnly` 単独は不可。`stage-*` は別基準（直近 10 世代等） | 親 §3.9 |
| L8 | Temp 掃除はアクティブ worktree ビルド先を完全除外し、CIM 失敗・参照一致時は列挙のみ。テストは実 `Temp\fugu-build` を削除対象にしない | 親 §3.9 |
| L9 | 実機 G3 訓練は `slot-3` 隔離コピー（リース取得・継続所有・終了時原状復帰＋解放）のみ。実 OS 登録・本番・`slot-1` 非接触 | 並列ルール・非ゴール |
| L10 | 変更は未コミット維持。コミット・`main` 統合・G2B/G2C/G4 はユーザー明示指示待ち | 運用指示 |

## 4. 手順 / レーン分割

### Lane W3-D（`B-221d`）

| 種別 | ファイル |
|---|---|
| 実装（新規） | `distribution/scripts/lib/watchdog-services.example.json` |
| 実装（新規） | `distribution/scripts/watchdog-prod.ps1` |
| 実装（新規） | `distribution/scripts/register-user-tasks.ps1` |
| 試験（新規） | `distribution/scripts/test-b221d-watchdog.mjs` |

### Lane W3-F（`B-221f`）

| 種別 | ファイル |
|---|---|
| 実装（新規） | `distribution/scripts/maintenance-prod.ps1` |
| 試験（新規） | `distribution/scripts/test-b221f-maintenance.mjs` |

### 実行順

1. 計画書作成（本ファイル）・main clean／レーン登録確認（`docs,distribution` 既登録）。
2. W3-D / W3-F 並列実装 → 各レーンが自分の単体試験のみ実行（自己検証の最終判定はしない）。
3. 指揮官側で全テスト再実行＋G3 実機訓練（`slot-3` 隔離、合成 `VerifyOnly`・起動復元・秘密再供給・3 者照合、独立訓練ログ作成）。
4. 独立パトロール 4 体（R1〜収束）。
5. 証跡作成（`w3-verification.md` / `w3-patrol.md` / `restore-drill-log.md`）、リース解放、未コミットのまま報告。

## 5. 完了条件（G3）

- [x] `node distribution/scripts/test-b221d-watchdog.mjs` 全 PASS（親 §5.1 G3① の全項目）— 最終 **116 passed / 0 failed**（単独実行。並行/残存モック時の Fail-Closed 側偽 FAIL 114/2 は非ブロッキング P2 として監査記録）
- [x] `node distribution/scripts/test-b221f-maintenance.mjs` 全 PASS（親 §5.1 G3② の全項目）— 最終 **266 checks ALL PASS**（WAL DB を含む VerifyOnly 非破壊・連続 2 回 PASS を含む）
- [x] 凍結原本へ書き込まない独立訓練証跡 `docs/audits/2026-12-13-B-221-restore-drill-log.md` 作成（`VerifyOnly`・起動復元・秘密再供給・残高/物品/未決済実照合、`planSha256`/`masterPlanSha256`/`generationId`/`manifestSha256`/規模・時間・不変条件/判定者）
- [x] 触った Java 全モジュール単体テスト 0 fail（Wave 3 は Java 変更なし。新規/変更 `.java` なし・該当モジュールなしを確認、既存 Java 回帰は W2 検証結果を継承）
- [x] `slot-3` 隔離で G3 実機訓練 PASS（リース継続所有・原状復帰・解放）— `lease-ef2e433b8deb`、report SHA-256 `820f73d896f7f1746f4890b7747454deefe05a75d83fe6b686fb2e3d7e63d9e8`
- [x] 独立パトロール `P0=0 / P1=0`（`Muse Ember 1.1 ×3` ＋ `SubQ Savant 1.4 ×1`）— R1→R2→R3 の 3 巡、R3 全 4 体 PASS
- [x] 本番・`slot-1`・実 OS タスク登録・FW・実トンネル・`pins.json`・凍結原本の非接触／不変確認
- [x] `docs/audits/2026-12-13-B-221-w3-verification.md` と `w3-patrol.md` 作成

## 6. リスクと対策

| リスク | 対策 |
|---|---|
| テストが実 `Temp\fugu-build` や実プロセスへ誤作用 | W3-F はテスト用隔離ルート/ドライランのみで削除検証。実 `Temp\fugu-build` は G3 証跡で列挙のみ確認 |
| Watchdog テストが実 Paper/MediaGateway を起動・停止 | W3-D は合成 mock プロセス/loopback mock HTTP/一時ディレクトリのみで検証（合成 fixture の短命プロセスを使用） |
| 数値仕様の独断（保持世代数・空き容量閾値等） | 凍結明示値（`stage-*` 直近 10 世代・24h 等）は固定、それ以外は明示パラメータ化し既定値を計画・監査 doc に記録。ユーザー確認が必要な新規値は勝手に固定しない |
| 計画外ファイル変更 | 所有 6 ファイルのみ。W1/W2 ファイル変更が必要なら停止して指揮官へ報告 |
| OS タスク登録の誤実行 | `register-user-tasks.ps1` は `-DryRun` のみ許容し、実行登録は明示フラグ＋別承認なしに拒否 |

## 7. 完了記録（2026-12-18 CLOSED）

- **成果物（6 ファイル新規）**: `distribution/scripts/lib/watchdog-services.example.json`、`watchdog-prod.ps1`、`register-user-tasks.ps1`、`test-b221d-watchdog.mjs`、`maintenance-prod.ps1`、`test-b221f-maintenance.mjs`。所有外ファイル変更なし。
- **テスト**: Watchdog **116 passed / 0 failed**（単独実行）、保守・掃除・VerifyOnly **266 checks ALL PASS**。
- **G3 訓練（合成隔離 `slot-3`）**: overall **PASS**、`lease-ef2e433b8deb`（6 時点継続所有後解放）、`slot-3` 原状復帰、report SHA-256 `820f73d896f7f1746f4890b7747454deefe05a75d83fe6b686fb2e3d7e63d9e8`。VerifyOnly 連続 2 回 PASS、epoch 1→2→3、3 者照合一致、rotate-cold 監査削除 0、clean-temp 監査削除 0、最終 `Inspect-FuguInfraState` 健全。途中の予備訓練は `slot-2` で実施し原状復帰・解放済み。
- **独立パトロール**: R1（4 体 NEEDS_FIX、P0=0）→ 修正 → R2（Ember 3 体 PASS、SubQ のみ P1=1 `VerifyOnly` WAL 非破壊違反）→ 修正 → R3（4 体すべて **PASS**、**P0=0 / P1=0**）。残存 P2 は非ブロッキング観察として監査記録に列挙。
- **凍結原本不変**: `B-221-IMPL-INFRA-FOUNDATION.md` SHA-256 `45ACEC48…F4484`、`INFRASTRUCTURE-MASTER-PLAN.md` SHA-256 `764920A5…85246`。文書への書き込みなし。
- **証跡**: [w3-verification.md](../audits/2026-12-13-B-221-w3-verification.md)、[restore-drill-log.md](../audits/2026-12-13-B-221-restore-drill-log.md)、[w3-patrol.md](../audits/2026-12-13-B-221-w3-patrol.md)。
- **境界**: 本番・`slot-1`・実 OS タスク登録・FW・実トンネル/playit・実外部通知・`pins.json`/packwiz/公開先・実 `Temp\fugu-build` 削除・実クライアント適用は未実施/非接触。変更は未コミット維持（コミット・`main` 統合・G2B/G2C/G4 は別承認待ち）。
