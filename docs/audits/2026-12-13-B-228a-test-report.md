# B-228a 総合テスト＆実機検証証跡レポート

- **最終更新日時**: 2026-12-13 17:14 JST（Visual QA 指摘修正＋ピンポイントパトロール＋最終 2 連実機検証＆2 巡目独立マルチモーダル Visual QA 合格後）
- **ブランチ / Worktree**: `feat/b235-lounge-lifegame` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b235-lounge-lifegame`
- **計画書**: [B-228a-LOUNGE-BOARDGAME-HARDENING.md](../batches/B-228a-LOUNGE-BOARDGAME-HARDENING.md)
- **独立パトロール統合報告**: [2026-12-13-B-228a-patrol.md](2026-12-13-B-228a-patrol.md)（全 8 レーン＋Visual QA 2 巡目 **`PASS` / `P0=0 / P1=0`**）

---

## 1. 単体テスト＆ビルド結果（最終一括再実行）

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-lounge:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-lounge:jar :fugu-companion-fabric:jar --rerun-tasks --no-daemon
```

- **総合結果**: **`BUILD SUCCESSFUL`（52s / 166 スイート / 941 テスト / 0 失敗 / 0 エラー / 0 スキップ）**

| モジュール | スイート数 | テスト数 | 失敗 | エラー | スキップ | 判定 |
|---|---:|---:|---:|---:|---:|---|
| `:fugu-lounge:test` | 44 | 387 | 0 | 0 | 0 | PASS |
| `:fugu-companion-client:test` | 82 | 373 | 0 | 0 | 0 | PASS |
| `:fugu-companion-fabric:test` | 40 | 181 | 0 | 0 | 0 | PASS |
| **合計** | **166** | **941** | **0** | **0** | **0** | **PASS** |

### 非接触ルール＆本番 JAR 隔離確認
- `git status --short -- fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguCompanionClient.java docs/STATUS.md docs/NEXT-CONTEXT.md`: **差分 0 件**
- 本番 Companion JAR（`FuguCompanion-0.1.6-S9.jar`, `4,089,200 bytes`）: **`BOT_HITS=0` / `JIJ_BOT_HITS=0`**

---

## 2. 隔離スロット（`slot-3`）2-Bot ライブテスト結果（最終バイナリ）

全シナリオ `fuguVia=0`・`server.properties`/`ops.json`/`config.yml` SHA-256 復元一致・Via JAR 撤去確認済み。

| シナリオ | 実行日時 (JST) | ステップ | `fuguVia` | 判定 | 証跡 JSON |
|---|---|---:|---:|---|---|
| `b228a-lounge-hardening`（1 回目） | 2026-12-13 16:44 | 9 / 9 | 0 | **PASS** | `distribution/spikes/evidence/live-test/20261213-164408-slot-3-p25228-b228a-lounge-hardening.json` |
| `b228a-lounge-hardening`（2 回目） | 2026-12-13 16:49 | 9 / 9 | 0 | **PASS** | `distribution/spikes/evidence/live-test/20261213-164909-slot-3-p32464-b228a-lounge-hardening.json` |
| `b182-lounge-billiards-darts`（既存回帰） | 2026-12-13 16:41 | 6 / 6 | 0 | **PASS** | `distribution/spikes/evidence/live-test/20261213-164141-slot-3-p33084-b182-lounge-billiards-darts.json` |
| `b191-lounge-cards-poker`（既存回帰） | 2026-12-13 16:57 | 9 / 9 | 0 | **PASS** | `distribution/spikes/evidence/live-test/20261213-165749-slot-3-p12172-b191-lounge-cards-poker.json` |
| `b204-lounge-roulette`（既存回帰） | 2026-12-13 16:39 | 9 / 9 | 0 | **PASS** | `distribution/spikes/evidence/live-test/20261213-163910-slot-3-p1580-b204-lounge-roulette.json` |

---

## 3. 実クライアント 3 画面 OpenGL 検証（`lounge-b228a-ui`）＆独立マルチモーダル Visual QA

- **シナリオ実装根拠**: `scenarioClass=dev.fugu.companion.bot.LoungeB228aUiBotScenario`, `fallbackToDefault=false`
- **2 回連続 PASS（`slot-3`・`serverErrorCount=0`・`serverFuguErrorCount=0`・SHA-256 復元一致）**:
  - **1 回目（17:08 JST）**: 20 / 20 ステップ・実 OpenGL 7 カット・`PASS`（`distribution/spikes/evidence/real-client/20261213-170834-slot-3-p33976-lounge-b228a-ui/report.json`）
  - **2 回目（17:10 JST）**: 20 / 20 ステップ・実 OpenGL 7 カット・`PASS`（`distribution/spikes/evidence/real-client/20261213-171005-slot-3-p33892-lounge-b228a-ui/report.json`）
- **独立マルチモーダル Visual QA（`gemini-4-neon-xhigh` / Read-Only）**:
  - 1 巡目（`BLOCK`）で捕捉した `MOJANG STUDIOS` リロードオーバーレイ割り込み（P0）およびポーカー `HAND_OVER` の「ショーダウン完了！」バナーと `[AI]Bot-2` 座席名の重複（P1）・カット 7 暗赤霧（P2）を是正。
  - **2 巡目（2026-12-13 17:14 JST）**: **`PASS`（`P0: 0 / P1: 0 / P2: 2`）** — 全 7 カット＋1 回目クロスチェック 2 カットの計 9 枚すべてで赤幕・残像・文字切れ・重なりゼロを確認。

### 保存済み実クライアント証拠スクリーンショット（[2026-12-13-B-228a-evidence-shots/](2026-12-13-B-228a-evidence-shots/)）

| # | ファイル | 検証内容 | Visual QA |
|---|---|---|---|
| 1 | [01-lounge-launcher-screen.png](2026-12-13-B-228a-evidence-shots/01-lounge-launcher-screen.png) | `FuguLoungeScreen` ランチャー表示（未確定ロビー離脱前） | OK |
| 2 | [02-poker-active-table.png](2026-12-13-B-228a-evidence-shots/02-poker-active-table.png) | 確定ポーカー対局中（`FuguCardTableScreen`） | OK |
| 3 | [03-poker-reopen-after-screen-switch.png](2026-12-13-B-228a-evidence-shots/03-poker-reopen-after-screen-switch.png) | `InventoryScreen` 強制切替（`removed()`）後の座席維持＆明示再オープン | OK |
| 4 | [04-poker-hand-over-cashout-ui.png](2026-12-13-B-228a-evidence-shots/04-poker-hand-over-cashout-ui.png) | ポーカー `HAND_OVER` 個人キャッシュアウト UI（`精算して離席`・バナー非重複確認） | OK |
| 5 | [05-roulette-table-screen.png](2026-12-13-B-228a-evidence-shots/05-roulette-table-screen.png) | `FuguRouletteScreen` 練習ベット配置（`500`・世代 `seq=4`） | OK |
| 6 | [06-roulette-after-esc-reopen-and-stale-close.png](2026-12-13-B-228a-evidence-shots/06-roulette-after-esc-reopen-and-stale-close.png) | `onClose()`/`removed()` 冪等クローズ・再オープン世代上昇（`seq=6`）・遅延旧世代 `CLOSE` 棄却 | OK |
| 7 | [07-after-death-and-dimension-switch.png](2026-12-13-B-228a-evidence-shots/07-after-death-and-dimension-switch.png) | 死亡リスポーン＆ネザー往復後のオーバーワールド復帰（残留 UI / 再ポップ 0 件・3D 卓明瞭描画） | OK |

---

## 4. `group8.md` §(3) 未カバー 8 項目＋パトロール追加回帰テスト一覧

1. `ChinchiroManagerTest`: 単一 5 倍ロック＋Write-Ahead 確定精算、演出中 `onPlayerQuit` 非返金＆戦績 1 回記録、禁止ワールド・上限設定・GUI タイトル規約
2. `BilliardRuntimeTest` / `DartRuntimeTest` / `Wave2BWiringTest`: 直指定権限＋非賭けソロ限定ガード、8m 検証、引数なし `/lounge shoot`（ゲージ）・`/lounge throw`（タイミング＆散らばり）、片側指定拒否、45s/30s タイムアウト、ロビー失敗・離脱・撤去時の `LoungeParticipationRegistry` 予約整合
3. `LoungeProtectionListenerTest`: 家具アイテム全 6 種のトークン判定、クラフト・かまど燃焼/クリック/ドラッグ・ホッパー・オフハンド保護
4. `WagerEscrowCoordinatorTest`: グループ精算直接回収・敗者スライス配分・市場デコイ残高からの独立性・起動時復旧/隔離・参照カウント保護・1v1 誤認防止・重複 `matchId` 拒否
5. `LoungeClaimServiceTest` / `LoungeInstallationManagerPlaceTest`: 課金前意図永続化・`COMMIT_UNKNOWN` 復旧・回数破棄なし・満杯時 `ENTITLED` 維持・設置先行消費＋連打抑止＋DB 失敗時返却/受取権救済
6. `CardGameManagerTest` / `TexasHoldemEngineTest` / `UnoEngineTest` / `DaifugoEngineTest` / `OldMaidSevensSpeedTest`: 3 人以上途中棄権（UNO 捨て札山底返却＆実効 2 人 REVERSE＆交換タイムアウト棄権席スキップ、ババ抜き隣席分配、大富豪最下位確定、7 並べ手札展開）、ポーカー個人離席キャッシュアウト＆総額保存＆ソロ Bot 卓の最後人間離脱終局＆ブラインド上昇、`shutdown()` 非返金、他テーブル予約保護
7. `BlackjackWorldInteractionTest` / `RouletteWorldInteractionTest` / `RouletteCompanionBridgeTest`: 未ベット 120s/12m/異ワールド自動退席、管理者強制退席ガード、ロールバック実 UUID、`SETTLEMENT_PENDING` 精算完了同期、確定済み `SPINNING`/`DEALER_DRAWING` の `shutdown()` 確定精算、次元移動クローズ＆異ワールド push 遮断、基準世代 `ACT_CLOSE` 照合
8. `LoungeDatabaseLane0ATest` / `LoungeCompanionBridgeTest` / `LoungeCloseAndPayloadGuardTest` / `LoungePokerHandOverUiTest`: WAL＋`synchronous=FULL`、BJ/コイントス/チンチロ戦績往復＆3 経路出力、`findStatsByName`、次元移動時クローズ＆再ポップ抑止、Companion 3 画面の `onClose()`＋`removed()` 冪等クローズ、切断/レベル移動クリア、256KiB 事前上限防御、ルーレット背景更新の無断オープン抑止、ポーカー `HAND_OVER` 離席 UI ＆イベントバナー非重複幾何証明
