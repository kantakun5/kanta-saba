# B-285 設計メモ: Discord連携ホワイトリスト自動追加＋ボット投稿の内容・カテゴリ整理

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 対象バッチ: `B-285-DISCORD-WHITELIST-AUTO-AND-BOT-CHAT-TIDY`
- 基準: `main` `6509c10b`（worktree `b285-discord-whitelist-bot-tidy`）
- 種別: 実装前の設計メモ（**計画書 `docs/batches/B-285-*.md` が正本**。本書は現行コード調査と詳細設計）

---

## 1. ユーザー要望と確定仕様

### 1.1 要望（2026-12-19）
> 「discordを登録したら自動的にホワイトリストに入るようにするのと、ボットが送信するチャットの内容、カテゴリを整理したい」

追加要望（同日・会話中）:
> 「プレイヤーチャットのやつをボットが言うけど、プレイヤーごとにアイコンを反映するようにしてほしいな」

### 1.2 質問ツール回答で確定した仕様
| 項目 | 確定内容 |
|---|---|
| ホワイトリスト追加 | 明示有効化後の真正新規連携のみ。起動一括なし（本人17:26） |
| 連携解除 | 付与済み登録を自動削除しない。ホストの手動除外を優先 |
| 自動追加の対象者 | **連携すれば誰でも**（Discord サーバーにいて連携を完了したプレイヤー全員。ロール制限なし） |
| ボット投稿の整理対象 | ①Discord に投稿される文言・内容 ②Minecraft 側チャットに出るボット通知 ③Discord のチャンネル／カテゴリ整理（すべて） |
| 投稿先・閲覧範囲 | 18:18に3チャンネルの設計方針を確認。実効権限と実行は別扱い |
| 顔アイコン | 18:18にcrafthead.netへのMC UUIDまたはMC名を使う設計方針を確認。既定OFF |
| 投稿者名 | 18:18にMC名のみで確定。認証済みMC名を使用、外部実行は別承認 |

### 1.3 この会話で確認した本人の設計承認（2026-12-19 18:18 JST）
18:18 JSTに本人が承認したのは設計範囲のみ。着工・自動有効化・外部操作／実証・統合／CLOSED・本番配備はいずれも別決裁。今回は現行動作を維持。
- ホワイトリスト自動追加: 明示有効化後の新規連携のみ・起動時同期なし・手動除外を永続優先・既定 OFF で確定。
承認された設計範囲：DiscordSRVによる指定済み宛先のWebhook作成・投稿・削除、crafthead.netへのMC UUIDまたは名前（必要な片方のみ）による顔取得、指定3チャンネル構成とMC名のみ。チャンネル作成・権限設定は本人が手動。実効の宛先、閲覧範囲、最小権限、取得先の最終ホストと送信項目を確認できるまでOFF。外部試験は別承認の隔離宛先・合成データのみ、自分がその試験で作った投稿／Webhookだけを後片付けし、ローカル復元と外部後片付けを別確認。
- 宛先案は会話 #minecraft／イベントログ #minecraftサーバー関係／お知らせ #minecraft-お知らせ。種別分けは任意。実効の閲覧者を配備前に照合。
- 投稿者名: MC 名のみ。

---

## 2. 現行コード調査（2026-12-19 時点）

### 2.1 ホワイトリスト
- ホワイトリストはバニラの `server.properties`（`white-list` / `enforce-whitelist`）と `whitelist.json` で運用。自動追加・自動削除のコードは現行**ゼロ**（`git grep` で該当なし）。
- 検証スロット `slot-2` は `white-list=false` / `enforce-whitelist=false` / `online-mode=false`、`whitelist.json` は空。`accounts.aof` にリンク 1 件（オフライン UUID `7f6ea1ec-…`）が存在。
- `fugu-discord-hub`:
  - `link/DiscordSrvLinkSource.java` が `DiscordSRV.getPlugin().getAccountLinkManager()` を反射取得し、`getDiscordId(UUID)` で参照。
  - `FuguDiscordHubPlugin.tryAttachDiscordSrvLinkSource()`（928–963 行）は 20 tick 初回＋40 tick 間隔のタイマー（508 行）で DiscordSRV アタッチを待ち、成功時に `linkSource` 差し替え・ユーザー名キャッシュ無効化・リンク強制・絵文字カタログ再送を実行。
  - `identity/IdentityRevocationMonitor`（129 行付近）は `DiscordSrvUnlinkHook` をリフレクションで `DiscordSRV.api.subscribe` する前例あり。
  - `DiscordSRV-Build-1.30.5.jar`: `AccountLinkedEvent` は `getPlayer(): OfflinePlayer` / `getUser(): User`。`AccountLinkManager.getLinkedAccounts()` は `Map<String discordId, UUID>`。`AccountUnlinkedEvent` は既存 `DiscordSrvUnlinkHook` が購読。
- Paper API: `OfflinePlayer#isWhitelisted()` / `OfflinePlayer#setWhitelisted(boolean)` が利用可能（`fugu-discord-hub/build.gradle.kts` は `compileOnly(libs.paper.api)`）。

### 2.2 Discord へのボット投稿（現状一覧）
| 種別 | 送信経路 | 現在の宛先 | 形式 |
|---|---|---|---|
| プレイヤーチャット（MC→Discord） | DiscordSRV（Fugu が D-068 加工） | `Channels.global`（`#minecraft`） | `MC名:Discord名: 本文` |
| Web チャット（Map） | `DiscordHubMapChatBridge`（JDA） | DiscordSRV メインチャンネル | `[Web] 名前: 本文`（456–459 行） |
| スロット大当たり | `fugu-gacha` `SlotAnnounce` → `DiscordSrvRelay` | DiscordSRV の global/chat/main（`#minecraft` に混在） | `[スロット] 名前 が … を当てた！ 賭け金 X → Y` |
| ボイスメッセージ | `fugu-media-bridge` → MediaGateway Webhook | MediaGateway の単一 Webhook チャンネル | Discord ネイティブボイス |
| 画像 | MediaGateway Webhook | 同上 | 添付画像 |
| 参加 / 初参加 / 退出 / 死亡 / 実績 / 起動 / 停止 | `fugu-discord-hub` `EventLogService`（JDA） | `event-log-channel-id`（`#minecraftサーバー関係`） | Embed（色分け）／起動・停止はテキスト |
| チャンネルトピック | DiscordSRV | `#minecraft` | オンラインプレイヤー数など |

- DiscordSRV 検証スロット設定: `Channels: {"global": "…"}`、`DiscordConsoleChannelId: ""`、`DiscordChatChannelBlockBots: false`、`DiscordChatChannelBlockWebhooks: true`、`Experiment_WebhookChatMessageDelivery: false`、`Experiment_WebhookChatMessageUsernameFormat: "%displayname%"`、`Experiment_WebhookChatMessageFormat: "%message%"`、`Experiment_WebhookChatMessageUsernameFromDiscord: false`、`Experiment_WebhookChatMessageAvatarFromDiscord: false`、`AvatarUrl: ""`。`messages.yml` の Join / FirstJoin / Leave / Death / Achievement は `Enabled: false`、起動/停止メッセージは空（B-194 分離済み）。
- DiscordSRV Webhook 配信の既存実装（`DiscordSRV-Build-1.30.5.jar` 確認）:
  - `Experiment_WebhookChatMessageDelivery: true` で `WebhookUtil.deliverMessage(TextChannel, Player, String)` が使われ、プレイヤーごとの Webhook ユーザー名/アバターで投稿される。
  - `Experiment_WebhookChatMessageUsernameFormat`（MC プレースホルダー、既定 `%displayname%`）、`Experiment_WebhookChatMessageFormat`（既定 `%message%`）、`Experiment_WebhookChatMessageUsernameFromDiscord` / `AvatarFromDiscord`、`AvatarUrl`（空＝既定のスキン顔 URL。`{texture}` `{username}` `{uuid}` `{uuid-nodashes}` `{size}` プレースホルダー対応）。
  - Fugu の `DiscordSrvEmojiBridge.transformOutbound` は既に `Experiment_WebhookChatMessageDelivery` を検出する `isWebhookDeliveryEnabled()` を持ち、Webhook モード時は D-068 の `MC名:Discord名:` プレフィックスを付けない（`LinkedChatFormatter.shouldPrefixDiscordOutbound` が `webhookMode` で false）。既存単体テスト `DiscordSrvEmojiBridgeTest.outboundAppliesRoleGuardAndNonWebhookPrefixWithoutDoublePrefix` が webhookMode の挙動を確認済み。
  - Webhook 配信を有効にすると DiscordSRV がチャンネルに Webhook を作成して投稿する（ボット名義から Webhook 名義へ変わる）。
- `fugu-media-gateway` の Discord 投稿は Webhook（`MediaGatewayMain.java` / `DiscordWebhookPoster`）。Bot 名義ではなく Webhook 名義。
- `fugu-gacha`:
  - `SlotAnnounce.afterSettle`（30–75 行）→ `broadcast()`（84–88 行）が `Bukkit.getServer().broadcast(rich)` と `DiscordSrvRelay.send(plugin, plain)` を実行。
  - `DiscordSrvRelay.send`（11–29 行）が `global` / `chat` / `main` の順で宛先解決し、`DiscordUtil.sendMessage` または JDA `sendMessage` で投稿。設定可能な宛先指定はない。
  - `SlotService.java:1343` が `SlotAnnounce.afterSettle` の呼び出し元。`fugu-gacha/src/main/resources/config.yml` に Discord 関連キーは無い。
- `fugu-discord-hub`:
  - `eventlog/EventLogConfig.java`: 既存 `event-log-channel-id`（1 本）＋ 6 フラグ。`channelId` は 17–20 桁 snowflake 検証、不正時は Fail-Closed（チャットチャンネルへ戻さない）。
  - `eventlog/EventLogMessage.java`: 文言は「○○ さんがサーバーに参加しました」「○○ さんがサーバーから退出しました」「○○ さんが初参加です」「○○ は進捗「×」を達成した！」「死亡メッセージそのまま」、起動/停止は `:white_check_mark:` / `:octagonal_sign:` のテキスト。
  - `eventlog/EventLogService.java`: `dispatchAsync(cfg.channelId(), msg)` 固定（317–334 行）。`status()` / `reload()` は基本チャンネルの状態を `sender.checkChannel` で検査。
  - `eventlog/JdaEventLogSender.java`: `DiscordSRV.getPlugin().getJda().getTextChannelById(channelId)` で送信。
- `distribution/scripts/apply-discordsrv-chat-formats.ps1`: `MinecraftChatToDiscordMessageFormat` / `NoPrimaryGroup` を `%message%`、`DiscordToMinecraftChatMessageFormat` / `NoRole` / reply 形式を上書き。`DiscordChatChannelBlockBots` は未対応。
- MC チャットに出るボット・自動通知:
  - `[Discord | ロール] 名前 » 本文` / `[Discord] 名前 » 本文`（DiscordSRV、日本語化済み）
  - `[ボイス] 名前 ▶ m:ss`（`fugu-media-bridge` `VoiceChat`）
  - `[画像] 名前 クリックで見る id=…`（`ImageChat`）
  - `[スロット] …`（`fugu-gacha`）
  - `[Web] …`（`DiscordHubMapChatBridge`）
  - DiscordSRV のリンク関連システムメッセージ（日本語化済み）

---

## 3. 実装設計

### 3.1 ホワイトリスト自動追加（`fugu-discord-hub`）
**新設定 `config.yml`**
```yaml
# Discord account link → vanilla whitelist auto add (B-285).
# New links only after explicit enable; no startup backfill.
whitelist-auto-add: false
```
- OFFは既付与登録を削除しない。起動前からの既存リンク・再送・復元は追加しない。
- 対象は連携すれば誰でも（ロール条件なし）。

**新規ファイル**
1. `link/DiscordAccountLinkedHook.java`
   - 既存 `DiscordSrvUnlinkHook` と同じ構成。`@Subscribe(priority = ListenerPriority.MONITOR)` で `AccountLinkedEvent` を受け取り、`event.getPlayer()` を `Consumer<OfflinePlayer>` へ渡す。null・例外は握って DiscordSRV のイベントバスを壊さない。
   - 登録は `DiscordSRV.api.subscribe(...)` 経由（Bukkit `PluginManager#registerEvent` は使わない）。
2. `link/DiscordSrvLinkHistory.java`（新規・純ロジック）
   - AOFは候補資料。対象数だけで真正な初連携を判定しない。
   - イベント通知の順序は依存版で検証する。通知が先に来ても、同じ連携の永続成立前には付与しない。
   - AOFは候補資料であり、対象0行だけでは初回と判定しない。依存版・バックエンド・対象の全連携期間について、移行・圧縮・復元・欠損を含めた完全性と、同じイベント／現行世代／認証済み連携の永続成立、運営の持続的除外を確認できる経路だけを将来の有効化候補とする。不明の場合は手動運用を維持。
   - 既設を含め完全性を証明できない場合は、自動追加OFF・手動運用。設定だけで解除しない。
   - 参加履歴（`hasPlayedBefore`）は初連携の判定に使わない（参加履歴と初連携を混同しない）。
3. `link/WhitelistAutoAddService.java`
   - ポート: `Function<UUID, Optional<OfflinePlayer>>`（`Bukkit.getOfflinePlayer` 相当）、`Consumer<Runnable>`（メインスレッド実行）、`Logger`、有効フラグ。
   - `onLinked(OfflinePlayer player)`:
     - 無効時は no-op。
     - メインスレッドで付与直前の権威確認・耐久記録・付与を同一境界で行う。既存巡回・一括追加メソッドは設けない。
     - 固定理由と集約数のみ。識別子や生例外を通常ログに出さない。
   - 永続状態 `whitelist-auto-add-state.yml`（データフォルダ、新規。UUID のみ保存し Discord ID は保存しない）:
     - `observed-uuids`: 起動時シードした既存リンク＋連携・解除イベントを観測した UUID。
     - `pending-add-uuids`: 付与前に記録する write-ahead 処理中 UUID。
     - `auto-added-uuids`: 自動追加済み確定 UUID。
     - 保存は原子的 replace＋読み戻し照合。読めない・壊れている・書けない場合は追加しない（fail-closed）。
   - 付与直前の権威確認（すべて満たす場合のみ追加）:
     1. `whitelist-auto-add: true`（現行世代の設定スナップショット）かつ DiscordSRV 現行世代に購読済み。
     2. 購読後に発火した `AccountLinkedEvent` で、イベントの Discord ユーザー ID と `AccountLinkManager.getDiscordId(uuid)` が一致し、`getUuid(discordId)` が同じ UUID を返す（現行リンク一意）。
     3. `observed-uuids` / `pending-add-uuids` / `auto-added-uuids` のいずれにも未登録。
      4. 当該連携元の完全な来歴と、同一イベント・現行世代で永続成立した一意な連携、および運営の持続的手動除外の有無を付与直前に照合する。
     5. 現在 `isWhitelisted()` が false（既に whitelist にいれば no-op）。
     6. 状態ファイルが健全に読めること。
   - write-ahead 手順:
     1. 上記確認後、whitelist に触る前に `observed-uuids` と `pending-add-uuids` への追加を 1 回の原子的 replace で保存し、読み戻し一致を確認する。失敗なら追加しない。
      2. 説明用の観測・pendingと独立した運営除外の正本を読み、意図を耐久化した後にも、実付与と同じ直列境界で現行設定・世代・連携・除外を再裁定する。取消・情報源停止・不明なら付与なし。後からの上書き復元で除外や未確定を消さない。
      3. 現在のwhitelist在籍は照合の参考であり、手動付与との区別や当該操作による付与の証拠にならない。事前の耐久意図を残し、同じ操作への帰属と耐久結果を立証できた場合のみ確定。未確定は保存して保留、再付与・自動削除・成功通知なし。状態ファイルの直接消去は手順にしない。
      4. 生ファイルの直接消去による再試行を禁止し、運営の別承認済み照合手順に限る。
   - 解除イベント: `observed-uuids` に記録するだけ（ホワイトリストからは削除しない）。既存の解除イベント購読（`DiscordSrvUnlinkHook` 相当の新規観測フック）で行う。
   - 起動時・再アタッチ（シードのみ、whitelist 追加なし）:
      - 完全な権威スナップショットを同じ購読世代でシードし、whitelistには書き込まない。取得・保存・購読切替が不明なら自動追加OFF。
      - 現在のwhitelist在籍は照合の参考であり、手動付与との区別や当該操作による付与の証拠にならない。事前の耐久意図を残し、同じ操作への帰属と耐久結果を立証できた場合のみ確定。未確定は保存して保留、再付与・自動削除・成功通知なし。状態ファイルの直接消去は手順にしない。
     - 再起動・再アタッチで新規追加は行わない（購読とシードのみ）。
    - 解除は観測履歴のみ更新し、登録済みwhitelistは自動削除しない。
4. `FuguDiscordHubPlugin` 配線
   - `onEnable` で `whitelist-auto-add` を読み、`WhitelistAutoAddService` を生成。
   - `tryAttachDiscordSrvLinkSource()` 成功時（`ifPresent` 内）に 1 回だけ:
      - シード（非付与）と保留の読込を行う。再起動だけで保留を成功にしない。
     - `DiscordAccountLinkedHook` と解除観測フックを `DiscordSRV.api.subscribe` で登録。
   - 二重購読防止フラグを持ち、`onDisable` で `unsubscribe`。
   - メインスレッド実行は `getServer().getScheduler().runTask(this, ...)`（onDisable 後はタスクキャンセルを確認）。
   - DiscordSRV 未導入・未アタッチ時は何もしない（起動は失敗させない）。

**テスト**
- `DiscordAccountLinkedHookTest`: イベント→プレイヤー取り出し、null 安全、例外を外へ出さない。
- 合成テストでは、完全性と同一イベントの永続成立が立証された初回と、対象0行でも完全性不明で非追加となる場合の両方を区別する。
- 合成テスト：既存リンク・復元・失効世代・手動除外・pending 未確定は非追加。初連携のみ同一境界で再照合して write-ahead 後に追加。起動時に pending を成功扱いしない。
- プラグインの既存テスト（`HubWave1IntegrationTest` 等）の回帰。

### 3.2 Discord イベントログの種別チャンネル分け＋文言整理（`fugu-discord-hub`）
**新設定 `config.yml`（任意・空＝従来の `event-log-channel-id` を使用）**
```yaml
# Optional per-kind channels (B-285). Empty = use event-log-channel-id.
# Invalid or unauthorized explicit destination: do not send.
event-log-channel-join-id: ""         # JOIN / FIRST_JOIN / LEAVE
event-log-channel-death-id: ""        # DEATH
event-log-channel-achievement-id: ""  # ACHIEVEMENT
event-log-channel-lifecycle-id: ""    # SERVER_STARTUP / SERVER_SHUTDOWN
```
- 空以外の不正・未承認・権限NG・送信失敗は無投稿。空でも既存承認済み基底のみ。切替先・閲覧範囲・メンション抑止を全経路で確認。
- `EventLogConfig`:
  - 既存 6 引数コンストラクタ互換を維持（既存テスト・呼び出しを壊さない）。追加フィールド用のファクトリまたは正規コンストラクタを追加。
   - 実効宛先と抑止を種別・設定世代ごとの単一経路で管理する。送信不可でも旧DiscordSRVチャットへ逃がさない。
  - `malformedWarning()` に専用チャンネル不正の警告を追加。
- `EventLogService`:
   - キュー投入時の宛先は予約であり送信許可ではない。送出直前に種別・承認済み宛先・実効閲覧範囲と権限・設定世代・メンション抑止を再確認。変更・権限失効・不明の待機分は破棄し別宛先への再送なし。停止通知は明示承認済みの当該世代の専用経路で1回のみ。
   - status/reloadは種別ごとの有効・停止を識別子なしの固定理由で示し、古いキューを新設定に流用しない。
- `JdaEventLogSender` は引数 `channelId` のまま変更最小。
- 文言の簡潔化（`EventLogMessage`）:
  - 参加: `○○ さんが参加しました`
  - 初参加: `○○ さんが初参加しました`
  - 退出: `○○ さんが退出しました`
  - 実績: `○○ さんが進捗「×」を達成しました`
  - 死亡: 現行どおり死亡メッセージ
  - 起動/停止: 現行どおり
- テスト: 種別→チャンネル解決、空・不正・複数同時設定、後方互換（新キー未設定で従来と同一の宛先）、既存抑止フラグ、文言更新。
- 専用宛先は閲覧者と個別権限、適用の別承認まで空のまま。

### 3.3 スロット告知の Discord 専用チャンネル（`fugu-gacha`）
**新設定 `fugu-gacha/src/main/resources/config.yml`**
```yaml
# B-285: optional Discord channel id for slot shout-outs. Empty = legacy DiscordSRV global/main.
discord-announce-channel-id: ""
```
- 空: 従来どおり `DiscordSrvRelay` が `global` / `chat` / `main` を解決。
- 17–20 桁 snowflake: `DiscordSRV.getPlugin().getJda().getTextChannelById(id)` で取得し、そのチャンネルへ JDA で送信（メンション無効、2000 文字切り詰め、生 ID 非露出）。
- 不正値・チャンネル未検出・権限なし・JDA 未準備: **投稿しない（fail-closed）**。警告ログは種別コードのみ（生 ID を出さない）。
- 呼び出し配線: `SlotService.java:1343` の `SlotAnnounce.afterSettle(...)` に宛先設定値を渡す（`SlotService` は `plugin.getConfig()` を参照可能）。`SlotAnnounce` の既存シグネチャは互換オーバーロードで維持。
- 文言（MC・Discord とも）は現行維持。MC 側のカラー付きブロードキャストは不変。
- テスト: 宛先解決（空・指定・不正・未検出）、メンション無効、フォールバックなし、生 ID 非露出、既存 `SlotAnnounce` 回帰。
- 専用宛先は別承認と権限確認まで設定・検証しない。

### 3.4 DiscordSRV 設定スクリプト（`distribution`）
- 承認済み隔離先で構造・型・文字コードとトップレベルの対象キーの一意性を確認。重複・構文不明・原本が別世代なら無変更停止。原本を保全し、候補の対象値と非対象キーを読戻し、照合した原本にだけ原子的に適用。二度適用で差分なしを確認。復元は同じ隔離先・同じ世代に限定し、無関係な変更や手動除外・未確定状態に旧データを上書きしない。
- 効果: Discord の他 BOT 投稿（およびボット経由の自動投稿）が MC チャットへ流れなくなる。プレイヤー発言・Web チャット・`[ボイス]` / `[画像]` / `[スロット]` の MC 側表示は不変。
- 検証スロットへ適用して config.yml の値を確認（本番は触らない）。
- 既存の Distribution スクリプトテストがあれば追随。無ければ構文確認＋検証スロット適用結果で担保。

### 3.5 文言・接頭辞の整理方針（現行維持を含む）
- **現行維持**（D-068 等の確定仕様を壊さない）:
  - MC→Discord チャット: `MC名:Discord名: 本文`（`LinkedChatFormatter`）
  - Web チャット: `[Web] 名前: 本文`
  - `[ボイス] 名前 ▶ m:ss` / `[画像] 名前 クリックで見る id=…` / `[スロット] …`
  - DiscordSRV の日本語システムメッセージ・チャンネルトピック・ボットステータス
  - イベントログの色分け（#00FF00 / #FFD700 / #FF0000 / #2F3136）と起動・停止テキスト
- **変更**:
  - イベントログ文言の簡潔化（3.2）
  - スロット大当たりの投稿先を専用チャンネルへ分離（3.3）
  - イベントログの種別チャンネル分離を任意設定で可能に（3.2）
  - Discord の BOT 投稿を MC チャットへ流さない（3.4）

### 3.6 運用ドキュメント（`docs/ops/DISCORD-BOT-CHANNELS.md` 新規）
- Discord サーバー側の推奨カテゴリ／チャンネル構成:
  - カテゴリ「Minecraft 会話」: `#minecraft`（プレイヤー会話・Web チャット・ボイス・画像）
  - カテゴリ「Minecraft ログ」: `#minecraftサーバー関係`（イベントログ）
  - カテゴリ「Minecraft お知らせ」: `#minecraft-お知らせ` 新設（スロット大当たり）。設定 `discord-announce-channel-id` に ID を入れる
  - イベントログを分ける場合（任意）: 同「ログ」カテゴリ内に参加退出／死亡／実績／起動停止の 4 チャンネルを作成し、`event-log-channel-*-id` を設定
  - メディアを分ける場合（任意・コード変更なし）: MediaGateway の Webhook を別チャンネルのものへ差し替え
- 投稿対応表（3.1〜3.4 の設定キーと宛先の一覧）、本番適用手順（別承認・本番は触らない）。

### 3.7 Webhook配信（設計範囲承認済み・実装／外部実証保留）
- 18:18 JSTに本人が承認したのは設計範囲のみ。着工・自動有効化・外部操作／実証・統合／CLOSED・本番配備はいずれも別決裁。今回は現行動作を維持。
- 照合後も Bot/Webhook 受信抑止の通常手順と分け、Webhook 配信は既定 OFF の専用オプションとする。
  - 有効化は承認済みの単一ギルド・承認済みチャンネル・最小権限に限定。
  - 認証されたMC名とWebhookによる投稿を区別し、装飾表示名を本人性の根拠にしない。
  - `Experiment_WebhookChatMessageFormat: "%message%"`
  - `Experiment_WebhookChatMessageUsernameFromDiscord: false`
  - `Experiment_WebhookChatMessageAvatarFromDiscord: false`（Minecraft スキンの顔）
   - 承認された設計範囲：DiscordSRVによる指定済み宛先のWebhook作成・投稿・削除、crafthead.netへのMC UUIDまたは名前（必要な片方のみ）による顔取得、指定3チャンネル構成とMC名のみ。チャンネル作成・権限設定は本人が手動。実効の宛先、閲覧範囲、最小権限、取得先の最終ホストと送信項目を確認できるまでOFF。外部試験は別承認の隔離宛先・合成データのみ、自分がその試験で作った投稿／Webhookだけを後片付けし、ローカル復元と外部後片付けを別確認。
- 効果（照合後）: MC→Discord のプレイヤーチャットが DiscordSRV の Webhook 配信になり、投稿ごとに **MC 名＋Minecraft スキン顔アイコン** で表示される。
- 既存 Fugu 側の Webhook モード対応をそのまま活用（コード変更は最小）:
  - `DiscordSrvEmojiBridge.transformOutbound` が `isWebhookDeliveryEnabled()` を検出し、Webhook モード時は D-068 の `MC名:Discord名:` プレフィックスを付けない（二重表示防止）。既存テスト `outboundAppliesRoleGuardAndNonWebhookPrefixWithoutDoublePrefix` で確認済み。
  - 絵文字変換（`:alias:` / カスタム絵文字タグ）は Webhook モードでも本文へ適用される。
   - MC名のみは設計方針。認証済みのMC名と装飾名を区別し、実装承認前は現行維持。
- 実Discordの検証は別承認。承認された設計範囲：DiscordSRVによる指定済み宛先のWebhook作成・投稿・削除、crafthead.netへのMC UUIDまたは名前（必要な片方のみ）による顔取得、指定3チャンネル構成とMC名のみ。チャンネル作成・権限設定は本人が手動。実効の宛先、閲覧範囲、最小権限、取得先の最終ホストと送信項目を確認できるまでOFF。外部試験は別承認の隔離宛先・合成データのみ、自分がその試験で作った投稿／Webhookだけを後片付けし、ローカル復元と外部後片付けを別確認。
- テスト（照合後）: スクリプト適用後の検証スロット `config.yml` の該当キー確認、既存 `DiscordSrvEmojiBridgeTest` の webhookMode 回帰。必要なら Webhook モード時の追加単体テスト（プレフィックス無し・絵文字タグ維持）。

---

## 4. レーン分割（ファイル非重複・実装係並列）
| レーン | 担当 | 対象ファイル（予定） |
|---|---|---|
| L1 | ember-max | `fugu-discord-hub/src/main/java/.../link/DiscordAccountLinkedHook.java`（新規）、`link/WhitelistAutoAddService.java`（新規）、`FuguDiscordHubPlugin.java`、`eventlog/EventLogConfig.java`、`eventlog/EventLogService.java`、`eventlog/EventLogMessage.java`、`src/main/resources/config.yml`、関連テスト |
| L2 | ember-max | `fugu-gacha/src/main/java/.../DiscordSrvRelay.java`、`SlotAnnounce.java`、`SlotService.java`、`FuguGachaPlugin.java`（必要な場合）、`fugu-gacha/src/main/resources/config.yml`、関連テスト |
| L3 | ember-max | `distribution/scripts/apply-discordsrv-chat-formats.ps1`（`messages.yml` 形式＋`config.yml` Webhook 配信設定の適用）、`docs/ops/DISCORD-BOT-CHANNELS.md` |
- `docs/batches/B-285-*.md` と `docs/audits/2026-12-19-B-285-*` は指揮官が管理（実装係は触らない）。
- `distribution` / `docs` は他レーンと共有警告あり。今回の変更は上記の新規ファイル・単一スクリプトのみで、他レーンのファイルには触れない。
- ライブテストシナリオ（新規 `distribution/live-test/scenarios/b285-*.mjs`）は検証フェーズで追加（他レーンのシナリオと非重複）。

---

## 5. 検証計画
1. **単体**: `:fugu-discord-hub:test`、`:fugu-gacha:test` 全件 PASS、`:fugu-discord-hub:jar` / `:fugu-gacha:jar` ビルド PASS。Webhook モード（`DiscordSrvEmojiBridgeTest`）回帰 PASS。結果を `docs/audits/2026-12-19-B-285-unit-tests.txt` に保存。
2. **独立パトロール 4 体**（`ember-patrol` ×3 ＋ `subq-savant-1.4-free#max` ×1、観点分割）:
   - A: ホワイトリスト自動追加（イベント購読・メインスレッド・失敗時・解除時・生 ID 非露出・プラグイン配線）
   - B: イベントログ種別チャンネル＋文言（後方互換・Fail-Closed・既存抑止）
   - C: `fugu-gacha` 告知チャンネル分離（フォールバック・メンション・失敗時）
   - D: distribution スクリプト・運用ドキュメント・計画書整合
   - P0/P1 修正 → 再パトロール PASS。
3. **ライブ検証**（`slot-2` / `slot-3` 予約・2-Bot・2 回連続 PASS）:
   - 新規シナリオ `b285-discord-whitelist-bot-tidy`（案）:
      - 合成で、完全／不完全の履歴、移行・復元・世代切替、意図後かつ付与前の運営除外・設定停止と、権威取得不能を区別する。
      - 合成で、中断・手動付与・在籍のみを成功にしないことと、自動再付与・削除なしを確認する。
     - `whitelist-auto-add: false` では追加されないこと（設定の一時切替はスロット復元必須）。
      - 合成で、送出待ちの設定・ACL変更時は破棄、承認済み停止通知は同じ世代の単発のみ、重複・他宛先への送信なし。Bot受信抑止と人間の発言維持は別確認。
      - 実Discord・外部スキン取得は別承認まで行わない。合成証跡と実証を区別する。
     - 連携完了イベントの実発火は実 Discord ユーザー操作が必要なため、単体テストで担保し「実機イベント発火は未検証（ユーザー手触り確認待ち）」と明記する。
   - 既存回帰: `b168-discord-chat-wave1` 2 回連続 PASS（チャット・絵文字・ログの回帰）。
    - 外部試験は別承認の隔離宛先・合成データに限る。本番別承認。
4. **検証記録・証跡**: `docs/audits/2026-12-19-B-285-verification.md`、`docs/audits/2026-12-19-B-285-evidence/`。ゲーム内検証はスクリーンショット／実測ログがあるものだけ検証済みと記載。
5. 検証・統合・CLOSEDは同じ候補の証跡を照合し別決裁。
6. **保護**: 本番 `26.2 - コピー`、`pins.json`、本番 DB/playerdata、`secrets/`、人 OP 名は未接触。生の Discord ID/トークン/Webhook URL はログ・文書・証跡に出さない。
### 再提出 be38d520 の対応と保留
履歴上の本人確認は新規連携限定。現行の承認と停止条件は §1.3、§3.1、§3.7 を参照する。

### 監査指摘（be38d520 保留）への対応 — 2026-12-19
- **P1（起動一括が本人決定に反する）**: 起動時同期・一括追加を削除。明示有効化（既定 OFF）後の真正新規連携のみ（`observed-uuids` / `auto-added-uuids` の永続状態で再連携・手動除外を再追加しない）。
- **P1（不正宛先の基底再送）**: 専用チャンネル設定は**空のみ**基底を使用。明示不正・未承認・権限なし・未検出は無投稿（fail-closed、他宛先へ再送しない）。
- 外部連携の設計範囲のみ18:18本人承認。着工・有効化・外部実証・統合とは区別。
- 着工・外部実証・統合・CLOSED は監査 GO と別決裁。本計画書の改訂版を再提出して判定を待つ。

### 監査指摘（2225d982 保留）への対応 — 2026-12-19
- **旧案・失効・実装禁止**: 未参加歴を初連携の根拠に使わず、現時点の在籍や再起動だけでpendingを成功にしない。最新条件は §3.1。
- 外部設計範囲は後の18:18本人承認で更新。外部実行は別承認。
- 旧来の未参加条件・未確定の自動確定は撤回済み。本書 §3.1 を正本とする。

### 監査指摘（0c595fc7 保留）への対応 — 2026-12-19
- **初連携**: AOFは候補資料であり、対象0行だけでは初回と判定しない。依存版・バックエンド・対象の全連携期間について、移行・圧縮・復元・欠損を含めた完全性と、同じイベント／現行世代／認証済み連携の永続成立、運営の持続的除外を確認できる経路だけを将来の有効化候補とする。不明の場合は手動運用を維持。
- **未確定の付与**: 現在のwhitelist在籍は照合の参考であり、手動付与との区別や当該操作による付与の証拠にならない。事前の耐久意図を残し、同じ操作への帰属と耐久結果を立証できた場合のみ確定。未確定は保存して保留、再付与・自動削除・成功通知なし。状態ファイルの直接消去は手順にしない。
- **外部設計範囲**: 18:18 JSTに本人が承認したのは設計範囲のみ。着工・自動有効化・外部操作／実証・統合／CLOSED・本番配備はいずれも別決裁。今回は現行動作を維持。
- 18:18 JSTに本人が承認したのは設計範囲のみ。着工・自動有効化・外部操作／実証・統合／CLOSED・本番配備はいずれも別決裁。今回は現行動作を維持。
### 文書監査の判定
文書修正・独立再読の対象。AOF完全性と付与帰属を未実証とし、実装・着工・自動有効化・外部操作／実証・統合／CLOSED・本番配備は別ゲート。証明できない環境は既存手動運用を維持。この返却で現場設定・実環境を変更しない。
### 2eb359d3 独立再監査の追加修正
新たに、付与意図の後でも手動除外優先、送信待ち中の権限変更で破棄、設定の対象外不変と世代を守った復元を明文化。前回の設計承認4点と初連携・未確定の安全停止は維持。文書のみ返却し、着工・外部実行・有効化・統合／本番は別。
### 指定3条件の受入表（18:36 JST）
1. 運営除外（計画104・設計130）：独立した除外の正本を使う。耐久意図の直後から付与までの間に、運営除外・無効化・連携元停止・世代切替を個別に合成して、実付与が0、未確定を保持、古い復元で除外を消さないことを確認。正本や同じ境界の裁定を証明できない環境はOFF・手動運用。
2. 送出（計画188・設計167–171）：設計§3.2の直前確認を、イベントログに加え§3.3のJDA・旧互換、および§3.7の会話Webhookにも共通適用。SDKの内部キュー投入は予約であって許可ではない。取消不能な実引渡し直前の権威・宛先・ACL・設定世代・メンションを確認できない経路は停止し、待機中の変更を合成で確認する。配送結果不明分は同宛先にも自動再送せず、他経路にも送らない。種別の停止理由を固定コードで確認し、旧キューを引き継がない。
3. 設定（計画140・設計198）：隔離した合成ファイルで、重複キー・型/構文/文字コード異常・原本世代競合は無変更、正当な2回目適用は差分なし、対象外設定は不変、後から変更の入った世代への復元は拒否、運用の除外・未確定には触れない、外部操作は0件を個別に確認する。原本・更新後・復元後の証跡をそれぞれ記録。
今回の確認は文書のみ。着工・自動有効化・実Discord・外部取得・統合／本番は別決裁。上記は実行済みの証跡ではない。
設定の最終原本照合と原子的置換は同じ競合防止境界で行い、実配置後の読み戻しまで別途確認する。複数対象で片側だけ確定、または結果不明なら保留・非成功とし、旧状態で自動上書き復元しない。
