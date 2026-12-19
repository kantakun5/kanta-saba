# B-268 パトロール B 再確認（AI 検索 P1 解消）

- 担当: `ember-patrol`（Read-Only） / 実施: 2026-12-19（修正後スナップショット）
- **判定: PASS**（P0=0 / P1=0 / P2=0 / P3=3）
- 対象: `src/mc_live_hub/services/ai_search.py`、`tests/test_ai_search.py`、`collector.py` B-261 文言、証跡 `verify-api.json` / `e2e-result.json`

## 初回指摘の解消状況
| 前回指摘 | 結果 | 根拠 |
|---|---|---|
| **P1**: 「ボイス再生」「クリック再生」で `再生`→jukebox 群展開により voice が実カタログ上位4件外（5〜6位） | **解消** | `_VOICE_CHAT_SPECIFIC_SYNONYMS`（13語）＋`voice_chat_specific_matched` で voice 固有語成立時は jukebox/soundboard 展開を停止。実測: 両クエリとも展開ゼロ・voice **1位**（ボイス再生 33点 vs 次点14、クリック再生 36点 vs 次点18） |
| P2: 孤立テストに競合不在で弱い | **解消** | 一時カタログへ B-165/B-131/B-101 の jukebox/soundboard 競合を追加。「ボイス再生」「クリック再生」の rank1 検証＋展開レベルの非展開アサーション（抑制が外れれば落ちる） |
| P2: `ぼいすめっせーじ`・`voice` 未検証 | **解消** | 検索ループ・rank1 対象・展開検証へ追加 |
| P2: `/media` の扱い | 意図として記録（残置 P3-1） | specific 語から bare `音声`・`/media` を意図的に除外。`/media`・`画像 /media` は voice 1位（32点）を維持 |

## 確認済み
- 抑制はグループ単位でクエリ由来の primary 語は残るため過剰抑制なし（「ジュークボックスでボイス再生」は primary の `ジュークボックス` のみ展開）。bare「再生」「音楽」「ジュークボックス」「サウンドボード」は従来通り展開し、実カタログ sim でも voice は上位に出ない。Fugu Map 抑制・料理系抑制は不変。
- 新テスト実効性: 競合追加、rank1 検証、非破壊検証（bare 音楽系）、全クエリ `find_violations_in_text()==[]`＋forbidden 語不在。`pytest tests/test_ai_search.py` → **72 passed / 0 failed**。
- 新規回帰・他レーン破壊なし。最終スナップショットで `料理`（voice 24位）・`ミニマップ`（同12位、1位 Fugu Map 52点）・`Discordに音声`/`音声`/`ぼいすめっせーじ`/`voice`（voice 1位）を確認。
- `collector.py` B-261 文言は証跡 JSON のタイトル・仕様カードと一致し内部語混入なし。`verify-api.json` はローカル/公開カタログ 200・先頭 `feat-chat-voice-messages`（2026-12-19）・メディア 4 件 200/image/png/nosniff/バイト一致・AI 検索 8 クエリ `hasFeature=true`。`e2e-result.json` は `ok=true`・エラー0・Desktop/Mobile 仕様カード2件。

## 残置 P3（非ブロッキング）
- P3-1: `/media`・`画像 /media` で voice が rank1（32点）。設計上の意図。画像共有目当ての検索導線への影響は今後観察。
- P3-2: bare「音声」は specific に含めず抑制非発火のため「音声サウンドボード」のような混合クエリでは両群展開。曖昧クエリとして許容範囲。
- P3-3: テストの競合フィーチャは部分集合・forbidden 語リストは Fugu Map 側より短め（展開レベルと `find_violations_in_text` で本質担保）。`_JUKEBOX_SYNONYMS` 本文のインデント不揃い（機能影響なし）。
