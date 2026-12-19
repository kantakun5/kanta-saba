# B-243a main 統合計画（CONFLICT 解消）

- 状態: CLOSED
- 作成日: 2026-12-19
- 対象ブランチ: `feat/b243-legacy-plugins`（先端 `4e6386d7`、8 commits ahead / 462 behind）
- 統合先: `main`（作成時点 `e2aa4ec8`）
- 目的: B-243a Gate 3 PASS 済み成果（FuguQoL 23 機能・SignShop/EnchantBridge/Raid/Jukebox の QoL 連携・検証ハーネス・証拠）と、分岐後に `main` へ入った他レーンの新機能・修正を双方欠落なく統合する。

## 背景と競合

`git merge main` で以下の 15 ファイルに競合が発生した。

- `settings.gradle.kts`
- `distribution/scripts/stage-prod-26.2.ps1`
- `fugu-combat/src/main/java/dev/fugu/combat/FuguCombatPlugin.java`
- `fugu-cooking/src/main/java/dev/fugu/cooking/FuguCookingPlugin.java`
- `fugu-cooking/src/main/java/dev/fugu/cooking/station/StationListener.java`
- `fugu-fishing/src/main/java/dev/fugu/fishing/FuguFishingPlugin.java`
- `fugu-gacha/src/main/java/dev/fugu/gacha/FuguGachaPlugin.java`
- `fugu-jukebox/src/main/java/dev/fugu/jukebox/FuguJukeboxPlugin.java`
- `fugu-lounge/src/main/java/dev/fugu/lounge/FuguLoungePlugin.java`
- `fugu-market/src/main/java/dev/fugu/market/FuguMarketPlugin.java`
- `fugu-potions/src/main/java/dev/fugu/potions/FuguPotionsPlugin.java`
- `fugu-potions/src/main/java/dev/fugu/potions/PotionSpecialEffects.java`
- `fugu-raid/src/main/java/dev/fugu/raid/RaidRecoveryStore.java`
- `fugu-raid/src/test/java/dev/fugu/raid/RaidRecoveryStoreTest.java`
- `fugu-rpg/src/main/java/dev/fugu/rpg/FuguRpgPlugin.java`

## 解決方針

1. `main` 側の最新構造・機能・テストを土台にしつつ、B-243a 側の追加（QoL クエリブリッジ登録、SPI 結線、各機能のローカル層、検証スクリプト等）を欠落なく統合する。
2. 自動マージ済みファイルも含め、`<<<<<<<` / `=======` / `>>>>>>>` の競合マーカーを残さない。
3. `settings.gradle.kts` は双方の include を全て保持する。
4. `stage-prod-26.2.ps1` は `main` 最新のステージ手順を維持し、B-243a の FuguQoL 配備差分を矛盾なく組み込む。
5. 曖昧な箇所は設計書 `docs/batches/B-243A-ENCHANT-AND-QOL-REBUILD.md`・両側のコミット履歴・既存テストで意図を確認して決める。`main` 側機能を削る独自判断はしない。
6. `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業枝では編集しない。本番サーバー・`pins.json`・本番 DB・Gateway・秘密情報・人間 OP 名には触れない。

## 検証計画

- 競合マーカー残存 0、`git diff --check` PASS。
- 変更・競合モジュールの単体テスト全実行（少なくとも `fugu-qol`, `fugu-sign-shop`, `fugu-enchant-bridge`, `fugu-raid`, `fugu-jukebox`, `fugu-combat`, `fugu-cooking`, `fugu-fishing`, `fugu-gacha`, `fugu-lounge`, `fugu-market`, `fugu-potions`, `fugu-rpg`）。
- 検証スクリプト／シナリオの構文確認（PowerShell パーサ、C# コンパイル、`node --check`）。
- 独立パトロール確認後、merge リースを取得して `main` へ統合し、統合記録を作成する。

## 実施結果

- 15 競合を解消し、双方の機能を保持:
  - `settings.gradle.kts`: main 新規 6 モジュール＋`fugu-qol` を全保持。
  - `stage-prod-26.2.ps1`: main 最新を土台に FuguQoL の build/jar/StageNext 削除リストを追加。
  - 各 `Fugu*Plugin` / `StationListener` / `PotionSpecialEffects`: QoL クエリブリッジ・SPI 登録と main 側新機能・ActionBarCompat 等を併記。
  - `RaidRecoveryStore` / `RaidRecoveryStoreTest` / `RaidB243aLocalLayerTest`: main の LoadReport 分類・復旧機能と B-243a の `loadedSuccessfully`/`loadGeneration`/0バイト隔離を統合（空白のみは main の `EMPTY_NORMAL` に統一）。
- 検証: 13 モジュール一括テスト **3,755 tests PASS（failures=0 / errors=0 / skipped=1）**、PowerShell パーサ・C# 3 ブロック・`.mjs` 52 ファイル構文 OK、競合マーカー 0。
- 独立パトロール: Ember 1.1 Max×3＋SubQ Savant 1.4 Max×1 の Read-Only 並列 4 体で **P0/P1/P2 なし**。
- 保護 docs（`docs/STATUS.md` / `docs/NEXT-CONTEXT.md`）は main と差分なし。main 側既存ファイルの意図しない削除なし。

