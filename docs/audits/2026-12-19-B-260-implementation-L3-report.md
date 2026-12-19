# B-260 実装レーン L3 報告（設定・コマンド）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / サブエージェント）
- セッションID: `ses_d75c50408ffeybv11XsNkQzxZL`
- 状態: 実装完了（コンパイル確認は L2 未実装 API のため保留）

## 変更ファイル（L3 担当5件のみ）
- `fugu-jukebox/src/main/java/dev/fugu/jukebox/config/JukeboxConfig.java`
- `fugu-jukebox/src/main/resources/config.yml`
- `fugu-jukebox/src/main/java/dev/fugu/jukebox/cmd/JukeboxCommand.java`
- 新規 `fugu-jukebox/src/test/java/dev/fugu/jukebox/config/JukeboxConfigMobHeadbangTest.java`
- 新規 `fugu-jukebox/src/test/java/dev/fugu/jukebox/cmd/JukeboxCommandHeadbangTest.java`

## 実装要点（計画書 §3.4・§3.6・§3.7・§4.3）
- config: 既存4キー不変。新規12キー追加。既存コンストラクタ2本は新マスタへ委譲（既定 `true/true/0.62/90/null`）。新引数順は末尾 `hologramEnabled` 後に `allowTamedPets, allowNamedVillagers, hypeThreshold, phaseSpreadMs, groups`。
- 読み込み規則: 欠損→既定値／`allow-*`・`groups.*` は `contains`＋`isBoolean` で型不正→false／`hype-threshold` は `Number` 有限のみ（NaN/Inf/文字列→0.62、`clampDouble` 不使用、0..1 clamp）／`phase-spread-ms` は `contains && isInt` のみ（`120.0` Double・小数・文字列→90、0..250 clamp）／groups 親節欠損→全true、存在して非セクション→全8グループfalse。
- コンストラクタ正規化（threshold 非有限→0.62、spread 0..250、groups Map null・値 null→欠損 true、未知キーは捨てる）。getter 5本追加、`mobHeadbangGroups()` は小文字8キー固定 unmodifiable `Map<String,Boolean>`（`MobGroup` 非 import、Service 側変換）。`config.yml` にコメント付き追記。
- コマンド: `resolveHeadbangAction` 純関数（引数なしトグル、`on|off|true|false` は equalsIgnoreCase で保存＋sync、`status` 読み取り専用、未知→設定不変で使い方、第2引数のみ判定）。`formatHeadbangStatus` 純関数（プリミティブ引数・BeatView 非依存）で §3.7 の6項目（「名前付き村人・行商人」、座り・保護PDC/タグ付き商人NPCは許可設定でも除外の明記、グループ別ON/OFF、閾値・位相幅、再生中表示）。第6項目は自分が所有する非pausedの有効再生かつ設定ONかつ `latestBeatForSession` 非nullのときのみ表示（paused/停止/設定OFF/null は省略）。セッション解決は `PlaybackManager.findByOwner` 先頭一致。本番依存は `HeadbangDeps` シームに集約（テスト用フェイク注入可）。`latestBeatForSession` の戻りは `var` で受け L1 の `BeatView` 型を import しない。タブ補完 `on/off/status`、`sendHelp` 更新、`PLAYER_SUBS` 不変。
- テスト: config（欠損既定・明示値・allow型不正→false・threshold clamp/文字列/NaN/Inf→0.62・spread `120.0`/小数/文字列/Long→90・clamp・groups子要素型不正・親節非セクション→全false・コンストラクタ正規化・unmodifiable・旧コンストラクタ2本委譲値）、コマンド（純関数6項目・再生なし省略・BPM表記・status/未知引数で `updateSettings`/`sendSettingsSync` 非呼出を回数付きフェイクで明示・paused/null-beat/設定OFF省略・VANILLA_DISC表示・on/off/true/false/トグル/余分引数回帰・タブ補完）。

## テスト実行
- コマンド: `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-jukebox:test --rerun-tasks --no-daemon`
- 結果: **FAIL（コンパイル停止・テスト未実行）**。エラーは1件のみ: `JukeboxCommand.java:490` の `plugin.headbangService().latestBeatForSession(sessionId)` が `MobHeadbangService` に未実装（L2 担当）。他にコンパイルエラーなし。指示どおり再実行せず自己検証も未実施。

## L2 への引き継ぎ
- `MobHeadbangService.latestBeatForSession(String)`（返却 `MobHeadbangBeatAnalysis.BeatView` または null）を §4.5 どおり実装する。
- コマンド側は設定OFF・paused を二重ガードするが、§3.5 どおり対象外セッションを毎 tick 削除する前提。VANILLA_DISC もフォールバック BeatView をキャッシュに載せる（再生中として表示するため）。
- `JukeboxConfig.mobHeadbangGroups()`（小文字8キー、`default` 含む）から `Set<MobGroup>` へ変換する。config・threshold・spread は正規化済み。
- L2 完了後に指揮官が `:fugu-jukebox:test --rerun-tasks --no-daemon` を再実行し、config 実値での `/jb headbang status` 表示を確認する。

## 判断に迷った点（実装者記録）
- `findByOwner` 先頭一致を採用（先頭の自セッションが paused でも別セッション再生中なら第6項目省略、前例どおり）。
- グループMapコンストラクタ入力は小文字完全一致のみ有効キー、大文字は未知キーとして捨てる。
- spread の Long 値は `isInt` 仕様に基づき型不正（→90）としてテスト固定。
- 表示値表記（半径・閾値は `24.0`/`0.62` そのまま、BPM は整数値切り捨て）は文字列形式未固定のためこの形。
- `HeadbangDeps` シームは final クラス中心の既存テスト構成で「呼ばないこと」を明示検証するために導入。
