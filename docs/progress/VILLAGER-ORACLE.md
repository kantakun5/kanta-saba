# 村人 Oracle 購読（D-037 / D-049 薄い縦スライス）

更新: 2026-08-09  
状態: **LIVE PASS（2026-08-09）** — emerald買い + ぶつぶつ（D-049）  
設計: [plans/05-ECONOMY-GOVERNOR.md](../../plans/05-ECONOMY-GOVERNOR.md) §8 / D-037 / D-049  
Oracle: [progress/S10-AI-WORKERS.md](S10-AI-WORKERS.md) S10-3

## Outcome

バニラ商人 GUI を使わず、独自チェスト GUI で村人取引をふぐコイン化する。

- **エメラルド買い**: 全額コイン（Oracle / fallback + バニラ Δ）
- **ぶつぶつ（item↔item）**: 個数寄せ → 残差は全部コイン（D-049）

## 範囲

| 含む | 含まない |
|------|----------|
| 右クリック → バニラ cancel → GUI | sneak+右クリックでバニラ退避 |
| Oracle / fallback × バニラ factor（demand/special/reputation/HoV） | shop 看板側購読 |
| **uses 上限**（売り切れ＝restock待ち） | 独自 restock タイマー |
| 購入後 uses+1 / 村人 XP / TRADING gossip | 混合レシピ（エメラルド+item）の高度按分 |
| ぶつぶつ: 個数寄せ + コイン残差 | 余剰コイン返却（D-049 どおりしない） |

## 価格（エメラルド買い）

`base` = Oracle(item) または `emeraldCount × emerald-fallback-minor`  
`amount = base + (adjustedEmeralds − baseEmeralds) × emerald-fallback-minor`

## 価格（ぶつぶつ D-049）

1. `V_receive` = Oracle(result)×個数（無ければ fallback）  
2. 渡す側はバニラ調整後の材料個数から開始  
3. 主材料を stack 上限まで増やして `V_give` を寄せる  
4. なお `V_receive > V_give` なら差額を全部コイン  
5. `V_give >= V_receive` なら追加コインなし（余剰返却なし）

## 素湧き村人

`AbstractVillager` 全対象。GUI に出るのは:

- 材料にエメラルドがある買い取引  
- エメラルドなしの item↔item（ぶつぶつ）

## モジュール

`fugu-villager-bridge` → `FuguVillagerBridge.jar`（`-StageNext`）
