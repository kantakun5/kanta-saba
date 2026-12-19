# KantaLab 反映: レイド土台修復（B-230）・横断保護（B-257）アップデート

- **状態**: `CLOSED PASS`（2026-12-19 完了。Platform 4 ファイル・pytest 252 passed・node check PASS・独立パトロール 4 体 P0=0/P1=0・ローカル/公開 API と `https://knt5.com/progress/` 反映確認。[検証記録](../audits/2026-12-19-B-257-kantalab-verification.md)）
- **作成日**: 2026-12-19
- **指示**: ユーザー指示「今回の変更と更新をカンタラボに反映して」（2026-12-19）
- **反映先**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / 公開 `https://knt5.com/progress/`・ローカル `127.0.0.1:8002`）
- **対象更新**: [B-230 レイド土台修復](../batches/B-230-RAID-HARDENING-AND-CORE-BUGFIXES.md)（CLOSED PASS・main 統合済み）、[B-257 レイド横断保護](../batches/B-257-RAID-BOUNDARY-PROTECTION-CROSS-MODULE.md)（CLOSED PASS・検証完了）
- **保護（厳守）**: 本番サーバー・`pins.json`・本番 DB/playerdata・`secrets/`・`.env` の値・他 Platform サービス・稼働中の共有 `mc-live-hub`（検証完了まで再起動しない）には触らない。Platform は git 管理外のため、編集前に対象ファイルをバックアップし、他レーンの追加分は保持する。

---

## 1. ゴール

1. KantaLab の curated feature に **B-257（レイド横断の保護・隔離アップデート）** と **B-230（レイド土台修復）** を最新順で追加し、公開ページの機能一覧・詳細・検索から見えるようにする。
2. 説明・仕様は公開安全な日本語で記載し、内部パス・バッチ内部技術語・秘密情報・プレイヤーに不適切な攻略詳細を含めない。
3. B-230 には既存の実クライアント検証スクリーンショット（`docs/audits/2026-12-19-B-230-evidence/`）を流用してカードサムネイルを表示する。B-257 は UI 変更を伴わない保護改善のためテキストカード（スクリーンショットなし）とする。
4. AI 検索でレイド修正・保護・返金・抽出品保護・公平配分などの語から新 feature に到達できるよう、専用シノニムと回帰テストを追加する（汎用語の誤爆を起こさない）。
5. `pytest` 全件・`node --check` PASS、専用一時インスタンスで API/ページを確認後、通常 `.env` の共有 `mc-live-hub` を再起動し、公開 `https://knt5.com/progress/` と API に反映されていることを確認する。

## 2. 非ゴール

- 新しい画像・アニメーションの生成、既存メディアの差し替え。
- ゲーム本体・リソースパック・スロット・本番環境の変更。
- 他レーンが KantaLab に追加した feature の削除・並べ替え・変更。
- `.env`・cloudflared・他 Platform サービス（`:8000`/`:8001`/`:8003`/`:8780` 等）の操作。

## 3. 変更設計（Platform 5 ファイル）

1. `src/mc_live_hub/catalog/collector.py`
   - `_CURATED_BATCH_FEATURES` の先頭（B-269 より前）に `"B-257"` と `"B-230"` を追加。
     - B-257: `id="feat-raid-boundary-protection"`, `play="combat"`, `stage="テスト公開中"`, `stage_class="is-blue"`。タイトル・サマリー・詳細・specs 4 件で、レイド境界・保護区域でのペット/釣り/売却/水槽/取引/オークション/バッグ/戦闘/換金・入場料・返金の保護、通常世界の従来操作維持を公開安全に説明。
     - B-230: `id="feat-raid-foundation-repair"`, `play="combat"`, `stage="テスト公開中"`, `stage_class="is-blue"`。抽出品保護・抽出防衛・EXIT 保護・ボス/ギミック・ダンジョン生成/公平配分・入場/返金/換金の保全・50% 保持・停止/再起動からの回復を公開安全に説明。
   - `_CURATED_BATCH_DATES`: `"B-257": "2026-12-19"`, `"B-230": "2026-12-19"`。
   - `_CURATED_BATCH_COMMANDS`: B-257 は `/raid`, `/menu`, `/kasegi`, `/fish`, `/bag`, `/trade`, `/auction`, `/pet`, `/craftlevel` 等（有効コマンドのみ採用される）、B-230 は `/raid`, `/menu`, `/fugu`, `/shop`。
   - `_CURATED_BATCH_SHOT_SPECS["B-230"]`: `docs/audits/2026-12-19-B-230-evidence/real-client-raid-reborn-run1/01-menu-with-raid.png`, `.../02-raid-lobby-gui.png`, `.../05-raid-boss-arena-hud.png`, `docs/audits/2026-12-19-B-230-evidence/real-client-raid-menu-ui-run1/01-menu-raid-status.png` の 4 枚と公開安全なキャプション。B-257 は登録なし。
2. `src/mc_live_hub/services/ai_search.py`
   - レイド保護・修正専用のシノニムグループ `_RAID_HARDENING_SYNONYMS` を追加（`_SYNONYM_GROUPS` へ登録）。例: `レイド バグ修正`, `レイド 不具合`, `レイド 保護`, `レイド 強化`, `境界保護`, `横断保護`, `持ち込み 防止`, `抽出品 保護`, `入場料 返金`, `公平 配分` など、固有複合語のみ。汎用の `レイド`・`保護`・`修正` 単独では発火させない。
   - 固有語検索で新 feature が上位に来るようにし、既存の料理/マップ/ボイス/ガチャ等の検索を阻害しない。
3. `tests/test_collector.py`: B-257 テキスト feature、B-230 shots 付き feature、最新順、日付・コマンド・公開安全、`_CURATED_BATCH_SHOT_SPECS["B-230"]` の完全一致を検証するテスト 2 件を追加。
4. `tests/test_ai_search.py`: レイド保護/修正系クエリで B-257/B-230 が上位に出ること、汎用語クエリで誤爆しないことを検証するテストを追加。
5. `lab.js` はアニメーション一覧対象外（静止画・テキストのみ）のため変更しない。

## 4. 手順

- 編集前バックアップ: `%LOCALAPPDATA%\Temp\opencode\b257-kantalab-backup\` へ対象 4 ファイル（collector.py / ai_search.py / test_collector.py / test_ai_search.py）を退避。
- 実装は `ember-max` へ委譲。他レーンとの同時編集に注意し、バックアップからの丸ごと復元はしない。
- `PYTHONDONTWRITEBYTECODE=1 C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider`（`services/mc-live-hub`）全件 PASS、`node --check src/mc_live_hub/web/lab.js` PASS。
- 専用一時インスタンス（別ポート）で `/api/lab/catalog` に両 feature と B-230 画像 4 枚が HTTP 200 で配信されることを確認後、共有 `mc-live-hub`（`:8002`）を `.env` 不変で再起動し、公開 API/ページを確認。検証後、一時インスタンスは停止。
- 独立パトロール（Read-Only）で変更差分・テスト・公開安全を確認、`docs/audits/` に検証記録を保存し本計画書を `CLOSED PASS` 化する。

## 5. 完了条件

- [x] B-257/B-230 の curated feature 2 件と B-230 shots 4 枚、AI 検索シノニム・テストを追加（Platform 4 ファイルのみ、他レーン変更を保持）。
- [x] `pytest` 全件 PASS（252 passed in 51.27s、最終状態で再実行）、`node --check` PASS。
- [x] 一時インスタンス／共有 `mc-live-hub` の API と公開 `https://knt5.com/progress/` で両 feature が確認できる（B-230 画像 4 枚 HTTP 200 / image/png / nosniff、公開 `/progress/` 200）。
- [x] 独立パトロール P0=0/P1=0（P4 Savant 初回 P1 は最終テスト再実行で解消・再確認 PASS）、検証記録・計画書 CLOSED 化。
- [x] 本番・`.env` 値・秘密・他サービス未変更（cloudflared PID 16700・:8013 不変）。
