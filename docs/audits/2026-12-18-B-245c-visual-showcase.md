# B-245c 補遺: 実機スクリーンショット＆アニメーション証跡ギャラリー 検証記録

- **作成日**: 2026-12-18
- **状態**: 完了（独立パトロール結果は §6 に追記）
- **計画書**: [B-245c-VISUAL-SHOWCASE.md](../batches/B-245c-VISUAL-SHOWCASE.md)
- **親バッチ**: [B-245c-LIFE-UI-HUD-WAVE3.md](../batches/B-245c-LIFE-UI-HUD-WAVE3.md)（`CLOSED PASS`・`main` 統合 `e1bd0538`）
- **ユーザー依頼**: 「目視確認したいから、スクショとアニメーション周り頼む」（2026-12-18）
- **閲覧用ギャラリー**: [`docs/audits/2026-12-18-B-245c-evidence-shots/gallery.html`](2026-12-18-B-245c-evidence-shots/gallery.html)
- **ブランチ / Worktree**: `feat/b245c-visual-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b245c-visual-showcase`

---

## 1. 成果物

### 1.1 閲覧用ギャラリー

`docs/audits/2026-12-18-B-245c-evidence-shots/gallery.html`

- ダークテーマ・レスポンシブ（既存 B-238 ギャラリー踏襲・外部 CDN/JS 依存なし）。
- 収録内容:
  - **Animated WebP 3 本**（実クライアント OpenGL・20fps・自動ループ・クリックで原寸、各フレーム一覧 JPG 付き）
  - **最終静止画 12 枚**（公式 Run 2・1084×720・生活職 5 タブ / 再オープン / FLV1 3D + 生活 HUD / HUD レイアウト / 術者側同意バー / 戻る後 `/menu` / peer 同意プロンプト・承認後）
  - **修正前後比較 3 枚**（生活 HUD 重なり・peer 低解像度・同意バー残留の P1 是正）
  - 既知の残存 P2 6 件・検証条件・関連文書リンク

### 1.2 アニメーション（Animated WebP・RFC 9649 VP8X `ANIM` 確認済み）

| ファイル | 内容 | フレーム | 再生時間 | サイズ | 元フレーム範囲 |
|---|---|---:|---:|---:|---|
| `anim/01-life-ui-tour.webp` | ワールド → `/life` 表示 → 5 タブ巡回 → 王冠バッジでメイン職（採掘師）設定 → 左ドック反映 | 71F | 3.55 秒 (20fps) | 536,672 B / 960×638 | `fugubot1` #140–210 |
| `anim/02-life-hud-vfx.webp` | ワールドで `/life vfx`（紫=ソナー、緑=ワンドゴースト）＋生活 HUD → `/hud editor` で生活HUD選択（85% / 92%）→ 再びワールドで HUD/VFX 維持 | 61F | 3.05 秒 (20fps) | 486,400 B / 960×638 | `fugubot1` #250–310 |
| `anim/03-life-consent-flow.webp` | 相手側実クライアントで同意プロンプト（確認待ち・期限・承認/拒否）→ 承認操作 → 同意バー消去・フッター「同意応答を送信しました」 | 65F | 3.25 秒 (20fps) | 619,896 B / 960×638 | `fugubot2` #536–600 |

- すべて `RIFF` / `WEBP` / `VP8X` / `ANIM` を実測確認。変換コマンドは `ffmpeg`（`C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe`, `libwebp_anim`）で `-framerate 20 -vf "scale=960:-2:flags=lanczos" -c:v libwebp_anim -loop 0 -q:v 78`。
- 各クリップの抜粋フレーム一覧（5 フレームおき等）を `anim/contact-01-life-ui-tour.jpg` / `contact-02-life-hud-vfx.jpg` / `contact-03-life-consent-flow.jpg` として同梱。

### 1.3 静止画・比較画像・実行 JSON

- 最終静止画 12 枚: `01-life-tab-jobs.png` 〜 `10-life-back-to-menu.png`、`peer-01-consent-prompt.png`、`peer-02-consent-approved.png`
  - 出典: `distribution/spikes/evidence/real-client/20261217-234235-slot-3-p15920-b245c-life-ui/`（公式 Run 2・`pass=true` / `fuguErrors=0` / `companionGateVerified=true`）
- 修正前画像: `before/07-life-hud-vfx.png`、`before/peer-01-consent-prompt.png`、`before/peer-02-consent-approved.png`（初回 Visual QA 対象 `20261217-230224-slot-3-p15268-b245c-life-ui`）
- 比較画像: `00-compare-hud-before-after.png`、`00-compare-peer-prompt-before-after.png`、`00-compare-peer-approved-before-after.png`
- 実行証跡コピー: `capture-summary.json`、`capture-report.json`、`capture-peer-report.json`（録画実行 `20261218-183408-slot-2-p15620-b245c-life-ui` より）、`capture-metrics.json`、`capture-frames-summary-fugubot1.txt`（345 frames / errors=0 / fps=20）、`capture-frames-summary-fugubot2.txt`（605 frames / errors=0 / fps=20）

---

## 2. 検証ハーネス（検証専用・プロダクト非変更）

### 2.1 連続フレーム録画 `FrameCaptureRecorder`

- 新規: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FrameCaptureRecorder.java`
- 変更: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FuguClientBotMod.java`（`FrameCaptureRecorder.registerIfRequested();` 1 行追加のみ）
- 挙動:
  - 環境変数 `FUGU_BOT_FRAMES_DIR` が未指定なら完全無効（既定の検証シナリオへ影響なし）。
  - 指定時は `FUGU_BOT_FRAMES_FPS`（既定 20、5〜30 clamp）で `END_CLIENT_TICK` ごとにフレームバッファを `NativeImage` として `<dir>/<fugubot1|fugubot2>/frame_%05d.png` に保存。`inFlight` ガード、`timing.tsv`、終了時 `capture-summary.txt` を出力。
  - ワールド内（`client.level` / `client.player` 非 null）でのみ撮影し、画面表示中（`FuguLifeScreen` / HubMenuScreen / HUD レイアウト等）も撮影対象。
  - 既存シナリオのスクリーンショット・判定・report 形式は変更なし。`src/client` / `src/main` の製品コードは未変更。`src/clientBot` は製品 JAR に含まれない。

### 2.2 `real-client-test.ps1`（`b245c-life-ui` 撮影専用の最小分岐）

- `b245c-life-ui` のみ、検証アリーナを `50000.5, 150, 50000.5`（31×31 石床 y=149・air y=150..158）へ変更し、main / peer を同所へテレポート。
- `host-ready.flag` 直後に peer `fugubot2` を保護・テレポートする RCON ブロックを追加（旧セーブ高所からの落下死 `DeathScreen` 対策・非致命 try/catch）。
- 他シナリオのコマンド列・解像度設定（`-HostLowSpec` 等）・合否判定は不変。PowerShell パーサ構文エラー 0。

---

## 3. 実機録画（最終実行）

- **実行**: `real-client-test.ps1 -Scenario b245c-life-ui -RequireCompanion -Target %LOCALAPPDATA%\fugu-verify\slot-2 -Owner ses_d920bc793ffeK2V1KxBu0yclXv -ReservationId res-5db5af75849b -TimeoutSec 420`
- **録画**: `FUGU_BOT_FRAMES_DIR=%LOCALAPPDATA%\Temp\opencode\b245c-showcase-frames-run4`、`FUGU_BOT_FRAMES_FPS=20`
- **証跡ディレクトリ**: `distribution/spikes/evidence/real-client/20261218-183408-slot-2-p15620-b245c-life-ui/`
- **結果**: `summary.json pass=true`、`clientExitCode=0`、`reportPass=true`、`peerReportPass=true`、`serverFuguErrorCount=0`、`serverErrorCount=0`、`excludedKnownVerifyErrorCount=0`、`companionGateVerified=true`、スクリーンショット 12 枚。
- **収録フレーム**: `fugubot1` **345 フレーム**（errors=0 / 25.7 秒）、`fugubot2` **605 フレーム**（errors=0 / 47.3 秒）。`fugubot1` の生フレームには参加時ローディングや終了後リロードも含まれるため、クリップは上表の区間のみを採用した。
- **一時変更と復元**:
  - `slot-2` 使用前に `b245c-showcase-slot2-backup-20261218` へ全体バックアップ＋SHA-256 マニフェスト（3,295 ファイル / 3,322,002,613 B）を作成。
  - `plugins/FuguLife.jar`（検証ビルド `79793E5013D8…`）、`plugins/FuguCommandHub.jar`（`B8F24DD07D19…`）、`plugins/FuguLife/config.yml`（`verification-fixture: true`）、`FuguCore/config.yml` の検証用 `claim-proofs` 外部レジャー相対パスを一時配置。
  - 終了時に `FuguCore/config.yml` / `server.properties` / `ops.json` の before=after SHA-256 一致を確認。
  - 録画後に `slot-2` をバックアップから `robocopy /MIR /COPY:DAT` で復元し、**3,295 ファイル全一致（missing=0 / extra=0 / diff=0）**、Paper プロセス 0、一時台帳・`run-bot` / `run-bot-host` 削除、`coord` リース解放を確認。その後の live `slot-2` は別レーン `ses-b253-cooking` が使用中（独立パトロール D の P2 注記参照）。
- **背景環境の注記**:
  - 先に `slot-3` で録画を試行したが、`verify-slots-init.ps1` で `slot-1` 同期したワールドでは `10000` アリーナが既存建築物内にあり、さらに `50000` の新規アリーナでも開けた空/石床が撮れなかったため、最終収録は clean な背景が得られた `slot-2` で実施した（録画 run 2/3 は証跡に採用せず）。
  - 追って開始時点で旧 `slot-3` バックアップが 548 ファイルへ欠損していたため、`verify-slots-init.ps1 -Slots slot-3 -Refresh` で `slot-1` 同期の正規構成へ復旧し、別途 fresh backup（2,129 ファイル / 1,975,952,653 B）へ復元一致を確認した（使用後は `coord` 上で別レーンが利用中）。
  - 録画初期試行では peer が旧セーブ高所から落下死して同意ステップが失敗したため、上記 2.2 の peer 安全化を追加して再収録した。

---

## 4. 独立 Visual QA（アニメーション）

- **手法**: Read-Only。`harness_bus_call_agy` の `gemini-4-neon-high` へ 3 クリップのコンタクトシート（`contact-01`〜`03`）を実読込させて時系列監査（2026-12-18）。
- **結果**: **PASS（P0=0 / P1=0 / P2=3）**
  - 3 シートすべてで Mojang ロード画面・黒画面・不自然な画面飛び・描画破綻・文字化けなし。
  - Clip 1: 5 タブが順に切り替わり、王冠クリック後に左ドックが `採掘師 Lv1 見習い（メイン1）`・無料切替使用済み・フッター `メイン切替を送信しました` に正しく反映。
  - Clip 2: 紫（ソナー）・緑（ワンドゴースト）の 3D 半透明ボックスが明確に描画され、生活 HUD はホットバー・体力/満腹度・ミニマップと非干渉。HUD レイアウト画面で `▶ 生活HUD`・拡大 85% / 透明 92%・選択枠ラベルを確認。
  - Clip 3: 同意プロンプト（確認待ち・期限 0 分 29 秒・承認/拒否）が明瞭。承認後にバーが消え、フッターが `OK` → `同意応答を送信しました` に切り替わり安定。
- **残存 P2（軽微・非ブロッカー）**:
  1. 左ドック見出し `生...`、一部タブ名・ボタン名・同意プロンプト末尾の `...` 省略
  2. チャット通知が流れた瞬間の生活 HUD とバニラチャットの一時的な重なり（既定の左下配置・`/hud editor` で移動可能）
  3. 同意バー表示中に生活職一覧最下行（探検家）の下半分へ一時的に重なる（承認後に解消）
- 静止画 12 枚の独立 Visual QA は既に [2026-12-17-B-245c-visual-qa.md](2026-12-17-B-245c-visual-qa.md) で **PASS（P0=0 / P1=0 / P2=6）** 取得済み。今回のギャラリーはその最終画像と修正前後比較を収録。

---

## 5. ゲート・保護対象

- 実装（検証ハーネス）: `:fugu-companion-fabric:compileClientBotJava` 成功、`:fugu-companion-fabric:test` **374 tests / failures=0 / errors=0 / skipped=0 PASS**（FrameCaptureRecorder 追加後）。
- 製品コード（`fugu-companion-client` / `fugu-companion-fabric/src/client` / `fugu-life` / `fugu-command-hub`）は本補遺で未変更。
- 本番 `26.2 - コピー`、`pins.json`、本番プレイヤーデータ、凍結 3 文書、秘密情報、人 OP 名は未接触。検証ボットは `fugubot1` / `fugubot2` のみ。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは編集せず、`main` 統合後にギャラリー導線を追記する。

---

## 6. 独立パトロール

| 班 | モデル | 対象 | 判定 | P0 / P1 / P2 |
|---|---|---|---|---:|
| A | `meta/muse-ember-1.1#max`（Read-Only 新規） | `FrameCaptureRecorder.java`・`FuguClientBotMod.java` 1 行追加 | PASS | 0 / 0 / 0 |
| B | `meta/muse-ember-1.1#max`（Read-Only 新規） | `real-client-test.ps1` の `b245c-life-ui` 専用差分・他シナリオ非変更 | PASS | 0 / 0 / 0 |
| C | `meta/muse-ember-1.1#max`（Read-Only 新規） | ギャラリー HTML・WebP/PNG/JSON 実測・証跡文書整合 | PASS | 0 / 0 / 3（指摘対応済み: 比較画像の日本語ラベル修正、`capture-metrics.json`/フレームサマリ追加、解像度表記・計画書更新） |
| D | `opencode-go/subq-savant-1.4-free#max`（Read-Only 新規） | 境界・凍結文書・復元マニフェスト・テスト XML・構文の独立確認 | PASS | 0 / 0 / 1（注記参照） |

- パトロール A: `FUGU_BOT_FRAMES_DIR` 未指定時の完全無効、`inFlight`/例外処理、ユーザー名サニタイズ、製品 JAR 外を確認。
- パトロール B: 変更が `b245c-life-ui` のみに限定され、他シナリオのコマンド・解像度・タイムアウト・peer ゲート不変、`$joinTpCmd` の定義/利用、PowerShell 構文エラー 0 を確認。
- パトロール C: 全リンク切れ 0、WebP 3 本の RIFF/VP8X/ANIM・フレーム数・再生時間・サイズ完全一致、静止画・JSON・Visual QA 記述整合を確認。P2 指摘（比較画像の焼込み日本語が `???` 化、補助証跡不足、解像度表記/計画書未更新）はすべて是正済み。
- パトロール D: 変更範囲・凍結 3 文書 SHA-256 不変・録画証跡 JSON（`pass=true` / エラー 0 / 19 steps・peer 7 steps 全 PASS・12 枚）と同梱コピーの SHA-256 バイト一致・フレーム数（345 / 605、`timing.tsv` 行数一致）・slot-2 バックアップとマニフェスト全件一致（3,295 / missing 0 / diff 0）・slot-3 fresh backup 2,129 ファイル・残渣 0・本セッションのリース残存 0・テスト XML 374/0/0/0・PowerShell 構文エラー 0 を独立確認。
  - **P2（非ブロッカー・他レーン使用によるもの）**: 照合時点の live `slot-2` は別レーン `ses-b253-cooking` がリース中で、マニフェストと missing 6 / diff 66。差分の mtime はすべて 18:33〜18:45（復元確認・リース解放後の後続利用）で、本補遺の復元（復元直後に 3,295 ファイル全一致を確認）とは別の後続活動。ライブ状態には触れず、スロット現在の利用者側に委ねる。live `FuguCore/config.yml` の `claim-proofs.external-ledger-path` 追記も同様に後続活動由来の可能性が高く、本補遺の差分・作業対象外。
