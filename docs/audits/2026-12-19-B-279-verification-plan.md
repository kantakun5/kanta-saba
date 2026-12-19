# B-279 検証手順書（Wave 2〜3 用）

- 日付: 2026-12-19（Lane D1 作成）
- 計画書: [B-279-GACHA-OVERHAUL.md](../batches/B-279-GACHA-OVERHAUL.md)（§5 レーン分割・§6 完了条件）
- 契約正本: [2026-12-19-B-279-gacha-design.md](./2026-12-19-B-279-gacha-design.md)（§3 実装設計・§5 検証計画）
- 位置づけ: 本書は**手順書**であり、結果の記録ではない。結果は Wave 2〜4 で
  `2026-12-19-B-279-verification.md`（指揮官作成）に本書の§7形式で記録する。
  スクリーンショット等の証拠がない項目は「検証済み」と書かない。

---

## 1. 前提と C1 への依存（齟齬が出たらここを正本として調整する）

Lane D1 は C1 の完了報告なしに、設計メモの想定で以下を仮定して実装した。

| 仮定 | D1 の実装 | C1 側で確定すべきこと |
|---|---|---|
| 追加カットは `11-*`（履歴タブ）・`12-*`（図鑑タブ）の2枚。接尾辞は自由 | `real-client-test.ps1` は `auction-gacha-ui` 実行時に `11-` / `12-` プレフィックスの PNG が1枚以上あることを **fail-closed ゲート**（`b279AuctionGachaEvidence.ok`）として合否に加えた | カット番号 11/12 をこの意味で使うこと。番号を変える場合はゲート側（D1 範囲）を指揮官経由で改訂する |
| ページ切替カットは任意の `13-*`（例: 履歴2ページ目） | ゲートには**含めない**（記録のみ）。13 がなければページ切替は未検証として§7に残す | ページ送りボタンは履歴カット内で見える状態にすること（Visual QA 判定材料） |
| テストフック名は設計メモ §3.3 D-1 の想定どおり `showHistoryTabForTest()` / `showCodexTabForTest()` 等 | ps1 はフックを直接呼ばない（bot が呼ぶ）。依存はフック名ではなく PNG 名のみ | フック実装・タブ切替後の安定待ち（tick）は C1 責任 |
| bot 側ハードタイムアウト | ps1 の既定 `TimeoutSec` は 300→**420** に上げた（明示指定が優先される既存仕様は不変） | `AuctionGachaUiBotScenario.HARD_TIMEOUT_MS`（現行 180_000）は **C1 所有ファイル**。追加フェーズで 180 秒を超える見込みなら C1 が引き上げること。D1 では編集不可のため未調整 |
| 撮影カット順 | 既存 01-10 の番号・意味は不変（09 入手天井 JSON 照合含む） | 09/10 の前に履歴・図鑑を挿入して番号をずらす場合は齟齬として要申告 |
| ゲート発動条件 | `auction-gacha-ui` のみ。他シナリオ・既存ゲート（B248 seed / Companion ゲート / 復元 SHA）には影響なし | C1 未統合の単独実行では本ゲートにより `auction-gacha-ui` は意図的に FAIL する（01-10 のみの PASS を B-279 完了と誤認させないため） |

その他の想定（ライブ側）:

- S2: 台帳テーブル名 `gacha_pull_history`・`gokujo_prepare_attempts`、履歴テーブルの
  プレイヤー列 `player_uuid`（設計メモ §3.3 のとおり）。
- S2: `/gacha admin ledger discard-corrupt-session <uuid>`（evidence なし）は `^ERR` で拒否される
  （厳密コードは固定しない。設計メモ記載の `EMPTY_EVIDENCE` は引数解析経路により変わり得るため）。
- S1: `/gacha` メニュー slot 19 の lore は「まとめて開封」に加えて対象券種・所持数（設計メモ A-3）を含む。
  ライブ検証は「対象」「5」の包含のみで、厳密文言は S1 単体テストが正本。

## 2. 単体テスト（Wave 2）

実行環境（AGENTS.md 記載どおり）:

```powershell
$env:JAVA_HOME = 'C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME = 'C:\gradle-home-fugu'
```

コマンド（設計メモ §5.1・計画書 §6.1 の対象を1回で実行。結果は
`docs/audits/2026-12-19-B-279-unit-tests.txt` へ保存する）:

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-gacha:test :fugu-companion-client:test :fugu-companion-fabric:test `
  :fugu-companion-fabric:compileClientBotJava :fugu-core-plugin:test `
  :fugu-core-api:test :fugu-core-paper:test --rerun-tasks --no-daemon
```

記録事項:

- failures=0 を確認。既知の環境依存失敗（`PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`、
  `PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`）および skip は
  件数を隠さずそのまま明記する（事前に「1件」などと決め打ちしない）。
- 本番 JAR 混入検査 `BOT_HITS=0` / `JIJ_BOT_HITS=0` を既存手順で確認し、結果ファイルに残す。
- 4 組互換（新旧サーバー×新旧クライアントの `GachaProtocolCompat4WayTest`）と
  スキーマ v1→v2 移行テストが含まれることをテスト一覧で確認する。

## 3. 2-Bot ライブ回帰（Wave 3・各2回連続 PASS）

前提: 対象ビルドが検証スロットへ配置済みであること（配置手順は指揮官の通常ステージ手順に従う）。
`slot-1`（user ブロック中）は避け `slot-2` / `slot-3` を予約キュー経由で使う。
予約の `-Owner` と実行時の `-Owner` は一致させる（不一致は `reservation_owner_mismatch`）。

```powershell
# 予約（例: b175 用。slot と DurationMinutes は実行枠に合わせて調整）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 reserve `
  -Owner <owner> -Slot slot-2 -InMinutes 0 -DurationMinutes 20 -Purpose "b279-live-b175" -Json
# 返却された reservationId を控える

# b175-gacha-reborn-core（予算5分。既存6ステップ + B-279 A-3 lore ステップ）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 `
  -Scenario b175-gacha-reborn-core -Owner <owner> -ReservationId <resId> -EstimateMinutes 15

# b248-gacha-ticket-pity（予算30分。既存 B248-0〜12 + B279-1 履歴記録 + B279-2 管理コマンド負対照。
# B248-0 で schema v2 の2テーブルも必須要件化したため移行失敗時は早期に FAIL する）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 `
  -Scenario b248-gacha-ticket-pity -Owner <owner> -ReservationId <resId> -EstimateMinutes 40
```

合格条件（計画書 §6.3）: 各シナリオ2回連続 PASS（`fuguVia=0`）。
証跡（サマリー等）は実行時の evidence 出力から `docs/audits/2026-12-19-B-279-evidence/live/` へ
写し、実行日時・スロット・reservationId と対応づけて保存する。

ライブ側の自動再開（D-5）は本シナリオには入れていない。理由: Paper 再起動をシナリオ途中に
挟む必要があり、凍結行の作り方も S2 のスキーマ実装に依存するため、単体テスト
（照会5分岐・再履行・二重履行防止）を正本とし、実機再開は§6の未検証事項として扱う。
各回 Paper が起動直後に recovery を通ること自体は「起動が壊れていない」スモークにはなるが、
再開結果の証拠にはしない。

## 4. 実クライアント OpenGL（Wave 3・`auction-gacha-ui -RequireCompanion` 2回連続）

```powershell
# 予約は§3と同様（slot-2/slot-3、ReservationId + Owner 一致）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\real-client-test.ps1 `
  -Scenario auction-gacha-ui -RequireCompanion -Owner <owner> -ReservationId <resId> -EstimateMinutes 20
```

- `TimeoutSec` 既定は **420**（D1 が追記。明示 `-TimeoutSec` を渡せばそちらが優先）。
  180 秒の bot 側ハードタイムアウト超過は C1 依存（§1）。
- 合格条件（`summary.json` で確認）: `pass=true`（= exit 0・`reportPass`・
  `b248AuctionGachaPitySeed.ok`・**`b279AuctionGachaEvidence.ok`**・`serverFuguErrorCount=0`・
  `companionGateVerified=true`・`restore.restoreOk=true`（properties/ops/config の SHA-256 バイト一致））。
- 証跡はスクリプト自動出力 `distribution/spikes/evidence/real-client/<stamp>-<slot>-auction-gacha-ui/`
  （`report.json` / `summary.json` / `*.png` / paper・client ログ）から、Visual QA と
  検証記録で参照できるよう以下へ写す（元ディレクトリも実行証跡として残す）:

```
docs/audits/2026-12-19-B-279-evidence/
  run1/  … 01〜13 png + report.json + summary.json
  run2/  … 同上
  live/  … §3 のサマリー写し
```

想定カット一覧（01-10 は既存。11-13 は C1 想定）:

| カット | 内容 | ゲート |
|---|---|---|
| 01-auction-browse / 02-auction-post-form | オークション（既存） | report pass |
| 03-auction-mine / 04-auction-history | オークション（既存） | report pass |
| 05-gacha-shrine-idle | ガチャ画面アイドル（既存） | report pass |
| 06-gacha-live-10pull | 実10連（既存。履歴記録の発生源） | report pass |
| 07-gacha-mythic-reveal / 08-gacha-bonus-gallery | 演出（既存） | report pass |
| 09-gacha-drop-pity-live (+09…-s2c.json) | 入手天井タブ＋S2C JSON照合（既存不変） | seed gate + report |
| 10-gacha-narrow-layout | 360×226 狭幅（既存。GUX10 最小幅の証拠） | report pass |
| 11-*（想定: 履歴タブ） | 直近30件・10件/ページ＋ページ送り操作部 | **B279 ゲート必須** |
| 12-*（想定: 図鑑タブ） | レアリティ帯・極上当選マーク・収集ユニーク数 | **B279 ゲート必須** |
| 13-*（任意: ページ切替後） | 履歴2ページ目等があれば | ゲート外（記録） |

## 5. 独立 Visual QA（Wave 3）

- 対象: §4 で保存した run1/run2 の新規カット（最低 11-* / 12-*、13-* があればそれも）。
- 方法: 画像入力対応モデル（設計メモ §5.4 の `gemini-4-neon-high` 等）を
  `harness_bus_call_agy` 経由で呼び、各 PNG を目視評価させる（コマンドライン引数では渡さない）。
- 観点:
  - 履歴タブ: 06 の10連結果に対応する行が読める／10件/ページとページ送りボタンが
    442×256 画面内に収まる／文字の重なり・クリップ・豆腐がない。
  - 図鑑タブ: レアリティ11種の帯案内と極上4種の当選マークが判読できる。
  - 共通: 非ネオン・石造りの既存様式（`docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`）から
    逸脱していない。タブ3つが同居しても操作部が潰れていない。
  - 10（狭幅）との比較で、最小 360×226 でもレイアウトが破綻していないこと。
- 記録: `docs/audits/2026-12-19-B-279-visual-qa.md` に P0/P1 を明記し、P0=0 / P1=0 を合格とする。

## 6. 項目別検証マトリクス（どこを見れば何が証明されるか）

| 項目 | 単体 | ライブ | 実クライアント | 備考 |
|---|---|---|---|---|
| A-1 入力競合排他 | 主 | - | - | スロット着席中/ガチャ進行中の拒否 |
| A-2 旧GUIクリック限定 | 主 | b175 既存 shift-click 負対照の継続 | - | LEFT/RIGHT のみ |
| A-3 open10 lore 明示 | 主 | **追加ステップ**（slot19 対象/所持数） | - | ライブは包含のみ |
| A-4 模擬設置の印なし | 主 | b248 B248-2 の設置箱負対照の継続 | - | RegionProbe 中の模擬イベント |
| A-5 破損セッション凍結＋管理コマンド | 主 | **追加ステップ B279-2**（evidenceなし ERR 負対照） | - | 正常系復旧は単体が正本 |
| A-6 極上 Fail-Closed | 主 | - | - | 空/重み0は起動拒否 |
| A-7 極上失敗返却＋準備永続化 | 主 | - | - | `gokujo_prepare_attempts` は B248-0 で存在のみ確認 |
| A-8 券面誤記 | 主（文言） | - | 05 で券面が読めれば補助 | gacha/core 両方 |
| B-1 券種切替ロック | 主（レイアウト/状態） | - | カットがあれば補助。なければ未検証 | 撮影カット追加は C1 判断 |
| B-2 失敗通知優先 | 主 | - | 失敗カットがなければ未検証 | - |
| B-3 未受取件数の台帳化 | 主 | - | 05/11 の表示が補助 | CLAIM判定は単体 |
| B-4 残高取得成否 | 主 | - | 失敗表示カットがなければ未検証 | bot での失敗再現は困難な想定 |
| B-5 画面遷移保留統一 | 主 | - | - | - |
| B-6 送信失敗の可視化 | 主 | - | - | - |
| B-7 コイン価格行 | 主 | - | 05 で判読可能 | - |
| B-8 桁・排出目安の設定追従 | 主 | - | 05/12 が補助（帯案内） | 旧サーバー fallback は単体 |
| B-9 最小 360×226 明記 | 主 | - | 10（既存カット） | 320 は非ゴール |
| B-10 上振れ通知の実値判定 | 主 | - | - | - |
| B-11 天井ラベルの誤付与修正 | 主 | b248 B248-11 [天井] 検証の継続 | - | - |
| D-1 履歴・図鑑 | 主（記録API・互換） | **追加ステップ B279-1**（台帳行増加） | **11/12 カット（ゲート）** | 保持300件の削除は単体または要追加確認 |
| D-2 極上説明の一本化 | 主（文言） | - | 12 が補助 | - |
| D-3 再抽選修正 | 主 | b248 B248-11 リロール導線の継続 | - | 0円表示統一は単体 |
| D-4 正規キー化・プール版 | 主 | - | - | 旧セッション再構成は単体 |
| D-5 台帳自動再開 | 主（5分岐・二重履行防止） | 起動スモークのみ | - | **実機再開は未検証として明記**（§3参照） |
| D-7 履歴通知（上振れ/店購入） | 主 | - | - | LifeNotes 発行は単体 |
| D-8 設定検証 | 主 | - | - | 不正設定での起動拒否は単体 |

## 7. 未検証事項の記録方法（`2026-12-19-B-279-verification.md` 用テンプレート）

検証記録には次の表を置き、証拠パスが空の行は「検証済み」にしない。
未検証の理由と、代替証拠（単体テスト名など）を必ず書く。

| 項目 | 検証方法 | 証拠パス | 結果 | 未検証の理由・代替証拠 |
|---|---|---|---|---|
| 例: D-5 実機自動再開 | 単体のみ | unit-tests.txt の該当テスト名 | 単体PASS / 実機未検証 | 再起動を挟む手順なし（§3）。実機で確認するなら検証スロットでの手動手順を追加してから実施 |
| 例: B-1 券種切替ロック | - | なし | 未検証 | 撮影カットがなく目視証拠がないため |

記録前に各行を次の3区分のいずれかに分類する:

1. **検証済み**: 単体結果ファイル・ライブ証跡・スクリーンショット（`2026-12-19-B-279-evidence/`）の
   いずれか実物が存在し、パスを指せる。
2. **単体のみ検証済み**: 実機証拠はないが単体テストで担保される（D-5 等）。その旨を結果欄に書く。
3. **未検証**: 証拠なし。完了条件を満たさない場合は計画書§6の対応項目を明記のうえで扱う
   （握りつぶしてクローズしない）。

## 8. 本書（D1）変更分の要約

- `distribution/scripts/real-client-test.ps1`:
  - `auction-gacha-ui` 既定タイムアウト 300→420 秒（明示指定の優先仕様は不変）。
  - 追加ゲート `Test-B279AuctionGachaEvidence`: `11-` / `12-` プレフィックス PNG の存在を
    `summary.json` の `b279AuctionGachaEvidence` に記録し、全体合否に加えた。
    レポート steps の history/codex ヒットは参考記録のみ。
  - クライアント起動引数・`$peerScenarioMap`・B248 seed・他シナリオ分岐は不変。
- `distribution/live-test/scenarios/b175-gacha-reborn-core.mjs`:
  末尾に A-3 lore ステップを1件追加（既存6ステップ不変）。
- `distribution/live-test/scenarios/b248-gacha-ticket-pity.mjs`:
  B248-0 の必須テーブルに schema v2 の2件を追加し、末尾に B279-1（履歴記録）・
  B279-2（管理コマンド負対照）を追加（既存 B248-0〜12 の合否は不変）。
- 新規本書と `2026-12-19-B-279-evidence/README.md`（証跡置き場の説明のみ。証跡自体は Wave 3 で投入）。
