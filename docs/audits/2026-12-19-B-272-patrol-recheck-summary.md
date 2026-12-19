# B-272 独立再パトロール サマリ（4 体）

- 実施: 2026-12-19
- 基準: HEAD `f311240e`（修正コミット `ff40d9b7`、再テストログ `858ec8ca`、台帳 3b `f311240e`）
- 体制: A/B/C = `ember-patrol`（Muse Ember 1.1 Max）、D = Savant 1.4 Free Max（すべて独立 Read-Only）

| 再パトロール | 対象 | VERDICT | P0 | P1 | P2 | P3 | 記録 |
|---|---|---|---:|---:|---:|---:|---|
| A | 仲裁コア修正（`ActionBarArbiter`・テスト） | PASS | 0 | 0 | 0 | 1 | [A-recheck](2026-12-19-B-272-patrol-A-recheck.md) |
| B | Core 配線修正（`FuguCorePlugin`・Registrar） | PASS | 0 | 0 | 0 | 1 | [B-recheck](2026-12-19-B-272-patrol-B-recheck.md) |
| C | Raid 互換境界テスト修正 | PASS | 0 | 0 | 0 | 0 | [C-recheck](2026-12-19-B-272-patrol-C-recheck.md) |
| D | L6 シナリオ修正 | PASS | 0 | 0 | 0 | 3 | [D-recheck](2026-12-19-B-272-patrol-D-recheck.md) |
| **合計** | | **4/4 PASS** | **0** | **0** | **0** | **5** | |

## 初回 P2 6 件の解消状況

| # | 指摘 | 	result |
|---|---|---|
| A-1 | `invalidateAll()` オフメイン変異 | 解消（フラグ無条件・`states.clear()` はメイン判定後のみ・無変異テスト） |
| A-2 | `ActionBarOutboxTest` の `isEnabled`／classloader ケース | 解消（両分岐を分離検証、送信 0 を確認） |
| B-1 | `FuguCorePlugin` 起動部分失敗の後片付け | 解消（listener 解除＋service `invalidate()`＋null 化、各 cleanup 独立保護） |
| C-1 | `RaidActionBarCompatTest` の Core 配置実経路 | 解消（実 `BukkitLookup` 経由の実経路テスト＋フェイク正規登録委譲） |
| D-1 | L6 シナリオのアクションバーパケット送信記録 | 解消（両 Bot 収集・区間判定・evidence 保存） |
| D-2 | Core 非配置構成の実行時証跡 | 別承認の隔離検証メニューへ追記（台帳 §5 3b・未実施を明記、実行時証跡が取れるまで実証済みと記録しない） |

## 残置 P3（5 件）

- **A**: `ActionBarArbiterTest` のメイン経路で `states.clear()` を `stateCount()==0` で直接検証する assert が未追加（検証の穴のみ）
- **B**: Registrar の実登録・解除と `defaultPublisher` の実送信成功／`NOT_SENT`／`UNKNOWN` は単体テスト未検証（サーバー必須。ライブ検証で確認）
- **D-1**: シナリオの非空パケット確認が A/B 文言に未紐付け＋`markB1` 位置（A 遅着が B 区間判定に入り得る）
- **D-2**: `statusBot2DuringB` の RCON 遅延で対照が真空になり得る（パケット側 0 件と併用のため実害小）
- **D-3**: L6 実装レポートの旧記述（8 分・100ms・`polledAt` 基準）→ 指揮官が冒頭に注記を追記済み

## 初回パトロールから継続の主な残置 P3

- Mob/Potions/Lounge の LinkageError ログ水準不統一、Mob の `getPluginManager()` null チェックなし
- Billiard/Roulette の helper 削除に伴う Core 非配置時の `isOnline()` ガード消失（呼び出し元はオンライン確認済み）
- 承認済み 2 件以外の動的空送信抑制（Core 非配置構成の挙動差）、空白判定の 4 箇所複写
- `ComboMacroTest` の package-private seam への反射依存
- L6 シナリオの旧 A renew/release 等 Bot 操作不能項目は L0 単体テストへ委譲

## 判定

初回 4 体 PASS（P0=0/P1=0/P2=6/P3=22）→ P2/P3 修正（`ff40d9b7`）→ 再テスト 14 モジュール 3,492 件 PASS → 再パトロール 4 体 PASS（**P0=0/P1=0/P2=0**、残置 P3=5）。**独立コードパトロール合格**。ライブ検証・実クライアント検証・Core 非配置構成スモーク・統合・CLOSED・B-270 再監査／着工は別承認。
