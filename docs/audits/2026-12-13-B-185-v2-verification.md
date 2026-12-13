# B-185 v2（fugu-cooking + 横断売却保護）最終検証証拠まとめ

- 作成日: 2026-12-13（Wave 5 最終更新）
- バッチ計画書: [B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md](../batches/B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md)
- 詳細設計書: [2026-12-12-B-185-v2-design.md](2026-12-12-B-185-v2-design.md)
- 対象ブランチ / worktree: `feat/b185-gourmet-cooking` / `C:\fugu-wt\wt-b185-cooking`
- 総合判定: **全自動ゲート PASS（3 モジュール単体 290/290・Visual QA 0/0/0・独立コード監査 Round 1〜9・実機 2-Bot 2 回連続 PASS）** ※実クライアント最終目視・手触り・実 LLM API 応答は未検証（第 5 節に明記）

---

## 1. 3D アセット＆統合リソースパック検証

- 3D モデル生成: `distribution/spikes/cooking-models/generate_cooking_models.py` により **全 124 モデル**（新器具 4 種 × 2 状態 8 モデル＋新料理 10 種を含む）生成済み
- 単独パック: `distribution/resourcepack/FuguCooking3D.zip`（Entries=373, Models=124, Backslashes=0, `SHA1=bcf76118d7be3039aa51dbb984821d9db9d3711c`）
- B-219 統合パック: `distribution/resourcepack/FuguUnifiedPack.zip`（entries=845, bytes=14,756,732, `SHA1=d3768b0fa51fc4e7294abbd1686a99373c388f94`, Source packs: `fugu-cooking, fugu-gacha, fugu-lounge, fugu-potions`）
- **Visual QA ゲート #1（独立パトロール Kimi K3.1 Pro Max）**: **PASS（P0=0 / P1=0 / P2=0）** — [2026-12-12-B-185-v2-visual-qa.md](2026-12-12-B-185-v2-visual-qa.md)（プレビューシート 4 枚: `docs/audits/2026-12-12-B-185-v2-previews/`）

---

## 2. 単体テスト＆ビルド証拠（Wave 5 対象 3 モジュール）

- コマンド: `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-cooking:test :fugu-cooking:jar :fugu-minion-bridge:test :fugu-minion-bridge:jar :fugu-villager-bridge:test :fugu-villager-bridge:jar --no-daemon --rerun-tasks`
- 結果サマリー: [2026-12-12-B-185-v2-unit-tests.txt](2026-12-12-B-185-v2-unit-tests.txt)（実行時刻: `2026-12-13 09:31:01 +09:00`）
- **合計: 3 モジュール・42 スイート・290/290 件 PASS（failures=0 / errors=0 / skipped=0）**
  - **`fugu-cooking`**: 12 スイート・**145/145 PASS**
    - `CookingAiAndServiceTest` (17/17・AI 応答/キャッシュ/超過 100C/フォールバック単体検証)、`BuffProtectionLogicTest` (5/5)、`CatalogAndMatchingTest` (11/11・定番 40 種無衝突＆6 器具最適配分)、`FishBonusLogicTest` (5/5)、`CoreConfigRankAndCapsTest` (7/7・シェフ手帳 4 軸 11 段階 0C)、`CookingDatabaseTest` (27/27・自動マイグレーション/`smoker_jobs`/`pending_refunds`/Outbox 単一 TX/`DurabilityJournal` fsync)、`CookingEconomyTest` (10/10・100C SINK/自動返金)、`CropLogicTest` (5/5)、`FeastLogicTest` (5/5)、`CookingResourcePackServiceTest` (7/7・B-219 委譲＆単独フォールバック)、`PatrolRegressionTest` (32/32・Round 1〜7 回帰＋`CookingGui` 内部 ID 非露出検証)、`CookingMinigameEngineTest` (14/14)
  - **`fugu-minion-bridge`**: 11 スイート・**44/44 PASS**
    - `MinionStackRulesTest` (9/9・`fugu_cooking:*` 全キー/型不問の一括保護・`fugu_cooking_other` 非誤ブロック・`getKeys()` null 安全含む)
  - **`fugu-villager-bridge`**: 19 スイート・**101/101 PASS**
    - `TraderEnchantmentsTest` (7/7・`bagServiceAvailable` 真偽不問の `fugu_cooking:*` 一括封鎖・レイド遺物混在時査定 `0L`・Fail-Open なし・`getKeys()` null 安全含む)、`TraderSellServiceTest` (9/9) ほか全 19 スイート PASS

---

## 3. 独立パトロール履歴（実装担当 Muse Ember 1.1 と完全分離）

| ラウンド | 監査担当 | 判定 | 指摘（P0/P1/P2） | レポート |
|---|---|---|---|---|
| Visual QA #1 | Kimi K3.1 Pro Max (`morph/morph-kimik31`) | **PASS** | 0 / 0 / 0 | [2026-12-12-B-185-v2-visual-qa.md](2026-12-12-B-185-v2-visual-qa.md) |
| Code Round 1〜5 | Kimi K3.1 Pro Max (`morph/morph-kimik31`) | 要修正→収束 | P0/P1/P2 順次解消 | `r1`〜`r5` (`docs/audits/2026-12-12-B-185-v2-code-patrol*.md`) |
| Code Round 6 | Kimi K3.1 Pro Max (`morph/morph-kimik31`) | **PASS** | 0 / 0 / 0 | [2026-12-12-B-185-v2-code-patrol-r6.md](2026-12-12-B-185-v2-code-patrol-r6.md) |
| Final Diff Round 7 | Claude Opus 5.5 High (AGY `read_only`) | CONDITIONAL PASS | 0 / 0 / 5 (+I-1) | [2026-12-13-B-185-v2-code-patrol-r7.md](2026-12-13-B-185-v2-code-patrol-r7.md) |
| Final Round 8 | Gemini 4 Neon XHigh (AGY `read_only`) | **PASS** | 0 / 0 / 0 | [2026-12-13-B-185-v2-code-patrol-r8-final.md](2026-12-13-B-185-v2-code-patrol-r8-final.md) |
| **Wave 5 Final Round 9** | **Gemini 4 Neon XHigh (AGY `read_only`)** | **PASS** | **0 / 0 / 0** | [2026-12-13-B-185-v2-code-patrol-r9-final.md](2026-12-13-B-185-v2-code-patrol-r9-final.md) |

---

## 4. 実機 Paper 2-Bot ライブテスト 2 回連続 PASS（Wave 5 最終 JAR・`slot-3`）

- 対象スロット: `slot-3`（`%LOCALAPPDATA%\fugu-verify\slot-3`・Paper `1125` / RCON `25577` / 統合パック `8365`・`FuguCore` schema v14）
  - ※ `slot-2` は他ブランチ由来の `FuguCore` schema v16 DB のため触れず、`slot-3` を予約キュー経由で使用。
- シナリオ: `distribution/live-test/scenarios/b185-cooking.mjs`（全 10 ステップ・2-Bot `fugubot1`/`fugubot2`）
- 配備物: 更新済み `FuguCooking.jar` / `FuguMinionBridge.jar` / `FuguVillagerBridge.jar` ＋ `FuguUnifiedPack.zip`（845 エントリ・14,756,732B）

| 項目 | Run 1（`-Stage` 配備付き） | Run 2（`-Stage` 再配備＋連続検証） |
|---|---|---|
| 実行日時 (UTC) | `2026-12-13T00:32:16Z`〜`00:34:27Z`（131.8 秒） | `2026-12-13T00:37:45Z`〜`00:39:58Z`（133.6 秒） |
| 証拠 JSON | `distribution/spikes/evidence/live-test/20261213-093203-slot-3-p15100-b185-cooking.json` | `distribution/spikes/evidence/live-test/20261213-093733-slot-3-p24652-b185-cooking.json` |
| `pass` / 全 10 ステップ | **true**（10/10 PASS） | **true**（10/10 PASS） |
| Step 1（B-219 統合パック） | `unified=true dishes=40` / `http://127.0.0.1:8365/FuguUnifiedPack.zip` (14,756,732B PK) | 同左 |
| Step 5B（新 4 器具 E2E） | まな板/石窯/喫茶台/燻製★3早送り全完了・3 器具回収・両面誤チャット 0 | 同左（累積 XP で Lv.6「熟練コック」ランクアップ） |
| Step 6（AI フォールバック＆珍味） | **決定論的フォールバック非キャッシュ汚染（`fromAi=false, fromCache=false`）＋ゲテモノ珍味 PDC `dish_bizarre=1b`** | 同左（※実 LLM API 応答・実キャッシュヒットは未検証・第 5 節参照） |
| Step 8（大皿団らん） | 非所有者拒否・6→5→4/6・団らんボーナス +2 分・`hospitality=6` 永続化 | 同左・`hospitality=7` へ永続加算確認 |
| Step 9（GUI・ショップ・手帳・復元） | 54 枠保護・喫茶台 400C＋秘伝のダシ 100C・称号「丁寧な仕事人」再装備・再読込復元・残留 `total=0` | 同左・残留 `total=0` |
| `fuguOrViaErrorCount` / `shotErrors` | **0** / `[]` | **0** / `[]` |
| ハーネス復元（SHA-256・Via 撤去） | `configByteMatch/propertiesByteMatch/opsJsonMatch/viaJarsRemoved` 全 **true** | 全 **true** |

- **補足 1（単一ログ警告）**: `newErrorCount=1` は両 Run とも別プラグイン `FuguProposalBridge` の検証スロット専用開発シークレット警告（`EXPECTED_VERIFY_RE` により `fuguOrVia: false` 分類）のみであり、`FuguCooking` 起因エラーは **0 件**。
- **補足 2（初回達成マイルストーン受取証拠）**: Wave 5 Run 1/Run 2 では既存 `slot-3` DB 上で既解放済みマイルストーンの再装備ルート（`lime_dye`）を通過。初回達成・ご褒美受取＆解放ルート（`emerald` → 「秘伝のダシ ×2」＋「称号『丁寧な仕事人』を解放&装備しました！」）は Wave 4 Run 1（`20261213-090944-slot-3-p28908-b185-cooking.json`・Round 8 監査済み）で実機検証済み。
- **補足 3（スクリーンショット内の `D4961C[料理]` 表示）**: `CookingTexts.java` は正規の Adventure `TextColor.color(0xD4961C)` を送信しておりプラグイン不具合ではない。撮影ハーネス `distribution/live-test/lib/shots.mjs` が `prismarine-chat` の `§#RRGGBB` 形式に未対応で `§#` のみ消費するため生じるハーネス側表示仕様（別タスクでのハーネス改善候補）。

### 証拠スクリーンショット一覧（12 枚・全枚非破損・Round 9 視覚監査済み）

| 場面 | Run 1 | Run 2 |
|---|---|---|
| 01. 大釜（ふぐラーメン ★★★・ミニゲーム切替） | [run1/01](2026-12-13-B-185-v2-live-shots/run1/01-01-cauldron-fugu-ramen.png) | [run2/01](2026-12-13-B-185-v2-live-shots/run2/01-01-cauldron-fugu-ramen.png) |
| 02. 3D 鉄フライパン＆希少魚ガード | [run1/02](2026-12-13-B-185-v2-live-shots/run1/02-02-skillet-flambe-lava-steak.png) | [run2/02](2026-12-13-B-185-v2-live-shots/run2/02-02-skillet-flambe-lava-steak.png) |
| 03. 新 4 器具 E2E・燻製★3・両面誤通知 0 | [run1/03](2026-12-13-B-185-v2-live-shots/run1/03-02b-v2-four-kitchen-stations.png) | [run2/03](2026-12-13-B-185-v2-live-shots/run2/03-02b-v2-four-kitchen-stations.png)（Lv.6「熟練コック」昇格表示） |
| 04. ごちそう大皿・団らんボーナス・上位保護 | [run1/04](2026-12-13-B-185-v2-live-shots/run1/04-03-feast-gathering-bonus.png) | [run2/04](2026-12-13-B-185-v2-live-shots/run2/04-03-feast-gathering-bonus.png) |
| 05. `/cook` ショップ SINK（喫茶台 400C＋秘伝のダシ 100C） | [run1/05](2026-12-13-B-185-v2-live-shots/run1/05-04-cook-gui-shop-sink.png) | [run2/05](2026-12-13-B-185-v2-live-shots/run2/05-04-cook-gui-shop-sink.png) |
| 06. シェフ手帳称号装備（05 とのカメラ・チャット差分確認済み） | [run1/06](2026-12-13-B-185-v2-live-shots/run1/06-05-chef-journal-rank.png) | [run2/06](2026-12-13-B-185-v2-live-shots/run2/06-05-chef-journal-rank.png) |

---

## 5. 未検証項目（ユーザー実クライアント確認・環境依存項目）

Mineflayer + Prismarine Viewer および verify スロット環境の制約上、以下は**未検証**として明記します：

1. **3D カスタムモデル 124 種のクライアント実描画**: 新 4 器具（idle/active 2 状態）・鉄フライパン・3D 作物・大皿・新定番 10 種の見た目・スケール・回転・手持ち表示（ユーザー実クライアント目視担当）
2. **`/cook` 54 枠 GUI の実描画と操作感**: 40 種お手本図鑑・5 器具ショップ・シェフ手帳 4 軸タブの見た目（非ネオン・文字崩れ有無）とクリック操作感
3. **ミニゲーム 4 種の手触り**: まな板リズム切り・石窯焼き色ゲージ・喫茶台シェイク・フライパン上振りフランベのテンポ・効果音・パーティクル
4. **チャットプレフィックス発色**: `CookingTexts` の `#D4961C`（琥珀色）が実クライアント上で正常描画されること
5. **実 Companion 必須接続（`companion-required: true`）＆統合パック実適用**: `live-test.ps1` は一時的に `companion-required: false` へ退避＆SHA-256 復元して実行しているため、実 Fabric Companion クライアントでの入室・`FuguUnifiedPack.zip` 自動適用は未検証
6. **Sarashina 実 LLM API 応答（`fromAi=true`）および実機 2 回目キャッシュヒット（`fromCache=true`）**: verify `slot-3` のライブテスト Step 6 はフォールバック経路（`fromAi=false, fromCache=false`）＋キャッシュ非汚染＋ゲテモノ珍味 PDC のみ実機確認。実 LLM 応答・キャッシュ・100C 超過課金・自動返金ロジックは単体テスト（`CookingAiAndServiceTest` / `CookingEconomyTest`）で検証済みであり、実 API キー有効環境での実機通過は別途確認対象
