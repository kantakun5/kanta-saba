# B-260 実クライアント `jukebox-v2` attempt6〜9 調査解析（2026-12-19）

## attempt6（slot-2, 20261219-144357）: CUT04〜CUT11 PASS、CUT12 FAIL
- CUT04 全ゲート PASS（狼 Owner=ホスト BOT・wave 村人ペア `villager`/`villager_b` で `waveBestLagCalmTicks=-1 corr=0.5839`、`waveBestLagHypeTicks=0 corr=0.5213`、settle pitch PASS、`waveUuidNbtApplied=true`）。
- CUT05〜CUT11（同期 3D/2D、UI タブ 4 種、サウンドスライダー）すべて PASS（スクリーンショット 11 枚、fuguErrors=0）。
- CUT12 FAIL: `TAB roster missing both players/covers (size=1, self=true, host=false, coversReady=true)`。ホスト BOT が 14:45:32 以降 30 tick 毎に `/jb play` を再送していた。

## attempt7（slot-2, 20261219-145017）: 診断ログで原因候補を特定
- HostBot の `findOwnPlacedSession()` が null になり、`JukeboxClientMod.state().sessions()` が **size=0** のまま。パック spawn 記録 `[14:51:31] [FuguMobBridge] crazy pack spawned n=7 near=fugubot2 clusterSize=2` の約 12 秒後にホストがセッション喪失。

## attempt8（slot-2, 20261219-145418）: Client 状態クリア経路の診断
- `JukeboxClientState` 一時ログ: ホストが `SESSION_STOP` を受信して自セッションを削除。`onLevelChange`/`onDisconnect` ではない。CUT04 `own=null` で早期失敗。
- 同期してホストが respawn（死亡→スポーン地点へ移動）したと見られる挙動（チャンク再読込・帯域外セッション）。

## attempt9（slot-2, 20261219-145749）: サーバー側スタック診断で確定
- `[14:58:57]` ホストクライアントチャット: 「オオカミは… ゾンビ ❤ 29/30の[イカれ剣]で殺害された」「狼が倒れた。魂の控えに保護されました」（`FuguMobBridge` crazy mob の装備名 `イカれ剣`、`FuguPlayerUx` のペット保護）。
- 同 14:58:57 を境に CUT04 wolf サンプルが欠落（OFF_CALM 39/60、以降 0）し、`settle after OFF_HYPE` 失敗。
- サーバー側 `PlaybackManager.stopSession` スタックには該当なし。`sendSessionStop` がホストへ 2 件（ホスト自身のセッション・クライアントセッション）送られており、ホストが「範囲外（死亡 respawn で離脱）または hello 状態喪失」で listener から外れた挙動と一致。
- `CrazyPackSpawner` は `FuguMobBridge` `enabled: true` かつ `pack-spawn.enabled: true` で、2 人以上・60 秒周期・cluster 中心から 18〜32 blocks に 4〜7 体の強化モブ（`イカれ剣` 等）を spawn する（attempt6: 14:45:10 n=4、attempt7: 14:51:31 n=7）。さらに CUT04 の `time set midnight` により暗所で自然敵（8% で crazy 化）も湧き、attempt9 では狼が犠牲になった。attempt6/7 ではホストが respawn させられ、セッション/hello 状態が壊れて TAB roster 欠落・`/jb play` 再送ループに至った。

## 対策（改訂8 予定）
1. **検証スロット一時設定**: 実行前に slot-2 の `plugins/FuguMobBridge/config.yml` の `enabled` を `true`→`false` に一時変更（バックアップ＋終了後 SHA-256 一致復元）。これで crazy 化・pack-spawn を停止（本番設定・コードは変更しない）。
2. **ハーネス**: CUT04 中のみ `gamerule doMobSpawning false` を適用し、元値を `time query`/`gamerule doDaylightCycle` と同様に退避して `restoreCut04World` で復元。CUT04 セル構築・召喚直前に残存敵（`@e[tag=fugu_crazy_mob]` と敵対モブ種別）を kill してクリーンな観測環境を保証。
3. 一時診断ログ（HostBot / JukeboxClientState / プラグイン）は全て revert 済み（`651e7e0c`, `989537b4`, `b502df5c`）。クリーン JAR で再検証する。
