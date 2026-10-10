# FuguEnchantBridge — 任意itemにバニラenchant実効果（D-031）

対象: `FuguEnchantBridge.jar`  
前提: Paper フル再起動、stage 配置  
本番ホーム: `Desktop\26.2 - コピー`（プレイヤーDBは触らない）

## 動き

ガチャ等で **本来つかない item** に付いたバニラenchantを、Bridge が効果として再現する。  
通常対象（剣の Sharpness 等）は **バニラ任せ**（二重適用しない）。

| 系統 | 効果 |
|------|------|
| 攻撃 | Sharpness 等 — **メイン×オフ乗算**（片方だけならそのLv） |
| | Sweeping Edge / Density / Breach / Wind Burst（スマッシュ時） |
| 防御 | Protection 系 flat HP — 防具スロット＋**メイン×オフ乗算** |
| ツール | Efficiency / Silk / Fortune — **メイン×オフ乗算** |
| | Fortune は **バニラ対象ブロックのみ**（鉱石・作物・メロン等。シェルカー等は増殖しない） |
| 弓・クロスボウ | Power / Punch / Flame / Infinity / Piercing / Multishot / Quick Charge |
| トライデント | Loyalty / Channeling / Riptide（オフ手も乗算） |
| 釣り | Lure / Luck of the Sea |
| 移動・環境 | Aqua / Soul / Swift / Frost / Depth / Respiration — 防具合算×手の乗算 |
| | Frost: 水源のみ一時霜氷（範囲=2+Lv）。物理更新ありで溶ける（常設氷にしない） |
| 火炎・爆発 | 燃焼短縮 / 爆風KB軽減 |
| 汎用 | Unbreaking / Mending / Looting（Lootingも手の乗算） |
| **装備** | ブロックを防具4スロットに装着可 |
| **束縛** | 捨てる・しまう・F・設置／消費不可 |
| **消滅** | 死亡時にドロップも keep もせず消滅 |
| **落とし戻し** | Bridge付きアイテムを Q ドロップ → 紫モヤ＋エンチャ粒子・消滅しない・拾うと PDC/lore 復元 |

### 防護 flat 既定（config.yml）

- `protection-level-soft-cap: 20`
- `protection-flat-cap: 10.0`（合計軽減の上限 HP）
- Protection `0.25` / Feather `0.50` / Fire・Blast・Projectile `0.40` × soft level

高 level（〜2048）でも防護は soft+flat で頭打ち。移動系は level≤10 soft-cap。攻撃は bonus-damage-cap。

### 実効ステータス lore（stat-lore）

**常時表示・短め**（しゃがみ切替はやめた — インベで不安定なため）。

ホバー例（複数エンチャント想定）:
```
✦ 実効 ×3
— 攻撃 —
ダメージ増加 Lv88  +44.5ダメ
— 防御 —
ダメージ軽減 Lv50  −5.00カット*
```
1エンチャント1行・系統でグルーピング。`*` は高Lv頭打ち。

インベントリ画面の**左側空き**（Companion）は装備の**合計一覧**:
```
防護  合計Lv120  −10.00カット
宝釣り  Lv1024  +16個  ガチャ11%
```
部位ごとではなく、実際に効いている合算（防護はカット上限あり。宝釣りのガチャは釣チケットゲートの絶対%）。

### レベル 255 について

Paper/バニラのエンチャント保存上限は **255**。ガチャ抽選は最大2048だが、glow用の格納値は255で打ち切る。  
**真のレベルは PDC（`fugu:enchant_true_level`）に保存**し、表示名・Bridge効果・詳細loreはそちらを使う。

### 落とし戻し（drop-recovery）

- `drop-recovery.enabled: true`（既定）
- ガチャ等 Bridge エンチャ付きを **Q で落とす** → 地面に **紫モヤ（WITCH）＋エンチャ粒子**
- **消滅しない**（`unlimitedLifetime`）→ 拾うとスナップショットから **真Lv PDC + lore** を復元
- **シルクタッチだけ**のツールは対象外（通常ドロップのまま）

## 手順

1. stage + Paper 再起動
2. `/gacha ticket give …` または既にエンチャント付きブロックを装備／所持
3. 防護系 → **ダメージが固定値ぶん減る**（ゼロ％無敵にはならない）
4. 水中採掘・ソウルスピード・スニーク・氷渡り・束縛を確認
5. 高Lvエンチャ付きブロックを Q ドロップ → 紫粒子 → 拾う → lore/効果が戻る

## PASS

- 防護が％ではなく flat で効く
- flat-cap を超えて無敵にならない
- ホバーでカット量・追加ダメ・幸運ロール等の実効数値が出る
- 移動系・束縛・ブロック装備が効く
- 通常装備の二重適用がない
- 落とした Bridge アイテムが紫粒子で目立ち、拾うと効果が維持される
