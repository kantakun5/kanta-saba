# B-260 実クライアント `jukebox-v2` attempt3 失敗解析（2026-12-19）

- 実行: `res-7dddc8d1c57c`（slot-2、14:02:29〜14:47:29 予約、実実行 14:02:49〜14:04:17）、`FuguJukebox.jar` SHA `F9DD3A…`、slot-2 一時 `mode: standalone`（実行後元 SHA `989BD8F4…` へ復元一致）、`FUGU_BOT_FRAMES_DIR=frames-run1`。
- 証跡: `distribution/spikes/evidence/real-client/20261219-140249-slot-2-p40908-jukebox-v2/`、ログ `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-attempt3.log`
- 結果: `reportPass=False`、CUT04 gates failed (10)。`cut04-pertick.json` は有効 JSON（segments=6）。環境復元正常。
- **改善確認**:
  - ホスト BOT 制御ファイル方式が動作: host log に `jukebox-host headbang off applied from control file` → `[Jukebox] モブヘドバンを OFF にしました`、ack により baseline 開始。BASELINE_OFF の pig_a pitch=0。
  - ON 区間でプラグインのヘドバン pitch 動作（pig_a ON_CALM 26.7°、ON_HYPE 49.5°等）、OFF 区間で停止（pig_a OFF_CALM/HYPE 0）。
- **残る失敗（10件）**:
  1. `settle after OFF_CALM / OFF_HYPE`（confined mobs の yaw が baseline ±10° に戻らない）
  2. `pig_a bodyYaw drift ON_CALM=142.97 (>5)`、`pig_b bodyYaw drift ON_CALM=28.59 (>5)`、`zombie bodyYaw drift ON_CALM=12.19 (>5)`
  3. `pig_b OFF_HYPE pitchAmp=9.84`、`zombie OFF_CALM pitchAmp=12.66`・`OFF_HYPE=14.06`、`spider OFF_CALM/HYPE pitchAmp=9.84`（OFF 区間の pitch 振れ）
- **原因分析**:
  - クライアント見学位置 (9999.5,150,9996.5)・ホスト位置 (10007.1,150,10002.5) がアリーナのモブのバニラ `LookAtPlayerGoal` 射程内（Pig 6.0、Wolf 8.0、Cat 10.0 等）。OFF 区間の pig_b 9.84° はプレイヤー見上げ角度 -9.8° と一致し、ON 区間の head/body 回転にもバニラの注視・AI が混入。
  - 各セグメント開始直後（コマンド送信直後）のクライアント補間/LookControl クールダウン残差がサンプルに混入（例: zombie OFF_CALM tick0-4 の 1.875→-12.656→-8.438→-4.219→0 を amplitudeOf が 12.656 と誤検出）。
  - ON_CALM の体 yaw ドリフトがプラグイン yaw 適用由来か、プレイヤー近接・遷移由来かは隔離後に再実測が必要。悪化時は計画書 §3.5 のフォールバック（yaw 振幅 0）を検討。
- **対応**: ClientBot へ (1) CUT04 観測中はクライアントを (9990.5,150,9990.5)、ホストを (10010.5,150,10010.5) へ待避し、撮影前にクライアントだけ元の見学位置へ戻す・CUT04_RESTORE でホストを元位置へ戻す、(2) 各セグメントのコマンド送信後に 10 tick の遷移待ちを入れてから 60 tick 観測（startEpochMs は待機後）を委託。ゲート値は不変。次回 attempt4 は slot-3 予約 `res-edec841db4d7`（14:23:38〜14:43:38）。
