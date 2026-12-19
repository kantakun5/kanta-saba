# B-270 独立パトロール D・再パトロール（Savant 1.4 Free Max）

- 日付: 2026-12-19
- 担当: Savant 1.4 Free Max 独立 Read-Only パトロール（general サブエージェント・自己検証禁止）
- 観点: `docs/player` ファクトチェック＋`distribution` ハーネス＋設定/`plugin.yml`/build
- 対象: `docs/player/*`（19 本）、`distribution/live-test/scenarios/b270-chat-ai.mjs`、`distribution/live-test/overlays/b270-chat-ai*.yml`、`distribution/scripts/{stage-prod-26.2.ps1,real-client-test.ps1}`、`ChatAiUiBotScenario.java`、`FuguClientBotMod.java`、`fugu-chat-ai` の `plugin.yml`/`config.yml`/`build.gradle.kts`、`settings.gradle.kts`
- 作業場所: `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b270-chat-ai`（ブランチ `feat/b270-chat-ai`）
- 基準 HEAD: `a0b7e5bc`（L0 骨格・実測 `a0b7e5bc0d219d275f637f91d921d168a1bfc995`）＋未コミットの L1〜L5 実装／修正
- 実施: 静的読取り・grep・`node --check`（mjs）・PowerShell パーサ・`config-swap.mjs selftest` のみ。ライブテスト／実クライアント／Gradle／git commit／本番配備は未実施（制約どおり）
- 前回レポート: `docs/audits/2026-12-19-B-270-patrol-D.md`（VERDICT PASS・P2 D-1〜D-3・P3 D-4〜D-6）

## 正本 SHA-256 確認

| 正本 | 実測 SHA-256 | Dot 監査-3 採用値 | 判定 |
|---|---|---|---|
| `docs/batches/B-270-CHAT-AI-ASSISTANT.md` | `DF6F347A7504F4D108F92C92044F8F6FF7A91BABC84EF8BC54FE8F42698693CF` | `DF6F347A…98693CF` | 一致 |
| `docs/audits/2026-12-19-B-270-chat-ai-design.md` | `93C646DE10BDCEBC9038578C1CC7E74A399F9A5036DA9B77C6E723BCB51863A0` | `93C646DE…1863A0` | 一致 |
| `docs/audits/2026-12-19-B-270-chat-ai-additional-design.md` | `3FEE2F0BB559A18DFAB35F39EAE7D4B349A87025CBC8E0379D51C215B37F1C67` | `3FEE2F0B…F1C67` | 一致 |

3 正本とも Dot 監査-3 の「修正版（独立再読・採用正本）」とバイト一致。正本・製品コード・他レポートは一切編集していない（本レポートのみ新規作成）。

## 結論

**VERDICT: PASS**

**P0=0 / P1=0 / P2=2（残存・うち 1 件は承認事項） / P3=5**

前回指摘 D-2〜D-6 はすべて解消を確認した。D-1 は低リスク追加（step 13b/13c）が実装され、残りは未実施理由つきで正直に記録されている（残存は P2 R-1）。修正による新たな P0/P1 の混入は検出していない。前回 PASS した config 41 キー・`plugin.yml`・build/settings・overlay・stage/real-client 追記（構文/CRLF）・docs 主要数値も壊れていない。P2 R-2 はテスト記録の鮮度（D 修正自体は 17:09 実行に含まれるが、その後の L1b 最終修正が記録外）で、製品欠陥ではない。

---

## 1. 前回指摘の解消判定

| 前回 | 判定 | 根拠（ファイル:行） |
|---|---|---|
| **[P2 D-1]** ライブ §7.3-9 の一部項目を検証しない | **部分解消**（13b/13c 追加。残存は R-1） | `b270-chat-ai.mjs:1066-1087`（13b: タイムアウト後 35 秒静観で自動再送なし＋通常質問の復旧＋1 件のみ）、`:1089-1166`（13c: bot1 20 秒飛行中の bot2 即応、同一人物の再質問はモック不達、回答到達後の枠解放）。未対応 5 項目は `docs/audits/2026-12-19-B-270-L5-impl-report.md:125-126` に理由つきで明記 |
| **[P2 D-2]** 実クライアントの段階表示が PASS 条件に無い／Core 不在構成 | **解消**（Core 不在は R-1 に残存） | `ChatAiUiBotScenario.java:70-77`（`MIN_SLOW_STAGE_KEYWORDS=2`・`FAST_ANSWER_BUDGET_MS=8000`）、`:572-586`（PASS 条件へ `slowStagesOk`/`fastOk` を追加）、`:400-438`（段階採取）、`:449-495`（速いモック＋`/a` 相当の Q3 ケース）、`:903-907`（metrics `slowStageCount`/`fastAnswerSeen`/`fastElapsedMs`/`fastStagesSeen`）、`:60-64`（§7.4(b) Core 不在は未実施と Javadoc 明記） |
| **[P2 D-3]** step 9 がハンター 2 系統を区別しない | **解消** | `b270-chat-ai.mjs:882-887`（`<player_data>` 抽出後、Combat 行 `/^・戦闘職[^\n]*: XP [^\n]*、算出SP [^\n]*、次レベルまで残り/m` と Jobs 行 `/^・[^\n]*(?:Hunter|ハンター)[^\n]*レベル[^\n]*現在XP[^\n]*次レベルまで残り/m` を別々に必須化）、`:896-904`（`<player_data>` 欠落も FAIL）。形式は実装と一致: `PlayerDataSnapshot.java:886-889`（戦闘職ハンター行）、`:651-656`（Jobs 行）、`:661`（`Jobsの職業` 見出し）、`fugu-chat-ai/src/main/java/dev/fugu/chatai/data/DataFormats.java:28-41`（見出し＋行を改行連結・インデントなし = `^・` が成立） |
| **[P3 D-4]** チケット名「土」が実表示「ダート」と不一致 | **解消** | `docs/player/11-gacha-casino.md:15,19,33` が「ダート（土）」表記（15 行目に「ゲーム内のチケット表示名は「ダート」です。」）。実表示の裏取り: `fugu-gacha/src/main/java/dev/fugu/gacha/GachaTicketItems.java:31`（`DIRT("§8", "§8ダート", …)`）、`GachaHubPanelProvider.java:703`（`case DIRT -> "ダート"`）。`docs/player` の「土」は上記 3 行のみ（すべて括弧書き）で他ファイルに同様の不一致なし |
| **[P3 D-5]** `budgetMs` 20 分は不足（推測） | **解消** | `b270-chat-ai.mjs:44-48`（根拠コメント付きで `30 * 60 * 1000`）。`run.mjs:100-111` が `mod.budgetMs` を実際に使用 |
| **[P3 D-6]** 証跡 notes に Bot UUID | **解消** | `b270-chat-ai.mjs:612-613`（notes は `baselineOp bot1=<bool> bot2=<bool> bots=<名>` のみ）。`node:crypto` import なし（`:30-32` は fs/http/path のみ）、`offlineUuid` 残存なし。notes 21 箇所を再点検: 出力は件数・真偽・固定段階語・モード名のみで、本文/nonce/鍵/UUID 値はなし（UUID は `hasUuid`/`uuid=` の真偽フラグのみ: `:782,894,1285`） |

## 2. 修正による新規 P0/P1 の混入検査（独立実行）

- `node --check distribution/live-test/scenarios/b270-chat-ai.mjs` → **PASS（exit 0、Node v24.19.0）**。
- PowerShell パーサ（`Language.Parser.ParseFile`）: `stage-prod-26.2.ps1`／`real-client-test.ps1` とも **エラー 0**。改行は stage 2,136／real-client 2,827 すべて CRLF（bare LF 0）。
- `config-swap.mjs selftest` → **ok, exit 0**。overlay の dotted キー（`local.base-url` 等）は `config-swap.mjs:28-107` が section.field として解決し、`b270-chat-ai.yml:7-14` の 8 設定・`b270-chat-ai-disabled.yml:8` の `enabled:false` は現行 config に適用可能なことを静的確認。
- 新 step の分岐・待機・後片付け: 13b は 45 秒遅延モックの残タイマーを `requests` 非増加（応答時のみ `completed` 増加）で観測しており破綻しない。13c はモード固定が受信時（`mjs:137-138`）である点と整合し、`finally` の config 復元（`:1379-1387`）・OP 復元（`:1396-1406`）・モック close（`:1407`）も維持。
- 証跡衛生・秘密非混入: `b270-chat-ai.mjs` に `sk-`/apiKey/password/secret なし。ペイロードは `payloadText` としてメモリ内検査のみ（`:146,316`）。`ChatAiUiBotScenario` の report/metrics は段階語・真偽・件数のみで質問文や nonce を出さない（`:879-934`）。
- コンパイル整合: `ChatAiUiBotScenario.java` の最終更新 17:06 は、`compileClientBotJava` 成功を記録した 17:09 の実行より前で、当該修正を含む。`FuguClientBotMod.java:370-376` の登録分岐も単純追加。`docs/audits/2026-12-19-B-270-unit-test.log` 末尾サマリで確認。
- docs サイズ上限: `docs/player` 19 本・合計 **95,046 バイト**・最大 6,840（`17-qol.md`）で単一 256 KiB／全体 1 MiB 以内（`KnowledgeBase.MAX_*` と整合）。全 19 本が `# ` 見出しで始まり、UTF-8 置換文字 0。内部パス・URL・UUID の混入なし。

## 3. 前回 PASS 項目の非退行確認

- **config 41 キー**: `fugu-chat-ai/src/main/resources/config.yml` の葉キーを実数えで 41。`ChatAiConfig.java:210-251` の既定値（local 28895/gemini-4-hydrogen-high、sarashina OFF/personal-data false、request 30/2/2048/65536/0.6、limits 10/50/200、answer 1200/25、history 200/20/5/365、persona 200、knowledge ""/false、consent 90/300/v1、budget false/500/5,000,000/500,000/0/0/0）と一致。config.yml は HEAD から未変更。
- **plugin.yml**: `/ai` の `permission:` 行のみ削除（`git diff a0b7e5bc` で 1 行）。`fugu.chatai.use` 既定 true／`fugu.chatai.admin` 既定 op、`aliases: [a]` は他 plugin.yml に `a` なし（全 plugin.yml 走査）。`softdepend` 10 件。
- **build/settings**: `build.gradle.kts:7-17`（compileOnly paper/sqlite/core-api＋テスト実体、launcher は testRuntimeOnly）、`:19-22`（jar 名 FuguChatAi）、`:24-45`（version 展開＋`docs/player/*.md`→`knowledge/`・欠損時 GradleException）、`:47-49`（useJUnitPlatform）。`settings.gradle.kts:77` に `"fugu-chat-ai"`。
- **stage/real-client**: `stage-prod-26.2.ps1:952`（`:fugu-chat-ai:jar`）、`:1509`（`FuguChatAi.jar`）、`:1784`（未指定時削除一覧）。`real-client-test.ps1:56-59`（TimeoutSec 420）、`:1999-2018`（config バックアップ登録）、`:2252-2317`（6 キー行単位書換え・復元は ConfigItems）。いずれも追記のみで意味的変更なし。
- **docs 主要数値**: 変更は 11 番のみで、レベル帯（1〜5/1〜7/1〜10/12〜45/28〜95/70〜280/200〜700/500〜1,550/1,000〜1,900/1,500〜2,048）・再抽選基準 1,500/1,000/1,000 と倍率 1〜40・無料 3%・天井 50・ジャックポット上限 500,000／積立 10%・日次最低 1,000 は `fugu-gacha/src/main/resources/config.yml:1,24-26,35-36,42,76-83` と一致。

## 4. 新規指摘

### P2

**[P2 R-1] D-1/D-2 の未実施範囲（ライブ証跡として未確認・承認事項）**
- 対象: `distribution/live-test/scenarios/b270-chat-ai.mjs`、`ChatAiUiBotScenario.java`
- 内容: ①02:00 跨ぎ（日付キー固定）、②DB 再起動時の台帳復旧、③予算 `CONFIRMED`/`UNKNOWN_PENDING` の内部状態、④同時 3 件目（全体上限）拒否、⑤Core 不在・旧 API 構成の実クライアント分離、は未検査のまま。L5 レポート §9（`:125-126`）とシナリオ Javadoc（`ChatAiUiBotScenario.java:60-64`）に正直に記載され、①〜③は L1/L2 単体テスト（例: 01:59:59 受理→02:00:01 ワーカーで前日キー維持、`L1b` レポート §13）へ委譲、⑤は別ステージ構成・別承認とされている。
- 影響: 計画書 §6 の完了条件（`docs/batches/B-270-CHAT-AI-ASSISTANT.md:125`）と設計 §7.3-9／§7.4(b)（`docs/audits/2026-12-19-B-270-chat-ai-design.md:415,422`）はライブ証跡だけでは満たされていない。隠蔽ではなく、単体証跡による代替可否の明示承認が責任者に残っている状態。
- 対応案: 責任者が代替範囲を承認して計画書/検証記録へ記入するか、別承認の予約枠で追加検証する。

**[P2 R-2] `unit-test.log` と jar 記録が最終修正より前の実行（D 修正自体は包含、L1b 最終 ConsentService 修正は未包含）**
- 対象: `docs/audits/2026-12-19-B-270-unit-test.log`、`%LOCALAPPDATA%\Temp\fugu-build\wt-b270-chat-ai-e564676b\fugu-chat-ai\`
- 根拠: ログの実行は 17:09（jar `FuguChatAi-0.1.0-CHATAI.jar` SHA-256 `7C74AF2F…D1161`・426,966 B、chat-ai **354 tests** / skipped 1、companion 514 tests、`compileClientBotJava` 成功、knowledge 18 本＋README、classes 149、BOT_HITS=0）。D 修正（11 番 17:03、mjs 17:05、`ChatAiUiBotScenario` 17:06）はこの実行に含まれる。一方 17:15 に `ConsentService.java`/`ConsentServiceTest.java`（L1b の A-1 追補）が更新され、17:16 の再実行は build 成果物の XML で **34 suites / 357 tests / failures 0 / errors 0 / skipped 1** だったが、docs のログ・jar は更新されていない（jar は 17:09 のまま）。
- 影響: 最終ツリーのテスト結果は XML（揮発性の build 成果物）にしか残らず、計画書完了条件の「結果をファイル保存」（`docs/batches/B-270-CHAT-AI-ASSISTANT.md:116-117`）としての記録が 1 リビジョン古い。テスト自体は PASS しているため欠陥ではない。
- 対応案: 最終ツリーで `:fugu-chat-ai:test`＋`:fugu-chat-ai:jar` を再実行し、`unit-test.log` と jar SHA を更新する。

### P3

**[P3 R-3] step 10 の再参加後に `bot1Ended` が戻らない**（`b270-chat-ai.mjs:929-936`、`finally` は `:1389`）
- 連投で bot1 が切断→再参加した場合、`bot1Ended=false` に戻さないため末尾の `consent revoke`/`clear` がスキップされる。次回 step 1 が正規化するため影響は軽微（既存コード由来）。

**[P3 R-4] step 13c の個人 in-flight 拒否文言は記録のみで必須条件でない**（`b270-chat-ai.mjs:1145-1154`）
- ハード条件は「再質問がモックへ届かない」こと。文言「前の質問に回答を作成中です」は notes 記録のみなので、別理由（無言破棄等）でも PASS し得る。

**[P3 R-5] step 13c の時間余裕は約 9 秒で、極端に遅い環境では偽 FAIL の可能性**（`:1119-1156`）
- bot1 の 20 秒遅延に対し、bot2 の交換＋再質問は 11 秒前後で進む想定。負荷で遅れると再質問が回答後に送られ「モックへ送信」で落ち得る（実装欠陥ではなくフレーク余地）。

**[P3 R-6] fast ケースの 8 秒予算は slow モックの 3 秒より大きく「即応」を厳密には判別しない**（`ChatAiUiBotScenario.java:77,458,576`）
- モック遅延が仮に 3 秒のままでも 8 秒以内に収まる。段階省略の許容確認としては妥当だが、即応性の証明としては緩め。

**[P3 R-7] `unit-test.log` の jar 行で Length の値が空**（ログ末尾サマリ）
- `…jar.Length bytes / SHA-256 7C74…` とバイト長だけ欠けている（SHA はあり）。証跡の完全性の軽微な不足。

## 5. 未確認・限界（正直な記載）

1. **ライブ（2-Bot）・実クライアント OpenGL は未実行**（禁止）。mjs/Java シナリオは静的読取りと `node --check`・パーサのみで、実行時挙動・画面は未証明。
2. **Gradle は未実行**。単体テスト・jar は `unit-test.log` と build 成果物（XML・jar）の参照に留まり、私自身の再実行ではない。`ChatAiUiBotScenario` のコンパイルは 17:09 ログの `compileClientBotJava` 成功（17:06 更新を含む）に依拠。
3. `docs/player` は D-4 該当（11 番）を全文と実表示名コードで確認し、主要数値は抜き取り再照合したが、全 19 本・全数値の独立再照合ではない（前回 D の約 70 項目抜き取りを踏襲）。
4. Core 不在・旧 API 構成、02:00 跨ぎ、DB 再起動復旧、予算内部状態は未検査（R-1）。
5. `KnowledgeBaseTest.symlinkedExternalFileFallsBack` は Windows の symlink 権限なしで 1 件 skip。知識 DB 外部 dir の symlink 挙動はこの PC では未実証。
6. 外部ステータス（参考・私の観点外）: `patrol-A-recheck.md` は 17:14 時点で P1 A-r1（tombstone 起動時残骸）を残置と判定していた。その後 17:15 に `ConsentService` 修正、17:16 に再実行（357 PASS）があるが、A の再確認レポートは未存在のため、最終的な A 判定は指揮官の確認事項。
7. step 14 の「切断後に完了した回答は履歴確定しない」は追加設計 §3.5 の解釈に依存する（L5 レポート §8.8 も同旨）。ライブ実行で解釈が異なれば判定が変わる。
