# B-243d-1 クライアント Fabric 26.2 基盤（Sodium/YACL/Kotlin）＋ サーバー連携4ペア実機検証記録（2026-12-20）

- **状態**: `CLOSED PASS`（2026-12-20 検証完了・独立パトロール 4 体＋Visual QA 合格）
- **main 統合**: `a28f8c6c`（2026-12-20、`merge(B-243d-1): クライアントFabric 26.2基盤（Sodium/YACL/Kotlin）＋サーバー連携4ペア設定シード・隔離実機OpenGL検証を統合`）
- **計画書**: [B-243d-1](../batches/B-243D-1-CLIENT-FABRIC-CORE-AND-PAIRS.md)（親計画: [B-243C-EXTRA-OVERVIEW](../batches/B-243C-EXTRA-OVERVIEW.md)）
- **ブランチ / worktree**: `feat/b243d-1-client-fabric-core-and-pairs` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\wt-b243d-1-client-fabric-core`
- **レーン登録**: `ses_d6da261a5ffenvo8D6kPDSno6f`（`distribution,docs` / Batch `B-243d-1`）

---

## 1. 成果物と保護境界・単独オーナー契約順守

| パス | 内容 |
|---|---|
| `distribution/configs/b243c-extra/B-243d-1/LegacyFreecam/policy.properties` | G0-1 合意確定シード（`max-distance=64.0`, `max-speed=2.0`, `tripod=true`, `player-control=false`, `disable-on-damage=true`, `noclip`/`interaction`/`full-bright`/`hide-submersion-fog`/`ignore-transparent`/`ignore-openable`/`ignore-custom`/`unloaded-chunks` すべて `false`） |
| `distribution/configs/b243c-extra/B-243d-1/BetterBoatMovement/better-boat-movement.json` | G0-2 合意確定シード（Konfig v7 ラッパー形式 `version: 7`, `stepHeight: 0.6`, `allowJumpKeybind: true`, `keybindJumpHeightMultiplier: 1.2`, `onlyKeybindJumpOnGroundOrWater: true`, `playerEjectTicks: 200.0`, `onlyForPlayers: true`） |
| `distribution/configs/b243c-extra/B-243d-1/NotEnoughGlints/config.yml` | G0-3 合意確定シード（`auto-select-packs: false`, `skip-if-fabric-mod: true`, `required: false`, `id: "not_enough_glints"` により `FuguUnifiedPack.zip` 競合ゼロ＆非 Mod 2-Bot 切断ゼロ） |
| `distribution/configs/b243c-extra/B-243d-1/NotEnoughGlints/not_enough_glints_datapack-custom.zip` | G0-3 合意確定カスタムデータパック（公式 `NotEnoughGlintsData-1.5.5-mc26.1-26.2.zip` 由来・2,724 エントリ。`electric_*.json` 160 件および `trim_materials.json` の `minecraft:nether_star` を完全除去し、16 色染料着色＋`glass_pane` 解除のみ開放・バニラ虹色合成を封鎖） |
| `distribution/configs/b243c-extra/B-243d-1/SwingingLanterns/config.yml` | 物理リアクションマルチ同期シード（`lanterns: true`, `ring: true`, `pass-through: true`, `debug: false`） |
| `distribution/scripts/b243d1-probe/`（`B243d1ClientProbeMod.java` / `fabric.mod.json`） | `fugu-companion-fabric` 完全非接触で `-Dfabric.addMods` から一時注入する純粋 7-bit ASCII・BOM なし UTF-8 実機 OpenGL 検証プローブ |
| `distribution/scripts/verify-b243d1-client-mods.ps1` | 11 JAR `-VerifyOnly` ピン検証 → 静的検証 → `slot-2`＋`gui-client` 予約キュー取得 → Paper 4 JAR 2 回連続 2-Bot ライブ検証 → Loader `0.19.3` 負例プローブ＆`0.19.5` 一時 argfile 隔離実クライアント 2 回連続 OpenGL 検証 → `slot-2` SHA-256 完全復元 → リース解放オーケストレータ（純粋 ASCII・BOM なし） |
| `distribution/scripts/test-b243d1-configs.ps1` | 設定シード 5 ファイル・実 JAR Java デシリアライズプローブ・ZIP 虹色封鎖検査・負例拒否ガード（`slot-1`/本番/beta/非許可 Bot/非空 `EvidenceDir`/範囲外 temp 削除拒否）セルフテスト（**19/19 PASS**） |

- **保護境界順守**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、検証 `slot-1`（`Desktop\26.2`）、実 `Desktop\26.2 beta`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、`B-243c-e0` 単独オーナーの共通基盤スクリプト＆マニフェスト（`b243c-extra-plugins.json` / `b243d-client-mods.json`）、先行 `b243c-external-plugins.json`、他 Split 設定、他レーン稼働中の `fugu-companion-fabric` ソース/`build.gradle.kts`/常設 `run-bot` への編集は **0 件**。作業ブランチ上での `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 編集も **0 件**。
- **ボット・秘密情報衛生**: テスト使用アカウントは `fugubot1` / `fugubot2` のみ（人間 OP 名 5 名のテスト使用 **0 件**、秘密情報出力・混入 **0 件**、全 15 JSON ファイルの UTF-8 BOM **0 件**）。`slot-2` 既存 DB 由来の起動時 `Duplicate in database` INFO ログ 1 行のみ先行 `B-243c-e0` と同一の既存環境通知として証跡未改変で保全。

---

## 2. ピン検証・静的検証・セルフテスト・Loader 0.19.5 整合結果

証跡ディレクトリ: `docs/audits/2026-12-20-B-243d-1-evidence/`

1. **11 JAR ピン検証（`pin-verify.txt`、`pin-b243c-extra.ps1 -Split B-243d-1 -VerifyOnly`）**:
   - `PASS paperArtifacts=4 fabricArtifacts=7 totalVerified=11 split=B-243d-1 verifyOnly=True`（サイズ・SHA-256・SHA-512 全 11 件完全一致、マニフェスト無編集）。
2. **Paper 静的検証（`static-verify.log` / `static-verify.json`）**:
   - `PASS ok=True paperTarget=4 paperActive=4 fabricTarget=7 failures=0 split=B-243d-1`（`baselineAvailable=true`, 依存不足 0, コマンド/プラグイン名衝突 0）。
3. **設定・安全ガード自己テスト（`selftest-19.txt`、`test-b243d1-configs.ps1`）**:
   - **`19 / 19 PASS`（`failed=0`）**。
4. **`fabric-language-kotlin` の `fabricloader >=0.19.5` 宣言整合（`loader-alignment.json` / `loader-0.19.3-probe.log`）**:
   - 現行 `fugu-companion-fabric/build.gradle.kts` の `fabric-loader:0.19.3` クラスパスのままでは `Mod resolution encountered an incompatible mod set! Mod 'Fabric Language Kotlin' (fabric-language-kotlin) 1.14.4+kotlin.2.5.0 requires version 0.19.5 or later of fabricloader` で起動拒否されることを `loader-0.19.3-probe.log` で実測確認。
   - ソース非変更の一時 argfile でクラスパス上の Loader JAR のみを `fabric-loader-0.19.5.jar`（`sha256=93044e4dd46de5d8136701292f05e868da096d2c9fddb4793e4fdbcc63efc695`）へ差し替え、`FuguCompanion 0.1.6-S9`＋`Sodium 0.9.4`＋他 6 Mod が Mixin 競合・クラッシュ 0 件で完全動作することを確認（後続 `B-092` 標準同梱時は `pins.json` / `fugu-companion-fabric` 側の Loader `>=0.19.5` 引き上げを必須要件として記録）。

---

## 3. `slot-2`＋`gui-client` 予約キュー経由ライブ検証・隔離実クライアント OpenGL 検証（各 2 回連続 PASS）

- **リース**: `lease-133f6ca177d9`（`slot-2` `1124/25576` ＋ `gui-client` 同時確保、`coord-acquire.log` / `coord-release.log` で取得・解放確認済み）
- **統合サマリー（`summary.json`）**: `pinOk=true`, `staticOk=true`, `stageOk=true`, `cleanupOk=true`, `releaseOk=true`, `overallOk=true`, `errors=[]`

### 3.1 Paper 4 JAR 2-Bot ライブ検証（2 回連続 PASS）

- **Run 1/2**: `paper-live/run-1/20261220-193212-custom-p45852-b243c-extra-plugins.json` — **`pass=true`（exit 0）**
- **Run 2/2**: `paper-live/run-2/20261220-193249-custom-p59400-b243c-extra-plugins.json` — **`pass=true`（exit 0）**
- 両 Run とも `SwingingLanterns` / `BetterBoatMovement` / `LegacyFreecam` / `NotEnoughGlints` 全 4 プラグイン有効、`fugubot1` / `fugubot2`（非 Mod クライアント）のリソースパック強制切断 **0 件**、`loadFail=0`、`fuguOrViaErrorCount=0`。

### 3.2 `-Dfabric.addMods` 隔離実クライアント OpenGL 検証（2 回連続 PASS）

- **Run 1/2**（`real-client/run-1/report.json`, `31,532 ms`, `fugubot1`）: **`pass=true`**
- **Run 2/2**（`real-client/run-2/report.json`, `29,965 ms`, `fugubot1`）: **`pass=true`**
- 両 Run で確認した重点互換 4 項目:
  1. **起動・Configuration-phase Companion 必須認証**:
     - 負例プローブ（`companion-gate-negative.json`）: `companion-required: true` 下で hello 未送信の `fugubot2` が CONFIGURATION フェーズで `[Fugu Companion required: MISSING_MOD]` により PLAY 遷移前に確実切断（`gatePass=true`, `finishSeen=false`）。
     - 正例: 隔離 7 Mod 同居の `FuguCompanion` 実クライアント（`fugubot1`）が `CONFIGURE accept` で認証通過し、必須 9 Mod 全ロード＆非制限版 `freecam` 未ロード（`freecamModLoaded=false`）、`client.stderr.log` 0 バイト・`fuguErrorCount=0`。
  2. **描画回帰（OpenGL スクリーンショット各 Run 9 枚＝計 18 枚）**:
     - `01-world-hud-lanterns.png`: Sodium 0.9.4 ワールド描画・吊りランタン/鎖 3 基・3D カスタムモデル（`fugu_fishing:fish_funa`・`electric_diamond_sword`）・ミニマップ HUD・RPG HUD 描画崩れゼロ、バニラトースト重畳ゼロ。
     - `02-hub-menu-stone-ui.png`: `/menu`（`HubMenuScreen` 起動確認後）→ `/menu chest` 54 スロット石造り GUI 正常描画。
     - `03-companion-fishing-screen.png`: `FishingTerminalScreen`（`McUiPalette`/`McGuiChrome` 石目 UI）＋HUD ゲートによる背後 HUD 非表示正常。
     - `04-chat-emoji-ui.png`: 実送信チャット内のインラインドット絵絵文字 3 種描画＋石造り `ChatEmojiUi` 絵文字ピッカー同時表示（エフェメラル `127.0.0.1:0` スタブ経由・ポート `8787` 非接触）。
  3. **2048LV PDC・拡張耐久非破壊（`pdc-before.txt` / `pdc-after-color.txt` / `pdc-after-remove.txt`）**:
     - 着色前・青緑染料着色後（`minecraft:diamondtools/sword/cyan_diamond_sword`）・ガラス板解除後の全 3 段階で `fugu:enchant_true_unbreaking = 2048` および `minecraft:max_damage = 3198489` が完全保持。
  4. **4 ペア機能**:
     - `Swinging Lanterns`: `swinginglanterns status` で `fugubot1 (fabric): lanterns bells chains bell-ring` マルチ同期確認。
     - `Better Boat Movement`: サーバーリモート設定 `stepHeight=0.6, allowJumpKeybind=true, keybindJumpHeightMultiplier=1.2, onlyKeybindJumpOnGroundOrWater=true` 受信＋オークのボートの `smooth_stone_slab` 段差自動登坂確認（`06-better-boat-step-climb.png`）。
     - `Freecam (Fair Play)`: サーバー強制ポリシー `maxDistance=64.0, maxSpeed=2.0, TRIPOD=true, PLAYER_CONTROL=false, DISABLE_ON_DAMAGE=true, NOCLIP/INTERACTION/FULL_BRIGHT/HIDE_SUBMERSION_FOG/UNLOADED_CHUNKS=false` 受信＋分離カメラ視点描画確認（`05-freecam-active-64m-policy.png`）。
     - `NotEnoughGlints`: `[NotEnoughGlints] Skipping resource pack for fugubot1 (Fabric NotEnoughGlints mod detected)` による独自 RP 自動スキップ、鍛冶台ネザースター虹色合成ロック（`07-smithing-rainbow-locked.png`）、青緑染料グリント合成プレビュー（`08-smithing-cyan-glint-preview.png`）、両手シアン＆虹色（`electric_diamond_sword`）輝き同時描画（`09-colored-and-rainbow-glint-inhand.png`）、ガラス板解除レシピ確認。

### 3.3 `slot-2` SHA-256 完全復元とリース解放

- `slot-2\plugins`: バックアップ **421 ファイル** → 復元後 `filesVerified=421`, `extraFiles=0`, `state="restored"`（小文字 `plugins/better-boat-movement/` 一時配置分も含め完全消去・バイト一致復元）。
- 外部台帳 `%LOCALAPPDATA%\fugu-core-ledger\slot-2\restore-ledger.jsonl`（`sha256=0cd85d1059bfcaba634c6d2690f0e0dd3b5782759d64828955757f5c92c30d6a`）および `server.properties` / `ops.json` / `plugins/FuguCore/config.yml` すべて SHA-256 バイト一致復元済み。
- `lease-133f6ca177d9` 解放済み。

---

## 4. Visual QA および独立パトロール 4 体結果

| 区分 | モデル / セッション | 担当範囲 | 判定 | 指摘集計 |
|---|---|---|---|---|
| **Visual QA** | `gemini-4-neon` (`c950998b-cbb7-4f74-8437-ce303cdbf2a0`) | 実機 OpenGL スクリーンショット 12 枚（`run-1` 全 9 枚＋`run-2` `02`/`04`/`09`）目視検査 | **PASS** (12/12) | **P0=0 / P1=0 / P2=0** |
| **Patrol #1** | `opencode-go/muse-ember-1.1#max` (`ses_d6cf700c2ffeXsIe10jkljp6Hq`) | 保護境界・所有権・Gate 0 設定シード 5 ファイル・`test-b243d1-configs.ps1` | **PASS** | **P0=0 / P1=0** / P2=5 |
| **Patrol #2** | `opencode-go/muse-ember-1.1#max` (`ses_d6cf700c1ffeYPyXKxB5MycRko`) | `verify-b243d1-client-mods.ps1` 安全ガード・11 JAR ピン/静的検証・リース解放・SHA-256 復元 | **PASS** | **P0=0 / P1=0** / P2=4 |
| **Patrol #3** | `opencode-go/muse-ember-1.1#max` (`ses_d6cf700baffe61ulyDR9FEZXHb`) | `b243d1-probe` 隔離注入・Loader `0.19.5` 整合・ランタイム断定・クライアントログ | **PASS** | **P0=0 / P1=0** / P2=4 |
| **Patrol #4** | `opencode-go/subq-savant-1.4-free#max` (`ses_d6cf3f3f7ffeb9p3nb0yqSvPy4`) | 異種モデル E2E 証跡監査（Paper 2 連続・実機 2 連続・Companion ゲート・2048LV PDC・JSON 15 件 BOM 0・PNG 18 枚） | **PASS** | **P0=0 / P1=0** / P2=3 |

---

## 5. 未検証・後続ゲート引き継ぎ事項（明記）

- **ユーザー実機最終目視・手触り確認**: 実クライアントでの体感 FPS・ランタン揺れ/ボート段差/Freecam 操作感の最終確認はユーザー担当。
- **精錬上位ボス残滓による虹色グリント合成 Java 実装**: バニラ `nether_star` 虹色レシピ封鎖および `electric_*` 描画互換は本 split で検証完了。最上位精錬ボス残滓（`ashvald_refined` / `void_sovereign_refined`）を素材とする `BossSoulbindGuardListener` 鍛冶台特例＋`PrepareSmithingEvent` PDC 照合は他稼働レーン統合後の後続 Java バッチで実装。
- **`Desktop\26.2 beta` 横断統合**: 後続 `B-243d-2`（Voxy 互換確認＋β統合パック）で `plugins/better-boat-movement/better-boat-movement.json` 実パス配置を含めて統合。
- **本番配布 `distribution/client-installer/pins.json` 更新（Fabric Loader `>=0.19.5` 引き上げ含む）および本番サーバー（`Desktop\26.2 - コピー`）配備**: `B-092` 別承認ゲートまで未実施。
