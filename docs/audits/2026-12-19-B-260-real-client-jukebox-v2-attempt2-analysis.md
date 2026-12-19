# B-260 実クライアント `jukebox-v2` attempt2 失敗解析（2026-12-19）

- 実行: `res-d68b6bdab503`（slot-3、13:09〜13:29 予約、実実行 13:09:32〜13:11:10）、`FuguJukebox.jar` SHA `F9DD3A…`（rev5）、slot-3 一時 `mode: standalone`、`FUGU_BOT_FRAMES_DIR=docs/audits/2026-12-19-B-260-evidence-shots/frames-run1`・FPS20。
- 証跡: `distribution/spikes/evidence/real-client/20261219-130932-slot-3-p42624-jukebox-v2/`、ログ `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt2.log`
- 結果: `reportPass=False`、CUT04 gates failed (19)。ただし **`cut04-pertick.json` は有効 JSON（segments=6）** になり括弧修正は成功。環境復元（properties/ops 一致、JUKEBOX_CLEANUP ok）正常。
- 失敗内容: OFF 区間（BASELINE_OFF / OFF_CALM / OFF_HYPE）でもモブがヘドバンされ続けた（pig_a OFF_CALM pitchAmp=26.25、OFF_HYPE=36.56、zombie 29.53/30.94、spider 11.25/26.72 等）。pig_b bodyYaw drift ON_CALM=95.94、zombie 12.66。
- **原因**: `execute as fugubot2 run jukebox headbang off` はサーバーログにコマンド発行が記録されたが、**Paper 26.2 の Bukkit プラグインコマンドは `/execute as` でも元の CommandSender（fugubot1）のまま `JukeboxCommand` に渡り**、ホスト fugubot2 の設定は変わらなかった。証跡: `host-client.stdout.log` に OFF メッセージが無く、`client.stdout.log` に余分な OFF メッセージが出ている。ホスト所有セッションが常時 ON のままアリーナを動かし続けた。
- **対応**: ホスト BOT 自身に制御ファイルを読ませて `jb headbang off/on` を実行させる方式へ変更を委譲（`host-headbang-control.txt` / `host-headbang-ack.txt` を共有 outDir に置く。ack はコマンド送信後 10 tick 待って書き込み、クライアントは ack=`off` を待って BASELINE_OFF 開始。CUT04_RESTORE と失敗時 cleanup の両方で control=`on` 復元）。
- ホスト隔離後の実測で、`BodyRotationControl` による headbang yaw offset の体 yaw 回転が残るか（ON 区間の body drift <=5° ゲート）を確認する。基準超過時は計画書 §3.5 のフォールバック（yaw 振幅 0）を検討する。
