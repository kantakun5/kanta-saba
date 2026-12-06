plugins {
    `java-library`
}

version = "0.1.0-JUKEBOX"

dependencies {
    api("io.github.jaredmdobson:concentus:1.0.2")

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
