plugins {
    `java-library`
    application
}

version = "0.1.0-S9"

dependencies {
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("dev.fugu.media.gateway.MediaGatewayMain")
}

tasks.jar {
    archiveBaseName.set("FuguMediaGateway")
    archiveVersion.set("0.1.0-S9")
    manifest {
        attributes["Main-Class"] = "dev.fugu.media.gateway.MediaGatewayMain"
    }
}

tasks.test {
    useJUnitPlatform()
}
