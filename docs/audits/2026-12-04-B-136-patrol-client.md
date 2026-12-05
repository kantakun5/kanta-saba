# B-136 クライアント・シナリオ独立監査レポート（Patrol B）

- 監査日: 2026-12-04
- 対象: B-136（PoE規模 3ツリー360°放射ルーンツリーUI / インベントリ・ルーン効果オーバーレイ / clientBot & 実機ライブ検証シナリオ）
- 監査方針: ソースコード未改変・全対象ファイルの静的精査およびサーバー実装との突合

## サマリー

| 重要度 | 件数 | 主な内容 |
| --- | ---: | --- |
| **P0（致命・確実失敗）** | **5** | ライブ/Botシナリオの確実失敗（血魂転換の適用順序、戦闘SP不足、死霊職SP未付与、6体召喚の時間計算破綻＋RCON無効コマンド、Botクリーンアップのレート制限ドロップ＋戦闘中拒否） |
| **P1（重大なUI/UX・検証不備）** | **8** | 検索入力中のWASD/+-パン誤爆、MIN_ZOOM=0.26fによる360°ツリー上下見切れ、職SPバッジのラベル/数値不整合、ツールチップヘッダー枠外はみ出し、効果一覧パネル貫通クリック、ポーション重複引き戻し、折り返し行の色落ち、シナリオ前提の脆弱性 |
| **P2（軽微な仕上げ）** | **5** | C2Sアクション検証のクライアント/サーバー軽微差分、ノード上ドラッグ誤発火、検索ジャンプUI・ESC挙動、ミニマップ白枠の縦ズレ、未装備時2行表示・背景透過 |

### 合格確認済み項目（問題なし）

1. **Botコード非混入（Zero Bot Leakage）**:
   - `fugu-companion-fabric/src/main`、`fugu-companion-fabric/src/client`、`fugu-companion-client/src/main` 全体で `clientBot` / `BotScenario` への参照は **0件**。
   - `fugu-companion-fabric/build.gradle.kts:22-30` で本番 Mod `fugu-companion` は `main` + `client` のみ、`clientBot` は別 Mod `fugu-client-bot` として完全分離されている。
2. **凍結プロトコル非改変**:
   - `HelloC2S`、`fugu:media_*`、`FCS1`、`FCI1`、`FCM1`、`FCA1`（`CompanionNetworking.java`、`MediaPreviewNetworking.java`、`MediaConfigNetworking.java`、`CombatNetworking.java`、`CombatMotionNetworking.java`）は未改変。新設チャネルは `fugu:combat_tree_s2c`（`FCT1`）と `fugu:combat_tree_c2s`（`FCR1`）に完全独立。
3. **FCT1 / FCR1 バイナリ・JSON 互換**:
   - サーバー側 `fugu-combat/.../CombatTreeProtocolCodec.java` とクライアント側 `fugu-companion-client/.../CombatTreeProtocolCodec.java` でマジック（`0x46435431` / `0x46435231`）、バージョン `1`、ヘッダー長（S2C: 10B / C2S: 8B）、上限（262,144B / 256B）、ルートおよびノード JSON 全キー、`excl: null` の安全な吸収が一致。
4. **キャンバスシザークリッピング・画面遷移安全性**:
   - `CombatRuneTreeScreen.java:229-256` で `enableScissor(0, TOP_BAR_H, width, canvasBottom)` を `try/finally` で確実に閉じており、ノード・エッジ・ラベルが上下バーに重ならない。
   - `CombatTreeNetworking.java:49` および `CombatMenuScreen.java:578-582` は `setScreen` のみ使用（`setScreenAndShow` 未使用）。`FuguCompanionClient.java:113` で切断時に `CombatRuneTreeState.get().clear()` を確実に呼んでいる。
5. **トップバー / ボトムバー基本配置（`640x360` および `427x240`）**:
   - `640x360`（`guiScale=2`）ではタブ8個が `x=4..520`、2段目が SPバッジ `4..480`・検索枠 `484..612`・閉じる `616..636`、下段ボタンが `x=4..248`（ステータス残り 380px）で衝突なし。
   - `427x240`（`guiScale=3`）でもコンパクトモードによりタブ `4..420`、2段目 SPバッジ `4..305`・検索枠 `309..399`・閉じる `403..423`、下段ボタン `4..184`（ステータス残り 231px）で横はみ出しなし。
6. **インベントリ基本配置（`640x360` 通常時 & レシピブック展開時）**:
   - `InventoryRuneBuffOverlay` は `AbstractContainerScreenAccessor` 経由で実際の `leftPos + imageWidth` に追従するため、`640x360` で通常時 `x=414..636`（幅222px）、レシピブック展開時 `x=491..636`（幅145px）へ自動退避し、インベントリ本体・左の `InventoryEnchantOverlay`（`x=8..230`）・上部の `InventoryCombatTabOverlay`（`x=334..408, y=75..95`）のいずれとも衝突しない。`427x240` レシピブック展開時は余白 39px < 56px のため安全に非表示になる。

---

## P0 指摘事項（致命的欠陥・シナリオ確実失敗）

### P0-1: `ks_blood_magic`（自然回復 -100%）を自然回復テストの前に解放・装備しており確実失敗
- **場所**:
  - `distribution/live-test/scenarios/combat-reborn-p6-runes.mjs:473-485`
  - サーバー根拠: `fugu-combat/src/main/java/dev/fugu/combat/core/RuneEffectAggregator.java:346-350`, `fugu-combat/src/main/java/dev/fugu/combat/SoulService.java:74-82`
- **詳細**:
  - 474行目で `await unlockPathTo("ks_blood_magic")` を実行した直後の 477〜485行目で、ソウル自然回復による増加（`soulsAfterRegen > soulsBeforeRegen`）を検証している。
  - しかし `ks_blood_magic`（血魂転換）は `soulRegenScale = 0.0`（魂自然回復 -100%）を適用するため、`SoulService.tickRegen` は `rate <= 0.0` で即 `continue` し、ソウルは一切自然回復しない。
- **修正方針**:
  - 自然回復テスト（476〜485行目）を `ks_blood_magic` 解放**前**に実施する。その後に `ks_blood_magic` を解放してから「通常攻撃による魂獲得（自然回復 0/s なので偽陽性も防げる）」および「ソウル 0 での血魂転換 HP 肩代わり発動」を検証する順序に並び替える。

### P0-2: ライブシナリオで戦闘プール SP 予算が不足し Step 3 で確実失敗
- **場所**:
  - `distribution/live-test/scenarios/combat-reborn-p6-runes.mjs:426, 446-463, 472-474`
  - サーバー根拠: `fugu-combat/src/main/java/dev/fugu/combat/core/CombatXpCurve.java:8, 20-22, 70-73`, `fugu-combat/src/main/java/dev/fugu/combat/core/RuneTreeRegistry.java:476-488, 551-564`
- **詳細**:
  - 426行目の `/combat runexp combat 20000` で得られる総戦闘 SP は `DEFAULT_COMBAT_BASE_SP(6) + 閾値10段(10) = 16 SP`。
  - Step 2 で `ks_glass_cannon` 経路（`g_c_atk1`1 + `g_c_atk2`1 + `g_c_reach1`1 + `g_c_slash1`1 + `g_c_boss`2 + `g_c_heavy`2 + `ks_glass_cannon`3 = **11 SP**）を解放後、`TOGGLE`（装備解除のみ・SP未返還）で残 SP は **5 SP** になる。
  - 続く Step 3 で `ks_soul_tyrant`（**9 SP**）と `ks_blood_magic`（追加 **7 SP**）の計 **+16 SP（合計 27 SP）** を消費しようとするため、`INSUFFICIENT_SP` で確実にタイムアウト失敗する。
- **修正方針**:
  - Step 3 冒頭で `RESPEC:combat` を行うか、`/combat runexp combat` の付与量を増やす（例: `80000` で 28 SP、`100000` で 32 SP）。

### P0-3: 両シナリオでネクロマンサー切替後に職 XP を付与しておらず、死霊覇王解放が SP 不足で確実失敗
- **場所**:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/CombatP6BotScenario.java:240, 482, 499-527`
  - `distribution/live-test/scenarios/combat-reborn-p6-runes.mjs:424, 428, 555-560`
  - サーバー根拠: `fugu-combat/src/main/java/dev/fugu/combat/CombatCommand.java:396-414`, `fugu-combat/src/main/java/dev/fugu/combat/core/CombatXpCurve.java:12, 80-83`, `fugu-combat/src/main/java/dev/fugu/combat/core/RuneTreeRegistry.java:1127-1137`
- **詳細**:
  - `/combat runexp job 20000` は**その時点のアクティブジョブ（`data.job()`）のみ**に XP を加算する（ジョブ別プール）。
  - 両シナリオとも `hunter`（または初期状態）のときに一度だけ `combat runexp job 20000` を送り、後から `necromancer` に転職した際にネクロマンサー向けの `combat runexp job 20000` を送っていない。
  - 新規状態のネクロマンサーの職 SP は `DEFAULT_JOB_BASE_SP = 5 SP` のみだが、`necromancer_ks_legion_lord` 最短経路は `necro_r_minion1`(1) → `necro_r_soul1`(1) → `necro_r_march1`(1) → `necro_r_horde1`(1) → `necro_r_legion`(2) → `necromancer_ks_legion_lord`(3) の **9 SP** が必要となり、100% `SP不足` で失敗する。
- **修正方針**:
  - 両シナリオで `necromancer` に転職した直後に `/combat runexp job 20000` を実行し（および `RESPEC:job:necromancer` で汚れ状態を初期化してから）、`necromancer_ks_legion_lord` 経路を解放する。

### P0-4: 両シナリオの「ミニオン 4体超（最大6体）」検証が CD・寿命計算上達成不可能（＋`.mjs` の RCON コマンドが無効）
- **場所**:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/CombatP6BotScenario.java:726-770`
  - `distribution/live-test/scenarios/combat-reborn-p6-runes.mjs:568-588`
  - サーバー根拠: `fugu-combat/src/main/java/dev/fugu/combat/core/CombatSkills.java:412-421`, `fugu-combat/src/main/java/dev/fugu/combat/NecromancerSkillExecutor.java:241-245`, `fugu-combat/src/main/java/dev/fugu/combat/NecroMinionManager.java:53`, `fugu-combat/src/main/java/dev/fugu/combat/CombatCommand.java:95`
- **詳細**:
  1. **CD と寿命の時間破綻**: 未進化 `common` の `necromancer_summon` は 1回につき **2体** 召喚・基本 CD **12.0秒**・寿命 **20.0秒**。経路上の `necro_r_march1`（CD短縮 +6%）と `necro_r_legion`（+12%）の合計 18% CDR を適用しても実効 CD は **`ceil(12000 * 0.82) = 9,840 ms`（9.84秒）**。
     - `.mjs:576` は 1ループ `1,200 ms` 待機＋RCON 応答待ちのため、1回目（`t=0s`, 寿命 `t=20.0s`）→ 2回目（`t≈10.8s`）→ 3回目（`t≈21.6s`）となり、3回目発動前に1回目の2体が `t=20.0s` で自然消滅してしまい、同時存在数は常に最大 **4体** で止まる。
     - `CombatP6BotScenario.java:744, 761` も 1回目後に `tickWait=4`（0.2s）、2回目以降は `subTicks % 20 == 0`（1.0s間隔）でしか発動しないため、2回目が `t≈10.2s`、3回目が `t≈20.2s > 20.0s` となり同様に **4体超に到達不能**。
  2. **RCON コマンド無効（`.mjs:571`）**: `execute at ${BOT1} run elite souls 100` は RCON（`ConsoleCommandSender`）のまま実行され、`CombatCommand.onCommand:95` の `if (!(sender instanceof Player))` で毎回拒否される（`execute at` は実行主体を変えない）。
- **修正方針**:
  - 以下のいずれか（複数併用推奨）で確実に 5〜6 体同時生存させる:
    - `necromancer_ks_bone_sovereign`（`necromancer_summon` CD -2.0s）も併用する、または `necromancer_ult`（守護者+従者召喚）を併用する、または召喚スキルを `evolved`（1回 3体召喚）で付与する。
    - ポーリング間隔を短縮し（例: Bot側は `remCd <= 0L` で即発動＋短い再送ガード、`.mjs` は 250〜300ms 間隔）、`.mjs:571` の無効 RCON 行を削除する（初期 100 ソウルで 3回召喚＝30 ソウルは十分賄える）。

### P0-5: `CombatP6BotScenario` のクリーンアップ 3プールリスペックがレート制限ドロップ＆戦闘中拒否で全失敗しつつ PASS 扱いになる
- **場所**:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/CombatP6BotScenario.java:787-846`
  - サーバー根拠: `fugu-combat/src/main/java/dev/fugu/combat/core/CombatTreeProtocolCodec.java:650-668`, `fugu-combat/src/main/java/dev/fugu/combat/RuneTreeBridge.java:130, 190-211`, `fugu-combat/src/main/java/dev/fugu/combat/CombatModeService.java:27, 99-105, 157-172`
- **詳細**:
  1. `tickCleanupRespecAndHunter`（817〜819行目）が `respecPool("combat")` / `respecPool("life")` / `respecPool("job:necromancer")` の 3パケットを**同一 tick（間隔 0ms）で連続送信**している。サーバー側 `C2sRateLimiter` は `MIN_INTERVAL_MS = 40L` のため、2件目・3件目が黙ってドロップされる。
  2. 直前の `LEGION_SUMMON_SECOND` でスキル発動時に `markCombat` が記録され、`IN_COMBAT_WINDOW_MS = 8_000L`（8秒）の戦闘中フラグが立つ。`combat mode life` に切り替えても `lastCombatMs` はクリアされないため、1〜3秒後に走る `RESPEC:combat` すら `"戦闘中はリスペックできません"` で拒否される。
  3. `tickCleanupRespecAndHunter` はリスペック結果（`combatSp == combatSpTotal` 等）を一切検証せず 4 tick 後に `PASS` を記録して終了するため、ボットアカウントにルーン解放状態が残留する。
- **修正方針**:
  - `inCombat()` が解除されるまで（または `CombatRuneTreeState` の `inCombat == false` になるまで 8秒強）待機してから、1プールずつ 2〜3 tick（>=100ms）以上空けて送信し、各プールの `sp == spTotal` をスナップショットで確認してから `PASS` とする。

---

## P1 指摘事項（顕著なUI/UX不具合・不安定テスト・検証漏れ）

### P1-1: 検索ボックスフォーカス中に `W`/`A`/`S`/`D`/`=`/`-` を打つと盤面が勝手にパン・ズームする
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatRuneTreeScreen.java:792-826`
- **詳細**:
  - `EditBox.keyPressed` は文字入力キー（`W`, `A`, `S`, `D`, `=`, `-` 等）に対して `false` を返す（文字入力自体は `charTyped` で処理される）。
  - 797行目の `if (super.keyPressed(event)) return true;` が `false` になった後、そのまま 801〜825行目のパン・ズーム分岐へフォールスルーするため、検索欄に `"ward"` / `"soul"` / `"shadow"` や日本語ローマ字（`sa`, `wa`, `da` 等）を打つたびに背景ツリーが激しく移動・拡縮する。
- **修正方針**:
  - `searchBox != null && searchBox.isFocused()` のブロック末尾で `return super.keyPressed(event);`（または `return false;` ではなくカメラ操作をバイパスして `return true;` / 必要な編集キー以外をスキップ）し、フォーカス中はパン・ズームキーを実行しない。

### P1-2: `MIN_ZOOM = 0.26f` が高すぎて `640x360`（`guiScale=2`）で 360° ツリー全体が収まらず上下が見切れる
- **場所**:
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/combat/CombatRuneTreeState.java:70, 203-227`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatRuneTreeScreen.java:956-961`
  - `fugu-companion-client/src/test/java/dev/fugu/companion/client/combat/CombatRuneTreeStateTest.java:401-455`
- **詳細**:
  - `640x360` では `canvasHeight = 360 - 46 - 24 = 290px`（中央から上下各 `145px`）。
  - 実ツリーの最外周半径は戦闘 `r=900`、生活 `r=835`、各職 `r=745` であり、`fitZoomForBounds` の理論値（戦闘: `0.1195f`）が `MIN_ZOOM = 0.26f` にクランプされる。
  - その結果、`900 * 0.26 = 234px > 145px` となり、初期表示・`中央戻す`・証跡スクショ `01-rune-tree-combat-360.png` / `03-rune-tree-life-360.png` のすべてで上下のキーストーン群（`|y| > 558`）がクリッピングされて見えない。
  - 既存単体テスト `CombatRuneTreeStateTest:402-455` は `±220, ±180` の小さい座標しかテストしていないため検出できていない。
- **修正方針**:
  - `MIN_ZOOM` を `0.14f`〜`0.15f` 程度まで下げ（`fitZoomForBounds` の余白係数も合わせて調整）、`CombatRuneTreeStateTest` に実寸 `±900` ノードを `640x360`（キャンバス高 `290`）に収めるアサーションを追加する。

### P1-3: 職 SP バッジの表示名・枠色が「閲覧中タブの SP 数値」と食い違い、かつ 34px 固定で過剰省略される
- **場所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatRuneTreeScreen.java:499-509`
  - `fugu-combat/src/main/java/dev/fugu/combat/RuneTreeBridge.java:236, 242-243`
- **詳細**:
  - サーバーは `viewedJob`（閲覧中ジョブタブ、非ジョブタブ時はアクティブジョブ）の `jobSp`/`jobSpTotal` を送信しているが、クライアントは常に `snapshot.activeJobDisplay()` と `viewThemeColor(snapshot.activeJob())` で第3バッジを描画している。
  - たとえば現在ジョブが `ハンター` のまま `死霊`（ネクロマンサー）タブを開くと、ネクロマンサーの SP が「ハンター:5/5」として表示される。
  - さらに `trim(jobTag, 34)` がハードコードされているため、`640x360` でピル幅が `156px` あるにもかかわらず「ネクロ…」「ウォー…」と不必要に途中で切れる（`drawPill` 側で `w - 4` によるトリムが既にある）。
- **修正方針**:
  - 閲覧中ビューが6職のいずれかならその職名・テーマ色（そうでなければ `activeJobDisplay`）をラベルに使い、`trim(jobTag, 34)` の固定 34px 制限を撤廃してピル幅に任せる。

### P1-4: ツールチップのヘッダー2行が折り返し・切り詰めされずカード枠外にはみ出す
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatRuneTreeScreen.java:623-624, 657, 676`
- **詳細**:
  - `benefit` / `drawback` / `synergy` / `actionHint` は `addWrappedTooltipLines(..., maxCardW - 12)` で折り返されるが、623行目（ノード名＋ティア）と 624行目（`"状態: " + stateBadge + "  |  系統: " + node.branch() + " (" + node.cost() + " SP)"`）はそのまま `rows.add(...)` される。
  - `cardW` は `Math.min(maxCardW, ...)`（最大 248px）に制限される一方、676行目の `g.text(...)` は幅制限なしで描画するため、長い状態・系統名（例: `"状態: 解放済・未装備  |  系統: 死霊軍団・魂喰 (3 SP)"`）や `width < 264` の狭画面では右枠線を突き抜ける。
- **修正方針**:
  - 623〜624行目も `addWrappedTooltipLines` を通すか、状態行と系統行を 2 行に分離して必ず `maxCardW - 12` 以内に収める。

### P1-5: 「効果一覧」ミニパネル表示中に背後のノードへクリック・ホバーが貫通する
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatRuneTreeScreen.java:234-237, 547-564, 720-738`
- **詳細**:
  - ミニマップに対しては `isOverMinimap(...)` でホバー判定とクリック判定を除外しているが、`showSummaryPanel` が `true` のときに描画される左下ミニパネル（`640x360` で `x=6..256`）は除外されていない。
  - そのためパネル上をクリックすると下に隠れたノードを誤解放／誤トグルし、マウスを乗せるだけでも裏のノードのツールチップが重なって表示される。
- **修正方針**:
  - `summaryPanelRect()` ヘルパーを追加し、`inCanvas` および `mouseClicked` でミニパネル領域内のイベントを吸収する。

### P1-6: `InventoryRuneBuffOverlay` がポーション効果 4〜5 個＋多数ルーン時にポーション枠の上へ引き戻されて重なる
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/InventoryRuneBuffOverlay.java:81-104`
- **詳細**:
  - 81〜94行目でアクティブなポーション効果カードの下端 `effectsBottom`（`97 + 5*33 + 4 = 266`）まで `y` を押し下げているが、直後の 101〜103行目で `if (y + estimatedHeight > maxBottom) y = Math.max(4, maxBottom - estimatedHeight);` を実行するため、折り返し行数が 12 行を超えると `y` が `266` より上へ引き戻され、ポーション効果カードと文字が直接重なる。
- **修正方針**:
  - ポーション効果が存在する場合の `y` 下限を `minY = effectsBottom` に固定して上方向へ戻さない（収まらない分は `maxBottom` で安全に打ち切り、末尾に `…他N行` を出すなど）。

### P1-7: `InventoryRuneBuffOverlay` の折り返し2行目以降で緑・赤・紫の色分けが失われ水色になる
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/InventoryRuneBuffOverlay.java:97, 111-116, 121-167`
- **詳細**:
  - `wrap(font, lines, maxCharsPx)` で物理行リスト `List<String>` に分割してから、各物理行に対して `colorFor(line)`（`+` / `-` / `★` の先頭一致）を評価している。
  - サーバーは `appendGroupedLines(..., 3)` で3項目を ` / ` 結合して送るため、レシピブック展開時（`maxWidth=145px`）や長文の代償行では容易に2行目へ折り返され、2行目以降が先頭記号を失って `BODY_ICE`（水色）で描画される。
- **修正方針**:
  - 論理行ごとに `int color = colorFor(rawLine)` を先に決定し、`record StyledLine(String text, int color)` として折り返し結果を保持する。

### P1-8: シナリオ実装の脆弱な前提・検証漏れ（カーソル中心ズレ、未選択ジョブ見逃し、スロット番号決め打ち、自然回復との混線）
- **場所**:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/CombatP6BotScenario.java:238-241, 272, 338-347`
  - `distribution/live-test/scenarios/combat-reborn-p6-runes.mjs:493-519, 531-543, 572-575`
- **詳細**:
  1. **カーソル座標の 11px ズレ（`CombatP6BotScenario.java:339`）**: キャンバス中心 `cy = (46 + height - 24) * 0.5 = 191` に対し、`setTestCursorForTest(width * 0.5, height * 0.5)`（`y = 180`）を渡している。`zoom=0.90f` の KEYSTONE（ヒット半径 17.4px）で辛うじて当たっているだけで、倍率やノード種別が変わると即失敗する。
  2. **ジョブ未選択・事前汚れ耐性不足（`CombatP6BotScenario.java:238-241, 272`）**: 参加時にジョブ未選択だと `combat runexp job` が失敗するが、272行目は `jobSpTotal() > 0`（基本値 5 で常に真）しか検証しない。また `combat` / `life` の事前リスペックを行わないため、過去実行の残骸があると SP 不足で落ちる。
  3. **スキル枠の決め打ち（`combat-reborn-p6-runes.mjs:534, 574`）**: 血魂転換テストの `SKILL:3` は「ハンター初期 4 スキル構成で slot 3 が `hunter_ult`」前提だが、過去シナリオで通常スキルが 4種以上倉庫にあると `ClassService.bindBestOwnedSkillsForJob` が ULT を slot 5 へ移動し、slot 3 が 0 魂スキル（`hunter_backstep`）になって失敗する恐れがある。`SKILL:1`（罠・10魂）や明示的 `/loadout set` を使う方が安全。`SKILL:0`（`necromancer_summon`）も同様。
  4. **通常攻撃魂獲得の偽陽性リスク（`combat-reborn-p6-runes.mjs:493-519`）**: `statusPreHit`（494行目）と `statusPostHit`（515行目）の間に `COMMAND_GAP_MS = 11_000` の待機が入る。自然回復が有効な状態でこれを実行すると、通常攻撃の魂獲得が機能していなくても 11 秒間の自然回復で `soulsAfterHit > soulsBeforeHit` が通ってしまう（P0-1 修正と合わせて `ks_blood_magic` 装備後に通常攻撃魂獲得を検証すれば自然回復 0/s で厳密に分離できる）。

---

## P2 指摘事項（軽微な仕上げ・UX改善）

### P2-1: クライアント側 `CombatTreeProtocolCodec.isValidAction` とサーバー側の軽微な仕様差
- **場所**: `fugu-companion-client/src/main/java/dev/fugu/companion/client/combat/CombatTreeProtocolCodec.java:44-45, 144-161` vs `fugu-combat/src/main/java/dev/fugu/combat/core/CombatTreeProtocolCodec.java:90-139`
- **詳細**: サーバーは `OPEN`, `CLOSE`, `REFRESH`, `OPEN:job`, `RESPEC:job` および最大 64文字ノード ID を許可し、`RESPEC:job:<job>` を6職ホワイトリストで検証するが、クライアントはこれら単体コマンドを非許可、ノード ID 上限 48文字、`RESPEC:job:<id>` は汎用正規表現としている。現行呼び出しでは実害なし。

### P2-2: ノード上からのドラッグ開始で即座に解放／トグルが発火する
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatRuneTreeScreen.java:727-736`
- **詳細**: `mouseClicked`（押下時）に即 `activateNode` を呼ぶため、ノード密集部からドラッグ移動しようとして誤解放・誤トグルしやすい。`mouseReleased` 時にドラッグ距離が一定（例: 4px）未満なら発火する設計が望ましい。

### P2-3: 検索ジャンプ操作の案内不足・`ESC` 挙動・ビューリセットキー欠如
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatRuneTreeScreen.java:164-170, 786-827`
- **詳細**: 検索一致ノードへのジャンプは検索欄フォーカス中の `Enter` のみで、次候補ボタンや `"Enterで移動"` ガイドがない。また検索欄フォーカス中に `ESC` を押すとフォーカス解除ではなく画面全体が閉じる。`R` キーによるビューリセットも未実装。

### P2-4: ミニマップ上の現在表示枠（白枠）が上下バー高さ分ズレる
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatRuneTreeScreen.java:598`, `fugu-companion-client/src/main/java/dev/fugu/companion/client/combat/CombatRuneTreeState.java:299-335`
- **詳細**: `viewportRectOnMinimap` に全画面サイズ `(width, height)` を渡しており、`TOP_BAR_H=46` / `BOTTOM_BAR_H=24` の差し引きと中心 Y オフセット（+11px）が反映されていない。

### P2-5: ルーン未装備時の `InventoryRuneBuffOverlay` 表示方針と背景視認性
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/InventoryRuneBuffOverlay.java:52-55, 105-118`, `fugu-combat/src/main/java/dev/fugu/combat/core/RuneEffectAggregator.java:1704-1706`
- **詳細**: ルーン未装備時でもサーバーが `["ルーン効果 [未装備]", "※ /runes で解放＆装備"]` を返すため、`lines.isEmpty()` にならずインベントリ右に常時 2 行表示される（案内用途として意図通りなら問題なし）。また背景矩形なし（影付き文字のみ）のため明るい背景では若干読みにくいが、左の `InventoryEnchantOverlay` と視覚トーンは統一されている。

---

## 6. Round 2 再監査結果（2026-12-04）

- **最終判定**: **PASS**
- **残存件数**: **P0: 0 件 / P1: 0 件 / P2: 0 件**（Round 1 指摘 全 18 件の解消および非退行を確認）
- **監査方法**: ソースコード未改変で修正済みクライアント・Bot・ライブシナリオ各ファイルとサーバー実装を突合精査

### 6.1 P0 解消確認（5/5 解消）

| ID | 判定 | 確認内容・根拠 |
| --- | :---: | --- |
| **P0-1** | **解消** | `combat-reborn-p6-runes.mjs:473-560` で自然回復検証を `ks_blood_magic`（自然回復 -100%）解放**前**に実施。その後 `ks_soul_tyrant` → `ks_blood_magic` の順で解放・装備確認した上で、自然回復 0/s 下での通常攻撃魂獲得（偽陽性ゼロ・ハスク生存確認付き）と、ソウル 0 での `SKILL:0`（`hunter_rain`、消費 20→実効 17、HP 肩代わり `6.8` で安全発動）を検証。`CombatP6BotScenario.java` は `ks_soul_tyrant`（-80%、実効回復 `1.14/s`）のみ装備のため自然回復観測に支障なし。 |
| **P0-2** | **解消** | 両シナリオ（`combat-reborn-p6-runes.mjs:427-429`、`CombatP6BotScenario.java:261-263`）とも `combat` / `life` / `job` に `120000` XP を付与。`CombatXpCurve` 実計算で戦闘 **36 SP**（`.mjs` 所要 27 SP に対し +9 SP 余裕）、生活 **31 SP**（所要 ~11 SP）、職 **41 SP** となり、`CombatP6BotScenario.java:280-282` の下限確認（30 / 25 / 15）も確実に通過。 |
| **P0-3** | **解消** | 両シナリオとも `necromancer` 転職直後に `/combat runexp job 120000` を実行（`.mjs:569-577`、`CombatP6BotScenario.java:544-616`）。死霊職プールに **41 SP** が付与され、事前 `RESPEC:job:necromancer` 後に `necromancer_ks_legion_lord`（9 SP）＋`necromancer_ks_bone_sovereign`（9 SP）の計 **18 SP** を確実に解放可能。 |
| **P0-4** | **解消** | 両シナリオで `necromancer_ks_legion_lord`（召喚上限 6 体、`necro_summon_doctrine` 排他）と `necromancer_ks_bone_sovereign`（排他なし、`necromancer_summon` CD `-2.0s`）を併用。経路上 CDR 合計 `6+12+6+10 = 34%`（サーバー上限 60% 内）により `CooldownMath.effectiveMillis(12000, 34, 60) = 7920ms` から `SkillService:376-381` で `-2000ms` され、実効 CD **5.92 秒** vs 寿命 **20.0 秒**（`NecroMinionManager.DEFAULT_LIFETIME_MS`）。3 回召喚（`t≈0s, 6.0s, 12.0s`）で **6 体同時生存（約 8 秒の余裕）** を 20 秒以内に確実に達成。スキル ID（`hunter_rain` / `necromancer_summon`）および `/elite give ... 1 common` → `/combat migrate` → `/loadout set 1 ...` の応答形式（`§aスロット 1 = <id>`）を `CombatCommand:123-138`・`CombatGui:809-835` で一致確認済み。無効 RCON 行も撤去済み。 |
| **P0-5** | **解消** | `CombatP6BotScenario.java:930-1084` で `lastCombatActionMs` から `>= 9.5s` かつ `!treeSnap.inCombat()` 経過を待機（8 秒戦闘中ウィンドウ超過）後、`RESPEC:combat` → `RESPEC:life` → `RESPEC:job:necromancer` を各 `tickWait = 3`（150ms > 40ms レート制限）間隔で順次実行し、各段階および最終確認で全 3 プールの `sp == spTotal` を検証。`.mjs:652-687` も同様に `9.5s` 待機＋`150ms` 間隔＋独立性＆全返還検証を実装済み。 |

### 6.2 P1・P2 解消確認（13/13 解消）

| ID | 判定 | 確認内容・根拠 |
| --- | :---: | --- |
| **P1-1** | **解消** | `CombatRuneTreeScreen.java:858-864` で `searchBox.isFocused()` 中は `Enter` 以外のキーを `super.keyPressed(event)` で即時 return し、`W/A/S/D/=/−/R` へのフォールスルーを完全に遮断。 |
| **P1-2** | **解消** | `CombatRuneTreeState.java:70-72` で `MIN_ZOOM = 0.14f`、`DEFAULT_ZOOM = 0.17f` へ調整。`640x290` キャンバスで `r=900` ノード外縁が `126 + 5 = 131px <= 145px`（上下 14px 余白）に収まり、`CombatRuneTreeStateTest.java:454, 472-489` に `±900` 境界アサーションを追加済み。 |
| **P1-3** | **解消** | `CombatRuneTreeScreen.java:511-533, 1096-1119` で閲覧中タブが 6 職ならその職名・テーマ色（非職タブ時は `activeJob`）を第 3 SP バッジに使用し、固定 `trim(jobTag, 34)` を撤廃して `drawPill` 幅基準のトリムへ統一。 |
| **P1-4** | **解消** | `CombatRuneTreeScreen.java:658-660` でタイトル行・状態行・系統行を分離し全行 `addWrappedTooltipLines(..., maxCardW - 12)` 経由で折り返し描画。カード枠外はみ出しゼロ。 |
| **P1-5** | **解消** | `CombatRuneTreeScreen.java:243, 758-760, 1071-1094` に `summaryPanelRect` / `isOverSummaryPanel` を追加し、効果一覧ミニパネル領域のホバー・クリック貫通を確実に吸収。 |
| **P1-6** | **解消** | `InventoryRuneBuffOverlay.java:102-162` でポーション表示時は `startY >= potionBottom + 6` を維持して上方向引き戻しを禁止（`if (!hasPotions && ...)` に限定）。縦余白不足時はポーション右またはインベントリ上へ安全退避し、収まらない行は `...他 N 件` で打ち切り。 |
| **P1-7** | **解消** | `InventoryRuneBuffOverlay.java:36, 184-212` で `StyledLine(text, color)` を導入し、論理行ごとの `colorFor(line)` を折り返し 2 行目以降にも保持。 |
| **P1-8** | **解消** | `CombatP6BotScenario.java:409, 1066-1069` で `canvasCenterY()` を使用（11px ズレ解消）、参加時のハンター選択・事前リスペック・十分 SP 確認を追加。`.mjs:496-498, 581-583` で `/loadout set 1` 明示バインド化、通常攻撃魂獲得の自然回復 0/s 分離を実施済み。 |
| **P2-1** | **解消** | クライアント `CombatTreeProtocolCodec.java:33-46, 145-172` が `OPEN`/`CLOSE`/`REFRESH`/`OPEN:job`/`RESPEC:job`・64 文字ノード ID・6 職ホワイトリストでサーバー側と完全一致（`CombatRuneTreeStateTest.java:149-217` 検証済み）。 |
| **P2-2** | **解消** | `CombatRuneTreeScreen.java:769-817` で押下時は候補記録のみとし、`mouseReleased` 時に最大移動距離 `< 5px`（`dragDistSq < 25.0`）のクリックのみ `activateNode` を発火。 |
| **P2-3** | **解消** | `CombatRuneTreeScreen.java:170, 188, 561, 847-868` で検索ヒント `(Enter移動)`・ステータス件数表示、`ESC` 時の検索フォーカス優先解除、`R` キーによる全体表示リセットを実装済み。 |
| **P2-4** | **解消** | `CombatRuneTreeState.java:318-359` にキャンバス上下範囲対応 `viewportRectOnMinimap` を追加し、`CombatRuneTreeScreen.java:631-634` で上下バー除外済みの `canvasH` を渡して白枠の縦ズレを解消（`CombatRuneTreeStateTest.java:542-552` 検証済み）。 |
| **P2-5** | **解消** | `InventoryRuneBuffOverlay.java:25-26, 57-70, 169-170` で空／空白行のみ時は完全非表示、表示時は半透明ダーク背景（`0xCC111827`）＋枠線（`0xFF334155`）で視認性を確保。 |

### 6.3 境界・非退行確認（すべて合格）

- **Bot コード非混入**: `fugu-companion-fabric/src/main`、`fugu-companion-fabric/src/client`、`fugu-companion-client/src/main` 全体で `clientBot` / `BotScenario` / `dev.fugu.companion.bot` 参照 **0 件**。`fugu-companion-fabric/build.gradle.kts:22-30` の Mod 分離維持。
- **凍結プロトコル非改変**: `CompanionNetworking.java`、`MediaPreviewNetworking.java`、`MediaConfigNetworking.java` は未改変。`CombatTreeNetworking.java` は独立チャネル（`FCT1` / `FCR1`）のみ、`setScreen` 使用・切断時 `CombatRuneTreeState.get().clear()` 維持。

