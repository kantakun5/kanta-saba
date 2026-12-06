# B-168 Wave 2 独立パトロール監査レポート（A 班: サーバー・ゲートウェイ側）

- **監査日**: 2026-12-06
- **監査担当**: 独立パトロール A 班（サーバー・ゲートウェイ側 / 読み取り専用監査）
- **対象 Worktree**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b168-discord-chat-emoji`
- **比較基準**: `git diff 7e3e7d6` ＋ Wave 2 新規ファイル（`fugu-media-gateway`, `fugu-media-bridge`, `fugu-discord-hub`）
- **設計正本**: `docs/batches/B-168-DISCORD-CHAT-HARDENING-AND-SERVER-EMOJI.md`

## 総合判定

- **判定**: **FAIL**（`P0: 0 件` / `P1: 1 件` / `P2: 4 件`）
- **要約**: セキュリティ境界（SSRF・定数時間認証・許可リスト・パストラバーサル・`--production` 制約）、GIF フレーム寸法防御・`PREVIEW_GATE` 先判定、`/media discord` 自己エコー抑止・`complete -> discord` 競合解消、禁止ファイル保護はいずれも良好。一方で、`FuguDiscordHubPlugin` → `FuguMediaBridge` → `MediaGateway` 間の絵文字カタログ同期に **失敗時リトライおよび再同期経路がなく、MediaGateway の遅延起動・一時失敗・再起動時に全サーバー絵文字が恒久的に `404 UNKNOWN_EMOJI` になる P1 欠陥** が確認された。

---

## 指摘事項一覧

### P0（クリティカル / セキュリティ・データ破壊）

なし（0 件）。

### P1（リリースブロッカー / 機能・信頼性欠陥）

#### [P1-1] MediaGateway の遅延起動・一時失敗・再起動時に絵文字許可カタログが恒久欠落し全絵文字が 404 になる

- **箇所**:
  - `fugu-discord-hub/src/main/java/dev/fugu/discord/hub/FuguDiscordHubPlugin.java:291`
  - `fugu-discord-hub/src/main/java/dev/fugu/discord/hub/FuguDiscordHubPlugin.java:1080-1101`
  - `fugu-discord-hub/src/main/java/dev/fugu/discord/hub/FuguDiscordHubPlugin.java:1198-1212`
  - （参照）`fugu-media-gateway/src/main/java/dev/fugu/media/gateway/EmojiCatalogStore.java:25`
- **原因**:
  - `MediaGateway` の `EmojiCatalogStore` はメモリ上のみに許可リストを保持しており、プロセス起動・再起動直後は空（`Map.of()`）から始まる。
  - 一方 `FuguDiscordHubPlugin` は `syncEmojiCatalogToMediaGatewayAsync()` を以下の 3 箇所でのみ呼び出している。
    1. `onEnable()` の 40 tick 後（L291: 通常は JDA 未取得で空カタログ）
    2. `/fugudiscord inject-emoji` 実行時（L828）
    3. 5 分周期 `refreshEmojiCatalog()` 内で **`changed == true` のときのみ**（L1095-1099）
  - さらに `syncEmojiCatalogToMediaGatewayAsync()`（L1206-1211）は `invokeMediaBridgeEmojiSync(...)` が返す `CompletableFuture<Boolean>` を検証せず破棄しており、失敗時の再試行を行わない。
- **再現条件**:
  1. **起動順競合 / 一時失敗**: Paper 起動直後に `refreshEmojiCatalog()` が初回ロードを完了した時点で `MediaGateway` が未起動または一時的に応答不能だった場合、初回 `POST /v1/emoji/catalog` が `false` で黙って失敗する。以後の 5 分周期 `refreshEmojiCatalog()` では Discord 側絵文字に変化がないため `changed == false` となり、**以後二度と同期されない**。
  2. **MediaGateway 再起動（kill 耐性退行）**: Paper 稼働中に `MediaGateway` を再起動すると `EmojiCatalogStore` が空に戻るが、`FuguDiscordHubPlugin` は変化がない限り再送しないため、**Paper 再起動または Discord 側での絵文字編集が起きるまで、すべての `GET /v1/emoji/{id}` が恒久的に `404 UNKNOWN_EMOJI` を返し続ける**。
- **具体修正案**:
  1. `FuguDiscordHubPlugin` に `private volatile String lastGatewaySyncedVersion = "";` を追加し、`syncEmojiCatalogToMediaGatewayAsync()` で `invokeMediaBridgeEmojiSync(...)` の `CompletableFuture<Boolean>` が `Boolean.TRUE` のときのみ `lastGatewaySyncedVersion = snapshot.version()` を更新する。
  2. `refreshEmojiCatalog()` では `changed == false` でも `!emojiCatalog.all().isEmpty()` なら `syncEmojiCatalogToMediaGatewayAsync()` を呼ぶようにする。
  3. さらに軽量な非同期定期タスク（例: 60 秒周期）で `!emojiCatalog.all().isEmpty()` の場合に、未同期（`!version.equals(lastGatewaySyncedVersion)`）ならリトライ、同期済みでも定期ハートビート再送（60〜300 秒毎）を行うことで、`MediaGateway` の遅延起動・再起動（`/fugudiscord inject-emoji` 後を含む）から自動的に復旧できるようにする。
  4. `HubWave1IntegrationTest` に「初回同期が `false` の場合に次サイクルで再送対象となる」「`changed == false` でも非空カタログなら再同期対象になる」単体テストを追加する。

---

### P2（軽微・堅牢化推奨）

#### [P2-1] `EmojiProxyService` の Windows NTFS 同時読取中 eviction 失敗によるキャッシュ不整合と `reloadFromDisk` 重複キー加算ドリフト

- **箇所**:
  - `fugu-media-gateway/src/main/java/dev/fugu/media/gateway/EmojiProxyService.java:306`
  - `fugu-media-gateway/src/main/java/dev/fugu/media/gateway/EmojiProxyService.java:339-362`
  - `fugu-media-gateway/src/main/java/dev/fugu/media/gateway/EmojiProxyService.java:372-402`
- **問題**:
  - `readFromCache()` は `cacheLock` 外で `Files.readAllBytes(file)` を実行する（L306）。Windows NTFS 上で読取と eviction（L352 `Files.deleteIfExists(eldest)`）が衝突して `AccessDeniedException` が発生すると、L359 の `catch (IOException ignored)` へ抜けて eviction ループ全体と `writeAtomic` が中断される。このとき L340 で既に `cacheIndex` から削除済みの `prev` ファイルが管理外でディスクに残留する。
  - また `reloadFromDisk()`（L399-402）で同一キーの `.png` と `.fani` の両方がディスクに存在した場合、`cacheIndex.put(seed.key(), ...)` が旧エントリを上書きするが `totalCacheBytes` から旧サイズを減算せず旧ファイルも削除しない。異常終了時に残留した `emoji-*.tmp` も起動時クリーンアップされない。
- **再現条件**: 64MB 上限到達時に高並列読取と新規書込が Windows NTFS で衝突した場合、または拡張子切替時の旧ファイル削除失敗・プロセス強制終了後に再起動した場合。
- **具体修正案**:
  - `writeToCache` の eviction 削除をエントリごとに `try/catch (IOException)` で隔離し、削除失敗時はそのエントリをスキップするか次候補へ進める（`prev` の登録解除も `writeAtomic` 成功後に確定させる）。
  - `reloadFromDisk()` で `CacheEntry overwritten = cacheIndex.put(...)` が非 null の場合は旧サイズを減算し旧拡張子ファイルを削除する。また `emoji-*.tmp` ファイルを起動時に `Files.deleteIfExists` で掃討する。

#### [P2-2] `MediaCommand.complete` 競合時の `pendingCompletes` 上書き・失敗伝播と `/media discord` 待機前のレート制限未適用

- **箇所**:
  - `fugu-media-bridge/src/main/java/dev/fugu/media/bridge/MediaCommand.java:181-187`
  - `fugu-media-bridge/src/main/java/dev/fugu/media/bridge/MediaCommand.java:277-313`
  - `fugu-media-bridge/src/main/java/dev/fugu/media/bridge/MediaCommand.java:417-424`
- **問題**:
  - 同一 `assetId` に対し 2 つ目の `/media complete <assetId>` が同時実行されると `pendingCompletes.put(assetId, pending)` が先行 `previous` を上書きし、`pending.whenComplete((ok, err) -> previous.complete(...))` により後続の失敗（例: 非所有者による所有権エラー `false`）が先行 `previous` に伝播する。また L419-424 は `resolved.isPresent()` でも `!Boolean.TRUE.equals(completed)` なら失敗扱いとするため、所有者の登録が成功しても待機中の `/media discord` が誤って失敗し得る。
  - また `discord()` 入口では `discordGate` を確認せず `awaitPendingComplete` に進むため、`complete` 待機中にコマンド連打すると待機コールバックが複数ぶら下がる（実投稿は `continueDiscordPost` の `discordGate` で遮断される）。
- **再現条件**: 同一 `assetId` に対して所有者の `/media complete` 実行中に別リクエストの `/media complete` が割り込んで先に失敗完了した場合。
- **具体修正案**:
  - `pending.whenComplete` の `previous` への伝播は成功時のみ（`if (Boolean.TRUE.equals(ok) && throwable == null) previous.complete(true);`）とし、`awaitPendingComplete` は `err == null && resolved.isPresent()` なら `onReady` へ進める（所有者チェックは引き続き `continueDiscordPost` L304-308 で強制される）。

#### [P2-3] `DiscordSrvImageHooks.subscribe` が `DiscordSRV` の `isEnabled()` を確認していない

- **箇所**: `fugu-media-bridge/src/main/java/dev/fugu/media/bridge/DiscordSrvImageHooks.java:27-39`
- **問題**: `getPlugin("DiscordSRV") == null` のみ検査しており、DiscordSRV プラグインがロード済みだが無効（`!srv.isEnabled()`）の状態でも購読完了とみなしログ出力・再購読タイマー停止を行う。
- **再現条件**: `DiscordSRV` が設定不備等で `onEnable` に失敗し無効化されているサーバー構成で起動した場合。
- **具体修正案**: `Plugin srv = plugin.getServer().getPluginManager().getPlugin("DiscordSRV"); if (srv == null || !srv.isEnabled()) { return false; }` に変更する。

#### [P2-4] `FuguMediaBridgePlugin.client` フィールドが非 `volatile`

- **箇所**: `fugu-media-bridge/src/main/java/dev/fugu/media/bridge/FuguMediaBridgePlugin.java:13`, `FuguMediaBridgePlugin.java:199-209`
- **問題**: `FuguDiscordHubPlugin.syncEmojiCatalogToMediaGatewayAsync()` から Bukkit 非同期スレッド経由で `syncEmojiCatalog(...)` が呼ばれるが、`client` フィールドに `volatile` 修飾がない（通常は起動順・タスク投入の happens-before で可視だが、JMM 上の明示的保証がない）。
- **具体修正案**: `private volatile GatewayClient client;` とする。

---

## 重点監査観点別チェック結果

| 領域 | 確認項目 | 結果 | 根拠（`file:line`） |
|---|---|---|---|
| **セキュリティ / SSRF / 認証** | `POST /v1/emoji/catalog` の `X-Fugu-Media-Secret` 定数時間照合 | PASS | `MediaGatewayMain.java:531-535, 857-864`（`MessageDigest.isEqual`） |
| | `POST /v1/emoji/catalog` の 256KiB 上限 | PASS | `MediaGatewayMain.java:536-548` + `EmojiProxyService.java:30, 117-119`（`Content-Length` 事前拒否＋`readLimited(..., MAX_CATALOG_BYTES + 1)`） |
| | `POST /v1/emoji/catalog` の厳格 UTF-8 / JSON・Guild ID/URL 非保持 | PASS | `EmojiProxyService.java:120-180`（`CodingErrorAction.REPORT`, 深さ 16・重複キー拒否・フィールドホワイトリスト）、`EmojiCatalogStore.java:16-25`（ID と `animated` のみ保持） |
| | `GET /v1/emoji/{id}` の `MediaGrant.parse` 認証・レート制限・同時数制御 | PASS | `MediaGatewayMain.java:114-115, 557-605`（`MediaGrant.parse`, `TokenRateGate(120, 10_000)`, `Semaphore(8)`＋`finally` 解放） |
| | `GET /v1/emoji/{id}` の許可リスト必須・`^\d{17,20}$`・`cdn.discordapp.com` 固定・パストラバーサル耐性 | PASS | `EmojiProxyService.java:184-187, 256-276`、`EmojiCatalogStore.java:14, 27-29, 49-55`、`DiscordCdnFetcher.java:45-60, 78-81`（キャッシュ参照前に許可リスト＋雪片 ID 検証、URL は `https://cdn.discordapp.com/emojis/<id>.*` 固定、リダイレクト全段ホスト＆公衆 IP 検証、`fixtureDir` は `.normalize()`＋`startsWith` 検証） |
| | `--production` 時の `--emoji-fixture-dir` 厳格拒否 | PASS | `MediaGatewayMain.java:86-91, 807-812`（`System.exit(1)` で起動拒否、`EmojiProxyServiceTest.java:204-206` で検証済み） |
| **メモリ / DoS / トランスコード** | `GifPreview` の `reader.read(i)` 前フレーム単体寸法・座標検査 | PASS | `GifPreview.java:48, 117, 152, 193, 256-289`（`left/top >= 0`, `reader.getWidth/Height`, `ImageDescriptor` の `imageWidth/imageHeight` をすべて `dimensionCode` 検証、`PreviewEncoderTest.java:183-198` で検証済み） |
| | `encodeBounded` の 64x64 / 最大 32 フレーム / 最大 15 FPS（`>= 67ms`）厳守 | PASS | `EmojiProxyService.java:33-35, 220-222`、`GifPreview.java:67-107, 174-251`（均等間引き＋遅延累積＋`[67, 60000]ms` クランプ＋アスペクト比維持 `<= 64px`） |
| | ディスクキャッシュ 64MB LRU・Windows NTFS リトライ・一時ファイル残留ゼロ | PASS（P2 あり） | `EmojiProxyService.java:31, 83, 423-453`（`writeAtomic` は 3 回リトライ＋フォールバック＋`finally` で `deleteIfExists(tmp)`。ただし P2-1 のエッジケースあり） |
| | `PREVIEW_GATE.tryAcquire()` が `consumeJti` より前かつ `finally` 解放 | PASS | `GatewayActions.java:158-196`、`MediaGatewayTest.java:200-234` |
| **MediaBridge 改修** | `/media discord` 自己エコー防止（B-108 `MC:<name>`＋正規化 URL）と一般画像非誤遮断 | PASS | `MediaCommand.java:315-331`、`SelfPostTracker.java:12-96`、`DiscordAttachmentFilter.java:27-100`、`DiscordSrvImageHooks.java:90-100`（送信前キャプション記録＋応答時正規化 URL 記録、非 Webhook 一般投稿・無関係 Webhook は通過） |
| | DiscordSRV 定期再購読の終了条件・`onDisable` 停止・`isEnabled()` ガード | PASS（P2 あり） | `FuguMediaBridgePlugin.java:73-78, 91-97, 135-193`、`DiscordSrvImageHooks.java:104-123`（60 回 / 5 分上限、`onDisable` キャンセル＆購読解除、`isEnabled()` 二重ガード＋`IllegalPluginAccessException` 捕捉。P2-3 参照） |
| | `complete -> discord` 待機時のリーク・タイムアウト・所有者検査バイパス防止 | PASS（P2 あり） | `MediaCommand.java:181-248, 277-313, 374-427, 520-545`（`finally`＋`onUnavailable` で確実にマップ除去、`inFlight.copy().orTimeout(6s)`、`continueDiscordPost` で所有者・admin 厳格検査。P2-2 参照） |
| | `FuguDiscordHubPlugin` 反射同期の不在・停止時無害性および復旧性 | **FAIL（P1-1）** | 不在・停止時の無害性は PASS（`FuguDiscordHubPlugin.java:1214-1246`, `HubWave1IntegrationTest.java:280-334`）。ただし失敗時リトライ・MediaGateway 再起動時の再同期が欠落（P1-1、P2-4） |
| **禁止ファイル保護** | `docs/STATUS.md`, `docs/NEXT-CONTEXT.md`, 本番, `pins.json`, 秘密ファイル未変更 | PASS | `git status --short` / `git diff --name-only 7e3e7d6` で対象外ファイル変更 0 件を確認 |

---

## 単体テスト証跡確認

- `docs/audits/2026-12-06-B-168-wave2-gradle-test.log` を確認:
  - `fugu-discord-hub`: 22 suites / 122 tests / 0 failures
  - `fugu-media-gateway`: 12 suites / 56 tests / 0 failures
  - `fugu-media-bridge`: 16 suites / 41 tests / 0 failures
  - 全体: 105 suites / 473 tests / 0 failures、`COMPANION_HITS=0` / `BOT_HITS=0`
- ただし P1-1（`MediaGateway` 遅延起動・再起動・初回 sync 失敗時の再同期）の異常系テストは未カバーであり、修正と併せて追加が必要。

---

## Round 2 再監査結果

- **再監査日**: 2026-12-06
- **再監査担当**: 独立パトロール A 班（サーバー・ゲートウェイ側 / 読み取り専用）
- **最終判定**: **PASS**（`P0: 0 件` / `P1: 0 件` / `P2: 0 件` — Round 1 指摘 5 件すべて解消確認済み）

### Round 1 指摘 5 件の解消確認

| ID | 対象ファイル（`file:line`） | 解消状況 | 検証内容・根拠 |
|---|---|---|---|
| **P1-1** | `FuguDiscordHubPlugin.java:90, 111-113, 298-300, 601-608, 1104-1120, 1219-1291`<br>`HubWave1IntegrationTest.java:337-428` | **解消（PASS）** | `lastGatewaySyncedVersion` / `lastGatewaySyncSuccessMs` を `volatile` 保持し、`runGatewaySyncAttempt` で `Boolean.TRUE` 成功時のみ更新。60 秒周期タイマー `gatewayEmojiSyncTask`（`onDisable` でキャンセル＋`null` 化）により未同期時の 60 秒リトライと 180 秒ハートビート再同期（`GATEWAY_EMOJI_HEARTBEAT_MS = 180_000L`）を実施。`refreshEmojiCatalog` でも `shouldSyncAfterRefresh(changed, nonEmpty)` により `changed == false` かつ非空カタログ時の再同期および空化時の同期を網羅。回帰テスト `gatewayEmojiSyncRetriesOnFailureUnchangedRefreshAndHeartbeat` で全分岐を検証済み。 |
| **P2-1** | `EmojiProxyService.java:333-443`<br>`EmojiProxyServiceTest.java:253-288` | **解消（PASS）** | `writeToCache` が `prev` を事前除去せず `protectedKey` 指定の `evictIfNeeded` → `writeAtomic` 成功後にのみ `prev` 減算・旧拡張子削除・`cacheIndex.put` を確定（書込失敗時も `prev` と `totalCacheBytes` を保全）。`evictIfNeeded` はエントリ単位で `IOException` を隔離し削除成功時のみ減算・除去。`reloadFromDisk` は起動時に `emoji-*.tmp` を掃討し、`mtimeMs` 昇順復元時に同一キー重複拡張子を `overwritten` 減算＋旧ファイル削除で統合。回帰テスト `reloadFromDiskSweepsTempFilesAndReconcilesDuplicateExtensions` を確認済み。 |
| **P2-2** | `MediaCommand.java:29, 183-184, 288-301, 374-478`<br>`MediaCommandRaceTest.java:198-291` | **解消（PASS）** | `registerPendingComplete` は成功時のみ `previous.complete(true)` を伝播し後続失敗による先行汚染を防止。`awaitPendingComplete` は `err == null && resolved.isPresent()` で `onReady` へ進行（所有者/admin 検証は `continueDiscordPost` L304-308 で継続強制）し、`activeDiscordWaits`（`playerUuid:assetId`）で重複待機を抑止しつつ `whenComplete` 冒頭で必ず `remove` してリークを防止。回帰テスト 2 件（`failingDuplicateCompleteDoesNotPoisonOwnerFutureAndDiscordStillProceeds` / `rapidDuplicateDiscordWaitsAreDeduplicatedUntilCompleteResolves`）を確認済み。 |
| **P2-3** | `DiscordSrvImageHooks.java:28-32` | **解消（PASS）** | `Plugin srv = plugin.getServer().getPluginManager().getPlugin("DiscordSRV"); if (srv == null || !srv.isEnabled()) return false;` により無効状態での誤購読を防止。 |
| **P2-4** | `FuguMediaBridgePlugin.java:13` | **解消（PASS）** | `private volatile GatewayClient client;` 化により非同期スレッドからの可視性を JMM 上明示保証。 |

### 新規リグレッション・禁止ファイル・単体テスト証跡確認

- **新規リグレッション**: なし（各修正箇所のスレッド安全性・`onDisable` 片付け・キャッシュ整合性・所有者検査・セキュリティ境界に影響なし）。
- **禁止ファイル未変更**: `git status --short` にて `docs/STATUS.md`、`docs/NEXT-CONTEXT.md`、`distribution/client-installer/pins.json`、本番サーバー、秘密ファイルすべて未変更を確認。
- **統合テスト証跡**（`docs/audits/2026-12-06-B-168-wave2-gradle-test.log`）:
  - `GRADLE_EXIT=0` / `BUILD SUCCESSFUL in 41s`
  - `fugu-discord-hub`: 22 suites / 123 tests / 0 failures（`HubWave1IntegrationTest` +1）
  - `fugu-media-gateway`: 12 suites / 57 tests / 0 failures（`EmojiProxyServiceTest` +1）
  - `fugu-media-bridge`: 16 suites / 43 tests / 0 failures（`MediaCommandRaceTest` +2）
  - `fugu-companion-client`: 42 suites / 182 tests / 0 failures
  - `fugu-companion-fabric`: 13 suites / 72 tests / 0 failures
  - **GRAND_TOTAL**: **105 suites / 477 tests / 0 failures / 0 errors / 0 skipped**、全 5 JAR で `BOT_HITS=0` / `JIJ_BOT_HITS=0` / `COMPANION_HITS=0`。
