# B-165 — FuguJukebox `main` 正式移植・マイクラ純正石 UI v2 刷新・他プレイヤー同期聴取（Listen Along）＆全 14 カット実機検証

- 作成: 2026-12-06
- 状態: **CLOSED**（2026-12-06 完了 — [検証レポート](../audits/2026-12-06-B-165-verification.md) / [Visual QA R3 無条件 GO](../audits/2026-12-06-B-165-visual-qa.md) / [Final Patrol R3 GO](../audits/2026-12-06-B-165-patrol-r3.md)）
- ブランチ / worktree: `feat/b165-jukebox-main-sync`（レーン: `ses-b165-jukebox-main-sync`）
- 対象モジュール: `fugu-jukebox-core`（新規）, `fugu-jukebox`（新規）, `fugu-media-gateway`, `fugu-media-bridge`, `fugu-companion-client`, `fugu-companion-fabric`, `settings.gradle.kts`, `distribution/scripts/`
- 参照正本: [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md)（v2 案C `/menu` 準拠・非ネオン） / 移植元仕様: `b130-b132-complete` (`B-131`)

---

## 1. ゴール / 非ゴール

### ゴール
1. **`main` 正式移植（40 → 42 モジュール）**: `b130-b132-complete`（`quiet-wolf`）で検証済みだった `fugu-jukebox-core`・`fugu-jukebox`・`fugu-media-gateway` Jukebox 配信・`fugu-companion-fabric` Jukebox 機能を、現在の最新 `main`（Combat Reborn / Shop 3D / Raid Reborn / Market Phase 1〜3 / Enchant 2048 Wave 3A）へ安全かつ無損失で移植する。
2. **マイクラ純正石 UI v2 全面刷新**: 旧 Notion 白 UI を全廃し、`McUiPalette` / `McGuiChrome`（`MINECRAFT-UI-DESIGN-SYSTEM.md` v2）へ統一。実機 Visual QA（2026-12-06）の P2 指摘（ボタン質感混在・`ジャケ再` 略語・`LOW_SHELF` 英語表記・`DONE:` 混在・オーディオ設定見出しロケール不統一・EQ プリセット視認性・PRE/バンド縮尺分離）も一括解消する。
3. **他プレイヤー同期聴取（Listen Along / 同期再生）新設**: 他プレイヤーが再生中または聴取中の曲へ 1 クリック／コマンドで同期聴取し、プレイヤー間で曲・位置・一時停止・再開・シーク・アルバム進行を厳密に同期する。
4. **抜け漏れゼロの全機能実機証跡（14 カット）**: 設置再生・背負い三人称・ホットバー満杯トースト・モブヘドバン・同期聴取（近距離 3D / 遠距離 2D）・新 UI 全 4 タブ・純正オーディオ設定・実マルチ 2 人 TAB 一覧・バニラレコード割り込み・非 MOD チェスト GUI の全 14 カットを実 Minecraft 26.2（OpenGL）で撮影し、独立パトロール＆独立 Visual QA 全合格とする。

### 非ゴール
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit、本番プレイヤー DB は一切触らない。
- `fugu-command-hub`（`/menu` 導線）は稼働中 `ses-b163` との競合回避のため本バッチでは変更しない（`/jb`・`K` キー・設置ブロック `Ctrl+Shift+右クリック` で完結）。
- 作業ブランチ上では `docs/STATUS.md` と `docs/NEXT-CONTEXT.md` を編集しない（`merge` 統合時に更新）。
- `b130-b132-complete` の他機能（旧 Raid・旧 Hub・旧 156 バグ修正・廃止 `fugu-server-shop`）は一切持ち込まない。

---

## 2. ロックした判断（ユーザー確定仕様 2026-12-06）

| 項目 | 確定仕様 |
|---|---|
| **同期聴取の範囲と音響** | **全サーバー距離無制限（別ディメンション含む）で同期聴取可**。ホストの音源と**同ワールドかつ 48m 以内は 3D 空間音**、**48m 超または別ワールドでは自動で 2D ステレオ直結同期**へシームレス切替。音量は「他人のジュークボックス（`othersVolume`）」、EQ は他人用 EQ（未編集時は自分 EQ 継承）＋再生者 EQ バイパスを適用。 |
| **同期聴取の許可設定と終了挙動** | **既定 ON（`allowSyncListen=true`、Tab 4 設定＆`/jb sync allow\|deny` で拒否可）**。ホストのアルバム次曲進行・一時停止・再開・シーク・背負い切替へ即時追従し、**ホストの曲停止・ブロック破壊・ログアウト・許可 OFF 時は即座に同期聴取を自動解除＋日本語トースト通知**。 |
| **同期ズレ補正と競合挙動** | サーバー時計基準でローカル再生時計との**ズレ >300ms 検知時に自動再同期シーク**（連続シーク防止クールダウン 1.5s 付き）。**自分がジュークボックス再生中に同期聴取を開始したら自分の設置/背負い再生を自動停止**（逆に同期中に自分が再生開始したら同期を自動解除）。 |
| **間接聴取の解決（チェーン保護）** | ホスト B が他人のジュークボックス A を聴取中でも、C が `/jb listen B` で B の聴いている実セッション A へ自動解決（最大 4 ホップ・循環遮断・許可設定チェック付き）。 |
| **UI デザイン基準** | `MINECRAFT-UI-DESIGN-SYSTEM.md` v2 厳守。`442×256` 浮遊 2 コンテナ（左スリムドック＋右石棚＋上端クリエイティブ式タブ `McCreativeTabButton`＋`McLightDisabledButton`＋`stone.png` 微細石目＋トウヒ木ヘッダ＋羊皮紙カード＋純正紫枠ツールチップ）。ネオン・旧 Notion 白 UI は完全禁止。 |
| **セキュリティ不変条件（`B-131` 継承）** | `SafeEgressProxy` SSRF/DNS Rebinding 遮断、`JukeboxRegistry` 背負い Exactly-Once、Header-only HMAC 鍵分離トークン、厳密 Range/symlink 遮断、Mob ヘドバン deny-by-default 非干渉、バニラレコード割り込み状態機械、クライアント `src/clientBot/` 本番 JAR 混入 0 件（`BOT_HITS=0`）。 |
| **並列運用** | 専用 worktree（`feat/b165-jukebox-main-sync`）で着手。`fugu-companion-*` 重複中の `B-158`/`B-164` とは `merge` リース経由で順次クリーン統合。検証スロットは `slot-2`/`slot-3` を `fugu-coord.ps1` 経由で使用。 |

---

## 3. プロトコル＆モジュール設計

### 3.1 `fugu-jukebox-core`（純 Java 25）
- `PlayerJukeboxSettings`: `boolean allowSyncListen` 追加（既定 `true`、既存 JSON 欠落時も `true` 互換）。
- `SyncDriftController`: サーバー時計オフセット EMA 推定＋`>300ms` ドリフト検知＋`1500ms` 再同期デバウンスを純 Java 状態機械として実装（単体テスト完備）。
- `StereoSpatializer`: `computeSyncAwareGains(..., boolean syncListen, boolean sameWorld, double distanceMeters, double maxRangeMeters)` 追加（`<=48m` 同ワールド時は 3D 空間、`>48m` または別ワールド時は 2D ステレオ直結、境界スムーズ補間）。
- `JukeboxProtocol`: `v=1` 後方互換拡張。
  - C2S 追加: `SYNC_LISTEN` (`hostUuid`), `SYNC_STOP`, `SYNC_ALLOW_TOGGLE` (`allow`)
  - S2C 追加/拡張:
    - `SESSION_UPSERT`: `syncListen`, `syncHostUuid`, `syncHostName`, `syncSeq` 追加
    - `SYNC_STATE`: `{ active, hostUuid, hostName, sessionId, spatialMode }` (`"3D"` / `"2D"` / `"NONE"`)
    - `SYNC_TARGETS`: オンラインの同期可能プレイヤー一覧（`allowSyncListen=true` の再生中/聴取中プレイヤー、カバーハッシュ・曲名・アーティスト・距離・同ワールド有無・同期人数、**トークン非搭載 JB-05 厳守**）
    - `SYNC_CLOCK`: 1Hz 同期時計ハートビート `{ sessionId, serverNowMs, positionMs, paused, syncSeq }`

### 3.2 `fugu-jukebox`（Paper 26.2 プラグイン）
- `SyncListenService`: `listenerToHost` 管理・チェーン解決（最大 4 ホップ/循環防止）・許可チェック・ホスト停止/切断/許可 OFF 時の即時解除とリスナー一覧返却。
- `PlaybackManager`: 同期リスナーを該当 `PlaybackSession` の配信対象へ統合（距離外・別ワールドでも `SESSION_UPSERT` / `VIZ_BUNDLE` / `SYNC_CLOCK` / 個別 Bearer トークンを配信）、自分の再生開始⇔同期開始の相互自動停止/解除、`ListeningRosterService`（TAB）へ同期リスナーも登録、`SYNC_TARGETS` 1Hz 配信。
- `JukeboxCommand`: `/jb listen <player>`（別名 `/jb sync <player>`）、`/jb unlisten`（別名 `/jb sync off`）、`/jb sync allow|deny|status` 追加。
- `JukeboxOpHubPanelProvider` は `main` 未導入の旧 Hub パネル API 依存のため移植対象から除外（独立維持）。

### 3.3 `fugu-media-gateway` / `fugu-media-bridge` / `stage-prod-26.2.ps1`
- `HttpRangeParser`, `JukeboxMediaHandler`, `JukeboxReadToken`, `MediaGatewayMain` 3 スレッド分離＋`--jukebox-root` を `main` へ統合。
- `stage-prod-26.2.ps1` の `-StageNext` へ `FuguJukebox.jar` 配備を追加、`-StageS9` の `start-gateway.bat` へ `--jukebox-root "%~dp0..\plugins\FuguJukebox\media"` を追加。

### 3.4 `fugu-companion-client` & `fugu-companion-fabric`（マイクラ純正石 UI v2）
- `JukeboxLayoutMath`（`fugu-companion-client` 純 Java）: `442×256` 2 コンテナ（左ドック `134×256`＋ギャップ `4px`＋右棚 `304×256`）と各タブ領域・HUD 領域の決定論レイアウト計算＋単体テスト。
- `JukeboxUiLabels`（`fugu-companion-client` 純 Java）: フィルタ日本語名（`ローシェルフ`/`ピーキング`/`ハイシェルフ`）、取込ステータス日本語化（`待機中`/`ダウンロード中`/`解析中`/`ジャケット検索`/`取込完了`/`エラー`）、`ジャケ再取得`、`0.5dB` 表記統一。
- `JukeboxSettingsScreen`: `McGuiChrome`＋`McUiPalette` 完全準拠。上端クリエイティブ式 4 タブ（`ライブラリ` / `アルバム` / `イコライザー` / `同期・設定`）。
- `JukeboxNowPlayingHud`: `McGuiChrome.drawTexturedContainerPanel` 石パネル HUD（中央左・既存 Combat/Raid/Slot/Market HUD 非衝突・`自分`/`背負い`/`他: <名>`/`同期(3D): <名>`/`同期(2D): <名>` バッジ・16 本ビジュアライザー）。
- `JukeboxAudioEngine`: `SyncDriftController` による `>300ms` 自動再同期シーク＋48m 境界 3D↔2D シームレス切替。
- `SoundOptionsScreenMixin`: `options.fugu.jukebox.header` 翻訳キー化で日英混在を完全解消。
- `PlayerTabOverlayMixin`: マイクラ暗石チップ＋8×8 ミニカバー＋8 本ミニビジュアライザー。

---

## 4. レーン分割（並列実装・ファイル非重複）

| 波 | レーン | 担当 | 所有ファイル・責務 |
|---|---|---|---|
| Wave A | **Lane 1** | 爆速実装係 #1 (Hydrogen) | `settings.gradle.kts`, `fugu-jukebox-core/**`, `fugu-jukebox/**`, `fugu-media-gateway/**`, `fugu-media-bridge/**`, `distribution/scripts/stage-prod-26.2.ps1`（移植＋Sync Listen サーバー/コア実装＋単体テスト） |
| Wave A | **Lane 2** | 爆速実装係 #2 (Hydrogen) | `fugu-companion-client/src/*/dev/fugu/companion/client/jukebox/**`（純 Java UI レイアウト数学 `JukeboxLayoutMath`・日本語ラベル `JukeboxUiLabels`・`HudLayoutCalculator` 整合＋単体テスト） |
| Wave B | **Lane 3** | 爆速実装係 #3 (Hydrogen) | `fugu-companion-fabric/build.gradle.kts`, `src/main/.../jukebox/**`, `src/client/.../jukebox/**`, `FuguCompanionClient.java`, mixins 3 本, `lang/ja_jp.json`, `lang/en_us.json`（マイクラ純正石 UI v2 全面刷新＋Sync Audio Engine＋単体テスト） |
| Wave B | **Lane 4** | 爆速実装係 #4 (Hydrogen) | `distribution/live-test/scenarios/b165-jukebox-sync.mjs`（2-Bot 総合ライブ検証シナリオ） |
| Wave C | **Lane 5** | 爆速実装係 #5 (Hydrogen) | `fugu-companion-fabric/src/clientBot/.../JukeboxV2BotScenario.java`, `FuguClientBotMod.java`, `distribution/scripts/real-client-test.ps1`（実マルチ 14 カット自動撮影シナリオ実装＆2 連続実行） |
| Wave D | **検証** | 独立パトロール (Neon agy) ＋ 独立 Visual QA (Opus 5.5) | 全モジュールコード監査・ログ照合・全 14 枚実画像目視 QA（P0=0 / P1=0 まで修正） |

---

## 5. 全 14 カット実機スクリーンショット網羅計画（抜け漏れゼロ）

| # | ファイル名 | 検証内容 |
|---:|---|---|
| 1 | `01-world-placed-and-hud.png` | 設置ジュークボックス＋上部 3D 回転ジャケット＆曲名/アーティスト＋新マイクラ石パネル HUD（16 本ビジュアライザー） |
| 2 | `02-backpack-third-person.png` | **背負いジュークボックス（三人称視点）** — 背中 `ItemDisplay`＋頭上 3D 回転ジャケット＋HUD「背負い」バッジ |
| 3 | `03-backpack-hotbar-full-toast.png` | 背負い時ホットバー満杯拒否（`「ホットバーを開けてください」` 実機トースト） |
| 4 | `04-mob-headbang-world.png` | モブのヘドバン（設置ジュークボックス横でブタがビート同期首振り・ホップ） |
| 5 | `05-sync-listen-3d-near.png` | **他プレイヤー同期聴取（48m 以内・3D 空間）** — `fugubot2` 再生へ同期中の `同期(3D): fugubot2` HUD＋ホスト設置ジュークボックス |
| 6 | `06-sync-listen-2d-far.png` | **他プレイヤー同期聴取（48m 超・2D ステレオ自動切替）** — 60m+ 遠方で `同期(2D): fugubot2` HUD 継続同期 |
| 7 | `07-ui-tab1-library.png` | 新マイクラ純正石 UI Tab 1「ライブラリ」（左ドック＋上端タブ＋URL 入力＋曲一覧＋「ジャケ再取得」＋正確ページ表記） |
| 8 | `08-ui-tab2-album.png` | 新マイクラ純正石 UI Tab 2「アルバム」（アルバム一覧＋収録曲一覧＋明示削除ボタン） |
| 9 | `09-ui-tab3-eq.png` | 新マイクラ純正石 UI Tab 3「イコライザー」（全 8 プリセット＋10 バンド非フラット曲線＋PRE 分離目盛り＋日本語フィルタ名） |
| 10 | `10-ui-tab4-sync-settings.png` | 新マイクラ純正石 UI Tab 4「同期・設定」（2 系統音量＋ヘドバン＋同期許可 ON/OFF＋オンライン同期一覧 `fugubot2`） |
| 11 | `11-sound-options-sliders.png` | Minecraft 純正オーディオ設定画面（ロケール統一見出し＋2 スライダー完全表示） |
| 12 | `12-tab-overlay-multiplayer.png` | 実マルチ TAB プレイヤー一覧（`fugubot1` 同期聴取＋`fugubot2` ホストの両名に 8×8 ミニカバー＋8 本ビジュアライザーチップ） |
| 13 | `13-vanilla-disc-interrupt-hud.png` | バニラレコード割り込み状態 HUD（`Minecraft Disc (EQ有効)`） |
| 14 | `14-fallback-chest-gui.png` | 非 MOD フォールバックチェスト GUI（`/jb fallback` 閲覧確認） |

---

## 6. 完了条件

1. 全 6 対象モジュール（`fugu-jukebox-core`, `fugu-jukebox`, `fugu-media-gateway`, `fugu-media-bridge`, `fugu-companion-client`, `fugu-companion-fabric`）の単体テスト全実行 100% PASS（`BOT_HITS=0` / `JIJ_BOT_HITS=0` 確認）。
2. 2-Bot ライブ検証 `b165-jukebox-sync` **2 回連続 PASS**（`slot-2`/`slot-3`、`fuguOrVia=0`）。
3. 実クライアント自動 Bot `jukebox-v2` **2 回連続 PASS**（`slot-2`/`slot-3`＋`gui-client`、全 14 枚 `1280×720`・欠損マゼンタ 0 px）。
4. 独立パトロール（Gemini 4 Neon agy）**GO（P0=0 / P1=0）** ＆ 独立 Visual QA（Claude Opus 5.5・全 14 枚実画像目視）**GO（P0=0 / P1=0）**。
5. `docs/audits/2026-12-06-B-165-*.md` および証拠スクショ 14 枚を保存、`merge` リース経由で `main` へ統合後 `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新＆本計画書 `CLOSED` 化。
