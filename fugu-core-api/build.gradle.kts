plugins {
    `java-library`
}

dependencies {
    api(project(":fugu-contracts"))
    // B-272: ActionBarOutbox / provider verification use Paper types (Component, Player).
    // compileOnly: the FuguCore jar is the single provider of API classes at runtime.
    compileOnly(libs.paper.api)

    testImplementation(libs.paper.api)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
