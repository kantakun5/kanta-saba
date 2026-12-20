# B-286: βテスト用サーバー配備（`Desktop\26.2 beta`・全モジュール＋ゲートウェイ）

- **状態**: `CLOSED`（2026-12-19・検証 PASS / 独立パトロール 4 体 P0=0/P1=0）
- **作成日**: 2026-12-19
- **更新**: 2026-12-19（起動スモークでの判明を反映: FuguCore 独立起動シード・外部台帳パス・FuguBlocks β除外〔ユーザー確定〕・FuguSignShop 空保存バグ付随修正・検証完了）
- **結果**: `C:\Users\12100f\Desktop\26.2 beta` に 108 ファイル（41 プラグイン jar＝Fugu 31＋外部9＋BetterModel、FuguBlocks なし）を配備。全マニフェスト SHA-256 一致、秘密/ワールド/DB/ログ混入 0。単体テスト一式 9,430 tests / failures 0 / errors 0 / skipped 6、ヘッドレス起動スモーク 2 回連続 PASS（FuguCore ACTIVE・claim 台帳継続・FuguSignShop エラー 0）、独立パトロール 4 体（Ember×3＋Savant×1）全 PASS。詳細 [検証記録](../audits/2026-12-19-B-286-beta-staging-verification.md) / [証跡](../audits/2026-12-19-B-286-evidence/)。実クライアント/ゲーム内検証・ゲートウェイ実起動は未検証。`main` 統合 `28450714`（2026-12-20・main `b125498d` 取り込み、ShopStore 競合は main 側同一修正採用＋回帰テスト2件維持、`:fugu-sign-shop:test` 104 tests PASS）。
- **ユーザー要望（2026-12-19）**: 「βテストをするので `C:\Users\unnti\OneDrive\Desktop\26.2 beta` に構築したやつをぶち込む準備をしてほしい」→ 質問ツールで確認し、実際の配備先はこのPCの `C:\Users\12100f\Desktop\26.2 beta`（新規作成・空）に確定。
- **ユーザー確定仕様（質問ツール回答）**:
  1. 配備先: `C:\Users\12100f\Desktop\26.2 beta`（このPCのデスクトップ、新規・空）
  2. 含める範囲: **ゲートウェイ等も含む**（サーバー一式＋Companion＋MediaGateway / MapGateway / EconomyProposalWorker の雛形。秘密は含めない）
  3. ワールド/DB/設定: **新規ワールド・新規DB・既定設定**（秘密情報なしで起動可能）
  4. ビルド基準: **現行 main 全モジュール**（`6509c10b` / B-284 まで。FuguLife・FuguTV を含む。追加調査後に FuguBlocks は完全除外で確定）
- **設計メモ**: [docs/audits/2026-12-19-B-286-beta-staging-design.md](../audits/2026-12-19-B-286-beta-staging-design.md)
- **作業ブランチ / worktree**: `feat/b286-beta-staging` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b286-beta-staging`（起点 `main` `6509c10b`）
- **担当モジュール**: `distribution`, `docs`, `fugu-sign-shop`（新規スクリプト追加＋付随修正の `ShopStore.java`/`ShopStoreTest.java` のみ変更。他の既存ファイルは無変更）
- **保護対象**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 Gateway/playit 設定・本番 DB/playerdata/`bags.yml`・`secrets/`・`*.secret`・API キー・webhook URL・`ai-worker/` 実体には一切触れない・出力しない。

---

## 1. ゴール / 非ゴール

### ゴール
- 新規スクリプト `distribution/scripts/stage-beta-26.2.ps1` を追加し、現行 `main` の Fugu プラグイン 31 本（FuguBlocks 除外）＋Companion＋ゲートウェイ 3 種＋外部固定プラグイン＋BetterModel＋設定シード＋リソースパック 5 種を、**空の新規フォルダ** `C:\Users\12100f\Desktop\26.2 beta` に安全に配備する。
- 配備結果を実行し、同梱マニフェスト（`fugu-beta-stage.json`）と検証記録で全ファイルの SHA-256 を追跡可能にする。
- サーバーは秘密情報なしで既定設定のまま初回起動できる（新規ワールド/DB は初回起動時に生成）。ゲートウェイは設定雛形と `.example` のみ同梱し、実秘密は利用者が後から配置する。
- 検証（単体テスト一式・構文/静的検査・独立パトロール 4 体・ヘッドレス起動スモーク）を実施し、結果と証跡を `docs/audits/` に保存する。

### 非ゴール
- 本番 `26.2 - コピー`・`pins.json`・本番 Gateway/playit 設定・既存スロット（`Desktop\26.2`, `slot-2`, `slot-3`）の変更。
- `distribution/scripts/stage-prod-26.2.ps1` ほか既存スクリプトの改修（触らない）。
- 秘密情報（Discord Bot Token / API キー / webhook URL / ゲートウェイ秘密）の生成・同梱・コピー。
- ゲートウェイ 3 種の実起動・実接続確認（秘密未設定のため雛形配置まで）。
- βサーバーへの実クライアント接続・ゲーム内操作検証・Visual QA（本バッチでは**未検証**と明記。ユーザーが実施）。
- クライアントインストーラー（`distribution/client-installer`）および `pins.json` の更新。
- 本番配備・`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の作業ブランチ上での編集。

---

## 2. ロックした判断

| 項目 | 決定 | 理由 |
|---|---|---|
| 配備先パス | `C:\Users\12100f\Desktop\26.2 beta`（スクリプトは `-Target` で変更可・既定はデスクトップの `26.2 beta`） | ユーザーがこのPCに新規作成した実パス。当初の `unnti` パスは存在しなかった |
| 既存 stage-prod の扱い | 無変更。β専用の新規スクリプト `stage-beta-26.2.ps1` を追加 | stage-prod は infra state・maintenance FSM・slot 制約に結合し、βの空フォルダへは使えない |
| 対象の上書き | **空フォルダ/新規のみ許可**。既存ファイルがある場合は拒否 | 新規ワールド/DB 前提・既存データ保護。再実行は対象を空にしてから |
| プラグイン構成 | **31 Fugu プラグイン**（`FuguLife.jar` を含む。**`FuguBlocks` は完全除外**）＋Companion jar | ユーザー選択「現行 main 全モジュール」→追加調査で FuguBlocks は隔離検証専用設定必須＋`CoexistenceGate` が FuguSignShop/FuguEnchantBridge/FuguCombat 有効時に起動を拒否することが判明。ユーザーへ再確認し「完全に除外」で確定（2026-12-19） |
| 独立起動シード | `controller/desired-state.json` = `{"deploymentId":"deploy-s3-paper-26.2-87","controlEpoch":1,"desiredState":"ACTIVE"}` を同梱。`plugins/FuguCore/config.yml` の `claim-proofs.external-ledger-path` を `"../fugu-core-ledger-beta/restore-ledger.jsonl"` に設定 | 起動スモークで未設定だと FuguCore が MAINTENANCE になり economy/Vault/login-reward 無効＋claim 系 OFF になることを確認。新規ワールド/DBでも既定設定のまま全機能が有効になる最小シード。台帳は配備先の外側（兄弟フォルダ）に初回起動時自動作成 |
| 外部プラグイン | stage-prod が配置する固定 9 種（VaultUnlocked / LuckPerms / PAPI / TAB / DiscordSRV / LevelledMobs / CMILib / Jobs / AxMinions）＋BetterModel 3.4.1 | 既存スタック＋3D ボス表現（BetterModel は `distribution/third-party` と `artifacts` に同一 jar あり・設定モデル 17 ファイルも既存）。QuickShop/Via/MythicMobs/旧 GSit 等は対象外 |
| リソースパック | 既存ビルドスクリプトを隔離ディレクトリで実行し 5 ZIP＋Unified manifest を `resourcepacks/` と `media-gateway/packs/` に配置 | stage-prod と同一方式・リポジトリツリーを書き換えない |
| 設定シード | stage-prod の非本番シードを踏襲（FuguCore/FuguMap/FuguTv/FuguAuction/traders/TAB/LevelledMobs/AxMinions/BetterModel models）＋必要に応じ `FuguLife/config.yml` をリソース既定からシード | 既定値は既存どおり。数値・新規仕様は増やさない |
| `server.properties` | stage-prod 既定テンプレートと完全同一: `online-mode=false`, `max-players=20`, `spawn-protection=0`, `motd=Fugu 26.2`, `server-port=25565`, `view-distance=10`, `simulation-distance=8`。`eula.txt`=`eula=true` | 新規・既定設定のユーザー選択。新しい数値は決めない。※同じPCで本番が 25565 を使う場合の競合は README に注意書きのみ |
| 秘密情報 | 一切同梱しない。ゲートウェイは `.example` のみ。`start-*.bat` は秘密未配置なら終了する既存挙動 | 秘密秘匿ルール厳守。ユーザー回答「秘密設定は別途」 |
| ランチャー | `start.bat` / `start.ps1` はモノレポ参照・`.fugu-infra` ゲート・patchnotes/tunnel 起動なし。Java は `JAVA_HOME`→`C:\fugu-work\tools\jdk-25`→PATH の `java` の順で解決。JVM 引数は `fugu-paper-jvm.ps1` を流用 | 対象はこのPCのデスクトップ。ポータブル化しつつ本PCですぐ起動可能に |
| 付随修正（起動スモーク2回目で発見） | `fugu-sign-shop` の `ShopStore.save()` を最小修正: 店舗 0 件のとき有効な空 YAML（`shops: {}`）を書く（現状は 0 バイトの `shops.yml` を書き、次回起動で「empty file」→ read-only になる新規サーバー初回終了バグ）。単体テスト追加 | βの新規サーバーで初回停止後に看板店が read-only 化するのを防ぐ。既存破損検出（0 バイトは read-only）は維持し、保存形式のみ修正 |
| ゲートウェイ | `media-gateway/`（非 production 起動）、`map-gateway/`（stage-prod と同一引数雛形）、`ai-worker/`（stage-prod と同一引数雛形）を同梱。自動起動はしない | ユーザー選択「ゲートウェイ等も含む」。秘密は利用者が後から配置 |
| ワールド/DB | ステージ時は含めない。初回起動時に新規生成 | 新規ワールド・新規DBのユーザー選択 |
| 配備方式 | 一時ディレクトリで構築・自己検証後に空の対象へコピー。失敗時は対象を汚さない | 中途半端な配備防止 |
| マニフェスト | `fugu-beta-stage.json` に `sourceCommit`・同梱物 SHA-256/サイズ・省略事項を記録 | 検証・再現性・監査証跡 |

---

## 3. 手順 / レーン分割

### レーン 1（実装・`ember-max` 1 体）
- 追加ファイル: `distribution/scripts/stage-beta-26.2.ps1`（新規のみ、既存スクリプト無変更）
- スクリプト要件:
  1. PowerShell 5.1 互換・ASCII のみ（日本語リテラルを書かない）。`fugu-env.ps1` / `fugu-paper-jvm.ps1` / `merge-levelledmobs-rules.ps1` と既存リソースパックビルドスクリプトを再利用。
  2. 事前ガード: 本番パス/リポジトリ配下/slot-1/slot-2/slot-3/secrets/`distribution/client-installer` を拒否。対象が存在し中身が 1 件以上なら拒否。lock の `localPath` 全件 SHA-256 検証。
  3. ビルド: 31 プラグイン（`fugu-core-plugin`, `fugu-auction`, `fugu-bags`, `fugu-combat`, `fugu-command-hub`, `fugu-cooking`, `fugu-crafting`, `fugu-discord-hub`, `fugu-enchant-bridge`, `fugu-fishing`, `fugu-gacha`, `fugu-holdings`, `fugu-jobs-bridge`, `fugu-jukebox`, `fugu-life`, `fugu-lounge`, `fugu-map`, `fugu-market`, `fugu-media-bridge`, `fugu-minion-bridge`, `fugu-mob-bridge`, `fugu-player-ux`, `fugu-potions`, `fugu-proposal-bridge`, `fugu-raid`, `fugu-rpg`, `fugu-sign-shop`, `fugu-soundboard`, `fugu-trade`, `fugu-tv`, `fugu-villager-bridge`。**fugu-blocks は含めない**）＋`fugu-companion-fabric:jar`＋`fugu-map-gateway:jar`＋`fugu-media-gateway:jar`＋`fugu-economy-proposal-worker:jar` を worktree の `Get-FuguBuildRoot` へ。
  4. 配置: `paper.jar`、外部 9 種＋`bettermodel-3.4.1-paper.jar`、31 Fugu jar（計 41 jar）、`client-mods/FuguCompanion.jar`、設定シード群、`BetterModel/models/*`、`FuguLife/config.yml`、**`controller/desired-state.json`**、**`FuguCore/config.yml` の `claim-proofs.external-ledger-path` 書き換え**、リソースパック 5 種＋manifest、ゲートウェイ 3 種の jar/bat/`.example`、`media-gateway/packs/`、`eula.txt`、`server.properties`、`start.bat`、`start.ps1`、`README.txt`、`fugu-beta-stage.json`。
  5. 秘密ファイル・ワールド・DB・ログ・`.fugu-infra`・`controller/desired-state.json` 以外の controller ファイルを含めない。`.example` 以外の `*.secret` / `*.url` / `*api-key*.txt` / `proposal-secret.txt` を作らない。
  6. 付随修正: `fugu-sign-shop/src/main/java/dev/fugu/signshop/ShopStore.java` の `save()` で店舗 0 件時に有効な空 YAML（`shops: {}`）を保存するよう修正し、`ShopStoreTest` に「空店舗を保存→再読込で read-only にならない」回帰テストを追加（0 バイト破損検出テストは維持）。`:fugu-sign-shop:test` 全実行・`FuguSignShop.jar` 再ビルド後に β を再配備し、2 回起動スモークで `FuguSignShop` エラー 0 を確認する。
  6. 一時ディレクトリで全構築 → 必要ファイル存在・禁止ファイル不在・マニフェスト生成を確認 → 対象（空であることを再確認）へコピー。
- 実装係はスクリプト作成後、`C:\Users\12100f\Desktop\26.2 beta` へ実際に配備するところまで実施（失敗時は原因修正し、空の対象へ再配備）。自己検証（合否判定）はしない。

### レーン 2（検証・指揮官＋独立パトロール 4 体）
- パトロール 4 体を並列実行（対象を分割・Read-Only・自己検証禁止）:
  - Ember ×3: (A) スクリプト安全性（保護パス拒否・秘密非取扱・上書き防止・lock 検証・一時退避）、(B) 配備物整合（41 jar〔31 Fugu＋外部9＋BetterModel〕/設定シード/RP/ゲートウェイ/マニフェスト・欠落/余剰）、(C) 既存互換性（stage-prod等の既存ファイル無変更・実装が計画/設計メモに一致・日本語ドキュメント正確性）。
  - SubQ Savant ×1: 独立観点でスクリプトと配備結果を横断再確認（P0/P1 の見落とし探索）。
- 指揮官による機械検証: 対象ファイル一覧・SHA-256 照合、禁止ファイル不在、`pins.json`・本番・既存スロット非接触（`git status` 等）、PowerShell 構文検査。
- 単体テスト一式: 全 55 Gradle モジュール `test` を実行し `docs/audits/2026-12-19-B-286-unit-tests.log`（修正後再実行は `...-unit-tests-final.log`、`:fugu-sign-shop:test` は `docs/audits/2026-12-19-B-286-evidence/signshop-test-run.log`）に保存。既知環境依存 2 件（`PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent` / `PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`）以外の失敗があれば不合格として原因確認。
- ヘッドレス起動スモーク: 配備物を ASCII 一時パスへコピーし `server.properties` のポートのみ空きテストポートへ変更して Paper 起動 → `Done (` 到達、Fugu 系/BetterModel の有効化エラー 0、`FuguLife`/`FuguTv`/`FuguSoundboard`/`BetterModel` ロードと `FuguBlocks` 不在を確認 → 終了。ログ・要約を `docs/audits/2026-12-19-B-286-evidence/` に保存（実クライアント/ゲーム内検証は未実施と明記）。
- P0/P1 指摘は実装係へ戻して修正→再配備→再パトロール。

### レーン 3（記録・統合）
- `docs/audits/2026-12-19-B-286-beta-staging-verification.md` 作成（実施内容・結果・残課題・未検証範囲）。
- 計画書を `CLOSED` 化。`main` 統合は並列ルールに従い `fugu-coord.ps1 acquire merge` → `check-main-clean`。`main` が汚れている等で無理な場合は merge リースを解放し、ブランチ/コミットを報告（`docs/STATUS.md`/`NEXT-CONTEXT.md` は作業ブランチでは触らない）。

---

## 4. 完了条件

1. `distribution/scripts/stage-beta-26.2.ps1` が新規追加され、`C:\Users\12100f\Desktop\26.2 beta` に配備が完了している。
2. 配備物: 31 Fugu jar＋外部固定 jar 9＋BetterModel（計 41）、Companion jar、リソースパック 5＋manifest、ゲートウェイ 3 種＋packs＋例示ファイル、設定シード、`controller/desired-state.json`、launcher、`eula.txt`、`server.properties`、`README.txt`、`fugu-beta-stage.json` がすべて存在し、マニフェストの SHA-256 と一致。`plugins/` に FuguBlocks が無い。
3. 配備先に実秘密・ワールド・DB・ログ・`.fugu-infra`・本番データが含まれない。`.example` 以外の秘密ファイル名が 0 件。
4. 既存ファイル（`stage-prod-26.2.ps1`・`pins.json`・本番・既存スロット）への変更が 0 件。
5. PowerShell 構文検査 PASS、全 Gradle モジュール単体テスト実行結果をファイル保存（既知環境依存 2 件以外の失敗 0）。
6. ヘッドレス起動スモーク（**2 回連続**・同一コピー先で台帳/DB継続）PASS: 1 回目 `Done (` 到達・FuguCore `state=ACTIVE`（MAINTENANCE 警告なし）・claim-proof 台帳の失敗行 0・兄弟台帳ファイルの生成確認・プラグイン有効化エラー 0・`FuguLife`/`FuguTv`/`FuguSoundboard`/`BetterModel` ロード確認、2 回目も `FuguCore` ACTIVE・台帳の失敗行 0・台帳ファイル増大確認・`FuguSignShop` エラー 0（修正の確認）。ログ証跡保存。ゲーム内実機検証はしていない旨を明記（秘密未設定の DiscordSRV/MediaBridge/ProposalBridge の想定メッセージは既知として記録）。
6b. `fugu-sign-shop` 単体テスト（`:fugu-sign-shop:test`）PASS と、追加回帰テストの実行を記録。
7. 独立パトロール 4 体＋（P0/P1 修正時は）再パトロールで **P0=0 / P1=0**。
8. 検証記録・計画書 CLOSED 化・コミット完了。計画書パスは実装前に最終監査官（じさく Dot 監査）へ提出済み。

---

## 5. 実装チャットへの依頼文（`ember-max` 向け要点）

- 作業ディレクトリ: `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b286-beta-staging`（ブランチ `feat/b286-beta-staging`）。
- 新規追加は `distribution/scripts/stage-beta-26.2.ps1` のみ（計画書・設計メモは指揮官作成済み）。既存ファイルは `fugu-sign-shop` の付随修正（`ShopStore.java`/`ShopStoreTest.java`）以外は編集しない。
- 上記「ロックした判断」「スクリプト要件」に厳密に従い、ASCII のみの PowerShell 5.1 スクリプトを書く。秘密情報・本番・`pins.json`・既存スロットに触れない・出力しない。
- スクリプト実行で `C:\Users\12100f\Desktop\26.2 beta`（空）へ配備する。既に中身がある場合は上書きせず停止して報告する。
- 自己検証（テスト合否・パトロール判定）はしない。実装結果と実行ログ概要のみ報告する。
