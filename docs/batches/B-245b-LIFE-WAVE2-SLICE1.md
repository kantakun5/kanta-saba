# B-245b: Fugu Life Wave 2 — 最小縦切り（採掘 1 活動 → 実 XP → 依頼進捗 → 報酬受取）計画書

- **作成日**: 2026-12-18
- **状態**: **`CLOSED PASS`（2026-12-18）** — 実装・単体テスト 881件 PASS・`:fugu-life:verifyLifeArtifacts` PASS・2-Bot ライブテスト 2 回連続 PASS（5/5 ステップ）・独立パトロール 4 班 PASS（A/B/C/D 全 P0=0/P1=0）・検証スロット復元（2,137 ファイル完全一致）・利用権解放まで完了
- **親計画（凍結・未改変）**: [B-245-FUGU-LIFE-REBORN.md](B-245-FUGU-LIFE-REBORN.md) §4.3 Wave 2（`B-245b`）
- **親設計**: [B-245-LIFE-JOBS-REVIVAL-DESIGN.md](../design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md) §1.5 / §7
- **前段**: [B-245c-LIFE-UI-HUD-WAVE3.md](B-245c-LIFE-UI-HUD-WAVE3.md)（`CLOSED PASS`・`main` 統合 `e1bd0538`／UI/HUD/FLV1/サーバー最小配線は実装済み・実効果は OFF）
- **ブランチ / Worktree**: `feat/b245b-life-wave2` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b245b-life-wave2`（起点 `main` `47fdde5a`）
- **レーン**: `ses_d920bc793ffeK2V1KxBu0yclXv`（modules=`fugu-life,fugu-combat,fugu-enchant-bridge,fugu-rpg,distribution,docs`）
- **ユーザー許可（2026-12-18）**: 「B-245b（Wave 2）の計画書を起票し、最小縦切りから実装。まず『採掘 1 活動 → 実 XP → 依頼進捗 → 報酬受取』＋ LifeRuneXpSpi の還元＋ BulkMiningGuard を 1 本通し、fixture なしで `/life` が動く状態」→ 「OKそれでいこう」

---

## 1. 目的

Wave 3（B-245c）で UI・HUD・通信土台は完成したが、`featureFlagsMask=0x00000000`・fixture 必須・実効果 OFF のため、実サーバーでは生活職を実利用できない。Wave 2 全体（全 7 職 × 全生活コンテンツ SPI 接続）は大きいため、**採掘師 1 職の実動線を最後まで通す最小縦切り（Slice 1）** を先に完成させ、fixture なしで `/life` が動作し、実 XP・依頼進捗・報酬受取・生活ルーン還元・一括採掘ガードまでが実機で成立することを実証する。

## 2. ゴール / 非ゴール

### 2.1 ゴール（Slice 1）
1. **fixture なしの `/life`**: `verification-fixture: false`（本番既定）でも、初回 `/life`／参加時に本番依頼カタログ v1 から当日の 3 枠を実生成し、`FuguLifeScreen` を表示できる。
2. **採掘師の実活動記録**: サバイバルの自然ブロック破壊（`BlockBreakEvent`）を `fugu-life` が捕捉し、`ActionPricingTable`（凍結設計 §3.2.2 の確定単価）で `LifeActivityService.recordActivity` を実行する。
   - 対象: 採掘師の石/深地系・土砂系・基本鉱石（石炭/銅/鉄/ネザークォーツ）・中位鉱石（金/赤石/ラピス）・ダイヤ・エメラルド・古代の残骸。
   - 枝: `JOB_XP` / `COIN_PAYOUT` / `QUEST_PROGRESS`。`RUNE_XP` は既存 `LifeRuneListener` が採掘をカバー済みのため **二重計上防止で対象外**。
   - 反ファーム最小: クリエイティブ/スペクテイター/キャンセル済みを除外、プレイヤー設置ブロック除外（チャンク PDC による永続マーカー）。ピストン移動・高価値バケット PDC 等の完全対策は後続スライス（§4 残件）。
3. **実 XP・依頼進捗**: `LifeActivityService` の既存原子的実装で `life_job_progress`（レベルアップ含む）と当日依頼（`life_daily_quests` の進捗、`ACTIVE→COMPLETED`）を更新する。
4. **報酬受取**: `FuguLifeScreen` の `QUEST_CLAIM`（FLK1 0x05）を既存の `QuestClaimService`（ウィンドウ検証・受理証跡・`life_payout_outbox` `PENDING_SEND`・完走ボーナス予約）へ接続し、UI から受取できるようにする。
5. **実コイン支給**: `life_payout_outbox` を Core `CurrencyService.postSourceRewardAsync`（`fugu_coin`）へ配送する `LifePayoutDispatcher` を実装し、冪等キー = outbox `idempotency_key` で `PENDING_SEND → IN_FLIGHT → CONFIRMED`（不明時は `UNKNOWN_PENDING` として同キー再照会リトライ）を実行する。プレイヤーには `net_minor` を支給する。
6. **LifeRuneXpSpi の実提供者**: `fugu-combat` に `LifeRuneXpSpi` 実装を追加・`ServicesManager` 登録し、`CombatTreeService.grantLifeXp(Player, amount)`（生活ルーン XP、`lifeXpBonusPct`・SP 上昇時のみ通知）へ接続する。`operationId` 単位の重複排除付き。
   - Slice 1 の実加算経路: **ギルド依頼の受取時**に依頼報酬 XP の 30% を還元（`LifeRuneListener` 非カバー活動「ギルド依頼」）。採掘活動の `RUNE_XP` 枝は二重計上のため呼ばない。
7. **BulkMiningGuard の JVM 共有**: `BulkMiningGuard.shared()` を `fugu-enchant-bridge`（Efficiency AoE・Aqua Tunnel・forceBreak）と `fugu-rpg`（`JobSkillVeinListener` の鉱脈/伐採/掘削一括）で共有し、親リース取得・派生 1 ブロックごとの `tryConsume`・上限到達/期限切れで停止・ネスト展開抑止を統一する。
8. **完了検証**: 触ったモジュールの単体テスト全実行、2-Bot/実クライアントライブ検証 2 回連続 PASS、独立パトロール（`ember`×3＋`subq-savant`×1）、独立 Visual QA（実クライアントスクショを取得した場合）、検証スロット完全復元、計画書 CLOSED 化、`main` 統合、`STATUS.md` / `NEXT-CONTEXT.md` 更新は `main` 側で実施。

### 2.2 非ゴール（Slice 1 でやらないこと）
- 採掘師以外の 6 職の実活動接続（カタログ上は全 7 職テンプレートを持ち抽選は成立させるが、進捗接続は採掘師のみ）。
- 錬金・釣り・料理・鍛造・クラフト・建築・探索・島嶼コンテンツの SPI 接続。
- 実スキル効果 14 技（`CAST_SKILL` は引き続き `FEATURE_DISABLED`）、同意の実作用、建築ワンド実施工、フィールド修理、依頼リロールの実接続、マイルストーン受取の実接続。
- 有料メイン職切替（`FEATURE_DISABLED_PAID_SWITCH` 維持）、`TreasuryBoostSpi` 実作用、`CombatModeQuerySpi`。
- 国庫 50% 取り分の実入金（outbox に `treasury_minor` を記録するだけとし、Slice 1 は手取り `net_minor` の支給のみ。国庫・焼却脚の完全配送は次スライス）。
- `fugu-jobs-bridge` の Jobs softdepend 化・`fugu-rpg` の旧 `/js1` `/js2` 抑止/フォワード。
- 高価値バケット PDC・ピストン移動・製造機除外・かまど/醸造ロット等の完全反ファーム、`LifeRuneListener` 側の改変。
- 本番 `26.2 - コピー`・`pins.json`・本番プレイヤーデータ・凍結 3 文書・`fugu-life-core` 固定 11 クラス・`fugu-core-api` の既存 SPI 署名。

---

## 3. 確認が必要な仕様（いまの値 / 案 / 理由）

> **2026-12-18 ユーザー確認済み**: #1 は「検証カタログを本番 v1 へ昇格」、#3 は「ギルド依頼の受取時に 30% 還元」、#4 は「手取り支給のみ・国庫は記録だけ」で確定。#2・#5・#6 は凍結設計の確定値と最小反ファーム方針どおり。

| # | 項目 | いまの値 | 案（推奨） | 理由 |
|---|---|---|---|---|
| 1 | 本番依頼カタログ v1（`questDefVersion=1`） | 検証 fixture カタログ 24 候補（tier0 7 職 各 goal 10・1,000 C・250 XP、tier1 9 候補 goal 5・2,500 C・600 XP、tier2 7 候補 goal 3・4,000 C・1,200 XP）のみ存在し、本番カタログは未定義。依頼報酬合計 10,000 C（完走 2,500 C・500 XP 含む）と税制は凍結設計で確定済み | この 24 候補を **本番カタログ v1 として正式昇格**（ID・goal・報酬は同一、fingerprint も同一）。進捗は既存 `LifeActivityService.computeQuestItems` の「同一職の有効依頼へ `event.count()` 加算」ルールをそのまま使用（採掘師の活動が採掘師テンプレートの進捗に入る）。採掘師以外の職テンプレートは抽選成立用に残し進捗接続は後続 | 凍結設計 §3.2.3 の確定報酬（1,000/2,500/4,000＋完走 2,500 C）と一致し、既に実機検証済みの表示・進捗計算をそのまま本番昇格できる。新規数値の追加決めが不要。fixture と本番の catalog fingerprint が一致するため履歴整合も単純 |
| 2 | 採掘単価・XP・対象枝 | 凍結設計 §3.2.2 の確定値: 石/深層岩/凝灰岩/ブラックストーン `3 C`/`4 XP`、土/草/砂/砂利/粘土 `2 C`/`3 XP`、石炭/銅/鉄/ネザークォーツ `10 C`/`14 XP`、金/赤石/ラピス `16 C`/`20 XP`、ダイヤ `40 C`/`45 XP`、エメラルド `55 C`/`60 XP`、古代の残骸 `160 C`/`150 XP`。`ActionPricingTable.maxCount` と枝集合は未登録 | 上記 7 区分を `miner_stone` / `miner_dirt` / `miner_ore_basic` / `miner_ore_mid` / `miner_diamond` / `miner_emerald` / `miner_ancient_debris` として登録。1 ブロック破壊イベント = `count=1`・`maxCount=1`。`eligibleBranches = {COIN_PAYOUT, JOB_XP, QUEST_PROGRESS}`（`RUNE_XP` は `LifeRuneListener` と二重計上のため除外、`BYPRODUCT` なし）。`taxPolicyVersion="v1"` | 凍結設計の単一確定値のみを使用し、範囲単価・暗黙補間は持ち込まない。`maxCount=1` で同時複数ブロック申告による水増しを封じる |
| 3 | `LifeRuneXpSpi` 還元の Slice 1 実経路 | SPI 型・`NOOP` のみ存在。実提供者なし。凍結設計は「`LifeRuneListener` 非カバー活動（鍛造・クラフト・錬金・料理・探検・ギルド依頼）のみ 30% 還元、SP 上昇時のみ通知」 | **ギルド依頼の受取確定時**に、その枠の報酬 XP の 30%（端数切捨て）を生活ルーン XP として `grantLifeRuneXp(playerId, amount, "life_quest", "life_quest:"+dayKey+":"+slot)` で還元（受理 `ACCEPTED` 時のみ・同一 `operationId` は提供者側で重複排除）。通知は `CombatTreeService.grantLifeXp(Player, amount)` の SP 上昇時メッセージに従う | 採掘は `LifeRuneListener` がカバー済みのため採掘 `RUNE_XP` 枝を使えない。Slice 1 で実際に通る非カバー活動はギルド依頼であり、受取動線に自然に乗る。30% は凍結設計の既定値 |
| 4 | 報酬コイン支給と国庫脚 | outbox に `gross/net/tax/treasury/burn_minor` を記録するが、配送コードなし。Core 通貨は `CurrencyService`（`currency-id: fugu_coin`） | プレイヤーへは `net_minor` を `CurrencyService.postSourceRewardAsync`（idempotency key = `fugu-life:` + outbox `idempotency_key`、reason = `fugu_life_payout:` + `payout_kind`）で支給。`treasury_minor` は outbox に記録のみで Slice 1 では国庫入金しない（税は実質全額バーン＝インフレ側に倒れない安全側）。`LifePayoutDispatcher` は `ControlPlaneService` の `ACTIVE` かつ採用済み `ControlContext` がある時のみ送信し、不明時は `UNKNOWN_PENDING` で同一キー再照会リトライ | 最小縦切りで安全に「手取りが実際に増える」ことを成立させる。国庫 50% 入金は `TreasuryBoostSpi` 設計・本番国庫口座の確認と合わせて次スライスに分離（`treasury_minor` は欠損せず記録される） |
| 5 | `BulkMiningGuard` の適用範囲と上限 | 型のみ存在・未使用。ローカルに `fugu-enchant-bridge` の `MiningReentryGuard` と `fugu-rpg` の `breaking` セットが別々に存在 | `BulkMiningGuard.shared()` を両モジュールで共有。各一括処理の先頭で `tryAcquire(player, operationId, generation, maxBlocks, ttl)`（`maxBlocks` は既存のループ上限: Efficiency `efficiency-aoe-max-extra-breaks`、Aqua `aqua-tunnel-max-breaks`、Vein は収集対象件数/cap（伐採 96・鉱脈 24・掘削 16）、forceBreak は 1）、派生 `breakBlock` ごとに `tryConsume(lease, 1)` が false なら即停止、`finally` で `release`。派生イベント側は既存リースを検出して追加の一括展開を開始しない。TTL は **5 秒**（同期ループの安全上限） | P1-03 の「同一実 JVM 共有・上限制御・ネスト抑止」を最小構成で実証できる。既存の上限値をそのまま使うため新規調整値は TTL 5 秒のみ |
| 6 | 反ファーム最小範囲 | 設計は `LifePlacedBlockTracker`（自家設置＋製造機＋ピストン除外）・高価値バケット PDC 等を要求 | Slice 1 は「サバイバルのみ」「キャンセル済み無視」「プレイヤー設置ブロックはチャンク PDC 永続マーカーで除外（破壊時にマーカー消費）」「同一ブロック破壊イベントは operationId で一意」「`LifePayoutCalculator` の 60 秒減衰・日次累進税は既存実装のまま」まで。ピストン移動・高価値バケット PDC・かまど/醸造ロットは後続 | 最小縦切りを過度に膨らませず、最低限の無限増殖（設置→破壊）を塞ぐ。残件は §4 に明記 |

---

## 4. スコープ詳細（ファイル単位）

### 4.1 `fugu-life`（中心モジュール）
- **依頼カタログ本番化**: `LifeCompanionUiService.verificationCatalog()` を本番でも利用できる `productionCatalog()` として公開整理（同一 24 候補・`questDefVersion=1`・`taxPolicyVersion="v1"`）。`openUi` の `!verificationFixture` 分岐で「当日の quest set が無ければ実生成（seed）」するよう変更（fixture 時は従来の verification seed と同意検証を維持）。
- **本番採掘単価テーブル**: `ActionPricingTable` へ 7 区分を登録する `LifeMiningPricing.productionTable()` を新設（単価は §3 #2）。`LifeActivityService` を `LifeSingleWriterSqliteEngine`（UI サービスと同一エンジン）で生成し、`RegisteredSourceRegistry` へ source `fugu_life` を登録（parentId ドメイン `fugu_life`）、`catalogResolver` は本番カタログ解決、`maintenance` は `() -> false`（Slice 1 固定、後続で ControlPlane 連携）。
- **採掘イベントリスナー**: 新規 `LifeMiningListener`（Bukkit）＋純判定クラス（単体テスト可能な `LifeMiningRules`）。`BlockBreakEvent`（MONITOR, ignoreCancelled）でサバイバルに限定し、素材→actionKey を完全一致で分類（未登録素材は無視）。設置マーカーがあれば消費して無報酬。`LifeActivityEvent`（source=`fugu_life`, job=`MINER`, count=1, requested=`{COIN_PAYOUT, JOB_XP, QUEST_PROGRESS}`, canonicalParentId=`fugu_life:mined_block:v1:3:<worldId>/<x_y_z>/<nonce>`（3 コンポーネント）, operationId=`mine:<playerId>:<nonce>`）を DB エグゼキュータ上で `recordActivity`。成功時は outbox 配送をトリガー。プレイヤーが離席/リロードしても DB スレッド処理は継続（`runtime.submitDbTask`、飽和時はドロップしログ）。
- **設置ブロック追跡**: 新規 `LifePlacedBlocks`（チャンク PDC の `fugu_life:placed` 等、既存 `LifeRuneListener` と別キー）。`BlockPlaceEvent` で採掘対象素材の座標を記録、破壊時に消費。`BlockBreakEvent` で除去。
- **依頼受取の実接続**: `LifeCompanionUiService.handleC2S` の `QuestClaim` を `handleQuestClaim` に変更。設計評価順（⓪ journal 冪等 → ⓪.5 quest set 健全性 → ⓪.8 時計逆行 → ①`expectedVersion` → ②`questDefVersion` → ③`targetVersion` → 枠 `COMPLETED` 確認 → `QuestClaimService` 相当の原子的受理・受理証跡・outbox・完走ボーナス予約）を満たす。既存 `QuestClaimService` を拡張またはラッパーで expectedVersion/questDefVersion/targetVersion を検証する。成功時は `ACTION_RESULT(CONFIRMED)` + 最新 STATE_PAGE + HUD_SNAPSHOT を返し、`LifeRuneXpSpi` へ依頼還元を通知、outbox 配送をトリガー。
- **`LifePayoutDispatcher`**: 新規。`life_payout_outbox` の `PENDING_SEND` / `UNKNOWN_PENDING` を処理。`PENDING_SEND → IN_FLIGHT`（`attempt_no/attempt_count=1`, `fence_epoch=1`, `in_flight_recorded_at_ms=now`）→ Core 呼び出し（非同期）→ 成功 `CONFIRMED`、不明/一時失敗 `UNKNOWN_PENDING`。DB 更新は `LifeSingleWriterSqliteEngine` のトランザクションで行う。Core 未接続・`CoreLocalState != ACTIVE` は `PENDING_SEND` のまま据え置き。周期リトライ（既定 100 tick = 5 秒・`payout-retry-ticks` で設定可、参加/活動/受取時にも即時トリガー）。`deployment_id/control_epoch` は outbox 既存行の値を保持（sandbox 定数が入っているが Slice 1 は照合に使わず、後続で実 deployment/control へ差し替え）。
- **プラグイン配線**: `FuguLifePlugin` で `LifeMiningListener` 登録、`LifePayoutDispatcher` 起動/停止、`LifeMiningService` へ `ServicesManager` から `LifeRuneXpSpi` を任意取得（未登録でも動作、還元スキップ）。`config.yml` に `currency-id: fugu_coin` 追加（既定 `fugu_coin`）。`plugin.yml` の説明文を Slice 1 の実態に合わせ更新（`FuguLifePluginConnectionProofTest` の「FORBIDDEN `dev.fugu.api` 参照」チェックは Slice 1 の許可参照へ更新し、Jobs/RPG 直接参照禁止・同期 Vault 禁止は維持）。
- **単体テスト**: 本番カタログ生成（fixture なし `openUi`）、採掘分類・単価・枝、設置除外、`QuestClaim` 実接続（正常・冪等・版不一致・時計逆行・未完了一括拒否）、`LifePayoutDispatcher`（fake CurrencyService で成功・不明→再照会・非 ACTIVE 据え置き・冪等キー）、`LifeRuneXpSpi` 呼出し（受取時 30%・重複呼出しなし・NOOP 未登録時安全）、既存テストの回帰更新。

### 4.2 `fugu-combat`
- `LifeRuneXpSpi` 実装 `LifeRuneXpProvider`（新規）: `(playerId, operationId)` 重複排除（有界マップ）、`amount<=0`・`operationId` 空は無視、`CombatTreeService.grantLifeXp(Player, amount)`（オンライン時は `lifeXpBonusPct` と SP 上昇時メッセージ付き）／オフライン時は `grantLifeXp(UUID, amount)`。`FuguCombatPlugin.onEnable` で `ServicesManager.register(LifeRuneXpSpi.class, provider, this, ServicePriority.Normal)`、`onDisable` の `unregisterAll(this)` で解除。
- 単体テスト: 提供者登録/重複排除/0 以下無視/SP 上昇時のみ通知（既存 `grantLifeXp` 経路の回帰を含む）。

### 4.3 `fugu-enchant-bridge`
- `ToolEnchantListener`（Efficiency AoE・forceBreak）と `MovementEnchantListener`（Aqua Tunnel）を `BulkMiningGuard.shared()` ベースへ変更。既存 `MiningReentryGuard` は後方互換/テスト用に残すか撤去（テスト更新）。派生イベントで追加展開しないこと、上限消費で停止すること、例外時も `release` することを単体テストで固定（既存テストの回帰更新）。

### 4.4 `fugu-rpg`
- `JobSkillVeinListener` を `BulkMiningGuard.shared()` ベースへ変更（`breaking` セット置換、伐採 96・鉱脈 24・掘削 16 の既存 cap を `maxBlocks` として設定、`tryConsume` 失敗で停止、`release` 徹底）。受け入れテスト/既存テストを更新。

### 4.5 `distribution`（検証スクリプト）
- 新規 `distribution/live-test/scenarios/b245b-life-slice1.mjs`（2-Bot・fixture なし・`FuguLife` 実 JAR）: サーバー起動後 `plugins/FuguLife/config.yml` が `verification-fixture: false` で動作すること、`/life` が実カタログで当日依頼を生成すること、fugubot1 が採掘（RCON `setblock` + Mineflayer `bot.dig`）→ DB で `life_activity_parents` / `life_job_progress` 上昇 / 依頼進捗 / outbox 生成 / 報酬 `CONFIRMED`（`FuguCore` 通貨残高）を検証。受取操作は実クライアント側シナリオで補完するか、Slice 1 の検証方式を実装時に確定（§5）。
- 必要に応じ overlay（`companion-required: false` 等）を新規追加。既存シナリオ・`live-test.ps1` の他シナリオ挙動は不変。

### 4.6 検証・記録
- 単体テスト: 触ったモジュール全実行（`fugu-life`, `fugu-combat`, `fugu-enchant-bridge`, `fugu-rpg`、必要なら `fugu-core-api` 回帰）。既知環境依存 2 件を除き全 PASS。
- ライブ検証: Slice 1 シナリオ 2 回連続 PASS（検証スロットは coord 予約キュー経由・事前バックアップ・終了時 SHA 完全復元）。実クライアントで受取 UI の動作・スクショ確認が必要な場合は `real-client-test.ps1` の Slice 1 シナリオを追加して取得。
- 独立パトロール: `meta/muse-ember-1.1#max` ×3 ＋ `opencode-go/subq-savant-1.4-free#max` ×1（Read-Only・新規・観点分割）。Visual QA はスクショ取得時のみ画像入力モデルで実施。
- 監査ログ `docs/audits/2026-12-18-B-245b-slice1-verification.md` 作成後、計画書 CLOSED 化・コミット → `merge` リース → `main` 統合 → `STATUS.md`/`NEXT-CONTEXT.md` へ記録（main 側でのみ）。

---

## 5. 検証結果（2026-12-18・詳細は [監査ログ](../audits/2026-12-18-B-245b-slice1-verification.md)）
- **単体テスト**: `fugu-life` 261 / `fugu-combat` 224 / `fugu-enchant-bridge` 193 / `fugu-rpg` 203 = **881 件全 PASS**（failures=0 / errors=0 / skipped=0）、`:fugu-life:verifyLifeArtifacts` PASS。
- **2-Bot ライブテスト 2 回連続 PASS**: `live-test.ps1 -Scenario b245b-life-slice1`（2,137 ファイル復元スロット・`verification-fixture: false`）。各回 5/5 ステップ PASS・`fuguOrViaErrorCount=0`・変更モジュール関連ログエラー 0。
  - 実測: 実依頼 seed（day=2026-12-18・miner slot0 `b_miner_stone` goal=10）→ 石 10 個採掘 → `jobXp=40`・依頼 `COMPLETED`・`LIFE_PAY` outbox 10 行 `CONFIRMED`（gross=net=3,000 minor）→ FLK1 `QUEST_CLAIM` 送信 → `ActionResult CONFIRMED/OK` → `LIFE_QUEST` outbox `CONFIRMED`（gross=net=100,000 minor）→ `LifeRuneXpSpi` 経由で生活ルーン XP +75（250 XP の 30%）を `FuguCombat/players.yml` に確認。
- **独立パトロール 4 班 PASS**: A（life サービス）P2=4 / B（plugin+combat）P2=6 / C（BulkMiningGuard）P2=2 / D（境界・シナリオ）P2=9。P0/P1=0。
  - 対応済み P2: シナリオの C2S チャネル登録・アリーナ `forceload`/平和 difficulty・ルーン XP の baseline 差分検証・計画書の正準親 ID/周期表記修正・デバッグ用一時物削除。
  - 残置 P2（次スライス候補）: `LifeRuneXpSpi` 還元が DB スレッドから `CombatTreeService` を直接呼ぶ（メインスレッド移送が望ましい）／`LifePayoutDispatcher` の `IN_FLIGHT` 滞留タイムアウト・起動時復旧なし・CONFIRMED 後の完走ボーナス再評価未トリガ／`BukkitLifeCurrencyGateway` の防御的狭さ／UI ambiguous commit 時のルーン XP 取りこぼし可能性／BulkMiningGuard の同一主イベント逐次展開（各 cap の和）／設置マーカーのピストン移動・8192 上限／ライブシナリオの日次 MINER 抽選依存（12-18: slot0 goal10、12-19 02:00 以降: slot2 goal3 で成立）・DB は実行毎に初期化前提。
- **検証環境**: `slot-3` を予約キュー経由で 1 回使用（lease `lease-2f139c684465`）。実行前に 2,137 ファイルをバックアップ＋SHA-256 マニフェスト化し、終了後に `robocopy /MIR` 復元・全件 SHA-256 一致（ok=2137 / missing=0 / extra=0 / diff=0）を確認、外部一時台帳削除・利用権解放済み。本番・凍結 3 文書・秘密情報・人 OP 名は未接触。

## 6. 残件・リスク（Slice 1 完了後に残るもの）
- 他 6 職の実活動接続、実スキル 14 技、同意実作用、ワンド実施工、修理、リロール、マイルストーン受取、有料メイン切替。
- 報酬 outbox の国庫 50% 入金、`TreasuryBoostSpi`、Core 拡張の正式な deployment/control_epoch 照合と起動時復旧手順（Slice 1 は idempotent source reward + outbox 再照会の最小リレー）。
- 反ファーム完全版（ピストン移動・高価値バケット PDC・かまど/醸造ロット・同座標 15 分履歴等）、建築士・探検家の初回発見例外。
- `FuguJobsBridge` 分離・`FuguRpg` 旧 `/js1` `/js2` 抑止/フォワード、本番配備（明示 OK 待ち）。
