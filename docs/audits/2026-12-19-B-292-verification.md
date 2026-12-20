# B-292 検証記録: チェストUI廃止・大アイテム浮遊＋下部クリックボタン

- 実施日: 2026-12-19
- 計画書: [B-292-GACHA-HELD-TICKET-FLOATING-REVEAL.md](../batches/B-292-GACHA-HELD-TICKET-FLOATING-REVEAL.md)
- 設計メモ: [2026-12-19-B-292-held-ticket-floating-reveal-design.md](./2026-12-19-B-292-held-ticket-floating-reveal-design.md)
- 基準 main: `409ba3a6`（B-291 統合後）
- 作業ブランチ: `feat/b292-floating-reveal`
- 対象: `fugu-gacha`（`GachaReelCeremony`, `GachaReelGui`, `GachaFx`, `GachaCommand`, `GachaReelGuiListener`, `FuguGachaPlugin`, `plugin.yml`, 各テスト）、`distribution/live-test/scenarios/b290-held-ticket-reel.mjs` / `b248-gacha-ticket-pity.mjs`、docs

## 1. ユーザー確定と変更概要

- ユーザー要望（2026-12-19）: 「チェストUIを消してアイテムをもう少し大きくしてふわふわさせる感じ」
- 質問ツール回答: チェストUIは「廃止して、下部にボタンを」／アイテムは「三段階を採用しつつ、最後のレベルのところだけちょっとためてだして」。
- 変更:
  - チェストGUI（27スロット）を完全廃止。インベントリを開かず、通常画面のまま演出。
  - 目の前に浮かぶ大きな3Dアイテム（`ItemDisplay`・スケール2.2・前方約2.1ブロック・`sin` 上下浮遊 ±0.10ブロック/周期28tick）を毎tick追従。① 景品アイテム → ② エンチャント本 → ③ 経験値瓶 → 結果で景品アイテムに切替。
  - ③ レベルは瓶を浮かべて溜め（通常0.4秒／高レア0.6秒／最高峰0.9秒、`…` / `③ レベル` タイトル 100/500/150ms、ボスバー `③ レベル抽選中…`、`GachaFx.heldLevelTease` 音＋END_ROD）→ `Lv.<level>` / `③ レベル確定`。
  - タイムライン: 通常44／高レア54／最高峰60 ticks（item 8 / enchant 17 / tease 26 / levelReveal 34・38・44 / finish 43・53・59＝最大3.0秒）。
  - 結果後はチャット下部にクリックボタン `操作: [ 受け取る ] [ 再抽選 ]`（`/gacha accept`・`/gacha reroll`）を送信。再抽選メニューはチャット下部に `[ 全部 ] [ アイテム ] [ エンチャ ] [ レベル ] [ やめる ]`＋費用行。再抽選後は `[ 受け取る ]` のみ。
  - クリーンアップ: 受取・再抽選リプレイ・退出（`PlayerQuitEvent`）・プラグイン無効化（`cleanupAll`）・結果後300tickで浮遊表示を除去。`GachaPullService.java` は無編集（既存 `open` / `backToReveal` / `replayAfterReroll` シグネチャ維持）。
  - 撤去維持: 全画面UI・`Particle.FLASH`・曖昧なフェイク・回転デコイなし。抽選確率・価格・天井・景品・消費/台帳・再抽選料金/回数・Companion 画面/プロトコルは不変。

## 2. 単体テスト

- 実行: `:fugu-gacha:cleanTest :fugu-gacha:test --no-daemon`（JDK25 / worktree）
- 結果: **BUILD SUCCESSFUL / 53 suites / 409 tests / failures 0 / errors 0 / skipped 0**
- 証跡: [2026-12-19-B-292-unit-tests-summary.txt](./2026-12-19-B-292-unit-tests-summary.txt) / [2026-12-19-B-292-unit-tests.txt](./2026-12-19-B-292-unit-tests.txt)
- 主な更新: `GachaReelCeremonyTest`（新Timeline 44/54/60・item8/enchant17/tease26/level34・38・44/finish43・53・59、溜め8/12/18 tick・Lv表示9/15/15 tick、`displayBobOffset`、コマンド定数、既存文言/色/上限/拒否ケース）、`GachaFxTest`（`heldLevelTease` null安全）。

## 3. 独立パトロール

| パトロール | 初回判定 | 主な指摘 | 修正後 |
|---|---|---|---|
| A（純ロジック・テスト） | **PASS** | P0/P1/P2なし（P3: テスト重複・負total progress等） | P3反映（重複削除・負totalテスト追加） |
| B（浮遊UI・ライフサイクル） | **FAIL** | P1: `cancelReroll` に SPINNING/isRerolling ガードがなくタスク無限残留。P2: 例外時フォールバックで結果ボタン未送信。P3: pullService nullガード・費用計算try・tick identity順序 | `cancelReroll` を REROLL_PICK のみ許可＋isRerolling拒否、`backToReveal` SPINNING降格防止、`actionsSent` と例外時ボタン再送、nullガード、identity→offline順へ修正 |
| C（コマンド・シナリオ・不変条件） | **FAIL** | P1: b290結果判定が上振れ/天井時に不一致。P2: legendary assertが高レア2.65秒を通す。P2: accept前後スナップショットなしで偽PASS可能。P3: resume裏付け・timeout合計・コマンド余分引数 | b290述語拡張（開封/上振れ/天井発動）、legendary 2800..5000ms、accept前後インベントリsnapshot必須、resume新規bossbar作成必須＋拒否文言throw、timeout合計280秒、`/gacha accept`/`reroll` 余分引数拒否 |
| D（横断・要件一致） | **PASS** | P0/P1=0。P2: b290 resumeステップが再開拒否でもPASSし得る。P3: docs/コメントの旧表記・「再選」表記 | resume検証を厳密化（bossBarCreatedの増加必須・拒否文言throw）、docs/コメント/opsを現実装へ更新 |

- パトロール後修正の再確認（Read-Only）: **PASS（P0/P1/P2=0）**。`cancelReroll`/`backToReveal` ガード、tick順序、`actionsSent` 再送、pullService nullガード、b290述語/タイミング/acceptスナップショット/resume厳密化、コマンド余分引数拒否、docs整合を確認。

## 4. ライブ実機検証（検証スロット `slot-3`）

### 4.1 配備
- `slot-3` を予約し、`stage-prod-26.2.ps1 -Target auto -StageS5 -StageS6F -StageNext -StageS9 -StageS10` で `FuguGacha.jar` を含む一式を配備（`LASTEXITCODE=0`）。
- 証跡: [b292-stage-prod-slot3-log.txt](./2026-12-19-B-292-evidence/b292-stage-prod-slot3-log.txt)

### 4.2 新規シナリオ `b290-held-ticket-reel`（チェスト非表示・チャットボタン・再抽選・resume）
- **Run1**: `20261219-231339-slot-3-p48444` — **PASS 6/6**（`newErrorCount=1` は既知の FuguProposalBridge DEVELOPMENT secret 警告のみ、`fuguOrViaErrorCount=0`）
  - common: resultMs=2264 / acceptBtnMs=2265、ボタン `操作: [ 受け取る ]  [ 再抽選 ]`、`hasRerollButton=true`、`noChestWindow=true`、`bossbarSpinning=true stageBar=true bossbarCleared=true`、bossTitles = `✦ ガチャ抽選中…` / `① アイテム確定` / `② エンチャント確定` / `③ レベル抽選中…` / `③ レベル確定`、`itemDisplay=true`、受取後 tickets=0 / items=1 / inventoryChanged=true
  - common 再抽選: 初回 resultMs=2213、メニュー `再抽選する項目を選択（この開封で1回のみ）`＋`[ 全部 ] [ アイテム ] [ エンチャ ] [ レベル ] [ やめる ]`＋費用行（全部 7000.00 coin ／ アイテム 3000.00 coin ／ エンチャ 2000.00 coin ／ レベル 2000.00 coin）、`/gacha reroll full` 後 resultMs=2185、ボタンは `[ 受け取る ]` のみ（`hasRerollButton=false`）、`noChestWindow=true`、受取確認
  - legendary: resultMs=3033（2800..5000ms 内）、ボタン `[ 受け取る ]  [ 再抽選 ]`、`noChestWindow=true`、bossbar全段階観測、`itemDisplay=true`、受取確認
  - resume: `resumeSentAfterMs=102`、ボスバー新規作成 `bossBarCreatedBeforeResume=1 → After=2`（`resumeBossBarRestarted=true`、`resumeCreatedDelta=1`、`resumeRefused=false`）、結果 resultMs=2303、受取確認
- **Run2**: `20261219-234448-slot-3-p52716` — **PASS 6/6**（`newErrorCount=1` 既知 ProposalBridge 警告のみ、`fuguOrViaErrorCount=0`）
  - common: resultMs=2231 / acceptBtnMs=2232、ボタン `[ 受け取る ]  [ 再抽選 ]`、`hasRerollButton=true`、`noChestWindow=true`、`bossbarSpinning=true stageBar=true bossbarCleared=true`、`itemDisplay=true`、受取確認
  - 再抽選: 初回 resultMs=2753 → メニュー → `/gacha reroll full` 後 resultMs=2160、ボタンは `[ 受け取る ]` のみ（`hasRerollButton=false`）、`noChestWindow=true`、受取確認
  - legendary: resultMs=2975（2800..5000ms 内）、ボタン `[ 受け取る ]  [ 再抽選 ]`、`noChestWindow=true`、bossbar全段階観測、`itemDisplay=true`、受取確認
  - resume: `resumeSentAfterMs=110`、ボスバー新規作成 `bossBarCreatedBeforeResume=1 → After=2`（`resumeBossBarRestarted=true`、`resumeCreatedDelta=1`、`resumeRefused=false`）、結果 resultMs=2275、受取確認
- Paper ログ: `slot-3/logs/2026-12-19-115.log.gz`（Run1）・`2026-12-19-121.log.gz`（Run2）ともに `FuguGacha enabled` あり、`gacha reel tick failed` / `missing required data` / `Particle.FLASH` 警告 **0件**（[b292-paper-log-check.txt](./2026-12-19-B-292-evidence/b292-paper-log-check.txt)）。
- 検証後の properties / ops / config の SHA-256 は before=after 一致、via JAR 除去済み。
- 証跡: [b292-b290-run1.json](./2026-12-19-B-292-evidence/b292-b290-run1.json) / [b292-b290-run2.json](./2026-12-19-B-292-evidence/b292-b290-run2.json) / [b292-live-b290-run1.log](./2026-12-19-B-292-evidence/b292-live-b290-run1.log) / [b292-live-b290-run2.log](./2026-12-19-B-292-evidence/b292-live-b290-run2.log)

### 4.3 回帰
- `b175-gacha-reborn-core` **2 回連続 PASS**（各 7/7、`fuguOrViaErrorCount=0`、既知 ProposalBridge 警告のみ）
  - Run1 `20261219-234555-slot-3-p4964` / Run2 `20261219-234643-slot-3-p47940`
  - Paper ログ `122.log.gz` / `123.log.gz` に `FuguGacha enabled` あり警告0件。
  - 証跡: [b292-b175-run1.json](./2026-12-19-B-292-evidence/b292-b175-run1.json) / [b292-b175-run2.json](./2026-12-19-B-292-evidence/b292-b175-run2.json) / [b292-live-b175-run1.log](./2026-12-19-B-292-evidence/b292-live-b175-run1.log) / [b292-live-b175-run2.log](./2026-12-19-B-292-evidence/b292-live-b175-run2.log)
- `b248-gacha-ticket-pity`（追加回帰1回）: **環境要因で実行不可**。`slot-3` の既存 `plugins/FuguGacha/gacha-ledger.db` に残る fugubot1 の未解決/凍結台帳（`slot_spins` の `WIN_TRANSFER_FAILED_FROZEN` 1件、`delivery_entitlements` の `PENDING_DELIVERY` 4件、`casino_wager_pending_holds` の `ATTACHED` 1件）により、手順 B248-1 の `gacha pity drop set` が `ERR LEDGER_FROZEN target has unresolved/frozen ledger state` を返す状態だった。台帳の初期化を試みたが、`gacha-ledger.db` 削除後に FuguGacha が first-init evidence 不在で fail-closed 起動拒否となったため（`b292-b248-env-ledger-reset-failure.json` / `latest.log`）、退避した `gacha-ledger.db`（+wal/shm、`%LOCALAPPDATA%\Temp\opencode\b292-gacha-ledger-backup-slot-3`）を即時復元し、環境は元の状態に戻した。B-292 は台帳・pity・GachaPullService を変更していない。b248 シナリオの再抽選経路はチャットコマンド方式へ更新済みだが、ライブ実行は未完了（`node --check` とパトロールレビューのみ）。b290-held-ticket-reel と b175 は同スロットで 2 回連続 PASS。
  - 証跡: [b292-b248-env-ledger-reset-failure.json](./2026-12-19-B-292-evidence/b292-b248-env-ledger-reset-failure.json) / [b292-live-b248-regression.log](./2026-12-19-B-292-evidence/b292-live-b248-regression.log)

## 5. 演出プレビュー（仕様再現）

- 出力先: `C:\Users\12100f\Desktop\b292-held-ticket-floating\`
  - `index.html`（ブラウザ自動再生 Canvas）
  - `b292-held-ticket-floating.webm`（30fps / 960×540 / 約13.2秒 / 647,641 bytes）
  - `b292-held-ticket-floating.webp`（15fps / 720×405 / 198 frames / 1,250,390 bytes）
  - `b292-held-ticket-floating.gif`（15fps / 720×405 / 198 frames / 18,610,530 bytes）
  - `key-01`〜`key-10` 静止画、`README.md`
- **実機キャプチャではなく B-292 の実装値・文言・色・タイミングを再現した仕様再現プレビュー**。無音。チェストUIなし・大きな浮遊アイテム・レベル溜め・下部クリックボタンを表現。全画面フラッシュ・フェイク・回転デコイなし。

## 6. 未検証・残置

- 実クライアントでの浮遊3Dアイテムの見え方（サイズ・位置・明るさ・タイトルとの重なり）・音の聴感・チャットボタンの実クリック操作・手触りは未検証（Mineflayer では描画/音/クリックUIは観測不可、コマンド実行とチャット文言で担保）。ユーザー実機確認事項。
- 実クライアント Visual QA は未実施。
- プレビューは仕様再現であり実機キャプチャではない（key PNG は仕様再現静止画）。
- `b248` シナリオはチャットコマンド方式へ更新済みだが、上記の slot-3 既存台帳状態によりライブ未実行（`node --check` とパトロールレビューのみ）。B-292 の `fugu-gacha` 変更には `GachaPullService` を含めず、b248 の対象経路はコマンド経由で同一の既存 `requestReroll`/`finalizeSession` を呼ぶ。
- b290 シナリオのライブ実行ログは大量の Mineflayer 非推奨警告（`entity.mobType is deprecated`）を出したため、ログ掃除として走査を `e.displayName` に変更（テストのみ・検証ロジック不変、`node --check` 済み）。evidence の実行ログは要約行へトリムして保存。
- 本番 `26.2 - コピー`・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名は未接触。

## 7. main 統合

- merge `875fbab2`（2026-12-19、基準 main `409ba3a6`。他レーン B-282 取り込み後の main `0ccb4d27` へ `--no-ff` でクリーン統合、対象ファイル重複なし）。`GachaPullService.java` は未変更（B-287 とファイル非重複）。
- main 取り込み後の単体テスト: `:fugu-gacha:cleanTest :fugu-gacha:test --no-daemon` **53 suites / 409 tests / failures 0 / errors 0 / skipped 0** PASS。
- プレビュー: `C:\Users\12100f\Desktop\b292-held-ticket-floating\`（index.html / webm / webp / gif / key-01〜10 / README）。
- 未検証（変わらず）: 実クライアントでの浮遊3Dアイテムの見え方・音の聴感・チャットボタンの実クリック・手触り（ユーザー実機確認）。b248 ライブは環境要因で未実行。
