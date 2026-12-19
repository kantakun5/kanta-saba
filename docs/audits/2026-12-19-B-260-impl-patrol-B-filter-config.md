# B-260 実装後 独立パトロール②（フィルタ緩和・安全・config・コマンド）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d75b704e4ffdAx4AMztELsvudN`
- 対象: 実装コミット `3630cff8` のうち `MobHeadbangFilter.java`, `JukeboxConfig.java`, `config.yml`, `JukeboxCommand.java`, `MobHeadbangFilterTest.java`, `JukeboxConfigMobHeadbangTest.java`, `JukeboxCommandHeadbangTest.java`
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=0 / P3=3）

## 重大度別指摘表

P0: なし ／ P1: なし ／ P2: なし

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3 | `fugu-jukebox/src/main/java/dev/fugu/jukebox/cmd/JukeboxCommand.java:580-588`、`JukeboxCommandHeadbangTest.java:191-202` | `formatBpm` は非有限→`120`、整数値→小数なし、それ以外（例 `128.5`）はそのまま表示する。L3 報告の「BPM は整数値切り捨て」との文言がずれる（小数部は切り捨てていない）。計画書 §3.7 は `BPM <n>` で表記形式を未固定のため受入影響はない | 文言を「整数値は小数なし、小数値はそのまま」に直すか、切り捨て仕様に寄せる場合は `formatBpm` とテスト期待値を揃える |
| P3 | `JukeboxConfigMobHeadbangTest.java`（該当ケースなし） | `fromBukkit` 経由の threshold `-Infinity`、大文字グループキー（例 `QUAD`）の破棄、threshold/spread の boolean 型不正が未テスト。いずれもテスト済みケース（NaN/+Infinity、`bogus` 破棄、`120.0`/文字列→90）と同じコード経路であり実装自体は仕様どおり | 境界ケースとして数行追加する（任意） |
| P3 | `JukeboxCommandHeadbangTest.java`（該当ケースなし） | `formatBpm` の非有限→`120` 分岐（`JukeboxCommand.java:581-582`）と曲名 null→空文字（`:565`）が未テスト | 純関数テストに1件ずつ追加する（任意） |

## 確認した整合点（要点）

### フィルタ（`MobHeadbangFilter.java`）
- `EligibilityOptions`（:100-102）は `DEFAULT=(false,false)` の厳格既定。`isEligible(c,options)`（:112-115）と新6引数 `selectForTick`（:247-249）はいずれも静的メソッド冒頭で null→DEFAULT 正規化を持つ。
- 緩和は `tamed && !allowTamedPets`（:136-138）と `villagerOrTraderWithCustomName && !allowNamedVillagers`（:139-141）の2条件のみ。座り・乗車・乗客・リード・睡眠・無敵・ボス・AIなし・silent（:122-132）、種別除外（:142-147）、PDC（:148-158）、タグ（:159-169）、alive/valid・entityId null（:116-121）はすべて継続除外され、緩和ONでも優先される。
- 既存 `isEligible(c)` は DEFAULT 委譲（:108-109）、既存3引数（:188-193）→4引数（:221-228）→6引数（:239-299）の委譲チェーンで厳格＋全グループ有効を維持。
- `isGroupEnabled`（:202-213）は `c==null→false` を先判定し、`enabledGroups==null→全有効`、空→全除外（fail-closed）。未知種別は `classify` の DEFAULT 判定に委ねる。
- 走査順は dedup（:275-277）→`scannedCount++`（:278）→`isEligible`→グループ判定（:279）で、グループ除外候補も scan 256 に計上。距離同点は `List.sort` の安定性により入力順（:283）。安全上限定数（32/64/256/24.0/0.18、:19-24）と PDC/タグ/種別除外集合（:26-40）は差分で不変。
- `MobHeadbangFilterTest` の既存アサーション（旧1〜189行相当）は差分上すべて不変で、追加は末尾への純追加のみ。

### config（`JukeboxConfig.java`、`config.yml`）
- 既存4キーの読み取り（:411-416）と既定値・`config.yml` 記述（:64-68）は不変。新12キーの読み込み規則（欠損→既定、型不正→安全側）は `readMobHeadbangBoolean`（:637-640）、threshold の Number 有限のみ採用＋0..1 clamp・`clampDouble` 不使用（:642-653、`normalizeMobHeadbangHypeThreshold` :614-618 で非有限→0.62 を保証）、spread の `contains && isInt` のみ採用＋コンストラクタ 0..250 clamp（:423-425、:300）、groups 親節欠損→全true／非セクション→全8 false（:655-664）が計画書 §3.4・§4.3、設計メモ §2.4 と一致。
- コンストラクタ正規化（:299-301）: threshold 非有限→0.62、spread clamp、groups は Map null・値 null→欠損 true、未知キーは8キー走査で破棄、unmodifiable `Map<String,Boolean>`（:620-627）。`MobGroup` への依存はなく、getter 5本（:705-709）が揃う。
- 旧コンストラクタ2本とも新マスタへ既定値委譲（短縮形 :133-145 は `allowInsecureRemoteHttp=false`、長形 :189-201 は同引数を保持）。新引数順は `hologramEnabled` 後の `allowTamedPets, allowNamedVillagers, hypeThreshold, phaseSpreadMs, groups`（:242-247）で計画書どおり。`config.yml:69-86` のコメント付き追記も既定値と一致。
- テストは欠損既定・明示値・allow 型不正→false・threshold clamp/文字列/NaN/+Inf→0.62（`0.0` でないことも検証）・spread の `120.0`/小数/文字列/Long→90 と clamp・groups 子要素型不正・親節非セクション→全false・コンストラクタ正規化・unmodifiable・旧2コンストラクタ委譲を網羅し、期待値は仕様リテラルで実装写経ではない。

### コマンド（`JukeboxCommand.java`）
- `resolveHeadbangAction`（:407-421）は引数なし→トグル、`on|off|true|false` と `status` を `equalsIgnoreCase`、第2引数のみ判定、未知→USAGE。`handleHeadbang`（:427-455）は STATUS/USAGE では `updateSettings`/`sendSettingsSync` を呼ばず、ON/OFF/トグルでは保存＋sync＋「モブヘドバンを ON/OFF にしました」を維持（旧コードの「未知引数→OFF」扱いは計画書どおり安全側に変更）。
- `formatHeadbangStatus`（:533-570）は6項目（ON/OFF、半径/per-session/global、ペット・「名前付き村人・行商人」＋「座り・保護PDC/タグ付き商人NPCなどは許可設定でも除外」明記、グループ8種 ON/OFF、閾値・位相幅、第6項目）。第6項目の条件（:503-514）は設定ON・`findByOwner` のセッションが非paused・beat 非null のときのみ表示し、paused/停止/OFF/null では省略。VANILLA_DISC のフォールバック BeatView も表示可能。
- タブ補完は `on/off/status`（:897）、`sendHelp` 更新済み（:947）、`PLAYER_SUBS` 不変（:49-53）。テストは status/未知引数で update/sync 呼出回数0を明示検証し、paused・null-beat・設定OFF の省略、PLACED/VANILLA_DISC 表示、on/off/true/false/トグル/余分引数の回帰を網羅。

### 安全・範囲
- 対象範囲内の import は同一モジュール内のみで他モジュール依存追加なし。`git diff 8df60379..3630cff8 --name-only` 上 `docs/STATUS.md`、`docs/NEXT-CONTEXT.md`、`pins.json` は含まれず本番非接触も確認。

## 実装担当判断メモへの評価
- `findByOwner` 先頭一致（先頭が paused なら別セッション再生中でも省略）: 妥当（計画書 §2・§3.5および再パトロール総括#9で仕様固定済み）。
- groups 大文字キー破棄: 妥当（小文字8キー固定・未知キー破棄の帰結）。
- spread の Long 値→90: 妥当（`contains && isInt` 固定どおり）。
- 表示値表記（24.0/0.62、BPM）: 概ね妥当。報告文言「切り捨て」とのずれのみ P3。
- `HeadbangDeps` シーム: 妥当（本番委譲は旧経路を忠実に写し、テスト側フェイクで非呼出を回数検証可能。サービス側 BeatView 型を import せずレーン分離の目的に合致）。

## 確認範囲・未確認点
- 確認範囲: 対象コミット `3630cff8` の差分（対象7ファイルに限定）、計画書 §2・§3.3・§3.4・§3.6・§3.7・§3.8・§4.3・§4.5、設計メモ §2.3–2.5、再パトロール総括、L3 報告および L2 報告の L3 修正履歴。ファイル編集・ビルド/テスト実行は未実施（静的照合のみ）。
- 未確認点（範囲外）: `PlaybackManager.findByOwner` の実挙動、`MobHeadbangChoreography.classify` の詳細、`MobHeadbangService.latestBeatForSession` のキャッシュ投入、Bukkit `isInt` の実行時挙動。
