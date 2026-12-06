# B-169 独立パトロール監査レポート B（ワイヤープロトコル・Companion クライアント／UI・`PetCompanionBridge`・隔離/衛生）

- **監査日**: 2026-12-06
- **監査担当**: Independent Patrol Auditor B（Gemini 4 Neon XHigh・読み取り専用監査）
- **対象 worktree / ブランチ**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b169-pet-reborn`（`feat/b169-pet-reborn`）
- **監査対象**:
  1. ワイヤープロトコル完全一致（`FPT1` / `FPA1` / `FPH1` v1）: `PetWireCodec.java` ⇄ `PetProtocolCodec.java` (+ `PetSnapshot`/`PetAction`/`PetHudSnapshot`) ⇄ 計画書 §3
  2. サーバーブリッジ: `PetCompanionBridge.java`（および連携先の `PetCommand.java`, `PetGearGui.java`, `PetGearListener.java`, `PetHubGui.java`）
  3. Companion UI・HUD・状態管理: `PetTerminalScreen.java`, `PetStatusHudOverlay.java`, `PetNetworking.java`, `PetLayoutMath.java`, `PetClientState.java`, `FuguCompanionClient.java`
  4. 隔離＆リポジトリ衛生: `src/clientBot`（`PetUiBotScenario.java`, `FuguClientBotMod.java`）, `build.gradle.kts`, `git status`

---

## エグゼクティブサマリー

| 重大度 | 件数 | 判定 | 主な内容 |
|---|---:|:---:|---|
| **P0 (Blocker)** | **0** | PASS | プロトコル不一致・クラッシュ・`BOT_HITS`・禁止ファイル改変はいずれも 0 件 |
| **P1 (Major)** | **5** | **FAIL** | `TOGGLE_HUD` 180° 位相反転デシンク、`OPEN_GEAR` 遷移レースによる `PetGearGui` ソフトロック、`GEAR` タブの GUI Scale 3 溢れ重畳、WCAG AA コントラスト違反 3 箇所、`PetUiBotScenario` 2 回連続実行の確実失敗 |
| **P2 (Minor)** | **7** | 要改善 | 左一覧 8 匹以上時のスクロール表示重なり、`OVERVIEW` 7 ボタン切り詰め、`BACK_HUB` のクラシック強制復帰、`SOUL` ヘッダ不一致、端末 UI 細部、`tickHud` 毎 10t 再送、`-0.0d`/ロケール微小差 |
| **総合判定** | — | **FAIL** | **B-169 完了基準（P0:0 / P1:0）未達。P1 の 5 件を修正後、再パトロール要** |

### 領域別スコアカード

| 監査領域 | 判定 | P0 | P1 | P2 | 所見要約 |
|---|:---:|---:|---:|---:|---|
| 1. Wire Protocol Parity (`FPT1`/`FPA1`/`FPH1` v1) | PASS | 0 | 0 | 1 | チャネル・4B マジック・v1・最大長・全 70 JSON キー・16 アクション・全 Enum・厳格 UTF-8 が完全一致 |
| 2. Server Bridge (`PetCompanionBridge`) | **FAIL** | 0 | 2 | 2 | レート制限・不正パケット耐性・Quit 片付け・`companion-required: false` は良好。一方で `TOGGLE_HUD` デシンクと `OPEN_GEAR` セッション復活レースあり |
| 3. Companion UI & HUD (`PetTerminalScreen` / `PetStatusHudOverlay` 等) | **FAIL** | 0 | 2 | 4 | 非ネオン・ミニ HUD 配置・`PetClientState.clear()` 永続設定保護は良好。一方で `GEAR` タブ縦溢れと WCAG AA 未達 3 箇所あり |
| 4. 隔離＆リポジトリ衛生 (`src/clientBot` / `git status`) | **FAIL** | 0 | 1 | 0 | 本番コードからの `clientBot` 参照 0 件、`STATUS.md`/`NEXT-CONTEXT.md`/`pins.json` 未変更を確認。ただし `PetUiBotScenario` が `classicPreferred=true` を残留させ 2 連続実行で必ず失敗 |

---

## P1 (Major) 指摘一覧（修正必須）

### [P1-1] `TOGGLE_HUD` でクライアント側・サーバー側フラグが 180° 逆相になり、Companion UI からミニ HUD を二度と ON に戻せない

- **該当箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/PetTerminalScreen.java:234-237, 1477-1482`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/PetNetworking.java:49-65`
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/pet/PetClientState.java:135-138`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetCompanionBridge.java:464-471`
- **現象と原因**:
  - `PetClientState.shouldRenderHud()`（L135-138）は `hudLocallyEnabled() && hud.visible() && !hud.entries().isEmpty()` を要求しており、クライアント側 `pet_hud.properties`（`hudLocallyEnabled`）とサーバー側 `pets.yml`（`hudEnabled`）の **両方が `true`** でないと HUD が描画されない。
  - 一方、`PetSnapshot.hudEnabled()` は `fugu-companion-fabric/src/client` 内で一切参照・同期されていない（参照 0 件）。`PetTerminalScreen.onToggleHud()`（L1477-1482）はローカルの `hudLocallyEnabled` を反転しつつサーバーへ相対トグル `TOGGLE_HUD` を送信し、`PetCompanionBridge.java:465-466` もサーバー側の現在値をそのまま反転する。
  - プレイヤーが `/pet hud off` またはクラシック 54 枠ハブ（スロット 6）で HUD を OFF にするか、既存の `pet_hud.properties=false` がある状態でサーバーへ接続すると、2 つのフラグが逆相（`local=true, server=false` または `local=false, server=true`）となる。
  - 以降、`PetTerminalScreen` 左下の `HUD: ON/OFF` ボタンを何回押しても `(true, false) ↔ (false, true)` が同時反転し続け、論理積は常に `false`。通知バーには `「同行ペットミニHUDを ON にしました」` と出るのにボタン表記は `HUD: OFF` で HUD も出ない矛盾状態に陥る。
- **推奨修正**:
  - `PetTerminalScreen` の表示状態を `boolean effectiveOn = PetClientState.get().hudLocallyEnabled() && snapshot.hudEnabled();` とし、クリック時の目標値 `boolean next = !effectiveOn;` を `PetClientState.get().setHudLocallyEnabled(next)` に設定した上で、`TOGGLE_HUD` の `arg` に `"ON"` / `"OFF"` を渡してサーバー側 `PetCompanionBridge` でも明示値がある場合は絶対設定（空なら従来互換トグル）とする。または `PetNetworking` 受信時に `PetClientState` と `snap.hudEnabled()` の整合を取る。

---

### [P1-2] `OPEN_GEAR` 遷移時のインフライト C2S レースで `PetGearGui` が強制上書きされ、サーバー側 `openByPet` がソフトロックする

- **該当箇所**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetCompanionBridge.java:342-356, 488-524`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/PetNetworking.java:53-65`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/PetTerminalScreen.java:1543-1555`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetGearGui.java:58-61, 88-92`
- **現象と原因**:
  - 通常単発クリックの `OPEN_GEAR` 遷移自体は、`PetCompanionBridge.handleOpenGear()`（L520-523）が `sendClosedSnapshot()`（`open=false`）→ `petGearGui.open()`（`ClientboundOpenScreenPacket`）の順で送り、`PetNetworking.java:62-64` も `instanceof PetTerminalScreen` 限定で閉じるため、通常順序でも逆順でも 27 枠 `PetGearGui` を誤クローズしない作りになっている。
  - **しかし重大な抜け道がある**: `PetCompanionBridge.handleAction()`（L355）が `sessions.computeIfAbsent(playerId, k -> new SessionState())` を用いており、**端末セッション終了後も任意の C2S アクション（`SELECT_PET` / `SET_TAB` / `TOGGLE_SIT` 等）を受信すると `st.open = true` のセッションを無条件に再生成し、`fugu:pet_s2c (open=true)` を送り返す**（`action.generation()` 未検証、かつサーバー側 `player.getOpenInventory()` が他 GUI を開いているかの検査もない）。
  - `PetTerminalScreen.onOpenGear()`（L1543-1550）は送信後に遷移ロックを張らないため、低速回線や素早い操作で「装備を着脱」直後に別行・別タブ・別ボタンをクリックすると、そのインフライト C2S が `PetGearGui` オープン直後にサーバーへ届く。
  - サーバーが再生成セッションから `open=true` スナップショットを送ると、`PetNetworking.java:57-60` が `active instanceof AbstractContainerScreen<?>`（＝開いたばかりの 27 枠 `PetGearGui`）に一致して `client.gui.setScreen(new PetTerminalScreen(null))` で **クライアント画面だけ強制上書き** する。`setScreen()` は `AbstractContainerScreen.onClose()` を呼ばないため `ServerboundContainerClosePacket` がサーバーへ届かず、`PetGearListener.onClose()` が発火しない。
  - 結果、`PetGearGui.openByPet` に `petId` が残留したままになり、再度「装備を着脱」を押しても `「そのペットの装備画面はすでに開いています」`（`PetGearGui.java:58-60`）で **そのペットの装備 GUI がソフトロック** する（加えて `petGearGui.open()` が `alreadyOpen` / `unreadable` で開けなかった場合も、L520-522 で既に Companion 端末を閉じてしまっている）。
- **推奨修正**:
  1. `PetCompanionBridge.handleAction()` で `sessions.computeIfAbsent` を廃止し、`SessionState st = sessions.get(playerId); if (st == null || !st.open) return;` とする（端末オープンは `/pet` および `PetHubGui` の `openTerminal()` 経由のみ）。さらに `player.getOpenInventory().getTopInventory().getHolder() instanceof PetGearGui.Holder` 等が開いている間は `open=true` を送らない。
  2. `PetTerminalScreen.onOpenGear()` / `onSwitchClassic()` に遷移中ガードを設け、応答待ちの追従クリック送信を抑止する。
  3. `PetNetworking.java:57-60` で `AbstractContainerScreen<?>` が開いているときは無条件 `setScreen` せず、`active.onClose()` を経由するか `active == null` のみに限定する（サーバー側切替時は `closeInventory()` が先行するため `active == null` で足りる）。
  4. `handleOpenGear()` では `petGearGui.open(player, entity)` の成否（`player.getOpenInventory().getTopInventory().getHolder() instanceof PetGearGui.Holder`）を確認してから、または失敗時に端末へ通知を戻す。

---

### [P1-3] `GEAR` タブの合計能力カードが GUI Scale 3（`427×240` / `455×256`）で `contentWell` を突き抜け `actionBar` ボタンに重畳する

- **該当箇所**:
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/pet/PetLayoutMath.java:121-134, 153-212`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/PetTerminalScreen.java:844-848, 926-1003`
- **現象と原因**:
  - `PetLayoutMath.gearSlotRect()`（L128）は `cellH = Math.max(18, Math.min(44, (innerH - gap) / 2))` と常に 2 段合計 96px（`pad 4 + 44 + gap 4 + 44`）を占有し、下部に描画される 5 行の合計能力カード（高さ約 62px 必要）のスペースを確保しない。
  - `PetTerminalScreen.renderGearTab()`（L926-1002）は `statY = lastBottom + 4`（`= cw.y() + 100`）からシザリングなしで固定オフセット `+5, +18, +30, +42, +54`（最下端約 `+60`）を描画する。
  - 1280×720 / GUI Scale 3（論理 `427×240`）での実測幾何:
    - `panelH = 240 - 12 - 15 = 213` → `contentWell.height() = 139`（`cw.bottom() = cw.y() + 139`）、`actionBar.y() = cw.y() + 142`。
    - `gearSlotRect` 2 段で `lastBottom = cw.y() + 96`、`statY = cw.y() + 100`、`statH = Math.max(36, 139 - 4 - 100) = 36`。
    - 4 行目 `weaponLine` が **`cw.y() + 142`**（`actionBar` 上端）、5 行目 `bondLine` が **`cw.y() + 154`**（`actionBar` ボタン中央）に描画され、**羊皮紙カードと `contentWell` の両方を突き抜けて下部ボタン（`装備画面を開いて着脱` / `チェストGUI`）と重なる**。
  - 1366×768 / GUI Scale 3（論理 `455×256`、`contentWell.height() = 155`, `statH = 51`）でも 5 行目が `statY + 54` で羊皮紙カード下端（`statY + 51`）をはみ出す（`sh < 267` で必ず発生）。
  - `PetProtocolAndLayoutTest.java:295` の最小検証解像度が `480×270`（`sh=270` は閾値 267 を 3px 上回る）で、合計能力カードの包含テストも無いため検出漏れしている。
- **推奨修正**:
  - `PetLayoutMath.gearSlotRect()` で下部サマリー領域（例: 66px）を差し引いて `cellH` を算出し、同時に `renderGearTab()` 側でも `statH` に応じた行間調整＋`enableScissor` を適用する。`PetProtocolAndLayoutTest` に `{427, 240}` / `{455, 256}` とサマリーカード包含チェックを追加する。

---

### [P1-4] WCAG AA（4.5:1 以上）コントラスト違反が 3 箇所存在（`MINECRAFT-UI-DESIGN-SYSTEM.md` §1.5 / §2.4 違反）

- **該当箇所**:
  1. `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/PetTerminalScreen.java:467-472, 508-515`（左一覧・非選択の魂ペット行）
  2. `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/PetTerminalScreen.java:467-472, 508-515`（左一覧・非選択の生存ペット行）
  3. `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/PetTerminalScreen.java:857-865, 902-909`（`GEAR` タブ・武器不可カード）
- **実測コントラスト比（WCAG 2.1 相対輝度算出・`shadow=false`）**:
  1. `TEXT_PRICE_GOLD` (`#754400`, L=0.0791) on `SLOT_TILE_LOCKED` (`#9A9A9A`, L=0.3231) → **2.89 : 1**（**4.5 未達**）
  2. `TEXT_PRICE_GOLD` (`#754400`, L=0.0791) on `SLOT_TILE_BG` (`#B6B6B6`, L=0.4678) → **4.01 : 1**（**4.5 未達**）
  3. `TEXT_SECONDARY` (`#555555`, L=0.0908) on `CARD_BG_DISABLED` (`#A4A4A4`, L=0.3712、`McGuiChrome.drawStoneCard` の `disabled=true` 背景) → **2.99 : 1**（**4.5 未達**。デザインシステム §2.4 は `#A4A4A4` 上に `TEXT_ON_DISABLED` `#333333` = 5.33:1 を規定）
- **補足**: `PetProtocolAndLayoutTest.paletteColorsMeetWcagAaContrast()` は `PANEL_BG` / `PARCHMENT_BG` / `MICRO_TAG_BG` のみ検査しており、実際の画面で多用される `SLOT_TILE_BG` / `SLOT_TILE_LOCKED` / `CARD_BG_DISABLED` 上の配色を検査していない。
- **推奨修正**:
  - 左ペイン `Lv.N` は選択行（`PARCHMENT_BG` `#ECE4D0` 上は 6.42:1）のみ `TEXT_PRICE_GOLD`、非選択行（`#B6B6B6` / `#9A9A9A`）は `McUiPalette.TEXT_PRIMARY`（`#222222`：それぞれ 7.85:1 / 5.65:1）に変更する。
  - `GEAR` タブの `locked=true` カード説明文（L908）は `locked ? McUiPalette.TEXT_ON_DISABLED : McUiPalette.TEXT_SECONDARY`（`#A4A4A4` 上 5.33:1）に変更する。

---

### [P1-5] `PetUiBotScenario` が `classicPreferred=true` を戻さず終了するため、必須の 2 回連続 `pet-ui` 検証が 2 回目で確実に FAIL する

- **該当箇所**:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/PetUiBotScenario.java:214-221, 244, 483, 526-531, 680-692`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetCommand.java:83-88, 111-127, 457-510`
- **現象と原因**:
  - 1 回目の `pet-ui` 実行中、`tickGearChestShot()`（L483）が `/pet classic` を送信すると、サーバー側 `PetCommand.handleClassic()`（L117）が `pets.yml` に `owners.<uuid>.classic-preferred: true` を永続保存する。
  - しかし `tickCleanup()`（L526-531）および `bestEffortCleanup()`（L680-692）は `pet admin clear-demo` のみ実行し、`PetCommand.clearDemo()`（L457-510）も `classicPreferred` を戻さない。さらに `tickJoinAndPrepare()`（L214-221）も `classicPreferred` を解除しない。
  - 同一検証スロットで 2 回目の `pet-ui` を実行すると、`tickHudWorldShot()`（L244）の `/pet` が `PetCompanionBridge.isCompanionCapable() == false` となり 54 枠クラシック GUI を開くため、`tickTerminalOpenWait()`（L251-259）が `PetTerminalScreen did not open via /pet` で **100% 失敗** する（B-169 計画書 §5「実クライアント OpenGL `pet-ui` 2 回連続 PASS」を直接阻害）。
- **推奨修正**:
  - `PetCommand.clearDemo()`（または `setupDemo()`）で対象プレイヤーの `rpgService.registry().setClassicPreferred(ownerId, false)` をリセットする（**注意**: `PetUiBotScenario.tickJoinAndPrepare()` で `/pet classic off` を送ると `handleCompanion()` が即座に端末を開いてしまい `01-pet-hud-world.png` 撮影を邪魔するため、サーバー側 `clearDemo()` / `setupDemo()` で無音リセットするか、`tickCleanup()` 末尾で `/pet classic off` 後に `closeCurrentScreen` を挟むこと）。

---

## P2 (Minor) 指摘一覧（改善推奨）

### [P2-1] 左ペイン 8 匹以上登録時のスクロール表示（`1-7/10`）が 7 行目のステータスバッジピルと重なる
- **該当箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/PetTerminalScreen.java:459-464, 521-531, 559-570`
- **詳細**: 標準 `442×256` で `petListWell`（高さ 200px）に 7 行（各 27px + gap 1px）が最下端 `well.bottom() - 3` まで詰まり、7 行目右端のステータスバッジピル（`well.bottom() - 14 .. well.bottom() - 5`）の上へ L562-569 が `scrollHint` を `well.bottom() - 8` で直接重ね描きする。登録上限 12 匹のため 8 匹目以降で確実に重畳する。
- **推奨修正**: `leftHeader` へ移すか、8 匹以上時のみ `petListWell` 下端に 9px 帯を予約して `petRowRect` を縮める。

### [P2-2] `OVERVIEW` タブ 7 ボタン行で標準 `442×256` にて `「チェストGUI」` ラベルが `…` 切り詰めになる
- **該当箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/PetTerminalScreen.java:201-202, 273-303, 2151-2165`
- **詳細**: 狼など `backpackEligible=true` のペット選択時、`actionBar`（幅 292px）に 7 ボタンが均等配置され 1 ボタン幅 39〜40px（`maxW = 33〜34px`）。`PetStoneButton` の縮小下限が `0.68f` のため、`「チェストGUI」`（素幅約 54px × 0.68 ≈ 36.7px > 34px）が標準サイズでも省略記号で切れる（`427×240` では `「装備を着脱」` も切れる）。
- **推奨修正**: `OVERVIEW` 行では短い表記（例: `「装備」` / `「54枠」` または `「チェスト」`）にするか、ラベル幅に応じた重み付き配分にする。

### [P2-3] `PetGearGui` の `BACK_HUB` が Companion 利用者にも 54 枠クラシック GUI を開く
- **該当箇所**: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetGearListener.java:346-357`
- **詳細**: Companion `/pet` → `OPEN_GEAR` → 27 枠 `PetGearGui` → `ペット管理ハブへ戻る`（`BACK_HUB`）を押すと、`bridge.isCompanionCapable(player)` を判定せず常に `hubGui.open(player)`（54 枠クラシック GUI）を開く。また `player.closeInventory()` と同一 tick で次 GUI を開いている（`MINECRAFT-UI-DESIGN-SYSTEM.md` §5 の 1 tick 遅延ルールとも軽微に不一致）。
- **推奨修正**: `bridge != null && bridge.isCompanionCapable(player)` なら 1 tick 後に `bridge.openTerminal(player, PetSnapshot.TAB_GEAR, holder.petId())` を開く。

### [P2-4] `SOUL` タブ表示時に右ペインヘッダと本文・操作対象ペットが食い違う
- **該当箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/PetTerminalScreen.java:313, 382-389, 599-634, 1158-1251, 1837-1844`
- **詳細**: 生存ペット（例: ポチ）選択中に「魂」タブへ切り替えると、右木製ヘッダは `ポチ (狼) Lv.12 [同行中]` のまま、直下のカードと「蘇生 / 装備回収 / 手放す」ボタンは `activeSoulPet()` がフォールバックした魂ペット（例: ミケ）を対象にする。
- **推奨修正**: `TAB_SOUL` 時は `renderRightHeader(g, activeSoulPet())` を渡すか、`SET_TAB(SOUL)` 時に先頭の魂ペットを選択状態へ切り替える。

### [P2-5] `PetTerminalScreen` の細かな UI / UX 挙動の粗（4 点）
- **該当箇所**:
  1. `PetTerminalScreen.java:1591, 1853-1862`: 2 段階「魂を手放す」確認が 5 秒タイムアウトで解除されても `localFeedback` が消えず、下部通知バーに赤字の `「確認: 5秒以内に…」` が残り続ける。
  2. `PetTerminalScreen.java:1339-1345`: 通知バー色分けで `"蘇生"` / `"回収"` を成功（緑）扱いするため、`"蘇生クールダウン中です（あと N 秒）"` や `"回収できる装備が預けられていません"` といった失敗通知が緑色で表示される。
  3. `PetTerminalScreen.java:278-280`: おすわり非対応種（`ALLAY` / `AXOLOTL`）でも `OVERVIEW` の `おすわり` ボタンが有効になっており、押下するとエラー通知になる（`PetGearGui` は非対応を無効表示している）。
  4. `PetTerminalScreen.java:1303-1329`: `SOUL` タブ下部ステータス案内 3 文が `trim()` されておらず極小ウィンドウ幅でカード右端をはみ出しうる。

### [P2-6] `PetCompanionBridge.tickHud()` が変化のない状態でも毎 10 ticks で再エンコード・送信する
- **該当箇所**: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetCompanionBridge.java:174-189`
- **詳細**: L185 `if (hud.visible() || !hud.equals(prev))` により、同行ペットがいる Companion 利用者へは HP や状態が不変でも毎秒 2 回 `encodeHudS2C`＋パケット送信が行われる（ディメンション切替時の `PetClientState.clear()` 復旧を兼ねているものと見られる）。
- **推奨修正**: `PlayerChangedWorldEvent` / `PlayerRespawnEvent` で `lastHudSent.remove(playerId)` を入れ、`tickHud()` は `!hud.equals(prev)` のみ送信する。

### [P2-7] サーバー／クライアント両コーデック間の微小対称性差異
- **該当箇所**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetWireCodec.java:669-671, 727`
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/pet/PetSnapshot.java:161-163`
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/pet/PetProtocolCodec.java:386`
- **詳細**: `PetWireCodec.finiteNonNegative` は `v >= 0.0d`（`-0.0d` を許容）なのに対しクライアント側 `PetSnapshot`/`PetHudSnapshot` は `value > 0.0`（`+0.0d` 正規化）。また両コーデックの制御文字エスケープ `String.format("\\u%04x", ...)` で `Locale.ROOT` 指定を揃えると堅牢。

---

## 検証済み PASS 項目（証跡）

### 1. Wire Protocol Parity (`FPT1` / `FPA1` / `FPH1` v1)
- **チャネル名**: `fugu:pet_s2c` / `fugu:pet_c2s` / `fugu:pet_hud_s2c` — `PetWireCodec.java:23-25`, `PetProtocolCodec.java:21-23`, `PetNetworking.java:25-30`, 計画書 §3 で完全一致。
- **ヘッダ・マジック・最大サイズ**: `MAGIC_S2C=0x46505431 (FPT1)`, `MAGIC_C2S=0x46504131 (FPA1)`, `MAGIC_HUD_S2C=0x46504831 (FPH1)`, `PROTOCOL_VERSION=1`, `HEADER_BYTES=5`, `MAX_S2C_BYTES=262_144`, `MAX_C2S_BYTES=4_096`, `MAX_HUD_S2C_BYTES=8_192` — 完全一致。
- **全 JSON キー・型（計 70 キー）**:
  - `FPT1` ルート 11 キー（`open`, `generation`, `tab`, `selectedPetId`, `maxPets`, `reviveShards`, `hudEnabled`, `callCooldownSec`, `reviveCooldownSec`, `notice`, `pets`）— 完全一致。
  - `pets[]` 38 キー（`id`〜`gear`）および `gear[]` 6 キー（`slot`, `occupied`, `material`, `displayName`, `summary`, `affixLine`）— 完全一致。
  - `FPA1` 4 キー（`type`, `petId`, `arg`, `generation`）および全 16 アクション型・`MAX_PET_ID_CHARS=64`・`MAX_ARG_CHARS=64`・`isValid()` 検証条件 — 完全一致。
  - `FPH1` ルート 2 キー（`visible`, `entries` 上限 3）および `entries[]` 9 キー — 完全一致。
- **全 Enum 文字列**: タブ 4 種・状態 6 種・行動 4 種・装備スロット 4 種 — 完全一致。
- **堅牢性**: `StandardCharsets.UTF_8` の `CodingErrorAction.REPORT` による厳格 UTF-8 拒否、JSON エスケープ、`MAX_DEPTH=32` ネスト制限、非有限値・範囲外数値拒否が両側で一致。

### 2. Server Bridge (`PetCompanionBridge`)
- **レート制限**: `view` 系（120ms 補充）と `action` 系（150ms 補充）の 2 バケット（容量 8）、`CLOSE` 免除が適切（`PetCompanionBridge.java:271-310`）。
- **不正 C2S パケット耐性**: `onPluginMessageReceived()`（L321-340）で権限 `fugu.pet.use` を確認し、`decodeActionC2S` の `IllegalArgumentException` を `Level.FINE` で握りつぶすためサーバークラッシュ・ログスパム不可。
- **`companion-required: false` ＆ `/pet classic`**: `isCompanionCapable()`（L115-124）でオンライン・チャネル購読・`!classicPreferred` を確認し、非 Mod プレイヤーは 54 枠 `PetHubGui` ＋ 27 枠 `PetGearGui` へ完全フォールバック。
- **切断クリーンアップ**: `onPlayerQuit()`（L312-318）および `stop()`（L101-113）で `sessions`, `rateBuckets`, `lastHudSent` を漏れなく除去。

### 3. Companion UI・HUD・ライフサイクル
- **非ネオン・石造りデザイン準拠**: `PetTerminalScreen` / `PetStatusHudOverlay` / `PetLayoutMath` 全体に黒紺背景・蛍光ボーダーは 0 件。`McGuiChrome`（`drawTexturedContainerPanel`, `drawWoodHeaderBar`, `drawInsetWell`, `drawParchmentSpeechBox`, `drawVanillaItemSlot`, `drawVillagerMoodBar`, `McCreativeTabButton`）および §2.5 の羊毛染料アクセント色（`speciesAccent` L1901-1914）のみを使用。
- **シャドウ規則**: 明面（`#C6C6C6` / `#ECE4D0`）は `shadow=false`、暗面（木製見出し・`MICRO_TAG_BG`・`COUNTER_BG`・Mojang 標準ボタン）は `shadow=true` を徹底。
- **タブ間のウィジェット残存防止**: `syncWidgets()`（L255-271）で `behaviorButtons` の可視制御と `dynamicActionButtons` 全 15 個の事前非表示リセットを実施しており、タブ切替で旧ボタンが残留しない。
- **`onClose()` / `removed()` 二重送信防止**: `closeNotified` ガード（`PetTerminalScreen.java:1434-1453`）により `CLOSE` の二重送信なし。
- **`PetStatusHudOverlay` 配置＆衝突なし**: `CombatStudioOverlay.isCutinHidingOtherHud()`（L42）、`client.gui.hud.isHidden()`（L46）、`PetClientState.get().shouldRenderHud()`（L49）をすべて尊重。左上 `(6, 8)` 幅 124×最大 3 枚（下端 86、チャット余白 64px 確保）は右上 Raid/Market/TPS および下部 Combat/Money HUD と非衝突。
- **`FuguCompanionClient` ライフサイクル**: `PetNetworking`（L74）・`PetStatusHudOverlay`（L88）のクリーン登録、JOIN 時の `ensureLoaded(joinDir)`（L101）、DISCONNECT（L130）と `AFTER_CLIENT_LEVEL_CHANGE`（L145）の `PetClientState.get().clear()` を確認。`clear()`（`PetClientState.java:74-79`）はスナップショットのみ初期化しローカル設定 `hudLocallyEnabled` と `settingsFile` を保持している。

### 4. 隔離＆リポジトリ衛生
- **本番コードの `clientBot` 隔離**: `fugu-companion-fabric/src/main`, `src/client`, `fugu-companion-client/src/main` に `dev.fugu.companion.bot` の参照・import は **0 件**。`fugu-companion-fabric/build.gradle.kts:12,20-30,58-65` で `clientBot` は別モッド `fugu-client-bot` として `FuguCompanion.jar` から完全分離（`PetUiBotScenario` が `PetTerminalScreen` をテスト参照する構成は既存 `MarketUiBotScenario` / `ShopUiV2BotScenario` と同一流儀）。
- **禁止ファイル未改変**: `git status --porcelain` および `git diff --name-status HEAD` にて `docs/STATUS.md`, `docs/NEXT-CONTEXT.md`, `distribution/client-installer/pins.json` が完全に未変更であることを確認。

---

## Round 2 再監査結果 (2026-12-06)

- **最終判定**: **PASS（P0: 0 / P1: 0 / P2: 3）** — R1 の P1 全 5 件および P2 全 7 件の修正をすべて実ソースコードと単体テストで確認済み。

### Round 2 エグゼクティブサマリー

| 重大度 | R1 件数 | R2 残件 | 判定 | 備考 |
|---|---:|---:|:---:|---|
| **P0 (Blocker)** | 0 | **0** | PASS | プロトコル完全一致・クラッシュ耐性・`BOT_HITS=0`・禁止ファイル未改変を維持 |
| **P1 (Major)** | 5 | **0** | **PASS** | R1 指摘 P1-1〜P1-5 を全件修正完了（新規 P1 リグレッション 0 件） |
| **P2 (Minor)** | 7 | **3** | PASS（非ブロッカー） | R1 P2-1〜P2-7 全件解消。R2 で観測した軽微な改善余地 3 点のみ記録 |
| **総合判定** | FAIL | **PASS** | **合格** | B-169 独立パトロール合格基準（P0:0 / P1:0）を充足 |

### R1 指摘項目の個別検証結果

| R1 ID | 検証結果 | 実ソース証跡 |
|---|:---:|---|
| **P1-1** (`TOGGLE_HUD` 位相反転デシンク) | **FIXED** | `PetAction.java:66-70, 87, 215-222`（`ON`/`OFF` 正規化・検証・ファクトリ）、`PetNetworking.java:232-238`、`PetTerminalScreen.java:161, 239-241, 1544-1553, 1967-1969`（`isEffectiveHudOn()`＝`hudLocallyEnabled && snapshot.hudEnabled()` で表示＆目標値を決定し両者を同期設定）、`PetCompanionBridge.java:481-489, 554-565`（`resolveHudToggleTarget` が明示 `ON`/`OFF` を優先、空なら従来互換トグル）。単体テスト: `PetProtocolAndLayoutTest.java:195-196, 216-218`, `PetWireCodecTest.java:242-248`。 |
| **P1-2** (`OPEN_GEAR` レース・`PetGearGui` ソフトロック) | **FIXED** | `PetCompanionBridge.java:367-372, 550-552`（`sessions.get(playerId)` 必須化＋`PetGearGui.Holder`/`PetHubGui.Holder` 開放中は `canDispatchAction` で拒否）、`PetCompanionBridge.java:538-547`（`petGearGui.open()` 成否を確認後にセッション除去＆`open=false` 送出、失敗時は端末維持＋通知）、`PetTerminalScreen.java:70, 124-126, 242-344, 1436-1438, 1635-1657, 2204-2220`（`transitioningOut` ガードで二重・追従クリック抑止、再送 `open=true` で解除）、`PetNetworking.java:57-68`（`AbstractContainerScreen<?>` 置換前に `active.onClose()` 呼び出し、`open=false` は `PetTerminalScreen` 限定でクローズ）。単体テスト: `PetWireCodecTest.java:250-257`。 |
| **P1-3** (`GEAR` タブ GUI Scale 3 溢れ重畳) | **FIXED** | `PetLayoutMath.java:258-287`（`gearSlotRect` が `summaryH` 確保後に `cellH` 上限 36px で算出、`gearSummaryRect` が `contentWell` 下端パディング内に厳密収容）、`PetTerminalScreen.java:952-1048`（`statRect` に応じた `topPad`/`step`/`scale` 調整＋`enableScissor`）。実算検算: `427×240`（`cw.h=139`）で `cellH=30`・`statRect` `cw.y+72..134`（`cw.bottom=cw.y+139`, `actionBar=cw.y+142`）、`455×256`（`cw.h=155`）で `cellH=36`・`statRect` `cw.y+84..146` となり溢れ・重畳ゼロ。単体テスト: `PetProtocolAndLayoutTest.java:300-365`。 |
| **P1-4** (WCAG AA 4.5:1 コントラスト違反 3 箇所) | **FIXED** | `PetTerminalScreen.java:537`（左一覧 `Lv.N` を非選択行で `TEXT_PRIMARY` `#222222` に変更：`#B6B6B6` 上 **7.85:1**、`#9A9A9A` 上 **5.65:1**、選択行 `#ECE4D0` 上の `TEXT_PRICE_GOLD` **6.42:1**）、`PetTerminalScreen.java:935`（`GEAR` 武器不可カード説明文を `TEXT_ON_DISABLED` `#333333` に変更：`#A4A4A4` 上 **5.07:1**）。単体テスト: `PetProtocolAndLayoutTest.java:454-468`。 |
| **P1-5** (`PetUiBotScenario` 2 連続実行失敗) | **FIXED** | `PetCommand.java:362, 460, 506`（`setupDemo()` と `clearDemo()` の双方で `setClassicPreferred(ownerId, false)`＋`saveSync()` を無音実行し、`01-pet-hud-world.png` 撮影を妨げず 2 回目以降の `/pet` で確実に `PetTerminalScreen` を開く）、`PetUiBotScenario.java:527-535, 601-616, 686-701`（画面クローズ徹底＋短縮ボタン `"装備"` クリック時に `McCreativeTabButton` を誤押下しないガード追加）。 |
| **P2-1** (左一覧スクロール表示重なり) | **FIXED** | `PetLayoutMath.java:26, 235-256`（`SCROLL_HINT_RESERVED_HEIGHT=9` 予約＋`petScrollHintRect`）、`PetTerminalScreen.java:477-487, 582-599`、`PetProtocolAndLayoutTest.java:366-372`。 |
| **P2-2** (`OVERVIEW` 7 ボタン切り詰め) | **FIXED** | `PetTerminalScreen.java:206-207`（`"装備"` / `"チェスト"` 短縮により `442×256`・`427×240` ともに 7 ボタン全ラベルが省略記号なしで収容）。 |
| **P2-3** (`BACK_HUB` のクラシック強制復帰) | **FIXED** | `PetGearListener.java:360-378`（`bridge.isCompanionCapable(player)` なら `bridge.openTerminal(player, TAB_GEAR, petId)` で Companion 端末へ復帰）。 |
| **P2-4** (`SOUL` 右ヘッダ不一致) | **FIXED** | `PetTerminalScreen.java:402-404`（`TAB_SOUL` 時は `activeSoulPet()` を `renderRightHeader` へ渡す）。 |
| **P2-5** (端末 UI 細部 4 点) | **FIXED** | 確認期限切れ時の `localFeedback` 消去（`L1979-1986`）、通知バーエラー語句優先判定（`L1385-1406`）、`isSitSupported` によるアレイ/ウーパーの `おすわり` 無効化＋ツールチップ（`L291-296, 1584, 1847-1849, 1971-1977`）、`SOUL` 下部文全件 `trim()`（`L1349-1375`）。 |
| **P2-6** (`tickHud` 毎 10t 再送) | **FIXED** | `PetCompanionBridge.java:187-189, 322-330`（`!hud.equals(prev)` 変化時のみ送信＋`PlayerChangedWorldEvent`/`PlayerRespawnEvent` で `lastHudSent` 無効化）。 |
| **P2-7** (コーデック `-0.0d` / `Locale.ROOT`) | **FIXED** | `PetWireCodec.java:669-671, 727`、`PetProtocolCodec.java:387`、`PetWireCodecTest.java:259-270`。 |

### Round 2 追加確認事項（非ブロッカー P2 メモ 3 件）

1. **[R2-P2-1] `PetWireCodec.PetAction` の `TYPE_TOGGLE_HUD` `arg` 検証対称性**（`fugu-player-ux/src/main/java/dev/fugu/playerux/PetWireCodec.java:292-295, 308-323` vs `fugu-companion-client/.../PetAction.java:66-70, 87`）: クライアント側 `PetAction` は `TYPE_TOGGLE_HUD` の `arg` を大文字化しつつ `""`/`"ON"`/`"OFF"` のみ `isValid()` 許可するが、サーバー側 `PetWireCodec.PetAction` は `default -> true` のまま。サーバー側がより寛容かつ `resolveHudToggleTarget` が安全にトグルフォールバックするため通信互換・セキュリティ上の問題はないが、将来両側を厳密一致させると尚良い。
2. **[R2-P2-2] `427×240` 極小高時の `GEAR` スロット 3 行目（`affixLine`）の微小はみ出し**（`PetTerminalScreen.java:938-947`）: `427×240` では `cellH = 30px` となり、付加効果付き装備の 3 行目（`sr.y() + 28`）がスロット枠下端から約 3px だけ 4px の段間ギャップに掛かる（次段スロット・サマリーカード・`actionBar` との重畳はなし）。`455×256` 以上では `cellH = 36px` のため完全収容。
3. **[R2-P2-3] `PetGearListener.onBackHub` の同期実行**（`fugu-player-ux/src/main/java/dev/fugu/playerux/PetGearListener.java:368` / `PluginTasks.java:15-22`）: `PluginTasks.runSync` はプライマリスレッド上では即時実行（`RUN_NOW`）されるため、実質同一 tick 遷移となる（実動作上は TCP 順序＋`PetNetworking.java:60-64` の `active.onClose()` により安全。厳密に 1 tick 遅延させたい場合は `PluginTasks.runLater(plugin, ..., 1L)` を使用）。

### 隔離・衛生の再確認（Round 2）
- **`BOT_HITS=0`**: `fugu-companion-fabric/src/client` / `src/main` および `fugu-companion-client/src` に `dev.fugu.companion.bot` の参照は **0 件**。
- **禁止ファイル未変更**: `git status --porcelain` / `git diff --name-status HEAD` にて `docs/STATUS.md`, `docs/NEXT-CONTEXT.md`, `distribution/client-installer/pins.json` は完全未変更。
