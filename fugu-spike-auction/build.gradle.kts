plugins {
    `java-library`
}

dependencies {
    compileOnly(libs.paper.api)
    compileOnly(files(rootProject.file("distribution/artifacts/AuctionHouse-1.5.1.jar")))
    compileOnly(files(rootProject.file("distribution/artifacts/Lost-Auction-1.2.2.jar")))
    compileOnly(files(rootProject.file("distribution/artifacts/VaultUnlocked-2.20.2.jar")))

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguSpikeAuction")
    archiveVersion.set("0.1.0-B055")
}

tasks.processResources {
    val props = mapOf("version" to version.toString())
    inputs.properties(props)
    filesMatching("plugin.yml") {
        expand(props)
    }
}

tasks.test {
    useJUnitPlatform()
}
