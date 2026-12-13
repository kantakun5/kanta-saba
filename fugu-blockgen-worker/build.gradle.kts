import java.util.zip.ZipFile

plugins {
    `java-library`
    application
}

version = "0.1.0-S9"

dependencies {
    implementation(project(":fugu-contracts"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("dev.fugu.blockgen.worker.BlockGenWorkerMain")
}

tasks.jar {
    dependsOn(":fugu-contracts:jar")
    archiveBaseName.set("FuguBlockGenWorker")
    archiveVersion.set("0.1.0-S9")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest {
        attributes["Main-Class"] = "dev.fugu.blockgen.worker.BlockGenWorkerMain"
    }
    from({
        configurations.runtimeClasspath
            .get()
            .filter { it.name.endsWith(".jar") }
            .map { jar ->
                zipTree(jar).matching {
                    exclude("META-INF/MANIFEST.MF")
                    exclude("META-INF/*.SF")
                    exclude("META-INF/*.DSA")
                    exclude("META-INF/*.RSA")
                    exclude("module-info.class")
                }
            }
    })
    doLast {
        val jarFile = archiveFile.get().asFile
        ZipFile(jarFile).use { zip ->
            val required = listOf(
                "dev/fugu/blockgen/worker/BlockGenWorkerMain.class",
                "dev/fugu/contracts/blocks/CustomBlockContract.class"
            )
            for (entry in required) {
                if (zip.getEntry(entry) == null) {
                    throw org.gradle.api.GradleException("FuguBlockGenWorker.jar missing $entry")
                }
            }
        }
    }
}

tasks.test {
    useJUnitPlatform()
}
