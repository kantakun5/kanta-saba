# 検証ライブテスト

更新: 2026-12-10  
対象: **検証 3 スロット**（`slot-2` `%LOCALAPPDATA%\fugu-verify\slot-2` / `slot-3` `%LOCALAPPDATA%\fugu-verify\slot-3` / `slot-1` `C:\Users\12100f\Desktop\26.2`）だけ。本番 `C:\Users\12100f\Desktop\26.2 - コピー` はスクリプトが拒否する。  
プラグイン本体は触らない。並列予約キュー運用の詳細は [PARALLEL-SESSIONS.md](PARALLEL-SESSIONS.md) および [T-PARALLEL-COORD.md](../batches/T-PARALLEL-COORD.md)（初期ハーネス設計は [T-LIVE-HARNESS.md](../batches/T-LIVE-HARNESS.md)）を参照。

## 何をするか

`live-test.ps1 -Scenario <名前>` で、検証 Paper の起動、シナリオ、停止、設定の復元まで終わる。終了コード 0 が PASS。

ボットは mineflayer 4.39.0（プロトコル 26.1、offline、`disableChatSigning`）。実行中だけ ViaVersion 5.12.1 と ViaBackwards 5.12.1 を `plugins` に置く。終わったら jar は消す。なお `B-200` 以降 `FuguCore` 既定は `companion-required: true` だが、非 MOD の Mineflayer シナリオ（`plugins/FuguCore/config.yml` を明示スワップしないもの）実行時は `live-test.ps1` が自動で `companion-required: false` を一時適用し、終了時に SHA-256 バイト一致復元する（ゲート自体の検証は `-Scenario b200-companion-required` および `real-client-test.ps1 -RequireCompanion` で行う）。

## 使い方

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 -Scenario smoke
```

| 引数 | 意味 |
|------|------|
| `-Scenario` | 必須。`distribution/live-test/scenarios/<名前>.mjs` |
| `-Target` | 既定値は `"auto"`（`fugu-coord.ps1` 予約キューで `slot-2` → `slot-3` → `slot-1` の空きスロットを自動割当・順番待ち。`user` ブロック中の `slot-1` は避ける）。パスに `コピー` を含む、またはどこかのフォルダ名が `26.2 - ` で始まる指定は終了コード 2。そのパスのファイルは開かない |
| `-Stage` | 起動前に `stage-prod-26.2.ps1 -Target <割当先> -StageNext -StageS5 -StageS6F -StageS9 -StageS10 -SkipCoord` を呼ぶ。S5/S6F/S9/S10 の jar を消さない。通常の smoke では付けない |
| `-KeepServer` | デバッグ用。Paper を止めず、`server.properties` も Via jar も戻さない。evidence に `keepServer: true`。マーカーが残るので、次の通常実行が先に戻す（確保したリースは自動解放せず手動解除が必要） |
| `-NoShots` | ボット視点の撮影を全部スキップする。Chromium の確認もしない。evidence の `shots` は空 |
| `-Owner` | `fugu-coord.ps1` の予約・リースオーナー ID。事前予約チェックイン時は `reserve` と同じ `-Owner` を必ず指定する |
| `-ReservationId` | 事前予約（`fugu-coord.ps1 reserve`）した枠へチェックインする際の予約 ID |
| `-EstimateMinutes` | 見積り所要時間（分、既定 `8`。`-Stage` 併用時は `+5` 分加算） |
| `-NoCoord` | 予約キュー連携をバイパスする（ローカルデバッグ用） |
| `-CoordDir` | `fugu-coord.ps1` の状態ディレクトリを上書き指定（既定 `%LOCALAPPDATA%\fugu-coord`） |

### 3 スロット並列・ポート分離・資源直列化（T-PARALLEL-COORD）

- **3 スロット同時並列**: `verify-slots-init.ps1` により `slot-1` / `slot-2` / `slot-3` の 3 スロットは `server.properties` と 3 プラグインの HTTP/パック系 **9 ポート**が分離されているため、最大 3 本の 2-Bot テストを同時並列実行できる。
  - `slot-1`（`Desktop\26.2`）: Paper `1123` / RCON `25575` / `FuguCore(unified-resource-pack)=8165` / `FuguRpg(hunt.model-pack-port)=8166` / `FuguSoundboard=8167`
  - `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`）: Paper `1124` / RCON `25576` / `FuguCore(unified-resource-pack)=8265` / `FuguRpg=8266` / `FuguSoundboard=8267`
  - `slot-3`（`%LOCALAPPDATA%\fugu-verify\slot-3`）: Paper `1125` / RCON `25577` / `FuguCore(unified-resource-pack)=8365` / `FuguRpg=8366` / `FuguSoundboard=8367`
  - ※ `B-219`（[B-219-UNIFIED-RESOURCEPACK-HOST.md](../batches/B-219-UNIFIED-RESOURCEPACK-HOST.md)）により、静的 3 パック（`fugu-gacha` / `fugu-lounge` / `fugu-potions`）は `FuguCore` 統合リソースパック単一ホスト（`FuguUnifiedPack.zip`、`http-port: 0` でスロット別に `8165/8265/8365` を自動解決）から配信される（統合ホスト非稼働時のみ `FuguGacha` 等が従来単独動作へフォールバック）。動的 2 パック（`FuguRpg` BetterModel `8166/8266/8366`、`FuguSoundboard` `8167/8267/8367`）は分離維持。
- **同一秒証跡一意化**: 証拠出力ファイル名は `<timestamp>-<slotTag>-p<PID>-<Scenario>.json`（および対応 `.paper.log` / `.node.log` / `profiles-<runId>/`）となり、複数スロットが同一秒に起動・完了しても証跡ファイルが衝突しない。
- **`media-gw` 自動直列化**: 固定ポート（`8787` / `8791` / `8792`）を共有する `ai-price` / `holdings` / `item-flows` シナリオは、`live-test.ps1` が自動で `-Resources verify-server,media-gw` を同時確保して直列化する。

Node は v24。`distribution/live-test/node_modules` が無ければ、排他ロック付きでその場で `npm ci` する。`node_modules/` は gitignore。

対象スロットの Paper が既に動いている（`world/session.lock` を握っている、または対象スロットの `server-port` / `rcon.port` が LISTEN）ときは終了コード 2 で止まる。こちらからは止めない。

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

`await ctx.shot(bot, "名前")` で、そのボットの一人称を PNG にする。保存先は evidence JSON と同じ幹名の `<run>-shots/NN-名前.png`（例: `20261205-120000-slot-2-p1234-smoke-shots/01-参加後.png`）。下端に、そのボットが受け取った直近 8 行のチャットを重ねる。色コード（`§` と `§x` の16進）を HTML の色にする。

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

一時設定は実行中だけ: `online-mode=false`、`server-ip=127.0.0.1`、`enforce-secure-profile=false`、`enable-rcon=true`、`rcon.password` は毎回ランダム、`rcon.port` は対象スロットのポート（`slot-1=25575` / `slot-2=25576` / `slot-3=25577`）。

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

---

## 実 Minecraft 26.2 クライアント自動テスト（real-client-test.ps1）

Companion Mod（HUD・戦闘 60fps モーション・ルーンツリー UI・ショップ 3D UI 等）の動作と **実 OpenGL スクリーンショット証拠撮影** を無人実行するハーネスです。

### 仕組みと隔離ルール

- **本番 JAR 汚染ゼロ**: Bot 用テストコードは `fugu-companion-fabric/src/clientBot/` に完全隔離されており、`distribution/scripts/real-client-test.ps1` が `:fugu-companion-fabric:runClientBot` を直接起動して実行する（本番配布用 `FuguCompanion-*.jar` へは混入しない）。
- **Via なし実 26.2 接続**: `live-test.ps1` と異なり ViaVersion / ViaBackwards は配置せず、実 Minecraft 26.2 クライアントから対象検証サーバーの動的 `server-port`（`1123` / `1124` / `1125`）へ接続する。
- **`verify-server,gui-client` 同時確保**: 既定 `-Target "auto"` で `fugu-coord.ps1` から空き検証スロット（`slot-2` → `slot-3` → `slot-1`）とシングルトン資源 `gui-client` を **オール・オア・ナッシング** で確保し、実クライアント画面描画の同時衝突を防ぐ（未登録のカスタム `-Target` 明示時は `gui-client` のみを確保）。詳細は [PARALLEL-SESSIONS.md](PARALLEL-SESSIONS.md) を参照。
- **証拠保存と安全復元**: 証跡は `distribution/spikes/evidence/real-client/<timestamp>-<slotTag>-p<PID>-<Scenario>/`（`summary.json`, `report.json`, 実 OpenGL PNG スクショ群, `paper.stdout.log`, `client.stdout.log`）に出力され、サーバーログの `fuguErrors=0` と `server.properties` / `ops.json` の SHA-256 復元一致をもって終了コード `0` を返す。

### 使い方

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\real-client-test.ps1 -Scenario combat-p6
```

| 引数 | 意味 |
|------|------|
| `-Scenario` | シナリオ名（既定 `combat-p1`。regex `^[a-z0-9-]+$` で検証し `FuguClientBotMod` へ渡す。現行全 31 シナリオは下記一覧を参照） |
| `-Target` | 既定 `"auto"`（`slot-2` → `slot-3` → `slot-1` 自動割当）。本番パス（`26.2 - コピー`）は実行前に `REFUSAL:` 終了コード 2 で拒否 |
| `-BotUser` | 参加ボット名（`fugubot1`〜`fugubot3` のみ許可、既定 `fugubot1`） |
| `-TimeoutSec` | クライアント最大待機秒（既定 `180`。`boss-models` / `raid-menu-ui` / `fishing-ui` は `240`、`jukebox-v2` / `jukebox-menu` / `jukebox-hud-customizer` は `300`、`jukebox-sub-import` / `jukebox-discover` は `420` へ自動延長） |
| `-Owner` / `-ReservationId` | 事前予約チェックイン用のオーナー名・予約 ID（`reserve` と `-Owner` 一致必須） |
| `-EstimateMinutes` | 予約リース見積り時間（分、既定 `10`） |
| `-NoCoord` / `-CoordDir` | 予約キュー連携バイパス / 状態ディレクトリ上書き |
| `-RequireCompanion` | 実行中のみ `plugins/FuguCore/config.yml` を `companion-required: true` へ一時切替（終了時 SHA-256 復元）し、Paper ログに `Companion configuration gate: required=true` と `CONFIGURE accept` が出たことを検証（`B-200`） |

#### 現行シナリオ一覧（全 31 種）

`distribution/scripts/real-client-test.ps1` は `ValidateSet` を持たず regex `^[a-z0-9-]+$` で検証後、`-Dfugu.bot.scenario=<Scenario>` として `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FuguClientBotMod.java` へ渡します。

| カテゴリ | シナリオ名 | `real-client-test.ps1` 特別制御 |
|---|---|---|
| **Combat（5）** | `combat-p1`（既定）, `combat-p3`, `combat-p4`, `combat-p5`, `combat-p6` | 既定 `TimeoutSec=180` |
| **経済・ショップ・市場・取引（5）** | `economy-shop`, `shop-ui-v2`, `market-ui`, `auction-gacha-ui`, `b188-ui` | `economy-shop` / `shop-ui-v2` は専用アリーナ準備あり |
| **レイド・ハント・ボス（4）** | `raid-reborn`, `raid-menu-ui`, `boss-models`, `ashvald-boss` | `boss-models` / `raid-menu-ui` は既定 `TimeoutSec=240`、`boss-models` / `raid-reborn` は専用準備あり |
| **Jukebox（6）** | `jukebox-v2`, `jukebox-menu`, `jukebox-hud-customizer`, `jukebox-sub-import`, `jukebox-discover`, `jukebox-host`（2 台目補助） | `jukebox-v2` / `jukebox-menu` / `jukebox-hud-customizer` は `TimeoutSec=300`、`jukebox-sub-import` / `jukebox-discover` は `TimeoutSec=420`。全 5 本で Node＋`jukebox-v2-seed.mjs` 必須。`jukebox-v2` / `jukebox-menu` は `fugubot2` を `jukebox-host` で自動同時起動 |
| **カジノ・ラウンジ（3）** | `casino-reborn`, `lounge-cards-ui`, `lounge-roulette-ui` | 既定 `TimeoutSec=180` |
| **生活・クラフト・鍛造・錬金・釣り（4）** | `workbench-panel`, `b202-forge-ui`, `alchemy-ui`, `fishing-ui` | `fishing-ui` は既定 `TimeoutSec=240` |
| **ペット・モブ・Discord（4）** | `pet-ui`, `pet-backpacks`, `koma-battle-ui`, `discord-emoji` | 既定 `TimeoutSec=180` |
