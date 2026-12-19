plugins {
    `java-library`
}

version = "0.1.0-VILLAGER"

dependencies {
    compileOnly(project(":fugu-contracts"))
    compileOnly(project(":fugu-core-api"))
    compileOnly(project(":fugu-bags"))
    compileOnly(project(":fugu-potions"))
    compileOnly(project(":fugu-cooking"))
    compileOnly(libs.paper.api)
    compileOnly(libs.sqlite.jdbc)

    testImplementation(project(":fugu-contracts"))
    testImplementation(project(":fugu-core-api"))
    testImplementation(libs.paper.api)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguVillagerBridge")
    archiveVersion.set("0.1.0-VILLAGER")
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
