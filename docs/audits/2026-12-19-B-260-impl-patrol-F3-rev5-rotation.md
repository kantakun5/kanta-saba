# B-260 改訂5 追加修正 独立パトロール F3（凍結・回転適用の正しさ）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d74238274ffeVpexJft01Dmho7`
- 対象: コミット `db3ada6b`（親 `00cdcb31`）の `fugu-jukebox` 差分＋計画書改訂5・調査メモ §4.1・F1/F2 記録・テストログ。Paper 26.2 jar の javap 解析を含む。
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=0 / P3=4）

## 重大度別指摘表

P0 / P1 / P2: なし

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3 | `MobHeadbangService.java:692-693,710-721` | `freezeVillager` が false でも `applyHeadbang` は実行され、分岐は管理レコード有無のみで決まる。管理下だが再 `setAI(false)` に失敗し AI ON のままなら `setRotation` を選び、次 entity tick の LookControl が上書きし得る。未管理の新規凍結失敗時は逆に `lookAt` を選ぶ。ただし `appliedThisTick` 未記録→同 tick finally で解放→次 tick 再凍結となり影響は 1 tick の無効化に限定。`setAI` はフラグ書込みのみで例外はほぼ発生しない。`:784-785` のコメント「caller treats this tick as unapplied」は適用自体は行われる点と文言がずれる | 凍結対象種別で freeze 失敗時は適用見送り、または物理 `hasAI()` で分岐。最低限コメントを実挙動に合わせ step 経由失敗テストを1本追加（任意・受入は妨げない） |
| P3 | `MobHeadbangService.java:716-721` | 体 yaw 非有限時の eye yaw フォールバックは `setRotation` 経由で体 yaw まで変える（`lookAt` 経路は体を回さないため非対称）。実エンティティではほぼ到達不能で `IllegalArgumentException` 回避を優先する現行で妥当。フォールバック仕様は計画書本文になく L2 報告のみ | 計画書 §3.5 へ追記（コード変更不要） |
| P3 | `MobHeadbangService.java:504-531` | try/finally の範囲は適用ループのみで、rescan や `refreshBeatCache` 中の例外時はその tick の解放が走らず凍結が次 tick まで残る。次 tick で自己回復し改訂5 前からの経路で回帰ではない | 任意。`tickMainThread` 全体を try/finally で包む |
| P3 | `MobHeadbangService.java:708` | サービス側 class の clamp は NaN を伝播するが、`MobHeadbangChoreography.pose` が無効入力は zero pose・NaN は 0 で有限を保証しており到達不能。万一例外でも finally で解放 | 任意の防御（非有限 pitch を 0 に落とす） |

## 確認した整合点（要点）
- **`setRotation` 分岐**: 凍結管理下のみ `mob.setRotation(bodyYaw, clampedPitch)` を呼び `lookAt` 非呼出。`bodyYaw = loc.getYaw()` で体 yaw 不変、`yawOffsetDeg` 非適用（pitch のみ）、pitch ±40 クランプ。通常個体は従来の `lookAt(target, 60f, 45f)`。テストが座標・速度引数まで照合。
- **NoAI 中の保持（Paper 26.2 javap）**: `Mob.isEffectiveAi()` は `isNoAi()` で false、`LivingEntity.aiStep()` は `isEffectiveAi()` のときだけ `serverAiStep()` を呼び、`LookControl.tick()` は `Mob.serverAiStep()` 内のみ。睡眠時のみの別 `setXRot(0)` はフィルタ除外済み。テレポート補間 `lerpHeadRotationStep` も働かず、凍結中は pitch/yaw が保持される。
- **`setRotation` 実体（javap）**: `CraftEntity.setRotation` は yaw/pitch を正規化し `Entity.forceSetRotation(yaw,false,pitch,false)` を呼び `setYRot`・`setYHeadRot`・`setXRot`・`setOldRot` を実施。頭 yaw と体 yaw が同期し、クライアントの move/head-rotation パケットと NBT `Rotation` の双方に反映される想定が裏付けられる。解放後は LookControl が安静時復帰させる。
- **非有限 yaw フォールバック**: 体 yaw→有限 eye yaw→0.0f。Paper の `CraftEntity.setRotation` は pitch/yaw 双方に checkFinite があり必須の防御。pitch の有限性は Choreography が保証。
- **ホップ**: 凍結・非凍結共通で `velocityY=0.18`。`aiStep` の物理適用は `isEffectiveAi` ゲート外で NoAI でも物理継続、MoveControl 競合なしで悪影響なし。
- **凍結・再凍結・適用順序**: 未管理のプレイヤー NoAI 保護、管理下の再凍結（失敗時は時刻未更新・記録保持）、`applyHeadbangStep` の順序（valid/alive→sameWorld/radius→fresh candidate→revalidation→freeze→apply→成功後 appliedThisTick 記録）と `toCandidate` 凍結オーバーロードの他フィールド保持・除外優先を確認。
- **例外安全・既存不変**: 適用ループ try/finally、解放個体別 try/catch、`close()` try/finally、公開シグネチャ・20Hz・上限・viz ミラー・status キャッシュ・早期 return 解放に回帰なし。

## 確認範囲・未確認点
- 確認: `db3ada6b` の `fugu-jukebox` 差分全文、`e2e80934..db3ada6b` 差分、`MobHeadbangService.java` 全文、`MobHeadbangChoreography`、`FuguJukeboxPlugin` 配線、計画書改訂5、調査メモ §4.1、L2 報告、F2 記録、テスト要約・ログ末尾。Paper 26.2 jar（slot-2）を read-only javap 解析。Read-Only 厳守・実行なし。
- 未確認（実行禁止）: 実機の凍結中 pitch 振れ・クライアント表示、Step 7 NoAI ライフサイクル、解放後 AI 復帰・取引 UI、チャンクアンロード/クラッシュ時の NoAI 残留（計画書に既知リスク記載済み）、テスト再実行。
