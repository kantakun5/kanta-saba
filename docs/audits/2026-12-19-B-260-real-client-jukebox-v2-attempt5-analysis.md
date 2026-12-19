# B-260 実クライアント `jukebox-v2` attempt5 結果解析（2026-12-19）

- 実行: slot-2（予約 `res-625fe84be729`、14:34:11〜14:35:54）、新 JAR SHA `8F37035694FABE66571BFE54BE8F293D513D8D92C080B0C86948689037C29917`、slot-2 一時 `mode: standalone`（終了後元 SHA `989BD8F4…` 一致復元）、`FUGU_BOT_FRAMES_DIR=frames-run1`。
  - 初回スケジュール分は予約 no-show grace（3 分）超過で `reservation_not_found`（設定復元済み）。直後に再予約して実行成功。
- 証跡: `distribution/spikes/evidence/real-client/20261219-143414-slot-2-p41112-jukebox-v2/`、ログ `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt5.log`
- 結果: `reportPass=False`、CUT04 gates failed **1 件のみ**: `pig wave calm: bestLagTicks=6 corr=0.0177 expectedSignedMs=-89.9027`。`fuguErrors=0`、`cut04-pertick.json` 有効（6 セグメント・`yawOffsetApplied:false`）、環境復元正常（properties/ops SHA 一致、cleanup restored=9 removed=8）。

## PASS になった項目（attempt4 の 10 失敗すべて解消）

- **狼**: Owner=オンライン HOST_BOT `fugubot2`・ホスト観測位置 `(10010.5,150,10007.5)` で、狼は座り・凍結せず、pitch が ON_CALM `[-9.8..26.7]` / ON_CALM2 `[-11.3..26.7]` / ON_HYPE `[-26.7..39.4]`、OFF_CALM/OFF_HYPE 0.0。歩行相対 pitch ゲート 3 件 PASS、位置 `(10007.5,150,9998.5)` 固定、health 8 不変。
- **pitch ゲート**: pig_a 38.0° / pig_b 38.0° / zombie 43.6° / spider 33.8° / villager 43.6° 等、ON_HYPE 最大 70.3°、OFF 全区間全個体 0.0。
- **除外・位置・体力**: cat_excluded / tagged_excluded は全 ON 区間 pitch 0.0。固定個体の位置変動なし（spider のみ 3x3 内徘徊）、health 不変。
- **settle**: `settleCalmWithin40Ticks=true` / `settleHypeWithin40Ticks=true`（pitch 基準）。
- **hype wave**: 符号一致 PASS（calm のみ失敗）。
- **yaw フォールバック**: `yawOffsetApplied=false` 出力確認。`headbangStatusLines`（hype 0.62・spread 90ms・全 8 グループ ON・テイム済み許可・名前付き村人許可・半径 24/上限 32/64）記録。

## 残る失敗の原因と対策（改訂7 予定）

- **原因**: バニラ `RandomLookAroundGoal`（2%/tick、20〜40 tick 保持）が `LookControl` ターゲットを水平 pitch 0 に上書きし、AI モブのヘドバン pitch を 20〜35 tick 連続でゼロ抑止する。
  - attempt5: pig_a ON_CALM 23 tick ゼロ（最長 21）、pig_b ON_CALM 20（最長 20）、pig_b ON_CALM2 32（最長 32）、pig_a ON_HYPE 35（最長 35）、zombie ON_CALM 16、spider ON_CALM 28。
  - attempt4 でも pig_a ON_CALM 16（最長 15）、pig_b ON_HYPE 16（最長 16）等が発生済み。ランダムな抑止区間が pig_a/pig_b 系列の相互相関を崩壊させる（corr 0.0177）。
- **対策**: プラグインが `setAI(false)` で凍結し `setRotation(bodyYaw, clampedPitch)` を直接適用する**名前付き村人**は AI 干渉がなく、attempt4/5 とも ON 区間 60 サンプル中ゼロ 0 件の連続波形。固定 UUID を与えた名前付き村人 2 体（`villager` UUID `(0,0,0,257)` hash01≈0.0138、新規 `villager_b` UUID `(0,0,0,213)` hash01≈0.9934、セル (10001,9996)）で位相波の相互相関・期待ラグを検証する。pig_a/pig_b の相関は診断値として記録のみに下げる。
- これによりバニラ AI のランダム性に依存しない決定的な波検証となる（凍結村人は pitch を直接適用されるため 20Hz サンプルで連続波形が得られる）。
