# B-194: Discord イベントログ（入退出・実績・死亡・起動停止）チャンネル分離

- **Status**: CLOSED (PASS)
- **Date**: 2026-12-06
- **Branch**: `feat/b194-discord-event-log-channel`
- **Target Module**: `fugu-discord-hub` のみ（Fabric クライアント MOD・`pins.json`・本番サーバー無変更）

## 目的
Discord の **テキスト会話用チャンネル**（双方向チャット：`#minecraft`）と、**イベント通知用チャンネル**（入退出・初参加・実績・死亡・サーバー起動/停止：`#minecraftサーバー関係`）を完全に分離し、会話チャットがシステム通知で流れないようにする。

## 設計仕様

### 1. 設定項目（`fugu-discord-hub/src/main/resources/config.yml`）
実チャンネル ID は Git にコミットしない（空文字が既定）。
```yaml
# Optional Discord TextChannel ID (17-20 digits) dedicated to server lifecycle & player event logs
# (join, first-join, leave, death, advancement, startup/shutdown).
# Blank = disabled (DiscordSRV default behavior). Invalid/missing channel = fail-closed (never falls back to chat channel).
event-log-channel-id: ""
event-log-join: true
event-log-first-join: true
event-log-leave: true
event-log-death: true
event-log-achievement: true
event-log-server-lifecycle: true
```

### 2. Fail-Closed ルーティングとゼロ漏洩
- `event-log-channel-id` の検証は 17–20 桁の符号なし 64bit Discord Snowflake（`Long.parseUnsignedLong`）で厳格にチェック。
- 空文字：機能無効（既存挙動を一切変更しない）。
- 不正形式または JDA 上に存在しない／送信不可チャンネル：**Fail-Closed**（チャットチャンネルへフォールバックしない・例外でプラグインを落とさない・生チャンネル ID をログやチャットに一切出力しない）。
- ログ専用チャンネルは DiscordSRV の `Channels:` マップには入れないため、ログチャンネルへの Discord 発言がマイクラ内チャットへ逆流することはない。

### 3. 送信イベントと日本語 Embed フォーマット
すべて `.allowedMentions(Collections.emptyList())` を強制し、`@everyone` / `@here` / ロールメンション発火を完全防止。Author 名は改行・制御文字を除去して 256 文字以下にクランプ。

| イベント | 設定フラグ | 色 / 形式 | 表示例 |
|---|---|---|---|
| 初参加 (`PlayerJoinEvent`, `!hasPlayedBefore`) | `event-log-first-join` | Embed `#FFD700` | `<name> さんがサーバーに初参加です` |
| 参加 (`PlayerJoinEvent`, `hasPlayedBefore`) | `event-log-join` | Embed `#00FF00` | `<name> さんがサーバーに参加しました` |
| 退出 (`PlayerQuitEvent`) | `event-log-leave` | Embed `#FF0000` | `<name> さんがサーバーから退出しました` |
| 進捗達成 (`PlayerAdvancementDoneEvent`) | `event-log-achievement` | Embed `#FFD700` | `<name> は進捗「<title>」を達成した！` |
| 死亡 (`PlayerDeathEvent`) | `event-log-death` | Embed `#2F3136` | `<deathMessage>` |
| サーバー起動（JDA Ready 後に1回のみ） | `event-log-server-lifecycle` | テキスト | `:white_check_mark: **サーバーが起動しました**` |
| サーバー停止（`onDisable` 時に最大3秒タイムアウト付きで1回のみ） | `event-log-server-lifecycle` | テキスト | `:octagonal_sign: **サーバーが停止しました**` |

- **バニッシュ／ゲーミングルール尊重**:
  - `PlayerJoinEvent.joinMessage() == null` / `PlayerQuitEvent.quitMessage() == null` の場合は送信スキップ。
  - `PlayerDeathEvent.deathMessage() == null` または `GameRule.SHOW_DEATH_MESSAGES == false` の場合は送信スキップ。
  - `PlayerAdvancementDoneEvent` は `AdvancementSummary.include(...)`（レシピ除外・`display != null && doesAnnounceToChat()`）かつ `GameRule.ANNOUNCE_ADVANCEMENTS != false` のみ送信。タイトルは Paper Adventure `GlobalTranslator` / `PlayerAdvancementDoneListener.getTitle(...)` フォールバックで読みやすく整形。
- **アバター URL**: `DiscordSRV.getAvatarUrl(player)` を安全取得し、`http://` / `https://` で始まる有効 URL のみ `EmbedBuilder.setAuthor(name, null, iconUrl)` へ渡す。

### 4. 二重送信防止（DiscordSRV 連携）
1. **自動抑止**: `event-log-channel-id` が非空の間、`DiscordSRV.api` の `AchievementMessagePreProcessEvent`（`event-log-achievement=true` 時）および `DeathMessagePreProcessEvent`（`event-log-death=true` 時）を購読して `setCancelled(true)` し、テキスト会話チャンネルへの二重投稿を自動ブロックする。
2. **起動・リロード時重複設定診断**: `event-log-channel-id` が設定されているのに DiscordSRV の `messages.yml` で Join/FirstJoin/Leave/Startup/Shutdown が有効のまま残っている場合、生チャンネル ID を出さずに警告ログを1回出力する。
3. **運用時（検証・本番）**: `plugins/DiscordSRV/messages.yml` の `MinecraftPlayerJoinMessage` / `FirstJoinMessage` / `LeaveMessage` / `DeathMessage` / `AchievementMessage` を `Enabled: false`、`DiscordChatChannelServerStartupMessage` / `ShutdownMessage` を `""` にして完全分離する。

### 5. 管理コマンド＆ステータス
- `/fugudiscord status` に `eventLogEnabled=<bool> eventLogReady=<bool>` を追加（生チャンネル ID 非露出）。
- `/fugudiscord eventlog status`（`fugu.discord.admin`）：設定状態・JDAチャンネル解決可否・各イベントフラグ・送信成功/失敗件数を表示（生チャンネル ID 非露出）。
- `/fugudiscord eventlog reload`（`fugu.discord.admin`）：`config.yml` を再読込し、設定を原子的に切替＋不正値警告＋重複設定診断を再実行（リロードで偽の起動通知は送らない）。

## 受入条件
1. `./gradlew :fugu-discord-hub:test :fugu-discord-hub:jar` が 0 failures で成功し、全分岐（有効/空/不正 Snowflake/Fail-Closed/初回・通常参加/退出/進捗レシピ除外・タイトル整形/死亡/起動1回限り/停止タイムアウト安全/DiscordSRV 二重抑止/リロード原子的切替/メンション抑止/生 ID 非露出）の単体テストが通ること。
2. 独立 Patrol 監査で `P0=0 / P1=0` であること。
3. 検証サーバーで `emoji-guild-id`（ゲーム鯖 71絵文字）を維持したまま、`#minecraft`（テキスト会話）と `#minecraftサーバー関係`（イベントログ）に分離動作し、ログ・コマンド出力に生チャンネル ID / BotToken が 0件であること。
4. 本番サーバー（`26.2 - コピー`）・`pins.json` は無変更であること。

## 検証結果（2026-12-06 CLOSED PASS）
- **単体テスト**: `./gradlew :fugu-discord-hub:test :fugu-discord-hub:jar --no-daemon` — **153/153 PASS（0 failures / 0 errors / 0 skipped）**、JAR SHA-256 `13CA5DEF110728F0EAFC1D57E816039B4E6EC2772B107E021EE4F495BE266336`。
- **独立 Patrol 監査**: **VERDICT: PASS（P0=0 / P1=0）**。指摘された P2 任意改善 6 件（`tryHookEventLog` ローカル参照キャプチャ、`EventLogConfig.toString()` マスク、ホスト無しアバター URL 拒否＆`setAuthor` フォールバック、レシピ進捗のイベントスレッド早期除外、`reload()` 重複診断レース解消、`onDisable` 例外クラス名のみ出力）もすべて修正・再テスト済み。
- **実機ライブ検証（`slot-2` / Paper 26.2-87 + DiscordSRV 1.30.5、2 回連続 PASS）**:
  - **Run 1 / Run 2 ともに PASS**（`emojiCount=71 emojiGuildPinned=true eventLogEnabled=true eventLogReady=true`、`eventLog reloaded enabled=true valid=true state=READY duplicates=0`・リロード時の偽起動通知 0 件）。
  - `#minecraftサーバー関係` への実着信 6/6 件（起動テキスト、参加 Embed `#00ff00` + アバター、進捗 Embed `#ffd700` `fugubot3 は進捗「Stone Age」を達成した！` + アバター、死亡 Embed `#2f3136` + アバター、退出 Embed `#ff0000` + アバター、停止テキスト）。
  - `#minecraft` へのテキスト会話着信 1/1 件、`crossBleedChat=0`、`crossBleedLog=0`、`rawHubLogLeaks=0`（生チャンネル ID / ギルド ID / BotToken のログ・コマンド露出 0 件）。
  - 検証用メッセージおよび一時 `ViaVersion`/`ViaBackwards` JAR は自動清掃済み。本番サーバー（`26.2 - コピー`）・`pins.json`・Fabric クライアント MOD は無変更。
