# attempt3 note (2026-12-20)

Stage succeeded and slot-2 was byte-for-byte restored + lease-2ed9cd055454 released (cleanupOk=true, releaseOk=true), but fresh worktree npm ci failed with ENOSPC while extracting minecraft-assets PNGs to npm-cache. Linked distribution/live-test/node_modules via junction to an existing verified node_modules with identical package-lock SHA-256 (acf13be0...) and cleaned our temp b243c-e1-backups before attempt4.
