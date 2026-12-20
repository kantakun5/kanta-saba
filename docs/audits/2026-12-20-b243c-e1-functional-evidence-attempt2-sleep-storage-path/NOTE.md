# attempt2-sleep-storage-path

Sleep v4.5.1+plugin の save_config.mcfunction は percentage_mode / 	ime_control を sleep.config スコアボード（&percentage_mode, &time_control）と sleep:root data.percentage_mode_initial / data.time_warp_initial に保持する仕様であり、probe.mjs が存在しない data.percentage_mode / data.time_control を照会していたため修正して再実行。他 7 項目および slot-2 の SHA-256 完全復元・リース解放（hashesExactMatch=true, releaseOk=true）は本試行でも PASS 済み。
