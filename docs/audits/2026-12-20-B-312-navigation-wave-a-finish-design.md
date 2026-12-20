# B-312 設計メモ: 導線再編 Wave A 残務（HubCatalog 最終整理）

- 作成日: 2026-12-20
- 計画書: [B-312-NAVIGATION-WAVE-A-FINISH.md](../batches/B-312-NAVIGATION-WAVE-A-FINISH.md)
- 旧計画: [B-236-NAVIGATION-WAVE-A-MENU-AND-KEYS.md](../batches/B-236-NAVIGATION-WAVE-A-MENU-AND-KEYS.md)
- 対象: `fugu-command-hub`（`HubCatalog.java`・`plugin.yml` とテスト 3 本）、`docs`

## 1. 確定カタログ（88 エントリ）

### 1.1 カテゴリ（順序・表示）

| # | ID | 表示タイトル | 短縮 | 説明（方針） |
|---:|---|---|---|---|
| 1 | `rewards` | 報酬・郵便 | 報酬 | 現行維持 |
| 2 | `shop` | お店・取引 | お店 | 現行維持（`pay` は `/pay` 不在のため追加しない） |
| 3 | `economy` | 経済・仕事・相場 | 経済 | 説明に仕事・生活職を含める |
| 4 | `combat` | 職業・戦闘 | 戦闘 | 説明を実収録（戦闘メニュー・クラス・ロードアウト・スキル鍛冶・統合パッシブ・進捗・強化モブ・戦利品コマバトル）に整合 |
| 5 | `adventure` | 冒険・移動 | 冒険 | 現行維持（レイドは `raid_ui`/`raid_status` に集約） |
| 6 | `gear` | 装備・クラフト・ペット | 装備 | 鍛造・錬金・料理・AI ブロック生成・ペット・保険を含む説明へ更新（「料理」文言は B-240 テストのため維持） |
| 7 | `casino` | ガチャ・カジノ・遊技 | 遊技 | ガチャ・2D カジノ・3D ラウンジ・スロット確率に集約 |
| 8 | `social` | 音楽・映像・ソーシャル | 音楽 | 現行維持 |
| 9 | `settings` | 表示・設定 | 設定 | 現行維持（`onboarding_guide` / `adventure_guide` 保持） |
| OP | `admin` | OP専用・管理 | OP専用 | 現行 20 件不変 |

### 1.2 エントリ確定一覧（カテゴリ内の順序）

- **rewards（6）**: loginreward, onlinebonus, daily, achievements, fugu_claim, fugu_mailbox（不変）
- **shop（6）**: shop, fugushop_list, fugushop_browse, villager_prices, trade, auction（不変）
- **economy（11）**: `kasegi`, **`jobs_browse`（combat から移設）**, **`jobskill`（combat から移設）**, `fugu_balance`, `kabu`, `kabu_news`, `bukka`, `tax`, `baltop`, `minionsell`, `life`
- **combat（8）**: **`combat_hub`（新規）**, `combat_class`, `combat_loadout`, `combat_skillforge`, `combat_passives`（文言更新）, `progress`, `elite`, **`koma_loot`（新規）**（`runes` 削除、`jobs_browse`/`jobskill` は economy へ）
- **adventure（8）**: `hunt`, `raid_ui`, `raid_status`, `rtp`, `mirror`, `difficulty`, `fishing`, `fugu_map`（`raid`/`raid_start`/`raid_join` 削除）
- **gear（10）**: `bag`, `craftlevel`, **`enchant_forge`（新規）**, **`alchemy`（新規）**, `cooking`, **`block_studio`（新規）**, `pet`, `deathkeep`, `deathcoords`, `bottle_exp`
- **casino（4）**: `gacha`, `casino`, **`lounge`（新規）**, `slot_odds`（`blackjack`/`coinflip`/`slot_play` 削除）
- **social（10）**: `jukebox_ui`, `jukebox_sync`, `fugu_tv`, `soundboard`, `matome`, `coords_gui`, `media_status`, `gsit_sit`, `gsit_lay`, `fugu_party`（順序は現行を維持。`fugu_tv` は既存位置のままでもよいが、旧表に合わせ `jukebox_sync` の後に置く）
- **settings（5）**: `hud`, `hud_layout`, `chatsound`, `onboarding_guide`, `adventure_guide`（不変）
- **admin（20）**: 現行不変

### 1.3 新規 6 エントリの契約

文字数制約: summary <= 22 文字、detail <= 56 文字（`HubCatalogTest` 準拠）。`keepOpen=false`, `defaultPinned=false`, `opOnly=false`, `iconKind="ITEM"`。

| id | category | material | title | summary | detail | keywords | command | plugin | permission |
|---|---|---|---|---|---|---|---|---|---|
| `combat_hub` | combat | `DIAMOND_SWORD` | 戦闘メニュー | 戦闘の入口・各機能へ | 戦闘モード切替・訓練かかし・オート装備・マクロ・スタジオをまとめて開けます | せんとう めにゅー combat もーど かかし おーと そうび まくろ すたじお | `combat` | `FuguCombat` | `fugu.combat.use` |
| `koma_loot` | combat | `GOLDEN_APPLE` | 戦利品コマバトル | コマを集めてバトル・換金 | 倒したモブのコマを集めてコマバトル・換金・図鑑報酬を確認できます | せんりひん こま ばとる loot かへい ほうしゅう ずかん | `loot` | `FuguMobBridge` | `` |
| `enchant_forge` | gear | `ANVIL` | エンチャント鍛造 | 鍛造・合成・2048Lv | エンチャントの移植・合成・砥石や鍛冶台連携を専用UIで操作できます | えんちゃんと たんぞう forge きょうか ごうせい かなとこ 2048 | `forge` | `FuguEnchantBridge` | `` |
| `alchemy` | gear | `CAULDRON` | 禁断の錬金炉 | 全23種ロマン霊薬・ランク図鑑 | 王殺しの霊薬4種を含む錬金・調合と霊薬図鑑を専用UIで操作できます | きんだん れんきんろ alchemy れいやく ろまん ずかん ちょうごう | `alchemy` | `FuguPotions` | `fugu.potions.use` |
| `block_studio` | gear | `BRICKS` | AIブロック生成 | AIでカスタムブロックを生成 | AIでオリジナルブロックを生成・編集・公開して入手できます | えーあい ぶろっく せいせい blockstudio block studio かいはつ こうかい | `blockstudio` | `FuguBlocks` | `fugu.blocks.use` |
| `lounge` | casino | `DARK_OAK_SLAB` | 3Dラウンジ＆対面勝負 | ビリヤード・ダーツ・カード・ルーレット | 3Dビリヤード・ダーツ・カード・ルーレット・ブラックジャック・人生ゲームで対人対戦できます | らうんじ 3d lounge びりやーど だーつ かーど るーれっと じんせいげーむ こいんとす | `lounge` | `FuguLounge` | `fugu.lounge.use` |

- 実装時に文字数（summary/detail）を `HubCatalogTest` の自動検査で必ず確認し、超過時は意味を保って短縮する。実測（実装後）: `combat_hub` 10/37、`koma_loot` 12/32、`enchant_forge` 12/33、`alchemy` 16/33、`block_studio` 14/29、`lounge` 19/45（summary/detail 文字数）。
- `koma_loot` の detail は <=56 文字に調整（上記は 33 文字程度）。`keywords` はひらがな検索語を含める。
- `enchant_forge` / `koma_loot` は権限空白（プラグインガード + コマンド既定権限なし）。`block_studio` は `FuguBlocks` 未導入環境で `HubGui.visible` が自動非表示。

### 1.4 変更する既存エントリ

- `combat_passives`: title `統合ルーン・パッシブ`、summary `458ノード3ツリーを確認`、detail `旧攻撃ルーンを統合した458ノード3ツリーのパッシブ効果を確認できます`、keywords に `458` / `つりー` / `るーん` を追加。command `passives`, plugin `FuguCombat`, permission `fugu.combat.use` 不変。
- `jobs_browse` / `jobskill`: 内容（素材・コマンド・プラグイン・権限・文言）は不変で `categoryId` のみ `economy` へ変更し、economy の `kasegi` 直後へ移動。
- 削除: `runes`, `raid`, `raid_start`, `raid_join`, `blackjack`, `coinflip`, `slot_play`。
- `casino`（既存 entry）と `gacha` の体裁は不変。`lounge` を `casino` entry と `slot_odds` の間に追加。

### 1.5 `HOME_RECOMMENDED`

```java
List.of("kasegi", "shop", "loginreward", "daily", "bag", "gacha", "hunt", "raid_ui")
```

- 8 枠（`HubGui.HOME_SLOTS` の長さ）を維持。旧 `raid_start` を除去し `raid_ui` に置換、先頭に `kasegi` を配置、`jukebox_ui` はホームから外す（social エントリには残る）。
- `HubCatalogTest` の `onboarding_guide` / `adventure_guide` / `fugu_tv` 非含有一条は維持し、`HOME_RECOMMENDED` 完全一致期待値を上記へ更新。

### 1.6 テスト更新

- `HubCatalogTest`:
  - エントリ件数 89→88、カテゴリ件数（economy 11, combat 8, adventure 8, gear 10, casino 4、他不変）。
  - `coversEveryPlayerFacingCommand` の期待コマンドから削除済み（`runes`, `raid`, `raid start`, `raid join`, `blackjack`, `coinflip`, `casino slot`）を除外し、新規（`combat`, `loot`, `forge`, `alchemy`, `blockstudio`, `lounge`）を追加。`slot_odds`（`slot odds`）は残ることを確認。
  - `mainBranchEntriesKeepTheirContract` の `raid` 検証を削除/`raid_ui` 等へ置換、`casino` 等の既存契約維持。
  - `mailboxAndHomeHighlightsMatchTheChestContract` の `HOME_RECOMMENDED` 期待値更新、keepOpen 集合（`slot_play` 削除、新規は false、`fugu_party` 等既存維持）更新。
  - 新規テスト追加: 変更後カタログの配置（jobs が economy、combat_hub/koma_loot、enchant_forge/alchemy/block_studio、lounge）、削除 7 件の不在、新規 6 件のメタデータ/文字数/権限/プラグインガード（`FuguBlocks` 不在で block_studio 非表示）、`HOME_RECOMMENDED` 8 件と全 ID の存在・`kasegi` 先頭・`raid_ui` 含む/`raid_start` 不含、`/pay` エントリ不在。
  - 旧テスト名・コメントの「B-236 unimplemented」表現は「B-236/B-312 実装済み」に整合させる。
- `HubProtocolTest`: entries 件数 89→88。
- `HubWireCodecTest`: entries 件数 89→88。
- 既存 `HubCatalogTest` の他テスト（B-239/B-240/B-245c/B-255/B-302/B-234b-2/B-287/B-242c 等）は契約不変のまま PASS させる。`fishing`, `life`, `cooking`, `fugu_map`, `fugu_party`, `fugu_tv`, `minionsell` 等のカテゴリ・フィールド期待値は変更しない。

### 1.7 影響範囲外

- `HubGui.java` / `HubChannelHandler.java` / `HubWireCodec.java` / `fugu-companion-*` / `fugu-lounge` / 各提供元プラグイン / `distribution` は無変更。ただし `fugu-command-hub/src/main/resources/plugin.yml` の `softdepend` に `FuguLounge`・`FuguBlocks` を追加する（全エントリ plugin の収載要件・プラグイン有効性ガード用。コマンド・権限は不変）。
- コマンド後方互換: 削除するのはカタログ行のみ。各プラグインの `plugin.yml` とコマンド実装は不変。

## 2. 検証計画

1. 単体: `gradlew :fugu-command-hub:test --rerun-tasks --no-daemon` → JUnit XML 集計・ログを `docs/audits/2026-12-20-B-312-evidence/` へ。
2. Stage 1 ライブ: 予約キュー経由の隔離スロット（`slot-2`/`slot-3` 優先）で事前 SHA-256 バックアップ→`stage-prod-26.2.ps1 -StageNext -StageS5 -StageS6F -StageS9 -StageS10`→`live-test.ps1 -Scenario b135-menu-hub` 2 回連続 PASS→完全復元・リース解放。
3. 独立パトロール 4 体（Ember×3＋Savant×1）→検証記録作成・`CLOSED PASS` 化→`main` 統合・`STATUS.md`/`NEXT-CONTEXT.md` 更新。
