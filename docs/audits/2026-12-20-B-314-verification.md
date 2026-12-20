# B-314 検証・独立パトロール記録（経済提案既定 `jev-1.16.0` ＆ チャット要約既定 `kimi-k2.6` 更新）

- **状態**: `CLOSED PASS`（2026-12-20・独立パトロール 4 体全員 `P0=0 / P1=0`・`main` 統合 `acd04a9f`）
- **検証日**: 2026-12-20
- **計画書**: [B-314-JEV-1-16-AND-KIMI-K2-6-DEFAULTS.md](../batches/B-314-JEV-1-16-AND-KIMI-K2-6-DEFAULTS.md)
- **作業ブランチ**: `feat/b314-jev116-kimi-k26-defaults`

---

## 1. 保護境界・非接触確認

- **本番サーバー**: `C:\Users\12100f\Desktop\26.2 - コピー` および `distribution/client-installer/`（`pins.json` 含む）一切未接触。
- **人間用検証環境**: `C:\Users\12100f\Desktop\26.2`（`slot-1`）一切未接触。
- **秘密・人 OP 名保護**: 秘密値のログ出力・コミット 0 件。人 OP 名 5 名不使用。

---

## 2. 変更ファイル一覧（12 本）

### Lane A（`fugu-economy-proposal-worker` ＋ `distribution/live-test`）
1. `fugu-economy-proposal-worker/src/main/java/dev/fugu/proposal/worker/JevClient.java` — `DEFAULT_MODEL` を `"jev-1.16.0"` へ更新（Javadoc 同期、`--jev-model` 上書き互換・経済数値無変更）。
2. `fugu-economy-proposal-worker/src/test/java/dev/fugu/proposal/worker/JevClientTest.java` — `"jev-1.16.0"` 同期＋`defaultModelIsJev116AndNullOrBlankModelFallsBackToDefault` 追加。
3. `fugu-economy-proposal-worker/src/test/java/dev/fugu/proposal/worker/JevAssemblyTest.java` — `"jev-1.16.0"` 同期。
4. `fugu-economy-proposal-worker/src/test/java/dev/fugu/proposal/worker/EconomyProposalWorkerMainTest.java` — `"jev-1.16.0"` 同期＋`healthReportsDefaultJevModelUnlessOverridden` 追加。
5. `distribution/live-test/lib/fake-jev.mjs` — リクエスト検証＆応答モデル ID を `"jev-1.16.0"` へ同期。
6. `distribution/live-test/scenarios/ai-price.mjs` — 期待モデル ID を `"jev-1.16.0"` へ同期。
7. `distribution/live-test/scenarios/item-flows.mjs` — 期待モデル ID を `"jev-1.16.0"` へ同期。
8. `distribution/live-test/scenarios/holdings.mjs` — 期待モデル ID を `"jev-1.16.0"` へ同期。

### Lane B（`fugu-discord-hub`）
9. `fugu-discord-hub/src/main/resources/config.yml` — `kimi-model: kimi-k2.6` へ更新。
10. `fugu-discord-hub/src/main/java/dev/fugu/discord/hub/summary/KimiSummaryClient.java` — `null`/空白時フォールバックを `"kimi-k2.6"` へ更新。
11. `fugu-discord-hub/src/main/java/dev/fugu/discord/hub/FuguDiscordHubPlugin.java` — `getConfig().getString("kimi-model", "kimi-k2.6")` へ更新。
12. `fugu-discord-hub/src/test/java/dev/fugu/discord/hub/summary/KimiSummaryClientTest.java` — `"kimi-k2.6"` 同期＋`null`/空白フォールバック検証＆同梱 `/config.yml` 検証テスト追加。

---

## 3. 単体テスト＆JAR ビルド結果

- **コマンド**: `.\gradlew.bat :fugu-economy-proposal-worker:test :fugu-economy-proposal-worker:check :fugu-economy-proposal-worker:jar :fugu-discord-hub:test :fugu-discord-hub:check :fugu-discord-hub:jar --rerun-tasks --no-daemon`（JDK 25）
- **結果**: **`BUILD SUCCESSFUL`**
  - `fugu-economy-proposal-worker`: **4 suites / 59 tests / 0 failures / 0 errors**
    - `FuguEconomyProposalWorker-0.1.0-S11.jar` (`SHA-256: 77A41BE129EE1304BD992C2D433252CE4C8A1157A1FBA15D0477D22B3985B423`)
  - `fugu-discord-hub`: **38 suites / 359 tests / 0 failures / 0 errors**
    - `FuguDiscordHub-0.1.0-S4.jar` (`SHA-256: 47A584BCE4DC03D0BD84027C7B3D4E75F9A3179CCE3D9030BBD15D96EC4BA2EE`)

---

## 4. ライブテスト 2 回連続 PASS（`slot-2` 予約キュー `res-be142051125f` / `lease-e8911f4114a6`）

`slot-2` 予約・排他リース取得下にて新 `FuguDiscordHub-0.1.0-S4.jar` および新 `FuguEconomyProposalWorker-0.1.0-S11.jar` を用いて `live-test.ps1 -Scenario ai-price` を 2 回連続実行し、終了時に `FuguDiscordHub.jar`・`server.properties`・`ops.json`・対象 `config.yml` の SHA-256 完全一致復元を確認のうえリースを解放した。

| ラン | 結果 | ステップ | `fuguOrViaErrorCount` | 確認モデル / 適用結果 | 証跡 |
|---|---|---:|---:|---|---|
| Run 1 (`23:18〜23:19 JST`) | **PASS** | `6/6` | **0** | `/health` `model=jev-1.16.0`、`minecraft:amethyst_block` `40.0->40.8`、`warnings=jev-1.16.0`、2 回目 `COOLDOWN` | [ai-price-run1.json](2026-12-20-B-314-evidence/ai-price-run1.json) (`SHA-256: EABADA0C928D363F1552CA430903659B12AA0EF9F787E030105C038F9D1BCBB6`) |
| Run 2 (`23:19〜23:20 JST`) | **PASS** | `6/6` | **0** | `/health` `model=jev-1.16.0`、`minecraft:amethyst_cluster` `40.0->40.8`、`warnings=jev-1.16.0`、2 回目 `COOLDOWN` | [ai-price-run2.json](2026-12-20-B-314-evidence/ai-price-run2.json) (`SHA-256: 3DBC21BFE5E2509C96FB89B003F01E1E18601DB3BDD73016F94E33EACA707409`) |

- 実 API 通信確認（先行実施済み）: TypeSafe `api.typesafe.ai/v1/systemone` (`jev-1.16.0`) **HTTP 200 OK**（424 ms）、Moonshot `api.moonshot.ai/v1/chat/completions` (`kimi-k2.6`) **HTTP 200 OK**（日本語要約 `content` 正常抽出）。

---

## 5. 独立 Read-Only パトロール 4 体結果

| パトロール | モデル | 担当範囲 | 判定 | 指摘 |
|---|---|---|---|---|
| **Patrol #1** (`ses_d6c38d142ffe0vrf8ucWsN4mpw`) | `opencode-go/muse-ember-1.1#max` | `JevClient`・`EconomyProposalWorkerMain`・`JevAssembly`・`ProposalSchemaValidator` | **PASS (`P0=0 / P1=0 / P2=0`)** | `DEFAULT_MODEL="jev-1.16.0"`、`--jev-model` 上書き維持、スキーマ検証適合、経済数値退行ゼロ・秘密 redact 維持を確認 |
| **Patrol #2** (`ses_d6c38d13dffet6E1OgGNuOKdf5`) | `opencode-go/muse-ember-1.1#max` | Jev 単体テスト 3 本＋`live-test` 4 本 | **PASS (`P0=0 / P1=0 / P2=1`)** | 既定モデル・null/空白・`/health`・`--jev-model` 上書き検証、リソース close、4 シナリオ/fake-jev の `jev-1.16.0` 完全整合を確認（P2 1件: `item-flows`/`holdings` の `last-request` 直接 assert 追加提案・非ブロッキング） |
| **Patrol #3** (`ses_d6c38d132ffen93KR49NngWECm`) | `opencode-go/muse-ember-1.1#max` | `FuguDiscordHub`（`config.yml`・`KimiSummaryClient`・`SummaryJson`・`FuguDiscordHubPlugin`・単体テスト） | **PASS (`P0=0 / P1=0 / P2=1`)** | 3 箇所すべての `kimi-k2.6` 統一、上書き互換、`reasoning_content` に対する `SummaryJson.messageContent` の構造的安全性、秘密非露出を確認（P2 1件: `reasoning_content` 先行 JSON の単体テスト追加提案・非ブロッキング） |
| **Patrol #4** (`ses_d6c38d128ffePK0IBl3GB3g25Q`) | `opencode-go/subq-savant-1.4-free#max` | 異種モデル横断監査（全 12 ファイル差分・旧値残存・リソース・文字コード・秘密） | **PASS (`P0=0 / P1=0 / P2=2`)** | 計画書との完全一致、旧値残存ゼロ（否定 assert 除く）、UTF-8 明示、秘密非出力を確認（P2 2件: 空文字 `""` ケース追加・テスト内 `JevClient` close 提案・非ブロッキング） |
