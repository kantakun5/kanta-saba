# ハント 4技を本番 jar に揃える

状態: **CLOSED**（2026-08-22）

## ゴール

本番 `26.2 - コピー` の `FuguRpg.jar` を、検証と同じ **nikillum 4技** にする。

## 非ゴール

- ソース変更、再ビルド
- フル `stage-prod-26.2.ps1`
- プレイヤー DB / `bags.yml` / `lifetime-xp.yml` / `hunt-state.yml` のコピー
- `min-players` を 3 に戻す
- MEG / Mythic 見た目

## ロックした判断

- 正本 jar は検証 `Desktop\26.2\plugins\FuguRpg.jar`（4技、177739、21:29）
- 本番へ **jar だけ** 手動コピー
- 反映は Paper フル再起動

## 手順

1. 検証 jar が 4技（`SLASH` `SPIN` `BEAM` `COMBO`）であることを再確認
2. 本番 Paper が動いていれば止める（jar ロック回避）
3. 検証の `FuguRpg.jar` を本番 `plugins\FuguRpg.jar` へ上書き
4. サイズが検証と一致することを確認
5. 止まっていた本番だけ再起動（もともと止まっていれば起動しない）

## 完了条件

- [x] 本番 jar サイズ・中身が検証の 4技と一致（177739、`spinning` あり、`overhead`/`finale` なし）
- [x] プレイヤーデータ未コピー
- [x] STATUS / この計画書を CLOSED

本番 Paper は止まっていた（25565 未 listen）。次の `start.bat` で 4技が乗る。

## 実装チャットへの依頼文

`docs/batches/HUNT-4-PROD-JAR.md` をやれ。
