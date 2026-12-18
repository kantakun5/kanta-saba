plugins {
    `java-library`
}

version = "0.1.0-COMBAT"

dependencies {
    compileOnly(project(":fugu-contracts"))
    compileOnly(project(":fugu-core-api"))
    compileOnly(project(":fugu-rewards-bridge"))
    compileOnly(project(":fugu-rpg"))
    compileOnly(libs.paper.api)
    compileOnly(libs.sqlite.jdbc)

    testImplementation(project(":fugu-contracts"))
    testImplementation(project(":fugu-core-api"))
    testImplementation(project(":fugu-rpg"))
    testImplementation(libs.paper.api)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguCombat")
    archiveVersion.set("0.1.0-COMBAT")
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
