# B-141 検証結果: 経済全体改修 Wave 1（経済コア・国庫分離・Oracle・AI・Jobs 累積課税・報酬基盤）

- **検証日**: 2026-12-05
- **判定**: **PASS**
  - 単体テスト: 全 6 モジュール **285/285 PASS（失敗 0・既知 skip 3）** — [2026-12-05-B-141-gradle-test.log](2026-12-05-B-141-gradle-test.log)
  - 独立パトロール: 1 班 Round 3（307 パターン逆転スイープ 0 件）・2 班 Round 2 とも **完全 PASS（P0: 0 / P1: 0 / P2: 0）** — [patrol-1a1c](2026-12-05-B-141-patrol-1a1c.md) / [patrol-1b1d](2026-12-05-B-141-patrol-1b1d.md)
  - 実機ライブ検証（Paper 26.2 検証 `127.0.0.1:1123`）:
    - `tax`: **2 回連続 PASS（8/8、`fuguVia=0`、スクショ 3 枚）**（Jobs 累積差分課税・ネット先払い・国庫直接発行・焼却非ミント `dSource==wantNet+treasury && ds==0`＋看板店/直接取引 2% 税）
    - `price-table`: **2 回連続 PASS（6/6、`fuguVia=0`）**（新 1,434 品目 CSV の `/fuguprice reset-to-table --all` 適用確認）
    - `money-top`: **PASS（4/4、`fuguVia=0`、スクショ 1 枚）**（国庫/市場預かり除外確認）
    - 実 DB 読取確認（`26.2\plugins\FuguCore\fugu-core.db`）：国庫 `...0001`・市場預かり `...0002` の `account_kind = 'SYSTEM'` 正規化、新 `oracle-base.csv` 価格、`item_trade_log` 固定幅 3 桁ミリ秒 UTC 確認
    - ※`ai-price` は検証 `FuguProposalBridge/config.yml` が B-108 の `auto-apply-within-guardrail: false` / `require-dual-approve: true` であり、自動適用が抑止される正常挙動を確認（旧シナリオ前提との差異）。
- **本番サーバー (`C:\Users\12100f\Desktop\26.2 - コピー`)**: **未変更**（旧 4 JAR は `26.2\plugin-backups\20261205-pre-b141\` へ退避済み）
- **残留環境チェック**: `PORT1123=0` / `MARKER=False` / `VIA=0` / `properties`・`ops.json` SHA-256 復元一致

---

## 1. 配置 JAR と SHA-256（検証 `C:\Users\12100f\Desktop\26.2`）

| JAR | 配置先 | サイズ (bytes) | SHA-256 |
|---|---|---:|---|
| `FuguCore.jar` | `26.2\plugins\` | 17,307,319 | `61f3f80c65bdaa805a4e68bde65898ff57ac939ab3f8fc7363eb2e94cc421f82` |
| `FuguProposalBridge.jar` | `26.2\plugins\` | 73,556 | `b3a158d107f98b373d6d0b7f357bb9a8ff8bb0edce317daed1bd30a5477bc1ab` |
| `FuguJobsBridge.jar` | `26.2\plugins\` | 40,447 | `c437b55d728e22f0a8803e6b76fba2e114d51e79068de858cf32df6f8af8c667` |
| `FuguEconomyProposalWorker.jar` | `26.2\ai-worker\` | 79,461 | `6e4daf0b2ff93b00a7935b4495088809da5e6c85c4f1b0cb45af71d9407ad9da` |

---

## 2. 単体テスト結果（全 6 モジュール・クリーンビルド）

| モジュール | テスト数 | 失敗 | スキップ | 状態 |
|---|---:|---:|---:|---|
| `fugu-core-paper` | 100 | 0 | 0 | PASS |
| `fugu-core-plugin` | 78 | 0 | 1 | PASS（※既知環境 `PlayerdataPathsTest`） |
| `fugu-proposal-contract` | 24 | 0 | 1 | PASS |
| `fugu-proposal-bridge` | 26 | 0 | 0 | PASS |
| `fugu-economy-proposal-worker` | 35 | 0 | 1 | PASS（※実 API キー前提テスト） |
| `fugu-jobs-bridge` | 22 | 0 | 0 | PASS |
| **合計** | **285** | **0** | **3** | **BUILD SUCCESSFUL** |

---

## 3. 実機ライブ検証・DB 実測・スクリーンショット証跡

### 実機検証済み（スクリーンショット・実 DB 証跡あり・指揮官目視確認済み）
1. **`tax` Run 1 / Run 2（2 回連続 PASS）**: `20261205-111026-tax.json` / `20261205-111143-tax.json`（`steps=8/8, fuguVia=0`）
   - [01-ジョブズ税.png](2026-12-05-B-141-evidence-shots/tax/01-ジョブズ税.png) — Jobs 累積差分課税・ネット額先払い・国庫直接発行・`system:sink == 0` & `system:source` 差分一致を実 DB 検証
   - [02-看板店.png](2026-12-05-B-141-evidence-shots/tax/02-看板店.png) / [03-取引結果.png](2026-12-05-B-141-evidence-shots/tax/03-取引結果.png) — 看板店 2% 税・直接取引 2% 税の回帰確認
2. **`price-table` Run 1 / Run 2（2 回連続 PASS）**: `20261205-111256-price-table.json` / `20261205-111640-price-table.json`（`steps=6/6, fuguVia=0`）
   - 実 DB 読取確認：`minecraft:snowball=0.4`, `oak_leaves=0.3`, `enchanted_book=10`, `resin_clump=0.2`, `white_bundle=12`, `blue_banner=108`, `exposed_cut_copper=8.25`
3. **`money-top`（PASS）**: `20261205-111811-money-top.json`（`steps=4/4, fuguVia=0`）
   - [01-所持金トップ.png](2026-12-05-B-141-evidence-shots/money-top/01-所持金トップ.png) — 国庫/市場預かり除外確認
4. **実 DB 構造確認（`26.2\plugins\FuguCore\fugu-core.db` 読取専用）**:
   - `accounts`: `00000000-...-0001` および `00000000-...-0002` の双方が `account_kind = 'SYSTEM'` へ自動正規化済み
   - `item_trade_log`: 最新行の `created_at_utc` が固定幅 3 桁ミリ秒 UTC（例 `2026-12-05T02:17:41.373Z`）で記録済み

### 単体テスト＋独立パトロール検証済み（ゲーム内実機操作は未検証）
以下は単体テスト（285 件中）と独立パトロール（両班最終 PASS）で厳密確認済みだが、実機スクショは未取得のため **ゲーム内未検証** と明記する：
- `SingleWriterSqliteEngine.close()` ドレイン・`afterCommit` ロールバック破棄・`CurrencyCore` 64bit overflow 拒否
- `AnonymousAggregateCore` の多通貨除外・HOLD 非二重計上・キャンセル非計上
- `OracleApplier` / `ProposalDocument` 低価格品 ±3% 内側丸め・`FuguProposalBridge` の `PENDING` 時 dirty 保護・`max-eval-targets: 120`・`applyToOracle` 停止時 `reopen`・`EconomyProposalWorkerMain` BOM/1MiB 制限
- `OnlineBonusService` の 02:00 JST 跨ぎリトライ二重付与防止・`DailyChallengeService` の 02:00 境界・未フラッシュ進捗マージ・TP/自傷除外、`AchievementRewardService` の GameMode/重複キャッシュ、`LoginRewardGui` の 02:00 跨ぎオープン、`FuguVaultPolicy` 負数拒否
