import java.io.File
import java.security.MessageDigest
import java.util.Arrays
import java.util.zip.ZipFile
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.language.jvm.tasks.ProcessResources

plugins {
    `java-library`
}

version = "0.1.0-LIFE"

evaluationDependsOn(":fugu-life-core")
evaluationDependsOn(":fugu-core-api")
evaluationDependsOn(":fugu-core-plugin")

dependencies {
    implementation(project(":fugu-life-core"))
    compileOnly(project(":fugu-core-api"))
    compileOnly(project(":fugu-contracts"))
    compileOnly(libs.paper.api)
    compileOnly(libs.sqlite.jdbc)

    testImplementation(project(":fugu-core-api"))
    testImplementation(project(":fugu-contracts"))
    testImplementation(libs.paper.api)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguLife")
    archiveVersion.set(version.toString())
    outputs.cacheIf { true }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn(":fugu-life-core:jar")
    from({
        zipTree(project(":fugu-life-core").tasks.named<Jar>("jar").get().archiveFile.get().asFile)
    })
}

tasks.processResources {
    val props = mapOf("version" to version.toString())
    inputs.properties(props)
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") {
        expand(props)
    }
}

tasks.test {
    useJUnitPlatform()
}

// Independent static verification (spec 3.8): three-stage real-byte comparison of the
// fixed 21 SPI classes, the 11 life-core classes, both processed plugin.yml files and
// dev/fugu/contracts/** classes. This task's evidence proves byte consistency only and
// never substitutes for the JAR tasks' own EXECUTED / UP-TO-DATE / FROM-CACHE labels.
val verifyReportFile = layout.buildDirectory.file("reports/verify-life-artifacts.txt")
val verifyLifeArtifacts = tasks.register("verifyLifeArtifacts") {
    group = "verification"
    description = "Three-stage real-byte verification of Life/SPI/core artifacts (spec 3.8)."
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
    outputs.file(verifyReportFile)
    dependsOn(":fugu-life-core:jar", ":fugu-core-api:jar", ":fugu-life:jar", ":fugu-core-plugin:jar")
    doLast {
        val evidence = mutableListOf<String>()
        val failures = mutableListOf<String>()

        fun log(line: String) {
            evidence.add(line)
            println(line)
        }

        fun fail(stage: String, message: String) {
            val line = "$stage FAIL: $message"
            failures.add(line)
            log(line)
        }

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                sb.append(String.format("%02x", b))
            }
            return sb.toString()
        }

        fun fileSha256(file: File): String = sha256Hex(file.readBytes())

        // Raw entry-name list (duplicates preserved) plus first-occurrence bytes per name.
        // Duplicate multiplicity below is checked over file entries only: directory
        // entries (names ending '/') are excluded at every call site (filter below),
        // matching spec 3.8 stage C ("all file entries"); the evidence logs state this.
        fun readJar(file: File): Pair<List<String>, Map<String, ByteArray>> {
            val names = mutableListOf<String>()
            val bytesByName = mutableMapOf<String, ByteArray>()
            ZipFile(file).use { zip ->
                val enumeration = zip.entries()
                while (enumeration.hasMoreElements()) {
                    val entry = enumeration.nextElement()
                    names.add(entry.name)
                    if (!entry.isDirectory && !bytesByName.containsKey(entry.name)) {
                        bytesByName[entry.name] = zip.getInputStream(entry).readBytes()
                    }
                }
            }
            return Pair(names, bytesByName)
        }

        fun duplicateNames(names: List<String>): List<String> {
            val counts = mutableMapOf<String, Int>()
            for (name in names) {
                counts[name] = (counts[name] ?: 0) + 1
            }
            val result = mutableListOf<String>()
            for ((name, count) in counts) {
                if (count > 1) {
                    result.add(name)
                }
            }
            result.sort()
            return result
        }

        fun readDir(dir: File): Map<String, ByteArray> {
            val result = mutableMapOf<String, ByteArray>()
            if (!dir.isDirectory) {
                return result
            }
            dir.walkTopDown().forEach { candidate ->
                if (candidate.isFile) {
                    val relative = candidate.relativeTo(dir).path.replace('\\', '/')
                    result[relative] = candidate.readBytes()
                }
            }
            return result
        }

        fun jarFileOf(projectPath: String): File {
            return project(projectPath).tasks.named<Jar>("jar").get().archiveFile.get().asFile
        }

        fun compileDirOf(projectPath: String): File {
            val task = project(projectPath).tasks.getByName("compileJava") as JavaCompile
            return task.destinationDirectory.get().asFile
        }

        fun resourcesDirOf(projectPath: String): File {
            val task = project(projectPath).tasks.getByName("processResources") as ProcessResources
            return task.destinationDir
        }

        fun isSpiNested(name: String, spiBases: List<String>): Boolean {
            for (base in spiBases) {
                if (name.startsWith(base) && name.length > base.length && name[base.length] == '$'
                    && name.endsWith(".class")) {
                    return true
                }
            }
            return false
        }

        val spiBases = listOf(
            "dev/fugu/api/skill/LifeSkillService",
            "dev/fugu/api/skill/BulkMiningGuard",
            "dev/fugu/api/economy/TreasuryBoostSpi",
            "dev/fugu/api/combat/CombatModeQuerySpi",
            "dev/fugu/api/combat/LifeRuneXpSpi",
        )
        val fixedSpi = listOf(
            "dev/fugu/api/skill/LifeSkillService.class",
            "dev/fugu/api/skill/LifeSkillService\$LifeJobKey.class",
            "dev/fugu/api/skill/LifeSkillService\$RewardBranch.class",
            "dev/fugu/api/skill/LifeSkillService\$ActivityRecordStatus.class",
            "dev/fugu/api/skill/LifeSkillService\$BranchState.class",
            "dev/fugu/api/skill/LifeSkillService\$CanonicalParentId.class",
            "dev/fugu/api/skill/LifeSkillService\$BranchOutcome.class",
            "dev/fugu/api/skill/LifeSkillService\$ActivityRecordResult.class",
            "dev/fugu/api/skill/LifeSkillService\$LifeProfileSnapshot.class",
            "dev/fugu/api/skill/LifeSkillService\$LifeActivityEvent.class",
            "dev/fugu/api/skill/LifeSkillService\$BackfillRequest.class",
            "dev/fugu/api/skill/BulkMiningGuard.class",
            "dev/fugu/api/skill/BulkMiningGuard\$AcquireStatus.class",
            "dev/fugu/api/skill/BulkMiningGuard\$Lease.class",
            "dev/fugu/api/skill/BulkMiningGuard\$AcquireResult.class",
            "dev/fugu/api/economy/TreasuryBoostSpi.class",
            "dev/fugu/api/economy/TreasuryBoostSpi\$BoostStatus.class",
            "dev/fugu/api/economy/TreasuryBoostSpi\$BoostContext.class",
            "dev/fugu/api/economy/TreasuryBoostSpi\$BoostResult.class",
            "dev/fugu/api/combat/CombatModeQuerySpi.class",
            "dev/fugu/api/combat/LifeRuneXpSpi.class",
        )
        val fixedLifeCore = listOf(
            "dev/fugu/life/core/LifeJobId.class",
            "dev/fugu/life/core/LifeXpCurve.class",
            "dev/fugu/life/core/LifePayoutCalculator.class",
            "dev/fugu/life/core/LifeForgeBonusTable.class",
            "dev/fugu/life/core/LifeRepairCalculator.class",
            "dev/fugu/life/core/LifeQuestDrawer.class",
            "dev/fugu/life/core/LifeWireCodec.class",
            "dev/fugu/life/core/LifeStatePageAssembler.class",
            "dev/fugu/life/core/LifeHudSyncState.class",
            "dev/fugu/life/core/LifeVfxSyncState.class",
            "dev/fugu/life/core/LifeConsentClientState.class",
        )
        val existingNested = listOf(
            "dev/fugu/core/reward/OnlineBonusCore\$PlayerState.class",
            "dev/fugu/paper/reward/DailyChallengeService\$ClaimTarget.class",
            "dev/fugu/core/difficulty/ServerDayCore\$State.class",
        )
        val forbiddenPrefixes = listOf("dev/fugu/api/", "dev/fugu/contracts/", "org/sqlite/")

        val coreApiJar = jarFileOf(":fugu-core-api")
        val lifeCoreJar = jarFileOf(":fugu-life-core")
        val lifeJar = jarFileOf(":fugu-life")
        val corePluginJar = jarFileOf(":fugu-core-plugin")

        log("verifyLifeArtifacts evidence (spec 3.8, three-stage real-byte comparison)")
        log("column1 jarRestoreLabels: NOT_RECORDED_BY_THIS_TASK (this evidence never substitutes jar labels)")
        log("column2 originMatch: stage B origins below")
        log("column3 contentCheck: stage C byte equality below")
        log("column4 cacheKinds: dependency cache vs build cache are recorded by the runner, not here")
        log("coreApiJar: ${coreApiJar.absolutePath} size=${coreApiJar.length()} sha256=${fileSha256(coreApiJar)}")
        log("lifeCoreJar: ${lifeCoreJar.absolutePath} size=${lifeCoreJar.length()} sha256=${fileSha256(lifeCoreJar)}")
        log("lifeJar: ${lifeJar.absolutePath} size=${lifeJar.length()} sha256=${fileSha256(lifeJar)}")
        log("corePluginJar: ${corePluginJar.absolutePath} size=${corePluginJar.length()} sha256=${fileSha256(corePluginJar)}")

        // ---------- Stage A: input JARs in isolation ----------
        val (coreApiNames, coreApiBytes) = readJar(coreApiJar)
        log("stageA core-api duplicateCheck: fileEntriesOnly=true directoryEntriesExcluded=true (entries ending '/')")
        val coreApiDup = duplicateNames(coreApiNames.filter { !it.endsWith("/") })
        if (coreApiDup.isNotEmpty()) {
            fail("stageA core-api", "internal duplicates: $coreApiDup")
        }
        for (required in fixedSpi) {
            val count = coreApiNames.count { it == required }
            if (count != 1) {
                fail("stageA core-api", "fixed SPI $required multiplicity=$count")
            } else {
                log("stageA core-api fixedSpi $required sha256=${sha256Hex(coreApiBytes.getValue(required))} multiplicity=1")
            }
        }
        val spiAllBytes = mutableMapOf<String, ByteArray>()
        for ((name, bytes) in coreApiBytes) {
            if (fixedSpi.contains(name) || isSpiNested(name, spiBases)) {
                spiAllBytes[name] = bytes
            }
        }
        val (lifeCoreNames, lifeCoreBytes) = readJar(lifeCoreJar)
        log("stageA life-core duplicateCheck: fileEntriesOnly=true directoryEntriesExcluded=true (entries ending '/')")
        val lifeCoreDup = duplicateNames(lifeCoreNames.filter { !it.endsWith("/") })
        if (lifeCoreDup.isNotEmpty()) {
            fail("stageA life-core", "internal duplicates: $lifeCoreDup")
        }
        val lifeCoreClassNames = lifeCoreBytes.keys.filter { it.startsWith("dev/fugu/life/core/") && it.endsWith(".class") }
        if (lifeCoreClassNames.isEmpty()) {
            fail("stageA life-core", "dev/fugu/life/core/**/*.class is empty")
        }
        for (required in fixedLifeCore) {
            val count = lifeCoreNames.count { it == required }
            if (count != 1) {
                fail("stageA life-core", "fixed core $required multiplicity=$count")
            } else {
                log("stageA life-core fixed $required sha256=${sha256Hex(lifeCoreBytes.getValue(required))} multiplicity=1")
            }
        }
        val lifeCoreAllBytes = mutableMapOf<String, ByteArray>()
        for ((name, bytes) in lifeCoreBytes) {
            if (name.endsWith(".class")) {
                lifeCoreAllBytes[name] = bytes
            }
        }
        log("stageA PASS-CHECK-DONE coreApiEntries=${coreApiNames.size} lifeCoreEntries=${lifeCoreNames.size} spiCollected=${spiAllBytes.size} lifeCoreClasses=${lifeCoreAllBytes.size}")

        // ---------- Stage B: pre-merge inputs, origin uniqueness ----------
        // Excluded from the cross-input collision check: META-INF/** and module-info.class
        // (including META-INF/versions/*/module-info.class) originating from the four
        // external runtime JARs of fugu-core-plugin; output multiplicity is checked in stage C.
        fun isStageBExcluded(name: String): Boolean {
            if (name.startsWith("META-INF/")) {
                return true
            }
            if (name == "module-info.class" || name.endsWith("/module-info.class")) {
                return true
            }
            return false
        }

        fun isRelevant(name: String): Boolean {
            if (name == "plugin.yml") {
                return true
            }
            return name.startsWith("dev/fugu/") && name.endsWith(".class")
        }

        fun collectRelevant(jarFile: File): Map<String, ByteArray> {
            val result = mutableMapOf<String, ByteArray>()
            ZipFile(jarFile).use { zip ->
                val enumeration = zip.entries()
                while (enumeration.hasMoreElements()) {
                    val entry = enumeration.nextElement()
                    if (entry.isDirectory || isStageBExcluded(entry.name) || !isRelevant(entry.name)) {
                        continue
                    }
                    if (!result.containsKey(entry.name)) {
                        result[entry.name] = zip.getInputStream(entry).readBytes()
                    }
                }
            }
            return result
        }

        fun buildOrigins(
            inputs: List<Pair<String, Map<String, ByteArray>>>,
        ): Pair<Map<String, List<String>>, Map<String, ByteArray>> {
            val origins = mutableMapOf<String, MutableList<String>>()
            val bytesByPath = mutableMapOf<String, ByteArray>()
            for ((label, entries) in inputs) {
                for ((name, bytes) in entries) {
                    val list = origins[name] ?: mutableListOf()
                    list.add(label)
                    origins[name] = list
                    if (!bytesByPath.containsKey(name)) {
                        bytesByPath[name] = bytes
                    }
                }
            }
            return Pair(origins, bytesByPath)
        }

        val lifeCompileDir = compileDirOf(":fugu-life")
        val lifeResourcesDir = resourcesDirOf(":fugu-life")
        val lifeInputs = listOf(
            Pair("fugu-life:compileJava", readDir(lifeCompileDir).filterKeys { isRelevant(it) }),
            Pair("fugu-life:processResources", readDir(lifeResourcesDir).filterKeys { isRelevant(it) }),
            Pair("fugu-life-core:jar", collectRelevant(lifeCoreJar)),
        )
        val (lifeOrigins, lifeOriginBytes) = buildOrigins(lifeInputs)
        for ((name, labels) in lifeOrigins) {
            if (labels.size > 1) {
                fail("stageB fugu-life", "pre-merge duplicate $name origins=$labels")
            }
        }
        val lifePluginOrigins = lifeOrigins["plugin.yml"] ?: mutableListOf()
        if (lifePluginOrigins.size != 1 || lifePluginOrigins[0] != "fugu-life:processResources") {
            fail("stageB fugu-life", "plugin.yml origins=$lifePluginOrigins")
        } else {
            log("stageB fugu-life plugin.yml origin=fugu-life:processResources sha256=${sha256Hex(lifeOriginBytes.getValue("plugin.yml"))} multiplicity=1")
        }

        val coreCompileDir = compileDirOf(":fugu-core-plugin")
        val coreResourcesDir = resourcesDirOf(":fugu-core-plugin")
        val coreRuntimeJars = project(":fugu-core-plugin").configurations.getByName("runtimeClasspath").resolve()
            .filter { it.name.endsWith(".jar") }.sortedBy { it.name }
        val coreInputs = mutableListOf(
            Pair("fugu-core-plugin:compileJava", readDir(coreCompileDir).filterKeys { isRelevant(it) }),
            Pair("fugu-core-plugin:processResources", readDir(coreResourcesDir).filterKeys { isRelevant(it) }),
        )
        for (jarFile in coreRuntimeJars) {
            coreInputs.add(Pair("runtime:${jarFile.name}", collectRelevant(jarFile)))
        }
        val (coreOrigins, coreOriginBytes) = buildOrigins(coreInputs)
        for ((name, labels) in coreOrigins) {
            if (labels.size > 1) {
                fail("stageB fugu-core-plugin", "pre-merge duplicate $name origins=$labels")
            }
        }
        val corePluginOrigins = coreOrigins["plugin.yml"] ?: mutableListOf()
        if (corePluginOrigins.size != 1 || corePluginOrigins[0] != "fugu-core-plugin:processResources") {
            fail("stageB fugu-core-plugin", "plugin.yml origins=$corePluginOrigins")
        } else {
            log("stageB fugu-core-plugin plugin.yml origin=fugu-core-plugin:processResources sha256=${sha256Hex(coreOriginBytes.getValue("plugin.yml"))} multiplicity=1")
        }
        for (required in existingNested) {
            val labels = coreOrigins[required]
            if (labels == null || labels.size != 1) {
                fail("stageB fugu-core-plugin", "existing nested $required origins=$labels")
            } else {
                log("stageB fugu-core-plugin existingNested $required origin=${labels[0]} sha256=${sha256Hex(coreOriginBytes.getValue(required))} multiplicity=1")
            }
        }
        log("stageB PASS-CHECK-DONE lifeRelevant=${lifeOrigins.size} coreRelevant=${coreOrigins.size} coreRuntimeJars=${coreRuntimeJars.size}")

        // ---------- Stage C: output JARs, real-byte equality ----------
        val (lifeJarNames, lifeJarBytes) = readJar(lifeJar)
        val lifeJarDirectoryEntries = lifeJarNames.count { it.endsWith("/") }
        log("stageC fugu-life duplicateCheck: fileEntriesOnly=true directoryEntriesExcluded=$lifeJarDirectoryEntries (entries ending '/') fileEntries=${lifeJarNames.size - lifeJarDirectoryEntries} multiplicityCheckedOnFileEntriesOnly=true")
        val lifeJarDup = duplicateNames(lifeJarNames.filter { !it.endsWith("/") })
        if (lifeJarDup.isNotEmpty()) {
            fail("stageC fugu-life", "output duplicates: $lifeJarDup")
        }
        for (name in lifeCoreAllBytes.keys.sorted()) {
            val expected = lifeCoreAllBytes.getValue(name)
            val count = lifeJarNames.count { it == name }
            val actual = lifeJarBytes[name]
            val origin = lifeOrigins[name]?.joinToString(",") ?: "fugu-life-core:jar"
            if (count != 1 || actual == null || !Arrays.equals(expected, actual)
                || sha256Hex(expected) != sha256Hex(actual)) {
                fail("stageC fugu-life", "life-core bytes mismatch $name origin=$origin multiplicity=$count")
            } else {
                log("stageC fugu-life life-core $name origin=$origin sha256=${sha256Hex(actual)} multiplicity=1")
            }
        }
        log("stageC fugu-life life-core classes checked=${lifeCoreAllBytes.size}")
        val lifeJarPlugin = lifeJarBytes["plugin.yml"]
        val lifeExpectedPlugin = lifeOriginBytes["plugin.yml"]
        val lifePluginCount = lifeJarNames.count { it == "plugin.yml" }
        if (lifePluginCount != 1 || lifeJarPlugin == null || lifeExpectedPlugin == null
            || !Arrays.equals(lifeExpectedPlugin, lifeJarPlugin)) {
            fail("stageC fugu-life", "plugin.yml bytes mismatch multiplicity=$lifePluginCount")
        } else {
            log("stageC fugu-life plugin.yml sha256=${sha256Hex(lifeJarPlugin)} multiplicity=1")
        }
        for (prefix in forbiddenPrefixes) {
            val count = lifeJarNames.count { it.startsWith(prefix) }
            if (count != 0) {
                fail("stageC fugu-life", "forbidden prefix $prefix count=$count")
            } else {
                log("stageC fugu-life forbiddenPrefix $prefix count=0")
            }
        }

        val (coreJarNames, coreJarBytes) = readJar(corePluginJar)
        val coreJarDirectoryEntries = coreJarNames.count { it.endsWith("/") }
        log("stageC fugu-core-plugin duplicateCheck: fileEntriesOnly=true directoryEntriesExcluded=$coreJarDirectoryEntries (entries ending '/') fileEntries=${coreJarNames.size - coreJarDirectoryEntries} multiplicityCheckedOnFileEntriesOnly=true")
        val coreJarDup = duplicateNames(coreJarNames.filter { !it.endsWith("/") })
        if (coreJarDup.isNotEmpty()) {
            fail("stageC fugu-core-plugin", "output duplicates: $coreJarDup")
        }
        for ((name, expected) in spiAllBytes) {
            val count = coreJarNames.count { it == name }
            val actual = coreJarBytes[name]
            if (count != 1 || actual == null || !Arrays.equals(expected, actual)
                || sha256Hex(expected) != sha256Hex(actual)) {
                fail("stageC fugu-core-plugin", "SPI bytes mismatch $name multiplicity=$count")
            }
        }
        log("stageC fugu-core-plugin SPI classes checked=${spiAllBytes.size}")
        for (required in existingNested) {
            val count = coreJarNames.count { it == required }
            val actual = coreJarBytes[required]
            val expected = coreOriginBytes[required]
            if (count != 1 || actual == null || expected == null || !Arrays.equals(expected, actual)) {
                fail("stageC fugu-core-plugin", "existing nested bytes mismatch $required multiplicity=$count")
            } else {
                log("stageC fugu-core-plugin existingNested $required sha256=${sha256Hex(actual)} multiplicity=1")
            }
        }
        val coreJarPlugin = coreJarBytes["plugin.yml"]
        val coreExpectedPlugin = coreOriginBytes["plugin.yml"]
        val corePluginCount = coreJarNames.count { it == "plugin.yml" }
        if (corePluginCount != 1 || coreJarPlugin == null || coreExpectedPlugin == null
            || !Arrays.equals(coreExpectedPlugin, coreJarPlugin)) {
            fail("stageC fugu-core-plugin", "plugin.yml bytes mismatch multiplicity=$corePluginCount")
        } else {
            log("stageC fugu-core-plugin plugin.yml sha256=${sha256Hex(coreJarPlugin)} multiplicity=1")
        }
        val stageBContracts = mutableMapOf<String, ByteArray>()
        for ((name, bytes) in coreOriginBytes) {
            if (name.startsWith("dev/fugu/contracts/") && name.endsWith(".class")) {
                stageBContracts[name] = bytes
            }
        }
        val stageCContracts = mutableMapOf<String, ByteArray>()
        for ((name, bytes) in coreJarBytes) {
            if (name.startsWith("dev/fugu/contracts/") && name.endsWith(".class")) {
                stageCContracts[name] = bytes
            }
        }
        val stageBContractNames = stageBContracts.keys.sorted()
        val stageCContractNames = stageCContracts.keys.sorted()
        if (stageBContractNames != stageCContractNames) {
            fail("stageC fugu-core-plugin", "contracts paths mismatch stageB=$stageBContractNames stageC=$stageCContractNames")
        }
        for (name in stageBContractNames) {
            val count = coreJarNames.count { it == name }
            val expected = stageBContracts.getValue(name)
            val actual = stageCContracts[name]
            val origin = coreOrigins[name]?.joinToString(",") ?: "unknown"
            if (count != 1 || actual == null || !Arrays.equals(expected, actual)
                || sha256Hex(expected) != sha256Hex(actual)) {
                fail("stageC fugu-core-plugin", "contracts bytes mismatch $name origin=$origin multiplicity=$count")
            } else {
                log("stageC fugu-core-plugin contracts $name origin=$origin sha256=${sha256Hex(actual)} multiplicity=1")
            }
        }
        log("stageC fugu-core-plugin contracts classes checked=${stageBContracts.size}")
        log("stageC PASS-CHECK-DONE lifeEntries=${lifeJarNames.size} coreEntries=${coreJarNames.size}")

        val reportFile = verifyReportFile.get().asFile
        reportFile.parentFile.mkdirs()
        val verdict = if (failures.isEmpty()) "PASS" else "FAIL"
        log("verdict: $verdict failures=${failures.size}")
        reportFile.writeText(evidence.joinToString("\n") + "\n", Charsets.UTF_8)
        if (failures.isNotEmpty()) {
            throw org.gradle.api.GradleException("verifyLifeArtifacts FAILED (${failures.size}): $failures")
        }
    }
}

tasks.named("check") {
    dependsOn(verifyLifeArtifacts)
}
