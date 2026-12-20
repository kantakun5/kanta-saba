Fugu Beta（βテスト専用）ワンクリッククライアント README
====================================================

これは何か
----------
友達みんなで遊ぶβテスト専用環境（Minecraft 26.2 / Fabric）へ、
Install-Beta.bat のダブルクリックだけで安全に入場するための配布パックです。
本番用クライアントインストーラ（knt5.com/#install、本番プロファイル「Fugu」、
本番サーバー atoms-buy.tun.ply.gg）とは別物で、本番環境を一切変更しません。
βサーバー参加には Fugu Companion の導入が必須です（バニラでは参加できません）。
まず「はじめにお読みください.txt」の 5 手順どおりに導入してください。

導入後の姿
----------
- ランチャープロファイル: 「Fugu Beta」（profileId: fugu-beta）
- 専用インスタンスフォルダ: fugu-beta-client（バニラ・本番 Fugu・既存 Fabric とは別）
- メモリ既定: 6GB（プロファイル javaArgs の -Xmx6G）
- 自動登録サーバー: 「Fugu Beta」（mc.knt5.com）、「Fugu Beta LAN」（192.168.11.10）
- 本番更新誘導の遮断: config\fugu-companion\install.properties は初回作成時
  updateCheck=false で、本パックは本番の最新インストーラ確認を行いません。

同梱 Mod 全 12 本と役割
-----------------------
1. Fugu Companion（modId: fugu-companion）
   βサーバー参加必須の専用 Mod。専用画面・HUD・職スキルキー・画像アップロード等。
   ファイル名はビルド時の FuguCompanion-*.jar です。

2. Fabric API（modId: fabric_api、0.156.0+26.2）
   fabric-api-0.156.0+26.2.jar。多くの Fabric Mod が前提とする共通 API。

3. Sodium（modId: sodium、0.9.4+mc26.2）
   sodium-fabric-0.9.4+mc26.2.jar。高性能な描画 Mod。
   ビデオ設定（Sodium 設定）の Voxy タブはここから開きます。

4. YetAnotherConfigLib（modId: yet_another_config_lib_v3、3.9.12+26.2-fabric）
   yet_another_config_lib_v3-3.9.12+26.2-fabric.jar。
   Mod 設定画面を作るための共通ライブラリ。

5. Fabric Language Kotlin（modId: fabric-language-kotlin、1.14.4+kotlin.2.5.0）
   fabric-language-kotlin-1.14.4+kotlin.2.5.0.jar。
   Kotlin 製 Mod を動かすための前提 Mod。

6. Swinging Lanterns（modId: swinginglanterns、26.2-2.1.3）
   swinginglanterns-fabric-26.2-2.1.3.jar。手持ちランタンの見た目・揺れの改善。

7. BetterBoatMovement（modId: bbm、3.2.0-26.1+fabric）
   better-boat-movement-3.2.0-26.1+fabric.jar。ボート操縦の改善。

8. LegacyFreecam（modId: legacyfreecam、2.0.0）
   legacyfreecam-fabric-2.0.0+mc26.2.jar。自由視点カメラ（Freecam）。

9. Not Enough Glints（modId: not_enough_glints、1.5.5）
   NotEnoughGlints-1.5.5-mc26.2-Fabric.jar。エンチャントの光（glint）の見た目調整。

10. Voxy（modId: voxy、0.2.19-beta）
    voxy-0.2.19-beta.jar。遠景 LOD の描画。
    ON/OFF はゲーム内ビデオ設定（Sodium 設定）の Voxy タブでワンクリック切替です。

11. Voxy Server Side（modId: lss、0.24.0）
    voxy-server-side-fabric-0.24.0.jar。
    サーバーの Voxy Server Side が送る遠景 LOD を受け取るクライアント側の相方。

12. fugu-voxy-sodium094-compat（modId: fugu-voxy-sodium094-compat、1.0.0）
    fugu-voxy-sodium094-compat-1.0.0.jar。
    Voxy 0.2.19-beta と Sodium 0.9.4+mc26.2 の互換シム。
    Voxy を使う間は外さないでください。

同梱 config 2 本の役割
----------------------
- config\fabric_loader_dependencies.json
  Fabric Loader の必須依存の上書き定義（Voxy の Sodium 依存範囲や
  Fabric Language Kotlin の Loader 下限など）。
  互換に必須なため、更新時は既存ファイルとの差分をバックアップしてから
  常に最新へ同期します。

- config\voxy-config.json
  Voxy の初期設定（enabled / enable_rendering / ingest_enabled /
  section_render_distance=12.0 等）。
  初回導入時のみ配置し、友達が変えた ON/OFF 等の調整を保持します。
  -OverwriteConfig を付けたときだけ、差分をバックアップして上書きします。

その他の同梱物
--------------
- payload\fabric-installer-1.1.2.jar: Fabric Loader 導入用インストーラ。
- Install-Beta.bat / Clean-BetaMods.bat: 友達向けの入口（ダブルクリック用）。
- Install-FuguBetaClient.ps1 / FuguBetaInstallerCore.ps1: 導入本体。
- messages.ja.json / beta-installer-manifest.json: 表示文と配布マニフェスト。
- LICENSES.txt: 同梱物のライセンス・配布元表記。

更新時の保持ルール
------------------
- 既定では友達の追加 Mod を保持します。パック管理対象 12 本の modId に
  一致する旧 JAR だけを mods\_removed\<日時> へ退避し、新 JAR を配置します。
- voxy-config.json は保持、fabric_loader_dependencies.json は
  差分バックアップのうえ最新同期、servers.dat は既存サーバーを保持しつつ
  βサーバー 2 件を重複なく登録します。
- 既存プロファイルの javaArgs のカスタム JVM 引数は保持しつつ、
  旧い -Xmx だけを -Xmx6G（指定メモリ）へ置換します。
- 起動中プロセスがあるときは確認してから終了します（y / yes / はい の
  明示入力時のみ）。BAT からは強制終了オプションを渡しません。

CLI オプション（Install-FuguBetaClient.ps1）
-------------------------------------------
友達は BAT をダブルクリックするだけでよく、この CLI は原則ホスト向けです。

- -MinecraftDir <パス>
  対象の .minecraft フォルダ。未指定時は %APPDATA%\.minecraft です。
- -MemoryGb <2〜32の整数>
  プロファイルへ設定するメモリ (GB)= -Xmx<N>G。未指定/0 のときは
  マニフェストの memoryGb（既定 6）を採用します。範囲外はエラー終了します。
- -OverwriteConfig
  syncPolicy=if_missing の voxy-config.json も、差分をバックアップして上書きします。
- -WipeExtras
  追加 Mod も含め、対象 mods フォルダの全 JAR を mods\_removed へ退避してから
  管理対象を再配置します。通常の更新では付けないでください。
- -ForceNewInstance
  専用プロファイル「Fugu Beta」を作らず、未使用の fugu-beta-client-N /
  fugu-beta-N / Fugu Beta N を採番して別インスタンスへ導入します。
- -CleanOnly
  管理対象 JAR の退避だけを行います（fugu-beta-client 専用環境のみ対象）。
  -ForceNewInstance とは併用できません。対象がなければプロセス確認なしで終了します。
  Clean-BetaMods.bat は -CleanOnly -SkipDesktopShortcut -SkipLauncherOpen で呼びます。
- -SkipLauncherOpen / -SkipDesktopShortcut
  導入後のランチャー起動とデスクトップショートカット作成を省略します。
- -ForceClose
  起動中確認プロンプトを省略します。ホストの自動化専用で、
  BAT からは絶対に渡しません。友達は使わないでください。

ホスト向けビルドコマンド
------------------------
配布 ZIP（FuguBetaInstaller.zip）の作り方です。出力先は一時フォルダのみです。

  powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\build-beta-client-installer.ps1 -OutputDir <一時出力フォルダ>

主なビルドオプション:
- -OutputDir <パス>（既定: %LOCALAPPDATA%\Temp\opencode\fugu-beta-installer）
- -PackVersion <版数>（既定: 0.1.0-beta.<日付>）
- -MemoryGb <2〜32>（既定 6）
- -SkipBuild（ビルド済み FuguCompanion-*.jar を再利用）
- -SkipDownload（ネットワーク取得禁止。ローカルキャッシュのみ使用）
- -ExcludeVoxy（Voxy 系 3 本と voxy-config.json を外す任意ビルド）
- -CleanOutputDir（許可された一時出力先のみ事前に空にできます）

出力物は -OutputDir 直下の FuguBetaInstaller.zip、
FuguBetaInstaller.zip.sha256、beta-installer-build-summary.json です。
本番側 distribution\client-installer は読み取り専用で一切変更されず、
ビルド前後で全ファイルの SHA-256 不変が検証されます。
本番サーバーフォルダ、検証 slot-1、実ベータ直下、リポジトリ直下への出力は
REFUSAL として拒否されます。

自動テスト
----------
  node distribution\scripts\test-b317-beta-client-installer.mjs

合成 .minecraft フィクスチャのみを使い、実 .minecraft や実ベータ・本番には
触れません。ビルド E2E だけ省略したい場合は環境変数
B317_SKIP_BUILD_E2E=1 を付けて実行してください。

トラブル時
----------
- 起動しないときは Minecraft を完全終了して Clean-BetaMods.bat を実行し、
  そのあと Install-Beta.bat を再実行してください。
- ログは %LOCALAPPDATA%\FuguBetaClient\logs に出ます。
- ライセンスと配布元は LICENSES.txt を参照してください。
