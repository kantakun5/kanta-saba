plugins {
    `java-library`
}

version = "0.1.0-FISHING"

dependencies {
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

tasks.jar {
    outputs.cacheIf { true }
}
