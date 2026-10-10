plugins {
    `java-library`
}

version = "0.1.0-S11"

dependencies {
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguProposalContract")
    archiveVersion.set("0.1.0-S11")
}

tasks.test {
    useJUnitPlatform()
}
