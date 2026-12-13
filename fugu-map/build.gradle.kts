plugins {
    `java-library`
}

version = "0.1.0-MAP"

dependencies {
    compileOnly(project(":fugu-map-core"))
    compileOnly(libs.sqlite.jdbc)
    compileOnly(project(":fugu-core-api"))
    compileOnly(project(":fugu-contracts"))
    compileOnly(project(":fugu-companion-bridge"))
    compileOnly(libs.paper.api)

    testImplementation(project(":fugu-map-core"))
    testImplementation(libs.sqlite.jdbc)
    testImplementation(project(":fugu-core-api"))
    testImplementation(project(":fugu-contracts"))
    testImplementation(project(":fugu-companion-bridge"))
    testImplementation(libs.paper.api)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguMap")
    archiveVersion.set(project.version.toString())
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
