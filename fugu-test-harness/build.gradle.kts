plugins {
    `java-library`
}

dependencies {
    api(project(":fugu-contracts"))
    api(project(":fugu-core-api"))
    api(project(":fugu-companion-bridge"))
    api(project(":fugu-vault-bridge"))
    api(project(":fugu-rewards-bridge"))
    api(project(":fugu-core-paper"))
    api(project(":fugu-controller"))

        testImplementation(project(":fugu-contracts"))
        testImplementation(project(":fugu-core-api"))
        testImplementation(project(":fugu-trade"))
        testImplementation(project(":fugu-auction"))
        testImplementation(project(":fugu-bags"))
        testImplementation(libs.paper.api)
        testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.archunit.junit5)
}

tasks.test {
    useJUnitPlatform()
}
