# 2026-12-19 B-264 独立パトロール記録（KantaLab Fugu Map ショーケース反映）

- **対象バッチ**: `B-264`（計画書: [B-264-KANTALAB-FUGU-MAP-SHOWCASE.md](../batches/B-264-KANTALAB-FUGU-MAP-SHOWCASE.md)）
- **対象**: Fugu Map の KantaLab（`Platform/services/mc-live-hub`）公開カタログ・AI 検索・テスト ＋ クリーン公開メディア 2 枚＋ README
- **編成**: Muse Ember 1.1 max × 3（Patrol-1/2/3）＋ `opencode-go/subq-savant-1.4-free#max` × 1（Patrol-4・異種モデル横断）＝ 並列 4 体（Read-Only・自己検証なし）＋ 全 4 体の差分再確認
- **最終判定**: **全 PASS（P0=0 / P1=0）**

## 1. 初回パトロール

| 班 | モデル | 対象・観点 | 初回判定・件数 | 主な指摘と対応 |
|---|---|---|---|---|
| Patrol-1 | Ember 1.1 max | collector の B-242 エントリ・日付/コマンド/9 ショット・テスト・キャプション・公開安全 | **PASS** `0 / 0 / 4` | P2: Web キャプション 2 件の画像即した表現 → 修正。上限 64（他班 P1 へ）・テスト精度は非ブロッキング |
| Patrol-2 | Ember 1.1 max | AI 検索シノニム・ひらがな・抑制・テスト回帰 | **FAIL** `0 / 2 / 3` | **P1×2**: 裸「パーティ」が `パーティクル/パーティ編成`、裸「ピン」が `ピン留め` に部分一致し誤展開 → 裸語除去・複合語のみ・抑制トリガー分離・`fugumap` 追加・回帰テスト追加。P2 の抑制範囲/テスト競合も反映 |
| Patrol-3 | Ember 1.1 max | 公開メディア・切り抜き完全性・キャプション・テスト強度・差分衛生 | **FAIL** `0 / 1 / 2` | **P1**: `_MAX_CURATED_FEATURES=64` に対し並行追加で辞書 66 件となり末尾 2 件が公開から脱落 → `_MAX_CURATED_FEATURES=80` へ引き上げ・全 66 件保持 assert 追加。P2 は計画書の要約表記・B-261 `/media` 辞書変更の限定注記 |
| Patrol-4 | SubQ Savant 1.4 free（異種） | 仕様一致・公開安全・横断リスク・計画書整合 | **FAIL** `0 / 1 / 5` | **P1**: 並行レーン B-261 が先頭のため実カタログでは Fugu Map が 2 番目になり計画書「先頭」と齟齬 → B-261 を押し退けず計画書を「最新グループ上位（B-261 に続く 2 番目・単独一時リポジトリでは `features[0]`）」へ是正。P2 の AI 誤爆・上限・件数/クエリ/`plugin.yml` 由来の辞書記述も反映 |

## 2. 修正内容（初回指摘への対応）

- **AI 検索**: `_FUGU_MAP_SYNONYMS` から裸の `パーティ`・`ピン` を除去（複合語 `探索パーティ`・`パーティピン`・`個人ピン`・`死亡ピン`・`座標ピン` 等のみ）。ひらがな `ぴん` を除去し複合ひらがなのみ。`fugumap` を追加。抑制トリガーを `_FUGU_MAP_SPECIFIC_SYNONYMS`（`ミニマップ`・`全体マップ`・`ウェイポイント`・`死亡地点`・`探索パーティ`・`ウェブマップ`・`3Dマップ`・`2Dマップ`・`コンパス案内バー`・`ふぐまっぷ`・`Fugu Map`・`fugumap`・`/map`・`/party` 等）へ分離し、裸の `マップ`・`地図`・`ナビ`・`コンパス` は通常展開のみで抑制を発火させない。テストで `パーティクル/パーティ編成/ピン留め/ピンク/ピンチ` が Fugu Map を 1 位にしないこと・固有クエリが一致することを検証。
- **収集上限**: `_MAX_CURATED_FEATURES` 64→**80**。並行反映（B-261/B-253）を含む `_CURATED_BATCH_FEATURES` 66 件全件が公開カタログに残ることを assert（末尾 `feat-fixed-traders`/`feat-soundboard` を含む）。
- **キャプション**: Web 3D パネル＝「地形や建造物を立体的に確認でき、プレイヤーの動きも3Dで同期します。」、Jukebox タブ＝「再生中の曲がないときの画面で、仲間と一緒に音楽を同時再生できます。」へ更新しテスト同期。
- **計画書**: 順序（B-261 に続く 2 番目・単独時 `features[0]`）・66 件/上限 80・`/map`・`/party` は `fugu-map` の `plugin.yml` 由来で `_COMMAND_JA_GLOSSARY` 非変更（B-261 の `/media` 辞書変更は別レーン）・FPS/ms 表示許容を反映。

## 3. 差分再確認（4 体）

| 班 | 判定・件数 | 確認要点 |
|---|---|---|
| Patrol-1 | **PASS** `0 / 0 / 0` | キャプション 2 件が画像・テスト・detail と一致、B-242 9 件タプル一致、66 件全件保持、非弱体化、保護対象非接触 |
| Patrol-2 | **PASS** `0 / 0 / 3` | 裸語除去・複合語・抑制トリガー分離・`fugumap` 動作、固有クエリ 1 位・誤爆クエリ非 1 位、既存 B-262/B-239/B-253/B-261 回帰なし。P2 は `なび` のひらがな正規化対称性など非ブロッキング |
| Patrol-3 | **PASS** `0 / 0 / 3` | `_MAX_CURATED_FEATURES=80`・独立集計 66 件・末尾 B-110C/B-101 保持、テスト 66/順序固定、メディア 9 枚・キャプション・SHA/寸法・切り抜き無加工、計画書整合 |
| Patrol-4 | **PASS** `0 / 0 / 1` | 前回 P1 順序解消、誤爆 5 クエリ非展開、上限・件数・クエリ・`plugin.yml` 記述解消、公開安全・保護対象非接触。P2 は `なび` 正規化の非対称（任意、非ブロッキング） |

## 4. 確認ファイル一覧

- `docs/batches/B-264-KANTALAB-FUGU-MAP-SHOWCASE.md`
- `docs/audits/2026-12-19-B-264-kantalab-shots/`（`README.md` / `web-map-3d-pane.png` / `web-map-jukebox-tab.png`）
- `docs/audits/2026-12-19-B-242l-evidence/`（公開メディア 7 枚の出典）
- 外部 Platform `services/mc-live-hub`: `src/mc_live_hub/catalog/collector.py` / `src/mc_live_hub/services/ai_search.py` / `tests/test_collector.py` / `tests/test_ai_search.py`
- 参照: `docs/audits/2026-12-18-B-242j-evidence/05-web-map-3d-2d.png`・`05d-web-map-tab-jukebox.png`、`fugu-map/src/main/resources/plugin.yml`、バックアップ `%LOCALAPPDATA%\Temp\opencode\b264-kantalab-backup\`
