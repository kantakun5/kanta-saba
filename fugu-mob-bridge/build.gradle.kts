plugins {
    `java-library`
}

version = "0.1.0-S1"

dependencies {
    compileOnly(libs.paper.api)
    compileOnly(project(":fugu-core-api"))
    compileOnly(project(":fugu-gacha"))
    compileOnly(project(":fugu-enchant-bridge"))

    testImplementation(libs.paper.api)
    testImplementation(project(":fugu-core-api"))
    testImplementation(project(":fugu-gacha"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguMobBridge")
    archiveVersion.set("0.1.0-S1")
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
