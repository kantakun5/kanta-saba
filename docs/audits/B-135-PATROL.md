# B-135 独立パトロール監査報告（Gemini 4 Neon agy）

- 監査日: 2026-12-03
- 監査担当: Gemini 4 Neon（agy / 実装担当 Gemini 4 Hydrogen から独立）
- 対象ブランチ/ワークツリー: `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf`
- 対象計画書: `docs/batches/B-135-MENU-HUB-OVERHAUL.md`
- 参照 Gradle ログ: `docs/audits/b135-gradle-test.log`（`BUILD SUCCESSFUL in 20s` / 25 tasks executed）

---

## Round 1 総合判定

- **判定: NO-GO**
- 指摘件数: **P0: 1 件 / P1: 2 件 / P2: 4 件**（計 7 件）
- 理由: 計画書完了条件「GO（P0=0 / P1=0 / P2=0）」に対し、日本語全角空白入力によるクライアント即クラッシュ（P0）、レイド中 `HELLO` 連投＋離脱後 UI 永続フォールバック（P1）、2 回目以降の `/menu <カテゴリID>` 無視（P1）、および P2 指摘 4 件を検出したため。

---

## 1. 現行差分メールテクスチャ検証エビデンス

### 1-1. SHA-256 バイト完全一致（実測）

| ファイル | サイズ | SHA-256 | 判定 |
| --- | ---: | --- | --- |
| `distribution/resourcepack/fugu-gacha/assets/fugu/textures/item/hub/mailbox.png` | 241 B | `7596BFEF7053446C79872356BA66ABDB29A88AC648F48DF8B8C109C800FC2812` | 基準 |
| `fugu-companion-fabric/src/client/resources/assets/fugu-companion/textures/gui/hub/mailbox.png` | 241 B | `7596BFEF7053446C79872356BA66ABDB29A88AC648F48DF8B8C109C800FC2812` | **完全一致** |
| `FuguCompanion-0.1.7-S9.jar` 内 `assets/fugu-companion/textures/gui/hub/mailbox.png` | 241 B | `7596BFEF7053446C79872356BA66ABDB29A88AC648F48DF8B8C109C800FC2812` | **完全一致** |
| `distribution/resourcepack/fugu-gacha/assets/fugu/textures/item/hub/mailbox_pending.png` | 286 B | `CA8D2A89EBD596EDC7BD5F062E68D56F032E3D27A6DCCE0D471E3BEE2E034889` | 基準 |
| `fugu-companion-fabric/src/client/resources/assets/fugu-companion/textures/gui/hub/mailbox_pending.png` | 286 B | `CA8D2A89EBD596EDC7BD5F062E68D56F032E3D27A6DCCE0D471E3BEE2E034889` | **完全一致** |
| `FuguCompanion-0.1.7-S9.jar` 内 `assets/fugu-companion/textures/gui/hub/mailbox_pending.png` | 286 B | `CA8D2A89EBD596EDC7BD5F062E68D56F032E3D27A6DCCE0D471E3BEE2E034889` | **完全一致** |

### 1-2. 描画箇所・サーバー側保持確認

- **`HubMenuScreen.java`**:
  - 定数 L31-34: `fugu-companion:textures/gui/hub/mailbox.png` / `mailbox_pending.png`。
  - 共通描画 L736-739 (`drawMailboxIcon`): `mailboxPending > 0 ? MAILBOX_PENDING_TEX : MAILBOX_TEX` を `g.blit(RenderPipelines.GUI_TEXTURED, ...)` で 16×16 描画。
  - 上部ダッシュボード郵便ボタン（L220）・中央カード一覧（L367 `drawEntryIcon`）・下部詳細パネル（L477 `drawEntryIcon`）の 3 箇所すべてで `MAILBOX_STATE` が差分テクスチャを使用しており、バニラ `paper` や単色四角へのフォールバックなし（**PASS**）。※ただし上部ヘッダーでの赤バッジと件数テキスト重複については `B135-R1-006` として指摘。
- **進捗背景テクスチャ実在確認（Minecraft 26.2 クライアント JAR 実測）**:
  - `minecraft-clientonly-deobf-26.2.jar` 内に `assets/minecraft/textures/gui/advancements/backgrounds/{stone,husbandry,adventure,nether,end}.png` の 5 種すべて実在を確認（**PASS**）。
- **サーバー側 `MailboxIcons.java` / `HubGui.java` / `HubCatalog.java` / リソースパック**:
  - `CMD_EMPTY=11001` / `CMD_PENDING=11002`、`MODEL_EMPTY=fugu:mailbox` / `MODEL_PENDING=fugu:mailbox_pending` を保持。
  - `HubCatalog.java` の `fugu_claim`・`fugu_mailbox` が `iconKind="MAILBOX_STATE"` / `material="PAPER"`。
  - `HubGui.java` のホーム中央（スロット 22、未受取時）・固定ステータスバー（スロット 47）・報酬タブ（`place()` L266-272）すべて `MailboxIcons.claimButton` / `listButton` を使用。
  - `distribution/resourcepack/fugu-gacha/assets/minecraft/items/paper.json`（threshold 11001/11002）および `assets/fugu/items/mailbox*.json` 実在確認済み（**PASS**）。

---

## 2. サーバー↔クライアント プロトコル突合表

| 項目 | サーバー (`HubWireCodec` / `HubChannelHandler`) | クライアント (`HubProtocolClient` / `HubNetworking`) | 整合 |
| --- | --- | --- | --- |
| チャンネル ID | `fugu:hub_c2s` / `fugu:hub_s2c` | `fugu:hub_c2s` / `fugu:hub_s2c` | **一致** |
| サイズ上限 | C2S `4096B` / S2C `32000B` | C2S `4096B` / S2C `32000B` (`readBoundedRemainder` 含む) | **一致** |
| プロトコル版 | `v == 1`（厳密整数判定） | `v == 1`（厳密整数判定） | **一致** |
| 文字コード | Strict UTF-8 (`REPORT`) | Strict UTF-8 (`REPORT`) | **一致** |
| `HELLO` | `v`, `type`, 任意 `clientVersion`(str) | `v`, `type`, `clientVersion`(str) | **一致** |
| `HELLO_ACK` | `v`, `type`, `serverVersion`("1") | `v`, `type`, `serverVersion`(非空 str) | **一致** |
| `OPEN_REQUEST` | `v`, `type` | `v`, `type` | **一致** |
| `REFRESH_REQUEST` | `v`, `type` | `v`, `type` | **一致** |
| `EXECUTE` | `v`, `type`, `id`(`^[a-z0-9_]{1,32}$` & カタログ実在) | `v`, `type`, `id`(`^[a-z0-9_]{1,32}$`) | **一致** |
| `OPEN_MENU` | `v`, `type`, `initialTab`, `dashboard`, `categories`, `entries` | 同一 6 キー厳格一致 | **一致** |
| `STATE_UPDATE` | `v`, `type`, `dashboard` | 同一 3 キー厳格一致 | **一致** |
| `dashboard` キー | `balanceText`, `balanceKnown`, `mailboxPending`, `serverDay`, `difficultyPercent`, `onlineCount`, `worldName` | 同一 7 キー・型一致 | **一致** |
| `categories[]` キー | `id`, `title`, `shortTitle`, `icon`, `background`, `description` | 同一 6 キー・型一致 | **一致** |
| `entries[]` キー | `id`, `category`, `icon`, `iconKind`, `title`, `summary`, `detail`, `keywords`, `commandHint`, `keepOpen`, `defaultPinned` | 同一 11 キー・型一致 | **一致** |
| セキュリティ / 実行制御 | 生コマンド不可・権限/プラグイン再検証・クールダウン・切断時クリーンアップ | `EXECUTE` に ID のみ送出 | **要修正（`B135-R1-002`, `B135-R1-005`）** |

---

## 3. 52 エントリカタログ実在突合＆ライブシナリオ検証

### 3-1. 全 52 エントリのプラグイン名・権限・コマンド突合

全 21 プラグインの `plugin.yml`（`FuguSoundboard` は `paper-plugin.yml`）および主要コマンド実装クラスを実読して突合した結果:

- **カテゴリ構成（9 カテゴリ・固定順・52 件）**: `rewards`(6), `shop`(6), `economy`(6), `combat`(8), `adventure`(7), `gear`(7), `casino`(4), `social`(5), `settings`(3) = 合計 52 件。`fugu-command-hub/src/main/resources/plugin.yml` の `softdepend` に全 21 外部プラグイン登録済み。
- **重点新設コマンド実在確認**:
  - `raid start` / `raid join` / `raid status`: `FuguRaid` (`fugu-raid/src/main/resources/plugin.yml`, `RaidCommand.java` L114-169) — 権限 `fugu.raid.use` 一致。
  - `jukebox ui`: `FuguJukebox` (`fugu-jukebox/src/main/resources/plugin.yml`, `JukeboxCommand.java` L102) — 権限 `fugujukebox.use` 一致。
  - `deathkeep upgrade`: `FuguPlayerUx` (`DeathKeepCommand.java` L52-59) — 権限 `fugu.deathkeep.use` 一致。
  - `pet upgrade`: `FuguPlayerUx` (`PetCommand.java` L44-60) — 権限 `fugu.pet.use` 一致。
  - `chatsound`: `FuguDiscordHub` (`FuguDiscordHubPlugin.java` L595 引数なしで `toggle` 実行) — 権限 `fugu.chatsound.toggle` 一致。
  - `matome`: `FuguDiscordHub` (`plugin.yml`) — 権限 `fugu.matome.use` 一致。
  - `coords gui`: `FuguCore` (`CoordsCommand.java` L38-41) — 権限 `fugu.coords.share` 一致。
  - `media status`: `FuguMediaBridge` (`MediaCommand.java` L34) — 権限 `fugu.media.use` 一致。
  - `slot odds`: `FuguGacha` (`SlotCommand.java` L54) — 権限 `fugu.casino.use` 一致。
  - `fugushop browse` / `fugushop list`: `FuguSignShop` (`SignShopPlugin.java` L220, L505) — 権限 `fugu.signshop.use` 一致。
  - `difficulty`: `FuguCore` (`DifficultyCommand.java` L33-36 GUI を開くため `keepOpen=false` 妥当) — 権限 `fugu.difficulty.view` 一致。
  - `soundboard`: `FuguSoundboard` (`paper-plugin.yml`, `FuguSoundboardPlugin.java` L25) — 一致。
  - **`fugu packs`**: `FuguCore` (`FuguCorePlugin.java` L1590-1616) — コマンド自体は実在するが、引数なし `fugu packs` は**状態確認のみ**で再適用は `fugu packs apply` が必要。カタログ説明文「リソースパックを再適用」との齟齬あり（`B135-R1-007`）。

### 3-2. ライブシナリオ `distribution/live-test/scenarios/b135-menu-hub.mjs` 精査

- 使用ボット: `fugubot1` のみ（規定準拠）。
- コマンド間隔: `COMMAND_GAP_MS = 11_000` を `pauseUntil` で `playerCommand`・`openMenuCommand` の全チャットコマンドに適用。
- スロット番号・メッセージ照合:
  - タイトル `ふぐメニュー`（`HubGui.TITLE` 一致）、報酬付与 `reward ok`（`FuguCorePlugin.java` L1579 一致）、受取通知 `件受け取りました`（`MailboxFormatter.java` L155 一致）、物価かご `物価かご`（`PriceBasketTexts.java` L10 一致）。
  - スロット 0（`rewards` タブ・`sunflower`）、スロット 2（`economy` タブ）、スロット 9 / 11（`lime_stained_glass_pane` 選択インジケータ）、スロット 22（`HOME_MAIL_SLOT`）、スロット 45（`nether_star`）、スロット 46（`gold_ingot`）、スロット 47（固定郵便・CMD 11002 → 11001）、スロット 48（`clock`）、スロット 53（`barrier`）、rows 2-4（スロット 18–44）の `bread` / 郵便 2 枠すべて `HubGui.java` と 100% 一致。
- スクリーンショット: `b135-01-home-unread`〜`b135-05-menu-chest` の 5 枚を `ctx.shot` で取得しサイズ > 0 検証。
- 冪等性＆クリーンアップ: `finally` で GUI クローズ・`deop`・`gamemode survival`・`effect clear`・`clear`・切断を実施。2 回連続実行に支障なし（**PASS**）。

### 3-3. その他チェック（正常確認済み項目）

- `HubPinStore.java`: 原子的保存（同一ディレクトリ temp ファイル + `ATOMIC_MOVE` フォールバック + `finally` 削除）、破損/欠損耐性、デフォルトピン全解除時の `customized=true` 維持（復活しない）ロジックは正常。
- `HubLayoutMath.java`: 320×200〜1920×1080 で重なりゼロ・枠内収容を確認。
- `HubMenuScreen.java`: `enableScissor` は 2 箇所（L146-156, L348-396）とも `try/finally` で確実に `disableScissor()` 呼び出し。未知アイテム ID は `Items.PAPER` フォールバック。クリック当たり判定矩形はすべて描画矩形と一致。
- `FuguCompanionClient.java` / `lang/*.json` / `JukeboxKeybindDefaultsTest.java`: `key.fugu-companion.hub_menu`（既定 `H`）の翻訳キー日英一致・全キー非衝突確認済み。
- `git diff --check`: 対象ファイルに空白エラーなし（終了コード 0）。

---

## 4. 検出指摘一覧（Round 1）

### B135-R1-001 [P0] 全角空白（`\u3000`）のみの検索入力で無限再帰 (`StackOverflowError`) しクライアントがクラッシュする

- **該当箇所**:
  - `fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/hub/HubMenuState.java` L263-290, L325-344
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/hub/HubMenuScreen.java` L268, L337
- **事象・原因**:
  - `HubMenuState.visibleEntries()`（L267-270）は `searchQuery.trim().isEmpty()` で検索中かどうかを判定しているが、Java の `String.trim()` は `<= U+0020` のみ除去するため、日本語全角空白 `"\u3000"` は空にならず `searchEntries("\u3000")` を呼び出す。
  - `searchEntries()`（L287-290）は `tokenizeQuery("\u3000")`（内部で `\u3000` → 半角空白変換後に `trim()`）を呼び出し、空リストが返ると `return visibleEntries();` を実行する。
  - 結果、`visibleEntries()` ↔ `searchEntries()` の**無限相互再帰**が発生し、検索欄で全角スペースを 1 回入力した瞬間に `StackOverflowError` で Minecraft クライアントが即クラッシュする。
  - あわせて `HubMenuScreen.java` L268 / L337 も `state.searchQuery().trim().isEmpty()` を使用しており、全角空白のみを検索中扱いしてしまう。
- **修正案**:
  1. `HubMenuState` に `public boolean isSearching() { return !tokenizeQuery(searchQuery).isEmpty(); }` およびタブ一覧専用の非再帰メソッド `tabEntries()` を追加する。
  2. `visibleEntries()` は `List<String> tokens = tokenizeQuery(searchQuery);` を評価し、空なら `tabEntries()`、非空なら `searchEntriesByTokens(tokens)` を返すようにして相互再帰を構造的に排除する（`searchEntries(String)` も `tokens.isEmpty()` 時に `tabEntries()` を返す）。
  3. `HubMenuScreen.java` L268 / L337 を `state.isSearching()` に置き換える。
  4. `HubMenuStateTest` に `state.setSearchQuery("\u3000")`・`" \u3000 "` の回帰テストを追加する。

---

### B135-R1-002 [P1] `fugu_raid` ワールドでの `HELLO` 受信時に `RAID_DENIED` が最大 12 回連投され、レイド離脱後もセッション中 Companion UI が使えなくなる

- **該当箇所**:
  - `fugu-command-hub/src/main/java/dev/fugu/hub/HubChannelHandler.java` L72-93
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/hub/HubClientMod.java` L63-101
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguCompanionClient.java` L113-117
- **事象・原因**:
  - `HubChannelHandler.onPluginMessageReceived()` は、権限確認や `decodeC2S()` の前に `fugu_raid` チェックを行い、すべてのパケットに対して `player.sendMessage(Component.text(HubSecurity.RAID_DENIED, NamedTextColor.RED))` を送信している。
  - Companion 導入プレイヤーが `fugu_raid` 内でログイン/再接続すると、`HubClientMod` が 0.5 秒おきに最大 12 回 `HELLO` を自動送信するため、プレイヤーが `/menu` や `H` を押していないのに「レイド中は /menu を開けません」がチャットに 12 連投される（また不正パケット・無権限パケットでもレート制限なくチャット送信される）。
  - さらに 6 秒で `HELLO` リトライ上限（12 回）を使い切ると、その後プレイヤーが通常ワールドへ帰還しても `AFTER_CLIENT_LEVEL_CHANGE` で `HELLO` を再試行しないため、再接続するまでセッション中ずっと `isHubClient == false` のままバニラチェストにフォールバックし続ける。
- **修正案**:
  1. `HubChannelHandler.onPluginMessageReceived()` で先に `fugu.hub.use` 権限確認と `HubWireCodec.decodeC2S(message)` を行う。
  2. `fugu_raid` 内では全リクエストを fail-closed で拒否しつつ、`RAID_DENIED` チャット通知は `OPEN_REQUEST` / `EXECUTE`（クールダウン付き）のみに限定し、`HELLO` / `REFRESH_REQUEST` では無音破棄する。
  3. `HubClientMod` に `onLevelChange(Minecraft client)` を追加し、`FuguCompanionClient` の `ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE` から呼び出して、`!STATE.isServerSupported()` かつ接続中であれば `HELLO` リトライを再開する。

---

### B135-R1-003 [P1] 2 回目以降の `/menu <カテゴリID>` 実行時に `initialTab` が無視され、前回のタブ・検索語のまま開く

- **該当箇所**:
  - `fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/hub/HubMenuState.java` L73-93
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/hub/HubMenuScreen.java` L102-105
- **事象・原因**:
  - `HubMenuState.applyOpenMenu(nextSnapshot)`（L78-83）が `if (!hadSnapshot || !isValidTab(this.activeTab, nextSnapshot))` のときしか `nextSnapshot.initialTab()` を反映していない。
  - そのため、セッション内で一度でも `/menu` を開いた後は、`/menu economy` や `/menu rewards` を実行してサーバーが `OPEN_MENU(initialTab="economy")` を返しても、前回の `activeTab`（例: `home`）のままになり指定タブが開かない。
  - また前回の `searchQuery` も `applyOpenMenu` でクリアされないため、前回検索した語句が残ったまま検索結果画面が表示され、要求したカテゴリが見えない（すでに画面が開いていた場合は `searchBox` との同期も取られない）。
- **修正案**:
  1. ライブ更新は `STATE_UPDATE` が担い、`OPEN_MENU` は明示的なメニューオープン要求に対する応答であるため、`applyOpenMenu(nextSnapshot)` では常に `nextSnapshot.initialTab()`（妥当なら採用、不正なら `HOME_TAB`）を `this.activeTab` へ反映し、`this.searchQuery = ""` に初期化したうえで、`selectedEntryId` を現在の `visibleEntries()` に対して再検証する。
  2. `HubMenuScreen.onSnapshotUpdated()` でも `searchBox` の表示文字列を `state.searchQuery()` と同期し、`gridScroll = 0` にリセットする。
  3. `HubMenuStateTest` に 2 回目の `applyOpenMenu` で `initialTab="economy"` が反映され、残留 `searchQuery` がクリアされるテストを追加する。

---

### B135-R1-004 [P2] 検索 0 件・空タブ時に `selectedEntryId` が残留し、無関係な項目が詳細パネル表示＆Enter/「実行」で誤実行される

- **該当箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/hub/HubMenuScreen.java` L702-717
  - `fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/hub/HubMenuState.java` L157-164
- **事象・原因**:
  - `HubMenuScreen.ensureValidSelection()` は `visible.isEmpty()` のとき `return;` で抜けてしまい `state.setSelectedEntryId(null)` を行わない。
  - 一方 `HubMenuState.selectedEntry()` は `findEntry(selectedEntryId)` で全 52 エントリを検索して返すため、検索結果が 0 件（「一致する項目がありません」表示中）でも直前の選択項目が詳細パネルに残り続け、`Enter` キーや「実行」ボタンでその無関係なコマンドが実行されてしまう。
- **修正案**:
  1. `HubMenuScreen.ensureValidSelection()` で `visible.isEmpty()` の場合に `state.setSelectedEntryId(null);` を呼ぶ。
  2. `HubMenuState.selectedEntry()` も `visibleEntries()` 内に `selectedEntryId` が存在する場合のみそれを返し、`visibleEntries()` が空なら `Optional.empty()` を返すようにする。
  3. `HubMenuStateTest` に検索 0 件時 `selectedEntry().isEmpty()` の単体テストを追加する。

---

### B135-R1-005 [P2] 「更新」ボタン (`REFRESH_REQUEST`) が 5 秒 TTL 内だとキャッシュを再取得せず、`fugu_claim` 実行時も残高キャッシュが更新されない

- **該当箇所**:
  - `fugu-command-hub/src/main/java/dev/fugu/hub/HubChannelHandler.java` L99-103, L192-221
  - `fugu-command-hub/src/main/java/dev/fugu/hub/HubDashboardService.java` L80-99, L314-322
- **事象・原因**:
  - ヘッダーの「更新」ボタンを押して `REFRESH_REQUEST` を送っても、`HubChannelHandler` は `dashboard.snapshot()` をそのまま呼ぶため、5 秒 TTL 内は残高・未受取郵便件数とも再フェッチされず古い値が返る。
  - また `fugu_claim`（アイテムだけでなくコインも受け取る）の実行後、`HubChannelHandler.execute()` は `dashboard.invalidateMailbox()` のみ呼び、残高キャッシュを無効化しないため、+10t / +30t の `STATE_UPDATE` でもコイン残高が最大 5 秒間古いままになる。
- **修正案**:
  1. `HubDashboardService` に `requestRefresh(UUID playerId)`（または `invalidateAll`：`fetchedAt` をクリアし generation を進めるが、既知の `balances`/`mailboxCounts` は残して「確認中...」への一瞬のちらつきを防ぐ実装、または `invalidateBalance`）を追加する。
  2. `HubChannelHandler` の `REFRESH_REQUEST`（クールダウン済み）および `fugu_claim` 実行後（+10t / +30t）で残高・郵便の両方を再取得対象にする。

---

### B135-R1-006 [P2] ヘッダー郵便ボタンで未受取 10 件以上のとき、赤バッジと横の件数テキストが重複表示かつ描画重なりを起こす

- **該当箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/hub/HubMenuScreen.java` L210-224
- **事象・原因**:
  - ヘッダーの `mailboxRect` で `drawMailboxIcon`（16×16 の `mailbox_pending.png`、既に赤丸あり）の上に `drawRedBadge(g, iconX + 8, iconY - 1, pending)` を描き、さらに右隣の `iconX + 18` に同じ数字 `mailText` を描画している。
  - 同じ未受取件数が二重表示されるうえ、`pending >= 10`（2 桁や `99+`）では `drawRedBadge` の幅 `bw` が 11〜16px になり右端が `iconX + 19..24` に達して `iconX + 18` の `mailText` と重なる。
- **修正案**:
  - ヘッダーの郵便ボタンでは `drawMailboxIcon` + 横の件数テキスト `mailText` のみ（`drawRedBadge` を省く）、または `drawMailboxIcon` + `drawRedBadge` のみ（`mailText` を省く）のどちらか一方に統一し、重複と重なりを解消する。

---

### B135-R1-007 [P2] `HubCatalog.java` の `fugu_packs` の説明文が「再適用」だが実コマンドは状態確認のみの `fugu packs`

- **該当箇所**:
  - `fugu-command-hub/src/main/java/dev/fugu/hub/HubCatalog.java` L841-853
  - 実実装参照: `fugu-core-plugin/src/main/java/dev/fugu/paper/FuguCorePlugin.java` L1590-1616, `CoreResourcePackCoordinator.java` L237
- **事象・原因**:
  - `HubCatalog` の `fugu_packs` は `summary="リソースパックを再適用"`、`detail="配布中のリソースパックの状態を確認して再適用します"` となっているが、`command="fugu packs"` は `FuguCorePlugin.listPacks` 上で状態表示のみ行い、再適用には `/fugu packs apply`（または `reload`）が必要。
- **修正案**:
  - 誤クリックによる不要なパック再読込を避けつつ実態と一致させるため、`summary="リソースパック状態確認"`、`detail="配布中のリソースパック状態を確認（再適用は /fugu packs apply）"` のように説明文を実コマンド挙動へ合わせる（あるいは再適用を直接実行する仕様にするなら `command="fugu packs apply"` へ変更し `HubCatalogTest` も合わせる）。

---

## Round 2 独立再監査（2026-12-03）

### Round 2 総合判定

- **最終判定: GO（P0=0 / P1=0 / P2=0）**
- Round 1 指摘 7 件: **全 7 件 CLOSED**（REOPEN: 0 件）
- 新規指摘: **0 件**（副作用・取りこぼし・新規バグなし）
- ビルド・テスト確認: `docs/audits/b135-gradle-test.log`（`BUILD SUCCESSFUL in 19s` / 25 tasks executed）、`git diff --check`（EXIT=0）

### Round 1 指摘 7 件の再検証結果

| ID | 重大度 | ステータス | 検証エビデンス（実コード・回帰テスト） |
| --- | --- | --- | --- |
| `B135-R1-001` | P0 | **CLOSED** | `HubMenuState.java` L119-121 (`isSearching()`), L279-309 (`tabEntries()` / `visibleEntries()` / `searchEntries()` が `tokenizeQuery()` 経由で非再帰分岐し相互再帰を構造的に排除)。`HubMenuScreen.java` L290, L359-361 も `state.isSearching()` を使用。`HubMenuStateTest.fullWidthWhitespaceSearchDoesNotRecurseAndTreatsAsNotSearching()` で `"\u3000"`・`"  \u3000  "` を検証済み。 |
| `B135-R1-002` | P1 | **CLOSED** | `HubChannelHandler.java` L73-90, L117-131 で権限確認→`decodeC2S()`→`fugu_raid` 判定の順に修正し、`OPEN_REQUEST` / `EXECUTE` のみクールダウン付きで `RAID_DENIED` 通知、`HELLO` / `REFRESH_REQUEST` は無音 fail-closed 拒否（`HubProtocolTest` L207-211 で検証）。クライアント側は `FuguCompanionClient.java` L113-118 から `HubClientMod.onLevelChange(client)`（L89-103）を呼び出し、クライアントメインスレッド上で `HubMenuScreen` 表示中のみ安全に閉じ、`!STATE.isServerSupported()` なら `HELLO` リトライを再開。 |
| `B135-R1-003` | P1 | **CLOSED** | `HubMenuState.applyOpenMenu()`（L73-83）が常に妥当な `initialTab` を反映し `searchQuery = ""` にクリア＋`realignSelectionToVisible()` を実行。`HubMenuScreen.onSnapshotUpdated()`（L111-124）は `syncingSearchBox` ガード付きで `searchBox` を同期し `gridScroll = 0` へリセット（`init()` L91-105 も同一ガード）。`HubMenuStateTest.secondApplyOpenMenuAppliesInitialTabAndClearsSearchQuery()` で検証済み。 |
| `B135-R1-004` | P2 | **CLOSED** | `HubMenuState.selectedEntry()`（L154-164）が `visibleEntries()` のみを探索し、`realignSelectionToVisible()`（L166-180）および `HubMenuScreen.ensureValidSelection()`（L724-740）が `visible.isEmpty()` 時に `selectedEntryId = null` へクリア。検索 0 件時は詳細パネルの実行/ピンボタンが無効化され `Enter` でも誤実行されない（`HubMenuStateTest.emptySearchResultClearsSelectedEntry()` で検証）。 |
| `B135-R1-005` | P2 | **CLOSED** | `HubDashboardService.java` L330-350 に `invalidateBalance()` / `invalidateForRefresh()` を追加し、既知の `balances`・`mailboxCounts` を保持したまま `fetchedAt` のみ破棄＋世代インクリメント（ちらつき防止）。`requestBalance` 完了時（L163-167）の世代不一致再コールバックも `player.isOnline()` / `closed` ガードによりレース安全。`HubChannelHandler.java` L101-108 (`REFRESH_REQUEST`)・L213-251 (`fugu_claim` 後 +10t/+30t) で呼び出し済み（`HubDashboardServiceTest.invalidateBalanceAndRefreshExpireTtlWithoutFlicker()` で検証）。 |
| `B135-R1-006` | P2 | **CLOSED** | `HubMenuScreen.java` L228-252 でヘッダー郵便ボタンを `drawMailboxIcon(g, iconX, iconY, pending)`（16×16 差分テクスチャ）＋右隣 `iconX + 19` の `mailText`（`"0"` / `"N件"` / `"99+件"`）へ一本化し、赤バッジ重複と 2 桁以上の描画重なりを完全解消。カード一覧（L389-392）・詳細パネル（L499-502）の `MAILBOX_STATE` 差分テクスチャ描画も維持確認済み。 |
| `B135-R1-007` | P2 | **CLOSED** | `HubCatalog.java` L840-853 で `fugu_packs` の `summary="リソースパック状態確認"`、`detail="配布中パックの状態を確認（再適用は /fugu packs apply）"` に修正し実コマンド挙動と完全一致（`HubCatalogTest` L190-192 で検証）。 |

### 再ビルド済み JAR 差分メールテクスチャ SHA-256 検証（実測）

- 対象 JAR: `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-companion-fabric\libs\FuguCompanion-0.1.7-S9.jar`（`1,068,057 B` / `2026-12-03 09:00:04`）
- `assets/fugu-companion/textures/gui/hub/mailbox.png`（241 B）: `7596BFEF7053446C79872356BA66ABDB29A88AC648F48DF8B8C109C800FC2812`（リソースパック原本と**完全一致**）
- `assets/fugu-companion/textures/gui/hub/mailbox_pending.png`（286 B）: `CA8D2A89EBD596EDC7BD5F062E68D56F032E3D27A6DCCE0D471E3BEE2E034889`（リソースパック原本と**完全一致**）
