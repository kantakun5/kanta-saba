Fugu client setup (one click)
=============================

Fugu Companion (Minecraft 26.2 + Fabric) is REQUIRED to join this server (vanilla clients cannot join).
Download the zip from https://www.knt5.com/#install
then double-click Install.bat.

Each new installer has a new version (v1.0.0, v1.0.1, ...).
If yours is old, the game will tell you to update from knt5.com.

Steps
-----
1. Minecraft Java Edition
2. Open Minecraft Launcher once and sign in with a Microsoft account
3. Get the zip from https://www.knt5.com/#install and double-click Install.bat
4. In the launcher, select the Fabric profile you already use (or "Fugu") and Play
5. Join from Multiplayer:
   Internet: atoms-buy.tun.ply.gg
   Same house: 192.168.11.10

Notes
-----
- An existing Fabric setup is reused only if it is for Minecraft 26.2 with Fabric Loader 0.19.3 or newer. Only Companion is added then (keybinds, settings, server list and profiles stay as they are). If no matching Fabric is found, a dedicated "Fugu" profile is created instead
- A dedicated fugu-client folder is used only when no matching Fabric is found (fugu-client-2, etc. if fugu-client is already in use; vanilla worlds stay as they are). Creating a new dedicated environment does not change the standard .minecraft/mods folder (a warning is shown only)
- If Minecraft or the launcher is running, Install.bat lists the running processes, warns that unsaved worlds may be lost, and asks before closing anything. Pressing Enter (the default) or n cancels without changing any files. Type y only if it is OK to close them
- Mods you added yourself are kept. Only old Fugu Companion / Fabric API jars are moved aside (judged by mod id, moved to mods\_removed instead of being deleted). Moving every jar aside happens only when -WipeExtras is given explicitly
- If a jar with the same name already exists, it is backed up to mods\_removed\<generation> after a content check, then updated. If the update fails, it tries to roll back to the original file and, if that is not possible, shows where the backup copy is
- Run Install.bat again later to update the Companion mod. If it failed partway (for example during profile creation), running it again resumes creating the same dedicated profile
- If it fails, fully quit Minecraft and retry. Each run saves a log under %LOCALAPPDATA%\FuguClient\logs\ when that succeeds, and the log path is shown on screen when something fails
- Clean-Mods.bat targets only the Fugu dedicated profile / folder. Your added mods are kept, and if there is nothing to clean, the game is not closed. Run it if Fabric still complains
- Gacha textures are sent by the server (no extra pack install)

Keys (rebind in Controls)
-------------------------
R  job skill slot 1
G  job skill slot 2
U  clipboard image upload

Host
----
Rebuild the zip:
  distribution\scripts\build-client-installer.ps1
Output:
  distribution\client-installer\out\FuguClientInstaller.zip
