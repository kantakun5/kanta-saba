# B-250 独立 Read-Only 再パトロール監査レポート（R2・担当3 companion 修正差分）

- **実施日**: 2026-12-14
- **担当**: 独立 Read-Only 再パトロール担当（R2・新規セッション、ソースコード編集なし・Gradle 実行なし）
- **対象計画書**: `docs/batches/B-250-FRIEND-FISH-TEXTURES.md`
- **前回指摘**: `docs/audits/2026-12-14-B-250-patrol-3-companion.md` [P1-1]（`FishingProtocolCodec` 欠落時デフォルト `35` 残存）
- **確認範囲（本レポートの判定対象）**: 下記3ファイルの修正差分のみ
- **判定**: **PASS**（R2 対象差分に限る。`P0=0 / P1=0 / P2=0`）

| # | 対象 | 結果 |
|---|---|---|
| 1 | `FishingProtocolCodec.java:298` の `totalSpecies` デフォルト 56 統一・ワイヤー非破壊 | PASS |
| 2 | `FishingProtocolCodecTest.java` の新規テスト | PASS |
| 3 | `HubCatalog.java:701` の釣り説明文「56種の魚図鑑…」統一 | PASS |

---

## 1. `totalSpecies` 欠落時デフォルト（`FishingProtocolCodec.java:298`）— PASS

- **現行値**: `asInt(root.get("totalSpecies"), 56)`（`35` → `56` の1行変更。`git diff` で確認）。
- **`FishingSnapshot.EMPTY` との整合**: `FishingSnapshot.java:91` の `EMPTY.totalSpecies` は `56` であり、デフォルト値と一致する。
- **残存なし**: 同ファイル内に単語としての `35` は残存しない（grep 確認）。
- **ワイヤー互換（非破壊）**:
  - ヘッダー定数（`MAGIC_S2C=FFI1`・`PROTOCOL_VERSION=1`・`HEADER_BYTES=5`・`MAX_S2C_BYTES`、L29-35）に差分なし。
  - 変更はデコード時の欠落時フォールバックのみ。`asInt`（L496-499）は値が `null`（フィールド欠落または明示 `null`）のときだけフォールバックを返し、フィールドが存在する場合は従来どおりその値をそのまま使う。エンコード側（L130）は従来どおり `totalSpecies` を常時送信するため、新旧どちらのペイロードでも形式・意味は壊れない。

## 2. 新規テスト（`FishingProtocolCodecTest.java:195-207`）— PASS

- `missingTotalSpeciesDefaultsTo56` は、エンコーダを経由せず `"{}"` の JSON 本体に `MAGIC_S2C` / `HEADER_BYTES` / `PROTOCOL_VERSION` の公開定数から手組みしたフレームをデコードしており、エンコーダが常に `totalSpecies` を出力してしまう問題を回避して「欠落時」ケースを正しく再現している（意図に沿った構成）。
- 検証内容は `assertEquals(56, decoded.totalSpecies())`（仕様値の固定）と `assertEquals(FishingSnapshot.EMPTY.totalSpecies(), decoded.totalSpecies())`（`EMPTY` との一致）の2点で、[P1-1] の回帰防止として十分かつ明確。
- 併せて round-trip テストの fixture も `35` → `56`（L122）に更新され、存在時パスとの整合も取れている。
- なお本 R2 では指示どおり Gradle を実行していないため、テストは静的確認（型・定数・分岐の検証）の範囲である。

## 3. 釣り説明文（`HubCatalog.java:701`）— PASS

- 現行文言は「56種の魚図鑑・拠点水槽・10分大会・魚市場を専用UIで楽しめます」で、旧「35種…」から数値のみ変更されている。
- `git diff` 上、`HubCatalog.java` の変更はこの1行（1挿入・1削除）のみで、余計な変更なし。ファイル内の種数表記はこの1箇所（56種）のみで旧表記の残存なし。

---

## P0（致命）— 0件

なし。

## P1（要修正）— 0件

なし。前回 [P1-1] は上記1・2により解消されたことを確認。

## P2（軽微）— 0件

なし（R2 対象差分内）。

## スコープ注記

- 本判定は R2 の対象3差分のみに対するものである。前回パトロールで報告された [P2-1][P2-2]（`FishingTerminalScreen` のマイルストーンチップ表示）は本 R2 の対象外であり、再判定していない。バッチ全体としての最終判定にはそちらの扱い（実機目視等）も併せて確認されたい。
- パトロールによるソース変更なし（本レポートの新規作成のみ）。Gradle・実機検証は実行していない。
