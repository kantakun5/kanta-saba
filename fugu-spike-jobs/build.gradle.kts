plugins {
    `java-library`
}

dependencies {
    compileOnly(libs.paper.api)
    compileOnly(files(rootProject.file("distribution/artifacts/Jobs5.2.6.6.jar")))

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguSpikeJobs")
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
