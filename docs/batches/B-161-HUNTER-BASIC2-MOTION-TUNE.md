# B-161: ハンター「疾風斬り・二段（hunter_basic_2）」体幹・関節モーション調整

- **状態**: `CLOSED PASS`（2026-12-06）
- **ブランチ**: `feat/b161-hunter-basic2-motion`
- **前提**: `B-152`（CLOSED PASS）で刷新した Web 3D Combat Studio V2 での目視確認の結果、`hunter_basic_2`（疾風斬り・二段）の体の動かし方に不自然さがあるとのユーザー指摘を受けたピンポイント改修。
- **ユーザー承認**: A案（左上→右下への鋭い「返し切り下ろし」・`hunter_basic_2` 集中調整）。

## 問題点の整理（改修前 `hunter_basic_2.json`）

1. **前進踏み込み中の胴体の反り返り**: `body` が `F4: rot=[+16, +42, +10]` → `F12〜14: pos=[0, +0.06, +0.29], rot=[-15, -40, -10]` と前進しながら後ろへ `-15°` 反り返り上に浮くため、重心が抜けてのけぞって見えた。
2. **右腕の斬り終わりが背中側へ抜ける**: `rightArm` が `F12〜14: rot=[+42, -48, +54]` で腰の後ろへ入り込み、前方の敵を斬り抜けた残心になっていなかった。
3. **斬り終わりに視線が敵から逸れる**: `body.rot.y (-40°)` と `head.rot.y (-20°)`、さらに `head.rot.x (-13°)` が重なり、右奥・天井方向へ約 60° 視線が逃げていた。
4. **過大な `pos` オフセットによるパーツ分離**: `head.pos.z=+0.18`、`leftLeg.pos.z=+0.27`、`rightLeg.pos.z=-0.11`、`rightArm.pos.z=+0.17` により、Web Studio・Minecraft 双方で頭・腕・脚が胴体から数ピクセル離れて浮いていた。

## 最終調整内容（A案: 左上→右下 返し切り下ろし）

- **変更ファイル（SHA-256 バイト完全一致）**:
  - `distribution/combat-studio/motions/hunter_basic_2.json`
  - `fugu-companion-client/src/main/resources/fugu-companion/motions/hunter_basic_2.json`
  - 共通 SHA-256: `7ADED5D13D07FC19C79255981E0D8C13E3796B369493DE14DCEE1E997172B506`（`FuguCompanion-0.1.6-S9.jar` 内同梱 `META-INF/jars/FuguCompanionClient-0.1.0-S0.jar` とも 3 箇所完全一致）
- **確定ボーン設計**:
  - `totalFrames: 26` / `fps: 60` / `weapon: DIAMOND_SWORD` / `hitboxes`（`F10..14`, hitstop `2F`）/ `trails` / `particles` / `camera` / `sounds` をそのまま維持。
  - **`body`**: ルート移動を `body.pos` のみに集約（`F4: [0, -0.09, -0.04]` → `F12..14: [0, -0.07..-0.08, +0.24..+0.25]`）。`body.rot.x` は全フレーム前傾維持（`+8° → +14° → +16° → +16° → +17° → +9° → +3° → 0°`、後ろ反り返りゼロ）。`rot.y: +22° → +36° → -4° → -26° → -28° → 0°`、`rot.z: -6° → +6°`。
  - **`head`**: 全フレーム `pos=[0, 0, 0]` 固定。`body.rot` に対する逆補正（`F4: [-8, -28, 4]`、`F12..14: [-12..-13, +28..+30, -6]`）で視線を正面の標的へロック。
  - **`rightArm`**: `pos` 各軸 `<= 0.02` に制限。`F0: [-108, 32, -16]` → `F4: [-170, 32, -12]`（顔と両目を隠さず頭上外側から高左へ構え）→ `F8: [-76, -4, -16]`（正面振り抜き）→ `F12..14: [-52..-48, -4..-6, -18..-20]`（前方右下ピタ止め・背中抜けゼロ）→ `F26: [-10, 0, 6]`。
  - **`weapon`**: `F4: [-22, 24, -32]`（頭後方へしっかり溜め）→ `F8: [28, 4, 12]` → `F12..14: [52..54, 8..10, 22..24]`（前方右下へ明確な下向き切り下ろし終端）。
  - **`leftArm` / `rightLeg` / `leftLeg`**: 全フレーム `pos=[0, 0, 0]` 固定で関節分離ゼロ。右前→左前踏み込み切替と左腕カウンターバランスを回転のみで表現。

## 検証・完了結果

- 詳細監査ログ: [docs/audits/2026-12-06-B-161-verification.md](../audits/2026-12-06-B-161-verification.md)
- 証跡スクリーンショット（7枚・`F4 / F8 / F10(VFX) / F12 / F14(残心)`、正面・真横・右肩三人称）: `docs/audits/2026-12-06-B-161-evidence-shots/`
- 単体テスト・JAR (`BOT_HITS=0`)・`verify-studio.mjs`・Visual QA Round 4 (`claude-opus-5-5-high`, `P0=0 / P1=0`)・独立パトロール (`P0=0 / P1=0`) すべて **PASS**。
