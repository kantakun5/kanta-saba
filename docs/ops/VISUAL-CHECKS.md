# ハント目視

自動テストでは判定しない。検証 `C:\Users\12100f\Desktop\26.2` に入って見る。本番 `26.2 - コピー` は触らない。

アリーナは `18000.5 180 18000.5`（`plugins/FuguRpg/hunt-state.yml`）。検証の `hunt.min-players` は 1。`/hunt start` はチョガス、`/hunt start nikillum` はニッキルム。

## チョガスが静止で T ポーズにならない

- どこ: 検証で `/hunt start`
- 何を: 出現したモデルの腕が、横に伸びた T ポーズのまま固まっていないこと
- 何秒: 出現から最初の技が始まるまで。最初の技は開始からおおよそ 4 秒なので、そのあいだ約 5 秒見る

残: [HUNT-CHOGATH](../batches/HUNT-CHOGATH.md)

## のこぎりの 2 振りが 2 回の動きに見える

- どこ: 検証で `/hunt start nikillum`。ボスの近く
- 何を: 1 回ののこぎりで、振りが 2 回に分かれて見えること。判定の時刻は 0.5 秒と 1.25 秒
- 何秒: その 1 技の約 2 秒

残: [HUNT-COMBAT-ALIGN](../batches/HUNT-COMBAT-ALIGN.md)

## ニッキルムの予告と着弾が派手に見える

- どこ: 検証で `/hunt start nikillum`
- 何を: のこぎり、回転、ビーム、コンボの予告と着弾が、パーティクルと音で読めること
- 何秒: 各技を 1 回ずつ。1 技あたり数秒

残: [HUNT-NIKILLUM-FX](../batches/HUNT-NIKILLUM-FX.md)
