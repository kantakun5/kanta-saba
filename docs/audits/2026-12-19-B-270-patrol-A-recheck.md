# B-270 独立パトロール A・再パトロール報告書（コマンド・サービス・レート・クライアント・セキュリティ・同意・段階表示・ActionBarLease = L1 本体）

- 日付: 2026-12-19
- 担当: 独立パトロール A・再担当（サブエージェント、Read-Only 監査・自己検証禁止。本レポート以外は編集していない）
- 対象: ブランチ `feat/b270-chat-ai`、基準 HEAD `a0b7e5bc0d219d275f637f91d921d168a1bfc995`。修正は作業ツリー未コミット（`git status` で確認）。Gradle・ライブ実行・commit はしていない（静的読取り・grep・SHA 実測のみ）。
- 対象コード: `fugu-chat-ai/src/main/java/dev/fugu/chatai/` の L1 全実装（`ChatAiService`・`ChatAiCommand`・`ChatAiClient`・`ChatRateLimiter`・`ChatJson`・`AnswerFormatter`・`ProgressNotifier`・`FuguChatAiPlugin`・`consent/*`・`core/ActionBarLease`）と L1 テスト。境界確認として `store/RequestLedger.java`・`store/ChatAiDatabase.java`（同意撤回・予約・TX 例外分離部分）のみ読取（詳細判定はパトロール B 担当）。
- 必読資料: 正本 3 文書、`2026-12-19-B-270-dot-audit-3.md`（変更なし）、前回レポート `2026-12-19-B-270-patrol-A.md`、修正レポート L1a §7・L1b §13・L2 §6、`2026-12-19-B-270-unit-test.log`。
- 正本 SHA-256（実測。Dot 再監査判定票 `2026-12-19-B-270-dot-audit-3.md` の revised 正本と一致）:
  - `docs/batches/B-270-CHAT-AI-ASSISTANT.md` = `DF6F347A7504F4D108F92C92044F8F6FF7A91BABC84EF8BC54FE8F42698693CF`
  - `docs/audits/2026-12-19-B-270-chat-ai-design.md` = `93C646DE10BDCEBC9038578C1CC7E74A399F9A5036DA9B77C6E723BCB51863A0`
  - `docs/audits/2026-12-19-B-270-chat-ai-additional-design.md` = `3FEE2F0BB559A18DFAB35F39EAE7D4B349A87025CBC8E0379D51C215B37F1C67`
  - （参考: dot-audit-3 自体の実測 SHA は `6E4E91DD74157304C684CB09FFCEC40BFD54465D631212FCD42D8783D5A62A0D`）

## 結論

**VERDICT: FAIL（P0=0/P1=1）**

`P0=0 / P1=1 / P2=3 / P3=8`

- 前回 P1 の主経路はコードとテストの実体で解消を確認した（A-2/B-3 の耐久日次、A-3 の非ブロッキング終了、A-4/A-5 のエポック閉鎖と受理時 dayKey、B-2 境界の handoff 直列化）。既定 OFF・plugin.yml 権限・同意 UX・status 読取専用・ActionBar チャットのみ・秘密非出力の退行も確認されなかった。
- ただし A-1 の write-ahead tombstone には、書込失敗分岐での残存 P1 が1件ある（[P1 A-r1]。DB フォールバックを試みず再起動で旧同意が復活しうる）。このため完了条件 `P0=0/P1=0` にはまだ達しない。
- 修正による新たな P0/P1 の混入は A-r1 以外確認されなかった。P2/P3 は [A-r2] 以下に再評価して列挙する。

## 前回 P1 の解消判定（コード・テスト実体）

### [A-1] 同意撤回の耐久 write-ahead tombstone — 主経路は解消、書込失敗分岐に [P1 A-r1] 残存

- 解消済みの主経路:
  - 永続化形式と書込: tombstone は DB キューに依存しない別ファイル（`<UUID> <撤回epoch ms>` 行）へ、temp ファイル書込＋`force(true)`＋atomic move（不可時通常 move）＋親ディレクトリ best-effort sync で書換える（`consent/ConsentService.java:42-48,569-621`）。`revokeAll` はチャレンジ失効・キャッシュ除去後、DB 撤回（`store.revokeAsync`）より先に tombstone を耐久化し、書込失敗時は `false`、DB 失敗時も tombstone を残す順序である（`:329-354`）。
  - 起動時読込と旧 grant の無効化: コンストラクタで `loadTombstones()` を実行し（`:139-150,536-566`）、判定は「同意付与時刻 ≦ tombstone 時刻なら無効」（`:500-503`、`hasValidConsent`/`hasValidConsentFor`/`refreshAsync` で適用 `:380-382,403-404,454-462`）。読込不能時は `tombstoneUnavailable=true` で全体を閉じる（`:561-565`）。
  - 新 grant でのみ解除: `grant` は DB 保存成功後にキャッシュし、その後でのみ tombstone を解除する。保存失敗時はキャッシュも解除もしない（`:258-275`）。解除書換えが失敗してエントリが戻っても、付与時刻が tombstone より後ならブロックされない設計である（`:267-271,521-533`）。
  - 本番配線: `FuguChatAiPlugin` がプラグインデータフォルダの `consent-tombstones.dat` を渡す新コンストラクタを唯一の本番構築箇所で使っている（`FuguChatAiPlugin.java:81-86`。本番コードで file 無しコンストラクタを使う箇所は無いことを grep で確認）。
  - 再起動相当テスト: DB 撤回失敗（`store.failRevoke=true`）→同一 tombstone ファイルで新インスタンスでも閉鎖→新規 grant で解除→再起動相当で有効、tombstone が旧 grant より新しい場合の無効化、`closeLocally` の即時閉鎖まで検証されている（`consent/ConsentServiceTest.java:252-310`）。
- 残存: tombstone ファイル書込自体が失敗する分岐では、同一ランタイムの閉鎖は維持されるが再起動後に旧同意が復活しうる（詳細は [P1 A-r1]）。

### [A-2/B-3] 個人日次 50 回の耐久確認と reload 状態保持 — 解消

- 耐久確認: `RequestLedger.reserveAsync(accepted, dailyLimit)` が同一 TX 内で、既存 request_id の同一性確認後の読戻し（再判定なし）と、新規挿入時の `chat_usage` 成功数＋未解決（`ACCEPTED`/`SENT`/`UNKNOWN`）件数の集計を行い、上限以上なら挿入せず `DailyLimitExceededException` を投げる（`store/RequestLedger.java:98-117,152-182`）。COMMITTED は usage 側のみで数え二重計上しない。
- サービス側処理: 受理時に固定した設定値（`max(1, limits.dailyLimit())`）を渡し（`ChatAiService.java:886-892,2461-2465`）、本番アダプタが実台帳へそのまま渡すことを確認（`:2837-2843`。フェイク経由ではない）。`DailyLimitExceededException` は cause 連鎖（最大12段＋単純名フォールバック）で検出し、日次上限拒否として表示ゲート通過時のみ通知し、`settleFlight(false)` でメモリ受理枠を戻す（CD は契約どおり残る）。送信・保存は行わない（`:893-917,2471-2483`）。実台帳側の例外は COMMIT 前失敗として確定ロールバックで再throwされ（`store/ChatAiDatabase.java:520-553`）、`future.get` の ExecutionException から検出できる構造である。
- reload: リミッタを差し替えず同一インスタンスへ `reconfigure(newConfig)` を呼ぶ（`ChatAiService.java:518-531`）。`reconfigure` は limits と maxConcurrent だけを替え、`lastAcceptNanos`・in-flight・日次カウントを保持する（`ChatRateLimiter.java:80-85`）。上限を下げる reload では既存予約を追い出さず、新規受理だけが止まる。
- テスト: サービス層の再起動相当（新規リミッタ＋共有の耐久カウント共有フェイクで51件目相当が拒否されメモリ枠が戻ること、`ChatAiServiceTest.java:894-933`、フェイク実体 `ChatAiTestFakes.java:343-384`）と、実 DB 台帳の回帰群（`store/RequestLedgerTest.java:310,324,364,397` 付近。L2 報告 §6 が直接 JUnit での通過を記録）が揃っている。サービス×実 DB の統合ケースは無い点は未確認事項に記す。

### [A-3] `ChatAiClient` 終了の非ブロッキング化 — 解消

- `shutdown()` が所有 `HttpClient` へ `HttpClient.shutdown()`（順序付き・非ブロッキング）だけを呼び、`close()` はそれへ委譲する。JDK の `HttpClient.close()` を呼ぶ本番コードは無い（grep で Javadoc のみ確認）。`closed=true` は即時立てて新規送信を局所拒否し、実行中リクエストは背景で自前タイムアウトまで継続する。冪等性は `AtomicBoolean`、例外は握り潰し、外部注入クライアント（所有フラグ false）には触れない（`ChatAiClient.java:349-381`）。
- reload 経路（メインスレッド）の `old.close()`（`ChatAiService.java:540-546`）はこれで待たない。
- テスト: ブロックするフェイク Transport の処理中でも `close()/shutdown()` が2秒未満で戻り実行中リクエスト自体は背景で結了すること、実 JDK HttpClient 所有クライアントの即時・冪等な閉鎖と以後拒否、外部注入クライアント無傷を確認（`ChatAiClientTest.java:396-475`）。

### [A-4/A-5] プレイヤー単位閉鎖エポックと受理時 dayKey — 解消（主経路）

- エポック: プレイヤー単位の単調エポック（`ChatAiService.java:304-305,629-650`）。`invalidatePlayer` はエポックを同期的に進めてから登録済み flight を取消する（`:1660-1676`）。revoke はメインスレッドで `invalidatePlayer` の後に `ConsentService.closeLocally`（チャレンジ失効・キャッシュ除去・tombstone 耐久化）を同期実行し、その後に非同期の耐久撤回を試行する（`ChatAiCommand.java:449-488`）。clear は受付時に `invalidatePlayer` してから非同期で耐久削除する（`ChatAiCommand.java:258-276`、`ChatAiService.java:1942-1947`）。quit はプラグインリスナーと `onPlayerQuit` で閉鎖する（`FuguChatAiPlugin.java:302-313`、`ChatAiService.java:599-613`）。reload/stop は `handoffLock` 内で構成世代更新と一緒にエポックを進める（`:448-450,480-483`。エントリ未作成プレイヤーへの適用漏れは [P3 A-r11]）。
- flight 未登録フローへの適用: `submitQuestion` の同期区間でログイン世代・構成世代・開始単調時刻に加え、エポック・受理壁時計・東京02:00日キーを捕捉してワーカーへ渡す（`:709-732`）。ワーカーは起動照合後・同意確認後・履歴再読込後・flight 登録時に `isSamePreFlightSession`（running・構成世代・ログイン世代・エポック）で照合し（`:771,791,799,819,881,2413-2430`）、handoff・commit 決定・表示ゲートでもエポックを照合する（`:1603,1340,1713`）。登録順序は `inFlight.put` の後に取消判定を行うため、invalidate との競合でも取りこぼさない（`:880-884` と `:1664-1674`）。
- テスト: 本番同等の固定2スレッド executor で「先行2件処理中＋キュー内質問＋revoke/clear」で送信されず、他プレイヤーへの影響も無いことを検証（`ChatAiServiceTest.java:706-778`）。エポック追加前の登録済みフロー向けテスト（handoff 前取消・handoff 後取消・期限切れ送信0）は引き続き成立している（`:807-891`）。
- [A-5] dayKey: 受理壁時計と日キーを submit 同期区間で固定し、ワーカー開始・02:00 跨ぎ後も受理日のキーでレート・台帳・Life 根拠日を固定する（`:712-717,824-828`）。境界跨ぎテスト（submit 01:59:59 JST → ワーカー02:00:01 JST で前日キー維持）を確認（`ChatAiServiceTest.java:781-804`）。

### 参考 [B-2] handoff の直列境界 — L1 側で解消

- 最終再照合（本人・オンライン・権限・ログイン/履歴/構成世代・エポック・現在同意・期限）・残時間判定（送信開始前に `remainingMillis > 0`）・非ブロッキング送信開始（`completeAsync` の呼び出しと future 取得）までを同一 `handoffLock` 区間で行い、HTTP 結果待ちはロック外である（`ChatAiService.java:1118-1159,1593-1627,2198-2204`）。同期例外時は送信有無不明として課金不明側へ倒す（`:1138-1155`）。本番 `completeAsync` は JSON 組立・env 解決・`supplyAsync` 投入で即時戻るため、ロック保持中のブロッキングも確認されなかった（`ChatAiClient.java:193-218`）。
- テスト: 取消が先で送信0／引渡しが先で送信1・取消で破棄・表示なし・コミットなし、期限切れ送信0の両順序をラッチ付きで検証（`ChatAiServiceTest.java:807-891`）。

## 指摘（重大度順）

### [P1 A-r1] tombstone 書込失敗時は DB 撤回を試みず、再起動で旧同意が復活しうる

- 場所: `consent/ConsentService.java:339-341`（書込失敗で即 `false`）、`:506-518`（メモリへのマージは書込前に行うが書込結果だけを返す）、`:553-559`（読込時の不正行を skip し unavailable にしない）。
- 根拠: 追加設計 §1.3「保存失敗・照合不能・未読込みは閉鎖を維持し、再起動・reload 時も旧同意を自動復活させない」、§3.5「撤回保存失敗…を証明できないときは旧同意を自動復元せず」。
- 内容: メインスレッドの `closeLocally` と非同期 `revokeAll` の両方でファイル書込が失敗した場合、メモリ上の tombstone により同一ランタイムは閉鎖維持され成功通知も出ない（この点は正しい）。しかし `revokeAll` は書込失敗時に DB 撤回を一切試みないため、DB 側の旧同意行は有効なまま残り、耐久記録はどこにも無い。再起動すると読込対象のエントリが無く（他プレイヤーのエントリだけが存在しても同様）、`tombstoneUnavailable=false` のまま DB 行が再読込されて同意が復活し、再同意なしに送信可能になる。副次的に、読込時の不正行は skip されるため部分破損時も同じ復活が起こりうる（atomic move のため通常は起きにくいが fail-open である）。
- 前回 A-1 を P1 とした基準（耐久記録が無く再起動で復活する）と同じ構造であり、トリガーが「DB TX 未コミット」から「tombstone 書込失敗（ファイルロック・権限・ディスク）」に狭まった点だけが異なるため P1 とする。書込失敗のテストは存在しない。
- 修正案: 書込失敗時も DB 撤回を試行し、DB 成功（行＋世代アンカーで耐久化）なら成功扱いに寄せる。両方失敗時のみ閉鎖維持で `false`。読込時の不正行は skip せず `tombstoneUnavailable=true`（全体閉鎖）に倒す。回帰テスト: 書けないパスで revoke → 新インスタンス＋同一 store でも閉鎖（DB フォールバック成功時）、両方失敗時はランタイム閉鎖維持と成功通知なしを確認する。

### [P2 A-r2] 外部個人データ同意が再起動後に復元されず、質問のみ同意へ黙って格下げされる（前回 A-6 維持）

- 場所: `ChatAiService.java:1206-1207,1871-1876`（再読込候補は `Set.of()` の質問のみポリシーだけ）、`consent/ConsentService.java:422-428`・`store/ChatAiDatabase.java:327-329`（検索は policy_hash 完全一致のみ）。
- 内容: 保存済みカテゴリ付き外部個人同意は再起動後に見つからず、質問のみポリシーの再案内になり、同意表示でも「有効な同意なし」と誤表示される。安全側（送信されない）ため P2 のまま。修正案は前回どおり「scope 単位の最新有効行」検索の追加。

### [P2 A-r3] 禁止パターン検出が無く、秘密様入力がそのまま送信・履歴保存される（前回 A-7 維持）

- 場所: `ChatAiService.java:668-703`（権限・空・文字数・有効化・経路の判定のみでパターン検査なし。`Pattern` の使用も無いことを grep で確認）、警告はヘルプ（`ChatAiCommand.java:629`）と外部同意文面のみ。
- 根拠: 追加設計 §2.2・§8「禁止パターンが見つかった入力は送信・履歴保存せず警告し、本文をログに出さない」。対象パターン一覧が正本に無いため、確定後に送信前検査と単体テストの追加が必要。現状は P2 のまま。

### [P2 A-r4] タイムアウト確定後も実 HTTP が継続する間、通信枠（同時制限）が解放される（前回 A-8 維持）

- 場所: `ChatAiService.java:1157-1166`（`clientFuture.get(remaining)` のタイムアウトで即確定し、future への cancel 呼出しは確認できない）、`:1573-1584`（settle で limiter 完了＝個人/全体枠解放）、`ChatAiClient.java:218`（`supplyAsync` のタスクは取消も終端待ちもしない）。
- 内容: サービス側期限で UNKNOWN_PENDING 確定すると、背景の HTTP は自前タイムアウトまで継続する間に新規質問が受理され、実際の同時 HTTP 数が maxConcurrent を超えうる。予算予約は UNKNOWN_PENDING で保持されるため費用上限は守られ、handoff 前の残時間判定（B-2 修正）で送信開始側は是正されたが、送信後の枠維持は未達のまま。P2 のまま。

### [P3 A-r5] 段階表示の呼出タイミングにより THINKING がほぼ常時省略される（前回 A-9 維持）

- 場所: `ChatAiService.java:932-948`（受付表示直後に THINKING を一度だけ評価し、300ms 未満で落とす）、以降の再評価予約は無い。
- 内容: Notifier 単体の省略規則は正本どおりだが、サービス統合としては「受付→回答作成中→回答」になりやすい。修正案は前回どおり（次回表示可能時刻への再評価予約、またはフェーズ遷移時の経過判定）。

### [P3 A-r6] ProgressNotifier の「保持中リース」統合経路がテストされていない（前回 A-11 維持）

- 場所: `ChatAiTestFakes.java:742-746`（FakeGateway.acquire は常に空）、`ProgressNotifierTest`（有効化ケースはゲートウェイ利用不可＝チャットのみ）。
- 内容: 本番は既定無効（チャットのみ）のため現行影響は無いが、将来の有効化時に通る acquire→renew→false 時停止→自トークン release の統合は未検証。初回バー文面と受付段階の不一致も前回どおり。P3 のまま。

### [P3 A-r7] テスト証跡の残り（前回 A-12 の部分残存）

- 解消した部分: `2026-12-19-B-270-unit-test.log:71-82` に件数サマリ（chat-ai 354 tests / skipped=1、companion 514 tests、jar 同梱確認）が追記され、静的集計した `@Test` 総数 354 件と一致することを確認した。
- 残存: `ChatAiCommandTest.java:338-342` の主張の無い空テストと、`:345-360` の「docs を含むか空なら可」という弱い主張はそのまま。サマリ行 `:80` の jar サイズ表記は「.Length bytes」と値が欠けたままである（証跡の体裁上の問題）。いずれも製品動作には影響しないため P3。

### [P3 A-r8] 正本が前提する設定ゲートの一部が未定義のまま実装されている（前回 A-13 維持）

- 場所: `ChatAiService.java:1364-1366`（履歴保存は常時 `true` 固定で、保存 ON/OFF の設定キーが `config.yml:32-36` にも型にも無い）、送信先保持の確認フラグも無い。
- 内容: 現行設定体系とは一貫しているが、「保持方針が未確認なら経路 OFF」「保存 ON のときだけ履歴保持」を機械的に判定できない。指揮官側で設定キーの追加か現行運用の正本明記が望ましい。P3 のまま。

### [P3 A-r9] 停滞した非同期 revoke と新規 grant の競合で、成功通知を受けた grant が DB 上で無効化されうる（新規）

- 場所: `ChatAiCommand.java:468,473-485`（メインで即時閉鎖後、非同期で `revokeConsent` を実行）、`ChatAiService.java:1863`（revoke 時刻は非同期実行開始時に取得）、`consent/ConsentService.java:329-354`、`store/ChatAiDatabase.java:403-410`（DB 撤回は granted_at の条件なしに全有効行を失効）。
- 内容: revoke クリック後・完了通知前に再質問→再 grant が挟まると、DB 直列順序次第で「grant 保存 → 旧 revoke の一括撤回」の順になり、成功通知を受けた新規同意が DB 上で失効する。ランタイムキャッシュは grant 対象行を保持しうるためキャッシュと DB が乖離するが、同一プレイヤー自身の競合に限られ、確定 TX の同意再照合で保存・表示は止まる。主経路の正常 grant（revoke 完了後の再同意）は妨げられないため P3。

### [P3 A-r10] メインスレッドでの tombstone 同期書込がメインを短時間止めうる（新規・設計上のトレードオフ）

- 場所: `ChatAiCommand.java:468` → `consent/ConsentService.java:310-318,569-609`（temp 書込＋`force(true)`＋move＋親 sync）。
- 内容: 即時閉鎖のための同期耐久化であり、小ファイルのため実害は小さいが、ディスク遅延時には tick を圧迫しうる。非同期側の `revokeAll` でも同じ書換えを再実行する。現設計のまま受入可否は指揮官判断。P3。

### [P3 A-r11] reload/stop のエポック前進はエントリ未作成プレイヤーに届かず、構成世代に依存する（新規）

- 場所: `ChatAiService.java:629-650`（`epochOf` はエントリを作成せず、`advanceAllPlayerEpochs` は既存エントリだけを走査）、`:448-450,480-483`。
- 内容: 初回質問だけのプレイヤーは reload/stop でエポックが進まないが、同一処理内で構成世代も進み `running` も倒れるため、現在のゲート（`isSamePreFlightSession`・handoff・表示ゲート）では遮断される。将来エポック単独で判定するゲートを足すと漏れる脆弱な依存であり、`playerEpochs` が除去されず無制限に蓄積する点も含め P3。

### [P3 A-r12] clear の二重 invalidate による過剰拒否の窓（新規）

- 場所: `ChatAiCommand.java:258-268`（コマンドで invalidate 後に非同期 clear を投入）、`ChatAiService.java:1942-1947`（`clearHistory` 内でも再度 invalidate）。
- 内容: clear クリック直後・非同期側の invalidate 開始前に受理された新規質問は、DB の clear 完了とは無関係にエポック不一致で無言キャンセルされうる。安全側の過剰拒否であり、送信・保存の漏れにはならないため P3。

## 退行なし確認（PASS 根拠）

- [PASS] 既定 OFF: `config.yml:5,11,15,16,49`（enabled/allow-verified-local/external-enabled/personal-data/budget が全て無効側）＋ `ChatAiConfig.defaults()` 同値。質問は DISABLED 文言で即時停止する（`ChatAiService.java:694-702`）。
- [PASS] plugin.yml 権限: `commands.ai` に権限行は無く aliases のみで、権限は executor に一元化されている（`plugin.yml:19-30`、`ChatAiCommand.java:71-111,540-546`）。revoke は raw args 最優先で本人同一性のみで動作する（`:71-76,449-489`）。
- [PASS] 同意 UX: 本人へのみ `[同意する]/[拒否]/[撤回]/[同意を確認]` の `RUN_COMMAND` ボタン（nonce は Base64url）。同意後の自動再送は無く、無同意時は取得・収集・台帳記録を一切しない（`ChatAiService.java:788-802,1299-1318`）。
- [PASS] status 読取専用: ハンドラは getter のみで停止・取消・リース変更をしない（`ChatAiCommand.java:540-594`）。
- [PASS] ActionBar チャットのみ: 本番配線は `new ProgressNotifier()`（既定無効ゲートウェイ）であり（`FuguChatAiPlugin.java:104`、`ProgressNotifier.java:87`、`core/ActionBarLease.java:89-123`）、本番コードに `outboxGateway(true)` の呼出しは無い（grep）。直接送信・生パケットの混入も確認されなかった。
- [PASS] 秘密非出力: 前回から新規の本文・鍵・nonce のログ出力経路は確認されなかった（`consent/ConsentService.java:564,606` と `ChatAiService.java:2393` は固定文のみ）。例外をログするプラグイン経路の混入可能性は前回の未確認事項のまま（下記）。
- [PASS] テスト実体: 修正で追加された回帰テストは主張を伴い、実装都合への緩めは確認されなかった（固定2スレッドでのキュー内質問、両順序 handoff、境界跨ぎ dayKey、再起動相当 tombstone、制限変更 reconfigure、ブロック中 shutdown を確認）。フェイクの `DailyLimitExceededException` は単純名フォールバックで検出する設計だが、本番アダプタは実例外を渡す型であり、実台帳テストが別途存在する（前述）。

## 未確認事項・限界

- テスト実行結果: 本パトロールは Gradle 実行禁止のため再実行していない。緑の証跡は指揮官記録の `2026-12-19-B-270-unit-test.log`（354 tests / 1 skipped、companion 514 tests、jar 同梱確認）に依存し、静的 `@Test` 総数 354 件の一致までを確認した範囲である。
- [P1 A-r1] の書込失敗分岐と [P3 A-r9] の競合はコード読解による構成可能性の指摘であり、実ファイル・実スレッドでの再現実験は行っていない。
- サービス層の日次拒否はフェイク台帳で、実台帳の日次照合は台帳単体テストで検証されている。サービス×実 RequestLedger×実 DB を通す統合ケースは存在せず、例外の cause 連鎖は静的読解で裏取りした範囲である。
- Core 不在・旧 API 構成での実クラスリンク、実クライアントでの段階表示・同意ボタン操作、アクションバーの描画、実 API 接続、予約枠検証は未実施（いずれも別承認事項）。ActionBar は当面チャットのみであり、上記は現行配線の安全性に影響しない。
- L2 内部（DB TX の詳細、世代アンカーの復旧判定等）はパトロール B の担当範囲であり、本レポートの [A-2/B-3]・[B-2] 判定以外の B 指摘の再判定はしていない。例外スタックトレースへの秘密混入の可能性（`FuguChatAiPlugin` の例外ログ）も前回どおり未確認である。
