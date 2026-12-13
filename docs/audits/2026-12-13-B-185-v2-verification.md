# B-185 v2（fugu-cooking）最終検証証拠まとめ

- 作成日: 2026-12-13
- バッチ計画書: [B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md](../batches/B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md)
- 詳細設計書: [2026-12-12-B-185-v2-design.md](2026-12-12-B-185-v2-design.md)
- 対象ブランチ / worktree: `feat/b185-gourmet-cooking` / `C:\fugu-wt\wt-b185-cooking`
- 総合判定: **全自動ゲート PASS（単体 144/144・Visual QA 0/0/0・独立コード監査 0/0/0・実機 2-Bot 2 回連続 PASS）** ※実クライアント最終目視・手触りはユーザー確認待ち

---

## 1. 3D アセット＆統合リソースパック検証

- 3D モデル生成: `distribution/spikes/cooking-models/generate_cooking_models.py` により **全 124 モデル**（新器具 4 種 × 2 状態 8 モデル＋新料理 10 種を含む）生成済み
- 単独パック: `distribution/resourcepack/FuguCooking3D.zip`（Entries=373, Models=124, Backslashes=0, `SHA1=bcf76118d7be3039aa51dbb984821d9db9d3711c`）
- B-219 統合パック: `distribution/resourcepack/FuguUnifiedPack.zip`（entries=845, bytes=14,756,732, `SHA1=72c3ca0f70dcd0bf63ec4c4346fb91192629539e`, Source packs: `fugu-cooking, fugu-gacha, fugu-lounge, fugu-potions`）
- **Visual QA ゲート #1（独立パトロール Kimi K3.1 Pro Max）**: **PASS（P0=0 / P1=0 / P2=0）** — [2026-12-12-B-185-v2-visual-qa.md](2026-12-12-B-185-v2-visual-qa.md)（プレビューシート 4 枚: `docs/audits/2026-12-12-B-185-v2-previews/`）

---

## 2. 単体テスト＆ビルド証拠

- コマンド: `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-cooking:test :fugu-cooking:jar --no-daemon --rerun-tasks`
- 結果サマリー: [2026-12-12-B-185-v2-unit-tests.txt](2026-12-12-B-185-v2-unit-tests.txt)（実行時刻: `2026-12-13 09:08:25 +09:00`）
- **合計: 12 スイート・144/144 件 PASS（failures=0 / errors=0 / skipped=0）**
  - `CookingAiAndServiceTest`: 17/17
  - `BuffProtectionLogicTest`: 5/5
  - `CatalogAndMatchingTest`: 11/11（定番 40 種一意マルチセット無衝突・6 器具最適配分含む）
  - `FishBonusLogicTest`: 5/5
  - `CoreConfigRankAndCapsTest`: 7/7（シェフ手帳 4 軸 11 段階・コイン 0 含む）
  - `CookingDatabaseTest`: 27/27（SQLite 自動マイグレーション・`smoker_jobs`・`pending_refunds`・Outbox 単一 TX・`DurabilityJournal` fsync 含む）
  - `CookingEconomyTest`: 10/10（AI 超過 100C SINK・失敗自動返金・`pending_refunds` 退避含む）
  - `CropLogicTest`: 5/5
  - `FeastLogicTest`: 5/5
  - `CookingResourcePackServiceTest`: 7/7（`B-219` `UnifiedResourcePackService` 委譲＆単独フォールバック含む）
  - `PatrolRegressionTest`: 31/31（Round 1〜7 全指摘の回帰テスト・P2-1 行 ID 限定抑止・P2-2 種別正規化・fsync 障害復旧含む）
  - `CookingMinigameEngineTest`: 14/14（新 4 器具ミニゲーム・囲炉裏 120/240/360s 熟成ロジック含む）

---

## 3. 独立パトロール履歴（実装担当 Muse Ember 1.1 と完全分離）

| ラウンド | 監査担当 | 判定 | 指摘（P0/P1/P2） | レポート |
|---|---|---|---|---|
| Visual QA #1 | Kimi K3.1 Pro Max (`morph/morph-kimik31`) | **PASS** | 0 / 0 / 0 | [2026-12-12-B-185-v2-visual-qa.md](2026-12-12-B-185-v2-visual-qa.md) |
| Code Round 1〜5 | Kimi K3.1 Pro Max (`morph/morph-kimik31`) | 要修正→収束 | P0/P1/P2 順次解消 | `r1`〜`r5` (`docs/audits/2026-12-12-B-185-v2-code-patrol*.md`) |
| Code Round 6 | Kimi K3.1 Pro Max (`morph/morph-kimik31`) | **PASS** | 0 / 0 / 0 | [2026-12-12-B-185-v2-code-patrol-r6.md](2026-12-12-B-185-v2-code-patrol-r6.md) |
| Final Diff Round 7 | Claude Opus 5.5 High (AGY `read_only`) | CONDITIONAL PASS | 0 / 0 / 5 (+I-1) | [2026-12-13-B-185-v2-code-patrol-r7.md](2026-12-13-B-185-v2-code-patrol-r7.md) |
| **Final Round 8** | **Gemini 4 Neon XHigh (AGY `read_only`)** | **PASS** | **0 / 0 / 0** | [2026-12-13-B-185-v2-code-patrol-r8-final.md](2026-12-13-B-185-v2-code-patrol-r8-final.md) |

---

## 4. 実機 Paper 2-Bot ライブテスト 2 回連続 PASS（最終 JAR・`slot-3`）

- 対象スロット: `slot-3`（`%LOCALAPPDATA%\fugu-verify\slot-3`・Paper `1125` / RCON `25577` / 統合パック `8365`・`FuguCore` schema v14）
  - ※ `slot-2` は他ブランチ由来の `FuguCore` schema v16 DB のため触れず、`slot-3` を予約キュー経由で使用。
- シナリオ: `distribution/live-test/scenarios/b185-cooking.mjs`（全 10 ステップ・2-Bot `fugubot1`/`fugubot2`）

| 項目 | Run 1（`-Stage` 配備付き） | Run 2（連続検証） |
|---|---|---|
| 実行日時 (UTC) | `2026-12-13T00:09:56Z`〜`00:12:12Z`（136.0 秒） | `2026-12-13T00:13:06Z`〜`00:15:22Z`（136.4 秒） |
| 証拠 JSON | `distribution/spikes/evidence/live-test/20261213-090944-slot-3-p28908-b185-cooking.json` | `distribution/spikes/evidence/live-test/20261213-091253-slot-3-p26092-b185-cooking.json` |
| `pass` / 全 10 ステップ | **true**（10/10 PASS） | **true**（10/10 PASS） |
| Step 1（B-219 統合パック） | `unified=true dishes=40` / `http://127.0.0.1:8365/FuguUnifiedPack.zip` (14,756,732B) | 同左 |
| Step 5B（新 4 器具 E2E） | まな板/石窯/喫茶台/燻製★3早送り全完了・3 器具回収・両面誤チャット 0 | 同左 |
| Step 8（大皿団らん） | 非所有者拒否・6→5→4/6・団らんボーナス +2 分 | 同左 |
| Step 9（GUI・ショップ・手帳・復元） | 54 枠保護・喫茶台 400C＋秘伝のダシ 100C・シェフ手帳ご褒美受取＆称号解放装備・再読込復元・残留 `total=0` | 同左（既受取称号の再装備ルートも確認・残留 `total=0`） |
| `fuguOrViaErrorCount` / `shotErrors` | **0** / `[]` | **0** / `[]` |
| ハーネス復元（SHA-256・Via 撤去） | `configByteMatch/propertiesByteMatch/opsJsonMatch/viaJarsRemoved` 全 **true** | 全 **true** |

※ `newErrorCount=1` は両 Run とも検証スロット既定の `[FuguProposalBridge] DEVELOPMENT shared secret` 警告（`fuguOrVia: false`）のみ。

### 証拠スクリーンショット一覧（12 枚・全枚非破損・Round 8 視覚監査済み）

| 場面 | Run 1 | Run 2 |
|---|---|---|
| 01. 大釜（ふぐラーメン ★★★・ミニゲーム切替） | [run1/01](2026-12-13-B-185-v2-live-shots/run1/01-01-cauldron-fugu-ramen.png) | [run2/01](2026-12-13-B-185-v2-live-shots/run2/01-01-cauldron-fugu-ramen.png)（Lv.5 ランクアップ含む） |
| 02. 3D 鉄フライパン＆希少魚ガード | [run1/02](2026-12-13-B-185-v2-live-shots/run1/02-02-skillet-flambe-lava-steak.png) | [run2/02](2026-12-13-B-185-v2-live-shots/run2/02-02-skillet-flambe-lava-steak.png) |
| 03. 新 4 器具 E2E・燻製★3・両面誤通知 0 | [run1/03](2026-12-13-B-185-v2-live-shots/run1/03-02b-v2-four-kitchen-stations.png)（称号「六道具の匠」解放） | [run2/03](2026-12-13-B-185-v2-live-shots/run2/03-02b-v2-four-kitchen-stations.png)（称号「三ツ星の腕前」解放） |
| 04. ごちそう大皿・団らんボーナス・上位保護 | [run1/04](2026-12-13-B-185-v2-live-shots/run1/04-03-feast-gathering-bonus.png) | [run2/04](2026-12-13-B-185-v2-live-shots/run2/04-03-feast-gathering-bonus.png) |
| 05. `/cook` ショップ SINK（喫茶台 400C＋秘伝のダシ 100C） | [run1/05](2026-12-13-B-185-v2-live-shots/run1/05-04-cook-gui-shop-sink.png) | [run2/05](2026-12-13-B-185-v2-live-shots/run2/05-04-cook-gui-shop-sink.png) |
| 06. シェフ手帳ご褒美受取＆称号装備 | [run1/06](2026-12-13-B-185-v2-live-shots/run1/06-05-chef-journal-rank.png)（秘伝のダシ×2受取＋「丁寧な仕事人」解放&装備） | [run2/06](2026-12-13-B-185-v2-live-shots/run2/06-05-chef-journal-rank.png)（「丁寧な仕事人」再装備） |

---

## 5. 未検証項目（ユーザー実クライアント確認チェックリスト）

Mineflayer + Prismarine Viewer の技術制約上、以下は**未検証**とし、ユーザーの実クライアント（Fabric Companion 導入済み 26.2）で最終目視・手触り確認を行ってください：

1. **3D カスタムモデル 124 種のクライアント実描画**: 新 4 器具（idle/active 2 状態）・鉄フライパン・3D 作物・大皿・新定番 10 種の見た目・スケール・回転・手持ち表示
2. **`/cook` 54 枠 GUI の実描画と操作感**: 40 種お手本図鑑・5 器具ショップ・シェフ手帳 4 軸タブの見た目とクリック操作感
3. **ミニゲーム 4 種の手触り**: まな板リズム切り・石窯焼き色ゲージ・喫茶台シェイク・フライパン上振りフランベのテンポ・効果音・パーティクル
4. **チャットプレフィックス色**: `D4961C[料理]` が実クライアント上で琥珀色 RGB で正常描画されること
5. **実 Companion 接続＆統合パック実適用**: `companion-required: true` での入室および `FuguUnifiedPack.zip` のクライアント自動ダウンロード適用
