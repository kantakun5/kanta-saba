import java.io.File

plugins {
    `java-library`
}

val artifactsDir = rootProject.extra["fuguArtifactsDir"] as File

dependencies {
    implementation(project(":fugu-contracts"))
    compileOnly(project(":fugu-core-api"))
    implementation(project(":fugu-identity-registry"))
    compileOnly(project(":fugu-companion-bridge"))
    compileOnly(libs.paper.api)
    compileOnly(files(File(artifactsDir, "DiscordSRV-Build-1.30.5.jar")))
    // Pinned under distribution/artifacts (see pin-placeholderapi.ps1).
    compileOnly(files(File(artifactsDir, "PlaceholderAPI-2.12.3.jar")))

    testImplementation(project(":fugu-core-api"))
    testImplementation(project(":fugu-companion-bridge"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.paper.api)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguDiscordHub")
    archiveVersion.set("0.1.0-S4")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn(":fugu-contracts:jar", ":fugu-identity-registry:jar")
    from({
        configurations.runtimeClasspath.get()
            .filter { it.name.endsWith(".jar") }
            .map { zipTree(it) }
    })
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
