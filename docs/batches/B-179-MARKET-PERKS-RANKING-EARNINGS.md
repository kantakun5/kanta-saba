# B-179: FuguMarket 完結編 — 株主優待・筆頭株主ランキング・定期決算発表＆市場イベント

- **作成日**: 2026-12-06
- **ステータス**: **CLOSED PASS（2026-12-06）**
- **対象モジュール**: `fugu-market` 単独（並列稼働中の他 6 レーンと完全非競合）
- **前提バッチ**: `B-154`（Phase 1 SQLite/FX）・`B-155`（Phase 2 テーマ/配当/指値/NEWS）・`B-157`（Phase 3 Companion 端末）・`B-166`（壁掛けリアルタイム株価ボード）

---

## 1. 目的と設計方針

株・為替シリーズの最終仕上げとして、マイクラ SMP ならではの継続プレイ動機とサーバー内の話題を生む 3 要素を `fugu-market` 単独で統合する。

1. **株主優待（Shareholder Perks: `/kabu perk`）**
   - 架空 8 社それぞれの企業テーマに沿った実用バフを 1 日 1 回（東京日次 02:00 JST リセット）任意タイミングで発動。
   - **ゼロ・コインインフレ設計**: アイテム配布を行わず直接バフ＆回復を付与するため、複製・転売ループ・闇市換金の攻撃面がゼロ。
   - 判定基準は `min(元本, 評価額)`＋継続保有時間（既定 12 時間）でフラッシュ買い悪用を封鎖。
   - 2 段階ティア: **一般株主**（3,000 コイン以上・10 分）／**大株主**（15,000 コイン以上）または**筆頭株主**（上位強化バフ 18 分）。
   - `fugu_raid*` ワールド内では発動不可、かつ他ワールドで発動した優待バフも `fugu_raid*` 入場時に自動解除（戦闘バランス保護）。
   - SQLite `market_perk_claims(day_key, player, instrument)` の `INSERT OR IGNORE` で二重受取を原子的に防止。
2. **筆頭株主＆投資家ランキング（`/kabu rank`）**
   - **総資産投資家ランキング**: 全保有銘柄の評価額合計・元本・含み損益・筆頭冠数を決定論的に集計し Top 表示＋自分の順位表示。
   - **各社 筆頭株主（架空 8 社）**: 基準額（一般株主ライン）以上の最大保有者を `👑 筆頭株主` として認定。優待が自動的に Tier 2 へ昇格し、GUI・銘柄アイコン・壁掛けボード（架空銘柄表示時のみ）へ反映。
3. **定期決算発表＆企業イベント（`/kabu earnings`）**
   - 既定 36 tick（約 6 時間）ごとに架空 8 社をローテーションで決算シーズン実施。
   - **2 段階演出**: 決算 3 tick 前に「決算予告（強気／堅調／慎重観測）」を NEWS 板へ公開し、3 tick 後に決算確定（`BEAT_BIG` / `BEAT` / `INLINE` / `MISS`、全観測×全相場局面で理論期待値が往復手数料 100 bps を下回るよう校正済みで先読みアービトラージ不可）。
   - 株価変動は既存の `daily-move-bps`・`floor-index`・値幅停止を厳守。好決算（`BEAT_BIG` / `BEAT`）時は既存 `DividendPayout` 安全パイプライン（`escrow` 余剰優先・`cap-issue-coins`・保有時間ガード・1 人特別配当上限 300 コイン・`#E-` 冪等キー分離）で特別配当を自動支給。
   - 決算履歴を SQLite `market_earnings_history` に永続保存。

---

## 2. SQLite スキーマ移行（`user_version=3 → 4`）

- 起動時に `PRAGMA integrity_check` 確認＋**移行実行前**に `backups/market-pre-v4-from-v<old>-<ts>.db` を `VACUUM INTO` で自動退避（ローテーション対象外）の上、`BEGIN IMMEDIATE` 単一トランザクションで `v3 → v4` へ無損失移行。
- 追加テーブル:
  - `market_perk_claims(day_key, player, instrument, tier, claimed_at_ms)`
  - `market_earnings_history(id, cycle_id, instrument, outlook, grade, delta_bps, special_dividend_bps, special_dividend_players, special_dividend_minor, headline, detail, announced_at_ms)`
- 進行中の決算スケジュール状態は `meta` テーブルへ原子的保存。
- **ロールバック注意**: 旧 JAR（`B-166` 以前）へ戻す場合は `FuguMarket.jar` に加え移行前バックアップ `backups/market-pre-v4-from-v3-<ts>.db` も復元すること。

---

## 3. コマンド・GUI・ボード統合

- 新サブコマンド:
  - `/kabu perk [list | claim <銘柄> | <銘柄>]`
  - `/kabu rank [list]`
  - `/kabu earnings [list]`
  - 検証サーバー用管理コマンド（`allow-admin-price: true` 時のみ有効）:
    - `/kabu admin earnings preview <銘柄>`
    - `/kabu admin earnings announce <銘柄> [beat_big|beat|inline|miss]`
    - `/kabu admin perk reset <player>`
- バニラ GUI（`/kabu` 既存スロット完全維持＋下段空きスロット `45` 優待 / `46` ランキング / `52` 決算を追加）:
  - `View.PERKS`（36 枠・8 社 1 クリック受取）
  - `View.RANKING`（54 枠・投資家 Top7＋8 社筆頭株主）
  - `View.EARNINGS`（36 枠・予告バナー＋直近決算実績）
- 壁掛けボード（`MarketBoardRenderer`）:
  - 架空銘柄表示時のみ `4×4` に筆頭株主／決算予告のスポットライト帯、`6×2` 第 12 枠へ決算・筆頭株主情報を反映（為替 3 銘柄表示時は為替 4 要件を一切侵害しない）。
  - `MarketBoardManager.loadCandles` の単一キャンドル時 `inst.history` フォールバックを `MarketCompanionBridge` と統一（`raw.size() >= 2`）。

---

## 4. 受入条件

1. `./gradlew :fugu-market:test :fugu-market:jar --rerun-tasks --no-daemon` 全 PASS。
2. `v3 → v4` 無損失移行・優待二重受取防止・筆頭株主決定論・決算特別配当上限/冪等性の単体テスト完備。
3. 独立読み取り専用コードパトロール（`agy-claude`）で P0/P1 ゼロ PASS。
4. 独立マルチモーダル Visual QA（`gemini-4-neon-medium`）でボード更新プレビュー全枚 PASS。
5. 検証スロット実 Paper ライブテスト（`b179-market-finale` 2 連続＋既存回帰 `b166-market-boards` / `b155-market-phase2`）全 PASS（`fuguOrViaErrorCount=0`）。
6. 本番 `C:\Users\12100f\Desktop\26.2 - コピー` および `pins.json` 未変更維持。
