# Batch B-243c-6: 外部 Paper 26.2 プラグイン 全5分割 横断統合仕上げ（β70JAR統合・LP37権限一本化・全31本同時検証・正本反映）

- **状態**: `CLOSED PASS`（2026-12-20 全5分割β70JAR統合・LP 37権限一本化・全4自己テストPASS・`slot-2` 全31本同時2連続ライブPASS＆421件復元・実 `Desktop\26.2 beta` 70 JAR 再配備＆2連続起動スモーク＋LP 37権限H2永続確認・独立パトロール `P0=0 / P1=0` 完了）
- **作成日**: 2026-12-20
- **親計画 / 関連分割**:
  - 共通基盤: [B-243C-EXTERNAL-PAPER-PLUGINS](./B-243C-EXTERNAL-PAPER-PLUGINS.md)
  - 5分割（すべて `CLOSED PASS`・`main` 統合済み）: [B-243c-1](./B-243C-1-EXTERNAL-INFRA-PLUGINS.md) / [B-243c-2](./B-243C-2-EXTERNAL-VISUAL-MINING-PLUGINS.md) / [B-243c-3](./B-243C-3-EXTERNAL-LOGISTICS-VEHICLE-PLUGINS.md) / [B-243c-4](./B-243C-4-EXTERNAL-ADMIN-CHAT-PLUGINS.md) / [B-243c-5](./B-243C-5-EXTERNAL-UPGRADE-PLUGINS.md)
  - β配備基盤: [B-286-BETA-STAGING-26.2](./B-286-BETA-STAGING-26.2.md)
- **作業ブランチ / worktree**: `feat/b243c-6-beta-unification` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\b243c-6-beta-unification`
- **担当モジュール**: `distribution`（`stage-beta-26.2.ps1` 全5分割既定統合・LP `default` 37権限一本化・`test-b243c4` 日本語パス修正・自己テスト追随＆新設）／`docs`（本計画書・横断検証監査記録、および `main` 統合時の `STATUS.md` / `NEXT-CONTEXT.md` 反映）
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、`slot-1`（`Desktop\26.2`）、本番プレイヤーデータ、`secrets/`、`ai-worker/` 実秘密、`.env` の値は一切未接触・非出力。ボットは `fugubot1`〜`fugubot3` のみ（人間 OP 名 5 名不使用）。作業ブランチ上では `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集せず、`merge` リース取得後の `main` 統合時にのみ更新する。他稼働レーン（`B-277` `client-installer` 等、`B-296`、`B-304`）の編集ファイルには一切触れない。

---

## 1. 背景とゴール / 非ゴール

### 背景（5分割並列統合後の横断確認で検出した3点のギャップ）
1. **`stage-beta-26.2.ps1` / `Desktop\26.2 beta` の Split 反映差**: `B-243c-1`（8本）・`B-243c-3`（6本）・`B-243c-5`（更新6本）のみ既定配備となっており、`B-243c-4`（管理・チャット5本＋ブリッジ1本）は `-IncludeB243c4` 指定時のみ、`B-243c-2`（建築・見た目・採掘6本）は未接続。また LuckPerms `default` グループ権限シードが `configs/luckperms/default-group-seed.commands`（22行）と `configs/b243c/ImageFrame/luckperms-default-permissions.txt`（15行）に分かれている。
2. **`test-b243c4-admin-chat-configs.ps1` の日本語パス実行問題**: Windows `java.exe @argfile` が OS 既定 CP932 で引数ファイルを読む仕様により、`C:\Users\12100f\Desktop\じさく` のような非 ASCII パス配下で実行した際のみ `MiniMOTD` クラスパス解決が `NoClassDefFoundError` になる。
3. **全31 JAR 同時稼働検証＆正本ドキュメント更新**: 各分割監査で「未実施（他分割統合後）」と明記されていた全31本（＋ブリッジ）同時検証と、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` への B-243c 全分割完了記録が残っている。

### ゴール（ユーザー選択：案A 一括仕上げ）
1. `distribution/scripts/stage-beta-26.2.ps1`（純粋 ASCII・PS 5.1）に `Get-BetaB243cSplit2Artifacts`（6 JAR の size/SHA-256/SHA-512 厳格検証＋4プラグイン7設定シード配備）を追加し、`B-243c-4`（5 JAR＋`InteractiveChat-PacketEvents-1.3.2.jar`＋実運用シード）も既定有効へ昇格させ、既定実行で **全70プラグイン JAR（Fugu 32＋既存外部 5＋BetterModel 1＋B-243c 31＋IC-PacketEvents ブリッジ 1）** を配備できるようにする（後方互換のため `[switch]$IncludeB243c4` は維持し、個別除外用に `[switch]$SkipB243c2` / `[switch]$SkipB243c4` を追加）。
2. `distribution/configs/luckperms/default-group-seed.commands` に `B-243c-2` 合意済みの `ImageFrame` 一般プレイヤー 15 権限を統合し、全 **37 コマンド**の単一冪等シードに一本化する（`ImageFrame/luckperms-default-permissions.txt` は参照正本として保持し、`plugins/ImageFrame/` への不要テキスト混入は行わず `plugins/LuckPerms/fugu-default-group-seed.commands` に集約）。
3. `distribution/scripts/test-b243c4-admin-chat-configs.ps1` の `MiniMOTD` Java プローブを一時作業ディレクトリ内へのコピー＋相対 ASCII パス実行へ修正し、日本語パス（`Desktop\じさく` 等）配下でも **186/186 PASS** となるようにする。あわせて `test-b243c5-configs-and-scripts.ps1` の LP 行数検証を 37 行へ追随し、横断統合テスト `distribution/scripts/test-b243c6-beta-unification.ps1` を新設する。
4. **`slot-2` 全31 JAR（`-Split` 無指定）2回連続 2-Bot ライブ検証 PASS＋SHA-256 完全復元**、および **実 `C:\Users\12100f\Desktop\26.2 beta` 再配備（70 JAR）＋一時コピー先での 2回連続ヘッドレス起動スモーク＆LP 37権限 RCON 適用・H2 永続確認** を完了する。
5. 独立パトロール 4 体（Ember×3＋SubQ Savant×1）`P0=0 / P1=0` → 監査記録 `docs/audits/2026-12-20-B-243c-6-verification.md` → 本計画 `CLOSED PASS` → `main` 統合 → `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新＆使用済みローカル枝 `feat/b243c-*` 整理・worktree 片付けまで完遂する。

### 非ゴール
- 本番サーバー（`26.2 - コピー`）・`pins.json`・`artifacts.lock.json`・`stage-prod-26.2.ps1` への変更や本番配備（B-092 ゲート）。
- B-243c-1〜5 でユーザー合意済みの各プラグイン設定数値・Fugu Java ガード仕様の変更。
- 実クライアント目視確認の代替主張。

---

## 2. ロックした判断

1. **合意済み設定値・マニフェスト不変**: `distribution/manifests/b243c-external-plugins.json`（31 artifacts + 1 runtimeSupportArtifact）および各 Split で確定した設定ファイルの中身は一切変更しない。
2. **`B-243c-2` の β シード対象**: `ImageFrame`（`config.yml` のみコピーし、`luckperms-default-permissions.txt` はスキップ）、`InteractionVisualizer`（`config.yml`）、`Veinminer`（`settings.json`, `groups.json`, `blocks.json`, `enchantmentSettings.json`）、`magnetic`（`magnetic.json`）の 4 ディレクトリ計 7 ファイルとする（`Veinminer_Enchantment` は `Veinminer/enchantmentSettings.json` に同居、`TreeRecovery` は設定ファイルなし）。
3. **後方互換スイッチ**: `stage-beta-26.2.ps1` は `[switch]$IncludeB243c4` をパラメータ定義に残して既存呼び出し・`test-b243c4` との互換を 100% 維持しつつ、既定で `B-243c-1`〜`5` 全量を有効化する（除外したい場合のみ `-SkipB243c2` / `-SkipB243c4`）。
4. **実 `Desktop\26.2 beta` の保護と未起動クリーン維持**: 再ステージ前に既存 `Desktop\26.2 beta` を `%LOCALAPPDATA%\Temp\opencode\` 配下へ SHA-256 マニフェスト付きで退避する。ヘッドレス起動スモーク＆LP RCON 適用は一時コピー先で実施し、実 `Desktop\26.2 beta` にはワールド・DB・ログを生成させず未起動クリーン状態を保つ。

---

## 3. ファイル非重複の実装レーン分割（`opencode-go/muse-ember-1.1#max` 並列委譲）

- **Lane 1（βステージ全統合＆LP 37権限シード統合）**:
  - `distribution/scripts/stage-beta-26.2.ps1`（純粋 ASCII・PS 5.1：`Get-BetaB243cSplit2Artifacts` 追加、`B-243c-2` 6 JAR＋7 シード配備、`B-243c-4` 既定有効化＋`-IncludeB243c4` 後方互換＋`-SkipB243c2` / `-SkipB243c4`、`README.txt` 記載更新）
  - `distribution/configs/luckperms/default-group-seed.commands`（既存 22 行＋`ImageFrame` 15 行 ＝ 37 行へ統合、UTF-8 BOM なし・タブ 0）
- **Lane 2（`test-b243c4` 日本語パス対応修正・`test-b243c5` 37行追随・新規 `test-b243c6` 自動テスト）**:
  - `distribution/scripts/test-b243c4-admin-chat-configs.ps1`（`MiniMOTD` Java プローブで JAR/conf を `$probeDir` にコピーし `Push-Location $probeDir` 相対 ASCII パスで `@argfile` 実行）
  - `distribution/scripts/test-b243c5-configs-and-scripts.ps1`（`default-group-seed.commands` の期待行数 22→37 および `imageframe.*` 代表行検証へ更新）
  - `distribution/scripts/test-b243c6-beta-unification.ps1`（新規・純粋 ASCII・PS 5.1：全 5 Split 統合構文/ASCII/設定整合、LP 37 行と `ImageFrame/luckperms-default-permissions.txt` 15 行の完全一致、日本語名サブフォルダへのスクリプト配置相当での `MiniMOTD` プローブ非 ASCII 耐性テスト）

---

## 4. 検証・統合手順

1. Lane 1 / Lane 2 実装完了後、構文・ASCII 検査および `test-b243c-external-plugins.ps1`・`test-b243c4-admin-chat-configs.ps1`・`test-b243c5-configs-and-scripts.ps1`・`test-b243c6-beta-unification.ps1` を全実行 PASS。
2. `slot-2` 予約キュー経由で **全31 JAR 一括ライブ検証**:
   `distribution/scripts/verify-b243c-external-plugins.ps1 -Slot slot-2 -EvidenceDir "docs\audits\2026-12-20-b243c-6-all31-evidence"` → ライブ 2 回連続 PASS（全31プラグイン＋ブリッジ＋Fugu 回帰、`8804`・`8517` 非公開、Fugu/Via エラー 0）・SHA-256 完全復元・リース解放。
3. 既存 `C:\Users\12100f\Desktop\26.2 beta` を SHA-256 台帳付きで退避後、`stage-beta-26.2.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta"`（最新ビルド込み全70プラグイン JAR）を実行。さらに一時コピー先で **2 回連続ヘッドレス Paper 起動スモーク**（全70プラグイン有効・`enableErrorCount=0`・`fuguSevereCount=0`・`Plan` `127.0.0.1:8804` ループバック限定待受・`ImageFrame` `8517` 非待受）＋`apply-luckperms-default-seed.ps1` による **37 権限 RCON 適用＆H2 DB 永続確認** を実施し、証跡を `docs/audits/2026-12-20-b243c-6-beta-evidence/` に保存。
4. 独立パトロール 4 体（Read-Only：`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）で `P0=0 / P1=0` 合格。
5. 監査記録 `docs/audits/2026-12-20-B-243c-6-verification.md` 作成、本計画書 `CLOSED PASS` 化 → コミット → `merge` リース取得＆`check-main-clean` → `main` 統合 → `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新コミット → リース解放・`lane-done`・worktree 片付け・マージ済みローカル `feat/b243c-*` ブランチ整理。

---

## 5. 完了条件

- [x] `stage-beta-26.2.ps1` 全5分割（70プラグイン JAR）既定統合＆純粋 ASCII・PS 5.1 構文エラー 0
- [x] `default-group-seed.commands` 37 権限一本化（既存 22＋`ImageFrame` 15 一致）
- [x] `test-b243c-external-plugins.ps1`（68/68） / `test-b243c4-admin-chat-configs.ps1`（186/186、非 ASCII パス耐性含む） / `test-b243c5-configs-and-scripts.ps1`（27/27） / `test-b243c6-beta-unification.ps1`（23/23）全 PASS
- [x] `slot-2` 全31 JAR＋ブリッジ同時ステージでの 2-Bot ライブ検証 2 回連続 PASS・SHA-256 完全復元（421件＋外部台帳）・リース解放
- [x] 実 `Desktop\26.2 beta` 70 JAR（173ファイル）再配備＆マニフェスト全件 SHA-256 一致＋一時コピー 2 回連続ヘッドレス起動スモーク＆LP 37 権限適用・H2 永続確認 PASS
- [x] 独立パトロール 4 体＋P1修正後再監査 2 体 最終 `P0=0 / P1=0`
- [x] 監査記録・本計画 `CLOSED PASS`・`main` 統合（`f389fe2e`）・`STATUS.md` / `NEXT-CONTEXT.md` 完了反映・片付け
- **未検証明記**: 実クライアント（FuguCompanion 導入 Minecraft 実機）での各外部プラグイン画面・演出・操作手触りの最終目視確認（ユーザー担当）、`ChunkyBorder` の本番座標確定後の境界実設定、本番サーバー（`26.2 - コピー`）への B-092 ゲート配備
