import java.io.File

plugins {
    `java-library`
}

val artifactsDir = rootProject.extra["fuguArtifactsDir"] as File

dependencies {
    // Provided at runtime by FuguCore.jar (same ClassLoader identity for ServicesManager).
    // Do NOT shade these — a second copy breaks CurrencyService / ControlPlaneService lookup.
    compileOnly(project(":fugu-contracts"))
    compileOnly(project(":fugu-core-api"))
    compileOnly(libs.paper.api)
    compileOnly(files(File(artifactsDir, "Jobs5.2.6.6.jar")))
    compileOnly(files(File(artifactsDir, "AxMinions-1.0.20-all.jar")))

    testImplementation(project(":fugu-contracts"))
    testImplementation(project(":fugu-core-api"))
    testImplementation(libs.paper.api)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguJobsBridge")
    archiveVersion.set("0.1.0-S5")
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
