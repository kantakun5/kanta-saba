# 検証ライブテスト

更新: 2026-10-11  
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
| `-Stage` | 起動前に `stage-prod-26.2.ps1 -Target <検証> -StageNext -StageS5 -StageS6F -StageS9 -StageS10` を呼ぶ。S5/S6F/S9/S10 の jar を消さない。通常の smoke では付けない |
| `-KeepServer` | デバッグ用。Paper を止めず、`server.properties` も Via jar も戻さない。evidence に `keepServer: true`。マーカーが残るので、次の通常実行が先に戻す |
| `-NoShots` | ボット視点の撮影を全部スキップする。Chromium の確認もしない。evidence の `shots` は空 |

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
| `ctx.shot(bot, "名前")` | ボット視点の PNG を 1 枚。失敗してもそのステップは落ちない |

ボット名は `fugubot1` のように `fugubot` + 数字だけ。`ops.json` にいる人の名前は使わない。OP が要る手順は RCON の `op` で付け、シナリオの `finally` で `deop` する。ハーネスも停止前に `fugubot1` と `fugubot2` を `deop` する。

`smoke` の OP 確認は `/hunt arena`（`here` は付けない）。OP には `/hunt arena here` が返り、アリーナ座標は変わらない。検証の `command-spam-threshold-seconds=10` のため、プレイヤーが打つコマンドのあいだは 11 秒空ける。

## ボット視点のスクショ

`await ctx.shot(bot, "名前")` で、そのボットの一人称を PNG にする。保存先は evidence JSON と同じ幹名の `<run>-shots/NN-名前.png`（例: `20261010-181751-smoke-shots/01-参加後.png`）。下端に、そのボットが受け取った直近 8 行のチャットを重ねる。色コード（`§` と `§x` の16進）を HTML の色にする。

ビューアは prismarine-viewer の GitHub master `8a3ce60b40f1ff7a26422a8f8904fbedbe808688`（`package.json` の `github:PrismarineJS/prismarine-viewer#<sha>`）。`mineflayer(bot, { port, firstPerson: true })` を、listen の瞬間だけ 127.0.0.1 に縛って立てる。Playwright 1.64.0 の headless Chromium で開く。WebGL は SwiftShader（`--use-angle=swiftshader --enable-unsafe-swiftshader`）。Chromium は `%LOCALAPPDATA%\ms-playwright` に入れ、無ければ起動前に `npx playwright install chromium` する。

撮影は初回 `shot` のボットだけ起動する。1 枚は 10 秒以内で、チャンクの描画待ちは最大 5 秒。失敗（ポート、ブラウザ、ビューア）は `shotErrors` に残して警告だけ出し、シナリオの PASS/FAIL は変えない。撮れたファイル名は `shots`。

`canvas@3.2.3` はビューア本体が起動時に読む（名札用）。npm の devDependency としては入らないので、live-test の依存に置いてある。BetterModel のボスは知らないモデルなのでマゼンタの箱になる。見た目の合否には使わない。

`-NoShots` のときは `notes` に `shots disabled` が残る。

`smoke` 全体の上限は 5 分。シナリオが `budgetMs` を export していれば、そのミリ秒が上限になる。Paper の起動待ちはシナリオの外（最大 240 秒）。`Done (` は、今回の標準出力と、起動前より後ろに増えた `latest.log` だけを見る。

シナリオが `configSwaps` を export すると、起動前にそのファイルだけを退避して overlay を足し、終了時にバイト一致で戻す。`server.properties` と同じ後始末に入る。overlay は `field: value` または `section.field: value`。対象の行だけを書き、他の行は残す。先頭の UTF-8 BOM は読み落としてから書く。`ai-price` は Bridge のフラットな `worker-base-url` と `schedule-enabled` をこれで差し替え、偽 Jev 経由で 1 回目の価格反映と 2 回目のクールダウン拒否を見る。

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

LevelledMobs の `rules.yml` 構文エラー（INFO 行の `SEVERE` / `rules config was null`）は 2026-10-10 に直した。以降の起動ログにその 3 行は出ない。`distribution/live-test/scenarios/day-mobs.mjs` の `newErrorCount` は 0 だった。

ボットが参加できない、SHA が合わない、検証が起動中、のときは 26.1 サーバーなど別案には進まない。

## 落とし穴（2026-10-11）

- 起動直後の RCON `version` は `Checking version` のことがある。Paper の版の行になるまで待つ
- アイテム全体、ブロック全体、compound の `data get` は、lore があると `...` に折りたたまれる。葉のパスで取る
- mineflayer の `bot.craft(recipe, n)` は、n が 2 以上で、プラグインが完成品を書き換えると壊れる。1 個ずつ作る
- 26.1 を Via 経由で送る `use_entity` / `use_item` / `block_place` には `hand: "main_hand"` を付ける
- mineflayer は、カスタム楽器のヤギ角が入った `window_items` をパースできないことがある。角笛サウンドボードの枠アイコンはサーバー側で見る
- `/xp add` はオーブ経由のボーナスを通らない。追いつき補正を見るときは経験値オーブを使う
- discord-image はメディアゲートウェイ（`start-gateway.bat`）が動いている必要がある

## 証拠（2026-10-10）

`distribution/spikes/evidence/live-test/`（gitignore）

| ファイル | 結果 |
|----------|------|
| `20261010-144454-smoke.json` | PASS。終了コード 0 |
| `20261010-144647-smoke.json` | PASS。終了コード 0（連続 2 回目） |
| `20261010-144811-smoke.json` | 先に前回の途中終了を復元してから PASS。`harness.restoredFromPrevious=true` |
| `20261010-194341-ai-price.json` | PASS。`minecraft:blaze_rod` 40.0→40.8、2 回目 COOLDOWN。`configByteMatch=true`。当時の LevelledMobs `rules.yml` 構文エラー 3 行（2026-10-10 に解消） |
| `20261010-221205-day-mobs.json` | PASS。起動ログに LM 構文エラーなし（`newErrorCount=0`）。Day 11 のゾンビ最大体力 36.0、攻撃 5.4。ハントタグ付きゾンビは 20.0。名札は `❤ 36/36`。稼働日は 14 に戻した |

`server.properties` SHA-256（実行前も実行後も）: `c7f2f0ac16c18c370256c26538e777d25782d533ea91a32e8dd752b15512ca27`  
`ops.json` SHA-256（実行前も実行後も）: `b61550b259a04721955078ef551c50e05c3e029b7e7b617465c81c71796f287a`

本番パスを `-Target` にしたときは終了コード 2。本番 `server.properties` の更新時刻は変わらなかった。ポート 1123 を握った状態、および `session.lock` を握った状態でも終了コード 2 で、こちらからは止めなかった。
