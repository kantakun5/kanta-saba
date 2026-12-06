# B-136 実 Fabric 26.2＋FuguCompanion クライアント自動 UI テスト＆実機スクショ撮影基盤 検証台帳（CLOSED）

- 実施日: 2026-12-03
- 対象ワークツリー: `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf`
- 計画書: [B-136-COMPANION-CLIENT-GAMETEST.md](../batches/B-136-COMPANION-CLIENT-GAMETEST.md)
- 独立パトロール監査: [B-136-PATROL.md](B-136-PATROL.md)（Gemini 4 Neon agy 単独サブエージェント Round 1〜2 → **GO / P0=0 / P1=0 / P2=0**）
- 最終判定: **本物の Minecraft 26.2＋Fabric Loader 0.19.3＋Fabric API 0.156.0＋`FuguCompanion`（ボット名 `fugubot1`・完全隔離ランタイム）自動起動により `HubMenuScreen` 実 UI スクリーンショット 7 枚撮影＆ピクセル差分検証 PASS・既存 JUnit 90 テスト PASS・本番 JAR への `gametest` 混入 0 件・配布インストーラ 148/148 PASS・独立パトロール Round 2 GO**

---

## 1. 独立パトロール結果（Gemini 4 Neon agy サブエージェント）

| Round | 対象 | 判定 | 概要 |
|---|---|---|---|
| Round 1 | `build.gradle.kts`, `HubMenuScreen.java`, `src/gametest/**`, 実行ログ, 本番 JAR, 実撮影 PNG 7 枚 | **NO-GO**（P0=0 / P1=0 / P2=2） | `B136-R1-001` [P2]（`02` vs `03` 差分比較を 3D 空色変化を除外した `HubLayoutMath` パネル枠内限定＋赤バッジ `#D93838` / 未受取枠 `#FF7A45` / `mailbox_pending.png` 赤ドット消失＋欠損マゼンタ 0 px アサートへ厳密化）、`B136-R1-002` [P2]（全角空白 `\u3000` 入力後に `waitTicks(1)` を挟み実描画フレーム検証を保証）および `HubMenuScreen.selectTab` 命名整理を指摘 |
| **Round 2（最終）** | Round 1 全 2 件修正差分＋最新実機再撮影 7 枚＋最新 Gradle ログ＋再ビルド済み JAR | **GO（P0=0 / P1=0 / P2=0）** | 全 2 件 CLOSED・新規指摘 0 件。パネル枠内差分 **6,335 px**（赤バッジ `681→0` / 未受取枠 `472→0` / 差分テクスチャ赤ドット `48→0`）・欠損マゼンタ **0 px**・JAR 混入 **0 件**を独立確認 |

---

## 2. 実 Fabric 26.2 クライアント自動 UI テスト＆実機スクショ証拠一覧（`docs/audits/b136-shots/`）

- 実行コマンド: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`, `.\gradlew.bat :fugu-companion-fabric:runClientGameTest -PfuguClientTestShotsDir=docs\audits\b136-shots --no-daemon`
- 実行ログ: [b136-client-gametest.log](b136-client-gametest.log)（**`GAMETEST_EXIT=0` / BUILD SUCCESSFUL in 28s**、テクスチャ読込失敗・`FuguCompanion`/`fugu-hub` エラー **0 件**）
- 隔離ランタイム: `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-companion-fabric\run\clientGameTest`（`%APPDATA%\.minecraft` 未接触・リポジトリ無汚染）

| # | ファイル | 撮影日時 (JST) | 解像度 / サイズ | SHA-256 (先頭12桁) | 欠損マゼンタ | 確認内容 |
|---|---|---|---|---|---:|---|
| 1 | [01-companion-hub-home-unread.png](b136-shots/01-companion-hub-home-unread.png) | 2026-12-03 11:36:11 | 1280×720 / 178,021 B | `0d22e0a070e9` | 0 px | ホーム画面（未受取郵便 3 件 → ヘッダ郵便ボタン＆ホーム先頭に現行差分 `mailbox_pending.png` 描画、おすすめ＆ピン留め一覧、詳細パネル） |
| 2 | [02-companion-hub-rewards-unread.png](b136-shots/02-companion-hub-rewards-unread.png) | 2026-12-03 11:36:11 | 1280×720 / 169,948 B | `d0d4ee7e5a2f` | 0 px | `rewards` タブ（`husbandry` 進捗背景タイル・`fugu_claim` / `fugu_mailbox` ともに未受取差分テクスチャ `mailbox_pending.png`＆赤バッジ表示） |
| 3 | [03-companion-hub-rewards-claimed.png](b136-shots/03-companion-hub-rewards-claimed.png) | 2026-12-03 11:36:11 | 1280×720 / 169,190 B | `2ca432e7dda8` | 0 px | `STATE_UPDATE`（`mailboxPending=0`, `balanceText="125,000"`）投入後のライブ反転画面（`mailbox.png` 既読テクスチャへ切替、枠内差分 **6,335 px**・赤バッジ `681→0`・未受取枠 `472→0`・固有赤ドット `48→0`） |
| 4 | [04-companion-hub-combat-nether.png](b136-shots/04-companion-hub-combat-nether.png) | 2026-12-03 11:36:12 | 1280×720 / 187,291 B | `69ca3748395b` | 0 px | `combat` タブ（`nether` 進捗背景タイル・職業/戦闘 8 エントリ） |
| 5 | [05-companion-hub-casino-end.png](b136-shots/05-companion-hub-casino-end.png) | 2026-12-03 11:36:12 | 1280×720 / 169,978 B | `f02a7e8edb70` | 0 px | `casino` タブ（`end` 進捗背景タイル・ガチャ/カジノ 4 エントリ） |
| 6 | [06-companion-hub-search-hiragana.png](b136-shots/06-companion-hub-search-hiragana.png) | 2026-12-03 11:36:12 | 1280×720 / 161,209 B | `87c4b51dc289` | 0 px | ひらがな検索 `ゆうびん` 絞り込み結果（＋実描画フレーム上で全角空白 `\u3000` 非クラッシュ・0 件検索 `selectedEntry().isEmpty()` を検証） |
| 7 | [07-companion-hub-small-window.png](b136-shots/07-companion-hub-small-window.png) | 2026-12-03 11:36:13 | 640×360 / 77,110 B | `2be9866e710d` | 0 px | 低解像度 `640×360` ウィンドウでの崩れなし描画 |

---

## 3. JUnit 単体テスト・本番 JAR 非混入・配布同期

- Gradle ログ: [b136-gradle-test.log](b136-gradle-test.log)（`GRADLE_EXIT=0` / **22 スイート / 90 テスト PASS**）
- 本番 JAR 非混入検査: `FuguCompanion-0.1.7-S9.jar`（1,068,301 B / 169 エントリ）内 `gametest` / `fugu-companion-test` 混入 **0 件**、`mailbox.png` / `mailbox_pending.png` SHA-256 完全一致。
- 配布再同期: `build-client-installer.ps1 -NoBump -InstallerVersion 1.0.6` **`EXIT=0`**、`test-b134-installer.ps1` **PASS 148 / FAIL 0**。
  - `FuguCompanion-0.1.7-S9.jar`（ZIP / packwiz / `26.2/client-mods/FuguCompanion.jar`）: `03c2158ec244393c3d0aa5e93750b71ba0536585188695a414fbc12b2e57e39a`
  - `distribution/client-installer/out/FuguClientInstaller-1.0.6.zip`: `9a131064e53372ed750458c01194183787580ccb2edeba6ec2636ef623f7398f`
- `git diff --check`: **`EXIT=0`**

---

## 4. 未検証項目（明記）

- **実 Paper 26.2 サーバー⇄実 Fabric 26.2 クライアントのライブ接続操作（未検証）**: 本テストは実 Minecraft 26.2 シングルプレイヤーワールド上で `HubWireCodec` 互換ペイロードを直接投入して UI 実描画を検証したもの。実 Paper サーバーとのライブ TCP 越しでの `H` キー起動・クリック実行は未検証（サーバー側プロトコル単体は `HubProtocolTest`・`b135-menu-hub` で検証済み）。
- **本番配備（未実施）**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー` およびユーザーの `%APPDATA%\.minecraft` は未接触。
