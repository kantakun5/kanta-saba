# Fugu Minecraft UI デザインシステム（`/menu` 準拠・共通ガイド）

更新: 2026-12-05  
適用対象: **Fugu Companion のカスタム画面（`Screen` / HUD / オーバーレイ）** および **Paper 側チェスト GUI（`/menu` 等）**  
実装基盤: `dev.fugu.companion.client.ui.McUiPalette`（色トークン正本） / `dev.fugu.companion.fabric.client.McGuiChrome`（MC 26.2 描画プリミティブ）

> **目的**: 今後どの新機能・画面を実装しても、ネオン／サイバーパンク風の異質な見た目にならず、**`/menu`（バニラ 54 チェスト）・インベントリ・村人取引と同じ「マイクラ純正の温かみと手触り」** で統一するための共通デザイン仕様。

---

## 1. デザイン原則（必ず守る 5 カ条）

1. **純正コンテナの質感（`/menu`・チェスト・村人取引）を土台にする**
   - メインウィンドウは `generic_54.png` と同一の **ライトグレー石パネル（`#C6C6C6`）＋ピクセル角丸黒枠（`#000000`）＋左上 2px 白ハイライト（`#FFFFFF`）＋右下 2px 暗灰シャドウ（`#555555`）** を基本とする。
   - アイテム一覧・スロット領域は **凹み井戸（`#8B8B8B`・左上 `#373737`／右下 `#FFFFFF`）** とし、アイテムアイコンは必ず **18×18 純正凹みスロット** に収める。
2. **ネオン・サイバーパンク表現を完全禁止する**
   - ❌ 黒紺グラデーション背景（`#0B101B` / `#0F172A` / `#111927`）
   - ❌ 蛍光シアン・エメラルド・マゼンタ・ネオンパープル枠線（`#34D399` / `#38BDF8` / `#F43F5E` / `#A855F7` / `#E879F9` 等）
   - ❌ 足元発光リング・ネオンパルス・全面着色カード
3. **明背景と暗背景で文字ルールを明確に分ける**
   - **明背景（`#C6C6C6` 石パネル／`#ECE4D0` 羊皮紙）**: 濃いインク色（`#222222` / `#404040` / `#2B241B`）＋ **ドロップシャドウなし（`shadow=false`）**。黄や明緑などの薄い色は置かず、WCAG AA（4.5:1 以上）を満たす深い色（`#754400` 暗金・`#145E25` 暗緑・`#741212` 暗赤・無効カード用 `#333333`）を使う。
   - **暗背景（`#262626` 残高カウンタ／`#1F1E1C` 3D ステージ／バニラ `Button`／ツールチップ）**: 明るい白・`ChatFormatting.GOLD`（`#FFAA00`）・`YELLOW`（`#FFFF55`）＋ **ドロップシャドウあり（`shadow=true`）**。
4. **3D エンティティ枠と会話欄は「バニラの役割分担」にならう**
   - 3D キャラ／モデル表示枠は `InventoryScreen` と同じく **暗い凹み石室（`#1F1E1C`→`#2E2C28`）** にし、モデルの輪郭と色彩を自然に引き立てる。
   - NPC のセリフ・説明文は書見台／本 UI を想起させる **羊皮紙ボックス（`#ECE4D0`・焦げ茶枠 `#5C5244`・セピア文字 `#2B241B`）** を使う。
5. **バニラ標準ウィジェットとツールチップを活かす**
   - 操作ボタンはバニラ `Button`、文字入力はバニラ `EditBox`、ホバー詳細解説は `graphics.setComponentTooltipForNextFrame(...)`（純正ダーク紫枠ツールチップ）をそのまま使い、操作音（`UI_BUTTON_CLICK`）やフォーカス挙動をバニラと一致させる。

---

## 2. カラートークン正本（`McUiPalette`）

### 2.1 画面背景・コンテナ石パネル（`generic_54.png` 実測準拠）

| トークン名 | ARGB | Hex | 用途・備考 |
|---|---:|---|---|
| `SCREEN_DIM_TOP` | `0xC0101010` | `#101010` (75%) | 画面全体の暗幕上端（バニラ `extractTransparentBackground` 準拠） |
| `SCREEN_DIM_BOTTOM` | `0xD0101010` | `#101010` (82%) | 画面全体の暗幕下端（背後のマイクラ世界がうっすら見える） |
| `PANEL_BG` | `0xFFC6C6C6` | `#C6C6C6` | メインコンテナ石面 |
| `PANEL_OUTLINE` | `0xFF000000` | `#000000` | 1px ピクセル角丸外枠 |
| `PANEL_BEVEL_LIGHT` | `0xFFFFFFFF` | `#FFFFFF` | 左上 2px 立体ハイライト |
| `PANEL_BEVEL_DARK` | `0xFF555555` | `#555555` | 右下 2px 立体シャドウ |
| `DIVIDER_DARK` | `0xFF555555` | `#555555` | 彫り込み区切り線（上／左 1px） |
| `DIVIDER_LIGHT` | `0xFFFFFFFF` | `#FFFFFF` | 彫り込み区切り線（下／右 1px） |

### 2.2 凹み井戸・18×18 スロット・石タイルカード

| トークン名 | ARGB | Hex | 用途・備考 |
|---|---:|---|---|
| `WELL_BG` | `0xFF8B8B8B` | `#8B8B8B` | アイテム一覧領域・18×18 スロット内面 |
| `SLOT_SHADOW` | `0xFF373737` | `#373737` | 凹み左上 1px 影 |
| `SLOT_LIGHT` | `0xFFFFFFFF` | `#FFFFFF` | 凹み右下 1px 光 |
| `SLOT_HOVER_OVERLAY` | `0x80FFFFFF` | `#FFFFFF` (50%) | バニラ標準スロットホバー強調 |
| `CARD_BG` | `0xFFC6C6C6` | `#C6C6C6` | 井戸内の通常選択カード（商品／商人／クエスト） |
| `CARD_BG_HOVER` | `0xFFDAD6C8` | `#DAD6C8` | ホバー時の穏やかな暖色石ハイライト |
| `CARD_BG_DISABLED` | `0xFFA4A4A4` | `#A4A4A4` | ロック・売切・未訪問・売却不可カード |
| `CARD_OUTLINE` | `0xFF373737` | `#373737` | 通常カード 1px 枠 |
| `CARD_OUTLINE_HOVER` | `0xFFFFFFFF` | `#FFFFFF` | ホバー時 1px 外枠（バニラボタン選択と統一） |
| `CARD_BEVEL_LIGHT` | `0xFFEAEAEA` | `#EAEAEA` | 通常カード左上 1px ハイライト |
| `CARD_BEVEL_DARK` | `0xFF6B6B6B` | `#6B6B6B` | 通常カード右下 1px シャドウ |

### 2.3 暗石 3D ステージ・羊皮紙吹き出し・暗面カウンタ

| トークン名 | ARGB | Hex | 用途・備考 |
|---|---:|---|---|
| `STAGE_BG_TOP` | `0xFF1F1E1C` | `#1F1E1C` | 3D プレビュー背景上端（温かみのある暗石） |
| `STAGE_BG_BOTTOM` | `0xFF2E2C28` | `#2E2C28` | 3D プレビュー背景下端 |
| `STAGE_FLOOR_SHADOW` | `0x55000000` | `#000000` (33%) | モデル足元の自然な接地影（発光禁止） |
| `STAGE_BADGE_BG` | `0xCC1E1D1B` | `#1E1D1B` (80%) | ステージ右上ステータス小札 |
| `PARCHMENT_BG` | `0xFFECE4D0` | `#ECE4D0` | 吹き出し・説明欄の羊皮紙面 |
| `PARCHMENT_BORDER` | `0xFF5C5244` | `#5C5244` | 羊皮紙 1px インク外枠 |
| `PARCHMENT_LIGHT` | `0xFFF8F3E6` | `#F8F3E6` | 羊皮紙左上 1px 内ハイライト |
| `PARCHMENT_SHADOW` | `0xFFD2C7AE` | `#D2C7AE` | 羊皮紙右下 1px 内影 |
| `PARCHMENT_TEXT` | `0xFF2B241B` | `#2B241B` | 羊皮紙本文（影なし・コントラスト比 ~12:1） |
| `PARCHMENT_THINKING` | `0xFF7D4900` | `#7D4900` | 思考中／強調インク（影なし） |
| `COUNTER_BG` | `0xFF262626` | `#262626` | 残高ピル・通知帯などの暗凹み面（`EditBox` 調和） |

### 2.4 タイポグラフィ・意味色・進捗バー

| トークン名 | ARGB | 置き先 | 影 | 用途 |
|---|---:|---|:---:|---|
| `TEXT_TITLE` | `0xFF404040` | `#C6C6C6` | なし | ウィンドウ／セクション見出し（バニラコンテナ標準） |
| `TEXT_PRIMARY` | `0xFF222222` | `#C6C6C6` | なし | 商品名・商人名・主要ラベル |
| `TEXT_SECONDARY` | `0xFF555555` | `#C6C6C6` | なし | ジャンル・在庫数・補足 |
| `TEXT_MUTED` | `0xFF6B6B6B` | `#C6C6C6` | なし | 取り消し線元値・日次上限等の補助文字 |
| `TEXT_ON_DISABLED` | `0xFF333333` | `#A4A4A4` | なし | 無効／未解放／未訪問カード上の文字（WCAG AA 実測 ≥4.5:1） |
| `TEXT_PRICE_GOLD` | `0xFF754400` | `#C6C6C6` | なし | 割引後価格・報酬額・ランク表示（WCAG AA 実測 ≥4.5:1 暗金） |
| `TEXT_SELL_GREEN` | `0xFF145E25` | `#C6C6C6` | なし | 売却利益 `+¥...`・解放済み（WCAG AA 実測 ≥4.5:1 暗緑） |
| `TEXT_ACCENT_BLUE` | `0xFF1B5482` | `#C6C6C6` | なし | エンチャ査定・検索元商人名（WCAG AA 実測 ≥4.5:1 深青） |
| `TEXT_DANGER` | `0xFF741212` | `#C6C6C6` / `#A4A4A4` | なし | 売切・要Lv・未解放・割増ペナルティ（両面で WCAG AA 実測 ≥4.5:1 暗赤） |
| `DARK_TEXT_PRIMARY` | `0xFFF2F2F2` | 暗面 | あり | 暗石ステージ・暗ピル内テキスト |
| `DARK_TEXT_MUTED` | `0xFFB8B4AA` | 暗面 | あり | ドラッグ案内等の補助文 |
| `DARK_GOLD` | `0xFFFFAA00` | 暗面 | あり | 残高 `¥...`・商談成立（純正 `ChatFormatting.GOLD`） |
| `DARK_YELLOW` | `0xFFFFFF55` | 暗面 | あり | 通知帯（純正 `ChatFormatting.YELLOW`） |
| `DARK_GREEN` | `0xFF55FF55` | 暗面 | あり | 上機嫌バッジ（純正 `ChatFormatting.GREEN`） |
| `DARK_AQUA` | `0xFF55FFFF` | 暗面 | あり | 思考中バッジ（純正 `ChatFormatting.AQUA`） |
| `DARK_RED` | `0xFFFF5555` | 暗面 | あり | 不機嫌バッジ（純正 `ChatFormatting.RED`） |
| `BAR_TRACK` | `0xFF555555` | 凹み枠 | — | 進捗／機嫌バー空トラック |
| `BAR_GOOD` | `0xFF4CC348` | 凹み枠 | — | 良好・達成（村人 XP バー緑） |
| `BAR_MID` | `0xFFD69B24` | 凹み枠 | — | 中間（暖金） |
| `BAR_LOW` | `0xFFC44040` | 凹み枠 | — | 低下・危険（赤石レンガ赤） |
| `BAR_HIGHLIGHT` | `0x40FFFFFF` | 進捗バー上端 | — | 進捗／機嫌バー内 1px ピクセル光沢ハイライト |
| `TAB_ACTIVE_GOLD` | `0xFFD4961C` | 選択タブ | — | 選択中タブ下端 2px 強調線（非ネオン暖金） |
| `TAB_ACTIVE_LIGHT` | `0xFFFFF4C2` | 選択タブ上端 | — | 選択中タブ内上端 1px 暖色ハイライト |
| `ACCENT_NONE` | `0` | 石カード | — | 左端アクセントリボンなしを示すセンチネル値 |
| `DEFAULT_TRADER_ACCENT` | `0xFF3A7D44` | 商人識別既定 | — | 未定義 ID 時の既定染料色（`general` と同一） |

### 2.5 カテゴリ／商人アクセント（マイクラ羊毛・旗染料ベース）

> **使用上限**: 1 要素あたり **幅 2〜3px の左端リボン** または **小さなヘッダ飾りのみ**。全面着色・ネオン枠線への転用は禁止。

| ID / 用途 | 色イメージ | ARGB | Hex |
|---|---|---:|---|
| `general`（旅商人／自然・汎用） | 森の緑 | `0xFF3A7D44` | `#3A7D44` |
| `blackmarket`（闇市／危険・希少） | 深い臙脂 | `0xFF8C2D38` | `#8C2D38` |
| `potion`（薬屋／錬金） | 落ち着いた紫 | `0xFF6E4494` | `#6E4494` |
| `weapons`（武器／鍛冶） | 鍛冶の銅 | `0xFF9E4B1E` | `#9E4B1E` |
| `armor`（防具／鋼鉄） | 鉄青 | `0xFF3E618C` | `#3E618C` |
| `food`（食料／暖色） | 焼きパン茶 | `0xFFA66321` | `#A66321` |
| `ores`（鉱石／資源） | 青緑鉱石 | `0xFF247870` | `#247870` |
| `magic`（魔法／エンチャント） | ラピス藍 | `0xFF3B4D9B` | `#3B4D9B` |
| `blocks`（建築／ブロック） | 苔石緑 | `0xFF4E7A38` | `#4E7A38` |

---

## 3. ピクセル幾何仕様（`McGuiChrome` プリミティブ）

### 3.1 コンテナ石パネル（`drawContainerPanel`）
`generic_54.png`（176×222）の実測ピクセル構造を任意サイズ `(x, y, w, h)` に展開する：
- 4 隅を 2px カットした 1px `#000000` 外枠
- 内側 2px の左上 `#FFFFFF` ハイライト（角 `(x+3, y+3)` に 1px 内角ドット）
- 内側 2px の右下 `#555555` シャドウ（角 `(x+w-4, y+h-4)` に 1px 内角ドット）
- 右上・左下の中間継ぎ目ドットを `#C6C6C6` にして純正チェストと同一の立体角を再現
- 内部は `#C6C6C6` で塗りつぶし。**内側コンテンツは外縁から最低 `INNER_PAD = 8px` 空ける**（4px 枠＋4px 余白）。

### 3.2 凹み井戸＆18×18 スロット（`drawInsetWell` / `drawItemSlot`）
- 上辺・左辺 1px: `#373737`（右端・下端 1px を除く）
- 下辺・右辺 1px: `#FFFFFF`（左端・上端 1px を除く）
- 右上角・左下角 1px: 背景色と同色（`#8B8B8B` 等）
- `drawItemSlot(g, x, y, hovered)` は 18×18 の凹みスロットを描画し、`ItemStack` を `(x + 1, y + 1)` に描画する。ホバー時は内寸 16×16 に `0x80FFFFFF` を重ねる。

### 3.3 石タイルカード（`drawStoneCard`）
- `#8B8B8B` の凹み井戸の中に配置するクリック可能タイル。
- 外枠 1px（通常 `#373737`／ホバー `#FFFFFF`）、内ベベル 1px（通常は左上 `#EAEAEA`・右下 `#6B6B6B`、無効時は沈んだ `#A4A4A4` 面＋フラット枠）。
- 任意で左端内側に幅 2px の染料アクセントリボンを添えられる。

### 3.4 羊皮紙吹き出し（`drawParchmentSpeechBox`）
- 本体: `#5C5244` 外枠＋`#F8F3E6`／`#D2C7AE` 内ベベル＋`#ECE4D0` 面。
- 上向き三角ポインタ: 本体上端の 4px ギャップ（`y - 4 .. y`）に収め、直上の 3D ステージへ自然につなげる（`pointerX` は枠内へクランプ）。

### 3.5 レイアウト余白ルール
- パネル内余白: `8px`（ベベル 4px＋安全余白 4px）
- ペイン間ギャップ: `8px`（中央に `drawDividerVertical` の 2px 彫り込み線を配置）
- セクション間ギャップ: `4px`、カード間ギャップ: `4px`
- `ShopLayoutMath` のように **純 Java の矩形計算クラス＋全解像度（1280×720〜360×220）ゼロ重複 JUnit テスト** を必ずペアで作る。

---

## 4. 新機能での実装テンプレート（Companion `Screen`）

新しい Fabric Companion 画面を作るときは、以下のように `McGuiChrome` と `McUiPalette` を呼び出すだけで `/menu` 準拠の見た目が揃う。

```java
@Override
public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
    McGuiChrome.drawScreenBackdrop(graphics, width, height);
}

@Override
public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
    // 1. 外枠コンテナ（/menu と同じ #C6C6C6 ベベル石パネル）
    McGuiChrome.drawContainerPanel(graphics, panelX, panelY, panelW, panelH);

    // 2. 見出し（明石面なので影なし #404040）
    graphics.text(font, "画面タイトル", panelX + 8, panelY + 8, McUiPalette.TEXT_TITLE, false);

    // 3. アイテム一覧の凹み井戸（#8B8B8B）
    McGuiChrome.drawInsetWell(graphics, gridX - 2, gridY - 2, gridW + 4, gridH + 4, McUiPalette.WELL_BG);

    // 4. 各アイテムカード＋18x18 純正凹みスロット
    McGuiChrome.drawStoneCard(graphics, cx, cy, cw, ch, hovered, disabled, McUiPalette.ACCENT_NONE);
    McGuiChrome.drawItemSlot(graphics, cx + 4, cy + 4, hovered);
    graphics.item(stack, cx + 5, cy + 5);
    graphics.text(font, title, cx + 26, cy + 5, McUiPalette.TEXT_PRIMARY, false);

    // 5. バニラ標準 Button / EditBox と選択タブ強調
    super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    McGuiChrome.drawActiveTabMarker(graphics, activeBtn.getX(), activeBtn.getY(), activeBtn.getWidth(), activeBtn.getHeight());
}
```

---

## 5. Paper サーバー側チェスト GUI（`/menu` 等）の統一ルール

非 Mod プレイヤー向けおよびサーバー側 `Inventory` GUI は以下を基準とする（`fugu-command-hub` `HubGui` / `GuiUtil` 準拠）：

- **空き枠フィラー**: `GRAY_STAINED_GLASS_PANE`（名前は空スペース、斜体解除）
- **タイトル色**: `NamedTextColor.GOLD`＋`BOLD`（例: `ふぐメニュー`）
- **ボタン表示名（斜体解除 `ITALIC=false` 必須）**:
  - 通常アクション: `NamedTextColor.AQUA`
  - 案内・見出し: `NamedTextColor.YELLOW` / `GOLD`
  - 決定・購入・報酬: `NamedTextColor.GREEN`
  - 閉じる・危険・不可: `NamedTextColor.RED`
  - 補足ロア: `NamedTextColor.GRAY`
- **クリック音**: `Sound.UI_BUTTON_CLICK`（volume `0.4f`, pitch `1.2f`）
- **画面遷移**: 別 GUI を開くコマンドは `closeInventory()` → 1 tick 後に `performCommand(...)`

---

## 6. UI 実装時 Visual QA チェックリスト

新しい画面・改修を完了扱いにする前に、実クライアント OpenGL スクショで以下を確認する：

1. **非ネオン確認**: 黒紺背景・蛍光ボーダー・発光エフェクトが 0 件で、`/menu` やインベントリと並べて違和感がないか。
2. **ベベル＆スロット確認**: 外枠の 4 隅カット・左上白／右下暗灰ベベル・18×18 凹みスロットが欠けや滲みなく描画されているか。
3. **コントラスト確認**: `#C6C6C6` 石面や `#ECE4D0` 羊皮紙上の文字が滲まず鮮明に読めるか（明背景に不要なドロップシャドウが乗っていないか）。
4. **ゼロ重複確認**: GUI スケールを変えても、タイトル・残高・タブ・カード・アイコン・ツールチップが重ならないか。
5. **バニラ調和確認**: ボタン・入力欄・ツールチップがマイクラ純正と違和感なく馴染んでいるか。
