# Fugu Minecraft UI デザインシステム v2（案C `/menu` 超忠実・共通ガイド）

更新: 2026-12-05（**B-147 ユーザー確定基準: 案C `/menu` 超忠実スロット棚＋スリム 3D ドック**）  
参照モック: [03-plan-c-menu-chest-dense.png](mockups/b147/03-plan-c-menu-chest-dense.png)（4 案比較: [00-compare-4way.png](mockups/b147/00-compare-4way.png)）  
適用対象: **Fugu Companion のカスタム画面（`Screen` / HUD / オーバーレイ）** および **Paper 側チェスト GUI（`/menu` 等）**  
実装基盤: `dev.fugu.companion.client.ui.McUiPalette`（色トークン正本） / `dev.fugu.companion.fabric.client.McGuiChrome`（MC 26.2 実スプライト＆描画プリミティブ）

> **目的**: 今後どの新機能・画面を実装しても、ネオン／サイバーパンク風にも単色フラット Win95 風にも振れず、**`/menu`（バニラ 54 チェスト）・インベントリ・村人取引と同じ「ちょうどいいマイクラの塩梅」** で統一するための共通デザイン正本。

---

## 1. デザイン原則（必ず守る 6 カ条）

1. **コンパクト浮遊ウィンドウで「マイクラ世界の中」に留める**
   - 画面の 95% を塞ぐ全画面ボードは禁止。基準サイズは **`442×256` 論理 px**（1280×720 / GUI Scale 2 で約 `884×512` 物理 px、画面面積の約 65〜72%）。
   - ウィンドウの周囲 4 辺から背後のマイクラ 3D ワールドがはっきり透けて見える（`SCREEN_DIM_TOP = 0x90101010`〜`SCREEN_DIM_BOTTOM = 0xA8101010`）ことで、`/menu` と同じ軽快な浮遊感を保つ。
   - 機能が大きく分かれる画面は、1 枚の巨大板にせず **「スリムな左ドック＋右チェスト棚」の 2 独立コンテナ（ギャップ 4px）** として並べる。
2. **単色フラット（Win95 化）を禁止し、マイクラ純正テクスチャ＆スプライトを使う**
   - メイン石コンテナ（`#C6C6C6`）には必ず **`minecraft:textures/block/stone.png` の微細石目（約 10% ブレンド）** を重ねて質感を与える。
   - アイテム枠は **`container/slot`**（ホバー時は `container/bundle/slot_highlight_back` / `front`）、ゲージは **`container/villager/experience_bar_*`**、見出し帯は **`spruce_planks.png`**、3D ステージは **`dark_oak_planks.png`＋`oak_planks.png`＋ランタン暖光** など、マイクラの実素材で組み上げる。
3. **ネオン・サイバーパンク表現を完全禁止する**
   - ❌ 黒紺背景（`#0B101B` / `#0F172A`）、蛍光シアン／エメラルド／マゼンタ枠線、足元発光リング。
   - ❌ 巨大な空白グレーカード（面積の 6 割が空き地＋文字切れ `[UNCO...]`）。
4. **`/menu` 流の「高密度スロット棚＋短縮値札＋純正紫枠ツールチップ」を標準にする**
   - 商品・アイテム一覧は **5 列×4 段（20 スロット）** 相当のコンパクトなスロットタイルを `#8B8B8B` 凹み井戸へ隙間なく並べる。
   - タイル内は **「色鮮やかなアイテムアイコン（主役）＋下部の極小暗色値札ピル（`¥24.2k` / `+¥1.7k` / `売切`）＋左肩の最小記号（`Lv.3` / `★`）」** のみに絞り、長い商品名や割引内訳・説明文はすべて **Mojang 純正ダーク紫枠ツールチップ（`setComponentTooltipForNextFrame`）** へ委ねる。
5. **明暗のコントラストとシャドウ規則を厳守する**
   - **明背景（`#C6C6C6` 石面・`#ECE4D0` 羊皮紙）**: 濃いインク色＋ **ドロップシャドウなし（`shadow=false`）**。
   - **暗背景（トウヒ木ヘッダ・暗色値札 `#26262A`・残高ピル `#1A1A1C`・ツールチップ）**: 明るい白・純正 `ChatFormatting.GOLD`（`#FFAA00`）・`GREEN`（`#55FF55`）・サンゴ赤（`#FF6B6B`）＋ **ドロップシャドウあり（`shadow=true`）**。
   - すべての主要文字組み合わせで **WCAG AA（4.5:1 以上）** を `McUiPaletteTest` で自動検証する。
6. **タブは上端一体型のクリエイティブ式タブ、無効ボタンは控えめな薄石で沈める**
   - 画面切替タブは右チェスト棚の上辺に載る **上端一体型石タブ（`McCreativeTabButton`）** とし、選択タブは下の `#C6C6C6` とシームレスに繋げて上端に暖色オーク金（`#E0A838`）を 1px 添える。
   - `#C6C6C6` 上の無効ボタン（ページ送り `< 前` / `次 >` 等）は暗い黒箱にせず、**控えめな薄石（`McLightDisabledButton`: `#A8A8A8` 面＋`#4A4A4A` 文字）** で自然に沈める。

---

## 2. カラートークン正本（`McUiPalette`）

### 2.1 背景・コンテナ石パネル・上端タブ

| トークン名 | ARGB | Hex | 用途・備考 |
|---|---:|---|---|
| `SCREEN_DIM_TOP` | `0x90101010` | `#101010` (56%) | 画面暗幕上端（背後のマイクラ世界が心地よく透ける） |
| `SCREEN_DIM_BOTTOM` | `0xA8101010` | `#101010` (66%) | 画面暗幕下端 |
| `PANEL_BG` | `0xFFC6C6C6` | `#C6C6C6` | メインコンテナ石面（上に `stone.png` を `STONE_GRAIN_TINT` で微細重ね） |
| `STONE_GRAIN_TINT` | `0x1CFFFFFF` | `#FFFFFF` (11%) | `stone.png` 微細石目オーバーレイ乗算色 |
| `PANEL_OUTLINE` | `0xFF000000` | `#000000` | 1px ピクセル角落とし外枠 |
| `PANEL_BEVEL_LIGHT` | `0xFFFFFFFF` | `#FFFFFF` | 左上 2px 立体ハイライト |
| `PANEL_BEVEL_DARK` | `0xFF555555` | `#555555` | 右下 2px 立体シャドウ |
| `DIVIDER_DARK` | `0xFF555555` | `#555555` | 彫り込み区切り線（上／左 1px） |
| `DIVIDER_LIGHT` | `0xFFFFFFFF` | `#FFFFFF` | 彫り込み区切り線（下／右 1px） |
| `CREATIVE_TAB_INACTIVE` | `0xFFA6A6A6` | `#A6A6A6` | 非選択クリエイティブ式上端タブ面 |
| `CREATIVE_TAB_HOVER` | `0xFFB8B8B8` | `#B8B8B8` | ホバー中の非選択タブ面 |
| `CREATIVE_TAB_GOLD` | `0xFFE0A838` | `#E0A838` | 選択中タブ上端の暖色オーク金ライン |
| `TAB_ACTIVE_GOLD` | `0xFFD4961C` | `#D4961C` | 汎用ボタン型タブの選択下線 |
| `TAB_ACTIVE_LIGHT` | `0xFFFFF4C2` | `#FFF4C2` | 選択タブ内の極薄ハイライト |

### 2.2 凹み井戸・高密度スロットタイル・石カード・無効ボタン

| トークン名 | ARGB | Hex | 用途・備考 |
|---|---:|---|---|
| `WELL_BG` | `0xFF8B8B8B` | `#8B8B8B` | チェスト棚の凹み井戸・18×18 スロット内面 |
| `SLOT_SHADOW` | `0xFF373737` | `#373737` | 凹み左上 1px 影 |
| `SLOT_LIGHT` | `0xFFFFFFFF` | `#FFFFFF` | 凹み右下 1px 光 |
| `SLOT_HOVER_OVERLAY` | `0x68FFFFFF` | `#FFFFFF` (41%) | ホバー時の純正半透明白ハイライト |
| `SLOT_TILE_BG` | `0xFFB6B6B6` | `#B6B6B6` | 案C 高密度スロットタイルの通常面 |
| `SLOT_TILE_OUTLINE` | `0xFF707070` | `#707070` | 案C スロットタイルの控えめ外枠 |
| `SLOT_TILE_HOVER` | `0xFFDAD4C2` | `#DAD4C2` | 案C スロットタイルホバー面（外枠 `#FFFFFF`） |
| `SLOT_TILE_LOCKED` | `0xFF9A9A9A` | `#9A9A9A` | 案C ロック・売切スロットタイル面（外枠 `#5C5C5C`） |
| `SLOT_TILE_LOCKED_OUTLINE` | `0xFF5C5C5C` | `#5C5C5C` | ロックタイル外枠 |
| `CARD_BG` | `0xFFC6C6C6` | `#C6C6C6` | Hub・納品など汎用石カード通常面 |
| `CARD_BG_HOVER` | `0xFFDAD6C8` | `#DAD6C8` | 汎用石カードホバー面 |
| `CARD_BG_DISABLED` | `0xFFA4A4A4` | `#A4A4A4` | 汎用石カード無効面 |
| `CARD_OUTLINE` | `0xFF373737` | `#373737` | 汎用石カード枠 |
| `CARD_OUTLINE_HOVER` | `0xFFFFFFFF` | `#FFFFFF` | 汎用石カードホバー枠 |
| `CARD_BEVEL_LIGHT` | `0xFFEAEAEA` | `#EAEAEA` | 汎用石カード左上 1px 光 |
| `CARD_BEVEL_DARK` | `0xFF6B6B6B` | `#6B6B6B` | 汎用石カード右下 1px 影 |
| `DISABLED_BTN_BG` | `0xFFA8A8A8` | `#A8A8A8` | `#C6C6C6` 上の控えめな無効ボタン面（`McLightDisabledButton`） |
| `DISABLED_BTN_OUTLINE` | `0xFF727272` | `#727272` | 無効ボタン 1px 外枠 |
| `DISABLED_BTN_LIGHT` | `0xFFBEBEBE` | `#BEBEBE` | 無効ボタン左上 1px 内光 |
| `DISABLED_BTN_DARK` | `0xFF8E8E8E` | `#8E8E8E` | 無効ボタン右下 1px 内影 |
| `DISABLED_BTN_TEXT` | `0xFF4A4A4A` | `#4A4A4A` | 無効ボタン文字（影なし） |

### 2.3 木製ヘッダ・ランタン露店 3D ステージ・羊皮紙・暗色値札＆残高ピル

| トークン名 | ARGB | Hex | 用途・備考 |
|---|---:|---|---|
| `WOOD_HEADER_TINT` | `0xFFA4968A` | `#A4968A` | `spruce_planks.png` 見出し帯の落ち着いた木材乗算色 |
| `WOOD_BORDER_DARK` | `0xFF24170E` | `#24170E` | 木製ヘッダ・露店枠の濃い木外枠 |
| `WOOD_BEVEL_LIGHT` | `0xFF8E6442` | `#8E6442` | 木製ヘッダ左上 1px 木ハイライト |
| `WOOD_BEVEL_DARK` | `0xFF362214` | `#362214` | 木製ヘッダ右下 1px 木シャドウ |
| `WOOD_HEADER_TEXT` | `0xFFFFF7E6` | `#FFF7E6` | 木製ヘッダ上の暖白文字（影あり・コントラスト ≥8:1） |
| `STALL_WALL_TINT` | `0xFF8A8075` | `#8A8075` | 露店背面 `dark_oak_planks.png` 乗算色 |
| `STALL_AWNING_TINT` | `0xFFB8A898` | `#B8A898` | 露店上部軒 `spruce_planks.png` 乗算色 |
| `STALL_COUNTER_TINT` | `0xFFC7B8A8` | `#C7B8A8` | 露店下部カウンター `oak_planks.png` 乗算色 |
| `STALL_LANTERN_GLOW_INNER` | `0x38FFB84D` | `#FFB84D` (22%) | ランタン周辺の控えめな暖光（非ネオン） |
| `STALL_LANTERN_GLOW_OUTER` | `0x16FF9E2C` | `#FF9E2C` (9%) | ランタン暖光の外縁 |
| `STAGE_BG_TOP` | `0xFF1F1E1C` | `#1F1E1C` | 汎用暗石ステージ上端フォールバック |
| `STAGE_BG_BOTTOM` | `0xFF2E2C28` | `#2E2C28` | 汎用暗石ステージ下端フォールバック |
| `STAGE_FLOOR_SHADOW` | `0x68000000` | `#000000` (41%) | 3D モデル足元の自然な接地影（発光禁止） |
| `STAGE_BADGE_BG` | `0xCC1E1D1B` | `#1E1D1B` (80%) | ステージ右上感情小札 |
| `PARCHMENT_BG` | `0xFFECE4D0` | `#ECE4D0` | セリフ・説明用の書見台羊皮紙面 |
| `PARCHMENT_BORDER` | `0xFF5C5244` | `#5C5244` | 羊皮紙 1px インク外枠 |
| `PARCHMENT_LIGHT` | `0xFFF8F3E6` | `#F8F3E6` | 羊皮紙左上 1px 内光 |
| `PARCHMENT_SHADOW` | `0xFFD2C7AE` | `#D2C7AE` | 羊皮紙右下 1px 内影 |
| `PARCHMENT_TEXT` | `0xFF2B241B` | `#2B241B` | 羊皮紙本文（影なし・コントラスト ~12:1） |
| `PARCHMENT_THINKING` | `0xFF7D4900` | `#7D4900` | 考え中／強調インク（影なし・コントラスト ≥4.5:1） |
| `COUNTER_BG` | `0xFF1A1A1C` | `#1A1A1C` | 残高ピル・通知帯の暗凹み面 |
| `MICRO_TAG_BG` | `0xFF26262A` | `#26262A` | 案C スロット直下のコンパクト値札ピル背景 |
| `MICRO_TAG_SHADOW` | `0xFF121214` | `#121214` | 値札ピル左上 1px 影 |
| `MICRO_TAG_LIGHT` | `0xFF48484E` | `#48484E` | 値札ピル右下 1px 光 |

### 2.4 タイポグラフィ・意味色・進捗バー

| トークン名 | ARGB | 置き先 | 影 | 用途 |
|---|---:|---|:---:|---|
| `TEXT_TITLE` | `0xFF404040` | `#C6C6C6` | なし | 棚見出し・ページ表記（バニラコンテナ標準） |
| `TEXT_PRIMARY` | `0xFF222222` | `#C6C6C6` | なし | 主ラベル・選択タブ文字・Hub 商人名 |
| `TEXT_SECONDARY` | `0xFF555555` | `#C6C6C6` | なし | 補足・スロット数・フッターヒント |
| `TEXT_MUTED` | `0xFF6B6B6B` | `#C6C6C6` | なし | 補助メタ情報 |
| `TEXT_ON_DISABLED` | `0xFF333333` | `#A4A4A4` | なし | 無効／未訪問カード上の文字（WCAG AA ≥4.5:1） |
| `TEXT_PRICE_GOLD` | `0xFF754400` | `#C6C6C6` | なし | 明面上の報酬額・割引強調（WCAG AA ≥4.5:1） |
| `TEXT_SELL_GREEN` | `0xFF145E25` | `#C6C6C6` | なし | 明面上の残交渉回数・解放済み（WCAG AA ≥4.5:1） |
| `TEXT_ACCENT_BLUE` | `0xFF1B5482` | `#C6C6C6` | なし | 明面上のエンチャ査定・検索元表示（WCAG AA ≥4.5:1） |
| `TEXT_DANGER` | `0xFF680D0D` | `#C6C6C6`/`#9A9A9A` | なし | ロック左肩 `Lv.3`・売切・割増（WCAG AA ≥4.5:1） |
| `DARK_TEXT_PRIMARY` | `0xFFF2F2F2` | 暗面 | あり | 暗面上の白文字 |
| `DARK_TEXT_MUTED` | `0xFFB8B4AA` | 暗面 | あり | バッジ等の補助文 |
| `DARK_GOLD` | `0xFFFFAA00` | 暗面 | あり | 残高 `¥...`・通常価格値札（純正 `ChatFormatting.GOLD`） |
| `DARK_YELLOW` | `0xFFFFFF55` | 暗面 | あり | 通知帯（純正 `ChatFormatting.YELLOW`） |
| `DARK_GREEN` | `0xFF55FF55` | 暗面 | あり | 割引価格値札・売却価格値札・上機嫌（純正 `GREEN`） |
| `DARK_AQUA` | `0xFF55FFFF` | 暗面 | あり | 思考中・エンチャ `★`（純正 `AQUA`） |
| `DARK_RED` | `0xFFFF5555` | 暗面 | あり | 不機嫌バッジ（純正 `RED`） |
| `DARK_CORAL_RED` | `0xFFFF6B6B` | `#26262A` | あり | ロック・売切値札ピル文字（WCAG AA ≥4.5:1） |
| `BAR_TRACK` | `0xFF555555` | 凹み枠 | — | 進捗バー空トラック |
| `BAR_GOOD` | `0xFF4CC348` | 凹み枠 | — | 良好・達成（村人 XP 緑） |
| `BAR_MID` | `0xFFD69B24` | 凹み枠 | — | 中間（暖金） |
| `BAR_LOW` | `0xFFC44040` | 凹み枠 | — | 低下・危険（レンガ赤） |
| `BAR_HIGHLIGHT` | `0x40FFFFFF` | 進捗バー上端 | — | 1px 光沢ハイライト |

### 2.5 カテゴリ／商人アクセント（マイクラ羊毛・旗染料ベース）

> **使用上限**: 木製ヘッダや Hub カードの **左端 2〜3px 染料リボン** のみ。全面着色・ネオン枠線への転用禁止。

| ID / 用途 | 色イメージ | ARGB | Hex |
|---|---|---:|---|
| `general`（旅商人／自然） | 森の緑 | `0xFF3A7D44` | `#3A7D44` |
| `blackmarket`（闇市／希少） | 深い臙脂 | `0xFF8C2D38` | `#8C2D38` |
| `potion`（薬屋／錬金） | 落ち着いた紫 | `0xFF6E4494` | `#6E4494` |
| `weapons`（武器／鍛冶） | 鍛冶の銅 | `0xFF9E4B1E` | `#9E4B1E` |
| `armor`（防具／鋼鉄） | 鉄青 | `0xFF3E618C` | `#3E618C` |
| `food`（食料／暖色） | 焼きパン茶 | `0xFFA66321` | `#A66321` |
| `ores`（鉱石／資源） | 青緑鉱石 | `0xFF247870` | `#247870` |
| `magic`（魔法／エンチャント） | ラピス藍 | `0xFF3B4D9B` | `#3B4D9B` |
| `blocks`（建築／ブロック） | 苔石緑 | `0xFF4E7A38` | `#4E7A38` |
| `ACCENT_NONE` / `DEFAULT_TRADER_ACCENT` | なし / 既定緑 | `0` / `0xFF3A7D44` | — / `#3A7D44` |

---

## 3. マイクラ 26.2 実スプライト＆テクスチャ対応表（`McGuiChrome`）

| パーツ | 使用する MC 26.2 純正アセット | `McGuiChrome` メソッド |
|---|---|---|
| 石目コンテナ外枠 | `textures/block/stone.png`（微細 11% 重ね）＋`generic_54` 4 隅カットベベル | `drawTexturedContainerPanel(...)` |
| 上端クリエイティブ式タブ | 選択タブ一体融合＋暖色オーク金 `#E0A838` 上端ライン | `McCreativeTabButton` |
| 木製見出し帯 | `textures/block/spruce_planks.png`＋木枠ベベル＋2px 染料リボン | `drawWoodHeaderBar(...)` |
| ランタン木製露店 3D 枠 | `dark_oak_planks.png`＋`spruce_planks.png` 軒＋`oak_planks.png` 棚＋`Items.LANTERN`＋暖光 | `drawLanternWoodStall(...)` |
| 村人 XP 機嫌／進捗バー | `container/villager/experience_bar_background` / `experience_bar_current` | `drawVillagerMoodBar(...)` |
| 18×18 純正スロット | `container/slot`＋ホバー時 `container/bundle/slot_highlight_back` / `front` | `drawVanillaItemSlot(...)` |
| 案C 高密度スロットタイル | `#B6B6B6` タイル＋18×18 スロット＋下部 `#26262A` 短縮値札ピル | `drawDenseSlotTile(...)` + `drawMicroPriceTag(...)` |
| エメラルド残高ピル | `#1A1A1C` 暗凹み枠＋`Items.EMERALD`＋`DARK_GOLD` 残高 | `drawBalancePillWithEmerald(...)` |
| 書見台羊皮紙吹き出し | `#ECE4D0` 面＋`#5C5244` 枠（ポインタ有無選択可） | `drawParchmentSpeechBox(...)` |
| 控えめ無効ボタン | 有効時は純正 `Button`、無効時は `#A8A8A8` 薄石 | `McLightDisabledButton` |

> **実装注記（MC 26.2 `WithInactiveMessage` 対策）**: MC 26.2 の `AbstractButton`（`AbstractWidget$WithInactiveMessage`）は `!this.active` 時に `getMessage()` へ `#A0A0A0` スタイルを自動付与する。カスタム `Button` サブクラス（`McCreativeTabButton` / `McLightDisabledButton` 等）で文字色を指定するときは `Component` のまま渡さず、`getMessage().getString()` で素の文字列を取り出して `g.text(font, label, ...)` で描画すること。

---

## 4. 新機能での実装テンプレート（Companion `Screen`）

新しい画面を作るときは、以下の案C テンプレートを基準に組み立てる。

```java
// init(): 上端タブは McCreativeTabButton、ページ送り等は McLightDisabledButton を使う
tabBuyBtn = addRenderableWidget(
        new McGuiChrome.McCreativeTabButton(tx, tabY, tabW, tabH, Component.literal("購入"),
                b -> switchTab("BUY"), () -> "BUY".equals(activeView)));
prevBtn = addRenderableWidget(
        new McGuiChrome.McLightDisabledButton(px, py, 34, 15, Component.literal("< 前"), b -> step(-1)));

@Override
public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
    McGuiChrome.drawScreenBackdrop(g, width, height); // 周囲のワールドが透ける控えめ暗幕
}

@Override
public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
    // 1. コンパクト浮遊 2 コンテナ（石目テクスチャ付き #C6C6C6）
    McGuiChrome.drawTexturedContainerPanel(g, leftDock.x(), leftDock.y(), leftDock.width(), leftDock.height());
    McGuiChrome.drawTexturedContainerPanel(g, rightTray.x(), rightTray.y(), rightTray.width(), rightTray.height());

    // 2. 左ドック: トウヒ木見出し + ランタン木製露店3D枠 + 村人XPバー + 羊皮紙ボックス
    McGuiChrome.drawWoodHeaderBar(g, hx, hy, hw, 16, McUiPalette.traderAccent(id));
    McGuiChrome.drawLanternWoodStall(g, sx, sy, sw, sh);
    McGuiChrome.drawVillagerMoodBar(g, mx, my, mw, 5, mood / 100f, mood);
    McGuiChrome.drawParchmentSpeechBox(g, bx, by, bw, bh, 0, false, false);

    // 3. 右チェスト棚: タイトル(#404040) + エメラルド残高ピル + 5x4 高密度スロット井戸
    g.text(font, "棚タイトル", tx, ty + 3, McUiPalette.TEXT_TITLE, false);
    McGuiChrome.drawBalancePillWithEmerald(g, font, balX, balY, balW, 15, "¥165,356");
    McGuiChrome.drawInsetWell(g, gridX - 2, gridY - 2, gridW + 4, gridH + 4, McUiPalette.WELL_BG);
    for (Cell c : cells) {
        McGuiChrome.drawDenseSlotTile(g, c.x(), c.y(), c.w(), c.h(), hovered, locked);
        McGuiChrome.drawVanillaItemSlot(g, slotX, slotY, hovered && !locked, locked);
        g.item(stack, slotX + 1, slotY + 1);
        McGuiChrome.drawMicroPriceTag(g, font, tagX, tagY, tagW, 11, shortPrice, priceColor);
    }

    // 4. ウィジェット描画（タブは本体と一体融合）＋純正紫枠ホバーツールチップ
    super.extractRenderState(g, mouseX, mouseY, partialTick);
    if (!tooltip.isEmpty()) g.setComponentTooltipForNextFrame(font, tooltip, mouseX, mouseY);
}
```

---

## 5. Paper サーバー側チェスト GUI（`/menu` 等）の統一ルール

> **設計方針（2026-12-06 確定）**: サーバー参加には **Fugu Companion（Fabric 26.2 Mod）の導入が必須**（バニラ未導入では参加不可）。今後の新機能・UI も Companion 導入前提で設計してよく、**非 Mod 向け代替チェスト GUI の新規作成は必須としない**（新規画面は原則 §4 の Companion 専用画面 `Screen` / HUD として設計する）。  
> 本節は、既存のサーバー側 `Inventory` GUI（`/menu` チェスト・各機能の `classic` コマンド・2-Bot 検証向け互換 GUI 等）を保守・必要時に追加する場合の統一ルールである。

サーバー側 `Inventory` GUI は以下を維持する（`fugu-command-hub` `HubGui` / `GuiUtil` 準拠）：

- **空き枠フィラー**: `GRAY_STAINED_GLASS_PANE`（空名・斜体解除）
- **タイトル**: `NamedTextColor.GOLD`＋`BOLD`（例: `ふぐメニュー`）
- **ボタン表示名（斜体解除 `ITALIC=false` 必須）**: 通常 `AQUA`、見出し `YELLOW`/`GOLD`、決定・報酬 `GREEN`、閉じる・不可 `RED`、補足 `GRAY`
- **クリック音**: `Sound.UI_BUTTON_CLICK`（volume `0.4f`, pitch `1.2f`）
- **画面遷移**: 別 GUI 遷移時は `closeInventory()` → 1 tick 後に `performCommand(...)`

---

## 6. UI 実装時 Visual QA チェックリスト

1. **浮遊感＆脱 Win95 確認**: 周囲 4 辺からマイクラ世界が透け、石目・木材・ランタン露店・純正スロットの実質感があるか（単色ベタ塗り大板・スカスカ巨大カードになっていないか）。
2. **非ネオン確認**: 黒紺背景・蛍光ボーダー・発光リングが 0 件か。
3. **`/menu` 高密度＆文字切れゼロ確認**: 20 スロット棚＋短縮値札ピルに文字切れ・重なりがなく、詳細が純正紫枠ツールチップで鮮明に読めるか。
4. **コントラスト＆整合確認**: 明面は影なし・暗面は影あり、WCAG AA ≥4.5:1、無効ボタンが黒く重すぎないか、ランク Lv とロック条件・ページ表示が矛盾していないか。
5. **タブ＆導線確認**: 上端タブが本体と一体融合し、`旧GUI` ボタン等の不要 UI が残っていないか。
