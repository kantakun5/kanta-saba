# B-154 検証結果: 株式・為替市場 Phase 1（SQLite 永続化・実為替履歴＆締切約定・並列耐性・4B 数値改定）

- **検証日**: 2026-12-06
- **計画書**: [docs/batches/B-154-MARKET-CORE-SQLITE-FX.md](../batches/B-154-MARKET-CORE-SQLITE-FX.md)
- **文言仕様**: [docs/design/MARKET-COPY.md](../design/MARKET-COPY.md)
- **ブランチ / worktree**: `feat/b152-market-hardening`（レーン `ses_db9e0b0bfffecaE3Fz4oMCEeaK`）
- **最終判定**: **CLOSED PASS**
  - 単体テスト（`:fugu-market:test --rerun-tasks --no-daemon`）: **93 / 93 PASS（failures=0, errors=0, skipped=0）**
  - 独立パトロール（`agy-claude`・読み取り専用監査）: Round 1（P1:1）→ Round 2（P1:1）→ **Round 3 PASS（P0: 0 / P1: 0 / P2: 3 任意改善）**
  - 実機ライブ検証（Paper 26.2 検証スロット `slot-2` / `127.0.0.1:1124`・全 4 シナリオ計 5 ラン全 PASS・`fuguVia=0`）:
    - `b154-market-hardening`: **2 回連続 PASS（7/7、`fuguVia=0`）**
    - `market`: **PASS（8/8、`fuguVia=0`）**
    - `market-tuning`: **PASS（6/6、`fuguVia=0`）**
    - `market-sales-signal`: **PASS（4/4、`fuguVia=0`）**
- **本番サーバー (`C:\Users\12100f\Desktop\26.2 - コピー`)**: **完全未変更**（検証旧ファイルは `slot-2\plugin-backups\20261206-pre-b154\` へ退避済み）
- **残留環境チェック**: ポート `1124` 停止確認・`Via*.jar` 残存なし・`properties` / `ops.json` / `config.yml` SHA-256 復元 `match=True`・`fugu-coord` リース全解放済み

---

## 1. ステージ配備 JAR と SHA-256（検証 `slot-2\plugins\`）

| JAR | サイズ (bytes) | SHA-256 |
|---|---:|---|
| `FuguMarket.jar` | 199,784 | `1c9f6b5d7ef283c794970b525acfd26d578d7a562d3320f2e1d5724ddd9865f5` |

※ `fugu-core-*` は本バッチ無変更のため既存の検証 JAR をそのまま維持し、`FuguMarket` は `compileOnly(libs.sqlite.jdbc)` ＋ `depend: [FuguCore]` 経由で `org.sqlite.JDBC` を直接ロードする構成で実機稼働を確認した。

---

## 2. 単体テスト結果（`fugu-market` 全 11 スイート）

- **実行コマンド**: `JAVA_HOME=C:\fugu-work\tools\jdk-25 .\gradlew.bat :fugu-market:test --rerun-tasks --no-daemon`
- **結果**: `BUILD SUCCESSFUL`（**93 / 93 PASS**）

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
| `dev.fugu.market.MarketSalesTest` | 2 | 0 | 0 | 0 | PASS |
| `dev.fugu.market.MarketSettingsTest` | 1 | 0 | 0 | 0 | PASS |
| `dev.fugu.market.MarketStoreTest` | 15 | 0 | 0 | 0 | PASS |
| **合計** | **93** | **0** | **0** | **0** | **PASS** |

---

## 3. 独立パトロール結果（`agy-claude`）

- **Round 1（FAIL: P0:0 / P1:1 / P2:7）**: `MarketEconomy.hold()` が非 OK 結果・例外の `FuguErrorCode`（`COMMIT_UNKNOWN` / `QUEUE_FULL` 等）を潰していた P1 を指摘 → `MarketEconomy.payHold(result, err)` で全 5 非同期経路のエラーコードを保持し、`holdBuy` / `holdPendingBuy` が不確定時にリトライ可能な状態（`BUY_OPEN` / `HOLDING`）を保つよう修正＋単体テスト追加。
- **Round 2（FAIL: P0:0 / P1:1 / P2:3）**: `MarketBroker.paySellEscrow` が `COMMIT_UNKNOWN` でも `failSell` を呼びポジション復元→二重払戻リスクがある P1 を指摘 → `pay.isRetryableUnknown()` 時は `SELL_RESERVED` を維持し冪等キー `mkt-<id>-sell-escrow` で再試行するよう修正＋`unknownTransferOnSellEscrowKeepsSellReservedWithoutDoublePayout` テスト追加。
- **Round 3（PASS: P0:0 / P1:0 / P2:3）**: 残存 P0/P1 ゼロで PASS。
- 実機移行テストで見つかった旧本番 `market.book` v1 形式（`seed`/`escrow`/`players` 等のキー行形式）および Paper クラスローダ上の `org.sqlite.JDBC` 直接生成を修正し、`realProductionFormatMarketBookMigratesCleanly` テストを追加のうえ実機で既存 `market.book` のライブ移行を実証した。

---

## 4. 実機ライブ検証結果（Paper 26.2 / `slot-2` / `127.0.0.1:1124`）

| シナリオ | 実行ログ ID | 結果 | ステップ | 所要時間 | `fuguVia` | 主な検証内容 |
|---|---|---|---:|---:|---:|---|
| `b154-market-hardening` (Run 1) | `20261206-001205-slot-2-p39084` | **PASS** | 7 / 7 | 113.0s | 0 | 実 `market.book` → `market.db` ライブ移行＋バックアップ、SQLite `integrity_check=ok`、`USDJPY`/`EURUSD` 実公表ブートストラップ、為替締切予約→予約一覧→締切前取消＆全額返金、2 ボット並列為替予約→次回公表自動約定、売り予約→二重売り拒否→次回公表自動売却約定、ポートフォリオ/履歴/GUI(`EURUSD`=15, `FUGU`=12, 下段ボタン 48–50)/ローソク足(`10m`/`1h`/`1d`) |
| `b154-market-hardening` (Run 2) | `20261206-001434-slot-2-p39392` | **PASS** | 7 / 7 | 113.1s | 0 | 2 回連続 PASS 確認（再起動後 `market.db` 永続状態から同一フロー全通過） |
| `market`（回帰） | `20261206-001702-slot-2-p15388` | **PASS** | 8 / 8 | 101.6s | 0 | `/kabu admin fx` 即時約定互換・空売り拒否・GUI・架空株売買 |
| `market-tuning`（回帰） | `20261206-002243-slot-2-p37996` | **PASS** | 6 / 6 | 57.9s | 0 | GUI `FUGU`（slot 12）買付・値幅端停止・為替独立稼働・解除後売買 |
| `market-sales-signal`（回帰） | `20261206-002721-slot-2-p29804` | **PASS** | 4 / 4 | 6.6s | 0 | ショップ売却（`villager` チャネル `2000 coins`）→ `YAMA +22 bp` 連動・`SAKURA` 非影響（`market.db` 読み取り対応＋`overlays/market-sales.yml` で B-143 平均回帰を検証無効化） |

### 検証後 `slot-2\plugins\FuguMarket` 実 DB 証跡

- 旧ファイル退避確認: `market.book.migrated-1796483536340`（元の `market.book` から無損失自動移行）
- バックアップ世代: `backups/` 配下に `VACUUM INTO` スナップショット 9 世代（`market-1796483536342.db` 〜 `market-1796484451820.db`）
- SQLite 状態: `PRAGMA integrity_check` = `ok`、`PRAGMA journal_mode` = `wal`
- テーブル件数: `instruments=11`, `positions=3`, `orders=0`, `fx_pending=0`, `trades=12`, `candles=49`, `fx_observations=10`

---

## 5. 実機検証済み vs 単体・パトロール検証済みの区分

- **実機ライブ検証済み**: SQLite WAL/`integrity_check`/バックアップ、実 `market.book` 自動移行、11 銘柄（`EURUSD` 追加・`FUGU` スロット 12 維持）、為替締切予約→締切前取消＆返金→2 プレイヤー並列予約→次回公表自動約定（買・売・二重売り拒否）、`/kabu portfolio`・`/kabu pending`・`/kabu cancel`・`/kabu history`、ローソク足生成（`10m`/`1h`/`1d`）、既存 3 シナリオ回帰。
- **単体テスト＋独立パトロール検証済み（実機ネットワーク／障害注入は未実測）**: 日銀 12 ヶ月 JSON / ECB 90 日 XML / Frankfurter フォールバックの実外部通信パース、Core `COMMIT_UNKNOWN` 時の `holdBuy` / `holdPendingBuy` / `paySellEscrow` 冪等再試行および指数バックオフ（10s→300s・20 回で `SEVERE`）、破損 DB 起動拒否、10 世代超過時の旧バックアップ自動ローテーション。
