# B-255 検証レポート — 友達作さかなテクスチャ12枚統合・新魚11種と67種化・67種報酬100,000C

- **実施日**: 2026-12-18
- **対象ブランチ**: `feat/b255-fish-67-species`（実装 `04336195` ＋ パトロール修正 `0878e73c`、base `fb1f0cdf`）
- **計画書**: [B-255-FISH-67-SPECIES-AND-FRIEND-TEXTURES.md](../batches/B-255-FISH-67-SPECIES-AND-FRIEND-TEXTURES.md)
- **総合判定**: **PASS** — 単体テスト 1,444 件、リソースパック 42 種 126 ファイル、ライブテスト `b184-fishing` 2 回連続 PASS、独立パトロール 4 体＋再パトロールで `P0=0 / P1=0 / P2=0`

---

## 1. 実装サマリ

- 元 PNG 12 枚をリソースパックへ統合: `brakkubasu.png` は既存 `black_bass` の `customTexture` を false→true にして `fish_black_bass.png` を追加（他フィールド不変）、残り 11 枚を新魚種として追加。
- 新魚 11 種（全 67 種化: Common 20 / Uncommon 19 / Rare 14 / Epic 11 / Legendary 3）: `ika` 110C, `tanago` 65C, `kinsyake` 230C, `tako` 250C, `kame` 260C, `pinkkurage` 220C, `akaika` 780C, `tatunootoshigo` 640C, `ushigaeru` 700C, `manbo` 2,100C, `kurione` 1,900C。全項目ユーザー確定仕様どおり。
- マイルストーン: 既存 `10/20/30/35/45/56` 報酬（2k/5k/12k/30k/40k/60k）維持、`67` に `100,000C` を追加。称号「海神の釣り師」は 67 種達成で付与。旧 config（56 まで）でも既定値マージで 67 報酬が有効。
- `FishingChestGui`: 既存 6 チップ（10→38 … 56→43）を維持し、新 67 種チップを空きスロット 44 へ追加（`MILESTONE_SLOTS={38..44}`）。filter 36・slot37 filler・下部バー 45 以降と非競合。
- `fugu-fishing-core` 共有カタログを 67 種へ同期（新 11 種は OVERWORLD タグ）。料理 `FishBonusLogic` は共有カタログ経由で自動 67 種化（ロジック変更なし）。
- Companion: `FishingCustomModels` 30→42 ID、フォールバック `totalSpecies` 67、フィルタ件数 20/19/14/11/3、7 チップ対応・空状態文言・旧件数比較。`FishingUiBotScenario` の種数ゲートを 67 へ更新。
- Hub: 「67種の魚図鑑」文言更新。`plugin.yml` / `config.yml` の 67 種・67 報酬整合。
- ライブシナリオ `b184-fishing.mjs`: `species=67` 期待へ更新し、新ステップ `(b2)` で `manbo` の付与・`fugu_fishing:fish_id` PDC・`fugu_fishing:fish_manbo` item_model を確認。

## 2. 単体テスト・ビルド

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-fishing-core:test :fugu-fishing:test :fugu-cooking:test `
  :fugu-companion-client:test :fugu-companion-fabric:test :fugu-command-hub:test `
  --rerun-tasks --no-daemon
```

- 結果: **BUILD SUCCESSFUL**（1m14s、`--rerun-tasks`）
- テスト件数（failures=0 / errors=0 / skipped=0）:

| モジュール | テスト数 |
|---|---:|
| `fugu-fishing-core` | 4 |
| `fugu-fishing` | 63 |
| `fugu-cooking` | 237 |
| `fugu-companion-client` | 689 |
| `fugu-companion-fabric` | 379 |
| `fugu-command-hub` | 72 |
| **合計** | **1,444** |

- 修正 `0878e73c` で追加/更新したテスト: `FishingChestGuiTest`（正確なスロット配列・件数対応）、`FishCatalogTest.classpathConfigDexMilestonesMatchDefaultMilestones`（classpath `config.yml` と `defaultMilestones()` 一致）、`FishingTerminalContractTest`（旧フィルタ件数負例・7 チップフォールバック固定）。
- ビルド JAR（`%LOCALAPPDATA%\Temp\fugu-build\b255-fish-67-species-a21a21be`）:
  - `FuguFishing-0.1.0-FISHING.jar`: 320,654 bytes, SHA-256 `68db4bd83d5765bb03e38b15407fd715...`（修正後ビルド, 23:07:40）
  - `FuguCooking-0.1.0-COOKING.jar`: 755,957 bytes, SHA-256 `34489633c971edbded57c6bd5ce768b7...`（22:16:55）
  - `FuguCommandHub-0.1.0-HUB.jar`: 174,014 bytes, SHA-256 `1aacc940234a4dc1ebe586de3eb8f681...`（22:16:33）

## 3. リソースパック検証

- 元 PNG（`C:\Users\12100f\Downloads\fish_new\fish\`、読み取りのみ）12 枚はすべて 16×16、リソースパック側 `fish_<id>.png` と **12/12 SHA-256 完全一致**（`brakkubasu.png`→`fish_black_bass.png` 689B、新 11 種 302〜607B）。
- RP ファイル数: `textures/item/fish_*.png` 42、`models/item/fish_*.json` 42、`items/fish_*.json` 42 = **126 ファイル**（既存 30 種不変、追加 36 ファイルのみ）。全 JSON が既存テンプレート形式・BOM なし・参照整合。
- `build-unified-resourcepack.ps1` 実行結果: `FuguUnifiedPack.zip` entries=**1259**、fish=**126**、15,549,167 bytes、SHA-1 `010163cc0900a074074aafb58c72149302626cea`、SHA-256 `89ea2d492a8dbbd753aceeb6043f37708a65396413e53e306111ed7d2967290e`、buildId `unified-89ea2d492a8dbbd7`。ステージ相当の配置先 `slot-2/resourcepacks` と `slot-2/media-gateway/packs` へ同一 ZIP を配備（両者 SHA-256 一致）。

## 4. ライブテスト（`slot-2`、2 回連続 PASS）

- 実行者: `-Owner ses-b255-fish -Target %LOCALAPPDATA%\fugu-verify\slot-2`
- 修正後クリーン条件（`milestone_count=10` の DB 行を各回前に削除し、10 種クレームが実際に成立することを確認）で 2 回連続実行。

| シナリオ | 回 | evidence（`distribution/spikes/evidence/live-test/`） | 結果 |
|---|---|---|---|
| `b184-fishing` | 1 | `20261218-232145-slot-2-p13500-b184-fishing.json` | **pass=true** steps=6, fuguOrViaErrorCount=0, newErrorCount=3 |
| `b184-fishing` | 2 | `20261218-232600-slot-2-p24164-b184-fishing.json` | **pass=true** steps=6, fuguOrViaErrorCount=0, newErrorCount=78（外部ネットワーク到達不可の環境エラー、fugu/via 起因 0） |

- 両回とも全 6 ステップ PASS:
  - `(a)(g)` プラグイン起動・SQLite v1（`FuguFishing status: species=67`）
  - `(b)` 溶岩釣り模擬釣獲・世界記録・dex>=10・54スロット GUI・マイルストーン OK（10 種クレーム確認）
  - `(b2)` B-255 新魚 `manbo` 付与＋`fish_id` PDC（`"manbo"`）＋`fugu_fishing:fish_manbo` item_model
  - `(c)(d)` 魚市場売却・日次25k上限・`/fish sell all`・ショップ SINK -5400C
  - `(e)` 水槽・魚拓設置、床保護、撤去時孤立0・返却
  - `(f)(h)` トーナメント配当（1st 5k / 2nd 2.5k）・`/menu` アドベンチャー釣り導線
- 両回のサーバーログでモブによる bot 死亡 0 件（`mob_kills_in_run=0`）。テスト環境の敵性モブ対策として一時シナリオ `tmp-b255-prep.mjs` で `minecraft:difficulty peaceful`・昼・天候クリアを実施（`difficulty` は FuguCore 拡張コマンドのため名前空間付き `minecraft:difficulty` を使用）。テスト後に一時シナリオ削除、`slot-2` の world difficulty を `easy` へ復元、`FuguMobBridge/config.yml` はバックアップから復元、`server.properties` は `difficulty=easy` へ復元。
- ステージ運用メモ: `stage-prod-26.2.ps1` は B-221 の外部 infra state 未初期化のため `BACKUP_ROOT_REQUIRED` で停止した。検証スロットには `build-unified-resourcepack.ps1` で生成した統一パックと上記ビルド済み JAR を直接配備し、live-test のプロパティ復元ハッシュ一致（`properties sha256 ... match=True`、`ops sha256 ... match=True`、`FuguCore/config.yml match=True`）と Via JAR 自動削除を確認した。`slot-2` の `FuguCore/config.yml` には B-238 既定の `claim-proofs.external-ledger-path`（`C:/Users/12100f/AppData/Local/fugu-core-ledger/slot-2/restore-ledger.jsonl`）を既存のまま使用。当該検証の manifest 一時パッチは使用後 `git checkout` で復元しコミットなし。
- `b184-fishing` 失敗時の切り分け: 初回は夜間の自然敵性モブが bot を殺害してタイムアウトした（製品不具合ではなく検証スロット環境要因）。`minecraft:difficulty peaceful` と昼固定の一時 prep 後は 2 回連続でモブ死亡なし PASS。`FishingChestGui` の P1 修正前はクリーン DB で 10 種クレームが成立しないことをパトロールが検出し、修正後のクリーン DB 2 回で成立を確認済み。

## 5. 独立パトロール（異種混成 4 体＋再パトロール）

| # | 担当 | 観点 | 判定 | ログ |
|---|---|---|---|---|
| 1 | `meta/muse-ember-1.1#max` | 釣り本体・カタログ・マイルストーン・チェスト GUI | **PASS** P0=0/P1=0/P2=0/P3=4 | [patrol-1-fishing](2026-12-18-B-255-patrol-1-fishing.md) |
| 2 | `meta/muse-ember-1.1#max` | 共有カタログ・料理同期・jar 同梱 | **PASS** P0=0/P1=0/P2=0/P3=2 | [patrol-2-core-cooking](2026-12-18-B-255-patrol-2-core-cooking.md) |
| 3 | `meta/muse-ember-1.1#max` | RP 42 種・Companion・Hub・b184 シナリオ | **PASS** P0=0/P1=0/P2=0/P3=4 | [patrol-3-rp-companion-hub](2026-12-18-B-255-patrol-3-rp-companion-hub.md) |
| 4 | `opencode-go/subq-savant-1.4-free#max` | 敵対的統合監査（カタログ/料理/RP/Companion/シナリオ/計画書） | 初回 **FAIL** P0=0/P1=1/P2=1/P3=6 → 修正後再確認 | [patrol-4-subq](2026-12-18-B-255-patrol-4-subq.md) |

- パトロール 4 の P1（`FishingChestGui` のスロットずれで既存 10 種クレームがクリーン DB で成立しない）と P2（`FishingUiBotScenario` の 56 種ゲート残存）を `0878e73c` で修正。
- 修正後に Ember 再パトロールと SubQ 再パトロールを実施し、P1/P2 解消と新規 P0/P1/P2 なしを確認（詳細は patrol-4 ログおよび最終追記）。残る P3 はテスト堅牢化・ラベル境界・シナリオ補強の任意項目で、本バッチの機能・受入には影響しない。
- P0/P1 は全パトロール・再パトロールを通じ最終的に 0 件。

## 6. 残課題（次回以降）

- 未カスタムテクスチャ魚 25 種（67 種中カスタム 42 種）。
- 新食材を使った料理レシピ追加（B-255 では料理レシピ追加なし）、B-253 監査の P2/P3 テスト堅牢化・AI 創作バフの新食材マッピング。
- パトロール P3: RP models/items JSON のカタログ突合テスト、`FishingTerminalScreen` のレア度内訳静的値の同期テスト、空マイルストーン文言・67 チップ表示の実機目視（ユーザー担当）。

## 7. 統合

- 本監査ログ・パトロールログ・計画書 `CLOSED` 化はブランチへコミットし、`main` をブランチへマージ後に `main` 統合。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は `main` 統合時に `main` 上で更新（作業ブランチでは編集しない並列ルール遵守）。
