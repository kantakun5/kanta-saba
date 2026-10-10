plugins {
    `java-library`
}

dependencies {
    api(project(":fugu-contracts"))

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
