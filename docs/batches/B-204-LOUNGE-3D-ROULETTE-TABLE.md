# B-204: Fugu Lounge 3D ヨーロピアン・ルーレットテーブル（フルベット＆無料練習モード対応）

- **Status**: `CLOSED (PASS)`
- **Date**: 2026-12-07
- **Branch**: `feat/b197-lounge-roulette`（`B-197` 競合回避のため最終バッチ番号 `B-204` 採番）
- **Worktree**: `C:\fugu-wt\wt-b197-lounge-roulette`
- **Target Modules**: `fugu-lounge`, `fugu-companion-client`, `fugu-companion-fabric`, `distribution/`
- **Out of Scope**: `fugu-gacha`（既存 `/casino` ルーレットは変更しない）, `fugu-core-paper`, `FuguCompanionClient.java`（既存 `LoungeNetworking.register()` 内で完結させ他レーンとの競合をゼロ化）

---

## 1. 確定要件（ユーザー承認済み）

1. **配置・スコープ**: Fugu Lounge 設置型 3D テーブル新設のみ（`fugu-lounge` + Companion UI + 3D ResourcePack）。既存 `/casino` は触らない。
2. **賭け仕様・上限・練習モード**:
   - **本番コインモード**: ハイローラー仕様（1 スピン合計上限 **50,000 コイン**、ヨーロピアン 0〜36 **97.3% RTP**、日次賭け上限あり：既定 **500,000 コイン/日**、国庫 `00000000-0000-0000-0000-000000000001` バンクロール・ゼロ SOURCE 発行・複数卓グローバル国庫支払能力予約）。
   - **無料練習チップモード切替**: いつでもトグル切替可能。初期 **50,000 練習チップ**配布・ワンクリック残高補充対応・実コインおよび日次上限の消費ゼロ。
   - **チップ単位**: `100 / 500 / 1,000 / 5,000 / 10,000` コイン。
3. **3D 家具価格・個人上限**:
   - **20,000 コイン**（100% SINK、ポーカーテーブルと同格）
   - 個人設置上限 **2 台**（3×2 床設置フットプリント、フェルト色 3 種 `green` / `navy` / `wine`・3 灯シェードランプ ON/OFF 切替・Shift+左クリック回収）。
4. **ヨーロピアン・ルーレット完全ルール＆フル操作（全 157 スポット・最大 6 人相乗り同卓）**:
   - 0〜36 単一ゼロ（00 なし・ラ・パルタージュなし、全 157 スポット理論期待値 `36/37 = 97.2973%` 数学テスト証明済み）。
   - **インサイドベット**: ストレート 37 (`36x`) / スプリット(ハーフ) 60 (`18x`, `0-1/0-2/0-3` 含む) / ストリート＆トリオ 14 (`12x`) / コーナー＆ファーストフォー 23 (`9x`) / シックスライン 11 (`6x`)。
   - **アウトサイドベット**: ダズン 3 (`3x`) / コラム 3 (`3x`) / ロー・ハイ (`1-18`/`19-36`, `2x`) / 赤・黒 (`2x`) / 偶数・奇数 (`2x`)。
   - **操作性**: チップ選択・左クリック配置（境界/交点ホバー時にカバー全数字を金色ハイライト＆ライブ倍率ツールチップ）・右クリック取消・戻す (Undo)・クリア・前回 (Rebet)・2 倍 (2x)・スピン開始（ソロ即時／マルチ相乗りは全員 Ready または 15 秒カウントダウン自動スピン）・直近 20 出目履歴＆ホット/コールド数字表示。
   - **非 Mod / `/lounge classic` 互換**: 54 枠バニラチェスト GUI ＋ `/lounge roulette` コマンド完全対応。

---

## 2. 実装サマリー

- **3D アセット＆パック (`distribution/`)**: `generate_lounge_models.py` 拡張により 10 モデル・5 テクスチャ追加（計 66 モデル・42 テクスチャ・175 エントリ・バックスラッシュ 0・Z-fighting 0・SHA-1 `faeee0975c7a09a07f42ddcb3bfad8cf49811cce`）。
- **純 Java エンジン＆サーバーランタイム (`fugu-lounge`)**: `dev.fugu.lounge.roulette.*`（`RouletteWheel`, `RouletteBetType`, `RouletteBetSpot`, `RouletteTableEngine`, `RouletteTableVisuals`, `RouletteManager`, `RouletteWireCodec`, `RouletteCompanionBridge`）、SQLite v1 冪等移行（`lounge_stats.roulette_*` 4 カラム＋`lounge_roulette_daily_wager`）、`WagerEscrowCoordinator` 耐久リトライ（`TREASURY_PAYOUT`/`ROULETTE_PARTIAL_SETTLE`）、孤立ホールド保護回収、4 方向クロスゲーム排他。
- **Companion クライアント基盤＆60fps UI (`fugu-companion-client` / `fugu-companion-fabric`)**: `FLR1`/`FLC1` v1 専用チャネル（`LoungeNetworking` 内登録で `FuguCompanionClient.java` 変更ゼロ）、全 157 スポット幾何ヒットテスト (`RouletteLayoutMath`)、60fps 回転＆玉落下物理 (`RouletteWheelAnimator`)、`FuguRouletteScreen`（衝突回避チップ描画・パネル内クランプツールチップ・`reduceMotion` 準拠）。

---

## 3. Definition of Done

- [x] 3D リソースパック 66 モデル・42 テクスチャ検証 PASS（175 エントリ・Z-fighting 0・バックスラッシュ 0・SHA-1 `faeee0975c7a09a07f42ddcb3bfad8cf49811cce`）＆ 独立 Art Director Gate #1 R2 PASS（`P0=0 / P1=0`・`bcall_01a24bb1-d7ca-79b2-8071-d54acc551a06`）
- [x] 全 3 モジュール JUnit 5 テスト 100% PASS（`fugu-lounge` 127/127、`fugu-companion-client` 全 157 スポット往復＆全 37 ポケット物理収束、`fugu-companion-fabric` 全テスト PASS）
- [x] 本番 `FuguCompanion-0.1.6-S9.jar` 隔離検査 `BOT_HITS=0 / JIJ_BOT_HITS=0`（`FuguCompanionClient.java` 変更ゼロ）
- [x] 独立コードパトロール PASS（Client R2: `P0=0 / P1=0 / P2=0`、Server R4: `P0=0 / P1=0`）
- [x] 2-Bot 実機ライブテスト（`slot-1`）: `b204-lounge-roulette`（実行時 `b197-lounge-roulette`）2 連続 `9/9 PASS`（`fuguVia=0`・国庫払戻 `+600C` ＆ 収支ゼロ `0C` ＆ 損失 `-1000C` 厳密一致・練習 0C・50,000C 上限・2 人同時スピン）＋ `b191-lounge-cards-poker` 回帰 `9/9 PASS`（`fuguVia=0`）
- [x] 実クライアント OpenGL 撮影（`lounge-roulette-ui` 10/10 ステップ・全 7 枚・`fuguErrors=0`、証跡: `docs/audits/2026-12-07-B-204-evidence-shots/real-client/`）＆ 独立 Art Director Gate #2A/2B R3 **全 7/7 枚 PASS（`P0=0 / P1=0 / P2=0`）**（`bcall_01a24bf2-7894-7878-9ba4-f525ec3a9970` / `bcall_01a24bf3-2cc6-7f05-80fd-ae37b0d393a1`）
- [x] `main` マージ・ローカル mods 配備・KantaLab (`mc-live-hub`) 更新＆pytest 全 PASS＆HTTP 200
