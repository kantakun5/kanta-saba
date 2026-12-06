plugins {
    `java-library`
}

version = "0.1.0-S11"

dependencies {
    implementation(project(":fugu-proposal-contract"))
    compileOnly(project(":fugu-contracts"))
    compileOnly(project(":fugu-core-api"))
    compileOnly(libs.paper.api)

    testImplementation(project(":fugu-contracts"))
    testImplementation(project(":fugu-core-api"))
    testImplementation(libs.paper.api)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguProposalBridge")
    archiveVersion.set("0.1.0-S11")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(project(":fugu-proposal-contract").sourceSets.main.get().output)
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
