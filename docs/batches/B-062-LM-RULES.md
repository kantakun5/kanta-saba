# B — LevelledMobs の rules.yml を読めるようにする（日数モブの復旧）

状態: **CLOSED**（2026-10-10。検証で日数モブ復旧。本番は日数確認のうえユーザー判断で載せる）  
関連: I-063 日数 mob（+8%/日）、[distribution/configs/levelledmobs/](../../distribution/configs/levelledmobs/README.md)、[ops/SERVER-DAY-SMOKE.md](../ops/SERVER-DAY-SMOKE.md)

| | パス |
|--|------|
| 検証 | `C:\Users\12100f\Desktop\26.2` |
| 本番 | `C:\Users\12100f\Desktop\26.2 - コピー`（**触らない**。読むのはログと設定の比較だけ） |

## なぜ

検証も本番も、起動ログに `LevelledMobs was unable to read file rules.yml due to a user-caused YAML syntax error` と `rules config was null` が出ている。ルールが空なので、**本番に載せ済みのはずの日数モブ（+8%/日）は、本番でも効いていない可能性が高い**。検証の `rules.yml` は 17,115 バイト（2026-10-10 更新）、本番は 17,618 バイト（2026-08-13）で中身が違う。

## ゴール

1. 構文エラーの場所と原因を特定する（検証・本番それぞれ。本番は読むだけ）
2. リポジトリの正本（`distribution/configs/levelledmobs/rules-fugu-day.yml` と、stage が検証へ置く手順）を直し、検証の `rules.yml` が読めるようにする
3. 検証で日数モブが効くことを確かめる: 起動ログに構文エラーが無い → `/difficulty setday 11` → スポーンさせたゾンビの体力・攻撃が約 +80%、名札は Fugu 側のまま（LM の名札は無効）→ ボス（ハント）は対象外のまま
4. 本番に載せるときの手順と影響を書く（**載せるかはユーザー判断**）

## 非ゴール

- 本番の `rules.yml` の書き換え
- 日数の伸び（+8%/日）や上限の変更
- LevelledMobs の版の変更

## ロックした判断

- 本番に載せると、その日のサーバー日数ぶんの強化が一度に掛かる（例: 日数 60 なら約 +480%）。**本番前にユーザーへ日数と倍率を見せて確認する**
- ハントのボスと MythicMobs のモブは今までどおり除外（`rules-fugu-day.yml` の boss skip）
- ライブテストの共通ノイズ一覧（`docs/ops/LIVE-TEST.md`）から LevelledMobs の SEVERE を外すのは、直ったことを確かめてから

## 手順

1. ログの SEVERE の続き（どの行で迷ったか）と、検証・本番の `rules.yml` を読む。YAML パーサで行番号を出す
2. 正本と stage の流れを直す。検証へステージ（`-StageNext -StageS10`）か、設定だけの置き換え
3. 検証を起動して確認（ゴール 3）。bot ハーネスか RCON で
4. `docs/ops/LIVE-TEST.md` のノイズ一覧を更新。本番手順を `docs/ops/SERVER-DAY-SMOKE.md` に追記
5. 計画書 CLOSED、STATUS / ROUTE-VS-NOW（I-063 の「本番載せ済み」の書き方を事実に合わせる）

## 完了条件

- [x] 原因が書いてある（検証・本番）
- [x] 検証の起動ログに LM の構文エラーが無く、日数の強化がモブに掛かる
- [x] 本番に載せる手順と、その時点の日数での倍率の見込みが書いてある
- [x] 本番未変更

## 結果（2026-10-10）

**原因**: 体力バーの記号 `█` / `▌` を含む行（231〜232 行目）を、日本語 Windows の文字コード（CP932）で読み書きしたため、文字化けして閉じ引用符が消えた。YAML が 231 行目で止まり、ファイル全体が読まれず `rules config was null`。検証と本番で同じ壊れ方（本番は BOM と CRLF 付き、2026-08-13 の手マージ）。検証では `fugu-day-scaling` が `biome-groups` の下に入っていて preset にもなっていなかった。

**直したもの**
- `distribution/scripts/merge-levelledmobs-rules.ps1`（新規）: ピン留め jar の既定を UTF-8 で読み、`fugu-day-scaling` を `presets` に入れ、`default-rule` をそれと名札無効に向け、ボス・ハント・MythicMobs の除外を先頭に足す
- `rules-fugu-day.yml`: LM が受け付けない書き方を修正（`min-level` → `minLevel`、`stop-processing` を `conditions` の下へ）
- `stage-prod-26.2.ps1`: 検証へは毎回この合成を行う。**本番 Target では `-ApplyLevelledMobsRules` を付けたときだけ**（親が追加。付け忘れで日数強化が本番に入らないように）
- `distribution/live-test/scenarios/day-mobs.mjs`（新規）

**ライブ**（`20261010-221205-day-mobs.json` PASS、新しいエラー 0）: 日数 11 でゾンビの最大体力 36（素 20 の +80%）、攻撃 5.4（素 3 の +80%）。名札は Fugu の `❤ 36/36`。ハントのボス印のゾンビは 20 のまま。ウォーデンは召喚後に選べず体力を読めなかった（除外ルールには入っている）。

**検証の日数**: 14 に戻した。`setday` で日の始めに揃うため、日 15 までの残りが約 40 分から約 24 時間に延びた（検証なので許容）。

**本番の手順**: [ops/SERVER-DAY-SMOKE.md](../ops/SERVER-DAY-SMOKE.md) §8。本番で `/difficulty status` と `/papi parse me %fugu_server_day%` を見て、倍率 `1 + 0.08 × (日数 − 1)`（日数 60 なら ×5.72）をユーザーに見せ、OK をもらってから `-ApplyLevelledMobsRules` か合成スクリプトで置く。
