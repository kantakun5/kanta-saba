# B-144: 経済全体改修 Wave 4（配備基盤の安全化＆全経済総合検証）

- **状態**: 実装中（2026-12-05 起票）
- **前提**:
  - `B-140`（Wave 0 緊急止血）CLOSED PASS
  - `B-141`（Wave 1 経済コア・国庫分離・Oracle・AI・Jobs 累積課税・報酬基盤）CLOSED PASS
  - `B-142`（Wave 2 `fugu-server-shop` → `fugu-villager-bridge` 完全統合・`FuguServerShop` 廃止）CLOSED PASS
  - `B-143`（Wave 3 全 13 モジュール堅牢化＆SINK 統一完遂）CLOSED PASS
- **根拠監査書**: `C:\Users\12100f\.opencode\plan\economy-full-audit-2026-12-04.md`（OP-01 / BUG-144）

---

## 1. 実装要件

### 1.1 `controller-set-desired.ps1` の `controlEpoch` 自動インクリメント（OP-01 / BUG-144）
- 従来の `[long]$ControlEpoch = 1` 固定上書きを廃止し、未指定（`$null`）時は自動算出する：
  - 既存の `controller\desired-state.json` と `plugins\FuguCore\fugu-core.db` の `control_contract`（Node.js `node:sqlite` `{ readOnly: true }` で安全読取。DB 不在時は JSON のみ、両方不在時は初回 `1`）の双方から現行 `(deploymentId, controlEpoch)` を取得する。
  - `maxEpoch = max(jsonEpoch, dbEpoch)` とし：
    - 目標 `deploymentId` が現行（DB 優先、無ければ JSON）と **一致** → `nextEpoch = maxEpoch`（同一バイナリ再適用で無意味な増加をしない）
    - 目標 `deploymentId` が **変化** → `nextEpoch = maxEpoch + 1`（`ControlPlane.adoptTx` の `STALE_CONTROL_EPOCH` / `INVALID_ARGUMENT` 起動失敗を根絶！）
    - 既存なし（初回）→ `nextEpoch = 1`
  - `-ControlEpoch` を明示指定した場合、既存 DB/JSON より小さい値や別 `deploymentId` かつ同 epoch の場合はエラー送出して安全停止（`-ForceEpoch` 等の明示がない限り破壊的巻き戻しを拒否）。
  - 書込は一時ファイル `desired-state.json.tmp` → 原子的置換（UTF-8 no BOM）。

### 1.2 `stage-prod-26.2.ps1` の事前自動バックアップ＆バージョン付き重複 JAR 掃除
- ターゲットへのファイル配置開始**前**に、既定で `plugin-backups\stage-YYYYMMDD-HHmmss\` へ以下を自動退避＋`manifest.json`（各ファイルの相対パス・サイズ・SHA-256・退避時の `deploymentId`/`controlEpoch`）を記録（`-SkipBackup` 指定時のみ省略）：
  - `plugins\Fugu*.jar`
  - `controller\desired-state.json`
  - `plugins\FuguVillagerBridge\traders.yml`
  - ※**プレイヤー DB（`fugu-core.db` 等）・`playerdata`・`bags.yml`・`secrets/`・`ai-worker/` は絶対にコピー・上書きしない**。
- `$StageNext` で `FuguCombat.jar` を配置する際、旧バージョン付き重複 JAR（`FuguCombat-*.jar`）が残留していれば削除して二重ロードを防止。

### 1.3 `rollback-26.2.ps1`（新規：安全な復元スクリプト）
- パラメータ: `-Target`（既定 `C:\Users\12100f\Desktop\26.2`）、`-BackupDir`（省略時は最新の `plugin-backups\stage-*` を自動選択）、`-AllowProduction`（本番 `26.2 - コピー` パスへの誤実行を既定拒否）、`-DryRun`（ファイル変更なしで復元計画を表示）。
- 事前安全チェック:
  - サーバー停止確認（ポート・ロックチェック）
  - 本番パス保護（`-AllowProduction` 必須）
  - `manifest.json` による全バックアップファイルの SHA-256 整合性検証（1 件でも破損していれば一切書き換えず中止）
- 復元処理:
  - バックアップ内の `plugins\Fugu*.jar`・`plugins\FuguVillagerBridge\traders.yml` を原状復元（**プレイヤー DB・`playerdata`・`bags.yml`・`secrets` には一切触れない**）。
  - `controller\desired-state.json` は、`fugu-core.db` の `control_contract.control_epoch` より小さくならないよう `deploymentId = backup.deploymentId` かつ `controlEpoch = max(dbEpoch, backupEpoch) + 1`（同一なら維持）で `controller-set-desired.ps1` 経由または直接 UTF-8 no BOM 原子的更新し、ロールバック後の `FuguCore` 起動で `STALE_CONTROL_EPOCH` にならないことを保証！

### 1.4 配備スクリプト自動検証テスト（`distribution/scripts/test-stage-epoch-rollback.mjs`）
- 一時ディレクトリ上にモック `fugu-core.db`（`control_contract` テーブル付き）・`desired-state.json`・モック JAR 群を構築し、以下を自動テスト：
  1. 初回実行（DB/JSON なし）→ `controlEpoch = 1`
  2. 同一 `deploymentId` 再実行 → `controlEpoch` 維持
  3. 別 `deploymentId` 変更 → `max(dbEpoch, jsonEpoch) + 1` 自動インクリメント
  4. JSON が古く `1` でも DB が `6` の場合 → `7` へ前進（OP-01 / BUG-144 完全解消）
  5. 明示 `-ControlEpoch` が DB より小さい場合 → 非 0 終了で安全拒否
  6. `rollback-26.2.ps1` の SHA-256 改ざん検知拒否、`-DryRun` 非変更、正常復元＋ロールバック後 epoch 前進、本番パス名（`26.2 - コピー` 相当）拒否、プレイヤー DB 未変更検証。

---

## 2. 総合検証・受け入れ条件（Wave 0〜4 総括）

1. `test-stage-epoch-rollback.mjs` 全テスト PASS ＋ 独立パトロール（Gemini 4 Neon）**P0: 0 / P1: 0 PASS**。
2. **全経済関連モジュール（22 モジュール）の単体テスト一括実行** 失敗 0。
3. **検証サーバー `26.2` での総合実機ライブ検証（主要経済シナリオ一式 2 回連続 PASS・`fuguVia=0`・スクショ証跡目視確認）**:
   - `b140-wave0-stopbleed`（緊急止血）
   - `tax`（Jobs 累積差分課税・SignShop 先ホールド 2%・Trade 2%）
   - `b142-shop-unification`（ショップ→村人完全統合・SINK・9 人体制・闇市・ガチャ景品ボーナス 0）
   - `b143-wave3-hardening`（ガチャ/UX 100% SINK・市場 Bundled Hold＆売却ネット払い・`/bukka`・看板店/取引保護）
   - `controller-set-desired.ps1` の実検証環境（`26.2`）での実 `deploymentId` 読取・dry/実動作確認（`controlEpoch` が巻き戻らないこと）
4. 本番 `C:\Users\12100f\Desktop\26.2 - コピー` 未変更、残留プロセス 0、検証報告書 `docs/audits/2026-12-05-B-144-verification.md` 作成＆`docs/STATUS.md` 更新。
