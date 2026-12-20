# B-271 独立パトロール D 再確認（Lane D: UX04+PET04・fugu-player-ux）— 2026-12-19

- 担当: ember-patrol（Muse Ember 1.1 max、読取専用）＋ general（`opencode-go/subq-savant-1.4-free#max`、読取専用）
- 対象: 初回 FAIL の P1 2件・P2 修正後の未コミット差分
- 判定（ember 再パトロール）: **PASS（P0=0 / P1=0）** — P1 2件とも解消、新規 P0/P1 なし
- 判定（Savant 再パトロール）: **PASS（P0=0 / P1=0）** — 前回 P1 2件とも解消、新規 P0/P1 なし。残置 P2（PetRegistryStore 保全コピーの読込世代SHA照合・アクセス制限）と P3 を確認。

## 解消確認
1. **P1-1（遮断時の装備クローン複製）解消**: `PetGearListener.persistTo` は遮断時に export/PDC書込/ドロップ前に early return。残る `dropExported` 2箇所（`closeAll` / `onClose`）も遮断ガード済み。クリック入口も全面遮断。回帰テスト `PetRegistryCallerGuardTest` が drop=0・PDC sentinel 不変・pdcSets=0 を検証。`takeGear`/`onDeath`/`onRemove` のドロップは store.clear 後の単一コピーで複製にならない。
2. **P1-2（soul-gear 内側復号未検証）解消**: `PetRegistryStore.validateSoulGearIfPresent` が空白（空スロット）を許容し、非空白は Base64→`deserializeBytes` 成功必須、null/空/AIR を拒否。行単位 try→rejected→`markLoadBlocked`。例外メッセージは汎用文のみ。`PetRegistryCallerGuardTest.invalidBase64SoulGearEntryBlocks` が headless でも決定的に遮断を検証。
3. **fixture 改訂の妥当性**: 旧 `HEAD_B64` 等は不正 Base64 で新検証では正当に遮断されるため `emptyGearBase64()` へ置換し `hasSoulGear=false` を明示。実コーデック round-trip は probe＋Assumptions で gate。
4. **P2 対応**: `tickRpg` 入口ガード（遮断時はスナップショット/AI/変異を実行しない）、`PetCompanionBridge` の HUD/クラシック切替を遮断時に拒否通知のみ、`PetRegistryStore` ログの固定理由＋例外型名化、`writeSnapshot` の原子置換直前 `refuseSave(generation)` 再確認。
5. **Lane D 全体**: DeathEscrowStore の厳格読込・検証後公開・保全コピー検証・非フォールバック原子置換・世代ガード・遮断時無副作用、DeathKeep* の多層遮断、PetRpgService の全 mutator＋tickRpg ガードに新規 P0/P1 なし。
6. **証拠**: `unit-tests-final.log` BUILD SUCCESSFUL と件数（1,250 tests / 0 failures / 0 errors / 4 skipped）の整合を確認。

## 残置
- P3: `PetGearListener.onDeath` が `persistTo` を経由せず `store.write`（遮断時は `handlePetDeath` が拒否し store.clear＋死亡ドロップ1回に帰着。多層防御として統一推奨）。
- P3: 非空白/AIR soul-gear の実コーデック検証は headless で assumption-skip（実コーデック経路はライブ確認が残る）。
- **Savant 再パトロール**: 前回 P1 2件解消を確認（`blockedCloseAllDropsNothingAndLeavesPdcUnchanged` 等の回帰テスト、soul-gear 破損Base64遮断、tickRpg/Bridge 遮断のテスト）。残置 P2: `PetRegistryStore` 保全コピーが読込時世代の SHA/サイズと照合しない（DeathEscrowStore 方式推奨）、保全コピーのアクセス制限未設定。残置 P3: 置換直前再確認の TOCTOU、ハブ経由死亡保管画面の read-only 表示、`PetVisualService.releaseBackpackState` の遮断中PDC差分、`DeathEscrowStore` 保存失敗ログの例外全体、AIR soul-gear の headless assumption。
