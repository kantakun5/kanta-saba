# 検証ライブテスト

更新: 2026-10-10  
対象: **検証** `C:\Users\12100f\Desktop\26.2` だけ。本番 `C:\Users\12100f\Desktop\26.2 - コピー` はスクリプトが拒否する。  
プラグイン本体は触らない。手順の正本は [T-LIVE-HARNESS](../batches/T-LIVE-HARNESS.md)。

## 何をするか

`live-test.ps1 -Scenario <名前>` で、検証 Paper の起動、シナリオ、停止、設定の復元まで終わる。終了コード 0 が PASS。

ボットは mineflayer 4.39.0（プロトコル 26.1、offline、`disableChatSigning`）。実行中だけ ViaVersion 5.12.1 と ViaBackwards 5.12.1 を `plugins` に置く。終わったら jar は消す。

## 使い方

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 -Scenario smoke
```

| 引数 | 意味 |
|------|------|
| `-Scenario` | 必須。`distribution/live-test/scenarios/<名前>.mjs` |
| `-Target` | 既定は検証。パスに `コピー` を含む、またはどこかのフォルダ名が `26.2 - ` で始まる指定は終了コード 2。そのパスのファイルは開かない |
| `-Stage` | 起動前に `stage-prod-26.2.ps1 -Target <検証> -StageNext` を呼ぶ。通常の smoke では付けない |
| `-KeepServer` | デバッグ用。Paper を止めず、`server.properties` も Via jar も戻さない。evidence に `keepServer: true`。マーカーが残るので、次の通常実行が先に戻す |

Node は v24。`distribution/live-test/node_modules` が無ければ、その場で `npm ci` する。`node_modules/` は gitignore。

検証 Paper が既に動いている（`world/session.lock` を握っている、またはポート 1123 が LISTEN）ときは終了コード 2 で止まる。こちらからは止めない。

playit のログ、トンネル系プロセスのコマンド、Tailscale serve が検証ポートを向いていたら、offline-mode にせず止まる。2026-10-10 の確認では、playit の記録にある転送先は `127.0.0.1:25565` だけで、1123 は無かった。Tailscale serve も無かった。

## シナリオの書き方

`distribution/live-test/scenarios/<名前>.mjs`

```javascript
export async function run(ctx) {
  await ctx.step("名前", async () => {
    const reply = await ctx.rcon.command("list");
    return reply;
  }, 20_000);
}
```

使えるもの:

| helper | 用途 |
|--------|------|
| `ctx.step(name, fn, timeoutMs)` | 1 ステップ。タイムアウト必須のつもりで付ける |
| `ctx.rcon.command(text)` | RCON。パスワードはハーネスが渡す |
| `ctx.bots.join("fugubot1")` | 参加。`version: "26.1"`、`auth: "offline"`、`disableChatSigning: true` |
| `ctx.bots.waitMessage(bot, fn, ms)` | チャットかシステムメッセージを待つ |
| `ctx.bots.state(bot)` | `health` / `food` / `effects` |
| `ctx.log.waitFor(regex, ms)` | この実行で増えた `latest.log` を待つ |
| `ctx.sleep(ms)` | 待つ |
| `ctx.note(text)` | evidence の `notes` に残す |

ボット名は `fugubot1` のように `fugubot` + 数字だけ。`ops.json` にいる人の名前は使わない。OP が要る手順は RCON の `op` で付け、シナリオの `finally` で `deop` する。ハーネスも停止前に `fugubot1` と `fugubot2` を `deop` する。

`smoke` の OP 確認は `/hunt arena`（`here` は付けない）。OP には `/hunt arena here` が返り、アリーナ座標は変わらない。検証の `command-spam-threshold-seconds=10` のため、プレイヤーが打つコマンドのあいだは 11 秒空ける。

`smoke` 全体の上限は 5 分。シナリオが `budgetMs` を export していれば、そのミリ秒が上限になる。Paper の起動待ちはシナリオの外（最大 240 秒）。`Done (` は、今回の標準出力と、起動前より後ろに増えた `latest.log` だけを見る。

シナリオが `configSwaps` を export すると、起動前にそのファイルだけを退避して overlay を足し、終了時にバイト一致で戻す。`server.properties` と同じ後始末に入る。overlay は `section.field: value` の行だけを書き、他の行は残す。

```javascript
export const configSwaps = [
  { target: "plugins/FuguRpg/config.yml", overlay: "overlays/hunt-debug.yml" },
];
```

## 後始末の保証

実行開始時に検証ルートへ `.fugu-live-test-active` を書く。中身は退避先、Paper の PID と起動時刻、その回だけの RCON パスワード。

`try/finally` で必ず:

1. RCON で `fugubot1` / `fugubot2` を `deop` し、`stop` する
2. 60 秒待って残っていれば、その PID だけ kill する。コマンドラインが `paper.jar` で、起動時刻がマーカーと一致するときだけ。本番フォルダ名を含むプロセスは kill しない
3. `server.properties` と `ops.json` を、実行前に取ったバイトで戻す
4. 置いた Via jar を削除する
5. SHA-256 が実行前と違う、または Via jar が残っていたら終了コード 1。マーカーは残し、次の実行が先に戻す

一時設定は実行中だけ: `online-mode=false`、`server-ip=127.0.0.1`、`enforce-secure-profile=false`、`enable-rcon=true`、`rcon.password` は毎回ランダム、`rcon.port=25575`。

プロセスを強制終了して `finally` が走らなくても、次の `live-test.ps1` はマーカーを見て先に復元してからシナリオに入る。2026-10-10 にこれを確認した（下の証拠）。

`-KeepServer` のときだけ、この後始末をしない。

## Via と既知のログ

jar は GitHub release。SHA-256 は計画書の表と一致したものを `distribution/artifacts/` に置く。`artifacts.lock.json` の `bomParticipation` は `TEST_ONLY`。stage スクリプトには入れない。SHA が違えばサーバーは起動しない。

検証には PacketEvents は無い。BetterModel 3.4.1 はある。smoke の起動ログに ViaVersion / ViaBackwards / BetterModel の Exception は無かった。Via は 26.2（プロトコル 776）を認識して、26.1 のボットが参加できた。

jar を消したあとも `plugins/ViaVersion` と `plugins/ViaBackwards` のフォルダは残る。jar が無いのでロードされない。

毎回出るのは LevelledMobs の既存メッセージ（INFO 行の中に `SEVERE` と `ERROR` という語がある）。Fugu でも Via でもないので smoke は FAIL にしない。evidence の `newErrorLines` には残る。

ボットが参加できない、SHA が合わない、検証が起動中、のときは 26.1 サーバーなど別案には進まない。

## 証拠（2026-10-10）

`distribution/spikes/evidence/live-test/`（gitignore）

| ファイル | 結果 |
|----------|------|
| `20261010-144454-smoke.json` | PASS。終了コード 0 |
| `20261010-144647-smoke.json` | PASS。終了コード 0（連続 2 回目） |
| `20261010-144811-smoke.json` | 先に前回の途中終了を復元してから PASS。`harness.restoredFromPrevious=true` |

`server.properties` SHA-256（実行前も実行後も）: `c7f2f0ac16c18c370256c26538e777d25782d533ea91a32e8dd752b15512ca27`  
`ops.json` SHA-256（実行前も実行後も）: `b61550b259a04721955078ef551c50e05c3e029b7e7b617465c81c71796f287a`

本番パスを `-Target` にしたときは終了コード 2。本番 `server.properties` の更新時刻は変わらなかった。ポート 1123 を握った状態、および `session.lock` を握った状態でも終了コード 2 で、こちらからは止めなかった。
