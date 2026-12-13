# B-242d 設計メモ（Wave 4: `fugu-map-gateway` ＆ Three.js Web 3D/2D）

- **対象バッチ**: `B-242d`（Wave 4 Lane D1）
- **作成日**: 2026-12-13
- **ブランチ / Worktree**: `feat/b242d-map-gateway` / `wt-b242d-map-gateway`（`main 14c381ee` 起点）
- **レーン登録**: `ses-b242d-map-gateway`（担当モジュール: `fugu-map-gateway`, `settings.gradle.kts` — 他アクティブレーンと重複 0 件）
- **正本計画書**: `docs/batches/B-242-FUGU-MAP-UNIFIED-SYSTEM.md`（§3.4, §3.5, §3.6, §3.9, §3.10, §4 `B-242d`, §5.1）

---

## 1. 全体アーキテクチャ＆TCB 分離方針

- **完全独立 JVM プロセス**（`dev.fugu.map.gateway.MapGatewayMain` / `FuguMapGateway-0.1.0-MAP.jar`）。Paper/Bukkit API に一切依存せず、`media-gateway.secret` も一切保持・参照しない。
- **新規外部依存ゼロ**: `fugu-map-core`・`sqlite-jdbc`・`jackson-databind`・`slf4j`（既存 `libs.versions.toml` のみ）＋ **JDK 25 仮想スレッドによる HTTP/1.1＋RFC 6455 WebSocket 統合サーバ**（`127.0.0.1:8789`）と `java.net.http.HttpClient`（`Redirect.NEVER`・3 秒タイムアウト）で構成する。
- **厳格ループバック分離**: `publicHost` (`127.0.0.1:8789`)・`paperHost` (`127.0.0.1:8790`)・`mediaGatewayBaseUrl` (`http://127.0.0.1:8787`) はすべて起動時に `InetAddress.isLoopbackAddress()` を検証し、非ループバックなら Fail-Closed で起動拒否する。
- **同梱 Three.js ESM（CDN 禁止）**: `distribution/patchnotes-site/progress/vendor/` のピン留め済み `three.module.min.js`（SHA-256: `8ACD07F8038B419C68744D1A94D24B26E3A203479B59640B08E557864CE928D6`）・`OrbitControls.js`（`from './three.module.min.js'` へ相対 import 化してインライン `importmap` 不要化）・`THREE-LICENSE.txt` を `fugu-map-gateway/src/main/resources/web/vendor/` へ同梱する。

---

## 2. 4 班並列分担＆非重複ファイル所有権

| 班 | 専任ファイル | 責務 |
|---|---|---|
| **班 1** | `settings.gradle.kts`, `fugu-map-gateway/build.gradle.kts`, `dev.fugu.map.gateway.config.*`, `dev.fugu.map.gateway.auth.*` + 対応テスト | モジュール定義・設定＆シークレット Fail-Closed・SQLite WAL `sessions.db`・Cookie HMAC 署名・Discord OAuth2（PKCE S256＋128bit state 単回消費＋10回/分レート制限）・開発モック多重防御・CSRF 3 ヘッダ検証 |
| **班 2** | `dev.fugu.map.gateway.paper.*`, `dev.fugu.map.gateway.proxy.*` + 対応テスト | Paper `8790` 双方向 HMAC＋`FULL_SYNC` v2＋RPC クライアント・権威状態＆`MapVisibilityEngine`/`ApproximateCoordinateObfuscator` による視聴者別投影・2 GiB LRU `MeshDiskCache`・バニラ `DataArrayTexture` 抽出＋フォールバック・4 系統プロキシ（Block Texture 64KiB/SHA-256・Skin 既知 UUID 限定＋内蔵 PNG・Emoji allowlist/LRU・Jukebox RPC 短命トークン＋512KiB-1MiB 分割 Range＋1 人 1 ストリーム） |
| **班 3** | `dev.fugu.map.gateway.http.*`, `dev.fugu.map.gateway.MapGatewayMain` + 対応テスト | Java 25 仮想スレッド HTTP/1.1＋RFC 6455 WS サーバ・`www.knt5.com` 301 正規化・`/map/*` ゲート・厳格 CSP/セキュリティヘッダ・WS DoS 上限（1人3接続/全体64接続/半径12/4回毎秒/受信4096B/送信131072B）・即時 `4401` 失効＆5 分周期再検証・全 HTTP/WS ルーティング・`MapGatewayMain` 統合 |
| **班 4** | `fugu-map-gateway/src/main/resources/web/**`, `dev.fugu.map.gateway.web.WebBundleIntegrityTest` | Three.js WebGL2 `DataArrayTexture`＋2 段階 LOD＋`geometry.dispose()`＋ネザー天井カット＆手動 Y スライス＋`B-233` 6 面ストリップ（LRU 256）＋10Hz スキンリグ＆1P（自頭・胴非表示）/3P カメラ＋`pov_revoked` 即時リセット＋2D Canvas（WebGL2 非対応フォールバック）＋Jukebox 同期プレイヤー＋チャット/ウィスパー UI（`textContent` 原則・`innerHTML` ゼロ・インライン `<script>` ゼロ）＋整合＆Node.js コーデック往復テスト |

---

## 3. 班間固定インターフェース契約（シグネチャ厳守）

### 3.1 `config` / `auth`（班 1 提供 → 班 2/3 利用）

- **`MapGatewayConfig`**（`dev.fugu.map.gateway.config`）: `Builder` / `defaults()` / `fromProperties(Properties)` / `fromArgsAndEnv(String[], Map<String, String>)` / `validateOrThrow()`。主要ゲッター:
  - `publicHost()`, `publicPort()`, `paperHost()`, `paperPort()`, `mediaGatewayBaseUrl()`, `publicOrigin()`, `redirectFromHost()`
  - `deploymentId()`, `production()`, `allowDevMockAuth()`, `devMockToken()`, `discordClientId()`, `discordRedirectUri()`
  - `mapGatewaySecret()`, `discordOauthSecret()`, `cookieSigningSecret()`（`byte[]` クローン返却）
  - `sessionsDbPath()`, `cacheDir()`, `minecraftClientJarPath()`（nullable）
  - `maxWsPerUser()`, `maxWsGlobal()`, `maxChunkSubscribeRadius()`, `maxChunkSubscribeChangesPerSec()`, `meshDiskCacheMaxBytes()`
  - `loginRatePerMin()`, `oauthStateMaxEntries()`, `oauthStateTtlMs()`, `sessionTtlMs()`, `sessionMaxLifetimeMs()`, `reverifyIntervalMs()`, `jukeboxMaxChunkBytes()`, `allowedEmojiIds()`
- **`SessionStore`**（`AutoCloseable`, SQLite WAL `sessions.db`）:
  - `record WebSession(String sessionId, String discordUserId, UUID mcUuid, String mcName, String discordName, long createdAtMs, long expiresAtMs, long lastVerifiedMs, boolean revoked)`
  - `createSession(String discordUserId, UUID mcUuid, String mcName, String discordName, long nowMs, long ttlMs)`
  - `Optional<WebSession> findValidSession(String sessionId, long nowMs)` / `Optional<WebSession> findById(String sessionId)`
  - `Optional<WebSession> touchSession(String sessionId, long nowMs, long ttlMs, long maxLifetimeMs, boolean updateLastVerified)`
  - `boolean revokeSession(String sessionId)` / `List<String> revokeByMcUuid(UUID mcUuid)` / `List<String> revokeByDiscordId(String discordUserId)`
  - `List<WebSession> findSessionsNeedingReverify(long nowMs, long reverifyIntervalMs)` / `int purgeExpired(long nowMs)`
- **`SessionCookieSigner`**: `COOKIE_NAME = "fugu_map_sid"`, `sign(String)`, `Optional<String> verifyAndExtract(String)`, `buildSetCookieHeader(String, boolean, int)`, `buildClearCookieHeader(boolean)`, `static Map<String, String> parseCookies(String)`
- **`DiscordOAuthService`**:
  - `interface MemberVerifier { MemberCheckResult verifyByDiscordId(String discordUserId); }`
  - `record MemberCheckResult(boolean paperAvailable, boolean allowed, String status, UUID mcUuid, String mcName, String discordName, String reason)`
  - `interface DiscordOAuthClient { DiscordUserProfile exchangeCodeAndFetchUser(String code, String codeVerifier, String redirectUri) throws IOException; }`
  - `record DiscordUserProfile(String discordUserId, String username, String globalName)`
  - `record LoginStartResult(boolean allowed, int httpStatus, String errorCode, String redirectUrl, String stateCookieHeader)`
  - `record AuthCallbackResult(boolean allowed, int httpStatus, String errorCode, SessionStore.WebSession session, String setCookieHeader, String clearStateCookieHeader)`
  - `startLogin(String clientIp, long nowMs)` / `handleCallback(String code, String stateParam, String stateCookie, String clientIp, long nowMs)` / `handleDevMockLogin(Map<String, String> headersLowercase, String discordUserId, UUID mcUuid, String mcName, String discordName, long nowMs)` / `Optional<SessionStore.WebSession> authenticateCookie(String cookieHeader, long nowMs)`
- **`CsrfGuard`**: `record CheckResult(boolean allowed, String reason)` / `CheckResult verifyStateChange(String method, Map<String, String> headersLowercase)`

### 3.2 `paper` / `proxy`（班 2 提供 → 班 3 利用）

- **`GatewayPayloadWire`**: `encodeFields(Map<String, String>)` / `decodeFields(byte[])`（`fugu-map` `GatewayPayloadCodec` とバイト完全一致: `MAX_FIELDS=256`, `MAX_FIELD_BYTES=16384`）
- **`GatewayWorldState`**:
  - `applyFullSync(FullSyncDecoder.FullSyncSnapshot)` / `applyFma2Delta(MapActorDeltaCodec.Frame)`
  - `registerKnownProfile(UUID mcUuid, String mcName, String skinUrl)` / `boolean isKnownProfileUuid(UUID)` / `Optional<String> skinUrlFor(UUID)`
  - `setAllowedEmojiIds(Collection<String>)` / `boolean isAllowedEmojiId(String)`
  - `List<ProjectedWebActor> projectActorsForViewer(UUID viewerMcUuid, long nowMs)`
  - `byte[] encodeProjectedFma2ForViewer(UUID viewerMcUuid, String worldFilter, long nowMs)`
  - `boolean canViewerUsePov(UUID viewerMcUuid, UUID targetMcUuid)` / `boolean canViewerSeeMotion(UUID viewerMcUuid, UUID actorMcUuid)`
  - `List<JukeboxEntry> projectJukeboxForViewer(UUID viewerMcUuid)` / `List<EventEntry> snapshotEvents()` / `List<PartyEntry> snapshotParties()` / `Map<String, Long> snapshotChunkRevisions()` / `Optional<PartyEntry> partyOf(UUID playerUuid)`
- **`PaperStreamClient`**（`AutoCloseable`, `implements DiscordOAuthService.MemberVerifier`）:
  - `interface PaperEventListener { void onFullSyncEstablished(); void onPaperDisconnected(); void onActorDeltaUpdated(long frameTimeMs); void onMeshDelta(String worldName, int chunkX, int sectionY, int chunkZ, int sectionRev, byte[] fm3dBytes); void onPovRevoked(UUID viewerUuid, UUID targetUuid, String reason); void onActorMotion(UUID actorUuid, String op, String motionId, float speed, int hitstopFrames, String targets); void onWebWhisper(String fromName, UUID targetUuid, String message); void onIdentityRevoked(UUID mcUuid, String discordId, String reason, long occurredAtMs); }`
  - `start()`, `close()`, `boolean isEstablished()`, `CompletableFuture<Map<String, String>> callRpc(String method, Map<String, String> fields)`, `notifyWebViewerJoin(UUID, String)`, `notifyWebViewerLeave(UUID)`, `syncWebViewers(Map<UUID, String>)`
- **`MeshDiskCache`**: `put(String world, int cx, int sy, int cz, int rev, byte[] fm3dBytes)` / `Optional<byte[]> get(String world, int cx, int sy, int cz)` / `List<MeshEntry> listInRadius(String world, int centerCx, int centerCz, int radius)` / `long totalBytes()`
- **`VanillaTextureArrayPacker`**: `PackedTextureArray build(Path optionalMinecraftJar)` → `record PackedTextureArray(int tileSize, int layerCount, byte[] rgbaBytes, Map<Integer, Integer> textureLayerIdToIndex, String manifestJson, boolean extractedFromJar)`
- **`ProxyResponse`**: `record ProxyResponse(int status, String contentType, byte[] body, String cacheControl, String etag, String contentRange, boolean acceptRanges, String errorCode)`（`proxy` パッケージ共通 DTO）
- **`BlockTextureProxy`**: `ProxyResponse fetch(String sha256, String optionalBearerToken)`
- **`SkinProxy`**: `ProxyResponse fetch(UUID uuid)`
- **`EmojiProxy`**: `ProxyResponse fetch(String emojiId)`
- **`JukeboxProxy`**: `ProxyResponse fetch(UUID viewerMcUuid, String sessionId, String kind, String rangeHeader)`

### 3.3 Paper `8790` バイナリ互換契約（`B-242b` 実装準拠）

- **フレーミング**: `int32 big-endian length` + `FMG1` フレームバイト列（最大 `262_144` B）。
- **双方向 HMAC 順序**:
  1. Paper → GW: `AUTH_CHALLENGE`（`nonce=32B`）
  2. GW → Paper: `AUTH_RESPONSE`（`MapGatewayHmacAuth(Role.GATEWAY)`）
  3. GW → Paper: `AUTH_CHALLENGE`（`nonce=32B != paperNonce`）
  4. Paper → GW: `AUTH_RESPONSE`（検証必須）
  5. Paper → GW: `FULL_SYNC`（v2 形式: `int32(2)`, `utf8(dailySaltHex)`, Section 1 actors, Section 2 parties, Section 3 jukebox, Section 4 events, Section 5 chunkRevisions）
  6. GW → Paper: `FULL_SYNC_ACK` → 確立
- **FMA2 権威メタデータビット**（`FuguMapPlugin.visibilityFlagBits`）:
  - `bits 0-1`: `0=PUBLIC, 1=APPROXIMATE, 2=PARTY, 3=HIDDEN`
  - `bit 2`: `invisible`, `bit 3`: `spectator`, `bit 4`: `mappedWorld`
  - Gateway が視聴者別投影してブラウザへ送る `FMA2` では、通常姿勢フラグ（`MapActorDeltaCodec.FLAG_*`）と `bit 8 = APPROXIMATE`, `bit 9 = IN_PARTY`, `bit 10 = SELF` を設定する（未認可座標・モーション・手持は一切送出しない）。

### 3.4 HTTP / WebSocket ＆ フロントエンド契約（班 3 ⇔ 班 4）

- **HTTP ルート**: `/map`, `/map/login`, `/map/health`, `/map/auth/{login,callback,logout,dev-login}`, `/map/ws`, `/map/assets/*`, `/map/vendor/*`, `/map/api/{me,state,textures/manifest.json,textures/array.bin,meshes/{world}/{cx}/{sy}/{cz}.fm3d,blocks/textures/{sha256}.png,skins/{uuid}.png,emojis/{id},jukebox/audio/{sessionId},jukebox/cover/{sessionId},whisper,chat}`。
- **WS JSON（Client → GW）**:
  - `{"type":"subscribe_chunks","world":"world","cx":0,"cz":0,"radius":6}`
  - `{"type":"pov_start","targetUuid":"...","mode":"1P"|"3P"}` / `{"type":"pov_stop"}`
  - `{"type":"jukebox_listen","sessionId":"..."}` / `{"type":"ping","t":123}`
- **WS JSON（GW → Client）**:
  - `{"type":"hello",...}`, `{"type":"state","actors":[...],"parties":[...],"events":[...],"jukebox":[...],"chunkRevisions":{...}}`
  - `{"type":"pov_revoked","targetUuid":"...","reason":"..."}`
  - `{"type":"motion","actorUuid":"...","op":"PLAY|STOP|HITSTOP","motionId":"...","speed":1.0,"hitstopFrames":0,"targets":"..."}`
  - `{"type":"jukebox_sync",...}` / `{"type":"jukebox_revoke","sessionId":"...","reason":"..."}`
  - `{"type":"whisper","fromName":"...","message":"..."}` / `{"type":"pong","t":123,"serverTimeMs":...}` / `{"type":"error","code":"..."}`
- **WS Binary（GW → Client）**: 先頭 4 バイトマジックで識別 — `FM3D` (`0x464D3344`) は 3D セクションメッシュ、`FMA2` (`0x464D4132`) は 10Hz 視聴者投影アクター差分。

---

## 4. 品質ゲート

- `:fugu-map-gateway:test` / `:fugu-map-gateway:jar`（`--rerun-tasks --no-daemon`）100% PASS（失敗 0 件）。
- 独立 Read-Only パトロール 2 班（`Server/Security 班`・`Proxy/Frontend 班`）で **`P0=0 / P1=0`**。
- `docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`pins.json`・本番サーバー・`media-gateway.secret` に一切接触しない。
