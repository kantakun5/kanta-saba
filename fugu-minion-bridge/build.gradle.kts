import java.io.File

plugins {
    `java-library`
}

version = "0.1.0-MINION"

val artifactsDir = rootProject.extra["fuguArtifactsDir"] as File

dependencies {
    compileOnly(project(":fugu-contracts"))
    compileOnly(project(":fugu-core-api"))
    compileOnly(libs.paper.api)
    compileOnly(files(File(artifactsDir, "AxMinions-1.0.20-all.jar")))

    testImplementation(project(":fugu-contracts"))
    testImplementation(project(":fugu-core-api"))
    testImplementation(libs.paper.api)
    testImplementation(files(File(artifactsDir, "AxMinions-1.0.20-all.jar")))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguMinionBridge")
    archiveVersion.set("0.1.0-MINION")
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
