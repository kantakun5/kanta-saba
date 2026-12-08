# B-203 — Jukebox ゲーム内楽曲検索（Apple カタログ / YouTube / Spotify）＆ プレイヤー個別サブスク連携（Apple Music / Spotify / YouTube Music）

- 作成: 2026-12-06
- 状態: **CLOSED PASS**（2026-12-07 検証完了）
- ブランチ / worktree: `feat/b203-jukebox-search-and-subscriptions` (`curious-meadow`)
- 関連正本: [B-195-JUKEBOX-HUD-CUSTOMIZER-AND-SUBSCRIPTION-IMPORT.md](./B-195-JUKEBOX-HUD-CUSTOMIZER-AND-SUBSCRIPTION-IMPORT.md) / [B-165-JUKEBOX-MAIN-PORT-MC-UI-SYNC-LISTEN.md](./B-165-JUKEBOX-MAIN-PORT-MC-UI-SYNC-LISTEN.md) / [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md)

---

## 1. ゴール / 非ゴール

### ゴール
1. **ログイン不要・全員 ¥0 のゲーム内楽曲検索 (`/jb` Tab 5「探す・連携」 & `/jb search <query>`)**:
   - `/jb` 画面の右石トレイ上部クリエイティブタブを 5 タブ構成（`ライブラリ` / `アルバム` / `イコライザ` / `同期・設定` / `探す・連携`）へ拡張（既存 Tab 0〜3 のインデックスと挙動は 100% 維持）。
   - 曲名・アーティスト名を入力して即検索でき、検索ソースを **`Apple カタログ`**（公開 iTunes Search API・公式高解像度ジャケット付き・無料ログイン不要）、**`YouTube 検索`**（`yt-dlp --flat-playlist ytsearch8:`・歌ってみた/ボカロ/MV対応）、**`Spotify 検索`**（プレイヤー個別の Spotify 連携時）で切替可能にする。
   - 各検索結果行に実ジャケットサムネイル（JPEG/PNG をオフスレッド `ImageIO` デコード → 64×64 PNG → `NativeImage` GPU 登録）、曲名・アーティスト・再生時間、1クリック **`＋追加`** と **`▶即再生`**（取り込み完了後にサーバー側で自動再生開始）を配置する。
   - 非 Mod プレイヤー向けフォールバックとして `/jb search <query>`（上位結果をチャットへ提示＋クリック補完）および `/jb ui search|discover|sub` タブ指定を追加し、`companion-required: false` を維持する。
2. **プレイヤー個別ローカル完結サブスク連携（Apple Music / Spotify / YouTube Music 全 3 サービス対応）**:
   - 認証情報・ブックマークはすべて **各プレイヤーのローカル PC (`<gameDir>/config/fugu-companion/jukebox-subscriptions.json`) にのみ保存**し、Minecraft サーバーや他プレイヤーへは一切送信しない。
   - **Apple Music**:
     - **無料ゼロ設定モード（即利用可能・¥0）**: Apple カタログ検索に加え、**マイプレイリスト・アルバム登録（ブックマーク）** に対応。公開 Apple Music プレイリスト/アルバム URL を 1 回貼ってローカル保存すると、`/jb` 内で `開く` → 収録曲一覧をライブ取得・表示し、1 曲ずつ `＋追加`/`▶即再生` または `全曲取込` できる。
     - **公式 Apple MusicKit ログイン枠**: Apple Developer Token を貼り付けるとローカルループバック (`127.0.0.1:<ephemeral>/apple-login`) で公式 MusicKit JS v3 認証ページを開き、`Music-User-Token` を取得して非公開ライブラリプレイリスト (`/v1/me/library/playlists`) へ直接アクセス可能にする。
   - **Spotify**:
     - ブラウザ **OAuth 2.0 PKCE (S256)** ローカルループバック (`127.0.0.1:<ephemeral>/callback`) 連携。定数時間 `state` 検証付き。2026 年 Spotify Dev Mode の 5 人上限も回避できるよう各プレイヤーが任意の Client ID を画面内から設定可能。連携後は非公開/コラボプレイリスト (`/v1/me/playlists`)・「お気に入りの曲」(`/v1/me/tracks`)・収録曲一覧・Spotify 楽曲検索 (`/v1/search?type=track`) をゲーム内で直接操作できる。
   - **YouTube / YouTube Music**:
     - Google **OAuth 2.0 PKCE (S256)** (`youtube.readonly` スコープ) 連携。非公開/限定公開プレイリスト (`playlists?mine=true`)・高評価リスト (`LL`)・収録曲をゲーム内表示し、1 クリック取込・即再生できる。

### 非ゴール
- Spotify / Apple Music / YouTube Music の DRM 復号や有料ストリーム直接ダウンロードは一切行わない（取り込み音声は既存の `SafeEgressProxy` + `UrlSafety` + `yt-dlp` + `ffmpeg` + `JobByteBudget` + `QuotaManager` + 50 曲上限パイプラインのみを使用）。
- サーバー側へプレイヤーの OAuth トークン・Developer Token・Client Secret を保存・送信・ログ出力しない。
- 本番サーバー設定・本番プレイヤー DB・`pins.json`・本番 Gateway への変更は行わない。

---

## 2. モジュール別設計

### 2.1 `fugu-jukebox-core`（純 Java / ネットワークゼロ）
- `CatalogSearchModels.java`:
  - 不変レコード: `SearchSource` (`APPLE`, `YOUTUBE`, `SPOTIFY`), `CatalogSearchItem`, `SubscriptionProvider` (`APPLE_MUSIC`, `SPOTIFY`, `YOUTUBE`), `PlaylistSummary`, `PlaylistTrackItem`。
  - 境界付き線形/深さ制限 JSON・NDJSON パーサー: iTunes Search API、YouTube `--flat-playlist --dump-json`、Spotify (`/v1/me`, `/v1/me/playlists`, `/v1/me/tracks`, `/v1/playlists/{id}/tracks`, `/v1/search`)、YouTube Data API v3 (`channels`, `playlists`, `playlistItems`)、Apple MusicKit (`/v1/me/library/playlists`, tracks)。
  - OAuth 2.0 PKCE ヘルパー (`generateCodeVerifier`, `computeS256Challenge`, `generateStateToken`)・厳格サムネイル URL 許可リスト検証 `isAllowedThumbUrl(String)`（HTTPS:443・IP/userinfo 拒否・`mzstatic.com` / `i.ytimg.com` / `yt3.ggpht.com` / `i.scdn.co` / `mosaic.scdn.co` / `spotifycdn.com` のみ許可）。
- `JukeboxProtocol.java`:
  - `OP_CATALOG_SEARCH` (`CATALOG_SEARCH`), `OP_SEARCH_RESULTS` (`SEARCH_RESULTS`), `OP_INGEST_SEARCH` (`INGEST_SEARCH`) およびシリアライズヘルパーを追加（プロトコル v1 後方互換）。

### 2.2 `fugu-jukebox`（Paper 26.2 サーバー）
- `IngestPolicy.java`: `buildMultiSearchMetadataArgs(ytDlpPath, proxyUrl, sanitizedQuery, limit)` を追加（`--ignore-config --no-exec --no-cookies --no-cookies-from-browser --flat-playlist --proxy <proxy> --dump-json -- ytsearchN:<query>`、引数空文字バリデーション強化）。
- `ExternalMetadataResolver.java`: `fetchItunesSearchJson(query, country, limit, deadlineMs, cancelToken)` を既存の `fetchTextSafe` + `SafeEgressProxy` 上へ追加。
- `CatalogSearchService.java` (`AutoCloseable`): プレイヤー毎レート制限（10 回/分）・有界スレッドプール（2 worker / queue 16）・15 秒デッドラインで `APPLE`（iTunes Search API）と `YOUTUBE`（`yt-dlp --flat-playlist ytsearch8:`、ライブ除外・上限秒数フィルタ）を検索。
- `YtDlpIngestService.java`: `submit(..., boolean autoPlay)` と `submitSearchTrack(ownerUuid, title, artist, coverUrl, sourceKey, autoPlay)` を追加。完了コールバックへ `autoPlay` を引き継ぎ、単曲取り込み完了時にメインスレッドで `playbackManager.playTrack(...)` を自動実行。
- `ProtocolAuthRouter.java` & `JukeboxChannelHandler.java`: `CATALOG_SEARCH` / `INGEST_SEARCH` の厳格入力検証・レート制限・ディスパッチ、および `INGEST_URL` の任意 `autoPlay` フラグ対応を追加。
- `JukeboxCommand.java`: `/jb ui search|discover|sub` および非 Mod 対応 `/jb search <query>` を追加。

### 2.3 `fugu-companion-client`（純 Java クライアント論理）
- `JukeboxLayoutMath.java`: 上部クリエイティブタブを 5 分割（`tabs.size() == 5`）し、`DiscoverTabLayout`（モード切替 `楽曲検索` / `サブスク連携`、検索ソース 3 ボタン、検索入力＋検索ボタン、状態バー、結果リスト、プロバイダ 3 ボタン、認証/設定バー、URL/設定入力＋実行ボタン、プレイリスト詳細ヘッダー `戻る`/`全曲取込`、一覧ウェル）を定義し、6 解像度（`854x480`〜`320x200`）の非重なり不変条件をテストで保証。
- `JukeboxUiLabels.java`: `TAB_DISCOVER = "探す・連携"`, `TAB_EQ = "イコライザ"` および検索・サブスク連携ラベル定義。
- `JukeboxSubscriptionStore.java`: `<gameDir>/config/fugu-companion/jukebox-subscriptions.json` の原子的保存（一時ファイル書込→置換、POSIX 環境では所有者限定 600 権限、秘密値の非ログ出力）。
- `JukeboxOAuthLoopbackServer.java`: `127.0.0.1:0` 専用ループバックサーバー（`GET /callback` 定数時間 `state` 検証、Apple MusicKit 用 `GET /apple-login` + `POST /apple-callback` CSRF `state` 検証・サイズ上限、180 秒自動終了）。
- `JukeboxSubscriptionClient.java`: 非同期 `HttpClient` による Spotify PKCE / YouTube PKCE / Apple Music 無料公開ブックマーク解決 / Apple MusicKit API 取得（全リクエスト HTTPS:443 ホスト許可リスト・2 MiB 上限・リダイレクト制限）。

### 2.4 `fugu-companion-fabric`（Fabric 26.2 クライアント UI & ネットワーク）
- `JukeboxClientState.java` / `JukeboxWireHelpers.java` / `JukeboxNetworking.java`: `SearchResultSnapshot`, `OP_SEARCH_RESULTS` 受信、`parseTab` の Tab 4 (`search`/`discover`/`sub`/`subscriptions`) 対応、`CATALOG_SEARCH` / `INGEST_SEARCH` / `INGEST_URL(autoPlay)` 送信。
- `RemoteCoverCache.java`: `CatalogSearchModels.isAllowedThumbUrl` で検証済みのサムネイルのみ HTTPS 取得（2 MiB 上限）→ オフスレッド `javax.imageio.ImageIO` デコード → 64×64 PNG 変換 → `NativeImage` GPU 登録（64 件 LRU・切断/リロード時確実解放）。
- `JukeboxClientMod.java`: `RemoteCoverCache`, `JukeboxSubscriptionStore`, `JukeboxSubscriptionClient` の初期化・tick・切断クリーンアップを統合。
- `JukeboxSettingsScreen.java`: Tab 4 (`探す・連携`) の描画・マウスクリック・ホイールスクロール・Enter 検索・プロバイダ連携・ブックマーク展開・即再生 UI を実装。

---

## 3. セキュリティ不変条件

1. **シークレット隔離**: プレイヤーの OAuth トークン・リフレッシュトークン・Apple Developer Token・Music User Token はローカル JSON のみに保存し、MC プラグインチャネル・サーバーログ・クライアントログへ一切出力しない。
2. **CSRF / ループバック保護**: ローカルコールバックサーバーは `127.0.0.1` のみにバインドし、`MessageDigest.isEqual` による定数時間 `state` 検証＋ 1 回限り自動終了＋ 180 秒タイムアウトを強制する。
3. **SSRF / 帯域 / メモリ防御**: サーバー側検索は 100% `SafeEgressProxy` + `UrlSafety` を経由。クライアント側サムネイル取得と公開ブックマーク取得は厳格 HTTPS:443 許可ホスト限定＋ 2 MiB ストリーミング上限を適用する。
4. **DRM 非回避**: すべての音声インジェストは既存の `YtDlpIngestService`（公開 YouTube 音声一致 + `JobByteBudget` + `QuotaManager` + 50 曲上限）を通過する。

---

## 4. 検証結果（全ゲート PASS）

- **単体テスト（全 4 モジュール 597/597 PASS・fail=0 / skip=0）**:
  - `fugu-jukebox-core`: 61/61 PASS（`.webp` / YouTube 署名付き `?sqp=` 除外、`OAuthTokenResult.toString()` マスク含む）
  - `fugu-jukebox`: 76/76 PASS（切断再接続による検索レート制限バイパス防止・`ProtocolAuthRouter` / `CatalogSearchService` 検証含む）
  - `fugu-companion-client`: 305/305 PASS（5 タブ＆`DiscoverTabLayout` 6 解像度非重なり・`subsRows(5, 13)` 検証含む）
  - `fugu-companion-fabric`: 155/155 PASS（クロスホスト認証リダイレクト拒否・認証キャンセル・世代ガード、`compileClientBotJava` 含む）
- **JAR ビルド＆ボット混入検査**: `:fugu-jukebox:jar` / `:fugu-companion-fabric:jar` 成功（`BOT_HITS=0` / `JIJ_BOT_HITS=0`）。
- **独立コードパトロール（2 系統）**:
  - セキュリティ・プロトコル・並行性パトロール: R1（P0:0/P1:7/P2:5）→ 全件修正 → **R2 `GO`（P0:0/P1:0/P2:0）**
  - UI・レイアウト・UX・Bot パトロール: R1（P0:0/P1:8/P2:6）→ 全件修正 → **R2 `GO`（P0:0/P1:0/P2:1 → 残存 P2 も修正済み）**
- **実クライアント OpenGL 検証（`slot-3`・予約キュー経由・`jukebox-discover` 2 回連続 PASS）**:
  - R2 Run 1 (`20261207-010518-slot-3-p7060-jukebox-discover`): `reportPass=True`, `screenshots=6`, `fuguErrors=0`, `properties/ops sha256 match=True`, `JUKEBOX_CLEANUP ok`
  - R2 Run 2 (`20261207-010703-slot-3-p9952-jukebox-discover`): `reportPass=True`, `screenshots=6`, `fuguErrors=0`, `appleHits=8`, `ytHits=5`, `epTracks=4`, `autoPlayedTitle="C418  - Sweden - Minecraft Volume Alpha"`, `JUKEBOX_CLEANUP ok`
- **独立マルチモーダル Visual QA（`harness_bus_call_agy` / `gemini-4-neon-high`）**:
  - R1 で検出した YouTube `?sqp=` WebP 返却・Cut 06 静止 FFT＆3D ホログラム干渉・Cut 05 コントラスト＆薄石無効ボタン・P2 3 点を全件修正。
  - **R2 `PASS`（全 6 カット `01`〜`06` すべて PASS・P0:0 / P1:0 / P2:1 軽微メモ）**。
- **本番サーバー保護**: `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・本番プレイヤー DB・`secrets/` 一切未接触。
- **監査ログ**: [2026-12-07-B-203-verification.md](../audits/2026-12-07-B-203-verification.md)
