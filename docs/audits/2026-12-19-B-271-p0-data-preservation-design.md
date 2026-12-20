# B-271 設計メモ: じならし P0 原本保全（Wave 1・呼出元拡張候補）

- 作成: 2026-12-19 指揮官（DeepSeek V4.1 Flash 1214）
- 状態: 追補2・13:53再監査改訂版＋実装・検証追記（受付65da006d・f9492460・e1916442・8ecaa77c・bf019c00・25e9f50a・9c895062・318939f2・d62765a7・ba5b2cabc対応含む） / 着工・統合保留（コード実装・単体テスト・独立パトロール実施済み、実機・ライブ未確認）
- 今回の固定worktree HEAD: `eafb3052`（作業ブランチ `feat/b271-p0-data-preservation`）。じならし監査基準mainとは別。
- 関連監査: `docs/audits/2026-12-19-jinarashi-recheck/`（じならし P0 8件 再検証、基準 `c3898bb5`）
- 先行時点の判断（履歴）: 「P0からたのむ」＋レーン重複確認で「重複しないモジュールのみ先行」を選択

---

## 1. 目的とスコープ

提出 HEAD は `eafb305271e16c8ff0ea0a12810980d02bb1fbde`。前回受付時に製品コード5本・テスト1本の作業中差分が記録された。今回の文書監査では現時点の差分の完全性を保証しない。これは着工許可や差分の合格を意味しない。現存変更を保全して、改訂仕様・対象差分・競合を別途照合する。

じならし監査の条件付き P0 8件のうち、**ファイル単位の非重複を着手時に再照合する**以下の5件を Wave 1 として修正する。残り 3件（LP10: fugu-potions、CB05: fugu-combat、CB101: fugu-rpg）は、別バッチ（Wave 2）で扱う。具体的な重複は各レーンの最新の宣言パス・差分を照合して根拠を残す。条件付きの静的所見であり、実害や実環境での再現を意味しない。

| P0 | モジュール | 現行の失敗経路（要約） | 本バッチの修正対象ファイル |
|---|---|---|---|
| LB01 | `fugu-bags` | `bags.yml` の読込不完全（`bags` 節欠落・行/枠の全件不採用など）を検知せず、通常停止 `saveSync()` や次回保存がメモリ分だけで原本を原子的置換する | `BagStore.java`（必要なら `BagSnapshot.java`）、新規テスト |
| LCO01 | `fugu-cooking` | 起動時に `cooking.db` 初期化後、無条件に `compactDurabilityJournalSafe()`。ジャーナル読取失敗・破損行スキップを「完全読込」と区別せず、メモリ分だけでジャーナルを置換し得る | `DurabilityJournal.java`、新規テスト |
| CB210 | `fugu-raid` | `raid-stats.yml` で `players` 節が無い（他階層に記録が残る）場合も `EMPTY_NORMAL` として `readOnlyDegraded=false` のまま起動し、通常停止・入場記録の保存で空/新規行のみに全置換し得る | `RaidStatsStore.java`、`RaidStatsStoreTest.java` |
| UX04 | `fugu-player-ux` | `death-escrow.yml` の行全件不採用・`escrows` 節欠落/型不一致・品単位の復号失敗を読み飛ばし、`saveSync()`/`saveAsync()` が採用分（および空欄化した品）だけで原本を置換し得る | `DeathEscrowStore.java`、新規テスト |
| PET04 | `fugu-player-ux` | `pets.yml` の `pets` 節型不一致・個別行全件不採用を空として扱い、起動時新規登録 `saveAsync()` や停止時 `saveSync()` が採用分だけで原本を置換し得る | `PetRegistryStore.java`、新規テスト |

### 非ゴール
- LP10 / CB05 / CB101 の修正（Wave 2・別バッチ。本バッチではコード変更しない）。
- 破損ファイルの自動修復・自動移行・UI 追加・新コマンド・config キー追加。
- 既存の正常データ形式の変更、保存先パス・ファイル名の変更。
- 本番サーバー・本番プレイヤーデータ・`distribution/client-installer/pins.json` への接触。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の編集（作業ブランチ・統合候補とも対象外。必要なら別案件・別承認）。
- `distribution/`（配信・検証スクリプト）の変更（レーン重複回避）。

---

## 2. 共通設計原則（fail-closed 原本保全）

1. **初期状態・完全性**: 読込完了前は書込不可。初回未作成は、正本の履歴がないことを確認できる場合のみ。既設か不明・起動後の消失・I/O不明は不完全として扱う。現在および明示対応する旧シリアライザの正規空と、ゼロバイト・コメントだけ・暗黙空は区別。UTF-8、単一マッピング、重複キー（正規化後含む）、必須値・型・範囲・有限数・内側の復号を確認し、パーサの黙示置換や既定値丸めで元の値を消さない。採用結果は検証後に公開する。
2. **同一世代ガード**: 読込と最終置換は単一書込者または同じ排他で直列化。同期・非同期・起動・周期・停止を、スナップショット取得前、キュー投入前、最終置換直前に同じ世代・負の状態で判定。古いキューや停止時に即時保存へ切り替えた処理も拒否し、置換失敗後に非原子的上書きへフォールバックしない。
3. **呼出境界**: 不完全な台帳に依存する新規登録・請求・アイテム移動/付与・確定・利用者への成功通知を、その最初の副作用より前に拒否する。読めた行も診断・読み取りに限り、完全と見せない。既存APIで拒否を安全に伝播できることを全経路で立証できないレーンは着工・統合を保留（対象外ファイルを無断変更しない）。操作権限や通常世界など無関係な機能には波及させない。
4. **保全・診断**: 原本移動/削除なし。同じ元ファイル世代の検証済みコピーを `元ファイル名.corrupt-<epochMillis>[-連番]` へ非上書きで作る。リンク・別世代・コピー後の不一致なら有効と見なさない。アクセス制限、既存証跡の非上書き、成否・件数・理由の記録を必須とし、ログに利用者情報や生データを出さない。コピー不能でも抑止は解除しない。
5. **復帰（別途承認）**: 運営責任者が関係する原本の世代を固定して保全し、アクセス制限した別コピーの完全性・件数・ID・対応関係を照合。独立確認と明示承認を経た正本の管理復旧後、再起動時の完全読込と読戻しを検証する。不明なら保留。ファイルを単に退避・削除して空で再起動する手順は不可。同一インスタンスの自動解除なし。実データの閲覧や復旧はこの監査の対象外。
6. **例外は限定**: Journal は §3.2 の末尾追加だけが候補（保全コピーは別）。Raid の既存 `PARTIAL_REJECTED`（保全成功後の保存）は CB210 の変更対象ではなく、防御完了とみなさない。正規の空以外の既存空白は CB210 の新しい非正規空の判定に含める。

---

## 3. レーン別設計

### 3.1 Lane A — fugu-bags / LB01

**現行コード（基準 `eafb3052`）**
- `BagStore.java:30,156-163`: 起動時に `bags` 空で開始し、`bags` 節が取れなければ理由を残さず return。
- `BagStore.java:165-197`: 個別バッグの UUID・節・等級・枠番号・品物復号の例外を `continue` / `catch` で読み飛ばし、読込状態フラグなし。
- `BagStore.java:96-108,148-154`: `saveAsync` / `saveSync` がメモリ上の `bags` だけから `captureSnapshot` → `BagSnapshot.writeAtomically` で同一ファイルを置換。
- `FuguBagsPlugin.java:47-58`: `onDisable` が `store.saveSync()` を無条件呼出。
- `BagSnapshot.java:137-145`: 連番が進めば空でも `REPLACE_EXISTING` で置換。

**修正設計**
- `BagStore` に `loadBlocked`（volatile boolean）と `loadIssue` を追加。コンストラクタの `load()` を以下の厳格読込へ置換:
  1. 未存在は §2 の確実な初回のみ正常。
  2. `Files.readString(path, UTF_8)` で生バイト読込。I/O 例外 → 不完全（読取失敗）。
  3. 既存ファイルが空/空白のみ → 現在のシリアライザは空でも `{}` を書くため、空ファイルは不完全（切り詰め等の可能性）として扱う。
  4. `YamlConfiguration.loadFromString(raw)` の例外 → 不完全（構文/形式）。
  5. ルート検証: ルートキーが空（明示された正規の `{}` 文書のみ）→ 正常な空。`bags` が存在しないのに他のキーがある → 不完全（未知ルート）。`bags` が存在するがセクションでない → 不完全。`bags` 以外の未知ルートキー → 不完全（保存で失われるため）。
  6. `bags` セクションが空 → 正常な空。
  7. 各バッグ行: UUID 形式・セクション存在・既知キーのみ（`rarity` / `generation` / `revision` / `lock` / `lock-reason` / `slots`）を検証。`rarity` は必須かつ `BagRarity.parse` 成功（不明等級を COMMON に丸めない）。`generation`/`revision` は型検証（整数/長整数）。`lock` は既知値のみ。`slots` は存在すればセクションで、キーは整数、`0 <= index < bag.slotCount()`、値はセクションで既知キーのみ（`count` / `item-bytes`）、`count > 0`、`item-bytes` は非空かつ `decode` 成功（null でない）。未知キー・不正値はそのバッグを不採用扱い。
   8. 1件でも不採用（バッグまたは枠）があれば `rejected` に計上。読めた正常バッグは読み取り用にメモリへ入れてよいが、`rejected > 0` の場合は `loadBlocked=true`・保全コピー作成・SEVEREログ（固定理由・件数・保全成否のみ）。全件不採用・構造不一致も同様。絶対パスは通常ログに出さない。
- `saveAsync()` / `saveSync()` / `writeSnapshot()` の先頭で `loadBlocked` を確認し、true なら保存せず WARNING ログを出して return（`saveAsync` は非同期タスクを投入しない）。
- テスト用に `public boolean isWriteBlocked()`（および必要なら `loadIssue()`）を追加してよい。
- 劣化時は `create`/`remove`/`deleteInstance` と既に開いたバッグ経由の変異を副作用前に拒否。呼出元の拒否解釈・外部アイテム移動を静的に確認できなければ Lane A 保留（§2）。
- `FuguBagsPlugin` は基本Store修正外だが§8.6の呼出元候補。停止時のガードは副作用前の保証の代わりにならず、個別パスと差分の別承認がなければ編集しない。

**テスト（新規 `BagStorePreservationTest.java`）**
- 新規ファイル（未存在）: 作成→`saveSync`/`saveAsync` が保存される（正常）。
- 正常な空 `{}` / `bags: {}` → 正常で保存可能。
- 構文破損 YAML → `isWriteBlocked()` true、`saveSync`/`saveAsync` 後も原本バイト一致、`.corrupt-*` コピーが原本と一致。
- `bags` 節欠落＋未知キー（例 `version: 1` / `archive: ...`）→ 同一。
- `bags` がリスト等の非セクション → 同一。
- 全バッグ行不正（非UUID・非セクション）→ 同一。
- 一部正常＋一部不正バッグ → 正常バッグは読めるが書込抑止・原本不変・コピー一致。
- 不明等級・範囲外スロット・復号不能 item-bytes・未知キー → 書込抑止・原本不変。
- 正常な既存バッグ（複数等級・枠・ESCROW）の再読込→更新保存が従来どおり動く。

### 3.2 Lane B — fugu-cooking / LCO01

**現行コード（基準 `eafb3052`）**
- `CookingDatabase.java:720-723,760-772,898-931`: 起動時に `DurabilityJournal` を生成し、DB 初期化後に無条件で `compactDurabilityJournalSafe()`。`durabilityJournal.compact(...)` は `syncFromFileLocked()` 後にメモリ状態だけで一時ファイルを書き、原子的置換する。
- `DurabilityJournal.java:600-662`: `syncFromFileLocked()` は stat/read の IOException を警告のみで return。破損行・未知種別は catch で WARNING スキップし、末尾オフセットを進める。完全性フラグなし。
- `DurabilityJournal.java:415-553`: `compact()` は読込完全性を条件にせず置換を実行。
- `DurabilityJournal.java:563-585,150-204`: 追記 API は `syncFromFileLocked()` 後に追記。

**修正設計**
- 読取失敗・短い読取り・検証済みファイルの消失/入替/縮小・中断した末尾を検知したら、読み取り結果・オフセットを途中で確定せず、その世代を凍結する。単なる増分同期成功・no-op では解除しない。
- 構文破損・未知レコード・意味上不整合を区別。既知の行を読む場合でも副作用を許す根拠にしない。不完全と判断した世代の圧縮は恒久抑止。圧縮は同じ世代の完全性を置換直前に再確認し、不明時は一時ファイル作成・置換を行わず失敗を返す。
- **例外の追記**: 検証済みの安定した同じファイルを終端まで読み、改行で閉じた記録境界と元バイト列の完全な接頭辞保持を保証できる場合に限る。未解決・未知・不採用レコードに依存せず、既に確定した効果を既存形式で後から収束記録する独立した完全行だけを追記できる。解決印は対象が採用済みの永続レコードで、未知データを誤って確定しない証拠があるときだけ。新規操作・補償・許可の根拠に用いない。切れた末尾、読取失敗、外部書込との排他/同一性が不明なら追記も拒否。追加後の同期・途中書込失敗は成功扱いしない。
- `CookingDatabase` の起動時/周期圧縮、追記失敗時の払い戻し・配送等への戻り値伝播を読み取りで確認。実際の副作用を Store 内で安全に拒否できない場合、Lane B 保留。現行テストの期待と衝突する場合は限定条件に合わせ修正する。

**テスト（新規 `DurabilityJournalPreservationTest.java`）**
- 正常な追記・再読込・圧縮（破損なし）は従来どおり `compact` が true でファイル置換される。
- 破損行（未知 TYPE / 壊れたフィールド）を含むジャーナル: 読める正常行は読み取れるが `isLoadIncomplete()` true、`compact(...)` は false、ジャーナルファイルのバイト列が完全一致のまま。
- 合成DB＋合成ジャーナルの再オープンで起動時圧縮が原本を置換しないこと、関連処理が未確定のまま失敗を伝えることを確認（LCO01 のローカル合成確認）。
- 破損行のみのジャーナルで `compact` false・原本不変。
- 完結した破損行を含む場合も、同一性・完全接頭辞・独立性を証明した既存効果の後収束記録だけ追記可能。部分末尾・縮小・入替・同期失敗後の再試行・未知対象の解決印・新規ACCEPTED/PROCESSING・新規補償は拒否。
- 読取失敗相当（ジャーナルパスがディレクトリ等）で `isLoadIncomplete()` true・`compact` false・追記 false・ファイル不変を合成故障注入により必須確認。
- `DurabilityJournal` の既存JVM内同期は維持する。別インスタンス・別プロセスの排他は§7.2/§8.1で別に証明し、証明できなければ書込不可。

### 3.3 Lane C — fugu-raid / CB210

**現行コード（基準 `eafb3052`）**
- `RaidStatsStore.java:221-267`: `load()` は `statsByPlayer` をクリアし、存在しない/空白なら `EMPTY_NORMAL`。文法・版検査後、`players` キー自体が無い場合は `readOnlyDegraded=false`、`EMPTY_NORMAL` で return する（251-255）。
- `RaidStatsStore.java:256-262`: `players` が存在してセクションでない場合は `unreadableDegraded`。
- `RaidStatsStore.java:392-405`: `unreadableDegraded` は `readOnlyDegraded=true`・`UNREADABLE_DEGRADED`・原本不変・保存拒否。
- `RaidStatsStore.java:417-458`: `save()` は `readOnlyDegraded` なら SEVERE を出して false。
- B-230 で `PARTIAL_REJECTED`（コピー保全後は保存可）等の防御が追加済みだが、`players` 節欠落分岐（251-255）だけ旧挙動が残っている。

**修正設計**
- `load()` の `!yaml.contains("players")` 分岐を `EMPTY_NORMAL` ではなく、既存の `unreadableDegraded(new IllegalStateException("raid-stats.yml is missing the required players section"), "missing players section")` 相当へ変更する。
  - これにより `readOnlyDegraded=true`、`lastLoadReport=UNREADABLE_DEGRADED（コピー結果を区別）`、同世代の保全コピーを試み、原本は変更せず、`save()`（通常停止・入場記録を含む）は false を返して置換を拒否する。既存 `save()` ガードをそのまま利用。
  - §2 の確実な初回は `EMPTY_NORMAL`。既存ゼロバイト・空白は正規の空と区別し、劣化扱い。以前のテストが空白を正常とする場合は期待を明示更新。
  - `version: 1` + `players: {}` → `EMPTY_NORMAL` 維持。
  - `players` が存在し非セクション → 既存 `unreadableDegraded` 維持。
  - 既存の `ALL_REJECTED_DEGRADED` / `PARTIAL_REJECTED` / `OK` 分岐は変更しない。部分拒否後の既存保存は現監査に残る別範囲であり、既存挙動が安全と判定したものではない。
- `FuguRaidPlugin` は基本Store修正外。既存の起動・停止・入場の呼出元が単にStoreの書込ガードだけで安全とみなさず、§8.1の公開前・副作用前ゲートを横断確認する。このファイルに変更が必要と分かった場合はパスと差分を別承認し、それまでは該当経路を有効化しない。

**テスト（`RaidStatsStoreTest.java` に追加）**
- `version: 1` のみ／`legacy: ...` 等 `players` 欠落の非空 YAML → `load()` 後 `isDegraded()==true`、`lastLoadReport().status()==UNREADABLE_DEGRADED`、保全コピー成功は別パス・同一バイト、失敗はコピー無しを明示、原本バイト一致。
- 上記状態で `recordExtraction` 等＋`save()` → false、原本バイト一致、`snapshot` は空。
- 再起動（新規 Store で同ファイルを load）でも degraded のまま・原本一致。
- 正常系（確実な初回・正規の空・正常行）と異常系（混在行は保全コピー後のみ既存範囲の互換保存可、全行不採用は保存不可）は別ケースで回帰確認。

### 3.4 Lane D — fugu-player-ux / UX04 + PET04

#### UX04: `DeathEscrowStore`

**現行コード**
- `DeathEscrowStore.java:380-417`: `load()` は `storeFile.exists()` なら `YamlConfiguration.loadConfiguration(storeFile)`（IO/構文例外を検知できない）。`escrows` 節なしは無条件 return。行ごとの `UUID.fromString` / `Status.valueOf` / `decodeItems` 例外を WARNING で skip し、読込完全性フラグなし。
- `DeathEscrowStore.java:431-461`: `decodeItems` は空文字を null 空き枠にし、非空でも復号失敗を null に丸める。
- `DeathEscrowStore.java:299-351`: `saveAsync`/`saveSync` は `snapshotOpenRows()` のメモリ OPEN 行だけで YAML を再構築し、`writeTextIfNewer` で同一ファイルを置換。
- `FuguPlayerUxPlugin.java:55,223-225`: 起動時 `new DeathEscrowStore(this)`、停止時 `saveSync()` を無条件呼出。

**修正設計**
- テスト可能な package-private コンストラクタを追加:
  `DeathEscrowStore(Path storeFile, long ttlMs, Logger logger, Consumer<Runnable> asyncRunner)`。
  既存 `DeathEscrowStore(JavaPlugin plugin)` は `plugin.getDataFolder()/death-escrow.yml`・`deathkeep-ttl-ms`・`plugin.getLogger()`・`task -> PluginTasks.runAsync(plugin, task)` で委譲。ログは `plugin.getLogger()` 直参照ではなく `Logger` フィールドを使用（`dropItems` 等の plugin 使用は既存どおり）。公開 API は不変。
- `loadBlocked`（volatile）と `loadIssue` を追加し `load()` を厳格化:
  1. 起動時 `byId` / `openByPlayer` をクリア。
  2. 正本が未存在でも、既存世代・操作ジャーナル・旧履歴がないと確実に確認できる初回のみ正常。消失・存在不明・既存履歴との不一致は劣化とし、新規保存・自動OPEN復元をしない。
  3. `Files.readString(storeFile.toPath(), UTF_8)` で生読込。既存ファイルが空/空白 → 不完全（現行シリアライザは空でも `{}` を書くため）。I/O 例外 → 不完全。
  4. `YamlConfiguration.loadFromString(raw)` 例外 → 不完全。
  5. ルート検証: ルートキー空（`{}`）→ 正常な空。`escrows` 節が無いのに他のキーがある → 不完全。`escrows` が非セクション → 不完全。`escrows` 以外の未知ルートキー → 不完全（保存で失われるため）。
   6. 全行で既知キー、キーUUID、セクション、OPEN/CLOSEDの型と値を検証。CLOSEDは正常な旧形式と検証でき、未確定opや照合履歴に関係しない場合だけ利用者向け処理から除外する。未知キー・不正値・保留行を隠さない。OPENはplayer UUID、非空world、数値の座標と時刻を要する。`items-bytes` は文字列リストで、空白要素は空き枠、非空はBase64解釈と `ItemStack.deserializeBytes` 成功が必須。旧 `items` も復号失敗なら行不採用。
  7. 例外・不採用行が1件でもあれば `rejected` に計上。正常行は読み取り用にメモリへ入れてよいが、`rejected > 0` または構造不完全なら `loadBlocked=true`、元ファイルを `.corrupt-<epochMillis>` へ best-effort コピー、SEVERE ログ。元ファイルは変更しない。
- `saveAsync()` / `saveSync()` / `writeSnapshot()` の先頭で `loadBlocked` を確認し、true なら保存しない（非同期タスクも投入しない）。停止時保存も抑止。死亡保管の作成・支払・取得/ドロップ・閉鎖は、最初の台帳依存副作用より前から拒否が伝わらなければならない。既存OPENは変更しない。
- `isWriteBlocked()` / `loadIssue()` ゲッターを追加（テスト・診断用）。
- `FuguPlayerUxPlugin` / `PetRpgService` の対象拡張は §7 の明示承認・競合解消後のみ。Storeだけで副作用前の拒否を全呼出元に伝播できなければ Lane D を保留（§2）。

#### PET04: `PetRegistryStore`

**現行コード**
- `PetRegistryStore.java:272-290`: `Files.readString`＋`loadFromString` の例外時は `pets.yml.corrupt-<ts>` へコピーして空で継続（保存抑止なし）。
- `PetRegistryStore.java:291-312`: `owners` 行の例外を skip。`pets` セクションが取得できないと無条件 return。
- `PetRegistryStore.java:313-397`: 個別ペット行の例外を WARNING skip し、採用分だけ `byPetId` に登録。
- `PetRegistryStore.java:199-270`: `saveAsync`/`saveSync` → `snapshot()`（採用分のみ）→ `writeSnapshot` が `writeTextIfNewer` で原本を置換。
- `FuguPlayerUxPlugin.java:72,113,197-202` と `PetRpgService.java:269-281,321-362` が起動時・停止時・新規登録時に `saveAsync`/`saveSync` を呼ぶ。

**修正設計**
- `loadBlocked` / `loadIssue` を追加し `load()` を厳格化:
  1. 未存在は §2 の確実な初回のみ正常。`Files.readString`、空/空白の既存ファイル → 不完全。読込/構文例外 → 既存どおり `.corrupt-<ts>` コピーを作成し、**さらに `loadBlocked=true`** にして保存を抑止（現行テストの「コピーが作られ空で起動」は維持）。
  2. ルート検証: 既知トップレベルキーは `owners` / `pets` のみ。ルートキー空（`{}`）→ 正常な空。未知ルートキー → 不完全。`owners` が存在し非セクション → 不完全。`pets` が存在し非セクション → 不完全。`pets` が無くても `owners` のみ（正常な所有者設定のみのファイル）は正常（現行 `writeSnapshot` はペット 0 件時に `pets` 節を書かないため）。
  3. `owners` 行: UUID 形式・セクション存在・既知キー（`hud-enabled` / `classic-preferred`）・真偽値型を検証。不正は不採用計上。
  4. `pets` 行: UUID 形式・セクション存在・既知キー（現行 `writeSnapshot` が書く全項目: `owner` / `species` / `name` / `bond-level` / `bond-xp` / `behavior` / `in-soul` / `sitting` / `backpack` / `last-hp` / `last-max-hp` / `last-world` / `last-x` / `last-y` / `last-z` / `last-treat-at-ms` / `died-at-ms` / `created-at-ms` / `appearance` / `soul-gear` / `awakening-stars` / `personality` / `build-path` / `selected-nodes` / `owned-accessories` / `equipped-accessories` / `happy-until-ms` / `last-petted-at-ms` / `archived`）を検証。`owner` UUID 必須、`species` は現行同様 `EntityType.valueOf` 成功必須、その他の型・範囲・コレクション要素も現行出力および対応旧形式に照らして厳密に確認し、暗黙の既定値化・部分採用・不可逆な丸めも不完全と扱う。
  5. 不採用行が1件でもあれば `loadBlocked=true`、元ファイルを `.corrupt-<epochMillis>` へ best-effort コピー（既存の構文例外コピーと重複しないよう既にコピー済みなら再利用）、SEVERE ログ。正常行は読み取り用に保持してよいが原本は不変。
- `saveAsync()` / `saveSync()` / `writeSnapshot()` の先頭で `loadBlocked` を確認し、保存しない（非同期タスクも投入しない）。
- `isWriteBlocked()` / `loadIssue()` ゲッター追加。
- 劣化時は新規登録・所持/装備/成長・実体との同期など台帳に依存する変更前に拒否。正常レコードの診断可視化と操作可否を分離し、`PetRpgService` / `FuguPlayerUxPlugin` は §7 で個別承認されない限り変更しない。Store 内で契約を満たせなければ Lane D を保留。

**テスト（新規 `PlayerUxStorePreservationTest.java`）**
- DeathEscrowStore（package-private テストコンストラクタ使用）:
  - 未存在かつ旧履歴なしと立証された初回だけ保存・再読込可。既存世代消失／ジャーナル残存／確認不能では保存・回収・復元なしを別ケースで確認。
  - 正常な空 `{}` 読み込み→保存可能。
  - 構文破損 YAML・空ファイル → `isWriteBlocked()` true、`saveSync`/`saveAsync` 後も原本バイト一致、`.corrupt-*` コピー一致。
  - `escrows` 欠落＋未知キー／`escrows` 非セクション／未知ルートキー → 書込抑止・原本一致。
  - 全行不採用（UUID 不正・player 不正・非セクション）→ 書込抑止・原本一致。
  - 一部正常行＋一部不正行 → 正常行は読めるが書込抑止・原本一致・コピー一致。
  - 非空 `items-bytes` の復号失敗 → 行不採用・書込抑止・原本の符号列が不変（空文字上書きなし）。
   - 正常と検証済みの旧CLOSEDは利用者向け対象外。既存の正規OPENは維持し、新規操作に紐づく未確定OPENは§8.5の同一op照合まで一覧・取得・支払・期限処理から隔離。
- PetRegistryStore:
  - 正常な既存 pets.yml（`PetRegistryStoreTest` 相当の正常レコード）→ 正常読込・保存可。`owners` のみのファイル → 正常。
  - `pets: []` 等の非セクション／未知ルートキー／全行不正（species 不正・owner 不正）/一部正常＋一部不正 → 書込抑止・原本一致・コピー一致。
  - 構文破損 → 既存どおり `.corrupt-*` コピーが作成され、`saveSync`/`saveAsync` で原本が書き換わらない。

---

## 4. 基本レーン分割とファイル非重複

この表はStore中心。§7.5・§8.6と合同候補とし、今回の版・個別差分・テスト・競合の別承認がなければ着工しない。

重複欄は提出時の申告で、許可証拠ではない。着手・統合直前に同じ基準HEADで稼働レーンの許可ファイルと呼出元の契約を再照合し、確認不能・競合や対象外修正が必要なレーンは保留。

| レーン | 実装担当 | 変更ファイル（製品コード） | 追加・変更テスト | 重複確認 |
|---|---|---|---|---|
| A (LB01) | ember-max #1 | `fugu-bags/src/main/java/dev/fugu/bags/BagStore.java`（必要なら `BagSnapshot.java`） | `fugu-bags/src/test/java/dev/fugu/bags/BagStorePreservationTest.java`（新規） | B-257 は `BagStore`/`BagSnapshot`/`FuguBagsPlugin` を触っていない（BagService 等のみ） |
| B (LCO01) | ember-max #2 | `fugu-cooking/src/main/java/dev/fugu/cooking/db/DurabilityJournal.java` | `fugu-cooking/src/test/java/dev/fugu/cooking/db/DurabilityJournalPreservationTest.java`（新規） | B-268 は `DurabilityJournal`/`CookingDatabase` を触っていない |
| C (CB210) | ember-max #3 | `fugu-raid/src/main/java/dev/fugu/raid/RaidStatsStore.java` | `fugu-raid/src/test/java/dev/fugu/raid/RaidStatsStoreTest.java`（追記） | B-243(stale) は `FuguRaidPlugin` のみ。B-257/B-268 は非該当 |
| D (UX04+PET04) | ember-max #4 | `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathEscrowStore.java`、`PetRegistryStore.java` | `fugu-player-ux/src/test/java/dev/fugu/playerux/PlayerUxStorePreservationTest.java`（新規） | 前回の申告。`PetRpgService` と `FuguPlayerUxPlugin` は §7 で個別調整・承認の場合のみ変更可 |

- 実装担当は**自己検証しない**。実装完了後、指揮官がテスト実行→独立パトロール 4 体（Muse Ember 1.1 max ×3 ＋ SubQ Savant 1.4 free/max ×1、読取専用）へ委譲する。
- パトロールは4レーン（A/B/C/D。DはUX04/PET04）に分け、計画・設計との整合、P0/P1/P2/P3、原本不変・正常系回帰・テスト網羅を確認する。P0/P1があれば修正→再パトロール。
- 指揮官がworktreeで計画・設計・検証文書を更新するのは、対象版・個別パスと編集範囲が別承認された場合のみ。Dot文書監査の返却コピーはこれとは別で、worktreeを変更しない。

---

## 5. 検証方針

1. **単体テスト**: 着工後、承認済みの隔離環境・タスクで4モジュールを全実行（`:fugu-bags:test`・`:fugu-cooking:test`・`:fugu-raid:test`・`:fugu-player-ux:test`）。JDKとGradleキャッシュも承認済みの場所に限定し、証跡は承認済みの保存先にだけ書く。
2. **ビルド確認**: 上記テストのコンパイル結果を記録。別途のJARビルドは明示承認されたタスク・出力先に限る。
3. **独立パトロール4体**: 上記分割で読取り専用確認。監査記録は承認済みの保存先に限る。全員 `P0=0/P1=0` が合格条件。
4. **ライブ/実機**: 新規レイアウトは対象外だが受付・成功／拒否応答および閉画面指示は合成で確認する。別承認の隔離枠でRaid代表正常系を2回連続確認。料理の実受領耐久性、画面の実描画、破損状態の実機確認は、この正常系の証跡では未確認とする。
5. **検証記録**: `docs/audits/2026-12-19-B-271-verification.md` に単体テスト件数・パトロール結果・ライブ結果・残置 P2/P3・未検証範囲を記録。未実施/失敗は PASS とせず、証跡を照合して責任者が承認した場合のみ計画を CLOSED 化（本番の許可とは別）。STATUS/NEXT-CONTEXT は触らない。

---

### 全レーン共通の合成試験／証跡

- 出力した正常データと対応する旧形式のラウンドトリップ、既存空白と正規の空、重複キー/正規化衝突、未知項目、内側の型違い・部分不採用を区別。DeathEscrow は同一プレイヤーの重複 OPEN、旧形式との両持ちで序列が不明な場合も不完全。Pet はペット0・ownersのみ正常、および入れ子の不正を別試験。 
- 既存ファイルの消失または初回が不明、バックアップ失敗/衝突、保全コピー再読込、旧キューの遅延/停止時同期、保存開始後に世代が変わる場合を別試験。元バイトをハッシュ・サイズで照合し、保全失敗と同期/非同期の拒否を独立に記録。
- 模擬呼出元で、台帳に依存する支払・移動/付与・閉鎖・登録および成功通知が発火しないことを副作用カウンタと再起動後の状態で確認。対象ファイルだけでは証明できない経路は着工・統合保留。
- 合成試験・静的確認・隔離環境の正常系と未検証範囲を別欄に記録。破損データ合成は実環境や実データ上で行わない。監査返却自体はコード変更・枠予約・本番適用・復旧の許可ではない。

## 6. リスクと対策

- **正常データを誤って書込抑止するリスク**: 厳格化した未知キー/型検証が現行の正常出力と一致するよう、既存テスト＋新規正常系テストで確認。既存の正常 YAML は `writeSnapshot` の出力キーに限定して許可する。
- **部分不採用で全保存停止による運用影響**: 原本の損失防止を優先。通常ログには固定理由・件数・保全成否のみ（絶対パスや例外本文は出さない）。責任者が別途承認した検証済み正本がある場合のみ§2の手順で復帰できる。自動修復は範囲外。
- **LCO01 の既存追記契約との衝突**: §3.2 の同一性・末尾・独立性を全て証明できる場合のみ限定追記。不完全世代の圧縮は不可。
- **他レーンとのマージ競合**: 本バッチは対象ファイル・契約の非重複は着手と統合の直前に再照合が必要。統合時は `fugu-coord.ps1` の merge リースと `check-main-clean` を経由する。
- **ディスク容量**: テスト/ビルド生成物は `%LOCALAPPDATA%\Temp\fugu-build\<slug>-<hash8>` に隔離される。作業前に Temp の空き容量を確認する。

---

## 7. 追補（全5件の呼出元までの対象方針を確認済み）

2026-12-19 11:04 JST、本人が「5件すべての呼出元まで対象にする」を選択。対象は隔離worktree内のこの設計範囲まで。実装する個別差分と検証・統合は責任者が同一版・SHAと個別パス台帳を照合し、別に承認する。着工候補と統合承認を分ける。重複はバッチ番号だけで判定せず、最新のレーン所有者・起点HEAD・対象パス・変更する契約・引継ぎ条件を照合。統合前に両レーンの合成・回帰検証を候補統合版でやり直す。既存WIPは無断で改変・破棄しない。

### 7.1 共通追加要件（改訂監査 P1）
- **読込検証の完成**: UTF-8 厳格読込。重複キー（SnakeYAML の後勝ちで消える同一キー、UUID 大小文字やスロット `01`/`1` 等の正規化衝突）を検出したら不完全。必須値・型・範囲・有限数・内側の復号を検証し、採用結果は検証完了後に公開（一時マップ→差替え。途中状態を公開しない）。パーサの黙示置換・既定値丸めで元の値を消さない。
- **既存空白の扱い**: 0バイト・空白のみ・コメントのみの既存ファイルは劣化（初回正常はファイル未存在かつ旧履歴がないことを確認できる場合のみ）。明示対応する旧シリアライザの正規空（`{}` 等）だけを正常な空とする。
- **同一世代ガード**: スナップショット取得前・非同期キュー投入前・最終置換直前に同じ世代/負の状態を判定。古いキューの遅延書込や停止時の即時保存切替も拒否。原子的置換が失敗/不支持の場合に非原子的上書きへフォールバックせず失敗させる。
- **保全コピー検証**: 検知時と同じ元ファイル世代を、既存を上書きしない方法で `元ファイル名.corrupt-<epochMillis>[-連番]` にコピーし、コピー後にサイズ/SHA-256 一致を確認できた場合のみ成功と記録。シンボリックリンク/別世代/不一致/失敗は成功扱いしない（コピー失敗でも抑止維持）。ログにユーザー名・UUID・アイテム内容等の個人情報/生データを出さない。
- **復帰**: 同一インスタンス内で自動解除しない。ファイル削除・退避だけで空再起動して復帰させない（運営責任者の明示承認と照合手順は別途）。
- **確定の境界**: 事前のbooleanだけでは不可。受付・段階遷移・停止／世代失効を同一ライフサイクルで順序づける。取消不能な非ブロッキング実引渡しと停止／世代失効は§8.1の同じ直列境界で裁定し、外部I/O完了の待ちはStoreロックの外とする。実引渡しを直列化できない経路は保留。処理中は完了表示なし。
- **結果不明の扱い**: 外部副作用後に保存失敗・切断・途中例外が起きたら、確実に確認できる事実と結果不明を区別して保全し、自動再実行・再付与・推測返金を禁止。既存の永続操作ID、照合可能な正本、重複しない補償契約（確定した副作用のみ）を立証できなければ、その経路は着工・有効化・統合保留。通常世界や無関連な経路の制限に拡張しない。
- **呼出元の副作用前拒否**: 不完全な台帳に依存する新規登録・請求・アイテム移動/付与・確定・閉鎖・成功通知を、最初の副作用より前に拒否する。Store 内の防御に加え、呼出元が `isWriteBlocked()` / `isDegraded()` / `isLoadIncomplete()` 等を確認して拒否・失敗応答を返す。成功通知は必要な永続化と外部結果が確認できた後のみ。キュー受付は「処理中」であって成功ではない。副作用カウンタ等を用いた単体テストで、拒否時に請求/アイテム移動/登録/通知が発火しないことを検証する。通常機能・無関係な機能には波及させない。

### 7.2 レーン別の呼出元候補と設計

以下はファイル名単位の候補であって包括許可ではない。責任者の個別台帳に、§7.5 の固定HEADで照合したリポジトリ相対パス、編集箇所、呼出元が防ぐ操作、テスト、重複先と調整合意を記録し、この2文書の版・SHAに結び付ける。テストについてもディレクトリ一括許可はしない。列挙外を発見したら作業拡張前に別承認。
- **Lane A（LB01・fugu-bags）**:
  - 今回の設計対象の候補（固定HEAD上の実体は §7.5、変更単位は別照合）: `fugu-bags/src/main/java/dev/fugu/bags/` 配下（`BagStore.java` 必須、呼出元は `BagService.java`・`BagGuiListener.java`・`BagPickupListener.java`・`BagCommand.java`・`BagGui.java`・`BagInteractListener.java`）。テストは §4 の基本ファイルと個別確認・承認した呼出元テストのみ。
  - `BagStore` は読込検証強化（重複/正規化衝突・AIR 品・未知キー等）と `loadBlocked` 時の `create`/`remove`/`deleteInstance` の副作用前拒否（拒否結果を返す/例外契約を明示）。原子的置換の非フォールバック化。
  - `BagService` と GUI/コマンド/ピックアップリスナーは、アイテム生成・手持ち/地面/バッグ間の移動・削除・成功メッセージの前に Store の遮断を確認し、遮断時は一切のアイテム移動/登録/成功通知を行わず拒否メッセージを返す。既に開いた画面からの操作も同様。読取専用の照会は許可してよいが「保存可能」と見せない。
  - テスト: 既存の BagStorePreservationTest に重複キー・正規化衝突・AIR・slots 非セクション・非整数スロット・count 欠落・blank item-bytes・未知 lock を追加。呼出元拒否のテストを合成の fake/インターフェース注入等で必須化。確認不能は保留。
- **Lane B（LCO01・fugu-cooking）**:
  - 今回の設計対象の候補（固定HEAD上の実体は §7.5、変更単位は別照合）: `fugu-cooking/src/main/java/dev/fugu/cooking/` 配下（`db/DurabilityJournal.java`・`db/CookingDatabase.java`・`FuguCookingPlugin.java`・`economy/CookingEconomy.java`・`ai/AiRecipeService.java`）。テストは §4 の基本ファイルと個別確認・承認した呼出元テストのみ。
   - `DurabilityJournal`: 読取不全、入替・縮小、途中行、未知・矛盾・版契約上の不正重複では世代を凍結し読取・オフセットを確定しない。既存形式の合法な同一配送キーの `DELIVERY_PROG`・冪等な `DELIVERY_DONE` は従来どおり読戻すが、新たな実効効果の証拠にはしない。限定追記は§3.2の条件のみ。書込結果を返し、同期と実バイト読戻し前に成功扱いせず、不明は自動再試行しない。別プロセス排他と同一性が証明できなければ追記・置換不可。 置換直前に同一世代の完全性を再確認し、不完全世代の圧縮は恒久禁止。void系APIも永続確定前はメモリを更新せず、内部結果または例外で呼出元に失敗を伝える。書込／同期の結果不明は同世代を凍結して照合する。
  - 呼出元: 起動時/周期圧縮は不完全時に実行しない。`CookingEconomy` の返金/課金照合、`FuguCookingPlugin` の配送、`AiRecipeService` の有料生成/返金は、不完全ジャーナル時に副作用（返金 API・アイテム配布・新規課金・成功通知）の前に停止/拒否し、失敗を返り値で伝播する。既存テスト `CookingDatabaseTest.durabilityJournalSurvivesRestartSkipsCorruptLinesAndTracksResolution` が新契約と衝突する場合は、根拠と対象を検証記録に明記して期待を更新する。
  - テスト: 設計 §3.2 の全ケース＋重複/正規化/部分末尾/縮小/入替/同一性不明/void API 失敗/呼出元副作用前拒否/失敗伝播を追加。
- **Lane C（CB210・fugu-raid）**:
  - 今回の設計対象の候補（固定HEAD上の実体は §7.5、変更単位は別照合）: `fugu-raid/src/main/java/dev/fugu/raid/` 配下（`RaidStatsStore.java`・`RaidEntryBillingService.java`・`RaidRunService.java`・`RaidCommand.java`・`RaidCompanionBridge.java`）。テストは §4 の基本ファイルと個別確認・承認した呼出元テストのみ。
  - `RaidStatsStore`: `players` 欠落に加え、既存 0バイト/空白も劣化とし、同世代の保全コピーを試行して結果を `LoadReport`/`lastQuarantinedPath` に反映（コピー成功は別パス・同一バイト、失敗は null）。既存の空白を正常とするテストは期待を明示更新。劣化時は `record*`/`clearCooldowns` 等のメモリ変異も拒否/無効化し、保存を拒否。
  - 呼出元: `RaidEntryBillingService` は入場/請求/課金の**前**に `statsStore.isDegraded()` を確認して拒否し、請求や入場成功通知を行わない。`RaidRunService` 等、戦績保存の成否を成功通知・入場確定に使う経路は保存拒否時に失敗を返し副作用を止める。
  - テスト: 既存テスト更新＋欠落/既存空白の劣化・コピー検証・保存拒否・再起動・`record*`/`clearCooldowns` 拒否。呼出元テストで fake BillingGateway 等の副作用カウンタが 0 のままであることを確認。
- **Lane D（UX04+PET04・fugu-player-ux）**:
  - 今回の設計対象の候補（固定HEAD上の実体は §7.5、変更単位は別照合）: `fugu-player-ux/src/main/java/dev/fugu/playerux/` 配下（`DeathEscrowStore.java`・`DeathEscrow.java`・`BagSoftDep.java`（死亡保管とバッグ連携のみ）・`DeathKeepListener.java`・`DeathKeepService.java`・`DeathKeepGui.java`・`DeathKeepGuiListener.java`・`DeathKeepCommand.java`・`PetRegistryStore.java`・`PetRpgService.java`・`PetGearListener.java`・`PetGearGui.java`・`PetHubGui.java`・`PetInteractListener.java`・`PetCommand.java`・`PetVisualService.java`・`FuguPlayerUxPlugin.java`）。テストは §4 の基本ファイルと個別確認・承認した呼出元テストのみ。
  - `DeathEscrowStore`: 読込検証強化（重複/正規化衝突、同一プレイヤーの重複 OPEN、旧 `items` と `items-bytes` の不明な序列・両持ち等を不完全扱い）。`loadBlocked` 時は `create`/`closeAfterPaid`/`dropAllAndClose`/`finalizeEscrow`/`dropItems`/`expireSweep` 等の副作用（メモリ変異・ドロップ・通知）を行わない。原子的置換の非フォールバック化。
   - `DeathKeepListener`: エスクロー対象品の除去前に遮断を確認する。拒否時はエスクローによる対象品除去・keepInventory変更・既存OPEN変更なし。死亡座標・既存ボス残滓等の独立処理は維持し、独立処理だけが有効な対照と比較する。分離不能なら該当経路を保留し、残滓台帳は別承認。復帰時も遮断したエスクロー依存処理は行わない。
   - `DeathKeepService`/`DeathKeepGuiListener`/`DeathKeepGui`/`DeathKeepCommand`: 支払・選択確定・受取・返却・閉鎖の前に遮断を確認し、副作用や成功通知を出さず拒否または保留を返す。読取表示は既存の正規OPENに限り、§8.5の未確定OPENは一覧からも隔離する。
  - `PetRegistryStore`: 読込検証強化（入れ子型・コレクション要素・数値範囲・重複/正規化衝突）。遮断時は put/remove/replace/設定変更等のメモリ変異を拒否し保存もしない。
  - `PetRpgService` と呼出元（PetGearListener/Gui/Hub/Interact/Command/Visual 等）: 新規登録（PDC 書込・`putPet`・`saveAsync`）、所有/蘇生/装備/成長/おやつ/名前/アーカイブ/リムーブ等の変更前に `petRegistryStore.isWriteBlocked()` を確認し、アイテム消費・経済処理・PDC/エンティティ変更・成功通知の前に拒否。読取・診断表示は通常どおり（正常レコードの可視化と操作可否を分離）。`FuguPlayerUxPlugin` の起動/停止は Store ガードに従い、遮断時は警告ログ。
  - テスト: UX04/PET04 の既存25テストに重複 OPEN・旧形式両持ち・入れ子不正・コピー検証・原子的置換失敗などを追加。呼出元ガードは fake/パッケージ内向けフックで副作用カウンタ（経済・インベントリ・PDC・通知）が発火しないことを検証。

### 7.3 追加の合成試験（必須）

- 世代失効が操作の受付後／送出直前／外部副作用実行後かつ永続確定前／結果の非同期復帰後と重なる場合を別々に確認。重複・自動再送・誤った成功通知がないことを操作ID、副作用カウンタ、再起動後の正本で検証する。
- Journal の短い読取、追記途中、耐久同期障害、別世代／並行書込の拒否、未知の結果を自動再試行しないことを合成データで確認。障害の未検証・補償不明を PASS としない。
- DeathKeep の遮断時は、エスクローによる対象品除去・keepInventory変更・既存OPENの取得・閉鎖・変更をしない。死亡座標・既存ボス残滓等の独立経路は単独の対照と一致すること。個別経路を証明できなければ保留。

### 7.4 横断保管・ペット台帳の追加ゲート

- バッグを含む死亡保管では、死亡保管とバッグ台帳の両方が当該操作を許可したこと、対応する保護/解除が有効なことを最初の不可逆な操作前と非同期復帰で確認する。一方の台帳が不明・劣化・未接続、または成否を返さない連携しかない場合は保管・支払・払出・解除・成功扱いを行わない。未対応バッグの既存保護方針は変更しない。個別パス未承認の連携修正が必要ならその経路を保留する。
- 死亡時は §8.5 の非回収PREPAREDを使う。安全な権利移転が確認できなければ有効化保留。支払後に世代が変われば配付・閉鎖に進まず、両側の結果を照合。補償は§8.1の確定効果・対価未成立をともに証明できる別処理だけ。
- ペットの台帳に依存する操作では未初期化・未接続・不明も劣化と同じ安全側に倒す。手動操作のほか、定期処理、死亡処理、非同期決済の復帰を対象にし、台帳から独立した既存操作は止めない。
- 片側ずつの台帳劣化、既存保持物、未初期化、再読込、支払後の世代失効を合成テストで区別し、請求・アイテムの除去/二重交付・記録/通知の副作用を一件ずつ確認する。

### 7.5 固定HEADで実在を照合した個別パス（隔離worktree限定）

下記は **呼出元も対象にする** という方針の範囲候補で、任意のファイル変更や統合の承認ではない。対象5件の副作用前拒否・結果照合に直接必要な変更だけとし、着工前に競合と変更単位を台帳へ記録する。テストは §4 の既存指定または個別ルートを追加承認する。
- `fugu-bags/src/main/java/dev/fugu/bags/BagCommand.java`
- `fugu-bags/src/main/java/dev/fugu/bags/BagGui.java`
- `fugu-bags/src/main/java/dev/fugu/bags/BagGuiListener.java`
- `fugu-bags/src/main/java/dev/fugu/bags/BagInteractListener.java`
- `fugu-bags/src/main/java/dev/fugu/bags/BagPickupListener.java`
- `fugu-bags/src/main/java/dev/fugu/bags/BagService.java`
- `fugu-bags/src/main/java/dev/fugu/bags/BagSnapshot.java`
- `fugu-bags/src/main/java/dev/fugu/bags/BagStore.java`
- `fugu-cooking/src/main/java/dev/fugu/cooking/FuguCookingPlugin.java`
- `fugu-cooking/src/main/java/dev/fugu/cooking/ai/AiRecipeService.java`
- `fugu-cooking/src/main/java/dev/fugu/cooking/db/CookingDatabase.java`
- `fugu-cooking/src/main/java/dev/fugu/cooking/db/DurabilityJournal.java`
- `fugu-cooking/src/main/java/dev/fugu/cooking/economy/CookingEconomy.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/BagSoftDep.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathEscrow.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathEscrowStore.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepCommand.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepGui.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepGuiListener.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepListener.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepService.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/FuguPlayerUxPlugin.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/PetCommand.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/PetGearGui.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/PetGearListener.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/PetHubGui.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/PetInteractListener.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRegistryStore.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java`
- `fugu-player-ux/src/main/java/dev/fugu/playerux/PetVisualService.java`
- `fugu-raid/src/main/java/dev/fugu/raid/RaidCommand.java`
- `fugu-raid/src/main/java/dev/fugu/raid/RaidCompanionBridge.java`
- `fugu-raid/src/main/java/dev/fugu/raid/RaidEntryBillingService.java`
- `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java`
- `fugu-raid/src/main/java/dev/fugu/raid/RaidStatsStore.java`

---

## 8. 追補2（確定の境界・結果不明の扱い・横断ゲート）

### 8.0 経緯と範囲

- 受付 `2de0cc6284c48cb562e76f2a3344cf035e7a4869f72ee07599e400d7b8097b45` は文書修正・独立再読済み／着工・統合保留（改訂SHAは計画64E2D593…／設計A4F07ADC…）。§7.1・§7.3・§7.4は設計・検証要件で、実装確認を意味しない。
- 追補2は提出された設計候補。確認した本人判断は11:04 JSTの「全5件の呼出元まで」の設計範囲のみ。提出文書内の実装方針の申告はこの版の着工、パス・形式の拡大、統合、検証枠・本番の承認としない。
- §7は背景と継続する防御要件、§8は結果・順序の詳細規範。双方の合同候補を責任者が別途承認。台帳依存操作だけを対象とし、無関係な既存機能・読取診断・通常世界は制限しない。
- 一般的な消失ゼロは保証しない。元の死亡処理・無関係な経路は変更しない範囲で、台帳依存の不可逆操作だけを fail-closed にする。

### 8.1 共通操作ライフサイクル（全レーン共通）

台帳依存の不可逆操作（請求、返金、アイテム移動・生成・消費・ドロップ、PDC/エンティティ変更、テレポート、新規登録、閉鎖、公開・成功通知）は、次の状態機械と永続化を共通に満たす。

- **操作レコード**: 永続親opId、種別、対象／回復に必要な最小データと台帳世代。課金・配付・アイテム移動・ワールド変更・返金など別々の実効段階ごとに子IDと固定キーを割り当てる。保存された回復情報はアクセス制限し、ログに出さない。
- **状態**: 段階の `ACCEPTED`（意図）→ `PROCESSING`（実行直前の耐久行）→ `CONFIRMED`（効果と台帳確定）／`DENIED`（効果なしを確定）／`UNKNOWN`（隔離・権威照合のみ）。確定済みの元段階を上書きしない。別補償子opの `CONFIRMED` を追記し、親の関係する全段階を照合して必要な補償が揃った場合に限り集約結果を `COMPENSATED` と示す。未解決の段階があれば不明を維持。
- **操作ジャーナル**: 承認済みの単一writer（別インスタンスも排除）、ファイル・世代の同一性、既存正本を置換しない所定の追記、強制・実バイト読戻し・厳格な状態検証を要求。破損・途中行・不明な読取では `opsDegraded` として非上書き保全する。UNKNOWN行すら保存できなければ成功や未実行を主張せず、最後の耐久 `PROCESSING` または読取不全を次回起動時の保留根拠とする。
- **全レーンの起動・読込ゲート**: 正本と操作ジャーナルの存在・完全性・世代を公開前に照合し、未確定・不明の隔離を適用するまで依存するリスナー、定期処理、旧キュー、利用者操作を開始しない。既設・来歴不明のジャーナル欠落、世代切替途中、正本との不一致は `opsDegraded` とし、空の再作成、片側公開、依存効果を禁止する。承認済みの真正初回のみ、初期化・切替の耐久性を証明して作成できる。責任者が別承認した権威照合と完全読込を経るまで復帰せず、安全な読取診断と無関係な経路は維持する。
- **順序規則**:
  1. 受付時に store が初期化済み・未遮断・未保留で、世代が一致することを確認する。不可なら副作用を作らず拒否（成功通知なし）。
  2. 外部副作用の前に `ACCEPTED` を永続化する。fsync 失敗なら外部副作用へ進まず拒否。
  3. 各段階の `PROCESSING` を保存・読戻し後、停止／世代失効と外部送出が取消不能になる実際の引渡しまでを同じ直列境界で裁定する。送出権の予約だけでは送ってはならない。遅延キューではワーカーが実引渡しの直前に同じop・対象・世代・前提を再裁定し、一回だけ非ブロッキングで引き渡す。外部I/O完了待ちにStoreロックは保持しない。実引渡しを直列化できない経路は保留し、送出済みまたは結果不明は再送しない。
  4. 副作用を実行できる主スレッドへ復帰し、同一op・段階・世代・現在の対象状態に一致したときだけ既存opを進める。不一致、重複・遅着コールバックは後段効果・確定通知を出さず、照合証拠だけ受付。不明な `ACCEPTED` を未送出とみなさず、未送出が耐久記録で立証できる場合だけ確定拒否にできる。
  5. 外部効果と必要な全ての権威台帳を同じop・対象・数量・段階で照合し、各保存の確定・必要な読戻しの後にのみ `CONFIRMED` を永続化する。完了の通知・音・画面遷移はその後。片側保存・キュー受付・準備行だけでは不可。
  6. 効果なしの確証だけで `DENIED`。補償は確定効果と対価／配送／入場が未成立と立証でき、既存補償契約と明示承認を満たす場合にだけ、別子op・別固定キー・耐久 `PROCESSING` を前置し一度送出する。補償不明も保留し通知・再発行しない。
  7. 例外・切断・世代変化・停止・保存失敗・結果不明の場合、権威ある反証がなければ `UNKNOWN` として保留し、新規の依存操作を拒否。まだ記録できない場合は前段の耐久状態と読取異常で保留し、消去／退避／再起動だけで解除しない。
  8. 同一キーでの通貨正本、移動元と移動先の耐久確定、対応する台帳確定行を照合する。先書きPDC、メモリ、相関だけ、片側の保存や履歴の存在だけは効果の証明ではない。確証できないものは手動の権威照合まで保留。
  9. すべての新規ログは固定理由・例外型名・件数のみで、opId・UUID・プレイヤー名・アイテム内容・例外メッセージ・絶対パスを出さない。
- **完了表示の境界**: 事前の書込可能性・現在設定値・受付booleanは成功結果ではない。呼出元は確定／未実行拒否／結果不明を区別する。

### 8.2 Lane A（fugu-bags / LB01）

- **追加ファイル**: 新規 `fugu-bags/src/main/java/dev/fugu/bags/BagOperationJournal.java`（1行1レコードの UTF-8 TSV、`FUBAGOPS1` ヘッダ、遷移は追記＋`FileChannel.force(true)`、破損・途中行・読取失敗は `opsDegraded` として書込拒否・非上書き保全コピー）。新規テスト `BagOperationLifecycleTest.java`。
- **BagStore**: 未初期化・load遮断・ops劣化・保留を区別。公開 `void saveSync()/saveAsync()` の署名は維持し、別名の結果付き内部境界へ委譲。新規の承認済み呼出元は結果付き経路を使い、成功通知は確定後。snapshot前・非同期投入前・実置換直前に世代を確認。失敗を握り潰さず保留し、安全な読取診断は維持する。
- **操作別順序**:
  - バッグの付与・削除・移動・ESCROWの保護／解除は、段階の意図と処理中を保存後に§8.1の境界で外部作用を送出。元と先の実効結果およびbags.ymlの確定を同じop・対象・数量で照合したときだけ `CONFIRMED` と通知を許す。片側保存だけ、不明な外部結果、世代変化では保留して再実行しない。
  - 付与・預入・回収は、元と先の権威ある耐久結果を同一op・数量・対象に結び付けた場合のみ確定。先書きPDCや `bags.yml` 保存だけを受領の証拠にしない。途中で不明なら回復データを保全し、自動の移動・再付与なし。
  - 既存 `BagQueryService` の公開 `lockEscrow`/`unlockEscrow` シグネチャを破壊しない。死亡保管専用の版識別・能力照合を持つ別の結果付き入口を候補とし、確定／未適用／結果不明を区別。未対応世代・旧voidを成功と扱わない。両台帳世代と共通op・対象を伝え、公開互換も検証。
- **外部呼出元**: 着工・統合前に行商購入の課金→バッグ生成→補償と、死亡・消滅時のバッグSPIの結果消費を個別台帳で照合する。既存公開契約と独立した死亡処理を維持した上で、前者は課金前拒否と確定結果の伝播、後者は台帳依存部分だけの停止を証明する。null・件数0だけで安全・返金済みとは見なさない。候補外変更は別承認。迂回を閉じられない場合は当該経路、分離不能ならLane A有効化を保留。
- **呼出元**: `BagGuiListener`/`BagPickupListener`/`BagInteractListener`/`BagCommand`/`BagGui` は、操作結果が `CONFIRMED` のときだけ成功表示・音を出し、遮断・保留・失敗時は拒否/保留表示。既に開いた画面・退出/死亡時の後始末でも保存失敗を成功扱いせず、`UNKNOWN` は保留表示とする。`BagHoldingsReporter`/`FuguBagsPlugin` の停止時保存は書込保留・ops 劣化を無視せず、保留中は保存を強制しない。
- **テスト**: 各停止境界、両側の保存・受領成否、先書き票のみ・片側保存のみ・複数品の部分成功、再起動後の保留。二重の副作用や誤成功がないことと保全証跡を確認し、一般的な消失ゼロを主張しない。

### 8.3 Lane B（fugu-cooking / LCO01）

- **DurabilityJournal**: 既存行を維持し、`OP_BEGIN`/`OP_PROCESSING`/`OP_CONFIRMED`/`OP_DENIED`/`OP_UNKNOWN` 等を段階別に追加する候補。現行互換の版・UTF-8のcodecと厳格な状態規則を着工前に確定。旧読込／ダウングレードで未知行が圧縮消去されない証拠がなければ追加行を有効化しない。§3.2の限定追記は既存効果の後収束のみで、これら新規操作行・補償・送出許可の根拠に転用しない。 新OP有効化後の圧縮は、未確定・確定・補償およびキー非再使用の証拠が後継表現でも等価に残ると証明するまで禁止する。
- **処理順序**:
  - 有料生成はクォータ、課金、生成、配付、適格な返金を段階別に記録。各送出前に書込可能性・同一opと世代を確認して §8.1 を満たす。課金成功だけでは再生成や返金へ進まない。配送の有無や結果が不明なまま返金しない。
  - 配送とオンライン購入直配布は単位別のopを先に保存。既存の手交前PDCは意図のみ。実手渡しと受領側の耐久確定を同一op・品目・数量で確認した後に進捗と完了を保存・読戻し。手渡し後の保存失敗、片側の票、部分手渡し、課金不明は保留し、再配布・推測返金・成功表示なし。
  - `CookingEconomy`: 凍結時は既存の安全な読取を除き副作用を拒否。返金は§8.1の別子処理かつ適格条件に限り、同じキーで照合のみ。不明と未送出の確証を混同せず、送出済み／不明な返金を再発行しない。
  - `CookingDatabase`: ジャーナル行の永続化結果を呼出元に伝播（boolean 維持）。不完全・凍結・ops 劣化では圧縮・削除・確定を行わず、再起動後も凍結を維持。
- **テスト**: 課金・生成・配送・返金、先書き票だけ・手交後の確定失敗・片側保存・返金不明を別ケース化。旧版フィクスチャでは合法な進捗／完了行反復、不正な重複、旧読込での未知行保全・圧縮停止を分け、未確定・確定・補償・キー非再使用の根拠を確認。受付・照会だけで成功・補償を出さず、自動再課金・再配布・再送金なし。

### 8.4 Lane C（fugu-raid / CB210）

- **RaidEntryBillingService**: 既存請求WAL（`raid-entry-billing-journal.tsv`、固定charge/refund key）の状態を拡張する候補。着工前に§8.1の共通状態とWAL状態を同一親op・参加者・段階で対応づけて固定する。`ENTERING`は意図、単独では送出不可。実引渡し前に当該段階の耐久 `PROCESSING`、後に実移動・統計・WALの確定を照合して親opを確定する。`ENTERED`単独では成功通知不可。
  - 全ての `persistLocked` の戻り値を確認し、失敗時は `journalDegraded` にして成功通知・後続副作用へ進まない。遷移を永続化できない場合は状態を進めない。
  - 参加者ごとの非集計の意図を `ENTERING` として先に記録。無料も入場opは必要だが請求・返金なし。受付、キュー、Future投入は成功証拠ではない。run・参加者・試行op・移動先・現世代に対応する実効移動を確認し、統計とWALの `ENTERED` の両方を耐久確定した後だけ、該当者に成功通知。期限、不在、一部参加者の成功や遅着結果では他の者の入場有無を確定しない。
  - `ENTERING`/`UNKNOWN` は不在だけで返金認定しない。既存の `COMMITTED` も未入場・未提供と同じ請求の確定を権威ある記録で確認し、§8.1の補償opを経た場合だけ返金。`REFUND_PENDING` は未送出確定と送出不明を区別する。
  - `RaidRunService` の start/startParty/join は受付・ビルド完了・送出直前・復帰時に統計・決済の現世代と参加者ごとの前提を確認。世代変更や停止時は進めない。既存の確定請求は未入場の証明が揃い§8.1を満たす場合だけ補償候補とする。
  - `RaidHubPanelProvider` の join は非同期完了前の「成功」を返さず「受付/処理中」とし、確定結果のみ成功表示。`RaidCompanionBridge` は確定時のみ画面を閉じる（既存維持）。`RaidCommand` の resetcd 等は保存結果が成功の場合のみ成功返答。
- **RaidStatsStore**: 成否付き内部境界を使い、テレポート前は非集計の意図・予約のみ。統計／CDは実効果確認後に同じopで確定し、決済WALとの不一致は保留。片側保存・切断・参加者一部成功では再記録／再移動しない。既存の部分不採用時の保全後保存は通常の互換保存であり、欠けた参加者の請求／統計確定の証拠ではない。公開互換とWAL保留を維持。
- **テスト**: 有料／無料、実移動なし、実移動＋統計のみ、実移動＋WALのみ、両確定、古い試行の遅着を別ケースにする。期限・切断・再起動・個々の結果も別に確認。成功通知は当該者の実移動・双方の耐久確定と§8.1の親op確定後。返金送出は未提供と既存補償契約の権威証跡、別補償opの耐久PROCESSING、実引渡しの直列境界が必要。返金済み通知は補償opのCONFIRMED後。B-230正常系も回帰確認。

### 8.5 Lane D（fugu-player-ux / UX04 + PET04）

#### UX04: DeathEscrowStore・DeathKeep・バッグ連携

- **追加ファイル**: 新規 `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathEscrowOperationJournal.java`（追記型・fsync・厳格読込・破損時 `opsDegraded`・非上書き保全コピー。ジャーナルは `death-escrow.yml` と同じフォルダの `death-escrow-ops.tsv`）。新規テスト `DeathKeepLifecycleTest.java`。
- **DeathEscrowStore**: `loadBlocked`・ops劣化・保留を判定。公開 `void saveSync()/saveAsync()` の署名は維持し、別名の結果付き内部境界へ委譲。承認済みの呼出元で失敗を扱い、内部境界は例外を握り潰さない。保存失敗・世代変化・途中例外では対応opを `UNKNOWN` として依存操作（create/closeAfterPaid/dropAllAndClose/finalizeEscrow/dropItems/expireSweep）と保存を拒否。書けない場合も§8.1の耐久保留根拠を保全。読取表示は未確定OPENを除いた既存の正規OPENに限る。
- **死亡時（DeathKeepListener）**: 拒否時はエスクローによる対象品除去・keepInventory変更・既存OPEN変更なし、§7.2の独立経路は維持。`PREPARED` はジャーナル内のみ、`death-escrow.yml` のOPEN/CLOSED形式は変更しない。起動時も保留を先に適用する。死亡処理から保管への所有移転、実効結果と親opの耐久 `CONFIRMED` を同op・世代で確認し、バッグ含有時は追加で両台帳の保護を照合する。確認前のOPENは一覧・決済・回収・期限処理から隔離。既存の非紐付き正規OPENは変更せず、証拠不足・ジャーナル不全なら公開・解放しない。
- **支払・受取・閉鎖（DeathKeepService/GuiListener/Gui/Command）**:
  - `beginPay`: 両台帳と現世代、OPENの版および選択品を固定し、課金子opを§8.1で一回送出。復帰後の不一致は配付しない。課金証拠だけで返金せず、対価が未配付と確定した場合に限り明示手順の補償候補。
  - 補償opの確定後にのみ返金通知。結果不明は保留し、確定前のEXPIRED・閉鎖を成功としない。
  - 配付は実効移動・受領側の確定・対応エスクロー閉鎖を照合後に確定。先書きPDC／片側保存だけでは確定しない。不明は隔離し、自動再配付・返金なし。
  - `closeAfterPaid`/`dropAllAndClose`/`dropItems`/`expireSweep` は op 化し、ドロップ生成と保存の順序・結果を確認。保存失敗・ドロップ途中失敗は `UNKNOWN` 保留、成功通知は `CONFIRMED` 後。閉鎖ボタンの「ドロップしました」も確定後。`expireSweep` は遮断/保留時に何もしない。
   - GUI/Commandは既存の正規OPENの読取専用表示、操作不可・保留の案内を維持する。未確定OPENの内容は一覧に載せず、案内は成功を意味しない。
- **バッグ連携（BagSoftDep）**: §8.2の結果付き能力を両世代・同一opで確認。未接続／未適用／結果不明を分離する。複数バッグ等の途中失敗は親opの保留と各段階の確定証拠を保全し、結果不明で自動解除・再試行しない。既存の公開契約は置換しない。
- **テスト**: 事前拒否時にエスクローによる対象品除去・keepInventory変更・既存OPEN変更なし。座標・既存残滓の複合ケース、バッグなし／ありを分ける。片側保存・部分付与・古い世代・補償不明を確認。PREPAREDと未確定OPENは再起動後も回収・請求・期限処理不可。

#### PET04: PetRegistryStore・PetRpgService・Pet系呼出元

- **追加ファイル**: 新規 `fugu-player-ux/src/main/java/dev/fugu/playerux/PetOperationJournal.java`（`pets.yml` と同じフォルダの `pet-ops.tsv`、追記型・fsync・厳格読込・破損時 `opsDegraded`・非上書き保全コピー）。新規テスト `PetOperationLifecycleTest.java`。
- **PetRegistryStore**: 未初期化・劣化・結果不明は依存書込を停止。公開 `void saveSync()/saveAsync()` の署名は維持し、別名の結果付き内部境界へ委譲。承認済みの効果呼出元は結果付き経路を使い、現在値や予約は成功の根拠にしない。
- **操作別順序（PetRpgService と全呼出元）**:
   - 共通: 台帳書込可能・初期化済み・世代一致を確認し、`OP_BEGIN` を耐久化・読戻し。効果ごとに耐久 `OP_PROCESSING` を保存・読戻しし、§8.1の直列境界で実引渡しする。各効果および必要な全正本の耐久確定を同じopで照合後に `OP_CONFIRMED` を保存し、その後だけ成功通知・再描画。保存失敗・例外・世代変化・停止は§8.1の `UNKNOWN` 保留（自動再実行・再付与・自動返金なし）。非同期復帰でもop・段階・世代・前提を再確認。
   - 契約調教: 道具消費・空容器返却/ドロップ・PDC・実体属性・登録を段階別に照合。全段階の効果未発生が権威証跡で立証できる場合だけ親opを `DENIED` とする。道具未消費だけでは不可。一部実効または結果不明では確定事実を残して照合・保留。
  - 覚醒・系統切替・アクセ購入: 別の請求、アイテム消費・台帳確定を同一親opで照合。確定請求だけでは返金しない。不明な請求・付与・補償を再実行せず、世代不一致なら後段を進めない。
  - おやつ/なでる/成長/名前/アーカイブ/行動・座り・呼寄・抱っこ・リュック・降車: 変異と外部副作用の前に `OP_BEGIN`/`OP_PROCESSING`、保存結果確認後 `OP_CONFIRMED`。おやつは所持品消費の前に意図を永続化し、消費後保存失敗は `UNKNOWN` 保留。保存は確定が必要な操作は同期確定結果、非同期保存はコールバックで世代・op を再確認してから `CONFIRMED`・通知（`saveAsync` の fire-and-forget 成功扱いを廃止）。
  - 蘇生: spawn・PDC・装備・魂切替は別段階で確定と不明を分ける。spawn前の失敗でも、それまでの課金・消費・変異を含む全効果の未発生が立証されたときだけ `DENIED`。発生した／不明な段階は照合または保留。再spawn、旧レコード自動復元、確定前通知は不可。
  - 魂装備回収・手放し・死亡保護: 先行保存は非公開の準備行のみ。実効受領・ドロップ／PDCの結果を正本で照合するまでは既存の魂や保持台帳を閉鎖・消去せず、新規準備行の回収・再配付を禁止。結果不明は保留。着手前に拒否する場合は元の死亡処理を変えない。実効境界が証明できない場合は有効化保留。
  - `PetVisualService` のリュック等の PDC 変更は遮断・保留時に PDC だけ変えない（台帳と PDC を乖離させない）。`PetCompanionBridge`・`PetHubGui`・`PetCommand`・`PetGearListener` の通知は `CONFIRMED` 後のみ、遮断/保留/未初期化は拒否・保留表示。管理コマンドも同じく保存結果を確認して成功表示。
  - `FuguPlayerUxPlugin` の起動/停止・定期処理: 未初期化・ops 劣化・保留時は警告し、保存を強制しない。既存の遅延処理（`tickRpg`、自動降車・復帰、リュック復旧等）も冒頭で台帳書込可能・初期化・op 状態を再確認し、遮断/保留なら副作用をしない。
  - 台帳に依存しない既存操作（一般移動・チャット・非ペット機能）は変更しない。
- **テスト**: 未初期化/未接続/ops 劣化/保留で全操作が副作用前に拒否。各非同期操作（覚醒・切替・アクセ購入・蘇生・おやつ・死亡処理等）で受付後/送出直前/外部副作用後かつ永続確定前/非同期復帰後の境界を注入し、副作用カウンタ（課金・返金・アイテム消費/付与・PDC・通知）と再起動後の台帳/op ジャーナルを検証。課金不明で再課金なし、返金不明で「返金済み」なし、配付/付与後保存失敗で再付与なし。PDC 先書き孤児の `UNKNOWN` 保持、既存 OPEN/魂レコードの自動変更なし。

### 8.6 個別パス台帳（§8 追加・整理）

以下は承認候補。§7.5・§8.6の既存/WIP/新規を区別し、正確な相対パスを着工前の個別台帳で確定する。B-251・B-257・B-272等との重複申告は着工前と統合直前に相手レーンの現HEAD・差分・所有者で照合し、影響テストを統合候補で再確認する。

- **Lane A**: §7.5の既存に加え `BagQueryService.java`（互換を維持する結果付き入口候補）、`BagInstance.java`、`BagHoldingsReporter.java`、`FuguBagsPlugin.java`、`BagWriteGuard.java`（WIP申告）。新規 `BagOperationJournal.java`。テスト候補は `BagStorePreservationTest.java`・`BagOperationLifecycleTest.java`。
- **Lane B（fugu-cooking）**: 既存: `FuguCookingPlugin.java`、`ai/AiRecipeService.java`、`db/CookingDatabase.java`、`db/DurabilityJournal.java`、`economy/CookingEconomy.java`。台帳追加: `gui/CookingGui.java`、`companion/CookingCompanionBridge.java`（オンライン購入直配布の op 化）。テスト: `db/DurabilityJournalPreservationTest.java`（新規・既存 WIP）、`economy/CookingEconomyTest.java`、`ai/CookingAiAndServiceTest.java`、`db/CookingDatabaseTest.java`、`PatrolRegressionTest.java`（既存 WIP）。
- **Lane C（fugu-raid）**: 既存: `RaidStatsStore.java`、`RaidEntryBillingService.java`、`RaidRunService.java`、`RaidCommand.java`、`RaidCompanionBridge.java`。台帳追加: `RaidHubPanelProvider.java`（既存 WIP）。テスト: `RaidStatsStoreTest.java`、`RaidEntryBillingTest.java`（既存 WIP）。
- **Lane D1（UX04）**: 既存: `DeathEscrowStore.java`、`DeathEscrow.java`、`BagSoftDep.java`、`DeathKeepListener.java`、`DeathKeepService.java`、`DeathKeepGui.java`、`DeathKeepGuiListener.java`、`DeathKeepCommand.java`。台帳追加: `FuguPlayerUxPlugin.java` は D2 が担当（D1 は原則触らない。必要な配線は D2 指示に含める）。新規: `DeathEscrowOperationJournal.java`。テスト: `DeathEscrowCallerGuardTest.java`（新規・既存 WIP）、`PlayerUxStorePreservationTest.java`（新規・既存 WIP）、`DeathKeepLifecycleTest.java`（新規）。
- **Lane D2（PET04）**: 既存: `PetRegistryStore.java`、`PetRpgService.java`、`PetGearListener.java`、`PetGearGui.java`、`PetHubGui.java`、`PetInteractListener.java`、`PetCommand.java`、`PetVisualService.java`、`FuguPlayerUxPlugin.java`。台帳追加: `PetCompanionBridge.java`（既存 WIP）、`PetGearStore.java`（必要な場合のみ PDC 受領票/順序調整）。新規: `PetOperationJournal.java`。テスト: `PetRegistryCallerGuardTest.java`（新規・既存 WIP）、`PetRegistryStoreTest.java`（既存 WIP）、`PetOperationLifecycleTest.java`（新規）。
- ここにないファイル・パス改称・正常形式変更・新規ライブラリは無許可。候補であっても個別パス、WIP所有、互換性と検証範囲の別承認が必要。`distribution/`、STATUS/NEXT-CONTEXT、本番・秘密・人OP名は対象外。

### 8.7 必須合成試験（§7.3・§7.4 対応）

各レーンの単体テストに以下を直接追加し、副作用カウンタ・op ジャーナル・再起動後の台帳で検証する。

1. **境界別の世代失効**: 操作の (a) 受付後、(b) 外部副作用の送出直前、(c) 外部副作用の実行後かつ永続確定前、(d) 非同期復帰後 の各時点で、世代変化・遮断・停止・再起動を注入。重複実行・自動再送・誤った成功通知・二重課金/二重付与/二重返金がないこと。`UNKNOWN` は再起動後も保持され自動再実行されないこと。
2. **操作ジャーナルと公開前ゲート（全レーン）**: 破損・短い読取・強制/読戻し失敗・並行writer・既設または来歴不明の欠落・新規作成/世代切替途中・正本との不一致・UNKNOWN保存不能を分ける。起動時に全保留適用より先に依存する利用者操作・定期処理・旧キューが開始されず、空の再作成・部分公開・自動再実行をしないこと。真正初回と安全な診断は区別。圧縮・旧読込時も最後の耐久意図・保留を失わない。
3. **死亡保管・バッグ横断**: 事前拒否でエスクローによる対象品除去・keepInventory変更・既存OPEN変更なし。独立機能のみの対照と一致し、バッグなし／ありを区別する。片側OPENと通常ドロップの共存、両側保存後かつ親CONFIRMED前の中断、起動順、ジャーナル不全、部分移動・先書き票を別に検証。未確定OPENは一覧・回収・課金・期限処理から隔離。
4. **ペット台帳**: 未初期化・未接続・ops 劣化・保留で手動操作・定期処理・死亡処理・非同期決済復帰が副作用前に止まること。片側ずつの台帳劣化、既存保持物、再読込、支払後の世代失効を区別し、請求・アイテム除去/二重交付・記録・通知の副作用を一件ずつ確認。
5. 各レーンで段階別の効果（送出・受理・台帳確定・補償送出・補償確定・通知）を分離。正常系・互換・統合候補の回帰を維持し、未実施／結果不明はPASSとしない。

### 8.8 完了条件・監査

- 承認済み版・個別パスで着工後に合成単体試験と独立静的パトロールを実施。別承認のライブ枠は代表正常系回帰に限る。同じ統合候補の証跡と未確認範囲を照合してから統合・CLOSEDを別決裁する。変更後は再照合し、未実施の検証をPASS扱いしない。
- 着工前に計画書・設計メモの両方の版・SHAに紐づくDot判定を確認し、更新時は両方を再提出する。判定は着工・個別差分・統合・CLOSEDの承認を代替しない。
- ライブ検証・実クライアント検証・本番は従来どおり別承認。

---

## 9. 実装・検証追記（2026-12-19・受付e292afeb改訂版準拠）

本書 §2・§3・§7・§8 の正本仕様は変更しない。実装と検証の結果だけを追記する（着工・統合・CLOSED・ライブ枠・本番の承認ではない）。

- **実装整合**: §8.1共通（親子op・段階キー、ACCEPTED→PROCESSING→CONFIRMED/DENIED/UNKNOWN非終端、COMPENSATED全段階解決、単一writer/force＋実バイト読戻し、UNKNOWN保存不能時の保留根拠、全レーン起動・公開前ゲート、実引渡しと停止/世代失効の直列化）、§8.2公開void保存API維持＋結果付き別名入口・両側実効結果照合・行商購入preflight/確定返金・消滅時SPI結果消費、§8.3料理の合法反復/不正重複区別・限定追記範囲・`CookingOperationJournal` 非圧縮と証拠保持、§8.4 WAL状態対応（ENTERING意図→dispatch PROCESSING field18→実teleport→ENTERED＋stats→親確定）・非入場証明・補償op CONFIRMED前通知禁止・FuguRaidPlugin公開前ゲート、§8.5 PREPARED journal-only/yml OPEN-CLOSED固定・CLOSED全行検証・独立処理維持・契約調教段階別子op（容器返却含む）・蘇生段階分離、を実装済み。
- **検証**: 8モジュールを `--rerun-tasks` で全実行し 2,387 tests（failures 0 / errors 0 / skipped 12）PASS（全8 `:test` 実行・UP-TO-DATEなし）。実行ID `2e7a-final-1` でHEAD・コード/テスト候補＋ビルド設定の実行前後manifest SHA（不変確認）・バイト列パッチSHA・ログSHA・全8モジュール元XML（`test-results-2e7a-final-1`へコピー、259ファイルハッシュ）・合計/各モジュール件数>0検証・提出文書SHA・Core証拠ソースSHAを `bundle-2e7a-final-1.txt` に束縛。skip 12件は headless ItemStack / ItemStack codec unavailable の Assumption で合格に含めず、内訳は `docs/audits/2026-12-19-B-271-evidence/skip-breakdown.txt`。差分一覧・各ファイルSHA-256は `docs/audits/2026-12-19-B-271-evidence/diff-manifest.txt`、§8.7必須ケース対応は `docs/audits/2026-12-19-B-271-evidence/mandatory-cases.md`。独立パトロール4体（Ember×3＋Savant×1）P0=0/P1=0（受付28c98678・e0986325・c2181385・244d64ef・2e7a8185の各対応後の個別・横断パトロールとP2/P3追加修正後の再確認を実施）。証跡: `docs/audits/2026-12-19-B-271-verification.md`、`docs/audits/2026-12-19-B-271-evidence/unit-tests-2e7a-final-1.log`、`docs/audits/2026-12-19-B-271-evidence/bundle-2e7a-final-1.txt`、`docs/audits/2026-12-19-B-271-evidence/test-results-2e7a-final-1/`、`docs/audits/2026-12-19-B-271-evidence/{diff-manifest.txt,skip-breakdown.txt,mandatory-cases.md}`、`docs/audits/2026-12-19-B-271-patrol-2e7a-{cooking-marker,feast,pet,integration,recheck}.md`（過去分は検証記録§3参照）。
- **受付28c98678 P1対応**: 料理はパス由来識別子・外部コマンドを撤去し、Windows OS guardハンドル（CreateFileW DELETE非共有＋GetFileInformationByHandleのハンドル拘束ID、Arena.ofShared、閉時CloseHandle/解放）を書込み前・書込みチャネルopen後・書込み後に再検証。guard保持中はOSがrename/delete/replaceを拒否。非対応/失敗はfail-closedで、事前拒否（書込未呼出）のみ追記0、書込開始後の失敗は媒体状態未確定として保全・degrade。ペットはアダプター能力`serializedHandoffProven`（本番false）を導入し、未証明アダプターでは有料操作（覚醒/有料切替/アクセ購入）を入口拒否、旧互換chargeAsync・補償返金も投稿0/UNKNOWN保持、再実行・推測補償なし。証明済みテストfakeで既存境界順序テスト維持。
- **受付e0986325 P1対応**: ①料理は別probeを廃止し、単一の実書込ハンドル（CreateFileW GENERIC_READ|WRITE, DELETE非共有, OPEN_EXISTING=既存/CREATE_NEW=真正初回）でGetFileInformationByHandle（volume@28/fileIndex@44,48）・GetFileSizeEx・SetFilePointerEx（値渡し）・ReadFile・WriteFile・FlushFileBuffers・読戻しを実施。journal本体のFileChannel/Files.readAllBytesを全廃し、.lock/.exists markerは別処理として区別。書込み前/後とも同一ハンドルidentityを再読照合し、事前拒否（書込未呼出）のみ追記0、書込開始後のwrite/flush/readback失敗は媒体状態未確定として保全・degrade。別スレッドappendテスト追加。②FuguCookingPluginはblockedでも早期returnせず通常料理機能を公開し起動時返金リトライのみ抑止。DailyCookingRequestServiceはclaim入口・再開行・予約前・refund requery/reward post前・DEFINITIVE巻戻し前・seed直接交付・refundThenFinish/refundAfterDisable前にゲートし、blocked中は課金/消費/返金/報酬/配送/行変更を0に拒否（返金はREFUND_PENDING保持）。③ペットは実FuguCore＋実SingleWriterSqliteEngineのテストでCurrencyCore.postSinkChargeAsync/postSourceRewardAsyncがwriter遮断中でも戻り（同期enqueue）、future cancel後もCOMMIT、queue full即時QUEUE_FULL fail-closedを立証。本番EconomyClient(JavaPlugin)はPRODUCTION_SERIALIZED_HANDOFF_PROVEN=trueかつrequireProvenCoreAdapter=trueで、入口・DISPATCH_BOUNDARY内の両方で実登録CurrencyServiceが完全一致`dev.fugu.core.currency.CurrencyCore`であることを確認し、不一致は投稿0で拒否（2引数/6引数/7引数seamはfalse維持）。chargeAsyncは境界内裁定共有のゲート経路へ委譲、FuguPlayerUxPluginの有料OFF起動警告を削除。
- **受付c2181385 P1/指摘対応（履歴・pending `.tmp`方式は受付244d64efで永久`.exists` marker書換方式へ変更）**: ①料理は書込み前に耐久pending境界`cooking-durability-ops.tsv.tmp`（固定形式、CREATE_NEW/force/読戻し、個人情報なし）を作成し、同一実ハンドルwrite/flush/読戻し/marker/identity確認後のみpending削除→メモリ反映。書込開始後の失敗はpendingを残して保全コピー＋degrade（自動再追記/切捨て/空再作成なし）、起動時load/initialize/adopt/backfill/runtimeIntegrityはpending検知で内容不採用の`unconfirmed-tail` degrade、原本・末尾・pending不変。closeはpendingを消さない。旧DurabilityJournalには一般化しない（初回判定の履歴痕跡として旧`.compact.tmp`を検出するよう修正）。②FeastDisplayManagerは遮断中、start()の孤立除去/DB行削除/可視化同期/周期タスク開始、tick/onEntitiesLoad/変更操作/stopワールド掃除を停止し、deleteFeast false戻り値時はeat/reclaim/clear/visual更新の副作用前に中断。CookingDatabase.deleteFeastは遮断中DELETEせずfalse。非宴会の通常料理は継続。③本番EconomyClientはCurrencyService登録元がFuguCore/FuguCorePlugin/CurrencyCore(final)/同一classloaderを実行時検証しActiveEco.provenCoreRegistrationに保持。supports・入口・DISPATCH_BOUNDARY内権威再検査の全経路で登録検証true＋実クラス一致を要求、不一致は投稿0。候補版証拠SHAはbundle/manifestに記録。④実行ID束縛bundle（HEAD・前後候補manifest SHA・ログSHA・8モジュールXML集計・提出文書SHA・Core証拠ソースSHA）を`run-bound-tests.ps1`で生成。
- **受付244d64ef 指摘対応**: ①料理はappendごとの`.tmp`作成/削除・親ディレクトリ同期依存を全廃し、永久`.exists` marker内容を`WRITE+TRUNCATE_EXISTING`でpending形式（`PREFIX\tPENDING1\t<token|->\t<expectedSize>\t<len>\t<lineSha>`）へ上書き→force(true)→読戻し→同一実ハンドルwrite/flush/readback/pending完全一致/identity→通常marker復元→force/読戻し→メモリ反映。書込み前pending失敗は書込み0、書込開始後失敗はmarker pending残存＋保全コピー＋degrade、通常復元失敗はfalse・未反映・pending残存、closeはmarker不変。`FileStateLookup`の厳格tri-state（NoSuchFileExceptionのみABSENT、権限/I/O不明は`file-state-unknown`で書込み0・backfill/初期化なし）、pending marker/旧`.tmp`は`unconfirmed-tail`で不採用・同一ハンドル保全。旧DurabilityJournal不触。②宴会は段階別操作ジャーナル（親＋DB/HANDOFF子op）、破壊的DB段前のowner-only復旧スナップショット（row全フィールド＋復元品bytes、CREATE_NEW/force/読戻し/再利用/異内容拒否）、`synchronized(ops)`内のlifecycle+generation再確認とDB呼出しなし引渡し（事前解決、もてなしDB/通知は親CONFIRMED後ロック外）、片側UNKNOWN保留・自動再付与/修復なし、再起動時held feast保持・除去/同期/操作拒否、保留収集失敗fail-closed。③ペットは`CurrencyService.serializedHandoffProofVersion()` default null、`CurrencyCore`が固定版`fugu-core-single-writer-enqueue-v1`を返し、EconomyClientは本番登録元(FuguCore/FuguCorePlugin)・実クラスCurrencyCore・同一classloader・固定版トークンを要求、`DISPATCH_BOUNDARY`内で現登録を再解決して同一インスタンスへ引渡し（差し替え/未証明は投稿0・固定ログ）。候補ソースSHAは有効化承認に用いない。④実行ID束縛bundleは候補manifest（コード/テスト＋ビルド設定）、バイト列パッチSHA、ログSHA、全8モジュール元XMLコピーとハッシュ、提出文書SHA、Core証拠ソースSHAを記録し、各XMLディレクトリ存在・件数>0・合計>0を検証。
- **受付2e7a8185 P1対応**: ①料理はmarker復元を`.next`ファイルへCREATE_NEW/force/読戻し後`ATOMIC_MOVE`置換へ変更（失敗時pending残存・`.next`非削除・false/degrade、非原子フォールバックなし）、`.next` tri-state検知、現行世代`OP_INIT` marker欠落=`marker-missing-current`隔離/no-backfill、旧pre-markerのみlegacy backfill。②宴会はDB段SQLExceptionを親子UNKNOWN保持（明示falseのみDENIED）、eat残りあり減算前にも前像＋期待後rowスナップショット、削除系はDELETED、row.id/player/itemKey/期待後像一致検証とUTF-8 REPORT化。③ペットはCurrency/Control同一Pluginインスタンス・classloader・Core由来control provider・非空version・status前後再取得一致検証をprovenCoreRegistrationへ反映し、DISPATCH_BOUNDARY内で検証済み同一インスタンスへ直接投稿。契約トークン/ソースSHAとロード済みJAR版は別条件と明記。
- **追加承認の一次記録（§8.6候補外・個別パス）**: OpenCodeセッション `ses_d7440dce5ffezgR7753Igm09mv` の質問ツール応答を直接照合。①2026-12-19 14:32:50 JST（回答 14:33:54）`msg_28cc92fc3001MA7a0yGLQvVvZT`「承認して変更する（推奨）」: `VillagerPurchaseService.java`・villager `BagSoftDep.java`・`VanishingCurseListener.java`・必要なら`BagCurseSpi.java`（default追加）・関連テスト（`B271BagPurchasePreflightTest` / `B271VanishingBagPreservationTest`）。②2026-12-19 14:40:33 JST（回答 15:27:25）`msg_28cd0be7c001TtI0FU2XgCxaAp`「承認して変更する（推奨）」: `FuguRaidPlugin.java`（質問文の列挙はこの1本）。③2026-12-19 16:52:59 JST（回答 16:53:05）`msg_28d4987da001612JXdmyJcfif4`「承認して変更する（推奨）」: `EconomyClient.java`・`EconomyClientTest.java`（必要なら台帳内の`PetRpgService.java` / `FuguPlayerUxPlugin.java`）。④2026-12-19 19:44:42 JST `msg_28de74ee20018YaE2w8qF0dYA9`「5ファイルすべて承認（推奨）」: 新規`CookingOperationJournal.java`・新規`CookingOperationJournalTest.java`・新規`RaidPublicationGateTest.java`・既存`RaidHubPanelProviderTest.java`追記・既存`PetBackAccessoryTest.java`追記。⑤2026-12-19 20:01:09 JST `msg_28df662aa001FyNurW6fTB04f5`: `fugu-core-paper/src/test/java/dev/fugu/core/CurrencyCoreAsyncPostingTest.java`へのテスト追記（本体変更なし）を承認、`DailyCookingRequestService.java`＋`B262DailyRequestServiceTest.java`のライフサイクルゲート追加を承認。⑥2026-12-19 20:54:13 JST `msg_28e26cfae00175wPLPnoBgMwfS`「変更を承認（推奨）」: `fugu-cooking/src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java`への遮断ゲート追加を承認。⑦2026-12-19 21:37:29 JST `msg_28e4e0fdb001KzNmW2PSq3rwdi`: 宴会の操作ジャーナル整合性実装を承認、`fugu-core-api/src/main/java/dev/fugu/api/currency/CurrencyService.java`と`fugu-core-paper/src/main/java/dev/fugu/core/currency/CurrencyCore.java`への能力版トークン追加を承認。**呼出元拡張の範囲判断**（2026-12-19 10:55:58 JST `msg_28c032bba001y5ayey7q8hWNK6`「全5件の呼出元まで今すぐ拡張」）は個別パス承認として流用せず、上記個別パス記録と分離した。**変更要否のユーザー判断**（2026-12-19 19:55:37 JST `msg_28df129f0001oFiLzA5vqg9824`）: 料理P1「実書込ハンドル拘束で実装（推奨）」、料理プラグイン「依存操作のみ停止へ変更」、ペット本番制限「OFFを承認しない」。これらは個別パス変更・方針の承認であり、着工・統合・CLOSED・ライブ・本番は別承認。詳細は計画書「実装・検証追記」と検証記録 §5。
- **未確認・残件の扱い**: 隔離ライブ枠での代表 Raid 正常系2回連続は未実施（別承認）。実描画・実機破損状態再現は未確認。Raid field18の一部は単体テスト確認済みだが、field19は対応する個別証拠が照合できるまで未確認とし当該依存経路を確認済み扱いしない。Bag pickupの実ItemStack読戻し、死亡保管RECOVの本番codec・イベント結合・journal負例は、単体テストで確認できた範囲（RECOV保存・読取・publish直前のkind/escrowId/世代/hash/メタの読取確認、headless経路の負例）と、未実施の実機・実コーデック・本番結合確認を区別し、権威確認まで軽微確定扱いしない。旧DurabilityJournalはFileChannel/パス読戻し実装のままで、新OPジャーナルの同一実ハンドル保証・pending境界を一般化せず旧経路依存は未検証扱い。**ロード済みCore JAR同一版は未証明**であり、ソースSHA・契約トークンをロード済みJAR同一版の承認として扱わず、JAR同一版・運用・統合・配備の承認は別途保留。その他P3は検証記録 §7 に明記。ペット本番制限についてのユーザー方針記録は恒久OFF承認ではなく、運用・統合は別途保留。

---

## 10. 受付65da006d 保留＋フレッシュ再監査 P0/P1 修正（2026-12-20・実装・独立パトロール・最終束縛完了）

本書 §2・§3・§7・§8 の正本仕様は変更しない。受付65da006dの保留4点と、直前実装に対するフレッシュ再監査で確認したP0/P1/P2の修正実装・検証を追記する（着工・統合・CLOSED・ライブ・本番の承認ではない）。

### 10.1 実装修正
- **料理marker旧移行**: 既存ジャーナルでmarkerが確実にABSENTの場合は`OP_INIT`あり（`marker-missing-current`）/旧pre-marker（`marker-missing-legacy`）とも内容を採用せず、markerを作成・backfillせずdegradeし原本不変。真正初回のみ`initializeDurably`がjournal+INIT+markerを作成。adoptPristineも同様。
- **宴会回復スナップショット**: 新規ファイルは`CREATE_NEW`＋NOFOLLOWで作成し、内容書込み前にPOSIX `rw-------`/ACL owner-only実効権限を設定・読戻し検証（両view併存時は両方を実測）。同一内容再利用も読取り前にstrict再締め直し・実効権限証明必須。不明/検証不能は保存失敗でDB変更・handoffなし。保持CREATE_NEWチャネルで書き込み、NOFOLLOW identity確認を追加。
- **AI有料生成**: `.exceptionally`は`persistPendingRefund`を書かずpendingAiCharge＋UNKNOWN保持。`CONFIRM_FAILED`時はGENERATEもUNKNOWN化。pendingAiChargeの返金は同一chargeKeyにGENERATE `DENIED/AI_FAILED`の権威証明がある場合のみ。未知系pending_refundsの自動再送を防御。Companionの同期例外はoperation UNKNOWN化、配送キューDB失敗はDurabilityJournalフォールバック＋operationIdログ。
- **Bags/村人/消滅**: GUI取出しは空き枠へ事前cap/満杯DENIED、`grantBag`は満杯を登録・journal前に拒否。pickupは候補なし/容量0でjournal/save0、UNKNOWNはイベントキャンセルで二重拾得防止。`BagOperationJournal` marker欠落はno-backfill/no-adopt、厳格tri-state、`BagSnapshot`はforce後ATOMIC_MOVE。Villagerは例外/null/未知コードをUNKNOWNとして予約・材料・inFlightを保持し、返金は固定鍵＋`refundWithConfirmation`のCONFIRMED時のみ完了表示。Vanishingコンテナは未確定バッグ本体とresidueのみ保持し他は消去。
- **Raid**: ジャーナルの既知size/SHA/prefix検証、確立後CREATEなし追記、初回のみCREATE_NEW＋排他作成、runtime削除/truncate/置換拒否、`#probe`自動解除廃止、malformedは検証済みbackup必須で自動再開なし、backup前後/copyのsize/SHA/バイト検証、compaction後読戻し完全一致、`.tmp`非上書き。起動欠落はstats行/劣化/`.corrupt-*`/`.tmp`痕跡で空作成せず厳格tri-state。CoreBridge送信後例外/nullはOUTCOME_UNKNOWN。公開ゲート閉でも安全なjoin救済（帰還/アイテム除去/残滓配送）を維持。Stats読戻し不一致はUNKNOWN_AFTER_REPLACEでhold。
- **EconomyClient/Pet/死亡保管**: `ChargeOutcome {CHARGED, EXPLICIT_REJECTED, UNKNOWN}`を追加し、Pet用`chargeSinkHandoffOutcomeAsync`（strict同一世代+serialized proof）とDeathKeep用`chargeSinkOutcomeAsync`（旧互換activeEconomy）を分離。旧`activeEconomy`/balance/legacy charge/4引数refund/activeControlContext/`chargeAsync`互換を復元。例外/null/COMMIT不明/未知コードはUNKNOWN、明示pre-commitコードのみEXPLICIT_REJECTED。outcome経路は停止時shutdown refundなし。Pet/DeathKeepは三値結果でEXPLICITのみDENIED、UNKNOWNは親子UNKNOWN・hold・再課金/自動補償なし（残高照会による推定を廃止）、課金コールバック例外もUNKNOWN化。PetOperationJournalは既知size/SHA/prefix検証・CREATEなし追記・初回CREATE_NEW・tri-state、PetRegistryStoreは保存後読戻し一致検証。DeathEscrowOperationJournalは同runtime検証・marker欠落no-backfill・tri-state・RECOV/コピーstrict owner-only・READ+WRITEチャネル。DeathEscrowStoreは決済中sweep/dropAllスキップ、world不明時はCLOSEDにしない（closeAfterPaid含む）、OPEN隔離強化、ドロップの非空stackに対するdropper null/失敗を集計しCLOSED/CONFIRMED前に`DROP_FAILED`/`DROP_PARTIAL_FAILED`でUNKNOWN保留。DeathKeepListenerは登録先行・消滅CurseOpResult未確定で停止。

### 10.2 検証・パトロール
- 全8モジュールを`--rerun-tasks`で実行（実行ID `65da-final-2`、全8 `:test`実行・UP-TO-DATEなし）: **2,468 tests / failures 0 / errors 0 / skipped 12**（`unit-tests-65da-final-2.log`、元XML `test-results-65da-final-2/` 259本、前後候補一致、`bundle-65da-final-2.txt`にHEAD・manifest SHA・ログSHA・XMLハッシュ・提出2文書SHAを束縛）。skip 12はheadless ItemStack/codec/Registry制約によるAssumptionで合格に含めない（`skip-breakdown.txt`）。
- 独立パトロール（Ember×3＋Savant×1、読取専用・新規セッション）: Bags/村人、Raid、Cooking、UX/Pet/Economyの4レーンすべて **P0=0 / P1=0**。追加P2/P3修正後の同レーン再確認も全てP0=0/P1=0。残置P2/P3は検証記録§7に明記。
- **残置・未確認**: 既存正本のみで新操作ジャーナル/マーカー未初期化の環境は設計上opsDegraded（移行・権威照合・復帰手順は別承認・未実施）。Pet UNKNOWNの運用者向け解決コマンド/全停止の影響緩和、Feast部分ファイル残留、Raid運用者向け回復コマンド等のP2/P3は残置。隔離ライブ2回連続、実クライアント、本番、field19、実ItemStack/RECOV本番codec、ロード済みCore JAR同一版は未確認のまま。Dot判定は別途。

---

## 11. 受付f9492460 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了）

本書 §2・§3・§7・§8・§10 の正本仕様は変更しない。受付f9492460（実行ID `65da-final-2` の独立静的再監査で返却保留）の未解決点6件に対する修正実装・検証を追記する（着工・統合・CLOSED・ライブ・本番の承認ではない）。

### 11.1 実装修正
- **村人／決済結果の確定**: `VillagerPurchaseService` の全6課金経路（固定商人・ポーション・料理器具・バニラ・屋台交換・コンパニオン数量）で送信前処理と送出開始後を分離。送信前証明時のみ予約・在庫・消費材料・inFlightを解放し、送出後（`postSinkChargeAsync` 呼出し以降の同期例外・null future・登録失敗・コールバック投入失敗）はUNKNOWNとして一意取引を保留し返金・再課金・付与・解放を行わない。`chargeOutcome`/`refundOutcome`はOK＋status COMMITTEDのみ確定扱い（OK非COMMITTED/例外/null/未知はUNKNOWN、明示pre-commit5コードのみ拒否）。コンパニオン通知はOnceNotifierで二重通知・例外伝播を遮断し価格上書きを防止、返金callbackはメインスレッド限定、共通`dispatchChargeAsync`＋fake回帰テストを追加。
- **料理／既設の採用と作成の分離**: `CookingOperationJournal` から既設経路用のmarker作成を排除。`createMarkerLocked`（CREATE_NEW）は真正初回の`initializeDurably`がjournalを作成した経路のみ、既設header/INIT-only採用は`verifyMarkerLocked`（CREATE_NEWなし）で検証専用。確認後の欠落は`marker-missing-current`/`marker-missing-legacy`、UNKNOWN/検証失敗は`marker-init-failed`＋同一ハンドル保全コピー＋不採用で原本不変。
- **宴会／作成時から非公開**: `FeastDisplayManager` の新規スナップショットは、親ディレクトリのstrict owner-only権限を事前証明→`CREATE_NEW`（POSIXは作成時`rw-------`属性、ACLはowner-only親からの継承）→NOFOLLOW読取り専用測定で親・作成ファイル実効権限とidentityを内容書込み前に検証→保持チャネルへ書込み。作成後の権限締め直し依存を廃止し、検証不能/不一致/例外/symlink/競合は内容を書かずfalse（DB変更・handoffなし）。書込/force/read-back失敗は同一identity確認後サイズ無関係に削除（ACL拡散時はcleanup限定でstrict復旧→再identity→削除、差替わりは不触）、再利用はカスタムストアと本番strict強制・読戻し検証をAND、ACL非ownerの制御権限（WRITE_ACL/DELETE等）を拒否。保存先はjournal配下`feast-recovery-snapshots/`（旧パス明示読戻し互換維持）。
- **料理AI／生成の結果不明**: `CookingAiClient` に `GenerationResult`（GENERATED/NOT_GENERATED/UNKNOWN）と有料用`generateRecipeTypedAsync`を追加（旧API互換維持）。送信前条件・非2xx明示応答のみNOT_GENERATED、送信後例外・中断・timeout・transport例外/null結果・2xx解析不能・future例外/null/欠落/キャンセルはUNKNOWN。`AiRecipeService` は有料チェーンでUNKNOWNをGENERATE/charge UNKNOWN＋pendingAiCharge保持として扱い、pendingRefundを書かず返金投稿せずfallbackのみ返却。返金はGENERATE DENIED/AI_FAILEDの権威証明時のみ。
- **ペット／拒否理由表示（P2）**: `EconomyClient` に `ChargeRejectionReason`（NONE/INSUFFICIENT_FUNDS_CONFIRMED/OTHER_EXPLICIT_REJECTION/PRE_DISPATCH_REJECTION/UNKNOWN）と`ChargeResult`、`chargeSinkHandoffResultAsync`を追加（既存ChargeOutcome/outcome/boolean API互換維持）。CHARGEDはOK+COMMITTEDのみ、明示拒否のうちCoreがNSFとして返すVALIDATION_FAILEDのみ不足確定、QUEUE_FULL/STALE_CONTROL_EPOCH/IDEMPOTENCY_CONFLICT/INVALID_ARGUMENT/送信前ゲート拒否（停止・未証明・登録未成立・ゲート不成立・引数不正・プラグイン無効）は不足と断定しない。`PetRpgService` の3課金（覚醒・系統切替・アクセ購入）は不足確定時のみ不足文言、その他は一時的受付失敗の固定文言、UNKNOWNは従来どおり保留。状態遷移・再課金なし・停止後返金なしは不変。
- **テスト証跡**: `mandatory-cases.md` の旧バックフィルテスト名を現行テスト名へ更新し、最終RunIDの元XMLに存在するテストのみを合格扱いとした。

### 11.2 検証・パトロール
- 全8モジュールを`--rerun-tasks`で実行（実行ID `f949-final-1`、全8 `:test`実行・UP-TO-DATEなし）: **2,496 tests / failures 0 / errors 0 / skipped 13**（`unit-tests-f949-final-1.log`、元XML `test-results-f949-final-1/` 259本、前後候補一致、`bundle-f949-final-1.txt`にHEAD・manifest SHA・ログSHA・XMLハッシュ・提出2文書SHAを束縛）。skip 13はheadless ItemStack/codec/Registry制約によるAssumptionで合格に含めない（`skip-breakdown.txt`）。
- 独立パトロール（Ember×3＋Savant×1、読取専用・新規セッション）: 村人、料理ジャーナル/料理AI、宴会、ペット/Economyの4レーンすべて **P0=0 / P1=0**。追加P2修正後の同レーン再確認もP0=0/P1=0。最終統合パトロールは別途検証記録へ記録。
- **残置・未確認**: 既存正本のみで新ジャーナル未初期化の環境移行、Pet UNKNOWN時の解決手段/死亡時保護、Raid運用者向け回復、VillagerのError型例外捕捉・実Bukkit配線・fake骨格ミラー、Feastのプラットフォーム別ACL差、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

---

## 12. 受付e1916442 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了）

本書 §2・§3・§7・§8・§10・§11 の正本仕様は変更しない。受付e1916442（実行ID `f949-final-1` の独立静的再監査で返却保留）の条件付き指摘3点に対する修正実装・検証を追記する（着工・統合・CLOSED・ライブ・本番の承認ではない）。

### 12.1 実装修正
- **村人／永続注文・起動復元**: 新規 `VillagerPurchaseJournal`（プラグインデータフォルダ`purchase-orders.db`、SQLite WAL＋`synchronous=FULL`、作成/遷移を耐久commitし読戻し）を追加。`VillagerPurchaseService` の全6課金経路（固定/ポーション/料理/バニラ/屋台交換/コンパニオン数量）で、送出前に一意な注文ID・対象・価格・元chargeKey・固定派生refundKey・状態PREPAREDを保存し、保存失敗時は未送出として安全に解放する。起動時に非終端（PREPARED/CHARGE_CONFIRMED/REFUND_PENDING）を復元して該当プレイヤーの再受付を元取引照合までブロックし、自動再課金・推測返金・自動付与はしない。課金確定→CHARGE_CONFIRMED→配送→COMPLETED、未配送返金はREFUND_PENDINGを先に耐久記録→予約解放/材料返却→返金投稿→CONFIRMED＋REFUNDED terminal記録成功時のみ完了・inFlight解除。REJECTED_UNCHARGEDはREJECTED terminal記録成功後に解放。REFUND_PENDINGは初回固定refundKey/金額以外への上書きを拒否（同一キー・同一金額のみ冪等成功）。コンパニオン部分返金も固定キー`-refund-0`＋未配送残額で統一。`FuguVillagerBridgePlugin` はonEnableでジャーナル構築・注入・起動復元、初期化失敗時は購入fail-closed、onDisableでclose。
- **料理AI／非2xxの扱い**: `CookingAiClient.generateRecipeTypedAsync` は非2xx HTTP応答（4xx/5xx）を一律NOT_GENERATEDにせず、中継応答だけでは外部生成結果を確定できないためUNKNOWN（4xx=`HTTP_REJECTED_UNKNOWN`、その他=`HTTP_ERROR_UNKNOWN`）とする。NOT_GENERATEDは送信前ローカル確定条件（null要求・AI無効・材料なし・並行上限・APIキー未構成）のみ。`AiRecipeService` はUNKNOWNでGENERATE/charge UNKNOWN＋pendingAiCharge保持、pendingRefund/返金投稿なし、reconcile自動返金なしを維持し、返金はNOT_GENERATED証明時のみ。
- **宴会／同一実体確認の厳格化**: `FeastDisplayManager` の失敗時cleanup・権限復旧は、作成時と現在の双方で非nullのtrusted `fileKey` が一致する場合のみ実行。fileKeyがnull/不一致/取得不能ならcreationTime等で代用せず、削除もstrict権限復旧も行わず未確認ファイルとして保留（保存はfalse、DB変更・handoffなし）。再利用の既存ファイル権限変更もtrusted fileKeyがある場合のみ許可し、fileKeyなしでは非DEFAULTカスタムストアを呼ばず拒否、本番DEFAULTは読み取り専用owner-only実測が既に成功する場合のみ再利用可。新規作成時owner-only証明・書込み前検証・保持CREATE_NEWチャネル書込みは維持。

### 12.2 検証・パトロール
- 全8モジュールを`--rerun-tasks`で実行（実行ID `e191-final-1`、全8 `:test`実行・UP-TO-DATEなし）: **2,511 tests / failures 0 / errors 0 / skipped 13**（`unit-tests-e191-final-1.log`、元XML `test-results-e191-final-1/` 260本、前後候補一致、`bundle-e191-final-1.txt`にHEAD・manifest SHA・ログSHA・XMLハッシュ・提出2文書SHAを束縛）。skip 13はheadless ItemStack/codec/Registry制約によるAssumptionで合格に含めない（`skip-breakdown.txt`）。
- 独立パトロール（Ember×3、読取専用・新規セッション）: 村人永続ジャーナル/料理AI/宴会の3レーンすべて **P0=0 / P1=0**。指摘P2修正（REFUND_PENDING固定化・順序統一、fileKeyなし時カスタムストア非呼出し）後の同レーン再確認も **P0=0 / P1=0 / P2=0**。最終統合パトロールは検証記録へ記録。
- **残置・未確認**: Villager購入注文DBは初回作成（既存環境での初回は自動作成されるが、破損/権限不明時はfail-closedで運用復旧手順は別承認）、実Bukkitサービス結合テストなし（純粋ヘルパー・SQLite/journalテストで代替）、Feast cleanupのpath確認→削除間TOCTOU残余（owner-only親で他ユーザーは防止、同一ユーザー競合は事後検知）、Pet UNKNOWN/死亡時保護、Raid運用者向け回復、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

---

## 13. 受付8ecaa77c 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了）

本書 §2・§3・§7・§8・§10・§11・§12 の正本仕様は変更しない。受付8ecaa77c（実行ID `e191-final-1` の独立静的再監査で返却保留）の村人条件付きP1 2点に対する修正実装・検証を追記する（着工・統合・CLOSED・ライブ・本番の承認ではない）。料理AI・宴会の前回指摘は監査で解消確認済み。

### 13.1 実装修正
- **村人／DB欠落と真正初回の区別・通常起動と初期化の分離**: `VillagerPurchaseJournal` の通常起動（コンストラクタ/`openExisting`）はDBを一切作成しない。NOFOLLOW三態でDB・markerが正規ファイル、-wal/-shmが不在であることを確認後、`mode=ro`＋`query_only`で`user_version=2`、`journal_mode=wal`、`table_info`/テーブル/索引の完全一致、`integrity_check`全行ok、meta単一行のgenerationがmarkerと一致することを検証し、DDL・WAL変更は検証前に行わない。欠落・破損・marker欠落/不一致・別世代/旧schema・孤立wal/shm・symlink/非通常/不明は例外として原本不変でfail-closed。`initializeNew`はDB・marker・-wal・-shmのすべてが確実に不在で真正初回を独立証明できる場合のみ、DDL・meta・世代tokenを耐久commit→marker CREATE_NEW/force/読戻し→再検証を行う。`FuguVillagerBridgePlugin`/`VillagerPurchaseService`はopenExistingを先に試し、`isUninitialized`の場合のみinitializeNew、既存DB欠落・不明・不一致時はnullで購入をfail-closedとし起動時復元しない。
- **村人／COMPLETED保存失敗時の表示・副作用**: スキーマv2に`delivered_at_ms`を追加し、`CHARGE_CONFIRMED`のまま非終端「配布済み・記録照合待ち」を区別する（`markDeliveredPending`は初回stampを冪等保持、`OrderRecord.isDeliveredPending()`、起動時pending復元・ブロック対象、terminal不変・自動再配送/返金なし）。`VillagerPurchaseService`の全6課金経路（固定/ポーション/料理/バニラ/屋台交換/コンパニオン数量）で、配送後に`runDeliveredCompletionSequence`（配布済み保留→COMPLETEDの両耐久記録成功時のみ、取引ログ・評判・日次進捗・`afterSuccessfulTrade`/uses・成功通知・サウンド・refresh・Companion成功応答を一度だけ実行）へ統一。COMPLETED/配布済み記録失敗・例外時は成功系を実行せず固定の「配布済み・記録照合待ち」保留文言のみ（Companionは`finishBuy(false, …)`）、inFlight維持、自動再配送/自動返金なし。取引ログ・バニラuses調整が配送前に行われていた経路も完了成功後へ移動。

### 13.2 検証・パトロール
- 全8モジュールを`--rerun-tasks`で実行（実行ID `8eca-final-1`、全8 `:test`実行・UP-TO-DATEなし）: **2,523 tests / failures 0 / errors 0 / skipped 13**（`unit-tests-8eca-final-1.log`、元XML `test-results-8eca-final-1/` 260本、前後候補一致、`bundle-8eca-final-1.txt`にHEAD・manifest SHA・ログSHA・XMLハッシュ・提出2文書SHAを束縛）。skip 13はheadless ItemStack/codec/Registry制約によるAssumptionで合格に含めない（`skip-breakdown.txt`）。
- 独立パトロール（Ember×3＋Savant×1、読取専用・新規セッション）: DB初期化分離、COMPLETED失敗時配布済み保留、回帰経路、クロスチェックの全4体で **P0=0 / P1=0**（SavantクロスチェックはP2=0、他3体は残置P2のみ）。
- **残置・未確認**: クラッシュ残骸のwal/shm・DB/marker不整合は恒久fail-closedで運用復旧手順が未整備、delivered-pending/REFUND_PENDINGの手動照合手段がなく該当者は無期限ブロック、COMPLETED済み再コールバックで成功副作用が再実行され得る（自動経路なし）、delivered-pending記録自体の失敗時はDB上未配布と区別不能、余分なview/trigger/indexを拒否せず検証後のmode=rw接続で世代再確認しないTOCTOU、marker親ディレクトリfsyncなし、実Bukkitサービス結合テストなし、既存環境の初回DB作成、Pet UNKNOWN/死亡時保護、Raid運用者向け回復、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

---

## 14. 受付bf019c00 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了）

本書 §2・§3・§7・§8・§10〜§13 の正本仕様は変更しない。受付bf019c00（実行ID `8eca-final-1` の独立静的再監査で返却保留）の村人条件付きP1 2点に対する修正実装・検証を追記する（着工・統合・CLOSED・ライブ・本番の承認ではない）。料理AI・宴会・COMPLETED失敗時の副作用停止は監査で解消確認済み。

### 14.1 実装修正
- **村人／全不在時の初回判定と運営承認**: `VillagerPurchaseJournal` の通常起動`openExisting`はDB・marker・WAL・SHMがすべて不在でも作成せずfail-closedとする。`VillagerPurchaseService`既定コンストラクタおよび`FuguVillagerBridgePlugin.createPurchaseJournal`から自動`initializeNew`呼出しを廃止。運営承認ファイル`purchase-orders.init-approval`を必須とし、NOFOLLOW三態で通常ファイル・固定トークン`FUGU_VILLAGER_PURCHASE_INIT_V1`（末尾改行1つまで許容）完全一致を確認（symlink/ディレクトリ/不明は拒否）。PluginはopenExisting失敗＋4ファイル全不在＋承認有効の場合のみ`initializeNew`を実行し、DB・meta・世代token・marker作成→`openExisting`再検証成功後にのみ承認を削除/消費する。既存DB正常起動では承認を消費せず、失敗時は原本・承認不変。承認なし全不在は購入fail-closedで空台帳を作らない。
- **村人／起動後世代境界とschema厳格検証**: `openExisting`の検証を強化し、`sqlite_master`全体（両table定義SQL完全一致、view/trigger/余分table/indexの不存在、必須indexのSQL・`PRAGMA index_info`・`PRAGMA index_list`(unique/origin/partial)・PK/UNIQUE autoindexを含む完全集合）、両tableの`PRAGMA table_info`完全一致、`user_version`/`journal_mode=wal`/`integrity_check`全行/meta単一行=markerを確認する。全操作（読取・書込）を同一接続・同一トランザクションに統一（read=`BEGIN`、write=`BEGIN IMMEDIATE`）し、接続前marker照合→作業前meta世代照合→操作→COMMIT前meta再照合→COMMIT→commit後marker照合を実施。例外時はrollback/closeし、起動後の別世代DB置換・meta世代改変・DB欠落・marker改変で原本・状態を変更せずfail-closed。

### 14.2 検証・パトロール
- 全8モジュールを`--rerun-tasks`で実行（実行ID `bf01-final-1`、全8 `:test`実行・UP-TO-DATEなし）: **2,535 tests / failures 0 / errors 0 / skipped 14**（`unit-tests-bf01-final-1.log`、元XML `test-results-bf01-final-1/` 260本、前後候補一致、`bundle-bf01-final-1.txt`にHEAD・manifest SHA・ログSHA・XMLハッシュ・提出2文書SHAを束縛）。skip 14はheadless ItemStack/codec/Registry制約・symlink作成不可環境によるAssumptionで合格に含めない（`skip-breakdown.txt`）。
- 独立パトロール（Ember×3＋Savant×1、読取専用・新規セッション）: 承認初期化、schema/世代境界、回帰、クロスチェックの全4体で **P0=0 / P1=0**（新規P2なし、残置P2のみ）。最終統合パトロールは検証記録へ記録。
- **残置・未確認**: 承認初期化の部分失敗（孤児DB/marker・未消費承認）は手動復旧、起動後のschema/user_version改変は次回起動まで未検出、同一generation tokenを持つ別DB差替え/schema・wal/shm差込みはファイル同一性未保持で限界、COMMIT後marker検査失敗は書込み成功後に失敗返却、marker/承認の親ディレクトリfsyncなし、`-journal`は全不在判定に未包含、承認トークンは固定公開値、delivered-pending/REFUND_PENDING手動照合手段なし・無期限ブロック、COMPLETED済み再コールバックの副作用再実行可能性、delivered-pending記録自体の失敗時はDB上未配布と区別不能、実Bukkitサービス結合テストなし、既存環境の初回DB作成、Pet UNKNOWN/死亡時保護、Raid運用者向け回復、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

---

## 15. 受付25e9f50a 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了）

本書 §2・§3・§7・§8・§10〜§14 の正本仕様は変更しない。受付25e9f50a（実行ID `bf01-final-1` の独立静的再監査で返却保留）の村人条件付きP1 2点に対する修正実装・検証を追記する（着工・統合・CLOSED・ライブ・本番の承認ではない）。旧指摘（承認なし全不在のfail-closed、操作内世代照合）は改善確認済み。

### 15.1 実装修正
- **村人／初期化承認の耐久消費**: 承認ファイルをV2固定4行（`FUGU_VILLAGER_PURCHASE_INIT_V2`、`environment=<正規化DBパス>`、`purpose=purchase-journal-init-v1`、正規UUID `nonce`）へ変更し、旧V1固定トークン・環境/用途/nonce不一致・symlink/ディレクトリを拒否。DB metaで`approval_state=PENDING`から開始し、DB/marker耐久作成→独立耐久消費台帳`purchase-orders.init-consumed`（CREATE_NEW/force/読戻し、environment/purpose/generation/nonceハッシュを記録）→metaを`CONSUMED`へ耐久commit→再検証→承認削除の順を必須化。`openExisting`はCONSUMED・台帳・marker generation・environment/purpose/nonceハッシュ完全一致を必須とし、PENDING/台帳欠落・不一致/旧承認残存は通常起動で開かず購入fail-closed。既存DB正常起動では承認を未消費・不参照。全対象（DB/marker/台帳/-wal/-shm）不在＋有効承認の場合のみ`initializeNew`可能。WAL/SHMは初期化/検証時の自プロセス読取残渣のみcheckpoint＋空WAL後始末し、既存の非空/不明sidecarは従来どおり拒否・保全。
- **村人／屋台交換の材料返却義務とCOMMIT後失敗**: schema v3で`consumed_materials_snapshot`（`ItemStack.serializeAsBytes`→Base64 JSON）と`material_return_state`（NONE/PENDING_RETURN/RETURN_CONFIRMED/CONSUMED_DELIVERED）を注文へ追加。屋台交換は材料消費後PREPAREDにsnapshot＋PENDING_RETURNを耐久保存し、未課金拒否は「返却保留（非終端）耐久記録→物理返却→返却確認耐久記録→REJECTED terminal」の順。返金を伴うbarter経路もREFUND_PENDING→返却確認→投稿→terminalの順で返却確認と終端/解除を連動。返却失敗・例外・照合不能は非終端保留で再起動後もブロック・自動再付与/二重返却なし。`returnToPlayer`は返却不能/部分返却/ドロップnullを例外化し、`materialReturnAttempted`で外側catchの二重返却を防止。
- **COMMIT後失敗の区別とPREPARED再投入**: `VillagerPurchaseJournal.inTransaction`はCOMMIT成立後/曖昧失敗を`JournalCommitUnknownException(committed=true)`で通知し、書込み前rollback失敗と区別。サービス全6経路はCOMMIT不明をhold（推測再送/返金/再付与なし）。`ensurePrepared`はCOMMIT不明時に同一record（orderId/chargeKey/snapshot/PENDING_RETURN）を読戻し、無ければ同一recordを最大3回冪等再投入し、耐久確認できた場合のみ成功として課金へ進む。確認不能時はholdを維持し、再起動後にsnapshot/注文/blockが消失しないことを実SQLite故障注入で検証。

### 15.2 検証・パトロール
- 全8モジュールを`--rerun-tasks`で実行（実行ID `25e9-final-1`、全8 `:test`実行・UP-TO-DATEなし）: **2,553 tests / failures 0 / errors 0 / skipped 16**（`unit-tests-25e9-final-1.log`、元XML `test-results-25e9-final-1/` 261本、前後候補一致、`bundle-25e9-final-1.txt`にHEAD・manifest SHA・ログSHA・XMLハッシュ・提出2文書SHAを束縛）。skip 16はheadless ItemStack/codec/Registry制約・symlink作成不可環境によるAssumptionで合格に含めない（`skip-breakdown.txt`）。
- 独立パトロール（Ember×3＋Savant×1、読取専用・新規セッション）: 承認初期化、材料返却、回帰、クロスチェックの全4体で **P0=0 / P1=0**。途中指摘P1（PREPARED COMMIT不明時のsnapshot消失）とP2（returnToPlayer無言成功）を修正し、Ember再確認 **P0=0 / P1=0 / P2=0**、Savant再確認 **P0=0 / P1=0**（残置P2のみ）。最終統合パトロールは検証記録へ記録。
- **残置・未確認**: 全消去後に旧承認と台帳ごと戻す原理的限界、台帳/marker親dir fsyncなし、meta/台帳個別改ざん・shmのみsidecar・実delete失敗テスト一部未実施、物理返却中の部分進捗永続化・offline drop despawn・返却確認済み再試行の二重化防止ガード、`samePreparedIdentity`のstate非比較（新規UUIDで現状実害なし）、`transitionToRefundPending`同一key再試行の返却再実行余地（現状経路なし）、verify成功時mode=rwで読取専用FS起動不可、WAL掃除TOCTOU、`-journal`全不在未包含、クラッシュ残WAL/保留注文の手動照合手順なし、既存v2 DB移行なし（未配備前提）、コイン0品物のみ交換は対象外、実Bukkit結合なし、既存環境初回DB作成、Pet UNKNOWN/死亡時保護、Raid運用者向け回復、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

---

## 16. 受付9c895062 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了）

本書 §2・§3・§7・§8・§10〜§15 の正本仕様は変更しない。受付9c895062（実行ID `25e9-final-1` の独立静的再監査で返却保留）の屋台交換条件付きP1 2点に対する修正実装・検証を追記する（着工・統合・CLOSED・ライブ・本番の承認ではない）。承認消費の耐久化・旧順序修正は監査で改善確認済み。

### 16.1 実装修正
- **屋台交換／物理変更前の耐久記録と取得状態**: `VillagerPurchaseJournal` schema v4（CHECK拡張のみ・table_info/index不変、v3以前は移行せずfail-closed）に`NOT_ACQUIRED`/`ACQUISITION_PENDING`/`ACQUISITION_UNKNOWN`/`ACQUIRED_PENDING_RETURN`等を追加。課金barterはインベントリ除去前に一意orderId・owner・対象・charge/refund key・計画材料snapshot（ItemStack.serializeAsBytes→Base64）・ACQUISITION_PENDINGのPREPAREDを耐久作成し、記録失敗/COMMIT不明未解決なら現物を一切動かさない。除去例外はACQUISITION_UNKNOWNで保留、明示的空除去のみNOT_ACQUIRED→REJECTEDで安全終了。除去成功後は実consumed snapshot＋ACQUIRED_PENDING_RETURNを耐久更新してから課金し、更新失敗/COMMIT不明は課金未送信・hold・再起動後block・自動返却/再課金なし。コイン0品物のみ交換`settleItemOnly`も除去前PREPARED化→no-charge CHARGE_CONFIRMED→配送→CONSUMED_DELIVERED→delivered-pending→COMPLETEDへ統一し、失敗時は材料義務を保持してhold・自動返却/返金/再配送なし。`markAcquisitionUnknown`はNOT_ACQUIREDや終端行を書き換えず未取得証明を保持。
- **屋台交換／本人完全受領時のみ返却確認**: `attemptReturnToPlayer`/`canFitAllMaterials`を分離し、オンライン＋world/location既知＋全量fit事前検証＋全`addItem` leftover空の場合のみ返却成功としてRETURN_CONFIRMEDへ進む。地面ドロップは一切使わず確認にしない。オフライン/インベントリ溢れ/world不明/部分失敗時は`recordUnconfirmedMaterialRemainder`で未確認残数を耐久snapshotへ狭窄し、ACQUIRED_PENDING_RETURNのまま再受付block・終端拒否・自動再付与なし。部分受領済み分は残数から除外し二重付与しない。

### 16.2 検証・パトロール
- 全8モジュールを`--rerun-tasks`で実行（実行ID `9c89-final-1`、全8 `:test`実行・UP-TO-DATEなし）: **2,564 tests / failures 0 / errors 0 / skipped 16**（`unit-tests-9c89-final-1.log`、元XML `test-results-9c89-final-1/` 261本、前後候補一致、`bundle-9c89-final-1.txt`にHEAD・manifest SHA・ログSHA・XMLハッシュ・提出2文書SHAを束縛）。skip 16はheadless ItemStack/codec/Registry制約・symlink作成不可環境によるAssumptionで合格に含めない（`skip-breakdown.txt`）。
- 独立パトロール（Ember×3＋Savant×1、読取専用・新規セッション）: 取得前耐久化、返却確認、回帰、クロスチェックの全4体で **P0=0 / P1=0**。途中指摘P1（コイン0交換の耐久化漏れ）とP2（NOT_ACQUIRED上書き）を修正し、Ember再確認 **P0=0 / P1=0 / P2=0**、Savant再確認 **P0=0 / P1=0**（残置P2のみ）。最終統合パトロールは検証記録へ記録。
- **残置・未確認**: 物理付与後〜RETURN_CONFIRMED/残数書込失敗時は旧snapshot維持で照合時に在庫突合が必要（自動再付与なし）、addItem例外/null leftover/実配線の直接テストなし、返却確認済み再試行の二重化防止ガードは現状自動経路なし、返却不能時のコイン返金も保留され自動再開なし、`PENDING_RETURN`はv4で実質到達不能（v3互換読取のみ）、v3 DB移行なし、全消去後に旧承認を台帳ごと戻す原理的限界、親dir fsyncなし、verify成功時mode=rwで読取専用FS起動不可、WAL掃除TOCTOU、`-journal`全不在未包含、クラッシュ残WAL/保留注文の手動照合手順なし、実Bukkit結合・既存環境初回DB作成、Pet UNKNOWN/死亡時保護、Raid運用者向け回復、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

---

## 17. 受付318939f2 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了）

本書 §2・§3・§7・§8・§10〜§16 の正本仕様は変更しない。受付318939f2（実行ID `9c89-final-1` の独立静的再監査で保留）の屋台返却条件付きP1に対する修正実装・検証を追記する（着工・統合・CLOSED・ライブ・本番の承認ではない）。前回指摘（除去前PREPARED・地面ドロップ不使用）は監査で改善確認済み。

### 17.1 実装修正
- **返却確認境界の安全化**: `addItem`全量成功をプレイヤー側の耐久保存・読戻し確認とみなさず、`RETURN_CONFIRMED`へ自動遷移しない。`VillagerPurchaseService`の本番barter返却経路（未課金拒否・オフライン/村人消失/枠変更返金系）から在庫付与・地面ドロップ・部分残数縮小を除去し、全量の材料スナップショットを変更せず`ACQUIRED_PENDING_RETURN`＋固定理由`material_return_unconfirmed`の非終端・本人専用未受領クレームとして保留する。再受付block・終端拒否・再起動後復元（登録のみ）・自動再付与/二重返却/自動返金再送なし。文言は「材料の返却は照合待ちです」で返却完了を主張しない。`VillagerPurchaseJournal`から`confirmMaterialReturn`/`recordUnconfirmedMaterialRemainder`を削除し、旧`PENDING_RETURN`/`RETURN_CONFIRMED`行は読取互換のみ（schema v4維持）。コイン返金はREFUND_PENDING→投稿→CONFIRMEDの既存順序を維持しつつ、材料未確認の間は終端/解除せず、コイン成否記録と材料義務を混同しない。

### 17.2 検証・パトロール
- 全8モジュールを`--rerun-tasks`で実行（実行ID `3189-final-1`、全8 `:test`実行・UP-TO-DATEなし）: **2,566 tests / failures 0 / errors 0 / skipped 16**（`unit-tests-3189-final-1.log`、元XML `test-results-3189-final-1/` 261本、前後候補一致、`bundle-3189-final-1.txt`にHEAD・manifest SHA・ログSHA・XMLハッシュ・提出2文書SHAを束縛）。skip 16はheadless ItemStack/codec/Registry制約・symlink作成不可環境によるAssumptionで合格に含めない（`skip-breakdown.txt`）。
- 独立パトロール（Ember×3＋Savant×1、読取専用・新規セッション）: 返却保留、返金/終端分離、回帰、クロスチェックの全4体で **P0=0 / P1=0**（新規P0/P1なし、残置P2のみ）。最終統合パトロールは検証記録へ記録。
- **残置・未確認**: 実Bukkit結合テストなし（返却経路にaddItemがないことは静的確認のみ）、手動照合・解除コマンドなしで保留注文は無期限ブロック、保留中再受付時は「交換処理中です…」のみで照合待ちを伝えない（`MATERIAL_RETURN_UNCONFIRMED_MESSAGE`/`canFitAllMaterials`/`markAcquisitionPending`は本番未使用）、barter返金は終端拒否で常時UNKNOWN化しコイン返金済み表示分岐が本番到達不能・理由列だけではコイン確定を判別不可（通貨側冪等キー照合依存）、`beginMaterialReturn`等のstateガード未保証・冪等再試行で材料終端ガード再評価なし・legacy読取テストなし、ログにorderId/DBパスを含む、全消去後の旧承認復元限界、親dir fsyncなし、verify成功時mode=rwで読取専用FS起動不可、WAL掃除TOCTOU、`-journal`全不在未包含、クラッシュ残WAL/保留注文の手動照合手順なし、既存環境初回DB作成、Pet UNKNOWN/死亡時保護、Raid運用者向け回復、隔離ライブ2回連続・実クライアント・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。Dot再提出後の判定は別途記録する。

---

## 18. 受付d62765a7 保留記録対応（2026-12-20・実装・独立パトロール・最終束縛完了）

本書の他領域は維持するが、屋台交換の返却・確定条件および商品受領については§17までを旧版の履歴とし、本節を優先する（着工・統合・CLOSED・ライブ・本番の承認ではない）。受付d62765a7（実行ID `3189-final-1` の独立静的再監査で保留）を受け、提出候補は村人の通常窓口とCompanion窓口を受付前停止する。本人決定（08:03 JST）で候補の停止対象に共通装備の新規見積・購入も含める。既存注文の復旧は対象外。本番反映は未承認。

### 18.1 07:08版 静的監査による訂正（返却・統合保留）
- 材料返却については本節と今回の新版対応が旧版の仕様（§16を含む在庫反映だけでの返却確定・部分残数縮小）に優先する。新版候補は返却が必要な注文の全量スナップショットを保持し、自動配送・地面ドロップ・残数縮小をしない。これは本人用の保留記録であり、受取済み・自力で受取可能・復旧済みを意味しない。旧バージョンのRETURN_CONFIRMED・既に縮めた残数は、同じ本人への耐久引渡しの証明として流用しない。
- **商品引渡し／P1**: 有料・0コインの両方で、商品を在庫へ追加または足元に落としただけでは受領を確定しない。同じ注文・所有者・商品内容について本人側の耐久な受領、または同等の権威ある既得権を照合できるまで商品を終端済みとせず、元の材料明細・決済状態・既得権を非終端で保つ。床落ち・保存前の終了・読戻し不明を成功扱いしない。二重補償を招く自動再配布・再返却・再課金は禁止。根拠がない現候補の新規受付は材料除去・徴収の前で閉じる。
- **返金・復旧**: コイン決済側の確定と材料保留は同一注文の別の耐久状態とする。既存キー・金額・同じ所有者に結び付く権威照合を保存可能にし、材料未確認による終端拒否をコイン未返金と混同しない。固定キーの照合不能なら未確認のまま。自動再送・自動解除なし。未対応で詰まる通常経路は受付前停止、既存保留は保全。復旧を開く場合は本人・注文・材料商品明細・決済の照合ができる個別承認済み手順が先。管理者権限や保護範囲を推測で広げない。
- **案内・検証**: 再受付時にも「材料の返却は照合待ち」と、確定／不明の区別を表示し、識別子・内部パスを公開しない。候補は検証束のファイルSHA付き作業ツリー、Git HEAD単独ではない。既存単体結果を実Bukkit・実際の受領・復旧・配備・統合・CLOSEDの証明にしない。文書保存だけで実装の不備が解消したとは扱わない。

### 18.2 実装仕様（村人／Companion入口と共通装備の新規見積・購入を受付前停止）
- **受付前停止**: `VillagerPurchaseService.tryBuy` と `tryCompanionBuy` の先頭で、全種別の新規購入（固定商人・ポーション・料理道具・装備・バニラ・有料/0コインバーター、Companion経由を含む）を、inFlight・在庫予約・材料除去・PREPARED記録・課金送信の前に固定文言で拒否する。`ShopCompanionBridge.handleBuy`/`handleEquipmentBuy`/`ensureEquipmentState`（strict装備コミット・quote発行）も同じゲートで停止し、ブリッジから`EquipmentOrderCoordinator`への直接呼びを削除する。共通装備サービスでは`EquipmentOrderCoordinator`の公開（本番）コンストラクタを常時ゲート有効とし、`createEquipmentQuoteAsync`/`commitEquipmentPurchaseAsync`をworker・store・quote消費・order作成・Core課金/配送前に`PURCHASES_DISABLED`で拒否する。既存Phase A–Eテスト専用のpackage-privateコンストラクタのみゲート無効（本番呼出なし）。既存装備注文の`recoverPendingOnStartupAsync`は新規ゲートで遮断せず、個別の権威照合結果に従う。MANUAL_REVIEWは自動処理しない。新規の商品配送・地面ドロップ・COMPLETED遷移は発生しない。`VillagerPurchaseJournal`の既存非終端注文・保留は起動時に登録のみで保全する。
- **コイン返金の別耐久状態**: スキーマv5に`coin_refund_confirmed_at_ms`・`coin_refund_confirmation_key`を追加し、REFUND_PENDINGの注文・固定refund key・金額に結び付けてコイン返金確定を冪等記録する。材料義務が残りREFUNDED終端が拒否されてもコイン確定をUNKNOWNへ読み替えず、コールバック/通知はコイン確定と材料照合待ちを区別する。記録失敗/COMMIT不明/固定キー不一致はUNKNOWNで保留し、自動再送・自動解除なし。v4以前はfail-closedで原本保全・移行なし。
- **案内**: 再受付時は固定文言で「材料の返却は照合待ち」とコイン返金の確定/不明等を区別し、注文ID・プレイヤーID・内部パスを表示しない。新規受付停止中も固定文言。旧RETURN_CONFIRMED・縮小残数は耐久受領証明に流用せず、確定扱いしない。
- **検証**: 対象入口の副作用前拒否（副作用0件）（課金/除去/配送/ジャーナル作成なし）、共通装備の新規見積・確定拒否（quote/order不変・token/ops/build 0）と既存回復維持、既存保留復元block・自動処理なし、v5コイン確定の別保存・固定キー/金額/所有者照合・冪等・再起動保持・材料保留中終端拒否でもコイン確定表示、v4 fail-closed原本保全、文言の照合待ち/確定・不明/非識別子、旧RETURN_CONFIRMED非流用を実SQLite/ヘルパーで検証。実Bukkit・実際の受領・復旧・配備・統合・CLOSEDは未検証/別承認。

### 18.3 実装・検証結果（2026-12-20）
- **村人／Companion入口と共通装備のゲート**: `tryBuy`/`tryCompanionBuy`に加え、`ShopCompanionBridge.handleBuy`/`handleEquipmentBuy`/`ensureEquipmentState`と`VillagerPurchaseService`のprivate装備経路（`buyEquipmentClassic`/`buyEquipmentCompanion`）にも防御ゲートを配置。`ShopCompanionBridge`から`EquipmentOrderCoordinator`への直接呼びは削除。`EquipmentOrderCoordinator`公開（本番）コンストラクタは常時ゲート有効で、`createEquipmentQuoteAsync`/`commitEquipmentPurchaseAsync`はworker・store・quote消費・order作成・Core課金/配送前に`PURCHASES_DISABLED`を返し、provider build・token発行・ops実行0を確認。ゲート有効でも`recoverPendingOnStartupAsync`は遮断せず、保存済み単体記録では対象既存注文の回復とMANUAL_REVIEWの非変更を確認。実機の回復成功は未確認。既存Phase A–Eテストはテスト専用package-privateゲート無効ctorで維持。既存`VillagerPurchaseJournal`保留は復元登録のみで自動処理なし。
- **schema v5/コイン確定分離**: 末尾2列追加（DDL/table_info/sqlite_master/INSERT/mapOrder、index cid不変、v4以前fail-closed・原本保全・無移行）。`markCoinRefundConfirmed(orderId, playerUuid, refundKey, refundPriceMinor, confirmedAtMs)`は注文・所有者・REFUND_PENDING・固定キー・金額をSQL束縛し同一内容のみ冪等（初回時刻保持）、state/reason/material不変。`isCoinRefundConfirmed`は所有者非空・キー一致・金額/時刻存在を必須化。旧RETURN_CONFIRMEDは終端拒否で非流用。返金CONFIRMED時はコイン確定を先に耐久記録→REFUNDED終端試行、材料義務/取得不明による終端拒否時のみコイン側CONFIRMED（材料は非終端保留）、記録失敗/COMMIT不明/非材料終端失敗は目標契約上UNKNOWN（現行の判定範囲は§18末尾の「返金の現行実装差」を優先）、自動再送/解除なし、新規ログは識別子なし。
- **案内**: 単一区分の固定文言を維持し、複数保留混在時は確定・不明・取得不明・旧記録を同時表示。材料関連保留があれば「材料の返却は照合待ち」を含め、注文ID・player UUID・DBパス等は含めない。
- **テスト**: 対象`unit-tests-ba5b-targeted-2.log`はvillager **306 tests / failures 0 / errors 0 / skipped 3**。最終束縛は実行ID `ba5b-final-1` で全8モジュール`--rerun-tasks`、**2,592 tests / failures 0 / errors 0 / skipped 16 / 元XML262本**（candidate前後不変、`bundle-ba5b-final-1.txt`へmanifest SHA・ログSHA・XMLハッシュ・提出2文書SHAを束縛）。skip16は合格に含めない。
- **独立パトロール**: ゲート担当は初回にCompanion V2装備strict購入・quote発行の迂回P1 1件とP2 2件を指摘し、返金/回帰/クロスチェック担当は初回P0=0/P1=0（残置P2/P3のみ）。ShopCompanionBridgeゲート・混在文言集約を追加修正し、ゲート再確認 **P0=0 / P1=0**（残置P2はコイン0次元の一部混在表示のみ）。共通装備ゲート追加パトロールは **P0=0 / P1=0 / P2=2**（公開ctor経由テスト未到達→公開ctor経由テストへ修正、テスト用seamは同package呼出可能だが本番呼出なし）。記載は提出側パトロールの結果。今回の独立静的判定は別紙、実機・統合検証とは区別する。
- **残置・未確認**: 実Bukkit受領・復旧・配備未検証、隔離ライブ2回連続・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版は未確認/別承認。手動照合/解除コマンドなし、`TraderDeliveryService.returnItems`はaddItem＋地面ドロップのまま対象外、既存ログにorderId/DBパスを含む、v4 DB移行なし、コイン確定済み行への再記録はfalse（耐久列残存）・述語はstate/時刻符号非検証、callback結合/markCoin COMMIT不明の直接テストなし、テスト用ゲート無効コンストラクタは同packageから呼出可能（本番呼出なし）、コイン0次元が一部混在表示で隠れる余地、旧PENDING_RETURNは既存snapshotのまま義務化。単体結果を実機・実受領の証明にしない。

- 返金の現行実装差：`VillagerPurchaseService.java:3796–3825` は終端失敗理由を特定せず、再読不能時はキャッシュ上の材料義務を参照して既に別途記録済みのコインを確定と表示し得る。これは材料受領・終端・解除・再送許可ではない。コイン0は送金なし。本補記を実装差の説明として優先する。
### 前回受付 ba5b2cabc への対応／今回 c81407d3 の独立再監査（文書のみ・運用未承認）
- 停止確認は村人／Companion入口に加え、公開`TraderEquipmentService`の新規見積・購入も呼出元に依存せず副作用前に拒否する（`EquipmentOrderCoordinator`公開ctor常時ゲート有効・`PURCHASES_DISABLED`）。既存装備注文の回復・権利は新規受付と分け、停止・上書きしない。
- 現行の返金台帳と目標契約を分離する。同じ注文・本人・固定キー・金額で確定の耐久記録が読み戻せるなら返金済み。注文終端や材料義務が未確定でも、それを理由に確定済み返金を未確定に戻さない。照合不明は未確認、再送や自動解除はしない。
- 受入要件：v4以前の原本を開けない場合は状況不明として案内し、保留ゼロや個別返金済みとは表示しない。旧行・保存した材料の照合と復旧は別。静的監査・既存単体ログは実受領、復旧、配備、統合、CLOSEDを証明しない。

08:03 JSTの本人決定は新規受付の停止範囲だけ。候補の公開入口で拒否することを静的に確認し、別経路の既存注文回復は止めない。既存権利の実際の受領・運用復旧・着工・統合・CLOSED・本番反映は本判定の外。
