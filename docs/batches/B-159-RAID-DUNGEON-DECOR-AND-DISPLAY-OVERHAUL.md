# B-159: レイドダンジョン建築・装飾・ギミック視覚演出＆Display Entity 豪華刷新

- **作成日**: 2026-12-06
- **状態**: **CLOSED PASS**（2026-12-06、`main` マージ `39ae7ee`・統合後回帰テスト PASS）
- **作業ブランチ / worktree**: `feat/b159-raid-decor`（`C:\Users\12100f\.local\share\opencode\worktree\779a04\b159-raid-decor`）
- **並列レーン ID**: `ses-b159-raid-decor`（対象モジュール: `fugu-raid` のみ。稼働中の `ses-b158-enchant-2048-wave3b` とはモジュール重複 0）
- **前提**: `B-149`（Fugu Raid Reborn）CLOSED PASS。
- **対象環境**: 検証スロット（`slot-2` / `slot-3`、`fugu-coord.ps1` 予約キュー経由）および実クライアント OpenGL 検証のみ。**本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・本番プレイヤー DB・秘密ファイルには一切触らない。**

---

## 1. ゴール / 非ゴール

### ゴール
ユーザー要望（「ダンジョン内の装飾が少なくて悲しい」＋「ギミック/宝箱の視覚演出セット＆Block/Item/Text Display 混ぜる豪華版」＋「完成後実機スクショ」）に応え、`fugu-raid` のダンジョン空間を「無表情な箱」から **重厚な建築美・3 テーマ固有の空気感・Display Entity 立体装飾・一目で分かる宝箱＆ギミック視覚演出** へ抜本刷新する。

1. **建築ディテール刷新（`RaidRoomArchitecture` 新設）**:
   - 全 39 テンプレート・全接続ドアウェイにアーチ・門柱・上部梁・スタブリブを追加。
   - 5〜9m の高天井空間（`ly >= 4`、ボスアリーナは `ly >= 8`）へコーベル持ち送り・交差梁・吊りシャンデリアを配置。
   - 3 テーマ（`FACILITY` / `ARCHIVE` / `VAULT_FORGE`）ごとに壁面レリーフ・床の経年劣化ノイズ＆安全インレイ（絨毯/産業ライン/溶岩脈）・コーナーセットピースを徹底差別化。
   - エントランス・リフト室・脱出室・3 テーマ別ボスアリーナ（20×20×9）に象徴的なランドマーク造形を導入。
2. **Display Entity 豪華装飾システム（`RaidDecorPlan` + `RaidDecorDisplayService` 新設）**:
   - サーバー完結（Companion 変更不要・衝突判定ゼロ・`setPersistent(false)`・`viewRange` 制限＆全体上限キャップ付き）で `BlockDisplay` / `ItemDisplay` / `TextDisplay` を決定論配置。
   - 掛け武器/工具ラック・計器盤・浮遊魔導書/水晶・大シャンデリア装飾リング・宝物山・フロア銘板・リフト/脱出ホログラム・3 ボス専用高天井モニュメントを配置し、Paper ネイティブ補間アニメーションで滑らかに浮遊・回転。
3. **宝箱＆ギミック視覚演出・3 テーマ環境演出**:
   - 宝箱のレア度別未開封マーカー＆微光パーティクル＋初開封時の開封バースト＆マーカー消去。
   - 施錠金庫（赤封印＋浮遊鍵→解錠消去）、ブレーカー（配電盤 Display＋起動切替）、強欲の祭壇（浮遊呪いクリスタル＋起動切替）、脱出ビーコン光柱＆防衛アラーム波動を実装。
   - 3 テーマ別の軽量環境パーティクル（蒸気/火花・魔導文字/胞子・火の粉/灰）と控えめな環境音を追加。

### 非ゴール
- `fugu-raid` 以外のモジュール（`fugu-companion-*`, `fugu-combat`, `fugu-villager-bridge` 等）のコード編集（`ses-b158-enchant-2048-wave3b` との競合回避）。
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、本番 DB・`bags.yml`・秘密ファイルへの接触。
- 既存の安全幾何不変条件（`P0` 十字 `ly=1..3 AIR`、チェスト/モブ導線 `ly=1..3 AIR`、ボスアリーナ中央 `5x5 ly=1..7 AIR`、`FORBIDDEN_MATERIALS`、6 面封鎖、単一パスボクセル予算）の緩和。
- UAC（管理者昇格）操作。

---

## 2. ロックした判断

| 項目 | 確定仕様 |
|---|---|
| **モジュール範囲** | `fugu-raid` のみ変更（テスト・docs 含む）。`CATALOG_SIZE = 39` 維持 |
| **幾何安全不変条件** | 全 202,176 部屋網羅テスト（`RaidRoomCatalogTest`）および `RaidBossArenaTest` の全アサーションを無緩和で PASS |
| **BlockData 契約** | Paper 26.2-87 正式 BlockState ID のみ使用（例: `minecraft:iron_chain[axis=y]`）。`PaperRaidBlockApplier.preflightBlockData` で全件検証 |
| **Display 安全性** | 全 Display に PDC `fugu_raid:decor_display=1` + `fugu_raid:decor_run_id`、`setPersistent(false)`、`setInvulnerable(true)`、`setViewRange(0.75f)`。起動/再生成/ラン終了/全員退出/disable で 100% 掃討 |
| **Display 負荷上限** | 1 部屋あたり上限＆全体上限キャップ（最大 320 体）を `RaidDecorPlan` で厳格保証 |
| **決定論性** | `RaidRoomArchitecture` / `RaidDecorPlan` ともに `SplitMix64` ベースで完全決定的・スレッドセーフ |

---

## 3. 実装ステップ

1. **Wave 1A**: `RaidRoomArchitecture.java` 新設＆`RaidRoomTemplate.java` 統合（全 39 テンプレート建築ディテール・3 テーマ差別化・特別部屋＆ボスアリーナ造形）＋単体テスト（202,176 部屋網羅＋新規 `RaidRoomArchitectureTest`）。
2. **Wave 1B**: `RaidDecorPlan.java`（純 Java プランナー）＋`RaidDecorDisplayService.java`（Display 生成/補間アニメ/宝箱＆ギミック視覚演出/環境パーティクル＆音/完全掃除）新設＆`RaidWorldService`/`RaidRunService`/`RaidGimmickService`/`FuguRaidPlugin` 配線＋単体テスト。
3. **独立パトロール**: 実装担当と分離してコード・BlockData・負荷・リーク・不変条件を監査（P0=0 / P1=0）。
4. **実機検証＆実クライアント OpenGL スクショ**:
   - 検証スロット確保 → `fugu-raid` JAR ステージ配備。
   - 2-Bot ライブテスト（`b149-raid-reborn`）2 回連続 PASS（回帰＆BlockData preflight 実 Paper 検証）。
   - 実クライアント OpenGL テスト（`real-client-test.ps1 -Scenario raid-reborn`）2 回連続 PASS＋全スクショ撮影。
   - 独立マルチモーダル Visual QA（Claude Sonnet 5.5）で全 OpenGL スクショを精査（P0=0 / P1=0、必要なら即改善＆再撮影）。
5. **統合＆クローズ**: `docs/audits/2026-12-06-B-159-verification.md`・`2026-12-06-B-159-visual-qa.md`・証拠スクショ保存 → `merge` リース経由で `main` 統合 → 統合後テスト → `STATUS.md` / `NEXT-CONTEXT.md` 更新 → リース＆レーン解放。

---

## 4. 完了条件

- [x] `RaidRoomArchitecture`・`RaidDecorPlan`・`RaidDecorDisplayService` 実装完了＆`:fugu-raid:test` 全 PASS（47 スイート 396 テスト・202,176 部屋網羅テスト＋新規建築/Display/ギミック演出テスト含む）。
- [x] 独立パトロール PASS（R2 全体 `P0:0 / P1:0 / P2:2`、R2.6 最終ポリッシュ差分 `P0:0 / P1:0 / P2:0`）。
- [x] 実 Paper 検証スロットで 2-Bot `b149-raid-reborn` 2 回連続 PASS（`fuguVia=0`、`displays=84/84`、全 BlockData 実機配置エラー 0）＋3 階層ツアー `b159-raid-decor-tour` PASS。
- [x] 実クライアント OpenGL `raid-reborn` 2 回連続 PASS（`fuguErrors=0`、`zeroOverlap=true`、`sky_px=0` 全 23 枚）＋独立マルチモーダル Visual QA（`opencode-go/claude-haiku-5-5` R3）PASS（`P0:0 / P1:0`）。
- [x] 検証レポート・Visual QA レポート・パトロールレポート・精選実機スクショ（13 枚）を `docs/audits/` へ保存。
- [x] `main` へ安全マージ（`39ae7ee`）＆統合後回帰テスト PASS、`STATUS.md` / `NEXT-CONTEXT.md` / 本計画書を `CLOSED PASS` 化、本番環境未変更・残留プロセス 0。
