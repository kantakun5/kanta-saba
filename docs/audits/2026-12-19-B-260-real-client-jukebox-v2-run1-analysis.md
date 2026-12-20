# B-260 実クライアント `jukebox-v2` 実行1回目 失敗解析（2026-12-19）

## 実行条件
- 予約 `res-4958e47f1645`（slot-3、13:04〜13:24）、コマンド `real-client-test.ps1 -Scenario jukebox-v2 -TimeoutSec 420 -Owner ses_d76648e23ffeNobX5enamhEjoy -ReservationId res-4958e47f1645 -Target auto`
- 検証スロット: `slot-3`、`FuguJukebox.jar` SHA-256 `F9DD3A…`（rev5）、`plugins/FuguJukebox/config.yml` は一時 `mode: "standalone"`（元 SHA `98BE1186…` を退避、後日復元予定）
- 証跡: `distribution/spikes/evidence/real-client/20261219-130415-slot-3-p39260-jukebox-v2/`、ログ `docs/audits/2026-12-19-B-260-real-client-jukebox-v2-run1.log`
- 環境復元: `properties`/`ops.json` 一致、`JUKEBOX_CLEANUP ok restored=9 removed=8`、lease 解放（正常）。

## 結果: FAIL（CUT04 ハーネス不具合 2 件。プラグイン本体の不具合ではない）
- `client exit=0 reportPass=False screenshots=4 fuguErrors=0`、Step 01〜03 PASS、CUT04_EVALUATE で 22 ゲート失敗。
- 失敗内容: OFF 区間（BASELINE_OFF/OFF_CALM/OFF_HYPE）でも豚・ゾンビ・クモ等の pitch が 25〜45° 振れ、ON_CALM の body yaw drift が 60〜86°（pig_a 83.4、pig_b 86.3、zombie 60.9、wolf 201.6）、波形ゲートも失敗。
- 証跡の `cut04-pertick.csv` で pig_a を確認すると、BASELINE_OFF から xRot が -9.8〜+33.8 で振れ、ON_CALM で yBodyRot が -180→-263° と回転し続けていた（headbang が全セグメントで有効）。

## 原因 1: ホスト BOT（fugubot2）のヘドバン設定が CUT04 中も ON のまま
- 実クライアント構成ではホスト BOT `fugubot2` が別ジュークボックス（10004,150,10002）で `HOST_TRACK_ID` の自セッションを常時再生しており（`JukeboxHostBotScenario.KEEP_ALIVE`）、アリーナ（10001..10008, 9994..9998）から 24m 以内にある。
- プラグインのヘドバン適合はセッション所有者の `mobHeadbangEnabled` を参照する。CUT04 はクライアント BOT `fugubot1` の `/jb headbang off/on` だけを切り替えていたため、ホスト所有セッションの設定（既定 ON）が常に有効で、**OFF 区間でもホストセッションがアリーナのモブをヘドバンさせ続けた**。2 セッションが同時にモブを選ぶことで波形・相関・体 yaw 指標も汚染された。
- 修正（ClientBot 委託）: `tickCut04BuildCells` でクライアント自身の OFF に加えて `execute as fugubot2 run jukebox headbang off` を送り、CUT04 期間中はホスト設定を OFF に固定。ON 区間（ON_CALM/ON_CALM2/ON_HYPE）はクライアント所有のプローブセッション（trk_v2cut04）のみを ON にする。`tickCut04Restore` でクライアント・ホスト双方を ON に戻す。ホストセッション自体は CUT05 の同期聴取用に停止しない。

## 原因 2: `cut04-pertick.json` が不正 JSON
- `JukeboxV2BotScenario.writeCut04Evidence` のセグメントループ末尾が `json.append("}")` のみで、`"mobs":{...}` を閉じた後に対応するセグメントオブジェクトの `}` が不足していた（ファイルは `...}]},{"segment":"ON_CALM"...` となり JSON パース不能）。`cut04-pertick.csv` は有効。
- 修正（ClientBot 委託）: セグメント終端を `json.append("}}")` に修正。

## 次の手順
1. ClientBot 修正（`JukeboxV2BotScenario.java`）→ `compileClientBotJava`。
2. 独立パトロール（ClientBot 差分の確認、P0/P1=0）。
3. 実クライアント `jukebox-v2 -TimeoutSec 420` を CUT04 で再実行し、ホスト隔離後の ON/OFF 対照・体 yaw ドリフトを実測する。体 yaw ドリフトが計画書 §3.5 の基準（<=5°）を超える場合は、計画書に定めたフォールバック（yaw 振幅 0 へ差し戻し）を検討する。
4. 2 回連続 PASS 後、証跡（スクリーンショット・per-tick CSV/JSON・Animated WebP・`/jb headbang status`・実効 config）を `docs/audits/2026-12-19-B-260-evidence-shots/` へ保存。
