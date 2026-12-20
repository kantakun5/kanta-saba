# B-312: 導線再編 Wave A 残務 — `/menu` 9 カテゴリ最終整理・重複圧縮・未導入プラグイン安全非表示

- **状態**: `CLOSED PASS`（2026-12-20・Stage 1 検証・独立パトロール 4 体合格・`main` 統合 `f35abfb1`・作業ブランチ `feat/b312-navigation-wave-a-finish`）
- **作成日**: 2026-12-20
- **ユーザー指示（2026-12-20）**: ベータ完成ロードマップ②「UI 被り・導線」のうち、先行レーンが `B-297` を実装中のため、未着手の **導線再編 Wave A（旧 `B-236`）残務** を実施する。旧 `B-236` 計画書（[B-236-NAVIGATION-WAVE-A-MENU-AND-KEYS.md](B-236-NAVIGATION-WAVE-A-MENU-AND-KEYS.md)）のユーザー確定メニュー表（9 カテゴリ・案 A）を現行 `main` の追加機能に整合させて完遂する。
- **起点 `main`**: `6f619ef9`（`B-310` 統合後・クリーン）
- **作業ブランチ / worktree**: `feat/b312-navigation-wave-a-finish` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\wt-b312-navigation-wave-a-finish`
- **担当モジュール**: `fugu-command-hub`, `docs`（新規計画・設計・検証記録・証跡のみ。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチ未編集）
- **並列レーン整合**: `B-297`（companion HUD、`fugu-companion-client/fabric`）および `B-304`（冒険者広場、計画段階で `fugu-command-hub` のコード未編集を確認）と作業ファイルは非重複。`B-304` が後続で行う `HubCatalog` への `adventure_hub` 追加は本バッチ統合後に additive に取り込む前提。
- **保護対象**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、実ベータ `C:\Users\12100f\Desktop\26.2 beta`、`distribution/client-installer/`（`pins.json` 含む）、`slot-1`、`secrets/`、`ai-worker/`、人 OP 名 5 名。`distribution/` 既存ファイル・他モジュールは未編集。

---

## 1. 背景（旧 B-236 からの差分と今回の残務）

旧 `B-236` は 2026-12-12 の計画書。その後 `B-242c`・`B-238`・`B-239`・`B-240`・`B-245c`・`B-287`・`B-234b-2` 等が統合され、以下は **すでに達成済み** と確認した:

- **キーバインド再配置**（`H`=/menu、`;`/`'` 職スキル、`,`/`.` Jukebox、`M` は Fugu Map 用、重複ゼロ単体テスト `KeybindNoConflictTest`）→ `B-242c` 等で完了済み。本バッチでは `fugu-companion-fabric` を触らない。旧計画の「M/B/N 完全未使用」は `B-242c` の地図 M 割当で上書き済み（現行契約 `KeybindNoConflictTest` を正とする）。
- **`/coinflip` エイリアス衝突解消** → `fugu-lounge/plugin.yml` の `cointoss` は `ct` / `toss` のみで衝突なし。本バッチでは `fugu-lounge` を触らない。
- **`cooking` / `fugu_tv` / `life` / `onboarding_guide` / `adventure_guide` / `fugu_party` / `fugu_map` 等の新規エントリ** → 各バッチで追加済み。これらは保持する。

**未着手の残務（本バッチ対象）**: `HubCatalog.java` は現在 89 エントリで、旧 B-236 のメニュー表に対する以下の差分が残っている:

| 対象 | 現状 | 変更後（旧 B-236 確定表準拠） |
|---|---|---|
| `jobs_browse` / `jobskill` | `combat` にある | `economy` へ移設（`kasegi` の後） |
| `runes` | `combat` に残存（`/passives` へ統合済みの旧重複） | 削除（コマンド `/runes` 自体は後方互換維持） |
| `combat_passives` | タイトル「パッシブ」 | 「統合ルーン・パッシブ」へ明確化（458 ノード 3 ツリー） |
| `combat_hub` | なし（`/combat` への入口カードなし） | `combat` に追加（`/combat`・`FuguCombat`） |
| `koma_loot` | なし（`/loot` への入口カードなし） | `combat` に追加（`/loot`・`FuguMobBridge`） |
| `raid` / `raid_start` / `raid_join` | `adventure` に 3 重複 | 削除（`/raid` 等コマンドは後方互換維持） |
| `enchant_forge` | なし（`/forge` 入口なし） | `gear` に追加（`/forge`・`FuguEnchantBridge`） |
| `alchemy` | なし（`/alchemy` 入口なし） | `gear` に追加（`/alchemy`・`FuguPotions`） |
| `block_studio` | なし（`/blockstudio` 入口なし） | `gear` に追加（`/blockstudio`・`FuguBlocks`、未導入環境ではプラグインガードで非表示） |
| `blackjack` / `coinflip` / `slot_play` | `casino` に 3 重複 | 削除（コマンドは後方互換維持） |
| `lounge` | なし（`/lounge` 入口なし） | `casino` に追加（`/lounge`・`FuguLounge`） |
| `HOME_RECOMMENDED` | `shop, loginreward, daily, bag, gacha, hunt, raid_start, jukebox_ui` | 先頭に `kasegi`、`raid_start` を `raid_ui` に置換し 8 枠維持: `kasegi, shop, loginreward, daily, bag, gacha, hunt, raid_ui`（`jukebox_ui` はホーム枠から外れ social に残る） |
| カテゴリ表示名・説明 | `economy`「経済・相場」、`gear`「持ち物・ペット・保険」、`casino`「ガチャ・カジノ／ガチャ」、`social`「音楽・ソーシャル」 | 旧表準拠: `economy`「経済・仕事・相場（経済）」、`gear`「装備・クラフト・ペット（装備）」、`casino`「ガチャ・カジノ・遊技（遊技）」、`social`「音楽・映像・ソーシャル（音楽）」、説明文も実収録に整合 |
| `pay`（`fugu_pay`） | `/pay` コマンドは現行 `main` に未登録（`B-215` 未合流） | エントリを追加しない（未導入コマンドを出さない Fail-Closed。`HubCatalogTest` の `fugu_pay` 不在を維持） |

- 結果エントリ数: **89 − 7（削除）+ 6（追加）= 88 件**（`economy` 11、`combat` 8、`adventure` 8、`gear` 10、`casino` 4、その他既存カウント維持）。
- 未導入プラグイン安全非表示: `HubGui.visible` は既にプラグイン有効性（`entry.plugin()` の `|` 区切り対応）とコマンド登録の Fail-Closed 判定を実装済み。新規 `block_studio` は `plugin="FuguBlocks"` のため、`FuguBlocks` 非導入の検証・β環境では自動非表示。`HubGui.java` / `HubChannelHandler.java` のロジック変更は不要と判断（テストで `matchesAnyPlugin` による非表示を固定）。

---

## 2. ゴール / 非ゴール

### ゴール
1. `HubCatalog.java` を上表の確定構成へ更新し、カテゴリ順（9+admin）・ID 一意性・収録件数（88）・`HOME_RECOMMENDED`（8 件）を確定する。
2. 追加 6 エントリのメタデータ（素材・タイトル・要約 ≤22 字・詳細 ≤56 字・キーワード・コマンド・プラグイン・権限・`keepOpen`・`defaultPinned=false`）を実装し、既存の文字数制約・権限設定・後方互換（削除コマンドは実行可能なまま）を維持する。
3. `HubCatalogTest` / `HubProtocolTest` / `HubWireCodecTest` を更新し、全単体テスト PASS・`HubCatalog` 件数/カテゴリ/一意性/可視性/固定ピン/keepOpen 集合を機械検証する。
4. 既存の 2-Bot ライブシナリオ `b135-menu-hub` を隔離検証スロットで 2 回連続 PASS（`fuguOrViaErrorCount=0`）・SHA-256 完全復元。
5. 独立 Read-Only パトロール 4 体（Ember×3＋SubQ Savant×1）全員 `P0=0 / P1=0`、検証記録作成、`CLOSED PASS` 化、`main` 統合・`STATUS.md`/`NEXT-CONTEXT.md` 更新。

### 非ゴール
- `fugu-companion-fabric` / `fugu-companion-client` のキーバインド・画面描画・HUD 変更（`B-297` 稼働レーンと非干渉。キー再配置は `B-242c` 完了済み）。
- `fugu-lounge`（`/coinflip` 衝突は既に解消済み）、`fugu-blocks`・各提供元プラグイン本体の変更。
- 新規コマンド・新規画面・新規言語キー・レイアウト変更。既存コマンドの削除・権限変更。
- `distribution/` 変更、Stage 2 ベータ統合パック作成、Stage 3 実ベータ反映、Stage 4 本番配備。
- 本番・実ベータ・`pins.json`・`slot-1`・`secrets/`・人 OP 名への接触。

---

## 3. ロックした判断

| 項目 | 決定 | 理由 |
|---|---|---|
| カテゴリ枠 | 現行 9 プレイヤーカテゴリ＋admin の順序を維持 | B-236 確定仕様・既存 `HubGui` タブスロット固定との互換 |
| 件数・配置 | 上表の削除 7・追加 6・移設 2（合計 88 件） | 旧 B-236 確定表を現行追加機能（`fugu_map`, `fugu_party`, `life`, `cooking`, `fugu_tv`, `onboarding_guide`, `adventure_guide`）と両立 |
| `HOME_RECOMMENDED` | 8 枠固定（`HubGui.HOME_SLOTS` が 8 枠）: `kasegi, shop, loginreward, daily, bag, gacha, hunt, raid_ui` | 旧 B-236「先頭に `kasegi`、`raid_start`→`raid_ui`」を満たし、`B-249` 指摘の確認なしソロ出撃導線 `raid_start` をホームから除去。`jukebox_ui` は social に残す |
| `pay` | 追加しない | 現行 main に `/pay` コマンドが存在せず、未導入コマンドの死にカードを出さない（Fail-Closed） |
| 削除エントリのコマンド | `/raid`, `/raid start`, `/raid join`, `/runes`, `/blackjack`, `/coinflip`, `/slot odds`, `/casino slot` 等はプラグイン側で一切削除しない | `/menu` カード整理のみ。既存シナリオ・コマンド後方互換 100% 維持（`HubGuiListener.effectiveCommand` は `minionsell status` のみ既存変換） |
| 新規エントリの `keepOpen` | すべて `false`（画面を開くコマンドの既存慣例に合わせる） | `keepOpen=true` はチャット内実行・インライン維持系（`fugu_claim` 等）専用。固定ピンは既存 7 件不変（`defaultPinned=false`） |
| プラグインガード | 既存 `HubGui.visible` のプラグイン有効性チェックをそのまま利用（`FuguBlocks` 不在環境では `block_studio` が自動非表示） | 新規コード経路を増やさず Fail-Closed 契約を維持 |

---

## 4. 手順 / レーン分割

### 実装（`ember-max` 1 レーン）
- `fugu-command-hub/src/main/java/dev/fugu/hub/HubCatalog.java`（エントリ移動・削除・追加・カテゴリ表示更新）
- `fugu-command-hub/src/main/resources/plugin.yml`（`softdepend` に `FuguLounge`・`FuguBlocks` を追加。`HubCatalogTest` の全エントリ plugin 収載要件とプラグインガードのため。コマンド・権限は不変）
- `fugu-command-hub/src/test/java/dev/fugu/hub/HubCatalogTest.java`（件数・カテゴリ・配置・削除/追加/移動/アクセシビリティ・プラグイン/コマンド可視性・`HOME_RECOMMENDED`・`keepOpen` 集合・softdepend 件数 32→34 の更新）
- `fugu-command-hub/src/test/java/dev/fugu/hub/HubProtocolTest.java`（`entries=88`）
- `fugu-command-hub/src/test/java/dev/fugu/hub/HubWireCodecTest.java`（`entries=88`）
- 変更対象は上記 5 ファイルのみ（`HubGui` / `HubChannelHandler` / 他モジュール / `distribution` は無変更）。

### 検証（Stage 1）
1. `:fugu-command-hub:test --rerun-tasks --no-daemon` 全 PASS（JUnit XML 集計・ログ保存）。
2. 予約キュー経由の隔離検証スロット（`slot-2`/`slot-3` 優先）で `stage-prod-26.2.ps1 -StageNext -StageS5 -StageS6F -StageS9 -StageS10` により新 `FuguCommandHub.jar` を配置し、`live-test.ps1 -Scenario b135-menu-hub` を **2 回連続 PASS**（`fuguOrViaErrorCount=0`、事前 SHA-256 バックアップ→終了時完全復元・リース解放）。
3. 独立 Read-Only パトロール 4 体（Ember×3＋SubQ Savant×1）: カタログ仕様整合、テスト網羅、保護境界、ビルド/XML/ライブ/復元証跡の横断監査。
4. 検証記録・証跡を `docs/audits/2026-12-20-B-312-verification.md`・`docs/audits/2026-12-20-B-312-evidence/` に保存、計画書 `CLOSED PASS` 化、`merge` リース＋`check-main-clean` 経由で `main` 統合 → `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 更新 → 片付け。

---

## 5. 完了条件

- [x] `HubCatalog` が 88 エントリ・上表の 9+admin 構成・`HOME_RECOMMENDED` 8 件へ更新され、`jobs_browse`/`jobskill` が `economy`、`combat_hub`/`koma_loot` が `combat`、`enchant_forge`/`alchemy`/`block_studio` が `gear`、`lounge` が `casino`、削除 7 件が不在
- [x] `:fugu-command-hub:test --rerun-tasks --no-daemon` 全 PASS（15 suites / 89 tests / 失敗0・エラー0）
- [x] 隔離検証スロット（`slot-3`、`lease-14f5d797b1ba`）で `b135-menu-hub` 2 回連続 PASS（各 7/7・`fuguOrViaErrorCount=0`）・SHA-256 完全復元（`verifyMismatch=0 / strayAfter=0`）・リース解放
- [x] 独立パトロール 4 体（Ember×3＋SubQ Savant×1）全員 `P0=0 / P1=0`
- [x] 検証記録・証跡保存、`CLOSED PASS` 化、`main` 統合・`STATUS.md`/`NEXT-CONTEXT.md` 更新、片付け完了
- [x] 本番・実ベータ・`pins.json`・`slot-1`・`secrets/`・人 OP 名・他レーンファイル・`distribution` 未接触

---

## 6. 関連文書
- 設計メモ: [2026-12-20-B-312-navigation-wave-a-finish-design.md](../audits/2026-12-20-B-312-navigation-wave-a-finish-design.md)
- 旧計画: [B-236-NAVIGATION-WAVE-A-MENU-AND-KEYS.md](B-236-NAVIGATION-WAVE-A-MENU-AND-KEYS.md) / [B-237-NAVIGATION-WAVE-B-BACK-BUTTON-AND-VANILLA-HOOKS.md](B-237-NAVIGATION-WAVE-B-BACK-BUTTON-AND-VANILLA-HOOKS.md)（B-237 は B-297 完了後に別バッチで実施）
- 環境3層・4段階フロー: [ENVIRONMENTS-AND-RELEASE-FLOW.md](../ops/ENVIRONMENTS-AND-RELEASE-FLOW.md)
