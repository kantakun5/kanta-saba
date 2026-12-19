# B-272 独立再パトロール A（仲裁コア修正確認）

- 実施: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max・独立 Read-Only）
- 対象: `ActionBarArbiter.java`、`ActionBarArbiterTest.java`、`ActionBarOutboxTest.java` の修正差分（`27ff6881..ff40d9b7`）
- 基準: HEAD `f311240e`

## 結果

**VERDICT: PASS** — `P0=0 / P1=0 / P2=0 / P3=1`

### 前回指摘の解消状況

| 指摘 | 結果 | 根拠 |
|---|---|---|
| [P2 A-1] `invalidateAll()` メイン判定なし変異 | **解消** | `invalidated`（volatile）を無条件に立て（`ActionBarArbiter.java:298-299`）、`states.clear()` は `mainThread` 通過時のみ（300-302行）。非メイン呼び出しはマップに触らず、後続操作はフラグ先行判定（show:140 / renew:181 / release:229 / status:261）で全て fail-closed。オフメイン無変異テスト（`ActionBarArbiterTest.java:488-510`）が送信 0・マップサイズ不変・main 復帰後の拒否を検証 |
| [P2 A-2] `isEnabled=false`／classloader 分岐の分離検証 | **解消** | 検証順序は 同一性（`ActionBarProviderVerifier.java:75`）→ `isEnabled`（78行）→ resolver（81行）→ classloader（84行）。無効同一インスタンスケース（`ActionBarOutboxTest.java:301-314`）は同一性通過後に 78 行のみで弾かれ、classloader 不一致ケース（317-336行）は 84 行のみで弾かれる（前提を `assertNotSame` で担保）。両方とも Outbox 経由で送信 0 を確認 |
| [P3] `renew` 送信後時計再取得・旧期限内再確認 | **解消** | ACCEPTED 後に再取得し `nowAfterPublish >= 旧期限` なら false＋リース除去、以内なら `nowAfterPublish + 記憶TTL`（clamp 済み上限内）で更新（`ActionBarArbiter.java:208-218`）。`NOT_SENT` は期限維持のまま false、`UNKNOWN` は従来どおり UNAVAILABLE 化 |
| [P3] 空白判定（NBSP 等） | **解消** | `collectTextOnly` の構造判定（非 TextComponent は送信対象）を維持したうえで、連結テキストを `isWhitespace || isSpaceChar` のコードポイント全一致判定に変更（93-97行）。U+00A0 のみの show/renew 未送信＋既存リース維持を検証。翻訳・スコア・セレクタ・キーバインドは従来の不確定扱い |
| [P3] 追加テスト 3 ケース | **解消** | renew `NOT_SENT`（リース・期限維持）、`UNAVAILABLE`→`clear` 回復、`assertSame`（show/renew 両方）とも過不足なく検証。差分は追加のみで既存 assert の削除・緩和なし |

### 指摘

- **[P3] `fugu-core-api/src/test/java/dev/fugu/api/actionbar/ActionBarArbiterTest.java:470-485`** — メインスレッド経路の `states.clear()` 自体は直接検証されていない（既存テストは `mainThread=true` で clear 分岐を通るが、assert はフラグ依存のみ）。修正案: 同テストに `assertEquals(0, stateCount())` を 1 行追加。機能上の退行ではなく検証の穴のみ。

### 確認済み主要項目

- A-1 退行なし（メイン時 clear 経路は保持、オフメイン時は変異 0・送信 0・後続拒否）。
- renew 期限仕様: 送信前チェック＋送信後再確認の二段構え。期限ちょうど（`>=`）は両段で false、超過時は true を返さずリース除去。テスト 2 件が妥当。
- 空白判定の構造維持: 非 Text ノードを含む木は連結テキストを見ず送信対象のまま。NBSP は `isSpaceChar` で空白化。
- 本番変更は 3 ハンク（空白・renew 再確認・invalidateAll）に限定され、新たな P0/P1/P2 なし。2 引数コンストラクタと `ActionBarSessionResolver` の台帳追記は記録側の残置。
- テスト実行は Read-Only 制約により未実施（修正レポートの結果とコード・テストの突合に基づく判定）。
