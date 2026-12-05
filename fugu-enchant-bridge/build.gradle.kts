plugins {
    `java-library`
}

version = "0.1.0-S10"

dependencies {
    compileOnly(libs.paper.api)
    compileOnly(project(":fugu-contracts"))
    compileOnly(project(":fugu-core-api"))
    compileOnly(project(":fugu-gacha"))

    testImplementation(libs.paper.api)
    testImplementation(project(":fugu-contracts"))
    testImplementation(project(":fugu-core-api"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguEnchantBridge")
    archiveVersion.set("0.1.0-S10")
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
