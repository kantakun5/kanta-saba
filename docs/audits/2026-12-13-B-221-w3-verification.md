# B-221 Wave 3（G3）検証証跡

## メタデータ（§5.3 必須項目）

| 項目 | 値 |
|---|---|
| **ゲート** | `G3 Wave 3`（`B-221d` Watchdog 4 状態分離・所有永続化／`B-221f` WAL 点検・安全保守ローテーション・Temp 掃除・VerifyOnly） |
| **検証日時 (UTC / JST)** | `2026-12-17T16:12:27Z` – `2026-12-17T16:24:05Z`（`2026-12-18 01:12–01:24 JST`、最終 G3 実機訓練。単体・静的試験は同日実施） |
| **`planSha256`** | `45ACEC48947968DB08530E379E4ACE1873F79BC8153E6272D075FBDCEC2F4484`（`docs/batches/B-221-IMPL-INFRA-FOUNDATION.md` 凍結原本・不変確認済み） |
| **`masterPlanSha256`** | `764920A51091F5788AC407DDD0BEE657D8BEF0A08A16168F2FA15412BEA85246`（`docs/ops/INFRASTRUCTURE-MASTER-PLAN.md` 凍結原本・不変確認済み。書き込みなし） |
| **`commitSha`（基線）** | `8f756b6ddd9fa69cb69b860b9e4efb4e591ee41a`（ブランチ `feat/b221-infra-impl`、worktree `wt-b221-infra-impl`。Wave 1〜3 の変更は未コミット、`main` 未変更） |
| **`runId`** | G3 訓練: `g3-slot3-init` / `g3-slot3-wal0` / `g3-slot3-b1` / `g3-slot3-r1` / `g3-slot3-gs1` / `g3-slot3-b2` / `g3-slot3-r2` / `g3-slot3-gs2` / `g3-slot3-rotate-audit` / `g3-slot3-clean-audit`（VerifyOnly は Read-Only のため runId なし） |
| **`coordLeaseId`** | `lease-ef2e433b8deb`（owner=`ses-b221-infra`、resource=`verify-server`、slot=`slot-3`。`before-rename` / `run1-before-backup` / `run1-after-restore` / `run2-after-restore` / `after-rotate-cold-audit` / `after-clean-temp-audit` の 6 時点で継続所有を実測、解放済み） |
| **`targetClass`** | `VERIFY_SLOT_3`（検証枠 `slot-3` 原本を一時退避し、パス上に合成データセットを生成して訓練。実サーバーデータ・本番・実トンネル非使用。終了後 `slot-3` 原状復帰・退避削除） |
| **`preState` → `postState`** | `MANAGED`（合成 `Initialize-FuguInfraState` 直後・Run1 前）→ `MANAGED`（Run2 復元・監査・`Inspect-FuguInfraState` 最終状態）。復元 epoch は `1 → 2 → 3` で単調進行 |
| **訓練結果** | **PASS**（G3 訓練 overall PASS、復元 2 回・合成秘密再供給・3 者照合・VerifyOnly 連続 2 回・WAL 点検・監査ローテーション・Temp 監査すべて期待どおり、cleanup 完了後に PASS 確定） |
| **本番・`slot-1`・実 OS タスク・実トンネル非接触** | 確認済み（本番 `Desktop\26.2 - コピー`、`slot-1` `Desktop\26.2`、`pins.json`/`packwiz`/公開先、実タスクスケジューラ登録、FW、実トンネル/playit、実外部通知は未接触） |

---

## 1. 自動テスト・静的ゲート証拠

| # | 検証項目 | コマンド | 結果 |
|---|---|---|---|
| ① | Watchdog スイート（G3① 全項目） | `node distribution/scripts/test-b221d-watchdog.mjs` | **116 passed / 0 failed**（R1/R2 指摘修正後、単独実行。4 状態・`:8780`→cloudflared 非誤爆・session.lock 排他オープン・`op.lock` 短窓・開始意図/3 点 adopt・`UNOWNED_PROCESS`・3 系統保守優先・非対話テンプレート・秘密非露出モック通知・`register-user-tasks.ps1 -DryRun`・テンプレート実引数/除外対象/実再起動/インフラ状態ゲート・重複/不正引数 Fail-Closed・例外 canary 等）。注: ホスト全体のコマンドヒント走査（実行ファイル leaf 名一致）のため、並行実行や残存モックプロセスがある環境では Fail-Closed 側の偽 FAIL（114 passed / 2 failed）が観測された（非ブロッキング P2、単独・隔離実行では 116/0）。 |
| ② | 保守・掃除・VerifyOnly スイート（G3② 全項目） | `node distribution/scripts/test-b221f-maintenance.mjs` | **ALL PASS（266 checks）**（R1/R2 指摘修正後。WAL 事前判定・3 列・負値拒否・TRUNCATE 停止証明、`COMPLETE_COLD` 後継 `fullRestoreVerified` 削除条件/`stage-*` 別基準/絶対保護/空き容量 Fail-Closed、WAL DB を含む `VerifyOnly` 非破壊・連続 2 回 PASS、Temp 逆算除外・CIM 失敗列挙のみ、`maintenance.lock.json`/legacy 環境ゲート、テスト継ぎ目ゲート 等） |
| ③ | G3 実機訓練（合成隔離 `slot-3`） | `node <TempOpencode>\run-b221-g3-slot3-drill.mjs` | **overall PASS**（`b221-g3-slot3-report.json`、report SHA-256 `820f73d896f7f1746f4890b7747454deefe05a75d83fe6b686fb2e3d7e63d9e8`） |
| ④ | Java 単体（触った Java モジュール） | — | **Wave 3 で Java 変更なし（対象モジュールなし）**。新規・変更 `.java` ファイルはなく、既存 Java モジュールは W1/W2 検証時のまま（参考: W2 で `:fugu-media-gateway:test` 117 / `:fugu-rpg:test` 161 / B-219 系 0 fail 確認済み） |
| ⑤ | 凍結原本不変 | `Get-FileHash ... -Algorithm SHA256` | 2 本とも上記期待値一致（文書への書き込みなし） |

---

## 2. Watchdog（`B-221d`）実装・受入結果

正本: 凍結原本 §3.8・§5.1 G3①・Rev5-R1 条件（開始意図の事前固定/同一 ID 照合）。成果物: `distribution/scripts/watchdog-prod.ps1`、`distribution/scripts/register-user-tasks.ps1`、`distribution/scripts/lib/watchdog-services.example.json`、`distribution/scripts/test-b221d-watchdog.mjs`（すべて新規）。

| 契約 | 確認結果（実装・試験） |
|---|---|
| **対象固定** | `FuguMapGateway` / `BlockGenWorker` はテンプレート `excludedServices` と実行時ハード除外の双方で対象外。runtime から `excludedServices` を除いてもハード除外が有効（正規化で `fugumapgateway` 等の表記ゆれも除外）。`start-map-gateway.ps1` は手動専用のまま。 |
| **4 状態分離・4 観測チャネル** | 生存／局所異常／依存先異常／外部不明を同一周期の観測から分離。外部不明・依存先異常では再起動せず通知維持。局所異常と依存先異常は別チャネルで照合し、いずれか不明なら再起動しない。観測不能・`session.lock` HELD＋所有記録なしは TCP 待受/REFUSED によらず `UNKNOWN_OBSERVATION` で遮断。`:8780` 停止時に `cloudflared` を誤爆再起動しないことをモックで実証。 |
| **健全性契約** | Paper ループバック TCP＋`<level-name>/session.lock` 非破壊排他オープン。MediaGateway `:8787` `/health` 200 `ok=true`＋`/v1/jukebox/audio/<64桁0>` 404 `JUKEBOX_PATH_ISOLATED`。専用 `:8786` 有効時 401 `NO_TOKEN`／`_probe` 400 `BAD_HASH`／`/v1/token` 404。ProposalWorker `:8788` `/health` 200、patchnotes-site `:8780` `/client/latest.json` 200。Paper ポート未指定・`server.properties` 欠落/解析不能時は 25565 へフォールバックせず設定拒否。 |
| **所有取得・開始意図** | 起動前に `watchdog-state.json`（原子置換＋fsync）へ対象・世代（deploymentId/generationId）・予算（`CIRCUIT_OPEN` 枠・失敗回数・窓）・一意意図 ID を固定→`Start-Process -PassThru` PID/StartTimeUtc＋CIM `CommandLine` SHA-256 指紋→起動後に同一意図 ID で照合して所有確定。起動中も同一世代・所有を検証。意図/現物不明は保全。生コマンドライン・秘密は非保存。 |
| **再起動後 adopt** | 再起動後の `watchdog-state.json` 読込で PID 生存＋StartTimeUtc ±1 秒＋指紋一致の 3 点全一致時のみ adopt。`CIRCUIT_OPEN`・失敗回数・窓時刻を引継ぎ、窓切れでリセット。世代の片側空・不一致は遮断（双方空は合成隔離のみ）。`desired-state.json` と `generation-state.json` 双方存在時の deploymentId 不一致は破損扱いで遮断。 |
| **`UNOWNED_PROCESS`・再起動レース** | 記録なしで待受中／3 点不一致／意図保留／ロック前観測後の同時実行は `UNOWNED_PROCESS` または `WD_ALREADY_RUNNING` として停止・強制終了・二重起動なし。`watchdog.lock`（単一インスタンス排他）＋`op.lock` 内での状態再読込・鮮度再検証を実装し、競合テストで状態無変更を確認。`op.lock` 取得後の再検証で既所有なら adopt/no-op。 |
| **`op.lock` 短窓・保守 3 系統** | ポーリング中は `op.lock` 非保持、起動/停止/状態遷移の短窓のみ取得。`op.lock` 他者保持中は即退避。`maintenance.lock.json`（非 CLEAR/破損）／`desired-state.json` `MAINTENANCE`／`maintenance.flag` のいずれかで単独再開せず現状態保全を優先。 |
| **インフラ状態ゲート** | 起動・再起動・停止判断前に `Inspect-FuguInfraState` を評価し `MANAGED` のみ許可（`FRESH_INIT` は明示 `-AllowFreshInit`、`HWM_RECOVERY`/`DIRTY_ABORTED`/`LEGACY_ADOPT` は再起動せず保全）。 |
| **非対話起動口・タスク登録** | テンプレートに `pause`/`Read-Host`/広範 `Stop-Process` なし。`playit` は `--secret-path` 存在時のみ直接 exe、本番 `media-gateway` は `--production`＋`FUGU_REQUIRE_PRODUCTION=1`、ProposalWorker は実体 `FuguEconomyProposalWorker.jar`＋`--jev-key-file`、stage 起動口と静的突合。`--jukebox-port` は全出現値が `jukeboxSplitPort` と一致し、設定時は `--jukebox-root` を必須化（矛盾重複・欠落は Fail-Closed）。`register-user-tasks.ps1` は `-DryRun` のみ許容（実登録は `REFUSAL_DRYRUN_REQUIRED`）、`/SC ONLOGON /RL LIMITED` のサインイン前非保証を明記・出力。`-DryRun` 実行で実 OS タスクを作成しないことを `schtasks /Query` で確認。 |
| **秘密非露出モック通知・例外** | 通知はモックファイルのみ、カナリ秘密が出力・状態・通知に出ないことを検証。デバッグ例外・最上位 catch は理由コード/種別名のみで生メッセージ・生スタック・秘密を出さない（例外 canary テスト）。`FUGU_WD_TEST_MODE=1` 併記時のみ時刻偽装有効。子ログは直近 5 件、通知は 1 MiB で回転（上限テスト）。 |

---

## 3. 保守・ローテーション・Temp 掃除・VerifyOnly（`B-221f`）結果

正本: 凍結原本 §3.9・§3.4（検証台帳/epoch）・§5.1 G3②③。成果物: `distribution/scripts/maintenance-prod.ps1`、`distribution/scripts/test-b221f-maintenance.mjs`（新規）。既定値はすべて help・出力に明記（`ColdKeepNewest=1`、`StageKeepNewest=10`、`TempMinAgeHours=24`、`MinFreeBytes=0` は監査用で `-Apply` 回転は明示閾値必須、`CheckpointMode=PASSIVE`）。

| 項目 | 検証結果 |
|---|---|
| **WAL チェックポイント** | `PRAGMA journal_mode` 事前照会で非 WAL は `CHECKPOINT_NOT_APPLICABLE`（偽 `(0,0,0)` 成功なし）。WAL 時 `(busy, log, checkpointed)` 3 列を検証し、`busy!=0`・`log!=checkpointed` → `CHECKPOINT_INCOMPLETE`、負値 → `CHECKPOINT_NOT_APPLICABLE`。`TRUNCATE` は `-AllowTruncate`＋停止証明時のみ（稼働中は拒否）。`maintenance.lock.json` が非 CLEAR/破損なら拒否。G3 訓練実測: `map-gateway/sessions.db`（WAL）で `CHECKPOINT_OK / journalMode=wal / busy=0 / log=0 / checkpointed=0 / PASSIVE / truncateAllowed=false`（空 WAL での `(0,0,0)` 成功であり、非自明な 3 列不変条件は合成テスト 266 checks 側で検証）。 |
| **`COMPLETE_COLD` ローテーション** | 削除条件は manifest/sidecar 完全検証＋ピンなし＋`ColdKeepNewest` 外＋最後の健全/確認待ち最新でない＋同一 instance・厳密に新しい後継の `kind=restore` 台帳（`fullRestoreVerified=true`・`runId` 非空・ファイル名 `<runId>.json`・フォルダ kind 一致・後継 manifest SHA/epoch 束縛）あり。`VerifyOnly`・backup・diagnostic 台帳は証跡にしない（罠テスト実証）。ピンは `-PinnedCaptureIds`・`maintenance.pin`・manifest `pinned:true`・`pre-deploy-*` を保護。新しさは `highestControlEpoch` → `captureCompletedAtUtc`（DateTime 解析）→ `captureId` の順で決定。capture 削除時は対応 `verification-ledger/<captureId>` を `state/<instanceId>/retired-ledger/<captureId>` へ退避し、削除後 `Inspect-FuguInfraState` が `manifestCorrupt=false / ledgerCorrupt=false` を維持（全候補事前検証・失敗時ロールバック）。 |
| **`stage-*` ローテーション** | `plugin-backups/stage-*` は別基準でピン留め（パラメータ/`maintenance.pin`/manifest `pinned:true`）・現行（最新）・直前（2 番目）・直近 10 世代を保護。順位は manifest `createdAtUtc`（DateTime 解析）→名前タイムスタンプ→mtime、`-N` サフィックスは同点時の数値タイブレーク。ピン作成による mtime 変化で順位が変わらない（回帰テスト）。破損 manifest/reparse は保護しつつ順位枠を奪わない。 |
| **絶対保護・空き容量** | 最後の健全世代・ピン・確認待ち最新・`quarantine/`・`.staging`/`.tmp`・ReparsePoint/所有不明は削除しない。`-Apply` 回転は `-MinFreeBytes>0` 必須（未指定は `MIN_FREE_BYTES_REQUIRED`）。保護後も空き不足なら `FREE_SPACE_INSUFFICIENT` / `severity:CRITICAL` / 削除 0 で Fail-Closed（監査モードでも同シグナルを出力）。`-DryRun`/監査/`-Apply` 無指定は削除ゼロ。 |
| **`VerifyOnly`（非起動）** | Read-Only で manifest/sidecar SHA・generationClass・instanceId/captureId・全 172 ファイルの存在/サイズ/SHA・余分ファイル（`files/`・manifest 一式・`maintenance.pin` 以外を拒否）・DB 記述子（11 件、`sqlite-ops inspect`、`files/` 内パス制約）を検証。DB は本体＋`-wal`/`-shm`/`-journal` を専用一時ディレクトリへコピーして inspect するため capture ツリーを一切変更しない（WAL モードでも連続 2 回 PASS、ファイル一覧/SHA/サイズ/mtime 不変をテスト実証）。改ざん・欠落・記述子欠落・パス逸脱は FAIL。出力に `restoreEvidence=false / fullRestoreVerified=false / evidenceClass=VERIFY_ONLY_NOT_RESTORE_EVIDENCE` を明示し、実復元証拠・削除判断に代用しない。G3 訓練実測: b1 は連続 2 回 PASS、b2 も **PASS**（`restoreEvidence=false`）。 |
| **`Temp\fugu-build` 掃除** | `git worktree list --porcelain` から全アクティブ worktree の `Get-FuguBuildRoot`（`<slug>-<hash8>`）を同一アルゴリズムで逆算し完全除外。正規 `%LOCALAPPDATA%\Temp\fugu-build` 直下の非 ReparsePoint・`<slug>-<hash8>` 形式・24h 超・ロック検査通過・プロセス参照なしのみ削除対象。関連プロセスの空 CommandLine／CIM 取得失敗／空 worktree 列挙／`FUGU_BUILD_ROOT` 環境時（走査根との重なり含む）／`FUGU_BUILD_LEGACY=1` 時は Fail-Closed で列挙のみ（削除禁止）。テスト継ぎ目（注入）は `-TestFixtureOnly` 必須で実根・`-Apply` と併用不可。G3 訓練実測: 監査モード（`-Apply` なし）で `mode=audit / apply=false / enumerateOnly=true (AUDIT_MODE) / worktreeListOk=true / activeWorktreeCount=18 / cimOk=true / entryCount=44 / deletedNames=[]`、実 `Temp\fugu-build` は未削除。 |

---

## 4. G3 実機訓練（合成 `slot-3` 隔離・`lease-ef2e433b8deb`）

実行: `run-b221-g3-slot3-drill.mjs`（`b221-g3-slot3-report.json`）。原本 `slot-3` を退避し、合成データセット（SQLite 11 種 WAL 含む・H2 1 種・ワールド 4 種・全管理設定/パック/起動口・合計 172 ファイル・DB 記述子 11 種）を生成して実施。詳細な訓練記録は独立証跡 [2026-12-13-B-221-restore-drill-log.md](2026-12-13-B-221-restore-drill-log.md)。

- **Run 1**: 合成初期化（`g3-slot3-init`）→ WAL `checkpoint`（`g3-slot3-wal0`）→ `COMPLETE_COLD` backup `g3-slot3-b1`（`capture-20261217161236-49d72bd2`, highestEpoch=1, manifest SHA-256 `d0eb1807…32ab5`, 28,928 ms）→ **VerifyOnly PASS（連続 2 回）**（fileCount=172, dbDescriptors=11, generationId `d826e3cc…48cd`, restoreEvidence=false）→ 業務状態破壊 → `restore-prod-26.2.ps1` `g3-slot3-r1`（`SupplyDir` 合成秘密再供給, 41,188 ms）→ `prod-preflight-check.ps1 -Profile prod-readiness` **PASS** → `Invoke-FuguGuardedStart` `g3-slot3-gs1`（合成短命プロセス、`registrationVerified=true`）→ 3 者照合 **一致**（残高 125000 / inventory `["sword-125000"]` / 料理未決済 450 / bags・playerdata・pending-items・cooking journal・level.dat SHA-256 の Before=Archive=Restored）、epoch `1 → 2` 単調増加。
- **Run 2**: 業務状態変更（残高 250000 / inventory `["sword-250000"]` / 未決済 900 / 各ハッシュ変更）→ backup `g3-slot3-b2`（`capture-20261217161408-da78f93f`, highestEpoch=2, manifest SHA-256 `2a60bbd2…ceb4c`, 29,266 ms）→ 破壊 → restore `g3-slot3-r2`（43,304 ms）→ preflight **PASS** → GuardedStart `g3-slot3-gs2` **PASS** → 3 者照合 **一致**、epoch `2 → 3` 単調増加、`b2.highestControlEpoch == r1.controlEpoch` 確認。VerifyOnly b2 **PASS**（`restoreEvidence=false`）。
- **監査・掃除・最終状態**: `rotate-cold` 監査（`ColdKeepNewest=1`, `MinFreeBytes=1048576`, 実空き 5,749,411,840 bytes）→ b2 は `KEEP_NEWEST / NEWEST_AWAITING_CONFIRMATION / LAST_HEALTHY` で保護、b1 は後継 b2 の `kind=restore, fullRestoreVerified=true` 台帳により `successorVerified=true`（`deletableCaptureIds=[b1]`）、`deletedCaptureIds=[]`・両 capture 現存。`clean-temp` 監査は削除 0。最終 `Inspect-FuguInfraState`: `MANAGED`, `manifestCorrupt=false`, `ledgerCorrupt=false`, `manifestCount=2`, `ledgerCount=4`。
- **証跡保存**: TEMP backup root は終了時に削除し、非秘密メタデータ（両 capture の `backup-manifest.json` / `backup-manifest.sha256.json` と `verification-ledger/<captureId>/{backup,restore}/*.json` のみ）を `<TempOpencode>\b221-g3-evidence` へ保存（ファイル/秘密はコピーせず）。cleanup 完了後に `slot3Restored=true` / `leaseReleased=true` を確認して `overall=PASS` を確定。リース所有確認 6/6・すべて ok。`evidenceCopies` の manifest/sidecar SHA-256 は report の期待値と一致。
- **登録ドライラン**: `register-user-tasks.ps1 -Target <slot-3> -DryRun` exit 0、`ONLOGON`/`LIMITED` とサインイン前注意を出力、実タスク未作成。

---

## 5. 5 種証拠の分離記録（§5.2 準拠）

1. **①`VerifyOnly`（非起動完全性検証）**: `maintenance-prod.ps1 -Action verify-only` により b1（連続 2 回）/b2 が PASS（manifest/sidecar SHA・172 ファイル・11 DB 記述子・余分ファイルなし、capture ツリー不変）。改ざん・欠落・記述子欠落・パス逸脱の負対照は FAIL をテスト。**`restoreEvidence=false` と明記し、実復元成功証拠にしない**。
2. **②復元起動（単調 epoch＋起動）**: Run1/Run2 の restore→preflight PASS→`Invoke-FuguGuardedStart` 登録確認（合成 node 短命プロセスによる起動ラッパ検証であり、実 Paper 起動ではない）→ epoch 1→2→3。実 Paper・実 OS サービス起動は G3 非ゴール/未実施。
3. **③パック有効とクライアント配信/適用**: G3 では未実施（W2/G2A の 3 パック系実機結果は Wave2 証跡参照）。**実クライアント適用・スクリーンショットは未検証**のまま。
4. **④残高・物品/現物・未決済台帳・DB・ワールドの実照合（合成データ）**: 各 Run で Before=Archive=Restored の 3 者一致（Run1: 残高 125000・inventory `["sword-125000"]`・未決済 450・bags `60c44221…debde`・playerdata `518451ea…d15`・pending-items `251f86f1…e6f9`・journal `a4043268…4d8`・level.dat `147b2767…5896`。Run2: 残高 250000・inventory `["sword-250000"]`・未決済 900・bags `f6898ed3…ca27d`・playerdata `0292f9cd…4055`・pending-items `ea74823e…e6d`・journal `69ea5663…4b44`・level.dat `d9713e58…b7a0`）。合成シード値に対する照合であり本番データではない。
5. **⑤独立パトロール判定者記録**: [2026-12-13-B-221-w3-patrol.md](2026-12-13-B-221-w3-patrol.md)（独立 3 並列＋異モデル単独探索、最終判定は同ファイル）。

---

## 6. 境界・未検証・残存 P2 観察

- **非接触**: 本番 `Desktop\26.2 - コピー`、`slot-1` `Desktop\26.2`、実 OS タスク登録（`schtasks /Create` 等）、FW 設定、実トンネル/playit、実外部通知、`pins.json`/`packwiz`/公開先、凍結原本 2 本（SHA 不変）への接触・書込みなし。`slot-3` は訓練終了後に原状復帰、リース `lease-ef2e433b8deb` 解放済み。最終確定訓練では `slot-2` は未使用・未接触。
- **未実施/別承認**: G4 本番配備、実 OS タスク登録、実外部通知、実トンネル、実クライアント適用・スクリーンショット、実 Paper 起動での Watchdog 常駐運転、非空 WAL の大規模チェックポイント（G3 訓練は空 WAL、3 列不変条件・非空/`-shm` 同梱 VerifyOnly 非破壊は合成テストで検証）、実 `Temp\fugu-build` の削除（監査のみ）。
- **残存非ブロッキング P2 観察（パトロール記録）**: ①Watchdog のバックオフ/サーキット規則は B-221 計画の窓・予算・`CIRCUIT_OPEN` 永続化に合わせ、親設計の遅延バックオフ記述との差分はスクリプトヘッダ/テンプレート注記に文書化、②サーキット窓 600 秒/3 回・ログ/通知上限は配備パラメータ（親設計 §7.1 のログ回転 `logs/*.log.gz` 等は本 Wave の所有ファイル範囲外で未実装）、③停止は直接所有 PID のみ（テンプレートは直接 exe、プロセスツリー停止なしを明記）、④`cloudflared` は PATH 前提・`paper.jar` 名・ヒープ既定差（テンプレート 2G/4G vs stage 生成 1G/2G）は runtime 設定注記、⑤SQLite properties の非厳格 UTF-8 デコード等 W1/W2 由来の観察は Wave2 記録を継承、⑥G3 訓練の証跡は合成シードと合成短命起動ラッパであり実運用性能・実機目視を証明しない、⑦`pre-deploy-*` ピンや `pinned:true` は生成側未導入のため将来対応、⑧監査モードは削除ゼロで実 `Temp\fugu-build` の削除テストは合成 fixture のみ、⑨監査・VerifyOnly の読取は `op.lock` を生成しない設計（capture 公開後不変・apply 側ロック下再検証のため競合時も fail-closed 方向、コード冒頭に理由明記）、⑩`Remove-MaintSafeTree` の事前検査と削除の間の極小 TOCTOU は直接所有外プロセスのロック取得に限られ、事前検査・ロールバックで影響を限定、⑪`watchdog-prod.ps1` のコマンドヒント走査がホスト全体の実行ファイル leaf 名参照のため、テスト並行実行時にモック残存を拾い Fail-Closed 側の偽 FAIL（114/2）を生じ得る（製品は誤起動しない方向、監査記録に明記）、⑫`generation-state.json` の deploymentId が空白の場合の不一致検査スキップ、`jukeboxSplitPort` 未設定時の split 引数受理・`--jukebox-root` 重複寛容（いずれも通常テンプレート/生成側では発生しない防御的厳密化余地）、⑬VerifyOnly 一時コピー削除はベストエフォート（実測残留 0）、`Get-FuguMaintenanceLockState` 未定義時 fail-open は必須 dot-source 下で到達不能、`FUGU_BUILD_ROOT` 同一/祖先形・フォールバック `-N` 同点・例外時一時削除の直接テスト未追加（共有コードで判別形テスト済み）。
- **途中訓練の補足**: R1/R2 検証段階では `slot-3` が他セッション使用中だったため予備訓練を `slot-2` で実施し、終了時に `slot-2` を原状復帰・リース解放した。本証跡は R2 修正後に `slot-3` を取得して再実施した最終確定値のみを記載する（最終訓練で `slot-2` は未接触）。
- **計画外変更**: Wave 3 では所有ファイル以外への変更なし（W1-A/W1-E/W2 所有ファイルは W2 時点のまま変更なし）。
