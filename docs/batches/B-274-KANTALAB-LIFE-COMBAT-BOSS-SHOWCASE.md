# Batch B-274: 生活職・戦闘職・ボス最新版の実機アニメーション＆実機スクショ KantaLab 統合ショーケース

- **状態**: `CLOSED PASS`（2026-12-19 検証・独立パトロール4体 P0/P1=0・Visual QA・`main` 統合 `b022e781`・公開最終確認完了。詳細は [検証記録](../audits/2026-12-19-B-274-kantalab-verification.md)）
- **作成日**: 2026-12-19
- **ユーザー依頼（2026-12-19）**: 「生活職、戦闘職、ボス周りの最新版を実機アニメーションと実機スクショを組み合わせてカンタラボに反映。メイン統合が可能ならしよう。かなりたくさんあると思うけどしっかり見れるようにしておいてほしい」
- **関連**: [B-245c-LIFE-UI-HUD-WAVE3](./B-245c-LIFE-UI-HUD-WAVE3.md) / [B-245c-VISUAL-SHOWCASE](./B-245c-VISUAL-SHOWCASE.md) / [B-241-COMBAT-VISUAL-OVERHAUL](./B-241-COMBAT-VISUAL-OVERHAUL.md) / [B-249h-MOCAP-REAL-CLIENT-KANTALAB](./B-249h-MOCAP-REAL-CLIENT-KANTALAB.md) / [B-209-ASHVALD-BOSS](./B-209-ASHVALD-BOSS.md) / [B-230-RAID-HARDENING-AND-CORE-BUGFIXES](./B-230-RAID-HARDENING-AND-CORE-BUGFIXES.md) / [B-197-BOSS-AAA-MOTIONS-VFX-AND-RED-AOE](./B-197-BOSS-AAA-MOTIONS-VFX-AND-RED-AOE.md)
- **担当モジュール**: `docs`（計画・監査・E2E 証跡）／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab 実装・テスト）
- **作業ブランチ / worktree**: `feat/b274-kantalab-life-combat-boss-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b274-kantalab-life-combat-boss-showcase`（起点 `main` `b58228c0`）
- **保護境界**: 本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。ゲーム本体・リソースパック・検証スロットは変更しない（既存の実機 OpenGL 検証済みメディアを読み取り専用で利用）。

---

## 1. ゴール / 非ゴール

### ゴール
1. KantaLab の公開フィード最上位に、**生活職・戦闘職・ボス周りの最新版**をそれぞれ一望できる 3 つの大型ショーケースカードを追加する。
   - **生活職**: 実機 Animated WebP 3 本＋実機スクリーンショット 14 枚（計 17 点）
   - **戦闘職（全6職）**: 実機 Animated WebP 6 本＋実機スクリーンショット 9 枚（計 15 点）
   - **ボス周り（覇王アシュヴァルド＋レイド/ハント強敵）**: 実機 Animated WebP 9 本＋実機スクリーンショット 11 枚（計 20 点）
2. 1 カードに多数のメディアをまとめて登録し、**カードの全N点バッジ・詳細ドロワー内サムネイル一覧・ライトボックス（全件を前後移動）・「その他のモーション・動画」一覧**のすべてで、全メディアが実際に閲覧できる状態にする。「かなりたくさんある」メディアを 6 点上限で切り捨てない（curated specs の任意件数対応を利用）。
3. 既存 KantaLab 機能・既存メディア・既存検索ランキング・他レーンの変更を壊さない。テスト・独立パトロール・Visual QA・実ブラウザ E2E・公開環境確認を PASS し、`main` 統合および公開 KantaLab 反映まで完了する。

### 非ゴール
- ゲーム本体のコード・アセット・UI・演出・数値の変更、新規の実機撮影/サーバー起動（下記 §2 の理由で最新版の既存実機検証済みメディアを利用）。
- 実機メディアの再エンコード・トリミング・改変（既存ファイルをそのまま参照し SHA 不変を維持）。
- KantaLab のグローバルデザイン刷新・カード枠/ナビゲーションの大規模変更（多数メディア閲覧に支障がある場合のみ最小限の改善を検討）。
- 既存 feature のメディア差し替え・削除（既存 `B-241` / `B-249h` / `B-190` / `B-197` / `B-230` 等の登録は維持し、新ショーケースと併存させる）。

---

## 2. 最新版メディアの選定（既存の実機 OpenGL 検証済み証跡）

新規撮影は行わない。以下の理由で、対象領域の見た目は各証跡取得後に変更がなく、既存の実機検証済みメディアが最新版を代表する。
- 生活職: B-245c（2026-12-17〜18 実機 OpenGL 2 回連続 PASS・`reportPass=true` / `fuguErrors=0` / Companion ゲート検証済み）の UI/HUD/同意フローが現行最新 UI。2026-12-19 の B-245b Slice 2B 実機クライアント検証の依頼達成・受取（受取済み表示・所持金へ即時反映）2 枚も追加する。
- 戦闘職: 全 6 職の最新戦闘モーションを、B-241（戦士・メイジ・プリーストの実機 OpenGL アニメ 3 本＋スクショ 6 枚、2026-12-13）と B-249h（アサシン・ネクロマンサー・ハンターの実機 OpenGL アニメ 3 本＋着弾スクショ 3 枚、2026-12-15）で網羅。B-249h 計画が全 6 職の実機アニメを揃える構成として明記済み。
- ボス: B-209 V3.42（2026-12-14 実機 OpenGL・`animMode=true` / `animExpectedClips=9` / `animWebpGenerated=9`・2 回連続 PASS）のアシュヴァルド実機アニメ 9 本＋静止画 6 枚、B-197 の 4 ボス赤い地面攻撃範囲ショット 4 枚、B-230（2026-12-19 実機クライアント・レイド回帰 PASS）のボス戦 HUD スクショ 1 枚。

### 2.1 生活職ショーケース（17 点）

| # | 種別 | パス | 内容 |
|---|---|---|---|
| 1 | アニメ | `docs/audits/2026-12-18-B-245c-evidence-shots/anim/01-life-ui-tour.webp` | `/life` 表示→5 タブ巡回→メイン職 2 枠切替 |
| 2 | アニメ | `docs/audits/2026-12-18-B-245c-evidence-shots/anim/02-life-hud-vfx.webp` | 生活 HUD/VFX と HUD 配置エディタ |
| 3 | アニメ | `docs/audits/2026-12-18-B-245c-evidence-shots/anim/03-life-consent-flow.webp` | ペア同意プロンプト→承認→完了フィードバック |
| 4 | 画像 | `docs/audits/2026-12-19-B-245b-slice2b-evidence/slice1-01-quests-completed.png` | 依頼達成（受取ボタン表示）の実機画面 |
| 5 | 画像 | `docs/audits/2026-12-19-B-245b-slice2b-evidence/slice1-02-quests-claimed.png` | 依頼受取後（受取済み表示・所持金即時反映）の実機画面 |
| 6-10 | 画像 | `docs/audits/2026-12-18-B-245c-evidence-shots/01-life-tab-jobs.png`〜`05-life-tab-milestones.png` | 生活職一覧・スキル・依頼・経済・マイルストーン各タブ |
| 11-15 | 画像 | `docs/audits/2026-12-18-B-245c-evidence-shots/06-life-reopen.png`〜`10-life-back-to-menu.png` | 再オープン、生活 HUD/VFX、HUD レイアウト、同意キャスター、`← メニュー` 導線 |
| 16-17 | 画像 | `docs/audits/2026-12-18-B-245c-evidence-shots/peer-01-consent-prompt.png` / `peer-02-consent-approved.png` | 確認者側の同意プロンプト／承認後 |

### 2.2 戦闘職ショーケース（15 点）

| # | 種別 | パス | 内容 |
|---|---|---|---|
| 1 | アニメ | `docs/audits/2026-12-13-B-241-evidence-shots/01-b241-warrior-combo-hitfeel.webp` | 戦士コンボ＆固有 3D 演出 |
| 2 | アニメ | `docs/audits/2026-12-13-B-241-evidence-shots/02-b241-mage-grimoire-and-cast.webp` | メイジ浮遊魔導書＆火球 |
| 3 | アニメ | `docs/audits/2026-12-13-B-241-evidence-shots/03-b241-priest-sunbeams-heal.webp` | プリースト聖具＆回復 |
| 4 | アニメ | `docs/audits/2026-12-15-B-249h-evidence-shots/01-b249h-assassin-combo.webp` | アサシン短剣 3 連コンボ |
| 5 | アニメ | `docs/audits/2026-12-15-B-249h-evidence-shots/02-b249h-necromancer-combo.webp` | ネクロマンサー大鎌 3 連コンボ |
| 6 | アニメ | `docs/audits/2026-12-15-B-249h-evidence-shots/03-b249h-hunter-combo.webp` | ハンター剣 3 連斬 |
| 7-12 | 画像 | `docs/audits/2026-12-13-B-241-evidence-shots/04-reticle-combo-hit.png`〜`09-hud-layout-target-bar.png` | 照準コンボ HUD、戦士フル VFX、アサシン職オーラ歩行、一人称メイジ、戦闘メニュー設定、ターゲット HP バー HUD 配置 |
| 13-15 | 画像 | `docs/audits/2026-12-15-B-249h-evidence-shots/04-b249h-assassin-combo-impact.png`〜`06-b249h-hunter-combo-impact.png` | アサシン／ネクロマンサー／ハンターの着弾シーン |

### 2.3 ボス周りショーケース（20 点）

| # | 種別 | パス | 内容 |
|---|---|---|---|
| 1-9 | アニメ | `docs/audits/2026-12-14-B-209-v342-evidence/01-ashvald-walk-drag.webp`〜`09-ashvald-cross-rend.webp` | 覇王アシュヴァルド実機アニメ 9 本（歩行・突進斬り・第2形態覚醒・体勢崩し・灰の落雷（1.4秒後に二次爆発）・縦斬り・踏み込み突き・炎の旋風・十字斬り） |
| 10-15 | 画像 | `docs/audits/2026-12-14-B-209-v342-evidence/01-hunt-gui-5bosses.png`〜`06-ashvald-back-cape.png` | ハント 5 ボス選択画面、第1形態正面、広い赤範囲（220°）、第2形態モルテン、接写、背面マント |
| 16-19 | 画像 | `docs/audits/2026-12-06-B-197-shots/03b-hunt-ignis-red-aoe.png` / `04b-hunt-glacies-red-aoe.png` / `05b-raid-warden-red-aoe.png` / `06b-raid-void-red-aoe.png` | イグニスレックス／グラキエス／アイアン・ウォーデン／ヴォイド・ソヴリンの赤い地面攻撃範囲 |
| 20 | 画像 | `docs/audits/2026-12-19-B-230-evidence/real-client-raid-reborn-run1/05-raid-boss-arena-hud.png` | 最新レイド回帰のボス戦実機画面（ボス体力バー・ミニマップ・退避警告） |

- 全 52 メディア（17+15+20）の存在・種別・寸法・サイズ（各 12 MiB 以下）・Animated WebP の複数フレームを実装前に確認済み。

---

## 3. KantaLab 反映設計（`Platform/services/mc-live-hub`）

### 3.1 `src/mc_live_hub/catalog/collector.py`
- `_CURATED_BATCH_FEATURES` の先頭に 3 件を追加（フィード最上位表示）:
  1. キー `B-245c` — id `feat-life-jobs-real-showcase` / play `life` / stage `テスト公開中`（`is-blue`）
  2. キー `B-274` — id `feat-six-job-real-showcase` / play `combat`
  3. キー `B-209` — id `feat-boss-latest-real-showcase` / play `combat`
- `_CURATED_BATCH_DATES` に 3 キーを `2026-12-19`（ショーケース公開日）で追加。
- `_CURATED_BATCH_COMMANDS`:
  - `B-245c`: `("/life", "/life1", "/life2", "/menu", "/hud")`
  - `B-274`: `("/class", "/js1", "/js2", "/jobskill", "/menu")`
  - `B-209`: `("/hunt", "/raid", "/menu")`
- `_CURATED_BATCH_SHOT_SPECS` に §2 の 17 / 15 / 20 件を指定順で登録（既存 B-241 / B-249h のキャプションは既存の公開安全な文面を再利用し、生活職・ボスのキャプションは実画面に即したプレイヤー向け日本語で新規作成）。各キャプションはファイル名だけに依存せず、何が映っているか・どう操作するかを説明し、内部語（バッチID・`fugu-*`・Companion・Mixin・PDB/DB・ツール名・パス・ポート・`fugubot` 等）を含めない。
- 公開文面（`title` / `summary` / `detail` / `specs` 4 項目）:
  - 生活職: 全7職（採掘師・農林料理師・漁師・鍛冶職人・錬金術師・建築士・探検家）の育成・5タブ（職/スキル/依頼/経済/マイルストーン）、依頼達成・受取の即時反映、生活HUD/VFX、HUD配置調整、同意フロー、`/menu` 戻り導線を説明。最新の生活職報酬拡充（採掘・精錬・醸造・料理・釣り・鍛冶・建築・探検）にも簡潔に触れる。
  - 戦闘職: 全6職（戦士・メイジ・プリースト・アサシン・ネクロマンサー・ハンター）の実機アニメ6本＋実機スクショ9枚、3連コンボ、職構え/オーラ、照準HUD、地面範囲、ターゲットHPバー、戦闘メニュー設定、`/class`・`/js1`・`/js2`・`/jobskill`・`/menu` を説明。
  - ボス: 覇王アシュヴァルドの実機アニメ9本（歩行〜第2形態覚醒〜体勢崩し・灰の落雷ほか各技）＋実機スクショ、5ボス選択、赤い地面攻撃範囲、レイド/ハントのボス戦HUD（ボス体力バーと退避警告）、`/hunt`・`/raid`・`/menu` を説明。実画面HUDの表記に合わせ「灰の柱」「パリィ」ではなく「灰の落雷」「体勢崩し」と記載する。
- 既存 features・既存 shot specs・既存 dates/commands は不変（本 3 件を先頭追加するのみ）。

### 3.2 `src/mc_live_hub/web/lab.js`
- `SHOWCASE_MEDIA_FEATURE_IDS` に新 3 feature id を追加し、生活職の画像も「その他のモーション・動画」一覧へ表示されるようにする。
- 既存のカード「全N点」バッジ・ドロワー全サムネイル・ライトボックス前後移動・アニメーション一覧は任意件数対応済み。17/15/20 点を実際に閲覧できることを E2E で確認し、Visual QA で支障が指摘された場合のみ最小限の CSS/JS 調整を行う。

### 3.3 テスト（`tests/test_collector.py` / `tests/test_ai_search.py`）
- `tests/test_collector.py`:
  - 新規テストで 3 ショーケースの登録順（先頭 3 件）、play、stage、実装日、関連コマンド、件数（17/15/20）、kind 配列（アニメ→画像）、キャプション完全一致、全メディア HTTP 200・Content-Type・`nosniff`・バイト一致、公開安全・禁止語・ポート非混入を検証。
  - 既存の全 curated 件数固定テスト（70 → 73）と先頭 feature 一覧テスト（新 3 件＋既存）を更新。実カタログは curated 定義 73 件に対し一部計画書未配置分を除く件数となり、作業ブランチ起点の専用 `:8014` では 70 件、`main` 統合後の公開では main 側の後続統合分を含み 71 件（いずれも新 3 件を先頭 index 0/1/2 に含む）。
- `tests/test_ai_search.py`:
  - 新ショーケース向けの自然文クエリ（例: 生活職、生活画面、生活HUD、全6職、戦闘職、実機アニメーション、ボス、覇王アシュヴァルド、実機スクショ 等）で新 feature が上位一致し公開安全であることを検証。汎用クエリ（料理・3D・モーション等）の既存 1 位期待を壊さない。必要なら専用シノニム/抑制を最小追加。
- 実行: `pytest -q -p no:cacheprovider` 全件、`node --check src/mc_live_hub/web/lab.js`。

---

## 4. 検証・公開反映ゲート

1. **実装委譲**: KantaLab 実装（collector/lab.js/tests）は `opencode-go/muse-ember-1.1#max` サブエージェントへ委譲。変更前に外部 Platform の対象ファイルを `%LOCALAPPDATA%\Temp\opencode\b274-kantalab-backup\` へ退避する。外部 Platform は git 管理外・他レーン共有のため、既存行を保持した外科的編集のみ行い、バックアップで全体復元しない。
2. **単体・静的**: `pytest` 全件（現行 252 件＋新規）PASS、`node --check lab.js` PASS。
3. **独立パトロール4体（Read-Only・新規・ember×3＋subq-savant×1）**: collector/公開文面/メディア件数・公開安全、テスト/AI検索/既存回帰、E2E/証跡/計画、敵対的横断の4観点で **P0=0 / P1=0**（指摘は修正・再確認）。
4. **専用ローカルインスタンス検証**: 他レーンと共有の `:8002` は触らず、worktree を参照する専用 `mc-live-hub`（`:8014`）で API 52 メディア 200/SHA 一致、実カタログ 70 件（既存 67＋新 3。curated 定義 73 件は全バッチ配置時の件数）、新3カード・ドロワー・ライトボックス・アニメーション一覧を確認し終了。
5. **実ブラウザ E2E（Chromium/Playwright・Desktop 1440×900 / Mobile 390×844）**: 先頭3カード「全17件/全15件/全20件」、各ドロワーの全サムネイル、ライトボックスの先頭→末尾移動、新規アニメーション一覧カードの読み込み、既存カード回帰、横溢れ0・壊れ画像0・コンソール/ページ/HTTPエラー0（favicon 404 は別集計）。E2E スクリーンショットと結果 JSON を `docs/audits/2026-12-19-B-274-kantalab-shots/` に保存。
6. **独立 Visual QA（`gemini-4-neon-high`）**: 追加メディアのコンタクトシート（生活職・戦闘職・ボス）と KantaLab 実画面（Desktop/Mobile・3カード・ドロワー・ライトボックス・アニメーション一覧）を目視し **P0=0 / P1=0**。
7. **計画・監査記録**: `docs/audits/2026-12-19-B-274-kantalab-verification.md`、パトロール記録、Visual QA 記録、計画書 `CLOSED` 化。
8. **`main` 統合・公開反映**: merge lease 取得・統合後、共有 `mc-live-hub` の `:8002` のみ再起動（他 Platform サービス PID 不変）。公開 `https://knt5.com/progress/` のカタログ 71 件（main 側の既存分＋新 3）・新3カード・全メディア HTTP 200/SHA 一致・実ブラウザ E2E・公開安全を確認。`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` を main 側で更新し、worktree/ブランチ/レーンを片付ける。

## 5. 完了条件
- [x] 新3ショーケース登録（17/15/20 点、既存メディア・既存機能不変）
- [x] `pytest` 全件 PASS・`node --check lab.js` PASS
- [x] 独立パトロール4体 PASS（P0=0 / P1=0）
- [x] 専用 `:8014` API/E2E 全 PASS（52 メディア閲覧可能）
- [x] 独立 Visual QA PASS（P0=0 / P1=0）
- [x] 計画・監査・証跡コミット、`main` 統合、共有 `:8002` 再起動、公開 `https://knt5.com` 最終確認 PASS
- [x] `STATUS.md`/`NEXT-CONTEXT.md` 更新、レーン/worktree/ブランチ片付け
