# B-275 検証記録: Fugu TV URL 貼付対応＋実機リンク貼付画面・KantaLab 反映

- **作成日**: 2026-12-19
- **状態**: 実装・単体テスト・実機撮影・KantaLab 検証完了（独立パトロール・Visual QA 結果は §6 に追記）
- **計画書**: [B-275-TV-URL-PASTE-AND-SHOTS.md](../batches/B-275-TV-URL-PASTE-AND-SHOTS.md)
- **関連**: [B-234b-TV-VISUAL-SHOWCASE.md](../batches/B-234b-TV-VISUAL-SHOWCASE.md) / [B-272-KANTALAB-TV-SHOWCASE.md](../batches/B-272-KANTALAB-TV-SHOWCASE.md)
- **作業ブランチ / worktree**: `feat/b234b-tv-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b234b-tv-showcase`
- **保護境界**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番プレイヤーデータ・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。変更は検証スロットと作業 worktree、git 管理外の KantaLab Platform（既存並行レーン変更を保持した最小差分）のみ。

---

## 1. 実装サマリ

### 1-1. `fugu-tv`（URL 貼付対応）
- `TvCatalogService.classifyCommandSource`: `://` を含むソースを純粋パーサー `TvMediaUrlParser.parse`（DNS/HTTP なし）で解析。`YOUTUBE` / `NICO_NICO` かつ `TvQueueAction.validateStructuredMediaId` を通過するものだけ受理し、`normalizedId`（動画 ID）・`durationSec=0`・`UNVERIFIED` / `UNKNOWN`・`liveHint` 保持の view を返す。URL 生文字列は view・title・応答へ残さない。`http://`・未知ホスト・不正 ID・非 443・userinfo・外部直リンク MP4/WebM は `INVALID_FRAME`。
- `TvCommand.handlePlay`: `prepareMutation`（TV 探索・lease）より前に `classifyCommandSource` を実施。不正 URL は lease を取らず `tv play: rejected INVALID_FRAME`。
- 既存 `youtube:<id>` / `nico:<id>` / ローカル ID 経路は不変。
- 対象: `fugu-tv/src/main/java/dev/fugu/tv/catalog/TvCatalogService.java`、`.../cmd/TvCommand.java`、テスト 2 ファイル（`TvCatalogServiceTest` / `TvCommandTest`）。

### 1-2. 検証専用ハーネス
- `TvShowcaseBotScenario`: 既存 6 ショットの後に `07-tv-link-paste-input.png`（`ChatScreen` の入力欄へ `/tv play https://www.youtube.com/watch?v=dQw4w9WgXcQ` を設定して撮影）と `08-tv-link-play-accepted.png`（送信後チャット行で `tv: accepted` を検出して撮影）を追加。`EXPECTED_SCREENSHOTS=8`。`acceptedObserved` / `attempts` / `waitedTicks` / `lastTvLine` を report に、`attempts` / `waitedTicks` / `acceptedObserved` を timeline に記録。
- `distribution/scripts/real-client-test.ps1`: `b234b-tv-showcase` かつ環境変数 `FUGU_TV_FIXTURE_DB` 指定時のみ、Paper 起動前に `plugins/FuguTv/tv.db`（WAL/SHM 含む）を検証用フィクスチャ DB へ差し替え。環境変数未指定時は従来動作。

### 1-3. KantaLab Platform（`C:\Users\12100f\Desktop\Platform\services\mc-live-hub`、git 管理外）
- `catalog/collector.py`: `_CURATED_BATCH_SHOT_SPECS["B-234b"]` へ 07/08 を追加（11→13 メディア、image×9＋animation×4）。B-234b の summary/detail/specs を URL 貼付対応・`tv: accepted`・動画 ID 正規化・Wave 3 注記へ更新。`/tv` glossary desc と `rate-fugutv-showcase`（静止画 9 枚＋アニメ 4 本／全 13 メディア）を更新。
- `services/ai_search.py`: `_FUGU_TV_SYNONYMS` を 14→24 語へ拡張（`URL貼り付け` / `リンクを貼る` / `YouTube URL` / `動画URL` / `YouTubeのURL` 等）。裸の `URL` / `リンク` は追加せず汎用語誤爆を防止。
- `tests/test_collector.py` / `tests/test_ai_search.py`: 13 メディア・キャプション完全一致・kinds・新規文言・禁止語・AI 検索正例／負例を追加。並行レーンのエントリ・シノニムは保持。

---

## 2. 単体テスト・ビルド結果

| 対象 | コマンド | 結果 | 証跡 |
|---|---|---|---|
| `fugu-tv` 全テスト | `.\gradlew.bat :fugu-tv:test --rerun-tasks --no-daemon` | **BUILD SUCCESSFUL**（exit 0） | [tests-fugu-tv.txt](2026-12-19-B-275-tv-url-paste/tests-fugu-tv.txt) |
| `fugu-tv` JAR | `.\gradlew.bat :fugu-tv:jar --no-daemon` | **BUILD SUCCESSFUL**（exit 0） | [jar-build.log](2026-12-19-B-275-tv-url-paste/jar-build.log) |
| Companion clientBot コンパイル | `.\gradlew.bat :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon` | **BUILD SUCCESSFUL in 39s**（exit 0・12 tasks executed） | [compile-client-bot.txt](2026-12-19-B-275-tv-url-paste/compile-client-bot.txt) |
| KantaLab Platform 全 pytest | `python.exe -B -m pytest -q -p no:cacheprovider` | **254 passed in 51.09s**（exit 0） | [pytest-full.log](2026-12-19-B-275-kantalab-shots/pytest-full.log) |
| `lab.js` 構文 | `node --check src\mc_live_hub\web\lab.js` | **exit 0** | [node-check.log](2026-12-19-B-275-kantalab-shots/node-check.log) |

- 追加テスト内容: YouTube watch / youtu.be / shorts / live の受理と `liveHint` 保持、ニコニコ URL 受理、`http://`・未知ホスト・不正 ID・非 443・userinfo・外部 MP4/WebM・`youtube://` の `INVALID_FRAME` 拒否、`/tv play` / `/tv queue add` で正規化 ID が状態に載り URL 生文字列が漏れないこと、不正 URL で lease を取らないこと、既存互換の回帰。

---

## 3. 実機撮影（slot-2）

- **実行コマンド**:
  `real-client-test.ps1 -Scenario b234b-tv-showcase -Target C:\Users\12100f\AppData\Local\fugu-verify\slot-2 -Owner ses_d930c9b24ffeJDlKciYo8wo2mG -ReservationId res-1d21d51d2fa5 -RequireCompanion -TimeoutSec 300 -EstimateMinutes 10`
- **環境変数**: `FUGU_TV_FIXTURE_DB=C:\Users\12100f\AppData\Local\Temp\opencode\b275-tv-fixture.db`、`FUGU_TV_SHOWCASE_PACK` は既定の検証用パック。予約枠 12:25:44–12:35:44 JST 内、run ディレクトリ作成 12:25:57、clientBot 開始 12:26:34、report 完了 12:27:08、スクリプト終了 12:27:16（JST）。
- **実行 ID**: `20261219-122557-slot-2-p44380-b234b-tv-showcase`
- **結果**: `pass=true` / `reportPass=true` / `clientExitCode=0` / `timedOut=false` / `screenshotCount=8` / `serverFuguErrorCount=0` / `serverErrorCount=0` / `companionGateVerified=true` / `restoreOk=true`。サマリ `fatalError=null`。
- **07/08 ステップ**:
  - `link_paste_input`: PASS（`cmd=/tv play https://www.youtube.com/watch?v=dQw4w9WgXcQ`）
  - `link_play_accepted`: PASS（`acceptedObserved=true`、`attempts=1`、`waitedTicks=1`、`lastTvLine=tv: accepted`）
  - 補足（パトロール A P3-1）: 07 は `ChatScreen` の `EditBox` に貼付文字列を設定して撮影し、08 は閉じた後に同じ `/tv play https://…` コマンドをクライアントのコマンド送信経路で送信し、チャット欄で `tv: accepted` を検出して撮影している（入力欄の Enter 相当のコマンド送信）。
- **撮影所要**: report 全体 `elapsedMs=34640`（34.64 秒）。既存 6 ショットもすべて PASS。
- **画面証跡（新規 B-275 フォルダのみ。B-234b 証跡は未変更）**:

| ファイル | 内容 | サイズ | SHA-256 |
|---|---|---:|---|
| `07-tv-link-paste-input.png` | チャット入力欄に `/tv play https://www.youtube.com/watch?v=dQw4w9WgXcQ` を貼った実機画面 | 527,780 B | `327fc240c950e79e1c34174d6a2c21601795b0c02a17bdd4ca2536dd57e52a4c` |
| `08-tv-link-play-accepted.png` | 送信後、実プラグインから `tv: accepted` が返った実機チャット応答画面 | 528,907 B | `6d0da74b70c1bb2ded36b0211c444b43b75e9726457b6a663acf9e0ab1d82750` |

- **証跡一覧**: [capture-report.json](2026-12-19-B-275-tv-url-paste/capture-report.json) / [capture-summary.json](2026-12-19-B-275-tv-url-paste/capture-summary.json) / [capture-timeline.json](2026-12-19-B-275-tv-url-paste/capture-timeline.json) / [real-client-run.log](2026-12-19-B-275-tv-url-paste/real-client-run.log) / [slot2-backup-before.tsv](2026-12-19-B-275-tv-url-paste/slot2-backup-before.tsv) / [slot2-restore-verification.json](2026-12-19-B-275-tv-url-paste/slot2-restore-verification.json) / [evidence-manifest.sha256](2026-12-19-B-275-tv-url-paste/evidence-manifest.sha256)

### 3-1. 検証用 TV フィクスチャと slot-2 復元
- **フィクスチャ DB**: slot-2 の `tv-backup-1797649558444.db` を複製し、ACTIVE 行 `29d77509-ad34-4b00-9f7a-e3f403f01a56` を検証用座標 `(60009,150,60014)`・`world=world`・`world_uuid=00000000-0000-0000-0000-000000000000` へ調整した一時 DB（SHA-256 `afe26fe7111067ca23bca7e9cfc68aca5f3340236fa622aa79ba3d9a78a651be`、274,432 B）。本番・本番 DB には未使用。購入・設置フローは対象外。
- **配備 JAR**: 撮影時のみ作業 worktree の `FuguTv-0.1.0-TV.jar`（SHA-256 `7063d3bbd20c83b26104594b2af2385d2741ff00f56e80535541636ba896694a`、595,201 B）を slot-2 `plugins/FuguTv.jar` へ配置。終了後、元の配備 JAR（SHA-256 `4b4dc5e29cdb5217a43e8aad7f5ac519a0f0a6920cf7a2673320db8fdfa69841`、594,915 B）へ復元。
- **バックアップ／復元**: 実行前に slot-2 の 59 ファイル（6,490,719 B、マニフェスト SHA-256 `4745b0ba19f101fae7dc7d7032a385388efe2d6eebcacb3eb2299931a2080e6a`）を取得し、実行後 `restored_files=59 mismatches=0`、新規生成 region 3 ファイル（`r.117.117` の region/entities/poi）を削除。`plugins/FuguTv` ディレクトリ（tv.db 含む）・`FuguTv.jar`・FuguCore/FuguVillagerBridge・world/playerdata 等・`server.properties` / `ops.json` の SHA-256 一致を確認。詳細は [slot2-restore-verification.json](2026-12-19-B-275-tv-url-paste/slot2-restore-verification.json)。

---

## 4. KantaLab 検証

- **サービス再起動**: `stop-platform.ps1 -Service mc-live-hub` → `b275-start-mc-live-hub.ps1 -RepoPath <worktree>`（プロセス環境のみ `MC_REPO_PATH` 上書き、`.env` 不変）。`pid=47528 healthy=True mode=worktree-override`、health 200。証跡 [service-restart.log](2026-12-19-B-275-kantalab-shots/service-restart.log)。
- **カタログ（ローカル／公開）**: `catalog_version=v-b38e88cb2cffdf6b` で一致、`featureCount=69`（worktree の公開可能な計画書・証跡に基づく件数）、TV feature `feat-fugutv-three-size-showcase` は `implemented_date=2026-12-19`、`screenshots=13`、kinds `image×4＋animation×4＋image×5`。summary/detail/specs（5 件）・`/tv` glossary desc・`rate-fugutv-showcase`（名前「静止画 9 枚＋アニメ 4 本」、値「全 13 メディア」、Wave 3 注記）を確認。`catalog_version` と件数は取得時点（12:39–12:40 JST）の値で、共有サービスは並行レーンの再起動によりその後変動し得る。
- **メディア 13 件**: ローカル／公開とも HTTP 200、Content-Type（PNG/WebP）、`X-Content-Type-Options: nosniff`、公開元ファイルとのバイト一致を全件確認。07/08 のキャプションは B-275 の公開安全文言と完全一致。禁止語スキャン（sanitizer）違反 0。詳細 [verify-api.json](2026-12-19-B-275-kantalab-shots/verify-api.json)。
- **AI 検索（ローカル／公開）**: 実 API で以下すべて TV feature が 1 位、禁止語・`http://`/`https://` 文字列なし。

| クエリ | ローカル | 公開 |
|---|---|---|
| Fugu TV | 1 位 | 1 位 |
| URL貼り付け | 1 位 | 1 位 |
| YouTube URL | 1 位 | 1 位 |
| 動画URL | 1 位 | —（公開は上記 3 クエリで確認） |
| リンクを貼る | 1 位 | —（公開は上記 3 クエリで確認） |

- **実 Chromium E2E**（`https://knt5.com`、Playwright / headless Chrome）: `ok=true`、全 subChecks（apiOk / animSectionOk / desktopOk / drawerOk / drawerAnimOk / lightboxOk / ratesOk / mobileOk / mdrawerOk / errorsOk）true。コンソール・ページ・リクエスト失敗・HTTP エラー各 0。
  - Desktop: TV カード先頭タイトル Fugu TV、バッジ `全13件`、横スクロールなし、画像欠け 0。Drawer はサムネイル 13 件・欠け 0、アニメーション（5 番目 showroom WebP）表示 OK、ライトボックス `5 / 13` → `6 / 13` 遷移とキャプション OK。
  - Mobile（390×844）: バッジ `全13件`、Drawer サムネイル 13 件、横スクロールなし、画像欠け 0、アニメーション表示 OK。
  - Rates: `Fugu TV 3サイズ` と `Fugu TV 実機ビジュアルショーケース（静止画9枚＋アニメ4本）` の 2 行を確認。
  - 証跡: [e2e-result.json](2026-12-19-B-275-kantalab-shots/e2e-result.json) / [e2e-console.log](2026-12-19-B-275-kantalab-shots/e2e-console.log) / スクリーンショット 8 枚（`kantalab-desktop-*.png` / `kantalab-mobile-*.png`） / [evidence-manifest.sha256](2026-12-19-B-275-kantalab-shots/evidence-manifest.sha256)。

---

## 5. 非ゴール・未実施の明示

- 実動画のデコード・再生（Companion Wave 3）、YouTube/NicoNico/MP4 の実メディア取得（外部アクセス）、外部 MP4/WebM 直リンクの受理は未実装のまま（計画どおり非ゴール）。URL は動画 ID へ正規化して `UNVERIFIED` で受理し、`liveHint` のみ保持する。
- TV 購入・設置フローの実クライアント検証は対象外。撮影時の TV フィクスチャは検証専用 DB 行の座標調整による。
- `main` は他セッションの未コミット変更で dirty のため、本ブランチの `main` 統合と `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新は保留（統合後に実施）。B-234b 既存証跡フォルダは未変更。

---

## 6. 独立パトロール・Visual QA

- **独立 Read-Only パトロール 4 体（新規セッション）: 全 4 体 PASS（P0=0 / P1=0）**
  - パトロール A（Muse Ember 1.1 Max・`fugu-tv`/ハーネス）: **PASS（P0=0 / P1=0 / P2=1 / P3=2）**。URL 受理仕様・lease 前分類・テスト・07/08 検証・証跡再計算・安全境界を確認。P2 は未受理時にハーネスが PASS 記録し得る将来リスク（今回 `acceptedObserved=true` で証跡有効）、P3 は 07/08 送信経路の透明性・fixture 復元運用。
  - パトロール B（Muse Ember 1.1 Max・KantaLab/AI 検索/公開安全）: **PASS（P0=0 / P1=0 / P2=1 / P3=2）**。13 メディア・公開安全 0 件・並行レーン保持・AI 検索展開／負例・証跡再計算を確認。P2 の検証記録 AI 検索表の公開クエリ記載誤りは修正済み、P3 は任意のテスト網羅拡張。
  - パトロール C（Muse Ember 1.1 Max・文書/計画/安全境界/証跡）: **PASS（P0=0 / P1=0 / P2=0 / P3=3）**。計画・記録・マニフェスト・安全走査・変更範囲・リンクを確認。P3 の compile/jar ログ強化は再実行・追加で対応済み、feature ダンプは任意として記録。
  - パトロール D（SubQ Savant 1.4 Free Max・異種横断検算）: **PASS（P0=0 / P1=0 / P2=1 / P3=3）**。13 メディアの再計算・URL ID 再計算・マニフェスト・復元実体（現 slot-2 JAR 一致を含む）・fixture DB 内容・E2E/ログ整合・並行レーン保持を独立確認。P2 は A と同内容のハーネス将来リスク（今回の証跡有効）。P3 は `service-start.out` の旧試行 PID 残骸（最終起動の `pid=47528` へ差し替え済み）、`lastTvLine` 記録先の文言（修正済み）、B-234b 既存 showroom アニメの 8fps 表記（可変間隔で平均 6.25fps・既存 B-234b 由来で対象外）。
  - 詳細: [2026-12-19-B-275-patrols.md](2026-12-19-B-275-patrols.md)
- **独立 Visual QA（`gemini-4-neon-high`・画像入力対応・Read-Only）: PASS（P0=0 / P1=0 / P2=1 / P3=2）**
  - 07/08 実機画面（URL 貼付入力・`tv: accepted` 応答、描画破損／非公開文字列なし）、KantaLab Desktop/Mobile 8 スクリーンショット（バッジ `全13件`、要約 6+1+2+4=13 整合、ドロワー 13 サムネイル、末尾 07/08 識別、ライトボックス `5/13`→`6/13`、料率 2 行、正直な注記、横溢れ・欠け画像 0）を目視確認。
  - P2 は B-234b 既存 `06-tv-command.png` の `admin|verify` 映り込み残存（B-275 対象外・新規 07/08 は非該当）、P3 は 07/08 上部の更新通知表示と固定ビューポート撮影によるスクロール外要素。
  - 詳細: [2026-12-19-B-275-kantalab-visual-qa.md](2026-12-19-B-275-kantalab-visual-qa.md)
- **最終判定**: 独立パトロール 4 体すべて PASS（P0=0 / P1=0）、独立 Visual QA PASS（P0=0 / P1=0）。未解消の P2/P3 は非ブロッキングの既知事項・将来改善候補として記録。
