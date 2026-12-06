plugins {
    `java-library`
}

dependencies {
    implementation(project(":fugu-contracts"))
    compileOnly(project(":fugu-core-api"))
    implementation(project(":fugu-identity-registry"))
    compileOnly(libs.paper.api)
    compileOnly(files(rootProject.file("distribution/artifacts/DiscordSRV-Build-1.30.5.jar")))
    // Pinned under distribution/artifacts (see pin-placeholderapi.ps1).
    compileOnly(
        files(
            rootProject.file("distribution/artifacts/PlaceholderAPI-2.12.3.jar")))

    testImplementation(project(":fugu-core-api"))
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
