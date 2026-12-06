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
- If Fabric for 26.2 is already installed, only Companion is added (keybinds stay)
- If not, a dedicated fugu-client folder is created (vanilla worlds stay as they are)
- Run Install.bat again later to update the Companion mod
- Install.bat force-closes Minecraft and the launcher, then updates (unsaved worlds may be lost)
- If it fails, fully quit Minecraft and retry
- Extra / old jars in mods are moved to mods\_removed (not deleted)
- If Fabric still complains, run Clean-Mods.bat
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
