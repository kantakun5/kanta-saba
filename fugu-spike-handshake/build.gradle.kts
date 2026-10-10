plugins {
    `java-library`
}

dependencies {
    implementation(project(":fugu-contracts"))
    implementation(project(":fugu-companion-bridge"))
    compileOnly(libs.paper.api)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguSpikeHandshake")
    archiveVersion.set("0.1.0-S0")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    // Explicit deps: Gradle 9 rejects implicit use of other projects' jar outputs in from{}.
    dependsOn(
        ":fugu-contracts:jar",
        ":fugu-core-api:jar",
        ":fugu-companion-bridge:jar",
    )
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
