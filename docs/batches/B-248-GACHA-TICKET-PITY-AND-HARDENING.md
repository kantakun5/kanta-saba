> V5.4提出原本とは別の独立監査作業稿。元SHA・過去PASSは歴史記録、実行や承認ではない。

# B-248 ガチャ券確定天井（5 経路）＆既存上振れ天井 50 連化＆Companion UI ＆ B-222 既知欠陥是正（V5.4）

- **状態**: **`B-248_INTEGRATION_CLOSED`（`main` 統合 `ce52c2514098e30c0d7bec309de1bfcc2feef1e7`・2026-12-15）**。Gate 3 `VERIFIED_PENDING_MERGE` ＋独立 Visual QA PASS ＋統合後単体テスト PASS まで完了。**本番 `26.2 - コピー` は未反映**のため既知欠陥閉鎖件数には算入せず、実クライアント最終手触り確認はユーザー担当。
- **作成日 / 改訂日**: 2026-12-13（V5.4-R4 着工確定: 2026-12-14 17:17 JST）
- **ブランチ / 隔離 worktree**: `feat/b248-gacha-ticket-pity` (`C:\Users\12100f\.local\share\opencode\worktree\779a04\b248-gacha-ticket-pity`)
- **着工時基線コミット**: `HEAD == main == a241d972f969632f58383b407791665952fa5243`（最新 `AGENTS.md` 4 体異種パトロール規定まで Fast-Forward 同期済み。Dot R4 監査時基線は `1189582bf0ce51ac61e553fb93e7179ac866f7d5`。各ゲート直前に `git rev-parse main` を再照合する）
- **レーン ID**: `ses-b248-gacha-ticket-pity`
- **関連文書（同一 V5.4 版・3 文書の実 SHA-256 は反映表および提出報告で固定）**:
  - 技術設計書（V5.4）: [2026-12-13-B-248-design.md](../audits/2026-12-13-B-248-design.md)
  - 監査指摘 1対1 反映表（V5.4）: [2026-12-13-B-248-recheck-resolution.md](../audits/2026-12-13-B-248-recheck-resolution.md)
- **対象モジュール（6 Gradle モジュール＋`distribution`）**: `fugu-gacha`, `fugu-mob-bridge`, `fugu-enchant-bridge`, `fugu-rpg`（`JobSkillCastNet.java` および単体テストのみ・Gate 2 で事前承認取得、未承認時は投網天井を OFF／別票分離）, `fugu-companion-client`, `fugu-companion-fabric`, `distribution`（`fugu-coord.ps1` 登録済み）
- **独立判定の扱い**: 本文書・設計書・反映表の記述は提出側の V5.4 改訂内容であり、Gate 1 の通過・既知 P0 閉鎖の独立判定には転用しない。

---

## 1. ゴール / 非ゴール

### ゴール
1. **新「ガチャ券確定天井」5 経路を SQLite WAL 台帳 `gacha-ledger.db`（`synchronous=FULL`）で管理**する（SQLite 単一 TX の確定範囲は台帳内の ID・結果・天井・受取権・セッション・日次枠までに厳密限定し、プレイヤー保存データ・Core 経済 DB・`casino.db` との境界は契約 1〜5 の事前予約・相関保存証明・跨 DB 再構成・不明時保留で安全化する）。
   - **宝箱開封 (`CHEST`)**: **10 個目**で確定（9 連続ハズレの次）／OW・END 原比率 ×1／自然ワールド肯定リスト＋**生成来歴が独立確認された個体に限定（候補刻印は単独証拠ではない。`ChunkPopulateEvent` でバニラ `minecraft:chests/*` 未設置箱個体へ刻印した `fugugacha:natural_chest_provenance` は候補の記録のみ。別経路で同じ表が設定された個体と区別できる実効構成の独立証拠を要する。`StructurePiece` や `LootGenerateEvent#isPlugin()` を自然生成来歴と同一視せず廃止）**＋現行 `fugugacha:player_placed_chest`（旧互換 `fugu:player_placed_chest` 含む）拒否＋取消済み/遅着イベント拒否＋ダブルチェスト最小座標 `canonicalCoords`・片側印非伝播・両座標独立検証＆同時 claim・破壊/爆発/ピストン失効。生成時証跡のない旧箱は `PROVENANCE_UNVERIFIED_SKIPPED`（`drop_pity_metrics` 集計）として `SUPPLY_ZERO` と分離し天井非進行。稼働 Paper 版と実効プラグイン構成で他由来を刻印しない独立証拠が揃うまで新しい天井は既定 OFF。証明不能なら `drop-pity.chest.enabled: false`（Fail-Closed OFF）。既存 `rollTickets` の自然確率抽選は不変。
   - **シルク採掘 (`SILK`)**: **`ToolEnchantListener.onSilkChestProc` の既存抽選確率通過直後（`trySilkChestRoll` 呼出点・`onBreakSilk` とは独立）**の試行 **10 回目**で確定（宝箱座標 claim 非流用・独立カウント・権威ある `BlockBreakEvent` 単位の `attemptId` を引き継ぎ二重通知で新 UUID を採らない・旧無 ID シムは `UNAVAILABLE`）／OW 原比率 ×1。
   - **釣り＋漁師「投網」(`FISHING`)**: **宝釣り Lv 連動 50〜12 回**（`clamp(floor(2.5 / GachaFishingOdds.ticketChance(luck)), 12, 50)`、試行開始時スナップショット固定）。**通常ドロップ率と天井の適格表を単一統一**：閉水域（`openWater == false`）は `GachaFishingOdds.effectiveLuck(player, false) == 0` により宝釣り補正 0 だが基礎率 `2.0%` が残るため天井も上限 `50` で進行。竿釣りは `fish-rod:<caughtEntityUuid>`、投網は Gate 2 事前承認時に **`JobSkillCastNet.isOpenWaterAt(center)`**（`base = center.getBlock()`・`dx²+dz²` 最小アンカー `(ax,az)` の `anchorSurfaceY` 先行計算・`HeightMap.WORLD_SURFACE` 5×5×水深 2 以上＋上空露出で実 `aim()` の海底/空中着地に対応）で開水域を 1 回判定し `fish-net:<castBatchUuid>:<fishIndex>:<itemUuid>` を引き継ぐ（舟上・岸からの開水域投網＝`openWater=true`→Lv2048 で天井 `12`、屋内/天井付き閉水域プール・1 マス浅水＝`openWater=false`→`luck=0` / 天井 `50`。Gate 2 未承認時は `drop-pity.fishing.cast-net-enabled: false` で本版 OFF／別票分離し既存自然抽選のみ維持）／OW・END 原比率 ×1。
   - **イカれモブ単体討伐 (`CRAZY_MOB`)**: **10 体目**で確定（全適格キルで `ticketChance` 成否にかかわらず `FuguGachaPlugin.resolveCrazyMobTicketAttempt(killer, mob.getUniqueId(), ticketChance)` を 1 回呼出し、権威 `crazy:<mobUuid>` を引き継いで自然当選・ハズレ加算・10 体目天井を一体完結。相打ち死亡時も `PENDING_DELIVERY` 保全、不在/旧版 `LinkageError` は `UNAVAILABLE` 分離・旧別経路フォールバック撤去）／イカれ原比率 (`D45/P30/C15/U8/R2`) ×1。
   - **スロットおまけ (`SLOT`)**: `slot_spins (PRE_HOLD)` と `casino_wager_pending_holds (RESERVED)` を同一 SQLite TX で耐久記録し、仮押さえ確定 (`SPINNING_HELD`) 時点で勝敗・確定資金脚（解放/取込・勝利送金）・ジャックポット条件（`mult>=50→10000bps`, `>=20→2500bps`, `minClaim=10000L`）・券適格性（`!slotLuck && stake >= minStake`）・`stats_recorded=0` を凍結する。**発火経路を反転し `SPINNING_HELD` 直後に `SlotService` が脚 2〜4 を直接発火**、各外部脚の呼出前 `STARTED` マーカーと脚間 `serverBootGeneration`/`!shuttingDown` チェックを適用し、脚 4a（`dailyWagers.commit`＋適格時天井＋自然当選または適格 35 回目のみの 3 枚発行［通常未当選/未清算/凍結/最小未満は 0 枚、`SlotLuck` は天井非進行/天井券 0 枚］）および脚 4b（`casino.db.round_records(spin_id PK)` 冪等記録→`stats_recorded=1`＆起動時 `stats_recorded==0` 冪等再駆動）を確定し 4a・4b の両確定後、現行世代の生存する同一画面に限り初回のみ `SpinShow.onSettled` で結果表示・演出を発火する。脚 5 は `stats_recorded==1` 後 `casino.db.jackpot_claims(spin_id PK)` 跨 DB 記録を行い小プール `claim < minClaim`（`10000L`、0 含む）は `transferAsync` なしで `SKIPPED_BELOW_MIN` 終端、送金結果は 3 分類（確定成功→`COMMITTED`／確定未送金 3 コード＆`!replay`＆世代有効のみ `refundJackpotClaimIdempotent`→`REFUNDED` 終端／不明・例外・`replay=true` は返還絶対禁止で `JACKPOT_UNKNOWN_FROZEN`）、起動時旧世代 `NOT_STARTED` 残留は自動送金せず `JACKPOT_UNKNOWN_FROZEN` へ明示遷移する（`recoverOrphanHolds` 自動返金・`releaseQuiet` 全廃、400 tick ウォッチドッグは状態確認専用化）／賭け金帯原比率 **3 枚揃い**（一定条件理論試算: 100C 帯自然 $p=0.0668405265$ で $p/[1-(1-p)^{35}] \approx 7.33551\%$ / 相対 $+9.74644\%$。混合賭け額・対象外・自然/天井/総供給の実測と分離記録）。
2. **既存ガチャ本体の上振れ天井短縮（ユーザー確定 2026-12-13 21:14 JST・維持）**:
   - **`50` 回目で上振れ確定（49 連続非上振れの次）** とし、`GachaLevelBands.oddsLines(int)`（無引数版も実効既定 50 へ委譲）の正確な文言式 `連続(threshold-1)回の次（threshold回目）`・サーバー実効値表示・専用独立フラグ `upsidePityInclusive` による左パネル残数表示まで一貫整合させる（既存 `pityThreshold` 維持）。
   - `config-schema-version: 2` を導入し（同梱 `config.yml` には非同梱・`onEnable` で台帳決定木通過後に移行を実行し真正初回を保証）、未移行かつ未設定キーまたは確認できる旧配布既定 `90`（明示90で来歴不明は値保持）の環境のみ `50` へ自動移行（`.v1.bak` 保全→`pity-threshold`→`config-schema-version: 2` 同一保存。カスタム値 75 数値保護［一般式統一により発火回 -1 シフト注記］・既存進捗 65 無損失保持・未解決旧セッション非遡及・バージョン不明時 Fail-Closed 停止）。
3. **サーバー＋Companion UI 可視化＆4 組後方互換（`MINECRAFT-UI-DESIGN-SYSTEM.md` 準拠）**:
   - `/gacha pity`・`/gacha classic`・`/gacha odds` 更新に加え、**RCON / コンソールからも直接実行可能な管理＆手動復旧コマンド**（`/gacha pity drop get|set|reset <player|uuid> ...`・`/gacha admin payments list|resolve-fulfilled|reissue-refund|mark-rejected`・`/gacha admin casino list|release-hold|mark-spin-resolved`・`/gacha admin ledger resume-delivery|reconcile-unknown`、全件 CAS＋`admin_reconcile_audit` 記録＋厳密 `^OK`/`^ERR` 1 行応答）を整備。
   - `FGC1`/`FGK1` v1 後方互換拡張：既存キー `pityThreshold`/`canReroll` 維持＋全 C2S（全 15 種/12 行）末尾へ `clientCaps` 常時同梱＋サーバー起点＆再オープンブートストラップ状態機械（`UNESTABLISHED → ESTABLISHING → ESTABLISHED` / `LEGACY_SERVER`）＋`OPEN` 採択世代厳密一致＋`companion_request_ledger` 同一 TX 更新＆起動時 `PENDING` 導出再照合＆`requestId` 採番規約/業務キー導出＋照会（読取専用 ack）と新規実行の分離＋正規化 JSON 指紋束縛＋セッション `origin` 3 種ゲート行列＋`expectedCostMinor` 総額固定＋`CONFIRM_SESSION` 専用ボタン（未確定 Companion セッション時のみ主アクション行置換表示、旧サーバー/`CLASSIC`/`LEGACY_CLASSIC` 非表示）＆`CLAIM` 分離＋`RESUME` の `screen_gen` 再バインド正動作＋4 種ボタン単位 `-1L`/`0L`/`>0L`＋`seq` 単調性＆コア欠落/破損破棄。
   - `FuguGachaScreen` へステージ直上独立タブ行（最小 `(360,226)` 時 `tabY=panelY+23, tabH=14, stageY=panelY+39, stageH=124px`［既存 Scissor `210×122`, B-248 安全内側 `S_safe` `204×118px`］；最大 `(448,256)` 時 `tabY=panelY+24, tabH=14, stageY=panelY+40, stageH=149px`［既存 Scissor `278×147`, `S_safe` `272×143px`］；旧サーバー `dropPitiesPresent=false` 時は従来 `stageY=panelY+24/25, stageH=139/164px` 保持、`dropPityEnabled=false` 時は無効案内 1 行表示）の **「入手天井」ビュー** と **4 ボタン再抽選行（品目/エンチャ/Lv/全部、旧サーバー時 3 ボタン維持）** を追加。既存外枠式維持＋B-248 変更式明示・全ボタン矩形目録・レイヤー A/B 区分・3 規則（親子包含・兄弟非重畳・意図的 2px バッジ重畳）を分離し、自動矩形アサーションと目視 QA を独立合格させる。
4. **B-222 既知欠陥の先行是正（設計受入欄と実装後実測閉鎖欄を分離管理）**:
   - **`[既知P0・設計受入対象 / 閉鎖ゲート保留] B222-D014 / G6-M20-02`**（元 `B-224` から先行移管）: `LootingEnchantListener` のキラー前段ゲート維持＆元 `event.getDrops()` 依存完全廃止＆元品・通常 XP 保全。Paper 26.2 標準 `Entity#getEntitySpawnReason()` 自然由来肯定ホワイトリスト・ワールド肯定リスト・種別/所有/スライムサイズ＆`Ageable#isAdult()`＋具象 `isBaby()` 全種幼体除外・Fugu 実タグ/PDC 厳密 prefix 照合・バニラ `LootTable` 整合・`LootingNativeLootPolicy` 閉じた完全固有素材表＆生成式（焼死調理品・羊毛せん断個別除外）の全 6 条件を追加アイテムと追加 XP で完全同一化。拾得非複製対照と年齢分岐独立負対照を分離実証する。
   - **`[既知P0・設計受入対象 / 閉鎖ゲート保留] B222-D011 / G4-M19-01`**（元 `B-227` から先行移管）: `SlotFx.rainTickets`/`rainGold` から物理 `Item` 生成・`GachaTicketItems.create` 呼出しを 100% 撤去し、純見た目 `Particle.ITEM`＋短命補間 `ItemDisplay`（`persistent=false`・PDC キー `fugu_slot_fx_display` (`BYTE=1`)・`SlotFx` 静的 UUID 追跡・45 tick 満了時除去＋追跡解除・`FuguGachaPlugin` 保持の `SlotFxListener` `ChunkUnloadEvent` `cleanupChunk` / `onDisable` `cleanupAll`［`slotMachineManager.shutdown()` 前］）へ統一。既発行品非接触。
   - **`[P1] B222-D104 / G4-M19-05`**: 型非依存キー走査の破損 PDC 券候補判定＋プレビュー消去＋全確定消費操作入口表（作業台マトリクス物理スタック / クラフター物理スタック＋Click/Drag＋搬入 / 金床・製図台・機織り機・砥石 / 司書交易 `MerchantInventory` 物理入力スロット 0・1＋`PlayerPurchaseEvent` / かまど燃料 `getFuel()`＋搬入＋Click/Drag）で `HIGHEST` 拒否。正規 9⇔1 交換は `HIGHEST` 確定前再検証後にのみ演出・メッセージ・`LifeNotes` 副作用を発火。
   - **`[P1] B222-D107 / G4-M19-08`**: 天井リロール `pityForced` 維持、Companion 世代/指紋/確定分離、Write-Ahead `payment_attempts`（`PENDING_CHARGE` コミット後呼出・`CurrencyCore` 実契約一致［`sink|` 課金 vs 接頭辞なし返金・設計固定 `reason` 4 種（現行 3 種＋新設 `gacha_refund`）］・`business_fingerprint` 正準タプル・初見 `replay=true` 凍結・`action_kind` 別完了行存在判定表による矛盾隔離 `LEDGER_CONTRADICTION_FROZEN`・返金確定拒否時の `CHARGE_CONFIRMED_UNFULFILLED_FROZEN` 復帰・外部呼出停止時結果定義）。
   - **`[P1] B222-D108 / G4-M19-09`＋旧 5 ゲーム共有賭け枠 (`P1-11`)**: `gacha-ledger.db` 一元化、`GachaPlayerdataPaths`（`PlayerdataPaths` フォールバック非流用・空ワールドガード・`players/data` 優先・矛盾 2 候補/不明帰属 Fail-Closed・旧ファイル非代用）＋全経路共通 `LoginEpochRegistry`＋主スレッド最小操作/非主スレッド有界 NBT 読取＋**メモリ before 指紋 → 保存後 `.dat` 指紋（正準 `SlotFingerprintSpec`）**＆操作 ID マーカーによる物理券消費・受取権検証（変更前再照合失敗＝中止のみ、変更後不一致＝凍結、3 区分不変式、起動残留 `DELIVERY_DISPATCHED_VERIFYING` 全量 `unknown_qty` 化、`reconcile-unknown` は証跡追記専用、Core 郵便全 4 入口廃止＋`true` 設定時起動 Fail-Closed）、旧 5 ゲーム共有枠（`pending` 行移行写像＆`(player,day)` 合計検証式・`LEGACY_YAML_UNCLASSIFIED` 分離・5 ゲーム共通ゲート TX 表・破損 YAML 全体停止＆無改変・オフライン無損失エクスポート手順＆7 形式逆写像表＆起動判定決定木＆旧版稼働前後マニフェスト分離）。
   - **`[P2] B222-D244 / G4-M19-11`（部分是正・残存明記）**: 迷子空ファイル削除・`GachaTicketListener` 長押しデバウンス＆退出掃除・`SlotService.companionViews` 退出掃除を実施（`SlotMachineManager` の `betIndexByPlayer`/`lastBetChangeMs` 退出掃除は `B-227` 残存）。

### 非ゴール
- ログイン報酬 10% アンコモン枠への天井追加・`fugu-core-plugin` / `fugu-core-paper` の一般機能変更（新 Read API 追加や既存郵便受取境界改変を含む）。
- ショップ価格・日次 5 枚上限・クラフト 9⇔1 倍率・リロール料金倍率・極上 0.0001%・既存確率テーブル・スロットコイン RTP/倍率・ジャックポット計算式の変更。
- `B-227` 管轄のカジノ他欠陥（`G4-M19-02/03/04/06/07/10` および `SlotMachineManager` 退出時掃除）と `B-224` 管轄の他欠陥（`G6-M20-01/03..10`）。
- 共通 Bot ランナー `FuguClientBotMod.java` および他機能（`CookingUiBotScenario.java`・Ashvald ボス実装ファイル等）の編集。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番 DB・旧正規券・既存設定の無断変更。
- 作業ブランチ上での `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 編集（`main` 統合時に更新）。

---

## 2. 承認ゲートの分離＆既知 P0 二段階管理（相互代用禁止）

### 2.1 5 承認ゲート

| ゲート | 対象 | 解除条件 |
|---|---|---|
| **Gate 1: 設計承認** | 本 V5.4-R4 計画書＋設計書＋反映表（Dot R4 独立再読＋4 体異種パトロール P0=0/P1=0/P2=9 解消） | **通過（2026-12-14 17:15 JST ユーザー明示 OK）** |
| **Gate 2: 着工・単体承認** | Phase 1〜3（実装・単体テスト・独立コードパトロール） | **通過（2026-12-14 17:15 JST ユーザー明示 OK・着工基線 `a241d972` 同期済み・`fugu-rpg/JobSkillCastNet.java` 投網変更許可）** |
| **Gate 3: 実機検証承認** | Phase 4（単一固定スロットへの配備〜実行〜原状復元） | Phase 3 全班 PASS 後、**承認時点で確定可能な事前パッケージ**（指定固定スロット 1 か所・計画 ID `B-248`・予定実行一覧［異常隔離は専用 UUID かつ最後尾配置］・配備 JAR のビルド基線＆SHA-256・**解決済み実パスの全書込先一覧＆ハッシュ対象/除外揮発ファイル定義**・`b248-verify-session.ps1` による単一外側リース保持＋`-SkipCoord`/`-NoCoord` 排他継続方式・全書込元停止＆3 DB `wal_checkpoint(TRUNCATE)` 成功確認後の同一整合点完全スナップショット復元方式・異常/照合不能/復元未証明時の隔離手順）を提出して別承認を取得（**実起動時にしか発行されない実リース ID・実起動 ID は事前承認の必須証跡にせず、承認後の改変不能な実績ログへ紐付ける**）。事前は設計・許可内の模擬証拠のみ。実スロットの監督・失効・復元の正負対照はGate3承認後/Gate4前。事前境界が未成立なら配備禁止。 |
| **Gate 4: `main` 統合承認** | Phase 5（`main` マージ・統合後テスト再確認・台帳更新・`B-248_INTEGRATION_CLOSED` 化） | Phase 4 全証拠（共有枠の独占・失効時の安全停止を含む）が揃い `VERIFIED_PENDING_MERGE` 到達＋統合直前 `main` 基線＆最新 `AGENTS.md` 再照合＋ビルド基線/ロード来歴照合＋統合承認 |
| **Gate 5: 本番配備承認** | 本バッチ対象外（非ゴール） | 別依頼・その会話での明示 OK 必須。**稼働本番へ反映されていない変更を既知欠陥の閉鎖件数に算入しない** |

### 2.2 既知 P0 二段階管理表（設計受入と閉鎖実測を別欄管理）

| 欠陥 ID | 欄 A: 設計受入状態（Gate 1 対象） | 欄 B: 実装・隔離実測・稼働証跡による閉鎖状態（Gate 3〜5 対象） |
|---|---|---|
| **`B222-D014 / G6-M20-02`** (Looting) | V5.4 設計書 §1 契約 7.1 にて 6 条件同一化・完全固有素材表＆生成式・拾得品非複製と固有素材/追加 XP の独立切り分け・分岐別負対照を規定（Gate 1 再監査待ち） | **未閉鎖（保留）** — 実装・単体テスト・2-Bot 隔離実測（拾得済み適格モブ対照＋年齢ゲート独立負対照）＋本番配備稼働証跡まで閉鎖件数非算入 |
| **`B222-D011 / G4-M19-01`** (SlotFx) | V5.4 設計書 §1 契約 7.2 にて非アイテム化・PDC `fugu_slot_fx_display` 限定除去・`SlotFx` 静的追跡・期限/アンロード/停止掃除を規定（Gate 1 再監査待ち） | **未閉鎖（保留）** — 実装・単体テスト・2-Bot ホッパー正負対照＆筐体残存実測＋本番配備稼働証跡まで閉鎖件数非算入 |

---

## 3. 実行フェーズ・レーン分割（ファイル完全非重複）

最新 `AGENTS.md`（`1189582b`）およびユーザー指示に従い、実装は爆速実装係 **`meta/muse-ember-1.1#max`** へファイル非重複で並列委譲（指揮官は実装しない・自己検証禁止）し、独立コードパトロールは **`meta/muse-ember-1.1#max` × 並列 3 体 ＋ `opencode-go/subq-savant-1.4-free#max` × 1 体（計 4 体・異種モデル混成・新規セッション・Read-Only・観点/モジュール分割）** で実施する。実機スクリーンショット目視 Visual QA のみ画像入力対応モデル（`harness_bus_call_agy` の `gemini-4-neon`）を併用する（最終監査官 Dot・Astra 6.3 xhigh＋担当チームによる独立監査体制とは別）。

### Phase 0: 設計再監査＆Wave 0 公開契約固定（現在ここ）
- V5.4 計画書・V5.4 設計書・V5.4 反映表（同一 V5.4 版・3 文書実 SHA-256 固定）を Dot 監査キュー経由で最終監査官へ提出。
- Gate 1＋Gate 2 通過後、着工直前に `git rev-parse main` と共有モジュール所有権（`fugu-rpg/JobSkillCastNet.java` 承認有無含む）を再照合。

### Phase 1: 段階的並列実装（Wave 0 契約 → Wave 1 並列）
| レーン | Wave | 担当モデル | 対象モジュール・ファイル（完全非重複） | 主な成果物 |
|---|---|---|---|---|
| **Lane A0** | Wave 0（先行契約固定） | `meta/muse-ember-1.1#max` | `fugu-gacha` 新設契約クラス（`GachaLedgerDb`, `GachaPlayerdataPaths`, `PlayerdataNbtVerifier`, `SlotFingerprintSpec`, `LoginEpochRegistry`, `GachaLedgerTransitionManifest`, `GachaLedgerExportTool`, `GachaDropPitySource`, `GachaDropPityPolicy`, `GachaConfigMigration`, `CrazyMobAttemptResult`, `FuguGachaPlugin` 公開シグネチャ, `GachaWireCodec` 契約, RCON 応答定数） | コンパイル可能な公開契約・SQLite スキーマ（`ticket_consumptions`, `delivery_entitlements` 3 区分量＋`dispatched_qty`, `payment_attempts` 課金/返金独立列, `slot_spins` `boot_generation`＋各脚 `STARTED` 列, `companion_request_ledger`, `drop_pity_metrics`, `casino_wager_daily_settled`, `casino_wager_pending_holds`）・`SlotFingerprintSpec` 正準仕様・全 C2S/S2C ワイヤー表・RCON 厳密文法＆応答契約・オフラインエクスポートツール基盤を Wave 1 前に確定 |
| **Lane A1** | Wave 1（A0 完了後） | `meta/muse-ember-1.1#max` | `fugu-gacha` 実装＆単体テスト一式（`GachaPullService`, `GachaCompanionBridge`, `GachaChestListener`, `GachaFishingListener`, `GachaFishingOdds`, `GachaLevelBands`, `InventoryFit`, `SlotService`, `SlotMath`, `SlotFx`, `SlotFxListener`, `SlotReelGui`, `SlotMachineManager`［`SpinShow.onSettled` 移管のみ］, `SlotMachineVisuals`, `CasinoStatsStore`［`jackpot_claims`＋`round_records` 冪等テーブル追加］, `GachaTicketCraftListener`, `GachaTicketPdc`, `GachaTicketListener`, `GachaCommand`［RCON 対象 UUID 対応＋構造化応答］, `GachaMenuGui`, `CasinoWagerBook`/`CasinoWagerGate` ほか既存ストア群, `config.yml`, 迷子空ファイル削除） | 5 経路天井（`CHEST` 独立証明済みの生成来歴に限定・`FISHING` 閉水域統一適格表・竿 `caughtEntityUuid`）、物理券消費・受取権のメモリ基準差分＋正準指紋＋非主スレッド有界 NBT 検証＋操作 ID マーカー＋変更前中止/変更後凍結分離＋3 区分保存則（Core 郵便全 4 入口廃止＆`true` 時起動 Fail-Closed）、`CurrencyCore` 実式一致課金/返金＋`action_kind` 別完了行矛盾隔離、`slot_spins` 受理時凍結＋脚発火反転＋`jackpot_claims`/`round_records` 冪等＋脚間世代チェック＋清算後 `onSettled` 演出、5 ゲーム共有枠（旧 `pending` 写像＆合計検証式＋無損失エクスポート/起動決定木）、本体 50 連＆設定移行、非アイテム `SlotFx`、全確定消費入口物理スタック保護、決定論単体テスト一式 | 返金試行と証拠は最新投影とは別の追記専用契約。一意な順序・キーと欠損時停止を定義する。
| **Lane B1** | Wave 1（A0 完了後・並列） | `meta/muse-ember-1.1#max` | `fugu-enchant-bridge`（`LootingEnchantListener`, 新設 `LootingNativeLootPolicy`, `ToolEnchantListener` `onSilkChestProc` 確率通過直後 `attemptId` 引き継ぎ＋単体テスト） | `B222-D014` 独立内生 Looting（キラー前段ゲート維持・6 条件同一化・完全固有素材表＆生成式＆焼死/羊毛せん断・拾得品非複製と固有素材/追加 XP の独立切り分け・分岐別負対照）、`SILK` `onSilkChestProc` 確率通過直後権威 ID 引き継ぎ（`onBreakSilk` 非混同・二重通知で新 UUID 非生成） |
| **Lane B2** | Wave 1（A0 完了後・並列） | `meta/muse-ember-1.1#max` | `fugu-mob-bridge`（`CrazyMobDropListener`, `KomaSoftDeps`＋単体テスト）、および **Gate 2 承認時のみ** `fugu-rpg`（`JobSkillCastNet.java`＋`JobSkillCastNetPityTest.java` のみ・Ashvald ファイル完全非接触） | `CRAZY_MOB` 全適格キル `resolveCrazyMobTicketAttempt(killer, mobUuid, ticketChance)` 連携・旧フォールバック撤去・相打ち死亡保全・`LinkageError` → `UNAVAILABLE`；`JobSkillCastNet` 投網 `isOpenWaterAt(center)` 判定＋`castBatchUuid`＋`fishIndex`＋`itemUuid` 起点引き継ぎ（Gate 2 未承認時は `fugu-rpg` 非接触＆投網天井 OFF） |
| **Lane C** | Wave 1（A0 完了後・並列） | `meta/muse-ember-1.1#max` | `fugu-companion-client`（`GachaSnapshot`, `GachaAction`, `GachaProtocolCodec`, 4 組互換テスト）、`fugu-companion-fabric`（`FuguGachaScreen`, `GachaNetworking`, `AuctionGachaUiBotScenario`, 狭幅 5 モード幾何テスト）※`FuguClientBotMod.java` 非接触 | `FGC1`/`FGK1` 4 組互換（既存 `pityThreshold`/`canReroll` 維持・全 C2S `clientCaps` 常時同梱・`UNESTABLISHED→ESTABLISHING→ESTABLISHED`/`LEGACY_SERVER` 状態機械・`CONFIRM_SESSION` 専用ボタン＆旧サーバー非表示・新 Client 必須項目欠落拒否・`seq` 単調性＆コア欠落/破損破棄）、4 種ボタン単位 `-1L`/`0L`/`>0L`、独立 `upsidePityInclusive`、compact/非compact 相関幾何＋レイヤー A/B＋3 規則分離検証、実連動 `09`（`09-gacha-drop-pity-s2c.json` 書き出し＋値一致待機）・デモ狭幅造形 `10`（`setWindowed(720,452)`＋`resize(360,226)` 寸法検証）自動撮影 |
| **Lane D** | Wave 1（並列） | `meta/muse-ember-1.1#max` | `distribution/live-test/scenarios/b248-gacha-ticket-pity.mjs`（新設 2-Bot シナリオ）、`distribution/scripts/b248-verify-session.ps1`（新設 Phase 4 検証統括ラッパー：単一外側リース保持＋`-SkipCoord`/`-NoCoord`・3 DB `wal_checkpoint(TRUNCATE)` 検証・全体スナップショット取得/復元/SHA-256 照合・計画再起動シーケンス・最後尾専用 UUID 異常隔離シーケンス・`09` 台帳実クエリ書き出し・来歴 JSON 記録）、`distribution/scripts/real-client-test.ps1`（`auction-gacha-ui` 参加ログ UUID 抽出＋RCON `^OK` 検証注入分岐のみ最小追記） | 非 OP 一般 2-Bot＋RCON 対象 UUID 明示コマンドによる 5 経路独立＋分岐別正負対照ライブ検証（屋内プール投網負対照含む）、単一外側排他所有による完全スナップショット取得〜復元検証自動化、`09` 実 S2C/台帳相関＆`10` 狭幅実測の自動採取 |

### Phase 2: ビルド・単体テスト全実行・JAR 汚染チェック
- 対象 6 モジュール単体テスト全実行（`--rerun-tasks --no-daemon`、`fugu-rpg` 未承認時は 5 モジュール）:
  `:fugu-gacha:test :fugu-mob-bridge:test :fugu-enchant-bridge:test :fugu-rpg:test :fugu-companion-client:test :fugu-companion-fabric:test`
- 必須単体テスト群（すべて決定論入力・閉じた試験データ・正負対照・各保存境界中断後の 1 回確定または安全保留を明示検証）：
  1. `LootingNativeLootPolicyTest`: キラー前段ゲート通過＋フレッシュ自然登録モブの固有素材（焼死調理品・羊毛未せん断含む）＆追加 XP（正）、**他条件適格＋ガチャ券/無印ダイヤ拾得済み自然ゾンビで拾得品増分 0 かつ固有素材 `ROTTEN_FLESH`・追加 XP は独立発生（拾得非複製対照）**、**他条件通過後に年齢ゲートへ到達する自然/繁殖幼体（`NATURAL` 幼体ゾンビ/`BREEDING` 幼体牛等）で追加 0（年齢分岐独立負対照）**、`Sheep.isSheared()==true` で羊毛のみ除外し羊肉/XP は維持、`CUSTOM`/`SPAWNER_EGG`/`DEFAULT`/`null`・未登録モブ・Fugu 実タグ/PDC prefix 照合・空 `allowed-worlds` 各分岐の独立負対照（元ドロップ＆通常 XP 保全）
  2. `SlotFxDisplayTest`: `world.dropItem` および `GachaTicketItems.create` 呼出し 0、純見た目 `Particle.ITEM`＋短命補間 `ItemDisplay`（`persistent=false`, PDC `fugu_slot_fx_display=1`）の 45 tick 除去＆追跡解除・`SlotFxListener` `ChunkUnloadEvent` 当該チャンク限定 `cleanupChunk`・`cleanupAll` 全整理（`slotMachineManager.shutdown()` 前の順序確認）・筐体リール `ItemDisplay` 保持
  3. `GachaTicketCraftProtectionTest`: 普通紙（作業台/司書交易）正常＋正規 9⇔1 正常＆`HIGHEST` 未確定担保/不正入力拒否（拒否時メッセージ/音/`LifeNotes` 副作用 0）＋正規券＆型破損 (`INTEGER`) PDC 券での全確定消費入口表（作業台マトリクス / クラフター物理スタック通常レシピ・Click/Drag・搬入 / 金床・製図台・機織り機・砥石 / 司書交易 `MerchantInventory` 物理入力スロット 0・1＋`PlayerPurchaseEvent` / かまど燃料 `getFuel()`・搬入・Click/Drag）例外 0＆拒否・枚数不変
  4. `GachaLedgerDbTest` & `PlayerdataNbtVerifierTest`: `GachaPlayerdataPaths` の `levelRoot` 解決・`players/data` 優先・矛盾 2 候補/不明帰属（`players` も `level.dat` もないフィクスチャ含む）・空ワールドガード・旧ファイル非代用；`SlotFingerprintSpec` の実 MC 26.2 `.dat` フィクスチャ往復ハッシュ一致；主スレッド最小操作＋非主スレッド有界 NBT 読取（サイズ上限超過拒否）＋共通 `LoginEpochRegistry` 復帰時再照合（**変更前再照合失敗＝中止のみ非凍結**、`addedMemQty==0` 復帰 CAS、**変更後不一致＝凍結**、起動時残留 `DELIVERY_DISPATCHED_VERIFYING` 全量 `unknown_qty` 化）；操作 ID マーカー＆メモリ before→`.dat` after 差分による物理券消費・受取権 3 区分保存則（不明量再開禁止、人手再開耐久 CAS、`reconcile-unknown` 数量不変、Core 郵便 `true` 設定時起動 Fail-Closed）；真正初回証拠 vs DB 欠失停止；5 経路独立（`CHEST` 独立証明済みの生成来歴に限定＋ダブルチェスト最小座標＆遅着拒否＋旧箱 `PROVENANCE_UNVERIFIED_SKIPPED` と `SUPPLY_ZERO` 分離集計、`SILK` `onSilkChestProc` 確率通過直後のみ＋`onBreakSilk` 非計上＋二重通知カウント 1、`FISHING` 竿 `caughtEntityUuid`＋投網 `isOpenWaterAt`［開水域 `12` vs **屋内閉水域プール `50` 負対照**］、`CRAZY_MOB` 全適格キル `resolveCrazyMobTicketAttempt`＋相打ち保全＋`LinkageError` `UNAVAILABLE`、`SLOT` `spinId`）；5 ゲーム共有枠（旧 `pending` 行移行写像＆`(player,day)` 合計/件数一致検証・`LEGACY_YAML_UNCLASSIFIED` 分離・5 ゲーム共通ゲート TX・破損 YAML 全体停止＆無改変・7 日パージ未解決 `pending_holds == 0` 条件・無損失条件チェック＆オフライン 7 形式逆エクスポート・起動判定決定木［旧版未稼働 SHA 一致 vs 旧版稼働後厳格再昇格 vs 並存 Fail-Closed］）
  5. `GachaUpsidePityMigrationTest`: 49 連続→50 回目確定・`GachaLevelBands.oddsLines(50)`（`連続49回の次（50回目）`）・`oddsLines(75)`（`連続74回の次（75回目）`）・無引数 `oddsLines()` 文字列完全一致・来歴を独立証明できる旧既定90＆**未設定キー**→50移行。旧配布と同じバイトでも明示した90と区別不能なら値保持・カスタム 75 保護・`v2` 後 90 非再移行・バージョン不明時 Fail-Closed・既存進捗 65 保持・未解決旧セッション非遡及
  6. `GachaPaymentCompensationTest`: `PENDING_CHARGE` コミット失敗時 Core 非呼出・**`amount_minor == 0L`（無料リロール等）の Core 非呼出＆単一 SQLite TX `FULFILLED_ZERO_COST` 完了**・`CurrencyCore` 実式一致（`sink|` 課金 vs **接頭辞なし**返金・設計固定 `reason` 4 種［現行 3 種＋新設 `gacha_refund`］）・`business_fingerprint` 正準タプル・課金/返金独立列・初見 `replay=true` 凍結・返金確定拒否 (`!replay && {INVALID_ARGUMENT, STALE_CONTROL_EPOCH}`) 時の `CHARGE_CONFIRMED_UNFULFILLED_FROZEN` 復帰・**`action_kind` 別完了行存在判定表**（片側部分一致含む）による矛盾隔離 `LEDGER_CONTRADICTION_FROZEN`・外部呼出停止時結果・`COIN_COMPANION_LEGACY` 無料子 1+0..1 結合・セッション `origin` 3 種ゲート行列（`CLASSIC`/`LEGACY_CLASSIC` 拒否）・クラシック/Companion リロール確定契約統一・`CONFIRM_SESSION` vs `CLAIM` 分離・`OPEN` 採択世代厳密一致＆再オープン遷移・`companion_request_ledger` 同一 TX 更新＆起動時 `PENDING` 導出再照合（`FULFILLED_ZERO_COST→OK` 含む）＆業務キー導出＆照会/実行分離＆正規化 JSON 指紋不一致 `REQUEST_ID_CONFLICT` 拒否＆空 ID LRU バイパス・`/gacha admin payments` 手動復旧 CAS＆`admin_reconcile_audit`・**返金履歴負対照（先行試行が不明/結果なし・確定返金あり・投影と履歴の不一致/証拠欠落のときに再発行・履行を停止し履歴不変）**
  7. `SlotSettlementPityTest`: `slot_spins(PRE_HOLD)`＋`casino_wager_pending_holds(RESERVED)` 同一 TX・`NOT_STARTED` vs 既開始/不明分離・確定未成立 3 コード (`INVALID_ARGUMENT`/`VALIDATION_FAILED`/`STALE_CONTROL_EPOCH`＋`!replay`) 対 `QUEUE_FULL` 凍結・`SPINNING_HELD` 受理時凍結＆発火経路反転・各外部脚呼出前 `STARTED` マーカー＆起動時状態×マーカー残留表・脚間 `serverBootGeneration`/`!shuttingDown` チェック・`recoverOrphanHolds` 自動返金＆`releaseQuiet` 全廃・脚 4a/4b（`pity_evaluated_ticket_rarity` 選択＋`dailyWagers.commit`＋`casino.db.round_records(spin_id PK)` 冪等＋`stats_recorded=1`＆起動時 `stats_recorded==0` 再駆動）・通常未当選/未清算/凍結/最小未満は券 0 枚＆`SlotLuck` 天井非進行（適格 35 回目/自然当選のみ 3 枚）・脚 5 `casino.db.jackpot_claims(spin_id PK)` 跨 DB 額再構成＆**小プール `claim < minClaim`（`10000L`、0 含む）の `SKIPPED_BELOW_MIN` 終端（`transferAsync` 非呼出）**＆**送金 3 分類（確定成功→`COMMITTED`／確定未送金 3 コード＆`!replay`＆世代有効のみ `refundJackpotClaimIdempotent`→`REFUNDED` 終端／不明・`COMMIT_UNKNOWN`・例外・`replay=true` は返還禁止で `JACKPOT_UNKNOWN_FROZEN`）**＆**起動時旧世代 `NOT_STARTED` 残留→`JACKPOT_UNKNOWN_FROZEN` 遷移**＆世代失効・`/gacha admin casino` 手動復旧（`jackpot_state` 凍結含む）CAS＆`admin_reconcile_audit`・RCON `set`/単一 `reset`/`reset ALL` 共通凍結ガード `ERR LEDGER_FROZEN`・`SpinShow.onSettled` 清算後限定演出＆400 tick ウォッチドッグ状態確認専用・理論試算 `7.33551% / +9.74644%` 定数一致 同一spinIdの既存行が凍結業務フィールドに一致する時だけ合格し、相違・欠損では再加算、脚5、演出が発生しない負対照を設ける。
  8. `GachaProtocolCompat4WayTest` & `FuguGachaLayoutTest`: 旧新 4 組実エンコード/デコード＋サーバー起点＆再オープンブートストラップ状態機械（`UNESTABLISHED→ESTABLISHING→ESTABLISHED`/`LEGACY_SERVER`）＋`LEGACY_SERVER` 異常混入破棄＋確立後末尾欠落/コア欠落/範囲外 sentinel 破棄＋`seq` 単調性＋`lastAck` 相関＋終了接続 `clientCaps`/遅着 S2C 破棄＋同一 `requestId` 照会（4 軸分離検証）、既存 `pityThreshold` カスタム値維持、`canReroll` 既存維持、旧サーバー時 `CONFIRM_SESSION` 非送信＆Full のみ非表示、`dropPityEnabled=false` 無効案内表示、新 Client 必須項目欠落拒否＆総額 `expectedCostMinor` 一致、`(360,226)` / `(448,256)` × タブ有無 × 全 5 モード × 最大シェイク `(±8,±8)` × 日英長文ラベルでの compact/非compact 相関矩形（既存 Scissor＋`S_safe`・全ボタン矩形［タブ×2/主×3・`confirmSessionBtn`/リロール×4］含む）・レイヤー A/B 区分・3 規則（親子包含・兄弟非重畳・意図的 2px バッジ重畳）自動アサーション
- 結果を `docs/audits/2026-12-13-B-248-unit-tests.txt` に保存。`:fugu-companion-fabric:build` の `BOT_HITS=0` / `JIJ_BOT_HITS=0` を検証。

### Phase 3: 独立コードパトロール（`meta/muse-ember-1.1#max` × 並列 3 体 ＋ `opencode-go/subq-savant-1.4-free#max` × 1 体・計 4 体・新規セッション・Read-Only）
| パトロール班 | 担当モデル | 確認範囲（変更ファイル＋V5.4 設計書該当節限定・全走査禁止） | 出力先 |
|---|---|---|---|
| **Patrol-1** | `meta/muse-ember-1.1#max` | `fugu-gacha` 台帳・決済・清算・5 ゲーム共有枠（V5.4 設計書契約 1〜5・7.5 該当節限定：`GachaLedgerDb`, `GachaPlayerdataPaths`, `PlayerdataNbtVerifier`, `SlotFingerprintSpec`, `LoginEpochRegistry`, `GachaLedgerTransitionManifest`, `GachaLedgerExportTool`, `ticket_consumptions`, `delivery_entitlements`, `payment_attempts`, `admin_reconcile_audit`, `SlotService`/`SlotReelGui`/`SlotMachineManager` `onSettled`/`CasinoStatsStore`, `CasinoWagerBook`, 50 連＆設定移行） | `docs/audits/2026-12-13-B-248-patrol-gacha-core.md` |
| **Patrol-2** | `meta/muse-ember-1.1#max` | セキュリティ・Dupe・5 経路来歴（`LootingEnchantListener`/`LootingNativeLootPolicy`, `SlotFx`/`SlotFxListener`, `GachaTicketCraftListener`/`GachaTicketPdc`, `GachaChestListener`, `GachaFishingListener`, `GachaTicketListener`, `fugu-mob-bridge`, `ToolEnchantListener`, 承認時 `fugu-rpg/JobSkillCastNet`） | `docs/audits/2026-12-13-B-248-patrol-security.md` |
| **Patrol-3** | `meta/muse-ember-1.1#max` | `fugu-companion-client`＋`fugu-companion-fabric`＋`distribution`（4 組互換, ブートストラップ状態機械, `CONFIRM_SESSION`/`CLAIM` 分離, `OPEN` 世代厳密一致, `companion_request_ledger` ライフサイクル/キー導出/指紋束縛, 4 種ボタン単位 `-1L`/`0L`/`>0L`, 全 5 モード相関幾何＆レイヤー A/B 3 規則, `BOT_HITS=0`, RCON 契約＆`b248-verify-session.ps1` 排他復元） | `docs/audits/2026-12-13-B-248-patrol-companion.md` |
| **Patrol-4（異種モデル横断）** | `opencode-go/subq-savant-1.4-free#max` | 変更差分＋V5.4 設計書契約間の境界整合（CAS 状態遷移・切戻し不許可条件・課金/返金隔離・4 組互換・承認ゲート境界の抜け穴再検査、全走査禁止） | `docs/audits/2026-12-13-B-248-patrol-savant.md` |

### Phase 4: 検証スロット実機検証（Gate 3 別承認後・単一固定スロット・単一外側リース＆完全スナップショット復元）
1. **Gate 3 事前承認パッケージ提出（実行前）**:
   - 指定固定スロット 1 か所（`slot-2` または `slot-3`）・計画 ID `B-248`・予定実行一覧（配備/移行 → `b248-gacha-ticket-pity` ×2 → 計画再起動シーケンス → `b175-gacha-reborn-core` ×2 → `auction-gacha-ui` ×2 → **最後尾で専用 UUID 異常隔離シーケンス** → 完全復元）・配備 JAR のビルド基線＆SHA-256・解決済み実パス全書込先一覧（配備 JAR / `<slot>/plugins/FuguGacha/`［`gacha-ledger.db`, `casino.db`, YAML, マニフェスト］ / `<slot>/plugins/FuguCore*/`［Core 経済 DB］ / `<slot>/world/`・`<slot>/world_nether/`・`<slot>/world_the_end/`・`<levelRoot>/players/data/`・`<levelRoot>/playerdata/` / `server.properties`・`ops.json`・`whitelist.json`・シナリオ設定）およびハッシュ対象/除外揮発ファイル定義（`logs/`, `crash-reports/`, `session.lock`, checkpoint 後空 `-wal`/`-shm`）・`b248-verify-session.ps1` による **単一外側排他リース保持（`fugu-coord.ps1 acquire -Resources verify-server,gui-client`＋定期 `heartbeat`＋内側 `-SkipCoord`/`-NoCoord`）**・全書込元停止＆3 DB `PRAGMA wal_checkpoint(TRUNCATE)` 成功 (`busy=0 && checkpointed==log`) 確認後の同一整合点完全スナップショット復元方式・異常/照合不能/復元未証明時の隔離手順を提出し Gate 3 承認を取得。
   - 承認後に発行される単一外側リース ID・各回実起動 ID・各回起動直前の配備 JAR SHA-256 は、改変不能な実績マニフェスト（`docs/audits/2026-12-13-B-248-verification-provenance.json`）へ逐次記録する。
2. **配備＆初期移行記録**: `b248-verify-session.ps1` 制御下で固定スロットへ配備（`stage-prod-26.2.ps1 -Target <固定スロット> -SkipCoord ...`）し、`config.yml` 来歴を証明できる旧既定90／未設定→50、来歴不明な明示90は保持・`.v1.bak` 保全・旧 7 YAML 移行を実測記録。
3. **ライブ検証（各 2 回連続 PASS、`fuguVia=0`・5 経路独立証拠・計画再起動と異常隔離を分離実行・内側 `-NoCoord`）**:
   - **新規 2-Bot (`fugubot1`, `fugubot2` — 完全非 OP 一般権限＋対象 UUID 明示 RCON `^OK` 確認セットアップ)**: `live-test.ps1 -Scenario b248-gacha-ticket-pity -Target <固定スロット> -NoCoord` × 2 連 PASS
     - 5 経路独立証拠（入力・被験処理・台帳/受取差分を分離、演出を供給/保存の根拠にしない。未承認または来歴が未証明の経路はOFFの負対照のみを確認し、稼働の正証拠としない）：
       - `CHEST`: 新規生成チャンク `ChunkPopulateEvent` 候補刻印に加え独立来歴が承認された自然箱の10個目確定（未承認ならOFFの負対照のみ）・2 人目独立開封・旧箱 `PROVENANCE_UNVERIFIED_SKIPPED` と `SUPPLY_ZERO` の分離集計・`fugugacha` 旧設置印/片側混在/`fugu_raid*` 除外
       - `SILK`: `onSilkChestProc` 確率通過直後権威 ID 引き継ぎ 10 回目確定・`onBreakSilk` 非計上・二重通知カウント 1・宝箱 claim 非消費・未発動/設置除外
       - `FISHING`: 竿釣り (`caughtEntityUuid`) ＆（Gate 2 承認時）実 `aim()` 経由の投網 (`castBatchUuid:fishIndex:itemUuid`) の独立証拠・舟/岸からの開水域 Lv2048 (`openWater=true`→`12`) vs **閉水域（竿＋屋内/天井付き閉水域プール＆1 マス浅水投網の負対照：`openWater=false`, `luck=0`, 基礎率 2%, 上限 `50` 統一）**
       - `CRAZY_MOB`: 全適格キル `resolveCrazyMobTicketAttempt` 10 体目確定・`mobUuid` 冪等・RGB/通常モブ除外
       - `SLOT`: 仮押さえ前 `PRE_HOLD`＋`RESERVED` 同一 TX → 受理時凍結＆発火反転 → 全脚完了後のみ `dailyWagers.commit`＋`round_records`＋`stats_recorded=1`＋適格 35 回転目 3 枚確定（通常未当選/未清算/凍結/最小未満は 0 枚、`SlotLuck` は天井非進行）・`jackpot_claims` 跨 DB 整合＆小プール `SKIPPED_BELOW_MIN`・清算前演出抑止・自然/天井/総供給別集計
     - 既知 P0 独立閉鎖証明（分岐別正負対照）：
       - `B222-D011`: 通常紙ホッパー吸引 1 枚（正）→ `SlotFx` 発火でホッパー吸引 0・地面 `Item` 0・45 tick 後 `fugu_slot_fx_display` 0・筐体リール `ItemDisplay` 維持・`cleanupChunk`/`cleanupAll` 確認
       - `B222-D014`: フレッシュ自然ゾンビ肉増量＋追加 XP（正）→ **他条件適格＋ガチャ券/無印ダイヤ拾得済み自然ゾンビで拾得品増分 0 かつ固有素材/追加 XP の独立発生** → **先行ゲート通過後の自然/繁殖幼体で追加 0（年齢分岐独立負対照）** → `CUSTOM`/未登録/Fugu タグ各分岐の独立負対照（元品＆通常 XP 保全）
     - 券保護（普通紙/正規券/型破損 PDC 券/各操作別の物理スタック確定担保＆1 回出力）・本体 50 連＆天井リロール・実 S2C 4 種価格＆同一 `requestId` 照会・Core DB 残高/台帳/受取権（`<levelRoot>/players/data/<uuid>.dat` 読戻しマーカー＆正準指紋検証含む）照合。
   - **計画再起動シーケンス（別実行・単一起動で済ませない）**: `b248-verify-session.ps1` が Run A 停止＋3 DB `wal_checkpoint(TRUNCATE)` 確認 → **同一データ世代のまま** Run B 起動 → `ChunkPopulateEvent` 刻印・`drop_pity_counters`・`PENDING_DELIVERY`・`config-schema-version: 2` の同一世代永続保持を実測。
   - **既存回帰 1-Bot (`fugubot1`)**: `live-test.ps1 -Scenario b175-gacha-reborn-core -Target <固定スロット> -NoCoord` × 2 連 PASS
4. **実クライアント OpenGL 検証（2 回連続 PASS、`fuguErrors=0`）＋ 独立 Visual QA（目視と矩形アサーションを独立合格）**:
   - `real-client-test.ps1 -Scenario auction-gacha-ui -Target <固定スロット> -RequireCompanion -NoCoord` × 2 連 PASS（既存ハーネス一時 OP＋`ops.json` SHA-256 復元維持；参加ログからボット実 UUID を抽出し RCON `gacha pity drop set <uuid> <SOURCE> <n>` の `^OK` 応答を厳格検証し、ボットは実 S2C スナップショット値一致を待ってから撮影）。
   - **実連動とデモ造形の厳密分離**:
     - `09-gacha-drop-pity-live.png`: `AuctionGachaUiBotScenario` が出力する実 S2C ワイヤーダンプ (`09-gacha-drop-pity-s2c.json`)＋`b248-verify-session.ps1` が出力する `gacha-ledger.db` 実クエリ結果 (`09-gacha-drop-pity-ledger.json`、同一 `playerUuid`/`runId` 値一致検証済み) と紐付けた **実連動表示証拠**。
     - `10-gacha-narrow-layout.png`: 撮影前に `window.setWindowed(720, 452)`＋`screen.resize(mc, 360, 226)`（GUI スケール `2`・論理 `360×226`、撮影後実寸＆論理寸法をボット報告 JSON へ記録）＋`triggerDemoMultiRevealForTest`（11 件デモフック・`DEMO_VISUAL_ONLY` 明示）による **UI 造形・狭幅目視証拠（金額・課金・保存実証へ一切転用しない）**。
   - `docs/audits/2026-12-13-B-248-evidence-shots/` へ保存し、独立 Visual QA（`harness_bus_call_agy` の `gemini-4-neon`、`docs/audits/2026-12-13-B-248-visual-qa.md`）で `P0=0 / P1=0` を独立合格させる。
5. **異常時隔離シーケンス（全通常・回帰・実クライアント検証の最後尾で別実行・専用 UUID 隔離）**:
   - `b248-verify-session.ps1` が専用使い捨て UUID (`00000000-0000-4000-8000-00000000b248` / `fugubot3`) へ未完了/凍結レコードを注入し、Fail-Closed 拒否・自動再送/返金/再配布 0・隔離判定を実測（前段実行を一切汚染しない）。
6. **完全原状復元＆読戻し検証＆状態更新**: `b248-verify-session.ps1` が全書込元停止＋3 DB `wal_checkpoint(TRUNCATE)` 成功 (`busy=0 && checkpointed==log`) 確認後に固定スロットの同一整合点スナップショットを完全復元し、追跡対象全ファイルの SHA-256 読戻し一致と開始前の凍結集合との完全一致／テストによる新規凍結残存0件。既存行の削除禁止を確認した後に限り単一外側リースを解放する（異常・照合不能・復元未証明なら当該スロットを隔離し引き渡さない）。`docs/audits/2026-12-13-B-248-verification.md` へ記録し、状態を **`VERIFIED_PENDING_MERGE（検証済み・統合待ち）`** へ更新（まだ `CLOSED` にしない）。

### Phase 5: 安全な `main` 統合・再確認・`B-248_INTEGRATION_CLOSED` 化（Gate 4 承認後）
1. `fugu-coord.ps1 acquire -Owner ses-b248-gacha-ticket-pity -Resources merge -Wait` → `check-main-clean` → `main` 最新基線＆最新 `AGENTS.md`・共有モジュール規定を再照合。
2. `main` へ順次マージし、統合後 `main` 上で対象 6（または 5）モジュール単体テスト一式を再実行・全件 PASS を確認し、統合後基線コミット同等性・Phase 4 ロード来歴 SHA を実績ログへ照合。
3. `main` 上で `docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・B-222 欠陥台帳を更新（`B-248` 統合済み分と **稼働本番未反映のため既知欠陥閉鎖件数非算入** の注記、および `B-224`/`B-227` 残存分を分離記録）し、本計画書を **`B-248_INTEGRATION_CLOSED`**（統合の完了に限定。個別欠陥は本番の独立証拠まで `DEFECT_OPEN_PENDING_PRODUCTION`） 化（実クライアント最終手触り・目視合格はユーザー担当残課題として明記）。
4. `merge` リース解放 → `lane-done -Session ses-b248-gacha-ticket-pity` → worktree 片付け。

---

## 4. 完了条件（受け入れゲート）

- [x] Gate 1: 本 V5.4-R4 計画書・設計書・反映表の最終監査官（Dot）独立再監査 R4 完了＋4 体異種パトロール P0=0/P1=0/P2=9 解消（2026-12-14 17:15 JST 承認）
- [x] Gate 2: 着工直前 `main` 基線（`a241d972`）同期＆共有モジュール所有権確認＋`fugu-rpg/JobSkillCastNet.java` 投網変更許可＋着工 GO（2026-12-14 17:15 JST 承認）
- [x] 対象 6 モジュール単体テスト全実行 PASS（2026-12-15、1,446 tests / `failures=0 / errors=0`、`docs/audits/2026-12-13-B-248-unit-tests.txt` 保存）
- [x] `FuguCompanion` プロダクション JAR 汚染チェック `BOT_HITS=0` / `JIJ_BOT_HITS=0`（`docs/audits/2026-12-13-B-248-jar-contamination.txt`）
- [x] 独立コードパトロール（`meta/muse-ember-1.1#max` × 並列 3 体 ＋ `opencode-go/subq-savant-1.4-free#max` × 1 体・計 4 体・新規セッション・Read-Only）全班 PASS（`P0=0 / P1=0`）
- [x] Gate 3: 実機検証事前パッケージ別承認取得（指定固定スロット・計画 ID・予定実行一覧［異常隔離最後尾］・解決済み全書込先＆ハッシュ対象/除外定義・`b248-verify-session.ps1` 単一外側リース＋`-SkipCoord`/`-NoCoord`・3 DB WAL チェックポイント成功後同一整合点完全復元・隔離手順。実リース/起動 ID は承認後の実績ログへ紐付け）
- [x] 新規 2-Bot `b248-gacha-ticket-pity`（5 経路独立・屋内プール投網負対照・既知 P0×2 分岐別証明・券保護・Core/台帳/`players/data` 読戻し照合）・計画再起動シーケンス・回帰 1-Bot `b175-gacha-reborn-core` 各 2 連 PASS（`fuguVia=0`）＋最後尾専用 UUID 異常隔離シーケンス PASS（`runId=20261215T165231-slot-2-04e017d3`、全 inner step exit 0）
- [x] 実クライアント OpenGL `auction-gacha-ui -RequireCompanion` 2 連 PASS（`fuguErrors=0`）＋ 実連動 `09`（`09-gacha-drop-pity-s2c.json`＆`09-gacha-drop-pity-ledger.json` 値一致相関付き）・デモ狭幅造形 `10`（`720×452`→論理 `360×226` 寸法検証＆金額/保存非転用）保存 ＋ 独立 Visual QA PASS（`P0=0 / P1=0 / P2=0`、`docs/audits/2026-12-13-B-248-visual-qa.md`）＋ 固定スロット全書込先完全復元 SHA-256 読戻し一致 → **`VERIFIED_PENDING_MERGE`** 到達（`runId=20261215T165231-slot-2-04e017d3`）
- [x] Gate 4: `main` 最新再照合（`47e744e` → 統合 `ce52c251`）・`--no-ff` 統合・統合後単体テスト再 PASS（6 モジュール 282 suites / 1,646 tests / failures=0 / errors=0、ASCII 一時 worktree で同一 commit を実行）・B-222 台帳更新（`DEFECT_OPEN_PENDING_PRODUCTION` 注記・`B-224`/`B-227` 残存分離）→ **`B-248_INTEGRATION_CLOSED`**（統合の完了に限定。個別欠陥は本番の独立証拠まで `DEFECT_OPEN_PENDING_PRODUCTION`）
- [x] 本番 `26.2 - コピー`・`pins.json`・本番 DB・秘密情報・OP 名 5 名が完全未接触であり、稼働未反映の変更を既知欠陥閉鎖件数へ算入していないこと
- [ ] （実クライアントの最終手触り・目視合格はユーザー担当として残課題明記）

### R3 の追加負対照（Gate 2 以降、未実行）
- 清算演出は同一画面で4aのみ0回、4a/4b両確定後1回、再起動回復では0回。
- 閾値は未設定または来歴証明済み旧既定90だけ移行。同じバイトでも明示した90と区別できなければ90を保持。75、v2の90、進捗65の保存を別件として確認。
- 統計確定済みで required=0／NOT_STARTED は許容、required=0／COMMITTED、NULL、STARTED、UNKNOWN、ADMIN_RESOLVED はすべて拒否。元データは無改変。
- 手動操作の成功文法は OK payments-resolve-fulfilled <attemptId>、OK payments-reissue-refund <attemptId> <newRefundIdemKey>、OK payments-mark-rejected <attemptId>。条件不成立・証拠不足では既存 ERR 系とし資産は無改変。
- 自然箱の新天井 OFF では通常抽選のみ。OFF時の負対照や候補刻印だけで ON の成立を認めない。
### R4：管理解除と切戻しの分離
許可を立証できない全行（NULL、曖昧、管理解決を含む）を不許可として数える。通常非対象の未開始と取消を正対照、既に清算したスピンでの管理解除、管理解除済みスピンの逆エクスポートを負対照とする。試験は未実施。
### V5.4 独立監査の追加受入（この別稿の差分、試験未実施）
- 返金の初回・再発行を個別に残し、先行試行の不明・欠損・確定返金ありでは再発行・業務履行を停止する。
- 既存統計行は業務フィールドが一つでも違えば凍結。二重加算・演出・後続送金の開始を禁止する。
- 切戻し時に中間YAMLが一部存在しても、旧版・新版の始動先にはしない。承認済み一括切替と始動閉鎖の能力未証明なら切戻しOFF。
- Gate3前の設計証拠と承認後の実機例を分離。復元後は既存凍結を保存し、テスト由来の新規残存0かつ開始前の全集合一致。