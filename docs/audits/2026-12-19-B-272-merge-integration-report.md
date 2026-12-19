# B-272 main 統合時の追加移行・整合修正レポート

- 作成: 2026-12-19（担当: main 統合時の追加移行・整合修正担当）
- 作業ツリー: `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b272-actionbar-arbiter`
- ブランチ / HEAD: `feat/b272-actionbar-arbiter` / `17052594`（`main` `17073a3f` 取り込みマージ。親: HEAD^1=`a621a924`、HEAD^2=`17073a3f`、merge-base=`b58228c0`）
- 根拠: [設計メモ §4.3](2026-12-19-B-272-actionbar-arbiter-design.md)（仲裁構成の直接送信は Core の Paper publisher のみ、互換境界以外は直接送信なし）／[台帳 §4.5](2026-12-19-B-272-pre-implementation-ledger.md)
- 結論: main 側新機能で追加されていた直接送信 **6 箇所をすべて既存移行先へ置換**。置換後の直接送信は正規 5 箇所のみ。対象 3 モジュールの単体テスト **589 件全 PASS（failures=0 / errors=0 / skipped=0）**。テストファイルの編集はなし（追従不要と判定、§3）。git commit はしていない（指示どおり作業ツリーに残置）。

---

## 1. 置換した 6 箇所

Component の構造・文言・色・呼び出し順序は変更していない（送信境界の置換のみ）。`git diff` は 3 ファイル・7 insertions / 7 deletions（crafting の import 追加を含む）。

| # | ファイル:行（置換後） | メソッド | owner / 配送先 | 置換前 → 置換後 |
|---|---|---|---|---|
| 1 | `fugu-cooking/src/main/java/dev/fugu/cooking/station/StationListener.java:599` | `sendBossDishLockedWarning` | `FuguCooking` / `ActionBarOutbox.show`（既存 import・同ファイル既存移行箇所と同じ形） | `player.sendActionBar(Component.text(` → `ActionBarOutbox.show("FuguCooking", player, Component.text(`（継続行の文言・`NamedTextColor.RED` 不変） |
| 2 | `fugu-cooking/src/main/java/dev/fugu/cooking/station/StationListener.java:629` | `sendRefinedResidueStartBlockedWarning` | `FuguCooking` / `ActionBarOutbox.show` | `player.sendActionBar(Component.text(` → `ActionBarOutbox.show("FuguCooking", player, Component.text(`（継続行不変） |
| 3 | `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:520` | 炉設置時（`placeFurnaceFootprintBarriers` 失敗時） | `FuguPotions` / `PotionsActionBarCompat.show`（既存 import） | `player.sendActionBar(Component.text(` → `PotionsActionBarCompat.show("FuguPotions", player, Component.text(` |
| 4 | `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:1328` | `completePot`（ボス錬金レベル不足で素材返却） | `FuguPotions` / `PotionsActionBarCompat.show` | `player.sendActionBar(Component.text(unlockLock + "（素材返却）", NamedTextColor.RED));` → `PotionsActionBarCompat.show("FuguPotions", player, Component.text(unlockLock + "（素材返却）", NamedTextColor.RED));` |
| 5 | `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:1449` | `tryInsertHeldItem`（精錬残滓の投入拒否） | `FuguPotions` / `PotionsActionBarCompat.show` | `player.sendActionBar(Component.text(` → `PotionsActionBarCompat.show("FuguPotions", player, Component.text(`（`BossPotionUnlock.unlockMessage(...)`・`NamedTextColor.RED` 不変） |
| 6 | `fugu-crafting/src/main/java/dev/fugu/crafting/BossToolCraftListener.java:271` | `notifyLocked` | `FuguCrafting` / `ActionBarOutbox.show`（新規 import `dev.fugu.api.actionbar.ActionBarOutbox;` を 3 行目に追加） | `player.sendActionBar(Component.text(BossToolCatalog.LOCKED_MESSAGE, NamedTextColor.YELLOW));` → `ActionBarOutbox.show("FuguCrafting", player, Component.text(BossToolCatalog.LOCKED_MESSAGE, NamedTextColor.YELLOW));`（既存 `try-catch (RuntimeException)` は維持） |

補足（#6）: `fugu-crafting` は `plugin.yml` の name が `FuguCrafting`、`softdepend: [FuguCore]`、ビルドは `compileOnly(project(":fugu-core-api"))` 済みで既存コードも `dev.fugu.api.skill.BossProcessingRewards` を import しているため、指示どおり他モジュールと同じ Core 配送先（`ActionBarOutbox`）とした。owner `FuguCrafting` は設計書 §4.3 の `<PluginOwner>` 命名に合わせた新規識別子（元の 13 モジュール台帳には含まれない）。

## 2. 両側変更 7 ファイルの確認（read-only 調査）

方法: `git diff HEAD^2 HEAD -- <file>`（HEAD^2 = `main` `17073a3f`）を `--unified=0` で分類し、アクションバー移行（`sendActionBar`→`show` 置換行・actionbar import 行）以外の追加/削除行がゼロかを確認した。main のツリーを基準にした差分がこれらの行だけであるため、main 側新機能コードは置換行以外すべてそのまま保持されている（逆方向の確認として、merge-base `b58228c0`→HEAD^2 の main 側差分で追加された `.sendActionBar(` 行は上記 6 箇所と正確に一致した）。

| ファイル | HEAD^2→HEAD の差分 | 判定 |
|---|---|---|
| `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FuguClientBotMod.java` | +8 / -0（全行が `"b272-actionbar"` シナリオ登録ブロック。`ActionBarArbiterBotScenario` の生成＋tick/disconnect 登録とその継続行） | B-272 シナリオ登録のみ。main 側コードの損失なし |
| `fugu-cooking/.../station/CauldronCookingManager.java` | +18 / -17（import 1 行 ＋ `sendActionBar`→`ActionBarOutbox.show` 17 件）。移行以外の変更行 0 | 移行のみ。損失なし |
| `fugu-cooking/.../station/KitchenStationManager.java` | +36 / -35（import 1 行 ＋ 置換 35 件）。移行以外の変更行 0 | 移行のみ。損失なし |
| `fugu-cooking/.../station/SkilletCookingManager.java` | +22 / -21（import 1 行 ＋ 置換 21 件）。移行以外の変更行 0 | 移行のみ。損失なし |
| `fugu-cooking/.../station/StationListener.java` | +9 / -8（import 1 行 ＋ 置換 8 件）。移行以外の変更行 0 | 移行のみ。損失なし（main 追加の 2 箇所は本タスクで置換＝上表 #1・#2） |
| `fugu-potions/.../alchemy/AlchemyCauldronListener.java` | +5 / -4（import 1 行 ＋ 置換 4 件）。移行以外の変更行 0 | 移行のみ。損失なし |
| `fugu-potions/.../alchemy/AlchemyCauldronManager.java` | +33 / -32（import 1 行 ＋ 置換 32 件）。移行以外の変更行 0 | 移行のみ。損失なし（main 追加の 3 箇所は本タスクで置換＝上表 #3〜#5） |

## 3. main 追加テストの追従有無

merge-base `b58228c0`→HEAD^2（main）で変更されたテストファイル 19 件を全件調査した（`fugu-cooking` 2、`fugu-crafting` 5、`fugu-potions` 2、`fugu-core-api` 2、`fugu-life` 3、`fugu-companion-fabric` 5）。

- `sendActionBar` / `ActionBarOutbox` を参照するもの: **`fugu-potions/src/test/java/dev/fugu/potions/alchemy/AlchemyRegionGuardTest.java:399` の 1 箇所のみ**（Player 記録プロキシの `case "sendActionBar":`。`ActionBarOutbox` 参照は全 19 ファイルでゼロ）。
- 追従不要と判定した理由:
  1. 同ファイルの記録先 `actionBars` リスト（274・362・401 行）は fixture に保持されるだけで、テスト本文から参照（`actionBars()` 等）されていない。期待値への影響はない。
  2. 置換先の `PotionsActionBarCompat.show` は、JUnit 環境（`Bukkit.getServer() == null` ＝ Core 非配置扱い）では従来どおり `player.sendActionBar(component)` を 1 回呼ぶため、プロキシへの記録挙動も不変。
  3. 同テストが直接呼ぶ `placeFurnaceFootprintBarriers` 自体は送信を行わず（送信は呼出側 520 行）、`BossPotionUnlockTest` の検証対象は `bossUnlockLockMessage` / `canInsertRefinedResidue` の純ロジックで送信を含まない。
- その他の関連テスト: `BossToolLevelGateTest.java:59` は `BossToolCatalog.LOCKED_MESSAGE` 定数の検証のみ（`notifyLocked` の呼出しはなく、コンポーネント文言も不変）。`fugu-cooking` 側に `sendBossDishLockedWarning` / `sendRefinedResidueStartBlockedWarning` を呼ぶテストはなく、`BossDishUnlockLevelTest` はカタログロジックのみ。
- 結論: **テストファイルの編集なし**（既存テストの期待値を弱めていない）。下記テスト実行でも全 PASS を確認した。

## 4. grep 結果（直接送信は正規 5 箇所のみ）

置換前は `*.java` 全体で `.sendActionBar(` が 11 件（置換対象 6 ＋ 正規 5）。置換後は非テストソースで次の 5 箇所のみ:

```text
$ git grep -n -E "\.sendActionBar\(" -- "*/src/main/java/*"
fugu-core-plugin/src/main/java/dev/fugu/paper/actionbar/PaperActionBarService.java:81:  player.sendActionBar(text);          （正規 publisher）
fugu-lounge/src/main/java/dev/fugu/lounge/actionbar/LoungeActionBarCompat.java:43:    player.sendActionBar(component);   （互換境界）
fugu-mob-bridge/src/main/java/dev/fugu/mob/actionbar/MobActionBarCompat.java:54:      player.sendActionBar(component);   （互換境界）
fugu-potions/src/main/java/dev/fugu/potions/actionbar/PotionsActionBarCompat.java:43: player.sendActionBar(component);   （互換境界）
fugu-raid/src/main/java/dev/fugu/raid/actionbar/RaidActionBarCompat.java:49:         player.sendActionBar(component);   （互換境界）
```

`src/clientBot/java`・`src/client/java` には直接送信なし（0 件）。設計書 §4.3 の不変条件「仲裁構成の直接送信は Core の Paper publisher のみ。互換境界以外は直接送信なし」を満たす。

## 5. テスト結果

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-cooking:test :fugu-potions:test :fugu-crafting:test --no-daemon
```

- 結果: **BUILD SUCCESSFUL**（24 秒、11 executed / 9 up-to-date）
- 件数（JUnit XML 集計）:

| モジュール | tests | failures | errors | skipped | suites |
|---|---:|---:|---:|---:|---:|
| `fugu-cooking` | 317 | 0 | 0 | 0 | 31 |
| `fugu-potions` | 103 | 0 | 0 | 0 | 13 |
| `fugu-crafting` | 169 | 0 | 0 | 0 | 31 |
| **合計** | **589** | **0** | **0** | **0** | 75 |

- 既知の注意: `AlchemyCauldronManager.java` の deprecation 警告 4 件（409・433・435・2158 行の `hasLocalizedName` / `hasCustomName`、いずれも既存コード）は本タスクの変更と無関係。

## 6. 変更ファイル一覧

- `fugu-cooking/src/main/java/dev/fugu/cooking/station/StationListener.java`（2 箇所置換）
- `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java`（3 箇所置換）
- `fugu-crafting/src/main/java/dev/fugu/crafting/BossToolCraftListener.java`（import 1 行追加＋1 箇所置換）
- `docs/audits/2026-12-19-B-272-merge-integration-report.md`（本レポート、新規）

上記以外のファイルは編集していない。git commit はしていない（統合コミットは指揮官側で実施）。

## 7. 残課題

1. **実機・ライブ検証は未実施**（本タスクの範囲は単体テスト＋grep＋差分調査のみ）。置換した 3 経路（ボス料理のレベル不足/開始blocked警告、ボス錬金の設置不可・素材返却・残滓投入拒否、王殺し道具の解禁通知）は、統合前に実画面で表示されることの確認を推奨する。B-272 の既存ライブ/実クライアント検証（台帳 §5・§5-4 実施済み PASS）は置換前のコードに対するもので、今回の 6 箇所はその対象外。
2. **`fugu-crafting` の Core 非配置時の挙動**（指示どおりの置換に対する情報提供）: `fugu-crafting` は `plugin.yml` 上 `softdepend: [FuguCore]` だが、指示により任意依存 4 モジュール型の Compat 境界ではなく `ActionBarOutbox` 直結とした。このため FuguCore が非配置・停止中・未登録の場合は解禁通知が送信されない（fail-closed、直送フォールバックなし）。統合前の direct send では Core 非配置でも通知されていた点が変わる。Core 非配置でも通知が必要なら Compat 境界の新設が別途必要（現行の 4 Compat とは別モジュールになる）。指揮官の確認を推奨する。
3. owner `FuguCrafting` は新規識別子のため、設計書 §4.3／台帳 §4.5 の owner 一覧（13 モジュール）への追記要否は指揮官判断（本タスクでは設計書・台帳を書き換えていない）。
