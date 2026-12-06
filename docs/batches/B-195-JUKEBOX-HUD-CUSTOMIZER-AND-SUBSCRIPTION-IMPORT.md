# B-195 — Jukebox 再生バー HUD カスタマイザ (`/menu` 統合) & Spotify / Apple Music 公開 URL・プレイリスト自動インポート

- 作成: 2026-12-06（旧仮番 B-192 は別バッチで確定済みのため B-195 へ採番統一）
- 状態: **CLOSED（PASS）** — 検証証跡: [2026-12-06-B-195-verification.md](../audits/2026-12-06-B-195-verification.md)
- ブランチ / worktree: `feat/b192-jukebox-hud-sub-import`
- 関連正本: [B-165-JUKEBOX-MAIN-PORT-MC-UI-SYNC-LISTEN.md](./B-165-JUKEBOX-MAIN-PORT-MC-UI-SYNC-LISTEN.md) / [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md)

---

## 1. ゴール / 非ゴール

### ゴール
1. **Part A — 再生バー 5 デザイン切替＆HUD エディタ統合・`/menu` 直通導線 (`fugu-companion-client` / `fugu-companion-fabric` / `fugu-command-hub` / `fugu-core-plugin`)**:
   - 既存の戦闘 HUD レイアウト編集画面（`CombatHudLayoutScreen`）へ `HudPart.JUKEBOX_HUD` を統合し、ドラッグ自由配置（中央スナップ・矢印微調整・自動配置切替）・拡縮（50%〜130%）・透過（20%〜100%）をローカル永続化する。
   - 再生バーの 5 テーマ（`STONE_FULL` 石造りフル / `WOOD_JUKEBOX` トウヒ木＆金縁 / `GLASS_MINIMAL` 透過ミニマル / `COMPACT_BAR` コンパクト横長 / `SLIM_SEEK` 超スリムバー）＋ジャケット表示 ON/OFF・ビジュアライザー表示 ON/OFF を 3 段目デザインバーから切替可能にする。
   - `/menu` 設定カテゴリへ「HUD配置・デザイン」（`hud_layout`、`keepOpen=false`）カードを追加し、`HUD表示` パネル内の「HUD配置・再生バーデザイン編集」ボタン、`/hud layout`・`/hud editor`、および `/jb` 設定タブ（Tab 4）の「再生バー編集」ボタンから直通で開けるようにする。
2. **Part B — Spotify / Apple Music 公開 URL・プレイリスト自動インポート (`fugu-jukebox-core` / `fugu-jukebox`)**:
   - `/jb add <url>` および Jukebox UI の URL 入力欄に **Spotify / Apple Music の公開曲・アルバム・プレイリスト URL** を貼るだけで、DRM 回避や外部 API キーを一切使わず安全に曲メタデータ（タイトル・アーティスト・ジャケット URL）を解決し、公開 YouTube 検索（`ytsearch1:`）へ自動マッチして通常の `yt-dlp` + `ffmpeg` + `ServerFftAnalyzer` + `CoverArtService` パイプラインで取り込む。
   - 複数曲（アルバム・プレイリスト）は既存のプレイリスト上限（`maxPlaylistItems <= 50`）・単一ジョブ容量予算（`JobByteBudget`）・クォータ管理・自動アルバム作成をそのまま適用する。

### 非ゴール
- Spotify / Apple Music の認証・Cookie 取り込み・DRM 復号・非公開プレイリストの取得は行わない（公開ページ・公開埋め込み・公開 iTunes Lookup のみ）。
- OAuth トークンや有料 API キーの発行・保存は行わない。
- 本番サーバー設定・本番プレイヤー DB への直接変更は行わない。

---

## 2. Part A: 再生バー HUD カスタマイザ & `/menu` 統合設計

- `fugu-companion-client`:
  - `JukeboxHudStyle`: 5 プリセット（`STONE_FULL`, `WOOD_JUKEBOX`, `GLASS_MINIMAL`, `COMPACT_BAR`, `SLIM_SEEK`）と基準サイズ定義。
  - `CombatHudLayout` / `CombatClientSettings`: `HudPart.JUKEBOX_HUD` 追加、`jukeboxHudStyle` / `jukeboxHudShowCover` / `jukeboxHudShowVisualizer` / `jukeboxHudCustomPosition` の永続化・リセット・後方互換読込。
  - `JukeboxHudLayout` / `JukeboxLayoutMath` / `JukeboxUiLabels`: 5 テーマ＋カバー/ビジュアライザー ON/OFF＋自由配置/自動回避の両立レイアウト計算、Tab 4 の「再生バー編集」ボタン配置。
- `fugu-companion-fabric`:
  - `CombatHudLayoutScreen`: `JUKEBOX_HUD` プレビュー・ドラッグ配置・3 段目デザインバー（テーマ / ジャケット / 波形 / 位置モード）。
  - `JukeboxNowPlayingHud`: 5 テーマ描画（Minecraft 石造り / トウヒ木＆金縁 / 透過ミニマル / コンパクト横長 / 超スリムバー）とスケール・透過適用。
  - `HubMenuScreen` / `CompanionNetworking` / `JukeboxSettingsScreen`: `/menu` からの即時起動・`hud_layout_open` / `hud_layout_editor` 通知ハンドリング・`/jb` Tab 4 直通ボタン・Tab 1 URL ヒント更新。
  - `JukeboxHudCustomizerBotScenario`: 実クライアント OpenGL 7 カット自動撮影シナリオ（`/menu` 設定 → `/hud editor` 実ルーティング起動＆ドラッグ → `WOOD_JUKEBOX` → `GLASS_MINIMAL` → `COMPACT_BAR` → `SLIM_SEEK` → `/jb` Tab 4）。
- `fugu-command-hub` / `fugu-core-plugin`:
  - `HubCatalog`: `settings` カテゴリへ `hud_layout` エントリー追加（`keepOpen=false`）。
  - `CoreHubPanelProvider` / `HudCommand`: `hud` パネルへ `open_hud_editor` アクション追加、`/hud layout` および `/hud editor` で `hud_layout_open` 通知送出。

---

## 3. Part B: Spotify / Apple Music 公開 URL・プレイリスト自動インポート設計

### 3.1 `fugu-jukebox-core`: `ExternalMusicUrlParser`（純 Java / ネットワークゼロ）
- `SourceKind`: `DIRECT`, `SPOTIFY_TRACK`, `SPOTIFY_PLAYLIST`, `SPOTIFY_ALBUM`, `APPLE_SONG`, `APPLE_ALBUM`, `APPLE_PLAYLIST`
- `classify(rawUrl)`: 厳格ホスト完全一致（`open.spotify.com`, `music.apple.com`）・パス・ID・`?i=` クエリ検証。不正 ID・非 HTTP(S)・userinfo・制御文字・先頭 `-` を拒否。
- 線形時間 HTML スキャナ（ReDoS ゼロ）＋境界付き JSON パーサー（深さ/サイズ制限）＋HTML エンティティ復号（名前付き・10進・16進・サロゲート保護）。
- `buildYouTubeSearchQuery`: C0/C1/DEL 制御文字・引用符・バッククォート・改行・先頭 `-` を除去し、サロゲート対を壊さず 120 文字以内に正規化。

### 3.2 `fugu-jukebox`: 安全なメタデータ取得 & インジェスト統合
- `IngestPolicy`: `validateEntryUrl`（外部メタデータ厳格分類通過時のみ Spotify/Apple 許可・不正形式は `EXTERNAL_METADATA_ONLY_ERROR` で即拒否）と `validateDirectAudioUrl` / `validateYouTubeSearchCandidateUrl`（音声取得先から Spotify/Apple および全サブドメインを厳格除外）を完全分離。
- `ExternalMetadataResolver` (`AutoCloseable`): `SafeEgressProxy` (`127.0.0.1:<port>`) 経由の単一共有 `HttpClient`（`Redirect.NEVER`）、厳格 HTTPS + port 443 + 完全一致ホスト許可リスト（`open.spotify.com`, `music.apple.com`, `itunes.apple.com`）＋DNS 再検証（最大 2 ホップ）、ストリーミング `2 MiB` 上限、ウォッチドッグ付き `deadlineMs` / `cancelToken` 強制、`YtDlpIngestService.close()` 時の確実なクローズ。
- `YtDlpIngestService`: 外部 URL 解決 → `ytsearch1:`（`--` セパレータ以降のみ）→ `validateYouTubeSearchCandidateUrl`・ライブ配信除外・長さ検証 → 既存 `processSingleEntry` + `JobByteBudget` + `QuotaManager` + 原子的公開・自動アルバム作成。

---

## 4. セキュリティ不変条件

1. **SSRF / DNS Rebinding 防御**: 外部メタデータ HTTP・リダイレクト先・`yt-dlp`・カバーアート取得の 100% が `SafeEgressProxy` + `UrlSafety` を経由。メタデータ取得は HTTPS:443 かつ 3 ホスト完全一致のみ。
2. **ホスト分離**: 不正 Spotify/Apple URL が `yt-dlp` へフォールスルーしない。YouTube 検索候補は YouTube 音声許可ホストのみに限定し、外部メタデータホストへのループバックを遮断。
3. **OOM / ReDoS / DoS 防御**: 2 MiB ストリーミング上限、線形 HTML スキャナ、境界 JSON パーサー、50 曲上限、`deadlineMs` + `cancelToken` ウォッチドッグ、`HttpClient` 確実クローズ。
4. **コマンド引数インジェクション防御**: `ytsearch1:` クエリは二段サニタイズし、`--` セパレータ以降にのみ渡す。

---

## 5. 検証ゲート

- 全 6 モジュール単体テスト（`fugu-jukebox-core`, `fugu-jukebox`, `fugu-companion-client`, `fugu-companion-fabric` jukebox/hub, `fugu-command-hub`, `fugu-core-plugin`）100% PASS。
- 独立パトロール A R3 ＆ 独立パトロール B R3 とも `GO`（0/0/0）。
- 検証スロット予約経由で `real-client-test.ps1 -Scenario jukebox-hud-customizer` 2 回連続 PASS（全 7 カット >10KB・独立 Visual QA R2 7/7 PASS）。
- `merge` リース取得＋`check-main-clean` 経由で `main` へ安全マージ。

---

## 6. 追補: Part B 実機検証（Spotify / Apple Music ライブ自動インポート）＆実機発見バグ修正

- **実機事前検証で発見した P0 バグの修正 (`fugu-jukebox`)**:
  1. `IngestPolicy` の `yt-dlp` 引数ビルダー 4 箇所に存在しないオプション `--proto https,http` が入っており、実機 `yt-dlp.exe` が即座に `no such option: --proto` で失敗していた問題を修正。`--proto` を撤去し、`--no-cookies-from-browser` を追加、`buildDownloadAudioArgs` は `-f bestaudio[protocol^=http]/best[protocol^=http]`＋`SafeEgressProxy` で HTTP(S) のみへ厳格制限。
  2. 既存サーバーの旧 `config.yml`（`config-version` 未設定かつ旧 6 ホスト既定値のまま）で `open.spotify.com` / `music.apple.com` が拒否される問題を修正。`config-version: 2` を導入し、未改変の旧 6 ホスト設定のみ安全に `open.spotify.com` / `music.apple.com` を自動追加（管理者カスタム設定や `config-version: 2` 明示設定は上書きしない）。
- **Part B 実クライアント OpenGL 5 カット検証 (`jukebox-sub-import`)**:
  - `08-sub-import-spotify-url-box.png`: `/jb` Tab 1 URL 欄へ公開 Spotify 曲 URL 入力状態
  - `09-sub-import-live-progress.png`: `単曲追加` 実行直後のライブ取り込み進捗ステータス帯
  - `10-sub-import-library-spotify-apple.png`: 公開 Spotify 曲＋公開 Apple Music 曲＋公開 Apple Music 4 曲 EP の全曲実取り込み後ライブラリ一覧
  - `11-sub-import-auto-album-tab.png`: Apple Music 4 曲 EP から自動生成された Tab 2 アルバム＆収録曲一覧
  - `12-sub-import-now-playing-hud.png`: Spotify URL から実取り込みした楽曲の実再生＋実ジャケット＋リアルタイム 16 本 FFT 波形付き `WOOD_JUKEBOX` HUD
- **統合ギャラリー**: Part A 7 カット（`01`〜`07`）＋ Part B 5 カット（`08`〜`12`）＝計 12 カットを `docs/audits/2026-12-06-B-195-evidence-shots/gallery.html` へ一覧化し、2 回連続 PASS・独立パトロール・独立マルチモーダル Visual QA 合格をもって完了とする。
