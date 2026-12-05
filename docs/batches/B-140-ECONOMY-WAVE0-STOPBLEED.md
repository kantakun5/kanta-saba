# B-140: 経済全体改修 Wave 0（緊急止血：無限増殖・複製・全体停止・データ消失の遮断）

- **作成日**: 2026-12-05
- **状態**: **CLOSED PASS（2026-12-05 — 単体 625/625 PASS・独立 Patrol 両班 Round 2 PASS［P0:0/P1:0/P2:0］・ライブ `b140-wave0-stopbleed` 2 回連続 PASS＋回帰 4 本 PASS・スクショ証跡保存済み）**
- **検証レポート**: [2026-12-05-B-140-verification.md](../audits/2026-12-05-B-140-verification.md)
- **親監査**: `C:\Users\12100f\.opencode\plan\economy-full-audit-2026-12-04.md` / `server-shop-to-villager-migration-research.md`
- **シリーズ**: **B-140（Wave 0: 緊急止血）** → B-141（Wave 1: 経済コア・国庫分離・Oracle・AI・Jobs）→ B-142（Wave 2: `fugu-server-shop` → `fugu-villager-bridge` 完全統合）→ B-143（Wave 3: P2P・金融・賭博・資産保全）→ B-144（Wave 4: 配備安全化＆総合検証）
- **対象環境**: 検証サーバー `C:\Users\12100f\Desktop\26.2`（ポート 1123）のみ。**本番 `C:\Users\12100f\Desktop\26.2 - コピー`・秘密・プレイヤー DB・`bags.yml`・デザイン領域は一切触らない**。

---

## 1. ゴール / 非ゴール

### ゴール
経済全体パトロールで検出した「即死級の無限増殖・アイテム複製・サーバー全体機能停止・データ全消去」を 5 レーン並列で最優先止血する。

1. **レーン 0A（`fugu-gacha`, `fugu-server-shop`, `fugu-minion-bridge`）**
   - `GachaTicketCraftListener`: 1.21 `CrafterCraftEvent` で `upgrade`/`downgrade` レシピを無条件キャンセル（紙 1→9 複製・チケット破壊を遮断）。
   - ガチャ景品タグ: `GachaPrizePool`（または景品生成箇所）で生成する全ガチャ景品アイテムに専用 PDC `fugu:gacha_prize`（`BYTE = 1`）を付与。
   - `fugu-server-shop`（`ShopPurchaseService` / `ShopPricing` / `ShopEnchantments`）および `fugu-minion-bridge`（`MinionStackRules` / `MinionPriceMath`）で `fugu:gacha_prize` を持つアイテムは **エンチャント査定ボーナス 0（または査定対象外）** とし、ガチャ分解 60 倍錬金・`/gacha pull` 黒字ループを完全封鎖。あわせて `ShopPurchaseService` で `fugupotions:kind` / `fugucombat:skill_id` PDC も直接売却拒否（プラグイン停止時の抜け穴封鎖）、`MinionStackRules` でも `fugucrafting:affix_body` / `fugucombat:skill_id` / `fugucombat:training_dummy_item` をスキップ。
   - `SlotService` / `SlotStakeOdds` / `config.yml`: スロット最低賭け金 `slot-min-stake-minor: 10000`（100 コイン）を導入し未満を拒否。`SlotStakeOdds.ticketChancePct` に賭け金比例スケーリング（基準 `REFERENCE_STAKE_MINOR = 10_000L` 未満は `stake / REFERENCE_STAKE_MINOR` で比例減衰、100 コイン以上は既存テーブル維持）を適用。

2. **レーン 0B（`fugu-enchant-bridge`, `fugu-rpg`, `fugu-crafting`, `fugu-raid`）**
   - `fugu-enchant-bridge`:
     - `CraftEnchantListener` / `CraftEnchantMath`: 複数個出力（`result.getAmount() > 1`）および複数素材のレベル合算を廃止。単一出力（`result.getAmount() == 1`）の装備/道具/武器（および単一アイテム）に対してのみ、各エンチャントの **最大値（`Math.max`）** を継承し上限クランプ（整数オーバーフロー防止）。素材↔塊/ブロック変換による指数増幅を完全遮断。
     - `InfinityItemListener`: ブロック設置返還（`onPlace`）を **安全な建材のみに限定**（鉱石・金属/宝石ブロック・ネザライトブロック・ビーコン・エンドクリスタル・シュルカー/チェスト/バレル等 `BlockStateMeta` / コンテナ類をすべて除外）。次 tick 返還前に設置ブロックが依然同じタイプで存在することを確認。
     - `Grindstone` 保護リスナー追加（`PrepareGrindstoneEvent`）: 砥石出力から `fugu:enchant_true_*` 系 PDC をすべて削除（XP 剥ぎ取り後の効果・買取額残留を遮断）。
   - `fugu-rpg`:
     - `CatchUpListener`: モブドロップ追いつき複製（`onDeath`）で `stack.getMaxStackSize() <= 1`、`stack.hasItemMeta()`（エンチャント/PDC/コンテナ/名前・Lore 付き）を完全除外し、モブが拾ったアイテム・装備スロット由来（`entity.getEquipment()` 一致）を複製対象から除外。
     - `JobSkillPlaceListener`: 建築「速築」は手持ちブロックが無メタ・無エンチャ・非コンテナの場合のみ発動し、`consumeOne` は `isSimilar(inHand)` かつ `!hasItemMeta()` のスタックのみ消費。合成 `BlockPlaceEvent` には実消費した 1 個スタックを渡す。
   - `fugu-crafting`:
     - `AffixEffects` / `EffectListener`: `LUCK` 候補から `OreCrops.same(block, drop)` を鉱石だけでなく作物にも適用（カボチャ・シルクメロン自己複製遮断）。`BlockData instanceof Ageable` は成熟（`age == getMaximumAge()`）のみ対象とする。
   - `fugu-raid`:
     - `plugin.yml`: `fugu.raid.use` を `default: op` に変更（開発中プロトタイプの一般公開を止血）。
     - `RaidCommand` / `RaidWorldService` / 新規保護リスナー: `seed` 指定・`rebuild` を `fugu.raid.admin` 限定とし、`fugu_raid` ワールド内の非 OP ブロック破壊・設置をキャンセル。

3. **レーン 0C（`fugu-player-ux`, `fugu-bags`）**
   - `fugu-player-ux`:
     - `DeathKeepGuiListener` / `DeathKeepService` / `DeathEscrowStore`: `service.isPaying(player.getUniqueId())` 中の全クリック（`select_all` / `clear` / 個別スロットトグル / `pay` / `close`）を拒否。`beginPay` 開始時に `selected` と `unselected` の両方を同時スナップショットし、`closeAfterPaid(escrow, unselected)` で決済完了時のドロップ対象を不変化（2 倍複製・永久消失を根絶）。
   - `fugu-bags`:
     - `BagPickupListener`: `@EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)` に修正。
     - `BagProtectListener` / `BagInteractListener`: 外部インベントリ開放中の `NUMBER_KEY`（`player.getInventory().getItem(event.getHotbarButton())`）および `SWAP_OFFHAND`（オフハンド）の中身入りバッグ検査を top/bottom 問わず全面適用。`onFrame` で `event.getHand()` 側（メイン・オフハンド両方安全確認）を検査。`Material.BUNDLE` のバニラバンドル格納・排出（バッグへカーソル有りクリック、バッグをカーソルに持って他スロットへクリック、スニーク右クリックの素通り）を全面キャンセル。

4. **レーン 0D（`fugu-auction`, `fugu-sign-shop`）**
   - `fugu-auction`:
     - `AuctionService` / `AuctionEconomy`: `bootCancel` で `releaseKnown` の結果 `ok` を必ず検証（`false` ならリトライ）。`sweep()` は `fugu-sqlite-writer` スレッド上で同期 `submitAndJoin` しないよう必ず非同期ワーカースレッド（`Bukkit.getScheduler().runTaskAsynchronously` 等）へ切り替えてから `listOpen` を実行し、自己デッドロックを完全解消。`buyers` を `LinkedHashSet<UUID>` 化し、`listOpen` 失敗時は空リストではなく失敗（`null`/`Optional.empty()`）として上位に伝播。
     - `rehold()` に必ず新規 `lot.nextSeq++` を採番（旧キー衝突・`RELEASED` 復活を完全遮断）。`AuctionEconomy.okHold(res)` を新設して `OperationStatus.HELD` を厳密検証。`same == true` の上乗せ時は既存ホールド解放前に残高十分性を確認。
   - `fugu-sign-shop`:
     - `ShopYamlFile.read(File)`: `YamlConfiguration.loadConfiguration(file)` を `YamlConfiguration yaml = new YamlConfiguration(); yaml.load(file); return yaml;` へ変更し構文エラーを確実にスロー。`ShopStore.load()` で本体欠損＋`.bak` 破損時も `readOnly = true` に倒す。
     - `ShopPurchaseService`: `shopInFlight`（ショップ UUID 単位排他ロック）を追加、`tryTrade` 全体で非同期引き渡しまでを `try/finally` で確実に解放、`ShopPriceParser` / `SignShopPlugin` に安全な価格上限を追加（税計算オーバーフローによる永久ロックアウト防止）。買取チェスト満杯時は地面ドロップを止め安全に取引中断/補償。
     - `ShopListener` / `ShopStore`: `InventoryMoveItemEvent` でショップチェスト（`DoubleChest` 両ハーフ含む）のホッパー送受を全面拒否、`BlockPlaceEvent` で他者による隣接チェスト設置を拒否、`onInteract` / `onBreak` で `DoubleChest` 両ハーフを照合、`EntityExplodeEvent` / `BlockExplodeEvent` / `BlockPistonExtendEvent` / `BlockPistonRetractEvent` / `BlockBurnEvent` からチェストと看板を保護。

5. **レーン 0E（`fugu-core-paper`, `fugu-core-plugin`）**
   - `fugu-core-paper`:
     - `DeliveryCore`: `startClaimLocked` で対象エンタイトルメントに `QUARANTINED` 状態の試行が存在する場合、新規 claim を拒否して二重受取複製を遮断（B-111 の `completeClaim` が `QUARANTINED`＋`AVAILABLE` を返す契約は維持しつつ、自動再受取による複製窓を閉じる）。`completeClaimLocked` の `UPDATE entitlements` に `AND status = 'AVAILABLE'` ガード追加。`admitted.assignedContext()` を使用し `controlContext == null` NPE を防止。
   - `fugu-core-plugin`:
     - `PlayerdataSaveBarrier`: 監視対象を常にメインワールド（`Bukkit.getWorlds().getFirst()`）の `players/data/<uuid>.dat` へ固定。同一 ms 連続保存誤判定を防ぐため、`claimOne` で失敗時は `before` インベントリスナップショット復元＋`player.saveData()` 再実行を行う。また同一 ms 保存（`after >= before` かつ `saveData` が例外なく完了しファイル実在）の安全な判定強化（`advanced` 既存テストと整合させつつ連続受取の誤失敗を防止）。
     - `FuguCorePlugin.claimOne`: `catch (RuntimeException)` でも必ずインベントリスナップショットを復元。先頭エントリが JSON/`item_b64` パース不能な破損レコードの場合は無限ヘッドオブライン詰まりを起こさないようスキップして後続を受け取れるようにする。

### 非ゴール（Wave 0 ではやらない）
- 国庫/市場預かり口座の `SYSTEM` 分離・`AnonymousAggregateCore` 修正・通貨フロー SINK 統一（Wave 1 / B-141）
- `fugu-server-shop` → `fugu-villager-bridge` 統合・9 人目 NPC（Wave 2 / B-142）
- `fugu-trade` / `fugu-market` / カジノの残り High/Medium 修正（Wave 3 / B-143）
- `stage-prod-26.2.ps1` の `controlEpoch` 修正（Wave 4 / B-144）
- 本番配備、デザイン変更、既存 B-131〜B-136 未コミット作業の改変

---

## 2. ロックした判断（ユーザー承認済み 2026-12-05）

- スロット最低賭け金: **100 コイン**（`slot-min-stake-minor: 10000`）＋チケットおまけ確率の賭け金比例化
- `/gacha pull`: 日次上限は設けず、ガチャ景品 PDC（`fugu:gacha_prize`）による査定買取除外で無限金策を封鎖
- `Infinity` ブロック設置返還: 建材ホワイトリスト限定（金属/宝石ブロック・ビーコン・コンテナ除外）
- `/raid`: 開発中のため `fugu.raid.use` を `op` 限定＋ブロック破壊保護
- 既存 B-131〜B-136 の変更（`fugu-combat`, `fugu-companion-*`, `fugu-core-plugin` companion 関連, `fugu-rpg` 攻撃ルーン関連）は一切巻き戻さない

---

## 3. 並列レーン分担（モジュール非重複）

| レーン | 担当 | 対象モジュール |
|---|---|---|
| 0A | Gemini 4 Hydrogen (agy) | `fugu-gacha`, `fugu-server-shop`, `fugu-minion-bridge` |
| 0B | Gemini 4 Hydrogen (agy) | `fugu-enchant-bridge`, `fugu-rpg`, `fugu-crafting`, `fugu-raid` |
| 0C | Gemini 4 Hydrogen (agy) | `fugu-player-ux`, `fugu-bags` |
| 0D | Gemini 4 Hydrogen (agy) | `fugu-auction`, `fugu-sign-shop` |
| 0E | Gemini 4 Hydrogen (agy) | `fugu-core-paper`, `fugu-core-plugin` |
| 検証 | Gemini 4 Neon (agy) パトロール | 実装担当と完全別セッションで全 5 レーンを独立精査 |

---

## 4. 検証・受け入れ条件

- [x] 全 5 レーンの単体テスト（新規回帰テスト含む）が PASS し、ログを `docs/audits/2026-12-05-B-140-gradle-test.log` へ保存（625/625 PASS、失敗 0、skip 1）。
- [x] パトロール担当（Gemini 4 Neon agy）が全 5 レーンの差分を独立精査し、P0/P1 指摘 0 件で PASS（`docs/audits/2026-12-05-B-140-patrol-0a0b.md` / `patrol-0c0d0e.md` とも Round 2 P0:0/P1:0/P2:0）。
- [x] 検証サーバー `C:\Users\12100f\Desktop\26.2` へ変更 JAR 12 本を配置（旧 JAR は `plugin-backups\20261205-pre-b140\` へ退避）し、`b140-wave0-stopbleed` **2 回連続 PASS**＋回帰 4 本（`smoke` / `auction` / `casino-limits` / `tax`）PASS、スクショ証跡 15 枚を `docs/audits/2026-12-05-B-140-evidence-shots/` に保存。
- [x] 検証結果レポートを `docs/audits/2026-12-05-B-140-verification.md` に記録（実機スクショ済みと単体/パトロール済みを明記）。
- [x] 本番 `26.2 - コピー`・秘密・プレイヤー DB 未変更、残留 Java/Paper プロセス 0（`PORT1123=0` / `MARKER=False` / `VIA=0`）。
