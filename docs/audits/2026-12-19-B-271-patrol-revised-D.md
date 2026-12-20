# B-271 追補2（§8 改訂版）独立パトロール D（Lane D: UX04+PET04・fugu-player-ux）— 2026-12-19

- 担当: general（`opencode-go/subq-savant-1.4-free#max`、読取専用・自己検証なし）
- 対象: 改訂版 §8 対応後の未コミット差分
- 初回: **FAIL（P0=0 / P1=2）**
  - P1-1 D1 `DeathKeepService`: 課金 false 時に PAY_CHARGE 子opを PROCESSING のまま親 DENIED にし、再起動で子が UNKNOWN 化 → store 恒久 write-held。`recordStageEffectConfirmed` 戻り値無視。
  - P1-2 D2 `PetRpgService`: 覚醒/切替/アクセ購入の請求が親opキーで子opなし、覚醒の魂結晶消費がジャーナル未記録。
- 修正後再パトロール: **PASS（P0=0 / P1=0）**
  - D1: 課金 false で PAY_CHARGE 子を先に DENIED 確定（失敗時は子・親 UNKNOWN＋hold）、`recordStageEffectConfirmed` 戻り値確認、課金失敗→再起動後 store 利用可能・親子 DENIED をテスト確認。
  - D2: 3操作に PAY_CHARGE 子op（親固定キー・耐久PROCESSING後1回送出・CONFIRMED/DENIED/UNKNOWN）、覚醒に CONSUME 子op（前後数量検証）、親は全子 CONFIRMED 後のみ CONFIRMED、失敗は子/親 UNKNOWN 隔離・自動再課金/再消費/再付与/推測返金なし、補償は charge 子 CONFIRMED＋未提供確証時のみ別 REFUND 子。子遷移テスト確認。
  - 併せて: ジャーナル writerId＋FileLock、再起動正規化メモリのみ、読戻し不整合隔離、期限切れ未掃除OPENの重複防止、提供済み無返金、per-bag証拠、temp fsync、補償子CONFIRMED検証、受動絆XP保存成功後通知、副作用前ゲートDENIED、PREPARED隔離維持、BagQueryService void互換維持＋型付き入口。新規 P0/P1 なし。
- 残置: P2（PetRegistryStore 保全コピーの読込世代SHA照合・アクセス制限、配付の受領側耐久確認は記録のみ）、P3（TOCTOU、ハブ死亡保管表示、PetGearListener.onDeath、PetVisualService 後始末、非空白soul-gear codec assumption、受動絆XP失敗時のメモリ巻戻し）、未検証（実コーデック・ライブ・実機）。
