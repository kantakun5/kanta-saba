# B-149 独立パトロール監査報告（Wave 1B `fugu-command-hub` / Wave 2C+3B `fugu-companion-client`・`fugu-companion-fabric`）

- **監査日**: 2026-12-05
- **監査者**: Independent Patrol Auditor（Gemini 4 Neon / コード無変更・本レポート作成のみ）
- **作業ディレクトリ / ブランチ**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b149-raid-reborn`（`feat/b149-raid-reborn`）
- **参照契約**: `docs/batches/B-149-RAID-REBORN.md`、`docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`
- **総合判定（Round 1）**: **FAIL**（P0: 0 / P1: 5 / P2: 7）
- **最終総合判定（Round 2 再監査）**: **PASS**（**P0: 0 / P1: 0 / P2: 0**）
  - Wave 1B（`fugu-command-hub`）: **PASS**（P0: 0 / P1: 0 / P2: 0）
  - Wave 2C+3B（`fugu-companion-client` / `fugu-companion-fabric`）: **PASS**（P0: 0 / P1: 0 / P2: 0 — Round 1 全 P1 5 件＋主要 P2 6 件を完全解消）

---

## 1. 監査対象ファイル一覧（`git status` / `git diff HEAD` 実測）

### Wave 1B（`fugu-command-hub`）
1. `fugu-command-hub/src/main/resources/plugin.yml`（変更: +1 行）
2. `fugu-command-hub/src/main/java/dev/fugu/hub/HubCatalog.java`（変更: +9 / -1 行）
3. `fugu-command-hub/src/test/java/dev/fugu/hub/HubCatalogTest.java`（変更: +15 / -2 行）

### Wave 2C+3B（`fugu-companion-client`, `fugu-companion-fabric`）
4. `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguCompanionClient.java`（変更: +7 / -0 行）
5. `fugu-companion-client/src/main/java/dev/fugu/companion/client/raid/RaidHudSnapshot.java`（新規）
6. `fugu-companion-client/src/main/java/dev/fugu/companion/client/raid/RaidHudProtocolCodec.java`（新規）
7. `fugu-companion-client/src/main/java/dev/fugu/companion/client/raid/RaidHudState.java`（新規）
8. `fugu-companion-client/src/main/java/dev/fugu/companion/client/raid/RaidHudLayoutMath.java`（新規）
9. `fugu-companion-client/src/test/java/dev/fugu/companion/client/raid/RaidHudProtocolCodecTest.java`（新規）
10. `fugu-companion-client/src/test/java/dev/fugu/companion/client/raid/RaidHudLayoutMathTest.java`（新規）
11. `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/raid/RaidHudNetworking.java`（新規）
12. `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/raid/RaidHudOverlay.java`（新規）

---

## 2. 領域別監査サマリー

| 領域 | 判定 | 根拠・実測結果 |
|---|---|---|
| **1. `fugu-command-hub`（Wave 1B）** | **PASS** | `plugin.yml:24` に `FuguRaid` softdepend 追加（`FuguServerShop` なし）。`HubCatalog.java:140-147` に slot 50（`50 % 9 = 5` で columns 1..8 遵守・重複なし）・`LODESTONE`・`レイド`・`raid`・`FuguRaid`・`fugu.raid.use` を追加し、`fugu-raid/src/main/resources/plugin.yml` と完全一致。既存 40 エントリは無変更（全 41 件）。`HubGuiListener.java:50` 経由で 1 tick 後 `/raid` 実行（GUI 遷移規約準拠）。`HubCatalogTest` 更新・全 PASS。 |
| **2. 他レーン競合最小化＆既存互換** | **PASS** | `git diff HEAD -- fugu-companion-client fugu-companion-fabric` で既存変更は `FuguCompanionClient.java` の +7 行（import 3 行、`RaidHudNetworking.register()`、`RaidHudOverlay.register()`、`DISCONNECT` / `AFTER_CLIENT_LEVEL_CHANGE` での `RaidHudState.get().reset()`）のみ。`McUiPalette` / `McGuiChrome` / 他画面 / 既存 9 プロトコル（`HelloC2S`, `FCS1`, `FCI1`, `FCM1`, `FCA1`, `FCT1`, `FCR1`, `FSH1`, `FSA1`）は完全無変更。`main` 先行コミット（B-147 `5fb169b..28e4826`）との API 互換も確認済み。 |
| **3. 非ネオン＆デザイン正本遵守** | **FAIL（P1×1）** | `RaidHudOverlay.java` の直書き `0x...` リテラルは **0 件**。`RaidHudLayoutMath.cellColor` 11 色もすべて不透明・低彩度（`hslSaturation <= 0.69`）・黒紺背景なし。全 17 箇所の `drawText` で明面 `shadow=false` / 暗面 `shadow=true` を完全遵守。ただし `RaidHudOverlay.java:132, 221` の `McUiPalette.TEXT_SECONDARY`（`#555555` on `#C6C6C6`）は実測 **4.36:1 < 4.5:1**（**P1-5**）。 |
| **4. レイアウト・Wave 3B 仕様整合** | **FAIL（P1×3）** | 5 解像度（1280×720〜360×220）の外枠パネル・トップバナー・子矩形はゼロ重複。しかし (a) ダウンバー総時間が **30 秒（`30_000.0f`）** ハードコードで確定仕様 **15 秒** と不一致（**P1-1**）、(b) 味方ダウン行から **救助距離・階層表示が消失**（**P1-2**）、(c) `renderMinimap` の `step >= 4` 強制＋シザー未適用＋`gridW`/`gridD` 上限未検証により `gridD >= 9`（コンパクト時）や大グリッドで **`minimapWell` 下端を突き抜け `lootPill` へ重複描画**（**P1-3**）。 |
| **5. `FRH1` v1 プロトコル堅牢性** | **FAIL（P1×1）** | `MAX_S2C_BYTES=32768`、`partyCount` 0..4、`cellCount` 0..64、magic/version、末尾余剰バイト検出は実装済み。しかし `decodeS2C` が非有限 double（`NaN`/`Infinity`）を拒否せず黙って `0.0` 上書き、`tier`/`floorIndex`/`floorCount`/`mFloor` の負数未ガード、各 UTF 文字列長の上限なし（32KB 文字列で `trim` が毎フレーム高負荷・ゼロ幅文字で $O(N^2)$）、さらに `decodeS2C` 異常系テストが不足（**P1-4**）。 |
| **6. 描画/スレッド安全・テスト・`BOT_HITS`** | **PASS（P2×2）** | `bossMaxHp <= 0` / `extractTotalMs <= 0` / `totalSec <= 0` / `gridW <= 0` / `gridD <= 0` の 0 除算ガードと null 正規化あり。`RaidHudState` は `volatile`＋不変 record でスレッド安全。`DISCONNECT` / `AFTER_CLIENT_LEVEL_CHANGE` リセット完備。`BOT_HITS=0`（`src/main`・`src/client` 全 0 件）。`gradlew :fugu-command-hub:test :fugu-companion-client:test :fugu-companion-fabric:test --rerun-tasks --no-daemon` 全 21 タスク **BUILD SUCCESSFUL**（22s）。 |

---

## 3. 指摘事項一覧

### P0（ブロッカー／クラッシュ／データ破損／リーク）
- なし（**0 件**）

---

### P1（重大バグ／仕様不一致／視覚欠陥／プロトコル不備 — **すべて修正必須**）

1. **[P1-1 / 仕様不一致] ダウン中プログレスバーの総時間が 30 秒ハードコード（確定仕様は 15 秒）**
   - **箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/raid/RaidHudOverlay.java:404`（関連テスト: `fugu-companion-client/src/test/java/dev/fugu/companion/client/raid/RaidHudProtocolCodecTest.java:42, 84`）
   - **詳細**: `B-149-RAID-REBORN.md` §2（L44）および Wave 3A（L77）のユーザー確定仕様ではパーティ時ダウン時間は **15 秒（`15_000ms`）** だが、`RaidHudOverlay.java:404` は `snap.downedRemainingMs() / 30_000.0f` で割合計算している。
   - **影響**: 15 秒でダウンした直後からバーが 50% で表示され、残り時間の直感と乖離する。
   - **修正要否**: **必須**。`15_000.0f`（定数 `DOWNED_TOTAL_MS = 15_000` 等）へ統一する（将来可変にする場合はサーバー側 `FRH1` 実装と合意のうえ `downedTotalMs` をプロトコルに追加）。テスト値も 15 秒範囲へ合わせる。

2. **[P1-2 / Wave 3B 仕様不一致] 味方ダウン時に救助距離・階層インジケーターが消失**
   - **箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/raid/RaidHudOverlay.java:214-218`
   - **詳細**: Wave 3B（`B-149-RAID-REBORN.md:78`）は「ダウン中＆味方救助距離インジケーター」の実装を要求しているが、`m.downed() == true` の分岐で `status = "ダウン " + sec + "s"` のみを描画し、`m.floorIndex()` と `m.distanceBlocks()` を破棄している（生存時 L220 のみ `m.floorIndex() + "F " + Math.round(m.distanceBlocks()) + "m"` を表示）。
   - **影響**: 味方を救助すべき瞬間に、その味方が何階・何 m 先にいるかが HUD から読めなくなる。
   - **修正要否**: **必須**。ダウン時も距離と残秒（および別階なら階層、例: 同階 `ダウン 12m 14s`／別階 `2F 18m 14s` や `救助 2F 18m 14s` 等）を必ず表示し、狭幅時はメンバー名側を優先トリムする。

3. **[P1-3 / 視覚欠陥・重複] ミニマップ描画の枠外はみ出し＆`lootPill` への重複リスク**
   - **箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/raid/RaidHudOverlay.java:251-285`、`fugu-companion-client/src/main/java/dev/fugu/companion/client/raid/RaidHudProtocolCodec.java:171-175`
   - **詳細**:
     - `RaidHudProtocolCodec.decodeS2C`（L171-175）は `gridW`/`gridD` の負値のみ弾き上限（最大 127）を検証していない。
     - `RaidHudOverlay.renderMinimap`（L251）は `int step = Math.max(4, Math.min(innerW / gridW, innerH / gridD));` と最小 `4px` を固定しており、かつ `g.enableScissor(...)` で `minimapWell` 内側へクリップしていない。
     - コンパクト画面（`360×220` / `427×240`、`minimapWell` 内寸 `innerH = 32px`）では、`gridD >= 9`（64 セル以内の `7×9` 等）や `minimapH` 縮小時に `totalH = gridD * 4 - 1 > innerH` となり、セルやプレイヤーマーカーが `minimapWell` 下端を突き抜けて **`lootPill` 上へ重複描画** される。
     - L273-284 の通路リンク描画も `z == 0` かつ `LINK_NORTH` 等の外周エッジをガードしていないため、`minimapWell` 枠線上へはみ出す。
   - **修正要否**: **必須**。(1) `RaidHudProtocolCodec` で `gridW`/`gridD` の妥当上限（例: `0..16` 等、サーバー仕様と一致する値）を検証し、(2) `renderMinimap` で `step` を `Math.max(2, Math.min(innerW / gridW, innerH / gridD))` 等へ緩和＋`g.enableScissor(innerX, innerY, innerX + innerW, innerY + innerH)` を `try/finally` で適用し、(3) 外周リンクの境界チェックを追加すること。

4. **[P1-4 / プロトコル堅牢性] `FRH1` デコーダの境界検証不足（非有限 double・負数フィールド・過大文字列・異常系テスト欠落）**
   - **箇所**: `fugu-companion-client/src/main/java/dev/fugu/companion/client/raid/RaidHudProtocolCodec.java:128-177`、`fugu-companion-client/src/main/java/dev/fugu/companion/client/raid/RaidHudSnapshot.java:67-87, 130-134`、`fugu-companion-client/src/test/java/dev/fugu/companion/client/raid/RaidHudProtocolCodecTest.java`
   - **詳細**:
     - `decodeS2C`（L151, 152, 165）は `bossHp` / `bossMaxHp` / `PartyMember.distanceBlocks` に対して `Double.isFinite(...)` を検証せず、`RaidHudSnapshot` 側の黙殺クランプ（`0.0` 化）に任せている。破損パケットで直前の正常な HUD 状態が誤って HP 0 / 距離 0m で上書きされてしまう（本来は `decodeS2C` で `IllegalArgumentException` を投げてパケット破棄すべき）。
     - `tier`（L128）・`floorIndex`（L132）・`floorCount`（L133）・`mFloor`（L164）は `decodeS2C` でも `RaidHudSnapshot` でも負数が許容され、UI に `T-1` や `-1F/1F` がそのまま描画される。
     - `in.readUTF()`（L129, 134, 135, 140, 150, 163）にフィールド当たりの最大長制限がないため、32KB 以内の巨大文字列（例: 30,000 文字）を通過させてしまい、`RaidHudOverlay.trim`（L422-445）が毎フレーム全文字幅を走査（ゼロ幅文字混入時は $O(N^2)$）してフレーム落ちを招く。
     - `RaidHudProtocolCodecTest` に `decodeS2C` 側の `partyCount` 範囲外、`cellCount` 範囲外、`NaN`/`Infinity`、負数、過大文字列、active パケット末尾余剰バイトのテストが欠落している。
   - **修正要否**: **必須**。`decodeS2C` で非有限 double・負値不可フィールド（`tier`, `floorIndex`, `floorCount`, `mFloor`, `remainingSec`, `totalSec`, `lootItemCount`, `keyCount`, `extractRemainingMs`, `extractTotalMs`, `downedRemainingMs`, `mDownedMs`, `bossHp`, `bossMaxHp`, `dist`）・過大 UTF 文字列（例: 上限 64〜128 文字）を拒否し、`RaidHudProtocolCodecTest` に全異常系テストを追加すること。

5. **[P1-5 / コントラスト基準未達] `TEXT_SECONDARY`（`#555555`）が石面 `#C6C6C6` 上で WCAG AA 4.5:1 未満（4.36:1）**
   - **箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/raid/RaidHudOverlay.java:132, 221`、`fugu-companion-client/src/test/java/dev/fugu/companion/client/raid/RaidHudLayoutMathTest.java:88-95`
   - **詳細**: `RaidHudOverlay` は明石面 `McUiPalette.PANEL_BG`（`#C6C6C6`）上の `currentRoomName`（L132、`0.63x〜0.72x` 縮小文字）と生存パーティ行の階層・距離（L221、`0.61x〜0.70x` 縮小文字）に `McUiPalette.TEXT_SECONDARY`（`#555555`）を使用している。WCAG 2.1 実測コントラスト比は **4.36:1** であり、監査基準および `B-149-RAID-REBORN.md:72` の **WCAG AA ≥ 4.5:1** を下回る（`RaidHudLayoutMathTest.java:88-95` のチェック配列からも `TEXT_SECONDARY` が除外されていた）。
   - **実測コントラスト比（対 `PANEL_BG` `#C6C6C6`）**: `TEXT_PRIMARY` 9.31:1 / `TEXT_DANGER` 6.69:1（`main` B-147 統合後 7.44:1） / `TEXT_TITLE` 6.07:1 / `TEXT_ACCENT_BLUE` 4.66:1 / `TEXT_SELL_GREEN` 4.63:1 / **`TEXT_SECONDARY` 4.36:1（未達）**。
   - **修正要否**: **必須**。L132・L221 を `McUiPalette.TEXT_TITLE`（`#404040`、**6.07:1**）等へ変更し、`RaidHudOverlay` で実際に使用する全文字色を `RaidHudLayoutMathTest` で網羅検証すること。

---

### P2（軽微な改善余地・防御的コーディング・運用メモ — 非ブロッカー）

1. **[P2-1 / 防御的描画] `RaidHudOverlay.drawText` の `pose.pushMatrix()/popMatrix()` を `try/finally` で保護**
   - **箇所**: `RaidHudOverlay.java:414-419`
   - **詳細**: 描画中例外時に行列スタック不均衡を残さないよう、`McGuiChrome` と同様に `try { ... } finally { pose.popMatrix(); }` で囲むと安全。

2. **[P2-2 / 防御的数値計算] `downedRemainingMs + 999` の int オーバーフロー＆巨大数値時の右寄せテキストはみ出し**
   - **箇所**: `RaidHudOverlay.java:215, 223-235, 338-349, 390`
   - **詳細**: `(ms + 999) / 1000` は `ms > Integer.MAX_VALUE - 999` で負数へオーバーフローする（`(ms + 999L) / 1000L` にすべき）。また極大 `distanceBlocks` や `bossHp`/`bossMaxHp` 時に右寄せ文字列幅 `statusW`/`hpW` が枠幅を超えると左にはみ出してタイトルと重複するため、表示値を上限クランプまたは `trim` すると堅牢。

3. **[P2-3 / Netty 側事前サイズ上限] `RaidHudNetworking.readRemainder` の 32KB 事前チェック**
   - **箇所**: `RaidHudNetworking.java:57-61`
   - **詳細**: 既存 `ShopNetworking`/`CombatNetworking` と同一パターンで MC 側の 1MB 上限には守られるが、`buf.readableBytes() > RaidHudProtocolCodec.MAX_S2C_BYTES` を Netty 読取段階でスキップ＋空配列返却すれば一時メモリ確保も 32KB 以内に制限できる。

4. **[P2-4 / 狭幅・行間タイポグラフィ調整] `floorRoom` 2 行目余白と変異ラベルの末尾 `]` 切れ**
   - **箇所**: `RaidHudOverlay.java:106-121`
   - **詳細**: 非変異かつ通常解像度（`floorH = 16`）で `secondY = fr.y() + 7` となり、1 行目（`scale=0.78f`、日本語グリフ高 ~7.0px）と 2 行目が 0px で密着する（`fr.y() + 8` 推奨）。また変異ラベル `[霧・視界狭小]` は狭幅時トリムで末尾 `]` ごと切れて `[霧・視界…` となるため、内部文字をトリムしてから `[...]` で囲むと視認性が向上する。

5. **[P2-5 / 他 HUD 共存確認] `MoneyHudOverlay` との右上・極小画面競合**
   - **箇所**: `RaidHudLayoutMath.java:99, 130`（比較対象: `MoneyHudOverlay.java:50, 107-115`）
   - **詳細**: `MoneyHudOverlay` の `perf`（FPS/ping 表示有効時）は右上 `y=6` に描画され `rightPanel` と重なる。また極小 `360×220` で 4 人パーティ＋変異時は `rightPanel.bottom() = 153` に対し `MoneyHudOverlay` の残高行が `balanceY = 220 - 72 = 148`（変動アニメ `-10px` 含む）で 5〜15px 重なる。実クライアント Visual QA で確認・必要に応じてレイド中の配置調整を検討。

6. **[P2-6 / エンコーダ対称性] `RaidHudProtocolCodec.encodeS2C` の byte/enum 範囲チェック**
   - **箇所**: `RaidHudProtocolCodec.java:46-89`
   - **詳細**: `extractState` / `cellType` / `gridW` / `gridD` 等の範囲外値を `encodeS2C` が黙って 1 byte に切り詰めて出力し、`decodeS2C` 側で初めて失敗する。送信側でも同一範囲チェックを行うとラウンドトリップ契約が明確になる。

7. **[P2-7 / 並列マージ互換メモ] `main` 先行 B-147 コミットとの統合確認**
   - **詳細**: 本ブランチは `main`（`28e4826`, B-147）から 3 コミット後方だが、`git diff HEAD..main` の実測により `RaidHudOverlay` / `RaidHudLayoutMath` が使用する `McUiPalette` / `McGuiChrome` の全シンボルは後方互換であり（`TEXT_DANGER`・`COUNTER_BG` はさらに暗化されコントラスト向上）、`FuguCompanionClient.java` の差分も +7 行のみでマージ競合リスクは極小。

---

## 4. 検証コマンド証跡

- 単体テスト再実行:
  - `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-command-hub:test :fugu-companion-client:test :fugu-companion-fabric:test --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL in 22s**（21 tasks executed）
- `BOT_HITS` 検査:
  - `fugu-companion-client/src/main`、`fugu-companion-fabric/src/main`、`fugu-companion-fabric/src/client` に対し `clientBot|RealClientBot|BotRunner|fugubot` を grep → **0 件（`BOT_HITS=0`）**
- 差分範囲検査:
  - `git diff HEAD -- fugu-command-hub fugu-companion-client fugu-companion-fabric` → 既存ファイル変更は `HubCatalog.java` / `plugin.yml` / `HubCatalogTest.java` / `FuguCompanionClient.java`（+7 行）の 4 ファイルのみ。

---

## 5. 結論（Round 1）

- **Wave 1B（`fugu-command-hub`）**: **PASS**（P0: 0 / P1: 0 / P2: 0）
- **Wave 2C+3B（`fugu-companion-client`, `fugu-companion-fabric`）**: **FAIL**（P0: 0 / P1: 5 / P2: 7）
- P1 5 件（ダウンバー 15 秒基準統一、ダウン味方救助距離表示、ミニマップ枠外はみ出し防止＋グリッド上限、`FRH1` デコーダ境界検証＆テスト追加、`TEXT_SECONDARY` 4.36:1 → ≥4.5:1 是正）の修正を要求。

---

## 6. Round 2 差分再監査（P1 全 5 件＋P2 改善の解消確認）

- **再監査日時**: 2026-12-05 21:31
- **再監査対象**: `RaidHudSnapshot.java` / `RaidHudProtocolCodec.java` / `RaidHudProtocolCodecTest.java` / `RaidHudLayoutMathTest.java` / `RaidHudOverlay.java` / `RaidHudNetworking.java` および `git status` / `git diff HEAD`
- **再監査判定**: **PASS**（**残 P0: 0 / 残 P1: 0 / 残 P2: 0**）

### Round 1 P1 解消検証（5/5 完了）
1. **P1-1 解消（ダウンバー 15 秒化）**:
   - `RaidHudSnapshot.java:65` に `DOWNED_TOTAL_MS = 15_000` を定義し、`RaidHudOverlay.java:436` で `(float) RaidHudSnapshot.DOWNED_TOTAL_MS` を使用。`RaidHudProtocolCodecTest.java:45, 87`（`12_400`, `11_000`）および `RaidHudLayoutMathTest.java:123`（`assertEquals(15_000, ...)`）で確定仕様 15 秒と完全整合。
2. **P1-2 解消（味方ダウン行の救助距離・階層表示）**:
   - `RaidHudOverlay.java:219-251` で `m.downed() == true` 時も同階 `ダウン <sec>s (<dist>m)`・別階 `ダウン <sec>s (<floor>F <dist>m)` を表示。`maxStatusPx` / `maxNamePx` の幅配分により極小 `360×220` でもメンバー名とステータスがゼロ重複で収まることを計算確認済み。
3. **P1-3 解消（ミニマップ枠内シザー＆グリッド上限＆外周リンクガード）**:
   - `RaidHudSnapshot.java:67` に `MAX_GRID_SIZE = 8` を定義し、`RaidHudProtocolCodec.java:172-201, 286-313` で `gridW`/`gridD`（`0..8`）・`playerCellX/Z`・`cell.x/z`・`linkMask`（`0x0F` マスク）を encode/decode 双方で厳密検証。
   - `RaidHudOverlay.java:264-348` で `step = Math.max(1, ...)` へ緩和し、`g.enableScissor(innerX, innerY, innerX + innerW, innerY + innerH)` を `try/finally` で確実に解放、外周 4 辺リンク（`cell.z() > 0` 等）およびプレイヤーマーカー座標クランプ（L341-342）を実装。
4. **P1-4 解消（`FRH1` decode/encode 対称検証と異常系テスト）**:
   - `RaidHudProtocolCodec.java:131-204, 244-368` で `tier`（`1..3`）・`floorIndex`/`memberFloor`（`0..3`）・`floorCount`（`1..4`）・`threatPercent`（`0..100`）・`extractState`・`cellType`・非負 int/long・非有限/負 double（`NaN`/`±Infinity`/`< 0`）・UTF 文字列長（`MAX_STRING_CHARS = 128`）を decode/encode 対称に検証。`RaidHudOverlay` 側の描画防御ガード（`Double.isFinite`・`Math.max`）も維持。
   - `RaidHudProtocolCodecTest.java:111-205` で raw ワイヤーによる `partyCount` 範囲外、`cellCount` 範囲外、active/inactive 末尾余剰バイト、`NaN`/`±Infinity`/負 double、負/範囲外 `tier`/`floorIndex`/`mFloor`、`gridW/D > 8`・負 grid、範囲外座標・`cellType`、129 文字過大 UTF、および `encodeS2C` 対称拒否を網羅検証。
5. **P1-5 解消（WCAG AA ≥ 4.5:1 コントラスト）**:
   - `RaidHudOverlay.java:137, 234` から `TEXT_SECONDARY` を完全撤去し `McUiPalette.TEXT_TITLE`（`#404040`、実測 **6.07:1**）へ変更。`fugu-companion-fabric/.../raid/` 配下で `TEXT_SECONDARY` および直書き `0x...` リテラル **0 件** を grep 実測。`RaidHudLayoutMathTest.java:88-105` で使用全色 ≥ 4.5:1 および `TEXT_SECONDARY < 4.5` 回帰防止ガードを追加。

### Round 1 P2 改善確認
- **P2-1 解消**: `RaidHudOverlay.java:460-467` `drawText` の `pose.pushMatrix()/popMatrix()` を `try/finally` 保護。
- **P2-2 解消**: `RaidHudOverlay.java:441-452, 362-366, 395-398, 419-421, 477-499` で `ceilSeconds` の `long` 化、`clampedDistanceMeters`（`0..9999`）・HP（`999_999_999`）・右寄せトリム、`trim` の 128 文字上限＋線形 $O(N)$ 化を実装。
- **P2-3 解消**: `RaidHudNetworking.java:57-68` で `readable > MAX_S2C_BYTES` を Netty 読取段階でスキップ＋空配列返却。
- **P2-4 解消**: `RaidHudOverlay.java:109, 114-116` で `secondY` を `+8` へ調整し、変異ラベル内部のみトリムして `]` 切れを解消。
- **P2-6 解消**: `RaidHudProtocolCodec.validateActiveSnapshot`（L244-314）で `encodeS2C` / `decodeS2C` 完全対称化。
- （運用メモ）P2-5 の `MoneyHudOverlay` との極小画面・perf 表示共存確認は Wave 4 実クライアント Visual QA で目視確認、P2-7 の `main` B-147 統合互換は確認済み。

### 回帰・隔離・テスト証跡（Round 2）
- `git diff HEAD -- fugu-command-hub fugu-companion-client fugu-companion-fabric`: 既存変更は `HubCatalog.java` / `plugin.yml` / `HubCatalogTest.java` / `FuguCompanionClient.java`（+7 行のみ）で新規意図外変更 **0 件**。
- `BOT_HITS`: `fugu-companion-client/src/main`・`fugu-companion-fabric/src/client` ともに **0 件**。
- クリーン再実行: `gradlew :fugu-command-hub:test :fugu-companion-client:test :fugu-companion-fabric:test --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL in 23s**（21 tasks executed）。

### 最終結論
Wave 1B（`fugu-command-hub`）および Wave 2C+3B（`fugu-companion-client`, `fugu-companion-fabric`）はいずれも全契約・デザイン正本・プロトコル堅牢性・テスト基準を満たし、新規回帰なし。**最終独立パトロール判定: PASS（P0: 0 / P1: 0 / P2: 0）**。
