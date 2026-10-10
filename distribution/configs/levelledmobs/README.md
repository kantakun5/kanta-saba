# Fugu I-063 LevelledMobs notes
#
# rules.yml is generated. Do not hand-merge rules-fugu-day.yml into the plugin
# default with PowerShell text cmdlets (CP932 eats the indicator quotes).
#
#   distribution/scripts/merge-levelledmobs-rules.ps1 -OutFile <server>\plugins\LevelledMobs\rules.yml
#
# stage-prod-26.2.ps1 does that on every stage. The script:
#   1. Reads rules.yml out of the pinned LevelledMobs jar as UTF-8
#   2. Inserts the fugu-day-scaling preset under presets (not under biome-groups)
#   3. Points default-rule at fugu-day-scaling + nametag-disabled, construct-level
#      %player-variable-mod%, maxLevel 10000, LM nametag disabled
#   4. Prepends the boss / Mythic / hunt stop-processing rules
#
# Verify placeholders: /papi parse me %fugu_server_day%
# Smoke: /difficulty setday 11 → Day 11, ~+80% stats (vanilla 20 HP → 36)
#        /difficulty setday 100 → +792% (no cap; +8%/day)
#
# Placeholders (FuguCore):
#   %fugu_server_day%
#   %fugu_difficulty_pct%
#   %fugu_difficulty_mult%
#   %fugu_mob_level%
