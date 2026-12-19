# B-302 検証記録（実装・単体テスト・独立パトロール・隔離検証）

- 記録日: 2026-12-20（JST）
- ブランチ: `feat/b302-minion-overhaul` / worktree `wt-b302-minion-overhaul`
- レーンID: `ses_d700898dcffe3XdyhsvHUArn4E`
- 承認範囲: [2026-12-20-B-302-approvals.md](2026-12-20-B-302-approvals.md) の「実装着手」「隔離検証（slot-2/3）」のみ。
  **未承認（別承認）**: A/B/F・新規 UI の有効化、実クライアント検証、本番配備、`pins.json`、設定の本番適用、統合、CLOSED、STATUS/NEXT-CONTEXT 更新。
- 成果物の状態: A/B/F・新規 UI は全て**既定 OFF**のまま。本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・`ai-worker/`・人 OP 名・他レーンには未接触。

## 1. 候補コミットと対象モジュール

- 実装・修正の最終コードコミット: `d3e5d6b9`（L1 再々パトロール修正）。L0 `2ac6399c` / L2 `8540251a` / L3 docs・stage `14bd7b84`・`621a8cce` を含む。
- 単体テスト実施時 HEAD: `423c2e4148664b3bf3f0859636f8b6dfa5049b49`（モジュールコードは `d3e5d6b9` と同一。差分は docs のみ）。
- 隔離検証時の HEAD: `7eac9eeb`（差分は L4 シナリオと docs のみ。モジュールコードは `d3e5d6b9` と同一）。
- 対象モジュール: `fugu-core-api` / `fugu-core-paper` / `fugu-core-plugin` / `fugu-minion-bridge` / `fugu-life` / `fugu-command-hub` / `fugu-companion-fabric`（`src/clientBot` 検証シナリオ）/ `distribution` / `docs`。

## 2. 単体テスト（最終 `--rerun-tasks`・並行実行なし）

- コマンド: `gradlew.bat :fugu-core-api:test :fugu-core-paper:test :fugu-core-plugin:test :fugu-minion-bridge:test :fugu-life:test :fugu-command-hub:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon`
- 結果: **BUILD SUCCESSFUL（1m 40s / 51 tasks executed）**。JUnit XML 実測 1710 件・PASS 1708・**失敗 0・エラー 0**・skip 2。
- 証跡: [2026-12-20-B-302-unit-tests.txt](2026-12-20-B-302-unit-tests.txt)（候補 SHA・環境・モジュール別サマリ・スキップ・ケース別全件）、[2026-12-20-B-302-unit-tests-final.log](2026-12-20-B-302-unit-tests-final.log)
- 環境: Windows 10.0.26200 / PowerShell 5.1.26100.8875 / OpenJDK 25.0.4 LTS / Gradle 9.5.1

| モジュール | suites | tests | passed | failures | errors | skipped |
|---|---|---|---|---|---|---|
| fugu-core-api | 44 | 339 | 339 | 0 | 0 | 0 |
| fugu-core-paper | 31 | 201 | 201 | 0 | 0 | 0 |
| fugu-core-plugin | 62 | 386 | 385 | 0 | 0 | 1 |
| fugu-minion-bridge | 26 | 179 | 179 | 0 | 0 | 0 |
| fugu-life | 61 | 520 | 519 | 0 | 0 | 1 |
| fugu-command-hub | 14 | 85 | 85 | 0 | 0 | 0 |
| **合計** | **238** | **1710** | **1708** | **0** | **0** | **2** |

- スキップ 2 件（未実行・PASS に含めない。いずれも既存の環境依存で B-302 未変更モジュール）:
  - `fugu-core-plugin :: dev.fugu.paper.claim.PlayerdataPathsTest#liveWorldFolderUsesModernLayoutWhenPresent()`
  - `fugu-life :: dev.fugu.life.mastery.LifeBossProcessedItemsTest#verificationFactoryItemsClassifyConsistentlyWhenServerAvailable()`
- 前回までのテストログ（`...-unit-tests-rerun.log` / `...-rerun2.log`）は修正途中の履歴。最終証跡は上記。

## 3. 独立パトロール（Read-Only・新規セッション・4 体混成）

| 回 | A (L0 Core) | B (L2/XP) | C (A/基盤/設定) | D (横断 B/D/L3/L4) |
|---|---|---|---|---|
| 初回 | NO-GO P1=1 | NO-GO P1=2 | NO-GO P0=2/P1=9 | NO-GO P1=2 |
| 再 (rerun) | **GO 可** P1=0 | NO-GO P1=2 | NO-GO P1=4 | **GO 可** P1=0 |
| 再々 (rerun2) | （変更なし） | **GO 可** P1=0 | **GO 可** P1=0 | **GO 可** P1=0 |

- 最終判定: **4 体すべて GO 可（P0=0 / P1=0）**。
- 記録: [A-rerun](2026-12-20-B-302-impl-patrol-A-rerun.md) / [B-rerun2](2026-12-20-B-302-impl-patrol-B-rerun2.md) / [C-rerun2](2026-12-20-B-302-impl-patrol-C-rerun2.md) / [D-rerun2](2026-12-20-B-302-impl-patrol-D-rerun2.md)（初回・途中結果は同ディレクトリの各 patrol 記録）。
- 主な解消事項: Companion 互換判定の期待版照合・`executeRewardGuarded`＋`restoreLedgerBaseline` 内 TX 照合・lookup 例外封じ込め・PRE_GRANT 拒否後も一般郵便継続／FailClosedEconomy の初期化前常時登録＋耐久監査・STOP_UNRESOLVED 課金証明分岐・reload ゲート・不変項目証跡／owner 全個体 BASELINE・NO_GRANT 孤児の実在＋高水位検証・受領前復元ゲート／受領証明の operationId・payloadSha・itemSha・proofStage 厳密照合・Core/Life/Ax 正本間復元世代照合。
- L4 シナリオ修正 `7eac9eeb`（`ctx.log.waitFor` は `match[0]` のみ返すため行全体 regex へ）は隔離実行で判明した不具合の修正。専用の独立確認（Savant・Read-Only）は **GO 可（P0=0 / P1=0、P3 はコメント是正・証跡添付で対応）** — [D-followup](2026-12-20-B-302-impl-patrol-D-followup.md)。

## 4. 隔離検証（slot-2・合成環境・承認範囲内）

環境: `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`、Paper 26.2-87、port 1124 / RCON 25576）。`slot-1`・本番・`pins.json` は不接触。

### 4.1 事前バックアップと復元

- 事前スナップショット: `%LOCALAPPDATA%\fugu-verify\b302-backups\slot-2-20261220-081852`（`plugins/`・`config/`・ルート設定 5 ファイル、**426 ファイル**）
- 事前ツリー SHA-256: `2ac4d4c40271987da28a5e244f1cc98f89de26d01a633eb649bf034a49aa8ac5`
- 復元後ツリー SHA-256: `2ac4d4c40271987da28a5e244f1cc98f89de26d01a633eb649bf034a49aa8ac5`（**一致**）。移行が作成した `slot-2\fugu-backups` も削除。
- 検証終了後の coord 状態: `slot-2`/`slot-3` ともリース・予約なし（leases=0 / reservations=0）。

### 4.2 配備（`-Stage` 不成立と個別配備）

- `live-test.ps1 -Stage` を実行 → stage preflight が **`FAIL LOCAL_HASH fugu-core-plugin: expected b0d4b293… got 9b799316…`** で中止。**target untouched**、coord リースは解放済み（[live-test-b302-stage-attempt.log](2026-12-20-B-302-evidence/live-test-b302-stage-attempt.log)）。
  - 原因: `distribution/manifests/platform-s0-s3.json` の `fugu-core-plugin` 期待ハッシュが B-279 時点の FuguCore ビルド由来。B-302 は L0 で Core を変更するため再ビルドでハッシュが変わる（B-295 でも未変更モジュールで同種の main 側ドリフトを観測済み）。manifest 更新は統合・本番配備側（別承認）の作業。
- 代替として B-302 変更 4 モジュールを個別配備し、stage S5-4 と同一手順で AxMinions 移行を適用（対象は隔離 slot-2 のみ）:
  - `plugins/FuguCore.jar` 18,531,697 B `9b7993168c6b9c0e3de204035e94bb16860cde17770740ad10cd111b9de1f66a`
  - `plugins/FuguMinionBridge.jar` 307,852 B `71acc9393ea77808c0cd7b9607143fbfad50f899c308f10fa001ee0ff677eaf0`
  - `plugins/FuguCommandHub.jar` 177,985 B `b565280ca6fd40896417361ce31cad4f3340a33c2ac6bebe74b7213c3e635057`
  - `plugins/FuguLife.jar` 712,826 B `c2313ff25dfd06db7d5b414fc86a1ece6bf6222e26f9b02b512d0381bcb558e4`
- AxMinions 移行スクリプト（`apply-axminions-minion-config.ps1 -Target slot-2`）:
  - 初回は **`REFUSAL: B302_UNEXPECTED_STATE B302-MESSAGES-JA messages.yml … sha-is-custom (no files written)`** で fail-closed 停止。slot-2 の既存 `messages.yml` は独自版で、原本 SHA とも日本語シード SHA とも一致しないため。**書込みなし**を確認。
  - 隔離検証のため独自 `messages.yml` を退避（備考: 退避コピーはバックアップ側に保持）し、欠落状態から再実行 → **generation 1 で適用成功**（7 職 yml・`config.yml`・`messages.yml`）。2 回目は **`already applied (all cases new-state); no files changed`（冪等）**。
  - 適用後 SHA: `AxMinions/config.yml` 4,303 B `ea1adf42bdd99973292d2850312ad16eac244836170c7e2593799163d58db3ee` / `AxMinions/messages.yml` 3,747 B `c5a12fad0ae46e031173b1eea7837e2f5ba78b141342f7016402895b8352e925`
  - 4 回のサーバー起動後も両ファイルの SHA は不変（V-04 の再起動不変性を確認）。`seller.yml` は AxMinions により再展開されるが FuguJobsBridge の deny が有効（後述 seller 拒否 PASS）。
  - コマンド出力・SHA の記録: [slot2-axminions-migration-notes.txt](2026-12-20-B-302-evidence/slot2-axminions-migration-notes.txt)、事前 426 ファイル SHA 一覧: [slot2-prebackup-manifest.sha256.txt](2026-12-20-B-302-evidence/slot2-prebackup-manifest.sha256.txt)。
- `plugins/FuguMinionBridge/config.yml` は既存スロット値 `interval-minutes: 10` のまま自動書換わらないことを確認。計画 §3-E に従い隔離テスト時のみ `5` へ更新（`276e6b3d…` → `00af2b4e…`）。テスト後にスナップショットから復元。
- 移行自己テスト（実装時）: `test-axminions-migration.ps1` **30 件 PASS** — [2026-12-20-B-302-migration-selftest.txt](2026-12-20-B-302-migration-selftest.txt)。

### 4.3 ライブテスト結果（2-Bot・Mineflayer・`-NoShots`）

| # | シナリオ | 開始(JST) | 結果 | steps | errors (既知のみ) | fuguVia | configByteMatch | lease |
|---|---|---|---|---|---|---|---|---|
| 0 | b302-minion-overhaul（初回・不成立） | 08:30:08 | FAIL | 1 | — | — | true | `lease-b70fc9640ecd` 解放済 |
| 1 | **b302-minion-overhaul** | 08:31:38 | **PASS** | 7 | 1 | 0 | true | `lease-dada5b295935` |
| 2 | **b302-minion-overhaul** | 08:33:04 | **PASS** | 7 | 1 | 0 | true | `lease-ba9a95b8dc53` |
| 3 | **minion-autosell**（既存回帰） | 08:34:30 | **PASS** | 6 | 1 | 0 | true | `lease-49dc50f41082` |
| 4 | **minion-autosell**（既存回帰） | 08:35:31 | **PASS** | 6 | 1 | 0 | true | `lease-fd2c1584a2e2` |

- 初回不成立の原因: L4 シナリオが `ctx.log.waitFor` の戻り値（マッチ部分のみ）を全文と誤認して `intervalMinutes` を取得できず（`got: FuguMinionBridge enabled`）。シナリオを `7eac9eeb` で修正し、構成を `interval-minutes: 5` に更新後に再実行して 2 回連続 PASS。
- 各 PASS の errors=1 は verify 専用の既知ログ `[FuguProposalBridge] FuguProposalBridge is using the DEVELOPMENT shared secret` のみ（`fuguOrViaErrorCount=0`）。
- b302 シナリオの確認項目（全 PASS）: `FuguMinionBridge enabled intervalMinutes=5 capCoins=0`、plugins 一覧、`/minionsell status` 既定オフ、`on`→`off` 切替、`/axminions give fugubot1 seller 1` 拒否（`disabled`）、`minionsell run` で売却なし、未知サブコマンドで旧使い方 `[on|off|status|run]` 維持・オフ継続。
- サーバーログ（最終起動）: `FuguMinionBridge enabled intervalMinutes=5 capCoins=0` → `AxMinions money schedule verified`、`FuguLife` 有効化。失敗・例外なし（既知 1 件を除く）。
- 起動後生成物: `plugins/FuguMinionBridge/restore-generation.json`（`generationId`・`axBackupGenerationId`・`format=b302-restore-generation-v1`）、`generation-pins.json`（seq 4・prevHash/thisHash/payloadHash・Core gen 1/minOps 377/checkpoint・Life seq 0/watermark/parents 0）を証跡へスナップショット保存。既定 OFF のため新規発行・消費・XP 付与は未実行。
- 証跡（[2026-12-20-B-302-evidence/](2026-12-20-B-302-evidence/)）:
  - `b302-minion-overhaul-run1.json` / `run2.json`、`minion-autosell-run1.json` / `run2.json`
  - `live-test-b302-run1.log` / `run2.log`、`live-test-minion-autosell-run1.log` / `run2.log`
  - `live-test-b302-run1-attempt1.log`（初回不成立）、`live-test-b302-stage-attempt.log`
  - `slot2-lastboot-relevant-log.txt`、`slot2-postrun-generation-pins.json`、`slot2-postrun-restore-generation.json`

### 4.4 coord 予約・リース

- 予約: `res-1013fef25625`（slot-2・45 分）→ `res-ff46bbf26d8f`（slot-2・60 分）。各 live-test は `-Target slot-2 -Owner ses_d700898dcffe3XdyhsvHUArn4E` でリース取得・終了時解放。
- 最終状態: slot-2/slot-3 ともリース・予約なし。`slot-1` 未使用。

## 5. 未実施・未検証（別承認または実クライアント環境が必要）

以下は本記録では「検証済み」としない（単体テストの範囲は §2 のとおり PASS）:

- **実クライアント検証（V-14）**: Companion `/menu` パネル表示・受取・育成・トークン・権限・非対応案内、スクリーンショット、Visual QA — **未実施（別承認）**。`fugu-companion-fabric:compileClientBotJava` は PASS。
- **V-02（ネイティブ停止の実決定点到達）**: 実クライアントからのネイティブ GUI クリック・reload・再起動×2・money=0 改変下での残高/統計/レベル不変の実測と `fail-closed-economy-audit.jsonl` の実決定点到達記録 — **未実施（実クライアント・別承認）**。単体・ログ上の `AxMinions money schedule verified` とフェイルクローズ登録は確認。
- **V-05（アップグレード徴収〜適用の隔離実機）**: 配置ミニオン・実課金・DB 読戻し・停止競合。**未実施**（単体テスト群のみ PASS）。
- **V-01/V-03/V-06/V-07/V-08/V-09/V-10/V-11/V-15 の隔離実機**: 配置ミニオン・チェストリンク・Life DB フィクスチャ・固定時計・部分復元基盤を要する実機ケースは**未実施**（該当する契約・境界・否定ケースは単体テストで PASS）。復元世代ピンの生成と起動時整合ファイルは §4.3 で確認。
- **V-13（5 分バッチ実配置〜リンク〜入金・XP 増分）**: 2-Bot シナリオはリンク操作（スニーククリック）と配置ミニオンを扱わないため**未実施**。既定 5 分・`intervalMinutes=5` ログ・既存 `minion-autosell` 回帰 2 回連続 PASS を確認。
- **有効化（A/B/F・新規 UI）**: フラグ 4 種は既定 false のまま。有効化は別承認。
- **本番配備・manifest 更新・統合・CLOSED・STATUS/NEXT-CONTEXT 更新**: 別承認。`platform-s0-s3.json` の `fugu-core-plugin` ハッシュは統合後の FuguCore 再ビルドに合わせて更新が必要（§4.2）。

## 6. 残課題（P2/P3・非ブロッキング・記録）

- **P2（パトロール C）**: `closeGateAndAwait` は main スレッドで無制限ロック待ちするため、apply 飛行中（JDBC 10s＋fsync）の `/axminions reload` で main が最長 ~10s 停止し得る（デッドロックなし・apply 側は non-blocking enqueue）。V-05 実測時に所要時間を証跡化する。
- **P2（パトロール B）**: XP 予約の `releaseReservation` は内部メソッド（`tryReleaseLifeXpReservation` → `releaseReservationAsync`、既存 executor・タイムアウト照会）まで実装したが、プレイヤー/コンソールからの呼出し配線はなく、`MINION-OPERATIONS.md` に「新規コマンドなし・配線なし」と明記した。HELD 滞留は凍結継続で fail-closed（自動解除なし）。
- **P2（パトロール B）**: GRANT 孤児解決には NO_GRANT 側にある `headSeq >= anchorHead` の高水位ガードがない（状態証明＋同一 operationId 冪等・runEpoch 再 BASELINE で過剰付与には至らない）。
- **P3（パトロール D）**: `milestone-deliver:<rewardKey>` の PENDING 孤児に自動解決経路がない（確定失敗・保存後クラッシュ時、fail-closed で権利保持）。
- **P3（パトロール D）**: 契約追補 §3.7 の `life-xp/*.json`・`life-xp-state.txt` 表記は実装（単一 `life-xp-journal.jsonl`）と不整合。L3 docs・`INFRASTRUCTURE-MASTER-PLAN.md` は実装名で記載済み。
- **P3（パトロール D/C）**: `fail-closed-economy-audit.jsonl.1`（1MB ローテーション生成物）が stage managed patterns 外。監査ログのみで権限・課金判断に影響なし。
- **P3（パトロール A）**: Companion 互換期待版集合 `{"1","0.1.6-S9"}` がハードコード。Companion mod 版更新時（例: 並行 B-277 系の `0.1.7-S9` 統合時）に同期更新が必要。
- **P3（パトロール C/B 他）**: `EarlyEconomyGuardTest` の順序テストは模擬 boolean、クラッシュ証跡テストの自己参照、コンソール `/axminions reload` 非検知（watchdog 補助）、NO_GRANT 孤児の digest 再計算未実施、`receiptMatches` の各項目不一致専用テスト不足、`anchorPending` 先行化によるジャーナル失敗時 PENDING 孤児（次回同一 op 再試行可）等。詳細は各 patrol 記録参照。
- **実装上の発見（隔離検証時）**: 既存スロットの AxMinions `messages.yml` が独自版の場合、移行スクリプトは `B302_UNEXPECTED_STATE` で無変更中止する（フェイルクローズどおり）。本番・他スロットで適用する際は事前に `messages.yml` の状態確認と運用判断が必要。
- **実装上の発見（隔離検証時）**: 既存 `FuguMinionBridge/config.yml` は `interval-minutes` が旧値のまま（自動書換なし）。検証時は 5 へ更新し復元した。本番反映時は手動差分適用（別承認）。

## 7. 判定

- 実装・単体テスト（1710 件・失敗 0）・独立パトロール 4 体（P0=0 / P1=0）・隔離回帰ライブ（`b302-minion-overhaul` 2 回連続 PASS、`minion-autosell` 2 回連続 PASS）・slot-2 復元一致まで完了。
- **B-302 の隔離検証範囲は完了**。ただし A/B/F・新規 UI の有効化、実クライアント検証、本番配備、統合、CLOSED は §5 の未実施項目と別承認のため、計画書は CLOSED としない。
