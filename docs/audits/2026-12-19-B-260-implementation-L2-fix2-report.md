# B-260 L2 追加修正報告（改訂5: setRotation 直接適用・例外安全・再凍結）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / 新規セッション `ses_d7429661fffesvTvU3pAXpIzHs`）
- 状態: 実装完了・単体テスト全 PASS（独立パトロール・実機検証は指揮官側）

## 変更ファイル（2件のみ）
- `fugu-jukebox/src/main/java/dev/fugu/jukebox/service/MobHeadbangService.java`
- `fugu-jukebox/src/test/java/dev/fugu/jukebox/service/MobHeadbangServiceTest.java`（新規テスト11件追加・`MobHeadbangServiceTest` 合計36件）

## 実装の要点
1. **`setRotation` 分岐（`applyHeadbang`）**: 凍結管理下（`frozenVillagers.containsKey(uuid)`）なら `lookAt` を呼ばず `mob.setRotation(bodyYaw, clampedPitch)` を直接適用。`bodyYaw` は `mob.getLocation().getYaw()` のまま（左右 `yawOffsetDeg` は適用しない＝pitch のみ、±40 クランプ）。非有限 yaw は有限な eye yaw → 0.0f にフォールバック。通常個体は従来どおり `lookAt`（yawOffset 含む）。ホップ処理は不変。
2. **管理下個体の再凍結（`freezeVillager`）**: 管理下で `hasAI()` が true に戻っていれば `setAI(false)` を再適用してから時刻更新。false なら時刻更新のみ。新規個体のプレイヤー設定 NoAI（管理外）は従来どおり管理下に入れない。
3. **例外安全**:
   - `freezeVillager`: `setAI(false)` の `RuntimeException` を捕捉し false（新規は未登録、管理下は時刻未更新で記録保持）。
   - `releaseFrozenVillagers`: 個体ごとに try/catch。`setAI(true)` 失敗時は記録を残して次個体へ。lookup 例外・null・無効エンティティは記録のみ削除、`isValid()` 例外時は記録を保持して再試行可能。
   - `close()`: 全解放を try、closed CAS＋Executor 停止を finally に配置（冪等維持）。
   - 20Hz 適用ループ: try/finally で末尾の `releaseUnappliedFrozenVillagers` を保証。`appliedThisTick` への記録は `applyHeadbang` 成功後に移動（適用例外時は finally で解放）。早期 return 経路の解放は既存どおり。
4. **抽出ヘルパー**: 20Hz の個体適用ステップ（再確認→凍結→`setRotation`/`lookAt` 適用→成功後記録）を `applyHeadbangStep(...)` として package-private 化し、`Bukkit.getWorld` の静的呼び出しから切り離した。`tickMainThread` はこのヘルパーを呼ぶ。
5. **追加テスト（11件）**: 凍結個体の `setRotation(体yaw, pose対応pitch)`・`lookAt` 非呼出・yawOffset 非適用、非有限体 yaw フォールバック（eye→0）、非凍結ブタの `lookAt`（ターゲット座標照合）・`setRotation` 非呼出、管理下の再凍結、`setAI(false)` 例外時の未登録/時刻未更新、解放時 `setAI(true)` 例外で他個体は解放・失敗個体は記録保持→リトライ成功、lookup 例外/null/無効個体の記録のみ削除（`isValid` 例外保持含む）、`toCandidate` 凍結オーバーロードが無敵/PDC/タグ/リード等を保持し凍結後無敵化が除外されること、抽出ヘルパー経由の凍結→`setRotation`→`appliedThisTick` 登録→非適用 tick 解放、適用例外後の finally 解放、`close()` の Executor 停止到達。

## テスト結果
- 実装者実行: `:fugu-jukebox:test --rerun-tasks --no-daemon` → BUILD SUCCESSFUL、**184件**（`MobHeadbangServiceTest` 36件）、failures 0 / errors 0 / skipped 0。
- 指揮官再実行（フル一式）: `:fugu-jukebox:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL in 1m 4s**、JUnit XML 集計 **fugu-jukebox 184件 / fugu-companion-fabric 408件 = 592件全 PASS**（failures 0 / errors 0 / skipped 0）。ログ: `docs/audits/2026-12-19-B-260-gradle-test-rev5.log`。
- JAR 再生成・検査: `FuguCompanion-0.1.6-S9.jar`（16,963,917 bytes、2026-12-19 10:12:57）で **BOT_HITS=0**。
- `node --check`: `b165-jukebox-sync.mjs` exit 0、`jukebox-v2-seed.mjs` exit 0。

## 残課題
- 実機での凍結中 pitch 振れ（`setRotation` 保持）、取引 UI、解放後 AI 復帰、Step 7 の NoAI 確認は未実施。
- チャンクアンロード/クラッシュ時の NoAI 残留、Brain 全体停止、行商人デスポーン進行、凍結中のプレイヤー NoAI 上書きは計画書記載の既知リスク。
- 独立パトロール・受入判断は指揮官側。
