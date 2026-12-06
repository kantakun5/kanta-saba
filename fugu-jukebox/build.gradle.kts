plugins {
    `java-library`
}

version = "0.1.0-JUKEBOX"

dependencies {
    implementation(project(":fugu-jukebox-core"))
    compileOnly(project(":fugu-core-api"))
    compileOnly(libs.paper.api)

    testImplementation(project(":fugu-core-api"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.paper.api)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.processResources {
    val props = mapOf("version" to version.toString())
    inputs.properties(props)
    filesMatching(listOf("plugin.yml", "paper-plugin.yml")) {
        expand(props)
    }
}

tasks.jar {
    dependsOn(":fugu-jukebox-core:jar")
    archiveBaseName.set("FuguJukebox")
    archiveVersion.set(project.version.toString())
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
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
}

tasks.test {
    useJUnitPlatform()
}
