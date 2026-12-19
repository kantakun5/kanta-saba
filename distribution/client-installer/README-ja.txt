Fugu クライアント導入（ワンクリック）
====================================

この鯖への参加には Fugu Companion の導入が必須です（バニラのままでは参加できません）。
専用画面・HUD・職スキルキー・画像アップロードなども Companion が必要です。
https://www.knt5.com/#install から zip を入れ、Install.bat をダブルクリックします。
すでに Minecraft 26.2 用かつ Fabric Loader 0.19.3 以上の Fabric がある場合は、その環境に Companion だけ入れます（キー配置・プロファイルはいじりません）。
条件に合う Fabric がない場合だけ専用プロファイル「Fugu」を作ります。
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
- すでに Fabric がある場合、キー配置・操作設定・サーバー一覧・プロファイルは維持します。再利用できるのは Minecraft 26.2 用かつ Fabric Loader 0.19.3 以上の Fabric です（条件に合わない場合は専用プロファイル「Fugu」を作ります）
- 条件に合う Fabric がない場合だけ専用フォルダ fugu-client（既に使われている場合は fugu-client-2 など）を使います（バニラ世界は触りません）。新しい専用環境を作るときは、標準の .minecraft/mods は変更しません（警告のみ表示します）
- Minecraft / ランチャーが起動中なら、プロセス一覧と「未保存のワールドが消える可能性があります」という注意を表示し、終了してよいか確認します。そのまま Enter（既定）や n では中止され、ファイルは変更されません。終了してよい場合だけ y を入力してください
- 自分で追加した MOD は残します。退避するのは Fugu Companion / Fabric API の古い jar だけです（mod id で判定し、削除せず mods\_removed へ退避します）。すべての jar を退避するのは -WipeExtras を明示指定したときだけです
- 同名の古い jar がある場合は内容を確認し、まず mods\_removed\<世代> へバックアップしてから更新します。失敗した場合は元のファイルへ戻すようロールバックし、戻せない場合は控えの場所を表示します
- 導入後にもう一度 Install.bat を実行すると Mod だけ更新できます。途中で失敗しても再実行すれば、同じ専用プロファイルの作成から再開します
- 失敗したら Minecraft を完全に終了して再実行してください。実行ログは、保存できた場合に %LOCALAPPDATA%\FuguClient\logs\ へ保存されます。失敗時は画面にログパスが表示されます
- Clean-Mods.bat は Fugu 専用プロファイル／専用フォルダだけを対象にします。追加した MOD は残し、掃除するものが無ければゲームは終了しません。Fabric 起動で怒られたら実行してください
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
