# Fugu ガチャチケット resource pack（Minecraft / Paper 26.2）

Paper の `CustomModelData`（floats[0]）でレア別テクスチャを表示する。

## 26.2 注意

旧 `models/item/paper.json` の `overrides` は **効かない**。  
正本は `assets/minecraft/items/paper.json`（`range_dispatch` + `custom_model_data`）。  
`pack_format` / `min_format` = **88**。

## CMD 対応

| CMD | レア | モデル |
|-----|------|--------|
| 10001 | Common | gacha_ticket_common |
| 10002 | Uncommon | gacha_ticket_uncommon |
| 10003 | Rare | gacha_ticket_rare |
| 10004 | Epic | gacha_ticket_epic |
| 10005 | Legendary | gacha_ticket_legendary |
| 10006 | Ultimate | gacha_ticket_ultimate |
| 10007 | God | gacha_ticket_godlike |
| 10008 | Dirt | gacha_ticket_dirt |
| 10009 | かんたもりもり | gacha_ticket_morimori |
| 10010 | Poteto | gacha_ticket_poteto |
| 10011 | 極上 | gacha_ticket_gokujo |
| 11001 | `/menu` 郵便（空） | hub_mailbox |
| 11002 | `/menu` 郵便（未受取・赤丸） | hub_mailbox_pending |

`item_model` でも可: `fugu:mailbox` / `fugu:mailbox_pending`。

## Fugu Raid 専用アイテムモデル（`fugu_raid` 名前空間・全 31 種 / 16×16 RGBA）

`ItemMeta#setItemModel(NamespacedKey)` で適用（パック未適用時はバニラアイコンへ自動フォールバック）。

- **換金お宝（遺物）25 種**: `fugu_raid:t1_*`（5 種）〜 `fugu_raid:t5_*`（5 種）→ `assets/fugu_raid/textures/item/artifact/<id>.png`
- **レイド内専用戦術アイテム 5 種**: `fugu_raid:tactical_medkit`, `tactical_extract_flare`, `tactical_smoke_bomb`, `tactical_sonar_compass`, `tactical_revive_syringe` → `assets/fugu_raid/textures/item/tactical/<kind>.png`
- **レイド鍵 1 種**: `fugu_raid:raid_key` → `assets/fugu_raid/textures/item/raid_key.png`
- 再生成スクリプト: `distribution/spikes/raid-textures/generate_raid_item_textures.py`

## ビルド

```powershell
.\distribution\scripts\build-gacha-resourcepack.ps1
```

出力: `distribution/resourcepack/FuguGachaTickets.zip`  
**`Compress-Archive` は使わない**（Windows だと `\` 区切りになり Minecraft がアセットを読めない）。

`-StageNext` で `resourcepacks/FuguGachaTickets.zip` にコピーされ、FuguGacha が port 8165 で配信する。
