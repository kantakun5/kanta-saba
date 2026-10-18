# B-085 — ポーションの調整

状態: **CLOSED**（2026-10-18。検証ライブ `potion-tuning` 2 回 PASS）

波: **第1波**（B-081〜B-087）。モジュールは重ならないので並列。ステージ・ライブ・コミットは親が 1 本ずつ。第1波をコミットしてから第2波。

## 決定事項

強さと秒数を全部、設定ファイルで変えられるようにする。

効果 2 倍は 1 段で止め、飲み直すと時間だけ延びる。文言の「さらに 1 段」も直す。

高重力では落下ダメージを本当に増やす。

広視野の材料を、エンダーアイからガラス板にする。

強いポーションだけ値上げする。効果 2 倍 300→600、与ダメ増 250→500。与ダメ増の +40% はそのまま。

## ゴール

1. 13 種の強さと秒数が config にあり、不正な値は今のコード定数へ戻る
2. 効果 2 倍は増幅 +1 で止まり、飲んでいるあいだの再飲は持続を延ばすだけ
3. 高重力のあいだ、落下ダメージに config の倍率が掛かる
4. 広視野の醸造材料がガラス板。店の値段は効果 2 倍 600、与ダメ増 500
5. 単体テスト。ライブシナリオのファイルは書く。このチャットでは実行しない

## 非ゴール

- 種類の増減、醸造の段数、`/shop` で売れないこと
- 与ダメ増の +40%（`DEALT_MULTIPLIER` 1.4）と、ボスへの +20%（1.2）
- 低重力の落下軽減（`safe_fall_distance` +6）
- 視野の倍率 1.4 / 0.6 の既定値を変えること（config に出すだけ）
- Companion 必須フラグ（B-092）
- ステージ、ライブの実行、コミット、`docs/STATUS.md`

## 触るモジュール

レーン固定。`fugu-potions` だけ。

## 変えないもの

- 13 種の id（`amplify` から `fov_narrow`）
- 与ダメ増 +40%（ボスは +20%）
- 低重力の安全落下 +6
- 反対の組み合わせ（低重力と高重力、縮小と拡大、与ダメと被ダメ、食料 2 倍と半分、広視野と狭視野）
- 効果 2 倍・与ダメ増以外の店の値段と、ガラス板以外の醸造材料

## ロックした判断

| 項目 | 判断 |
|------|------|
| 秒数の既定 | amplify / low_gravity / high_gravity は 60 秒。shrink / grow / poop_smell / fov_wide / fov_narrow は 45 秒。dealt_up / taken_up / poop_slip は 30 秒。food_double / food_half は 90 秒。config は秒。0 以下は既定へ戻す |
| 強さの既定 | 今の定数を config の既定にする。与ダメ 1.4 とボス 1.2、被ダメ 1.4、低重力スカラー −0.5、高重力スカラー +0.8、縮小・拡大の scale ±0.5、視野 1.4 と 0.6、滑り 0.04（上限 0.35） |
| 効果 2 倍 | 最初の 1 杯だけ増幅を 1 段上げる。既に 1 段上がっている効果は、再飲で段を増やさない。持続だけ、config の秒数ぶん延ばす。チャットは `効果2倍：時間が延びた` と秒数。`さらに1段` は残さない |
| 高重力の落下 | 高重力中の落下ダメージに `high-gravity-fall-multiplier` を掛ける。既定 1.8（重力スカラー +0.8 と同じ比）。1 未満は既定へ戻す。低重力の式は変えない |
| 広視野の材料 | `ender_eye` を `glass_pane` にする |
| 値段 | amplify の店値段 300→600。dealt_up は 250→500。単位は今どおりコイン |

## 手順

1. `fugu-potions` だけ。プレイヤー DB は触らない
2. `.\gradlew.bat :fugu-potions:test --no-daemon`
3. ライブシナリオのファイルを書く。実行は親。視野の見た目は人が見る（B-092）
4. CLOSED は親

## テスト

- config を空にすると秒数と強さが上の既定
- 効果 2 倍の再飲は増幅段が増えず、終了時刻だけ延びる。文言に「さらに1段」が無い
- 高重力の落下ダメージが 1.8 倍。低重力の安全落下は +6 のまま
- 広視野の材料キーが `glass_pane`。値段が 600 と 500。与ダメ倍率は 1.4

## ライブシナリオ

親が検証で 1 本。このチャットでは実行しない。

1. `/shop` で効果 2 倍が 600、与ダメ増が 500
2. 効果 2 倍を 2 杯。2 杯目のチャットが時間延長で、効果の段が増えない
3. 高重力中に落ちたダメージが、飲んでいないときより大きい（倍率はテスト側で見る）
4. 醸造の広視野がガラス板でできる

視野が実際に広いことは、実クライアントの目視に残す。

## 完了条件

- [x] 強さと秒数が config にある
- [x] 効果 2 倍は 1 段、再飲は時間だけ
- [x] 高重力が落下ダメージを増やす
- [x] 広視野の材料がガラス板。値段 600 と 500。与ダメ +40% は維持
- [x] `:fugu-potions:test` が成功する
- [x] レーン外と STATUS は未変更

## 実装チャットへの依頼文

B-085 は `fugu-potions` だけ。強さと秒数を全部 config へ。効果 2 倍は 1 段で止め、再飲は時間延長。「さらに1段」を直す。高重力の落下は既定 1.8 倍。広視野の材料はガラス板。値段は効果 2 倍 600、与ダメ増 500。与ダメ +40% は変えない。stage もライブ実行もコミットも STATUS も触らない。

## 結果

| 日付 | 判断 | メモ |
|------|------|------|
| 2026-10-18 | 実装中 | 強さ・秒数は `fugu-potions` の `config.yml`。範囲外はコードの既定へ戻す。効果2倍の再飲は `効果2倍：時間が延びた（秒）`。高重力の落下は `high-gravity-fall-multiplier` 既定 1.8。広視野の材料は `glass_pane`。店は効果2倍 600、与ダメ増 500。`:fugu-potions:test` 25 件成功（失敗 0）。ライブは未実行 |
| 2026-10-18 | PASS x2 | `potion-tuning`。店は効果2倍 600.00、与ダメ増 500.00。効果2倍の 2 杯目は段が増えず「時間が延びた」。高重力の 10 ブロック落下は飲まないときより大きい。広視野はガラス板から醸造。視野の見た目は人が見る |
| 2026-10-18 | 目視 | 視野設定 110 では広視野の見た目が無く、30 では狭視野が無かった。原因はクライアントが結果を 30〜110° に止めていたこと。ミルクは元に戻った。「視野の変化」0% でもポーションは掛かった。判断: 30〜110 の止めを外し、倍率は常に掛ける。安全域だけ 1〜179°（110×1.4=154、30×0.6=18）。バニラの「視野の変化」は倍率に掛けない（0 でも消えない。狭視野はデバフなので、この設定では避けられない）。Companion の「FOV演出」オフと「動きを減らす」は残す。ミルクで戻すのも残す |

設定キー（既定）:

- `kinds.<id>.duration-seconds`（amplify / low_gravity / high_gravity 60、shrink / grow / poop_smell / fov_wide / fov_narrow 45、dealt_up / taken_up / poop_slip 30、food_double / food_half 90）
- `tuning.dealt-multiplier` 1.4、`tuning.dealt-boss-multiplier` 1.2、`tuning.taken-multiplier` 1.4
- `tuning.low-gravity-scalar` -0.5、`tuning.high-gravity-scalar` 0.8、`tuning.low-gravity-safe-fall` 6、`tuning.high-gravity-fall-multiplier` 1.8
- `tuning.shrink-scale` -0.5、`tuning.grow-scale` 0.5
- `tuning.fov-wide-multiplier` 1.4、`tuning.fov-narrow-multiplier` 0.6、`tuning.fov-fade-ticks` 10
- `tuning.slip-add` 0.04、`tuning.slip-cap` 0.35
- `tuning.food-double-extra-cap` 8、`tuning.food-double-saturation-multiplier` 2、`tuning.food-half-divisor` 2
- `tuning.grown-width` 0.9、`tuning.grown-height` 2.7
- `tuning.amplify-caps.*`（resistance は 2。speed 4、slowness 3、haste 4、mining_fatigue 2、strength 3、weakness 2、jump_boost 3、regeneration 3、absorption 4、poison 3、hunger 3、luck 3、unluck 3）

テスト: 空の設定と同梱 `config.yml` は上の既定。不正値は既定へ戻る。効果2倍の再飲は `applyAmplify=false` で終了時刻だけ延び、文言に「さらに1段」が無い。落下ダメージは高重力で 1.8 倍、低重力の安全落下は +6 のまま。与ダメは 1.4。広視野は `glass_pane`、値段は 600 と 500。

ライブ（未実行）: `distribution/live-test/scenarios/potion-tuning.mjs`。効果2倍を 2 杯飲むと 2 杯目は段が増えず「時間が延びた」。高重力で 10 ブロック落ちると、飲んでいないときよりダメージが大きい。店の説明が 600.00 / 500.00、醸造はガラス板で広視野。検証サーバーに古い `plugins/FuguPotions/config.yml` があるときは、jar は既存ファイルを上書きしないので、`shop-price` と `brew-ingredient` を新しい既定に合わせてから回す。視野の見た目は人が見る。

文言: `docs/design/POTIONS-COPY.md` の効果2倍かけ直しを「時間が延びた」に合わせた。STATUS は未変更。CLOSED は親。
