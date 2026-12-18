# B-234b（Wave 2A）ゲート 3 実機検証報告書

- **検証日時**: 2026-12-19 00:36〜00:56 JST（実行時間 1,175.67 秒）
- **対象計画**: [B-234b-FUGU-TV-PAPER-PLUGIN.md](../batches/B-234b-FUGU-TV-PAPER-PLUGIN.md) v11 / ハーネス契約 [B-234b-GATE2-HARNESS.md](../batches/B-234b-GATE2-HARNESS.md) / 設計 [2026-12-13-B-234b-design.md](2026-12-13-B-234b-design.md)
- **ブランチ / Worktree**: `feat/b234b-fugu-tv-paper` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b234b-fugu-tv-paper`
- **実行時 clean HEAD**: `7c1a01b71a9d71704dc095aa04671e6a36394679`（`main` `a10a0302` を `a572de5a` で取り込み、競合 2 件を解消後、`de1a6138`・`7c1a01b7` の Gate 4 整合修正を反映した最終検証 HEAD）
- **実行時マニフェスト**: `build/fugu-tv-artifacts.json` SHA-256 `e7978b20f154e617b6ef16aead631190232b24f24623faeda03f81b38399711d`（`finalCleanHeadSha=7c1a01b7…`、`gitWorktreeDirty=false`）
- **実行 ID**: `outerRunId=b234b-g3-20261218i` / 方式 **A（隔離合格モード）** / シード: `%LOCALAPPDATA%\fugu-tv-verify-seed-v2`
- **退避先**: `C:\fugu-tv-verify-archive\b234b-g3-20261218i`（84 ファイル、実行ルート退避対象 84/84 と SHA-256 完全一致）。実行前プローブは `C:\fugu-tv-verify-archive\b234b-g3-20261218i-supplement` に保全
- **承認**: 承認③（方式 A）・承認④a（5 起動実走）・承認④b（2 回の試験資金給付）・**承認⑤**（2026-12-19 受領済み。本報告書のコミット後に `本作業枝 → main` を直列統合）

## 1. 実行環境・成果物の固定

| 対象 | SHA-256 / 値 |
|---|---|
| 実行時 clean HEAD | `7c1a01b71a9d71704dc095aa04671e6a36394679` |
| `build/fugu-tv-artifacts.json`（実行時） | `e7978b20f154e617b6ef16aead631190232b24f24623faeda03f81b38399711d` |
| `FuguCore-0.1.0-S3.jar`（18,100,308 B） | `1e82757c33207733aa4f27f30e979136687fd426ef33a4c79005e582c7323bf9` |
| `FuguVillagerBridge-0.1.0-VILLAGER.jar`（525,008 B） | `a0e374cdfb8b2444564cccca86f9cf08d5305ead680659251cafa9ceea003ecd` |
| `FuguTv-0.1.0-TV.jar`（549,764 B） | `2e6abcc3e846424b3613ecfcd69b55a9bb01e9bfb995aa71db0bbe684a2c53b1` |
| `FuguTv-0.1.0-TV-verify.jar`（599,972 B） | `a764b5776e54fda370616e028aa8d17e6dc07a31bc0224b6c35858e76dc2977d` |
| `distribution/scripts/stage-tv-verify.ps1`（530,424 B） | `80584e19e77baa4e123d4822da2addffbbeebcee9663fbfa0392bdaf51fbd30a` |
| `distribution/live-test/scenarios/b234b-fugu-tv.mjs`（278,263 B） | `1e2863e225b8368469df8877acfac271024ae263c93f75ce44ab967da015c4d7` |
| `distribution/live-test/overlays/b234b-tv-verify-purchase.yml`（642 B） | `c2142005b94ce1af234682651f0fb0eecd2b9514ba11b59f3f1399c0ae2d47ca` |
| シード v2 `seed-manifest.json`（106 ファイル） | `21e807662514b68e5c1dd20bfc002e7b04b5b613a447f2880c85fffa75ab3373` |
| 実パス FW 事前プローブ結果 | `6323172a6d89499743f21c2d7cd133296479622e3fd6ef433cb782dc3f7b5f7b` |

- **main 同期（ゲート 4）**: `main` がブランチ分岐後 88 コミット先行していたため、`main`（`a10a0302`）を本作業枝へマージ（merge HEAD `a572de5a`、競合は `settings.gradle.kts` と `fugu-core-plugin/.../FuguCorePlugin.java` の 2 件のみ。前者はモジュール登録の和集合、後者は main の新ライフサイクルを保持したまま `EntitlementServiceRegistrar` 登録/解除を統合）。
- **同期後の整合修正（ハーネス・シナリオのみ）**:
  - `de1a6138`: main 側 B-238 で `/fuguvillager unlock` の reason 第 4 引数が必須化されたため、シナリオ呼出を `fuguvillager unlock fugubot1 blocks b234b-gate3` へ追従。
  - `7c1a01b7`: main 側 B-238 の claim-proof 保護（`claim-proofs.external-ledger-path` 未設定時は `/fugu claim` をフェイルクローズ）を維持しつつ、検証ステージ専用の外部台帳パス（`<runRoot>\.claim-proofs-ledger\<stage>\restore-ledger.jsonl`）を Paper JVM へ `-Dfugu.core.restore.ledger.path=...` で供給。
- **単体テスト（マージ後 HEAD ビルド、`--rerun-tasks --no-daemon`）**: `:fugu-core-plugin:test` 174（失敗 0 / skip 1）・`:fugu-tv-core:test` 138・`:fugu-tv:test`＋`:check` 184、**合計 496 件 失敗 0**。4 JAR を同一 HEAD から再ビルドして確定し、`-FinalizeManifest` PASS。
- **SelfTest（最終 HEAD）**: **105/105 PASS ×2 連続**。`node --check` / `--self-check` PASS。
- シード v2 は `paper.jar`（`3ab75366…e54b906`）に加え Paperclip オフライン起動用の `cache/mojang_26.2.jar`（`cdacdfb2…ebb63ec5`）・`libraries/`・`versions/26.2/paper-26.2.jar`（`dcafc281…97b86fe`）を原状マニフェスト付きで事前配置した検証用準備物（106 ファイル）。起動時ネットワーク取得なしで Paper を起動するため。

## 2. 5 起動通し結果（同一 `outerRunId`）

**判定: PASS（`[stage-tv-verify -Run] PASS`、exit 0）**。総実行時間 **1,175.67 秒 / 上限 2,400 秒**（`withinBudget=true`、完了 2026-12-19 00:56:04 JST）。

| # | 起動 | 結果 | 所要秒 | 起動上限 | 方式 A 隔離判定 | participantSockets |
|---|---|---|---:|---|---|---|
| ① | `general-off` | PASS | 33.454 | 295 秒枠内 | `VERIFIED_PASS`（errors 0） | 4（全て `127.0.0.1`、非ループバック 0） |
| ② | `general-on` | PASS | 37.721 | 295 秒枠内 | `VERIFIED_PASS`（errors 0） | 4（同上） |
| ③ | `verify-run1/main` | PASS | 463.119 | 660 秒枠内 | `VERIFIED_PASS`（errors 0） | 7（同上） |
| ④ | `verify-run1/restart-check` | PASS | 148.849 | 315 秒枠内 | `VERIFIED_PASS`（errors 0） | 6（同上） |
| ⑤ | `verify-run2/main` | PASS | 460.444 | 660 秒枠内 | `VERIFIED_PASS`（errors 0） | 7（同上） |

- ③+④ の run1 共有時間 **611.97 秒 <= 1,020 秒**、⑤ run2 **460.44 秒 <= 720 秒**、合計 **1,175.67 秒 <= 2,400 秒**。
- 全 5 起動で `scenario-result` は `pass=true` / `failures=[]` / `cleanup.unclosedSocketSessionIds=[]`、receipt は `exitCode=0` / `forcedKill=false` / `nodeExitCode=0` / `shutdownWinner=CLEAN_DRAIN` / `cleanPrepare=true` / `unresolvedCoreCallsRemaining=0` / `tcp1126Closed=true` / `tcp25578Closed=true` / `tvDbWalAbsent=true` / `tvDbShmAbsent=true` / `tvDbJournalAbsent=true` / `viaJarsRemoved=true` / `fuguViaErrors=0` / 原状復元一致 (`serverConfigRestoredMatch` / `opsJsonRestoredMatch` / `configRestoredSha256Match` / `companionRequiredRestoredSha256Match` = true) / `firewallRestoredOrNotApplied=true` / `outboundIsolationVerdict=VERIFIED_PASS` / `cleanProcessExit=true`。
- ルート `isolation-verdict.json`: `verdict=VERIFIED_PASS`, `isolationMode=A`, `allLaunchesFourPointPass=true`, `outboundIsolationVerdict=VERIFIED_PASS`, `limitedObservation=false`, `firewallRestoredOrNotApplied=true`, `firewallRuleCountAfterRemoval=0`, `elapsedSec=1175.676`。所有権証跡: `completed=true`, `archiveReadbackVerified=true`。

### 2.1 一般環境（①・②）

- 両起動とも `/tv admin status` で 7 機能実効 OFF・`FuguCore` 報酬 8 キー `false`・`dbMode=rw_normal` を確認。`fugubot1` 実参加で `/tv verify ...` が未実装（`tv verify: unavailable in this JAR`）かつ無課金、非 OP 実ボットの `/tv admin status`・`/tv admin prepare-shutdown` 拒否を確認（5 ステップ全て PASS）。

### 2.2 隔離検証 2 環境（③・⑤）— 2 回連続 PASS

- 両環境とも 14 ステップ全て PASS。初期残高 0・郵便 0・未解放拒否・非 OP 拒否を確認後、コンソール限定 `/tv verify fund fugubot1 <outerRunId> <stage>` で **55,000.00 C（5,500,000 minor）** を給付。
  - 給付後残高 5,500,000 minor、`persistedCasReservations.fund=1`、`bootApiInvocations.fund=1`、同一キー再提示・別キー試行ともに `rejected singleton`（追加予約・実呼出増分 0）。
- `/fuguvillager unlock fugubot1 blocks <reason>`（B-238 新仕様の 4 引数）で `blocksUnlocked=true`、`unlocked=[blocks]` を確認。3 サイズ 1 件ずつ購入・`AVAILABLE` 郵便 1→0・`/fugu claim` で在庫差分 +1（B-238 外部台帳パス設定済みで claim 成功）、実在注文/トークン発行後の `fugubot2` 他者非開示確認、`P01`〜`P16` 全 16 区画 2 サイクル・`P16` 満杯 36/36 拒否・詰め物 33 スロット退避・最終回収、追加 5,000 C 購入・受取、3 台設置＋第 4 上限拒否を完了。
- 期待表（観測＝期待）: **購入 4・返却 32・発行 36・消費 35・未消費 1・設置 3・AVAILABLE 郵便 0・満杯拒否 1**。全 5 マジックの実wire観測・同期・計画再接続収束を含む `verify-wire-scenarios` も PASS。

### 2.3 再起動検査（④）

- ③終了後、同一ステージで RO 起動。`protected-snapshots-manifest.json` の `t0EqT1EqT2EqT3=true`。
  - スナップショットファイル 4 本の SHA-256 は全て `b5d033f061c7302764e0ef658925a93b1d150218864f41ea1c3e1d462acdf87a`。
  - 対象 `plugins/FuguTv/tv.db` エントリ SHA-256 は全て `652e9b6feb550d83260390c54c8e0895e942df7e522f1c792b1c29ed2d40fd87`（実ステージ tv.db と一致、restart-check `launch-context` の T0/T1 も一致）。
- `t1-acl-assessment.json`: 現行ユーザー書込可、他ユーザー書込不可。
- `t1-writer-check.json`: `writerCandidates=[]`（保護対象パス参照の書込候補 0）。共有 PC 上の無関係プロセス 15 件（Codex 補助 node、他セッションの live-test node/Paper/Gradle 等）を `unrelated-no-protected-path` として記録（Fix-G3-A 契約どおり）。

## 3. 方式 A 隔離境界の疎明と残課題

- **実行前プローブ（実パス Java）**: junction 解決後の実 `java.exe` に同一の非ループバック `RemoteAddress` Outbound Block を一時適用し、`1.1.1.1:443` への接続が **`CONNECT_FAIL SocketException: Permission denied: getsockopt`** となること、ルール削除後残存 0 を確認（結果ファイル SHA-256 は §1、supplement に保全）。従来の「プログラム別 Block は本機で無効」という診断は junction 論理パス指定による不一致が原因であり、実パスでは有効。
- **Paper 実ログでの遮断確認**: 全 5 起動にわたり、Paper/authlib の `https://api.minecraftservices.com/publickeys` 取得試行が **`Failed to read ... due to Permission denied: getsockopt`** で拒否された。500ms 周期の TCP 観測ではこの短命な遮断試行自体は `participantSockets` に現れないが、実パス FW ルール・事前プローブ・Paper 遮断ログ・非ループバック Established 0 の組み合わせで方式 A の遮断を確認した。
- **復元確認**: 実行終了後、`FuguTvVerifyB234B-*` / 事前プローブ用ルール 0 件、Windows Firewall 全プロファイルの現在値 `Allow` を確認。
- **運用上の注意（正直な記録）**: 本方式は `java.exe` / `node.exe` / `powershell.exe` の全プロセスを対象とするプログラム単位 Block のため、実行中に他セッションの Java/Node（常駐 Codex 補助 node を含む）が稼働しているとその外向き通信も遮断され得る。今回は開始時にアイドルを確認できず、実行中も他セッションの無関係プロセス 15 件が観測されたが、いずれも保護対象パス非参照で `participantSockets`・T0〜T3・書込候補には影響しなかった。Gate 3 の判定契約上は合格だが、共有 PC での再実行時は他検証の非並走を保つ運用が望ましい。

## 4. 検証履歴（不採用・参考）

- `…18a` / `…18b`: 方式 A の初期隔離判定失敗（Paperclip 初回ダウンロード、Bound 行、プローブ設定、シード未準備）。修正のうえ後続で解消。
- `…18c`: 5 起動は PASS したが、実行中（22:14）に別作業が未承認の `5efffdcb`（既定送信 Block 方式）をコミットし、実行中 HEAD 変更・ドキュメント不一致が発生したため不採用。`5efffdcb` は `f78d20ca` で取り消し、承認③の方式 A（プログラム実パス解決＋非ループバック Block ルール）へ復帰。
- `…18d`: `verify-run1-main` 起動時に C: 空き容量不足で失敗。ディスク確保後に再実行。
- `…18e`: 実行前マニフェスト検証で一時ビルド領域の 4 JAR 消失を検出し起動拒否。同一 HEAD から再ビルド（ハッシュ完全一致）し再確定。
- `…18f`: main 同期前 HEAD `f78d20ca` で PASS。承認⑤後、`main` の 88 コミット先行を解消するため `main` を本枝へ取り込み（`a572de5a`）。FuguCore/VillagerBridge の JAR が変化したため再検証が必要となり、最終証跡には採用しない。
- `…18g`（merge HEAD `a572de5a`）: `/fuguvillager unlock` の reason 第 4 引数必須化にシナリオが未追従で失敗 → `de1a6138` で修正。
- `…18h`（HEAD `de1a6138`）: main B-238 の `claim-proofs.external-ledger-path` 未設定により `/fugu claim` が停止中で失敗 → `7c1a01b7` で検証ステージ専用外部台帳パスを JVM プロパティ供給。
- `…18i`（本報告・HEAD `7c1a01b7`）: 実行時 HEAD・マニフェスト・成果物・シードを固定して PASS。

## 5. 未検証範囲（非主張）

本検証は Wave 2A の隔離検証 JAR と専用使い捨てステージによる Gate 3 の範囲であり、次は検証していない: Wave 2B（トビ棚統合・売却保護・`/menu` 公開・一般販売・実運用返金/郵便再送・管理者無返却削除）、Wave 3〜4（Companion 必須実クライアントの 3D 描画・実 MP4 デコード・空間音声・弾幕・Fire TV UI・個人認可・実クライアント 2 人同時視聴）、隔離 6 JAR 外プラグインとの実機イベント併存、実 OP プレイヤーによるコマンド拒否、外部権限プラグインによる動的権限剥奪、稼働中 Core 内部の総入口回数・他プラグインからの書込 0・公開 API 非観測行の不変性、協調ロック外プロセスに対する物理ファイル書込排除、実機クラッシュ/通常復旧障害注入、電断耐久性、本番配備・共有スロット・共有スクリプト変更。

---

**結論**: ゲート 4 前提の `main` 同期後最終 clean HEAD `7c1a01b7` において、Gate 3（同一 `outerRunId` 5 起動・方式 A・40 分予算内・証拠 A/B 全 5 起動・原状復元・T0==T1==T2==T3・検証 2 環境の 2 回連続 PASS）を **PASS** と判定する。本報告書の追加は文書のみでコード・ハーネス・JAR を変更しない。承認⑤に基づき `本作業枝 → main` を共有協調工程（`merge` リース＋`check-main-clean`）で直列統合し、統合後再検証のうえ `CLOSED` 化する。
