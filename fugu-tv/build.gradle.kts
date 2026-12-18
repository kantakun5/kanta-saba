import java.io.File
import java.net.URL
import java.net.URLClassLoader
import java.security.MessageDigest
import java.util.ServiceLoader
import java.util.jar.JarFile

plugins {
    `java-library`
}

version = "0.1.0-TV"

val verifyIsolationRuntimeDeps by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = true
    description = "Resolvable runtime deps for inspection B only (contracts, core-api, paper-api, sqlite-jdbc)."
}

val verifySourceSet = sourceSets.create("verify") {
    java.setSrcDirs(listOf(file("src/verify/java")))
    resources.setSrcDirs(listOf(file("src/verify/resources")))
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}

dependencies {
    implementation(project(":fugu-tv-core"))
    compileOnly(project(":fugu-core-api"))
    compileOnly(project(":fugu-contracts"))
    compileOnly(libs.paper.api)
    compileOnly(libs.sqlite.jdbc)

    add(verifySourceSet.implementationConfigurationName, project(":fugu-tv-core"))
    add(verifySourceSet.compileOnlyConfigurationName, project(":fugu-core-api"))
    add(verifySourceSet.compileOnlyConfigurationName, project(":fugu-contracts"))
    add(verifySourceSet.compileOnlyConfigurationName, libs.paper.api)
    add(verifySourceSet.compileOnlyConfigurationName, libs.sqlite.jdbc)

    verifyIsolationRuntimeDeps(project(":fugu-contracts"))
    verifyIsolationRuntimeDeps(project(":fugu-core-api"))
    verifyIsolationRuntimeDeps(libs.paper.api)
    verifyIsolationRuntimeDeps(libs.sqlite.jdbc)

    testImplementation(project(":fugu-tv-core"))
    testImplementation(project(":fugu-core-api"))
    testImplementation(libs.paper.api)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

sourceSets.test.get().compileClasspath += verifySourceSet.output
sourceSets.test.get().runtimeClasspath += verifySourceSet.output

tasks.processResources {
    val props = mapOf("version" to version.toString())
    inputs.properties(props)
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") {
        expand(props)
    }
}

fun writeBuildPropertiesTask(name: String, dirName: String, compiled: Boolean, channel: String): TaskProvider<Task> {
    return tasks.register(name) {
        val outDir = layout.buildDirectory.dir("generated/$dirName")
        inputs.property("compiled", compiled)
        inputs.property("channel", channel)
        outputs.dir(outDir)
        doLast {
            val file = outDir.get().asFile.resolve("META-INF/fugu-tv-build.properties")
            file.parentFile.mkdirs()
            file.writeText(
                "verify-harness-compiled=$compiled\n" +
                    "release-channel=$channel\n" +
                    "version=${project.version}\n",
                Charsets.UTF_8,
            )
        }
    }
}

val generalBuildProps = writeBuildPropertiesTask("writeGeneralBuildProperties", "generalBuildProps", false, "wave2a-general")
val verifyBuildProps = writeBuildPropertiesTask("writeVerifyBuildProperties", "verifyBuildProps", true, "wave2a-verify-only")

fun tvCoreJarTree() = zipTree(project(":fugu-tv-core").let {
    it.layout.buildDirectory.file("libs/fugu-tv-core-${it.version}.jar").get().asFile
}).matching {
    exclude("META-INF/MANIFEST.MF")
    exclude("META-INF/*.SF")
    exclude("META-INF/*.DSA")
    exclude("META-INF/*.RSA")
    exclude("module-info.class")
}

tasks.jar {
    dependsOn(":fugu-tv-core:jar", generalBuildProps)
    archiveBaseName.set("FuguTv")
    archiveVersion.set(project.version.toString())
    duplicatesStrategy = DuplicatesStrategy.FAIL
    from(tvCoreJarTree())
    from(layout.buildDirectory.dir("generated/generalBuildProps"))
    exclude("dev/fugu/tv/verify/**")
    exclude("META-INF/services/dev.fugu.tv.purchase.TvVerifyExtension")
}

val verifyJar = tasks.register<Jar>("verifyJar") {
    dependsOn(":fugu-tv-core:jar", verifyBuildProps, ":fugu-tv:compileVerifyJava")
    archiveBaseName.set("FuguTv")
    archiveVersion.set("0.1.0-TV-verify")
    duplicatesStrategy = DuplicatesStrategy.FAIL
    from(sourceSets.main.get().output)
    from(verifySourceSet.output)
    from(tvCoreJarTree())
    from(layout.buildDirectory.dir("generated/verifyBuildProps"))
}

fun jsonEscape(s: String): String = buildString {
    for (ch in s) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
        }
    }
}

val gate1CandidateManifest = tasks.register("gate1CandidateManifest") {
    group = "verification"
    description = "Writes gate-1 candidate manifest: 4 JARs (path/size/SHA-256), isolation deps and inspection A/B results."
    dependsOn(tasks.jar, verifyJar, ":fugu-core-plugin:jar", ":fugu-villager-bridge:jar")
    val outLocal = layout.buildDirectory.file("fugu-tv-artifacts-g1-candidate.json")
    val outRoot = rootProject.layout.buildDirectory.file("fugu-tv-artifacts-g1-candidate.json")
    outputs.files(outLocal, outRoot)
    doLast {
        fun sha256(f: File): String =
            MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        fun artifactObject(f: File): String =
            "{\"path\": \"${jsonEscape(f.absolutePath.replace("\\", "/"))}\", \"sha256\": \"${sha256(f)}\", \"bytes\": ${f.length()}}"
        fun jarOf(projectPath: String): File =
            (project(projectPath).tasks.named<Jar>("jar").get()).archiveFile.get().asFile
        fun jarEntries(f: File): List<String> = JarFile(f).use { jf -> jf.entries().toList().map { it.name } }
        fun entryText(f: File, name: String): String? = JarFile(f).use { jf ->
            jf.getEntry(name)?.let { String(jf.getInputStream(it).readAllBytes(), Charsets.UTF_8) }
        }
        fun loadAndCheck(jar: File, extraUrls: List<URL>, classNames: List<String>): Boolean {
            val urls = arrayOf(jar.toURI().toURL()) + extraUrls.toTypedArray()
            URLClassLoader(urls, ClassLoader.getPlatformClassLoader()).use { loader ->
                for (name in classNames) {
                    val clazz = try {
                        Class.forName(name, true, loader)
                    } catch (t: Throwable) {
                        logger.warn("gate1 inspection load failed: $name -> $t")
                        return false
                    }
                    clazz.declaredMethods
                    clazz.declaredFields
                    val cs = clazz.protectionDomain.codeSource
                    if (cs == null || cs.location == null) return false
                    if (File(cs.location.toURI()).canonicalFile != jar.canonicalFile) return false
                }
            }
            return true
        }
        fun isAbsent(jar: File, extraUrls: List<URL>, className: String): Boolean {
            val urls = arrayOf(jar.toURI().toURL()) + extraUrls.toTypedArray()
            URLClassLoader(urls, ClassLoader.getPlatformClassLoader()).use { loader ->
                return try {
                    Class.forName(className, true, loader)
                    false
                } catch (e: ClassNotFoundException) {
                    true
                }
            }
        }
        @Suppress("UNCHECKED_CAST")
        fun spiProviders(jar: File, extraUrls: List<URL>): List<String> {
            val urls = arrayOf(jar.toURI().toURL()) + extraUrls.toTypedArray()
            URLClassLoader(urls, ClassLoader.getPlatformClassLoader()).use { loader ->
                val spi = Class.forName("dev.fugu.tv.purchase.TvVerifyExtension", true, loader)
                val loaded = ServiceLoader.load(spi as Class<Any>, loader)
                return loaded.stream().map { it.type().name }.toList()
            }
        }

        val corePluginJar = jarOf(":fugu-core-plugin")
        val villagerJar = jarOf(":fugu-villager-bridge")
        val general = tasks.jar.get().archiveFile.get().asFile
        val verify = verifyJar.get().archiveFile.get().asFile
        val artifacts = listOf(corePluginJar, villagerJar, general, verify)
        val deps = verifyIsolationRuntimeDeps.resolve().sortedBy { it.name }
        val depUrls = deps.map { it.toURI().toURL() }

        // ---- Inspection A (pure JarFile/SPI, platform parent, target jar only) ----
        val generalEntries = jarEntries(general)
        val verifyEntries = jarEntries(verify)
        val generalProps = entryText(general, "META-INF/fugu-tv-build.properties") ?: ""
        val verifyProps = entryText(verify, "META-INF/fugu-tv-build.properties") ?: ""
        val inspectionAEntries = generalEntries.none { it.startsWith("dev/fugu/tv/verify/") } &&
            !generalEntries.contains("META-INF/services/dev.fugu.tv.purchase.TvVerifyExtension") &&
            generalEntries.contains("dev/fugu/tv/core/protocol/TvProtocolConstants.class") &&
            generalEntries.contains("dev/fugu/tv/purchase/TvVerifyExtension.class") &&
            generalEntries.count { it == "META-INF/fugu-tv-build.properties" } == 1 &&
            generalProps.contains("verify-harness-compiled=false") &&
            generalProps.contains("release-channel=wave2a-general") &&
            verifyEntries.contains("dev/fugu/tv/verify/gate/VerifyEphemeralPurchaseGate.class") &&
            verifyEntries.contains("META-INF/services/dev.fugu.tv.purchase.TvVerifyExtension") &&
            verifyEntries.count { it == "META-INF/fugu-tv-build.properties" } == 1 &&
            verifyProps.contains("verify-harness-compiled=true") &&
            verifyProps.contains("release-channel=wave2a-verify-only")
        val aPureClasses = listOf(
            "dev.fugu.tv.core.protocol.TvProtocolConstants",
            "dev.fugu.tv.config.TvBuildMetadata",
            "dev.fugu.tv.purchase.TvVerifyExtension",
        )
        val inspectionAGeneral = inspectionAEntries &&
            loadAndCheck(general, emptyList(), aPureClasses) &&
            isAbsent(general, emptyList(), "dev.fugu.tv.verify.gate.VerifyEphemeralPurchaseGate") &&
            isAbsent(general, emptyList(), "dev.fugu.tv.verify.cmd.TvVerifyExtensionImpl") &&
            isAbsent(general, emptyList(), "dev.fugu.tv.verify.cmd.TvVerifyCommandHandler") &&
            spiProviders(general, emptyList()).isEmpty()
        val generalSpiProviders = spiProviders(general, depUrls)
        val verifySpiProviders = spiProviders(verify, depUrls)
        val inspectionAVerify = inspectionAEntries &&
            loadAndCheck(
                verify, emptyList(),
                aPureClasses + "dev.fugu.tv.verify.gate.VerifyEphemeralPurchaseGate",
            ) &&
            verifySpiProviders.size == 1 && verifySpiProviders[0].endsWith("TvVerifyExtensionImpl")
        val inspectionA = inspectionAGeneral && inspectionAVerify

        // ---- Inspection B (runtime deps, platform parent, target jar + deps) ----
        // Wave 2B adds the B-238 provider/bridge, the public-history store and
        // the real hub panel provider; their declared signatures stay within
        // fugu-core-api / fugu-contracts / Paper API (ServicesManager only).
        val generalInspectionB = listOf(
            "dev.fugu.tv.FuguTvPlugin",
            "dev.fugu.tv.db.TvDatabase",
            "dev.fugu.tv.furniture.TvFurnitureManager",
            "dev.fugu.tv.purchase.TvPurchaseService",
            "dev.fugu.tv.playback.TvPlaybackManager",
            "dev.fugu.tv.cmd.TvCommand",
            "dev.fugu.tv.purchase.TvEquipmentProvider",
            "dev.fugu.tv.purchase.TvTraderPurchaseBridge",
            "dev.fugu.tv.catalog.TvPublicHistoryStore",
            "dev.fugu.tv.hub.TvHubPanelProvider",
        )
        val inspectionB = loadAndCheck(general, depUrls, generalInspectionB) &&
            isAbsent(general, depUrls, "dev.fugu.tv.verify.gate.VerifyEphemeralPurchaseGate") &&
            isAbsent(general, depUrls, "dev.fugu.tv.verify.cmd.TvVerifyExtensionImpl") &&
            isAbsent(general, depUrls, "dev.fugu.tv.verify.cmd.TvVerifyCommandHandler") &&
            generalSpiProviders.isEmpty() &&
            loadAndCheck(
                verify, depUrls,
                generalInspectionB + listOf(
                    "dev.fugu.tv.verify.gate.VerifyEphemeralPurchaseGate",
                    "dev.fugu.tv.verify.cmd.TvVerifyExtensionImpl",
                    "dev.fugu.tv.verify.cmd.TvVerifyCommandHandler",
                ),
            ) &&
            verifySpiProviders.size == 1 && verifySpiProviders[0].endsWith("TvVerifyExtensionImpl")

        fun inspectionObject(passed: Boolean): String =
            "{\"passed\": $passed, \"generalJar\": ${artifactObject(general)}, \"verifyJar\": ${artifactObject(verify)}}"

        val artifactsJson = artifacts.joinToString(",\n    ") { f ->
            "\"${jsonEscape(f.name)}\": ${artifactObject(f)}"
        }
        val depsJson = deps.joinToString(",\n    ") { f ->
            "{\"name\": \"${jsonEscape(f.name)}\", \"path\": \"${jsonEscape(f.absolutePath.replace("\\", "/"))}\", " +
                "\"sha256\": \"${sha256(f)}\", \"bytes\": ${f.length()}}"
        }
        val json = buildString {
            append("{\n")
            append("  \"gate\": \"gate1-candidate\",\n")
            append("  \"artifacts\": {\n    ")
            append(artifactsJson)
            append("\n  },\n")
            append("  \"verifyIsolationRuntimeDeps\": [\n    ")
            append(depsJson)
            append("\n  ],\n")
            append("  \"inspectionA\": ")
            append(inspectionObject(inspectionA))
            append(",\n")
            append("  \"inspectionB\": ")
            append(inspectionObject(inspectionB))
            append("\n}\n")
        }
        listOf(outLocal.get().asFile, outRoot.get().asFile).forEach {
            it.parentFile.mkdirs(); it.writeText(json, Charsets.UTF_8)
        }
        logger.lifecycle("Gate1 candidate manifest: ${outLocal.get().asFile.absolutePath}")
        logger.lifecycle("Gate1 inspectionA passed=$inspectionA inspectionB passed=$inspectionB")
        if (!inspectionA || !inspectionB) {
            throw GradleException("gate1 candidate inspection failed (see manifest inspectionA/inspectionB)")
        }
    }
}

val inspectionJarArgs = CommandLineArgumentProvider {
    val general = tasks.jar.flatMap { it.archiveFile }.get().asFile
    val verify = verifyJar.flatMap { it.archiveFile }.get().asFile
    val manifest = layout.buildDirectory.file("fugu-tv-artifacts-g1-candidate.json").get().asFile
    val depJars = verifyIsolationRuntimeDeps.files.joinToString(File.pathSeparator) { it.absolutePath }
    listOf(
        "-Dfugu.tv.generalJarPath=${general.absolutePath}",
        "-Dfugu.tv.verifyJarPath=${verify.absolutePath}",
        "-Dfugu.tv.approvedRuntimeDepJars=$depJars",
        "-Dfugu.tv.candidateManifestPath=${manifest.absolutePath}",
    )
}

tasks.test {
    useJUnitPlatform()
    dependsOn(tasks.jar, verifyJar, gate1CandidateManifest)
    inputs.files(
        tasks.jar.flatMap { it.archiveFile },
        verifyJar.flatMap { it.archiveFile },
        verifyIsolationRuntimeDeps,
        layout.buildDirectory.file("fugu-tv-artifacts-g1-candidate.json"),
    )
    jvmArgumentProviders.add(inspectionJarArgs)
}

tasks.check {
    dependsOn(gate1CandidateManifest)
}
