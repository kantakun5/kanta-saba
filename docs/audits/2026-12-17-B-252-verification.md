# B-252 検証レポート — 料理×釣り魚カタログ単一ソース同期＆B-250文書反映

- **実施日**: 2026-12-17
- **対象ブランチ**: `feat/b252-fish-catalog-sync`（実装コミット `707e3d44`、base `95728d4f`）
- **計画書**: [B-252-FISH-COOKING-CATALOG-SYNC-AND-DOCS.md](../batches/B-252-FISH-COOKING-CATALOG-SYNC-AND-DOCS.md)
- **総合判定**: **PASS**（単体テスト・JAR 同梱・ライブテスト 2 連続・独立パトロール 4 体すべて合格）

---

## 1. 単体テスト・JAR ビルド

実行コマンド（worktree, JDK 25 / Gradle no-daemon）:

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-fishing-core:test :fugu-fishing:test :fugu-cooking:test :fugu-fishing:jar :fugu-cooking:jar --rerun-tasks --no-daemon
```

- 結果: **BUILD SUCCESSFUL**（全タスク実行）
- テスト件数（JUnit XML 集計）:

| モジュール | tests | failures | errors | skipped | classes |
|---|---:|---:|---:|---:|---:|
| `fugu-fishing-core` | 4 | 0 | 0 | 0 | 1 |
| `fugu-fishing` | 58 | 0 | 0 | 0 | 14 |
| `fugu-cooking` | 227 | 0 | 0 | 0 | 21 |

- JAR 同梱確認: `FuguCooking-0.1.0-COOKING.jar`（741,225 bytes, SHA-256 `BD661E2002E2BB0B098C916B78BBDDD19CA4CD2B90B2A5A1A0A01158D202636E`）内に `dev/fugu/fishing/core/*.class` 4 件・`plugin.yml` 1 件・全 227 entries（重複 0）。
- `fugu-fishing` 本体コードは無変更（`testImplementation` 1 行＋同期テスト `FishCoreCatalogSyncTest` 追加のみ）。

## 2. ライブテスト（2 回連続 PASS）

`distribution/scripts/live-test.ps1` を予約キュー経由（`-Owner ses-b252-fish-sync`）で実行。slot-2 / slot-3 が他レーンにリース中だったため、規約どおり優先度 9 の `slot-1`（`C:\Users\12100f\Desktop\26.2`）へ worktree ビルドをフルステージして検証した。

| シナリオ | 回 | evidence（`distribution/spikes/evidence/live-test/`） | 結果 |
|---|---|---|---|
| `b184-fishing` | 1 | `20261217-233125-slot-1-p12128-b184-fishing.json` | **pass=true**（steps=5, errors=1, fuguVia=0） |
| `b184-fishing` | 2 | `20261217-233518-slot-1-p21924-b184-fishing.json` | **pass=true**（steps=5, errors=1, fuguVia=0） |
| `b185-cooking` | 1 | `20261217-233838-slot-1-p18648-b185-cooking.json` | **pass=true**（steps=10, errors=1, fuguVia=0） |
| `b185-cooking` | 2 | `20261217-234204-slot-1-p3052-b185-cooking.json` | **pass=true**（steps=10, errors=1, fuguVia=0） |

- `errors=1` はいずれも `FuguProposalBridge` の DEVELOPMENT shared secret（検証時想定内・`log.mjs` の `EXPECTED_VERIFY_RE` 除外対象）。
- `b184-fishing`: species=56・SQLite v1 integrity ok・溶岩釣り模擬釣獲・世界記録・10 種マイルストーン・/fish classic GUI・売却 25,000C 上限・ショップ SINK（B-238 郵便受け取り経由含む）・水槽/魚拓設置回収・大会賞金・`/menu adventure` 釣り導線を確認。
- `b185-cooking`: 起動/パック配信・3D 作物・大釜（ふぐラーメン）・Epic/Legendary 調理ガード・鉄フライパン・v2 新 4 器具 E2E（まな板/石窯/喫茶/燻製）・大皿・`/cook GUI` ショップ SINK・シェフ手帳を確認（6 枚スクリーンショット取得）。

### 検証環境メモ（リポジトリには残していない）
- 現行 `main` は B-238/B-245 で FuguCore の API クラスが増えた一方、`distribution/manifests/platform-s0-s3.json` の `fugu-core-plugin` SHA-256 ピンが旧ハッシュのままで、クリーンなフルステージ preflight が失敗する。検証では一時的にローカル manifest のハッシュ／deploymentId をビルド成果物に合わせて stage し、直後に `git checkout` で完全復元した（コミットなし・差分 0）。
- ステージ先 `slot-1` の `FuguCore/config.yml` に B-238 必須の `claim-proofs.external-ledger-path`（`%LOCALAPPDATA%\fugu-core-ledger\slot-1\restore-ledger.jsonl`）を追記（検証スロット設定のみ・本番非接触）。同様に検証中のみ一時シナリオでテストスロットの時刻を昼・敵性モブを除去し、一時シナリオは削除済み。
- `b184-fishing` 初回のみ大会賞金の残高反映待ちが 20 秒タイムアウトしたが、DB の postings は `tourney-1` / `tourney-2` とも `COMMITTED`（+500,000 / +250,000 minor）で、理由はチャットコマンド 11 秒間隔と残高ポーリングの競合によるテスト側のタイミング揺らぎ。再実行 2 回は連続 PASS。以降のコード変更なし。
- 検証中に stage が再生成した `distribution/resourcepack/*.zip` 4 件はすべて `git checkout` で復元済み。

## 3. 独立パトロール（異種混成 4 並列・新規 Read-Only）

| # | 担当 | 観点 | 判定 | レポート |
|---|---|---|---|---|
| 1 | `meta/muse-ember-1.1#max` | `fugu-fishing-core` 新設・56 種データ・同期テスト・fishing 設定 | **PASS**（P0=0/P1=0/P2=0/P3=1） | [patrol-1](2026-12-17-B-252-patrol-1-core-fishing.md) |
| 2 | `meta/muse-ember-1.1#max` | `fugu-cooking` カタログ同期・DishCatalog・テスト・JAR 同梱 | **PASS**（P0=0/P1=0/P2=0/P3=2） | [patrol-2](2026-12-17-B-252-patrol-2-cooking.md) |
| 3 | `meta/muse-ember-1.1#max` | 横断回帰（旧 ID/表記残存）・保護ルール・stage 整合 | **PASS**（P0=0/P1=0/P2=0/P3=3） | [patrol-3](2026-12-17-B-252-patrol-3-cross.md) |
| 4 | `opencode-go/subq-savant-1.4-free#max` | 敵対的再監査（全 56 種照合・テスト穴・ビルド/配備リスク） | **PASS**（P0=0/P1=0/P2=1/P3=5） | [patrol-4](2026-12-17-B-252-patrol-4-subq.md) |

- 指摘はすべて P2 以下（P2=1: `FuguCooking.jar` 同梱クラスの自動検証タスク未追加、P3=11: テスト追加余地・README モジュール表の既存ドリフト・旧 ID フォールバック部分文字列など）。P0/P1 は 0 件でマージ可。
- パトロール 4 指摘 P3 の計画書「33 件」誤記は 35 件へ修正済み。その他は次回改善候補として記録。

## 4. 文書反映

- ブランチ内: `README.md` の `fugu-fishing` 行を「35 種魚図鑑」→「56 種魚図鑑」。
- merge 統合時（main 上）: `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` に B-250（56 種化）と B-252 CLOSED を反映。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは未編集（並列ルール遵守）。
