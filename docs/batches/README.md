# 作業計画書（batches）

実装チャットに渡す計画の置き場。Cursor `.cursor/plans/` は正本にしない。

## ファイル名

`{層}-{短い題}.md`  
例: `A-15-BAGS-HUNT.md`（STATUS 残件 A、工程 15）

## 必須セクション

1. **状態** — `計画` / `実装中` / `CLOSED`
2. **ゴール / 非ゴール**
3. **ロックした判断**（このバッチで変えないこと）
4. **手順**（検証 → 本番の順。プレイヤー DB を触らない）
5. **完了条件**
6. **実装チャットへの依頼文**（次チャットの最初のメッセージに使える）

閉じたら STATUS を更新し、このファイルは追記のみ。

AH spike: [B-055-AUCTION-SPIKE.md](B-055-AUCTION-SPIKE.md) **CLOSED Fallback**。`/trade` は [B-050-TRADE.md](B-050-TRADE.md) CLOSED。いま渡す計画は STATUS の「いまの実装バッチ」。
