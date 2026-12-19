# B-292 設計メモ: チェストUI廃止・大アイテム浮遊＋下部クリックボタン

- 作成日: 2026-12-19
- 計画書: [B-292-GACHA-HELD-TICKET-FLOATING-REVEAL.md](../batches/B-292-GACHA-HELD-TICKET-FLOATING-REVEAL.md)
- 対象: `fugu-gacha`（`GachaReelCeremony`, `GachaReelGui`, `GachaFx`, `GachaCommand`, `GachaReelGuiListener`, `FuguGachaPlugin`, `plugin.yml`, 各テスト）、`distribution/live-test/scenarios/b290-held-ticket-reel.mjs` / `b248-gacha-ticket-pity.mjs`

## 1. ユーザー確定と方針

- ユーザー要望: 「チェストUIを消してアイテムをもう少し大きくしてふわふわさせる感じ」
- 質問回答: 「廃止して、下部にボタンを」／「三段階を採用しつつ、最後のレベルのところだけちょっとためてだして」
- 方針:
  - 27スロットのチェストGUIを**完全に廃止**（インベントリを開かない）。
  - 演出の主役は「画面中央の大きな文字」＋「目の前に浮かぶ大きな3Dアイテム（上下にふわふわ）」。
  - ① 景品アイテム → ② エンチャント本 → ③ 経験値瓶 の3段階。③ は瓶を浮かべて短く溜めてから `Lv.<level>` を表示。
  - 受取/再抽選はチャット下部のクリックボタン（`/gacha accept`・`/gacha reroll` 系コマンド）で行う。
  - 全レアリティ通常画面のまま。全画面UI・画面フラッシュ・フェイク・回転デコイは使わない。
  - 抽選・確率・価格・天井・景品・消費/台帳・再抽選料金/回数・確定処理は既存 `GachaPullService` をそのまま利用（当バッチでは `GachaPullService.java` を編集しない）。

## 2. タイムライン（`GachaReelCeremony`）

| 区分 | 条件 | totalTicks | itemReveal | enchantReveal | levelTease | levelReveal | finishTick | 結果表示 |
|---|---|---:|---:|---:|---:|---:|---:|---|
| 通常 | DIRT〜RARE（EPIC未満かつ upside/pity/freeSpin なし） | 44 | 8 | 17 | 26 | 34 | 43 | 約2.15秒 |
| 高レア | EPIC以上 または upside/pity/freeSpin あり（最高峰を除く） | 54 | 8 | 17 | 26 | 38 | 53 | 約2.65秒 |
| 最高峰 | LEGENDARY以上 または EPIC以上かつ upside | 60 | 8 | 17 | 26 | 44 | 59 | 約2.95秒 |

- 1 tick = 50ms。不変条件 `0 <= itemReveal < enchantReveal < levelTease < levelReveal < finishTick < totalTicks <= 60`。
- 溜め時間（`levelReveal - levelTease`）: 通常 8 tick（0.4秒）／高レア 12 tick（0.6秒）／最高峰 18 tick（0.9秒）。
- `levelReveal` から結果までの `Lv` 表示: 通常 9 tick（0.45秒）／高レア・最高峰 15 tick（0.75秒）。
- `dramatic = totalTicks >= 54`（停止音の強めフラグ）。`fanfareBeats` / `particleBurst` は既存どおり。
- `Timeline` record: `rarity, upside, pityForced, freeSpin, totalTicks, itemReveal, enchantReveal, levelTease, levelReveal, finishTick, dramatic, fanfareBeats, particleBurst`。

### 2.1 文言・色・定数

- 開封タイトル: `✦ ガチャ開封 ✦`（GOLD） / `<レア和名>チケット 1枚`（WHITE）、Title.Times 100/200/100ms（0.4秒）。
- ボスバー: `✦ ガチャ抽選中…` → `① アイテム確定` → `② エンチャント確定` → `③ レベル抽選中…` → `③ レベル確定` → 終了で非表示。色は `bossBarColor(rarity)`、文字は `titleColor(rarity)`。
- 3段階タイトル（Title.Times 80/280/90ms＝0.45秒。ただしレベル確定は 100/280/100ms）:
  - ① 値 = 景品和名（WHITE）、副題 = `① アイテム`（GOLD）
  - ② 値 = エンチャント和名（AQUA）、副題 = `② エンチャント`（GOLD）
  - ③ 溜め: 値 = `…`（`LEVEL_TEASE_TITLE`、GOLD）、副題 = `③ レベル`（GOLD）、Title.Times 100/500/150ms
  - ③ 確定: 値 = `Lv.<level>`（GOLD）、副題 = `③ レベル`（GOLD）
- 結果タイトル/サブタイトル/チャット1行/色/花火/ファンファーレ/パーティクルは B-291 のまま:
  - `resultTitle`: `pityForced && upside` → `<レア> 天井発動・上振れ！`、`pityForced` → `<レア> 天井発動！`、`upside` → `<レア> 上振れ！`、それ以外 `<レア> 開封！`
  - `resultSubtitle`: `<景品> ／ <エンチャ> Lv.<level>`（無料スピン時末尾 ` ／ 無料スピン`、48文字上限）
  - `resultChatLine`: `✦ <結果タイトル> ／ <結果サブタイトル>`（96文字上限）
- 新規定数・純関数:
  - `LEVEL_TEASE_TITLE = "…"`、`LEVEL_TEASE_BAR = "③ レベル抽選中…"`
  - `DISPLAY_SCALE = 2.2f`（浮遊3Dアイテムのスケール）
  - `DISPLAY_BOB_AMPLITUDE = 0.10`（ブロック）、`DISPLAY_BOB_PERIOD_TICKS = 28`
  - `displayBobOffset(int tick)`: `Math.sin(tick * 2π / 28) * 0.10`（周期28tick、tick0=0、範囲±0.10）
  - `CMD_ACCEPT = "/gacha accept"`、`CMD_REROLL = "/gacha reroll"`、`CMD_REROLL_CANCEL = "/gacha reroll cancel"`、`rerollCommand(GachaRerollMode mode)` → `"/gacha reroll " + mode.name().toLowerCase(Locale.ROOT)`（null は `CMD_REROLL`）
- 既存の `Step` enum・`stepTitle` / `stepLabel` / `stepBarText` / `stepValueColor` / `stepLabelColor` / `openingSubtitle` / `rarityLabelPlain` / `titleColor` / `bossBarColor` / `resultTitleColor` / `resultSubtitle` / `resultChatLine` / `isEpicOrAbove` / `fanfareBeats` / `particleBurst` / `fireworkCount` / `fireworkRgb` / `progress` は維持。

## 3. `GachaReelGui`（チェストUI廃止）

### 3.1 構造
- `public final class GachaReelGui`（クラス名は維持。`GachaPullService` から `open` / `backToReveal` / `replayAfterReroll` を呼ばれるためシグネチャ不変）。
- インベントリ・`InventoryHolder`・スロット定数・クリック描画・`spinItem`・デコイ・`TITLE` は撤去。
- `Map<UUID, ActiveReveal> active = new ConcurrentHashMap<>();`
- 内部 `enum Phase { SPINNING, REVEALED, REROLL_PICK }`。
- `ActiveReveal`（inner class）: `playerId`, `phase`, `rarity`, `timeline`, `bossBar`, `ItemDisplay display`, `BukkitTask task`, `int tick`, `boolean itemRevealed/enchantRevealed/levelTeased/levelRevealed/finished`, `int finishAtTick = -1`。
- `public GachaReelGui(JavaPlugin plugin, GachaPullService pullService)` 維持。

### 3.2 浮遊3Dアイテム（`ItemDisplay`）
- アイテム表示位置: 毎tickプレイヤーの水平向き（`location.getDirection()` のY=0正規化、ゼロならYawから算出）へ約 `2.1` ブロック進んだ位置、目線の少し下（目線Y − 0.15）。さらに `GachaReelCeremony.displayBobOffset(tick)` をYに加算。
- `world.spawn(location, ItemDisplay.class, d -> {...})`:
  - `setPersistent(false)`, `setInvulnerable(true)`, `setGravity(false)`
  - `setBillboard(Display.Billboard.CENTER)`（常にプレイヤー側を向く）
  - `setItemStack(stack)`
  - `setTransformation(new Transformation(new Vector3f(0,0,0), new Quaternionf(), new Vector3f(scale,scale,scale), new Quaternionf()))`、scale = `DISPLAY_SCALE` (2.2f)
  - 任意で PDC マーカー（例: `fugu:gacha_reveal_display` = BYTE 1）を付与。
- 段階ごとの表示アイテム:
  - ITEM（itemReveal）: 景品アイテム（`session.prize()` の clone、null/不可なら `session.materialName()` の `ItemStack`、失敗時 `PAPER`）
  - ENCHANT（enchantReveal）: `Material.ENCHANTED_BOOK`
  - LEVEL（levelTease 以降の確定まで）: `Material.EXPERIENCE_BOTTLE`
  - 結果（finishTick）: 景品アイテムに戻す
- 毎tick更新（`tick` タスク内）: プレイヤーオンライン確認 → 別ワールドまたは `display == null || !display.isValid()` なら旧 display を除去して再スポーン → 位置を `teleport`。`RuntimeException` は握って演出継続（display なしでもタイトル/チャットは動く）。
- クリーンアップ: 受取・再抽選リプレイ・退出・`cleanupAll()`（plugin disable）・結果後 300 ticks（15秒）経過で display を除去（受取/再抽選の状態は保持）。タスクも不要になったら cancel。
- 演出の追加: レベル溜め開始時に `GachaFx.heldLevelTease(player, rarity)`（プレイヤー位置+1に小さな `END_ROD` 8個、try/catch）。溜め中は `tickSpin` の上昇クリック音が継続。

### 3.3 tick 処理（1 タスク / 1 tick）
- `open(player, session)`:
  - null/offline は即 return。既存 active があれば完全クリーンアップしてから新規 `ActiveReveal` を作成・登録。
  - `startPresentation`: フラグ初期化、`showOpening`（OPENING_TITLE/GOLD＋openingSubtitle/WHITE、Times 100/200/100ms、ボスバー `✦ ガチャ抽選中…` progress 0）、`runTaskTimer(plugin, tickHandler, 0L, 1L)`。
- `replayAfterReroll(player, session)`: 既存 active を完全クリーンアップ（タスク・display・bossbar）→ `startPresentation` を新セッションで実行。
- tick ハンドラ:
  - まず `active.get(playerId) != state` なら自分のタスク/bossbar/display だけ後始末して return。次にプレイヤーが offline なら `cleanupActive` で停止・クリーンアップ。
  - `t = state.tick++`。
  - `Phase.SPINNING` のとき（try/catch RuntimeException、失敗時は `gacha reel tick failed: ...` WARN＋`finishReveal` フォールバック）:
    - `updateBarProgress(player, state, t+1, totalTicks)`
    - 2 tick ごとに `GachaFx.tickSpin(player, t, totalTicks)`
    - `t >= itemReveal && !itemRevealed`: フラグ、display=景品、`GachaFx.stopReel(player, 0, dramatic)`、`showStepTitle(ITEM, ...)`、`applyStageBar(ITEM)`
    - `t >= enchantReveal && !enchantRevealed`: フラグ、display=ENCHANTED_BOOK、`stopReel(player,1,dramatic)`、`showStepTitle(ENCHANT, ...)`、`applyStageBar(ENCHANT)`
    - `t >= levelTease && !levelTeased`: フラグ、display=EXPERIENCE_BOTTLE、`GachaFx.heldLevelTease(player, rarity)`、溜めタイトル（`…` / `③ レベル`、Times 100/500/150ms）、ボスバー `③ レベル抽選中…`
    - `t >= levelReveal && !levelRevealed`: フラグ、`stopReel(player,2,dramatic)`、`showStepTitle(LEVEL, ...)`（`Lv.<level>` / `③ レベル`、Times 100/280/100ms）、ボスバー `③ レベル確定`
    - `t >= finishTick && !finished`: `finishReveal(player, state, session)`（後述）。`state.finished=true`, `state.finishAtTick=t`。display が無ければタスク停止、あれば bobbing 継続のためタスク維持。
  - `Phase.REVEALED` / `REROLL_PICK` のとき: display があれば追従＋bobbing 更新のみ（bossbar は出さない）。`finishAtTick >= 0 && t >= finishAtTick + 300` で display 除去＋タスク停止（active 状態は保持）。
- `finishReveal(player, state, session)`:
  - `phase = REVEALED`、`hideBossBar`、`pullService.sessions().markRevealed(uuid)`、最新セッション取得（null なら `session.withRevealed(true)`）、display を景品アイテムへ切替、`GachaFx.revealHeldTicket(player, latest, plugin)`、`sendResultActions(player, latest)`。
- `showOpening` / `showStepTitle` / ボスバー更新はすべて try/catch (RuntimeException ignored) で装飾フォールバック。

### 3.4 結果後の操作（チャット下部クリックボタン）
- `sendResultActions(Player, Session)`:
  - 1行目: `Component.text("操作: ", NamedTextColor.GRAY)` ＋ `[ 受け取る ]`（GREEN・BOLD、`ClickEvent.runCommand(GachaReelCeremony.CMD_ACCEPT)`、hover `クリックで確定付与`）＋ `  ` ＋ 再抽選可能（`pullService.rerollEnabled() && !session.rerollUsed()`）なら `[ 再抽選 ]`（LIGHT_PURPLE・BOLD、click `/gacha reroll`、hover `全部 or 1本を引き直す（この開封で1回のみ）`）。
  - `player.sendMessage(...)` で送信。
- `showRerollMenu(Player)`:
  - 検証: player null → return。`session = pullService.sessions().get(uuid)` が null なら「再抽選できる結果がありません」。`active` が `SPINNING` なら「抽選中です…お待ちください」。`!pullService.rerollEnabled()` なら「再抽選は無効です」。`session.rerollUsed()` なら「この開封ではもう再抽選できません」。`pullService.isRerolling(uuid)` なら return。
  - `active.phase = REROLL_PICK`（active が null でも session が revealed なら軽量 `ActiveReveal` を作って登録してよい）。
  - チャット送信:
    - ヘッダ: `再抽選する項目を選択（この開封で1回のみ）`（GOLD）
    - ボタン行: `[ 全部 ]`（LIGHT_PURPLE, click `/gacha reroll full`, hover 全部を引き直す＋費用） `[ アイテム ]`（WHITE, click `/gacha reroll item`） `[ エンチャ ]`（AQUA, click `/gacha reroll enchant`） `[ レベル ]`（GOLD, click `/gacha reroll level`） `[ やめる ]`（RED, click `/gacha reroll cancel`, hover 再抽選せず結果に戻る）
    - 費用行（GRAY）: `費用: 全部 <cost> ／ アイテム <cost> ／ エンチャ <cost> ／ レベル <cost>`。`pullService.rerollCosts().formatCoin(pullService.rerollCostMinor(rarity, mode))` を使用。
- `accept(Player)`（`/gacha accept` から）:
  - player null return。`active != null && active.phase == SPINNING` → 「まだ抽選中です…お待ちください」。`pullService.isRerolling(uuid)` → 「再抽選を処理中です…お待ちください」。
  - `session = sessions().get(uuid)` が null または `!session.revealed()` → 「受け取れる結果がありません」。
  - `cleanupActive(playerId, player)`（タスク停止・bossbar hide・display remove・map から削除）→ `pullService.finalizeSession(player)`。
- `cancelReroll(Player)`（`/gacha reroll cancel` から）:
  - player/pullService null は return。active が null または `phase != REROLL_PICK` なら状態を変更せず「再抽選メニューは開いていません」を送って return（SPINNING 中・古いボタン・二重クリック対策）。`pullService.isRerolling` なら「再抽選を処理中です…お待ちください」で return。正常時のみ `phase = REVEALED`、`hideBossBar`、`sendResultActions(player, session)` 再送、`再抽選をやめました`（GRAY）を送信。
- `selectReroll(Player, GachaRerollMode)`（`/gacha reroll <mode>` から）:
  - player/mode null return。session が null/!revealed なら「再抽選できる結果がありません」。`isRerolling` なら「再抽選を処理中です…お待ちください」。
  - active が null または `phase != REROLL_PICK` → 「先に /gacha reroll で再抽選メニューを開いてください」。
  - `!rerollEnabled()` / `session.rerollUsed()` は案内メッセージを出して `backToReveal` 相当。
  - `pullService.requestReroll(player, mode)` を呼ぶ（成功時は `replayAfterReroll`、失敗時は `backToReveal` が `GachaPullService` から呼ばれる）。
- `backToReveal(Player)`:
  - active が `SPINNING` のときは降格せず return。active があれば `phase = REVEALED`、bossbar hide。session が revealed なら `sendResultActions(player, session)` を再送。
- `onPlayerQuit(Player)` / `cleanupAll()`: 上記クリーンアップを実行（session は durable のため削除しない）。`hideBossBar` は player null/offline でも NPE しない。
- `rarityOf(Session)` / `timelineOf(Session)` は維持。

## 4. `GachaFx`

- 追加: `heldLevelTease(Player player, GachaTicketItems.Rarity rarity)`（null/offline は no-op）: `block.amethyst_block.chime`（0.65, 1.05）、`block.note_block.bass`（0.5, 0.7）、小さな `END_ROD` パーティクル（player位置+1、count 8、spread 0.4/0.5/0.4）。
- 既存 `revealHeldTicket`（B-291 実装: 結果チャットを先に送信、showTitle try/catch、FLASH なし、花火・ファンファーレ・アクションバー・パーティクル）は変更なし。
- `tickSpin` / `stopReel` 等は不変。`heldFakeout` は存在しないまま。

## 5. `GachaCommand` / `GachaReelGuiListener` / `FuguGachaPlugin` / `plugin.yml`

- `GachaCommand`:
  - `private final GachaReelGui reelGui;`（null 許容）。既存 3 引数・4 引数コンストラクタは互換維持（`reelGui = null`）。5 引数コンストラクタ `(GachaPullService, GachaResourcePackService, GachaMenuGui, GachaCompanionBridge, GachaReelGui)` を追加し plugin から使用。
  - `case "accept"`: プレイヤー限定・reelGui null なら利用不可メッセージ・`reelGui.accept(player)`。
  - `case "reroll"`: プレイヤー限定・reelGui null なら利用不可。`args.length <= 1` → `showRerollMenu(player)`。`args[1]` が `full/item/enchant/level` → `selectReroll(player, mode)`。`cancel` または `やめる` → `cancelReroll(player)`。それ以外は使い方メッセージ（`/gacha reroll [full|item|enchant|level|cancel]`）。
  - 既定 usage / Tab 補完の先頭候補に `accept`, `reroll` を追加（reroll の第2引数候補 `full,item,enchant,level,cancel`）。
  - `plugin.yml` の `usage` に `accept|reroll` を追記。
- `GachaReelGuiListener`:
  - インベントリのクリック/ドラッグ/クローズ処理を撤去し、`GachaReelGuiListener(GachaReelGui reelGui)` で `PlayerQuitEvent` → `reelGui.onPlayerQuit(event.getPlayer())` を実行。
- `FuguGachaPlugin`:
  - `GachaReelGui reelGui` をフィールド化（または onDisable から参照可能に）し、`new GachaReelGuiListener(reelGui)` 登録、`new GachaCommand(pullService, resourcePackService, gachaMenu, gachaBridge, reelGui)` に変更。
  - `onDisable` で `SlotFx.cleanupAll()` の近くで `if (reelGui != null) reelGui.cleanupAll();` を実行。

## 6. テスト・ライブシナリオ

### 6.1 単体
- `GachaReelCeremonyTest`: 新 Timeline 値/不変条件（通常44: 8/17/26/34/43、高54: 8/17/26/38/53、最高峰60: 8/17/26/44/59）、`LEVEL_TEASE_TITLE`/`LEVEL_TEASE_BAR`、`displayBobOffset`（tick0=0・振幅上限・周期28）、`DISPLAY_SCALE`、`CMD_ACCEPT`/`CMD_REROLL`/`CMD_REROLL_CANCEL`/`rerollCommand`、既存の3段階/結果文言・色・数値・上限・拒否ケースを維持・更新。
- `GachaFxTest`: `heldLevelTease(null, ...)` の null 安全を追加。
- `:fugu-gacha:test` 全 PASS。

### 6.2 `b290-held-ticket-reel.mjs`
- ウィンドウ待ち/スロット/クリック/閉じて中断の処理を撤去。
- 検証ステップ:
  1. FuguGacha 稼働確認
  2. 参加＆サバイバル準備（`fugubot1`）
  3. common 手持ち開封（右クリック→**チェストウィンドウが開かない**→結果チャット/`受け取る`・`再抽選` ボタン観測→`/gacha accept`→チケット消費・景品確認）
  4. common 再抽選（`fugujobs grant fugubot1 20000`→右クリック→結果/ボタン→`/gacha reroll` メニュー（`全部`/`やめる`等）→`/gacha reroll full`→新しい結果/ボタン（再抽選後は再抽選ボタンなし）→`/gacha accept`→消費・景品確認）
  5. legendary 手持ち開封（右クリック→結果チャット（`レジェンダリー`）・ボタン観測・結果までの経過時間が約2.9〜3.0秒相当であること→`/gacha accept`→消費・景品確認）
  6. `/gacha resume` 再開（右クリック→ボスバー/演出開始後に `/gacha resume`→結果/ボタン→`/gacha accept`→消費・景品確認。Mineflayer で不安定なら note でなく明示的に判定できる最小構成にする）
- ボスバー観測（`抽選中`・`① アイテム確定`・`② エンチャント確定`・`③ レベル抽選中…`・`③ レベル確定`）は観測できた場合記録し、Mineflayer で観測不能でもスロットではなくチャット結果/ボタン/受取で判定する旨を note。`item_display` エンティティが見えれば note 記録（FAIL にしない）。
- `finally` で `clear` と `bot.quit`。budget 5 分。

### 6.3 `b248-gacha-ticket-pity.mjs`（B248-11 再抽選経路のみ）
- ウィンドウ/スロットクリックを廃止し、`/gacha pull` 後にチャットの結果＋`受け取る`/`再抽選` ボタンを待つ→ `versionBefore` 取得→ `/gacha reroll` → メニュー（`全部`・`やめる`）待ち→ `/gacha reroll full` → 台帳の version 増加/`reroll_used=1` を既存ポーリングで確認→ 新しい結果＋`受け取る` 待ち→ `/gacha accept` → 既存の session 行削除確認、へ置換。
- 既存のエラー詳細・DB ポーリング・note 文言は可能な限り維持。他のステップ（open10/pity 等）は変更しない。
- チェストウィンドウが開かないことも確認（`bot1.currentWindow == null`、開いたら close して FAIL ではなく明示エラー）。

## 7. プレビュー（仕様再現）

- チェストUIなし。画面中央に大きな浮遊アイテム（約140〜170px、ゆっくり上下にふわふわ）。3段階（景品→エンチャ本→レベル瓶）＋レベル溜め（瓶が光/脈動、ボスバー `③ レベル抽選中…`、`…`/`③ レベル` タイトル）→ `Lv.` 表示 → 結果（景品を再表示、レア色タイトル、花火/パーティクル）。
- 下部（チャット欄）に結果1行とクリックボタン `[ 受け取る ]` `[ 再抽選 ]`（再抽選メニューのボタン例も1カット）を表示。
- 実機キャプチャではなく仕様再現である旨を明記。WebM/WebP/GIF/HTML/主要PNG を `C:\Users\12100f\Desktop\b292-held-ticket-floating\` に出力。
