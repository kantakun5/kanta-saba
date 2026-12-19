# B-272 独立パトロール サマリ（4 体・初回）

- 実施: 2026-12-19
- 基準: HEAD `28850c67`
- 体制: A/B/C = `ember-patrol`（Muse Ember 1.1 Max）、D = Savant 1.4 Free Max（すべて独立 Read-Only）

| パトロール | 対象 | VERDICT | P0 | P1 | P2 | P3 | 記録 |
|---|---|---|---:|---:|---:|---:|---|
| A | 仲裁コア `fugu-core-api` 10 クラス・テスト | PASS | 0 | 0 | 2 | 5 | [patrol-A](2026-12-19-B-272-patrol-A.md) |
| B | `fugu-core-plugin` 配線・管理コマンド・plugin.yml | PASS | 0 | 0 | 1 | 5 | [patrol-B](2026-12-19-B-272-patrol-B.md) |
| C | 移行 A（combat/cooking/raid/rpg） | PASS | 0 | 0 | 1 | 2 | [patrol-C](2026-12-19-B-272-patrol-C.md) |
| D | 移行 B（8 モジュール）＋L6 シナリオ | PASS | 0 | 0 | 2 | 10 | [patrol-D](2026-12-19-B-272-patrol-D.md) |
| **合計** | | **4/4 PASS** | **0** | **0** | **6** | **22** | |

## P2 一覧と修正方針

| # | 指摘 | 修正 |
|---|---|---|
| A-1 | `ActionBarArbiter.invalidateAll()` がメインスレッド判定なしで `states.clear()` | 揮発フラグのみ無条件、状態変異はメインスレッド時のみ／非メイン呼び出し後の無変異テスト追加 |
| A-2 | `ActionBarOutboxTest` に `isEnabled=false`（同一提供者）・classloader 不一致ケースなし | テスト追加（`ActionBarProviderVerifier` 分岐を分離検証） |
| B-1 | `FuguCorePlugin` 起動部分失敗時に listener 解除・service invalidate なし | catch 内で listener 解除＋service `invalidate()`、`RuntimeException \| LinkageError` 捕捉、register 成功時のみ代入、onDisable teardown の例外保護（P3 同時） |
| C-1 | `RaidActionBarCompatTest` で Core 配置時の実経路が未実行 | `getPlugin("FuguCore") != null` モックで本番分岐を通すテスト追加（＋P3 の `captured` フラグ） |
| D-1 | L6 シナリオにアクションバーパケットの送信記録がない | 両 Bot に `set_action_bar_text` リスナを追加し、非空/空/相手 Bot 0 件を evidence 記録（＋シナリオ P3 改善） |
| D-2 | 任意依存 3 モジュールの Core 非配置構成の実行時証跡なし | 別承認の隔離検証メニューに「Core 非配置構成スモーク」を追加（本修正では未実施を明記） |

## P3（修正するもの / 残置）

- 修正に含める: renew の期限更新 now 再取得（A）、NBSP 等の空白判定（A）、`ActionBarArbiterTest` の不足 3 ケース（A）、`ActionBarServiceRegistrar` の登録結果反映（B）、MAINTENANCE 文言（B・既存テスト影響を見て安全なら）、`RaidActionBarCompatTest` の `captured` フラグ（C）、L6 シナリオの期限計算・到達不能分岐・budgetMs・B 発火中の Bot2 対照（D）。
- 残置（別途記録）: 2 引数コンストラクタはテスト用（本番 4 引数）、`ActionBarSessionResolver` 台帳追記、`ComboMacroTest` の反射、Mob/Potions/Lounge のログ水準統一、Billiard/Roulette のオフラインガード、既存 2 件以外の動的空送信抑制、空白判定の 4 箇所重複、L6 の旧 A renew/release 等の Bot 操作不能項目（L0 単体テストへ委譲）。
