plugins {
    `java-library`
}

version = "0.1.0-RAID"

dependencies {
    compileOnly(project(":fugu-contracts"))
    compileOnly(project(":fugu-core-api"))
    compileOnly(project(":fugu-rewards-bridge"))
    compileOnly(project(":fugu-bags"))
    compileOnly(project(":fugu-combat"))
    compileOnly(project(":fugu-potions"))
    compileOnly(libs.paper.api)

    testImplementation(project(":fugu-contracts"))
    testImplementation(project(":fugu-core-api"))
    testImplementation(libs.paper.api)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguRaid")
    archiveVersion.set("0.1.0-RAID")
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
