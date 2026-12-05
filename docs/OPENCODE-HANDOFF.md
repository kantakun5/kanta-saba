# opencode への引き継ぎ（不変ルール・環境・Companion 鉄則）

作成: 2026-10-21 / 更新: 2026-12-05  
対象: opencode 等のハーネスで動く全エージェント  
現在の進捗・残件は [NEXT-CONTEXT.md](NEXT-CONTEXT.md) と正本 [STATUS.md](STATUS.md) を参照。この文書は **不変の分担・決まり・環境・コマンド・Companion 鉄則・凍結プロトコル** のハンドブック。

## 0. この文書の読み方

1. 先に [NEXT-CONTEXT.md](NEXT-CONTEXT.md) と [STATUS.md](STATUS.md)「いまここ」を読む
2. 初回または判断に迷ったとき本書を確認する
3. 着手する計画書（`docs/batches/`）と触るモジュールのコードを読む

ユーザーは英語を読まない。返事・質問・報告・計画書・コミット本文は日本語で書く（コード識別子は英語可）。

---

## 1. 分担

### opencode がやること（デザイン以外の全部）

- 計画書作成、`STATUS.md` 更新、CLOSED 化
- Java / Gradle 実装、設定ファイル、スクリプト（PowerShell / Node mineflayer）
- 単体テスト、ビルド、検証ステージ、2-Bot / 実クライアント Bot 検証
- コミット（`FuguGachaTickets.zip` 除外・push なし）
- 本番配備（その会話の明示 OK 時のみ。§4 厳守）
- 進捗 Discord 投稿（`progress-report.ps1`。自動のまま）
- 調査（互換・API・規約・ログ）とユーザー質問（選択肢を短く並べる）

### opencode がやらないこと（デザイン）

| 範囲 | 例 |
|------|----|
| 見た目 | GUI・HUD・画面配置、色、アイコン、アニメの見え方 |
| 文言表 | `docs/design/*-COPY.md` の新規作成・書き直し |
| サイト | `distribution/patchnotes-site/` や knt5 サイトの見た目 |
| 素材 | リソースパック、テクスチャ、モデル（BetterModel）、フォント |
| 道具 | `.cursor/skills/refero-design/` を使う仕事 |

境目の決まり:
- 文言が必要なら既存表の調子で**仮の文**を入れ、計画書の結果欄に「文言: デザイン待ち」と仮文一覧（ファイル・行）を書く
- 既存文言表に文があればそのまま使う。配置は既存画面と同等で最小限にし、見た目を作り込まない
- 数値（値段・確率・時間・倍率）はデザインではないが、決めるのはユーザー（§6）

### ユーザーにしかできないこと

- 本番へ載せる OK を出す
- 実クライアント（Companion 導入）での手触り・目視合格（AI が代理合格にしない）
- 日数モブの日数 n 決定、値段・確率・税率などの数値決定
- playit トンネル作成、Discord 管理画面の操作

---

## 2. プロジェクトの目標

**Fugu** は身内向け Minecraft Java 26.2 サーバー（Paper プラグイン群＋Fabric Companion の monorepo、40 モジュール、`settings.gradle.kts`）。

1. 友達が毎日遊べる独自経済（ふぐコイン）とやり込み要素
2. 経済が壊れない仕組み（AI 価格提案、税焼却、稼ぎ・賭け上限）
3. Discord 一体化（リンク必須、双方向チャット、画像、不在中まとめ）
4. 本番データの完全保護（DB と `playerdata` 非接触）
5. テストはエージェントが自動実行（人は手触りと見た目のみ）

**後回し（D-022）**: 元ルート工程 3〜8（人 2 名承認 `D-019` / 完全メンテナンス FSM `D-016` / 検証済みコールドバックアップ `D-010`・`D-015` / 外部コントローラー独立保存先）はユーザーが「やる」と言うまで触らない。設計台帳: [plans/INDEX.md](../plans/INDEX.md) / 対応表: [ROUTE-VS-NOW.md](progress/ROUTE-VS-NOW.md)。

---

## 3. 場所とコマンド

### 検証 3 スロット vs 本番（取り違えない）

| 環境 | パス | ポート（Paper / RCON / 補助） | 扱い |
|---|---|---|---|
| 検証 `slot-1` | `C:\Users\12100f\Desktop\26.2` | `1123` / `25575` / `8165-8167` | `priority=9`（人間確認用に温存） |
| 検証 `slot-2` | `%LOCALAPPDATA%\fugu-verify\slot-2` | `1124` / `25576` / `8265-8267` | `priority=1`（AI 第 1 候補） |
| 検証 `slot-3` | `%LOCALAPPDATA%\fugu-verify\slot-3` | `1125` / `25577` / `8365-8367` | `priority=2`（AI 第 2 候補） |
| **本番** | `C:\Users\12100f\Desktop\26.2 - コピー` | `25565`（`atoms-buy.tun.ply.gg`） | **その会話の明示 OK 時のみ** |

Paper `26.2-87` / JDK `C:\fugu-work\tools\jdk-25` / Gradle `C:\gradle-home-fugu` / 本番起動は本番フォルダ `start.bat`。

### ビルド（worktree 自動分離）

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat <タスク> --no-daemon
```

出力先は `<LOCALAPPDATA>\Temp\fugu-build\<slug>-<hash8>` へ自動分離される（`fugu-env.ps1` / `build.gradle.kts` 共通）。

### ステージ・ロールバック・`B-092` 本番配備時の注意点

```powershell
distribution\scripts\stage-prod-26.2.ps1 -Target auto -StageS5 -StageS6F -StageNext -StageS9 -StageS10
distribution\scripts\rollback-26.2.ps1 -Target <パス> [-DryRun]
```

- `-StageNext` 必須。既存 `config.yml` は保持し、事前バックアップ（`plugin-backups\stage-*`）と旧 `FuguServerShop.jar` 自動削除を実施
- `rollback-26.2.ps1` は `-AllowProduction` 本番ガード・SHA-256 事前照合・`-DryRun` 付き
- **`B-092` 本番配備時の必須注意点**: (1) その会話の明示 OK、(2) `companion-required: false` 維持（configuration-phase hello 未実装のため）、(3) 検証 vs 本番 `config.yml` 差分（秘密除外）を手動反映、(4) `rollback-26.2.ps1` 確認、(5) 起動後に `/difficulty status` → `/difficulty setday <n>` → `stage-prod-26.2.ps1 -ApplyLevelledMobsRules`

### 検証・調整・投稿・コミット

```powershell
distribution\scripts\live-test.ps1 -Scenario <名前>        # 既定 -Target auto / 2 回連続 PASS
distribution\scripts\real-client-test.ps1 -Scenario <名前>  # verify-server,gui-client 確保・スクショ証跡
distribution\scripts\fugu-coord.ps1 status                  # 並列状態・予約確認
distribution\scripts\fugu-coord.ps1 check-main-clean        # main クリーン確認
distribution\scripts\progress-report.ps1 -Batch B-xxx -Scenario <名前>
```

- コミット: `git -c user.name=kanta -c user.email=kanta@local commit -m "..."`
- **`distribution/resourcepack/FuguGachaTickets.zip` を毎回外す**。`.gradle/`・`build/`・秘密は除外。リモートなし（push しない）

---

## 4. 絶対の決まり

- **秘密（閲覧・出力・コミット禁止、確認はサイズ/ハッシュのみ、コピーは `Copy-Item` のみ）**: `26.2\ai-worker\typesafe-api-key.txt`、`secrets/progress-report/`、`plugins/FuguDiscordHub/kimi-api-key.txt`、`media-gateway.secret`、全 `*.secret`、webhook URL ファイル
- **本番**: その会話の「本番へ載せてよい」無しで 1 ファイルも変更しない（計画書や過去会話の OK 不可）。コマンド時は本番 Target を明示
- **プレイヤーデータ**: DB、`playerdata`、`bags.yml` をコピー・上書き・移行しない
- **ボットと人**: ボットは `fugubot1`〜`fugubot3` のみ。人の OP 名 5 名（`kanntakun05`/`poterian0818`/`kantatest`/`sato`/`ttmhs417`）禁止。offline-mode は `127.0.0.1` 限定
- **日数モブ**: 本番 `-ApplyLevelledMobsRules` は `/difficulty status` → `/difficulty setday <n>` ＋ユーザー OK 後のみ
- **止めたもの**: ルーン他スポーク（`D-066` 停止）は再開しない
- **UAC（管理者昇格）絶対禁止**: ユーザー権限ツールで代替し、不可欠時のみ `NEEDS-ADMIN.md` へ記録して止まる

---

## 5. 作業の進め方

- **計画書先行（`.cursor/rules/work-batch-plans.mdc`）**: [batches/README.md](batches/README.md) 形式で計画書作成 → `STATUS.md` 更新 → 計画内のみ実装 → CLOSED 化＆`ROUTE-VS-NOW.md` 更新
- **並列運用（`T-PARALLEL-COORD`）**: 起動時に `fugu-coord.ps1 status` / `check-main-clean` を実行し、他セッション稼働または `main` 汚れ時は自動 worktree 隔離＋`lane-register`（モジュール重複時のみ事前確認）。検証は予約キュー経由（`-Target auto`）、作業ブランチでは `STATUS.md` / `NEXT-CONTEXT.md` 非編集（明示指示除く）。マージは `acquire -Resources merge -Wait` → `check-main-clean` → `release` → `lane-done`。詳細は [PARALLEL-SESSIONS.md](ops/PARALLEL-SESSIONS.md)
- **テストと報告**: 触ったモジュールの単体テスト全実行（既知環境依存失敗 2 件: `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`、`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`）。ライブ 2 回連続 PASS＋実クライアント時はスクショ証拠付きのみ「検証済み」。人目視は [VISUAL-CHECKS.md](ops/VISUAL-CHECKS.md)。報告は日本語・結論先・短く・選択肢＋おすすめ 1 つ・生ログ非貼付

---

## 6. 決めるのはユーザー（勝手に決めない）

- 値段・確率・税率・上限・倍率・時間などの数値
- 新機能の追加可否・優先順 / 本番への反映可否
- 外部サービス（API・プラグイン・トンネル）の追加
- 友達に見える仕様変更（参加条件・必須 mod 等）

提案時は「いまの値 / 案 / 理由」を短く並べる。

---

## 7. Companion（クライアント mod）鉄則 & 凍結プロトコル

- `gui.setScreen` のみ使用（`setScreenAndShow` 禁止）
- 描画スレッド非ブロック（DL・デコード・読込は別スレッド、テクスチャ登録は次 tick 以降）
- 描画中の例外を捕捉して落とさない。`extractBackground` は 1F 1 回まで
- 閉じ時・追い出し時にテクスチャ解放。稼働中 `.minecraft/mods` の JAR 差し替え禁止（`mods-backup` 退避から）
- **`src/clientBot/` 完全隔離**: Bot コードは `fugu-companion-fabric/src/clientBot/` に隔離し、本番 JAR 混入 0 件を保証
- 既定キー: ファイル送信 `J`（`O` はバニラフレンド）、クリップボード `U`、職スキル `R` / `H`、戦闘モード切替 `G`、戦闘画面 `I`（スキル `Q`/`E`/`R`/`Z`/`X`・回避 `F`・ウルト `V`・マクロ `C`・視点 `K`/`L`）

### 凍結プロトコル一覧（互換破壊禁止）

| チャネル / 識別子 | 用途 | 制約 |
|---|---|---|
| `HelloC2S 0.1.0` | クライアント握手（フレーム版 1） | `0.1.0` 固定（変更で参加拒否） |
| `fugu:media_*` v1 | `fugu:media_offer` / `fugu:media_config` | 既存互換維持 |
| `FCS1` / `FCI1` | 戦闘 HUD / 戦闘インベントリ・ロードアウト・マクロ | v1 互換維持 |
| `FCM1` / `FCA1` | モーション定義ホットリロード / アクター同期 | v1 互換維持 |
| `FCT1` / `FCR1` | ルーンツリー S2C / C2S | v1 互換維持 |
| `FSH1` / `FSA1` | ショップ 3D UI・AI 交渉 S2C / C2S | v1 互換維持 |

---

## 8. よく使う資料

| 資料 | 中身 |
|---|---|
| [NEXT-CONTEXT.md](NEXT-CONTEXT.md) / [STATUS.md](STATUS.md) | 到達点・やらないこと / 実装進捗の正本 |
| [ops/PARALLEL-SESSIONS.md](ops/PARALLEL-SESSIONS.md) | 複数セッション並列・3 スロット・予約キュー |
| [ops/LIVE-TEST.md](ops/LIVE-TEST.md) / [ops/VISUAL-CHECKS.md](ops/VISUAL-CHECKS.md) | 2-Bot ＆実クライアントテスト / 目視確認一覧 |
| [ops/USER-REAL-CLIENT-TEST-CHECKLIST.md](ops/USER-REAL-CLIENT-TEST-CHECKLIST.md) | ユーザー帰宅後の実機手触り確認チェックリスト |
| [ops/MEDIA-GATEWAY-PLAYIT.md](ops/MEDIA-GATEWAY-PLAYIT.md) | MediaGateway 公開 URL と本番運用 |
| [batches/README.md](batches/README.md) / [batches/T-PARALLEL-COORD.md](batches/T-PARALLEL-COORD.md) | 計画書テンプレ / 並列基盤仕様 |
| [batches/B-092-PROD-DEPLOY.md](batches/B-092-PROD-DEPLOY.md) | 本番配備手順（明示 OK 待ち） |
| [progress/ROUTE-VS-NOW.md](progress/ROUTE-VS-NOW.md) / [plans/INDEX.md](../plans/INDEX.md) / [README.md](../README.md) | 元ルート対応 / 元設計 / リポジトリ全体案内 |
