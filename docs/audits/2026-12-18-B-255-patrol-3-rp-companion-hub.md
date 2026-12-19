# B-255 独立パトロール 3 — リソースパック・Companion・Hub・ライブシナリオ（Muse Ember 1.1）

- **実施日**: 2026-12-18
- **担当モデル**: `meta/muse-ember-1.1#max`（Read-Only / 静的・機械ファイル確認、Gradle・Python 実行なし）
- **対象**: commit `04336195` + 修正 `0878e73c` / `distribution/resourcepack/fugu-fishing`（42種 126ファイル）、元PNG12枚、`b184-fishing.mjs`、`FishingCustomModels`、`FishingProtocolCodec`、`FishingSnapshot`、`FishingTerminalScreen`、`FishingTerminalContractTest`、`FishingUiBotScenario`、`HubCatalog`
- **判定**: **PASS — P0: 0 / P1: 0 / P2: 0 / P3: 4**

## 指摘一覧（すべて P3・ブロッキングなし）

| # | 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|---|
| 1 | P3 | `FishingTerminalScreen.java:765` | 空マイルストーン時の案内文が「 / 67」分長くなり、公称 strip 280px（trim 予算268px）で末尾省略されうる境界域。空状態のみで `trim()` が優雅に省略し破綻なし | 許容。気になる場合は文言短縮（実機目視はユーザー担当） |
| 2 | P3 | `FishingTerminalContractTest.java:36-63` | フィルタ件数・空文言のみ固定し、7チップの gap/候補フォールバック/`maxLabelW`/クリック・ツールチップ登録が未固定。旧件数文言の不在確認なし | 修正 `0878e73c` で旧フィルタ件数の負例と `milestoneChipsUseSevenChipGapAndCountOnlyFallback` を追加済み |
| 3 | P3 | `FishCatalogTest.java:314-351` | RP突合は PNG↔カタログのみで models/items JSON の存在・内容を固定するテストなし（手動確認は 42/42/42 でテンプレ一致） | 任意: models/items ディレクトリも列挙し ID 集合を突合（P3） |
| 4 | P3 | `FishingTerminalScreen.java:777,816-822` | 7チップは約38pxで「67 100k」は収まらず「67種」等へフォールバック。報酬詳細はツールチップ（:1613-1630）で担保。340px未満の超小型ビューは既存の最小24px問題で検証範囲外 | 許容。実機目視で違和感があれば調整 |

## 確認した具体的事実

- 元PNG12枚（`C:\Users\12100f\Downloads\fish_new\fish\`）と RP の `fish_<id>.png` は **12/12 SHA-256 完全一致**・サイズ一致、両側すべて 16×16（`brakkubasu.png`→`fish_black_bass.png` 689B、新11種 302〜607B）。
- RP は `textures/item/fish_*.png` 42件、`models/item/fish_*.json` 42件、`items/fish_*.json` 42件（計126ファイル）。全84 JSON が既存テンプレと一致・BOMなし。対応漏れ0。`git diff --name-status 04336195^..04336195` で RP は追加36のみ・変更0のため既存30種は不変。
- `FishingCustomModels` の42 ID、Java の `customTexture=true` 42種、テスト期待42件、RP42種が完全一致（内訳: Common域12+Uncommon12+Rare10+Epic7+Legendary1=42、`gold_kanta_fish` 含む）。
- Companion フォールバック `totalSpecies=67` は `FishingProtocolCodec:346` と `FishingSnapshot:93`（EMPTY）。欠落時67・空スナップショット67・ラウンドトリップ67のテスト整合。
- `FishingTerminalScreen` レア度内訳ツールチップは 20/19/14/11/3=67。7チップは `gap=2`（:775）、`chipW=(stripW-12)/7`（:777）、公称442×256で strip 280px→チップ38px。フォールバック候補に count+種 / count 単独、`maxLabelW=w-4`（:823）。クリックは claimable 時のみ（:847-849）、ツールチップは全チップ登録（:850）。
- `FishingUiBotScenario:474` の `dexEntriesObserved < 56` は修正 `0878e73c` で `< 67` へ更新済み（clientBot 範囲に他56固定ゲートなし）。
- `HubCatalog:715` は「67種の魚図鑑」へ更新、`HubCatalogTest:254-271` に全フィールド固定テスト追加。
- `b184-fishing.mjs`: `species=67` 期待（:236）は `FishCommand:198` と一致、旧56残存0。新ステップ `(b2)`（:336-379）は `clear`→`fish admin give manbo 200.0`（許容範囲120-320）→PDC `fugu_fishing:fish_id` 直読→`item_model` 確認。副作用は `clear` と finally の回収で後続ステップ非依存（(c)(d) 冒頭も clear+resetdaily）。
- `git show --stat 04336195`: 64ファイルすべて計画書 §2 のモジュール内。`pins.json`・本番パス・秘密情報・`STATUS.md`/`NEXT-CONTEXT.md` 変更なし。`FuguUnifiedPack.zip` は未追跡でコミット外。
