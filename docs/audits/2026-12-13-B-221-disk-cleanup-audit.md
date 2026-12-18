# C: ドライブ容量逼迫（残り 19.94 GB）実測内訳・安全性検証メモ

- **計測日時**: 2026-12-13 20:52 JST
- **担当**: インフラ指揮官（`ses-b221-infra`）
- **目的**: `C:` ドライブ空き容量 `19.94 GB`（`B-221` 警告閾値 `< 20 GB` 到達）の原因を実測特定し、未マージ作業や本番データを 1 バイトも傷つけずに解放できる対象を分類する。
- **実行結果（2026-12-13 21:02 JST ユーザー承認後実施）**: カテゴリ A（未マージ 0 確認済み旧 worktree 7 本・`npm-cache`・終了済 `Temp\fugu-build` 137 件・非稼働保護 worktree の `run-bot` 3 件・検証スロット古い `stage-*` 19 件）＋ `C:\nocturne-qwen-models` を安全削除し、**`C:` 空き容量は `19.94 GB` → `76.28 GB`（合計 `+56.34 GB` 回復／直前比 `+42.81 GB`）** へ改善完了（`E:` 空き `234.93 GB`、本番および未マージ worktree は完全非接触）。

---

## 1. 全ドライブ空き容量実測

| ドライブ | 種別 / FS | 総容量 | 空き容量 | 備考 |
|---|---|---:|---:|---|
| `C:` | 内蔵 NTFS | 347.79 GB | **19.94 GB** | OS・本番・検証スロット・`OneDrive`・開発キャッシュ集中 |
| `D:` | 内蔵 NTFS | 952.84 GB | **37.18 GB** | 915.66 GB 使用中 |
| `E:` | 内蔵 NTFS | 447.12 GB | **206.19 GB** | 余裕あり |
| `F:` | 内蔵 NTFS | 111.68 GB | **111.58 GB** | ほぼ未使用 |
| `G:` | 内蔵 NTFS | 931.51 GB | **741.67 GB** | **最大空き容量（一次バックアップ退避先の最適候補）** |
| `H:` | USB FAT32 (`ESD-USB`) | 14.42 GB | 7.68 GB | Windows インストール USB（対象外） |

---

## 2. カテゴリ A：100% 安全に削除可能な Fugu / 開発一時キャッシュ（計 約 `15.54 GB`）

すべての旧 worktree に対して `git status --porcelain`（未コミット変更数）と `git log main..HEAD`（`main` 未マージコミット数）を実測検査済み。

| # | 対象 | 実測サイズ | 安全性根拠 |
|---:|---|---:|---|
| 1 | `main` 統合済み確定の旧 worktree 7 本<br>・`b168-discord-chat-emoji` (`1.16 GB`)<br>・`b179-market-finale` (`1.10 GB`)<br>・`wt-b210-lounge-world-roulette` (`1.36 GB`)<br>・`wt-b188-signshop-treasury-ui` (`1.24 GB`)<br>・`wt-b216-lounge-world-blackjack` (`0.41 GB`)<br>・`wt-b217-lounge-cointoss-duel` (`0.40 GB`)<br>・`wt-b218-lounge-chinchiro-duel` (`0.40 GB`) | **6.07 GB** | 全 7 本とも **`dirty=0` かつ `unmergedCommits=0`（100% `main` 統合済み）** を機械確認済み。現在稼働中レーン・未マージ差分あり worktree は除外。 |
| 2 | `%LOCALAPPDATA%\npm-cache` | **4.27 GB** | npm のダウンロードキャッシュのみ（必要時に自動再取得）。 |
| 3 | `%LOCALAPPDATA%\Temp\fugu-build` の完了済み旧 worktree ビルド出力 | **約 2.50 GB**<br>（全体 2.96 GB） | 終了済みブランチの Gradle `build/` 出力のみ（稼働中 worktree と `root` は保持）。今後 `B-221f` 保守スクリプトでも自動掃除対象化する。 |
| 4 | 未マージ保護 worktree（`b169`, `b165`, `wt-b215`）内の `fugu-companion-fabric/run-bot` | **約 1.60 GB** | `.gitignore` 対象の Client Bot 一時実行フォルダのみ（ソース・未コミット変更には一切触れない）。 |
| 5 | 検証スロット `slot-1` / `slot-2` / `slot-3` の古い `plugin-backups\stage-*`（各スロット最新 3 世代は保持） | **約 1.10 GB**<br>（全体 1.30 GB） | 検証スロットの古い JAR 退避世代のみ（**本番 `26.2 - コピー` には一切触れない**）。 |
| **合計** | **カテゴリ A 解放見込み** | **約 15.54 GB** | **`C:` 空き `19.94 GB` → 約 `35.5 GB` へ回復** |

### 保護のため削除対象から除外した worktree（未コミットまたは未マージあり）
- `quiet-wolf`（`1.20 GB`：`dirty=3, unmerged=1`）→ **保護（非接触）**
- `b169-pet-reborn`（`1.11 GB`：`dirty=2`）→ **ソース完全保護**（`run-bot` キャッシュのみ掃除可）
- `b165-market-boards`（`1.08 GB`：`dirty=3`）→ **ソース完全保護**（`run-bot` キャッシュのみ掃除可）
- `jolly-wolf`（`1.02 GB`：`unmerged=1`）→ **保護（非接触）**
- `wt-b215-tab-overhaul-pay`（`0.35 GB`：`unmerged=2`）→ **ソース完全保護**（`run-bot` キャッシュのみ掃除可）
- 現在稼働中の全 worktree（`wt-b209`, `wt-b233b`, `wt-b234b`, `wt-b242e`, `wt-b243`, `wt-b245`, `wt-b247`×2, `wt-b221-infra-impl`）→ **完全保護**

---

## 3. カテゴリ B：大容量モデルデータの別ドライブ逃がし候補（`+29.05 GB`）

| 対象 | 実測サイズ | 安全な移動案 |
|---|---:|---|
| `C:\nocturne-qwen-models` | **29.05 GB** | `G:\nocturne-qwen-models`（空き 741 GB）へコピー＆バイト数完全一致検証後に元フォルダを削除し、`mklink /J C:\nocturne-qwen-models G:\nocturne-qwen-models`（NTFS ジャンクション・標準ユーザー権限で作成可）を張ることで、**既存ツールのパス設定を一切壊さず `C:` を `+29.05 GB` 解放可能**（カテゴリ A と合算で `C:` 空き **約 `64.5 GB`**）。 |

---

## 4. カテゴリ C：その他 `C:` 上の大容量フォルダ（参考一覧のみ・AI 非接触）

以下は別プロジェクト・開発環境・ユーザー資産のため、AI からは一切変更・削除を行わず参考情報としてのみ記載する：

- `Desktop\memedigger`: **17.83 GB**
- `.android` (`8.56 GB`) ＋ `AppData\Local\Android` (`5.07 GB`): **計 13.63 GB**
- `AppData\Roaming\Cursor`: **12.63 GB**
- `C:\rustserver`: **11.57 GB**
- `.gemini`: **10.21 GB**
- `Desktop\じさく`（Fugu メインリポジトリ・`tools/`・`distribution/artifacts/` 込）: **4.30 GB**
- `Desktop\zeta`: **3.57 GB**
- `Desktop\1.21.8`: **3.50 GB**
- `Desktop\remote agy`: **3.28 GB**
- `%USERPROFILE%\.gradle`（標準 Gradle ホーム。Fugu は `C:\gradle-home-fugu` `1.49 GB` を使用）: **3.02 GB**
- `C:\XboxGames`: **1.99 GB**
