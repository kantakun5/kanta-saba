plugins {
    `java-library`
}

version = "0.1.0-HOLDINGS"

dependencies {
    compileOnly(project(":fugu-core-api"))
    compileOnly(libs.paper.api)

    testImplementation(project(":fugu-core-api"))
    testImplementation(libs.paper.api)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguHoldings")
    archiveVersion.set("0.1.0-HOLDINGS")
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
