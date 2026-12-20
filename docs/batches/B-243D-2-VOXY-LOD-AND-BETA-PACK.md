# Batch B-243d-2: 超遠景 Voxy（Fabric 0.2.19-beta × Paper 0.24.0）実機検証 ＆ β環境横断統合仕上げ

- **状態**: `計画`（`B-243d-1` の `Sodium 0.9.4` 互換合格後に着手・Gate 0 数値確認必須）。着手時は対象 split の Gate 0 項目をユーザー確認してから実装に入る。
- **作成日**: 2026-12-20
- **対象 split ID**: `B-243d-2`
- **親計画 / 関連分割**:
  - 親計画: [B-243C-EXTRA-OVERVIEW](./B-243C-EXTRA-OVERVIEW.md)
  - 前提分割: [B-243d-1](./B-243D-1-CLIENT-FABRIC-CORE-AND-PAIRS.md)（`Sodium 0.9.4` 互換合格が前提）
  - β統合の先例: [B-243c-6](./B-243C-6-BETA-UNIFICATION-AND-CLOSEOUT.md)、β配備基盤: `B-286`
- **作業ブランチ / worktree**: 着手時に専用 worktree・ブランチへ隔離する（他稼働レーンの編集ファイルには触れない）。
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

## 3. Gate 0: 着手時ユーザー確認必須項目（いまの値 / 推奨案 / 理由）

数値・仕様は勝手に確定しない。着手前に下記を確認し、合意値を本計画書へ記録する。

| ID | 項目 | いまの値 | 推奨案 | 理由 |
|---|---|---|---|---|
| G0-1 | `Voxy Server Side` 対象ワールド＆最大 LOD 距離・送信レート上限 | 未定（プラグイン既定値の要確認） | 通常ワールドのみ有効とし、`fugu_raid` / `fugu_hunt_arena` / `fugu_lounge` は除外する。最大 LOD 距離と送信レート上限は playit トンネル帯域を圧迫しない合意値に固定する | レイド/ハント/ラウンジへ LOD を流すと演出・公平性・帯域の事故源になるため。LOD 配信は常時帯域を消費するため上限の事前合意が必須なため |
| G0-2 | 遠距離フレンド位置ロケーター共有機能の ON/OFF | 未定（`Voxy` 既定に従う状態） | 先述の `No Locator Bar` 方針との整合のため、オフにして純粋な地形絶景 LOD のみにする案を推奨し、任意共有にするかどうかを確認する | 位置共有は隠密性・ゲームバランスに触れる友達に見える仕様変更のため。`No Locator Bar` 方針と二重基準にならないよう先に方針を揃える |
| G0-3 | クライアント配布での `Voxy` 位置付け | 未定（**本番 `pins.json` 更新自体は `B-092` 別承認まで非実施**） | 低スペックノートPCの友達向けに「標準同梱（初期OFFトグル可）」か「高画質オプションMod枠」にするかを比較確認し、合意後に固定する | LOD は低スペック機ではむしろ軽量化に効く一方、高スペック機では絶景体験になるため、標準同梱か任意枠かで配布体験が大きく変わるため |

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
2. 実 `Desktop\26.2 beta` の再ステージ時は必須手順として「他セッションの `stage-beta` 実行がないことの確認＋既存 `Desktop\26.2 beta` の `%LOCALAPPDATA%\Temp\opencode\` への SHA-256 台帳付き事前退避」を行い、ヘッドレス起動スモークは一時コピー先で実施して実フォルダにはワールド・DB・ログを生成させない（`B-243c-6` の運用を踏襲）。
3. 検証終了後は `slot-2` の SHA-256 完全復元・リース解放を確認する。

---

## 5. 完了条件

- [ ] Gate 0（G0-1〜G0-3）の合意値を本計画書へ記録済み
- [ ] ピン2/2検証 PASS（サイズ・SHA-256・SHA-512 全件一致、`B-243c-e0` 完了済みピンへの `-VerifyOnly` のみ・マニフェスト未編集）
- [ ] 実クライアント2回連続 PASS（`Sodium 0.9.4`＋`B-243d-1` 全 Mod＋`Voxy 0.2.19-beta`＋`FuguCompanion` 同時ロード・遠景スクリーンショット・`fuguErrors=0`）＆Visual QA（`gemini-4-neon`）PASS
- [ ] サーバー側 LOD コスト実測記録（MSPT・ディスク MB/チャンク群・ポート待受ゼロ確認）＋`slot-2` SHA-256 復元・リース解放
- [ ] `Desktop\26.2 beta` 再ステージ＆2連続起動スモーク PASS（`B-243c-e1`〜`e3`・承認済み `e4`・`B-243d-1/2` Paper 5 JAR 統合済み）
- [ ] 友達βテスト用 非本番クライアント Mod パック出力スクリプト整備済み（**本番 `pins.json` は不変更**）
- [ ] 独立パトロール4体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1（Read-Only・新規セッション））`P0=0 / P1=0` 合格
- [ ] 監査記録作成・本計画書 `CLOSED PASS` 化・`main` 統合・`STATUS.md` / `NEXT-CONTEXT.md` 反映（作業枝では編集せず、`main` 統合時に更新する）
- **未検証明記**: 実クライアントでの最終目視確認・手触り確認（ユーザー担当）、本番配布 `distribution/client-installer/pins.json` への反映（`B-092` 別承認，本 split では未実施）、本番サーバー（`Desktop\26.2 - コピー`）への配備
