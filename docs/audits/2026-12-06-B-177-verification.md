# B-177 検証レポート（オークションハウス＆ガチャ豪華刷新 Companion 専用 UI）

- **検証日**: 2026-12-06
- **バッチ**: `B-177` (`feat/b177-auction-gacha-companion-ui`)
- **総合判定**: **PASS（CLOSED）**

## 1. Gradle 単体テスト・成果物検証（`--rerun-tasks --no-daemon` / JDK 25）

| モジュール | スイート | テスト数 | 失敗 | 判定 |
|---|---:|---:|---:|---|
| `fugu-companion-client` | 48 | 224 | 0 | PASS |
| `fugu-companion-fabric` | 29 | 125 | 0 | PASS |
| **合計** | **77** | **349** | **0** | **PASS** |

- **本番 MOD JAR 隔離検査**: `FuguCompanion-0.1.6-S9.jar` にて **`BOT_HITS=0` / `JIJ_BOT_HITS=0`** を確認（`clientBot` コードの本番 JAR 混入ゼロ）。

### 主な単体テスト対象
- `AuctionProtocolAndStateTest`: `fugu:auction_s2c`（`FAH1` v1）/ `fugu:auction_c2s`（`FAA1` v1）バイト往復、UTF-8 境界・負長・不正マジック拒否、カテゴリ/ソート/検索、2 クリック即決確認、出品フォームバリデーション、ページ遷移状態リセット。
- `GachaProtocolAndJuiceTest`: `fugu:gacha_s2c`（`FGC1` v1）/ `fugu:gacha_c2s`（`FGK1` v1）バイト往復、16 コマ減速回転リール物理、昇格フェイクアウト演出、最大 180 粒子バースト・`F9` `reduceMotion` 準拠（粒子・シェイク無効化）。

## 2. 独立コードパトロール結果

- **R1**: `P0=0 / P1=3 / P2=5` → 全 8 件修正＋回帰テスト追加。
- **R2**: **PASS**（`P0=0 / P1=0 / P2=3`）→ 残存 P2 3 件も追加解消済み（12 枠目コントラスト・日次上限到達時 `上限到達` 表示・サブページ切替時の `jumpToLastSubPageOnLoad` リセット）。

## 3. 実クライアント OpenGL 2 回連続検証（`slot-3` / `real-client-test.ps1 -Scenario auction-gacha-ui`）

- **Run 1**: `20261206-155647-custom-p28232-auction-gacha-ui` — **PASS**（`exit=0`, `timedOut=False`, `reportPass=True`, `screenshots=8`, `fuguErrors=0`, `properties/ops sha256 match=True`）
- **Run 2**: `20261206-155744-custom-p37328-auction-gacha-ui` — **PASS**（`exit=0`, `timedOut=False`, `reportPass=True`, `screenshots=8`, `fuguErrors=0`, `properties/ops sha256 match=True`）
- 実 Paper サーバー上のライブ `FAH1`/`FAA1` v1（4 件出品・手持ち出品フォーム・マイ出品・取引履歴）およびライブ `FGC1`/`FGK1` v1（11 レアリティ棚・天井メーター・実 10 連一括開封・ミシック昇格演出・無料+1 ボーナスギャラリー）の全 8 カットを OpenGL 実描画で取得。

## 4. 独立マルチモーダル Visual QA 結果

- 詳細: [2026-12-06-B-177-visual-qa.md](2026-12-06-B-177-visual-qa.md)
- **R3 最終判定**: **PASS**（`P0=0 / P1=0`・全 8 枚 OK・豆腐文字 0・パーティクル被り 0・非ネオン石造り＋トウヒ木準拠）。

## 5. 安全制約確認

- 本番サーバー（`26.2 - コピー`）・`pins.json`・本番 DB・秘密情報への接触なし。
- `companion-required: false` 維持（バニラ・`/auction classic`・`/gacha classic` 共存）。
