# B-149: Fugu Raid Reborn 総合検証レポート

- **検証日**: 2026-12-05〜2026-12-06
- **作業ブランチ / レーン**: `feat/b149-raid-reborn`（`ses-b149-raid-reborn`）
- **対象環境**: 検証スロット `slot-3`（`%LOCALAPPDATA%\fugu-verify\slot-3`, Paper `26.2-87`, port `1125` / RCON `25577`）および実クライアント（Fabric 26.2 + `FuguCompanion-0.1.6-S9.jar`）
- **総合判定**: **PASS（自動単体・独立パトロール・2-Bot ライブ 2 連続・実クライアント OpenGL 2 連続・独立マルチモーダル Visual QA 10/10 全合格）**

---

## 1. 変更モジュールとビルド・単体テスト結果

- **実行コマンド**: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`
  `.\gradlew.bat :fugu-raid:test :fugu-raid:jar :fugu-command-hub:test :fugu-command-hub:jar :fugu-combat:test :fugu-combat:jar :fugu-villager-bridge:test :fugu-villager-bridge:jar :fugu-companion-client:test :fugu-companion-client:jar :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon`
- **ログ正本**: `docs/audits/2026-12-05-B-149-gradle-test.log`（`BUILD SUCCESSFUL`, `GRADLE_EC=0`）
- **本番 Companion JAR 汚染検査**: `FuguCompanion-0.1.6-S9.jar` `entries=168`, **`BOT_HITS=0`**（`src/clientBot/` 完全隔離）

| モジュール | スイート | テスト | 失敗 | エラー | スキップ | 判定 |
|---|---:|---:|---:|---:|---:|---|
| `fugu-raid` | 45 | 376 | 0 | 0 | 0 | **PASS** |
| `fugu-command-hub` | 8 | 32 | 0 | 0 | 0 | **PASS** |
| `fugu-combat` | 31 | 133 | 0 | 0 | 0 | **PASS** |
| `fugu-villager-bridge` | 16 | 68 | 0 | 0 | 0 | **PASS** |
| `fugu-companion-client` | 33 | 134 | 0 | 0 | 0 | **PASS** |
| `fugu-companion-fabric` | 11 | 66 | 0 | 0 | 0 | **PASS** |
| **合計** | **144** | **809** | **0** | **0** | **0** | **PASS** |

---

## 2. 独立コードパトロール監査結果（実装者分離・全合格）

| 対象 Wave / 範囲 | 最終判定 | P0 | P1 | P2 | 監査レポート |
|---|---|---:|---:|---:|---|
| Wave 1A (`fugu-raid`: P2〜P5 選別移植・可変高・専用リフト・ロビー/PT GUI) | **PASS (R2)** | 0 | 0 | 0 | `docs/audits/2026-12-05-B-149-patrol-wave1a-raid.md` |
| Wave 1B / 2C+3B (`fugu-command-hub`, `fugu-companion-client/fabric`) | **PASS (R2)** | 0 | 0 | 0 | `docs/audits/2026-12-05-B-149-patrol-companion-hub.md` |
| Wave 2A (`fugu-raid`: 3 難度+55%/人・役割モブ・固有ボス 3 体・`FRH1` 配信) | **PASS (R2)** | 0 | 0 | 0 | `docs/audits/2026-12-05-B-149-patrol-wave2a-raid.md` |
| Wave 2B / 4B (`fugu-combat`, `fugu-villager-bridge` 闇市ザン査定＆Jev 非汚染) | **PASS (R2)** | 0 | 0 | 1 | `docs/audits/2026-12-05-B-149-patrol-combat-villager.md` |
| Wave 3A (`fugu-raid`: 15s 本抽出防衛・8s 予備抽出・ギミック・T3 変異・15s ダウン救助) | **PASS (R2)** | 0 | 0 | 0 | `docs/audits/2026-12-05-B-149-patrol-wave3a-raid.md` |
| Wave 4A (`fugu-raid`: 4 系統報酬・SINK 入場料＆CD・戦績・ロビー換金) + 仮想 HP スケーリング追補 + Visual QA ポリッシュ追補（2 名独立監査） | **PASS (R3 + 追補×2)** | 0 | 0 | 0* | `docs/audits/2026-12-05-B-149-patrol-wave4a-raid.md` |

> *第 2 監査官によるテスト網羅性メモ（P2×2）のみ。本番コード欠陥 0 件。

---

## 3. 2-Bot ライブ検証（`b149-raid-reborn` / `slot-3` / 2 回連続 PASS）

- **シナリオ**: `distribution/live-test/scenarios/b149-raid-reborn.mjs`（`fugubot1`・`fugubot2` 限定）
- **検証内容**: 非 OP コマンド拒否（`/raid rebuild`, `/raid resetcd`）→ `/menu` slot 50 → `/raid` ロビー GUI → パーティ作成/招待/参加/Ready → Tier 1 同時突入（各自 1,000 コイン SINK・`system:sink` +200,000 minor）→ 2F/BOSS_ARENA 構造・`/bag`/`/shop` 遮断・ジャンプ/しゃがみ無効・1F リフト右クリック 2 秒チャージ 2F 移動 → 両ボット >=1% 与ダメで「アイアン・ウォーデン」（2 人仮想 HP 3,100→1,024 クランプ保護）討伐・両名とも秘伝スキル封印書獲得＆レイド内開封拒否 → 15 秒本抽出防衛戦→帰還後封印書開封（`[スキル封印書 開封] 狩人の印 (エピック / Lv.2) [VIRTUAL_STORAGE]`）・ロビー一括換金（`+¥3,290 ふぐコイン`）・戦績 GUI 更新＆ロビー CD 表示 → `fugubot2` 死亡保護（自前 `netherite_shovel` 保持＆`raid_loot` 封印書ロスト）→ ラン終了後 `/raid start tier1` CD 拒否。

| 試行 | 証跡 ID | 判定 | Steps | `fuguOrViaErrorCount` | 所要時間 | 復元・安全検証 |
|---|---|---|---:|---:|---:|---|
| **Run 1** | `20261206-011609-slot-3-p40872-b149-raid-reborn` | **PASS** | 5/5 | 0 | ~77s | `properties/ops SHA-256 match=True`, `viaJarsRemoved=True` |
| **Run 2** | `20261206-011743-slot-3-p36212-b149-raid-reborn` | **PASS** | 5/5 | 0 | 77.5s | `properties/ops SHA-256 match=True`, `viaJarsRemoved=True` |

---

## 4. 実クライアント OpenGL 自動検証（`raid-reborn` / `slot-3` / 2 回連続 PASS）

- **シナリオ**: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/RaidRebornBotScenario.java`（`fugubot1`, 1280×720, `guiScale=2`, `ja_jp`）
- **検証内容**: `/menu` slot 50 ホバー＆遷移 → `/raid` ロビー GUI → Tier 1 突入＆`RaidHudOverlay`（`1F/2F 施設区画`・ミニマップ・残時間・推定鑑定額・脅威度）→ 1F リフト右クリック詠唱石枠バー（`EXTRACT_LIFT_CHARGING`）→ 2F 到着＆2F `BOSS_ARENA` 内部進入（「アイアン・ウォーデン」正面＋石枠ボス HP バー＋`zeroOverlapVerified=true`）→ `/raid leave` 帰還＆HUD 即消去 → `RaidStatsGui` 戦績画面。

| 試行 | 証跡 ID | 判定 | Steps | スクショ | `zeroOverlap` | `serverFuguErrorCount` | 所要時間 | 復元 |
|---|---|---|---:|---:|---|---:|---:|---|
| **Run 1** | `20261206-010620-slot-3-p34756-raid-reborn` | **PASS** | 8/8 | 6 | `true` | 0 | ~49s | `restoreOk=True` |
| **Run 2** | `20261206-010805-slot-3-p17128-raid-reborn` | **PASS** | 8/8 | 6 | `true` | 0 | 49.4s | `restoreOk=True` |

---

## 5. 独立マルチモーダル Visual QA 結果（10/10 PASS）

- **監査官**: 独立 Visual QA 監査官（Claude Sonnet 5.5, OpenCode `read` マルチモーダル目視 / 4 ラウンド実施）
- **監査レポート**: `docs/audits/2026-12-05-B-149-visual-qa.md`
- **最終判定**: **PASS（Real-Client 6/6 PASS + 2-Bot 4/4 PASS / P0: 0 件 / P1: 0 件）**
- **R1→R4 で実画面から検出・修正完了した主要項目**:
  1. 上部中央のバニラ残り時間 BossBar と `FuguCompanion` 更新ヘッダーの文字重なり → Companion 購読者には重複バニラ BossBar を抑止（バニラプレイヤーは維持）し完全ゼロ重なり化。
  2. HUD 階層表記の 0 始まり重複（`0F/2F 1F 施設区画`）→ `1F/2F 施設区画` / `2F/2F 深層金庫` へ修正。
  3. 1F 入口/リフトでの未遭遇ボス HP バー先行表示・曖昧な `F1/P1`・赤細文字 → 最上階限定ゲーティング・高コントラスト黒文字（`McUiPalette.TEXT_PRIMARY`, 約 9.3:1）・Phase 2 のみ `[激昂]` 表示へ刷新。
  4. 1F リフト詠唱の水色重複 ActionBar ＆大パーティクル → Companion 向け重複 ActionBar 抑止・石枠リフト起動バーへ統一・足元小パーティクル化。
  5. 2F `BOSS_ARENA` 暗所＆撮影位置 → 25 光源（柱/天井/床フラット光源）追加＋アリーナ内部正面撮影で明るく鮮明化。

### 保存済みエビデンススクリーンショット対応表（`docs/audits/2026-12-05-B-149-evidence-shots/`）

| # | ファイル | 種別 | 検証内容 | Visual QA |
|---:|---|---|---|---| 
| 1 | `real-client/01-menu-with-raid.png` | Real-Client OpenGL | `/menu` slot 50「レイド」ボタン＆ツールチップ | **PASS** |
| 2 | `real-client/02-raid-lobby-gui.png` | Real-Client OpenGL | `/raid` ロビー GUI（3 難度・PT・開始・換金） | **PASS** |
| 3 | `real-client/03-raid-hud-entrance.png` | Real-Client OpenGL | 1F 入口＋右上 `RaidHudOverlay`（`1F/2F 施設区画`・ミニマップ・重なり 0） | **PASS** |
| 4 | `real-client/04-raid-lift-charging.png` | Real-Client OpenGL | 1F 昇降室＋上部中央石枠「リフト起動中」進捗バー（重なり 0） | **PASS** |
| 5 | `real-client/05-raid-boss-arena-hud.png` | Real-Client OpenGL | 2F「ボスアリーナ」内部＋アイアン・ウォーデン正面＋石枠ボス HP バー（重なり 0） | **PASS** |
| 6 | `real-client/06-raid-stats-gui.png` | Real-Client OpenGL | 戦績・ランキング GUI（通算戦績ツールチップ・途中離脱ログ） | **PASS** |
| 7 | `live-2bot/01-entrance.png` | 2-Bot ライブ | 1F 入口石レンガ室内＋2 名 PT 同時突入チャット | **PASS** |
| 8 | `live-2bot/02-floor2-lift.png` | 2-Bot ライブ | 2F 深層金庫フロア到着後ビュー | **PASS** |
| 9 | `live-2bot/03-boss-arena.png` | 2-Bot ライブ | 2F ボスアリーナ全景＋アイアン・ウォーデン全身＆パーティ配置 | **PASS** |
| 10 | `live-2bot/04-extract.png` | 2-Bot ライブ | 抽出モニュメント＋ボス封印書報酬・レイド内開封拒否・15 秒防衛警報チャット | **PASS** |

---

## 6. 安全保護・未実施項目（境界の明確化）

- **安全保護確認済み**:
  - 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit、本番プレイヤー DB・`bags.yml`、秘密ファイル（`secrets/`・`*.secret`・API キー・`ai-worker/`）は **一切未変更**。
  - `companion-required: false` 維持、廃止済み `fugu-server-shop` 非復活、UAC 操作 0 回。
  - 検証完了後のポート `1125` / `25577` LISTENING 0 件（Paper 残留プロセス 0）。
  - 実機検証中に発見した Paper `Attribute.MAX_HEALTH = 1024.0` 上限クランプクラッシュは、サーバー設定非依存の仮想 HP スケーリング（`hpScale = physicalMax / desiredMax`）で恒久修正済み。
- **未実施（人間ユーザー確認待ち）**:
  - **ユーザー実機プレイでの最終手触り確認**（3 難易度を通した戦闘テンポ・ボス 3 体のギミック体感・パーティ時ダウン救助・T3 変異・闇市ザン直接売却の操作感、および `B-092` 本番配備判断）。
