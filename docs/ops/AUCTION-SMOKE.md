# チャット入札 `/auction` スモーク（I-050 / B-056 / B-057）

更新: 2026-10-10  
プラグイン: `FuguAuction.jar`（`-StageNext`）  
検証ホーム: `C:\Users\12100f\Desktop\26.2`  
本番ホーム: `C:\Users\12100f\Desktop\26.2 - コピー`（**未載せ**）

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

表示の手直し（B-057）後の検証ライブ **2 連続 PASS（2026-10-10）**:

- `distribution/spikes/evidence/live-test/20261010-190359-auction.json`
- `distribution/spikes/evidence/live-test/20261010-191113-auction.json`

B-056 の初回 PASS は `20261010-172252-auction.json` と `20261010-172942-auction.json`。

## 黄金経路

1. 手に 1 スタック。`/auction sell 10`（半角の正の整数）。即 escrow。全体は太字 GOLD の `[オークション]`。品名はクライアントの翻訳（カスタム名があればそれ）。`[参加する]` は AQUA 下線。ホバーは「クリックで参加。開始後は半角数字で入札」。クリックは `auction join`（先頭スラッシュなし。26.1 クライアントはスラッシュがあれば外してコマンドとして送る）。
2. 参加者はボタンか `/auction join`。出品者は参加できない。告知中に切れても資格は残る。
3. 開始後、参加者の半角整数だけが入札。`2.5` や `1,000` は全体に出さず、本人に「半角数字だけで入札」。非参加者の数字は通常チャットのまま、そのオークションで 1 回だけ「入札は参加者だけです」。
4. 出し抜かれると、抜いた人の名前と戻した額を本人に伝える。同じ人が上げるときも、残高は最新の入札額だけ減る。
5. 残り 10 秒以内の有効入札で +15 秒。その最高値行の末尾に `+15秒延長`。全体の最高値は最大 3 秒に 1 回。ボスバーは入札中だけ。
6. 落札: 税 2% FLOOR が sink、ネットが出品者へ、アイテムが落札者へ。例: 5 コインなら表示は税 `0.10（2%）`、出品者へ `4.90コイン`。ログは `taxMinor=10` `netMinor=490`。落札者には「インベントリに入れました」。
7. 入札がなければ「入札なし」で出品者へ戻る。告知中だけ `/auction cancel`（「出品を取り消しました」）。

0.5 秒以内の再入札は無視し、本人に「連打は無視しました」。ライブの chat spam は 10 秒なので、連打自体は `AuctionLogicTest` で見る。

## 禁止・失敗

- 内容入り `FuguBags` は出品できない。空バッグは可。
- 中身ありシュルカー / バンドルは出品できない。空は可。
- 同時に 1 件だけ。
- 再起動: 期限が過ぎていて最高入札の hold があるときだけ 1 回 settle。それ以外の未了は cancel して hold を返し、アイテムを戻す。
- `/fugu claim` は Core ticket 郵便。オークションの入りきらない分は `plugins/FuguAuction/pending-items.yml` が保持し、ログインで渡す（エンチャを落とさないため）。

## 本番

検証 PASS 済み。本番へ載せるときは jar 手動コピーか `-Target "C:\Users\12100f\Desktop\26.2 - コピー" -StageNext`。**このバッチでは載せていない。プレイヤー DB は触らない。**
