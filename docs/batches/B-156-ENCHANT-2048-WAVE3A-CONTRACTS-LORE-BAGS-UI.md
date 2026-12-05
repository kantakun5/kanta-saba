# B-156: 2048LV エンチャント基盤改修 Wave 3A（共通契約・非破壊 Lore・バッグ呪い保護・UI/取引整合・非同期永続化）

- **作成日**: 2026-12-06
- **状態**: **CLOSED PASS**（2026-12-06 単体505件PASS・独立パトロールA/B R2 PASS (`P0=0, P1=0, P2=0`)・`slot-2` 実機2連続PASS＋Wave 1/2回帰PASS）
- **シリーズ**: Wave 1 (`B-150` CLOSED PASS) → Wave 2 (`B-153` CLOSED PASS) → **Wave 3A (`B-156`: 共通契約・非破壊 Lore・バッグ呪い・DeathKeep/PetGear/Trade・非同期 YAML/リーク修正)** → Wave 3B（`ses-b149-raid-reborn` 解放後に `fugu-combat`・`fugu-companion-*`・`fugu-villager-bridge` P0 3 件）
- **対象ブランチ / worktree**: `feat/b154-enchant-2048-wave3a`（`b154-enchant-2048-wave3a`、レーン `ses-b154-enchant-2048-wave3a`）
- **対象モジュール（9 モジュール・他稼働レーンと完全非重複）**:
  `fugu-contracts`, `fugu-core-api`, `fugu-core-plugin`, `fugu-enchant-bridge`, `fugu-crafting`, `fugu-bags`, `fugu-player-ux`, `fugu-trade`, `fugu-sign-shop`
- **対象環境**: 検証スロット（`slot-2` / `slot-3` 優先・予約キュー経由）。**本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・秘密情報・プレイヤー DB は一切触らない**。
- **編成**: 指揮官＝Gemini 4 Neon ／ 爆速実装係＝Gemini 4 Hydrogen（Phase 1 共通契約 → Phase 2 4 レーン並列）／ 独立パトロール＝Gemini 4 Neon（実装者の自己検証禁止）

---

## 1. ゴールと設計（事前探索で特定した P0/P1 全解消）

1. **共通契約＆循環依存解消（`fugu-contracts` + `fugu-core-api` + `fugu-core-plugin`）**
   - `dev.fugu.contracts.enchant.EnchantBridgeContract`（純 Java・Bukkit 非依存）を新設：PDC キー定数（`fugu:enchant_true_*` / `legacy` / `consumed_*` / `gacha_prize` / `bag_instance` / `stat_lore_sig`）・保護 PDC 判定・実効エンチャント統合（applied/stored/per-enchant/legacy）・Lore 挿入マーカー定数（`fuguenchantbridge/stat_lore`, `fugucrafting/affix`, `fugubags/bag_lore`, `fuguplayerux/pet_gear`, `fugutrade/partner_view`）・全 43 種エンチャント日本語表示名（`lunge`＝`"突進"` 含む）。
   - `dev.fugu.core.api.EnchantBridgeQuery`（`UUID` ベース純 Java SPI）と `dev.fugu.core.api.BagCurseSpi`（`UUID` ベース純 Java SPI）を `fugu-core-api` に新設し、Bukkit `ServicesManager` 経由で疎結合連携。
   - `FuguCore` の `softdepend: [FuguEnchantBridge]` を撤去し、`FuguEnchantBridge` / `FuguCrafting` へ `depend: [FuguCore]` を明記して 1 方向 DAG 化（Paper クラスローダ警告・循環依存を根絶）。
2. **非破壊 Lore マージ（`fugu-enchant-bridge` + `fugu-crafting` + `fugu-bags` + `fugu-sign-shop` + `fugu-player-ux` + `fugu-trade`）**
   - `EnchantStatLore` 全行に `.insertion("fuguenchantbridge/stat_lore")` を付与。`EnchantLoreService` は自マーカー行（旧アイテムは `stat_lore_sig` 基準の有界レガシー範囲）のみ差し替え・撤去し、`fugucrafting/affix` 行の直前に配置（`AffixItems.loreMatches()` 破壊と 2-tick ちらつきを根絶）。空エンチャント時は `meta.lore(null)` ではなく他プラグイン Lore を保持。
   - `BagItems.refreshLore` に `.insertion("fugubags/bag_lore")` を導入し、バッグ上の他 Lore を保持。
   - `ChestStock.stripStatLore`（`fugu-sign-shop`）を挿入マーカー優先＋`HIDE_STORED_ENCHANTS` 対応へ更新。
   - `CraftListener` の未スタンプ判定レース修正（Bridge Lore 更新による誤スタンプ防止＋保護 PDC / `gacha_prize` / >255 素材への不要スタンプ抑止）。
3. **`EquipEnchantSummary` / `EnchantLoadoutCatalog` / `EnchantStatLore` / `CombatStats` の整合修復**
   - `EnchantLoadoutCatalog` の結合レベル >2048 二重ソフトキャップ解消、`Depth Strider` / `Swift Sneak` / `Respiration` (>1024) の `totalGearLevel` 整合、`Thorns` メイン手除外＋複数部位発動率、未収録 4 種（`unbreaking`/`mending`/`binding_curse`/`vanishing_curse`）追加、`Registry.ENCHANTMENT` 化。
   - `EnchantStatLore` の `sharpness`/`power` 単体ソフトキャップ適用・`80L * soft` オーバーフロー対策・上限 `*` 表示・`ENCHANTED_BOOK` フッター適正化。
   - `CombatEnchantListener` の素手＋消費エンチャント発動抜け修正。
   - `CombatStats` / `EquipEnchantSummary` の `EnchantBridgeQuery` SPI 移行＋フォールバック時の `enchant_true_*` 対応。
4. **`FuguBag` 呪い保護（`fugu-bags` + `fugu-enchant-bridge` + `fugu-player-ux`）**
   - `BagGuiListener` に `ignoreCancelled = true` 追加＆`BINDING_CURSE` / `VANISHING_CURSE`（通常・本・`enchant_true_*`）の預入・自動回収を遮断。
   - `BagProtectListener` で `FuguBag` 本体への金床/エンチャント台付与を禁止。
   - `BagCurseSpi` 経由で `VanishingCurseListener`（死亡時：バッグ内最大消失 Lv を全消滅ロールへ反映、残存バッグ内の消失アイテム除去、消滅バッグの `BagInstance` を `bags.yml` から確実に削除し孤児リーク防止）および `DeathKeepListener` と連携。Bridge 非稼働時のフォールバック除去も `fugu-bags` 側に実装。
5. **UI / 取引 / ペット保護（`DeathKeepGui`・`PetGear*`・`TradeGui`・`TradeListeners`）**
   - `DeathKeepGui`: 既存 Lore を消去せず保持し、未展開アイテム/本や呪いに対して `EnchantBridgeContract` ベースの実 Lv・呪い警告を明示。
   - `PetGear*`: `PetGearItems.enchantLevel` で `enchant_true_*` 対応（安全上限付き）、`VANISHING_CURSE` のペット装備禁止＋`onRemove` 時ドロップ除外、`PetGearGui.strip` の挿入マーカー安全除去。
   - `TradeGui` / `TradeListeners` / `TradeService`: Shift クリックによる `BINDING_CURSE` バイパス封鎖（`EventPriority.HIGH, ignoreCancelled = true`＋`tryPlace` 明示拒否）、`partnerView` ＆ `CONFIRM` ボタンに実 Lv>255・本・呪い警告を表示、`keepInventory == true` 時の `TradePendingStore` 消失呪いバイパス修正、`BagSoftDep` の Paper DataComponent 対応。
6. **メモリリーク＆同期 YAML 保存の解消（`fugu-enchant-bridge`）**
   - `PlacedEnchantSnapshotListener`: 毎イベント同期保存・爆発時 N+1 保存ストームを撤廃し、`dirty` フラグ＋デバウンス非同期書出＋一時ファイル原子リネーム（`ATOMIC_MOVE`/`REPLACE_EXISTING`）＋`stop()` 同期フラッシュへ刷新。
   - `DroppedEnchantItemListener`: `EntityRemoveEvent` 掃除（`particles: false` 時の無制限リーク解消）、`EntitiesLoadEvent` 再登録、`restoreOnto` 破損時/部分拾得対応。
   - `LastPlayerDamager` の TTL 定期掃除＋`onDisable()` での全リスナータスク/属性修飾子/キャッシュ解放。

---

## 2. 実装レーン分担（Phase 1 → Phase 2 完全非重複）

- **Phase 1 — Lane 3A-0**: `fugu-contracts`, `fugu-core-api`（共通契約・SPI・単体テスト）
- **Phase 2 — Lane 3A-1**: `fugu-enchant-bridge`（Lore 非破壊マージ・Loadout/StatLore/Combat・`BagCurseSpi` 連携・リーク修正・非同期原子 YAML・`EnchantBridgeQuery` 登録・テスト）
- **Phase 2 — Lane 3A-2**: `fugu-core-plugin`, `fugu-sign-shop`, `fugu-crafting`（SPI 移行・循環依存解消・`ChestStock` マーカー対応・`CraftListener` レース修正・テスト）
- **Phase 2 — Lane 3A-3**: `fugu-bags`（`BagCurseSpi` 実装・呪い預入/回収/エンチャント封鎖・非破壊バッグ Lore・テスト）
- **Phase 2 — Lane 3A-4**: `fugu-player-ux`, `fugu-trade`（`DeathKeepGui`/`DeathKeepListener`/`DeathKeepPricing`/`PetGear*`/`TradeGui`/`TradeListeners`/`TradeService`/`BagSoftDep`・テスト）

---

## 3. 完了条件（全達成）
1. [x] 全 9 モジュールの Gradle 単体テスト **505 tests, 0 failures, 0 errors**（既知環境 skip 1）＋7 JAR ビルド成功（`docs/audits/2026-12-06-B-156-gradle-test.log`）
2. [x] 独立パトロール（`agy-neon` A/B 2 班）Round 2 PASS（`P0=0, P1=0, P2=0`, `docs/audits/2026-12-06-B-156-patrol.md`）
3. [x] `slot-2` 実機検証: 7 JAR 配備・循環依存警告 0・`b154-enchant-wave3a` **2 回連続 6/6 PASS**（`fuguVia=0`, 証跡ショット 5 枚コミット済）＋Wave 2 回帰 `b153-enchant-wave2` **5/5 PASS**＋Wave 1 回帰 `b150-enchant-wave1` **6/6 PASS**（`docs/audits/2026-12-06-B-156-verification.md`）
4. [x] `merge` リース取得→`main` 統合→`STATUS.md` / `NEXT-CONTEXT.md` 更新→リース＆レーン解放＆worktree 片付け
