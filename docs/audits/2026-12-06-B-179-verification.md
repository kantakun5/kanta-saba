# B-179 FuguMarket 完結編 — 総合検証・監査記録

- **実施日**: 2026-12-06
- **対象モジュール**: `fugu-market` 単独（並列稼働中の他レーンと完全非競合）
- **総合判定**: **CLOSED PASS**

---

## 1. 単体テスト＆ビルド検証

- コマンド: `.\gradlew.bat :fugu-market:test :fugu-market:jar --rerun-tasks --no-daemon`（JDK 25）
- 結果: **BUILD SUCCESSFUL — 123 / 123 PASS（0 FAIL / 0 ERR）**
- 成果物: `FuguMarket-0.1.0-MARKET.jar`（`480,883 B`）
- 主な新規カバレッジ:
  - `MarketPerksAndRankingTest`: 架空 8 社優待カタログ・為替除外・筆頭株主決定論・`min(cost, val)` 保守基準額・継続保有時間ガード・`v3 → v4` 無損失移行＆移行前バックアップ（`backups/market-pre-v4-from-v3-*.db` の `user_version=3` 確認）・原子 `INSERT OR IGNORE` 二重受取抑止・リログ＆再起動貫通のレイドバフ剥奪（醸造ポーション／上位効果保護）・`/kabu dividend` `#E-` ラベル整形。
  - `MarketEarningsTest`: 自動スケジュール 2 段階遷移＆8 社ローテーション・全 9 通り（`Outlook × MarketRegime`）理論＆モンテカルロ期待値が往復手数料 `100 bps` 未満（先読み裁定不可＆非インフレ）・`BEAT_BIG` 特別配当支給＆保有時間/上限/冪等性・通常日次配当との非衝突・再起動後スケジュール永続復元。
  - `MarketBoardRendererTest`: `4×4` / `6×2` スポットライト描画検証＆プレビュー PNG 自動出力。

---

## 2. 独立読み取り専用コードパトロール（`agy-claude`）

- **Round 1**: `NEEDS_FIX`（P0:0 / P1:3 / P2:8）
  - P1-1（移行前バックアップ順序）→ `MarketDb` で `migrateToLatest` 実行前に `VACUUM INTO` で `backups/market-pre-v4-from-v<old>-<ts>.db`（ローテーション対象外）を退避。
  - P1-2（決算予告の正期待値裁定）→ `MarketEarnings` のグレード幅・確率を校正し、全 9 通り `Outlook × Regime` で理論最大 EV `+55.7 bps < 往復手数料 100 bps`、NORMAL 平均 `-16.3 bps` へ調整＋単体テスト化。
  - P1-3（レイドへの優待バフ持ち込み）→ `MarketPerkService` で付与追跡＋`fugu_raid*` 入場時に自動剥奪。
  - P2-1〜P2-7（決算 BAND_HALT 通知、`earnings-enabled: false` 時プレビュー非表示、日次配当優先順序、特別配当ロールバック warn ログ、`/kabu dividend` 整形、6×2 第 12 枠為替除外、ランキング 2 秒キャッシュ＆一覧再利用）全修正。
- **Round 2**: `NEEDS_FIX`（P0:0 / P1:1）
  - P1-A（リログ・再起動によるレイドバフ剥奪すり抜け）＋P2-A（醸造ポーション保護）→ `MarketStore.listRecentPerkClaimsForPlayer`（24h）＋`MarketPerkService.hydrateFromStore`＋`onQuit` 非消去（24h 超のみ prune）＋`activeAmbient`＆持続時間判定でリログ／再起動とも完全封鎖。
  - P2-B（テスト終了時決算予告クリーンアップ）・P3（BAND_HALT `dayOpen` 基準統一）も修正。
- **Round 3（最終承認）**: **PASS (`P0:0 / P1:0`)**

---

## 3. 独立マルチモーダル Visual QA（`agy-neon` / `gemini-4-neon-high`）

- 詳細は [2026-12-06-B-179-visual-qa.md](2026-12-06-B-179-visual-qa.md) を参照。
- `preview-4x4-spotlight.png`（`512×512` / 0 neon px）および `preview-6x2-spotlight.png`（`768×256` / 0 neon px）のネイティブ目視＋全ピクセル HSV 検証により **VERDICT: PASS (`P0:0 / P1:0`)**。

---

## 4. 実 Paper 26.2 ライブ検証（`slot-2` / ポート `1124`）

全 4 実行とも `fuguOrViaErrorCount = 0`、`server.properties` / `ops.json` / `config.yml` SHA-256 一致、`viaJarsRemoved = true`。検証後は `slot-2` の既存 `FuguMarket.jar` および `FuguMarket/` ディレクトリを完全復元済み。

| # | シナリオ | 結果 | ステップ | `fuguVia` | 主な確認内容 |
|---|---|---|---:|---:|---|
| 1 | `b179-market-finale`（1 回目） | **PASS** | **5 / 5** | `0` | 実 `v2 → v4` 移行＋`preV4Backups=1`・筆頭株主認定・GUI 45/46/52＆3 画面・Tier 2 筆頭昇格＆実ポーション（`water_breathing` 21600t / `luck`）・二重受取/為替拒否/リセット・`BEAT_BIG` 決算＋特別配当 `+20.00`＋日次配当非衝突・4×4 ボード `16/16` 設置/配信/撤去 `0/0` |
| 2 | `b179-market-finale`（2 回目連続） | **PASS** | **5 / 5** | `0` | 連続再現性確認（5/5 全項目 PASS・クリーン精算） |
| 3 | `b166-market-boards`（回帰） | **PASS** | **6 / 6** | `0` | スキーマ v4 環境での全 5 サイズ（`45/45` 額縁・`45` マップ配信・チャンク再読込重複 0・未読込遠隔撤去残存 0）完全互換 |
| 4 | `b155-market-phase2`（回帰） | **PASS** | **6 / 6** | `0` | NEWS 配信・指値/逆指値・`#E-` 特別配当レコード混在後の日次配当冪等性すべて完全互換 |

---

## 5. 本番保護確認

- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`: 未変更。
- `distribution/client-installer/pins.json`: 未変更。
