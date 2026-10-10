# T — エージェントが回す検証ライブテスト

状態: **CLOSED**（2026-10-10）  
実装は **このファイルを渡した別チャット / サブエージェント** で行う。  
進捗正本: [STATUS.md](../STATUS.md)

| | パス |
|--|------|
| 検証 | `C:\Users\12100f\Desktop\26.2`（**このバッチの対象はここだけ**） |
| 本番 | `C:\Users\12100f\Desktop\26.2 - コピー`（**触らない。スクリプトも拒否する**） |
| リポジトリ | `C:\Users\12100f\Desktop\じさく` |
| JDK | `C:\fugu-work\tools\jdk-25` |

人が検証サーバーに入って確かめていた作業を、エージェントが自分で回せるようにする。検証 Paper を起動し、RCON でコンソール操作し、mineflayer ボットを参加させ、ログとボットの状態で PASS / FAIL を出す。終わったら検証サーバーの設定を元に戻す。

このバッチでは **仕組みと最小スモーク 1 本だけ** を作る。ハントの未確認分は次バッチ（`T-HUNT-VERIFY`）、オークションは B-056。

## ゴール

1. `distribution/scripts/live-test.ps1 -Scenario <名前>` 1 発で、検証の起動 → シナリオ → 停止 → 設定復元まで終わる。終了コード 0 = PASS。
2. ボットは mineflayer（26.1 として参加）。検証には実行中だけ ViaVersion + ViaBackwards を置く。
3. シナリオは `distribution/live-test/scenarios/*.mjs`。RCON とボット操作とログ待ちを小さな helper で書ける。
4. 結果を `distribution/spikes/evidence/live-test/<日時>-<シナリオ>.json` に残す（ステップごとの PASS / FAIL、所要時間、新規 ERROR 行）。
5. 最小スモーク `smoke` が通る。

## 非ゴール

- ハントのシナリオ（次バッチ）、オークション（B-056）
- プラグイン本体のコード変更（Fugu 側にテスト用コマンドを足すのも次バッチ以降で個別判断）
- 本番 `26.2 - コピー` への何か
- 26.1 Paper の別テストサーバーを立てる（Via が駄目だったときの代案。ユーザー判断）
- 見た目（アニメ、T ポーズ、パーティクル）の自動判定
- CI 化、常駐化
- プレイヤー DB、`bags.yml`、本番 world

## ロックした判断

| 項目 | 判断 |
|------|------|
| 対象 | `-Target` 既定は検証。パスに `コピー` を含む、または `26.2 - ` で始まる Target は **即エラー** |
| ボット | `mineflayer@4.39.0` / `minecraft-protocol@1.68.0`。`version: '26.1'`, `auth: 'offline'`, `disableChatSigning: true` |
| Via | **ViaVersion 5.12.1 / ViaBackwards 5.12.1 の GitHub release jar**。SHA-256 を照合してから使う（下表）。`distribution/artifacts/`（gitignore 済み）に置き、`artifacts.lock.json` に `bomParticipation: "TEST_ONLY"` で記録。本番 BOM・stage スクリプトには入れない |
| 一時設定 | 実行中だけ `server.properties` を `online-mode=false` / `server-ip=127.0.0.1` / `enforce-secure-profile=false` / `enable-rcon=true` / `rcon.password=<毎回ランダム>` / `rcon.port=25575` に。**元ファイルを丸ごと退避し、終了時にバイト一致で戻す** |
| 外部公開 | `server-ip=127.0.0.1` で LAN / playit から入れない状態でしか offline-mode にしない。playit 等が検証ポート 1123 を向いていたら中止 |
| 後始末 | `try/finally` で必ず: Paper 停止（RCON `stop` → 60 秒待って残っていれば kill）、Via jar 削除、`server.properties` 復元、ボットに付けた op / 権限を外す |
| 途中死 | 開始時に検証ルートへ `.fugu-live-test-active`（退避先パスと PID）を書く。次回起動時にこれがあれば **先に復元してから** 進む |
| 起動中拒否 | 検証の Paper が既に動いている（`world/session.lock` が握られている、またはポート 1123 が LISTEN）なら中止。勝手に止めない |
| ボット名 | `fugubot1`〜。op が必要なシナリオは RCON で付けて finally で外す。既存 `ops.json` の人間の名前は使わない |
| 起動 | `java -Xms1G -Xmx2G -jar paper.jar --nogui` を子プロセスで。stdout は evidence 横のログへ。`start.bat` は使わない（knt5 起動と `pause` があるため） |
| stage | 既定ではしない。`-Stage` のときだけ、起動前に `stage-prod-26.2.ps1 -Target <検証> -StageNext` を呼ぶ（`-StageNext` を付け忘れると Next jar が消えるため固定で付ける） |
| ERROR 判定 | 実行中に `latest.log` に増えた `ERROR` / `SEVERE` / `Exception` 行を数えて evidence に出す。Fugu プラグイン・Via 由来の新規 ERROR があれば FAIL |
| 時間 | `smoke` は 5 分以内。全ステップにタイムアウト |
| Node | 既存 Node v24。`distribution/live-test/package.json` + lock を commit。`node_modules/` は gitignore |

Via jar（2026-10-08 リリース）:

| jar | URL | SHA-256 |
|-----|-----|---------|
| ViaVersion-5.12.1.jar | https://github.com/ViaVersion/ViaVersion/releases/download/5.12.1/ViaVersion-5.12.1.jar | `b8033807e7182c35003a45962352dd642c1e91880ca281da3a43cb6f481a95a2` |
| ViaBackwards-5.12.1.jar | https://github.com/ViaVersion/ViaBackwards/releases/download/5.12.1/ViaBackwards-5.12.1.jar | `29d94d3a26c85c8a327574b2322db4078992ae457f0173325431a12aac384911` |

SHA が合わなければ **止まって報告**（Hangar 版は別ハッシュなので混ぜない）。

## 既知のリスク

- PacketEvents と Via の Netty 順序（ViaVersion #5012 / #5022）。検証に PacketEvents があるなら smoke で起動ログを見る
- BetterModel のメタデータが Via 変換で崩れる（BetterModel #445）。ハントの見た目はボットでは判定しないので、例外が出ないことだけ見る
- 26.1 → 26.2 の Via 変換で mineflayer が落ちる可能性。**ボットが参加できなければ、代案（26.1 テストサーバー等）に勝手に進まず止まって報告**

## 手順

1. **Via jar 取得** — 上表の URL から `distribution/artifacts/` へ。SHA-256 照合。`artifacts.lock.json` に TEST_ONLY で 2 件追記
2. **Node 側** — `distribution/live-test/`
   - `package.json`（mineflayer / minecraft-protocol を固定版、RCON クライアントは小さい依存か自作）
   - `lib/rcon.mjs` / `lib/bots.mjs`（参加・チャット送信・受信メッセージ待ち・体力 / effect 取得）/ `lib/log.mjs`（`latest.log` を tail して正規表現待ち）/ `lib/report.mjs`（evidence JSON）
   - `run.mjs <scenario>`：環境変数で RCON パスワード・ポート・ログパスを受け取る
3. **PowerShell 側** — `distribution/scripts/live-test.ps1`
   - 引数: `-Scenario`（必須）、`-Target`（既定 検証）、`-Stage`、`-KeepServer`（デバッグ用: 停止せず復元もしない。evidence に明記）
   - 順序: 途中死の復元 → 本番拒否 / 起動中拒否 / playit 確認 → （`-Stage`）→ 退避 + 一時設定 + Via 配置 → Paper 起動 → `Done (` 待ち → `node run.mjs` → finally 後始末
4. **smoke シナリオ** — `scenarios/smoke.mjs`
   1. RCON `list` が返る
   2. `fugubot1` と `fugubot2` が参加し、ログに join が出る
   3. `fugubot1` がチャット → `fugubot2` が受信、ログにも出る
   4. `fugubot1` が `/fugu balance` → 返信を受信
   5. RCON `op fugubot1` → `fugubot1` が `/hunt` などで OP 専用の返事を受ける → finally で `deop`
   6. 新規 ERROR 行が 0（Fugu / Via 由来）
5. **後始末テスト** — `-Scenario smoke` を 2 回連続で回して両方 PASS。途中で Ctrl+C 相当（`run.mjs` を kill）した後の次回実行で、先に復元されることを確認
6. **書類** — `docs/ops/LIVE-TEST.md`（使い方・シナリオの書き方・後始末の保証・Via リスク）。この計画書 CLOSED、STATUS 更新

## 完了条件

- [x] `live-test.ps1 -Scenario smoke` が終了コード 0、evidence JSON が残る
- [x] 実行後 `server.properties` が実行前とバイト一致、`plugins\` に Via jar が無い、`ops.json` が実行前と一致
- [x] 本番パスを Target にすると即エラー
- [x] 検証 Paper が起動中だと中止（止めない）
- [x] 途中で kill した次の実行で、先に復元される
- [x] Via jar の SHA-256 が上表と一致し、lock に TEST_ONLY で記録
- [x] `docs/ops/LIVE-TEST.md` があり、計画書 CLOSED、STATUS 一致
- [x] 本番未変更。プレイヤー DB 未コピー

## 実装チャットへの依頼文

```text
docs/batches/T-LIVE-HARNESS.md に従って、検証サーバー用のライブテスト基盤を作って。
対象は検証 C:\Users\12100f\Desktop\26.2 だけ。本番 26.2 - コピー は触らない、スクリプトでも拒否する。
プラグイン本体のコードは変えない。ハントやオークションのシナリオは作らない（smoke だけ）。
server.properties は退避してバイト一致で戻す。Via jar は SHA-256 を照合する。ボットが参加できない・SHA が合わない・検証が起動中、のどれかなら止まって報告。
終わったら smoke を 2 回 PASS させ、docs/ops/LIVE-TEST.md を書き、計画書を CLOSED、STATUS を更新して。
```

## 実施（2026-10-10）

smoke を 2 回連続で PASS（終了コード 0）。途中でハーネスを kill した次の実行は `RESTORE previous live-test before continuing` のあと PASS。手順は [ops/LIVE-TEST.md](../ops/LIVE-TEST.md)。

`server.properties` SHA-256 は実行前後とも `c7f2f0ac16c18c370256c26538e777d25782d533ea91a32e8dd752b15512ca27`。`ops.json` は `b61550b259a04721955078ef551c50e05c3e029b7e7b617465c81c71796f287a`。Via jar は実行後に無い。

計画からの補足:

- 本番拒否は復元より前。本番パスではファイルを開かない
- `Done (` は今回の起動で増えたログだけを見る（古い `latest.log` に同じ文字列がある）
- ポートの LISTEN 判定は netstat と、127.0.0.1 への bind 試行
- `ops.json` は RCON `deop` に加え、実行前のバイトで戻す（Paper が書き直しても一致させる）
