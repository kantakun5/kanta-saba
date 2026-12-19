# B-277 Fugu Companion インストーラー改善（安全修正・UX・配布整合・1.0.7 公開）

## 1. 状態

**実装・検証完了 / Stage 3（1.0.7 公開）待ち**（2026-12-19。ユーザー確認済み・実装・テスト・独立パトロール 4 体 PASS 済み。Stage 3 は「main クリーン＋B-221-G2B 統合済み」を前提とし、2026-12-19 の質問ツール回答でユーザーが「main クリーン後に公開（推奨）」を選択したため、条件成立まで公開・main 統合を保留する）

- 設計メモ: [../audits/2026-12-19-B-277-companion-installer-design.md](../audits/2026-12-19-B-277-companion-installer-design.md)
- 基準: `main` `3d626bfc`（B-276 統合後）
- 作業ブランチ: `feat/b277-companion-installer`
- レーン登録: `ses_d73c282a9ffeOv07DxG7i5dXqN` / modules `distribution,docs` / Batch `B-277`
- 関連監査: `docs/audits/2026-12-19-jinarashi-recheck/`（PL175〜PL196 の現行再検証）

## 2. ゴール / 非ゴール

### ゴール

1. インストーラーの安全上の不具合 **P1 全 7 件（PL175, PL176, PL177, PL178, PL179, PL181, PL183）** を修正する。
2. 主要 P2/P3（**PL180, PL182, PL184, PL185, PL186, PL187, PL188, PL191, PL192, PL193, PL194, PL195, PL196**）を修正し、配布・更新の整合を取る。
3. 初心者向け UX を改善する（日本語 BAT 表示、起動中確認プロンプト、導入ログ保存、失敗理由・対処の明示、追加 MOD 保持）。
4. 合成フィクスチャによる自動テストを追加し、既存の `test-b221c-installer.mjs` / `test-stage-epoch-rollback.mjs` 回帰を通す。
5. 独立パトロール 4 体（ember ×3＋savant ×1）で `P0=0 / P1=0` を達成する。
6. **公開ゲート（Stage 3）**: 条件が揃った場合、インストーラー **1.0.7** を生成し、`pins.json` / `installer-manifest.json` / `version.json` / `releases.json` / `.mrpack` / ZIP / `distribution/packwiz/**` / `distribution/patchnotes-site/**` を更新して公開サイト（ローカル :8780・公開 `https://www.knt5.com`）まで反映・実測検証する。

### 非ゴール

- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`、本番 Gateway/playit、本番 DB、`secrets/`、人 OP 名への接触。
- Minecraft / Fabric / Companion の Java コード変更（更新比較の Java 側 `ClientChannel.parseSemver` は既に `+` を除去しており、PowerShell 側を合わせる。Java 変更は行わない）。
- 実ユーザーの実 `.minecraft` / 実ランチャープロファイルへの自動インストール実行（合成フィクスチャのみ。実機手元確認はユーザー確認事項）。
- B-221-G2B レーンの成果物の無断変更・取り込み。main 未クリーン時は公開ゲートを停止して報告する。
- Platform サービス・cloudflared・トンネル・DNS 設定の変更。

## 3. ユーザー確定仕様（2026-12-19・質問ツール回答）

| 論点 | 確定内容 |
|---|---|
| 改善範囲 | **配布・更新整合まで** |
| 起動中の扱い | **確認してから終了**（一覧と未保存注意を表示。`y` / `yes` / `はい` の明示時のみ終了、既定は中止でファイル不変更） |
| Clean-Mods / 通常導入の追加 MOD | **追加 MOD を残す**（Fugu Companion / Fabric API 旧 jar のみ mod id で退避。全削除は明示 `-WipeExtras` 時のみ） |
| 成果物と配布 | **公開サイト反映まで** |
| 公開版 | **1.0.7**、リリース注記案「確認してから更新・追加MOD保持・バックアップ/ロールバック対応」 |

## 4. ロックした判断（契約）

| # | 判断 |
|---|---|
| L1 | 既存の `Install-FuguClient.ps1` の公開パラメータ・既存メッセージキー・既存の `-MinecraftDir` / `-SkipLauncherOpen` / `-SkipDesktopShortcut` / `-CleanOnly` / `-CleanDefaultMods` / `-WipeExtras` / `-ForceNewInstance` の互換を維持する。追加は `-ForceClose` とテスト専用シームのみ |
| L2 | `CleanOnly` は Fugu 所有プロファイル／専用フォルダのみを対象とし、他 Fabric プロファイルや標準 `.minecraft/mods` を変更しない。対象ゼロならプロセス確認なしで exit 0 |
| L3 | 既定で追加 MOD を保持する。退避対象は `fabric.mod.json` の mod id が `fugu-companion` / `fabric-api` の jar のみ（ファイル名先頭一致は廃止）。`-WipeExtras` 明示時のみ対象 mods の全 jar を退避 |
| L4 | 新規専用環境作成時は標準 `.minecraft/mods` を一切変更しない（警告のみ）。`-CleanDefaultMods` 明示時のみ退避 |
| L5 | 同名既存 jar は SHA-256 比較し、異なる場合のみ `_removed/<unique>/` へ相対パス保持で退避。一時ステージで SHA-256 検証→配置→再検証。失敗時は元ファイルを復元。退避失敗は上書き前に非 0 中止 |
| L6 | 専用インスタンスに `.fugu-install-state.json`（`status: profile_pending / complete`）を記録し、途中失敗後は同じ専用 `GameDir`・プロファイルで再開。`ForceNewInstance` は未使用のフォルダ・プロファイル ID・表示名を採番する |
| L7 | 明示 `gameDir` が存在しないプロファイルは不採用（`.minecraft` へ読み替えない）。Fugu プロファイルも対象 MC 版と Loader `>= pins.fabricLoader` を必須とする。旧版の既存プロファイルは上書きしない |
| L8 | 起動中プロセスは確認プロンプトで `y` / `yes` / `はい`（前後空白・大小無視）の明示時のみ終了。`-ForceClose` 明示時は確認省略可（BAT は渡さない）。非対話・既定・`n`・その他・EOF はファイル不変更で非 0 中止。`-CleanOnly` は対象がある場合のみプロセス確認 |
| L9 | `CleanOnly` は `install.properties` を書き換えない。通常導入は既存 `updateCheck` を保持。プロファイル JSON は読込・検証後に一意な控えを作り、一時ファイル経由で原子的置換 |
| L10 | Java 最小版は `pins.javaMinimum`（25）とし、Bootstrap JRE URL も同値。失敗時は明示メッセージで非 0 終了 |
| L11 | `FuguInstallerCore.ps1` は副作用なしの関数定義のみ。`Install-FuguClient.ps1` は同ディレクトリから dot-source し、ビルド必須・ZIP 同梱対象 |
| L12 | ビルド必須テンプレート（`Install.bat`, `Clean-Mods.bat`, `Install-FuguClient.ps1`, `FuguInstallerCore.ps1`, `messages.ja.json`, `LICENSES.txt`, `README.txt`, `README-ja.txt`, `はじめにお読みください.txt`）の欠落は非 0 失敗。ZIP 内容も検証 |
| L13 | 非隔離 `-SkipSiteCopy` は候補ビルドモード（リポジトリの manifest/version/releases/packwiz/patchnotes-site を不変、`out/candidate-<ver>/` にプレビュー生成）。公開モード（非隔離・`-SkipSiteCopy` なし）のみリポジトリ・サイトをトランザクション更新し、`latest.json` を最後に反映、失敗時は全ロールバック |
| L14 | `.mrpack` は `Fugu-<releaseVer>.mrpack`、`versionId = <releaseVer>`、`overrides/config/fugu-companion/install.properties` に現行版・channelUrl・pageUrl・`updateCheck=true` を同梱 |
| L15 | semver は `-` と `+` の両方で切る（`1.2.3+45` → `1.2.3`、パッチ上げ → `1.2.4`） |
| L16 | Stage 1〜2 では `pins.json`・`version.json`・`releases.json`・`installer-manifest.json`・`out/`・`payload/`・`packwiz/**`・`patchnotes-site/{client/latest.json,downloads/**}` を変更しない。変更は Stage 3 公開ゲートのみ |
| L17 | Stage 3 は `main` クリーン＋B-221-G2B 統合済み（1.0.6 / Companion 0.1.6-S9）を前提とする。満たない場合は他レーンを触らず公開を停止して報告する |
| L18 | 実機 `.minecraft` への自動インストールは行わない。テストは合成フィクスチャと一時ディレクトリのみ。実機インストールは「未検証（ユーザー確認事項）」と明記する |

## 5. 実装設計（要約）

詳細は設計メモ §2〜§4 を正本とする。

- **ランタイム（Lane A）**: `FuguInstallerCore.ps1` 新設（semver、プロファイル解決、`Update-LauncherProfiles`、`servers.dat` NBT マージ、退避先採番、jar mod id 判定、`install.properties` 読書等）。`Install-FuguClient.ps1` はターゲット決定→対象有無判定→プロセス確認→Fabric→安全な mods 配置（バックアップ・検証・ロールバック）→設定保持→専用プロファイル作成/再開→ログ保存の順へ再構成。テストシームは `FUGU_INSTALLER_TEST_MODE=1` のときのみ模擬プロセスリストを読み、実 `Stop-Process` を禁止する。
- **ビルド（Lane B）**: 必須テンプレート検証・ZIP 内容検証、候補モードと公開モードの分離、トランザクション公開（バックアップ・ロールバック・読み戻し検証）、`.mrpack` の版・`install.properties` 対応、semver 修正。
- **文言・サイト（Lane C）**: `README-ja.txt` / `README.txt` / `はじめにお読みください.txt` を新仕様（確認してから終了・追加 MOD 保持・バックアップ・ログ）へ更新。`distribution/patchnotes-site/fugu/index.html` の「強制終了」案内を「確認してから終了」へ同期し、追加 MOD 保持・バックアップ・ログの案内を追記。
- **公開（Stage 3）**: 1.0.7 を公開モードで生成。`pins.json` の Companion 名/版は B-221-G2B 統合後の値を基準にし、必要な場合のみ 0.1.6-S9 と整合させる。`releases.json` 履歴のダウンロードリンク切れが無いことを確認（1.0.6 の扱いは必要ならユーザー確認）。

## 6. 手順 / レーン分割（ファイル非重複）

### 6.1 Stage 1: 並列実装（`ember-max` × 3）

| レーン | 所有ファイル（完全非重複） |
|---|---|
| **Lane A（ランタイム）** | `distribution/client-installer/Install-FuguClient.ps1`<br>`distribution/client-installer/FuguInstallerCore.ps1`（新規）<br>`distribution/client-installer/Install.bat`<br>`distribution/client-installer/Clean-Mods.bat`<br>`distribution/client-installer/messages.ja.json`<br>`distribution/scripts/test-b277-installer-runtime.mjs`（新規） |
| **Lane B（ビルド）** | `distribution/scripts/build-client-installer.ps1`<br>`distribution/scripts/test-b221c-installer.mjs`<br>`distribution/scripts/test-b277-installer-build.mjs`（新規） |
| **Lane C（文言・サイト）** | `distribution/client-installer/README-ja.txt`<br>`distribution/client-installer/README.txt`<br>`distribution/client-installer/はじめにお読みください.txt`<br>`distribution/patchnotes-site/fugu/index.html` |

- 各実装担当は自己検証（テスト改変・自己合格判定）を行わず、実装後に指揮官へ変更ファイルとテスト実行方法を報告する。
- 3 レーンは互いのファイルを編集しない。インターフェース（メッセージキー、`FuguInstallerCore.ps1` の関数名、必須テンプレート名、`FUGU_INSTALLER_TEST_MODE` 仕様）は本計画書と設計メモで固定する。
- レーン A は `Install-FuguClient.ps1` の変更に合わせ `messages.ja.json` の新キーを追加し、Lane C は README/サイト側のみを更新する。

### 6.2 Stage 2: 統合検証・パトロール

1. 指揮官が差分確認後、テストを実行（`node distribution/scripts/test-b277-installer-runtime.mjs`、`node distribution/scripts/test-b277-installer-build.mjs`、`node distribution/scripts/test-b221c-installer.mjs`、`node distribution/scripts/test-stage-epoch-rollback.mjs`）し、結果を `docs/audits/` に保存。
2. 独立パトロール 4 体を並列実行（対象分割）:
   - A: `Install-FuguClient.ps1` 前半（ターゲット解決・プロセス確認・状態 marker・Java/Loader）＋ `FuguInstallerCore.ps1`
   - B: `Install-FuguClient.ps1` 後半（mods 退避・コピー・ロールバック・プロファイル・servers.dat・install.properties・ログ）＋ BAT/messages
   - C: `build-client-installer.ps1` とビルドテスト（候補/公開モード・ロールバック・mrpack・必須ファイル）
   - D: README・サイト文言・全体整合（PL175〜PL196 の全契約カバレッジ、テスト網羅、保護対象非接触）
   - A〜C は `ember-patrol`×3、D は `opencode-go/subq-savant-1.4-free#max`。
3. P0/P1 指摘は該当レーンへ差し戻して修正→再パトロール。全員 `P0=0 / P1=0` になるまで続ける。
4. 変更モジュール単体（`:fugu-companion-fabric:jar` など必要なビルド）と構文チェック（PowerShell Parser）を実行し結果を保存。

### 6.3 Stage 3: 公開ゲート（1.0.7）

前提確認:
1. `fugu-coord.ps1 check-main-clean` が true、`main` に B-221-G2B（1.0.6 / `FuguCompanion-0.1.6-S9.jar` / packVersion `0.1.6-S9`）が統合済みであること。満たない場合は公開を停止し、状態を報告する（他レーンのファイルは触らない）。
2. 作業ブランチへ最新 `main` を取り込み、`fugu-coord.ps1 acquire -Owner <id> -Resources merge -Wait` で統合準備。
3. 隔離ビルドで `:fugu-companion-fabric:jar` を作成（`FUGU_BUILD_ROOT` を一時隔離先にする）。
4. 公開モード実行例:
   ```powershell
   $env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
   $env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
   distribution\scripts\build-client-installer.ps1 -SkipBuild -SkipDownload -InstallerVersion 1.0.7 -Notes '確認してから更新・追加MOD保持・バックアップ/ロールバック対応'
   ```
   （実手順は実装後のスクリプト仕様・隔離ビルド成果物の配置に合わせて指揮官が確定する。`-SkipSiteCopy` は使わない＝公開モード。）
5. 生成物検証:
   - `pins.json`: `packVersion=0.1.6-S9`、`companion.filename=FuguCompanion-0.1.6-S9.jar`
   - `installer-manifest.json`: `installerVersion=1.0.7`、Companion SHA-256 が実 JAR・ZIP 内 JAR と一致、`fabricApi.sha256` 一致
   - `version.json`: `1.0.7`
   - `releases.json`: 先頭 1.0.7、過去履歴保持、ZIP SHA-256・サイズ一致
   - `distribution/packwiz/**`: packwiz 連鎖（LF 正規化）一致
   - `distribution/patchnotes-site/client/latest.json`: 1.0.7、ZIP SHA-256・サイズ・Companion 名一致、履歴リンクのダウンロード存在確認
   - `distribution/patchnotes-site/downloads/`: `FuguClientInstaller-1.0.7.zip`、`FuguClientInstaller.zip`、`Fugu-1.0.7.mrpack`、SHA-256 一致
6. ローカル実測: `http://127.0.0.1:8780/client/latest.json` と `downloads/FuguClientInstaller.zip` の HTTP 200・版・SHA-256 一致。
7. 公開実測: `https://www.knt5.com/client/latest.json` と `https://www.knt5.com/downloads/FuguClientInstaller.zip` の版・SHA-256・サイズ一致（取得できなければ未検証と明記し、公開完了を主張しない）。
8. 検証記録・rm 一覧・テストログ・HTTP 実測結果を `docs/audits/2026-12-19-B-277-verification.md` と `docs/audits/2026-12-19-B-277-evidence/` に保存。計画書を CLOSED 化。
9. `main` へ統合（`check-main-clean` 必須）、レーン完了・worktree 片付け。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは編集せず、main 統合時に更新する。

## 7. 完了条件

- [x] P1 7 件＋P2/P3 13 件＋監査外改善（Java 最小版・ログ・日本語化・タイムアウト等）が実装され、設計メモの契約と一致
- [x] `test-b277-installer-runtime.mjs`（22/22）/ `test-b277-installer-build.mjs`（8/8）/ `test-b221c-installer.mjs`（15/15）/ `test-stage-epoch-rollback.mjs`（36/36）全 PASS（ログ保存: `docs/audits/2026-12-19-B-277-evidence/`）
- [x] PowerShell Parser 構文チェック PASS（JAR ビルドは Stage 3 で実施予定）
- [x] 独立パトロール 4 体（ember×3＋savant×1）全員 `P0=0 / P1=0`（A は P1 修正後 A2 PASS、B/C は P2 修正後 B2/C2 PASS、D PASS・P2 文言は追修正）
- [x] Stage 1〜2 で保護ファイル（`pins.json` 等）・本番・秘密・他レーンファイルへ接触なし
- [ ] Stage 3 実行時: main クリーン・B-221-G2B 統合済みを確認し、1.0.7 公開物・サイト・ローカル/公開 HTTP 実測一致を証跡保存（**前提待ち・保留中**）
- [x] 検証記録・パトロール記録作成（`docs/audits/2026-12-19-B-277-verification.md`）。計画書 CLOSED 化・main 統合・レーン完了は Stage 3 後
- [x] 未検証事項（実機 `.minecraft` への実インストール操作）を記録に明記

## 8. 実装チャットへの依頼文

### Lane A（ランタイム実装係）
```
B-277 の設計メモ docs/audits/2026-12-19-B-277-companion-installer-design.md と計画書 docs/batches/B-277-COMPANION-INSTALLER-IMPROVEMENT.md を読み、Lane A の所有ファイルだけを実装してください。
所有: distribution/client-installer/Install-FuguClient.ps1, distribution/client-installer/FuguInstallerCore.ps1（新規）, distribution/client-installer/Install.bat, distribution/client-installer/Clean-Mods.bat, distribution/client-installer/messages.ja.json, distribution/scripts/test-b277-installer-runtime.mjs（新規）
他レーンのファイル（build-client-installer.ps1, test-b221c-installer.mjs, README*, patchnotes-site, pins.json 等）は触らないこと。自己検証でテストを改変して合格扱いにせず、実装後は変更点と実行した構文チェックを報告してください。
```

### Lane B（ビルド実装係）
```
B-277 の設計メモ docs/audits/2026-12-19-B-277-companion-installer-design.md と計画書 docs/batches/B-277-COMPANION-INSTALLER-IMPROVEMENT.md を読み、Lane B の所有ファイルだけを実装してください。
所有: distribution/scripts/build-client-installer.ps1, distribution/scripts/test-b221c-installer.mjs, distribution/scripts/test-b277-installer-build.mjs（新規）
必須テンプレートに FuguInstallerCore.ps1 と はじめにお読みください.txt を追加する前提で、Lane A が新設する FuguInstallerCore.ps1 の名前・配置を固定としてください。他レーンのファイルは触らないこと。自己検証禁止。実装後は変更点と実行した構文チェックを報告してください。
```

### Lane C（文言・サイト実装係）
```
B-277 の設計メモ docs/audits/2026-12-19-B-277-companion-installer-design.md と計画書 docs/batches/B-277-COMPANION-INSTALLER-IMPROVEMENT.md を読み、Lane C の所有ファイルだけを更新してください。
所有: distribution/client-installer/README-ja.txt, distribution/client-installer/README.txt, distribution/client-installer/はじめにお読みください.txt, distribution/patchnotes-site/fugu/index.html
新仕様: 起動中は確認してから終了（既定中止）、追加 MOD は残す（Fugu/Fabric API 旧 jar のみ退避、-WipeExtras で全退避）、同名旧 jar はバックアップしてから更新、ログ保存、更新確認の整合。強制終了前提の文言を新仕様へ同期し、日本語・英語・サイト案内の内容を揃えてください。pins/version/releases/downloads/latest.json 等は触らないこと。
```
