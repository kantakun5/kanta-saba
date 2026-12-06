# B-170 Fugu Casino Reborn Phase 2 — ドーパミン特化ラスベガス/バトロ風ネオンゴールド Companion UI

- **作成日**: 2026-12-06
- **状態**: **CLOSED (PASS)**
- **対象モジュール**: `fugu-companion-client`, `fugu-companion-fabric`
- **ブランチ / 隔離 worktree**: `feat/b170-casino-reborn-ui`
- **前提バッチ**: `B-167`（サーバーコア・5 大ゲーム・無インフレ JACKPOT・双方向通信 `FCG1`/`FCK1`）
- **検証ログ**: `docs/audits/2026-12-06-B-170-verification.md` / `docs/audits/2026-12-06-B-170-visual-qa.md`

---

## 1. 目的とデザイン例外の根拠

ユーザーの明示指示「カジノ改修は今ある UI 設計から外れてもいいからドーパミンで溺れるように設計し直したい」（Web サイト掲載保留）に基づき、カジノ専用画面のみ `MINECRAFT-UI-DESIGN-SYSTEM.md` の非ネオン石造り原則から明示的に外れ、**ラスベガス・バトロ・パチンコ系 24K ゴールド×ミッドナイトベルベット×ネオンシアン/マゼンタ/エメラルドの超高ドーパミン VIP ラウンジ UI** を新設する。

- 通常画面（ショップ・証券端末・インベントリ・レイド HUD 等）は引き続き v2 純正石造りデザインを厳守。
- アクセシビリティ配慮として **`F9`（`FovClientSettings.reduceMotion()`）ON 時は画面シェイク・高速点滅・パーティクル・虹色循環を自動停止**し、見やすい静止ゴールド表示へ切り替える。

## 2. 実装スコープ

1. **純 Java クライアント基盤（`fugu-companion-client` / `dev.fugu.companion.client.casino.*`）**
   - `CasinoSnapshot` / `CasinoAction` / `CasinoProtocolCodec`（`fugu:casino_s2c` `FCG1` v1 & `fugu:casino_c2s` `FCK1` v1 — サーバー `CasinoWireCodec` とバイト完全一致）
   - `CasinoClientState`（スナップショット状態・イベント単調 ID トラッキング）
   - `CasinoThemePalette`（ミッドナイトベルベット `#0B0716` / 24K ゴールド `#FFD24A` / ネオンシアン `#00F0FF` / ホットマゼンタ `#FF2E93` / エメラルド `#2BFF88` / レインボー FEVER 波）
   - `CasinoJuiceEngine`（最大 160 個の 2D 重力パーティクル〔金貨・火花・紙吹雪・爆散〕、減衰調和振動画面シェイク、配当ロールアップ数値アニメ、スプリング勝利バナー、`reduceMotion` 準拠）
2. **Fabric クライアント UI＆ネットワーク（`fugu-companion-fabric` / `dev.fugu.companion.fabric.client.casino.*`）**
   - `CasinoNetworking`: `fugu:casino_s2c` / `fugu:casino_c2s` 送受信・自動 `FuguCasinoScreen` 起動/更新/終了。
   - `FuguCasinoScreen`: レスポンシブ VIP キャビネット（マーキー電球ヘッダー・脈動 JACKPOT ティッカー・残高＆日次枠バー・🔥FEVER 連勝バッジ・左ゲームドック・全 5 ゲーム専用カスタム 2D ステージ〔CRASH リアルタイム指数ロケットグラフ／ルーレット 37 ポケット減速テープ＆ベガスフェルト／BJ 実トランプ札＆伏せ札裏面／スロット 3 リール＋GOGO ペカランプ＋リーチ演出／コイントス 3D 回転コイン〕・共通ベットチップデッキ・UI 効果音）。
   - `FuguCompanionClient`: `CasinoNetworking.register()` の 1 行接続＋`DISCONNECT` 時リセット。
3. **実機 OpenGL 自動検証（`src/clientBot` 隔離 — 本番 JAR 混入 0 保証）**
   - `CasinoUiBotScenario`（`casino-reborn` シナリオ）で全 5 ゲーム・ロビー・実ベット・演出状態を撮影し、独立マルチモーダル Visual QA を実施。

## 3. スコープ外（厳守）

- **Web サイト（`Platform` / `knt5.com`）は一切変更しない**。
- ショップ・市場・レイド等の既存非ネオン画面には一切手を触れない。
