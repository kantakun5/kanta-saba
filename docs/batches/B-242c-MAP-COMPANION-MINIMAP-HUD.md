# B-242c: Fugu Map Wave 3 — Fugu Companion ゲーム内ミニマップ HUD・上部コンパス案内バー・全体マップ画面・HUD エディタ統合・M/B/N キー解放

- **作成日**: 2026-12-14
- **状態**: `CLOSED PASS`（2026-12-14 完了・監査ログ: [2026-12-14-B-242c-map-companion-audit.md](../audits/2026-12-14-B-242c-map-companion-audit.md)）
- **親計画書**: [B-242-FUGU-MAP-UNIFIED-SYSTEM.md](B-242-FUGU-MAP-UNIFIED-SYSTEM.md)（§3.1 / §3.3 #8 / §3.6 / §4 Wave 3 / §5）
- **関連計画書**: [B-236-NAVIGATION-WAVE-A-MENU-AND-KEYS.md](B-236-NAVIGATION-WAVE-A-MENU-AND-KEYS.md)（§3.1 キーバインド再配置・`M`/`B`/`N` 解放）
- **ブランチ / Worktree**: `feat/b242c-map-companion` / `wt-b242c-map-companion`
- **レーン ID**: `ses-b242c-map-companion`
- **対象モジュール**: `fugu-companion-client`, `fugu-companion-fabric`, `fugu-command-hub`, `distribution`, `docs`
- **非接触対象**: 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・人の OP 名 5 名

---

## 1. ゴール（ユーザー確定仕様）

1. **共有プロトコル統合（二重実装ゼロ）**:
   - `fugu-companion-client` が `fugu-map-core` に `api` 依存し、`fugu-companion-fabric` が `implementation` + `include`（Jar-in-Jar）で共有する。
   - 独立 Play チャンネル `fugu:map_state_s2c`（`FMP1` v1）・`fugu:map_tile_s2c`（`FMT1` v1）・`fugu:map_action_c2s`（`FMW1` v1）を `MapNetworking.register()` で登録する。
2. **ミニマップ HUD（`MINIMAP_HUD`）＆ 上部コンパス案内バー（`MAP_NAV_HUD`）**:
   - `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`（`McUiPalette` / `McGuiChrome` 石目 `#C6C6C6`・木製見出し・非ネオン・全 `1.0x` 等倍日本語・染料 12 色限定）に準拠。
   - ミニマップ設定は **4 項目のみ（形状: 丸/四角、回転: 追従/北固定、洞窟: 自動/地上、ズーム: 近/中/遠）** を `MapClientSettings`（`map.properties`）へ永続化する。
   - サーバータイルキャッシュ（LRU 512 チャンク・OpenGL `DynamicTexture` 単一再利用・ワールド切替/切断時 `close()` 解放）＋未受信チャンクのローカル `ClientLevel` フォールバック描画に対応する。
   - 上部コンパス案内バーはバニラ BossBar 表示時に自動 Y オフセット回避し、6m 以内到着で自動完了、異ディメンション時は「別ディメンション」表示（距離非表示）とする。
3. **`CombatHudLayoutScreen` 10 パーツ対応統合**:
   - 既存 8 パーツ（`SKILL_BAR`, `HINT_PANEL`, `DUMMY_PANEL`, `JUKEBOX_HUD`, `RAID_HUD`, `RAID_BANNER`, `PET_HUD`, `TARGET_BAR`）へ `MINIMAP_HUD`・`MAP_NAV_HUD` を追加（計 10 パーツ）。
   - `640×360` で日本語ラベルが切れないツールバー再配分、`MAP_NAV_HUD` / `TARGET_BAR` / `RAID_BANNER` 選択時のツールバー下部退避、レイドプレビュー時のマップ系非表示、`MINIMAP_HUD` 選択時 Row 3 での 4 設定即編集、「全リセット」および `MINIMAP_HUD` 標準化時の `CombatClientSettings` + `MapClientSettings` 同時初期化を実装する。
4. **`FuguMapScreen` 全体マップ画面**:
   - パン・ズーム・中心復帰、左上 `← メニュー` 安全帰還、プレイヤー/ピン/死亡/イベントのクリック案内、右クリックパーティ一時ピン設置、右サイドパネル 4 タブ（ピン・3 状態死亡［`EMPTY_DEATH` はアイコン縮小・`1.0x` 灰文字・最下位］＆アイテムあり死亡即案内・探索パーティ 8 人操作＆公開設定 4 モード・4 系統イベントフィルタ）を実装する。
5. **キーバインド解放＆重複ゼロ（ユーザー承認済み）**:
   - `B-236` 計画どおり `HubClientMod`（`/menu`）を `H`、`JukeboxClientMod`（UI / 再生一時停止）を `,` / `.`、`FuguCompanionClient`（`/js1` / `/js2`）を `;` / `'` へ再配置し、`M`（全体マップ）・`B`（モーダルなし即座に現在地へ個人ピン `ピン #N` 作成）・`N`（ミニマップ ON/OFF 切替）を Fugu Map 専用キーとして登録する。
   - 全初期 `KeyMapping` 重複 0 件・バニラ `/` 非使用を単体テストで機械証明する。
6. **`/menu` 導線＆実機テストシナリオ**:
   - `HubCatalog` の `adventure` へ `fugu_map`（`/map`）、`social` へ `fugu_party`（`/party`）を追加。
   - `src/clientBot` へ `MapUiBotScenario`（`fugu-map-ui`）を追加し、隔離検証スロットで実クライアント OpenGL 2 回連続 PASS ＆独立 Visual QA を通過させる。

---

## 2. 並列実装構成（ファイル非重複）

- **Stage 1**:
  - **Team A**: `fugu-companion-client`（`build.gradle.kts`, `CombatHudLayout`, `map/*`, tests）+ `fugu-command-hub`（`HubCatalog`, tests）
  - **Team B**: `fugu-companion-fabric`（`build.gradle.kts`, `HubClientMod`, `JukeboxClientMod`, `JukeboxKeybindDefaultsTest`, `FuguCompanionClient` キー再配置, `ja_jp.json`, `en_us.json`）
- **Stage 2**（Stage 1 完了後）:
  - **Team C1**: `fugu-companion-fabric` `map/`（`MapNetworking`, `MapTileAtlas`, `MinimapHudOverlay`, `MapNavHudOverlay`, `MapClientMod`）+ `FuguCompanionClient` 接続 + `KeybindNoConflictTest`
  - **Team C2**: `fugu-companion-fabric` `map/FuguMapScreen.java` + `CombatHudLayoutScreen.java`
  - **Team C3**: `fugu-companion-fabric/src/clientBot`（`MapUiBotScenario`, `FuguClientBotMod`）

---

## 3. 完了条件（品質ゲート）

- [ ] `:fugu-companion-client:test :fugu-companion-fabric:test :fugu-command-hub:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon` 全 PASS
- [ ] ビルド済み `FuguCompanion-*.jar` ＆ `META-INF/jars/*` の `BOT_HITS=0` / `JIJ_BOT_HITS=0`
- [ ] 異種混成・並列 4 体独立パトロール（`meta/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）で全班 **`P0=0 / P1=0`**
- [ ] 隔離検証スロット（`slot-2`）で `real-client-test.ps1 -Scenario fugu-map-ui -RequireCompanion` **2 回連続 PASS**（`fuguErrors=0`）＆ 独立マルチモーダル Visual QA（`harness_bus_call_agy`）全カット **`P0=0 / P1=0`**
- [ ] `merge` リース経由で `main` 統合＆worktree/レーン片付け完了
