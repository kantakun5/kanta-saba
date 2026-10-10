# Copy to discordsrv.secrets.ps1 (gitignored) and fill in. NEVER commit real tokens.
# Then: powershell -File distribution/scripts/apply-discordsrv-secrets.ps1

$BotToken = "PASTE_DISCORD_BOT_TOKEN"
$GlobalChannelId = "PASTE_DISCORD_TEXT_CHANNEL_ID_FOR_MINECRAFT_CHAT"
# Optional private console channel (leave empty to disable)
$ConsoleChannelId = ""
