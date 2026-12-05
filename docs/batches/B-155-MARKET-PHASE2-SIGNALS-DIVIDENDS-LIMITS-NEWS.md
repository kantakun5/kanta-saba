# B-155 — 株式・為替市場 Phase 2（全 8 社テーマ連動＆セクター相関・日次配当・指値/逆指値・市場 NEWS 板＆個人通知トグル）

- **状態**: **CLOSED（2026-12-06 PASS）** — 検証報告: [docs/audits/2026-12-06-B-155-verification.md](../audits/2026-12-06-B-155-verification.md)
- **作業ブランチ / worktree**: `feat/b155-market-phase2`（レーン `ses_db9e0b0bfffecaE3Fz4oMCEeaK`）
- **対象モジュール**: `fugu-market`（および `distribution/live-test/scenarios/`・`docs/`）
- **前提**: `B-154`（Phase 1: SQLite・実為替履歴＆締切約定・`EURUSD`・並列耐性・`4B` 数値改定）`main` 統合 CLOSED PASS（`e77a5a1`）。
- **次段**: Phase 3（**`B-157`**: Companion 本格証券端末 UI・画面右上トースト通知・`/menu` NEWS 板ボタン。※ `B-156` はエンチャント Wave 3A が使用済み）。

---

## 1. ゴール / 非ゴール

### ゴール
1. **SQLite Schema V2 自動移行（`v1 → v2` 無損失オンライン移行）**:
   - 既存 `market.db`（`user_version=1`）を単一 `BEGIN IMMEDIATE` トランザクション内で `v2` へ拡張し、起動時バックアップ（`VACUUM INTO`）と `integrity_check` を維持。
   - 追加テーブル: `limit_orders`, `dividend_payouts`, `market_news`, `player_prefs`。
2. **全 8 社テーマ連動＋4 セクター相関＋市場レジーム（`2A`）**:
   - 既存 5 社（`FUGU`/`MOCHI`/`YAMA`/`NEON`/`TSUKI`）に加え、残り 3 社（`SAKURA`/`KAZE`/`HOSHI`）へアイテム売却テーマとワールド活動シグナルを追加。
   - 4 セクター（2 社ずつ）: `FOOD`（`FUGU`/`MOCHI`）、`INDUSTRY`（`YAMA`/`NEON`）、`TRANSIT`（`SAKURA`/`KAZE`）、`ARCANE`（`TSUKI`/`HOSHI`）。
   - 市場レジーム（`BULL` 好況 / `NORMAL` 平常 / `BEAR` 調整）を `meta` に永続化し、定期遷移時に NEWS を自動発行。
   - **決定論テスト互換ロック**: `noise-bps == 0` の検証環境（例: `market-sales-signal`）ではレジームドリフトおよびセクターランダム衝撃を `0` とし、`YAMA`（`INDUSTRY`）の売却連動が他セクター（`SAKURA`: `TRANSIT`）へ波及しないことを保証。
3. **日次配当（02:00 JST ロールオーバー＋保有時間ガード）**:
   - 対象: 架空 8 社（`Kind.FICTION`）のみ（実為替は配当なし）。
   - 加重平均取得時刻（`first_bought_at_ms` を買い増し時にコスト加重平均で更新）により、「01:59 JST 直前買い増し→02:01 売却」の配当抜穴を数学的に封鎖。
   - 既定: 利回り `25 bp/日`（0.25%・レジーム倍率 `BULL 1.2x` / `NORMAL 1.0x` / `BEAR 0.75x`）、最低保有時間 `12 時間`、個人日次上限 `500 コイン`、算定基準は保守的な `min(取得元本, 時価評価額)`。
   - 原資は市場預かり余剰（`max(0, escrow - openCost)`）を優先充当し、不足分のみ `cap-issue-coins` 枠内で Core `SOURCE` 発行。`dividend_payouts(day_key, player)` 一意キー＋冪等キー `mkt-div-<dayKey>-<player>`＋`COMMIT_UNKNOWN` 再試行で二重配当を完全防止。
4. **指値・逆指値注文（`LIMIT_BUY` / `LIMIT_SELL` / `STOP_SELL`、`3A`）**:
   - 対象: 架空 8 社（為替は Phase 1 の締切予約を使用）。
   - `LIMIT_BUY`（株価 `<= 目標株価` で買付）: 注文時に元本＋手数料を Core `hold`（`mkt-lim-<id>-hold`）で確保し、各買い上限（銘柄/個人/全体）へ合算。約定時は単一 SQLite TX で `BUY_HELD` へ昇格。
   - `LIMIT_SELL`（株価 `>= 目標株価` で利確売り）・`STOP_SELL`（株価 `<= 目標株価` で損切り売り）: 注文時に持ち分を `positions` から `limit_orders` へ原子的退避（二重売り防止・`openCost()` へ含めエスクロー保全）。約定時は単一 SQLite TX で `SELL_RESERVED` へ昇格し既存台帳パイプラインで精算（利益上限等で決済不可時は持ち分を無損失復元）。
   - 締切前/約定前取消（`/kabu limit cancel <ID>`・GUI クリック）および有効期限切れ（既定 168 時間＝7 日）自動解放＋返金/持ち分復元。
   - 1 プレイヤー最大 10 件（`limit-max-per-player: 10`）、既定で既に条件達成済みの目標株価は拒否（通常売買へ誘導）。
5. **市場 NEWS 板＆個人通知 ON/OFF トグル（既定 OFF）**:
   - 自動ニュース生成: 架空株の急騰/急落（単ティック `±250 bp` 以上）・値幅制限停止（ストップ高/安）・市場レジーム転換・実為替公表/急変停止・日次配当実施・管理者速報（`/kabu admin news`）。
   - SQLite `market_news` に最新 200 件・30 日間保存し、誰でも `/kabu news` コマンドまたは GUI（`/kabu` スロット `47`）から過去ニュース一覧を閲覧可能。
   - 個人通知設定（`player_prefs.news_notify`、**既定 `0` = OFF**）を `/kabu news notify [on|off]` または GUI スロット `51` / NEWS 板内ボタンで切替可能。
   - 通知 ON のオンラインプレイヤーへは非 Mod 環境向け ActionBar＋1 行チャット速報を配信し、Phase 3 Companion トースト通知用の購読リスナー窓口（`MarketNewsListener`）を `FuguMarketPlugin` に用意する。

### 非ゴール（Phase 3 `B-156` 送り）
- `fugu-companion-client` / `fugu-companion-fabric` / `fugu-command-hub` の変更（画面右上トースト描画・証券端末チャート画面・`/menu` NEWS ボタン）。

---

## 2. ロックした判断・互換制約

- 既存 GUI スロット完全維持: `LIST_SLOTS`（`FUGU = 12`, `EURUSD = 15`）、下段 `48`（ポートフォリオ）・`49`（予約/指値一覧）・`50`（取引履歴）をそのまま維持し、`47`（NEWS 板）・`51`（NEWS 通知 ON/OFF）を追加する。
- 既存コマンド互換: `/kabu buy|sell|portfolio|pending|cancel|history|help|fx-resume|admin ...` の挙動を壊さない。
- 既存ライブテスト互換: `market` / `market-tuning` / `market-sales-signal` / `b154-market-hardening` が全件無修正で PASS すること。
- 管理者検証用コマンド（`allow-admin-price: true` 限定）:
  - `/kabu admin dividend [yyyy-MM-dd]` — 日次配当を手動実行（任意で対象日指定・既存日重複抑止も検証可能）。
  - `/kabu admin price <銘柄> <株価>` — 架空株の価格を直接動かし、指値/逆指値トリガーおよび急変ニュース発火を決定論的に検証可能。
  - `/kabu admin news <見出し> | <本文>` — 市場 NEWS 投稿と個人通知 ON/OFF 配信を検証可能。
- 本番保護: `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・`secrets/` は一切触らない。

---

## 3. 品質ゲート・完了基準

1. `:fugu-market:test --rerun-tasks --no-daemon` 全 PASS（既存 93 件＋Phase 2 新規ユニットテスト: v1→v2 自動移行・全 8 社テーマ/セクター/レジーム・加重平均保有時間ガード＆配当二重払い防止・指値買/指値売/逆指値売の約定/取消/期限切れ/`COMMIT_UNKNOWN` 耐性・NEWS 板保存＆通知既定 OFF トグル）。
2. 独立パトロール（読み取り専用監査）にて **P0: 0 / P1: 0 PASS**。
3. 検証スロット（`slot-2`、`fugu-coord.ps1` 予約経由）へ `FuguMarket.jar` をステージ配備し、以下すべて PASS（`fuguVia=0`）:
   - `b155-market-phase2` **2 回連続 PASS**（実 v1 `market.db` → v2 自動移行・全 8 社テーマ＆セクター・指値買/指値売/逆指値売の予約/取消/自動約定・日次配当＆保有時間ガード＆二重配当拒否・`/kabu news` 過去一覧＆通知既定 OFF→ON 配信確認）
   - 既存回帰 4 本全 PASS（`b154-market-hardening` / `market` / `market-tuning` / `market-sales-signal`）
4. 検証報告書 `docs/audits/2026-12-06-B-155-verification.md` を作成し、本計画書を `CLOSED` 化、`merge` リース経由で `main` 統合後 `STATUS.md` / `NEXT-CONTEXT.md` を更新する。
