# B-260 共有シード回帰 4 シナリオ結果（2026-12-19）

- 対象 HEAD: `62a90809`、Jukebox JAR SHA `8F37035694FABE66571BFE54BE8F293D513D8D92C080B0C86948689037C29917`
- 実行条件: slot-2 予約キュー経由、`FUGU_SEED_EXCLUDE_CUT04=1`（CUT04 専用プローブ曲を除外、既存 2 曲のみシード）、検証スロット一時設定（FuguJukebox `mode: standalone`・FuguMobBridge `enabled: false`、各実行後に SHA-256 一致復元）。
- コマンド: `real-client-test.ps1 -Scenario <name> -TimeoutSec 420 -Owner ses_d76648e23ffeNobX5enamhEjoy -Target auto`

| シナリオ | 結果 | 実行時刻 | 証跡ディレクトリ | ログ |
|---|---|---|---|---|
| `jukebox-menu` | **PASS**（steps 6, screenshots 5） | 15:24:44〜15:25:41 | `distribution/spikes/evidence/real-client/20261219-152444-slot-2-p23924-jukebox-menu/` | `docs/audits/2026-12-19-B-260-regression-jukebox-menu.log` |
| `jukebox-hud-customizer` | **PASS**（steps 8, screenshots 7） | 15:20:39〜15:21:23 | `distribution/spikes/evidence/real-client/20261219-152039-slot-2-p48084-jukebox-hud-customizer/` | `docs/audits/2026-12-19-B-260-regression-jukebox-hud-customizer.log` |
| `jukebox-sub-import` | **PASS**（steps 9, screenshots 5） | 15:21:25〜15:23:12 | `distribution/spikes/evidence/real-client/20261219-152125-slot-2-p48084-jukebox-sub-import/` | `docs/audits/2026-12-19-B-260-regression-jukebox-sub-import.log` |
| `jukebox-discover` | **PASS**（steps 7, screenshots 6） | 15:23:14〜15:24:32 | `distribution/spikes/evidence/real-client/20261219-152314-slot-2-p48084-jukebox-discover/` | `docs/audits/2026-12-19-B-260-regression-jukebox-discover.log` |

- 各実行で properties/ops SHA-256 一致、JUKEBOX_CLEANUP 正常、lease 解放、config 復元一致を確認。
- 備考: 初回の `jukebox-menu` 実行（15:19:53）は、並行実行していた `:fugu-companion-fabric:test --rerun-tasks` がクラス出力を再生成した瞬間にホスト JVM が起動し `NoClassDefFoundError: JukeboxSettingsScreen$StoneActionButton` でクラッシュした（ビルドと実行の競合による環境要因）。ビルド完了後の 15:24:44 に単独再実行して PASS を確認した。
