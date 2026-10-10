plugins {
    `java-library`
}

dependencies {
    implementation(project(":fugu-contracts"))
    implementation(libs.sqlite.jdbc)
    implementation(libs.jackson.databind)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
