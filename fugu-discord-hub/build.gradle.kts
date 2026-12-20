import java.io.File
import java.util.zip.ZipFile

plugins {
    `java-library`
}

val artifactsDir = rootProject.extra["fuguArtifactsDir"] as File

dependencies {
    // Shared Paper plugins provide these at runtime (FuguCore); bundling them into the
    // fat jar would shadow ServicesManager registrations (self-first PluginClassLoader).
    compileOnly(project(":fugu-contracts"))
    compileOnly(project(":fugu-core-api"))
    implementation(project(":fugu-identity-registry"))
    compileOnly(project(":fugu-companion-bridge"))
    compileOnly(libs.paper.api)
    compileOnly(files(File(artifactsDir, "DiscordSRV-Build-1.30.5.jar")))
    // Pinned under distribution/artifacts (see pin-placeholderapi.ps1).
    compileOnly(files(File(artifactsDir, "PlaceholderAPI-2.12.3.jar")))

    testImplementation(project(":fugu-contracts"))
    testImplementation(project(":fugu-core-api"))
    testImplementation(project(":fugu-companion-bridge"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.paper.api)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguDiscordHub")
    archiveVersion.set("0.1.0-S4")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn(":fugu-identity-registry:jar")
    from({
        configurations.runtimeClasspath.get()
            .filter {
                it.name.endsWith(".jar") &&
                    !it.name.startsWith("fugu-core-api-") &&
                    !it.name.startsWith("fugu-contracts-")
            }
            .map {
                zipTree(it).matching {
                    exclude("dev/fugu/api/**", "dev/fugu/contracts/**", "dev/fugu/core/api/**")
                }
            }
    })
    doLast {
        val jarFile = archiveFile.get().asFile
        ZipFile(jarFile).use { zip ->
            val entryNames = zip.entries().asSequence().map { it.name }.toList()
            val forbidden =
                entryNames.filter {
                    it.startsWith("dev/fugu/api/") ||
                        it.startsWith("dev/fugu/contracts/") ||
                        it.startsWith("dev/fugu/core/api/")
                }
            if (forbidden.isNotEmpty()) {
                throw GradleException(
                    "FuguDiscordHub.jar must not bundle fugu-core-api/fugu-contracts " +
                        "(Paper PluginClassLoader would shadow ServicesManager registrations): " +
                        forbidden)
            }
            if (entryNames.none { it.startsWith("dev/fugu/identity/") }) {
                throw GradleException(
                    "FuguDiscordHub.jar must bundle fugu-identity-registry " +
                        "(dev/fugu/identity/**) but no such entries were found")
            }
        }
    }
}

tasks.processResources {
    val props = mapOf("version" to version.toString())
    inputs.properties(props)
    filesMatching("plugin.yml") {
        expand(props)
    }
}

tasks.test {
    useJUnitPlatform()
}

// B-285 B-P2-2: dedicated task running ONLY JdaEventLogSenderTest with the DiscordSRV jar
// (full of shaded JDA types) appended LAST on its classpath. The shared `test` task keeps its
// original classpath: the jar's bundled old SnakeYAML/log4j shadow newer copies from Paper and
// break unrelated tests, so they must never be mixed. In the standard `test` run the JDA test
// skips via Assumptions; run this task explicitly to actually execute the allowedMentions check:
//   .\gradlew.bat :fugu-discord-hub:discordSrvJdaTest --no-daemon
tasks.register<Test>("discordSrvJdaTest") {
    description =
        "Runs JdaEventLogSenderTest against the shaded JDA types in DiscordSRV-Build-1.30.5.jar (B-285)."
    group = "verification"
    val testSourceSet = project.sourceSets["test"]
    testClassesDirs = testSourceSet.output.classesDirs
    classpath =
        testSourceSet.runtimeClasspath +
            files(File(artifactsDir, "DiscordSRV-Build-1.30.5.jar"))
    filter {
        includeTestsMatching("dev.fugu.discord.hub.eventlog.JdaEventLogSenderTest")
        isFailOnNoMatchingTests = true
    }
    useJUnitPlatform()
    dependsOn("testClasses")
}
