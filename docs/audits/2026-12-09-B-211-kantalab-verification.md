# Batch B-211 検証記録: KantaLab へ Jukebox B-195・B-203 ショーケース反映

- **判定**: **CLOSED（PASS）**
- **実施日**: 2026-12-09
- **対象サービス**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（`http://127.0.0.1:8002` → `https://knt5.com/progress/`）
- **関連バッチ**: [B-211](../batches/B-211-KANTALAB-JUKEBOX-B195-B203-SHOWCASE.md) / [B-203](../batches/B-203-JUKEBOX-SEARCH-AND-SUBSCRIPTIONS.md) / [B-195](../batches/B-195-JUKEBOX-HUD-CUSTOMIZER-AND-SUBSCRIPTION-IMPORT.md)

---

## 1. 実装・反映サマリー

1. **注目機能カード 2 件追加（`collector.py`）**
   - `feat-jukebox-search-and-subscriptions`（`2026-12-07` / `play=social` / 証跡 PNG 6 枚）: 5 タブ目「探す・連携」、ログイン不要 Apple カタログ / YouTube 楽曲検索、1 クリック `＋追加` / `▶再生`、`/jb search`、プレイヤー個別ローカル完結サブスク連携（Apple Music 無料マイプレイリスト登録＆MusicKit / Spotify / YouTube Music）。
   - `feat-jukebox-hud-customizer-and-sub-import`（`2026-12-06` / `play=social` / 証跡 PNG 6 枚）: 再生バー 5 デザイン＆HUD 自由配置エディタ（`/hud layout`・`/menu` 設定・`/jb`「同期・設定」タブ「再生バー編集」）、拡縮 `50〜130%`・透過 `20〜100%`・16 本波形、Spotify / Apple Music 公開 URL 自動取り込み＆自動アルバム化。
2. **コマンド・レート・AI 検索整合**
   - `/jukebox`: 一般 21 サブコマンド（`search` 含む、`admin`/`reload` 除外）。
   - `/hud`: `plugin.yml` に `layout`/`editor` が存在する環境でのみ `/hud [layout|editor|money toggle|stats toggle]` へ昇格（OP 専用 `performance` 除外、旧フィクスチャ互換維持、`fallback_repo_path` 対応）。
   - レート: `rate-jukebox-search-subs`・`rate-jukebox-hud-sub-import` を新設し、`rate-jukebox-sync` を `5タブ石造りUI` へ動的更新。
   - AI 検索（`ai_search.py`）: ジュークボックス同義語群へ楽曲検索・サブスク連携・再生バー語彙を追加（汎用語 `"探す"`・単独 `"apple"` を排除し他機能検索の誤乗っ取りを防止）。

---

## 2. 品質ゲート実績

| ゲート | 結果 | 実測詳細 |
|---|---|---|
| 単体テスト（`mc-live-hub`） | **PASS** | `pytest tests/ -q`: **195 passed / 0 failed**（B-203/B-195 カタログ・12 枚メディア・`/hud` 互換＆昇格・OP 除外・AI 検索誤爆防止回帰テスト含む） |
| 公開安全検査（`sanitizer.py`） | **PASS** | 全カタログ・同義語・ライブ API で違反 **0 件**（バッチ ID・内部モジュール名・`OAuth`/`PKCE`/`yt-dlp`/`Companion`/`SQLite`/`Neon`/トークン/シークレット/OP 名/ローカルアドレスすべて非露出） |
| 独立 Read-Only コードパトロール（Round 2 / 2 系統） | **GO** | 2 系統とも **`GO`（P0: 0 / P1: 0 / P2: 0）**（Round 1 指摘の汎用語誤爆・`/hud` 互換分岐・UI ラベル統一・`:8002` 最新反映・5 タブ区切りを全件解消） |
| 単独再起動＆公開疎通 | **PASS** | `mc-live-hub`（`:8002`）のみ単独再起動（他 Platform サービス無停止）。`https://knt5.com/progress/` HTTP 200、公開/ローカル `/api/lab/catalog` 一致（`v-7c867f6f8422d56f` / HTTP 200）、B-203/B-195 メディア全 **12/12 枚 HTTP 200 / `image/png` / `nosniff`** |
| 公開 AI 検索実測 | **PASS** | `SpotifyやApple Musicの曲検索` → Jukebox 案内（HTTP 200）、`ショップで商品を探す` → `/shop`・`/fugushop` 案内（HTTP 200・誤乗っ取りなし） |
| 実 Chromium Playwright E2E | **PASS** | Desktop `1440x900` ＆ Mobile `390x844` で `consoleErrors=0` / `pageErrors=0` / `failedReqs=0` / 横溢れ `false`、証跡 9 枚採取 |
| 独立マルチモーダル Visual QA ①（KantaLab UI 全 9 枚） | **PASS** | `gemini-4-neon-high` (`read_only`) による全 9 枚直接ピクセル目視: **`PASS`（P0: 0 / P1: 0 / P2: 1）** |
| 独立マルチモーダル Visual QA ②（公開メディア元画像 全 12 枚） | **PASS** | `gemini-4-neon-high` (`read_only`) による全 12 枚直接ピクセル目視: **`PASS`（P0: 0 / P1: 0 / P2: 2）**、OP 名・ボット名・機密・エラー映り込み **0 件** |

---

## 3. 証跡スクリーンショット一覧（全 9 枚）

ディレクトリ: `docs/audits/2026-12-09-B-211-kantalab-shots/`

1. `01-desktop-b203-b195-cards.png` — デスクトップ一覧での B-203・B-195 注目機能カード表示
2. `02-desktop-b203-drawer.png` — B-203 詳細ドロワー＆6 枚サムネイルギャラリー
3. `03-desktop-b203-lightbox.png` — B-203 ライトボックス拡大表示
4. `04-desktop-b195-drawer.png` — B-195 詳細ドロワー＆6 枚サムネイルギャラリー
5. `05-desktop-commands-jb-hud.png` — コマンドタブの `/hud`（`layout|editor` あり・`performance` なし）＆`/jukebox`（`search` あり・`admin`/`reload` なし）
6. `06-desktop-rates-jukebox.png` — 確率・数値タブのジュークボックス関連カード
7. `07-desktop-ai-search-jukebox.png` — AI 検索のジュークボックス連携回答表示
8. `08-mobile-b203-card.png` — モバイル幅（`390x844`）でのカード表示（横溢れなし）
9. `09-mobile-b203-drawer.png` — モバイル幅（`390x844`）での詳細ドロワー＆3×2 ギャラリー表示

---

## 4. 保護対象・並列安全性確認

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）、`distribution/client-installer/pins.json`、`secrets/`、`.env`、他 Platform サービスへは一切非接触。
- `C:\Users\12100f\Desktop\じさく` の `main` 上にある他セッション作業中の未コミット変更（`combat-studio` モーション等）および他バッチ文書（B-202 / B-212）へは一切干渉せず、B-211 計画書・検証記録・証跡のみ記録した。
