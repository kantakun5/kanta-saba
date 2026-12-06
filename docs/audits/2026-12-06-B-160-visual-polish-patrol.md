# B-160 Phase 1.1 Visual QA Polish 独立パトロール監査レポート

## メタ情報

| 項目 | 内容 |
|---|---|
| 対象バッチ | B-160 Phase 1.1（実機 Visual QA フォローアップ：P1-1 / P2-2 / P2-5 / P2-6 / P2-7） |
| 監査対象 worktree | `C:\Users\12100f\.local\share\opencode\worktree\779a04\b160-visual-polish`（`HEAD=140bbf6` 上の未コミット変更 9 ファイル、`+388 / -100`） |
| 実施日時 | 2026-12-06 10:56 JST |
| 監査担当 | 独立パトロール（Gemini 4 Neon XHigh） |
| 判定 | **PASS**（**P0: 0 / P1: 0 / P2: 0**） |

---

## 監査サマリ

全 7 項目のチェックリストをコード差分・Paper 26.2 バイトコード・`craft-affix.mjs` 互換性・`:fugu-crafting:test --rerun-tasks` の独立再実行により検証した結果、**P0 / P1 / P2 いずれも 0 件で PASS**。

- 変更範囲は `fugu-crafting`（本体 3 ファイル・テスト 4 ファイル）と `docs/design/CRAFT-AFFIX-COPY.md` / `docs/batches/B-160-CRAFT-AFFIX-V2-REROLL-GUI.md` に厳密限定され、作業ブランチで `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集していない。
- `:fugu-crafting:test --rerun-tasks --no-daemon` は独立再実行で **19 スイート / 89 テスト全 PASS（failures=0, errors=0, skipped=0）**。

---

## 項目別検証結果

### 1. 全差分レビュー（9 ファイル）
- **結果**: ✅ PASS
- **確認ファイル**:
  - `fugu-crafting/src/main/java/dev/fugu/crafting/CraftGui.java`（+148 / -73）
  - `fugu-crafting/src/main/java/dev/fugu/crafting/CraftTexts.java`（+11 / -3）
  - `fugu-crafting/src/main/java/dev/fugu/crafting/RerollService.java`（+9 / -5）
  - `fugu-crafting/src/test/java/dev/fugu/crafting/{AffixRollerTest,CraftGuiTest,CraftTextsTest,RerollServiceTest}.java`
  - `docs/design/CRAFT-AFFIX-COPY.md` / `docs/batches/B-160-CRAFT-AFFIX-V2-REROLL-GUI.md`
- 実装文言・色設計・ヘルプ 16 行はすべて `docs/design/CRAFT-AFFIX-COPY.md` と一字一句整合している。

### 2. P1-1「レア」→「レアリティ」統一の網羅性
- **結果**: ✅ PASS
- `fugu-crafting/src/main/java` 全体で `レア` を grep した全 19 件を精査:
  - `CraftGui.java`（13 件）: すべて「レアリティ」へ統一済み（`レアリティ排出確率表（Lv1〜Lv5）`、`現在レアリティ: `、`レアリティ（…）と枠数（…）を維持`、`レアリティ＋効果を再抽選`、`※ 高レアリティ保護`、`警告：レアリティが下がる可能性があります！` 等）。
  - `RerollService.java`（1 件）: `highRarityConfirmPrompt` を「レアリティが下がる可能性があります」へ統一済み（`レア度` は `src/main` 配下 0 件）。
  - `CraftTexts.java`（5 件）: `RARE -> "レア"`（段階名）、Lore 見出し `"レアリティ: "`、ヘルプ 1 行目 `"レアリティと付加効果が付く"` に加え、B-068 既存契約の `CraftTexts.levelUp`（`作業台 Lv{n} になった。レアが出やすくなった`、`craft-affix.mjs:84` と一致）およびヘルプ 3 行目のみ意図通り維持。
- `fugu-crafting/src/main/resources` 配下の `レア` 残存は 0 件。

### 3. P2-2 Paper 26.2 `TOOLTIP_DISPLAY` / `setHideTooltip` 安全性
- **結果**: ✅ PASS
- `paper-api-26.2.build.87-stable.jar` および `paper-26.2.jar` を `javap -c` で直接検証:
  - `CraftGui.buttonComponents`（L536-551）は `SoundboardGui.java`（L210-226）と同一の Paper 26.2 API 構成（`setItemMeta(meta)` 後に `stack.setData(DataComponentTypes.TOOLTIP_DISPLAY, TooltipDisplay.tooltipDisplay().addHiddenComponents(DataComponentTypes.ATTRIBUTE_MODIFIERS))`）。
  - `PaperTooltipDisplay$BuilderImpl` は `hideTooltip=false` 既定で `TooltipDisplay(false, hiddenComponents)` を生成し、`CraftItemStack.setDataInternal` は NMS `handle.set(DataComponents.TOOLTIP_DISPLAY, ...)` のみをインプレース更新する。したがって直前に `setItemMeta(meta)` で書き込んだ `CUSTOM_NAME`（表示名）・`LORE`・`CUSTOM_DATA`（PDC `actionKey`）は一切破壊されず、`CraftGui.readAction(...)` の動作も保持される。
  - `CraftGui.filler()`（L518-525）の `meta.setHideTooltip(true)` は `CraftMetaItem.setHideTooltip` により `TooltipDisplay(true, emptySet)` を生成し、`SoundboardGui.java:233` と同一挙動。
  - `CraftGui.previewItem(...)`（L412-437）は未選択時プレースホルダー（`IRON_SWORD`）のみ `button(...)` 経由で属性欄を隠し、実装備選択時は `target.clone()` に選択スロット・付け直し回数の Lore を追記してそのまま返すため、実プレイヤー装備の `ATTRIBUTE_MODIFIERS` は剥がれない。

### 4. P2-5・P2-6 Adventure `Component` 忠実度・色一致・ツールチップ幅
- **結果**: ✅ PASS
- **斜体解除（`ITALIC=false`）**: `joinLine`（ルート `ITALIC=false`）と `span`（各子 `ITALIC=false`）および `loreLine`・`buttonComponents`（タイトル `ITALIC=false`）により、`levelOddsComponents` / `formatAffixValueLines` / `fullRerollCurrentRarityLine` / `keepRerollMaintainLine` / `buttonComponents` の全ルート＆全子コンポーネントで `TextDecoration.ITALIC = FALSE` が明示されている。
- **レアリティ色一致**: `CraftGui.rarityColor` は `COMMON=GRAY / UNCOMMON=GREEN / RARE=AQUA / EPIC=LIGHT_PURPLE / LEGENDARY=GOLD` で、`CraftTexts.rarityNameColor` および `AffixItems.color`（`AffixLore` 描画）と完全一致。
- **図鑑 2 行幅（P2-6）**: `C/U/R/E/L` 略記を完全廃止し、`コモン {v}% / アンコモン {v}% / レア {v}%`・`エピック {v}% / レジェンダリー {v}%` の 2 行（区切り ` / ` は `DARK_GRAY`、数値は `WHITE`）へ分割。最長ケース（`耐久+` / `落下耐性`: 24 文字相当）でも同ツールチップ内の `対象:` 行（最長 27 文字）より短く、横はみ出しを起こさない。

### 5. P2-7 `/craftlevel help` 折り返し整形・ライブテスト互換
- **結果**: ✅ PASS
- 付加効果 12 行すべてが `{名前}：{対象} / {説明}` 形式になっており、`: ` / `： ` が 0 件のためラベル単独での孤立改行が発生しない。
- 12 種すべての説明文から不要な空白を除去済み（`鉱石・作物が1個多く出ることがある`、`受けるダメージが減る（合計上限20%）`）のため、各行の空白折り返し候補は ` / ` のみに統一されている。
- 防具対象短縮は `CraftTexts.helpTargets` に閉じており（`防御+` → `防具4部位`、`最大体力+` / `ノックバック耐性` → `頭・胴・脚`）、GUI 図鑑が参照する `CraftTexts.affixTargets` の正式名称は維持。
- `distribution/live-test/scenarios/craft-affix.mjs` との互換性を全アサーション箇所で確認済み（L84 レベルアップ文言、L1386 GUI タイトル、L1395-1396 `/craftlevel` 要約、L1421 ヘルプ 4 種ラベル `最大体力+` / `防御+` / `会心+` / `採掘リーチ+`、L1476 `[付け直し]`）。

### 6. 単体テスト品質と独立再実行
- **結果**: ✅ PASS
- 実行コマンド:
  ```powershell
  Set-Location "C:\Users\12100f\.local\share\opencode\worktree\779a04\b160-visual-polish"
  $env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
  $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
  .\gradlew.bat :fugu-crafting:test --rerun-tasks --no-daemon
  ```
- 実行結果: `BUILD SUCCESSFUL in 16s` — **19 テストクラス / 89 テスト全 PASS（failures=0, errors=0, skipped=0）**。
  - `CraftGuiTest`: 9/9 PASS（`ODDS` タイトル、全 5 段階 `levelOddsComponents` の色・`ITALIC=false`、`formatAffixValueLines` 2 行色・非略記、`fullRerollCurrentRarityLine` / `keepRerollMaintainLine` の重複語回避）
  - `CraftTextsTest`: 5/5 PASS（ヘルプ全 16 行・12 種ループでの `：` / ` / ` / 非 `: ` 検証、`helpTargets` 短縮と `affixTargets` 維持）
  - `RerollServiceTest`: 7/7 PASS（`highRarityConfirmPrompt` の「レアリティ」文言検証）
  - `AffixRollerTest`: 11/11 PASS（Visual QA 補足に対応し、2 枠装備の `KEEP_RARITY` で両スロットが固定されず再抽選されることを 200 シードで検証）

---

## 指摘事項

| 重要度 | 件数 | 詳細 |
|---|---:|---|
| **P0** | 0 | なし |
| **P1** | 0 | なし |
| **P2** | 0 | なし |

### 次工程への引き継ぎメモ（欠陥ではない確認事項）
- `CraftGui.buttonComponents`（`TOOLTIP_DISPLAY`）と `CraftGui.filler()`（`setHideTooltip(true)`）は Paper 実行環境オブジェクトが必要なため単体テストではモック実行せず、本パトロールでは Paper 26.2 バイトコード検証により安全性を確認した。実機上での属性欄非表示・フィラー非表示・図鑑 2 行視認性・ヘルプ折り返しは、計画書 §6 の次工程（`craft-affix` ライブテスト 2 回連続 PASS → 実クライアント再撮影 → 独立マルチモーダル Visual QA）で最終確認すること。
