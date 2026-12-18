# B-245 計画書 事前独立パトロール監査ログ（v2.1 時点・経緯参考用）

> **位置づけ（重要）**: 本ログは正本 **v2.1 時点** での事前独立パトロール記録であり、最終監査官 A3 を反映した現行正本 **v3（`B-245a-sandbox` 申請版）の着工承認根拠ではない**。現行正本 v3 の再提出情報および SHA-256 証明は [2026-12-13-B-245-v3-resubmit-manifest.md](2026-12-13-B-245-v3-resubmit-manifest.md) を参照すること。

- **対象文書（当時版 v2.1）**:
  - `docs/batches/B-245-FUGU-LIFE-REBORN.md`
  - `docs/design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md`
- **実施日**: 2026-12-13
- **監査体制**: 独立パトロール 2 班（agy `gemini-4-neon-xhigh`、読み取り専用・実コード照合）
  - **A 班**: 経済・決済・`COMMIT_UNKNOWN`・SPI・SQLite 永続化・ビルド/JAR 整合担当
  - **B 班**: 7 職ゲームプレイ・14 アクティブ技・保護/反ファーム・Wave 2〜4 既存統合担当

---

## Round 1（初稿ドラフト監査）

- **A 班判定**: `FAIL`（P0: 4 件 / P1: 7 件 / P2: 4 件）
- **B 班判定**: `FAIL`（P0: 5 件 / P1: 9 件 / P2: 4 件）

### 全指摘と v2 反映対照表

| ID | 重大度 | 要約 | v2 での対策（反映箇所） |
|---|---|---|---|
| A-P0-1 / B-P0-4 | **P0** | `FuguJobsBridge` の `depend: [Jobs, FuguCore]` ＆無条件 `JobsPaymentBridgeListener` 生成により Wave 4 の Jobs Reborn 無効化で `/tax` `/treasury` 全滅 | Wave 2 必須要件として `Jobs` を `softdepend` 化＋存在＆抑止無効時のみ遅延分離クラス（`ApiHolder` パターン）登録を明記（§2, §3.7, §4 Wave 2/4） |
| A-P0-2 | **P0** | ギルド依頼・マイルストーンの二重受取防止ステートマシン・決定論的冪等キー・例外/`COMMIT_UNKNOWN` 正規化欠落 | per-player 直列化＋SQLite CAS `COMPLETED -> CLAIMING`＋固定キー（`life_quest:<day>:<uuid>:<slot>` 等）＋`err!=null / res==null / COMMIT_UNKNOWN / INTERNAL` 全件不明扱い（`revert` ＆戻し禁止）を明記（§3.2.4） |
| A-P0-3 | **P0** | メイン 2 枠切替の並列連打競合・`COMMIT_UNKNOWN` 時の `1,000 C` 消失・`free_switch_day` 基準未統一 | `inFlightSwitch` 排他＋`JobsDailyIncomeService#dayKey(Instant)` 統一＋無料切替 SQLite 原子更新＋有料切替 `life_pending_switches` 先書き＆同一キー `life_main_switch:<uuid>:<switchSeq>` 冪等リプレイを明記（§3.1） |
| A-P0-4 | **P0** | `fugu-life` JAR への `fugu-core-api` / `fugu-contracts` / `sqlite-jdbc` 誤同梱によるクラスローダー分断リスク | `fugu-life-core` 外部依存ゼロ、`fugu-life` は `fugu-life-core` のみ同梱＋他 `compileOnly`、`tasks.jar doLast` 非同梱/同梱自動アサーション、`plugin.yml` `depend: [FuguCore]` を明記（§3.8） |
| B-P0-1 | **P0** | 建築士パッシブ「建材エコノミー（確率非消費 `3%→12%`）」による設置→回収の無限アイテム増殖 | 確率非消費を **完全廃止** し、アイテム総量を増やさない生活モード限定「棟梁のリーチ（`BLOCK_INTERACTION_RANGE`）」等へ置換（§3.2.2） |
| B-P0-2 | **P0** | 建築ワンド「同数置換」の既存ブロック保護・破壊検証・カスタム設備/TileEntity 除外欠落 | 置換元ブロックも同一安全建材ホワイトリスト厳格限定、`BulkMiningGuard` 下 `BlockBreakEvent` → `applyPhysics=false` `BlockPlaceEvent` → 両方通過後のみ実置換、プレーン 1:1 返却（ドロップ/幸運/採掘報酬非発火）を明記（§3.5） |
| B-P0-3 | **P0** | Wave 1 単独時点で `BulkMiningGuard` と `fugu-enchant-bridge` `MiningReentryGuard` が非接続となり `EFF-P0-01` が貫通 | `fugu-enchant-bridge` `MiningReentryGuard` → `BulkMiningGuard.shared()` 最小委譲を **Wave 1 へ前倒し**（`fugu-coord.ps1 status` にて他レーン非競合確認済み）（冒頭, §3.4, §4 Wave 1） |
| B-P0-5 / A-P1-2 | **P0** | 鍛冶技 1「魂の焼入れ」1 回消費と `ForgeSessionService` 3.8 秒演出＆照会複数回呼び出しの不整合 | 全照会を純粋読取に固定、Wave 1 は `/forge` 専用トークン＋`recordForgeAttempt` 消費（`+10s` 猶予）、Wave 2 クラフト厳選拡張時はトークン分離/排他ロックを明記（§3.3） |
| B-P1-1 | **P1** | Companion 4B マジック `FLA1` (`0x464C4131`) が `FuguLounge` と衝突 | `fugu:life_c2s` マジックを未使用 **`FLK1` (`0x464C4B31`)** へ変更（全リポジトリ `grep` で 4 値すべて衝突ゼロ確認済み）（§3.6） |
| A-P1-1 / B-P1-5 | **P1** | `CombatModeQuerySpi` の 3 プラグイン登録（`FuguCombat`/`FuguRpg`/`FuguRaid`）と単一 `getRegistration` の矛盾 | `ServicesManager#getRegistrations` 全走査＋論理 OR 評価を明記（§3.4, §3.7） |
| A-P1-3 | **P1** | `BulkMiningGuard` 失効後誤解放・テスト静的汚染・退出クリア漏れ | `AtomicLong` 一意トークン＋`remove(uuid, expectedLease)` 一致削除、`create(Clock)` テストファクトリ、`PlayerQuitEvent`/`onDisable` クリアを明記（§3.4） |
| A-P1-4 / B-P1-5 | **P1** | `LifeRuneXpSpi` 還元と既存 `LifeRuneListener` の生活 XP 二重計上 | `LifeRuneXpSpi` 還元を `LifeRuneListener` 非カバー活動（鍛造・クラフト・錬金・料理・探検・依頼）のみに限定＆オンライン解決・SP 上昇通知へ統一（§3.4, §3.7） |
| A-P1-5 | **P1** | 累進税の `treasuryOnDelta` 累積差額・国庫自己送金ガード・国庫送金失敗リトライキュー・設定一致検証の不足 | `treasuryOnDelta`・自己送金ガード・境界跨ぎ通知・SQLite `life_treasury_retry_queue`（固定キー `<baseKey>-treasury`）・既定設定一致チェックを明記（§3.2.4） |
| A-P1-6 | **P1** | `TreasuryBoostSpi.NOOP` 返却契約未明記＆Wave 2 `TreasuryService` の `COMMIT_UNKNOWN` 時 `refundBoostBonus` 誤返還 | `NOOP` は `completedFuture(0L)` 例外非送出と明記、Wave 2 で `TreasuryService` の不明時 `refundBoostBonus` 抑止是正を追加（§3.4, §3.7） |
| A-P1-7 | **P1** | `LifeDatabase` SQLite WAL・再入検知・非同期読取・`explored_chunks` 上限・`onDisable` ドレイン手順欠落 | §3.9 を新設し PRAGMA・`integrity_check`・`user_version=1`・`ContextClassLoader`＆自己再入フェイルファスト・メインスレッド同期禁止・上限キャッシュ＋`INSERT OR IGNORE`・5 段階終了順を明記 |
| B-P1-2 | **P1** | 建築士「トビの常連」割引と `TraderHaggleRules` D-047 絶対下限・`B-238` 除外の未整合 | 割引率 `2%→8%` を D-047 絶対下限で厳格クランプ、`validateNoArbitrage` 回帰テスト必須、固定価格品＆`B-238` 3D 設備除外を明記（§3.7） |
| B-P1-3 | **P1** | 鍛冶フィールド修理＆初期耐久ボーナスと `UnbreakingDurability` 2048LV・`EnchantLoreService` 整合漏れ | `hasMaxDamage()` 準拠・`setMaxDamage`/`unbreaking_base_max` 非改変・Wave 2 Lore 更新連携・初期耐久の `setMaxDamage` 改変禁止を明記（§3.5, §3.7） |
| B-P1-4 | **P1** | 7 職反ファーム抜け穴（製造機/FIFO 押し出し・精錬・醸造段階投入・建築ずらし・ルートチェスト/ジオード上限） | §3.10 高価値/一般バケット分離＋全イベント網羅、精錬は原鉱/鉱石/残骸限定、醸造初回 PDC 限定、建築は自己破壊相殺＋35/分上限、チェストは `LootGenerateEvent`、ジオードガチャ券 `2枚/日` 上限を明記（§3.2.2, §3.10） |
| B-P1-6 | **P1** | `FuguRpg` 旧職スキル委譲対象漏れ（Hit/WeakPoint/Aura/Gui）・`/jobskill` 衝突・`JobSkillAuraListener` タスクリーク | `FuguLife` は `/life /life1 /life2` のみ宣言、`FuguRpg` 側で全旧リスナー/GUI 抑止＋コマンドフォワード＋`JobSkillAuraListener` タスク停止を明記（§3.7, §3.8） |
| B-P1-7 | **P1** | Wave 2〜3 既存統合詳細（`FuguPotions` 濃縮上限/2経路、`FuguCrafting` RARE 枠、`FuguFishing` 売値/ナブラ/レア上限、Companion `renderLifeChip`＆動的キー＆`HudPart.LIFE_HUD`） | §3.7 へ全 4 モジュールの適用経路・上限・描画排他・動的キーラベルを明記 |
| B-P1-8 | **P1** | Wave 4 安全委託工房エスクローの複製/消失・オフライン/満杯返却・起動時孤立 Hold リカバリ不足 | §3.11 を新設し 2 段階 Write-Ahead・受託者インベントリ非経由・CAS 返却＆`life_escrow_claims`・SINK/Hold 分離・起動時自動解放を明記 |
| B-P1-9 | **P1** | キャンプ旗 TP・空中足場・祝福の香炉の安全ガード不足 | キャンプ旗 `PartyService` 限定＋TP 元先双方検証＋ログアウト/死亡/停止時自動撤去、空中足場ブロック非改変方式、祝福の香炉安全バフホワイトリスト＆同パーティ限定を明記（§3.5） |
| A-P2-1 / B-P2-1 | P2 | 計画書と設計メモの旧ドラフト値不一致 | 正本規約を冒頭＆§6 テンプレートへ明記し、設計メモ側の旧数値・旧記述も同期更新 |
| A-P2-2 | P2 | BPS 計算丸め手順と `0 minor` 結果扱い | 単一 `BigInteger` 除算（`/ 10_000^3`）＋`<= 0` スキップを明記（§3.2.1） |
| A-P2-3 / A-P2-4 | P2 | Wave 1 テストゲート `:fugu-core-plugin:test` 抜け・モジュール数表記・Wave 1 実機二重支給注記 | テストゲート・モジュール数（47→49）・Wave 1 運用注記を追加（冒頭, §4 Wave 1, §5） |
| B-P2-2〜P2-4 | P2 | PlacedBlock 将来集約、自動精錬/自動回収 `BlockDropItemEvent(HIGHEST)` 統一、探検家チャンクキャッシュ＆レート制御 | §3.2.2, §3.5, §3.9, §3.10 へすべて反映 |

---

## Round 2（v2 改訂計画書 再確認パトロール）

- **A 班判定**: **`PASS`**（**P0: 0 件 / P1: 0 件** / P2: 3 件・Round 1 全 15 件解消確認・新規矛盾 0 件）
- **B 班判定**: **`PASS`**（**P0: 0 件 / P1: 0 件** / P2: 2 件・Round 1 全 18 件解消確認・新規矛盾 0 件）
- **当時（v2.1 時点）の事前総合判定**: ~~`PASS`（Wave 1 実装着手可・最終監査官レビュー提出可）~~ **【失効：最終監査官 A2/A3 差戻しにより失効。正本 v3（`B-245a-sandbox`）の着工根拠には使用不可】**

### Round 2 軽微 P2 メモの当時（v2.1）反映記録

| ID | 内容 | 当時反映先（v2.1） |
|---|---|---|
| A-P2-A | `fugu-life-core` の Java バージョン表記を親 `build.gradle.kts` の Java 25 ツールチェーン継承へ統一 | `B-245-FUGU-LIFE-REBORN.md` §3.8（v3 でも維持） |
| A-P2-B | `fugu-enchant-bridge` `MiningReentryGuard` 委譲時は `ConcurrentHashMap<UUID, Lease>` でトークン一致解放し、`B150Lane1ACapsAndReentryTest` も共通クリアへ統一（旧 `ACTIVE` 二重管理禁止） | `B-245-FUGU-LIFE-REBORN.md` 当時 §4 Wave 1 Lane 1A（**v3 で廃止・Wave 2 以降へ移管**） |
| B-P2-1 | `Attribute.BLOCK_INTERACTION_RANGE` / `Attribute.GRAVITY` は他プラグイン（`PassiveService`/`PotionAttributes`/`PiercingReachListener`）と共存するため `setBaseValue` 厳禁、`fugu_life:*` キーの `addTransientModifier` / `removeModifier(key)` のみ使用 | `B-245-FUGU-LIFE-REBORN.md` §3.2.2, §3.5, §6 |
| A-P2-C / B-P2-2 | 設計メモ L130 の旧注記（`【提案値・要ユーザー確認】`）を正本参照表現へ統一 | `B-245-LIFE-JOBS-REVIVAL-DESIGN.md` L130 |
