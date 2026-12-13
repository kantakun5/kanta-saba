# B-242e（Wave 5）詳細設計メモ ＆ 4 班並列実装分担表

- **作成日**: 2026-12-13
- **親計画書**: `docs/batches/B-242-FUGU-MAP-UNIFIED-SYSTEM.md`（§3.5, §3.10, §4 `B-242e`, §5.1〜§5.4）
- **作業ブランチ / Worktree**: `feat/b242e-map-chat-dist` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b242e-map-chat-dist`
- **レーン ID**: `ses-b242e-map-chat-dist`
- **対象モジュール**: `fugu-core-api`, `fugu-discord-hub`, `fugu-map`, `fugu-map-gateway`, `distribution`（`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・本番サーバー・`pins.json`・`distribution/resourcepack/**`・`distribution/spikes/lounge-models/**` 非接触）
- **実装体制**: 爆速実装係（`meta/muse-ember-1.1#max`）× 4 並列（ファイル完全非重複・Gradle ビルド＆テストおよび `git commit` は全班完了後に指揮官が一括実行）

---

## 1. 4 班ファイル所有権（完全非重複・絶対厳守）

| 班 | 専任ファイル・ディレクトリ | 接触禁止 |
|---|---|---|
| **班 1（SPI ＆ DiscordHub チャット/絵文字橋渡し）** | `fugu-core-api/src/{main,test}/java/dev/fugu/api/map/MapChatBridgeSpi*.java`, `fugu-discord-hub/**` | `fugu-map/**`, `fugu-map-gateway/**`, `distribution/**`, `docs/**` |
| **班 2（`fugu-map` Paper 双方向チャット・絵文字同期・全経路ウィスパー結合）** | `fugu-map/**` | `fugu-core-api/**`, `fugu-discord-hub/**`, `fugu-map-gateway/**`, `distribution/**`, `docs/**` |
| **班 3（`fugu-map-gateway` Java バックエンド ＆ Web 絵文字ピッカー/チャット/ウィスパー UI）** | `fugu-map-gateway/**` | `fugu-core-api/**`, `fugu-discord-hub/**`, `fugu-map/**`, `distribution/**`, `docs/**` |
| **班 4（配布・検証スクリプト・Cloudflare 例・2-Bot＆Playwright 総合シナリオ・B-221 フック仕様書）** | `distribution/patchnotes-site/cloudflare/config.yml.example`, `distribution/scripts/verify-slots-init.ps1`, `distribution/scripts/stage-prod-26.2.ps1`, `distribution/scripts/start-map-gateway.ps1`, `distribution/scripts/live-test.ps1`, `distribution/scripts/real-client-test.ps1`, `distribution/live-test/scenarios/b242-fugu-map.mjs`, `docs/ops/B-242-MAP-GATEWAY-B221-HOOKS.md` | Java モジュール全般、`distribution/resourcepack/**`, `distribution/spikes/lounge-models/**`, `pins.json`, `docs/STATUS.md`, `docs/NEXT-CONTEXT.md`, 本番サーバー |

---

## 2. 班間固定インターフェース＆ワイヤ契約（全 4 班完全統一必須）

### 2.1 `fugu-core-api`: `dev.fugu.api.map.MapChatBridgeSpi`（班 1 定義・実装 → 班 2 参照）

純 Java（Paper/Bukkit/JDA 非依存）。以下の正確なシグネチャで新設する：

```java
package dev.fugu.api.map;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

public interface MapChatBridgeSpi {
    Pattern EMOJI_ID_PATTERN = Pattern.compile("^\\d{17,20}$");
    Pattern EMOJI_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9_]{2,32}$");

    String SOURCE_MC = "MC";
    String SOURCE_DISCORD = "DISCORD";
    String SOURCE_WEB = "WEB";

    record EmojiMeta(String id, String name, String alias, boolean animated) {
        public EmojiMeta {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            if (!EMOJI_ID_PATTERN.matcher(id).matches()) {
                throw new IllegalArgumentException("invalid emoji id");
            }
            if (!EMOJI_NAME_PATTERN.matcher(name).matches()) {
                throw new IllegalArgumentException("invalid emoji name");
            }
            alias = (alias == null || alias.isBlank()) ? name : alias;
            if (!EMOJI_NAME_PATTERN.matcher(alias).matches()) {
                throw new IllegalArgumentException("invalid emoji alias");
            }
        }
    }

    record ChatRelayEvent(String source, UUID senderUuid, String senderName, String message, long timestampMs) {
        public ChatRelayEvent {
            source = (source == null || source.isBlank()) ? SOURCE_MC : source;
            senderName = senderName == null ? "" : senderName;
            message = message == null ? "" : message;
        }
    }

    record WebChatSendResult(boolean accepted, String errorCode, String renderedMessage) {
        public WebChatSendResult {
            errorCode = errorCode == null ? "" : errorCode;
            renderedMessage = renderedMessage == null ? "" : renderedMessage;
        }

        public static WebChatSendResult ok(String renderedMessage) {
            return new WebChatSendResult(true, "", renderedMessage);
        }

        public static WebChatSendResult rejected(String errorCode) {
            return new WebChatSendResult(false, errorCode == null || errorCode.isBlank() ? "chat_rejected" : errorCode, "");
        }
    }

    @FunctionalInterface
    interface ChatRelayListener {
        void onChatRelayed(ChatRelayEvent event);
    }

    @FunctionalInterface
    interface EmojiCatalogListener {
        void onEmojiCatalogUpdated(String catalogVersion, List<EmojiMeta> entries);
    }

    List<EmojiMeta> snapshotAllEmojis();

    List<EmojiMeta> snapshotUsableEmojisFor(UUID mcUuid);

    String emojiCatalogVersion();

    boolean isMutedForChat(UUID mcUuid);

    WebChatSendResult sendFromWeb(UUID senderUuid, String senderName, String rawMessage, long nowMs);

    void addChatRelayListener(ChatRelayListener listener);

    void removeChatRelayListener(ChatRelayListener listener);

    void addEmojiCatalogListener(EmojiCatalogListener listener);

    void removeEmojiCatalogListener(EmojiCatalogListener listener);
}
```

#### 班 1 実装詳細契約（`fugu-discord-hub`）
- `DiscordSrvPresenceLookup`: `Optional<Boolean> checkMemberTimedOut(String discordUserId, String targetGuildId)` をリフレクション安全追加（`Member#isTimedOut()` を優先、`getTimeOutEnd()` フォールバック。JDA 未接続・取得失敗・不正 ID 時は `Optional.empty()`、ログに Snowflake を出さない）。
- `DiscordHubMapChatBridge implements MapChatBridgeSpi` を `dev.fugu.discord.hub.chat` へ新設し、`FuguDiscordHubPlugin` の `onEnable()` で `ServicesManager.register(MapChatBridgeSpi.class, ..., ServicePriority.Normal)` 登録、`onDisable()` で解除する。
- `sendFromWeb(UUID senderUuid, String senderName, String rawMessage, long nowMs)` の厳密な安全処理順：
  1. 制御文字・`§x(§[0-9a-fA-F]){6}`・`§.`・`&[0-9a-fA-Fk-oK-OrR]` 装飾除去、CR/LF→空白、トリム、最大 256 文字切詰（空なら `rejected("empty_message")`）。送信者名も同様にサニタイズ（最大 32 文字、空なら `"?"`）。
  2. ミュート＆BAN 判定：`isMutedForChat(senderUuid)`（Paper `ProfileBanList` / `FuguIdentityLookupService.isMinecraftBanned` ∪ Discord `checkMemberTimedOut` ∪ `config.yml` `map-chat.muted-uuids` / `map-chat.muted-discord-ids`）が `true` なら BAN 時は `rejected("sender_banned")`、ミュート時は `rejected("sender_muted")`。
  3. トークンバケット（バースト 3・5 通/10 秒・上限 10,000 エントリ＆アイドル退避）超過時は `rejected("rate_limited")`。
  4. **`EmojiCatalog.canUse` サーバー側強制**：送信者 `senderUuid` の `memberRoleIds` と `linked` 状態を取得し、本文中の `<a?:name:id>` および `:alias:` を検査。
     - `EmojiCatalog` に存在しかつ `canUse(entry, roles, linked) == true` なカスタム絵文字のみ許可し、Web/Discord 表現では `<(a?):name:id>`、MC 表現では `LinkedChatFormatter.formatMessageWithEmojis`（`fugu_emoji:id:alias` insertion 付き）へ展開。
     - 未登録 ID または `canUse == false` のカスタム絵文字タグ `<a?:name:id>` はプレーン `:name:` へ無害降格（ロール制限バイパス完全封鎖）。
  5. **MC 配信（`Component.text(...)` のみ・`dispatchCommand` 禁止）**：`[Web] `（灰色/金色固定コンポーネント）＋`senderName`＋`: `＋絵文字展開済み本文を `Bukkit.broadcast(component)` で配信、`chatSound.notifyOthers(senderUuid, ...)`、`PublicChatSink` へ `"web"` 記録（`AsyncChatEvent` は発火しないため DiscordSRV による MC→Discord 重複転送は 0 回）。
  6. **Discord 配信（ループ防止＋`allowedMentions=[]`＋Markdown 無害化）**：
     - JDA 経由で DiscordSRV メインチャットチャンネル（`DiscordSRV.getPlugin().getMainTextChannel()`）へ非同期送信（`sendMessage(discordLine).allowedMentions(Collections.emptyList()).queue(msg -> emojiBridge.markMessageSeen(msg.getId()), ...)`）。
     - 送信前に `senderName` と本文テキスト部分（許可済み `<a?:name:id>` タグ以外）の Discord メンション（`@everyone`/`@here`/`<@...>`)・Markdown 制御文字（``\ * _ ~ ` | >``）を無害化し、`[Web] <escapedName>: <escapedBody>` として送信。
     - `DiscordSrvEmojiBridge` は `bot == true` かつ `seenMessageIds` に登録済みメッセージ ID を無視するため、Discord→MC→Web ループは原理的に発生しない。
     - DiscordSRV 未接続／テスト環境時は Discord 送信を無害スキップし、MC＋Web 配信は正常完了する。
  7. 全 `ChatRelayListener` へ `ChatRelayEvent(SOURCE_WEB, senderUuid, safeSenderName, webRendered, nowMs)` を例外隔離で通知し、`WebChatSendResult.ok(webRendered)` を返す。
- **MC→Web / Discord→Web 転送（ループ 0 保証）**：
  - `MinecraftChatListener.recordAndNotify`: MC チャット確定時（`PublicChat.keep(raw)` 通過かつ 200ms デデュプ済み）に、送信者ロールに基づく `EmojiCatalog.canUse` 適用済みテキスト（許可 `:alias:` を `<a?:name:id>` 化、メンション無害化）を `ChatRelayListener` へ `SOURCE_MC` 通知。
  - `DiscordSrvEmojiBridge.recordDiscordToGame`: Discord メッセージ受信確定時（`seenMessageIds` 重複除外＆`bot` 除外＆`voiceChannel` 除外済み）に、ギルド登録済み `<a?:name:id>` のみ保持＋未登録タグは `:name:` 化＋制御文字除去したテキストを `ChatRelayListener` へ `SOURCE_DISCORD` 通知。
  - `/fugudiscord inject <user> <msg>` 実行経路（`chatBridge` リスナー）でも同様に `ChatRelayListener` へ `SOURCE_DISCORD` 通知（隔離スロット実機検証用）。
  - `emojiCatalog` 更新時（`refreshEmojiCatalog` / `handleInjectEmoji`）に全 `EmojiCatalogListener` へ即時通知。

---

### 2.2 Paper ↔ Gateway ワイヤ契約（FMG1 `DELTA_STATE` ＆ `RPC_REQUEST/RPC_RESPONSE`・班 2 ⇔ 班 3 完全統一）

既存の `GatewayPayloadCodec` / `GatewayPayloadWire`（`MAX_FIELDS = 256`, `MAX_FIELD_BYTES = 16_384`）および `FULL_SYNC` v2 フォーマットは **一切破壊しない**（完全後方互換）。

#### (A) Paper → Gateway リアルタイムプッシュ（`FMG1 DELTA_STATE` + `GatewayPayloadCodec.encodeFields`）

1. **チャット配信（`_kind = "chat"`）**
   - `_kind`: `"chat"`
   - `source`: `"MC"` | `"DISCORD"` | `"WEB"`
   - `senderName`: サニタイズ済み送信者名
   - `message`: サニタイズ済み本文（許可済み Discord カスタム絵文字は `<:name:id>` または `<a:name:id>` 形式）
   - `timestampMs`: epoch ms 文字列
2. **絵文字カタログ同期（`_kind = "emoji_catalog"`）**
   - `_kind`: `"emoji_catalog"`
   - `version`: カタログ版文字列（例: `"empty"` または sha256/ハッシュ）
   - `chunkCount`: `"0"`〜`"16"`
   - `chunk.0`, `chunk.1`, ...: 各チャンク最大 `12_000` UTF-8 バイト以内、1 エントリ `"<id>:<name>:<alias>:<0|1>"` を `;` 区切りで連結（`id`=`\d{17,20}`, `name`/`alias`=`[A-Za-z0-9_]{2,32}` のため区切り衝突ゼロ、`MAX_FIELDS=256` と `MAX_FIELD_BYTES=16384` に余裕をもって収まる）。

#### (B) Gateway → Paper RPC（`FMG1 RPC_REQUEST` / `RPC_RESPONSE`）

1. **`chat.fromWeb`**（既存メソッド拡張）
   - 入力: `senderUuid`, `senderName`, `message`
   - 出力: `ok` (`"true"`|`"false"`), `error` (`""`|`"empty_message"`|`"rate_limited"`|`"sender_muted"`|`"sender_banned"`|`"chat_unavailable"`), `renderedMessage`
2. **`chat.emojis`**（新規メソッド）
   - 入力: `viewerUuid`（任意。空または省略時は全ギルド絵文字のみ）
   - 出力:
     - `ok`: `"true"`
     - `version`: カタログ版
     - `all.chunkCount` + `all.chunk.0..N`: 全ギルド絵文字（`EmojiProxy` allowlist 用、`<id>:<name>:<alias>:<0|1>` の `;` 区切り）
     - `usable.chunkCount` + `usable.chunk.0..N`: `viewerUuid` が `EmojiCatalog.canUse` を満たす絵文字のみ（Web 絵文字ピッカー用、同一形式）
3. **`whisper.fromWeb`**（既存メソッド継続・ミュート連携補強）
   - 入力: `senderUuid`, `senderName`, `targetName`, `targetUuid`（任意）, `message`
   - 出力: `ok`, `status` (`DELIVERED`|`TARGET_NOT_FOUND`|`SELECTOR_REJECTED`|`RATE_LIMITED`|`EMPTY_MESSAGE`|`INVALID_TARGET`|`SENDER_BANNED`|`SENDER_MUTED`), `deliveredMc`, `deliveredWeb`, `webOnlyNotice`, `targetName`, `error`
4. **`whisper.replyFromWeb`**（新規メソッド：Web 側 `/r` 相当の直近相手返信）
   - 入力: `senderUuid`, `senderName`, `message`
   - 出力: `whisper.fromWeb` と同一
5. **`web.viewers`**（既存メソッド継続）
   - Web 側 `/map/api/whisper/targets` が Paper `web.viewers` ∪ `worldState` オンラインアクター名をマージして宛先候補を返す。

#### (C) Gateway ↔ Browser HTTP / WS 契約（班 3）

- **HTTP 新設/整理**：
  - `GET /map/api/emojis`（認証必須）：Paper `chat.emojis(viewerUuid=session.mcUuid)` を呼び `{ok:true, version, emojis:[{id, name, alias, animated}]}` を返却（Fail-Closed：Paper 不在時は `{ok:true, version:"", emojis:[]}`）。
  - `GET /map/api/whisper/targets`（認証必須）：`{ok:true, targets:[{name, onlineMc, viewingWeb}]}`（MC オンライン ∪ 認証済み Web 閲覧中メンバーを統合・本人除外または明示、ソート済み）。
  - `POST /map/api/chat`：CSRF 3 ヘッダ必須。`rate_limited` → HTTP `429`、`sender_muted`/`sender_banned` → HTTP `403`、`empty_message` → HTTP `400`、`chat_unavailable` → HTTP `503`、成功 → HTTP `200`。
  - `POST /map/api/whisper`：CSRF 3 ヘッダ必須。`reply: true`（または `targetName` 省略＋`reply: true`）なら `whisper.replyFromWeb`、それ以外は `whisper.fromWeb` を呼出。`RATE_LIMITED` → `429`、`SENDER_BANNED`/`SENDER_MUTED` → `403`、`TARGET_NOT_FOUND` → `404`、`SELECTOR_REJECTED`/`EMPTY_MESSAGE`/`NO_RECENT_CONVERSATION`/`INVALID_TARGET` → `400`、成功 → `200`。
- **WS JSON（GW → Browser）**：
  - `{"type":"chat","source":"MC|DISCORD|WEB","senderName":"...","message":"...","timestampMs":...}`
  - `{"type":"emoji_catalog","version":"..."}`
  - `{"type":"whisper","fromName":"...","message":"..."}`（既存維持）
  - `state` スナップショットへ `recentChats: [...]`（直近最大 50 件）を追加。
- **Web UI 要件（`index.html`, `app.js`, `map.css`）**：
  - `innerHTML`・`outerHTML`・`insertAdjacentHTML`・インライン `<script>`・インライン `style=` **全面禁止**（CSP 厳守）。
  - チャット入力欄横に絵文字ピッカーボタン（`#btn-emoji-picker`）＆ポップオーバー（`#emoji-picker-popover`・検索入力 `#emoji-search`・グリッド `#emoji-grid`）を新設。`/map/api/emojis` の利用可能絵文字を表示し、クリックで `:alias:` を入力欄へ挿入。
  - チャットログ内の `<a?:name:id>` を `<img>`（`src="/map/api/emojis/{id}"`, `alt=":name:"`, `onerror` 時はテキストノード `:name:` へ置換）として安全レンダリング。`[MC]`/`[Discord]`/`[Web]` ソースバッジ表示。
  - ウィスパー宛先 `<datalist id="whisper-target-list">` へ `/map/api/whisper/targets` を自動同期。プレイヤー行に「囁き」クイックボタン、受信ウィスパー行に「返信」ボタンを追加。`webOnlyNotice=true` 時は `[Web閲覧中へ送信]` バッジ表示。

---

### 2.3 配布・検証スクリプト＆スロットポート契約（班 4）

- **スロット別ポート割当表（`B-242` §3.4 厳守）**：
  - 本番 / `slot-1`: Map Gateway Public `127.0.0.1:8789` / Paper Internal `127.0.0.1:8790`
  - `slot-2`: Map Gateway Public `127.0.0.1:8889` / Paper Internal `127.0.0.1:8890`
  - `slot-3`: Map Gateway Public `127.0.0.1:8989` / Paper Internal `127.0.0.1:8990`
- **`distribution/patchnotes-site/cloudflare/config.yml.example`**：
  - `8780` 直前へ `knt5.com` と `www.knt5.com` の対称 2 エントリ（`path: '^/map(/.*)?$'` → `service: http://127.0.0.1:8789`）を追記。
- **`distribution/scripts/verify-slots-init.ps1`**：
  - `$slotConfigMap` へ `MapGatewayPublicPort` (`8889`/`8989`)・`MapGatewayInternalPort` (`8890`/`8990`) を追加し、`plugins\FuguMap\config.yml` の `gateway.internal-port` および `map-gateway\map-gateway.properties`（存在時）を更新。
- **`distribution/scripts/stage-prod-26.2.ps1`（4 箇所正確対応）**：
  1. `$StageNext` ビルドタスクへ `:fugu-map:jar`, `:fugu-map-gateway:jar` 追加、`$nextJars` へ `FuguMap.jar` 追加。
  2. 非 `-StageNext` 削除リストへ `FuguMap.jar` 追加。
  3. `$StageNext` 内で `map-gateway/FuguMapGateway.jar` ＋ `start-map-gateway.bat` ＋ `map-gateway.secret.example` / `discord-oauth.secret.example` / `cookie-signing.secret.example` を配置（既存秘密ファイルは上書きしない・秘密内容非出力・`plugins/FuguMap/map-gateway.secret` とのペア確認ガイドのみ警告出力）。
  4. SHA-256 マニフェスト `$extra` へ `map-gateway\FuguMapGateway.jar` を追加。
- **`distribution/scripts/start-map-gateway.ps1`（新設）**＋**`docs/ops/B-242-MAP-GATEWAY-B221-HOOKS.md`（新設）**：
  - `B-221` の `watchdog-prod.ps1` / `prod-preflight-check.ps1` は現 `main` 未存在のため、`B-242` §3.1/§4 分岐契約に従い単独運用スクリプト（`start|stop|status`、ユーザー範囲既定、スロットポート自動解決、秘密非出力、`production` Fail-Closed チェック）と `B-221` 統合フック仕様書を配置。
- **`distribution/scripts/live-test.ps1`** / **`distribution/scripts/real-client-test.ps1`**：
  - `b242-fugu-map`（`live-test.ps1`）および `fugu-map-ui`（`real-client-test.ps1`）実行時のみ、Paper 起動後にスロット対応ポート（`slot-1: 8789/8790`, `slot-2: 8889/8890`, `slot-3: 8989/8990`）で `FuguMapGateway.jar`（`--allow-dev-mock-auth true --dev-mock-token <csprng> --public-origin http://127.0.0.1:<pubPort> --map-gateway-secret-file <target>\plugins\FuguMap\map-gateway.secret --data-dir <tempDir> --deployment-id dev`）を自動起動し、`/map/health` の `paperConnected: true` を待機してからテストへ渡し、`finally` で確実にプロセス停止・ログ回収（`*.mapgw.log`）・一時 `data-dir` 清掃を行う（既存シナリオには一切影響ゼロ、`FuguMap/config.yml` は一時ポート上書きする場合も SHA-256 バイト一致復元）。
- **`distribution/live-test/scenarios/b242-fugu-map.mjs`（新設）**：
  - 2-Bot（`fugubot1`, `fugubot2`）＋ `FuguMapGateway` 実 HTTP/WS ＋ Playwright Chromium により、パーティ・位置可視性・個人ピン・死亡 3 状態・イベント・絵文字同期・双方向チャット・全経路ウィスパー・実ブラウザ 4 カット（未認証/拒否ゲート、3D/2D 切替＆Nether スライス、1P/3P 視点＆`pov_revoked`＆Jukebox、絵文字ピッカー＆チャット/ウィスパー）を E2E 検証し、スクリーンショットを証跡ディレクトリへ保存する。

---

## 3. 品質ゲート（完了条件）

1. 変更 4 モジュール（`:fugu-core-api:test`, `:fugu-discord-hub:test`, `:fugu-map:test`, `:fugu-map-gateway:test`）および JAR ビルド（`--rerun-tasks --no-daemon`）100% PASS。
2. 独立 Read-Only パトロール（複数班並列・難所 Xhigh）にて **`P0=0 / P1=0`**。
3. `fugu-coord.ps1` 予約キュー経由で隔離検証スロット（`slot-2` / `slot-3`）にて `live-test.ps1 -Scenario b242-fugu-map` を **2 回連続 PASS**（`fuguVia=0`、実ブラウザ Playwright 4 カット＋コンソール/JS エラー 0 確認）。
4. 独立マルチモーダル Visual QA にて実ブラウザ 4 カット **`P0=0 / P1=0`**。
5. 未実施事項の明記：`B-242c`（Companion ミニマップ/全体マップ/HUD エディタ・実クライアント OpenGL カット 1〜3）は別 Wave 対象・未検証として明記する。
