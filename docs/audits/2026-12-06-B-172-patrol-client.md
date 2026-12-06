# B-172 Wave 1B 独立パトロール（クライアント `fugu-companion-fabric/`）

- 日時: 2026-12-06 12:00 JST
- パトロール担当: Claude Opus 5.5 (High) ／ 実装担当: agy-neon
- WORKTREE: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b172-menu-hub-extract`（HEAD `977a800` + 未コミット差分）
- SOURCE_REF: `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf`

## 判定: **PASS**（P0: 0 / P1: 0 / P2: 3）

## チェック結果

| # | 項目 | 結果 | 根拠 |
|---|---|---|---|
| 1 | UI 不変保証（SHA-256） | PASS | `HubMenuScreen.java` 2EEB5D34… / `HubLayoutMath.java` 3C2D910C… / `mailbox.png` 7596BFEF… / `mailbox_pending.png` CA8D2A89… が WORKTREE と SOURCE_REF で完全一致。加えて `HubMenuModel` / `HubMenuState` / `HubPinStore` / `HubProtocolClient` と hub テスト 5 本もバイト一致 |
| 2 | `git diff -- fugu-companion-fabric` | PASS | 変更は `FuguCompanionClient.java`（+6 行: import 1 + `init` / `onPlayJoin` / `onDisconnect` / `onLevelChange` / `onClientTick` の 5 呼び出しのみ）、`en_us.json` / `ja_jp.json`（`key.fugu-companion.hub_menu` の追加 1 行ずつ、既存キーの削除・変更なし）。`build.gradle.kts` は差分なし、`src/gametest/` は存在しない。Casino / Market / Shop / Combat / Raid / Media のコードに変更なし |
| 3 | キー衝突 ＆ null 安全 | PASS | Hub = `GLFW_KEY_M`・`KeyMapping.Category.MISC`。既存の `FuguCompanionClient`（U/J/R/H）と `CombatKeyBindings`（G/Q/E/R/Z/X/F/V/C/I/K/L）に M は無く、衝突 0。SOURCE_REF の H（jobskill2 と衝突）と存在しない `FUGU_CATEGORY` は正しく修正済み。`resolveModVersion()` は `FabricLoader.getModContainer().map(...).orElse("dev")` で null 安全。`CompanionNetworking` への依存も解消済み |
| 4 | 閉じたキー集合の整合 | PASS | S2C: サーバー `HubWireCodec` が出力するキー（HELLO_ACK / STATE_UPDATE / OPEN_MENU / dashboard 7 / category 7 / entry 13 / PANEL_VIEW root・view 11・metric・section・row・action・input）とクライアントの許可集合が 100% 一致。C2S: クライアントが出すキー（HELLO+clientVersion、OPEN/REFRESH、EXECUTE/INSPECT+id、PANEL_ACTION+id/action/input）がサーバーの `HELLO_KEYS` / `SIMPLE_KEYS` / `ID_KEYS` / `PANEL_ACTION_KEYS` と一致。上限（C2S 4096 / S2C 65536）、ID 正規表現 `[a-z0-9_]{1,32}` も一致 |
| 5 | 本番 JAR 隔離 | PASS | `FuguCompanion-0.1.6-S9.jar`（226 エントリ）で `BOT_HITS=0`、ネスト JAR 3 本で `JIJ_BOT_HITS=0`。`fabric.mod.json` の entrypoint は `client` のみ（gametest / bot なし）。hub クラス 8 本 + テクスチャ 2 枚は同梱済み |
| 6 | 独立ビルド＆テスト | PASS | 指定コマンドで BUILD SUCCESSFUL。test が UP-TO-DATE だったため `cleanTest test --rerun` で強制再実行し、17 スイート / 89 件 / 失敗 0・エラー 0・スキップ 0（Hub 系 5 スイート 19 件を含む）。jar は現在の入力に対して UP-TO-DATE |

## 指摘（P2: 対応は任意）

1. **P2**: `FuguCompanionClient` 起動ログの `Fugu Companion keys: ...` に `menu=M` が入っていない（Hub 側のログ `key=M` は出る）。文言だけの問題
2. **P2**: M キーはこの MOD 内では衝突しないが、他 MOD（マップ系 MOD など）の既定 M と重なる可能性はある。キー設定で変更できるので実害は小さい。必要ならユーザーが最終決定
3. **P2**: 本パトロールは単体テストと静的検査だけ。ライブテスト 2 回連続 PASS と実クライアントでの目視（M で /menu が開くこと、未対応サーバーで `/menu` へフォールバックすること）は別途必要

## 結論

UI 不変保証・最小限の統合・キー衝突なし・プロトコル整合・本番 JAR 隔離・テスト全件合格をすべて確認した。Wave 1B（クライアント）は **PASS**。
