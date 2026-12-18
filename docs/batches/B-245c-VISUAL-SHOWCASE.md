# B-245c 補遺: 実機スクリーンショット＆アニメーション証跡ギャラリー

- **作成日**: 2026-12-18
- **状態**: **`CLOSED PASS`（2026-12-18）** — 実装・録画・Animated WebP 3 本生成・ギャラリー作成・Visual QA（静止画 P0=0/P1=0/P2=6、アニメーション P0=0/P1=0/P2=3）・独立パトロール 4 班 P0=0/P1=0・検証スロット復元まで完了
- **親バッチ**: [B-245c-LIFE-UI-HUD-WAVE3.md](B-245c-LIFE-UI-HUD-WAVE3.md)（`CLOSED PASS`・`main` 統合 `e1bd0538`）
- **依頼**: ユーザー「目視確認したいから、スクショとアニメーション周り頼む」（2026-12-18）
- **ブランチ / Worktree**: `feat/b245c-visual-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b245c-visual-showcase`
- **レーン**: `ses_d920bc793ffeK2V1KxBu0yclXv`（modules=`fugu-companion-fabric,distribution,docs`、並行レーン `ses-b242i-map-ui-followup` とはファイル非重複を維持）
- **対象**: `fugu-companion-fabric/src/clientBot/**`（検証専用フレーム録画のみ・製品 JAR 外）、`docs/audits/2026-12-18-B-245c-evidence-shots/**`（新規ギャラリー・静止画・Animated WebP）、`docs/audits/2026-12-18-B-245c-visual-showcase.md`、本計画書
- **非接触**: 本番サーバー、`pins.json`、本番プレイヤーデータ、凍結 3 文書、`fugu-life-core`、プロダクトコード（`src/client` / `src/main`）は変更しない。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは編集せず、`main` 統合後に更新する。

---

## 1. 目的

B-245c の実機 UI/HUD/VFX をユーザーが目視確認できるよう、以下を1か所にまとめた閲覧用ギャラリーを用意する。

1. 最終公式 Run 2（`20261217-234235-slot-3-p15920-b245c-life-ui`）の実クライアント OpenGL 静止画 12 枚（`01`〜`10` + `peer-01` / `peer-02`）と、QA 是正の Before/After 比較（生活 HUD 重なり・peer 低解像度/同意バー残留）。
2. 実クライアントの動作を連続フレームから生成した Animated WebP クリップ（ループ再生）:
   - `01-life-ui-tour.webp`: `/life` 画面表示 → 5 タブ切替 → 王冠メイン職切替（サーバー応答反映まで）
   - `02-life-hud-vfx.webp`: ワールド復帰 → `/life vfx` の FLV1 3D 補助描画（ソナー/ワンドゴースト）と生活 HUD 表示〜TTL 消滅
   - `03-life-consent-flow.webp`: 相手側（`fugubot2`）の同意プロンプト表示 → 承認クリック → 同意バー消去・応答送信表示
   - `04-life-hud-layout.webp`: `/hud editor` で `生活HUD` を選択したレイアウト画面（フレーム範囲が取れた場合）
3. ローカル閲覧用 `gallery.html`（ダークテーマ・レスポンシブ・アニメーション自動再生・クリック拡大・各画像の説明・既知 P2 注記・関連文書リンク）。ユーザーがフォルダを開くだけで確認できる。

## 2. 実装方針（プロダクト非変更・検証専用）

- `fugu-companion-fabric/src/clientBot/.../FrameCaptureRecorder.java` を新設し、opt-in 環境変数 `FUGU_BOT_FRAMES_DIR`（未指定時は完全無効）と `FUGU_BOT_FRAMES_FPS`（既定 20）で、クライアントの `END_CLIENT_TICK` ごとにフレームバッファを `NativeImage` で `frame_%05d.png` へ保存する。
  - 出力先は `<FUGU_BOT_FRAMES_DIR>/<botUser>/`（`fugubot1` / `fugubot2` を分離）。
  - `inFlight` ガードで連写重複を防ぎ、既存シナリオの挙動・判定・報告書は変更しない。
  - `capture-summary.txt` と `timing.tsv` を残し、実測フレーム数・FPS を確認する。
- `FuguClientBotMod` に上記の登録を 1 行追加するだけ。製品ソース・`src/client` には触らない。
- 既存 `real-client-test.ps1 -Scenario b245c-life-ui -RequireCompanion` をそのまま使用し、同一実行で `fugubot1`（UI/HUD/VFX/レイアウト）と `fugubot2`（同意プロンプト/承認）の両方を録画する。
- 検証環境 `slot-3` は P1-11 と同一手順で事前バックアップを確認・復元し、一時 JAR/fixture 配置後に完全復元する。予約キュー経由で実行する。

## 3. 手順

1. **計画書**: 本書作成（完了後 CLOSED 化）。
2. **検証ハーネス実装（委譲: `meta/muse-ember-1.1#max`、clientBot のみ）**: `FrameCaptureRecorder` 追加・`FuguClientBotMod` 登録。
3. **ゲート**: `:fugu-companion-fabric:compileClientBotJava` / `:fugu-companion-fabric:test` PASS（製品テスト非退行）。
4. **実機録画（`slot-3`・予約キュー・P1-11 同手順）**:
   - `slot-3` をバックアップ基準へ復元確認、B-245c JAR（`FuguLife.jar` / `FuguCommandHub.jar`）と検証 fixture を一時配置。
   - `FUGU_BOT_FRAMES_DIR` を設定して `real-client-test.ps1 -Scenario b245c-life-ui -RequireCompanion` を実行（`fuguErrors=0` / `reportPass=true` / `peerReportPass=true` / `companionGateVerified=true`）。
   - 録画後に `slot-3` を完全復元し、バックアップと SHA-256 一致（差分 0）を確認、利用権解放・一時 run-bot 削除。
5. **クリップ抽出・エンコード**:
   - 連続 PNG フレームからコンタクトシートを作成してクリップ区間を選定（画面遷移・タブ切替・王冠切替・VFX 表示/TTL・同意承認）。
   - `C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe`（`libwebp_anim`）で `scale=960:-2:flags=lanczos`・`-loop 0`・`-q:v 78`・20fps 相当の Animated WebP を生成。`RIFF/WEBP/VP8X/ANIM` を検証。
6. **証跡ギャラリー作成**:
   - `docs/audits/2026-12-18-B-245c-evidence-shots/` に最終静止画 12 枚＋Before/After 比較＋Animated WebP を配置。
   - `gallery.html` を作成（既存 B-238 ギャラリーのダークテーマ／レスポンシブ踏襲、画像は相対パス、アニメーション自動ループ、キャプション、P2 注記、関連文書リンク）。
   - `docs/audits/2026-12-18-B-245c-visual-showcase.md` に録画条件・フレーム数・エンコード仕様・ファイル一覧・検証結果を記録。
7. **独立確認**:
   - アニメーションの代表フレーム抽出＋ `harness_bus_call_agy`（`gemini-4-neon-high`, Read-Only）で連続性/破綻/可読性を目視監査（P0/P1=0 目標。P2 は記録）。
   - 変更ファイル（clientBot recorder・gallery・文書）の独立 Read-Only パトロール。
8. **統合・片付け**: ブランチコミット → `merge` リース取得・`main` 取り込み → `main` へ統合 → `STATUS.md` / `NEXT-CONTEXT.md` にギャラリー導線を記録 → リース解放・`lane-done`・worktree 削除。

## 4. 完了条件（実績・2026-12-18）

- [x] opt-in フレーム録画が既定動作に影響せず、実クライアント公式シナリオが `fuguErrors=0` で完走し `fugubot1`（345F）/ `fugubot2`（605F）両方の連続フレームを取得（録画実行 `20261218-183408-slot-2-p15620-b245c-life-ui`・`pass=true` / `reportPass=true` / `peerReportPass=true` / `serverFuguErrorCount=0` / `serverErrorCount=0` / `companionGateVerified=true` / screenshots=12）
- [x] Animated WebP 3 本を生成（`01-life-ui-tour.webp` 71F/3.55s、`02-life-hud-vfx.webp` 61F/3.05s、`03-life-consent-flow.webp` 65F/3.25s、VP8X `ANIM` 確認）、アニメーション独立 Visual QA **PASS（P0=0 / P1=0 / P2=3）**
- [x] 最終静止画 12 枚＋Before/After 比較 3 枚＋アニメーション 3 本＋フレーム一覧 3 枚＋実行 JSON/メトリクスを収録した `gallery.html` を作成（リンク切れ 0）
- [x] 検証証跡文書 `docs/audits/2026-12-18-B-245c-visual-showcase.md` 作成、独立パトロール 4 班 PASS（A/B/C: 0/0/0、D: 0/0/1 注記付き）、検証スロット復元（`slot-2` 復元直後に 3,295 ファイル完全一致、`slot-3` fresh backup 2,129 ファイル確認）
- [ ] `main` へ統合、`STATUS.md` / `NEXT-CONTEXT.md` にユーザー確認用ギャラリーパスを記録（統合作業で実施）

## 5. 計画からの実績差異

- **アニメーション本数**: 独立した `04-life-hud-layout.webp` は作成せず、`02-life-hud-vfx.webp` 内に HUD レイアウト編集（生活HUD 選択・85% / 92%）を統合して 3 本構成とした。
- **VFX の TTL 消滅**: 05 秒の wand ghost 消滅までを単独クリップにせず、実クライアント録画で確認できた VFX 表示＋生活 HUD＋レイアウト編集の区間（20fps・3.05 秒）を採用した。
- **最終録画スロット**: `slot-3` は `verify-slots-init.ps1` で `slot-1` 同期したワールドの背景が VFX 撮影に適さなかったため、最終的な実機録画は `slot-2`（事前 fresh backup 取得・終了時 3,295 ファイル完全復元）で実施した。`slot-3` は fresh backup（2,129 ファイル）とマニフェストを取得し、使用後復元一致を確認した。
- **検証ハーネス**: `FrameCaptureRecorder` 新設に加え、`real-client-test.ps1` の `b245c-life-ui` 専用分岐（クリーンアリーナ 50000・peer 落下防止テレポート）を追加した。他シナリオ・製品コードは不変。
