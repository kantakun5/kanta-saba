# 環境3層分離とベータ統合パック・本番リリース運用ガイド

- **更新**: `2026-12-20`
- **関連**: [AGENTS.md](../../AGENTS.md) / [PARALLEL-SESSIONS.md](PARALLEL-SESSIONS.md) / [LIVE-TEST.md](LIVE-TEST.md) / [B-286](../batches/B-286-BETA-STAGING-26.2.md) / [B-243c-6](../batches/B-243C-6-BETA-UNIFICATION-AND-CLOSEOUT.md) / [B-243d-2](../batches/B-243D-2-VOXY-LOD-AND-BETA-PACK.md) / [B-092](../batches/B-092-PROD-DEPLOY.md) / [INFRASTRUCTURE-MASTER-PLAN.md](INFRASTRUCTURE-MASTER-PLAN.md)

本書は、検証・ベータ・本番の3環境の分離と、すべての変更が必ずたどる4段階リリースフローの運用正本である。全 AI セッションは本書に従い、環境を取り違えたり、段階を省略したり、ベータや本番で直接デバッグしたりしない。

---

## §1. 大原則（結論）

- 環境を **「① 検証（Verify）」「② ベータ（Beta ＆ ベータ統合パック）」「③ 本番（Production）」** の 3 層に明確に分離する。
- すべての変更は必ず以下の **4 段階の一方通行フロー** で進める。段階の飛ばし、逆行（ベータ・本番での直接修正）、並行混入はしない。

### 4段階の一方通行フロー

1. **Stage 1（検証で確認・問題解消）**: まずは検証環境で確認し、バグ・競合・負荷・UI 問題をすべて解消する（ベータや本番で直接デバッグしない）。
2. **Stage 2（ベータに統合するパックを作る）**: 検証合格分をまとめて「ベータ統合パック」（サーバー側ステージング束＋友達向け非本番βクライアント Mod パック）を組み立て、一時コピー先で起動スモークまで通す（**パック作成と実ベータへの反映を分離し、実ベータを勝手に上書きしない**）。
3. **Stage 3（タイミングでパックを反映し、みんなでβテスト）**: ユーザーが指定したタイミングで `C:\Users\12100f\Desktop\26.2 beta` へパックを反映し、友達へβクライアントパックを配布してみんなでβテストを行う（βで見つかった問題も Stage 1 の検証環境へ戻して解消→次期パック化）。
4. **Stage 4（本番は明記するまで待機）**: 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・本番 `pins.json`・本番 Gateway/playit・本番 DB は、**その会話でユーザーが本番反映を明記するまで完全待機（一切未接触）**。過去会話や計画書に書かれた OK は無効であり、βテスト完了も本番 OK の代わりにならない。

---

## §2. 3環境の役割・パス・ポート・データ扱い・変更許可条件

| 環境 | 実体・パス | ポート（Paper / RCON / 補助） | 役割 | データ扱い | 変更許可条件 |
|---|---|---|---|---|---|
| ① 検証（Verify）`slot-2` | `%LOCALAPPDATA%\fugu-verify\slot-2` | `1124` / `25576` / `8265-8267` | AI 第 1 候補の開発・検証環境 | テストデータ操作は自由。終了時は SHA-256 バイト一致復元 | `fugu-coord.ps1` 予約キュー経由で確保したときのみ |
| ① 検証（Verify）`slot-3` | `%LOCALAPPDATA%\fugu-verify\slot-3` | `1125` / `25577` / `8365-8367` | AI 第 2 候補の開発・検証環境 | 同上 | 同上 |
| ① 検証（Verify）`slot-1` | `C:\Users\12100f\Desktop\26.2` | `1123` / `25575` / `8165-8167` | 人間確認用に温存する検証環境 | テストデータ操作は自由。終了時は SHA-256 バイト一致復元 | `priority=9`。人間確認用に温存し、`block -Owner user -Slot slot-1` 対応を尊重する |
| ① 検証（Verify）一時隔離コピー | `%LOCALAPPDATA%\Temp\opencode\...` | 一時コピーごとに調整 | 高リスク検証やベータ統合パックのヘッドレス起動スモーク用 | 終了後破棄する使い捨てコピー | 一時コピーとして作成したときのみ。実環境の代替として恒常利用しない |
| ② ベータ（Beta ＆ ベータ統合パック） | `C:\Users\12100f\Desktop\26.2 beta` | 既定テンプレート `server-port=25565`（起動時調整可） | 友達とみんなで遊ぶβテスト専用環境 | β開始前（ワールド/DB/外部台帳/実秘密 0 件の機械確認時）のみ専用退避付き全体再ステージ可。**β開始後のワールド・DB・外部台帳・設定/秘密は絶対保全対象（フォルダを空にしての再ステージ厳禁・差分反映のみ）** | ユーザー指定のタイミング（合図）でのみパックを反映する。`fugu-coord.ps1` 自動割当キュー対象外 |
| ③ 本番（Production） | `C:\Users\12100f\Desktop\26.2 - コピー` | Paper `25565`（`atoms-buy.tun.ply.gg`） | 正式運用環境 | 本番プレイヤー DB・`playerdata`・`bags.yml` はコピー・上書き・移行しない | その会話でユーザーが「本番へ反映してよい」と明記したときのみ。過去会話や計画書記載の OK は無効 |

#### `Desktop\26.2` 系 3 パスの前方一致取り違え防止

- `C:\Users\12100f\Desktop\26.2`（検証 `slot-1`）、`C:\Users\12100f\Desktop\26.2 beta`（ベータ）、`C:\Users\12100f\Desktop\26.2 - コピー`（本番）は前方一致関係にあるため、PowerShell / CLI 操作では必ず **`-LiteralPath` およびフルパス完全一致** を使用し、前方一致判定やワイルドカード（`Desktop\26.2*` 等）による一括操作・削除・コピーを絶対禁止する。

### ① 検証環境（Verify）の詳細

#### スロットと一時隔離コピー

- `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`、Paper `1124` / RCON `25576` / 補助 `8265-8267`、`priority=1` AI 第 1 候補）
- `slot-3`（`%LOCALAPPDATA%\fugu-verify\slot-3`、Paper `1125` / RCON `25577` / 補助 `8365-8367`、`priority=2` AI 第 2 候補）
- `slot-1`（`C:\Users\12100f\Desktop\26.2`、Paper `1123` / RCON `25575` / 補助 `8165-8167`、`priority=9` 人間確認用に温存・`block -Owner user -Slot slot-1` 対応）
- **一時隔離コピー**（`%LOCALAPPDATA%\Temp\opencode\...`、高リスク検証 `-UseIsolatedCopy` やベータ統合パックのヘッドレス起動スモーク用・終了後破棄）

#### 共有検証ワーカー

- 共有検証ワーカー `127.0.0.1:8798`（`slot-2`/`slot-3` 接続、PENDING 保存のみ）。スロット外に常駐する共有検証用ワーカーであり、排他資源ではない。スロットの代替検証場として使わず、検証スロット側からの接続先として扱う。

#### データ・復元規律

- 検証は `fugu-coord.ps1` 予約キュー経由で確保する。実機検証が見えたら事前に予約し、`user` ブロック中の `slot-1` を避けて `slot-2` / `slot-3` を優先する。
- テスト操作は検証スロット内では自由。ただしボットは `fugubot1`〜`fugubot3` 限定であり、人間 OP 名 5 名をテストに使わない。
- 終了時は必ず設定・プラグイン・`FuguCore` 外部台帳を **SHA-256 バイト一致復元**してリース解放する。復元できていない状態で次の検証や統合に進まない。

### ② ベータ環境（Beta ＆ ベータ統合パック）の詳細

#### サーバー実体

- サーバー実体: `C:\Users\12100f\Desktop\26.2 beta`（`B-286` 基盤、既定テンプレート `server-port=25565` ※同一 PC で本番 `25565` 稼働時はポート競合に注意、claim-proof 外部台帳 `../fugu-core-ledger-beta/restore-ledger.jsonl`）
- 既定テンプレートは stage-prod 既定と同一の `server-port=25565` であるため、同一 PC で本番が `25565` を使用している場合は起動前にポートを調整する。本番とベータを同一ポートで同時に起動しない。

#### クライアント配布物

- クライアント配布物: **非本番β用クライアント Mod パック**。現行 `stage-beta-26.2.ps1`（`B-286` / `B-243c-6` 時点）が既定出力するのは `<BetaTarget>\client-mods\FuguCompanion.jar` であり、追加外部クライアント Mod 群を含む友達配布用バンドル（`<BetaTarget>\client-mods-beta\` 等への出力スクリプト）およびワンクリック導入導線は現在進行中の `B-243d-2`・後続 `B-277` で整備される工程であることを区別する（**本番 `distribution/client-installer/pins.json` とは完全分離**）。
- ベータ用クライアント配布物は非本番β用出力先に隔離し、本番インストーラ正本 `distribution/client-installer/pins.json` へ混ぜない。いずれの段階でも `pins.json` 単体だけでなく **`distribution/client-installer/` ディレクトリ全体へのβ用ファイル配置・変更を禁止** する。本番 `pins.json` の変更は `B-092` の明示 OK 時まで行わない。

#### 役割・変更許可条件

- 役割: **友達とみんなで遊ぶβテスト専用環境**。検証途中の変更を投入する場でも、AI の日常デバッグ場でもない。
- `fugu-coord.ps1` 自動割当キュー対象外。検証予約キューでベータを確保して日常検証に使うことはしない。
- AI セッションによる日常デバッグ・未検証変更の直接投入・合図なしの無断再ステージ／停止／初期化を禁止する。
- ベータ統合パックの作成（Stage 2）と実ベータへの反映（Stage 3）は分離し、パックを作成しただけでは実 `Desktop\26.2 beta` を書き換えない。

### ③ 本番環境（Production）の詳細

#### サーバー実体と連動保護資産

- サーバー実体: `C:\Users\12100f\Desktop\26.2 - コピー`（Paper `25565` / playit `atoms-buy.tun.ply.gg`）
- 連動保護資産: `distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`（本番ロック）、`distribution/scripts/stage-prod-26.2.ps1` 本番 Target、本番 MediaGateway（`practically-terrier.tun.ply.gg:58136` / `127.0.0.1:8787`）・MapGateway・playit 設定、本番プレイヤー DB・`playerdata`・`bags.yml`

#### 役割・変更許可条件

- 役割: 正式運用環境。
- **その会話でユーザーが「本番へ反映してよい」と明記するまで完全待機**（過去会話や計画書記載の OK は無効）。βテスト完了・ベータ統合パック完成・検証合格はいずれも本番明記の代わりにならない。
- 昇格時は `B-092` ゲート厳守。その要点は次のとおりであり、`AGENTS.md` 技術的運用制約 3 の `rollback-26.2.ps1` 事前確認と併せ、最終的な手順の正本は [B-092](../batches/B-092-PROD-DEPLOY.md) 全手順とする。
  1. その会話での明示 OK を確認する（無いときは止める）。
  2. `companion-required: true` 切替＆最新 `FuguCompanion` 配布（`pins.json` / packwiz 更新）を同日行い、併せて `link-required: true` 同日切替・本番秘密/MediaGateway playit 公開設定の反映・`security-smoke.ps1` 確認を行う。
  3. 本番 `config.yml` 手動差分反映を行う。
  4. `rollback-26.2.ps1` 確認を行う（`AGENTS.md` 技術的運用制約 3 の事前確認を併せて実施する）。
  5. 起動後 `/difficulty status` → `/difficulty setday`（ユーザーが決めた日数）→ `-ApplyLevelledMobsRules` の順を守る。

---

## §3. 4段階リリースフロー詳細

```mermaid
flowchart LR
    S1["Stage 1: 検証環境で確認・問題解消"]
    S2["Stage 2: ベータ統合パック作成と一時コピー検証"]
    S3["Stage 3: タイミングでパックを反映し、みんなでβテスト"]
    S4["Stage 4: 本番は明記するまで待機"]
    S1 --> S2
    S2 --> S3
    S3 --> S4
    S3 -->|"βテストで見つかった問題や数値調整"| S1
```

### Stage 1（検証で確認・問題解消）

- 対象モジュールの単体テストを全実行する。完了基準は既知環境依存 2 件（`PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`、`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`）を除く失敗 0 件である。
- `distribution\scripts\live-test.ps1` / `distribution\scripts\real-client-test.ps1` を **2 回連続 PASS** させる。ゲーム内検証はスクリーンショット・実測ログ等の証跡付きのみ「検証済み」とし、必要に応じて Visual QA で目視証跡を確認する。推測を完了扱いにしない。
- 不具合・競合・負荷・UI 問題が見つかれば、検証環境内で解消して再検証する。ベータや本番で直接デバッグしない。
- 数値・仕様が絡む場合は Stage 1 の検証環境へ戻した時点で「いまの値 / 案 / 理由」を並べてユーザー確認する。
- 検証終了時は検証スロットを SHA-256 完全復元し、リースを解放する。
- 独立パトロール 4 体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1、Ember×3＋SubQ Savant×1）の `P0=0 / P1=0` 合格後に `main` 統合する。

#### Stage 1 の完了基準

- [ ] 単体テスト全実行で既知環境依存 2 件を除く失敗 0 件
- [ ] ライブテスト・実クライアント検証 2 回連続 PASS と証跡（スクリーンショット・実測ログ・Visual QA）
- [ ] 不具合があれば検証環境内で解消後の再検証 PASS
- [ ] SHA-256 完全復元とリース解放
- [ ] 独立パトロール 4 体 `P0=0 / P1=0`
- [ ] `main` 統合

### Stage 2（ベータに統合するパックを作る）

- サーバー側ベータ統合束（`distribution/scripts/stage-beta-26.2.ps1`、Fugu プラグイン群〔`FuguBlocks` 除外確定済み〕＋合格外部プラグイン群＋リソースパック 5 種/`FuguUnifiedPack.zip`＋LuckPerms 権限シード `default-group-seed.commands`＋ゲートウェイ 3 種雛形 `.example`＋`controller/desired-state.json` ACTIVE シード＋`fugu-beta-stage.json` マニフェスト自身を除く全同梱ファイルの SHA-256・サイズ・省略事項台帳、実秘密混入ゼロ）と、友達配布用の非本番βクライアント Mod パックを組み立てる。現行 `stage-beta-26.2.ps1`（`B-286` / `B-243c-6` 時点）が既定出力するのは `<BetaTarget>\client-mods\FuguCompanion.jar` であり、追加外部クライアント Mod 群を含む友達配布用バンドル（`<BetaTarget>\client-mods-beta\` 等への出力スクリプト）およびワンクリック導入導線は現在進行中の `B-243d-2`・後続 `B-277` で整備される工程である（本番 `pins.json` 不変更）。いずれの段階でも `pins.json` 単体だけでなく **`distribution/client-installer/` ディレクトリ全体へのβ用ファイル配置・変更を禁止** する。
- ベータ統合束の構成要素は次のとおりである。
  - `distribution/scripts/stage-beta-26.2.ps1` によるサーバー側ステージング束（Fugu プラグイン群〔`FuguBlocks` 除外確定済み〕＋合格外部プラグイン群）
  - リソースパック 5 種／`FuguUnifiedPack.zip`
  - LuckPerms 権限シード `distribution/configs/luckperms/default-group-seed.commands`（`default-group-seed.commands`）
  - ゲートウェイ 3 種雛形 `.example`（MediaGateway / MapGateway / EconomyProposalWorker。実秘密は同梱しない）
  - `controller/desired-state.json` の ACTIVE シード（`desiredState` が `ACTIVE` の独立起動シード）
  - `fugu-beta-stage.json` マニフェスト自身を除く全同梱ファイルの SHA-256・サイズ・省略事項台帳（実秘密混入ゼロを確認する）
  - 友達配布用の非本番βクライアント Mod パック（現行スクリプト既定出力は `<BetaTarget>\client-mods\FuguCompanion.jar`。追加外部クライアント Mod 群を含むバンドルおよびワンクリック導入導線は `B-243d-2`・後続 `B-277` で整備。本番 `pins.json` は不変更で、`distribution/client-installer/` ディレクトリ全体へのβ用配置・変更は禁止）
- `stage-beta-26.2.ps1 -Target` の指定先が `%LOCALAPPDATA%\Temp\opencode\` 配下の新規一時パスであり、実 `C:\Users\12100f\Desktop\26.2 beta` でないことを実行前に明示検証する（空の実ベータへの誤出力も禁止）。
- `%LOCALAPPDATA%\Temp\opencode\` 配下の一時ディレクトリへ出力・一時コピーを作成し、**2 回連続ヘッドレス起動スモーク PASS**（`FuguCore state=ACTIVE`・有効化エラー 0・権限シード永続確認・禁止秘密 0 件）を通す。**この時点では実 `Desktop\26.2 beta` には触れない**。
- ヘッドレス起動スモークでは一時コピー側で起動確認し、実ベータにはワールド・DB・ログを生成させない。パック作成と実ベータ反映を分離することで、合図なしの無断反映を構造的に防ぐ。

#### Stage 2 の完了基準

- [ ] サーバー側ベータ統合束と非本番βクライアント Mod パックを組み立て済み（現行出力 `<BetaTarget>\client-mods\FuguCompanion.jar` と `B-243d-2`・後続 `B-277` 整備工程を区別済み）
- [ ] 本番 `pins.json` 不変更、`distribution/client-installer/` ディレクトリ全体へのβ用配置・変更なし、実秘密混入ゼロ、`FuguBlocks` 除外確定済み
- [ ] `stage-beta-26.2.ps1 -Target` が `%LOCALAPPDATA%\Temp\opencode\` 配下の新規一時パスであり実 `C:\Users\12100f\Desktop\26.2 beta` でないことを実行前に明示検証した（空の実ベータへの誤出力なし）
- [ ] `%LOCALAPPDATA%\Temp\opencode\` 配下の一時コピーで 2 回連続ヘッドレス起動スモーク PASS
- [ ] `FuguCore state=ACTIVE`・有効化エラー 0・権限シード永続確認・禁止秘密 0 件
- [ ] 実 `Desktop\26.2 beta` 未接触

### Stage 3（タイミングでパックを反映し、みんなでβテスト）

- ユーザーのタイミング指示（合図）を受けて初めて実 `Desktop\26.2 beta` へ反映する。合図が無い限り、Stage 2 でパックが完成していても実ベータへ反映しない。
- ベータは `fugu-coord.ps1` 自動キュー対象外であるため、Stage 3 は **ユーザー合図を受けた単一の指揮官セッションのみ** が実行し（複数セッション並列での Stage 3 実行禁止）、実行前に手動で `fugu-coord.ps1 status` およびプロセス確認（他プロセスの `stage-beta-26.2.ps1` およびベータ `paper.jar` が稼働していないこと）を行う。
- **機械的クリーン判定ゲート（Fail-Closed）**: 実 `C:\Users\12100f\Desktop\26.2 beta` 配下にワールドフォルダ（`world/`・`world_nether/`・`world_the_end/`・`fugu_hub/` 等）、永続 DB（`*.db`・`*.sqlite*`・`*.mv.db`）、`logs/`、`session.lock`、`.example` 以外の実秘密ファイル（`*.secret`・`*key*.txt` 等）、または兄弟の外部台帳 `..\fugu-core-ledger-beta\restore-ledger.jsonl` が **1 件でも存在する場合は「起動済み／βテスト開始後」と機械判定し、手順 A（フォルダを空にしての全体再ステージ）を Fail-Closed で禁止して必ず手順 B（データ保全差分反映）へ強制切替** する（ユーザーの「パック反映OK」合図を「ワールド初期化OK」と解釈してはならない）。

#### A. βテスト開始前（未起動クリーン段階）の初期配備・全体再ステージ

- 手順 A は上記の機械的クリーン判定ゲートで全件 0 件（未起動クリーン状態）のときのみ実施する。1 件でも存在すれば手順 A を実施せず、手順 B へ強制切替する。
- 単一指揮官セッションが上記の `fugu-coord.ps1 status` およびプロセス確認を行い、他プロセスの `stage-beta-26.2.ps1` およびベータ `paper.jar` が稼働していないことを確認する。
- 既存ファイル一式を一時検証掃除に巻き込まれない専用退避ディレクトリ `%LOCALAPPDATA%\fugu-beta-backups\prestage-<timestamp>\` へ完全コピー＆SHA-256 台帳作成・照合完了後にのみ、元フォルダを空にして `stage-beta-26.2.ps1` を実行する（同スクリプトは事故防止のため非空フォルダへの上書きを `REFUSAL` 拒否する仕様）。
- `fugu-beta-stage.json` SHA-256 照合を行う。
- 万一 `stage-beta-26.2.ps1` やマニフェスト照合が失敗した場合は、直ちに専用退避ディレクトリから原状復元し SHA-256 一致を確認する。
- 実フォルダでは仮起動せず未起動クリーン状態を保つ。ヘッドレス起動スモークは Stage 2 の一時コピーで実施済みとして扱い、実フォルダにワールド・DB・ログを生成させない。

#### B. みんなでβテスト開始後（実プレイのワールド・DB・秘密設定がある段階）のパック反映

- **フォルダを空にして再ステージすることは厳禁（友達のプレイデータ保護）**。βテスト開始後に実プレイのワールド・DB・秘密設定が存在する段階では、初期配備の手順 A を使わない。上記機械的クリーン判定ゲートで 1 件でも存在すると判定された場合も、必ず本手順 B（データ保全差分反映）へ強制切替する。
- 手順は次のとおりである。
  1. βサーバー・ゲートウェイ完全停止確認（`session.lock`・ポート非待受）
  2. 既存ワールド・SQLite/H2 DB・外部台帳 `..\fugu-core-ledger-beta\restore-ledger.jsonl`・設定/秘密を、使い捨て `%LOCALAPPDATA%\Temp\opencode\` とは分離した専用退避領域 `%LOCALAPPDATA%\fugu-beta-backups\cold-<timestamp>\` へ事前コールド退避する（秘密の値は出力しない）
  3. 現行 `stage-beta-26.2.ps1` は非空フォルダを `REFUSAL` 拒否するため、Stage 2 で一時出力・検証済みのパックから更新対象 JAR・`resourcepacks/`・`media-gateway/packs/`・合意済み設定差分のみを対象限定コピーして反映しマニフェストを更新する（将来専用差分更新スクリプトを整備する場合も同一の停止・退避・データ非削除ガードを強制する）
  4. 対応するβクライアントパックを友達へ案内してβテスト再開

#### C. βテスト中の問題解消ループ

- βプレイで見つかった不具合や数値調整は、実 `26.2 beta` 上で直接手直しせず **Stage 1（検証環境で再現・問題解消・ユーザー数値確認）→ Stage 2（次期ベータ統合パック作成）→ Stage 3（次のタイミングで反映）** に戻す。
- βテスト中に見つかった問題を実ベータで直接修正した場合、その修正は検証合格分ではないため、次期パックや本番へそのまま持ち込まない。必ず検証環境で再現・解消・再検証してから次期パック化する。

#### Stage 3 の完了基準

- [ ] ユーザーのタイミング指示（合図）を受け、単一の指揮官セッションのみが実行した（複数セッション並列実行なし）
- [ ] 実行前に `fugu-coord.ps1 status` およびプロセス確認（他プロセスの `stage-beta-26.2.ps1`・ベータ `paper.jar` 非稼働）を行った
- [ ] 機械的クリーン判定ゲート（Fail-Closed）を実施し、ワールド/DB/`logs/`/`session.lock`/`.example` 以外の実秘密/外部台帳 `..\fugu-core-ledger-beta\restore-ledger.jsonl` が全件 0 件のときのみ手順 A を実施し、1 件でも存在した場合は手順 B へ強制切替した
- [ ] βテスト開始前（手順 A）は `%LOCALAPPDATA%\fugu-beta-backups\prestage-<timestamp>\` への完全コピー・SHA-256 台帳照合完了後にのみ元フォルダを空にしたこと、空フォルダ配備・`fugu-beta-stage.json` SHA-256 照合・未起動クリーン維持、失敗時は直ちに原状復元して SHA-256 一致確認したことを確認した
- [ ] βテスト開始後（手順 B）は完全停止確認・`%LOCALAPPDATA%\fugu-beta-backups\cold-<timestamp>\` への事前コールド退避・Stage 2 検証済みパックからの更新対象 JAR・`resourcepacks/`・`media-gateway/packs/`・合意済み設定差分のみの対象限定コピー・マニフェスト更新を確認した（フォルダを空にしていない）
- [ ] 対応するβクライアントパックを友達へ案内した
- [ ] βで見つかった問題は Stage 1 へ戻す運用とした

### Stage 4（本番は明記するまで待機）

- βテスト完了後も自動では本番へ進まない。その会話でユーザーの明示 OK が出るまで本番一式は完全待機とし、明示 OK 時のみ [B-092-PROD-DEPLOY.md](../batches/B-092-PROD-DEPLOY.md) の全手順を実行する。
- 本番明記があるまでは、本番サーバー・本番 `pins.json`・本番 Gateway/playit・本番 DB へ一切触れない。ベータ統合パックの完成や βテスト完了をもって本番着手とみなさない。

---

## §4. 環境間で絶対に混ぜない境界・禁止事項チェックリスト

- [ ] 検証データ・`companion-required: false` 一時退避・ボット権限のベータ/本番持ち込み禁止（2-Bot ライブ検証用の一時退避状態や検証用データ・権限をベータや本番の設定として持ち込まない。終了時は SHA-256 バイト一致復元する）
- [ ] β試験用プラグイン/βクライアント Mod パックの本番 `pins.json` / `stage-prod-26.2.ps1` 混入禁止（ベータ用外部プラグイン群・非本番βクライアント Mod パックは本番配布物と分離し、本番 `distribution/artifacts.lock.json`・本番 Target へ混ぜない。いずれの段階でも `pins.json` 単体だけでなく `distribution/client-installer/` ディレクトリ全体へのβ用ファイル配置・変更を禁止する）
- [ ] 本番 DB/`playerdata`/`bags.yml`/実秘密の検証・ベータコピー禁止（本番プレイヤーデータと実秘密を検証スロットやベータへコピー・上書き・移行しない）
- [ ] ボット `fugubot1`〜`fugubot3` 限定＆人間 OP 5 名テスト使用禁止（人間 OP 名は `kanntakun05` / `poterian0818` / `kantatest` / `sato` / `ttmhs417`。`offline-mode` は `127.0.0.1` 限定）
- [ ] 秘密の秘匿を守る（`secrets/`、`*.secret`、API キー、webhook URL、`ai-worker/` の実秘密を画面・ログ出力せず、git コミットしない。ベータ統合束は `.example` 雛形までとし実秘密混入ゼロとする）
- [ ] `Desktop\26.2` 系 3 パスの前方一致取り違えをしない（`C:\Users\12100f\Desktop\26.2`＝検証 `slot-1`、`C:\Users\12100f\Desktop\26.2 beta`＝ベータ、`C:\Users\12100f\Desktop\26.2 - コピー`＝本番は前方一致関係にあるため、PowerShell / CLI 操作では必ず `-LiteralPath` およびフルパス完全一致を使用し、前方一致判定やワイルドカード（`Desktop\26.2*` 等）による一括操作・削除・コピーを絶対禁止する）
- [ ] 実ベータ `C:\Users\12100f\Desktop\26.2 beta` の無断再ステージ／停止／初期化をしない（`fugu-coord.ps1` 自動割当キュー対象外。日常デバッグ・未検証変更の直接投入をしない）
- [ ] 本番一式の無断接触をしない（その会話でユーザーが本番反映を明記するまで、`C:\Users\12100f\Desktop\26.2 - コピー`・本番 `pins.json`・本番 Gateway/playit・本番 DB は完全待機）

---

## §5. みんなでβテストに向けた統合パック完成ロードマップ（2026-12-20 合意）

- 現在並列検証中の `B-243c-e1`〜`e4`・`B-243d-1`〜`2` および `B-304`〜`B-306` の完了後、以下の優先順で Stage 1 → Stage 2 を進めてベータ統合パックを仕上げる。

1. **残 P0 原本保全（`LP10`）＆ 村人ショップ購入再開**（`B-271` で安全停止した `PURCHASES_DISABLED` の保留注文照合・新規見積/購入再開）
2. **UI 被り改修 Wave 2（`B-297` HUD 自動回避）＆ 導線再編 Wave A/B（`B-236` `/menu` 9タブ・キー整理 / `B-237` 全 Companion UI `← メニュー` 標準化・金床/醸造台/かまど横チップ）**
3. **友達向けクライアント配布・βパック導入導線仕上げ（`B-277` 等 — 本番 `pins.json` 非接触のまま、友達が迷わず Companion＋β用 Mod 一式を導入できるパッケージ化）**

- 上記パックを**ユーザー指定のタイミングで** `Desktop\26.2 beta` へ反映してみんなでβテストを実施し、大型拡張 Wave（`B-257`/`B-258`、`B-233b`〜`d`、`B-234d`、`B-221` 実装波、`B-137`）は段階的に検証・パック化する。本番（`B-092`）は明記があるまで待機。
- ロードマップ上の各項目も §1 の4段階フローを省略しない。優先順位はパック完成までの着手順であり、Stage 1 の検証合格・Stage 2 の一時コピー起動スモーク・ユーザー数値確認を飛ばして実ベータや本番へ反映する理由にはならない。
