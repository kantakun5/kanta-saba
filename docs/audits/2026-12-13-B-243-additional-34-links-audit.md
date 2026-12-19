# B-243 追加候補 34 件 Modrinth 26.2 適合・Fugu 競合診断レポート

- **診断日**: 2026-12-13（Modrinth API v2 実測）
- **対象環境**: Paper `26.2-87` ＋ Fabric `26.2`（`FuguCompanion` 必須運用）
- **前提リスト**: [2026-12-13-B-243-selected-scope-and-links.md](2026-12-13-B-243-selected-scope-and-links.md)

---

## 運用ルール追加（確定・全 Wave 厳守）

- **パトロール分割・並列・軽量化ルール**:
  1. パトロールは **対象バッチ／モジュール単位に分割し、複数体を並列で呼ぶ**。
  2. **1 体のパトロールにリポジトリ全体や複数バッチをまとめて任せない**。
  3. 確認範囲は **変更ファイルと関連する設計書の該当節に限定** し、毎回の全走査は禁止。
  4. ルーチンの差分チェックは **effort を落として（`medium` / `high`）** 呼び、**`xhigh` は難所の再検査専用** とする。

---

## サマリー（34 件の分類結果）

| 区分 | 件数 | 内訳 |
|---|---:|---|
| **A. そのまま Paper 26.2 導入おすすめ（安全・低競合）** | 11 | `Universal Cutter` / `Leash Fences` / `No Enderman Grief` / `Sleep`（※`fugu-qol`重複削減） / `FarmAssistReboot`（※`fugu-qol`重複削減） / `BigDoors` / `Custom Breed Cooldown` / `Slumber` / `Open Inventory` / `BetterStructures` / `No Locator Bar` |
| **B. 導入可・ただし厳格な設定/競合検証が必須** | 7 | `ChestSorter` / `SimpleCarryOn` / `NotEnoughGlints` / `MyFurniture`（+SCore/RP） / `SignManager` / `ChunkLoader` / `Bigger Stack Size`（+`lib-5555ff`・トーテム/霊薬除外必須） |
| **C. クライアント Fabric Mod 併用枠（26.2 対応あり）** | 4 | `Swinging Lanterns` / `Freecam (Fair Play)` / `Voxy Server Side`（+`Voxy`） / `Better Boat Movement`（+YACL/Kotlin） |
| **D. 26.2 非対応 → 代替リンク or `fugu-qol` 再構築** | 4 | `WorldEdit Selection Viewer`（→WESV/WorldEditDisplay） / `Stop Drop N Roll`（→`fugu-qol`再構築） / `LightningMod`（→`fugu-qol`再構築） / `EnderVault`（→代替 or `FuguBags`維持） |
| **E. 高リスク / 重複 / 全面競合のため見送り推奨** | 8 | `LogBlock`（CoreProtect重複） / `zAuctionHouse`（FuguAuction重複） / `CollisionDisabler`（TAB設定で十分） / `Transfer Pet`（FuguペットDB破損リスク） / `No Build Limit`（Y=2032 不可逆・高メモリ） / `AdvancedReplay`（ProtocolLib必須・重） / `Realistic Survival`（26.2非対応＆全面衝突） / `LagAssist`（26.2非対応＆spark内蔵） |

---

## 全 34 件 詳細診断テーブル

| # | 名称 (ID) | 26.2 Paper 版 | クライアント / 依存 | Fugu 競合・注意点 | 判定・推奨 |
|---:|---|---|---|---|---|
| 1 | **Open Inventory** (`CJ1sB5q4`) | [1.5.1](https://modrinth.com/plugin/open-inventory/version/ArAMvcKT) (`Open-inv-1.5.1.jar`) | 不要 | `AxInventoryRestore` と復元機能は一部重複するが、リアルタイム閲覧/編集管理ツールとして有用（FuguBags 外のバニラ枠対象） | **A. 導入OK**（管理用） |
| 2 | **LogBlock** (`5EtGIMjO`) | [1.0.6](https://modrinth.com/plugin/logblock/version/vzbpJiuM) (`logblock-1.0.6.jar`) | 不要 | 選定済み **`CoreProtect 25.0` と機能完全重複**。二重 DB 書込で I/O 負荷のみ増加 | **E. 見送り推奨**（CoreProtect 統一） |
| 3 | **EnderVault** (`gIThuFBu`) | **非対応**（最新 `0.2.0-beta` 1.21.9 止まり） | 不要 | `FuguBags` と収納枠が重複。エンチェス 54 枠拡張が要る場合の 26.2 代替: [Double-Enderchest](https://modrinth.com/plugin/double-enderchest) / [Simple Enderchest](https://modrinth.com/plugin/simple-enderchest) | **D. 非対応**（FuguBags 維持 or 代替） |
| 4 | **SignManager** (`Y2CXVODw`) | [1.0.1](https://modrinth.com/plugin/signmanager/version/QkTdWuj9) (`SignManager-1.0.1.jar`) | 不要 | **`FuguSignShop` の `[shop]` 看板と干渉しないか検証必須**。コマンド看板作成は OP/管理者限定必須 | **B. 要検証導入**（権限限定） |
| 5 | **CollisionDisabler** (`p3ScVWQI`) | [1.2](https://modrinth.com/plugin/collisiondisabler/version/KJqAhhf2) (`CollisionDisabler-1.2.jar`) | 不要 | Scoreboard Team 競合リスク。導入済み **`TAB` の `disable-collision: true` 設定で JAR なし実現可能** | **E. JAR不要**（TAB 設定推奨） |
| 6 | **Swinging Lanterns** (`3IOcW74j`) | [1.0.1](https://modrinth.com/plugin/swinging-lanterns/version/F5D4RTtN) (`swinginglanterns-paper-1.0.1.jar`) | **Fabric 26.2 必須**: [26.2-2.1.3](https://modrinth.com/mod/swinging-lanterns/version/amQceaOR) | ランタン物理演出の本体はクライアント Mod。Fugu Companion 配布パックへ追加するなら全員で体験可能 | **C. クライアント併用** |
| 7 | **Voxy Server Side** (`84zcagOb`) | [0.24.0](https://modrinth.com/plugin/voxy-server-side/version/YhPamMY9) (`voxy-server-side-paper.jar`) | **Fabric 26.2 必須**: [Voxy 0.2.19-beta](https://modrinth.com/mod/voxy/version/LzyXnE51) | 超遠景 LOD 配信。サーバー側 LOD キャッシュ容量/帯域＆クライアント GPU 負荷確認（任意クライアント Mod 運用も可） | **C. クライアント併用**（帯域検証） |
| 8 | **No Enderman Grief** (`ss02V75k`) | [v3.1.2](https://modrinth.com/plugin/no-enderman-grief/version/SNXJs8aB) (`no-enderman-grief-v3.1.2-paper.jar`) | 任意: `lib-5555ff` | 超軽量・安全（外部導入でも `fugu-qol` 5行内蔵でも可） | **A. 導入おすすめ** |
| 9 | **Freecam (Fair Play)** (`tWqI1yhH`) | [2.0.0](https://modrinth.com/plugin/legacyfreecam/version/gH2NxG51) (`legacyfreecam-paper-2.0.0.jar`) | **Fabric 26.2 必須**: [2.0.0+mc26.2](https://modrinth.com/mod/legacyfreecam/version/tW7bXP7o) | Paper 版は不正機能（貫通・透視等）を禁止するサーバーポリシー制御。本体はクライアント Mod | **C. クライアント併用** |
| 10 | **Sleep** (`WTzuSu8P`) | [v4.5.1](https://modrinth.com/plugin/sleep/version/N031woYg) (`sleep-v4.5.1-paper.jar`) | 任意: `lib-5555ff` | **前回計画の `fugu-qol` Sleep 演出と重複** → 本家採用で `fugu-qol` 側から重複削除できて工数短縮 | **A. 導入おすすめ**（重複削減） |
| 11 | **Bigger Stack Size** (`sypq9eA6`) | [v2.8.0](https://modrinth.com/plugin/bigger-stack-size/version/Md1Va2Hx) (`bigger-stack-size-v2.8.0-paper.jar`) | **必須**: [5555ff-lib v1.4.1](https://modrinth.com/plugin/lib-5555ff/version/eXu2I7pp) | **既定でトーテム・ポーション・エンチャント本・シュルカーも 64 スタック化** → `FuguCombat`/`TotemReplacer`/`FuguPotions` バランス崩壊リスク。`stackable.json` で安全品（エンパ・看板・バケツ・雪玉・卵等）のみに絞る運用必須 | **B. 要制限導入**（ホワイトリスト必須） |
| 12 | **Better Boat Movement** (`wTfH1dkt`) | [3.2.0](https://modrinth.com/plugin/better-boat-movement/version/SG1DyMJk) (`better-boat-movement-3.2.0-26.1+paper.jar`) | **Fabric 26.2 必須**: [3.2.0](https://modrinth.com/mod/better-boat-movement/version/YP8ImbNX)（+YACL / Kotlin） | ボートジャンプ・段差越え。両側必須＋クライアント依存 Mod が 3 本増えるため要判断 | **C. クライアント併用**（依存多） |
| 13 | **BetterStructures** (`KYXglN2M`) | [2.7.17](https://modrinth.com/plugin/betterstructures/version/YSf9epa7) (`BetterStructures.jar`) | 不要 | 新規生成チャンクのみ適用（`Chunky` 事前生成より前に入れる）。戦利品の経済インフレ確認要 | **A. 導入おすすめ**（順序注意） |
| 14 | **Slumber** (`ksm6XRZ9`) | [2.0.0](https://modrinth.com/plugin/slumber/version/8VNqZydR) (`Slumber-2.0.0.jar`) | 不要 | 0 人時サーバー休止で省エネ。`ChunkLoader` と 0 人時動作が相反する点のみ承知の上で導入可 | **A. 導入OK**（ChunkLoader と相反） |
| 15 | **No Build Limit** (`MGG6LgeB`) | [v3.1.3](https://modrinth.com/plugin/no-build-limit/version/coTLAYgE) (`no-build-limit-v3.1.3-paper.jar`) | 任意: `lib-5555ff` | **Y=2032 化は不可逆（後から外すと Y>320 建築消滅/ワールド破損リスク）**。チャンク RAM 大増＋`Voxy`/`Chunky`/`B-242` 地図との相性リスク大 | **E. 高リスク慎重判断** |
| 16 | **Universal Cutter** (`SZIIbkwh`) | [v3.2.0](https://modrinth.com/plugin/cutter/version/sksdnusv) (`cutter-v3.2.0-paper.jar`) | 任意: `lib-5555ff` | 石切台レシピ拡張（木・ガラス・銅等）。`FuguCrafting` 非競合・快適度抜群 | **A. 導入おすすめ** |
| 17 | **MyFurniture** (`5bB2tTKm`) | [1.26.12.8](https://modrinth.com/plugin/myfurniture/version/E4ajjto6) (`MyFurniture-1.26.12.8.jar`) | 要確認: [SCore 5.26.12.8](https://modrinth.com/plugin/score/version/ufYgQ07o) | **独自リソースパック配信あり → `B-219` `FuguUnifiedPack.zip` との同時適用/統合検証必須**。`B-233` と装飾一部重複 | **B. 要検証導入**（RP・SCore 確認） |
| 18 | **Realistic Survival** (`do85ztPm`) | **非対応**（最新 `1.2.9` 1.21.4 止まり・2025/01 更新停止） | 不要 | 26.2 非対応＋RLCraft 仕様が `FuguCombat`/`FuguRpg`/`B-185 料理` と全面衝突 | **E. 見送り推奨** |
| 19 | **ChunkLoader** (`muS1ZQvT`) | [1.0.8](https://modrinth.com/plugin/chunkloader/version/Sj5LjXw3) (`ChunkLoader-1.0.8.jar`) | 不要 | TPS 保護のため **1 人設置上限（例: 1〜2 基）＋権限/燃料制限** 必須 | **B. 要制限導入**（上限必須） |
| 20 | **Custom Breed Cooldown** (`lp84nZzt`) | [v2.7.2](https://modrinth.com/plugin/custom-breed-cooldown/version/xmbwbi7g) (`custom-breed-cooldown-v2.7.2-paper.jar`) | 任意: `lib-5555ff` | 繁殖 CD 短縮。エンティティ過密対策だけ確認すれば安全 | **A. 導入おすすめ** |
| 21 | **LagAssist** (`TpxWaIMT`) | **非対応**（1.9.4 記載のみ） | 不要 | Paper 26.2 標準内蔵 **`spark`** ＋選定済み **`ViewDistanceTweaks`** で完全上位互換。古いクリーナー系は Fugu カスタムエンティティ誤削除リスク | **E. 見送り推奨** |
| 22 | **No Locator Bar** (`jcppeshF`) | [v2](https://modrinth.com/plugin/nolocatorbar/version/L9HT3ezp) (`NoLocatorBar-v2.jar`) | 不要 | 超軽量。26.2 標準 `/gamerule locatorBar false` で足りるかも検証スロットで確認可 | **A. 導入OK**（gamerule 確認） |
| 23 | **WorldEdit Selection Viewer** (`K9JIhdio`) | **非対応**（最新 `1.5` 1.21.9 止まり） | 不要 | 26.2 公式対応の代替あり → **[WorldEditSelectionVisualizer 2.1.10](https://modrinth.com/plugin/wesv/version/QJkYgQDu)** または **[WorldEditDisplay 2.8.1](https://modrinth.com/plugin/worldeditdisplay/version/G1wNenKi)** | **D. 代替へ差替推奨** |
| 24 | **BigDoors** (`RKp8fKrT`) | [0.1.8.72](https://modrinth.com/plugin/bigdoors/version/kpyhYTxA) (`BigDoors.jar`) | 不要 | 巨大可動門・跳ね橋。WorldGuard 連携＆稼働時 TPS 検証を実施 | **A. 導入おすすめ** |
| 25 | **Leash Fences** (`z0s7xHgL`) | [v1.2.2](https://modrinth.com/plugin/leash-fences/version/3uo2Nzy5) (`leash-fences-v1.2.2-paper.jar`) | 任意: `lib-5555ff` | フェンス間リード装飾（電線・ロープ）。軽量＆安全 | **A. 導入おすすめ** |
| 26 | **Doom's Stop Drop N Roll** (`vfeYNwPB`) | **非対応**（最新 `1.0.0` 1.21.7 止まり） | 不要 | 炎上中にしゃがみ連打で消火。**`fugu-qol` に 40 行ほどでネイティブ再構築可能**（`FuguCombat` 整合＆SE/煙演出付） | **D. `fugu-qol` 再構築推奨** |
| 27 | **Transfer Pet** (`7iTYUCAo`) | [v2.3.1](https://modrinth.com/plugin/transfer-pet-owner/version/QczbQyrb) (`transfer-pet-owner-v2.3.1-paper.jar`) | 任意: `lib-5555ff` | **`B-201` 相棒ペット（`fugu-player-ux`）の所有権 DB・活動枠・絆 Lv と不整合を起こす危険あり！** 外部で勝手に所有者を書き換えてはダメ。必要なら将来 `fugu-player-ux` 側で安全な `/pet transfer` を実装すべき | **E. 見送り推奨**（ペットDB保護） |
| 28 | **zAuctionHouse** (`lVAWIzaG`) | [4.0.1.6](https://modrinth.com/plugin/zauctionhouse/version/wMkJnaHI) (`zAuctionHouse-4.0.1.6.jar`) | 不要 | 専用 Companion UI 付き **`FuguAuction`（`B-177` CLOSED PASS）と完全重複・`/ah` コマンド衝突** | **E. 見送り推奨**（FuguAuction あり） |
| 29 | **LightningMod** (`rc5Lp21j`) | **Paper 非対応**（Paper 1.21.9 止まり／26.2 は Fabric のみ） | — | 雷雨時の落雷頻度調整。**`fugu-qol` に 30 行ほどでネイティブ再構築可能** | **D. `fugu-qol` 再構築推奨** |
| 30 | **FarmAssistReboot** (`ZeuVjy7P`) | [1.5.2](https://modrinth.com/plugin/farmassistreboot/version/Ze889U4X) (`FarmAssistReboot-1.5.2.jar`) | 不要 | **Paper 26.2 公式対応確認！** 本家採用すれば前回計画の `fugu-qol` `FarmAssist` 再構築を削減可能（`Jobs` 二重 XP のみ検証） | **A. 導入おすすめ**（重複削減） |
| 31 | **NotEnoughGlints** (`RRCbhkMA`) | [1.5.51](https://modrinth.com/plugin/notenoughglints/version/516CHVfU) (`NotEnoughGlints-1.5.51-mc26.2-Paper.jar`) | 任意 Fabric: [1.5.5](https://modrinth.com/mod/notenoughglints/version/NwmPfQRN) | エンチャントの輝きを染料で着色/虹色化。Paper 版は **item/entity シェーダ入り RP を独自配信**するため `B-219` 統合 RP ＆ `FuguEnchantBridge`（2048LV PDC 鍛冶台維持）の検証必須（クライアント Fabric Mod 併用なら Iris 互換＆全装備対応） | **B. 要検証導入**（RP・PDC 確認） |
| 32 | **SimpleCarryOn** (`7gLybykX`) | [1.0.2](https://modrinth.com/plugin/simplecarryon/version/fUKw5vWX) (`SimpleCarryOn-1.0.2.jar`) | 不要 | チェスト・動物・プレイヤー持ち運び。**Fugu 3D 商人/錬金炉/料理鍋/ペット/AxMinions/`FuguSignShop` チェストを持ち上げられないよう厳格なブラックリスト設定＆実機テスト必須** | **B. 要検証導入**（保護必須） |
| 33 | **ChestSorter** (`EIZluDTM`) | [2.1.0-mc26.2](https://modrinth.com/plugin/chestsorter/version/7Vi6aIMh) (`ChestSorter-2.1.0-MC26.2.jar`) | 不要 | チェスト自動整頓（26.2 専用ビルド）。**`FuguCore`/`FuguBags`/`FuguMarket` 等のカスタム GUI を誤ソートしないか実機確認必須** | **B. 要検証導入**（GUI 非干渉確認） |
| 34 | **AdvancedReplay** (`QgPMZJP2`) | [1.8.20](https://modrinth.com/plugin/advancedreplay/version/gzdb23Dz) (`Replay.jar`) | **ProtocolLib 必須**（非 Modrinth Dev Build） | ProtocolLib 依存が新規発生し PacketEvents と並存＋録画負荷あり。撮影目的ならクライアント側 Replay 系 Mod の方が安全軽量 | **E. 要再考**（ProtocolLib 増設） |
