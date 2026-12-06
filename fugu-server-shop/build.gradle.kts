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
    // B-132: the buyback policy has one canonical file for both plugins. Copying it into each
    // jar keeps the two lists identical without a new module. A missing file must fail the
    // build instead of silently shipping a fail-closed jar.
    val buybackPolicy = rootProject.file("distribution/config/buyback-policy.yml")
    from(buybackPolicy)
    doFirst {
        check(buybackPolicy.isFile) { "B-132 buyback policy is missing: ${buybackPolicy.path}" }
    }
}

tasks.test {
    useJUnitPlatform()
}
