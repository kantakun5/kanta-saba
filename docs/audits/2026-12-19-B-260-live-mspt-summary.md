# B-260 サーバー tick 処理時間 計測サマリ（Paper `/mspt`・`/tps`、2026-12-19）

## 方法
- 検証スロット（slot-2 / slot-3）で稼働中の Paper へ RCON 経由で 5 秒間隔に `/mspt`・`/tps`・`/list` を送信し、時刻・mspt（5s/10s/1m の avg/min/max）・TPS（1m/5m/15m）・オンラインプレイヤー数を TSV に記録（`b260-mspt-poller*.ps1`、color codes は `??a` 等のまま原データ保存）。
- 集計は両 BOT（fugubot1, fugubot2）オンラインのサンプルのみを対象に、mspt は「5s avg 列」「5s max 列」「1m avg 列」、TPS は「1m 列」の min/median/p95/max/avg を算出。
- 対象 JAR: `FuguJukebox.jar` SHA-256 `8F37035694FABE66571BFE54BE8F293D513D8D92C080B0C86948689037C29917`、HEAD `62a90809`＋b165 シナリオ `4b32f41b`。
- 検証時隔離: `mode: standalone`、`FuguMobBridge/config.yml enabled: false`（各実行後 SHA 復元）。

## 結果
| 実行 | シナリオ/条件 | サンプル数（両BOT） | 5s avg 中央値 / p95 / 最大 (ms) | 5s avg 平均 (ms) | 5s max 中央値 / p95 / 最大 (ms) | TPS 1m 中央値 / 最小 | 証跡 |
|---|---|---|---|---|---|---|---|
| b165 runA（参考・修正前） | 2 BOT・アクティブ再生 1 セッション・Step7 近傍モブ 5 体（ブタ/村人2/狼/猫） | 78 | 2.5 / 3.9 / 15.6 | 2.87 | 6.7 / 21.4 / 231.8（起動直後スパイク） | 20.0 / 20.0 | `2026-12-19-B-260-live-mspt-runA.tsv` |
| b165 runB（参考・Step7失敗） | 同上 | 63 | 2.7 / 4.3 / 11.8 | 3.01 | 6.7 / 33.0 / 282.6（起動直後） | 20.0 / 20.0 | `...runB.tsv` |
| b165 runC（PASS） | 同上 | 79 | 3.5 / 4.8 / 11.5 | 3.57 | 7.9 / 25.8 / 296.8（起動直後） | 20.0 / 20.0 | `...runC.tsv` |
| b165 runD（PASS） | 同上 | 79 | 3.1 / 5.9 / 13.3 | 3.41 | 8.4 / 26.3 / 308.1（起動直後） | 20.0 / 20.0 | `...runD.tsv` |
| jukebox-v2 attempt15（計測用追加 PASS） | **2 アクティブ再生セッション**（ホスト設置 JB ＋ クライアント設置 JB/CUT04）・CUT04 9 モブ＋2 BOT・14 カット（同期/UI/TAB） | 9（16:10:33〜16:11:54） | 5.0 / 8.6 / 8.6 | 5.54 | 23.2 / 111.5 / 111.5 | 20.0 / 20.0 | `...jukebox-v2.tsv` |

- 1m avg 列: b165 runC 中央値 3.6 ms / p95 6.1 ms、runD 中央値 3.0 ms / p95 8.4 ms、jukebox-v2 中央値 5.8 ms / max 6.5 ms。
- 両 BOT オンライン範囲（集計対象）は TSV 全体範囲と異なる場合がある: b165 runC 15:52:20〜15:58:51（TSV 全体 15:52:15〜、冒頭 1 行は 0 人）、runD 15:59:28〜16:05:59（全体 15:59:23〜）、jukebox-v2 16:11:14〜16:11:54（全体 16:10:33〜、冒頭 8 行は 0 人）。サンプル数・統計値への影響なし。
- すべての計測で TPS 1m は 20.0〜20.2 を維持し、20 TPS を下回らなかった。mspt の最大スパイク（230〜310 ms）はサーバー起動・BOT 参加・ワールド初期化直後の 1〜2 サンプルで、全サンプルの 5s avg は 1.7〜15.6 ms（p95 は b165 3.9〜5.9 ms、jukebox-v2 8.6 ms）。
- jukebox-v2 の両 BOT オンライン 9 サンプルは 16:11:14〜16:11:54 の CUT04/UI 実行時間帯に対応（ポーラーの取得間隔は一部 5 秒を超えた）。同時アクティブ再生 2 セッション・近傍モブ 9 体（CUT04: pig×2, zombie, spider, wolf, villager×2, cat, tag pig）・2 BOT の条件下で上記の通り 20 TPS を維持。
- 備考: 多数（>2）の同時再生セッションによる高負荷試験は本バッチでは別途実施していない（プラグインの per-session 32 / global 64 / scan 256 上限は単体テストで担保）。上記 2 セッション＋CUT04 9 モブ条件と b165 5 モブ条件を計測証跡とする。
- jukebox-v2 attempt15 も `reportPass=True` / steps 15/15 / `screenshots=14` / `fuguErrors=0`（ログ `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt15-mspt.log`、証跡 `distribution/spikes/evidence/real-client/20261219-161019-slot-2-p17008-jukebox-v2/`）。
