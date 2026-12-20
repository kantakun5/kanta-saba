# Batch B-243c-e3: 追加外部 Paper 26.2 プラグイン 分割3 — 3D家具・構造物生成・省エネ＆最適化8本

- **状態**: `計画`（`B-243c-e0` 完了後に着手・Gate 0 数値/仕様確認必須）
- **作成日**: 2026-12-20
- **親計画 / 共通基盤**: [B-243C-EXTRA-OVERVIEW](./B-243C-EXTRA-OVERVIEW.md)
- **対象 split ID**: **`B-243c-e3`**（分割3の8件）
- **担当モジュール**: `distribution`（ピン検証（`-VerifyOnly`・マニフェスト編集禁止）・設定シード・検証実行）／Fugu 連携ガード担当モジュール（必要に応じ Java 側ガード＋単体テスト）／`docs`（監査記録・計画 CLOSED 化）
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

## 3. Gate 0: 着手時ユーザー確認必須項目（いまの値 / 推奨案 / 理由）

着手前に必ずユーザー確認し、数値・仕様を勝手に決めない。

| ID | 項目 | いまの値 / 論点 | 推奨案 | 理由 |
|---|---|---|---|---|
| G0-1 | `MyFurniture` リソースパック配信方式＋家具入手経路 | 独自ポート露出は禁止。1.20.3+ マルチRP UUID分離または `B-219` `FuguUnifiedPack.zip` 統合のどちらにするか＋家具入手経路［クラフト一般開放 vs ショップ/管理者配布］が未確定 | `B-219` `FuguUnifiedPack.zip` 統合を推奨（ユーザー確定） | ポート露出防止・RP 管理の一本化 |
| G0-2 | `BetterStructures` 生成対象ワールドと宝箱戦利品 | 通常ワールド/ネザー/エンド対象範囲、`fugu_raid`/`fugu_hunt_arena`/`fugu_lounge` 完全除外、ダイヤ/ネザライト等の経済インフレ抑制が未確定 | 対象ワールド・戦利品上限をユーザー確定 | 経済破壊・専用ワールド汚染の防止 |
| G0-3 | Paper 標準 `pause-when-empty-seconds` 無人休止までの待機秒数（`Slumber` は Ignite Mixin Mod のため `stageDisabled: true` 代替） | 例: 60〜300秒（現行 `server.properties` 既定値との比較）。無人時は `FuelChunkLoader` も凍結しログイン中のみチャンクローダーが稼働する仕様確認 | 60〜300秒の範囲でユーザー確定 | 省エネとチャンクローダー稼働条件の整合 |
| G0-4 | `StackMob` 合体対象・最大スタック数 | トラップ/牧場の自然湧き一般モブのみ最大16〜32体等、ドロップ・Jobs/Life XP 倍率の扱いが未確定 | 一般モブのみ・上限16〜32体を推奨（ユーザー確定） | 報酬インフレ・ドロップ倍増の防止 |
| G0-5 | `ClearLaggEnhanced` 地上アイテム定期削除の ON/OFF・周期・除外品 | 誤ロスト防止のため「チャンク過密時のみ」または長周期＋事前警告＋貴重品/死亡ドロップ除外にするかが未確定 | 長周期＋事前警告＋除外を推奨（ユーザー確定） | プレイヤーアイテムの誤ロスト防止 |
| G0-6 | `AntiRedstoneClock-Remastered`（検知パルス閾値・回路破壊せず停止のみ推奨）＆ `UltraChunkCollector`（入手方法・1人設置上限） | 閾値・入手方法・設置上限が未確定 | 回路破壊せず停止のみを推奨。入手方法・1人設置上限はユーザー確定 | 建築物破壊防止と負荷上限の管理 |

## 4. Fugu 絶対保護ガード設計

- **Fugu Java モジュール並列競合防止**: 設定ファイルのみでは足りず Fugu Java モジュールへ連携ガードを追加する場合は、着手時に `fugu-coord.ps1 status` で他稼働レーン（および `E2`↔`E3` 間）と対象 Java モジュールが重複しないことを確認してから `lane-register` にモジュールを追加する（重複時はユーザー事前確認または直列化）。

- **`StackMob` ＆ `ClearLaggEnhanced`**: **Fugu 相棒ペット（`B-201`）・3D商人・ハント5ボス＆眷属・レイドモブ・`LevelledMobs` イカれモブ（PDC保持個体）・`AxMinions`・全 Display/Interaction/ArmorStand エンティティ（料理・家具・ラウンジ卓・TV・魚拓・水槽・ミニオン）・カスタムPDC付きドロップ品**を絶対にスタック合体・掃除削除しない設定＆検証を必須化すること。
- **ポート監視**: 外部Web/RPポートが意図せず `0.0.0.0` 公開されないことのポート監視実測を必須化すること。

## 5. 手順

1. Gate 0（G0-1〜G0-6）をユーザー確認で確定し、本計画書へ確定値を記録する。
2. 専用 worktree 隔離＋レーン登録を行い、本計画書を `IN PROGRESS` へ更新する。設定ファイルのみでは足りず Fugu Java モジュールへ連携ガードを追加する場合は、着手時に `fugu-coord.ps1 status` で他稼働レーン（および `E2`↔`E3` 間）と対象 Java モジュールが重複しないことを確認してから `lane-register` にモジュールを追加する（重複時はユーザー事前確認または直列化）。
3. 設定シード配置＆保護検証（設定および必要に応じたガード/単体テスト）を実装する（実装係は検証を自己実施しない）。設定シードは **新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**ため、各自専用の設定ディレクトリ `distribution/configs/b243c-extra/<split>/`（またはプラグイン名別非重複サブフォルダ）のみを追加し、別セッション並列時の `distribution` ファイル競合をゼロにする。
4. `B-243c-e0` 固定済みピンの `-VerifyOnly` 検証（マニフェスト編集禁止）でピン 8/8・静的検証 PASS。
5. `slot-2` 予約リース下でステージ／実起動し（新規チャンク構造物生成副作用を残さないよう完全バックアップ＋SHA-256復元または一時コピー併用）、2 回連続ライブ PASS・SHA-256 完全復元・リース解放を確認する。
6. 独立パトロール4体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1、Read-Only・自己検証禁止）で `P0=0/P1=0` 合格。
7. 監査記録を作成し、`CLOSED PASS` 化 → `main` 統合 → リース解放・レーン完了・worktree 片付け。

## 6. 完了条件

- [ ] Gate 0（G0-1〜G0-6）のユーザー確定値を記録済みである
- [ ] 設定シード＆保護検証が実装され、必要な単体テスト全 PASS である
- [ ] `B-243c-e0` 固定済みピンの `-VerifyOnly` 検証（マニフェスト編集禁止）でピン 8/8 ＆静的検証 PASS である
- [ ] `slot-2` 2 回連続ライブ PASS ＆ SHA-256 復元・リース解放が確認済みである
- [ ] 独立パトロール4体 `P0=0/P1=0` 合格である
- [ ] 監査記録・`CLOSED PASS`・`main` 統合・片付けが完了している
- **未検証明記**: 各プラグインの実クライアント画面上の見た目・手触り最終確認（ユーザー担当）、本番配備
