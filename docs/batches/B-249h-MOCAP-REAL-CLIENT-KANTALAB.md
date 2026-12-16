# Batch B-249h: 全6職モーション刷新の実機アニメーション撮影＆KantaLab ショーケース反映

- **Status**: `IN_PROGRESS`
- **Date**: 2026-12-15
- **Branch / Worktree**: `feat/b249h-kantalab-mocap-reel` (`C:\Users\12100f\.local\share\opencode\worktree\779a04\b249h-kantalab-mocap-reel`)
- **Modules**: `fugu-companion-fabric` (`src/clientBot` 専用・本番 JAR 不混入), `docs` (`docs/audits/`, `docs/batches/`), 外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab）
  - 本番 `26.2 - コピー` / `pins.json` / `slot-1` 非接触。ゲーム本体 Java・モーション JSON は変更しない。

## 1. ゴール / 非ゴール
- **ゴール**:
  - 実 Minecraft 26.2 クライアント（FuguCompanion 導入・`slot-3`）で、B-249 シリーズで刷新した 6 職 95 技のうち **代表 3 職のコンボアニメーション**を追加撮影する（KantaLab 既存の B-241 実機アニメ 3 本＝戦士・メイジ・プリーストと合わせ、全 6 職の実機アニメが揃う）。
    1. **アサシン 3 連コンボ**（`assassin_basic_1/2/3`・二刀短剣・紫オーラ）
    2. **ネクロマンサー 3 連コンボ**（`necromancer_basic_1/2/3`・大鎌・魂魄オーラ）
    3. **ハンター 3 連コンボ**（`hunter_basic_1/2/3`・剣＋オフハンド・職オーラ）
  - `CombatB241BotScenario` に **オプトイン撮影モード `FUGU_BOT_B249_ANIM=1` / `-Dfugu.bot.b249Anim=true`** を追加し、20fps の OpenGL 連写フレームから **ループ Animated WebP 3 本**（RFC 9649 VP8X `ANIM`、`ffmpeg libwebp_anim`）を生成する。通常モード（フラグ未指定）の既存 `combat-b241` 12 ステップは完全非破壊。
  - 生成した 3 本＋代表静止画を `docs/audits/2026-12-15-B-249h-evidence-shots/` に保存し、独立マルチモーダル Visual QA（`gemini-4-neon`, `read_only`）でモーション連続性・武器/防具/VFX/HUD 破綻ゼロを確認する。
  - KantaLab（`C:\Users\12100f\Desktop\Platform\services\mc-live-hub` / `https://knt5.com/progress/`）の公開カタログへ **B-249 実機モーション刷新ショーケース**を最上位追加し、3 本の Animated WebP＋代表静止画・`/class`・`/js1`・`/js2`・`/jobskill` 導線・AI 検索同義語を反映する。公開文面に内部語（B-249・`fugu-*`・Companion・Mixin・`fugubot`・パス・ポート・モデル名）を出さない。
- **非ゴール**:
  - 本番サーバー・`pins.json`・`slot-1`・ローカル `%APPDATA%\.minecraft\mods` への配備。
  - ゲーム本体の Java/モーション JSON/リソースパック変更（ClientBot 専用コードのみ）。
  - B-241 既存アニメーション 3 本の置換（KantaLab では既存カードと併存させる）。

## 2. 撮影・反映設計
- **ClientBot 撮影モード**:
  - `CombatB241BotScenario` の Phase C（照準コンボ）後、`FUGU_BOT_B249_ANIM=1` のときだけ新規 Phase 群（アサシン→ネクロマンサー→ハンター）へ分岐。通常時は既存のメイジ→プリースト→クリーンアップ経路を完全維持。
  - 各ジョブは `combat class <job>`＋武器付替え＋訓練用かかし前への配置後、3 連打（左クリック 3 回）を撮影。Visual QA のループ境界対策として、1 クリップ **Assassin 76 / Necromancer 84 / Hunter 76 フレーム**（20fps・冒頭 16〜18F アイドル＋末尾 37〜41F 戻り）を `anim-assassin-combo/`, `anim-necromancer-combo/`, `anim-hunter-combo/` へ連番 PNG 保存。
  - 防具・スキン・マント・オフハンドは不変。撮影設定は `VfxDensity.CLEAN`、三人称背面カメラ、既存の戦闘 HUD を利用。
  - 終了時は既存クリーンアップ経路で Hunter・life mode・HUD 設定・訓練用かかし・武器を復元し、`properties`/`ops.json` SHA-256 完全復元を確認。
- **Animated WebP 生成**:
  - `C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe` の `libwebp_anim` を使用。`-framerate 20 -vf scale=960:-2:flags=lanczos -loop 0 -q:v 78` 相当で 3 本生成。
  - 各ファイルは `VP8X` の `ANIM` ビットを検証し、ループ再生・先頭/末尾の姿勢連続性を確認。
- **KantaLab 反映**:
  - `catalog/collector.py` に新規 curated batch `B-249h`（feature id は公開向けの `feat-six-job-mocap-motion-reel` 等）を追加し、`_CURATED_BATCH_DATES`・`_CURATED_BATCH_COMMANDS`・`_CURATED_BATCH_SHOT_SPECS`（3 WebP＋代表静止画）を登録。
  - 公開文面は「全6職の戦闘モーションをプロのモーションキャプチャ品質へ刷新。アサシン・ネクロマンサー・ハンターの3連コンボを実機アニメーションで公開」等、一般プレイヤー向け日本語。内部語・開発記号・パス・モデル名は禁止（`sanitizer.py` 全ゲート）。
  - 3D アニメーション一覧 API（`/api/lab/animations*`）は既存の 108 クリップ読込のまま最新モーション JSON を配信する（必要なら `new_count` の判定が最新 12 技を示すことを確認）。
  - 変更後 `node --check lab.js` / `mc-live-hub` pytest 全実行 / 独立 Read-Only パトロール / `:8002` のみ安全単独再起動 / 公開メディア HTTP 200 / Chromium Desktop・Mobile E2E / 独立 Visual QA を実施。

## 3. ハードゲート
1. **通常回帰**: `combat-b241`（撮影フラグ未指定）が既存 12 ステップ PASS・`screenshots=11`・`fuguErrors=0` のまま。
2. **撮影ラン**: `FUGU_BOT_B249_ANIM=1` で `reportPass=true`・`fuguErrors=0`・3 ジョブのフレーム一式生成・`pendingAnimWrites=0` で終了。
3. **生成物**: 3 WebP が `VP8X ANIM=true`・20fps・960px 幅・ループ・**各 2 MiB 以下**（実測 1.50〜1.69 MiB、B-241 先例 1.18〜1.78 MiB の範囲内）。代表静止画 3 枚以上（1280×720 PNG）。
4. **Visual QA**: 3 WebP のキーフレーム（各 4 枚程度）を独立マルチモーダルで確認し `P0=0 / P1=0`。
5. **KantaLab**: `node --check`・pytest 全 PASS・独立コードパトロール `P0=0/P1=0`・`:8002` のみ再起動（他 Platform PID 不変）・公開 `https://knt5.com/progress/` の新カード/3 メディア 200・Chromium E2E（Desktop/Mobile）エラー 0・横溢れ 0・壊れ画像 0。
6. **安全**: 本番 `26.2 - コピー`・`pins.json`・`slot-1`・ゲーム本体 Java/JSON 非接触。`__pycache__`/`*.pyc` 0（作業終了時）。

## 4. 完了条件
- 実機アニメ 3 本＋静止画、撮影検証記録、KantaLab 公開反映、独立パトロール・Visual QA・E2E 全 PASS。
- 本計画書を `CLOSED` 化し、検証記録 `docs/audits/2026-12-15-B-249h-kantalab-verification.md` を作成する。
- ゲームリポジトリの変更（ClientBot 撮影モード・計画書・検証記録・証跡）は `main` へ安全統合し、worktree を片付ける。KantaLab は外部ディレクトリのため直接反映・再起動・公開確認を行う。

## 5. 実装メモ（ClientBot 撮影モード・2026-12-15）
- `CombatB241BotScenario`（`src/clientBot` 専用のみ）にオプトイン撮影モード `FUGU_BOT_B249_ANIM=1` / `-Dfugu.bot.b249Anim=true` を追加（Status は `IN_PROGRESS` のまま）。Phase C 完了後の分岐でのみ有効で、b249 指定時は既存 mage→priest 経路へ進まず、Assassin → Necromancer → Hunter → 既存 `ANIM_FLUSH` → 既存 cleanup の順に進む。未指定時は既存 `combat-b241` フロー完全維持、既存 `FUGU_BOT_B241_ANIM` モードも不変（両方指定時は b249 を優先）。
- 新 Phase: `ANIM_ASSASSIN_COMBO_SETUP/CAPTURE`（76 フレーム・攻撃 frame 16/25/34・`anim-assassin-combo/`・`anim_assassin_combo`）、`ANIM_NECROMANCER_COMBO_SETUP/CAPTURE`（84 フレーム・攻撃 frame 18/32/46・`anim-necromancer-combo/`・`anim_necromancer_combo`）、`ANIM_HUNTER_COMBO_SETUP/CAPTURE`（76 フレーム・攻撃 frame 16/25/34・`anim-hunter-combo/`・`anim_hunter_combo`）。各 detail にフレーム数を記録。Visual QA P1（冒頭の前職 VFX 残留・ループ境界の姿勢飛び）を受け、先頭アイドル＋末尾の戻りフレームを確保した。
- 各撮影前のウォームアップ: 位置合わせ・職切替・武器装備完了後、最低 45 tick 待機し、`localVfx(client)==null`・ヒットフラッシュ/ポップアップ/照準マーカー残存なし・かかし存在を確認してから capture 開始（残存時は延長し、120 tick 超＝実装 121 tick 目で診断付き FAIL）。待機中は毎 tick チャット/トーストをクリアし、三人称背面・スロット 0・照準を維持。開始直前にも同設定とクリアを再実行。
- ハードタイムアウトは b249 モード時 360 秒（`B249_ANIM_HARD_TIMEOUT_MS`）。撮影実行例: `$env:FUGU_BOT_B249_ANIM='1'` を付けたうえで既存の実クライアント検証導線（`slot-3`）を実行する（実機撮影自体は指揮官担当）。
- 各ジョブは既存 `ensureJobCombatAndWeapon` で切替（Assassin=`diamond_sword`、Necromancer=`netherite_hoe`、Hunter=`diamond_sword`）、ジョブ完了時 `resetTransitionFlags()` で `sentJobSwitchCmd`/`sentAnimTpCmd`/`sentAnimSoulsCmd` 等をリセットして連続切替可能。位置合わせは既存 `prepareAnimPositionAndSkillReady` から位置合わせ部分を `prepareAnimPosition` として共通化（B-241 経路の挙動は不変）し、かかし前 2.30m・三人称背面・`VfxDensity.CLEAN`・HUD（reticle/telegraph/popup/aura）・`elite souls` を各ジョブで再適用。撮影中は `pendingAnimWrites >= 12` で待機し既存 `captureAnimFrame` を使用、攻撃は `client.gameMode.attack`＋`swing`。
- 検証: `:fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:compileJava` BUILD SUCCESSFUL、`:fugu-companion-fabric:test` BUILD SUCCESSFUL。
