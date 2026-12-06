# B-167 Fugu Casino Reborn Phase 1 — サーバーコア刷新・5 大ゲーム・プログレッシブ JACKPOT・双方向 Companion 通信

- **作成日**: 2026-12-06
- **状態**: **CLOSED (PASS)**
- **対象モジュール**: `fugu-gacha`, `fugu-command-hub`
- **ブランチ / 隔離 worktree**: `feat/b167-casino-reborn-core`
- **次フェーズ**: `B-170`（Fugu Casino Reborn Phase 2 — ドーパミン特化ラスベガス/バトロ風ネオンゴールド Companion UI）
- **検証ログ**: `docs/audits/2026-12-06-B-167-verification.md`

---

## 1. 目的と背景

ユーザーの明示指示「カジノ改修は今ある UI 設計から外れてもいいからドーパミンで溺れるように設計し直したい」（Web サイト掲載は保留）に基づき、サーバー側カジノ体験を全面刷新する。

現行の `fugu-gacha` カジノは個別コマンド（`/blackjack`, `/coinflip`, `/slot`）に分断されており、BJ/Coinflip の GUI 賭け金ボタンが `1/5/10` コインと現行経済に合わず、ソロで遊べる瞬発系ゲームや連勝 FEVER・共有プログレッシブ JACKPOT・統合ロビー・Companion 双方向 UI チャンネルも存在しない。

## 2. 実装スコープ

1. **SQLite 永続ストア＆無インフレ・プログレッシブ JACKPOT（`CasinoStatsStore`）**
   - `plugins/FuguGacha/casino.db`（WAL・`synchronous=FULL`・起動 `integrity_check`）。
   - 個人戦績（プレイ数・勝敗・総賭け金・総払戻・最大配当・連勝数・最高連勝・FEVER 回数・JACKPOT 回数）＋サーバー共有プログレッシブ JACKPOT プール（`jackpot_pool_minor`）。
   - **無インフレ保証**: プール原資はハウス負け没収額の 10%（国庫プール積立、上限 500,000 コイン）に厳格限定。新規コイン発行ゼロ。
2. **統一 `/casino` ハブ（`/c`, `/kajino`, `/gamble`）＋ `/menu` 導線**
   - Companion 導入済かつ非 classic 時は双方向 UI（`fugu:casino_s2c` / `fugu:casino_c2s`）を即起動。未導入・Bot・`/casino classic` 時は 54 スロット VIP バニラ GUI を表示。
   - 賭け金プリセット統一: `100 / 500 / 1,000 / 5,000 / 10,000` コイン + `1/2` / `2×` / `MAX`。
   - `/menu`（`fugu-command-hub`）に `/casino`「カジノラウンジ」導線を追加。
3. **5 大ゲームの完備（全ゲーム `CasinoWagerGate` 日次予算＋`CurrencyService` 原子的 hold/capture/release 準拠）**
   - **NEW 🚀 CRASH（チキンレース）** (`CrashMath`, `CrashService`, `CrashGui`): サーバー権威 97% RTP（`1.00x〜50.00x`）、2 tick 毎リアルタイム倍率上昇、任意キャッシュアウト＋オートキャッシュアウト（`1.5x/2x/3x/5x/10x`）、直近 12 回履歴、切断/停止時安全精算、飛行中クラッシュ点非漏洩（アンチチート）。
   - **NEW 🎡 NEON ROULETTE（ヨーロピアン 0〜36）** (`RouletteMath`, `RouletteService`, `RouletteGui`): 97.3% RTP、赤/黒・偶/奇・前半/後半（2×）、ダズン（3×）、0・任意数字一点（36×）、減速ホイール演出、直近 12 回出目履歴。
   - **VIP BLACKJACK 改修** (`BlackjackService`, `BlackjackGui`): `100/500/1k/5k/10k` プリセット、**サレンダー（最初の 2 枚で半額返金）**、リベット、手札詳細公開（ディーラー伏せ札は非漏洩）、連勝/BJ 演出＆ミニ JACKPOT 連携。
   - **NEON SLOT 統合** (`SlotService`): 物理筐体互換を 100% 維持しつつ `/casino` GUI / Companion からの直接スピン対応、敗北時 JACKPOT 積立・`TOTEM×3` で JACKPOT 100% 放出 / `GOLD×3` で 25% ミニ JACKPOT 放出。
   - **COINFLIP 改修** (`CoinflipService`, `CoinflipGui`): 既存 PvP（手数料 0%）を 100% 維持しつつ、**ソロ対ハウスモード（表/裏 1.96×・98% RTP）**と `100/500/1k/5k/10k` プリセットを追加。
4. **双方向 Companion 通信プロトコル（`CasinoWireCodec`, `CasinoCompanionBridge`）**
   - `fugu:casino_s2c`（マジック `FCG1` v1） / `fugu:casino_c2s`（マジック `FCK1` v1）— 既存全チャンネル/マジックと非衝突。
   - 単調増加 `eventId`＋`juiceTier`（`NONE|LOSS|CRASH_BUST|WIN|BIG_WIN|MEGA_WIN|JACKPOT`）により、次フェーズ `B-168` のパーティクル・画面シェイク・配当ロールアップ・レインボーフィーバー枠を 1 回ずつ正確に発火可能。

## 3. スコープ外（厳守）

- **Web サイト（`Platform` / `knt5.com`）は一切変更しない**。
- Companion Fabric クライアント UI 本体（`FuguCasinoScreen` / `CasinoJuiceEngine`）は次バッチ `B-170` で実装する（本バッチでは `fugu-companion-*` に非接触、並列稼働中の `ses-b158`/`ses-b164`/`ses-b165` と完全非衝突）。
- 本番サーバー `26.2 - コピー`、`pins.json`、プレイヤー DB、秘密ファイルには非接触。

## 4. 受け入れ条件

1. 全 5 ゲーム（Crash・Roulette・Blackjack・Slot・Coinflip）の数学モデル・RTP・境界値・アンチチート（伏せ札＆飛行中クラッシュ点非漏洩）・SQLite 永続化・無インフレ JACKPOT・ワイヤーコーデック往復の単体テスト＋既存 `fugu-gacha` / `fugu-command-hub` 全単体テストが `--rerun-tasks` で PASS。
2. 独立パトロールレビュー PASS（P0/P1 = 0、スレッド安全・経済 hold/release 漏れゼロ・GUI アイテム窃盗不可・レート制限確認）。
3. 検証スロット（`slot-3` 等）実サーバーでライブ検証シナリオ PASS（`/casino` 起動・全ゲーム稼働・`/menu` 導線・`fuguVia=0`・既存 `casino-limits` 回帰 PASS）。
