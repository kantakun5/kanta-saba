# B-280 検証記録: Fugu TV Wave 3 実 YouTube 再生（TV 操作 UI・リンク貼付・実動画 3D 描画・音声）＋KantaLab 実機ショーケース

- **作成日**: 2026-12-19
- **状態**: `検証完了`（実装・単体テスト 978 件・slot-3 実機撮影・KantaLab 16 メディア・ローカル/公開 API・実 Chromium E2E・独立パトロール 4 体 P0=0/P1=0・独立 Visual QA PASS）
- **計画書**: [B-280-FUGU-TV-WAVE3-REAL-YOUTUBE-PLAYBACK.md](../batches/B-280-FUGU-TV-WAVE3-REAL-YOUTUBE-PLAYBACK.md)
- **関連**: [B-234-FUGU-TV-FIRETV-SYNC-WATCH.md](../batches/B-234-FUGU-TV-FIRETV-SYNC-WATCH.md) / [B-275-TV-URL-PASTE-AND-SHOTS.md](../batches/B-275-TV-URL-PASTE-AND-SHOTS.md) / [B-272-KANTALAB-TV-SHOWCASE.md](../batches/B-272-KANTALAB-TV-SHOWCASE.md)
- **作業ブランチ / worktree**: `feat/b234b-tv-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b234b-tv-showcase`
- **保護境界**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番プレイヤーデータ・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。既存 B-234b / B-272 / B-275 証跡は未変更。

---

## 1. 実装サマリ

### 1-1. サーバー／コア（`fugu-tv-core` / `fugu-tv`）
- 新規 `TvInteractionProtocol`: `fugu:tv_interact_c2s` / `fugu:tv_interact_s2c` の 2 チャネル契約（`interact` 要求、`OK <tvId>` / `ERR <code>` 応答、厳格な長さ・ASCII・ID 検証）。既存 7 チャネル（`FTV1`/`FTQ1`/`FTH1`/`FTK1`/`FTC1`）は不変。
- 新規 `TvScreenRay`: `TvFurnitureGeometry.screenRect` / `screenCornersWorld` と同一幾何の TV 画面平面・矩形への視線レイキャスト。正面外側からのみ命中（背面・平行・距離超過・非対応マウントは -1、境界許容 0.05block）。
- 新規 `TvInteractionHandler`: Bukkit の新規 2 チャネルを登録。`READY_NORMAL`/gate → 権限 `fugu.tv.use`・非 watchAlong → 同一ワールド・6m 以内・画面レイ命中の最寄り ACTIVE TV を `TvPlaybackPermissions.canView` 付きで選択し `tvId` を応答。`FuguTvPlugin` へ登録・解除を最小配線。
- テスト: `TvInteractionProtocolTest`（8）・`TvScreenRayTest`（14）・`TvInteractionHandlerTest`（14）を追加。

### 1-2. クライアント（`fugu-companion-fabric`、新規 `client/tv/` パッケージ）
- `TvClientNetworking`: Fabric payload 型 5 種（clientbound: `tv_state_s2c` / `tv_action_s2c` / `tv_interact_s2c`、serverbound: `tv_action_c2s` / `tv_interact_c2s`）を登録。`TvSubscriptionManager.isV2Capable` の listening channels を満たす。
- `TvClientRuntime`: 右クリック（`keyUse` エッジ）→ interact 送信 → `OK tvId` で `FTC1 Subscribe` 送信 → `FTV1` 初期応答で購読確定・`TvControlScreen` 表示。`FTV1` 更新で再生状態を同期し、`PLAYING` かつ対応メディアなら `TvMediaPlayer` を起動（同一メディア継続・停止冪等・切断/退出でプロセス停止・テクスチャ解放）。
- `TvControlScreen`: MC UI デザインシステム（石パネル＋木ヘッダー、`McUiPalette`/`McGuiChrome`）準拠。TV サイズ/オーナー/状態/現在メディア、URL `EditBox`（512 文字）、「再生」「閉じる」ボタン。URL は `https://` 始まり・空白/制御文字/バックスラッシュ拒否の検証後に `/tv play <URL>` を送信して画面を閉じる。
- `TvMediaSourceResolver`: `YOUTUBE` / `NICO_NICO` の `normalizedId` から正規 URL を再構成（ID 文字種・長さ検証、それ以外は null）。
- `TvBinaryResolver`: `FUGU_TV_YTDLP` / `FUGU_TV_FFMPEG` 環境変数 → `%LOCALAPPDATA%\fugu-companion\bin` → PATH の順で実行ファイルを解決（例外なし・欠如時は fail-closed でログ/UI に理由）。外部自動ダウンロードは今回未実装（§6）。
- `TvMediaPlayer`: `yt-dlp` をシェル不使用の `ProcessBuilder` で実行し `requested_formats` から映像/音声 URL を取得（タイムアウト 60s・URL 非ログ）。映像 `ffmpeg -re` で `fps=12, scale=320:180` raw RGBA を 230,400B/フレーム読み取りダブルバッファへ公開。音声 `ffmpeg -re` 48kHz stereo PCM16 を `TvAudioEngine`（OpenAL 専用コンテキスト・ストリーミング）へ供給。`stop()` は `ProcessHandle.descendants()` 含むプロセスツリーを強制終了し、スレッド・ストリーム・音声を解放。
- `TvVideoTexture` + `TvWorldScreenRenderer`: 320×180 `DynamicTexture` を TextureManager 登録し、`LevelRenderEvents.COLLECT_SUBMITS` で `TvFurnitureGeometry.screenCornersWorld` の画面クアッドへフルブライト描画（カメラ相対、法線方向 +0.02block、`RenderTypes.entityTranslucent`、64m 超・別ワールドはスキップ、`"world"`↔`minecraft:overworld` 対応）。
- テスト: `TvClientRuntimeTest`（再生位置計算）・`TvControlScreenTest`（URL 検証）・`TvMediaSourceResolverTest`（6）・`TvYtDlpParserTest`（8）・`TvBinaryResolverTest`（4）を追加。`FuguCompanionClient` へ 3 モジュール登録を最小追記。`fugu-companion-fabric/build.gradle.kts` へ `fugu-tv-core` 依存（jar-in-jar）を追加。

### 1-3. 検証専用ハーネス
- 新規 `TvPlaybackBotScenario`（scenario `tv-playback`）: 待機画面の TV に照準（`01-tv-idle-aim.png`）→ `keyUse` 右クリック → `TvControlScreen` 表示待ち → URL 貼付（`09-tv-control-ui-link-paste.png`）→「再生」実クリック → `tv: accepted` 検出 → `TvMediaPlayer` の `ready && framesDecoded>=30` 待ち → 実再生画面（`10-tv-youtube-rickroll-real-play.png`）。`screenOpened` / `buttonClicked` / `acceptedObserved` / `playbackVerified` / `framesDecoded` / `audioStarted` 等を `report.json` に記録し、未達は FAIL。
- `FuguClientBotMod`: `"tv-playback"` 分派を追加。
- `distribution/scripts/real-client-test.ps1`: `tv-playback` 向けにリソースパック適用・fixture DB 差し替えの条件を拡張し、暗色ルーム（壁 z=60009、床、赤カーペット、本棚、天井なしの自然光）と TV 4 パーツ（ItemDisplay: `fugu_tv:tv_theater_4x3_wall_*` at `60008/60010`, `150.75/152.25`, `60010.21875`, Rotation 180）の RCON 構築、join TP（`60009 150 60015 180 0`）、クリーンアップを追加。既存シナリオの挙動は不変。
- 検証用 fixture DB（一時領域のみ）: 既存バックアップ由来の ACTIVE 行 1 台を `THEATER_4X3`/`WALL`/`SOUTH`・origin `(60007,150,60010)`・`world_uuid=00000000-0000-0000-0000-000000000000` に変更（SHA-256 `fcea5e4cbe9ad27fe95cab4c05d7e3df6471527f26d27c0955da64686429a5ad`、274,432 B）。待機画面パックは既存ショーケースパックの画面テクスチャを `tv_screen_standby.png` に差し替えたローカル一時 zip（SHA-256 `5da4175ac68ba06eaa2a2fe113a1579b2432ea63a81bb40a63b56a2e502ea02d`、27,636 B）。

---

## 2. 単体テスト・ビルド

| 対象 | コマンド | 結果 | 証跡 |
|---|---|---|---|
| `fugu-tv-core` | `gradlew :fugu-tv-core:test --rerun-tasks --no-daemon` | **160 tests PASS**（failures/errors/skipped 0） | [tests-summary.txt](2026-12-19-B-280-tv-wave3-playback/tests-summary.txt) / [build-and-tests.log](2026-12-19-B-280-tv-wave3-playback/build-and-tests.log) |
| `fugu-tv` | `gradlew :fugu-tv:test --rerun-tasks --no-daemon` | **319 tests PASS**（failures/errors/skipped 0） | 同上 |
| `fugu-companion-fabric` | `gradlew :fugu-companion-fabric:test --rerun-tasks --no-daemon` | **499 tests PASS**（failures/errors/skipped 0） | 同上 |
| 合計 | `gradlew :fugu-tv-core:test :fugu-tv:test :fugu-companion-fabric:test --rerun-tasks --no-daemon` | **978 tests PASS**（BUILD SUCCESSFUL） | 同上 |
| Companion clientBot コンパイル | `gradlew :fugu-companion-fabric:compileClientBotJava` | **BUILD SUCCESSFUL** | 同上 |
| `fugu-tv` JAR | `gradlew :fugu-tv:jar --no-daemon` | **BUILD SUCCESSFUL**（607,063 B、SHA-256 `328688e2cd928a8e121e30638838c12d071d954285e6f32a0df1e988ebdadae4`） | 同上 |
| Companion JAR | `gradlew :fugu-companion-fabric:jar --no-daemon` | **BUILD SUCCESSFUL**（`FuguCompanion-0.1.6-S9.jar` 17,503,968 B / SHA-256 `1ec2736085fa87397f7a3389f141473a6b495091b2f5790f5d8169cefc4f8ef5`、`TvClientRuntime`・内包 `fugu-tv-core` 確認） | [artifact-info.txt](2026-12-19-B-280-tv-wave3-playback/artifact-info.txt) |
| `real-client-test.ps1` 構文 | `Parser::ParseFile` | **errors=0** | 検証時確認 |

- 補足: Windows の CRLF チェックアウト環境で `B239FabricContractSourceTest.readClientSource` が複数行 LF 文字列を検索する既知の環境依存（`OnboardingNetworking.java`）があったため、当該ファイルの作業ツリー改行のみ LF に正規化して実行（git blob は同一、差分なし）。その他の既知環境依存なし。
- 実機前に slot-1 コピー＋別ポート（1132/25582）でドライランを実施し、右クリック→購読→UI→URL 貼付→`/tv` 受理→実 YouTube 再生とプロセス終了を確認済み（参考・非公式。公式証跡は下記 slot-3 実行に集約）。

---

## 3. 実機撮影（slot-3・公式証跡）

- **予約**: `res-a183af02e252`、slot-3、2026-12-19 14:43:38–14:58:38 JST（`fugu-coord.ps1 reserve`）。
- **実行コマンド**:
  `real-client-test.ps1 -Scenario tv-playback -Target C:\Users\12100f\AppData\Local\fugu-verify\slot-3 -Owner ses_d930c9b24ffeJDlKciYo8wo2mG -ReservationId res-a183af02e252 -RequireCompanion -TimeoutSec 360 -EstimateMinutes 15`
- **環境変数（検証 PC の既存ローカルバイナリを指定）**: `FUGU_TV_FIXTURE_DB=<b280-tv-playback-fixture.db>`、`FUGU_TV_SHOWCASE_PACK=<tv-playback-pack.zip>`、`FUGU_TV_YTDLP=<既存 yt-dlp 2026.08.19>`、`FUGU_TV_FFMPEG=C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe`（9.0.1）、`FUGU_BOT_FRAMES_DIR=<temp frames>`、`FUGU_BOT_FRAMES_FPS=10`。
- **実行 ID**: `20261219-144546-slot-3-p37408-tv-playback`（実行 14:45:46–14:46:50 JST、slot-3 / Paper 1125 / RCON 25577）。
- **結果**: `pass=true` / `reportPass=true` / `clientExitCode=0` / `timedOut=false` / `screenshotCount=3` / `serverFuguErrorCount=0` / `serverErrorCount=0` / `companionGateVerified=true` / `restoreOk=true`。`elapsedMs=23989`。
- **シナリオ検証値**: `screenOpened=true`、`buttonClicked=true`、`acceptedObserved=true`、`playbackVerified=true`、`framesDecoded=49`、`audioStarted=true`、`activeTvId=29d77509-ad34-4b00-9f7a-e3f403f01a56`、`playbackStatus=playing`、`playbackLastError=""`。
- **タイムライン（ミリ秒）**: `right_click_sent` 1797659195959 → `screen_opened` 1797659196178 → `link_pasted` 1797659196523 → `play_button_clicked` 1797659196736 → `tv_accepted_detected` 1797659196834（`tv: accepted` / 1 tick）→ `playback_verified` 1797659202378（framesDecoded=30、yt-dlp 解決〜 ffmpeg 再生開始）→ `shot_10_playback` 1797659202439（framesDecoded=31）→ `finish` 1797659203971。
- **フレーム取得**: `frames=119 errors=0 fps=10`（[frame-capture-summary.txt](2026-12-19-B-280-tv-wave3-playback/frame-capture-summary.txt)）。

### 3-1. 証跡メディア

| ファイル | 内容 | サイズ | SHA-256 |
|---|---|---:|---|
| `01-tv-idle-aim.png` | 待機画面 TV に照準を合わせた実機カット（証跡用） | 178,344 B | `e810dafcad8e802b4d044cbeaf102fd866fc2bb5fbcea4fff6f9eea9b0824acc` |
| `09-tv-control-ui-link-paste.png` | TV 右クリック操作画面（`Fugu TV` 石パネル）に YouTube URL を貼り付けた実機画面 | 120,681 B | `94707a5cfed18aa40e2b129ceb1e33e8252e295d6f29cc7b811e7a8927ba8a24` |
| `10-tv-youtube-rickroll-real-play.png` | 実 YouTube 取得・デコード映像が 4×3 TV 画面に表示され、音声出力を開始（`audioStarted=true`）した実機画面 | 262,910 B | `0e4148c01aaa35ce89e9a3713f4c052f0d196ed3009663e89a298bb417d89580` |
| `anim/05-tv-youtube-real-play.webp` | TV 右クリック→操作画面→URL 貼付→再生→実 YouTube 動画開始までの連続アニメーション（960×638・8fps・7.875 秒・ループ、63 入力フレーム→31 ANMF） | 154,048 B | `5477f676a7a3da3a1c392a5d06551dc646329d5c320960f041ae5d1fad4f69c3` |

- 証跡一覧: [capture-report.json](2026-12-19-B-280-tv-wave3-playback/capture-report.json) / [capture-summary.json](2026-12-19-B-280-tv-wave3-playback/capture-summary.json) / [capture-timeline.json](2026-12-19-B-280-tv-wave3-playback/capture-timeline.json) / [real-client-run.log](2026-12-19-B-280-tv-wave3-playback/real-client-run.log) / [capture-pipeline.log](2026-12-19-B-280-tv-wave3-playback/capture-pipeline.log) / [slot3-backup-before.tsv](2026-12-19-B-280-tv-wave3-playback/slot3-backup-before.tsv) / [slot3-restore-verification.json](2026-12-19-B-280-tv-wave3-playback/slot3-restore-verification.json) / [evidence-manifest.sha256](2026-12-19-B-280-tv-wave3-playback/evidence-manifest.sha256)。

### 3-2. slot-3 バックアップ／復元・プロセス終了
- 実行前バックアップ: 126 ファイル・1,033,901 B、マニフェスト SHA-256 `3646434cbc0b7d639dbc66b610579fa1bdc2f88c94b6ad7b0958f698840ae98c`。実行前は slot-3 に `plugins/FuguTv.jar` / `plugins/FuguTv` なし（`fuguTvDirExistedBefore=false` / `fuguTvJarExistedBefore=false`）。
- 撮影時のみ新 `FuguTv.jar`（SHA-256 `328688e2cd928a8e121e30638838c12d071d954285e6f32a0df1e988ebdadae4`、607,063 B）を slot-3 `plugins/FuguTv.jar` へ配置。
- 復元結果: `restored_files=126 mismatches=0`、新規生成 region 3 ファイル（`r.117.117` の region/entities/poi）削除、復元後 `plugins/FuguTv.jar`・`plugins/FuguTv` 不在、`propertiesSha`・`opsSha`・FuguCore config バイト一致（詳細 [slot3-restore-verification.json](2026-12-19-B-280-tv-wave3-playback/slot3-restore-verification.json)）。
- 終了後 `ffmpeg` / `yt-dlp` 残留プロセス 0。

---

## 4. KantaLab 検証

- **Platform 変更（git 管理外・並行レーン保持の最小差分）**: B-234b 展示を **16 メディア**（画像 11＋アニメ 5）へ拡張。新規キャプション 3 件（09 操作画面・10 実 YouTube 再生・anim/05 連続アニメーション）、08 キャプションの旧未実装注記を実態へ更新。summary/detail/specs（6 件）で Wave 3 実再生（クライアントが動画 ID から URL 解決・ローカル取得/デコード・3D 映像＋音声、動画本体はサーバー経由せず）を明記し、01〜04/anim01〜04 のショーケース用テクスチャ映像との区別を正直に注記。`/tv` glossary desc・`rate-fugutv-showcase`（静止画 11 枚＋アニメ 5 本／全 16 メディア）を更新。`ai_search.py` の TV シノニムへ `TV操作` / `TVを触る` / `TVに触れる` / `実再生` / `YouTube再生` / `動画を再生` を追加（24→30 語、裸語なし）。
- **pytest**: **254 passed in 47.47s**（exit 0、2026-12-19 15:00:04 JST 実行・実行コマンド/exit code をログ先頭へ追記）。**`node --check lab.js`**: exit 0。証跡 [pytest-full.log](2026-12-19-B-280-kantalab-shots/pytest-full.log) / [node-check.log](2026-12-19-B-280-kantalab-shots/node-check.log)。
- **サービス再起動（最終取得）**: `stop-platform.ps1 -Service mc-live-hub` → `b280-start-mc-live-hub.ps1 -RepoPath <worktree>`（プロセス環境のみ `MC_REPO_PATH` 上書き、`.env` 不変）。旧 pid 35272 を停止し `pid=41536 healthy=True mode=worktree-override`（17:11:19 JST 起動）。証跡 [service-restart.log](2026-12-19-B-280-kantalab-shots/service-restart.log) / [service-start.out](2026-12-19-B-280-kantalab-shots/service-start.out)。共有サービスのため取得時点値（並行レーン再起動で変動し得る）。
- **カタログ（ローカル／公開）**: `catalog_version=v-344ce5d5de72467d` で一致、`featureCount=69`、TV feature `feat-fugutv-three-size-showcase` は `screenshots=16`、kinds `image×4＋animation×4＋image×7＋animation×1`。summary（実画面6枚＋派生拡大1枚＋URL貼付画面2枚＋TV操作・実YouTube再生画面2枚／連続アニメーション5本）、detail、specs 6 件、`/tv` desc（140 文字）、`rate-fugutv-showcase`（静止画11枚＋アニメ5本・全16メディア・実再生映像注記）、anim05 キャプションの `7.875秒` 表記を確認。
- **メディア 16 件**: ローカル／公開とも全件 HTTP 200、Content-Type（PNG/WebP）、`X-Content-Type-Options: nosniff`、元ファイルとのバイト一致。公開安全スキャン違反 0。詳細 [verify-api.json](2026-12-19-B-280-kantalab-shots/verify-api.json)。
- **AI 検索（ローカル 5／公開 3 クエリ）**: `TV操作` / `実再生` / `YouTube再生` / `URL貼り付け` / `リンクを貼る` の全クエリで TV feature が 1 位、禁止語・URL スキームなし。

| クエリ | ローカル | 公開 |
|---|---|---|
| TV操作 | 1 位 | 1 位 |
| 実再生 | 1 位 | 1 位 |
| YouTube再生 | 1 位 | 1 位 |
| URL貼り付け | 1 位 | —（公開は上記 3 クエリで確認） |
| リンクを貼る | 1 位 | —（公開は上記 3 クエリで確認） |

- **実 Chromium E2E**（`https://knt5.com`、headless Chrome、1440×900 / 390×844、2026-12-19 17:12 JST 最終取得）: `ok=true`、subChecks 全 10 項目 true、コンソール/ページ/リクエスト/HTTP エラー各 0。TV カードバッジ `全16件`、ドロワー見出し「全16件」・サムネイル 16 件（欠け 0）、新規 09/10/anim05 サムネイル表示、ライトボックス `アニメ 5 / 16` → `アニメ 6 / 16`、Rates 2 行（`Fugu TV 3サイズの価格・設置上限` / `Fugu TV 実機ビジュアルショーケース（静止画11枚＋アニメ5本）`、値 `全16メディア`）、Mobile 横溢れ 0・16 サムネイル。
  - 証跡: [e2e-result.json](2026-12-19-B-280-kantalab-shots/e2e-result.json) / [e2e-console.log](2026-12-19-B-280-kantalab-shots/e2e-console.log) / スクリーンショット 8 枚（`kantalab-desktop-*.png` / `kantalab-mobile-*.png`） / [evidence-manifest.sha256](2026-12-19-B-280-kantalab-shots/evidence-manifest.sha256)。

---

## 5. 検証証跡の配置

- 実機証跡: [docs/audits/2026-12-19-B-280-tv-wave3-playback/](2026-12-19-B-280-tv-wave3-playback/)（15 ファイル＋[evidence-manifest.sha256](2026-12-19-B-280-tv-wave3-playback/evidence-manifest.sha256)。既存 B-234b / B-275 フォルダは未変更）
- KantaLab 証跡: [docs/audits/2026-12-19-B-280-kantalab-shots/](2026-12-19-B-280-kantalab-shots/)（17 ファイル＋[evidence-manifest.sha256](2026-12-19-B-280-kantalab-shots/evidence-manifest.sha256)）

---

## 6. 非ゴール・既知の制約

- Fire TV 風フルホーム UI・YouTube OAuth / ニコニコ個人アカウント連携・ニコニココメント弾幕・Watch Along・複数 TV 同時デコード・購入/設置フロー変更は未実装（計画どおり別バッチ）。ニコニコ URL は解決経路を実装したが実機検証は YouTube のみ。
- `yt-dlp` / `ffmpeg` の自動ダウンロード配置は未実装。ローカル解決（環境変数 → `%LOCALAPPDATA%\fugu-companion\bin` → PATH）で、欠如時は fail-closed。検証では検証 PC の既存バイナリを環境変数で指定した。
- 音声は OpenAL による 2D ステレオ再生（距離減衰なし）。`audioStarted=true` は OpenAL 初期化＋供給スレッド開始の検出値であり、bot 自動実行では可聴確認までは行っていない（終了時に Sound engine のログ出力あり）。映像は 320×180・12fps デコードを TV 画面へ描画する。既存の 01〜04・anim01〜04 は従来どおりショーケース用テクスチャ演出であり、Wave 3 の実再生証跡は 09・10・anim/05。
- 公式実機実行は 1 回（計画ゲート）＋事前ドライラン（別ポート）。2 回連続の公式実行証跡は未取得。独立パトロールで `TvMediaPlayer` の stop/start 競合窓（P2・実機残留 0）と将来改善 P3 群を記録（[パトロール記録](2026-12-19-B-280-patrols.md)）。
- `main` は他セッションの未コミット変更で dirty のため、本ブランチの `main` 統合と `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新は保留（統合後に実施）。

---

## 7. 独立パトロール・Visual QA（すべて PASS）

### 7-1. 独立 Read-Only パトロール 4 体（異種混成・新規セッション・自己検証なし）

| パトロール | モデル | 観点 | 判定 | P0/P1/P2/P3 |
|---|---|---|---|---|
| A | Muse Ember 1.1 Max | サーバー／クライアント実装・ハーネス・安全 | PASS | 0 / 0 / 1 / 5 |
| B | Muse Ember 1.1 Max | KantaLab Platform・公開安全・AI 検索・16 メディア・E2E | PASS | 0 / 0 / 0 / 4 |
| C | Muse Ember 1.1 Max | 文書・計画・安全境界・証跡整合 | PASS | 0 / 0 / 0 / 2 |
| D | SubQ Savant 1.4 Free Max | 異種横断検算（実ファイル・ハッシュ・WebP・テスト件数・マニフェスト再計算） | PASS | 0 / 0 / 1 / 9 |

- **結果**: 4 体すべて PASS、**P0=0 / P1=0**。P2 2 件は同一の `TvMediaPlayer` stop/start 競合窓（実機残留 0・将来の堅牢性、非ブロッキングとして記録）。詳細・確認根拠・P3 は [パトロール記録](2026-12-19-B-280-patrols.md)。
- **指摘の反映**:
  - anim05 キャプションへ `7.875秒` を追記し、裸「再生」の TV 非展開テストを追加。Platform 全 pytest 再実行 **254 passed in 47.47s**、`node --check lab.js` exit 0、サービス再起動・ローカル/公開 API・実 Chromium E2E を再取得（上記 §4 の最終値）。
  - 計画書 drift を修正（S2C 最大 80B、TV モデルは RCON 配置、anim05 ファイル名、スクショ 3 枚保存、再生待機上限 45 秒＝900 ticks）。
  - JAR サイズ・SHA-256・内包確認とテスト件数を [artifact-info.txt](2026-12-19-B-280-tv-wave3-playback/artifact-info.txt) へ証跡化。音声表現を「音声出力を開始（`audioStarted=true`）」へ正確化し、可聴確認未実施を明記。
  - 残る P3 は将来改善として記録（E2E の新規 3 サムネイル個別クリック、`verify-api.json` 公開側項目の拡充、`TvScreenRay` の `maxDistance` 有限性、`TvBinaryResolver` の env 明示ログ、`TvWorldScreenRenderer` の WARN 抑制、フレームトリプルバッファ、`audioStarted` の `AL_PLAYING` 分離、公式実行 2 回目、`serverErrorCount` ログスライス保存）。

### 7-2. 独立 Visual QA

- **実施**: `gemini-4-neon-high`（画像入力対応・独立 Read-Only・実装非関与）。実機 01/09/10 PNG、anim05 の代表フレームモンタージュ、KantaLab E2E スクリーンショット 8 枚を目視確認。詳細 [Visual QA 記録](2026-12-19-B-280-kantalab-visual-qa.md)。
- **判定**: **PASS（P0=0 / P1=0 / P2=1 / P3=2）**。操作 UI の判読性・実 YouTube デコード映像の TV 画面描画・部屋との明るさ・HUD/秘密の写り込みなし・KantaLab 16 メディア（Desktop/Mobile、ドロワー、ライトボックス 5/16→6/16、Rates 新文言）を確認。
- **指摘**: P2 は実時間キャプチャ由来のアニメーション尺配分（操作 UI 約 0.5 秒・デコード待機約 3.1 秒、次回再エンコード時の改善候補・非ブロッキング）。P3 は先頭フレームが暗い待機 TV のため静止サムネイルでの内容判別がやや弱い点、anim05 キャプションの秒数欠落（`7.875秒` 追記・再検証済み）およびモバイル撮影範囲（先頭 12 件まで、E2E JSON で全 16 件確認）。
