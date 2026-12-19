# B-282 Companion セルフアップデート＆自動再入室 設計メモ

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 状態: **ユーザー仕様確認済み・計画書ドラフト**（実装前に最終監査官へ提出）
- 基準: `feat/b277-companion-installer`（`1b5daf98`、B-277 実装済み・公開ゲート待ち）上に積み増し
- 計画書: [B-282-COMPANION-SELF-UPDATE-AND-AUTO-REJOIN.md](../batches/B-282-COMPANION-SELF-UPDATE-AND-AUTO-REJOIN.md)
- 保護: 本番 `26.2 - コピー`、本番 DB、`secrets/`、人 OP 名は非接触。認証トークンはディスク・ログへ書かない。

---

## 0. ユーザー確定仕様（2026-12-19・質問ツール回答）

| 論点 | 確定内容 |
|---|---|
| 更新の主導権 | **ゲーム内 Companion が更新を担当**。更新が来たら今まで通り通知し、裏で自動ダウンロード。Minecraft を落としたら（手動終了またはボタン→カウントダウン終了）更新を適用する。**インストーラーは初回のローダー作成時のみ**使う位置づけで、更新の自動ダウンロードはゲーム側のみに実装する |
| ダウンロード未完で終了 | ダウンロードが終わる前に Minecraft を落としても、背景ヘルパーがダウンロードを継続・検証・適用し、**次回起動時には更新済みの状態**で起動する |
| サーバー在室中の更新 | **自動再起動＋自動入室**。更新ボタン→5秒カウントダウン→ゲーム正常終了→更新適用→保存した起動情報で Minecraft を直接再起動し `--quickPlayMultiplayer <server>` で同じサーバーへ自動入室。認証トークンはヘルパーへメモリ内（stdin）のみで渡し、ディスク・ログには残さない。直接再起動に失敗した場合は公式ランチャーを開き、次回起動時に Companion が自動接続するフォールバックマーカーを使う |
| ゲーム内更新の操作 | ダウンロード完了後、チャットに `[更新して再接続]` リンクを表示。クリックで **5秒カウントダウン**を開始し、`[キャンセル]` リンクで中止可能。5秒後に更新開始（誤クリック対策） |
| 公開版 | **B-277 の 1.0.7 に同梱**（インストーラー 1.0.7／Companion **0.1.7-S9**）。`fugu-companion-fabric` / `fugu-companion-client` は他レーン（B-275/B-279/B-281 等）とモジュール重複中のため、**更新系ファイルに限定**して B-277 ブランチ上に B-282 として積み増す（ユーザー承認済み） |
| 公開ゲート | B-277 と同じく `main` クリーン＋B-221-G2B（1.0.6 / Companion 0.1.6-S9）統合後に実施。1.0.7 公開物へ B-277＋B-282 をまとめて反映 |

---

## 1. 現行コード確認

### 1.1 更新通知（ゲーム内）

- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ClientUpdateProbe.java`
  - JOIN 時に `install.properties` の `installerVersion` と `https://www.knt5.com/client/latest.json` の `installerVersion` を比較。
  - 新しければ HUD 通知（`CompanionHudState.setClientUpdateNotice`）とチャット 2 行を出し、`ClickEvent.OpenUrl(pageUrl)` でブラウザを開くだけ。ダウンロード・更新・再入室はない。
  - 既知の古い問題（B-222 `G2-M11-02`）: 無制限スレッド/入力ストリーム未クローズ、`URI.create` を client.execute 内で実行、切断後の世代管理なし。今回の書き換えで併せて解消する。
- `fugu-companion-client/src/main/java/dev/fugu/companion/client/update/ClientChannel.java`
  - `latest.json` から `installerVersion` / `downloadUrl`（無ければ `downloadPath` から生成）/ `pageUrl` / `notes` のみ解析。`sha256` / `sizeBytes` / `companionFilename` / `companionUrl` 等は未対応。
- `FuguCompanionClient.java`
  - `ClientPlayConnectionEvents.JOIN` で `ClientUpdateProbe.onJoin(client)`、`DISCONNECT` で `onDisconnect()`。
  - `ClientTickEvents.END_CLIENT_TICK` 登録あり（キー処理等）。`ClientPlayConnectionEvents` で接続先は `client.getCurrentServer().ip` / `.name`。
- `MoneyHudOverlay.java` — `CompanionHudState.clientUpdateNotice()` を画面上部中央に 1 行表示（既存 HUD デザイン、新規 Screen は不要）。
- `ChatScreenMixin.java` — `handleComponentClicked` で `ClickEvent.RunCommand` をクライアント側で横取りする既存パターンあり（`VoicePlaybackService.handleStopCommand`）。同じ方式で更新コマンドを横取りできる。
- `CompanionHudState.java` — `clientUpdateNotice` は volatile な文字列 1 本。HUD 表示はこれのみ。

### 1.2 配布・バージョン情報

- `distribution/scripts/build-client-installer.ps1` が `distribution/patchnotes-site/client/latest.json` を生成。現在のトップレベルは `installerVersion`, `downloadUrl`, `downloadPath`, `downloadName`, `sha256`, `sizeBytes`, `minecraft`, `companionFilename`, `history` 等。Companion JAR 本体はサイト `downloads/` に置いていない（ZIP 内のみ）。
- `distribution/client-installer/pins.json` は `companion.filename`（現行 main は 1.0.6 系で `FuguCompanion-0.1.6-S9.jar` 予定）、`fabricApi` の URL/SHA-256 あり。
- `fugu-companion-fabric/build.gradle.kts` の `version = "0.1.6-S9"`。B-282 で `0.1.7-S9` に上げる。
- `install.properties` は `config/fugu-companion/install.properties` にあり、`installerVersion`/`channelUrl`/`pageUrl`/`updateCheck` を持つ。セルフ更新後はモジュール自身の jar バージョンで判定する方が整合的（インストーラー版は初回導入時の値のままになり得るため）。

### 1.3 起動・再入室の技術確認（ローカル実測・読取のみ）

- Minecraft 26.2 クライアントは `--quickPlayMultiplayer <server>` で起動直後にサーバーへ自動接続できる（既存 `production/scripts/real-client-test.ps1` の clientBot 起動でも使用実績あり）。
- 公式 Minecraft Launcher には「このプロファイルでゲームを起動」する CLI はない（`--workDir` 等のみ。Quick Play はランチャー UI 用の `launcher_quick_play.json` で CLI 起動引数ではない）。したがって完全自動の再起動＋再入室は、**ゲーム実行中の起動情報（Java 実行パス・JVM 引数・クラスパス・メインクラス・ゲーム引数・`Minecraft.getUser()` のセッション）を引き継いで Java を直接起動**する方式にする。
- `Minecraft.stop()` は `running=false` にするだけで正常終了フローに乗る（要実機確認、ヘルパーは PID 終了を待つ）。
- `Minecraft.getUser()` は `getAccessToken()` / `getProfileId()` / `getName()` / `getClientId()` / `getXuid()` を返す。`Minecraft.getLaunchedVersion()` で起動バージョン ID を取得できる。
- `ConnectScreen.startConnecting(Screen, Minecraft, ServerAddress, ServerData, boolean, TransferState)` と `ServerData(name, ip, ServerData.Type.OTHER)` が 26.2 に存在する（フォールバック自動接続用）。
- Fabric API の `FabricLoader.getModContainer("fugu-companion")` で自身の JAR パス・バージョンを取得可能。開発環境（`isDevelopmentEnvironment()`）ではセルフ更新を無効化する（ビルド成果物を壊さない）。
- 公式ランチャーの認証情報ファイル（`launcher_accounts_microsoft_store.json`）のトークンは空/非公開で、外部からの直接起動には使えない。**ゲーム内セッションからのみ起動情報を得る**。

---

## 2. 全体アーキテクチャ

```
[ゲーム内 Companion]
  ClientUpdateProbe (JOIN)
    → channel latest.json 取得・比較（jar バージョン vs companionVersion）
    → 新しければ HUD/チャット通知＋セルフ更新マネージャ起動
  SelfUpdateManager
    → ヘルパー JVM プロセスをデタッチ起動（job.properties を渡す。秘密なし）
    → state.properties をポーリングして HUD に DL 進捗/準備完了を表示
    → 準備完了チャット: [更新して再接続] (/fuguupdate start)
         クリック → 5秒カウントダウン（HUD/チャット、[キャンセル] (/fuguupdate cancel)）
         0秒 → 接続中サーバーを確認 → stdin に REJOIN 起動情報を送信 → client.stop()
    → DISCONNECT 時はカウントダウン中止・表示クリア（ヘルパーは継続）

[ヘルパー JVM: dev.fugu.companion.fabric.update.CompanionUpdateHelper]
  job.properties 読込（URL/SHA-256/size/対象 jar/親 PID/セッションロック）
  stdin スレッド: REJOIN ブロックを読むまで待機（親終了で EOF でも継続）
  ダウンロード → SHA-256/size 検証 → state=ready
  親 PID 終了を待つ → 適用時セッションロック確認
     ・別の同 gameDir ゲームが起動中なら適用を保留して終了（次回起動の mod が引き継ぐ）
     ・いなければ mods の対象 jar を安全に置換（旧 jar は mods/_removed/<stamp>-selfupdate/ へ）
   REJOIN あり → 直接 Java 再起動（--quickPlayMultiplayer <server>）
                 失敗時は autojoin.properties を書いて公式ランチャー起動
   REJOIN なし → 適用のみで終了（次回手動起動で更新済み）
```

### 2.1 バージョン判定と配布マニフェスト

- `latest.json` に以下を追加（既存キーは維持）:
  - `companionVersion`（例 `0.1.7-S9`）/ `companionFilename` / `companionUrl`（`https://www.knt5.com/downloads/<filename>`）/ `companionPath` / `companionSha256` / `companionSizeBytes`
  - `fabricApiVersion` / `fabricApiFilename` / `fabricApiUrl` / `fabricApiPath` / `fabricApiSha256` / `fabricApiSizeBytes`（将来の Fabric API 更新もゲーム側で追随できるよう同梱。現状は任意扱い）
- ビルドスクリプト公開モード/隔離プレビューは Companion JAR と Fabric API JAR を `downloads/` へコピーし、上記値を実物の SHA-256/size で埋める。履歴要素（`history`）は従来どおり。
- バージョン判定: `fugu-companion` モジュールのメタデータバージョン（例 `0.1.7-S9`）と `latest.json.companionVersion` を semver 比較（`-`/`+` 以降は既存規則で無視）。companion 情報が無い旧マニフェスト（1.0.5 等）は従来どおり `installerVersion` と `install.properties` の比較で通知＋ページリンクのみ（フォールバック）。
- 旧クライアント（0.1.6-S9 以前）から 0.1.7-S9 へは従来の通知（ページ/インストーラー）で一度移行し、その後はセルフ更新が働く。インストーラーは初回ローダー作成用として B-277 のまま維持（自動ダウンロードはゲーム側のみ）。

### 2.2 更新対象バリデーション（純 Java・`fugu-companion-client`）

`SelfUpdatePlan`（仮称）を追加し、`ClientChannel.Snapshot` から更新ファイルを検証する:
- URL: `https` のみ、ホストは `www.knt5.com` / `knt5.com` のみ（ユーザー情報・非既定ポート・フラグメント等は拒否）。
- ファイル名: ベース名のみ（`/`・`\`・`..`・制御文字禁止）、`.jar` 終端。
- SHA-256: 64 桁 hex のみ。size: > 0。Companion は上限 100 MiB、Fabric API は上限 20 MiB。
- Companion が必須、Fabric API は任意（妥当な場合のみ更新対象に含める）。
- `ClientChannel.Snapshot` は上記フィールドを保持するよう拡張（既存呼び出し互換のためファクトリ/コンパクトコンストラクタで null 正規化）。

### 2.3 ヘルパー JVM とファイル契約（固定）

ヘルパーは `fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/update/CompanionUpdateHelper.java`（JDK のみ依存。Minecraft クラス非依存）。起動は
`<java.home>/bin/java.exe -cp <mod jar> dev.fugu.companion.fabric.update.CompanionUpdateHelper <job.properties>`。
モジュール JAR は `fabric.mod.json` を含むが、クラスはルートに展開されているため素の `java -cp` で起動できる（**要実測**、実装時に確認）。

#### 作業ディレクトリ
`%LOCALAPPDATA%\FuguClient\updates\<targetVersion>\`（LOCALAPPDATA 無し時は `<gameDir>\config\fugu-companion\updates\<targetVersion>\`）。
- `job.properties` — mod が書く（秘密なし）。
- `state.properties` — ヘルパーが原子的に更新（temp+move）。
- `files/` — ダウンロード先（`*.part` → 検証後リネーム）。既存の検証済みファイルは再利用。
- セッションロック: `%LOCALAPPDATA%\FuguClient\updates\sessions\<pid>.lock`（内容: `pid`, `gameDir`）。mod が起動/参加時に作成し、終了時に削除（残骸は PID 生存確認で無視）。

#### `job.properties` キー
`version`, `updateDir`, `stateFile`, `logFile`, `parentPid`, `parentStartEpochMs`, `gameDir`, `modsDir`, `patchCount`, `patch.<i>.oldPath`（無ければ空）, `patch.<i>.filename`, `patch.<i>.url`, `patch.<i>.sha256`, `patch.<i>.sizeBytes`。

#### `state.properties` キー
`phase` = `downloading` / `ready` / `waiting_exit` / `applying` / `applied` / `launching` / `fallback_launcher` / `error`, `version`, `downloadedBytes`, `totalBytes`, `message`（秘密なし・短い日本語/英語）, `updatedAtEpochMs`。

#### stdin 制御プロトコル（mod → helper、UTF-8、1 行 1 項目、値は Base64）
```
REJOIN
server=<base64(host[:port])>
serverName=<base64(表示名・任意。無ければ server を使用)>
javaExe=<base64(abs path)>
workingDir=<base64(abs path)>
mainClass=<base64(class name)>
classpath=<base64(classpath)>
jvmArg=<base64>     (複数可)
gameArg=<base64>    (複数可。--accessToken 等を含む)
END
```
- ヘルパーはデーモンスレッドで stdin を読む。親プロセス終了で EOF になってもダウンロード・適用は継続する。
- REJOIN は 5 秒カウントダウン完了時にのみ mod が書き込む。**値（特にトークン）は一切ログ・state・job ファイルへ書かない**。パース後はメモリ保持のみ。
- 検証: `server` は `^[A-Za-z0-9.\-_:\[\]]+$`・255 文字以内、`javaExe`/`workingDir` は絶対パス、`mainClass` は `[A-Za-z0-9_.$]+`、引数個数上限（jvm 200 / game 200）、NUL 禁止、文字列長上限。
- プロセス起動: `ProcessBuilder(javaExe)` に jvmArgs（`-cp`/`-classpath`/`-jar` とその値を除外）→ `-cp` classpath → mainClass → gameArgs（既存の `--quickPlayMultiplayer` は除去）→ `--quickPlayMultiplayer server`。作業ディレクトリ = workingDir。標準出力/エラーは破棄または秘密非出力のログへ。起動成功で `launching`、失敗時はフォールバック。
- フォールバック: `<gameDir>\config\fugu-companion\autojoin.properties` に `server`, `name`, `expiresAtEpochMs = now + 10分` を書き、公式ランチャー（`MinecraftLauncher.exe` または `explorer.exe shell:AppsFolder\Microsoft.4297127D64EC6_8wekyb3d8bbwe!Minecraft`）を起動して `fallback_launcher`。

#### 適用処理
1. 全パッチをダウンロードし size/SHA-256 検証（既存の検証済みファイルは再利用）。
2. 親 PID の終了を待つ（`parentStartEpochMs` があれば開始時刻一致も確認、PID 再利用対策）。上限なし（親が終了するまで待機）。
3. セッションロックを走査。生きている別 PID の同 `gameDir` セッションがあれば適用せず `phase=ready`（`message=deferred_by_other_session`）で終了し、次回起動の mod に引き継ぐ。
4. 適用: 対象ごとに旧 JAR を `mods/_removed/<stamp>-selfupdate/` へ退避 → 新 JAR を一時ファイル経由で配置 → SHA-256 再検証。1 つでも失敗したら全パッチをロールバック（新規配置を削除し旧 JAR を元位置へ復元）。成功時は `applied`。
5. REJOIN があれば直接再起動（2.4）、無ければ終了。ログは `%LOCALAPPDATA%\FuguClient\logs\update-<stamp>.log`（トークン・起動引数値は出力しない）。

### 2.4 mod 側の起動情報キャプチャと自動入室

- キャプチャは **5 秒カウントダウン完了時のみ**実施（通常の更新検知・DL 中はトークンを保持・送信しない）。
- 起動情報:
  - `javaExe`: `java.home` 配下の `javaw.exe`（無ければ `java.exe`）。
  - `jvmArgs`: `ManagementFactory.getRuntimeMXBean().getInputArguments()` から `-cp`/`-classpath`/`-jar` 関連を除外。
  - `classpath`: `System.getProperty("java.class.path")`。
  - `mainClass`: `System.getProperty("sun.java.command")` の先頭トークン（妥当性検証、無ければ `net.fabricmc.loader.impl.launch.knot.KnotClient` へフォールバック）。
  - `gameArgs`: `--username` (`User.getName()`), `--version` (`client.getLaunchedVersion()`), `--gameDir`, `--assetsDir`（Minecraft ルート推定: `gameDir`→親→APPDATA、`assets` と `versions` の存在で判定）, `--assetIndex`（`versions/<mcVer>/<mcVer>.json` の `assetIndex.id`）, `--uuid` (`User.getProfileId()`), `--accessToken` (`User.getAccessToken()`), `--clientId`/`--xuid`（Optional があれば）, `--versionType`（既定 `release`）。
  - 開発環境（`FabricLoader.isDevelopmentEnvironment()`）、自身が JAR ファイルでない場合、`User`/トークン欠落時はセルフ更新・直接再起動を無効化（従来のページリンク通知へフォールバック）。
- フォールバック自動入室 `ClientAutoJoin`: `autojoin.properties` をクライアント起動後、`TitleScreen` 表示時に 1 回だけ確認（10 分有効、期限切れ・壊れたファイルは削除）。有効ならファイルを削除してから `ConnectScreen.startConnecting(titleScreen, client, ServerAddress.parseString(server), new ServerData(name, server, ServerData.Type.OTHER), false, null)`。既にサーバー接続済みなら何もしない。

### 2.5 HUD・チャット・カウントダウン

- 状態に応じて既存 HUD 通知 1 行を更新（新規 Screen は作らない。既存 `MoneyHudOverlay` の表示枠をそのまま使用）:
  - DL 中: `更新 v0.1.7-S9 → v0.1.8-S9 を準備中… 42%`
  - 準備完了: `更新の準備完了 v0.1.8-S9（チャットで更新）`
  - カウントダウン中: `更新まで あと 4 秒（中止はチャットの[キャンセル]）`
  - エラー: `更新のダウンロードに失敗（ページを開けます）`
- チャット（クリックでクライアント側コマンドを横取り。`ChatScreenMixin.handleComponentClicked` に `ClientUpdateProbe.handleClickCommand` を追加）:
  - 発見時: 従来の通知行＋「バックグラウンドで更新をダウンロードします。」
  - 準備完了時: `[fugu] 更新の準備ができました: [更新して再接続]`（`ClickEvent.RunCommand("/fuguupdate start")`）
  - カウントダウン開始時: `[fugu] 5秒後に更新して再接続します。 [キャンセル]`（`/fuguupdate cancel`）
  - 中止/完了/失敗時の 1 行メッセージ。
- コマンドはクライアント側専用（`/fuguupdate start` / `/fuguupdate cancel` は必ず横取りしサーバーへ送らない）。
- 5 秒カウントダウンは `ClientTickEvents.END_CLIENT_TICK` で進行（`COUNTDOWN_MS = 5000`、1 秒単位表示）。カウントダウン中に切断されたら中止。0 秒時に接続中サーバー・ヘルパー生存・準備完了を再確認し、条件を満たさなければ中止メッセージ。満たせば REJOIN を書き込み、次 tick で `client.stop()`。
- HUD 文言・チャット文言は `ClientUpdateMessages` 等の純関数に寄せて単体テスト可能にする（日本語、既存通知スタイル踏襲）。

### 2.6 セッションロックと安全策

- mod は JOIN 時（または client init 時）に自 PID のロックファイルを作成し、終了時に削除（ベストエフォート）。
- ヘルパーは適用前に生存 PID の同 gameDir セッションが無いか確認。あれば `ready` のまま終了し、次回起動の mod がヘルパーを再起動して引き継ぐ（検証済みキャッシュ再利用）。
- ヘルパーの同時実行は作業ディレクトリの `helper.lock`（FileChannel.tryLock）で単一化。mod はヘルパーがロック競合で終了した場合、状態ファイルを確認して必要なら次 tick で再起動する。
- ログ・state・job に認証情報や起動引数値を出さない。テストでダミートークンがログ/state に現れないことを検証する。

---

## 3. 変更ファイルとレーン分割（Stage 1・ファイル非重複）

| レーン | 担当 | 所有ファイル |
|---|---|---|
| **Lane 1（mod 側セルフ更新・UI/再入室）** | `ember-max` | `fugu-companion-client/src/main/java/dev/fugu/companion/client/update/ClientChannel.java`、新規 `fugu-companion-client/src/main/java/dev/fugu/companion/client/update/SelfUpdatePlan.java`、新規 `fugu-companion-client/src/main/java/dev/fugu/companion/client/update/AutoJoinMarker.java`、対応テスト `fugu-companion-client/src/test/java/.../update/*`、`fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ClientUpdateProbe.java`、新規 `.../client/ClientUpdateManager.java` / `ClientAutoJoin.java` / `ClientUpdateMessages.java`（名称可）、`fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguCompanionClient.java`（最小フックのみ）、`fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/ChatScreenMixin.java`（最小フックのみ）、関連テスト |
| **Lane 2（ヘルパー JVM・純 Java ロジック・テスト）** | `ember-max` | `fugu-companion-fabric/build.gradle.kts`（version `0.1.7-S9` のみ）、新規 `fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/update/**`、新規テスト `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/update/**` |
| **Lane 3（配布マニフェスト・ビルド・文言）** | `ember-max` | `distribution/scripts/build-client-installer.ps1`、`distribution/scripts/test-b277-installer-build.mjs`、`distribution/scripts/test-b221c-installer.mjs`、`distribution/client-installer/README-ja.txt`、`README.txt`、`はじめにお読みください.txt`、`distribution/patchnotes-site/fugu/index.html` |

Lane 1/2 の間は本メモ §2.3 の固定契約（クラス名 `dev.fugu.companion.fabric.update.CompanionUpdateHelper`、job/state properties キー、stdin プロトコル、作業ディレクトリ・ロック・autojoin.properties 形式）で結合する。Lane 3 は独立して実装可能。インターフェース変更が必要なら指揮官へ報告し、計画書を更新してからにする。

---

## 4. テスト・検証計画

1. **Java 単体テスト**
   - `:fugu-companion-client:test`: ClientChannel 新フィールド解析・旧マニフェスト後方互換・SelfUpdatePlan（URL/ホスト/filename/sha/size 上下限・不正値拒否・fabricApi 任意）・AutoJoinMarker（生成/解析/期限/破損）・semver。
   - `:fugu-companion-fabric:test`: ヘルパー純ロジック（job/state Properties、Base64 stdin プロトコル解析・不正拒否、LaunchCommandBuilder の引数組み立て/`-cp` 除外/quickPlay 置換、PatchPlan 検証、PatchApplier の正常/ロールバック/`_removed` 退避、セッションロック判定、URL 検証、秘密非出力）。可能ならヘルパー JVM を一時ディレクトリで実走する統合テスト（HTTP はローカルテスト用フェッチャ注入）。
   - `compileClientBotJava` コンパイル、`:fugu-companion-fabric:jar` 生成物にヘルパークラスが含まれることの確認。
2. **ビルドテスト**
   - `test-b277-installer-build.mjs` / `test-b221c-installer.mjs` 更新: `latest.json` の新フィールド、Companion/Fabric API JAR の `downloads/` 配置と SHA/size 一致、候補/公開/隔離プレビューの検証、既存契約維持。
3. **独立パトロール 4 体**（ember×3＋Savant×1、Read-Only・新規）: Lane 1 / Lane 2 / Lane 3 / 横断契約・秘密非漏洩・保護対象非接触に分割。`P0=0 / P1=0` まで修正・再確認。
4. **ゲーム内表示の証拠**: 可能なら開発環境限定のテスト注入で HUD 通知・チャット更新リンク・5 秒カウントダウンを実クライアント OpenGL で撮影し `docs/audits/` に保存し独立 Visual QA を実施。実ネットワークでの自動更新・直接再起動・自動再入室の完全 E2E は実ランチャー/実ネットワーク依存のため、実機ユーザー確認事項として未検証を明記する（合成テスト・ヘルパー実走で担保した範囲を記録）。
5. **Stage 3（B-277 公開ゲートに同梱）**: main クリーン＋B-221-G2B 統合済みの後、Companion `0.1.7-S9` を含む 1.0.7 を生成・公開。`latest.json` の companion フィールドと `downloads/FuguCompanion-0.1.7-S9.jar`・`fabric-api-...jar` の HTTP/SHA 実測、公開サイト確認。B-277 の Stage 3 手順・完了条件を共有する。

---

## 5. リスク・未解決事項

1. **直接再起動の互換性**: 公式ランチャーの JVM 引数・クラスパス・メインクラスを実行中プロセスから再構成する方式は 26.2 の実クライアントで要実測。失敗時は autojoin マーカー＋公式ランチャーへフォールバックするため、最悪でも「Play 1 回で自動入室」に落ちる。
2. **トークン取扱い**: REJOIN は stdin のみ。ログ・state・job・例外メッセージへ値を出さない。テストでダミートークン非出現を検査する。ディスクへ書かない設計を崩さない。
3. **複数ゲームセッション/早期再起動**: セッションロック＋helper.lock で適用競合を防ぐ。競合時は適用を次回起動へ引き継ぐ。
4. **他レーンの companion ファイルとの競合**: 変更を更新系ファイルに限定する。マージ時に main 側の変更（B-275/B-279/B-281 等）と `FuguCompanionClient.java` / `ChatScreenMixin.java` の競合が起き得るため、Stage 3 取り込み時に最新 main と丁寧に統合する。
5. **旧クライアントからの移行**: 0.1.6-S9 以前は新セルフ更新コードを持たないため、最初の 0.1.7-S9 だけは従来どおりインストーラー/ページ経由。以後の更新が自動化される。
6. **未検証範囲**: 実機の実 .minecraft へのセルフ更新・実サーバーへの自動再入室 E2E はユーザー実機確認事項。検証記録に明記する。
