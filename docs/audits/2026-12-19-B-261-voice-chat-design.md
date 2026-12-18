# B-261 設計メモ: チャット ボイスメッセージ（MC↔Discord 双方向）

- 日付: 2026-12-19
- 基準 main: `12324875` / worktree `b261-chat-voice-messages`（branch `feat/b261-chat-voice-messages`）
- 計画書: [B-261-CHAT-VOICE-MESSAGES.md](../batches/B-261-CHAT-VOICE-MESSAGES.md)
- 本書は実装担当（L1〜L4）とパトロールの契約正本。数値・仕様は 2026-12-19 のユーザー確認済み。

---

## 1. 確定仕様（要約）

| 項目 | 値 |
|---|---|
| 送受信 | MC↔Discord 双方向（既存の連携チャンネル） |
| 録音UI | チャット画面のボタン → 録音 → 停止 → プレビュー（再生/送信/破棄） |
| 最大録音 | 30 秒（到達で自動停止） |
| 形式 | Ogg/Opus モノラル 48kHz（目安 32kbps）、波形コメント埋込 |
| 再生 | クリックした本人のみ・自動再生なし・停止可・切断/移動で停止 |
| Discord 投稿 | 本物のボイスメッセージ優先、拒否/非対応時は通常音声添付へフォールバック |
| 保存 | MediaGateway 7 日（604800 秒）→ 期限切れ表示 |
| レート | MC 送信: 1 人 10 秒間隔のみ（1 日上限なし）。Discord→MC: 1 チャンネル 10 秒間隔。全プレイヤー送信可 |
| 画面クローズ | 録音中・プレビュー中は破棄 |
| Discord 検証 | 既存連携チャンネルへテスト投稿 OK（事後削除） |

---

## 2. 現行コード調査（接続点）

### 2.1 `fugu-media-gateway`
- `MediaGatewayMain.java`
  - `/v1/upload`（L1346〜1422）: Bearer `media-upload` トークン → `uploadGate`（subject レート）→ `assets.consumeJti` → `InspectService.inspect` → `assets.put(raw, mime, subject)`。画像限定（magic png/jpeg/gif/webp）。
  - `/v1/inspect`（L1313〜1344）: 制御シークレットで inspect のみ。
  - `/v1/assets/...`（L1423〜1573）: `bytes`（Bearer read token → `GatewayActions.previewBytes`、画像は PNG プレビュー/アニメ）、`read-token`（制御シークレット、`GatewayActions.readToken`）、`meta`（必要なら `sub`/`expires` を信頼シークレット時のみ返す）、`DELETE`。
  - `/v1/discord/import`（L1582〜1610）: 制御シークレット + `{url,sub}` → `GatewayActions.importUrl`（Discord CDN 許可ホスト限定、`DiscordCdnFetcher`、inspect、`assets.put`、readToken 発行）。
  - `/v1/discord/post`（L1702〜1803）: 制御シークレット + `{assetId,caption}` → `discord.enabled()` 確認 → `discordPostGate` → `assets.readBytes` → `DiscordWebhookPoster.post`（multipart: `payload_json` content + `files[0]`）→ `messageUrl`/`attachmentUrl` 返却。
- `InspectService.java`: magic による画像 MIME 判定、`DEFAULT_MAX_BYTES=2MB`、宣言 Content-Type 一致検査。
- `AssetStore.java`: 単一 `assetTtlSeconds`（既定 3600）、拡張子 map（png/jpg/gif/webp）、`reloadFromDisk()` は拡張子から MIME 復元、`put` は全体/対象クォータ（既定 32MB subject）、`goneReason` で期限切れ削除・tombstone、JTI 永続化。
- `DiscordWebhookPoster.java`: `post(body, filename, contentType, caption)` が multipart を組んで `webhook?wait=true` に POST。`payload_json` は content のみ、ファイルは `files[0]`。応答 JSON から `messageUrl` と `attachmentUrl` を抽出。
- `GatewayActions.java`: `importUrl` / `readToken` / `previewBytes`（read token 消費→画像プレビュー）。`READ_AUDIENCE="media-read"`。
- 参考テスト: `src/test` の `MediaGatewayTest` / `MediaGatewayViewEndpointTest` / `MediaGatewayWave4SafetyTest` 等。

### 2.2 `fugu-media-bridge`
- `FuguMediaBridgePlugin.java`: 各 `RateGate`（inbound 3/10s、show 3/10s、discord 8/10s、complete 5/10s）、`MediaOfferFrame`/`MediaConfigFrame` outgoing channel 登録、`DiscordSrvImageHooks.subscribe`、`sendMediaConfig`（grant 発行＋config frame）、`announce`（画像 offer を `ImageChat.component` で broadcast）。
- `DiscordSrvImageHooks.java`: DiscordSRV `api.subscribe` の単一リスナー。`DiscordGuildMessageReceivedEvent` → `DiscordAttachmentFilter.select` → `DiscordImageOffers.offer`（メインスレッドへ戻す）。
- `MediaCommand.java`: `/media status|token|session|complete|info|discord|forget|inbound|show`。`complete` は Gateway `assetMetaAsync` で所有確認（`MediaOwnership.owns`）→ `AssetRegistry.note` → `ImageChat.component` broadcast。`discord` は所有確認後 `client.discordPostAsync(assetId, "MC:"+name)` → `SelfPostTracker.recordCaption/recordUrl`。
- `ImageShowCommands.java` + `MediaOfferFrame.java`: `/media show <offerId|assetId>` → `client.readTokenAsync(assetId, playerUuid)` → `MediaOfferFrame`（magic `FMDA`, v1: assetId/mime/byteLength/readToken/gatewayUrl）を `player.sendPluginMessage`。`hasMediaCompanion(player)` は `fugu:media_offer` を listen しているか。
- `GatewayClient.java`: `issueGrant(playerId)`, `assetMetaAsync`, `discordPostAsync`, `importDiscordAsync(url, subject)`, `readTokenAsync(assetId, subject)`, `syncEmojiCatalogAsync` 等。
- `SelfPostTracker.java`: 直近 Webhook 投稿の caption / attachment URL を TTL 60 秒記憶。
- `FuguMediaBridgePlugin.getConfig()`（`config.yml`）: `discord-listen`, `offer-ttl-seconds` 等。
- 注意: `isDiscordSubscribed()` は購読済み判定。音声受信も同じ単一リスナーに追加する（二重購読禁止）。

### 2.3 `fugu-companion-client`
- `media/`: `MediaUploadClient`（`issueToken(subject, grant)`, `uploadBytes(bearerToken, body, contentType)`）、`MediaGatewayState`（serverGateway/serverGrant/localServer/localGateway）、`MediaGatewaySetting.uploadOrder(...)`、`MediaSessionParse`。
- `emoji/EmojiPickerLayout.java`: `chatEmojiButtonRect(screenWidth, screenHeight)` が既存絵文字ボタン矩形（`CHAT_BUTTON_WIDTH=22`, `CHAT_BUTTON_HEIGHT=12`）、`chatInputWidth(screenWidth)`。
- 純 Java（Minecraft 非依存）。`build.gradle.kts` は `fugu-companion-bridge` / `fugu-contracts` / `fugu-map-core` に依存（`concentus` は未依存 → 追加必要）。

### 2.4 `fugu-companion-fabric`
- `build.gradle.kts`: `implementation(project(":fugu-jukebox-core"))`＋`include`、`implementation("io.github.jaredmdobson:concentus:1.0.2")`＋`include` 済み。`clientBot` sourceSet あり、`fugu.bot.scenario` で `FuguClientBotMod` がシナリオ登録をディスパッチ。
- `client/mixin/ChatScreenMixin.java`: `init`/`setInitialFocus`/`removed`/`onEdited`/`keyPressed`/`mouseScrolled`/`mouseClicked`/`extractRenderState`/`handleComponentClicked` にフックし `ChatEmojiUi` へ委譲。`fugu$thumbClick` で `InlineThumbs.interceptClick`。
- `client/ChatEmojiUi.java`: 絵文字ピッカー/ボタンの描画・クリック・スクロール・キー処理。`EmojiPickerLayout` の矩形を使用。`McGuiChrome`/`McUiPalette` 使用。
- `client/InlineThumbs.java`: サムネ表示、`onOffer`（`fugu:media_offer`受信）、`interceptClick`、`swallowStatus` 等。
- `client/MediaPreviewNetworking.java`: `fugu:media_offer` の `PayloadTypeRegistry.clientboundPlay().register` と `ClientPlayNetworking.registerGlobalReceiver` パターン。
- `main/.../media/MediaPreviewClient.java`: Gateway URL 検証（`rejectGateway`）、assetId 検証（UUID 正規形）、`fetchWithFallback`（Bearer read token、`/v1/assets/{id}/bytes`、リトライ規則）。
- `main/.../media/MediaOfferDecoder.java`: `FMDA` v1 デコーダ（サーバー `MediaOfferFrame` と一致必須）。
- `client/jukebox/JukeboxAudioEngine.java`: LWJGL OpenAL（`AL10`/`AL11`/`ALC10`）によるストリーミング再生、`OggOpusDecoder`（48kHz 出力）利用。ボイス再生はこの最小サブセット（専用ソース、EQ 不要）を参考にする。
- `FuguCompanionClient.java`: キー処理、`runCommand(client, "media complete <id>")` 等。画像アップロードは `issueToken`→`uploadBytes`→`/media complete`→`/media discord`。音声はこのパターンを踏襲し、`media voice <assetId>` を1回実行。
- `clientBot`: 既存シナリオ例 `LifeSlice1UiBotScenario` / `DiscordEmojiBotScenario` / `TabOverhaulUiBotScenario`。`FuguClientBotMod.onInitializeClient` で `scenario.equals(...)` 登録。`FrameCaptureRecorder` あり。

### 2.5 `distribution`
- `real-client-test.ps1`: `$PeerScenarioMap`、タイムアウト分岐（`b245b-slice1-ui` 等）、`$prepCmds`、`New-ClientBotArgFile` で `-Dfugu.bot.*` を渡す。新シナリオは `$Scenario -eq "chat-voice-ui"` の分岐追加が必要。
- `live-test.ps1`: `scenarios/<Scenario>.mjs` を実行。`ctx.bots`, `ctx.log`, `ctx.step`, `ctx.shot`, `ctx.rcon` 等（既存 `discord-image.mjs` / `b245b-life-slice2a.mjs` 参照）。
- 検証スロットには `plugins/DiscordSRV`, `FuguDiscordHub`, `FuguMediaBridge`, `media-gateway/{FuguMediaGateway.jar,start-gateway.bat,media-gateway.secret,discord-webhook.url}` が存在。**秘密は表示しない**。

---

## 3. 全体フロー

### 3.1 MC → Discord
1. プレイヤーがチャット画面のボイスボタンをクリック → 録音（48kHz mono PCM 取得、20ms フレームで Opus エンコード、30 秒で自動停止）。
2. 停止 → プレビュー（クライアント内でデコード再生可）。「送信」で：
   - 既存 `MediaGatewayState.serverGateway/serverGrant` から `MediaUploadClient.issueToken(subject, grant)` → `/v1/upload` に `Content-Type: audio/ogg`・Ogg バイトを POST。
   - 成功（`assetId`）後、`runCommand(client, "media voice " + assetId)` を実行。失敗時は日本語通知（プレビューは保持して再送可、または破棄）。
3. Paper `FuguMediaBridgePlugin` の `/media voice <assetId>`:
   - `voice-enabled` 確認、player の 10 秒クールダウン、`GatewayClient.assetMetaAsync` で mime が `audio/ogg`・期限有効・`MediaOwnership.owns(sub, playerUuid)` を確認。
   - `client.discordPostAsync(assetId, "MC:"+playerName)` を実行（Gateway がボイスメッセージ投稿を試行・フォールバック）。
   - 結果: 成功なら `SelfPostTracker` に caption と attachmentUrl を記録し、`[ボイス] <playerName> ▶ <m:ss>` 行を `Bukkit.broadcast(..., "fugu.media.use")`。Discord 未設定/失敗時は送信者へ理由を日本語通知し、MC 内配信は行う（`AssetRegistry.note` で所有登録）。
   - 所有外・mime 不正・期限切れ・サイズ/長さ超過は拒否し、チャット行を出さない。
4. Gateway `/v1/discord/post`（mime が音声）:
   - 音声ボイスメッセージ multipart を `DiscordWebhookPoster` で送信（§4.2）。
   - Discord が 400 等でボイスメッセージ形式を拒否した場合は通常の音声添付（`payload_json` content + `files[0]`）で 1 回だけ再試行。結果 JSON に `voiceMessage: true/false` を含める。

### 3.2 Discord → MC
1. `DiscordSrvImageHooks.Listener.onDiscordMessage`（既存単一購読）で、連携チャンネル（既存 `linked()` 判定）のメッセージ添付から音声（contentType `audio/*` または `.ogg/.opus` 拡張子）を選定。Webhook 自投稿（`SelfPostTracker.hasRecentCaption` / 音声は `MC:` caption 一致）は除外。
2. 1 チャンネル 10 秒ゲート（`voice-inbound-cooldown-seconds`）。Gateway `POST /v1/discord/import`（`{url, sub:"discord-voice"}` 等）を非同期呼び出し。
3. 成功応答（`assetId`, `durationMs`, `mime`, `bytes`）をメインスレッドへ戻し、`[ボイス] <Discord表示名> ▶ <m:ss>` を broadcast。失敗はログのみ（URL・秘密は出さない）。
4. 自 Webhook 投稿の echo は 1. の除外で抑止。DiscordSRV 自身の添付 relay と重複する場合は、実機で確認し可能なら `DiscordAttachmentFilter` 相当の除外/文言整理で二重行を避ける（無理に DiscordSRV 本体へ手を入れない）。

### 3.3 クリック再生（MC 内）
1. チャット行クリック → クライアントがコマンド `/media voice show <assetId>` を送信（Companion 側で横取りしない。サーバーに read-token 発行させる）。
2. `VoiceShowCommands.show(player, assetId)`:
   - rate gate（既存 `showGate` か専用 3/10s）。
   - `GatewayClient.readTokenAsync(assetId, playerUuid)` → Gateway が `410 ASSET_EXPIRED` / `404 UNKNOWN_ASSET` / `200 {assetId,mime,bytes,readToken,durationMs}`。
   - 成功: `VoiceOfferFrame`（`fugu:voice_offer`）を `player.sendPluginMessage`。
   - 失敗: `期限切れ`→「ボイスメッセージは期限切れです」、不明→「不明なボイスメッセージ」、その他→「再生できません（CODE）」。Companion 未 listen なら「Fugu Companion が必要です」。
3. クライアント `VoiceNetworking` が `fugu:voice_offer` を受信 → `VoiceOfferDecoder` → `VoicePlaybackService` へ。
   - Gateway URL / assetId を `MediaPreviewClient.rejectGateway` / `rejectAssetId` と同規則で検証。
   - `GET {gateway}/v1/assets/{assetId}/bytes` に `Authorization: Bearer <readToken>`（リダイレクト禁止・2MB 上限・タイムアウト）。音声は raw Ogg が返る。
   - `OggOpusDecoder` で 48kHz PCM にデコードし、OpenAL 専用ソースでローカル再生（他プレイヤーには鳴らない）。既存再生中は停止して置換。
   - 再生開始時にクライアント側チャットへ `[ボイス] 再生中: <名前> (0:12) [■ 停止]` を表示（サーバー送信しない）。停止クリックは `ChatScreenMixin`/クリックハンドラで横取りしコマンドを送らない。停止・完了・切断・ワールド移動で再生/バッファ解放。

---

## 4. 契約詳細

### 4.1 音声フォーマット
- コンテナ: Ogg（`OggS` ページ、CRC 正規実装）。コーデック: Opus（`OpusHead`、`OpusTags`）。
- パラメータ: 48kHz、モノラル、20ms フレーム、目安 32kbps（VBR/CBR 可、最大長 30.0 秒）。先頭ページに `OpusHead`、次に `OpusTags`（vendor 任意）。
- 波形メタデータ: `OpusTags` のコメントに `FUGU_WAVEFORM_v1=<base64>`（64 バイトの 0..255 正規化振幅列を base64。base64 は標準 alphabet・padding あり、128 文字以内）。Gateway は無い場合ゼロ波形で許容。
- 長さ: Ogg 最終ページの granule position（48kHz サンプル数）から `durationMs = round(granule * 1000 / 48000)`。30,000ms を上限とし、コンテナ padding 余裕として 30,500ms 超は Gateway が `VOICE_TOO_LONG` で拒否。
- サイズ: 音声は 512KB 以下（Gateway が `VOICE_OVERSIZED` で拒否）。全体 `maxBody`（既定 2MB）は維持。

### 4.2 Gateway HTTP 拡張（`fugu-media-gateway`）
| エンドポイント | 拡張内容 |
|---|---|
| `POST /v1/upload` | Content-Type `audio/ogg`（または `application/octet-stream`）で Ogg/Opus magic を受理。mime=`audio/ogg`。duration 検証・波形 comment 抽出・**7 日 TTL**（`voice-asset-ttl-seconds`、既定 604800）で保存。応答 JSON に `mime`/`bytes` に加え `durationMs` を含めてよい（既存項目は維持）。 |
| `POST /v1/inspect` | 音声 Ogg/Opus も `OK` を返す（管理者用検査）。 |
| `GET /v1/assets/{id}/meta` | 音声なら `"durationMs":<int>` を追加（信頼シークレット時は従来どおり `sub`/`expires`）。 |
| `POST /v1/assets/{id}/read-token` | 音声なら応答に `"durationMs":<int>` を追加（`readToken` 等は不変）。 |
| `GET /v1/assets/{id}/bytes` | 音声（`audio/ogg`）は read token 検証・消費後に**元 Ogg バイト**を `Content-Type: audio/ogg` で返す（PNG 変換しない）。期限切れは従来どおり 410 `ASSET_EXPIRED`。画像の既存挙動は不変。 |
| `POST /v1/discord/post` | 音声アセット時は `DiscordWebhookPoster.postVoice(...)`: multipart `payload_json`（`content`: caption、`flags`: 8192、`attachments`: `[{"id":0,"filename":"voice-message.ogg","duration_sec":<秒>,"waveform":"<base64>"}]`）＋ `files[0]`（filename `voice-message.ogg`, Content-Type `audio/ogg`）。拒否時は通常添付へフォールバックし応答 JSON に `"voiceMessage":true|false` を追加（`messageUrl`/`attachmentUrl` 等は維持）。`DISCORD_DISABLED` 等の既存コード維持。 |
| `POST /v1/discord/import` | 音声添付（許可 CDN ホスト・Ogg/Opus・上限）を受理し 7 日 TTL で保存。応答 JSON に `durationMs` を追加。既存画像 import 不変。 |
| `/health` | `voiceAssetTtlSec` 等を追加（秘密なし・既存項目不変）。 |

- CLI/起動引数: `--voice-asset-ttl-seconds <n>`（既定 604800、1 未満や不正値は起動エラーまたは既定へ安全フォールバックを明記）。既存 `--asset-ttl-seconds` は画像用として維持。
- `AssetStore`: アセットごとの `ttlSeconds` を保持（`AssetMeta` に `durationMs`/`waveform`/`ttlSeconds` を追加、既存コンストラクタ互換のオーバーロード可）。`.ogg` → `audio/ogg` 復元。`reloadFromDisk` は音声も対象。GC（`purgeExpired` / `goneReason`）は per-asset expiry を使用。subject クォータ（既定 32MB）は共通適用（7 日保持での自然上限）。
- 既存画像系テスト（`MediaGatewayTest` 等）を壊さないこと。

### 4.3 Paper（`fugu-media-bridge`）契約
- **チャット行**: `[ボイス] <author> ▶ <m:ss>`（例 `[ボイス] fugubot1 ▶ 0:12`）。`ClickEvent.runCommand("media voice show " + assetId)`、`HoverEvent.showText("クリックで再生（自分のクライアントだけに聞こえます）")`。色は既存画像行（AQUA）と整合、非ネオン。**URL・read token・secret を表示しない**。
- **コマンド**:
  - `/media voice <assetId>`: 公開処理（上記 3.1-3）。所有確認は `assetMetaAsync` の `sub` と `MediaOwnership.owns`。mime は `audio/ogg` のみ。`voice-cooldown-seconds`（既定 10）を player 単位 `RateGate`。成功時 `assets.note(...)` と `SelfPostTracker` 記録、`[ボイス]` broadcast。Discord 失敗時は MC 行のみ配信し送信者に通知。所有外/不正 mime/期限切れ/不明はチャット行を出さない。
  - `/media voice show <assetId>`: 再生用 offer 送信（上記 3.3-2）。assetId は UUID 正規形のみ受理。
  - その他（`/media show`・`/media complete`・`/media discord`・`/media inbound` 等）は不変。`/media` usage/help に `voice` を追記。
- **プラグインチャネル `fugu:voice_offer`（v1）**: big-endian、`int magic = 0x46564F41 ('FVOA')`、`short version = 1`、UTF assetId、UTF mime、`int byteLength`、`int durationMs`、UTF readToken、UTF gatewayUrl（各文字列は unsigned short 長、2048 バイト以下）。既存 `MediaOfferFrame` の実装パターンを踏襲。
- **受信フック**: `DiscordSrvImageHooks` の既存リスナー内で画像と音声を分岐。音声は (a) 連携チャンネルのみ、(b) webhook 自投稿/`SelfPostTracker` 一致は除外、(c) 1 チャンネル 10 秒ゲート、(d) 非同期 import 成功後に main thread で broadcast。`fugu:voice_offer` 用に outgoing channel 登録（`getMessenger().registerOutgoingPluginChannel`）と onDisable での解除。
- **`config.yml` 追加**:
  ```yaml
  voice-enabled: true
  voice-cooldown-seconds: 10
  voice-inbound-cooldown-seconds: 10
  voice-max-seconds: 30
  ```
  既存キー不変。0 以下や不正値は安全な既定へ。
- **`plugin.yml`**: `/media` usage に `voice` 追記（既存 permission `fugu.media.use` 既定 true のまま。新規権限は作らない）。

### 4.4 Companion クライアント契約
- **`fugu-companion-client`（純 Java, `voice` パッケージ）**:
  - `VoiceCaptureState`（IDLE/RECORDING/PREVIEW）: 最大 30,000ms、自動停止、経過 ms、`timeLabel`（`m:ss`）、波形ビニング、破棄。
  - `VoiceOggEncoder`（`concentus` 利用）: 20ms フレームで PCM→Opus→Ogg ページ生成、`OpusHead`/`OpusTags`（`FUGU_WAVEFORM_v1=<base64>`）、最終 granule 設定、`finish()` で Ogg バイトと `durationMs` を返す。決定論的（同一 PCM → 同一バイトを目標、少なくとも同一デコード結果）。
  - `VoiceWaveform`: PCM から N=64 バイトの 0..255 正規化振幅列＋base64。無音時は全 0。
  - `VoiceOfferCodec`（任意: クライアント側デコードは fabric 側 `VoiceOfferDecoder` でも可。**サーバー `VoiceOfferFrame` とバイト一致必須**）。
  - `MediaUploadClient` 拡張または `VoiceUploadClient`: 既存 grant フローで `audio/ogg` を `/v1/upload` に送る（`MediaUploadClient.uploadBytes(token, ogg, "audio/ogg")` で可）。
  - `fugu-companion-client/build.gradle.kts` に `api("io.github.jaredmdobson:concentus:1.0.2")`、`testImplementation(project(":fugu-jukebox-core"))` を追加（fabric は既に concentus を include 済み）。
- **`fugu-companion-fabric`**:
  - UI: `ChatScreenMixin` から新規 `ChatVoiceUi`（描画・クリック・キー・スクロール不要ならクリックのみ）を呼ぶ。配置は `EmojiPickerLayout.chatEmojiButtonRect` の隣（例: 絵文字ボタンの左または右に 22×12 のボタン。絵文字ピッカー・入力欄と重ならない。画面幅が狭い場合もはみ出さない）。色・枠は `McGuiChrome`/`McUiPalette`（非ネオン、WCAG AA）。
  - 状態表示: 録音中は `● 0:07 / 0:30`＋停止・取消の小ボタン、プレビューは `▶ 再生` / `送信` / `破棄` と波形バー。送信中は `送信中…`、失敗はチャットへ日本語通知。二重送信ガード。
  - 録音: `javax.sound.sampled`（`TargetDataLine`、48kHz/16bit/mono）をデーモンスレッドで取得。マイク不在・拒否・例外は「マイクを使用できません」を表示し IDLE へ。画面クローズ（`ChatScreenMixin` の `removed` フック）で録音/プレビュー破棄・ラインクローズ。切断/ワールド変更でも解放。
  - テスト音源: システムプロパティ `fugu.voice.testSource`（例 `tone`）または環境変数が明示された場合のみ、マイクの代わりに決定論的サイン波 PCM を供給（通常起動では無効・既定オフ）。
  - 送信: `MediaGatewaySetting.uploadOrder`/`MediaGatewayState` で grant 付きトークン発行 → `uploadBytes(..., "audio/ogg")` → 成功時 `runCommand(client, "media voice " + assetId)`。既存 `ImagePreview`/`InlineThumbs` の状態と干渉しない。
  - 受信・再生: `VoiceNetworking`（`fugu:voice_offer` 登録）→ `VoicePlaybackService`。検証（gateway URL/assetId）→ `GET /v1/assets/{id}/bytes`（Bearer read token、リダイレクト禁止、2MB 上限）→ `OggOpusDecoder` デコード → OpenAL 専用バッファ/ソース再生。既存 `JukeboxAudioEngine` の初期化・AudioDevice と衝突しない（別ソース・別ストリーム、必要なら自前初期化）。再生はクリック本人のみ。同時 1 件。停止コマンド行はクライアント側のみでクリックを横取り（`fugu voice stop` 等、サーバーへ送らない）。切断・ワールド変更・モダル画面等で停止・リソース解放。
  - エラー表示: 期間切れ/不明/取得失敗/データ不正/マイクなし/アップロード失敗/サーバー拒否を日本語でチャット通知（既存 `tell(client, ...)` パターン）。
  - `clientBot` シナリオ `chat-voice-ui`（新規 `ChatVoiceUiBotScenario`）: `FuguClientBotMod` に登録。テスト音源プロパティを有効化し、チャット画面を開いてボタンをクリック→録音→停止→プレビュー→送信→チャット行確認→行をクリックして再生→停止、の各状態でスクリーンショットを保存し `report.json`（`pass`, `screenshots` 等）を出力。ボットは `fugubot1`（`-NoAutoOp` 対応、OP 前提コマンドに依存しない）。

### 4.5 レート・上限まとめ
| 対象 | 既定 | 設定キー | 挙動 |
|---|---|---|---|
| 録音最大長 | 30 秒 | `voice-max-seconds`（Paper）＋クライアント 30 秒固定 | 超過は自動停止、Gateway も 30.5 秒超を拒否 |
| MC 送信 | 10 秒/人 | `voice-cooldown-seconds` | 超過中は日本語メッセージ、チャット行なし |
| Discord→MC | 10 秒/チャンネル | `voice-inbound-cooldown-seconds` | 超過分は取り込まずログのみ |
| 音声サイズ | 512KB/件 | 定数（設定可なら明記） | Gateway が拒否 |
| 音声 TTL | 7 日（604800 秒） | `--voice-asset-ttl-seconds`（Gateway） | 期限切れ後は 410、チャットは「期限切れ」 |
| 再生 show | 既存 `showGate`（3/10 秒） | — | 連打抑制 |
| クォータ | 既存 subject 32MB / total | 既存 | 音声も共通。上限到達は 507 QUOTA |

---

## 5. 失敗時・セキュリティ
- チャット・ログに URL / read token / secret / webhook URL を出さない（エラーコードのみ）。
- 所有外アセットの公開不可（`MediaOwnership.owns`）、期限切れ・mime 不一致拒否。Discord import は既存 CDN 許可ホスト・DNS/SSRF 防御（`DiscordCdnUrls`/`DiscordCdnFetcher`）を再利用。
- read token は既存の `media-read`（ワンタイム JTI 消費、assetId 紐付け）。音声 `bytes` でも消費が先。
- クライアントは Discord CDN に直接接続しない。Gateway もリダイレクトを無制限に追わない（既存踏襲）。
- 録音はボタン操作時のみ。常時録音・自動送信なし。画面クローズ/切断で即破棄。
- 追加のサーバー側テスト用バイパス（名前や secret なしでの公開等）は入れない。

---

## 6. モジュール別の実装指針・注意点

### L1 `fugu-media-gateway`
- `InspectService` は画像判定を壊さず音声判定を追加（`OggS` 先頭＋`OpusHead` 検出）。`declared Content-Type` は `audio/ogg` または `application/octet-stream` を許容。
- `AssetStore.put` に TTL 指定オーバーロード追加（既存 `put` は `assetTtlSeconds`）。`AssetMeta` に音声メタ（durationMs, waveformBase64）を追加しても既存画像呼び出しを壊さない。`reloadFromDisk` は `.ogg` を `audio/ogg` として復元し、TTL は `voiceAssetTtlSeconds` を使用（音声かどうかは拡張子/MIME で判定）。
- `/v1/upload` の応答・エラーコードは既存維持。音声特有拒否は 400 `VOICE_TOO_LONG` / 413 `VOICE_OVERSIZED` 等を明確化。
- `/v1/assets/{id}/bytes` の音声分岐は `GatewayActions` に `rawBytes` 等を追加し、read token 検証・消費ロジックを共有。画像の既存 `previewBytes` は不変。
- `/v1/discord/post` の音声分岐とフォールバックは `DiscordWebhookPoster.postVoice` を追加し、HTTP 応答コード/body から成功判定。Webhook URL の秘密をログに出さない。既存 `DiscordWebhookPoster` テストを維持。

### L2 `fugu-media-bridge`
- 既存の画像コード（`ImageChat`/`ImageOfferBook`/`DiscordAttachmentFilter` 等）の挙動は不変に保つ。音声用に `VoiceOfferFrame`, `VoiceChat`, `VoiceShowCommands`, `VoicePublishService`（または `MediaCommand` 内メソッド）, `VoiceInbound`（Discord受信）を追加。
- `GatewayClient`: `ReadGrant` に `durationMs` を追加（JSON に無い場合は 0）、`assetMeta` 応答に `durationMs`/`mime`/`subject` を保持。既存呼び出しのシグネチャは互換維持（オーバーロード可）。
- 受信リスナーの単一性（`DiscordSrvImageHooks.LISTENER` の 1 購読）を維持。JDA 添付から contentType / filename で音声判定。`DiscordAttachmentFilter` の画像選択は従来どおり（音声を画像扱いしない）。
- DiscordSRV イベントから main thread への遷移は既存踏襲（`Bukkit.getScheduler().runTask`）。プラグイン無効化中の安全終了。

### L3 `fugu-companion-client`
- `concentus` の `OpusEncoder` は 48kHz/mono/application VOIP or AUDIO を指定。Ogg ページ CRC は Ogg 仕様（0x04C11DB7, 初期 0）を正しく実装。ページ分割（最大 255 セグメント/ページ、lacing values）に注意。
- 波形は録音 PCM から 20ms ごとの RMS を 64 ビンへ集約して 0..255 へ正規化。
- ユニットテスト: 状態遷移（30 秒自動停止・破棄・時間表示）、波形（無音/正弦波）、Ogg 出力を `OggOpusDecoder` で往復デコードし長さ・非無音・決定性を検証、CRC/ページ構造、Ogg Opus の magic を Gateway 検査と整合。
- 文字列・例外メッセージは既存スタイル（日本語 UI 文言は fabric 側）。

### L4 `fugu-companion-fabric`
- チャット UI のクリック処理は既存 `ChatEmojiUi.onMouseClicked` より先に音声ボタン/パネルを判定し、絵文字ピッカー・入力欄・`InlineThumbs` と競合しない（`ChatScreenMixin` の `mouseClicked` で `ChatVoiceUi`→`ChatEmojiUi`→`InlineThumbs` の順など明確な優先順位）。
- 描画は `extractRenderState` RETURN で `ChatVoiceUi.render` を追加。`McGuiChrome`/`McUiPalette` を使用（`docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` 準拠・非ネオン・等倍フォント）。
- 既存 `ChatEmojiUi` の挙動・テスト（`ChatEmojiRendererTest` 等）を壊さない。レイアウト計算は純 Java に切り出して単体テスト（`VoiceUiLayoutTest` 等）。
- OpenAL 再生: `JukeboxAudioEngine` は専用エンジン（EQ/空間/同期）。ボイスは単純な 1 ソース再生で良いが、OpenAL デバイスの初期化衝突・コンテキスト共有に注意（LWJGL `AL10`/`ALC10` を既存パターンで安全に利用、失敗時は日本語通知）。音量はマスター音量に概ね従う（0 なら鳴らさない等）。
- `fugu:voice_offer` の payload codec は `PayloadTypeRegistry.clientboundPlay().register` + `ClientPlayNetworking.registerGlobalReceiver`（`MediaPreviewNetworking` 踏襲）。新チャネルは jar 汚染チェック（`BOT_HITS=0`）に注意し、clientBot 専用コードは `src/clientBot` に隔離。
- テスト音源を有効にするプロパティ名は `fugu.voice.testSource`（値 `tone` 等）。通常プレイでは無効。

### L5 検証（指揮官・パトロール）
- 実 Discord 連携チャンネルへのテスト投稿（承認済み）: 実 Gateway を検証スロット用 webhook で起動し、実 Ogg/Opus を投稿 → Discord 側でボイスメッセージ（またはフォールバック添付）として表示・再生できることを確認 → テスト投稿を削除。スクリーンショット/ログ（URL 非表示）を保存。Discord→MC は Discord 側から音声添付（ボイスメッセージ）を投稿し、MC チャット行と再生を確認可能なら実施。DiscordSRV/Discord 接続状態は検証スロットで確認。
- ライブ: `b261-voice-chat.mjs`（2-Bot）でサーバー側コマンド・所有外拒否・クールダウン・期限切れ/不明・URL非表示・チャット行を検証。Gateway は検証用起動（ローカルモックまたは実 Gateway）を使用し、秘密はログに出さない。
- 実クライアント: `real-client-test.ps1 -Scenario chat-voice-ui -RequireCompanion` を 2 回連続 PASS。スクリーンショット（ボイスボタン/録音中/プレビュー/送信後チャット行/再生中/停止）を `docs/audits/2026-12-19-B-261-evidence-shots/` に保存。独立 Visual QA（画像対応モデル）で非ネオン・文字切れ・重なりなしを確認。
- 単体テスト・ビルド:
  ```powershell
  $env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
  .\gradlew.bat :fugu-media-gateway:test :fugu-media-bridge:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon
  ```
  結果ログを `docs/audits/` に保存。JAR 汚染確認（`BOT_HITS=0` / 既存手順）。
- 独立パトロール 4 体: `ember-patrol`×3＋`subq-savant`×1（観点・モジュール分割）。`P0=0/P1=0` 必須。

---

## 7. リスクと対応
| リスク | 対応 |
|---|---|
| Discord Webhook がボイスメッセージ（flags/waveform）を拒否 | 通常音声添付へ自動フォールバックし、応答に `voiceMessage=false`。実投稿で確認し記録 |
| DiscordSRV が音声添付をテキストでも流し二重行 | 実機確認。可能なら受信側で重複回避。無理なら仕様として記録（P2） |
| クライアントのマイク権限/デバイス差異 | 失敗を日本語通知しクラッシュさせない。実クライアント検証はテスト音源で決定論化し、実マイクはユーザー手触り確認に委ねる |
| OpenAL 初期化衝突（Jukebox 併用） | 専用ソース・独立初期化、失敗時安全停止。Jukebox 回帰確認 |
| 7 日保持 × 10 秒間隔（1 日上限なし）で subject クォータ到達 | 既存 32MB クォータで自然制限（507 QUOTA → 分かりやすい日本語通知）。上限値変更はしない |
| 既存画像/絵文字/Jukebox 回帰 | 既存単体テスト全実行＋ライブ回帰（必要に応じ `b200-companion-required` 等） |
| 並行レーンとモジュール重複 | 専用 worktree 隔離済み。統合は `merge` リース経由で順次 |

---

## 8. 保護（再掲）
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit 設定、`secrets/`・`*.secret`・webhook URL は不可触・非表示。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない。
- 共有プロトコル（`fugu-companion-bridge`）、他バッチ計画書は不可触。
