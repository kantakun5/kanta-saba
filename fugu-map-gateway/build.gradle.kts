import java.util.zip.ZipFile

plugins {
    `java-library`
    application
}

version = "0.1.0-MAP"

dependencies {
    implementation(project(":fugu-map-core"))
    implementation(libs.sqlite.jdbc)
    implementation(libs.jackson.databind)
    implementation(libs.slf4j.api)
    runtimeOnly(libs.slf4j.simple)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("dev.fugu.map.gateway.MapGatewayMain")
}

tasks.jar {
    dependsOn(":fugu-map-core:jar")
    archiveBaseName.set("FuguMapGateway")
    archiveVersion.set("0.1.0-MAP")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest {
        attributes["Main-Class"] = "dev.fugu.map.gateway.MapGatewayMain"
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
                }
            }
    })
    doLast {
        val jarFile = archiveFile.get().asFile
        ZipFile(jarFile).use { zip ->
            val required = listOf(
                "web/index.html",
                "web/login.html",
                "web/assets/app.js",
                "web/assets/codecs.js",
                "web/assets/renderer3d.js",
                "web/assets/renderer2d.js",
                "web/assets/jukebox.js",
                "web/assets/login.js",
                "web/assets/map.css",
                "web/assets/login.css",
                "web/vendor/three.module.min.js",
                "web/vendor/OrbitControls.js",
                "web/vendor/THREE-LICENSE.txt"
            )
            for (entry in required) {
                if (zip.getEntry(entry) == null) {
                    throw org.gradle.api.GradleException("FuguMapGateway.jar missing $entry")
                }
            }
        }
    }
}

tasks.test {
    useJUnitPlatform()
}
