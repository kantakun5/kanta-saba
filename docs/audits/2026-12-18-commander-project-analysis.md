# 指揮官プロジェクト分析メモ（2026-12-18）

目的: 着任時の現行コード・状態・運用制約の把握。実装は未着手（次タスク指示待ち）。
最終更新: 2026-12-18 22:21 JST（指揮官セッション再確認: `fugu-coord status`・main HEAD・モジュール/Java ファイル数・稼働レーン警告を反映）

## 1. リポジトリ概要
- **Fugu Platform**: Minecraft Java 26.2 / Paper `26.2-87` ＋ Fabric Companion 44→**現行 53 モジュール**（`settings.gradle.kts` 実測 53。`fugu-fishing-core` / `fugu-tv-core` / `fugu-map-core` / `fugu-map` / `fugu-map-gateway` / `fugu-life-core` / `fugu-life` / `fugu-blockgen-worker` 等を含む。README/STATUS の「44 モジュール」表記は古い箇所あり）。
- 規模実測: Java ファイル 3,272 本（うち `src/test` 997 本、`build/` 除外）。
- Gradle マルチモジュール（Kotlin DSL）。JDK 25（`C:\fugu-work\tools\jdk-25`）、`GRADLE_USER_HOME=C:\gradle-home-fugu`。
- サーバー参加は **Fugu Companion（Fabric Mod）必須**（`companion-required: true` 既定、`B-200`）。
- 主な実行環境: 検証 `slot-1`（`C:\Users\12100f\Desktop\26.2`, 1123）、`slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`, 1124, AI 第 1 候補）、`slot-3`（`slot-3`, 1125, AI 第 2 候補）、**本番** `C:\Users\12100f\Desktop\26.2 - コピー`（25565, 明示 OK 時のみ）。

## 2. Git / 並列状況（2026-12-18 22:22 JST 時点）
- `main` HEAD: `47fdde5a`（B-254 DNS 調査メモの docs コミット）。その前 `fb1f0cdf`（B-254 NIC 適用成功の証跡・検証文書更新）、`b2d870f0`（B-253 完了記録）。
- **`main` は dirty（tracked 差分なし・未追跡のみ）**: 本メモ `docs/audits/2026-12-18-commander-project-analysis.md` と、22:21 前後に別セッションが作成した `docs/audits/2026-12-18-raid-deep-analysis.md`。後者は他セッションの作業物なので触らない。`B-254-dns-evaluation.md` は 47fdde5a でコミット済み。NIC 証跡ディレクトリは `fb1f0cdf` でコミット済み。
- `fugu-coord.ps1 status`（22:19:44）: **slot-2 使用中** `ses-b255-fish`（`lease-6734b15ae436`、期限 22:38:35）。`slot-3` / `slot-1` 空き。`gui-client` / `merge` / `media-gw` 空き。待ちキュー 0 件。
- 稼働レーン 10 件: `ses-b210-lounge-world-roulette`, `ses-b215-tab-overhaul-pay`, `ses-b243-legacy-plugins`, `ses-b234b-fugu-tv-paper`, `ses-b233b-fugu-blocks-paper`, `ses-b251-boss-life-circulation`, `ses-b249h-kantalab-mocap-reel`, `ses-b242j-map-ui-final-polish`, `ses-b221-g2b`, `ses_d97ed0d35ffe3hL45DPZXl8VE9`（`feat/b255-fish-67-species`、`fugu-fishing`/`fugu-fishing-core`/`fugu-cooking`/`fugu-companion-client`/`fugu-companion-fabric`/`fugu-command-hub`/`distribution`/`docs`）。大半は `[STALE]` 表示だが、B-255 は現在実際に slot-2 を使用中。直近も別セッションが main に docs コミットしており、STALE 表示＝完全停止とは限らない。**着手時は必ず worktree 隔離＋lane-register**。
- 警告（レーン競合 3 件）: `b242j` ↔ `b221-g2b`（distribution, docs）、`b242j` ↔ `b255`（fugu-companion-fabric, distribution, docs）、`b221-g2b` ↔ `b255`（distribution, docs）。次タスクが `fugu-fishing` / `fugu-cooking` / `fugu-companion-*` / `distribution` / `docs` に触れる場合は B-255 稼働中として重複確認・マージ順序調整が必要。
- 未マージの主なレーン: `feat/b233b-fugu-blocks-paper` 6 コミット先行、`feat/b234b-fugu-tv-paper` 34 先行、`feat/b243-legacy-plugins` 7 先行、`feat/b251-boss-life-circulation` 1 先行、`feat/b215-tab-overhaul-pay` 2 先行。
- `check-main-clean` = clean=false（未追跡ファイルのみ。22:19 時点は本メモ 1 件、22:21 に別セッションの `2026-12-18-raid-deep-analysis.md` が追加。main の tracked 差分はなし）。

## 3. 直近完了（正本: docs/NEXT-CONTEXT.md / docs/STATUS.md）
- **B-253**（CLOSED PASS, `main` `b9fe93ad`）: ごはん食材大幅追加。新作物6＋新食材36（総食材48・総作物12）、ドロップ・大釜クラフト10種・RP190モデル・`CookingGui` 3ページガイド。`:fugu-cooking:test` 237 PASS、独立パトロール4体 `0/0`、`slot-2` ライブ2連続 PASS＋回帰 PASS。
- **B-254**（CLOSED, `main` `f3785ee5` → 追記 `fb1f0cdf`/`47fdde5a`）: ネットワーク安定化ツールキット `network-soak.ps1` / `fugu-nic-tune.ps1`、`docs/ops/NETWORK-STABILITY.md`。NIC 省電力 4 項目（`*EEE`/`EnableGreenEthernet`/`GigaLite`/`PowerSavingMode`）は 2026-12-18 22:04 に UAC 承認のうえ無効化し、変更後監査・soak 2 回の証跡をコミット済み。DNS は IIJ `202.12.27.33` が再帰解決を返さないことを実測し、現行 DHCP DNS 維持を推奨（調査メモ `2026-12-18-B-254-dns-evaluation.md` をコミット済み）。
- **B-245c＋補遺**（`main` `e1bd0538` / `4b45b5f1`）: Fugu Life Wave 3 UI/HUD/FLV1/サーバー配線、実機ギャラリー（OpenGL 2連続 PASS、Visual QA PASS）。
- **B-250/B-252**: 釣り56種化・料理×釣りカタログ単一ソース同期（`fugu-fishing-core`）。
- **B-238**: 導線再編 Wave C（4商人21設備集約・Core V15 1-TX 郵便購入基盤）。
- **B-248**: ガチャ確定天井5経路＋本体50連天井、`B222` 既知欠陥是正。
- その他: B-209（アシュヴァルド）、B-242（Map 全 Wave）、B-249a〜g（全6職95技モーション刷新）、B-228a/B-235（ラウンジ）、B-185/B-240/B-246/B-247（料理）、B-241（戦闘演出）、B-233a/B-234a（Block Studio/TV Wave1）、B-222（全モジュール監査・欠陥台帳）。
- 本番 `26.2 - コピー` は完全未変更。B-092（本番一括配備）はユーザーの実機手触り確認＋その会話での明示 OK 待ち。

## 4. 次バッチ候補（STATUS.md 残件より）
1. **B-233b**（Block Studio Wave 2: `fugu-blocks` Paper プラグイン、SQLite WAL、PDC、`BlockScriptVm`、権威トークン）。既存レーン `feat/b233b-fugu-blocks-paper` が [STALE] で存在（最新コミット `9b6744cf`、未マージ）。
2. **B-234b**（Fugu TV Wave 2A）: 一部ゲート着工承認済み表記、`feat/b234b-fugu-tv-paper` レーン [STALE] 存在。
3. **B-234b-2 / B-234c / B-234d**（TV 後続、各独立承認待ち）。
4. **B-236〜B-239** 導線再編の残り（Wave D = B-239 等）。
5. **B-137**（戦闘96スキル拡張、未起票）。
6. **B-092**（本番配備、ユーザー OK 待ち）。
7. ユーザー実機手触り確認チェックリスト（`docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md`）。

## 4.5 現行コードの構造確認（22:21 再確認）
- `settings.gradle.kts` の include は **53 モジュール**。Java ファイル実測 **3,272 本**（`src/test` 997 本、`build/` 除外）。
- 純 Java 契約/コア層（`fugu-contracts`, `fugu-*-core`, `fugu-core-api`）と Paper プラグイン層、Fabric Companion 層（`fugu-companion-client` 203 main / 110 test、`fugu-companion-fabric` 33 main / 58 test + `src/clientBot`）、外部ゲートウェイ/Worker 層（`fugu-media-gateway`, `fugu-map-gateway`, `fugu-blockgen-worker`）が分離されている。
- 大規模モジュール上位: `fugu-companion-client`(203+110), `fugu-gacha`(113+44), `fugu-raid`(105+61), `fugu-combat`(89+41), `fugu-rpg`(87+44), `fugu-core-plugin`(84+38), `fugu-lounge`(78+51), `fugu-enchant-bridge`(75+26), `fugu-player-ux`(71+21), `fugu-core-api`(70+23), `fugu-cooking`(69+22), `fugu-contracts`(63+10), `fugu-discord-hub`(62+30), `fugu-life`(60+25), `fugu-villager-bridge`(57+32)。（main+test の Java ファイル数）
- ビルドは Gradle Kotlin DSL、JDK 25。出力は worktree ごとに `%LOCALAPPDATA%\Temp\fugu-build\<slug>-<hash8>\<module>` へ自動分離。`distribution/artifacts` は自動解決。
- 正本文書の役割分担: 設計要件は `plans/`、実装進捗は `docs/STATUS.md`、超要約は `docs/NEXT-CONTEXT.md`、作業計画は `docs/batches/`、検証/パトロール証跡は `docs/audits/`、プレイヤー向けUI規約は `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`。
- 既存文書の古い表記: `README.md` / `docs/README.md` / `docs/STATUS.md` の一部に「全 44 モジュール」が残るが、実コードは 53 モジュール。コード変更時は実測を正とする。

## 5. 開発規律・品質ゲート
- 実装前に必ず `docs/batches/` へ計画書作成→最終監査官（別担当）へパス提出→CLOSED 化。
- 指揮官は実装しない。実装は **Muse Ember 1.1-max** に並列委譲。自己検証禁止。
- 独立パトロール: **Muse Ember 1.1-max ×3 ＋ SubQ Savant 1.4-max ×1** の異種混成 4 体並列、対象バッチ/モジュール単位に分割、Read-Only。
- 検証: 対象モジュール単体テスト全実行（既知環境依存 2 件を除く）、ライブテスト 2 回連続 PASS、独立パトロール合格、ゲーム内はスクリーンショット証拠付きのみ「検証済み」。
- 保護: 本番フォルダ・`distribution/client-installer/pins.json`・本番 Gateway/playit 設定はその会話の明示 OK 時のみ。本番プレイヤー DB/`playerdata`/`bags.yml` 不触。`secrets/`・`*.secret`・API キー・webhook・`ai-worker/` は出力/コミット禁止。OP 名・ボット名制約。
- 作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない（計画書と `docs/audits/` のみ）。`main` 統合時に更新。
- 数値・仕様の新規決定は必ずユーザー確認（質問ツール）。判断に迷えば勝手に進めない。

## 6. ツール・モデル構成（確認済み 2026-12-18 22:13）
- 利用可能モデル（`tools.opencode.models` 実測）: `meta/muse-ember-1.1`（variants: minimal〜max、別名 `opencode-go/muse-ember-1.1`）、`opencode-go/subq-savant-1.4-free`（variants: low/high/max、beta。`opencode/subq-savant-1.4-free` もあり）。
- サブエージェント: `ember-max`（実装）、`ember-patrol`（Read-Only パトロール）、`explore`、`general` 等。異種パトロールには `harness_bus_call_opencode` 等で `opencode-go/subq-savant-1.4-free`（effort max）を併用する。
- 主要スクリプト: `fugu-coord.ps1`、`live-test.ps1`、`real-client-test.ps1`、`stage-prod-26.2.ps1`、`rollback-26.2.ps1`、`build-unified-resourcepack.ps1`。

## 7. 未確定・要確認
- **実際に着手する実装タスクはユーザーの次指示待ち**（本メモは着任時分析のみ。コード変更・計画書作成・実装は未着手）。
- 本メモ（未追跡）のコミット可否・タイミングは未確定（main へ docs コミットするか、実タスクの worktree へ持ち込むか）。現時点では tracked ファイルを一切変更していない。
- 計画書の状態確認（22:12 時点・文字化けのため要再確認）: 未 CLOSED 候補は `B-092`（本番 OK 待ち）、`B-186`、`B-216`、`B-219`/`B-220`（実装済み表記）、`B-221`、`B-222`（Phase 4 待ち）、`B-234`、`B-236`/`B-237`/`B-239`（計画）。`B-233b`・`B-234b` はレーン側に未マージ実装コミットあり。`B-249h` はレーン側 `IN_PROGRESS`。

## 8. 次タスク受領時の指揮官手順（予約）
1. ユーザー指示の対象・仕様・数値を確認。曖昧な点や新規数値は `question` で確認し、勝手に決めない。
2. 専用 worktree を作成してセッションを移動し、`fugu-coord.ps1 lane-register` へ登録（B-255 等の稼働モジュールと重複時は事前確認）。
3. 現行コードを対象モジュールに限定して確認し、`docs/batches/<ID>.md` に計画書を作成。**実装前に計画書パスを最終監査官へ提出**。
4. 実装は `ember-max`（Muse Ember 1.1-max）へファイル非重複で並列委譲。担当者に自己検証させない。
5. 独立パトロールは `ember-max`/`ember-patrol` ×3 ＋ `opencode-go/subq-savant-1.4-free#max` ×1 を対象バッチ/モジュール単位に分割して並列実行。
6. 対象モジュール単体テスト全実行＋既知環境依存 2 件の扱いを記録し、結果を `docs/audits/` に保存。ライブ検証は 2 回連続 PASS、ゲーム内はスクリーンショット証拠付きのみ「検証済み」。実クライアントの最終目視はユーザー担当。
7. テスト・パトロール合格後に `merge` リースを取得して `main` へ統合し、計画書を CLOSED 化、`STATUS.md`/`NEXT-CONTEXT.md` 更新、lane-done・worktree 片付け。本番 `26.2 - コピー` と `pins.json` は明示 OK がない限り触らない。

## 9. 残っているワークスペース棚卸し（2026-12-18 22:26 JST・読み取り専用調査）

`git worktree list` 20 件（main 含む）を調査。`ahead/behind` は `main` 基準、dirty は未コミット件数。**他セッションが進行中の worktree には触らない。**

### 9.1 いま進行中（別セッションが作業中・最新更新あり）
| レーン / Worktree | Branch | ahead/behind/dirty | 現状と残り |
|---|---|---:|---|
| B-233b Block Studio Wave 2 | `feat/b233b-fugu-blocks-paper` (`wt-b233b-fugu-blocks-paper`) | 6 / 80 / 4 | **P2-MAINT 実行中**（`docs/batches/B-233b-P2-MAINT-RUN.md` IN_PROGRESS、p2-maint ハーネス 3 ファイルを 22:22〜22:23 も更新中）。P2 までは合格済み。P2-MAINT → 独立パトロール/実走 → P3 → main 統合は未了。 |
| B-234b Fugu TV Wave 2A | `feat/b234b-fugu-tv-paper` (`wt-b234b-fugu-tv-paper`) | 35 / 80 / 0 | 実装 95 ファイル・約 4 万行追加済み。22:14 に Gate 3 方式 A 隔離（`stage-tv-verify.ps1`）修正コミット。**Gate 3 実機検証・最終監査・承認⑤ main 統合前**。 |
| B-255 釣り 67 種化 | `feat/b255-fish-67-species` (`b255-fish-67-species`) | 1 / 1 / 1 | **現在 slot-2 をリース中**（`ses-b255-fish`）。新魚 11 種・テクスチャ 12 枚・67 種報酬実装コミット済み、`tmp-b255-prep.mjs` 未追跡。ライブ/パトロール/監査未了。 |
| B-242j Map UI 最終仕上げ | `feat/b242j-map-ui-final-polish` (`b242j-map-ui-final-polish`) | 0 / 2 / 9 | 計画書は「実装中」。Companion HUD 配置純粋関数・Web 文言・テスト/シナリオの 7 tracked 変更＋新規 2 ファイルが**未コミット**（22:05〜22:09 更新）。テスト・パトロール・コミット・main 統合前。 |
| B-221 G2B 配布ピン更新 | `feat/b221-g2b-pins` (`wt-b221-infra-impl`) | 0 / 1 / 10 | pins/installer-manifest/version/releases/packwiz 4 ファイルの計 8 tracked 変更＋計画・検証証跡が**未コミット**（22:19 検証文書更新）。検証は概ね実施済みだが **独立パトロール 4 体・コミット・main 統合前**。`pins.json` を含むため明示承認境界に注意。 |

### 9.2 実装済みだが検証・統合待ち（作業停止中）
| レーン / Worktree | Branch | ahead/behind/dirty | 現状と残り |
|---|---|---:|---|
| B-251 ボス×生活職相互循環 | `feat/b251-boss-life-circulation` (`wt-boss-life-circulation`) | 1 / 66 / 0 | Slice 1/2A/2B 実装＋各独立パトロール合格（clean）。計画書状態「実装完了／検証待ち」。**2-Bot ライブ 2 連・実クライアント OpenGL 2 連＋スクショ・独立 Visual QA・最終横断パトロール・main 統合が未実施**。精錬/生活職 Lv 解連携は B-245 合流後・既定 OFF。 |
| B-243a Enchant/QoL 再構築 | `feat/b243-legacy-plugins` (`wt-b243-legacy-plugins`) | 7 / 82 / 4 | Wave 1a〜2・Gate 2B ハーネスまで実装、Gate 2B 独立パトロール PASS 文書あり。ただし `verify-b243a-sandbox.ps1` / `ShopStore.java` / `ShopStoreTest.java` の修正と `docs/audits/evidence/B-243a/` が**未コミット**（12/15〜16）。**Gate 3 実機実証（WFP 遮断・隔離実行・2-Bot 2 連）・Gate 4 main 統合前**。 |

### 9.3 旧・未統合レーン
| レーン / Worktree | Branch | ahead/behind/dirty | 現状と残り |
|---|---|---:|---|
| B-215 TAB 総合刷新＆`/pay` | `feat/b215-tab-overhaul-pay` (`C:/fugu-wt/wt-b215-tab-overhaul-pay`) | 2 / 206 / 0 | 12/09〜10 に大規模実装・実機検証文書・KantaLab 文書あり。以降停止し **main 未統合**（Core V15/V16・Companion に大規模差分、現在の main と競合見込み）。計画書の状態表記は古い「DESIGN」のまま。 |

### 9.4 アーカイブ・統合済み・掃除候補（実装の残り物ではない）
- 統合済み・clean（worktree 片付けのみ）: `feat/b209-ashvald-boss`、`feat/b238-navigation-wave-c`、`feat/b245-life-jobs-revival`、`feat/b249h-kantalab-mocap-reel`（すべて ahead=0・dirty=0）。
- 旧 WIP / アーカイブ（触らない・必要なら別途整理）: `wip/jolly-wolf-tab-pay`（ahead 1・旧 B-134〜136）、`wip/quiet-wolf-b135-b138-menu-hub-ui`（ahead 2・dirty 3）、detached `quiet-pixel`（ahead 2・dirty 5・B-125/126 旧 progress）、detached `sunny-river`（dirty 3・B-130 旧）、`b165-market-boards`（dirty 3・旧 B-166 証跡/ボット）、`b169-pet-reborn`（dirty 2・旧 Pet UI）、`design-boss-combat-life`（未追跡設計メモ 2 件のみ）。

- `main` 自身の未追跡: 本メモと別セッションの `docs/audits/2026-12-18-raid-deep-analysis.md`（触らない）。
