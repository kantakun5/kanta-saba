# B-242 計画書 事前独立パトロール監査ログ（2026-12-13）

- **対象文書**: `docs/batches/B-242-FUGU-MAP-UNIFIED-SYSTEM.md`（初稿・328行）
- **ブランチ / Worktree**: `feat/b242-fugu-map` / `wt-b242-fugu-map`
- **パトロール体制**: 独立 Read-Only パトロール 2 班（`ag-local-bridge/gemini-4-neon`）
  - **班 A（実コード参照・識別子/ポート非衝突・他計画書整合）**: 再実行 `ses_d923d949cffe6V9Q0cZYIHEin5` 完了（`P0: 4 / P1: 10 / P2: 4`、識別子/ポート/コマンド非衝突確認済み）
  - **班 B（セキュリティ・仕様穴・設計エッジケース）**: `ses_d930986a2ffebo60PtXZ8646u8` 完了（`P0: 10 / P1: 18 / P2: 7`）

---

## 1. パトロール B 監査結果（セキュリティ・仕様穴・設計）

### P0（10 件）

| ID | 指摘概要 | 対象箇所 | 照合コード・根拠 | 解消方針 |
|---|---|---|---|---|
| **B-P0-01** | `allow-dev-mock-auth` の `127.0.0.1` 限定が Cloudflare Tunnel 経由の外部アクセスを全通過させる認証バイパス穴 | 3.2 #1, 3.4, 3.10.1 | `cloudflared` は `127.0.0.1:8789` へループバック接続 | `production=true && allowDevMockAuth=true` は JVM 起動時例外終了（Fail-Closed）。開発時でも `CF-Connecting-IP`/`CF-Ray`/`X-Forwarded-For` 付与時は `403` 拒否＋一時トークンヘッダ必須。本番 IP レート制限キーは `CF-Connecting-IP` |
| **B-P0-02** | Jukebox 認証プロキシが `MediaGateway` 署名鍵を保持しておらずトークン発行不能（TCB 破綻） | 3.4, 3.10.2, 3.10.4 | `JukeboxMediaHandler.java:251-275`, `JukeboxReadToken.java:59-119` | `fugu-map-gateway` に `media-gateway.secret` は渡さず、Paper 内部 RPC（`8790`）経由で可視性＋`allowSync` 再検証後に短命 `JukeboxReadToken`（60〜120秒）を発行しループバック取得のみに使用 |
| **B-P0-03** | `fugu-core-api` は純 Java（`paper-api` 非依存）のため `DeathLifecycleSpi` が Bukkit `Item` 参照を受け取れずビルド不能 | 3.3.3, 4 B-242a | `fugu-core-api/build.gradle.kts:1-14` | 引数を純 Java DTO（`escrowId`, `playerUuid`, 座標, 期限, スタック/個数, サマリー, `List<UUID> spawnedItemEntityIds`）とし、`dropItems` 同一メインスレッド上で同期通知→`fugu-map` が `Bukkit.getEntity(uuid)` 解決して PDC 刻印 |
| **B-P0-04** | `PlayerDeathEvent` から地面 `Item` 実体取得不可＋`DeathKeepListener` 実行順による `EMPTY_DEATH` 重複・旧エスクロー誤結合 | 3.3.3, 3.8 | `DeathKeepListener.java:69-103`, `DeathEscrowStore.java:70-148` | 直接ドロップは一時マーカー PDC を付与し直後の `ItemSpawnEvent` で即剥離→`Item` エンティティ PDC へ移設（スタック互換性維持）。同一死亡 `(playerUuid, tick)` で `DeathKeep` 相関し重複作成防止、旧エスクローは `escrow_id` で既存行を更新 |
| **B-P0-05** | 制限ワールド判定 `fugu_raid_*` が実在する `fugu_raid`（および設定可変ワールド名）と不一致 | 3.5 | `fugu-raid/config.yml:4` (`world: fugu_raid`), `fugu-rpg/config.yml:39` (`fugu_hunt_arena`) | ブラックリスト廃止、許可ワールド明示ホワイトリスト（既定 `world, world_nether, world_the_end`）の Fail-Closed 判定へ変更 |
| **B-P0-06** | Wave 4 (`B-242d`) 依存の `FuguIdentityLookupService` 実装が Wave 5 (`B-242e`) にあり依存逆転 | 4, 5.1 | Wave 4/5 担当モジュール表 | `FuguIdentityLookupService` 実装（`fugu-discord-hub`）を Wave 2（Lane B2）へ前倒し |
| **B-P0-07** | ステートレス Cookie と「ログアウト/BAN/アンリンク即時失効」の矛盾＋オフライン BAN/ギルド脱退検知経路欠落 | 3.10.1 | `fugu-discord-hub`（`AccountUnlinkedEvent`/`GuildMemberRemoveEvent`/Ban 監視未定義） | Gateway 側永続 SQLite セッション台帳 `sessions.db` に `session_id`・`revoked` を保持し Cookie には署名付き `session_id` のみ格納。Paper 側で `AccountUnlinkedEvent`・JDA `GuildMemberRemoveEvent`・`PlayerKickEvent`/30 秒周期 `BanList` 照合の 3 系統から即時失効プッシュ。Paper 切断時は再検証期限超過で Fail-Closed `4401` |
| **B-P0-08** | Greedy Meshing × 単一 `2048x2048` 2D アトラスで繰り返し UV が隣接テクスチャへ滲み破綻 | 3.9 | 3.9 Greedy Meshing ＆ 2D アトラス指定 | WebGL2 `THREE.DataArrayTexture`（`sampler2DArray`・ハードウェア `RepeatWrapping`＋ミップマップ）へ変更（または `fract`＋`textureGrad` カスタムシェーダ） |
| **B-P0-09** | Paper 26.2 バニラ `/w`/`/msg`/`/tell` が `EntityArgument.players()` で MC オンライン限定のため「Web のみ閲覧中」へ送信不能＋`/r` 不在 | 2, 3.1, 4 B-242e | 全 `plugin.yml` に `w`/`msg`/`tell`/`r` 未登録 | `fugu-map` で `w`/`msg`/`tell`/`r`/`reply` を優先登録し、宛先補完に「MC オンライン ∪ 認証済み Web 閲覧中」を統合（セレクタ `@a` 拒否、重複なし配信、直近相手返信、プライバシー仕様明記） |
| **B-P0-10** | `IdentityRegistry` が無同期の単一 JDBC `Connection` を共有しており Web OAuth 並行照合で DB 競合・例外発生 | 3.3.2, 4 B-242a | `IdentityRegistry.java:20-129` | `synchronized (dbLock)` 直列化＋`PRAGMA journal_mode=WAL; busy_timeout=5000;`＋`person_id` インデックス＋並行 `bind()`/`findActivePrincipals()` マルチスレッド単体テストを追加 |

### P1（18 件）

| ID | 指摘概要 | 対象箇所 | 解消方針 |
|---|---|---|---|
| **B-P1-01** | `fugu-companion-bridge` が対象モジュール・Wave・テスト一覧から欠落（`parseVisibility("party")` が `empty`、`CoordsGui`/`plugin.yml` 未更新） | 1, 3.3.1, 4, 5.1 | `fugu-companion-bridge` を対象・Wave 2 Lane B1・5.1 へ追加、`PARTY` 解放・`CoordsGui` ボタン・`plugin.yml` usage 更新を明記 |
| **B-P1-02** | Web→Discord 転送での `@everyone`/`@here`/ロールメンション爆撃と `EmojiCatalog.canUse` ロール制限バイパス | 3.3.4, 3.10.3 | Discord 送信時 `allowedMentions=[]`＋Markdown 無害化、Web 絵文字送信＆ピッカーで `EmojiCatalog.canUse` 強制、ミュート判定元明記 |
| **B-P1-03** | CSP `img-src 'self' data: blob:` が Discord カスタム絵文字画像を遮断（絵文字プロキシ未定義） | 3.4, 3.10.3 | `/map/api/emojis/{id}` 認証プロキシ（`EmojiCatalog` 登録済み `^\d{17,20}$` 限定・64 KiB 上限・リダイレクト禁止）を追記 |
| **B-P1-04** | 状態変更 HTTP API の CSRF 防御不足＋`www.knt5.com` Cookie/Origin 分断＋OAuth `state`/PKCE 保管未定義 | 3.6, 3.10.1 | 全状態変更は POST/PUT/DELETE 限定＋`Origin`＋`X-Fugu-CSRF: 1` 検証、`www.knt5.com/map*` は `301` で `knt5.com` へ正規化、OAuth `state`/PKCE の有界マップ（1024件・TTL 5分・単回消費）明記 |
| **B-P1-05** | `127.0.0.1:8790` 内部ストリームの双方向認証・リプレイ防止・再接続時 `FULL_SYNC` 完了前 Fail-Closed 抑止が未定義 | 3.4, 3.6 | ループバック限定＋双方向 HMAC-SHA256 チャレンジ応答（双方 32B ノンス＋`±30s`＋`deployment-id`）＋5 秒ハートビート＋再接続時 `FULL_SYNC` ACK まで外部配信 Fail-Closed |
| **B-P1-06** | `APPROXIMATE` 100m ぼかしが格子境界 `x=100k` 固定＋セッション毎ソルト変更で交差特定可能＋TAB との整合未定義 | 3.5 | 日次＋ワールド別 HMAC 原点オフセット格子 `floor((x+offset)/100)*100-offset+50`（Y 非公開）へ変更し TAB 側との整合方針を明記 |
| **B-P1-07** | パーティ脱退/キック・可視性変更・透明化・スペクテイター・制限世界入場時の視点＆ナビ即時強制解除＋OP 透明化仕様の曖昧さ | 3.3.1, 3.5 | 各イベントで即時 `pov_revoked` 送信＋ナビ強制終了を明記。透明化・スペクテイター時は OP 含め `SELF` 以外全員から完全非表示へ統一 |
| **B-P1-08** | Jukebox 上流 30 秒タイムアウト/16 ストリーム上限破綻・`VANILLA_DISC` 欠落・非公開化時 WS 即時停止・ブラウザコーデック未定義 | 3.3.5, 3.10.4 | 512KiB〜1MiB Range チャンク中継で即時スロット解放、WS `jukebox_sync`/`jukebox_revoke` 即時停止＆ドリフト `>350ms` 補正、`VANILLA_DISC` は表示のみ、Chromium/Firefox 正式対応・Safari 案内を明記 |
| **B-P1-09** | 汎用パーティのエッジケース未定義（12 個到達時衝突・リーダー脱退委譲・オフライン保持・既所属・異ディメンション・`RaidParty` 並存） | 2, 3.1, 3.7 | 12 個到達時ルール（ユーザー確認対象）・リーダー最古参委譲・オフライン永続保持＆キック可・異ディメンション表示・`/raid party` 独立並存を明記 |
| **B-P1-10** | 死亡アイテム追跡のホッパー/奈落/他者拾得誤分類・異死亡マージ汚染・アクティブ保護暴走・真エンチャント PDC 欠落 | 3.7, 3.8 | `EntityRemoveEvent`＋`EntityPickupItemEvent`（本人/他者分離）＋`InventoryPickupItemEvent` 統一、異 `death_id` マージ禁止、アクティブ保護ハード上限（20 件/7 日）、真エンチャント PDC 参照＆カスタム名サニタイズ |
| **B-P1-11** | ネザー天井カット `y>=127` のみでは `y=122..126` のネザーラック層で地下が隠蔽される | 2, 3.9, 5.1 | 2D は `y=122` 下向き空洞走査、Web 3D は自動天井層スキップ＋手動 Y スライススライダーを仕様化 |
| **B-P1-12** | バイオーム着色（草/葉/水グレースケール）・非立方体（階段/ハーフ/柵/花/水）・隣接チャンク境界カリング・初回スキャン負荷設計抜け | 3.9 | `ChunkSnapshot(includeBiome=true)`＋境界 1 列＋同一ティックカスタムブロック不変 DTO、バイオーム LUT 頂点カラー、非立方体 4 区分描画、`getChunkAtAsync(..., false)` 同時上限 16＋即解放 |
| **B-P1-13** | `B-233` 未マージ前提のコンパイル契約曖昧・`facing` 回転欠落・`BlockScriptVm` 状態変更通知欠落・64 KiB 超過リスク | 1, 3.2 #5, 3.9 | `B-242a` に最小読取 SPI（または `B-233` 同一契約）で `facing`・`onCustomBlockVisualChanged` を含め、テクスチャサイズ上限を `B-233` 計画書と完全一致させる |
| **B-P1-14** | Mojang スキン URL 取得元・オフライン/テストボット扱い・未知 UUID 列挙 DoS 対策が未定義 | 3.4, 3.10.3 | Paper `PlayerProfile#getTextures()` から `player_profiles` キャッシュ、未登録 UUID は `404` 即拒否、ボット/失敗時は組み込み Steve/Alex フォールバック |
| **B-P1-15** | `CombatHudLayoutScreen` 9 パーツ化による `640x360` 幅破綻・`MAP_NAV_HUD` のツールバー裏隠れ・レイドプレビュー重なり・Row 3 未定義 | 3.3.8, 4 B-242c | ツールバー 3 段化/切替、上部中央パーツ選択時 `toolbarY()` 自動退避、レイドプレビュー時 `MINIMAP_HUD`/`MAP_NAV_HUD` 非表示、`MINIMAP_HUD` 用 Row 3 を明記 |
| **B-P1-16** | `map.db` カラム/インデックス不足・1Hz 書込による WAL 肥大化・`B-221` 未マージスクリプト依存 | 3.7, 3.8, 4 B-242e | `death_records` 4 カラム・6 インデックス・`schema_meta` Fail-Closed 版検査・`wal_checkpoint(TRUNCATE)`、デスポーン永続化 10 秒バッチ化、`B-221` 未統合時単独スクリプト分岐を明記 |
| **B-P1-17** | `.gitignore` への `*.secret` 追加が Wave 5 先送り（Wave 2〜4 で誤コミット危険） | 3.10.2, 4 | Wave 1 (`B-242a`) 最優先タスクへ前倒し＋`git check-ignore` テスト追加 |
| **B-P1-18** | WS 同時接続/購読 DoS 上限・Web 由来チャンクロード遮断・10Hz 帯域・1P 頭部遮蔽・Three.js 同梱/Playwright 前提未定義 | 3.6, 3.9, 3.10, 4 B-242d | 1 ユーザー 3 WS/全体 64〜128 WS/購読 4 回/秒/ログイン 10 回/分上限、Web 要求での Paper チャンクロード絶対禁止、バイナリ差分 10Hz、1P 自頭非表示、Three.js ESM `vendor/` 同梱＆ユーザー範囲 Playwright 実行前提を明記 |

### P2（7 件）
- **B-P2-01**: `B` キー操作フロー（軽量モーダル vs 即時作成）と制限ワールド内 `/coords` ガード明確化
- **B-P2-02**: `MapEventProvider` 出力のホワイトリスト通過（`/hunt arena colosseum` vs `/hunt arena here` 整合）
- **B-P2-03**: `player_profiles` キャッシュによる MC 名変更・オフライン表示名鮮度維持
- **B-P2-04**: リスポーン時の既存 `DeathKeepListener` 通知＋`DeathKeepGui` 自動オープンとの UX 統合（重複回避）
- **B-P2-05**: `FMP1` 内の軽量 `op` 分離（`ACTOR_DELTA` のみ高頻度送信）
- **B-P2-06**: `CombatHudLayoutScreen`「標準」「全リセット」時の `MapClientSettings` 4 設定の扱い明記
- **B-P2-07**: UAC 方針の `AGENTS.md` 文言との整合注記（※注: 2026-12-13 の最新 `AGENTS.md` 更新で改定反映済みのため、最新版文言と整合確認のみ実施）

---

## 2. パトロール A 監査結果（実コード参照・識別子/ポート・他計画書整合）

### P0（4 件）

| ID | 指摘概要 | 対象行 | 照合コード・根拠 | 解消方針 |
|---|---|---|---|---|
| **A-P0-01** | `fugu-core-api` 純 Java 制約により `DeathLifecycleSpi` が Bukkit `Item` 参照を受け取れない（`B-P0-03` と重複） | L118, 268-269 | `fugu-core-api/build.gradle.kts:1-14` | 純 Java DTO＋`List<UUID> spawnedItemEntityIds` に統一 |
| **A-P0-02** | `CoordinateShareService.parseVisibility("party")` が `empty` 返却＆`fugu-companion-bridge` 欠落＆`CoordsGui` 未対応（`B-P1-01` と重複） | L11, 110-112, 268-269 | `CoordinateShareService.java:57`, `CoordsCommand.java:47-53`, `CoordsGui.java:20-59` | `fugu-companion-bridge` を対象・Wave 2・テスト一覧へ追加し 4 モード解放 |
| **A-P0-03** | 制限ワールド `fugu_raid_*` が実ワールド名 `fugu_raid` と不一致（`B-P0-05` と重複） | L179 | `RaidConfig.java:33-34`, `HuntColosseumService.java:28, 63-68` | 許可ワールド明示ホワイトリスト（Fail-Closed）＋設定値動的照合の二重防御 |
| **A-P0-04** | UAC 方針記述と worktree 内 `AGENTS.md`（旧版）の整合ズレ（`B-P2-07` と関連） | L92, 280 | 本家 `AGENTS.md` は 2026-12-13 改定済みだが worktree 分岐元 `e6e25c13` は旧文言 | ユーザー範囲常駐（タスクスケジューラ現行ユーザー登録等）を既定とし、管理者権限必須時のみユーザー事前確認＋明示承認＆必要時 `NEEDS-ADMIN.md` 記録、プレイヤー側 100% UAC 不要と明記 |

### P1（10 件）

| ID | 指摘概要 | 対象行 | 解消方針 |
|---|---|---|---|
| **A-P1-01** | `TraderSpawnService` / `TraderCatalog` に 9 商人座標キャッシュが実在しない | L132 | Lane B2 で `fugu-villager-bridge` に商人座標キャッシュ＋永続化を新設 |
| **A-P1-02** | 釣り/ナブラ/虹モブ/クレイジーパック/コマバトルのフィールドが `private`・公開スナップショット API 欠如 | L128-131 | Lane B2 で各サービスへ読み取り専用スナップショット API を追加しメインスレッド解決 |
| **A-P1-03** | `PlaybackSession.Mode` 実名は `PLACED/BACKPACK/VANILLA_DISC`、`vizSample` は `LibraryStore#loadVizFile` 経由（`B-P1-08` と補完） | L122-125 | 3 モード整合・`VANILLA_DISC` 表示のみ対応・`LibraryStore#loadVizFile` 算出を明記 |
| **A-P1-04** | `CombatMotionBroadcaster` 行ズレ（実送信 L111-225）＆ `ActorMotionOp (PLAY/STOP/HITSTOP)`・v2 `targets` 欠落 | L126-127 | 参照行訂正＋`ActorMotionEvent` DTO（`op`＋`targets`）へ拡張 |
| **A-P1-05** | `B-233` `CustomBlockService` 未実装状態・`facing`/`state` 通知契約詳細の齟齬（`B-P1-13` と重複） | L31, 104, 239 | `B-242a` で最小読取 SPI（`facing`/変更通知含む）を `fugu-core-api` へ確定配置し `B-233` と相互整合 |
| **A-P1-06** | `B-236` の `M/B/N` 未割当テスト方針との引き継ぎ契約未明記 | L32, 45, 91, 272, 296 | `B-236` 予約帯 `M/B/N` を `B-242` 内蔵マップが正式引き継ぎし、キー重複ゼロテストを更新する手順を明記 |
| **A-P1-07** | `.gitignore` に `*.secret` 不在なのに更新が Wave 5 先送り（`B-P1-17` と重複） | L250-252, 274 | Wave 1（`B-242a`）最優先へ前倒し＋`git check-ignore` テスト追加 |
| **A-P1-08** | `B-221` 未存在スクリプト依存＋`verify-slots-init.ps1` スロット別ポート表・`stage-prod-26.2.ps1` 4 箇所・`live-test`/`real-client-test` 連携抜け（`B-P1-16` と補完） | L29, 167, 274, 303, 310 | 未統合時単独スクリプト分岐、スロット別ポート表（`slot-1: 8789/8790`, `slot-2: 8889/8890`, `slot-3: 8989/8990`）、配備＆検証スクリプト連携 4 点を明記 |
| **A-P1-09** | `CombatHudLayoutScreen` 9 パーツ化時の幅破綻・`MAP_NAV_HUD` ツールバー裏隠れ・Row 3 保存同期（`B-P1-15` と重複） | L44, 133-136, 271-272 | 3 段化/切替＋上部中央選択時 `toolbarY()` 下部退避＋`MINIMAP_HUD` 用 Row 3 明記 |
| **A-P1-10** | `cloudflare/config.yml.example` の `www.knt5.com` 対称ルートと 301 正規化抜け（`B-P1-04` と重複） | L102, 194, 274 | `knt5.com`＋`www.knt5.com` 対称追記＋`www.knt5.com/map*` の `301 https://knt5.com/map*` 正規化を明記 |

### P2（4 件）
- **A-P2-01**: `fugu-map-core` を `fugu-jukebox-core` 準拠で `fugu-companion-client` (`api`) と `fugu-companion-fabric` (`implementation` + `include`) で共有（二重コーデック廃止）
- **A-P2-02**: `fugu:map_*` は独立 Play チャンネル（`PayloadTypeRegistry` 登録、`CompanionChannel` 変更不要）、未対応クライアント無害スキップ＆本番時 Mod 版バンプ方針を明記
- **A-P2-03**: ピン色は `MINECRAFT-UI-DESIGN-SYSTEM.md` §2.5 染料パレット（12 色プリセット）限定、`EMPTY_DEATH` 縮小はアイコンのみ（文字 `1.0x`＋`TEXT_MUTED` 厳守）
- **A-P2-04**: `RaidCommandGuard` のレイド中挙動（`/w`/`/r` 許可、`/party`/`/map` 遮断）および `BOT_HITS=0`/`JIJ_BOT_HITS=0` の JAR/JiJ Zip エントリ検証コマンドを明記

### 非衝突・実在確認済み（パトロール A 保証）
- **4B マジック（`FMP1`/`FMT1`/`FMW1`/`FMG1`/`FM3D`）**: 全ソースコード衝突ゼロ
- **PluginMessage チャンネル（`fugu:map_state_s2c`/`fugu:map_tile_s2c`/`fugu:map_action_c2s`）**: 全既存 `fugu:*` 衝突ゼロ
- **ポート（`8789`/`8790`）**: 既存全コード・スクリプト衝突ゼロ（スロット並列時はオフセット表で分離）
- **コマンド（`/party`/`/map`/`/w`/`/msg`/`/tell`/`/r`/`/reply`）**: 全 `plugin.yml` 衝突ゼロ
- **バッチ番号 `B-242` / `/menu` カテゴリ ID（`adventure`/`social`）**: 衝突ゼロ・`B-236` 一致

---

## 3. 統合サマリー（重複排除後）
- **ユニーク P0**: 12 件（B 10 件 + A 独自 1 件 [`A-P0-04`] + A/B 昇格 1 件 [`A-P0-02`/`B-P1-01`]）
- **ユニーク P1**: 21 件
- **ユニーク P2**: 10 件
- **ユーザー追加確認 4 項目の確定結果（2026-12-13）**:
  1. パーティ一時ピン全体 12 個到達時（本人 3 個未満）: **エラーで拒否（手動削除待ち・他人のピンを自動削除しない）**
  2. `B` キー個人ピン作成: **モーダルなしで即座に現在地へ `ピン #N` 作成**（編集は全体マップから）
  3. アイテムあり死亡（未回収）保護上限: **最大 50 件・期限なし保護**
  4. HUD エディタ「全リセット」時のミニマップ 4 設定: **レイアウトも 4 設定も全初期化**
- **計画書 v2 改定**: 上記 4 確定仕様および A・B 両班の全指摘（ユニーク P0: 12 / P1: 21 / P2: 10）を `docs/batches/B-242-FUGU-MAP-UNIFIED-SYSTEM.md` v2 へ 100% 反映済み。
---

## 4. 独立再パトロール（Round 2: v2 確認監査 `ses_d92308bc9ffeg4giWDv65aF02u`）

- **判定**: 残存 `P0=0`（初回ユニーク P0: 12/12・P1: 21/21 すべて解消確認、全マジック `FMP1`/`FMT1`/`FMW1`/`FMG1`/`FM3D`/`FMA2` およびスロット別ポート `8789/8790`・`8889/8890`・`8989/8990` の非衝突を grep 実証）。v2 新設箇所に新規 **P1: 4 件 / P2: 4 件** を検出。

| ID | 種別 | 指摘概要 | v3 での解消内容 |
|---|---|---|---|
| **R-P1-01** | P1 | `EntityRemoveEvent` 除外に `Cause.PICKUP` 欠落＆部分拾得未考慮で本人回収が `LOST` 誤分類 | `UNLOAD/MERGE/PICKUP` 除外＋追跡 `Set<UUID>` 冪等除去＋`EntityPickupItemEvent(getRemaining() > 0)` / ホッパー部分吸引の残存継続＋一部回収＆一部喪失の内訳明示を §3.8・§4・§5.1 へ反映 |
| **R-P1-02** | P1 | アクティブ 50 件満杯時の 51 件目に丸腰 `EMPTY_DEATH` が既存アクティブを押し出す論理穴 | 50 件アクティブ満杯時は新規アクティブのみ最古退避、新規 `EMPTY_DEATH` は既存 50 件保護＆記録スキップへ修正（§3.1・§3.8・§5.1） |
| **R-P1-03** | P1 | v2 新設マジック `FMA2` の仕様・担当 Wave・単体テスト・第 6 章依頼文欠落 | `FMA2` v1（Web 10Hz プレイヤー状態バイナリ差分）を §3.6・§4（Wave 1/Wave 4）・§5.1・§6 へ一貫追記 |
| **R-P1-04** | P1 | Wave 2 Lane B1（`fugu-map` 新設）の担当モジュールに `settings.gradle.kts` 欠落 | Wave 2 Lane B1 へ `settings.gradle.kts` 追記＋Wave 1→2→4 直列 `include` 明記 |
| **R-P2-01** | P2 | §4 Wave 2 のインデックス数表記ズレ（6→7） | 「全 9 テーブル・7 インデックス」へ一致修正 |
| **R-P2-02** | P2 | §3.4 Jukebox カバー URL `cover/{hash}` と RPC 引数 `sessionId` のズレ | `/map/api/jukebox/cover/{sessionId}` へ統一 |
| **R-P2-03** | P2 | TAB `APPROXIMATE` 時 Y 省略の実装対象クラス明記不足 | §3.3 #1・§4 Wave 2 へ `FuguCoordsExpansion` / `CoordinateMessages.tabLine` の Y 省略を明記 |
| **R-P2-04** | P2 | `/map/api/emojis/{id}` 上流経路の二択残り | `EmojiCatalog` 登録 ID 限定 `https://cdn.discordapp.com/emojis/{id}.{png|gif}?size=64` 厳格 allowlist＋Gateway ローカル LRU へ一本化 |

- **v3 改定**: 上記 8 件（P1: 4 / P2: 4）すべて `docs/batches/B-242-FUGU-MAP-UNIFIED-SYSTEM.md` v3 へ反映済み。
---

## 5. 独立最終確認パトロール（Round 3: v3 確認監査 `ses_d92308bc9ffeg4giWDv65aF02u`）

- **最終判定**: **PASS（`P0=0 / P1=0 / P2=0`）**
- **検証対象**: `docs/batches/B-242-FUGU-MAP-UNIFIED-SYSTEM.md`（v3・全 372 行）
- **確認結果**:
  - Round 2 検出の P1 4 件（`R-P1-01`〜`R-P1-04`）および P2 4 件（`R-P2-01`〜`R-P2-04`）が全 8 件解消済みであることを該当行番号付きで実証。
  - 初回パトロール A・B の全ユニーク P0（12 件）・P1（21 件）・P2（10 件）およびユーザー確定 4 項目の退行・消し忘れゼロを確認。
  - `git status --short` は `docs/batches/B-242-FUGU-MAP-UNIFIED-SYSTEM.md` と `docs/audits/2026-12-13-B-242-plan-preaudit.md` の 2 ファイルのみ（`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・実装コード・本番・`pins.json` 未接触）。
- **最終監査提出**: 準備完了（`PASS`）。
