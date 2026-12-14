# B-242b Lane B2 ビルド＆単体テスト結果証跡

- 日時: 2026-12-13
- ブランチ / worktree: `feat/b242b2-map-spi` (`wt-b242b2-map-spi`)
- 実行コマンド:
  ```powershell
  $env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
  $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
  .\gradlew.bat :fugu-discord-hub:test :fugu-combat:test :fugu-jukebox:test :fugu-fishing:test :fugu-raid:test :fugu-rpg:test :fugu-mob-bridge:test :fugu-villager-bridge:test :fugu-discord-hub:jar :fugu-combat:jar :fugu-jukebox:jar :fugu-fishing:jar :fugu-raid:jar :fugu-rpg:jar :fugu-mob-bridge:jar :fugu-villager-bridge:jar --rerun-tasks --no-daemon
  ```
- 結果: **`BUILD SUCCESSFUL`（60/60 タスク全再実行・240 テストクラス・1,258/1,258 PASS、失敗 0 / エラー 0 / スキップ 0）**

## モジュール別集計＆成果物 JAR

| モジュール | テストクラス数 | テスト数 | 失敗 | エラー | スキップ | 成果物 JAR |
|---|---:|---:|---:|---:|---:|---|
| `fugu-discord-hub` | 29 | 166 | 0 | 0 | 0 | `FuguDiscordHub-0.1.0-S4.jar` (14,957,809 bytes) |
| `fugu-combat` | 39 | 185 | 0 | 0 | 0 | `FuguCombat-0.1.0-COMBAT.jar` (749,236 bytes) |
| `fugu-jukebox` | 24 | 81 | 0 | 0 | 0 | `FuguJukebox-0.1.0-JUKEBOX.jar` (1,035,144 bytes) |
| `fugu-fishing` | 12 | 40 | 0 | 0 | 0 | `FuguFishing-0.1.0-FISHING.jar` (298,680 bytes) |
| `fugu-raid` | 58 | 444 | 0 | 0 | 0 | `FuguRaid-0.1.0-RAID.jar` (916,841 bytes) |
| `fugu-rpg` | 41 | 151 | 0 | 0 | 0 | `FuguRpg-0.1.0-S8.jar` (436,921 bytes) |
| `fugu-mob-bridge` | 13 | 69 | 0 | 0 | 0 | `FuguMobBridge-0.1.0-S1.jar` (230,279 bytes) |
| `fugu-villager-bridge` | 24 | 122 | 0 | 0 | 0 | `FuguVillagerBridge-0.1.0-VILLAGER.jar` (389,977 bytes) |
| **合計** | **240** | **1,258** | **0** | **0** | **0** | **全 8 JAR 生成確認済み** |

## 新設・拡充テスト一覧
- `fugu-discord-hub`: `DiscordHubIdentityLookupServiceTest`, `IdentityRevocationMonitorTest`, `DiscordSrvPresenceLookupTest`, `HubWave1IntegrationTest`
- `fugu-combat`: `CombatMotionBroadcasterMapSpiTest`
- `fugu-jukebox`: `JukeboxMapSnapshotServiceTest`
- `fugu-fishing`: `FishingMapEventProviderTest`
- `fugu-raid`: `RaidMapEventProviderTest`
- `fugu-rpg`: `HuntMapEventProviderTest`
- `fugu-mob-bridge`: `MobKomaMapEventProviderTest`, `CrazyPackTrackerTest`, `KomaBattleManagerTest`
- `fugu-villager-bridge`: `TraderLocationStoreTest`, `TraderMapEventProviderTest`, `TraderLocationListenerTest`

## 未検証事項（明記）
- 隔離検証スロット（Paper + 8 プラグイン + `FuguMap` + `FuguMapGateway`）での実サーバー 2-Bot ライブテストおよび実クライアント／実ブラウザ総合検証は `B-242e`（Wave 5 統合検証）の範囲であり、本 Lane B2 では未実施。
