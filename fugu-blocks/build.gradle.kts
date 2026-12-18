import java.util.zip.ZipFile

plugins {
    `java-library`
}

version = "0.1.0-BLOCKS"

dependencies {
    // Thin JAR (B-233b design section 1.1 / 6.2): every shared library below is
    // compileOnly and is supplied at runtime by FuguCore.jar / the Paper server.
    // Nothing from these projects may be shaded into FuguBlocks-0.1.0-BLOCKS.jar.
    compileOnly(project(":fugu-core-api"))
    compileOnly(project(":fugu-contracts"))
    // Currency config reference (fugu_coin / scale=2) for the dedicated
    // CoreCurrencyConfigAdapter in the plugin lane only (APR-15).
    compileOnly(project(":fugu-core-plugin"))
    // Sign-shop protection adapter only (ShopStore.byBlock); the adapter class
    // must never be loaded while FuguSignShop is not normally enabled.
    compileOnly(project(":fugu-sign-shop"))
    compileOnly(libs.paper.api)
    compileOnly(libs.sqlite.jdbc)

    testImplementation(project(":fugu-core-api"))
    testImplementation(project(":fugu-contracts"))
    testImplementation(libs.paper.api)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(libs.junit.jupiter)
    // Mock-AI isolation E2E only (Lane V / later lanes). Never bundled into the
    // production JAR; production Worker communication stays on the existing
    // loopback HTTP contract with no direct Worker-class dependency.
    testImplementation(project(":fugu-blockgen-worker"))
    testImplementation(project(":fugu-media-gateway"))
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguBlocks")
    archiveVersion.set("0.1.0-BLOCKS")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    doLast {
        // Build-time duplicate-bundling guard (design 6.2): the thin JAR is
        // inspected for classes that must be supplied by FuguCore.jar / other
        // plugins instead of being shaded in.
        val jarFile = archiveFile.get().asFile
        val forbiddenPrefixes = listOf(
            "dev/fugu/contracts/",
            "dev/fugu/api/",
            "dev/fugu/core/",
            "dev/fugu/paper/",
            "dev/fugu/signshop/",
            "dev/fugu/blockgen/",
            "dev/fugu/media/",
            "org/sqlite/",
            "org/bukkit/",
            "io/papermc/",
            "net/milkbowl/",
        )
        ZipFile(jarFile).use { zip ->
            val offenders = zip.entries().asSequence()
                .map { it.name }
                .filter { name -> forbiddenPrefixes.any { name.startsWith(it) } }
                .toList()
            if (offenders.isNotEmpty()) {
                throw org.gradle.api.GradleException(
                    "FuguBlocks thin JAR must not bundle supplied classes: $offenders")
            }
            val names = zip.entries().asSequence().map { it.name }.toSet()
            if ("plugin.yml" !in names) {
                throw org.gradle.api.GradleException("FuguBlocks thin JAR is missing plugin.yml")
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
