# B-234b 補遺: Fugu TV 実機ビジュアル確認ギャラリー（スクショ＋リックロールアニメーション）

- **作成日**: 2026-12-19
- **状態**: 検証完了（独立パトロール 4 体・Visual QA PASS、検証対象コード `8c063088`。`main` は他セッション未コミット 9 件で dirty のため統合保留、作業枝 HEAD `bd6ed803`）
- **親バッチ**: [B-234b-FUGU-TV-PAPER-PLUGIN.md](B-234b-FUGU-TV-PAPER-PLUGIN.md)（`CLOSED PASS`・`main` 統合済み `3f2161c8`）
- **ユーザー依頼**: 2026-12-19「実機スクショみたい 各画面とか 実際にリックロールを写したアニメーションも頼む」
- **ブランチ / Worktree**: `feat/b234b-tv-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b234b-tv-showcase`
- **レーン**: `ses_d930c9b24ffeJDlKciYo8wo2mG`（Modules=`fugu-companion-fabric,distribution,docs`）
- **変更予定ファイル**:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/TvShowcaseBotScenario.java`（新規・検証専用）
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FuguClientBotMod.java`（`b234b-tv-showcase` 登録 1 分岐のみ）
  - `distribution/scripts/real-client-test.ps1`（`b234b-tv-showcase` 専用分岐のみ）
  - `docs/batches/B-234b-TV-VISUAL-SHOWCASE.md`（本書）
  - `docs/audits/2026-12-19-B-234b-tv-showcase/**`（ギャラリー・静止画・Animated WebP・実測 JSON）
  - `docs/audits/2026-12-19-B-234b-tv-showcase.md`（検証記録）
- **非変更**: 製品コード・プラグイン・既存リソースパック（`fugu-tv/**`、`distribution/resourcepack/fugu-tv/**`）、本番 `26.2 - コピー`、`pins.json`、本番プレイヤーデータ、凍結 3 証跡、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md`（作業ブランチでは編集しない）。

---

## 1. 目的と正直なスコープ

ユーザーが実機で目視確認できるよう、Fugu TV Wave 2A の実機スクリーンショットと、TV 画面にリックロールを映した実クライアント OpenGL アニメーションを 1 つのギャラリーにまとめる。

- **実機描画**: Minecraft 26.2 実クライアント（Fabric + Fugu Companion / `-RequireCompanion`）の OpenGL 描画をそのまま撮影する。TV 家具は実プラグインの `TvFurnitureGeometry` と同じ ItemDisplay パーツ構成・実モデル・実テクスチャを使い、RCON で検証スロット内に配置する。
- **Rickroll 映像の扱い（重要）**: Wave 2A 時点では Companion の動画デコード／TV 画面への実動画再生（Wave 3）は未実装である。本ギャラリーのリックロールは、**ショーケース専用の使い捨てクライアントリソースパック**で TV スクリーン面のテクスチャを Animated テクスチャ（実動画から抽出した 7.2 秒・10fps・72 フレーム）に差し替え、実クライアント OpenGL 上で TV モデルに描画したものである。製品の動画再生機能・Wave 3 実装の証明ではないことをギャラリーと検証記録に明記する。
- **購入・設置フロー**: 一般 JAR の購入・設置 DB フローは検証対象外。TV 家具はショーケース用に RCON で ItemDisplay を配置し、見た目（モデル・スケール・配置形状）を実物と同一にする。`/tv` コマンド応答は slot-2 の実プラグイン（`/tv` コマンド実装は main と同一）のチャット表示を撮影する。

## 2. 収録する画面・アニメーション

### 2.1 静止画（実測 1084x720・実クライアント OpenGL）
1. `01-showroom-rickroll.png`: ショールーム全景（`1x1 STAND` / `3x2 STAND` / `4x3 THEATER WALL` の 3 サイズが同時にリックロールを再生）。
2. `02-theater-rickroll.png`: `4x3 THEATER WALL` 単体ショット（壁掛け・大画面のリックロール）。
3. `03-wide-rickroll.png`: `3x2 STAND` 単体ショット（スタンド設置のリックロール）。
4. `04-small-rickroll.png`: `1x1 STAND` 単体ショット（卓上ミニ TV のリックロール）。
5. `05-inventory-tv-items.png`: Fugu Companion インベントリ画面と `Fugu TV 1x1` / `Fugu TV 3x2` / `Fugu TV 4x3` の実モデルアイコン（ホットバー左 3 枠）。`05b-inventory-tv-items-zoom.png` は同 3 枠の 4 倍 nearest 拡大（派生画像）。
6. `06-tv-command.png`: `/tv` コマンドのチャット応答画面（HUD／ミニマップ表示）。

- ショット 1〜5 は HUD 非表示（`Hud.toggle()`）で腕・ミニマップ・チャットを排除し、ショット 6 のみ HUD を表示する。

### 2.2 Animated WebP（実クライアント連続フレームから生成・自動ループ）
1. `01-rickroll-showroom.webp`: ショールーム全景（3 サイズが同時にリックロールを再生し続ける・4.000 秒）。
2. `02-rickroll-theater.webp`: `4x3 THEATER WALL` 接写（3.625 秒）。
3. `03-rickroll-wide.webp`: `3x2 STAND` 接写（3.000 秒）。
4. `04-rickroll-small.webp`: `1x1 STAND` 接写（3.000 秒）。

- エンコードは B-245c ギャラリーと同様に `ffmpeg`（`libwebp_anim`、実測平均 8.01fps に合わせた 8fps 出力・最大幅 960px・ループ・`scale=960:-2:flags=lanczos`・`-q:v 78`）を用い、`RIFF/WEBP/VP8X/ANIM/ANMF` を実測確認する。重複フレームは ANMF 内で時間方向に統合され、各クリップの再生時間は元の実時間と一致する。
- ギャラリー `gallery.html` はダークテーマ・レスポンシブ・相対パス参照・クリックで原寸表示、注記（ショーケース用テクスチャであること）と関連リンクを記載する。

## 3. 実装・撮影手順（検証専用ハーネス）

1. **計画書先行**: 本書を作成・コミットしてから着手する。
2. **実装係への委譲**（`meta/muse-ember-1.1#max`）:
   - `TvShowcaseBotScenario.java`: クライアント側で撮影カメラ移動（プレイヤー位置・向きのクライアント側制御または RCON 指示待ち）、UI 開閉（インベントリ）、`/tv` チャット送信、指定タイミングでの PNG 撮影、`report.json` 出力。`FUGU_BOT_FRAMES_DIR` があれば既存 `FrameCaptureRecorder` が連続フレームを保存する。
   - `FuguClientBotMod.java`: `b234b-tv-showcase` 分岐を 1 つ追加。
   - `real-client-test.ps1`: `b234b-tv-showcase` 専用の arena 構築・TV ItemDisplay 配置・カメラ位置供給・TV アイテム付与・終了時クリーンアップ（`kill @e[tag=...]`、設置ブロックの air 復元、forceload 解除）。専用クライアントリソースパック（環境変数 `FUGU_TV_SHOWCASE_PACK` またはローカル一時パック）を `run-bot/resourcepacks` にコピーし `options.txt` の `resourcePacks` に追加する。他シナリオの既定動作・コマンド・タイムアウトは変更しない。
3. **ショーケース用パック生成（ローカル一時ファイル・リポジトリ非コミット）**:
   - リックロール動画の 7.2 秒区間（ソースクリップ基準 7.0〜14.2 秒、実動画）から 10fps・72 フレームを抽出（最大高 7,776px で 8,192px 上限内）。詳細は `docs/audits/2026-12-19-B-234b-tv-showcase/showcase-pack-manifest.json`。
   - 実 `fugu-tv` モデルをベースに、`4x3` は 4 パーツ（TL/TR/BL/BR）、`3x2` は 2 パーツ（L/R）、`1x1` は全面の Animated テクスチャへ `#screen` 参照を差し替えたパックを生成し、クライアントだけに読み込ませる。既存リソースパック・モデルファイルは変更しない。
4. **実機撮影**:
   - `slot-2` を事前予約・リースし、対象の `server.properties` / `ops.json` / `FuguCore/config.yml` は `real-client-test.ps1` が一時変更・SHA-256 復元する。TV ステージは未使用の遠方領域に構築し、終了後に消去・復元確認する。
   - `FUGU_BOT_FRAMES_DIR`・`FUGU_BOT_FRAMES_FPS=10` を設定して `real-client-test.ps1 -Scenario b234b-tv-showcase -RequireCompanion -Target %LOCALAPPDATA%\fugu-verify\slot-2 -Owner ses_d930c9b24ffeJDlKciYo8wo2mG -ReservationId res-a7cd5ef7d083 -TimeoutSec 300` を実行し、`pass=true` / `reportPass=true` / `serverFuguErrorCount=0` / `companionGateVerified=true` を確認する。
   - 実行前後で `slot-2` の変更対象ファイルハッシュ・ステージ領域の復元を記録する。
5. **成果物生成**: 実クライアント連続フレームから Animated WebP とコンタクトシートを生成し、静止画・WebP・メトリクス JSON・ギャラリーを `docs/audits/2026-12-19-B-234b-tv-showcase/` に配置する。
6. **独立検証**:
   - 単体: `:fugu-companion-fabric:compileClientBotJava` PASS。`:fugu-companion-fabric:test` は 469 件中 468 PASS / 1 件 FAIL（`main` 既存・無関係の `B239FabricContractSourceTest`）として検証記録に明記する。
   - 独立パトロール 4 体（Ember×3＋SubQ×1、Read-Only）: 変更コード・ハーネス・ギャラリー/証跡の整合を確認し `P0=0/P1=0`。
   - Visual QA: 画像入力対応モデルで静止画・アニメーション代表フレームを目視監査（`P0=0/P1=0` 目標、P2 は記録）。
7. **完了処理**: 検証記録を書き、`main` 統合（`merge` リース・`check-main-clean`）後に `STATUS.md` / `NEXT-CONTEXT.md` へギャラリー導線を追記し、レーン終了・worktree 片付けを行う。

## 4. 完了条件

- [x] `b234b-tv-showcase` プランに沿って検証専用ハーネスのみで撮影でき、製品コード・既存リソースパックが未変更である。
- [x] 実機静止画（全景・3 サイズ・インベントリ・`/tv` チャット）と Animated WebP 4 本を収録し、実クライアント実行が `pass=true` / `fuguErrors=0` で完了する。
- [x] WebP が `RIFF/WEBP/VP8X/ANIM` を満たし、TV 3 サイズすべてでリックロールが表示・連続再生されていることを目視確認する。
- [x] 独立パトロール 4 体と Visual QA が合格し、`slot-2` の復元・ステージ消去を確認する。
- [x] ギャラリー HTML のリンク切れ 0
- [ ] `main` 統合後に `STATUS.md` / `NEXT-CONTEXT.md` へ記録する（main dirty のため保留）。
