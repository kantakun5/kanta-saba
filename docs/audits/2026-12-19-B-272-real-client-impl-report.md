# B-272 実クライアント検証シナリオ実装報告（`b272-actionbar`）

- 作成: 2026-12-19（実装担当サブエージェント）
- ブランチ / HEAD: `feat/b272-actionbar-arbiter` / `42c89b61`
- 対象設計: [台帳 §5.4](2026-12-19-B-272-pre-implementation-ledger.md)・[設計メモ §7.4](2026-12-19-B-272-actionbar-arbiter-design.md)（専用受け手の画面で A→B と自然フェードを連続フレーム／スクリーンショットで確認）
- 状態: **コンパイル成功・実クライアント未実行**（起動・実行は指揮官担当。本報告は実装証跡であり、画面上のアクションバー文言の可視性は未検証）
- 追記（指揮官・2026-12-19 13:33〜13:38）: 本報告の「未実行」は実装時点の状態。その後 `slot-3` で実クライアント `b272-actionbar` 2 回連続 PASS・Visual QA PASS まで実施済み。実施結果は [verification.md §4.2](2026-12-19-B-272-verification.md) と [visual-qa.md](2026-12-19-B-272-visual-qa.md)、証跡は `docs/audits/2026-12-19-B-272-evidence/real-b272-run1/`・`real-b272-run2/` を参照（パトロール P3: 文書の陳腐化回避のための注記）。なお `trigger_b` ステップ詳細の固定文言「overwrites A within 2s lease」は実測 `aToQuickMs=2584/2556` と不整合（P2・コード未修正・検証記録に既知事項として明記）。

## 1. 変更ファイル（所有ファイルのみ・commit なし）

| ファイル | 種別 | 内容 |
|---|---|---|
| `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/ActionBarArbiterBotScenario.java` | 新規 | `b272-actionbar` シナリオ本体（tick 駆動ステートマシン・8 枚撮影・`report.json` 出力） |
| `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FuguClientBotMod.java` | 変更（+8 行のみ） | `if ("b272-actionbar".equals(scenario))` 分岐を `combat-p3` 直後（346 行〜）へ追加登録。既存分岐は無変更 |
| `docs/audits/2026-12-19-B-272-real-client-impl-report.md` | 新規 | 本報告 |

製品コード（`src/client` 等）・`distribution/scripts/real-client-test.ps1`・他モジュールは未変更。作業ツリーには他レーン由来の未追跡ファイル（`b272-core-absent-smoke.*`）があるが本担当では未接触。

## 2. 実行コマンド例（指揮官実行用・未実行）

```powershell
distribution\scripts\real-client-test.ps1 -Scenario b272-actionbar -Target <slot-2 等の検証スロット> -BotUser fugubot1 -RequireCompanion
```

- シナリオ名は `b272-actionbar`（`FuguClientBotMod` 346 行で登録、シナリオ内検証も同名固定）。
- `-NoAutoOp` は付けないこと（下記 §6 の残リスク参照。セットアップの `fill`/`tp`/`summon`/`kill`/`gamemode` は OP 権限前提）。
- 連続フレームが必要な場合は環境変数 `FUGU_BOT_FRAMES_DIR` を設定する（`FuguClientBotMod:19` の `FrameCaptureRecorder.registerIfRequested()` が自動登録し、`<dir>/fugubot1/frame_%05d.png` + `timing.tsv` を出力。本シナリオ側の追加処理は不要）。
- `report.json` は `FUGU_BOT_OUT`（ハーネスが証跡ディレクトリを設定）へ `pass`/`status`/`scenario`/`user`/`target`/`error`/`startedAtMs`/`finishedAtMs`/`elapsedMs`/`metrics`/`steps`/`screenshots` 形式で出力される（既存シナリオ踏襲）。

## 3. 状態遷移と撮影タイミング

フェーズ列（`ActionBarArbiterBotScenario` の `Phase` 列挙）:
`JOIN_AND_SETUP → SETUP_WAIT → BEFORE_SHOT → TRIGGER_A → A_SHOT_1 → A_SHOT_2 → AIM_B → B_TAP_1 → B_TAP_2 → B_HOLD_START → B_HOLD → B_QUICK → B_SHOT_1/2/3 → FADE_SHOT_1 → FADE_SHOT_2 → CLEANUP → FINISH`

| # | ファイル | 発火からの目安 | 根拠（行） |
|---|---|---|---|
| 01 | `01_before.png` | A 前 | 328 行 `captureScreenshot` |
| 02 | `02_a_100ms.png` | A 送信 +2 tick（約100ms） | 354 行、`tickWait=2` |
| 03 | `03_a_600ms.png` | A 送信 +12 tick（約600ms） | 364 行、`tickWait=10` 継続 |
| 04 | `04_b_150ms.png` | B（QUICK_PET送信）+3 tick | 482 行 |
| 05 | `05_b_500ms.png` | B +10 tick | 492 行 |
| 06 | `06_b_900ms.png` | B +18 tick | 502 行 |
| 07 | `07_after_fade.png` | B +56 tick（約2.8s、リース2秒経過後） | 516 行、`tickWait=38`（507 行） |
| 08 | `08_stable_after_fade.png` | B +76 tick（約3.8s） | 526 行、`tickWait=20`（517 行） |

- ハードタイムアウト 120 秒（52 行）。セットアップの一括送信からトリガー A まで壁時計で 11.5 秒空ける（63 行 `SETUP_TO_TRIGGER_A_GAP_MS`、282 行で判定）ため、実所要は起動〜参加時間を除き約 25 秒。
- 失敗時は現フェーズ名で `FAIL` ステップを記録し `report.json` を書いてシャットダウンする（`failAndStop`。スクリーンショット書き出し完了を最大3 tick待つ flush 付き）。撮影は `Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), ...)` + `NativeImage.writeToFile`、`screenshotInFlight`/`screenshotError` 管理を既存シナリオから踏襲。各ショット前にトースト／チャットを消去し、牛を注視（yaw/pitch を毎 tick 計算して設定）してフレーミングを安定させる。
- 資源パック確認ダイアログは `CombatP3BotScenario` の `dismissPackConfirmIfOpen` 相当（`PackConfirm` 画面なら拒否／キャンセル系ボタンを押下）を流用。

## 4. トリガーと使用コマンド／座標の根拠

### セットアップ（`JOIN_AND_SETUP`、約222〜240行）

同一 tick で一括送信する（OP ボット前提の既存流儀。`AlchemyUiBotScenario` の `tickJoinAndPrepare` も同 tick に7コマンド送信する実績パターン）:

```text
fill 10000 149 10000 10008 149 10008 minecraft:stone
fill 10000 150 10000 10008 154 10008 minecraft:air
gamemode survival <user>
effect clear <user>
clear <user>
kill @e[tag=b272petcow]
tp <user> 10000.5 150 10000.5 -90 20
summon minecraft:cow 10003 150 10000.5 {NoAI:1b,NoGravity:1b,PersistenceRequired:1b,Tags:["b272petcow"]}
```

- 座標はタスク例の `25000,219` ではなく、ハーネスが準備する実証済みアリーナ（`distribution/scripts/real-client-test.ps1:2331-2339` の非 b245c 系: forceload 9990〜10010・床石 y=149・空気 y=150..155）内の立ち位置 `10000.5,150,10000.5` と牛位置 `10003,150,10000.5`（プレイヤーから東 2.5m）。`AlchemyUiBotScenario`（10000 アリーナ）・`PetUiBotScenario`（`tp @s 10000.5 150 ...`）と同系の実証座標で、追加の chunk 生成や浮遊足場が不要。
- `SETUP_WAIT` では「牛が COW_POS の半径3m以内に出現して5 tick安定」＋「ホットバー／オフハンド空（`/clear` 反映待ち。60 tick経過しても空でなければ `/clear` を1回再送）」＋「立ち位置到達（100 tick経過しても未到達なら `tp` を1回再送）」＋「壁時計11.5秒経過」を全て満たしてから進む。牛が150 tick出現しなければ `summon` を1回だけ再送する。ホットバーは `/clear` で空になり、選択スロットは空きの slot 0 に固定する（素手条件）。
- 牛の同定は `client.level.entitiesForRendering()` から `getType().toShortString()` が `"cow"` かつ生存中の最近傍（COW_POS から3m以内）。※初回コンパイルで `EntityType.COW` が 26.2 クライアントマッピングに無いことを確認したため、この表記に統一した（`AlchemyUiBotScenario` の `"interaction".equals(e.getType().toShortString())` と同流儀）。

### トリガー A（338 行）

`sendCommand(client, "combat mode life")`（プレイヤーチャットコマンド）。サーバー側 `CombatModeService.setMode`（`fugu-combat/.../CombatModeService.java:149` 同モード時 AQUA／185-188 行 切替時 GREEN）で `ActionBarOutbox.show("FuguCombat", ...)` の「生活モード」が1回送信される。直前のセットアップ一括送信とは壁時計で11.5秒空ける（`command-spam-threshold-seconds=10` 対策。下記 §5）。

### トリガー B（仕様からの重要な修正あり）

**実 Companion クライアントでは、仕様の「空手ダブルタップ（use_entity 2回）」だけでは発火しない。** 根拠: バニラ fallback の発火条件は `fugu-player-ux/.../PetRpgService.java:1713-1726` の「`!hasEmoteChannel`（`fugu:pet_emote_s2c` をリスンしていない）」であり、実クライアント（Companion Mod が `PetNetworking` で当該チャネルを登録）はこの条件を満たさず、2回目のタップでも `performWildOrMountPetting` に届かない（2-Bot 側 `b272-actionbar-arbiter.mjs` は Mineflayer でチャネル未登録のため発火する）。

そのため本シナリオでは、到達先が同一の製品経路を3層で発火させる（いずれもサーバー側で `performWildOrMountPetting` 成功時に `ActionBarOutbox.show("FuguPlayerUx", ...)`「ウシを優しくなでた！ ♥」を1回送信。文言は `PetRpgService.java:688-692`（`PettableAnimals.java:153` の COW 表示名「ウシ」＋「を優しくなでた！ ♥」））:

1. **ダブルタップ（仕様どおり）**: `gameMode.interact(player, cow, new EntityHitResult(cow, cow.position().add(0, bbHeight/2, 0)), MAIN_HAND)` + swing を約250ms（5 tick）間隔で2回（`interactTap`）。エモートチャネルが無い構成では従来経路で発火する。
2. **素手ホールドなでなで（実 Companion 入力経路）**: 牛を注視しつつ `keyUse` を16 tick（約800ms）保持して解放する。`PetPettingInputController` が SOFT（0.25s〜）を開始し、解放時の STOP でサーバー側 `PetCompanionBridge.handleEmotePacket`（604-621 行、保持450ms以上で報酬）が `performWildOrMountPetting` を実行する。ホールド16 tick は「START_SOFT 受信から STOP 受信まで450ms以上」を満たすための値（SOFT 開始が約250ms地点のため）。
3. **QUICK_PET 直接送信（確実層）**: 解放2 tick後、`PetNetworking.sendEmoteAction(PetEmoteCodec.ACTION_QUICK_PET, cowUuid, 0.0)`（457 行付近）を製品ネットワーキング経由で送信する。サーバー側は `PetCompanionBridge:667-680` で同一の `performWildOrMountPetting` + `ActionBarOutbox.show` を実行する（1秒以内の QUICK 連打制限 `EMOTE_ACTION_MIN_MS=1000` には当たらない単発送信）。送信成否は `report.json` の `metrics.quickPetSent` と `trigger_b` ステップ詳細に記録される。

- 素手条件: メインハンド空はホールド経路（`PetPettingInputController:97`）とバニラ経路（`PetRpgService:1705` の `hand.isEmpty()`）の双方に必須。オフハンドも非契約動物では空を要求される（コントローラ 115-118 行）。`/clear` 後は両方空で、`AIM_B` で再確認する。
- 距離条件: サーバー側 `performWildOrMountPetting` は `PettableAnimals.maxPetDistanceSquared`（牛サイズでは36＝6m）以内を要求し、コントローラ側も5.5m以内。本シナリオは2.5mに配置する。
- 牛タグ `b272petcow` は保護タグ接頭辞（`PettableAnimals:55-73` の `fugu_npc`/`boss`/`fugu_dummy` 等）に一致しないため `canPetWildOrMount` を阻害しない。牛は `NoAI`・`NoGravity`・`PersistenceRequired` で静止し、回復のみ受け、経済・権限への影響はない。

### 後始末

`kill @e[tag=b272petcow]`・`clear <user>`・`effect clear <user>` を送信して `report.json`（`PASS`）を書き、クライアントを切断・終了する。床／空気の `fill` はハーネス準備状態と同一内容の再充填のため復元不要。

## 5. コマンド間隔（スパム閾値）の扱い

- 2-Bot 側（`b272-actionbar-arbiter.mjs:28`）はプレイヤーチャットコマンドを11秒間隔で運用する。本シナリオでは、セットアップ一括送信（OP 前提の実績パターン）とトリガー A の間に壁時計 11.5 秒の間隔を必須条件とした（63 行・282 行）。A→B はチャットコマンドではない（interact／ホールド／プラグインメッセージ）ため、リース2秒以内の後勝ちを実証できる時間内に収まる。
- セットアップ内の一括送信自体は、OP ボットで同 tick に複数コマンドを送る既存実クライアントシナリオ（`AlchemyUiBotScenario` の `gamemode`/`clear`/`fill`/`tp` 等）の前例に従う。`PlayerCommandPreprocessEvent` 側に `fugu` 系コマンドの間隔制限は見当たらず（該当リスナは各プラグインのセッションガード等のみ）、`/combat` は通常のプレイヤーコマンド権限で実行される。

## 6. コンパイル結果

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-companion-fabric:compileClientBotJava --no-daemon
```

- 初回: **FAILED**（`EntityType.COW` が 26.2 クライアントに存在しない）→ `"cow".equals(e.getType().toShortString())` へ修正。
- 修正後: **BUILD SUCCESSFUL in 17s**、さらに撮影前整理の小修正後 **BUILD SUCCESSFUL in 9s**（`:fugu-companion-fabric:compileClientBotJava` 実行成功。`FishingUiBotScenario` の非推奨APIノートは既存警告で本シナリオとは無関係）。

## 7. 未実行事項（明記）

- **実クライアント（Fabric + Companion + clientBot）の起動・実行はしていない**（指示どおり指揮官が別途実施）。`real-client-test.ps1` の実行、スロット予約、Paper 起動、スクリーンショット実物、`report.json` の実物は全て未取得。
- したがって「A の文言が画面に表示される」「B が A を上書きする」「2.8〜3.8秒で自然フェードする」は**未検証**。本シナリオの `PASS` 判定は「各フェーズが例外なく完了し8枚撮影できたこと」であり、アクションバー文言の可視性は指揮官の Visual QA 判定に委ねる（スクリーンショット証跡付きのみ「検証済み」とする規約どおり）。

## 8. 残リスク

1. **ホールド経路のマウス入力再現性**: `keyUse.setDown(true)` による保持で `PetPettingInputMixin`（`Minecraft.startUseItem` HEAD）が捕捉されるかは実機未確認。`AlchemyUiBotScenario` のポーション飲用（同 API で成立実績）とはフック位置が異なる。失敗しても QUICK_PET 層（3層目）が同一サーバー処理を発火させるため、画面証跡自体は層2の成否に依存しない設計とした。親検証で `metrics.quickPetSent=false` の場合はプラグインチャネル登録状態の確認が必要。
2. **A リース（2秒）と撮影ストールの競合**: スクリーンショット書き出し中は tick が進まないため、A 送信から B 到達までの壁時間が設計想定（約1.5〜1.9秒）を超え、サーバー側リースが切れた後に B が受理される可能性がある。その場合でもバニラ側表示（約3秒）は A が残っており、B がそれを置き換える画面は得られるが、「リース有効中の後勝ち」の厳密な証明は 2-Bot 側シナリオ（管理コマンド照会）が正本であり、本シナリオは画面証跡専用である。
3. **OP 前提**: `-NoAutoOp` で実行するとセットアップの OP コマンド群（`fill`/`tp`/`summon`/`kill`/`gamemode`）が権限不足で失敗し、`SETUP_WAIT` がタイムアウト（1600 tick）→ FAIL になる。実行時は自動 OP（既定）を使うこと。トリガー A 自体は通常プレイヤー権限で可能だが、足場・牛配置が OP 必須のためシナリオ全体としては OP 前提とした。
4. **資源パック確認の拒否流儀**: `CombatP3BotScenario` と同じく拒否ボタンを押下する。検証スロットでパック必須（強制切断）設定の場合は接続維持が別途必要になるが、既存シナリオの実績範囲内。
5. **フェード時刻の目安依存**: 07/08 の時刻はバニラのアクションバー表示時間（約3秒＋フェード）に基づく目安であり、26.2 の描画仕様変更時は 07 に文言が残る可能性がある。08（B+3.8秒）で消えていることの確認を主証跡とすること。連続フレーム（`FUGU_BOT_FRAMES_DIR`）併用時はフェード遷移そのものを追える。
6. **同モード時の A 文言**: `/combat mode life` は同モード時 AQUA／切替時 GREEN のいずれでも FuguCombat 所有になるため、文言の色は実行時モード依存（2-Bot 側レポートの記録どおり）。画面判定では「生活モード」の文言そのもので比較すること。
