# Batch B-307: 検証・ベータ・本番の3環境分離とベータ統合パック運用フローの明文化

- **状態**: `CLOSED PASS`（2026-12-20 正本ガイド新設・入口3文書更新・独立パトロール4体＋再監査 `P0=0 / P1=0` 合格・監査記録 [2026-12-20-B-307-environments-release-flow-verification.md](../audits/2026-12-20-B-307-environments-release-flow-verification.md)）
- **作成日**: 2026-12-20
- **ユーザー指示（2026-12-20 合意事項）**:
  1. 稼働中の `B-243c-extra/d` および `B-304`〜`B-306` 完了後は、友達と `26.2 beta` で遊べる状態を完成させる路線（① 村人ショップ購入再開＆残 P0 `LP10` → ② UI 被り `B-297` / 導線 `B-236`・`B-237` → ③ クライアント配布・βパック導入導線 `B-277`）で進める。
  2. **検証・ベータ・本番の3環境を文書で明確に分離**し、以下の4段階リリースフローを全セッション共通ルールとして固定する:
     - **Stage 1（検証）**: まずは検証環境（`slot-2` / `slot-3` / `slot-1` / 一時隔離コピー）で動作確認し、問題をすべて解消する。
     - **Stage 2（ベータ統合パック作成）**: 検証合格分をまとめて「ベータに統合するパック」（サーバー側ステージング束＋友達向け非本番βクライアント Mod パック）を作る（この段階では実ベータを勝手に書き換えず、一時コピーで起動スモークまで通す）。
     - **Stage 3（タイミング反映＆みんなでβテスト）**: ユーザー指定のタイミングで `C:\Users\12100f\Desktop\26.2 beta` へパックを反映し、友達とみんなでβテストを行う（βテストで見つかった問題も検証環境へ戻して解消→次期パック化）。
     - **Stage 4（本番待機）**: 本番（`C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway・playit）はユーザーがその会話で明記するまで完全待機。
- **作業ブランチ / worktree**: `feat/b307-env-beta-prod-separation` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\b307-env-beta-prod-separation`
- **担当モジュール**: `docs`（新規 `docs/ops/ENVIRONMENTS-AND-RELEASE-FLOW.md`、`AGENTS.md`、`docs/ops/PARALLEL-SESSIONS.md`、`docs/batches/README.md`、本計画書、監査記録。他稼働レーン編集ファイルとの重複 0 件を確認済み）
- **保護対象**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、実ベータ `C:\Users\12100f\Desktop\26.2 beta`、検証 3 スロット実体、`distribution/client-installer/pins.json`、既存スクリプト・コード、`secrets/`、`ai-worker/` には一切触れない。作業ブランチ上では `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない（`merge` リース取得後の `main` 統合時に更新）。

---

## 1. ゴール / 非ゴール

### ゴール
1. 3環境（**① 検証 Verify / ② ベータ Beta＆ベータ統合パック / ③ 本番 Production**）の役割・物理パス・ポート・データ保全規則・触ってよい条件と、**4段階リリースフロー（検証で問題解消 → ベータ統合パック作成 → タイミング反映＆みんなでβテスト → 本番は明記まで待機）**を定めた単一正本ガイド `docs/ops/ENVIRONMENTS-AND-RELEASE-FLOW.md` を新設する。
2. 全 AI セッションの最優先入口である `AGENTS.md`（安全・保護ルールおよび環境一覧・コマンド節）に **ベータ環境（`Desktop\26.2 beta`）の位置付け・無断上書き禁止・4段階リリースフロー** を追加し、新設ガイドへリンクする。
3. `docs/ops/PARALLEL-SESSIONS.md` および `docs/batches/README.md` の環境・手順記述を3環境フロー（検証 → ベータ統合パック → タイミング反映でβテスト → 本番は明記まで待機）へ整合させる。
4. 合意済みの「みんなでβテストに向けた優先実装順（稼働中バッチ完了後のロードマップ）」を `docs/ops/ENVIRONMENTS-AND-RELEASE-FLOW.md` に明記し、`main` 統合時に `docs/NEXT-CONTEXT.md` / `docs/STATUS.md` へも反映する。
5. 独立パトロール 4 体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）で `P0=0 / P1=0` 合格を確認し、監査記録作成・本計画 `CLOSED` 化・`main` 統合・worktree 片付けまで完了する。

### 非ゴール
- PowerShell スクリプトや Java / Kotlin ソースコードの変更（本バッチは運用規範・正本文書の整備のみ）。
- 実ベータ `C:\Users\12100f\Desktop\26.2 beta`・検証スロット・本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json` へのファイル操作。
- 他稼働レーン（`B-304`〜`B-306`、`B-243c-e1`〜`e4`、`B-243d-1`〜`2`）が編集中のファイルへの接触。

---

## 2. ロックした判断

| 項目 | 決定 | 理由 |
|---|---|---|
| 3環境の厳格区分 | **① 検証（`slot-2`/`slot-3`/`slot-1`/一時隔離コピー）** ＝ 日常の開発テスト・不具合再現・問題解消の場（終了時 SHA-256 完全復元）<br>**② ベータ（`Desktop\26.2 beta` ＋ ベータ統合パック）** ＝ 検証合格分をパック化してタイミングで反映し、友達とみんなでβテストする場（AI の直接デバッグ・無断上書き禁止）<br>**③ 本番（`Desktop\26.2 - コピー` / `pins.json` / 本番 Gateway・playit）** ＝ その会話でユーザーが明記するまで完全待機（`B-092` ゲート） | 検証途中の変更がベータのマルチテスト環境を壊す事故や、ベータ反映と本番配備が混同される事故を構造的に防ぐため |
| 「パック作成」と「ベータ反映」の分離 | 各開発バッチや統合準備では **「ベータ統合パック（サーバー側 `stage-beta-26.2.ps1` 構成＋`fugu-beta-stage.json` ＋ 非本番βクライアント Mod パック）を作り、一時コピー先で起動スモークを通す」** ところまでを基本とし、実 `Desktop\26.2 beta` への反映は **ユーザーのタイミング指示（合図）** があるときだけ実行する | 友達とのβテスト中や待機中の `Desktop\26.2 beta` を AI セッションが勝手に再ステージ・停止・初期化するのを防止するため |
| βテスト開始後のデータ保全 | 未起動クリーン段階の再配備は SHA-256 台帳付き退避のうえ実施し、**みんなでβテスト開始後（ワールド・DB・外部台帳生成後）のパック反映**ではサーバー停止確認＋既存ワールド/DB/外部台帳（`../fugu-core-ledger-beta/restore-ledger.jsonl`）/設定の事前退避を必須とし、無断でワールド・DB を消去しない | βテスト中の友達のプレイ進行・検証データを守るため |
| クライアント配布領域の完全分離 | ベータ用のクライアント配布物（現行 `client-mods/FuguCompanion.jar` および `B-243d-2`・`B-277` で整備するβクライアント Mod パック）は非本番β用出力先に隔離し、本番インストーラ領域 `distribution/client-installer/` 全体（`pins.json` 含む）は本番明記 OK（`B-092`）まで一切変更・配置しない | 本番ランチャー／インストーラ利用者へβ試験構成が混入するのを防ぐため |
| 他稼働レーンとの非干渉 | 現在稼働中の 9 レーンすべての `git status` / `diff` を事前確認済み。いずれのレーンも `AGENTS.md`・`docs/ops/ENVIRONMENTS-AND-RELEASE-FLOW.md`・`docs/ops/PARALLEL-SESSIONS.md`・`docs/batches/README.md` を編集していないことを確認したうえで外科的に更新する | 並列マージ時の競合ゼロを保証するため |

---

## 3. 手順 / レーン分割（ファイル非重複）

### 実装委譲（`opencode-go/muse-ember-1.1#max` 並列 2 レーン・ファイル非重複）
- **Lane 1（新規正本ガイド作成）**:
  - `docs/ops/ENVIRONMENTS-AND-RELEASE-FLOW.md`（新規作成）
    - §1 大原則（結論：3層分離と4段階一方通行フロー）
    - §2 3環境（検証 / ベータ / 本番）の役割・パス・ポート・データ扱い・変更許可条件の一覧表（`-LiteralPath` 完全一致ルール含む）
    - §3 4段階リリースフロー詳細（Mermaid フロー図、Stage 1 検証で確認・問題解消 → Stage 2 ベータ統合パック作成＆一時コピー検証 → Stage 3 タイミングで実ベータへ反映＆みんなでβテスト〔機械的クリーン判定ゲート・専用退避先・β開始後の差分反映・フィードバック手順〕 → Stage 4 本番は明記まで待機）
    - §4 環境間で絶対に混ぜない境界・禁止事項チェックリスト
    - §5 みんなでβテストに向けた統合パック完成ロードマップ（稼働中 `B-243c-extra/d`・`B-304`〜`B-306` 完了後：① 村人ショップ購入再開＆残 P0 `LP10` → ② UI 被り `B-297`＆導線 `B-236`/`B-237` → ③ クライアント配布・βパック導入導線 `B-277`）
- **Lane 2（既存入口・並列運用・計画書テンプレートへの反映）**:
  - `AGENTS.md`（「安全・保護ルール」にベータ環境保護＆3環境パイプライン原則を追記、「環境とよく使うコマンド」の表に **ベータ `C:\Users\12100f\Desktop\26.2 beta`** 行と4段階フロー要点・`docs/ops/ENVIRONMENTS-AND-RELEASE-FLOW.md` 参照リンクを追加）
  - `docs/ops/PARALLEL-SESSIONS.md`（§2 の注意書きで、本番 `26.2 - コピー` だけでなくベータ `Desktop\26.2 beta` も AI 検証予約キュー対象外であり、日常検証は `slot-2`/`slot-3`/一時コピーで行い実ベータ反映はユーザー指定タイミングのみとする旨＋`ENVIRONMENTS-AND-RELEASE-FLOW.md` 参照を追加）
  - `docs/batches/README.md`（必須セクション `4. 手順 / レーン分割` の記述を `検証 → ベータ統合パック作成 →（タイミング反映でβテスト）→ 本番（明記まで待機）` に更新し `ENVIRONMENTS-AND-RELEASE-FLOW.md` へのリンクを追加）

### 検証・独立パトロール（並列 4 体・Read-Only）
- 指揮官によるリンク実在確認・既存ルール（`B-286` / `B-243c-6` / `B-243d-2` / `B-092` / `B-221`）との矛盾ゼロ確認・`git diff` 検査。
- 独立パトロール 4 体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）:
  - Patrol A（Ember）: ユーザー指示4要件（検証で確認・問題解消／ベータ統合パック作成／タイミング反映でみんなでβテスト／本番は明記まで待機）と合意ロードマップの網羅性・明確性
  - Patrol B（Ember）: 既存スクリプト・バッチ仕様（`stage-beta-26.2.ps1` 非空拒否仕様、`live-test.ps1` / `real-client-test.ps1`、`fugu-coord.ps1`、`pins.json` 分離、`B-092`）との技術的整合性
  - Patrol C（Ember）: `AGENTS.md` / `PARALLEL-SESSIONS.md` / `batches/README.md` / 新設ガイド間の相対リンク実在・表記統一・秘密/禁止事項遵守・作業ブランチ規約遵守
  - Patrol D（SubQ Savant）: 横断的な運用抜け穴・環境混同リスク（βテスト開始後のワールド/DB保護、パック作成と実反映の境界、本番誤着手防止）の独立監査

### 記録・`main` 統合
- 監査記録 `docs/audits/2026-12-20-B-307-environments-release-flow-verification.md` 作成、本計画書を `CLOSED` 化・コミット。
- `fugu-coord.ps1 acquire -Resources merge -Wait` ＋ `check-main-clean` を通し `main` へマージ後、`merge` リース保持中に `docs/NEXT-CONTEXT.md` および `docs/STATUS.md` へ3環境運用フロー＆合意ロードマップを反映コミット → リース解放 → `lane-done` → worktree 片付け。

---

## 4. 完了条件

- [x] `docs/ops/ENVIRONMENTS-AND-RELEASE-FLOW.md` が作成され、検証・ベータ（統合パック作成とタイミング反映の分離）・本番（明記まで待機）およびβ準備ロードマップが明文化されている
- [x] `AGENTS.md`・`docs/ops/PARALLEL-SESSIONS.md`・`docs/batches/README.md` に3環境区分と参照リンクが反映され、相対リンク切れが 0 件である
- [x] 作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` や他稼働レーンのファイルを編集していない
- [x] 独立パトロール 4 体（Ember×3＋SubQ Savant×1）＋再監査がすべて `P0=0 / P1=0` で合格している
- [x] 監査記録 `docs/audits/2026-12-20-B-307-environments-release-flow-verification.md` 作成、本計画書 `CLOSED` 化、`main` 統合＋`STATUS.md`/`NEXT-CONTEXT.md` 反映、リース解放・レーン完了・worktree 片付けまで完了している
