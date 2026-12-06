# B-164: ハンター「疾風斬り・二段（hunter_basic_2）」2連X字「切り返し」モーション刷新

- **状態**: `CLOSED PASS`（2026-12-06）
- **ブランチ**: `feat/b164-hunter-basic2-cross-slash`
- **背景**: `B-161` 後の Web 3D Studio 実プレイバック確認で「右側で縦に振り下ろしているだけに見える」「トレイルが二重になっているのでそこから切り返すモーションがほしい」とのユーザー指摘を受け、案1（28F・2連X字「振り下ろし→即・切り返し」）をユーザー承認のもと実装した。

## 確定仕様（28F 直交 X 字 2 連クロス斬り）

- **変更ファイル（3 点 SHA-256 バイト完全一致・CRLF・UTF-8 BOM なし）**:
  - `distribution/combat-studio/motions/hunter_basic_2.json`
  - `fugu-companion-client/src/main/resources/fugu-companion/motions/hunter_basic_2.json`
  - 共通 SHA-256: `A7957CC4ABCDAE05A6CA4CAC6545162019FD3C49FA20092F5331CC261B7EF3EF`（`FuguCompanion-0.1.6-S9.jar` 内同梱 `META-INF/jars/FuguCompanionClient-0.1.0-S0.jar` とも完全一致）
- **タイムライン構成（`fps: 60`, `totalFrames: 28`, 10 キーフレーム `[0, 4, 7, 9, 12, 15, 18, 20, 24, 28]`）**:
  1. **1振り目（`F0 → F4 → F7 → F9`・順袈裟 右上→左下 `\`）**:
     - `F4`: 高右溜め（`body.rot=[13, -32, 6]`、`rightArm.rot=[-148, -24, -28]`、両目完全露出・剣先 `(-0.78, 2.32, -0.82)`）。
     - `F7 → F9`: 腰を左 `+38°` へ鋭く捻り前傾踏み込み（`body.pos.y=-0.11`, `body.rot.x=+20°`）、剣先を前方左下 `(+1.03, 0.43, 0.21)` まで斜め振り抜き（シアンリボン `slash_ribbon_2` `F5..10`, `tiltDeg: -40`）。
  2. **2振り目切り返し（`F9 → F12 → F15 → F18 → F20`・逆袈裟返し 左上→右下 `/` クロス斬り）**:
     - `F12`: 左腰溜めのまま高左へ素早く巻き上げ（`body.rot=[15, 40, -6]`、剣先 `(+0.64, 2.51, 0.61)`）。
     - `F15`: 腰を左 `+40°` → 右 `-6°` へ一気に捻り返し、胸中央を左上→右下 `/` に斜め突破（1振り目 `\` と交差する X 字切り返し、ミント三日月＋武器リボン `slash_arc_2` `F12..19`, `tiltDeg: +42`）。
     - `F18〜F20`: 前傾 `+18°`・右捻り `-30°〜-32°` のまま、手元・剣先を前方右下（`tip=(-1.20, 0.51, 1.20)`, `tipRelZ=+0.91`）へピタ止め残心（次段 `hunter_basic_3` へも自然に接続）。
  3. **戻し（`F20 → F24 → F28`）**: 残心から待機構えへ滑らかに復帰。
- **絶対制約（全検証通過）**:
  - `body.rot.x >= 0`（全フレーム前傾維持・反り返りゼロ）。
  - `rightArm.rot.x < 0`（全フレーム前方維持・背中抜けゼロ）。
  - `leftArm.rot.z > 0`（全フレーム左外側へ自然に逃がし、胴前被りゼロ）。
  - `head` / `leftArm` / `rightLeg` / `leftLeg` の `pos` 全フレーム `[0, 0, 0]`、`rightArm.pos` 各軸 `<= 0.02`。
  - `head.rot` の体幹逆補正で全フレーム視線正面ロック。
- **VFX・ヒットボックス・サウンド同期**:
  - `trails` (2): `slash_ribbon_2`（`F5..10`, `ribbon`, `tiltDeg: -40`, シアン `#06B6D4`）＋ `slash_arc_2`（`F12..19`, `crescent`, `tiltDeg: +42`, ミント `#2DD4BF`）の直交 2 連 X 字同期。
  - `particles` (4): 小粒化（`size: 0.06〜0.065`）・足元砂煙を脚裏配置（`offset.z=-0.15`）で手元・柄の視認性を確保。
  - `hitboxes` (2): 1撃目 `slash_hit_2a` (`F7..9`, `hitstopFrames: 1`) ＋ 2撃目切り返し `slash_hit_2` (`F14..17`, `hitstopFrames: 2`)。
  - `sounds` (3): 1撃目スイング (`F6`, pitch `1.22`) ＋ 2撃目切り返しスイング (`F13`, pitch `1.48`) ＋ 切り返しヒット (`F16`, pitch `1.50`)。

## 検証・完了結果

- 詳細監査ログ: [docs/audits/2026-12-06-B-164-verification.md](../audits/2026-12-06-B-164-verification.md)
- 証跡スクリーンショット（8枚）: `docs/audits/2026-12-06-B-164-evidence-shots/`
- 単体テスト・JAR (`BOT_HITS=0`)・`verify-studio.mjs`・Visual QA Round 3 (`claude-opus-5-5-high`, `P0=0 / P1=0`)・独立パトロール (`P0=0 / P1=0`) すべて **PASS**。
