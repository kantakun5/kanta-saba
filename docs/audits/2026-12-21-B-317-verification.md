# B-317 βテスト専用ワンクリッククライアントインストーラ 検証記録

- **作成日**: 2026-12-21
- **状態**: **CLOSED PASS（Stage 1〜2 完了・`main` 統合 `eda1ec64`・統合後結合 59/59 PASS・独立パトロール 4 体全員 PASS）**
- **計画書**: [../batches/B-317-BETA-CLIENT-ONECLICK-INSTALLER.md](../batches/B-317-BETA-CLIENT-ONECLICK-INSTALLER.md)
- **作業ブランチ / worktree**: `feat/b317-beta-client-installer` / `wt-b317-beta-client-installer`
- **基準コミット**: `main` `7a8ad6eb`（`B-237` CLOSED PASS 後）

---

## 1. 実装ファイル（すべて新規・本番領域非接触）

- **ランタイム（Lane A）**:
  - `distribution/beta-client-installer/FuguBetaInstallerCore.ps1`（純粋 7-bit ASCII / PS 5.1+ / 副作用なし関数定義のみ）
  - `distribution/beta-client-installer/Install-FuguBetaClient.ps1`（純粋 7-bit ASCII / PS 5.1+）
  - `distribution/beta-client-installer/Install-Beta.bat`（UTF-8 BOM なし / CRLF / `chcp 65001` / `-ForceClose` 不渡し）
  - `distribution/beta-client-installer/Clean-BetaMods.bat`（UTF-8 BOM なし / CRLF / `chcp 65001` / `-CleanOnly -SkipDesktopShortcut -SkipLauncherOpen` / `-ForceClose` 不渡し）
  - `distribution/beta-client-installer/messages.ja.json`（UTF-8 BOM なし）
- **ビルド（Lane B）**:
  - `distribution/scripts/build-beta-client-installer.ps1`（純粋 7-bit ASCII / PS 5.1+）
- **文書・自動テスト（Lane C）**:
  - `distribution/beta-client-installer/はじめにお読みください.txt`（UTF-8 BOM なし / CRLF）
  - `distribution/beta-client-installer/README-ja.txt`（UTF-8 BOM なし / CRLF）
  - `distribution/beta-client-installer/LICENSES.txt`（UTF-8 BOM なし / CRLF）
  - `distribution/scripts/test-b317-beta-client-installer.mjs`（Node.js テスト 59 ケース、外部依存ゼロ）

---

## 2. テスト・検証結果（最終コード状態）

証跡ディレクトリ: `docs/audits/2026-12-21-B-317-evidence/`

| 検証項目 | 結果 | 証跡 |
|---|---|---|
| `node distribution/scripts/test-b317-beta-client-installer.mjs`（最終 Run 1） | **59/59 PASS** | `test-v3-run1.log` |
| `node distribution/scripts/test-b317-beta-client-installer.mjs`（最終 Run 2） | **59/59 PASS（2 回連続 PASS）** | `test-v3-run2.log` |
| `build-beta-client-installer.ps1 -SkipBuild -SkipDownload` オフライン実ビルド | **PASS**（`modJars=12` / `memoryGb=6` / `zipSha256=d926b6d0...`） | `offline-build.log` |
| Stage 2 クロスチェック（`export-beta-client-mods.ps1` vs `FuguBetaInstaller.zip` 展開） | **PASS（`mismatches=0` / 12 JAR＋2 config 一致 / ZIP 58,244,811 bytes）** | `stage2-xcheck.log` |
| 既存回帰 `distribution/scripts/test-b243d2-voxy-and-beta.ps1` | **92/92 PASS** | 指揮官実行ログ |
| PowerShell 5.1 Parser 構文チェック＆7-bit ASCII 検証（PS1 全 3 本） | **PASS（エラー 0 / 非 ASCII 0）** | `test-v3-run1.log` Case 1 |

---

## 3. 独立パトロール 4 体（異種混成・Read-Only・新規セッション）

| 担当 | モデル | 1 回目 | 修正内容 | 最終判定 |
|---|---|---|---|---|
| **A / A2**（Core） | `opencode-go/muse-ember-1.1#max` | FAIL（P1×1: NBT 空 IntArray/LongArray 往復破損） | `Read-NbtValue` case 11/12 を `return ,$items` 化、`Write-NbtValue` 空配列 0 要素保証、`Find-PendingBetaInstallState` フォルダ/名前検証追加、`Build-BetaJavaArgs` `[long]::TryParse`＋オーバーフロー除去、`Get-JavaMajorVersion` 追加 | **PASS（P0=0 / P1=0 / P2=1 / P3=2）** |
| **B / B2**（Runtime/BAT） | `opencode-go/muse-ember-1.1#max` | FAIL（P1×1: PS 5.1 `$ErrorActionPreference='Stop'` 下の `java -version`/`curl` stderr 例外化、P2×1: `fabricInstaller` fail-open） | 全ネイティブ呼出（`chcp`/`java -version`/`curl.exe`/`fabric-installer`）を `Continue`＋`finally` 復元で局所化、`fabricInstaller` 64hex SHA-256 必須 Fail-Closed 化、`Sync-BetaConfigs` 失敗時ロールバック実装 | **PASS（P0=0 / P1=0 / P2=0 / P3=3）** |
| **C / C2 / C3 / C4**（Build） | `opencode-go/muse-ember-1.1#max` | FAIL（P1×1: `-CleanOutputDir` ジャンクション論理/実パス非対称＋子孫未検査、P2×3）→ C2 で `-SkipDownload` compat オフライン伝播 P1×1 | `Test-BuildIsCleanAllowedTarget` AND 条件＋祖先/全子孫再解析点拒否、`--offline` 伝播、`Test-BuildLaunchSpecValid` による失効 spec スキップ＆`writeClientBotLaunchSpec --offline` 生成・再検証、pin 再照合、`FuguCompanion` `modId` 照合 | **PASS（P0=0 / P1=0 / P2=0 / P3=1）** |
| **D / D2**（文書・テスト・横断） | `opencode-go/subq-savant-1.4-free#max` | PASS（P0=0 / P1=0） | 回帰テスト 6 件追加（A/B/C/D 全対応）、最終コードでの `test-v3-run1/run2` 59/59 2 連続再実行で証跡鮮度も解消 | **PASS（P0=0 / P1=0 / P2=1 / P3=6）** |

---

## 4. 保護境界の遵守確認

- `distribution/client-installer/` 全ファイル（`pins.json` 含む）: 変更なし（ビルド前後 4 時点の SHA-256 完全一致を自動検証済み）。
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`、実ベータ `C:\Users\12100f\Desktop\26.2 beta`、検証 `slot-1` `C:\Users\12100f\Desktop\26.2`、`distribution/packwiz/`、`distribution/patchnotes-site/`、`distribution/artifacts.lock.json`、`secrets/`、`ai-worker/`、人 OP 名 5 名: 完全非接触。
- 生成物・テスト一時ディレクトリはすべて `%LOCALAPPDATA%\Temp\opencode\` 配下で完結し、`finally` で掃除済み。

---

## 5. 未検証事項・次段階

- **実 `.minecraft` / 実 Minecraft Launcher での最終手触り確認**: 自動テストは合成 `.minecraft`＋`FUGU_BETA_INSTALLER_TEST_MODE=1` で実施。実機ランチャーでの `Install-Beta.bat` ダブルクリック、初回 Java 25 / Fabric Loader 0.19.3 自動導入、`Fugu Beta` プロファイル起動（`-Xmx6G`）、`mc.knt5.com` 接続確認はユーザー担当。
- **Stage 3（実ベータ配布用 ZIP 出力・友達への案内）**: ユーザー指定のタイミングで `distribution\scripts\build-beta-client-installer.ps1 -OutputDir "C:\Users\12100f\Desktop\26.2 beta\client-installer-beta" -CleanOutputDir`（または任意の配布先）を実行して `FuguBetaInstaller.zip` を配置する。2026-12-21 実施完了（`C:\Users\12100f\Desktop\26.2 beta\client-installer-beta\FuguBetaInstaller.zip`、`58,245,294` bytes、`sha256=41b01aa3...`、`B-304`＋`B-237` 最新 Companion 込み）であり、詳細は [2026-12-21-B-317-stage3-verification.md](2026-12-21-B-317-stage3-verification.md) に記録した。
- **Stage 4（本番 `pins.json` / `knt5.com` 反映）**: 本番明記 OK まで完全待機。
