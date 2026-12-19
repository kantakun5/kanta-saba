# B-260 2-Bot ライブ `b165-jukebox-sync` 2 回連続 PASS（runC / runD, 2026-12-19）

- 対象 HEAD: `4b32f41b`（b165 シナリオ Step7 ブタ 1x1 ガラスペン修正含む）、プラグイン JAR SHA-256 `8F37035694FABE66571BFE54BE8F293D513D8D92C080B0C86948689037C29917`（改訂6 yaw 振幅 0 フォールバック反映・一時診断ログ revert 済み）。
- 実行方法: `live-test.ps1 -Scenario b165-jukebox-sync -Owner ses_d76648e23ffeNobX5enamhEjoy -ReservationId <id> -Target auto`（予約キュー経由、`-Stage` なし）。
- 検証スロット隔離: slot-3 に JAR `8F370356…` を一時配備（事前 JAR SHA `FD645869F5A6BEBA45884BDCCAC7C32136943FDF76A94C567EE42DE55B123383` をバックアップし、全実行後に同 SHA へ復元済み）。`plugins/FuguJukebox/config.yml` を `mode: "standalone"`（元 SHA `98BE1186577F3F17A3F445582D39E5188DB886DA1A14FAE0D5613B2C176DEEB7`）、`plugins/FuguMobBridge/config.yml` を `enabled: false`（元 SHA `DE856F851CF8DFA9729F87904366D7627728781B86C7C7FDD6B2625DFE6C8251`）へ実行時のみ一時変更し、各実行後に SHA-256 一致復元。本番・本番データ・他モジュールは非接触。

## runC（PASS #1）
- slot-3 予約 `res-fa80bcb2c0fd`、15:51:59〜15:58:57、ログ `docs/audits/2026-12-19-B-260-live-b165-rev6-runC.log`
- 証跡: `distribution/spikes/evidence/live-test/20261219-155202-slot-3-p46364-b165-jukebox-sync.json`
- 結果: `pass=true`、steps **11/11 PASS**、`fuguOrViaErrorCount=0`、duration 396137ms、`NODE exit=0`、properties/ops/Via SHA 復元一致、EXIT 0。
- Step 7（JSON detail は 500 字で截断。以下は冒頭要約で、Step7 自体は throw 無しで PASS＝後段の wolf/名前付き村人/猫ゲートも通過）: `default=mobHeadbangEnabled=true; pigA=[-1.2..33.7] fallMax=0 yDisp=0.000 health=10->10; offDown=0 (rawRange=0.0); resume+unknown-arg ok; status ok; NoAI lifecycle ok (ON frozen/OFF released/re-ON frozen, unnamed unchanged, pig unchanged) ...; invulnerable villager untouched`。
- `/mspt`・`/tps` 計測（両 BOT オンライン 79 サンプル、15:52:15〜15:58:51）: 5 秒平均 tick 時間 中央値 3.5ms / p95 4.8ms / 最大 11.5ms、TPS 中央値 20.0（`docs/audits/2026-12-19-B-260-live-mspt-runC.tsv`）。

## runD（PASS #2 / 2 回連続達成）
- slot-3 予約 `res-1cdae24a10db`、15:59:07〜16:06:05、ログ `docs/audits/2026-12-19-B-260-live-b165-rev6-runD.log`
- 証跡: `distribution/spikes/evidence/live-test/20261219-155910-slot-3-p44540-b165-jukebox-sync.json`
- 結果: `pass=true`、steps **11/11 PASS**、`fuguOrViaErrorCount=0`、duration 396248ms、`NODE exit=0`、properties/ops/Via SHA 復元一致、EXIT 0。
- Step 7（冒頭要約・全ゲート通過）: `default=mobHeadbangEnabled=true; pigA=[0.0..33.7] fallMax=0 yDisp=0.000 health=10->10; offDown=0 (rawRange=0.0); resume+unknown-arg ok; status ok; NoAI lifecycle ok ...; invulnerable villager untouched`。
- `/mspt` 計測: `docs/audits/2026-12-19-B-260-live-mspt-runD.tsv`（詳細集計は `2026-12-19-B-260-live-mspt-summary.md`）。

## 参考: 修正前の runA / runB
- runA（修正前 `62a90809` 相当の b165 シナリオ、15:36〜15:43、予約 `res-5dcebb281e5e`）は PASS（`pass=true` / 11/11、`pigA=[-16.8..38.4] yDisp=0.000`）。ログ `docs/audits/2026-12-19-B-260-live-b165-rev6-runA.log`、証跡 `20261219-153630-slot-3-p47352-b165-jukebox-sync.json`。
- runB（15:43〜15:49、予約 `res-61537b6d95fe`）は Step7 phase C で `pig Y displacement=1.000 exceeds draft gate 0.25` により失敗。原因は **推定**（保持証跡は Y 差がちょうど 1.000 の記録のみで、ジャンプ先の直接ログは無い）だが、AI ブタが 13×13 プラットフォーム上の高さ 1 のジュークボックスへ自動ジャンプして乗った可能性が高く、以前の run5 と同症状。Step7 でブタを 1×1・高さ 2 のガラスペンに隔離する修正（コミット `4b32f41b`、パトロール F5AF PASS）を実施し、runC/runD で 2 回連続 PASS を確認した（修正の有効性は runC/runD の `yDisp=0.000` で裏付け）。ログ `docs/audits/2026-12-19-B-260-live-b165-rev6-runB.log`、証跡 `20261219-154337-slot-3-p46356-b165-jukebox-sync.json`。
- なお slot-2 での初回ライブ試行は予約取得待ちの `wait_timeout` でサーバー起動前に失敗した（設定復元済み）。以後は slot-3 で実施した。
