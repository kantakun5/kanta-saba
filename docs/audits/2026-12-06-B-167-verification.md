# B-167 Fugu Casino Reborn Phase 1（サーバーコア刷新）検証レポート

- **検証日**: 2026-12-06
- **判定**: **PASS**
- **対象モジュール**: `fugu-gacha`, `fugu-command-hub`
- **ブランチ**: `feat/b167-casino-reborn-core`

## 1. 単体テスト＆クリーンビルド
- コマンド: `.\gradlew.bat :fugu-gacha:test :fugu-gacha:jar :fugu-command-hub:test :fugu-command-hub:jar --rerun-tasks --no-daemon`（JDK 25）
- 結果: **BUILD SUCCESSFUL**（`CasinoRebornCoreTest`・既存 `fugu-gacha` / `fugu-command-hub` 全テスト PASS、`HubCatalogTest` 44 エントリ検証 PASS）。
- テスト網羅: `CrashMath` 97% RTP・曲線・上限、`RouletteMath` 37 ポケット 97.3% RTP・全ベット種別、`CasinoStatsStore` SQLite WAL 永続化・無インフレ JACKPOT 積立/放出/ロールバック、`CasinoWireCodec` `FCG1`/`FCK1` 往復および飛行中クラッシュ点・BJ 伏せ札非漏洩アンチチート。

## 2. 独立パトロールレビュー
- Round 1 で 4 件の BLOCKER（BJ サレンダー時保険ホールド回収、Crash/Roulette 孤立ホールド回収レース、JACKPOT 積立の精算確定後記録＆BJ ロールバック範囲、Coinflip ソロの quit/shutdown 管理）および 5 件の WARN を検出・全件修正。
- Round 2 再監査: **PASS（BLOCKER 0 / WARN 0）**。

## 3. 実サーバーライブ検証（`slot-2` / Paper 1.21.11 + ViaVersion）
- シナリオ 1: `b167-casino-reborn-core`
  - 結果: **PASS（6/6 ステップ、`fuguOrViaErrorCount=0`、`NODE exit=0`）**
  - 検証内容: `fugubot1` 参加＆資金付与 → `/menu` slot 52「カジノラウンジ」クリックで `/casino` 54 スロット VIP ハブ起動＆アイテム窃盗 0 → Crash 実プレイ（`1.08x` 利確・払戻 `108.00`） → Neon Roulette 実回転（黒 15 確定） → VIP Blackjack 100 コインディール＋サレンダー＆Solo Coinflip（表 WIN `+196.00`） → `/casino stats` SQLite 永続確認（`プレイ数: 4  勝: 2  敗: 2  連勝: 1`）。
- シナリオ 2: `casino-limits`（既存回帰）
  - 結果: **PASS（8/8 ステップ、`fuguOrViaErrorCount=0`、`NODE exit=0`）**
  - 検証内容: 理論 RTP 98.00% 表記、最低賭け金 100、1 回上限 10,000、日次枠制限、リンゴ×3 賭け金込み 2 倍払戻すべて回帰なし。
- 復元検証: `server.properties` / `ops.json` SHA-256 バイト完全一致（`match=True`）、`ViaVersion`/`ViaBackwards` 撤去完了（`viaJarsRemoved=true`）。

## 4. 非接触制約確認
- 本番サーバー `26.2 - コピー`、Web サイト（`Platform` / `knt5.com`）、`pins.json`、秘密ファイルへの接触なし。
