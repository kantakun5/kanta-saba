# ハント nikillum 見た目

状態: **CLOSED**（2026-08-27）検証 LIVE。本番見た目は未載せ。

## ゴール

検証 `/hunt start` のボスが **ニッキルム** に見える。大きさは巨大ゾンビ級（Scale 約 5）。4技クリップが攻撃 cue で再生される。

## 非ゴール

- 本番 `26.2 - コピー`（検証で見てから）
- ModelEngine 有料版の導入
- 判定・予告の作り直し（Fugu の4技のまま）
- min-players を 3 に戻す

## ロックした判断

- 見た目エンジンは有料 MEG ではなく **BetterModel**（Paper 26.2 対応、Hangar 3.4.1）
- 正本メッシュは友達の `nikillum (2).bbmodel`（Bedrock）＋テクスチャ
- 当たり判定の土台は今までどおり巨大ゾンビ。本体は hideOption で隠す。モデルを乗せる
- cue とクリップ: `slash`→`のこぶんぶん` / `spinning`→`回転はさきり` / `beam`→`すごいビーム` / `combo`→`すごいビームしたあとのこぶん`
- 戦闘は Fugu のまま
- BetterModel は Paper プラグインなので FuguRpg は API を直接リンクせず、BetterModel の classloader 経由で装着・再生する
- クライアントへはガチャ票パックとは別の nikillum パック（検証 `8166`）を `addResourcePack` する

## 手順

1. ごみ箱から bbmodel を戻し、`distribution/hunt-models/` へ置く
2. BetterModel 3.4.1 を検証 `plugins\` へ。モデルを `plugins/BetterModel/models/` へ
3. FuguRpg が BetterModel を softdepend。スポーンで装着、cue で再生
4. 名前／ボスバーをニッキルムに
5. `:fugu-rpg:test` `:fugu-rpg:jar` → 検証 jar。Paper 再起動（リソースパック配布）

1〜5 実施。`kantatest` が `/hunt start` → `[Hunt] ニッキルムが現れた`。見た目 OK。

## 完了条件

- [x] 検証でボスがニッキルムに見える（巨大）
- [x] 技を出すと対応クリップが動く
- [x] 本番未変更
- [x] プレイヤー DB 未コピー

## 実装チャットへの依頼文

閉じた。次の見た目／モーションは新しい `docs/batches/` を書いてから。
