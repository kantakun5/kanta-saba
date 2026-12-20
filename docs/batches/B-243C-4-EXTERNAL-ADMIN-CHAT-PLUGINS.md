# Batch B-243c-4: 外部 Paper 26.2 プラグイン — 管理・チャット5本

- **状態**: `CLOSED PASS`（2026-12-20 ユーザー一括ヒアリング全11項目実装・単体テスト・ピン/静的検証・`slot-2` ライブ2連続PASS・独立パトロール4体 `P0=0 / P1=0` 完了）
- **作成日 / 更新日**: 2026-12-20
- **親計画 / 共通基盤 / 監査記録**: [B-243C-EXTERNAL-PAPER-PLUGINS](./B-243C-EXTERNAL-PAPER-PLUGINS.md) / [B-243 選定31 JAR正本](../audits/2026-12-13-B-243-selected-scope-and-links.md) / [B-243c-4 検証記録](../audits/2026-12-20-B-243c-4-verification.md)
- **対象 split ID**: **`B-243c-4`**（`distribution/manifests/b243c-external-plugins.json` の `split == "B-243c-4"` の5件＋`InteractiveChat` 必須 PacketEvents ブリッジ `runtimeSupportArtifacts` 1件）
- **担当モジュール**: `distribution`（5プラグイン実運用準拠シード・`admin-chat-seeds`・`runtimeSupportArtifacts` ブリッジ統合・`stage-beta-26.2.ps1 -IncludeB243c4`・設定自動テスト）／`docs`（本計画書・監査記録・証跡）
- **作業ブランチ / worktree**: `feat/b243c-4-admin-chat` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243c-4-admin-chat`（起点 `main` `08ee7d90`）
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、本番データ（DB/`playerdata`/`bags.yml`）、`secrets/`、`ai-worker/`、`.env` の秘密値は未接触・非出力。人間 OP 名5名は不使用（ボットは `fugubot1`〜`fugubot2` のみ）。作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` および共有 `distribution/configs/b243c/README.md` を編集しない（B-243c 共通基盤は 31 JAR 不変条件と `test-b243c-external-plugins.ps1` 68/68 PASS を維持した上で §3.5 の最小ランタイムサポート補正のみ追加）。

---

## 1. 対象5本（`group=admin`）

| # | pluginName | バージョン | ファイル | SHA-256（先頭16桁） | 依存・シード配置 |
|---:|---|---|---|---|---|
| 1 | `InteractiveChat` | `2026.1.3` | `InteractiveChat-2026.1.3.0.jar` | `8a159a6546016b84` | PlaceholderAPI＋Vault（ベースライン有）＋PacketEvents プロトコルブリッジ `InteractiveChat-PacketEvents-1.3.2.jar`（`ae320b1acca23888`・`packetevents-spigot-2.15.1.jar` 連携） / `b243c/InteractiveChat/config.yml` |
| 2 | `InteractiveChatDiscordSrvAddon` | `2026.1.3` | `InteractiveChatDiscordSrvAddon-2026.1.3.0.jar` | `d0772ab64626c203` | InteractiveChat＋DiscordSRV（ベースライン有） / `b243c/InteractiveChatDiscordSrvAddon/config.yml` |
| 3 | `Maintenance` | `5.1.1` | `Maintenance-Paper-5.1.1.jar` | `56dd1df8ac6b807c` | `b243c/Maintenance/config.yml`（`maintenance-enabled: false` 必須）＋`language-ja.yml` |
| 4 | `MiniMOTD` | `2.2.5` | `minimotd-paper-2.2.5.jar` | `a1f5bff3abf4c9c9` | `b243c/MiniMOTD/main.conf`＋`plugin_settings.conf` |
| 5 | `Plan` | `5.9+build.3945` | `Plan-5.9-dev-build-3945.jar` | `326298a86cb1b945` | beta / 検証用 `b243c/Plan/config.yml`（`Disable_Webserver: true`）＋実運用用 `admin-chat-seeds/Plan/config.yml`（`127.0.0.1:8804` 限定 `Disable_Webserver: false`） |

---

## 2. ゴール / 非ゴール

### ゴール
1. ユーザー合意済み全11項目の数値・ON/OFF・日本語文面・FuguDiscordHub/FuguMediaBridge/Companion 競合防止設定・Plan 匿名化＆ローカル限定 Web 方針を、5プラグインの実運用準拠シードとして実装する。
2. 検証ラッパー契約（`b243c/Plan/config.yml` の `Disable_Webserver: true` 厳密一致＆実行中 `127.0.0.1:8804` 非待受、`b243c/Maintenance/config.yml` の `maintenance-enabled: false`）を維持したまま、別置き実運用シード `distribution/configs/admin-chat-seeds/Plan/config.yml`（`127.0.0.1:8804`＋ループバック IP ホワイトリストでローカル Web 有効）と適用ガイド `README.md` を整備する。
3. `distribution/scripts/stage-beta-26.2.ps1` に任意スイッチ **`-IncludeB243c4`**（既定 OFF）を追加し、指定時に対象5 JAR（size/SHA-256/SHA-512 検証）と実運用シード（4本は `configs/b243c/<PluginName>/`、`Plan` は `configs/admin-chat-seeds/Plan/config.yml`）をβサーバーへ配備できるようにする。
4. 設定単体テスト（`distribution/scripts/test-b243c4-admin-chat-configs.ps1`）・ピン検証・静的検証を通し、`slot-2` 予約キュー経由で `verify-b243c-external-plugins.ps1 -Slot slot-2 -Split B-243c-4 -EvidenceDir "docs\audits\2026-12-20-b243c-4-evidence"` を **2回連続 PASS**（復元 SHA-256 完全一致・リース解放）させる。
5. 独立パトロール4体（Read-Only: Ember×3＋SubQ Savant×1）で `P0=0 / P1=0` 合格後、監査記録 `docs/audits/2026-12-20-B-243c-4-verification.md` を作成し、本計画を `CLOSED PASS` 化して `main` へ統合・片付けする。

### 非ゴール
- 他 Split（`B-243c-1` / `2` / `3` / `5`）の実行・配備、追加候補34件や Fabric クライアント Mod の混入。
- 本番サーバー `26.2 - コピー`・`pins.json`・`artifacts.lock.json`・本番 Discord Bot トークン等の変更（本番配備は `B-092` ゲート時のみ）。
- 実クライアントの見た目・Discord 実チャンネル上での画像描画・Plan ブラウザ画面の人間最終目視の代替主張。

---

## 3. ユーザー合意済み仕様（2026-12-20 一括確定・全11項目）

### 3.1 InteractiveChat ＋ InteractiveChatDiscordSrvAddon（1-1: 案A / 1-2: 案A / 1-3: 案A）
- **キーワード・クールダウン・上限（1-1 案A）**:
  - `Settings.Language: ja_jp`、`Options.Updater: false`、`Settings.UniversalCooldown: 3`（秒）、`Settings.MaxPlaceholders: 3`（1発言最大3個）。
  - 外部 PAPI eCloud 拡張（`Player` / `Vault` / `Server`）未導入環境で未展開プレースホルダが露出しないよう、プレイヤー名参照には `FuguCore` 内蔵 **`%fugutab_name%`**、座標参照には **`%fugucoords_world%` / `%fugucoords_line%`** を使用する。
  - `[item]` / `[i]`: `Enabled: true`、`Cooldown: 5`、`EmptyItemSettings.AllowAir: false`（`DisallowMessage: "&c手に何かアイテムを持ってから使用してください。"`）、`Text: "&f[&e{Item} &bx{Amount}&f]"`、`SingularText: "&f[&e{Item}&f]"`、`InventoryTitle: "%fugutab_name% の所持アイテム"`、`HoverableItemsTranslation.InventoryTitle: "アイテム詳細"`。
  - `[inv]` / `[inventory]`: `Enabled: true`、`Cooldown: 30`、`Text: "&f[&b%fugutab_name% のインベントリ&f]"`、`InventoryTitle: "%fugutab_name% のインベントリ"`、`SkullDisplayName: "&e%fugutab_name%"`、`HoverMessage: ["&7クリックで中身を表示"]`。
  - `[ender]` / `[e]`: `Enabled: true`、`Cooldown: 30`、`Text: "&f[&d%fugutab_name% のエンダーチェスト&f]"`、`InventoryTitle: "%fugutab_name% のエンダーチェスト"`、`HoverMessage: ["&7クリックで中身を表示"]`。
  - `CustomPlaceholders`: `'1'` の **`[pos]` のみ有効**（既定の `[money]`, `[loohpjames]`, `[gametime]`, `[match:<Text>]`, `[time]`, `[ping]` 6種は全削除）。`ParsePlayer: sender`、`Keyword: "(?i)\\[pos\\]"`、`Cooldown: 10`、`ReplaceText: "&e[座標: &f%fugucoords_world% &b%fugucoords_line%&e]"`（非公開ワールド座標秘匿ルール準拠）。
  - コマンド入力補完 `Commands`: `Enabled: true`、`Format: "[{Command}]"`（`CommandsDisplay` 内部正規表現が先頭 `/` を必須判定するため `[/guide]` 等に一致）、`Text: "&b[&e{Command}&b]"`、`Action: SUGGEST_COMMAND`、`HoverMessage: ["&eクリックでコマンドを入力欄に補完"]`。
  - 日本語システム文面: `PlaceholderCooldown: "&c{Keyword} はあと &e{Time} &c待ってから使用できます。"`、`UniversalCooldown: "&cキーワードの連続使用はあと &e{Time} &c待ってください。"`、`InvExpired: "&cこの共有表示の有効期限（5分）が切れました。"`、`LimitReached: "&c1回の発言で使用できる共有キーワードは3個までです。"` ほか全メッセージを日本語化。
  - Addon Discord スラッシュコマンド: `PlayerList`（`/playerlist`）・`ShareItem`（`/item`）・`ShareInventory`（`/inv`）・`ShareEnderChest`（`/ender`）のみ `Enabled: true`、対象プレイヤー指定を持つ `ShareItem`・`ShareInventory`・`ShareEnderChest` の3種はすべて **`AllowAsOthers: false`**（本人限定；`PlayerList` は対象指定キーなし）、`PlayerInfo`（`/playerinfo`）・`ResourcePack`（`/resourcepack`）は `Enabled: false`。`Resources.Language: ja_jp`、`Options.Updater: false`、`PlayerList.TablistOptions.PlayerFormat: "%fugutab_name%"`、`OrderBy: ["PLAYERNAME"]`、共有文言・GUI題名を日本語化。
- **メンション・通知音・画面演出（1-2 案A）**:
  - IC `Chat`: `AllowMention: true`、`MentionPrefix: "@"`、`MentionCooldown: 10`、`DisableHere: true`、`DisableEveryone: true`、`MentionedSound: BLOCK_NOTE_BLOCK_BELL`。
  - レイド/ハント/ガチャ演出との干渉を防ぐため、`MentionedTitle: ""`、`UnknownPlayerMentionSubtitle: ""`、`UnknownPlayerMentionActionbar: ""`、`KnownPlayerMentionSubtitle: ""`、`KnownPlayerMentionActionbar: ""`、`MentionToast: ""`、`MentionBossBar.Text: ""`（画面演出すべて OFF）。
  - チャット強調のみ `MentionHighlight: "&e{MentionedPlayer}"`、`MentionHighlightOthers: "&e{MentionedPlayer}"`、`MentionHoverText: ["&7{Sender} さんからのメンション"]`。
  - Addon `DiscordMention`: `TranslateMentions: true`、`MentionedSound: BLOCK_NOTE_BLOCK_BELL`、`MentionedTitle: ""`、`DiscordMentionSubtitle: ""`、`DiscordMentionActionbar: ""`、`MentionHighlight: "&e{DiscordMention}"`。
- **FuguDiscordHub・絵文字71件・FuguMediaBridge との5経路競合防止（1-3 案A）**:
  1. `Settings.UsePaperModernChatEvent: false` 維持（`FuguDiscordHub` の `AsyncChatEvent` レンダラと `fugu_emoji:<id>:<alias>` insertion を保護）。
  2. `Player.UsePlayerNameInteraction: false`、`Player.OverrideOriginal.HoverEvent: false`、`Player.OverrideOriginal.ClickEvent: false`、`Player.Hover.Enable: false`、`Player.Click.Enable: false`、`TabCompletion.PlayerNameToolTip.Enabled: false`（ホバー/insertion 上書きと未展開PAPI露出を遮断）。
  3. `Chat.TranslateAltColorCode: ""`、`Settings.FormattingTags.AllowRGBTags: false`、`AllowFontTags: false`、`AdditionalRGBFormats: []`（`#番号`・URL・`:name:` 前後の誤変換を遮断）。
  4. Addon `DiscordAttachments.Convert: false`、`ShowImageUsingMaps: false`（Discord 添付画像は `FuguMediaBridge`＋Companion インラインサムネへ一本化し二重DL/二重表示を遮断）。
  5. Addon `DeathMessage.TranslatedDeathMessage: false`、`DeathMessage.ShowItems: false`、`Advancements.CorrectAdvancementName: false`、`Advancements.ChangeToItemIcon: false`、`Advancements.ShowDescription: false`（`B-194` イベントログ分離との干渉と死亡メッセージキャッシュ蓄積を遮断）。

### 3.2 Maintenance `5.1.1`（2-1: 案A / 2-2: 案A / 2-3: 案A）
- **基本・運用分担（2-3 案A）**:
  - `language: ja`、**`maintenance-enabled: false`**（初期値・検証契約とも厳守）、`active-mode: default`、`active-reason: "定期点検・アップデート作業中"`。
  - `timer-broadcast-for-seconds: [600, 300, 180, 60, 30, 10, 5, 4, 3, 2, 1]`（10分前開始11回告知）、`send-join-notification: true`、`kick-online-players: true`、`commands-on-maintenance-enable: []`、`commands-on-maintenance-disable: []`、`webhook.enabled: false`、`redis.enabled: false`、`update-checks: false`、`config-version: 12`。
  - 通過権限は OP（`maintenance.bypass` / `maintenance.admin`）および `/maintenance add <player>` 個別登録者のみ。`Maintenance`＝入口ログイン遮断・事前告知・MOTD切替、`FuguCore`（`desired-state.json`）＝経済・台帳凍結の独立二段分担。
- **メンテON時キック文面＆`language-ja.yml`（2-1 案A）**:
  - `kickmessage`: `"<color:#E0A838><bold>ふぐサーバー — メンテナンス中</bold></color><br><br><color:#F2F2F2>内容: %REASON%</color><br><color:#B8B4AA>完了までしばらくお待ちください（再開案内は Discord サーバーへ）。</color>"`
  - 同梱 `language-ja.yml` の `<greenINDEX%` タグ破損修正・英語残存行の日本語化を行い `language-version: 5` で同梱。
- **メンテ用2行MOTD・右上人数欄（2-2 案A）**:
  - 通常メンテMOTD: `"<color:#E0A838>◆ ふぐサーバー</color> <color:#707070>|</color> <color:#FF6B6B>現在メンテナンス中です</color><br><color:#B8B4AA>点検・更新作業を行っています。再開までお待ちください</color>"`
  - 終了タイマー稼働中MOTD（`enable-timer-specific-messages: true`）: `"<color:#E0A838>◆ ふぐサーバー</color> <color:#707070>|</color> <color:#FF6B6B>メンテナンス中</color><br><color:#B8B4AA>再開予定まであと</color> <color:#FFAA00>%TIMER%</color> <color:#707070>（Discordで案内中）</color>"`
  - 右上人数欄（16色制限準拠）: 通常 `"<red>メンテ中"` / タイマー時（`enable-timer-specific-message: true`）`"<red>残り <yellow>%TIMER%"`。
  - 右上ホバー（16色制限準拠）: 通常 `"<gold>ふぐサーバー<br><red>ただいまメンテナンス作業中です<br><gray>再開案内は Discord をご確認ください"` / タイマー時 `"<gold>ふぐサーバー<br><red>メンテナンス終了まであと <yellow>%TIMER%<br><gray>再開案内は Discord をご確認ください"`。

### 3.3 MiniMOTD `2.2.5`（3-1: 案A / 3-2: 案A）
- **`main.conf`（Configurate HOCON 形式）**:
  - `motd-enabled=true`、`icon-enabled=true`（`icons/` 空時は `IconManager` が `null` を返し `server-icon.png` を保持）。
  - 1行目（3エントリ共通）: `"<color:#E0A838><bold>ふぐサーバー</bold></color> <color:#707070>|</color> <color:#ECE4D0>Fugu Platform 26.2</color> <color:#8E8E8E>— Companion必須</color>"`
  - 2行目（3パターンランダムローテーション）:
    1. `"<color:#B8B4AA>生活職・グルメ料理・67種釣り・2048Lv鍛造の世界へようこそ</color>"`
    2. `"<color:#B8B4AA>協力ハント＆レイド・看板店・株と市場・ラウンジ稼働中</color>"`
    3. `"<color:#B8B4AA>まずは</color> <color:#FFF4C2>/guide</color> <color:#B8B4AA>と</color> <color:#FFF4C2>/menu</color> <color:#B8B4AA>から今日の冒険をはじめよう</color>"`
  - `player-count-settings`: `max-players-enabled=false`（JAR既定 `true`/`69` を無効化し `server.properties` 実上限 `20` を表示）、`max-players=20`、`disable-player-list-hover=false`、`hide-player-count=false`、`fake-players.fake-players-enabled=false`、`just-x-more-settings.just-x-more-enabled=false`、`allow-exceeding-maximum=false`、`servers=[]`。
  - 優先順（`javap` 実測済み）: `MiniMOTD` は `PaperServerListPingEvent(NORMAL)`、`Maintenance` は `(HIGHEST)` のため、メンテ ON 時のみ自動的に `Maintenance` 側 MOTD・人数表示へ切り替わる。
- **`plugin_settings.conf`**: `update-checker=false`、`proxy-settings.virtual-host-test-mode=false`。

### 3.4 Plan `5.9+build.3945` beta（4-1: 案B / 4-2: 案A）
- **共通設定（匿名化・収集間隔・保持日数）**:
  - `Server.ServerName: "Fugu 26.2"`、`Plugin.Logging.Locale: JA`、`Delete_logs_after_days: 7`、`Plugin.Update_notifications.Check_for_updates: false`、`Notify_about_DEV_releases: false`、`Plugin.Configuration.Allow_proxy_to_manage_settings: false`。
  - `Data_gathering.Geolocations: false`、`Accept_GeoLite2_EULA: false`、`Ping: true`、`Disk_space: true`、`Commands.Log_unknown: false`、`Join_addresses.Enabled: false`、`Filter_out_from_data: []`（GeoIP 外部通信および playit 等の接続先ホスト記録を完全無効化）。
  - `Time.Thresholds`: `AFK_threshold: 3 MINUTES`、`Remove_inactive_player_data_after: 365 DAYS`、`Remove_time_series_data_after: 90 DAYS`、`Remove_ping_data_after: 14 DAYS`、`Remove_disabled_extension_data_after: 2 DAYS`、`Periodic_tasks`: `1 HOURS / 20 MINUTES / 15 MINUTES / 1 MINUTES / 1 HOURS`、`Formatting.Dates.TimeZone: 'server'`。
  - `Webserver`: `Port: 8804`、`Internal_IP: 127.0.0.1`、`Security.CORS.Allow_origin: "http://127.0.0.1:8804"`、`Security.Access_log.Remove_logs_after_days: 14`、`Security.IP_whitelist.Enabled: true`、`Whitelist: ["127.0.0.1", "0:0:0:0:0:0:0:1"]`、`External_Webserver_address: "http://127.0.0.1:8804"`。
- **検証用と実運用用の二層シード（4-1 案B）**:
  1. **検証スロット用** `distribution/configs/b243c/Plan/config.yml`: **`Webserver.Disable_Webserver: true`**（`verify-b243c-external-plugins.ps1` の pre-live 検査および実行中 `8804` 非待受モニターを厳守）。
  2. **実運用 / βサーバー用** `distribution/configs/admin-chat-seeds/Plan/config.yml`: 上記検証用と完全同一の設定から **`Webserver.Disable_Webserver: false`** の1行のみ有効化（`127.0.0.1:8804` ループバックバインド＋IP ホワイトリストで外部非公開のままローカル Web ダッシュボード有効）。

### 3.5 配備範囲・`stage-beta-26.2.ps1` 連携（5-1: 案B）
- `distribution/configs/b243c/{InteractiveChat,InteractiveChatDiscordSrvAddon,Maintenance,MiniMOTD,Plan}/` に5プラグインシードを整備。
- `distribution/configs/admin-chat-seeds/README.md`（構成一覧・手動/自動適用手順・FuguDiscordHub 競合防止と Maintenance/FuguCore 運用分担・Plan ローカル Web 閲覧手順）＋ `distribution/configs/admin-chat-seeds/Plan/config.yml` を整備。
- **初回実機ラン（attempt 1）で判明した2点の技術的補正（最小修正として記録）**:
  1. **`InteractiveChat 2026.1.3.0` の `ProtocolPlatform` 必須要件**: B-243 方針（`ProtocolLib` 見送り・`PacketEvents` 統一）の下、`InteractiveChat.onEnable()`（`InteractiveChat.java:466`）は `ProtocolLib` 不在時に LOOHP 公式 Modrinth Paper 26.2 モジュール **`InteractiveChat-PacketEvents 1.3.2`**（`projectId: ZCj3UtlF` / `versionId: 6enmQZBN` / `size: 76271` / `sha256: ae320b1acca23888fdf40025e9312121facc5372ef95ae02ae182dcc9dfc0713`）と `packetevents` を必須とする。並行 Split の31 JAR 不変条件および `pinDir` 直下フラット走査を壊さないよう、`distribution/artifacts/b243c/b243c-4-bridge/InteractiveChat-PacketEvents-1.3.2.jar` をマニフェスト `runtimeSupportArtifacts` にピン留めし、`InteractiveChat` 選択時に `InteractiveChat-PacketEvents-1.3.2.jar`（および対象スロット未導入時は `packetevents-spigot-2.15.1.jar`）を `runtimeSupportJars` として同伴ステージ・完全復元する。
  2. **`Plan` コマンドの非同期実行仕様とプローブ方式**: `Plan` の `BukkitCommand.onCommand` は全コマンドを `UnscheduledTask.runTaskAsynchronously()` へ委譲して即時 `true` を返すため、同期 RCON（`RemoteConsoleCommandSender`）応答は LuckPerms `lp info` と同様に常に空文字となる（`javap` 実測）。このため同期 RCON プローブは `papi version`・`interactivechat`・`maintenance status` とし、`Plan` は OP ボット `fugubot1` からの `/plan info` 実行による日本語ステータス（`5.9` / `SQLite`）受信＋2ボット間の `[pos]` チャット座標展開（`[座標:`）実測で検証する。
- `distribution/scripts/stage-beta-26.2.ps1` に任意スイッチ **`[switch]$IncludeB243c4`**（既定 OFF）を追加:
  - 未指定時は既存のファイル数・マニフェスト・挙動を1バイトも変えない。
  - `-IncludeB243c4` 指定時は `split == "B-243c-4"` の5 JAR に加え `InteractiveChat-PacketEvents-1.3.2.jar`（および `plugins/` に `packetevents*.jar` が未配置なら `packetevents-spigot-2.15.1.jar`）を size / SHA-256 / SHA-512 検証の上で `plugins/` へコピー。シードは 4 プラグインを `distribution/configs/b243c/<PluginName>/` から、`Plan` と `InteractiveChat-PacketEvents` を `distribution/configs/admin-chat-seeds/` から `Copy-BetaConfigSeed` でコピーし、`ExpectedPluginJarCount`・`fugu-beta-stage.json`・`README.txt` に整合反映する（スクリプト自体は ASCII のみ・PS 5.1 構文エラー 0 を維持）。
- 自動テスト `distribution/scripts/test-b243c4-admin-chat-configs.ps1` を新規作成し、全設定キー・日本語文面・競合防止設定・MiniMOTD `ConfigLoader` 実パース検証・Plan 2シードの単一行差分・`stage-beta-26.2.ps1` ASCII/構文/`-IncludeB243c4` 検証を一括アサートする。

---

## 4. 実行手順

1. 専用 worktree / ブランチ `feat/b243c-4-admin-chat` 隔離＆`fugu-coord.ps1 lane-register`（完了）、本計画書を `IN PROGRESS` に更新（本更新）。
2. `opencode-go/muse-ember-1.1#max` 並列サブエージェント（ファイル非重複2レーン）へ設定シード群・`stage-beta-26.2.ps1 -IncludeB243c4`・自動テスト `test-b243c4-admin-chat-configs.ps1` の実装を委譲。
3. 指揮官による静的・単体・実機検証:
   - `test-b243c4-admin-chat-configs.ps1` ＆ `test-b243c-external-plugins.ps1` PASS
   - `pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-4`（5/5 PASS）
   - `verify-b243c-external-plugins-static.ps1 -Split B-243c-4 -BaselinePluginsDir "$env:LOCALAPPDATA\fugu-verify\slot-2\plugins"` PASS
   - `slot-2` 予約キュー経由で `verify-b243c-external-plugins.ps1 -Slot slot-2 -Split B-243c-4 -EvidenceDir "docs\audits\2026-12-20-b243c-4-evidence"` → **ライブ 2回連続 PASS**・`8804` 非待受・`maintenance-enabled: false`・チャット疎通・Fugu/Via エラー0・SHA-256 完全復元・リース解放。
4. 独立パトロール4体（Read-Only: `opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）で `P0=0 / P1=0` 合格。
5. 監査記録 `docs/audits/2026-12-20-B-243c-4-verification.md` 作成、本計画書を `CLOSED PASS` 化 → コミット → `merge` リース取得＆`check-main-clean` → `main` 統合 → リース解放・`lane-done`・worktree 片付け。

---

## 5. 完了条件

- [x] 5プラグイン実運用準拠シード（`configs/b243c/` 5フォルダ）＋実運用ガイド＆PlanローカルWebシード（`configs/admin-chat-seeds/`）＋`stage-beta-26.2.ps1 -IncludeB243c4`＋単体テスト `test-b243c4-admin-chat-configs.ps1` が実装され全テスト PASS
- [x] `-Split B-243c-4` ピン 5/5（＋`runtimeSupportArtifacts` 1/1）・静的検証 PASS（依存不足0・衝突0）
- [x] `slot-2` ライブ検証 2 回連続 PASS（5プラグイン＋`InteractiveChat-PacketEvents`＋Fugu 回帰、2ボット通常＆`[pos]` チャット疎通、OPボット `/plan info` ＆ RCON `interactivechat`/`maintenance status` プローブ、Fugu/Via エラー0、`8804` 非待受、`maintenance-enabled: false`）
- [x] スロット SHA-256 完全復元（516/516）・外部台帳復元・リース解放
- [x] 独立パトロール4体（Ember×3＋SubQ Savant×1）`P0=0 / P1=0`
- [x] 監査記録・計画 `CLOSED PASS`・`main` 統合・リース解放・`lane-done`・worktree 片付け
- **未検証明記**: 実クライアントでの MOTD/ホバー/チャット共有 GUI 目視、実 Discord チャンネルでの Addon 画像投稿・スラッシュコマンド応答、Plan ローカル Web ダッシュボード（`127.0.0.1:8804`）ブラウザ目視、本番配備（`B-092` ゲート待ち）
