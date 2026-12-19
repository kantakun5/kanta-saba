# KantaLab レイド強化アップデート反映 検証記録（B-230 / B-257）

- **実施日**: 2026-12-19
- **状態**: **PASS（CLOSED）**
- **計画書**: [KANTALAB-RAID-HARDENING-UPDATES.md](../batches/KANTALAB-RAID-HARDENING-UPDATES.md)
- **反映先**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / 公開 `https://knt5.com/progress/`・ローカル `127.0.0.1:8002`）
- **対象**: B-230 レイド土台修復（抽出品保護・抽出防衛・ボス/生成・入場/換金/返金/50% 保持・保全回復）と B-257 レイド横断保護（ペット・釣り・取引・オークション・バッグ・戦闘・ダンジョン境界）
- **バックアップ**: `%LOCALAPPDATA%\Temp\opencode\b257-kantalab-backup\`（編集前 4 ファイル）
- **最終差分**: `%LOCALAPPDATA%\Temp\opencode\b257-kantalab-changes-final.diff`（写し: [2026-12-19-B-257-kantalab-changes.diff](2026-12-19-B-257-kantalab-changes.diff)、他レーンの後続変更を含む）

---

## 1. KantaLab 変更（Platform 4 ファイル・git 管理外）

1. `src/mc_live_hub/catalog/collector.py`
   - `_CURATED_BATCH_FEATURES` 先頭（B-269 より前）に最新順で追加:
     - **B-257** `id="feat-raid-boundary-protection"` / `play="combat"` / `テスト公開中` / `2026-12-19`
       - タイトル「レイド横断保護：境界保護＆持ち込み防止・抽出品保護と入場料返金、公平配分を強化（/raid・/menu）」
       - テキストのみ（shots 0）。関連コマンド `/raid,/menu,/kasegi,/fish,/bag,/trade,/auction,/pet,/craftlevel`。
     - **B-230** `id="feat-raid-foundation-repair"` / `play="combat"` / `テスト公開中` / `2026-12-19`
       - タイトル「レイド土台修復：抽出品保護・EXIT保護解除と防衛ウェーブ、ボス公平性・仮想HPを整備（/raid・/menu）」
       - 関連コマンド `/raid,/menu,/fugu,/shop`。
   - `_CURATED_BATCH_SHOT_SPECS["B-230"]` に実クライアント回帰証跡 4 枚を登録:
     - `docs/audits/2026-12-19-B-230-evidence/real-client-raid-reborn-run1/01-menu-with-raid.png`（172,700 B）
     - `docs/audits/2026-12-19-B-230-evidence/real-client-raid-reborn-run1/02-raid-lobby-gui.png`（162,108 B）
     - `docs/audits/2026-12-19-B-230-evidence/real-client-raid-reborn-run1/05-raid-boss-arena-hud.png`（1,009,531 B）
     - `docs/audits/2026-12-19-B-230-evidence/real-client-raid-menu-ui-run1/01-menu-raid-status.png`（177,372 B）
   - 説明・キャプションは公開安全（内部パス・モジュール/クラス名・バッチID・秘密・悪用手順なし）。
2. `src/mc_live_hub/services/ai_search.py`
   - `_RAID_SYNONYMS`（既存汎用レイド群の整理）と `_RAID_HARDENING_SYNONYMS` を追加し `_SYNONYM_GROUPS` へ登録。固有複合語のみで発火し、裸の「レイド」「保護」「修正」等では発火しない。固有語時は汎用レイド／経済ショップ群のみ抑制。
   - 検索確認: `境界保護`・`横断保護`・`持ち込み 防止` → B-257 1 位、`レイド バグ修正`・`レイド 不具合`・`土台修復` → B-230 1 位、`抽出品 保護`・`レイド 保護`・`レイド 強化`・`入場料 返金`・`公平 配分` → B-257/B-230 が上位 2 件。既存の料理・マップ・ボイス・オンボーディング・ガチャ等の検索 1 位を維持。
3. `tests/test_collector.py`: B-257/B-230 の curated 登録・順序・文言・日付・コマンド・公開安全・B-230 shots 完全一致/HTTP 200/`image/png`/`nosniff`/バイト一致を検証。既存件数テストを 68→70 へ追随（追加 feature のみで既存順序維持）。
4. `tests/test_ai_search.py`: 固有クエリの上位一致・裸語の非展開・既存ドメイン 1 位維持を検証。

- `lab.js` はアニメーション一覧対象外のため未変更。件数 68→70（上限 80 内）。

## 2. テスト・検証結果

- 最終状態で `pytest -q -p no:cacheprovider`（`PYTHONDONTWRITEBYTECODE=1`）: **252 passed in 51.27s**（failures/errors/skipped 0、最終ログ mtime 11:36:06 > collector/test 最終編集 11:28–11:29）。
  - ログ: [2026-12-19-B-257-kantalab-pytest.log](2026-12-19-B-257-kantalab-pytest.log)（UTF-8 変換）
- `node --check src\mc_live_hub\web\lab.js`: exit 0。
- 最終差分を再生成（`b257-kantalab-changes-final.diff`、現ファイルの blob ハッシュと一致確認）。
- 独立パトロール 4 体（Read-Only・新規）:
  - P1 collector/shots/公開安全/テスト実効性: **PASS（0/0/0）**
  - P2 AI 検索シノニム/抑制/テスト: **PASS（0/0/2）**（P2: 漢字複合語のスペース形一部未登録・カバレッジ不足のみ）
  - P3 スコープ/サービス/公開/証跡: **PASS（0/0/2）**（P2: 再起動の他レーン併走・記録手続き）
  - P4 Savant 総合: 初回 FAIL P1=1（pytest ログが他レーンの後続編集より古い）→ 最終状態で再実行・差分再生成・計画書コマンド `/shop` 追記 → 再確認 **PASS（0/0/1）**（P2: 公開文言の公開度はユーザー最終判断）
  - 記録: [2026-12-19-B-257-kantalab-patrol.md](2026-12-19-B-257-kantalab-patrol.md)

## 3. サービス・公開確認

- 共有 `mc-live-hub`（`:8002`）を `start-mc-live-hub-only.ps1 -Restart` で再起動（`.env` は読み取りのみ・未変更、cloudflared PID 16700 不変、`:8013` は別レーン用として未操作、他 Platform サービス未操作）。
- ローカル `http://127.0.0.1:8002/api/lab/catalog`・公開 `https://knt5.com/api/lab/catalog`: **HTTP 200 / features 67 件**、先頭順 **`feat-raid-boundary-protection` → `feat-raid-foundation-repair`**（B-257 shots 0、B-230 shots 4）。
- B-230 画像 4 枚はローカル・公開とも HTTP 200 / `image/png` / `X-Content-Type-Options: nosniff`、サイズ一致（172700 / 162108 / 1009531 / 177372）。公開 `https://knt5.com/progress/` は HTTP 200。
- 他レーンによる再起動後も上記 API 状態を再確認（最新 11:37 以降の公開 API で先頭 2 件・shots=4 を確認）。他レーンの feature 変更（B-253 文言等）は保持。

## 4. 保護・非破壊・残課題

- 本番サーバー・`pins.json`・本番 DB/playerdata・`secrets/`・`.env` の値・cloudflared 設定・他 Platform サービスには非接触。ゲーム本体のリポジトリ編集はこの計画/検証 docs のみ。
- バックアップ 4 ファイルは編集前のまま保全。
- 残 P2（非阻害）: 漢字複合語のスペース形一部未登録、検索テストのカバレッジ、公開文言にゲーム内ボス名/Tier 等を含む点の公開度最終判断（ユーザー確認事項）、他レーン併走によるサービス再起動の帰属記録。
