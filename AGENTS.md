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
