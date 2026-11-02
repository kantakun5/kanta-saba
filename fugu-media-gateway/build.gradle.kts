import java.util.zip.ZipFile

plugins {
    `java-library`
    application
}

version = "0.1.0-S9"

dependencies {
    implementation(project(":fugu-contracts"))
    // Pure Java WebP decoder. Published 0.2.0 is Apache-2.0 (later main moved to MPL-2.0; do not float).
    implementation("org.glavo:webp:0.2.0")

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("dev.fugu.media.gateway.MediaGatewayMain")
}

tasks.jar {
    dependsOn(":fugu-contracts:jar")
    archiveBaseName.set("FuguMediaGateway")
    archiveVersion.set("0.1.0-S9")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest {
        attributes["Main-Class"] = "dev.fugu.media.gateway.MediaGatewayMain"
    }
    from({
        configurations.runtimeClasspath
            .get()
            .filter { it.name.endsWith(".jar") }
            .map {
                zipTree(it).matching {
                    exclude("META-INF/MANIFEST.MF")
                    exclude("META-INF/*.SF")
                    exclude("META-INF/*.RSA")
                    exclude("META-INF/*.DSA")
                    exclude("module-info.class")
                    exclude("org/glavo/webp/javafx/**")
                }
            }
    })
    doLast {
        val jarFile = archiveFile.get().asFile
        ZipFile(jarFile).use { zip ->
            val required = "org/glavo/webp/WebPImage.class"
            if (zip.getEntry(required) == null) {
                throw org.gradle.api.GradleException("FuguMediaGateway.jar missing $required")
            }
        }
    }
}

tasks.test {
    useJUnitPlatform()
}
