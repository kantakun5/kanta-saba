# Refero Styles 導入

状態: **CLOSED**（2026-08-31）

## ゴール

Refero Styles を Cursor / knt5.com 案内サイトに入れる。パスは **両方**（DESIGN.md を正本、MCP + Skill で検索できるようにする）。

## 非ゴール

- 案内サイトの HTML / CSS の見た目変更
- Refero Pro の課金代行
- Linear のブランド・ロゴの複製
- 本番 Paper / プレイヤー DB

## ロックした判断

- パスは両方。見た目の正本は `distribution/patchnotes-site/DESIGN.md`
- 一次参照は Refero の Linear スタイル（暗い精密 UI。いまの案内サイトと同系統）
- MCP はトークンなし（OAuth）。ライブ検索は Pro 加入後
- Skill はプロジェクトの `.cursor/skills/refero-design/`

## 手順

1. `DESIGN.md` を案内サイトへ置く（参照ロック。実装は別バッチ） — 済
2. `.cursor/mcp.json` に `https://api.refero.design/mcp` — 済
3. `refero-design` Skill を `.cursor/skills/` へコピー — 済
4. STATUS の「いまここ」をこの計画書へ向ける — 済、閉じたらハント FX に戻す

## 完了条件

- [x] パスが両方で固定されている
- [x] `distribution/patchnotes-site/DESIGN.md` がある
- [x] `.cursor/mcp.json` と `.cursor/skills/refero-design/SKILL.md` がある
- [x] CSS 未変更
- [x] プレイヤー DB 未コピー

## 実装チャットへの依頼文

`docs/batches/REFERO-STYLES.md` は CLOSED。見た目適用は別バッチ。
