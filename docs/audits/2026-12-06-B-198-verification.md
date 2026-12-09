# B-198 総合検証レポート

- 日付: 2026-12-06 / 2026-12-07
- 対象バッチ: `docs/batches/B-198-RAID-ITEM-PIXEL-TEXTURES.md`
- ブランチ / worktree: `feat/b198-raid-item-textures`（`C:\fugu-wt\wt-b198-raid-item-textures`）
- 総合判定: **ALL GATES PASS**

---

## 1. 単体テスト＆ビルド検証

- コマンド: `.\gradlew.bat :fugu-raid:test :fugu-raid:jar :fugu-companion-fabric:compileClientBotJava --no-daemon`
- 結果: **BUILD SUCCESSFUL**（`:fugu-raid:test` **418/418 PASS**）
- 新設 `RaidItemModelsTest`（5 テスト）の検証項目:
  1. 遺物 25 種すべての `fugu_raid:<id>` 付与・光沢（Tier 4〜5 のみオン）・`RaidLootTag.clearToVanilla()` 後の `itemModel` ＆鑑定 PDC 保持
  2. 戦術 5 種（ソナー使用回数含む）＋レイド鍵 1 種の `fugu_raid:*` 付与・光沢オフ、および `RaidSealedTomeItems`（スキル封印書）の完全無変更確認
  3. `RaidPeddlerGui` 3 オファー（戦術パック・ソナー＆蘇生セット・レイド鍵）へのカスタムモデル同期、および `RaidItemShowcaseGui` 全 31 種配置整合性
  4. 展示コマンド悪用防止（非 OP 拒否・全クリック種別およびドラッグ全キャンセル・`runId="showcase"` 全 9 件・闇市ザン／ロビー換金 ¥0・行商人別ラン拒否・本番レイド鍵拒否）
  5. Java 正本 31 種 ↔ `distribution/resourcepack/fugu-gacha/assets/fugu_raid/{items,models/item,textures/item}` 93 ファイルの 1 対 1 JSON/PNG 16×16 検証

---

## 2. リソースパック生成・ZIP 整合性検証

- コマンド: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\build-gacha-resourcepack.ps1`
- 成果物: `distribution/resourcepack/FuguGachaTickets.zip`（コミット対象外・検証配備用）
- 検証結果:
  - `SHA1`: `fdfc965acf2041a84ad6dc8ec0bee198a34db06e`
  - `fugu_raid` 同梱エントリ数: **93 件**（`items/` 31 + `models/item/` 31 + `textures/item/` 31）
  - バックスラッシュ区切りエントリ: **0 件**
  - 既存ガチャチケ / メールボックスアセット（`paper` 系含む）: **無破壊維持**（`has_paper=True`）
  - `pack.mcmeta`: `min_format: 88, max_format: 88`（Minecraft 26.2 準拠）

---

## 3. 実機ライブテスト（`live-test.ps1` 2 回連続 PASS）

- 対象スロット: `slot-3`（`%LOCALAPPDATA%\fugu-verify\slot-3`、最新 `FuguRaid.jar`＋`FuguGachaTickets.zip` 配備）
- シナリオ: `live-test.ps1 -Scenario b173-raid-abyss-events`
  - **Run #1**: `20261207-001417-slot-3-p21452-b173-raid-abyss-events.json` — `pass=true`, `steps=5/5`, `fuguVia=0`, `EXIT=0`
  - **Run #2**: `20261207-001622-slot-3-p32652-b173-raid-abyss-events.json` — `pass=true`, `steps=5/5`, `fuguVia=0`, `EXIT=0`

---

## 4. 実クライアント OpenGL 撮影（`real-client-test.ps1` PASS）

- ラン ID: `20261207-002702-slot-3-p4820-raid-reborn`（`slot-3`, port `1125`, RCON `25577`, bot `fugubot1`）
- 結果: `pass=true`, `timedOut=false`, `clientExitCode=0`, `reportPass=true`, `steps=12/12 PASS`, `screenshotsCount=10`, `serverErrorCount=0`, `serverFuguErrorCount=0`, `restoreOk=true`
- リソースパック実機適用確認:
  - サーバー内蔵 `FuguGacha` HTTP（ポート 8365）より `FuguGachaTickets.zip`（`SHA1=fdfc965acf2041a84ad6dc8ec0bee198a34db06e`）をクライアントが自動ダウンロード・適用。
  - クライアントログ（`run-bot/logs/latest.log`）上の `fugu_raid` 関連警告・モデル欠損エラー: **0 件**。

---

## 5. 独立監査サマリ

- 独立コード・セキュリティパトロール（`docs/audits/2026-12-06-B-198-patrol.md`）: **PASS（P0: 0 / P1: 0 / P2: 2 全対処）**
- 独立マルチモーダル Visual QA（`docs/audits/2026-12-06-B-198-visual-qa.md`）: **PASS（P0: 0 / P1: 0 / P2: 0）**
