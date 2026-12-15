# B-250 独立コードパトロール 担当2（`fugu-fishing`）監査レポート

- **実施日**: 2026-12-14
- **担当**: 担当2 `fugu-fishing`（Read-Only・ソース編集なし）
- **範囲**: `docs/batches/B-250-FRIEND-FISH-TEXTURES.md` および `fugu-fishing/**` の `git diff HEAD`（11ファイル）
- **判定**: **PASS**（計画書 §5 合格基準 `P0=0 / P1=0` を満たす）

| 区分 | 件数 |
|---|---:|
| P0（ブロッカー） | 0 |
| P1（重大） | 0 |
| P2（軽微・運用注意） | 4 |

---

## 1. 新種21種・ユーザー確定4点 — 計画書 §2-2 と完全一致（PASS）

`FishCatalog.java` の新規21種を計画書 §2-2 の全列（ID・魚名・レア度・ベース素材・生息地・時間/天候・サイズ・密度・基本売価・深海・フレーバー）と1件ずつ突合し、全て一致を確認した。

- **ユーザー確定4点**:
  - `shouyu_sashi`「しょう油差し」Common / 40C（`FishCatalog.java:79`）
  - `uo_wara`「うお(笑)」Epic / 2100C（`:121`）
  - `kajiki`「カジキ」Rare / 780C・深海Yes（`:111`、`deepSea=true, customTexture=true` の2ブール順序も正しい）
  - `omaewo_kesu_houhou`「Q:お前を消す方法」Rare / 880C（`:113`）
- **新種21種の内訳**（計画書・コードコメント・テストで一致）: Common 6（`fish_bone`〜`demekin`）、Uncommon 5（`suzuki`〜`nishikigoi`）、Rare 4（`ecchi_gani`〜`omaewo_kesu_houhou`）、Epic 5（`hoojirozame`〜`kanta_fish`）、Legendary 1（`gold_kanta_fish`）。既存込み総数 Common 18 / Uncommon 15 / Rare 11 / Epic 9 / Legendary 3 = **56**（`TOTAL_SPECIES=56`）。
- **深海Yesは計画書どおり4種のみ正しく設定**: `nyuudou_kajika` / `kajiki` / `hoojirozame` / `mirabo_ankou`。それ以外は全て `deepSea=false`（`gold_kanta_fish` も `false, true(custom)` で正しい）。
- **複合ルール `gold_kanta_fish`**: `END_WATER + ANY/ANY` または `OCEAN,RIVER + NIGHT/RAIN` の2 `SpawnRule`（順序は計画書の列記順と逆だが集合・条件として同等）、180–380cm / 密度1.35 / 7777C / `PUFFERFISH` で一致（`:147-165`）。
- 密度・サイズ・売価・フレーバー文言も21種全件で計画書と一致（例: `fish_bone` 12–30 / 0.65 / 25C、8生息地、`demekin` NIGHT、`robofish` CAVE+冷たい海 1.35 / 820C）。

## 2. 既存35種の互換性 — 破壊なし（PASS）

- `git diff` の削除行を全件精査: 既存種の変更は **カスタムテクスチャ9種への `customTexture=true` 追加のみ**（`funa` / `aji` / `namazu` / `piranha` / `madai` / `unagi` / `kuromaguro` / `itou` / `chochin_anko`）。各行の ID・魚名・レア度・素材・生息地・時間/天候・サイズ・密度・売価・深海・フレーバーは旧行と同一。
- `starlight_whale` は `deepSea=true` の後に `customTexture=false` を挿入したのみで値不変。その他26種の定義行は diff 上無変更。
- 新 `sp(...)` オーバーロード群（`FishCatalog.java:189-311`）は旧シグネチャへ `customTexture=false` を委譲するため、引数の位置ずれ（深海ブールがカスタム側に化ける等）は起きない。`kasago`（深海true・非カスタム）のような単一ブール呼び出しも旧オーバーロードに正しく解決される。
- DB/PDC/ワイヤは全て `fish_id` 文字列キー（`StoredFish` の `fish_id`、`FishItems.KEY_FISH_ID`、図鑑・世界記録マップ）であり、種の位置インデックスに依存する永続化は無い。ID不変のため既存釣果・図鑑データと互換。

## 3. `item_model` 付与経路（PASS、P2-1あり）

- **釣果アイテム**: `FishItems.createFishItem`（`:173`）が `applyFishItemModel` を呼び、カスタム種（`itemModelKey != null`）のみ `fugu_fishing:fish_<id>` を付与。フレーバーPDC書き込みは不変。
- **水槽・魚拓**: `FishDisplayManager` の水槽（`:748`）・魚拓（`:814`）はいずれも `FishItems.createFishItem` 経由のため、そのままカスタムモデルが乗り、非カスタム26種は無付与で正しい。
- **旧チェストGUI 図鑑**: 発見時のみ付与（`FishingChestGui.java:285-291`）。未発見は `GRAY_DYE` +「???」のまま `found` ガードでモデルが付かない。非カスタム種は `applyFishItemModel` が no-op。
- **旧チェストGUI 売却**: 全スロットへ付与（`:344-348`）。後続の `tagAction` は `getItemMeta` のコピー越しにPDCを足す操作で、`item_model` コンポーネントは保持される。
- カスタム種は30種（既存9＋新種21）、非カスタムは26種で、計画書 §2-1/§2-2 と一致。`FishCatalogTest` が30種集合と全種の `itemModelKey`（非カスタムは `null`）を検証している。

## 4. マイルストーン6段階（PASS、P2-2あり）

- `FishingConfig.defaultMilestones()`（`:200-209`）: 10種2,000C / 20種5,000C / 30種12,000C / 35種30,000C / **45種40,000C** / **56種60,000C**。
- `config.yml:35-41` も同値6段階に更新され、コメントも「56 also unlocks title」に一致。
- 称号は `milestoneTitle()` が `count >= TOTAL_SPECIES(56)` のときのみ「海神の釣り師」を返す（`:318-320`）。35種では称号なしが正しく、GUI表示・受取処理（`FishingGameplayService:575`）の双方で56種時のみ付与される。
- **スロット衝突なし**: `MILESTONE_SLOTS={38,39,40,41,42,43}` と `MILESTONE_COUNTS={10,20,30,35,45,56}` がインデックス対応（`FishingChestGui.java:60-61`）。36=レア度フィルタ、37・44=フィラー、45=前ページ、49=ステータス、51=アクション、53=次ページと重ならない。図鑑本体は9..35で固定済み。

## 5. `timeAndWeatherHintJa()`（PASS、P2-4あり）

- 自己検証（`:208-237`）: 複数ルール時は各ルールを「生息地 時・天候」として構築し「 / 」で連結する汎用実装に置換され、旧ハードコード文字列は消えた。結果はテスト固定どおり `starlight_whale` =「エンド水辺 常時 / 海・冷たい海 夜・雨天」、`gold_kanta_fish` =「エンド水辺 常時 / 川・水辺・海 夜・雨天」。
- 単一ルール時は旧ロジックと同等（ANY/ANY→常時、天候ANY→時間のみ、時間ANY→天候のみ、複合→「夜・雨天」等）を `timeAndWeatherLabel` に切り出して保持。
- **NPEなし**: `FishSpecies` コンストラクタが空ルール列を例外で弾き、`SpawnRule` のコンパクトコンストラクタが各要素の非nullを保証するため、`spawnRules.get(0)`・各ラベルの参照にnull経路はない。文字化けもなし（日本語リテラルはUTF-8で正常に読め、テストの期待値と一致）。

---

## P2 指摘（マージ阻害なし）

### P2-1: チェストGUI「記録」タブだけカスタムモデル未付与
`FishingChestGui.fillRecords`（`:402`）は `sp.material()` のバニラアイコンのままで、図鑑・売却（付与済み）と表示が不揃い。計画書 §1 の対象は「図鑑・売却アイコン」と明記のため仕様違反ではないが、実機スクショ確認時に記録タブで友達テクスチャが出ない点は認識しておくこと。揃えるなら同タブへの `applyFishItemModel` 追加が最小修正。

### P2-2: 既存サーバーの `config.yml` へ新マイルストーンが自動反映されない（運用注意）
`FishingConfig.fromConfig`（`:157-174`）は `dex-milestones` 節がある場合、デフォルトではなくパース結果で置換する。リポジトリの `config.yml` は更新済みで整合するが、既存スロット/本番の `config.yml`（配備時に保持される）に旧4キーのまま残っていると、45/56種報酬が0扱いになり受取不可になる。配備時に `45: 40000` / `56: 60000` の手動追記を確認すること（コード側の欠陥ではない）。

### P2-3: テストのロック範囲に不足（手動突合では全件一致）
`FishCatalogTest` は新種21種についてレア度・素材・売価・サイズ範囲・カスタム有無（および深海4種＋`gold_kanta_fish`）を検証するが、生息地集合・時間/天候・密度・フレーバーの全件アサーションはない。また `applyFishItemModel` / `createFishItem` / チェストGUI図鑑・売却のモデル付与は単体テストがなく、コードレビューでの確認に依存する。本パトロールで全パラメータを手動突合し一致を確認済みのため減点はしないが、将来の回帰検知のため拡充推奨。

### P2-4: 複合ヒントの表記上の曖昧さ（軽微）
`gold_kanta_fish` のヒント「川・水辺・海 夜・雨天」は、`RIVER` のラベル自体が「川・水辺」を含むため3生息地に見える（既存の `habitatSummaryJa` でも同じ表記習慣）。機能影響はなくテストで固定済み。自然な表記に寄せるなら将来のラベル調整対象。

---

## 検証実行

- `:fugu-fishing:test --tests "dev.fugu.fishing.FishCatalogTest" --tests "dev.fugu.fishing.FishingConfigTest"` を実行し **BUILD SUCCESSFUL**（2026-12-14、パトロール実施時）。

## 結論

**PASS（P0=0 / P1=0 / P2=4）**。計画書 §2-2 の新種21種・確定4点・既存35種互換・モデル付与経路・マイルストーン6段階・複合ヒント処理は全て整合する。P2-2 の配備時 `config.yml` 追記確認のみ運用で担保すること。
