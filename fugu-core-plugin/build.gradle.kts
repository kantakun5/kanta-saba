import java.util.zip.ZipFile

plugins {
    `java-library`
}

version = "0.1.0-S3"

dependencies {
    implementation(project(":fugu-core-paper"))
    implementation(project(":fugu-rewards-bridge"))
    implementation(project(":fugu-vault-bridge"))
    implementation(project(":fugu-companion-bridge"))
    implementation(project(":fugu-controller"))
    implementation(project(":fugu-contracts"))
    implementation(project(":fugu-core-api"))
    compileOnly(libs.paper.api)
    // Match runtime VaultUnlocked (classic + unlocked APIs). Not shaded into FuguCore.jar.
    compileOnly(files("${rootProject.projectDir}/distribution/artifacts/VaultUnlocked-2.20.2.jar"))
    compileOnly(files("${rootProject.projectDir}/distribution/artifacts/PlaceholderAPI-2.12.3.jar"))
    compileOnly(project(":fugu-enchant-bridge"))
    compileOnly(project(":fugu-rpg"))

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.paper.api)
    testImplementation(project(":fugu-enchant-bridge"))
    testRuntimeOnly(libs.junit.platform.launcher)
    testCompileOnly(files("${rootProject.projectDir}/distribution/artifacts/VaultUnlocked-2.20.2.jar"))
    testCompileOnly(files("${rootProject.projectDir}/distribution/artifacts/PlaceholderAPI-2.12.3.jar"))
    testRuntimeOnly(files("${rootProject.projectDir}/distribution/artifacts/PlaceholderAPI-2.12.3.jar"))
}

tasks.jar {
    archiveBaseName.set("FuguCore")
    archiveVersion.set("0.1.0-S3")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn(
        ":fugu-contracts:jar",
        ":fugu-core-api:jar",
        ":fugu-core-paper:jar",
        ":fugu-rewards-bridge:jar",
        ":fugu-vault-bridge:jar",
        ":fugu-companion-bridge:jar",
        ":fugu-controller:jar",
    )
    from({
        configurations.runtimeClasspath.get()
            .filter { it.name.endsWith(".jar") }
            .map { zipTree(it) }
    })
    doLast {
        val jarFile = archiveFile.get().asFile
        ZipFile(jarFile).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toSet()
            val required =
                listOf(
                    "dev/fugu/core/reward/OnlineBonusCore\$PlayerState.class",
                    "dev/fugu/paper/reward/DailyChallengeService\$ClaimTarget.class",
                    "dev/fugu/core/difficulty/ServerDayCore\$State.class",
                )
            val missing = required.filter { it !in names }
            if (missing.isNotEmpty()) {
                throw org.gradle.api.GradleException("FuguCore.jar missing nested classes: $missing")
            }
        }
    }
}

tasks.processResources {
    val props = mapOf("version" to version.toString())
    inputs.properties(props)
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") {
        expand(props)
    }
}
