# docs/ — 実装・進捗・運用ドキュメント

設計（何を作るか）は `plans/`。  
ここ `docs/` は **実装の進捗・引き継ぎ・計画書・運用・監査** を置く。

## 読む順番

1. **[AGENTS.md](../AGENTS.md)** — 絶対禁止事項・言語・複数セッション並列ルール（最優先）
2. **[NEXT-CONTEXT.md](NEXT-CONTEXT.md)** — いまの状態・最新完了ライン・やらないこと・次にやること
3. **[STATUS.md](STATUS.md)** — 実装進捗の正本・現行 40 モジュール表・現役残件・ランタイム＆ピン
4. **[OPENCODE-HANDOFF.md](OPENCODE-HANDOFF.md)** — 不変の分担・決まり・環境・Companion 開発鉄則・凍結プロトコル
5. **[batches/](batches/README.md)** — 実装チャットへ渡す計画書（着手前に 1 ファイル書く）

並列セッション・検証 3 スロット運用の詳細は **[ops/PARALLEL-SESSIONS.md](ops/PARALLEL-SESSIONS.md)**、テスト実行手順は **[ops/LIVE-TEST.md](ops/LIVE-TEST.md)**、実機目視確認は **[ops/USER-REAL-CLIENT-TEST-CHECKLIST.md](ops/USER-REAL-CLIENT-TEST-CHECKLIST.md)** を参照。

過去のゲート・クローズ記録（必要なときだけ）:

- [progress/ROUTE-VS-NOW.md](progress/ROUTE-VS-NOW.md) / [progress/S5-S10-IMPLEMENTATION.md](progress/S5-S10-IMPLEMENTATION.md) / [ROADMAP-S4-S10.md](ROADMAP-S4-S10.md)
- [progress/S0-S3-SERVER-FINISH.md](progress/S0-S3-SERVER-FINISH.md) / [CLEANUP](progress/S0-S3-SERVER-CLEANUP.md)
- [progress/S4-DISCORD-HUB.md](progress/S4-DISCORD-HUB.md) / [ops/S4-DISCORD-SETUP.md](ops/S4-DISCORD-SETUP.md)
- [progress/S5-JOBS-AXMINIONS.md](progress/S5-JOBS-AXMINIONS.md) / [progress/S6-MARKET.md](progress/S6-MARKET.md)

## リポジトリ全体の書類マップ

| 場所 | 役割 | 更新方針 |
|------|------|----------|
| `AGENTS.md` | 全セッション最優先ルール・並列規則 | 運用ルール変更時 |
| `docs/NEXT-CONTEXT.md` | 直近状態の超鮮明引き継ぎ書 | 節目・コンテキスト更新時 |
| `docs/STATUS.md` | **実装進捗の正本** | マイルストーン完了のたび。作業ブランチでは編集しない |
| `docs/OPENCODE-HANDOFF.md` | 不変の分担・決まり・プロトコル鉄則 | 原則不変（仕様・環境変更時のみ） |
| `docs/progress/STATUS-ARCHIVE-2026-08-11.md` | 旧 `STATUS.md` 2026-08〜11-07 詳細履歴の無損失退避先 | 参照用アーカイブ |
| `docs/batches/` | **実装チャットへ渡す計画書** | 着手前に 1 ファイル。完了後は CLOSED 追記のみ |
| `docs/audits/` | 検証報告・テストログ・パトロール結果・Visual QA 証跡 | バッチ検証のたび追加 |
| `docs/ops/PARALLEL-SESSIONS.md` | 複数セッション並列・worktree・3 スロット予約キュー運用 | 並列基盤変更時 |
| `docs/ops/LIVE-TEST.md` | 2-Bot ライブテスト＆実クライアント Bot（`real-client-test.ps1`）手順 | ハーネス更新時 |
| `docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md` | ユーザー実機目視・手触り確認チェックリスト（最新） | 新機能検証完了時 |
| `docs/progress/ROUTE-VS-NOW.md` | 元ルート 16 工程・I-*・JAR との対応 | 大きな到達が変わったとき |
| `docs/SLOT-ODDS.md` | スロット確率の数値正本 | 表を変えたとき。公開ページは `distribution/patchnotes-site/slot.html` |
| `docs/progress/` | バッチ単位のクローズ記録・ゲート地図・過去履歴アーカイブ | 完了時に追加。過去分は原則追記のみ |
| `docs/ROADMAP-S4-S10.md` | S4〜S10 ゲート定義 | ゲート変更時のみ |
| `plans/INDEX.md` | 企画・設計台帳の入口（`00`〜`11`, `INBOX`） | 設計決定時。**実装％は書かない**（STATUS へ） |
| `README.md`（リポジトリ根） | 入口案内・3 スロット・ビルド分離・40 モジュール一覧 | 構造変更時 |
| `distribution/spikes/README.md` | スパイク手順・証拠の置き方 | 手順変更時 |
| `distribution/spikes/evidence/` | 実行証拠（live-test / real-client / preflight / ログ/JSON） | 検証のたび追記 |
| `distribution/scripts/` | coord / verify-slots-init / stage / rollback / live / real-client / preflight / pin | スクリプト本体 |
| Cursor `.cursor/plans/*.plan.md` | エージェント作業計画 | 使い捨て可。**正本にしない**（`docs/batches/` を使う） |

## 鮮度ルール

- 「いま終わったか？次は何か？」→ **必ず [NEXT-CONTEXT.md](NEXT-CONTEXT.md) と [STATUS.md](STATUS.md)**
- 「このチャットで何を実装するか？」→ **`docs/batches/` の計画書**（無ければ先に書く）
- 「並列運用や 3 スロット予約はどうするか？」→ **[ops/PARALLEL-SESSIONS.md](ops/PARALLEL-SESSIONS.md)**
- `plans/INDEX.md` の「実build未選定」などの古い一文は設計当時の文脈が残ることがある。実装ピンは [STATUS.md](STATUS.md) と `distribution/artifacts.lock.json` を信じる
- Cursor plan ファイルと `docs/progress/` が食い違う場合は **`docs/progress/` + [STATUS.md](STATUS.md) が正**
- 過去バッチの「次は〜」は **その日の記録**。いまの本線ではない

## 証拠ディレクトリ（固定）

```text
distribution/spikes/evidence/
  live-test/        2-Bot ライブテスト JSON・ログ・スクショ
  real-client/      実 Minecraft 26.2 クライアント Bot 結果・OpenGL スクショ
  s0-preflight/     SHA preflight
  s3-economy/       claim / economy LIVE
  s0-s3-polish/     config・ログスナップショット
  s0-s3-cleanup/    S0〜S3 片付け
  s4-discord/       S4
  s5-jobs-axminions/
  s6-market/
  s9-media/
  handshake/        初期 spike
  playerdata/       初期 spike
```

以降の証拠パスは [STATUS.md](STATUS.md) の「証拠の置き場」および `docs/audits/` を正とする。
