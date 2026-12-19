# B-250 独立パトロール監査レポート（担当3: `fugu-companion-client` & `fugu-companion-fabric`）

- **実施日**: 2026-12-14
- **担当**: 独立 Read-Only コードパトロール担当3（新規セッション・ソース編集なし）
- **対象計画書**: `docs/batches/B-250-FRIEND-FISH-TEXTURES.md`
- **確認範囲**: `fugu-companion-client/**`・`fugu-companion-fabric/**` の `git diff`（変更5ファイル＋新規2ファイル）および関連メソッド（`FishingProtocolCodec` / `FishingLayoutMath` / サーバー側 `FishSpecies.itemModelKey` との突合を含む）
- **判定**: **FAIL**（`P0=0 / P1=1 / P2=2`。計画書 §5-2 の合格基準 `P0=0 / P1=0` 未達）

変更ファイル（担当範囲）:

| ファイル | 変更 |
|---|---|
| `fugu-companion-client/.../fishing/FishingSnapshot.java` | `EMPTY.totalSpecies` 35→56 |
| `fugu-companion-client/.../fishing/FishingCustomModels.java` | 新規（カスタム30種セット＋モデルパス解決） |
| `fugu-companion-client/.../fishing/FishingCustomModelsTest.java` | 新規テスト |
| `fugu-companion-client/.../fishing/FishingClientStateTest.java` / `FishingProtocolCodecTest.java` | fixtures の 35→56 |
| `fugu-companion-fabric/.../fishing/FishingTerminalScreen.java` | 4描画箇所への `ITEM_MODEL` 付与・フィルタ件数・空時マイルストーン文言 |
| `fugu-companion-fabric/.../bot/FishingUiBotScenario.java` | 友達テクスチャ代表4種シード先行追加・dex≥56ゲート |

---

## P0（致命）— 0件

なし。

## P1（要修正）— 1件

### [P1-1] `FishingProtocolCodec` の欠落時デフォルト値に `35` が残存（56種正規化の取りこぼし）

- **箇所**: `fugu-companion-client/src/main/java/dev/fugu/companion/client/fishing/FishingProtocolCodec.java:298`
  `asInt(root.get("totalSpecies"), 35)`
- **事実**:
  - 本バッチで `FishingSnapshot.EMPTY`（`FishingSnapshot.java:91`）は 56 へ更新され、テスト fixtures も 56 化されたが、デコード側の欠落時フォールバックだけ 35 のまま。
  - この値は `FishingTerminalScreen.java:364-365`（図鑑 `発見 x/35`・進捗率）、`:600-601`（「全35種」タイトル）にそのまま表示される。
  - 同ファイル中の `35` はこの1箇所のみ（他は座標 `y+35`、マイルストーン35種、tick 上限、インベントリ 9..35 等で正当）。
- **影響範囲**: 正常系は新サーバーが常時 `totalSpecies` を送信するため（`FishingProtocolCodec.java:130`）実害は欠落フィールドのペイロード（旧wire・不正/部分ペイロード）に限られる。ただしチェック項目1が明示する「残存35なし」に反し、`EMPTY=56` との不整合として修正すべき。1行修正（`35`→`56`）＋欠落時デコードのテスト追加を推奨。
- なお **`FFI1` ワイヤー形式自体は完全非破壊**（下記合格項目1参照）。本件は形式ではなくデフォルト値の残存のみ。

## P2（軽微）— 2件

### [P2-1] マイルストーン6チップでラベル末尾が省略されやすい（名目サイズでも報酬額が読めなくなる可能性）

- **箇所**: `FishingTerminalScreen.java:771-815`（`renderMilestoneStrip`、特に `:774` の `chipW` と `:807` の `trim(label, w-6)`）
- **算定**:
  - 名目レイアウト（442×256・テスト済み `FishingLayoutMathTest` の 640×360/1280×720）ではストリップ幅280 → チップ44px×5＋45px、ラベル表示上限は 38px。
  - ラベルは「30種 ¥12k」形式（`formatMilestoneCompact` で k 化、`:1838-1844`）。漢字・¥ を含む8グリフで、最小見積りでも概ね40px超のため、名目サイズでも末尾省略（例:「¥1…」に見える）可能性が高い。最小検証ビューポート 340×210 ではチップ32px・上限26pxとなり「10種 ¥2k」級でも省略される。
  - `trim` によりチップ外への溢れは起きず、クリック／ツールチップは同一 `Rect` で正しい（`:818-820`）。報酬額の正本はツールチップ（`buildMilestoneTooltip` `:1548-1565`）に残るため表示品質の問題に留まる。
- **推奨**: 実機スクリーンショット（計画書 §5-3 の `02-fishing-dex.png`）で目視確認し、省略される場合はラベル短縮（「¥」省略や「30種 12k」等）を検討。

### [P2-2] 極小GUI幅では6チップがストリップから溢れる（従来式の踏襲・悪化）

- **箇所**: `FishingTerminalScreen.java:774,777`（`chipW = Math.max(24, …)`、最終チップも `Math.max(24, …)`）
- **算定**: 6チップ＋gap3 の最小占有は `24×6+15 = 159px`。ストリップ幅がこれ未満（GUI幅およそ285px未満相当）では最終チップとそのクリック／ツールチップ `Rect` がストリップ／ウェル右端を超える。テスト済み最小ビューポート 340×210 ではストリップ幅207・チップ32pxでちょうど収まるため**サポート範囲内では問題なし**。4チップ時代からの既存式だが、6チップ化で閾値が上がった点のみ記録する。

---

## 合格項目（チェック項目対応）

### 1. `FFI1` ワイヤー形式の非破壊性 — PASS（P1-1のデフォルト値残存を除く）

- `FishingProtocolCodec.java` 自体は diff なし。`MAGIC_S2C=0x46464931 (FFI1)`（`:29`）、`PROTOCOL_VERSION=1`（`:31`）、`HEADER_BYTES=5`（`:32`）、`MAX_S2C_BYTES=262_144`（`:34`）すべて不変。
- スナップショット JSON のフィールド名・順序・型は変更なし（エンコード `:116-179`／デコード `:274-314` 対称）。56種化は `dexEntries` リストの要素増と `totalSpecies` の値変更のみで、可変長リスト前提の現行フォーマットにそのまま載る。`milestones` も要素増のみ。旧クライアントでもリスト汎用描画のため互換が保たれる。

### 2. 魚アイコン描画の漏れなし・`ITEM_MODEL` 設定 — PASS

- 魚アイコン描画は4箇所すべて共通化済みで漏れなし（`FishingTerminalScreen.java` 内の `g.item` 全件を走査）:

| 箇所 | 行 | 条件 |
|---|---|---|
| 左ドック拡大プレビュー | `:481` | `sel.discovered()` |
| 図鑑グリッド | `:705` | `entry.discovered()`（未発見は「?」表示） |
| 売却（マーケット）グリッド | `:866` | インベントリ魚 |
| 記録タブ行 | `:1020` | `e.discovered() \|\| hasRecord` |

- 共通実装 `resolveFishStack(fishId, material)`（`:1916-1925`）は `DataComponents.ITEM_MODEL` に `fugu_fishing:fish_<id>` を設定。`FishingCustomModels.modelPathForFishId` は `null`→`""` 正規化（`FishingCustomModels.java:60-65`）により、null／空／空白／非カスタム26種では `null` を返し、モデル未設定＝バニラ素材へフォールバックする（素材解決は従来どおり `resolveItemStack` `:1931-1945`、未知素材は COD）。大文字・前後空白も許容される。
- カスタム30種セットは計画書 §2 の表（既存9種差し替え＋新規21種）と完全一致し、`FishingCustomModelsTest` が正確な30件集合・`fish_` 接頭辞・null系・大文字小文字・不変性を検証している。サーバー側 `FishSpecies.itemModelKey()`（`fugu_fishing:fish_<id>`）とも命名規約が一致。
- 魚でないアイコンは正しく除外されている: ショップ品 `:942`（`resolveShopStack`）、水槽タブのキットアイコン `:1212-1217`（ガラス／額縁）は魚テクスチャ対象外で正当。

### 3. 6段階マイルストーン描画 — PASS（P2-1/P2-2を除く）

- `renderMilestoneStrip`（`:756-823`）は `snapshot.milestones()` の件数汎用で、チップ描画・hover・クリック（受取可能な場合のみ `:818`）・ツールチップ（`:820`）が全て同一 `Rect` を共有し、`x += w + gap`（gap=3）で重なりなし。名目サイズでは 44/44/44/44/44/45px、340×210 でも 32px×6 がストリップ幅207に正確に収まる。
- ツールチップ `buildMilestoneTooltip`（`:1548-1565`）は件数・報酬・称号・残り必要数を汎用表示。空時文言も6段階へ更新済み（`:764`）。レア度フィルタ件数も 18+15+11+9+3=56 に更新済み（`:1749-1759` 近辺、`filterTooltipLabel`）。

### 4. `FishingUiBotScenario` の56種対応・友達テクスチャの写り込み・クリーンアップ — PASS

- ゲート更新: `dexEntriesObserved < 56`（`:418`）で56種未満を失敗として検出。
- シード順序（`:306-314`）: `funa → gold_kanta_fish → uo_wara → omaewo_kesu_houhou`（全てカスタム＋素材が `findCustomFishSlot` の走査対象 COD/PUFFERFISH/TROPICAL_FISH と一致）の後に従来の非カスタム伝説魚が続く。水槽投入3回（`:732-751`）＋魚拓1回（`:753-772`）はいずれも毎回 `findCustomFishSlot` で先頭の魚を再走査するため、admin catch の投入順どおりカスタム代表4種が先に消費され、水槽・魚拓の実写（`08-fishing-world-aquarium-gyotaku.png`）に友達テクスチャが映る設計になっている。
- 図鑑: 優先選択 `findPreferredDiscoveredDexIndex`（`:1149-1163`）は先頭20件内の `golden_fugu_king` を探すがカタログ順では後方（20件外）のため、結果として先頭ページの発見済み＝カスタムの `funa` が選択・hover対象となり、詳細プレビューとグリッドにカスタムテクスチャが出る。売却画面（`03-fishing-market.png`）も投入順先頭の `funa` が先頭に並ぶ。記録タブのアイコンはBot撮影対象外のためコード確認のみ（上記2参照）。
- クリーンアップ漏れなし: 新規シードはインベントリ魚のみで新規のワールドオブジェクトはない。設置ディスプレイの除去（`cleanupPlacedDisplays` `:954-968`、TANKSスナップショット＋現在スナップショットのID union→`fish display remove`→クリア）と画廊ステージ復旧（`cleanupFishingGalleryStage` `:948-952`）は通常終了（`tickCleanup` `:911-921`）・失敗時（`bestEffortCleanup` `:1379-1398`＋再取得リフレッシュ `:1362-1376`）の双方で従来どおり呼ばれ、本バッチの diff による退行なし。

### 5. 本番JARへの `clientBot` 混入・非許可変更 — PASS（静的確認）

- `fugu-companion-fabric/build.gradle.kts` と `fabric.mod.json` は diff なし。Loom の本番モジュールは `main`＋`client` のみ（`build.gradle.kts:23-27`）で、`clientBot` は別モジュール `fugu-client-bot`（`:28-30`）。`FishingUiBotScenario` は `src/clientBot/**` にのみ存在し、本バッチでも本番ソースセットへの混入はない。
- 担当範囲の変更は計画書 §4 実装係Cの指定ファイル（`FishingCustomModels` 新規、`FishingSnapshot.EMPTY`、`FishingTerminalScreen`、`FishingUiBotScenario`、関連テスト3件）のみで、非許可ファイルの変更なし。

---

## 検証実行（パトロール実施証跡）

- `:fugu-companion-client:test`（対象: `FishingLayoutMathTest` / `FishingProtocolCodecTest` / `FishingCustomModelsTest` / `FishingClientStateTest`）— **BUILD SUCCESSFUL**
- `:fugu-companion-fabric:compileClientBotJava` ＋ `:fugu-companion-fabric:compileClientJava` — **BUILD SUCCESSFUL**（UP-TO-DATE：現行入力でコンパイル済み状態）
- `git grep -w 35`（担当範囲の fishing 実装）— 残存は P1-1 の1箇所のみであることを確認。
- パトロールによるソース変更なし（開始時・終了時で担当範囲の `git status` 一致）。実機スクリーンショット検証は計画書 §5-3 の担当（本パトロール範囲外）。
