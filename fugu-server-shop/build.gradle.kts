plugins {
    `java-library`
}

version = "0.1.0-SHOP"

dependencies {
    compileOnly(project(":fugu-contracts"))
    compileOnly(project(":fugu-core-api"))
    compileOnly(project(":fugu-bags"))
    compileOnly(project(":fugu-gacha"))
    compileOnly(project(":fugu-potions"))
    compileOnly(libs.paper.api)

    testImplementation(project(":fugu-contracts"))
    testImplementation(project(":fugu-core-api"))
    testImplementation(libs.paper.api)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguServerShop")
    archiveVersion.set("0.1.0-SHOP")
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
