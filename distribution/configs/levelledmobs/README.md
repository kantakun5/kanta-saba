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
# Cap (LevelledMobs 4.5.3.2): player-variable-mod output-cap 26, and
# clamp(value, low, high) in the attribute formulas. This build has no min()
# or max() functions. clamp(v, low, high) = min(high, max(v, low)).
# Day 1 is +0%. From day 2, HP/attack/ranged/creeper +8%/day and drops/XP
# +4%/day. Both stop on day 26 (HP/attack 3.0x, drops/XP 2.0x).
#
# Commands are the existing /difficulty in fugu-core-plugin (not added here):
#   /difficulty setday <n>   effective operating day. n below 1 becomes 1.
#                            uptime is set to the start of that day.
#   /difficulty setday 1     reset. There is no separate reset subcommand.
#   /difficulty status       core percent, still uncapped. Catch-up XP uses
#                            this same day. Mob stats stop at day 26 anyway.
#   /papi parse me %fugu_server_day%
# Smoke: /difficulty setday 11 → ~+80% (vanilla 20 HP → 36)
#        /difficulty setday 26 and 40 → same 3.0x (vanilla 20 HP → 60)
#        then /difficulty setday <previous> to put the day back.
#
# Placeholders (FuguCore):
#   %fugu_server_day%
#   %fugu_difficulty_pct%
#   %fugu_difficulty_mult%
#   %fugu_mob_level%
