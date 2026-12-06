# B-174 経済つなぎ込み＆P2P 売買刷新（クラフト付加効果買取連携・常設オークションハウス・看板店売上まとめ＆検索GUI）

- **作成日**: 2026-12-06
- **状態**: CLOSED (PASS)
- **対象モジュール**: `fugu-villager-bridge`, `fugu-auction`, `fugu-sign-shop`
- **ブランチ / 隔離 worktree**: `feat/b174-econ-p2p-reborn` (`C:\fugu-work\wt-b174-econ-p2p-reborn`)
- **関連バッチ**: `B-160`（クラフト付加効果 v2）, `B-143`（経済 Wave 3）, `B-158`（2048LV エンチャント Wave 3B）

## 1. スコープ

1. **A-1 (`fugu-villager-bridge`)**: クラフト付加効果 v2（`fugucrafting:affix_rarity` / `affix_body`）の闇市査定加算＆非汚染・転売防止
   - 比率×上限ベース（`COMMON: 0%`, `UNCOMMON: +4% cap 40`, `RARE: +10% cap 150`, `EPIC: +20% cap 500`, `LEGENDARY: +40% cap 1,200`、`min-base-major: 10.0`、`WOODEN_*`/`STONE_*`/`CROSSBOW` 対象外、クラフト原料 `min-basic-oracle-buy-bps: 10600`）で Craft Lv5 期待還元率 `< 0.92×Oracle` および全 Tier0〜4×交渉0〜10% でのクラフト転売ループ完全遮断を数学的に保証。
   - `fugu:trader_bought`・`fugu:gacha_prize`・呪い付き装備は付加効果ボーナス `0`。
   - 付加効果付き売却は `item_trade_log` へ記録せず Oracle 非汚染を維持。
   - 非闇市トレーダー（ポッケ等）では誤売却防止しつつ「付加効果付き装備は闇市ザンで査定売却できます」と案内。
   - `ShopCompanionBridge` の `SellEntry.enchantSummary` へ付加効果要約を表示＆`slotFingerprint` に付加効果を含めて差し替え防御。
2. **B-4a (`fugu-auction`)**: 常設フリマ型オークションハウス（SQLite WAL・複数同時出品・検索/カテゴリ/ソート/即決/入札/履歴・54 枠バニラ GUI・Companion 双方向プロトコル `fugu:auction_s2c` `FAH1` / `fugu:auction_c2s` `FAA1` v1）＋既存ライブチャットオークション（`/auction sell <開始額>`・`/auction join`・`auction.mjs`）100% 下位互換維持。
3. **B-4b (`fugu-sign-shop`)**: 看板店オフライン売上まとめ通知（ログイン時サマリー）・`/fugushop sales` 売上履歴・`/fugushop gui` 54 枠フィルタ＆ソート付きブラウザー GUI（既存 `sign-shop-browse.mjs` 100% 互換維持）。

## 2. 非接触・安全制約

- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、プレイヤー DB、秘密ファイルには非接触。
- 並列稼働中の `fugu-command-hub`, `fugu-crafting`, `fugu-companion-*` には本バッチで接触しない（`fugu-companion-*` 側の `FuguAuctionScreen` は後続バッチ `B-177` で接続）。

## 3. 検証結果サマリー

- **Gradle 単体テスト (`--rerun-tasks --no-daemon`, JDK 25)**: 38 スイート / **211/211 PASS**（`fugu-villager-bridge`: 19/99, `fugu-sign-shop`: 14/66, `fugu-auction`: 5/46）
- **独立コードパトロール**: 全 3 モジュール **PASS (`P0=0 / P1=0`)**
  - `fugu-sign-shop`: R2 PASS (`P0=0 / P1=0 / P2=0`)
  - `fugu-auction`: R3 PASS (`P0=0 / P1=0 / P2=0`)
  - `fugu-villager-bridge`: R4 PASS (`P0=0 / P1=0`)
- **実サーバー検証 (`slot-3`, `live-test.ps1`)**: 全 3 シナリオ **PASS (`fuguVia=0`)**
  - `b174-econ-p2p-reborn`: `pass=true steps=7 fuguVia=0`
  - `auction`（既存ライブオークション互換回帰）: `pass=true steps=8 fuguVia=0`
  - `sign-shop-browse`（既存看板店互換回帰）: `pass=true steps=8 fuguVia=0`
- **詳細レポート**: `docs/audits/2026-12-06-B-174-verification.md`
