# B — 角笛サウンドボード（簡単版）（I-006）

状態: **CLOSED**（2026-10-11。検証ライブ `soundboard` 2 連続 16/16。本番未配備。実クライアントの確認が残る）  
前提: [B-070](B-070-SOUNDBOARD-SPIKE.md) CLOSED。ユーザー判断「**簡単版**」: ボイスチャットなし、Discord とつながない、用意した音を角笛で鳴らす  
設計の残す部分: D-049（音を選んで角笛に割り当てる、音量はプレイヤーが調整、クールダウンなし）、D-050（聞こえる範囲 約 32 ブロック）

## ゴール

1. ヤギの角笛を手に持って `/soundboard` → 音の一覧の画面 → 選ぶと、その角笛に音が割り当たる
2. 割り当てた角笛を使うと、バニラの角笛の音の代わりに選んだ音が鳴る。周り約 32 ブロックの人に聞こえる
3. 聞く側が `/soundboard volume <0〜100>` で、ほかの人の角笛の音量を自分用に変えられる（0 で聞こえない）
4. 音の一覧は config で足し引きできる

## 非ゴール

- Discord のサウンドボードとの同期、任意の音声ファイル、リソースパック
- Simple Voice Chat / CustomDiscs
- 角笛の入手方法の追加（ヤギから取るバニラのまま）
- 本番配備

## ロックした判断

| 項目 | 判断 |
|------|------|
| モジュール | 新規 `fugu-soundboard`（`FuguSoundboard.jar`）。`settings.gradle.kts` に 1 行 |
| 音の一覧（既定 24 個、バニラ） | 角笛 8 種（`item.goat_horn.sound.0`〜`7`）、`entity.villager.ambient`、`entity.villager.yes`、`entity.villager.no`、`entity.cat.ambient`、`entity.chicken.ambient`、`entity.pig.ambient`、`entity.frog.ambient`、`entity.allay.ambient_without_item`、`entity.goat.screaming.ambient`、`entity.creeper.primed`、`entity.ghast.scream`、`block.bell.use`、`entity.player.levelup`、`ui.toast.challenge_complete`、`entity.firework_rocket.blast`、`entity.player.burp`。起動時に音の登録を確かめ、無い鍵は警告して飛ばす |
| 割り当て | 角笛の PDC に音の鍵を持たせ、名前の下に音の名前を 1 行。割り当てていない角笛はバニラのまま |
| 鳴らし方 | 角笛を使う操作を受けて、バニラの音とバニラの角笛のクールダウンを止め、選んだ音を鳴らす。聞く人ごとに、32 ブロック以内なら距離で小さくなる音量 × その人の音量設定で鳴らす。鳴らした本人は自分の設定で聞く |
| クールダウン | D-049 どおり無し。ただし同じ人が **0.5 秒以内** に続けて鳴らしたものは無視（連打マクロで音が重なり続けないように） |
| 音量設定 | プレイヤーの PDC に 0〜100（既定 100） |
| 画面 | 3 段（27 枠）に音を並べる。音を左クリックで割り当て、右クリックで自分にだけ試し聞き。いま割り当て中の音は光らせる |
| 文言 | 画面のタイトル・音の表示名・説明・コマンドの返事は `docs/design/SOUNDBOARD-COPY.md`（デザイン担当）。コードは文言を 1 か所に集める |

## 並列の分担

| レーン | モジュール | 担当 |
|--------|------------|------|
| S1 | `fugu-soundboard`、`settings.gradle.kts` の 1 行 | 実装（Grok 4.7） |
| D | `docs/design/SOUNDBOARD-COPY.md` | デザイン（Haiku 5.5） |

B-068 も `settings.gradle.kts` に 1 行足す。どちらも include の並びに 1 行足すだけで、ほかの行は触らない。

## 手順

1. S1 / D を同時に。単体テスト（距離と音量の計算、0.5 秒の判定、音の鍵の検証、PDC の読み書き）
2. 親: stage スクリプトに `FuguSoundboard.jar` を足してステージ、ライブ（新シナリオ `soundboard`: bot 1 が角笛を持って `/soundboard` で音を選ぶ → 角笛の PDC に鍵／bot 1 が鳴らす → 近くの bot 2 に音のパケットが届く、40 ブロック先の bot 3 には届かない／bot 2 が音量 0 にすると届かない）。スクショ
3. 計画書 CLOSED、STATUS / ROUTE-VS-NOW（I-006）、進捗を Discord へ

## 完了条件

- [x] 角笛に音を割り当てて鳴らせる、32 ブロックの外には届かない
- [x] 聞く人ごとの音量設定が効く
- [x] 本番未変更

## 結果（2026-10-11）

**作ったもの**: 新モジュール `fugu-soundboard`（`FuguSoundboard.jar`）。`SoundboardGui`、`SoundPlayback`、`SoundFalloff`、`RepeatFilter`、`SilentHorn`（楽器 `fugu:silent_horn`）、`SoundboardCommand`（`/soundboard` と `volume`）。`distribution/scripts/stage-prod-26.2.ps1` の `-StageNext` に `FuguSoundboard.jar`。検証の一式は `-StageS5 -StageS6F -StageNext -StageS9 -StageS10`。

単体テスト 19、失敗 0（SoundFalloffTest 6、RepeatFilterTest 5、HornAssignmentCodecTest 5、SoundboardTextsTest 2、SilentHornTest 1）。

**ライブ**（`20261011-164337-soundboard.json` と `20261011-164524-soundboard.json`、どちらも 16/16）:

| 確認 | 結果 |
|------|------|
| 無音の楽器 | `fugu:silent_horn` は登録できる |
| 音量 100 | 聞く人のパケット音量は、10 ブロックと 25 ブロックで 2.00。40 ブロックには届かない |
| 音量 0 | その人には届かない |
| 音量 50、10 ブロック | 0.92（距離で小さくなる計算） |
| 試し聞き | 自分だけ |
| 連打 | 0.5 秒以内は無視（間隔 186 ms と 191 ms で、届いたのは 1 回） |
| 割り当て無し | バニラの角笛は鳴る。クールダウン 140 tick |
| チェスト | 角笛を持っていてもチェストは開く |

スクショ: 各 run の `-shots/01-サウンドボード.png`、`02-配置.png`。枠の絵はサーバー側で見た（下）。

**残っていること（本番の前）**: bot（mineflayer、ViaBackwards 26.1）は、カスタム楽器のヤギ角が入ったメニューの `window_items` をパースできないことが多かった。枠のアイコンはサーバー側で確認した。実クライアント（26.2 ネイティブと、ViaBackwards 26.1）で、検証サーバーの `/soundboard` を 1 回開き、切断やクラッシュが無いことを見てから本番へ載せる。角笛を鳴らしたときのトゥート姿勢が引っかかるかも、実クライアントでは未確認。
