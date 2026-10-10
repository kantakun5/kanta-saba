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

## 2. 強化カーブ（+8%/日・上限なし）

```
/difficulty setday 2
→ +8%

/difficulty setday 11
→ +80%

/difficulty setday 100
→ +792%
```

## 3. LevelledMobs

`rules.yml` は `distribution/scripts/merge-levelledmobs-rules.ps1` が、ピン留め jar の既定と `rules-fugu-day.yml` から UTF-8 で作る。stage も同じスクリプトを使う（検証は毎回。本番 Target は `-ApplyLevelledMobsRules` を付けたときだけ。付けなければ本番の `rules.yml` は変えない）。PowerShell の `Get-Content` / `Set-Content` で手マージしない（日本語 Windows では体力バーの閉じ引用符が落ちて、ファイル全体が読まれない）。

係数 **0.08**。LM の名札は無効（頭上は Fugu の HP 名札）。デフォルトルールの `construct-level` は `%player-variable-mod%`、`maxLevel` は 10000。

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

本番 `C:\Users\12100f\Desktop\26.2 - コピー` は、この手順を実行するまで変えない。2026-10-10 時点の本番 `plugins/LevelledMobs/rules.yml` は構文エラーで読めていない（ルール未適用＝バニラの体力・攻撃のまま）。直したファイルを置くと、その時点の稼働日ぶんの強化が、次に湧いたモブから一度に掛かる。

稼働日は `plugins/FuguCore/fugu-core.db` の `server_day_state` にある。本番の DB は開かない（読み取り専用のコピーも作らない）。本番に入って次で見る。

```
/difficulty status
/papi parse me %fugu_server_day%
/papi parse me %fugu_difficulty_pct%
/papi parse me %fugu_difficulty_mult%
```

倍率はコードと同じ式。

- 強化％ = `(稼働日 − 1) × 8`
- 倍率 = `1 + 0.08 × (稼働日 − 1)`

例: 稼働日 11 → +80%（×1.80）。ゾンビの最大体力 20 なら 36、攻撃 3 なら 5.4。稼働日 60 → +472%（×5.72）。稼働日 100 → +792%（×8.92）。上限はない。

出た日数と倍率をユーザーに見せて、載せてよいか確認してから続ける。

1. 本番を止める
2. いまの `plugins/LevelledMobs/rules.yml` を、同じフォルダの外へ控える（戻す用。中身は壊れているので、戻すとまたルール無しになる）
3. リポジトリで生成する（検証用の `rules.yml` を本番へコピーしない。生成元は jar と overlay）

```
distribution/scripts/merge-levelledmobs-rules.ps1 -OutFile "<本番>\plugins\LevelledMobs\rules.yml"
```

4. プレイヤー DB、`playerdata`、`bags.yml` はコピーしない
5. 起動する。ログに `unable to read file rules.yml` と `rules config was null` が無いこと
6. 上の `/papi parse` が、確認した日数と一致すること。自然湧き（または `/summon`）のゾンビが約 `1 + 0.08 × (日 − 1)` 倍。頭上は Fugu の `❤ 現在/最大`（LM の Day ラベルではない）
7. ハントのボス、眷属、MythicMobs は対象外のまま（`stop-processing`）
8. 戻すときは控えた `rules.yml` を戻して再起動する。稼働日自体は変わらない

`/difficulty setday` は稼働日をその日の先頭に合わせる（その日の途中経過は捨てる）。本番の確認では使わない。
