Fugu クライアント導入（ワンクリック）
====================================

この鯖への参加には Fugu Companion の導入が必須です（バニラのままでは参加できません）。
専用画面・HUD・職スキルキー・画像アップロードなども Companion が必要です。
https://www.knt5.com/#install から zip を入れ、Install.bat をダブルクリックします。
すでに 26.2 用 Fabric がある場合は、その環境に Companion だけ入れます（キー配置・プロファイルはいじりません）。
ない場合だけ専用プロファイル「Fugu」を作ります。
新しいインストーラーが出るたびに版が上がり、古いとゲーム内で更新を案内します。

手順
----
1. Minecraft Java 版（有料）を入れる
2. Minecraft Launcher を1回起動し、Microsoft アカウントでログインする
3. https://www.knt5.com/#install から zip を入れ、Install.bat をダブルクリックする
4. ランチャーで、今まで使っていた Fabric（または「Fugu」）を選んでプレイ
5. マルチプレイの「Fugu」サーバーに入る
   外から: atoms-buy.tun.ply.gg
   同じ家: 192.168.11.10

注意
----
- すでに Fabric がある場合、キー配置・操作設定・サーバー一覧・プロファイルは維持します
- Fabric がまだない場合だけ専用フォルダ fugu-client を使います（バニラ世界は触りません）
- 導入後にもう一度 Install.bat を実行すると Mod だけ更新できます
- Install.bat は起動中の Minecraft / ランチャーを強制終了してから更新します（未保存ワールド注意）
- 失敗したら Minecraft を完全に終了して再実行してください
- 余分な / 古い jar は削除せず mods\_removed へ退避します
- Fabric 起動で怒られたら Clean-Mods.bat を実行
- ガチャの見た目は鯖が配信します（別途パック導入は不要）

キー（ゲーム内「操作」で変更可）
----
R  職スキルスロット1
G  職スキルスロット2
U  クリップボード画像アップロード

ホスト向け
----
配布 zip の作り方:
  distribution\scripts\build-client-installer.ps1
出力:
  distribution\client-installer\out\FuguClientInstaller.zip
