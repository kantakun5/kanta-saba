# B-141: 経済全体改修 Wave 1（経済コア・国庫分離・Oracle・AI・Jobs 累積課税・報酬基盤の正常化）

- **作成日**: 2026-12-05
- **状態**: **CLOSED PASS（2026-12-05 — 単体 285/285 PASS・独立 Patrol 両班 PASS［P0:0/P1:0/P2:0・307 パターン逆転 0］・ライブ `tax` / `price-table` 各 2 回連続 PASS＋`money-top` PASS・実 DB ＆スクショ証跡保存済み）**
- **検証レポート**: [2026-12-05-B-141-verification.md](../audits/2026-12-05-B-141-verification.md)
- **親監査**: `C:\Users\12100f\.opencode\plan\economy-full-audit-2026-12-04.md`
- **前提**: [B-140](B-140-ECONOMY-WAVE0-STOPBLEED.md) CLOSED PASS（2026-12-05）
- **対象環境**: 検証サーバー `C:\Users\12100f\Desktop\26.2`（ポート 1123）のみ。**本番 `26.2 - コピー`・秘密・プレイヤー DB・デザイン領域は一切触らない**。

---

## 1. ゴール / 非ゴール

### ゴール
Wave 2（`fugu-server-shop` → `fugu-villager-bridge` 完全統合）および Wave 3 の土台となる **経済コア・価格 Oracle・Jev AI・Jobs 段階税・日次報酬基盤** の構造欠陥を一掃する。

1. **レーン 1A（`fugu-core-paper` + `distribution/prices/oracle-base.csv`）**
   - **国庫・市場預かりの `SYSTEM` 分離（ECO-C22）**:
     - `CurrencyCore`: 国庫 UUID（`00000000-0000-0000-0000-000000000001`）および市場預かり UUID（`00000000-0000-0000-0000-000000000002`）をシステム疑似口座と定義。`ensurePlayerAccount` ではこれらを `account_kind = 'SYSTEM'` で作成し、`ensureFixtureCurrencyAndAccounts` 起動時にも既存の該当行を `UPDATE accounts SET account_kind = 'SYSTEM'` で正規化する（V1 スキーマ `CHECK (account_kind IN ('PLAYER', 'SOURCE', 'SINK', 'SYSTEM'))` 準拠）。
     - `CurrencyCore.getBalance`: 口座未作成でも `ensurePlayerAccount` で 0 残高ゴースト口座を作らず `0L` を返す読取専用化＋`StaleEpochException` / `QueueFullException` を `BalanceResult.error(...)` にマップ。`applySourceRewardLegs` でも `upsertAccount(SYSTEM_SOURCE, ...)` を呼び、`applyDelta` で `Math.addExact` オーバーフロー検証を追加。
     - **コミット後通知（H-4） & `SingleWriterSqliteEngine.close()` ドレイン（M-1）**: `SingleWriterSqliteEngine` にトランザクション `COMMIT` 成功後コールバック（post-commit hook）を追加し、`CurrencyCore` の `postSourceRewardTx` / `postSinkChargeTx` / `holdFundsTx` / `captureHoldTx` / `releaseHoldTx` / `transferTx` および `OperationCoordinator.executeRewardTx` すべてが `COMMIT` 後に残高変更を通知するよう統一。`close()` は即 `interrupt()` せずキュー残件をドレイン完了まで待機（タイムアウト時のみ interrupt し未完了 future を例外完了）。
     - **`AnonymousAggregateCore` & `CashTopCore` 修正（ECO-C22 / H-6）**:
       - `AnonymousAggregateCore`: `balances` に `bp.currency_id = 'fugu_coin'` とシステム UUID 除外、`systemFlow` に `p.currency_id = 'fugu_coin'`、`periodTransferAbs` に `p.currency_id = 'fugu_coin' AND p.account_id NOT LIKE 'escrow:%' AND o.status = 'COMMITTED'` を追加（HOLD 二重計上・キャンセル取引計上を解消）。
       - `CashTopCore`: デフォルトで国庫・市場預かり UUID を除外。
   - **`PriceOracleCore`・`ItemTradeLogCore`・`oracle-base.csv` 正常化（H-1 / H-6 / M-7 / M-9 / EC-01）**:
     - `PriceOracleCore`: `applyLocked` / `resetToTableLocked` / `ensureSeedCatalogLocked` 内の writer 順序でキャッシュ更新（並列上書きレース解消）、`getQuote` で `catalogWarm` 先チェック、失敗時キャッシュクリア。`applyLocked` で `price_oracle_apply_log` に同一 `proposal_id`（`'admin-reset'` 除く）が存在すれば `DUPLICATE_PROPOSAL` で拒否（DB 層リプレイ防止）。`readyDirtyLocked(nowEpochSec)` が引数時刻基準でクールダウン計算するよう修正、`baseTable()` が CSV 含む全カタログを返すよう統一。
     - `ItemTradeLogCore`: タイムスタンプ書込・検索とも固定幅ミリ秒 3 桁 UTC（`yyyy-MM-dd'T'HH:mm:ss.SSSX`）へ統一（`'.' < 'Z'` による 1 秒境界ズレ解消）。`price_oracle_dirty` への挿入は `price_oracle_catalog` 存在時のみに限定。
     - **`oracle-base.csv` 異常暫定価格の是正（EC-01）**: 雪玉 (`10.00 → 0.40`)・雪 (`10.00 → 0.20`)・雪ブロック (`2.00` 維持、4×0.40=1.60 < 2.00 で逆転解消)、全葉ブロック (`10.00 → 0.30`)、全雑草・シダ・海草・通常花類 (`10.00 → 0.30〜0.50`)、素の `minecraft:enchanted_book` (`500.00 → 10.00`) を是正し、`fugu-core-paper/src/main/resources/prices/oracle-base.csv` と `distribution/prices/oracle-base.csv` を同期。分解/変換の価格逆転が無いことを検証する単体テストを追加。
   - **`LoginRewardPeriods`（M-3）**: `consecutiveWithGrace` で最新受取日と `currentPeriod` の差が 2 日超なら連続日数 0 にリセット。

2. **レーン 1B（`fugu-proposal-contract`, `fugu-proposal-bridge`, `fugu-economy-proposal-worker`）**
   - **`OracleApplier` & `ProposalDocument` の ±3% 内側丸め（H-2）**: 値上げ時は切捨て（`Math.floor(bound * 100.0 + 1e-9) / 100.0`）・値下げ時は切上げ（`Math.ceil(bound * 100.0 - 1e-9) / 100.0`）で必ず ±3% ガードレールの内側へ収め、丸め後同値ならスキップ。`Infinity` / `NaN` / 範囲外ガードも徹底。
   - **`FuguProposalBridge` の dirty 保護・フル取得上限・PullGate・承認滞留解消（H-3 / M-7 / L-3）**:
     - `PENDING` 登録のみ（未適用）では `clearAllDirty` / `clearDirtyTargets` を呼ばず、実際に評価完了・適用した対象のみ（`cut_by_top12` は残す）クリア。
     - フル取得時に 1,434 品目全件を直列 32 連 POST しないよう `max-eval-targets`（既定 120、取引実績のある品目優先）で安全バッチ化。
     - `runAuto` の `pullGate.end()` をメインスレッド取り込み完了後へ移動。停止中承認（`applyToOracle`）時は `inbox.reopen` で `ACCEPTED_STUB` 滞留を防止。`ClickEvent.runCommand` の先頭 `/` 欠落を修正。
   - **`EconomyProposalWorkerMain` 堅牢化（L-2）**: `secretFile` 読込の UTF-8 BOM 除去、`bytes.length > 1_048_576` のバイト長制限、有界スレッドプール化、既定シークレット警告/本番拒否強化。

3. **レーン 1C（`fugu-jobs-bridge`）**
   - **`JobsBracketTax` 累積差分課税化（ECO-C20）**: `cumulativeTax(long totalGrossMinor, List<Bracket>)` を実装し、`taxOnPayout(before, payout, brackets) = cumulativeTax(before + payout) - cumulativeTax(before)` に修正（1 tick 0.15 コイン連続作業での `FLOOR` 脱税を完全根絶）。国庫配分も `treasuryOnDelta(taxBefore, taxAfter, shareBps)` の累積差分算出で 1 minor 課税連続時の国庫 0% 問題を解消。
   - **ネット額先払い＋国庫直接発行（H-1 / H-8）**: `JobsPaymentBridgeListener` でグロス先払い→後払い税徴収（残高消費による脱税）を廃止し、プレイヤーへは最初から `net = gross - tax` を `postSourceRewardAsync` で支払い、国庫分 `treasuryMinor` は国庫アカウント（`treasury-player-uuid`）へ直接 `postSourceRewardAsync` で発行（焼却分は最初からミントしない）。
   - **`JobsPayAccumulator` 修正（M-1）**: `credited` の加算を `postJobsPay` 成功後（または失敗時減算）へ修正、`chains` の完了済みエントリ自動削除、`stop()` で進行中 flush 完了を適切に待機。

4. **レーン 1D（`fugu-core-plugin`）**
   - **`OnlineBonusService`（ECO-C23 / M-4）**: コイン付与を 1 スロット単位の固定冪等キー（`...-15m-<period>-<slotIndex>`）へ変更して途中失敗後の二重付与を根絶、`FuguCorePlugin.onDisable` でオンラインプレイヤーのセッション累計をフラッシュ、`GameMode.SURVIVAL` / `ADVENTURE` 判定を追加。
   - **`DailyChallengeService` & `DailyChallengeListener`（H-7 / M-5）**: `claim()` 冒頭で `periodId` を 1 回確定して `claimOne`/`claimBonus` へ引き渡し（02:00 境界クラッシュ防止）、`PendingKey` に `periodId` を含める、`coinMinor > 0L` 時のみ `postSourceReward` を呼ぶ（0 コイン設定クラッシュ防止）、`onMove` で `PlayerTeleportEvent` / 乗物 / グライド / 10m 超移動を除外、`onDamage` で自傷除外。
   - **`AchievementRewardService` & `AchievementRewardListener`（H-5）**: `GameMode.SURVIVAL` / `ADVENTURE` 判定追加、プレイヤーごとの既付与実績キーキャッシュで毎ログイン同期 SQLite 連続書込を解消、設定変更時の `IDEMPOTENCY_CONFLICT` を既付与扱いとして安全スキップ。
   - **`LoginRewardService`（M-3） & `FuguVaultEconomy`（M-6） & `FuguCorePlugin`（L-3）**: `LoginRewardService.status()` の書込副作用除去、`claimAll()` の上限ガード、`tryMilestone` の replay 非カウント、`FuguVaultEconomy.has` の負数拒否＆`refuseWrite` 厳格化、`/fugu claim nosave` への `fugu.admin` 権限チェック追加。
   - **B-136 変更保護**: `CompanionHudPublisher.java`・`EquipEnchantPanelListener.java`・`CompanionHudEquipPanelTest.java` は一切触らない。

### 非ゴール（Wave 1 ではやらない）
- `fugu-server-shop` → `fugu-villager-bridge` 統合・Core V14 トレーダー解放/在庫テーブル（Wave 2 / B-142）
- P2P・市場・ガチャ・バッグ・PlayerUX の残り修正（Wave 3 / B-143）
- `stage-prod-26.2.ps1` の `controlEpoch` 自動増分（Wave 4 / B-144）

---

## 2. 並列レーン分担（モジュール非重複）

| レーン | 担当 | 対象モジュール |
|---|---|---|
| 1A | Gemini 4 Hydrogen (agy) | `fugu-core-paper`（＋`distribution/prices/oracle-base.csv`） |
| 1B | Gemini 4 Hydrogen (agy) | `fugu-proposal-contract`, `fugu-proposal-bridge`, `fugu-economy-proposal-worker` |
| 1C | Gemini 4 Hydrogen (agy) | `fugu-jobs-bridge` |
| 1D | Gemini 4 Hydrogen (agy) | `fugu-core-plugin` |
| 検証 | Gemini 4 Neon (agy) パトロール | 全 4 レーンを独立精査 |

---

## 3. 検証・受け入れ条件

- [x] 全 6 モジュールのクリーン単体テスト（新規回帰テスト含む）全 PASS、ログを `docs/audits/2026-12-05-B-141-gradle-test.log` へ保存（285/285 PASS、失敗 0、skip 3）。
- [x] 独立パトロール（Gemini 4 Neon agy）が全 4 レーンを精査し P0/P1/P2 指摘 0 件で PASS（`docs/audits/2026-12-05-B-141-patrol-1a1c.md` Round 3 / `patrol-1b1d.md` Round 2）。
- [x] 検証サーバー `26.2` へ変更 JAR 4 本を配置（旧版退避 `20261205-pre-b141`）し、`tax` 2 回連続 PASS・`price-table` 2 回連続 PASS・`money-top` PASS・実 DB 確認、スクショ証跡を `docs/audits/2026-12-05-B-141-evidence-shots/` に保存。
- [x] 検証レポート `docs/audits/2026-12-05-B-141-verification.md` を記録（実機検証済みと単体/パトロール済みを明確分離）。
- [x] 本番 `26.2 - コピー`・秘密・プレイヤー DB 未変更、残留プロセス 0（`PORT1123=0` / `MARKER=False` / `VIA=0`）。
