plugins {
    `java-library`
    application
}

application {
    mainClass.set("dev.fugu.preflight.PreflightMain")
}

dependencies {
    implementation(project(":fugu-contracts"))
    implementation(libs.jackson.databind)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
