# B-234b（Wave 2A）ゲート 3 実機検証報告書

- **検証日時**: 2026-12-18 23:12〜23:32 JST（実行時間 1,181.87 秒）
- **対象計画**: [B-234b-FUGU-TV-PAPER-PLUGIN.md](../batches/B-234b-FUGU-TV-PAPER-PLUGIN.md) v11 / ハーネス契約 [B-234b-GATE2-HARNESS.md](../batches/B-234b-GATE2-HARNESS.md) / 設計 [2026-12-13-B-234b-design.md](2026-12-13-B-234b-design.md)
- **ブランチ / Worktree**: `feat/b234b-fugu-tv-paper` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b234b-fugu-tv-paper`
- **実行時 clean HEAD**: `f78d20ca7c623d78636aba6cc729d56e9845b67c`（親 `5efffdcb` の取消コミット。ツリー内容は承認③の方式 A 実装 `3a9d5b69` と同一）
- **実行時マニフェスト**: `build/fugu-tv-artifacts.json` SHA-256 `7da74bd1e8c8cbb849bd707397a782ac2b994ed0fbda5445ee546f6309b79e67`（`finalCleanHeadSha=f78d20ca…`、`gitWorktreeDirty=false`）
- **実行 ID**: `outerRunId=b234b-g3-20261218f` / 方式 **A（隔離合格モード）** / シード: `%LOCALAPPDATA%\fugu-tv-verify-seed-v2`
- **退避先**: `C:\fugu-tv-verify-archive\b234b-g3-20261218f`（84 ファイル、実行ルート退避対象 84/84 と SHA-256 完全一致）

## 1. 実行環境・成果物の固定

| 対象 | SHA-256 / 値 |
|---|---|
| 実行時 clean HEAD | `f78d20ca7c623d78636aba6cc729d56e9845b67c` |
| `build/fugu-tv-artifacts.json`（実行時） | `7da74bd1e8c8cbb849bd707397a782ac2b994ed0fbda5445ee546f6309b79e67` |
| `FuguCore-0.1.0-S3.jar`（17,758,678 B） | `43c1f458199363341bb44a7d0c891f983909b438de6643a463c7d09397793735` |
| `FuguVillagerBridge-0.1.0-VILLAGER.jar`（389,977 B） | `5e6213ff7861fc79d017a8d890f42e75932251bf2dd792377c1e6c7ce28aa16e` |
| `FuguTv-0.1.0-TV.jar`（549,764 B） | `2e6abcc3e846424b3613ecfcd69b55a9bb01e9bfb995aa71db0bbe684a2c53b1` |
| `FuguTv-0.1.0-TV-verify.jar`（599,972 B） | `a764b5776e54fda370616e028aa8d17e6dc07a31bc0224b6c35858e76dc2977d` |
| `distribution/scripts/stage-tv-verify.ps1`（524,215 B） | `3c0117197a2341066cf95916c01738cb225a1938e89ca968ccbeb18aba5ea357` |
| `distribution/live-test/scenarios/b234b-fugu-tv.mjs`（278,251 B） | `c73d89fafa784e9450543dfe7833be7a8c188253d4e5732dc2d1bdb21cab1d17` |
| `distribution/live-test/overlays/b234b-tv-verify-purchase.yml`（642 B） | `c2142005b94ce1af234682651f0fb0eecd2b9514ba11b59f3f1399c0ae2d47ca` |
| シード v2 `seed-manifest.json`（106 ファイル） | `21e807662514b68e5c1dd20bfc002e7b04b5b613a447f2880c85fffa75ab3373` |
| 実パス FW 事前プローブ結果 | `73d9f5239ca466f9a7ac9c19613ac1cc06573d681e7139f9af847bfb7dd9d59c` |

- 単体テスト（同 HEAD 再ビルド時、`--rerun-tasks --no-daemon`）: `:fugu-core-plugin:test` 133（skip 1）・`:fugu-tv-core:test` 138・`:fugu-tv:test`＋`:check` 184、**計 455 件 失敗 0**。同 HEAD から 4 JAR を再ビルドし、上記ハッシュが既存記録と完全一致（決定論的再現）したうえでマニフェストを再確定した。
- シード v2 は `paper.jar`（SHA-256 `3ab7536642d04c504a06fe43174b8a94f8c5f25d5847d4672212413f6e54b906`）に加え、Paperclip 初回起動用の `cache/mojang_26.2.jar`（`cdacdfb25898de5e4b4b0e5ddcc2722f77067e46605709c2d886c000ebb63ec5`）・`libraries/`・`versions/26.2/paper-26.2.jar`（`dcafc28119731b27083c595e4399ceb190d9b15818fc32be170e83319c7b86fe`）を原状マニフェスト付きで事前配置したもの。起動時ネットワーク取得なしで Paper を起動するための検証用準備物であり、本番・共有物への変更ではない。

## 2. 5 起動通し結果（同一 `outerRunId`）

**判定: PASS（`[stage-tv-verify -Run] PASS`、exit 0）**。総実行時間 **1,181.87 秒 / 上限 2,400 秒**（`withinBudget=true`）。

| # | 起動 | 結果 | 所要秒 | 起動上限 | 方式 A 隔離判定 | participantSockets |
|---|---|---|---:|---|---|---|
| ① | `general-off` | PASS | 37.149 | 295 秒枠内 | `VERIFIED_PASS`（errors 0） | 4（全て `127.0.0.1`、非ループバック 0） |
| ② | `general-on` | PASS | 34.775 | 295 秒枠内 | `VERIFIED_PASS`（errors 0） | 4（同上） |
| ③ | `verify-run1/main` | PASS | 462.358 | 660 秒枠内 | `VERIFIED_PASS`（errors 0） | 6（同上） |
| ④ | `verify-run1/restart-check` | PASS | 149.632 | 315 秒枠内 | `VERIFIED_PASS`（errors 0） | 6（同上） |
| ⑤ | `verify-run2/main` | PASS | 463.330 | 660 秒枠内 | `VERIFIED_PASS`（errors 0） | 7（同上） |

- ③+④ の run1 共有時間 **611.99 秒 <= 1,020 秒**、⑤ run2 **463.33 秒 <= 720 秒**、合計 **1,181.87 秒 <= 2,400 秒**。
- 全 5 起動で `scenario-result` は `pass=true` / `failures=[]` / `cleanup.unclosedSocketSessionIds=[]`、receipt は `exitCode=0` / `forcedKill=false` / `nodeExitCode=0` / `shutdownWinner=CLEAN_DRAIN` / `cleanPrepare=true` / `unresolvedCoreCallsRemaining=0` / `tcp1126Closed=true` / `tcp25578Closed=true` / `tvDbWalAbsent=true` / `tvDbShmAbsent=true` / `tvDbJournalAbsent=true` / `viaJarsRemoved=true` / `fuguViaErrors=0` / 原状復元一致 (`serverConfigRestoredMatch` / `opsJsonRestoredMatch` / `configRestoredSha256Match` / `companionRequiredRestoredSha256Match` = true) / `firewallRestoredOrNotApplied=true` / `outboundIsolationVerdict=VERIFIED_PASS` / `cleanProcessExit=true`。
- ルート `isolation-verdict.json`: `verdict=VERIFIED_PASS`, `isolationMode=A`, `allLaunchesFourPointPass=true`, `outboundIsolationVerdict=VERIFIED_PASS`, `limitedObservation=false`, `firewallRestoredOrNotApplied=true`, `firewallRuleCountAfterRemoval=0`, `elapsedSec=1181.896`。所有権証跡: `completed=true`, `archiveReadbackVerified=true`。

### 2.1 一般環境（①・②）

- 両起動とも `/tv admin status` で 7 機能実効 OFF・`FuguCore` 報酬 8 キー `false`・`dbMode=rw_normal` を確認。`fugubot1` 実参加で `/tv verify ...` が未実装（`tv verify: unavailable in this JAR`）かつ無課金、非 OP 実ボットの `/tv admin status`・`/tv admin prepare-shutdown` 拒否を確認（5 ステップ全て PASS）。

### 2.2 隔離検証 2 環境（③・⑤）— 2 回連続 PASS

- 両環境とも 14 ステップ全て PASS。初期残高 0・郵便 0・未解放拒否・非 OP 拒否を確認後、コンソール限定 `/tv verify fund fugubot1 <outerRunId> <stage>` で **55,000.00 C（5,500,000 minor）** を給付。
  - 給付後残高 5,500,000 minor、`persistedCasReservations.fund=1`、`bootApiInvocations.fund=1`、同一キー再提示・別キー試行ともに `rejected singleton`（追加予約・実呼出増分 0）。
- `fuguvillager unlock fugubot1 blocks` 後、3 サイズ 1 件ずつ購入・`AVAILABLE` 郵便 1→0・`/fugu claim` で在庫差分 +1、実在注文/トークン発行後の `fugubot2` 他者非開示確認、`P01`〜`P16` 全 16 区画 2 サイクル・`P16` 満杯 36/36 拒否・詰め物 33 スロット退避・最終回収、追加 5,000 C 購入・受取、3 台設置＋第 4 上限拒否を完了。
- 期待表（観測＝期待）: **購入 4・返却 32・発行 36・消費 35・未消費 1・設置 3・AVAILABLE 郵便 0・満杯拒否 1**。全 5 マジックの実wire観測・同期・計画再接続収束を含む `verify-wire-scenarios` も PASS。

### 2.3 再起動検査（④）

- ③終了後、同一ステージで RO 起動。`protected-snapshots-manifest.json` の `t0EqT1EqT2EqT3=true`。
  - スナップショットファイル 4 本の SHA-256 は全て `a52fb535d5e5a79a28f48bacd69ccc83872318bae250ffb6036a1ddd139ad25e`。
  - 対象 `plugins/FuguTv/tv.db` エントリ SHA-256 は全て `344cc2e1b4f3e77633794fec7171ee22fc67ef11352503b92e4faa34b075a063`（実ステージ tv.db と一致、restart-check `launch-context` の T0/T1 も一致）。
- `t1-acl-assessment.json`: 現行ユーザー書込可、他ユーザー書込不可。
- `t1-writer-check.json`: `writerCandidates=[]`（保護対象パス参照の書込候補 0）。なお共有 PC 上の無関係プロセス 2 件（他セッションの Paper 風 java と node）を `unrelated-no-protected-path` として記録（Fix-G3-A 契約どおり）。

## 3. 方式 A 隔離境界の疎明と残課題

- **実行前プローブ（実パス Java）**: junction 解決後の実 `java.exe` に同一の非ループバック `RemoteAddress` Outbound Block を一時適用し、`1.1.1.1:443` への接続が **`CONNECT_FAIL SocketException: Permission denied: getsockopt`** となること、ルール削除後残存 0 を確認（結果ファイル SHA-256 は §1）。従来の「プログラム別 Block は本機で無効」という診断は junction 論理パス指定による不一致が原因であり、実パスでは有効。
- **Paper 実ログでの遮断確認**: 全 5 起動にわたり、Paper/authlib の `https://api.minecraftservices.com/publickeys` 取得試行が **`Failed to read ... due to Permission denied: getsockopt`** で拒否された。500ms 周期の TCP 観測ではこの短命な遮断試行自体は `participantSockets` に現れないが、実パス FW ルール・事前プローブ・Paper 遮断ログ・非ループバック Established 0 の組み合わせで方式 A の遮断を確認した。
- **復元確認**: 実行終了後、`FuguTvVerifyB234B-*` / 事前プローブ用ルール 0 件、Windows Firewall 全プロファイルの現在値 `Allow` を確認。
- **運用上の注意（正直な記録）**: 本方式は `java.exe` / `node.exe` / `powershell.exe` の全プロセスを対象とするプログラム単位 Block のため、実行中に他セッションの Java/Node が起動するとその外向き通信も遮断され得る。今回は開始時に他 Java/Node 0 を確認して開始したが、実行中に他セッションの無関係プロセス 2 件が観測された（保護対象パス非参照）。Gate 3 の判定契約上は合格だが、共有 PC での再実行時は他検証の非並走を保つ運用が望ましい。

## 4. 不採用になった試行（参考・証跡には使用しない）

- `…18a` / `…18b`: 方式 A の初期隔離判定失敗（Paperclip の初回ダウンロード、Bound 行、プローブ設定、シード未準備）。修正のうえ後続で解消。
- `…18c`: 5 起動は PASS したが、実行中（22:14）に別作業が未承認の `5efffdcb`（既定送信 Block 方式）をコミットし、実行中 HEAD 変更・ドキュメント不一致が発生したため不採用。`5efffdcb` は `f78d20ca` で取り消し、承認③の方式 A（プログラム実パス解決＋非ループバック Block ルール）へ復帰した。
- `…18d`: `verify-run1-main` 起動時に C: 空き容量不足（他セッションの一時ファイルで空き約 3.7MB）で失敗。ディスク確保後に再実行。
- `…18e`: 実行前マニフェスト検証で、ディスク逼迫時に別クリーンアップが一時ビルド領域の 4 JAR を削除していたため起動拒否。同一 HEAD から再ビルド（ハッシュ完全一致）し再確定。
- `…18f`（本報告）: 実行中 HEAD・マニフェスト・成果物・シードを固定して PASS。

## 5. 未検証範囲（非主張）

本検証は Wave 2A の隔離検証 JAR と専用使い捨てステージによる Gate 3 の範囲であり、次は検証していない: Wave 2B（トビ棚統合・売却保護・`/menu` 公開・一般販売・実運用返金/郵便再送・管理者無返却削除）、Wave 3〜4（Companion 必須実クライアントの 3D 描画・実 MP4 デコード・空間音声・弾幕・Fire TV UI・個人認可・実クライアント 2 人同時視聴）、隔離 6 JAR 外プラグインとの実機イベント併存、実 OP プレイヤーによるコマンド拒否、外部権限プラグインによる動的権限剥奪、稼働中 Core 内部の総入口回数・他プラグインからの書込 0・公開 API 非観測行の不変性、協調ロック外プロセスに対する物理ファイル書込排除、実機クラッシュ/通常復旧障害注入、電断耐久性、本番配備・共有スロット・共有スクリプト変更。

---

**結論**: Gate 3（同一 `outerRunId` 5 起動・方式 A・40 分予算内・証拠 A/B 全 5 起動・原状復元・T0==T1==T2==T3・検証 2 環境の 2 回連続 PASS）を **PASS** と判定する。`本作業枝 → main` の統合（Gate 4）は **承認⑤** を待って実施する。
