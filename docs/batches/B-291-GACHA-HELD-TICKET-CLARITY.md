# B-291: 手持ちチケット開封演出のわかりやすさ重視リニューアル

- **状態**: `CLOSED PASS`
- **作成日**: 2026-12-19
- **基準 main**: `feeaa9bd`
- **ブランチ / worktree**: `feat/b291-held-ticket-clarity` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b291-held-ticket-clarity`
- **設計メモ**: [2026-12-19-B-291-held-ticket-clarity-design.md](../audits/2026-12-19-B-291-held-ticket-clarity-design.md)
- **対象モジュール**: `fugu-gacha`（演出・チェストGUI・単体テスト）、`distribution`（ライブ検証シナリオ追記）、`docs`
- **保護境界**: 本番 `26.2 - コピー`、`pins.json`、本番 DB/playerdata、`secrets/`、人 OP 名は未接触。他レーン変更を削除・上書きしない。作業ブランチで `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は編集しない。
- **他レーン重複**: 稼働中 `B-287` レーンは `fugu-gacha` の `GachaPullService.java` / `B287GuideHookTest.java` のみ変更。当バッチは同ファイルを触らず、変更ファイルは非重複（`GachaReelCeremony` / `GachaReelGui` / `GachaFx` と各テスト・ライブシナリオ・docs）。

---

## 1. 背景・ユーザー確定仕様（2026-12-19）

B-290 の初回実装・プレビューに対するユーザー判断:
> 「そういう方向じゃないなぁ。今のチェストUIはあんま気にせずにわかりやすさ重視の演出にしよう。あとやっぱりダイヤモンド以上までは全画面やめよう」

質問ツール回答: **「大きな文字で3段階開示（推奨）」** を選択。

| 項目 | 確定内容 |
|---|---|
| 演出の主役 | チェスト内のリール/デコイではなく、画面中央の大きな文字（Title/Subtitle）。結果の**景品名・エンチャント名・レベル**を大きく読める形で順に出す |
| 開示順 | ① アイテム（景品名）→ ② エンチャント（エンチャ名）→ ③ レベル（`Lv.<level>`）→ 最後に結果（レアリティ＋上振れ/天井/無料スピン＋景品・エンチャ・Lv） |
| やめるもの | 曖昧なフェイク（`…何かが光っている…！` / `✦ 昇格!! ✦`）、回転デコイ、`Particle.FLASH`（画面フラッシュ）、Companion 全画面演出。**全レアリティ通常画面のまま** |
| チェストGUI | 結果3枠＋受取/再抽選のシンプル表示。27スロット・既存スロット番号（11/13/15/22/24/10/12/14/16）・クリック/中断/再開契約は維持。装飾は落ち着いた灰＋四隅レア色に整理。抽選中は「アイテム…」「エンチャント…」「レベル…」「抽選中…」の静的待機表示 |
| 進行表示 | ボスバーで `✦ ガチャ抽選中…` → `① アイテム確定` → `② エンチャント確定` → `③ レベル確定` を表示（終了で非表示） |
| 結果の残り方 | 結果タイトル/サブタイトルに加え、アクションバーに結果サマリー、チャットに結果1行を残す（読み返し可能） |
| 高レア強調 | レア色タイトル・ファンファーレ音階・パーティクル・実花火1〜3発（プレイヤー周辺のローカル空間のみ）。**全画面フラッシュなし** |
| 時間 | 通常 44 ticks（結果 tick 43 ≒ 2.15秒）／高レア 54 ticks（結果 tick 53 ≒ 2.65秒）／最高峰 60 ticks（結果 tick 59 ≒ 2.95秒）。最大 3.0 秒。閉じれば従来どおり中断・`/gacha resume` 可 |

### 不変（このバッチで変えないこと）
- 抽選確率・価格・天井・景品・チケット消費・台帳・再抽選料金・スロット番号・受取/再抽選/中断/再開の既存契約・Companion 画面/プロトコル。
- 結果は開封前にサーバーで確定済み。演出は結果を参照するだけ。
- 既存 `b175` / `b248` 経路。

## 2. ゴール / 非ゴール

### ゴール
- 何を引いたかが一目で分かる（景品名・エンチャント名・レベル・レアリティ/上振れ等が大きな文字で順に表示される）。
- チェストUIに依存しない読みやすさ（アイコンだけ・ホバー必須の情報を大きな文字で補完）。
- 曖昧なフェイク・回転デコイ・画面フラッシュ・全画面演出を撤去。
- 操作契約と中断/再開/再抽選の安全性を維持。
- 新演出の仕様再現プレビュー（HTML/WebM/WebP/GIF）を作成しユーザーへ提示。

### 非ゴール
- Companion 全画面演出への切替（全レアで行わない）
- 抽選ロジック・確率・価格・天井・景品・台帳・プロトコル変更
- 既存 GOKUJO 実物リターン抽選（`GachaFx.gokujoWin` / `gokujoMiss`）の変更

## 3. 実装概要（詳細は設計メモ）

### 3.1 `GachaReelCeremony`（純ロジック）
- タイムラインを `totalTicks` 44/54/60、`itemStop=10` / `enchantStop=21` / `levelStop=32` / `finishTick=43|53|59` に再定義（フェイク用フィールドは撤去）。
- `Step { ITEM, ENCHANT, LEVEL }` の値タイトル・ラベル（`① アイテム` 等）・ボスバー文言（`① アイテム確定` 等）・値を純関数化。
- 結果タイトルはレアリティを明示する `"<レア> 開封！"` / `"<レア> 上振れ！"` / `"<レア> 天井発動！"` / `"<レア> 天井発動・上振れ！"`（装飾 `✦` は撤去して読みやすく）。
- 結果チャット1行 `resultChatLine(...)` を追加。既存 `resultSubtitle` / 色 / 花火 / ファンファーレ / パーティクル関数は維持。

### 3.2 `GachaReelGui` / `GachaReelGuiListener`
- 開始時: 開封タイトル＋ボスバー `✦ ガチャ抽選中…`、GUIは静的な待機表示。
- 各停止 tick でスロットに結果を描画し、大きな文字タイトル（値が主役、ラベルが副題）＋ボスバー文言更新＋停止音。
- `finishTick` で `finishReveal`（ボスバー非表示・`paintReveal`・`GachaFx.revealHeldTicket`）。旧・上振れ単独チャット行は Fx の結果1行に統合。
- フェイク処理・停止アクションバー・デコイ回転を撤去。装飾は灰＋四隅レア色に整理。
- 閉じる/中断/再抽選リプレイの後始末（`cancelTasks` / `hideBossBar` / `clearTitle` / `/gacha resume`）は維持。

### 3.3 `GachaFx`
- `revealHeldTicket`: 結果タイトル/サブタイトル・音・パーティクル・実花火1〜3発・ファンファーレ・アクションバー結果サマリーを維持し、**`Particle.FLASH` を完全撤去**、チャット結果1行を追加。
- `heldFakeout` を撤去。

### 3.4 ライブ検証シナリオ
- `distribution/live-test/scenarios/b290-held-ticket-reel.mjs` を新仕様へ更新（3段階停止順・ボスバー段階文言・フェイクなし・`/gacha resume` 回帰は維持）。

## 4. 検証計画

1. **単体**: `:fugu-gacha:test --no-daemon` 全実行（`GachaReelCeremonyTest` / `GachaFxTest` 更新）。結果を `docs/audits/2026-12-19-B-291-unit-tests-summary.txt` に保存。
2. **独立パトロール 4 体**（Ember×3＋Savant×1、Read-Only）: 純ロジック/テスト、GUI・中断・再抽選/不変条件・ライブシナリオ、横断（要件一致・全画面/FLASH/フェイク撤去・非破壊）を観点分割。P0/P1=0 まで修正。
3. **ライブ実機（slot-2 または空きスロットを予約・2 回連続）**: `stage-prod-26.2.ps1` で `FuguGacha.jar` を配備し、`b290-held-ticket-reel` **2 回連続 PASS**（3段階停止順・`/gacha resume`・legendary 結果完了 ≒2.95秒・Paper ログに `gacha reel tick failed` なし）。回帰 `b175-gacha-reborn-core` **2 回連続 PASS**、`b248-gacha-ticket-pity` 1 回 PASS。証跡を `docs/audits/2026-12-19-B-291-evidence/` に保存。
4. **プレビュー**: 新演出の仕様再現アニメーション（HTML/WebM/WebP/GIF/主要静止画）を `C:\Users\12100f\Desktop\b291-held-ticket-clarity\` に作成（実機キャプチャではない旨を明記）。
5. **ドキュメント / 統合**: 計画書 `CLOSED`、`docs/audits/2026-12-19-B-291-verification.md`、`main` 統合後に `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新。
6. **保護対象**: 本番・`pins.json`・本番 DB・`secrets/`・人 OP 名は非接触。

## 5. 完了結果（2026-12-19）

- **単体**: `:fugu-gacha:cleanTest :fugu-gacha:test --no-daemon` **53 suites / 405 tests / failures 0 / errors 0 / skipped 0**（[summary](../audits/2026-12-19-B-291-unit-tests-summary.txt) / [生ログ](../audits/2026-12-19-B-291-unit-tests.txt)）。
- **独立パトロール**: 4 体（Ember×3＋Savant×1）すべて **PASS（P0/P1=0）**。P3 のうち上振れ＋天井両立文言・結果チャット先行送信＋タイトル try/catch・テスト追加・シナリオ中断 sleep 250ms を反映し、パトロール後差分再確認も **PASS（P0〜P3=0）**。
- **ライブ実機（slot-3）**: 新規仕様へ更新した `b290-held-ticket-reel` **2 回連続 PASS**（各 5/5・`fuguVia=0`。停止 約0.5/1.05/1.6秒、結果 claim 約2.13〜2.25秒・legendary 約2.99〜3.00秒、ボスバー抽選中＋段階バー観測、中断→`/gacha resume`、受取・景品確認）。Paper ログに `gacha reel tick failed`/`missing required data`/`Particle.FLASH` 警告 0 件。`b175-gacha-reborn-core` **2 回連続 PASS**（各 7/7）。`b248-gacha-ticket-pity` 追加回帰は `slot-3` の既存 `gacha-ledger.db` の未解決/凍結状態（`WIN_TRANSFER_FAILED_FROZEN` 等）による環境要因で実行不可（B-291 変更外・破壊的修復なし）。
- **環境要因**: slot-3 の既存 FuguCore claim-proof 台帳不整合（deployment id mismatch / lineage partial）は anchor/db/外部一時 ledger を Temp 退避・再初期化して復旧（証跡は検証記録 §4.2）。
- **プレビュー**: 仕様再現の HTML/WebM/WebP/GIF/静止画を `C:\Users\12100f\Desktop\b291-held-ticket-clarity\` に作成（実機キャプチャではない）。
- **未検証**: 実クライアントのタイトル描画・見え方・音の聴感・手触り（ユーザー実機確認）。実クライアント Visual QA 未実施。
- **保護**: 本番・`pins.json`・本番 DB・`secrets/`・人 OP 名は未接触。
- **詳細**: [2026-12-19-B-291-verification.md](../audits/2026-12-19-B-291-verification.md) / [証跡](../audits/2026-12-19-B-291-evidence/)。
- **main 統合**: merge `a25cf793`（2026-12-19、基準 main `feeaa9bd` へ `--no-ff`、対象ファイル非重複。main 取り込み後 `:fugu-gacha:test` 53 suites / 405 tests PASS）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新済み。
