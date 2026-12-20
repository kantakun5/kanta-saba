# Batch B-243d-1: クライアント Fabric 26.2 基盤（Sodium/YACL/Kotlin）＋ サーバー連携4ペア実機検証

- **状態**: `CLOSED PASS（2026-12-20 検証完了・独立パトロール4体＋Visual QA合格・main統合 a28f8c6c）`
- **作成日**: 2026-12-20
- **対象 split ID**: `B-243d-1`
- **親計画 / 関連分割**:
  - 親計画: [B-243C-EXTRA-OVERVIEW](./B-243C-EXTRA-OVERVIEW.md)
  - β統合の先例: [B-243c-6](./B-243C-6-BETA-UNIFICATION-AND-CLOSEOUT.md)
  - 前提分割: `B-243c-e0`（完了後に着手）。後続: `B-243d-2`（Voxy は本 split の `Sodium 0.9.4` 互換合格後に着手）
- **作業ブランチ / worktree**: `feat/b243d-1-client-fabric-core-and-pairs` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\wt-b243d-1-client-fabric-core`（レーン登録 `distribution,docs` / Batch `B-243d-1`。他稼働レーン `B-304` が `fugu-companion-fabric` を担当中のため、`fugu-companion-fabric` ソース・`build.gradle.kts`・常設 `run-bot` は一切変更せず一時 argfile＋`-Dfabric.addMods` で隔離検証を実施）
- **担当モジュール**: `distribution`（クライアント Mod ピンマニフェスト・β配備への Paper 4 JAR 統合準備）／`fugu-companion-fabric`（隔離実クライアント互換検証のみ。本番配布設定は変更しない）／`docs`（本計画書・監査記録のみ。作業枝では `STATUS.md` / `NEXT-CONTEXT.md` を編集しない）
- **保護境界**: 本番 `Desktop\26.2 - コピー`・検証 `slot-1`・**本番配布 `distribution/client-installer/pins.json`**・`distribution/artifacts.lock.json`・`distribution/scripts/stage-prod-26.2.ps1`・先行確定済み `distribution/manifests/b243c-external-plugins.json` 未接触・秘密情報（`secrets/`・API キー・webhook URL・`ai-worker/` 実秘密）・人OP名5名には一切未接触・非出力とする。ボットは `fugubot1`〜`fugubot3` のみ使用し、人OP名5名はテストに使わない。作業ブランチ上では `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない（`main` 統合時にのみ更新する）。

---

## 1. 背景とゴール / 非ゴール

### 背景

- Fugu Companion は Fabric 26.2（`fugu-companion-fabric/build.gradle.kts`: Fabric Loader `0.19.3` = `net.fabricmc:fabric-loader:0.19.3`、Fabric API `0.156.0+26.2` = `net.fabricmc.fabric-api:fabric-api:0.156.0+26.2`、Minecraft `26.2`、Loom `1.17.19`）を基盤とし、実クライアント検証は `runClientBot`（`clientBot` sourceSet・`loom.runs.clientBot` = `--username <user>` / `--quickPlayMultiplayer <host:port>`）および `writeClientBotLaunchSpec`（共通 JVM 引数・classpath・mainClass・MC 引数を `clientbot-launch-spec.json` / `clientbot-launch-spec.argfile` へ書き出し、`java @argfile` 直起動を可能にするタスク）で実行する導線を持つ。
- 本 split では、その基盤の上に軽量化レンダラ `Sodium` と設定UI基盤 `YetAnotherConfigLib (YACL)`／`Fabric Language Kotlin` を入れ、サーバー連携機能4ペア（ランタン揺れ／ボート操作／公平フリーカメラ／エンチャント輝き着色）を実機で検証する。後続の超遠景 `Voxy`（`B-243d-2`）は `Sodium` 必須依存のため、本 split の互換合格が前提になる。

### ゴール

1. クライアント Fabric 26.2 Mod 7本＋対になるサーバー Paper 26.2 JAR 4本＝**計11 JAR**を Modrinth API 2026-12-20 実測ピンで厳格検証する（下記 §2）。
2. `pins.json` 非接触の隔離実クライアント検証で、Sodium × FuguCompanion の OpenGL／Mixin 互換と4ペア機能の実機動作を確認する（§4）。
3. Paper 側は静的検証＋`slot-2` ライブ検証で4プラグインの有効化・設定シードを確認し、本番配布には一切触れず β 環境までの配備に留める。

### 非ゴール

- 本番サーバー（`Desktop\26.2 - コピー`）・**本番配布 `distribution/client-installer/pins.json`**・`artifacts.lock.json`・`stage-prod-26.2.ps1` への変更や本番配備（`B-092` ゲート。別承認まで実施しない）。
- Gate 0 未確認項目（Freecam ポリシー数値・ボート段差高さ・グリント合成コスト・配布区分等）の勝手な確定。
- 実クライアント最終目視合格の代替主張（手触り・最終目視はユーザー担当）。

---

## 2. 対象アーティファクト（計11 JAR）

サイズはバイト数、SHA-512 は先頭16桁（検証時はマニフェストのフル値で照合する）。

- ピン責務: マニフェスト（`b243d-client-mods.json` / `b243c-extra-plugins.json`）へのピン記録は `B-243c-e0` が単独オーナーとして完了済みとし、`B-243d-1` はマニフェストを編集せずピン検証（`-VerifyOnly`）のみ行う。

### 2.1 クライアント Fabric 26.2 Mod 7本（`distribution/manifests/b243d-client-mods.json`）

| # | 名前 | proj | verId | バージョン | ファイル名 | サイズ | SHA-512先頭 | 役割 |
|---|---|---|---|---|---|---|---|---|
| 1 | Sodium | `AANobbMI` | `ptevCkYt` | `mc26.2-0.9.4-fabric` | `sodium-fabric-0.9.4+mc26.2.jar` | 1,919,209 B | `2785909f8c834ea8` | FPS軽量化レンダラ＆後続 `Voxy` 必須依存 |
| 2 | YetAnotherConfigLib (YACL) | `1eAoo2KR` | `xfGPVxlw` | `3.9.12+26.2-fabric` | `yet_another_config_lib_v3-3.9.12+26.2-fabric.jar` | 1,127,050 B | `9c6681d945cd64d6` | `Better Boat Movement` 必須依存（設定UI基盤） |
| 3 | Fabric Language Kotlin | `Ha28R6CL` | `5gm6MHc3` | `1.14.4+kotlin.2.5.0` | `fabric-language-kotlin-1.14.4+kotlin.2.5.0.jar` | 8,344,584 B | `abba59557a24f1a8` | `Better Boat Movement` 必須依存（言語ランタイム） |
| 4 | Swinging Lanterns (Fabric) | `3IOcW74j` | `amQceaOR` | `26.2-2.1.3` | `swinginglanterns-fabric-26.2-2.1.3.jar` | 1,932,263 B | `c505b652a46252c4` | ランタン・鎖の風揺れ＆物理描画 |
| 5 | Better Boat Movement (Fabric) | `wTfH1dkt` | `YP8ImbNX` | `3.2.0-26.1+fabric` | `better-boat-movement-3.2.0-26.1+fabric.jar` | 381,075 B | `476a35f7e41e0179` | 手動ボートジャンプキー連携（要 YACL＋Kotlin） |
| 6 | Freecam (Fair Play) (Fabric) | `tWqI1yhH` | `tW7bXP7o` | `2.0.0` | `legacyfreecam-fabric-2.0.0+mc26.2.jar` | 1,632,594 B | `467190a17547aa46` | 公平フリーカメラ（非制限版 `Freecam` `XeEZ3fK2` とは incompatible） |
| 7 | NotEnoughGlints (Fabric) | `RRCbhkMA` | `NwmPfQRN` | `1.5.5+Fabric+mod` | `NotEnoughGlints-1.5.5-mc26.2-Fabric.jar` | 1,937,452 B | `358e0c7c0bb4abc3` | 16色/虹色エンチャント輝き描画 |

- 依存関係: `Better Boat Movement` は `YACL`＋`Fabric Language Kotlin` 必須。`Sodium` は `B-243d-2` の `Voxy` 必須依存。`Freecam (Fair Play)` は非制限版 `Freecam`（proj `XeEZ3fK2`）とは incompatible のため、両者の同時同梱はしない。
- 既存基盤との整合: `FuguCompanion` は Fabric Loader `0.19.3`／Fabric API `0.156.0+26.2` 上で動作する（`fugu-companion-fabric/build.gradle.kts`）。検証時はこの基盤へ上記7 JAR を一時追加する（恒常同梱は Gate 0 の G0-4 確認後）。

### 2.2 対になるサーバー Paper 26.2 JAR 4本（`distribution/manifests/b243c-extra-plugins.json` split=`B-243d-1`）

| # | 名前 | proj | verId | バージョン | ファイル名 | サイズ | SHA-512先頭 | 役割 |
|---|---|---|---|---|---|---|---|---|
| 1 | Swinging Lanterns (Paper) | `3IOcW74j` | `F5D4RTtN` | `1.0.1` | `swinginglanterns-paper-1.0.1.jar` | 26,111 B | `eab7e0c858233df4` | 物理リアクションマルチ同期 |
| 2 | Better Boat Movement (Paper) | `wTfH1dkt` | `SG1DyMJk` | `3.2.0-26.1+paper` | `better-boat-movement-3.2.0-26.1+paper.jar` | 92,780 B | `584146b828e810e8` | ボート自動段差越え＆ジャンプ制御 |
| 3 | Freecam (Fair Play) (Paper) | `tWqI1yhH` | `gH2NxG51` | `2.0.0` | `legacyfreecam-paper-2.0.0.jar` | 64,487 B | `4666a5431194bb7b` | クライアントへの公平ルール強制ロック |
| 4 | NotEnoughGlints (Paper) | `RRCbhkMA` | `516CHVfU` | `1.5.51+ServerPlugin` | `NotEnoughGlints-1.5.51-mc26.2-Paper.jar` | 22,125 B | `7db6e34139331af9` | 鍛冶台着色/虹色/解除レシピ提供 |

---

## 3. Gate 0: 着手時ユーザー確認必須項目（いまの値 / 推奨案 / 理由）

数値・仕様は勝手に確定しない。着手前に下記を確認し、合意値を本計画書へ記録する。

| ID | 項目 | いまの値 | 推奨案 | 理由 |
|---|---|---|---|---|
| G0-1 | `Freecam (Fair Play)` サーバー強制ポリシー（壁貫通禁止・洞窟透視禁止・フリーカム中操作禁止・最大移動半径・レイド/ハント戦闘中の禁止可否） | 未定（プラグイン既定値の要確認） | 壁貫通禁止・洞窟透視禁止・フリーカム中操作禁止を有効化し、最大移動半径は 32〜64m の範囲で合意値を設定。レイド/ハント戦闘中の使用可否は合意後に固定する | 公平性をサーバー側で強制ロックできるのが本ペアの存在意義のため。半径・戦闘中可否はゲームバランスに直結するので推奨案のまま確定せず確認する |
| G0-2 | `Better Boat Movement` 段差越え高さ・手動ジャンプ許可範囲 | 未定（プラグイン既定値の要確認） | 通常の水陸段差 1.0 ブロック自動越え＋手動ジャンプ ON を基準案とし、ミニゲーム/特定ワールドでの制限有無を確認する | 段差越え・ジャンプは移動性能そのもののため、高さと制限範囲を先に合意しないとコース設計・競技公平性がぶれる |
| G0-3 | `NotEnoughGlints` リソースパック配信方針、および虹色グリント合成コストの経済妥当性 | 未定（Paper 側 RP 配信はプラグイン既定に従う状態） | 全員 Fabric Mod 同梱前提なら Paper 側独自シェーダRP配信は OFF にし、`B-219` の `FuguUnifiedPack.zip` と競合ゼロにする。合成コストは既定のネザースターを基準に経済妥当性を確認する | Paper 側 RP を併用すると `FuguUnifiedPack.zip` とシェーダが競合し描画事故源になるため。ネザースター消費は既存経済（拡張耐久・2048LV）へ影響するため確認する |
| G0-4 | クライアント配布区分（`FuguClientInstaller` 標準同梱にするかオプション枠にするか） | 未定（**本番 `pins.json` 更新自体は `B-092` 別承認まで非実施**） | `B-243d-1` 対象の `Sodium`＋機能 4 Mod（5本目の `Voxy` は `B-243d-2` Gate 0 で別途判定）を `FuguClientInstaller` 全員標準同梱候補とし、本 split では隔離検証のみ実施。標準同梱/オプション枠の最終区分は G0-4 合意後に固定する | 配布区分は友達に見える仕様変更であり、本番 `pins.json` 反映は別ゲートのため。検証結果（FPS改善幅・互換性）を見てから区分を決めるのが安全なため |

### 3.1 Gate 0 合意確定値（2026-12-20 ユーザー確認済み）

- **G0-1**: `LegacyFreecam/policy.properties` — 実JAR既定値: プラグイン既定値を合意確定値で上書きシードする。合意確定値: 「半径64m・三脚カメラ許可」。設定ファイルと補足: `max-distance=64.0`、`max-speed=2.0`、`tripod=true`（建築定点撮影許可）、`player-control=false`、`disable-on-damage=true`、壁貫通・透視・操作系（`noclip` / `interaction` / `full-bright` / `hide-submersion-fog` / `ignore-transparent` / `ignore-openable` / `ignore-custom` / `unloaded-chunks`）すべて `false`。戦闘中は被弾即解除＋64m制限＋本体移動禁止で保護する（ワールド完全禁止が必要になった場合は LP コンテキストまたは別バッチ扱い）。
- **G0-2**: `BetterBoatMovement/better-boat-movement.json` — 実JAR既定値: Konfig v6 等の旧形式ではなく v7 ラッパー形式が必須。合意確定値: 「控えめ案: 段差0.6＋ジャンプON」。設定ファイルと補足: Konfig v7 形式、`stepHeight=0.6`（ハーフ段差のみ自動越え・1ブロックは手動ジャンプ）、`allowJumpKeybind=true`（倍率 `1.2`・接地/水面のみ `true`）。※実 JAR `PaperEntrypoint.onLoad()` は `plugins/better-boat-movement/better-boat-movement.json`（ハイフン小文字ディレクトリ）を参照するため、ステージ標準パス `B-243d-1/BetterBoatMovement/better-boat-movement.json` を正本としつつ、実クライアント検証時および後続 `B-243d-2` β統合時は `plugins/better-boat-movement/better-boat-movement.json` へ配置する。
- **G0-3**: `NotEnoughGlints/config.yml`＋`not_enough_glints_datapack-custom.zip` — 実JAR既定値: Paper 側 RP 自動配信 ON・ネザースター虹色合成レシピ有効。合意確定値: 「既存の精錬上位ボス残滓（灰燼/虚核）＋今封鎖」。設定ファイルと補足: `auto-select-packs: false`、`skip-if-fabric-mod: true`、`required: false` で独自RP競合ゼロ＆非Mod 2-Bot切断ゼロとし、`not_enough_glints_datapack-custom.zip` は Modrinth 公式 `NotEnoughGlintsData-1.5.5-mc26.1-26.2.zip`（`sha512=cb3a360ac64f2f835c0c59a42cab466b50ad427f2ca266a613c9917abf13f472ae35b2703bb6780b46f4fbe8846942e3fc80f0d4d7c16957be88e23655ec3519`）から `electric_*.json` 160件と `trim_materials.json` の `minecraft:nether_star` を除外し、16色染料＋ガラス板解除のみ開放してバニラ虹色合成を封鎖する。虹色グリント合成素材は既存の最上位精錬ボス残滓（`精錬・灰燼の残滓` `ashvald_refined` ／ `精錬・虚核の残滓` `void_sovereign_refined`）と確定し、他稼働レーン（`B-304` / `B-305`）統合後の後続 Java バッチで `BossSoulbindGuardListener` 鍛冶台特例＋`PrepareSmithingEvent` PDC 照合を実装する（本 split では封鎖確認および `electric_*` 虹色描画互換のみ検証）。
- **G0-4**: クライアント配布区分 — 実JAR既定値: なし（配布区分は Fugu 側ポリシー）。合意確定値: `B-243d-1` の 7 Mod を `FuguClientInstaller` 全員標準同梱候補とする（本番 `pins.json` 更新は `B-092` 別承認まで非実施）。設定ファイルと補足: `e0` 静的検証注記の `fabric-language-kotlin-1.14.4+kotlin.2.5.0.jar`（`fabricloader>=0.19.5` 宣言、現行 `fugu-companion-fabric/build.gradle.kts` は `0.19.3`）は、本 split ではソース非変更の一時 argfile クラスパス差し替え（`fabric-loader-0.19.5.jar`）＋`-Dfabric.addMods` で実機互換を確認し、`B-092` 標準同梱時の Loader `>=0.19.5` 更新要件として記録する。
- **SwingingLanterns 既定シード**: `SwingingLanterns/config.yml` — `lanterns: true`、`ring: true`、`pass-through: true`、`debug: false`（マルチ同期・通り抜け ON、デバッグログ OFF で固定）。

---

## 4. 隔離実クライアント検証設計（`pins.json` 非接触）

### 4.1 隔離起動の方式

- `distribution/client-installer/pins.json` やリポジトリ常設 `run-bot/mods/` は変更しない。
- 隔離 Mod 注入経路（第一候補として固定）: `:fugu-companion-fabric:writeClientBotLaunchSpec` が生成する launch spec から組み立てる `clientbot-client.argfile` の JVM 引数へ `-Dfabric.addMods=<tempModsDir>`（ASCII 一時パス）を付与して `real-client-test.ps1`（`slot-2` 動的ポート＋`verify-server,gui-client` 同時リース）で起動する。対象スロットは `slot-2` のみとし、`slot-1` は使わない。

### 4.2 `Sodium 0.9.4` × `FuguCompanion` 重点互換チェック

1. **起動・認証**: Mixin ロード競合・クラッシュ 0 件、Configuration-phase Companion hello 認証通過（Companion 必須参加の判定をすり抜けずにワールド入場できること）。
2. **描画回帰**: `/menu` 石造り GUI・主要 Companion Screen・HUD ゲート（`B-296`）・ミニマップ HUD（`B-242`）・絵文字描画（`B-168`）・3Dカスタムモデル（`FuguUnifiedPack.zip` 料理/家具/魚）の OpenGL 描画崩れゼロ（スクリーンショット証跡で確認する）。
3. **データ非破壊**: `NotEnoughGlints` 鍛冶台着色後も `FuguEnchantBridge` 2048LV `fugu:enchant_true_*` PDC・拡張耐久が破壊されないこと。
4. **4ペア機能**: `Swinging Lanterns` 設置描画、`Better Boat Movement` 段差越え、`Freecam` ポリシー受信（G0-1 合意値の強制ロック）、`NotEnoughGlints` 着色/虹色/解除レシピの実機動作を確認する。

### 4.3 サーバー側手順（概要）

1. 11 JAR ピン検証（マニフェスト（`b243d-client-mods.json` / `b243c-extra-plugins.json`）へのピン記録は `B-243c-e0` が単独オーナーとして完了済みのためマニフェストを編集せず `-VerifyOnly` のみ行う。Fabric 7本は SHA-256 検証用一時展開、Paper 4本は `b243c-extra-plugins.json` split=`B-243d-1` のサイズ/SHA-256/SHA-512 厳格検証）。
2. Paper 側静的検証（設定シード・構文チェック）。
3. `slot-2`＋`gui-client` 実クライアント2回連続 PASS（予約キュー経由・`verify-server,gui-client` 同時リース）。終了後はスロット SHA-256 完全復元・リース解放。
4. Visual QA（画像入力対応モデル `gemini-4-neon`）でスクリーンショット目視合格、`fuguErrors=0` を確認する。

---

## 5. 完了条件

- [x] Gate 0（G0-1〜G0-4）の合意値を本計画書へ記録済み
- [x] 11 JAR（Fabric 7＋Paper 4）ピン検証 PASS（サイズ・SHA-256・SHA-512 全件一致、`B-243c-e0` 完了済みピンへの `-VerifyOnly` のみ・マニフェスト未編集）
- [x] Paper 側静的検証 PASS（および Paper 4 JAR 2-Bot ライブ検証 2 回連続 PASS）
- [x] `slot-2`＋`gui-client` 実クライアント2回連続 PASS（OpenGL スクリーンショット証跡 9枚×2走＝18枚＋`fuguErrors=0`＋スロット SHA-256 完全復元・リース解放 `lease-133f6ca177d9`）
- [x] Sodium × FuguCompanion 重点互換チェック4項目（Mixin/認証＋Loader `0.19.5` 整合・描画回帰・2048LV PDC非破壊・4ペア機能）全 PASS
- [x] Visual QA（`gemini-4-neon`）PASS（12/12 PASS、`P0=0 / P1=0 / P2=0`）
- [x] 独立パトロール4体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1（Read-Only・新規セッション））`P0=0 / P1=0` 合格
- [x] 監査記録作成（[2026-12-20-B-243d-1-verification.md](../audits/2026-12-20-B-243d-1-verification.md)・証跡 [2026-12-20-B-243d-1-evidence](../audits/2026-12-20-B-243d-1-evidence/)）・本計画書 `CLOSED PASS` 化・`main` 統合（統合時のみ `STATUS.md` / `NEXT-CONTEXT.md` へ反映）
- **未検証明記**: 実クライアントでの最終目視確認・手触り確認（ユーザー担当）、本番配布 `distribution/client-installer/pins.json` への反映（`B-092` 別承認，本 split では未実施）、本番サーバー（`Desktop\26.2 - コピー`）への配備
