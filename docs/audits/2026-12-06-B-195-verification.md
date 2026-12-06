# B-195 検証レポート（再生バー HUD カスタマイザ `/menu` 統合 ＆ Spotify / Apple Music 公開 URL 自動インポート）

- **対象バッチ**: [B-195-JUKEBOX-HUD-CUSTOMIZER-AND-SUBSCRIPTION-IMPORT.md](../batches/B-195-JUKEBOX-HUD-CUSTOMIZER-AND-SUBSCRIPTION-IMPORT.md)
- **実施日**: 2026-12-06
- **判定**: **CLOSED（PASS）** — 全 6 モジュール単体テスト 100% PASS、独立パトロール A R3 `GO`（0/0/0）、独立パトロール B R3 `GO`（0/0/0）、検証スロット `slot-3` 実クライアント 7 カット撮影 2 回連続 PASS（`fuguErrors=0`）、独立 Visual QA R2 `PASS`（7/7 `OK`・0/0/0）

---

## 1. 実装サマリー

1. **Part A — 再生バー 5 デザイン切替＆HUD エディタ統合・`/menu` 直通導線**
   - `JukeboxHudStyle`: 5 テーマ（`STONE_FULL` 石造りフル / `WOOD_JUKEBOX` トウヒ木＆金縁 / `GLASS_MINIMAL` 透過ミニマル / `COMPACT_BAR` コンパクト横長 / `SLIM_SEEK` 超スリムバー）をすべて非ネオン＆Minecraft 純正トークン（`McUiPalette` / `spruce_planks.png` / `stone.png` / 暗面 `shadow=true` / 明面濃インク `shadow=false`）で実装。
   - `CombatHudLayoutScreen` / `CombatClientSettings` / `JukeboxHudLayout`: `HudPart.JUKEBOX_HUD` を既存ドラッグ HUD エディタへ統合。3 段目デザインバー（テーマ・ジャケット ON/OFF・EQ 波形 ON/OFF・配置モード自動/自由）、拡縮（50〜130%）・透過（20〜100%）・中央スナップ・矢印微調整・自動→自由シームレス移行・ローカル永続化・後方互換読込を実装。
   - `/menu` 設定カテゴリへ `HUD配置・デザイン`（`hud_layout`, `keepOpen=false`）、`HUD表示` インラインパネルへ `配置・編集` アクション、`/hud layout` & `/hud editor` コマンド（`hud_layout_open` / `hud_layout_editor` 通知）、および `/jb` Tab 4 へ `再生バー編集` ボタンを統合。
2. **Part B — Spotify / Apple Music 公開 URL・プレイリスト自動インポート**
   - `ExternalMusicUrlParser`（純 Java・ネットワークゼロ）: Spotify 曲/アルバム/プレイリスト・Apple Music 曲/アルバム/プレイリスト URL の厳格分類、線形時間 HTML スキャナ（ReDoS ゼロ）・境界 JSON パーサー・HTML エンティティ復号・Unicode 安全パース・サロゲート安全 YouTube 検索クエリ生成。
   - `ExternalMetadataResolver`（`AutoCloseable`）＋`IngestPolicy`＋`YtDlpIngestService`: `SafeEgressProxy` 経由の厳格 HTTPS:443 完全一致ホスト許可リスト（`open.spotify.com` / `music.apple.com` / `itunes.apple.com`）・最大 2 ホップ手動リダイレクト再検証・2 MiB ストリーミング上限・競合ゼロ同期ウォッチドッグ付きタイムアウト/キャンセル保護。`validateEntryUrl` と `validateDirectAudioUrl` / `validateYouTubeSearchCandidateUrl` の完全分離により不正 Spotify/Apple URL の `yt-dlp` フォールスルーやループバックを遮断。DRM 非接触で公開 YouTube 検索候補へ解決し、既存 `JobByteBudget`・50 曲上限・自動アルバム作成パイプラインで安全に取り込み。

---

## 2. 単体テスト＆独立パトロール

- **Gradle 単体テスト（6 モジュール・全 PASS）**:
  - `:fugu-jukebox-core:test`（51 件 PASS・0 FAIL）
  - `:fugu-jukebox:test`（全件 PASS・0 FAIL）
  - `:fugu-companion-client:test`（271 件 PASS・0 FAIL）
  - `:fugu-command-hub:test`（全件 PASS・0 FAIL）
  - `:fugu-core-plugin:test`（全件 PASS・0 FAIL）
  - `:fugu-companion-fabric:test`（jukebox/hub テスト全 PASS）＆ `:compileClientJava` / `:compileClientBotJava` PASS
- **独立コードパトロール A R3（Part B セキュリティ・正当性）**: **`GO`**（0 P0 / 0 P1 / 0 P2 — ホスト分離・SSRF/リダイレクト・ウォッチドッグ割り込み競合・レスポンス解放・Unicode 変換・テスト網羅すべて解消確認）
- **独立コードパトロール B R3（Part A UI・レイアウト・永続化・ルーティング・シナリオ）**: **`GO`**（0 P0 / 0 P1 / 0 P2）

---

## 3. 実クライアント OpenGL 7 カット撮影（2 回連続 PASS）＆ 独立 Visual QA R2

- **実行環境**: 検証スロット `slot-3`（`127.0.0.1:1125`・RCON `25577`・`fugu-coord` リース下、本番サーバー未接触）
- **配備 JAR SHA-256**:
  - `FuguCore.jar`: `D91FF0EA4AECE9FC5391E8D54BA6362BDF655DCC7D933AB647F297FEDC6C55A7`
  - `FuguCommandHub.jar`: `D75F9E484AFB3D0B6E3EE4394AF3BD555EED462BD274FDC42A701E261099BE7B`
  - `FuguJukebox.jar`: `CDC751D4EA0A836CEDEE82798CF114CA1AD28B4B03E4F82CE641C1BB9E06E52D`
- **実行結果（VQA R2 修正後）**:
  - Run 1 (`20261206-195400-slot-3-p11368-jukebox-hud-customizer`): `CLIENT exit=0`, `reportPass=True`, `screenshots=7`, `fuguErrors=0`, `properties/ops match=True`, `JUKEBOX_CLEANUP ok`
  - Run 2 (`20261206-195447-slot-3-p39556-jukebox-hud-customizer`): `CLIENT exit=0`, `reportPass=True`, `screenshots=7`, `fuguErrors=0`, `properties/ops match=True`, `JUKEBOX_CLEANUP ok`
- **独立 Visual QA R2（`gemini-4-neon-high`・実画像 7 枚全画素目視検品）**: **`PASS`（全 7 カット `OK`・残存 P0/P1/P2 すべて 0 件）**
  - [01-menu-settings-hud-editor.png](2026-12-06-B-195-evidence-shots/01-menu-settings-hud-editor.png) — `OK`（`/menu` 設定カード＆下部 4 ボタン全件省略切れなし）
  - [02-hud-editor-jukebox-stone.png](2026-12-06-B-195-evidence-shots/02-hud-editor-jukebox-stone.png) — `OK`（340px 3 段ツールバーと `かかしDPS` 干渉ゼロ・`STONE_FULL` 濃インク時間表記）
  - [03-hud-style-wood-jukebox.png](2026-12-06-B-195-evidence-shots/03-hud-style-wood-jukebox.png) — `OK`（トウヒ板材＋金鋲＋実ジャケット＋16 本 EQ 波形）
  - [04-hud-style-glass-minimal.png](2026-12-06-B-195-evidence-shots/04-hud-style-glass-minimal.png) — `OK`（透過チャコール非ネオン・実ジャケット＋スリム波形）
  - [05-hud-style-compact-bar.png](2026-12-06-B-195-evidence-shots/05-hud-style-compact-bar.png) — `OK`（`Midnight Groove` フル表示・文字幅フィット `自分` ピル・ミニ波形）
  - [06-hud-style-slim-seek.png](2026-12-06-B-195-evidence-shots/06-hud-style-slim-seek.png) — `OK`（超スリムチャコールピル・金アクセント・シークバー）
  - [07-jukebox-tab4-hud-edit-btn.png](2026-12-06-B-195-evidence-shots/07-jukebox-tab4-hud-edit-btn.png) — `OK`（`/jb` Tab 4 4 ボタン整列・羊皮紙濃インク時間表記）

---

## 4. 追補: Part B 実機ライブ検証（Spotify / Apple Music 公開 URL 自動インポート 5 カット × 2 回連続 PASS）＆実機発見バグ修正

- **実機事前検証で発見・修正した P0 不具合 (`fugu-jukebox`)**:
  1. `IngestPolicy` の `yt-dlp` 引数ビルダー 4 箇所に存在しない `--proto https,http` が渡されており実機 `yt-dlp.exe (2026.08.19)` が `no such option: --proto` で即失敗する不具合を修正（`--proto` 撤去、`--no-cookies-from-browser` 追加、`buildDownloadAudioArgs` を `-f bestaudio[protocol^=http]/best[protocol^=http]` へ厳格化）。
  2. 既存サーバーの旧 `config.yml`（`config-version` 未設定かつ旧 6 ホスト既定値のまま）で `open.spotify.com` / `music.apple.com` が拒否される移行ギャップを `config-version: 2` 安全自動アップグレード（カスタム許可リストおよび明示 `config-version >= 2` は非上書き）で解消。
- **配備 JAR SHA-256（`slot-3`）**: `FuguJukebox.jar` = `BC17BFFE6FA3C1258128776260441676D6C5BF4D3D44FA26FA4890B27DEBE0E3`
- **単体テスト**: `:fugu-jukebox-core:test` / `:fugu-jukebox:test` / `:fugu-companion-fabric:compileClientJava` / `:compileClientBotJava` 全 PASS（0 fail）
- **独立コードパトロール（`gemini-4-neon-high`）**: **`GO`**（P0: 0 / P1: 0 / P2: 7 軽微提案のみ）
- **実クライアント OpenGL 5 カット検証（`jukebox-sub-import`・実外部 Spotify + Apple Music ライブ取得・2 回連続 PASS）**:
  - Run 1 (`20261206-225811-slot-3-p37056-jukebox-sub-import`): `CLIENT exit=0`, `reportPass=True`, `screenshots=5`, `tracks=6`, `albums=1`, `fuguErrors=0`, `properties/ops match=True`, `JUKEBOX_CLEANUP ok`
  - Run 2 (`20261206-230508-slot-3-p23716-jukebox-sub-import`): `CLIENT exit=0`, `reportPass=True`, `screenshots=5`, `tracks=6`, `albums=1`, `fuguErrors=0`, `properties/ops match=True`, `JUKEBOX_CLEANUP ok`
- **独立マルチモーダル Visual QA（`gemini-4-neon-high`・全 5 枚ピクセル目視）**: **`PASS`（全 5 カット `OK`・P0: 0 / P1: 0）**
  - [08-sub-import-spotify-url-box.png](2026-12-06-B-195-evidence-shots/08-sub-import-spotify-url-box.png) — `OK`（`/jb` Tab 1 URL 欄に公開 Spotify 曲 URL `open.spotify.com/track/...` を入力表示）
  - [09-sub-import-live-progress.png](2026-12-06-B-195-evidence-shots/09-sub-import-live-progress.png) — `OK`（羊皮紙ステータス帯に `取得中 — Spotify から曲情報を取得中...` ライブ表示）
  - [10-sub-import-library-spotify-apple.png](2026-12-06-B-195-evidence-shots/10-sub-import-library-spotify-apple.png) — `OK`（Spotify 曲 `Subwoofer Lullaby`＋Apple Music 曲 `Sweden`＋Apple Music 4 曲 EP 全 6 曲が公式ジャケット画像・曲長・`Samuel Åberg` 文字化けなしで整列）
  - [11-sub-import-auto-album-tab.png](2026-12-06-B-195-evidence-shots/11-sub-import-auto-album-tab.png) — `OK`（Tab 2 に自動作成された Apple Music EP アルバム＆1〜4 番収録曲が重なりゼロで整列）
  - [12-sub-import-now-playing-hud.png](2026-12-06-B-195-evidence-shots/12-sub-import-now-playing-hud.png) — `OK`（Spotify 取込曲 `Subwoofer Lullaby - C418` を設置ジュークボックスで実再生・回転公式ジャケット＋`WOOD_JUKEBOX` HUD＋16 本 FFT 波形表示）
- **12 カット統合ギャラリー**: [gallery.html](2026-12-06-B-195-evidence-shots/gallery.html)（Part A 7 枚 + Part B 5 枚）
