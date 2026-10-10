# ハント戦闘の不整合（AI → 着弾 → LM）

状態: **CLOSED（目視残: VISUAL-CHECKS）**（2026-10-10）

## ゴール

検証の nikillum 4技で、見た目以外の判定をモーションに揃える。順に:

1. 巨大ゾンビの生殴りを止める。技のあいだは足を止める
2. のこぎりの2振りと回転はさみの危険時間をクリップに合わせる
3. 眷属を LevelledMobs の日付スケールから外す

## 非ゴール

- 本番 `26.2 - コピー`
- 新しい攻撃技
- クリップ／bbmodel の作り直し
- ダメージ数値の大幅な上げ（回転の本撃 7.5 は維持。回転中の追加だけ弱め）
- 半径・職スキルの意味の変更
- min-players を 3 に戻す
- プレイヤー DB
- Refero / 案内サイト

## ロックした判断

- 戦闘は Fugu。BetterModel は見た目のまま
- キットの `p.damage` は生殴りと区別する（全部キャンセルすると予告円も消える）
- 技と技のあいだは歩いてよい（idle/walk のため）。殴り判定だけなし
- 単体のこ: 1撃目 0.5s、2撃目 1.25s（どちらも予告円）
- コンボ中のこはクリップが短いので、いまの短い2撃目（+9 tick）を維持
- 回転: 22 tick で本撃（打ち上げ）、34 / 48 tick に弱撃（4.0・打ち上げなし）
- ビーム／コンボの開始時刻は今のまま
- 予告円は指定 tick ちょうどで着弾（4 tick 描画のずれを直す）
- LM 除外に `fugu_hunt_add` と `fugu_hunt_encounter` を足す
- 検証 jar と検証 `LevelledMobs/rules.yml`。distribution の rules 正本も同じ

## 手順

1. 生殴りキャンセル + 技中 `setAI(false)`
2. `HuntTelegraph` の着弾を指定 tick に。slash/spin の時刻を上の表に
3. LM rules（distribution + 検証）
4. `:fugu-rpg:test` `:fugu-rpg:jar` → 検証 `plugins\FuguRpg.jar`。Paper 再起動

## 完了条件

- [x] ボスの通常殴りでプレイヤーが削られない（ライブテスト 2026-10-10 `20261010-155129-hunt-nikillum.json`, `20261010-155404-hunt-nikillum.json`）
- [x] 技中にメッシュが予告円から歩いて抜けない（ライブテスト 2026-10-10 `20261010-155129-hunt-nikillum.json`, `20261010-155404-hunt-nikillum.json`）
- [ ] のこ2振りがモーションの2回に見える（目視: [VISUAL-CHECKS](../ops/VISUAL-CHECKS.md)）
- [x] 回転中に円へ戻ると痛い（ライブテスト 2026-10-10 `20261010-155129-hunt-nikillum.json`, `20261010-155404-hunt-nikillum.json`）
- [x] 眷属が LM 日付スケールを受けない（ライブテスト 2026-10-10 `20261010-155129-hunt-nikillum.json`, `20261010-155404-hunt-nikillum.json`）
- [x] 本番未変更（2026-10-10 読み取り。FuguRpg.jar / config.yml / hunt-state.yml の SHA-256 は 2026-08-21 のまま）
- [x] プレイヤー DB 未コピー

## 実装チャットへの依頼文

`docs/batches/HUNT-COMBAT-ALIGN.md` をやれ。
