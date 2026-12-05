# B-155 検証結果: 株式・為替市場 Phase 2（全 8 社テーマ連動＆セクター相関・日次配当・指値/逆指値・市場 NEWS 板＆個人通知トグル）

- **検証日**: 2026-12-06
- **計画書**: [docs/batches/B-155-MARKET-PHASE2-SIGNALS-DIVIDENDS-LIMITS-NEWS.md](../batches/B-155-MARKET-PHASE2-SIGNALS-DIVIDENDS-LIMITS-NEWS.md)
- **文言仕様**: [docs/design/MARKET-COPY.md](../design/MARKET-COPY.md)
- **ブランチ / worktree**: `feat/b155-market-phase2`（レーン `ses_db9e0b0bfffecaE3Fz4oMCEeaK`）
- **最終判定**: **CLOSED PASS**
  - 単体テスト（`:fugu-market:test :fugu-market:jar --rerun-tasks --no-daemon`）: **99 / 99 PASS（failures=0, errors=0, skipped=0）**
  - 独立パトロール（`agy-claude`・読み取り専用監査）: **Round 1 PASS（P0: 0 / P1: 0 / P2: 4）** → 指摘された P2 4 件（通知切替失敗時のエラー返却・配当 `BigInteger` オーバーフロー防止・`applyBuy` 異常 `costMinor<=0` ガード・期限切れ/0 件配当保存失敗ログ）も全件反映し再テスト **99 / 99 PASS**
  - 実機ライブ検証（Paper 26.2 検証スロット `slot-2` / `127.0.0.1:1124`・全 5 シナリオ計 6 ラン全 PASS・`fuguVia=0`）:
    - `b155-market-phase2`: **2 回連続 PASS（6/6、`fuguVia=0`）**
    - `b154-market-hardening`（回帰）: **PASS（7/7、`fuguVia=0`）**
    - `market`（回帰）: **PASS（8/8、`fuguVia=0`）**
    - `market-tuning`（回帰）: **PASS（6/6、`fuguVia=0`）**
    - `market-sales-signal`（回帰）: **PASS（4/4、`fuguVia=0`）**
- **本番サーバー (`C:\Users\12100f\Desktop\26.2 - コピー`)**: **完全未変更**（検証旧ファイルは `slot-2\plugin-backups\20261206-pre-b155\` へ退避済み）
- **残留環境チェック**: ポート `1124` 停止確認・`Via*.jar` 残存 `0` 件・`properties` / `ops.json` / `config.yml` SHA-256 復元 `match=True`・`fugu-coord` リース全解放済み

---

## 1. ステージ配備 JAR と SHA-256（検証 `slot-2\plugins\`）

| JAR | サイズ (bytes) | SHA-256 |
|---|---:|---|
| `FuguMarket.jar` | 264,706 | `5a267fadc757af0d0a2edf0bb91233e47337a887f4439bbf38225f4e4782619e` |

---

## 2. 単体テスト結果（`fugu-market` 全 12 スイート）

- **実行コマンド**: `JAVA_HOME=C:\fugu-work\tools\jdk-25 .\gradlew.bat :fugu-market:test :fugu-market:jar --rerun-tasks --no-daemon`
- **結果**: `BUILD SUCCESSFUL`（**99 / 99 PASS**）

| テストクラス | テスト数 | 失敗 | エラー | スキップ | 状態 |
|---|---:|---:|---:|---:|---|
| `dev.fugu.market.FeeSplitTest` | 3 | 0 | 0 | 0 | PASS |
| `dev.fugu.market.FxParseTest` | 9 | 0 | 0 | 0 | PASS |
| `dev.fugu.market.FxScheduleTest` | 3 | 0 | 0 | 0 | PASS |
| `dev.fugu.market.MarketBookTest` | 21 | 0 | 0 | 0 | PASS |
| `dev.fugu.market.MarketBrokerTest` | 11 | 0 | 0 | 0 | PASS |
| `dev.fugu.market.MarketCommandTest` | 2 | 0 | 0 | 0 | PASS |
| `dev.fugu.market.MarketMathTest` | 15 | 0 | 0 | 0 | PASS |
| `dev.fugu.market.MarketPhase1HardeningTest` | 11 | 0 | 0 | 0 | PASS |
| `dev.fugu.market.MarketPhase2Test` | 6 | 0 | 0 | 0 | PASS |
| `dev.fugu.market.MarketSalesTest` | 2 | 0 | 0 | 0 | PASS |
| `dev.fugu.market.MarketSettingsTest` | 1 | 0 | 0 | 0 | PASS |
| `dev.fugu.market.MarketStoreTest` | 15 | 0 | 0 | 0 | PASS |
| **合計** | **99** | **0** | **0** | **0** | **PASS** |

---

## 3. 実機ライブ検証結果（Paper 26.2 / `slot-2` / `127.0.0.1:1124`）

| シナリオ | 実行ログ ID | 結果 | ステップ | `fuguVia` | 主な検証内容 |
|---|---|---|---:|---:|---|
| `b155-market-phase2` (Run 1) | `20261206-011509-slot-2-p3636` | **PASS** | 6 / 6 | 0 | 実 `v1` `market.db` → `v2` 無損失自動移行＆10 世代バックアップ回転、NEWS アーカイブ＆個人通知既定 OFF 非配信→ON 購読配信→GUI（slot 47/51/35）トグル、`LIMIT_BUY` 予約→取消全額返金→下落自動約定＆急変 NEWS、`LIMIT_SELL`（利確）＆`STOP_SELL`（損切り）二重売り拒否→自動約定、日次配当保有時間ガード＆同日二重配当抑止 |
| `b155-market-phase2` (Run 2) | `20261206-011844-slot-2-p37296` | **PASS** | 6 / 6 | 0 | 2 回連続 PASS 確認 |
| `b154-market-hardening`（回帰） | `20261206-012323-slot-2-p38056` | **PASS** | 7 / 7 | 0 | Phase 1 SQLite・実為替締切予約/取消/2 ボット並列自動約定・GUI 既存スロット（12/15/48/49/50）互換（`user_version >= 1` へ前進互換化） |
| `market`（回帰） | `20261206-012534-slot-2-p21544` | **PASS** | 8 / 8 | 0 | `/kabu admin fx` 即時約定互換・空売り拒否・GUI・架空株売買 |
| `market-tuning`（回帰） | `20261206-012734-slot-2-p21092` | **PASS** | 6 / 6 | 0 | GUI `FUGU`（slot 12）買付・値幅停止・為替独立稼働 |
| `market-sales-signal`（回帰） | `20261206-012849-slot-2-p2152` | **PASS** | 4 / 4 | 0 | `YAMA`（`INDUSTRY`）売却連動で他セクター `SAKURA`（`TRANSIT`）非影響確認 |

### 検証後 `slot-2\plugins\FuguMarket\market.db` 実 DB 証跡

- `PRAGMA user_version` = `2`、`PRAGMA integrity_check` = `ok`、`PRAGMA journal_mode` = `wal`
- バックアップ世代: `backups/` 配下 10 世代（10 世代超過時の自動ローテーション動作を実機確認）
- テーブル件数: `instruments=11`, `positions=3`, `orders=0`, `fx_pending=0`, `limit_orders=0`, `market_news=18`, `player_prefs=2`, `trades=31`, `candles=451`, `fx_observations=389`（実日銀＋ECB 履歴取得含む）

---

## 4. 実機検証済み vs 単体・パトロール検証済みの区分

- **実機ライブ検証済み**: SQLite `v1→v2` 自動移行・10 世代バックアップ回転、市場 NEWS アーカイブ＆個人通知既定 OFF→ON 配信＆GUI（slot 47 NEWS 板 / slot 51 通知トグル / NEWS 画面 slot 35 トグル）、`LIMIT_BUY` 予約/取消返金/自動約定＆急変 NEWS、`LIMIT_SELL`/`STOP_SELL` 二重売り拒否＆自動約定、日次配当 12 時間保有ガード＆同日二重配当抑止、既存 4 シナリオ回帰。
- **単体テスト＋独立パトロール検証済み（実機時間経過／障害注入は未実測）**: 12 時間超保有後の実配当受領＋01:59 JST 駆け込み買い増しに対する加重平均取得時刻ガード、Core `COMMIT_UNKNOWN` 時の指値 `lim-buy-hold`・配当 `div-escrow`/`div-issue` 冪等再試行、168 時間期限切れ自動解放、ノイズ有効時の 4 セクター相関＆`BULL`/`NORMAL`/`BEAR` レジーム遷移永続化。
