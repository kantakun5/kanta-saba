plugins {
    `java-library`
}

dependencies {
    implementation(project(":fugu-contracts"))

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
