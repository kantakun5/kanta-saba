# B-290 設計メモ: 手持ちチケット右クリック単体引きの3リール演出強化

- 作成日: 2026-12-19
- 計画書: [B-290-GACHA-HELD-TICKET-REEL-JUICE.md](../batches/B-290-GACHA-HELD-TICKET-REEL-JUICE.md)
- 対象: `fugu-gacha`（`GachaFx`, `GachaReelGui`, `GachaReelGuiListener`, 新規 `GachaReelCeremony`）、`distribution/live-test/scenarios/b290-held-ticket-reel.mjs`

## 1. 現状（変更前）
- 手持ちチケットをメインハンドで右クリック → `GachaTicketListener.onUse` → `GachaPullService.pullWithTicket` で1枚消費・抽選確定 → `GachaReelGui.open` が 27 スロットチェストGUIを表示。
- 演出は `startStaggeredReveal` の 36 ticks（約1.8秒）のみ。2 tick ごとにデコイを差し替え、tick 16/26/36 の3回停止して `GachaFx.tickSpin`/`stopReel` の簡易音を鳴らし、最後に `GachaFx.reveal` の単音と上振れ時のみチャット「✦ 上振れ！」。
- ボスバー・タイトル・停止ごとのパーティクル・レア別ファンファーレ・フェイク昇格は無い。バニラ素材のチェストUIなので、既存スロット/クリック契約は維持しつつ演出層だけを厚くする。

## 2. 演出タイムライン（`GachaReelCeremony` 純ロジック）

`GachaReelCeremony.timelineFor(Rarity rarity, boolean upside, boolean pityForced, boolean freeSpin)` が返す `Timeline`:

| 区分 | 条件 | totalTicks | itemStop | enchantStop | fakeoutStart | fakeoutUpgrade | levelStop | 長さ |
|---|---|---:|---:|---:|---:|---:|---:|---|
| 通常 | DIRT〜RARE（EPIC未満かつ upside/pity/freeSpin なし） | 44 | 16 | 28 | -1 | -1 | 43 | 約2.2秒 |
| 高レア | EPIC以上 または upside/pity/freeSpin あり（最高峰を除く） | 54 | 16 | 28 | 36 | -1 | 53 | 約2.7秒 |
| 最高峰 | LEGENDARY以上/GOKUJO または EPIC以上かつ upside | 60 | 16 | 28 | 36 | 44 | 59 | 約3.0秒 |

- 不変条件: `0 <= itemStop < enchantStop < fakeoutStart(あれば) < fakeoutUpgrade(あれば) < levelStop < totalTicks <= 60`。`fakeout` は total>=54、`dramatic` は total>=60。
- `fanfareBeats`: 既存 `GachaFx` のレア別拍数（COMMON 2〜GOKUJO 10）を踏襲し、upside は +2、GOKUJO は最大 12。
- `particleBurst`: 低レア 16 / RARE 20 / EPIC 28 / ULTIMATE 32 / LEGENDARY 40 / GODLIKE 44 / MORIMORI 48 / GOKUJO 60 を基準に上振れ +8。
- タイトル色・ボスバー色（Adventure `NamedTextColor` / `BossBar.Color` にマップ可能な純 enum でも良い）:
  - DIRT/POTETO/COMMON: WHITE/GRAY, UNCOMMON: GREEN, RARE: AQUA/BLUE, EPIC: LIGHT_PURPLE/PURPLE, ULTIMATE: DARK_PURPLE/PURPLE, LEGENDARY: GOLD/YELLOW, GODLIKE: DARK_AQUA/BLUE, MORIMORI: GREEN/GREEN, GOKUJO: RED/RED
- 結果タイトル:
  - `GOKUJO`: `✦ 極上開封 ✦`
  - `pityForced`: `✦ 天井発動！ ✦`
  - `upside`: `✦ 上振れ！ ✦`
  - それ以外: `✦ <レア和名> 開封！ ✦`（例: `✦ コモン 開封！ ✦`）
- サブタイトル: `景品和名 ／ エンチャント和名 Lv.<level>`（無料スピン時は末尾に `／ 無料スピン`、長すぎる場合はトリム）。GachaReelGui が `GachaJaNames.materialFromName` / `GachaPullService.enchantComponent` から組み立て、`GachaReelCeremony.resultSubtitle(...)` に渡す。
- フェイク文言: 開始 `…何かが光っている…！` / サブ `まだ終わらない…`、昇格 `✦ 昇格!! ✦` / サブ `大当たりの予感…！`。
- 表示/演出の決定はすべて純関数として単体テストで固定する（Bukkit 非依存）。

## 3. `GachaReelGui` 変更契約

### 3.1 スロット・既存操作（不変）
- 27 スロット、既存の public/package constants（`SLOT_ITEM=11`, `SLOT_ENCHANT=13`, `SLOT_LEVEL=15`, `SLOT_CLAIM=22`, `SLOT_REROLL=24`, `SLOT_REROLL_FULL=10`, `SLOT_REROLL_ITEM=12`, `SLOT_REROLL_ENCHANT=14`, `SLOT_REROLL_LEVEL=16`, `SLOT_REROLL_CANCEL=22`）は変更しない。
- `Phase`、`GachaReelGuiListener` のクリック処理、受取/再抽選/中断メッセージの意味は変えない。
- `open()` / `replayAfterReroll()` で `Holder` に `GachaReelCeremony.Timeline` と `BossBar`/`Rarity` を保持。`replayAfterReroll` は旧タスク/旧ボスバーを破棄して新タイムラインでゼロから再生。
- `showRerollMenu()` / `backToReveal()` ではボスバーを確実に非表示（既に非表示でも安全）。

### 3.2 GUI 装飾・進行表示
- 余白スロット（0〜26 のうち既存の機能スロット以外）に `GRAY_STAINED_GLASS_PANE` / `BROWN_STAINED_GLASS_PANE` / レア色系の落ち着いたガラスを配置（既存のチェスト/ボタン操作・スロット位置は不変）。スピン中のデコイ表示は 1 tick ごとに更新し、停止 tick で確定アイテムと色付きラベルを表示。
- 開始時: `player.showTitle` でタイトル `✦ ガチャ開封 ✦`（GOLD）/サブタイトル `<レア和名>チケット 1枚`（WHITE）、`Title.Times` 150/700/200ms。
- ボスバー: `BossBar.bossBar(Component.text("✦ ガチャ抽選中…"), 0f, color, BossBar.Overlay.PROGRESS)` を `player.showBossBar(bar)`。毎 tick `progress((t+1)/totalTicks)` 更新。フェイク開始で名前 `…何かが光っている…！`・色を PURPLE/PINK に変更、昇格で `✦ 昇格!! ✦`・RED/GOLD に変更。終了/中断/閉じる/再抽選開始で必ず `player.hideBossBar(bar)`。
- 停止通知: 各停止 tick で `ActionBarOutbox.show("FuguGacha", player, Component)`: `① アイテム確定！` → `② エンチャント確定！` → `③ レベル確定！`（英字混在可、既存の ActionBar 仲裁基盤経由。直接 `sendActionBar` は呼ばない）。
- 停止 tick で `GachaFx.stopReel(player, index)` に加えて小パーティクル（`Particle.CRIT`/`ENCHANT`等）を出す。フェイク開始/昇格は `GachaFx.heldFakeout(...)`。
- 完了 `finishReveal`: ボスバー hide → 既存 `paintReveal` → `GachaFx.revealHeldTicket(player, latest, plugin)`。上振れ時の既存チャット `§6✦ 上振れ！` は残す（演出が二重でも問題ない）。
- 結果演出の軽いフラッシュ: `revealHeldTicket` は EPIC以上/上振れ/天井で `Particle.FLASH` 1 個、最高峰（LEGENDARY以上または EPIC+上振れ）で 2 個を目線位置に出す。`heldFakeout(upgraded=true)` でも 1 個。画面揺れ・ホワイトアウトは入れない。

### 3.3 中断・破棄の安全
- `GachaReelGui` に `public void onInventoryClosed(Player player, Holder holder)` を追加し、`cancelTasks`/ボスバー hide を行い、`phase == SPINNING` なら既存 `abortSpinOnClose` と同じメッセージを出し、`player.clearTitle()`（try/catch）で開封/フェイクのタイトル残留を防ぐ。`GachaReelGuiListener.onClose` は `spinTask.cancel()` と `abortSpinOnClose` を個別に呼ぶ代わりにこのメソッドを呼ぶ（あるいは `abortSpinOnClose` 内でボスバー hide し、既存の `spinTask.cancel` と両方で hide—どちらでも可、残留ゼロを優先）。
- `cancelTasks` は `spinTask` を cancel/null し、`holder.bossBar` があれば `player.hideBossBar` して null 化（player が null/offline でも NPE しない）。
- 結果的に `phase` が `REVEALED` の際の閉じる→確定挙動、`REROLL_PICK` の表示、`isRerolling` の扱いは既存 listener のまま。

## 4. `GachaFx` 追加メソッド

### 4.1 `revealHeldTicket(Player player, GachaSessionStore.Session session, JavaPlugin plugin)`
- null/player offline は no-op。セッションから rarity (`GachaTicketItems.Rarity.parse(session.ticketRarity())`, fallback DIRT)・upside/pityForced/freeSpin を取得。
- `GachaReelCeremony` の結果タイトル色/タイトル/サブタイトルを `player.showTitle(Title.title(... Times 250/1900/500ms))` で表示。
- 音: 即時 `entity.player.levelup`（低レアは `experience_orb.pickup` で軽め）、`ui.toast.challenge_complete` を EPIC+、`firework_rocket.launch`/`twinkle` を高レア、`ender_dragon.growl` を LEGENDARY+（音量 0.25〜0.35）、 delayed fanfare beats（`fanfareBeats` 拍、最大 12、4 tick 間隔、player がオンラインの間のみ）で `block.note_block.chime` の音階を上げる。
- パーティクル: `burstParticles` の既存マッピングを拡張/再利用し、レア別 primary + EPIC+ は `FIREWORK` + `END_ROD`、LEGENDARY+ は `TOTEM_OF_UNDYING` 追加。上振れ/天井は +8 個。
- 実花火: EPIC 以上で `Firework` エンティティを 1〜3 発（LEGENDARY 1、GODLIKE/MORIMORI 2、GOKUJO/最高峰 3、色はレア色、`BALL_LARGE` + flicker/trail、delay 0〜10 tick）。低レアでは出さない。`world.spawn(loc, Firework.class, ...)` は Paper API に合わせる。
- アクションバー: `ActionBarOutbox.show("FuguGacha", player, Component.text("✦ " + rarityLabel + " " + itemName + " " + enchantName + " Lv." + level, color))` で結果サマリー（長すぎる場合は既存 `trim` 相当の文字数上限で切る）。
- 既存 `GachaFx.reveal` は互換のため残す（呼び出し元が変わっても壊さない）。`GachaFx.gokujoWin`/`gokujoMiss`/`ticketAcquired` は変更しない。

### 4.2 `heldFakeout(Player player, boolean upgraded, GachaTicketItems.Rarity rarity, JavaPlugin plugin)`
- 未昇格: タイトル `…何かが光っている…！`/`まだ終わらない…`（DARK_PURPLE/GRAY、300/700/200ms）、`block.note_block.bass` 低音＋`block.amethyst_block.chime`、小さな `END_ROD` パーティクル。
- 昇格: タイトル `✦ 昇格!! ✦`/`大当たりの予感…！`（GOLD/YELLOW、300/900/300ms）、`entity.lightning_bolt.thunder`（0.25, 0.8）+ `ui.toast.challenge_complete` + `entity.ender_dragon.growl`（0.25, 1.6）、`END_ROD` 24 個＋`FIREWORK` 12 個。
- 効果音キーはバニラ標準キーのみ使用。音量は既存 `GachaFx` と同等〜やや強め、連打時も耳障りにならない範囲。

## 5. テスト計画（単体）
- 新規 `fugu-gacha/src/test/java/dev/fugu/gacha/GachaReelCeremonyTest.java`:
  - タイムライン境界: 通常/高レア/最高峰の `totalTicks` と停止 tick の順序・最大60以下、`fakeoutStart/Upgrade` の有無。
  - 条件分岐: EPIC/LEGENDARY/GOKUJO、upside、pityForced、freeSpin、DIRT〜UNCOMMON。
  - タイトル/サブタイトル文言（上振れ・天井・極上・freeSpin・通常）、レア色、ボスバー色クラス、fanfareBeats/particleBurst の単調性。
- 既存 `GachaFxTest` に `isEpicOrAbove` 維持＋新規メソッドの null/安全挙動（可能な純関数）追加。
- 既存 `fugu-gacha` 全テスト（GachaTicketListener, GachaSessionStore, B248/B279 等）が PASS することを確認。
- Bukkit 依存の GUI 実行（チェスト表示・ボスバー・音・花火）はライブシナリオで確認し、単体では純ロジックを固定する。

## 6. ライブシナリオ `b290-held-ticket-reel.mjs` 設計
- `export const budgetMs = 5 * 60 * 1000;`、`export async function run(ctx)`。
- `fugubot1` join、survival、clear、`gacha ticket give common 1 fugubot1`、`bot.setQuickBarSlot(0)`（付与先スロットは実測に合わせて確認/必要なら `bot.inventory` からチケットスロットを探して選択）。
- `windowOpen` 待ち（title `ガチャ`）→ `bot.activateItem()`。window 27 slots を確認。
- `bot.on("bossBarCreated"/"bossBarDeleted")`（`auction.mjs` と同様の `barTitle` ヘルパー）で、スピン中に `抽選中` を含むボスバーが出ること、完了後に消えることを確認（bossbar が Mineflayer で観測できない場合は failed にせず note に記録し、スロット遷移と受取で判定）。
- 時間サンプリング: 開封直後 slot22 が `抽選中`、約 0.9 秒後に slot11 が「アイテム…」でなくなる、約 1.5 秒後に slot13、2.3 秒以降 slot15 と slot22 `受け取る` を確認。短いスリープで観測（タイミングは CI 遅延を考慮し、最大 5 秒ポーリングで各状態に到達すること）。
- slot22 を `bot.clickWindow(22,0,0)` → ウィンドウクローズ後、`bot.inventory.items()` にチケットが無く景品が 1 個以上あることを確認。RCON で `gacha` 管理や DB を直接見る必要はない（可能なら `gacha` ログ/コマンドで確認）。
- 追加ステップ: `clear`→`gacha ticket give legendary 1`→右クリック→「高レア」タイムライン（長め・ボスバー/フェイク）を確認。Mineflayer で観測できる範囲で判定し、音/実画面フラッシュは未検証と記録。
- `finally` で `bot.quit`。既存シナリオと同じく `ctx.step` 単位で PASS/FAIL、ログにステップ名を残す。
