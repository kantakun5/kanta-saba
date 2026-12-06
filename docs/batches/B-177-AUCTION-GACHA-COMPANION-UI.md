# B-177 オークションハウス＆ガチャ豪華刷新 Companion 専用 UI（FuguAuctionScreen / FuguGachaScreen）

- **作成日**: 2026-12-06
- **状態**: **CLOSED (PASS)**
- **対象モジュール**: `fugu-companion-client`, `fugu-companion-fabric`
- **ブランチ / 隔離 worktree**: `feat/b177-auction-gacha-companion-ui` (`C:\fugu-wt\wt-b177-auction-gacha-ui`)
- **関連バッチ**: `B-174`（常設オークションハウス `FAH1`/`FAA1` v1）, `B-175`（ガチャ豪華刷新コア `FGC1`/`FGK1` v1）, `B-147`（`MINECRAFT-UI-DESIGN-SYSTEM.md` v2）

## 1. スコープ

1. **B-4c: `FuguAuctionScreen`（常設オークションハウス専用石造り Companion UI）**:
   - `dev.fugu.companion.client.auction.*`: `AuctionSnapshot`, `AuctionAction`, `AuctionProtocolCodec`（`fugu:auction_s2c` `FAH1` v1 / `fugu:auction_c2s` `FAA1` v1 バイト完全一致）, `AuctionClientState`。
   - `dev.fugu.companion.fabric.client.auction.*`: `AuctionNetworking`, `FuguAuctionScreen`（`MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠 `442×256` 浮遊 2 コンテナ石造り UI・上付けクリエイティブタブ〔出品一覧/自分の出品/取引履歴〕・カテゴリ/ソート/検索バー・4×3 高密度スロット棚＋短縮値札＋純正紫枠ツールチップ・右詳細インスペクタ〔エンチャ/クラフト付加効果/呪い警告/入札額入力/2クリック即決確認/手持ち出品フォーム/未受取回収〕）。
2. **B-5b: `FuguGachaScreen`（ガチャ豪華刷新専用 Companion UI）**:
   - `dev.fugu.companion.client.gacha.*`: `GachaSnapshot`, `GachaAction`, `GachaProtocolCodec`（`fugu:gacha_s2c` `FGC1` v1 / `fugu:gacha_c2s` `FGK1` v1 バイト完全一致）, `GachaClientState`, `GachaJuiceEngine`（16 コマ減速回転リール物理・昇格フェイクアウト演出・最大 180 粒子バースト・減衰シェイク・`F9` `reduceMotion` 準拠）。
   - `dev.fugu.companion.fabric.client.gacha.*`: `GachaNetworking`, `FuguGachaScreen`（石造り＋トウヒ木＋凹みステージ井戸による豪華ガチャ神殿 UI・左 11 レアリティチケット棚＋90 連天井メーター＋日次購入/未受取/再開・右回転リール＆昇格演出ステージ＆5×2 10 連ギャラリー＋1回/10連/再抽選/演出スキップ）。
3. **実機検証隔離 (`src/clientBot`)**:
   - `AuctionGachaUiBotScenario` で実クライアント OpenGL 撮影＆2 連続 PASS 検証（本番 JAR `BOT_HITS=0` / `JIJ_BOT_HITS=0` 厳守）。

## 2. 検証結果・クローズ記録（2026-12-06）

- **Gradle 単体テスト (`--rerun-tasks --no-daemon`, JDK 25)**: `fugu-companion-client` 48 スイート 224 件 ＋ `fugu-companion-fabric` 29 スイート 125 件＝**77 スイート 349/349 PASS**、本番 `FuguCompanion-0.1.6-S9.jar` で **`BOT_HITS=0` / `JIJ_BOT_HITS=0`**。
- **独立コードパトロール**: R2 **PASS**（`P0=0 / P1=0`、残存 P2 3 件も追加修正済み）。
- **実クライアント OpenGL 2 回連続検証 (`slot-3`, `auction-gacha-ui`)**: 2 連続 **PASS**（`screenshots=8`・`fuguErrors=0`）。
- **独立マルチモーダル Visual QA (`opencode/claude-sonnet-5-5`)**: R3 **PASS**（`P0=0 / P1=0`・全 8 枚 OK）。
- **資料**: [検証レポート](../audits/2026-12-06-B-177-verification.md) / [Visual QA](../audits/2026-12-06-B-177-visual-qa.md) / [証跡ショット](../audits/2026-12-06-B-177-evidence-shots/)

