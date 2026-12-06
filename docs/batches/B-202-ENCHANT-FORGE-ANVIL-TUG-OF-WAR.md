# B-202: エンチャント鍛造（Enchant Forge）— 金床カンカン 3D モーション × AION 2 風 1 本綱引きバー

- **Status**: CLOSED
- **Date**: 2026-12-06〜2026-12-07
- **Branch**: `feat/b202-enchant-forge`
- **Worktree**: `C:\fugu-wt\wt-b202-enchant-forge`
- **Modules**: `fugu-core-api`, `fugu-enchant-bridge`, `fugu-companion-client`, `fugu-companion-fabric`

## 1. 確定ユーザー仕様

- **入口・方式**: ワールドに設置した実物の金床（`ANVIL` / `CHIPPED_ANVIL` / `DAMAGED_ANVIL`）を **`Shift + 右クリック`** して起動（通常右クリックのバニラ金床は完全維持）。保険トグルなしのガチンコ勝負。
- **対象機能**: 素材アイテム（ガチャ土・棒・不要装備・エンチャント本など任意）→ ベース装備（武器・防具・ツール等）への **直接移植** および **同種エンチャントの減衰合成（上限 Lv2048）**。本への抽出・B-160 付加効果移植は今回見送り（将来タブ拡張可能な設計）。
- **移植・選択・排他・呪い**:
  - 任意エンチャ移植 OK（2-A）。複数エンチャント同時選択 OK（**2 個目以降 1 個につき成功率 -8%**）。
  - 攻撃系・保護系などの排他共存 OK。ただし **幸運（`fortune`）＋シルクタッチ（`silk_touch`）のみ排他**。
  - **呪い混入スリル**: 素材に束縛・消滅の呪いがあると、結果に応じてベース装備へ混入するリスクあり（大成功 0% / 成功 20% / 失敗 40% / 大失敗 65%、鍛冶スキルで最大半減、画面に事前赤警告）。
- **レベル伸び幅（緩めハイリターン）**:
  - 同種合体: 通常 `min(2048, max + max(1, floor(min * 0.50)))` ／ 大成功 `min(2048, max + max(1, floor(min * 0.75)))`。
  - 新規移植: 通常 `min(2048, matLv)` ／ 大成功 `min(2048, max(matLv + 1, ceil(matLv * 1.10)))`。
- **成功率・4 段階結果・ペナルティ**:
  - 基礎成功率（選択中の最大予想 Lv）: `1〜10: 95%` / `11〜50: 85%` / `51〜255: 70%` / `256〜512: 55%` / `513〜1024: 40%` / `1025〜2048: 25%`。
  - 最終成功率: `clamp(5%, 98%, 基礎 - 8% * (選択数 - 1) + 鍛冶補正)`。
  - **大成功**（成功内 `10%` + 鍛冶最大 `+15%` = 最大 `25%`）: 上振れ合成＋呪い混入 0%＋黄金柱演出。
  - **成功**: 通常合成。
  - **通常失敗**: 素材 1 個＋コイン＋XP 消費 ＋ **ベース装備耐久 `-25%`**（最低耐久 1 残し・破壊なし・Lv 維持）。
  - **大失敗**（失敗内 `15%` - 鍛冶最大 `-8%` = 最小 `7%`）: 通常失敗に加え、**対象エンチャント Lv `-10%`**（最低 1 減少・Lv1 下限・装備ロストなし）。
- **高 Lv レア感重視コスト（100% SINK）**:
  - 単体コイン（主要単位）: `round(500 + lv * 18 + lv^1.35 * 1.4)`（Lv10≈711C / Lv50≈1,676C / Lv100≈3,002C / Lv255≈7,573C / Lv500≈15,664C / Lv1000≈34,214C / Lv2048≈78,851C）。複数選択時は合算。
  - 必要 XP: `5〜35 Lv`（目標 Lv 帯別）。
- **将来生活スキル「鍛冶」連動 SPI**:
  - `fugu-core-api` に `dev.fugu.api.skill.SmithingSkillService` を新設し、鍛冶 Lv 参照（成功率最大 `+30%`・大成功最大 `+15%`・大失敗軽減最大 `-8%`・呪い耐性最大 50%）と、成功・失敗双方の鍛造試行イベント通知を提供。
- **演出・UI（純粋観戦型・逆転演出あり・約 3.8 秒）**:
  - **Companion UI**: `MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠 `442×256` 2 コンテナ石造り＋鍛冶木目画面（非ネオン・1.0x 日本語・WCAG AA ≥ 4.5:1・Mojang 紫ツールチップ）。中央から左右（崩壊 ↔ 成功）へ押し合う **AION 2 風 1 本綱引きバー**＋5 打タイムライン＋逆転フェイクアウト演出＋`SPACE` スキップ＋`F9` 低モーション準拠。
  - **ワールド 3D 演出**: 金床直上に非永続 `ItemDisplay`（ベース＆素材が浮遊回転・白熱）＋頭上 `TextDisplay` ミニ綱引きバー＋火花粒子＋ピッチ上昇金床音＋プレイヤー本人が 3D 鍛冶ハンマーを振る **独立 Mixin 3D カンカンモーション**（周囲の全プレイヤーにも同期表示）。
  - **非 Mod 互換**: `companion-required: false` 維持。未導入プレイヤーおよび `/forge classic` へ 54 枠純正石風チェスト GUI を提供。

## 2. ワイヤープロトコル

- **`fugu:forge_s2c` (`FFG1` v1, max 128 KiB)**: 鍛造画面スナップショット（所持品・選択スロット・エンチャ選択表・確率/費用プレビュー・鍛造シーケンス＆綱引き 5 打タイムライン・結果）。
- **`fugu:forge_c2s` (`FFA1` v1, max 4 KiB)**: ベース/素材選択、エンチャトグル、鍛造開始（`termsFingerprint` 照合）、リセット、`classic` 切替、閉じる。
- **`fugu:forge_motion_s2c` (`FFM1` v1, max 1 KiB)**: 半径 32m ブロードキャスト用の 3D カンカン鍛冶モーション同期。

## 3. 安全・経済不変条件

1. `fugu:gacha_prize` はベース・素材いずれかに存在すれば必ず結果装備へ継承（転売ループ封鎖）。
2. `fugu:enchant_true_*`（Lv256〜2048）・`unbreaking_base_max`・B-160 クラフト付加効果＆`affix_rerolls`・非破壊 Lore を完全保持。
3. `fugu_raid:*`・`fugu:bag_instance` はベース／素材ともに投入拒否。スタック素材は 1 個のみ消費。
4. 100% SINK（`CurrencyService.postSinkChargeAsync`）、課金前後の厳密アイテムスナップショット照合＆異常/停止時全額自動返金。
5. 鍛造演出中 3.8 秒間は対象スロット移動ロック・金床 1 人排他＆破壊保護・結果サーバー確定済み（切断時即適用でリセマラ・ロスト・複製ゼロ）。全 `ItemDisplay`/`TextDisplay` は非永続かつ終了/切断/`onDisable` 時に 100% 清掃。
6. 他レーン競合極小化：`fugu-companion-client` は既存ファイル変更 0、`fugu-companion-fabric` は登録数行＋独立 Mixin（`ForgeAvatarRendererMixin`/`ForgePlayerModelMixin`）のみ。

## 4. 検証ゲート

1. 4 モジュール単体テスト全 PASS（`fugu-core-api`, `fugu-enchant-bridge`, `fugu-companion-client`, `fugu-companion-fabric`）。
2. `FuguCompanion-0.1.6-S9.jar` で `BOT_HITS=0` / `JIJ_BOT_HITS=0`、`:fugu-companion-fabric:compileClientBotJava` PASS。
3. 独立 Read-Only コードパトロール（Server + Client）`P0=0, P1=0`。
4. 隔離検証スロットにて 2-Bot ライブテスト 2 回連続 PASS（`fuguVia=0`）＋実クライアント OpenGL `b202-forge-ui` 2 回連続 PASS（6 カット、`fuguErrors=0`、`properties/ops match=True`）。
5. 独立マルチモーダル Visual QA 全 6 カット PASS（`P0=0, P1=0`・切れ/重なり/ネオン/豆腐ゼロ・3D ハンマー＆金床演出実写確認）。

## 5. 完了サマリ・証跡

- **単体テスト（`--rerun-tasks`）**: **605/605 PASS**（`fugu-companion-client` 304 / `fugu-enchant-bridge` 159 / `fugu-companion-fabric` 142、Fail/Error/Skip 0、`compileClientBotJava` PASS、`BOT_HITS=0` / `JIJ_BOT_HITS=0`）。
- **コードパトロール（Read-Only）**: Server R3 **PASS（P0=0 / P1=0 / P2=1）**、Client R2 **PASS（P0=0 / P1=0 / P2=4）**＋最終差分マイクロチェック **GO（P0=0 / P1=0 / P2=2）** → [2026-12-06-B-202-patrol.md](../audits/2026-12-06-B-202-patrol.md)
- **2-Bot ライブ検証（`b202-enchant-forge`）**: 最終ビルドにて **2 回連続 PASS**（`steps=4/4`、100% SINK `-645.00C` 厳密一致、`fuguVia=0`、`properties/ops match=True`、`viaJarsRemoved=True`）→ [2026-12-06-B-202-verification.md](../audits/2026-12-06-B-202-verification.md)
- **実クライアント OpenGL 検証（`b202-forge-ui`）**: 最終ビルドにて **2 回連続 PASS**（`reportPass=True`、11/11 steps、6 カット、`fuguErrors=0`、`properties/ops match=True`）。
- **独立マルチモーダル Visual QA（Round 4, `morph/morph-kimik31`）**: **6/6 GO（`P0=0 / P1=0 / P2=0`）** → [2026-12-06-B-202-visual-qa.md](../audits/2026-12-06-B-202-visual-qa.md) / 証跡スクショ `docs/audits/2026-12-06-B-202-evidence-shots/`
