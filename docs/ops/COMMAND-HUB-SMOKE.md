# コマンドハブ（`/menu`）スモーク

更新: 2026-08-21  
プラグイン: `FuguCommandHub.jar`（`-StageNext`）  
前提: Controller `ACTIVE`、Paper **フル再起動**（`/reload` 不可）

## 何をするか

`/menu`（別名 `/fmenu` `/cmds`、Hキー）でチェスト GUI を開き、必須級コマンドを **クリックだけ** で実行する。なお `/hub` は冒険者広場（拠点街、`FuguPlayerUx`）のコマンドであり、このプラグインの `/menu` 別名ではない。広場が無効な環境では `/hub` は `/menu` へフォールバックする。

未導入のプラグインのボタンは出ない。権限が無いボタンも出ない。実処理は従来コマンドと同じ（GUI は入口だけ）。

## 個別コマンドも GUI

引数なしで開く:

| コマンド | GUI |
|----------|-----|
| `/menu` | ハブ（全部） |
| `/fugu` | 残高 / 郵便 / claim / status |
| `/gacha` | 回す・買う・claim・再開・カジノ |
| `/blackjack` | 賭け金 → ヒット/スタンド/ダブル/保険 |
| `/coinflip` | 相手の頭をクリックして挑戦 / 承認拒否 |
| `/trade` | 相手の頭をクリックして直接取引 |
| `/runes` | 攻撃ツリーをクリック解放 |
| `/jobskill` `/jobskill info` | スロット割当と発動（`/js1` `/js2` は従来どおり即発動） |
| `/daily` | お題と受取 |
| `/hud` | 所持金 / ATKDEFREG トグル |
| `/difficulty` | 稼働日と強化％ |
| `/achievements` | カテゴリ別 |
| `/hunt` | 状況・参加・開始・投票 |
| `/coords visibility` | TAB 公開設定 |
| `/shop` `/loginreward` `/onlinebonus` | 既存 GUI のまま |

チャットのまま残す例: `/fugu balance`、`/progress`、`/rtp`、`/daily status`、`/runes unlock ATK01`

## 手順

1. stage:
   ```powershell
   $env:JAVA_HOME = "C:\fugu-work\tools\jdk-25"
   $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
   powershell -File "C:\Users\12100f\Desktop\じさく\distribution\scripts\stage-prod-26.2.ps1" -StageS5 -StageS6F -StageNext
   ```
2. Paper **フル再起動**
3. `/plugins` に `FuguCommandHub` がある
4. `/menu` → ショップ・ガチャ・デイリー・ルーンなどが並ぶ
5. ショップをクリック → 既存 `/shop` GUI
6. ガチャをクリック → `/gacha` メニュー → コインで回す
7. 職スキルをクリック → スロット割当 / 発動
8. 閉じるでインベントリにアイテムが移らない

## PASS

- `/menu` でハブが開く
- クリックが既存コマンドと同じ結果（残高表示、shop オープン、ガチャ開始など）
- GUI アイテムを自分のインベントリに取れない
- `/js1` は GUI を開かず即発動（Companion キー用）
- `/menu` の封筒アイコン: **赤い丸 = まだ受け取っていない郵便がある**（空なら丸なし）。`/fugu` の郵便ボタンも同じ。クライアントは `FuguGachaTickets.zip` を入れる（stage 後に再参加で再送）

## 友達向け一言

**`/menu` と打てば、あとはクリック。**
