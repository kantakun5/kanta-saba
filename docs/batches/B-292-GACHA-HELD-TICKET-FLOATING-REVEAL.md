# B-292: 手持ちチケット開封演出のチェストUI廃止・大アイテム浮遊＋下部ボタン化

- **状態**: `CLOSED PASS`
- **作成日**: 2026-12-19
- **基準 main**: `409ba3a6`（B-291 統合後）
- **ブランチ / worktree**: `feat/b292-floating-reveal` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b292-floating-reveal`
- **設計メモ**: [2026-12-19-B-292-held-ticket-floating-reveal-design.md](../audits/2026-12-19-B-292-held-ticket-floating-reveal-design.md)
- **対象モジュール**: `fugu-gacha`（演出・コマンド・リスナー・単体テスト）、`distribution`（ライブシナリオ `b290-held-ticket-reel` / `b248-gacha-ticket-pity`）、`docs`
- **保護境界**: 本番 `26.2 - コピー`、`pins.json`、本番 DB/playerdata、`secrets/`、人 OP 名は未接触。他レーン変更を削除・上書きしない。作業ブランチで `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は編集しない。
- **他レーン非重複**: 稼働中 `B-287` レーンは `GachaPullService.java` / `B287GuideHookTest.java` のみ変更。当バッチは `GachaPullService.java` を触らず、既存 public シグネチャ（`open` / `backToReveal` / `replayAfterReroll`）を維持して変更ファイル非重複を保つ。

---

## 1. 背景・ユーザー確定仕様（2026-12-19）

B-291 のプレビュー・実装に対するユーザー追加要望:
> 「チェストUIを消してアイテムをもう少し大きくしてふわふわさせる感じ」

質問ツール回答:
- チェストUIの扱い: **「廃止して、下部にボタンを」**（チェスト画面は一切出さず、画面下部のクリックボタンで操作）
- 大きく浮かせるアイテム: **「三段階を採用しつつ、最後のレベルのところだけちょっとためてだして」**

| 項目 | 確定内容 |
|---|---|
| チェストUI | **完全廃止**（27スロットGUIを開かない。インベントリを開かないので『閉じて中断』は不要）。開封中〜結果まで通常画面のまま |
| アイテム表示 | 目の前に浮かぶ **3Dアイテム表示（`ItemDisplay`・大きめスケール・ゆっくり上下にふわふわ）**。① 景品アイテム → ② エンチャント本 → ③ レベル瓶 の3段階で切り替え、結果では景品アイテムを再表示 |
| レベル溜め | ③ レベルは瓶が浮かんで少し溜めてから（通常0.4秒／高レア0.6秒／最高峰0.9秒）`Lv.<level>` を大きく表示 |
| 下部ボタン | 結果表示後、チャット最下部にクリックボタン `[ 受け取る ]`（`/gacha accept`）／`[ 再抽選 ]`（`/gacha reroll`）。再抽選メニューもチャット下部のクリックボタン `[ 全部 ]` `[ アイテム ]` `[ エンチャ ]` `[ レベル ]` `[ やめる ]`＋費用表示 |
| 見た目・演出 | B-291 の大きな文字3段階開示・ボスバー（`✦ ガチャ抽選中…`→`① アイテム確定`→`② エンチャント確定`→`③ レベル抽選中…`→`③ レベル確定`）・結果タイトル（レア明示）・結果チャット1行・アクションバー・レア別音/パーティクル/実花火は維持。**全画面UI・画面フラッシュ・フェイク・回転デコイなし** |
| 時間 | 通常44／高レア54／最高峰60 ticks（最大3.0秒）。開示 tick: アイテム8（0.4秒）／エンチャント17（0.85秒）／レベル溜め開始26（1.3秒）／レベル確定 通常34（1.7秒）・高レア38（1.9秒）・最高峰44（2.2秒）／結果 tick 43/53/59（2.15/2.65/2.95秒） |
| 不変 | 抽選確率・価格・天井・景品・チケット消費/台帳・再抽選料金/回数・受取確定・`/gacha resume` 再開契約・Companion画面/プロトコル・既存 `/gacha claim`（保留景品受取） |

## 2. ゴール / 非ゴール

### ゴール
- チェストGUIを廃止し、大きな浮遊3Dアイテム＋大きな文字で「何を引いたか」が一目で分かる。
- レベル段階に短い溜め（瓶の浮遊・上昇音・ボスバー `③ レベル抽選中…`）を入れてから `Lv.<level>` を出す。
- チャット下部のクリックボタンから受取・再抽選メニュー・再抽選実行・やめるが確実に動く。
- 既存の抽選/受取/再抽選/中断・再開・台帳・B-279/B-290/B-291 の非破壊契約を維持。
- `b290-held-ticket-reel` と `b248-gacha-ticket-pity`（再抽選経路）のライブ検証を新UIへ追随。

### 非ゴール
- 抽選ロジック・確率・価格・天井・景品・台帳スキーマ・再抽選料金・Companion 画面/プロトコル変更。
- 実クライアント用の独自HUD/全画面UI追加（今回はバニラ画面＋サーバー側3D表示＋チャットクリックボタン）。
- 既存 `/gacha pull` の抽選内容・経済処理の変更（プレゼンテーションのみ新方式へ統一）。

## 3. 実装概要（詳細は設計メモ）

### 3.1 `GachaReelCeremony`（純ロジック）
- `Timeline` を `itemReveal / enchantReveal / levelTease / levelReveal / finishTick` に再定義。不変条件 `0 <= itemReveal < enchantReveal < levelTease < levelReveal < finishTick < totalTicks <= 60`。
- 溜め文言 `LEVEL_TEASE_TITLE = "…"` / `LEVEL_TEASE_BAR = "③ レベル抽選中…"`、コマンド定数 `CMD_ACCEPT` / `CMD_REROLL` / `CMD_REROLL_CANCEL` / `rerollCommand(mode)`、浮遊の純関数 `displayBobOffset(tick)`（振幅 `0.10`・周期28tick）・`DISPLAY_SCALE = 2.2f` を追加。既存の3段階/結果文言・色・花火数・チャット1行は維持。

### 3.2 `GachaReelGui`（チェストGUI廃止・浮遊表示・チャット操作）
- インベントリを**一切開かない**。`Map<UUID, ActiveReveal>` でプレイヤーごとの状態（Phase / rarity / timeline / bossBar / ItemDisplay / task / 各開示フラグ）を管理。
- 1 tick タスクで: ボスバー進捗・開示 tick（アイテム/エンチャント/レベル溜め/レベル確定）・`ItemDisplay` の追従と上下浮遊（`displayBobOffset`）・結果 tick で `finishReveal`（`GachaFx.revealHeldTicket` ＋ `sendResultActions`）。
- 浮遊表示は `ItemDisplay`（`setPersistent(false)`・`setGravity(false)`・`Billboard.CENTER`・スケール2.2）をプレイヤー前方約2.1ブロック・目線下へ配置し、毎tick正弦波で上下にふわふわ＋プレイヤーに追従。段階ごとに表示アイテムを 景品→エンチャント本→経験値瓶→結果で景品 に切替。`RuntimeException` は握って文字/チャット演出は継続。
- 結果後はチャット下部にクリックボタン `[ 受け取る ]`（`/gacha accept`）＋（再抽選可能時のみ）`[ 再抽選 ]`（`/gacha reroll`）を送信。答えられない/古いボタンは安全に拒否メッセージ。
- 再抽選メニュー: チャット下部にヘッダ＋ `[ 全部 ] [ アイテム ] [ エンチャ ] [ レベル ] [ やめる ]` クリックボタン（各 hover に説明・費用、下に費用1行）。選択で `pullService.requestReroll(player, mode)`（既存課金/確定処理をそのまま利用）、失敗時は既存 `backToReveal` 経由で結果ボタンを再送。
- `accept` / `showRerollMenu` / `selectReroll` / `cancelReroll` / `onPlayerQuit` / `cleanupAll` を実装。既存 public シグネチャ `open(Player, Session)` / `backToReveal(Player)` / `replayAfterReroll(Player, Session)` は維持（`GachaPullService` 非編集）。
- 結果後の浮遊表示は一定時間（15秒）または受取/再抽選/退出/無効化で確実に削除。phase は受取可能な限り保持し、チャットボタン操作を継続可能にする。
- 旧インベントリ用 `Holder` / スロット定数 / クリック描画 / `spinItem` 等は撤去。

### 3.3 `GachaFx`
- `heldLevelTease(Player, Rarity)` を追加（アメジストチャイム＋低音＋小さなEND_ROD、null/offline安全）。`revealHeldTicket` 等は B-291 のまま（`Particle.FLASH` なし）。

### 3.4 `GachaCommand` / `GachaReelGuiListener` / `FuguGachaPlugin` / `plugin.yml`
- `/gacha accept`: 結果が確定可能なら演出の後始末→`pullService.finalizeSession(player)`。
- `/gacha reroll [full|item|enchant|level|cancel]`: 引数なしでメニュー送信、引数ありで再抽選実行/キャンセル（`REROLL_PICK` 相のみ実行許可・費用は既存計算）。
- 旧 3/4 引数 `GachaCommand` コンストラクタは互換維持し、plugin からは `reelGui` を渡す 5 引数版を使用。タブ補完・usage 更新。
- `GachaReelGuiListener` はインベントリイベントを廃し、`PlayerQuitEvent` で `reelGui.onPlayerQuit` を呼ぶライフサイクルリスナーへ。`FuguGachaPlugin.onDisable` で `reelGui.cleanupAll()` を呼び、浮遊エンティティ/タスク/ボスバーの残留を防ぐ。

### 3.5 ライブシナリオ
- `b290-held-ticket-reel.mjs`: ウィンドウ/スロット/クリック検証を撤去し、右クリック→**チェストウィンドウが開かないこと**→チャット結果＋`受け取る`/`再抽選` ボタン観測→`/gacha accept` 受取→チケット消費/景品確認。レベル溜め・ボスバー段階観測を記録。`/gacha reroll`→`/gacha reroll full`→新しい結果→`/gacha accept` の再抽選経路、`/gacha resume` 再開経路も検証。
- `b248-gacha-ticket-pity.mjs`: B248-11 の再抽選検証をウィンドウクリックからチャットボタン相当のコマンド（`/gacha reroll`→`/gacha reroll full`→結果待ち→`/gacha accept`）へ更新。台帳 version / reroll_used / session 行削除の検証は維持。

## 4. 検証計画

1. **単体**: `:fugu-gacha:cleanTest :fugu-gacha:test --no-daemon` 全実行（`GachaReelCeremonyTest` / `GachaFxTest` 更新）。結果を `docs/audits/2026-12-19-B-292-unit-tests-summary.txt` に保存。
2. **独立パトロール 4 体**（Ember×3＋Savant×1、Read-Only）＋パトロール後差分再確認。
3. **ライブ実機（slot-3 または空きスロットを予約・2 回連続）**: `stage-prod-26.2.ps1` で `FuguGacha.jar` 配備。`b290-held-ticket-reel` **2 回連続 PASS**（チェストUI非表示・チャットボタン・受取・再抽選・resume・legendary 約2.95秒・Paperログに `gacha reel tick failed` なし）。回帰 `b175-gacha-reborn-core` **2 回連続 PASS**、`b248-gacha-ticket-pity` **1 回 PASS**（slot-3 の既存 `gacha-ledger.db` が凍結状態でブロックする場合はバックアップを Temp に保存して初期化し、その旨を記録）。証跡を `docs/audits/2026-12-19-B-292-evidence/` に保存。
4. **プレビュー**: 新演出（チェストUIなし・大きな浮遊アイテム・レベル溜め・下部クリックボタン）の仕様再現 HTML/WebM/WebP/GIF/静止画を `C:\Users\12100f\Desktop\b292-held-ticket-floating\` に作成（実機キャプチャではない旨を明記）。
5. **ドキュメント / 統合**: 計画書 `CLOSED`、`docs/audits/2026-12-19-B-292-verification.md`、`main` 統合後に `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新。
6. **保護対象**: 本番・`pins.json`・本番 DB・`secrets/`・人 OP 名は非接触。

## 5. 完了結果

- **単体**: `:fugu-gacha:cleanTest :fugu-gacha:test --no-daemon` **53 suites / 409 tests / failures 0 / errors 0 / skipped 0**。
- **独立パトロール**: 4 体（Ember×3＋Savant×1）初回 A/D PASS・B/C FAIL（P1×2・P2×3）→全修正。修正後再確認 **PASS（P0/P1/P2=0）**。
- **ライブ実機（slot-3）**: `b290-held-ticket-reel` **2 回連続 PASS**（各 6/6・`fuguOrViaErrorCount=0`。チェスト非表示・チャットボタン/再抽選メニュー/再抽選後は受け取るのみ・legendary 3033ms/2975ms・resume新規bossbar再作成・bossbar全段階・`itemDisplay=true`・Paperログ警告0）。`b175-gacha-reborn-core` **2 回連続 PASS**（各 7/7）。`b248-gacha-ticket-pity` は slot-3 の既存 `gacha-ledger.db` 凍結状態（`WIN_TRANSFER_FAILED_FROZEN` 等）により環境要因で未実行（初期化試行は fail-closed→バックアップ復元、変更外・b248シナリオは更新済みで `node --check`/レビュー済み）。
- **プレビュー**: 仕様再現の HTML/WebM/WebP/GIF/静止画を `C:\Users\12100f\Desktop\b292-held-ticket-floating\` に作成（実機キャプチャではない）。
- **未検証**: 実クライアントでの浮遊3Dアイテムの見え方・音の聴感・チャットボタンの実クリック・手触り（ユーザー実機確認）。Visual QA 未実施。b248 ライブ未実行。
- **保護**: 本番・`pins.json`・本番 DB・`secrets/`・人 OP 名は未接触。
- **詳細**: [2026-12-19-B-292-verification.md](../audits/2026-12-19-B-292-verification.md) / [証跡](../audits/2026-12-19-B-292-evidence/)。
- **main 統合**: merge `875fbab2`（2026-12-19、基準 main `409ba3a6`。B-282 取り込み後の main `0ccb4d27` へ `--no-ff` クリーン統合、main 取り込み後 `:fugu-gacha:test` 53 suites / 409 tests PASS）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新済み。
