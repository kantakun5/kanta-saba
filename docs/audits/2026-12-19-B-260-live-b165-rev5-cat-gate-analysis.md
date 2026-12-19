# B-260 改訂5 ライブ検証（正しい JAR 配備後）2回の結果と座り猫ゲート誤検知の分析（2026-12-19）

## 実行条件（前回 INVALID の再発防止を遵守）
- 配備 JAR: `FuguJukebox.jar` SHA-256 `F9DD3A8F1E29B300434DF534E2B5A39340A1C9AD7903118EEEBDCBB90FB7D595`（`frozenVillagers`・`applyHeadbangStep`・`setRotation` 直接適用を含む rev5 ビルド）。slot-3（11:50:31 配備）・slot-2（11:57:08 配備）とも `expectedMatch=True` を確認。
- 実行1: `slot-3` 予約 `res-3d7f3f5fb5be`、`live-test.ps1 -Scenario b165-jukebox-sync`（`-Stage` なし）、ログ `docs/audits/2026-12-19-B-260-live-b165-rev5-valid-run1.log`、証跡 JSON `distribution/spikes/evidence/live-test/20261219-115035-slot-3-p25648-b165-jukebox-sync.json`
- 実行2: `slot-2` 予約 `res-a47079cde84d`、同シナリオ、ログ `docs/audits/2026-12-19-B-260-live-b165-rev5-valid-run2.log`、証跡 JSON `distribution/spikes/evidence/live-test/20261219-115710-slot-2-p25648-b165-jukebox-sync.json`
- 両実行とも環境復元（properties/ops/config SHA-256 一致・Via JAR 除去・lease 解放）は正常。

## 結果
- 両実行とも Step 7 `phase A` の**座りテイム済み猫ゲート**で FAIL（環境・先行ゲートは PASS）。
  - run1: `sitting tamed cat was touched by headbang (pitches=0.0,0.0,0.0,0.0,0.0,0.0,0.0,-40.0,-40.0,-40.0)`
  - run2: `sitting tamed cat was touched by headbang (pitches=0.0,0.0,0.0,-40.0,-40.0,-40.0,0.0,0.0,-40.0,-40.0)`
- **この実行で確認できたこと（rev5 本命の実機動作）**:
  - ブタ: デフォルト ON で pitch 振れ、fall_distance・Y 変位（≤0.25）・Health 劣化なしのゲートを両実行とも通過。
  - 無敵村人: pitch 不変を通過。
  - 立ちテイム済みオオカミ: pitch 振れを通過。
  - **名前付き村人: pitch 振れを通過**（`named villager did not headbang` は再発せず。改訂5 の `setRotation` 直接適用＋凍結が実機で機能）。
  - 座り猫ゲートは名前付き村人チェックの後にあるため、名前付き村人の pitch 振れを確認した直後に失敗している。

## 座り猫 -40° の原因（プラグインは猫を触っていない）
- Paper 26.2 サーバー jar の javap 解析:
  - `net.minecraft.world.entity.animal.feline.Cat.registerGoals()` に `LookAtPlayerGoal(this, Player.class, 10.0f)` がある。**座り猫も 10 ブロック以内のプレイヤーを見る**（座りは移動を止めるが LookAt は止まらない）。
  - 召喚位置の猫は BOT1 の約 1 ブロック横、BOT1 の目線は猫の目より約 1.27 上。見上げる角度は約 52° だが、Minecraft の頭 pitch 上限（`getMaxHeadXRot()` 既定 40°）で **-40°** に張り付く。
  - 猫の `RandomLookAroundGoal` は `LookControl.setLookAt(x, getEyeY(), z)`（pitch 0°）を使うため、プレイヤーを見ていない間は 0°。よって「0° と -40° の往復」は自然な注視行動。
- B-260 ヘドバンの SMALL グループ（CAT）の pitch 範囲: onBeat で正（下向きノッド、26+14×energy に amp 1.10 を掛け最大 +40 クランプ、calm でも +25 以上）、offBeat で負（-24×1.10×1.20 = 最大 -31.68°、クランプ -40° には到達しない）。**負の -40.0° はヘドバンでは原理的に出ず、観測された 0/-40 はすべて自然な見上げ**。ヘドバンされていれば正の下向き pitch（>1°）がサンプルに現れるはず。
- したがって旧ゲート `Math.abs(p) > 1` が自然な見上げ -40° を「触られた」と誤判定していた。プラグインの座り除外（`Sittable.isSitting()`）は正しく機能している（`toCandidate` の `sittingTameable` が true、`isEligible` で除外）。

## 対応
- L4 シナリオ修正（新規セッション `ses_d73bd5f72ffeAufVxx21zg9I3k`）を委譲: 猫ゲートを「正の pitch（下向きノッド）> 1° が1つでもあれば失敗」に変更し、負の自然な見上げ（-40° 含む）を許容。コメント・成功ノートを実態に合わせ更新。召喚位置・プレイヤー位置・他ゲート・NoAI 検証・タイムアウトは不変。
- 修正後に独立再パトロール（シナリオ差分）と `node --check` を行い、ライブ 2 連続再実行へ進む。
