# B-280: Fugu TV Wave 3 実 YouTube 再生（TV 操作 UI・リンク貼付・実動画 3D 描画・音声）＋KantaLab 実機ショーケース

- **状態**: `CLOSED PASS`（2026-12-19 `main` 統合 `fc3bfb9b`・作業ブランチ `feat/b234b-tv-showcase`。単体テスト 978 件・main 取り込み後対象 3 モジュール 1,063 件・slot-3 実機撮影・KantaLab 16 メディア・ローカル/公開 API・実 Chromium E2E・独立パトロール 4 体 P0=0/P1=0・独立 Visual QA PASS）
- **作成日**: 2026-12-19
- **ユーザー承認**: 2026-12-19 選択肢「Wave 3実再生まで実装」を選択済み（TV 右クリック操作 UI・YouTube URL 取得・動画デコード・TV 画面への 3D 描画・音声再生まで）。
- **関連**: [B-234-FUGU-TV-FIRETV-SYNC-WATCH.md](./B-234-FUGU-TV-FIRETV-SYNC-WATCH.md) / [B-234a-FUGU-TV-CORE-AND-MODELS.md](./B-234a-FUGU-TV-CORE-AND-MODELS.md) / [B-234b-FUGU-TV-PAPER-PLUGIN.md](./B-234b-FUGU-TV-PAPER-PLUGIN.md) / [B-234b-TV-VISUAL-SHOWCASE.md](./B-234b-TV-VISUAL-SHOWCASE.md) / [B-272-KANTALAB-TV-SHOWCASE.md](./B-272-KANTALAB-TV-SHOWCASE.md) / [B-275-TV-URL-PASTE-AND-SHOTS.md](./B-275-TV-URL-PASTE-AND-SHOTS.md)
- **担当モジュール**: `fugu-tv-core`（操作チャネル契約・画面レイキャスト幾何）／`fugu-tv`（TV 操作チャネル受信・権限/距離/照準検証）／`fugu-companion-fabric`（TV 操作 UI・購読・YouTube 実取得/デコード・3D 描画・音声・clientBot 検証シナリオ）／`distribution`（`real-client-test.ps1` の新シナリオ分岐）／`docs`（計画・検証・証跡）／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab、git 管理外・並行レーン変更保持）
- **作業ブランチ / worktree**: `feat/b234b-tv-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b234b-tv-showcase`
- **保護境界**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番プレイヤーデータ・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。既存 B-234b / B-272 / B-275 証跡フォルダは改変しない。検証スロットのテストデータのみ操作し、実行前バックアップと SHA-256 復元を記録する。

---

## 1. ゴール / 非ゴール

### ゴール（今回のユーザー依頼）
「カンタラボに実機スクショとアニメーション TVを触って操作し、リンクを貼り付けて、YOUTUBEのリンクでリックロールを再生するところまで」を、ショーケース用テクスチャ差し替えではなく **実機能** として成立させ、KantaLab に実機スクリーンショットと連続アニメーションを追加する。

1. **TV を触って操作**: 実クライアント（Fabric + Fugu Companion）で TV を見て右クリックすると、サーバープラグインが最寄りの ACTIVE TV を照準レイ（画面矩形）・距離・権限で検証し、クライアントに TV 操作画面（`TvControlScreen`）を開かせる。
2. **リンクを貼り付けて再生**: 操作画面の URL 入力欄へ YouTube URL を貼り付け、「再生」で既存 `/tv play <URL>` 経路（B-275 の URL 正規化受理）へ送信する。TV 購読は既存 `FTV1`/`FTC1` プロトコルで行い、新規プロトコル magic は追加しない。
3. **YouTube リンクで実再生**: クライアントが正規化済み動画 ID から正規 URL を再構成し、ローカルの `yt-dlp` でストリーム URL を解決、`ffmpeg` で映像（raw RGBA）と音声（48kHz PCM16）をデコードする。映像は `NativeImage` → `DynamicTexture` → ワールド内 TV 画面位置の 3D クアッドへリアルタイム描画し、音声は OpenAL で再生する。サーバーは動画本体・音声を一切中継しない。
4. **実機スクショ・アニメーション取得**: 新規検証用シナリオ `tv-playback` を実クライアント（slot-2 or slot-3、`-RequireCompanion`）で実行し、
   - TV を見て右クリック → 操作 UI に YouTube URL を貼り付けた画面（静止画）
   - 再生後、TV 画面に実 YouTube デコード映像（リックロール）が映っている画面（静止画）
   - TV 操作 → リンク貼付 → 再生 → 実 YouTube 再生開始までの連続フレーム（アニメーション WebP）
   を取得する。実行前後バックアップ・SHA-256 復元・プロセスリークゼロを記録する。
5. **KantaLab 反映**: 既存 `feat-fugutv-three-size-showcase` を 13→16 メディアへ拡張（新静止画 2＋新アニメ 1）、summary/detail/specs/キャプション/レート/glossary/AI 検索/テスト/E2E を「Wave 3 実 YouTube 再生対応」へ更新し、ローカル／公開 API・16 メディア・AI 検索・実 Chromium E2E・独立パトロール 4 体・独立 Visual QA を PASS させる。

### 非ゴール（今回やらないこと）
- Fire TV 風フルホーム UI・横スクロール棚・YouTube OAuth / ニコニコ個人アカウント連携・ニコニココメント弾幕・Watch Along / 複数 TV 同時デコード・購入/設置フロー変更（別バッチ）。
- `yt-dlp` / `ffmpeg` のインターネット自動ダウンロード配置（公式 URL ピン化は別途。今回は環境変数 → `%LOCALAPPDATA%\fugu-companion\bin\` → PATH のローカル解決とし、欠如時は fail-closed でログ/UI に理由表示。検証は既存のローカルバイナリを環境変数で指定）。
- 既存 B-234b / B-272 / B-275 証跡の改変、B-234b のショーケース用リックロールパック本体の変更（新規シナリオ用に静止画面版パックをローカル一時生成して使用可）。
- 本番サーバー・`pins.json`・本番 DB・既存経済値の変更。

---

## 2. 実装設計

### 2-1. `fugu-tv-core`（純 Java 契約・幾何）
- 新規 `dev.fugu.tv.core.protocol.TvInteractionProtocol`:
  - チャネル: `fugu:tv_interact_c2s`（クライアント→サーバー）/ `fugu:tv_interact_s2c`（サーバー→クライアント）。既存 7 チャネル（`FTV1` 等）には触れない。
  - C2S: `interact`（UTF-8、最大 16B）。S2C: `OK <tvId>` または `ERR <CODE>`（`NO_TV` / `OUT_OF_RANGE` / `TV_NOT_ACTIVE` / `PERMISSION_DENIED` / `NOT_READY` / `BAD_REQUEST`、ASCII・最大 80B）。厳格に長さ・文字種・UTF-8 を検証し、例外は呼び出し側で破棄。
- 新規 `dev.fugu.tv.core.furniture.TvScreenRay`:
  - `rayHitDistance(BlockPos origin, TvFacing facing, TvSizeType sizeType, TvMountType mountType, double eyeX, double eyeY, double eyeZ, double dirX, double dirY, double dirZ, double maxDistance)`。
  - `TvFurnitureGeometry.screenRect` / `screenCornersWorld` と同一幾何の画面平面・矩形へレイ交差を計算し、命中距離（block 単位）または `-1` を返す。正面外側からのみ命中、許容誤差は上下左右 0.05 block。
  - 単体テスト: 正対命中/距離超過/背面/画面外/各サイズ・マウント/斜め視線/境界。
- 単体テスト: `TvInteractionProtocolTest`。

### 2-2. `fugu-tv`（Paper プラグイン）
- 新規 `dev.fugu.tv.net.TvInteractionHandler`:
  - 新規 2 チャネルを Bukkit Messenger へ登録・解除（`FuguTvPlugin.onEnable` / `onDisable`）。既存 `TvChannelHandler` の 7 チャネル一覧・テストは不変。
  - 受信時: ペイロード検証 → player online / `fugu.tv.use` / watchAlong でないこと / プラグイン ready を確認 → `playback.listActiveSnapshots()` から同一ワールド・射程 6m 以内で `TvScreenRay` が命中する最寄り ACTIVE TV を選び `TvPlaybackPermissions.canView(snapshot, uuid, isAdmin)` を確認 → `OK <tvId>`、不合格は対応する `ERR`。ログへは tvId / 理由のみ（URL・秘密なし）。
  - `FuguTvPlugin` から `playbackManager` / `subscriptionManager` / 権限判定を受け取る形にし、テスト可能な `handle(PlayerView, byte[])` を公開。
- 単体テスト: `TvInteractionHandlerTest`（命中/範囲外/非アクティブ/権限/未 ready/不正ペイロード、既存 `/tv`・7 チャネル回帰なし）。
- **検証用 fixture DB**: 新規一時 DB を作成し、slot-2 の既存バックアップ DB の ACTIVE 行 1 台を検証用ルーム（例: `origin=(60007,150,60010)`, `THEATER_4X3`, `WALL`, `facing=SOUTH`, `world=world`, `world_uuid=00000000-0000-0000-0000-000000000000`）へ変更。プラグインの respawn は抑止し、RCON で TV モデル 4 パーツ（ItemDisplay: `fugu_tv:tv_theater_4x3_wall_*`）を幾何どおりに配置してクライアント描画クアッドと一致させる。fixture DB は一時領域のみ・本番不使用。

### 2-3. `fugu-companion-fabric`（クライアント TV モジュール）
- `build.gradle.kts`: `implementation(project(":fugu-tv-core"))` と `include(project(":fugu-tv-core"))` を追加（純 Java jar-in-jar）。既存モジュール依存は不変。
- 新規パッケージ `dev.fugu.companion.fabric.client.tv`:
  1. **`TvClientNetworking`**: `PayloadTypeRegistry` へ `tv_interact_c2s/s2c`、`tv_action_c2s/s2c`、`tv_state_s2c` を登録。`ClientPlayNetworking.registerGlobalReceiver` → `context.client().execute(...)` で `TvClientRuntime` へ配送。`sendInteract()`、`sendAction(byte[])`。Fabric の初期チャネル登録で `fugu:tv_state_s2c` / `fugu:tv_action_s2c` が listening channels に載り、`TvSubscriptionManager.isV2Capable` を満たす。
  2. **`TvMediaSourceResolver`**（純粋ヘルパ）: `TvSharedMediaView` の `ServiceCandidate` と `normalizedId` から正規 URL を再構成（`YOUTUBE` → `https://www.youtube.com/watch?v=<id>`、`NICO_NICO` → `https://www.nicovideo.jp/watch/<id>`）。ID 文字種・長さを検証し、不正・未対応候補は null。単体テスト。
  3. **`TvBinaryResolver`**: `FUGU_TV_YTDLP` / `FUGU_TV_FFMPEG` 環境変数 → `%LOCALAPPDATA%\fugu-companion\bin\yt-dlp.exe|ffmpeg.exe` → PATH の順で実行ファイルを解決。存在・実行可能を検証し、見つからなければ理由を返す。
  4. **`TvMediaPlayer`**:
     - `yt-dlp --no-playlist --no-warnings --no-progress --dump-single-json -f "bestvideo[height<=360][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=360]+bestaudio/best" <url>` を `ProcessBuilder`（シェル不使用・引数分離）で実行し、Gson で `requested_formats` の映像/音声 URL・タイトル・長さを取得。
     - 映像 ffmpeg: `-hide_banner -loglevel error -nostdin -ss <sec> -i <videoUrl> -an -vf "fps=12,scale=320:180:force_original_aspect_ratio=decrease,pad=320:180:(ow-iw)/2:(oh-ih)/2:black" -f rawvideo -pix_fmt rgba pipe:1`。専用スレッドが 1 フレーム 230,400B を読み、最新フレーム（320×180 RGBA）と連番を更新。読み取りペースで実時間再生を維持（ffmpeg の pipe バックプレッシャー、必要なら `-re` を検証）。
     - 音声 ffmpeg: `-hide_banner -loglevel error -nostdin -ss <sec> -i <audioUrl> -vn -ac 2 -ar 48000 -f s16le pipe:1`。
     - `stop()` は映像/音声/yt-dlp のプロセスツリー（`ProcessHandle.descendants()` 含む）を確実に終了し、スレッドを終了、ストリームを閉じる。停止・切断・メディア切替でリークゼロ。
     - 状態アクセサ: `isActive()`, `framesDecoded()`, `frameWidth/Height`, `latestFrameCopy()`, `latestFrameSeq()`, `audioStarted()`, `audioFramesApprox()`, `statusDetail()`, `lastError()`。
  5. **`TvAudioEngine`**: `VoiceAudioEngine` の専用 OpenAL コンテキスト方式を踏襲したストリーミング PCM16 プレイヤー（48kHz stereo、TV 座標への距離減衰は簡素化可、失敗時は `audioStarted=false` を記録して映像再生は継続）。解放時にソース/バッファ/コンテキスト/スレッドを閉じる。
  6. **`TvVideoTexture`**: 各 TV 用の 320×180 `DynamicTexture` を `TextureManager` に登録し、`NativeImage` へ ARGB 変換して `setPixels` → `upload()`。停止・切断で閉じて unregister。
  7. **`TvWorldScreenRenderer`**: `LevelRenderEvents.COLLECT_SUBMITS` で登録（`JukeboxWorldCoverRenderer` と同一 API）。`TvClientRuntime` のアクティブ FTV1 フレーム（`world/x/y/z/facing/sizeType/mountType`）から `TvFurnitureGeometry.screenCornersWorld` で画面クアッドを算出し、`submitCustomGeometry` + `RenderTypes.entityTranslucent(textureId)` + full-bright で実映像フレームを描画。TV 正面のわずかに手前へオフセットし Z-fighting を回避。64m 超・別ワールドはスキップ。
  8. **`TvClientRuntime`**:
     - 右クリックエッジ検出（`client.options.keyUse`、Screen 非表示時のみ）→ `TvClientNetworking.sendInteract()`（クールダウンあり）。
     - `OK <tvId>` 受信 → `TvSubscriptionAction.Subscribe(tvId, requestId, previousSubGen=0, watchAlong=false)` を `TvProtocolCodec.encodeClientAction` で送信。`FTV1` 初期応答 `subscribeRequestIdOrEmpty` 一致で購読確定し、`TvControlScreen(tvId, frame)` を開く。`ERR` / `FTC1` 拒否はログ＋短い画面通知。
     - `FTV1` 更新のたびに状態保持。`playState==PLAYING` かつ `currentMedia!=null` なら `TvMediaPlayer` を開始（同一メディア再生中は継続、メディア変更・seek seq 変更で再開始）。`IDLE/PAUSED/ERROR`・切断・退出で停止・テクスチャ解放。再生位置は `anchorVideoPosMs + (nowMs - anchorServerEpochMs) * playbackRate` で `-ss` に反映（クランプあり）。
     - 切断時リセット（再生停止・プロセス終了・画面クローズ）。公開アクセサ（`activeTvId`, `currentFrame`, `mediaPlayer`, `playbackActive`, `playbackFrameSeq`, `playbackFramesDecoded`, `playbackAudioStarted` 等）は clientBot 検証から参照可能にする。
  9. **`TvControlScreen`**: MC UI デザインシステム（`docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`、`McUiPalette` / `McGuiChrome`、`SignShopScreen` の実装パターン）準拠の石造りパネル画面。TV 状態（サイズ/所有者/再生状態/現在メディア）、URL 入力 `EditBox`（最大 512 文字、ヒント「YouTube / ニコニコの URL を貼り付け」）、「再生」ボタン（`player.connection.sendCommand("tv play " + url)` を送信して画面を閉じる）、「閉じる」ボタン、エラー/案内表示。Enter キーでも再生。テスト用に EditBox/再生ボタンへ通常の `Screens.getWidgets` 経由でアクセス可能。
  - `FuguCompanionClient.onInitializeClient()`: `TvClientNetworking.register(); TvClientRuntime.register(); TvWorldScreenRenderer.register();` を追加。既存機能・初期化順へ影響させない。

### 2-4. 検証専用ハーネス（clientBot / `real-client-test.ps1`）
- 新規 `TvPlaybackBotScenario`（`src/clientBot/.../bot`）＋ `FuguClientBotMod` へ `"tv-playback"` 分派追加:
  - 結合後: 位置 `60009.0 150 60015.0 180 0` へ TP → 右クリック（`client.options.keyUse.setDown(true/false)`）→ `TvControlScreen` 表示待ち → `EditBox` に `https://www.youtube.com/watch?v=dQw4w9WgXcQ` 設定（`setValue`・値一致検証）→ 静止画 `09-tv-control-ui-link-paste.png` → 「再生」ボタンクリック → 画面クローズ・チャット `tv: accepted` 検出 → `TvClientRuntime` の `framesDecoded` が十分増えるまで待機（上限 45 秒＝900 ticks、ffmpeg/yt-dlp の進行と `lastError` を step detail に記録）→ 静止画 `10-tv-youtube-rickroll-real-play.png` → 終了レポート（`playbackVerified=true`, `framesDecoded>0`, `screenOpened=true`, `buttonClicked=true`, `acceptedObserved=true` 等）。未達は FAIL。
  - `FrameCaptureRecorder`（既存の `FUGU_BOT_FRAMES_DIR` / `FUGU_BOT_FRAMES_FPS`）で操作〜再生開始の連続フレームを取得し、後で WebP アニメーションへエンコード。
- `distribution/scripts/real-client-test.ps1`: `$Scenario -eq "tv-playback"` を `b234b-tv-showcase` と同様のリソースパック適用・fixture DB 差し替え・RCON ルーム構築（新規座標、壁/床/装飾＋TV 4 パーツの ItemDisplay を RCON で配置）・join 設定・クリーンアップ対象へ追加。他シナリオ・既存引数は不変。
- 検証用リソースパック: 既存 `tv-showcase-pack.zip` のモデル/テクスチャ構成をベースに、TV スクリーンテクスチャだけを静止の暗色待機画面へ差し替えたローカル一時パック（`tv-playback-pack.zip`）を用意（既存パック本体・B-234b 証跡は不変）。これにより再生前は「待機画面」、再生後は「実際にデコードされたリックロール映像」が TV に映る対比を明確にする。

### 2-5. KantaLab 反映（`Platform/services/mc-live-hub`、git 管理外）
- `collector.py`: `_CURATED_BATCH_SHOT_SPECS["B-234b"]` を 13→16 メディアへ拡張（末尾に `09-tv-control-ui-link-paste.png`、`10-tv-youtube-rickroll-real-play.png`、`anim/05-tv-youtube-real-play.webp`）。summary/detail/specs/07・08 キャプション/`rate-fugutv-showcase` を「Wave 3 実 YouTube 取得・デコード再生対応（静止画11枚＋アニメ5本／全16メディア）」へ整合し、旧「実動画デコード・再生は今後（Wave 3）」の未実装注記を実態に合わせて更新。ショーケース用テクスチャである既存 01-04/anim01-04 の正直な注記は維持。
- `ai_search.py`: TV シノニムへ `TV操作` / `YouTube再生` / `実再生` 等の固有複合語を最小追加（裸語は追加せず誤爆防止）。既存負例を維持。
- `tests/test_collector.py` / `tests/test_ai_search.py`: 16 メディア・キャプション完全一致・kinds・文言・公開安全・AI 検索正例/負例を更新。
- 検証: 全 pytest・`node --check lab.js`・`mc-live-hub` 単独再起動（`MC_REPO_PATH` のみ worktree 上書き）・ローカル/公開 `/api/lab/catalog`・16 メディア HTTP 200/Content-Type/nosniff/バイト一致・AI 検索・`b275-e2e` を 16 メディア対応へ拡張した実 Chromium E2E（Desktop/Mobile）。証跡は新規 `docs/audits/2026-12-19-B-280-kantalab-shots/`、実機証跡は新規 `docs/audits/2026-12-19-B-280-tv-wave3-playback/`。

---

## 3. 検証・証跡・ゲート

1. **単体テスト／ビルド**: `fugu-tv-core`, `fugu-tv`, `fugu-companion-fabric` の対象テスト全実行 PASS、`:fugu-tv:compileJava`/`:fugu-tv:jar`、`:fugu-companion-fabric:compileClientBotJava` BUILD SUCCESSFUL。
2. **実機撮影（slot-2 / slot-3 を coord 予約）**: `real-client-test.ps1 -Scenario tv-playback -Target slot-2 -Owner <self> -ReservationId <res> -RequireCompanion -TimeoutSec 360 -EstimateMinutes 10`。`FUGU_TV_FIXTURE_DB`（検証用一時 DB）、`FUGU_TV_SHOWCASE_PACK`（待機画面パック）、`FUGU_TV_YTDLP` / `FUGU_TV_FFMPEG`（ローカル既存バイナリ）、`FUGU_BOT_FRAMES_DIR` / `FUGU_BOT_FRAMES_FPS=10` を設定。
   - `pass=true` / `reportPass=true` / `screenshots=3`（01 待機照準・09 操作 UI・10 実再生を B-280 証跡へ保存、KantaLab 公開は 09/10/anim05） / `fuguErrors=0` / `companionGateVerified=true` / `playbackVerified=true` / `framesDecoded>0` / `screenOpened=true` / `acceptedObserved=true`。`capture-report.json` / サーバーログで再生検証値とフレーム増加を確認（動画 URL は非ログ）。
   - 実行後 slot-2/3 は実行前バックアップへ SHA-256 復元（`mismatches=0`、新規 region ファイル削除、fixture/配布 JAR 復元）。`ffmpeg.exe` / `yt-dlp.exe` の残留プロセス 0。
   - KantaLab 公開用の静止画 2 枚（09/10）・証跡用 01 を含め 3 枚を保存し、連続フレームから WebP アニメーション 1 本（960×638・8fps・7.875 秒・ループ）を作成して B-280 証跡へ保存（既存 B-234b/B-275 証跡は未変更）。
3. **KantaLab**: 全 pytest PASS・`node --check` PASS・ローカル/公開 API 一致・16 メディア全件 200/nosniff/バイト一致・AI 検索全件 1 位・実 Chromium E2E `ok=true`（Desktop/Mobile・全16件・バッジ `全16件`）。
4. **独立 Read-Only パトロール 4 体**（Muse Ember 1.1 Max ×3＋SubQ Savant 1.4 Free Max ×1）**P0=0 / P1=0**、**独立 Visual QA**（`gemini-4-neon-high`）PASS。
5. **記録・コミット・main統合**: 検証記録・パトロール記録・Visual QA 記録を作成し、計画書を検証完了化してコミット（`1fea808d`）。最新 main を取り込んで（`55ae5009`）対象 3 モジュール 1,063 tests を再実行後、`main` へ統合（`fc3bfb9b`）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは編集せず、統合後に main 上で更新。詳細 [main 統合記録](../audits/2026-12-19-B-280-main-integration.md)。

---

## 4. 完了条件
- [x] TV 右クリック操作（照準・距離・権限検証）と TV 操作 UI（URL 貼付・再生）が実機で動作
- [x] `/tv play` 受理後、実 YouTube URL をクライアントで取得・デコードし、TV 画面へ実映像を 3D 描画、音声再生を試行（プロセスリークゼロ）
- [x] 実機スクショ 2 枚（証跡用 01 を含め 3 枚保存）＋連続アニメーション 1 本を取得し、slot-3 を SHA-256 復元
- [x] KantaLab 16 メディア・文言・AI 検索・テスト・ローカル/公開 API・実 Chromium E2E PASS
- [x] 独立パトロール 4 体 PASS（P0=0 / P1=0、P2 は将来の堅牢性 1 件を既知記録）・独立 Visual QA PASS
- [x] 検証記録・計画書 検証完了化・コミット（`main` 統合は dirty 解消後）

### 検証記録
- [検証記録](../audits/2026-12-19-B-280-tv-wave3-playback-verification.md)
- [独立パトロール記録](../audits/2026-12-19-B-280-patrols.md)
- [独立 Visual QA 記録](../audits/2026-12-19-B-280-kantalab-visual-qa.md)
- [main 統合記録](../audits/2026-12-19-B-280-main-integration.md)
