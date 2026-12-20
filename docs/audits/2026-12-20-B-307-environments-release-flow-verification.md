# B-307 検証・ベータ・本番の3環境分離とベータ統合パック運用フロー 検証・監査記録（2026-12-20）

- **状態**: `CLOSED PASS`（2026-12-20 全パトロール `P0=0 / P1=0` 合格）
- **計画書**: [B-307-ENVIRONMENTS-AND-BETA-RELEASE-FLOW.md](../batches/B-307-ENVIRONMENTS-AND-BETA-RELEASE-FLOW.md)
- **作業ブランチ / worktree**: `feat/b307-env-beta-prod-separation` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\b307-env-beta-prod-separation`
- **レーン登録**: `ses_d92b786a3ffeCPSlwN7ML2eMN5`（`docs` / Batch `B-307`）

---

## 1. 実施内容（ファイル非重複並列委譲）

| ファイル | 区分 | 担当セッション | 内容要約 |
|---|---|---|---|
| `docs/ops/ENVIRONMENTS-AND-RELEASE-FLOW.md` | 新規作成 | `ses_d6d7247fcffe146HPFuyJJ8p3W` / 是正 `ses_d6d6bc9caffenkGlfuJDZKunrW`（`opencode-go/muse-ember-1.1#max`） | ①検証（`slot-2`/`slot-3`/`slot-1`/一時隔離コピー）・②ベータ（`Desktop\26.2 beta`＆ベータ統合パック）・③本番（`Desktop\26.2 - コピー`）の3層分離正本。4段階一方通行フロー（Stage 1 検証で確認・問題解消 → Stage 2 ベータ統合パック作成＆`Temp\opencode` 一時コピー2連続起動スモーク → Stage 3 ユーザー指定タイミングで実ベータ反映＆みんなでβテスト〔機械的クリーン判定ゲート・`%LOCALAPPDATA%\fugu-beta-backups\` 専用退避・β開始後のデータ保全差分反映・Stage 1 フィードバック〕 → Stage 4 本番は明記まで完全待機）、`-LiteralPath` 完全一致ルール、`distribution/client-installer/` 全体保護、合意済みβ完成ロードマップを策定 |
| `AGENTS.md` | 更新 | `ses_d6d7247f9ffeK5CnM6PTlZ1xPc` / 是正 `ses_d6d6bc9c6ffeAir5vBUqgG8LCU`（`opencode-go/muse-ember-1.1#max`） | 全セッション入口の「安全・保護ルール」にベータ環境保護＆4段階リリース規律・`-LiteralPath` 完全一致ルール・`distribution/client-installer/` 保護を追加し、環境一覧テーブルにベータ行（既定 `25565`・本番稼働中重複不可）と本番明記待機原則・`ENVIRONMENTS-AND-RELEASE-FLOW.md` 参照を追加 |
| `docs/ops/PARALLEL-SESSIONS.md` | 更新 | `ses_d6d7247f9ffeK5CnM6PTlZ1xPc`（`opencode-go/muse-ember-1.1#max`） | 本番だけでなくベータ `Desktop\26.2 beta` も `fugu-coord.ps1` AI 検証予約キュー対象外であり、日常検証は `slot-2`/`slot-3`/一時コピーで行い実ベータ反映は統合パック経由でユーザー指定タイミングのみとする旨を明記 |
| `docs/batches/README.md` | 更新 | `ses_d6d7247f9ffeK5CnM6PTlZ1xPc`（`opencode-go/muse-ember-1.1#max`） | 計画書必須セクション `4. 手順 / レーン分割` を4段階フロー（検証 → ベータ統合パック → タイミング反映でβテスト → 本番明記待機）へ更新 |

---

## 2. 独立パトロール結果（異種混成 4 体・新規セッション・Read-Only）

| パトロール | モデル | セッション ID | 監査範囲 | 初回判定 | 是正後最終判定 |
|---|---|---|---|---|---|
| **Patrol A** | `opencode-go/muse-ember-1.1#max` | `ses_d6d704487ffecik0l9a0C69zJF` | 計画書・`ENVIRONMENTS-AND-RELEASE-FLOW.md`（§1, §2, Mermaid, §5 ロードマップ） | **PASS**（`P0=0 / P1=0 / P2=0 / P3=0`） | **PASS**（`P0=0 / P1=0`） |
| **Patrol B / B2** | `opencode-go/muse-ember-1.1#max` | 初回 `ses_d6d704483ffe5xIBPCWhvM0GKK` → 再監査 `ses_d6d6a6568ffeoIr7jFKFqY8Tjb` | `stage-beta-26.2.ps1` 実仕様・`B-286`・`B-243c-6`・`B-243d-2`・`B-092` との技術突合 | **PASS**（`P0=0 / P1=0 / P2=2 / P3=3`） | **PASS**（`P0=0 / P1=0 / P2=0 / P3=2`） |
| **Patrol C** | `opencode-go/muse-ember-1.1#max` | `ses_d6d70447fffedAIpbjM8a2JzpA` | 全変更ファイルの相対リンク実在（33件切れ0）・既存ルール保持・作業ブランチ規約・秘匿遵守 | **PASS**（`P0=0 / P1=0 / P2=0 / P3=1`） | **PASS**（`P0=0 / P1=0`・計画書節番号 P3 も解消） |
| **Patrol D / D2** | `opencode-go/subq-savant-1.4-free#max` | 初回 `ses_d6d70447effeY6unPvIJ2lcUJo` → 再監査 `ses_d6d6a6565ffemtZCE8bv4uK5WP` | 異種モデル敵対的横断監査（実ベータ初期化事故・パス前方一致・本番誤着手・クライアント領域混入防止） | `FAIL`（`P0=0 / P1=1 / P2=5 / P3=3`） | **PASS**（`P0=0 / P1=0 / P2=4 / P3=6`） |

### 2.1 初回パトロールで検出し是正完了した主な事項
1. **Patrol D P1（解消済み）**: Stage 3-A（未起動クリーン全体再ステージ）と Stage 3-B（βテスト開始後のデータ保全差分反映）の境界に **機械的クリーン判定ゲート（Fail-Closed：ワールド/DB/`logs/`/`session.lock`/実秘密/兄弟外部台帳が 1 件でも存在すれば手順 A を禁止し手順 B へ強制切替）** を追加。退避先も使い捨て `Temp\opencode` とは分離した `%LOCALAPPDATA%\fugu-beta-backups\`（`prestage-<timestamp>` / `cold-<timestamp>`）に固定し、失敗時の即時原状復元＋SHA-256 照合を明記。
2. **Patrol B/D P2（解消済み）**: `Desktop\26.2`（`slot-1`）/ `26.2 beta` / `26.2 - コピー` の前方一致取り違えを防ぐ `-LiteralPath` 完全一致＆ワイルドカード禁止ルール、`distribution/client-installer/` ディレクトリ全体の保護（現行 `client-mods/FuguCompanion.jar` と `B-243d-2`/`B-277` 工程の明確な区別）、Stage 2 `-Target` の実行前パス検証、Stage 3 の単一指揮官実行＆事前プロセス確認、`B-092` 要約および `fugu-beta-stage.json` 台帳定義の精密化をすべて反映。

### 2.2 今後のスクリプト拡張時の任意改善メモ（残 P2/P3・非ブロッキング）
- みんなでβテストを開始した後の2回目以降のパック更新（Stage 3-B 差分反映）を将来スクリプト化する際は、(1) 非 DB プラグイン設定/データ（`bags.yml` 等）を含む全対象 SHA-256 台帳付きコールド退避、(2) 反映後のマニフェスト SHA-256 再照合・起動ヘルスチェック、(3) ベータ更新用ファイルロック（`op.lock` 相当）を組み込むとさらに堅牢になる。

---

## 3. 保護境界・非干渉確認

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、実ベータ `C:\Users\12100f\Desktop\26.2 beta`、検証 `slot-1`〜`slot-3`、`distribution/client-installer/`（`pins.json` 含む）、`secrets/`、`ai-worker/` 実体への接触 **0 件**。
- 作業ブランチ上での `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 編集 **0 件**（`merge` リース取得後の `main` 統合時に反映）。
- 他並列稼働レーン（`B-304`〜`B-306`、`B-243c-e1`〜`e4`、`B-243d-1`〜`2`）の編集ファイルとの重複 **0 件**。
