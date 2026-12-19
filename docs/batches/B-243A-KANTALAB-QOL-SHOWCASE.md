# Batch B-243a-KANTALAB-QOL-SHOWCASE: B-243a エンチャント＆QoL 23機能を5カードに分割し実機スクショ＋Animated WebPで KantaLab 配信

- **状態**: `CLOSED PASS`（2026-12-20 00:28 JST：最終メディア25点・独立パトロール4体／Visual QA／`main` 統合 `5bb16ba6`／共有 `:8002` 再起動／公開 `https://knt5.com/progress/` 最終確認まで完了）
- **作成日**: 2026-12-19
- **ユーザー依頼（2026-12-19）**: 「入れた要素たちをわけてカンタラボに実機スクショとアニメーションを使い分けて配信して」
- **関連**: [B-243A-ENCHANT-AND-QOL-REBUILD](./B-243A-ENCHANT-AND-QOL-REBUILD.md)（凍結設計書・編集禁止） / [Gate 3 検証記録](../audits/2026-12-19-B-243a-gate3-verify-report.md) / [B-243a main 統合記録](../audits/2026-12-19-B-243a-main-integration.md) / [B-274 KantaLab ショーケース計画](./B-274-KANTALAB-LIFE-COMBAT-BOSS-SHOWCASE.md)
- **担当モジュール**: `fugu-companion-fabric`（ClientBot 実機撮影シナリオ）／`distribution`（実クライアント実行オーケストレーター・検証スクリプト）／`fugu-qol`（Q-12 封印上限・走査期限・SQLite schema migration の実装不具合修正）／`docs`（計画・監査・実機メディア）／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab 5カード登録・テスト）
- **作業ブランチ / worktree**: `feat/b243a-kantalab-showcase` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243a-kantalab-showcase`（起点 `main` `a6d7721d`）
- **保護境界**: 本番 `26.2 - コピー`・`pins.json`・本番 DB／`playerdata`／`bags.yml`・本番 Gateway／playit・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。人間 OP 名 5 名は不使用（ボットは `fugubot1`〜`fugubot3` のみ）。検証スロット（`slot-3` 主・`slot-2` 補完）は変更前に退避・SHA-256 記録のうえ復元し、リースを解放する。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチでは編集しない。

---

## 1. ゴール / 非ゴール（実績差分込み）

### ゴール
1. B-243a で追加した全要素（E-01/E-02 と Q-01〜Q-23 の計25機能）を、**5枚の KantaLab ショーケースカード**に分割して配信する。全カードの公開文面・キャプションに全機能が登場する。Q-23 は検証スロットに履歴管理プラグインが無く、発行ガイダンス/エラー文に内部プラグイン名が露出するため**公開メディアを外し本文・specs の説明のみ**とする（カード5は 4媒体）。
2. 各カードは実機クライアント（Fabric Companion ClientBot）の実画面から生成した静止画 PNG と Animated WebP を混在させる。当初計画 26 メディアから Q-23 公開回避で **最終25メディア（静止画13・アニメーション12）** とする。
3. 実機メディアは推測・合成・他素材流用で作らず、実際に機能を発火させた OpenGL フレームバッファ連番を `ffmpeg libwebp_anim` でループ Animated WebP 化する。**実績仕様**: Animated WebP はクライアント画面比に合わせ 960×638（計画の 960×540 から変更）、PNG は実機 1084×720 のまま（計画の 960×540/1280×720 から変更）。各2MiB未満・全点 VP8X ANIM。
4. KantaLab の既存機能・既存メディア・他レーン変更を壊さず、`:8013` で API/AI検索/実ブラウザ E2E、独立パトロール4体・Visual QA を PASS 後、`main` 統合・共有 `:8002` 再起動・公開確認まで完了する。

### 非ゴール（実績差分）
- ゲーム本体の仕様・バランス・見た目の変更、B-243a 凍結設計書の改訂。ただし検証中に Q-12 が通常の平地チャンクで封印不能になる実装不具合を特定したため、最小修正として `ChunkSealTracker.MAX_CELLS_PER_CHUNK` 2048→4096、`CreeperRestorePlanner.scanDeadlineExceeded` 4ms→25ms、SQLite `creeper_chunk_provenance.cell_count` CHECK 2048→4096（`CreeperStore` の上限コメント・エラーメッセージも4096へ統一）を実施した。既存 `user_version=1` DB 向けには、単一トランザクションで旧テーブルをリネーム→新 DDL 作成→既存行を保持コピー→旧テーブル削除→canonical schema 検証＋`foreign_key_check`→コミット（失敗時はロールバック）するマイグレーションを追加した。対応テストは `CreeperRestorePlannerTest`・`CreeperStoreTest`・`QolDatabaseTest` の**3ファイル**を更新（`QolDatabaseTest` に既存行保持・3000件受理・4097件拒否・FK復元を検証する migration テスト1件を追加、既存テストの期待値更新）。ゲーム仕様・バランスの変更ではない。
- 他レーンが共有 Platform に加えた変更の削除・巻き戻し。
- KantaLab の大規模 UI 改修（5カード表示に必要な最小限の追加のみ）。

---

## 2. 5カード構成とメディア割当（最終計25点）

保存先: `docs/audits/2026-12-19-B-243a-qol-showcase/`。各カードディレクトリ `b-243a-1/`〜`b-243a-5/`。

| # | カード key | feature id | play | 対象要素 | 最終メディア数（アニメ＋静止画） |
|---|---|---|---|---|---:|
| 1 | `B-243A-1` | `feat-qol-enchant-anvil-showcase` | `life` | E-01 BetterMending / E-02 Anvil 40+ | 3（2＋1） |
| 2 | `B-243A-2` | `feat-qol-player-assist-showcase` | `life` | Q-01 DurabilityAlert / Q-02 TotemReplacer / Q-03 AnvilRepair / Q-04 AutoTool / Q-05 AttackThrough | 5（2＋3） |
| 3 | `B-243A-3` | `feat-qol-world-build-showcase` | `life` | Q-06 FarmProtect / Q-07 DoubleDoors / Q-08 KnockOnDoor / Q-09 AttolloElevator / Q-10 ConcreteMixer / Q-11 InvisibleItemFrame | 6（4＋2） |
| 4 | `B-243A-4` | `feat-qol-survival-fun-showcase` | `combat` | Q-12 CreeperRecover / Q-13 Catnip / Q-14 AxolotlPersistent / Q-15 SnowballFight / Q-19 LightningBoost / Q-20 StopDropNRoll / Q-21 NoEndermanGrief | 7（3＋4） |
| 5 | `B-243A-5` | `feat-qol-server-utility-showcase` | `life` | Q-16 DragonRewards / Q-17 MultiBedRespawn / Q-18 PeriodicAnnouncements / Q-22 FuelChunkLoader / Q-23 InspectStickBridge（メディアなし） | 4（1＋3） |

- 各メディアの撮影内容は `docs/audits/2026-12-19-B-243a-kantalab-showcase.md` §2.1 と `capture-report.json` を正本とする。キャプションは実撮影内容と一致させ、未検証の動作・映っていない画面を「確認できます」と書かない（Q-19 は「雷雨時に落雷が起こりやすくなる仕組み」に弱め追加分の個別判定映像なしを明記、c2-02 はオフハンド枠変化でなく吸収・体力・所持数、c5-04 は実測仕様追記＋給油/一覧表現へ調整）。
- 公開文面に内部語（`B-243a`・`fugu-*`・`FuguQoL`・CoreProtect 等の内部プラグイン名、ボット名、パス、ポート、内部エラー文）を出さない。`/qol`・`/beds`・`/chunkloader` は公開コマンド日本語グロッサリで OP 専用 subcommand を露出しない。

---

## 3. 実機撮影シナリオ設計（実績）

- 新規 `B243aQolShowcaseBotScenario.java`（通常＋`polish`/`creeper`/`dragon`/`fire` フォーカス）を新設し、`FuguClientBotMod.java` に `b243a-qol-showcase` 登録、`real-client-test.ps1` に既定 `TimeoutSec=600` 分岐を追加。**実績タイムアウト**: シナリオ内ハード 540 秒、スクリプト既定 `TimeoutSec=600`（実行時は 360/420/240 等を指定）。
- Q-12 補完（`creeper` フォーカス）は `FUGU_BOT_B243A_Q12_ORIGIN`/`BIOME` で探索原点とバイオームを指定でき、柔らかい地表対象・チャンク内側・周囲水チェック・視線レイキャストによる遮蔽のないカメラ位置選択（`chooseQ12ObservePos`）を行う。最終撮影は開けた平原・通常クレーター設定。
- 検証スロットは `slot-3` を主、補完（dragon/fire/polish/creeper）は `slot-2` を使用。撮影中のみ最小 Fugu JAR 構成・検証用 QoL config（定期アナウンス1分間隔等）・Q-12 用の一時設定を適用し、終了後に SHA-256 一致で復元した。

---

## 4. メディア加工・証跡（実績）

- 生フレーム・`report.json`・ログは `distribution/spikes/evidence/real-client/<runId>-b243a-qol-showcase/` に保存。公開用メディアは `docs/audits/2026-12-19-B-243a-qol-showcase/b-243a-<n>/`。
- 仕様は 960×638 WebP（各 10fps 基本、Q-12 は 5fps の実測）・1084×720 PNG。`media-manifest.json` に寸法・フレーム数・fps・尺・サイズ・SHA-256、`capture-report.json` に primary run・補完（polish/dragon/fire/c4-01）・`finalMediaSources`・Q-23 除外理由を記録。
- 再現スクリプトは `docs/audits/2026-12-19-B-243a-qol-showcase/tools/` に保存。
- コンタクトシート（カード5枚＋アニメ2枚）と実ブラウザ E2E スクリーンショットで独立 Visual QA を実施。

---

## 5. KantaLab 反映（実績）

- `collector.py`: 先頭5カード（`B-243A-1`〜`5`）、`_DATES`・`_COMMANDS`・`_SHOT_SPECS`（25点、Q-23 なし）、`/qol`・`/beds`・`/chunkloader` 公開安全グロッサリ（play=life、OP 専用 usage 非公開）。`lab.js`: `SHOWCASE_MEDIA_FEATURE_IDS` 追加。`ai_search.py`: シノニム追加。
- `tests/test_collector.py` / `test_ai_search.py`: curated 78 件・先頭一覧・件数 **3/5/6/7/4**・kind・キャプション一致・メディア HTTP/nosniff/バイト一致・公開安全・禁止語・コマンド日本語回帰・AI検索を検証。外部 Platform は非 git 共有のためバックアップ・外科的編集のみ。
- 実カタログ件数は 76件（既存 B-137/B-138 が docs/batches 未配置のため。B-243A 起因の退行ではない）。

---

## 6. 検証・公開反映ゲート

1. ClientBot シナリオ実装・コンパイル・`:fugu-qol:test`（420 passed/1 skipped）・`:fugu-qol:jar`。
2. 実機撮影（本撮影 run1〜5＋補完A/B＋polish再撮影＋最終 c4-01）とスロット SHA-256 復元・リース解放。
3. 最終25メディア生成・manifest・コンタクトシート・機械検査・`capture-report`。
4. KantaLab `pytest` 全件 PASS（257 passed）・`node --check` PASS。
5. 独立パトロール4体（初回：A PASS / C PASS / B FAIL / D FAIL → 指摘修正済み。最終再確認：A/B/C PASS、D は migration・3テストファイル記述の P1 を §1.4・計画§1 へ明記して再確認 PASS）で **全4体 P0=0 / P1=0**。
6. 専用 `:8013` API/AI検索検証＋実ブラウザ E2E（Desktop/Mobile）PASS。
7. 独立 Visual QA（`gemini-4-neon-high`）初回 FAIL 指摘を修正し、最終メディア＋新 E2E で再判定 PASS（P0=0 / P1=0）。
8. 監査記録更新・計画 `CLOSED PASS` 化。
9. `main` 統合（merge リース＋`check-main-clean`）→共有 `:8002` 再起動→公開 `https://knt5.com/progress/` 最終確認→レーン/worktree 片付け。

## 7. 完了条件（最終チェックは監査記録 §4/§5 と同期）
- [x] ClientBot シナリオ実装・コンパイル・`:fugu-qol:test` PASS（420/失敗0）・`:fugu-qol:jar` PASS
- [x] 検証スロット一時ステージ→実機撮影（run1〜5＋補完A/B＋polish＋c4-01）→SHA-256 復元 PASS（最終テストの復元確認は監査 §2.3/§5）
- [x] 25メディア生成（PNG 13・Animated WebP 12）・manifest・コンタクトシート・機械検査 PASS
- [x] KantaLab 5カード登録・`pytest` 全件 PASS（257）・`node --check` PASS
- [x] 独立パトロール4体 最終再確認 P0=0 / P1=0（A/B/C PASS、D は P1 記述修正後再確認 PASS）
- [x] 専用 `:8013` API／AI検索／実 Chromium E2E PASS（25/25・AI 14/14・E2E `ok=true`・エラー0）
- [x] 独立 Visual QA 最終 PASS（P0=0 / P1=0、P2=4 非ブロッキング）
- [x] 監査記録・計画 CLOSED 化・`main` 統合（`5bb16ba6`）・共有 `:8002` 再起動（他サービス PID 不変）・公開 `https://knt5.com` 最終確認 PASS（API/AI検証 `ok=true`・25/25・AI 14/14・公開 E2E `ok=true`・禁止語0）
- [x] 保護対象未接触・レーン／worktree 片付け（`lease-bb94168839cd` 解放・`lane-done`・作業 worktree 削除）
