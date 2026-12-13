# B-219: 静的リソースパック自動統合＆単一配信ホスト化（`FuguUnifiedPack.zip`）

> **監査指摘を反映した修正版**: `C:\Users\12100f\Desktop\監査\B-219-UNIFIED-RESOURCEPACK-HOST.md`

- **作成日**: 2026-12-10
- **状態**: **設計完了・実装着手**
- **ブランチ / worktree**: `feat/b219-unified-resourcepack` / `fugu-wt/wt-b219-unified-resourcepack`
- **レーン ID**: `ses-b219-unified-rp`
- **対象モジュール**: `fugu-core-api`, `fugu-core-plugin`, `fugu-gacha`, `fugu-lounge`, `fugu-potions`, `distribution`

## 1. ゴール / 非ゴール

### ゴール
1. 静的リソースパック 3 本（`fugu-gacha`〔ガチャ＋レイド31種＋メールボックス〕、`fugu-lounge`〔3D家具一式〕、`fugu-potions`〔3D禁断の錬金炉〕）を 1 本の統合パック **`FuguUnifiedPack.zip`** へ自動マージするビルド基盤（`distribution/scripts/build-unified-resourcepack.ps1`）を構築する。今後 `distribution/resourcepack/<new-pack>/assets/` を追加するだけで自動的に取り込まれ、アセットパス重複はビルド時に即時エラー検知する。
2. **`fugu-core-plugin`** に単一の統合リソースパック配信ホスト（`UnifiedResourcePackHost`＋`UnifiedResourcePackListener`）と `fugu-core-api` の SPI（`UnifiedResourcePackService`）を実装し、検証環境はスロット別単一ポート（`slot-1: 8165` / `slot-2: 8265` / `slot-3: 8365`）、本番環境は既存 MediaGateway の `/packs/FuguUnifiedPack.zip` 経由（playit 1 本）で配信できる構成にする。
3. `FuguGacha` / `FuguLounge` / `FuguPotions` は `UnifiedResourcePackService` 稼働時に自動で単独 HTTP サーバー起動と重複 `addResourcePack` 送信を抑止し、再送要求は統合サービスへ委譲する（`UnifiedResourcePackService` 非稼働時は従来の単独動作へフォールバックし後方互換を維持）。
4. 動的生成パック 2 本（`FuguRpg` の BetterModel `build.zip`、`FuguSoundboard` の音声パック）は仕様どおり分離維持する（計 5 本→3 本へ削減）。

### 非ゴール
- **アセット中身の変更・軽量化は行わない**（ユーザー確定方針：スロット PNG 等の圧縮・編集は別バッチ）。
- `BetterModel`（`fugu-rpg`）および `FuguSoundboard`（`fugu-soundboard`）の動的パック統合は行わない。
- 本番サーバー（`[home]/Desktop/26.2 - コピー`）・`pins.json`・本番 DB・playit 設定には触れない。
- `docs/STATUS.md` と `docs/NEXT-CONTEXT.md` は作業ブランチでは編集しない（`main` 統合時に更新）。

## 2. 確定仕様（ユーザー合意済み・2026-12-10）

| 項目 | 確定方針 |
|---|---|
| 統合対象 | 静的 3 パック（`fugu-gacha` / `fugu-lounge` / `fugu-potions`）→ `FuguUnifiedPack.zip` 1 本化。動的 2 パック（BetterModel / Soundboard）は分離維持 |
| 配信ホスト | `FuguCore` 側へ単一集約（検証: 1 ポート `8165/8265/8365`、本番: 既存 MediaGateway `/packs/FuguUnifiedPack.zip` へミラーして playit 1 本配信） |
| アセット編集 | なし（純粋な統合と配信一本化のみ） |
| UAC 制約 | 管理者権限操作・昇格ダイアログ絶対禁止 |

## 3. 完了基準（品質ゲート）

1. **ビルド＆単体テスト全 PASS**: `fugu-core-api` / `fugu-core-plugin` / `fugu-gacha` / `fugu-lounge` / `fugu-potions` の `--rerun-tasks` 単体テスト全 PASS（既知環境スキップ除く）。統合ビルドスクリプト `build-unified-resourcepack.ps1` の正常動作・重複検知検証。
2. **独立パトロール合格**: 実装担当とは別の独立担当によるコードパトロールで `P0=0 / P1=0`。
3. **実 Paper ライブ検証（2 回連続 PASS）**: 検証スロット（`slot-2` または `slot-3`）へステージ配備し、単一ポート `8265`/`8365` での `FuguUnifiedPack.zip` 配信・重複ポート未起動・既存回帰シナリオの 2 回連続 PASS。
4. **実 Minecraft クライアント検証（証拠スクショ必須）**: Fabric クライアントで `FuguUnifiedPack.zip` を受信し、`fugu_raid` / `fugu_lounge` / `fugu_potions` 等のアセットが欠損なく描画されるスクリーンショットを `docs/audits/2026-12-10-B-219-evidence-shots/` へ保存し検証レポートへ記録。
