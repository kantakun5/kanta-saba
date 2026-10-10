# Fugu I-063 LevelledMobs notes
#
# Official default `rules.yml` is large. After first LM boot:
#   1. Copy strategies from `rules-fugu-day.yml` into plugins/LevelledMobs/rules.yml
#      — easiest: replace default-rule construct / enable the fugu-day-scaling preset
#      — or set default-rule to use only fugu-day-scaling (disable distance/random presets)
#   2. Keep boss skip custom-rule; default nametag disabled (Fugu HP nametag owns the label)
#   3. Verify placeholders: /papi parse me %fugu_server_day%
#   4. Smoke: /difficulty setday 11 → Day 11 nametag, ~+80% stats
#      /difficulty setday 100 → +792% (no cap; +8%/day)
#
# Placeholders (FuguCore):
#   %fugu_server_day%
#   %fugu_difficulty_pct%
#   %fugu_difficulty_mult%
#   %fugu_mob_level%
