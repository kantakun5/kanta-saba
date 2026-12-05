# B-157 Verification Audit: FuguMarket Phase 3 (Companion 株式・為替ターミナル / NEWS トースト / `/menu` 直通)

- 実施日: 2026-12-06 (JST)
- バッチ計画: `docs/batches/B-157-MARKET-PHASE3-COMPANION-TERMINAL-TOAST-MENU.md`
- ブランチ: `feat/b157-market-phase3-companion-ui` (base `3952ffd`)
- 判定: **PASS**

## 1. 4モジュール単体テスト & ビルド結果

実行コマンド:

```powershell
.\gradlew.bat :fugu-market:test :fugu-market:jar :fugu-command-hub:test :fugu-command-hub:jar :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon
```

- 結果: **`BUILD SUCCESSFUL` (`GRADLE_EXIT=0`)**
- 単体テスト合計: **362 / 362 PASS（失敗 0）**

| モジュール | テスト数 | 失敗 | 備考 |
| --- | ---: | ---: | --- |
| `fugu-market` | 105 | 0 | `MarketWireCodec` / `MarketCompanionBridge` / `MarketCommand` / `MarketBook` 値幅停止騰落テスト含む |
| `fugu-command-hub` | 32 | 0 | `/menu` スロット 51「市場NEWS板」＋計 42 エントリ検証 |
| `fugu-companion-client` | 158 | 0 | `MarketProtocolCodec` / `MarketLayoutMath` / `MarketClientState`（LRU重複抑止・最大3件・6秒フェード） |
| `fugu-companion-fabric` | 67 | 0 | `compileClientBotJava` 成功含む |

## 2. 本番 Companion JAR 分離確認 & ステージング JAR 記録

| 成果物 | サイズ (bytes) | SHA-256 | 分離確認 |
| --- | ---: | --- | --- |
| `FuguCompanion-0.1.6-S9.jar` | 1,109,721 | `767212807F541B66B213B9EE3CE7103CB856A873AA80EA22B6FB5B2B769421AD` | **`BOT_HITS=0`, `JIJ_BOT_HITS=0`** |
| `FuguMarket.jar` (`slot-2` staged) | 314,000 | `4CAEB6EE49D70EC41DF908BE1A29BDAFD3CE3D7A437393062E9448C11DF245EC` | backup: `%LOCALAPPDATA%\fugu-verify\slot-2\plugin-backups\20261206-pre-b157\` |
| `FuguCommandHub.jar` (`slot-2` staged) | 60,974 | `3498245AFE5A650692A0F01AF43391BB6C555B675362AE26B78F6B18AFA3BC19` | backup 同上 |

## 3. 独立読み取り専用コード Patrol（`agy-claude`）

| ラウンド | セッション ID | 判定 | 内訳 | 主な対応内容 |
| --- | --- | --- | --- | --- |
| Round 1 | `ses_db8de663bffeL27GznG3mthq12` | FAIL | P0:0 / P1:1 / P2:9 | 三項演算子 `double` 拡幅バグ修正、256KB フォールバック、単一ティック push 統合、レート制限など全 10 件修正 |
| Round 2 | `ses_db8d40c67ffe1uP2DokTyWqxpG` | FAIL | P0:0 / P1:1 / P2:3 | 閲覧系/発注系の独立レートバケット分離、`CLOSE` によるレートリセット除去、`removed()` フック追加、CLASSIC 連打抑止など全 4 件修正 |
| Round 3 | `ses_db8cf44bdffe4ssThpYlUphI0H` | **PASS** | **P0:0 / P1:0 / P2:0** | 合格（さらに未使用 `case "CLOSE"` 削除および Visual QA Round 2 で検出した `MarketBook` 値幅停止 `dayOpen` 騰落修正＋フォント等倍化を実施・再ビルド検証済み） |

## 4. 実 Minecraft 26.2 クライアント（OpenGL）連続検証

実行コマンド:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\real-client-test.ps1 -Scenario market-ui -Target "$env:LOCALAPPDATA\fugu-verify\slot-2" -BotUser fugubot1 -TimeoutSec 200
```

**最終成果物で 2 回連続 PASS（`EXIT 0`, `reportPass=True`, `fuguErrors=0`, `client.stderr.log=0 B`）**:

| Run | エビデンス ID | 終了コード | 所要時間 | 銘柄数 | EURUSD/USDJPY足 | NEWS件数 | 指値件数 | トースト | スクショ | `properties`/`ops` 復元 |
| --- | --- | ---: | ---: | ---: | --- | ---: | ---: | ---: | ---: | --- |
| Final Run 1 | `20261206-023339-slot-2-p37124-market-ui` | 0 | 10,104 ms | 11 | 48 / 48 | 30 | 1 | 1 | 8 | SHA-256 一致 (`True`) |
| Final Run 2 | `20261206-023431-slot-2-p34932-market-ui` | 0 | 10,255 ms | 11 | 48 / 48 | 30 | 1 | 1 | 8 | SHA-256 一致 (`True`) |

検証済み 8 枚の OpenGL エビデンス画像および `report.json` は `docs/audits/2026-12-06-B-157-evidence-shots/` に保存済み。

## 5. 非 Mod クライアント回帰検証（`slot-2`, `companion-required: false`）

| シナリオ | 結果 | ステップ数 | `fuguVia` エラー | 復元 |
| --- | --- | ---: | ---: | --- |
| `b155-market-phase2` | **PASS** | 6 | 0 | バイト単位一致 |
| `b154-market-hardening` | **PASS** | 7 | 0 | バイト単位一致 |
| `market` | **PASS** | 8 | 0 | バイト単位一致 |
| `market-tuning` | **PASS** | 6 | 0 | バイト単位一致 |
| `market-sales-signal` | **PASS** | 4 | 0 | バイト単位一致 |

## 6. 独立マルチモーダル Visual QA

詳細は `docs/audits/2026-12-06-B-157-visual-qa.md` を参照。
- 全 8 枚（`/menu` スロット 51、FUGU ローソク足、EUR/USD 折れ線＋ECB 3行枠、USD/JPY ローソク足＋日銀 3行枠、保有・配当、予約・指値、NEWS板、ワールド右上速報トースト）すべて **PASS（P0: 0 / P1: 0）**。

## 7. 本番環境保護確認

- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` および `distribution/client-installer/pins.json` は一切変更していない（ユーザーの実クライアント触り確認・明示 OK 後に別途適用）。
