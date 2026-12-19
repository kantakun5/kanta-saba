> 注記（2026-12-19 指揮官）: 本ファイルは旧 B-259（ジュークボックス ヘドバン）時点の Dot 監査判定票の写し。番号衝突により現行は **B-260**（`docs/audits/2026-12-19-B-260-renumber-note.md` 参照）。他レーンの B-259（`B-259-COOKING-GATHERING-FLOW.md`）とは無関係。本文中の `revised/...` リンクは監査原本フォルダ内のパスで、本リポジトリには存在しない。

# B-259 静的設計監査
 
受付: 3106fa39fb40e28faeef8eed4d1cafd770b10ed4ff77dee4ef4e2a6058cef05a
提出HEAD: 4481bb5a4d690736ab293c281762d9556f15f032
判定: 文書修正・独立再読済み / 着工保留
コード・実機・本番の作業なし。実装・検証・CLOSED は別判定。

## 修正と再確認
- 12/19本人確定：盛り上がり閾値0.62、位相ずれ既定90ms、yaw最終±18°、ホップ間隔350ms以上、§4.2–4.3の係数・既定値。
- 正本 §2/3：ホップ計算を×0.70へ統一し、頭の位相と安全ホップを分離。キャッシュI/O、旧セッション、重複適用、保護対象を制限。
- 正本 §5/6・参考2本：実機の測定なしに頭だけ動く・落下ダメージなしとは判定しない。対照と証跡、着工・実行・CLOSEDの境界を統一。
- 指揮官を含む5人で監査。原本の提出SHAを保全し、最終3本は別担当による再読済み。

## 保全・全文修正版
- [docs/batches/B-259-JUKEBOX-MOB-HEADBANG-EXPANSION.md](revised/docs/batches/B-259-JUKEBOX-MOB-HEADBANG-EXPANSION.md) 原本 SHA-256: A3E3808478008FDE18DE5F5E7D01BCF76732F242F6EE733F909CA2BEAD0D0985 / 修正 SHA-256: 02EB168D9D3F3CBA29BC05356E15A2BA3C8E9C5A298BA7F43523CC4C3EA42CA8
- [docs/audits/2026-12-18-B-259-jukebox-mob-headbang-design.md](revised/docs/audits/2026-12-18-B-259-jukebox-mob-headbang-design.md) 原本 SHA-256: 13413BE4DD57B67BE0BC1210657FD6B29AF9BE1B3DF4293DD9CE87CDA8DC4453 / 修正 SHA-256: 4F63F2E8F1047AD0166A2F101313CC0CCBFABDBC1A8F482DC58BE553F55BBAC4
- [docs/audits/2026-12-18-jukebox-mob-headbang-current-analysis.md](revised/docs/audits/2026-12-18-jukebox-mob-headbang-current-analysis.md) 原本 SHA-256: 22FD59582EA1A661BB9D2D6D5292E8D2CF9FB42B8D490DCA81F7DCD58F8FDE6A / 修正 SHA-256: 7D423CBC6B322B8AC0189519553A3BB9D8AEAE943D157EEC2953501EA67C43A9
