# チャット入札 `/auction` スモーク（I-050 / B-056）

更新: 2026-10-10  
プラグイン: `FuguAuction.jar`（`-StageNext`）  
検証ホーム: `C:\Users\12100f\Desktop\26.2`  
本番ホーム: `C:\Users\12100f\Desktop\26.2 - コピー`（**このバッチは未載せ**）

BIN GUI・`/ah`・製品 Bridge・Jobs 税・treasury は対象外。税は落札額の **2% FLOOR** を `system:sink`。

## 起動（検証）

```powershell
$env:JAVA_HOME = "C:\fugu-work\tools\jdk-25"
$env:GRADLE_USER_HOME = "C:\gradle-home-fugu"
powershell -File "C:\Users\12100f\Desktop\じさく\distribution\scripts\stage-prod-26.2.ps1" -StageNext
```

既定 Target は検証 `Desktop\26.2`。`-StageNext` なしだと `FuguAuction.jar` が消える。Paper **フル再起動**（`/reload` 不可）。

ログに `FuguAuction enabled tax=2% FLOOR announceSec=120 bidSec=120`。`/menu` に「オークション」。

ライブテストは告知 20 秒・入札 70 秒（`distribution/live-test/overlays/auction-short.yml`）。実行後に config はバイト一致で戻る。

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 -Scenario auction -Stage
```

検証ライブ **2 連続 PASS（2026-10-10）**:

- `distribution/spikes/evidence/live-test/20261010-172252-auction.json`
- `distribution/spikes/evidence/live-test/20261010-172942-auction.json`

## 黄金経路

1. 手に 1 スタック。`/auction sell 10`（正の整数コイン）。即 escrow。全体チャットに告知と緑の `[参加]`。
2. 参加者は `[参加]` か `/auction join`。出品者は参加できない。告知中に切れても資格は残る。
3. 開始後、参加者の正の整数チャットだけが入札。非参加者の数字は通常チャット。最低額より低い整数はチャットから消え、私人に拒否。
4. 出し抜かれると仮押さえが戻る。同じ人が上げるときも、残高は最新の入札額だけ減る。
5. 残り 10 秒以内の有効入札で +15 秒。上限なし。
6. 落札: 税 2% FLOOR が sink、ネットが出品者へ、アイテムが落札者へ。例: 5 コインなら税 0.1、出品者へ 4.9。
7. 入札がなければアイテムは出品者へ戻る。告知中だけ `/auction cancel`。

0.5 秒以内の再入札は無視する。ライブの chat spam は 10 秒なので、連打は `AuctionLogicTest` で見る。

## 禁止・失敗

- 内容入り `FuguBags` は出品できない。空バッグは可。
- 中身ありシュルカー / バンドルは出品できない。空は可。
- 同時に 1 件だけ。
- 再起動: 期限が過ぎていて最高入札の hold があるときだけ 1 回 settle。それ以外の未了は cancel して hold を返し、アイテムを戻す。
- `/fugu claim` は Core ticket 郵便。オークションの入りきらない分は `plugins/FuguAuction/pending-items.yml` が保持し、ログインで渡す（エンチャを落とさないため）。

## 本番

検証 PASS 済み。本番へ載せるときは jar 手動コピーか `-Target "C:\Users\12100f\Desktop\26.2 - コピー" -StageNext`。**このバッチでは載せていない。プレイヤー DB は触らない。**
