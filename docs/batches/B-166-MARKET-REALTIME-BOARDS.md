# B-166: FuguMarket リアルタイム株価ボード（壁掛け高解像度マップパネル `1×1` / `2×2` / `4×4` / `6×2` / `2×6`）

- 状態: CLOSED (PASS)
- ブランチ: `feat/b166-market-realtime-boards`
- 前提バッチ: `B-154`（SQLite・OHLC・実為替履歴）, `B-155`（全8社連動・配当・指値・NEWS板）, `B-157`（Companion 証券端末 UI）
- 対象モジュール: `fugu-market`, `docs`（他稼働レーン `B-158`〜`B-165` と Java モジュール重複ゼロ）
- 承認設計: **`1A / 2A（横長 6×2＋縦長 2×6 両対応）/ 3A`**

## 1. 目的

街の広場・商店街・プレイヤー拠点の壁面に、リアルタイム更新される株価・為替ボードを設置できるようにする。サーバー側 `GlowItemFrame` + 高解像度 `MapRenderer`（1マス 128×128 px）で完結させることで、**バニラ・Companion 両クライアントで同一表示（`companion-required: false`）**かつ、本物の OHLC ローソク足・折れ線チャート・石造り非ネオンデザインを実現する。

## 2. ボードサイズとレイアウト仕様

全 5 サイズ（`MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠の石枠＋木目ヘッダー＋ダークスレートチャート枠＋羊皮紙NEWS帯、非ネオン）：

| サイズ指定 | マス数（幅×高さ） | 解像度 (px) | 既定購入価格 (SINK) | 表示レイアウト |
| --- | --- | --- | ---: | --- |
| `1x1` | `1×1` | `128×128` | `¥1,000` | 単銘柄コンパクトティッカー（銘柄名・現在値・騰落率・スパークライン・FX公表値/出所） |
| `2x2` | `2×2` | `256×256` | `¥3,000` | 単銘柄 OHLC ローソク足/折れ線チャート＋相場局面＋下段羊皮紙ティッカー＆最新NEWS |
| `4x4` | `4×4` | `512×512` | `¥10,000` | 大型ウォール証券ボード（左: 全11銘柄ライブ相場表 / 右: 本格チャート＋FX 3行枠 / 下: 最新NEWS 3件） |
| `6x2` | `6×2` | `768×256` | `¥8,000` | 横長取引所ボード（左: 本格チャート＋FX枠 / 右: 全11銘柄 2列相場表 / ヘッダー最新NEWS帯） |
| `2x6` | `2×6` | `256×768` | `¥8,000` | 縦長タワーボード（上: 本格チャート / 中: 全11銘柄縦積み一覧 / 下: 最新NEWS 3件） |

## 3. 永続化・設置・操作・保護仕様

- **SQLite Schema `v2 → v3`**: `market_boards` テーブルを追加（`id`, `owner`, `world`, `origin_x/y/z`, `facing`, `size`, `instrument`, `timeframe`, `chart_style`, `auto_cycle`, `map_ids`, `created_at_ms`, `updated_at_ms`）。無損失自動移行＋事前 `integrity_check` を実施。
- **入手・設置（`3A`）**:
  - 一般プレイヤー（`fugu.market.use`）: `/kabu board buy <1x1|2x2|4x4|6x2|2x6> [銘柄]`（100% SINK 課金・インベントリ事前確認・1人あたり設置上限既定 6 台）、`/kabu board list|set|remove`。
  - OP 管理者（`fugu.market.admin`）: `/kabu admin board give <サイズ> [銘柄]`、`list`、`remove`、`refresh`（設置上限バイパス）。
  - 設置判定: 水平 4 方位（`NORTH`/`SOUTH`/`EAST`/`WEST`）の平坦な固体壁＋前面空きスペースを全タイル検証（`fugu_raid*` ワールドは設置禁止）。失敗時はアイテム未消費で理由を案内。
- **インタラクション**:
  - 通常右クリック: 誰でもそのボードの表示銘柄で `/kabu`（Companion は `MarketTerminalScreen`、非 Mod はチェスト GUI）を開く。
  - スニーク右クリック（設置者/OP）: 表示銘柄を巡回切替（`FUGU → ... → EURUSD → 自動巡回`）。
  - スニーク左クリック（設置者/OP）: ボードを安全撤去し、設置用ボードアイテムを回収（非所有者は拒否）。
- **保護（Fail-Closed）**:
  - `GlowItemFrame` への通常ダメージ・アイテム回転・爆発・モブ破壊を完全遮断。
  - ボード背面壁ブロックの破壊・爆発・ピストン押出/引込を遮断し、マップ複製や宙吊りを防止。
- **パフォーマンス**:
  - 非同期単一スレッドで Java2D 描画＋事前計算 RGB555 LUT 量子化（`byte[tiles][16384]`）を実施し、メインスレッド TPS を圧迫しない。
  - 半径 64 ブロック以内に視聴者がいるボードのみ更新・`sendMap` 配信。

## 4. 品質ゲートと検証計画

1. `:fugu-market:test :fugu-market:jar --rerun-tasks --no-daemon` 全 PASS（ジオメトリ・RGB555 パレット・全 5 サイズ描画＆実 PNG 出力・SQLite `v2→v3` 移行・購入/上限/保護テスト）
2. 描画済み 5 サイズ PNG（`1x1`/`2x2`/`4x4`/`6x2`/`2x6`）の独立マルチモーダル Visual QA（`gemini-4-neon-medium`）で文字切れ・重なり・FX 出所免責分離・非ネオン品質を直接監査
3. 独立読み取り専用コード Patrol（`agy-claude`）で P0:0 / P1:0 PASS
4. 検証サーバーで実ライブテスト（SQLite `v2→v3` 実移行＋全 5 サイズ設置・右クリック・銘柄切替・保護・撤去回収＋既存回帰）**2 回連続 PASS**（`fuguVia=0`）
5. 実 Minecraft 26.2 クライアントでのワールド壁面手触り・最終目視確認（ユーザー担当。サーバー側 240 色量子化済み全 5 サイズ 8 枚 PNG の独立 Visual QA PASS ＋ Paper 26.2 ライブ配信 45/45 固有マップ PASS 完了）

## 5. 完了証跡（2026-12-06）

- 検証・パトロール記録: [2026-12-06-B-166-verification.md](../audits/2026-12-06-B-166-verification.md)
- 独立マルチモーダル Visual QA 記録: [2026-12-06-B-166-visual-qa.md](../audits/2026-12-06-B-166-visual-qa.md)
- ビルド・単体テスト: `:fugu-market:test :fugu-market:jar --rerun-tasks --no-daemon` **113 / 113 PASS**（`FuguMarket-0.1.0-MARKET.jar` `409,591 B`, SHA-256 `985E88A722319B421483A45E7970B53CF441951BAA69E32D0A44C600A8364BC6`）
- 独立コードパトロール（`agy-claude`）: Round 1 → Round 2 → Round 3 **PASS（P0: 0 / P1: 0）**
- 独立マルチモーダル Visual QA（`gemini-4-neon-medium`）: 全 5 サイズ 8 枚（`1x1` 株/為替含む）**PASS（P0: 0 / P1: 0）**
- 検証サーバーライブテスト（`slot-2` / Paper 26.2-87）: `b166-market-boards` **2 回連続 PASS**（`v2→v3` 実移行・45/45 設置＆固有マップ配信・ピクセル SHA-256 変化・ピストン/TNT 保護・実アンロード再読込 45/45・未読込遠隔撤去 44/44）＋実サーバー再起動復元（`seed→verify`）PASS ＋既存市場回帰 `b155` / `b154` PASS（すべて `fuguVia=0`）
