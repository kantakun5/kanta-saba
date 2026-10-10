plugins {
    `java-library`
}

dependencies {
    compileOnly(libs.paper.api)
    compileOnly(files(rootProject.file("distribution/artifacts/QuickShop-Hikari-6.2.0.11.jar")))
}

tasks.jar {
    archiveBaseName.set("FuguSpikeQuickShop")
    archiveVersion.set("0.1.0-S6")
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
