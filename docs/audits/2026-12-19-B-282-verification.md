# B-282 Companion セルフアップデート＆自動再入室 検証記録

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 状態: **Stage 1〜2 実装・検証完了 / Stage 3（1.0.7・Companion 0.1.7-S9 公開）は B-277 と共通の前提待ち**
- 計画書: [../batches/B-282-COMPANION-SELF-UPDATE-AND-AUTO-REJOIN.md](../batches/B-282-COMPANION-SELF-UPDATE-AND-AUTO-REJOIN.md)
- 設計メモ: [2026-12-19-B-282-companion-self-update-auto-rejoin-design.md](2026-12-19-B-282-companion-self-update-auto-rejoin-design.md)
- ブランチ: `feat/b277-companion-installer`（B-277 `1b5daf98` の上に B-282 を積み増し）
- 保護: 本番、本番 DB、`secrets/`、人 OP 名、`pins.json` / `version.json` / `releases.json` / `installer-manifest.json` / `out/` / `payload/` / `packwiz/` / サイト `client/latest.json`・`downloads/` は Stage 1〜2 で未変更。

---

## 1. ユーザー確定仕様

| 論点 | 確定内容 |
|---|---|
| 自動ダウンロード | ゲーム内 Companion のみ。更新通知は従来どおり、裏で自動ダウンロードし、Minecraft を落とすかボタンで落としたら更新。DL 完了前に落としても背景ヘルパーが継続し次回起動時に更新済み。**インストーラーは初回ローダー作成時のみ** |
| サーバー在室中の更新 | 準備完了チャットの `[更新して再接続]` → **5 秒カウントダウン**（`[キャンセル]` 可）→ ゲーム正常終了 → 更新適用 → **直接 Java 再起動＋`--quickPlayMultiplayer` で同じサーバーへ自動入室**。認証トークンはヘルパーへ stdin メモリ内のみ。失敗時は公式ランチャー＋次回起動時自動接続マーカー（10 分・1 回限り） |
| 公開版 | **B-277 の 1.0.7 に同梱**、Companion **0.1.7-S9**。更新系ファイルに限定して B-277 ブランチ上に実装（他レーン重複はユーザー承認済み） |

---

## 2. 実装ファイル（Stage 1 完了）

### 2.1 mod 側（Lane 1）
- `fugu-companion-client/src/main/java/dev/fugu/companion/client/update/ClientChannel.java`（Snapshot 12 フィールド拡張・旧 4 引数互換）
- 新規 `.../update/SelfUpdatePlan.java`（URL https/knt5.com 限定・query/Win禁止名/予約名拒否・filename/SHA/size 100/20MiB 検証）
- 新規 `.../update/AutoJoinMarker.java`（autojoin.properties 生成/解析/検証/期限・原子的書込み）
- 対応テスト: `ClientChannelTest` 更新、`SelfUpdatePlanTest`、`AutoJoinMarkerTest`
- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ClientUpdateProbe.java` 刷新
- 新規 `ClientUpdateManager.java` / `ClientUpdateMessages.java` / `ClientAutoJoin.java`
- `FuguCompanionClient.java`（tick フック 2 行のみ）、`mixin/ChatScreenMixin.java`（クライアント側クリック横取りのみ）
- 新規テスト `fugu-companion-fabric/src/test/java/.../client/ClientUpdateMessagesTest.java`

### 2.2 ヘルパー JVM（Lane 2）
- `fugu-companion-fabric/build.gradle.kts`（`version = "0.1.7-S9"` のみ）
- 新規 `fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/update/**`（JDK のみ依存 12 クラス）
  - `CompanionUpdateHelper`（main・helper.lock 120 秒リトライ・親 PID/開始時刻待ち・セッションロック deferred・stdin ABSENT/VALID/INVALID・直接再起動/フォールバック）
  - `UpdateJob` / `UpdateState` / `PropertiesFiles`（job/state 契約・絶対パス/重複検証・原子的更新）
  - `SelfUpdatePolicy` / `PatchDownloader`（https/knt5 限定・手動リダイレクト各ホップ検証・サイズ/SHA-256・`.part`→検証後リネーム・既存検証済み再利用）
  - `PatchApplier`（一時配置検証→`mods/_removed/<stamp>-selfupdate[-n]/` 退避→配置→再検証、全ロールバック、別名 dest も退避）
  - `RejoinProtocol`（Base64 行プロトコル・制御文字/長上限検証・ABSENT/VALID/INVALID・`RejoinRequest.toString` 伏せ字）
  - `LaunchCommandBuilder`（`-cp/-classpath/-jar` 除外・quickPlay 置換）、`LauncherFallback`（autojoin 10 分・公式ランチャー探索/explorer）、`SessionLocks`（走査例外/破損ロックも fail-closed deferred）、`Hashes`
- 新規テスト `src/test/java/dev/fugu/companion/fabric/update/**`（10 ファイル・**81 tests PASS**）

### 2.3 ビルド・文言（Lane 3）
- `distribution/scripts/build-client-installer.ps1`:
  - `latest.json` に companion/fabricApi の 12 平坦キー（version/filename/url/path/sha256/size）を追加
  - Companion/Fabric API JAR を隔離・候補・公開 `downloads/` へ配置（公開はトランザクション＋読み戻し検証）
  - `companionVersion` 厳格正規表現検証（`INVALID_COMPANION_VERSION`）、`$compSrc.Name == pins.companion.filename`（`COMPANION_JAR_NAME_MISMATCH`）、baseline manifest/releases ディレクトリ Fail-Closed（`BASELINE_MANIFEST_INVALID` / `BASELINE_RELEASES_INVALID`）
- テスト更新: `test-b277-installer-build.mjs`（8 テスト）、`test-b221c-installer.mjs`（15 テスト）
- 文言更新: `README-ja.txt` / `README.txt` / `はじめにお読みください.txt`（同一内容）/ `distribution/patchnotes-site/fugu/index.html`（ゲーム内自動DL・終了時適用・DL未完終了時の次回反映・5秒カウントダウン・自動再入室・インストーラーは初回ローダー用）

---

## 3. テスト結果（証跡: `docs/audits/2026-12-19-B-282-evidence/`）

| テスト | 結果 | ログ |
|---|---|---|
| `.\gradlew.bat :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --no-daemon --rerun-tasks` | **BUILD SUCCESSFUL**（最終修正後に再実行） | `gradle-companion-tests.log` |
| ヘルパー単体（`dev.fugu.companion.fabric.update.*`） | **81 tests PASS**（B2 最終差分追確認で独立実行） | パトロール B2 記録 |
| `ClientUpdateMessagesTest` | **15 tests PASS**（B2 最終差分追確認で独立実行） | パトロール B2 記録 |
| `test-b277-installer-build.mjs` | **8/8 PASS** | `test-b277-installer-build.log` |
| `test-b221c-installer.mjs` | **15/15 PASS** | `test-b221c-installer.log` |
| `test-b277-installer-runtime.mjs`（回帰） | **22/22 PASS** | `test-b277-installer-runtime.log` |
| `test-stage-epoch-rollback.mjs`（回帰） | **36/36 PASS** | `test-stage-epoch-rollback.log` |
| Windows P1-1 実プローブ: ヘルパーを mod JAR コピーから起動し、別の旧 JAR を退避・置換 | **PASS**（exit 0・`phase=applied`・旧 JAR が `_removed/...-selfupdate/` へ・新内容 SHA 一致） | `p1-helper-copy-probe.txt` |

- 生成 JAR `FuguCompanion-0.1.7-S9.jar`（`fugu-companion-fabric/libs`）に `dev/fugu/companion/fabric/update/CompanionUpdateHelper.class` 等ヘルパー全クラスが含まれることを `jar tf` で確認。
- テストはすべて合成データ・一時ディレクトリ・ダミートークン。実 `.minecraft` / 実ネットワーク / 実プロセス停止は未使用（Windows プローブは一時ディレクトリで終了済み PID を使用）。

---

## 4. 独立パトロール

| 担当 | 1 回目 | 修正 | 再パトロール | 最終差分 |
|---|---|---|---|---|
| A（mod 側） | PASS（P0/P1=0、P2×6） | Lane 1 が P2×6＋P3 修正 | **A2 PASS（P0/P1/P2=0）** | 追確認 PASS 維持（P0/P1/P2=0） |
| B（ヘルパー） | PASS（P0/P1=0、P2×2） | Lane 2 が P2×2＋P3 修正（テスト 60→76） | **B2 PASS（P0/P1/P2=0）** | 追確認 PASS 維持（81 tests PASS） |
| C（ビルド・文言） | PASS（P0/P1=0、P2×1） | Lane 3 が P2-1＋P3 修正 | **C2 PASS（P0/P1/P2=0）** | 追確認 PASS 維持 |
| D（Savant 横断） | **FAIL（P1×1: ヘルパーが置換対象 JAR 自身を -cp で開く／Windows 自己ロック、P2×7）** | Lane 1 がヘルパー JAR コピー起動・javaw 優先・旧ヘルパー終了・classpath 防御、Lane 2 が不正 REJOIN フォールバック、Lane 3 が JAR 名/版 Fail-Closed | — | **D2 PASS（P0/P1/P2=0、P3×10）**（`patrol-D2.md`）／**D3 PASS（P0/P1/P2=0、P3 のみ）**（`patrol-D3.md`） |

- P1-1 修正の実測: `ClientUpdateManager.prepareHelperJar` が実行中 mod JAR を `updateDir/helper/FuguCompanion-helper-<guid>.jar` へコピーし、ヘルパーはコピーを `-cp` に起動。Windows プローブで元 JAR の退避・置換が成功することを確認（`p1-helper-copy-probe.txt`）。
- 最終判定: Savant パトロールは初回 FAIL（P1-1）→ 修正 → **D2 PASS（P0/P1/P2=0、P3×10）／D3 PASS（P0/P1/P2=0、P3 のみ）**。A/B/C も再パトロールと最終差分追確認で PASS 維持。
- A2/B2/C2 の残存 P3（狭い条件・公開ブロッカー外）は各レポート参照。

---

## 5. 契約カバレッジ（要約）

| 契約 | 確認結果 |
|---|---|
| L1 バージョン判定・旧マニフェスト | ClientChannel/SelfUpdatePlan/ClientUpdateProbe フォールバック、テストあり |
| L2 latest.json 追加 12 キー | build スクリプト生成・ClientChannel 解析・ビルドテスト一致 |
| L3 全モード JAR 配置・SHA/size | 隔離/候補/公開トランザクション＋読み戻し、テストあり |
| L4 URL/ファイル名/SHA/サイズ | 両側検証（mod: 100/20MiB・query/予約名拒否、helper: https/knt5・リダイレクト各ホップ・100MiB）、テストあり |
| L5 ヘルパー JVM・作業ディレクトリ | JDK のみ・コピー JAR から起動・`java -cp` 実走確認 |
| L6 job/state/sessions/stdin 契約 | 両側一致、Lane1↔Lane2 接続面パトロール確認、helper 81 テスト |
| L7 トークン非漏洩 | カウントダウン 0 秒時のみ stdin、ディスク/ログ/state/job/例外/toString/チャットに出さない、ダミートークンテスト |
| L8 親終了待ち・セッションロック・helper.lock | fail-closed deferred、120 秒 lock リトライ、backoff 再起動、テストあり |
| L9 適用・退避・ロールバック | 一時配置検証→退避→配置→再検証→全ロールバック、コピー JAR プローブ PASS |
| L10 直接再起動・autojoin フォールバック | LaunchCommandBuilder/LauncherFallback/ClientAutoJoin、純関数・単体テストあり（実ランチャー実走は未検証） |
| L11 開発環境/非 JAR/トークン欠落ガード | JOIN 時ユーザー/トークン非空、dev/JAR 判定、テストあり |
| L12 5 秒カウントダウン・クリック横取り・キャンセル・切断中止 | 実装・文言テスト・fail-closed 横取り確認（実クライアント mixin 実走は未検証） |
| L13 HUD 1 行・純関数文言 | 実装・文言テスト |
| L14 0.1.7-S9・pins は Stage 3 | build.gradle version 更新済み、pins 未変更 |
| L15 変更範囲・保護対象 | `git status` で所有ファイル＋docs のみ、保護対象変更なし |
| L16 テスト衛生 | 一時ディレクトリ・ダミートークンのみ |

---

## 6. Stage 3（B-277 共通・1.0.7 / Companion 0.1.7-S9）の現状

- **未実施・保留中**（B-277 と同じ条件: `main` クリーン＋B-221-G2B の 1.0.6 / Companion 0.1.6-S9 統合済み。ユーザー選択「main クリーン後に公開」）。
- 実施内容（条件成立後）: 最新 main 取り込み → `fugu-companion-fabric` version 0.1.7-S9 で隔離ビルド → pins の Companion を `FuguCompanion-0.1.7-S9.jar` / `packVersion=0.1.7-S9` に更新 → `build-client-installer.ps1 -InstallerVersion 1.0.7` 公開モード → `latest.json` 新フィールド・`downloads/` の ZIP/mrpack/Companion JAR/Fabric API JAR の SHA/size/HTTP をローカル :8780 と公開 `https://www.knt5.com` で実測 → 検証記録追記 → B-277/B-282 計画書 CLOSED 化 → main 統合。
- **注意**: 本ブランチのサイト文言（1.0.7 関連）と最新マニフェスト公開は同一変更セットで main へ入れる。先行マージ禁止（パトロール D/C の運用注意）。

---

## 7. 未検証事項

- **実機 E2E 未検証**: 実 `.minecraft` へのセルフ更新適用、実ネットワーク（knt5.com HTTPS 実ダウンロード）、実ランチャーからの直接 Java 再起動＋`--quickPlayMultiplayer` 実入室、公式ランチャー＋autojoin フォールバックの実走、ゲーム終了後のヘルパープロセス生存（ランチャー Job Object 等）、再起動後プロセスが更新済み JAR をロードすること。これらは設計上ユーザー実機確認事項として明記する。
- **ゲーム内表示証跡なし**: HUD 通知・チャット更新リンク・5 秒カウントダウンの実クライアント OpenGL スクリーンショット/Visual QA は未取得（新規 Screen は追加していない）。「ゲーム内で動作確認済み」とは主張しない。
- 最終監査官（Dot 監査）への B-277/B-282 計画提出は queued 済みだが、結果は未返却（B-277: `f945e095…`、B-282: `0ca4680c…`）。
