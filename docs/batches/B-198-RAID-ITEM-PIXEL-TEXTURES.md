# B-198: Fugu Raid アイテム専用 16×16 ピクセルテクスチャ（全 31 種）

作成: 2026-12-06  
完了: 2026-12-07  
状態: **CLOSED PASS（2026-12-07・`main` 統合 `cd3adc75`）**  
対象モジュール: `fugu-raid` / `distribution/resourcepack/fugu-gacha`（既存共有サーバーパック） / `docs`  
ブランチ / worktree: `feat/b198-raid-item-textures` / `C:\fugu-wt\wt-b198-raid-item-textures`  
レーン ID: `ses-b198-raid-item-textures`

---

## 1. ゴール / 非ゴール

### ゴール
- Fugu Raid の換金お宝（査定済み遺物 **25 種**・Tier 1〜5）・レイド内専用戦術アイテム（**5 種**）・レイド鍵（**1 種**）の**計 31 種**に、バニラ馴染みの **16×16 RGBA ピクセルアート専用テクスチャ** と Minecraft 26.2 `item_model`（`fugu_raid:*`）を実装する。
- 既存の自動配布サーバーリソースパック（`distribution/resourcepack/fugu-gacha/` → `FuguGachaTickets.zip`）へ統合し、追加ポート・追加インフラなしで全プレイヤーへ自動配布する。
- リソースパック未適用のバニラ環境では従来どおりのバニラアイテムアイコンへ安全にフォールバックする。
- 迷宮の行商人 GUI（`RaidPeddlerGui`）の該当オファーアイコン 3 種にも同一カスタムモデルを反映する。
- 検証・目視確認用の OP 限定コマンド `/raid test items`（全 31 種を一覧表示する読み取り専用 54 枠展示 GUI）および `/raid test items give`（未換金保護タグ付き手持ち確認用サンプル）を追加する。

### 非ゴール（このバッチでやらないこと）
- **スキル封印書（`RaidSealedTomeItems`）のテクスチャ化は見送り**（ユーザー指示により今回は対象外・完全無変更）。
- 遺物の価格・ドロップ率・戦術アイテム効果・闇市ザン換金ロジック・`FuguCombat` 連携仕様は一切変更しない。
- 稼働中レーン `ses-b197-boss-aaa-vfx-aoe` が編集中のファイル（`FuguRaidPlugin.java`, `RaidBossService.java`, `RaidConfig.java`, `RaidProtectionListener.java`, `config.yml`）には一切触れない。
- 本番サーバー（`26.2 - コピー`）・`pins.json` は触らない。`distribution/resourcepack/FuguGachaTickets.zip` はコミット対象から外す。

---

## 2. ロックした判断（契約・互換性・視覚ルール）

1. **アイテムモデル仕様（Minecraft / Paper 26.2・`pack_format` / `min_format` 88）**:
   - 名前空間: `fugu_raid`
   - 遺物 25 種: `fugu_raid:<artifact_id>`（`t1_brass_gyro` .. `t5_singularity_core`）
   - 戦術 5 種: `fugu_raid:tactical_medkit`, `fugu_raid:tactical_extract_flare`, `fugu_raid:tactical_smoke_bomb`, `fugu_raid:tactical_sonar_compass`, `fugu_raid:tactical_revive_syringe`
   - レイド鍵 1 種: `fugu_raid:raid_key`
   - アセット配置:
     - `distribution/resourcepack/fugu-gacha/assets/fugu_raid/items/<id>.json`
     - `distribution/resourcepack/fugu-gacha/assets/fugu_raid/models/item/<id>.json`（`parent: minecraft:item/generated`）
     - `distribution/resourcepack/fugu-gacha/assets/fugu_raid/textures/item/{artifact,tactical}/<name>.png` および `raid_key.png`（全 31 枚 16×16 RGBA）
2. **既存契約の 100% 後方互換**:
   - 全 31 種のベース `Material`、PDC キー（`fugu_raid:artifact_id` / `artifact_tier` / `artifact_display_tier` / `artifact_value_minor` / `tactical_kind` / `tactical_uses` / `raid_key_tier` / `raid_loot` / `raid_run_id`）、闇市ザン買取・`/raid` 一括換金・行商人交換・戦術アイテム発動ロジックを完全維持。
   - `RaidLootTag.clearToVanilla(stack)` 実行後も `itemModel` が消えないこと（既存の `hasItemModel()` 保護を単体テストで検証）。
3. **エンチャント光沢（glint）方針**:
   - Tier 1〜3 遺物・戦術 5 種・レイド鍵: 16×16 ドット絵の発色と輪郭をくっきり見せるため光沢オフ。
   - Tier 4（精鋭金庫）・Tier 5（深淵聖域）遺物: 希少度を際立たせるため光沢オン維持。
4. **展示コマンドの悪用防止（経済安全）**:
   - `/raid test items` は `fugu.raid.admin`（OP）限定・読み取り専用 GUI（クリック・ドラッグ全キャンセル）。
   - `/raid test items give` で付与するサンプル品は `RaidLootTag.markActiveRun(stack, "showcase")` を付与し、闇市ザン・`/raid` 換金ともに ¥0 拒否される安全設計。

---

## 3. ファイル変更計画（他レーンと完全非重複）

- **Java（`fugu-raid`）**:
  - 新規: `RaidItemModels.java`（全 31 種モデルキー単一正本＆安全適用ヘルパー）
  - 新規: `RaidItemShowcaseGui.java` / `RaidItemShowcaseHolder.java`（OP 限定 54 枠全 31 種展示 GUI）
  - 編集: `RaidArtifactItems.java`, `RaidTacticalItems.java`, `RaidGimmickService.java`, `RaidPeddlerGui.java`, `RaidCommand.java`, `RaidLobbyGuiListener.java`
  - テスト: `RaidLootTagVanillaTest.java`（モック `MetaState` へ `itemModel` 対応追加）、新規 `RaidItemModelsTest.java`（Java ↔ リソースパック 31 種 1対1 整合性・PNG 16×16 検査・スキル封印書非変更・展示品非換金性）
- **リソースパック＆生成スクリプト（`distribution/`）**:
  - 新規: `distribution/spikes/raid-textures/generate_raid_item_textures.py`（全 31 種 16×16 手描きドット絵配列＋連絡シート出力）
  - 新規: `distribution/resourcepack/fugu-gacha/assets/fugu_raid/{items,models/item,textures/item}/...`（計 93 ファイル）
  - 編集: `distribution/resourcepack/fugu-gacha/pack.mcmeta`, `distribution/resourcepack/fugu-gacha/README.md`

---

## 4. 検証・完了条件

1. 連絡シート（拡大プレビュー）を目視確認し、全 31 種の視認性・シルエット・ティア差別化を確認。
2. `:fugu-raid:test` 全テスト PASS（新設 `RaidItemModelsTest` 含む）。
3. `build-gacha-resourcepack.ps1` で `FuguGachaTickets.zip` を生成し、ZIP 内 `/` パス・全 93 アセット同梱・既存ガチャチケ/メールボックス無破壊を確認。
4. 独立パトロール（コード・セキュリティ・経済・パック整合性）PASS（P0/P1 = 0）。
5. 検証空きスロット（`slot-2` / `slot-3`）へステージ配備し、`live-test.ps1 -Scenario b173-raid-abyss-events` 2 回連続 PASS ＋ HTTP パック配信（200 OK）確認。
6. 実クライアント OpenGL（Minecraft 26.2 + `FuguGachaTickets.zip` 適用）で全 31 種展示 GUI・ホバーツールチップ・一人称手持ち表示を実撮影し、独立マルチモーダル Visual QA PASS（パープル黒欠損 0 件・文字化け 0 件・P0/P1 = 0）。
7. `fugu-coord.ps1` の `merge` リース経由で `main` へ安全統合し、`STATUS.md` / `NEXT-CONTEXT.md` / 本計画書を `CLOSED PASS` 化。
