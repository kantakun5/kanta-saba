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

検証 `26.2` は `rules.yml` に `fugu-day-scaling` 済み（係数 **0.08**、LM nametag 無効）。  
他環境は `rules-fugu-day.yml` を `rules.yml` にマージして `/lm reload`。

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
