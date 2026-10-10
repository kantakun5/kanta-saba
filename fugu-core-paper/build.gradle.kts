plugins {
    `java-library`
}

dependencies {
    api(project(":fugu-core-api"))
    implementation(project(":fugu-contracts"))
    implementation(libs.sqlite.jdbc)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    workingDir = rootProject.projectDir
}
