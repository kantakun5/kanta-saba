# B-277 Fugu Companion インストーラー改善 設計メモ（確定版）

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 状態: **ユーザー仕様確認済み・計画書作成済み**（最終監査官の確認待ち）
- 基準: `main` `3d626bfc`（2026-12-19 B-276 統合後）
- 作業ブランチ: `feat/b277-companion-installer`（worktree `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b277-companion-installer`）
- 計画書: [B-277-COMPANION-INSTALLER-IMPROVEMENT.md](../batches/B-277-COMPANION-INSTALLER-IMPROVEMENT.md)
- 保護（非ゴール）: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、本番 Gateway/playit、本番 DB、`secrets/`、人 OP 名。`pins.json` 等の配布物は**この会話のユーザー明示 OK（2026-12-19「公開サイト反映まで」「1.0.7で公開（推奨）」）の範囲**でのみ公開ゲートで更新する。

---

## 0. ユーザー確定仕様（2026-12-19・質問ツール回答）

| 論点 | 確定内容 |
|---|---|
| 改善範囲 | **配布・更新整合まで**（P1 全 7 件＋主要 P2/P3＋日本語 UX＋ビルド整合＋Java 側挙動と矛盾しない更新比較） |
| 起動中の扱い | **確認してから終了**。検出一覧と「未保存ワールドが消える可能性」を表示し、`y` 明示時のみ終了。既定は中止（何も変更せず終了） |
| Clean-Mods / 通常導入の追加 MOD | **追加 MOD を残す**。Fugu Companion / Fabric API の旧 jar だけを `fabric.mod.json` の mod id で判定して退避。全削除は明示 `-WipeExtras` 時のみ |
| 成果物と配布 | **公開サイト反映まで**。`pins.json` / `installer-manifest.json` / `version.json` / `releases.json` / `.mrpack` / ZIP / `patchnotes-site` の `client/latest.json` と `downloads/` を更新する |
| 公開版 | **1.0.7**（1.0.6 の次パッチ）。リリース注記案:「確認してから更新・追加MOD保持・バックアップ/ロールバック対応」 |

---

## 1. 現行コード確認（インストーラーの全体像）

### 1.1 プレイヤー向けファイル（`distribution/client-installer/`）

| ファイル | 役割 | 現行の問題点（要約） |
|---|---|---|
| `Install.bat` | `Install-FuguClient.ps1` を `-ExecutionPolicy Bypass` で起動 | BAT 側の見出し・失敗メッセージが英語のみ。日本語メッセージと混在 |
| `Clean-Mods.bat` | `Install-FuguClient.ps1 -CleanOnly -SkipDesktopShortcut -SkipLauncherOpen` を起動 | 案内文と実選択ロジックに不整合（PL175） |
| `Install-FuguClient.ps1` | 882 行の本体。Java 探索、Fabric 導入、mods 退避・コピー、`servers.dat` 書換、ランチャープロファイル登録、更新確認、ショートカット | 監査指摘 P1 7 件＋P2/P3 多数 |
| `FuguInstallerCore.ps1`（新規） | 副作用なしの純関数・テスト可能ヘルパー（semver、プロファイル解決、NBT マージ、退避先採番、プロファイル JSON 原子的更新等） | 新規。`Install-FuguClient.ps1` から dot-source。ZIP 同梱・ビルド必須ファイル |
| `messages.ja.json` | 日本語メッセージ辞書 | 一部の失敗・確認・ログ案内が未定義 |
| `README-ja.txt` / `README.txt` / `はじめにお読みください.txt` | 手順・注意書き | 強制終了・追加 MOD の説明が現行仕様のまま。改善後の挙動と要同期 |
| `pins.json` / `installer-manifest.json` / `version.json` / `releases.json` / `out/` / `payload/` | 配布ピン・生成物 | Stage 1 では非接触。**Stage 3（公開ゲート）でのみ**更新 |

### 1.2 配布ビルド（`distribution/scripts/build-client-installer.ps1`）

- `-OutputBaseDir` 隔離生成、`-PinsPath`、`-SkipBuild`、`-SkipDownload`、`-SkipSiteCopy`、`-NoBump` を持つ。
- ZIP・packwiz・`.mrpack`・`installer-manifest.json`・`version.json`・`releases.json`・`patchnotes-site` を生成する。
- 既存テスト: `distribution/scripts/test-b221c-installer.mjs`（隔離生成・同版拒否・型別ハッシュ等 15 テスト）。
- 現行 `-SkipSiteCopy` は既定経路でもリポジトリの `releases.json` を書き換えるため、試作版が次回公開の履歴へ混入する（PL192）。
- 現行公開は直接コピー順（版付き ZIP → 固定名 → mrpack → `latest.json`）で途中失敗時のロールバックがない（PL194）。

### 1.3 起動時の現行フロー（`Install-FuguClient.ps1`）

1. メッセージ読込（`messages.ja.json`）
2. マニフェスト・同梱物の SHA-256 検証（`pins.json` → `installer-manifest.json` 優先）
3. 更新確認（`knt5.com/client/latest.json` を取得し、新しければブラウザを開く）
4. **`Assert-MinecraftNotRunning`（確認なしで `Stop-Process -Force`）**（L683）
5. 既存 Fabric / Fugu プロファイル探索（L694-722）
6. Fabric Loader 導入（未導入時のみ）
7. mods 退避・コピー（L760-781）
8. `install.properties` 書込（L783-791、常に `updateCheck=true`）
9. 専用プロファイル時のみ `servers.dat` 書込・ランチャープロファイル登録（L793-828）
10. デスクトップショートカット・ランチャー起動・完了表示

---

## 2. 不具合一覧と確定する修正契約

> 出典: じならし再検証 2026-12-19（`docs/audits/2026-12-19-jinarashi-recheck/00-総括.md`、`batches/P1-P-04.md`、`batches/P23-P-12.md`）。現行 `main` まで `distribution/client-installer` に差分なしを確認。

### 2.1 P1（7 件・すべて UNFIXED）

| ID | 現行の成立経路 | B-277 の修正契約 |
|---|---|---|
| PL175 | `Find-ExistingFabricInstall` が Fugu プロファイルより先に別の 26.2 Fabric プロファイルを返し、`CleanOnly` では `KeepExtraMods` が立たず追加 MOD まで退避 | `CleanOnly` は **Fugu 所有プロファイル／専用フォルダのみ**を対象にする。他 Fabric プロファイルは採用しない。追加 MOD は常に保持（明示 `-WipeExtras` 時のみ全退避）。`Clean-Mods.bat` 案内文も同期 |
| PL177 | プロセス強制終了がターゲット決定より前（L683）にあり、掃除対象ゼロでもゲーム・ランチャーを終了する | ターゲット決定・対象有無判定をプロセス確認より先に実施。`CleanOnly` で対象なしならプロセスに触れず exit 0。起動中は一覧と注意を表示し、**`y` / `yes` / `はい`（前後空白・大小無視）の明示時のみ終了**。既定（空 Enter / `n` / その他 / 非対話 / EOF）は中止し、ファイルを一切変更せず非 0 終了。強制終了は新規 `-ForceClose` 明示時のみ可（BAT は渡さない） |
| PL178 | 専用環境を新規作成する際、`Clear-ConflictingDefaultMods` が標準 `.minecraft/mods` の Fabric API / Companion を退避 | 新規専用環境作成時は標準 `.minecraft/mods` を**一切変更しない**（検出時は警告のみ）。明示 `-CleanDefaultMods` 指定時のみ退避（レガシーオプションとして維持） |
| PL179 | 同名の旧 Companion / Fabric API は内容未確認のまま保持され `Copy-Item -Force` で上書き。2 ファイル目コピー失敗時のロールバックなし | 既存同名ファイルは SHA-256 比較し、異なる場合のみ `_removed/<stamp>-backup/` へ退避。新ファイルは一時ステージにコピーして SHA-256 検証後、配置。配置後に再検証し、失敗時は退避ファイルを元の位置へ復元（ロールバック）。ロック等で退避不能なら上書き前に非 0 中止 |
| PL181 | 初回にプロファイル登録が失敗すると、再実行時に残った Fabric バージョンを「既存 Fabric」とみなし `.minecraft` 側へ導入して専用プロファイル作成を再試行しない | 専用インスタンスに `.fugu-install-state.json` を書き、`status: profile_pending` / `complete` を記録。`profile_pending` を検出したら既存 Fabric 探索より優先して同じ専用 `GameDir`・プロファイルで再開し、プロファイル登録を再試行する。途中失敗後にターゲットが `.minecraft` へ変わらない |
| PL176 | `Get-ModJars` は再帰列挙なのに退避先は秒単位スタンプ＋ファイル名のみで、`Move-Item -Force` により同名別階層ファイルが上書きされ得る | 退避先 `_removed/<stamp>/` 内に元の相対パスを保持。バッチディレクトリが既存なら `-1`, `-2` … の一意名。宛先が既存なら更に連番。`Move-Item -Force` を使わず既存ファイルを上書きしない |
| PL183 | `ForceNewInstance` は既存探索を飛ばすだけで固定名 `fugu-client` を再利用し、`servers.dat` を全体置換する | `ForceNewInstance` は未使用の専用フォルダ・プロファイル ID・表示名を決定的に採番（`fugu-client-2` / `fugu-2` / `Fugu 2` …）。既存専用フォルダへ書く場合は `servers.dat` を読み込み、既存エントリを保持したまま未登録のピン留めサーバーだけ追加。書換前に `servers.dat.fugu-bak-<stamp>` を作成。解析不能時は原本を退避して警告し新規作成 |

### 2.2 P2 / P3（今回対応）

| ID | 優先 | 修正契約 |
|---|---|---|
| PL180 | P2 | プロファイルの明示 `gameDir` が存在しない場合、`.minecraft` と同一視せず**その候補を不採用**にする。明示 `gameDir` の無いプロファイルのみ `.minecraft` を gameDir とする。不採用候補へは書かない |
| PL182 | P2 | 退避（`Move-JarsToRemoved`）の失敗件数を呼出側へ返し、1 件でも失敗したら更新を完了扱いにせず非 0 終了。失敗理由と「Minecraft を完全終了して再実行」を表示。成功表示・`exit 0` に進まない |
| PL184 | P2 | `CleanOnly` は `install.properties` を書き換えない。通常導入時は既存 `install.properties` の `updateCheck` 値を保持（無い場合のみ `true`）。書込は一時ファイル経由の原子的置換 |
| PL185 | P2 | 追加 MOD 保持時、退避対象は `fabric.mod.json` の `id` が `fugu-companion` / `fabric-api` の jar のみ。ファイル名先頭一致は廃止。id が読めない jar は追加 MOD として保持 |
| PL186 | P2 | `Update-LauncherProfiles` は先に JSON 読込・構文検証してから控えを作成。読込失敗時は控えを変更せず `false` を返す。控えは既存 `.fugu-bak` を上書きせず一意な世代ファイル（`.fugu-bak-<stamp>`）を作成。本体は一時ファイル書込後に原子的置換 |
| PL187 | P2 | `fabric-loader-<ver>-<mc>` から Loader 版を抽出し、`pins.fabricLoader`（現行 0.19.3）以上を意味比較。満たさないプロファイルは再利用せず、固定 Loader の導入・専用プロファイル経路へフォールバック。Companion の `fabric.mod.json` 依存（`fabricloader >=0.19.3`）と整合 |
| PL188 | P2 | Fugu プロファイルも `lastVersionId` が対象 MC 版（`fabric-loader-*-<mc>`）であることを必須化。旧 MC 版の Fugu プロファイルは再利用せず、`profileId` が既存旧版と衝突する場合は `fugu-<mc>` 等の未使用 ID・名前で現行用を作る（既存旧プロファイルは上書きしない） |
| PL191 | P2 | ビルド必須テンプレートを明示リスト化（`Install.bat`, `Clean-Mods.bat`, `Install-FuguClient.ps1`, `FuguInstallerCore.ps1`, `messages.ja.json`, `LICENSES.txt`, `README.txt`, `README-ja.txt`, `はじめにお読みください.txt`）。1 つでも欠落ならパッケージング前に非 0 失敗。完成 ZIP 内にも必須エントリ（テンプレート・生成文書・`payload/fabric-installer.jar`・`payload/mods/<api>`・`payload/mods/<comp>`）が全存在することを検証 |
| PL192 | P2 | 非隔離 `-SkipSiteCopy` は**候補ビルドモード**とし、リポジトリの `installer-manifest.json` / `version.json` / `releases.json` / `packwiz/**` / `patchnotes-site/**` を一切変更しない。候補物とプレビュー（`latest.json` 等）は `out/candidate-<releaseVer>/` に生成。履歴・公開文書の更新は公開モード（非隔離かつ `-SkipSiteCopy` なし）のみ |
| PL193 | P2 (PARTIAL) | `.mrpack` の `versionId` とファイル名を installerVersion に紐付け、`Fugu-<releaseVer>.mrpack` / `versionId = <releaseVer>` とする。同一 releaseVer の異内容再生成は既存の同版拒否で防止 |
| PL194 | P2 | 公開モードは全生成物を一時ステージで作成・検証後、`installer-manifest.json` / `version.json` / `releases.json` / `packwiz/**` / `patchnotes-site/downloads/*` / `client/latest.json` をバックアップ付きトランザクションで反映（`latest.json` は最後、一時ファイル＋置換）。途中失敗時は全変更をロールバックし非 0 終了。成功後に読み戻しで版・SHA-256・サイズ・必須ファイルを再検証 |
| PL195 | P2 | `.mrpack` の `overrides/config/fugu-companion/install.properties` に `installerVersion=$releaseVer`・`channelUrl`・`pageUrl`・`updateCheck=true` を同梱。新規環境で「未導入 / クライアントが古い」誤表示を防ぐ |
| PL196 | P3 | PowerShell の semver 解析・パッチ上げを `-` と `+` の両方で切る（Java `ClientChannel.parseSemver` と同一規則）。`1.2.3+45` は `1.2.3` として比較、パッチ上げは `1.2.4` |

### 2.3 監査外の改善（コード確認で判明）

| 項目 | 修正契約 |
|---|---|
| Java 最小版 | `Find-JavaExe` の採用下限を `pins.javaMinimum`（26.2 は 25）に統一。`Install-BootstrapJre` の取得 URL も `$javaMin` を使用し、失敗時は `jreFailed` を表示して非 0 終了（黙って `needJava` に進まない） |
| ログ保存 | 実行ごとに `%LOCALAPPDATA%\FuguClient\logs\` へ `install-<stamp>.log` / `clean-<stamp>.log` を保存（トランスクリプト失敗時は続行）。失敗時はログパスを画面に表示 |
| BAT・日本語表示 | `Install.bat` / `Clean-Mods.bat` に `chcp 65001 >nul` と日本語の見出し・失敗案内を追加。`messages.ja.json` に確認・中止・ログ・バックアップ・ロールバックのキーを追加 |
| 更新確認 | `Show-ChannelUpdate` のタイムアウトを明示（接続 2.5 秒・読取 4 秒程度）し、失敗時はログ記録のみで導入継続。semver 比較は上記 PL196 修正後 |
| 失敗の黙殺 | ランチャー起動・ショートカット作成・更新確認の空 catch は警告またはログを残す（致命的でないものは導入継続） |

---

## 3. テスト設計

### 3.1 ランタイムテスト（新規 `distribution/scripts/test-b277-installer-runtime.mjs`）

- **安全原則**: 実 `.minecraft` / 実 `%APPDATA%` / デスクトップ / 実プロセスを触らない。合成 `MinecraftDir` と一時 `LOCALAPPDATA` を使用し、`FUGU_INSTALLER_TEST_MODE=1` のときだけ `Get-MinecraftBusyProcesses` がテスト用 JSON を読み、`Stop-Process` を実行しないテストシームを持つ（本番では環境変数未設定＝通常動作）。
- 純関数テスト（`FuguInstallerCore.ps1` を dot-source）:
  - semver `1.2.3+45` / `1.2.3-rc1` の比較・パッチ上げ、Loader 版 `>=` 比較
  - プロファイル候補選択（CleanOnly は Fugu のみ、旧 MC Fugu 不採用、明示 gameDir 欠落は不採用、途中状態 marker の再開、ForceNewInstance の一意採番）
  - 退避先の相対パス保持・一意ディレクトリ・上書き禁止
  - プロファイル JSON 更新（不正 JSON で控え不変、正常時の控え作成と原子的更新）
  - `servers.dat` マージ（既存エントリ保持＋ピン留め追加、バックアップ作成）
  - `install.properties` の `updateCheck` 保持 / CleanOnly 不変更
- スクリプト実走テスト（合成 `.minecraft`、Fabric バージョン JSON を事前配置して Java 実行を回避）:
  - 新規専用導入: 専用フォルダ作成、mods コピー、SHA 一致、`servers.dat`、プロファイル登録、`status: complete`、標準 `.minecraft/mods` 不変更
  - 既存 Fabric 再利用: 追加 MOD 保持、旧 Fugu jar のみ退避（mod id 判定）、ファイル名先頭一致の別 MOD は保持
  - 同名旧 jar のバックアップと新 jar 配置、配置後 SHA 検証
  - プロファイル登録失敗→再実行: 同じ専用フォルダでプロファイル作成が再試行され `.minecraft` へ書かない
  - `ForceNewInstance`: `fugu-client-2` / `fugu-2` が作られ既存を変更しない
  - CleanOnly: 対象なしならプロセス確認なしで exit 0／他 Fabric プロファイルを選ばない／追加 MOD 保持
  - 起動中プロセス: 確認プロンプト `n`・空 Enter で中止しファイル不変更、`y` で続行（テストモードの模擬停止）
  - `-CleanOnly` が `install.properties` を書き換えない
  - ログファイルが一時 `LOCALAPPDATA\FuguClient\logs` に生成される
  - 既定で追加 MOD が保持され、`-WipeExtras` 時のみ全 jar が退避される

### 3.2 ビルドテスト（既存 `test-b221c-installer.mjs` 更新＋新規 `test-b277-installer-build.mjs`）

- `test-b221c-installer.mjs`: 新規必須ファイル（`FuguInstallerCore.ps1`・`はじめにお読みください.txt`）を合成フィクスチャへ追加、`.mrpack` 名を `Fugu-<releaseVer>.mrpack` に更新。既存 15 テストの意図（隔離・同版拒否・型別ハッシュ・4 ツリー不変）は維持。
- `test-b277-installer-build.mjs`:
  - 必須テンプレート欠落（例: `Clean-Mods.bat` 削除）でビルドが非 0 失敗し ZIP を作らない
  - 完成 ZIP に必須テンプレート・生成文書・`payload/*` が揃う
  - `.mrpack` に `overrides/config/fugu-companion/install.properties`（1.0.6 等）が入り、名前・`versionId` が releaseVer と一致
  - 非隔離 `-SkipSiteCopy`（合成リポジトリ）で `manifest/version/releases/packwiz/patchnotes-site` が不変、`out/candidate-<ver>/` に候補とプレビューが出る
  - 非隔離公開モード（合成リポジトリ）で `manifest/version/releases/packwiz/latest.json/downloads` が検証済みで更新され、履歴に試作版が混入しない
  - 公開途中失敗（対象パスをディレクトリ化等で注入）でロールバックされ、既存の manifest/version/releases/patchnotes-site が元に戻る
  - semver helper の `+` 対応（`Bump-PatchVersion` 相当）

### 3.3 検証ゲート

- 単体・自動テスト: `node distribution/scripts/test-b277-installer-runtime.mjs`、`node distribution/scripts/test-b277-installer-build.mjs`、`node distribution/scripts/test-b221c-installer.mjs`、`node distribution/scripts/test-stage-epoch-rollback.mjs`（回帰）
- パトロール 4 体（`ember-patrol`×3＋`opencode-go/subq-savant-1.4-free#max`×1、新規・Read-Only）を対象分割で並列実行し、`P0=0 / P1=0` まで修正・再確認。
- 公開ゲート（Stage 3）: `main` クリーン＋B-221-G2B 統合済みを確認 → `:fugu-companion-fabric:jar` を隔離ビルド → 1.0.7 公開モード実行 → ローカル `127.0.0.1:8780` と公開 `https://www.knt5.com/client/latest.json` / `downloads/FuguClientInstaller.zip` の版・SHA-256・サイズ一致を実測 → 証跡保存。
- 実機の実 `.minecraft` へのインストール操作は自動テストで行わず、ユーザー手元確認事項として明記（合成フィクスチャ実走＋ログ証跡を検証済み範囲とする）。

---

## 4. レーン分割（実装フェーズ・ファイル非重複）

| レーン | 担当 | 所有ファイル（完全非重複） |
|---|---|---|
| **Lane A（実装・ランタイム）** | `ember-max` | `distribution/client-installer/Install-FuguClient.ps1`、`distribution/client-installer/FuguInstallerCore.ps1`（新規）、`distribution/client-installer/Install.bat`、`distribution/client-installer/Clean-Mods.bat`、`distribution/client-installer/messages.ja.json`、`distribution/scripts/test-b277-installer-runtime.mjs`（新規） |
| **Lane B（実装・ビルド）** | `ember-max` | `distribution/scripts/build-client-installer.ps1`、`distribution/scripts/test-b221c-installer.mjs`、`distribution/scripts/test-b277-installer-build.mjs`（新規） |
| **Lane C（文言・サイト）** | `ember-max` | `distribution/client-installer/README-ja.txt`、`distribution/client-installer/README.txt`、`distribution/client-installer/はじめにお読みください.txt`、`distribution/patchnotes-site/fugu/index.html`（強制終了・追加 MOD の案内同期。必要なら `index.html` 等の関連文言のみ） |
| **検証** | 独立パトロール 4 体 | Read-Only・変更ファイルと本計画書の該当節のみ確認 |
| **公開ゲート** | 指揮官統括＋`ember-max` | Stage 3 のみ: `distribution/client-installer/{pins.json,installer-manifest.json,version.json,releases.json,out/**,payload/**}`、`distribution/packwiz/**`、`distribution/patchnotes-site/{client/latest.json,downloads/**}` |

**注意**: Lane A/B/C は Stage 1 では `pins.json`・`version.json`・`releases.json`・`installer-manifest.json`・`out/`・`payload/`・`patchnotes-site/downloads/`・`client/latest.json`・`distribution/packwiz/**` を変更しない。Stage 1 のテストはすべて一時ディレクトリ／合成フィクスチャで行う。

---

## 5. リスクと未確定事項

1. **B-221-G2B の main 統合待ち**: 現行 main は 1.0.5 ピンのまま。B-221-G2B（1.0.6 / Companion 0.1.6-S9）は別ブランチで CLOSED 済みだが `main` 未クリーンのため未統合。Stage 3 公開は「main クリーン＋B-221-G2B 統合済み」を前提とする。満たない場合は他レーンのファイルを無断で触らず、公開を停止してユーザーへ報告する。
2. **公開履歴の整合**: 1.0.6 が `releases.json` 履歴に載る場合、サイト `clientHistory` は `downloads/FuguClientInstaller-1.0.6.zip` へリンクする。公開時に履歴リンクの 404 が無いことを確認し、必要な対応（B-221-G2B ステージ済み公式 ZIP の配置可否など）はユーザー確認のうえ行う。
3. **実機インストール未検証**: 自動テストは合成 `.minecraft` のみ。実 PC の実プロファイルへの実行はユーザー確認事項とし、検証記録に「実機インストール未検証」と明記する。
4. **文字コード**: BAT の日本語表示は `chcp 65001` 前提。ファイルは UTF-8（BOM なし）で保存し、PowerShell 構文チェックと実走で確認する。
5. **Site 反映経路**: `127.0.0.1:8780` の site-hub は main リポジトリの `distribution/patchnotes-site` を参照し、`cloudflared` トンネル経由で `https://www.knt5.com` に公開される。worktree の変更だけでは公開されないため、main 統合後に HTTP 実測を行う。Platform サービスやトンネル設定は変更しない。
