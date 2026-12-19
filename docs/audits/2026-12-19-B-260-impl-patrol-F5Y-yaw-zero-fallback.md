# B-260 独立パトロール F5Y（改訂6 プラグイン yaw 振幅 0 フォールバック・計画書整合）記録

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / 新規 Read-Only セッション `ses_d7336c16effekX46GqMMOQ1cuB`）
- 対象: コミット `fe7be47f` のプラグイン・テスト・計画書改訂6・fix11 報告
- 判定: **PASS（P0=0 / P1=0 / P2=0 / P3=1）**

## 指摘

| 重大度 | 場所 | 内容 | 対応 |
|---|---|---|---|
| P3 | 計画書 `:61`（yaw 基準表）、`:198`（§3.5 向きの適用 初項） | `targetYawDeg = normalizeYaw(bodyYaw + pose.yawOffsetDeg())` の基本式が無条件の現行仕様として残り、拾い読みで offset 再適用と誤読し得る | 両箇所へ改訂6（適用時は `computeTargetYaw(bodyYaw, 0.0f)`、pose の ±18° 計算は保持）の相互参照を追記済み。 |

## 確認した整合点

- `MobHeadbangService.java:729`: 通常個体は `computeTargetYaw(loc.getYaw(), 0.0f)`、`computeTargetYaw` の正規化・非有限 NaN・`eye.getYaw()` フォールバック維持。pitch（±40）・`lookTarget`（水平3.0/pitch3.0）・速度 `60f,45f`・ホップ・凍結個体 `setRotation(bodyYaw, clampedPitch)` は不変。
- `MobHeadbangChoreography.pose` の yaw ±18° clamp と単体テストは無変更。サービス内の `computeTargetYaw` 呼び出しは `:729` の 1 箇所のみ。
- `MobHeadbangServiceTest.java:1079-1096`: `computeTargetYaw(20.0f, 0.0f)==20.0f`、`|pose.yawOffsetDeg()|>1`、offset ありターゲットと ≥1° 差、`state.lastLookAt` 座標・速度を突合。offset 再適用時は失敗する実効的な固定。凍結村人テスト・非有限テストに不整合なし。
- 計画書 改訂6・§3.5・§3.8 の記述（yaw 振幅 0 フォールバック、pitch ゲート維持、yaw/body drift は記録のみ、`yawOffsetApplied:false`）と attempt4 実測・サービスコメントが一致。
- ユーザー確定演出数値（hype 0.62・spread 90ms・yaw ±18°計算・ホップ 0.18・8 グループ・config 12 キー）の独自変更なし。HEAD の変更は 4 ファイル（サービス・同テスト・ClientBot・fix11 報告）のみ。

## 未確認点

- テスト実行・実機 attempt5・ClientBot ゲート実装は対象外（別パトロール F5Z と commander 実行で確認）。
