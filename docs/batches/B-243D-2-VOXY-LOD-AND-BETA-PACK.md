# Batch B-243d-2: 超遠景 Voxy（Fabric 0.2.19-beta × Paper 0.24.0）実機検証 ＆ β環境横断統合仕上げ

- **状態**: `Phase 1 完了・Phase 2 待機中`（2026-12-20 前半 Voxy ペア `slot-2` 実クライアント 2連続 PASS・LOD 実測・Visual QA PASS・自己テスト 92/92 PASS 完了。`B-243d-1` / `B-243c-e4` の `main` 統合・採否確定後に Phase 2 `stage-beta-26.2.ps1` 横断統合を `B-307` Stage 2〔Temp 一時出力＆2連続スモーク・実 `Desktop\26.2 beta` 未接触〕で実施予定）
- **作成日**: 2026-12-20
- **対象 split ID**: `B-243d-2`
- **親計画 / 関連分割**:
  - 親計画: [B-243C-EXTRA-OVERVIEW](./B-243C-EXTRA-OVERVIEW.md)
  - 前提分割: [B-243d-1](./B-243D-1-CLIENT-FABRIC-CORE-AND-PAIRS.md)（`Sodium 0.9.4` 互換合格が前提）
  - β統合の先例: [B-243c-6](./B-243C-6-BETA-UNIFICATION-AND-CLOSEOUT.md)、β配備基盤: `B-286`
- **作業ブランチ / worktree / レーン**: `feat/b243d-2-voxy-lod-and-beta-pack` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\b243d-2-voxy-lod-and-beta-pack` / `ses_d6da2066fffeh9CaRpp0ZizN95`（`distribution,docs` / Batch `B-243d-2`）
- **担当モジュール**: `distribution`（`stage-beta-26.2.ps1` への Paper 5 JAR 統合・βテスト用クライアント Mod パック出力スクリプト整備）／`fugu-companion-fabric`（Fabric Loader `0.19.3`／Fabric API `0.156.0+26.2` 基盤での隔離実クライアント検証のみ）／`docs`（本計画書・監査記録、および完了条件達成後の `STATUS.md` / `NEXT-CONTEXT.md` 反映）
- **保護境界**: 本番 `Desktop\26.2 - コピー`・検証 `slot-1`・**本番配布 `distribution/client-installer/pins.json`**・`distribution/artifacts.lock.json`・`distribution/scripts/stage-prod-26.2.ps1`・先行確定済み `distribution/manifests/b243c-external-plugins.json` 未接触・秘密情報（`secrets/`・API キー・webhook URL・`ai-worker/` 実秘密）・人OP名5名には一切未接触・非出力とする。ボットは `fugubot1`〜`fugubot3` のみ使用し、人OP名5名はテストに使わない。作業ブランチ上では `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない（`main` 統合時にのみ更新する）。

---

## 1. 背景とゴール / なぜ `B-243d-1` から分離するか

### 背景

- `B-243d-1` で `Sodium 0.9.4` を基盤レンダラとして合格させた後、超遠景 LOD Mod `Voxy` を実機検証し、β環境（`Desktop\26.2 beta`）へ横断統合して友達βテスト用クライアント Mod バンドルを仕上げるのが本 split の役割である。
- `FuguCompanion` の既存基盤は Fabric Loader `0.19.3`（`net.fabricmc:fabric-loader:0.19.3`）／Fabric API `0.156.0+26.2`（`net.fabricmc.fabric-api:fabric-api:0.156.0+26.2`）／Minecraft `26.2` で、`runClientBot` および `writeClientBotLaunchSpec`（`clientbot-launch-spec.json` / `clientbot-launch-spec.argfile` 生成による `java @argfile` 直起動）で実クライアント検証を行う導線を持つ。本 split の検証もこの導線と隔離一時フォルダ方式（§4）を踏襲する。

### なぜ `B-243d-1` から分離するか

`Voxy 0.2.19-beta` は独自 OpenGL LOD シェーダパイプラインおよびサーバー側 LOD ストレージ生成・ストリーミング通信を持つ beta 版であり、他の安定7 Mod と切り離して GPU/描画互換・サーバー帯域/ディスク負荷を単独定量検証できるようにするため。

### ゴール

1. `Voxy (Fabric) 0.2.19-beta` × `Voxy Server Side (Paper) 0.24.0` のペアを Modrinth API 2026-12-20 実測ピンで厳格検証し、実機で安定動作を確認する（§2・§4）。
2. LOD 生成・配信の実コスト（MSPT・ディスク容量・帯域・ポート待受）を定量実測し、Gate 0 で合意した上限内であることを確認する。
3. `B-243c-e1`〜`e3`（および `e4` で採用承認されたもの）と `B-243d-1/2` の Paper 5 JAR を `stage-beta-26.2.ps1` へ統合し、`Desktop\26.2 beta` の一時コピー2回連続ヘッドレス起動スモーク PASS を確認する。あわせて友達βテスト用の非本番クライアント Mod パック出力スクリプトを整備する（本番 `pins.json` は一切変更しない）。

### 非ゴール

- 本番サーバー（`Desktop\26.2 - コピー`）・**本番配布 `distribution/client-installer/pins.json`**・`artifacts.lock.json`・`stage-prod-26.2.ps1` への変更や本番配備（`B-092` ゲート。別承認まで実施しない）。
- Gate 0 未確認項目（対象ワールド・最大 LOD 距離・送信レート・ロケーター共有・配布区分）の勝手な確定。
- 実クライアント最終目視合格の代替主張（手触り・最終目視はユーザー担当）。

---

## 2. 対象ペア（Modrinth API 2026-12-20 実測値）

サイズはバイト数、SHA-512 は先頭16桁（検証時はマニフェストのフル値で照合する）。

| # | 名前 | proj | verId | バージョン | ファイル名 | サイズ | SHA-512先頭 | 役割 |
|---|---|---|---|---|---|---|---|---|
| 1 | Voxy (Fabric) | `fxxUqruK` | `LzyXnE51` | `0.2.19-beta` | `voxy-0.2.19-beta.jar` | 12,662,161 B | `9071acefff00f952` | 超遠景 LOD 描画。必須依存: Fabric API `0.156.0+26.2` ＋ `Sodium 0.9.4`（`B-243d-1`） |
| 2 | Voxy Server Side (Paper) | `84zcagOb` | `YhPamMY9` | `0.24.0` | `voxy-server-side-paper.jar` | 8,463,139 B | `1d8e409e01a5fc62` | サーバー側 LOD 生成・クライアント配信 |

- ピン責務: マニフェスト（`b243d-client-mods.json` / `b243c-extra-plugins.json`）へのピン記録は `B-243c-e0` が単独オーナーとして完了済みとし、`B-243d-2` はマニフェストを編集せずピン検証（`-VerifyOnly`）のみ行う（クライアント側は `distribution/manifests/b243d-client-mods.json`、`Voxy Server Side (Paper)` は `distribution/manifests/b243c-extra-plugins.json` split=`B-243d-2` のピンをサイズ・SHA-256・SHA-512 で厳格検証する）。
- 依存の前提: `Voxy (Fabric)` は Fabric API `0.156.0+26.2`（`FuguCompanion` 基盤と同版）と `Sodium 0.9.4`（`B-243d-1` で検証済みのピン）を必須とする。`B-243d-1` の互換合格なしに着手しない。

---

## 3. Gate 0: 着手時ユーザー確認必須項目（いまの値 / 合意値 / 理由 — 2026-12-20 合意確定）

実 JAR（`voxy-server-side-paper.jar` `0.24.0` の `SettingsSchema.server(true)` / `vss-server-config.yaml` および `voxy-0.2.19-beta.jar` の `VoxyConfig`）の既定値を抽出したうえでユーザー確認を実施し、以下の合意値に確定した。

| ID | 項目 | いまの値（JAR実測既定） | ユーザー合意値（2026-12-20 確定） | 理由 |
|---|---|---|---|---|
| G0-1 | `Voxy Server Side`（`plugins/VoxyServerSide/vss-server-config.yaml`）対象ワールド＆最大 LOD 距離・送信帯域・未探索生成・キャッシュ上限 | 全ワールド有効（`by_world: {}`）／`default_chunks: 512`（8,192m）・Overworld `512`・Nether `64`・End `512`／帯域 個人 `25`・全体 `75` MiB/s（圧縮前換算）／`generation.enabled: true`（`global: 40` / `per_player: 40`、`outside_world_border: false`）／`lod_store.enabled: true`・`max_size_mib: 0`（無制限） | **256チャンク・低並列生成ON**: `by_world: { fugu_raid: 0, fugu_hunt_arena: 0, fugu_lounge: 0 }` で専用3ワールドを明示無効化、`default_chunks: 256`・Overworld `256`（4,096m）・Nether `48`（768m）・End `256`（4,096m）、圧縮前帯域 `per_player_mib_per_second: 8` / `global_mib_per_second: 24`（`ping_backstop: true` / `send_pacing: true` / `yield_to_vanilla: true` 維持）、`generation.enabled: true`（`concurrency.global: 8` / `per_player: 4`、ボーダー外生成なし）、`storage.lod_store.enabled: true`・`max_size_mib: 4096`（4 GiB上限） | レイド/ハント/ラウンジでの LOD 配信・負荷を遮断しつつ、4,096m の超遠景体験と playit トンネル帯域・CPU・ディスク容量保護を両立するため |
| G0-2 | 遠距離フレンド位置ロケーター共有機能（`far_players.mode`） | `far_players.mode: "on"`（最大 `2,048`m 先まで Mod 未導入者を含む全員の位置を 10 tick 周期で配信）、`privacy.xray.mode: "auto"`、`request_no_map_ingestion: false` | **任意共有 `opt_in`**: `far_players.mode: "opt_in"`（自分のクライアント設定で `Share My Position` を ON にしたプレイヤー同士のみ最大 `2,048`m 表示、`send_spectators: false`、`hide_permission_holders: false`）、`privacy.xray.mode: "auto"` 維持 | 無断の常時位置露出を防ぎつつ、合意したフレンド同士では遠距離位置共有を活用できるようにするため |
| G0-3 | 非本番β用クライアント Mod パックでの `Voxy` 位置付け・初期設定（**本番 `pins.json` は不変更**） | `VoxyConfig` 既定 `enabled: true`, `enable_rendering: true`, `ingest_enabled: true`, `section_render_distance: 16.0`（また `voxy` の `sodium` 範囲宣言 `=0.9.1 / >=0.9.2- <=0.9.2` と `fabric-language-kotlin` の `fabricloader >=0.19.5` 宣言あり） | **標準同梱・初期ON（距離12）＋軽量互換シム同梱（2026-12-20 追加合意）**: 実機検証で判明した `Voxy 0.2.19-beta`（MC 26.2最終版）と `Sodium 0.9.4+mc26.2` の唯一のバイナリ差分（`MixinDefaultChunkRenderer` が参照する `ShaderChunkRenderer.begin/end` 引数変更；残り8個の Sodium Mixin は完全一致）を純正 JAR・マニフェスト・本番 `pins.json` 無改変で吸収する極小シム `fugu-voxy-sodium094-compat-1.0.0.jar`（`distribution/voxy-sodium094-compat/`）を追加し、非本番βパック（`Desktop\26.2 beta\client-mods-beta\` 等）の `mods/` に `B-243d-1` 7 Mod＋`Voxy 0.2.19-beta`＋サーバー LOD 受信＆`far_players` 共有設定用クライアント対向 Mod `Voxy Server Side (Fabric) 0.24.0`（Mod ID `lss`, Modrinth `84zcagOb`/`HBhl7980`, `distribution/manifests/b243d2-vss-client.json` でピン固定）＋`FuguCompanion`＋`Fabric API 0.156.0+26.2`＋互換シム `fugu-voxy-sodium094-compat-1.0.0.jar`（計12 JAR）を標準同梱、初期 `config/voxy-config.json`（距離 `12.0`）と `config/fabric_loader_dependencies.json` を同梱 | 純正ピン固定 JAR・共通マニフェスト・本番 `pins.json` を 1 バイトも改変せずに `Sodium 0.9.4` と `Voxy 0.2.19-beta` の超遠景 LOD を両立させ、友達βテストの導入手順を一本化するため |
| 進行 | 並列稼働中の他 Split（`B-243c-e1`〜`e4`・`B-243d-1`）との連携順序 | 別セッションで並列稼働中 | **前半先行→他Split統合後にβ統合**: 前半（Voxy設定・予約キュー経由 `slot-2`＋`gui-client` 2連続実機検証・負荷実測・Visual QA）を先行実施し、他 Split の `main` 統合＆採否確定を確認してから後半の `stage-beta-26.2.ps1` 横断統合＆`Desktop\26.2 beta` 再配備へ進む | 検証スロット待機・実機検証を無駄なく進めつつ、最終β統合では合格確定分のみを漏れなく取り込むため |

### 3.1 ファイル非重複の実装レーン構成（`opencode-go/muse-ember-1.1#max` 並列委譲）

- **Phase 1（前半：Voxy設定・βクライアントModパック出力・隔離実クライアント＆負荷実測・自己テスト）**:
  - **Lane 1**: `distribution/configs/b243c-extra/B-243d-2/VoxyServerSide/vss-server-config.yaml`、`distribution/configs/b243c-extra/B-243d-2/README.md`、`distribution/configs/b243d-beta-client/fabric_loader_dependencies.json`、`distribution/configs/b243d-beta-client/voxy-config.json`、`distribution/scripts/export-beta-client-mods.ps1`（純粋 ASCII・PS 5.1）
  - **Lane 2**: `distribution/scripts/probes/B243d2VoxyClientProbe.java`（オンザフライ一時 Mod JAR 化、既存 `fugu-companion-fabric` 非編集）、`distribution/scripts/verify-b243d2-voxy-lod.ps1`（純粋 ASCII・PS 5.1、`slot-2`＋`gui-client` 予約キュー連携、2連続 OpenGL 実機検証＋MSPT/LOD DB容量/ポート待受0実測＋`world*` 含む完全 SHA-256 復元）
  - **Lane 3**: `distribution/scripts/test-b243d2-voxy-and-beta.ps1`（純粋 ASCII・PS 5.1、実 JAR `YamlSettingsCodec` 検証・`fabric-loader-0.19.3` `DependencyOverrides` 検証・βクライアントModパック出力陰性/陽性テスト・ステージ復元テスト）
- **Phase 2（後半：他 Split `main` 統合完了確認後 — 2026-12-20 `B-307` Stage 2 合意反映）**:
  - `B-243d-1` の `main` 統合および `B-243c-e4` の採否確定を待って最新 `main` を取り込み、合格済み `B-243c-e1`〜`e3`（＋承認分 `e4`）＋`B-243d-1/2` Paper 5 JAR・設定シード・LP 権限シードを `distribution/scripts/stage-beta-26.2.ps1` へ一括統合する。
  - `B-307`（[ENVIRONMENTS-AND-RELEASE-FLOW.md](../ops/ENVIRONMENTS-AND-RELEASE-FLOW.md)）の **Stage 2 規律**に従い、`%LOCALAPPDATA%\Temp\opencode\` 配下の新規一時出力先へサーバー統合束（`stage-beta-26.2.ps1`）と非本番βクライアント Mod パック（`export-beta-client-mods.ps1`・12 JAR）を出力し、一時コピーで **2回連続ヘッドレス起動スモーク PASS** を確認する（**実 `C:\Users\12100f\Desktop\26.2 beta` は Stage 3 のユーザー反映合図まで一切未接触**）。

---

## 4. 重点検証＆β横断統合仕上げ

検証は `pins.json` 非接触の隔離方式で行う: `distribution/client-installer/pins.json` やリポジトリ常設 `run-bot/mods/` は変更せず、一時検証用フォルダへ SHA-256 検証済み JAR を展開し、Fabric Loader の `-Dfabric.addMods=<tempDir>`（または隔離 `runDir` の `mods/`）で `real-client-test.ps1`（`verify-server,gui-client` 同時リース）から起動する。起動導線は `runClientBot`／`writeClientBotLaunchSpec` の既存基盤を踏襲する。対象スロットは `slot-2` のみとし、`slot-1` は使わない。

### 4.1 描画互換（同時ロード実クライアント検証）

1. `Sodium 0.9.4` ＋ `B-243d-1` 全 Mod ＋ `Voxy 0.2.19-beta` ＋ `FuguCompanion` 同時ロードでの実クライアント OpenGL 2回連続起動・遠景描画スクリーンショット・FPS/フレーム異常ゼロ・HUD/3Dモデル非崩壊・Visual QA（`gemini-4-neon`）PASS を確認する。
2. あわせて `B-243d-1` の回帰項目（`/menu` 石造り GUI・主要 Companion Screen・HUD ゲート `B-296`・ミニマップ HUD `B-242`・絵文字描画 `B-168`・`FuguUnifiedPack.zip` 3Dカスタムモデル）が遠景描画時にも崩れないことをスクリーンショット証跡で確認する。Configuration-phase Companion hello 認証通過・Mixin クラッシュ 0 件も必須とする。
3. `NotEnoughGlints` 同居時の `FuguEnchantBridge` 2048LV `fugu:enchant_true_*` PDC・拡張耐久非破壊の再確認を行う。

### 4.2 サーバー側コスト実測

1. サーバー側 LOD キャッシュ生成時の MSPT・ディスク容量（MB/チャンク群）・追加ポート待受有無の実測（外部ポート無断公開ゼロ確認）、終了後の `slot-2` 完全 SHA-256 復元を行う。
2. 実測値は監査記録へ残し、G0-1 の合意上限（最大 LOD 距離・送信レート）超過時は設定を是正して再検証する。

### 4.3 β環境横断統合仕上げ

1. **`Desktop\26.2 beta` ＆ βテスト用クライアント Mod バンドル統合**: `B-243c-e1`〜`e3`（および `e4` で採用承認されたもの）＋`B-243d-1/2` Paper 5 JAR を `stage-beta-26.2.ps1` へ統合して一時コピー2回連続ヘッドレス起動スモーク PASS を確認し、あわせて友達βテスト用の非本番クライアント Mod パック出力スクリプト（`Desktop\26.2 beta\client-mods-beta\` 等、**本番 `distribution/client-installer/pins.json` は一切変更しない**）を整備する。
2. **2026-12-20 `B-307` Stage 2 合意**: 本バッチでは `%LOCALAPPDATA%\Temp\opencode\` 配下の一時出力先でのサーバー側ベータ統合束＆非本番βクライアント Mod パック（12 JAR）組み立てと **一時コピー2回連続ヘッドレス起動スモーク PASS** まで（Stage 2）を実施し、**実 `C:\Users\12100f\Desktop\26.2 beta` は未接触**で待機する（実ベータ反映は Stage 3 のユーザー指定タイミングのみ）。
3. 検証終了後は `slot-2` の SHA-256 完全復元・リース解放を確認する。

---

## 5. 完了条件

- [x] Gate 0（G0-1〜G0-3）および `B-307` Stage 2 運用合意を本計画書へ記録済み
- [x] ピン検証 PASS（サイズ・SHA-256・SHA-512 全件一致、`B-243c-e0` 完了済みピン2ファイルへの `-VerifyOnly` のみ・未編集＋対向クライアント `b243d2-vss-client.json` ピン固定）
- [x] 実クライアント2回連続 PASS（`Sodium 0.9.4`＋`B-243d-1` 全 Mod＋`Voxy 0.2.19-beta`＋`fugu-voxy-sodium094-compat`＋`Voxy Server Side (Fabric) 0.24.0`＋`FuguCompanion` 計12 Mod 同時ロード・遠景含む6画面×2 run スクリーンショット・`fuguErrors=0`）＆Visual QA（[2026-12-20-B-243d-2-visual-qa.md](../audits/2026-12-20-B-243d-2-visual-qa.md)、`P0=0 / P1=0`）PASS
- [x] サーバー側 LOD コスト実測記録（TPS `19.8〜20.0`・MSPT `6.3〜9.6 ms`・SQLite `world/vss-lod` `28.8〜28.9 MiB` / 約4,040 sections・追加外部ポート公開 `0`）＋`slot-2` 全573ワールドファイル＆`plugins/`＆設定3ファイル SHA-256 復元・リース解放
- [ ] `B-307` Stage 2 ベータ統合パック一時出力＆一時コピー2連続起動スモーク PASS（`B-243c-e1`〜`e3`・承認済み `e4`・`B-243d-1/2` Paper 5 JAR 統合済み、実 `Desktop\26.2 beta` 未接触 — `B-243d-1` / `e4` 完了待ち）
- [x] 友達βテスト用 非本番クライアント Mod パック出力スクリプト（`export-beta-client-mods.ps1`・12 JAR・自己テスト `92/92 PASS`）整備済み（**本番 `pins.json` / `client-installer/` は不変更**）
- [ ] 独立パトロール4体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1（Read-Only・新規セッション））`P0=0 / P1=0` 合格
- [ ] 監査記録作成・本計画書 `CLOSED PASS` 化・`main` 統合・`STATUS.md` / `NEXT-CONTEXT.md` 反映（作業枝では編集せず、`main` 統合時に更新する）
- **未検証明記**: 実クライアントでの最終目視確認・手触り確認（ユーザー担当）、本番配布 `distribution/client-installer/pins.json` への反映（`B-092` 別承認，本 split では未実施）、本番サーバー（`Desktop\26.2 - コピー`）への配備
