# ガチャ level帯（D-028 Jカーブ）

対象: `FuguGacha`  
前提: Controller `ACTIVE`、`-StageNext`、Paper フル再起動

## 動き

| 項目 | 内容 |
|------|------|
| ticketレア | **levelリールのみ**変更（主帯90 / 上振れ10、帯内均等） |
| 上限 | `enchant-max-level: 2048` |
| 下位 | Dirt 1–5 / Poteto 1–7 / Common 1–10 |
| 上位 | Uncommon→かんたもりもりは **J字**（緩やか→急上昇→2048） |
| 通貨 `/gacha pull` | Common 帯 |
| 天井 | 同一レアで上振れ以外が連続90回の次は上振れ保証 |
| 公開 | `/gacha odds` |

## 帯表

| Ticket | 主帯 | 上振れ |
|--------|------|--------|
| Dirt | 1–4 | 5 |
| Poteto | 1–6 | 7 |
| Common | 1–9 | 10 |
| Uncommon | 12–30 | 31–45 |
| Rare | 28–58 | 59–95 |
| Epic | 70–150 | 151–280 |
| Ultimate | 200–420 | 421–700 |
| Legendary | 500–1000 | 1001–1550 |
| God | 1000–1550 | 1551–1900 |
| かんたもりもり | 1500–1850 | 1851–2048 |

## 手順

1. stage: `distribution/scripts/stage-prod-26.2.ps1 -StageNext`
2. Paper **フル再起動**（起動中の jar 差し替え禁止）
3. `/gacha odds` で帯表を確認
4. Dirt / Poteto / Common ticket → それぞれ 1–5 / 1–7 / 1–10
5. かんたもりもり上振れで 2048 到達しうること

## PASS

- odds に上表どおりの帯
- Dirt≤5 / Poteto≤7 / Common≤10
- 上位の上振れ上限が単調増加し、かんたもりもりが 2048
