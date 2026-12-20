# Batch B-311: みんなでβテスト直前セットアップ（最新main統合パック反映・ショップ初回承認・公開/RP/Gateway/OP事前構成）

- **状態**: `CLOSED PASS`（2026-12-20 完了：単体テスト 7/7 PASS・Stage 2 一時コピー 100 JAR 2 回連続起動＆Gateway/RP 4 種 SHA-256 配信スモーク PASS・Stage 3 手順A 実ベータ退避付き再ステージ＆構成適用 `READY` 591 ファイル未起動クリーン維持・独立パトロール 4 体全員 PASS `P0=0 / P1=0`）
- **作成日**: 2026-12-20
- **作業ブランチ / worktree**: `feat/b311-beta-prelaunch-setup`（専用 worktree 隔離）
- **担当モジュール**: `distribution`（新規 `configure-beta-runtime.ps1` / `test-configure-beta-runtime.ps1` のみ。既存スクリプト無編集）／`docs`（本計画書・設計メモ・検証/パトロール記録。作業ブランチ上では `STATUS.md` / `NEXT-CONTEXT.md` 非編集）
- **関連正本**: [ENVIRONMENTS-AND-RELEASE-FLOW.md](../ops/ENVIRONMENTS-AND-RELEASE-FLOW.md) / [B-286](./B-286-BETA-STAGING-26.2.md) / [B-243c-6](./B-243C-6-BETA-UNIFICATION-AND-CLOSEOUT.md) / [B-309](./B-309-VILLAGER-PURCHASE-REOPEN.md) / [B-302](./B-302-MINION-OVERHAUL.md) / [MEDIA-GATEWAY-PLAYIT.md](../ops/MEDIA-GATEWAY-PLAYIT.md)
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`distribution/client-installer/` 全体（`pins.json` 含む）・`distribution/artifacts.lock.json`・`stage-prod-26.2.ps1`・検証 `slot-1`/`slot-2`/`slot-3`・本番実秘密に一切未接触。生成したβ内部共有シークレットの値は画面・ログ・JSON・git に一切出力しない。自動テスト・一時スモークには人間 OP 名 5 名を使用しない。

---

## 1. 背景とゴール

これから友達と実施するβテストに向けて、未起動クリーン状態にある `C:\Users\12100f\Desktop\26.2 beta`（13:37 JST `bb23ee91` 配備）を最新 `main`（`7e027be4`：`B-312` `/menu` 9カテゴリ最終整理・`B-243d-2` 超遠景 Voxy＆β環境横断統合〔100 JAR・LP 71 権限・308 データパック・友達向けβクライアント 12 Mod パック `export-beta-client-mods.ps1`〕・`B-310` TV一般販売・`B-309` 村人/3D設備ショップ購入再開・`B-271`/`B-305`/`B-308` P0 データ保全を含む）へ Stage 2 → Stage 3 手順A（退避付き）で更新し、Playit 公開・Mojang 正規認証・外部リソースパック配信（MediaGateway `/packs/*`）・内部共有シークレット配線・`B-302` ミニオン新機能開放・`B-309` 初回承認・OP 5 名事前登録・友達配布用 `client-mods-beta` 同梱・初回起動後 LP 71 権限ワンクリック貼付導線を一括で整える。

### ゴール

1. 既存ファイル無編集（他稼働レーン `B-243d-2` 等と競合ゼロ）の新規スクリプト `distribution/scripts/configure-beta-runtime.ps1` と自己テスト `distribution/scripts/test-configure-beta-runtime.ps1`（いずれも純粋 7-bit ASCII・PowerShell 5.1）を実装し、単体自己テスト全件 PASS を確認する。
2. [ENVIRONMENTS-AND-RELEASE-FLOW.md](../ops/ENVIRONMENTS-AND-RELEASE-FLOW.md) Stage 2 に従い、`%LOCALAPPDATA%\Temp\opencode\` 配下で最新 `main` ベータ束を構築し、一時コピー上で `configure-beta-runtime.ps1` 適用後の **Paper 2 回連続ヘッドレス起動スモーク PASS**（`FuguCore state=ACTIVE`・`B-309` 初回承認消費→DB 生成→2 回目 `openExisting`・RP ミラー生成・`B-302` 有効・想定外 ERROR/SEVERE 0 件）および **MediaGateway / AI Worker ループバック `/health`・`/packs/*` 配信スモーク PASS** を確認する。
3. 同ガイド Stage 3 手順A に従い、`Desktop\26.2 beta` の機械的クリーン判定ゲート通過を確認のうえ、`%LOCALAPPDATA%\fugu-beta-backups\prestage-<timestamp>\` への完全退避＆SHA-256 照合後に最新 `main`（`7e027be4`）サーバーパック（100 JAR）を再ステージし、`export-beta-client-mods.ps1` で友達配布用非本番βクライアント Mod パック（`client-mods-beta\` 12 Mod JAR＋設定＝16 ファイル、`pins.json` 不変）を出力のうえ、`configure-beta-runtime.ps1 -AllowBeta` で全確定設定・OP 5 名・`purchase-orders.init-approval`・内部共有鍵 4 種・補助バッチ（`start-gateways.bat` / `check-beta-ready.bat` / `copy-luckperms-commands.bat` / `BETA-SETUP-GUIDE.txt`）を適用する（実ベータは未起動クリーン状態のまま保持）。

### 非ゴール

- 本番サーバー（`Desktop\26.2 - コピー`）・`distribution/client-installer/`（`pins.json`）・本番秘密への接触（Stage 4 は明記まで完全待機）。
- 本番実秘密や外部 API キー（Discord BotToken / Webhook URL / Discord OAuth Client Secret / Typesafe・Kimi API キー）の自動コピー（外部キーはユーザーが所定パスへ配置する運用とし、`BETA-SETUP-GUIDE.txt` と `check-beta-ready.bat` で案内・有無確認のみ行う）。
- 実ベータ `Desktop\26.2 beta` の仮起動（ワールド・DB・外部台帳はユーザーの初回 `start.bat` 実行時に生成させる）。
- ゲーム内実クライアント目視・手触り検証（ヘッドレス＆ループバック検証までとし、ゲーム内操作・目視は未検証と明記）。

---

## 2. ユーザー確認済み仕様（2026-12-20 確定）

- **パック更新**: 最新 `main`（`7e027be4`：`B-312` `/menu` 9カテゴリ整理・`B-243d-2` 100 JAR＆βクライアント 12 Mod・`B-310` TV一般販売・`B-309` ショップ購入再開・`B-308` P0保全込み）で再ステージ ＋ `export-beta-client-mods.ps1` による `client-mods-beta\`（12 Mod・16 ファイル）出力 ＋ `B-309` `purchase-orders.init-approval` 事前発行
- **`server.properties`**: `server-port=25565` / `online-mode=true` / `white-list=false` / `enforce-whitelist=false` / `motd=Fugu 26.2 Beta` / `max-players=20` / `spawn-protection=0` / `view-distance=10` / `simulation-distance=8` / `pause-when-empty-seconds=60`（`stage-beta-26.2.ps1` 既定の `function-permission-level=3` 等は保持）
- **MediaGateway ＆ 外部 RP ミラー配信**:
  - 公開 URL: `http://practically-terrier.tun.ply.gg:58136`（制御 `http://127.0.0.1:8787`、`discord-webhook.url` 読込対応維持）
  - `FuguCore` `unified-resource-pack`: `public-base-url: "http://practically-terrier.tun.ply.gg:58136/packs"` / `gateway-pack-path: "media-gateway/packs/FuguUnifiedPack.zip"`
  - `FuguRpg` `hunt`: `min-players: 1` / `model-pack-gateway-path: "media-gateway/packs/nikillum.zip"` / `model-pack-public-base-url: "http://practically-terrier.tun.ply.gg:58136/packs"`
  - `FuguSoundboard` `custom-pack`: `public-base-url: "http://practically-terrier.tun.ply.gg:58136/packs"` / `gateway-pack-path: "media-gateway/packs/FuguSoundboardPack.zip"`
  - `FuguMediaBridge`: `production: true` / `shared-secret: ""` / `shared-secret-file: "media-gateway.secret"` / `allow-dev-secret: false`
- **MapGateway / AI Worker / DiscordHub**:
  - 内部共有シークレット 4 種・計 7 ファイル（`media-gateway.secret` ペア、`map-gateway.secret` ペア、`cookie-signing.secret`、`proposal-secret.txt` ペア＝`ai-worker/proposal-secret.txt` ⇔ `plugins/FuguProposalBridge/proposal-secret.txt`）を CSPRNG 64 hex で生成・同期（秘密値は非出力、再実行時は既存保持）
  - `FuguMap`: `gateway.production: true` / `secret-file: map-gateway.secret` / `internal-port: 8790` / `deployment-id: dev` ＋ `map-gateway/map-gateway.properties.example`
  - `FuguProposalBridge`: `production: true` / `shared-secret: ""` / `shared-secret-file: "proposal-secret.txt"`（Paper 実行時の `getDataFolder()` 相対解決基準に合わせプラグインフォルダ側ペアを参照） / `auto-apply-within-guardrail: false` / `require-dual-approve: true`
  - `FuguDiscordHub`: `link-required: true`（本番同条件）
- **`B-302` ミニオン総合改修**: `FuguMinionBridge` の `minion-overhaul` 4 フラグすべて `true` ＋ `apply-axminions-minion-config.ps1` による `AxMinions` `B-302` マイグレーション適用（`place-permissions: false`、`hooks.economy: custom`、非 seller 7種 Lv2-10 料金階段、`gui.items.upgrade` 除去、`messages.yml` 日本語シード）
- **事前 OP 登録（実ベータ `-AllowBeta` 時のみ）**: 既存 OP 5 名全員を Mojang 公式解決済み UUID で `ops.json`（level 4）および予備 `whitelist.json` に登録

---

## 3. 実装・検証ステップ

1. **計画書・設計メモ作成＆Dot監査提出**（指揮官）
2. **スクリプト実装**（`ember-max` 委譲・既存ファイル無編集）:
   - `distribution/scripts/configure-beta-runtime.ps1`
   - `distribution/scripts/test-configure-beta-runtime.ps1`
3. **単体自己テスト＆Stage 2 一時コピー検証**:
   - `test-configure-beta-runtime.ps1` 全ケース PASS
   - `%LOCALAPPDATA%\Temp\opencode\` での Stage 2 構築＋一時コピー Paper 2 回連続起動スモーク＋MediaGateway/Worker ループバック `/health`・`/packs/*` 配信確認
4. **Stage 3 手順A 実ベータ反映**:
   - 機械的クリーン判定ゲート確認 → `%LOCALAPPDATA%\fugu-beta-backups\prestage-<timestamp>\` 退避＆SHA-256 照合 → `Desktop\26.2 beta` 再ステージ＆マニフェスト SHA-256 照合 → `configure-beta-runtime.ps1 -AllowBeta` 適用 → `-CheckOnly` 状態確認（未起動クリーン維持）
5. **独立パトロール 4 体**（Ember×3＋SubQ Savant×1、Read-Only・秘密値非出力）
6. **検証記録・パトロール記録作成 → 本計画書 `CLOSED PASS` 化 → `main` 統合（または `main` 状態確認のうえ順次マージ）**

---

## 4. 完了条件

- [x] 設計メモ・本計画書を作成し、実装前に Dot 監査へパス提出済み（受付ID `c83e0440690887c5415c41b03f42a4e74df65a56a9c4010ffdd6524a4e5d4598`）
- [x] `configure-beta-runtime.ps1` / `test-configure-beta-runtime.ps1` が純粋 7-bit ASCII・PS 5.1 構文エラー 0・既存ファイル変更 0 件
- [x] `test-configure-beta-runtime.ps1` 単体自己テスト全件 PASS（7/7 PASS：保護パス拒否 10 件・設定値・シークレット 7 ファイル非露出＆ペア同期・`AxMinions` B-302・冪等性）
- [x] Stage 2 一時コピーでの Paper 2 回連続ヘッドレス起動スモーク PASS（100 JAR 全有効化・`FuguCore state=ACTIVE`・`B-309` DB 生成＆再読込・RP 4 種 HTTP 200＆SHA-256 一致・想定外 ERROR/SEVERE 0）＆ MediaGateway/Worker ループバック疎通 PASS
- [x] Stage 3 手順A（事前退避 `prestage-20261220-215448` SHA-256 照合・最新 `main` `7e027be4` 再ステージ 543 ファイル＆`client-mods-beta` 16 ファイル SHA-256 照合・`-AllowBeta` 構成適用 `READY`・最終 591 ファイル未起動クリーン維持）完了
- [x] 独立パトロール 4 体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）`P0=0 / P1=0` 合格
- [x] 本番・`distribution/client-installer/`・検証スロット・実秘密値の露出ゼロ
- **未検証明記**: 実クライアント接続・ゲーム内操作・スクリーンショット Visual QA、Playit 外向き実通信、外部キー配置後の DiscordSRV / Discord Webhook / Map Discord OAuth / Typesafe API 実連携

---

## 5. 完了記録（2026-12-20）

- **`main` 統合コミット**: `67d282c0`（作業ブランチ `e90b38ad`）
- **検証記録・独立パトロール 4 体結果**: [2026-12-20-B-311-beta-prelaunch-setup-verification.md](../audits/2026-12-20-B-311-beta-prelaunch-setup-verification.md)
- **証跡**: `docs/audits/2026-12-20-B-311-evidence/`（単体テスト 7/7 PASS・Stage 2 100 JAR 2 回連続起動＆Gateway/RP 4 種 SHA-256 配信スモーク・Stage 3 手順A 退避台帳照合＆実ベータ 591 ファイル未起動クリーン反映）
