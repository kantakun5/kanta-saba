# B-260 改訂5 ライブ検証 `b165-jukebox-sync` 実行1回目（INVALID: 旧プラグイン JAR 実行のため評価対象外）

- 実行日時: 2026-12-19 10:21:01〜10:25:55 JST（起動〜終了）
- 予約/スロット: `slot-2`（`res-7d11c9694061`、lease `lease-4903481aff99`）
- コマンド: `live-test.ps1 -Scenario b165-jukebox-sync -Owner ses_d76648e23ffeNobX5enamhEjoy -ReservationId res-7d11c9694061 -Target auto`（**`-Stage` なし**）
- 結果: `pass=false / steps=7 / errors=1 / fuguVia=0`、Step 7 `phase A (default ON): pig Y displacement=1.252 exceeds draft gate 0.25`（`steps/errors` は evidence JSON 20261219-102043-slot-2-p40656 の値。evidence JSON は steps に 7 項目、`newErrorLines` 1 件は FuguProposalBridge の既知 DEVELOPMENT secret 警告のみ）
- 環境復元: `properties`/`ops.json`/`FuguCore config.yml` SHA-256 一致、Via JAR 除去、lease 解放済み（正常）。

## 判定: INVALID（コード不具合ではない）
- 実行後に `slot-2\plugins\FuguJukebox.jar` を確認したところ、SHA-256 `FD645869F5A6BEBA45884BDCCAC7C32136943FDF76A94C567EE42DE55B123383`・サイズ 1,035,144 bytes・mtime 2026-12-19 05:25:00 の**旧 JAR** が配置されていた。
- 同 JAR を javap すると `MobHeadbangService` は旧世代（`BeatSnapshot` 使用、`toCandidate(Mob,double)` のみ、`frozenVillagers`/`applyHeadbangStep`/`setRotation` なし）であり、改訂4・5 を含まない（同じ SHA は B-234 等其他レーンの古い build root にも存在）。
- 原因: `live-test.ps1` は `-Stage` を付けない限り JAR を再ビルド・配備しない。前回実行後に他レーンが slot-2 へステージし旧ブランチ/旧 JAR に置き換わっていた。今回の実行は誤った成果物を評価しており、改訂5 の合否證據には使えない。
- 付随観測: サーバーログに 10:21:58 `[FuguMobBridge] crazy pack spawned n=7 near=fugubot1 clusterSize=2` があり、他プラグインの自動スポーンがプラットフォーム近傍へ介入していた（次回以降、Y 変位が再発する場合は環境ノイズ要因として切り分ける）。
- 記録: 実行ログ `docs/audits/2026-12-19-B-260-live-b165-rev5-run1.log`、証跡 `distribution/spikes/evidence/live-test/20261219-102043-slot-2-p40656-b165-jukebox-sync.json`。

## 再発防止
1. ライブ実行は必ず `live-test.ps1 ... -Stage` を使い、リース取得後に当該 worktree のビルドを対象スロットへステージする。
2. 実行前後に `slot-2\plugins\FuguJukebox.jar` の SHA/内容を確認し、当該ビルド（`frozenVillagers`/`applyHeadbangStep` を含む）であることを確認する。指揮官ローカルビルド `:fugu-jukebox:jar` の SHA は `F9DD3A8F1E29B300434DF534E2B5A39340A1C9AD7903118EEEBDCBB90FB7D595`（1,066,559 bytes、2026-12-19 10:32:45）。
3. ディスク不足対応: 実行前の確認で C: 空きが約 446MB まで減少し `fugu-env.ps1` の Add-Type が失敗した。実行中プロセスが参照していない古い一時成果物（`%LOCALAPPDATA%\Temp\fugu-b248`、`%LOCALAPPDATA%\fugu-verify\b248-sessions`、`%LOCALAPPDATA%\Temp\opencode\l3-verify`、`...\l3-head.tar`）のみ削除し、空き 16GB 超を確保（本番・検証スロット・稼働中レーンのものは未接触）。
4. 次の実行: 10:56:45 JST 開始の `slot-2` 予約 `res-14a97b9bcb32`（30 分）で `-Stage` 付き実行を予定。
