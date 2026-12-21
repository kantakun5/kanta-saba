# B-317 βテスト専用ワンクリッククライアントインストーラ（FuguBetaInstaller.zip）

- **状態**: `CLOSED PASS`（2026-12-21・`main` 統合 `eda1ec64`・作業ブランチ `feat/b317-beta-client-installer` `342ec377`）
- **ブランチ / worktree**: `feat/b317-beta-client-installer` / `wt-b317-beta-client-installer`
- **レーン登録**: `ses_d7440dce5ffezgR7753Igm09mv` / modules=`distribution,docs` / Batch=`B-317`
- **基準コミット**: `main` `7a8ad6eb`（`B-237` CLOSED PASS 後）
- **関連正本**: `docs/ops/ENVIRONMENTS-AND-RELEASE-FLOW.md` / `distribution/scripts/export-beta-client-mods.ps1` / `distribution/manifests/b243d-client-mods.json` / `distribution/manifests/b243d2-vss-client.json`

---

## 1. ユーザー確定仕様（2026-12-21）

| 項目 | 確定仕様 | 理由 |
|---|---|---|
| 配布形態 | **β専用ワンクリックインストーラ ZIP 1本**（`FuguBetaInstaller.zip`） | 友達が `Install-Beta.bat` をダブルクリックするだけで全12 Mod＋設定＋プロファイルまで導入できる（Voxy はゲーム内 Sodium 設定の Voxy タブで ON/OFF 可） |
| プロファイル分離 | **専用プロファイル `Fugu Beta` 固定**（`profileId="fugu-beta"`, `instanceFolder="fugu-beta-client"`） | バニラ環境・本番 `Fugu`（`fugu-client`）・既存の個人 Fabric 環境を一切変更・汚染しない |
| 自動メモリ設定 | **一律 6GB（`-Xmx6G`）**（`Fugu Beta` プロファイルの `javaArgs` へ自動設定、`-MemoryGb` で任意指定可・既定 `6`） | Voxy 遠景 LOD＋Fugu 統合 3D リソースパック併用時の 2GB 既定 OOM・GC カクつき防止 |
| βサーバー自動登録 | **`Fugu Beta`（`mc.knt5.com`、`acceptTextures=1`）＋ `Fugu Beta LAN`（`192.168.11.10`、`acceptTextures=1`）** | `mc.knt5.com` は Cloudflare DNS で `atoms-buy.tun.ply.gg`（`69.9.190.16:17473`）へ SRV 転送済みのため DNS 変更不要で即接続可能 |
| 起動中プロセスの扱い | **確認してから終了**（起動中一覧と未保存注意を表示し `y` / `yes` / `はい` 明示時のみ終了、既定・空・`n`・非対話はファイル無変更で中止、BAT から `-ForceClose` 不渡し） | `B-277` 確定の安全仕様を踏襲 |
| 追加 MOD / 設定の保持 | 既定で友達の追加 MOD を保持し、**βパック管理対象の `modId` 集合（12 本）のみ**旧版を `mods\_removed\<stamp>\` へ退避。`config\voxy-config.json` は初回のみ配置（友達の ON/OFF 調整を保持、`-OverwriteConfig` 時のみ退避上書き）、`config\fabric_loader_dependencies.json` は必須依存のため差分時バックアップして常に最新同期 | 更新のたびに友達の好みや追加 MOD を壊さず、互換必須ファイルだけ確実に揃える |
| 本番更新誘導の遮断 | `config\fugu-companion\install.properties` は初回作成時 `updateCheck=false`（既存があれば `updateCheck` 値を保持）、`Install-FuguBetaClient.ps1` は本番 `knt5.com/client/latest.json` を確認しない | βテスト中に本番 1.0.5 インストーラへ誤誘導される事故を防ぐ |

---

## 2. 保護境界（絶対厳守）

- **`distribution/client-installer/` ディレクトリ全体（`pins.json` 含む）は完全読取専用**（1 バイトも変更・新規ファイル配置しない。ビルド前後に全ファイル SHA-256 不変を自動検証）。
- **本番サーバー** `C:\Users\12100f\Desktop\26.2 - コピー`、**実ベータ** `C:\Users\12100f\Desktop\26.2 beta`（Stage 3 ユーザー合図まで未接触）、**検証 `slot-1`** `C:\Users\12100f\Desktop\26.2`、`distribution/packwiz/`、`distribution/patchnotes-site/`、`distribution/artifacts.lock.json`、`secrets/`、`ai-worker/`、人 OP 名 5 名は完全非接触。
- ビルド・テスト出力はすべて **`%LOCALAPPDATA%\Temp\opencode\`** 配下に隔離する（リポジトリ内に生成 ZIP や payload を残さない）。
- 実 `.minecraft` / 実 `%APPDATA%` / 実プロセス停止には一切触れず、自動テストは 100% 合成フィクスチャ＋`FUGU_BETA_INSTALLER_TEST_MODE=1` で検証する（実機ランチャー手触り確認はユーザー担当）。
- 作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない。

---

## 3. インターフェース固定契約（3 レーン共通正本）

### 3.1 配布 ZIP 内ファイル構成（`FuguBetaInstaller.zip`）

ZIP 直下（または展開フォルダ直下）に以下を配置する:
1. `Install-Beta.bat`（UTF-8 BOM なし / CRLF / `chcp 65001` / `-ForceClose` 不渡し）
2. `Clean-BetaMods.bat`（UTF-8 BOM なし / CRLF / `-CleanOnly -SkipDesktopShortcut -SkipLauncherOpen` / `-ForceClose` 不渡し）
3. `Install-FuguBetaClient.ps1`（純粋 7-bit ASCII / PS 5.1+）
4. `FuguBetaInstallerCore.ps1`（純粋 7-bit ASCII / PS 5.1+ / 副作用なし関数定義のみ）
5. `messages.ja.json`（UTF-8 BOM なし）
6. `beta-installer-manifest.json`（UTF-8 BOM なし / ビルド時生成）
7. `はじめにお読みください.txt`（UTF-8 BOM なし / CRLF）
8. `README-ja.txt`（UTF-8 BOM なし / CRLF）
9. `LICENSES.txt`（UTF-8 BOM なし / CRLF）
10. `payload/fabric-installer-1.1.2.jar`
11. `payload/mods/*.jar`（通常 12 本: `FuguCompanion-*.jar`, `fabric-api-0.156.0+26.2.jar`, B-243d-1 の 7 本, `voxy-0.2.19-beta.jar`, `voxy-server-side-fabric-0.24.0.jar`, `fugu-voxy-sodium094-compat-1.0.0.jar`。`-ExcludeVoxy` 時は 9 本）
12. `payload/config/fabric_loader_dependencies.json` および（`-ExcludeVoxy` でない場合）`payload/config/voxy-config.json`

### 3.2 `beta-installer-manifest.json` スキーマ（schemaVersion=1）

```json
{
  "schemaVersion": 1,
  "batch": "B-317",
  "packChannel": "beta",
  "packName": "Fugu Beta",
  "packVersion": "0.1.0-beta.20261221",
  "builtAt": "2026-12-21T00:00:00Z",
  "sourceCommit": "<git-sha>",
  "profileName": "Fugu Beta",
  "profileId": "fugu-beta",
  "instanceFolder": "fugu-beta-client",
  "minecraft": "26.2",
  "fabricLoader": "0.19.3",
  "fabricVersionId": "fabric-loader-0.19.3-26.2",
  "javaMinimum": 25,
  "memoryGb": 6,
  "includeVoxy": true,
  "fabricInstaller": {
    "version": "1.1.2",
    "filename": "fabric-installer-1.1.2.jar",
    "payloadRelPath": "payload/fabric-installer-1.1.2.jar",
    "sha256": "<64hex>",
    "size": 0
  },
  "mods": [
    {
      "id": "fugu-companion",
      "modId": "fugu-companion",
      "filename": "FuguCompanion-0.1.6-S9.jar",
      "payloadRelPath": "payload/mods/FuguCompanion-0.1.6-S9.jar",
      "version": "0.1.6-S9",
      "sha256": "<64hex>",
      "sha512": "<128hex>",
      "size": 0,
      "source": "fugu-built"
    }
  ],
  "configs": [
    {
      "filename": "fabric_loader_dependencies.json",
      "payloadRelPath": "payload/config/fabric_loader_dependencies.json",
      "destRelPath": "config/fabric_loader_dependencies.json",
      "syncPolicy": "always",
      "sha256": "<64hex>",
      "size": 0
    },
    {
      "filename": "voxy-config.json",
      "payloadRelPath": "payload/config/voxy-config.json",
      "destRelPath": "config/voxy-config.json",
      "syncPolicy": "if_missing",
      "sha256": "<64hex>",
      "size": 0
    }
  ],
  "servers": [
    { "name": "Fugu Beta", "ip": "mc.knt5.com", "acceptTextures": 1 },
    { "name": "Fugu Beta LAN", "ip": "192.168.11.10", "acceptTextures": 1 }
  ],
  "templateFiles": [
    { "path": "Install-Beta.bat", "sha256": "<64hex>", "size": 0 }
  ]
}
```

### 3.3 `Install-FuguBetaClient.ps1` CLI パラメータ契約

- `[string]$MinecraftDir = ""`（未指定時は `%APPDATA%\.minecraft`）
- `[int]$MemoryGb = 0`（`0` のときは manifest の `memoryGb`＝`6` を採用。指定時は `2..32` の範囲検証、範囲外は非 0 終了）
- `[switch]$SkipLauncherOpen`
- `[switch]$SkipDesktopShortcut`
- `[switch]$CleanOnly`（`Fugu Beta` 専用環境のみ対象、`-ForceNewInstance` と併用不可、対象ゼロ時はプロセス確認なしで exit 0）
- `[switch]$WipeExtras`（対象 `mods` の全 JAR を `_removed` へ退避）
- `[switch]$OverwriteConfig`（`syncPolicy="if_missing"` の `voxy-config.json` も差分時バックアップのうえ上書き）
- `[switch]$ForceNewInstance`（未使用の `fugu-beta-client-N` / `fugu-beta-N` / `Fugu Beta N` を採番）
- `[switch]$ForceClose`（確認プロンプト省略、BAT からは絶対に渡さない）

### 3.4 テスト専用シーム環境変数（`FUGU_BETA_INSTALLER_TEST_MODE=1` のときのみ有効）

- `FUGU_BETA_INSTALLER_TEST_MODE=1`: 実 Java 実行・JRE ダウンロード・実 `Stop-Process`・実ランチャー起動・実ショートカット作成・実 `%LOCALAPPDATA%\FuguBetaClient\logs` を抑止（ログは `$env:FUGU_BETA_INSTALLER_TEST_LOG_DIR` または省略可）。
- `FUGU_BETA_INSTALLER_TEST_PROCESSES`: カンマ区切り模擬プロセス名（例: `javaw,Minecraft`）。確認プロンプト回答は標準入力から読む。
- `FUGU_BETA_INSTALLER_TEST_FAIL_COPY`: 指定した JAR ファイル名（例: `sodium-fabric-0.9.4+mc26.2.jar`）の配置時に意図的例外を発生させ、ロールバックを検証する。

### 3.5 `FuguBetaInstallerCore.ps1` 公開関数（テストからも直接呼び出し可能）

- `Read-Utf8Json`, `Write-Utf8NoBom`, `Write-Utf8NoBomAtomic`, `Write-BytesAtomic`, `Get-Sha256`, `Get-IsoNow`
- `Get-SemverParts`, `Compare-Semver`, `Get-FabricLoaderVersion`, `Test-FabricLoaderAtLeast`, `Test-FabricVersionId`, `Find-FabricVersionId`
- `Test-SamePath`, `Get-LauncherProfileEntries`, `Resolve-ProfileGameDir`, `Test-IsBetaProfile`
- `Get-BetaInstallState`, `Set-BetaInstallState`, `Find-PendingBetaInstallState`, `Get-UniqueBetaInstance`, `Resolve-BetaInstallTarget`（**他 Fabric プロファイル再利用なし・専用 `Fugu Beta` 固定**）
- `Build-BetaJavaArgs`（`-ExistingArgs`, `-MemoryGb`: 既存カスタム JVM 引数を保持しつつ旧 `-Xmx*` を置換して先頭へ `-Xmx<N>G` を付与。既存 `-Xms*` が `-Xmx<N>G` を超える場合は `-Xms` を除去して JVM 起動不能を防止。新規時は `-Xmx<N>G -XX:+UnlockExperimentalVMOptions -XX:+UseG1GC -XX:G1NewSizePercent=20 -XX:G1ReservePercent=20 -XX:MaxGCPauseMillis=50 -XX:G1HeapRegionSize=32M`）
- `Update-LauncherProfiles`（読込・ルート型検証・`.fugu-bak-<stamp>` 控え・原子的置換）
- `Get-UniqueRemovedDir`, `Get-RemovedDestinationPath`, `Get-JarModId`, `Get-ModJars`, `Move-JarsToRemoved`
- `Read-ServersDat`, `Write-ServersDat`, `Merge-ServerLists`（既存サーバー保持・IP 正規化重複回避・破損時バックアップ）
- `Read-InstallProperties`, `Write-InstallProperties`（初回 `updateCheck=false`、既存 `updateCheck` 値保持、原子的書換）
- `Test-ConfirmYes`（`y`, `yes`, `はい` の前後空白・大小無視のみ `$true`、それ以外・空・`$null` は `$false`）

### 3.6 `build-beta-client-installer.ps1` CLI 契約

- `[string]$OutputDir = ""`（既定: `%LOCALAPPDATA%\Temp\opencode\fugu-beta-installer`）
- `[string]$PackVersion = ""`（既定: `0.1.0-beta.<yyyyMMdd>`）
- `[int]$MemoryGb = 6`（`2..32` 検証）
- `[switch]$SkipBuild`（既存のビルド済み `FuguCompanion-*.jar` を再利用）
- `[switch]$SkipDownload`（ネットワーク取得禁止・ローカルキャッシュ/Gradle キャッシュのみ使用）
- `[switch]$ExcludeVoxy`（任意、既定は Voxy 込み 12 JAR）
- `[switch]$CleanOutputDir`（許可された一時出力先または `<BetaRoot>\client-installer-beta` のみ事前空化許可）
- 出力物: `<OutputDir>\FuguBetaInstaller.zip`、`<OutputDir>\FuguBetaInstaller.zip.sha256`、`<OutputDir>\beta-installer-build-summary.json`
- 安全拒否ガード: ドライブ直下、リポジトリ全体、メインリポジトリ、`distribution\client-installer`、本番 `Desktop\26.2 - コピー`、`slot-1`（`Desktop\26.2`）、`fugu-verify`、`Desktop\26.2 beta` 直下、`BuildRoot` を実パス（`Resolve-FuguRealPath`）含め `REFUSAL` 拒否。
- 実行前後に `distribution/client-installer/` 全ファイルの SHA-256 を検証し、1 バイトでも変化があれば失敗する。

---

## 4. 実装レーン分割（ファイル完全非重複）

| レーン | 担当モデル | 所有ファイル |
|---|---|---|
| **Lane A（ランタイム）** | `opencode-go/muse-ember-1.1#max` | `distribution/beta-client-installer/FuguBetaInstallerCore.ps1`<br>`distribution/beta-client-installer/Install-FuguBetaClient.ps1`<br>`distribution/beta-client-installer/Install-Beta.bat`<br>`distribution/beta-client-installer/Clean-BetaMods.bat`<br>`distribution/beta-client-installer/messages.ja.json` |
| **Lane B（ビルド）** | `opencode-go/muse-ember-1.1#max` | `distribution/scripts/build-beta-client-installer.ps1` |
| **Lane C（文書・テスト）** | `opencode-go/muse-ember-1.1#max` | `distribution/beta-client-installer/はじめにお読みください.txt`<br>`distribution/beta-client-installer/README-ja.txt`<br>`distribution/beta-client-installer/LICENSES.txt`<br>`distribution/scripts/test-b317-beta-client-installer.mjs` |

---

## 5. 完了基準

- [x] 3 レーン実装完了、全 `.ps1` の PowerShell Parser 構文チェック＆7-bit ASCII 検証 PASS
- [x] `node distribution/scripts/test-b317-beta-client-installer.mjs` **2 回連続 PASS**（最終 `59/59` × 2 回、`test-v3-run1.log` / `test-v3-run2.log`）
- [x] 既存回帰テスト `distribution/scripts/test-b243d2-voxy-and-beta.ps1` PASS（`92/92`）
- [x] Stage 2 実ビルド（`-SkipBuild -SkipDownload` オフライン実ビルド含む）＆展開→合成 `.minecraft` ランタイム導入完走＆`export-beta-client-mods.ps1` 12 JAR＋2 config とのクロスチェック一致確認（`mismatches=0`）
- [x] `distribution/client-installer/` 全ファイル・本番・実 `Desktop\26.2 beta`・`slot-1` の完全非接触確認
- [x] 独立パトロール 4 体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）全員 **PASS（`P0=0 / P1=0`）**
- [x] 検証記録 `docs/audits/2026-12-21-B-317-verification.md` 作成 → `main` 統合 → `CLOSED PASS` 化
- [x] 未検証事項（実 `.minecraft` / 公式ランチャーでの友達 PC 相当の最終目視・手触り確認、Stage 3 実ベータ配布先配置）を明記

---

## 6. Stage 3 実ベータ配布先配置（2026-12-21 追記）

- **配置先**: `C:\Users\12100f\Desktop\26.2 beta\client-installer-beta\FuguBetaInstaller.zip`
- **ZIP**: `58,245,294` bytes、`sha256=41b01aa3b2f979e1c54250e0482db3a60a800352d6ade18ce43828d9a760797d`
- **基準**: `sourceCommit=e07efa9777cbd3ace71f3257f13e8afbff2f56a3`（最新 `main` から `:fugu-companion-fabric:jar` フルビルド）
- **確認結果**: `client-mods-beta` との全 14 ファイルクロスチェック `realMismatches=0`、`BOT_HITS=0 / JIJ_BOT_HITS=0`、配置済み実 ZIP 展開からの合成 E2E **PASS**、`node distribution/scripts/test-b317-beta-client-installer.mjs` **59/59 2 回連続 PASS**、実ベータ既存 597 件不変（追加は `client-installer-beta/` の 3 ファイルのみ計 600 件）。
- **検証記録**: [2026-12-21-B-317-stage3-verification.md](../audits/2026-12-21-B-317-stage3-verification.md)
