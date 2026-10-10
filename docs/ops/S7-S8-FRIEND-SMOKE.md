# S7 / S8 友達テスト — ガチャと RPG

更新: 2026-08-09（深化 P1–P3）  
ランタイム: `C:\Users\12100f\Desktop\26.2`  
接続: [S5-FRIEND-SMOKE.md](S5-FRIEND-SMOKE.md) と同じ（LAN / playit `atoms-buy.tun.ply.gg`）

## スコープ（このスモークで見るもの）

| Stage | 見る | 見ない（まだ） |
|-------|------|----------------|
| **S7** | `/gacha pull` hold→capture、レア度別実アイテム、タイトル表示 | ガチャ GUI・メールボックス・本番オッズ確定 |
| **S7** | `/blackjack` hit/stand/double vs house | split / insurance / GUI / FSM |
| **S7** | `/coinflip` 挑戦→accept/deny→双方 hold→勝敗精算（fee 0%） | `casino_wager_status` 本 FSM |
| **S8** | 生涯XP / SP / unlock + 与ダメ/リーチ/クリ/突き・薙ぎ | — |

## 起動前（ホスト）

1. `/stop`（必要なら）
2. stage:
   ```powershell
   $env:JAVA_HOME = "C:\fugu-work\tools\jdk-25"
   $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
   powershell -File "C:\Users\12100f\Desktop\じさく\distribution\scripts\stage-prod-26.2.ps1" -StageS5 -StageS6F -StageNext
   ```
3. `start.bat`
4. `/plugins` で確認: `FuguCore`, `FuguGacha`, `FuguRpg`, `FuguMobBridge`, `LevelledMobs`, …

## 友達用コマンドシート

いちばん楽: **`/menu`**。下はチャット版。

### A. 前提

```text
/fugu status
/fugu balance
```

ガチャ 1 回 = **100.00**。足りなければ `/fugu asyncreward 100.00`。

### B. S7 ガチャ（深化）

```text
/fugu balance
/gacha pull
/fugu balance
```

期待:
- 「結果: Common|… → COAL|IRON_NUGGET|IRON_INGOT|DIAMOND」
- 対応アイテムがインベントリに入る（紙チケットではない）
- タイトル／アクションバーにレア度
- 満インベ: `インベントリに空きがありません（残高は返却）`

### C. S7 コイントス（深化）

挑戦側:

```text
/coinflip <相手名> 1.00
```

相手側:

```text
/coinflip accept
```

拒否: `/coinflip deny`  
期待: 双方メッセージ → 勝者受領／敗者支払い。deny・期限切れでは残高不変。

### C2. S7 ブラックジャック（2026-08-09）

```text
/blackjack 1.00
/blackjack status
/blackjack hit    # or stand / double
```

期待:
- hold → カード表示（ディーラーは1枚隠し）
- stand 後ディーラー S17 → 勝ち/負け/Push/BJ 3:2
- 負けは stake 没収（treasury）、勝ちは返却+配当
- **まだ無い**: split / insurance / GUI

本番 config: `plugins/FuguGacha/config.yml` で `blackjack-enabled: true`（既存ファイルは自動上書きされない）。

**BJ LIVE PASS 2026-08-09** — `kantatest` stake 1.00 / K♦9♥(19) vs dealer bust 26 → 勝ち 1:1 / 受け取り +1.00（stake返却）。

#### C3. 保険（2026-08-09）

ディーラー up が A のとき:

```text
/blackjack insurance   # stake 半額・当たり 2:1
/blackjack no          # 保険なしで続行
```

まだ無い: split / GUI。

**保険 LIVE PASS 2026-08-09** — `smoke-ins` で表 A → insurance 0.50 → ディーラー A♣Q♣ BJ → 保険当たり +1.00 / 本戦 stake 没収 1.00。

### D. S8 RPG + 戦闘（深化）

```text
/progress grant 500
/runes unlock ATK01
```

（もう 1 SP なら）`/progress grant 2000` → `/runes unlock ATK02`

PvE モブを殴るとクリティカル音＋パーティクル、アクションバーに `ATK x1.35  +…`。  
ATK01=+35%、ATK02=+50%（両方で約 ×2.0）。**対プレイヤーには乗らない。**

#### D2. 火力叉 ATK09–11（2026-08-09）

前提ノード: ATK01→02→03→08→09→(10|11)。SP 合計 11 必要。

```text
/progress grant 100000
/runes unlock ATK01
/runes unlock ATK02
/runes unlock ATK03
/runes unlock ATK08
/runes unlock ATK09
/runes unlock ATK11
/summon zombie
# 殴る → アクションバーに [undead]、倍率に ×1.10 が乗る
/runes unlock ATK10
/time set night
# 夜に殴る → [night]（+7.5%）
# ネームド or Wither 等 → [boss]（ATK09 +5%）
```

期待タグ: `[boss]` / `[night]` / `[undead]`（所持ノード＋条件一致時のみ）。  
まだ無い: ATK06/07 方向リーチ、クリダメ ATK08。

**ATK09–11 LIVE PASS 2026-08-09** — `kantatest` unlock ATK02/03/08/09/11 後、ゾンビを 5 発で撃破（体感確認）。

#### D3. リーチ ATK03–05（2026-08-09）

```text
/runes unlock ATK03
# → リーチボーナス +0.25 blk
/runes unlock ATK04
# → +0.50 blk
/runes unlock ATK05
# 剣を持って /runes → さらに +0.25（合計 +0.75、cap 1.0）
# 斧に持ち替えると剣ボーナスが消える
```

体感: 少し離れたモブに届くか。`/runes` に `現在リーチ +N blk` 表示。

**ATK03–05 リーチ LIVE PASS 2026-08-09** — 体感確認。

#### D4. クリ ATK08（2026-08-09）

落下クリ（スニークなし・落下中に殴る）でバニラ 1.5×のあと **さらに +5%**。

```text
/runes unlock ATK08   # 前提 ATK03
# ジャンプ→着地前にゾンビを殴る
# アクションバーに [crit]、倍率に ×1.05 が乗る
```

期待: 通常ヒットに `[crit]` は出ない。クリ時だけ出る。

**ATK08 クリ LIVE PASS 2026-08-09** — 体感確認。

#### D5. 突き・薙ぎ ATK06/07（2026-08-09）

前提: ATK05。

```text
/runes unlock ATK06
# /runes → 突き +0.40（前方のみ）
# 属性リーチのギリギリ外側・正面のモブを殴れるか
/runes unlock ATK07
# 視線から少し外れた横のモブにも薄い当たり
```

### E. UX（任意）

```text
/rtp
```

### F. 稼働日モブ強化 + HUD（I-063 / 2026-08-13）

検証 `Desktop\26.2` に載せ済み。詳細: [SERVER-DAY-SMOKE.md](SERVER-DAY-SMOKE.md) / [MOB-BRIDGE-SMOKE.md](MOB-BRIDGE-SMOKE.md)

```text
/difficulty
/papi parse me %fugu_server_day%
```

期待:
- 敵頭上に `❤ 現在/最大`（残量で緑→黄→橙→赤）
- 殴ると頭上に与ダメ数値（撃破は `!`）
- 自分は所持金の下（Companion）またはアクションバーに `ATK / DEF / REG`
- **E** でインベントリ左側に装備エンチャの実効値（真レベル）
- `/hud stats toggle` で自分の行を消せる
- イカれモブは Glow + 名前。2人以上で固まると最大約10分で群れ
- `/time set` では日数が変わらない

OP 確認: `/difficulty setday 11` → `+80%`。終わったら戻す。

---

## ホスト記録（証拠）

`distribution/spikes/evidence/s7-s8-deepen-YYYY-MM-DD.json`:

- ガチャ: レア度・material・残高前後
- コイントス: 挑戦/accept・勝者・残高
- RPG: unlock と PvE ダメ感触（数値メモで可）

PASS 条件（深化最小）: B 実アイテム 1 回 + D ATK01 unlock 後 PvE ダメ増 +（任意）C accept 1 回。
