# B-245b Fugu Life Wave 2 Slice 1 検証記録

- **作成日**: 2026-12-18
- **状態**: **`CLOSED PASS`**（実装・単体テスト・2-Bot ライブ 2 回連続・独立パトロール 4 班・検証スロット復元まで完了）
- **計画書**: [B-245b-LIFE-WAVE2-SLICE1.md](../batches/B-245b-LIFE-WAVE2-SLICE1.md)
- **親計画（凍結・未改変）**: [B-245-FUGU-LIFE-REBORN.md](../batches/B-245-FUGU-LIFE-REBORN.md) §4.3 Wave 2（`B-245b`）
- **親設計**: [B-245-LIFE-JOBS-REVIVAL-DESIGN.md](../design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md) §1.5 / §7
- **ブランチ / Worktree**: `feat/b245b-life-wave2` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b245b-life-wave2`（起点 `main` `47fdde5a`）
- **ユーザー確定（2026-12-18）**: 検証カタログ 24 候補の本番 v1 昇格／`LifeRuneXpSpi` はギルド依頼受取時に 30% 還元／報酬は手取り `net_minor` 実支給・国庫脚は記録のみ

---

## 1. 総合結果

| ゲート | 結果 | 根拠 |
|---|---|---|
| 単体テスト（触った 4 モジュール） | **PASS** | 合計 **881 テスト / failures=0 / errors=0 / skipped=0**（`fugu-life` 261 / `fugu-combat` 224 / `fugu-enchant-bridge` 193 / `fugu-rpg` 203） |
| `:fugu-life:verifyLifeArtifacts` | **PASS** | `verdict: PASS failures=0`、固定 11 クラス＋SPI 24 クラス実バイト照合、`dev/fugu/api/`・`dev/fugu/contracts/`・`org/sqlite/` 混入 0 |
| 2-Bot ライブテスト（fixture=false） | **PASS（2 回連続）** | Run 1 `20261218-231258-custom-p4948-b245b-life-slice1` / Run 2 `20261218-231359-custom-p15632-b245b-life-slice1`。各 `pass=true`、5/5 ステップ、`fuguOrViaErrorCount=0`、変更モジュール関連ログエラー 0 |
| 独立パトロール（並列 4 班） | **PASS** | A（life サービス）`0/0/4` / B（plugin+combat）`0/0/6` / C（BulkMiningGuard）`0/0/2` / D（境界・シナリオ）`0/0/9` — **全班 P0=0 / P1=0** |
| 検証スロット復元・利用権解放 | **PASS** | `slot-3` バックアップ 2,137 ファイル / 1,976,262,816 B、復元後 SHA-256 全一致（ok=2137 / missing=0 / extra=0 / diff=0）、Paper/クライアント残存 0、lease `lease-2f139c684465` 解放済み |
| 保護対象 | **未接触** | 本番 `26.2 - コピー`、`pins.json`、本番 Gateway/playit、本番プレイヤーデータ、凍結 3 文書（SHA 不変）、秘密情報、人 OP 名。検証ボットは `fugubot1` / `fugubot2` のみ |

### ビルド成果物（live 検証でステージした JAR）

| JAR | Size | SHA-256 |
|---|---:|---|
| `FuguLife-0.1.0-LIFE.jar` | 515,869 B | `8E30760F68CC794D7C944E5614F0CD65ACEF1D60AB97D621503362C34984FCED` |
| `FuguCombat-0.1.0-COMBAT.jar` | 842,091 B | `FAFF8FEDB6DE8FF36747E7A2778A3FEC1981B33C7C3E8A3E7315FB6A975A3805` |
| `FuguEnchantBridge-0.1.0-S10.jar` | 399,798 B | `480DE878222DC00504A9910A65E84A19FD4023697AB9C774F689BFEB4C364880` |
| `FuguRpg-0.1.0-S8.jar` | 464,909 B | `DF7C7205B866247469CC08D0C1A726A1494247F623A246B80AEA125DF494C8EB` |

---

## 2. 実装内容（計画書 §3 確定仕様との対応）

### 2.1 `fugu-life`（A1 サービス層＋A2 プラグイン配線）
- **本番カタログ v1**: `LifeCompanionUiService.productionCatalog()` に既存検証カタログ 24 候補をそのまま昇格（`questDefVersion=1` / `taxPolicyVersion="v1"` / fingerprint 同一）。`openUi` は `verification-fixture: false` でも当日 quest set が無ければ同一 Tx で 3 枠を実生成（`qgen:<dayKey>` journal、`state_version+1`、clock upsert）。既存 fixture 同意検証経路は維持。
- **採掘単価**: `LifeMiningRules.actionKeyFor(Material名)`（28 素材 → 7 actionKey、完全一致・未登録 null）、`LifeMiningPricing.productionTable()`（stone 300/4XP、dirt 200/3、ore_basic 1,000/14、ore_mid 1,600/20、diamond 4,000/45、emerald 5,500/60、ancient_debris 16,000/150、`maxCount=1`、枝 `{COIN_PAYOUT, JOB_XP, QUEST_PROGRESS}`、`RUNE_XP` 除外）。
- **採掘記録**: `recordMiningActivity(...)` が一意 nonce の canonical parent（`fugu_life:mined_block` 3 要素）・operationId・SHA-256 evidenceDigest で `LifeActivityService.recordActivity` を実行。`ACCEPTED` で outbox 変更コールバック。
- **Bukkit 側**: `LifeMiningListener`（MONITOR/ignoreCancelled・SURVIVAL のみ・設置マーカー消費・不変値捕捉後 DB エグゼキュータへ投入）、`LifePlacedBlockStore`（チャンク PDC `fugulife:placed_mining_blocks` LONG_ARRAY・上限 8192/チャンク）、`BukkitLifeCurrencyGateway`（`CurrencyService.postSourceRewardAsync` のみ・`ControlPlaneService` ACTIVE＋adoptedContext 必須・`fugu-life:`+outbox 冪等キー・`fugu_life_payout:`+kind・OK/COMMITTED のみ CONFIRMED、`INVALID_ARGUMENT` のみ PERMANENT_REJECTED、他は RETRYABLE_UNKNOWN）、`DynamicLifeRuneXpSpi`（呼出し毎に `LifeRuneXpSpi` 登録を遅延解決）。
- **依頼受取**: `handleC2S QUEST_CLAIM` を実処理へ接続。`QuestClaimService` に版チェック付き経路を追加し、journal 冪等 → integrity → 時計逆行 → `expectedVersion` → `questDefVersion` → `targetVersion` → 締切日 → `COMPLETED` → 原子的受理（`LIFE_QUEST` outbox `PENDING_SEND`・受理証跡・state_version+1・3 枠目完走ボーナス予約・journal・clock）を実施。受理時のみ `LifeRuneXpSpi.grantLifeRuneXp(player, floor(rewardXp*30/100), "life_quest", "life_quest:<day>:<slot>")` と outbox トリガー。
- **`LifePayoutDispatcher`**: `PENDING_SEND`/`UNKNOWN_PENDING` → `IN_FLIGHT` CAS（attempt/fence）→ Core 非同期送信 → `COMMITTED→CONFIRMED` / `RETRYABLE_UNKNOWN・例外→UNKNOWN_PENDING`（同一キー再照会）/ `PERMANENT_REJECTED→UNPROVABLE_QUARANTINED`。`net_minor<=0` は送信せず CONFIRMED、not ready は据え置き、再入防止・順序処理。
- **プラグイン**: 5 引数サービス構築（`DynamicLifeRuneXpSpi`＋outbox トリガー）、`BukkitLifeCurrencyGateway` / `LifePayoutDispatcher` / 採掘リスナー登録、`payout-retry-ticks`（既定 100 tick = 5 秒）の周期リトライ、`currency-id: fugu_coin` を config に追加。`onDisable` はタスク cancel → dispatcher 参照解除 → bridge 解除 → runtime shutdown → service close。
- **国庫脚**: `treasury_minor` は outbox に記録のみ（Slice 1 は送金しない）。

### 2.2 `fugu-combat`
- `LifeRuneXpProvider`（`LifeRuneXpSpi` 実装）を追加し、`FuguCombatPlugin.onEnable` で `ServicesManager.register`（既存 `unregisterAll(this)` で解除）。`(playerId, operationId)` の有界（10,000 件）重複排除（記録先行の at-most-once）、オンラインは `CombatTreeService.grantLifeXp(Player, amount)`（`lifeXpBonusPct`・SP 上昇時通知）、オフライン／切断競合は UUID 経路、例外は捕捉して WARNING。

### 2.3 `fugu-enchant-bridge` / `fugu-rpg`（BulkMiningGuard 統合）
- `fugu-enchant-bridge`: `MiningReentryGuard` を削除し、Efficiency AoE（`efficiency-aoe-max-extra-breaks` 正値、0 以下は理論上限）・forceBreak（1）・Aqua Tunnel（`depth`）を `BulkMiningGuard.shared()` へ統合。各経路は `tryAcquire`（TTL 5 秒、単調 generation、UUID operationId）→ 派生 1 ブロックごとに `tryConsume` → 失敗で即停止 → `finally release`。既存リース検出時は展開せず、`onSilkChestProc` も `currentLease` で抑止。`onQuit` は `enchant_` prefix のみ解放。
- `fugu-rpg`: `JobSkillVeinListener` の `breaking` セットを廃止し `BulkMiningGuard.shared()` へ統合（伐採 96・鉱脈 24・掘削 16 の既存 cap を `maxBlocks`、TTL 5 秒、`currentLease` でネスト抑止、`tryConsume` 失敗で停止、`finally release`）。`Material.isAir()` は AIR/CAVE_AIR/VOID_AIR 列挙比較へ置換（ヘッドレステスト互換・意味同一）。

### 2.4 検証ハーネス（検証専用）
- 新規 `distribution/live-test/scenarios/b245b-life-slice1.mjs` と `overlays/b245b-life-slice1.yml`。
  - クリーンアリーナ（`forceload` 後に 31×31 石床・air・`difficulty peaceful`・resistance）で `fugubot1` が diamond pickaxe によりサーバー設置石を 10 個採掘。
  - DB 読取専用検証（Python sqlite3 `mode=ro`）: config `verification-fixture: false`、当日 quest set/3 枠/7 jobs、ACTIVE MINER 依頼、採掘後の `job_progress.total_xp`・依頼 progress/status・branch claims・`life_payout_outbox` CONFIRMED/合計。
  - Mineflayer の `custom_payload` で `minecraft:register` 送信後に FLK1 `QuestClaim` バイナリを送信し、S2C `ActionResult` をパースして `CONFIRMED/OK` を確認。受理証跡 `life_quest_claim_acceptances`、`LIFE_QUEST` outbox CONFIRMED、`FuguCombat/players.yml` の `life-xp` 増加（baseline 差分、30% 端数切捨て）を検証。
  - 実行は毎回 `slot-3` をバックアップから復元＋4 JAR を一時配置＋クリーンな claim-proof 初期化（テストスロット内の `claim-proofs-anchor.json`・`claim-proofs.db` と専用一時台帳を削除/隔離）で実施し、終了後に全体復元。

---

## 3. 2-Bot ライブテスト（2 回連続 PASS）

- **コマンド**: `live-test.ps1 -Scenario b245b-life-slice1 -Target C:\Users\12100f\AppData\Local\fugu-verify\slot-3 -NoCoord -EstimateMinutes 10`（親が coord lease `lease-2f139c684465` を保持）
- **証跡**: [live-test-run1.json](2026-12-18-B-245b-slice1-evidence/live-test-run1.json) / [live-test-run2.json](2026-12-18-B-245b-slice1-evidence/live-test-run2.json)（元ファイルは `distribution/spikes/evidence/live-test/20261218-231258-custom-p4948-b245b-life-slice1.json` / `20261218-231359-custom-p15632-b245b-life-slice1.json`。gitignore 対象のため監査フォルダへコピー）

| 項目 | Run 1 | Run 2 |
|---|---|---|
| `pass` / ステップ | `true` / 5/5 PASS | `true` / 5/5 PASS |
| `fuguOrViaErrorCount` | `0` | `0` |
| 変更モジュール関連ログエラー（FuguLife/FuguCombat/FuguEnchantBridge/FuguRpg） | `0` | `0` |
| `newErrorCount`（環境外部） | 106（Mojang/PlaceholderAPI/Discord 等のネットワーク Permission denied / ProposalBridge 警告のみ） | 74（同左） |
| `configByteMatch` / `propertiesByteMatch` / `opsJsonMatch` / `viaJarsRemoved` | `true` ×4 | `true` ×4 |
| クエスト生成 | day=2026-12-18 / def=1 / miner slot=0 `b_miner_stone` goal=10 | 同左 |
| 採掘 | 石 10 個 → jobXp=40 / level=1 / 依頼 `COMPLETED` / `LIFE_PAY` outbox 10 行 `CONFIRMED` gross=3,000 minor（税 0） | 同左 |
| 依頼受取 | FLK1 `QuestClaim` → `ActionResult(CONFIRMED, OK)` / `LIFE_QUEST` outbox `CONFIRMED` gross=100,000 minor / questStatus=2 | 同左 |
| ルーン還元 | `life-xp` +75（250 XP の 30%、`players.yml`） | 同左 |
| `/life` 再実行 | エラーなし | エラーなし |

※ `newErrorCount` はサーバー起動時の認証・外部 API 到達失敗（`Failed to read from https://api.minecraftservices.com/publickeys ... Permission denied: getsockopt`、PlaceholderAPI チェックリスト取得失敗等、および既知の ProposalBridge DEVELOPMENT 警告）のみで、本バッチ変更モジュールのエラーは 0 件（Run 1/2 の `newErrorLines` を走査して確認）。

### 反ファーム・境界のライブ挙動
- 設置ブロックは生存設置時にチャンク PDC マーカーが付与され、破壊時に消費して無報酬（単体テストで pack/unpack と上限を検証）。サーバー `setblock` はプレイヤー設置ではないため報酬対象（ライブ検証で使用）。
- クリエイティブ等は `GameMode.SURVIVAL` 限定で除外、キャンセル済みは `ignoreCancelled=true` で無視。
- 課金/税: 今回の報酬はすべて日次累計 15,000 C 未満のため税 0（`net == gross`）。課税ケースは単体テストで既存 `LifePayoutCalculator` の検証を回帰。

---

## 4. 独立パトロール（4 班）

| 班 | モデル | 対象 | 判定 | P0/P1/P2 |
|---|---|---|---|---|
| A | `meta/muse-ember-1.1#max`（Read-Only 新規） | `LifeCompanionUiService` / `QuestClaimService` / `LifeMiningRules` / `LifeMiningPricing` / `LifePayoutDispatcher`＋テスト | PASS | 0 / 0 / 4 |
| B | `meta/muse-ember-1.1#max`（Read-Only 新規） | `fugu-life/plugin/**`・resources・テスト／`fugu-combat` `LifeRuneXpProvider`・`FuguCombatPlugin` | PASS | 0 / 0 / 6 |
| C | `meta/muse-ember-1.1#max`（Read-Only 新規） | `fugu-enchant-bridge` `ToolEnchantListener`/`MovementEnchantListener`・`MiningReentryGuard` 削除／`fugu-rpg` `JobSkillVeinListener`＋テスト | PASS | 0 / 0 / 2 |
| D | `opencode-go/subq-savant-1.4-free#max`（Read-Only 新規） | 差分境界・凍結 3 文書・テスト XML・`verifyLifeArtifacts`・ライブシナリオ静的レビュー | PASS | 0 / 0 / 9 |

### 検出 P2 の扱い
- **対応済み（検証・文書）**:
  - シナリオのチャネル登録（`minecraft:register` 送信）→ ライブで `fugu:life_s2c`/`fugu:life_hud_s2c` 受信と `QuestClaim` 成功を確認。
  - シナリオのアリーナ準備（`forceload` → fill → `difficulty peaceful` → resistance → 装備同期待ち）と採掘後の RCON サーバー側 air 確認・リトライ → 2 連続 PASS。
  - `life-xp` 検証を baseline 差分方式へ強化、未使用変数・デバッグシナリオ・失敗試行証跡を削除。
  - 計画書の正準親 ID / operationId 表記と `payout-retry-ticks` 既定値（5 秒）を実装に合わせて更新。
- **残置（次スライス候補・非ブロッカー）**:
  1. `LifeRuneXpProvider` のオンライン付与が `FuguLife` の DB スレッドから直接 `CombatTreeService.grantLifeXp` を呼ぶ（`CombatPlayer` 無同期 read-modify-write。実害は還元 XP 取りこぼし程度）。メインスレッド移送を推奨。
  2. `BukkitLifePluginRuntime.shutdown()` は 2 秒 await 後の `shutdownNow()` のみで再待機せず `service.close()` へ進むため、長時間 DB タスク実行中の disable で競合余地。
  3. `LifePayoutDispatcher` は `IN_FLIGHT` 滞留のタイムアウト/起動時復旧なし、`CONFIRMED` 遷移後の `QuestBonusReconciler` 再評価未トリガ。
  4. `handleQuestClaim` の評価順で slot 行欠損時に `expectedVersion` より先に `SLOT_NOT_COMPLETED` を返す（integrity VALID な 3 枠前提では到達困難な軽微差）。
  5. UI 経路の `OutcomeUnknownException`（commit 成否不明）時に受理済みでも再送が DUPLICATE になり、ルーン XP 還元が取りこぼされる可能性（コインは outbox 周期配送で回復）。
  6. `BukkitLifeCurrencyGateway` の防御的狭さ（`PostingResult` の Optional null 実装・入力 null 以外未検証）、`FuguLifePluginConnectionProofTest` が denylist 型で Bukkit 結合部（リスナー/プラグイン lifecycle）の直接単体テストなし。
  7. 反ファーム最小範囲の既知境界: 設置マーカーのピストン移動・爆発等による stale、1 チャンク 8,192 件上限、高価値バケット PDC・かまど/醸造ロット・同座標履歴等は未実装（計画 §2.2 / §6 に明記）。
  8. BulkMiningGuard: 同一主イベント上で JobSkill（HIGH）と Efficiency/Aqua（MONITOR）が順に別リースで展開する構造は残る（各 cap の和）。enchant 側リスナーのループ本体は直接実行テストではなく純ロジック＋共有ガード検証。
  9. ライブシナリオの運用前提: 当日抽選に MINER 依頼があること（2026-12-18 は slot0 `b_miner_stone` goal10、12-19 02:00 以降は slot2 `e_miner_diamond` goal3 で成立）、実行毎に `life.db` を初期化したクリーン断面から開始すること、02:00 跨ぎ・他レーンの同時スロット利用は不可。

---

## 5. 検証環境の復元・後片付け

- **使用スロット**: `slot-3`（`C:\Users\12100f\AppData\Local\fugu-verify\slot-3`、Paper 26.2 / RCON 25577）。`slot-1`・`slot-2`・本番 `26.2 - コピー` は未使用。
- **事前バックアップ**: `%LOCALAPPDATA%\Temp\opencode\b245b-slot3-backup-20261218`（2,137 ファイル / 1,976,262,816 B）＋ SHA-256 マニフェスト `b245b-slot3-manifest-20261218.tsv`。
- **一時変更（検証スロットのみ）**: 4 JAR 配置（上表 SHA）、`FuguCore/config.yml` は overlay（`companion-required: false`・`claim-proofs.external-ledger-path: ../b245b-life-claim-ledger.jsonl`）をハーネスが適用/復元、クリーン claim-proof 初期化のため `claim-proofs-anchor.json`・`claim-proofs.db` を一時削除（復元で回帰）。`FuguLife` データフォルダ・`life.db`・`FuguCombat/players.yml` の変更は復元で消去。
- **復元確認（最終）**: `robocopy /MIR /COPY:DAT` 後、全 2,137 ファイル SHA-256 照合 **ok=2137 / missing=0 / extra=0 / diff=0**。`plugins/FuguLife.jar`・`plugins/FuguLife/` 不在、`plugins/FuguRpg.jar` はバックアップ原本 SHA（`95549B44…CE94`）へ復帰、`slot-3` を参照する java プロセス 0、一時台帳 `%LOCALAPPDATA%\fugu-verify\b245b-life-claim-ledger.jsonl` 削除、coord lease `lease-2f139c684465` 解放済み。
- **保護対象確認**: 凍結 3 文書 SHA-256 不変（`B-245-FUGU-LIFE-REBORN.md` `2A0D…50A2` / `B-245-LIFE-JOBS-REVIVAL-DESIGN.md` `80DF…6337` / `2026-12-14-B-245-v9-resubmit-manifest.md` `C45A…9BDA`）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは未編集（main 統合後に更新）。`fugu-life-core` 固定 11 クラス・`fugu-core-api` SPI 署名は未変更。

---

## 6. コミット・統合・残作業

- ブランチコミット `7a136a0c` → `main` 取り込み `de2e5659` → `main` 統合 `b6a4782b`。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は `main` 側で本バッチ記録を追記して別コミット。
- 統合時点の `main` に別作業の未追跡ドキュメント 7 件（`docs/audits/2026-12-18-B-215-*`・`2026-12-18-raid-*`、`docs/batches/B-230-*`・`B-257-*`・`B-258-*`）が存在したが、本バッチとパス非重複のため未接触のまま統合した（`check-main-clean` は当該未追跡物のみで dirty 表示）。
- 次スライス候補: 上記 §4 残置 P2（特にルーン付与のメインスレッド移送、Dispatcher の起動時復旧・IN_FLIGHT タイムアウト、完走ボーナス再評価）、他 6 職の活動接続、残りの反ファーム完全版、国庫脚配送・`TreasuryBoostSpi`、`B-245b` 本体（Jobs/RPG 切替）。
