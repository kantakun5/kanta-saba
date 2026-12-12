# Companion コミット整理 フェーズ 3 独立パトロール監査レポート

- **監査日**: 2026-12-09
- **監査対象**: フェーズ 3「独立パトロール監査」（`jisaku (main)` / `B-215` / `B-188` / 保留対象 `B-210`・`B-185`）
- **監査ロール**: 独立パトロール担当（コード修正・git commit/merge 非実施、読み取り専用検証＋本レポート出力のみ）
- **厳守事項確認**: UAC 未使用 / 本番環境（`Desktop\26.2 - コピー`）・`pins.json`・秘密ファイル非接触 / 監査対象リポジトリ・ワークツリー改変なし
- **総合判定**: **PASS**
- **検出件数**: `P0 (BLOCKER): 0` / `P1 (MAJOR): 0` / `P2 (MINOR): 0` / `P3 (NIT): 1`

---

## 1. `jisaku` (`main`) の整合性監査 — **PASS**

### 1.1 ブランチ・作業ツリー・最新履歴
- **ブランチ**: `main`（`git rev-parse --abbrev-ref HEAD`）
- **作業ツリー**: `git status --porcelain=v1` の出力は空（監査開始時点で完全クリーン）
- **`git log -n 6 --oneline`**:
  ```text
  1f32eeae merge(B-213): Fugu Raid /menu インライン統合と専用 Companion UI を main へ統合
  f1abade7 docs(kantalab): B-202/B-211/B-212/B-214 完了記録と Companion 整理設計メモを追加
  aae41d85 chore(resourcepack): FuguGachaTickets.zip の最新ビルドを反映
  2a9bc5f8 feat(combat): 戦闘モーション 108 クリップおよび v2-motion-lib を同期更新
  5240a2e0 fix(B-213): RaidUiViewHelpers.findMaxPrefixLength のサロゲートペア境界ループを修正
  3696b659 feat(B-213): Fugu Raid の /menu インライン統合と専用 Companion UI を実装
  ```

### 1.2 `2a9bc5f8`（モーション 108 件）Studio↔Companion SHA-256 一致確認
- コミット対象ファイル数: **217 件**
  - Studio 側: `distribution/combat-studio/motions/*.json`（**108 件**）
  - Companion 側: `fugu-companion-client/src/main/resources/fugu-companion/motions/*.json`（**108 件**）
  - ライブラリ同期: `distribution/combat-studio/v2-motion-lib.mjs`（**1 件**）
- 全 108 クリップ SHA-256 実測照合結果:
  - `studio_count=108`, `comp_count=108`
  - **`matched=108, mismatched=0, missing_in_comp=0, extra_in_comp=0`**（100% 完全一致）

### 1.3 `1f32eeae`（B-213 統合）の差分整合性
- マージ親: `f1abade7` (`main`) + `5240a2e0` (`feat/b213-raid-menu-companion-ui`)
- 変更統計: `54 files changed, 11358 insertions(+), 25 deletions(-)`
- 主要エントリポイント差分確認 (`git diff 1f32eeae^1 1f32eeae`):
  - `FuguCompanionClient.java`: `+14 / -0`（`RaidUiNetworking.register()`、`RaidUiClientState.get().reset()`、`FuguRaidScreen` の切断・レベル切替時クローズのみ純粋追加）
  - `FuguClientBotMod.java`: `+7 / -0`（`"raid-menu-ui"` シナリオのみ純粋追加）
  - `distribution/scripts/real-client-test.ps1`: `+1 / -1`（タイムアウト 240s 対象へ `raid-menu-ui` 追加）
  - `fugu-raid/src/main/resources/plugin.yml`: `+1 / -1`（`/raid` の usage に `ui` 追加）
- 既存機能の意図しない削除・改変なし。

---

## 2. `B-215` (`fugu-wt/wt-b215-tab-overhaul-pay`) の WIP コミット監査 — **PASS（P3-1 注記あり）**

### 2.1 専用ブランチ隔離確認
- ブランチ: `feat/b215-tab-overhaul-pay`
- `HEAD`: `7afddcca` (`2026-12-09 20:45:37 +0900` / `wip(B-215): TAB総合刷新・/pay送金の中間チェックポイント（パトロールRound 2 PASS反映済み）`)
- `main` への非混入確認:
  - `git merge-base --is-ancestor 7afddcca main` → 終了コード **`1`**（`main` に未統合）
  - `git branch -a --contains 7afddcca` → `+ feat/b215-tab-overhaul-pay` のみ

### 2.2 コミット内容物（一時ファイル・秘密ファイル非混入）確認
- `7afddcca` 収録ファイル数: **210 件**（`A: 173`, `M: 37`, `D: 0`）
- 拡張子内訳: `.java` (188) / `.yml` (8) / `.md` (4) / `.zip` (3) / `.ps1` (3) / `.kts` (2) / `.sql` (2)
- 一時ファイル・秘密ファイル検査:
  - `build-test.log`（ワークツリー上に 10,048 B で存在）は未追跡かつ `.gitignore` 対象であり、`7afddcca` には **非収録**。
  - `pins.json`、`.env`、秘密鍵・トークン類、`.log`、`.tmp`、`.jar`、`.db`/`.sqlite`、本番パス参照ファイルは **0 件**。
- 作業ツリー状況（WIP 作業継続中のため備考として記録）:
  - `M` 3 件（`docs/audits/2026-12-09-B-215-patrol.md`, `TabOverlayController.java`, `TabOverhaulUiBotScenario.java`）、`??` 2 件（`docs/audits/2026-12-09-B-215-shots/`, `docs/audits/2026-12-09-B-215-verification.md`）。

### 2.3 検出事項（NIT / P3-1）
- **[P3-1 / NIT] `7afddcca` にリソースパック ZIP 3 件が含まれている点**:
  - `distribution/resourcepack/FuguGachaTickets.zip` / `FuguLounge3D.zip` / `FuguPotions3D.zip` のバイナリ差分が含まれている。
  - `main` 側でも `aae41d85` で `FuguGachaTickets.zip` が更新済みのため、将来 `B-215` を `main` へマージする際はバイナリ競合および先祖返りを防ぐ目的で `main` 側最新を基準に整理・再ビルドすること。

---

## 3. `B-188` (`fugu-wt/wt-b188-signshop-treasury-ui`) の競合解消監査（最重要） — **PASS**

### 3.1 ブランチ・マージ・作業ツリー状態
- ブランチ: `feat/b188-signshop-treasury-ui`
- `HEAD`: `5fa9fafc` (`2026-12-09 20:56:54 +0900` / `merge(B-188): 最新 main (B-213 統合後) を取り込み競合を解消`)
- マージ親: `9ca77ee7` (B-188) + `1f32eeae` (最新 `main` / B-213 統合後)
- 作業ツリー: `git status --porcelain=v1` は空（クリーン）

### 3.2 `FuguCompanionClient.java` の差分精査
- 対象: `git diff main...HEAD -- fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguCompanionClient.java`
- 行数変化: `main` 776 行 → `HEAD` 784 行（**`+8 / -0`、削除・改変 0 行**）
- 追加 8 行の内訳:
  - import 4 行: `SignShopClientState`, `TreasuryClientState`, `SignShopNetworking`, `TreasuryNetworking`
  - 登録 2 行: `SignShopNetworking.register()`, `TreasuryNetworking.register()`
  - 切断時リセット 2 行: `SignShopClientState.get().clear()`, `TreasuryClientState.get().clear()`
- `main` 側既存機能（B-200〜B-213）の残存確認:
  - `ForgeNetworking` / `EnchantForgeScreen` / `ForgeClientState`、`LoungeNetworking` / `LoungeClientState`、`RaidHudNetworking` / `RaidUiNetworking` / `FuguRaidScreen` / `RaidUiClientState`、`WorkbenchNetworking` / `WorkbenchOverlay` / `WorkbenchPanelState`、`PetPettingHudOverlay`、`HubClientMod`、`JukeboxClientMod`、`DiscordEmojiNetworking`、`CombatMotionNetworking` 等、**削除・改変 0 件**。

### 3.3 `FuguClientBotMod.java` の差分精査
- 対象: `git diff main...HEAD -- fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FuguClientBotMod.java`
- 行数変化: `main` 244 行 → `HEAD` 252 行（**`+8 / -0`、削除・改変 0 行**）
- 追加 8 行の内訳: `"b188-ui"` シナリオ登録ブロックのみ。
- `main` 側の既存 28 シナリオ（`b202-forge-ui`, `boss-models`, `discord-emoji`, `pet-ui`, `fishing-ui`, `pet-backpacks`, `jukebox-v2`, `koma-battle-ui`, `lounge-cards-ui`, `lounge-roulette-ui`, `jukebox-menu`, `jukebox-hud-customizer`, `jukebox-sub-import`, `jukebox-discover`, `casino-reborn`, `workbench-panel`, `alchemy-ui`, `auction-gacha-ui`, `jukebox-host`, `market-ui`, `raid-menu-ui`, `raid-reborn`, `shop-ui-v2`, `economy-shop`, `combat-p6`〜`p3`）が **全件無傷**。

### 3.4 `git diff main...HEAD --stat` 全体およびコンフリクトマーカー検査
- 変更統計: `44 files changed, 10887 insertions(+), 235 deletions(-)`
- 削除ファイル (`--diff-filter=D`): **0 件**
- 5 行超の削除があるファイルは B-188 本来の変更対象である `TreasuryService.java` (`247+ / 194-`) と `TreasuryCommand.java` (`106+ / 23-`) のみで、不自然な削除なし。
- コンフリクトマーカー (`<<<<<<<` / `=======` / `>>>>>>>`) 検査:
  - `git diff main...HEAD` 内: **0 件**
  - リポジトリ全追跡ファイル (`git grep -n -E '^(<<<<<<< |=======$|>>>>>>> )'`): **0 件**（終了コード `1`）

### 3.5 ビルド済み `FuguCompanion*.jar` の `clientBot` 非混入確認
- ビルド出力先: `%TEMP%\fugu-build\wt-b188-signshop-treasur-9c798f3e\`（全成果物 `mtime=2026-12-09 20:57:32〜20:57:46` であり、`5fa9fafc` マージ時刻 `20:56:54` 以降の最新ビルドを確認）
- ZIP エントリ全件スキャン結果（パターン: `clientBot|FuguClientBot|BotScenario|/bot/`）:

| 成果物 JAR | サイズ (B) | エントリ数 | 更新日時 | `BOT_HITS` |
|---|---:|---:|---|---:|
| `fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9.jar` | 3,923,064 | 487 | `2026-12-09 20:57:46` | **0** |
| `fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9-sources.jar` | 843,532 | 235 | `2026-12-09 20:57:46` | **0** |
| `fugu-companion-client\libs\FuguCompanionClient-0.1.0-S0.jar` | 1,525,229 | 553 | `2026-12-09 20:57:32` | **0** |
| `fugu-companion-fabric\processIncludeJars\FuguCompanionClient-0.1.0-S0.jar` | 1,534,322 | 554 | `2026-12-09 20:57:45` | **0** |

---

## 4. 保留対象・保護対象の無傷確認 — **PASS**

| 対象 | ブランチ | `HEAD`（日時） | `main` 差分 (`behind / ahead`) | 作業ツリー状態 | 判定 |
|---|---|---|---|---|---|
| `B-210` (`wt-b210-lounge-world-roulette`) | `feat/b210-lounge-world-roulette` | `322d9101` (`2026-12-07 12:57:12`) | `6 / 0` | `M` 3 件・`??` 7 件（既存の保留 WIP をそのまま保持） | **PASS** |
| `B-185` (`wt-b185-cooking`) | `feat/b185-gourmet-cooking` | `0acb30b8` (`2026-12-09 07:38:15`) | `6 / 4`（`main` 未混入） | `M` 3 件・`??` 1 件（既存の保留 WIP をそのまま保持） | **PASS** |

- 本番環境（`Desktop\26.2 - コピー`）・`pins.json`・秘密ファイルは一切未接触。

---

## 5. 結論・要対応事項

- **総合判定**: **PASS**（`P0=0 / P1=0 / P2=0 / P3=1`）
- **ブロッカー・要修正事項**: なし（即時対応不要）。
- **申し送り（P3-1）**: 今後 `B-215`（`feat/b215-tab-overhaul-pay`）を `main` へ統合するタイミングで、`7afddcca` に含まれる `distribution/resourcepack/*.zip` 3 件が `main` 側の最新リソースパック（`aae41d85` 等）を上書きしないよう確認・再ビルドすること。
