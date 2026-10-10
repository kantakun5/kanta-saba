# ハント チョガス

状態: **CLOSED（目視残: VISUAL-CHECKS）**（2026-10-10）

## ゴール

検証ハントに、LoL チョガス由来のボスを足す。見た目は `chogath.bbmodel`。技は rupture / vorpalSpikes / feralScream / feast。歩行は `walk`。静止は `idle`。撃破は BetterModel 予約名 `death`（bbmodel 元クリップ `defeat` を改名）。

## 非ゴール

- 本番 `26.2 - コピー`
- ニッキルム削除
- min-players を 3 に戻す
- プレイヤー DB
- 沈黙の完全再現（弱体＋鈍足で代用）
- ニッキルムに defeat を足す

## ロックした判断

- 表示名 **チョガス**。BetterModel id `chogath`
- メッシュは Downloads の bbmodel（4技＋walk＋defeat 内蔵）。正本は `distribution/hunt-models/chogath.bbmodel`
- `idle` は BetterModel 組み込み名。ルートボーン `bone` を上下する（`lowerbody` だけだと足が離れる）
- 撃破は「死んだゾンビにクリップを乗せる」ではない。壁窒息でバニラ倒れしていた（アリーナ縁 z=17976）。致死は cancel、本体は生きたまま中央へ戻し、窒息・環境ダメは無視。`idle`/`walk` を止めてから PLAY_ONCE で `death`。約 70 tick 後に `remove`。ニッキルムは今までどおり即死
- 戦闘は Fugu。クリップ名は `rupture` `vorpalSpikes` `feralScream` `feast` `walk` `idle` `death`
- ボスは円柱より内側（inset 3）に留める。タグは spawn consumer 内で付け、スポーン翌 tick に HP を再適用（LevelledMobs より先）
- 形態: 第1=地割れ＋棘、第2=+雄叫び、激怒=+捕食
- 予告 tick は animation_length（1.25 / 1.92 / 2.88 / 2.50 秒）
- 本体スケール **2.2**（メッシュが既に約4ブロック。ニッキルムの Scale 5 は使わない）
- `/hunt start` は config `hunt.kit`。検証は `chogath`。`/hunt start nikillum` で旧ボス
- 検証 jar のみ

## 残リスク（今回はやらない）

- 戦闘クリップが loop 指定（BetterModel は play-once で再生）
- 撃破クリップ以外の見た目はパック再配布込みで直す（テクスチャ欠けは sidecar PNG + パック UUID 更新）
- 四肢が離れるのは [HUNT-MODEL-LIMBS CLOSED](HUNT-MODEL-LIMBS.md)

## 手順

1. bbmodel に `idle` を足して検証 `models/` へ
2. 壁死をやめて中央で `death`。HuntCues / HuntService / HuntListener
3. `:fugu-rpg:test` `:fugu-rpg:jar` → 検証再起動
4. 静止と撃破を見る

## 完了条件

- [x] `/hunt start`（検証）でチョガスが見える
- [x] 4技クリップが対応する予告と同時に出る
- [x] `/hunt start nikillum` が残る
- [ ] 止まっているとき T ポーズにならない（目視: [VISUAL-CHECKS](../ops/VISUAL-CHECKS.md)）
- [x] 撃破で `death` が出てから精算（ライブテスト 2026-10-10 `20261010-152021-hunt-skills.json`, `20261010-154158-hunt-skills.json`）
- [x] 本番未変更（2026-10-10 読み取り。FuguRpg.jar / config.yml / hunt-state.yml の SHA-256 は 2026-08-21 のまま）
- [x] プレイヤー DB 未コピー

## 実装チャットへの依頼文

`docs/batches/HUNT-CHOGATH.md` の idle と defeat をやれ。
