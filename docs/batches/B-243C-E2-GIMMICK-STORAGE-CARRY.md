# Batch B-243c-e2: 追加外部 Paper 26.2 プラグイン 分割2 — 建築ギミック・運搬整頓・管理倉庫7本

- **状態**: `CLOSED PASS`（2026-12-20 完了：Gate 0 確定・隔離設定シード8ファイル＋`fugu-qol` 保護/段階解放ガード9クラス＆単体テスト全579件PASS・ピン7/7＆静的検証PASS・`slot-2` 2回連続ライブPASS＆SHA-256 421/421完全復元・隔離実サーバー保護検証PASS・独立パトロール4体全PASS `P0=0 / P1=0`、検証記録: [2026-12-20-B-243c-e2-verification.md](../audits/2026-12-20-B-243c-e2-verification.md)）
- **作成日**: 2026-12-20
- **親計画 / 共通基盤**: [B-243C-EXTRA-OVERVIEW](./B-243C-EXTRA-OVERVIEW.md)
- **対象 split ID**: **`B-243c-e2`**（分割2の7件）
- **担当モジュール**: `fugu-qol`（`dev.fugu.qol.feature.b243ce2.*` Fugu 連携保護・段階解放ガード＋単体テスト）／`distribution`（ピン検証 `-VerifyOnly`・隔離設定シード `distribution/configs/b243c-extra/B-243c-e2/`・検証実行）／`docs`（監査記録・計画 CLOSED 化）
- **保護境界**: 本番（`26.2 - コピー`）・`slot-1`・`pins.json`・`artifacts.lock.json`・`stage-prod-26.2.ps1`・既存 `b243c-external-plugins.json`・秘密情報（`secrets/`・`*.secret`・API キー・webhook URL・`ai-worker/`）・人 OP 名5名は未接触・非出力。ボットは `fugubot1`〜`fugubot3` のみ（人間OP名5名不使用）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない（作業枝非編集）。全39アーティファクトのピン固定は **`B-243c-e0` が単独オーナーとして一括完了** する契約であり、`B-243c-e2` は **新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**ため、各自専用の設定ディレクトリ `distribution/configs/b243c-extra/<split>/`（またはプラグイン名別非重複サブフォルダ）のみを追加することで、別セッション並列時の `distribution` ファイル競合をゼロにする。

## 1. 対象7 JAR（Modrinth API 2026-12-20 実測値）

| # | pluginName | proj | verId | バージョン | ファイル | サイズ | sha512 先頭 | 概要 |
|---:|---|---|---|---|---|---:|---|---|
| 1 | BigDoors | `RKp8fKrT` | `kpyhYTxA` | `0.1.8.72` | `BigDoors.jar` | `1,593,418 B` | `bf0fccab90a2bf98` | 巨大可動門・跳ね橋・スライド扉 |
| 2 | WorldEditDisplay | `eVvfozdY` | `G1wNenKi` | `2.8.1` | `WorldEditDisplay-2.8.1-paper.jar` | `986,083 B` | `a4fb236dd66b1892` | 必須依存: 既存 `PacketEvents 2.15.1`（WE選択範囲パーティクル表示） |
| 3 | SignManager | `Y2CXVODw` | `QkTdWuj9` | `1.0.1` | `SignManager-1.0.1.jar` | `17,572 B` | `bf578fb71fadbe5e` | コマンド看板・PAPI更新・行編集（OP限定必須） |
| 4 | SimpleCarryOn | `7gLybykX` | `fUKw5vWX` | `1.0.2` | `SimpleCarryOn-1.0.2.jar` | `114,515 B` | `7a355978b2a35932` | チェスト/動物/フレンド抱っこ運搬 |
| 5 | ChestSorter | `EIZluDTM` | `7Vi6aIMh` | `2.1.0-mc26.2` | `ChestSorter-2.1.0-MC26.2.jar` | `75,181 B` | `96c69a2bd2d1cfd2` | ワンアクション自動整頓 |
| 6 | Simple Enderchest | `4XQvW4XB` | `SgKf7qqh` | `1.0.0` | `Enderchest-1.0.0.jar` | `4,794,027 B` | `084dfff58ac9f0a4` | エンチェス 27→54枠段階拡張（EnderVault 26.2代替） |
| 7 | Open Inventory | `CJ1sB5q4` | `ArAMvcKT` | `1.5.1` | `Open-inv-1.5.1.jar` | `19,031,010 B` | `f1ceeba34f75ad03` | オフラインインベントリ即時管理閲覧 |

## 2. ゴール / 非ゴール

- **ゴール**:
  1. 対象7本は `B-243c-e0` 固定済みピンの `-VerifyOnly` 検証（マニフェスト編集禁止）で確認し、設定シードを確定配置する。
  2. Fugu 絶対保護ガード（下記 §4）を必要に応じて Fugu Java 側ガード＋単体テストで担保し、誤運搬・GUI 干渉・二重 DB 書込を 100% 防止する。
  3. `B-243c-e0` 固定済みピンの `-VerifyOnly` 検証（マニフェスト編集禁止）でピン 7/7 を確認し、静的検証 → `slot-2` 予約キュー経由で 2 回連続ライブ PASS・SHA-256 完全復元・リース解放 → 独立パトロール4体 `P0=0/P1=0` → 監査記録・`CLOSED PASS`・`main` 統合。
- **非ゴール**: 他分割（`B-243c-e0` / `e1` / `e3` / `e4` 等）、本番配備、`stage-prod-26.2.ps1` や既存 `b243c-external-plugins.json` の編集、ユーザー実機目視の代替主張。

## 3. Gate 0: 着手時ユーザー確認必須項目（いまの値 / 推奨案 / 理由）

着手前に必ずユーザー確認し、数値・権限を勝手に決めない。

| ID | 項目 | いまの値 / 論点 | 推奨案 | ユーザー確定値（2026-12-20 合意） | 理由 |
|---|---|---|---|---|---|
| G0-1 | `SimpleCarryOn` 許可対象（コンテナ・動物・村人・プレイヤー肩車の各 ON/OFF） | JAR既定: コンテナON / 動物ON / 村人ON / 肩車ON / スポナーOFF | スポナー・村人OFF、コンテナ+動物+肩車ON | **コンテナ ON / 動物 ON / プレイヤー肩車 ON / 村人3種 OFF（`VillagerInABukkit` 一本化）/ スポナー OFF（`SilkSpawners_v2` 一本化）**（Fugu施設・商人・ペット・ミニオン・看板店・チャンクローダー・闘技場/レイドはOP含め100%拒否） | 競合・悪用の最小化と既存プラグインとの役割分担 |
| G0-2 | `ChestSorter` 整頓トリガー（中クリック / Shift+左クリック / コマンドのみ等） | JAR既定: 中クリックON / Shift+左クリックON / コマンドON | コマンドのみ、または確定値 | **中クリック＋コマンド（`/sc`・`/sp`・`/sortprefs`）ON / Shift+左クリック（`sneak-sort`）OFF**（`fugu-qol` ガードで全カスタム GUI・看板店/保護領域を100%遮断） | 建築中の Shift+左クリック誤爆を防ぎつつ通常のコンテナ利便性を確保 |
| G0-3 | `Simple Enderchest` 一般プレイヤー枠数 | JAR既定: 初期1箱×6行=54枠、最大12箱、ポーランド語＆ダイヤ制限ON | 初期27枠＋段階拡張 | **`FuguLife` 冒険系職「探検家（`EXPLORER`）」成長連動：初期1箱×3行（27枠）→ Lv30で2箱（54枠）→ Lv60で3箱（81枠）→ Lv100で4箱（最大108枠）**（日本語UI化・`limits.enabled: false`） | 冒険系職の成長報酬として段階解放し、`FuguBags` 経済との役割分担を維持 |
| G0-4 | `BigDoors` 一般開放可否と1門あたり最大ブロック数上限 | JAR既定: OP限定、`maxDoorSize=-1`、`maxDoorCount=-1`、外部RP送信ON | 上限確定＋WG連携 | **一般開放方針・1門最大 `128` ブロック・1人最大 `4` 門・最大移動 `16`・パワーブロック距離 `24`・CD `3` 秒・WorldGuard保護ON・外部RP/自動更新OFF**（Fugu保護ブロック包含門はOP含め開閉拒否） | TPS 負荷・保護回避・統合RP競合の防止 |
| G0-5 | `WorldEditDisplay` 権限範囲 | JAR既定: `worldeditdisplay.use` / `share.*` 等が一般全員 ON | WE建築/OP権限者のみ | **WorldEdit 利用可能な建築/OP権限保持者のみに制限**（非WE保持者のコマンド・共有招待スパム遮断） | 視覚スパム・権限漏洩防止 |

## 4. Fugu 絶対保護ガード設計（必要に応じ Fugu Java 側ガード＋単体テスト追加）

- **Fugu Java モジュール並列競合防止**: 設定ファイルのみでは足りず Fugu Java モジュールへ連携ガードを追加する場合は、着手時に `fugu-coord.ps1 status` で他稼働レーン（および `E2`↔`E3` 間）と対象 Java モジュールが重複しないことを確認してから `lane-register` にモジュールを追加する（重複時はユーザー事前確認または直列化）。

- **`SimpleCarryOn` ブラックリスト＆イベントガード**: **Fugu 3D商人（`fugu-villager-bridge`）・6大料理器具（`fugu-cooking`）・錬金炉（`fugu-potions`）・3Dラウンジ家具7種（`fugu-lounge`）・TV（`fugu-tv`）・相棒ペット（`fugu-player-ux`）・`AxMinions`・`FuguSignShop` 看板＆紐付けチェスト・`FuguQoL` 燃料チャンクローダー（Lodestone）・レイド/闘技場ワールド・スポナー（`SilkSpawners_v2` 一本化のため運搬 100% 拒否）**の持ち上げを 100% 拒否すること。
- **`ChestSorter` GUI 非干渉**: **`FuguCore` `/menu`・`FuguBags`・`FuguMarket`・`FuguAuction`・`FuguGacha`・`FuguCooking`・`FuguPlayerUx` `/guide`・`AxMinions` 等の全カスタム GUI** でクリック整頓が一切発火しないこと。
- **`SignManager`**: コマンド看板作成・編集権限を OP 限定とし、`FuguSignShop` の出店・売買クリックを阻害しないこと。
- **`Open Inventory`**: OP 限定とし、インベントリ履歴スナップショット保存は `AxInventoryRestore`（`B-243c-1`）へ一本化して二重DB書込を OFF にすること。

## 5. 手順

1. Gate 0（G0-1〜G0-5）をユーザー確認で確定し、本計画書へ確定値を記録する。
2. 専用 worktree 隔離＋レーン登録を行い、本計画書を `IN PROGRESS` へ更新する。設定ファイルのみでは足りず Fugu Java モジュールへ連携ガードを追加する場合は、着手時に `fugu-coord.ps1 status` で他稼働レーン（および `E2`↔`E3` 間）と対象 Java モジュールが重複しないことを確認してから `lane-register` にモジュールを追加する（重複時はユーザー事前確認または直列化）。
3. 設定シード配置＆必要に応じて Fugu Java 側ガード／単体テストを実装する（実装係は検証を自己実施しない）。設定シードは **新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**ため、各自専用の設定ディレクトリ `distribution/configs/b243c-extra/<split>/`（またはプラグイン名別非重複サブフォルダ）のみを追加し、別セッション並列時の `distribution` ファイル競合をゼロにする。
4. `B-243c-e0` 固定済みピンの `-VerifyOnly` 検証（マニフェスト編集禁止）でピン 7/7・静的検証 PASS。
5. `slot-2` 予約リース下でステージ／実起動し、2 回連続ライブ PASS・SHA-256 完全復元・リース解放を確認する。
6. 独立パトロール4体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1、Read-Only・自己検証禁止）で `P0=0/P1=0` 合格。
7. 監査記録を作成し、`CLOSED PASS` 化 → `main` 統合 → リース解放・レーン完了・worktree 片付け。

## 6. 完了条件

- [x] Gate 0（G0-1〜G0-5）のユーザー確定値を記録済みである
- [x] 設定シード＆必要ガード/単体テストが実装され、単体テスト全 PASS である（`fugu-qol` 59スイート/579テスト全PASS、うち新規 `b243ce2` 8スイート/70テスト）
- [x] `B-243c-e0` 固定済みピンの `-VerifyOnly` 検証（マニフェスト編集禁止）でピン 7/7 ＆静的検証 PASS である
- [x] `slot-2` 2 回連続ライブ PASS ＆ SHA-256 復元（421/421一致）・リース解放が確認済みである（隔離実サーバー保護ガード全項目ライブ検証も PASS）
- [x] 独立パトロール4体 `P0=0/P1=0` 合格である（`muse-ember-1.1#max` × 3 ＋ `subq-savant-1.4-free#max` × 1 全4体 PASS）
- [x] 監査記録・`CLOSED PASS`・`main` 統合・片付けが完了している
- **未検証明記**: 各プラグインの実クライアント画面上の見た目・手触り最終確認（ユーザー担当）、本番配備
