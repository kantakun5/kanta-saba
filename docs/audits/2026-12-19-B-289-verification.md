# B-289 検証記録（2026-12-19 着工・実装・単体テスト・独立パトロール）

- 対象: `B-289-SLOT-ANNOUNCE-MIN-MULT`
- ブランチ / worktree: `feat/b289-slot-announce-min-mult` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b289-slot-announce-min-mult`
- 基準 main: `a6d7721d`
- 最終候補コミット: `8c88d23f6ce8f57cfa2bf55c5dc90f880784ac71`（実装 `cc96c1ba` ＋ パトロール修正 `8c88d23f`）
- main 統合: `d6960aa3f442b02b47e78c7b856eaed93ef878fe`（統合前 main `df2cdc48`、ブランチ tip `5b754bfb`、2026-12-19 ユーザー承認済み）
- 着工承認: Dot 文書監査（受付 `e132562666c1f66721cf1d28c47f9b859674be824fa3d5b70ea6324a0f8bae90`）の修正版計画・設計を反映後、ユーザーが質問ツールで「着工する」を選択（2026-12-19）。main 統合・CLOSED・本番配備・実 Discord 送信は別承認のため未実施。
- 正本: [計画書](../batches/B-289-SLOT-ANNOUNCE-MIN-MULT.md) / [設計メモ](2026-12-19-B-289-slot-announce-min-mult-design.md)
- 単体テスト結果: [test-summary.txt](2026-12-19-B-289-evidence/test-summary.txt) / [gradle-test-jar.log](2026-12-19-B-289-evidence/gradle-test-jar.log) / [TEST-dev.fugu.gacha.SlotAnnounceTest.xml](2026-12-19-B-289-evidence/TEST-dev.fugu.gacha.SlotAnnounceTest.xml)
- 最新 main 取り込み後再検証: [test-summary-merged.txt](2026-12-19-B-289-evidence/test-summary-merged.txt) / [gradle-test-jar-merged.log](2026-12-19-B-289-evidence/gradle-test-jar-merged.log) / [TEST-dev.fugu.gacha.SlotAnnounceTest-merged.xml](2026-12-19-B-289-evidence/TEST-dev.fugu.gacha.SlotAnnounceTest-merged.xml)

---

## 1. 実施概要

| 工程 | 担当 | 内容 | 状態 |
|---|---|---|---|
| 実装 | ember-max（Muse Ember 1.1 / max） | `SlotAnnounce.java` / `SlotService.java` / `config.yml` / `SlotAnnounceTest.java` | 完了（自己検証なし） |
| 指摘修正 | ember-max | `deliver` の `announcementsFor` 一本化・未使用引数削除、6/7引数実委譲テストのフォールバック廃止、同梱 config 生値固定、記録用 Server プロキシ修正 | 完了 |
| 単体テスト・ビルド | 指揮官 | `:fugu-gacha:cleanTest :fugu-gacha:test :fugu-gacha:jar` | PASS（370 tests / 失敗 0 / エラー 0 / スキップ 0、jar 成功） |
| 独立パトロール | ember-patrol×3 ＋ 横断 1 体 | A（設定・判定）/ B（配線・互換）/ C（テスト網羅）/ D（横断最終） | 全員 PASS（P0/P1/P2=0） |

- 4 体目は `opencode-go/subq-savant-1.4-free#max` を呼び出したがタイムアウトしたため、`general` サブエージェントで代替実施した（事実記録）。
- パトロールはすべて Read-Only・新規セッション（Savant 代替 D は `general` の新規セッション）。実装・ビルド・テスト実行は行っていない。

### 実装の要点
- **設定**: `fugu-gacha/src/main/resources/config.yml` に `slot-announce-min-mult: 12` を追加。既存ファイルにキーが無い場合も欠落として 12 に正規化（マイグレーション不要）。
- **正規化**: `SlotAnnounce.normalizeMinMult(Object)` は `Byte`/`Short`/`Integer`/`Long` の 1 以上のみ受理（上限なし）。欠落・文字列・小数・Boolean・List/Map 等・1 未満はすべて 12。`normalizeMinMult(long)` も 1 未満は 12。
- **判定**: `shouldAnnounceCoin(profitMultiplier, minMult)` は `profitMultiplier > 0 && profitMultiplier >= effectiveMinMult`。既定 12 では ×12（ダイヤ）・×20（金）・×50（トーテム）のみ true。
- **共通入口**: `announcementsFor(...)` が公開告知を唯一組み立てる（コイン通過分→Ultimate 以上チケットの順、`List.copyOf` 不変）。チケット告知はコイン判定・`minMult` と独立。
- **送出シーム**: `deliver(...)` は倍率未満のコイン当選時のみ、同一生成文面を `AnnounceOutput.logLocal`（本番は `plugin.getLogger().info`）へ 1 回記録し、`broadcast` は呼ばない（MC 全体放送・Discord 送信 0）。通過時は既存 `broadcast(plugin, rich, plain, config)` を 1 回だけ呼び、MC 全体放送→`DiscordSrvRelay.send`→ログの順序・契約を維持（ログ重複なし）。
- **オーバーロード**: 既存 6 引数→7 引数→8 引数 `(…, AnnounceConfig, long minMult)` の順に委譲。7 引数は `DEFAULT_MIN_MULT=12` を渡す。8 引数は 0/負数も 12 に正規化。
- **設定世代**: `SlotService.announceSettingsOf(ConfigurationSection)` が同一 `config` 参照から宛先設定と最低倍率を 1 回で読み、不変 `AnnounceSettings` として返す。`presentLedgerSettled` は `plugin.getConfig()` の取得結果 1 つから生成した組を 8 引数へ渡す。
- **非対象不変**: 個人向け当選メッセージ、タイトル、`SlotFx`、`CasinoJuice`、`SlotView`、`eventSink`、台帳、`SlotMath`、`DiscordSrvRelay`、確率・配当・経済数値は差分なし。

### 変更ファイル（main `a6d7721d` 比）
- `fugu-gacha/src/main/java/dev/fugu/gacha/SlotAnnounce.java`
- `fugu-gacha/src/main/java/dev/fugu/gacha/SlotService.java`（ヘルパー追加と `presentLedgerSettled` の告知呼び出し 1 箇所のみ）
- `fugu-gacha/src/main/resources/config.yml`
- `fugu-gacha/src/test/java/dev/fugu/gacha/SlotAnnounceTest.java`
- 計画書・設計メモ・本検証記録・証跡

---

## 2. 受入条件への対応

| 受入条件（計画 §6・設計監査修正版） | 対応・証拠 |
|---|---|
| 既定 12 で ×12・×20・×50 だけコインの共通入口へ進み、×2/×4/×8/×10 は両経路を呼ばない | `shouldAnnounceCoin` 境界テスト、`announcementsFor` の ×8/×10/×12/×20/×50 テスト、偽出力での ×10 broadcast 0・×12 broadcast 1 |
| コイン抑止時は MC・Discord の両方が送られない（`broadcast` 自体を呼ばない） | `deliver` は抑止コインで `output.logLocal` のみ呼び、`broadcast` 0 回をテストで確認 |
| 抑止コインの既存ローカルログは同文・同レベル 1 回・重複なし | 偽出力で logLocal 1 回、実バニラ経路で logger INFO 1 回（6/7引数 ×8 テスト）。通過時は既存 `broadcast` 内ログのみで logLocal 0 |
| チケット告知（Ultimate 以上）はコイン倍率・当選有無と独立、Epic 以下は出ない | `announcementsFor` で ×8+Ultimate→チケットのみ、ハズレ+Ultimate、×20+Ultimate→2 件順序、Epic→0 件、minMult=51+Ultimate→チケットのみを確認 |
| 設定再読込後は同一世代の宛先・倍率を適用、欠落・型不正・1 未満は 12 | `YamlConfiguration` の欠落/型不正/負数/文字列/Double/上限なしテスト、`announceSettingsOf` の同一参照ペア・別 config 差し替え（再読込相当）・スナップショット不変テスト |
| 6 引数・7 引数シグネチャ維持＋8 引数追加、旧経路も既定 12 に実委譲 | リフレクション存在確認（6/7/8引数）、6/7 引数を直接呼び ×8 で全体放送 0・ログ 1、×12 で全体放送 1・ログ 1（反射で `Bukkit.server` に記録プロキシを直接設置し必須化、フォールバックなし） |
| `presentLedgerSettled` の個人通知・FX・タイトル・SlotView・ジュース・オッズ・台帳に差分なし | `git diff main...HEAD` で `SlotService` の差分はヘルパー追加と告知引数 1 箇所のみ。既存 `fugu-gacha` テスト全 370 件 PASS |
| 全テスト実行（必須ケースをスキップしない）と jar 成功を候補 SHA 付きで記録 | 候補 `8c88d23f` で 51 suites / 370 tests / failures 0 / errors 0 / skipped 0、`FuguGacha-0.1.0-S7.jar` BUILD SUCCESSFUL。`SlotAnnounceTest` 20 tests / 0 skipped。証跡は `docs/audits/2026-12-19-B-289-evidence/` |
| 独立パトロール 4 体で P0=0 / P1=0 | A/B/C/D 全員 PASS、P0/P1/P2=0（下記 §4） |
| 検証記録・証跡が `docs/audits/` に保存 | 本ファイルと `2026-12-19-B-289-evidence/` |

---

## 3. 単体テスト・ビルド結果

- 実行コマンド: `.\gradlew.bat :fugu-gacha:cleanTest :fugu-gacha:test :fugu-gacha:jar --no-daemon --console=plain`
- 環境: `JAVA_HOME=C:\fugu-work\tools\jdk-25`、`GRADLE_USER_HOME=C:\gradle-home-fugu`
- 候補 SHA: `8c88d23f6ce8f57cfa2bf55c5dc90f880784ac71`
- 終了コード: 0（BUILD SUCCESSFUL）

| 対象 | suites | tests | failures | errors | skipped |
|---|---|---|---|---|---|
| `fugu-gacha` 全体 | 51 | 370 | 0 | 0 | 0 |
| うち `SlotAnnounceTest` | 1 | 20 | 0 | 0 | 0 |

- jar: `FuguGacha-0.1.0-S7.jar`（1,166,669 bytes、SHA-256 `40A001EBB2037388D890AABDDEB77079B41877A07AF53167F24CAB26211102EE`）
- 既知環境依存 2 件（`PlayerdataPathsTest` / `PhaseAClaimOrchestrationEvidenceTest`）は対象モジュール外のため本実行に含まれない。
- 生ログ・テストサマリ・`SlotAnnounceTest` の JUnit XML は `docs/audits/2026-12-19-B-289-evidence/` に保存。

### 3.1 最新 main 取り込み後の再検証
main が `df2cdc48`（B-279 Fix-5・B-260b 取り込み後）へ進んでいたため、統合前に `main` をブランチへマージ（`d0b4dae6`、競合なし）し、共有差分と実配線を再照合した。`fugu-gacha` の B-279 側変更は `Gacha*` ファイルで、本バッチの `SlotAnnounce.java` / `SlotService.java` / `config.yml` / `SlotAnnounceTest.java` とはファイル非重複・`SlotService` 配線にも影響なし。

- 実行コマンド: `.\gradlew.bat :fugu-gacha:cleanTest :fugu-gacha:test :fugu-gacha:jar --no-daemon --console=plain`
- 環境: 同上、終了コード 0（BUILD SUCCESSFUL）
- 結果: **52 suites / 377 tests / failures 0 / errors 0 / skipped 0**（`SlotAnnounceTest` 20 tests / 0 skipped）
- jar: `FuguGacha-0.1.0-S7.jar`（1,169,528 bytes、SHA-256 `1258E0FD23A8193B5BB7512E95C563D1962D96F93180A7BB0E334E37F3CAACEF`）
- 証跡: `docs/audits/2026-12-19-B-289-evidence/*-merged.*`

---

## 4. 独立パトロール（Read-Only・自己検証禁止）

| 担当 | 初回（`cc96c1ba`） | 最終再確認（`8c88d23f`） |
|---|---|---|
| A（設定・型正規化・判定・ログ） | PASS（P0/P1/P2 なし、P3×2: deliver ループ重複・未使用引数） | **PASS（P0〜P3 なし）** — 両 P3 解消確認 |
| B（SlotService 配線・互換・B-285ゲート） | PASS（P0/P1/P2 なし、P3×3） | **PASS（新規 P0〜P3 なし）** — deliver 一本化確認。残 P3 は非ブロッキング注記 |
| C（テスト網羅・隔離・非スキップ） | CONDITIONAL（P0/P1 なし、P2×1: 6/7引数実委譲テストのフォールバック分岐、P3×3） | **PASS（P0/P1/P2 なし、P3 のみ）** — P2-1・P3-1・P3-2 解消確認 |
| D（横断最終・Savant タイムアウト代替） | — | **PASS（P0/P1/P2 なし、P3×2）** — 仕様・監査修正版要求・非ゴール・保護境界・テスト隔離・文書整合を確認 |

- 4 体目は Savant のタイムアウトを受け、`general` で代替（§1 記載）。
- パトロール指摘を受けた修正内容:
  - `deliver` の公開告知ループを `announcementsFor(...)` に一本化し、未使用の `discordAnnounceConfig` 引数を削除（設計メモ §3.3 も同期）。
  - 6/7 引数実委譲テストのフォールバック分岐を削除し、記録用 `Server` の設置を `assertNotNull` で必須化。`Bukkit.setServer` の Paper バージョンログ処理を避けるため `Bukkit.server` 私有 static フィールドへ反射で直接設置。
  - 同梱 `config.yml` の生値が `Integer 12` であることを固定。
  - `DiscordRejectingOutput` のコメントを「本番ゲート自体は `DiscordSrvRelayTest` で検証、ここでは deliver の再送・二重ログなしを検証」と明確化。

### 残存 P3（任意・非ブロッキング）
- `SlotAnnounceTest` の `uninstallRecordingServer()` は解除失敗を握りつぶし、finally の確認は「null または記録プロキシ残留」を許容する。現状 Bukkit を使う他テストは無く実害なし（C/D 指摘）。
- `TestPlugin` の `isEnabled()==false` を明示 assert していない、静的状態の並列実行ガードは未設定（C 指摘。現行は同一 JVM 内逐次実行で問題なし）。
- `readMinMult` は `ConfigurationSection.get` の `RuntimeException` を捕捉しない（B 指摘。生産の `YamlConfiguration` では欠落 null→12 で通常発現せず、監査要求の「設定自体を読めない場合と欠落・型不正を混同しない」を維持）。
- 設計メモ §3.3 のテスト設置方法は実装に合わせて「`Bukkit.server` フィールドを直接反射設置」に更新済み。

---

## 5. 未実施・未検証（証拠なし）

以下は本バッチの着工範囲外または実施していないため、**未実施・未検証** と明記する。証拠なく「検証済み」とはしない。

- **ライブテスト**: 既存 `live-test.ps1` にスロット告知を発火・検証するシナリオがないため、Mineflayer 2-Bot ライブテストは未実施。ゲーム内スクリーンショット・実クライアント確認も未実施（必要ならユーザーが検証スロットで別途確認）。
- **実 Discord 送信**: 実チャンネルへの送信、DiscordSRV/JDA 実機接続、実 Webhook 操作は未実施（単体テストは偽出力／記録プロキシのみ）。
- **本番配備**: 本番 `26.2 - コピー` へのステージ・設定反映・再起動は未実施（別承認）。
- **main 統合・CLOSED 化**: 2026-12-19 ユーザー承認後に `main` へ統合（`d6960aa3`）、統合後確認・CLOSED 承認を経て `CLOSED PASS`（§7）。統合前に最新 main `df2cdc48`（B-279 Fix-5・B-260b 取り込み後）をブランチへ取り込み、競合なし・`fugu-gacha` 共有差分は `Gacha*` のみで本バッチ対象ファイルと非重複・配線影響なしを再照合し、52 suites / 377 tests PASS を再実行済み（§3.1）。

---

## 6. 保護対象非接触

本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 DB/playerdata、`secrets/`、人 OP 名 5 名、`ai-worker/`、実 Discord サーバーには触れていない。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集せず、main 統合・CLOSED 承認後に main 側で更新した。

---

## 7. main 統合・CLOSED 化（2026-12-19）

- 統合前確認: `fugu-coord.ps1 check-main-clean` clean、`merge` リース `lease-9ed55406a5b5` 取得。最新 main `df2cdc48` をブランチへ取り込み（`d0b4dae6`、競合なし）、共有差分・既存 Discord 送出ゲート・実配線を再照合。
- 取り込み後再検証: `:fugu-gacha:cleanTest :fugu-gacha:test :fugu-gacha:jar` → **52 suites / 377 tests / failures 0 / errors 0 / skipped 0**、jar BUILD SUCCESSFUL（候補 `d0b4dae6`・証跡 `test-summary-merged.txt`）。
- ユーザー main 統合承認後に `main` へ `--no-ff` マージ: **merge コミット `d6960aa3`**（統合前 main `df2cdc48`、ブランチ tip `5b754bfb`）。競合なし、`git status` clean。
- merge リース `lease-9ed55406a5b5` を解放。`check-main-clean` clean を確認。
- ユーザー CLOSED 承認後に計画書を `CLOSED PASS` 化し、本検証記録・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` を更新。レーン登録解除と worktree 片付けを実施。
- 未実施は §5 のとおり（実クライアント確認・2-Bot ライブ・実 Discord 送信・本番配備は別承認）。
