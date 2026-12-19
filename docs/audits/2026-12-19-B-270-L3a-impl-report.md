# B-270 L3a（データ収集: 基盤・スナップショット・射影・Life/Combat/Rpg/Jobs）実装報告書

- 実施日: 2026-12-19（B-270 L3a担当・サブエージェント）
- 作業場所: `wt-b270-chat-ai`（ブランチ `feat/b270-chat-ai`、基準 HEAD `a0b7e5bc` L0骨格コミット済み）
- 正本: 計画書 `B-270-CHAT-AI-ASSISTANT.md`／設計メモ（§2.3・§4.6・§4.8）／追加設計メモ（§0〜§3・§8・§10）／Dot判定票3（P1/P2）／L0レポート（全て変更なし）
- **Gradle未実行**（同一モジュール並列ビルド衝突回避の指示どおり）。git commitなし。実API・実データ・本番・秘密への接触なし。
- 所有外ファイルは編集していない（`git status` 上の他レーン変更は L1/L2/L3b/L4/L5 担当分の並行作業）。

## 1. 実装内容

| ファイル | 内容 |
|---|---|
| `data/TypedValue.java` | `catalogText()` 実装。空白/長さ64超/制御文字/ASCII句読・記号/`§`/URL/UUID様・32桁hex/裸数値を拒否し整形（trim）済みカタログ名のみ許可。自由文を弾く型付き入口 |
| `data/FieldAllowList.java` | 12カテゴリ×キー体系＋期待Kindを定義（下記§3）。`of()` はKind不一致・未知キー・recordコンストラクタ直造の自由文CATALOG_TEXTも再検証して拒否。`filter()` は LOCAL=`needed`、EXTERNAL=`approved∩needed`、null scope は fail-closed 空。`keysFor()` は `{index}` プレースホルダ付きキー雛形を返す |
| `data/DataFormats.java` | `formatInt`（Locale固定の桁区切り）、`formatRemaining`（null→（未確認））、`section`（見出し＋行／取得不可マーカー）。未確認・未取得を0と書かない |
| `data/PlayerDataSnapshot.java` | `allowedFields()`（全セクション→型付き射影、釣りの最大サイズ/重量は0.1単位×10の整数フィールド、Jobs最大XPはXP+残りから導出、CombatハンターSPは同式で算出）和 `formatForModel(scope, approvedExternal, needed)`（カテゴリ順ブロック、取得不可は「（取得できませんでした）」、未確認は「（未確認）」、8000文字優先度省略・サロゲート境界回避）。Life依頼はステータス別ラベル（CLAIMING/UNKNOWN_PENDING/QUARANTINED=案内のみ、COMPLETED=受取案内のみ）＋セット全体隔離の警告行。Combatブロックに20秒保存遅延の注記 |
| `data/LivePlayerData.java` | `capture()` 実装。`Player`参照は保持せず同一tickで Jobs/Advancement/Inventory を各々隔離取得（失敗時はその節だけ null＝未取得）。コンストラクタでリスト防御コピー（null要素除去） |
| `data/LifeQuestTemplateNames.java` | 製品カタログ24IDのchat-ai側日本語名表を内蔵（§2参照）。表外IDはIDのまま、`null` は空文字 |
| `data/LifeDataReader.java` | `life.db` 読取専用JDBC（`mode=ro` URI→失敗時 `query_only=ON` フォールバック、ファイル不在時は接続しない）。`readJobs`（Lv100/カーブ逆行時は残りnull）、`readDailyQuests`（当日セットのみ・未生成は空スロットのセット＝未確認表示・構造不整合/テンプレtuple不一致/受領台帳矛盾はUNCONFIRMED・slot集合≠{0,1,2}は全枠UNCONFIRMED・セット隔離フラグ）、`readRecentHistory`（直近7日・COMPLETED/CLAIMEDのみ・最大21件） |
| `data/CombatDataReader.java` | `players.yml` 読取専用YAML。現在職表示名・職別XP（表示名キー）・`combat-xp`/`life-xp`・算出SP3種（下記）・解放スキル数（`skills.*.skill-id` 非空の件数のみ、UID/スキルIDは送らない）。`readHunter` は `job-xp.hunter`（level=0センチネル・残りnull） |
| `data/RpgDataReader.java` | `lifetime-xp.yml`（欠損時は空結果）＋`attack-tree.yml`（欠損時は解放0）。生涯XP・残りスキルポイント（獲得−攻撃ツリー消費、0下限）・解放ノード数（有効IDのみ重複排除） |
| `data/JobsDataReader.java` | Jobs Reborn リフレクション（`JobsMembership` 流儀）。`readAll` は未導入/失敗時 `null`、参加なし時空リスト。残りXPは `0<=exp<max` のときだけ算出（最大・無制限・読取失敗はnull＝未断定）。ハンターは表示名/短縮名の `hunter/ハンター/狩人` 一致（Combatハンターと区別） |
| `data/CoreCurrencyAdapter.java`（新規） | 所持金の唯一のCore型リンク先（§4）。公開シグネチャにCore型なし。互換ゲート通過時のみ `getBalance` 読取。LinkageError/旧APIは恒久無効化、一時的不在はその回だけ空 |
| `data/PlayerDataCollector.java` | `collect(playerId, live, dayKey, needed)` 実装。必要な節だけ読む（BALANCE→アダプタ、LIFE→`FuguLife/life.db`、COMBAT→`FuguCombat/players.yml`、RPG/HUNT→`FuguRpg`、FISHING→`FuguFishing/fishing.db`、COOKING→`FuguCooking/cooking.db`、RAID→`FuguRaid/raid-stats.yml`、JOBS/ADVANCEMENTS/INVENTORY→Live）。各節隔離（失敗はその節だけ未取得）。死亡地点は意図的に読まない。空の生活職リストは未取得として扱う（0断定回避） |
| `data/PersistentPlayerData.java` | L0の実装が完全（保持＋`empty()`）のため変更なし |

## 2. 実フォーマット根拠（参照した既存コード:行）

- Life DBスキーマ: `fugu-life/.../db/LifeDatabase.java:89-102`（life_job_progress）、`:111-126`（life_daily_quest_sets、quarantined列）、`:128-143`（life_daily_quests）、`:145-158`（life_quest_claim_acceptances）。ステータスコード: `quest/QuestSlotStatus.java:7-13`（0 ACTIVE/1 COMPLETED/2 CLAIMING/3 CLAIMED/4 UNKNOWN_PENDING/5 QUARANTINED）。受領行は COMPLETED→CLAIMING 遷移時に挿入: `quest/QuestClaimService.java:23,274,322`（→ CLAIMING/CLAIMED は受領行あり・ACTIVE/COMPLETED はなし、で矛盾判定）。
- 生活職日本語名（ordinal順）: `fugu-life-core/.../core/LifeJobId.java:6-13`（採掘師/農林料理師/漁師/鍛冶職人/錬金術師/建築士/探検家）。XPカーブ: `LifeXpCurve.java:20-27`（`120+n*35+n²/2`、Lv100=0）。
- テンプレート24IDとtuple: `LifeCompanionUiService.java:2193-2219`（productionCatalog）。**製品コードに日本語テンプレート名は存在しない**ことを確認（Companionクライアントは生ID表示: `fugu-companion-fabric/.../life/LifeClientState.java:904`、`/life` 側にも表示名表なし）。よって日本語名はIDの意味からchat-ai側で定義し、ID順・表外ID素通しとした。ティア名 BEGINNER/INTERMEDIATE/EXPERT（`LifeQuestDrawer.java:32-35`）→ 初級/中級/上級も同様にchat-ai側定義。
- Combat YAML: `fugu-combat/.../PlayerCombatStore.java:51-109`（読込）・`:254-316`（保存形。`job-xp` は正値のみ保存、保存は20秒周期flush `:239`）。職ID→表示名: `core/CombatJob.java:10-57,112-123`。SP式: `core/CombatXpCurve.java:28-30,34-46,48-60,80-103`（`jobPoolTotalSp`/`combatSp`/`lifetimeSp` を同式複写。設計§2.3の指示どおり）。現職なし時の職SP=0は `CombatTreeService.java:537-542` に倣った。
- RPG: `LifetimeXpStore.java:24-38,50-65`（トップレベル `<uuid>: long`、不在キー取得は0）、`SkillPointService.java:7-34`（獲得SP式と `availableSp`）、`AttackTreeService.java:22-34,45-63,143-152`（`players.<uuid>` のノードIDリスト・コスト表）、表示は残りSP: `ProgressCommand.java:68-81`。
- Jobs: `fugu-rpg/.../jobskill/JobsMembership.java:58-100`（反射経路 `getPlayerManager/getJobsPlayer/getJobProgression/getJob/getName/getLevel/getShortName`、未導入と参加なしの区別）。XP 3メソッド名は設計メモ§2.3の `javap` 確認済み事項に従った。ハンター別名: `jobskill/JobSkillType.java:138`。
- Currency: `fugu-core-api/.../currency/CurrencyService.java:19,207-217`（`getBalance(BalanceRequest)`→`BalanceResult(errorCode, Optional<Money>)`）、`Money.java:6-13`（`amountMinor`）、`ControlContext.java:9-20`。正規の読取ゲート（両サービス登録＋`OK/ACTIVE/adoptedContext`）: `fugu-player-ux/.../EconomyClient.java:484-504`、残高→minorの変換: 同 `:42-67`。通貨ID既定 `fugu_coin`: `fugu-life/.../LifePluginSettings.java:26`。
- 型付き射影・カテゴリ・送信禁止事項: 追加設計§2.1・§2.2、設計§4.6・§4.8、Dot判定票3のP1（個人データ・Core API分離）。

## 3. キー体系（FieldAllowList）

`balance.minor`／`lifejob.{i}.{name,level,xp_in_level,xp_to_next}`／`lifequest.day_key|whole_quarantined|{0-2}.{job_name,tier_name,template_name,status,progress,goal,reward_minor,reward_xp}`／`combat.{job_name,combat_xp,life_xp,job_sp,combat_sp,lifetime_sp,unlocked_skills}`＋`combatjob.{i}.{name,xp}`＋`combathunter.{name,xp,sp}`／`jobs.{i}.{name,level,xp,max_xp,xp_to_next}`／`rpg.{lifetime_xp,skill_points,unlocked_nodes}`／`adv.{done_count,title.{i}}`／`fishing.{dex_owned,dex_total,tournament_wins,best_size_x10,best_weight_x10,rarity.{i}.{name,count}}`／`cooking.{dex_owned,dex_total,profile_xp,chef_rank,three_star,feast_guests}`／`raid.{runs_started,extractions,deaths,boss_kills,total_loot_coins,best_run_coins,fastest_clear_ms}`／`hunt.{residue_collected,detail}`／`inventory.{i}.{material,amount}`。
キーは内部用でモデル文字列には出ない（描画は値から組み立てる）。名前/UUID/座標/自由文/NBT/Lore/本に相当するキーは存在しない。

## 4. 公開シグネチャ変更

- **既存シグネチャは維持**（L0のrecord/enum/コンストラクタ/`empty()`/`capture`/`collect` 等は変更なし。`PersistentPlayerData` は無変更）。
- 追加（加算的・互換）:
  - `PlayerDataCollector(Path, CoreCurrencyAdapter)` コンストラクタ＋`currencyAdapter()` ゲッタ。L1は従来どおり `(Path)` で可（内部で既定アダプタ生成）。
  - `CoreCurrencyAdapter`（新規公開クラス）: `CoreCurrencyAdapter()`／`(String currencyId)`、`Optional<Long> balanceMinor(UUID)`、`boolean isDisabled()`、`String currencyId()`。コンストラクタ `CoreCurrencyAdapter(String, Supplier<Optional<Resolved>>)` と内部record `Resolved` は同一パッケージ内テスト専用（package-private、公開APIにCore型を出さない）。
  - `FieldAllowList.keysFor` が返す集合の中身を `{index}` 雛形として実定義（L0は空集合スタブだった。シグネチャ自体は不変）。
- 意味論の確定（L0未確定だった点）: `JobsDataReader.readAll` の `null`=未導入/失敗・空リスト=参加なし。Combatハンター `JobLevel.level=0` はセンチネル（戦闘職にレベルカーブなし）、`xpToNext=null`。`LifeDataReader.readDailyQuests` はDB読取可かつ当日セット未生成時に空スロットのセットを返し、DB不良時のみ `Optional.empty()`。`RpgSummary.skillPoints` は残りSP。`CombatSummary.lifetimeSp` は `CombatXpCurve.lifetimeSp(migratedLifetimeXp)`、`combatSp` は `CombatXpCurve.combatSp(combatXp)`（設計§2.3の明記どおり。「現行3プール総量」ではない点は要パトロール確認）。

## 5. テスト一覧（新規・合成フィクスチャのみ。実データ不使用）

一時ディレクトリに合成SQLite/YAMLを作成し、読取専用（SHA-256不変）まで検証。各ファイル `dev.fugu.chatai.data` 配下。

| ファイル | 件数 | 主な検証 |
|---|---|---|
| `TypedValueTest.java` | 6 | カタログ名受理（日本語/`_`入り/日付）、trim、自由文・句読点・改行・UUID・32桁hex・URL・裸数値の拒否 |
| `FieldAllowListTest.java` | 7 | 種別不一致・未知キー・record直造自由文の拒否、キー体系、`keysFor` 全カテゴリ、LOCAL/EXTERNAL射影（承認∩必要）、null scope fail-closed |
| `PlayerDataSnapshotTest.java` | 8 | 型付き描画・（未確認）/（取得できませんでした）・最大レベル・ハンターSP/20秒注記、自由文名の混入なし＋UUIDなし、外部は承認カテゴリのみ、8000文字切詰め、Life状態ラベル（案内のみ/隔離警告）、空スナップショットは0を描かない |
| `LifeDataReaderTest.java` | 8 | XPカーブ残量/Lv100=null、3枠状態＋受領台帳整合、未生成≠当日扱い、隔離＋枠不足→全UNCONFIRMED、tuple不一致→UNCONFIRMED、履歴7日・COMPLETED/CLAIMEDのみ、欠損DB/不正日付、元ファイル不変 |
| `CombatDataReaderTest.java` | 4 | players.yml実形（職名・職別XP・XP・SP3種・スキル数）、ハンター、欠損/他人/未知IDは推測しない、カーブ式の境界値 |
| `RpgDataReaderTest.java` | 4 | 生涯XP・残SP（獲得−消費）・解放数（未知/重複ID除去）、欠損ファイル、他人行は0、SP式境界 |
| `JobsDataReaderTest.java` | 2 | ハンター別名一致（3表記）、サーバなし環境では `null`/empty（0断定なし）。反射経路自体は実Jobs不在のため未検証（残課題） |
| `CoreCurrencyAdapterTest.java` | 6 | OK残高（minor）、通貨不一致/エラー/空の拒否、一時的失敗は非粘着、LinkageErrorは恒久無効化＋再解決なし、既定（サーバなし）は未取得 |
| `PlayerDataCollectorTest.java` | 5 | Live＋ファイル節の統合（合成DB/YAML）、必要外カテゴリは読まない、欠損ストアは未取得、nullプレイヤーは空、captureの縮退（nullプレイヤー/サーバなし）＋UUIDが描画に出ないこと |

合計50テスト。**未実行**（Gradle禁止指示のため。指揮官/L1の代表実行待ち）。

## 6. 残課題・要確認

1. **最近履歴のスナップショット同梱**: `LifeDataReader.readRecentHistory` は実装済みだが、L0の `PlayerDataSnapshot`/`PersistentPlayerData` に履歴を保持する節がないため、コレクタは履歴をスナップショットへ同梱していない（同梱するならrecordへの節追加＝公開シグネチャ変更）。追加設計§2.1の「過去履歴（直近7日）」をモデルへ出すには、指揮官とL1/L2の調整（例: 節追加または別経路）が必要。本日セットは厳格に当日分のみで混入なし。
2. **Combat SPの意味論**: `combatSp`/`lifetimeSp` は設計§2.3の明記どおり旧式（`combatSp`上限40／`lifetimeSp(migratedLifetimeXp)`）。製品の現行表示は3プール総量（`combatPoolTotalSp` 等）であり、マイグレーション後の `lifetimeSp` は凍結値になりうる。パトロールで要確認（設計文言変更が要る場合は指揮官判断）。
3. **Jobs反射の実機確認**: `getExperience`/`getMaxExperience` の実在・意味（最大レベル時の返値）は設計メモのjavap確認に依拠。未導入・失敗時は安全側に倒れる実装だが、実Jobsでの確認は予約枠検証時（別承認）。
4. **YAML読取の同時実行性**: Bukkit `YamlConfiguration.loadConfiguration(File)` は書込中ファイルを読むと部分結果になりうる（例外時は未取得に倒れる）。Combat側は元々20秒周期の原子置換保存のため実害は小さい。
5. **通貨IDの固定**: configに通貨キーがないため既定 `fugu_coin` をアダプタ定数とした（L0レポートのとおりconfig追加はL1範囲）。通貨IDを変える運用になった場合はアダプタ生成箇所の調整が必要。
6. **テスト未実行**: 上記50テストは静的レビューのみ。`PlayerDataSnapshot` の描画文言（見出し・ラベル）とL2のプロンプト仕様の最終突合は統合テスト時に確認のこと。

## 7. 統合テスト失敗4件の修正（2026-12-19 追記）

統合実行（モジュール309件中34失敗）で L3a 所有は4件。指揮官再実行待ち（Gradle未実行）。真因と修正は以下の2系統で、正本契約（追加設計§2の型付き射影・自由文拒否・8000文字上限）は弱めていない。

### 7.1 自由文拒否がすり抜けていた（3件）: `TypedValue` / `FieldAllowListTest` / `PlayerDataSnapshotTest`

- 症状: `名前です。よろしくお願いします`、`悪意ある文章です。`、`悪意ある。文章です`（いずれも `。` を含む）がカタログ名として受理され、射影・描画に混入した。
- 真因: `TypedValue.catalogText` の拒否集合はASCII句読点のみで、日本語の文節区切り `。`・`、` が含まれていなかった。句読点を含む文（自由文の典型形）を弾く契約に対して実装側の文字集合が不足していた（テスト側が正しく、正本どおり）。
- 修正: `TypedValue.REJECTED_CHARS` に全角CJK文節区切り `。、，．：；…` を追加（`TypedValue.java`）。あわせてJavadocを正本表現へ更新。
  - 全角 `！`/`？` は**追加しなかった**: Minecraft進捗タイトル等の実カタログ名は末尾の `！` を持ちうる（例: `ダイヤモンド！`。L3b `AdvancementReaderTest` が正規カタログ名として使用）ため、文末感嘆符では自由文と断定しない。`。`/`、` は短いカタログ名には現れず文章専用の区切りとして拒否する。ASCII `!`/`?` は従来どおり拒否（記号混入の側）。
- 検証: `TypedValue` 単独をjavacでコンパイルし19ケースのハーネスで受理/拒否を確認（失敗3入力＋正規名・`ダイヤモンド！`受理・UUID/裸数値拒否を含む全件一致）。他レーンの既存テスト文字列に新規拒否文字を含む正規名は無いことをgrepで確認（`AdvancementReaderTest` は `！` のみで非対象）。

### 7.2 切詰めテストのフィクスチャ不足（1件）: `PlayerDataSnapshotTest.formatForModelTruncatesToSnapshotLimit`

- 症状: 「later materials must be truncated」の表明で `マテリアル599` が残っていた。
- 真因: 実装の切詰めは正常だが、フィクスチャ600件の描画総量は7,696字で8000字上限に届かず**切詰めが発生していなかった**（実装順シミュレーションで確認）。テスト期待の誤りであり、実装は正本（上限8000字・優先度省略）どおり。
- 修正: フィクスチャを900件（描画総量11,596字）へ増量し、表明を実装の並び（数量降順→カタログ名昇順）で最後尾になる理由へ合わせた: 先頭 `マテリアル0 ×1` が残ること＋最後尾 `マテリアル899` が省略されること＋総量≤8000字。緩める修正ではなく、実際に切詰めが発動する条件で上限契約を検証する形にした。
- 検証: 描画順・行形式・`truncateToFit` を再現したシミュレーションで、600件時は無切詰め（従来症状の再現）・900件時は8000字へ切詰められ899が消え0が残ることを確認。

### 7.3 変更ファイル

- `fugu-chat-ai/src/main/java/dev/fugu/chatai/data/TypedValue.java`（拒否文字集合＋Javadoc）
- `fugu-chat-ai/src/test/java/dev/fugu/chatai/data/PlayerDataSnapshotTest.java`（切詰めフィクスチャ900件＋表明）
- 本追記のみ。PASS中のLife/Combat/Rpg/Jobs/Collector/CoreCurrencyAdapterテストおよび実装には変更なし。

## 8. 独立パトロールC指摘の修正（2026-12-19 追記）

対象: `docs/audits/2026-12-19-B-270-patrol-C.md` の [P1 C-1]、[P2 C-2/C-3/C-4/C-7]、[P3 C-11]（および C-6 は判断記録のみ）。Gradle未実行。検証は javac 直接コンパイル（data配下のL3a所有main13ファイル＋対応テスト9ファイル）＋JUnit Platform直接実行で **63テスト全PASS**（指揮官のGradle再実行が最終確認）。

### 8.1 [P1 C-1] Life過去履歴（直近7日）をモデル送信経路へ同梱（LOCALのみ）

- `LifeDataReader.readRecentHistoryEntries(playerId, todayDayKey)` を追加: SELECTに `day_key` を含め、`LifeHistoryEntry(dayKey, jobCatalogName, templateCatalogName, status)`（追加§2.1の「日付・職名・テンプレート名・状態だけ」）を返す。範囲は従来どおり直近7日（`[today-7, today)`）・COMPLETED/CLAIMED・`day_key DESC, slot ASC`・最大21件。読取不能時は `Optional.empty()`、読取可で履歴なしは空リスト（collectorが「未取得」と「空」を区別できる）。従来の `readRecentHistory`（スロット形）は共通クエリへ寄せて互換維持。
- `PlayerDataSnapshot` へ第16節 `lifeHistory` を追加（末尾位置）。**旧15引数コンストラクタを互換用に残し**（新節はunavailable）、L2の `ChatPromptBuilderTest` 等の既存呼出・`empty(dayKey, nowMs)` は維持。`PersistentPlayerData` も旧9引数コンストラクタ互換のまま履歴節を追加。
- 射影: `FieldAllowList` に `lifehistory.{i}.{day_key,job_name,template_name,status}`（全てCATALOG_TEXT）を追加。`filter()` は **EXTERNALでは承認カテゴリに関わらず `lifehistory.*` を必ず落とす**（会話履歴と同扱い）。`formatForModel` は `LOCAL_VERIFIED` かつ `LIFE_QUESTS` が必要時のみ「過去の依頼履歴（直近7日）」ブロックを描画する。collector は scope を知らないため履歴を取得して同梱するが、描画ゲートで外部へは出ない安全側設計（Javadocに明記）。
- テスト: LOCAL描画（日付・職名・テンプレ名・状態ラベル）、EXTERNALで全承認でも履歴一切なし、型付きキー以外（`lifehistory.0.progress`）拒否、Collector同梱（合成DBの昨日CLAIMED/6日前COMPLETED）。

### 8.2 [P2 C-2] CoreCurrencyAdapter の遅延リンク

- コンストラクタは通貨ID**文字列のみ**を保持する。`CurrencyId` の生成・サービス解決・`getBalance` は全て `balanceMinor` 内の `try/catch (LinkageError)` ゲートへ移動。旧APIは恒久無効化、一時的不在はその回だけ空（従来どおり）。これにより `new CoreCurrencyAdapter()` / `new PlayerDataCollector(Path)` の構築がCore不在でも失敗せず、通貨以外の節が生き残る。
- テスト: フィールド型にCore型が無いことの構造固定、構築時にresolverが呼ばれないこと、既定アダプタのCollectorでもLife節がavailableで残高だけunavailableであること（`collectorSurvivesUnavailableCoreAndKeepsFileSections`）。
- 備考: プラグイン側の `catch (Throwable)` によるCollector全体の無効化はL1所有（`FuguChatAiPlugin`）の配線。本修正で「Collector構築時にCoreへリンクする」原因は消えるため、L1側のフォールバックは不要化できるはずだが、配線変更はL1判断に委ねる（所有外）。

### 8.3 [P2 C-3] LifeDataReader の読取専用URI統一（フォールバック削除）

- Fishing/Cookingと同形式 `jdbc:sqlite:<abs>.toUri()?mode=ro` ＋ `busy_timeout`/`query_only` へ統一。自前エンコード（`file:` へ `%3A` 化）と plain open フォールバック（read-write接続＋`query_only`のみで、WALリカバリ/チェックポイントによりmainファイルが変わりうる経路）を**削除**。失敗時は空結果（未取得）。
- テスト: WAL合成DB（writer接続を開いた本番_like条件）で読取成功＋mainファイルSHA-256不変＋sidecar集合不変を固定。なお実測（javac単体確認）では、writerを閉じた後のcleanなWAL DBへの `mode=ro` 接続はmainファイル不変のまま空の `-shm`/`-wal` を生成する（SQLiteの仕様）。本番はwriter稼働中のためsidecarは既存で、生成されないことを上記テストが証明する。clean-close時のsidecar生成はmainファイルを変更しない範囲のSQLite既定動作であり、`mode=ro` の範囲では不可避（`immutable=1` は稼働中WALの未チェックポイント分を見落とすため不採用）。

### 8.4 [P2 C-4] JobsDataReader の `-1` センチネル潰し防止

- いずれかのプログレッションで `level<0 || experience<0` なら読み取り全体をunavailable（`readAll` は `null`、`readHunter` はempty）へ倒す。`Math.max(0, ...)` による0化を削除。未導入（プラグインなし）は従来どおり unavailable。最大XPが読めない/最大レベルの場合は従来どおり残りnull（未確認）。
- 写像部を `mapProgressions`（package-private）へ切り出し、反射フェイクでの単体テストを追加: 正常系（残り算出/最大・読取不能maxはnull）、level/experienceそれぞれの-1で全体empty、2件目が-1でも全体empty、空リストは「参加なし」として区別。

### 8.5 [P2 C-7] ハント残滓ラベル

- 描画ラベルを「残滓受取数」→「**直近（当日+前日保持）の残滓受取記録数**」へ変更（保持範囲が当日+前日・最大200件剪定である実意味に一致）。テスト期待を追加。`HuntDataReader`（L3b所有）は不編集。なお同指摘の「受理日dayKeyと読取時点の現在日の差」はL3bリーダーの `read(playerId)` シグネチャに起因するため所有外として報告に留める。

### 8.6 [P3 C-11] TypedValueテスト追加

- 追加した全角句読点（`。、，．：；…`）それぞれの拒否と、全角 `！` を含む実カタログ名（`ダイヤモンド！`）の受理をテストへ固定。Javadocに「ゲートは第二層であり供給源が固定列挙であることが前提」を明記。

### 8.7 [P2 C-6] Combat算出SP — 判断（現状維持）

- 計算は変えていない。`jobSp=jobPoolTotalSp(現在職XP)`、`combatSp=CombatXpCurve.combatSp(combatXp)`（上限40）、`lifetimeSp=lifetimeSp(migratedLifetimeXp)` は設計§2.3「`jobPoolTotalSp` と同等式（+`CombatXpCurve.combatSp` / `lifetimeSp`）で算出」の文言どおりであり、製品の現行プレイヤー表示（3プール制の `combatPoolTotalSp` 等）とは別物である。描画ラベルは既に「（算出）」付きで原資の断定を避けてはいるが、厳密には「成分（旧算出式）」である旨の注記追加や3プール総量への切替えは設計§2.3の改訂を伴う解釈判断のため、実装者独断では変えず指揮官判断待ちとする（本項がその記録）。

### 8.8 本追記で対象外とした指摘（所有外・別担当）

- [P2 C-5] Advancement/Inventoryリーダーの失敗時0断定: リーダー本体はL3b所有のため不編集。`LivePlayerData.capture` は非null戻り値をそのまま保持する契約（L3a側）は維持され、修正はL3bリーダーが全体失敗時にnullを返す側で行う想定。
- [P3 C-8/C-9/C-10/C-13/C-14/C-15]: いずれも本所の指示範囲外。特に C-9（CollectorのLive本人・世代照合）は `PlayerDataCollector` 自体はL3a所有だが、現行のService経路でcapture前に照合済みであり、本追記の指示項目に含まれないため未着手（次回パトロール判断待ち）。C-15（通貨ID設定化）はL1のconfig範囲。
