# B-282 Companion セルフアップデート＆サーバー自動再入室（B-277 1.0.7 同梱）

## 1. 状態

**実装・検証完了 / Stage 3（B-277 共通・1.0.7 / Companion 0.1.7-S9 公開）待ち**（2026-12-19。ユーザー仕様確認済み・実装・テスト・Windows P1 プローブ・独立パトロール 4 体 PASS 済み。Stage 3 は B-277 と同じく main クリーン＋B-221-G2B 統合待ちのため保留）

- 設計メモ: [../audits/2026-12-19-B-282-companion-self-update-auto-rejoin-design.md](../audits/2026-12-19-B-282-companion-self-update-auto-rejoin-design.md)
- 親バッチ: [B-277-COMPANION-INSTALLER-IMPROVEMENT.md](B-277-COMPANION-INSTALLER-IMPROVEMENT.md)（実装済み・Stage 3 公開待ち）
- 作業ブランチ: `feat/b277-companion-installer`（B-277 コミット `1b5daf98` の上に B-282 を積み増し）
- レーン登録: `ses_d73c282a9ffeOv07DxG7i5dXqN`（modules に `fugu-companion-fabric,fugu-companion-client` を追加予定）
- 保護: 本番 `26.2 - コピー`、本番 DB、`secrets/`、人 OP 名は非接触。認証トークンはディスク・ログへ書かない。

## 2. ゴール / 非ゴール

### ゴール

1. **ゲーム内 Companion のセルフアップデート**: 参加時に新バージョンを検知したら従来どおり通知し、裏で更新用 JAR を自動ダウンロード・SHA-256/サイズ検証する。Minecraft を閉じたとき（手動終了またはゲーム内更新ボタン）に、旧 JAR を退避して新 JAR を適用する。ダウンロード完了前に終了しても背景ヘルパーが継続し、次回起動時には更新済みで起動する。
2. **サーバー在室中の更新**: 準備完了後のチャットリンク `[更新して再接続]` で 5 秒カウントダウン（`[キャンセル]` 可）→ ゲーム正常終了 → 更新適用 → 保存した起動情報で Minecraft を直接再起動し `--quickPlayMultiplayer <server>` で同じサーバーへ自動入室する。
3. **フォールバック**: 直接再起動に失敗した場合は公式ランチャーを開き、`autojoin.properties` マーカーで次回起動時に Companion がサーバーへ自動接続する（10 分有効・1 回限り）。
4. **配布マニフェスト拡張**: `latest.json` に Companion JAR / Fabric API JAR の直接ダウンロード URL・SHA-256・サイズ・バージョンを追加し、ビルドスクリプトがサイト `downloads/` へ実 JAR を配置・検証する。
5. **B-277 1.0.7 への同梱**: Companion バージョンを **0.1.7-S9** に上げ、B-277 の Stage 3（main クリーン＋B-221-G2B 統合後）で 1.0.7 としてまとめて公開する。

### 非ゴール

- インストーラー（Install.bat）の自動ダウンロード・自動更新（**インストーラーは初回のローダー作成時のみ**。B-277 のまま維持）。
- 新規の Minecraft 画面（Screen）追加・課金・サーバー側プラグイン変更・プロトコル `fugu-companion-bridge` の version 1 変更。
- 実機の実 `.minecraft` / 実サーバーでの自動更新・自動再入室の完全 E2E 自動化（ユーザー実機確認事項。可能な範囲で開発環境限定の表示証跡を取得）。
- 本番サーバー、`pins.json`（Stage 3 の公開ゲートでのみ更新）、`secrets/` への接触。

## 3. ユーザー確定仕様（2026-12-19・質問ツール回答）

| 論点 | 確定内容 |
|---|---|
| 自動ダウンロード | **ゲーム側のみ**。更新が来たら今みたいに通知し、裏で自動ダウンロード。Minecraft を落とすか、ボタンで落としたら更新。ダウンロード完了前に落としても、次回起動時には更新済みで起動する。インストーラーは初回ローダー作成時のみ |
| サーバー在室中の更新 | **自動再起動＋自動入室**（起動情報を引き継いで Java 直接再起動＋`--quickPlayMultiplayer`。トークンはメモリ内のみ。失敗時は公式ランチャー＋次回起動時自動接続マーカー） |
| ゲーム内の更新開始操作 | **5 秒カウントダウン**（`[更新して再接続]` クリックで開始、`[キャンセル]` リンクで中止、0 秒で更新開始） |
| 版と進め方 | **B-277 の 1.0.7 に同梱・Companion 0.1.7-S9**。`fugu-companion-fabric/client` の他レーン重複を承知のうえ、更新系ファイルに限定して B-277 ブランチ上で進行 |

## 4. ロックした判断（契約）

| # | 判断 |
|---|---|
| L1 | 更新判定は `fugu-companion` モジュールのメタデータバージョン（0.1.7-S9 等）と `latest.json.companionVersion` の semver 比較。旧マニフェスト（companion 情報なし）は従来の `installerVersion` 比較＋ページリンクへフォールバック |
| L2 | `latest.json` 追加キー（平坦）: `companionVersion`, `companionFilename`, `companionUrl`, `companionPath`, `companionSha256`, `companionSizeBytes`, `fabricApiVersion`, `fabricApiFilename`, `fabricApiUrl`, `fabricApiPath`, `fabricApiSha256`, `fabricApiSizeBytes`。既存キー・履歴は維持 |
| L3 | 公開/隔離プレビュー/候補の `downloads/` に Companion JAR と Fabric API JAR を実物コピーし、`latest.json` の URL/SHA-256/size が実物と一致することをビルド時に検証する |
| L4 | ダウンロード URL は `https` かつホスト `www.knt5.com` / `knt5.com` のみ。ファイル名はベース名 `.jar`・`..`/区切り禁止。SHA-256 は 64 hex 必須。サイズ上限 Companion 100 MiB / Fabric API 20 MiB。違反は更新対象にせず従来通知へフォールバック |
| L5 | 更新処理はデタッチしたヘルパー JVM `dev.fugu.companion.fabric.update.CompanionUpdateHelper`（JDK のみ依存）が担当。作業ディレクトリは `%LOCALAPPDATA%\FuguClient\updates\<targetVersion>\` |
| L6 | 固定ファイル契約: `job.properties`（mod→helper、秘密なし）、`state.properties`（helper→mod、原子的更新、秘密なし）、`sessions/<pid>.lock`、stdin の Base64 行プロトコル `REJOIN ... END`（設計メモ §2.3 のキー名を厳守） |
| L7 | 認証トークンを含む起動情報は 5 秒カウントダウン完了時のみ stdin へ書き込む。ディスク・ログ・state・job・例外メッセージへ値を出さない。ヘルパーは値を受け取ってもログしない |
| L8 | ヘルパーは親 PID 終了を待ってから適用する。別の同 gameDir セッションが生存中なら適用せず `phase=ready` で終了し次回起動へ引き継ぐ。`helper.lock`（FileChannel tryLock）で同時実行を単一化 |
| L9 | 適用は全パッチのダウンロード＋size/SHA-256 検証後、旧 JAR を `mods/_removed/<stamp>-selfupdate/` へ退避して一時ファイル経由で配置・再検証。失敗時は全パッチをロールバックし旧 JAR を復元 |
| L10 | 直接再起動は `--quickPlayMultiplayer <host[:port]>` を使用。jvmArgs から `-cp`/`-classpath`/`-jar` を除外し、classpath・mainClass・gameArgs を再構成する。失敗時は `config/fugu-companion/autojoin.properties`（10 分有効・1 回限り）＋公式ランチャー起動へフォールバック |
| L11 | mod は開発環境（`FabricLoader.isDevelopmentEnvironment()`）・自身が JAR でない・トークン/ユーザー情報欠落時はセルフ更新/直接再起動を無効化し従来のページリンク通知のみ行う |
| L12 | ゲーム内操作はチャットのクリックコマンド `/fuguupdate start` / `/fuguupdate cancel` をクライアント側で横取り（`ChatScreenMixin.handleComponentClicked`）。サーバーへ送らない。カウントダウン 5000ms、切断時は中止 |
| L13 | HUD は既存の `CompanionHudState.clientUpdateNotice` 1 行のみ更新（新規 Screen なし）。チャット文言・HUD 文言は日本語で、純関数化してテストする |
| L14 | `fugu-companion-fabric/build.gradle.kts` の version を `0.1.7-S9` に更新。B-277 1.0.7 公開時に pins/packwiz/latest 等を 0.1.7-S9 へ揃える |
| L15 | 変更範囲は設計メモ §3 の所有ファイル限定。B-277 の他ファイル・pins/version/releases/out/payload/packwiz/本番/秘密は Stage 1〜2 で非接触 |
| L16 | 実認証情報・実 `.minecraft` をテストで使用しない。テストは一時ディレクトリ・合成データ・ダミートークンのみ |

## 5. 実装設計（要約）

詳細は設計メモ §2 を正本とする。

- **manifest/ビルド**: `latest.json` に L2 のフィールドを追加し、Companion/Fabric API JAR を `downloads/` へ配置。ビルドテストで実物と SHA/size 一致を検証。既存の同版異物拒否・トランザクション公開・候補モード・隔離モードを維持。
- **Lane 1（mod 側）**: `ClientChannel` 拡張＋`SelfUpdatePlan`/`AutoJoinMarker` 新規（純 Java）。`ClientUpdateProbe` を新マネージャ（ヘルパー起動・state 監視・HUD/チャット・5 秒カウントダウン・REJOIN 送信・`client.stop()`）へ更新。`FuguCompanionClient` に tick/init フック、`ChatScreenMixin` にクリックコマンド横取り、`ClientAutoJoin` で起動時自動接続。
- **Lane 2（ヘルパー）**: JDK のみの `CompanionUpdateHelper` と純ロジック群（job/state/protocol/launcher/downloader/applier）。テスト容易化のため HTTP 取得・時計・プロセス終了判定はインターフェース注入可能にする。実 main は HTTPS 取得・`ProcessHandle` 監視を使用。
- **Lane 3（ビルド・文言）**: `build-client-installer.ps1` 更新とテスト更新、README/サイトへ「ゲーム内で自動DL・終了時適用・5秒カウントダウンで更新して再接続・ダウンロード未完でも次回起動時に反映」を追記。インストーラーは初回セットアップ用であることも明記。

## 6. 手順 / レーン分割（ファイル非重複）

### 6.1 Stage 1: 並列実装（`ember-max` × 3）

| レーン | 所有ファイル |
|---|---|
| **Lane 1（mod セルフ更新・再入室）** | `fugu-companion-client/src/main/java/dev/fugu/companion/client/update/ClientChannel.java`<br>新規 `fugu-companion-client/src/main/java/dev/fugu/companion/client/update/SelfUpdatePlan.java`, `AutoJoinMarker.java`<br>`fugu-companion-client/src/test/java/dev/fugu/companion/client/update/**`<br>`fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ClientUpdateProbe.java`<br>新規 `.../client/ClientUpdateManager.java`, `ClientAutoJoin.java`, `ClientUpdateMessages.java`<br>`.../client/FuguCompanionClient.java`（フック追加のみ）<br>`.../client/mixin/ChatScreenMixin.java`（クリック横取り追加のみ）<br>`fugu-companion-fabric/src/test/java/**`（Lane 1 新規テストのみ） |
| **Lane 2（ヘルパー JVM）** | `fugu-companion-fabric/build.gradle.kts`（version のみ）<br>新規 `fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/update/**`<br>新規 `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/update/**` |
| **Lane 3（ビルド・文言）** | `distribution/scripts/build-client-installer.ps1`<br>`distribution/scripts/test-b277-installer-build.mjs`<br>`distribution/scripts/test-b221c-installer.mjs`<br>`distribution/client-installer/README-ja.txt`, `README.txt`, `はじめにお読みください.txt`<br>`distribution/patchnotes-site/fugu/index.html` |

- 実装担当は自己検証でテストを改変して合格扱いにしない。実装後に変更点と構文確認を報告する。
- Lane 1/2 は設計メモ §2.3 の固定契約で結合。Lane 3 は独立。

### 6.2 Stage 2: 統合検証・独立パトロール

1. ビルド: `:fugu-companion-client:test`、`:fugu-companion-fabric:test`、`:fugu-companion-fabric:compileClientBotJava`、`:fugu-companion-fabric:jar`。
2. ビルドテスト: `test-b277-installer-build.mjs`、`test-b221c-installer.mjs`、`test-b277-installer-runtime.mjs`（回帰）、`test-stage-epoch-rollback.mjs`（回帰）。
3. 独立パトロール 4 体（`ember-patrol`×3＋Savant×1、新規・Read-Only）:
   - A: Lane 1 の更新マネージャ・カウントダウン・再入室起動情報・自動接続フォールバック・トークン非漏洩
   - B: Lane 2 のヘルパー（DL/検証/適用/ロールバック/ロック/stdin プロトコル/フォールバック/秘密非出力）
   - C: Lane 3 のビルド・`latest.json`・JAR 配置・テスト、および既存隔離/公開契約の維持
   - D: Savant 横断（契約網羅・テスト妥当性・保護対象非接触・実機未検証の明記・ドキュメント整合）
4. P0/P1 は修正→再パトロールで全員 `P0=0 / P1=0`。
5. 可能なら実クライアント OpenGL で HUD 通知・チャット更新リンク・5 秒カウントダウンのテスト表示を撮影し証跡保存＋独立 Visual QA。実ネットワーク更新・直接再起動・自動再入室の完全 E2E は未検証（ユーザー実機確認事項）として検証記録へ明記。

### 6.3 Stage 3: 公開ゲート（B-277 と共通・1.0.7 / Companion 0.1.7-S9）

前提: `main` クリーン＋B-221-G2B（1.0.6 / Companion 0.1.6-S9）統合済み（B-277 計画書 §6.3 と同じ。満たない場合は公開を停止して報告）。

1. B-277＋B-282 のブランチへ最新 main を取り込み、`fugu-companion-fabric/build.gradle.kts` の version `0.1.7-S9` で `:fugu-companion-fabric:jar` を隔離ビルド。
2. pins の Companion を `FuguCompanion-0.1.7-S9.jar` / `packVersion=0.1.7-S9` に更新し、`build-client-installer.ps1 -InstallerVersion 1.0.7 -Notes ...` 公開モードで ZIP・mrpack・Companion JAR・Fabric API JAR・`latest.json`・packwiz・releases を生成。
3. 検証: `latest.json` の companion/fabricApi フィールドと `downloads/` の実ファイル SHA-256/size 一致、既存の ZIP/mrpack/manifest/packwiz 連携、ローカル :8780・公開 `https://www.knt5.com` の `client/latest.json` と JAR/ZIP の HTTP 200・SHA 一致。
4. 検証記録・証跡を `docs/audits/` に保存し、B-277/B-282 計画書を CLOSED 化、main 統合・レーン完了。

## 7. 完了条件

- [x] `latest.json` 新フィールド＋Companion/Fabric API JAR 配置のビルド実装とテスト PASS（8/8・15/15）
- [x] ゲーム内自動 DL・終了時適用・DL 未完終了時の背景継続・5 秒カウントダウン・キャンセル・HUD/チャット表示・直接再起動＋`--quickPlayMultiplayer`・失敗時 autojoin フォールバック実装
- [x] `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `compileClientBotJava` / `:fugu-companion-fabric:jar` BUILD SUCCESSFUL、`test-b277-installer-*.mjs` / `test-b221c-installer.mjs` / `test-stage-epoch-rollback.mjs` PASS（ログ保存: `docs/audits/2026-12-19-B-282-evidence/`）
- [x] 独立パトロール 4 体（ember×3＋Savant×1）全員 `P0=0 / P1=0 / P2=0`（D 初回 FAIL P1→修正→D3 PASS、A/B/C は再パトロール＋最終差分追確認 PASS）
- [x] トークン非漏洩（ダミートークンがログ/state/job/例外/toString に出ない）をテストで確認、Windows のヘルパーコピー起動→実 JAR 置換プローブ PASS
- [x] 未検証事項（実機 E2E・実ネットワーク・実ランチャー・実クライアント表示証跡）を検証記録へ明記
- [x] Stage 1〜2 で保護対象・B-277 の他ファイル・本番・秘密へ接触なし
- [ ] Stage 3（B-277 共通・1.0.7 / Companion 0.1.7-S9）公開まで実施し、計画書 CLOSED 化（**前提待ち・保留中**）

## 8. 実装チャットへの依頼文

### Lane 1（mod セルフ更新・自動再入室）
```
B-282 の設計メモ docs/audits/2026-12-19-B-282-companion-self-update-auto-rejoin-design.md と計画書 docs/batches/B-282-COMPANION-SELF-UPDATE-AND-AUTO-REJOIN.md を読み、Lane 1 の所有ファイルだけを実装してください。Lane 2 のヘルパー（dev.fugu.companion.fabric.update.CompanionUpdateHelper、job/state properties、stdin REJOIN プロトコル、autojoin.properties）は設計メモ §2.3 の固定契約に従って呼び出すこと。0.1.7-S9 は Lane 2 が build.gradle.kts を更新します。他レーンのファイル・pins/version/releases/out/payload/packwiz/本番/秘密は触らない。自己検証禁止・commit 禁止。実装後は変更ファイルと構文/コンパイル確認を報告してください。
```

### Lane 2（ヘルパー JVM）
```
B-282 の設計メモ docs/audits/2026-12-19-B-282-companion-self-update-auto-rejoin-design.md と計画書 docs/batches/B-282-COMPANION-SELF-UPDATE-AND-AUTO-REJOIN.md を読み、Lane 2 の所有ファイル（fugu-companion-fabric/build.gradle.kts の version 0.1.7-S9、src/main/java/dev/fugu/companion/fabric/update/**、src/test/java/dev/fugu/companion/fabric/update/**）だけを実装してください。ヘルパーは JDK のみ依存で素の java -cp <mod jar> から起動できる main クラスにし、job/state properties キー・stdin Base64 プロトコル・適用/ロールバック・ロック・直接再起動・autojoin フォールバックを設計メモ §2.3 の固定契約どおりに実装。認証情報をログ・state・job・例外へ出さないこと。他レーンのファイルは触らない。自己検証禁止・commit 禁止。実装後は変更ファイルと構文/コンパイル確認を報告してください。
```

### Lane 3（ビルド・文言）
```
B-282 の設計メモ docs/audits/2026-12-19-B-282-companion-self-update-auto-rejoin-design.md と計画書 docs/batches/B-282-COMPANION-SELF-UPDATE-AND-AUTO-REJOIN.md を読み、Lane 3 の所有ファイルだけを実装してください。build-client-installer.ps1 で latest.json に companion/fabricApi のバージョン・ファイル名・URL・SHA-256・サイズを追加し、Companion/Fabric API JAR を downloads（公開・候補・隔離プレビュー）へコピー＆検証。既存の同版拒否・トランザクション公開・候補/隔離契約を維持し、test-b277-installer-build.mjs / test-b221c-installer.mjs を更新。README・開始ガイド・サイト案内にゲーム内自動DL・終了時適用・5秒カウントダウン更新・自動再入室・ダウンロード未完終了時の次回反映を追記し、インストーラーは初回ローダー作成用であることを明記。他レーン・pins/version/releases/out/payload/packwiz/本番/秘密は触らない。自己検証禁止・commit 禁止。実装後は変更点と構文確認を報告してください。
```
