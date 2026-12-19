pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        maven("https://repo.papermc.io/repository/maven-public/")
        maven("https://maven.fabricmc.net/")
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_PROJECT)
    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
        maven("https://maven.fabricmc.net/")
    }
}

rootProject.name = "fugu"

include(
    "fugu-contracts",
    "fugu-core-api",
    "fugu-core-paper",
    "fugu-core-plugin",
    "fugu-controller",
    "fugu-identity-registry",
    "fugu-audit-sink",
    "fugu-preflight",
    "fugu-companion-bridge",
    "fugu-companion-client",
    "fugu-companion-fabric",
    "fugu-vault-bridge",
    "fugu-rewards-bridge",
    "fugu-discord-hub",
    "fugu-test-harness",
    "fugu-jobs-bridge",
    "fugu-sign-shop",
    "fugu-player-ux",
    "fugu-gacha",
    "fugu-enchant-bridge",
    "fugu-mob-bridge",
    "fugu-rpg",
    "fugu-media-gateway",
    "fugu-media-bridge",
    "fugu-proposal-contract",
    "fugu-economy-proposal-worker",
    "fugu-proposal-bridge",
    "fugu-villager-bridge",
    "fugu-bags",
    "fugu-command-hub",
    "fugu-trade",
    "fugu-auction",
    "fugu-holdings",
    "fugu-potions",
    "fugu-crafting",
    "fugu-soundboard",
    "fugu-minion-bridge",
    "fugu-market",
    "fugu-combat",
    "fugu-raid",
    "fugu-jukebox-core",
    "fugu-jukebox",
    "fugu-lounge",
    "fugu-fishing",
    "fugu-fishing-core",
    "fugu-tv-core",
    "fugu-blockgen-worker",
    "fugu-map-core",
    "fugu-cooking",
    "fugu-map",
    "fugu-map-gateway",
    "fugu-qol",
    "fugu-tv",
    "fugu-life-core",
    "fugu-life",
    "fugu-blocks",
    "fugu-chat-ai",
)
