# B-270 独立パトロール C 再報告（データ収集アダプタ群と実フォーマット整合 = L3）

- 日付: 2026-12-19
- 担当: `ember-patrol`（独立 Read-Only 監査・自己検証禁止）
- 対象: `fugu-chat-ai/src/main/java/dev/fugu/chatai/data/*`（20 ファイル）＋ `fugu-chat-ai/src/test/java/dev/fugu/chatai/data/*`（16 ファイル・`@Test` 96 件）。境界として `ChatPromptBuilder`・`ChatAiService`・`FuguChatAiPlugin`・`fugu-combat` の `CombatXpCurve` を読み取りのみで確認した。
- 基準: ブランチ `feat/b270-chat-ai`、HEAD `a0b7e5bc0d219d275f637f91d921d168a1bfc995`。修正は作業ツリー未コミット（対象 main の更新時刻 17:04–17:05、test 17:04–17:07、ビルド JAR 17:09:33 で、修正レポート記載の対象ファイルと一致）。
- 正本 SHA-256 確認（実測が Dot 判定票3 `2026-12-19-B-270-dot-audit-3.md` の修正版列と全件一致）:
  - `docs/batches/B-270-CHAT-AI-ASSISTANT.md` = `DF6F347A7504F4D108F92C92044F8F6FF7A91BABC84EF8BC54FE8F42698693CF`
  - `docs/audits/2026-12-19-B-270-chat-ai-design.md` = `93C646DE10BDCEBC9038578C1CC7E74A399F9A5036DA9B77C6E723BCB51863A0`
  - `docs/audits/2026-12-19-B-270-chat-ai-additional-design.md` = `3FEE2F0BB559A18DFAB35F39EAE7D4B349A87025CBC8E0379D51C215B37F1C67`
- 監査範囲の制限: Gradle・ライブ・実クライアント・実 API/実データへの接触なし（静的読取り・grep・javap のみ）。単体テストの PASS は `2026-12-19-B-270-unit-test.log` と JAR 実測による間接確認であり、本パトロールでの再実行ではない（末尾「未確認事項」参照）。

---

## 結論

**VERDICT: PASS（P0=0/P1=0）**

`P0=0 / P1=1→0 / P2=1（残存 C-6）/ P3=9`

- 前回 P1 [C-1]（Life 過去履歴の未同梱）はコード・テスト実体で解消を確認した。履歴は LOCAL_VERIFIED かつ LIFE_QUESTS 必要時のみ「過去の依頼履歴（直近7日）」として描画され、EXTERNAL では承認カテゴリ全部でも一切送信されない二重ゲートになっている。
- 前回 P2 のうち C-2（Core 遅延リンク）・C-3（Life 読取専用 URI 統一）・C-4（Jobs センチネル）・C-5（Advancement/Inventory の null 化）・C-7（残滓ラベル）は解消。P3 C-11 はテスト追加で解消。
- C-6（算出 SP のラベル意味論）は設計 §2.3 の式どおり現状維持という L3a 判断（§8.7 記録）を確認したが、製品の現行 3 プール表示と異なる成分値を「戦闘SP / 生涯SP」と表示する問題は残るため**残存 P2** とする。式の写し間違いではなく正本解釈の問題であり、ラベル改訂か 3 プール総量への切替え＋§2.3 改訂の指揮官判断を要する。
- 修正起因の新たな P0/P1/P2 は確認できなかった。前回 PASS（型付き許可リスト・節隔離・各リーダー実フォーマット・読取専用・非漏洩）は維持されている。

---

## 前回指摘の解消判定（根拠コード・テスト実体）

### [P1 C-1] Life 過去履歴 — 解消

- 取得: `LifeDataReader.java:268-295` の `readRecentHistoryEntries` が `LifeHistoryEntry(dayKey, jobCatalogName, templateCatalogName, status)` を返す。共通クエリ `:297-326` は `day_key` を SELECT し、範囲 `[today-7, today)`・`status IN (1,3)`（COMPLETED/CLAIMED）・`ORDER BY day_key DESC, slot ASC`・`LIMIT 21`。妥当性は `:328-340`（slot/tier・職範囲・日付実在・状態）で検証。旧 `readRecentHistory` は同一クエリへ寄せて互換維持（`:227-259`）。
- 保持: `PlayerDataSnapshot.java:37` が第 16 節 `lifeHistory`、`:120-124` の `LifeHistoryEntry` は日付・職名・テンプレート名・状態の 4 項目のみ（報酬・進捗・UUID・座標・自由文のフィールドなし）。旧 15 引数コンストラクタ `:44-77` が互換用に残り新節を unavailable とし、`empty()` `:170-188` は 16 節全 unavailable で canonical を呼ぶ。`PersistentPlayerData.java:22-66` も旧 9 引数互換＋新 10 引数を併設。
- 収集: `PlayerDataCollector.java:104-119` は LIFE_QUESTS 必要時のみ `readRecentHistoryEntries(playerId, dayKey)` を同梱し、`:202-218` で第 16 引数に渡す。読取不能（`Optional.empty()`）と読取可・履歴なし（空リスト）が区別され、前者は unavailable、後者は「履歴はありません」表示になる（`PlayerDataSnapshot.java:814-841`）。
- 射影・描画: `FieldAllowList.java:79-82` のキーテンプレート＋`:241-251` の CATALOG_TEXT 型＋`:172-178` の「非 LOCAL では `lifehistory.*` を常時除外」が第一ゲート。`PlayerDataSnapshot.java:509-514` の「LOCAL_VERIFIED かつ LIFE_QUESTS のときだけ `renderHistory`」が第二ゲート。描画 `:814-841` は「過去の依頼履歴（直近7日）」見出しで日付・職名・テンプレ名・状態ラベル（`:843-852`）のみを出す。
- 境界: `ChatPromptBuilder.java:143-157` は LOCAL では `allCategories()`、EXTERNAL では承認∩必要で `formatForModel` を呼び、main コードでの `allowedFields()` 直接利用は `formatForModel` 内部（`PlayerDataSnapshot.java:495`）のみ。履歴のログ出力もない。Service 側は質問文の「依頼」等で LIFE_QUESTS を必要カテゴリに含める（`ChatAiService.java:2101-2103`、境界確認のみ）。
- テスト実体: `LifeDataReaderTest.java:150-176`（日付・職名・テンプレ名・状態、今日/8日前/ACTIVE 除外、欠損・不正日付・null は empty Optional）、`FieldAllowListTest.java:167-223`（型付きキー、`lifehistory.0.progress` 拒否、EXTERNAL で全承認でも履歴のみ落ちる）、`PlayerDataSnapshotTest.java:221-251`（LOCAL 描画＋EXTERNAL 全カテゴリ承認でも見出し・日付・テンプレ名なし）、`PlayerDataCollectorTest.java:72-110`（Collector 同梱＋EXTERNAL 非混入）。

### [P2 C-2] Core 遅延リンク — 解消（テスト方式の残件は P3-9）

- `CoreCurrencyAdapter.java:51-74`: フィールドは通貨 ID 文字列・`Supplier`・`disabled` のみで、コンストラクタは文字列保持と trim だけ（Core 型を生成・解決しない）。
- `CoreCurrencyAdapter.java:81-120`: `CurrencyId` 生成（`:86`）・サービス解決・`getBalance` は全て `balanceMinor` 内の try に入り、`LinkageError` は恒久無効化（`:114-116`）、一時的不在はその回のみ空。
- `PlayerDataCollector.java:30-38` の構築が Core 不在でも失敗せず、節単位の `safe` ゲート（`:233-241`）が `LinkageError` をその節の unavailable に倒す。`FuguChatAiPlugin.java:95-102` の `catch (Throwable)` は残るが、Core 不在で Collector 構築が落ちる原因は消えたため安全側の残置として扱う。
- テスト: `CoreCurrencyAdapterTest.java:98-122`（フィールドに Core 型なし・構築時に resolver を呼ばない）、`:82-96`（LinkageError の恒久無効化・再解決なし）、`PlayerDataCollectorTest.java:114-133`（既定アダプタでも balance のみ unavailable、Life 節と履歴が available）。
- 補強（パトロール実施）: ログ記録と SHA 一致する JAR（`7C74AF2F…1161`）を javap し、コンストラクタ 3 本のバイトコードに Core 型参照が無く、`new CurrencyId` は `balanceMinor` 内（bytecode offset 15）にあることを確認した。

### [P2 C-3] Life 読取専用 URI — 解消

- `LifeDataReader.java:468-489`: `jdbc:sqlite:` + `lifeDb.toAbsolutePath().toUri()` + `?mode=ro` とし、plain open フォールバックも自前 `%3A` エンコードも削除（接続生成は `:483` の 1 箇所のみ）。Fishing（`FishingDataReader.java:91`）・Cooking（`CookingDataReader.java:65`）と同一形式。`PRAGMA busy_timeout`＋`query_only=ON` は `:491-496`。失敗時は null（未取得）に倒れる。
- テスト: `LifeDataReaderTest.java:179-205` が WAL モード＋writer 接続を開いたまま（本番_like 条件）で `readJobs` と履歴を読め、main ファイル SHA-256 と sidecar 集合が不変であることを固定。従来の rollback journal での SHA 不変も `:208-221` に残る。

### [P2 C-4] Jobs センチネル — 解消

- `JobsDataReader.java:131-135`: `level < 0 || experience < 0` のプログレッションが 1 件でもあれば読み取り全体を `Optional.empty()`（unavailable）へ倒し、`Math.max(0, …)` による 0 化は削除。`readAll` は null（`:43-47`）、`readHunter` は empty。最大 XP が読めない場合は残り null（未確認）のまま（`:136-140`）。
- テスト: `JobsDataReaderTest.java:100-122`（level/experience 各 -1 で全体 empty、2 件目が -1 でも全体 empty、空リストは「参加なし」として区別）。正常系の残り算出・最大時 null は `:82-97`。

### [P2 C-5] Advancement / Inventory の null 化 — 解消

- `AdvancementReader.java:50-53,80-83`: null プレイヤー・全体失敗で null（個別進捗例外のスキップ継続は維持）。`InventoryReader.java:45-48,62-65`: 同様に null プレイヤー・全体失敗で null、空リストは読取成功・計数スタックなしのときのみ。
- `LivePlayerData.java:79-93` の capture は各リーダの戻りをそのまま節に保持し（null はコンストラクタ `:35-44` で null のまま）、`PlayerDataCollector.java:187-200` は null 節を unavailable のままにする（非 null のときだけ available）。呼び出し側に null を available 化する経路はない。
- テスト: `AdvancementReaderTest.java:79-96`（null→null、失敗注入→null）、`InventoryReaderTest.java:85-125`（null→null、`getInventory` 失敗→null、エンダーチェスト途中失敗→null で部分集計を成功扱いしない）。

### [P2 C-6] 算出 SP の意味論 — 残存 P2（現状維持判断を確認）

- 実装は正本どおり: `CombatDataReader.java:93,107-116` が `jobPoolTotalSp`／`combatSp(combatXp)`（上限 40、`:204-217`）／`lifetimeSp(migratedLifetimeXp)`（`:219-232`）を算出し、設計メモ §2.3（`docs/audits/2026-12-19-B-270-chat-ai-design.md:57`）の「`jobPoolTotalSp` と同等式（+`combatSp` / `lifetimeSp`）」の文言と一致する。L3a 報告 §8.7 の「解釈判断のため実装者独断では変えず指揮官判断待ち」という記録も確認した。
- 残存理由: 製品の現行プレイヤー表示は 3 プール制（`fugu-combat/.../CombatXpCurve.java:70-83` の `combatPoolTotalSp`／`lifePoolTotalSp`／`jobPoolTotalSp`）であり、`combatSp` は旧 `totalSp` の成分（`:62-68`）、`lifetimeSp` は移行値由来の成分に過ぎない。描画ラベルは `PlayerDataSnapshot.java:877-879` の「戦闘SP（算出）」「生涯SP（算出）」のままで、成分である旨の注記がないため、モデルが GUI の SP と違う数値を断定して案内しうる。解消には (a) ラベルを「成分（旧算出式）」等へ明示するか、(b) 現行プール総量へ切替え＋§2.3 改訂のいずれかが必要であり、指揮官判断事項として残存 P2 とする。

### [P2 C-7] ハント残滓ラベル — 本体解消（詳細行の日付は P3-8）

- `PlayerDataSnapshot.java:768` のラベルが「直近（当日+前日保持）の残滓受取記録数」となり、保持範囲が明示された。テスト `PlayerDataSnapshotTest.java:254-279` が当該ラベル＋数値を固定。

### [P3 C-11] TypedValue テスト不足 — 解消

- `TypedValueTest.java:48-65` が追加した全角句読点（`。、，．：；…`）それぞれの拒否と `ダイヤモンド！` の受理を固定。`TypedValue.java:18-20` に「ゲートは第二層であり供給源が固定列挙であることが前提」が明記された。句読点なし自由文を通す構造限界自体は文書化済みとして受入れる。

---

## 修正による新たな問題の確認（混入なし）

- 履歴新節の射影漏れなし: `allowedFields` は履歴を型付きキー経由でのみ出し（`PlayerDataSnapshot.java:272-288`）、EXTERNAL では `filter`（`FieldAllowList.java:172-178`）と描画ゲート（`:509-514`）の二重で落ちる。内部 ID・自由文・座標・UUID を運ぶフィールドは履歴 record に存在しない。
- 16 引数化の互換破綻なし: 旧 15 引数コンストラクタ（`PlayerDataSnapshot.java:44-77`）で既存呼出が維持され、`ChatPromptBuilderTest`・`ChatAiTestFakes`（`PlayerDataSnapshot.empty` 経由）を含むテスト一式のコンパイル・実行はログの `BUILD SUCCESSFUL`（末尾参照）で確認できる。`fugu-chat-ai` 外に `PlayerDataSnapshot` を参照する製品コードはない（docs のみ）。
- Life URI 変更での読取失敗なし（通常経路）: Fishing/Cooking と同一の `toUri()` 形式へ統一され、WAL＋writer 稼働中の読取がテストで証明された（C-3）。読めない場合は fail-closed で unavailable になる。
- null 返却変更の呼出側 NPE/available 化なし: `LivePlayerData` コンストラクタ（`:35-44`）と `PlayerDataCollector`（`:187-200`）の双方が null 節を unavailable として扱い、`List.copyOf` は非 null 節にだけ適用される。
- テストの緩和なし: 履歴系テストは正確な値（日付・職名・テンプレ名・状態ラベル）と EXTERNAL 非混入を表明し、`AdvancementReaderTest`／`InventoryReaderTest` の期待値変更は契約変更（空成功値→null）への追随であり表明の緩和ではない。

## 前回 PASS の維持確認

- 型付き許可リスト: `FieldAllowList.of` の再検証（`:40-47`）・null scope fail-closed（`:144-146`）・未知キー拒否は不変。履歴キーの追加は型付きで閉じている。
- 節隔離: `PlayerDataCollector` の `safe`/`safeSection`（`:233-241,243-252`）が `RuntimeException | LinkageError` を節ごとに unavailable へ倒す構造は不変。死亡地点リーダは Collector/Snapshot に配線されていない（grep で不存在、前回どおり）。
- 読取専用: data 配下に書込み操作（INSERT/UPDATE/DELETE・`Files.write/copy/move`）は grep で不存在。Core 型 import は `CoreCurrencyAdapter` のみ。Fishing/Cooking の `mode=ro`＋`query_only` は不変。
- 未変更リーダー: Fishing/Cooking/Raid/Hunt/PlayerUx/Combat/Rpg は更新時刻が前回監査時点のままで、前回確認した実フォーマット写像（67 種内訳・40 種集合・Raid 集計・Hunt 合算・座標非送信等）が壊れていないことをファイル不変で確認した。

---

## 残存指摘（P3：旧 7 件＋細目 2 件）

1. **C-8 継続（P3）**: テンプレート名のカタログ外フォールバックが内部 ID を残す（`LifeQuestTemplateNames.java:56-62`）。履歴側は `isValidHistoryRow`（`LifeDataReader.java:328-340`）に当日セット側の tuple 照合がなく、未知 ID は生 ID のまま LOCAL 描画されうる（`TypedValue` の第二層ゲートで自由文・UUID 様は落ちる）。前回 P3 の継続＋履歴側の照合欠落として記録する。
2. **C-9 継続（P3）**: `PlayerDataCollector.java:187-200` が `LivePlayerData` の本人・ログイン世代照合をせずに live 節を採用する。Service 経路は capture 前に flight の gate で同一性を確認する（`ChatAiService.java:956-968`）ため即時誤配線は起きないが、Collector 単体の防御層としては未実装のまま。
3. **C-10 継続（P3）**: RPG の欠損境界（`RpgDataReader.java:62` の本人キー不在時 0、`readUnlockedNodes` の破損時も空集合）は前回どおり。attack-tree の「不在＝製品デフォルト」と「破損＝unavailable」の区別は未導入。
4. **C-12 継続（P3）**: `FishingDataReader.java:25-26,101-115` はカタログ外 ID を所有数・最大記録に含める（Javadoc 明記）。実 DB はカタログ内のみのため通常不発。
5. **C-13 継続（P3）**: Combat の境界（未知職で職SP 0 の断定表示 `CombatDataReader.java:93`、無効スキル行の計数 `:94-106`、Collector が `readCombat`/`readHunter` で YAML を 2 度読む `:120-133`）は前回どおり。
6. **C-14 継続（P3）**: 描画境界（進捗タイトル上限 100 字 `AdvancementReader.java:39` とカタログ上限 64 字 `TypedValue.java:30` の不一致、数量不在時の `"0"` 表示 `PlayerDataSnapshot.java:788`、スロット番号を持たない枠振り直し）は前回どおり。履歴側も、null 要素を含む手作りスナップショットでは射影インデックスと描画ループ（`PlayerDataSnapshot.java:824-830` の先頭欠落で break）のずれがありうるが、実経路のリーダは null 要素を生成しないため到達しない。
7. **C-15 継続（P3）**: 通貨 ID は `fugu_coin` ハードコード（`CoreCurrencyAdapter.java:39,60`）で、`config.yml` に通貨キーはない。運用側が通貨 ID を変えた場合は安全側に未取得へ倒れる。
8. **C-7 残（P3）**: ハント詳細行「本日の付与」は受理時 `dayKey` ではなくリーダ読取時点の現在日で判定する（`HuntDataReader.java:84-96,113-121`）。Collector は `dayKey` を渡さない（`PlayerDataCollector.java:170-177`）。02:00 境界を跨いだ数秒の窓でのみ詳細行がずれる（残滓記録数本体には影響なし）。
9. **C-2 残テスト（P3）**: Core クラス不在を模した ClassLoader テストはない（test クラスパスに `fugu-core-api` を含むため `build.gradle.kts:15`、現行テストはサーバなし代替）。コード構成と javap（上記 C-2）で解消は確認したが、実行による証明は残る。

---

## 未確認事項・限界（正直な記録）

1. 本パトロールは Gradle・ライブ・実クライアントを実行していない（制約）。`2026-12-19-B-270-unit-test.log` の記録（chat-ai 354 tests / failures 0 / errors 0 / skipped 1、companion 514 PASS、`:fugu-chat-ai:jar` の SHA-256 `7C74AF2F…1161`）については、(a) JAR 実ファイルの SHA-256 がログ記録と完全一致、(b) JAR 時刻（17:09:33）より新しい main/test ソースが作業ツリーに存在しない、(c) 現ツリーの `@Test` 総数 354 がログと一致、の 3 点で現行ツリー版への対応を裏取りした。companion 514 件はログ記録のみで本パトロールでは数えていない。
2. Jobs Reborn の反射経路（`getExperience`/`getMaxExperience` の実返値）は実 Jobs では未検証のままで、フェイクによる写像テストのみ（L3a 報告 §6-3 と同旨）。
3. Advancement/Inventory の Bukkit 実経路は MockBukkit 無しの単体環境では未検証（純ロジックと失敗注入のみ）。
4. SQLite WAL は writer 稼働中＋reader `mode=ro` の読取がテストで証明されたが、writer 停止直後・clean-close 時の WAL 読取可否は未検証。clean な WAL DB では `mode=ro` が空の `-shm`/`-wal` sidecar を生成しうる（main ファイル不変、L3a 報告 §8.3 の実測記録）。本番は writer 常駐が前提で、読めない場合は fail-closed（unavailable）に倒れる。
5. Life テンプレート日本語名 24 件の名称と実際の活動内容の一致は未裏取り（前回と同旨。ID と tuple の一致は確認済み）。
6. Combat の `migrated-lifetime-xp` の鮮度は未確認（C-6 参照）。
7. 本報告の範囲は L3（data 配下）とその直接の配線境界までであり、Consent/Service の世代管理・最終的な送信判定は各担当パトロールに委ねる。
