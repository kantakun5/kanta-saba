# 稼働日モブ強化（I-063 / D-071）スモーク

前提: FuguCore（V8）+ PlaceholderAPI + LevelledMobs 4.5.3.2+ + FuguMobBridge  
検証ランタイム: `C:\Users\12100f\Desktop\26.2`（2026-08-13 載せ済み。本番 `26.2 - コピー` は別）

## 1. Placeholder / コマンド

```
/difficulty
/papi parse me %fugu_server_day%
/papi parse me %fugu_difficulty_pct%
```

期待: Day 1 → `+0%`。`/time set` しても日数が戻らない。

## 2. 稼働日の％と、モブの頭打ち

`/difficulty status` と `%fugu_difficulty_pct%` はコアの式のまま上限がない。追いつきの目安XPもこの稼働日を見る。モブの体力・攻撃・ドロップ・経験値だけが 26 日で止まる。

```
/difficulty setday <n>
```

実効日。権限は `fugu.difficulty.admin`。n が 1 未満でも 1 になる。累計時間をその日の先頭に合わせる（その日の途中経過は捨てる）。

```
/difficulty setday 1
```

リセット。別の reset サブコマンドは無い。実装は `fugu-core-plugin` の `/difficulty` で、B-089 では変えていない。

戻すときは、変える前の `/difficulty status` の `Day N` で `/difficulty setday N`。

```
/difficulty setday 2
→ status は +8%。モブも +8%

/difficulty setday 11
→ status は +80%。ゾンビの体力 20 なら 36 前後

/difficulty setday 26
→ status は +200%（×3.00）。モブの体力・攻撃もここが上限。ドロップと経験値は +100%（2 倍）

/difficulty setday 40
→ status は +312%（上限なし）。モブは 26 日の 3 倍のまま

/difficulty setday 100
→ status は +792%。モブは 3 倍のまま
```

## 3. LevelledMobs

`rules.yml` は `distribution/scripts/merge-levelledmobs-rules.ps1` が、ピン留め jar の既定と `rules-fugu-day.yml` から UTF-8 で作る。stage も同じスクリプトを使う（検証は毎回。本番 Target は `-ApplyLevelledMobsRules` を付けたときだけ。付けなければ本番の `rules.yml` は変えない）。PowerShell の `Get-Content` / `Set-Content` で手マージしない（日本語 Windows では体力バーの閉じ引用符が落ちて、ファイル全体が読まれない）。

体力・攻撃・遠距離・クリーパーは **+8%/日**、ドロップと経験値は **+4%/日**。どちらも 26 日で止まる（`output-cap: 26` と式の `clamp(%mob-lvl%, 1, 26)`。LevelledMobs 4.5.3.2 に `min()` / `max()` は無い）。LM の名札は無効（頭上は Fugu の HP 名札）。デフォルトルールの `construct-level` は `%player-variable-mod%`、`maxLevel` は 10000 のまま。

```
/difficulty setday 10
```

期待: 体感約 +72%。頭上は Fugu の `❤ 現在/最大`（LM の Day ラベルではない）。

## 4. イカれ装備スケール

```
/difficulty setday 1
# 自然湧きイカれの Sharpness 等がベース帯（5–25）

/difficulty setday 11
# 同個体帯が約 +80%（例: 10 → 18）
```

## 5. イカれ集団（密集地）

1. サバイバル2人以上が半径48以内に集まる
2. 最大約10分（`pack-spawn.cooldown-seconds: 600`）待つ
3. 「イカれの群れが近づいてくる…」表示＋周囲に4〜7体
4. Creative/Spectator は対象外

config: `plugins/FuguMobBridge/config.yml` → `pack-spawn`

## 6. 自分の ATK / DEF / REG

Companion あり: 所持金の下に `ATK …  DEF …  REG …`  
未導入: アクションバー。切替は `/hud stats toggle`。

Fabric 側は検証 `client-mods\FuguCompanion.jar` を mods に入れる。

## 6b. 与ダメ数値 + 装備エンチャ確認

- 敵を殴ると頭上に与ダメ（クリは ✦、撃破は `!`）。攻撃者本人だけ見える
- Companion はクロスヘアの少し下にも同じ数字が一瞬出る（撃破は小さめ・半透明）
- **E でインベントリ**を開くと、左側に装備エンチャの合計一覧（防護のカット、宝釣りの個数とガチャ%）
- パネル先頭の「直前 ○○ダメ」で、さっきの一打がエンチャ込みか確認できる

## 7. 停止中ストップ

`/stop` → 数分待機 → 起動後、稼働日が進んでいないこと

## 8. 本番へ載せる手順（載せるかは確認のあと）

本番 `C:\Users\12100f\Desktop\26.2 - コピー` は、この手順を実行するまで変えない。2026-10-10 時点の本番 `plugins/LevelledMobs/rules.yml` は構文エラーで読めていない（ルール未適用＝バニラの体力・攻撃のまま）。直したファイルを置くと、その時点の稼働日ぶんの強化が、次に湧いたモブから一度に掛かる。26 日を超えていてもモブは 3 倍で止まる。

稼働日は `plugins/FuguCore/fugu-core.db` の `server_day_state` にある。本番の DB は開かない（読み取り専用のコピーも作らない）。本番に入って次で見る。

```
/difficulty status
/papi parse me %fugu_server_day%
/papi parse me %fugu_difficulty_pct%
/papi parse me %fugu_difficulty_mult%
```

数字は二つに分ける。`/difficulty status` の％は上限がない。モブの強さは 26 日で止まる。

- status の強化％ = `(稼働日 − 1) × 8`。上限はない。例: 60 日なら +472%（×5.72）、100 日なら +792%（×8.92）
- モブの体力・攻撃 = `1 + 0.08 × (min(稼働日, 26) − 1)`。26 日以降は 3 倍。稼働日 11 ならゾンビの最大体力 20 が 36、攻撃 3 が 5.4。26 日以降は体力 60、攻撃 9
- ドロップとモブ経験値 = `1 + 0.04 × (min(稼働日, 26) − 1)`。26 日以降は 2 倍

出た日数と、status の％と、モブが最大 3 倍であることをユーザーに見せて、載せてよいか確認してから続ける。日数を決め直すなら、その確認のあと `/difficulty setday <n>`（リセットは `/difficulty setday 1`）してから rules を置く。確認だけなら setday は使わない。

1. 本番を止める
2. いまの `plugins/LevelledMobs/rules.yml` を、同じフォルダの外へ控える（戻す用。中身は壊れているので、戻すとまたルール無しになる）
3. リポジトリで生成する（検証用の `rules.yml` を本番へコピーしない。生成元は jar と overlay）

```
distribution/scripts/merge-levelledmobs-rules.ps1 -OutFile "<本番>\plugins\LevelledMobs\rules.yml"
```

4. プレイヤー DB、`playerdata`、`bags.yml` はコピーしない
5. 起動する。ログに `unable to read file rules.yml` と `rules config was null` が無いこと
6. 上の `/papi parse` が、確認した日数と一致すること。自然湧き（または `/summon`）のゾンビは約 `1 + 0.08 × (min(日, 26) − 1)` 倍。頭上は Fugu の `❤ 現在/最大`（LM の Day ラベルではない）
7. ハントのボス、眷属、MythicMobs は対象外のまま（`stop-processing`）
8. 戻すときは控えた `rules.yml` を戻して再起動する。稼働日自体は変わらない

`/difficulty setday <n>` は稼働日をその日の先頭に合わせる（その日の途中経過は捨てる）。リセットは `/difficulty setday 1`。日数を決めてから rules を置くときだけ使う。確認だけなら使わない。
