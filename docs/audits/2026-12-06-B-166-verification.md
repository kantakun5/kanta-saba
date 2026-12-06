# B-166 検証・独立コードパトロール記録（2026-12-06）

- 実施日: 2026-12-06 (JST)
- バッチ計画: [B-166-MARKET-REALTIME-BOARDS.md](../batches/B-166-MARKET-REALTIME-BOARDS.md)
- ブランチ: `feat/b166-market-realtime-boards`
- 対象モジュール: `fugu-market`, `docs`（他稼働レーンとの Java モジュール競合なし）
- Visual QA 監査: [2026-12-06-B-166-visual-qa.md](2026-12-06-B-166-visual-qa.md)（`gemini-4-neon-medium` 全 8 枚 **PASS** / P0:0 / P1:0）
- 総合判定: **PASS**

---

## 1. ビルド・単体テスト結果

実行コマンド:

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-market:test :fugu-market:jar --rerun-tasks --no-daemon
```

- 結果: **`BUILD SUCCESSFUL`**（`GRADLE_EXIT=0`）
- 単体テスト合計: **113 / 113 PASS（失敗 0 / エラー 0 / スキップ 0）**
  - 新規テスト:
    - `MarketBoardGeometryTest`（4 件）: 5 サイズ表記揺れ（`2x6h` / `2x6w` 含む）、4 方位右手系タイル座標、重なり判定、`fugu_raid*` ワールド遮断、`map_ids` コーデック
    - `MarketBoardRendererTest`（1 件）: 全 5 サイズ×株/為替/スタイル描画・240 色 `MapPalette` 量子化・8 枚プレビュー PNG 出力
    - `MarketStoreBoardMigrationTest`（3 件）: 新規 DB `user_version=3`、`MarketBook` 保存時のボード非消失、SQLite `v2 → v3` 無損失移行、`close()` 後の再オープン拒否
  - 既存市場テスト群（105 件）: 全 PASS
- 最終成果物 JAR:
  - パス: `FuguMarket-0.1.0-MARKET.jar`
  - サイズ: `409,591` bytes
  - SHA-256: `985E88A722319B421483A45E7970B53CF441951BAA69E32D0A44C600A8364BC6`

---

## 2. 独立読み取り専用コードパトロール（`agy-claude`）

| ラウンド | セッション ID | 判定 | 内訳 | 主な指摘と対応 |
| --- | --- | --- | --- | --- |
| Round 1 | `ses_db6dd9cddffeWm1o66dL00Kz3S` | NEEDS_FIX | P0候補:1 / P1:5 / P2:8 | `ChunkLoadEvent`→`EntitiesLoadEvent`＋`WorldLoadEvent`＋未読込遠隔撤去の同期ロード清掃＋孤立額縁ドロップ0防御、`COMMIT_UNKNOWN` べき等リプレイ＆返金検証＋`SEVERE`記録、`MarketStore.closed`＋`awaitTermination(3s)`＋読込キャッシュ、`EntityChangeBlockEvent`/`BlockMultiPlaceEvent`＋重力ブロック除外、`1x1` 為替コンプライアンス4要件＆株「架空」表記、ライブテスト厳格化（SHA-256 ピクセル差分・ピストン/TNT・チャンク再読込・未読込遠隔撤去・再起動復元）、失敗時マップID浪費解消、`2x6h` 修正を実施 |
| Round 2 | `ses_db6ca62acffei5FCFleMpSsL2P` | NEEDS_FIX | P0:0 / P1:1 / P2:5 | P0 0件確認。残 P1（`execute unless loaded` によるチャンク実アンロード確認アサーション）および推奨 P2-1/2/4（`matched != null` 非重複、`storeLoadedSuccessfully` 起動 DB 失敗時ガード、`Material.TNT` 背面壁拒否）を修正 |
| Round 3 | `ses_db6b15780ffeKgxciOgz5aIvtn` | **PASS** | **P0:0 / P1:0** | コード・最終 JAR・`slot-2` ライブテスト証跡 6 本すべて整合確認し合格 |

> 残確認事項（P2-3・仕様判断）: フレンド SMP 前提のため土地保護プラグイン連携は未導入。他人の壁へ設置可とする現仕様を維持するかはユーザー確認事項として最終報告へ明記。

---

## 3. 独立マルチモーダル Visual QA（`gemini-4-neon-medium`）

詳細は [2026-12-06-B-166-visual-qa.md](2026-12-06-B-166-visual-qa.md) を参照。

- 240 色 Minecraft `MapPalette` 量子化後の再構築 PNG **全 8 枚**（`1x1` 株/為替、`2x2` ローソク足/折れ線、`4x4` 株/為替、`6x2` 横長、`2x6` 縦長為替）すべて **PASS（P0: 0 / P1: 0）**。
- 実 Minecraft 26.2 OpenGL クライアント撮影 **全 7 枚**（`docs/audits/2026-12-06-B-166-evidence-shots/real-client/*.png`）も独立マルチモーダル監査（call `bcall_01a2497d-61d4-730b-acea-d33be44c2b33`）で **7 / 7 PASS（P0: 0 / P1: 0）**、ユーザー承認済み・KantaLab ライブ反映済み。
- 全 5 サイズで為替コンプライアンス 4 要件（公表値明示・遊び用価格分離・出所表記・免責全文）および非ネオン石枠＋木目＋羊皮紙造形を確認。

---

## 4. 検証サーバーライブテスト結果（`slot-2` / Paper 26.2-87 / ポート `1124`）

最終成果物 JAR（`409,591 B`, SHA-256 `985E88A7...A8364BC6`）を `slot-2` へ一時配備（事前 DB `PRE_START_DB_USER_VERSION=2` → 自動移行 `user_version=3`、`integrity_check=ok`）し、**全 6 本連続 PASS（すべて `fuguOrViaErrorCount=0`、`properties`/`ops`/`config` バイト一致復元）**。

| # | シナリオ | 証跡 JSON | 判定 | ステップ | `fuguVia` | 主な実測結果 |
| --- | --- | --- | --- | ---: | ---: | --- |
| 1 | `b166-market-boards` (Run 1) | `20261206-115140-custom-p19980-b166-market-boards.json` | **PASS** | 6/6 | 0 | `v2→v3` 実移行・`-1000.00` SINK 購入・全 5 サイズ 45 額縁/45 固有マップ配信・`mapId=90` ピクセル SHA-256 変化 (`430896dfb55cc098→c8ba913d794155ef`)・右クリック GUI・非所有者＋壁/ピストン/TNT 保護 45/45・`execute unless loaded` 確認後の再読込 45/45（重複 0）＆未読込遠隔撤去 44/44（残存 0） |
| 2 | `b166-market-boards` (Run 2) | `20261206-115404-custom-p21592-b166-market-boards.json` | **PASS** | 6/6 | 0 | **2 回連続 PASS**。全 5 サイズ 45/45 設置・`mapId=135` ピクセル変化 (`3f42d924f9eacfc6→ce2cb57560e19be5`)・保護＆チャンク再読込 45/45・未読込遠隔撤去 44/44・全撤去 0/0 |
| 3 | `b166-market-boards` (`RESTART SEED`) | `20261206-115631-custom-p37768-b166-market-boards.json` | **PASS** | 2/2 | 0 | `2x2` FUGU ボード設置（`frames=4`, `maps=180,181,182,183`）して Paper 正常停止 |
| 4 | `b166-market-boards` (`RESTART VERIFY`) | `20261206-115706-custom-p37028-b166-market-boards.json` | **PASS** | 2/2 | 0 | Paper 冷起動後に `2x2` ボード 4/4 額縁（重複 0）・永続 MapID 4/4 再描画・右クリック GUI・撤去 0/0 を確認 |
| 5 | `b155-market-phase2` (回帰) | `20261206-115741-custom-p7440-b155-market-phase2.json` | **PASS** | 6/6 | 0 | NEWS 板・通知トグル・指値/逆指値・日次配当すべて回帰なし |
| 6 | `b154-market-hardening` (回帰) | `20261206-120105-custom-p8176-b154-market-hardening.json` | **PASS** | 7/7 | 0 | SQLite 整合性・為替締切予約/取消/約定・ポートフォリオ/ローソク足回帰なし |

---

## 5. ロールバック・本番保護メモ

- **本番保護**: 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` および `distribution/client-installer/pins.json` は一切変更していない（ユーザーの実クライアント最終確認および明示 OK 後に別途配備）。
- **ダウングレード注意（P2-4）**: B-166 初回起動時に `plugins/FuguMarket/market.db` は `user_version=2 → 3` へ無損失自動移行される（移行前に `plugins/FuguMarket/backups/` へ自動バックアップ）。旧 JAR（B-157 以前）へロールバックする場合は `FuguMarket.jar` の戻しに加えて、移行前の `market.db` バックアップも合わせて復元すること。
