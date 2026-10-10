plugins {
    `java-library`
}

dependencies {
    api(project(":fugu-contracts"))
    api(project(":fugu-core-api"))
    compileOnly(libs.paper.api)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    workingDir = rootProject.projectDir
}
