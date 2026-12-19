# B-270 独立パトロール A・最終検証報告書（L1 本体・再パトロール A-r1 修正確認）

- 日付: 2026-12-19
- 担当: 独立パトロール A・最終検証担当（サブエージェント、Read-Only 監査・自己検証禁止。本レポート以外は編集していない）
- 対象: ブランチ `feat/b270-chat-ai`、基準 HEAD `a0b7e5bc0d219d275f637f91d921d168a1bfc995`。修正は作業ツリー未コミット。Gradle・ライブ実行・commit はしていない（静的読取り・grep・SHA 実測・静的件数集計のみ）。
- 対象コード: `fugu-chat-ai/src/main/java/dev/fugu/chatai/consent/ConsentService.java`、`fugu-chat-ai/src/test/java/dev/fugu/chatai/consent/ConsentServiceTest.java`。経路確認として `ChatAiCommand.java`（revoke）・`ChatAiService.java`（`revokeConsent`）・`FuguChatAiPlugin.java`（配線）・`store/ChatAiDatabase.java`（DB 撤回実体）・`ChatAiTestFakes.java`（`FakeConsentStore`）を読取。
- 必読資料: 正本 3 文書、`2026-12-19-B-270-dot-audit-3.md`（変更なし）、`2026-12-19-B-270-patrol-A-recheck.md`（[P1 A-r1] 判定基準）、`2026-12-19-B-270-L1b-impl-report.md` §14、`2026-12-19-B-270-unit-test.log`。
- 正本 SHA-256（実測。dot-audit-3 の revised 正本と一致し、対象 4 ファイルに差分なし）:
  - `docs/batches/B-270-CHAT-AI-ASSISTANT.md` = `DF6F347A7504F4D108F92C92044F8F6FF7A91BABC84EF8BC54FE8F42698693CF`
  - `docs/audits/2026-12-19-B-270-chat-ai-design.md` = `93C646DE10BDCEBC9038578C1CC7E74A399F9A5036DA9B77C6E723BCB51863A0`
  - `docs/audits/2026-12-19-B-270-chat-ai-additional-design.md` = `3FEE2F0BB559A18DFAB35F39EAE7D4B349A87025CBC8E0379D51C215B37F1C67`
  - （参考: dot-audit-3 自体の実測 SHA は `6E4E91DD74157304C684CB09FFCEC40BFD54465D631212FCD42D8783D5A62A0D`）

## 結論

**VERDICT: PASS**

`P0=0 / P1=0 / P2=4 / P3=8`

- [P1 A-r1] はコード・テスト実体の双方で解消を確認した。tombstone 書込失敗時も DB 撤回を必ず試行し、DB 成功で耐久化成功（true）、両方失敗／store null で閉鎖維持のまま false（成功通知なし）となる。読込時の不正行は skip せず全体閉鎖に倒れる。
- 修正による新たな P0/P1 の混入は確認されなかった。前回 PASS 範囲（A-2/B-3・A-3・A-4/A-5・B-2 境界・既定 OFF・権限・同意 UX・status 読取専用・ActionBar チャットのみ・秘密非出力）への退行も確認されなかった。
- ただし、読込不能時の全体閉鎖フラグがその後の書込成功で解除される相互作用について、複合故障条件付きの残存 [P2 A-v1] を新規に 1 件認めた（P1 基準の単一故障経路ではないため VERDICT は PASS）。前回残存 P2=3／P3=8 はそのまま再掲し、合計 P2=4／P3=8 とする。

## [P1 A-r1] 解消確認（コード・テスト実体）

### revokeAll の DB フォールバック

- `revokeAll` はチャレンジ失効・キャッシュ除去（`ConsentService.java:338-340`）の後、`persistTombstone` の戻り値を無視して必ず DB 撤回へ進む（`:343-355`）。書込失敗で即 false になる旧分岐は無い。
- メモリ閉鎖の維持: `persistTombstone` はファイル書込の前にメモリへマージする（`:508-520`、特に `:510`）ため、書込が失敗しても同一ランタイムの tombstone エントリは残り、キャッシュ除去と合わせて閉鎖が維持される。`hasValidConsent` はキャッシュ不在／tombstone 遮断で false、`currentStatus` は撤回扱い（`:366-369,374-390`）。
- 成功条件の分岐: DB 撤回成功（`await(store.revokeAsync(...))`）で `true`（`:347-349`）、DB 例外・timeout・interrupt は catch して interrupt フラグを復元したうえで `false`（`:350-355`、`await` の変換は `:717-728`）、store==null は DB 試行なしに `false`（`:344-346`）。いずれも閉鎖は維持される。
- DB 実体の確かさ: 本番アダプタは `ChatAiDatabase.revokeConsentsAsync` へ委譲する（`ConsentService.java:169-171`）。実体は同一 TX で未撤回行を全件失効し（`store/ChatAiDatabase.java:392-410`）、commit 後に生成アンカーを書く。アンカー書込が失敗した場合は future が例外となり `revokeAll` は false（保守側）になる（`:417-422`）。DB 成功時は行＋アンカーで耐久化され、再起動相当の `refreshAsync` は撤回行を見てキャッシュへ戻さない（`ConsentService.java:452-465`）。
- 成功通知条件の保持: revoke コマンドはメインスレッドで `closeLocally` した後（`ChatAiCommand.java:463-472`）、非同期の `ChatAiService.revokeConsent`（`ChatAiService.java:1855-1864`）→`revokeAll` の結果が `true` のときだけ成功文を出す（`ChatAiCommand.java:473-485`）。両方失敗時は失敗文（停止維持・再試行案内）になる構造は不変である。
- 既存挙動・Javadoc の整合: tombstone 成功＋DB 失敗時は従来どおり false（DB 例外分岐）で、tombstone が再起動後も閉鎖する（既存テスト `ConsentServiceTest.java:252-280`）。メソッド Javadoc は新分岐（両方失敗時のみ false・成功通知は耐久化成功時のみ）を明記し（`ConsentService.java:321-330`）、クラス Javadoc の「耐久化できない撤回は成功を報告しない」記述（`:42-48`）とも矛盾しない。

### loadTombstones の fail-closed

- 空行・`#` コメント以外の行は、分割数が 2 でなければ例外を投げ（`ConsentService.java:551-557`）、UUID/`long` の不正は `UUID.fromString`／`Long.parseLong` の例外がそのまま伝播する（`:558-559`）。いずれも既存 catch で `tombstoneRevokedAtMs.clear()`＋`tombstoneUnavailable=true`＋固定文警告（本文・行内容をログしない）に倒れる（`:562-566`）。正常行が混在しても、検証不能として全体が閉鎖する（`hasValidConsent`／`hasValidConsentFor` の unavailable ガード `:375,398`、`refreshAsync` の遮断 `:456-461`）。
- 読込不能（IOException 等）時の既存 fail-closed も維持されている（同一 catch）。空行・コメントのみのファイルは従来どおり正常として扱われる（`:548-550`）。

### 回帰テスト 3 件の実効性

- 書込不能パスの作り方は確実である: 通常ファイル `blocker` の配下を tombstone パスにするため（`ConsentServiceTest.java:315-317,338-340`）、書込時の `Files.createDirectories(parent)`（`ConsentService.java:572-575`）が「ファイルが既に存在する」例外で必ず失敗する。権限・OS・運用者権限に依存しない構成である。
- (a) 書込不能＋DB 成功: `revokeAll` が `true`、store 行が撤回済み、同一 store の新インスタンス（再起動相当）でも DB 撤回行により閉鎖維持・旧同意不復活を直接検証する（`:312-334`）。旧コード（書込失敗で即 false・DB 未試行）では `assertTrue`（`:323`）と store の撤回確認（`:326`）の双方で失敗する回帰感度のあるテストである。
- (b) 書込不能＋DB 失敗（`store.failRevoke=true`）: `false`・閉鎖維持・store 行は未撤回・status は撤回扱いを確認する（`:337-354`）。成功を主張しないことを戻り値と状態の双方で検証している。
- (c) 正常行＋不正行混在: 他プレイヤーの正常行と `GARBAGE` 行を混在させたファイルで新インスタンスを構築すると、`refreshAsync` 後も対象プレイヤーの同意が閉鎖され status が撤回扱いになる（`:357-374`）。旧コード（不正行 skip）ではキャッシュへ戻って検証に失敗する回帰感度がある。
- フェイク実体（`ChatAiTestFakes.java:299-325`）は DB 撤回の失敗を `failedFuture`、成功を全対象行の `revokedAtMs` 設定として忠実に模しており、テストの緩めは確認されなかった。なお UUID／long 不正の各形式は個別テストが無く、分割数不正と同じ catch 経路へ落ちることをコードで確認した範囲である（下記限界）。

## 新たな P0/P1 の混入確認と新規指摘

### 混入なしを確認した範囲

- 成功通知条件: 上記のとおり `revokeAll` の真値のみが成功文につながり、書込失敗＋DB 成功の `true` は DB 行で耐久化を確認してからの報告である（`ConsentService.java:347-349`、`ChatAiCommand.java:476-481`）。
- `closeLocally` → `revokeConsent` → `revokeAll` の流れ: メインスレッドの `closeLocally`（`ConsentService.java:310-319`、戻り値はコマンドで意図的に無視される `ChatAiCommand.java:468`）で即時閉鎖したうえで、非同期側は tombstone 再試行＋DB フォールバックを行う。書込不能でも非同期側が DB へ到達するようになった点が A-r1 修正の本質であり、流れの後退はない。
- 原子的書換え: temp＋`force(true)`＋atomic move（不可時通常 move）＋親 sync の構造は不変（`ConsentService.java:570-610`）。
- grant 後の解除（通常ファイル経路）: DB 保存成功後にのみキャッシュと tombstone 解除を行う（`:267-274`、`clearTombstone` `:523-535`）。既存の再起動相当テスト（`:252-280,298-310`）の前提は壊れていない。
- 他プレイヤー・正常ファイルへの影響: 正常ファイルの読込・書換え経路は不変であり、修正で影響が広がるのは不正行を含むファイルの閉鎖方向のみである（例外は下記 [P2 A-v1] の複合条件）。

### [P2 A-v1] 読込不能時の全体閉鎖が、その後の書込成功で解除され、過去の tombstone エントリが失われたまま復活しうる（複合故障条件付き・関連残存）

- 場所: `ConsentService.java:563-564`（読込不能時にマップを `clear()`）、`:515-517`（`persistTombstone` の書込成功で `tombstoneUnavailable=false`）、`:529-530`（`clearTombstone` の書込成功で同解除）。
- 内容: 起動時にファイルが読込不能（§14 修正後は不正行混在も含む）だと、メモリ上の tombstone は全て消去され全体閉鎖になる。しかし、その後に誰かが revoke（`persistTombstone`）または grant（`clearTombstone`）で書換えに成功すると、消去済みのマップしか含まないファイルで上書きされ、unavailable フラグも解除される。この時点で、過去に DB 撤回が失敗して DB 行が有効なまま残り、tombstone ファイルだけが頼りだったプレイヤーは、再同意なしに旧同意が復活しうる（書き換え後のファイルしか残らないため、再起動後も同様）。
- 重大度の理由: フラグ解除コード自体は §14 修正以前から存在する関連残存であり、顕在化には「読込不能な起動」＋「DB 撤回失敗で有効なままの旧行」＋「他者による書換え成功」という複合条件が要る（単一故障では起きない）。そのため P1 ではなく P2 とする。ただし §14 で不正行が読込不能トリガーに追加されたことで条件は広がっており、放置すると A-r1 の閉鎖保証に穴が残る。
- 修正案: 読込不能時はランタイム中に unavailable を解除せず（書込成功でも閉鎖を維持し、再起動時に検証可能なファイルから再読込する）、または書換えで既存ファイルを上書きしない。回復手順（再起動）を警告ログに明記することも併せて検討する。

## 退行なし確認（前回 PASS 範囲）

- [PASS] 既定 OFF・権限: `config.yml:5,11,15,16,49` の全ゲートが無効側。`plugin.yml:19-23` の `commands.ai` に権限行は無く、権限定義（`:24-30`）と executor 側判定に一元化されている。revoke は本人同一性のみで動作する（`ChatAiCommand.java:449-489`）。
- [PASS] 同意 UX・status 読取専用: 同意ボタン・本人限定の構造は §14 修正範囲外で不変。status ハンドラは getter のみで状態を変更しない（`ChatAiCommand.java:540-594`）。
- [PASS] ActionBar チャットのみ: 本番配線は `new ProgressNotifier()`（`FuguChatAiPlugin.java:104`）であり、`outboxGateway(true)` の呼出しは本番コードに無いことを grep で確認した。
- [PASS] 秘密非出力: tombstone の読込・書込失敗ログは固定文のみで、行内容・UUID・本文を出さない（`ConsentService.java:565,607`）。
- [PASS] 前回 P1 解消範囲（A-2/B-3 耐久日次、A-3 非ブロッキング終了、A-4/A-5 エポック閉鎖と受理時 dayKey、B-2 境界）: §14 の修正対象は `ConsentService` とそのテストに限られ（L1b 報告 §14）、上記スポット確認でも退行は確認されなかった。

## 残存指摘（前回再掲＋新規 [P2 A-v1]）

### [P2 A-r2] 外部個人データ同意が再起動後に復元されず質問のみ同意へ格下げされる（前回 A-6 維持）

- 場所: `ChatAiService.java:1206-1207,1871-1876`、`consent/ConsentService.java:422-428`、`store/ChatAiDatabase.java:327-329`（検索は policy_hash 完全一致のみ）。安全側のため P2 のまま。修正案は「scope 単位の最新有効行」検索の追加。

### [P2 A-r3] 禁止パターン検出が無く秘密様入力がそのまま送信・保存される（前回 A-7 維持）

- 場所: `ChatAiService.java:668-703`、警告はヘルプと同意文面のみ。追加設計 §2.2・§8 に対し、対象パターン一覧の確定後に送信前検査と単体テストの追加が必要。P2 のまま。

### [P2 A-r4] タイムアウト確定後も実 HTTP が継続する間、通信枠が解放される（前回 A-8 維持）

- 場所: `ChatAiService.java:1157-1166,1573-1584`、`ChatAiClient.java:218`。予算予約は UNKNOWN_PENDING で保持されるため費用上限は守られるが、実際の同時 HTTP 数が上限を超えうる。P2 のまま。

### [P2 A-v1] 読込不能時の全体閉鎖が書込成功で解除され旧 tombstone が失われる（新規・上記）

- 複合条件付きのため P2。詳細は上記「新たな P0/P1 の混入確認と新規指摘」を参照。

### [P3 A-r5] 段階表示の呼出タイミングにより THINKING がほぼ常時省略される（前回 A-9 維持）

- 場所: `ChatAiService.java:932-948`。Notifier 単体の規則は正本どおりだが、サービス統合では省略されやすい。P3 のまま。

### [P3 A-r6] ProgressNotifier の保持中リース統合経路がテストされていない（前回 A-11 維持）

- 場所: `ChatAiTestFakes.java:742-746`、`ProgressNotifierTest`（有効化ケースはチャットのみ）。既定無効のため現行影響なし。P3 のまま。

### [P3 A-r7] テスト証跡の残り（前回 A-12 の部分残存・jar サイズ表記は解消）

- 解消: 最終ログで jar サイズ欠けは修正された（下記）。残存: `ChatAiCommandTest.java:338-342` の空テストと `:345-360` の弱い主張はそのまま。いずれも製品動作に影響しないため P3 のまま。

### [P3 A-r8] 正本が前提する設定ゲートの一部が未定義のまま実装されている（前回 A-13 維持）

- 場所: `ChatAiService.java:1364-1366`、`config.yml:32-36`。履歴保存 ON/OFF の設定キーが無い。指揮官側で設定追加か正本明記が望ましい。P3 のまま。

### [P3 A-r9] 停滞した非同期 revoke と新規 grant の競合で成功通知済み grant が DB 上で無効化されうる（前回新規・維持）

- 場所: `ChatAiCommand.java:468,473-485`、`ChatAiService.java:1863`、`consent/ConsentService.java:329-354`、`store/ChatAiDatabase.java:403-410`。同一プレイヤー自身の競合に限られ、確定 TX の再照合で保存・表示は止まるため P3 のまま。

### [P3 A-r10] メインスレッドでの tombstone 同期書込がメインを短時間止めうる（前回新規・維持）

- 場所: `ChatAiCommand.java:468` → `consent/ConsentService.java:310-318,569-609`。即時閉鎖のための設計上のトレードオフ。P3 のまま。

### [P3 A-r11] reload/stop のエポック前進はエントリ未作成プレイヤーに届かない（前回新規・維持）

- 場所: `ChatAiService.java:629-650,448-450,480-483`。構成世代側で遮断されるため現行は安全。P3 のまま。

### [P3 A-r12] clear の二重 invalidate による過剰拒否の窓（前回新規・維持）

- 場所: `ChatAiCommand.java:258-268`、`ChatAiService.java:1942-1947`。安全側の過剰拒否のため P3 のまま。

## unit-test.log 最終サマリとの整合

- `2026-12-19-B-270-unit-test.log:71-82` の最終サマリは、chat-ai 34 suites / 357 tests / failures=0 / errors=0 / skipped=1、companion 78 suites / 514 tests、jar 同梱確認（plugin.yml・config.yml・knowledge 18 本＋README・149 クラス・BOT_HITS=0）を記録する。
- 静的集計で裏取りした: `fugu-chat-ai/src/test` の `*Test.java` は 34 件、`@Test` 総数は 357 件であり、サマリと一致する。前回再パトロール時の 354 件＋§14 の新規 3 件＝357 件という増加も一致する。skipped 1 件は Windows 非管理者の symlink 制約による Assumption 中止として名指しされている（`:76`）。
- [A-r7] の jar サイズ欠けは最終ログで解消されている（`:80` に `426989 bytes` と SHA-256 が明記。旧表記の「.Length bytes」残存なし）。
- 実行順序の整合: `ConsentService.java`／`ConsentServiceTest.java` の更新時刻（2026-12-19 17:15）より最終ログの更新時刻（同 17:24）が新しく、最終サマリには §14 修正後の実行が反映されていると判断できる。

## 未確認事項・限界

- テスト再実行: 本パトロールは Gradle 実行禁止のため再実行していない。緑の証跡は指揮官記録の最終ログ、および上記の静的件数一致（34／357）に依存する。
- [P2 A-v1] および両方失敗時の再起動後復活（ファイルも DB も失敗した場合はランタイム閉鎖のみで、再起動後の旧行復活は原理的に残る。A-r1 修正案の受入条件どおり成功通知は出ない）は、コード読解による構成可能性の指摘であり、実ファイル・実スレッドでの再現実験は行っていない。
- UUID／long 不正、store==null の各形式は個別テストが無く、コード上の同一分岐・catch 経路の静的読解で確認した範囲である。サービス×実 DB を通す tombstone フォールバックの統合ケースも存在せず、DB 実体は静的読解（`ChatAiDatabase.java:384-425`）で裏取りした範囲である。
- 実クライアントでの段階表示・同意ボタン操作、ActionBar 描画、実 API 接続、予約枠検証は未実施（いずれも別承認事項）。ActionBar は引き続きチャットのみである。
- L2 内部（DB TX の詳細、世代アンカーの復旧判定、および [P2 A-v1] への相殺の有無）はパトロール B 担当範囲であり、本レポートの [A-2/B-3]・[B-2] 以外の B 指摘の再判定はしていない。例外スタックトレースへの秘密混入の可能性も前回どおり未確認である。
