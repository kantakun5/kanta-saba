# B-234a (Wave 1) 実測検証報告書

- **検証日時**: 2026-12-13 12:36–12:38 JST
- **対象バッチ**: [B-234a-FUGU-TV-CORE-AND-MODELS.md](../batches/B-234a-FUGU-TV-CORE-AND-MODELS.md)（v4 単一規範）
- **ブランチ / Worktree**: `feat/b234a-fugu-tv-core-and-models` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b234a-fugu-tv-core-and-models`
- **分岐元ベースコミット (`main`)**: `e6e25c132decab484823b5766e5e73f75ff33887`
- **独立パトロール記録**: [2026-12-13-B-234a-patrol.md](2026-12-13-B-234a-patrol.md)（最終判定: **`PASS (P0=0, P1=0)`**）

---

## 1. 実行環境・ツール・主要ファイル指紋（SHA-256）

| 項目 | 識別子 / バージョン / SHA-256 |
|---|---|
| JDK | `openjdk version "25.0.4" 2026-07-21 LTS` (`C:\fugu-work\tools\jdk-25`) |
| Gradle | `9.5.1` (`GRADLE_USER_HOME=C:\gradle-home-fugu`, `--no-daemon`) |
| Python | `3.12.10` |
| FFmpeg | `ffmpeg version 9.0.1-essentials_build-www.gyan.dev` (`C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe`) |
| FFprobe | `ffprobe version 9.0.1-essentials_build-www.gyan.dev` (`C:\fugu-work\tools\ffmpeg\bin\ffprobe.exe`) |
| 共有幾何契約 JSON (`tv_furniture_geometry_contract.json`) | `d361d42e6d2e005fd798341e164480f0262c101adaafb459f62faad6592a4a6b`（生成器前後で完全不変） |
| モデル生成器 (`generate_tv_models.py`) | `0cacfe9412ea7fe9c15f2eaacbbed4b3e4b453e20683ed6820fff194950bac2e` |
| 3D プレビュー (`preview-tv-3d.png`, 2060×1180) | `0a71e10bf4bc86326d401f81db8203a67e2204014fee271e76ff6c41f882f623` |
| B-219 隔離検証スクリプト (`build-tv-resourcepack.ps1`) | `6f82baf88fcf3575cc880cd375dd661be9c2e9ef065ac26ead9106336cd59d94` |
| 共有元ビルダー (`build-unified-resourcepack.ps1`・非改変) | `b8e7130b7d0e1ac6486edc965944dae62886b509ef948dbf2b1c465ddeae9537` |
| 制御動画生成スクリプト (`generate-tv-test-fixture.ps1`) | `774f02f839d2cd8d44fd2e611323dbf3a4a4e43864ea627e34afcf376fe88283` |
| 制御動画検証器 (`verify_tv_test_fixture.py`) | `a70f6385a6c6af28ca21f85d9e78e8fc31776f12e5f7c9c9505a33334d842aaf` |

---

## 2. 一気通貫 実測結果（正式手順 1〜5 すべて PASS）

### 手順 1: 3D 家具素材生成＆自己検証 (`python distribution\spikes\tv-models\generate_tv_models.py`)
- **判定**: **PASS（0 エラー）**
- **出力**: 12 モデル / 12 アイテム定義 / 64×64 非ネオンテクスチャ 4 種 / 3D ソフトウェアプレビュー `preview-tv-3d.png` (`2060×1180`)
- **確認項目**:
  - 独立共有幾何契約 JSON の前後 SHA-256 完全一致（`d361d42e6d2e...`、生成器による非上書き）。
  - `pack.mcmeta`（`min_format=88, max_format=88`）・全 JSON 非 BOM UTF-8・全座標 `[-16, 32]`・回転角許可集合・UV `[0, 16]`・参照切れ 0。
  - `WIDE_3X2 STAND` 6 マス占有 / 3 マス床支持、`WALL` 全 6 モデルの壁貫通 0（`normal >= -0.5`）・`wall_plate[4.5,5.5]`→`chassis[5.5,8.5]`→`standby_screen[8.5,9.1]`→`bezel[8.5,9.5]` 非重複 4 層・同一モデル内全要素ペア 3D 体積重複 0・`hitbox` 内収容・書き出し済み JSON 実座標からの独立継ぎ目内側フェイス省略。

### 手順 2: 純 Java コア＆生成モデル双方向適合試験 (`:fugu-tv-core:test --rerun-tasks --no-daemon`)
- **コマンド**: `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-tv-core:compileJava :fugu-tv-core:compileTestJava :fugu-tv-core:test --rerun-tasks --no-daemon`
- **判定**: **BUILD SUCCESSFUL — 96 / 96 PASS（failures=0, errors=0, skipped=0）**
- **テスト内訳**（JUnit XML 実測）:

| テストクラス | tests | fail | err | skip |
|---|---:|---:|---:|---:|
| `DanmakuTest` | 10 | 0 | 0 | 0 |
| `TvFurnitureGeometryContractTest`（契約 JSON＋設置モデル 9 件実座標逆変換照合） | 2 | 0 | 0 | 0 |
| `TvFurnitureGeometryTest` | 7 | 0 | 0 | 0 |
| `TvFurnitureSpecTest` | 4 | 0 | 0 | 0 |
| `TvMediaUrlParserTest` | 8 | 0 | 0 | 0 |
| `TvProtocolCodecTest` | 17 | 0 | 0 | 0 |
| `TvStrictJsonTest` | 7 | 0 | 0 | 0 |
| `TvPurchaseReconcilerTest` | 8 | 0 | 0 | 0 |
| `TvRuntimeTest` | 3 | 0 | 0 | 0 |
| `TvUrlSafetyTest` | 13 | 0 | 0 | 0 |
| `TvSyncClockTest` | 17 | 0 | 0 | 0 |
| **合計** | **96** | **0** | **0** | **0** |

- **境界確認**: 外部ランタイム依存 0、実ネットワーク接続テスト 0、`src/main` にループバック許可 API / テスト切替なし（`LoopbackFixtureUrlSupport` は `src/test` 完全隔離）。

### 手順 3: B-219 使い捨て 2 ツリー隔離統合検証 (`distribution\scripts\build-tv-resourcepack.ps1`)
- **判定**: **PASS（`allPass=true`, `originalUnchanged=true`, `errors=[]`）**
- **レポート**: `%LOCALAPPDATA%\Temp\fugu-tv-verify\wt-b234a-fugu-tv-core-and-models-b9162d5b\b219-isolation-report.json`（`2026-12-13T03:37:15Z`、git 非追跡一時領域）
- **3 ケース実測**:
  1. **TV 単体 (`FuguTv3D.zip`)**: `entryCount=29`, `pass=true`, TV 参照 `models=12 / items=12 / textures=4` 全整合, `sha256=bc2fbecc281335c5459e264d01a9dcb8c85a69ba1ad5f99c7b826939f2f8ada1`
  2. **ツリー A（旧 3 パックのみ回帰 `tree-legacy-3packs`）**: `sourcePacks=["fugu-gacha","fugu-lounge","fugu-potions"]`, 無改変元ビルダーコピー SHA-256 完全一致（`b8e7130b...`）, `entryCount=473`, 必須 5 件・大小文字非区別重複 0・`/` 区切り・非 BOM・全カスタム名前空間参照整合 PASS, `zipSha256=12aa527e4595e0f33bd265fe2a840ea7f6172d2e88da1e0203bf80da4b7ff59e`, `manifestSha256=615a7b3199527648c098699dd47fc54f040886ecf32620d17a2c853209e497f8`
  3. **ツリー B（同一 3 パック＋`fugu-tv` 隔離統合 `tree-with-tv`）**: `sourcePacks=["fugu-gacha","fugu-lounge","fugu-potions","fugu-tv"]`, 無改変元ビルダーコピー SHA-256 完全一致, `entryCount=501`, 必須 5 件・全カスタム名前空間参照整合・TV `12/12/4` 全参照整合 PASS, `zipSha256=9674d97b980edc467c516cb96589545ade6a8716a212269b29bf99dec8a8403a`, `manifestSha256=892b053e1bc79550ea7ae0b363afc013247efac77ed3c0a4d461da8bdd8c0d98`
- **元ツリー不変証明**: 実行前後で共有元ビルダーおよび 4 パック全ファイル（`fugu-gacha`: 136 / `fugu-lounge`: 323 / `fugu-potions`: 17 / `fugu-tv`: 29）の SHA-256 完全一致を確認。

### 手順 4: オフライン制御動画生成＆共通原点 PTS・全 240 枚可視照合 (`distribution\scripts\generate-tv-test-fixture.ps1`)
- **判定**: **PASS（`pass=true`, `errors=[]`）**
- **証跡**: `%LOCALAPPDATA%\Temp\fugu-tv-verify\wt-b234a-fugu-tv-core-and-models-b9162d5b\fixture\fugu-tv-sync-test-10s.metadata.json` ＆ コンタクトシート PNG（git 非追跡一時領域）
- **MP4 SHA-256**: `afc4dc6a3450aaacaca8a4c78d799c59bff89fb61ddd8b4580495a80caa9df3b`（`920 KiB`, 240 frames, 10.00 s）
- **主要実測値（事前固定許容差・緩和なし）**:
  - **映像共通原点デコード**: `ffprobe` 240f / `showinfo` 240f / 生 RGB24 240f（`ffprobePtsMismatchCount=0`）
  - **音声共通原点デコード**: `ashowinfo` 469 blocks / `firstBlockPtsTime=0.0` / `sumNbSamples=480,000 == pcmSampleFrames=480,000`（`aevalsrc` サンプル時刻厳密合成）
  - **AAC トリム根拠**: 先頭パケット PTS `-0.021333` (`skip_samples=1024`)・最終パケット `discard_padding=256`、デコーダ適用済みのため二重補正なし（`sampleCountDeltaVs10s=0`）
  - **映像 10 点灯**: `runs=10`, `starts=[0,24,48,72,96,120,144,168,192,216]`, 各 3 フレーム, `onsetErrMs=0.0` 全 10 発
  - **音声 10 発＆無音 9 区間**: `count=10`（初回 `0.0ms` 含む）, 持続 `121.0ms`（許容 `120±25ms`）, 周期 `999.999–1000.000ms`（許容 `1000±5ms`）, 無音 9 区間 `879.0ms`（許容 `850..910ms`）
  - **A/V 差・ジッタ**: 最大 `|avDiffMs| = 0.00033ms`（許容 `<=60ms`）, `avJitterMs = 0.00067ms`（許容 `<=10ms`）
  - **全 240 枚可視グリフ照合**: `240 frames × 25 chars = 6,000 cells`, **`mismatches=0`**, **`minNccExpected=0.9931`**（閾値 `>=0.85` かつ最適文字一致）

### 手順 5: 境界遵守確認 (`git status --short`)
- 変更・追加は許可パスのみ（`settings.gradle.kts` 1 行追記、`fugu-tv-core/**`、`distribution/spikes/tv-models/**`、`distribution/resourcepack/fugu-tv/**`、`distribution/scripts/{build-tv-resourcepack,generate-tv-test-fixture}.ps1`、`docs/batches/B-234*.md`、`docs/audits/2026-12-13-B-234a-*.md`）。
- 共有 `build-unified-resourcepack.ps1`・既存 3 パック・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・他モジュール・本番サーバー・`pins.json` は完全非接触。リポジトリ内への生成 ZIP / MP4 混入 0 件。

---

## 3. 目視確認・未検証範囲の明示分離

1. **画像実目視確認（ユーザー担当）**:
   - 本セッションの指揮官・独立パトロールはいずれも画像入力による実目視を行っていない（[preview-tv-3d.png](../../distribution/spikes/tv-models/preview-tv-3d.png) の生成・サイズ・JSON 幾何＆3D 非重複検証、および制御動画全 240 枚の機械 NCC グリフ照合のみ実施）。3D デザインの最終目視確認はユーザー側で実施する。
2. **ゲーム内実機未検証範囲（Wave 2〜4 対象・本 Wave スコープ外）**:
   - Paper `fugu-tv` による設置・マルチブロック保護・回収・SQLite・`B-238` 本購入接続・`/tv` コマンド（→ `B-234b`）
   - Fabric Companion での `ItemDisplay` 実機描画・Z-fighting 実測・`DynamicTexture`・OpenAL 空間音声再生・`V` キー統合・Jukebox ダッキング（→ `B-234c`）
   - Fire TV 風ホーム UI・個人アカウント連携（公式認可/規約再確認）・公開履歴運用・2 クライアント同時視聴実測（→ `B-234d`）
   - 外部サイトへの実ネットワーク接続・補助バイナリ配布・本番配備（いずれも未承認・未実施）
