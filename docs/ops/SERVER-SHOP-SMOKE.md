> [!WARNING]
> **廃止済みモジュール（2026-12-05 B-142）**: `fugu-server-shop`（`FuguServerShop.jar`）は **B-142 で `fugu-villager-bridge`（`/shop` 9 人トレーダーハブ）へ完全統合・削除済み** です。以下は過去の歴史記録として残しています。  
> 最新のショップ仕様・UI・確認手順は [B-142](../batches/B-142-SHOP-TO-VILLAGER-UNIFICATION.md) / [B-145](../batches/B-145-SHOP-UI-AI-HAGGLE-TRADER-V2.md) / [USER-REAL-CLIENT-TEST-CHECKLIST.md](USER-REAL-CLIENT-TEST-CHECKLIST.md) を参照してください。

# サーバー GUI ショップ — ホストスモーク

更新: 2026-08-13  
前提: FuguCore ACTIVE、Oracle seed（`/fuguai prices` に diamond/iron/ender_pearl 等）

## 起動

stage `-StageNext`（`FuguServerShop.jar`）後 **Paper 再起動**。Worker は任意（価格は Oracle を読むだけ）。

## 手順

```text
/shop
# カテゴリ（鉱石/作物/ブロック/ドロップ）をクリック
# 購入モード（緑）でダイヤモンドを左クリック ×1
# 残高が減り、アイテムが入る
/shop sell   # 買取モードで開く
# 下のインベントリのアイテムをクリック → なんでも買い取り
# エンチャント付きは「レベル合計 × 20 ふぐコイン」が加算される
# カタログ側の左クリックはバニラまとめ売り（エンチャントなし）
# シフト: そのスロット全部
# カテゴリ「バックパック」→ Common〜Legendary を仮価格で購入（SINK）
# カテゴリ「ガチャチケット」→ Common 100コイン・日5枚（/gacha buy と同じ）
# 空バッグは買取 80%。中身ありは拒否
```

期待:
- 購入は **SINK**（通貨が消える）。買取は **SOURCE**（発行）
- 購入額 > 買取額（往復で損。既定 120% / 80%）
- エンチャントは **買取のみ**（店では売らない）。加算はレベル合計 × 20 コイン（Sharpness V = +100）
- バッグ仮価格: Common 25,000 / Uncommon 80,000 / Rare 250,000 / Epic 800,000 / Legendary 2,500,000
- Common ガチャチケット: **100** ふぐコイン・日5枚（`/gacha buy` と同じ上限）
- 中身のあるシュルカー／バンドル／バッグは拒否
- 価格 lore は Oracle（`/fuguai prices` と同じ version）。バッグはリスト価格
- 残高不足・所持なし・インベ満杯で残高/在庫が変わらない
- カタログのシフトクリックは ×16（バッグは常に ×1）

## 経済 AI（同時強化）

```text
/fuguai export    # src/sink が正の mint/burn、catalog= が数十件
/fuguai pull      # 提案の current が live catalog
/fuguai prices
```

- `sourceVolumeMinor` = 直近24h の `system:source` 発行
- `sinkVolumeMinor` = 直近24h の `system:sink` 焼却（ショップ購入が入る）
- heuristic / Kimi は catalog の live 価格を `current` に使う（diamond=100 固定ではない）
