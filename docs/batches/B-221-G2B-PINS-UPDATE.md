# B-221 G2B 配布ピン更新計画（pins / installer-manifest / version / releases / packwiz）

## 1. 状態

**CLOSED**（2026-12-18 G2B 更新・検証完了。5 種更新・指揮官検証・`test-b221c` 15/15・`test-stage-epoch-rollback` 36/36 PASS、独立パトロール R1 全 4 体 `PASS / P0=0 / P1=0`。残存は非ブロッキング P2 観察のみ。ブランチ `feat/b221-g2b-pins` にコミット済み。`main` に他セッションの未コミット 3 ファイルがあり `check-main-clean=false` のため `main` 統合・レーン完了はクリーン化後に実施。詳細は §8）。

- 親計画（凍結原本・読取専用）: [B-221-IMPL-INFRA-FOUNDATION.md](B-221-IMPL-INFRA-FOUNDATION.md) §5.1 の **G2B 配布ピン更新（独立）**（`pins.json`, `installer-manifest.json`, `version.json`, `releases.json`, `distribution/packwiz/**` の 5 種のみ、公開なし）
- 親設計（凍結原本・読取専用）: [../ops/INFRASTRUCTURE-MASTER-PLAN.md](../ops/INFRASTRUCTURE-MASTER-PLAN.md) §5.1 Gate 2B・§9
- 前提: [B-221-W2-INFRA-WAVE2.md](B-221-W2-INFRA-WAVE2.md) 完了（G2A 技術線 PASS）／[2026-12-13-B-221-w2-verification.md](../audits/2026-12-13-B-221-w2-verification.md)
- **承認**: 2026-12-18 の本会話でユーザーが「承認必要なやつやろう」と G2B 更新を明示許可。**G2C（外部公開）・G4（本番配備）は本計画に含めない**（項目別の別承認）。

## 2. ゴール / 非ゴール

### ゴール

1. 現行 `main`（`fb1f0cdf` 基準）の Companion `0.1.6-S9` を、隔離生成したインストーラ候補で以下の 5 種へ反映する（公開なし）。
   - `distribution/client-installer/pins.json`
   - `distribution/client-installer/installer-manifest.json`
   - `distribution/client-installer/version.json`
   - `distribution/client-installer/releases.json`
   - `distribution/packwiz/**`（追跡対象の `index.toml` / `pack.toml` / `mods/*.pw.toml`）
2. 生成物の整合（バージョン・Companion SHA-256・fabricApi SHA-256・packwiz ハッシュ連鎖・release ZIP の SHA-256/size）を、隔離生成物と独立に照合する。
3. 変更を検証証跡・独立パトロール付きで記録し、コミット・`main` 統合まで完了する。

### 非ゴール（触らない）

- `distribution/patchnotes-site/**`（`client/latest.json`・`downloads/**`）、DNS/Cloudflare/実トンネル公開（**G2C/G4・別承認**）。
- `distribution/client-installer/payload/**`（無視対象の JAR 実体）や `.mrpack`/ZIP 実体のリポジトリ追跡。
- 本番 `Desktop\26.2 - コピー`、`slot-1`、`pins.json` 以外の実環境、OS タスク登録、FW、外部通知。
- 凍結原本 2 本（`B-221-IMPL-INFRA-FOUNDATION.md` / `docs/ops/INFRASTRUCTURE-MASTER-PLAN.md`）の編集。
- ビルドスクリプト・ゲームコード・Java・その他既存ファイルの変更（必要な場合は停止して指揮官へ報告）。

## 3. ロックした判断

| # | 判断 | 根拠 |
|---|---|---|
| L1 | `installerVersion` は **`1.0.6`**（現行 1.0.5 の次パッチ。G2A 隔離候補と同じ版） | `build-client-installer.ps1` の次版パッチ規則・G2A 検証事前例 |
| L2 | Companion ファイル名は **`FuguCompanion-0.1.6-S9.jar`**、ハッシュは現行 `main` の `:fugu-companion-fabric:jar` を新規隔離ビルドした実物の SHA-256 | `fugu-companion-fabric/build.gradle.kts` の `version = "0.1.6-S9"`、`B-092-PROD-DEPLOY.md` 手順 5 |
| L3 | `packVersion` と `pack.toml` の version は **`0.1.6-S9`** に揃え、`0.1.0-S9` の版ズレ（親設計 V-04）を解消する | 親設計 V-04・`packVersion` を参照するビルド出力（manifest / pack.toml / `.mrpack` 名）の整合 |
| L4 | リリース注記は既存 1.0.5 と同じ標準文 **「起動中の Minecraft / ランチャーを強制終了してから更新」** を使う | 既存 `releases.json` の標準注記・ユーザー向け新仕様の追加ではない |
| L5 | 公式候補は 1 回の隔離ビルド出力を正とし、その実測値（ZIP SHA-256/size、Companion JAR SHA-256、UTC 時刻）をそのまま各文書へ反映する。同一版の再生成・既存版異物は `VERSION_ARTIFACT_MISMATCH` / `BASELINE_MANIFEST_MISSING` で拒否する | 親設計 §5.1 3 ゲート分離・同版異物拒否 |
| L6 | 生成は `-OutputBaseDir <isolated>`＋`-SkipDownload -SkipSiteCopy`、Companion JAR は `FUGU_BUILD_ROOT` 隔離先へ新規ビルドして使用。リポジトリの 4 ツリーは読取専用、`patchnotes-site` へ書込みゼロ | G2A 隔離ルール・W2 証跡 |
| L7 | コミット・`main` 統合は本会話の G2B 許可範囲。G2C/G4 は含めない | ユーザー明示許可・正本のゲート分離 |
| L8 | 公式候補 ZIP/mrpack/JAR は非公開のローカル staging（`<LocalAppData>\fugu-release-staging\B-221-G2B\1.0.6`）へ SHA-256 一覧付きで退避し、G2C 公開時に同一成果物を使えるようにする | R1 P2（Temp 依存の解消）・公開は G2C 別承認 |

## 4. 変更対象（許可ファイル）

- `distribution/client-installer/pins.json`
- `distribution/client-installer/installer-manifest.json`
- `distribution/client-installer/version.json`
- `distribution/client-installer/releases.json`
- `distribution/packwiz/index.toml` / `distribution/packwiz/pack.toml` / `distribution/packwiz/mods/fugu-companion.pw.toml`（`mods/fabric-api.pw.toml` は生成結果が同一なら差分なし）
- 新規ドキュメント: 本計画書、`docs/audits/2026-12-18-B-221-g2b-verification.md`、`docs/audits/2026-12-18-B-221-g2b-patrol.md`

## 5. 手順

1. 実装を `meta/muse-ember-1.1#max` へ委譲する（指揮官は実装しない）。
2. 隔離先で現行 `main` の `:fugu-companion-fabric:jar` をビルドし、`build-client-installer.ps1 -OutputBaseDir <iso> -SkipBuild -SkipDownload -SkipSiteCopy -InstallerVersion 1.0.6 -Notes <標準注記>` を実行する。隔離先で生成された `pins.json` / `installer-manifest.json` / `version.json` / `releases.json` / `packwiz/*.toml` を検証してから、許可されたリポジトリ内 5 種へ反映する。
3. 指揮官側で生成物・差分・ハッシュ・非対象ツリー無変更を独立検証し、`node distribution/scripts/test-b221c-installer.mjs` と `node distribution/scripts/test-stage-epoch-rollback.mjs`、PowerShell/JSON 整合チェックを実行する。
4. 独立パトロール 4 体（Muse Ember 1.1 ×3 ＋ SubQ Savant 1.4 ×1、新規 Read-Only）で `P0=0 / P1=0` 収束を確認する。
5. 検証・パトロール記録を作成し、本計画を `CLOSED` 化。コミットして `main` へ統合し、レーン完了・リース解放後に報告する。

## 6. 完了条件

- [x] 5 種の更新が隔離生成物と整合し、以下を独立検証済み（packwiz は Git canonical LF でハッシュ連鎖成立）:
  - `pins.json`: `packVersion=0.1.6-S9`、`companion.filename=FuguCompanion-0.1.6-S9.jar`
  - `installer-manifest.json`: `installerVersion=1.0.6`、`packVersion=0.1.6-S9`、`companion.filename/sha256` が実ビルド JAR と一致、`fabricApi.sha256` が pins と一致
  - `version.json`: `installerVersion=1.0.6`
  - `releases.json`: 先頭に 1.0.6 エントリ（実測 ZIP SHA-256 `afe1ab67…fa9d`・sizeBytes `19,782,841`・downloadName）があり、過去 1.0.5〜1.0.0 の既存エントリは不変
  - `distribution/packwiz/**`: `fugu-companion.pw.toml` の filename/sha256、`index.toml` の参照ハッシュ、`pack.toml` の version/index ハッシュが実物（LF）と一致
- [x] `test-b221c-installer.mjs` 全 15 PASS、`test-stage-epoch-rollback.mjs` 全 36 PASS
- [x] 独立パトロール 4 体 `PASS / P0=0 / P1=0`（R1）
- [x] `distribution/patchnotes-site/**`・`payload/**`・本番・`slot-1`・凍結原本 2 本・公開先・DNS/トンネル・OS タスクへ接触／変更なし
- [x] 証跡 2 本作成、計画 `CLOSED`、ブランチ `feat/b221-g2b-pins` へコミット済み
- [ ] `main` 統合・レーン完了・リース解放（他作業の `main` 未コミット 3 ファイル解消待ち。`check-main-clean=false`）

## 7. リスクと対策

| リスク | 対策 |
|---|---|
| 同一版 ZIP の時刻差によるハッシュ揺れ | 1 回の公式隔離生成の実測値を採用し、releases/manifest/version の時刻とハッシュを同一生成物で照合。再生成しない |
| 旧 Companion ファイル名/版の残存 | pins 更新後に隔離生成し、manifest・packwiz・mrpack 名・各ハッシュの全連鎖を機械照合 |
| 誤って公開先を更新 | `-OutputBaseDir` 隔離＋`-SkipSiteCopy`。`distribution/patchnotes-site` の差分ゼロを `git status`/ハッシュで確認 |
| 他レーンの分布変更と衝突 | 専用ブランチ `feat/b221-g2b-pins` で作業。`distribution`/`docs` 共有の B-242j とは対象ファイル非重複、変更ファイル限定を維持 |
| ディスク不足 | 隔離生成物は必要メタデータのみ残し、一時成果物は終了時に整理。実 `Temp\fugu-build` の既存物は削除しない |

## 8. 完了記録（2026-12-18 CLOSED）

- **更新結果**: `installerVersion=1.0.6`、`packVersion=0.1.6-S9`、Companion `FuguCompanion-0.1.6-S9.jar` SHA-256 `d36fd49baa7d5007ffc0005b024a392666ad113cdfcac484afae8a4272ca913f`（16,809,104 bytes）、ZIP `FuguClientInstaller-1.0.6.zip` SHA-256 `afe1ab673f7a1392d55fdc619a0afbe4e183d4925cd21b3397f6af544a2ffa9d`（19,782,841 bytes）、`.mrpack` `Fugu-0.1.6-S9.mrpack` SHA-256 `9dff55e99ff83eec4e94ab918fd03984dab2fac8f5bd103f8069e659e416ad7c`。
- **更新ファイル**: `pins.json` / `installer-manifest.json` / `version.json` / `releases.json` / `distribution/packwiz/{index.toml,pack.toml,mods/fugu-companion.pw.toml}`（`mods/fabric-api.pw.toml` は内容差分ゼロ）。packwiz は canonical LF 基準で連鎖再計算。既存 1.0.5〜1.0.0 リリース履歴は不変。
- **成果物保全**: 候補 ZIP / mrpack / Companion JAR を非公開の `<LocalAppData>\fugu-release-staging\B-221-G2B\1.0.6` へ `SHA256SUMS.txt` 付きで退避（G2C 公開時に同一 ZIP を使用）。
- **検証**: [2026-12-18-B-221-g2b-verification.md](../audits/2026-12-18-B-221-g2b-verification.md)。`test-b221c-installer.mjs` 15/15 PASS、`test-stage-epoch-rollback.mjs` 36/36 PASS（他セッション Java 終了後に再実行）。同版異物拒否を独立パトロールが実測。
- **独立パトロール**: [2026-12-18-B-221-g2b-patrol.md](../audits/2026-12-18-B-221-g2b-patrol.md)（Ember×3＋SubQ×1 の R1 全 4 体 `PASS / P0=0 / P1=0`）。
- **残存非ブロッキング P2**: packwiz の `core.autocrlf=true` 既有の checkout CRLF 問題（`.gitattributes`/スクリプト LF 化は将来課題）、JSON の ZIP/worktree CRLF と Git LF blob 差、公開先 `latest.json` は G2C まで 1.0.5 のまま、`fabric-api.pw.toml` の status 表示のみ M（差分ゼロ）。詳細は検証証跡 §4。
- **境界**: `distribution/patchnotes-site/**`・payload・本番・`slot-1`・OS タスク・FW・トンネル/DNS・クラウド・凍結原本は未変更/非接触。G2C 外部公開・G4 本番は項目別承認待ち。
- **コミット・統合**: 専用ブランチ `feat/b221-g2b-pins` にコミット済み（本計画を含む G2B コミット）。`main` 統合・レーン完了・リース解放は、他セッション由来の未コミット 3 ファイルで `check-main-clean=false` のため保留（クリーン化後に実施）。
