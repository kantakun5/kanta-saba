# B-272 独立パトロール記録: Fugu TV 実機ビジュアルショーケースの KantaLab 反映

- **実施日**: 2026-12-19
- **対象**: [B-272-KANTALAB-TV-SHOWCASE.md](../batches/B-272-KANTALAB-TV-SHOWCASE.md) / [検証記録](2026-12-19-B-272-kantalab-tv-showcase-verification.md)
- **体制**: 独立 Read-Only・新規セッション。Muse Ember 1.1 Max パトロール A/B/C ×3＋SubQ Savant 1.4 Max パトロール D ×1（異種混成）。実装係と独立・自己検証禁止。
- **最終結果**: **4 体すべて PASS（P0=0 / P1=0）**（P2/P3 は下記のとおり記録・反映済み）

---

## 1. パトロール A（collector.py / test_collector.py / 事実整合）

### 初回: **PASS（P0=0 / P1=0）**
- 確認: B-234b feature（3 サイズ・価格 5,000C/15,000C/30,000C・1人合計3台・正直な注記）、11 メディアのパス順・キャプション（gallery.html / capture-metrics.json / 実ファイル一致）、`/tv` glossary（`TvCommand.java` の 14 サブコマンドと一致・`verify`/`admin` 非露出・desc 93 文字）、rate 2 件、公開安全、B-261/B-242/B-239/B-262/B-253 等の既存保持、新規テストのハードコード検証・HTTP 200/Content-Type/nosniff/バイト一致。
- P2: 並行 B-269 合流による検証記録の数値陳腐化（68 キー・先頭 B-269→B-234b）→ 記録更新で反映。
- P3: summary 表現（接写3＋全景1）、`/tv` glossary の pickup 説明欠落（虚偽なし）、テストの完全一致余地 → 記録のみ。

### 最終再確認: **PASS（P0=0 / P1=0）**
- P2: アニメーション一覧カード数 165→実測 170（その後の並行合流で 174）→ 検証記録へ反映済み。
- P3: 計画書の件数は設計時点値（最終 70 は検証記録に明記）、手続き上の最終更新は指揮官実施済み。
- 並行 B-267/B-269/B-257/B-230 合流後の collector（70 キー）・test_collector（件数 70・先頭順）・B-234b 新規テスト・250→252 passed ログの整合を確認。

## 2. パトロール B（ai_search.py / test_ai_search.py / 証跡検算）

### 初回: **FAIL（P0=0 / P1=1 / P2=1 / P3=1）**
- **P1**: 並行 B-269 合流後に検証証跡・検証記録が旧 Platform 状態（B-269 追加前）を対象としていた → 合流状態で全件 pytest・`node --check`・サービス再起動・ローカル/公開 API・11 メディア・AI 検索・E2E を再取得して解消。
- **P2**: TV シノニムの汎用語誤爆（`/tvfoo` が `/tv` 部分一致で展開、`small shop` で TV が traders より 1 位、`壁掛け絵文字` で絵文字より 1 位）→ `_FUGU_TV_SYNONYMS` から `SMALL` / `WIDE` / `THEATER` / `壁掛け` / `大画面` / `/tv` を除外し 14 語化。負例テスト 4 件を追加（`/tvfoo` は TV 非一致、`small shop`→traders、`壁掛け絵文字`→絵文字、`大画面の地図`→Fugu Map）。単独 `SMALL`/`WIDE`/`THEATER`/`大画面`/`/tv` は 1 位維持を確認。
- **P3**: 正例クエリ・禁止語の拡充 → 正例 29 クエリ・禁止語 22 語へ拡充（`itemdisplay` / `textdisplay` / `sqlite` / `ffmpeg` / `manifest` / `sha256` / `pdc` 等）。

### 最終再確認: **PASS（P0=0 / P1=0）**
- P2: 巡回中の並行 B-257/B-230 合流で 68→70 キー化 → 最終スナップショット（70 キー・pytest 252 passed・features 67・`catalog_version=v-9df349267a77702d`・E2E 再取得）で記録反映済み。
- P3: アニメーションカード数 170→174 へ最終記録で反映、`/tv` の展開は TV 語境界一致を含む旨を記録。
- 独立検算: 11 メディアのバイト数・SHA-256 を実体から再計算し一致、`verify-api.json`/`e2e-result.json`/`pytest-final.log`/`node-check.log` の数値一致、負例誤爆解消・既存検索回帰なし、B-267/B-269 保持、`lab.css` 不変・`lab.js` は B-269 の 1 ID のみを確認。

## 3. パトロール C（docs / 計画 / 安全境界）

### 初回: **FAIL（P0=0 / P1=1 / P2=2 / P3=3）**
- **P1**: 計画書が状態「実装中」・完了条件未チェックなのに検証記録が「検証完了」と記載し、§5 が空欄 → 計画書・検証記録を最新状態へ更新し、パトロール/QA 結果を記録して整合化。
- **P2**: 並行レーン合流の記述更新、`B-268-KANTALAB-VOICE-CHAT.md` リンク切れ（本 worktree が main より古かった）→ `main` 取り込み `a67bbb49` で解消。B-268 含む全リンク実在を確認。
- **P3**: curated 件数と catalog 件数の差の説明を §3 へ追記、pytest ログの UTF-8 化（BOM なし）、B-234b 側からの逆リンクは任意。

### 最終再確認: **PASS（P0=0 / P1=0）**
- P2: 並行 B-257/B-230 追加による 70 キー化 → 最終スナップショットで反映済み。
- P3: アニメーションカード数 165→174 へ反映、計画書の設計時点件数は任意注記、手続き上の最終更新は実施済み。
- 安全境界: 新規ドキュメント・証跡に秘密情報・本番パス・`.env` 値・OP 名・ボット名・webhook・内部 URL 等の混入なし。`26.2 - コピー`/`pins.json` は未接触宣言のみ。変更範囲は docs のみで `STATUS.md`/`NEXT-CONTEXT.md` は未編集（作業ブランチ）。コンタクトシート `.jpg` は KantaLab 公開メディアに不含。

## 4. パトロール D（SubQ Savant 1.4 Max・異種横断検算）

- 初回はハーネスブリッジ呼び出しがタイムアウトしたため subagent で再実行。
- **最終: PASS（P0=0 / P1=0）**
- P2（記録・対応済み）:
  1. 証跡取得後の並行合流による陳腐化 → 最終スナップショット（70 キー・252 passed・features 67・TV index 2・174 cards・`v-9df349267a77702d`）へ更新。
  2. 先頭順ゲートの脆さ → 検証スクリプトを TV カード/feature の ID 探索へ変更し、3 番目表示を記録。
  3. `06-tv-command.png` の `admin|verify` 映り込み・summary 枚数表現 → 既知 Visual QA P2 として記録。
  4. `catalog_version` は点時値 → 検証記録 §3 に明記。
- P3（記録・一部反映済み）: collector テスト禁止語は実測 25 語（検証記録修正）、キャプション `8fps` はエンコード入力 fps、計画書の設計時点件数表記。
- 独立検算: 11 メディアの `Get-FileHash`/サイズ・PNG/WebP マジック・Animated WebP チャンク（960×638・ANMF 25/29/24/24・合計 4000/3625/3000/3000 ms・ループ）・gallery/capture-metrics との一致、TV シノニム 14 語と負例 4 件の非展開、公開安全 0 件、バックアップ差分（想定変更のみ・`lab.css` 一致・削除なし）を確認。
