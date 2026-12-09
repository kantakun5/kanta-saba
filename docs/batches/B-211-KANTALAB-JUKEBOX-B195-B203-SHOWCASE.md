# Batch B-211: KantaLab（かんたラボ）へ Jukebox B-195・B-203 ショーケース反映

- **状態**: `CLOSED`（**PASS**・2026-12-09）
- **作成日**: 2026-12-08
- **完了日**: 2026-12-09
- **関連バッチ**: [B-195](./B-195-JUKEBOX-HUD-CUSTOMIZER-AND-SUBSCRIPTION-IMPORT.md) / [B-203](./B-203-JUKEBOX-SEARCH-AND-SUBSCRIPTIONS.md)
- **検証記録**: [2026-12-09-B-211-kantalab-verification.md](../audits/2026-12-09-B-211-kantalab-verification.md)（証跡スクショ 9 枚: `docs/audits/2026-12-09-B-211-kantalab-shots/`）

---

## 1. ゴール / 非ゴール

### ゴール
1. `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / `https://knt5.com/progress/`）の公開カタログへ、完了済み Jukebox 大型アップデート 2 件を最上位ショーケースとして反映する：
   - **B-203（`feat-jukebox-search-and-subscriptions`）**: 5 番目のタブ「探す・連携」によるログイン不要ゲーム内曲検索（Apple カタログ / YouTube 検索・1 クリック追加＆即再生・`/jb search`）およびプレイヤー個別ローカル完結サブスク連携（Apple Music 無料マイプレイリスト登録＆公式連携 / Spotify / YouTube Music）＋実クライアント証跡 PNG 全 6 枚＋レートカード `rate-jukebox-search-subs`。
   - **B-195（`feat-jukebox-hud-customizer-and-sub-import`）**: 再生バー 5 デザイン＆ドラッグ HUD 配置エディタ（`/hud layout`・`/menu` 設定・`/jb`「同期・設定」タブ直通）および Spotify / Apple Music 公開曲・アルバム・プレイリスト URL 自動取り込み＋自動アルバム化＋厳選実クライアント証跡 PNG 6 枚＋レートカード `rate-jukebox-hud-sub-import`。
2. `/jukebox`・`/hud` のプレイヤー向けコマンド解説と、KantaLab AI 検索同義語グループ（Spotify / Apple Music / YouTube Music / サブスク / 再生バー / 曲検索）を最新仕様へ整合更新する（既存テストの互換性を 100% 維持）。
3. `mc-live-hub` 単体テスト全 PASS、独立 Read-Only コードパトロール PASS、`mc-live-hub`（`:8002`）単独の安全再起動、ローカル `:8002` および公開 `https://knt5.com/progress/`・`/api/lab/catalog`・メディア全 12 枚の HTTP 200 確認、実 Chromium Playwright E2E＋独立マルチモーダル Visual QA PASS を達成する。

### 非ゴール
- Minecraft サーバープラグイン JAR・Fabric Companion MOD・リソースパックの変更は行わない。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・`secrets/`・`.env`・他 Platform サービス（`:8000`/`:8001`/`:8003`/`:8780`）へ一切接触しない。
- 公開文面に開発内部語・バッチ ID・トークン/シークレット語・ローカルアドレス・モデル名・OP 名を含めない（`sanitizer.py` Fail-Closed 厳守）。

---

## 2. ロックした判断

- KantaLab 公開文面は `sanitizer.py` の全禁止パターン（`トークン`/`シークレット`/`OAuth`/`PKCE`/`yt-dlp`/`Companion`/`B-xxx` 等）を完全に回避し、一般プレイヤーにわかりやすい日本語表現のみを使用する。
- `_collect_commands` の `/hud` 拡張表示は `plugin.yml` 側に `layout` / `editor` が存在する場合のみ有効化し、既存テストの旧 `plugin.yml` フィクスチャ互換を壊さない。
- `mc-live-hub` 再起動は `Platform/infra/scripts/stop-platform.ps1 -Service mc-live-hub` → `start-platform.ps1` の正規手順で行い、他稼働サービスを無停止維持する。

---

## 3. 完了条件

- [x] `mc-live-hub` 全 pytest（新設 B-203/B-195 テスト含む）100% PASS（**195 passed / 0 failed**）
- [x] 独立 Read-Only コードパトロール PASS（Round 2 2 系統とも **`GO` / P0=0, P1=0, P2=0**）
- [x] `mc-live-hub`（`:8002`）単独安全再起動＋ローカル＆公開 `https://knt5.com/progress/`・`/api/lab/catalog`（`v-7c867f6f8422d56f`）・全 12/12 枚メディア HTTP 200 確認（他 Platform サービス無停止）
- [x] 実 Chromium Playwright E2E（Desktop `1440x900`・Mobile `390x844`、エラー 0・横溢れ 0）＆独立マルチモーダル Visual QA PASS（公開 UI 9 枚 **`PASS` P0=0/P1=0**・公開メディア元画像 12 枚 **`PASS` P0=0/P1=0**）
- [x] 本計画書を `CLOSED` 化し検証記録（[2026-12-09-B-211-kantalab-verification.md](../audits/2026-12-09-B-211-kantalab-verification.md)）を保存
