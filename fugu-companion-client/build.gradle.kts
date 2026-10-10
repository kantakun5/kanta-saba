plugins {
    `java-library`
    application
}

dependencies {
    api(project(":fugu-companion-bridge"))
    api(project(":fugu-contracts"))

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("dev.fugu.companion.client.media.MediaUploadMain")
}

tasks.jar {
    archiveBaseName.set("FuguCompanionClient")
    manifest {
        attributes["Main-Class"] = "dev.fugu.companion.client.media.MediaUploadMain"
    }
}

tasks.test {
    useJUnitPlatform()
}
