# B-270 L3b（データ収集: Fishing/Cooking/Raid/Hunt/PlayerUx/Advancement/Inventory）実装報告

- 実施日: 2026-12-19（B-270 L3b 担当・サブエージェント）
- 作業場所: `wt-b270-chat-ai`（ブランチ `feat/b270-chat-ai`、基準 HEAD `a0b7e5bc` L0骨格）
- 正本: 計画書 `B-270-CHAT-AI-ASSISTANT.md`／設計メモ §2.3・§4.6／追加設計メモ §0〜§3・§8／Dot判定票 `2026-12-19-B-270-dot-audit-3.md`／L0報告（いずれも変更なし）
- **Gradle 未実行**（同一モジュール並行ビルド衝突回避の指示どおり）。検証は Gradle の代わりに JDK25 `javac`（一時フォルダ出力）＋JUnit Platform Launcher による手動実行を実施（§4）。git commit なし・実API/実データ/本番/秘密への接触なし。

## 1. 実装内容（所有7ファイル・L0公開シグネチャ不変）

| リーダ | 読取源（読取専用） | 戻り値（L0型） | 欠損/破損時の扱い |
|---|---|---|---|
| `FishingDataReader(Path)` | `plugins/FuguFishing/fishing.db`（SQLite `mode=ro`＋`query_only`）`fish_dex`/`tourney_history` | `FishingSummary(owned, 67, レア度別Map(日本語名), 最大サイズcm, 最大重量kg, 大会優勝回数)` | ファイル無し/表無し/破損/ドライバ不在/`null` → `Optional.empty()` |
| `CookingDataReader(Path)` | `plugins/FuguCooking/cooking.db`（同上）`cook_dex`/`cook_profile` | `CookingSummary(定番図鑑数, 40, xp, ランク, 三つ星回数, 来客数)` | 同上 |
| `RaidDataReader(Path)` | `plugins/FuguRaid/raid-stats.yml` | `RaidSummary(出走/生還/死亡/ボス討伐/総戦利品/最高戦利品, 最速クリアms(Long,無記録時null))` | 欠損/parse失敗/version≠1/節不正 → empty。正常ファイルで本人エントリ無し → 全0+null |
| `HuntDataReader(Path dir)` | `FuguRpg/hunt-residue.yml` | `HuntSummary(保持中の受取記録数, 件数だけの固定テンプレ詳細文)` | 欠損/parse失敗/節不正 → empty。本人エントリ無し → 全0 |
| `PlayerUxDataReader(Path)` | `FuguPlayerUx/last-deaths.yml` | `DeathLocation(ワールド表示名, x, y, z)`（内部専用・モデル送信対象外） | 記録無し/欠損/座標不正 → empty |
| `AdvancementReader()` | Bukkit `advancementIterator()`＋`getAdvancementProgress`（メインスレッド専用） | `AdvancementSummary(完了数, タイトル最大20件)` | `null`・例外 → 空サマリ(0,[])。レシピ進捗除外 |
| `InventoryReader()` | `Player#getInventory`(収納36+防具+オフハンド)+`getEnderChest`(27)（メインスレッド専用） | `List<MaterialCount>`（Material名+数量集計のみ） | `null`・例外 → 空リスト。メタ情報は一切読まない |

共通原則: 本人UUIDの行だけを読む／負値・非有限値は0にクランプ（未確認を0と断定しない判定は「ファイルを読めたか」で分離）／例外を外へ漏らさない（`catch Throwable` で安全側）／元ファイルは作らない・変更しない（DBは `mode=ro`、YAMLは読取のみ、SHA-256不変をテストで検証）。

### 個別の判断（要確認点を含む）

- **Fishing**: `dexOwned` は行数（カタログ外IDも所有数と最大記録には含める）。レア度内訳はカタログ内IDを日本語ラベル（コモン/アンコモン/レア/エピック/レジェンダリー）で集計し、カタログ外は固定ラベル「不明」に寄せる（DB内の生IDは出力しない）。大会は `winner_uuid` 一致の件数のみ（優勝者名は取得しない）。
- **Cooking**: `dexOwned` は定番40種IDのみ（AI生成料理IDは図鑑数に含めない）。旧DBに無い `three_star_cooks`/`feast_guests_served` 列は0。プロフィール行が無い場合は保存側の初期値（xp0・ランク1）を報告。自由文 `title` 列は取得しない。
- **Raid**: 最速クリアはTier別秒数の正の最小値×1000（全Tier0 = 記録なし → `null`）。`name` とクールダウン時刻は取得しない。
- **Hunt**: 保存側に生涯合計は存在しない（`granted` は東京02:00日次カウンタ、`awarded` は当日+前日へ剪定）。そこで `residueCollected` は「保存期間内に保持中の受取記録数」、`catalogDetail` は「本日の付与 N件・保留中の残滓 N件」の件数だけの固定文とした。ボスID・遭遇キー・保留中のbase64は出力しない。`hunt-state.yml` はアリーナ/投票状態のみで本人実績を持たないため読まない（RPG生涯XP等はL3a `RpgDataReader` 所有範囲）。
- **PlayerUx**: 最新の有効座標エントリのみ。非有限座標のエントリはスキップ（(0,0,0)と偽らない）。座標はモデル送信文字列に一切入れない前提で、スナップショット型自体にも死亡地点フィールドは無い。
- **Advancement**: 設計メモの `getAdvancementIterator()` は Paper 26.2 API に存在せず、正しくは `Bukkit.advancementIterator()`（javapで確認済み・実装は後者）。レシピ除外は `recipes/` キー＋表示なし(display==null)の両方。タイトルはプレーンテキスト化し最大100字/20件（完了総数は正確に数える）。
- **Inventory**: `getStorageContents`+`getArmorContents`+`getItemInOffHand`+エンダーチェストで二重計上なし。各スタックは `getType().name()` と `getAmount()` のみ読み、`ItemMeta` には触れない。集計はMaterial名の検証（大文字英数_のみ）を通ったものだけ、金額降順→名前昇順で決定的に並べる。

## 2. 実フォーマット根拠（参照した既存コード）

| 対象 | 根拠 |
|---|---|
| Fishing DB | `fugu-fishing/.../FishingDatabase.java:65-75`（fish_dex DDL）、`:101-113`（tourney_history DDL）、`:132-138`（dex_milestones）、`:463-489`（getPlayerDexのSELECT）、`:898-907`（優勝記録のINSERT） |
| 魚67種・レア度 | `fugu-fishing-core/.../FishCoreCatalog.java:24`（TOTAL_SPECIES=67）・`:33-110`（種別/レア度一覧）、`FishCoreRarity.java:4-10`、`fugu-fishing/.../FishRarity.java:11-15`（日本語ラベル） |
| Cooking DB | `fugu-cooking/.../db/CookingDatabase.java:493-514`（cook_dex/cook_profile DDL）、`:835-841`（v2で追加の3列）、`:1074-1077`（初期値 xp0/rank1）、`:1260-1262`（profile SELECT） |
| 料理40種 | `fugu-cooking/.../catalog/DishCatalog.java:14`（定番40種）、`:293`（allDishesは定番40） |
| Raid YAML | `fugu-raid/.../RaidStatsStore.java:35-49`（PlayerStats項目）、`:64-72`（Tier別最速秒数）、`:244-245`（version検証）、`:287-301`（読込時クランプ）、`:434-449`（保存キー） |
| Hunt残滓 | `fugu-rpg/.../hunt/HuntResidueStore.java:33-48`（構造コメント）、`:314-327`（日次リセット）、`:394-400`（grantedToday）、`:524-537`（awarded数）、`:574-579`（pending） |
| Hunt日次キー | `fugu-rpg/.../hunt/HuntResidueDayKey.java:36-43`（Asia/Tokyo・02:00境界） |
| Hunt状態 | `fugu-rpg/.../hunt/HuntStateStore.java`（`arena.*`/`vote-cooldown-until` のみ・本人実績なし） |
| 死亡地点 | `fugu-player-ux/.../DeathLocationStore.java:20`（Entry）、`:86-98`（history読込）、`:99-111`（旧形式）、`:153-164`（history保存形） |
| Advancement/Inventory API | Paper API 26.2 `javap` 確認: `Bukkit.advancementIterator()`、`Advancement#displayName()/getDisplay()`、`Player#getAdvancementProgress`、`PlayerInventory#getStorageContents()/getArmorContents()/getItemInOffHand()`、`Player#getEnderChest()` |
| DB読取専用接続 | `fugu-tv/.../db/TvDatabase.java:116-128`（`mode=ro`+`query_only` の既存流儀。immutableは使わない＝WALを取りこぼさないため）／書込側は両DBともWAL（`FishingDatabase.java:1200`、`CookingDatabase.java:784`） |

## 3. 公開シグネチャの変更

- **変更なし**。L0のコンストラクタ・公開メソッド・戻り型をそのまま使用。
- 追加は package-private のみ（テスト用の純ロジック切り出し）: `AdvancementReader.Candidate`/`summarize`/`isRecipeKey`/`MAX_TITLES`/`MAX_TITLE_CHARS`、`InventoryReader.StackAmount`/`aggregate`/`isCatalogMaterialName`。L3a所有ファイル（`PlayerDataSnapshot`/`FieldAllowList`/`TypedValue`/`DataFormats`/`PlayerDataCollector`/`LivePlayerData`/`PersistentPlayerData`）は未編集。
- 依存追加なし（`fugu-chat-ai` の build 設定不変）。魚カタログ/料理40種の対応表は他モジュールにコンパイル依存を持たないため各リーダ内に複製した（同期先をjavadocに明記）。

## 4. テスト一覧（JUnit5・合成フィクスチャのみ・30件）

検証方法: **Gradleは実行していない**。代わりに JDK25 `javac` で対象7実装＋7テストを一時フォルダへコンパイルし、JUnit Platform Launcher で実行 → **30 tests successful / 0 failed**（統合時の `:fugu-chat-ai:test` による再確認は指揮官側で実施のこと）。

- `FishingDataReaderTest`（3件）: 正常系（図鑑3種・レア度内訳・カタログ外IDの「不明」寄せ・最大記録・大会2勝・他プレイヤー非混入・ファイルSHA不変・sidecar無し）、空図鑑→0サマリ、欠損/破損/null→empty。
- `CookingDataReaderTest`（4件）: 正常系（定番2種・AI料理の除外・プロフィール値・SHA不変）、旧列なしプロフィール→0、プロフィール無し→初期値/負値クランプ、欠損/破損/null→empty。
- `RaidDataReaderTest`（4件）: 正常系（全項目・最速はTier最小の秒→ms換算・SHA不変）、本人無し→全0+最速null、負値クランプ、欠損/version2/破損/null→empty。
- `HuntDataReaderTest`（4件）: 当日基準の受取3件・付与3件・保留2件かつ生値（ボスID/遭遇キー/base64）が詳細文に無いこと、期限切れ日→付与0・旧形式 awarded_encounters の継承、本人無し→0、欠損/破損/null→empty。
- `PlayerUxDataReaderTest`（4件）: history最新エントリ・旧単体形式（整数座標含む）・非有限座標のスキップ・欠損/本人無し/破損/null→empty。
- `AdvancementReaderTest`（6件）: 純ロジック `summarize`（完了のみ・レシピ除外・タイトル収集上限20・100字切詰・null耐性）、`isRecipeKey` 判定、`read(null)`→空。
- `InventoryReaderTest`（5件）: 純ロジック `aggregate`（合算・金額降順/名前昇順・AIR/空/自由文名/非正量の除外・結果不変）、Material名検証、`readAggregates(null)`→空。

## 5. テスト限界・残課題

1. **Gradle統合テスト未実施**（指示どおり）。全モジュール同時コンパイルでの確認は指揮官の統合フェーズで実施のこと。手動検証時のコンパイル対象は本L3bの7実装+7テスト（依存するL0レコード型を含む）で、他レーン（L1/L2/L3a）の編集中ファイルは対象外。
2. **Advancement/InventoryのBukkit実経路は未検証**: `read(Player)`/`readAggregates(Player)` のサーバー必須部分（`Bukkit.advancementIterator()`、`ItemStack`生成）はMockBukkit無しの単体環境では実行できないため、純ロジック部分のみをフェイクで検証した（null入力の安全側含む）。実機での動作はライブ検証フェーズでの確認事項。
3. **SQLite WAL実DBの読取**: フィクスチャはrollback journal形式で作成。本番DBはWAL形式（書込元が常駐していれば `-shm` 経由で `mode=ro` 読取可）。書込元停止直後などWAL残存状態での読取可否は未検証。`immutable=1` はWALを見落とすため不採用とした（`TvDatabase` の流儀とはこの点で異なる）。
4. **YAML全体読込**: Raid/Hunt/PlayerUx はファイルを丸ごと読む（設計上「必要項目だけ読む」前提で許容範囲と判断）。ファイル肥大時の性能は未評価。
5. **カタログ複製の同期**: 魚67種のレア度対応と料理40種IDは現行カタログからの複製。将来カタログが増えた場合、複製側の更新が漏れると「不明」寄せ/図鑑数ずれとして表面化する（送信文字列へ生IDは出ない安全側の挙動）。
6. **Hunt集計の意味**: 保存側に生涯合計が無いため、`residueCollected` は保持期間（当日+前日を剪定した受取記録）の件数であり生涯受取数ではないことをjavadoc・本報告に明記した。回答文面側（L3a整形）で「直近の記録」として扱うこと。
7. **テストファイルのgitignore**: `.gitignore:49` の `data/` により新規テスト7件は `git status` に出ない（実装7件はL0で追跡済み）。統合時に指揮官の `git add -f` が必要（指示どおり）。

## 6. 追記（2026-12-19 独立パトロール P2 C-5 修正）

### 真因

`AdvancementReader.read` / `InventoryReader.readAggregates` は、nullプレイヤー時と全体失敗（`Throwable` 捕捉）時に空の成功値（`(0, [])` / 空リスト）を返していた。そのため失敗が「達成数0」「所持品なし」の **available 断定** としてスナップショットに載り、追加設計 §2.1「取得失敗は『（取得できませんでした）』と明示。未確認を0と書かない」に反していた。

### 呼出側契約の裏取り（L3a所有・読取りのみ・変更なし）

- `LivePlayerData.java:13-14`: 「null節 = そのtick読取の失敗・未取得。コレクタが unavailable 節へ写像し、決して0にしない」と明記。
- 同 `:36-44`（コンストラクタはnull節をそのまま保持）、`:79-90`（`capture` はリーダ戻りを節にそのまま格納するため、null戻りはnull節になる）。
- `PlayerDataCollector.java:171-174,179-187`: 節は初期 `unavailable()` で、非nullのときだけ `available()` になる。
- 呼出側は `LivePlayerData.capture` のみ（`AdvancementReader`/`InventoryReader` の使用箇所を全走査で確認）。**L3a側に契約調整は不要**（nullをavailable化する経路は無い）。

### 修正（L3b所有2ファイルのみ）

- `AdvancementReader.read(Player)`: nullプレイヤー → `null`、全体失敗（`catch Throwable`）→ `null`。個別進捗のスキップ継続は維持。Javadocに null契約を明記。
- `InventoryReader.readAggregates(Player)`: 同様に nullプレイヤー/全体失敗 → `null`。空リストは「読取成功したが数えられるスタック無し」のときのみ。Javadocに null契約を明記。
- 公開シグネチャ（戻り型）はL0のまま不変。意味論のみ「空成功値→null（=未取得）」へ変更。

### テスト更新・追加（Gradle未実行。javac＋JUnit Launcher手動実行で14件全PASS）

- `AdvancementReaderTest.readOfNullPlayerIsEmptySummary` → `readOfNullPlayerReturnsNull`（`assertNull` へ更新）。
- `InventoryReaderTest.readAggregatesOfNullPlayerIsEmpty` → `readAggregatesOfNullPlayerReturnsNull`（`assertNull` へ更新）。
- 全体失敗注入テストを追加（`java.lang.reflect.Proxy` のフェイクPlayer、実Bukkitサーバー不要）:
  - `AdvancementReaderTest.readWithFailingPlayerReturnsNull`: 全呼び出しが例外を投げるPlayerで whole-read 失敗 → null。
  - `InventoryReaderTest.readAggregatesReturnsNullWhenInventoryAccessFails`: `getInventory()` が例外 → null。
  - `InventoryReaderTest.readAggregatesReturnsNullWhenEnderAccessFailsMidRead`: インベントリは正常（空）に読めた後でエンダーチェスト取得が例外 → 部分集計ではなくnull。
- 計測: Advancement 7件・Inventory 7件の計14件すべて成功（うち新規3件・更新2件）。
