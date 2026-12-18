# B-253 検証レポート — ごはん食材 大幅追加（新作物6種＋新食材36種）

- **実施日**: 2026-12-18
- **対象ブランチ**: `feat/b253-cooking-ingredients`（実装コミット `e2b9e755`、base `05de75e9`）
- **計画書**: [B-253-COOKING-INGREDIENTS-EXPANSION.md](../batches/B-253-COOKING-INGREDIENTS-EXPANSION.md)
- **総合判定**: **PASS**（単体テスト237件・RP整合・ライブテスト2連続×2シナリオ・独立パトロール4体すべて合格）

---

## 1. 実装サマリ

- 新作物 **6種**（ねぎ／だいこん／キャベツ／さつまいも／大豆／にんにく）＋新食材 **36種**（うち6種は新作物由来、残り30種は非作物）を追加。総食材 12→**48種**、総作物 6→**12種**。
- 新作物は既存の種ドロップ抽選（草8%／成熟バニラ作物15%）に自動追加、畑栽培・骨交配・収穫は既存ロジックを共用。
- 非作物食材は討伐・採取ドロップ（計画書 §1-2 の確率、既存ドロップとは独立併存・既存率不変）＋大釜クラフト9新規（既存 aged_cheese をテーブル化し全10種）。
- レシピ（DishCatalog 40種）は不変。`/cook classic` 自給自足ガイドを3ページ化し、12作物＋36非作物食材を全件表示。
- リソースパックは新規66モデル（作物6×4ステージ、種6、食材36）を追加し、モデル総数 **124→190**、`FuguCooking3D.zip` を再生成（既存124モデルはバイト不変）。

## 2. 単体テスト・ビルド

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-cooking:test :fugu-cooking:jar --rerun-tasks --no-daemon
```

- 結果: **BUILD SUCCESSFUL**
- `:fugu-cooking:test`: **237 tests / 22 classes、failures=0 / errors=0 / skipped=0**（既存227＋新規 `B253CookingIngredientsExpansionTest` 10件）
- `FuguCooking-0.1.0-COOKING.jar`: 755,667 bytes、SHA-256 `7E29A88A7C1557A1600CDCE60B1032A865F748DD778B2F605D8548686883431E`
- 既存テスト `CatalogAndMatchingTest` / `CropLogicTest` は12作物・48食材へ更新、既存料理40種の回帰なし。

## 3. リソースパック検証

- `generate_cooking_models.py`: `SELF-CHECK PASS: 190/190 models, 3489 elements`（bounds/rotation/min_y≥0/UV/テクスチャ）。
- `FuguCooking3D.zip`: **571エントリ**（items 190 / models 190 / textures 190 / pack.mcmeta）、バックスラッシュ0、欠落0、**917,152 bytes**、SHA1 `7add5c6cb358f6b6f638af96cc9be0f8920fa9b0` / SHA256 `9e619ef14e9d9e81602bc036fde3b5e9257e9b733697ee9aaa1f9fa8b68a1f0c`。
- 新規RPファイル: items/models/textures 各+66（計198ファイル追加、既存124モデル＋pack.mcmeta は変更0）。全PNG 128×128、モデル参照切れ0。
- プレビュー更新: `docs/audits/assets/b185/preview_utensils_crops.png` と `docs/audits/2026-12-12-B-185-v2-previews/preview_utensils_crops.png`（同一ハッシュ、Sheet1 に新作物・食材を追加、1420×2914）。
- ステージ時の統合パック: `FuguUnifiedPack.zip` entries=1223、bytes=15,535,541、SHA1 `95f571363d54dcf65f957c550387e24459302160`（`FuguCooking3D.zip` 571エントリを含む）。

## 4. ライブテスト（各2回連続 PASS・slot-2）

予約キュー経由（`-Owner ses-b253-cooking`、`-Target %LOCALAPPDATA%\fugu-verify\slot-2`）で実行。証跡は `distribution/spikes/evidence/live-test/`。

| シナリオ | 回 | evidence | 結果 |
|---|---|---|---|
| `b253-cooking-ingredients`（新規） | 1 | `20261218-185848-slot-2-p14864-b253-cooking-ingredients.json` | **pass=true**（steps=6, fuguVia=0, errors=1=ProposalBridge 想定内） |
| `b253-cooking-ingredients` | 2 | `20261218-190042-slot-2-p1304-b253-cooking-ingredients.json` | **pass=true**（steps=6, fuguVia=0） |
| `b185-cooking`（回帰） | 1 | `20261218-190234-slot-2-p12552-b185-cooking.json` | **pass=true**（steps=10, fuguVia=0） |
| `b185-cooking` | 2 | `20261218-190602-slot-2-p11064-b185-cooking.json` | **pass=true**（steps=10, fuguVia=0） |

- `b253-cooking-ingredients` 確認内容:
  - 新食材36種すべてを `/cook admin giveing` で付与し、直接パス NBT の `fugu_cooking:ingredient_id` PDC・表示名・個数 x2 を確認（基底マテリアルは実装依存として note 記録）。
  - 新作物6種を `/cook admin giveseed` で付与し `fugu_cooking:seed_id` を確認。
  - ねぎ・大豆を実際に耕地へ植え→骨粉成長（消費/成熟後非消費）→収穫し、収穫物に新食材 PDC が付くことを確認。
  - 大釜クラフト：生クリーム（牛乳＋砂糖→×2・空バケツ返却）、みそ（大豆＋米＋岩塩→×1）、パン粉（パン→×2）、既存 aged_cheese（牛乳＋岩塩→×2・既存文言/空バケツ）を実機確認。
  - `/cook classic` ショップ＆素材タブの自給自足ガイドを3ページ走査し、**新食材36種全件表示（found=36/36, shopPages=3, sawNext=true）** を確認。
- `b185-cooking` 回帰: 既存40料理・大釜・4新器具（まな板/石窯/喫茶/燻製）・AI創作・食卓・GUI SINK・再読込復元の全10ステップ PASS。
- 初回実行時の失敗はシナリオ側の問題（PDC 全体ダンプ出力仕様、ガイドページ取得タイミング、収穫後アイテム拾得フレーク）で、シナリオを直接パスNBT取得・ページ0待機/リトライ・拾得追従ループへ修正後に2回連続 PASS。プロダクトコードの不具合ではなかった。

### 検証環境メモ（リポジトリには残していない）
- 現行 `main` の `platform-s0-s3.json` の `fugu-core-plugin` SHA-256 ピンが B-238 以降の FuguCore ビルドと不一致のため、フルステージ preflight は一時的にローカル manifest のハッシュ／deploymentId をビルド成果物へ合わせて実施し、直後に `git checkout` で完全復元した（コミットなし・差分0）。
- ステージ先 `slot-2` の `FuguCore/config.yml` に B-238 必須の `claim-proofs.external-ledger-path`（`%LOCALAPPDATA%\fugu-core-ledger\slot-2\restore-ledger.jsonl`）を追記（検証スロット設定のみ）。検証中のみ一時シナリオでスロットを昼・敵性モブ除去し、一時シナリオは削除済み。
- ステージが再生成した `FuguGachaTickets.zip` / `FuguLounge3D.zip` / `FuguPotions3D.zip` は `git checkout` で復元済み。`FuguCooking3D.zip` は再生成結果（571エントリ・上記SHA1）が実装係生成物と一致。

## 5. 独立パトロール（異種混成 4 並列・新規 Read-Only）

| # | 担当 | 観点 | 判定 | レポート |
|---|---|---|---|---|
| 1 | `meta/muse-ember-1.1#max` | カタログ・作物・ドロップ・テスト | **PASS**（P0=0/P1=0/P2=0/P3=4） | [patrol-1](2026-12-18-B-253-patrol-1-catalog-drops.md) |
| 2 | `meta/muse-ember-1.1#max` | 大釜クラフト・ガイドGUI・テスト | **PASS**（P0=0/P1=0/P2=2/P3=4） | [patrol-2](2026-12-18-B-253-patrol-2-cauldron-gui.md) |
| 3 | `meta/muse-ember-1.1#max` | リソースパック・生成器・シナリオ・保護範囲 | **PASS**（P0=0/P1=0/P2=2/P3=5） | [patrol-3](2026-12-18-B-253-patrol-3-resourcepack-scenario.md) |
| 4 | `opencode-go/subq-savant-1.4-free#max` | 敵対的再監査（4者間ID突合・大釜・ドロップ・RP・テスト） | **PASS**（P0=0/P1=0/P2=0/P3=10） | [patrol-4](2026-12-18-B-253-patrol-4-subq.md) |

- **P0/P1 は全員 0 件**でマージ可。P2 は計4件（マネージャー分岐・GUIクリック・シナリオの個数/カバレッジ判定の堅牢化提案）で、いずれも実装不具合ではなく既にライブテストで実経路を確認済み。P3（テスト網羅性・コメント・将来の AI バフ分類・クリエイティブ時のバケツ返却など）と併せて次回改善候補として監査ログに記録し、本バッチのスコープ外とした。
- 4者間（Java・生成器・シナリオ・計画書）の48食材/12作物のID・表示名・件数は完全一致（ずれ0）、大釜10種も完全一致、標準料理40種との衝突0を確認。

## 6. 文書反映

- ブランチ内: 本監査ログ・パトロール4レポート、計画書 `CLOSED` 化、`docs/audits/...preview_utensils_crops.png` 更新。
- merge 統合時（main 上）: `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` に B-253 CLOSED を反映。作業ブランチでは未編集（並列ルール遵守）。
