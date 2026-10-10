# docs/ — 実装・進捗ドキュメント

設計（何を作るか）は `plans/`。  
ここ `docs/` は **実装の進捗・ゲート・運用** を置く。

## 読む順番

1. **[STATUS.md](STATUS.md)** — いまの完了範囲と次アクション（毎日ここ）
2. **[progress/ROUTE-VS-NOW.md](progress/ROUTE-VS-NOW.md)** — 元の実装ルートと、いまの位置
3. **作業計画** — [batches/](batches/README.md)。いまは [T-LIVE-HARNESS.md](batches/T-LIVE-HARNESS.md)（次 T-HUNT-VERIFY → [B-056-AUCTION.md](batches/B-056-AUCTION.md)）
4. **[progress/S5-S10-IMPLEMENTATION.md](progress/S5-S10-IMPLEMENTATION.md)** — S5〜S10 **ゲート**（閉じた後の積み上げは STATUS）
5. **[ROADMAP-S4-S10.md](ROADMAP-S4-S10.md)** — S4 以降ゲート定義
6. バッチ記録は下の progress / ops（過去分は原則追記のみ）

過去のクローズ記録（必要なときだけ）:

- [progress/S0-S3-SERVER-FINISH.md](progress/S0-S3-SERVER-FINISH.md) / [CLEANUP](progress/S0-S3-SERVER-CLEANUP.md)
- [progress/S4-DISCORD-HUB.md](progress/S4-DISCORD-HUB.md)
- [progress/S5-JOBS-AXMINIONS.md](progress/S5-JOBS-AXMINIONS.md)
- [progress/S6-MARKET.md](progress/S6-MARKET.md)
- [ops/S4-DISCORD-SETUP.md](ops/S4-DISCORD-SETUP.md)

## リポジトリ全体の書類マップ

| 場所 | 役割 | 更新方針 |
|------|------|----------|
| `docs/STATUS.md` | **実装進捗の正本** | マイルストーン完了のたび。「次」には未完だけを書く |
| `docs/batches/` | **実装チャットへ渡す計画書** | 着手前に1ファイル。完了後は CLOSED 追記のみ |
| `docs/progress/ROUTE-VS-NOW.md` | 元ルート 16 工程・I-*・JAR との対応 | 大きな到達が変わったとき |
| `docs/SLOT-ODDS.md` | スロット確率の数値正本 | 表を変えたとき。公開ページは `distribution/patchnotes-site/slot.html` |
| `docs/progress/` | バッチ単位のクローズ記録とゲート地図 | 完了時に1ファイル追加。過去分は原則追記のみ |
| `docs/ROADMAP-S4-S10.md` | S4〜S10 ゲート定義 | ゲート変更時のみ |
| `plans/INDEX.md` | 企画・設計台帳の入口 | 設計決定時。**実装％は書かない**（STATUS へ） |
| `plans/00`〜`11`, `INBOX` | 領域別設計 | 設計変更時 |
| `README.md`（リポジトリ根） | ビルド・モジュール・ホームパス | 構造変更時 |
| `distribution/spikes/README.md` | スパイク手順・証拠の置き方 | 手順変更時 |
| `distribution/spikes/evidence/` | 実行証拠（ログ/JSON） | 検証のたび追記 |
| `distribution/scripts/` | stage / preflight / pin | スクリプト本体 |
| Cursor `.cursor/plans/*.plan.md` | エージェント作業計画 | 使い捨て可。**正本にしない**（`docs/batches/` を使う） |

## 鮮度ルール

- 「いま終わったか？次は何か？」→ **必ず `STATUS.md`**
- 「元ルートのどこにいるか？」→ **`progress/ROUTE-VS-NOW.md`**
- 「このチャットで何を実装するか？」→ **`docs/batches/` の計画書**（無ければ先に書く）
- `plans/INDEX.md` の「実build未選定」などの古い一文は設計当時の文脈が残ることがある。実装ピンは `STATUS.md` と `distribution/artifacts.lock.json` を信じる
- Cursor plan ファイルと `docs/progress/` が食い違う場合は **`docs/progress/` + `STATUS.md` が正**
- 過去バッチの「次は S4」「現本線は S5」は **その日の記録**。いまの本線ではない

## 証拠ディレクトリ（固定）

```text
distribution/spikes/evidence/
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

以降の証拠パスは `STATUS.md` の「証拠の置き場」を正とする。
