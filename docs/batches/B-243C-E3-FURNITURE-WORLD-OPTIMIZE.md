# Batch B-243c-e3: 追加外部 Paper 26.2 プラグイン 分割3 — 3D家具・構造物生成・省エネ＆最適化8本

- **状態**: `CLOSED PASS`（2026-12-20 Gate 0 全6項目ユーザー確定・設定19ファイル＋自己テスト86/86 PASS・`fugu-mob-bridge` 反射保護ガード＋単体テスト111件 PASS・`slot-2` 2連続ライブ PASS・`0.0.0.0` 新規外部ポート露出0件・Paper `pause-when-empty-seconds=60` ＆反射ガード隔離実機プローブ PASS・独立パトロール4体 P0=0/P1=0 合格・監査記録 [2026-12-20-B-243c-e3-verification](../audits/2026-12-20-B-243c-e3-verification.md)）
- **作成日**: 2026-12-20
- **親計画 / 共通基盤**: [B-243C-EXTRA-OVERVIEW](./B-243C-EXTRA-OVERVIEW.md)
- **対象 split ID**: **`B-243c-e3`**（分割3の8件＋`runtimeSupportArtifacts` `ExecutableItems 7.26.12.8` 1件、`Slumber` は `stageDisabled: true`）
- **作業ブランチ / worktree / レーン**: `feat/b243c-e3-furniture-world-optimize` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\wt-b243c-e3-furniture-world-optimize` / `ses_d6da3225dffeENXa9EBKwXpviD`（`fugu-mob-bridge,distribution,docs` — `fugu-coord.ps1 status` で全稼働レーンとの Java モジュール重複 0 を確認済み）
- **担当モジュール**: `distribution`（ピン検証 `-VerifyOnly`・`distribution/configs/b243c-extra/B-243c-e3/` 隔離設定シード・設定自己テスト `test-b243c-e3-configs.ps1`・検証実行）／`fugu-mob-bridge`（反射連携保護ガード `dev.fugu.mob.b243ce3.*`＋単体テスト・外部JARコンパイル依存0）／`docs`（監査記録・計画 CLOSED 化）
- **保護境界**: 本番（`26.2 - コピー`）・`slot-1`・`pins.json`・`artifacts.lock.json`・`stage-prod-26.2.ps1`・既存 `b243c-external-plugins.json`・秘密情報（`secrets/`・`*.secret`・API キー・webhook URL・`ai-worker/`）・人 OP 名5名は未接触・非出力。ボットは `fugubot1`〜`fugubot3` のみ（人間OP名5名不使用）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない（作業枝非編集）。全39アーティファクトのピン固定は **`B-243c-e0` が単独オーナーとして一括完了** する契約であり、`B-243c-e3` は **新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**ため、各自専用の設定ディレクトリ `distribution/configs/b243c-extra/<split>/`（またはプラグイン名別非重複サブフォルダ）のみを追加することで、別セッション並列時の `distribution` ファイル競合をゼロにする。

## 1. 対象8 JAR（Modrinth API 2026-12-20 実測値）

| # | pluginName | proj | verId | バージョン | ファイル | サイズ | sha512 先頭 | 概要 |
|---:|---|---|---|---|---|---:|---|---|
| 1 | SCore | `ZfcV7L06` | `ufYgQ07o` | `5.26.12.8` | `SCore-5.26.12.8.jar` | `4,526,623 B` | `646318807ce477dd` | `MyFurniture` 必須依存 |
| 2 | MyFurniture | `5bB2tTKm` | `E4ajjto6` | `1.26.12.8` | `MyFurniture-1.26.12.8.jar` | `467,506 B` | `510198e1ea1b3ecd` | 既製3D家具・座り・収納・Blockbench取込 |
| 3 | BetterStructures | `KYXglN2M` | `YSf9epa7` | `2.7.17` | `BetterStructures.jar` | `5,060,230 B` | `1ebe7363fc18645e` | 新規チャンク構造物・ダンジョン生成 |
| 4 | Slumber *(stageDisabled)* | `ksm6XRZ9` | `8VNqZydR` | `mc26.2-2.0.0` | `Slumber-2.0.0.jar` | `20,362 B` | `cd18a78c42bc9f3b` | 実JAR検査で0バイト `paper-plugin.yml`（Ignite Mixin Mod）と判明（2026-12-20 ユーザー確認済み）：ピン検証台帳は保持しつつ `stageDisabled: true` で `plugins/` 非投入とし、本分割では Paper 26.2 標準 `pause-when-empty-seconds` を検証 |
| 5 | AntiRedstoneClock-Remastered | `UWh9tyEa` | `3knc490n` | `2.10.1` | `AntiRedstoneClock-Remastered-2.10.1.jar` | `9,537,492 B` | `07b993f7d9ebe81d` | 高速赤石クロック検知・停止 |
| 6 | StackMob | `EqaioisK` | `AwpJJPq0` | `5.10.9` | `StackMob-5.10.9.jar` | `228,456 B` | `cd76b087c5431f5b` | モブ合体＆過密軽減 |
| 7 | UltraChunkCollector | `H782T6vt` | `wRqm0lZH` | `3.0.0` | `UltraChunkCollector-3.0.0-Free.jar` | `124,364 B` | `b500cfcf6a8d11d1` | チャンク自動回収ホッパー |
| 8 | ClearLaggEnhanced | `KAaZvh09` | `L0SzOOPd` | `26.12.0` | `ClearLaggEnhanced-26.12.0.jar` | `730,062 B` | `03d7a2e351cb5042` | ドロップ掃除・エンティティ過密対策 |

- **追加 `runtimeSupportArtifacts`（2026-12-20 `B-243c-e0` 実JAR検査・ユーザー確認済み）**: `MyFurniture-1.26.12.8.jar` の `plugin.yml` に必須依存 `depend: [ExecutableItems]` があるため、無料版 `ExecutableItems 7.26.12.8`（Modrinth proj `g8Zwnnmn`, verId `ckmYYIBv`, `ExecutableItems-7.26.12.8.jar`, `923,977 B`, sha512 先頭 `bf5e1e84a631e5d2`）を `b243c-extra-plugins.json` の `runtimeSupportArtifacts` にピン固定済み（`MyFurniture` 選択時に同時検証・ステージ）。また `BetterStructures` の `depend: [WorldEdit]` は先行確定済み `b243c-external-plugins.json` の `WorldEdit` で充足する。

## 2. ゴール / 非ゴール

- **ゴール**:
  1. 対象8本（`SCore` 必須依存含む）は `B-243c-e0` 固定済みピンの `-VerifyOnly` 検証（マニフェスト編集禁止）で確認し、設定シードを確定配置する。
  2. Fugu 絶対保護ガード（下記 §4）を設定および必要に応じた Fugu Java 側ガード＋単体テストで担保し、スタック合体・掃除削除・ポート公開を防止する。
  3. `B-243c-e0` 固定済みピンの `-VerifyOnly` 検証（マニフェスト編集禁止）でピン 8/8 を確認し、静的検証 → `slot-2` 予約キュー経由（新規チャンク構造物生成副作用を残さないよう完全バックアップ＋SHA-256復元または一時コピー併用）で 2 回連続ライブ PASS → 独立パトロール4体 `P0=0/P1=0` → 監査記録・`CLOSED PASS`・`main` 統合。
- **非ゴール**: 他分割（`B-243c-e0` / `e1` / `e2` / `e4` 等）、本番配備、`stage-prod-26.2.ps1` や既存 `b243c-external-plugins.json` の編集、ユーザー実機目視の代替主張。

## 3. Gate 0: 着手時ユーザー確認必須項目（2026-12-20 全6項目ユーザー確認・確定値）

着手前に全6項目（`G0-1`〜`G0-6`）を「いまの値（JAR既定／現行 `server.properties`）/ 案 / 理由」付きでユーザー確認し、以下の通り確定した。

| ID | 項目 | いまの値（JAR既定／現行設定） | ユーザー確定値（2026-12-20 合意） | 理由 |
|---|---|---|---|---|
| G0-1 | `MyFurniture`（＋`SCore` / `ExecutableItems`）RP配信方式＋家具入手経路 | `MyFurniture` 既定 `selfHostPack: true` / `texturesPackRequired: true`（`SCore` Netty HTTP配信＋`screens.enabled: true`）、`/mf give` 等は `default: op`（一般クラフト無し） | **`B-219` `FuguUnifiedPack.zip` 統合前提＋ショップ／運営配布のみ**: `MyFurniture` / `ExecutableItems` とも `selfHostPack: false`・`texturesPackUrl: ""`・`texturesPackRequired: false`（`ExecutableItems` `enableTexturesPack: false`、`disableTestItems: true`、`config_12_04_2024: true`）、`SCore` `screens.enabled: false`・`hub.remote-catalog: false`。有効ワールドは `whitelistedWorlds: [world, world_nether, world_the_end]`（専用ワールド除外）。一般 `/mf`・`/ei` 非開放 | 個別HTTP配信・トンネル越しRP取得失敗・シェーダー競合・ポート露出を根絶し、統合RPと経済導線に一本化 |
| G0-2 | `BetterStructures` 生成対象ワールドと宝箱戦利品 | `ValidWorlds.yml` 既定 `New worlds spawn structures: true`（全ワールド自動有効）、戦利品はダイヤ装備一式・ネザライト装備一式・エリトラ・不死のトーテム・エンチャ金リンゴ等を含む既定テーブル | **通常3ワールド限定＋戦利品抑制**: `ValidWorlds.yml` で `New worlds spawn structures: false`、`world` / `world_nether` / `world_the_end` のみ `true`、`fugu_raid` / `fugu_hunt_arena` / `fugu_lounge` は `false` 完全除外（スポーン保護 `spawnProtectionRadius: 128`、管理者チャット通知OFF）。全5トレジャー設定（地上・地下・ネザー・エンド・樽食料）からダイヤ装備一式・ネザライト装備/塊/残骸・ダイヤ塊・エリトラ・トーテム・エンチャ金リンゴを除外し、鉄〜鎖装備・冒険資材・少量原石/ダイヤ素材（epic低重み1〜2個）へ抑制 | 専用アリーナ・ラウンジ汚染防止と Fugu 経済・鍛冶・ボス報酬の価値保護 |
| G0-3 | Paper 標準 `pause-when-empty-seconds` 無人休止待機秒数（`Slumber` 代替） | 現行 `slot-2` `server.properties` は `-1`（無効、Paper 26.2 公式既定は `60` 秒）。`Slumber 2.0.0` は Ignite Mixin Mod のため `stageDisabled: true` | **`60` 秒で無人休止**: `pause-when-empty-seconds=60` シード確定（無人60秒で tick 休止・接続時即復帰。無人休止中は `FuelChunkLoader` も凍結し、1人以上ログイン中のみ稼働） | Paper 26.2 標準既定と一致し、無人時の省エネとログイン中ローダー稼働方針を両立 |
| G0-4 | `StackMob` 合体対象・最大スタック数・報酬扱い | `max-size: 30`、閾値 `5` 体、`reason-blacklist: [SHOULDER_ENTITY, NATURAL]`、`death: STEP(1〜5体)`、`drops.enabled: true`、`experience.enabled: true`、`hooks.jobs.mode: PREVENT` | **一般モブのみ最大 `16` 体・`SINGLE`（1体ずつ撃破）**: `stack.max-size: 16`、`worlds-blacklist: [world, world_nether, world_the_end]`＋`worlds-blacklist-invert: true`、`reason-blacklist: [NATURAL, SPAWNER, BREEDING, EGG, DISPENSE_EGG]`＋`reason-blacklist-invert: true`（`CUSTOM`/`COMMAND`/`SPAWNER_EGG` 等を完全除外）、村人/行商人/ボス/水生魚/ペット種族/防具立て等を `types-blacklist` 除外、`death.SINGLE.priority: 1`・`drops.enabled: false`・`experience.enabled: false`・`hooks.jobs.mode: IGNORE`（1体ずつ通常撃破で倍率バグ0） | トラップ・牧場の過密軽減とドロップ／Jobs／FuguLife XP インフレ防止の両立 |
| G0-5 | `ClearLaggEnhanced` 地上アイテム定期削除の ON/OFF・周期・除外品 | `entity-clearing: true`（`300` 秒周期、除外 `NETHERITE_INGOT` のみ）、`spawner-limiter: true`（1.5倍遅延）、`misc-entity-limiter` 周期スイープ `100` tick・`MINECART: 5` | **地上アイテム定期掃除 OFF（`entity-clearing: false`）**: バニラ5分デスポーンに委ね、`spawner-limiter: false`、`chunk-finder: true`・`performance: true`（診断利用）、`misc-entity-limiter` は `sweep.interval-ticks: 0`（既存エンティティ削除スイープ無効）・`ARMOR_STAND: -1`・`MINECART: -1`（8両連結列車保護）・通常3界限定、`mob-limiter` は種別上限OFF・スポナー無視・チャンク上限 `80`（JAR 26.12.0 スキーマに `worlds` キーがないため全チャンク共通で `FuguMobBridge` `EntityProtection.countsTowardsMobLimits=false` により全保護個体をカウント除外）＋万一のモジュール有効化に備え `entity-clearing` 側にも `extra-protections.protected-entity-tags`・全 Display/`INTERACTION`/商人/ボス/貴重品・シュルカー保護リストを多層設定 | プレイヤー遺失リスクをゼロにしつつ診断・過密補助のみ安全利用 |
| G0-6 | `AntiRedstoneClock-Remastered` 閾値/挙動 ＆ `UltraChunkCollector` 入手/上限 | 赤石既定: `150`回/`300`tick・**`autoBreak: true`**（回路破壊＋看板設置＋ダミーDiscord webhook）・`ignoredWorlds: [world]`。回収器既定: 下 `DIAMOND_BLOCK` 必須・1チャンク1基・1人 `5` 基・`/ucc give`（OP） | **回路非破壊停止＋回収器1人上限 `2` 基**: 赤石は `autoBreak: false`・`drop: false`・`maxCount: 150` / `endDelay: 300`・`ignoredWorlds: []`（全界監視）・`notification.enabled: [console, admins]`（看板設置・ダミーDiscord OFF）。回収器は `playerHopperLimit.fixedAmount: 2`・`maxActiveHoppersPerChunk: 1`・下 `DIAMOND_BLOCK` 必須・`enabledWorlds: [world, world_nether, world_the_end]`・ショップ/運営配布のみ（`/ucc give` OP限定） | 建築回路破壊・ダミーWebhook誤送信を防ぎ、`FuelChunkLoader` と揃えた1人2基上限で負荷と経済価値を管理 |

## 4. Fugu 絶対保護ガード設計（設定シード＋`fugu-mob-bridge` 反射ガード二重防御）

- **Fugu Java モジュール並列競合防止（確認済み）**: `StackMob 5.10.9` の `config.yml` 単体では `SpawnReason.NATURAL` で自然湧き直後に昇格する イカれモブ（`fugumobbridge:crazy_mob` / `rainbow_mob` PDC保持個体）や `LevelledMobs` 異レベル個体、PDC保持エンティティのスタック除外設定が存在しないため、設定シードに加えて Java 側反射保護ガードを追加する。着手時に `fugu-coord.ps1 status` を確認し、`B-243c-e2`（`fugu-qol` 使用中）や `B-304`・`B-305` を含む全稼働レーンと重複ゼロである **`fugu-mob-bridge`**（イカれモブ／RGBモブ／`LevelledMobs` 連携の正本オーナー）を担当モジュールとして `lane-register`（`fugu-mob-bridge,distribution,docs`）に登録した。
- **二重保護アーキテクチャ（`distribution/configs/b243c-extra/B-243c-e3/` ＋ `dev.fugu.mob.b243ce3.*`）**:
  1. **設定層（`distribution/configs/b243c-extra/B-243c-e3/` 配下 8プラグイン17設定＋`pause-when-empty` シード＋手順書＝計19ファイル）**:
     - `SCore` / `MyFurniture` / `ExecutableItems`: 個別RP自動ホスト・URL・`SCore screens` を全OFF（`B-219` `FuguUnifiedPack.zip` 一本化）、`config_12_04_2024: true` 明示で旧キー変換による `whitelistedWorlds` 消失バグを防止し、通常3ワールド限定。
     - `BetterStructures`: `ValidWorlds.yml` で新規ワールド自動有効OFF＆`fugu_raid`/`fugu_hunt_arena`/`fugu_lounge` 完全除外、5トレジャーテーブルでダイヤ装備/ネザライト/エリトラ/トーテム等を抑制。
     - `StackMob`: `max-size: 16`、通常3ワールド限定（invert allowlist）、自然湧き/スポナー/繁殖のみ許可（`CUSTOM` 等完全除外）、`SINGLE` 1体撃破、村人/ボス/水生魚/ペット/防具立て除外。
     - `ClearLaggEnhanced`: `entity-clearing: false`（地上掃除OFF）・`spawner-limiter: false`・`misc-entity-limiter` 削除スイープOFF（`interval-ticks: 0`）・`MINECART: -1`・`ARMOR_STAND: -1`＋防御用ホワイトリスト完備。
     - `AntiRedstoneClock-Remastered` / `UltraChunkCollector`: `autoBreak: false`（非破壊停止・看板/Discord OFF）および1人上限 `2` 基（1チャンク1基・通常3ワールド限定）。
  2. **Java 反射ガード層（`fugu-mob-bridge`: `B243ce3EntityProtectionRules` ＋ `B243ce3ExternalPluginGuards`、外部JARコンパイル依存0）**:
     - `StackMob` 有効時に `StackSpawnEvent`・`StackMergeEvent`（`HIGHEST`）を動的フックし、**Fugu 相棒ペット（`B-201`: `fuguplayerux:pet_owner` / `Tameable`）・3D商人（`*:trader_id` / `AbstractVillager` / `!hasAI` / `invulnerable`）・ハント5ボス＆眷属（`fugu_hunt_*` / `fugurpg:*`）・レイドモブ（`fuguraid:*` / `fugu_raid`）・イカれモブ＆RGBモブ（`fugumobbridge:crazy_mob` / `rainbow_mob` / `crazy_pack_id` / glowing / customName）・`LevelledMobs` ボス個体＆異レベル間マージ（通常レベル個体は同レベル同士の合体のみ許可し `levelledmobs:level` 不一致マージを拒否）・`AxMinions`（`axminions:*`）・全 Display/Interaction/ArmorStand/水生魚/乗物/額縁** のスタック登録・合体を Fail-Closed でキャンセルする。
     - `ClearLaggEnhanced` 有効時に公式保護 SPI `ClearLaggEnhancedAPI#registerProtection` の動的 `EntityProtection` Proxy（`countsTowardsMobLimits=false`）を結線し、上記全保護エンティティ・全 `levelledmobs:*` PDC保持個体・**あらゆるカスタムPDC／カスタム名／Lore／CustomModelData／エンチャント付きドロップ `Item`・シュルカー・主要貴重素材** を自動掃除・手動 `/lagg clear`・チャンク上限カウントから保護する。
- **ポート監視＆ワールド完全復元**: ライブ検証中に新規 `0.0.0.0` 外部Web/RPポート露出が 0 件であることを実測監視し、`slot-2` の `plugins`・外部台帳・`server.properties`・`ops.json` に加え `world` ツリー全体も事前バックアップ＆SHA-256 完全復元してワールド副作用をゼロにする。

## 5. 手順

1. Gate 0（G0-1〜G0-6）をユーザー確認で確定し、本計画書へ確定値を記録する。
2. 専用 worktree 隔離＋レーン登録を行い、本計画書を `IN PROGRESS` へ更新する。設定ファイルのみでは足りず Fugu Java モジュールへ連携ガードを追加する場合は、着手時に `fugu-coord.ps1 status` で他稼働レーン（および `E2`↔`E3` 間）と対象 Java モジュールが重複しないことを確認してから `lane-register` にモジュールを追加する（重複時はユーザー事前確認または直列化）。
3. 設定シード配置＆保護検証（設定および必要に応じたガード/単体テスト）を実装する（実装係は検証を自己実施しない）。設定シードは **新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**ため、各自専用の設定ディレクトリ `distribution/configs/b243c-extra/<split>/`（またはプラグイン名別非重複サブフォルダ）のみを追加し、別セッション並列時の `distribution` ファイル競合をゼロにする。
4. `B-243c-e0` 固定済みピンの `-VerifyOnly` 検証（マニフェスト編集禁止）でピン 8/8・静的検証 PASS。
5. `slot-2` 予約リース下でステージ／実起動し（新規チャンク構造物生成副作用を残さないよう完全バックアップ＋SHA-256復元または一時コピー併用）、2 回連続ライブ PASS・SHA-256 完全復元・リース解放を確認する。
6. 独立パトロール4体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1、Read-Only・自己検証禁止）で `P0=0/P1=0` 合格。
7. 監査記録を作成し、`CLOSED PASS` 化 → `main` 統合 → リース解放・レーン完了・worktree 片付け。

## 6. 完了条件

- [x] Gate 0（G0-1〜G0-6）のユーザー確定値を記録済みである
- [x] 設定シード＆保護検証が実装され、必要な単体テスト全 PASS である（`distribution/configs/b243c-extra/B-243c-e3/` 19ファイル、`test-b243c-e3-configs.ps1` 86/86 PASS、`fugu-mob-bridge` 16 suites / 111 tests / 0 failures）
- [x] `B-243c-e0` 固定済みピンの `-VerifyOnly` 検証（マニフェスト編集禁止）でピン 8/8（＋runtimeSupport `ExecutableItems` 1件）＆静的検証 PASS である
- [x] `slot-2` 2 回連続ライブ PASS ＆ SHA-256 復元・リース解放が確認済みである（`lease-bfab7a9b0750`、`0.0.0.0` 新規外部ポート露出 0 件、隔離実機プローブで Paper `pause-when-empty-seconds=60` 無人休止＆`FuguMobBridge` 反射ガード結線無警告 PASS）
- [x] 独立パトロール4体 `P0=0/P1=0` 合格である（Patrol A `ses_d6d432d9dffeLV7cAxPrdLM3G4` / Patrol B2 `ses_d6d3cb278ffevMaaMb98z8uvCc` / Patrol C `ses_d6d3ecaa7ffe0fTM0zVUMItu2L` / Patrol D `ses_d6d2da5fbffehDBYcD1suj72XB` 全 PASS）
- [x] 監査記録・`CLOSED PASS`・`main` 統合・片付けが完了している（[2026-12-20-B-243c-e3-verification](../audits/2026-12-20-B-243c-e3-verification.md)）
- **未検証明記**: 各プラグインの実クライアント画面上の見た目・手触り最終確認（ユーザー担当）、本番配備
