# ハント nikillum 4技

状態: **CLOSED**（2026-08-21）

## ゴール

友達の nikillum モーション **4本だけ** を協力ハントの技プールにする。予告 tick は Bedrock animation.json の長さに合わせる。検証 `Desktop\26.2` のみ。

## 非ゴール

- ModelEngine パック作成・サーバーへの MEG 導入
- 12技の大剣キットを残すこと
- 本番 `26.2 - コピー`
- min-players を 3 に戻す

## ロックした判断

- 正本モーション: `beamCannon` / `cannonAndSlash` / `slash` / `spinnig`（ファイル名 typo）の Bedrock JSON
- cue id: `slash` `spinning` `beam` `combo`
- MEG クリップ名（日本語）: `のこぶんぶん` / `回転はさきり` / `すごいビーム` / `すごいビームしたあとのこぶん`
- 見た目は当面バニラ巨大ゾンビ。MEG は cue タグ／`hunt.cue-command` で後から結ぶ
- 眷属ウェーブは4本の外。職は正解だが必須にしない
- 形態: 第1=斬＋回転、第2=+ビーム、激怒=+ビームからのこ

## 手順

1. HuntCues / HuntMove を4技に張り直す
2. HuntBossKit を4技プール＋busy ロックに整理。tick はアニメ長さに合わせる
3. HUD / GUI / HUNT-SMOKE を4技表に更新
4. `:fugu-rpg:test` `:fugu-rpg:jar` → 検証 `26.2\plugins\FuguRpg.jar`

## 完了条件

- [x] プールが slash / spinning / beam / combo のみ
- [x] 同時に重ねない
- [x] 検証 jar 更新。本番は触らない

検証: `Desktop\26.2\plugins\FuguRpg.jar`（2026-08-21 21:29）。

追記 2026-08-22: 本番 jar も同じ 4技に揃えた → [HUNT-4-PROD-JAR.md](HUNT-4-PROD-JAR.md)

## 実装チャットへの依頼文

`docs/batches/HUNT-NIKILLUM-4.md` をやれ。計画ファイル自体は CLOSED にするときだけ触る。
