# B-302 検証記録（実装・単体テスト・独立パトロール・隔離検証・実クライアント検証・統合）

- 記録日: 2026-12-20（JST）
- ブランチ: `feat/b302-minion-overhaul` / worktree `wt-b302-minion-overhaul`
- レーンID: `ses_d700898dcffe3XdyhsvHUArn4E`
- 承認:
  - 承認1「実装着手」・承認2「隔離検証（slot-2/3）」— [2026-12-20-B-302-approvals.md](2026-12-20-B-302-approvals.md)
  - 承認3「検証＋統合・CLOSEDまで（本番配備・pins.json は含まない）」— 同ファイル
- **未承認（未実施）**: 本番配備・`26.2 - コピー`・`pins.json`・本番 DB・本番での有効化。
- 成果物の状態: 既定 OFF の 4 フラグ（`minion-overhaul.*-enabled`）は同梱 `config.yml` で false のまま。本番・`pins.json`・本番 DB・`secrets/`・`ai-worker/`・人 OP 名・他レーンの成果物には未接触（統合は main の既存変更を保持）。

## 1. 候補コミット

- 実装・修正の最終コード: `1b44e639` まで（L0 `2ac6399c` / L2 `8540251a` / L1 `886ebe6f`・`d3e5d6b9` / L3 `14bd7b84`・`621a8cce` / 実機検証で判明した `AxMinionPlatform` 修正 `9de0d4bc`・`1b44e639` / 検証シナリオ追加 `5d865044`・`7eac9eeb`・`0ec6fb8b` 等）。
- main 統合: main を feat ブランチへ merge した **`d2157980`**（競合 1 件 = `LifeActivityService.java` を双方メソッド保持で解消）。単体テスト証跡の候補 SHA は `d2157980`。
- 対象モジュール: `fugu-core-api` / `fugu-core-paper` / `fugu-core-plugin` / `fugu-minion-bridge` / `fugu-life` / `fugu-command-hub` / `fugu-companion-fabric`（`src/clientBot` 検証シナリオ）/ `distribution` / `docs`。

## 2. 単体テスト（main 統合後の最終 `--rerun-tasks`・並行実行なし）

- コマンド: `gradlew.bat :fugu-core-api:test :fugu-core-paper:test :fugu-core-plugin:test :fugu-minion-bridge:test :fugu-life:test :fugu-command-hub:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon`
- 結果: **BUILD SUCCESSFUL（1m 37s / 51 tasks executed）**。JUnit XML 実測 **1729 件・PASS 1727・失敗 0・エラー 0・skip 2**。
- 証跡: [2026-12-20-B-302-unit-tests.txt](2026-12-20-B-302-unit-tests.txt)（候補 SHA `d2157980`・環境・モジュール別・スキップ・ケース別全件）、[2026-12-20-B-302-unit-tests-merged.log](2026-12-20-B-302-unit-tests-merged.log)
- 環境: Windows 10.0.26200 / PowerShell 5.1.26100.8875 / OpenJDK 25.0.4 LTS / Gradle 9.5.1
- スキップ 2 件（未実行・PASS に含めない）:
  - `fugu-core-plugin :: dev.fugu.paper.claim.PlayerdataPathsTest#liveWorldFolderUsesModernLayoutWhenPresent()` — AGENTS 記載の既知環境依存。
  - `fugu-life :: dev.fugu.life.mastery.LifeBossProcessedItemsTest#verificationFactoryItemsClassifyConsistentlyWhenServerAvailable()` — **今回観測・未検証**（main と同一ファイルで B-302 差分なし。ライブサーバー不在時の `Assumptions.abort` による skip。対照版での同一理由確認は未実施のため PASS に含めない）。

| モジュール | suites | tests | passed | failures | errors | skipped |
|---|---|---|---|---|---|---|
| fugu-core-api | 45 | 343 | 343 | 0 | 0 | 0 |
| fugu-core-paper | 31 | 201 | 201 | 0 | 0 | 0 |
| fugu-core-plugin | 67 | 397 | 396 | 0 | 0 | 1 |
| fugu-minion-bridge | 26 | 179 | 179 | 0 | 0 | 0 |
| fugu-life | 62 | 521 | 520 | 0 | 0 | 1 |
| fugu-command-hub | 15 | 88 | 88 | 0 | 0 | 0 |
| **合計** | **246** | **1729** | **1727** | **0** | **0** | **2** |

（統合前の最終履歴: `423c2e41`/`bffb17f6` 時点で 1710 件・失敗 0。統合で main 側テスト +19 件。）

## 3. 独立パトロール（Read-Only・新規セッション・4 体混成）

| 回 | A (L0 Core) | B (L2/XP) | C (A/基盤/設定) | D (横断 B/D/L3/L4) |
|---|---|---|---|---|
| 初回 | NO-GO P1=1 | NO-GO P1=2 | NO-GO P0=2/P1=9 | NO-GO P1=2 |
| 再 (rerun) | **GO 可** P1=0 | NO-GO P1=2 | NO-GO P1=4 | **GO 可** P1=0 |
| 再々 (rerun2) | （変更なし） | **GO 可** P1=0 | **GO 可** P1=0 | **GO 可** P1=0 |
| L4 修正追補 | — | — | — | **GO 可**（`7eac9eeb` の `waitFor` 修正） |

- 記録: [A-rerun](2026-12-20-B-302-impl-patrol-A-rerun.md) / [B-rerun2](2026-12-20-B-302-impl-patrol-B-rerun2.md) / [C-rerun2](2026-12-20-B-302-impl-patrol-C-rerun2.md) / [D-rerun2](2026-12-20-B-302-impl-patrol-D-rerun2.md) / [D-followup](2026-12-20-B-302-impl-patrol-D-followup.md)。
- 上記は初期実装の合格判定。その後の変更（実機検証で判明した `AxMinionPlatform` 2 件の修正・検証シナリオ/ハーネス・main 統合の競合解消）は §3.1 の追加独立パトロールで確認。

### 3.1 実機検証・統合後の追加独立パトロール

- **コード・統合・テスト証跡担当（Ember・Read-Only）: GO 可（P0/P1/P2=0 / P3=3）**
  - Production 修正 2 件はフェイルクローズ維持・セキュリティ弱化なし（`verifyPinnedJar` は CodeSource JAR SHA ピン→JAR エントリ→定義ローダのクラスリソース一致の順序不変、JOIN は PreparedStatement の数値バインドのみで `rowMismatch`/読戻し/リカバリとも一貫）。
  - main 統合 `d2157980`: `LifeActivityService` 競合解消は双方保持で意味的に正しく、自動マージ 7 ファイルも双方の変更保持を差分で確認（対応テスト 4 本 PASS）。テスト限定追加 4 ファイル以外に想定外の production 変更なし。単体証跡 1729/1727/2skip とログ整合。
  - P3（任意）: ①`axminions_types` 行欠落時は INNER JOIN により行不在扱い（影響は安全側）②`recordAttributedActivity` CONFIRMED では `markGuideLifeStep` を呼ばない（B-287 仕様意図の確認のみ）③DB 職名の大文字混在時は不一致で隔離（安全側、実機 lumber 一致）。
- **証跡・記録担当（SubQ Savant・Read-Only）: 検証内容 GO（P0=0）。指摘は記録是正・証跡追加で反映済み**
  - P1-1 §3.1 未記入 → 本節追記で解消。P1-2 main 未統合・STATUS 未更新を完了扱いしていた → §7 を事実（feat への main 取り込み済み・main ff/STATUS 更新は次工程）に修正し、実施後に §7.1 へ追記。
  - P2: 失敗試行と修正履歴を §4.5 に明記 / skip 2 件目の区分を §2 で「今回観測・未検証」に修正 / slot 復元検証証跡（`slot3-restore-verification.txt`・`slot3-prebackup-manifest.sha256.txt`・`slot2-restore-verification.txt`）を追加。
  - 数値・SHA・件数・保護境界（人 OP 名・秘密・他プレイヤー値の混入なし）の整合を確認。

## 4. 隔離検証

### 4.1 slot-2（回帰・移行・Stage 失敗）— 2026-12-20 08:20〜08:45 JST

- 環境: `slot-2`（Paper 26.2-87、port 1124 / RCON 25576）。事前スナップショット 426 ファイル・ツリー SHA `2ac4d4c4…` → 終了時復元で同 SHA 一致、リース・予約解放済み。
- `live-test.ps1 -Stage` は main 側 manifest ドリフト **`FAIL LOCAL_HASH fugu-core-plugin: expected b0d4b293… got 9b799316…`** で **target untouched** 中止（[live-test-b302-stage-attempt.log](2026-12-20-B-302-evidence/live-test-b302-stage-attempt.log)）。代替として B-302 変更 4 モジュール JAR（FuguCore `9b799316…` / FuguMinionBridge `71acc939…` / FuguCommandHub `b565280c…` / FuguLife `c2313ff2…`）を個別配備。
- AxMinions 移行スクリプト: slot-2 の独自版 `messages.yml` により初回 `B302_UNEXPECTED_STATE … sha-is-custom (no files written)` で fail-closed 拒否 → 退避後に generation 1 適用、2 回目冪等。4 回起動後も `config.yml` `ea1adf42…`・`messages.yml` `c5a12fad…` 不変（V-04 再起動不変性）。`interval-minutes` をテスト時のみ 10→5 に更新し復元。
- 隔離ライブ（2-Bot・`-NoShots`）:

| # | シナリオ | 開始(JST) | 結果 | steps | errors(既知のみ) | fuguVia | configByteMatch | lease |
|---|---|---|---|---|---|---|---|---|
| 1 | b302-minion-overhaul | 08:31:38 | **PASS** | 7 | 1 | 0 | true | `lease-dada5b295935` |
| 2 | b302-minion-overhaul | 08:33:04 | **PASS** | 7 | 1 | 0 | true | `lease-ba9a95b8dc53` |
| 3 | minion-autosell | 08:34:30 | **PASS** | 6 | 1 | 0 | true | `lease-49dc50f41082` |
| 4 | minion-autosell | 08:35:31 | **PASS** | 6 | 1 | 0 | true | `lease-fd2c1584a2e2` |

  - errors=1 は既知の verify 専用 `[FuguProposalBridge] … DEVELOPMENT shared secret` のみ。初回不成立（L4 `waitFor` 戻り値仕様の誤認）は `7eac9eeb` で修正し 2 回連続 PASS。
  - 証跡: [2026-12-20-B-302-evidence/](2026-12-20-B-302-evidence/) の `b302-minion-overhaul-run1/2.json`・`minion-autosell-run1/2.json`・各 `.log`・`live-test-b302-run1-attempt1.log`・`slot2-*`、`docs/audits/2026-12-20-B-302-verification` 初版コミット履歴。
  - 起動後生成物: `restore-generation.json`（`generationId`/`axBackupGenerationId`）・`generation-pins.json`（coreGen 1 / coreMinOps 377 / checkpoint 等）を確認。

### 4.2 slot-3（残検証: 設定・XP・実クライアント）— 2026-12-20 09:39〜11:30 JST

- 環境: `slot-3`（Paper 26.2-87、port 1125 / RCON 25577）。予約 `res-36b246cd9453`。事前スナップショット `%LOCALAPPDATA%\fugu-verify\b302-backups\slot-3-20261220-093926`（**806 ファイル**、ツリー SHA `9f66bc9f9099037dde5ff9e170a493f813c5a517db6b568c822f3e2f8bc95750`）。
- 配備 JAR（個別）: FuguCore `9b799316…` / FuguCommandHub `b565280c…` / FuguLife `c2313ff2…` / FuguMinionBridge は修正のたびに更新（最終 `fd0db65f…`）。AxMinions 移行は slot-2 と同じく独自 `messages.yml` を退避後 generation 1 適用（冪等確認、`config.yml` `ea1adf42…`・`messages.yml` `c5a12fad…`）、`place-permissions: false`・`hooks.economy: custom` を確認。
- **復元**: 全検証終了後、snapshot から `plugins/`・`config/`・ルート設定を復元（`fugu-backups`・`fugu-restore-anchor` を除去）。**806 ファイル・ツリー SHA `9f66bc9f…` 一致**。slot-3 リースなし・予約なしを確認。

### 4.3 V-01/V-04 フィクスチャ・配置権限（非 OP 配置）

- `live-test.ps1 -Scenario b302-fixture-lumber`（非 OP の fugubot1・OP コマンド未送信）: RCON 付与の lumber ミニオンを (10030,150,10000) に設置成功（AxMinions 1.0.20 は **armor_stand エンティティ**を生成、ブロックは air）。→ **`place-permissions: false` の実機有効性を確認（V-04）**。ライブ PASS（steps=3・fuguVia=0）。証跡: [b302-fixture-lumber-run1.json](2026-12-20-B-302-evidence/b302-fixture-lumber-run1.json)。
- AxMinions DB 実測: 行 id=17 / type=lumber / level=1 / actions=0 / location_id=20 / (10030,150,10000) / owner=fugubot1。再起動後も同 id が生存し probe が読取り。後続の V-02 で reset→再設置により新 id=19 が採番され（`id` 保持・再設置で新 id）、DB 読戻しとフィールド一致を確認（**V-01**）。
- AxMinions `config.yml`/`messages.yml` の SHA は複数回の起動後も移行直後と不変（V-04 再起動不変性）。`seller` は give 拒否・ミニオン一覧から除外・選択肢 7 種に不含を確認。

### 4.4 V-06/V-13 生活職 XP 隔離ライブ

- 準備: 設置済み lumber ミニオン行（id=17）の `tool` CLOB を既存 lumber 行から複製し actions=0 にリセット。overhaul 4 フラグ有効、FuguLife 導入。
- `live-test.ps1 -Scenario b302-life-xp-live`: 原木 144 本をミニオン周囲（距離 1〜3 のリング）に配置しプローブ 2 周期を待機。**PASS**（steps=4・fuguVia=0・errors=1 は既知のみ）。
- 実測（Life DB 受理行・探索は fugubot1 UUID 限定）: `source_id=fugu_minions` / `action_key=minion_action_lumber` / `job_id=1`（HARVESTER_CHEF）/ `count=144` / `day_key=2026-12-20` / `parent_status=ACTIVE` / `JOB_XP` `reserved_gained_xp=72`・claim 成立 / `life_job_progress` `total_xp=72`。144 base アクションに対しサブ職 50% の既存 `xpBps` が 1 回適用された値（メイン +20%/サブ 50%・日次上限 500 base・collector なしは単体テストで網羅）。初回観測は BASELINE で遡及付与なし（2 回目プローブで増分のみ受理）。プローブは 5 分間隔（V-13 の XP 増分側を確認）。
- 証跡: [b302-life-xp-live-run1.json](2026-12-20-B-302-evidence/b302-life-xp-live-run1.json)・[live-test-life-xp-run1.log](2026-12-20-B-302-evidence/live-test-life-xp-run1.log)。

### 4.5 実クライアント検証（Fabric Companion・実 OpenGL・`real-client-test.ps1`）

いずれも slot-3・2-Bot ではない実 Minecraft 26.2 クライアント（`runClientBot`）。

| # | シナリオ | 実行(JST) | 結果 | スクショ | reportPass | fuguErrors | 備考 |
|---|---|---|---|---|---|---|---|
| 1 | minion-overhaul-ui（既定 OFF） | 10:02:04 | **PASS** | 2 | True | 0 | レガシー形状・偽トークン拒否 |
| 2 | minion-overhaul-ui（既定 OFF） | 10:03:51 | **PASS** | 2 | True | 0 | 2 回連続 |
| 3 | minion-overhaul-enabled-ui | 11:09:28 | **PASS** | 6 | True | 0 | 有効化 UI・選択・強化・既存クレーム状態・権限ゲート |
| 4 | minion-overhaul-enabled-ui | 11:15:05 | **PASS** | 6 | True | 0 | 2 回連続 |
| 5 | minion-overhaul-native-stop | 11:23:00 | **PASS** | 3 | True | 0 | V-02 ネイティブ GUI クリック・reload 後再クリック |
| 6 | minion-overhaul-native-stop | 11:23:56 | **PASS** | 3 | True | 0 | 2 回連続（再起動×2） |

- **既定 OFF（#1-2）**: レガシーメトリクス（買取レート含む）・単一セクション・トークン操作 0・`実行間隔 5分ごと`・偽トークンで「新規操作は現在無効です」。証跡: `real-client-default-off-run1/2`（summary/report/PNG）、`real-client-default-off-run1/2.log`・`real-client-default-off-batch.log`。
- **有効化 UI（#3-4）**: オーバーホールパネル（受取待ち/自分のミニオン/詳細・強化/マイルストーン、`Lumberjack` 行）、`sl_` 選択→`up_` 確認→`確定: 強化を実行`→「強化を受け付けました」。実際に Core 台帳で `minion-upgrade-<intentId>` が COMMITTED となり **APPLIED_VERIFIED**（apply-evidence `reflected:true`、DB Lv1→2 読戻し）。最終 PASS 2 回で HUD 残高が各 `1,000.00 ふぐコイン` 減少（台帳も既知ベースラインから計 4 回の適用で `-400,000 minor`、うち最終ペア `-200,000 minor`）。マイルストーンはクレーム操作フロー（7 種選択→Miner 選択→チャット「郵便に届いています」）を実機確認し、Core `minion-milestone-v1-<uuid>-1` COMMITTED・`minion_reward` AVAILABLE、milestone 記録 `ISSUED`（type=miner）。権限ステップは `fugu.minion.sell false`＋deop 後の `/menu` 再オープンで `minionsell` 非表示（Core Hub `HubGui.visible` の permission gating）を確認。証跡: `real-client-enabled-run1/2`、`real-client-enabled-claim-flow-attempt/`（クレーム実機スクショ 05/06）、`slot3-core-post-enabled.json`、`slot3-ledgers/`。
- **ネイティブ停止 V-02（#5-6）**: 最悪構成（AxMinions `config.yml` に `gui.items.upgrade slot:15` を再追加、`minions/miner.yml` の Lv2 `requirements.money=0`・`actions=0`、overhaul フラグ false）で、実クライアントが設置→ネイティブ 27 スロット GUI を entity interact で開き、スロット 15 の「ミニオン強化」（Lv1→Lv2、お金 0.0$、破壊ブロック 0.0）を 3 回クリック→`/axminions reload`→再クリック。毎回の失敗メッセージは日本語（「アクション数が足りないか、お金が足りないため強化できません！」）。`fail-closed-economy-audit.jsonl` に **各起動 4 件・計 8 件の `getBalance` 呼出し（すべて player=fugubot1, returned=-1.0）** = 実決定点到達。DB 行 id=19 は type=miner / level=1 / actions=0 のまま、Core 残高 79,593,084 minor 不変、Core operations 件数 241 不変。証跡: `real-client-native-stop-run1/2`、`slot3-fail-closed-economy-audit.jsonl`、`slot3-core-post-native.json`、`slot3-axdb-post-native.txt`、`slot3-pre-native-baseline.json`。
- **失敗試行と修正履歴（透明性のため記録）**: 有効化 UI は ①`real-client-enabled-attempt1-run1/2`（`real-client-enabled-attempt1-run*` として保存）: 確認ノーティスの照合空白で失敗（シナリオ修正 `a36a9c36`）→ ②実機 JAR 検証が `AxMinions JAR verification failed` で拒否（`9de0d4bc`）→ ③DB 職名 `db type mismatch`（`1b44e639`）→ ④権限拒否ビューが返らない（Core Hub の permission gating 実挙動に合わせ `0ec6fb8b` で `/menu` 再オープン非表示検証へ変更）→ ⑤最終 2 回連続 PASS（`real-client-enabled-run1/2`）。うち ①の失敗 report/スクショと ④直前のクレーム操作フロー（01〜06 PASS・`real-client-enabled-claim-flow-attempt/`）は証跡保存済み。②③の途中試行は `FAILED_PRECHECK` intent 2 件として台帳に残る（`slot3-ledgers/upgrades/`）。
- **復元検証の証跡**: ツリー SHA は「ソート済み `relpath|bytes|sha256(file)` 行を LF 連結し UTF-8 バイト列を SHA-256」方式。`slot3-restore-verification.txt`（806 行・差分 0・現物再計測一致）、`slot3-prebackup-manifest.sha256.txt`、`slot2-restore-verification.txt`・`slot2-prebackup-manifest.sha256.txt`（426 行）を保存。MANIFEST ファイル自身の SHA はツリー SHA と別（設計どおり）。
- **Visual QA（画像入力 `gemini-4-neon-high`・Read-Only）**: 既定 OFF **PASS（注記あり）** [visual-qa-default-off.md](2026-12-20-B-302-evidence/visual-qa-default-off.md) / 有効化 **PASS（注記あり）** [visual-qa-enabled.md](2026-12-20-B-302-evidence/visual-qa-enabled.md) / ネイティブ停止 **PASS（注記あり）** [visual-qa-native-stop.md](2026-12-20-B-302-evidence/visual-qa-native-stop.md)。

### 4.6 実機検証で判明した不具合と修正（証跡駆動）

1. **L4 `waitFor` 戻り値誤認**（`b302-minion-overhaul.mjs`）: `ctx.log.waitFor` は `match[0]` のみ返すため行全体 regex に修正（`7eac9eeb`）。
2. **AxMinions JAR 検証のクラスリソース取得**（`AxMinionPlatform.verifyPinnedJar`）: FuguMinionBridge 側クラスローダの `getResourceAsStream` は Paper のプラグイン分離で null を返し、正規 JAR でも `jarOk=false` → A が常に precheck 拒否。`pluginClass.getResourceAsStream("/" + PLUGIN_CLASS_RESOURCE)`（AxMinions 自身の定義ローダ）へ修正（`9de0d4bc`）。
3. **DB 職名取得**（`AxMinionPlatform.ReflectDbPort.selectByLocationId`）: `axminions_minions.type_id`（TINYINT 数値 5 等）をそのまま返しており `rowMismatch` が常に `db type mismatch`。`axminions_types` と JOIN し `t.name AS type_id` を返すよう修正（`1b44e639`）。修正後、実機で `APPLIED_VERIFIED` と台帳徴収を確認。
4. **権限検証手順（テスト側）**: OP 中は LP 明示 false でも `hasPermission` が true のため、シナリオで `set false`→`deop` 後、Core Hub は permission のないパネル要求を無応答 return する実挙動に合わせて `/menu` 再オープンで `minionsell` 非表示を確認する方式に修正（`0ec6fb8b`、harness prep で LP unset）。L4 確認ノーティスの照合空白も修正（`a36a9c36`）。
5. これらにより独立パトロール時点の 4 体 GO に加え、`AxMinionPlatform` 2 件の修正・統合競合解消を §3.1 の追加独立パトロールで再確認。

## 5. 未実施・制約（本記録で「検証済み」としないもの）

- **本番配備・`26.2 - コピー`・`pins.json`・本番 DB・本番有効化**: 別承認・未実施。`distribution/manifests/platform-s0-s3.json` の FuguCore ハッシュは main 統合後の再ビルドに合わせた更新が別途必要（`-Stage` の既知 manifest ドリフト、B-295 と同種）。
- **V-11 実ロード照合の負（誤 JAR）**: 個別配備 JAR の SHA とサーバーログのプラグイン版は確認。正規の stage パイプラインは manifest ドリフトで未実行のため、誤 JAR ロード時の A/B/F OFF の実機確認は未実施（`verifyPinnedJar` の fail-closed は単体・実機の正規 JAR 経路で確認）。
- **V-03/V-08 の `/fugu claim` 実引渡し**: 実クライアントでマイルストーン発行（Core `minion_reward` AVAILABLE・チャット通知・GUI 種別選択）と権限ゲートを確認。一般郵便の実受取実行（`/fugu claim` で該当品がインベントリに入るまで）は実クライアント自動化では未実施で、claim guard（対応 Companion・権限・PDC・二重防止）は単体テストで PASS。
- **V-14 の「非対応案内」**: 非対応 Companion/未接続時の案内表示は単体テスト（パネル provider の未検証分岐）で確認。実クライアントは常に正規 Companion 接続のため実機スクリーンショットは無し。
- **V-13 の既存自動売却 5 分バッチ実入金**: 2-Bot シナリオはチェストリンク（スニーククリック）と実配置売却を扱わないため、既存回帰 `minion-autosell` 2 回連続 PASS と単体テストで確認。XP 増分（5 分プローブ 2 周期）は §4.4 で実測。5 分間隔既定・`intervalMinutes=5` はログで確認。
- **V-10/V-15 のマルチストア巻戻しドリル**: 起動時 `restore-generation.json`/`generation-pins.json` 生成、JAR/台帳/設定の事前バックアップ→SHA 一致復元（slot-2/slot-3）、世代不一致・欠落・旧接頭辞・同件数別内容・部分復元の否定は単体テストで網羅。実機での複数正本を意図的に食い違わせる巻戻しドリルは未実施。
- **Visual QA の注記**: 有効化パネルはスクロール領域の下部セクションが初期スクリーンショットに写らないため、その内容はシナリオの Hub パネル API ビュー assert（`report.json`）で確認。クレーム通知チャットは `/menu` 全画面の背後で画像未確認（チャット API で受信 assert）。ネイティブ停止の DB/監査/残高は画像外（別 JSON 証跡）。
- **UI UX 所見（P3・将来改善候補）**: 強化確認ノーティスに金額・対象名が無く、金額行がスクロール外のため確認時に金額が見えない。パネル見出し「ミニオン自動売却」・副題末尾省略。選択済みでも「選択」ボタンが並ぶ。AxMinions ネイティブの通貨記号 `$` と HUD `¥` の混在。

## 6. 残課題（P2/P3・非ブロッキング）

- **P2（パトロール C）**: `closeGateAndAwait` は main スレッドで無制限ロック待ちするため、apply 飛行中（JDBC 10s＋fsync）の `/axminions reload` で main が最長 ~10s 停止し得る（デッドロックなし・apply 側 non-blocking enqueue）。V-02 の reload 実測は成功（短時間）。
- **P2（パトロール B）**: XP 予約の `releaseReservation` は内部メソッドまで（外部コマンド配線なし、`MINION-OPERATIONS.md` に明記）。HELD 滞留は凍結継続で fail-closed。
- **P2（パトロール B）**: GRANT 孤児解決に NO_GRANT 側にある高水位ガードがない（過剰付与には至らない）。
- **P3（パトロール D）**: `milestone-deliver:<rewardKey>` PENDING 孤児の自動解決経路なし。契約追補 §3.7 の旧ファイル名表記。ローテーション `fail-closed-economy-audit.jsonl.1` が stage managed patterns 外。
- **P3（パトロール A/C）**: Companion 互換期待版集合のハードコード（mod 版更新時に同期必要）。`EarlyEconomyGuardTest` の順序テストは模擬 boolean。コンソール `/axminions reload` は補助監視のみ。NO_GRANT 孤児の digest 再計算未実施。
- **P3（実機検証時）**: 独自 `messages.yml` を持つ既存スロットでは移行が fail-closed 中止になる運用注意。`interval-minutes` は既存 config で自動書換されない。main の `platform-s0-s3.json` FuguCore ハッシュ更新が別途必要。

## 7. 統合・完了判定

- **実施済み**: feat ブランチへ main を取り込み（`d2157980`、競合 1 件を双方保持で解消）、統合後 `--rerun-tasks` テスト **1729 件・PASS 1727・SKIP 2（未検証扱い）・失敗 0**。独立パトロール 4 体 GO（P0/P1=0）＋実機検証で判明した不具合修正・統合後の追加独立パトロール 2 体（§3.1: コード GO／証跡 GO 条件付き→指摘反映）。単体テスト・隔離検証（回帰/XP/実クライアント 2 回連続/ネイティブ停止 V-02/Visual QA）・証跡保存・slot 復元 SHA 一致を確認。計画書は本コミットで CLOSED 化。
- **次工程（本コミット後に実施し、実施後 §7.1 へ追記）**: merge lease 下で main へ fast-forward 統合し、main 上で `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` を更新、リース解放・レーン完了処理・worktree 片付け。
- **本番配備・`pins.json`・本番有効化は別承認のまま未実施**。
- §5 のとおり一部の細目（実 `/fugu claim` 引渡し・非対応案内の実画面・誤 JAR 負テスト・マルチストア巻戻し実機ドリル・自動売却の実チェスト入金）は単体/回帰/API 証跡での確認に留め、未実施を明記する。

### 7.1 main 統合・運用更新の実施記録

- main へ fast-forward 統合完了（`main` = `60b117d3`、merge lease `lease-242c1f40f312` 下で `check-main-clean` clean=true を確認して実施。main 既存履歴 `56c61ca8` を保持）。
- main 上で `docs/STATUS.md`「いまここ」・`docs/NEXT-CONTEXT.md` §1 に B-302 完了記録を追加し、本検証記録 §7.1 と計画書 §5 最終チェックを更新（本項追記コミット）。
- 以後: merge lease 解放・`lane-done`・worktree 片付け。本番配備・`pins.json` は未実施（別承認）。
