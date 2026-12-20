# attempt1 note (2026-12-20)

Preflight stage failed before touching slot-2 (cleanupOk=true, releaseOk=true, lease-fab88ccebfcd released) because Windows PowerShell 5.1 Get-FileHash Resolve-Path hit the 260-char MAX_PATH limit (261 chars) under bigger-stack-size/datapack/fugu_b243c_e1_overrides. Shortened template directory to cutter/dp (max path 207 chars) before attempt2.
