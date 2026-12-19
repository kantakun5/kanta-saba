# B-260 実装レーン L4 修正報告（パトロール④ D2 FAIL 対応）

- 実施日: 2026-12-19
- 担当: `ember-max`（L4 担当セッション `ses_d75c50408ffdMvMFtRLiu4Xi0X` の続き）
- 変更ファイル（2件のみ・seed は今回変更なし）: `distribution/live-test/scenarios/b165-jukebox-sync.mjs`、`fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/JukeboxV2BotScenario.java`

## P1 修正（settings.json 永続化フラッシュとの競合）
- `waitForHeadbangSetting(expected, label)` を追加し、OFF/ON のチャット応答直後の単発読み取りを廃止。**200ms 間隔・最大35回（約7秒）ポーリング**してファイル値が期待値（OFF=false / ON=true）になるまで待ってから判定。
- ディスク書き込みは非同期 100 tick（5秒）周期のため、1周期＋余裕を覆う。
- null（不在/未読/壊れ）の扱い: ポーリング後も null なら素通しせず「settings persistence unverifiable」として Step を失敗させる。値不一致のまま期限切れの場合も失敗（最終値を明示）。
- タイムアウト関係: 最悪 OFF/ON 合計約14秒の追加待ち。Step 7 上限 240s に対し、コマンド間隔（11s×4）＋サンプリング等を含めても試算 90〜120s 程度で収まる見込み。

## P2 修正
1. **クモの stationary 前提崩れ**: `Cut04MobSpec` に `confined`（1×1セル拘束）を新設し判定軸を分離。クモは `stationary=true`（pitch 絶対ゲート維持）かつ `confined=false`（3×3セル内を最大約1.1m徘徊可能）として、**Pos・bodyDrift は OFF 相対判定、settle は pitch のみ**に変更。絶対ゲート（Pos <=0.5 / drift <=5° / yaw settle ±10°）は1×1拘束個体（ブタ/ゾンビ）のみに根拠付きで残し、根拠文を report の `cellGateNote` と各個体の `stationary/confined` フラグに記録。
2. **歩行個体の yaw ゲート残存**: yaw 振幅/分散の ON>OFF ゲートは `confined` 個体のみに限定し、非拘束個体（オオカミ/村人/クモ）は**生値記録のみ**に変更。pitch の相対判定（歩行個体）と絶対判定（静止個体）は維持。報告文言と実態を一致させた。
3. **cleanup の拡張床復元**（任意・実施）: `clearCut04Cells` で B-260 追加分の床ストリップ（x10003–10008 / z9992–9993）を fill air で戻す。

## 確認結果
- `node --check b165-jukebox-sync.mjs`: exit 0
- `node --check jukebox-v2-seed.mjs`: exit 0
- `:fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon`: **BUILD SUCCESSFUL**（表示される Exit code 1 は javac 注記の stderr に対する PowerShell ノイズでビルド成否とは無関係）
- 指揮官再確認（最終）: `:fugu-jukebox:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon` → BUILD SUCCESSFUL 49s、fugu-jukebox 165/165、fugu-companion-fabric 408/408、JAR 再生成 BOT_HITS=0（`docs/audits/2026-12-19-B-260-gradle-test-final.log`）。

## 未対応・残課題
- P3 の seed 除外時に過去 run の t3 メディア行が media-index に残る件は今回の必須範囲外（実害小・既存注記あり）のため未対応。
- BOT_HITS=0 記録・テスト件数入りログ・検証記録への `-TimeoutSec`/時刻フォールバック明記・4シナリオ回帰は docs/実行側（指揮官対応済み/実施予定）。
- 実機での CUT04（クモの徘徊量・各ゲートの当たり具合）と Step 7（永続化ポーリングの実測待ち時間）は未検証。ポーリング実測回数はライブ実行時の note で確認できる。
