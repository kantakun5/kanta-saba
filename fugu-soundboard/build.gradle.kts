plugins {
    `java-library`
}

version = "0.1.0-SOUNDBOARD"

dependencies {
    compileOnly(project(":fugu-core-api"))
    compileOnly(libs.paper.api)

    testImplementation(project(":fugu-core-api"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.paper.api)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguSoundboard")
    archiveVersion.set("0.1.0-SOUNDBOARD")
}

tasks.processResources {
    val props = mapOf("version" to version.toString())
    inputs.properties(props)
    filesMatching("paper-plugin.yml") {
        expand(props)
    }
}

tasks.test {
    useJUnitPlatform()
}
