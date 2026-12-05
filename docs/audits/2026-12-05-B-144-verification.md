# B-144 検証結果: 経済全体改修 Wave 4（配備基盤安全化＆全経済総合検証）

- **検証日**: 2026-12-05
- **判定**: **PASS（CLOSED — Wave 0〜4 全行程完了）**
  - 配備スクリプト自動検証（`node distribution/scripts/test-stage-epoch-rollback.mjs`）: **15/15 全 PASS**（PowerShell 5.1 AST 構文エラー 0、`Set-Location` スプリットブレイン本番ガード、ADS `:` 遮断、小文字 hex 正規化＆`-ceq`、`controlEpoch` 自動前進・ダウングレード拒否、SHA-256 改ざん検知、`fugu-core.db`/`playerdata`/`bags.yml` 非改変）
  - 独立パトロール（Gemini 4 Neon）: Round 2 **完全 PASS（P0: 0 / P1: 0 / P2: 0）** — [patrol-deploy](2026-12-05-B-144-patrol-deploy.md)
  - 全 27 経済関連モジュール一括単体テスト: **1,215/1,215 全 PASS（失敗 0・既知環境 skip 3）** — [2026-12-05-B-144-all-economy-tests.log](2026-12-05-B-144-all-economy-tests.log)
  - 実検証環境 `26.2` での `controller-set-desired.ps1` 実動作確認: 既存 `deploymentId` 指定で **`controlEpoch=6, reason=unchanged, HAS_BOM=False`**（`1` への巻き戻りゼロを確認）
  - 最終統合 17 新 JAR 環境での総合ライブ検証（Paper 26.2 検証 `127.0.0.1:1123`・全シナリオ `fuguVia=0`）:
    - Wave 3 クローズ直後＋Wave 4 追加総合回帰の計 **10 シナリオ（11 ラン）すべて PASS**
      - `b143-wave3-hardening`（2 回連続 PASS・6/6・スクショ 5 枚）
      - `b142-shop-unification`（6/6・Wave 2 本検証で 2 回連続 PASS＋スクショ 8 枚）
      - `b140-wave0-stopbleed`（6/6・Wave 0 本検証で 2 回連続 PASS＋スクショ 7 枚）
      - `tax`（8/8・スクショ 3 枚）
      - `auction`（8/8・スクショ 5 枚）
      - `casino-limits`（7/7）
      - `price-table`（6/6）
      - `money-top`（4/4）
      - `combat-reborn-p6-runes`（6/6・B-136 非破壊）
- **本番サーバー (`C:\Users\12100f\Desktop\26.2 - コピー`)**: **完全未変更**（最終更新 `2026/09/01` 維持）
- **残留環境チェック**: `PORT1123=0` / `MARKER=False` / `VIA=0` / `FuguServerShop.jar=False` / `properties`・`ops.json` SHA-256 復元一致

---

## 1. Wave 4 変更・新設ファイル一覧

| ファイル | 内容 |
|---|---|
| `distribution/scripts/controller-set-desired.ps1` | `controlEpoch` 自動算出（DB `control_contract` 優先＋`desired-state.json` の最大値から同一 ID 維持・変更時 `+1`）、ダウングレード/同 epoch 別 ID 拒否、小文字 hex 正規化＆`-ceq`、`GetUnresolvedProviderPathFromPSPath` 正規化、UTF-8 BOM なし原子的置換、Node `{ readOnly: true }` 読取の `finally { db.close(); }`＆フェイルクローズ |
| `distribution/scripts/stage-prod-26.2.ps1` | 事前自動バックアップ `Backup-TargetRuntime`（`plugin-backups\stage-YYYYMMDD-HHmmss\` へ `Fugu*.jar`・`desired-state.json`・`traders.yml`・`manifest.json` のみ退避；DB/`playerdata`/`bags.yml`/`secrets`/`ai-worker` 厳格除外）、`FuguCombat-*.jar` 重複掃除（`.jar.disabled` 誤一致防止）、`Test-ProductionPath` 相対パス正規化、`controller-set-desired.ps1` 終了コード検証 |
| `distribution/scripts/rollback-26.2.ps1`（新規） | `-AllowProduction` 本番保護、停止確認、ホワイトリスト＋ADS(`:`)・トラバーサル遮断＋`Test-PathUnderRoot`、全ファイル SHA-256 事前照合、`-DryRun`、`desired-state.json` の `controller-set-desired.ps1` 経由安全前進復元 |
| `distribution/scripts/test-stage-epoch-rollback.mjs`（新規） | `Temp\opencode` 隔離・15 ケース自動テスト（全 PASS） |

---

## 2. 全 27 経済関連モジュール単体テスト総括（Wave 0〜4 統合後）

| モジュール | テスト数 | 失敗 | スキップ |
|---|---:|---:|---:|
| `fugu-contracts` | 42 | 0 | 0 |
| `fugu-core-api` | 3 | 0 | 0 |
| `fugu-core-paper` | 104 | 0 | 0 |
| `fugu-core-plugin` | 82 | 0 | 1 |
| `fugu-vault-bridge` | 6 | 0 | 0 |
| `fugu-rewards-bridge` | 1 | 0 | 0 |
| `fugu-proposal-contract` | 24 | 0 | 1 |
| `fugu-proposal-bridge` | 26 | 0 | 0 |
| `fugu-economy-proposal-worker` | 35 | 0 | 1 |
| `fugu-jobs-bridge` | 22 | 0 | 0 |
| `fugu-minion-bridge` | 27 | 0 | 0 |
| `fugu-villager-bridge` | 44 | 0 | 0 |
| `fugu-trade` | 26 | 0 | 0 |
| `fugu-sign-shop` | 49 | 0 | 0 |
| `fugu-auction` | 26 | 0 | 0 |
| `fugu-market` | 66 | 0 | 0 |
| `fugu-gacha` | 134 | 0 | 0 |
| `fugu-bags` | 21 | 0 | 0 |
| `fugu-holdings` | 12 | 0 | 0 |
| `fugu-player-ux` | 45 | 0 | 0 |
| `fugu-enchant-bridge` | 95 | 0 | 0 |
| `fugu-crafting` | 41 | 0 | 0 |
| `fugu-combat` | 123 | 0 | 0 |
| `fugu-rpg` | 97 | 0 | 0 |
| `fugu-raid` | 7 | 0 | 0 |
| `fugu-potions` | 25 | 0 | 0 |
| `fugu-command-hub` | 32 | 0 | 0 |
| **合計（27 モジュール）** | **1,215** | **0** | **3** |

---

## 3. Wave 0〜4 全行程サマリ

| Wave | バッチ | 主な達成内容 | 状態 | 検証報告 |
|---|---|---|---|---|
| **Wave 0** | `B-140` | 経済緊急止血（13 モジュール：Crafter 紙複製・ガチャ景品 PDC・スロット下限 100＆確率比例化・クラフト継承・Infinity 建材限定・砥石 PDC・追いつき/速築/LUCK/`/raid`/DeathKeep/Bags/Auction/SignShop/Claim） | **CLOSED PASS** | [B-140](2026-12-05-B-140-verification.md) |
| **Wave 1** | `B-141` | 経済コア正常化（6 モジュール：国庫/預かり `SYSTEM` 分離・`AnonymousAggregateCore`・`CurrencyCore` `afterCommit`・`PriceOracleCore` キャッシュ＆CSV 307 パターン逆転 0・AI ±3% 内側丸め＆dirty 保護・Jobs 累積差分課税・報酬 4 種＆Vault） | **CLOSED PASS** | [B-141](2026-12-05-B-141-verification.md) |
| **Wave 2** | `B-142` | `fugu-server-shop` → `fugu-villager-bridge` 完全統合（Core V14・`/fuguprice` 移設・`FuguMinionBridge` 独立・9 人目旅商人ポッケ＆バッグ 5 種・薬屋極端ポーション 13 種・闇市査定＆ガチャ景品ボーナス 0・NPC 訪問解放＆`/shop` 遠隔取引・100% SINK・`fugu-server-shop/` 廃止） | **CLOSED PASS** | [B-142](2026-12-05-B-142-verification.md) |
| **Wave 3** | `B-143` | 全 13 モジュール堅牢化＆SINK 統一完遂（Trade/SignShop/Auction・Market モブ差分＆平均回帰＆売却ネット精算・Gacha 購入 SINK＆カジノ国庫維持＆`shutdown` デッドロック根絶・Bags/Holdings・PlayerUX SINK 統一＆デスキープ査定網羅・Enchant/Crafting/Combat/RPG/CommandHub） | **CLOSED PASS** | [B-143](2026-12-05-B-143-verification.md) |
| **Wave 4** | `B-144` | 配備基盤安全化（`controlEpoch` 自動インクリメント OP-01/BUG-144 解消・事前自動バックアップ・`rollback-26.2.ps1` 新設・15 ケース自動テスト）＆全 27 モジュール 1,215 テスト＋総合実機検証 | **CLOSED PASS** | 本書 |

### 実クライアント OpenGL スクリーンショット証跡（`economy-shop`・7 枚・Visual QA Round 3 全 PASS）
- 実行コマンド: `distribution/scripts/real-client-test.ps1 -Scenario economy-shop`（`CLIENT exit=0`・`reportPass=True`・`fuguErrors=0`・`properties`/`ops` SHA-256 復元一致・残留村人 0・本番未変更）
- 独立目視 Visual QA（Gemini 4 Neon `read_only`）: **全 7 枚 PASS（P0: 0 / P1: 0）**
  1. [01-shop-hub-9traders.png](2026-12-05-B-144-evidence-shots/real-client-economy/01-shop-hub-9traders.png) — `/shop` 9 人トレーダーハブ（`旅商人 ポッケ` ホバーツールチップ・横断検索・闇市直通）
  2. [02-shop-search-backpack.png](2026-12-05-B-144-evidence-shots/real-client-economy/02-shop-search-backpack.png) — `/shop search バックパック` 横断検索結果（5 種＋`[レジェンダリー]` ツールチップ）
  3. [03-trader-pokke-general-buy.png](2026-12-05-B-144-evidence-shots/real-client-economy/03-trader-pokke-general-buy.png) — 9 人目 `旅商人 ポッケ` 購入画面（バックパック＋実用品＋下段 9 枠バー）
  4. [04-trader-lila-potion-extreme13.png](2026-12-05-B-144-evidence-shots/real-client-economy/04-trader-lila-potion-extreme13.png) — `薬屋 リラ` 購入画面（極端ポーション 13 種統合・`効果2倍ポーション` ツールチップ）
  5. [05-trader-blackmarket-sell-appraisal.png](2026-12-05-B-144-evidence-shots/real-client-economy/05-trader-blackmarket-sell-appraisal.png) — `闇市 ザン` 売却タブ（5 品目表示＋情報ボタン「下のインベントリをクリックして売却 / エンチャント査定 `√Lv×45`」）
  6. [06-fuguprice-and-bukka-chat.png](2026-12-05-B-144-evidence-shots/real-client-economy/06-fuguprice-and-bukka-chat.png) — 闇市エンチャント剣査定売却（`+1726.57`・エンチャント `+1006.00`）＋`/fuguvillager quote DIAMOND`＋`/bukka`＋`/slot 50` 最小 100 コイン制限チャット
  7. [07-all-9-traders-world.png](2026-12-05-B-144-evidence-shots/real-client-economy/07-all-9-traders-world.png) — ワールド実景・全 9 トレーダー横 1 列整列（BetterModel 3D モデル 8 人＋バニラ革細工師 `旅商人 ポッケ` 1 人）

### 残課題・ユーザー確認待ち事項（本番反映前）
1. **デザイン待ち**: 9 人目トレーダー `general`（仮名 `旅商人 ポッケ`・仮文言・BetterModel 専用モデルなし、現行はバニラ革細工師フォールバックで動作）の最終名称・文言・モデル。
2. **本番サーバー (`C:\Users\12100f\Desktop\26.2 - コピー`) への反映**: ルール通り未変更。ユーザー OK が出た会話で、`distribution/manifests/platform-s0-s3.json` のハッシュ更新（B-092）またはバックアップ付きステージ手順にて反映可能。
3. **コミット時注意**: `distribution/resourcepack/FuguGachaTickets.zip` は毎回コミットから外す。
