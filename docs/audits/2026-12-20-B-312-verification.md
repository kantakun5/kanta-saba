# B-312 検証・独立パトロール記録（導線再編 Wave A 残務 — `/menu` 9 カテゴリ最終整理）

- **状態**: `CLOSED PASS`（2026-12-20・独立パトロール 4 体全員 `P0=0 / P1=0`。`main` 統合ハッシュは統合後に追記）
- **検証日**: 2026-12-20
- **計画書**: [B-312-NAVIGATION-WAVE-A-FINISH.md](../batches/B-312-NAVIGATION-WAVE-A-FINISH.md)
- **設計メモ**: [2026-12-20-B-312-navigation-wave-a-finish-design.md](2026-12-20-B-312-navigation-wave-a-finish-design.md)
- **起点 `main` HEAD**: `6f619ef9` / 作業ブランチ: `feat/b312-navigation-wave-a-finish`
- **対象リリース段階（B-307 4段階フロー）**: **Stage 1（検証環境＋隔離検証スロット `slot-3` での確認・問題解消＋SHA-256 完全原状回復）**。Stage 2 以降は別段階（実ベータ・本番未接触）。

---

## 1. 保護境界・非接触確認

- **本番サーバー**: `C:\Users\12100f\Desktop\26.2 - コピー` および `distribution/client-installer/`（`pins.json` 含む）一切未接触。
- **実ベータ環境**: `C:\Users\12100f\Desktop\26.2 beta` 一切未接触。
- **人間用検証環境**: `C:\Users\12100f\Desktop\26.2`（`slot-1`）一切未接触。
- **秘密・OP 名保護**: `secrets/`・`*.secret`・`ai-worker/` 非接触、ボットは `fugubot1` のみ（人 OP 名 5 名不使用）。
- **並列セッション規律**: 変更は `fugu-command-hub` の 5 ファイルと新規の `docs/batches`・`docs/audits` のみ。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md`・`distribution/` 既存ファイル・`fugu-companion-*`（`B-297` 稼働レーン）・`fugu-lounge`・他モジュール・`pins.json` は未編集。

---

## 2. 変更ファイル一覧（コード・設定・テスト 5 本）

1. `fugu-command-hub/src/main/java/dev/fugu/hub/HubCatalog.java` — 88 エントリ化（`jobs_browse`/`jobskill` を `economy` 移設、`runes`/`raid`/`raid_start`/`raid_join`/`blackjack`/`coinflip`/`slot_play` 削除、`combat_hub`/`koma_loot`/`enchant_forge`/`alchemy`/`block_studio`/`lounge` 追加、`combat_passives` 更新、カテゴリ表示更新、`HOME_RECOMMENDED` 更新）。`SHA-256: 25ACFDA6AE6587F33185305426780AAD777C4439B8A09786A9F8242659F9A2F0`（74,015 bytes）
2. `fugu-command-hub/src/main/resources/plugin.yml` — `softdepend` に `FuguLounge`・`FuguBlocks` 追加のみ。`SHA-256: E9A53ADD70E813151612FB984793322743B6A088FDD1342B6A03D738429D2F04`（1,642 bytes）
3. `fugu-command-hub/src/test/java/dev/fugu/hub/HubCatalogTest.java` — 件数・カテゴリ・配置・削除/追加・可視性・`HOME_RECOMMENDED`・softdepend 更新、新規 `b312NavigationWaveAFinishContract` 追加。`SHA-256: 1A5A1ABB92EF3A967E0A7865B20548B6AAD8AFE58F3A86FA2CFE1612AA60AE45`
4. `fugu-command-hub/src/test/java/dev/fugu/hub/HubProtocolTest.java` — entries 89→88。`SHA-256: 87EA21DA34E556651F3B9840FE2DAB0850FA36F6247EEDBD250E295FEEF86073`
5. `fugu-command-hub/src/test/java/dev/fugu/hub/HubWireCodecTest.java` — entries 89→88・playerEntries 69→68。`SHA-256: D40C8BB132ACC83A2694C348732C1C531C01EA27EAF2774B51A857C417EBDEEE`
6. 新規 docs: `docs/batches/B-312-NAVIGATION-WAVE-A-FINISH.md`、`docs/audits/2026-12-20-B-312-navigation-wave-a-finish-design.md`、本記録、`docs/audits/2026-12-20-B-312-evidence/`

- `git diff --check` 異常なし。`HubGui.java` / `HubChannelHandler.java` は無変更（既存のプラグイン/コマンド可視性ガードを利用）。

---

## 3. 単体テスト結果

- **実行コマンド**: `.\gradlew.bat :fugu-command-hub:test --rerun-tasks --no-daemon --console=plain`
- **結果**: **`BUILD SUCCESSFUL`** — JUnit XML 集計 **`15 suites / 89 tests / failures 0 / errors 0 / skipped 0`**（[unit-tests-b312-summary.json](2026-12-20-B-312-evidence/unit-tests-b312-summary.json)）
- 内容確認: 88 エントリ・カテゴリ件数（rewards6/shop6/economy11/combat8/adventure8/gear10/casino4/social10/settings5/admin20）、配置順、削除 7 件不在・コマンド文字列不在、`fugu_pay` 不在、新規 6 件の文字数（summary ≤22/detail ≤56）・権限・プラグインガード（`FuguBlocks` 不在時 `block_studio` 非表示）、B-239/B-240/B-245c/B-255/B-287/B-302/B-234b-2/B-242c 既存契約、softdepend 34 件。
- 証跡ログ: [unit-tests-b312-final.log](2026-12-20-B-312-evidence/unit-tests-b312-final.log)（`SHA-256: 22E4B9CE70C643F759188AAAC392E9B763B5CB5F7A2738D1FAF4E5E592D3E9CF`）
- main 取り込み後再実行: `git merge main`（当時 main `e3414c9f`、B-243d-2 統合済み）後に `:fugu-command-hub:test --rerun-tasks --no-daemon` を再実行し **`BUILD SUCCESSFUL`**。証跡: [unit-tests-b312-postmerge.log](2026-12-20-B-312-evidence/unit-tests-b312-postmerge.log)（`SHA-256: A6388A1F35D1953BCB4D6094987394FD142530D59FD33F3BB668F94590229C07`）
- JAR: `FuguCommandHub-0.1.0-HUB.jar` 178,680 bytes / `SHA-256: 0979091C9239A89A366A88CFF8D87F092633856B209B0F1B598D3C44B66D831C`（[jar-check.txt](2026-12-20-B-312-evidence/jar-check.txt)、ステージ済み `slot-3/plugins/FuguCommandHub.jar` と一致）

---

## 4. Stage 1 隔離ライブ検証（`slot-3` 排他リース `lease-14f5d797b1ba`）＆原状回復

### 4.1 検証前の環境整備（既知の検証スロット側残置への一時対処・すべて原状回復済み）

事前に `slot-3` の 2,236 ファイル＋外部 claim-proof 台帳（`b215r-slot3-restore-ledger.jsonl`）を SHA-256 マニフェスト付きでフルバックアップしたうえで、検証中のみ以下を一時対処した（`B-310` と同種の既知残置）。

1. `main` の `maintenance.lock.json` は `CLEAR` であることを確認して着工（B-310 復元時にクリーン化済み）。
2. `AxMinions/messages.yml` の CRLF 既知問題: 作業ツリー側シードを一時 LF 化し、対象 `plugins/AxMinions/messages.yml` を一時新シードへ差し替え（検証後 `git checkout --`・スナップショット復元）。
3. **`FuguCooking` の残置**: `cooking.db`・`cooking-durability-journal.jsonl` に加え **`cooking.db-shm` / `cooking.db-wal`** も一時退避（初回試行では `-shm/-wal` を残したため `dbWalTraceBefore` が history と判定し `OPS_JOURNAL_MISSING_WITH_HISTORY` で `fuguOrViaErrorCount=8` になった。`-shm/-wal` 退避後に解消し `fuguOrViaErrorCount=0`）。
4. `FuguBags`（`bags.yml` 等）・`FuguPlayerUx`（死亡保管・ペット台帳等）の残置データを一時退避し fresh 初期化。
5. `FuguCore` の既存 claim-proof 台帳（`claim-proofs-anchor.json`・`claim-proofs.db`）・外部台帳を一時退避して新 deployment で再初期化、`FuguVillagerBridge` は `issue-villager-purchase-init-approval.ps1` で初回承認を正規発行。

### 4.2 ステージ＆ライブテスト（`b135-menu-hub`）2 回連続 PASS

- ステージ: `stage-prod-26.2.ps1 -Target <slot-3> -StageNext -StageS5 -StageS6F -StageS9 -StageS10 -SkipCoord -SkipBuild` → **EXIT=0**（`runId=stage-20261220121128-80c8b2e9`, `controlEpoch=42`, preflight PASS）。`FuguCommandHub.jar` は上記 JAR SHA と一致。
- シナリオ: `b135-menu-hub`（既存・無変更、`fugubot1` のみ、`live-test.ps1 -NoCoord -NoShots`）。

| ラン | 結果 | ステップ | `newErrorCount` | `fuguOrViaErrorCount` | 証跡 |
|---|---|---:|---:|---:|---|
| Run 1 (`21:14:03`) | **PASS** | `7/7` | 1 | **0** | [live-b135-menu-hub-run1.json](2026-12-20-B-312-evidence/live-b135-menu-hub-run1.json)（`SHA-256: E99809B8025101F408A39A054FB176E502569201AC6F93DE4A2FA958D5E645A3`） |
| Run 2 (`21:15:35`) | **PASS** | `7/7` | 1 | **0** | [live-b135-menu-hub-run2.json](2026-12-20-B-312-evidence/live-b135-menu-hub-run2.json)（`SHA-256: DB8D23A93F0B9FCE6AF37B420A1576106DC3AB93048CB460FF683FC3DA74D98A`） |

- 両ラン確認内容: 未読メール付与→`/menu` ホーム slot47/22 = `CMD 11002`→rewards タブで mailbox 2 行→一括受取クリックで「郵便を 1 件受け取りました」＋slot47 が `CMD 11001`→economy タブで `fugu_balance`（gold_ingot）・`bukka`（bread）行表示＋クリックで「物価かご」実行→`/menu chest`・`/menu economy` のバニラフォールバック表示（home=nether_star / tab=sunflower / economyBukka=30）→`fugu_raid` 内 `/menu` fail-closed「レイド中は /menu を開けません」・ウィンドウ非表示。
- `newErrorCount=1`（両ラン・`fuguOrVia=false`）: `FuguProposalBridge` 開発用シークレット警告（既知・verify のみ）。
- **初回試行の記録（透明性のため保持）**:
  - 失敗 1（21:07・撮影あり・[fail JSON](2026-12-20-B-312-evidence/live-b135-menu-hub-run1-FAIL.json)）: `cooking.db-shm/-wal` 退避漏れによる `FuguCooking` 起動エラー（`fuguOrVia=8`）＋ステップ 3 の受取後 GUI 未更新（環境整備不足）。実行端末出力では撮影 Web レンダラの警告も出たが、保存 FAIL JSON の `shotErrors` は空（JSON 記録なし）。
  - 失敗 2（21:12・`-NoShots`・[fail JSON 2](2026-12-20-B-312-evidence/live-b135-menu-hub-run1-FAIL2.json)・[実行ログ](2026-12-20-B-312-evidence/live-b135-menu-hub-attempt2-FAIL.log)）: `fuguOrVia=0` まで環境整備は成功したが、fresh Core での初回 `/fugu claim` 完了が既存 `HubGuiListener` の 15 tick 後リフレッシュ（〜1.5 秒）より遅れ、受取コマンド自体は実行された（実行中に claim 応答を確認）ものの GUI の slot47 が `11002` のまま残り `waitSlot` がタイムアウトした。既存シナリオ/既存 `HubGuiListener` の初回タイミング敏感性で、本バッチの `HubCatalog` 差分（表示データ）起因ではない。fresh 初期化完了後の連続 Run では 2 回とも 7/7 PASS。**未解決の既知残置**: fresh 環境初回 claim が 1.5 秒を超える場合の GUI 自動再描画待ち（`HubGuiListener` の追加リフレッシュまたは TTL 待ち）は本バッチ非スコープとして記録。
  - PASS Run 1（21:14:03）は最終判定 JSON を保存済み。コンソールログは別途保存していない（`live-b135-menu-hub-run2.log` は PASS Run 2 のログ）。
- ステージログ: [stage-slot3-b312.log](2026-12-20-B-312-evidence/stage-slot3-b312.log)（`SHA-256: 22E49431988AB2BDC898035AB7213C4834C4A5E562831DD93033ED79BC7A2BF5`）

### 4.3 `slot-3` 完全原状回復・リース解放

- バックアップから robocopy `/MIR` 復元＋`plugin-backups` 新規 35 ファイル削除＋外部台帳復元。
- 復元検証（[slot3-restore-verification.json](2026-12-20-B-312-evidence/slot3-restore-verification.json)、`SHA-256: 15C1659948FCA66BCD4413C45A6D2F422F707EC2F1205D571A827EAA92CB4133`）: **`ok=true` / `entryCount=2236` / `verifyMismatch=0` / `strayAfter=0` / `externalLedgerMatch=true`**（外部台帳 SHA `1983AE14…6BC4BFF`）、`maintenance.lock.json` は `CLEAR` 維持。
- `fugu-coord.ps1 release -LeaseId lease-14f5d797b1ba` 正常解放、一時バックアップ・退避物削除済み。

---

## 5. 独立 Read-Only パトロール 4 体結果

| パトロール | モデル | 担当範囲 | 判定 | 指摘 |
|---|---|---|---|---|
| **Patrol A** (`ses_d6c9c2872ffeBbjQYdxzKHW8WT`) | `opencode-go/muse-ember-1.1#max` | 計画・設計・カタログ仕様（9カテゴリ・88件・HOME・旧B-236整合・後方互換） | **PASS (`P0=0 / P1=0 / P2=0 / P3=2`)** | 88件・カテゴリ件数・配置・新規6件・削除7件・HOME・後方互換・既完了キー/coinflip整理を実測一致確認。P3 2件（`fishing` 位置維持は設計明記済み・設計メモの文字数概算表現）は設計メモへ実測値追記済み |
| **Patrol B** (`ses_d6c9c2872ffdXCAM4ZSan1lSW6`) | `opencode-go/muse-ember-1.1#max` | 実装・テスト網羅・JUnit独立集計・JAR検証 | **PASS (`P0=0 / P1=0 / P2=0 / P3=3`)** | 実装と設計§1の全フィールド一致、JUnit 15/89/0/0/0、JAR 178,680 bytes/SHA一致・zip内容（新規6 ID・FuguBlocks/FuguLounge収載・削除ID不在）を独立確認。P3 3件は将来のdrift検出範囲に関する提案のみ（非ブロッキング） |
| **Patrol C** (`ses_d6c9c286fffeJZRKA3uvek3t8z`) | `opencode-go/muse-ember-1.1#max` | 保護境界・変更範囲・秘密/人OP名・証跡整合 | **PASS (`P0=0 / P1=0 / P2=1 / P3=1`)** | 変更範囲5ファイル＋docsのみ・秘密/人OP名0件・SHA/復元/JSON整合を実測確認。P2 1件（`live-b135-menu-hub-run1.log` が FAIL2 ログだった）は `live-b135-menu-hub-attempt2-FAIL.log` へ改名し PASS Run2 ログと区別、P3 1件（実行中観測の説明）は §4.2 で端末観測/保存JSON範囲を明記して是正済み |
| **Patrol D** (`ses_d6c9c2868ffeT2ykrMOg0uT9V2`) | `opencode-go/subq-savant-1.4-free`（low） | 異種モデル横断監査（全差分・エントリ独立実測・JUnit集計・証跡整合） | **PASS (`P0=0 / P1=0 / P2=1 / P3=0`)** | 変更5ファイル・88件・カテゴリ・削除/新規・HOME・文字数上限例外（既存 cooking/fugu_tv のみ）・JUnit 15/89/0/0/0・run1/2 JSON・復元検証・SHA一致を独立確認。P2 1件は既存例外（cooking/fugu_tv）の明示で記録済み。`#max` は MCP ブリッジ 240s 上限超過のため同一モデル `#low` で完走 |

---

## 6. 未検証境界・既知残置（明記）

1. **実クライアント Companion UI での `/menu` 9 カテゴリ目視・操作感**: 本バッチはカタログデータと既存 chest GUI 経路の更新。Mineflayer 2-Bot ライブ（チェスト GUI 実操作）までは検証済み、OpenGL 実クライアントでの最終目視・手触りはユーザー確認領域。
2. **fresh Core 初回 claim の GUI 自動再描画待ち（既知 P2 残置）**: 4.2 のとおり、fresh 初期化直後の初回 `/fugu claim` が `HubGuiListener` の 1.5 秒リフレッシュより遅いと、コマンドは成功しても GUI の未読表示が TTL 更新まで残る。既存 `HubGuiListener` の挙動で本バッチ非変更。次回 UI バッチで追加リフレッシュまたは非同期完了通知を検討。
3. **`plugin-backups` の正規スナップショット外ファイル**: 復元時は事前一覧に無い 35 ファイルを削除し `strayAfter=0` を確認。robocopy `/MIR` により追跡対象外の一時生成物も復元済み。
4. **Stage 2〜4（B-307 4段階フロー）**: Stage 2 ベータ統合パック作成、Stage 3 実 `Desktop\26.2 beta` 反映、Stage 4 本番配備は未実施（実ベータ・本番・`pins.json` 未接触）。
5. **B-237（全 Companion UI `← メニュー` 標準化・バニラ設備右横チップ）**: `B-297`（HUD 自動回避、別レーン稼働中）完了後に別バッチで実施予定。本バッチでは未着手。
