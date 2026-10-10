# ハント nikillum 豪華エフェクト

状態: **CLOSED（目視残: VISUAL-CHECKS）**（2026-10-10）

## ゴール

検証の 4 技・眷属・激怒・出現が、判定はそのままでパーティクルと音だけバカみたいに豪華。

## 非ゴール

- 本番 `26.2 - コピー`
- ダメージ・半径・予告秒数・職スキルの変更
- 地形破壊・本物の雷ダメージ
- 新しい攻撃技
- min-players を 3 に戻す
- プレイヤー DB

## ロックした判断

- 演出は Fugu 側（`HuntFx`）。BetterModel クリップは触らない
- 予告円のタイミングと impact コールバックは今のまま。見た目の層だけ足す
- ブロックは壊さない。`strikeLightningEffect` は見た目のみ
- 検証 jar のみ
- Paper 26 の `Particle.FLASH` は `Color` 必須。欠けていると `/hunt start` が例外で途中の FX が全部落ちる。`HuntFx.burst` は SlotFx と同じくデータ型を見て、投げない

## 手順

1. `HuntFx` に出現／のこぎり／回転／ビーム／コンボ／衝撃／眷属／激怒を集約
2. `HuntBossKit` / `HuntTelegraph` / スポーンから呼ぶ
3. `:fugu-rpg:test` `:fugu-rpg:jar` → 検証。Paper 再起動

## 完了条件

- [ ] 検証で 4 技の予告と着弾が今より派手（目視: [VISUAL-CHECKS](../ops/VISUAL-CHECKS.md)）
- [x] 判定・回避の読みは変わらない（ライブテスト 2026-10-10 `20261010-155129-hunt-nikillum.json`, `20261010-155404-hunt-nikillum.json`）
- [x] 本番未変更（2026-10-10 読み取り。FuguRpg.jar / config.yml / hunt-state.yml の SHA-256 は 2026-08-21 のまま）
- [x] プレイヤー DB 未コピー

## 実装チャットへの依頼文

`docs/batches/HUNT-NIKILLUM-FX.md` をやれ。
