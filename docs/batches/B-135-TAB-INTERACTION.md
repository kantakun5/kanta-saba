# B-135 TAB INTERACTION — Alt長押し・行hover詳細・取引開始

状態: **B-135-0 応答経路スパイクPASS（2026-11-15）＋クライアント実装（B-135-B/C/D/E）・単体PASS。B-136の`/pay`送金入口も同じ経路へ接続・単体PASS。サーバー入口（B-135-A）、bot 2回連続、実機目視、stage、コミットは未実施。B-135全体は未CLOSED。**  
前提: B-134のデータ/APIが先。B-131は実機検証中で未CLOSED（別件継続）。B-132 / B-133はCLOSED済み。  
親: `plans/03-PLAYER-UX.md` §4 TAB/Discord状態、`plans/01-DISCORD-HUB.md` §7 presence。  
対象決定: **D-044**（TAB/座標）、**D-042**（Discord TAB）。party新設は**D-046の範囲外**として今回非ゴール。  
関連: [B-134](B-134-TAB-DATA.md) / [B-136](B-136-PAY.md)

> **プロトコル固定**: mod version、handshake `0.1.0`、`fugu:media_offer` v1、`fugu:media_config` v1、必須featureを変えない。**新しいCompanionチャネルを入れたくなったら、この計画の外**として停止し、ユーザーへ再確認する。

---

## 1. ゴール

1. Companion導入時だけ、**Alt長押し（左Alt）でカーソル付きのプレイヤー一覧Screen**を開く。通常はserver-side TABをそのまま使う。
2. 行hoverで**その1人だけ**の詳細（B-134のserver-authoritative summary）を取得する。全員分を先読みしない。
3. 行クリックで**対象を固定**し、詳細から**既存の `/trade` を呼ぶ**。押す前に相手のGUIも即開くことを明示し、「offer承認済み」に見せない。**送金画面へ進むボタン**も置くが、実行はB-136のPayServiceのみ。
4. **Alt+TabのOS切替**、Esc、resize、focus lossで状態を残さない。`releaseAll`、Altラッチ解除、保留リクエスト取消。
5. `setScreenAndShow` を使わない。描画中のI/O・ネットワーク・DB・ファイル読書きをしない。テクスチャを解放する。
6. 既存のserver TABを壊さない。Companionなし/旧clientはB-134のserver-side TABのまま。
7. 単体（レイアウト/入力/state/cache）＋サーバーbot 2回連続＋ユーザーの簡単な目視。

## 2. 非ゴール

- **新規Companionチャネル、payload version変更、handshake/media v1変更、必須feature追加**。
- 通常時のclient-side TAB置換。Altを離したらserver TABへ戻る。
- **送金の実行はB-136のPayServiceのみ**。B-135は**送金画面へ進むボタンと遷移**だけを作る。`/pay`をB-135で実行しない。B-136の`/pay`独立検証後に接続する。
- 取引の仕様変更（hold/capture、承認フロー、GUI配置、税率）。`/trade` の既存動作を呼ぶだけ。
- オフライン相手との取引（不可）。オフライン検索のUIは行うが、取引ボタンはonlineのみ。
- party、新ソーシャル機能、フレンド一覧。
- デザイン最終文言・配置。ユーザーが画像で承認した**構造**を参照し、文言は仮。
- 本番配備、本番クライアントjar差し替え、実DB/playerdata/bags。

## 3. ロックした判断

### 3.1 ユーザー決定（変更禁止）

| # | 判断 |
|---|---|
| L-1 | **Alt長押し**でカーソル・プレイヤー行hover詳細。通常はserver-side TAB。 |
| L-2 | Companion Screenは**server TABの再描画**。server TABを常時置き換えない。 |
| L-3 | 詳細は**hoverした1人をUUIDで照会**。全員先読みしない。 |
| L-4 | 詳細は**サーバー権威のsummary**をB-134から取得。原則は既存プロトコル変更なし。 |
| L-5 | 詳細から**取引開始**。`/trade <player>` の既存機能を呼ぶだけ。**即時に相手もGUIが開く**。 |
| L-6 | 押下前に**対象UUID / オンライン / plugin / 権限**を確認。「offer承認済み」に見せない。 |
| L-7 | **送金画面へ進むボタンは作る**。実行はB-136のPayServiceのみ。B-135は`/pay`を実行しない。`/pay`独立検証後に接続する。 |
| L-8 | `setScreenAndShow` 禁止、描画I/O禁止、`releaseAll`、Altラッチ、Esc/resize。既存のフリーズ/描画ルールを守る。 |
| L-9 | クライアント見た目はユーザーが簡単に目視。エージェントが最終合否を決めない。 |

### 3.2 この計画でロックした技術判断

| # | 判断 | 理由 |
|---|---|---|
| T-1 | 詳細/ページ取得は**短いコマンド応答**（`/fugu tab page|detail|trade`）を使う。 | 新チャネル・payload version変更を避ける。既存プロトコルを触らない。 |
| T-2 | 応答は1行の構造化テキスト（例: `FGT1|detail|<nonce>|<json>`）。**サーバーの公開制御後の値だけ**を載せ、秘密・個人の非公開値・IP・Discord ID等を含めない。クライアントは`ClientReceiveMessageEvents.ALLOW_GAME`で自分のリクエストのnonceだけ拾い、表示をキャンセルする。 | チャットをUIデータに使うが、表示は消す。nonceで古い応答を捨てる。反応ログが見えても公開情報だけ。 |
| T-3 | ページは**20行**、detailは**1人**、キャッシュは**3秒**。閉じたら全消去。 | 全員先読みをしない。TTLで古い値を出さない。 |
| T-4 | サーバーはCoreの`TabAggregationService` / `TabSnapshot`（B-134）を呼ぶだけ。B-135はデータの正本を持たない。 | マスク・privacyをB-134/Coreに一元化。 |
| T-5 | 取引は`/fugu tab trade <uuid> <nonce>` → サーバーが再確認 → 既存`/trade <currentName>`をdispatch。 | UUIDでなりすましを防ぎ、既存TradeServiceの挙動を変えない。 |
| T-6 | Altは**左Altの300ms長押し**で開く。Alt+Tabが先に成立したら開かない/閉じる。 | OSショートカットを奪わない。 |
| T-7 | Screenは`client.gui.setScreen`で開く。`setScreenAndShow`を使わない。描画はメモリのみ。 | 既存のフリーズ規則（HANDOFF §7）。 |
| T-8 | 詳細取得はtickから非同期に投げ、renderでは待たない。例外は握って画面を落とさない。 | 描画停止を防ぐ。 |

## 4. 残るユーザー決定

**なし。** 以下は実装値/デザイン仮で、コード着手を止めない。

| # | 区分 | 内容 |
|---|---|---|
| I-1 | 実装値 | Alt長押し**300ms**、hover 300ms、page 20、cache 3秒。 |
| I-2 | デザイン仮 | 詳細パネル・取引ボタン・送金画面へ進むボタンは既存モックの構造に沿う。最終文言は未確定。色・アニメーション追加は非ゴール。`docs/design/`は触らない。 |
| I-3 | セキュリティ | 短いコマンド応答は**公開制御後の値だけ**。反応ログが見えても良いが、秘密・個人の非公開値・IP・Discord ID等は含めない。nonce・レート制限・表示キャンセルを使う。新しいプロトコルは追加しない。 |

## 5. 通信経路の比較（採用: 短いコマンド応答）

| 案 | 内容 | 長所 | 短所 | 判定 |
|---|---|---|---|---|
| **A. 短いコマンド応答（採用）** | `/fugu tab page|detail|trade` の1行応答をclientが拾う | 既存プロトコル/チャネル/version不変。実装が小さい | チャット経路。nonce/レート制限/表示キャンセルが必要 | **採用** |
| B. 既存 `state_s2c` に追加sub-message | HUD stateのJSONに`tab_detail`を足す | チャット不要 | 既存プロトコルの意味変更。旧clientの解釈リスク | 不採用 |
| C. 新 `fugu:tab_*` チャネル | 専用channel | 最もきれい | **計画外**。ユーザー再確認が必要 | 不採用（必要なら停止） |
| D. server-side GUI | Bukkit inventoryで詳細 | client変更なし | Companion Screenの要件を満たさない | 不採用 |

**Aのゲート**: 実装前に、現在のCompanionが`ClientReceiveMessageEvents.ALLOW_GAME`で1行を非表示にし、nonceで相関できることをスパイクする。できない場合は**停止して報告**。新チャネルを勝手に足さない。

### 5.1 応答の形（案）

```text
FGT1|page|<nonce>|<cursor>|<json>
FGT1|detail|<nonce>|<uuid>|<json>
FGT1|trade|<nonce>|<result>|<message>
FGT1|error|<nonce>|<code>|<message>
```

- JSONはB-134の`TabRow`/`TabDetail`をそのまま。HIDDENは値なし。
- 1メッセージ1行。長すぎる場合はページを分ける。チャット長上限を超えない。
- サーバーは`viewer`の権限・レート（例: 250msに1回）を確認。`nonce`はclient生成の短い乱数。古いnonceは捨てる。
- 応答は**実行者だけ**に送る。他playerへbroadcastしない。
- **公開制御後の値だけ**。秘密、個人の非公開値、IP、Discord ID、内部world pathを含めない。

## 6. 画面・入力・状態

### 6.1 開閉

- `Left Alt` down開始。300ms保持で`TabOverlayScreen`を`client.gui.setScreen`。
- Alt releaseで閉じる。`Alt`ラッチを解除。
- `Esc`で閉じる。`resize`ではレイアウト再計算のみ（I/Oしない）。壊れたら閉じる。
- window focus loss / `Alt+Tab` / screen removed: 閉じる、`releaseAll`、リクエスト取消、cache消去。
- 開いている間もserver-side TABは裏で有効。閉じたら通常TABが見える。

### 6.2 入力

- カーソル表示。マウス移動でhover行を更新（描画内でfetchしない。tickでdebounce）。
- hover 300msで`detail`要求。同じUUIDのcache（3秒）があれば使う。
- 行クリックで**対象固定**。固定中はhoverで詳細を差し替えない。空クリック/同ボタンで解除。
- スクロールでページ。ページ境界で次ページを取得。全ページ先読みしない。
- `Tab`キーはScreen内のフォーカス移動に使い、OSのAlt+Tabに委ねない。Alt+TabがOSに取られたら閉じる。
- `Enter`/clickで取引ボタン。`Shift`等の修飾は既存画面の流儀に合わせる。

### 6.3 取引ボタン

- 表示条件: 対象がonline、`FuguTrade` enabled、viewerが`fugu.trade.use`、自分でない。
- 押下時、clientはcacheのUUID/onlineだけを**UX確認**に使う。サーバーが再確認する。
- サーバー`/fugu tab trade <uuid> <nonce>`:
  1. viewerがPlayer、UUIDがdirectory/onlineに存在。
  2. `target.getUniqueId().equals(uuid)`、online、selfでない。
  3. `FuguTrade` enabled、viewerに`fugu.trade.use`。
  4. `Bukkit.dispatchCommand(viewer, "trade " + exactCurrentName)`（既存TradeService）。
- 文言は「取引を開始（相手の画面も開きます）」。**「承認待ち」「offer承認済み」と表示しない**。
- 失敗時は理由を出す。相手のGUIは開かない。アイテム/コインは動かない。
- **送金画面へ進むボタン**は置く。押すとB-136の送金画面へ遷移するだけ。**B-135は`/pay`を実行しない**。B-136の`/pay`独立検証後に接続し、実行はB-136のPayServiceのみ。

### 6.4 送金画面へ進むボタン

- 表示条件: 対象UUIDがB-134のsummaryにあり、自分でない。online/offlineはB-136の仕様に従う（索引に無い相手は不可）。
- 押下で**遷移1回**。連打で画面を多重に開かない。金額入力・最終確認・実行はB-136。
- B-135単独では送金しない。B-136未実装/未有効時はボタンを無効化するか、送金画面を開かない。
- 仮文言は「送金画面へ」。最終文言はデザイン。色・アニメーション追加はしない。

### 6.5 フリーズ/描画ルール

- `setScreenAndShow`を使わない。`client.gui.setScreen`のみ。
- `extractRenderState`/`render`でネットワーク、DB、ファイル、`Bukkit`、`CompletableFuture.join`をしない。
- `extractBackground`を1フレームで2回呼ばない。
- 例外はcatchしてログ。画面を落とさない。
- 閉じる/キャッシュ追い出しでテクスチャを解放。`releaseAll`。
- Altラッチが残らない。Screenを閉じた後にキーが押しっぱなしにならない。

## 7. 対象モジュール / ファイル候補

| モジュール | ファイル候補 | 内容 |
|---|---|---|
| `fugu-companion-fabric` | `.../client/tab/TabOverlayScreen.java`（新規） | Alt Screen、行描画、hover/pin、詳細パネル、取引ボタン、**送金画面へ進むボタン** |
| | `.../client/tab/TabOverlayInput.java`（新規） | Altラッチ、Alt+Tab、releaseAll、Esc/resize |
| | `.../client/tab/TabOverlayState.java`（新規） | page/detail cache、nonce、UUID固定、TTL |
| | `.../client/tab/TabCommandClient.java`（新規） | `/fugu tab page|detail|trade` 送信、応答パース、表示キャンセル |
| | `FuguCompanionClient.java` | tickで開閉、screen set、初期化。**protocol/helloは触らない** |
| | `src/test/.../TabOverlay*Test.java` | layout/hit/input/state/cache/nonce |
| `fugu-core-plugin`（B-134） | `.../tab/TabCommand.java` | 既存 `/fugu tab` に `page` / `detail` / `trade` を追加。`detail` は現在admin限定なので、公開detail/pageは `fugu.tab.use`、診断は `fugu.tab.admin` に分ける。 |
| | `.../tab/TabAggregationService.java` / `TabSnapshot.java` | page/detail用のマスク済みデータ。B-135はDB/providerを直接読まない。 |
| | `.../tab/TabTradeAction.java`（新規helper） | UUID/online/plugin/permission再確認、既存`/trade` dispatch。コマンド登録は`TabCommand`に統一。 |
| `fugu-trade` | **変更なし**（既存`TradeService.start`/`/trade`を呼ぶ） | 取引仕様を変えない |
| `docs/ops/VISUAL-CHECKS.md` | 追記（実装時） | ユーザー目視の手順。`docs/design`は触らない |

**触らない**: `fugu-enchant-bridge`（B-131）、`fugu-server-shop`/`fugu-villager-bridge`（B-132）、`fugu-raid`（B-133）、`CompanionNetworking`のchannel/version、`HelloC2S` features、media v1。

**identifierの所有**: `fugutab` はCoreが所有する。将来 `fugu-tab` を新設する場合だけ、Coreの `tab-expansion-enabled: false` で二重登録を避ける。今は新モジュールを作らない。

## 8. 実装順

```text
B-135-0 応答経路スパイク（使い捨てclient/サーバー）
  ├ 1行応答をALLOW_GAMEで非表示にできる
  ├ nonceで古い応答を捨てられる
  ├ 連投でchatが詰まらない
  └ 不可なら停止（新チャネルは計画外）

B-135-A サーバー入口（Core `TabCommand` の page/detail/trade）
B-135-B client state/cache/nonce
B-135-C Screen/row/hover/pin/詳細
B-135-D Alt入力/Alt+Tab/releaseAll/Esc/resize
B-135-E 取引ボタン（既存/tradeへ）
B-135-F 単体 → bot 2回連続 → ユーザー目視
```

**依存**: B-134の`TabAggregationService`/`TabSnapshot`/`TabCommand`が先。B-136はB-135の後にUI統合（`/pay`自体は並行可）。

## 9. テスト

### 9.1 単体（client）

| 対象 | ケース |
|---|---|
| layout | 画面サイズ/ GUI scale / resizeで行が崩れない。ページ境界。 |
| input | Alt 300ms、Alt+Tab、release、Esc、focus loss、`releaseAll`、ラッチ解除 |
| hover/pin | hover 300ms、pin中にhoverしても詳細が変わらない、解除 |
| state | nonce一致のみ採用、古い応答破棄、cache 3秒、閉じたら消去、UUID変更で破棄 |
| render safety | render中にI/O/ネットワークを呼ばない（コード検査/テスト） |
| trade button | offline/self/pluginなし/権限なしで押せない。押下後にサーバー拒否されたら表示だけ戻す |
| pay entry | 送金画面へ進むボタンは**遷移だけ**。`/pay`を送らない。連打で画面を多重に開かない。B-136未有効時は無効化 |

### 9.2 サーバーbot（2回連続）

- `fugubot1`/`fugubot2` で:
  1. `/fugu tab page` が20行以内、HIDDEN値を含まない。
  2. `/fugu tab detail <uuid>` が対象1人だけ。viewerの値が混ざらない。
  3. 連投（250ms未満）がレート制限され、chatが溢れない。
  4. `/fugu tab trade <uuid>`: offline/self/pluginなし/権限なしを拒否。
  5. 正常時は既存`/trade`が両方のGUIを開く。アイテム/コインは動かない（開始だけ）。
  6. 存在しないUUID/名前変更/曖昧名を拒否。
- 同一jarで**2回連続PASS**。失敗WARNはFAIL。

### 9.3 ユーザー目視（簡単）

- Alt長押しでカーソルと一覧。Altを離すと通常TAB。
- 行hoverで詳細。クリックで固定。Esc/resizeで閉じる。
- 取引ボタンで「相手の画面も開く」ことが読める。押すと両方GUI。承認済みに見えない。
- 送金画面へ進むボタンが出る。押してもB-135単独では送金されず、B-136の画面へ進むだけ。
- フリーズ、キーが残る、画面が閉じない、テクスチャ漏れがない。
- 文言・配置の最終合否はユーザー。`docs/design`は触らない。

### 9.4 evidence

client jar SHA / server jar SHA / commit（実装時）/ 起動ログ / page/detail/trade JSON / 2回の結果 / ユーザー目視メモ。本番は使わない。

## 10. 環境と禁止

- 新規の使い捨て環境。既存検証サーバーを使わない。
- 実DB、`playerdata`、`bags.yml`、本番、秘密を触らない。
- ボットは`fugubot1`〜`fugubot3`のみ。Discord/人のop名を使わない。
- Companion jarの差し替えはMinecraft終了後。ゲーム起動中に差し替えない。
- プロトコル/握手/media v1/必須featureを変えない。
- コミットはユーザーの明示指示があるまでしない。`distribution/resourcepack/FuguGachaTickets.zip`は毎回外す。

## 11. Roll back

| 対象 | 方法 |
|---|---|
| client | 旧Companion jarへ戻す（ゲーム終了後）。Screenを開かない設定/キーなしでもserver TABは維持 |
| server | Core `TabCommand` の interaction subcommandを無効化/revert。B-134のデータは残る |
| trade | 変更なし。既存`/trade`へ戻るだけ |
| cache | 再起動で消える。ファイル/DBなし |
| DB | B-135はDB変更なし |

## 12. 失敗時の回復・安全側

| 場面 | 挙動 |
|---|---|
| 応答が来ない/遅い | 詳細「取得できません」。古いcacheを出さない。再hoverで再試行 |
| nonce不一致/古い応答 | 破棄。画面に反映しない |
| 対象がoffline/名前変更 | 固定解除、取引ボタン無効。サーバーも拒否 |
| plugin/権限なし | 取引ボタンを出さない/押下後に拒否。アイテム/コインは動かない |
| Alt+Tab/focus loss | 閉じる、releaseAll、保留取消 |
| Screen例外 | catchして閉じる。server TABはそのまま |
| 応答経路が使えない | **実装停止**。新チャネルを勝手に追加しない |

## 13. 完了条件

- [ ] B-135-0の応答経路スパイクPASS（非表示・nonce・レート）。
- [ ] Alt長押し/解放、カーソル、hover詳細、固定、Esc/resize、focus lossが動く。
- [ ] `setScreenAndShow`なし、render I/Oなし、releaseAll、テクスチャ解放。
- [ ] page/detailはB-134のマスク済みデータだけ。全員先読みしない。
- [ ] 取引ボタンがUUID/online/plugin/権限を確認し、既存`/trade`を呼ぶ。即時両GUIを明示。
- [ ] 送金画面へ進むボタンは遷移だけ。B-135は`/pay`を実行しない。B-136の独立検証後に接続。
- [ ] プロトコル/握手/media v1/必須feature不変。
- [ ] 単体＋bot 2回連続PASS＋ユーザー目視。
- [ ] 本番・実DB・playerdata・bags・秘密を触っていない。**本番配備していない。**

## 14. 結果

**B-135-0（応答経路スパイク）のみ実施（2026-11-15）。製品実装・jar差し替え・本番・コミットは行っていない。**  
記入欄（実装後）: 実装日 / client jar SHA / server jar SHA / 単体 / bot 1回目・2回目 / ユーザー目視 / 仮文言一覧 / 失敗と対処 / 残存リスク。

### 14.0 B-135-0 応答経路スパイク結果（2026-11-15）

**判定: PASS（この経路が使えることの確認）／実クライアントでの非表示は未確認（0回）。**  
PASS を「実機で消えた」の意味に広げない。完了条件 §13 の1つ目は、ユーザー目視まで**未チェックのまま**にする。

| 層 | 方法 | 結果 |
|---|---|---|
| L1 契約 | 実 Fabric API 0.156.0+26.2 と実 Minecraft 26.2 の jar を `javap` | **PASS** |
| L2 ロジック | 実 `TabWireFormat.encodeDetail` の行を Temp のゲートで処理 | **139 checks / 0 fail × 2回** |
| L2b 実イベント | 実 `ClientReceiveMessageEvents.ALLOW_GAME` に登録し、実 `Component` で invoker を実行 | **7 checks / 0 fail × 2回** |
| L3 実クライアント | HUD から消えるか、`latest.log` に出ないか | **未実施** |

確認できたこと:

- `ALLOW_GAME` は `ChatListener.handleSystemMessage` の **HEAD・cancellable**。false で HUD 表示、チャット履歴、読み上げ、クライアント `latest.log` の `[CHAT]` まで止まる（バイトコード）。
- イベントは **クライアントのメインスレッド**（`PacketProcessor(gameThread)` → tick の `processQueuedPackets`）。listener から client 状態を触ってよい。I/O は禁止。
- `ALLOW_GAME` は全 listener の **AND**。他 MOD が先に false でも自 listener は行を受け取る。overlay も同じイベントに来るので **`overlay=true` を無視**する。
- 現行 Companion は `ALLOW_GAME` 未登録、`ChatListener` への mixin も無い。**新 mixin・新チャネル・握手変更なし**で追加できる。
- nonce は「自分が発行した nonce のみ」で相関でき、未知の nonce は消さない。1人分の UUID/名前/fields を厳密に読み、HIDDEN の値は wire にも適用後にも無い。
- 古い応答は **nonce one-shot + 8秒 TTL + 新要求で supersede + logout/画面close/hover変更で破棄**。サーバー時計とクライアント時計を比較しない。
- 壊れた行 / 制御文字 / `§` / 複数行 / 長すぎる行 / 異なる target / 名前変更 / 重複 / 期限切れは、**消すが適用しない**。
- 通常チャット・他MOD風の行・`FGT1` で始まらない行は消さない。最悪ケースの detail 行は 1331 文字（引用符を最大に逃がしても 2028 文字、上限 4096 未満）。

未確認・残存リスク:

- **実クライアントで行が消えること、`latest.log` に出ないこと、連投でフリーズしないこと**は未確認。ユーザー目視（B-135-F）まで CLOSED にしない。
- Paper の `CommandSender.sendMessage(Component)` の既定は legacy 文字列経由。provider 値の `§` で文字が落ちる可能性があるため、**B-135-A は `Component.literal` 経由で送り、2ボットで生テキスト一致を確認**する。必要なら B-134 の `TabWireFormat` で `§` も無害化する。
- `lastSeenEpochMs` は cash/XP/AFK を HIDDEN にしても wire に載る。非公開扱いにするかは B-134 の判断。
- Companion は `TabWireFormat` を共有できない（`fugu-core-api` はクライアント依存外）。同じ封筒・スキーマの小さい parser を**別実装**する。
- `page` / `trade` / `error` は未実装。nonce が自分の行は kind 不一致でも消すため、B-135-E の前に trade/error の parser を足す。
- サーバー側 250ms レート制限と実行者だけへの送信は未検証（B-135-A のボット）。
- 応答は **`FGT1|` が先頭**のまま送る（rank prefix・チャット装飾を付けない）。付くとクライアントは自分の応答と判定できず、チャットに見える。
- **チャット非表示（HIDDEN）**のプレイヤーには `ServerPlayer.sendSystemMessage` が通常チャットを送らない（overlay のみ）。detail は TTL で失敗表示になる。仕様として許容するかは B-135 で決める（新チャネル無しでは回避不可）。
- バニラ/旧クライアントには `FGT1` 行が見える（公開制御後の値のみ）。隠すなら B-135-A で握手 feature を見る。新チャネルは作らない。

証拠（Temp。リポジトリには入れていない）: `C:\Users\12100f\AppData\Local\Temp\opencode\b135-spike\evidence\` の `SPIKE-SUMMARY.md`、`api-contract.txt`、`jar-sha256.txt`、`harness-run.txt` / `harness-run-2.txt`、`allowgame-probe-run.txt` / `-run-2.txt`、`run-all.ps1`。  
製品コード・プロトコル・本番・実DB・`playerdata`・`bags.yml`・秘密・既存検証サーバー・ユーザーの `.minecraft` は未変更。コミットなし。

### 14.1 実装結果（2026-11-15、クライアント = B-135-B/C/D/E）

状態: **クライアント実装・単体まで。サーバー入口（B-135-A）と bot 2回連続、実機目視は未実施。B-135 は未CLOSED。**

| 層 | 実装 | 検証 |
|---|---|---|
| B-135-B state/cache/nonce | `fugu-companion-client/.../client/tab/`（`TabWireParse` / `StrictJson` / `TabResponseInbox` / `TabDetail` / `TabOverlayState`） | 単体 PASS |
| B-135-C Screen/行/詳細 | `TabOverlayScreen`、`TabOverlayLayout`、`TabFieldText`、`TabRowRect` | 単体 PASS / 実機未 |
| B-135-D Alt入力/Alt+Tab/Esc/resize | `TabOverlayInput`、`TabOverlayController`、`FuguCompanionClient` | 単体 PASS / 実機未 |
| B-135-E 取引/送金入口 | `TabTradeAction`、`TabOverlayState.tradeAttempt` / `payEntry` | 単体 PASS / サーバー未接続 |
| 行矩形 | `PlayerTabOverlayMixin`（`extractRenderState` HEAD + `extractPingIcon` HEAD） | `javap` で対象署名を確認。実機未 |
| render安全 | 静的テスト `TabOverlayRenderSafetyTest` | PASS |

実装の要点:

- **開閉**: 左Altの300ms保持で `client.gui.setScreen`。Alt解放・Esc・window focus loss・別Screen・logoutで閉じる。ラッチはone-shotで、Esc後にAltを押しっぱなしでも再オープンしない（一度離すまで）。`KeyMapping.releaseAll()` を open/close/disconnect で実行。**金額入力・オフライン検索の入力中はAltを離しても閉じない**（Alt+数字が文字にならない環境があるため）。Escで入力を取り消し、その次のAlt解放/Escで閉じる。focus lossは入力中でも閉じる。
  - **`Alt+Tab` は開く動線に使わない。** OSが先に取るため、Alt保持だけで開く（計画 §6.1 / T-6）。Screen内の `Tab` は選択移動に消費し、OSに委ねない。WindowsでAlt保持中にTabを押すとOSが切り替えるため、**↑↓とマウスでも選択できる**ようにした。OSに取られた場合は focus loss で閉じる。
- **一覧**: `Hud.getTabList().extractRenderState` をScreenから呼び、**server-side TABをそのまま再描画**（seedの状態・名前・座標・戦闘職/Jobs表示を壊さない）。行矩形はmixinが `extractPingIcon` の引数（columnWidth, x, y, PlayerInfo）から取得する。26.2のバイトコードで `x` はオンラインモード時 `rowX-9` なので `+9` して戻す。取得できない場合は**名前だけの簡易描画**に落ち、詳細要求はしない。
- **詳細**: hover 300ms で**その1人だけ**をUUID照会。固定中はhoverで差し替えない。cache 3秒、要求TTL 8秒、未応答は8秒で捨てて再試行、outstandingは常に1本。target切替/close/logout/別Screenでpendingとdetailを破棄。
- **マスク**: サーバーの `TabFieldText` と同じ規則。HIDDENは値を持たない（parserが値付きHIDDENを拒否）、UNKNOWN/UNAVAILABLEは `未定`（VC/AFKは `VC未定`/`AFK未定`）、NONEは `—`、Jobsは `+N` のみ（`+0` を出さない）。COOPはU-1未決定のため非表示。`online` フラグだけでオンライン/オフラインを出し、concealed（vanish/spectator）でも `online=true` + 全項目 `非公開` のまま（offlineと誤表示しない）。
- **取引**: 押下時に選択UUID・detailの一致・鮮度（3秒）・online・selfを再確認し、`/fugu tab trade <uuid> <nonce>` を送る。plugin/permissionはクライアントから確認できないためサーバー判定。文言は「取引を開始（相手の画面も開きます）」で、承認済みとは表示しない。結果は `FGT1|trade|...` の result で表示。
- **送金**: サーバーのコマンドツリーに `pay` がある時だけ入口を有効化（新チャネルなしのfeature detect）。押すと金額入力（数字と `.` のみ）に切り替わり、Enter/ボタンで `pay <uuid> <amount>` を**チャットと同じ経路**で送る。intent作成・3秒待ち・最終確認GUI・実行はB-136の `PayRuntime`/`PayService`/`PayConfirmGui` が行い、こちらは `/pay confirm` を送らず、残高・口座索引・現金を触らない。オンライン/オフラインの可否はサーバーのdirectoryが決める。オールドサーバーでは「送金画面へ（未対応）」のまま。
- **オフライン取引**: 取引は従来どおりonlineのみ。送金だけはoffline詳細でも入口を出し、索引に無ければサーバーが拒否する。
- **オフライン検索**: パネルの検索行（`/` またはクリック）から `/fugu tab detail <name> <nonce>` を送り、サーバーの directory で解決する。**一覧には追加しない**（`lookupId` は別枠）。応答のUUIDはnonce+名前で照合。
- **描画安全**: `setScreen` のみ（`setScreenAndShow` なし）、`extractBackground` は**Screenフレームワークが1回だけ**行い、こちらからは呼ばない（既定blurの二重呼び出し対策）、テクスチャ登録なし、render内でネットワーク/ファイル/コマンド送信なし、例外はcatchして次tickで閉じる。`ALLOW_GAME` は `TabOverlayController.register()` の1箇所だけ。通常チャット・他MODの行・未知nonceの `FGT1` は消さない。

単体（同一環境、`JAVA_HOME=C:\fugu-work\tools\jdk-25` / `GRADLE_USER_HOME=C:\gradle-home-fugu`）:

| タスク | 結果 |
|---|---|
| `:fugu-companion-client:test` | **131 tests / 0 fail / 0 skip**（うち新規tab 89） |
| `:fugu-companion-client:build` | PASS |
| `:fugu-companion-fabric:test` | **58 tests / 0 fail / 0 skip**（うち新規 10） |
| `:fugu-companion-fabric:build` | PASS |
| `:fugu-core-api:test` | **69 tests / 0 fail / 0 skip**（`TabWireFormat` error/trade、`TradeSessionView`） |
| `:fugu-core-plugin:test` | **182 tests / 0 fail / 1 skip**（skipは既知の環境依存。`TabTradeGuardTest`・status/face関連追加） |
| `:fugu-trade:test` | **15 tests / 0 fail / 0 skip** |

新規単体の範囲: 300ms入力・Altラッチ・Esc/再オープン防止・focus loss・別Screen / 行矩形hit・layoutの非重なり（1280×720・960×540・640×360のGUIサイズ、compact、notice分離）・**640用detail-only（list非表示・back）** / nonce・UUID・名前照合・期限切れ・重複・supersede・close/logout/focus破棄・**error応答** / HIDDENに値なし・UNKNOWN/UNAVAILABLE/NONE表示・Jobs `+0` 抑制・**cashの更新中保持（target別）** / offline detail・privacy mask・検索UUID 36文字・**検索欄のカレット追従**・lookup保持 / 取引validate（offline/self/stale/plugin/permission）・trade nonce 1回/レート・**TradeSessionViewのbusy/settling** / **状態カッコの固定幅・中央x・legacy語・顔なしフォールバック・行解析** / 送金入口 / FGT1以外を消さない。

ビルド成果物（Tempのみ。インストール・stage・jar差し替えは未実施）: `FuguCompanion-0.1.6-S9.jar` 408,206 bytes / SHA256 `8570D18E89DCA1B5D23CB8B48CE3C684B9445F30844CA6C216850D6B4CE11AF3`。ゲーム起動は未実施（実機画面は別担当）。

### 14.1a B-135-A（サーバー入口）へ渡す契約

クライアントは次の形だけを送る（**新しいチャネル・payload versionはなし**）。

```text
/fugu tab detail <uuid|name> <nonce>   -> FGT1|detail|<nonce>|<uuid>|<json>
/fugu tab trade  <uuid>      <nonce>   -> FGT1|trade|<nonce>|<result>|<message>
（解決失敗など）                         -> FGT1|error|<nonce>|<code>|<message>
```

- 応答は `Component.literal(line)` で**実行者だけ**に送り、先頭にrank prefix等を付けない（`FGT1|` が先頭でないとクライアントが消せない）。
- `detail` は既存 `TabAggregationService.detailLine(nonce, TabQuery(viewer,target), DETAIL_KINDS)`。name入力時は `TabDirectory.resolve` で1人に解決し、`AMBIGUOUS/NOT_FOUND/UNAVAILABLE` は `error`。`trade` は UUID/online/self/`FuguTrade` enabled/`fugu.trade.use` を再確認して `Bukkit.dispatchCommand(viewer, "trade " + exactCurrentName)`。
- レート制限 250ms・実行者だけ・公開制御後の値のみは計画どおり。
- クライアントは `FGT1|page|...` を要求しない（一覧はserver TABの再描画で完結）。`page` はB-135-Aで作らなくてよい。

### 14.1b 統合時の残存リスク・必要な調整

- **Jobs全職名は現在のwireに無い。** B-134のdetailは `JOBS_PRIMARY`（代表）と `JOBS_DETAIL`（他件数）だけ。全職名が必要なら B-134 のAPI/wire拡張が必要（B-135では発明しない）。
- **currency scale**: クライアントは `CompanionHudContracts.CURRENCY_SCALE=2` で `¥1,234.56` を組み立てる。Coreの `currencyScale` を変えるなら契約が必要。
- **`§`**: B-134の `sanitizeFieldText` は `§` を残す。クライアントはfail-closedで `§` 入り値を拒否するため、その場合は「詳細を取得できませんでした」になる。B-134側で `§` も無害化するのが望ましい（wire変更なし）。
- **チャット非表示の相手**: `sendSystemMessage` が通常チャットを送らない設定だと detail はTTLで失敗表示（新チャネル無しでは回避不可、B-135-0の既知事項）。
- **mixin**: 26.2の名前付きクライアントjarで `extractRenderState(GuiGraphicsExtractor,int,Scoreboard,Objective)` と `extractPingIcon(GuiGraphicsExtractor,int,int,int,PlayerInfo)` を確認。実機起動は未実施なので、起動時にmixin適用エラーが出ないことは未確認。
- **見た目**: このworktreeに `tab-design/05-tab-mc-style-list.png` / `06-tab-mc-style-detail.png` が見つからなかったため、計画の「バニラTAB半透明＋石グレーGUI」に沿った仮の配置・色・文言。最終的な見た目・文言はデザイン/ユーザー判断。


### 14.2 B-136 送金入口の接続（2026-11-15）

B-136のサーバー側 `/pay`（`PayCommand` / `PayRuntime` / `PayService` / `PayConfirmGui`）が実装・単体PASSしたため、B-135の「送金画面へ進む」を同じ経路へ接続した。**別の送金実装は作っていない。**

確認したサーバー側API:

| 対象 | 確認内容 |
|---|---|
| `PayCommand` | サブコマンドなしの第1引数は `start`。`/pay <target> <amount>` が `PayRuntime.start` を呼ぶ |
| `PayRuntime.start` | 非同期で `PayService.start(sender, target, amountRaw)` → `CREATED/REUSED` のみ `scheduleConfirmation`（60 tick = 3秒）→ `attemptConfirmation` → `AWAITING_CONFIRM` で `PayConfirmGui.open` |
| `PayService.start` | `target` は名前/完全UUID。`TabDirectory.resolve` で索引を再検証（onlineでも索引必須）、self拒否、`PayAmount.parseMinor` で金額をexact検証。**送金はしない** |
| `PayConfirmGui` | 最終確認のチェストGUI。確認クリックは `PayRuntime.confirm` → `PayService.confirm`。クライアントから `/pay confirm` を送る必要はない |
| 通知 | `PayNotificationStore` + join/online通知。UIは関与しない |

クライアント側:

- **feature detect**: `ClientPacketListener.getCommands()` のBrigadierルートに `pay` がある時だけ入口を有効化。古いサーバーでは従来どおり「送金画面へ（未対応）」。新しいチャネル・握手・media v1は不変。
- **入口**: ボタン → 金額入力（数字と `.` のみ、最大10文字）→ Enter/もう一度ボタンで `pay <uuid> <amount>` を `sendCommand`。入力中はAltを離してよい（Escで入力取消）。**intent作成だけ**で、こちらから `confirm` は送らない。送信後にTAB画面を閉じ、サーバーのチャット応答と3秒後の最終確認GUIに任せる。
- **対象**: オンライン/オフラインのどちらでも入口を出す（自分は不可）。口座検索・残高・現金処理はしない。索引に無い/曖昧はサーバーが拒否する。取引（`/trade`）は従来どおりオンラインのみ。
- 単体: `TabPayEntry`（入力の字種/桁/1つの`.`）、`TabOverlayState.payCommand`（`pay <uuid> <amount>` の組み立て、self不可、selection不一致で不可、feature offで不可）、`TabTradeAction.payEntry`（online/offline/self/unavailable）。render安全テストに「画面から `pay confirm` を送らない」「残高HUDを読まない」を追加。

未実施: 実機での金額入力→3秒→GUI→確認、bot `pay-smoke`、B-136全体のCLOSED。**UI側は未実装の実機確認として扱う**（サーバー単体PASSをUIのPASSに読み替えない）。

**計画時の残存リスク（実装後も有効）**:
- 短いコマンド応答はチャット経路。ログ/他clientに見える可能性があるが、**公開制御後の値のみ**で秘密・個人非公開値は含めない。
- Alt+TabはOSが優先する。完全に奪わない。focus lossで閉じる。
- 詳細cache 3秒は古い可能性。HIDDEN/UNKNOWNは出さない。
- ユーザー目視なしではCLOSEDにしない。
- B-136のサーバー側送金は実装済み。B-135の入口は同じ `/pay` を呼ぶが、実機の金額入力→3秒→最終確認GUIは未確認。

## 15. 実装チャットへの依頼文

```text
B-135 TAB INTERACTION を開始してください。計画書は docs/batches/B-135-TAB-INTERACTION.md。

最初にB-135-0だけ:
1. 現在のCompanionで、`/fugu tab` の1行応答を ClientReceiveMessageEvents.ALLOW_GAME で非表示にし、nonceで相関できるかスパイクする。
2. 連投でchatが詰まらないこと、古い応答を捨てられることを確認する。
3. できない場合は停止して報告する。新しいCompanionチャネルは計画外。勝手に足さない。

PASS後:
- B-134の`TabAggregationService`/`TabSnapshot`/`TabCommand`を使い、`/fugu tab page|detail|trade` のサーバー入口をCore `TabCommand` に追加する。
- clientはTabOverlayScreen/State/Input/CommandClientを追加。Alt長押し300ms、hover 300ms、pin、Esc/resize、releaseAll、Altラッチ。
- setScreenAndShow禁止、render I/O禁止、テクスチャ解放、例外catch。
- /trade は既存機能を呼ぶだけ。押下前にUUID/online/plugin/権限を確認し、「相手のGUIも開く」と明示。承認済みに見せない。
- 送金画面へ進むボタンは作るが、B-135は`/pay`を実行しない。実行はB-136のPayServiceのみ。`/pay`独立検証後に接続する。
- 短いコマンド応答は公開制御後の値だけ。秘密・個人非公開値・IP・Discord IDを含めない。新プロトコルは追加しない。
- 単体＋bot 2回連続PASS。ボットはfugubot1〜3のみ。本番・実DB・playerdata・bags・秘密は触らない。
- 結果とevidenceを計画書へ追記。コミットは指示があるまでしない。
```


## 16. 2026-11-15 実クライアント独立検証（未CLOSED）

実Fabric 26.2クライアント（`FuguCompanion-0.1.6-S9.jar` SHA256 `1EC07DF5…`、Core `FA846A5F…`）で、
新規の使い捨てサーバー `127.0.0.1:11450` / 新規ワールド・DB を使って確認した。製品コード・本番・実DB・
`playerdata`・`bags.yml`・実 `.minecraft` の mods/logs は未変更。同じjarで run1 / run2 を連続実行。

| 項目 | 判定 | 根拠 |
|---|---|---|
| バニラserver-side TAB | PASS | Companionなしclientで presence / 戦闘職 / Jobs代表 / 公開現在地を確認 |
| Companionの基本一覧 | **FAIL（既定設定）** | `menuBackgroundBlurriness:5` で `TAB overlay open` 直後に `IllegalStateException`、次tickで閉じる。`0` にすると描画 |
| Alt 300ms | PASS | 150msは開かず、450msで開く |
| hover詳細（OP時） | PASS | 対象UUID 1人分。viewer/targetの値反転なし。cash/XP/Jobs/座標/presenceが対象者の値 |
| 非OPのhover詳細 | **FAIL** | `/fugu tab detail` が `fugu.tab.admin` 必須。通常チャットに権限エラー、詳細なし |
| opt-out | PASS | `CASH_MINOR` / `PRESENCE` / `VOICE` が `HIDDEN`、wireに値なし。UI「非公開」 |
| VC/AFK未定 | PASS | オフライン詳細は `VC未定` / `AFK未定`。VC外・活動中と誤表示しない |
| hover変更・解除・pin | PASS | 対象切替、解除、金色pin、再オープンを確認 |
| resize / 小GUI | 一部PASS | 640×360 / 960×540で落ちないが、パネルが一覧に重なり文が切れる |
| focus loss / Alt解放 | PASS | 閉じてクロスヘアに戻る。キーラッチなし |
| Esc | 未確認 | 物理EscはAlt+EscとしてOSに取られる。合成Escは閉じるがゲームメニューも開く |
| FGT1非表示・通常チャット | PASS | client1の `latest.log` にFGT1 0行、他clientのチャットにも0行。通常チャットは残る |
| 他clientへの漏えい | PASS | fugubot2/fugubot3のチャットに詳細・非公開値なし。履歴も本人分だけ |
| オフライン検索（名前） | コマンドPASS / UI FAIL | 名前で詳細は返るが、Enter確定で画面が閉じ応答を捨てる。Altを押しながらEnterで表示可 |
| オフライン一覧混入 | PASS | offlineのfugubot3は一覧に出ない（2行のみ） |
| 未登録 | FAIL（UI） | `NOT_FOUND` が通常チャット、FGT1|errorなし。UIは「照会中…」のまま |
| UUID検索 | **FAIL** | 検索欄が16文字上限。36文字UUIDは切られる |
| 取引ボタン | **FAIL** | `/fugu tab trade` がサーバーに無く、ヘルプを出すだけ。既存 `/trade` は双方GUIが開く |
| 送金入口（B-136） | PASS | パネル→金額入力→`/pay`→3秒→最終確認GUI。確認/中止とも動作 |
| 2回連続 | run1/run2 PASS（上記の通過項目のみ） | `run1.json` / `run2.json` |

**未達（優先順）**: (1) 既定blurで画面が落ちる（`extractBackground` 二重呼び出し）、
(2) `/fugu tab trade` 不在、(3) detailがadmin限定、(4) 検索確定で画面が閉じる、
(5) 検索16文字上限、(6) パネルと一覧・注意文の重なり、(7) cashの「未定」ちらつき、
(8) NOT_FOUNDがFGT1|errorでない、(9) Esc動線。

証拠: `C:\Users\12100f\AppData\Local\Temp\opencode\b135-b136-live\EVIDENCE-SUMMARY.md`、
`run1.json` / `run2.json`、`shots/`、`evidence/`。**B-135は未CLOSED。**

## 17. 2026-11-15 実機FAILへの対応（第2ラウンド）

`EVIDENCE-SUMMARY.md` と `shots/50-default-open-360.png` / `53-blur0-overlay.png` /
`170-nonop-detail.png` / `60-trade-click.png` / `150-uuid-search-truncated.png`、`evidence/client1-latest.log` を確認して修正した。**製品コードはclientとCoreのB-135経路だけ。B-136の`/pay`実行には触れていない。**

| # | FAIL | 原因 | 修正 |
|---|---|---|---|
| 1 | 既定blurで `IllegalStateException: Can only blur once per frame` | `Screen.extractRenderStateWithTooltipAndSubtitles` が `extractBackground`（blur 1回）を呼んだ後に、`TabOverlayScreen.paint` がもう一度呼んでいた | `paint` から `extractBackground` を削除。blurはフレームワークの1回だけ。設定を`0`にする回避はしない。既定/`0`の両方で描画する |
| 2 | 取引ボタンがヘルプを出すだけ | `TabCommand` に `trade` が無かった | `/fugu tab trade <uuid> <nonce>` を追加。`TabTradeGuard` で nonce形式・1回限り（30秒）・250msレート・self/online/`FuguTrade`/`fugu.trade.use` を確認し、既存の `Bukkit.dispatchCommand(viewer, "trade " + exactName)` を呼ぶ。オフラインは`/trade`を呼ばず拒否。結果は `FGT1|trade|nonce|code|message`。**offer承認済みとは表示しない** |
| 3 | 非OPで詳細が取れない | `detail` / `search` が `fugu.tab.admin` 必須だった | 公開の `detail`（hover・オフライン検索）は `fugu.tab.use`、診断（sources / row / search / rebuild / cash reload / 詳細status）だけ `fugu.tab.admin`。非OPの公開詳細を許可 |
| 4 | オフライン検索の確定で画面が閉じる | Enterで `searchMode=false` にした次のtickでAlt解放CLOSE、さらにhoverがlookupを上書きしていた | lookupのpending/結果表示中は `keepsOpenOnAltRelease` を維持し、hover/clearHoverを無視（別targetへ更新しない）。pendingはTTLまで保持し、拒否はFGT1 errorで返す。Esc・行クリック・新しい検索だけが明示的な解除。Altを離して入力できる |
| 5 | UUID検索が16文字で切れる | `charTyped` の16文字上限 | 上限を64文字（`TabOverlayState.MAX_SEARCH_CHARS`）にし、Ctrl+Vの貼り付けに対応。送信時に切り詰めない（36文字UUIDはそのまま） |
| 6 | 一覧とパネルが重なる／注意文が最終行に重なる | 空きが無い時に右端へclampして一覧の上に置いていた。noticeのY座標が検索行の上を指していた | `TabOverlayLayout` を実際のTAB矩形の右/左/下/上の空きで配置。幅は空きに合わせて縮め、入らなければ下/上へ。足りない画面はcompact（検索行を落とし、4行+注意2行+ボタン）。TAB footer分12pxを予約。notice専用Rect（2行、折返しは最大2行）を追加。`width/height`（GUI単位）だけを使い、`graphics.guiWidth()`とは混ぜない。1280×720 / 960×540 / 640×360 で非重なりを単体で固定 |
| 7 | 所持金が「未定」にちらつく | 詳細cache 3秒 < cash cache 5秒。更新中はサーバーが `UNKNOWN` を返す | クライアントで同一targetの最後の公開cashを12秒保持し、`¥1,234.56（更新中）` と表示。HIDDEN（opt-out）は必ず非公開にし、保持しない。期限後は未定。**DB照会は増やしていない** |
| 8 | NOT_FOUND/AMBIGUOUS/権限拒否が通常チャットでUIが「照会中…」のまま | `TabCommand` が平文を返し、エラー封筒が無かった | `TabWireFormat.encodeError` / `encodeTrade` を追加（既存の5セグメント封筒のまま）。`TabCommand` はnonce付きの失敗を `FGT1|error|nonce|CODE|message` で返す。clientはERRORをdetail/tradeどちらのrequestにも適用し、コード別の次の操作を表示。通常チャット・秘密は出さない |
| 9 | EscがAlt+EscとしてOSに取られ、合成Escでゲームメニューも開く | `keyPressed` から直接 `super` に渡していた | Escを`keyPressed`/`keyReleased`で受け、`closeRequested` を立てて**tickで `setScreen(null)`**（render中ではない）。Altが押されていてもゲームにEscを渡さない。物理Alt+EscがOSに取られた場合は従来どおりfocus lossで閉じる。閉じるボタンも常設 |
| 10 | 既存テスト | — | hover/取引/offline/送金/Alt300msの既存単体を維持。新規にlayout非重なり・error封筒・lookup保持・UUID長・cash保持・trade guardを追加 |
| 11 | デザイン | — | 色・カード・アニメーションは増やしていない。文言は仮のまま |

実装上の補足:

- 注: このworktreeに `TabDetailScreen` というクラスは無く、詳細パネルは `TabOverlayScreen` 内にある。実機検証のjar（`1EC07DF5…`）はこのworktreeのビルドと一致。
- `TabCommand` は `Component.text(line)` で送る（`§`入りprovider値は `TabWireFormat.sanitizeFieldText` が空白化）。`FGT1`行は実行者だけに送り、通常チャットは消さない。
- tradeの`FGT1|trade|...`は`TabResponseInbox`がtrade requestでのみ適用し、ERRORはdetail/trade両方に適用する。
- `/fugu tab trade` の結果コード: `OK` / `OFFLINE` / `SELF` / `PLUGIN_UNAVAILABLE` / `NO_PERMISSION` / `REPLAY` / `RATE_LIMITED` / `BAD_TARGET` / `BAD_NONCE` / `DISPATCH_FAILED` / `ERROR`。
- detail失敗コード: `NOT_FOUND` / `AMBIGUOUS` / `DIRECTORY_UNAVAILABLE` / `NO_PERMISSION` / `RATE_LIMITED` / `BAD_REQUEST`。

テスト（同一環境）: client **114/0/0**、fabric **51/0/0**、core-api **66/0/0**、core-plugin **180/0/1**（skipは既知の環境依存）。`fabric:build` PASS。jar `384,328 bytes` / SHA256 `AA2B47F828433B4E315AE2D374276E4C16101B80D6A98523AD594F3CA0AACEA7`。**実機再検証は未実施。B-135は未CLOSED。**

### 17.1 実機再検証で見る点

1. **既定 `menuBackgroundBlurriness:5`** でAlt長押し→一覧とパネルが出る（落ちない）。`0`でも同じ。
2. 1280×720 / 960×540 / 640×360 で一覧の行テキストがパネルに隠れず、注意文が最終行に重ならない。640×360は一覧→詳細の別表示モード（一覧にはパネルを出さない）。
3. 非OPでhover詳細とオフライン検索が開く。`fugu.tab.admin`なしで診断（`sources`/`row`/`search`）は拒否。
4. オフライン検索でAltを離して入力→Enter→結果が保持される。Escで閉じる。未登録は「索引に無い…（NOT_FOUND）」が即出る。
5. 36文字UUIDを貼り付けて検索でき、切られない。
6. 取引ボタンで両方のGUIが開く。オフライン相手は開かず、理由が出る。同じクリックの連打で2回開かない。
7. cash公開の相手をhoverし続けても「未定」にちらつかず、必要なら「（更新中）」になる。opt-outは「非公開」。
8. Altを押したままEscで画面が閉じ、ゲームメニューが勝手に開かない（OSのAlt+Escが勝った場合はfocus lossで閉じる）。
9. `latest.log` に `FGT1|` が出ず、通常チャットが消えない。


## 18. 2026-11-16 第2ラウンド実クライアント再検証（未CLOSED）

§17修正後の `FuguCompanion-0.1.6-S9.jar`（SHA256 `AA2B47F8…`）と、現在のソースからビルドしたCore
（SHA256 `C5132434…`）で、新規 `127.0.0.1:11550` / 新規ワールド・DB を使って再検証した。
製品コード・本番・実DB・`playerdata`・`bags.yml`・実 `.minecraft` の mods/logs は未変更。

| 確認 | 判定 | 実測 |
|---|---|---|
| 既定 blur 5 | PASS | Alt長押しで一覧＋パネルが出て、`IllegalStateException` 0。`shots-r2/301` / `302` |
| blur 0 | PASS | 同じく表示。`420` / `421` |
| `/fugu tab trade` オンライン | PASS（通常時） | 対象UUID再確認後、双方GUI。`376/377` と `453/454` の2回 |
| 取引連打 | PASS | 二重クリックでも送信1回・GUI1つ。`306` |
| オフライン取引 | PASS | `FGT1|trade|...|OFFLINE|...`、GUIなし |
| 既に別取引中 | **FAIL（表示）** | `OK` を返しUIは「開始しました」と出すが、TradeServiceが拒否してGUIなし |
| 非OP詳細 | PASS | `fugu.tab.use` で詳細。`304`。診断はadmin拒否 `353` |
| offline検索保持 | PASS | Alt解放→Enter→画面維持、pending中hoverで上書きなし。`320`〜`325` |
| 未登録 | PASS | 即時 `NOT_FOUND`、FGT1は通常チャット/ログ0行。`332` |
| UUID 36文字 | PASS（入力） | 切らずに送信、fugubot3詳細。`330/331`。表示は枠を越える |
| 1280×720 | PASS | 非重なり、注意文も最終行を隠さない。`301/303/421` |
| 960×540 | PASS | 非重なり。`340/341` |
| 640×360 | **FAIL** | compactでパネルが一覧に重なり、hover詳細が取れず文字も切れる。`342`〜`345/430/431` |
| cashちらつき | PASS（同一target） | `¥100,000.00（更新中）` を保持。`312`〜`315` |
| cash HIDDEN | PASS | opt-outは「非公開」、保持値も出さない。`441/442` |
| Esc | 一部PASS | 検索結果表示中の物理Escはゲームメニューに抜けず閉じる `327/328`。通常オーバーレイのAlt保持EscはOS/合成のため未確認 |
| 通常TAB / Alt300ms / 送金 / offline通知 / 公開制御 | PASS | TAB `r2run1-tab.png`、150ms不可/450ms可、送金2回（各 operations=1 / postings=2）、次ログイン通知1回、opt-out値なし |

**残る未達**: (1) 640×360のcompact配置、(2) 通常オーバーレイのEsc、
(3) 既に別取引中の `/fugu tab trade` がOK表示、(4) UUID検索欄の横あふれ、
(5) target切替でcash保持がリセットされる点の仕様判断。**B-135は未CLOSED。**

証拠: `C:\Users\12100f\AppData\Local\Temp\opencode\b135-b136-live\EVIDENCE-SUMMARY-R2.md`、
`shots-r2/`、`r2run1.json`、`client1r2/logs/latest.log`、`server-r2-console2.log`。

## 19. 2026-11-16 第2ラウンド残件への対応（未CLOSED）

`EVIDENCE-SUMMARY-R2.md` と `shots-r2/342`〜`345`、`430/431`、`306-trade-double.png`、`330/331`、
`client1r2/logs/latest.log` を確認して修正した。**B-136の送金処理そのものには触れていない。**

| # | 残件 | 原因 | 修正 |
|---|---|---|---|
| 1 | 640×360でパネルが一覧に重なり、hoverがパネルに吸われ、文字が切れる | 小さい画面でも一覧の下にインラインパネルを置いていた。マウス位置がパネル上だとhover判定を止めるため、行の詳細が取れない | **640×360など小さいウィンドウ（<800×450px）では別表示モード**にした。一覧ではhoverは選択だけ（詳細要求なし）、行クリック/Enter/`/`で**一覧を隠した全幅の詳細ビュー**を開く。詳細ビューは幅最大520、notice 2行、折返し/省略、左上「← 一覧」、Backspaceでも戻る。一覧と詳細は同時に描かないので重ならない。1280×720/960×540は従来のインライン配置のまま |
| 2 | 既に別取引中でも `/fugu tab trade` がOK表示 | `dispatchCommand` の戻り値だけでは TradeService の拒否を判定できなかった | `fugu-core-api` に read-only `TradeSessionView` を追加し、FuguTrade が `TradeService` の `byPlayer` を読む実装を Services に登録。開始**前**に self/viewer/target/別取引/SETTLINGを確認し、拒否時はdispatchしない。dispatch後にもう一度確認し、両者のセッションが実際に存在する（RESUME）時だけ `OK`。`VIEWER_BUSY` / `TARGET_BUSY` / `BOTH_BUSY` / `SETTLING` / `NOT_STARTED` / `DISPATCH_FAILED` をUIへ返す。同じpairの再クリックは既存セッションを開くだけで、2セッション作らない |
| 3 | 通常オーバーレイのEsc（Alt保持） | OSのAlt+Escが先に成立する場合と、遅れてEscがゲームに届いてメニューが開く場合が混在 | ゲームにEscが届いた場合は `closeRequested` で**tickから**閉じ、メニューへ渡さない（既存）。focus lossで閉じた直後1秒だけ、遅れて開いた `PauseScreen` を1回閉じるone-shotガードを追加。focus loss時は `INPUT.reset` でAltラッチを解除し、戻っても再オープンしない。**OSのAlt+Esc自体はゲームから防げない**（OSがウィンドウを切り替える）。この制約は仕様とする |
| 4 | UUID検索欄が36文字で枠を越える | 表示が常に先頭からで、カレット位置を無視していた | `TabTextField` を追加し、カレットが見えるように左右へスクロール（`…`付き）。左/右/Home/End、Backspace/Delete、入力、Ctrl+V貼り付けに対応。値は64文字まで保持し、36文字UUIDを切り詰めない |
| 5 | target切替でcash保持がリセット | 保持値が単一target分だけだった | クライアントに**target別の公開cashメモ**（最大32 target、12秒）を持たせた。戻った相手の公開値は「更新中」として残る。HIDDENになったtargetは即削除し、他のtargetの値を流用しない。読み出しは表示中の1人だけで先読みしない |
| 6 | 回帰 | — | blur 5/0、権限、送金、取引開始、offline検索、公開制御、Alt 300msの既存単体を維持。640のlist/detail、取引busy、Esc、検索スクロール、target別cashの単体を追加 |

実装上の補足:

- 小さい画面の判定は**ウィンドウの実px**（`<800` または `<450`）。GUIスケール後の `width/height` と混同しない。640×360はdetail-only、960×540/1280×720はインライン。
- detail-onlyの `Layout` は一覧rectを0にし、`back` を追加。テキストはパネル幅に合わせて省略し、noticeは専用2行領域。
- `TradeSessionView.Status` は `AVAILABLE / RESUME / VIEWER_BUSY / TARGET_BUSY / BOTH_BUSY / SETTLING / UNAVAILABLE`。FuguTradeの精算・hold/capture・税には触れていない。
- EscのOS制約: 物理Alt+EscはWindowsが先に処理する。ゲーム側でできるのは、focus lossで閉じる、ラッチを解除する、戻った後の遅延Escで開いたメニューを1回閉じる、まで。

テスト（同一環境）: client **123/0/0**、fabric **51/0/0**、core-api **69/0/0**、core-plugin **180/0/1**（skipは既知の環境依存）、trade **15/0/0**。`fabric:build` PASS。jar `391,145 bytes` / SHA256 `DD043FF98F4E9BA858259A8B57A1FF2934F599E81D56D1992DA0B069F26FAC82`。**実機再検証は未実施。B-135は未CLOSED。**

### 19.1 実機で必ず再確認する項目
1. **640×360**: Alt長押しで一覧だけが出る。行hoverは選択（詳細は出ない）。行クリックで一覧が消え、全幅の詳細（文字切れなし、注意文が最終行に重ならない）が開く。「← 一覧」/Backspaceで一覧へ戻る。一覧と詳細が同時に見えない。
2. **1280×720 / 960×540**: 従来どおり一覧＋インラインパネル。行・TAB footer・注意文と重ならない。
3. **既に別取引中**: viewerまたはtargetが別取引中/SETTLINGのとき、`/fugu tab trade` は開始せず、UIに理由（VIEWER_BUSY/TARGET_BUSY/SETTLING）が出る。GUIは開かない。同じpairの再クリックは1セッションのまま。
4. **Esc**: 通常オーバーレイでAltを押したままEsc。OSが先に取った場合はfocus lossで閉じ、戻っても再オープンしない。遅れてゲームメニューが開いた場合は1回閉じる。ゲームにEscが届いた場合はメニューへ抜けない。
5. **UUID検索**: 36文字UUIDを貼り付け、左右移動・Home/End・Backspaceで編集しても表示が枠を越えない。送信値は36文字のまま。
6. **cash**: A→B→Aと切り替えて戻るとAの公開値が「更新中」で残る。BにはAの値が出ない。Aをopt-outするとAの値だけ即「非公開」。
7. **回帰**: blur 5/0、非OP詳細、offline検索保持、NOT_FOUND即時、送金、300ms、通常チャット/FGT1非表示。

## 20. 2026-11-17 固定幅状態カッコと顔アイコン（未CLOSED）

ユーザー追加要件（`tab-design/07-tab-fixed-status-brackets.png`）を実装した。前回の640×360別表示・取引busy・Esc・UUID検索スクロール・target別cashは維持している。

### 20.1 表示ルール

- **全行に顔**: Companionの行は `PlayerInfo.getSkin().body()` の実テクスチャを `PlayerFaceExtractor` で描く。画像生成・ファイル保存はしない。skinが無い/読めない/描画例外でもテキスト行は残る（行全体を落とさない）。
- **server-side TAB**: vanillaの顔は `PlayerInfo` のskinをクライアントが描く。online-modeの通常TABでは従来どおり出る。**offline-modeの検証サーバーでは vanilla は onlineMode=false のため顔を描かない**（Companionは既定skinを描く）。TABプラグインにskinを消す設定は無く、`tabprefix`/`tagprefix`も顔を消さない。サーバー設定は変更していない。
- **固定幅状態カッコ**: Companionは `[` + label + `]` を、`font.width` で全状態の最大ラベル幅に合わせた固定inner幅へ配置し、ラベルだけをピクセル幅で中央寄せする。行全体は中央寄せしない。
- **状態語**: `online` / `離席` / `DND` / `offline` / `非表示` / `不明`。既存の `オンライン`/`待機`/`取込中`/`オフライン`/`非公開`/`未定` も読み替える。`UNKNOWN`/`UNSUPPORTED`/`HIDDEN` の生文字は出さない。
- **左端**: 顔→状態カッコ→名前→戦闘職→Jobs略式→公開現在地。顔x・カッコx・名前xは全行同じ。Companionは残りを `name [class] [jobs] [coords]` として解析し、class/jobs/coordsも固定xへ置く（解析できない行はサーバー文字列を順に描くフォールバック）。
- **バニラの顔スロット**: バニラは行セルの左9pxに顔を描き、その右から文字を始める（`javap`で確認）。取得する行矩形は文字開始xなので、online-modeでは9px戻してセル原点にそろえてから描く。これで**バニラの顔とCompanionの顔が二重にならない**。オフラインは取得xがすでにセル原点。ハイライト枠も同じセル矩形を使う。
- **server-side seed**: `tabprefix` は `&8[%fugutab_row_status%&8] `。`row_status` は8セルへ半角スペースで近似し、状態色を付ける。`customtabname` は `%fugutab_row_name_fixed%`（16セル）/`row_class_fixed`（8）/`row_jobs_fixed`（12）/`row_coords`。`tagprefix` は従来の `%fugudiscord_presence%` のまま（nametagの顔有無を変えない）。
- **フォント差**: Companionは実フォント幅で計算する。サーバー側のセル/スペース近似はフォントが変わるとピクセル一致しない。最終フォント・サイズ・行高は未確定。

### 20.2 実装

| 層 | 変更 |
|---|---|
| client | `TabStatusStyle`（state→label/color/固定inner幅/中央x）、`TabFieldText` のpresence語、`TabTextField`（前回） |
| fabric | `TabOverlayScreen.drawCustomRows`（vanilla行を覆って顔＋固定カッコ＋固定列を描く。online-modeは取得xを顔スロット分戻してセル原点で描く）、`TabRowText`（最初のstatus bracketと残りstyled segmentsを分離）、`TabRowColumns`（name/class/jobs/coords解析）、`drawFace`（例外時テキストのみ） |
| Core | `TabFieldText` のpresence語・`fixedStatus`/`padCells`/`statusColor`、`FuguTabExpansion` の `row_status`/`row_name_fixed`/`row_class_fixed`/`row_jobs_fixed` |
| seed | `distribution/configs/tab/groups.yml` の `tabprefix`/`customtabname`。`tagprefix` は不変 |
| tests | 状態全種の固定幅・中央x、legacy語、hidden非公開、`TabRowText`、`TabRowColumns`、seed静的検査 |

### 20.3 テスト

| タスク | 結果 |
|---|---|
| `:fugu-companion-client:test` | **131 / 0 fail / 0 skip** |
| `:fugu-companion-fabric:test` | **58 / 0 fail / 0 skip** |
| `:fugu-companion-fabric:build` | PASS |
| `:fugu-core-api:test` | **69 / 0 fail / 0 skip** |
| `:fugu-core-plugin:test` | **182 / 0 fail / 1 skip**（既知の環境依存） |
| `:fugu-trade:test` | **15 / 0 fail / 0 skip** |
| `test-tab-seed.ps1` | **PASS** |

成果物（Tempのみ・未stage）:
- Companion `408,206 bytes` / SHA256 `8570D18E89DCA1B5D23CB8B48CE3C684B9445F30844CA6C216850D6B4CE11AF3`
- FuguCore `17,456,899 bytes` / SHA256 `C06B21ADE6F2A08EA8A2E51581A6389285B0FA020576CB12FC9D434CBC012A10`
- FuguTrade `73,083 bytes` / SHA256 `A4658662605621CFF082EFFFFBD553FAB538FC9F12133E59FF8FE3ECA69A7C9C`

**実機再検証は未実施。B-135は未CLOSED。** サーバー側のTAB seed適用（`apply-tab-groups.ps1`）は本番・検証のTAB設定を書き換えるため、実機担当が差分確認後に実施する。

### 20.4 実機で見る点（追加）

1. **顔**: 640×360/1280×720/960×540の一覧全行に顔。offline検証サーバーでは既定skin、online-modeでは実skin。skin欠落でも行が消えない。online-modeで**顔が二重にならない**（vanillaの顔スロットを再利用）。hover/選択の枠が顔を含む行全体を囲む。
2. **固定カッコ**: `online`/`離席`/`DND`/`offline`/`非表示`/`不明` で `[` と `]` のXが同じ。ラベルだけが中央。行全体は中央寄せでない。
3. **左端**: 顔・状態・名前・戦闘職・Jobs・座標の左端が全行で揃う（複数列では列ごと）。名前の長さで状態カッコや名前開始がずれない。vanillaの文字が透けて二重に見えない（覆い残しなし）。
4. **server-side TAB**: 通常TAB（Companionなし）で顔（online-mode）、固定幅に近い状態カッコ、名前/class/jobs/coordsの位置を確認。オフライン検証では顔が出ないことを異常扱いしない。
5. **640×360**: 一覧→詳細の別表示、戻る導線、hoverがパネルに吸われないことが維持されている。
6. **回帰**: 取引busy、Esc、UUID検索スクロール、target別cash、blur5/0、非OP詳細、送金。


## 21. 2026-11-17 §20（顔・固定幅カッコ）実機検証（未CLOSED）

`FuguCompanion 8570D18E…` / `FuguCore C06B21AD…` / `FuguTrade A4658662…` で、新規 `127.0.0.1:11750`
（offline-mode、新規ワールド/DB）と新規クライアントプロファイルを使って確認した。製品コード・本番・実DB・
playerdata・bags・実 `.minecraft` の mods/logs は未変更。

| 確認 | 判定 | 実測 |
|---|---|---|
| 通常server-side TAB（offline） | PASS（offline仕様） | `[online]`等の固定幅カッコ、名前/class/Jobs/座標。offlineなのでバニラ顔なし。`shots-r3/500` |
| online-modeの顔・二重顔 | **未確認** | 正規アカウント無しではonline-modeに参加できず未実施。PASSにしない |
| Companion全行の顔 | PASS（既定skin） | 全行左端に顔。offlineでも既定skinを描画。`501` / `501-crop2` |
| 固定幅状態カッコ | PASS | online/非表示/不明で `[` `]` のX一致、ラベル中央、行は中央寄せでない。`530` |
| 左端 alignment | 一部PASS | 顔/カッコ/名前/classは一致。**Jobs/座標列が描画されない**（class右が空白）。`501-crop2` / `551-crop` |
| バニラ文字の二重 | PASS（offline） | 黒で覆われ透けなし。onlineの顔二重は未確認 |
| 640 一覧→詳細 | 一部PASS | Altで一覧のみ、行クリックで全幅詳細、Backspaceで戻る。hoverは吸われない。`516/518/520` |
| 640 詳細の文字 | **FAIL** | ラベルと値が重なり読めない。`518-640-detail4.png` |
| 1280/960 inline | PASS（重なり） | パネルは一覧の下で非重なり。`501` / `551` |
| 取引 busy | PASS | `VIEWER_BUSY` の理由、GUIなし。`543` |
| 通常取引 | PASS | 双方GUI。`540` / `573` |
| 連打 | 一部 | 2コマンド送信（19:34:29の2行）。セッションは1つ |
| TradeSessionView | PASS | Services登録とbusy判定が有効 |
| cash target別 | PASS | A→B→AでAの値が残り、BにAの値なし。`580/581/582` |
| 送金0.50 | PASS | 3秒→GUI→二重クリック1回。DB `dd0e0132…` |
| 2回連続 | **未完了** | 列欠落・640詳細FAILのため2回連続PASSにしない |

**未達**: (1) Companion一覧のJobs/座標列欠落（1280/960/640で再現）、(2) 640詳細の文字重なり、
(3) online-mode実skin/二重顔が未確認、(4) DND/離席/offline状態がライブ未確認、
(5) 取引連打でコマンドが2回送信。**B-135は未CLOSED。**

証拠: `C:\Users\12100f\AppData\Local\Temp\opencode\b135-b136-live\EVIDENCE-SUMMARY-R3.md`、
`shots-r3/`、`evidence-r3/`。

## 21. 2026-11-17 R3のFAILへの修正（未CLOSED）

R3の実機検証（`EVIDENCE-SUMMARY-R3.md`）で残った5点を修正した。CLOSEDにはしない。

### 21.1 Jobs/座標列が出ない（重大）

**原因**: `TabRowColumns.parse` が「フィールド間は半角スペース1つ」を前提にしていた。行の余り（remainder）に
`[` 以外の文字（未パースの `&8`/`§8`、NBSP、全角スペース等）が1つでも挟まると走査が止まり、class だけ描いて
Jobs と座標を空として捨てていた。幅の問題ではなく、値が空として渡っていた（class は classX に描画され、
jobsX/coordsX には何も無かった）。

**修正**:

- `TabRowColumns.parse` を許容走査に変更。`TabFieldText.stripLegacy` で色コードを除去し、NBSP/全角スペースを
  半角へ正規化したうえで、「次の `[` まで読み飛ばす」方式にした。区切り文字の種類に依存しない。
- `Columns.complete()` を追加。class/jobs/coords の3つが揃ったときだけ固定列で描く。揃わない行は
  **余り全部を順に描くフォールバック**に切り替え、値を捨てない。
- 固定列は `MIN_COLUMNS_WIDTH` 未満なら従来どおり逐次描画。固定列になる場合は Jobs と座標にも必ず正の幅を与える
  （狭いときは座標→Jobs→class の順に縮む）。
- 実際の行テキストを1画面につき1行だけ `TAB row shape:` としてログに出す（次回R4で形を推測しないため。
  行テキストのみで、メッセージや秘密は出さない）。

### 21.2 640×360の詳細が重なって読めない（重大）

**原因**: 詳細は「1フィールド=固定9px、値はトリム」だった。長い日本語ラベル・UUID・座標・金額が折り返されず、
さらに notice / 検索 / ボタンが固定位置だったため、行と行、行と下部ブロックが重なった。

**修正**:

- `TabDetailFlow`（新規・純粋整数）を追加。値の実測折返し行数から各行の高さを決め、Y をコンテンツ高から積む。
  狭い幅ではラベルを値の上の別行にする（2カラム化はしない）。
- `TabOverlayLayout.computeDetailFlow` を追加。検索行をタイトル直下（上部）、内容を中段、notice と操作を下段に固定し、
  内容の高さは「入る分だけ」にクランプ。入り切らない分は「他 N 項目」と表示。
- 320×180（640×360・GUIスケール2）では検索行を落とし notice を1行にして内容に余白を回す。
- 値は `font.plainSubstrByWidth` で実フォント幅折返し。日本語・UUID・座標・資産の長い値で単体テスト。

### 21.3 取引ボタン連打で `/fugu tab trade` が2回

**原因**: 2回目のクリックが inbox の250msレート制限を超えると新しい nonce が発行され、サーバーは別リクエストとして
もう一度 `/trade` を dispatch していた（セッションは1つでも送信は2回）。

**修正**:

- クライアント: `TabOverlayState` に in-flight ロック（対象+時刻、5秒）。送信後は応答まで `tradeAttempt` が
  nonce を発行せず、`tradeEnabled` も false にしてボタンを無効化。応答（`applyTradeResult`/`applyError`）・
  close・open で解除。
- サーバー: `TabTradeGuard` に `DISPATCH_WINDOW_MS = 1200ms` を追加。同一 viewer+target の dispatch 直後の
  別 nonce は `IN_FLIGHT` で拒否し、`/trade` を二重に実行しない。nonce 自体の1回限り（REPLAY）は従来どおり。

### 21.4 online-modeの二重顔を正規アカウント無しで保証

**原因**: offline の既定skinでしか確認できていなかった。

**修正**: 幾何の単体テストを追加。`TabRowLayout.cellRect` が捕捉x（文字開始）を顔スロット分（9px）戻してセル原点にし、
`faceX == cellX`、顔幅8px、`bracketX >= faceX+8`、`textX > bracketX` を検証する。online/offline両方で
「顔はセル先頭に1つだけ」置かれることをコード上で保証する。描画呼び出しも1行につき1回であることを
ソース検査で固定（`drawFace(` が2回＝定義+呼び出し1回）。

### 21.5 DND / 離席 / offline の状態カッコ

**修正**: 実際のサーバー文字列（`[DND       ] name [class] [jobs] [coords]` 等）を通し、
`TabRowText.parse` → `TabStatusStyle.fromLabel` → 中央寄せX まで検証する `TabRowBracketTest` を追加。
`DND`/`離席`/`offline`/`非表示`/`不明` に加え、生 `UNKNOWN`/`UNSUPPORTED`/`HIDDEN` を出さないこと、
どの状態でも `[`/`]` のXが固定であることを確認。

### 21.6 テスト

| タスク | 結果 |
|---|---|
| `:fugu-companion-client:test` | **143 / 0 fail / 0 skip** |
| `:fugu-companion-fabric:test` | **67 / 0 fail / 0 skip** |
| `:fugu-companion-fabric:build` | PASS |
| `:fugu-core-api:test` | **69 / 0 fail / 0 skip** |
| `:fugu-core-plugin:test` | **184 / 0 fail / 1 skip**（既知の環境依存） |
| `:fugu-trade:test` | **15 / 0 fail / 0 skip** |
| `test-tab-seed.ps1` | PASS |

成果物（Tempのみ・未stage）:

- Companion `418,068 bytes` / SHA256 `FCC85A772B37BE2FA6B5E7EED4C03BEF4484A798C647E0A8AAEDA0CE5A56696C`
- FuguCore `17,457,149 bytes` / SHA256 `DEADB4CE00095D743FEF88D4197E1E5C6BE6CB33DAAF226EFAC178D8883ABFA3`
- FuguTrade `73,083 bytes` / SHA256 `A4658662605621CFF082EFFFFBD553FAB538FC9F12133E59FF8FE3ECA69A7C9C`

**実機再検証は未実施。B-135は未CLOSED。**

### 21.7 実機で見る点（R4）

1. **一覧の列**: 1280/960/640 の全行で 顔・状態・名前・class・Jobs・座標が出る。class の右が空白にならない。
   ログの `TAB row shape:` を1行採取（まだ欠ける場合の原因特定用）。
2. **640×360 詳細**: ラベルと値が重ならない。長い座標・UUID・金額が折り返され、notice/検索/ボタンと重ならない。
   入り切らない場合は「他 N 項目」。
3. **取引連打**: 素早く2回押しても `/fugu tab trade` は1回だけ（サーバーログで確認）。ボタンは応答まで無効。
4. **顔**: offline は既定skinで1行1顔。online-mode は実機で二重でないこと（コード上は単体で保証済み）。
5. **状態**: DND/離席/offline をDiscordスタブで出し、`[`/`]` のXが同じでラベルだけ中央になること。
6. **回帰**: blur5/0、cash target別、offline検索、UUID 36文字、Esc、取引busy、送金、非OP詳細。


## 22. 2026-11-17 §21修正後の実機検証（未CLOSED）

`FuguCompanion FCC85A77…` / `FuguCore DEADB4CE…` / `FuguTrade A4658662…` で、新規 `127.0.0.1:11850`
（offline-mode、新規ワールド/DB）と新規クライアントを使って確認した。製品コード・本番・実DB・playerdata・
bags・実 `.minecraft` の mods/logs は未変更。

| 確認 | 判定 | 実測 |
|---|---|---|
| 1280/960/640 全行 | **PASS** | 顔・状態・名前・class・Jobs・座標が全行。色コード/NBSP入り行でも欠けない。`shots-r4/600/610/620` |
| 顔/カッコ/名前の左端 | PASS | 全行一致。`600-crop.png` |
| 固定幅状態カッコ | PASS（online/不明/非表示） | `[` `]` のX一致、ラベル中央、行は中央寄せでない |
| 640 一覧→詳細 | PASS | 一覧のみ→全幅詳細、Backspace/「←一覧」で戻る。`620/621/622` |
| 640 詳細の重なり | PASS（標準値） | ラベルと値は別行、notice/検索/ボタンと非重なり。`621-crop`。長文ストレスは未実施 |
| 取引連打 | **PASS** | 二重クリックでも `/fugu tab trade` は1回（20:08:59の1行）。`632` |
| 通常取引 | PASS | 双方GUI。`632` / `643` |
| busy | PASS | `VIEWER_BUSY` の理由、GUIなし。`650` |
| offline検索 | PASS | Alt解放→Enter→画面維持、未定/最終ログイン表示。`660` |
| UUID 36文字 | PASS（送信） | 切らずに送信、詳細が返る。`661/662` |
| cash target別 | PASS | A→B→AでAの値が残り、BにAの値なし。`670/671/672` |
| 非OP詳細 | PASS | `fugu.tab.use` で動作 |
| blur5/0 | PASS | 既定5で表示、0でも表示、render failed 0。`600` / `712` |
| 送金0.50 / offline 0.25 / prefix / 100万 | PASS | `98896efb…` / 次ログイン1回 / `fug`拒否 / `1,000,000.01`拒否・`1,000,000.00` COMMITTED `1688fcfb…` |
| FGT1/通常チャット | PASS | FGT1 0行、通常チャット残る |
| online-mode実skin/二重顔 | **未確認** | 正規アカウント制約で未実施。PASSにしない |
| DND/離席/offline状態 | **未確認** | ライブは online/不明/非表示のみ |
| 2回連続 | 一部 | 取引2回・送金2回はPASS。公開制御の2回目と長文640は未実施 |

**残件**: (1) online-mode実skin/二重顔、(2) DND/離席/offlineのライブ確認、
(3) 640長文（日本語/UUID/金額）の折返し、(4) opt-outの2回目。**B-135は未CLOSED。**

証拠: `C:\Users\12100f\AppData\Local\Temp\opencode\b135-b136-live\EVIDENCE-SUMMARY-R4.md`、
`shots-r4/`、`evidence-r4/`。


### 22.1 追試: 状態カッコと640長文（2026-11-17）

`/discordstub` でpresenceを切り替えて確認した。

- **PASS**: `online` / `DND` / `離席` / `offline` / `不明` の5状態で `[` `]` のXが同じ、
  ラベルだけ中央、行全体は中央寄せでない。顔/カッコ/名前/classの左端も一致。
  生の `UNKNOWN`/`UNSUPPORTED`/`HIDDEN` は出ない。画像 `720/721/722`、不明は `600-crop`。
- **FAIL（640の長い公開値）**: `fugubot2` を `x/z=29999900` へ移動しJobs3職にすると、
  640一覧の座標が画面右端で切れる（`730-640-long-list.png`）。さらに640一覧の2行目を
  クリックしても1行目（viewer自身）の詳細が開く（`731`〜`736`、server logのdetail UUIDが
  `cb6b4337…`）。行ヒット矩形が重なっている可能性。このため長い座標/Jobs/UUID/金額を
  640詳細で同時表示する確認は未完了。
- 標準値の640詳細は非重なり（`621`）。online-mode実skinは引き続き未確認。

証拠: `EVIDENCE-SUMMARY-R4-ADDENDUM.md`。

## 22. 2026-11-17 R4追試のFAILへの修正（未CLOSED）

R4追試（`EVIDENCE-SUMMARY-R4-ADDENDUM.md`、`730`〜`736`）の2点を修正した。

### 22.1 640×360で長い座標が右端で切れる

**原因**:

- 列幅が固定の割合（name 30% / class 16% / jobs 20% / 残り）で、座標が最も長くなっても約20%しか
  もらえなかった。`world 29999900 -60 29999900` は入らず、右端で切れた。
- `trim` の省略幅が `幅 - 4` で計算されていたが `…` は6px幅。`]` がセル右端の外へ2pxはみ出していた。
- `maxX` を画面幅で clamp していなかったため、セルが画面より広い場合に画面外へ描き得た。

**修正**:

- `TabRowLayout.columns(textX, maxX, nameWant, classWant, jobsWant, coordsWant)` を追加。各列の
  **実測したい幅**を渡し、足りないときは「最小幅＋必要量に比例して配分」する。最も長い座標が
  最大の伸びを受け取り、合計は必ずセル内に収まる。`TabOverlayScreen` はフォント実測で want を作る。
- `trim` は `…` の実幅を予算に含める。`[` + 値 + `…` + `]` が列幅を超えない。
- `maxX = min(cellRight, width) - 2` で画面外へ描かない。
- 座標が入り切らないときは `TabRowLayout.compactCoordinates` が **world名だけ** を落として
  `29999900 -60 29999900` を優先する（数値を残す）。それでも入らなければ `…`。
- 狭すぎて固定列が組めない場合は従来どおり余り全体を順に描く（値を捨てない）。

### 22.2 640の2行目をクリックすると1行目の詳細が開く

**原因（証拠からの切り分け）**:

- 行選択は index ではなく、その時点の行矩形とクリック座標の当たり判定で UUID を取っていた
  （`rows.get(0)` のような固定indexは無い）。
- ただし行の帯は9pxで、当たり判定に**端の余裕が無く**、重なった矩形は**リスト順の先勝ち**だった。
- さらに R4 の `734` では、クリック時点の**ゲーム側のハイライト自体が1行目**にあった。つまり
  イベント座標も1行目を指しており、当たり判定は座標に忠実だった。座標がずれた/1px外れた場合に
  「見えているハイライトの行」と食い違う余地があった。
- 加えて、詳細から `Backspace` で戻っても pin が残り、**hover が凍結**してハイライトが前の行に
  残ることがあった（その状態で外れた座標をクリックすると古い行に落ち得る）。

**修正**:

- `TabOverlayLayout.hit` を「最近傍の帯」方式に変更。完全一致は**帯の中心が近い行**を選び（重なり・
  重複キャプチャでもリスト順で1行目に固定されない）、上下1〜2pxの端は同じ行として扱う。
- `TabOverlayScreen.rowUnderCursor` を追加。座標で当たらなくても、**そのとき画面でハイライトされて
  いる行**（`hoverId`）が同じ帯にあればその UUID を選ぶ。「クリックした見た目の行＝選ぶ行」を保証。
- `backToList` で `unpin` し、一覧に戻ったら hover がカーソルに追従するようにした。
- クリックごとに1行 `TAB click: x=… y=… row=<uuid8>@y…/h… gui=…x…` を出す。次回は座標系の
  ずれ（GUIスケール/ウィンドウ座標）を推測せずに確認できる。

### 22.3 テスト

| タスク | 結果 |
|---|---|
| `:fugu-companion-client:test` | **150 / 0 fail / 0 skip** |
| `:fugu-companion-fabric:test` | **67 / 0 fail / 0 skip** |
| `:fugu-companion-fabric:build` | PASS |
| `:fugu-core-api:test` | **69 / 0 fail / 0 skip** |
| `:fugu-core-plugin:test` | **184 / 0 fail / 1 skip**（既知の環境依存） |
| `:fugu-trade:test` | **15 / 0 fail / 0 skip** |
| `test-tab-seed.ps1` | PASS |

追加した単体:

- 長い名前/class/Jobs/座標（x/z=29,999,900）で、座標列が最大幅を取り、全列が重ならずセル内に収まる。
- 任意のセル幅で列が負にならず、合計が `available` と一致し、右端を越えない。
- `compactCoordinates` が入るときは world を残し、入らないときだけ world を落とす。
- 2行（y=20/29）で y=29/33/37 は2行目、y=28 は1行目、下端+1〜2px は2行目、+5px は行なし。
- 重なった矩形はリスト順ではなく中心距離で決まる。X範囲外は行クリックにしない。
- 640×360（GUI 320×180 と 640×360）で UUID・座標・金額・長い日本語を同時に出しても、
  行が重なず、内容が notice/検索/ボタンに重ならない。

成果物（Tempのみ・未stage）:

- Companion `422,937 bytes` / SHA256 `CAA6DD4785A2B2040573F7C7BF77C4A504ED72287CC45854703C53B6E534DDAF`
- FuguCore `17,457,149 bytes` / SHA256 `DEADB4CE00095D743FEF88D4197E1E5C6BE6CB33DAAF226EFAC178D8883ABFA3`（変更なし）
- FuguTrade `73,083 bytes` / SHA256 `A4658662605621CFF082EFFFFBD553FAB538FC9F12133E59FF8FE3ECA69A7C9C`（変更なし）

**実機再検証は未実施。B-135は未CLOSED。**

### 22.4 実機で見る点（R5）

1. **640 長い座標**: `x/z=29999900` の行で、右端が `…]` で閉じ、画面外へ出ない。`TAB row shape:` と
   併せて、座標が `[29999900 -60 29999900]` に短縮される（world名だけ落ちる）ことを確認。
2. **行クリック**: 2行目・3行目をクリックして、その行の名前が詳細タイトルに出る。`TAB click:` の
   `row=` がクリックした行のUUID先頭8桁と一致する。`gui=` のサイズも記録する。
3. **往復**: 2行目→詳細→Backspace→3行目→詳細、を繰り返しても毎回その行が開く。戻った直後の
   ハイライトがカーソルに追従する。
4. **640 長文詳細**: UUID・座標・金額・長い日本語でもラベルと値が重ならず、検索/notice/ボタンと
   重ならない。
5. **回帰**: 固定カッコ・全行顔・Jobs/座標、640の一覧/詳細分離、1280/960 inline、取引連打、送金、
   offline検索、cash target別、blur5/0、Esc。


## 23. 2026-11-17 R5: 狭い画面の長文・行ヒット（未CLOSED）

Companion `CAA6DD47…` / Core `DEADB4CE…` / FuguTrade `A4658662…`、新規 `127.0.0.1:11950` / 新規ワールド・DB。
製品コード・本番・実DB・playerdata・bags・実 `.minecraft` の mods/logs は未変更。

| 確認 | 判定 | 実測 |
|---|---|---|
| 640 長い座標 | **PASS** | `x/z=29999900`、Jobs3職で `[world 29999900 -60 29999900]` が画面内に収まり `]` で閉じる。`shots-r5/800` |
| 640 行ヒット | **FAIL** | 2行目（見た目 y≈38）クリックで3行目 `fugubot3` が開く。3行目 y=54 は `row=none`。`TAB click: y=30 row=027d@y29/h9` / `y=38 row=9f4b@y38/h9`。矩形が描画行より約9px上。`801/802/803` |
| 640 長文詳細 | PASS（取得範囲） | `fugubot2` の座標 `world 29999900 -60 29999900`、Jobs `M Lv1 +2`。ラベル/値/notice/ボタン非重なり。`803` |
| 1280/960・DND/離席/offline/不明・取引/送金 | 既存PASSを維持（jar差分は640） | `600/610/720/721/722/632/643/650/688/690/700/702` |
| online-mode実skin | **未確認** | 正規アカウント制約で未実施 |
| 2回連続 | 未実施 | 今回のjarでは640ヒットFAILのため |

**原因候補**: `toCellRects` が x だけ補正し、`TabRowRect` の y がテキスト行基準のまま。hoverも同じ矩形を使うため
戻った直後の追従も同じずれの影響を受ける。**B-135は未CLOSED。**

証拠: `EVIDENCE-SUMMARY-R5.md`、`shots-r5/`。

## 23. 2026-11-17 R5の行Y座標（未CLOSED）

R5（`EVIDENCE-SUMMARY-R5.md`、`800`〜`803`）の「640の行ヒットが9px上」を、コード・ログ・画像で再確認した。

### 23.1 実測の再確認

- `800-640-long-list.png` の実際の行帯は **y=20..28 / 29..37 / 38..46**（9pxピッチ、顔も 20/29/38 から8px）。
- R5の `TAB click:` は `y=30 → 027d603b@y29`、`y=38 → 9f4b269b@y38`、`y=54 → none`。
- `803-640-row-y30.png` のタイトルは **fugubot2**。`027d603b` は2行目、`9f4b269b` は3行目。
- つまり **y=30 は2行目、y=38 は3行目の先頭ピクセル**で、矩形と描画は一致していた。R5で
  「見た目2行目 y≈38」とされていた位置は、実際には3行目の帯の先頭だった。

### 23.2 それでも残っていた構造上の弱点と対応

矩形の高さが **キャプチャ値の9固定**で、描画ピッチと独立だったため、将来バージョンで行ピッチが
変わると「描画行」と「クリック帯」がずれ得る構造だった。Yの推測補正（+9等）はせず、**帯を実測
ピッチから作り、描画・hover・枠・クリックで同一の帯だけを使う**ようにした。

- `TabRowLayout.normalizeBands(rows)`: 同一列の次の行までの距離をその行の高さにし（最終行は
  `DEFAULT_ROW_PITCH=9`）、x/y はキャプチャのまま。並び順も y で安定化。
- `TabOverlayScreen` はこの帯だけを `rows` に入れ、覆い・顔・文字・hover・枠・クリックの全てで使う。
- 文字は `TAB_TEXT_OFFSET_Y = 1`（`TabRowLayout.TEXT_OFFSET_Y`）で帯の1px下。描画とログで同じ定数。
- 画面を開いたとき1回 `TAB rows: n=3 y/h=20/9,29/9,38/9 textTop=+1 gui=640x360` を出し、
  クリック時は `TAB click: x=320 y=38 row=9f4b269b@y38/h9 textY=39 gui=640x360` のように
  **帯と描画テキストYの両方**を出す。次回は画像を見ずに一致を確認できる。

### 23.3 単体

- 帯 29/38/47（9pxピッチ）で y=29/38/47 がそれぞれ1/2/3行目のUUIDを返す。
- ピッチ10の帯では高さが10になり、行間のピクセルも下の行ではなくその行に属する。
- 各行のテキスト先頭（y+1）と最終文字行（y+8）が同じ行の帯に入る。
- 640/960/1280のどのGUIサイズでも、同じ帯なら同じ行が返る（画面サイズに依存しない）。
- hover→クリックで同じ行が選ばれ、戻った後は次のhoverに追従する（`TabOverlayState`）。

### 23.4 テスト

| タスク | 結果 |
|---|---|
| `:fugu-companion-client:test` | **155 / 0 fail / 0 skip** |
| `:fugu-companion-fabric:test` | **67 / 0 fail / 0 skip** |
| `:fugu-companion-fabric:build` | PASS |
| `:fugu-core-api:test` | **69 / 0 fail / 0 skip** |
| `:fugu-core-plugin:test` | **184 / 0 fail / 1 skip**（既知の環境依存） |
| `:fugu-trade:test` | **15 / 0 fail / 0 skip** |
| `test-tab-seed.ps1` | PASS |

成果物（Tempのみ・未stage）:

- Companion `424,398 bytes` / SHA256 `81311B328D5516739803CEEB6541B3644675B8EF75EFC3EE035BC2B8AFD388FE`
- FuguCore `17,457,149 bytes` / SHA256 `DEADB4CE00095D743FEF88D4197E1E5C6BE6CB33DAAF226EFAC178D8883ABFA3`（変更なし）
- FuguTrade `73,083 bytes` / SHA256 `A4658662605621CFF082EFFFFBD553FAB538FC9F12133E59FF8FE3ECA69A7C9C`（変更なし）

**B-135は未CLOSED。**

### 23.5 R6で確認する行座標

1. 640×360で一覧を開き、`TAB rows: n=3 y/h=...` の y が **画像の行帯の上端**と一致すること
   （R5の画像では 20/29/38）。
2. `TAB click: ... textY=...` の `textY` がクリックした行の**文字の上端**であること。
3. 各帯の**上端ピクセル**（例: 2行目なら y=29）と**最終文字行**（y=37）をクリックして、同じ行の
   UUIDが返ること。3行目なら 38/46。
4. 2行目→詳細→Backspace→3行目→詳細を繰り返し、毎回その行が開くこと。


## 24. 2026-11-17 R6: 行帯統一の実機検証（未CLOSED）

Companion `81311B32…`、新規 `127.0.0.1:12050` / 新規ワールド・DB。製品コード・本番・実DB・playerdata・
bags・実 `.minecraft` の mods/logs は未変更。

| 確認 | 判定 | 実測 |
|---|---|---|
| TAB行帯 | **PASS** | `TAB rows: y/h=20/9,29/9,38/9 textTop=+1 gui=640x360`。画像の行上端と一致。`900` |
| 行クリック上端/下端 | **PASS** | y=29/37 → fugubot2、y=38/46 → fugubot3。`textY=30/39`。`901/902/903/904` |
| 詳細→Backspace→別行 | PASS | 2行目→3行目でタイトルが正しく変わる。前の相手のcashなし |
| 640長文 | PASS | `world 29999900 -60 29999900` が `]` で閉じ、Jobs `M Lv1 +3`、詳細も非重なり。`900/901` |
| 1280/960 | 今回未再撮影 | 前面ウィンドウ取得失敗。前ラウンド `600/610` のPASSを維持（今回jarで未確認） |
| 取引連打 | PASS（今回） | `/fugu tab trade` 1回（21:08:48）。`920` |
| 送金 | **未実施（今回）** | チャットハーネスが `<-/HERE>` を送りintent 0。PASSにしない。R4の同一Core/Trade PASSを参照 |
| online-mode実skin | **未確認** | 正規アカウント制約 |
| 2回連続 | 未実施 | 今回jarでの送金・公開制御の2回連続が未了 |

**行ヒット修正は受入可。B-135全体は、1280/960の再撮影、送金/公開制御の2回連続、online-mode目視が
未了のため受入提案は保留。B-135は未CLOSED。**

証拠: `EVIDENCE-SUMMARY-R6.md`、`shots-r6/`。


## 25. 2026-11-17 R7: 主要シナリオ2回連続（未CLOSED）

Companion `81311B32…`、新規 `127.0.0.1:12150` / 新規ワールド・DB。前面化は `HWND_TOPMOST` で撮影。
製品コード・本番・実DB・playerdata・bags・実 `.minecraft` の mods/logs は未変更。

| 確認 | 判定 | 実測 |
|---|---|---|
| 1280×720 | **PASS** | 全行に顔・状態・名前・class・Jobs `M Lv1 +2`・長い座標。パネル非重なり。`shots-r7/1000` |
| 960×540 | **PASS** | 同列・同顔・同座標。`1001` |
| 640行ヒット | PASS | y/h=20/9,29/9,38/9 textTop+1。上端/下端でfugubot2/fugubot3。`shots-r6/900`〜`904` |
| 送金2回 | **PASS** | 0.50 `5f0c13e9…`、0.25 `8fbf63aa…`。各operations 1 / postings 2。`1014`〜`1017` |
| 公開 opt-out | PASS | CASH/PRESENCE/VOICE/XPがHIDDEN、値なし |
| 公開 opt-in | **FAIL** | PRESENCE/VOICE/XPは戻るが、`CASH_MINOR` が全targetで `UNKNOWN` のまま。`cash reload` 後も同じ。DB残高は存在、設定は public |
| 取引連打 | PASS（R6） | `/fugu tab trade` 1回。`shots-r6/920` |
| online-mode実skin | 未確認 | 正規アカウント制約 |
| 2回連続 | 一部 | 送金は2回PASS。公開制御はcash FAILで未達 |

**原因候補**: TabCashCacheの背景readが値も失敗も返さず、`UNKNOWN` のまま固定。client1自身のdetailでも同じため
target固有ではない。**B-135は未CLOSED。**

証拠: `EVIDENCE-SUMMARY-R7.md`、`shots-r7/`。

## 24. 2026-11-17 R7: opt-in後にcashがUNKNOWNのまま（未CLOSED）

R7で `PRESENCE/VOICE/LIFETIME_XP` はopt-inで戻るのに、**`CASH_MINOR` だけ全targetでUNKNOWNのまま**、
`/fugu tab cash reload` 後も同じだった。原因は製品側のキャッシュ状態にあった。

### 24.1 原因

- `TabCashCache` の「読み込み中」エントリに**期限が無かった**。バックグラウンド読み込みが
  何らかの理由で完了報告を返さない（タスク消失・スレッド停止・`Error` 等）と、そのプレイヤーは
  **永久に loading のまま**になり、以後の `get` はすべて空（=UNKNOWN）を返す。
- cash の読み込みは**共通の ForkJoinPool**（`CompletableFuture.runAsync`）で実行していたため、
  他の非同期処理がプールを塞ぐとTABの読み込みだけが実行されないことがあった。
- `fetch` は `RuntimeException` しか捕まえていなかった。`Error` が起きると loading が解除されない。
- opt-in/opt-out は設定を変えるだけで**キャッシュを無効化していなかった**。また
  `/fugu tab cash reload` は設定を読み直すだけでキャッシュを消さなかったため、古い/詰まった
  状態が残った。
- 取得失敗（DBタイムアウト等）と「まだ読んでいない」を区別せず、どちらもUNKNOWNだった。

R7の画像でも `座標 world 29999901 -60 29999901` は出ており、snapshot の online 判定・
`tab-preferences.yml`（`cash-visible: true`）・DB残高（100,000.75）はいずれも正常だった。
つまり **TABのcashキャッシュだけが値を返せていなかった**。

### 24.2 対応

- `TabCashCache`: loading に開始時刻を持たせ、`LOADING_TIMEOUT_MS=8s` を超えたら失敗として
  破棄し、再要求する。`fetch` は `Throwable` を捕まえて必ず loading を解除する。
- 読み取り結果を `VALUE / PENDING / FAILED` の3状態にした。
  `TabCashSource` は PENDING→UNKNOWN（未読み込み）、FAILED→UNAVAILABLE（取得不能）を返す。
  **値が無いときに0を捏造しない**。実際の残高0はVISIBLE 0。
- `TabCoreServices`: cash専用の**単一デーモンスレッド**（`fugu-tab-cash`）を使い、共通プールの
  影響を受けないようにした。`stop()` で shutdown。
- `TabCommand` の `/fugu tab cash on|off` は切り替え時に**そのプレイヤーのキャッシュを無効化**。
  `/fugu tab cash reload` は**全キャッシュをclear**して次の詳細でDBから読み直す。
- `/fugu tab status` に `cashCache(size=… pending=… failed=… requests=… fetches=… failures=… expired=…)`
  を追加（金額は出さない）。

### 24.3 テスト

| タスク | 結果 |
|---|---|
| `:fugu-companion-client:test` | **155 / 0 fail / 0 skip** |
| `:fugu-companion-fabric:test` | **67 / 0 fail / 0 skip** |
| `:fugu-companion-fabric:build` | PASS |
| `:fugu-core-api:test` | **69 / 0 fail / 0 skip** |
| `:fugu-core-plugin:test` | **198 / 0 fail / 1 skip**（既知の環境依存） |
| `:fugu-trade:test` | **15 / 0 fail / 0 skip** |

追加:

- `TabCashCacheTest`: PENDINGとFAILEDの区別、TTL、**読み込み消失からの8秒後の回復**、`Error` でも
  loading解除、executor拒否、invalidate/clear、診断文字列。
- `TabCashSourceTest`: `public→hidden→public`、**targetごとの値**（他targetへ漏れない）、
  残高0はVISIBLE 0、失敗はUNAVAILABLE、opt-in時のinvalidateで再取得。
- `TabCashPrivacyIntegrationTest`: **実 `CurrencyCore`（in-memory DB）＋実スレッド**で
  公開→非公開→公開、commit後の再取得。DB残高がそのまま戻ることを確認。

成果物（Tempのみ・未stage）:

- FuguCore `17,461,270 bytes` / SHA256 `F30DD40D36C7C7DE9ECE413A0EC1AFE047D6217BC3168A898DBAE6402EC9ABB6`
- Companion `424,398 bytes` / SHA256 `81311B328D5516739803CEEB6541B3644675B8EF75EFC3EE035BC2B8AFD388FE`（変更なし）
- FuguTrade `73,083 bytes` / SHA256 `A4658662605621CFF082EFFFFBD553FAB538FC9F12133E59FF8FE3ECA69A7C9C`（変更なし）

**B-135は未CLOSED。**

### 24.4 実機で確認する項目（R8）

1. `/fugu tab cash off` → 詳細の所持金が `非公開`、wireに値なし。
2. `/fugu tab cash on` → 次の詳細（最長3秒後）で **DBの残高** が出る。`/fugu tab status` の
   `cashCache(... failures=…)` が増え続けない。
3. `/fugu tab cash reload` 後も同じ。再起動なしで戻ること。
4. 別targetを開いても、前のtargetの金額が出ない。
5. 残高0のプレイヤーは `¥0.00`（未定ではない）。
6. 送金/取引のcommit後、次の詳細で新しい残高になる。


## 26. 2026-11-17 R8: cash opt-in修正後の最終検証（未CLOSED）

Core `F30DD40D…` / Companion `81311B32…` / FuguTrade `A4658662…`、新規 `127.0.0.1:12250` / 新規ワールド・DB。
製品コード・本番・実DB・playerdata・bags・実 `.minecraft` の mods/logs は未変更。

| 確認 | 判定 | 実測 |
|---|---|---|
| cash off | PASS | `CASH_MINOR=HIDDEN`、値なし |
| cash on | **FAIL** | 直後・次・reload後も `CASH_MINOR=UNKNOWN`。client1自身も同じ |
| cashCache診断 | 参考 | `size=1 pending=0 failed=0 requests=5 fetches=5 failures=0 expired=0`。fetchは増えるがVISIBLEにならない |
| presence/XP off→on | PASS | PRESENCE/VOICE/XPはHIDDEN→ONLINE/NOT_IN_VOICE/1234へ復帰 |
| 1280/960表示 | PASS | 全行の顔/状態/名前/class/Jobs/長い座標、パネル非重なり。`shots-r8/1100/1101` |
| 送金2回 | **PASS** | 0.50 `ada31e99…`、0.25 `9edc6c75…`、各operations 1 / postings 2 |
| online-mode | 未確認 | 正規アカウント制約 |
| 2回連続 | 未達 | cash FAIL |

**原因候補**: cashCacheのfetchが成功扱いのまま値を返さず、`TabCashSource` がUNKNOWNを返している。
`failed`/`expired` が増えないため、失敗ではなく「空の成功」として扱われている可能性。
**B-135は未CLOSED。** 証拠: `EVIDENCE-SUMMARY-R8.md`。

## 25. 2026-11-17 R8: cash opt-inが復帰しない（実機で原因確定・未CLOSED）

前回の修正（無期限loadingの解消・専用スレッド・opt-in時invalidate）を入れても、R8では
`CASH_MINOR=UNKNOWN` のままだった。単体では再現せず、**新規Tempサーバー＋fresh DB＋mineflayer bot**で
実際のFGT1を採取して切り分けた。

### 25.1 実機で観測した事実

`/fugu tab status` は `cashCache(size=1 pending=0 failed=0 requests=5 fetches=5 failures=0 expired=0)`。
fetchは成功しているのに詳細はUNKNOWN。probe（ID/state/時刻のみ、金額なし）を入れて同一手順を再現すると:

```text
21:55:17 probe PENDING  fetchedAt=0
21:55:17 fetch present=true at=...117232
21:55:20 probe VALUE    fetchedAt=...117232   <- 値あり
21:55:32 probe PENDING  fetchedAt=0           <- TTL(5s)切れの読み取りで値が消える
21:55:32 fetch present=true at=...132274
21:55:35 probe VALUE
21:55:39 probe PENDING  fetchedAt=0           <- また消える
```

**原因**: `TabCashCache.read` がTTL切れのとき、**取得済みの値を捨てて `PENDING` を返していた**。
クライアントの詳細は約3秒ごとに再取得し、TTLは5秒なので、読み取りのたびに「期限切れ→値破棄→
バックグラウンド再取得」となり、**その回の詳細だけUNKNOWN**になっていた。R8の観測タイミングが
すべて期限切れの瞬間に当たっていたため「常にUNKNOWN」に見えていた。
`fetches` が増え続けるのに `failures=0` だったのは、読み取りが成功しているのに値を見せていなかったため。

### 25.2 修正（stale-while-revalidate）

- `TabCashCache` のエントリは、再読み込み中・失敗後も**最後に取得した金額と時刻を保持**する。
- `read` は値があれば常に `VALUE` を返し、期限切れなら**バックグラウンドで更新**するだけにした。
  `PENDING` は「まだ一度も値がない」、`FAILED` は「値がないまま取得失敗」に限定。
- commit通知は `invalidate` ではなく **`refresh`**（値を保持したまま強制再取得）。送金直後の詳細が
  UNKNOWNに落ちず、新しい残高に切り替わる。
- opt-in時は `invalidate` + `request`（先読み）で、**直後の詳細から**残高が出る。
- `/fugu tab cash reload` はキャッシュを消さず、オンライン全員に `request`（値は保持）。
- 一時probeは `FINE`（既定では出ない）。`/fugu tab status` は
  `cashCache(size=… withValue=… pending=… failed=… requests=… fetches=… failures=… expired=…)`。

### 25.3 実機での証明（新規Tempサーバー `127.0.0.1:12350`、fresh DB、Core `34EC78D9…`）

ボットが `/fugu tab detail` を実行し、FGT1をそのまま採取（金額は検証用のseed値）:

| 手順 | CASH_MINOR |
|---|---|
| 起動後 最初の詳細 | UNKNOWN（未読み込み） |
| 次の詳細 | **VISIBLE 10000025** |
| `cash off` | **HIDDEN**（値なし） |
| `cash on` 直後の詳細 | **VISIBLE 10000025** |
| `cash reload` 直後 | **VISIBLE 10000025** |
| 送金0.25 commit 後の相手 | **VISIBLE 10000050** |
| 送金0.25 commit 後の自分 | **VISIBLE 9999950** |
| 別target | **VISIBLE 10000000**（混線なし） |

`cashCache(size=3 withValue=3 pending=0 failed=0 …)`。2回目の off/on でも HIDDEN→VISIBLE を確認。

### 25.4 テスト

| タスク | 結果 |
|---|---|
| `:fugu-companion-client:test` | **155 / 0 fail / 0 skip** |
| `:fugu-companion-fabric:test` | **67 / 0 fail / 0 skip** |
| `:fugu-companion-fabric:build` | PASS |
| `:fugu-core-api:test` | **69 / 0 fail / 0 skip** |
| `:fugu-core-plugin:test` | **201 / 0 fail / 1 skip**（既知の環境依存） |
| `:fugu-trade:test` | **15 / 0 fail / 0 skip** |

主な追加単体:
- `theAmountNeverDisappearsBetweenRefreshes`: 3秒間隔で12回読んでも常にVISIBLE（R8の再現）。
- `aCommitRefreshKeepsTheOldAmountUntilTheNewOneArrives`: commit中も旧値を保持し、完了後に新値。
- `refreshForcesEvenWhenTheValueIsStillFresh`、`staleCachedValueIsStillShownWhileItRefreshes`。
- 実 `CurrencyCore`＋実スレッドの `TabCashPrivacyIntegrationTest`（公開→非公開→公開、reload、commit）。

成果物（Tempのみ・未stage）:

- FuguCore `17,463,134 bytes` / SHA256 `34EC78D9274D0360B2244B335CB00B88B3E4EE7ED8F973510E9A1BB7989FFD37`
- Companion `424,398 bytes` / SHA256 `81311B328D5516739803CEEB6541B3644675B8EF75EFC3EE035BC2B8AFD388FE`（変更なし）
- FuguTrade `73,083 bytes` / SHA256 `A4658662605621CFF082EFFFFBD553FAB538FC9F12133E59FF8FE3ECA69A7C9C`（変更なし）

**B-135は未CLOSED。実機2回連続は別担当で最終確認。**

### 25.5 未確認・残

- 実クライアント（Companion）での見た目は、上記FGT1がVISIBLEであることから表示されるはずだが、
  R9でUIの実画面確認は未実施（今回の実機確認はヘッドレスbotのwire）。
- 起動直後の最初の1回だけは「未読み込み」で未定（設計どおり）。気になる場合はjoin時に先読みする拡張が可能。
- online-mode実skin・送金/取引/offline検索等の今回jar再実行は別担当。


## 27. 2026-11-17 R9: cash opt-in修正後の最終検証（未CLOSED）

Core `34EC78D9…` / Companion `81311B32…` / FuguTrade `A4658662…`、新規 `127.0.0.1:12350` / 新規ワールド・DB。
製品コード・本番・実DB・playerdata・bags・実 `.minecraft` の mods/logs は未変更。

| 確認 | 判定 | 実測 |
|---|---|---|
| cash OFF | PASS | UI「非公開」、wire HIDDEN 値なし。`shots-r9/1201` |
| cash ON | **PASS** | 直後の詳細で `VISIBLE n=10000000`、UI `¥100,000.00`。`1202` |
| TTL後 | PASS | 7秒待ってもUNKNOWNにならず `¥100,000.00`。`1203` |
| cash reload | PASS | reload後も値が戻る |
| 残高0 | PASS | 初回は未取得「未定」、取得後 `¥0.00`。`1204/1205` |
| 公開制御 | PASS | opt-out HIDDEN、opt-in CASH/PRESENCE/XP復帰。他targetに漏れなし |
| cache診断 | PASS | `withValue=3 pending=0 failed=0 failures=0 expired=0`。failed/expiredは増えない |
| 送金後残高 | PASS | 0.50後 `¥100,000.50`。`1211` |
| 表示 | PASS | 1280/960で全列・顔・長い座標・非重なり。`1200/1220`。640はR6 PASS |
| 取引/offline検索/UUID/Esc/blur/非OP | 今回未再実行 | 前ラウンドPASS |
| online-mode実skin | 未確認 | 正規アカウント制約 |

**残件**: online-mode実skin/二重顔の目視、取引・offline検索・UUID・Esc・blur・非OPの今回jar再実行。
cash問題は実機で解消。**B-135はonline-mode目視待ちで未CLOSED。**

証拠: `EVIDENCE-SUMMARY-R9.md`、`shots-r9/`。
