# A — バッグ本番 + ハント本番（工程 15 残り）

> 2026-11-01: B-110でHuntの参加者ゲートを実装。`min-players` は検証1/本番4、22:00自動開始は削除。以下の「3に戻す」「毎日22:00」はB-110で置き換え済み。

状態: **CLOSED**（2026-08-21）  
進捗正本: [STATUS.md](../STATUS.md)  
地図: [progress/ROUTE-VS-NOW.md](../progress/ROUTE-VS-NOW.md)  
スモーク: [ops/BAG-SMOKE.md](../ops/BAG-SMOKE.md) / [ops/HUNT-SMOKE.md](../ops/HUNT-SMOKE.md)

| | パス |
|--|------|
| 検証 | `C:\Users\12100f\Desktop\26.2`（stage 既定） |
| 本番 | `C:\Users\12100f\Desktop\26.2 - コピー` |
| リポジトリ | `C:\Users\12100f\Desktop\じさく` |

## ゴール

1. **I-071 バッグ**を本番に載せる。`FuguBags.jar` が plugins にあり、`/bag` と `/shop` のバッグ枠が動く。
2. **I-065 ハント**を本番で開始できる状態にする。アリーナ設定済み、`/hunt start` が少人数で通る。
3. 書類を「検証のみ」から外す。

## 非ゴール

- バッグ仮価格の正式化、AH、内容入り袋の譲渡
- `min-players` を 3 に戻す（D-034 本仕様。人が増えるまでやらない）
- Mythic / ModelEngine の見た目本実装（`cue-command` は空のまま）
- ルーン他スポーク、ミニオン seller
- D-022、プレイヤー DB / `bags.yml` / `playerdata` のコピー

## ロックした判断

| 項目 | 判断 |
|------|------|
| 人数 | 本番も **`hunt.min-players: 1`**。少人数例外。3 に戻すのは別バッチ |
| バッグデータ | 検証の `plugins/FuguBags/bags.yml` を本番へ **コピーしない**。本番は空から |
| 価格 | `/shop` バッグは仮価格のまま |
| 配備 | 本番は **jar の手動コピー優先**。フル `stage-prod-26.2.ps1` は既定 Target が検証 |
| stage 注意 | **`-StageNext` なしで stage すると** `FuguRpg.jar` / `FuguBags.jar` など StageNext 一式が **削除される**。本番フル stage するなら必ず `-StageNext` と `-Target` を付ける |
| JDK | `C:\fugu-work\tools\jdk-25` |

## 本番に置いたもの（2026-08-21）

- `plugins\FuguBags.jar`（検証と同じビルド。`bags.yml` はコピーしていない。give 後に本番側で COMMON 1件が新規作成された）
- `plugins\FuguRpg.jar`（検証と同じ 184859 バイト。lifetime-xp.yml 等は未変更）
- `plugins\FuguRpg\config.yml` に hunt 節。`min-players: 1`。手動 start 通ったので `scheduled-enabled: true`（ファイル。反映は次再起動）
- `plugins\FuguRpg\hunt-state.yml` アリーナ `world 18000.5, 180, 18000.5`
- 本番ワールドに窪地（床 49、壁 8、中央ゴールド、forceload 16 chunks）
- フル `stage-prod-26.2.ps1` は未使用。プレイヤー DB 未コピー

LIVE: `kantatest` に `/bag give common` → 開く → `/menu` で閉じる。`/hunt start` 1人で `encounter=93fa5ed0 vanilla`。

## 完了条件

- [x] 本番 `plugins\FuguBags.jar` あり。検証の bags.yml が本番に混入していない
- [x] 本番でバッグを 1 個 give して開けて閉じられる
- [x] 本番で `/hunt arena` 済み、`min-players` が 1、`/hunt start` が 1 人で通る
- [x] プレイヤー DB をコピーしていない
- [x] STATUS とこの計画書が CLOSED で一致している
