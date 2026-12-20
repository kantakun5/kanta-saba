# Batch B-316 技術設計メモ：冒険者広場（`fugu_hub`）ベータ統合パック組込・100プラグイン専用ワールド保護整合＆実ベータ反映

- **作成日**: 2026-12-21
- **対象バッチ**: [B-316-ADVENTURE-PLAZA-BETA-INTEGRATION.md](../batches/B-316-ADVENTURE-PLAZA-BETA-INTEGRATION.md)
- **基準 `main`**: `7a8ad6eb`（`B-304` `e7da0c52` ＋ `B-237` `dc99f461` 統合済み）

---

## §1. 課題分析（100プラグインβ環境と `B-304` Stage 1 検証環境の差分）

`B-304` Stage 1（検証 `slot-3`）では `FuguPlayerUx` の設定既定を `plaza.enabled: false`（Dot R1〜R3 契約）として統合した。これを 100 プラグイン構成のベータ統合パック（`stage-beta-26.2.ps1` ＋ `configure-beta-runtime.ps1`）および実ベータ `C:\Users\12100f\Desktop\26.2 beta` で有効化するにあたり、現行コードベースを精査した結果、以下の 4 点の横断整合が必要であることを特定した。

1. **`configure-beta-runtime.ps1` の `FuguPlayerUx` 未管理**:
   - 現行 `$pluginSpecs` は 9 プラグインのみで `FuguPlayerUx` を含まないため、`plaza.enabled: false`（JAR既定）のままでは `/hub` が `/menu` にフォールバックし `fugu_hub` が構築されない。
   - 解決: JAR 既定 `plaza.enabled: false` は維持したまま、`configure-beta-runtime.ps1` に `[object]$EnableAdventurePlaza = $true` と `FuguPlayerUx` シード＆更新・読戻し・`-CheckOnly` `adventurePlazaEnabled` 検査を追加する。
2. **`VoxyServerSide` の空虚 256 チャンク LOD 生成抑止**:
   - `vss-server-config.yaml` は `default_chunks: 256` / `"minecraft:overworld": 256` であり、`by_world` 除外は `fugu_raid` / `fugu_hunt_arena` / `fugu_lounge` の 3 種のみ。`fugu_hub`（`NORMAL` 環境＋`PlazaVoidGenerator`）が未登録だと、入場時に周囲 256 チャンク半径の空虚 LOD 生成と `fugu_hub/vss-lod` ストレージ消費が走る。
   - 解決: シード正本および既存βフォルダの `vss-server-config.yaml` `by_world` に `"fugu_hub": 0` を追加する。
3. **`ViewDistanceTweaks` ＆ `BetterStructures` の専用ワールド除外**:
   - `ViewDistanceTweaks/config.yml` に `fugu_hub` 除外（`exclude: true, chunk-weight: 0.0`）がないと、`fugu_hub` 内の常駐チャンク（`[-4..4]` 81チャンク）が Overworld 側のチャンク予算を圧迫し、広場内の描画距離も動的縮小される。
   - `BetterStructures/ValidWorlds.yml` は `New worlds spawn structures: false` で保護済みだが、他の専用3ワールドと同様に `fugu_hub: false` を明示列挙する。
4. **`B-243c-e2` / `B-243c-3` 外部プラグインの広場保護（最重要）**:
   - ベータ統合パックでは LuckPerms `default` グループに `bigdoors.user.*` / `bigdoors.user.createdoor.*` が付与され、また OP 5 名は `simplecarryon.bypass` 等を保持する。
   - `BigDoors` の扉生成・開閉は `BlockBreakEvent` を経由せず `B243ce2BigDoorsGuard`（`B243ce2FacilityProbe` / `B243c3ProtectionLookup`）で防御しており、`SimpleCarryOn` も `B243ce2SimpleCarryOnGuard` の権限マスクで保護している。
   - 現行 `B243c3ProtectionLookup.isArenaWorldName` は `fugu_raid` / `fugu_hunt_arena` のみのため、広場内の `CHEST`（練習キット支給台・郵便ポスト）・`FURNACE`・`SMOKER`・`BREWING_STAND`・石レンガ床・牧場個体（`ALLAY`/`AXOLOTL`/`TROPICAL_FISH`）・プレイヤーに対する `BigDoors` / `SimpleCarryOn` / `ChestSorter`（コンテナブロック整頓） / `SignManager` / `VillagerInABukkit` / `Bookshelf` を所有確認済み広場でも遮断する必要がある。
   - ただし Dot R1〜R3 契約に従い、`worldName.equals("fugu_hub")` の名前決め打ちではなく、**`PlazaAvailabilitySpi#isOwnedPlazaWorld(UUID)` が `true`（`PlazaOwnershipStore` で所有確認済みの `activeWorldUid`）のときのみ** `PROTECTED_ARENA_WORLD` として遮断する。

---

## §2. Lane A1 & A2 設計契約（Java 所有証明連動 `FuguQoL` 保護）

### §2.1 Lane A1（`fugu-core-api` / `fugu-player-ux`）

1. `fugu-core-api/src/main/java/dev/fugu/api/plaza/PlazaAvailabilitySpi.java`:
   - 後方互換 `default` メソッドを追加する:
     ```java
     /**
      * 指定ワールド UID が所有確認済み（PlazaOwnershipStore 検証通過済み）の冒険者広場ワールドかどうか。
      * 既定OFF・未登録・未所有同名ワールド・null の場合は常に {@code false} を返す。
      */
     default boolean isOwnedPlazaWorld(UUID worldUid) {
         return false;
     }
     ```
2. `fugu-player-ux/src/main/java/dev/fugu/playerux/plaza/PlazaWorldService.java`:
   - `@Override public boolean isOwnedPlazaWorld(UUID worldUid)` を既存の `isOwnedPlazaUid(worldUid)` へ委譲して実装し、既存の `public boolean isOwnedPlazaWorld(World world)` は `world != null && isOwnedPlazaUid(world.getUID()) && config.worldName().equals(world.getName())`（UID＋設定名一致）を維持する。
   - **`onRuntimeUnavailable(String reason)` の SPI 登録維持（計画監査 P2-1 反映）**: 実行中に `PlazaStore` が不健全化した際、`ServicesManager` から `PlazaAvailabilitySpi` を `unregister` しない（登録解除はプラグイン停止時の `shutdown()` のみ）。全利用者（`HubGui` / `EarningGuideGui` / `GuideChestGui`）は `spi.isPlazaAvailable()` / `spi.isPlazaAvailableFor(UUID)`（内部で `plazaStore.isHealthy()` を検証）を参照するため即座に UI・入場導線は `false` へ縮退し、かつ `ServicesManager` 上の `isOwnedPlazaWorld(activeWorldUid)` が `true` を返し続けることで退避完了前後の `FuguQoL` 外部プラグイン改変保護が失われない。
   - 純粋 JUnit 5 単体テスト容易性（計画監査 P3-8 反映）: `onRuntimeUnavailable` / `notifyAvailabilityChanged` / `shutdown` に `plugin != null`・`Bukkit.getServer() != null` ガードを入れ、パッケージプライベート試験シーム `void attachVerifiedWorldForTest(World world, UUID worldUid, boolean serviceRegistered)` と `boolean isServiceRegisteredForTest()` を追加する。
3. `fugu-player-ux/src/test/java/dev/fugu/playerux/plaza/PlazaWorldServiceOwnershipTest.java`:
   - モックライブラリ非依存（`java.lang.reflect.Proxy` による `World` 生成＋試験シーム）で検証する。
   - `plaza.enabled=false` 時、`null` UID 時、別 UID 時、所有不一致停止（`HALTED_UNOWNED_OR_CORRUPT`）時は `isOwnedPlazaWorld(UUID) == false`。
   - 所有確認成立後の `activeWorldUid` に対して `isOwnedPlazaWorld(UUID) == true`、かつその後に `PlazaStore` が `.halted` 化して `onRuntimeUnavailable(...)` が呼ばれても `isServiceRegisteredForTest() == true`・`isPlazaAvailable() == false`・`isOwnedPlazaWorld(activeWorldUid) == true`（SPI経由の建築保護維持）となり、`shutdown()` 後に両方 `false` へ戻ることを検証する。

### §2.2 Lane A2（`fugu-qol` — Profile S 隔離維持）

1. `fugu-qol/src/main/java/dev/fugu/qol/feature/b243c3/B243c3SpiBridgeHelper.java`:
   - `dev.fugu.api.plaza.PlazaAvailabilitySpi` を import し（本クラスは唯一の API ブリッジであり、呼び出し元が `try/catch (LinkageError | RuntimeException)` で包む Profile S 隔離境界内）、以下を追加:
     ```java
     static boolean liveIsOwnedPlazaWorld(UUID worldId) {
         if (worldId == null) {
             return false;
         }
         for (RegisteredServiceProvider<?> reg : liveRegistrations(PlazaAvailabilitySpi.class)) {
             if (reg != null && reg.getProvider() instanceof PlazaAvailabilitySpi spi) {
                 try {
                     if (spi.isOwnedPlazaWorld(worldId)) {
                         return true;
                     }
                 } catch (Throwable ignored) {
                     // 個別プロバイダ異常時は他プロバイダ確認を継続
                 }
             }
         }
         return false;
     }
     ```
2. `fugu-qol/src/main/java/dev/fugu/qol/feature/b243c3/B243c3ProtectionLookup.java`:
   - `SpiBackend` に `default boolean isOwnedPlazaWorld(UUID worldId) { return false; }` を追加し、`liveBackend()` で `B243c3SpiBridgeHelper.liveIsOwnedPlazaWorld(worldId)` を呼ぶ。
   - ヘルパ `private boolean isOwnedPlazaWorldSafe(UUID worldId)`（`worldId != null` のとき `try { return backend.isOwnedPlazaWorld(worldId); } catch (LinkageError | RuntimeException ex) { return false; }`）を追加。
   - `public boolean isProtectedDedicatedWorld(String worldName, UUID worldId)`（`isArenaWorldName(worldName) || isOwnedPlazaWorldSafe(worldId)`）および `public boolean isProtectedDedicatedWorld(World world)`（`world == null` なら `false`、`safeName` と `safeUid` を取得して `isProtectedDedicatedWorld(name, uid)`）を追加。
   - `classifyBlock(String worldName, UUID worldId, int x, int y, int z, Block block, Player actor)` 冒頭の `if (isArenaWorldName(worldName))` を `if (isProtectedDedicatedWorld(worldName, worldId))` へ拡張し、`Verdict.PROTECTED_ARENA_WORLD` を返す。
3. `fugu-qol/src/main/java/dev/fugu/qol/feature/b243ce2/B243ce2FacilityProbe.java`:
   - `Classifier` に `default boolean isProtectedDedicatedWorld(World world) { return world != null && B243c3ProtectionLookup.isArenaWorldName(safeWorldName(world)); }` を追加し、`liveClassifier` で `effective.isProtectedDedicatedWorld(world)` へ委譲する。
   - `public boolean isArenaWorld(World world)` を追加（`if (world == null) { return false; } return isArenaWorldName(safeWorldName(world)) || safeClassifierDedicatedWorld(world);`、ここで `safeClassifierDedicatedWorld` は例外時 Fail-Closed `true`）。なお `QolConfig.DEFAULT_EXCLUDED_WORLDS`（ベッド復帰・ConcreteMixer・燃料チャンクローダー等の一般 QoL）は `PlazaProtectionListener` が広場内のブロック設置・破壊・ベッド操作を全面遮断済みのため発火余地がなく、本バッチのスコープ外とする（計画監査 P3-5・P3-7 反映）。
   - `isArenaWorld(Location)`（160行）と `isCarryBlockedEntity`（699行）を `isArenaWorld(world)` 呼び出しに統一する。
4. `B-243c-e2` ガード3クラスの `World` 保有箇所を `probe.isArenaWorld(world)` 併用へ更新（`MSG_ARENA_DOOR` 等の既存定数文字列は既存テスト互換のため変更しない）:
   - `B243ce2BigDoorsGuard.java`: 244行 `if (worldName == null || B243ce2FacilityProbe.isArenaWorldName(worldName) || (world != null && probe.isArenaWorld(world)))`、266行直後（`minObj`/`maxObj` から `world` 解決後）にも `if (probe.isArenaWorld(world)) { return true; }`、478行 `if ((world != null && probe.isArenaWorld(world)) || (worldName != null && B243ce2FacilityProbe.isArenaWorldName(worldName)))`。
   - `B243ce2SimpleCarryOnGuard.java`: 196行 `if (targetWorld != null && probe.isArenaWorld(targetWorld))`。
   - `B243ce2ChestSorterGuard.java`: 419行 `if (probe.isArenaWorld(world) || B243ce2FacilityProbe.isArenaWorldName(worldName))`。
5. 単体テスト（`B243c3ProtectionLookupTest.java` 更新 ＋ 新規 `B243ce2OwnedPlazaProtectionTest.java`）:
   - 未所有 `fugu_hub`（`isOwnedPlazaWorld == false`）では `isProtectedDedicatedWorld == false` かつ `classifyBlock == Verdict.UNOWNED`（誤遮断なし）。
   - 所有確認済み `fugu_hub` UID（`isOwnedPlazaWorld == true`）では `classifyBlock == Verdict.PROTECTED_ARENA_WORLD` となり、`BigDoors`（`/bd` コマンド・扉トグル）、`SimpleCarryOn`（チェスト・かまど・牧場アレイ/ウーパー・プレイヤー肩車・OP `simplecarryon.bypass` マスク）、`ChestSorter`（コンテナ整頓・`/sc` 座標整頓遮断、自己インベントリ非阻害）、`SignManager` がすべて遮断されることを検証する。

---

## §3. Lane B 設計契約（100プラグイン専用ワールド除外シード＆テスト）

すべて UTF-8 BOMなし・LF（PowerShell スクリプトは純粋 7-bit ASCII）を維持する。

1. `distribution/configs/b243c/ViewDistanceTweaks/config.yml`:
   - `fugu_lounge:` ブロック直後（935行直後）に以下を追加:
     ```yaml
       fugu_hub:
         simulation-distance:
           exclude: true
           min-simulation-distance: 6
           max-simulation-distance: 10
         view-distance:
           exclude: true
           min-view-distance: 8
           max-view-distance: 16
         chunk-weight: 0.0
         priority-world: false
     ```
   - `distribution/configs/b243c-1/README.md` の専用ワールド列挙に `fugu_hub`（4種）を追記する。
2. `distribution/configs/b243c-extra/B-243d-2/VoxyServerSide/vss-server-config.yaml`:
   - `by_world:` の `"fugu_lounge": 0` 直後に `      "fugu_hub": 0` を追加する。
   - `distribution/configs/b243c-extra/B-243d-2/README.md` の除外ワールド説明に `fugu_hub` を追記する。
   - `distribution/scripts/test-b243d2-voxy-and-beta.ps1`（純粋 7-bit ASCII 厳守）: Java プローブ出力に `System.out.println("world.fugu_hub=" + lookup(distance.byWorld(), "fugu_hub"));` と `$gateChecks` の `@{ Key = "world.fugu_hub"; Kind = "int"; Expected = 0; Label = "gate byWorld fugu_hub=0" }` を追加する。
3. `distribution/configs/b243c-extra/B-243c-e3/BetterStructures/ValidWorlds.yml`:
   - `  fugu_lounge: false` 直後に `  fugu_hub: false` を追加する（ファイル総数17件は不変）。
   - `distribution/configs/b243c-extra/B-243c-e3/README.md` の G0-2 説明に `fugu_hub` を追記する。
   - `distribution/scripts/test-b243c-e3-configs.ps1`（純粋 7-bit ASCII 厳守）: `g0-2-valid-7` 直後に `Assert-Check ((Get-KeyValue $bsValidText 'fugu_hub') -eq 'false') 'g0-2-valid-8' 'fugu_hub must be false'` を追加する。

---

## §4. Lane C & D 設計契約（`configure-beta-runtime.ps1` ＆ `test-configure-beta-runtime.ps1`）

両ファイルとも純粋 7-bit ASCII（`0x09`, `0x0A`, `0x0D`, `0x20..0x7E` のみ、UTF-8 BOMなし）・PowerShell 5.1 準拠とする。

### §4.1 Lane C（`distribution/scripts/configure-beta-runtime.ps1`）

1. **パラメータ追加**:
   - `[object]$EnableAdventurePlaza = $true` を追加し、`ConvertTo-StrictBool $EnableAdventurePlaza "EnableAdventurePlaza"` で厳格検証（不正時は `INVALID_BOOL` exit `2`）、`$plazaText = ConvertTo-BoolText $EnableAdventurePlaza` を生成する。
2. **`FuguPlayerUx` 設定管理**:
   - `$pluginSpecs` に `@{ Dir = "FuguPlayerUx"; Module = "fugu-player-ux"; RelPath = "plugins\FuguPlayerUx\config.yml" }` を追加（計10プラグイン）。
   - `$updatesByDir["FuguPlayerUx"] = @( @{ Section = "plaza"; Key = "enabled"; RawValue = $plazaText } )` を設定（既存ファイルがあれば既存値を保持しつつ `plaza.enabled` のみ更新、未存在なら `fugu-player-ux\src\main\resources\config.yml` からシードして更新・読戻し照合）。
   - `check-beta-ready.bat` は `$pluginSpecs` ループから自動で `plugins\FuguPlayerUx\config.yml` の存在確認行を出力する。`BETA-SETUP-GUIDE.txt` には既存の英語セクション形式に合わせ**純粋 7-bit ASCII 英語のみ**で冒険者広場（`/hub`, `/guide` button, `plugins\FuguPlayerUx\config.yml` `plaza.enabled`）の案内を数行追記する（日本語リテラル混入による `T01` 純 ASCII 契約違反を防止：計画監査 P2-4 反映）。
3. **`ViewDistanceTweaks` の `fugu_hub` 除外追加**:
   - 既存の `fugu_lounge` ブロック注入ロジックを共通ヘルパ（または `fugu_lounge` に続く `fugu_hub` 処理）として実行し、`world-settings.fugu_hub` が未存在なら `fugu_lounge`（または末尾ワールドブロック）の直後に同形式で1回だけ挿入し、`exclude: true`（sim/view 両方）・`chunk-weight: 0.0`・`priority-world: false` を設定・読戻し検証する。
   - `-CheckOnly` の `$viewDistanceTuned` は従来の `world` 上限＋`fugu_lounge` 条件に加え、`fugu_hub` ブロック出現数 `== 1` かつ `simulation-distance.exclude == "true"`・`view-distance.exclude == "true"`・`chunk-weight == "0.0"` を要求する。
4. **`VoxyServerSide` ＆ `BetterStructures` 設定ファイル存在時の冪等補完**:
   - `plugins\VoxyServerSide\vss-server-config.yaml` がターゲット内に存在する場合（`Test-RegularFile`）:
     - `by_world:` セクション配下に `"fugu_hub":` が未存在なら `"fugu_lounge": 0` 行と同じインデントで直後に `"fugu_hub": 0` を挿入し、既に存在する場合は値を `0` に正規化して UTF-8 LF で保存・読戻し照合する（アンカー不在で挿入不能なら `CONFIG_REPLACE_FAILED` exit `1`）。
   - `plugins\BetterStructures\ValidWorlds.yml` がターゲット内に存在する場合（`Test-RegularFile`）:
     - `Valid worlds v2:` 配下に `fugu_hub:` が未存在なら `fugu_lounge: false` 行と同じインデントで直後に `fugu_hub: false` を挿入し、既に存在する場合は `false` に正規化して UTF-8 LF で保存・読戻し照合する（アンカー不在で挿入不能なら `CONFIG_REPLACE_FAILED` exit `1`：計画監査 P3-4 反映）。
   - `-CheckOnly` 検査（計画監査 P3-2 反映・2キー確定）:
     - `adventurePlazaEnabled`: `plugins\FuguPlayerUx\config.yml` が存在し `plaza.enabled` が `"true"`（大文字小文字無視）のとき `$true`、それ以外は `$false`（実効 boolean）。
     - `adventurePlazaAligned`: `plugins\FuguPlayerUx\config.yml` が存在し、`plaza.enabled` が有効な真偽値かつ `($adventurePlazaEnabled -eq $enabledAdventurePlazaBool)` のとき `$true`（`$isReady` に含める）。
     - `voxyDedicatedWorldsExcluded`: `plugins\VoxyServerSide\vss-server-config.yaml` が未存在（最小単体テスト fixture）なら `$true`、存在する場合は `"fugu_raid": 0`, `"fugu_hunt_arena": 0`, `"fugu_lounge": 0`, `"fugu_hub": 0` が各1回ずつ存在するとき `$true`（`$isReady` に含める）。
     - `betterStructuresDedicatedWorldsExcluded`: `plugins\BetterStructures\ValidWorlds.yml` が未存在なら `$true`、存在する場合は `New worlds spawn structures: false` かつ `fugu_raid`/`fugu_hunt_arena`/`fugu_lounge`/`fugu_hub` がすべて `false` のとき `$true`（`$isReady` に含める）。

### §4.2 Lane D（`distribution/scripts/test-configure-beta-runtime.ps1`）

1. `T02`: `-EnableAdventurePlaza "notabool"` が exit `2` + `INVALID_BOOL` で Fail-Closed 拒否されることを追加検証する。
2. `T04` / `T05` / `T06`:
   - `$configRelPaths` に `plugins\FuguPlayerUx\config.yml` を追加し、BOMなし・`enabled: true`（`plaza` セクション）・`world-name: fugu_hub`・`cast-ticks: 60`・`cooldown-ms: 10000` を検証する。
   - `ViewDistanceTweaks` 検証に `fugu_hub.simulation-distance.exclude=true`, `fugu_hub.view-distance.exclude=true`, `fugu_hub.chunk-weight=0.0`, `fugu_hub.priority-world=false`、および `T06` 再実行後の `fugu_hub:` ブロック数 `== 1` を追加する。
   - `T05` JSON 検証に `adventurePlazaEnabled == true`・`adventurePlazaAligned == true`・`voxyDedicatedWorldsExcluded == true`・`betterStructuresDedicatedWorldsExcluded == true` を追加する。
3. `T09`（新規テストケース）:
   - 専用一時 fixture に旧版（`fugu_hub` 未記載）の `plugins\VoxyServerSide\vss-server-config.yaml` と `plugins\BetterStructures\ValidWorlds.yml` を配置する。
   - 適用前の `-CheckOnly`（および他設定適用後に `fugu_hub` 行だけ欠落させた状態の `-CheckOnly`）が exit `1` `INCOMPLETE`（`voxyDedicatedWorldsExcluded=false` / `betterStructuresDedicatedWorldsExcluded=false`）を返すこと、通常適用後に `"fugu_hub": 0` と `fugu_hub: false` が各1回だけ注入され `-CheckOnly` が exit `0` `READY` になること、2回目適用で重複が増えないこと、さらに `-EnableAdventurePlaza:$false` 指定時に `plaza.enabled: false` へ切り替わり既定 `-CheckOnly` が `adventurePlazaAligned=false`（`INCOMPLETE`）、`-CheckOnly -EnableAdventurePlaza:$false` が `READY` になることを一貫検証する。

---

## §5. Stage 2 スモーク＆Stage 3 実ベータ差分反映プロトコル

1. **Stage 2（`%LOCALAPPDATA%\Temp\opencode\b316-stage2-<id>`）**:
   - `stage-beta-26.2.ps1 -Target <server-pack>` でフルビルド＆ステージ（100 JAR・543ファイル・`fileCount=542`）。
   - `export-beta-client-mods.ps1 -Target <client-mods-beta> -SkipBuild` で友達用クライアント 12 Mod パック（16ファイル）出力＋`FuguCompanion.jar` の `BOT_HITS=0 / JIJ_BOT_HITS=0` 検査。
   - `<smoke-server>` コピー上で `configure-beta-runtime.ps1`（既定 `16G`）→ `-CheckOnly` `READY` 確認 → `-PaperHeap 4G`＆ループバック別ポート（Paper `35565` / Media `38787` / Map `38790` / Worker `38788`）＆スモーク専用外部台帳パスへ切替（実 `Desktop\fugu-core-ledger-beta` 非生成保護）→ Gateway/Worker 起動（`/health` 200・`FuguUnifiedPack.zip` HTTP 200＆SHA-256 一致）→ Paper Boot 1（`fugu_hub` 新規生成・`plaza-ownership.yml` 生成＆牧場4スロット UUID 記録・北9商人/東6調理台/東錬金炉/西3かかし/南7ラウンジ卓シード・`Enabling 100/100`・`fugu_hub/vss-lod` 不在・`SEVERE=0`）→ RCON/stdin `stop` → Paper Boot 2（`OWNED_CANDIDATE` 再ロード＆UID一致・`Enabling 100/100`・`purchase-orders.db` 再読込・`SEVERE=0`）→ 完全停止確認。
2. **Stage 3（`C:\Users\12100f\Desktop\26.2 beta`・`-LiteralPath` 完全一致厳守）**:
   - 事前条件: Java プロセス 0、`world*`=0、`fugu_*`=0、`level.dat`=0、DB=0、`logs` 不在、`session.lock`=0、`Desktop\fugu-core-ledger-beta` 不在を機械検査（1件でも違反時は即時中止）。
   - 退避: `%LOCALAPPDATA%\fugu-beta-backups\pre-b316-<timestamp>\` へ既存全 596 ファイルをコピーしメモリ上で全件バイト完全一致確認（`.ledger.json` では秘密10件＋`server.properties` を `REDACTED_SECRET` 記録）。
   - 差分同期: Stage 2 `<server-pack>` からビルド成果物（変更プラグイン JAR・`client-mods\FuguCompanion.jar`・`resourcepacks\`・`media-gateway\packs\`）＋更新シード3件（`plugins\ViewDistanceTweaks\config.yml`, `plugins\VoxyServerSide\vss-server-config.yaml`, `plugins\BetterStructures\ValidWorlds.yml`）＋`fugu-beta-stage.json` のみをコピーし、`client-mods-beta\` は `export-beta-client-mods.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta\client-mods-beta" -CleanTarget -SkipBuild` でミラー同期する（旧版 `FuguCompanion-*.jar` 残留をゼロ化し 16 件一致を保証：計画監査 P2-3 反映。既存の `plugins\Fugu*\config.yml`・秘密・APIキー・`server.properties`・`ops.json`・`whitelist.json`・`init-approval`・`start*.bat` は上書きコピーしない）。
   - 構成適用: 既存 `ops.json`（OP 5名）確認済みのうえで `configure-beta-runtime.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta" -AllowBeta -SkipHumanOps -Json` を実行する（`-SkipHumanOps` により `ops.json`/`whitelist.json` を 1 バイトも書き換えず保全、また `server.properties` は既存値が管理10キー既定と完全一致かつ `enable-rcon=true`/`rcon.port=25578`/`rcon.password` および `start.bat`/`start.ps1` コンソール自動起動ブロックがそのまま保持される：計画監査 P2-2・P3-6・P3-9 反映）。
   - 事後検証: `configure-beta-runtime.ps1 -CheckOnly -AllowBeta -Json`（`READY`, `opsCount=5`, `adventurePlazaEnabled=true`, `adventurePlazaAligned=true`）および `configure-console-target.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta" -AllowBeta -EnableLocalRcon -RconPort 25578 -CheckOnly`（`READY`）、既存保護15ファイルのバイト完全不変（`unchanged=true`）、`FuguDiscordHub` `kimi-k2.6` ＆ `start-gateways.bat` `--jev-model "jev-1.16.0"` 保持、未起動クリーン状態（総ファイル数 `597` 件）、`pins.json` SHA-256 不変を確認し、Stage 2 一時ディレクトリを削除する。
