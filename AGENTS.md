# AGENTS.md

OpenCode で **Fugu Platform**（Minecraft 26.2 Paper＋Fabric Companion 44 モジュール、`settings.gradle.kts`）を開発する全セッションの最優先入口。

## 初回に読む順番（3 本構成）

1. [docs/NEXT-CONTEXT.md](docs/NEXT-CONTEXT.md) — いまの状態・完了済み・保護ルール・次の一手
2. [docs/STATUS.md](docs/STATUS.md) の冒頭「いまここ」 — 実装進捗の正本
3. 着手時は対象バッチ計画書（`docs/batches/`、[docs/batches/README.md](docs/batches/README.md)）

## 基本ルール

- **全領域を OpenCode で開発可**: UI・見た目・HUD・文言・Web サイト・リソースパック・モデル等もすべて自由に実装・改善してよい。**ゲーム内 UI・Companion 画面・チェスト GUI を作るときは必ず [docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md](docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md)（`/menu` 準拠・非ネオン・`McUiPalette`/`McGuiChrome`）に従う**（外部デザイン参考が必要なときは `.cursor/skills/refero-design/` も参照可）。
- **参加は Fugu Companion 必須（2026-12-06 方針確定）**: サーバー参加には **Fugu Companion（Fabric 26.2 Mod）の導入が必須**（バニラ未導入では参加不可）。今後の新機能・UI も Companion 導入前提で設計してよく、非 Mod 向け代替チェスト GUI の新規作成は必須としない（既存互換や 2-Bot 検証導線が必要な場合のみ任意維持）。
- **日本語＆簡潔報告**: 返事・質問・報告・計画書・コミット本文は日本語（コード識別子は英語可）。結論先・短く・選択肢＋おすすめ 1 つ・生ログ非貼付。進捗 Discord 投稿（`progress-report.ps1`）はユーザー指示時のみ。
- **計画書先行（毎回必須）**: 実装・改修前に必ず `docs/batches/` へ計画書を書いてから着手し、完了後 `CLOSED` 化する。
- **数値・仕様は毎回ユーザー確認**: 値段・確率・税率・上限・倍率・時間・新機能優先度・外部サービス追加・友達に見える仕様変更は勝手に決めず、「いまの値 / 案 / 理由」を並べて確認する。
- **品質ゲート＆証拠規律**: 触ったモジュールの単体テスト全実行（既知環境依存 2 件: `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`、`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`）、ライブテスト 2 回連続 PASS、独立パトロール合格を完了基準とする。**ゲーム内検証はスクリーンショットや実測ログ等の証拠付きのみ「検証済み」**とし、推測を完了扱いにしない。実クライアントの手触り・最終目視合格はユーザー担当（[VISUAL-CHECKS.md](docs/ops/VISUAL-CHECKS.md) / [USER-REAL-CLIENT-TEST-CHECKLIST.md](docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md)）。
- **実装係の運用（既定モデル: `opencode-go/muse-ember-1.1#max`）**: 実装作業は指揮官が直接書かず、原則 `opencode-go/muse-ember-1.1#max`（Muse Ember 1.1 / max）をファイル非重複の並列サブエージェントとして委譲する（自己検証禁止・検証は独立パトロール担当）。
- **パトロールの運用（既定モデル: `opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1 ＝ 並列 4 体）**: 独立パトロールは原則 `opencode-go/muse-ember-1.1#max`（Muse Ember 1.1 / max）× 3 体＋`opencode-go/subq-savant-1.4-free#max`（SubQ Savant 1.4 / max）× 1 体の**異種混成・並列 4 体（新規セッション・Read-Only・自己検証禁止）**を観点・対象モジュール／ファイル単位に分割して稼働させる（異種モデルを 1 体混ぜることで見落としの系統誤差を抑える）。1 体のパトロールにリポジトリ全体や複数バッチをまとめて任せず、確認範囲は変更ファイルと関連する設計書の節に限定する（毎回の全走査は禁止）。実機／ブラウザのスクリーンショット目視 Visual QA のみ画像入力対応モデル（例: `harness_bus_call_agy` の `gemini-4-neon`）を併用する。

## 安全・保護ルール（絶対厳守）

- **本番サーバー保護**: `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway・playit 設定は、**その会話でユーザーが本番反映を明記するまで完全待機**し、**その会話でユーザーが明示 OK したときだけ**触る（過去会話・計画書の OK や βテスト完了は本番 OK にならない）。
- **本番プレイヤーデータ保護**: **本番の**プレイヤー DB、`playerdata`、`bags.yml` をコピー・上書き・移行しない（検証スロット内のテストデータ操作は自由）。
- **ベータ環境保護＆4段階リリース規律**: `C:\Users\12100f\Desktop\26.2 beta` は**友達とみんなで遊ぶβテスト専用環境**であり、AI の日常検証・デバッグ場にしない。すべての変更は必ず **① 検証環境（`slot-2`/`slot-3`/`slot-1`/一時隔離コピー）で確認・問題解消 → ② ベータに統合するパックを作成（サーバー側 `stage-beta-26.2.ps1` 束＋非本番βクライアント Mod パックを一時コピー起動スモークで確認、`%LOCALAPPDATA%\Temp\opencode\` 配下の一時出力先のみを指定し、実ベータパスや `distribution/client-installer/`（`pins.json` 含む）には一切触れない） → ③ ユーザー指定のタイミングで `Desktop\26.2 beta` へパックを反映してみんなでβテスト（β開始後はワールド/DB/外部台帳/設定・秘密を保全して更新し、ワールド・DB 等が 1 件でも存在する状態での空フォルダ再ステージ（初期化）は厳禁） → ④ 本番はその会話で明記されるまで完全待機** の順で進める（正本: [ENVIRONMENTS-AND-RELEASE-FLOW.md](docs/ops/ENVIRONMENTS-AND-RELEASE-FLOW.md)）。なお `Desktop\26.2`（`slot-1`）/ `26.2 beta` / `26.2 - コピー` は前方一致するため、ワイルドカード（`26.2*`）や前方一致操作は禁止し `-LiteralPath` 完全一致で扱う。
- **秘密の秘匿**: `secrets/`、`*.secret`、API キー（`typesafe-api-key.txt` / `kimi-api-key.txt` 等）、webhook URL、`ai-worker/` は **画面・ログ出力禁止＆git コミット禁止**（デバッグ等のローカル参照のみ許可）。
- **ボット＆人の OP 名保護**: ボットは `fugubot1`〜`fugubot3` のみ。人の OP 名 5 名（`kanntakun05` / `poterian0818` / `kantatest` / `sato` / `ttmhs417`）をテストに使わない。`offline-mode` は `127.0.0.1` 限定。
- **実機操作・UAC（管理者昇格）方針（2026-12-13 改定）**: **現在はユーザーが実機 PC を直接操作・確認できる状況**（外出・実機非接触時の UAC 絶対禁止ルールは解除済み）。基本はユーザー範囲ツール（`%LOCALAPPDATA%` 等）を優先しつつ、管理者権限（UAC 昇格・Windows サービス・タスクスケジューラ・電源/FW 設定等）が必要な場合は **ユーザーへ事前確認したうえで実行してよい**（無断昇格はしない）。なお、参加プレイヤー（友達）PC 側で動く Companion / 補助ツールは引き続き UAC 不要設計を維持する。
- **技術的運用制約・方針（3 点）**:
  1. **Companion MOD 必須運用（`companion-required: true` が既定・`B-200` で configuration-phase hello 実装＆実機検証済み）**: 未導入・バージョン/契約不一致クライアントはワールド入場前（CONFIGURATION フェーズ）に切断する。非 MOD の Mineflayer 2-Bot 検証（`live-test.ps1`）のみ一時的に `companion-required: false` へ退避し、終了時に SHA-256 バイト一致復元する（本番コードへユーザー名バイパス等は入れない）
  2. 廃止済み `fugu-server-shop` を復活させない（`B-142` で `fugu-villager-bridge` へ完全統合済み）
  3. `B-092` 本番配備時（[B-092-PROD-DEPLOY.md](docs/batches/B-092-PROD-DEPLOY.md)）は (1) その会話の明示 OK、(2) `companion-required: true` 切替＆最新 `FuguCompanion` 配布（`pins.json`/packwiz 更新）、(3) 本番 `config.yml` 手動差分反映、(4) `rollback-26.2.ps1` 確認、(5) 起動後 `/difficulty status` → `/difficulty setday <n>` → `-ApplyLevelledMobsRules` を守る

## 環境とよく使うコマンド

| 環境 | パス | ポート（Paper / RCON / 補助） | 扱い |
|---|---|---|---|
| 検証 `slot-1` | `C:\Users\12100f\Desktop\26.2` | `1123` / `25575` / `8165-8167` | `priority=9`（人間確認用に温存） |
| 検証 `slot-2` | `%LOCALAPPDATA%\fugu-verify\slot-2` | `1124` / `25576` / `8265-8267` | `priority=1`（AI 第 1 候補） |
| 検証 `slot-3` | `%LOCALAPPDATA%\fugu-verify\slot-3` | `1125` / `25577` / `8365-8367` | `priority=2`（AI 第 2 候補） |
| **ベータ** | `C:\Users\12100f\Desktop\26.2 beta` | 既定 `25565`（本番稼働中は重複不可・起動時調整） | **みんなでβテスト用（AI キュー対象外・検証合格分を統合パック化しユーザー指定タイミングでのみ反映）** |
| **本番** | `C:\Users\12100f\Desktop\26.2 - コピー` | `25565`（`atoms-buy.tun.ply.gg`） | **その会話で明記されるまで完全待機（明示 OK 時のみ B-092）** |

Paper `26.2-87` / JDK `C:\fugu-work\tools\jdk-25` / Gradle `C:\gradle-home-fugu` / Gateway `127.0.0.1:8787`（補助ポートは B-219 により `8165/8265/8365` = `FuguCore` 統合リソースパック単一ホスト、`8166/8266/8366` = `FuguRpg`、`8167/8267/8367` = `FuguSoundboard`）。

```powershell
# ビルド（<LOCALAPPDATA>\Temp\fugu-build\<slug>-<hash8> へ自動分離）
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat <タスク> --no-daemon

# ステージ配備・ロールバック（-StageNext 必須、config.yml 保持・バックアップ・旧 Shop JAR 自動削除）
distribution\scripts\stage-prod-26.2.ps1 -Target auto -StageS5 -StageS6F -StageNext -StageS9 -StageS10
distribution\scripts\rollback-26.2.ps1 -Target <パス> [-DryRun]

# ベータ統合パック構築・一時出力検証（実 Desktop\26.2 beta への反映はユーザー指定タイミングのみ）
distribution\scripts\stage-beta-26.2.ps1 -Target <空の一時出力先>

# ライブテスト（2 回連続 PASS）・実クライアント検証・並列調整・報告（指示時のみ）
distribution\scripts\live-test.ps1 -Scenario <名>
distribution\scripts\real-client-test.ps1 -Scenario <名>
distribution\scripts\fugu-coord.ps1 status
distribution\scripts\progress-report.ps1 -Batch B-xxx -Scenario <名>
```

参照: [ENVIRONMENTS-AND-RELEASE-FLOW.md](docs/ops/ENVIRONMENTS-AND-RELEASE-FLOW.md) / [LIVE-TEST.md](docs/ops/LIVE-TEST.md) / [MEDIA-GATEWAY-PLAYIT.md](docs/ops/MEDIA-GATEWAY-PLAYIT.md)

## 複数セッション並列ルール（自動実行・必読）

詳細は [docs/ops/PARALLEL-SESSIONS.md](docs/ops/PARALLEL-SESSIONS.md) を参照。

1. **起動直後の状態確認**: 開始直後に以下で他セッション状況・担当モジュール・`main` 状態を確認する。
   - `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 status`
   - `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 check-main-clean`（worktree 内からも `main` を検査）
2. **自動 worktree 隔離とレーン登録**: 他セッション稼働中または `main` 未コミット時は確認せず専用 worktree（`opencode.worktree_create` + `opencode.session.move`）とブランチへ隔離し、`fugu-coord.ps1 lane-register -Session <id> -Branch <branch> -Worktree <path> -Modules <csv> -Batch <batch_id>` を実行する（`distribution/artifacts` も自動準備）。**担当モジュール重複時のみ**事前確認する。
3. **作業ブランチでの記録制限**: 作業ブランチでは `docs/STATUS.md` と `docs/NEXT-CONTEXT.md` を編集しない（明示指示除く）。バッチ計画書（`docs/batches/<ID>.md`）と監査ログ（`docs/audits/...`）のみ更新する。
4. **事前予約と予約キュー経由の検証実行**: 実機検証が見えたら事前に `fugu-coord.ps1 reserve` で予約し、`live-test.ps1` / `real-client-test.ps1` / `stage-prod-26.2.ps1` を予約キュー経由で実行する（`user` ブロック中の `slot-1` を避け `slot-2` / `slot-3` を優先）。
5. **`main` への安全な順次マージと片付け**: テスト＆独立パトロール合格後、`fugu-coord.ps1 acquire -Owner <id> -Resources merge -Wait` と `check-main-clean` を通し 1 本ずつ `main` へ統合。完了後は `fugu-coord.ps1 release -LeaseId <id>` → `lane-done -Session <id>` と worktree 片付けを行う。`main` 汚れや競合時は無理せず `merge` リースを解放して報告する。
