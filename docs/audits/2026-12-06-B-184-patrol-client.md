# B-184 独立コードパトロール報告（クライアント＆`/menu`・スクリプト班）

- 日時: 2026-12-06
- 監査担当: 独立コードパトロール（Gemini 4 Neon）
- 対象ワークツリー: `C:\fugu-wt\wt-b184-fishing`（ブランチ `feat/b184-fishing-zukan-tank`、分岐元 `06b91fed`）
- 監査範囲: `fugu-companion-client`（`fishing/**`＋テスト）、`fugu-companion-fabric`（`fishing/**`、`FuguCompanionClient.java`、`FuguClientBotMod.java`、`FishingUiBotScenario.java`）、`fugu-command-hub/`、`distribution/scripts/stage-prod-26.2.ps1`、`distribution/scripts/real-client-test.ps1`（※`fugu-fishing/**` は除外）

---

## 総合判定

- **Verdict**: **FAIL**
- **検出件数**: **P0: 0 / P1: 4 / P2: 5**

プロトコル契約（`FFI1`/`FFA1` v1・サイズ上限・厳格 UTF-8・JSON パーサ）、`BOT_HITS=0` 隔離、`/menu` カタログ・`plugin.yml`・`stage-prod-26.2.ps1` 登録は堅牢に仕上がっている一方、以下の **P1 4 件**（`AGENTS.md` の人の OP 名テスト禁止違反、`FishingUiBotScenario` の画面閉鎖後 `refresh()` による失敗リスク、実背景色に対する WCAG AA コントラスト未達、1.0x 日本語縮小＆狭画面テキストはみ出し/重なり）が修正必須のため **FAIL** とする。

---

## チェック項目別サマリ

| 領域 | 状態 | 概要 |
|---|---|---|
| Wire プロトコル (`FFI1`/`FFA1` v1) | PASS（テスト素材に P1-1） | Magic/Version/上限(262144/4096)/厳格UTF-8/JSON深さ制限(32)・数値範囲検証・全フィールド一致は良好。ただしテストデータに人の OP 名が混入（P1-1）。 |
| 画面描画＆UI デザインシステム v2 | **FAIL（P1-3, P1-4）** | `442×256` 2 コンテナ・石目・トウヒ木ヘッダ・6 `McCreativeTabButton`・`McLightDisabledButton`・紫枠ツールチップ準拠。ただし実面（`SLOT_TILE_BG`/`SLOT_TILE_LOCKED`/`CARD_BG_DISABLED`）上の WCAG AA 未達（P1-3）と、ボタン 1.0x 縮小・狭画面オーバーフロー/重なり（P1-4）あり。 |
| 入力処理＆エッジケース | PASS（軽微 P2-3） | Hitbox と描画矩形一致、フィルタ変更・縮小時のページクランプ、ゼロ除算防御、ESC 二重送信防止は良好。 |
| ライフサイクル＆`BOT_HITS=0` 隔離 | PASS（軽微 P2-2） | `src/main`・`src/client` から `src/clientBot` への参照ゼロを確認。`FuguCompanionClient` の登録・切断/ワールド移動クリアも実装済み。 |
| `/menu` (`fugu-command-hub`) | PASS（マージ注意 P2-5） | `summary` 12 文字（≤22）、`detail` 33 文字（≤56）、`HOME_RECOMMENDED` 未変更、`softdepend: FuguFishing`、単体テスト更新すべて整合。 |
| `FishingUiBotScenario` & `real-client-test.ps1` | **FAIL（P1-2）** | `fugubot1` のみ使用、`TimeoutSec=240`、`report.json` 形式整合。ただし `closeCurrentScreen()` 後に `FishingNetworking.refresh()` で設置確認する設計に致命的デッドロック/画面再表示リスクあり（P1-2）。 |
| `stage-prod-26.2.ps1` | PASS | `FuguJukebox.jar` と完全対称に 3 箇所へ `FuguFishing.jar` を登録。本番保護・既存フラグ非破壊。 |

---

## 詳細指摘一覧

### P1（マージ・実機検証前に修正必須）

#### [P1-1] `AGENTS.md` 保護ルール違反: 単体テストに人の OP 名（`poterian0818`, `sato`）を使用
- **箇所**:
  - `fugu-companion-client/src/test/java/dev/fugu/companion/client/fishing/FishingProtocolCodecTest.java:38`（`"poterian0818"`）
  - `fugu-companion-client/src/test/java/dev/fugu/companion/client/fishing/FishingProtocolCodecTest.java:93`（`"sato"`）
- **影響**: `AGENTS.md` 安全・保護ルール「ボットは `fugubot1`〜`fugubot3` のみ。人の OP 名 5 名（`kanntakun05` / `poterian0818` / `kantatest` / `sato` / `ttmhs417`）をテストに使わない」に直接抵触する。
- **修正案**: `"poterian0818"`・`"sato"` を `"fugubot2"`・`"fugubot3"`（または `"angler_demo_1"` 等の汎用ダミー名）へ置換する。

---

#### [P1-2] `FishingUiBotScenario`: 画面を閉じた直後に `FishingNetworking.refresh()` で設置反映を待つ構造矛盾＆同一 tick 二重購入
- **箇所**:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FishingUiBotScenario.java:588, 625-635, 672-683`
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FishingUiBotScenario.java:555-566`
- **影響**:
  1. 行 588 の `closeCurrentScreen(client)` で `FishingTerminalScreen.onClose()` が呼ばれ、サーバーへ `CLOSE` が送信されてセッションが終了する。その直後の `PLACE_AQUARIUM`（行 628）および `PLACE_GYOTAKU`（行 675）で、閉じた状態のセッションに対し `FishingNetworking.refresh(snap.generation())` を送信して `snap.displays()` の更新を待っている。
     - サーバーが未オープンセッションからの `REFRESH` を無視する実装なら、`snap.displays()` が永遠に更新されず 35 tick 後に **確実に `IllegalStateException` で FAIL** する。
     - 逆にサーバーが `REFRESH` に対して `open=true` のスナップショットを返す実装なら、`FishingNetworking`（行 54-56）が `FishingTerminalScreen` を自動再オープンしてしまい、直後の `PLACE_GYOTAKU` / `INSERT_DISPLAY_FISH` のワールド操作・インベントリ操作を妨害する。
  2. 行 558-563 の `BUY_DISPLAYS_WAIT` では、水槽キットと魚拓フレームの 2 件の `buyItem(..., snap.generation())` を **同一 tick・同一 `generation`** で連続送信している。サーバー側で `generation` が 1 回の更新ごとに進む場合、2 件目が stale 拒否され 25 tick 後のリトライ頼みになる。
- **修正案**:
  1. `PLACE_AQUARIUM` / `PLACE_GYOTAKU` の設置完了確認は `FishingNetworking.refresh()` に依存せず、所持キット消費（`findInventorySlot` が `-1` になる）または設置座標近傍の `Interaction` / `BlockDisplay` エンティティ出現を待機し、設置数の最終確認は `/fish` を開き直す `TANKS_OPEN_WAIT` で行う。
  2. `BUY_DISPLAYS_WAIT` は 1 品ずつ購入（1 品目の所持または `generation` 更新を確認してから 2 品目を送信）する。

---

#### [P1-3] WCAG AA（≥ 4.5:1）コントラスト未達（実描画背景に対する文字色の輝度不足）
- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java:704-710`（図鑑スロット左肩レア印）
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java:774-785`（受取済みマイルストーンチップ）
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java:847-853`（売却スロット左肩レア印）
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java:907-953`（ショップ残高不足カード）
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/fishing/FishingLayoutMath.java:448-459`（`rarityColorOnLight`）
  - `fugu-companion-client/src/test/java/dev/fugu/companion/client/fishing/FishingLayoutMathTest.java:159-165`
- **影響**: `FishingLayoutMathTest` は `PANEL_BG`（`#C6C6C6`）とのみ照合しているため見逃されているが、実際の描画先である暗いタイル/無効カード面で WCAG AA 基準（4.5:1）を複数箇所で下回っている。
  1. **未発見図鑑のレア印**（行 709）: `SLOT_TILE_LOCKED`（`#9A9A9A`）上に `TEXT_MUTED`（`#6B6B6B`）→ コントラスト **1.89:1**（ほぼ視認不可）。
  2. **発見済/売却スロットのレア印**（行 709, 852）: `SLOT_TILE_BG`（`#B6B6B6`）上に `rarityColorOnLight` → `LEGENDARY`（`#7A3B00`: **4.22:1**）、`EPIC`（`#6B21A8`: **4.30:1**）、`UNCOMMON`（`#14532D`: **4.49:1**）がいずれも 4.5:1 未満。
  3. **ショップ残高不足カード**（行 930, 952）: `CARD_BG_DISABLED`（`#A4A4A4`）上に `INK_RED`（`#881337`: **3.84:1**）と `INK_SECONDARY`（`#3F3F3F`: **4.22:1**）。
  4. **受取済みマイルストーンチップ**（行 774, 783）: `CARD_BG_DISABLED`（`#A4A4A4`）上に `INK_GREEN`（`#14532D`: **3.66:1**）。
- **修正案**:
  - 未発見図鑑レア印を `McUiPalette.INK_PRIMARY`（`#1E1E1E`、対 `#9A9A9A` で **5.93:1**）に変更する。
  - `FishingLayoutMath.rarityColorOnLight` を `SLOT_TILE_BG`（`#B6B6B6`）上で ≥ 4.5:1 となる濃インクへ調整（例: `UNCOMMON -> 0xFF0E4423`、`EPIC -> 0xFF56188A`、`LEGENDARY -> 0xFF632E00`）し、`FishingLayoutMathTest` で `McUiPalette.SLOT_TILE_BG` に対する検証を追加する。
  - ショップ無効カードの説明文には `McUiPalette.TEXT_ON_DISABLED`（**5.07:1**）、`"コイン不足"` には `McUiPalette.TEXT_DANGER`（`#680D0D`、**5.26:1**）を使用する。
  - 受取済みマイルストーンチップ文字には `McUiPalette.TEXT_ON_DISABLED`（**5.07:1**）を使用する。

---

#### [P1-4] 日本語 1.0x 縮小崩れ＆狭画面でのテキストはみ出し・重なり
- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java:198, 1948`（左フッター `ミニゲーム: OFF` ボタン）
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java:386`（左ドック `statusArea` 3 行目）
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java:743-749`（空マイルストーン帯テキスト）
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java:855-868`（売却タブ `sizeStr` と価格ピルの重なり）
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java:929-930`（ショップ説明領域の下限クランプ）
- **影響**:
  1. 標準 `442×256` で `minigameToggleBtn` の幅は `71px`（内側 `maxW=67px`）に対し、`"ミニゲーム: OFF"` は約 `73〜76px` となり、`FishingStoneButton.drawButtonLabel`（行 1948）で `0.72〜0.90x` に縮小描画されて日本語ビットマップ文字が滲む（1.0x 原則に反する）。
  2. 左ドック `renderStatusArea` の 3 行目（`"餌: ..."`、行 386）は `y + 35`（下端 `sa.y + 47`）に無条件描画されており、4 行目（行 390）のような下端ガードがない。`427×240` や `340×210`（`statusH = 43`）では `statusArea` 下枠を 4px 突き抜けて `selectedPreviewCard` に重なる。
  3. 売却タブ（行 855）で `c.height() >= 38` のとき `sizeStr` を `icon.bottom() + 1`（`c.y + 21..29`）へ描くが、値札ピルは `c.bottom() - 12`（`height=38` で `c.y + 26`）から始まるため、セル高 `38〜41px` の解像度帯（`480×270` 等）で **`sizeStr` と値札ピルが 3〜4px 重なる**。
  4. マイルストーン空時の文言（行 745）に `trim(..., strip.width() - 12)` がなく、狭画面で右端からはみ出す。
  5. ショップカードの `descH = Math.max(10, c.bottom() - 16 - (c.y + 16))`（行 929）により、狭画面（`cellH=39`）で説明領域が `c.y + 26` まで押し出されて価格ピル（`c.y + 25`）と 1px 干渉する。
- **修正案**:
  - `minigameToggleBtn` ラベルを `"ミニ: ON"` / `"ミニ: OFF"`（または `"演出: ON"` / `"演出: OFF"`）に短縮し、標準サイズで 1.0x 描画に収める。
  - 行 386 を `if (y + 35 + 8 <= sa.bottom() - 2)` でガードする。
  - 行 855 の条件を `c.height() >= 42` に引き上げる。
  - 行 745 に `trim(..., Math.max(16, strip.width() - 12))` を適用する。
  - 行 929 を `int descH = c.bottom() - 16 - (c.y + 16); if (descH >= 9) { ... }` とする。

---

### P2（改善推奨・保守性・エッジケース）

#### [P2-1] `renderNoticeBar`: `localFeedback` 表示時に直前サーバー通知の `noticeTone` を誤継承
- **箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java:597-610`
- **影響**: 直前のサーバー通知がエラー（`noticeTone = "danger"`）だった状態でミニゲーム ON/OFF を切り替えると、肯定的な `localFeedback`（`"引き上げミニゲーム: ON"`）が赤色（`INK_RED`）で表示される。
- **修正案**: `!localFeedback.isBlank()` のときは `McUiPalette.INK_BLUE`（または専用 `localFeedbackTone`）で描画する。

#### [P2-2] サーバー主導クローズ時の冗長な `CLOSE` 再送と、ワールド移動/切断時の画面未クローズ
- **箇所**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/fishing/FishingNetworking.java:63-66`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java:1309-1319`
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguCompanionClient.java:154, 178`
- **影響**: サーバーが `open=false` を送って画面を閉じた際も `removed()` 経由で C2S `CLOSE` を送り返してしまう。また `DISCONNECT` / `AFTER_CLIENT_LEVEL_CHANGE` で `FishingClientState` はクリアされるが、開いている `FishingTerminalScreen` 自体は閉じられないため、別ディメンションへ強制テレポートされた直後に古い `this.snapshot` の画面が残り得る。
- **修正案**: `FishingTerminalScreen` に `markClosedByServer()`（`closeNotified = true`）を追加し、`FishingNetworking` の `open=false` 分岐で呼んでから `setScreen(null)` する。また `FuguCompanionClient` の切断・ワールド移動イベントで `client.gui.screen() instanceof FishingTerminalScreen` なら `setScreen(null)` する。

#### [P2-3] `FishingTerminalScreen` / `FishingLayoutMath` の軽微な不整合・未使用コード・連打耐性
- **箇所**:
  - `FishingTerminalScreen.java:53`: 未使用定数 `EPIC_PURPLE_DARK = 0xFFFF88FF`。
  - `FishingLayoutMath.java:462`: `noticeColor(String)` が画面側から未参照（`renderNoticeBar` が暗帯ではなく石面上描画のため）。
  - `FishingTerminalScreen.java:762, 795`: `renderMilestoneStrip` が `m.claimable()` のみ判定しており、`firstClaimableMilestone()`（行 1650）の `m.claimable() && !m.claimed()` と不一致。
  - `FishingTerminalScreen.java:713`: 極小解像度（`340×210`, `cellH=22`）では図鑑スロットの値札ピルが 18×18 アイコン下端に重なる（`c.height() >= 30` でのみ値札描画するか、アイコン縮小検討）。
  - `FishingTerminalScreen.java:1079`: 大会ヘッダ賞金行ガード `th.height() >= 42` は `height == 42` で下枠に 1px 接触するため `>= 44` が望ましい。
  - `FishingTerminalScreen.java:268`: `extractRenderState` 内で毎フレーム `syncWidgets()` を呼んでいる（状態変化時のみで十分）。
  - `FishingTerminalScreen.java:1353-1375`: 売買・受取アクションにクライアント側連打デバウンスがない（サーバー側 `generation` 検証依存）。

#### [P2-4] `FishingUiBotScenario`: 途中失敗時のディスプレイ掃除漏れ＆毎 tick `selectFishForTest` 送信
- **箇所**:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FishingUiBotScenario.java:768-773, 1285-1304`
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FishingUiBotScenario.java:421-427`
- **影響**:
  1. `placedDisplayIds` が `TANKS_OPEN_WAIT` まで埋まらないため、`PLACE_GYOTAKU` や `INSERT_DISPLAY_FISH` で失敗した場合 `bestEffortCleanup` で設置済み水槽が削除されず検証サーバーへ残留する。
  2. `TERMINAL_FROM_MENU_WAIT` で `selectedFishId` 反映待ち中、最大 30 tick 連続で毎 tick `selectFishForTest` を送信する。
- **修正案**: `cleanupPlacedDisplays` で `FishingClientState.get().snapshot().displays()` の ID も補完回収する。`selectFishForTest` は初回と `subTicks == 15` のリトライのみ送信する。

#### [P2-5] `main` 先行コミットとのマージ競合注意
- **箇所**: `FuguCompanionClient.java`, `FuguClientBotMod.java`, `fugu-command-hub/src/test/java/dev/fugu/hub/HubCatalogTest.java`
- **影響**: 本ブランチ分岐元 `06b91fed` 以降、`main` 側に `PetBackAccessory*`、`pet-backpacks`、`HubCatalog` の `keepOpen`/`defaultPinned` 変更が入っている。統合時に機械的上書きすると `main` の変更を巻き戻す恐れがある。
- **修正案**: マージ前に `main` との差分を確認し、両ブランチの変更（`HubCatalogTest` の `expectedKeepOpen` 件数等）を正しく合流させること。

---

## R2 再監査結果

- 日時: 2026-12-06
- **Verdict**: **PASS**
- **残存件数**: **P0: 0 / P1: 0 / P2: 2**（いずれも非ブロッカー：既存の `main` マージ注意＋軽微な検出半径メモ）

### R1 指摘・P0-3 の解消確認

| ID | 状態 | 確認内容 |
|---|---|---|
| **P0-3** | **解消** | `FishingUiBotScenario.java:304-308` で初期シード 5 件がすべて `fish admin catch <user> <fishId>` へ切替済み（図鑑・記録・大会・インベントリが一貫登録される）。 |
| **P1-1** | **解消** | `FishingProtocolCodecTest.java:38,93` を `"fugubot2"` / `"fugubot3"` へ置換済み。`fugu-companion-client/src` 配下で人の OP 名 5 名の grep 検出ゼロを確認。 |
| **P1-2** | **解消** | `FishingUiBotScenario.java:565-616` で水槽→魚拓の逐次購入へ変更済み。`618-718` で閉鎖セッションに対する `FishingNetworking.refresh()` を廃止し、`countMatchingItems` によるキット消費＋`hasNearbyDisplayEntity` によるワールド内 Display 確認へ置換済み。`768,779` で `fish tanks` により安全再オープン。 |
| **P1-3** | **解消** | `FishingLayoutMath.java:451-462` で `rarityColorOnLight` を濃インク化（対 `SLOT_TILE_BG #B6B6B6` で UNCOMMON 5.54:1 / RARE 5.11:1 / EPIC 5.47:1 / LEGENDARY 5.39:1 / COMMON 8.23:1）。未発見レア印を `INK_PRIMARY`（5.93:1）、受取済みマイルストーンとショップ無効説明を `TEXT_ON_DISABLED`（5.07:1）、ショップ残高不足を `TEXT_DANGER`（5.26:1）へ変更し、`FishingLayoutMathTest.java:165-192` にも全背景検証を追加済み。 |
| **P1-4** | **解消** | `FishingTerminalScreen.java:149,207` で `"ミニ: ON"` / `"ミニ: OFF"` へ短縮し 1.0x 表示確保。`387`（左ドック 3 行目ガード）、`722`（極小セル時図鑑値札ガード `>= 30`）、`756`（空マイルストーン `trim`）、`867`（売却サイズ表示 `>= 42`）、`941-942`（ショップ説明 `descH >= 9`）すべて適用済み。 |
| **P2-1** | **解消** | `FishingTerminalScreen.java:63,106,610-615,1350-1353,1420` で `localFeedbackTone` を独立保持し、`FishingLayoutMath.noticeColorOnLight` を使用するよう修正済み。 |
| **P2-2** | **解消** | `FishingTerminalScreen.markClosedByServer()` を追加し、`FishingNetworking.java:65`（`open=false`）および `FuguCompanionClient.java:156-160,185-189`（切断・ワールド移動）で呼び出して画面クローズ＆冗長 `CLOSE` 抑止を実装済み。 |
| **P2-3** | **解消** | `EPIC_PURPLE_DARK` 削除、`noticeColorOnLight` へ整理、`renderMilestoneStrip` の `m.claimable() && !m.claimed()` 統一（行 773）、大会ヘッダ `>= 44`（行 1100）、毎フレーム `syncWidgets()` 撤廃（行 274-277）、`allowDebouncedAction()` 200ms デバウンス（行 1355-1362, 1391-1460）すべて適用済み。 |
| **P2-4** | **解消** | `FishingUiBotScenario.java:434-441` で `selectFishForTest` を初回＋15 tick リトライのみへ抑制、`947-961, 1349-1362` で途中失敗時の `fish tanks` 再取得＋スナップショット併用クリーンアップを実装済み。 |

### R2 残存・新規軽微メモ（P2・非ブロッカー）

1. **[P2-5（継続）] `main` 先行コミットとのマージ競合注意**: マージ時に `FuguCompanionClient.java`・`FuguClientBotMod.java`・`HubCatalogTest.java` で `main` の先行変更を保持すること。
2. **[P2-6（新規・軽微）] `FishingUiBotScenario.java:701` の `hasNearbyDisplayEntity` 半径**: `GYOTAKU_BLOCK_POS (10001.5, 151.5, 10004.5)` から `AQUARIUM_BLOCK_POS (9999.5, 150.5, 10003.5)` までの各軸差が `(2.0, 1.0, 1.0)` のため、半径 `2.5` だと既設水槽の `BlockDisplay` を拾って `displaySpawned` が常に `true` になり得る（ただし `kitConsumed` 検証と `TANKS_OPEN_WAIT` の `displaysObserved >= 2` 検証が効いているため実害なし。余裕があれば半径 `1.5` へ絞るとより厳密）。

### 結論

クライアント側・`/menu`・スクリプト一式について、R1 の全 P1/P2 および P0-3 がリグレッションなく解消されたことを確認した。**`BOT_HITS=0`**・WCAG AA・プロトコル契約・保護ルールすべて適合のため、**Client Patrol R2: PASS（P0: 0 / P1: 0 / P2: 2）** と判定する。
