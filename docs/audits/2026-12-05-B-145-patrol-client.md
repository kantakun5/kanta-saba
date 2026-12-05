# B-145 独立パトロール B（Lane C クライアント & Lane A 出力整合）監査報告

- **監査日**: 2026-12-05
- **対象バッチ**: `docs/batches/B-145-SHOP-UI-AI-HAGGLE-TRADER-V2.md`
- **監査範囲**:
  - Lane C: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/{ShopNetworking,TraderBbModelLoader,TraderShopScreen,FuguCompanionClient}.java`
  - Bot / Test: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/{ShopUiV2BotScenario,FuguClientBotMod}.java`, `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/TraderBbModelLoaderTest.java`
  - Lane A 整合: `distribution/spikes/villager-traders/v2/generate_v2_traders.py` および生成済み JSON / PNG / `.bbmodel`
- **Round 1 判定**: FAIL（P0: 0 / P1: 1 / P2: 4）
- **Round 2 最終判定**: **PASS（P0: 0 / P1: 0 / P2: 0）**

---

## 1. 判定サマリーと検証エビデンス

| 区分 | 件数 | 主な内容 |
|---|---:|---|
| **P0** | 0 | クラッシュ・GL リーク・プロトコル破壊・Bot 混入なし |
| **P1** | 1 | `TraderBbModelLoader` の X 軸未反転（鏡像変換 $\det=-1$）による MC 26.2 `ModelPart$Cube` Box UV 不整合（ザン単眼鏡の目ズレ・フード/襟の表裏反転・代表 3 商人の左右鏡像） |
| **P2** | 4 | 視線追従 Yaw 符号反転、`g.skin(...)` 前の明示的境界ガード欠如、モデルキャッシュのリソース再読込連動欠如、Bot 終了時 `close()` 重複・失敗時フラッシュ猶予 |

### 実行確認結果
- **単体テスト**: `JAVA_HOME=C:\fugu-work\tools\jdk-25 .\gradlew :fugu-companion-fabric:test :fugu-companion-fabric:jar --no-daemon` → **BUILD SUCCESSFUL**（全 11 テストスイート / 65 テスト全 PASS、うち `TraderBbModelLoaderTest` 4/4 PASS）。
- **JAR 汚染チェック**: `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9.jar` → **164 エントリ中 `BOT_HITS=0`**、`src/client` 内に `clientBot` / `ShopUiV2BotScenario` / `FuguClientBotMod` / `fugu.bot` 参照 0 件。
- **凍結プロトコル確認**: `CompanionNetworking.java`（`HelloC2S` `"0.1.0"`）、`MediaPreviewNetworking.java` / `MediaConfigNetworking.java`（`fugu:media_*`）、`CombatNetworking.java`（`FCS1`/`FCI1`）、`CombatMotionNetworking.java`（`FCM1`/`FCA1`）、`CombatTreeNetworking.java`（`FCT1`/`FCR1`）はいずれも **差分 0 行（完全未変更）**。
- **Lane A 出力整合**: `general` (41 cubes, 128×128) / `blackmarket` (38 cubes, 128×128) / `potion` (37 cubes, 128×128) の `.bbmodel`・Companion JSON・PNG の SHA-256 とキューブ数が完全一致。レガシー 6 商人（`weapons`, `armor`, `food`, `ores`, `magic`, `blocks`）も各 7 cubes / 64×64 論理 UV / 128×128 RGBA PNG が一致。

---

## 2. 指摘事項（P1 / P2）

### [P1-1] `TraderBbModelLoader` の X 軸未反転による Box UV 不整合・表裏反転・左右鏡像

- **対象ファイル・行**:
  - `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/TraderBbModelLoader.java` L178-185, L190-197, L230-237, L249-256, L265-279, L327-386
  - `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/TraderBbModelLoaderTest.java` L62-105, L108-124
- **根本原因（MC 26.2 バイトコード実測による証明）**:
  - `javap` で確認した MC 26.2 `ModelPart$Cube` / `ModelPart$Polygon` の仕様では、標準 Minecraft `ModelPart` は **Y 下向き・X 反転**（`HumanoidModel` でも `right_leg` が `x = -1.9f`、`left_leg` が `x = +1.9f`）であり、Box UV は以下に固定される:
    - `NORTH (-Z)`: `minX (-X)` → `u + d` (`c = 0`)、`maxX (+X)` → `u + d + w` (`c = w`)
    - `WEST (-X)`: `(u, v + d, d, h)`（`+Z` 背面側が `c = 0`、`-Z` 前面側が `c = d`）
    - `EAST (+X)`: `(u + d + w, v + d, d, h)`（`-Z` 前面側が `c = 0`、`+Z` 背面側が `c = d`）
  - 一方、`distribution/spikes/villager-traders/v2/generate_v2_traders.py`（`box_uv_rects`, L131-140）は Blockbench / BetterModel ワールド座標系（`+Y` 上、`-Z` 正面、`+X` がキャラ右・見手左）で以下をペイントしている:
    - `north (-Z)`: `+X` → `c = 0`、`-X` → `c = w`
    - `east (+X)`: `(u, v + d, d, h)`
    - `west (-X)`: `(u + d + w, v + d, d, h)`
  - ところが `TraderBbModelLoader.convertSpec` / `convertBoneRecursive` / `convertCube` は **Y 軸のみ反転して X 軸を反転していない**（$T(x,y,z) = (+x, 24-y, +z)$、行列式 $\det=-1$ の鏡像変換）。その結果、3D ジオメトリの左右と `ModelPart$Cube` の Box UV 割り当てが真っ向から食い違う:
    1. **闇市 ザン (`blackmarket`) の単眼鏡が逆の目（光る紅眼）に重なる**: `head_base` の `north` テクスチャでは `c=1..2` が鋼色の右目・`c=0` が頬の金鎖、`c=5..6` が光る紅眼だが、`ModelPart$Cube` は `c=5..6` を `+X` (`[+1, +3]`) へ貼る。一方 `monocle_frame`（`origin=[1,25,-5]`）はそのまま `+X` (`[+1, +4]`) に置かれるため、**単眼鏡が紅眼の上に被さり、頬の金鎖 (`c=0`) は反対側の頬 (`X=[-4,-3]`) に分断される**。
    2. **闇市 ザン (`blackmarket`) のフード側面・襟・マントの表裏テクスチャが反転**: `hood_side_r` / `hood_side_l`（各 `1x8x10` = **80px**）および `collar_r` / `collar_l`（各 `2x4x4` = **16px**）で、内側用の真紅裏地 (`crim_s`/`crim`) が **外側** に描画され、外側用の黒曜石 (`obs`) が内側に隠れる。`cape_upper`/`cape_lower`（各 **18px**）も左右側面が入れ替わる。
    3. **旅商人 ポッケ (`general`)・薬屋 リラ (`potion`) の側面装飾が内側に隠れる**: `canteen`（`X=[4,6]`, 真鍮・革ベルト 4px）、`map_roll_pack`（`X=[-5,-3]`）、`herb_satchel`（`X=[4,6]`, 薬草・金留め具 3px）のペイント面が内側へ回り、無地側面が外に出る。
    4. **代表 3 商人すべてが BetterModel のワールド実体（`.bbmodel`）と左右反転する**: ザンの片肩マント、ポッケの羽根・ランタン、リラの曲がった魔女帽子の傾き方向が、ワールド上の実体とショップ UI 内で左右逆になる。
- **具体的な修正案**:
  1. `TraderBbModelLoader.java` の座標変換を Minecraft `ModelPart` 標準の右手系 180° Z 回転 $T(x,y,z) = (-x, 24-y, +z)$（$\det = +1$）へ修正する:
     - L179-185（root pose）および L191-197（synthetic root children）:
       - `x = -rootBone.pivot().x()`
       - `y = 24.0f - rootBone.pivot().y()`（synthetic child は `-rootBone.pivot().y()`）
       - `z = rootBone.pivot().z()`
       - `xRot = -rad(rot.x()), yRot = -rad(rot.y()), zRot = rad(rot.z())`
     - L231-237（rotated cube pose）および L250-256（child bone pose）:
       - `x = -(childPivot.x() - bp.x())`、`y = -(childPivot.y() - bp.y())`、`z = childPivot.z() - bp.z()`
       - `xRot = -rad(rot.x()), yRot = -rad(rot.y()), zRot = rad(rot.z())`
       - （検証済み: Blockbench の $R_z(r_z)R_y(r_y)R_x(r_x)$ を $T=\mathrm{diag}(-1,-1,+1)$ で共役変換すると `ModelPart` の `rotationZYX(zRot, yRot, xRot)` に対し `(-rx, -ry, +rz)` が誤差 `0.00e+00` で厳密一致し、6 面すべての Box UV も `generate_v2_traders.py` と完全一致する。）
     - L268-271（`convertCube`）:
       - `x = -(o.x() + s.x() - pivot.x())`
       - `y = -(o.y() + s.y() - pivot.y())`
       - `z = o.z() - pivot.z()`
     - L468-498（`proceduralFallbackSpec`）: 既存データ形式は Blockbench 座標系なのでそのまま整合する。
  2. `TraderBbModelLoader.computePose`（L335-376）で `right_arm`（`-X` 側）・`left_arm`（`+X` 側）に合わせて `raZ`/`laZ`/`raY`/`laY` の符号を反転する（例: `raZ` の基礎値 `+0.04f + sway * 0.03f`、`laZ` を `-0.04f - sway * 0.03f`、`THINKING` で `raZ -= 0.20f`、`HAPPY`/`DEAL` で `raZ += 0.34f; laZ -= 0.34f`、`ANNOYED` で `raY += 0.32f; laY -= 0.32f`）。
  3. `TraderBbModelLoaderTest.java`（L75-124）の期待値（`hat__rot_0` の `x=+6.0f, zRot=+rad(28)`、`hat__rot_1` の `xRot=+rad(22), zRot=+rad(20)`、`potion` `hat__rot_2` の `xRot=-rad(38), zRot=-rad(42)`、および `computePose` の腕符号）を新変換に合わせて更新し、加えて `blackmarket` `monocle` が `-X`（`c=1..2` 鋼色の目側）に配置される回帰テストを追加する。

---

### [P2-1] 3D プレビューのカーソル視線追従（水平 Yaw）が左右逆方向

- **対象ファイル・行**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/TraderShopScreen.java` L495-498
- **詳細**: `normDx = (emx - cx) / ...` が正（カーソルがモデルの右側）のとき `cursorYawRad > 0` → `head.yRot > 0` となる。MC `ModelPart` では正面ベクトル `(0, 0, -1)` を `+Y` まわりに正回転すると `(-sin θ, 0, -cos θ)` すなわち `-X`（画面左）を向くため、カーソルを右に動かすと商人が左へ顔を背ける（縦方向 Pitch は `+xRot` で下を向くため正常）。
- **修正案**: L497 を `float cursorYawRad = Mth.clamp(-normDx * 0.35f, -0.35f, 0.35f);` に変更する。

### [P2-2] `GuiGraphicsExtractor.skin(...)` 呼び出し前の明示的サイズ／null ガードおよび PiP 内寸スケール

- **対象ファイル・行**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/TraderShopScreen.java` L493-514
- **詳細**:
  - `g.skin(...)` はレンダー状態をキュー積載するのみで、実際の FBO 生成 (`PictureInPictureRenderer.prepare` → `GpuDevice.createTexture`) は `extractRenderState` の `try/catch` の **外側** で実行される。現状は `ShopLayoutMath.compute` の下限クランプ（`stage.width() >= 40`, `stage.height() >= 8`）に依存して `x1 > x0 && y1 > y0` が保たれているが、`renderModelStage` 側に明示ガードがない。
  - また `scale = 0.94f * stage.height() / MODEL_FIT_HEIGHT` が枠外寸 `stage.height()` を使っており、実際に `g.skin` に渡す内寸 `stage.height() - 4` よりわずかに大きい（通常解像度では `potion` の `Y≈39` 帽子でも上部 11〜14px 余白あり安全だが、極小ウィンドウ時に超過しやすい）。
- **修正案**: `int x0 = stage.x() + 2, y0 = stage.y() + 2, x1 = stage.right() - 2, y1 = stage.bottom() - 2;` に対して `if (model != null && x1 > x0 && y1 > y0)` を追加し、`scale = 0.94f * (y1 - y0) / MODEL_FIT_HEIGHT` とする。

### [P2-3] `TraderBbModelLoader.CACHE` がリソース再読込（`F3+T`）時にクリアされず上限もない

- **対象ファイル・行**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/TraderBbModelLoader.java` L45, L111-124
- **詳細**: GL リソース自体は一切保持しないためリークはないが、リソースパック再読込時や切断時に `clearCache()` が呼ばれないため、再読込で差し替えた `models/traders/*.json` がクライアント再起動まで反映されない。また任意 `traderId` キー数に上限がない。
- **修正案**: 切断時（`FuguCompanionClient`）または Fabric Resource Reload リスナーで `TraderBbModelLoader.clearCache()` を呼び、必要に応じてキャッシュ件数上限（例: 64 件）を設ける。

### [P2-4] `ShopUiV2BotScenario` の重複 `ShopNetworking.close()` と失敗時クリーンアップの即時切断

- **対象ファイル・行**: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/ShopUiV2BotScenario.java` L350-351, L577-578, L846-858
- **詳細**:
  - L350-351 / L577-578 で `ShopNetworking.close()` の直後に `closeCurrentScreen(client)` を呼んでおり、`TraderShopScreen.onClose()` 内でも再度 `ShopNetworking.close()` が送信される（冪等だが冗長）。
  - `failAndStop`（L846-858）では `bestEffortCleanup(client)` でコマンド送信した直後の同一ティック内で `shutdownClient(client)` → `disconnect` するため、環境によっては TCP 送信完了前に切断される可能性がある。
- **修正案**: 重複 `ShopNetworking.close()` は `closeCurrentScreen(client)` に一本化する。`bestEffortCleanup` は現状でも次回 `WORLD_PURGE_EXISTING` で回収されるが、必要なら失敗時も 1〜2 tick だけフラッシュ猶予を設けるとより確実。

---

## 3. チェックリスト項目別 監査結果

### 1. Crash Safety & MC 26.2 Rendering
- **`TraderShopScreen` ガード**: `extractRenderState` 全体を `try/catch (Throwable)` で保護しログ連打防止（`renderWarned`）。`onClose()` は `minecraft != null` ガードあり、`minecraft.player` の直接参照なし。`snapshot` null 時は `ShopSnapshot.EMPTY` へフォールバック、`resolveItemStack` は null/空/不正 ID/`AIR`/未知 Material をすべて `Items.CHEST` へ安全変換、`renderSpeechBubble` は `enableScissor`/`disableScissor` を `try/finally` で確実に閉鎖。（P2-2 の明示ガード追加を推奨）
- **`TraderBbModelLoader` 耐障害性・GL 資源**: 破損／不在 JSON は `ResourceManager` → classpath → `"general"` → `proceduralFallbackSpec` の 4 段フォールバック＋親循環 `visited` ガードあり。純 Java `ModelPart`/`Model.Simple` のみで GL リソースリークなし。ただし **座標変換の X 軸未反転により Box UV 不整合が発生（P1-1）**。
- **`GuiGraphicsExtractor.skin(...)` フレーミング**: `GuiSkinRenderer` / `PictureInPictureRenderer` / `PlayerSkinWidget` のバイトコードと照合し、`MODEL_FIT_HEIGHT = 2.75f`、`MODEL_PIVOT_Y = -1.35f`、`DEFAULT_PREVIEW_PITCH = -6.0f`、`DEFAULT_PREVIEW_YAW = 22.0f` により正立・正面向き・中央配置が成立し、`potion` の最高点（回転後 `Y = 39.01`, 未回転 `Y = 40.0`）も通常画面サイズで上部 11〜14px の余白を残して見切れないことを確認。

### 2. UX, Input & Security
- **入力制御 (`EditBox` / ホットキー / ESC / 空送信)**:
  - MC 26.2 `KeyboardHandler.keyPress` バイトコードで `minecraft.gui.screen() != null` の間は `KeyMapping.click` / `set(..., true)` が呼ばれないことを確認。`TraderShopScreen` は `Screen` 直接継承のため `E` で閉じず、戦闘ホットキー（`G/Q/E/R/Z/X/F/V/C/I/K/L`）・生活職スキル（`R`/`H`）・アップロード（`U`/`J`）も誤発火しない。
  - `Enter` / `KP_Enter` で `talkInput` / `searchInput` を送信、`ESC` で `onClose()` → `ShopNetworking.close()` を送信、空・空白のみのメッセージは `submitTalkInput()` と `ShopNetworking.talk()` の双方で遮断、AI 思考中・決裂ロック中は入力欄と送信・クイック発話ボタンを無効化。
- **`ShopNetworking` & 凍結プロトコル**:
  - 独立チャネル `fugu:shop_s2c`（`FSH1`）/ `fugu:shop_c2s`（`FSA1`）のみを追加し、凍結プロトコル群は完全無傷。
  - `FuguCompanionClient` 切断リスナーで `ShopClientState.get().clear()` を実行。
  - `ShopNetworking.sendAction` は `action.isValid()` と `canSend()`（`client != null && client.getConnection() != null && ClientPlayNetworking.canSend(ShopActionPayload.TYPE)`）を事前検証。
- **JAR 隔離**: `FuguCompanion-0.1.6-S9.jar` の **`BOT_HITS=0`** を実測確認（`src/client` への `clientBot` 流出 0 件）。

### 3. Bot Scenario Hygiene (`ShopUiV2BotScenario.java`)
- **レースフリーな村人削除**: `tickPurgeArenaVillagers` は `tp <user> px py pz 0 20`（`tickWait = 5`）→ `fuguvillager remove`（`tickWait = 4`）の 2 ステップ方式で **`aimAt` を一切使用していない**。
- **クリーンアップ網羅性**: `tickCleanup` で 3 体の村人を全削除（`remaining.isEmpty()` 検証）＋ `fuguvillager hagglereset <user>` ＋インベントリ復旧を実施。失敗時 `bestEffortCleanup` でも画面閉鎖・村人駆除・`hagglereset`・インベントリ復旧を試行。
- **タイムアウト設定**: AI 応答待ち `350` tick（17.5 秒、サーバー `config.yml` の `timeout-seconds: 12` に対して妥当な余裕）、シナリオ全体ハード上限 `160_000L` ms（160 秒、`real-client-test.ps1` の 180 秒枠内に収束）。

---

## 4. Round 2 再検証結果（2026-12-05）

### 指摘解消の確認

| ID | 区分 | 修正箇所 | 再検証結果 |
|---|---|---|---|
| **P1-1** | P1 | `TraderBbModelLoader.java` L175-288, L336-398 / `TraderBbModelLoaderTest.java` L62-160 | **解消確認** — 右手系 $R_z(180^\circ)$ 変換（`x' = -x, y' = 24 - y, z' = +z`, `boxX = -(o.x + s.x - pivot.x)`, 回転 `(-rad(rx), -rad(ry), +rad(rz))`）へ統一。`computePose` の `right_arm`（`-X`）／`left_arm`（`+X`）の `zRot`/`yRot` 符号も `Quaternionf.rotationZYX` 合成を含め厳密整合。`blackmarketMonocleAlignsWithMinXSteelEyeForBoxUvParity` テスト追加により、ザン単眼鏡（`-X` 鋼色の目側 `[-4, -1]`）とマント（`+X` 左肩 `+4`）の Box UV 一致を自動検証済み。 |
| **P2-1** | P2 | `TraderShopScreen.java` L497 | **解消確認** — `cursorYawRad = Mth.clamp(-normDx * 0.35f, -0.35f, 0.35f)` に反転修正し、カーソル方向へ視線が向くことを確認。 |
| **P2-2** | P2 | `TraderShopScreen.java` L503-520 | **解消確認** — `if (model != null && x1 > x0 && y1 > y0)` の明示ガード追加、および `scale = 0.94f * (y1 - y0) / MODEL_FIT_HEIGHT`（PiP 内寸基準）へ修正。 |
| **P2-3** | P2 | `TraderBbModelLoader.java` L49, L124-128 / `FuguCompanionClient.java` L117 | **解消確認** — `MAX_CACHE_ENTRIES = 64` 上限追加と切断時 `TraderBbModelLoader.clearCache()` 呼び出しを確認。 |
| **P2-4** | P2 | `ShopUiV2BotScenario.java` L116, L128-136, L359, L585, L865 | **解消確認** — 重複 `ShopNetworking.close()` を削除し、`failAndStop` 時は `failFlushTicks = 3` により 3 tick の送信フラッシュ猶予後に `shutdownClient` を実行する構成を確認。 |
| 追加確認 | — | `distribution/scripts/real-client-test.ps1` L556-582 | **確認済み** — `"shop-ui-v2"` に対して BetterModel `build.zip` 生成＋`BetterModel model keys=` ログ待機（最大 20 秒）→ `resourcepacks/bettermodel-build.zip` コピー＆`options.txt` 有効化が実装され、PowerShell AST 構文エラー 0 件。 |

### Round 2 実行エビデンス
- **Gradle クリーン再実行**: `JAVA_HOME=C:\fugu-work\tools\jdk-25 .\gradlew :fugu-companion-fabric:test :fugu-companion-fabric:jar --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL**（全 11 スイート / **66/66 テスト PASS**、`TraderBbModelLoaderTest` **5/5 PASS**）。
- **JAR 隔離**: `FuguCompanion-0.1.6-S9.jar`（164 エントリ）→ **`BOT_HITS=0`**。
- **PowerShell AST**: `distribution/scripts/real-client-test.ps1` → **`PS_AST_ERRORS=0`**。
- **凍結プロトコル**: `CompanionNetworking` / `CombatNetworking` / `CombatTreeNetworking` / `CombatMotionNetworking` / `MediaPreviewNetworking` / `MediaConfigNetworking` → **差分 0 行（完全未変更）**。

---

## 5. 最終判定

**PASS（P0: 0 / P1: 0 / P2: 0）**
