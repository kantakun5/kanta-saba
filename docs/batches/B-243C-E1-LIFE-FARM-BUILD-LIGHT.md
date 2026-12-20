# Batch B-243c-e1: 追加外部 Paper 26.2 プラグイン 分割1 — 生活・農業・建築軽量7本＋TAB押し出し設定

- **状態**: `計画`（`B-243c-e0` 完了後に着手・Gate 0 数値確認必須）
- **作成日**: 2026-12-20
- **親計画**: [B-243C-EXTRA-OVERVIEW](./B-243C-EXTRA-OVERVIEW.md)
- **対象 split ID**: **`B-243c-e1`**
- **担当モジュール**: `distribution`（共通マニフェスト `b243c-extra-plugins.json` の `B-243c-e1` 分のピン検証・静的検証・検証スロット用ステージ／復元・ライブ検証・安全側設定テンプレート配置）／`docs`（計画・監査）。全39アーティファクトのピン固定は **`B-243c-e0` が単独オーナーとして一括完了** する契約であり、`B-243c-e1` は **新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**ため、各自専用の設定ディレクトリ `distribution/configs/b243c-extra/<split>/`（またはプラグイン名別非重複サブフォルダ）のみを追加することで、別セッション並列時の `distribution` ファイル競合をゼロにする。ピン内訳は「Modrinth 38件（Paper 29＋条件付き予備 `NoLocatorBar` 1＋Fabric 8）＝Modrinth公式 SHA-512＋実ファイル SHA-256＋size 固定」＋「Jenkins CI 1件（`ProtocolLib.jar` Build `#779`）＝`B-243c-e0` 初回取得時に実ファイル size＋SHA-256＋SHA-512 を固定（`source: jenkins-ci`）」。
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`slot-1`（`Desktop\26.2`）、本番配布 `distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、先行確定済み `distribution/manifests/b243c-external-plugins.json`、本番プレイヤーデータ、`secrets/`、`ai-worker/`、`.env` は一切未接触・非出力。ボットは `fugubot1`〜`fugubot3` のみ（人間OP名5名不使用）。作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない。
- **前提**: 共通基盤 `B-243c-e0`（親計画書 §2.1）が完了・`main` 統合済みであること。「Gate 0: 着手時ユーザー確認必須項目（いまの値 / 推奨案 / 理由）」でユーザー確認するまで実運用設定値を確定しない。

---

## 1. 対象アーティファクト実測表（Modrinth API 2026-12-20 実測値）

| # | アーティファクト | proj | verId | バージョン | ファイル | サイズ | sha512先頭 | 役割 |
|---:|---|---|---|---|---|---:|---|---|
| 1 | `lib-5555ff` | `Lr1LVAwO` | `eXu2I7pp` | `v1.4.1+plugin` | `lib-5555ff-v1.4.1-paper.jar` | `314,537 B` | `a8a235447c21aab9` | `Bigger Stack Size` 必須＋5555ff系共通ライブラリ |
| 2 | `Sleep` | `WTzuSu8P` | `N031woYg` | `v4.5.1+plugin` | `sleep-v4.5.1-paper.jar` | `45,770 B` | `ed270b8e9d73a628` | 夜明け早送り Time Warp＋tick加速（`B-243a` で外部採用前提として保留していた睡眠機能） |
| 3 | `FarmAssistReboot` | `ZeuVjy7P` | `Ze889U4X` | `1.5.2` | `FarmAssistReboot-1.5.2.jar` | `1,355,579 B` | `c826192241ad110c` | 熟成作物自動再植・個人トグル（`B-243a` で外部採用前提として保留していた農業補助） |
| 4 | `Universal Cutter` | `SZIIbkwh` | `sksdnusv` | `v3.2.0+plugin` | `cutter-v3.2.0-paper.jar` | `249,859 B` | `bb29fa3909fdf59a` | 石切台木材/ガラス/銅1:1加工・逆変換 |
| 5 | `Leash Fences` | `z0s7xHgL` | `3uo2Nzy5` | `v1.2.2+plugin` | `leash-fences-v1.2.2-paper.jar` | `30,324 B` | `6c01ef686787e89f` | フェンス間リード装飾 |
| 6 | `Custom Breed Cooldown` | `lp84nZzt` | `xmbwbi7g` | `v2.7.2+plugin` | `custom-breed-cooldown-v2.7.2-paper.jar` | `83,884 B` | `c8febb279070bf6f` | 動物・村人繁殖クールダウン調整 |
| 7 | `Bigger Stack Size` | `sypq9eA6` | `Md1Va2Hx` | `v2.8.0+plugin` | `bigger-stack-size-v2.8.0-paper.jar` | `292,579 B` | `d8da9000941f9a5c` | 必須依存 `lib-5555ff`、建築・生活品スタック拡張 |

- 条件付き予備: `No Locator Bar`（proj `jcppeshF`, verId `L9HT3ezp`, `v2`, `NoLocatorBar-v2.jar`, `732,191 B`, sha512先頭 `e435fc477d003756`）— `NoLocatorBar-v2.jar` は `B-243c-e0` でマニフェストピン固定は必ず行い（`conditional: true`）、`B-243c-e1` では Paper 26.2 標準 gamerule で不足する場合のみステージ投入する。Paper 26.2 標準 `/gamerule locator_bar false`（または `locatorBar`）で充足する場合は JAR 非投入。
- 既存設定連動: `distribution/configs/tab/config.yml` の `scoreboard-teams.enable-collision`（現在 `true` → `CollisionDisabler` 成分として `false` 化の最終確認）。

---

## 2. ゴール / 非ゴール

- **ゴール**:
  1. `B-243c-e1` 対象7 JAR（必須依存 `lib-5555ff` 含む）を共通基盤 `-Split B-243c-e1` でピン検証・静的検証し、安全側設定テンプレートを検証スロットへ配置する。
  2. `Sleep`／`FarmAssistReboot` は `B-243a` で外部採用前提として保留していた機能であり、`fugu-qol` ネイティブ実装済みの5成分とは重複導入しない。
  3. Gate 0 で確定した実運用設定値を反映し、`slot-2`（競合時 `slot-3`）で2回連続 2-Bot ライブ PASS、SHA-256 完全復元・リース解放まで検証する。
- **非ゴール**: 他分割（`B-243c-e2`〜`e4`、`B-243d-1`〜`d2`）、共通基盤スクリプトおよび先行確定済み `b243c-external-plugins.json` の編集、本番配備、トーテム・カスタムPDC品へのスタック拡張適用、ユーザー実機目視の代替主張。`B-243c-e1` は **新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**ため、各自専用の設定ディレクトリ `distribution/configs/b243c-extra/<split>/`（またはプラグイン名別非重複サブフォルダ）のみを追加することで、別セッション並列時の `distribution` ファイル競合をゼロにする。

---

## 3. Gate 0: 着手時ユーザー確認必須項目（いまの値 / 推奨案 / 理由）

- **G0-1 `Sleep` 必要人数・割合・tick加速**: 現在バニラ全員就寝 → 案: 50%または1人＋Time Warp有効＋かまど/作物tick加速ON、AFK除外ON / 理由: マルチ少人数快適化と `GSit` `lay-night-skip: false` との一貫性
- **G0-2 `FarmAssistReboot` 発動範囲と `Jobs`/`FuguLife` 報酬整合**: 現在手動植え直し → 案: 右クリック/破壊再植ON・耕し自動種まきOFF既定［個人トグル可］ / 理由: 意図しない種消費防止と農業職二重XP防止
- **G0-3 `Custom Breed Cooldown` 動物・村人CD秒数**: 現在バニラ動物300秒・成長20分 → 案: 動物60〜120秒等ユーザー指定値 / 理由: 牧場過密TPS悪化を防ぎつつ待ち時間短縮
- **G0-4 `Bigger Stack Size` 許可対象とポーション上限**: 現在バニラ1/16 → 案: 看板・バケツ・雪玉・卵・エンパ・ベッド・ボート・トロッコ等の生活/建築品のみ64、バニラ通常ポーションは16または1を選択、**不死のトーテム・エンチャント本・シュルカーボックス・`FuguPotions` 霊薬やカスタムPDC品は絶対除外（1維持）** / 理由: `FuguCombat`/`TotemReplacer`/レイド戦闘バランス保護
- **G0-5 `Universal Cutter` 逆変換（Uncraft）範囲**: 階段/ハーフ→元ブロック許可有無 — `FuguCrafting` カスタムレシピ非干渉確認
- **G0-6 `TAB` プレイヤー押し出し**: 現在 `enable-collision: true` → 案 `false`。およびロケーターバー非表示の有効化可否

---

## 4. Fugu 競合・重点検証観点

- `FuguQoL`（`FarmProtect`・`MultipleBedSpawn`・`TotemReplacer`）との共存。
- `FuguLife`/`Jobs` 農業XP二重計上ゼロ。
- `Bigger Stack Size` 導入下で `FuguBags`/`FuguSignShop`/`FuguAuction`/`FuguTrade` のスタック上限・PDC保持が壊れないこと。
- LP `default` 一般権限の要否洗い出し。

---

## 5. 手順・完了条件

### 手順

1. 専用 worktree／ブランチを `main` から作成し `fugu-coord.ps1 lane-register`（`distribution,docs` / Batch `B-243c-e1`）登録。本計画書を `IN PROGRESS` 更新。
2. Gate 0（G0-1〜G0-6）をユーザー確認し、確認値で実運用設定テンプレートを確定する。数値を勝手に決めない。
3. ピン検証（`pin-b243c-extra.ps1 -VerifyOnly -Split B-243c-e1`）→ 静的検証（`verify-b243c-extra-static.ps1 -Split B-243c-e1`）→ 自己テスト（`test-b243c-extra.ps1`）。
4. `slot-2`（競合時 `slot-3`）予約キュー経由でステージ／Paper 26.2 実起動・2回連続 2-Bot ライブ PASS＆SHA-256 完全復元・リース解放を確認する。条件付き `NoLocatorBar` は `B-243c-e0` でマニフェストピン固定は必ず行い（`conditional: true`）、`B-243c-e1` では Paper 26.2 標準 gamerule で不足する場合のみステージ投入する。Paper 標準 gamerule 優先確認（`/gamerule locator_bar false` または `locatorBar`）を行い、充足する場合は JAR 非投入として記録する。`TAB` `enable-collision: false` 化は Gate 0 確認後の最小差分とする。
5. 独立パトロール4体（Ember×3＋SubQ Savant×1、Read-Only・新規セッション）で P0=0/P1=0 合格を確認する。
6. 監査記録・計画 `CLOSED PASS`・`main` 統合・片付けを行う。

### 完了条件

- [ ] Gate 0（G0-1〜G0-6）のユーザー確認値どおり実運用設定が確定している
- [ ] `-Split B-243c-e1` 必須7件＋条件付き予備 `NoLocatorBar` 1件＝計8/8 ピン検証（`-VerifyOnly`）PASS（ステージ投入は gamerule 充足時 7 JAR、不足時のみ 8 JAR）・静的検証 PASS（依存閉包・衝突検査含む）および自己テスト PASS
- [ ] `slot-2`（競合時 `slot-3`）で2回連続 2-Bot ライブ PASS＆SHA-256 完全復元・リース解放
- [ ] `FuguQoL`／`FuguLife`・`Jobs`／`FuguBags`・`FuguSignShop`・`FuguAuction`・`FuguTrade` との競合・二重XP・PDC保持の重点検証観点が合格している
- [ ] 独立パトロール4体（Ember×3＋SubQ Savant×1）P0=0/P1=0
- [ ] 監査記録・計画 `CLOSED PASS`・`main` 統合・片付け完了
- **未検証明記**: 実クライアント画面上の見た目・手触りの最終確認（ユーザー担当）、本番配備は別ゲート・別会話の明示 OK 時まで未実施。
