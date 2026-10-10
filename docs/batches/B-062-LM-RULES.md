# B — LevelledMobs の rules.yml を読めるようにする（日数モブの復旧）

状態: **実装中**（2026-10-10 ユーザー選択。検証のみ）  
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

- [ ] 原因が書いてある（検証・本番）
- [ ] 検証の起動ログに LM の構文エラーが無く、日数の強化がモブに掛かる
- [ ] 本番に載せる手順と、その時点の日数での倍率の見込みが書いてある
- [ ] 本番未変更
