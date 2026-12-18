# 2026-12-19 B-230 main 統合競合解消 独立パトロール（R5・4 体）

- 対象: マージコミット `f2fa0af1`（親1 `64c5b89d` B-230 CLOSED 版、親2 `892b0ba8` main）
- 編成: `ember-patrol` ×3 ＋ `opencode-go/subq-savant-1.4-free#max` ×1（Read-Only・新規）
- 結論: **全 4 体 PASS（P0=0 / P1=0）**。P2 は計 4 件（非阻害）。

## 競合と解消方針

- `docs/batches/B-230-RAID-HARDENING-AND-CORE-BUGFIXES.md`（add/add）: 親1の `CLOSED PASS` 更新版を採用。
- `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java`（content）: 親1比 **削除 0 行・純追加 104 行**で B-230 全変更を維持し、main の B-251 残滓機能を統合。
  - `residueService` フィールド・`bindResidueService`・`residueServiceForTest`・join 時 `deliverPendingResidueOnJoin`・`grantResidueOnExtract`（抽出確定後）・`grantResidueMvpBonusIfExtracted` を移植。
  - timeout の残滓 MVP 特典は main の `endRunTimeout` 直呼びから B-230 の `finalizeTimeoutRun(runId, shutdownContext)` 内 `!shutdownContext` 節へ移動。未精算再試行待ちでは付与されず、精算確定時に 1 回のみ、shutdown 同期精算では付与しない。
  - shutdown の `residueService.flush()` は `persistRecoveries()` 直後に無条件（既付与分の保存のみ）。B-230 の fail-closed 条件 `if (finishing != null && !timeoutUnsettled)` を維持。
- 自動マージ: `FuguRaidPlugin.java`（B-230 の保護リスナー・課金・WAL/recovery 配線と B-251 残滓 store/service/flush 配線が共存）、`RaidMvpTracker.java`、新規 `RaidResidue*` 群。競合マーカー残存 0。

## 各パトロール判定

| 観点 | 担当 | 判定 | 主な確認 |
|---|---|---|---|
| R5-1 B-230 不変条件 | `ember-patrol` | **PASS (0/0/0)** | timeout 未精算 fail-closed・shutdown 同期再試行・再試行中 quit/死亡捕捉・50% パリティ・停止時課金通知・EXIT 参照カウント・開始中止課金通知・`markApplied` 順序・保留返却ガード。親1→merge 削除 0 行。 |
| R5-2 B-251 残滓仕様 | `ember-patrol` | **PASS (0/0/1)** | 152 参照すべて保持（timeout 呼出位置のみ移動）。`!shutdownContext` 分岐・再試行中無付与・抽出確定 1 回・join 配信・flush 順序・`FuguRaidPlugin` 配線・`RaidResidueGrantTest` 19 件。P2: 統合固有分岐の直接回帰テスト不足。 |
| R5-3 スコープ・配線・テスト | `ember-patrol` | **PASS (0/0/0)** | 競合マーカー 0、計画書は CLOSED 版維持、b149/検証証跡に差分なし、B-230/B-251 配線共存、XML 63 suites / 590 tests / 0 fail/error/skip、working tree clean。 |
| R5-4 異種モデル総合 | `subq-savant-1.4-free#max` | **PASS (0/0/3)** | 親1→merge 削除 0 行、main 側 B-251 変更の欠落なし、`FuguRaidPlugin` 純追加、`--remerge-diff` で手動解消は 2 ファイルのみ、テスト 590＝571＋19。P2: main の `!player.isOnline()` レースガード差・ログ mtime と commit 順・`onDisable` flush の try/catch なし（最終ブロックのため非阻害）。 |

## 統合後単体テスト

- コマンド: `gradlew.bat :fugu-raid:test --rerun-tasks --no-daemon`
- 結果: **BUILD SUCCESSFUL / 63 suites / 590 tests / failures=0 / errors=0 / skipped=0**（B-230 571 ＋ B-251 `RaidResidueGrantTest` 19）
- ログ: [2026-12-19-B-230-unit-test-postmain-merge.log](2026-12-19-B-230-unit-test-postmain-merge.log)
