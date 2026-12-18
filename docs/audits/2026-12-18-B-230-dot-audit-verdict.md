# B-230 静的設計監査

受付: bebde84bf997b413bcdfac1506fad53721d30fae56eb984c454fffd7383f3b28
提出HEAD: 406f80f992b95308fec5d8c70f64b714a973bf0d
判定: 文書修正・独立再読済み / 着工保留
コード・実機・本番の作業なし。実装、検証枠、設計の着工承認、CLOSED は別。

## 修正と再確認
- 正本 §2 / §3.2：複数の抽出試行とEXIT保護復帰、モブの正常到達、ボス境界、柱・蘇生・倍率の受入を明確化。
- 正本 §3.1 / §3.3：原本防護、換金・郵便・返金の確定と不明状態、通貨単位、オフライン精算を区別。
- 正本 §4–6：担当の重複、別バッチ範囲、ID別証跡、承認の順番を整理。
- 参考2文書の旧記述を整合。レイド残滓は後回しのまま、B-257/B-258の実装判断は含めない。
- 指揮・状態/復旧・進行・担当境界・独立再読の5名。最終版3本と原本SHAを別担当が照合。

## 保全・全文修正版
- [docs/batches/B-230-RAID-HARDENING-AND-CORE-BUGFIXES.md](revised/docs/batches/B-230-RAID-HARDENING-AND-CORE-BUGFIXES.md) 原本 SHA-256: F20371BFEC7694311CFB1C98FC3E5C25F6A8A79ECC4097480E23DD5068D316DA / 修正 SHA-256: C66EE1F0C053E74BBF1904482954568B4310B43E9A9EF7262347CEF46BE649E0
- [docs/audits/2026-12-18-raid-pvpve-redesign.md](revised/docs/audits/2026-12-18-raid-pvpve-redesign.md) 原本 SHA-256: 19E9DC22EB4223EA873B85FA0AF763488205265C93506E9FBC69EC33ED7BA0DE / 修正 SHA-256: AFE668E141AD087EA093344ACD323E6DD7D42913A962C2A0B9B47D50DC9313F3
- [docs/audits/2026-12-18-raid-deep-analysis.md](revised/docs/audits/2026-12-18-raid-deep-analysis.md) 原本 SHA-256: EA39BFDA88AC73889A3FC005DA0FA90B32A71A9C54557DB6AB4CEB8512544BA1 / 修正 SHA-256: D8FEFF396D5BD3BDD788E63870D835B98002AFE6976FD7DDC97EB7F7831BBCC0
