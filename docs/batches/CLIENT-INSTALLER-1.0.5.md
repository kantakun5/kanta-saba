# インストーラ v1.0.5 梱包

状態: **CLOSED**（2026-09-07）

## ゴール

- 強制終了入りの `Install.bat` を `FuguClientInstaller-1.0.5.zip` にする
- サイト用 `downloads/` と `client/latest.json` を同じ版に揃える

## 非ゴール

- Companion の再コンパイル
- Fabric API の取り直し
- knt5.com への手動デプロイ（ホスト作業）
- キー配置・プロファイルはいじらない

## ロックした判断

- 版はパッチ上げ（1.0.4 → 1.0.5）
- Gradle は回さない（`-SkipBuild -SkipDownload`）
- ノートは「起動中の Minecraft / ランチャーを強制終了してから更新」

## 手順

1. `build-client-installer.ps1 -SkipBuild -SkipDownload -SkipSiteCopy`
2. zip を `patchnotes-site/downloads/` へコピーし `latest.json` を書く
3. zip に `Install-FuguClient.ps1` の強制終了が入っていることを確認

## 完了条件

- [x] `FuguClientInstaller-1.0.5.zip` がある
- [x] `latest.json` が 1.0.5
- [x] STATUS を戻す

## 実装チャットへの依頼文

強制終了入りインストーラを v1.0.5 で梱包してサイト downloads に置く。
