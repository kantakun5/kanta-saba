# B-221 合成復元訓練ログ（G3 独立証跡・凍結原本外）

## メタデータ（§5.3 必須項目）

| 項目 | 値 |
|---|---|
| **訓練区分** | G3 Wave 3 技術線・合成隔離対象での復元訓練（独立証跡。凍結原本 `docs/ops/INFRASTRUCTURE-MASTER-PLAN.md` へは書き込まない） |
| **訓練日時 (UTC / JST)** | `2026-12-17T16:12:27Z` – `2026-12-17T16:24:05Z`（`2026-12-18 01:12–01:24 JST`） |
| **`planSha256`** | `45ACEC48947968DB08530E379E4ACE1873F79BC8153E6272D075FBDCEC2F4484` |
| **`masterPlanSha256`** | `764920A51091F5788AC407DDD0BEE657D8BEF0A08A16168F2FA15412BEA85246` |
| **`commitSha`（基線）** | `8f756b6ddd9fa69cb69b860b9e4efb4e591ee41a`（変更は未コミット） |
| **`coordLeaseId`** | `lease-ef2e433b8deb`（owner=`ses-b221-infra`、slot=`slot-3`、6 時点継続所有確認後解放） |
| **`generationId`** | `d826e3ccbe204887a180cb78a392402cf133b541e096db7b8d2fb66ab23748cd`（両 capture 共通・設定不変） |
| **`manifestSha256`** | Run1 `capture-20261217161236-49d72bd2`: `backup-manifest.json` SHA-256 `d0eb1807a9134835e7bc97811633e3fc06ab4a0ebf0aa31141076d5c82132ab5`（sidecar ファイル SHA-256 `9a17229d3114a2141fc68c679d0f158f3ab8a49c2036cdeda12fe0688a8764b1`）／Run2 `capture-20261217161408-da78f93f`: `backup-manifest.json` SHA-256 `2a60bbd2fa3d1d32421256e88cd34ddb110f0f9c770dbef5598674eeb54ceb4c`（sidecar ファイル SHA-256 `c54f2bf58e51fb0c91e35163775c3fe8fb6628d0bc44c44a972b2733288cf1fc`）。メタデータコピーは `<TempOpencode>\b221-g3-evidence` に保存（`files/`・秘密はコピーせず） |
| **対象 / 規模** | `VERIFY_SLOT_3` パス上の合成隔離ターゲット（`slot-3` 原本は一時退避・訓練後に原状復帰）。capture あたり **172 ファイル**、SQLite 11 種（WAL の `map-gateway/sessions.db` 含む）＋H2 1 種、DB 記述子 **11**、ワールド 4 種、パック/起動口一式。**データはすべて合成シードであり本番データではない** |
| **判定者** | 指揮官検証（owner=`ses-b221-infra`、実測・本ログ作成）。独立パトロール判定は [2026-12-13-B-221-w3-patrol.md](2026-12-13-B-221-w3-patrol.md) を参照 |

---

## 1. `VerifyOnly` 結果（非起動・Read-Only）

`maintenance-prod.ps1 -Action verify-only -Target <slot-3> -BackupRoot <temp> -CaptureId <capture>`:

| Capture | 判定 | 検証内容 | `restoreEvidence` / `evidenceClass` |
|---|---|---|---|
| `capture-20261217161236-49d72bd2`（epoch 1） | **PASS（連続 2 回）** | manifest/sidecar SHA・generationClass=`COMPLETE_COLD`・instanceId/captureId・全 172 ファイルの存在/サイズ/SHA・余分ファイルなし・DB 記述子 11 件（専用一時コピーへ `sqlite-ops inspect`、capture ツリー不変）・errors 0 | `false` / `VERIFY_ONLY_NOT_RESTORE_EVIDENCE` |
| `capture-20261217161408-da78f93f`（epoch 2） | **PASS** | 同上（172 ファイル・記述子 11 件・errors 0） | `false` / `VERIFY_ONLY_NOT_RESTORE_EVIDENCE` |

**注**: `VerifyOnly` は非起動の完全性検証であり、実復元成功の証拠ではない（後継 `fullRestoreVerified` 台帳の代用にしない）。WAL DB を含む capture でも本体＋`-wal`/`-shm`/`-journal` を一時コピーして inspect するため capture 内に `-shm`/`-wal` を生成・変更せず、同一 capture への連続 2 回実行も両方 PASS（合成テストでファイル一覧/SHA/サイズ/mtime の完全一致を実証）。改ざん・欠落・記述子欠落・capture 外余分ファイル・パス逸脱は `test-b221f-maintenance.mjs` の負対照で FAIL を確認。

---

## 2. 起動復元訓練結果（合成秘密再供給＋3 者照合）

手順: 合成ターゲット初期化（`MANAGED`）→ `COMPLETE_COLD` コールド退避 → 業務状態破壊 → `restore-prod-26.2.ps1`（合成 `SupplyDir` の外部ファイル秘密＋`inline-secrets.json` 3 キー再供給）→ `prod-preflight-check.ps1 -Profile prod-readiness`（合成秘密強度 `PASS` / `CONFIG_ID=fc6e96b8c6a43a2b1c66c513a3eab2614226ad4d4f5b56196d08170df8786e32`）→ `Invoke-FuguGuardedStart`（合成 node 短命サーバー、登録マーカー確認 `registrationVerified=true`）→ 3 者照合（取得前 / アーカイブ内 / 復元起動後）。

| 項目 | Run 1（capture `…49d72bd2`） | Run 2（capture `…da78f93f`） |
|---|---|---|
| backup 時間 | 28,928 ms | 29,266 ms |
| restore 時間 | 41,188 ms | 43,304 ms |
| epoch（archive → restored） | 1 → 2（単調増加） | 2 → 3（単調増加、Run2 archiveEpoch=2=R1 restoredEpoch） |
| preflight | **PASS**（合成秘密再供給後） | **PASS** |
| GuardedStart | **PASS**（合成登録マーカー実在） | **PASS** |
| 残高（`fugu-core.db` `player_marker.balance_cents`） | Before=Archive=Restored **125000** | Before=Archive=Restored **250000** |
| 装備（`inventory_json`） | `["sword-125000"]`（3 者一致） | `["sword-250000"]`（3 者一致） |
| 料理未決済（`cooking.db` `coins_paid`） | **450**（3 者一致） | **900**（3 者一致） |
| `plugins/FuguBags/bags.yml` SHA-256 | `60c44221569ccb740f8add90d9e3acaee8fda2e6c5ff209b76697d41148debde`（3 者一致） | `f6898ed3a0237e2318a49ada730dd5a1290b6a638889a51848778f0619dca27d`（3 者一致） |
| `world/playerdata/<uuid>.dat` SHA-256 | `518451ea818f05ba1efa6e6311c8b54fa6a9563042f924572d943a2128d1bd15`（3 者一致） | `0292f9cd475fb7462a2f3dfced6a8e3927c2ef7f3b3c79e7ba5a4eb1a0c44055`（3 者一致） |
| `FuguTrade/pending-items.yml` SHA-256 | `251f86f15c40adbcd84668df7fd5a85248393c5934f0a894d84cbd48eff5e6f9`（3 者一致） | `ea74823e5d557292eada7401fedd670a459e40d5f14da10201c673628432de6d`（3 者一致） |
| `cooking-durability-journal.jsonl` SHA-256 | `a4043268aa58f2bd35f0c5fb782cdaa6516d1f504b9fead57e6e0ba4a69fd4d8`（3 者一致） | `69ea56630d7f37e9ab4c151281fc3f368f9e731cbe0990af585b9ca2c1924b44`（3 者一致） |
| `world/level.dat` SHA-256 | `147b276724f81f83995b62e4c2d633c1c85c36dcdcea8e1560c7707bbb065896`（3 者一致） | `d9713e588ec271654e0d6cf774e739abc42c1c1838c155f457542e920682b7a0`（3 者一致） |

### 保守・監査実測（同じ訓練内）

- **WAL 点検（`-Action checkpoint -DbRelPath map-gateway/sessions.db -RunId g3-slot3-wal0`）**: `ok=true / code=CHECKPOINT_OK / journalMode=wal / busy=0 / log=0 / checkpointed=0 / PASSIVE / truncateAllowed=false`。合成 DB は初期化時に `PRAGMA wal_checkpoint(TRUNCATE)` 済みの**空 WAL**であり、非空 WAL・不完全/負値の 3 列検証は `test-b221f-maintenance.mjs` 側で検証。
- **`rotate-cold` 監査（`ColdKeepNewest=1`, `MinFreeBytes=1048576`, 実空き 5,749,411,840 bytes, `-Apply` なし）**: `mode=audit / apply=false / deletedCaptureIds=[]`。`capture-…da78f93f`（epoch 2）は `KEEP_NEWEST / NEWEST_AWAITING_CONFIRMATION / LAST_HEALTHY` で保護、`capture-…49d72bd2`（epoch 1）は後継 Run2 の `kind=restore, fullRestoreVerified=true` 台帳（同一 instance・runId `g3-slot3-r2`・manifest SHA/epoch 束縛）により `successorVerified=true`（`deletable=true`）だが監査のみで削除 0。
- **`clean-temp` 監査（`-RunId g3-slot3-clean-audit`, `-Apply` なし）**: `ok=true / mode=audit / apply=false / enumerateOnly=true (AUDIT_MODE) / worktreeListOk=true / activeWorktreeCount=18 / cimOk=true / entryCount=44 / deletedNames=[]`。実 `Temp\fugu-build` への削除なし。
- **最終 `Inspect-FuguInfraState`**: `MANAGED` / `manifestCorrupt=false` / `ledgerCorrupt=false` / `manifestCount=2` / `ledgerCount=4`。
- **登録ドライラン**: `register-user-tasks.ps1 -Target <slot-3> -DryRun` exit 0（`ONLOGON`/`LIMITED` とサインイン前注意を出力、実 OS タスク作成なし）。

---

## 3. 不変条件・境界・制約

- **不変条件**: epoch 単調増加（1→2→3）、Before=Archive=Restored の 3 者完全一致（上表全項目）、`VerifyOnly` は `restoreEvidence=false` で削除判断に不使用・連続 2 回 PASS・capture ツリー不変、削除 0、cleanup 後に `slot3Restored=true` / `leaseReleased=true` を確認して `overall=PASS` を確定。
- **境界**: 合成データのみで本番・本番プレイヤーデータ・`slot-1`・実 OS タスク登録・FW・実トンネル/playit・実外部通知・実クライアント適用・実 Paper 起動には接触なし。GuardedStart は合成 node 短命プロセスによるラッパ検証であり実 Paper 稼働ログではない。訓練用 TEMP backup root は終了時に削除し、本ログのメタデータ・非秘密 manifest/sidecar/ledger コピーのみ保存した（元 capture 実体は残存しない）。
- **未検証**: 実運用規模の非空 WAL 回転、実 Paper サービス下での Watchdog 常駐運転、実クライアントでのパック適用（別 Wave）、本番移転（G4 別承認）。
