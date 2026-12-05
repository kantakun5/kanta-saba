# AGENTS.md

opencode などのエージェントが最初に読むファイル。

0. まず `docs/NEXT-CONTEXT.md` を読む。いまの状態、もうやらなくていいこと、今すぐやらないこと、外部プレイヤーの速度の注意が書いてある
1. 次に `docs/OPENCODE-HANDOFF.md` を全部読む。分担、決まり、目標、順番が書いてある
2. 最後に `docs/STATUS.md` の「いまここ」を読む

ユーザーへの返事、質問、報告、計画書は日本語で書く。ユーザーは英語を読まない。

## 特に守ること

- デザイン（見た目、`docs/design/` の文言表、サイト、素材）はやらない
- 計画書（`docs/batches/`）を書いてから実装する
- 秘密（キー、webhook URL、`*.secret`、`secrets/`、`ai-worker/`）の中身を読まない・出さない・コミットしない
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー` は、その会話でユーザーが OK を出したときだけ触る
- プレイヤー DB、`playerdata`、`bags.yml` をコピー・上書きしない
- ボットは `fugubot1`〜`fugubot3` だけ
- コミットでは `distribution/resourcepack/FuguGachaTickets.zip` を毎回外す

## 複数セッション並列ルール（自動実行・必読）

詳細手順とトラブル復旧は [docs/ops/PARALLEL-SESSIONS.md](docs/ops/PARALLEL-SESSIONS.md) を参照。

1. **起動直後の状態確認**: 作業開始直後に以下を実行し、他セッションの稼働状況・担当モジュール・`main` のクリーン状態を確認する。
   - `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 status`
   - `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 check-main-clean`（専用 worktree 内から実行しても `main` 側を自動検査する）
2. **自動 worktree 隔離とレーン登録**: 他セッションが稼働中、または `main` に未コミット差分がある場合は、ユーザーへ確認せず自動で専用 worktree（`opencode.worktree_create` + `opencode.session.move`）および専用ブランチへ隔離し、`fugu-coord.ps1 lane-register -Session <id> -Branch <branch> -Worktree <path> -Modules <csv> -Batch <batch_id>` で担当モジュールを登録する（`lane-register` 実行時に `distribution/artifacts` も自動準備される）。
   - 他セッションと **担当モジュールが重複する場合のみ** 事前にユーザーへ確認する。
3. **作業ブランチでの記録制限**: 作業ブランチでは `docs/STATUS.md` と `docs/NEXT-CONTEXT.md` を編集しない。専用のバッチ計画書（`docs/batches/<ID>.md`）と監査ログ（`docs/audits/...`）のみを更新する。
4. **事前予約と予約キュー経由の検証実行**: 実機検証（2-Bot / 実クライアント）が見えてきた段階で事前に `fugu-coord.ps1 reserve` で予約を入れ、`live-test.ps1` / `real-client-test.ps1` / `stage-prod-26.2.ps1` は予約キュー経由で実行する（`user` ブロック中の `slot-1` は避け、`slot-2` / `slot-3` を優先利用する）。
5. **`main` への安全な順次マージと片付け**: テストおよび独立パトロール合格後、`fugu-coord.ps1 acquire -Owner <id> -Resources merge -Wait` と `check-main-clean` を通して 1 本ずつ安全に `main` へ統合し、完了後に必ず `fugu-coord.ps1 release -LeaseId <id>` で `merge` リースを解放した上で `fugu-coord.ps1 lane-done -Session <id>` と worktree 片付けを行う。
   - `main` が未コミット変更で汚れている間、またはマージ競合が発生した場合は無理にマージせず、`merge` リースを解放して現状をそのままユーザーへ報告する。
