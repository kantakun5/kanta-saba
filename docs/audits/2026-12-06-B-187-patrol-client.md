# B-187 独立コードパトロール報告（B 班：クライアント＆専用 Companion UI）

- 実施日: 2026-12-06
- 監査対象: `fugu-companion-client` (`alchemy/*`)、`fugu-companion-fabric` (`alchemy/*`、`FuguCompanionClient.java`、`clientBot/AlchemyUiBotScenario.java`、`FuguClientBotMod.java`)、および対向サーバー側 `fugu-potions` (`AlchemyWireCodec.java`、`AlchemyCompanionBridge.java`、`AlchemyCauldronManager.java`、`AlchemyCauldronListener.java`)
- ビルド・単体テスト確認: `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `:fugu-companion-fabric:compileClientBotJava` はすべて `BUILD SUCCESSFUL`（既存テスト全 PASS）。本番 JAR (`FuguCompanion-0.1.6-S9.jar`) への `clientBot` 混入ゼロを `jar tf` で確認済み。

---

## サマリ

専用 UI の `MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠（`442×256` 2 コンテナ石目＋トウヒ木ヘッダ＋ランタン暖光＋上端 `McCreativeTabButton`＋`McLightDisabledButton`＋MC 26.2 `WithInactiveMessage` 対策＋非ネオン＋非 BMP 絵文字 0 件）、ワイヤーチャネル／マジック／全 JSON キー一致、`F9` 低モーション抑止、`FuguCompanionClient.java` の最小フック隔離および本番 JAR 隔離は高く完成している。

一方、**実クライアント自動検証シナリオ `AlchemyUiBotScenario` にカット 3・4・5・6 が成立しない致命的欠陥（P0×2）**、および **1 秒定期スナップショットとのレース条件（クローズ後再オープン・タブ巻き戻り）・小解像度での `rightWell` 溢れ・`ACTIVE` タブのページ喪失バグ（P1×5）** が確認されたため、**`FAIL`** 判定とする。

---

## 監査観点別チェック結果

| 観点 | 判定 | 概要 |
|---|---|---|
| 1. ワイヤープロトコル＆アクション整合性 | **概ね良好（P2×1）** | `FAL1`/`FAK1` v1、5B ヘッダ（BE）、上限 `262_144`/`4_096`、全 25/15/8/5/4 JSON キー、11 アクション、4 タブ、5 モディファイア、`^[a-z0-9_]*$`(64) が完全一致。唯一の型差は `FuguEntry.shopPrice`（サーバー `long` vs クライアント `int`、P2-1）。 |
| 2. `MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠 | **要修正（P1×2, P2×4）** | 標準解像度（`640×360` 以上）では `442×256`（154+4+284）・非ネオン・石目/木材/ランタン・純正紫ツールチップ・1.0x 整数フォント・WCAG AA ≥ 4.5:1・非 BMP 絵文字 0 件を完全達成。ただし `427×240`・`320×200` で `rightWell` 内要素がはみ出して重なる（P1-4）ほか、`ACTIVE` ページ境界（P1-5）やタブ切替時選択枠消失（P2-2）、バニラ短縮名（P2-4）等に不具合あり。 |
| 3. 状態管理・描画安全性・`reduceMotion` | **要修正（P1×2, P2×1）** | `F9` で `AlchemyCauldronAnimator` の粒子全消去・波/浮遊停止、`DataComponents.POTION_CONTENTS` 着色（MC 26.2 `Potion` tint 検証済み）、`resolveItemStack` の安全フォールバック、`resize` 再構築、単体 `CLOSE` ガードは良好。一方、定期 1 秒 S2C と `CLOSE` の競合による再オープン（P1-2）および `switchTab` の `setSnapshotForTest` 呼び出しによる巻き戻り（P1-3）あり。 |
| 4. 並列マージ安全性＆本番 JAR 隔離＆Bot 6 カット | **不合格（P0×2, P1×1）** | `FuguCompanionClient.java` は +5 行（実フック 3 行＋import 2 行）に収まり、`clientBot` の本番 JAR 非混入も確認済み。しかし `AlchemyUiBotScenario` が `/summon` アイテム未吸収（P0-1）・釜直視飲用キャンセル（P0-2）・RCON 初期化競合（P1-1）を抱え、カット 3〜6 を正常撮影できない。 |

---

## 指摘事項一覧

### P0（マージ・実機検証前に対応必須）

#### [P0-1] `AlchemyUiBotScenario` の `/summon minecraft:item` が物理錬金釜へ吸収されず、カット 4・カット 5 が空釜のまま偽 PASS する
- **該当箇所**:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/AlchemyUiBotScenario.java` L213–226, L376–395
  - 対向実装: `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java` L280–293, L909–973
- **再現条件**:
  1. `SEED_WORLD_AND_DRINK` の `case 0` で `magma_block` と `water_cauldron[level=3]` を `setblock` し、`case 1` で `/summon minecraft:item ~ ~1.2 ~2` を 2 回実行する。
  2. `AlchemyCauldronManager` は `PlayerDropItemEvent` で登録された `trackedDrops` か、`pots` マップに既存エントリがある釜の周辺しかスキャンしない（`scanNearbyDroppedItems` L940: `if (pots.isEmpty()) return;`）。
  3. `/summon` で生成されたアイテムは `PlayerDropItemEvent` を発火せず、新設釜も `pots` 未登録のため一切吸収されない。
  4. その結果、カット 4（`04-cauldron.png`）は素材 `0/6` の空釜表示となり、カット 5（`05-world-cauldron.png`）には 3D 浮遊 `ItemDisplay` も `TextDisplay` ホログラムも一切出現しない。さらに `tickCauldronShot` / `tickWorldCauldronShot` に `snap.cauldronIngredients().size() >= 2` のアサーションが無いため、空釜のまま `PASS` を出力する。
- **修正案**:
  - `/summon` をやめ、ボットへ `redstone_block` と `iron_ingot` を所持させたうえで実プレイヤー同様に釜ブロックへ右クリック投入（`client.gameMode.useItemOn(...)`）または釜方向を向いて Q ドロップ（`player.drop(false)`）して投入する。
  - `tickCauldronShot` で `if (!snap.hasNearbyCauldron() || snap.cauldronIngredients().size() < 2)` を `IllegalStateException` として失敗させ、偽 PASS を防ぐ。

#### [P0-2] `AlchemyUiBotScenario` が錬金釜を直視したまま（`yaw=0, pitch=18`）ポーションを飲もうとするためサーバーにキャンセルされ、カット 3・カット 6 が成立しない
- **該当箇所**:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/AlchemyUiBotScenario.java` L202, L215, L236–255, L402–422
  - 対向実装: `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronListener.java` L66–73、`AlchemyCauldronManager.java` L817–820
- **再現条件**:
  1. `tickJoinAndPrepare`（L202）で `tp <user> ~ ~ ~ 0 18` と視線を設定し、前方 2 ブロック（`~ ~ ~2`）に水入り錬金釜を設置する。
  2. 視点 `(x+0.5, y+1.62, z+0.5)` から `yaw=0, pitch=18°` のレイは、距離 `2.01m`（`z+2.41, y+1.0`）で釜上面に命中する（リーチ `4.5m` 以内）。
  3. `DRINK_WAIT`（`rainbow_aura`）および `DRINK_DECOY_WAIT`（`decoy_clone`）で `client.options.keyUse.setDown(true)` を押下すると、`RIGHT_CLICK_BLOCK` として `AlchemyCauldronListener` → `AlchemyCauldronManager.tryInsertHeldItem` が反応し、`host.kindOf(held) != null` のため「Fuguポーションは釜で再調合できません」で `event.setCancelled(true)`（`useItemInHand=DENY`）される。
  4. 結果として `rainbow_aura` も `decoy_clone` も一切飲用できず、カット 3（`03-active.png`）は「発動中なし」、カット 6（`06-world-effects.png`）は虹色オーラも幻影デコイも未出現になる。また `setSelectedSlot(5)` は `give` の格納順を固定前提としており、インベントリずれに弱い。
- **修正案**:
  - 飲用直前のみ視線を上向き（例: `tp <user> ~ ~ ~ 0 -45` または `180 0`）にして釜へのブロック当たり判定を外してから `keyUse` を押下し、飲用後に釜撮影用の向きへ戻す。
  - 固定スロット番号 `5` ではなく `player.getInventory()` から対象ポーション（`Items.POTION`）を検索して選択し、`tickActiveWait` で `activeEffectsObserved >= 1`、`DRINK_DECOY_WAIT` で `decoy_clone` 消費完了をアサーションする。

---

### P1（高重要度・機能/レース/レイアウト不具合）

#### [P1-1] `AlchemyUiBotScenario` と `real-client-test.ps1` の RCON 初期準備が競合し、釜・所持品・向きが上書き破壊される
- **該当箇所**:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/AlchemyUiBotScenario.java` L174–235, L385–395
  - 対向実装: `distribution/scripts/real-client-test.ps1` L1470–1508
- **再現条件**:
  - `real-client-test.ps1` は 1 秒ポーリングでボット接続を検知後に RCON から `clear`、`item replace hotbar.0 diamond_sword`、`tp 10000.5 150 10000.5 0 0`、`kill @e[type=!player,distance=..30]` を送信する。
  - `AlchemyUiBotScenario.tickJoinAndPrepare` は `CombatHudState` 受信後すぐ（最速数 tick で）`SEED_WORLD_AND_DRINK` へ進むため、RCON より先に旧座標へ釜を設置したり、`case 2` の `give` 後に RCON の `clear`・`tp`・`kill @e` が実行されて釜・素材・ポーションが消滅する。
- **修正案**:
  - `JOIN_AND_PREPARE` でプレイヤーが検証アリーナ `(10000.5, 150, 10000.5)` 付近（水平距離 `< 8m`）へ到達するまで（上限付きで）待機してから `clear` と釜設置を行う。
  - `WORLD_CAULDRON_SHOT` 突入時に `client.gui.screen() == null` を確認し、再オープンしていれば再クローズして待機する。

#### [P1-2] 画面クローズ直後の 1 秒定期 S2C スナップショット受信で `FuguAlchemyScreen` が勝手に再オープンするレース条件
- **該当箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/alchemy/AlchemyNetworking.java` L48–63
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/alchemy/AlchemyClientState.java` L25–32
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/alchemy/FuguAlchemyScreen.java` L1349–1354
  - 対向実装: `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCompanionBridge.java` L70, L352–365
- **再現条件**:
  1. サーバーの `tickOpenSessions()` は開いているセッションへ 20 tick（1 秒）ごとに `open=true` の `alchemy_s2c` を送信する。
  2. プレイヤーが ESC / `×` で画面を閉じて `CLOSE` C2S を送った直後、サーバーがその `CLOSE` を処理する直前に送出した定期 `alchemy_s2c(open=true)` がクライアントへ届く。
  3. `AlchemyNetworking` L52 の `else if (active == null || ...)` が成立し、`new FuguAlchemyScreen(null)` が強制再オープンされる。一方サーバーは直後に `CLOSE` を受信して `session.open = false` にしているため、幽霊オープン状態が発生する。
- **修正案**:
  - `AlchemyClientState` にローカルクローズ時のタイムスタンプ（例: `closeSuppressUntilNanos = now + 800ms`、かつ `AlchemyNetworking.open()` 呼び出し時や `snap.open() == false` 受信時に解除）を保持し、抑制窓内の `open=true` スナップショットでは新規 `FuguAlchemyScreen` を開かないようにする（または S2C に定期更新フラグを設ける）。

#### [P1-3] `FuguAlchemyScreen.switchTab()` が本番コードから `setSnapshotForTest` を呼んでシングルトンを上書きし、定期 S2C でのタブ巻き戻り＆ボットの往復検証スキップを招く
- **該当箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/alchemy/FuguAlchemyScreen.java` L182–193, L1288–1325
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/AlchemyUiBotScenario.java` L293–375
- **再現条件**:
  1. `switchTab()`（L1320）が旧 `seq` のまま `tab` だけ書き換えた偽 `AlchemySnapshot` を `AlchemyClientState.get().setSnapshotForTest(snapshot)` へ書き込む。
  2. サーバー側 1 秒定期スナップショット（切替前の旧 `tab`）が `SWITCH_TAB` 応答より先に届くと、`onSnapshotUpdated` が画面を旧タブへ瞬間的に巻き戻す。
  3. ボットの `tickVanillaWait` / `tickActiveWait` / `tickCauldronWait` は `snap.tab()` の一致のみを見て `snap.seq()` の増加を検証していないため、ローカル偽スナップショットで即通過してしまい、ライブ `SWITCH_TAB` C2S→S2C 往復を検証せず、旧タブ定期パケットと重なると別タブを撮影する。
- **修正案**:
  - `switchTab()` から `setSnapshotForTest()` 呼び出しを削除する。楽観的切替を維持する場合は `FuguAlchemyScreen` 内の `pendingTab` / `pendingTabSinceSeq` 等で管理し、サーバーの `SWITCH_TAB` 応答（または一定時間経過）まで旧タブの定期パケットを無視する。
  - `AlchemyUiBotScenario` ではタブ切替前に `prevSeq = snap.seq()` を控えて `snap.seq() > prevSeq && expectedTab.equals(snap.tab())` を待機条件にする。

#### [P1-4] 小解像度（`427×240`・`320×200`）で `rightWell` 内の 5×5 グリッド・発動中リスト・錬金釜ガイドが枠外へ溢れ、`noticeStrip`・`clearAllBtn`・スロットと重なる
- **該当箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/alchemy/FuguAlchemyScreen.java` L809–885 (`renderFuguDexGrid`), L891–962 (`renderVanillaGrid`), L984–1041 (`renderActiveList`), L1104–1120 (`renderCauldronTab`)
  - `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/client/alchemy/FuguAlchemyScreenContractTest.java` L22–94
- **再現条件（座標計算による確定再現）**:
  - `427×240`（`wellH=165`, `innerH=159`）: `tileH=30`、値札は `y=ty+23`・`tagH=9` → 下端 `ty+32 > ty+30` でタイル枠をはみ出し次行に接触。
  - `320×200`（`wellH=125`, `innerH=119`）:
    - 5×5 グリッド: `tileH=Math.max(28, 22)=28` が強制され、5 行合計 `148px > 125px`。最下行が `rightWell` を **26px 超過**して `noticeStrip` および `rightPane` 外へ上書き描画される（`rightWell` に `enableScissor` なし）。また `tileW=33` で `★`/`✓` バッジが 18×18 スロットと重なる。
    - `ACTIVE` タブ: `availH=97` に対し `rowH=Math.max(26, 22)=26` の 4 段合計 `113px > 97px` となり、4 件目カードが `clearAllBtn` と重なる。
    - `CAULDRON` タブ: `guideY=well.y+99` に対し `guideH=Math.max(36, 22)=36` となり下端 `well.y+135 > well.y+125` で `noticeStrip` と **10px 重なる**。
- **修正案**:
  - `rightWell` 描画全体を `g.enableScissor(well.x() + 1, well.y() + 1, well.right() - 1, well.bottom() - 1)`（`try/finally`）で保護する。
  - 固定下限（`28`/`26`/`36`）で枠を突き破らないよう、小高さ時は表示行数・表示件数を動的に減らしてスクロール対応にする（例: `wellH < 170` は 4 行表示、`ACTIVE` は実際に収まる件数、`CAULDRON` の `statusH`/`guideH` を `wellH` 比率で縮小）。
  - `FuguAlchemyScreenContractTest` に各タイル・カード・ガイドの `containedWithin(l.rightWell())` と非重複アサーションを追加する。

#### [P1-5] `ACTIVE` タブで発動中効果数が減少しても `listPage` がクランプされず、先頭側の発動中ポーションが表示から消える
- **該当箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/alchemy/FuguAlchemyScreen.java` L182–193 (`onSnapshotUpdated`), L988–989 (`renderActiveList`), L1216–1230 (`mouseScrolled`)
- **再現条件**:
  1. Fugu ポーションを 5 種以上同時発動し、`ACTIVE` タブで下スクロール（`listPage = 1`）する。
  2. 1 種を解除または時間切れで残り 4 件以下になる。
  3. `onSnapshotUpdated` が `listPage` をクランプせず、`renderActiveList` L988 が `startIdx = Math.min(1 * 4, 4 - 1) = 3` と計算するため、4 件中 4 件目（1 枚）しか描画されず、1〜3 件目が画面から消失する。また 5 件以上ある際にページ表示や前後ボタンが存在せず、スクロール可能である手がかりがない。
- **修正案**:
  - `onSnapshotUpdated` および `renderActiveList` 冒頭で `int maxPage = Math.max(0, (Math.max(1, effects.size()) - 1) / ACTIVE_CARDS_PER_PAGE); listPage = Math.min(listPage, maxPage);` にクランプし、`startIdx = listPage * ACTIVE_CARDS_PER_PAGE` を使う。
  - `effects.size() > ACTIVE_CARDS_PER_PAGE` のときは `clearAllBtn` 左右へ `< 前` / `次 >`（`McLightDisabledButton`）とページ表記（例 `1/2`）を表示する。

---

### P2（中〜低重要度・プロトコル型整合／UI 品質改善）

#### [P2-1] `FuguEntry.shopPrice` のワイヤー型がサーバー `long` vs クライアント `int` で不整合
- **該当箇所**:
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/alchemy/AlchemySnapshot.java` L101
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/alchemy/AlchemyProtocolCodec.java` L140
  - 対向実装: `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyWireCodec.java` L59, L156, L305
- **再現条件**: サーバーが `Integer.MAX_VALUE` を超える `shopPrice` を送信すると、クライアント側 `asInt` が `IllegalArgumentException` を投げて `alchemy_s2c` スナップショット全体が破棄される。
- **修正案**: クライアント側 `FuguEntry.shopPrice` を `long` に変更し、`asLong(m.get("shopPrice"), 0L)` および `Math.max(0L, shopPrice)` へ揃える。

#### [P2-2] `DEX` ⇔ `VANILLA` タブ切替時にグリッドの選択金枠が消滅し、左ドック表示と食い違う
- **該当箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/alchemy/FuguAlchemyScreen.java` L819, L834, L901, L924, L1360–1374
- **再現条件**: `DEX` で `magnet` 選択中に `VANILLA` へ切替（または `VANILLA` で `leaping` 選択後に `DEX` へ切替）すると、共通 `selectedId` が他方タブの ID のままのため、新タブのグリッドには選択枠が 1 つも出ないのに左ドックは先頭要素（`swiftness` / `amplify`）を表示・調合対象とする。
- **修正案**: `renderFuguDexGrid` は `resolveSelectedFugu()`、`renderVanillaGrid` は `resolveSelectedVanilla()` で解決した実効 ID と比較して選択枠を描画する。

#### [P2-3] `VANILLA` タブの追加強化選択が左ドックの素材表示・ボタン活性へ反映されず、失敗時にもクライアント側で醸造成功音が鳴る
- **該当箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/alchemy/FuguAlchemyScreen.java` L357–366, L596–607, L1327–1343
- **再現条件**: `VANILLA` タブで基本素材のみ所持し `強化: 投擲` / `残留` / 延長不可薬への `延長` を選んでも、左カードは基本素材＋`✓揃`・調合ボタン有効のままとなり、クリックするとクライアントが即座に `block.brewing_stand.brew` を鳴らした直後にサーバーからエラー通知が返る（成功時もサーバー側 L347 と音が二重再生される）。
- **修正案**: 選択中 `modifier` に応じた追加素材（`redstone` / `glowstone_dust` / `gunpowder` / `dragon_breath`）を左カードの素材行・ツールチップへ反映し、`submitBrew()` のクライアント側事前音は通常の UI クリック音に留めて醸造完了音はサーバー再生に委ねる。

#### [P2-4] `VANILLA` タブの値札短縮名 `vanillaShortTag()` が 3 文字機械切断で意味不明な文字列を生む
- **該当箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/alchemy/FuguAlchemyScreen.java` L1552–1561
- **再現条件**: `タートルマスター` → `タート`、`スライム化` → `スライ`、`水中呼吸` → `水中呼`、`低速落下` → `低速落`、`ウィンドチャージ` → `ウィン`。標準幅（`tileW=51`, `maxW=43px`）では 4 文字（約 `36px`）でも 1.0x フォントのまま収まる。
- **修正案**: `id` ごとの明示的な日本語短縮名マップ（`水中呼吸` / `低速落下` / `タートル` / `スライム` / `風爆` 等）を導入する。

#### [P2-5] 1 素材レシピの素材名と `×不足` の重なりリスク＆アクションボタン連打ガード未設定
- **該当箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/alchemy/FuguAlchemyScreen.java` L657–680, L307–335, L1327–1343
- **再現条件**:
  - `renderIngredientIconsRow`（L667）が右端マーク幅を固定 `14px` と仮定しているため、1 素材レシピ（`mystery_brew`・`weakness`）かつ `hasAll=false`（`"×不足"` ≈ 24px）では狭幅（`320×200` 等）で素材名と `×不足` が重なる。
  - `brewBtn` / `minigameBtn` / `stirBtn` 等にクライアント側デバウンスがなく、ダブルクリックで意図せず 2 本連続調合・トグル反転が起き得る。
- **修正案**: `mark` と `mw = font.width(mark)` をループ前に算出して `avail = x + w - mw - 4 - (cursorX + 18)` で計算する。あわせて主要 C2S 送信へ 200ms 程度の連打デバウンスを追加する。

---

## 良好点（確認済み合格項目）

- **ワイヤー完全一致**: `fugu:alchemy_s2c` (`FAL1` v1) / `fugu:alchemy_c2s` (`FAK1` v1)、5B BE ヘッダ、上限 `262_144` / `4_096`、全 JSON キー名、11 アクション、4 タブ、5 モディファイア、`targetId` 検証がサーバー側と一致。
- **デザインシステム準拠（標準解像度）**: `442×256`（`154` + 4px gap + `284`）2 コンテナ、石目テクスチャ＋トウヒ木ヘッダ（`potion` 染料リボン）＋ランタン暖光、上端 `McCreativeTabButton`、`McLightDisabledButton`、MC 26.2 `WithInactiveMessage` 対策、非ネオン徹底、非 BMP 絵文字 0 件、純正紫枠ツールチップ、`F9` `reduceMotion` 準拠（粒子全クリア＆波/浮遊完全停止）。
- **描画安全性**: `DataComponents.POTION_CONTENTS` の着色（MC 26.2 `Potion` tint と整合）、`resolveItemStack` の未知 ID / `AIR` 安全フォールバック（全 42 種素材 ID も有効確認済み）、`resize` 時の `init()` 再構築、`onClose` / `removed` / `markServerClosed` の `CLOSE` 二重送信抑止と親画面復帰。
- **並列マージ安全性＆本番 JAR 隔離**: `FuguCompanionClient.java` の差分は最小フック（登録 1 行＋リセット 2 行＋import 2 行）に限定され、`AlchemyUiBotScenario` は `src/clientBot/` へ完全隔離され本番 JAR に一切混入していない。

---

### Round 1 判定

VERDICT (Round 1): FAIL (P0=2, P1=5, P2=5)

---

## Round 2 再監査結果（2026-12-06）

- 再監査ビルド・テスト確認:
  - `:fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar` すべて `BUILD SUCCESSFUL`。
  - ワークツリー側ビルド産物 `FuguCompanion-0.1.6-S9.jar` を `jar tf` で再検査し、`BOT_HITS=0`（`clientBot` 完全隔離）および `FuguCompanionClient.java` の最小差分（+5 行）維持を確認。
  - 全クライアント `alchemy/*`＋`AlchemyUiBotScenario.java` で非 BMP 絵文字（豆腐）0 件を再確認。

### 1. Round 1 指摘 12 件の解消確認

| ID | 状態 | 実コード検証内容 |
|---|---|---|
| **P0-1** | **解消済** | `AlchemyUiBotScenario.java` L253–312 で `/summon` を完全廃止し、アリーナ床（`10000 149 10002`）へ `magma_block`＋`water_cauldron[level=3]` を配置、`give` した平素材（`redstone_block` / `iron_ingot`）を `setSelectedSlot` → `client.gameMode.useItemOn(..., Direction.UP, ...)` で直接投入。MC 26.2 `MultiPlayerGameMode.useItemOn` の冒頭 `ensureHasSentCarriedItem()` を `javap` で確認済み。投入後 `countCauldronDisplays >= 2`・`tickCauldronWait` の `hasNearbyCauldron && cauldronIngredients.size() >= 2`・`tickWorldCauldronWait` の `displays >= 2` をすべて必須アサーション化。 |
| **P0-2** | **解消済** | `AlchemyUiBotScenario.java` L305–352（`rainbow_aura`）および L533–582（`decoy_clone`）で飲用直前に `tp ... 180 -45`（釜の反対方向＋空向き）へ向け、動的スロット検索 `findHotbarItemSlot(..., Items.POTION)` と消費完了待機（70 tick 上限・未消費時例外）を実装。`activeEffectsObserved >= 1` も `OPEN_ALCHEMY_WAIT`・`ACTIVE_WAIT` で必須検証。 |
| **P1-1** | **解消済** | `AlchemyUiBotScenario.java` L218–244 で `real-client-test.ps1` の RCON 初期準備完了（`(10000.5, 10000.5)` 付近到達＋スロット 0 `DIAMOND_SWORD`）を最大 80 tick 待機し、絶対座標で釜を配置。`WORLD_CAULDRON_WAIT`（L509–526）で GUI クローズ維持も検証。 |
| **P1-2** | **解消済** | `AlchemyClientState.java` L12, L35–37, L49–67 に 900ms の `CLOSE_SUPPRESS_NANOS` 抑制窓を追加。`FuguAlchemyScreen.notifyServerCloseOnce()`（L1523）で `markLocalClose`、`AlchemyNetworking.java` L54–60 で抑制窓内のインフライト `open=true` 自動再オープンを無視、`open=false` 受信または `AlchemyNetworking.open()` で即解除（`AlchemyProtocolCodecTest` で単体検証済み）。 |
| **P1-3** | **解消済** | `FuguAlchemyScreen.java` から `setSnapshotForTest` を完全除去（`FuguAlchemyScreenContractTest` L194 で自動保証）。ローカル `displayTab`＋`pendingTabAfterSeq`＋1.5s タイムアウト（L275–286, L1462–1471）で定期 S2C による旧タブ巻き戻りを抑止。`AlchemyUiBotScenario` L394–479 も `snap.seq() > tabSwitchSentSeq && expectedTab.equals(snap.tab())` で実 C2S→S2C 往復を検証。 |
| **P1-4** | **解消済** | `FuguAlchemyScreen.java` L957–967（`rightWell`）および L731–793（`renderLeftRecipeCard`）に `enableScissor`（`try/finally`）を導入。`computeGridSpec` / `computeActiveSpec` / `computeLayout`（L1611–1758）で行数・カード件数・釜ステータス/ガイド高さを動的調整し、`320×200`・`427×240`・`640×360`・`854×480`・`1920×1080` 全解像度で溢れ・重なりゼロを `FuguAlchemyScreenContractTest` L95–137 で検証済み。狭幅時のバッジ重複も `sx >= tx + 10` ガードで解消。 |
| **P1-5** | **解消済** | `clampPage()`（L1572–1576）を `onSnapshotUpdated`・`syncWidgets`・各タブ描画で適用し、`startIdx = listPage * spec.cardsPerPage()` へ修正。`wellPrevBtn`（`< 前`）・`wellNextBtn`（`次 >`）を `McLightDisabledButton` で追加し、右ヘッダに `1/2` ページ表記を追加。 |
| **P2-1** | **解消済** | `AlchemySnapshot.FuguEntry.shopPrice` を `long`、`AlchemyProtocolCodec` L140 を `asLong(..., 0L)` に統一し、`3_500_000_000L` の往復テストを追加。 |
| **P2-2** | **解消済** | `AlchemyClientState` で `localSelectedFuguId` / `localSelectedVanillaId` を独立保持し、`renderFuguDexGrid` / `renderVanillaGrid` が `resolveSelectedFugu()` / `resolveSelectedVanilla()` の実効 ID で選択金枠を描画。 |
| **P2-3** | **解消済** | `isVanillaModifierSupported`・`effectiveVanillaIngredients`・`effectiveVanillaIngredientNamesJa`・`hasEffectiveVanillaIngredients`（L1784–1874）を追加し、左カード・ボタン・グリッド・ツールチップへ強化対応可否と追加素材を反映。`submitBrew()` の事前 `block.brewing_stand.brew` 再生を削除してサーバー再生へ一本化。 |
| **P2-4** | **解消済** | `VANILLA_SHORT_LABELS_FULL` / `VANILLA_SHORT_LABELS_COMPACT`（L64–106）で全 19 種バニラ薬の自然な短縮名（`水中呼吸`/`低速落下`/`タートル`/`スライム`/`風爆発`、狭幅 2 文字）を定義。 |
| **P2-5** | **解消済** | `renderIngredientIconsRow`（L812–831）で `mw = font.width(mark)` を先行算出し `iconRightLimit = x + w - mw - 4` で重なりを根絶。主要 C2S アクションへ `consumeActionDebounce()`（300ms）を追加。 |

### 2. H2（サーバー側修正後）↔ H3（クライアント側）整合確認

- **ワイヤー互換性**: `AlchemyWireCodec` と `AlchemyProtocolCodec` 双方で厳格 UTF-8 デコード、`long shopPrice`、チャネル・マジック・上限・全 JSON キー・11 アクション・4 タブ・5 モディファイアが 100% 一致。
- **物理錬金釜 `useItemOn` 投入**: `AlchemyCauldronManager.isPlainAlchemyIngredient` は `/give` された平素材（`redstone_block`, `iron_ingot`）を正常受理し、`ItemDisplay`×2＋`TextDisplay`×1 を生成、`describeNearby` の結果も `CAULDRON` タブと完全整合。
- **UI 直接調合の瓶消費＆`hasAllIngredients`**: サーバー側 `AlchemyCompanionBridge.buildSnapshot`（L485–527）が `hasBottleOrCreative`（サバイバル時ガラス瓶 ≥ 1）を `FuguEntry.hasAllIngredients` / `VanillaEntry.hasAllIngredients` に織り込んでおり、クライアント側 `brewBtn`・`hasEffectiveVanillaIngredients`（L1842 で `v.hasAllIngredients()` を前提チェック）・左ヘッダ `瓶×N` 赤表示と機能的に 100% 整合している。

### 3. Round 2 残余軽微指摘（P2・非ブロッカー）

#### [R2-P2-1] サバイバルでガラス瓶のみ不足している場合の UI 案内文言
- **該当箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/alchemy/FuguAlchemyScreen.java` L495–509, L840–849, L1340–1360
- **内容**: サーバー側 `AlchemyCompanionBridge` が `hasBottleOrCreative` を `hasAllIngredients` に含めるため調合可否とボタン活性は完全に一致するが、素材がすべて揃っていて `bottleCount == 0`（サバイバル）のケースでもボタンは `素材不足`、ツールチップはレシピ素材のみ赤表示（`+ ガラス瓶×1` の記載なし）となる。左ヘッダに赤字 `瓶×0` は表示されるため実害は軽微だが、将来的に `bottleCount == 0 && !isCreative` 時はボタン文言を `瓶不足`、ツールチップへ `· ガラス瓶 (不足)` を添えるとさらに親切。

#### [R2-P2-2] クライアント連打デバウンス（300ms）とサーバー更新レート制限（350ms）の 50ms 差
- **該当箇所**: `FuguAlchemyScreen.java` L61 (`ACTION_DEBOUNCE_NANOS = 300_000_000L`) / `AlchemyCompanionBridge.java` L43 (`MUTATE_PACKET_MIN_MS = 350L`)
- **内容**: 300〜350ms 間隔の連打はクライアントを通過しサーバー側で無音ドロップされる（実害なし・`360ms` 等へ揃えると無駄パケットが消える）。

---

VERDICT: PASS (P0=0, P1=0, P2=2)
