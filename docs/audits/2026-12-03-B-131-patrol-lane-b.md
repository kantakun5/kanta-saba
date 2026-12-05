# B-131 パトロール独立検証報告書（Lane B: Companion）

- 検証日: 2026-12-03
- 担当: パトロール（Gemini 4 Neon）
- 対象設計書: `docs/batches/B-131-COMBAT-REBORN-P1.md`
- 対象モジュール: `fugu-companion-client`, `fugu-companion-fabric`（参照突合: `fugu-companion-bridge`, `fugu-combat`）
- **初回判定（1回目）: 要修正（FAIL）**（P0: 2 件 / P1: 1 件 / P2: 5 件）
- **最終判定（2回目再検証）: 合格（PASS）**（P0: 0 件 / P1: 0 件 / 残存 P2: 2 件・非ブロッカー）

---

## 1. ビルド＆単体テスト実行結果

実行ディレクトリ: `C:\fugu-work`（`C:\Users\12100f\Desktop\じさく` への Junction）  
環境変数: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`

### 1.1 指定コマンド実行結果

```powershell
.\gradlew.bat :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:jar --no-daemon --console=plain
```

- **結果: BUILD FAILED（Exit code: 1）**
- `:fugu-companion-client:compileJava` / `:fugu-companion-client:compileTestJava`: **PASS**
- `:fugu-companion-client:test`: **FAILED（56 tests completed, 7 failed）**
  - Lane B 新規テスト（`dev.fugu.companion.client.combat.*`）: **7 tests completed, 1 failed**
    - `CombatProtocolCodecTest > decodesFullStateSnapshot()` **FAILED** (`java.lang.IllegalArgumentException: expected ',' or '}' at 668` at `CombatProtocolCodecTest.java:93`)
    - `CombatProtocolCodecTest` 他 2 件、`CombatClientSettingsTest` 2 件、`CombatHudStateTest` 1 件、`CombatInputBufferTest` 1 件はいずれも **PASS**
  - 残る 6 件の失敗（`MediaUploadClientWave4SafetyTest` 2 件、`ClientUpdateCheckTest` 4 件）は **Lane B 起因ではなく、外部ビルドディレクトリ残存 `.class` 起因**（後述 1.3）。

### 1.2 Fabric モジュール単独実行結果

```powershell
.\gradlew.bat :fugu-companion-fabric:test :fugu-companion-fabric:jar --no-daemon --console=plain
```

- **結果: BUILD FAILED（Exit code: 1）**
- `:fugu-companion-fabric:compileClientJava`: **FAILED（エラー 1 個）**

```text
C:\Users\12100f\Desktop\じさく\fugu-companion-fabric\src\client\java\dev\fugu\companion\fabric\client\CombatHudOverlay.java:43: エラー: シンボルを見つけられません
            if (client == null || client.options == null || client.options.hideGui) {
                                                                          ^
  シンボル:   変数 hideGui
  場所: タイプOptionsの変数 options
```

- 上記 1 件により `:fugu-companion-fabric:test`（`FovScaleTest` 等）および `:fugu-companion-fabric:jar` は未実行。なお、`javac` のエラーは上記 1 件のみであり、その他の新規・改修クライアントクラス（Mixin 含む）は MC 26.2 + Fabric API 0.156.0 に対して型整合していることを確認済み。

### 1.3 環境・ビルドキャッシュ補足（Lane B 外）

- `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-companion-client\classes\java\test\` に、現ワークスペースの `src/test` に存在しない旧 `.class`（`2026-12-03T14:17:41` 生成: `MediaUploadClientWave4SafetyTest.class`, `ClientUpdateCheckTest.class`, `HudLayoutCalculatorTest.class`）が残存しており、テスト全体実行時に 6 件の擬似失敗（`NoSuchMethodError` 等）を引き起こしている。
- 同様に `:fugu-companion-bridge:test` でも残存 `CompanionWave4SafetyTest.class` が 1 件失敗している（`fugu-companion-bridge` 自体は `git diff` ゼロ）。
- 再検証時は `:fugu-companion-client:clean`（または該当ビルドディレクトリ清掃）を併用すること。

---

## 2. プロトコル契約整合性（B-131 §2 ＆ Lane A 突合）

| 項目 | 仕様 / Lane A（`fugu-combat`） | Lane B（`fugu-companion-*`） | 判定 |
| --- | --- | --- | --- |
| S2C チャネル名 | `fugu:combat_state_s2c` | `fugu:combat_state_s2c` | PASS |
| S2C フレーミング | 4B Magic `0x46435331` (`FCS1`), uint16 v1, int32 len<=32768 (BE), UTF-8 JSON | 完全一致（strict UTF-8・depth<=32 ガードあり） | PASS |
| S2C JSON ルート 21 項目 | `v`, `job`, `jobDisplay`, `weaponIcon`, `mode`, `souls`, `soulCap`, `comboIndex`, `comboRemainMs`, `comboMaxMs`, `proofs`, `passivePoints`, `dodgeCdMs`, `dodgeMaxMs`, `justDodgeMs`, `slots`, `storageCount`, `paperSkillsCount`, `stats`, `dummy`, `notice` | 全 21 項目名・型互換一致 | PASS |
| S2C `slots[]` 12 項目 | `slot`, `id`, `name`, `evolved`, `level`, `rarity`, `element`, `soulCost`, `cdMs`, `cdMaxMs`, `ult`, `ready` | 全 12 項目一致 | PASS |
| S2C `stats` 14 項目 | `damagePct` 〜 `ccResistPct` | 全 14 項目一致（`asDouble` で整数・小数両対応） | PASS |
| S2C `dummy` 6 項目 | `active`, `dps5s`, `total`, `maxHit`, `hits`, `profile` | 全 6 項目一致 | PASS |
| C2S チャネル名 | `fugu:combat_input_c2s` | `fugu:combat_input_c2s` | PASS |
| C2S フレーミング | 4B Magic `0x46434931` (`FCI1`), uint16 v1, uint16 len<=256 (BE), UTF-8 | 完全一致 | PASS |
| C2S アクション文字列 | `MODE:*`, `SKILL:0..5`, `DODGE`, `HEAVY`, `MACRO`, `OPEN:*`, `MIGRATE_PAPER`, `AUTO_EQUIP`, `GIVE_DUMMY` | 送信文字列すべて `ALLOWED_ACTIONS` に完全一致 | PASS |
| 既存プロトコル非破壊 | `HelloC2S` (`0.1.0`), `fugu:media_*`, `fugu-companion-bridge` | `git diff` ゼロ（未変更を確認） | PASS |

---

## 3. Companion 安全規約・設計観点チェック

| 観点 | 結果 | 所見 |
| --- | --- | --- |
| `setScreenAndShow` 禁止 | **PASS** | 全箇所 `client.gui.setScreen(...)` のみ使用（`grep` で呼び出しゼロを確認）。 |
| `extractBackground` 二重呼出禁止・描画例外捕捉 | **PASS（P2-3 注意）** | `CombatMenuScreen` は `extractBackground` を `fillGradient` で上書きし、`extractRenderState` 内で二重呼び出しなし。全体 `try/catch (Throwable)` あり。ただし `CombatHudOverlay` の `pose.pushMatrix()/popMatrix()` は `finally` 保護推奨。 |
| 3D 自スキン武器持ちポーズの `finally` 復元 | **PASS** | `CombatMenuScreen.java:320-335` で `player.getInventory().setSelectedItem(weapon)` の戻り値を `finally` で確実に復元。MC 26.2 の `Inventory#setSelectedItem` は `items.set(selected, stack)` のみで副作用なく、`extractEntityInInventoryFollowsMouse` は即時 `extractRenderState` するため復元前にスナップショットされる（`javap -c` 確認済）。 |
| `MinecraftCombatInputMixin` の誤爆防止・LIFE/GUI 非ブロック | **要修正（P1-1）** | `LIFE` モードおよび `gui.screen() != null` 時は先頭 `return` でバニラ操作を一切ブロックしない（PASS）。`COMBAT` モードの `Q`/`E`/`F` 抑止も `KeyMapping.MAP` が `List<KeyMapping>` であるため正しく機能する（PASS）。**一方、右クリック重撃（`HEAVY`）は `consumeClick()` のみ消費しており、バニラ `handleKeybinds()` 後半の `keyUse.isDown()` 経路で同 tick に `startUseItem()` が同時発火する（P1-1）。** |
| `FovEffect` + `CameraFovMixin` 共存・0/NaN 安全性 | **PASS** | `!Float.isFinite` / `<= 0f` / `vanillaOption <= 1f` を全ガード済みでゼロ除算・NaN・無限大なし。`lifeFov=0` 定着時は `vanillaCalculatedDegrees` をそのまま返し、ポーション FOV 倍率（`FovDegrees.scale`）と正しく合成される。 |
| `CombatCameraController` の視点記憶・復帰・切断リセット | **PASS** | LIFE→COMBAT で生活視点保存＆最後の戦闘視点復元、`K`/`F5` で戦闘視点更新・永続化（`THIRD_PERSON_FRONT` は無視）、COMBAT→LIFE で復帰、切断時に `reset()` 実行。 |
| `CombatHudOverlay` の重複回避・未接続時無描画 | **要修正（P0-1 / P2-2）** | 未接続時（`snap == null`）は無描画、`MoneyHudOverlay`（右上 `y=6`、右下 `sh-72`）や `InventoryEnchantOverlay`（インベントリ左側）と被らない設計。ただし `client.options.hideGui` でコンパイル不可（P0-1）、および戦闘バーとバニラ ActionBar の縦位置重複あり（P2-2）。 |

---

## 4. 指摘一覧（P0 / P1 / P2）

### P0（必須修正：ビルド・テスト失敗）

#### [P0-1] `CombatHudOverlay` で MC 26.2 非存在フィールド `client.options.hideGui` を参照
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatHudOverlay.java:43`
- **詳細**: Minecraft 26.2 では `Options` に `hideGui` が存在せず（`net.minecraft.client.gui.Hud#isHidden()` へ移動）、`:fugu-companion-fabric:compileClientJava` が失敗する。
- **修正要否**: **必須**
- **修正案**:
  ```java
  if (client == null || client.gui == null || client.gui.hud == null || client.gui.hud.isHidden()) {
      return;
  }
  ```

#### [P0-2] `CombatProtocolCodecTest` のテキストブロック内 JSON エスケープ不備
- **場所**: `fugu-companion-client/src/test/java/dev/fugu/companion/client/combat/CombatProtocolCodecTest.java:51`（関連 `:93`, `:126`）
- **詳細**: Java テキストブロック内では `\"` が `"` に展開されるため、51 行目 `"name": "矢嵐\\\"改\"",` が実行時 JSON として `"name": "矢嵐\"改""`（不正 JSON）となり、`decodesFullStateSnapshot()` が `IllegalArgumentException: expected ',' or '}' at 668` で失敗する。
- **修正要否**: **必須**
- **修正案**: テスト意図（126 行目 `assertEquals("矢嵐\\\"改\"", s5.name())`）に合わせるなら 51 行目を `"name": "矢嵐\\\\\\"改\\"",` とするか、あるいは二重引用符エスケープ単体検証として 51 行目を `"name": "矢嵐\\"改\\"",` かつ 126 行目を `assertEquals("矢嵐\"改\"", s5.name());` に統一する。

---

### P1（修正推奨：実機動作バグ）

#### [P1-1] 戦闘モード右クリック重撃（`HEAVY`）送信時にバニラ `startUseItem()` が同 tick 同時発火する
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/MinecraftCombatInputMixin.java:53-61`
- **詳細**: `handleKeybinds()` の `@At("HEAD")` で `this.options.keyUse.consumeClick()` を消費しても、直後のバニラ `handleKeybinds()` 後半（`javap -c` 確認済: offset 656〜687）に `if (this.options.keyUse.isDown() && this.rightClickDelay == 0 && !this.player.isUsingItem()) { this.startUseItem(); }` が存在する。右クリック押下 tick では `keyUse.isDown()` が `true` かつ `rightClickDelay == 0` のため、**重撃と同時にクロスボウ装填／発射やオフハンドアイテム使用（盾・食事・ブロック設置等）が誤爆する**。
- **修正要否**: **要修正**
- **修正案**: `startUseItem()` に `@Inject(method = "startUseItem()V", at = @At("HEAD"), cancellable = true)` を追加し、`CombatHudState.get().isCombatMode() && this.player != null && this.gui.screen() == null && fugu$shouldTriggerHeavy()` のときに `ci.cancel()` する（または `rightClickDelay` を制御しつつ `startUseItem` を確実に抑止する）。

---

### P2（軽微・改善推奨）

#### [P2-1] `CombatMenuScreen#backToInventory()` の旧 `InventoryScreen` 再利用によるリスナ重複
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatMenuScreen.java:486-490`, `InventoryCombatTabOverlay.java:35-40`
- **詳細**: 一度 `removed()` 済みの `InventoryScreen` インスタンスを `setScreen(returnScreen)` で再利用すると、往復のたびに `ScreenEvents.AFTER_INIT` が再発火し `ScreenEvents.beforeExtract(screen)` に旧 `Button` を参照するリスナが蓄積する。
- **修正要否**: 推奨（`backToInventory()` は常に `minecraft.gui.setScreen(new InventoryScreen(minecraft.player))` に統一）。

#### [P2-2] 戦闘スキルバーとバニラ ActionBar の縦位置重複
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatHudOverlay.java:99`
- **詳細**: 7 枠スキルバーが `y = sh - 90 .. sh - 60` に配置されており、バニラ ActionBar（`sh - 68` 付近）およびアイテム名表示（`sh - 59` 付近）と重なる。`CombatModeService` は回避・重撃・切替時に ActionBar も送信しているため視認性が低下する可能性がある。
- **修正要否**: 任意（実クライアント目視確認と合わせて調整推奨）。

#### [P2-3] `CombatHudOverlay` の `pose.pushMatrix()` / `pose.popMatrix()` 未保護
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatHudOverlay.java:275-284`, `307-315`
- **詳細**: `pushMatrix()` 後に例外が発生した場合、`popMatrix()` が呼ばれず後続 HUD の行列スタックが汚染される恐れがある。
- **修正要否**: 任意（`try { ... } finally { pose.popMatrix(); }` で保護推奨）。

#### [P2-4] 非 Fugu サーバー・未接続時のキー／ボタン／生活 FOV の動作範囲
- **場所**: `FuguCompanionClient.java:598-608`, `InventoryCombatTabOverlay.java:21-41`, `FovEffect.java:84-86`
- **詳細**: `CombatHudState.get().hasState()` が `false` でも `K`/`L` が `[fugu] ...` チャットを出して視点・肩設定を変更し、インベントリの「戦闘画面」ボタンやカスタム `lifeFov > 0` も有効になる。安全ではあるが他サーバー接続時の意図しない干渉を避けるなら `hasState()` ガードを検討。
- **修正要否**: 任意。

#### [P2-5] `CombatMenuScreen` 3D ドラッグ解放時の角度リセットおよび一部斧アイコン未登録
- **場所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatMenuScreen.java:316-317, 340-355, 471-474`
- **詳細**: (1) `mouseReleased` で `draggingModel = false` になると即座にマウス追従へ戻りドラッグ回転角が保持されない。(2) `WeaponPowerMath` が返し得る `WOODEN_AXE`/`STONE_AXE`/`GOLDEN_AXE` が `resolvePreviewWeapon` の `switch` に未定義（フォールバックで動作は継続）。
- **修正要否**: 任意。

---

## 5. 次アクション（修正後の再検証条件）

1. Lane B にて **[P0-1]**, **[P0-2]**, **[P1-1]**（および可能なら **[P2-1]**）を修正する。 → **完了**
2. クリーン状態でテスト＆JAR ビルドを実行し再検証する。 → **完了**

---

## 6. 再検証結果（2回目）

- 再検証日: 2026-12-03
- 担当: パトロール（Gemini 4 Neon）
- **判定: 合格（PASS）**（P0: 0 件 / P1: 0 件 / 残存 P2: 2 件・非ブロッカー）

### 6.1 修正確認結果（全 6 件解消確認）

| ID | 対象ファイル:行番号 | 修正内容の確認 | 判定 |
| --- | --- | --- | --- |
| **P0-1** | `CombatHudOverlay.java:43` | `client.gui == null \|\| client.gui.hud == null \|\| client.gui.hud.isHidden()` へ修正。MC 26.2 コンパイル成功を確認。 | **解消** |
| **P0-2** | `CombatProtocolCodecTest.java:51, 126` | テキストブロック内 JSON エスケープを `"矢嵐\\\"改\\""`、期待値を `"矢嵐\"改\""` へ統一。テスト PASS 確認。 | **解消** |
| **P1-1** | `MinecraftCombatInputMixin.java:38, 42, 55-73` | `startUseItem()V` の `@At("HEAD")`（`cancellable = true`）を追加し、戦闘モードかつ `fugu$shouldTriggerHeavy()` 時に `ci.cancel()` を実行。`javap -p -s` で MC 26.2 の `private void startUseItem() ()V` シグネチャ一致を確認済み。LIFE モード・GUI 表示中・ブロック/NPC 照準時の非ブロックも維持。 | **解消** |
| **P2-1** | `CombatMenuScreen.java:52, 484-490` | `backToInventory()` を常に `new InventoryScreen(minecraft.player)` 生成へ統一し、旧インスタンス再利用・リスナ重複を解消。 | **解消** |
| **P2-3** | `CombatHudOverlay.java:276-287, 311-321` | `renderHintPanel` / `renderDummyPanel` 双方の `pose.pushMatrix()` を `try / finally { pose.popMatrix(); }` で保護。 | **解消** |
| **P2-5** | `CombatMenuScreen.java:47, 315-316, 353-355, 465` | `hasCustomRotation` 追加によりドラッグ解放後も回転角を保持、`GOLDEN_AXE`/`STONE_AXE`/`WOODEN_AXE` を `resolvePreviewWeapon` に追加。 | **解消** |

※ 残存 P2（**[P2-2]** 戦闘バーとバニラ ActionBar の縦位置重複、**[P2-4]** 非 Fugu サーバー時のキー/ボタン/生活 FOV 動作範囲）は実クライアント目視確認時の調整候補（非ブロッカー）として据え置き。新規不具合の混入および既存プロトコル（`HelloC2S` `0.1.0` / `fugu:media_*` / `fugu-companion-bridge`）への影響なし。

### 6.2 クリーンビルド＆全テスト実行結果

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-companion-client:clean :fugu-companion-fabric:clean :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:jar --no-daemon --console=plain
```

- **結果: BUILD SUCCESSFUL in 16s（Exit code: 0）**
- `:fugu-companion-client:test`: **46 tests, 0 failures, 0 skipped**（内訳: `combat.*` 4 クラス 7 件 + 既存 12 クラス 39 件すべて PASS）
- `:fugu-companion-fabric:test`: **48 tests, 0 failures, 0 skipped**（`FovScaleTest` 3 件 + `media.*` 7 クラス 45 件すべて PASS）
- `:fugu-companion-fabric:jar`: **生成成功**
  - パス: `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9.jar`
  - サイズ: `372,650 bytes`

### 6.3 実クライアント目視待ち項目（B-131 完了条件準拠）

以下はヘッドレス単体テスト・バイトコード監査の範囲外であり、実クライアント起動後の目視確認項目として引き継ぐ。
- 通常インベントリ（`E`）右上の「⚔ 戦闘画面」切替ボタン位置・レシピブック開閉追従・`InventoryEnchantOverlay` 非重複
- `CombatMenuScreen` の 3D 自スキン武器持ちポーズ描画・ドラッグ回転・通常インベントリ復帰
- 60fps 戦闘 HUD 表示（7 枠クールダウンカーテン・魂ゲージ・コンボバー・訓練かかし DPS カード・バニラ ActionBar との視認性）
- 生活／戦闘 FOV 150ms イージング切替・ポーション FOV 合成・戦闘視点記憶（`K`/`F5`）の自動復元
