# B-268: B-251 追補① — 精錬・生活職Lv10/30解禁・D021是正（ボス循環完成）

- **状態**: `CLOSED PASS`（2026-12-19 ユーザー承認「残りをこちらのレーンで片付ける」／XP 値は下記で確定。検証記録: [2026-12-19-B-268-BOSS-LIFE-verification.md](../audits/2026-12-19-B-268-BOSS-LIFE-verification.md)）
- **作成日**: 2026-12-19
- **基準 `main`**: `c627cacf`
- **親計画**: [B-251-BOSS-LIFE-CIRCULATION.md](B-251-BOSS-LIFE-CIRCULATION.md)（実装済み Slice 1/2A/2B は `CLOSED PASS`・`main` 統合 `c34dc1d9`）
- **設計正本**: [2026-12-15-BOSS-LIFE-CIRCULATION-DESIGN-DRAFT.md](../design/2026-12-15-BOSS-LIFE-CIRCULATION-DESIGN-DRAFT.md) §2.2〜2.3 / [2026-12-15-B251-SLICE2-SPEC.md](../design/2026-12-15-B251-SLICE2-SPEC.md) §4
- **関連**: `B-245`（Life 基盤・確定値）/ `B-245b` Slice1〜3（`LifeSkillService`・XP 台帳）/ `B-222-D021`（錬金炉保護判定）
- **作業ブランチ / Worktree**: `feat/b251-refining-unlock` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b251-refining-unlock`（レーン `ses_d76b1186effe0wZKjSHOzXnzy5`・Batch `B-268`）
- **保護**: 本番 `26.2 - コピー`・`pins.json`・本番 Gateway/playit/DB・`secrets/`・`docs/STATUS.md` / `NEXT-CONTEXT.md` は触らない。

## 1. ゴール / 非ゴール

### ゴール
1. **精錬**: `ボス残滓1 + 石炭1 → 精錬残滓1`（成功率100%・採掘師 MINER Lv1 から）を作業台の既存レシピ導線で実装する。精錬残滓は `fugu_bosslife:refined_id` を持ち、9 ボス種別を保持する。
2. **生活職 Lv10/30 解禁接続**: 既存 config ゲート（既定 OFF）が ON のとき、各プレイヤーの生活職レベルで以下を解禁する。
   - ボス料理: 基本2種（`boss_ignis_grill` / `boss_glacies_soup`）= **HARVESTER_CHEF Lv10**、上位2種（`boss_ashvald_course` / `boss_void_feast`）= **Lv30**
   - 王殺しの霊薬: 基本3種（`boss_slayer_guard` / `boss_slayer_focus` / `boss_slayer_purge`）= **ALCHEMIST Lv10**、`abyss_elixir` = **Lv30**
   - 砥石・補強: 両方 = **BLACKSMITH Lv10**
3. **生活職 XP 接続（2026-12-19 ユーザー確定）**: ボス加工は **生活職 XP のみ付与・コイン 0C**。確定 XP:
   - 精錬（MINER）= **8 XP/個**
   - ボス料理（HARVESTER_CHEF）= **40 XP/品**
   - 王殺しの霊薬（ALCHEMIST）= **55 XP/本**
   - 砥石・補強（BLACKSMITH）= **20 XP/個**
4. **`B222-D021` 是正**: 3D 禁断の錬金炉設置時に、2×2 バリア設置・設置確定の前に保護判定（`BlockPlaceEvent` 相当・`canBuild`）と `fugu_hunt_arena`（ハントコロシアム）拒否を実施し、1 マスでも拒否なら何も設置せずアイテムも消費しない。
5. **ゲート ON 時の既存未検証点**: 精錬→料理/霊薬/砥石の一連の実動作を単体テスト・ライブ・実クライアント（一時 overlay でゲート ON）で検証する。

### 非ゴール
- 商品・価格・確率・上限・効果時間・倍率など既存数値の変更（XP 上記 4 値のみ新規確定）。
- 新規画面・新規タブ・新規 HUD・新規モジュール・新規外部サービス。
- Wave B（9ボス弱点・体勢ゲージ深化）、Wave C（マスタリー・週次試練・達人図鑑）は別バッチ（本バッチでは触らない）。
- 本番・`pins.json`・`STATUS.md`/`NEXT-CONTEXT.md`。

## 2. ロックした仕様

- **精錬の操作導線**: 既存の**作業台（クラフトテーブル）shapeless レシピ**。新規画面・専用コマンドは追加しない。`残滓1 + 石炭1` を並べると精錬残滓1。生残滓（`residue_id` のみ）と精錬残滓（`refined_id`）を PDC で厳密判定し、Material だけの通常アイテム（鉄インゴット+石炭等）は結果を出さない。シフトクラフト・自動作業台（Crafter）でも同じ検証を通す（生残滓入力は可、不正・別アイテムは不可）。
- **精錬残滓アイテム**: 9 種の基底 Material は対応する生残滓と同じ（鉄心=IRON_INGOT 等、`BossToolCatalog.REFINED_BASE_MATERIAL_NAMES` と一致）。表示名は `BossResidueCatalog.residue.refinedName()`、PDC は名前空間 `fugu_bosslife` の `refined_id`（値は正規 `BossResidueCatalog.refinedId()`）。取引・売却 0C・保護は既存 `fugu_bosslife` 名前空間ガードでそのまま保護。ボス種別をまたぐ変換・複製・燃料以外の消費なし。
- **既存 config ゲート**: `boss-dishes.enabled` / `boss-potions.enabled` / `boss-tools.enabled` は引き続き最上位の機能ゲートで**既定 OFF**。OFF 時は従来どおり全プレイヤーが一覧/生成/調理/醸造/クラフト不可。ON 時のみレベル解禁が働く。精錬はこれらのゲートに依存せず常時利用可能（MINER Lv1 から）。
- **レベル取得**: `fugu-life` が既存 SPI `dev.fugu.api.skill.LifeSkillService` を Bukkit `ServicesManager` に登録し、他モジュールは `Bukkit.getServicesManager().load(LifeSkillService.class)` で取得（未登録時は `LifeSkillService.NOOP` → レベル1相当で Lv10/30 は未解禁へ fail-closed）。`getJobLevel(playerId, job)` の値で判定する。
- **未解禁時の挙動**: ゲート ON でもレベル不足のプレイヤーには該当レシピを一覧/図鑑/提案/クラフト結果に出さず、調理ステーション・錬金炉・作業台では投入/調理開始/醸造開始/クラフト確定を拒否する（素材は消費しない）。メッセージは既存の非ネオン文言体系・日本語（例: 「農林料理師 Lv10 で解禁」「錬金術師 Lv30 で解禁」「鍛冶職人 Lv10 で解禁」）。
- **XP 付与（コイン 0C）**: 既存 `LifeSkillService.recordActivity` SPI を用い、`sourceId="fugu_life"`・新規 parent kind `"boss_processing"`（component 3）・`actionKey` = `boss_refine` / `boss_cook` / `boss_brew` / `boss_tool`、`reward branch = {JOB_XP}` のみ、`unitBaseMinor = 0`・`unitBaseXp = 8/40/55/20`。`COIN_PAYOUT`/`QUEST_PROGRESS`/`RUNE_XP` は eligible に含めない（コイン 0C・既存依頼/ルーンへの二重付与なし）。付与はサーバー確定時のみ（クラフト/調理/醸造/精錬の完了が確定した時点で 1 回）。拒否・キャンセル・失敗時は XP なし。付与失敗は進行を妨げない（ログのみ）。既存 B-245 の XP 曲線・メイン職 +20%・レベル跨ぎは既存エンジンに委譲。
- **D021**: 設置前に `footprint`（実際に BARRIER を置く全座標）について `BlockPlaceEvent` を発火（`canBuild=false`/キャンセルは拒否）し、`fugu_hunt_arena`（既存 `HuntColosseumService` 既定名と prefix 判定に準拠）と既存 `isRaidWorld` を拒否。拒否時はブロック変更 0・アイテム消費 0・炉ストア追加 0・演出 0。保護プラグインが無い通常世界の既存設置は維持。

## 3. レーン分割（ファイル非重複）

- **L1 `fugu-core-api` + `fugu-life`**（XP/SPI/精錬アイテム・精錬レシピの置き場所は下記）
  - `fugu-core-api` に純 Java ヘルパ `BossProcessingRewards`（XP 定数・actionKey・イベント生成・SHA-256 hex）を追加（既存 SPI `LifeSkillService` を利用、新規 SPI なし）。
  - `fugu-life`: `LifeCompanionUiService` に XP-only pricing 登録（`boss_refine` 8 / `boss_cook` 40 / `boss_brew` 55 / `boss_tool` 20、coin 0、branch は `JOB_XP` のみ）、parent spec `("fugu_life","boss_processing",3)` 登録、`LifeSkillService` 実体（`activityService`）を返すアクセサ。`FuguLifePlugin` で `LifeSkillService` を `ServicesManager` に登録/解除。
  - 精錬レシピ・リスナー・精錬残滓アイテムは `fugu-crafting`（既存作業台レシピ基盤と同モジュール。L4 で実装）に置く。
- **L2 `fugu-potions`（D021＋霊薬レベル解禁）**: `AlchemyCauldronManager`（`tryPlaceFurnace` 保護判定）、`AlchemyRecipeCatalog` または manager のレベル判定、Companion 調合経路、関連テスト。B-257 が編集中の `FuguPotionsPlugin.java` / `PotionListener.java` は原則触らない（必要な注入は manager 内で `ServicesManager.load(LifeSkillService.class)` を動的解決）。
- **L3 `fugu-cooking`（料理レベル解禁）**: `DishCatalog`/`RecipeMatcher` のレベル対応オーバーロード、`CookingGui`、`CookingCompanionBridge`、各ステーション（大釜/鉄板/厨房/燻製）、`CookingCommand`（管理 give は既存 config ゲートのみか要検討: OP 用はレベル無視でよいが、一般コマンド経路はレベル適用）、関連テスト。
- **L4 `fugu-crafting`（精錬＋砥石/補強レベル解禁）**: 精錬レシピ・リスナー・精錬残滓アイテム、`BossToolCraftListener` の BLACKSMITH Lv10 判定（手動・Crafter は fail-closed 拒否）、`CraftGui` 等の表示、XP 記録、関連テスト。B-257 が編集中の `CraftGuiListener.java` / `CraftLevelCommand.java` / `plugin.yml` は触らない。
- **L5 検証シナリオ/ドキュメント**: `distribution/live-test/scenarios/b268-boss-life-unlock.mjs` と overlay（ゲート ON）、検証記録。実装完了後に作成。

## 4. 完了条件

- [x] 精錬: 残滓1+石炭1→精錬残滓1（PDC `refined_id` 正規9種）、通常アイテム・不正PDC拒否、シフト/Crafter整合、XP 8/個・コイン0、既存保護維持。
- [x] Lv10/30 解禁: 料理4・霊薬4・道具2 が各職レベルで解禁/拒否、未解禁時の一覧非表示・消費なし、ゲート OFF は全員不可。
- [x] XP: 精錬8・料理40・霊薬55・砥石/補強20 XP、コイン0、失敗時なし、既存 B-245 の依頼/ルーンに影響なし（検証で検出した合成プローブのルーンXP副作用は `RegionProbeContext` で抑止）。
- [x] D021: `BlockPlaceEvent` キャンセル/`canBuild=false`/`fugu_hunt_arena` で設置拒否、BARRIER 0・消費0、通常世界は従来どおり。
- [x] 単体テスト（触った全モジュール `--rerun-tasks --no-daemon`）失敗0、独立パトロール 4 体 PASS（P0/P1=0）、最終差分パトロール 2 体 PASS（P0/P1=0）、2-Bot ライブ 2 回連続、実クライアント（ゲート ON 一時 overlay）2 回連続＋Visual QA PASS、検証記録・計画書 CLOSED 化、main 統合。
- [x] 本番・`pins.json`・秘密情報・`STATUS.md`/`NEXT-CONTEXT.md`（作業ブランチ）未接触。

## 5. 参照

- [B-251 計画書](B-251-BOSS-LIFE-CIRCULATION.md) §3.2.2〜3.2.7 / §3.7
- [B-251 検証記録](../audits/2026-12-19-B-251-verification.md)
- [B-245 計画書](B-245-FUGU-LIFE-REBORN.md) §3.2.2 / §3.4
- `fugu-life`: `LifeActivityService`, `LifeCompanionUiService`, `FuguLifePlugin`
- `fugu-cooking`: `DishCatalog`, `RecipeMatcher`, `CookingGui`, `CookingCompanionBridge`, `CauldronCookingManager`, `SkilletCookingManager`, `KitchenStationManager`
- `fugu-potions`: `AlchemyRecipeCatalog`, `AlchemyCauldronManager`, `AlchemyCompanionBridge`
- `fugu-crafting`: `BossToolCatalog`, `BossToolItems`, `BossToolRecipes`, `BossToolCraftListener`, `CraftGui`
