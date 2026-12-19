# B-286 βテスト用サーバー配備 検証記録（2026-12-19）

- 計画書: [docs/batches/B-286-BETA-STAGING-26.2.md](../batches/B-286-BETA-STAGING-26.2.md)
- 設計メモ: [docs/audits/2026-12-19-B-286-beta-staging-design.md](2026-12-19-B-286-beta-staging-design.md)
- 作業ブランチ: `feat/b286-beta-staging`（worktree `wt-b286-beta-staging`・起点 `main` `6509c10b`）
- 配備先: `C:\Users\12100f\Desktop\26.2 beta`
- ユーザー確定: 配備先はこのPCのデスクトップに作成された `26.2 beta`／ゲートウェイ等も含む／新規ワールド・新規DB・既定設定（秘密未同梱で起動可）／現行 main 全モジュール。追加調査後、**FuguBlocks は完全除外**（Wave 2 共存ゲートが FuguSignShop/FuguEnchantBridge/FuguCombat 有効時に起動拒否＋隔離検証専用設定必須のため）。

---

## 1. 実装・配備結果

### 1.1 変更ファイル
| 種別 | パス | 内容 |
|---|---|---|
| 新規 | `distribution/scripts/stage-beta-26.2.ps1` | β配備スクリプト（ASCII のみ・PS 5.1・構文エラー 0）。ビルド→一時領域で構築→検証→空ターゲットへコピー |
| 新規 | `docs/batches/B-286-BETA-STAGING-26.2.md` | 計画書 |
| 新規 | `docs/audits/2026-12-19-B-286-beta-staging-design.md` | 設計メモ（スモーク判明事項 §2.5 含む） |
| 新規 | `docs/audits/2026-12-19-B-286-evidence/` | 配備・テスト・起動スモーク証跡 |
| 修正 | `fugu-sign-shop/src/main/java/dev/fugu/signshop/ShopStore.java` | 付随修正: 店舗 0 件の `save()` が有効な空 YAML（`shops: {}`）を書くよう最小修正（従来 0 バイト `shops.yml` を書き、次回起動で read-only 化） |
| 修正 | `fugu-sign-shop/src/test/java/dev/fugu/signshop/ShopStoreTest.java` | 回帰テスト 2 件追加（空 store 保存→再読込、最終店舗削除→空保存→再読込）。既存テストは不変 |

既存の `stage-prod-26.2.ps1` / `pins.json` / 本番 `26.2 - コピー` / 既存スロットには変更・接触なし（`git diff --quiet HEAD -- distribution/client-installer/pins.json` exit 0、main の未コミット 3 件は開始時と同一）。

### 1.2 配備内容（`C:\Users\12100f\Desktop\26.2 beta`）
- 全 108 ファイル（うち `fugu-beta-stage.json` は自己を除く 107 ファイルを列挙）。
- `plugins/*.jar`: **41 本** = Fugu 31 本（`FuguLife.jar` 含む・`FuguBlocks` なし）＋外部 9 本（VaultUnlocked, LuckPerms, PlaceholderAPI, TAB, DiscordSRV, LevelledMobs, CMILib, Jobs, AxMinions）＋`bettermodel-3.4.1-paper.jar`。
- `controller/desired-state.json`: `deploymentId=deploy-s3-paper-26.2-87`, `controlEpoch=1`, `desiredState=ACTIVE`（独立起動用シード）。
- `plugins/FuguCore/config.yml`: `claim-proofs.external-ledger-path: "../fugu-core-ledger-beta/restore-ledger.jsonl"`（1 箇所のみ書き換え。初回起動時に配備先の兄弟フォルダへ外部台帳を自動作成）。
- 設定シード 36 件（FuguMap/FuguTv/FuguAuction/FuguLife/traders/TAB groups/LevelledMobs rules/AxMinions 4+config/BetterModel models 17 ほか）。
- `resourcepacks/`: 5 ZIP（Gacha/Lounge/Cooking/Potions/Unified）＋Unified manifest。`media-gateway/packs/`: 4 件。
- `client-mods/FuguCompanion.jar`、ゲートウェイ 3 種（`media-gateway/`, `map-gateway/`, `ai-worker/` の jar・start bat・`.example` のみ）、`eula.txt`, `server.properties`（stage-prod 既定と同一）, `start.bat`, `start.ps1`, `README.txt`。
- 秘密実体・ワールド・DB・ログ・`.fugu-infra`・`pins.json`・FuguBlocks 関連ファイルは **0 件**（禁止ファイルスキャン一致 0、`FuguBlocks` 名の存在 0）。
- マニフェスト照合: 107 エントリすべて SHA-256・サイズ一致、余剰 0・欠落 0。
- 配備ログ: `docs/audits/2026-12-19-B-286-evidence/stage-run.log`（最終実行終了コード 0）。

### 1.3 起動スモークで判明し反映した事項
- 初回スモークで FuguCore が `controller/desired-state.json` 不在により MAINTENANCE 判定（経済/Vault/ログイン報酬無効）＋`claim-proofs.external-ledger-path` 未設定で claim 系 OFF → `controller/desired-state.json` ACTIVE シードと外部台帳パス設定を追加。
- FuguBlocks は隔離検証専用設定＋Wave 2 共存ゲート（`FuguSignShop`/`FuguEnchantBridge`/`FuguCombat` 有効時に拒否）のため起動不可 → ユーザー再確認のうえ完全除外。
- 2 回目起動で `FuguSignShop` が 0 バイト `shops.yml` を読めず read-only 化 → `ShopStore.save()` の空保存を `shops: {}` に修正＋回帰テスト追加。

---

## 2. 単体テスト・静的検査

- スクリプト静的検査: `distribution/scripts/stage-beta-26.2.ps1` 非 ASCII バイト 0、PowerShell パーサエラー 0。
- 全 Gradle モジュール単体テスト一式:
  - 初回フル実行（FuguSignShop 修正前）: `BUILD SUCCESSFUL` 5m58s、1288 テストクラス / **9,428 tests / failures 0 / errors 0 / skipped 6**。ログ: `docs/audits/2026-12-19-B-286-unit-tests.log`。
  - FuguSignShop 修正後: `:fugu-sign-shop:test :fugu-sign-shop:jar` 実行（BUILD SUCCESSFUL 15s・追加回帰テスト 2 件を含む）→ ログ: `docs/audits/2026-12-19-B-286-evidence/signshop-test-run.log`。その後 `gradlew test` を全モジュール再実行（`BUILD SUCCESSFUL in 8s`・全 237 タスク up-to-date で回帰なし）→ ログ: `docs/audits/2026-12-19-B-286-unit-tests-final.log`。
  - 最終テスト XML 集計: **1,288 テストクラス / 9,430 tests / failures 0 / errors 0 / skipped 6**（修正後の追加 2 テストを含む）。既知環境依存 2 件による失敗は本次実行では発生せず。
- 配備先 `plugins/FuguSignShop.jar` のマニフェスト SHA-256 = 実ファイル SHA-256 = `dece9f14c486d63f055311f703703cfcc8c7b2c6efca4dfe22532aaf393e0879`。

---

## 3. ヘッドレス起動スモーク（2 回連続・同一コピー先）

- 方法: 配備先を ASCII 一時パスへコピーし、`server.properties` のみテスト用空きポート（54006）・`server-ip=127.0.0.1` に変更して Paper 起動 → `Done (` 到達 → 8 秒待機 → コンソール `stop` → 正常終了確認。同じコピー先でもう 1 回起動。証拠: `docs/audits/2026-12-19-B-286-evidence/smoke-result.json`、`smoke-boot1-latest.log`、`smoke-boot2-latest.log`（+ stdout ログ）。
- **1 回目**: `done=true` / `stoppedCleanly=true` / 到達 50.6 秒。`enableErrorCount=0`、`fuguSevereCount=0`、`FuguCore enabled ... state=ACTIVE deployment=deploy-s3-paper-26.2-87 epoch=1 ... currencyScale=2`、`staying MAINTENANCE` なし、`claim-proof restore ledger verification failed closed` なし。`FuguLife`/`FuguTv`/`FuguSoundboard`/`BetterModel` 有効化確認、`plugins/BetterModel/build.zip` 生成確認、`FuguBlocks` 言及 0、Jobs の Vault Economy 不在エラーなし。兄弟フォルダの外部台帳 `fugu-core-ledger-beta/restore-ledger.jsonl` 生成（1,306 B）。
- **2 回目**: `done=true` / `stoppedCleanly=true` / 到達 11.1 秒。`enableErrorCount=0`、`fuguSevereCount=0`、`FuguCore ... state=ACTIVE` 継続、台帳検証エラーなし（台帳 2,042 B に成長）、`FuguSignShop` は `Loaded 0 sign shops` で正常有効化（前回の empty file / read-only エラー 0）、その他 1 回目と同様。
- 想定どおりの非致命的メッセージ（秘密未設定・既存仕様）: DiscordSRV BotToken 未設定、FuguDiscordHub link gate FAIL-OPEN 通知、FuguMediaBridge `DEV_SECRET_REFUSED`、FuguProposalBridge `SECRET_FILE_MISSING`、初回起動直後の FuguRpg `BetterModel pack missing`（直後に BetterModel が `build.zip` 生成）。README に明記済み。
- その他の既存警告（FuguVillagerBridge の Oracle quote 未登録・BetterModel 既定アーマー取得失敗・CMILib 更新通知等）は非致命的な起動時警告。

### 未検証（本バッチでは実施していない）
- **実クライアント（Minecraft 実機）での接続・ゲーム内操作・スクリーンショット検証**: 未実施（ゲーム内検証は「未検証」）。
- ゲートウェイ 3 種の実起動・実接続（秘密未設定のため雛形と `.example` のみ同梱）、Discord 実連携、AI worker 実接続。
- 新規ワールドでの実プレイ（経済・依頼・ショップ等のゲーム内動作）、`start.bat`/`start.ps1` からの起動そのもの（Java 直接起動でスモーク。バッチ内容は `fugu-paper-jvm.ps1` と同一引数）。
- ユーザー実機での手触り・最終目視。

---

## 4. 独立パトロール（4 体並列・Read-Only）

対象を分割し、変更ファイル・計画書・設計メモ・証跡・配備先（読取のみ）に限定して実施。

| 担当 | モデル | 観点 | 判定 | 主な指摘と対応 |
|---|---|---|---|---|
| A | Muse Ember 1.1 / max | スクリプト安全性・保護ガード・秘密取扱い・PowerShell 互換 | **PASS（P0=0 / P1=0）** | P2: 文書旧表記（修正済み）、既存ファイル編集スコープ矛盾（修正済み）、未隔離 Unified パック（`-OutDir` 明示実行で実害なし・残置記録）、ロールバック削除範囲・コピー後ハッシュ・パス正規化は既存ヘルパー前提（残置記録）。P3 提案群は残置記録 |
| B | Muse Ember 1.1 / max | 配備結果・設定シード・マニフェスト・ランチャー | **PASS（P0=0 / P1=0）** | P2: `FuguMap.jar` 内 `plugin.yml` の `softdepend` に `FuguBlocks` 名が残る（上流ソース由来・プラグイン不在で機能影響なし・残置記録）。P3: `FuguCore/config.yml` の `daily-challenge-secret` と `traders.yml` の `delivery-secret` はソース既定の開発値（配備工程の実秘密ではない）・map gateway bat は stage-prod 同一雛形・`seller.yml.disabled-mvp` はソース同名シード。設定シード/マニフェスト/README 一致確認 |
| C | Muse Ember 1.1 / max | FuguSignShop 修正・検証証跡・文書整合 | **PASS（P0=0 / P1=0）** | P2: 件数表記 32/10 と FuguBlocks ロード確認残存（修正済み）。P3: ログ UTF-16 化（UTF-8 へ変換済み）・台帳表現の厳密化（修正済み）・BetterModel 既定アーマー警告は想定一覧に無い旨（本記録 §3 に記載）・テストは振る舞い検証中心 |
| D | SubQ Savant 1.4 / max | 独立横断再確認（スクリプト・修正・証跡・文書） | **PASS（P0=0 / P1=0 / P2=0）** | P3: 設計メモの旧記述（修正済み）、計画書の数値/担当モジュール（修正済み）、単体テスト証跡の時点（本記録 §2 に明記）、`sourceCommit` が dirty 状態を記録しない点（残置記録）、最終コピー後検証は件数のみで独立照合済み（107/107 SHA一致）、ガード実測は 2 例＋コード確認、README のゲートウェイポート注意なし（残置記録）、BetterModel は lock 外（両コピー一致検証のみ）。コードと除外判断の整合・スモーク証跡の正直性・`ShopStore` 修正 +5 行・保護対象非接触を確認 |

- 追加の機械ガード確認（`docs/audits/2026-12-19-B-286-evidence/guard-check.log`）: 非空ターゲット（既配備の `26.2 beta`）とリポジトリ配下ターゲットを指定し、いずれも終了コード 1 で拒否され書き込みなし。その他（本番/slot・secrets・client-installer 等）はコードレビュー（A/D）で無条件拒否を確認。
- パトロール 4 体すべて **P0=0 / P1=0**、修正必須の再パトロール対象なし。

---

## 5. 残課題・注意事項

- `server.properties` 既定ポートは 25565。同じPCで本番や別サーバーが 25565 を使用中の場合は停止するか `server-port` を変更してから起動する（README 記載）。
- ゲートウェイを使う場合は各 `.example` を実名コピーして秘密を記入し、対応プラグイン設定（`plugins/FuguMediaBridge/config.yml` / `plugins/FuguProposalBridge/config.yml` / `plugins/FuguMap/config.yml` 等）と整合させる必要がある。
- claim-proof 外部台帳フォルダ `Desktop\fugu-core-ledger-beta` はサーバーフォルダと兄弟で初回起動時に作成される。サーバーフォルダと一緒に管理し、勝手に削除・移動しない。
- FuguBlocks は仕様上β対象外（完全除外）。将来有効化する場合は Wave 4 共存解禁・隔離検証設定・BlockGen worker/gateway 等の別バッチ作業が必要。なお `FuguMap.jar` の `plugin.yml` `softdepend` に `FuguBlocks` 名が残るが上流ソース由来でプラグイン不在時の機能影響はない。
- パトロール残置 P2/P3（受容・記録のみ）:  - スクリプト堅牢化提案: Unified パックは既存 `build-unified-resourcepack.ps1` を `-OutDir` 指定で直接実行（隔離コピーなし・実害なし確認）、コピー失敗時ロールバックは対象全子要素を削除（直前に空確認済み・短窓）、最終コピー後の検証は件数一致のみ（配備後に独立 SHA-256 照合済み 107/107）、パス正規化は `fugu-env.ps1` ヘルパー依存、JAR 選択は最新 1 件取得（FuguTv のみ `-verify` 除外）、`sourceCommit` は dirty 状態を記録しない。
  - 起動時既存警告: BetterModel 既定アーマー取得失敗、FuguVillagerBridge の Oracle quote 未登録、CMILib 更新通知は非致命的な既存挙動。
  - ドキュメント/運用: README のポート注意は Paper 25565 のみでゲートウェイ 8787/8788/8789-8790 の競合注意は本記録に記載。BetterModel jar は `artifacts.lock.json` の pin 外（`artifacts` と `third-party` の SHA 一致確認のみ）。FuguCore 既定 `daily-challenge-secret` と traders `delivery-secret` は開発用既定値（ソース同一・本番運用時に差し替え）。

---

## 6. main 統合（2026-12-20）

- 起点 `main` `60319cb5` を取り込み（merge `137b944f`）。`fugu-sign-shop/src/main/java/dev/fugu/signshop/ShopStore.java` は main 側 B-243a に同一の空店舗保存修正が既に取り込まれていたため main 側を採用し、`ShopStoreTest.java` はこちらの回帰テスト 2 件を維持して自動マージ。`:fugu-sign-shop:test :fugu-sign-shop:jar` 実行 **BUILD SUCCESSFUL 29s・19 ファイル / 104 tests / failures 0 / errors 0 / skipped 0**（ログ: `docs/audits/2026-12-19-B-286-evidence/merge-main-signshop-test.log`）。
- `fugu-coord.ps1 acquire -Resources merge -Wait` で merge リース確保後、main クリーン（`b125498d`）を確認し `merge --no-ff` 統合 **`28450714`**（2026-12-20）。統合後 `check-main-clean` = true。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新済み。
