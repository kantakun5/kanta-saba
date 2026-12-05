# B-154 — 株式・為替市場 Phase 1（SQLite 永続化・実為替履歴＆締切約定・並列耐性・4B 数値改定）

- **状態**: **CLOSED（2026-12-06 PASS）** — 検証報告: [docs/audits/2026-12-06-B-154-verification.md](../audits/2026-12-06-B-154-verification.md)
- **作業ブランチ / worktree**: `feat/b152-market-hardening`（レーン `ses_db9e0b0bfffecaE3Fz4oMCEeaK`）
- **対象モジュール**: `fugu-market`（および `distribution/live-test/scenarios/`・`docs/`）
- **前提**: `B-080`・`B-083`・`B-143` CLOSED PASS。他レーン（`B-149`/`B-151`/`B-152`/`B-153`）とモジュール非重複。
- **採番メモ**: `B-152` は戦闘モーション・Studio V2、`B-153` はエンチャント Wave 2 が使用中のため、本市場改修シリーズは `B-154`（Phase 1）→ `B-155`（Phase 2）→ `B-156`（Phase 3）とする。

---

## 0. 全体 3 フェーズロードマップ（ユーザー確定方針: `1A` / `2A` / `3A` / `4B` + NEWS 板＆トースト）

| Phase | バッチ | 対象モジュール | 主な内容 |
|---|---|---|---|
| **Phase 1（本バッチ）** | **B-154** | `fugu-market` | SQLite 永続化（WAL/`FULL`/起動バックアップ 10 世代/`market.book` 自動移行）、OHLC ローソク足＆取引履歴保存、実為替マルチ日足履歴（日銀 `USDJPY`＋ECB 90 日 `EURJPY`/`EURUSD`）、為替締切→次回公表自動約定（先読み抜穴封鎖）、プレイヤー単位並列注文＋スタック再試行バックオフ、`4B` 経済バランス改定、ポートフォリオ損益・予約管理・履歴 GUI/コマンド |
| **Phase 2（次段）** | **B-155** | `fugu-market` | 全 8 社テーマ連動＆セクター相関・市場レジーム、日次配当（02:00 JST・保有時間ガード）、指値/逆指値注文（`limit_orders`）、市場ニュース板（`/kabu news` 過去一覧＋個人通知 ON/OFF トグル・既定 OFF・非 Mod 向け ActionBar/チャットフォールバック） |
| **Phase 3（他レーン完了後）** | **B-156** | `fugu-market`, `fugu-command-hub`, `fugu-companion-*` | Companion 本格証券端末 UI（`McUiPalette`/`McGuiChrome` 準拠・ローソク足/折れ線チャート・ポートフォリオ・指値・NEWS 板）、Companion 画面右上トースト通知（個人 ON/OFF 連携）、`/menu` からのニュース板直接導線 |

---

## 1. B-154（Phase 1）確定仕様

### 1.1 経済バランス改定（`4B` ユーザー承認値）

| 設定キー | 旧値 | 新値（B-154） | 理由 |
|---|---:|---:|---|
| `fee-bps` | `50`（0.5%） | **`50` 維持** | 往復 1%（最小 `0.01`・国庫 50% / 焼却 50%）が短期往復の防波堤 |
| `cap-order-coins` | `5000` | **`25000`** | エリトラ `15,000`・カジノ上限 `10,000` と釣り合う注文規模 |
| `cap-instrument-coins` | `10000` | **`50000`** | 主力銘柄の保有余力拡大 |
| `cap-player-coins` | `20000` | **`150000`** | 複数銘柄の分散投資・為替予約枠の同時運用 |
| `cap-server-coins` | `40000` | **`500000`** | サーバー全体建玉上限の適正化 |
| `cap-profit-coins` | `1000` | **`5000`** | 1 日実現利益の下限（`max(5000, Jobs粗利×0.5)` 維持） |
| `cap-issue-coins` | `2000` | **`10000`** | サーバー 1 日新規発行上限 |
| `escrow-surplus-coins` | `20000` | **`100000`** | 市場余剰スイープ天井 |
| `fx-max-age-days` | `5` | **`10`** | GW・年末年始の大型連休でも為替が止まらない |
| `fx-settlement-mode` | （新規） | **`cutoff`** | 本物の為替公表値に対して締切→次回公表約定を適用（`instant` へ切替可） |
| `fx-boj-cutoff-jst` | （新規） | **`15:00`** | 日銀 17:00 JST 公表の 2 時間前締切（土日スキップ） |
| `fx-ecb-cutoff-jst` | （新規） | **`21:00`** | ECB 16:00 CET/CEST 公表の 2〜3 時間前締切（土日スキップ） |
| `fx-history-months` | （新規） | **`12`** | 日銀初回ブートストラップ取得期間（月数） |

### 1.2 SQLite 永続化・データ保全（`MarketDb` / `MarketStore`）

- 保存先: `plugins/FuguMarket/market.db`（`PRAGMA journal_mode=WAL`, `synchronous=FULL`, `foreign_keys=ON`, `busy_timeout=5000`, `user_version=1`）。
- 起動時 `PRAGMA integrity_check` を必須化し、破損・空・未初期化 DB は空初期化せず安全にプラグイン停止する。
- 起動時 `VACUUM INTO backups/market-<epochMs>.db` でスナップショットを作成し、最新 10 世代を保持・ローテーションする。
- 旧 `market.book` 存在時は単一トランザクションで `market.db` へ自動移行し、`market.book.migrated-<epochMs>` へ退避する。
- テーブル構成（Schema V1）:
  - 状態正本: `meta`, `instruments`（`last_real_obs_date` 追加）, `positions`（`first_bought_at_ms` 追加）, `orders`（`attempts`, `created_at_ms` 永続化）, `profit`, `cooldowns`, `players`, `fx_pending`
  - 時系列・履歴: `candles`（`10m` 7日 / `1h` 30日 / `1d` 365日保持）, `trades`（`order_id UNIQUE` 冪等追記）, `fx_observations`（`(instrument, observation_date)` 冪等追記）

### 1.3 実為替マルチ日足履歴＋`EURUSD` 追加＋締切約定（`1A`）

- 銘柄追加: `EURUSD`（ユーロドル、`Kind.FX_ECB`）。`MarketCatalog.ALL` 末尾（index 10）かつ `LIST_SLOTS[10] = 15` へ配置し、既存 10 銘柄の GUI スロット（特に `FUGU = 12`）を維持。
- レート検証境界: JPY 系（`USDJPY`/`EURJPY`）は `1.0000〜10000.0000` 維持、`EURUSD` は `0.5000〜5.0000`（パリティ割れでも正常受理）。
- 履歴取得:
  - 日銀（`USDJPY`）: `BojFx.parseSeries` で応答内の全営業日観測を昇順パース。DB 観測件数が 30 未満の初回は過去 12 ヶ月、以降は直近 1 ヶ月を取得。
  - ECB（`EURJPY`/`EURUSD`）: `eurofxref-hist-90d.xml`（単一 HTTP 通信）から `EcbFx.parseHistoryXml` で `JPY`・`USD` の直近 90 日分を同時抽出（フォールバック: `eurofxref-daily.xml` → Frankfurter `from=EUR&to=JPY,USD&providers=ecb`）。
  - 既存アンカー（`anchorRateScaled > 0`）は絶対に書き換えず建玉損益を保全。新規銘柄（`anchorRateScaled == 0`）のみ最新値でアンカー初期化し、過去日足も `1d` ローソク足・スパークラインへ反映。
- 締切→次回公表約定（先読み抜穴封鎖）:
  - 対象: `!inst.admin && rules.fxSettlementMode() == CUTOFF` の為替銘柄。
  - 検証用の `admin` 価格設定中（`/kabu admin fx ...`）は既存ライブテスト（`market.mjs`, `market-tuning.mjs`）互換のため即時約定を維持。
  - 買い予約: 元本＋手数料を Core `hold` で確保し `fx_pending(OPEN)` として保存。締切前は `/kabu cancel` または GUI から取消・返金可。
  - 売り予約: 持ち分（`unitsScaled` / `costMinor`）を単一 SQLite トランザクションで `positions` から `fx_pending(OPEN)` へ退避し二重売却を防止。締切前取消時は原子的に持ち分へ復元。
  - 自動約定: 新規公表の `observationDate > createdObservationDate` かつ `quotedAtMs >= cutoffAtMs`（およびテスト用 `/kabu admin fx-publish`）を満たす `OPEN` 予約を、単一 SQLite トランザクションで既存 Core 台帳パイプライン（`BUY_HELD` / `SELL_RESERVED`）へ昇格し安全に決済する。売却約定時に上限超過等となった場合は持ち分を損失なく復元して通知。
  - 買い上限チェック（`capInstrument` / `capPlayer` / `capServer`）は保有建玉＋進行中買い注文＋有効な為替買い予約を合算して判定する。

### 1.4 並列耐性・スタック注文隔離

- `MarketBook` / `MarketBroker` のグローバル単一ロック（`inFlight() != null` / `boolean chain`）を **プレイヤー単位**（`inFlightForPlayer(player)` / `Set<UUID> activeOrders`）へ変更し、他プレイヤーの遅延・障害で市場全体が止まらないようにする。
- `SWEEP` 同時競合を防ぐ排他チェック（`hasActiveSweep()`）を導入。
- 再試行バックオフ（初回 `resumeIfIdle` は即時再試行、以降 `10s → 20s → 40s → 80s → 160s → 300s`、20 回到達で `SEVERE` 警告＋10 分間隔化）を実装し、異常注文の無限スパムを防止。

### 1.5 GUI・コマンド・文言拡張

- ポートフォリオ（`/kabu portfolio`・GUI スロット `48`）: 保有評価額・含み損益（`±X.XX`）・合計損益を表示。
- 為替予約管理（`/kabu pending`・`/kabu cancel <銘柄|ID>`・GUI スロット `49`）: 予約一覧と締切前クリック取消。
- 取引履歴（`/kabu history [銘柄]`・GUI スロット `50`）: SQLite `trades` の直近約定と実為替公表履歴を表示。
- テスト支援（`allow-admin-price: true` 限定）: `/kabu admin fx-publish <USDJPY|EURJPY|EURUSD> <rate> [yyyy-MM-dd]` で実公表イベントと為替締切自動約定を外部通信なしで再現検証可能にする。
- 文言は [docs/design/MARKET-COPY.md](../design/MARKET-COPY.md) へ追記し、既存文言・出所表記・別行ルールを維持する。

---

## 2. 品質ゲート・完了基準

1. `fugu-market` 単体テスト全実行 PASS（既存 66 件＋新規 SQLite / 実為替履歴 / `EURUSD` / 締切約定 / 並列＆バックオフ / コマンドテスト）。
2. 独立パトロール（読み取り専用監査）にて **P0: 0 / P1: 0 PASS**。
3. 検証スロット（`slot-2` または `slot-3`、`fugu-coord.ps1` 予約経由）へ `FuguMarket.jar` をステージ配備し、以下すべて PASS:
   - 新規シナリオ `b154-market-hardening` **2 回連続 PASS**（SQLite 永続化・再起動復元・`EURUSD`・為替締切予約→締切前取消→新規公表自動約定・`trades`/`candles`/`fx_observations` 検証・4B 上限検証）
   - 既存回帰 `market` / `market-tuning` / `market-sales-signal` 全 PASS
4. 検証報告書 `docs/audits/2026-12-06-B-154-verification.md` を作成し、本計画書を `CLOSED` 化、`merge` リース経由で `main` へ統合後 `STATUS.md` / `NEXT-CONTEXT.md` を更新する。
