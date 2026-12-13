# B-236: 導線再編 Wave A — `/menu` 9 カテゴリ完全整理・コマンド衝突解消・`H` メニュー＆右端キーバインド再配置

> **監査指摘を反映した修正版**: `C:\Users\12100f\Desktop\監査\B-236-NAVIGATION-WAVE-A-MENU-AND-KEYS.md`

- **作成日**: 2026-12-12
- **状態**: `計画`（ユーザーヒアリング全項目確定・実装未着手）
- **ブランチ / Worktree**: `feat/b236-navigation-waves` / `[fugu-wt]/wt-b236-navigation-waves`（`main` `2abd76a5` 起点）
- **レーン ID**: `ses-b236-navigation-waves`
- **本計画フェーズ対象**: `docs`（`docs/batches/B-236..B-239` 新設のみ。`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・実装コード・`distribution/**`・本番・`pins.json` 未接触）
- **実装フェーズ対象モジュール（予定）**:
  - `fugu-command-hub`（`HubCatalog` / `HubCategory` / `HubCatalogTest` / `HubProtocolTest`）
  - `fugu-lounge`（`src/main/resources/plugin.yml` `/coinflip` エイリアス衝突解消のみ）
  - `fugu-companion-fabric`（`HubClientMod` / `FuguCompanionClient` / `JukeboxClientMod` / `ja_jp.json` / `en_us.json` キーバインド再配置）

---

## 1. 状態・位置づけ

Fugu Platform（Paper 26.2 + Fabric 26.2 `FuguCompanion` 必須環境 `B-200`）の全 44 モジュール＋進行中 5 プロジェクト（`B-185` 料理・`B-215` TAB/送金・`B-233` AI ブロック・`B-234` Fugu TV・`B-235` フグ人生ゲーム）を横断する **導線再編 4 ウェーブ（`B-236`〜`B-239`）の第 1 弾（Wave A）** である。

専用 Companion UI が 21 画面・3D 設置設備が 10 系統以上に急成長する一方、入口となる `/menu`（`HubCatalog.java`）に未登録の主要プロジェクト（錬金・鍛造・ラウンジ・戦利品コマバトル等）や旧重複枠が残存し、さらにクライアント側キーバインドに 3 箇所の二重登録（`M`・`K`・`R`）が発生していた問題を、最小リスクかつ即効性の高いカタログ＆キー再編で一掃する。

### 既存バッチ・並列レーンとの整合関係
- **`B-222` 監査是正ロードマップ（`B-223`〜`B-232`）との調整**: `fugu-companion-fabric`（`B-231` 等）や `fugu-lounge` を触る稼働レーンがある場合は、必ず着手前に `fugu-coord.ps1 status` で排他確認してから開始する。
- **進行中 5 プロジェクト（`B-185` / `B-215` / `B-233` / `B-234` / `B-235`）との動的共存**: `HubCatalog.Entry` の `plugin` フィールド（プラグイン有効時のみ表示される動的フィルタ）を活用し、未マージの新プラグイン枠（`FuguCooking` / `FuguBlocks` / `FuguTv` 等）を先行定義しても、該当プラグイン不在環境では自動で非表示（Fail-Safe）となるように設計する。

---

## 2. ゴール / 非ゴール

### ゴール（ユーザー確定仕様）
1. **`/menu` 現行 9 カテゴリ維持 ×「案 A（王道配置）」での全プロジェクト完全収容**:
   - 現行 9 カテゴリ（`rewards` / `shop` / `economy` / `combat` / `adventure` / `gear` / `casino` / `social` / `settings` ＋ OP 専用 `admin`）の枠組みを維持する。
   - **未登録だった既存 4 機能の追加**:
     - `gear`（表示名 `装備・クラフト・ペット` へ更新）に **エンチャント鍛造（`/forge`・`FuguEnchantBridge`）** と **禁断の錬金炉（`/alchemy`・`FuguPotions`）** を追加。
     - `combat` に統合ハブ **戦闘メニュー（`/combat`・`FuguCombat`）** と **戦利品コマバトル（`/loot`・`FuguMobBridge`）** を追加。
     - `casino` に **3D ラウンジ＆対面勝負（`/lounge`・`FuguLounge`：ビリヤード/ダーツ/UNO/ポーカー/3D ルーレット/3D BJ/人生ゲーム/チンチロ/コイントス）** を追加。
   - **進行中 WT 合流枠（案 A 指定席）の予約登録**:
     - `shop` に **送金（`/pay`・`B-215` 合流時有効化）**。
     - `gear` に **料理・レシピ図鑑（`/cook`・`FuguCooking` `B-185`）** と **AI ブロック生成（`/blockstudio`・`FuguBlocks` `B-233`）**。
     - `social` に **Fugu TV 同時視聴（`/tv`・`FuguTv` `B-234`）**。
2. **生活仕事（`Jobs`）と戦闘（`FuguCombat`）・旧 RPG（`FuguRpg`）の明確な分離**:
   - 生活金策である **職業一覧（`jobs_browse` → `/jobs browse`）** と **職スキル（`jobskill` → `/jobskill`）** を `combat` タブから **`economy`（経済・仕事）タブ** へ移設し、`/kasegi`（総合ガイド）と同じ経済導線に揃える。
   - 裏で既に `/passives`（458 ノード統合ツリー）へ自動転送されている `FuguRpg` の旧 **`runes`（攻撃ルーン）カードを `combat` タブから削除** し、`combat_passives` のタイトル・説明を「統合ルーン・パッシブ（458 ノード 3 ツリー）」へ明確化する。
3. **レイド 5 分裂・カジノ重複の圧縮と `HOME_RECOMMENDED` 最新化**:
   - `adventure` タブの旧 `raid`（54 枠）・`raid_start`・`raid_join` の重複 3 カードを削除し、`B-213` で完成した専用 UI **`raid_ui`（ふぐレイド）** とインライン状況パネル **`raid_status`（レイド進行・管理）** の 2 枚に集約する（チャットコマンド `/raid` 等の後方互換は 100% 維持）。
   - `casino` タブの個別重複カード（`blackjack` / `coinflip` / `slot_play`）を削除し、**`gacha`（ガチャ）**・**`casino`（2D 電子カジノ：ソロ即スピン・Crash・共有 JACKPOT）**・**`lounge`（3D ラウンジ＆対面勝負）**・**`slot_odds`（スロット確率インライン）** の明快な住み分けに整理する。
   - `HubCatalog.HOME_RECOMMENDED` 内の `"raid_start"` を `"raid_ui"` へ更新し、先頭に総合ガイド `"kasegi"` が並ぶよう初期おすすめ導線を整える。
4. **`/coinflip` エイリアス衝突の解消**:
   - `FuguGacha`（対ハウス 1.96x コイントス）と `FuguLounge`（`/cointoss` 対人 3D コイントス）の双方に宣言されていた `coinflip` エイリアスのうち、`fugu-lounge/src/main/resources/plugin.yml` 側の `coinflip` エイリアスを撤去（`ct` / `toss` を維持）し、プラグイン読込順依存のコマンド乗っ取りを解消する。
5. **キーバインド完全再配置（`H`＝メニュー・`M`＝マップ Mod 用完全開放・右端メディア/職スキル寄せ・競合ゼロ化）**:
   - `M` キー（および `B` / `N`）をマップ Mod 用に完全未割当として空け、既存の二重登録 3 箇所（`M`: メニュー vs Jukebox 再生停止、`K`: 戦闘視点 vs Jukebox UI、`R`: 職スキル 1 vs 戦闘スキル 3）を解消する。
   - ふぐメニュー（`/menu`）を **`H` キー** に割り当て、非戦闘用の職スキル 1/2 と Jukebox 操作キーをすべて **キーボード右端（`;` / `'` / `[` / `]` / `,` / `.` / `-` / `=`）** へ集約して左手を移動＆戦闘専用に空ける。

### 非ゴール（今回やらないこと）
- `slot-1`（`[home]/Desktop/26.2/plugins`）で手置き実稼働が確認された `GSit`（`gsit_sit` / `gsit_lay`）および `BottledExp`（`bottle_exp`）の `/menu` からの削除（`plugin` 指定による「導入環境でのみ表示」をそのまま維持する。`artifacts.lock.json` へのピン昇格はインフラバッチ側で別途扱う）。
- 各専用 Companion UI 内部の描画変更や `← メニュー` ボタン追加（次バッチ `B-237` Wave B で一括実施）。
- 本番サーバー（`[home]/Desktop/26.2 - コピー`）・`pins.json`・本番プレイヤーデータへの接触。

---

## 3. ロックした判断（確定仕様・契約・互換性制約）

### 3.1 キーバインド確定マッピング表（全キー重複ゼロ契約）

| ゾーン | 機能（翻訳キー） | 旧既定キー | **新既定キー（GLFW 定数）** | 理由・競合対策 |
|---|---|---|---|---|
| **全体ハブ** | ふぐメニュー (`key.fugu-companion.hub_menu`) | `M`（※Jukebox と競合） | **`H` (`GLFW_KEY_H`)** | Help/Hub で直感的。`M` をマップ Mod 用に完全開放 |
| **マップ予約** | （外部マップ Mod 用予約帯） | — | **`M` / `B` / `N` 完全未割当** | Companion 側では 1 つもバインドしない |
| **マルチ一覧** | 石造りプレイヤー一覧 (`B-215`) | — | **`左Alt` 300ms 長押し** | 通常 `TAB`＋Jukebox 聴取チップと完全共存 |
| **左手（戦闘）** | 戦闘モード切替 (`combat_mode`) | `G` | **`G`（変更なし）** | 非戦闘時はバニラキー優先を維持 |
| **左手（戦闘）** | 戦闘スキル 1〜5 (`combat_skill1..5`) | `Q/E/R/Z/X` | **`Q/E/R/Z/X`（変更なし）** | 職スキル 1 退避により `R` の赤字競合が完全解消 |
| **左手（戦闘）** | 回避 / ウルト / マクロ / 戦闘画面 | `F/V/C/I` | **`F/V/C/I`（変更なし）** | 非戦闘時かつ 3D TV 注視中のみ `V`＝TV 拡大（`B-234`） |
| **視点（戦闘）** | 戦闘視点 / 肩入替 (`combat_perspective`/`shoulder`) | `K`（※競合）/ `L` | **`K` / `L`（変更なし）** | Jukebox UI 退避により `K` の赤字競合が完全解消 |
| **右端（生活）** | 職スキル 1 `/js1` (`jobskill1`) | `R`（※戦闘3と競合） | **`;` (`GLFW_KEY_SEMICOLON`)** | 右手ホームポジションへ移動し左手競合ゼロ化 |
| **右端（生活）** | 職スキル 2 `/js2` (`jobskill2`) | `H`（※新メニューと入替） | **`'` (`GLFW_KEY_APOSTROPHE` / JIS `:`)** | `;` の右隣に並べ `/js1`・`/js2` を横並び対配置 |
| **右端（音楽）** | Jukebox 前の曲 / 次の曲 (`jukebox_prev`/`next`) | `[` / `]` | **`[` / `]`（変更なし）** | 右端上段で統一 |
| **右端（音楽）** | Jukebox UI を開く (`jukebox_open_ui`) | `K`（※戦闘視点と競合） | **`,` (`GLFW_KEY_COMMA`)** | 右端下段へ移動（`/` はバニラのコマンド開始キーのため絶対不使用） |
| **右端（音楽）** | Jukebox 再生/一時停止 (`jukebox_play_pause`) | `M`（※メニューと競合） | **`.` (`GLFW_KEY_PERIOD`)** | `,`（UI）の右隣に配置し `M` を完全解放 |
| **右端（音楽）** | Jukebox 音量 - / + (`jukebox_vol_down`/`up`) | `-` / `=` | **`-` / `=`（変更なし）** | 右端最上段で統一 |
| **メディア** | 画像投稿 / ファイル選択 (`upload`/`pick_file`) | `U` / `J` | **`U` / `J`（変更なし）** | 他キーとの重複ゼロ |
| **補助切替** | FOV 演出 / 動き軽減 (`fov_effect`/`reduce_motion`) | 未割当（画面内 `F9`） | **未割当 (`UNKNOWN` 維持)** | 画面内ショートカットと干渉させない |

> **JIS 配列キーボード注意事項**: GLFW の物理キーコードは US 配列基準のため、日本語 JIS キーボード上では `GLFW_KEY_APOSTROPHE` が `:` キー等に対応する。バニラ操作設定画面の表示名は GLFW のスキャンコード名で自動描画されるが、`ja_jp.json` の説明文と実機確認チェックリストで JIS 配列での押下位置を必ず検証する。

### 3.2 `/menu` 9 カテゴリ整理後の確定構成（案 A）

| # | カテゴリ ID | 表示タイトル（短縮） | 整理後の収録エントリ（太字＝新規追加または移設） |
|---:|---|---|---|
| 1 | `rewards` | 報酬・郵便（報酬） | `loginreward`, `onlinebonus`, `daily`, `achievements`, `fugu_claim`, `fugu_mailbox` |
| 2 | `shop` | お店・取引（お店） | `shop`, `fugushop_list`, `fugushop_browse`, `villager_prices`, `trade`, **`pay`（送金・`/pay` 存在時有効）**, `auction` |
| 3 | `economy` | 経済・仕事・相場（経済） | **`kasegi`（総合ガイド）**, **`jobs_browse`（生活の仕事・移設）**, **`jobskill`（職スキル・移設）**, `fugu_balance`, `kabu`, `kabu_news`, `bukka`, `tax`, `baltop`, `minionsell` |
| 4 | `combat` | 職業・戦闘（戦闘） | **`combat_hub`（戦闘メニュー `/combat`）**, `combat_class`, `combat_loadout`, `combat_skillforge`, `combat_passives`（統合 458 ルーン）, `progress`, `elite`, **`koma_loot`（戦利品コマバトル `/loot`）** ※旧 `runes` 削除 |
| 5 | `adventure` | 冒険・移動（冒険） | `hunt`（5大3Dボス）, **`raid_ui`（ふぐレイド専用UI）**, `raid_status`（インライン状況）, `fishing`, `rtp`, `mirror`, `difficulty` ※旧 `raid`/`raid_start`/`raid_join` 削除 |
| 6 | `gear` | 装備・クラフト・ペット（装備） | `bag`, `craftlevel`, **`enchant_forge`（エンチャント鍛造 `/forge`）**, **`alchemy`（禁断の錬金炉 `/alchemy`）**, **`cooking`（料理・レシピ図鑑 `/cook`・`FuguCooking`）**, **`block_studio`（AIブロック生成 `/blockstudio`・`FuguBlocks`）**, `pet`, `deathkeep`, `deathcoords`, `bottle_exp` |
| 7 | `casino` | ガチャ・カジノ・遊技（遊技） | `gacha`, `casino`（2D VIP電子カジノ）, **`lounge`（3Dラウンジ＆対面勝負 `/lounge`）**, `slot_odds`（インライン確率） ※個別 `blackjack`/`coinflip`/`slot_play` 削除 |
| 8 | `social` | 音楽・映像・ソーシャル（音楽） | `jukebox_ui`, `jukebox_sync`, **`fugu_tv`（Fugu TV 同時視聴 `/tv`・`FuguTv`）**, `soundboard`, `matome`, `coords_gui`, `media_status`, `gsit_sit`, `gsit_lay` |
| 9 | `settings` | 表示・設定（設定） | `hud`, `hud_layout`, `chatsound`（＋Wave D でオンボーディング再表示枠を追加） |

- **コマンド後方互換の厳守**: `/menu` カードから外した `/raid`・`/raid start`・`/raid join`・`/runes`・`/blackjack`・`/coinflip`（`FuguGacha` 側）等のチャットコマンド自体は一切削除せず、既存スクリプトおよび 2-Bot シナリオとの 100% 後方互換を維持する。
- **未導入コマンドの動的非表示ガード**: `pay` のように `FuguCore` 側で `B-215` 合流後にコマンド登録されるエントリは、`HubGui#visible` および `HubChannelHandler`（Companion スナップショット生成）で `Bukkit.getPluginCommand(rootCmd) != null`（または担当プラグイン有効）を確認し、`B-215` マージ前でも壊れたカードが出ないように Fail-Closed 制御する。

---

## 4. 手順 / レーン分割（並列非重複）

1. **事前確認**:
   - `fugu-coord.ps1 status` と `check-main-clean` を実行し、`fugu-command-hub` / `fugu-lounge` / `fugu-companion-fabric` が他稼働レーンと競合していないことを確認する。
2. **並列実装レーン（モジュール完全非重複）**:
   - **Lane A1（Server カタログ＆コマンド整理）**:
     - 担当: `fugu-command-hub`, `fugu-lounge`
     - 内容:
       1. `HubCategory` / `HubCatalog` を 3.2 表の確定構成へ更新し、`HOME_RECOMMENDED` を最新化する。
       2. `HubGui` および `HubChannelHandler` にコマンド存在チェック（未マージ WT 用エントリの安全非表示ガード）を織り込む。
       3. `fugu-lounge/src/main/resources/plugin.yml` の `cointoss.aliases` から `coinflip` を削除する。
       4. `HubCatalogTest` / `HubPanelServiceTest` / `HubProtocolTest` を更新し、全エントリ ID 一意性・カテゴリ整合・未導入プラグイン除外テストを追加する。
   - **Lane A2（Companion キーバインド再配置）**:
     - 担当: `fugu-companion-fabric`
     - 内容:
       1. `HubClientMod.DEFAULT_HUB_MENU_KEY` を `GLFW_KEY_H` へ変更。
       2. `FuguCompanionClient` の `jobSkill1Key` を `GLFW_KEY_SEMICOLON`、`jobSkill2Key` を `GLFW_KEY_APOSTROPHE` へ変更し、起動ログ表記と `InventoryCombatTabOverlay` 等のツールチップ表記を同期。
       3. `JukeboxClientMod` の `DEFAULT_OPEN_UI_KEY` を `GLFW_KEY_COMMA`、`DEFAULT_PLAY_PAUSE_KEY` を `GLFW_KEY_PERIOD` へ変更。
       4. 全登録 `KeyMapping` の初期キーコードに重複が 1 件もないこと、かつ `M` / `B` / `N` / `/` が一切使用されていないことを検証する単体テストを追加する。
3. **独立パトロール → 実機検証 → `main` 統合**:
   - 単体テスト通過後、独立 Read-Only パトロールを実施し、`fugu-coord.ps1` 予約キュー経由で 2-Bot ＆実クライアント検証を通過してから `merge` リースで統合する。

---

## 5. 完了条件（品質ゲート＆証跡規律）

1. **単体テスト＆ビルド完全通過**:
   - `./gradlew :fugu-command-hub:test :fugu-lounge:test :fugu-companion-fabric:test :fugu-companion-fabric:jar --rerun-tasks --no-daemon` が全件 PASS。
   - 本番 `FuguCompanion` JAR の `BOT_HITS=0` / `JIJ_BOT_HITS=0`。
   - 単体テストで「Companion 全初期キーバインド間のキーコード重複 ＝ `0 件`」「バニラ `/` およびマップ予約 `M` 非使用」「`HubCatalog` 全エントリの一意性＆必須権限設定」が機械証明されていること。
2. **独立 Read-Only コードパトロール合格**:
   - `docs/audits/YYYY-MM-DD-B-236-patrol.md` にて **`P0=0 / P1=0`**。
3. **検証スロット（`slot-2` / `slot-3`）ライブテスト＆実クライアント視覚証跡**:
   - `live-test.ps1 -Scenario b135-menu-hub`（および既存カジノ・ラウンジ回帰）**2 回連続 PASS**（`fuguVia=0`）。
   - `real-client-test.ps1`（`-RequireCompanion`）にて ① `H` キーでの `/menu` 起動、② 整理後 9 カテゴリの表示（文字切れ・死にカードゼロ）、③ マイクラ「キー設定」画面で Fugu 系キーに赤字競合が `0 件` であることのスクリーンショット証跡を `docs/audits/YYYY-MM-DD-B-236-evidence-shots/` に保存し、独立 Visual QA `P0=0 / P1=0` を取得。

---

## 6. 実装チャットへの依頼文（着手用テンプレート）

```text
最新の AGENTS.md・docs/NEXT-CONTEXT.md・docs/batches/B-236-NAVIGATION-WAVE-A-MENU-AND-KEYS.md を読み、fugu-coord.ps1 status と check-main-clean を確認したうえで、専用 worktree 上で B-236（導線再編 Wave A：HubCatalog 現行9カテゴリ維持での欠落追加・Jobs経済移設・旧runes/重複raid/重複casino圧縮・未マージWT安全非表示ガード、fugu-lounge の /coinflip エイリアス衝突解消、および Companion キーバインド再配置［H=/menu・Mマップ開放・右端 ; ' , . 割当・全キー重複ゼロ単体テスト］）を実装し、単体テスト全PASS・独立パトロール・2-Bot＆実クライアント検証2回連続PASSまで完了させてください。本番環境・pins.json・docs/STATUS.md・docs/NEXT-CONTEXT.md には触れないでください。
```
