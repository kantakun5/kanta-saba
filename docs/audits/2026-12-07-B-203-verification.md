# B-203 検証・パトロール・Visual QA 監査記録

- 実施日: 2026-12-07
- 対象バッチ: [B-203-JUKEBOX-SEARCH-AND-SUBSCRIPTIONS.md](../batches/B-203-JUKEBOX-SEARCH-AND-SUBSCRIPTIONS.md)
- ブランチ: `feat/b203-jukebox-search-and-subscriptions`

## 1. 単体テスト＆JAR ビルド証跡

| モジュール | テスト結果 | 備考 |
|---|---:|---|
| `fugu-jukebox-core` | 61/61 PASS (0 fail / 0 skip) | iTunes/YouTube/Spotify/MusicKit パーサー・PKCE・`.webp`/`?sqp=` 除外・トークンマスク |
| `fugu-jukebox` | 76/76 PASS (0 fail / 0 skip) | `CatalogSearchService`・`ProtocolAuthRouter`・切断時レート制限維持・`autoPlay` |
| `fugu-companion-client` | 305/305 PASS (0 fail / 0 skip) | 5 タブ＆`DiscoverTabLayout` 6 解像度（`854x480`〜`320x200`）非重なり |
| `fugu-companion-fabric` | 155/155 PASS (0 fail / 0 skip) | ローカルストア・ループバック OAuth・クロスホスト認証リダイレクト遮断・世代ガード・`compileClientBotJava` |
| **合計** | **597/597 PASS** | `FuguJukebox.jar` / `FuguCompanion.jar` ビルド成功（`BOT_HITS=0` / `JIJ_BOT_HITS=0`） |

## 2. 独立コードパトロール（2 系統）

1. **セキュリティ・プロトコル・並行性パトロール（`agy-neon-xhigh`）**:
   - Round 1: `NO-GO`（P0: 0 / P1: 7 / P2: 5）— クロスホスト認証リダイレクト、画像寸法事前検証、切断レート制限バイパス、原子一時ファイル権限、シャットダウン時スケジューラガード、`RemoteCoverCache` epoch 競合、`JukeboxSubscriptionClient` 並行状態競合等を検出。
   - Round 2: 全 P1/P2 修正後に再審査 → **`GO`（P0: 0 / P1: 0 / P2: 0）**。
2. **UI・レイアウト・UX・Bot パトロール（`agy-neon-xhigh`）**:
   - Round 1: `NO-GO`（P0: 0 / P1: 8 / P2: 6）— 暗背景エラー色コントラスト、OAuth キャンセル＆切断時停止、`openPlaylist` 世代レース、YouTube タブ整合性、ソース切替フィルタ、狭小解像度 5 タブ省略、Bot サムネイル待機カウンタ分離等を検出。
   - Round 2: 全 P1/P2 修正後に再審査 → **`GO`（P0: 0 / P1: 0 / P2: 1）**。残存 P2 1 件（`disconnect` の `activeAuthProvider` 一致確認）も即時修正済み。

## 3. 実クライアント OpenGL 検証＆独立マルチモーダル Visual QA

- **検証スロット**: `slot-3`（`127.0.0.1:1125` / RCON `25577` / Standalone Media `8368`、`fugu-coord.ps1` 経由でリース取得＆終了時 `FuguJukebox.jar` 復元・解放）
- **Round 1 実クライアント検証**: 2 回連続 PASS → 独立 Visual QA（`gemini-4-neon-high`）にて以下を検出し全件修正：
  - Cut 02 YouTube 署名付き `?sqp=` URL が実態 `image/webp` を返していたため除外し `hqdefault.jpg` へ切替
  - Cut 06 実再生クロック進行＋非ゼロ FFT ピーク確認（必要時 0:45 シーク）＋HUD 左上配置で 3D ホログラム非干渉化
  - Cut 05 羊皮紙ガイドカード（`#ECE4D0`＋`#2B241B`）化＆未設定時の薄石無効ボタン（`McLightDisabledButton` §1.6）統一
  - 左ドック `待機中` バッジ高さ 10px 化・ステータス長い曲名省略・2px スクロールバー追加
- **Round 2 実クライアント検証（2 回連続 PASS）**:
  - Run 1 (`20261207-010518-slot-3-p7060-jukebox-discover`): `reportPass=True`, `screenshots=6`, `fuguErrors=0`, `properties/ops sha256 match=True`, `JUKEBOX_CLEANUP ok`
  - Run 2 (`20261207-010703-slot-3-p9952-jukebox-discover`): `reportPass=True`, `screenshots=6`, `fuguErrors=0`, `appleHits=8`, `ytHits=5`, `epTracks=4`, `autoPlayedTitle="C418  - Sweden - Minecraft Volume Alpha"`, `JUKEBOX_CLEANUP ok`
- **Round 2 独立マルチモーダル Visual QA（`gemini-4-neon-high` / `read_only`）**:
  - **判定: `PASS`（P0: 0 / P1: 0 / P2: 1 非ブロッカー）**
  - 全 6 カット（`01` Apple カタログ検索 / `02` YouTube 実 JPEG サムネイル 5/5 / `03` Apple Music 無料ブックマーク / `04` EP 4 曲展開 / `05` Spotify OAuth 羊皮紙ガイド＋薄石無効ボタン / `06` ライブ再生 `0:45 / 3:35`＋16 本稼働 FFT＋3D ホログラム非重複）すべて **PASS**。
