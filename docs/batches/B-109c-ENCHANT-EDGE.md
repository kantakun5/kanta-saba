# B-109c — エンチャントの残り・クラフト・落下・乗り物

状態: **CLOSED**（2026-10-29 ユーザー確認済み）  
親: B-109 / B-109b。扉・2ブロック植物・階段・壺・書見台は B-109b で修正済み。本番は触らない。

## 直すこと

### 1. エンチャント真レベルの複数保持

- 現在 `EnchantTrueLevels` は1アイテムに1エンチャント分の真レベルしか保存できない
- `fugu:enchant_true_<enchant>` をエンチャントごとに保存
- 旧 `enchant_true_level` / `enchant_true_key` も読み取り互換
- クラフトで255超えを保持できるようにする

### 2. クラフトへのエンチャント引き継ぎ

- 素材のエンチャントを完成品へ合算（同じエンチャントはレベル加算）
- 255超えも真レベルで保持
- 呪いも保持
- `fugu-enchant-bridge` の `PrepareItemCraftEvent` でプレビュー結果へ適用
- `fugu-crafting` の `CraftListener` は、装備の単品/シフト一括でもプレビュー結果を clone してエンチャントを残す
- 既に完成品に付いているエンチャントも合算

### 3. ボート・トロッコ

- `EntityPlaceEvent` で元アイテムをエンティティPDCに保存
- `VehicleDestroyEvent` をキャンセルして手動で復元アイテムをドロップ
- チェスト付きは中身も返す
- 再起動をまたいでPDCで保持

### 4. サンゴ

- `BlockFadeEvent` でスナップショットをドロップしない
- 死んだサンゴ（同じ位置）にスナップショットを残す
- 死んだサンゴを壊した時に元のエンチャント品を返す
- 空気/液体になる場合だけ復元

### 5. 落下砂・砂利・コンクリートパウダー

- `FallingBlock` エンティティにスナップショットを移す
- 着地先のブロックへスナップショットを引き継ぐ
- 着地できず消えた場合はエンチャント品をドロップ
- `onPhysics` は落下素材では復元しない（二重取り防止）

### 6. エンチャント土＋クワ

- `BlockPlaceEvent` のスナップショットは「手に持っているのがブロック」の時だけ
- 耕地化・踏み潰しで既存スナップショットを消さない
- `InfinityItemListener` も同じガード

### 7. 食べ物・ポーションの常時エンチャント

- 食べた/飲んだアイテムのエンチャントを Player PDC に保存
- 同じエンチャントは合算
- **全エンチャント効果**を既存の効果計算に合流
- 死んだら全消去
- ログアウト・再起動をまたいで保持
- 呪いはアイテム用なのでプレイヤー効果はなし

## 実装状況（2026-10-25）

- `EnchantTrueLevels`: エンチャントごとの `fugu:enchant_true_<key>` を追加。旧 `enchant_true_level` / `enchant_true_key` は読み取り互換として残す。
- `CraftEnchantMath` / `CraftEnchantListener`: `PrepareItemCraftEvent` で素材のエンチャントを合算。`EnchantLoreService` で表示を更新。255超えは真レベルPDC、呪いも合算。
- `CraftListener`（fugu-crafting）: 装備の単品・シフト一括でプレビュー結果を clone するように変更。
- `PlacedVehicleSnapshotListener`: `EntityPlaceEvent` でボート/トロッコの元アイテムをエンティティPDCへ。`VehicleDestroyEvent` をキャンセルして復元アイテムをドロップ。チェスト付きの中身はバニラの `dropContents()` に任せる（手動でドロップすると二重になるため）。TNTトロッコは対象外。
- `PlacedEnchantSnapshotListener`:
  - `BlockPlaceEvent` は「手がブロックアイテム」の時だけスナップショット。耕地化・斧の皮むきで上書きしない。
  - サンゴの `BlockFadeEvent` はスナップショットを残し、死んだサンゴを壊した時に返す。
  - 落下素材は `FallingBlock` のPDCへ移し、`EntityChangeBlockEvent` で着地先へ引き継ぐ。着地できず消えた時は `EntityRemoveEvent` / `EntityDropItemEvent` で返す。`setDropItem(false)` でバニラ砂を抑止。
- `InfinityItemListener`: ブロックアイテム以外（クワ等）では Infinity の置き直しをしない。
- `ConsumedEnchantStore` / `ConsumedEnchantListener`: `PlayerItemConsumeEvent` で全エンチャントをPlayer PDCへ。`EnchantHands` の `mainOffProduct` / `mainOffMax` / `mainOffSum` に合流。Thorns は個別加算。死亡で全消去。ログアウト・再起動はPDCで維持。
- `BindingDeaths.stripBinding`: エンチャント別の真レベルキーも一緒に削除（付け替え後に呪いが残らないように）。
- 単体テスト: `CraftEnchantMathTest`、`PlacedEnchantSnapshotListenerTest` を追加。`fugu-enchant-bridge:test` / `fugu-crafting:test` PASS。
- 検証サーバー `C:\Users\12100f\Desktop\26.2` へ stage 済み（`-SkipBuild`、ローカル preflight PASS）。Paper 起動 `Done`。

## 検証

- `./gradlew test`
- `:fugu-enchant-bridge:test` / `:fugu-crafting:test` / `:fugu-gacha:test`
- 実クライアント:
  - エンチャント付きボート/トロッコを壊す → 1個復元
  - サンゴを死なせる → 死んだサンゴを壊すと元のエンチャント品、バニラブロックなし
  - 砂を落とす → 着地先を壊すと元のエンチャント品、バニラ砂なし
  - エンチャント土を耕す→踏む→壊す → 土1個、クワ増えない
  - 効率II + 効率III → 効率V
  - 255超えのクラフト → 真レベル保持
  - エンチャント付きパンを食べる → 効果が死ぬまで、死亡で消える
- `security-smoke.ps1` 回帰
