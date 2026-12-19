# B-260 最終独立パトロール B（実機検証・証跡・証拠整合）記録

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / 新規 Read-Only セッション `ses_d72d9951effdQiR840nzfe4xfH`）
- 対象: 実クライアント attempt13/14・回帰 4 シナリオ・b165 ライブ runA〜D・mspt TSV/サマリ・evidence-shots（attempt13/14、animated、README）・元証跡・ログ・コミット/時刻/SHA 対応
- 判定: **PASS（P0=0 / P1=0 / P2=3（うち既知1） / P3=4）**

## 重大度別指摘

| 重大度 | 場所 | 内容 | 対応 |
|---|---|---|---|
| P2 | b165 runC/runD 記録:11,18、最終サマリ:26 | JSON `detail` は 500 字截断のため末尾の wolf/村人/猫ゲート文言は直接証跡でなく Step7 PASS からの要約。5 体内訳も scenario 召喚一覧由来。 | 記録を「冒頭要約・detail 500 字截断・Step7 PASS で後段ゲートも通過」と明確化し、5 体内訳（ブタ/無敵村人/立ちテイム狼/名前付き村人/座り猫）を追記。 |
| P2 | mspt サマリ:16,20、最終サマリ:31、runC/D 記録:12 | mspt 時間範囲が TSV 全体と両 BOT 絞り込みでずれる。 | 両 BOT 範囲（runC 15:52:20〜15:58:51、runD 15:59:28〜16:05:59、jukebox-v2 16:11:14〜16:11:54）と TSV 全体範囲を分けて記載。数値・サンプル数への影響なしを確認。 |
| P2（既知） | attempt13/14/report.json `cellGateNote` | 旧文言（OFF 相対 Pos）が残存。 | 最終サマリ §6 に開示済み（追加ブロッカーとしない）。 |
| P3 | `4bd492a8` 件名 | 「多数セッション相当」は本文では 2 セッション＋9 モブまでと限定済み。 | 本文を優先する旨を本記録に残す。 |
| P3 | mspt サマリ:10,19 | 表見出し閉じ括弧欠落、「安定後」表現。 | 見出し修正、全サンプル範囲（1.7〜15.6ms）へ表現修正。 |
| P3 | attempt13/14 `effective-config-mob-headbang.txt` | 原本 config 抽出のため `mode: "gateway"` 表記で実行時実効値と混同し得る。 | README および最終サマリ §6 に「原本抽出・実行時は standalone 一時変更・mob-headbang 値は実行時有効」旨を追記。 |
| P3 | runC/D 記録:23 | runB 失敗原因（ジュークボックスへのジャンプ）は推定で直接ログなし。 | 原因文に「推定」を明記。 |

## 確認した整合点

- attempt13/14: 双方 pass=true・status PASS・steps 15/15・screenshots=14・tabRosterCountObserved=2・主要 metrics true。CUT04 `waveBestLagCalmTicks=-2`（corr 0.5214/0.5453）、hype `lag0`（corr 0.5586/0.5982）、`waveUuidNbtApplied=true`、`pigUuidNbtApplied=true`、settle true、`yawOffsetApplied=false`、`originalMobSpawning=true`、`mobSpawningDisabledDuringCut04=true`、`gatesPassed=true`・`gateFailures=[]`、`hash01SelfTest=PASS`。attempt13/14 コピーは元証跡と SHA-256 完全一致。
- `cut04-pertick.json` 両回有効 JSON・`yawOffsetApplied:false`・6 セグメント epoch が report と一致。WebP 4 本は VP8X 960×638・ANIM loop=0・ANMF 45/45/46/46 で timing.tsv 区間フレーム数と一致。代表フレーム hash 一致。frames-run1/3/4 は未追跡・frames-run2 不存在、README と整合。
- 回帰 4 シナリオ元証跡はすべて pass=true・全 steps PASS・復元一致・ログ exit 0。初回 menu クラッシュは周辺証跡の summary/ホスト stdout の NoClassDefFoundError で裏付け。
- b165 runC/runD: pass=true・steps 11/11・fuguOrViaErrorCount=0・duration 396137/396248ms・properties/ops/Via 復元一致、Step7 核部（pigA、fallMax=0、yDisp=0.000、health=10->10、offDown=0、NoAI lifecycle）一致。runA PASS、runB FAIL（pig Y 1.000）、ペン修正 `4b32f41b` は runB 後・runC 前で時系列一致。
- mspt 再計算一致: runA n78 中央値 2.5/p95 3.9、runB n63 2.7/4.3、runC n79 3.5/4.8、runD n79 3.1/5.9、jukebox-v2 n9 5.0/8.6、TPS1m 中央値 20.0 全件、1m avg 中央値 runC 3.6/runD 3.0/jukebox-v2 5.8。attempt15 元証跡も pass=true 15/15 14 shots。CUT04 モブ 9 体は report の mobs キーで確認。
- コミット時刻・JAR SHA `8F370356…`・config 復元 SHA・slot-3 元 JAR `FD645869…` は記録間で矛盾なし。lease は別種 ID で矛盾なし。

## 確認範囲・未確認点

- 確認範囲: 上記記録・証跡・TSV・ログ・JSON の読み取りと再計算、コミット履歴参照。
- 未確認: 予約 ID・JAR SHA・config 復元 SHA は記録間一致のみでログ/JSON に直接出力なし（矛盾なし）。WebP エンコード条件・ffprobe 実行自体はファイルから検証不可（ヘッダ parse でフレーム数・canvas・loop を確認）。猫ゲート末尾・5 体内訳・slot-2 初回 live wait_timeout の直接証跡は保持範囲外（推定・要約として修正済み）。テスト/ビルド/実機の再実行なし。
