# B-270: knt5.com/fugu・/fugu/slot.html 紙ノート調デザイン磨き込み

- **状態**: `静的監査修正版 / 着工・公開保留`
- **作成日**: 2026-12-19
- **対象**: 外部 `C:\Users\12100f\Desktop\Platform\services\site-hub`（Git管理外。稼働ツリーへの直書きは不可。対象は `/fugu`・`/fugu/slot.html` と、その共通 CSS のみ）
- **変更対象ファイル**: `src/site_hub/web/fugu.html`、`src/site_hub/web/slot.html`、`src/site_hub/web/site.css`（`index.html`・`projects.html`・`base.css`・`tokens.css`・`fugu-client.js`・`main.py`・`config.py`・`tests/test_site_hub.py` は変更不可）
- **設計メモ**: [2026-12-19-B-270-design.md](../audits/2026-12-19-B-270-design.md)
- **作業ブランチ / worktree**: `feat/b269-fugu-page-current` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b269-fugu-page-current`（B-269 の続きとして同一レーンで実施）
- **保護境界**: 本番 `26.2 - コピー`・`pins.json`・秘密・他 Platform サービス・cloudflared・KantaLab は未変更。B-269 の必須トークン・禁止語・ナビ正本・JS ID・アンカー・参加方針を維持する。

---

## 1. ユーザー確定仕様（2026-12-19 確認済み）

| 項目 | 確定内容 |
|---|---|
| 対象範囲 | **`/fugu` と `/fugu/slot.html` に集中**（トップ `/`・`/projects`・他サービス・共有デザインシステム本体は変更しない） |
| デザイン方向 | **既存の「Notion 紙ノート調ライト」を維持して磨く**（視認性・コントラスト・タイポグラフィ・余白・モバイル可読性・コンポーネントの質感向上。グラデーション・カード影・ネオンは使わない） |

受付 `081b6db5e5c03315c1115d04910624028973a53553d763b6a6130e4a6c505d05`、提出HEAD `c627cacfe3becdcbb2a08e46a8f0e0a5e7fb08d1` はFUGUページ版 B-270（チャットAI版B-270とは別受付）の文書照合にのみ用いる。B-269実配備の確認や公開承認ではない。

### 非ゴール
- ゲーム本体・本番サーバー・`pins.json` の変更。
- `/`・`/projects` のデザイン変更（B-269 で同期したカード説明文も変更しない）。
- `packages/design-system`（`tokens.css`/`base.css`）の変更。
- 文言・数値・機能説明の変更（B-269 で確定した開発版案内を維持。ヒーローの小さな英字キッカー追加のみ許可）。
- 画像・新規 CSS/JS ファイル・外部フォント・アイコンライブラリの追加。

---

## 2. ロックした判断（このバッチで変えないこと）

| 項目 | 固定内容 |
|---|---|
| デザインシステム制約 | `!important`・`-gradient(`・`box-shadow`・`Lyon`/`Source Serif` 禁止（テスト固定）。`site.css` の `.connect-box > div > strong` / `.summary-item > strong` 直下子契約を維持し、子孫 `strong` セレクタを追加しない。インライン `style=` 禁止。 |
| B-269 互換 | 共通5タブナビ正本、JS ID（`clientVerPill`/`clientVerMeta`/`clientDl`/`clientHistory`）、既存アンカー17件＋新設10件、B-269 の必須トークン・禁止語・「開発版」明示・準備中表現を維持。`site_hub` テスト 19 件を全て維持（必要なら追加のみ）。 |
| スコープ分離 | 追加・変更する CSS は `/fugu`・`/fugu/slot.html`（`body.page-doc`）の二つを一意に識別するマーカー配下に限定。既存マーカーが対象2ページだけと証明できる場合は再利用し、共有ルールは維持。`index.html`/`projects.html`（`body.page-hub`）の計算済みスタイル・挙動も変えない。 |
| 公開反映 | 先方記録では稼働ファイルが公開配信に直結しうる。稼働・キャッシュの実状態は未確認。対象ファイルに直接書かず、設計メモの適用・復旧ゲートに従う。 |

---

## 3. 実装概要（詳細は設計メモ）

1. **`site.css`（メイン）**: 紙ノート調を保ちつつ、以下を磨く。
   - `doc-kicker` 追加、ヒーローのタイポグラフィ・余白・リード文改善。
   - ページ内ジャンプを白地＋ヘアラインのチップ化（ホバー・キーボードフォーカスの青系アクセント。現在地は実際に確認できる場合のみ）。
   - バッジを高彩度ベタ塗り＋黒文字から、淡いティント＋濃色文字＋小さな色ドットへ（コントラスト改善）。
   - サマリーカードを淡いティント＋4px 左アクセントバー＋濃色見出しへ（高彩度カードの可読性改善）。
   - インストールヒーローを暖色の淡い紙面＋マリーゴールド上アクセントへ調整、主要 CTA の押しやすさ改善。
   - セクション見出しの下に細いヘアライン、セクション余白のリズム調整、本文リンクの下線・オフセット改善。
   - 番号付きステップの番号を丸い青系チップに、カード内コードチップの視認性を統一。
   - テーブルを横罫線ベース＋淡いヘッダー＋ゼブラ＋最終行整理で読みやすく（スロット表のモバイル1行表示は維持）。
   - FAQ/fold・履歴カード（最新を青アクセント）・`.card.highlight`・`.connect-box` の質感調整。
   - モバイル: カードパディング最適化、ページジャンプのタップ領域と非操作バッジの可読性、ラウンジ家具表・生活職表の折り返し改善、レイドのコマンドコードの可読性改善、スロット表の右余白調整。
2. **`fugu.html` / `slot.html`（小変更）**: ヒーロー先頭に `<p class="doc-kicker">…</p>` を追加（`fugu.html`: `FUGU PLATFORM · MINECRAFT JAVA`、`slot.html`: `FUGU PLATFORM · SLOT ODDS`）。英字には `lang="en"`。既存の文言・必須トークン・意味構造は不変。対象専用マーカーが無ければ、二つのbodyに限定したクラス追加だけ、着工仕様で明示承認してから行う。
3. **検証**: `pytest` 19件～（全件）、隔離された承認済み候補の E2E で4ルートを比較し、横溢れ/フォーカス/コントラスト・必須/禁止表示を検証。実公開URLの調査・検証は別承認、独立パトロール4体、独立 Visual QA。

---

## 4. レーン分割（ファイル非重複・並列委譲）

| レーン | 担当 | 対象 |
|---|---|---|
| L1 | `ember-max` | `src/site_hub/web/site.css`（デザイン磨き込み本体） |
| L2 | `ember-max` | `src/site_hub/web/fugu.html`・`slot.html`（`doc-kicker` 追加のみ） |
| L3 | 指揮官 | 単体/E2E/証跡/パトロール/Visual QA/検証記録 |

---

## 5. 完了条件

- [ ] `site-hub` 単体テスト全件 PASS（19 passed 以上、失敗/スキップ 0）
- [ ] 独立 Read-Only パトロール 4 体（Ember×3＋Savant×1）**P0=0 / P1=0**
- [ ] 隔離ブラウザ E2E を設計メモ §4 の全幅・ズーム・操作で完了、ページ横溢れ 0・エラー 0、証跡スクリーンショットを `docs/audits/2026-12-19-B-270-fugu-page-design-evidence-shots/` に保存
- [ ] 独立マルチモーダル Visual QA **PASS（P0=0 / P1=0）**（既知の残P2/P3 を除く）
- [ ] 検証記録 `docs/audits/2026-12-19-B-270-fugu-page-design-verification.md` 作成、要件の証跡を責任者が照合後のみ計画書を完了状態へ更新。静的返却・隔離PASSは公開承認ではない
- [ ] `/`・`/projects`・他サービス・cloudflared に未変更確認
