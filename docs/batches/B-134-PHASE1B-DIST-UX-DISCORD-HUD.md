# B-134: Phase 1B — 配布・サイト・Discord 連携安全化・3 系統パック統合・HUD 衝突解消・郵便 UI 改修

- 作成日: 2026-12-01
- **状態**: `CLOSED`（2026-12-01 自動検証・Kimi Round 3 GO・検証 `26.2` 反映＆`b134-phase1b` 2 回連続 PASS 完了／実 Fabric クライアント目視確認・本番配備未実施）
- 根拠監査: [2026-12-01-CONTENT-PLAYABILITY-AUDIT.md](../audits/2026-12-01-CONTENT-PLAYABILITY-AUDIT.md) / [2026-12-01-CONTENT-PLAYABILITY-PATROL.md](../audits/2026-12-01-CONTENT-PLAYABILITY-PATROL.md)
- パトロール: [B-134-PATROL.md](../audits/B-134-PATROL.md)（Kimi K3.1 Pro 単独セッション Round 1〜3 → 最終 **GO / P0=0 / P1=0 / P2=0**）
- 検証台帳: [B-134-VERIFICATION.md](../audits/B-134-VERIFICATION.md)
- 対象（全 12 モジュール＋`distribution/`、4 レーン非重複）:
  - Lane 1（DeepSeek → Hydrogen 修正）: `distribution/client-installer/`, `distribution/scripts/build-client-installer.ps1`, `distribution/patchnotes-site/fugu/index.html`
  - Lane 2（DeepSeek → Hydrogen 修正）: `fugu-identity-registry`, `fugu-discord-hub`
  - Lane 3（DeepSeek → Hydrogen 修正）: `fugu-core-api`, `fugu-core-plugin`, `fugu-gacha`, `fugu-soundboard`, `fugu-rpg`
  - Lane 4（Gemini 4 Hydrogen）: `fugu-companion-client`, `fugu-companion-fabric`, `fugu-jukebox`, `fugu-media-bridge`, `fugu-media-gateway`

---

## 1. ゴール / 非ゴール

### ゴール
1. **配布・サイトの正確化＆ダウングレード防止（Lane 1）**:
   - `pins.json` を `FuguCompanion-0.1.7-S9.jar`（インストーラ `1.0.6`）へ更新。
   - `Install-FuguClient.ps1` へセマンティックバージョン比較によるダウングレード防止を導入（新しい Companion を古いインストーラ／`Clean-Mods.bat` (`-CleanOnly`) が無条件で上書き戻ししないこと、`-AllowDowngrade` のみ許可）。
   - `distribution/patchnotes-site/fugu/index.html` の誤記修正（削除済み 22:00 自動ハント削除、RTP `500` → `2,500` コイン）、Hero 直下に「参加前チェック 3 つ（① MC 名申請 ② 最新インストーラ ③ Discord 参加＆`/discord link`）」、バニラで遊べる機能 vs Companion で増える機能の明示、B-130〜B-133 の新機能（Raid・Jukebox・DeathKeep/ペット強化・Hunter スキル・固有トレーダー・新キー配置）反映。
   - 最後に `build-client-installer.ps1` で `FuguClientInstaller-1.0.6.zip`・`latest.json`・`installer-manifest.json`・`packwiz` を実 SHA-256 で一括同期。
2. **Discord 連携＆アカウント競合の安全化・日本語化（Lane 2）**:
   - `fugu-discord-hub`: B-132 `BUG-057` の既定 fail-closed を保持しつつ、`link-fail-open-when-discord-offline`（既定 `false`）と `link-grace-seconds`（既定 `300` 秒）を整備。
   - `LinkGraceKickListener` / `RequiredLinkJoinListener` の案内・完了・キック文言を完全日本語化（DiscordSRV 未接続時は専用の一時障害メッセージを表示し、未連携プレイヤーへ `/discord link` 以外の通常通知を遅延・整理）。
   - `fugu-identity-registry` + `fugu-discord-hub`: `unbind` / `rebind` / `tombstone` API、日本語競合キック、および OP 向け `/fugudiscord identity resolve|unbind|rebind` を追加し、アカウント変更時の永久ロックアウトを解消。
   - `ChatSoundService`: `/chatsound` 設定を YAML 永続化し、騒音対策として MC 通常チャット着信音を既定 OFF（Discord 受信のみ既定 ON、`chat-sound-minecraft-chat: false`）へ変更。
3. **郵便 UI 人間化・`companion-required` 整合・3 系統パック調停（Lane 3）**:
   - `fugu-core-plugin`: `/fugu mailbox` と `/fugu claim` を人間向け日本語表示へ刷新（生 entitlementId/JSON・`saveObserved=true` 露出をプレイヤーチャットから撤去。OP 用 `/fugu mailbox raw` 併設、Phase A 互換のため `claimStatus=CLAIMED saveObserved=true` はサーバーログと `last-claim.json` に継続出力）。ログイン時の未受取郵便件数通知を追加。
   - `fugu-core-plugin`: `config.yml` の逆転した `companion-required` コメントを正し（既定 `false` 維持）、バニラ接続者への 1 回限定「バニラで遊べる機能 / Companion で増える機能」案内および `MAINTENANCE` の日本語案内を追加。
   - `fugu-core-api` + `fugu-core-plugin` + `fugu-gacha` + `fugu-soundboard` + `fugu-rpg`: 共有 `ResourcePackCoordinator` を導入し、外部プレイヤーへの LAN/loopback URL 流出を遮断、重複再送（40/80/200 tick 等）を抑止、単一日本語プロンプト説明＋`/fugu packs` 手動確認/再適用コマンドを提供。
4. **Companion HUD 衝突解消・キー割当・Jukebox ゲスト UX・MediaBridge 安全化（Lane 4）**:
   - `fugu-companion-fabric`（`0.1.7-S9`）+ `fugu-companion-client`: 左中央の `JukeboxNowPlayingHud` と `SlotOddsHudOverlay` の物理衝突を共通 `HudLayoutCalculator` で解消（スロット着席時は Jukebox を左上 1 行ミニバーへ自動縮小）。専用キーカテゴリ（`Fugu Companion`）へ全キーをまとめ、Jukebox 6 キー（`K`/`M`/`[`/`]`/`-`/`=` — バニラ `P`/`O` 衝突を回避し未使用の `M` を採用）と FOV/低モーション 2 キー（`F8`/`F9`）を非競合既定割当。`reduceMotion` 時は 3D ジャケット回転・上下動を停止。`autoDiscord` 既定 `false`＋`ImagePickScreen` UI トグル原子永続化。`HelloC2S` / `ClientUpdateProbe` で実 MOD バージョン申告＋`install.properties` 不在時フォールバック＋自然順版比較（`S9 < S10`）対応。
   - `fugu-jukebox`: `JukeboxChannelHandler` の権限拒否を無言破棄せず日本語トースト通知。非 MOD `JukeboxFallbackGui` の他人 JB での自 JB 誤再生フォールバックを撤去し「聴取専用」を明示。`PlaybackManager` の TAB `♪` を Companion HELLO 済みクライアント限定へ修正＋非 MOD 近傍プレイヤーへ 1 回案内。
   - `fugu-media-bridge`: 非 MOD `/media show` の誤案内（「Companion を更新してください」）を修正し、安全な公開 URL がある場合はクリック可能なブラウザ閲覧リンクを提示。`public-gateway-url` 未設定/loopback 時の起動警告を追加。

### 非ゴール
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` への配備（B-092、ユーザー明示 OK 待ち）。
- Phase 2（`/menu` 5 カテゴリ全面再編、Market/Auction/Trade/SignShop/村人/デイリー/ハント/Raid マルチ改修）項目。

---

## 2. 手順

1. 本計画書を作成し、`docs/STATUS.md` を更新する。
2. 4 レーン並列実装（Lane 1〜3: DeepSeek V4.1 Flash 1017、Lane 4: Gemini 4 Hydrogen）。並列競合回避のため Gradle は指揮官が一括実行。
3. 全 11 対象モジュールの公式 Gradle `--rerun-tasks`（`:test` + `:jar`）と PowerShell 5.1 テストを実行し、`docs/audits/b134-gradle-test.log` へ保存。
4. `build-client-installer.ps1` でインストーラ `1.0.6`（`FuguCompanion-0.1.7-S9.jar`）を生成し、`latest.json` / `installer-manifest.json` / `packwiz` を同期。
5. **Kimi K3.1 Pro（1 セッション単独）** による独立パトロールを実行し、`docs/audits/B-134-PATROL.md` で **GO（P0=0 / P1=0 / P2=0）** を取得。
6. 検証サーバー `C:\Users\12100f\Desktop\26.2` へステージング（`platform-s0-s3.json` 更新・preflight PASS・MediaGateway 再起動）し、専用ライブ検証シナリオ `b134-phase1b` を **2 回連続 PASS**＋既存回帰 PASS＋スクショ保存（`docs/audits/b134-shots/`・`docs/audits/B-134-VERIFICATION.md`）。
7. 計画書・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` を `CLOSED` へ更新。

---

## 3. 完了条件

- [x] 全 12 モジュール Gradle `:test` / `:jar` が失敗 0・エラー 0（205 スイート / 733 テスト、`docs/audits/b134-gradle-test.log`）および PS1 検証 **148 PASS / 0 FAIL**。
- [x] `FuguClientInstaller-1.0.6.zip`（`3b20e096...`）・`latest.json`・`pins.json`・`installer-manifest.json`・`packwiz` が `FuguCompanion-0.1.7-S9.jar`（`f8de2dc8...`）で完全整合。
- [x] Kimi K3.1 Pro 独立パトロール Round 1〜3 **GO（P0=0 / P1=0 / P2=0）**（`docs/audits/B-134-PATROL.md`）。
- [x] 検証サーバー `26.2` ステージング（`deploymentId=98f443e4...`・`controlEpoch=4`・MediaGateway PID 2884 再起動）＋`b134-phase1b` **2 回連続 PASS（6/6×2）**＋回帰 PASS（`media-gateway-config` 2/2・`smoke` 7/7）＋スクショ 6 枚保存（`docs/audits/B-134-VERIFICATION.md` / `docs/audits/b134-shots/`）。未検証の実 Fabric クライアント目視項目を明記。
- [x] 本番 `26.2 - コピー`・プレイヤー DB・秘密ファイル未接触、`FuguGachaTickets.zip` 差分除外、`git diff --check` EXIT=0。
