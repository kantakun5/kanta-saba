## PET04 判定: UNFIXED

- 現行根拠: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRegistryStore.java:280–290`（全体読込エラー時のみ退避を試み、退避失敗でも後続保存を止めない）、`:313–398`（行ごとの `RuntimeException` は読み飛ばし、元行を別保持しない）、`:214–269`（メモリー上の採用分だけから YAML を作り直して保存）。`FuguPlayerUxPlugin.java:200–201`（停止時に `saveSync()`）、`DeathEscrowStore.java:353–377`（保存番号が新しければ原本を無条件に置換）。
- 基準からの変更: `PetRegistryStore.java`・`DeathEscrowStore.java`・`PetRpgService.java` は c3898bb5..c627cacf で変更なし。`FuguPlayerUxPlugin.java` は変更あり（bf089b28 ほか B-239/B-251 のオンボーディング等）だが、停止時 `saveSync()` の経路は現行も残存。
- 成立条件: 原本に復元可能な現役記録があり、行単位の不採用（未知の種別・型不一致等）で全件採用できず、その後の停止保存が置換に成功し、同等の控えがない場合に成立。部分不採用は退避対象外で原本が上書きされ、全体破損でも退避失敗時は同様に上書きされ得る。外部バックアップの有無は未確認。
- 確信度: 高（根拠コードが基準から不変。静的読取のみで、実データ・実害は未確認）。
