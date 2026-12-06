import java.io.File

plugins {
    `java-library`
}

version = "0.1.0-S9"

val artifactsDir = rootProject.extra["fuguArtifactsDir"] as File

dependencies {
    compileOnly(libs.paper.api)
    compileOnly(files(File(artifactsDir, "DiscordSRV-Build-1.30.5.jar")))
    compileOnly(project(":fugu-contracts"))
    testImplementation(project(":fugu-contracts"))

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.paper.api)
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
