# B-248 Gate 3 slot-2 QUARANTINE インシデント・復旧・再発防止（2026-12-15）

## 発生事象

- 2026-12-15 11:39 JST 開始の Gate 3 実行 `runId=20261215T113915-slot-2-f1fa794b`（owner `ses-b248-gacha-ticket-pity`、`slot-2`、lease `lease-bf939c119710`）が B248-0〜B248-10 PASS 後、B248-11 リロール導線検証で FAIL（exit=1）。その後 Restore-Snapshot が失敗し status=`QUARANTINED`（exit=3）。証跡は `docs/audits/2026-12-13-B-248-verification-provenance.json` の該当 run と旧ログ `%TEMP%\fugu-b248\20261215T113915-slot-2-f1fa794b\logs\b248-run1.log`、quarantine.json に保存。
- B248-11 シナリオ失敗原因（テスト側）: `/gacha classic` は `GachaMenuGui`（ハブ）を開くのに対し `GachaReelGui` の結果画面を想定して「コモン」スロットをクリックしており、さらに `GachaReelGui` のボタン名は「再抽選」（`SLOT_REROLL=24`）なのに「リロール」で検索していた。B248-0〜10 は全て PASS（うち B248-10 は前回修正した作業台・かまど再設置検証を含む）。
- 復元失敗の根本原因: 11:41:10〜11:41:24 JST に Windows の TEMP 7日経過ファイル掃除が `%TEMP%\fugu-b248\*\snapshot` を走査し、snapshot の 1,853 ファイルのうち古い mtime の 1,555 ファイル（未更新の第三者プラグイン JAR/アセット、旧 config、旧ワールドデータ等）を実行中に外部削除。残存 298 ファイル。旧 `Restore-Snapshot` は snapshot 完全性を確認せず、先に対象 slot-2 の write-set roots（plugins / world / world_nether / world_the_end）と root files（server.properties / ops.json / whitelist.json）を削除してからコピーを始めたため、`plugins\AxMinions-1.0.20-all.jar` 欠落で中断し slot-2 が半壊した。

## 封じ込め

- 自動 quarantine 記録（`quarantine.json`）と provenance の `QUARANTINED` は保持。残存プロセス・リスナーポート（1124/25576）なし、slot-2 は `fugu-coord.ps1 status` で FREE（旧 lease は自動失効/reap、coordinator.json の leases 0 件）。

## 復旧手順（実施済み）

- 残存 snapshot 298 ファイル（plugins 180 / world 116 / ops.json / server.properties）を slot-2 へ戻し、`whitelist.json` を `[]`（2 bytes）で再作成。
- `distribution\scripts\stage-prod-26.2.ps1 -Target C:\Users\12100f\AppData\Local\fugu-verify\slot-2 -StageNext -StageS5 -StageS6F -StageS9 -StageS10 -SkipCoord -SkipBuild` を実行し、不足 JAR・既定 config（FuguCore 等）・resourcepack 等を再ステージ（exit 0）。
- 失われた旧ファイル（7日以上未更新だった第三者プラグインの一部アセット/旧ワールドチャンク/旧 FuguGacha config.yml 等）は復元不能。旧 FuguGacha config.yml（明示 `pity-threshold: 90`）は失われ、初回起動時にプラグイン同梱の新既定 config（`pity-threshold: 50`、`drop-pity` 既定、`config-schema-version` は起動時移行で 2 付与）が生成される。ワールドは残存 `level.dat` と残存リージョンから不足チャンクをシード再生成する。よって本復旧後の slot-2 状態を Gate 3 の新ベースラインとし、旧ベースラインの完全復元証明は不可（監査上明記）。

## 再発防止（コード反映済み）

- `distribution/scripts/b248-verify-session.ps1`: `SessionDir` を `%LOCALAPPDATA%\fugu-verify\b248-sessions\<runId>` へ移動（TEMP 掃除対象外）。`New-Snapshot` で snapshot コピー後 mtime 更新＋`snapshot-manifest.json` 保存。`Restore-Snapshot` に Phase A（対象未変更での全件存在＋SHA-256 事前検証）、Phase B（対象 roots/root files を `pre-restore-backup-*` へ Move 退避）、Phase C（コピー＋manifest 検証）、Phase D（失敗時は部分コピー破棄→退避物復元ロールバック、成功時は退避削除）を実装。
- `distribution/live-test/scenarios/b248-gacha-ticket-pity.mjs`: B248-11 後半を実 GUI 導線（`/gacha pull` → 「再抽選」最大15秒ポーリング → クリック → REROLL_PICK「全部を引き直す」最大5秒ポーリング → CLICK → `gacha_sessions` 最新行の version 増加/`reroll_used=1` 最大15秒ポーリング、`ORDER BY rowid DESC LIMIT 1`）へ修正。`node --check` exit 0。
- 独立差分パトロール（Read-Only）: 判定 PASS、P0=0 / P1=0 / P2=5（シナリオ P2×2 は追加修正済み、検証スクリプト P2×3 は fail-closed 側の通知/掃除運用余地として記録）。

## Gate 3 再実行・最終結果（2026-12-15 JST）

- 復旧後ベースライン（snapshot 516 files / manifest `a2bcd08a91be2d10247e09eebb890438098b1be797ad0b3e1ed413345e7b98db`）で Gate 3 を複数回再実行し、実装・検証スクリプト側の不具合を順次解消した。
  - `20261215T150941-slot-2-c2df2a11`: 09 相関の `runId` 不一致で FAIL（`FUGU_B248_RUN_ID` を Bot `botRunId()` が参照していなかった→参照追加）。
  - `20261215T153553-slot-2-c0fe5b66`: 初回 `VERIFIED_PENDING_MERGE`（Visual QA で画面 P1 を検出）。
  - `20261215T161250-slot-2-e22013ce`: 画面 P1 修正後 `VERIFIED_PENDING_MERGE`（Visual QA 残 P1=1: 狭幅 `コイン1回 ¥100` 欠け→ compact 短縮）。
  - `20261215T164026-slot-2-4418d644`: B248-9 の拾得ゾンビ討伐直後に暗室の Creeper/Witch 爆発連鎖がドロップを消失させる環境フレークで FAIL。シナリオ側で対象ゾンビ座標一致を fail-closed 確認、周辺敵対モブを非殺傷退避、pickup kill 中のみ `doMobSpawning` を一時停止・復元する安定化を実施（検証意図・アサーションは不変）。
  - **`20261215T165231-slot-2-04e017d3`: 最終 `VERIFIED_PENDING_MERGE`（exit 0）**。`deploy-stage / b248-run1 / b248-run2 / b248-restart-runB / b175-run1 / b175-run2 / auction-run1 / auction-run2` 全 exit 0、restart 前の既存 PENDING_DELIVERY 5 行が同一 hash で保持（再起動後 8 行）、09 相関 exact match、隔離シーケンス・freeze/restore 一致、`restore.manifestHashExpected == manifestHashActual` を確認。
- 最終品質ゲート:
  - 単体テスト 6 モジュール **1,446 tests PASS**（failures=0 / errors=0、`2026-12-13-B-248-unit-tests.txt`）。
  - 本番 `FuguCompanion-0.1.6-S9.jar` 汚染チェック **BOT_HITS=0 / JIJ_BOT_HITS=0**（`2026-12-13-B-248-jar-contamination.txt`）。
  - 独立コードパトロール 4 体（Muse Ember ×3 ＋ SubQ Savant ×1）**全員 PASS（P0=0 / P1=0）**。
  - 独立 Visual QA（`gemini-4-neon-high`、最新 2 連 20 枚目視）**PASS（P0=0 / P1=0 / P2=0）**（`2026-12-13-B-248-visual-qa.md`）。
- `stage-prod-26.2.ps1` が実行時に再生成する `distribution/resourcepack/*.zip` は B-248 変更対象外のためコミット対象から除外し、worktree 上は HEAD へ復元済み。

## 補足

- 着工時基線 `HEAD=a241d972f969632f58383b407791665952fa5243`。Gate 3 開始時点で `main=953980c6e6e6de3f053cd6336fa15bba016a0fc0` に進行していたため、本 Gate 3 は worktree HEAD のビルド基線で検証した。Gate 4 で最新 `main` 再照合・再ビルド・統合を実施する（未承認・未実施）。
