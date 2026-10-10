# FuguMobBridge — イカれモブ（見た目識別）

対象: `FuguMobBridge.jar`  
前提: Paper フル再起動、FuguCore（`ServerDayQuery`）推奨

## 動き

1. 自然湧き等の敵の一部（既定 **8%**）が **イカれモブ** になる
2. プレイヤーが **2人以上** 集まっている付近に、定期的に **イカれ集団**（4〜7体）が湧く
3. 武器・防具エンチャントは稼働日で **+8%/日** スケール（FuguCore）
4. 敵の頭上に **HPだけ** `❤ 現在/最大`（残量で 緑→黄→橙→赤）。イカれ/RGB は名前の後ろに付ける

装備は既定で **ドロップしない**。

## 手順

1. `FuguMobBridge.jar` + `FuguCore.jar` 配置 → 再起動
2. 自然湧きでイカれ個体＋頭上HPを確認（殴ると色が変わる）
3. `/difficulty setday 11` 後の湧きでエンチャが明らかに強いこと
4. 2人で固まって待つ（約10分） → 集団アナウンス＋周囲湧き

## config おもなキー

| key | 既定 | 意味 |
|-----|------|------|
| `chance` | 0.08 | 自然湧きイカれ化確率 |
| `enchant-level-min/max` | 5–25 | ベース帯（日数でスケール） |
| `health-nametag` | true | 敵頭上HP |
| `pack-spawn.enabled` | true | 密集地パック |
| `pack-spawn.min-players` | 2 | 必要人数 |
| `pack-spawn.cooldown-seconds` | 600 | 同一クラスタCD（10分） |
| `pack-spawn.pack-size-min/max` | 4–7 | 体数 |

## PASS

- イカれが一目で分かる／装備が落ちない
- 敵HPが頭上に出て、減ると色が変わる
- 日数が進むとイカれ装備が強くなる
- 2人以上の近くに群れが来る
