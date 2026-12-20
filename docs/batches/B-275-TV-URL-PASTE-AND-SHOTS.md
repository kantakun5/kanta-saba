# B-275: Fugu TV URL貼付対応（`/tv play`・`/tv queue add`）＋実機リンク貼付画面の追加・KantaLab反映

- **状態**: 検証完了（独立パトロール 4 体・Visual QA PASS、実機撮影 8 ショット・KantaLab 13 メディア・実 Chromium E2E PASS。`main` は他セッション未コミットで dirty のため統合保留）
- **作成日**: 2026-12-19
- **関連**: [B-234b-TV-VISUAL-SHOWCASE.md](./B-234b-TV-VISUAL-SHOWCASE.md) / [B-234b-FUGU-TV-PAPER-PLUGIN.md](./B-234b-FUGU-TV-PAPER-PLUGIN.md) / [B-234b-2-FUGU-TV-WAVE2B-GENERAL-SALE.md](./B-234b-2-FUGU-TV-WAVE2B-GENERAL-SALE.md) / [B-272-KANTALAB-TV-SHOWCASE.md](./B-272-KANTALAB-TV-SHOWCASE.md) / [B-234a-FUGU-TV-CORE-AND-MODELS.md](./B-234a-FUGU-TV-CORE-AND-MODELS.md) / [B-234-FUGU-TV-FIRETV-SYNC-WATCH.md](./B-234-FUGU-TV-FIRETV-SYNC-WATCH.md)
- **担当モジュール**: `fugu-tv`（コマンド URL 受理）／`fugu-companion-fabric`（検証専用 clientBot シナリオ拡張）／`distribution`（`real-client-test.ps1` の b234b-tv-showcase 分岐）／`docs`（計画・検証・証跡）／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab。git 管理外）
- **作業ブランチ / worktree**: `feat/b234b-tv-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b234b-tv-showcase`
- **保護境界**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。既存リソースパック・ゲーム内経済値・本番設定は変更しない。検証スロット内のテストデータのみ操作し、実行前バックアップと SHA-256 復元を記録する。

---

## 1. ゴール / 非ゴール

### ゴール
1. **実際のリンク貼付対応**: `/tv play <URL>`・`/tv queue add <URL>` で、実際に貼った HTTPS の YouTube / ニコニコ動画 URL を既存 `TvMediaUrlParser` で解析・正規化して受理する（`youtube:<id>`・`nico:<id>`・承認済みローカル ID は従来どおり）。外部 DNS/HTTP アクセスは行わない。不正 URL（http・他ホスト・非 443 ポート・userinfo・不正 ID 等）は `INVALID_FRAME` で拒否し、未登録の外部直リンク MP4/WebM は従来どおり拒否を維持する。
2. **実機リンク貼付画面の追加**: 実クライアント（Fabric + Fugu Companion / `-RequireCompanion`）で、
   - `07-tv-link-paste-input.png`: チャット入力欄に `/tv play https://www.youtube.com/watch?v=dQw4w9WgXcQ` を貼った実機画面
   - `08-tv-link-play-accepted.png`: 送信後、実プラグインから `tv: accepted` が返る実機チャット応答画面
   を撮影する。応答確認には検証スロット内の検証用 TV フィクスチャ（バックアップ済み `tv.db` の既存 ACTIVE 行を検証用座標へ調整したもの。購入フローは対象外）を用い、実動画デコード・TV 画面での実再生は Wave 3 未実装のままである旨を明記する。
3. **ギャラリー・KantaLab 反映**: 新規 `docs/audits/2026-12-19-B-275-tv-url-paste/` に 07/08 PNG・実行証跡を保存し、KantaLab の TV ショーケース feature（`feat-fugutv-three-size-showcase`）を 11→13 メディアへ拡張。要約・詳細・specs・`/tv` glossary・AI 検索シノニム・テスト・キャプションを更新し、ローカル／公開 API・13 メディア・AI 検索・実 Chromium E2E・独立パトロール 4 体・Visual QA を PASS させる。

### 非ゴール
- 実動画のデコード・再生（Companion Wave 3）、YouTube/NicoNico/MP4 の実メディア取得（外部アクセス）、外部 MP4/WebM 直リンクの新規受理（未登録ローカルメディア方針は維持）。
- TV ホーム UI（Wave 3/4）の新規実装、購入・設置フローの実クライアント検証。
- 既存 B-234b 証跡フォルダ（`docs/audits/2026-12-19-B-234b-tv-showcase/`）の改変（ハッシュ証跡を維持し、追加分は B-275 フォルダへ分離）。
- 本番・`pins.json`・既存リソースパック・ゲーム内数値の変更。

---

## 2. 実装設計

### 2-1. `fugu-tv`（URL 貼付対応）
- `fugu-tv/src/main/java/dev/fugu/tv/catalog/TvCatalogService.java`
  - `classifyCommandSource(String source, String titleHintOrEmpty)` に生 URL 経路を追加:
    - `https://` を含む文字列（`://` を含む場合）は `TvMediaUrlParser.parse(source)`（`fugu-tv-core` の純粋パーサー、DNS/HTTP なし）で解析。
    - 解析成功かつ `ServiceCandidate.YOUTUBE` / `NICO_NICO` の場合は、既存構造化 ID と同じ公開検証（`TvQueueAction.validateStructuredMediaId` 相当）を通し、`normalizedId` は動画 ID（URL 生文字列を状態・応答へ残さない）、`durationSec=0`・`accessStatus=UNVERIFIED`・`seekability=UNKNOWN`、`liveHint` はパーサー結果を保持して受理。
    - それ以外（不正形式・http・未知ホスト・非 443・userinfo・ID 不一致・外部直リンク MP4/WebM 等）は `INVALID_FRAME` 拒否（外部直リンクは未登録ローカルメディア扱いの既存方針を維持）。
    - 既存 `youtube:<id>` / `nico:<id>` / bare local id 経路は不変。
  - `TvCommand.handlePlay`: `prepareMutation`（TV 探索・lease 取得）より前に `classifyCommandSource` を実施し、不正 URL では lease を取らず拒否応答を返す。受理時の挙動（PLAY_EXPLICIT）は不変。
  - Javadoc 更新（URL 貼付対応・UNVERIFIED 維持・ネットワークなし）。
- `fugu-tv/src/test/.../catalog/TvCatalogServiceTest.java` / `cmd/TvCommandTest.java`
  - YouTube watch / youtu.be / shorts / live の実 URL 受理、`liveHint` 保持、NicoNico URL 受理、`http://`・未知ホスト・不正 ID・非 443・userinfo・外部 MP4/WebM の `INVALID_FRAME` 拒否、既存 `youtube:<id>` 互換、`/tv play`/`/tv queue add` 経路で正規化 ID が状態に載り URL 生文字列が漏れないこと、を検証。
  - 既存テスト非破壊。`:fugu-tv:test`（可能なら `:fugu-tv:check`）PASS。

### 2-2. 実機撮影（検証専用ハーネスのみ）
- `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/TvShowcaseBotScenario.java`
  - 既存 6 ショットの後へ 2 シーンを追加（`EXPECTED_SCREENSHOTS=8`）:
    - チャット入力欄を開き `/tv play https://www.youtube.com/watch?v=dQw4w9WgXcQ` を貼った状態で `07-tv-link-paste-input.png` を撮影。
    - 送信して `tv: accepted` 応答を待ってから `08-tv-link-play-accepted.png` を撮影（応答待ちは固定待ちではなくチャット/ログ検知または十分な待機＋応答確認を実装）。
  - HUD 表示は 06 と同様の見せ方（応答画面でチャットが見えること）。クリーンな撮影のため既存の chat クリア・toast クリア機構を再利用。
- `distribution/scripts/real-client-test.ps1`（`b234b-tv-showcase` 専用分岐のみ）
  - 環境変数 `FUGU_TV_FIXTURE_DB` が指定された場合のみ、Paper 起動前に検証スロットの `plugins/FuguTv/tv.db`（`-wal`/`-shm` 含む）を検証用フィクスチャ DB で差し替える（元ファイルは実行前バックアップから復元）。既存他シナリオの動作・引数・タイムアウトは不変。
  - 既存の RCON ショールーム構築・掃除・slot ファイル復元は維持。
- **検証用 TV フィクスチャ**: 過去の検証実行で生成された slot-2 の `tv.db` バックアップ（FuguTv プラグインが生成した整合スナップショット）を複製し、ACTIVE 行 1 台の座標をショールーム至近（カメラ背後・12m 以内）へ調整したものを検証スロット内のみで使用。購入フロー・実 TV 設置フローは対象外とし、撮影後はスロットの `FuguTv` データを含め実行前状態へ SHA-256 復元する。
- 実行: slot-2 を予約（他レーン解放後）し、`real-client-test.ps1 -Scenario b234b-tv-showcase -Target slot-2 -RequireCompanion -TimeoutSec 300` を実行。`pass=true` / `reportPass=true` / `fuguErrors=0` / `companionGateVerified=true` / `screenshots=8` を確認。実行前後バックアップ・復元検証を記録。

### 2-3. ギャラリー・KantaLab 反映
- 新規 `docs/audits/2026-12-19-B-275-tv-url-paste/` に `07-tv-link-paste-input.png`・`08-tv-link-play-accepted.png`・実行サマリ・マニフェストを保存（元 B-234b 証跡は未変更）。
- `Platform/services/mc-live-hub`（バックアップ取得後、既存並行レーン変更を保持して最小追記）:
  - `collector.py`: `_CURATED_BATCH_SHOT_SPECS["B-234b"]` 末尾へ 07/08 を追加（合計 13 メディア・image×9＋animation×4）。feature の summary/detail/specs に「YouTube URL を貼って `/tv play` / `/tv queue add` で受理（UNVERIFIED・実動画デコードは Wave 3 未実装）」を追記。`/tv` glossary の desc に URL 貼付対応を追記（200 文字以内）。`rate-fugutv-showcase` の名称/値を 13 メディア（静止画 9 枚＋アニメ 4 本）へ整合。
  - `ai_search.py`: TV シノニムへ `URL` / `リンク` 系の固有語（例: `URL貼り付け`, `リンクを貼る`, `youtube url`, `YouTube URL` 等）を追加し誤爆しないよう負例確認。
  - `tests/test_collector.py` / `tests/test_ai_search.py`: 13 メディア・キャプション完全一致・kinds・新キャプション・禁止語を検証へ更新。
- 検証: `pytest` 全件・`node --check lab.js`・`mc-live-hub` 単独再起動（検証中はプロセス環境 `MC_REPO_PATH` のみ worktree 上書き、`.env` 不変）・ローカル／公開 `/api/lab/catalog`・13 メディア HTTP 200/Content-Type/nosniff/バイト一致・AI 検索・実 Chromium E2E（Desktop/Mobile、13 メディア・新キャプション表示）。証跡は `docs/audits/2026-12-19-B-275-kantalab-shots/` に保存。
- 独立 Read-Only パトロール 4 体（Muse Ember 1.1 Max×3＋SubQ Savant 1.4 Max×1）と独立 Visual QA（`gemini-4-neon-high`）で **P0=0 / P1=0**。検証記録・計画書を更新しコミット。
- `main` が他セッションの未コミットファイルで dirty の間は統合を保留し、`STATUS.md` / `NEXT-CONTEXT.md` は作業ブランチで編集しない（統合後に更新）。

---

## 3. 完了条件
- [x] `/tv play <URL>`・`/tv queue add <URL>` が実 YouTube/NicoNico URL を受理し、既存コマンド・不正 URL 拒否・外部直リンク拒否を維持（`:fugu-tv:test` PASS）
- [x] 実クライアントで `07-tv-link-paste-input.png`・`08-tv-link-play-accepted.png` を撮影（`pass=true`・`screenshots=8`・`fuguErrors=0`）し、slot-2 を実行前状態へ SHA-256 復元
- [x] KantaLab が 13 メディア・新キャプション・URL 貼付説明へ更新され、`pytest` 全件・`node --check lab.js`・ローカル／公開 API・13 メディア・AI 検索・実 Chromium E2E PASS
- [x] 独立パトロール 4 体 PASS（P0=0 / P1=0）・独立 Visual QA PASS
- [x] 検証記録・計画書 検証完了化・コミット
- [ ] `main` 統合・`STATUS.md` / `NEXT-CONTEXT.md` 更新・通常 `.env` 最終確認（`main` dirty 解消後）

---

## 4. 最終検証サマリ（2026-12-19）

- **実装**: `fugu-tv` URL 貼付受理（YouTube/NicoNico を純粋パーサーで正規化・UNVERIFIED/UNKNOWN・`liveHint` 保持・生 URL 非残留、http/未知ホスト/不正 ID/非 443/userinfo/外部 MP4・WebM は `INVALID_FRAME`）＋ `TvCommand.handlePlay` の lease 前分類。既存 `youtube:`/`nico:`/bare local ID 互換。
- **テスト／ビルド**: `:fugu-tv:test --rerun-tasks` BUILD SUCCESSFUL、`:fugu-tv:jar` BUILD SUCCESSFUL、`:fugu-companion-fabric:compileClientBotJava --rerun-tasks` BUILD SUCCESSFUL（39s）、Platform `pytest` **254 passed in 51.09s**、`node --check lab.js` exit 0。
- **実機撮影**: slot-2（予約 12:25:44–12:35:44 JST）、runId `20261219-122557-slot-2-p44380-b234b-tv-showcase`、`pass=true` / `reportPass=true` / `clientExitCode=0` / `screenshots=8` / `fuguErrors=0` / `companionGateVerified=true`。`link_play_accepted` は `acceptedObserved=true` / `attempts=1` / `waitedTicks=1` / `lastTvLine=tv: accepted`。07/08 PNG 取得、slot-2 は 59 ファイル復元（mismatches=0）・新 region 3 削除・配備 JAR 復元。
- **KantaLab**: `catalog_version=v-b38e88cb2cffdf6b`（ローカル／公開一致・取得時点）、featureCount 69、TV feature 13 メディア（image×9＋animation×4）、13 メディア全件 HTTP 200/Content-Type/nosniff/バイト一致、AI 検索ローカル 5 クエリ・公開 3 クエリ全件 1 位、実 Chromium E2E `ok=true`（subChecks 全 true・エラー 0・Desktop/Mobile 13 サムネイル・バッジ `全13件`・lightbox `5/13`→`6/13`）。
- **独立検証**: パトロール 4 体（Muse Ember 1.1 Max×3＋SubQ Savant 1.4 Free Max×1）すべて **PASS（P0=0 / P1=0）**、Visual QA（`gemini-4-neon-high`）**PASS（P0=0 / P1=0 / P2=1 / P3=2）**。非ブロッキング P2/P3 は記録・対応済み。
- **証跡**: [検証記録](../audits/2026-12-19-B-275-tv-url-paste-verification.md) / [パトロール記録](../audits/2026-12-19-B-275-patrols.md) / [Visual QA 記録](../audits/2026-12-19-B-275-kantalab-visual-qa.md) / 実機 [2026-12-19-B-275-tv-url-paste/](../audits/2026-12-19-B-275-tv-url-paste/) / KantaLab [2026-12-19-B-275-kantalab-shots/](../audits/2026-12-19-B-275-kantalab-shots/)。B-234b 既存証跡は未変更。
- **`main` 統合**: 他セッションの未コミット変更で dirty のため保留（`STATUS.md` / `NEXT-CONTEXT.md` は作業ブランチ未編集）。
