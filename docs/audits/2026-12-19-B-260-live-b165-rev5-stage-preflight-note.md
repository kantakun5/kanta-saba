# B-260 改訂5 ライブ検証 ステージ失敗と手動 JAR 配備の記録（2026-12-19）

## 1. `live-test.ps1 -Stage` の失敗（10:56:50〜10:58:40 JST）
- 予約 `res-14a97b9bcb32`（slot-2、10:56:45〜11:26:45）で `live-test.ps1 -Stage` を実行。
- ビルド本体（`BUILD SUCCESSFUL in 1m 34s`、`fugu-jukebox:jar` 含む）は成功したが、ターゲットへ書く前のローカル preflight（一時ディレクトリ検証）で失敗:
  - `FAIL LOCAL_HASH fugu-core-plugin: expected 62b896b58af9df66e0667b34fc39e1a380e84c98cc34c3fc8cd459c486ff6013 got f9425dc4046c1613f4aba4199931383654c1258bd15579d9e2f3362076701118`
  - `ERROR: preflight failed … aborting stage (target untouched)` / `COORD released leaseId=lease-0833eca9c24c` / `EXIT 1`
- 原因: 当ブランチのベース `8c95c460` は main より古く、`distribution/manifests/platform-s0-s3.json` の `fugu-core-plugin` ピン値（`62b…`）がこのベースでビルドされる `FuguCore-0.1.0-S3.jar`（`F9425D…`、サイズ 18,243,284）と一致しない。main 側では後続コミット `9d27f0aa` でピン値が更新済み（`d249…`）。本バッチは `fugu-core-plugin` を変更していないため、ブランチ側で manifest を書換えることはしない。
- ログ: `docs/audits/2026-12-19-B-260-live-b165-rev5-run2-stage.log`。証跡: `distribution/spikes/evidence/s0-preflight-stage-43536/preflight-local.json`。target は未変更。

## 2. 当面の配備方法（検証スロット限定）
- 本バッチの変更は `fugu-jukebox` のみで、プラグイン JAR は自己完結（`dev/fugu/jukebox/core/*` 79 クラスを含み `dev/fugu/core/*` 非依存、softdepend: FuguCore 等）。
- ローカルビルド JAR: `FuguJukebox-0.1.0-JUKEBOX.jar`、1,066,559 bytes、SHA-256 `F9DD3A8F1E29B300434DF534E2B5A39340A1C9AD7903118EEEBDCBB90FB7D595`（`%LOCALAPPDATA%\Temp\fugu-build\b260-jukebox-mob-headban-98ef3498\fugu-jukebox\libs\`）。
- 予約した検証スロット（slot-3 / slot-2）が空き、対象サーバープロセス停止を確認したうえで、**`FuguJukebox.jar` のみ**を `plugins\FuguJukebox.jar` へコピーし、SHA-256 一致を確認してから `live-test.ps1`（`-Stage` なし）を実行する。他プラグイン JAR・FuguCore・サーバー設定・本番には触れない。
- 実行ごとに配備直後の JAR SHA をログへ記録し、`frozenVillagers`/`applyHeadbangStep` を含む rev5 ビルドであることを担保する。

## 3. 予約（JST）
- 実行1: `slot-3` `res-3d7f3f5fb5be` 11:50:08〜12:30:08（40 分）
- 実行2: `slot-2` `res-a47079cde84d` 11:56:45〜12:41:45（45 分）
- 背景スクリプト `%LOCALAPPDATA%\Temp\opencode\b260-rev5-live-runs.ps1` で 11:50:20 に slot-3 へ配備・実行1、11:57:05 以降に slot-2 へ配備・実行2 を順次実行。
