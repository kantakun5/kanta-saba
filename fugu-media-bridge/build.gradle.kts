plugins {
    `java-library`
}

version = "0.1.0-S9"

dependencies {
    compileOnly(project(":fugu-contracts"))
    compileOnly(project(":fugu-core-api"))
    compileOnly(libs.paper.api)
    compileOnly(files(rootProject.file("distribution/artifacts/DiscordSRV-Build-1.30.5.jar")))

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguMediaBridge")
    archiveVersion.set("0.1.0-S9")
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
