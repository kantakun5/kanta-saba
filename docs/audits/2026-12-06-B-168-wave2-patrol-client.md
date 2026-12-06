# B-168 Wave 2 独立パトロール監査レポート（B 班: Companion クライアント / Fabric / UI・Mixin）

- **監査日**: 2026-12-06
- **担当**: 独立パトロール B 班（Companion クライアント・Fabric・UI/Mixin）
- **対象 Worktree**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b168-discord-chat-emoji`（基準コミット `7e3e7d6` からの全差分＋新規ファイル）
- **正本**: `docs/batches/B-168-DISCORD-CHAT-HARDENING-AND-SERVER-EMOJI.md` / `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` v2 / `fugu-discord-hub/.../DiscordEmojiWireCodec.java`
- **最終判定**: **FAIL**（`P0 = 0`, `P1 = 4`, `P2 = 4`）

---

## 1. 判定サマリー

| 観点 | 結果 | 要約 |
|---|---|---|
| ワイヤ完全一致（`FDE1` v1）＆純 Java 隔離 | **PASS** | `DiscordEmojiProtocolCodec` とサーバー正本 `DiscordEmojiWireCodec` はマジック・ヘッダ 5B・256KB 上限・深度 16・strict UTF-8・孤立サロゲート・先頭ゼロ拒否・FPS 1..15 / フレーム 1..32 すべて互換。`fugu-companion-client/src/main` の MC/Fabric import は **0 件**。 |
| ネットワーク＆キャッシュ安全 | **FAIL（P1×2, P2×1）** | Discord CDN 直接通信は 0 件・MediaGateway 専用＋Bearer＋リダイレクト拒否＋304 ETag＋パストラバーサル耐性（`\d{17,20}`）＋LRU 256 / 32MB は良好。一方、`isReady()` と `currentTexture()` の不整合による絵文字空白化（P1-1）、`F3+T` リロード後の永久空白化（P1-3）、一時失敗の永久 `failed` ロック＆非 `volatile` `epoch`（P2-2）あり。 |
| MC 26.2 Mixin ＆ インライン描画 | **FAIL（P1×1, P2×1）** | `javap` で `ChatComponent` / `ChatScreen` / `SimpleSoundInstance` の全ターゲット・ディスクリプタ・`popMatrix()` 注入位置の実在を確認済み。一方、`paintLine()` が空白プレースホルダ判定を欠き、リフレッシュ待ちの間に `:alias:` 文字の上へ絵文字を複数枚重ね描きする（P1-2）。Shift+クリック時に内部文字列 `fugu_emoji:...` が入力される（P2-4）。 |
| 純正石 UI ＆ 入力 UX | **FAIL（P1×1, P2×1）** | `McGuiChrome.drawTexturedContainerPanel`・`McUiPalette` 準拠で非ネオン・明面影なし原則は概ね良好。一方、ピッカー開放時の `onKeyPressed` 素通しによるフォーカス奪取・履歴上書き・下書き消去・リサイズ後フォーカス喪失・検索欄二重描画（P1-4）、および `"一覧"` ラベルと `"最近"` 井戸の 2px 重なり＋低画面高はみ出し（P2-1）あり。 |
| D-067 通知音・`InlineThumbs`・Bot 隔離・禁止ファイル | **PASS（P2×1）** | `ChatSoundCue` 実再生（`SimpleSoundInstance.forUI` 引数順 `pitch=1.35f, volume=0.6f` も `javap` 確認済み）、`InlineThumbs` の同時クリック `TOKEN_REPLAY` 解消＆20 秒遅延 offer 抑止、`BOT_HITS=0` / `JIJ_BOT_HITS=0`（実 JAR 検査済み）、禁止ファイル未変更を確認。同時クリック後にインライン枠が `"読み込み中..."` で固まる軽微不備のみ（P2-3）。 |

---

## 2. 指摘事項一覧

### [P1-1] `isReady()` と `currentTexture()` の不整合により、アニメ ON 切替時にチャット絵文字が空白化する

- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/DiscordEmojiTextureCache.java:161-203`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatEmojiUi.java:183-186`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguCompanionClient.java:261-266`
- **再現条件**:
  1. ユーザーがピッカーで「アニメ:OFF」または「動きを減らす:ON」の状態でアニメ絵文字を受信する（GPU LRU に静止画キー `"<id>:0"` のみ登録される）。
  2. ユーザーが「アニメ:ON」または「動きを減らす:OFF」へ戻す（`allowAnim == true`）。
  3. `isReady(id)`（168-173 行）は `lru.contains(key(id, false))` で `true` を返すため、`ChatEmojiRenderer.rewriteComponent()` は `:alias:` を空白プレースホルダ `"   "` に置換する。
  4. しかし描画側の `currentTexture(id, true, nowMs)`（186-192 行）は `allowAnim == true` のとき `lru.get(key(id, true))` のみを参照し、`null` でも `key(id, false)` にフォールバックせず `null` を返す。
  5. 結果としてチャット行の `:alias:` は消去されたのに画像も描画されず、空白になる（アニメ版取得失敗時は永久に空白）。また `toggleUserAnimated()` と `toggleReduceMotion()` 時に `ChatEmojiRenderer.requestRefresh()` が呼ばれないため、既存チャット行も更新されない。
- **具体修正案**:
  1. `DiscordEmojiTextureCache.currentTexture()` で `entry == null` の場合、反対キー（`allowAnim ? key(id, false) : key(id, true)`）へフォールバックし、`allowAnim && entry.animated && entry.frames.size() > 1` の場合のみアニメーション再生（静止画フォールバック時はフレーム 0 を表示）とする。
  2. `isReady(String id)` が `true` を返す条件と `currentTexture(...)` が非 `null` を返す条件を一致させる（`allowAnim == true` で静止画のみ保持中は静止画を描画しつつアニメ版取得を非同期リクエスト）。
  3. `ChatEmojiUi.java:184` の `toggleUserAnimated()` および `FuguCompanionClient.java:262` の `toggleReduceMotion()` の直後に `ChatEmojiRenderer.requestRefresh()` を呼ぶ。

---

### [P1-2] `ChatEmojiRenderer.paintLine()` が空白プレースホルダ判定を欠き、未置換 `:alias:` の上へ絵文字を複数枚重ね描きする

- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatEmojiRenderer.java:172-217`
- **再現条件**:
  1. テクスチャ未 READY 状態で `:party_parrot:`（14 文字、`insertion="fugu_emoji:<id>:party_parrot"`）を含むチャットを受信すると、`prepareDisplayMessage()` は `:party_parrot:` 原文のまま `trimmedMessages` へ登録する。
  2. テクスチャアップロード完了直後、`REFRESH_DEBOUNCE_MS = 150L`（59 行）のデバウンス窓により `refreshTrimmedMessages()` が未実行のフレームで `paintLine()` が走る。
  3. `paintLine()` は `seg.parsed != null` かつ `sample != null` かつ `totalRunWidth >= 7` のみを見ており、`seg` が空白プレースホルダかを確認していないため、`count = Math.max(1, 14 / 3) = 4` が算出され、`:party_parrot:` 文字列の上に同じ絵文字が 4 枚重ね描きされる。
- **具体修正案**:
  - `Segment` に `boolean isAllSpaces()`（全コードポイントが `' '` であること）を追加し、`paintLine()` で `!seg.isAllSpaces()` のセグメントは絵文字を描画せず `cursorX += totalRunWidth` でスキップする。
  - プレースホルダが空白折り返しで 2 行に割れるケースも抑止したい場合は、非改行スペースまたは分割されない幅計算の導入を併せて検討する。

---

### [P1-3] `F3+T` リソースパック再読込後にチャット内絵文字がすべて永久に空白化する

- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/DiscordEmojiTextureCache.java:118-124, 290-297`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatEmojiRenderer.java:189-195`
- **再現条件**:
  1. チャット欄に READY 済み絵文字が表示されている状態（`trimmedMessages` が空白プレースホルダへ置換済み）で `F3+T`（リソースパック再読込）を実行する。
  2. `ResourceManagerReloadListener` が `DiscordEmojiTextureCache.forgetTextures(client)` を呼び、`lru` 内の全 GPU テクスチャを解放して空にする。
  3. `forgetTextures()` は `ChatEmojiRenderer.requestRefresh()` を呼ばず、`paintLine()` も `sample == null` 時に再取得・再リフレッシュを発行しないため、`trimmedMessages` の空白プレースホルダがそのまま残り、チャット絵文字が `:alias:` にも戻らず再表示もされないまま永久に空白化する（256 件 GPU LRU からチャット表示中エントリが追い出された場合も同様）。
- **具体修正案**:
  - `DiscordEmojiTextureCache.forgetTextures()` 末尾で `ChatEmojiRenderer.requestRefresh()` を呼び、`allMessages` 原文から `trimmedMessages` を再構築する（即時 `:alias:` 復帰＋ディスクキャッシュからの自動再ロードが走る）。
  - 併せて `ChatEmojiRenderer.paintLine()` で `seg.isAllSpaces() && sample == null` となった場合（LRU 追い出し等）も `DiscordEmojiTextureCache.get().requestFromCatalog(seg.parsed.id())` と `ChatEmojiRenderer.requestRefresh()` を呼ぶ。

---

### [P1-4] ピッカー開放中のキー素通しによるフォーカス奪取・履歴上書き・下書き消去、リサイズ時フォーカス喪失、および検索欄の二重描画

- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatEmojiUi.java:80-86, 114-126, 318, 516-524`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/ChatScreenMixin.java:30-37, 57-66`
- **再現条件**（MC 26.2 `ChatScreen` / `Screen` / Fabric `ButtonList` を `javap -c -p` で検証済み）:
  1. **キー素通し（履歴上書き・フォーカス奪取・下書き消去）**: `pickerOpen == true` で `searchBox` フォーカス中に `UP`（265）/ `DOWN`（264）/ `PAGE_UP`（266）/ `PAGE_DOWN`（267）または空の検索欄で `BACKSPACE`（259）を押すと、`searchBox.keyPressed(event)` が `false` を返し `ChatEmojiUi.onKeyPressed()`（123 行）も `false` を返す。処理が `ChatScreen.keyPressed()` へ素通しされ、`isDraft` 時の `input.setValue("")`（下書き消去）、`Screen.keyPressed()` の矢印フォーカス移動（`searchBox`→`chatInput` へフォーカス奪取）、`moveInHistory(±1)`（編集中チャット本文を履歴で上書き）が発動する。
  2. **リサイズ時フォーカス喪失**: ウィンドウリサイズ時に `Screen.rebuildWidgets()` は `init()`（オフセット 8）の**直後**に `setInitialFocus()`（オフセット 12）を実行する。`ChatScreen.setInitialFocus()` は常に `setInitialFocus(this.input)` を呼ぶため、`onChatInit()`（81-86 行）が `searchBox` に与えたフォーカスが直後に `chatInput` へ奪い返される。
  3. **`setEditable(false)` 漏れ＆二重描画**: `setPickerOpen(..., false)`（517-520 行）が `searchBox.setEditable(false)` を呼ばない。また `Screens.getWidgets(screen).add(searchBox)`（80 行）は Fabric `ButtonList.add` により `Screen.renderables` へ追加されるため、`ChatScreen.extractRenderState()` の `super.extractRenderState()` で 1 回目、`ChatEmojiUi.renderPicker()`（318 行）で 2 回目と毎フレーム二重描画される。
- **具体修正案**:
  1. `ChatEmojiUi.onKeyPressed()` の `if (pickerOpen)` ブロックで、`searchBox != null && searchBox.isFocused()` なら `searchBox.keyPressed(event)` を実行した上で無条件に `return true;` とする（文字入力は `charTyped` 経路で独立して `searchBox` に届くため検索入力を阻害しない）。
  2. `setPickerOpen(..., false)` で `searchBox.setEditable(false);` を追加する。
  3. `ChatScreenMixin` に `@Inject(method = "setInitialFocus", at = @At("RETURN"))` を追加し、`pickerOpen` 時は `searchBox` へフォーカスを再設定する（または `searchBox` を `renderables` に入れず `renderPicker()` 単独描画＋`ChatScreenMixin` から `charTyped` / `preeditUpdated` を転送する構成にして二重描画も解消する）。

---

### [P2-1] ピッカー内 `"一覧"` ラベルと `"最近"` 井戸の 2px 重なり、および低画面高（GUI Scale 4 等）でのグリッドはみ出し

- **箇所**:
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/emoji/EmojiPickerLayout.java:144-165`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatEmojiUi.java:321-352`
- **再現条件**:
  1. `recentRow.y = y + 48`, `height = 22` により `ChatEmojiUi.java:328-330` の `"最近"` 凹み井戸は `y + 46 .. y + 72` を占有する。一方 `gridWell.y = y + 79` のため `ChatEmojiUi.java:345` の `"一覧"` ラベルは `y + 70` から描画され、`"最近"` 井戸の下端 2px と重なる（`"最近"` ラベル `y + 39..47` も井戸上端 `y + 46` と 1px 接触）。
  2. 1280×720 / GUI Scale 4（`screenHeight = 180`）では `h = Math.min(180, Math.max(120, 180 - 24)) = 156` となるが、内部の `gridWell` 下端は固定 `y + 171` のままのため、石パネル下端から 15px はみ出してチャット入力欄（`screenHeight - 14`）と重なる。
  3. 補足（デザインシステム整合）: `ChatEmojiUi.java:69` で暗背景 `drawDarkCounter`（`#1A1A1C`）上の `searchBox` が `setTextShadow(false)` になっている（`MINECRAFT-UI-DESIGN-SYSTEM.md` §1.5 では暗背景は `shadow=true` 推奨）。
- **具体修正案**:
  - `PICKER_HEIGHT` を `188`〜`192` へ広げ、`searchBox` → `"最近"` → `recentWell` → `"一覧"` → `gridWell` 間に最低 2px 以上の余白を確保する。
  - `screenHeight` が小さい場合は表示行数 `visibleRows` をパネル高さから動的算出するか、グリッド領域へ `enableScissor` を適用する。
  - `searchBox.setTextShadow(true)` へ変更する。

---

### [P2-2] `DiscordEmojiTextureCache` の一時ネットワーク失敗による永久 `failed` ロック ＆ `epoch` の非 `volatile` 参照

- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/DiscordEmojiTextureCache.java:105, 110, 233, 271-274, 369`
- **再現条件**:
  - MediaGateway が一時的にタイムアウトまたは 503 を返すと、該当キーが `failed` セットへ登録され、切断・リソースリロード・カタログ更新までセッション中ずっと再取得されない。
  - `epoch`（110 行）が非 `volatile` なのにバックグラウンドスレッドの `fetchAndDecode()`（369 行）がロック外で参照している（`tick()` の `synchronized` 側で最終破棄されるためリークはしないが、切断・リロード直後に古いタスクが不要な HTTP 通信を実行し得る）。
- **具体修正案**:
  - `private volatile int epoch;` に変更する。
  - `failed` を `Map<String, Long> retryAfterMs` とし、一時的 I/O・5xx エラー時は例として 30 秒のクールダウン後に再試行できるようにする。

---

### [P2-3] `InlineThumbs` 同時クリック時の `TOKEN_REPLAY` 解消後、インライン枠の `PHASE` が `LOADING` のまま固まる

- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/InlineThumbs.java:310-343, 361-365, 664-669`
- **再現条件**:
  1. 自動サムネ取得中（`PHASE.get(chatId) == Phase.LOADING`, `inflight.openViewer == false`）にユーザーがサムネ枠をクリックすると、`interceptClick()` が `inflight.openViewer = true` に昇格する。
  2. `onOffer()` は `TOKEN_REPLAY` 防止のため `scheduleThumb=false, openViewer=true` でビューアのみ開く（修正自体は正常）。
  3. しかし `inflight = null` 後も `PHASE.get(chatId)` が `Phase.LOADING` のまま残るため、`drawGroup()`（664 行）の `phase != Phase.LOADING` 条件を満たさず再キューされなくなり、ビューアを閉じた後もチャット欄のサムネ枠が永久に `"読み込み中..."` 表示で固定される。
- **具体修正案**:
  - `InlineThumbs.onOffer()` で `hasJob && jobOpenViewer && !jobDropped && !outcome.scheduleThumb() && chatId != null` の場合、`if (PHASE.get(chatId) == Phase.LOADING) { PHASE.remove(chatId); }` として自動サムネ再予約を許可する。

---

### [P2-4] チャット上の絵文字を Shift+クリックすると内部メタデータ `fugu_emoji:<id>:<alias>` が入力欄へ挿入される

- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/ChatScreenMixin.java:107-116`
- **再現条件**:
  - チャット画面を開き、カスタム絵文字を Shift+クリックする。MC 26.2 `ChatScreen.handleComponentClicked(style, true)` は `style.getInsertion()` をそのまま入力欄へ挿入するため、`:alias:` ではなく `fugu_emoji:123456789012345678:blob` が挿入される。
- **具体修正案**:
  - `ChatScreenMixin.fugu$thumbClick` で `insertion && style != null` 時に `EmojiPickerLayout.parseInsertion(style.getInsertion())` を検出し、一致したら `((ChatScreen) (Object) this).insertText(":" + parsed.alias() + ": ", false); cir.setReturnValue(true);` とする。

---

## 3. 検証済み良好事項（証跡）

1. **ワイヤ互換 (`FDE1` v1) & 純 Java 隔離**:
   - `DiscordEmojiProtocolCodec` vs `DiscordEmojiWireCodec`: マジック `0x46444531`、version `1`、ヘッダ 5B、最大 262,144B、`MAX_DEPTH = 16`、strict UTF-8、孤立サロゲート・制御文字・先頭ゼロ数値・不正エスケープ・末尾ゴミ拒否、禁止キー（`guildId` / `cdnUrl` 等）＆URL 文字列拒否、FPS `1..15`・フレーム `1..32` クランプを確認。
   - `fugu-companion-client/src/main` に対する `net.minecraft|net.fabricmc|com.mojang|org.lwjgl|org.spongepowered` 検索: **0 件**。
2. **Discord CDN 非接続 & キャッシュ境界**:
   - `fugu-companion-client` / `fugu-companion-fabric` 実装内の `cdn.discordapp.com` / `media.discordapp.net` 参照: **0 件**（テストの拒否ケースのみ）。
   - `DiscordEmojiTextureCache`: `MediaGatewayState.fetchOrder`＋`MediaPreviewClient.rejectGateway`＋`Authorization: Bearer`＋`setInstanceFollowRedirects(false)`＋3xx 拒否＋`MAX_RESPONSE_BYTES = 2MB`＋304 `If-None-Match` / `ETag` 連携＋GPU LRU 256 件＋`NativeImage`/`DynamicTexture` の失敗・追い出し・切断時解放を確認。
   - `EmojiDiskCache`: 32MB 上限 LRU・`isValidId`（`\d{17,20}`）によるパストラバーサル完全遮断・一時ファイル経由 `ATOMIC_MOVE` を確認。
3. **MC 26.2 バイトコード検証（`javap` 実測）**:
   - `minecraft-clientonly-deobf-26.2.jar` に対し `ChatComponent`・`ChatScreen`・`SimpleSoundInstance`・`GuiGraphicsExtractor` を逆アセンブル検証。`ChatThumbMixin`（`@ModifyVariable addMessageToDisplayQueue` / `extractRenderState` `popMatrix()` 前注入）・`ChatMessagesAccessor`・`ChatScreenMixin` の全ターゲット一致を確認。
   - `allMessages` 原文は不変で、`InlineThumbs` スペーサー行には `fugu_emoji:` が付かないため干渉なし。
   - `SimpleSoundInstance.forUI(SoundEvent, float pitch, float volume)` の引数順 `(NOTE_BLOCK_PLING.value(), 1.35f, 0.6f)` 一致を確認。
4. **Bot 隔離 ＆ 禁止ファイル未変更**:
   - ビルド済み `FuguCompanion-0.1.6-S9.jar` を直接 `jar tf` 検査: `MAIN_ENTRIES=203, BOT_HITS=0, JIJ_BOT_HITS=0`（内包 JiJ 3 本すべて 0 件）。
   - `git diff --name-only 7e3e7d6` および未追跡ファイル一覧にて、本番サーバー・`pins.json`・`secrets/`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・既存プロトコル（`HelloC2S` 等）への未変更を確認。

---

## 4. 最終判定（Round 1）

**FAIL**（`P0 = 0`, `P1 = 4`, `P2 = 4`）。  
上記 **P1-1〜P1-4** の 4 件を修正（推奨として P2-1〜P2-4 も併せて修正）後、単体テスト再実行および B 班再パトロールを完了基準とします。

---

## Round 2 再監査結果

- **再監査日**: 2026-12-06
- **担当**: 独立パトロール B 班（Companion クライアント・Fabric・UI/Mixin）
- **ビルド／テスト証跡**: `docs/audits/2026-12-06-B-168-wave2-gradle-test.log`（全 5 モジュール `105 suites / 477 tests / 0 failures`、うち `fugu-companion-client` `42/182`・`fugu-companion-fabric` `13/72`）
- **実 JAR 汚染検査**: `FuguCompanion-0.1.6-S9.jar`（`SHA256=5CEC7582326DD42A224D812CFA7D19C4F08E840B0B81049F85DF6D197C76FD2C`、`ENTRIES=203`）を直接 `jar tf` 検証し **`BOT_HITS=0` / `JIJ_BOT_HITS=0`** を確認
- **Round 2 最終判定**: **PASS**（`P0 = 0`, `P1 = 0`, `P2 = 0`）

### 1. Round 1 指摘 8 件の修正確認

| ID | 対象ファイル・行 | 状態 | 検証内容 |
|---|---|---|---|
| **P1-1** | `DiscordEmojiTextureCache.java:166-222` / `ChatEmojiUi.java:188-192` / `FuguCompanionClient.java:261-267` | **解消** | `isReady()` と `currentTexture()` の両方で `:1`⇔`:0` の反対キーフォールバックが整合（`allowAnim && entry.animated && frames > 1` 時のみアニメ再生、`allowAnim` で静止画のみ保持中は静止画を描画しつつ `:1` を非同期取得）。アニメ切替および `reduceMotion` 切替の双方で `ChatEmojiRenderer.requestRefresh()` を呼び出し済み。 |
| **P1-2** | `ChatEmojiRenderer.java:178-181, 341-351` | **解消** | `Segment.isAllSpaces()` ガードを追加し、`!seg.isAllSpaces() || totalRunWidth < 7` のセグメントをスキップ。未置換 `:alias:` 文字列上への多重重ね描きは発生しない。 |
| **P1-3** | `DiscordEmojiTextureCache.java:147-151, 322-330, 386-390` / `ChatEmojiRenderer.java:192-197` | **解消** | `forgetTextures()`・`onCatalogUpdated()` の削除時・`uploadEntry()` の LRU 追い出し時に `ChatEmojiRenderer.requestRefresh()` を呼び出し、`paintLine()` で `seg.isAllSpaces() && sample == null` の場合も `requestFromCatalog()`＋`requestRefresh()` を発行（リフレッシュ後は原文 `:alias:` に戻るため無限ループなし）。 |
| **P1-4** | `ChatEmojiUi.java:47-88, 114-126, 316-326, 521-548` / `ChatScreenMixin.java:40-47` | **解消** | `Screens.getWidgets(screen).add(searchBox)` を撤去し `renderPicker()` 単独描画で二重描画を解消。MC 26.2 `AbstractContainerEventHandler.setFocused()` と `ContainerEventHandler.charTyped()`/`preeditUpdated()` を `javap` で検証し、`children()` 外でも `screen.setFocused(searchBox)` により文字入力・IME 入力が `searchBox` へ到達することを確認。`onKeyPressed()` は `pickerOpen` 時に無条件 `return true` で `ChatScreen` への素通しを遮断、`setPickerOpen(false)` に `setEditable(false)` を追加、`@Inject(method = "setInitialFocus()V", at = @At("RETURN"))` でリサイズ後フォーカスを維持。 |
| **P2-1** | `EmojiPickerLayout.java:10, 15, 157-204` / `ChatEmojiUi.java:68, 328-370` / `EmojiPickerLayoutTest.java:27-69` | **解消** | `PICKER_HEIGHT=190` へ拡張し `header`/`searchBox`/`recentLabel`/`recentWell`/`gridLabel`/`gridWell` 間に全箇所 `>= 2px` の余白を確保。低画面高（`320×180`）では `visibleRows=2` へ動的縮小し `enableScissor`（`try/finally disableScissor`）でクリップ。`searchBox.setTextShadow(true)` に修正。`EmojiPickerLayoutTest` で `640×360`（4 行）と `320×180`（2 行）の余白・内包を回帰検証済み。 |
| **P2-2** | `DiscordEmojiTextureCache.java:49, 107, 112, 252-258, 298-306, 405, 490-492` | **解消** | `private volatile int epoch;` 化、および `retryAfterMs` による一時エラー（I/O・429・5xx・upload 失敗）の 30 秒クールダウン再試行と恒久失敗の分離を確認。 |
| **P2-3** | `InlineThumbs.java:323-328` / `InlineThumbOfferDecision.java:22-29` / `InlineThumbsRaceTest.java:22, 28, 34` | **解消** | `shouldClearLoadingPhaseOnOffer()` により同時クリック後の `Phase.LOADING` 残留を解消し、`TOKEN_REPLAY` を起こさず後続の自動サムネ再予約を可能化。回帰テストで確認済み。 |
| **P2-4** | `ChatScreenMixin.java:120-128` | **解消** | `handleComponentClicked` 先頭で `insertion && style != null` かつ `fugu_emoji:<id>:<alias>` 一致時に `insertText(":" + parsed.alias() + ": ", false)` へ変換し `cir.setReturnValue(true)` で内部メタデータ露出を防止。 |

### 2. 新規リグレッション・隔離・禁止ファイル確認

- **新規 P0/P1/P2**: 0 件
- **純 Java 隔離**: `fugu-companion-client/src/main` の MC/Fabric import は 0 件維持
- **Bot 隔離**: `FuguCompanion-0.1.6-S9.jar` 実測 `BOT_HITS=0` / `JIJ_BOT_HITS=0`
- **禁止ファイル**: 本番サーバー（`26.2 - コピー`）・`pins.json`・`secrets/`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・既存プロトコルはすべて未変更

### 3. Round 2 最終判定

**PASS**（`P0 = 0`, `P1 = 0`, `P2 = 0`）。Companion クライアント・Fabric・UI/Mixin 領域は実クライアント OpenGL 検証フェーズへ進行可能です。

---

## Round 3 差分監査結果

- **再監査日**: 2026-12-06
- **担当**: 独立パトロール B 班（Visual QA R1 指摘 10 件修正後の差分監査）
- **ビルド／テスト証跡**: `docs/audits/2026-12-06-B-168-wave2-gradle-test.log`（`GRADLE_EXIT=0`・全 5 モジュール `106 suites / 479 tests / 0 failures / 0 errors / 0 skipped`、うち `fugu-companion-client` `42/182`・`fugu-companion-fabric` `14/74`）
- **実 JAR 汚染検査（独立再検証済み）**:
  - `FuguCompanion-0.1.6-S9.jar`（`entries=204`, `SHA256=E39D3E166C8BBFDBD7FEE1688970E6148CD58CA1B20B833096EF7A5DCCF9560C`）: **`BOT_HITS=0` / `JIJ_BOT_HITS=0`**（内包 JiJ 3 本すべて 0 件）
  - `FuguCompanionClient-0.1.0-S0.jar`（`entries=288`, `SHA256=43DDED088424846712D42977A0A6F05E0C90FCFA2CDAFD749DE6DE44CE4DDB7C`）: **`BOT_HITS=0` / `JIJ_BOT_HITS=0`**
  - サーバー JAR 3 本（`FuguDiscordHub-0.1.0-S4.jar` / `FuguMediaBridge-0.1.0-S9.jar` / `FuguMediaGateway-0.1.0-S9.jar`）: いずれも **`COMPANION_HITS=0`**（SHA-256 ログ一致）
- **Round 3 最終判定**: **PASS**（`P0 = 0`, `P1 = 0`, `P2 = 0`）

### 1. Visual QA R1 修正 10 件および周辺安全性の検証結果

| 領域 | 対象ファイル・行 | 結果 | 検証内容 |
|---|---|---|---|
| **Translatable 再帰置換＆ホバー判定** | `ChatEmojiRenderer.java:44-79, 126-203, 218-283, 361-379` / `ChatEmojiRendererTest.java:17-68` | **PASS** | Paper 由来の `TranslatableContents.getArgs()`＋`getSiblings()` を再帰走査し、`origArgs[i] instanceof Component` で非 `Component`／`null` 引数の NPE を防止。有限ツリー下降のみで無限再帰リスクなし。`Component.translatableWithFallback(key, fallback, newArgs)` と `copy.setStyle(...)` により `Style`・`HoverEvent`・`ClickEvent`・`Insertion` を完全保持し、未変更時は元インスタンス返却を単体テストで確認済み。`LAST_RENDERED_BOUNDS` は毎 `paint()` 冒頭および `reset()` でクリアされメモリリークなし。`graphics.pose().transformPosition(...)` で実 GUI 座標を算出してホバー判定し `setComponentTooltipForNextFrame` を発行。 |
| **ChatComponent 描画連携** | `ChatThumbMixin.java:56-64, 146-197` | **PASS** | `addMessageToDisplayQueue` 入口での表示専用置換（`allMessages` 不変）と `extractRenderState` の `popMatrix()` 直前フックで `InlineThumbs.paint` → `ChatEmojiRenderer.paint` を `try/catch` 隔離実行。MC 26.2 `ChatComponent` / `DrawingFocusedGraphicsAccess` を `javap -c -p` で検証し、`pose`（`scale`＋`translate(4,0)`）と `mouseX/mouseY` 座標系の一致および Vanilla チャット非回帰を確認。 |
| **並列フェッチ・LRU・URL 境界** | `DiscordEmojiTextureCache.java:45, 53-60, 112, 280-335, 393-515` / `EmojiDiskCache.java:64-244` | **PASS** | 4 スレッド固定プール（全スレッド `daemon=true` で終了ハングなし）＋`MAX_UPLOADS_PER_TICK=24` で 6×4 ピッカー全枠を 1 tick アップロード可能。GPU LRU（256 件・`synchronized`）と 32MB ディスク LRU（`synchronized (lock)`・UUID 一時ファイル＋`ATOMIC_MOVE`・`\d{17,20}` 検証）ともに並列安全。MediaGateway 専用 URL 強制（`rejectGateway`・リダイレクト無効・3xx 拒否・Bearer・2MB 上限・Discord CDN 直接参照 0 件）を維持。 |
| **チャット開放時の左下 HUD 退避** | `CombatHudOverlay.java:21, 53, 73-77` | **PASS** | `!(client.gui.screen() instanceof ChatScreen)` でチャット画面開放中のみ左下 `[生活] [G] 戦闘へ` チップを非表示化。`client.gui` null ガード済みで NPE なし、チャット終了直後の次フレームで即時復帰。戦闘モード・訓練かかしパネルへの副作用なし。 |
| **石目・スロット・スクロール・テストフック** | `ChatEmojiUi.java:39-40, 99-100, 118-130, 288-300, 331-415, 443-462, 509-521, 690-710` / `ChatScreenMixin.java:41-48, 107-119` | **PASS** | `drawTexturedContainerPanel`＋`STONE_BLOCK_TEX`（`0x22FFFFFF`）で石目を補強（非ネオン維持）、`McGuiChrome.SLOT_SPRITE`（`container/slot`）採用、暗色トラック＋立体ベベルサム（ゼロ除算保護済み）を確認。検索欄の単一描画・キー素通し遮断・リサイズ後フォーカス維持を継続。ホバー上書きフックは本番パスからの設定呼び出し 0 件・初期値 `null`・`onChatRemoved()` 自動クリアで本番非干渉（`ChatScreen.extractRenderState` 引数 `ordinal=0/1` 一致も `javap` 確認済み）。 |
| **6 列整列＆低画面高保護** | `EmojiPickerLayout.java:157-204` / `EmojiPickerLayoutTest.java:27-77` | **PASS** | `recentWell` と `gridWell` を同一 `innerX`・同一 `gridW`（`6×22=132`）へ統一し 6 列縦罫線を完全一致。`640×360`（4 行）および `320×180`（2 行）の余白・内包・6 列整列を単体テストで検証済み。 |
| **Bot 隔離・秘密・禁止ファイル** | `src/clientBot/.../DiscordEmojiBotScenario.java` / 実 JAR / `git status` | **PASS** | 実クライアント検証コードは `src/clientBot/` 配下に厳格隔離され本番 JAR 混入 0 件。`fugu-companion-client/src/main` の MC/Fabric import 0 件、秘密・トークン漏えい 0 件、`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`pins.json`・`secrets/` 未変更を確認。 |

### 2. 補足観測（非ブロッカー・修正任意）

- `DiscordEmojiTextureCache.java:293-297`: `tick()` 内で `fetching.remove(decoded.key())` が `if (decoded.epoch() != epoch)` より前に位置しているため、`F3+T`／切断直後に旧 epoch と新 epoch の同一キー取得が並走すると旧 epoch 破棄時に新 epoch の `fetching` 登録を早期解除し得る。ただし `uploadEntry()` が既存テクスチャを確実に解放し `closeDecodedFrames()` も漏れないためクラッシュ・リーク・表示不具合は生じない（今後のリファクタ時に `if (decoded.epoch() != epoch)` を `fetching.remove` より前へ移動するとより厳密）。

### 3. Round 3 最終判定

**PASS**（`P0 = 0`, `P1 = 0`, `P2 = 0`）。Visual QA R1 指摘 10 件の修正コード・単体テスト・JAR 隔離はいずれも基準を満たしており、実クライアント再検証（Real-Client R2 / Visual QA R2）へ進行可能です。
