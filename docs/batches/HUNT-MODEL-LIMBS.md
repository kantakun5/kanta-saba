# ハント 四肢が離れる

状態: **CLOSED**（2026-09-01）検証 LIVE。

## ゴール

検証のチョガス（とニッキルム）で、手足が胴から離れない。

## 非ゴール

- 本番 `26.2 - コピー`
- 新しい bbmodel / idle クリップ
- ニッキルム削除
- min-players を 3 に戻す
- プレイヤー DB
- 撃破クリップ `defeat`

## ロックした判断

- 原因はメッシュ欠損ではなく BetterModel の item display。チョガスはボーン約 181、ニッキルムは約 22。束ね 16 だと手足のパケットが遅れる
- 検証 BetterModel `packet-bundling-size: 0`
- 装着時 `sightTrace=false`、display `moveDuration(0)`
- 戦闘クリップは play-once + `override=true`（walk と二重に位置を足さない）
- 瞬移の直前に同じ snap。クリップなしのまま
- 検証 jar と検証 BetterModel config のみ

## 手順

1. `HuntBetterModel` 装着・再生・瞬移 snap
2. 検証 `plugins/BetterModel/config.yml` の bundling
3. `:fugu-rpg:test` `:fugu-rpg:jar` → 検証再起動
4. `/hunt start` でチョガスを遠距離から瞬移させる

## 完了条件

- [x] チョガスの四肢が胴から飛び離れない
- [x] ニッキルムも同様（同じ装着・snap）
- [x] 本番未変更
- [x] プレイヤー DB 未コピー

## 実装チャットへの依頼文

閉じた。
