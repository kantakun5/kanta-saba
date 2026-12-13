# B-237: 導線再編 Wave B — 全 Companion 専用 UI `← メニュー` 往復標準化 ＆ バニラ金床・醸造台・かまど右横石造りチップ

> **監査指摘を反映した修正版**: `C:\Users\12100f\Desktop\監査\B-237-NAVIGATION-WAVE-B-BACK-BUTTON-AND-VANILLA-HOOKS.md`

- **作成日**: 2026-12-12
- **状態**: `計画`（ユーザーヒアリング全項目確定・実装未着手）
- **ブランチ / Worktree**: `feat/b236-navigation-waves` / `[fugu-wt]/wt-b236-navigation-waves`（実装着手時は独立ブランチ `feat/b237-navigation-wave-b` 分離可）
- **レーン ID**: `ses-b236-navigation-waves`
- **本計画フェーズ対象**: `docs`（計画書作成のみ。`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・実装コード・本番・`pins.json` 未接触）
- **実装フェーズ対象モジュール（予定）**:
  - `fugu-companion-client`（共通戻りボタンレイアウト契約＋バニラ 3 設備サイドチップ `VanillaStationChipLayout` 純 Java 数学）
  - `fugu-companion-fabric`（`McGuiChrome` 共通 `← メニュー` 部品＋未対応専用 Screen 全画面適用＋`VanillaStationOverlay`＋`src/clientBot` 検証シナリオ）
  - 必要最小限のサーバー側オープン受付確認: `fugu-enchant-bridge`（`/forge open` または金床コンテキスト遷移）

---

## 1. 状態・位置づけ

導線再編 4 ウェーブの第 2 弾（Wave B）。
現在、Companion 専用 UI は 21 画面まで拡大しているが、左ドック上端の **`← メニュー`** ボタンで `/menu` へ戻れるのは `JukeboxSettingsScreen`（`B-178`）と `FuguRaidScreen`（`B-213`）の **2 画面のみ** であり、残り 19 画面は `ESC` を押すとワールド画面へ落ちて片道切符になっている。
また、`B-196` で実装した「バニラ作業台（`CraftingScreen`）を開くと右横に石造りサイドパネルが出る」コンテキスト導線が非常に直感的である一方、バニラ金床・醸造台・かまど/燻製器には専用プロジェクト（エンチャント鍛造・禁断の錬金炉・グルメ料理）への誘導が存在しない。

本バッチでは、**① 全専用 Companion UI への `← メニュー` 標準装備による完全双方向ハブ化** と、**② バニラ金床・醸造台・かまど/燻製器の右横石造りチップによるコマンド暗記ゼロ導線** を一括実装する。

### 他バッチとの前後・並列関係
- `B-236`（Wave A：`HubCatalog` への `enchant_forge` / `alchemy` / `cooking` 追加および `H` キー化）完了後に着手すると、各画面からの帰還先カテゴリ選択とツールチップ表記（`H` キー案内）が一貫して揃う。
- `B-231`（`B-222` Companion 系監査修正）や `B-209` / `B-185` Step 2 / `B-233` / `B-234` / `B-235` と `fugu-companion-*` の編集タイミングが重ならないよう、`fugu-coord.ps1 status` でレーン排他を確保してから実装する。

---

## 2. ゴール / 非ゴール

### ゴール（ユーザー確定仕様）
1. **`McGuiChrome` 共通 `← メニュー` ボタン部品の確立と全専用 Screen への標準装備**:
   - `McGuiChrome`（および `fugu-companion-client` の純 Java レイアウトヘルパー）に、MC UI v2 準拠の等倍（`1.0x`）中立石ボタン **`← メニュー`** と安全な遷移ヘルパーを共通部品として切り出す。
   - 以下の未対応専用 Screen 全画面に `← メニュー` 帰還導線を標準搭載する（既に搭載済みの `JukeboxSettingsScreen`・`FuguRaidScreen` も共通デバウンス安全契約へ揃える）：
     1. `TraderShopScreen`（`/shop` 3D 商人ショップ）
     2. `SignShopScreen`（`/fugushop gui` 看板店ブラウザー）
     3. `FuguAuctionScreen`（`/auction` オークションハウス）
     4. `MarketTerminalScreen`（`/kabu` 証券・為替端末）
     5. `TreasuryTaxScreen`（`/tax` 税・国庫画面）
     6. `CombatMenuScreen`（`/combat`・`I` キー戦闘メニュー）および `CombatRuneTreeScreen`（`/passives` ルーンツリー）
     7. `HuntLobbyScreen`（`/hunt` 協力ハント石造りロビー）
     8. `FishingTerminalScreen`（`/fish` 本格釣り端末）
     9. `EnchantForgeScreen`（`/forge` エンチャント鍛造）
     10. `FuguAlchemyScreen`（`/alchemy` 禁断の錬金炉）
     11. `PetTerminalScreen`（`/pet` ペット端末）
     12. `FuguGachaScreen`（`/gacha` 3 リール＆10 連ガチャ）
     13. `FuguCasinoScreen`（`/casino` VIP カジノラウンジ ※カジノ例外パレット上でも浮かない控えめ左上石/黒金枠帰還ボタン）
     14. `FuguLoungeScreen` / `FuguCardTableScreen` / `FuguRouletteScreen`（`/lounge` 3D ラウンジ各画面 ※対局中ロック時は誤離脱確認または無効化ガード付き）
     15. `CombatHudLayoutScreen`（`/hud layout` HUD 配置エディタ）および `ImagePickScreen`（画像送信）
     - ※進行中 WT の新規専用画面（`FuguCookingScreen` / `FuguBlockStudioScreen` / `FireTvHomeScreen` / `FuguLifeGameScreen`）にも同一ヘルパーを標準採用する。
2. **バニラ 3 設備（金床・醸造台・かまど/燻製器）の右横石造りコンテキストチップ（`VanillaStationOverlay`）**:
   - `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` v2（`#C6C6C6` 石パネル＋トウヒ木ヘッダ＋WCAG AA 高コントラスト等倍 `1.0x` 日本語）に準拠し、`WorkbenchOverlay`（`B-196`）と同じ外枠追従・レシピ本追従・狭幅自動折りたたみ・手動折りたたみ永続化を備えた右横サイドチップを 3 画面へ追加する：
     1. **バニラ金床（`AnvilScreen`）右横**:
        - 見出し: `エンチャント鍛造`
        - 要約: `Lv2048移植・合成（金床Shift+右）`
        - ワンクリック CTA: **`鍛造を開く`** → 現在見ている金床（または `/forge open` / `/menu` `enchant_forge`）へ安全に遷移。
     2. **バニラ醸造台（`BrewingStandScreen`）右横**:
        - 見出し: `禁断の錬金炉`
        - 要約: `全23種ロマン霊薬・ランク図鑑`
        - ワンクリック CTA: **`錬金図鑑を開く`** → バニラ醸造台をクリーンに閉じて `/alchemy`（`FuguAlchemyScreen`、薬屋リラでの 3D 錬金炉入手案内込み）を起動。
     3. **バニラかまど・燻製器（`FurnaceScreen` / `SmokerScreen`）右横**:
        - 見出し: `グルメ料理`
        - 要約: `6種の3D調理器具・定番40種＆AI料理`
        - ワンクリック CTA: **`レシピ手帳を開く`** → バニラかまど/燻製器をクリーンに閉じて `/cook`（`B-185` 料理画面）を起動（※溶鉱炉 `BlastFurnaceScreen` には出さない。またサーバー側に `cook` コマンド／料理機能が未導入のスロットではチップ自体を自動非表示にする）。

### 非ゴール（今回やらないこと）
- バニラ金床・醸造台・かまど自体のバニラレシピやスロット座標の改変。
- レイド中・エスクロー賭け対局中・エンチャント鍛造 3.8 秒ロックダウン中の強制メニュー離脱（これらは既存の Fail-Closed ロックを最優先で維持する）。
- 本番サーバー・`pins.json`・本番 DB の変更。

---

## 3. ロックした判断（`B-196`・`B-213` 監査教訓に基づく技術・安全契約）

1. **`← メニュー` デバウンス競合・ワールド落下防止契約（`B-213` Patrol P1 教訓の共通化）**:
   - 各画面の `← メニュー` 押下時に、先に `onClose()` や C2S `close` パケットを送ってから `HubClientMod.requestOpenMenuEntry(...)` を呼ぶ実装を **禁止** する（250ms デバウンスで `false` が返った際、現在の画面だけ閉じてワールドへ落ちるため）。
   - 必ず `HubClientMod.requestOpenMenuEntry(mc, targetEntryId, () -> notifyServerCloseOnce())` の **`beforeSend` コールバック内（デバウンス＆接続検証を通過した後）でのみ** 現画面のクローズ通知を送出する。
2. **ロックダウン・対局中の誤離脱ガード**:
   - `EnchantForgeScreen` の鍛造進行中（3.8 秒ロックダウン中）、`FuguCasinoScreen` の Crash 飛行中／スピン中、`FuguCardTableScreen` / `FuguRouletteScreen` のベット確定・対局進行中、`FuguKomaBattleScreen` の抽選決戦中は、`← メニュー` ボタンを `active = false`（グレーアウト＋理由ツールチップ表示）とし、事故離脱を防止する。
3. **バニラコンテナ外クリック誤ドロップ防止契約（`B-196` 準拠）**:
   - `AnvilScreen` / `BrewingStandScreen` / `FurnaceScreen` / `SmokerScreen` はいずれも `AbstractContainerScreen` サブクラスであるため、カーソルにアイテムを持った状態で右横サイドチップ領域をクリックした際にバニラが「コンテナ外クリック（slot `-999` ＝アイテム投げ捨て）」と誤認しないよう、`ScreenMouseEvents.allowMouseClick` および `allowMouseRelease` でパネル矩形内のクリック伝播を確実に遮断する。
   - `FurnaceScreen` / `SmokerScreen` は左側にバニラレシピ本（`AbstractRecipeBookScreen`）を持つため、レシピ本開閉時の `leftPos` 動的移動へ毎フレーム追従し、右余白が `MIN_EXPANDED_WIDTH` 未満になった場合は自動でコンパクト折りたたみチップへ退避する。

---

## 4. 手順 / レーン分割（並列非重複）

1. **Lane B1（`fugu-companion-client` — 純 Java レイアウト＆状態契約）**:
   - `BackToMenuButtonMath`（2 コンテナ案 C 基準 `442×256` の左ドック上端 `18px` タブ帯空き領域、および単一コンテナ画面の左上ヘッダ横安全座標の決定論計算）を実装。
   - `VanillaStationChipLayout`（金床・醸造台・かまど/燻製器の画面幅・レシピ本開閉に応じた `EXPANDED` / `COLLAPSED_MANUAL` / `COLLAPSED_AUTO` / `HIDDEN` 矩形計算）と折りたたみ設定永続化を実装し、全解像度・境界条件の JUnit 単体テストを作成する。
2. **Lane B2（`fugu-companion-fabric` — 共通ウィジェット・全画面配線・実機 Bot シナリオ）**:
   - `McGuiChrome`（または `HubBackButtons`）に `createBackToMenuButton(...)` を実装し、対象全専用 Screen へ組み込む（ロック中非活性ガード込み）。
   - `VanillaStationOverlay` を実装し、`FuguCompanionClient` のクライアント初期化へ 1 行登録する。
   - `src/clientBot` に実クライアント自動検証シナリオ `navigation-wave-b`（金床→鍛造→`← メニュー`、醸造台→錬金炉→`← メニュー`、代表専用 UI 往復）を追加する（本番 JAR `BOT_HITS=0` 厳守）。

---

## 5. 完了条件（品質ゲート＆証跡規律）

1. **単体テスト＆ビルド完全通過**:
   - `./gradlew :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:jar --rerun-tasks --no-daemon` 全件 PASS。
   - 本番 JAR 内 `BOT_HITS=0` / `JIJ_BOT_HITS=0`。
   - デバウンス中（250ms 以内連打）に `← メニュー` を押しても `notifyServerCloseOnce` が発火せず画面が落ちないことの単体テスト、および狭幅解像度・レシピ本展開時のチップ非重畳テストが全 PASS。
2. **独立 Read-Only コードパトロール合格**:
   - `docs/audits/YYYY-MM-DD-B-237-patrol.md` にて **`P0=0 / P1=0`**（全対象 Screen のクローズライフサイクル整合、コンテナ外ドロップ遮断、MC UI v2 パレット＆等倍フォント準拠）。
3. **実クライアント OpenGL 視覚検証 2 回連続 PASS ＆ 独立 Visual QA**:
   - `real-client-test.ps1 -Scenario navigation-wave-b -RequireCompanion` が **2 回連続 PASS**（`fuguErrors=0`）。
   - `docs/audits/YYYY-MM-DD-B-237-evidence-shots/` に ①金床横チップ、②醸造台横チップ、③かまど/燻製器横チップ（レシピ本展開時含む）、④代表専用 UI 群の `← メニュー` 表示と `/menu` 帰還後画面を保存し、独立マルチモーダル Visual QA で全枚 `P0=0 / P1=0`（重なり・文字切れ・ネオン色ゼロ）。

---

## 6. 実装チャットへの依頼文（着手用テンプレート）

```text
最新の AGENTS.md・docs/NEXT-CONTEXT.md・docs/batches/B-237-NAVIGATION-WAVE-B-BACK-BUTTON-AND-VANILLA-HOOKS.md を読み、fugu-coord.ps1 status と check-main-clean を確認したうえで、専用 worktree 上で B-237（導線再編 Wave B：McGuiChrome 共通『← メニュー』ボタン部品とデバウンス安全帰還の全専用 Companion UI 適用、およびバニラ金床・醸造台・かまど/燻製器右横の MC UI v2 石造りコンテキストチップ実装）を進め、単体テスト全PASS・BOT_HITS=0・独立パトロール・実クライアントOpenGL検証2回連続PASS＆Visual QAまで完了させてください。本番環境・pins.json・docs/STATUS.md・docs/NEXT-CONTEXT.md には触れないでください。
```
