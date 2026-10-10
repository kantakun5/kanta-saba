# 直接取引 `/trade` スモーク（I-050 / B-050）

更新: 2026-08-22  
プラグイン: `FuguTrade.jar`（`-StageNext`）  
検証ホーム: `C:\Users\12100f\Desktop\26.2`  
本番ホーム: `C:\Users\12100f\Desktop\26.2 - コピー`（**このバッチは検証 PASS まで載せない**）

AH・Jobs 所得税・看板店税・treasury 50/50 は対象外。税は出したコインの **2% FLOOR** を全部 `system:sink`。

## 起動（検証）

```powershell
$env:JAVA_HOME = "C:\fugu-work\tools\jdk-25"
powershell -File "C:\Users\12100f\Desktop\じさく\distribution\scripts\stage-prod-26.2.ps1" -StageS5 -StageS6F -StageNext
```

既定 Target は検証 `Desktop\26.2`。`-StageNext` なしだと `FuguTrade.jar` が消える。`-StageS5` / `-StageS6F` を付けないと JobsBridge / SignShop が消える。Paper **フル再起動**（`/reload` 不可）。

ログに `FuguTrade enabled`。`/menu` に「直接取引」。

検証 boot **PASS（2026-08-22）**: `FuguTrade enabled tax=2% FLOOR windowMs=3000`。本番には未載せ。

## 黄金経路（二人）

1. 双方オンライン。距離・戦闘は問わない。
2. A: `/trade <B>`（または `/menu` → 直接取引 → 頭をクリック）
3. 双方の GUI が開く。左が自分の提示、右が相手（閲覧のみ）。
4. 次の 3 パターンを別々に通す。毎回 `/fugu balance` で金額を見る。

### A. アイテムのみ

土などを自分枠へ置く（インベントリから消えて escrow）。双方「確認する」→ 3 秒待つ → 双方「最終確認」。  
税は **0**。アイテムが入れ替わる。Core の hold は出ない（コイン 0）。

### B. コインのみ

ボタンで金額（+1 / +10 / +100）または「チャットで金額」。例: A が 1.00、B は 0。  
A の税 = 0.02（2% FLOOR）。A のネット 0.98 が B へ。`system:sink` に 0.02。

### C. 混在

アイテム + 双方がコイン。各々が **出した額の 2% FLOOR** を sink。ネットが相手へ。

内容を途中で変えると双方の確認が落ちる。3 秒未満に最終確認はできない。

## 禁止・失敗

- 内容入り `FuguBags` は置けない。空バッグは可。
- 中身ありシュルカー / バンドルは置けない。空は可。
- 相手枠は閲覧のみ（袋を開けない）。
- GUI を閉じても取引は残る。`/trade` で再開。キャンセルは赤いボタン or `/trade cancel`。
- logout しても消金・消アイテムしない。相手がキャンセルすると返る。
- 再起動後は未 settle をキャンセルして返却（自動成立しない）。入りきらない分はログイン時に再試行。
- `/fugu claim` は Core ticket 郵便。取引アイテムの満杯分は `FuguTrade` が保持してログインで渡す（エンチャを落とさないため）。

S6-0 の `/fugu hold|capture|transfer` は管理用のまま。プレイヤー入口ではない。

## 本番

検証で上の黄金経路が PASS してから、jar 手動コピーか `-Target "C:\Users\12100f\Desktop\26.2 - コピー" -StageNext`。**プレイヤー DB は触らない。**
