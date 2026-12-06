Fugu クライアント導入（ワンクリック）
====================================

Fugu はバニラのままでも遊べます（通常プレイ・ショップ・ガチャ・レイド・デスキープ・ペットなど）。
このインストーラー（Companion）を入れると、次の機能が増えます。
  音楽ジュークボックス / チャット画像共有 / 残高・スロット HUD /
  職スキルやジュークボックスのキー操作 / 視野効果・低モーション

https://www.knt5.com/#install から zip を入れ、Install.bat をダブルクリックします。
すでに 26.2 用 Fabric がある場合は、その環境に Companion だけ入れます（キー配置・プロファイルはいじりません）。
ない場合だけ専用プロファイル「Fugu」を作ります。
インストーラーは版が上がるので、古いとゲーム内で更新を案内します。

参加前チェック（3つ）
----
1. ホストに Minecraft 名を伝えて、ホワイトリストへ追加してもらう
2. 最新のインストーラーを入れる（推奨・任意）
3. Discord サーバー（ホストに案内されたもの）へ参加し、
   初入室から 300 秒（5分）以内にゲーム内で /discord link を実行する

手順
----
1. Minecraft Java 版（有料）を入れる
2. Minecraft Launcher を1回起動し、Microsoft アカウントでログインする
3. https://www.knt5.com/#install から zip を入れ、Install.bat をダブルクリックする
4. ランチャーで、今まで使っていた Fabric（または「Fugu」）を選んでプレイ
5. マルチプレイの「Fugu」サーバーに入る
   外から: atoms-buy.tun.ply.gg
   同じ家: 192.168.11.10

入ったら最初に
----
- /discord link    Discord 連携（初入室から 300 秒以内）
- /fugu packs      リソースパック（ガチャチケットの見た目）を確認・再適用
- /menu            コマンド一覧

注意
----
- すでに Fabric がある場合、キー配置・操作設定・サーバー一覧・プロファイルは維持します
- Fabric がまだない場合だけ専用フォルダ fugu-client を使います（バニラ世界は触りません）
- 導入後にもう一度 Install.bat を実行すると Mod だけ更新できます
- Install.bat は起動中の Minecraft / ランチャーを強制終了してから更新します（未保存ワールド注意）
- 失敗したら Minecraft を完全に終了して再実行してください
- 余分な / 古い jar は削除せず mods\_removed へ退避します
- 入っている Companion が同梱版より新しいときは、Install.bat も Clean-Mods.bat も
  古い版へ勝手に戻しません（ダウングレード防止）。戻すときだけ、Install-FuguClient.ps1 に
  -AllowDowngrade を付けて実行します
- Fabric 起動で怒られたら Clean-Mods.bat を実行（新しい Companion は退避しません）
- ガチャの見た目は鯖が配信します。反映されないときは /fugu packs

キー（ゲーム内「操作」で変更可。Companion を入れた人だけ）
----
R       職スキル 1
G       職スキル 2
J       画像ファイルを送る
U       クリップボードの画像を送る
K / M / [ / ] / - / =   ジュークボックス（再生/停止・曲送り・音量など）
F8      視野（FOV）効果の切り替え
F9      低モーション（画面の揺れを減らす）

新しめの遊び
----
/raid               モジュール式レイド
/jb                 音楽ジュークボックス
/deathkeep upgrade  デスキープの永久強化
/pet upgrade        ペットの装備・永久強化・自動アイテム拾得
/class              戦闘職（Hunter）
/skillforge         スキル鍛冶（強化・進化・分解）
/fugu mailbox       郵便の一覧
/fugu claim         郵便を受け取る
固有トレーダー 8 人（それぞれ別の品揃え）

ホスト向け
----
配布 zip の作り方:
  distribution\scripts\build-client-installer.ps1
出力:
  distribution\client-installer\out\FuguClientInstaller.zip
