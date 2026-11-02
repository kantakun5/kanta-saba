# B-105 — 「実装が浅い」箇所の総ざらい

状態: **調査完了・P0修正済み**（2026-10-25）  
親: B-100 の後。B-100 は CLOSED。本番配備（B-092）は OK 待ちのまま触らない。  
P0の修正: [B-106](B-106-P0-FIXES.md)。残りは P1/P2。

## 目的

「動いているように見えるが、実装が浅い・仮・抜けている」箇所を、モジュール横断で見つける。  
B-100 の棚卸しは安全性・保存・設定ズレが中心だった。今回は **機能の深さ** を見る。

## 見る観点

- コマンド/GUI はあるが、実処理が固定値・スタブ・「あとで」になっている
- 設定キーはあるが読まれていない、docs と実際の挙動が違う
- 永続化されない、再起動で戻る、失敗時に黙って成功扱い
- テストが「例外が出ない」だけ、クリティカル経路のテストがない
- TODO/FIXME/空catch/`UnsupportedOperationException`/`return null`/`assertTrue(true)`
- ハードコードされた ID・金額・座標・バージョン・メッセージ
- 実クライアントでしか確認できないのに、証拠が古い/無い
- 「名前だけ」の連携（例: Discord の機能名だけ、Companion のチャネルだけ）

## サブエージェント分担

| グループ | 対象 |
|----------|------|
| A. 基盤・経済 | `fugu-core-*`, `fugu-contracts`, `fugu-controller`, `identity`, `audit`, `preflight`, `vault`, `rewards`, `holdings`, `jobs`, `minion`, `server-shop`, `sign-shop` |
| B. RPG・コンテンツ | `fugu-rpg`, `enchant`, `mob`, `potions`, `crafting`, `soundboard`, `player-ux`, `command-hub` |
| C. Discord・メディア | `fugu-discord-hub`, `media-bridge`, `media-gateway`, `companion-*`, `proposal-*`, `economy-proposal-worker` |
| D. ガチャ・取引 | `fugu-gacha`, `auction`, `trade`, `bags`, `market`, `villager` |
| E. 運用・テスト・docs | `test-harness`, `distribution/scripts`, `live-test`, docs vs code |
| F. 横断スキャン | TODO/スタブ/空catch/固定値/未使用設定/「名前だけ」 |

## 出力

各グループ: 重要度 P0/P1/P2、file:line、何が浅いか、影響、工数 小/中/大、今直す/別バッチ/不要。  
最後に「今すぐ直す3件」。日本語。秘密は読まない・出さない。本番は触らない。

## 完了条件

- [x] 6グループの findings を1枚に集約
- [x] 「明らかに浅い」上位をユーザーに提示
- [x] 今直すものを別バッチに分ける（B-106 でP0修正済み。B-107以降は未着手）
- [x] 本番、playit、秘密、プレイヤーDBを触っていない
