# B-302 Visual QA — 既定 OFF 実クライアント（`minion-overhaul-ui`）

- 実施: 2026-12-20 / 画像入力モデル `gemini-4-neon-high`（agy・Read-Only）による目視確認
- 対象画像:
  - `real-client-default-off-run1/01-minionsell-default-off.png`
  - `real-client-default-off-run1/02-minionsell-forged-token-rejected.png`
  - `real-client-default-off-run2/01-minionsell-default-off.png`
  - `real-client-default-off-run2/02-minionsell-forged-token-rejected.png`
- 判定: **PASS（注記あり）**

## 確認結果
- `/menu` 右ペインに「ミニオン自動売却」パネル、ヘッダーバッジ「自動売却 OFF」。
- メトリクス 4 枚: 自動売却 `OFF` / 本日の売却額 `0.00 ふぐコイン` / 日次上限 `無制限` / 買取レート `80%`（レガシー既定 OFF 形状）。
- 可視セクションは「設定と本日の状況」のみ。下部アクションは「自動売却をON」「自動売却をOFF（非活性）」「今すぐ実行 (OP)」の 3 ボタンのみで、`up_/sl_/mt_/cl_` トークン操作は見えない。
- 2 枚目: 右ペイン上部の琥珀色枠ノーティスに「新規操作は現在無効です」が明瞭に判読可能。
- run1 と run2 は表示内容・数値・文言・レイアウト・スクロールバー比率まで同等。
- 日本語の文字化け・重なり・コントラスト不足なし。`/menu` 準拠のダークスレート基調（非ネオン）から逸脱なし。

## 注記（画像から未確認の事項）
- 右ペインはスクロール領域で、初期表示では下部 15〜20%（2 枚目は約 30%）が画面外。そのため「実行間隔 5分ごと」の行と「スクロール域外に新規トークン操作が存在しないこと」は画像単体では未確認。
  - 補完証拠: シナリオが API ビューで `実行間隔 = 5分ごと`・トークン操作 0 件・セクション 1 件を assert して PASS（`report.json` の `panelSummary`）。また実クライアント有効化 UI 実行時に別途スクリーンショットで確認する。
- ヘッダー副題「リンクチェスト内の自動回...」は既存 Hub の横幅制約による末尾省略（重なり・文字化けではない）。2 枚目はノーティス挿入により「本日の残り上限」行上端がスクロール枠でクリップされるが、スクロール領域の通常挙動。
