# B-260 改番メモ（旧 B-259 → B-260）

- 日時: 2026-12-19 00:30 JST 頃
- 経緯: 本バッチ「ジュークボックス×モブのヘドバン拡張」を B-259 として計画・Dot 監査提出（受付ID `3106fa39fb40e28faeef8eed4d1cafd770b10ed4ff77dee4ef4e2a6058cef05a`）したが、並行して別レーン `ses_d97ed0d35ffe3hL45DPZXl8VE9`（branch `feat/b259-cooking-gathering`、worktree `C:\Users\12100f\.local\share\opencode\worktree\779a04\b259-cooking-gathering`）が先に 2026-12-19 00:05:24 のコミット `883f2559` で `docs/batches/B-259-COOKING-GATHERING-FLOW.md`（状態: `進行中`）を作成して B-259 を使用していた。ユーザー確認のうえ本バッチを **B-260** へ改番した。
- 改番内容: ファイル名・本文中の `B-259` 表記を `B-260` へ統一し、各文書に改番履歴行を追記。内容・数値・要件は旧 B-259 修正版と同一（差分は番号表記と改番履歴行のみ）。
- 旧 B-259 監査履歴: 受付ID `3106fa39fb40e28faeef8eed4d1cafd770b10ed4ff77dee4ef4e2a6058cef05a`、判定「文書修正・独立再読済み / 着工保留」、判定票写し `docs/audits/2026-12-19-B-260-dot-audit-verdict.md`（中身は旧 B-259 時点の原本のまま）。
- 改番後パスと SHA-256:
  - `docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md` : `54C656D14969CB5B10E482346CCA18C3374F237267D86665235F5F546D4A0AD7`
  - `docs/audits/2026-12-18-B-260-jukebox-mob-headbang-design.md` : `991DFF75B67C09CC7480EA93D86B3D5CC39A2EC00DA0173D5542970D8C3C9339`
  - `docs/audits/2026-12-18-jukebox-mob-headbang-current-analysis.md` : `556318D5B357E45ABE1A6E36FD72AF99CB39CD189D277A6E584F55A269A3E392`
- 旧 B-259 修正版 SHA-256（判定票記載）:
  - 計画書 `02EB168D9D3F3CBA29BC05356E15A2BA3C8E9C5A298BA7F43523CC4C3EA42CA8`
  - 設計メモ `4F63F2E8F1047AD0166A2F101313CC0CCBFABDBC1A8F482DC58BE553F55BBAC4`
  - 調査メモ `7D423CBC6B322B8AC0189519553A3BB9D8AEAE943D157EEC2953501EA67C43A9`
- 差分検証（旧 revised → 改番後、`git diff --no-index --numstat`）: 計画書 6 追加/5 削除、設計メモ 5 追加/4 削除、調査メモ 3 追加/2 削除。置換行と改番履歴行の追加のみ。
- 改番版は Dot 監査へ再提出し、独立パトロール 4 体（計画書レビュー）の対象とする。

## 改訂2（パトロール4体指摘反映）後の SHA-256（2026-12-19）

- 経緯: 改番版に対する実装前独立パトロール4体（A/B/C/D）が全員 FAIL（P0=0・P1=14件、重複含む）→ P1 全件と主要 P2/P3 を反映（詳細は `docs/audits/2026-12-19-B-260-patrol-summary.md`）。
- `docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md` : `E0A3DB75C4021550B8DF4C149A71E39E3E5F1497821F0834D792C032C0C41F39`
- `docs/audits/2026-12-18-B-260-jukebox-mob-headbang-design.md` : `6BEBC7228C7CB9E4623C14E867920C4DABBFB6755350227DC3A0A4FD543A5FFB`
- `docs/audits/2026-12-18-jukebox-mob-headbang-current-analysis.md` : `F454EFD8068A1B41E42A52E0A1E498F8F9C55836AD945539F6A97175D2C4612A`
- 判定票写し `docs/audits/2026-12-19-B-260-dot-audit-verdict.md` の先頭に「旧 B-259 時点の写し・現行は B-260」注記を追加（原本は監査フォルダに保全）。

## 改訂3（再パトロール4体 PASS 後の残存 P2/P3 明確化）後の SHA-256（2026-12-19）

- 経緯: 改訂2 に対する実装前再パトロール4体（A2/B2/C2/D2）が全員 `VERDICT: PASS`（P0=0/P1=0、前回 P1 全件解消、残存 P2/P3 のみ）。その残存 P2/P3 を P0/P1 に影響しない明確化として反映（詳細は `docs/audits/2026-12-19-B-260-patrol-recheck-summary.md`）。
- `docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md` : `F988A808E0012F642794649DACDFF6678E7544BD010621E3D27EA5E4A1CC073D`
- `docs/audits/2026-12-18-B-260-jukebox-mob-headbang-design.md` : `054A9B96CDC9B387D08B16D78C0951F20E2C6F5E2ED49929C438B5B88986F7F3`
- `docs/audits/2026-12-18-jukebox-mob-headbang-current-analysis.md` : `F454EFD8068A1B41E42A52E0A1E498F8F9C55836AD945539F6A97175D2C4612A`（改訂2から変更なし）
- Dot 監査へ改訂3を再提出する（改訂2 受付 `cf26bf47…` と改番版受付 `41bf87d1…` は結果未返却）。

## 改訂4（名前付き村人・行商人の凍結対策）後の SHA-256（2026-12-19）

- 経緯: ライブ検証 run1 で名前付き村人のヘドバン不動作（村人 Brain の LookControl 上書き）を確認。ユーザー承認「村人向け追加対策を調査・実装」に基づき、名前付き村人・行商人の一時凍結（`setAI(false)`・`frozenVillagers` 管理・`toCandidate` オーバーロード）を計画書 §2・§3.5・§3.8・§4.5 に追加（調査: `docs/audits/2026-12-19-B-260-villager-headbang-investigation.md`）。無名村人・他モブの AI は変更しない。テイム済みペット緩和は維持。
- `docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md` : `629947D4C7597E02EF776A0BC7A2FCE136DC5EDBC3AA5DEC6EC88086DDE42E00`
- `docs/audits/2026-12-19-B-260-villager-headbang-investigation.md` : `BB1101D2D5529C53166FE3CBCD04B65A91627DD51B289E5C6059C78C5330043B`
- `docs/audits/2026-12-18-B-260-jukebox-mob-headbang-design.md` : `054A9B96CDC9B387D08B16D78C0951F20E2C6F5E2ED49929C438B5B88986F7F3`（変更なし）
- Dot 監査へ改訂4を再提出する（改訂2・3 の結果は未返却）。

## 改訂5（凍結個体への setRotation 直接適用・例外安全・NoAI 検証）後の SHA-256（2026-12-19）

- 経緯: 改訂4 実装（コミット `e2e80934`）の独立パトロールで F1 PASS（P2=1/P3=2）・F2 FAIL（P1=1: NoAI 中は `LookControl.tick()` が動かず `lookAt` が適用されない）。凍結方式は維持し、凍結個体は `setRotation(bodyYaw, clampedPitch)` を直接適用（pitch のみ・`yawOffsetDeg` なし）、通常個体は `lookAt` のまま。例外安全（解放個体別 try/catch・適用ループ/close の try/finally・適用成功後に `appliedThisTick` 登録）、管理下個体の `hasAI()` 再確認、Step 7 NoAI 確認、既知リスク（NoAI 残留・Brain 停止・行商人デスポーン・凍結中プレイヤー NoAI 上書き）を計画書に追記。
- `docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md` : `1A80E23E9B615DBD74CF000880CDB1119EAAB9EAD55A047F484EE39A05339D22`
- `docs/audits/2026-12-19-B-260-villager-headbang-investigation.md` : `673F00F35143D7EED53D34F4B07B1B60F68C3209432C3371F5D4185E9CA958AF`
- `docs/audits/2026-12-18-B-260-jukebox-mob-headbang-design.md` : `054A9B96CDC9B387D08B16D78C0951F20E2C6F5E2ED49929C438B5B88986F7F3`（変更なし）
- Dot 監査へ改訂5を再提出した（受付ID `95c605a29e01a32bc32d41f6ed35e83f3e7c44fa41de494b3c695f548c4492a0`・改訂2〜4 の結果は未返却）。
- 位置づけ: 改訂5 は 2026-12-19 ユーザー承認「村人向け追加対策を調査・実装」の範囲内での実装方式修正（NoAI 中の `lookAt` 無効化に対する `setRotation` 直接適用・例外安全・検証追加）であり、新しい数値・仕様の承認ではない。テイム済みペット緩和維持・数値（hype 0.62・位相 90ms・yaw ±18°・ホップ 0.18 等）は不変。
- 追記（パトロール F5 指摘対応）: Paper 26.2 は `NoAI` タグを true のときだけ NBT に書くため、AI-on 個体への `data get entity ... NoAI` は `Can't get NoAI; tag doesn't exist` を返す。Step 7 の `readNoAIWithReply` はこの文言を false（AI on）として扱い、計画書 §3.8 の「`0b`」は実装上「タグ不在」を指すものとして読み替える（計画書の文言自体は改訂5 提出時点のまま、SHA 変更なし。シナリオ修正はコミット `9ad982b7`）。
