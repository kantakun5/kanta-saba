# B-260 実クライアント `jukebox-v2` attempt4 失敗解析（2026-12-19）

- 実行: slot-3（予約 `res-edec841db4d7`、14:23:46〜14:25:31）、`FuguJukebox.jar` SHA `F9DD3A8…`、slot-3 一時 `mode: standalone`（終了後元 SHA `98BE1186…` 一致復元）、`FUGU_BOT_FRAMES_DIR=frames-run1`。
- 証跡: `distribution/spikes/evidence/real-client/20261219-142348-slot-3-p29368-jukebox-v2/`、ログ `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt4.log`
- 結果: `reportPass=False`、CUT04 gates failed (10)。`fuguErrors=0`、`screenshots=4`（CUT04 以降は CUT04 FAIL で中断）、`cut04-pertick.json` 有効（segments=6）、環境復元正常（properties/ops SHA 一致）。
- 実行コミット: `df863a6e`（狼ダミー Owner・cleanup 復帰・撮影待ち 8 tick）＋`faff5eef`（観測隔離・settle 10 tick）。

## 改善確認（attempt3 から）

- **プレイヤー隔離と settle 10 tick が効いた**: 全個体の OFF 区間 pitch 振幅 = 0.0（LookAtPlayerGoal 自然見上げなし）、BASELINE_OFF 全個体 pitch=0。ON 区間 pitch は pig_a 38.0°/pig_b 38.0°/zombie 43.6°/spider 33.8°/villager 43.6°（ON_HYPE 最大 70.3°）で正常動作。cat_excluded / tagged_excluded は全 ON 区間 0.0 で除外維持。全個体 60 サンプル取得。
- **攻撃・体力変化なし**: 全個体で区間内の health 変化なし。固定個体の位置変動なし（spider の 3x3 内徘徊のみ）。

## 残る失敗（10件）と原因

1. `wolf walking ON_CALM/ON_CALM2/ON_HYPE pitchAmp<=OFF_CALM pitchAmp (relative)`（3件）
   - **原因: バニラ `SitWhenOrderedToGoal.canUse()` の仕様**。javap（Paper 26.2）で確認: `canUse` は `isOrderedToSit=false` でも `getOwner()==null`（非接続 UUID）だと true を返し、`start()` が `setInSittingPose(true)`・`navigation.stop()` を実行する（次 tick `canContinueToUse=false` で stop→再 start を繰り返す）。その結果狼は座り扱い（フィルタの `sittingTameable` 除外対象）かつ AI 停止状態になり、全 6 区間で pitch/head yaw/body yaw が完全に固定（`-180/0`）となりヘドバンが一切適用されなかった。
   - F5X パトロールの「offline owner は `FollowOwnerGoal` 不発」の確認は正しいが、`SitWhenOrderedToGoal` のオフライン所有者分岐を見落としていた。
   - 対策: 狼の `Owner` を**オンラインのホスト BOT `fugubot2` の offline UUID** に変更し、ホストの観測位置を狼から 9.49 blocks（>狼 LookAtPlayer 8.0、<FollowOwner 開始 10.0、猫 10.30、他モブ最小 11.4）の `(10010.5,150,10007.5)` にする。所有者オンライン・distSq 90<144 で `SitWhenOrderedToGoal.canUse=false`、distSq 90<100 で `FollowOwnerGoal.canUse=false` となり、テイム済み非座り狼として観測できる。
2. `pig_a/pig_b ON_CALM yawAmp<=OFF_CALM yawAmp`・`yawVar<=OFF_CALM yawVar`（4件）と `pig_b bodyYaw drift ON_CALM=10.78 (>5)`（1件）
   - **原因: バニラ `RandomLookAroundGoal`（2%/tick・20〜40 tick 保持）による自然 yaw 回転**。隔離後も OFF 区間で pig_a 頭 yaw 63.3°（body 63.3°）/pig_b 頭 56.3°（body 35.2°）、ON_CALM でも pig_a 22.5°/pig_b 22.5°、spider OFF_HYPE は head 165.9°/body drift 224.5° と AI ノイズがヘドバン由来の yaw 変化を支配。OFF の方が大きくなる逆転が起き、`ON>OFF` ゲートは成立しない。`bodyDrift ON_CALM=10.78 >5` も OFF_CALM の自然ドリフト 35.2° より小さく、プラグイン yaw 適用の単独原因とは判定できないが、計画書 §3.5 の基準超過トリガーには該当する。
   - 対策: 計画書 §3.5 のフォールバックに従い、**通常個体の適用 yaw 振幅を 0 へ差し戻す**（`lookAt` ターゲット yaw = 現在の体 yaw、pitch のみ。凍結村人は既に pitch のみ）。choreography の yaw ±18° 計算・単体テストは保持し、本番配備の yaw 揺らぎ適用は別承認とする。CUT04 の yaw 振幅/分散 `ON>OFF` ゲートと体 yaw ドリフト絶対ゲートはフォールバック適用中は不成立のため、生値記録のみ（合否は pitch 系＋位置・体力・除外・settle pitch で判定）。
3. `settle after OFF_CALM / OFF_HYPE: not within baseline +/-10deg by tick 40`（2件）
   - **原因: 上記バニラ yaw 回転**。pitch は全個体 OFF 開始直後から 0（ベースライン 0±10 以内）だが、yaw が baseline（先頭 20 tick の任意の向き）±10° に戻らない個体（pig_a OFF_CALM は -90° 付近のまま、spider OFF_HYPE は 224° ドリフト）が同時に揃わず不成立。
   - 対策: settle ゲートは全対象個体の **pitch が baseline ±10° 以内**（1 tick 以上同時成立）で判定し、yaw は記録のみとする（OFF 中もバニラ AI が yaw を回すため固定基準に戻る保証がない）。

## ゲート再設計の要点（改訂6 反映予定）

- 維持: 固定個体 pitch ON >= 4° / OFF <= 1° / 除外個体 ON < 4°、歩行個体（wolf/villager）相対 pitch ON > OFF、settle pitch ±10°（40 tick 以内）、Pos 水平移動（固定絶対・非固定相対）、Health ±0.1、サンプル数、phase spread/相互相関、hash01 自己試験、除外個体 pitch。
- 記録のみ（合否から外す）: yaw 振幅・分散・体 yaw ドリフト（理由と実測値はレポート・監査ログに明記）。
- 追加証跡: `cut04-pertick.json` に `"yawOffsetApplied": false` を記録。
- 検証予定: 単体テストで「通常個体 `lookAt` ターゲット yaw = 体 yaw（offset 0）」「凍結個体は従来どおり pitch のみ」を固定。
