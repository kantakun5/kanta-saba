# B-133 RAID SAFETY GATE — CB-01

状態: **CLOSED（2026-11-14）。実装・単体 27 件 PASS・同一 jar で `raid-default-off` 2 回連続 PASS・`raid-safety-gate` 2 回連続 PASS（独立検証）。未コミット。**  
親: 統合監査 `08-selected-critical-fix-plan.md` の Batch C（`C:\Users\12100f\.opencode\plan\fugu-total-audit-2026-11-14\`）  
対象モジュール: `fugu-raid`（単独所有）  
関連: [B-130](B-130-MODULAR-RAID.md) / [B-131](B-131-ENCHANT-SAFETY.md) / [B-132](B-132-BUYBACK-GATE.md)

---

## 1. ゴール

1. レイドを**本番・新規インストールの既定で無効**にする。
2. 検証でも**管理者だけ**が実行できるようにする。非OPは `/raid test` を実行できない。
3. 戦利品は**残す**（管理者限定の検証ではバニラ dungeon loot をそのまま使ってよい）。
4. **参加者がいる間は再生成しない**。`/raid rebuild` と seed 付き join の再生成は、参加者ゼロのときだけ許可する。
5. キーは `raid.enabled` を正とし、旧 `enabled` を後方互換で読む。両方ある場合は `raid.enabled` を優先する。
6. 単体テストとライブシナリオを**同一ビルドで2回連続PASS**。
7. 危険検証は**新規の使い捨て環境**で行い、実DB・`playerdata`・`bags.yml`・本番に触れない。

## 2. 非ゴール

- **stage スクリプトの変更**（`stage-prod-26.2.ps1` を含む）。本番に `FuguRaid.jar` を入れるかは OP レーン / B-092b の判断。
- **本番配備**、B-092、manifest、BOM、backup、preflight。
- **ワールド削除・移行**（`fugu_raid` の削除、既存ワールドの移行）。
- **`clearArea` のバッチ化**（B-130 P2）。今回は管理者限定にして一般DoSを止めるまで。
- レイド P2 以降（マルチコア生成、2〜4階層、抽出、死亡ルール、Bags / Auction / DeathKeep 接続）。
- モジュール生成ロジック、レイアウト、チェストのルートテーブル仕様の変更。
- GUI / メニューへのレイド導線追加、新コマンド、新報酬。
- デザイン（見た目・GUI配置・色・文言・サイト・素材）。
- EC / PC / RQ / MD / CT の他ID。

## 3. ロックした判断

### 3.1 ユーザー決定（変更禁止）

| # | 判断 | 内容 |
|---|---|---|
| L-1 | 既定 | **本番・新規インストールは既定で無効**。 |
| L-2 | 公開範囲 | **検証でも管理者限定**。非OPは実行不可。 |
| L-3 | 戦利品 | **戦利品を残す**。管理者限定の検証では**バニラ dungeon loot を残してよい**。チェストを空にしない。 |
| L-4 | 再生成 | **参加者がいる再生成は拒否**。`/raid rebuild` と seed 付き join の再生成は参加者ゼロ時のみ。 |
| L-5 | キー | `raid.enabled` を優先し、旧 `enabled` を後方互換で読む。 |
| L-6 | 検証環境 | 新規の使い捨て環境。実DB・`playerdata`・`bags.yml` をコピー・再利用しない。既存検証サーバーを使わない。 |

### 3.2 この計画でロックした技術判断（ユーザー決定ではない）

| # | 判断 | 理由 |
|---|---|---|
| T-1 | 無効時は全サブコマンドを「無効」で返し、**ワールドを生成しない** | 既定無効の意味を徹底する。 |
| T-2 | `/raid test` / `/raid rebuild` / `/raid map` は管理者のみ。`/raid leave` / `/raid status` はレイド内のプレイヤーに許可 | 退出不能にしない。管理情報は管理者に限定。 |
| T-3 | 参加者判定は `raidPlayerCount()`（`fugu_raid` ワールドに居るオンラインプレイヤー）を使う | セッション Map だけに依存しない。 |
| T-4 | 戦利品チェストのルートテーブルは**現状のまま**（`SIMPLE_DUNGEON`、シード付き） | L-3。空にしない。 |
| T-5 | `clearArea` のメインスレッド処理は**変えない**。管理者限定で緩和する | 非ゴール。P2 で別計画。 |
| T-6 | 権限は `plugin.yml` の既定を `op` にし、コード側でも二重に確認する | 設定漏れ・権限変更に依存しない。 |

## 4. ロック解除が必要なユーザー承認

| ゲート | 承認するもの | 承認前にやってよいこと | 承認前にやってはいけないこと |
|---|---|---|---|
| **G1** | 非管理者へのレイド公開（`fugu.raid.use` を一般開放、`/raid join` の追加など） | 既定false・admin限定・参加者ゼロ再生成の実装 | 公開仕様の変更、一般プレイヤーへの開放 |
| **G2** | 本番でレイドを有効化すること（B-092 の明示 OK とセット） | 検証（使い捨て）での確認 | 本番 `config.yml` の変更、本番への jar 配備 |
| **G3** | 戦利品を空にする・別ルートテーブルにする等の仕様変更 | 現状のバニラ dungeon loot を残す | チェストの除去・空化 |

**今回の実装に追加の承認ゲートはない。** 上記は将来の公開・本番・仕様変更のためのゲート。

## 5. 正確な対象IDと成立条件

| ID | 重要度 | 正確な成立条件（要約） | 影響 | 今回の修正 |
|---|---|---|---|---|
| **CB-01** | P1（**配備時P0**） | `-StageNext` で本番に `FuguRaid.jar` が入り、初回起動で `enabled: true`。`fugu.raid.use` が既定 true。一般プレイヤーが `/raid test <seed>` で専用ワールドに入り、戦利品チェストを再生成できる。`clearArea` が約5.4〜5.8万ブロックをメインスレッドで処理する。 | 実質「無限ダンジョン戦利品生成器」。進行中レイドを消す grief。TPS 低下。 | 既定false、admin限定、参加者ゼロ以外の再生成拒否、戦利品は残す |

**現状の根拠（読み取り確認済み）**:
- `fugu-raid/src/main/resources/config.yml:1` が `enabled: true`。
- `RaidConfig.java:18-20` が `enabled` を読み、既定 true。
- `plugin.yml:14-16` で `fugu.raid.use` の既定が `true`。
- `RaidCommand.java:32` が `/raid test` を `fugu.raid.use` だけで許可。
- `RaidWorldService.java:107-110` が seed 付き join で常に `rebuild`。
- `RaidWorldService.java:344-365` が `SIMPLE_DUNGEON` のチェストを配置。
- `RaidWorldService.java:235-255` の `clearArea` が3重ループでメインスレッド処理。

## 6. 対象モジュール / ファイル候補

| ファイル | 触る内容 |
|---|---|
| `fugu-raid/src/main/resources/config.yml` | `raid.enabled: false` を追加。旧 `enabled` は互換のため残すか、コメントで移行を明記 |
| `fugu-raid/src/main/resources/plugin.yml` | `fugu.raid.use` の既定を `op` へ。`fugu.raid.admin` は `op` のまま。description の P0 表記を実態に合わせる |
| `fugu-raid/src/main/java/dev/fugu/raid/RaidConfig.java` | `raid.enabled` 優先＋旧 `enabled` フォールバック。既定 false |
| `fugu-raid/src/main/java/dev/fugu/raid/RaidCommand.java` | 無効時の拒否、admin 限定、`/raid leave` / `status` の扱い |
| `fugu-raid/src/main/java/dev/fugu/raid/RaidWorldService.java` | 参加者ゼロ以外の `rebuild` 拒否、seed 付き join の再生成ガード。戦利品と `clearArea` は変えない |
| `fugu-raid/src/main/java/dev/fugu/raid/RaidAccess.java` | **新規**。コマンド権限の純粋ロジック（disabled / admin / in-raid） |
| `fugu-raid/src/main/java/dev/fugu/raid/RaidRegenerationGuard.java` | **新規**。参加者数から再生成可否を決める純粋ロジック |
| `fugu-raid/src/main/java/dev/fugu/raid/RaidLoot.java` | **新規**。`SIMPLE_DUNGEON` とチェストseedの単体テスト用（仕様変更なし） |
| `fugu-raid/src/test/java/dev/fugu/raid/RaidConfigTest.java` | 新規。キー優先順位・既定false・旧キー互換 |
| `fugu-raid/src/test/java/dev/fugu/raid/RaidAccessTest.java` | 新規。非OP拒否・OP許可・leave/status |
| `fugu-raid/src/test/java/dev/fugu/raid/RaidRegenerationGuardTest.java` | 新規。参加者0のみ許可・不明は拒否 |
| `fugu-raid/src/test/java/dev/fugu/raid/RaidLootTest.java` | 新規。チェストが `SIMPLE_DUNGEON` のまま・seed決定性 |
| `fugu-raid/src/test/java/dev/fugu/raid/RaidPluginYmlTest.java` | 新規。権限既定 `op`・コマンドの単一permission依存なし |
| `distribution/live-test/scenarios/raid-default-off.mjs` | **新規**。既定off（シナリオ1、ワールド未生成） |
| `distribution/live-test/scenarios/raid-safety-gate.mjs` | **新規**。admin限定・戦利品・参加者ゼロ再生成（シナリオ2〜10） |
| `distribution/live-test/overlays/raid-enabled.yml` | **新規**。ライブ時だけ `raid.enabled: true`（終了時に復元） |

**触らない**: `stage-prod-26.2.ps1`、`distribution/` の配備物、`RaidLayoutGenerator` / `RaidModuleBuilder` 相当の生成ロジック、チェストのルートテーブル、ワールド削除。

## 7. 実施順

```
C-0 読み取り棚卸し（コード変更なし）
  ├ config / plugin.yml / RaidConfig / RaidCommand / RaidWorldService の現状確認
  ├ 無効時に生成されないこと、退出不能にならないことの確認
  └ 既存テスト（RaidLayoutGeneratorTest）が何を保証していないか
        ↓
C-1 既定値とキー
  ├ raid.enabled: false
  ├ raid.enabled 優先、旧 enabled フォールバック
  └ 無効時はワールドを生成しない
        ↓
C-2 権限とコマンド
  ├ /raid test / rebuild / map は admin のみ
  ├ /raid leave / status はレイド内プレイヤーに許可
  └ 非OP・非参加者に管理情報を出さない
        ↓
C-3 再生成とセッション
  ├ raidPlayerCount() > 0 なら rebuild を拒否
  ├ seed 付き join は参加者ゼロ時のみ再生成
  └ 参加者がいる場合は既存レイアウトへ入る（再生成しない）or 拒否（実装時に選ぶ。安全側は拒否）
        ↓
C-4 戦利品は現状維持（コード変更なし）
        ↓
単体 → ビルド → 使い捨て環境でライブ（2回連続）
```

**C-3 の補足**: 「参加者がいる seed 付き join」は、**再生成を拒否してメッセージを返す**を第一候補とする（既存レイアウトへ黙って入れると seed 指定が無視されたように見えるため）。実装時に挙動を計画書へ追記する。

**C-3 の実装結果（2026-11-14）**: 第一候補どおり**拒否**にした。`/raid test <seed>` は参加者 > 0 のとき `レイドに参加者がいるため再生成できません。players=N seed=S` を返して終了し、既存レイアウトへは入らない。`/raid rebuild` も同じ。参加者ゼロのときだけ生成する。参加者判定は従来どおり `raidPlayerCount()`（`fugu_raid` に居るオンラインプレイヤー数）。判定が不明・負数のときは「参加者あり」として拒否する。

## 8. テスト

### 8.1 単体

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-raid:test :fugu-raid:build --no-daemon
```

必須ケース:

| 対象 | ケース |
|---|---|
| キー | `raid.enabled: false` が効く / 旧 `enabled: true` だけでも読ける / 両方あると `raid.enabled` が勝つ / 未設定は false |
| 既定 | 新規 config で無効 |
| 権限 | 非OPは test / rebuild / map を拒否、OPは許可、leave / status の扱い |
| 再生成 | 参加者0で許可、参加者1以上で拒否、連打してもワールドが消えない |
| 戦利品 | チェストのルートテーブルが設定される（空にしない） |

**実施結果（2026-11-14）**: `:fugu-raid:test` PASS。**27件 / 失敗0**（`RaidConfigTest` 9、`RaidAccessTest` 6、`RaidRegenerationGuardTest` 3、`RaidLootTest` 3、`RaidPluginYmlTest` 2、既存 `RaidLayoutGeneratorTest` 4）。内訳:

- キー: `raid.enabled` true/false、旧 `enabled` true/false、両方（優先の両方向）、未設定、文字列 `"true"/"false"`、不正（`"yes"`, `1`, リスト, マップ）、jar 同梱の `config.yml` が無効、を確認。
- 権限: 無効時は全サブコマンド `DISABLED`、非OPは test/map/rebuild と（レイド外の）status を拒否、OPは test/map/rebuild/status を許可、レイド内は leave/status を許可。
- plugin.yml: `fugu.raid.use` / `fugu.raid.admin` の既定が `op`、コマンド自体に単一の `permission` を付けずコード側で判定すること、usage に rebuild があることを確認。
- 再生成: 0のみ許可、1以上と負数（不明）は拒否。
- 戦利品: `RaidLoot.DUNGEON_TABLE` のキーが `minecraft:chests/simple_dungeon`、チェストseedが決定的かつチェスト/セル/レイアウトで変わることを確認。
- 「連打してもワールドが消えない」は Bukkit のワールドに触るため単体では未検証。ライブ（シナリオ9）で確認する。

**実装中に直したこと**: 最初の単体実行で `YamlConfiguration.loadFromString` を静的メソッドとして呼んでいたためコンパイル失敗。インスタンスメソッドに修正して再実行し PASS。  
**YAMLの空値の注意**: `raid.enabled:` のように値が空の行は Bukkit の YAML ローダがキーごと落とすため、「明示的な null」と「未設定」を API で区別できない。この場合は旧 `enabled` へフォールバックする（移行のための後方互換）。文字列・数値・リスト・マップなど**値がある不正型**は `raid.enabled` が優先され false になる。新規インストールは旧キーを持たないため既定 false のまま。

### 8.2 ライブ（新規シナリオ、2回連続PASS）

シナリオ名: `raid-default-off`（#1） / `raid-safety-gate`（#2〜#10）

| # | 確認 |
|---|---|
| 1 | 既定configで起動し、`/raid test` が無効で返る（ワールドが生成されない） |
| 2 | `raid.enabled: true` にした使い捨て環境で、非OPの `/raid test` が拒否される |
| 3 | OPの `/raid test` が成功し、レイアウトとチェストが生成される |
| 4 | チェストにバニラ dungeon loot が入っている（空でない） |
| 5 | 参加者がいる状態の `/raid rebuild` が拒否される |
| 6 | 参加者がいる状態の seed 付き join が再生成しない（拒否メッセージ） |
| 7 | 参加者ゼロの `/raid rebuild` が成功する |
| 8 | `/raid leave` で元のワールドへ戻れる |
| 9 | 連打してもワールド・進行中レイドが消えない |
| 10 | `clearArea` 中の TPS を計測して記録する（**修正はしない**。残存リスクとして残す） |

証拠は `distribution/spikes/evidence/live-test/` に、jar SHA256・起動ログ・2回の結果・失敗を含めて残す。**実装者が自分のPASSを確定しない**。

**用意したシナリオ（2026-11-14、実機で2回連続PASS）**:

| ファイル | 対応 | 内容 |
|---|---|---|
| `scenarios/raid-default-off.mjs` | #1 | config swap なし。起動ログ `FuguRaid disabled by config`、非OPとOPの `/raid test/map/status/rebuild` が「無効」、`Raid world created` / `Raid P1 rebuilt` がログに増えないことを確認 |
| `scenarios/raid-safety-gate.mjs` | #2〜#10 | `overlays/raid-enabled.yml` で実行中だけ `raid.enabled: true`（終了時にハーネスが復元）。非OP拒否→OP status（未生成）→OP test（seed=12345, modules=12, chests>=1）→チェストの `LootTable=simple_dungeon`＋開封できたら中身>0→レイド内で rebuild 2回と seed 付き join 1回が拒否され seed/modules/chests 不変→`/raid leave` の戻り距離→参加者ゼロ rebuild（seed=888）と所要ms/TPS記録 |
| `overlays/raid-enabled.yml` | — | `raid.enabled: true` の1行 |

**実行順（新規の使い捨て環境）**:

1. `raid-default-off` を1回実行する。初回起動で `plugins/FuguRaid/config.yml` が無ければプラグインが既定（無効）を書き出す。config swap を使う `raid-safety-gate` は、このファイルが無いと起動前に止まる（安全側）。
2. `raid-default-off` を2回連続でPASSさせ、続けて `raid-safety-gate` を2回連続でPASSさせる（同一ビルド）。
3. 既存の `raidmap-p1-layout` は、`raid.enabled: true` の環境でのみ動く。今回の使い捨て環境では `raid-safety-gate` がレイアウト・チェスト・leave を代替する。

**注意（ライブ担当へ）**:

- チェスト開封は mineflayer のベストエフォート。開けたのに中身0なら FAIL、開封自体が失敗したら `notes` に残し、`LootTable=simple_dungeon` を「空にしていない」根拠にする（バニラは初回アクセス時に生成する）。
- #9 の「新しい変更で消えない」は、レイド内から rebuild/seed join を連打して seed=12345・modules=12・chests>=1 が変わらないことで見る。参加者ゼロの rebuild は仕様どおり成功する。
- #10 は `/raid rebuild` のコマンド応答までの実時間と、前後の `/tps` を `notes` に残すだけ。TPS の閾値判定はしない。
- 実DB・`playerdata`・`bags.yml`・本番・既存検証サーバーは使わない。ボットは `fugubot1` のみ。

## 9. 環境と禁止事項

- **新規の使い捨て環境**（新しいフォルダ・ポート・ワールド/DB）。既存検証サーバー（`C:\Users\12100f\Desktop\26.2`）を使わない。
- 実DB、`playerdata`、`bags.yml` をコピー・上書き・移行しない。
- 本番 `26.2 - コピー`、playit、秘密、`secrets/`、`ai-worker/` を触らない・読まない。
- ボットは `fugubot1`〜`fugubot3` のみ。人の op 名をボットやテストに使わない。OP が必要な確認は使い捨て環境で `fugubot1` 等に付与する。
- 危険テストは他のプレイヤーが居ない状態で行う。
- ワールド削除は使い捨て環境の破棄時だけ。実ワールドを消さない。
- 失敗（WARN の失敗系を含む）は FAIL として残す。
- コミットはユーザーの明示指示があるまでしない。`distribution/resourcepack/FuguGachaTickets.zip` は毎回外す。

## 10. Roll back

| 対象 | 方法 |
|---|---|
| コード | このバッチの変更を revert |
| 設定 | `raid.enabled: false` に戻す（既定へ） |
| 権限 | `plugin.yml` の既定を戻す。既存サーバーは `permissions.yml` 等の上書きも確認 |
| DB | **変更なし** |
| ワールド | 使い捨て環境の `fugu_raid` のみ破棄。本番・実ワールドは削除しない |
| 進行中レイド | ロールバック前に参加者を `/raid leave` で退出させる。退出不能ならサーバー停止→使い捨て環境ごと破棄 |

## 11. 安全側の挙動

| 場面 | 挙動 |
|---|---|
| `raid.enabled` が false / 未設定 / 不正 | 無効。ワールドを生成しない。コマンドは「無効」で返す |
| 権限が無い | 拒否。管理情報を出さない |
| 参加者がいる再生成 | 拒否。既存レイアウトと進行中レイドを壊さない |
| 参加者判定が不明 | **再生成しない**（安全側） |
| ワールド生成失敗 | 例外をログに出し、参加者を元の位置へ戻す。再試行しない |
| 戦利品 | 現状のバニラ dungeon loot を維持（L-3） |
| 判断に迷う | レイドを開始しない・再生成しない |

## 12. 完了条件

- [x] `raid.enabled: false` が新規の既定。旧 `enabled` も読める。両方ある場合は `raid.enabled` が優先。（単体済み）
- [x] 本番・新規インストールで既定無効。無効時はワールドが生成されない。（コード・単体・ライブ済み。`raid-default-off` 2回）
- [x] 非OPが `/raid test` を実行できない。検証でも管理者限定。（コード・単体・ライブ済み。`raid-safety-gate` 2回）
- [x] 戦利品チェストが残り、バニラ dungeon loot が入っている。（コード変更なし・単体・ライブ済み。`items=15`）
- [x] 参加者がいる `/raid rebuild` と seed 付き join の再生成が拒否される。（コード・単体・ライブ済み）
- [x] 参加者ゼロの再生成だけが成功する。（コード・単体・ライブ済み。seed=888）
- [x] stage スクリプト・ワールド削除・`clearArea` バッチ化・本番配備を**していない**。
- [x] 単体と `raid-safety-gate` が同一ビルドで2回連続PASS。→ **2026-11-14 独立検証でPASS**（単体27件、`raid-default-off` 2回、`raid-safety-gate` 2回。同一jar）。
- [x] evidence に commit / jar SHA256 / 起動ログ / 2回の結果 / 失敗 / TPS 計測が揃っている。→ `distribution/spikes/evidence/live-test/20261114-b133-raid-safety-gate-verification.md` と同時刻のJSON/ログ。
- [x] 本番・実DB・`playerdata`・`bags.yml` を触っていない。**本番配備はしていない。**

> **2026-11-14 追記**: 上記を独立検証で確認したため **CLOSED**。ステージ・本番配備・コミットは未実施。

## 13. 結果

**CLOSED（2026-11-14）。実装・単体・ライブまで完了。ステージ・コミットは未実施。**

| 項目 | 結果 |
|---|---|
| 判定 | **CLOSED（2026-11-14）** |
| 実装日 | 2026-11-14 |
| 対象commit | 未コミット（作業ツリー。HEAD は `81c5ada`） |
| jar SHA256 | `7d3eb9dff3c77277e72d000593351ae40246022e321f26129878ea0e5d4c7205`（`FuguRaid-0.1.0-RAID.jar`、34,864 bytes）。4回のライブすべてで同一jar |
| 単体 | `:fugu-raid:test` **PASS 27件 / 失敗0**（`--rerun-tasks` で再確認） |
| ライブ 1回目 | `raid-default-off` **PASS**（[20261114-201404-raid-default-off.json](../../distribution/spikes/evidence/live-test/20261114-201404-raid-default-off.json)）/ `raid-safety-gate` **PASS**（[20261114-201502-raid-safety-gate.json](../../distribution/spikes/evidence/live-test/20261114-201502-raid-safety-gate.json)） |
| ライブ 2回目 | `raid-default-off` **PASS**（[20261114-201438-raid-default-off.json](../../distribution/spikes/evidence/live-test/20261114-201438-raid-default-off.json)）/ `raid-safety-gate` **PASS**（[20261114-201540-raid-safety-gate.json](../../distribution/spikes/evidence/live-test/20261114-201540-raid-safety-gate.json)） |
| 失敗と対処 | ライブの失敗なし（4回とも `newErrorCount=0`、`fuguOrViaErrorCount=0`）。単体のコンパイル失敗1件は実装時に修正済み |
| `clearArea` の TPS | rebuild **39ms / 42ms**。前後TPSは **19.3→19.3** / **19.9→19.9**（1m/5m/15m同値） |

### 独立ライブ検証（2026-11-14）

- 環境: 新規 `C:\Users\12100f\AppData\Local\Temp\opencode\b133-raid-verify`。port **1137**、RCON **25575**（実行中だけ）。Paper 26.2-87（`3ab75366...b906`）、Java 25.0.4、Node v24.19.0。FuguRaid単体＋ハーネスが実行中だけ置くVia 5.12.1。Media / Discord / 秘密は不使用。
- 実行: `raid-default-off`（2回）→ `raid-safety-gate`（2回）。`-Target` を毎回明示し、既定の検証サーバーは使わない。`-Stage` / `-KeepServer` なし。
- 既定off: 初回起動で `raid.enabled: false` のconfigが生成され、2回とも `fugu_raid` は未生成。`fugu_raid` ディメンションの作成時刻は後続の20:15:13。
- 有効時: 非OPの `/raid test 12345` は「このコマンドは管理者専用です。」で拒否。OPで `seed=12345 modules=12 chests=2 players=1`。チェスト `36,64,4` は `LootTable=simple_dungeon`、開封で `items=15`。
- レイド内: `/raid rebuild 999`・`/raid rebuild 998`・`/raid test 777` の3回とも拒否。seed/modules/chests/players 不変。
- 退出と再生成: `/raid leave` の戻り距離 **0.0**。参加者ゼロの `/raid rebuild 888` は成功し `seed=888 modules=12 chests=2 players=0`。
- 後始末: `server.properties` / `ops.json` / `FuguRaid/config.yml` は実行前後でバイト一致。Via jar削除済み。終了後のJavaプロセスなし。
- 証拠: `distribution/spikes/evidence/live-test/20261114-b133-raid-safety-gate-verification.md` と、同時刻の `raid-default-off` / `raid-safety-gate` のJSON・paperログ・consoleログ。

### 実装内容

1. **既定offとキー**: `config.yml` は `raid.enabled: false`。旧 `enabled` は `raid.enabled` が無いときだけ読む。両方あれば `raid.enabled` 優先。未設定・不正型は false。`RaidConfig.readEnabled(ConfigurationSection)` に純粋化して単体テスト。
2. **admin限定**: `plugin.yml` の `fugu.raid.use` / `fugu.raid.admin` を既定 `op`。コマンド自体の `permission` は外し、コードで `fugu.raid.admin` を確認（`fugu.raid.use` は既存のエレベーター判定用に残す）。`/raid test|map|rebuild` は admin のみ、`/raid leave|status` はレイド内プレイヤーに許可。非OP・非参加者に管理情報を出さない。GUI/メニューは追加していない。
3. **無効時**: プラグインはワールドもイベントも作らず、コマンドだけ登録して全サブコマンドに「レイドは無効です（raid.enabled=false）」を返す。`RaidWorldService` は生成されないためワールドが作られない。
4. **再生成ガード**: `RaidWorldService.rebuild` は `raidPlayerCount() > 0` なら何もせず false。`/raid test <seed>` は参加者がいる場合に再生成せず拒否メッセージ。`/raid test`（seedなし）も未生成時に参加者がいれば拒否。管理者も例外なし。`RaidRegenerationGuard.canRegenerate` は 0 のみ true、負数（不明）は false。
5. **戦利品**: `SIMPLE_DUNGEON` とシード付きチェスト2個の仕様は変更なし。`clearArea` のメインスレッド処理、ワールド削除、3×4レイアウト生成も変更なし。`RaidLoot` に定数とseed計算を移して「空にしていない」ことを単体で固定。
6. **その他**: seed引数が不正なときにランダムseedで再生成していた挙動を、メッセージを出して中止するよう修正（安全側）。生成中の例外はコマンドで捕捉してログ＋プレイヤーへ失敗メッセージ。

### ライブ確認事項（2026-11-14にすべて確認済み）

1. 既定offの新規環境で `/raid test` が「無効」を返し、`fugu_raid` ワールドが作られないこと（`raid-default-off`）。
2. 有効環境で非OPが拒否され、OPが seed=12345 で modules=12・chests>=1 を生成すること（`raid-safety-gate`）。
3. チェストの `LootTable=minecraft:chests/simple_dungeon` と、開封できた場合の中身>0。
4. レイド内で `/raid rebuild` と `/raid test <seed>` が拒否され、seed=12345・modules=12・chests が変わらないこと（連打を含む）。
5. `/raid leave` の戻り位置、参加者ゼロの `/raid rebuild` 成功、`clearArea` の所要msと前後TPSの記録。
6. 同一ビルドで2回連続PASSとevidence（jar SHA256・起動ログ・結果・TPS）。

上記1〜6は独立ライブ検証で確認済み。実測値は前節と `20261114-b133-raid-safety-gate-verification.md` に記録した。

### 設計上の注意（このバッチで残すもの）

- **YAMLの空値**: `raid.enabled:`（空）は Bukkit の YAML ローダがキーごと落とすため「明示null」と「未設定」を区別できない。旧 `enabled` がある環境ではフォールバックする。値のある不正型は false。新規インストールは旧キーが無いので既定 false。
- **`/raid status` の拒否文言**: 非OP・非参加者には「レイドの中にいません。」を返す（管理情報を出さないための共通文言）。管理情報は admin かレイド内のみ。
- **seed付きjoinの挙動**: 参加者がいる場合は「既存レイアウトへ黙って入れる」のではなく拒否する（C-3の第一候補）。`/raid test`（seedなし）で既存レイアウトに入るのは許可。
- **`fugu.raid.use`**: コマンドの前提権限ではなく、エレベーターのジャンプ判定に残る。既定 `op` のため、非OPがレイド内に居てもエレベーターは使えない（leave/statusは使える）。

**既知の残存リスク（このバッチ後も残る）**:
- ライブの非OP拒否は `/raid test` のみを確認した。`/raid map` / `/raid rebuild` の非OP拒否は単体テスト（`RaidAccessTest`）で固定されており、ライブのシナリオには含まれていない。
- `clearArea` の 39ms / 42ms はアイドル状態の実測。負荷時・大人数時の上限は測っていない。
- `clearArea` は依然メインスレッドで約5.4〜5.8万ブロックを処理する。管理者限定でも重い。P2 のバッチ化は別計画。
- 管理者が誤って参加者を残したまま再生成しようとした場合は拒否するが、サーバー停止・強制終了時のセッション復元は無い。
- レイドの公開（非OP）は未定。公開するなら G1 と、抽出・死亡・報酬の仕様が必要。
- 本番へ `FuguRaid.jar` を入れるかは B-092b の判断。stage は今回触らない。
- ワールド `fugu_raid` の削除・移行は未実装。使い捨て環境以外では作らない運用で回避する。

### 進捗投稿（2026-11-14）

- 実行検討: `progress-report.ps1` の dry-run を `-Scenario raid-default-off` / `raid-safety-gate` で実施。両シナリオの実証拠を発見できた（各 1 件、最新 PASS）。
- 送信: **保留（未送信）**。この作業 worktree には `secrets/progress-report/` が無く、`KIMI_API_KEY` / `FUGU_WEBHOOK_DEV` / `FUGU_WEBHOOK_FRIENDS` も未設定のため、Kimi 生成も Discord 投稿もできない。**偽装せず保留**。CLOSED 判定は維持する。
- 参考: レポートは計画書の `## 13. 結果` を拾わず（`## 結果` のみ）、goal/result が空になる。実投稿するときは main workspace の secrets と、必要なら見出しの調整が要る。

## 14. 実装チャットへの依頼文

```text
B-133 RAID SAFETY GATE を開始してください。計画書は docs/batches/B-133-RAID-SAFETY-GATE.md。

最初にやること:
1. 計画書 §3 のロックを守る。既定false、検証でもadmin限定、戦利品は残す、参加者がいる再生成は拒否、raid.enabled 優先＋旧enabled互換。
2. C-1〜C-3 だけを fugu-raid 内で順次実装する。stageスクリプト・ワールド削除・clearAreaバッチ化・本番配備は触らない。
3. 無効時はワールドを生成せず、全サブコマンドを「無効」で返す。leave/status で退出不能にしない。
4. 戦利品チェストは現状の SIMPLE_DUNGEON を維持し、空にしない。
5. 単体は :fugu-raid:test。ライブは新規の使い捨て環境で fugubot1〜3のみ。実DB・playerdata・bags.yml・本番・既存検証サーバーを使わない。OP確認は使い捨て環境のボットに付与する。
6. 2回連続PASSを確認し、TPS計測と結果・証拠を計画書に追記する。コミットは指示があるまでしない。
```
