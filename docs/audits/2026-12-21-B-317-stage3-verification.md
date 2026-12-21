# B-317 Stage 3 実ベータ配布先配置 検証記録

- **作成日**: 2026-12-21
- **状態**: `STAGE 3 PASS（実ベータ配布先配置＆検証・独立パトロール完了）`
- **基準 `main` コミット**: `e07efa9777cbd3ace71f3257f13e8afbff2f56a3`
- **実行コマンド**: `distribution\scripts\build-beta-client-installer.ps1 -OutputDir "C:\Users\12100f\Desktop\26.2 beta\client-installer-beta" -CleanOutputDir -SkipDownload`［`-SkipBuild` 不使用＝最新 `main` から `:fugu-companion-fabric:jar` フルビルド］
- **親計画書**: [B-317-BETA-CLIENT-ONECLICK-INSTALLER.md](../batches/B-317-BETA-CLIENT-ONECLICK-INSTALLER.md)
- **親検証記録**: [2026-12-21-B-317-verification.md](2026-12-21-B-317-verification.md)
- **証跡**: [stage3-verify-result.json](2026-12-21-B-317-stage3-evidence/stage3-verify-result.json) / [build-stage3.log](2026-12-21-B-317-stage3-evidence/build-stage3.log) / [test-b317-run1.log](2026-12-21-B-317-stage3-evidence/test-b317-run1.log) / [test-b317-run2.log](2026-12-21-B-317-stage3-evidence/test-b317-run2.log)

---

## 1. 実ベータ配布先への配置成果物

配置先は `C:\Users\12100f\Desktop\26.2 beta\client-installer-beta` で、成果物は以下の 3 ファイルである。

| ファイル | bytes | SHA-256 |
|---|---:|---|
| `FuguBetaInstaller.zip` | 58,245,294 | `41b01aa3b2f979e1c54250e0482db3a60a800352d6ade18ce43828d9a760797d` |
| `FuguBetaInstaller.zip.sha256` | 88 | `6361f07d547a7b034b55b4746d7b8160e8aeaf15cbc932eb0f2e883ce3bf2210` |
| `beta-installer-build-summary.json` | 1,129 | `20eaf4cb9a645498ede6b6cb349f32ca9b89006af5356fc7dba2378724950e19` |

`FuguBetaInstaller.zip.sha256` の行内容は `41b01aa3b2f979e1c54250e0482db3a60a800352d6ade18ce43828d9a760797d  FuguBetaInstaller.zip` で、`beta-installer-build-summary.json` の `zipSha256` も同一値である。

`beta-installer-manifest.json` 要約（`stage3-verify-result.json` の `manifest`）:

- `sourceCommit`: `e07efa9777cbd3ace71f3257f13e8afbff2f56a3`
- `packVersion`: `0.1.0-beta.20261221`
- `memoryGb`: `6`
- `includeVoxy`: `true`
- `modCount`: `12`
- `configCount`: `2`
- サーバー 2 件: `Fugu Beta`（`mc.knt5.com`、`acceptTextures=1`）＋ `Fugu Beta LAN`（`192.168.11.10`、`acceptTextures=1`）

---

## 2. 最新 FuguCompanion（B-304＋B-237 込み）収録・非汚染確認

- `BOT_HITS=0` / `JIJ_BOT_HITS=0`（`botHits=0` / `jijBotHits=0`）。
- 実クラス収録確認: `AdventureGuideScreen`・`MenuReturnCoordinator`・`HubBackButtons`・`HubMenuReturnGuard`・`VanillaStationOverlay` はいずれも `true`。

`client-mods-beta` との全 14 ファイルクロスチェック結果（`totalChecked=14` / `exactShaMatches=10` / `equivalentMatches=4` / `realMismatches=0`）:

- 外部ピン 10 JAR は SHA-256 完全一致: `fabric-api-0.156.0+26.2.jar`、`sodium-fabric-0.9.4+mc26.2.jar`、`yet_another_config_lib_v3-3.9.12+26.2-fabric.jar`、`fabric-language-kotlin-1.14.4+kotlin.2.5.0.jar`、`swinginglanterns-fabric-26.2-2.1.3.jar`、`better-boat-movement-3.2.0-26.1+fabric.jar`、`legacyfreecam-fabric-2.0.0+mc26.2.jar`、`NotEnoughGlints-1.5.5-mc26.2-Fabric.jar`、`voxy-0.2.19-beta.jar`、`voxy-server-side-fabric-0.24.0.jar`。
- `mods/FuguCompanion-0.1.6-S9.jar`: 全クラス 100% バイト一致かつ JiJ 内 `motions/*.json` 13 件の LF/CRLF 改行差のみ（`classes_100pct_identical_eol_only_in_13_json_resources`）。
- `mods/fugu-voxy-sodium094-compat-1.0.0.jar`: 内部全エントリ 100% バイト一致かつ ZIP タイムスタンプ差のみ（`zip_entries_100pct_byte_identical_timestamp_only`）。
- config 2 本（`config/fabric_loader_dependencies.json`、`config/voxy-config.json`）: 改行差のみで内容 100% 同一（`normalized_eol_100pct_identical`）。
- まとめ: `realMismatches=0`。

---

## 3. 配置済み実 ZIP 展開からの合成 E2E ＆自動テスト 2 回連続 PASS

配置済み実 ZIP 展開からの合成 E2E（`syntheticE2EFromPlacedZip`）は全項目を満たした。

- `exitCode=0`
- `prodProfileUnchanged=true`
- `betaProfileOk=true`
- `updateCheckFalse=true`
- `installedModJars=12`
- `installedModMismatches=0`
- `installedConfigMismatches=0`
- `serversDatExists=true`
- `hasMcKnt5=true`
- `hasLanIp=true`

自動テスト `node distribution/scripts/test-b317-beta-client-installer.mjs` は **59/59 PASS を 2 回連続**で確認した（`test-b317-run1.log` / `test-b317-run2.log`）。

---

## 4. 実ベータ保全・保護境界の遵守確認

- `Desktop\26.2 beta` 既存 597 ファイルは `changedCount=0` / `removedCount=0` で不変であり、追加は `client-installer-beta/` の 3 ファイルのみ、計 600 件となった。
- `configure-beta-runtime.ps1 -AllowBeta -CheckOnly`: `READY`（`adventurePlazaEnabled=true`、`paperHeap=16G`、`opsCount=5`）。
- `configure-console-target.ps1 -AllowBeta -CheckOnly`: `READY`。
- `distribution/client-installer/` 全 41 ファイルの SHA-256 は不変（`clientInstallerUnchanged=true`、`clientInstallerFileCount=41`）。
- 本番 `26.2 - コピー`・`slot-1`〜`3`・秘密・人 OP 名は非接触。

---

## 5. 独立パトロール

- 異種混成 Read-Only パトロール 2 体を実施し、双方 **PASS** を取得した。
- **班1（`opencode-go/muse-ember-1.1#max` / `ses_d6a1883e5ffe8S3ZIC9Jxkfi8X`）**: **PASS**（`P0=0 / P1=0 / P2=0 / P3=1`）— 実ベータ `client-installer-beta/` 3 ファイルのサイズ・SHA-256 実測再計算、`-SkipBuild` 未使用のフルビルド確認、既存 597 件不変・`distribution/client-installer/` 非接触・保護境界をすべて一致確認（P3: ビルドログ単体には `distribution/client-installer/` 不変の記述なし、`stage3-verify-result.json` と検証記録で担保）。
- **班2（`opencode-go/subq-savant-1.4-free#max` / `ses_d6a1883e3ffe2BiDmWdKovXqQ6`）**: **PASS**（`P0=0 / P1=0 / P2=1 / P3=2`）— 証跡 4 本と文書 5 本の全数値・SHA-256・manifest・14 件クロスチェック・合成 E2E・59/59×2 回・600 件実測・秘密/人 OP 名非露出・未検証境界を突合一致。検出された P2-1（`B-317` 計画書と親検証記録の LF→CRLF 化）および P3-2（`NEXT-CONTEXT.md` §5 の旧 Stage 3 待機表記）はコミット前に解消済み（P3-1 は自動テストログ内日本語パス表示の文字化けのみで 59/59 判定に影響なし）。

---

## 6. 未検証事項・次段階

- 実 `.minecraft` / 公式 Minecraft Launcher での友達 PC 相当の最終目視・手触り確認［ユーザー担当］。
- 実ベータ初回起動＆Playit 多人数接続確認。
- Stage 4 本番 `pins.json` / `knt5.com` 反映［その会話の明示 OK まで完全待機］。
