# B-291 設計メモ: 手持ちチケット開封演出のわかりやすさ重視リニューアル

- 作成日: 2026-12-19
- 計画書: [B-291-GACHA-HELD-TICKET-CLARITY.md](../batches/B-291-GACHA-HELD-TICKET-CLARITY.md)
- 対象: `fugu-gacha`（`GachaReelCeremony`, `GachaReelGui`, `GachaFx`, 各テスト）、`distribution/live-test/scenarios/b290-held-ticket-reel.mjs`

## 1. ユーザー確定と方針

- B-290 のチェスト内リール演出・フェイク・花火/フラッシュ路線はユーザーに「そういう方向じゃない」と判断された。
- 新方針は **「大きな文字で3段階開示」**。チェストUIの見た目に縛られず、**景品名・エンチャント名・レベル**を画面中央の大きな文字で順に読ませる。
- **全レアリティで通常画面のまま**（Companion 全画面演出に切り替えない）。**`Particle.FLASH` 等の画面フラッシュも使わない**。高レアの強調はレア色・音・パーティクル・実花火（プレイヤー周辺）のみ。
- 曖昧なフェイク（`…何かが光っている…！` / `✦ 昇格!! ✦`）と回転デコイは撤去。
- 既存の抽選・台帳・再抽選・受取・中断/再開・スロット番号契約は不変。

## 2. タイムライン（`GachaReelCeremony`）

| 区分 | 条件 | totalTicks | itemStop | enchantStop | levelStop | finishTick | 結果表示 |
|---|---|---:|---:|---:|---:|---:|---|
| 通常 | DIRT〜RARE（EPIC未満かつ upside/pity/freeSpin なし） | 44 | 10 | 21 | 32 | 43 | 約2.15秒 |
| 高レア | EPIC以上 または upside/pity/freeSpin あり（最高峰を除く） | 54 | 10 | 21 | 32 | 53 | 約2.65秒 |
| 最高峰 | LEGENDARY以上 または EPIC以上かつ upside | 60 | 10 | 21 | 32 | 59 | 約2.95秒 |

- 不変条件: `0 <= itemStop < enchantStop < levelStop < finishTick < totalTicks <= 60`。
- `dramatic = totalTicks >= 54`（停止音の強めフラグ）。`fanfareBeats` / `particleBurst` は既存どおり。
- 1 tick = 50ms。tick 0 で開封タイトル＋ボスバー、tick 10/21/32 で3段階開示、`finishTick` で結果演出＋受取/再抽選有効化。
- 高レア/最高峰は levelStop(32) から finishTick(53/59) まで約1.05秒/1.35秒の「溜め」（3段階目の表示を保ちつつ、上昇するクリック音・停止音の強さ・パーティクルで盛り上げる）。フェイク文言は出さない。

### 2.1 文言・色（純ロジック）

- 開封タイトル: `✦ ガチャ開封 ✦`（GOLD） / サブ `<レア和名>チケット 1枚`（WHITE）。
- ボスバー: `✦ ガチャ抽選中…` → `① アイテム確定` → `② エンチャント確定` → `③ レベル確定` → 終了で非表示。色は既存 `bossBarColor(rarity)`。
- 3段階タイトル（Title: 値が大、Subtitle: ラベル）:
  - ① 値 = 景品和名（WHITE）、ラベル = `① アイテム`（GOLD）
  - ② 値 = エンチャント和名（AQUA）、ラベル = `② エンチャント`（GOLD）
  - ③ 値 = `Lv.<level>`（GOLD）、ラベル = `③ レベル`（GOLD）
  - Title.Times = 100ms / 350ms / 100ms（表示 0.55秒。次の段階が 11 tick = 0.55秒後に来る）。
- 結果タイトル（`resultTitle(rarity, upside, pityForced)`、装飾 `✦` なしでレアリティを明示）:
  - `pityForced && upside` → `<レア和名> 天井発動・上振れ！`
  - `pityForced` のみ → `<レア和名> 天井発動！`
  - `upside` のみ → `<レア和名> 上振れ！`
  - それ以外 → `<レア和名> 開封！`
  - 色は既存 `resultTitleColor`（GOKUJO=RED / pity=GOLD / それ以外=レア色）。
  - Title.Times = 250ms / 1900ms / 500ms（既存維持）。
- 結果サブタイトル（既存 `resultSubtitle`）: `<景品和名> ／ <エンチャント和名> Lv.<level>`（無料スピン時は末尾 ` ／ 無料スピン`、48文字上限でトリム）。WHITE。
- 結果チャット1行（新規 `resultChatLine`）: `✦ <resultTitle> ／ <resultSubtitle>`（96文字上限で末尾 `…`）。色は結果タイトル色。`upside` のときだけ「上振れ」を含み、天井時は「天井発動」、両立時は「天井発動・上振れ！」（B-279 B-10 の上振れ通知契約を維持しつつ天井優先の従来表示とも整合）。
- アクションバー結果サマリー（既存）: `✦ <レア> <景品> <エンチャ> Lv.<level>`（48文字上限）。
- `Step` enum = `ITEM`, `ENCHANT`, `LEVEL`。純関数:
  - `stepTitle(Step, itemName, enchantName, level)`（null/空白は `？`、24文字上限トリム、LEVEL は `Lv.<max(0,level)>`）
  - `stepLabel(Step)` / `stepBarText(Step)` / `stepValueColor(Step)` / `stepLabelColor(Step)`
  - `resultChatLine(rarity, upside, pityForced, itemName, enchantName, level, freeSpin)`

## 3. `GachaReelGui`

### 3.1 スロット・既存操作（不変）
- 27スロット、定数 `SLOT_ITEM=11`, `SLOT_ENCHANT=13`, `SLOT_LEVEL=15`, `SLOT_CLAIM=22`, `SLOT_REROLL=24`, `SLOT_REROLL_FULL=10`, `SLOT_REROLL_ITEM=12`, `SLOT_REROLL_ENCHANT=14`, `SLOT_REROLL_LEVEL=16`, `SLOT_REROLL_CANCEL=22` は不変。
- `Phase`, `GachaReelGuiListener` のクリック処理、受取/再抽選/中断メッセージ、`showRerollMenu` / `backToReveal` は不変。

### 3.2 表示
- `fillSpinning`: 静的な待機表示。
  - slot11 = `Material.CHEST` / `アイテム…`（GRAY）
  - slot13 = `Material.ENCHANTED_BOOK` / `エンチャント…`（GRAY）
  - slot15 = `Material.EXPERIENCE_BOTTLE` / `レベル…`（GRAY）
  - slot22 = `Material.CLOCK` / `抽選中…`（GRAY）
  - 回転デコイ（`spinItem` / 乱数素材）は撤去。
- `fillDecor`: 空きスロットは `GRAY_STAINED_GLASS_PANE`、四隅（0/8/18/26）は既存 `rarityGlass(rarity)`。茶/黄の市松模様は撤去して落ち着いた見た目に整理。レア色四隅・既存レア色マッピングは維持。
- `paintReveal` は既存どおり結果3枠＋受取＋再抽選＋無料スピン印＋装飾（スロット番号・アイコン名・lore 不変）。
- Holder のフェイク状態（`fakeoutStarted` / `fakeoutUpgraded`）は撤去し、`itemRevealed` / `enchantRevealed` / `levelRevealed` に置換。

### 3.3 tick 処理（`startStaggeredReveal` 内、1 tick 1 タスクのまま）
- 開始: `showOpening`（タイトル `✦ ガチャ開封 ✦` / `<レア>チケット 1枚`、Times 100/300/100ms、ボスバー `✦ ガチャ抽選中…` progress 0）。
- 毎 tick:
  - `holder.phase != SPINNING` なら `cancelTasks` で終了。
  - `updateBarProgress(t+1, totalTicks)`。
  - 2 tick ごとに `GachaFx.tickSpin(player, t, totalTicks)`（既存、上昇ピッチのクリック音）。
  - `t >= itemStop && !itemRevealed`: `paintItem` → `GachaFx.stopReel(player, 0, dramatic)` → 大タイトル（`stepTitle(ITEM,...)` / `① アイテム`）→ ボスバー `① アイテム確定`。
  - `t >= enchantStop && !enchantRevealed`: `paintEnchant` → `GachaFx.stopReel(player, 1, dramatic)` → 大タイトル（エンチャ名 / `② エンチャント`）→ ボスバー `② エンチャント確定`。
  - `t >= levelStop && !levelRevealed`: `paintLevel` → `GachaFx.stopReel(player, 2, dramatic)` → 大タイトル（`Lv.<level>` / `③ レベル`）→ ボスバー `③ レベル確定`。
  - `t >= finishTick`: `finishReveal(player, holder, session)` → `cancelTasks`。
  - 例外時は既存どおり `gacha reel tick failed: ...` を WARN しフォールバック `finishReveal`・タスク停止。
- 停止ごとの `ActionBarOutbox.show("FuguGacha", ... ① アイテム確定！ ...)` は大タイトル・ボスバーと重複するため撤去（結果サマリーのアクションバーは `GachaFx.revealHeldTicket` 側で維持）。
- 大タイトル表示は `try/catch (RuntimeException ignored)` で装飾フォールバック（演出失敗で抽選・受取を止めない）。
- `finishReveal`: `phase=REVEALED` → `hideBossBar` → `markRevealed` → `paintReveal` → `GachaFx.revealHeldTicket(player, latest, plugin)`。旧 `if (latest.upside()) player.sendMessage("§6✦ 上振れ！")` は撤去し、Fx の結果チャット1行に統合（上振れのみ「上振れ！」、天井のみ「天井発動！」、両立時は「天井発動・上振れ！」を含む）。
- `showRerollMenu` / `backToReveal` / `onInventoryClosed` / `cancelTasks` / `hideBossBar` / `replayAfterReroll` の後始末契約は不変（中断時メッセージ＋`clearTitle`＋ボスバー非表示）。

## 4. `GachaFx`

- `revealHeldTicket(player, session, plugin)`:
  - 結果タイトル/サブタイトル（上記）・タイトル時間 250/1900/500ms・レア別効果音・ファンファーレ拍・パーティクル・実花火1〜3発・アクションバー結果サマリーは維持。
  - **`Particle.FLASH` のブロックを完全撤去**（画面フラッシュなし）。
  - `player.sendMessage(Component.text(GachaReelCeremony.resultChatLine(...), color))` を `showTitle` より前に送る（タイトル失敗時も記録が残る）。`showTitle` は try/catch (RuntimeException ignored) で装飾フォールバック。
- `heldFakeout(...)` を撤去。
- `tickSpin` / `stopReel` / `reveal` / `ticketAcquired` / `gokujoWin` / `gokujoMiss` 等は変更しない（`stopReel` は3段階停止で使用継続）。

## 5. テスト計画（単体）

- `GachaReelCeremonyTest` を新仕様へ更新:
  - タイムライン境界: 通常/高レア/最高峰の `totalTicks`（44/54/60）、`itemStop=10`/`enchantStop=21`/`levelStop=32`/`finishTick=43/53/59`、順序不変条件、`dramatic`（>=54）、`MAX_TICKS=60`。
  - 条件分岐: EPIC/LEGENDARY/GOKUJO、upside、pityForced、freeSpin、DIRT〜UNCOMMON。
  - 3段階文言: `stepTitle`（ITEM/ENCHANT/LEVEL、null/空白フォールバック、長文トリム）、`stepLabel`、`stepBarText`、`stepValueColor`、`stepLabelColor`。
  - 結果文言: `resultTitle` がレアリティを明示（通常/上振れ/天井/両立/極上）、`resultSubtitle`、`resultChatLine`（上振れ/天井/両立/無料スピンの包含）、色、`fanfareBeats`/`particleBurst`/`fireworkCount`/`fireworkRgb`/`progress`（`fireworkRgb`・`isEpicOrAbove` は全レアを固定）。
  - フェイク定数が存在しないこと（コンパイルで担保）。
- `GachaFxTest`: `heldFakeout` 参照を除去し、`revealHeldTicket(null,...)`・`tickSpin`・`stopReel` の null 安全と `isEpicOrAbove` を維持。
- `fugu-gacha` 全テスト PASS を確認。

## 6. ライブシナリオ `b290-held-ticket-reel.mjs` 更新

- 3段階停止順（slot11/13/15 の `…` 待機表示→結果表示）・slot22 `抽選中…`→`受け取る`・中断→`/gacha resume`→受取・legendary 完了 ≒2.95秒の確認を維持。
- ボスバー観測: `抽選中` に加え、段階文言（`① アイテム確定` / `② エンチャント確定` / `③ レベル確定`）を `stageBar` として記録。Mineflayer で観測できない場合は note のみ（判定はスロット遷移＋受取）。
- ボスバー残留チェックに `確定` を含む文言も追加。
- フェイク文言（`何かが光っている` / `昇格`）の確認は撤去し、コメントを新仕様へ更新。
