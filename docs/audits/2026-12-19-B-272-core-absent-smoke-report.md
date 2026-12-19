# B-272 Core 非配置構成スモーク 検証レポート（実行前の準備記録＋実行結果）

- 作成: 2026-12-19（実装担当サブエージェント）
- ブランチ / HEAD: `feat/b272-actionbar-arbiter` / `42c89b61`
- 状態: **実行済み（2026-12-19 13:42〜13:44）— 結果は FAIL（4 モジュール中 1 モジュールのみ実証）**。詳細は末尾「## 実行結果」節。実行時証跡: [live-test-core-absent-smoke.json](2026-12-19-B-272-evidence/core-absent-smoke/live-test-core-absent-smoke.json) / [latest.log](2026-12-19-B-272-evidence/core-absent-smoke/latest.log)。
- 目的: パトロール D P2-2（[patrol-D](2026-12-19-B-272-patrol-D.md)）／台帳 §5 3b 対応。`FuguCore.jar` を配置しない隔離構成で任意依存4モジュールが enable し、各 `*ActionBarCompat` の直接 one-shot（`player.sendActionBar`）が実際に送られることを実行時に確認するための検証用シナリオと手順を用意する。

## 成果物（本タスクの所有ファイルのみ）

| ファイル | 内容 |
|---|---|
| `distribution/live-test/scenarios/b272-core-absent-smoke.mjs` | Mineflayer シナリオ（bot は `fugubot1` のみ） |
| `distribution/scripts/b272-core-absent-smoke.ps1` | ephemeral 準備〜live-test実行〜証跡保存〜削除のオーケストレータ |
| `docs/audits/2026-12-19-B-272-core-absent-smoke-report.md` | 本レポート |

製品コード・既存ファイルは一切変更していない。`git status` 上の他の変更（`fugu-companion-fabric/...` 等）は本タスク開始前から存在するもので、触れていない。コミットなし。

## 隔離構成（オーケストレータが作るもの）

- 配置先: `%LOCALAPPDATA%\Temp\opencode\b272-core-absent-smoke`（`C:\Users\12100f\AppData\Local\Temp\opencode\b272-core-absent-smoke`）。ライブテストの `Resolve-FuguTargetIdentity`（`distribution/scripts/lib/infra-common.ps1:380-392`）で `%TEMP%` 配下は `SYNTHETIC_ISOLATED`（許可）に分類されることを確認済み。`live-test.ps1:1518-1519` のゲートを通過する想定。
- ポート: Paper `1127` / RCON `25579`（slot の 1123-1125 / 25575-25577 と衝突しない）。オーケストレータは両ポートが使用中なら拒否する（他プロセスは止めない）。
- `paper.jar` は `distribution/artifacts/paper-26.2-87.jar` からコピー。`eula=true`、`ops.json=[]`、`server.properties` は `online-mode=false` / `server-ip=127.0.0.1` / `enforce-secure-profile=false` / `level-seed=20261219` / `view-distance=4` / `simulation-distance=4` / `spawn-protection=0` 等。live-test が RCON 等を一時変更し、終了時にバイト復元する（既存仕様）。
- `plugins/` には対象4 JAR のみ（ビルド済み最新ソース: `%LOCALAPPDATA%\Temp\fugu-build\wt-b272-actionbar-arbite-dd97d051\<module>\libs\`。存在を確認済み。無ければオーケストレータが `:fugu-raid:jar :fugu-potions:jar :fugu-lounge:jar :fugu-mob-bridge:jar` を再生成する）。配置後に「JAR 4本以外・FuguCore を含む構成」を拒否する検証を入れた。
- プラグイン設定は ephemeral 内のみ事前配置:
  - `FuguMobBridge/config.yml`: `pack-spawn.enabled=true, min-players=1, check-interval-seconds=15, cooldown-seconds=30, spawn-radius-min=12, spawn-radius-max=16, announce=true`（コード側 clamp: `MobBridgeConfig.java:151-152` の `Math.max(15,...)` / `Math.max(30,...)` の範囲内）。
  - `FuguPotions/config.yml`: 同梱既定をコピーし、`resource-pack.enabled=false`（不要なHTTP競合回避）と `kinds.decoy_clone.duration-seconds=10`（代替トリガー短縮。clamp 1-86400: `PotionTuning.java:98`）のみ差し替え（置換箇所が各1件でなければ拒否）。
  - `FuguLounge/config.yml`: 同梱既定をコピーし、`resource-pack.enabled=false` のみ差し替え。
  - `FuguRaid/config.yml`: 同梱既定のまま（`raid.mobs.spawn-in-test=false` 既定）。

## enable 可否についての静的見通し（重要・断定しない）

4モジュールは `dev.fugu.api.*`（`fugu-core-api`、compileOnly）を参照しており、`FuguCore.jar` 無しで本当に enable できるかは静的には断定できない。シナリオ Step 1 が RCON `plugins` 出力と起動ログ `<Plugin> enabled` 行、ならびに `NoClassDefFoundError` 等の行を証跡として記録し、enable できないモジュールは不正に回避せず FAIL として記録する設計にした。

- `FuguMobBridge`: メインクラスの `registerMapEventProvider` は `Class.forName` ガードあり（`FuguMobBridgePlugin.java:163-191`）。一方 `koma/KomaSoftDeps.java:3-4` が API 型を直接 import しており、koma 系クラスのロード時に触れる可能性がある。
- `FuguRaid`: Hub/MapEvent 登録は `Class.forName` ガードあり（`FuguRaidPlugin.java:296-358`）。一方 `RaidResidueService.java:3` が `BossResidueCatalog` を参照し、無条件に構築される（`FuguRaidPlugin.java:105`）。
- `FuguPotions`: `onEnable` で `PotionEquipmentProvider`（`dev.fugu.api.trader.TraderEquipmentProvider` を実装: `PotionEquipmentProvider.java:3-5`）を無条件に構築・登録する（`FuguPotionsPlugin.java:52-55`）。インターフェース解決で `NoClassDefFoundError` となり enable 失敗する可能性が高い（静的予測）。
- `FuguLounge`: `onEnable` で `LoungeEquipmentProvider`（API インターフェース実装）を無条件に構築する（`FuguLoungePlugin.java:246-253`）。また `principalHandle()`（:505-522）や `loadCoreService`（:524-531）は `LinkageError` 捕捉経路があるが、`:246` の構築自体はガードされていない。enable 失敗の可能性が高い（静的予測）。

いずれも実行時の実ログが正本であり、本レポートは「Core 非配置で enable できる」ことを主張しない。

## 各モジュールの最小トリガー（コード根拠）

共通: シナリオは `set_action_bar_text` / `action_bar` パケットと bot `actionBar` イベントを併用し、同文250ms重複を抑止して採取する（`b272-actionbar-arbiter.mjs` の `attachActionBarCollector` 流用）。各モジュールについて「enable成功／非空パケット受信（実文言・時刻）／その区間の空パケット0件」を検証し、`ctx.note` に残す。Core が不在のため各 Compat 内の直接 `sendActionBar` 経路が通る構成になる（参考: `MobActionBarCompat.java:53-55`、`PotionsActionBarCompat.java:42-44`、`LoungeActionBarCompat.java:42-44`、`RaidActionBarCompat.java:48-50`）。

| モジュール | トリガー | 根拠（ファイル:行） | 期待文言 |
|---|---|---|---|
| FuguMobBridge | 自然パック発生を待つ（survival・台上・抵抗600秒付与）。15秒周期tickを最大90秒観察 | `CrazyPackSpawner.java:61-77`（timer）, `:125-185`（tick）, `:163-173`（announce＋Compat） | 「イカれの群れが近づいてくる…（N体）」 |
| FuguPotions | RCON `fugupotion give fugubot1 ore_sonar 1` → 装備して飲む。代替: `decoy_clone` を飲んで切れを待つ | `PotionCommand.java:72-118`, `PotionSpecialEffects.java:369-379`（tick）, `:683/:694`（Compat）, 代替 `PotionService.java:441`＋`PotionTexts.java:233` | 「鉱脈ソナー：…」／代替「幻影デコイが切れた」 |
| FuguLounge | RCON `lounge admin give fugubot1 roulette`（Core経済を経由しない管理者付与）→ `block_place` で設置 → 南/西/東から視線を合わせ Aim HUD を待つ。代替: interaction への `use_entity` | `LoungeCommand.java:2066-2119`, `RouletteManager.java:1281-1414`（Aim HUD）, `:763-770`（着席案内）, `:780-782`（Compat） | 「チップ:…／ホイール…／着席しました」等 |
| FuguRaid | OPで `/raid test 12345`（ラン開始・課金なしで生成ワールドへ移動）→ `/raid map` から1F上昇エレベーター座標 → TPして盤を右クリック（`activateBlock`） | `RaidCommand.java:243-262`, `RaidWorldService.java:401-479`, `RaidLiftService.java:333-398`, `:502-511`（充電Feedback）/` :388`（近づいてください） | 「▲ 2F へ上昇 […]」等 |

補足:
- MobBridge のスポーン地点は中心から12-16m・全プレイヤーから10m以上（`CrazyPackSpawner.java:230-265`）のため、台は65x65の石台にしてスポーンが台上に収まるようにした。
- Lounge の設置は既存シナリオ `b204-lounge-roulette.mjs` の `placeFloorTable` と同じ書式（床ブロックへの `block_place` direction=1）。
- Raid の盤座標取得と `activateBlock` は既存シナリオ `b149-raid-reborn.mjs` のリフト検証（:583-645）と同じ書式。ただし本シナリオは課金ランを開始せず、`/raid test` のテスト移動のみを使う（`RaidWorldService.join` はラン進行中でない限りテスト移動を許可する: :405-409）。

## シナリオの検証内容（ステップ構成）

`run.mjs` の `ctx.step` は例外で全体が止まるため、各モジュールの失敗は step 内で `results` に記録して継続し、最終ステップでまとめて FAIL させる（隠さない）。

1. 前提確認: `plugins/` の JAR 一覧で4本のみ・FuguCore不在、RCON `plugins` で FuguCore不在、4プラグインの enable 状態（plugins出力＋ログ）、`NoClassDefFoundError` 等の行を記録。`fugubot1` 参加、OP化（開始時状態を記録し終了時に復元）、survival、台設置。FuguCore が存在する場合は構成エラーとして即失敗。
2. FuguMobBridge: 90秒以内の自然発生Compat表示と空0件。
3. FuguPotions: ore_sonar 飲用（20秒）→ 未受信なら decoy_clone 切れ（45秒）へ代替し、どちらか受信＋空0件。
4. FuguLounge: 付与→設置（2回まで試行）→ Aim HUD（5姿勢）→ 代替 `use_entity` の順でCompat表示＋空0件。
5. FuguRaid: `/raid test 12345` 移動（240秒）→ `/raid map` 座標取得 → 盤右クリック後のCompat表示（25秒）＋空0件。最後に実行し、他トリガーと干渉しない順序にした。
6. 最終判定: 1モジュールでも未達なら全要約付きで例外（FAIL）。

`budgetMs` は22分（ステップtimeout合計19.5分＋後始末余白）。終了時（finally）に `raid end`、パックゾンビ掃討、`fugupotion clear` / `effect clear` / `clear`、台撤去、OP復元を行う（ephemeral は破棄されるため最小限）。

## 静的確認結果（今回実施・Paper起動なし）

- `node --check distribution/live-test/scenarios/b272-core-absent-smoke.mjs` → PASS（exit 0）。
- `b272-core-absent-smoke.ps1` の PowerShell 構文解析（`Language.Parser::ParseFile`、実行なし）→ PASS（エラー0件）。
- ビルド済みJAR4本の存在を確認: `FuguRaid-0.1.0-RAID.jar` / `FuguPotions-0.1.0-POTIONS.jar` / `FuguLounge-0.1.0-LOUNGE.jar` / `FuguMobBridge-0.1.0-S1.jar`（`%LOCALAPPDATA%\Temp\fugu-build\wt-b272-actionbar-arbite-dd97d051\<module>\libs\`）。`distribution/artifacts/paper-26.2-87.jar` も存在確認済み。
- トリガー文言・IDのコード照合: `ore_sonar` / `decoy_clone` は `PotionKind.java:20/:23`、`fugupotion give` は `PotionCommand.java:72-118`、`lounge admin give` は `LoungeCommand.java:2066-2119`、Mob設定のclampは `MobBridgeConfig.java:151-152`、Raid移動文言「レイドへ移動しました」は `RaidWorldService.java:445-451`。
- 未実施事項: Paper起動、live-test実行、実ログ確認はいずれも未実施（次節の手順で指揮官指示後に実行）。

## 実行手順（指揮官の再指示後に実施）

推奨（オーケストレータ経由）:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\b272-core-absent-smoke.ps1
```

この1コマンドで次を行う: ポート確認（1127/25579使用中なら拒否）→ JAR確認（不足時のみ再生成）→ ephemeral作成（`paper.jar`＋対象4 JARのみ＋config事前配置、FuguCore混入チェック）→ `live-test.ps1 -Target <ephemeral> -NoCoord -NoShots -Scenario b272-core-absent-smoke -EstimateMinutes 20` → `logs/latest.log` と最新evidence（`distribution/spikes/evidence/live-test/*b272-core-absent-smoke*`）を `%LOCALAPPDATA%\Temp\opencode\b272-core-absent-smoke-evidence\<日時>\` へ保存 → ephemeral削除（`-KeepEphemeral` で残せる）。終了コードは live-test の成否を伝播する。

準備だけして残す場合:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\b272-core-absent-smoke.ps1 -PrepareOnly
```

手動実行する場合の同等コマンド:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 -Target "$env:LOCALAPPDATA\Temp\opencode\b272-core-absent-smoke" -NoCoord -NoShots -Scenario b272-core-absent-smoke -EstimateMinutes 20
```

- `-EstimateMinutes 20`: 初回の `/raid test` 生成時間を見込むため。`-NoCoord` のため予約リースTTLには影響しない（隔離実行。スロット・他レーンのJavaには触れない）。
- 実行後は evidence JSON の各ステップ詳細と `latest.log`（特に対象4プラグインのenable行・`NoClassDefFoundError` 等）で判定すること。enable失敗モジュールがあれば「Core非配置構成は未実証」とし、その事実をそのまま記録する（バイパス追加はしない）。
- ephemeral の手動削除時は正確なパス `%LOCALAPPDATA%\Temp\opencode\b272-core-absent-smoke` のみを対象にすること。

想定時間: Paper起動＋台帳ステップで最大約20分（Raid生成が支配的）。MobBridgeの初回tickはenable後15秒周期のため、bot参加後も数tick以内に発火候補が出る。

## 未実行の明記と待機理由（実行前の記録）

> 実行前の記録: 以下は準備完了時点の記載であり、実行結果は末尾「## 実行結果（2026-12-19 13:42〜13:44・指揮官実行）」を正本とする。

スロット3で別のタイミング厳密なライブテストが実行中のため、指示どおり今回は Paper を起動していない（シナリオ・スクリプトの作成と静的確認のみ）。実行は指揮官から改めて指示された時点で上記手順により行う。本レポートのいかなる記述も「Core非配置構成の実行時確認」を主張するものではない（台帳 §5 3b のとおり、実行時証跡が取れるまで未実証として扱う）。

---

## 実行結果（2026-12-19 13:42〜13:44・指揮官実行）

### 実行コマンドと補正

- 初回実行で `plugins jars mismatch ... actual=[]` となった。原因は本スクリプトが **LF のみの改行** で書かれており、Windows PowerShell 5.1 が LF のみの `.ps1` を誤解釈（行番号ずれ・変数代入の取りこぼし）したこと。既存 `.ps1` と同じ **CRLF（BOM なし UTF-8）** へ変換したところ正常動作した（製品コード・シナリオには影響なし。`.mjs` は LF のまま）。
- 実行: `powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\b272-core-absent-smoke.ps1 -Force`
  - ephemeral: `%LOCALAPPDATA%\Temp\opencode\b272-core-absent-smoke`（準備時は `paper.jar`＋対象 4 JAR のみ。実行中は live-test ハーネスが ViaVersion/ViaBackwards の 2 JAR を一時追加し、終了時に削除＝`viaJarsRemoved=true`、実行時の plugins は 6 JAR。`FuguCore` は不在のまま。ports 1127/25579。終了後に削除済み）
  - live-test exit=1 → smoke script exit=1、`pass=false`、durationMs=129773、`fuguOrViaErrorCount=17`、`newErrorCount=21`
  - 証跡: [live-test-core-absent-smoke.json](2026-12-19-B-272-evidence/core-absent-smoke/live-test-core-absent-smoke.json)、[latest.log](2026-12-19-B-272-evidence/core-absent-smoke/latest.log)（元の保全先: `%LOCALAPPDATA%\Temp\opencode\b272-core-absent-smoke-evidence\20261219-134446`）
  - ephemeral の `server.properties` / `ops.json` は live-test によりバイト一致復元、ephemeral ディレクトリは削除済み。

### モジュール別結果（実ログが正本）

| モジュール | enable | アクションバー直接経路 | 実ログの根拠 |
|---|---|---|---|
| **FuguRaid** | **成功** | **成功（PASS）** | ログ: `FuguRaid enabled (...)`（`FuguCore HubPanelProvider not available; skipping raid companion panel` / `MapEventProvider not available` はガード済みで続行）。`/raid test 12345` → `/raid map` → リフト盤右クリックで **非空アクションバーパケット 10 件**（例 `▲ 2F へ上昇 [░░░░░░░░░░] 2.0s`）、`emptyInWindow=0`、`pass=true` |
| **FuguPotions** | **失敗** | 未到達 | `[FuguPotions] Enabling` 直後に `java.lang.NoClassDefFoundError: dev/fugu/api/trader/TraderEquipmentProvider`（`FuguPotionsPlugin.onEnable(FuguPotionsPlugin.java:52)`）→ `Disabling FuguPotions`。`enabled(log)=false`。シナリオは `/fugupotion give` のアイテム待ちタイムアウトで FAIL 記録 |
| **FuguLounge** | **失敗** | 未到達 | `java.lang.NoClassDefFoundError: dev/fugu/contracts/ids/AccountId`（`LoungeEconomy.<clinit>(LoungeEconomy.java:31)` → `FuguLoungePlugin.onEnable(FuguLoungePlugin.java:116)`）→ `Failed to enable FuguLounge; disabling cleanly`。シナリオは `/lounge admin give` のアイテム待ちタイムアウトで FAIL 記録 |
| **FuguMobBridge** | 成功（一部イベント登録失敗をログ） | **失敗** | enable 自体は成功（`FuguMobBridge enabled (... pack=true ...)`。ただし `CrazyMobDropListener` は FuguGacha 不在のため登録失敗ログ）。15 秒周期の `CrazyPackSpawner.tick` が毎回 `java.lang.NoClassDefFoundError: dev/fugu/api/difficulty/ServerDayQuery`（`CrazyPackSpawner.spawnPack(CrazyPackSpawner.java:204)`）で例外 → 90 秒観測でアクションバーパケット **0 件**（`window.count=0`）で FAIL |

### シナリオ判定の補足（軽微）

- RCON `plugins` 出力は無効化（赤表示）されたプラグイン名も含むため、文字列包含による `enabledByPlugins` は Potions/Lounge でも true になった。`enabledByLog`（`<Name> enabled` 行）は正しく false で、最終判定・各 FAIL 詳細も実態どおり FAIL。誤って PASS にはなっていない（判定ロジックの軽微な粗さとして記録）。

### 結論・解釈

- **FuguRaid のみ、FuguCore.jar を配置しない構成で「enable 成功・非空アクションバー直接 one-shot 動作・空パケット 0」を実行時に実証した。**
- FuguPotions / FuguLounge / FuguMobBridge は、FuguCore.jar 不在では **B-272 以前から存在する非アクションバー用途の Core API / Contracts 依存**（`dev.fugu.api.trader.TraderEquipmentProvider`、`dev.fugu.contracts.ids.AccountId`、`dev.fugu.api.difficulty.ServerDayQuery`）により enable または表示経路が失敗する。これらは B-272 の Compat 追加や actionbar API 参照に起因するものではない（設計メモ §2.2「CoreなしでAPIクラスが読み込めるとは仮定しない」のとおり、FuguCore.jar は core-api / contracts クラスの唯一の供給元）。
- したがって **「Core 非配置構成で 4 モジュールすべてが動作する」とは記録しない**。台帳 §5 3b の「4 モジュール起動＋各 1 回表示」および設計メモ §7.1 の検証項目「Core 非配置で任意依存 4 本がロードでき…」は未達（1/4 実証、3/4 は既存依存により不可）。3 モジュールの Compat 直接経路（`isCorePresent=false` 時の `player.sendActionBar`）自体は各モジュールの Compat 単体テスト（`RaidActionBarCompatTest`・`PotionsActionBarCompatTest`・`LoungeActionBarCompatTest`・`MobActionBarCompatTest`、seam 強制）と、actionbar API を参照しない静的検査で検証済み。
- Core 非配置構成の 4 モジュール完全動作は B-272 の変更対象外（既存のソフト依存の実態）であり、B-270 の前提（承認済み構成には FuguCore が存在し正規サービスが所有確認に応じる）には影響しない。ただし台帳 §5 3b の表現は本結果に合わせて更新する。
