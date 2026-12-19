# B-260 実クライアント `jukebox-v2` attempt10 解析（2026-12-19） — CUT12 失敗の真因（CUT04 床穴）

- 実行: slot-2（`res-a9dfdb1bbf97`, 15:04:48〜15:06:33）、JAR SHA `8F370356…`（診断ログ revert 済みクリーン）、FuguMobBridge `enabled:false` 一時設定（復元 SHA `A0B251FA…` 一致）、slot-2 `mode: standalone`（復元 SHA `989BD8F4…` 一致）。
- 証跡: `distribution/spikes/evidence/real-client/20261219-150450-slot-2-p45200-jukebox-v2/`、ログ `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt10.log`
- 結果: CUT01〜CUT11 全 PASS（スクリーンショット 11 枚、fuguErrors=0）。CUT04 も全ゲート PASS（`waveBestLagCalmTicks=-2 corr=0.4989`、`waveBestLagHypeTicks=0 corr=0.6073`、`waveUuidNbtApplied=true`、`originalMobSpawning=true`、`settleCalm/Hype=true`）。CUT12 のみ FAIL: `TAB roster missing both players (size=1, self=true, host=false, coversReady=true)`。

## 原因（確定）: `clearCut04Cells` が y149 の床を air に変えて穴を開け、ホスト BOT が落下死→respawn していた

1. `clearCut04Cells` 先頭の 2 コマンド:
   - `fill 10003 149 9992 10008 149 10003 minecraft:air`
   - `fill 9996 149 9992 10002 149 9993 minecraft:air`
2. `real-client-test.ps1` の準備は `fill 9990 149 9990 10010 149 10010 minecraft:stone` でアリーナ全体に床を敷いており、`tickCut04BuildCells` も `fill 9996 149 9992 10008 149 10003 minecraft:stone` を敷いている。しかし CUT04 終了時の上記 air fill が床を消す。
3. `CUT04_RESTORE` がホスト BOT を `CUT04_HOST_ORIGINAL_TP = (10007.1,150,10002.5)` へ戻す。足元ブロック `(10007,149,10002)` は上記 air 範囲内 → 床が無く落下。ホストは死亡・respawn（world spawn へ移動）し、クライアントの `JukeboxClientMod.state().sessions()` が level reload で消える（attempt10 host ログ 15:06:21 `Loaded 28 advancements`、attempt6 14:45:31 も同様）。
4. ホストは respawn でジュークボックスから遠く（>48 blocks）離れるため、サーバー `syncListenersForSession` の deprecated 判定で `sendSessionStop`（attempt9 サーバー診断と一致）、`TAB_ROSTER` の対象からも外れる（rebuildRoster は範囲/hello 条件）。ホスト BOT は `findOwnPlacedSession()==null` で `/jb play` を 30 tick 毎に再送するが、遠方のため SESSION_UPSERT が届かずループする。
5. CUT04 開始直後（attempt10 15:05:44）にも同様のホスト落下/respawn が発生していた（前回 attempt9 の cleanup が既に床を消していたため、HostBot PREPARE_ARENA の `tp 10007.1 150 10002.5` 直後に落下）。CUT04_BUILD の拡張床 stone fill で一時的に床が戻り、CUT04 中は安定、CUT04_RESTORE の tp で再び穴に落ちる。
6. 追加対策（FuguMobBridge 一時 disabled・`doMobSpawning false`・残存敵掃除）は attempt9 の狼殺害（自然湧き crazy zombie の「イカれ剣」）対策として有効で、attempt10 では CUT04 中の死亡は発生しなかった。

## 修正（改訂9 予定）
- `clearCut04Cells` から y149 を air にする 2 コマンドを削除し、施工済みの床 stone を維持する（セル壁・屋根の air fill は維持）。これにより `CUT04_RESTORE` のホスト位置・CUT05〜CUT13 の足場が壊れない。
- 本番コード・他モジュールは非変更（ClientBot 検証シナリオのみのバグ）。
