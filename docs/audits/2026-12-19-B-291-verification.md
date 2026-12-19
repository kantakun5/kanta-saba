# B-291 検証記録: 手持ちチケット開封演出のわかりやすさ重視リニューアル

- 実施日: 2026-12-19
- 計画書: [B-291-GACHA-HELD-TICKET-CLARITY.md](../batches/B-291-GACHA-HELD-TICKET-CLARITY.md)
- 設計メモ: [2026-12-19-B-291-held-ticket-clarity-design.md](./2026-12-19-B-291-held-ticket-clarity-design.md)
- 基準 main: `feeaa9bd`（B-290 Fix-1 統合後）
- 作業ブランチ: `feat/b291-held-ticket-clarity`（初回コミット `c886dcef` ＋パトロール後小修正）
- 対象: `fugu-gacha`（`GachaReelCeremony`, `GachaReelGui`, `GachaFx`, 各テスト）、`distribution/live-test/scenarios/b290-held-ticket-reel.mjs`、docs

## 1. ユーザー確定と変更概要

- ユーザー判断（2026-12-19）: B-290 のチェスト内リール・フェイク・全画面路線は方向違い。「今のチェストUIはあんま気にせずにわかりやすさ重視の演出にしよう」「あとやっぱりダイヤモンド以上までは全画面やめよう」。
- 質問ツール回答: **「大きな文字で3段階開示（推奨）」**。
- 変更:
  - 画面中央の大きな文字（Title/Subtitle）で ① アイテム（景品名）→ ② エンチャント（エンチャ名）→ ③ レベル（`Lv.<level>`）→ 結果（`<レア> 開封！/上振れ！/天井発動！/天井発動・上振れ！`＋景品/エンチャ/Lv）を順に表示。
  - ボスバー: `✦ ガチャ抽選中…` → `① アイテム確定` → `② エンチャント確定` → `③ レベル確定` → 終了で非表示。タイムラインは total 44/54/60 ticks、停止 10/21/32、finish 43/53/59（最大3.0秒）。
  - チェストGUI: 静的な待機表示（アイテム…/エンチャント…/レベル…/抽選中…）、装飾は灰＋四隅レア色に整理。結果3枠＋受取/再抽選は既存スロット番号（11/13/15/22/24/10/12/14/16）・操作契約のまま。
  - 撤去: 回転デコイ、曖昧なフェイク（`…何かが光っている…！`/`✦ 昇格!! ✦`）、`Particle.FLASH`、Companion 全画面演出切替。全レアリティ通常画面のまま。
  - 追加: 結果チャット1行（`✦ <結果タイトル> ／ <景品> ／ <エンチャ> Lv.<level>`、上振れ/天井/両立/無料スピンを反映）。アクションバー結果サマリーは維持。`GachaFx.revealHeldTicket` はチャット送信を先に行い、タイトル表示は try/catch で装飾フォールバック。
  - 不変: 抽選確率・価格・天井・景品・チケット消費/台帳・再抽選料金・スロット番号・受取/再抽選/中断/再開契約・Companion 画面/プロトコル。差分に `GachaPullService` / 台帳 / 確率 / Companion は含まれない。

## 2. 単体テスト

- 実行: `:fugu-gacha:cleanTest :fugu-gacha:test --no-daemon`（JDK25 / worktree）
- 結果: **BUILD SUCCESSFUL / 53 suites / 405 tests / failures 0 / errors 0 / skipped 0**
- 証跡: [2026-12-19-B-291-unit-tests-summary.txt](./2026-12-19-B-291-unit-tests-summary.txt) / [2026-12-19-B-291-unit-tests.txt](./2026-12-19-B-291-unit-tests.txt)
- 主な更新: `GachaReelCeremonyTest`（タイムライン境界 44/54/60・停止 10/21/32・finish 43/53/59、3段階文言/ラベル/ボスバー文言/色、結果タイトル（通常/上振れ/天井/両立/極上）、サブタイトル48文字上限、チャット1行、fireworkRgb/isEpicOrAbove 全 Rarity、null/負数/拒否ケース）、`GachaFxTest`（`heldFakeout` 削除・null 安全維持）。

## 3. 独立パトロール

| パトロール | 判定 | P0 | P1 | 主な確認観点 |
|---|---|---:|---:|---|
| A（純ロジック・テスト） | **PASS** | 0 | 0 | タイムライン・文言・色・上限・純関数性・テスト網羅 |
| B（GUI・ライフサイクル） | **PASS** | 0 | 0 | 静的待機表示・3段階タイトル/ボスバー・finish 1回・中断/再開/再抽選・FLASH/フェイク/デコイ撤去・B-279 上振れ通知 |
| C（不変条件・シナリオ） | **PASS** | 0 | 0 | 差分スコープ・スロット/操作契約不変・ライブシナリオ成立性・b175/b248 影響・docs 整合 |
| D（横断・要件一致） | **PASS** | 0 | 0 | ユーザー要件（3段階大きな文字・全画面/FLASHなし・わかりやすさ）・削除API参照0・非破壊 |

- P3 のうち反映したもの:
  - `resultTitle` の上振れ＋天井両立時を `天井発動・上振れ！` に（明確さと通知契約の両立）。
  - `GachaFx.revealHeldTicket`: 結果チャット送信を `showTitle` より前にし、タイトル失敗時も記録が残るように。
  - `GachaReelGui` クラス Javadoc 更新、テスト追加（fireworkRgb 全分岐、サブタイトル48固定、EPIC/ULTIMATE+pity/freeSpin が 54 tick 維持、isEpicOrAbove 全値、null Step、負Lv、particleBurst 両立 +8、Timeline 拒否ケース等）。
  - ライブシナリオ中断テストの sleep を 400→250ms に短縮（最初の停止 0.5秒より前に余裕を確保）。
- パトロール後差分再確認（`c886dcef` の該当箇所・Read-Only）: **PASS（P0/P1/P2/P3=0）**。`resultTitle` 両立文言、結果チャット先行送信＋`showTitle` try/catch、Javadoc、テスト期待値（EPIC/ULTIMATE 54維持・null Step・負Lv・particleBurst +8・両立タイトル/チャット・サブタイトル48・チャット最長60・fireworkRgb/isEpicOrAbove 全レア・Timeline拒否）、シナリオ sleep 250ms を確認。

## 4. ライブ実機検証（検証スロット `slot-3`）

### 4.1 配備
- `slot-3` を予約し、`stage-prod-26.2.ps1 -Target auto -StageS5 -StageS6F -StageNext -StageS9 -StageS10` で `FuguGacha.jar` を含む一式を配備（`LASTEXITCODE=0`）。
- 証跡: [b291-stage-prod-slot3-log.txt](./2026-12-19-B-291-evidence/b291-stage-prod-slot3-log.txt)

### 4.2 環境要因の初回失敗と復旧
- 初回実行はシナリオ5ステップすべて PASS したが、FuguCore の既存 claim-proof 台帳が `deployment id mismatch across anchor/meta/ledger` で fail-closed となり新規 ERROR が2件（うち Fugu 由来1件）となった。続く再実行では `claim-proof lineage is partial (anchor/meta/ledger disagree on first boot)` となった。いずれも B-291 の変更外（環境台帳）要因。
- `slot-3` の `plugins/FuguCore/claim-proofs-anchor.json`・`claim-proofs.db` と、`config.yml` の `claim-proofs.external-ledger-path` が指す `C:\Users\12100f\AppData\Local\Temp\opencode\b215r-slot3-restore-ledger.jsonl` を `%LOCALAPPDATA%\Temp\opencode\b291-claim-proof-backup-slot-3\` へ退避して削除し、再初期化して再実行した。
- 証跡（失敗時 JSON）: [b291-run1-initial-claim-proof-mismatch.json](./2026-12-19-B-291-evidence/b291-run1-initial-claim-proof-mismatch.json) / [b291-run1b-claim-proof-partial.json](./2026-12-19-B-291-evidence/b291-run1b-claim-proof-partial.json)

### 4.3 新規シナリオ `b290-held-ticket-reel`（新仕様へ更新済み）2 回連続 PASS
- **Run1**: `20261219-221735-slot-3-p13196` — **PASS 5/5**（`newErrorCount=1` は既知の FuguProposalBridge DEVELOPMENT secret 警告のみ、`fuguOrViaErrorCount=0`）
  - common: stop item=502ms / enchant=1126ms / level=1627ms / claim=2249ms、bossbarSpinning=true、stageBar=true
  - 中断→`/gacha resume`: aborted during spin（bossbarBeforeClose=true / clearedAfterAbort=true）→ resumed item=623ms / enchant=1124ms / level=1747ms / claim=2247ms
  - legendary: item=502ms / enchant=1127ms / level=1628ms / claim=3000ms、bossbarSpinning=true、stageBar=true
  - 受取: 各チケット消費・景品付与確認
- **Run2**: `20261219-221823-slot-3-p5492` — **PASS 5/5**（同上）
  - common: 505 / 1131 / 1625 / 2130ms
  - 中断→resume: 510 / 1132 / 1631 / 2252ms
  - legendary: 503 / 1122 / 1619 / claim=2988ms
- 設計値（停止 0.5 / 1.05 / 1.6秒、結果 通常約2.15秒・legendary 約2.95秒）と一致。
- Paper ログ確認: 該当起動ログ（`slot-3/logs/2026-12-19-110.log.gz` = Run1、`-111.log.gz` = Run2）に `FuguGacha enabled` あり、`gacha reel tick failed` / `missing required data` / `Particle.FLASH` 警告は **0件**。
- 検証後の properties / ops / config SHA-256 は before=after で一致、via JAR 除去済み。
- 証跡: [b291-run1.json](./2026-12-19-B-291-evidence/b291-run1.json) / [b291-run2.json](./2026-12-19-B-291-evidence/b291-run2.json) / [b291-live-run1.log](./2026-12-19-B-291-evidence/b291-live-run1.log) / [b291-live-run2.log](./2026-12-19-B-291-evidence/b291-live-run2.log) / [b291-paper-log-check.txt](./2026-12-19-B-291-evidence/b291-paper-log-check.txt)

### 4.4 回帰
- `b175-gacha-reborn-core` **2 回連続 PASS**（各 7/7、`fuguVia=0`、既知 ProposalBridge 警告のみ）
  - Run1 `20261219-221924-slot-3-p10632` / Run2 `20261219-222003-slot-3-p14380`
  - 証跡: [b291-b175-run1.json](./2026-12-19-B-291-evidence/b291-b175-run1.json) / [b291-b175-run2.json](./2026-12-19-B-291-evidence/b291-b175-run2.json) / [b291-live-b175-run1.log](./2026-12-19-B-291-evidence/b291-live-b175-run1.log) / [b291-live-b175-run2.log](./2026-12-19-B-291-evidence/b291-live-b175-run2.log)
- `b248-gacha-ticket-pity`（追加回帰1回）: **環境要因で実行不可**。`slot-3` の既存 `plugins/FuguGacha/gacha-ledger.db` に残る fugubot1 の未解決/凍結台帳（`slot_spins` の `WIN_TRANSFER_FAILED_FROZEN` 1件、`delivery_entitlements` の `PENDING_DELIVERY` 4件、`casino_wager_pending_holds` の `ATTACHED` 1件）により、手順 B248-1 の `gacha pity drop set` が `ERR LEDGER_FROZEN target has unresolved/frozen ledger state` を返して停止した。B-291 は台帳・pity・コマンドを変更していないため本変更とは無関係（`b290-held-ticket-reel` と `b175` は同スロットで 2 回連続 PASS）。破壊的な台帳修復は行っていない。
  - 証跡: [b291-b248-regression-ledger-frozen-env.json](./2026-12-19-B-291-evidence/b291-b248-regression-ledger-frozen-env.json) / [b291-live-b248-regression.log](./2026-12-19-B-291-evidence/b291-live-b248-regression.log)

## 5. 演出プレビュー（仕様再現）

- 出力先: `C:\Users\12100f\Desktop\b291-held-ticket-clarity\`
  - `index.html`（ブラウザ自動再生 Canvas）
  - `b291-held-ticket-clarity.webm`（30fps / 960×540 / 約13.4秒 / 645,395 bytes）
  - `b291-held-ticket-clarity.webp`（15fps / 720×405 / 201 frames / 1,342,628 bytes）
  - `b291-held-ticket-clarity.gif`（15fps / 720×405 / 201 frames / 18,446,615 bytes）
  - `key-01`〜`key-10` 静止画、`README.md`
- **実機キャプチャではなく B-291 の実装値・文言・色・タイミングを再現した仕様再現プレビュー**。無音。全画面フラッシュ・フェイク・回転デコイなし。

## 6. 未検証・残置

- 実クライアントでのタイトル文字サイズ/位置・チェストGUIとの重なり・音の聴感・手触りは未検証（Mineflayer ではタイトル描画・音は観測不可）。ユーザー実機確認事項。
- 実クライアント Visual QA は未実施。
- プレビューは仕様再現であり実機キャプチャではない。
- b248 追加回帰は上記の既存環境台帳状態により未完了（B-291 変更外）。
- 本番 `26.2 - コピー`・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名は未接触。

## 7. main 統合

- merge `a25cf793`（2026-12-19、基準 main `feeaa9bd` へ `--no-ff`）。統合対象は `fugu-gacha` の `GachaReelCeremony` / `GachaReelGui` / `GachaFx` と各テスト、`distribution/live-test/scenarios/b290-held-ticket-reel.mjs`、docs（検証記録・証跡）。B-287 レーンの `GachaPullService.java` とはファイル非重複。
- main 取り込み後の単体テスト: `:fugu-gacha:test --no-daemon` **53 suites / 405 tests / failures 0 / errors 0 / skipped 0** PASS（統合後再実行）。
- プレビュー: `C:\Users\12100f\Desktop\b291-held-ticket-clarity\`（index.html / webm / webp / gif / key-01〜10 / README）。
- 未検証（変わらず）: 実クライアントでの見え方・音の聴感・手触り（ユーザー実機確認）。
