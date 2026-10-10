# ハント nikillum 待機・歩行

状態: **CLOSED**（2026-08-27）検証 LIVE。

## ゴール

検証のニッキルムが、止まっているときは待機、歩いているときは歩行クリップをループする。4技の cue 再生は今のまま。

## 非ゴール

- 本番 `26.2 - コピー`
- 新しい攻撃技・判定・予告
- spawn / death / jump クリップ
- min-players を 3 に戻す
- プレイヤー DB

## ロックした判断

- クリップ名は BetterModel 組み込みの `idle` と `walk`（自動切替）
- 正本は `distribution/hunt-models/nikillum (2).bbmodel`。配備は検証 `plugins/BetterModel/models/nikillum.bbmodel`
- 戦闘 4 クリップは触らない。play-once のあと idle/walk に戻る（BetterModel 既定）
- 見た目だけ。Fugu の HuntBossKit は変えない
- ループは loop。巨大ゾンビ級スケールのまま

## 手順

1. 既存ボーン名を bbmodel から読む
2. `idle`（呼吸・重心）と `walk`（脚の周期）を追加
3. 正本と検証 `models/nikillum.bbmodel` を同じにする
4. Paper 再起動（BetterModel がパックを作り直す）。戦闘コードは触らない

kantatest が `/hunt start` → 第2・激怒・撃破まで。待機・歩行は「かなり良かった」。

## 完了条件

- [x] 検証で停止中に待機がループする
- [x] 歩いているときに歩行が出る
- [x] 4技クリップが壊れていない
- [x] 本番未変更
- [x] プレイヤー DB 未コピー

## 実装チャットへの依頼文

閉じた。
