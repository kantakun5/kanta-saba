# 村人 Oracle — ホストスモーク

更新: 2026-08-09  
前提: S10-3 Oracle に diamond/iron 等があること（`/fuguai prices`）

## 起動

stage `-StageNext`（`FuguVillagerBridge.jar`）後 **Paper 再起動**。

## 手順（emerald + ぶつぶつ）

```text
/fuguvillager status
/fuguvillager spawn-smoke
/give @s coal 64
# FuguSmokeOracle を右クリック
# lore: DIAMOND/IRON = コイン買い
# lore: DIAMOND ぶつぶつ = 渡す COAL×N + 追加コイン
# COAL を渡して交換 → 個数減・コイン減・DIAMOND 入手
```

期待:
- 通常右クリックでバニラ商人 GUI が開かない（sneak+右クリックで退避）
- ぶつぶつ: `渡す: COAL×…` + `追加コイン: …`（D-049）
- COAL 不足なら材料不足メッセージ
- uses 上限で売り切れ

**LIVE PASS 2026-08-09** — BRICK fallback / Oracle diamond 購入。

**vanilla adjust（感度修正）** — エメラルド Δ×fallback。

**D-049 ぶつぶつ LIVE PASS 2026-08-09** — `COAL×64 + coin 38.00 → DIAMOND×1`（oracle/fallback+qty+coin）uses 1/4。
