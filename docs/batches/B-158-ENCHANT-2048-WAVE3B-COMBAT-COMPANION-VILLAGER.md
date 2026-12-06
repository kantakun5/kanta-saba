# B-158: 2048LV エンチャント基盤改修 Wave 3B（村人転売封鎖・`/fugu claim` 修正・Shop UI V2 SELL・Combat/Companion 整合）

- **作成日**: 2026-12-06
- **状態**: **CLOSED PASS**（2026-12-06 完了: 7 モジュール単体 648/648 PASS・`BOT_HITS=0`・独立パトロール A 班 Round 3 / B 班 Round 2 PASS・`slot-2` ライブテスト `b158-enchant-wave3b` 2 回連続 PASS＋回帰 `b154-enchant-wave3a` / `b153-enchant-wave2` PASS）
- **シリーズ**: Wave 1 (`B-150` CLOSED PASS) → Wave 2 (`B-153` CLOSED PASS) → Wave 3A (`B-156` CLOSED PASS) → **Wave 3B (`B-158`: 最終波 — 村人転売封鎖・`/fugu claim`・Shop UI V2 SELL・`fugu-combat`・`fugu-companion-*`)**
- **対象ブランチ / worktree**: `feat/b158-enchant-2048-wave3b`（`b158-enchant-2048-wave3b`、レーン `ses-b158-enchant-2048-wave3b`）
- **対象モジュール（7 モジュール・他稼働レーン 0 件）**:
  `fugu-contracts`, `fugu-core-plugin`, `fugu-villager-bridge`, `fugu-minion-bridge`, `fugu-combat`, `fugu-companion-client`, `fugu-companion-fabric`
- **対象環境**: 検証スロット（`slot-2` / `slot-3` 優先・予約キュー経由）。**本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・秘密情報・プレイヤー DB は一切触らない**。`companion-required: false` 維持、`src/clientBot/` 隔離 (`BOT_HITS=0`) 維持。
- **編成**: 指揮官＝Gemini 4 Neon ／ 爆速実装係＝Gemini 4 Hydrogen（Phase 1 契約拡張 → Phase 2 4 レーン並列＋ライブテスト）／ 独立パトロール＝Gemini 4 Neon（実装者の自己検証禁止）

---

## 1. ゴール（事前探索で特定した P0/P1 全解消）

1. **村人購入→闇市／AxMinions 無限コイン転売ループ封鎖（P0-1・P0-2・P1-1・P1-2・P1-5）**
   - `VillagerPricing` / `VillagerBarter`: 数量乗算（`result.getAmount()`）抜けとエンチャント査定抜けを修正し、値引き下限も闇市/ミニオン売却額以上に引き上げ。
   - `VillagerPurchaseService`: 村人購入品すべてに `fugu:trader_bought = 1` PDC を付与し、`TraderSellService`（闇市）と `MinionStackRules`（AxMinions）双方でエンチャントボーナス `0` とする二重防御を実装。
   - `TraderEnchantments` / `MinionStackRules`: `EnchantBridgeContract` へ統合し、`binding_curse` / `vanishing_curse` を正ボーナス査定から除外（0 コイン化）、`BINDING_CURSE` の売却脱出（Shop UI V2・Classic GUI `HIGH, ignoreCancelled=true`・Minion）を全経路遮断。さらに `MinionStackRules.skip` に `fugu_raid:*` 保護と PDC 単体 `enchant_true_*` 読取を追加。
   - `TraderSellService` / `MinionBatchRunner`: エンチャントボーナス込み売却額が通常素材 ID として `item_trade_log`（価格オラクル）を汚染しないよう除外。
   - `TraderCatalog.validateNoArbitrage`: 未使用だった `minOracleBuyBps`/`minFixedBuyBps` を実効検証へ接続し、`quoteFixedInternal` 下限にエンチャント査定を加算。
2. **`/fugu claim` `"count":1` アイテム消失バグ修正（P0-3・P1-3）**
   - 全 3 箇所のハードコード `"count":1`（`TraderSellService.mailReturn`・`TraderDeliveryService.grantItem`＋全 `leftover.values()` 送付・`fugu-combat` `MailboxRewards`）を実個数 `Math.max(1, stack.getAmount())` へ修正。
   - `fugu-core-plugin` `EntitlementItemPayload`: 既存キュー残留の旧 `"count":1`＋`item_b64(amount>1)` も無損失復元するよう保護し、`toItemStacks` で `maxStackSize` 超を安全分割（`QUARANTINED` 防止）。`MailboxClaimRunner` の生 Base64 チャットダンプも抑止。
3. **Shop UI V2 SELL 堅牢化（P0-4・P1-4）**
   - `ShopCompanionBridge`: `handleSell` にアクティブセッション・`SELL` ビュー一致検証とスナップショット時点スロット同一性チェック（`SlotExpectation`: 素材・エンチャント・呪い・査定額）を追加し、インベントリ変動時の誤売却を遮断して即再同期。
   - `ShopWireCodec` / `ShopSnapshot` / `ShopProtocolCodec` / `TraderShopScreen`: 後方互換フィールド `enchantSummary` / `cursed` を `SellEntry` へ追加し、売却カードへエンチャント輝き・実 Lv2048 一覧・赤字呪い警告を表示。
   - `InventoryFit.restoreToSlot`: Bridge stat-lore 更新をまたぐロールバック再結合を許容。
4. **`fugu-combat` 2048LV・呪い・非破壊 Lore・槍対応（C-1〜C-6）**
   - `SkillForgeService`: `dismantle` と `CombatStatsService.migratePaperSkills` で呪い/`gacha_prize`/エンチャント/`fugucrafting:*` アイテムの破壊を禁止、`upgrade`/`evolve` で既存エンチャント・保護 PDC・非 Combat Lore を保持。
   - `TrainingDummyService`: 呪い付きかかしの設置禁止＋エンチャント付きかかしのバイトスナップショット保存/復元。
   - `WeaponPowerMath` / `CombatDamageListener`: `EnchantBridgeContract` 経由で `fugu:enchant_true_*` 読取（`ENCHANTED_BOOK` はエンチャント補正 `0` 厳守）、Paper 26.2 `*_SPEAR`（`LUNGE` 槍）を正式武器対応。
   - `SkillItemFactory` / `TrainingDummyService` へ Lore 挿入マーカー（`fugucombat/skill_item`, `fugucombat/training_dummy`）付与、`LifeRuneListener` のオフハンド `SILK_TOUCH` と釣り `maxStackSize` 分割修正。
5. **`fugu-companion-client` / `fugu-companion-fabric` ツールチップ＆オーバーレイ修復（U-1〜U-6）**
   - 純 Java `EnchantTooltipPlanner`（`fugu-companion-client`）＋ Fabric 26.2 `ItemTooltipCallback`（`EnchantTooltipHandler`）を実装し、未スタンプ `fugu:enchant_true_*` >255 アイテム＆`ENCHANTED_BOOK` の `enchantment.level.255` 崩れを実 `Lv<N>` へインプレース修復（Bridge Lore 既存時・`TooltipDisplay` 非表示時は重複描画しない）。
   - `InventoryEnchantOverlay` / `InventoryOverlayLayout`: 呪い赤字化（`McUiPalette.TEXT_DANGER`）・折返し色保持＆ダブルスペース境界分割・`*` 頭打ち凡例・`...他 N 行` 幅クランプ（右はみ出し根絶）・呪い行の優先ピン留め・`EquipEnchantSummary` 切り捨て保護・ワールド切替時リセット。

---

## 2. 実装レーン分担（Phase 1 → Phase 2 完全非重複）

- **Phase 1 — Lane 3B-0**: `fugu-contracts`（`TRADER_BOUGHT_KEY`, Combat Lore 挿入マーカー, `isCurseKey`, `nonCurseEnchants`＋テスト）
- **Phase 2 — Lane 3B-1**: `fugu-villager-bridge`（転売封鎖・呪い遮断・`"count"` 修正・Shop UI V2 SELL セッション/スロット保護＆`SellEntry` 拡張・テスト）
- **Phase 2 — Lane 3B-2**: `fugu-minion-bridge`, `fugu-core-plugin`（Minion `trader_bought`/呪い/`fugu_raid:*` 遮断・`EnchantBridgeContract` 統合・`/fugu claim` 復元/分割/チャット整形・`EquipEnchantSummary` 呪い保護・テスト）
- **Phase 2 — Lane 3B-3**: `fugu-combat`（`SkillForgeService`・`CombatStatsService`・`TrainingDummyService`・`WeaponPowerMath` `*_SPEAR`/本ガード・`SkillItemFactory`・`LifeRuneListener`・`MailboxRewards`・テスト）
- **Phase 2 — Lane 3B-4**: `fugu-companion-client`, `fugu-companion-fabric`（`EnchantTooltipPlanner`・`EnchantTooltipHandler`・`InventoryEnchantOverlay`・`InventoryOverlayLayout`・`ShopProtocolCodec`/`TraderShopScreen`・テスト、`BOT_HITS=0`）

---

## 3. 完了条件
1. 全 7 モジュールの Gradle 単体テスト `--rerun-tasks --no-daemon` 全 PASS＋JAR ビルド成功＋`BOT_HITS=0`（`docs/audits/2026-12-06-B-158-gradle-test.log`）
2. 独立パトロール（`agy-neon` 2 班）による全レーン監査 PASS（`P0=0, P1=0`, `docs/audits/2026-12-06-B-158-patrol.md`）
3. 検証スロット（`slot-2`）へ変更 JAR 群を配備し、新規ライブテスト `b158-enchant-wave3b` **2 回連続 PASS**＋回帰（`b154-enchant-wave3a` / `b153-enchant-wave2`）PASS（`docs/audits/2026-12-06-B-158-verification.md`）
4. `merge` リース取得→`main` 統合→`STATUS.md` / `NEXT-CONTEXT.md` 更新→リース＆レーン解放＆worktree 片付け
