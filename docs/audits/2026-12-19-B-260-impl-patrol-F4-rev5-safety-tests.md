# B-260 改訂5 追加修正 独立パトロール F4（例外安全・抽出等価性・テスト品質）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d74238263ffe6dN7TSDouBPQxk`
- 対象: コミット `db3ada6b`（親 `00cdcb31`）の `MobHeadbangService.java` / `MobHeadbangServiceTest.java` 差分、計画書改訂5、F1/F2 記録、L2 修正報告、テストログ・要約
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=1 / P3=5）

## 重大度別指摘表

P0 / P1: なし

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2 | `MobHeadbangServiceTest.java:1052-1088,1263-1306`、`MobHeadbangService.java:677-689` | 抽出ヘルパーの成功フィクスチャはモブ位置＝セッション中心、対称配置（x=z=0.5）のみ。`applyHeadbangStep` 側の有効/生存・同一ワールド・半径内距離の非自明経路（別ワールド・範囲外・無効モブ・セッション不適格）は step レベル未検証で、座標の取り違え等を中心フィクスチャで検出できない（純関数 `passesRevalidation` のブール値テスト `:472-508` は既存で担保） | 非対称座標の範囲内、範囲外、別ワールド、`valid=false`、セッション不適格の step ケースを追加し、戻り値・回転呼出・凍結有無を assert（受入は妨げない改善推奨） |
| P3 | `MobHeadbangServiceTest.java:1043-1047,628-630` | 非有限 yaw の両方非有限→0 フォールバックは `lastRotationYaw` 初期値 0.0 と同値のため、`setRotation` 未呼出でも偶然通る形 | `setRotationCalls==1`・`lookAtCalls==0` の assert 追加 |
| P3 | `MobHeadbangServiceTest.java:1322-1331,1359-1371`、`MobHeadbangService.java:504-531,733-743` | 適用例外テストは本番 tick finally を手書きで鏡写しにしたもので、本番 finally 配線自体はコード検査止まり。`throwOnLookAt`（`:634,761-763`）未使用、ホップ処理例外経路は step 経由未検証。`close()` テストも finally への例外巻き込み自体は未行使 | ホップ時例外/`lookAt` 例外の step ケース、可能なら close の finally 巻き込み検証 |
| P3 | `MobHeadbangService.java:175-179,197`（対比 `:182-185`） | lookup 例外は null 扱いで記録削除、`isValid()` 例外は記録保持と非対称。L2 報告の振り分けどおり既存仕様には準拠 | 維持するなら計画書へ「lookup 例外＝null 扱い」を明記、対称化するなら lookup 例外でも保持 |
| P3 | `MobHeadbangService.java:403-502,752,779,787` | 適用ループ前のスキャン/適格構築や `freezeVillager` の `hasAI()`/`customName()` 例外は個体別 catch されない。記録は残り次 tick/`close()` で再試行（スキャン例外は次回非スキャン tick の finally で解放）。rev5 の回帰ではなく仕様範囲も適用ループの try/finally | 将来課題として tick 全体 finally 化または step 内個体別 catch |
| P3 | `docs/audits/2026-12-19-B-260-gradle-test-rev5.log:84`、要約 `:11-15`、L2 報告 `:23-25` | ログは `BUILD SUCCESSFUL` のみで 184/408 件・`BOT_HITS=0` はログ内にない（要約・報告の転記は相互一致、XML・JAR 検査結果自体は docs 未添付） | XML 集計抜粋と `jar tf` 検査抜粋を監査ログへ添付 |

## 確認した整合点（要点）
- **抽出等価性**: 旧ループ（`e2e80934`）の null モブ skip、有効/生存、位置・同一ワールド・距離・半径、凍結集合込みの新規候補、`passesRevalidation` 引数順、tick 側の `sessionWorld==null` continue・セッション/beat 不在 continue・キャッシュ走査順・config 導出値渡しは同一。意味変更は「`appliedThisTick` 記録を適用成功後へ移動」「適用ループを try/finally で囲む」の2点のみ。早期 return 解放も従来どおり。
- **解放の例外安全**: lookup 例外・null・非モブ・無効は記録のみ削除、`isValid()` 例外・`setAI(true)` 例外は記録保持し次個体へ継続。`close()` は解放を try、CAS＋Executor 停止を finally に置き、2回目は解放リトライ可能で二重停止しない。仕様化 RuntimeException は解放内で捕捉され `onDisable` 後続処理へ到達。
- **凍結の例外安全**: 新規 `setAI(false)` 失敗は未登録で false、管理下再凍結失敗は記録保持・時刻未更新。適用成功後にのみ記録するため適用中（ホップ含む）・`getLocation` 例外でも finally 解放が保証。
- **再凍結・回転分岐**: 管理下 `hasAI()==true` で再 `setAI(false)`、管理外 NoAI 保護維持。凍結個体は `setRotation(bodyYaw, clampedPitch)` のみ（yawOffset なし、非有限 yaw フォールバック）、非凍結は従来の `lookAt`。
- **テスト11件（計36件）**: 凍結時 `setRotation` の体 yaw・pose 由来 pitch・`lookAt` 非呼出・yawOffset 非適用（非自明性の事前 assert 付き）、非有限 yaw、非凍結ブタの `lookAt` 座標照合、再凍結、凍結失敗、解放失敗時の他個体解放＋リトライ、lookup 例外/null/無効/`isValid` 例外保持、凍結後無敵化、step 経由凍結→適用→解放とグループゲート、適用例外後 finally 解放、`close()` 停止到達と再試行を実効検証。Proxy フェイクは状態連動。P3 1点以外に常時 true/既定値で通る箇所なし。
- **ログ・報告整合**: ログに `:fugu-jukebox:test`・`:fugu-companion-fabric:test`・`compileClientBotJava` 実行と `BUILD SUCCESSFUL in 1m 4s` があり要約・L2 報告と一致。184+408=592 と `MobHeadbangServiceTest` 36 件の `@Test` 数一致。

## 確認範囲・未確認点
- 確認: `db3ada6b` 差分（旧ループは `e2e80934` と対比）、計画書改訂5 §3.5/§3.8/§4.5、F1/F2 記録、L2 報告、テスト要約、Gradle ログ、`onDisable` 配線。Read-Only 厳守・再実行なし。
- 未確認（実行禁止）: JUnit XML 集計・`BOT_HITS=0` の原文（転記整合のみ）、実機の `setRotation` 保持・Step 7 NoAI ライフサイクル・取引 UI、NoAI 残留リスク、`tickMainThread` の Bukkit 静的経路全体（差分検査で確認）。
