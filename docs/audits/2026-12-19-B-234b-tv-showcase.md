# B-234b 補遺: Fugu TV 実機ビジュアル確認ギャラリー 検証記録

- **作成日**: 2026-12-19
- **状態**: 検証完了（独立パトロール 4 体・Visual QA PASS、`main` 統合保留：他セッション未コミット 9 件で main dirty）
- **計画書**: [B-234b-TV-VISUAL-SHOWCASE.md](../batches/B-234b-TV-VISUAL-SHOWCASE.md)
- **親バッチ**: [B-234b-FUGU-TV-PAPER-PLUGIN.md](../batches/B-234b-FUGU-TV-PAPER-PLUGIN.md)
- **閲覧用ギャラリー**: [gallery.html](2026-12-19-B-234b-tv-showcase/gallery.html)
- **ブランチ / Worktree**: `feat/b234b-tv-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b234b-tv-showcase`
- **レーンID**: `ses_d930c9b24ffeJDlKciYo8wo2mG`

---

## 1. 概要

- **依頼**: 2026-12-19「実機スクショみたい 各画面とか 実際にリックロールを写したアニメーションも頼む」
- **対象計画書**: [B-234b-TV-VISUAL-SHOWCASE.md](../batches/B-234b-TV-VISUAL-SHOWCASE.md)
- **ブランチ / Worktree**: `feat/b234b-tv-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b234b-tv-showcase`
- **レーンID**: `ses_d930c9b24ffeJDlKciYo8wo2mG`

Fugu TV Wave 2A の実機スクリーンショットと、TV 画面にリックロールを映した実クライアント OpenGL アニメーションを、閲覧用ギャラリー HTML（[gallery.html](2026-12-19-B-234b-tv-showcase/gallery.html)）にまとめた。

### main 統合状況

- 作業枝 HEAD は `bd6ed803`（`main` `eafb3052` 取り込み済み）。検証対象コードコミット `8c063088` からコード差分はなく、`:fugu-companion-fabric:compileClientBotJava` の再確認も BUILD SUCCESSFUL。`git diff --stat main..HEAD` は本バッチ 32 ファイルのみ。
- `merge` リース `lease-afb22d5d42ad` を取得して `check-main-clean` を実行したが、`clean=false dirtyCount=9`（他セッション由来の未追跡/変更ファイル）となったため、並列ルールに従いリースを解放し、統合は未実施（強制マージなし、他セッションのファイルには未接触）。
- 本作業枝・worktree は保持し、`main` がクリーンになった後に統合し、`STATUS.md` / `NEXT-CONTEXT.md` へ追記を行う。本状況は計画書 [B-234b-TV-VISUAL-SHOWCASE.md](../batches/B-234b-TV-VISUAL-SHOWCASE.md) の状態と一致させる。

## 2. 正直なスコープ・前提

- Wave 3（Companion の MP4 動画デコード・実動画再生）は未実装である。本ギャラリーのリックロールは、ショーケース専用の使い捨てクライアントリソースパックの Animated テクスチャで実 TV モデルにリックロールを描画した実機 OpenGL 映像であり、製品の動画再生機能ではない。
- 製品コード・既存リソースパックは未変更。撮影は検証専用ハーネスのみを使用した。
- TV 家具は実プラグイン `TvFurnitureGeometry` と同一の ItemDisplay パーツ構成・実モデル・実テクスチャを RCON で配置した（購入・設置 DB フローは対象外）。
- `/tv` コマンド応答は検証サーバー slot-2 の実プラグインによるものである。
- slot-2 の FuguTv JAR は既存配置ビルド SHA-256 `4b4dc5e29cdb5217a43e8aad7f5ac519a0f0a6920cf7a2673320db8fdfa69841` で、`TvCommand.java` は main と差分 0 を確認した。

## 3. 実機実行条件・結果

- **コマンド**:
  `real-client-test.ps1 -Scenario b234b-tv-showcase -Target %LOCALAPPDATA%\fugu-verify\slot-2 -Owner ses_d930c9b24ffeJDlKciYo8wo2mG -ReservationId res-a7cd5ef7d083 -TimeoutSec 300 -EstimateMinutes 10 -RequireCompanion`
- **環境変数**: `FUGU_TV_SHOWCASE_PACK`、および `FUGU_BOT_FRAMES_DIR` / `FUGU_BOT_FRAMES_FPS=10`
- **環境**: slot-2（Paper 1124 / RCON 25576）、runId `20261219-101541-slot-2-p41156-b234b-tv-showcase`
- **結果**: `pass=true` / `reportPass=true` / `clientExitCode=0` / `fuguErrors=0`（`serverFuguErrorCount=0`・`serverErrorCount=0`）/ `companionGateVerified=true` / `screenshots=6`
- **フレーム収録**: 204 フレーム / errors=0 / 25.45 秒（要求 10fps・実測 平均 8.01fps）
- **静止画**: 1084×720（実クライアント OpenGL）

## 4. ショーケース用パック（ローカル一時生成・リポジトリ非コミット）

- **ソース動画**: `rick-src2.mp4` SHA-256 `df2b9ff709256b33c2182ec6227509cedac1d24ff7701fb566047486f9bec52a`（YouTube 通常動画の一部 0:40 起点 35 秒クリップ）
- **使用区間**: 上記を基準に 7.0〜14.2 秒（72 フレーム @10fps・実時間 7.2 秒）。実装で使った抽出コマンドは `-ss 7 -t 7.2` で fps=10、各 TV 用に 72 フレームを抽出した。
- **テクスチャ**:
  - theater: 4 象限 96×72 ×72 = 96×5184（4 枚）
  - wide: 左右 96×108 ×72 = 96×7776（2 枚）
  - small: 160×104 ×72 = 160×7488（1 枚）
  - すべて最大高 7,776px（8,192px 上限内）
- **mcmeta**: `{"animation":{"frametime":2,"interpolate":false,"width":W,"height":H}}`
- **モデル差替え**: モデルの `#screen` テクスチャ参照をパーツ別に差替え、small_stand は UV を 0..16 に変更した。
- **パック zip**: 7,375,853 B、SHA-256 `1650e225f4b15d20427e69f02f72971d89cc71bbdb2c3038ef277843a9b97207`（ローカル一時生成・リポジトリ非コミット）
- クライアントはローカルパックのみ適用し、サーバー統合パック確認は拒否で閉じた。

## 5. 成果物一覧

配置先: `docs/audits/2026-12-19-B-234b-tv-showcase/`（閲覧用ギャラリー: [gallery.html](2026-12-19-B-234b-tv-showcase/gallery.html)）

### 5.1 静止画 6 枚＋派生拡大 1 枚（静止画 6 枚は実測 1084×720、05b は 560×200）

| ファイル | 内容 | サイズ |
|---|---|---:|
| `01-showroom-rickroll.png` | ショールーム全景（3 サイズ同時再生） | 522,073 B |
| `02-theater-rickroll.png` | 4x3 THEATER 接写 | 299,970 B |
| `03-wide-rickroll.png` | 3x2 WIDE 接写 | 219,267 B |
| `04-small-rickroll.png` | 1x1 SMALL 接写 | 112,118 B |
| `05-inventory-tv-items.png` | Fugu Companion インベントリ画面＋TV アイテム 3 種（ホットバー左 3 枠） | 237,053 B |
| `06-tv-command.png` | `/tv` ヘルプ応答＋HUD/ミニマップ表示 | 512,299 B |
| `05b-inventory-tv-items-zoom.png` | 05 の該当 3 枠（370,475–510,525）を 4 倍 nearest-neighbor 拡大した派生画像 | 3,344 B |

### 5.2 Animated WebP（4 本・960×638・8fps・ループ）

`capture-metrics.json` の実測値を正確に転記する。すべて `RIFF` / `WEBP` / `VP8X` / `ANIM` / `ANMF` 実測確認済み。

| ファイル | 内容 | ANMF | 再生時間 | サイズ | 元フレーム範囲 | コンタクトシート |
|---|---|---:|---:|---:|---|---|
| `anim/01-rickroll-showroom.webp` | ショールーム全景（3 サイズ同時再生） | 25 | 4.000 秒 | 235,722 B | 開始 45 / 32 フレーム | `anim/contact-01-showroom.jpg` |
| `anim/02-rickroll-theater.webp` | 4x3 THEATER 接写 | 29 | 3.625 秒 | 410,730 B | 開始 82 / 29 フレーム | `anim/contact-02-theater.jpg` |
| `anim/03-rickroll-wide.webp` | 3x2 WIDE 接写 | 24 | 3.000 秒 | 250,658 B | 開始 117 / 24 フレーム | `anim/contact-03-wide.jpg` |
| `anim/04-rickroll-small.webp` | 1x1 SMALL 接写 | 24 | 3.000 秒 | 245,262 B | 開始 148 / 24 フレーム | `anim/contact-04-small.jpg` |

- SHA-256:
  - `anim/01-rickroll-showroom.webp`: `0ba0b4dd925bd133ba5330306357f96b4d6f9c9d7280b79f21703a097551705c`
  - `anim/02-rickroll-theater.webp`: `bda7727a3df27681752506da0735f9818e91174751c0f64f7a26a8285710f26d`
  - `anim/03-rickroll-wide.webp`: `786761981a42ca6f77bb70da7df5e6b0b20c477c5223898e8cbcd472c6b8ef0c`
  - `anim/04-rickroll-small.webp`: `ef3f33281871323f003eb9fa9be3b5f26c0774d0a0b2d99442753c4c2cbffc79`
- エンコード条件（`capture-metrics.json`）: `encodeInputFps=8`、`scale=960:-2:flags=lanczos`、960×638。

### 5.3 実行証跡ファイル

- [capture-summary.json](2026-12-19-B-234b-tv-showcase/capture-summary.json)（実機実行サマリ・`pass=true` / `restoreOk=true`）
- [capture-report.json](2026-12-19-B-234b-tv-showcase/capture-report.json)（clientBot レポート）
- [capture-metrics.json](2026-12-19-B-234b-tv-showcase/capture-metrics.json)（WebP 実測値・SHA-256）
- [capture-timeline.json](2026-12-19-B-234b-tv-showcase/capture-timeline.json)（撮影タイムライン）
- [capture-frames-summary.txt](2026-12-19-B-234b-tv-showcase/capture-frames-summary.txt)（`frames=204 errors=0 fps=10`）
- [capture-timing.tsv](2026-12-19-B-234b-tv-showcase/capture-timing.tsv)（フレーム時刻・204 行）
- [showcase-pack-manifest.json](2026-12-19-B-234b-tv-showcase/showcase-pack-manifest.json)（ショーケース用パックのローカル生成仕様・使用動画/フレーム抽出条件・7 テクスチャのサイズ/mcmeta/SHA-256・モデル差替え一覧。リポジトリ非コミットの一時生成物のマニフェスト）
- [slot2-backup-before.tsv](2026-12-19-B-234b-tv-showcase/slot2-backup-before.tsv)（59 行、slot-2 事前バックアップ SHA-256 一覧）
- [slot2-restore-verification.json](2026-12-19-B-234b-tv-showcase/slot2-restore-verification.json)（59 ファイル 13,280,896 B、復元後 SHA 不一致 0、新規 region 3 ファイル削除、real-client-test `restoreOk=true` 等）
- [tests-fugu-companion-fabric.txt](2026-12-19-B-234b-tv-showcase/tests-fugu-companion-fabric.txt)（`:fugu-companion-fabric:test` 469 tests / 468 PASS / 1 existing fail）
- [evidence-manifest.sha256](2026-12-19-B-234b-tv-showcase/evidence-manifest.sha256)（BOM なし UTF-8 で再生成済み・26 ファイル収録）

## 6. 実装（検証専用ハーネス・製品コード非変更）

コード変更は 3 ファイルのみ（他は docs・証跡）:

- `TvShowcaseBotScenario.java`（新規・検証専用シナリオ）
- `FuguClientBotMod.java`（`b234b-tv-showcase` 登録分岐のみ）
- `distribution/scripts/real-client-test.ps1`（`b234b-tv-showcase` 分岐のみ: パックコピー、RCON ショールーム構築 / ItemDisplay 7 体 / 掃除、TV アイテム 3 種付与）

撮影条件:

- HUD 非表示（`Hud.toggle`）でショット 1〜5、ショット 6 のみ HUD 表示。
- テレポート通知は待機中毎 tick クリアするが、`/tv` 待機中はクリアしない。

slot-2 復元:

- 事前バックアップ 59 ファイル（13,280,896 B）を SHA-256 全一致で復元した。根拠: [slot2-backup-before.tsv](2026-12-19-B-234b-tv-showcase/slot2-backup-before.tsv) / [slot2-restore-verification.json](2026-12-19-B-234b-tv-showcase/slot2-restore-verification.json)（復元後 SHA 不一致 0）。
- 新規 region `r.117.117`（region/entities/poi、3 ファイル）を削除したことを確認した。
- `real-client-test.ps1` の properties / ops / config 復元一致を確認した（`capture-summary.json` の `restoreOk=true`）。
- 予約 → リース → 解放済み。
- `capture-report.json` / `capture-summary.json` 内の screenshot path は実行時 worktree パスであり、恒久コピーは `docs/audits/2026-12-19-B-234b-tv-showcase/` 側である。

## 7. テスト・構文確認

- `:fugu-companion-fabric:compileClientBotJava` **BUILD SUCCESSFUL**
- `real-client-test.ps1` は `Parser::ParseFile` エラー 0
- `:fugu-companion-fabric:test --rerun-tasks --no-daemon`: **469 tests / 468 PASS / 1 FAIL / errors 0 / skipped 0**（証跡: [tests-fugu-companion-fabric.txt](2026-12-19-B-234b-tv-showcase/tests-fugu-companion-fabric.txt)）
- 失敗 1 件: `B239FabricContractSourceTest.networkingChannelsAndRegistrationAreWired`（`gui null check must precede offer consumption`）。本ブランチの変更は検証専用 clientBot と `real-client-test.ps1` の 3 ファイルのみで、当該テストが参照する `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/onboarding/OnboardingNetworking.java` およびテストは `main` (`c627cacf`) と差分 0 の既存失敗であり、本バッチ無関係。製品コードを触らない本バッチでは未修正として記録する。

## 8. 独立パトロール・Visual QA

すべて **PASS（P0=0 / P1=0）**。対象コミット `8c063088`。

### 独立パトロール 4 体（Read-Only・新規）

- **パトロール A（Muse Ember 1.1 Max）**: clientBot シナリオ / 登録 / Phase / HUD・チャット順序 / JSON / 製品コード非変更 → **PASS（P0=0/P1=0）**。P2 4 件（終了時書込み失敗時の固着は既存パターン、success 記録タイミング、`/tv` 待機中トースト、検証記録の表現）は記録のみ。
- **パトロール B（Muse Ember 1.1 Max）**: `real-client-test.ps1` 差分・他シナリオ不変・座標/掃除/forceload/region 検算・復元 → **PASS（P0=0/P1=0）**。P2 2 件（バックアップ manifest の証跡添付推奨→対応済み、パック存在チェックの起動前倒しは任意）。
- **パトロール C（Muse Ember 1.1 Max）**: gallery / WebP / PNG / JSON / リンク / ハッシュ実測整合 → **PASS（P0=0/P1=0）**。P2 5 件（manifest BOM→BOM なし再生成で対応、計画書 3 本表記→4 本へ修正対応、1084×720 見出し明確化、非コミット成果物の再実測不可は明記、一時パス記載は検証 slot のみ）。残りは注記。
- **パトロール D（SubQ Savant 1.4 free Max・異種）**: 計画/実績・製品コード非変更・証跡裏付け・ハーネス閉鎖・秘匿の横断照合 → **PASS（P0=0/P1=0）**。P2 5 件（映像著作権物の証跡取扱い、パック 7.4MB のクライアント負荷、slot-2 既存 JAR 依存、計画書 3 本表記→修正、JSON path 注記→追記で対応）。

### 独立 Visual QA

- **手法**: `harness_bus_call_agy` / `gemini-4-neon-high` / Read-Only。実機静止画 6＋派生 1、コンタクトシート 4、WebP 4、gallery / 検証記録を目視監査。
- **結果**: **PASS（P0=0 / P1=0 / P2=3）**
- **P2**: ①03-wide の「リビングボード上」表現の齟齬→「スタンド設置」へ修正、②05 インベントリ画面の Companion 常駐オーバーレイ（TPS/通貨表示；TV アイテム確認の障害なし）、③ショールーム装飾配置バランス（機能・描画品質影響なし）。
- 象限継ぎ目破綻・反転・紫黒欠損・Z-fighting・HUD/腕/チャット残骸（01〜05）なし、アニメーション連続変化と HUD 混入なしを確認した。

### パトロール P2 の受容

- 非ブロッキングとして記録する（コード修正必須なし。ただし manifest BOM・表現・計画書表記・証跡追加は本更新で反映済み）。

## 9. 未検証・非主張

- Wave 3 の MP4 動画デコード・実動画再生（本ギャラリーはショーケース専用 Animated テクスチャによる描画である）。
- TV の購入・設置 DB フロー（TV 家具は RCON 配置であり、一般 JAR の購入・設置フローは対象外）。
- 本番サーバー（`26.2 - コピー`）・`distribution/client-installer/pins.json`・本番プレイヤーデータ（未接触）。
- slot-2 以外のスロット（slot-1 / slot-3）での動作。
- 実クライアントの手触り・最終目視合格はユーザー担当。

既知の P2（非ブロッキング）:

- 05 インベントリ画面の Companion 常駐オーバーレイ残存（TV アイテム確認の障害なし）。
- ショールーム装飾配置バランス（機能・描画品質影響なし）。
- 映像著作権物の証跡取込はローカル閲覧用であり、外部配布時は取扱注意。
- ショーケース用パック 7.4MB の検証専用クライアント負荷。
- slot-2 既存 JAR 依存（FuguTv は既存配置ビルドを使用）。
