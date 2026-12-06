# TAB seed の適用（B-134-D）

状態: **seed・差分/適用スクリプト・静的テストまで実装済み。実機TAB/PAPI・stage・本番・コミットは未実施。**
最終更新: 2026-11-15

対象: `distribution/configs/tab/groups.yml`、`distribution/scripts/test-tab-seed.ps1`、`distribution/scripts/tab-groups-diff.ps1`、`distribution/scripts/apply-tab-groups.ps1`。
計画: [B-134](../batches/B-134-TAB-DATA.md) §15.4。

---

## 1. 何を出すか

通常のプレイヤー一覧は、次の列を出す。

```text
[Discord presence] MC名 [戦闘職] [Jobs代表 +他件数] [現在地]
```

| 部分 | 実装 |
|---|---|
| `[presence]` | `tabprefix: "&8[&b%fugutab_row_presence%&8] "` |
| `MC名 [戦闘職] [Jobs代表 +他件数] [現在地]` | `customtabname: "%player% &8[&7%fugutab_row_class%&8] &8[&7%fugutab_row_jobs%&8] &8[&7%fugutab_row_coords%&8]"` |

- **戦闘職**: `fugutab_row_class`。クラス名だけで、Lvは作らない。未選択は `—`、取得不可は `?`、非公開は `非公開`。
- **Jobs**: `fugutab_row_jobs`。代表1つ＋他件数（例 `鉱夫 Lv12 +3`）。未加入は `—`、取得不可は `?`。`jobsr` の長いraw文字列は並べない。
- **現在地**: `fugutab_row_coords`。Coreの `coords-visible-worlds` に**明示した通常NORMAL world**だけ座標を出す。それ以外・custom world・spectator・vanish・OP invisibleは `非公開` または行除外。
- **共同状態は非表示**: U-1が未定義のため `row_coop` は使わない。
- **cash / 生涯XPは一覧に出さない**: detail（hoverした1人）だけ。B-135の担当。
- `row` / `row_vc` / `row_afk` / `name` はseedでは使わない。VC/AFKは承認一覧の対象外。名前はTAB組み込みの `%player%`（snapshot待ちの空名を避ける）。

**現在地を実際に見せるには `coords-visible-worlds` が必要。** 既定は `[]` なので、設定しない限り全員 `非公開` のまま。world名の追加はCoreの設定作業で、本番設定は別途ユーザーのOKが要る。

## 2. tabprefix と tagprefix は別機能

| キー | 変わるもの | 今回 |
|---|---|---|
| `tabprefix` | **TABのプレイヤーリスト**の行頭 | `%fugutab_row_presence%` を出す |
| `tagprefix` | **頭上のネームタグ** | 従来の `&8[&b%fugudiscord_presence%&8] ` を維持（空にしない） |

B-134の今回の変更はTABのプレイヤーリスト（`tabprefix` / `customtabname`）だけ。頭上のネームタグは既存のDiscord presence表示のままにする。`tagprefix` はopt-out時に `hidden` を返す既存placeholderで、Discord状態そのものは出さない。

stageでは `tagprefix` を触らない。既存サーバーへseedを全置換する場合だけ、`tagprefix` が独自カスタムだと消えるため、適用スクリプトは **WARNING** を出し、backup後に明示操作させる。

## 3. placeholder の実装と読み方

- identifier は **`fugutab`**。難易度用の `fugu` は使わない。
- 行の通常placeholderは **非同期**で呼ばれる。`FuguTabExpansion.onPlaceholderRequest` は Bukkit の `Player` からUUIDだけを取り、**main thread が1秒周期で作った不変snapshot** と provider のメモリキャッシュだけを読む。`Bukkit.getPlayer` / `getLocation` / `getInventory` / DB / playerdata は呼ばない。
- そのため **`%sync:` は使わない**。main threadタスクをplaceholderの数だけ増やさない。
- 未対応paramと `null` は空文字を返す。TAB設定側は空または固定のマスクを使う。placeholder名をliteral表示しない。
- 戦闘職・Jobs・現在地は `fugutab` の行fieldを使う。`fugudiscord_presence` は `tagprefix`（nametag）だけ。
- 実装パス:
  - `fugu-core-api/src/main/java/dev/fugu/api/tab/`（型・結合・wire）
  - `fugu-core-plugin/src/main/java/dev/fugu/paper/tab/FuguTabExpansion.java`（`fugutab`）
  - `.../TabAggregationService.java`（1 target分だけ結合、cash/XPは行から除外）
  - `.../TabFieldText.java`（`未定` / `非公開` / `—` / `?` の表示）
  - `.../TabCoordinatesSource.java` / `TabCoordinatePolicy.java`（座標の公開制御）
  - `fugu-rpg/.../tab/RpgTabSource.java`（Jobs代表・生涯XP・AFK）
  - `fugu-combat/.../tab/CombatTabSource.java`（戦闘クラス名のみ、Lvなし）
  - `fugu-discord-hub/.../presence/PresenceViewService.java`（presence / VC）
  - `fugu-discord-hub/.../presence/FuguDiscordExpansion.java`（`fugudiscord_presence`、tagprefix）

### Jobs の注意

- Jobs Reborn のPAPI identifierは **`jobsr`** だけ。`jobs` と書かない。
- `%jobsr_user_jobs_clean%` の0職は **`None`**。`None` を job 名として扱わず、Jobsの取得statusで未加入（`—`）を決める。取得不可は `?`。
- seedは `fugutab_row_jobs` を使う。これはRPG側の代表Jobs（略名＋Lv＋他件数）で、`jobsr` のraw文字列をそのまま並べない。

## 4. stage の挙動（上書きしない）

`distribution/scripts/stage-prod-26.2.ps1` は `plugins/TAB/groups.yml` が**存在しないときだけ**seedをコピーする。既存ファイルはstagingでは触らない。

```powershell
if ((Test-Path $GroupsSeed) -and -not (Test-Path $GroupsOut)) { Copy-Item $GroupsSeed $GroupsOut -Force }
```

seedを既存ファイルへ反映したい場合は、自動では行わず §5 の明示操作を使う。

## 5. 差分・backup・適用

### 5.1 静的テスト（Target不要）

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\test-tab-seed.ps1
```

確認内容: UTF-8/BOMなし、CRLF、タブ文字なし、`|` 仕切りなし、`_DEFAULT_` だけ、キーは `tabprefix` / `tagprefix` / `customtabname` のみ、`%` の対応、`%sync:` なし、`fugucoords` なし、`jobs` 誤記なし、`%jobsr` rawなし、`None` をliteralにしない、`tagprefix` が空でなく従来のpresenceを維持（opt-outは `hidden`）、`customtabname` が名前＋戦闘職＋Jobs＋座標、cash/生涯XPなし、共同状態/VC/AFKなし、使用placeholderが `FuguTabExpansion` / `FuguDiscordExpansion` のソースに実在、stageの「無いときだけコピー」ガード。

### 5.2 差分（読み取りのみ）

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\tab-groups-diff.ps1 `
  -Target 'C:\Users\12100f\Desktop\26.2'
```

- `groups.yml` が無い → `STATE missing`、exit 3（stageならseedされる）。
- 同一 → `STATE identical`、exit 0。
- 差分あり → hash・BOM・行diff・targetだけにあるキーを表示、exit 2。
- 書き込みは一切しない。
- 本番パスは `-AllowProduction` が無いと拒否する。**本番はユーザーの明示OKがあるときだけ。**

### 5.3 適用（backup必須）

**サーバー停止中に行う。** 起動中に置き換えると、TABの保存や `/tab reload` で上書きされる可能性がある。

```powershell
# まず差分を見る。既存カスタマイズを確認する。
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\apply-tab-groups.ps1 `
  -Target 'C:\Users\12100f\Desktop\26.2'

# 差分を確認した後だけ。既存ファイルは backup してから置き換える。
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\apply-tab-groups.ps1 `
  -Target 'C:\Users\12100f\Desktop\26.2' -ReplaceExisting -ConfirmApply
```

- `-ConfirmApply` が無いと何も書かない。
- 既存ファイルがseedと違う場合、`-ReplaceExisting` が無いと**置き換えず拒否**する（既存カスタマイズを守る）。
- target だけにあるtop-level group（例 `admin`）や `_DEFAULT_` の追加キー（例 `tabsuffix`）は **WARNING** に出す。置き換えるとそれらは消えるので、必要なら手で移すか適用を中止する。
- 既存 `tagprefix` がseedと違う場合も **WARNING** に出す。`tagprefix` は頭上のネームタグなので、プレイヤーリストだけの変更に見せない。
- 置き換えるときは `plugins/TAB/groups.yml.bak-yyyyMMdd-HHmmss` を作り、hashを検証してから一時ファイル経由で置き換える。
- 反映後のhashがseedと一致しなければ例外にする。
- ファイルが無い場合は `-ConfirmApply` だけでseedをコピーする（stageと同じ結果）。
- 本番パスは `-AllowProduction` が無いと拒否する。

### 5.4 戻す

```powershell
Copy-Item -LiteralPath '<backup path>' -Destination '<Target>\plugins\TAB\groups.yml' -Force
```

サーバー停止中に戻し、TABを `/tab reload` するか再起動する。B-134では実Targetへの適用・戻しはまだ行っていない。

## 6. 実機で未確認のこと

- TAB 6.1.0 の実機で `%fugutab_row_presence%` / `%fugutab_row_class%` / `%fugutab_row_jobs%` / `%fugutab_row_coords%` が**行の対象者**の値になること（B-134-0の使い捨てスパイクではrelational/通常placeholderの対象者を確認済み。製品jar＋seedの組合せは未確認）。
- FuguCore の `tab-enabled` / `tab-expansion-enabled` が有効で、PAPIに `fugutab` が登録されること。無効・旧jarだとplaceholderがliteralのまま残るので、**その状態でseedを適用しない**。
- **`coords-visible-worlds`**: 既定 `[]` では現在地は全員 `非公開`。表示するには通常NORMAL worldを明示する。NETHER/END/custom worldは対象にしない。本番設定は別作業。
- `未定` / `非公開` / `—` / `?` の表示、opt-out、VC、AFK、Jobs、座標の実機2回連続PASS。
- Jobsが停止中の `?`、0職の `—`、代表1つ＋他件数の実表示。
- 20人規模の負荷、クライアントの折返し・見た目（最終合否はユーザー）。
- stage→既存 `groups.yml` が不変であること、diff→backup→apply→restoreの実機手順。

## 7. 配備順（注意）

1. `FuguCore`（`dev.fugu.api.tab` と `fugutab` expansion入り）を先に置く。
2. `FuguDiscordHub` / `FuguRpg` / `FuguCombat` は Core の後。Hubは `depend: [FuguCore]`。
3. `%fugutab_row_presence%` / `%fugutab_row_class%` / `%fugutab_row_jobs%` / `%fugutab_row_coords%` が解決することを確認してから `groups.yml` を適用する。
4. 現在地を出す場合だけ `coords-visible-worlds` にworldを明示する（作業は別）。
5. TAB 6.1.0 と PlaceholderAPI 2.12.3 の版は固定のまま（`distribution/artifacts.lock.json`）。
6. B-135（CompanionのTAB操作）と B-136（送金）は別バッチ。このseedはclient protocolを変えない。
