# B-251 検証記録「ボス×生活職 相互循環『覇王の残滓と達人の道』」

- **作成日**: 2026-12-19
- **状態**: **CLOSED PASS（今回スコープ = 実装済み Slice 1 / 2A / 2B の検証・統合）**
- **計画書**: [B-251-BOSS-LIFE-CIRCULATION.md](../batches/B-251-BOSS-LIFE-CIRCULATION.md)
- **設計正本**: [2026-12-15-BOSS-LIFE-CIRCULATION-DESIGN-DRAFT.md](../design/2026-12-15-BOSS-LIFE-CIRCULATION-DESIGN-DRAFT.md) / [2026-12-15-B251-SLICE2-SPEC.md](../design/2026-12-15-B251-SLICE2-SPEC.md)
- **ブランチ / Worktree**: `feat/b251-boss-life-circulation` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-boss-life-circulation`
- **最終コミット（main マージ込み）**: `bf089b28`（`main` `42401da2` を取り込み。B-251 実装＋パトロール修正の最終点）
- **証跡**: [2026-12-19-B-251-evidence-shots/](2026-12-19-B-251-evidence-shots/) / [単体テスト結果](2026-12-19-B-251-unit-tests.txt)

## 0. スコープ（今回の検証対象と未実装の別バッチ分離）

今回の統合対象は **実装済みの Slice 1 / 2A / 2B のみ**。ユーザー選択「実装済み分を検証・統合」に従い、以下は**未実装のまま別バッチへ分離**し、今回実装・有効化していない。

- 精錬（`残滓 + 石炭 → 精錬残滓`、MINER）
- 生活職 Lv10/30 解禁接続（`B-245` 合流後の接続）
- ボス弱点属性・体勢ゲージ深化（Wave B）
- マスタリー M1〜M10・週次巨匠試練・達人図鑑（Wave C）

既定ゲートはすべて **OFF** のまま（`fugu-cooking`: `boss-dishes.enabled: false`、`fugu-potions`: `boss-potions.enabled: false`、`fugu-crafting`: `boss-tools.enabled: false`）。精錬残滓を入手する経路が無いため、ゲート OFF のまま「ボス料理・王殺しの霊薬・砥石/補強を一覧/生成/消費できない」ことを単体テスト・ライブ・実クライアントで確認した。

## 1. 結果サマリ

| ゲート | 結果 | 内容 |
|---|---|---|
| 単体テスト（15モジュール・最終） | **PASS** | **444 suites / 2,976 tests / failures 0 / errors 0 / skipped 1**（skip は既知環境依存 `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`）。`--rerun-tasks --no-daemon`。ログ `%LOCALAPPDATA%\Temp\opencode\b251-merge-main-tests.log` |
| 単体テスト（main マージ前・B-251 最終） | **PASS** | 15モジュール 2,876 tests / failures 0 / errors 0 / skipped 1（コミット `1879998c`、`b251-tests5.log`） |
| 独立パトロール（初回 4 体） | **HOLD → 修正** | 初回 4 体のうち残滓・RPG/Raid 担当が P1 1・P2 1 を検出（他 3 体 PASS 相当）。修正後、再パトロール 4 体すべて **PASS（P0=0 / P1=0）** |
| 追加修正後の再パトロール（2 体） | **PASS** | 死亡保持の再 stash 保持・ハントメール一時エラー分類（`65b03d4c`）で Ember＋SubQ Savant **P0=0 / P1=0** |
| パス修正・シナリオ改修後の再パトロール（2 体＋2 体） | **PASS** | `5226f978` / `1879998c` の差分で Ember＋SubQ Savant 各回 **PASS（P0=0 / P1=0）** |
| 2-Bot ライブテスト（`b251-boss-life`） | **PASS（2 回連続）** | `slot-3` リース保持。各 10/10 ステップ PASS、`fuguVia=0`、`errors=1`（既知 `FuguProposalBridge` DEVELOPMENT secret 警告のみ）。残滓メール通知・`/fugu claim` 後 PDC・ゲート OFF 拒否を確認 |
| 実クライアント OpenGL（`alchemy-ui`・`-RequireCompanion`） | **PASS（2 回連続）** | 各 7 枚・`reportPass=true`・`fuguErrors=0`・`serverErrorCount=0`・Companion ゲート `verified=True`・config/properties/ops SHA-256 復元一致 |
| 独立 Visual QA（Gemini 4 Neon High） | **PASS** | 14 枚すべて合格。`P0=0 / P1=0 / P2=0 / P3=2`（既存 UI の説明文改行位置・ミニマップ端とバニラ効果アイコンの既存重なり。B-251 起因の回帰なし） |
| 検証スロット復元 | **PASS** | 使用前バックアップへ完全復元。2,287 ファイル SHA-256 照合 `ok=2287 / diff=0 / missing=0 / extra=0`。リース解放済み |
| 保護対象 | **未接触** | 本番 `26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit、本番プレイヤーデータ、秘密情報、人 OP 名。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは未編集（main 統合後に main 側で更新） |

## 2. 実装内容（検証対象）

- **ボス残滓 9 種**（ハント 5＋レイド 4）: 既存討伐/脱出報酬の冪等キーで付与、初回 1/MVP+1/追加 25%/日次上限 3（アシュヴァルド 2）/東京 02:00 リセット、メールボックス退避（`/fugu claim`）、二重付与なし、レイドは脱出成功のみ＋強制停止時 MVP なし。
- **横断保護**: `fugu_bosslife` 名前空間の残滓・加工品を取引/オークション/看板店/村人売却/ミニオン/ガチャ/ホッパー/クラフト/金床/醸造/かまど/自動工作台（Crafter）/入れ子容器（DataComponent 含む）で遮断。売却 0C・コイン産出 0。
- **死亡時保持**（`fugu-player-ux`）: escrow 除外＋残滓 stash＋`death_owner` フォールバック＋消滅呪い保護。
- **対ボス攻略準備品（ゲート既定 OFF）**: 覇王の饗宴 4 料理、王殺しの霊薬 4 種（同系 1 本・既存濃縮仕様準拠）、王殺しの砥石・補強 2 種（20 分/ボス 1 討伐消費・退出死亡で消去）。対象は `fugu_hunt_boss` / `fugu_raid_boss` のみ。
- **ゲート OFF 時**: ボス料理 4 種・霊薬 4 種・道具 2 種を一覧/生成/レシピ/管理コマンド/醸造から除外。精錬残滓の料理ステーション投入・調理開始・燻製回収を拒否（AI 創作料理への消費も防止）。ボス料理は `item_model` を付けずベース素材のバニラ見た目へフォールバック（リソースパック未定義モデルの欠損回避）。

### 2.1 独立パトロール指摘への修正（2026-12-19）

| コミット | 主な修正 |
|---|---|
| `ff0b9be8` | **P1**: ハント残滓の保留保存失敗リーク・日次上限迂回 → 保留追加＋確定マーク＋日次枠を単一保存の原子的処理にし、失敗時は3点すべてロールバック。**P2**: ハント直接インベントリ配布フォールバック廃止（同一 mailKey の保留維持のみ）。レイドの meta-null fail-closed・保留保存失敗ロールバック・旧形式 save-first・未知ID退避。CrafterCraftEvent ガード・5ファイルの DataComponent 容器列挙・BossPrepService 既定 applyFamily の事前検証。ゲート OFF 時の精錬残滓ステーション投入拒否・ボス料理 item_model フォールバック。死亡保持 stash 保存失敗時のドロップ返却。 |
| `65b03d4c` | 死亡保持の配布再 stash 専用メソッド（保存失敗時メモリ保持で即時消失を防止）。ハントメールボックスのエラー分類（一時系 7 種は OUTCOME_UNKNOWN で拒否回数増加・退避なし、恒久系のみ 5 回で退避）。 |
| `5226f978` | `HuntResidueService` 本番ストア生成の二重ネストパス（`hunt-residue.yml/hunt-residue.yml`）を正規 `plugins/FuguRpg/hunt-residue.yml` へ修正。`b251-boss-life` シナリオの2回連続向け頑健化（両 Bot 与ダメージ・MVP必須待ち撤去）。 |
| `1879998c` | 旧二重ネストディレクトリ残骸の安全移行（兄弟退避→内部ファイル移動→空dir削除→読込、失敗時は原本保持＋書込拒否）と回帰テスト。シナリオの Bot 再配置・無敵時間対策・日英成功述語・運用注記。 |
| `bf089b28` | 最新 `main`（`42401da2`）取り込み。コンフリクト3ファイル（`FuguCombatPlugin` / `CookingConfig` / `fugu-cooking/config.yml`）を両側保持で解消。意味的競合1件（`IngredientGuideCatalog` の `BOSS_REFINED_RESIDUE` switch 未対応）を追加修正。 |

### 2.2 独立パトロール最終判定（P0/P1=0）

- 初回 4 体: P1 1（ハント保留保存失敗リーク）/ P2 複数 → 修正。
- 再パトロール 4 体（`ff0b9be8`）: 全 **PASS**（残滓・保護・文書・SubQ Savant。Savant は P2 2 件を指摘 → `65b03d4c` で解消）。
- `65b03d4c` 差分 2 体: 全 **PASS（P0/P1=0）**。
- `5226f978` 差分 2 体: 全 **PASS（P0/P1=0）**。旧二重ネストディレクトリの P2 指摘 → `1879998c` で移行実装。
- `1879998c` 差分 2 体: 全 **PASS（P0/P1=0）**。Savant は移行2段階move間クラッシュの窓を P2 として指摘（データは退避先に残存し、通常起動では発生しない低確率事象。設計上の既知制約として記録）。
- `bf089b28`（main マージ）差分 2 体（Ember＋SubQ Savant）: 全 **PASS（P0=0 / P1=0 / P2=0）**。削除ファイル 0・コンフリクトマーカー 0、main 片側変更は意図修正 `IngredientGuideCatalog` 以外バイト一致、両側変更 9 ファイルは両側変更が過不足なく保持。P3 2 件（統合マニフェストの FuguCore ハッシュは運用上別途再生成、`IngredientGuideCatalog` ケースの単体テスト追加余地）は非ブロッキングとして記録。あわせてサーバー JAR への `clientBot` クラス混入 0 を確認。

## 3. 2-Bot ライブテスト（`b251-boss-life`）

- **環境**: `slot-3`（`C:\Users\12100f\AppData\Local\fugu-verify\slot-3`、Paper 26.2-87、port 1125 / RCON 25577）。coord lease `lease-c242d5157120`（verify-server + gui-client）を外部取得し、`live-test.ps1 -NoCoord` で実行。
- **配備**: 検証スロットの全 Fugu プラグイン JAR を本ブランチビルドで統一（`stage-prod` は preflight の Core ハッシュロックがブランチ差分で不一致のため、ビルド済み JAR を直接配置）。claim-proof 台帳はスロットデータを一時クリーン化して検証（後でバックアップ復元）。
- **実行**:
  - Run1: `20261219-034952-custom-p26316-b251-boss-life` → **PASS**（10/10、`fuguVia=0`、`errors=1` = `FuguProposalBridge` DEVELOPMENT secret 警告のみ）
  - Run2: `20261219-035122-custom-p628-b251-boss-life` → **PASS**（10/10、`fuguVia=0`、同上）
  - 証跡コピー: [live-test-run1.json](2026-12-19-B-251-evidence-shots/live-test-run1.json) / [live-test-run2.json](2026-12-19-B-251-evidence-shots/live-test-run2.json)
  - Run 間で `plugins/FuguRpg/hunt-residue.yml` を Paper 停止中に削除して日次枠をクリーン化（シナリオ注記どおり）。
- **確認結果**:
  - 3 Bot（fugubot1/2 が専用コロシアムへ `/hunt join`、fugubot3 圏外）参加。チョガス討伐で両参加者に残滓メール通知（Run1: ×2 / ×2、Run2: ×2 / ×1）。圏外 Bot は報酬・残滓なし。
  - `/fugu claim` 実行後、`郵便を N 件受け取りました claimStatus=CLAIMED saveObserved=true` を確認し、インベントリの `minecraft:amethyst_shard` に PDC `fugu_bosslife:residue_id=chogath_void_residue` を確認。
  - ゲート既定 OFF: `cook admin status` の `dishes=40`、`cook admin give fugubot1 boss_ignis_grill` →「ボス料理は現在無効です（boss-dishes.enabled: false）」、`fugupotion give fugubot1 boss_slayer_guard` →「種類が不正です」、インベントリにボス準備品マーカーなし。
  - properties / ops.json は実行前後 SHA-256 一致、Via JAR 削除確認。
  - `hunt-residue.yml` は正規パス `plugins/FuguRpg/hunt-residue.yml`（通常ファイル）に保存され、Run1 の内容（base/mvp 確定＋日次枠）が Run2 起動時に読み込まれることを実ファイルで確認。

## 4. 実クライアント OpenGL 検証（`alchemy-ui`・`-RequireCompanion`）

- **実行**: 同一 `slot-3` で 2 回連続。
  - Run1: `20261219-035845-slot-3-p28592-alchemy-ui` → **PASS**
  - Run2: `20261219-040004-slot-3-p12832-alchemy-ui` → **PASS**
  - 各: `reportPass=true`、`screenshots=7`、`clientExitCode=0`、`fuguErrors=0`、`serverErrorCount=0`、`serverFuguErrorCount=0`、`companionGateVerified=true`（`gateEnabled=True` / `configureAccepted=True` / `legacyFailOpen=False`）。
  - `FuguCore/config.yml`・`server.properties`・`ops.json` は実行前後 SHA-256 一致。
- **スクリーンショット**: [real-client-run1/](2026-12-19-B-251-evidence-shots/real-client-run1/) / [real-client-run2/](2026-12-19-B-251-evidence-shots/real-client-run2/)（各 7 枚、`report.json`・`summary.json` を含む）。
- **撮影時の環境対処（初回 → 再取得）**: 初回 run2 の `06-world-effects.png` に、検証スロットに残っていた `FuguSoundboard` 外部未到達パック URL のダウンロード失敗に伴うリソース再読込オーバーレイ（`MOJANG STUDIOS`）が写り、Visual QA が FAIL（P1）。検証スロットの `FuguSoundboard` パック送信を一時無効化して実クライアントを2回再取得し、14枚ともクリーンな画像に差し替えた（設定はバックアップ復元で原状回復）。

### 独立 Visual QA（Gemini 4 Neon High・実画像目視）

- **判定**: **PASS（P0=0 / P1=0 / P2=0 / P3=2）**。14 枚すべて視認確認。
- 所見: 非ネオン石造り＋木目/羊皮紙の v2 準拠、文字化け・豆腐・欠損テクスチャ・紫黒チェッカー・重なり/はみ出しなし。3D 禁断の錬金炉・赤橙色液体・浮遊素材・攪拌ゲージ・虹色オーラ/デコイ演出すべて正常。run1/run2 一貫。`Fugu図鑑 (4/23)`・`通常醸造 (19種)` でゲート OFF 時のボス霊薬混入なし。
- P3（既存・非ブロッキング）: ①`04-cauldron.png` 羊皮紙説明文の改行位置で閉じ括弧が次行に分割、②`06-world-effects.png` 右上のバニラ効果アイコンとミニマップ端の軽微な重なり。いずれも B-251 起因ではない既存事項。

## 5. 検証スロット復元・保護対象

- 使用前バックアップ: `%LOCALAPPDATA%\Temp\opencode\b251-slot3-backup-20261219-0300`（2,287 ファイル）＋ SHA-256 マニフェスト。
- 実クライアント検証終了後、`robocopy /MIR` で完全復元し、2,287 ファイルの SHA-256 照合 **ok=2287 / diff=0 / missing=0 / extra=0**。一時バックアップ・マニフェストを削除し、coord リース `lease-c242d5157120` を解放。
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit、本番プレイヤーデータ、`secrets/`、人 OP 名は未接触。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで未編集。

## 6. 残置・既知制約（非ブロッキング）

- **未実装（別バッチ）**: 精錬、生活職 Lv10/30 解禁、Wave B（弱点・体勢ゲージ）、Wave C（マスタリー・週次試練・達人図鑑）。ゲートは既定 OFF を維持。
- **`B222-D021`**（3D 錬金炉設置の保護判定迂回）は既存未解消の前提 P0。今回 `boss-potions.enabled` は OFF のままなので有効化しない。`boss-potions` を有効化する前に是正が必要。
- **統合マニフェスト**: `distribution/manifests/platform-s0-s3.json` の FuguCore ハッシュ/deploymentId は B-251 統合前のピンのため、`stage-prod-26.2.ps1` の preflight は統合後の FuguCore.jar と一致しない（既存運用項目。必要時に `compute-deployment-id.ps1` で再生成）。今回のライブ/実クライアント検証は検証スロットへ JAR を直接配備して実施した。
- **`B222-D022` / `D023`**（ミニオン保護の既存一部・未ロードチャンク売却）は既存どおり範囲外。B-251 は `fugu_bosslife` 名前空間と保護マーカーを追加。
- **DataComponent 容器列挙**: ヘッドレス単体テストでは Paper の DataComponent レジストリを初期化できないため、4 モジュール＋Core のテストは「プローブ失敗時に従来検出へフォールバックし既存挙動を壊さないこと」を固定。本番レジストリ稼働下での `CONTAINER`/`BUNDLE_CONTENTS` 実検出はライブ/実機のシュルカー・バンドル経路では未検証（参照実装 `fugu-trade/BagSoftDep` と同型）。
- **死亡保持の既知窓**: `restash` 保存失敗時のメモリ保持分は次回 flush 前のハードクラッシュで失われ得る（旧実装の即時消失より改善）。`takeForDelivery` の save-then-distribute による「保存後・配布前クラッシュで消失」トレードオフも既存どおり（増殖回避を優先）。消滅呪い wipe＋`keepInventory=true` 時のインベントリ内残滓は対象外。
- **既存制約（パトロール確定・損失/過小効果のみ）**: 牛乳は料理側 DISH 系のみ解除し、霊薬側は既存の牛乳解除仕様に従い POTION 系も解除。王殺し系の残り時間差併存は最大で遅い方の期限まで効果が残る。討伐時消費は直近 10 秒の貢献者判定（次回討伐/20 分でも消費）。damager を持たないボス由来ダメージは被ダメ軽減対象外。補強の耐久軽減はボス戦闘ウィンドウ中のプレイヤー全防具（サービス単位）。再ログイン時は既存料理バニラバフが復元され対ボス効果は再適用されない。ゲート ON 時の食卓/図鑑等のモデル表示はベース素材フォールバック（アイテム生成のみ `item_model` 非設定）。
- **旧レイアウト移行**: `hunt-residue.yml` がディレクトリだった場合の移行は起動時のみ。2 段階 move 間のクラッシュでは原本が退避ディレクトリに残り手動復旧が必要（通常起動では未発生。旧バグは未リリース開発ブランチのみ）。
- **ハントメール**: 恒久拒否 5 回で退避ファイルへ移動（サポート案内）。一時エラーは拒否回数に数えず同一 `mailKey` で再試行。
- **実クライアント `alchemy-ui` は既存画面の回帰確認**: 今回の実装範囲に新規 UI 画面・タブ・HUD は無く、ゲート OFF のためボス料理/霊薬/道具の新規表示は撮影対象外。新規 UI の目視はゲート有効化後の別バッチで実施する。

## 7. 統合

- 作業ブランチ最終コミット: `bf089b28`（`main` `42401da2` 取り込み済み）＋検証記録 `6251e88a`
- `main` 統合コミット: **`c34dc1d9`**（`merge(B-251): ボス×生活職 相互循環（実装済み Slice1/2A/2B）を検証・統合`）
- `main` 側 `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新: 統合後の main コミットで実施（B-251 実装済み範囲の完了と未実装別バッチ範囲を記録）
