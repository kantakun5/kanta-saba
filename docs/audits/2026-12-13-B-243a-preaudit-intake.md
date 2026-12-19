# B-243a 初回最終監査（Astra 6.3 xhigh）受領・全指摘対応メモ

- **監査文書**: `C:\Users\12100f\Desktop\監査\B-243A-ENCHANT-AND-QOL-REBUILD.md`（2026-12-13 17:11）
- **初回判定**: **着工保留（P0=0 / P1=12 / P2=3）**
- **実装係モデル更新**: `ag-local-bridge/gemini-4-hydrogen#high`（ユーザー指示および最新 `main` `62dda19f` `AGENTS.md` L19 準拠）
- **他レーン稼働状況（17:14 時点）**:
  - 稼働中: `fugu-lounge` (`B-235`)、`fugu-cooking` (`B-246`)、`fugu-rpg` (`B-209`)、`fugu-blocks`/`fugu-contracts` (`B-233b`)、`fugu-tv` (`B-234b`)、`fugu-map`/`fugu-map-gateway`/`settings.gradle.kts` (`B-242d`)
  - 空き（非重複）: `fugu-enchant-bridge`、`fugu-combat`、`fugu-potions`、`fugu-raid`、`fugu-market`、`fugu-sign-shop`、`fugu-core-api`

## 全 12 P1 + 3 P2 の実コード照合＆解消方針

| ID | 実コード照合結果（main `62dda19f`） | V2 計画書での解消方針 |
|---|---|---|
| **P1-01** | `B153Lane2AEffectsAndLungeTest` L32-34,72,103,137,155 が `CURRENT_VERSION=3` 固定。`EnchantConfigMigration` v1→2→3 補正あり | 無修正 24 クラス要件を撤回し、`B153Lane2AEffectsAndLungeTest` の版数・v3→4 初回戻り値のみ限定例外としてユーザー承認を取得。他 23 クラスは無修正維持、v1/v2/v3→v4 往復＆異常設定・将来版非降格テスト追加 |
| **P1-02** | 実在キー確認済み: `fugu:enchant_true_*`（旧ペア含む）, `fugu:gacha_prize`, `fuguenchantbridge:unbreaking_base_max`, `fuguenchantbridge:binding_deaths_left`, `fuguenchantbridge:infinity_uses_used` | 計画書を実在キー名・名前空間・型へ完全修正し、別名二重書込み・移設を禁止 |
| **P1-03** | `ForgeAnvilListener` L59 LOWEST、`TridentEnchantBridgeListener` L218 HIGH、`EnchantLoreService` L103 再換算、`ToolEnchantListener` L472 自動修繕（`6×soft`）確認 | `BetterMending` で主手限定・AIR の block/item DENY 区別・`isInteractable()` 単独判定禁止・旧品拡張耐久正規化・`Player.calculateTotalExperiencePoints()` 照合・同一処理反映＆失敗時ロールバック・CD0 二重決済防止・表示区別を契約化 |
| **P1-04** | `FuguEnchantBridgePlugin`・`FuguCombatPlugin`・`FuguLoungePlugin`・`FuguCookingPlugin` は内部管理サービスを公開していない。`fugu-rpg` 闘技場既定は `fugu_hunt_arena`、`RaidDeathListener` は `HIGHEST` | 空きモジュール（`fugu-enchant-bridge`・`fugu-combat`・`fugu-potions`・`fugu-raid`）に副作用なしの最小読み取り口を追加し変更対象へ明記。稼働中レーン（`fugu-lounge`/`fugu-cooking`）との調整方針をユーザー確認 |
| **P1-05** | `PlacedEnchantSnapshotListener` L548 が `HIGHEST` でブロック除去＆AIR化、`StationListener` L487 / `CropListener` L186 が `MONITOR` で `blockList()` 消費、`LoungeProtectionListener`/`AlchemyCauldronListener`/`ShopListener`/`FeastProtectionListener` が `HIGH` | `CreeperRecover`（#12）の扱い（`B-243a-2` 分離 vs 全 25 一括 vs 厳格安全限定）をユーザー確認。採用時は所有権単一化・`PREPARED→再確認→無ドロップ除去→世代管理復元`・一括上書き禁止・異常停止再開境界を契約化 |
| **P1-06** | Paper `Chunk#addPluginChunkTicket` は同一プラグイン×チャンク 1 枚。WAL＋onDisable flush だけでは現物と DB の同時確定にならない | 同一チャンク 1 基制限（または参照カウント＋並行消費承認）、サーバー全体上限（24 基/24 チャンク・再開 4 チャンク/tick）、`opId` 状態遷移（`PREPARED→COMMITTED`/`REVIEW_REQUIRED`）、単調時計稼働区間減算、即時無人世代無効化を契約化 |
| **P1-07** | `fugu-core-plugin/config.yml` は `fugu_coin` / `scale: 2`（3,000/1,500/500 C = `300,000/150,000/50,000 minor`）。`CurrencyCore` L287 は key+player+currency+minor+reason でハッシュ照合 | 討伐終了時に順位・金額・キーを 1 TX で凍結。同点規則・参加最低条件・離脱者扱い・Core 未導入/非活性時無支払・送信不明時保留＆同内容冪等照会のみを契約化 |
| **P1-08** | Paper `26.2-87` の `libraries/org/xerial/sqlite-jdbc/3.49.1.0/sqlite-jdbc-3.49.1.0.jar` を確認。`FuguQoL` は `compileOnly(libs.sqlite.jdbc)` で重複回避し、`FuguCore`/`CoreProtect` は `softdepend`＋遅延アダプター隔離 | Core なし・任意依存なし配布物単体での起動・DB 作成・再起動を必須試験項目へ追加 |
| **P1-09** | `CauldronCookingManager.isCookingCauldron` は点火焚火上 `WATER_CAULDRON`、`MarketBoardManager` は `fugumarket:board_entity_id` PDC、`CombatDamageListener` L132 は `HIGH` で投射体 `markCombat` | #10 焚火上/調理/錬金釜除外＆単一排他（1個 vs 64個をユーザー確認）、#11 市況 PDC 除外＋`fuguqol:hidden_frame` 識別、#15 `HIGH` より前で `EntityDamageByEntityEvent` 自体をキャンセルし他プラグイン投射体除外 |
| **P1-10** | `main` `62dda19f` は 49 モジュール、`stage-prod-26.2.ps1` に `FuguCooking.jar` 等追加済み | Wave 0 で未追跡資料保全のうえ最新 `main` 同期、`FuguQolPlugin` 登録は担当 B 専任、`stage-prod-26.2.ps1` の 3 箇所（ビルド・コピー・OFF 時除去）すべて更新 |
| **P1-11** | `stage-prod-26.2.ps1 -Target auto -StageS10` は `ai-worker/` 書込＆スロット非固定、`rollback-26.2.ps1` は全体復元でない | `-Target auto -StageS10` 撤回。専用隔離検証環境（`%LOCALAPPDATA%\fugu-verify\b243a-sandbox`・`1126/25578/8465-8467`）または `slot-2` 限定配備＋全体スナップショット復元をユーザー確認 |
| **P1-12** | `live-test.ps1` L940 は実在 `.mjs` 必須、`FuguClientBotMod` は登録済みシナリオのみ | `distribution/live-test/scenarios/b243a-qol.mjs` 新設、全 25 機能の割当試験表（単体/2-Bot/実クライアント手動/異常停止復旧）と実測証拠・負荷上限基準を V2 に明記 |
| **P2-01〜03** | `AnvilEnchantListener` 分離・`DurabilityDisplay` 素材既定フォールバック・機能数＆`B-245` 重複確認 | V2 で通常金床表示/取得/消費の分離検証、損耗軽減後残量検証、機能数統一（2+23=25 または分割後数）＆後続台帳番号 `B-245` 衝突解消（`B-247+` 仮番へ改番） |
