plugins {
    `java-library`
}

version = "0.1.0-B243A"

dependencies {
    // FuguCore (SPI host) is provided at runtime. The QoL SPI package does not exist yet
    // in Wave 1a, so nothing under that package is referenced from this module.
    compileOnly(project(":fugu-core-api"))
    compileOnly(libs.paper.api)
    // Paper ships sqlite-jdbc at runtime; do NOT shade it into FuguQoL.jar.
    compileOnly(libs.sqlite.jdbc)

    testImplementation(project(":fugu-core-api"))
    testImplementation(libs.paper.api)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.processResources {
    val props = mapOf("version" to version.toString())
    inputs.properties(props)
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") {
        expand(props)
    }
}

tasks.jar {
    archiveBaseName.set("FuguQoL")
    archiveVersion.set(project.version.toString())
}

tasks.test {
    useJUnitPlatform()
}
