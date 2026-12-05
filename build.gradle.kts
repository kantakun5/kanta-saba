import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.Locale

plugins {
    base
}

fun isNonEmptyDirectory(dir: File): Boolean =
    dir.isDirectory && (dir.listFiles()?.isNotEmpty() == true)

fun resolveWorktreeMainRepo(dotGit: File, projectDir: File): File? {
    if (!dotGit.isFile) return null
    val gitDirLine = dotGit.readLines(StandardCharsets.UTF_8)
        .firstOrNull { it.trimStart().startsWith("gitdir:") } ?: return null
    val rawGitDir = gitDirLine.substringAfter("gitdir:").trim()
    if (rawGitDir.isEmpty()) return null
    val gitDir = File(rawGitDir).let {
        if (it.isAbsolute) it else File(projectDir, rawGitDir)
    }.toPath().normalize().toFile()

    val commonDirFile = File(gitDir, "commondir")
    if (commonDirFile.isFile) {
        val rawCommonDir = commonDirFile.readText(StandardCharsets.UTF_8).trim()
        if (rawCommonDir.isNotEmpty()) {
            val commonDir = File(rawCommonDir).let {
                if (it.isAbsolute) it else File(gitDir, rawCommonDir)
            }.toPath().normalize().toFile()
            return if (commonDir.name == ".git") commonDir.parentFile else commonDir
        }
    }

    val parent2 = gitDir.parentFile?.parentFile
    return if (parent2?.name == ".git") parent2.parentFile else parent2
}

fun resolveFuguArtifactsDir(): File {
    val envDir = System.getenv("FUGU_ARTIFACTS_DIR")?.trim()
    if (!envDir.isNullOrEmpty()) {
        val candidate = File(envDir).let { if (it.isAbsolute) it else File(rootProject.projectDir, envDir) }
        if (candidate.isDirectory) {
            return candidate
        }
    }

    val localDir = File(rootProject.projectDir, "distribution/artifacts")
    if (isNonEmptyDirectory(localDir)) {
        return localDir
    }

    val mainRepo = resolveWorktreeMainRepo(File(rootProject.projectDir, ".git"), rootProject.projectDir)
    if (mainRepo != null) {
        val mainArtifacts = File(mainRepo, "distribution/artifacts")
        if (isNonEmptyDirectory(mainArtifacts)) {
            return mainArtifacts
        }
    }

    val fuguWorkArtifacts = File("C:/fugu-work/distribution/artifacts")
    if (isNonEmptyDirectory(fuguWorkArtifacts)) {
        return fuguWorkArtifacts
    }

    return localDir
}

val fuguArtifactsDir: File = resolveFuguArtifactsDir()
rootProject.extra["fuguArtifactsDir"] = fuguArtifactsDir

val fuguLocalAppData = (System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
    ?: "C:/Users/12100f/AppData/Local")
    .trim()
    .replace('\\', '/')
    .trimEnd('/')

val fuguEnvBuildRoot = System.getenv("FUGU_BUILD_ROOT")?.trim()
val fuguEnvBuildLegacy = System.getenv("FUGU_BUILD_LEGACY")?.trim()

val fuguBuildRoot: String = when {
    !fuguEnvBuildRoot.isNullOrEmpty() -> {
        val normalized = Paths.get(fuguEnvBuildRoot).toAbsolutePath().normalize().toString().replace('\\', '/')
        if (normalized.length > 3) normalized.trimEnd('/') else normalized
    }
    fuguEnvBuildLegacy == "1" -> "$fuguLocalAppData/Temp/fugu-build"
    else -> {
        val realPath = try {
            rootProject.projectDir.toPath().toRealPath()
        } catch (_: Exception) {
            rootProject.projectDir.toPath().toAbsolutePath().normalize()
        }
        val normalizedReal = realPath.toString().replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalizedReal.toByteArray(StandardCharsets.UTF_8))
        val hash8 = digest.joinToString("") { "%02x".format(it) }.substring(0, 8)
        val leaf = normalizedReal.substringAfterLast('/')
        val rawSlug = leaf.replace(Regex("[^a-zA-Z0-9_-]"), "")
        val slug = (if (rawSlug.isEmpty()) "root" else rawSlug).take(24)
        "$fuguLocalAppData/Temp/fugu-build/$slug-$hash8"
    }
}

allprojects {
    group = "dev.fugu"
    version = "0.1.0-S0"
}

subprojects {
    // Keep build outputs on an ASCII path isolated per worktree so Windows test workers
    // and concurrent sessions never collide.
    layout.buildDirectory.set(file("$fuguBuildRoot/${project.name}"))

    plugins.withId("java") {
        extensions.configure<JavaPluginExtension>("java") {
            toolchain {
                languageVersion.set(JavaLanguageVersion.of(25))
            }
        }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(25)
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        jvmArgs("-Dfile.encoding=UTF-8")
    }

    tasks.withType<Jar>().configureEach {
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }
}

tasks.register("printModules") {
    doLast {
        subprojects.forEach { println(it.name) }
    }
}

tasks.register("printBuildRoot") {
    doLast {
        println(fuguBuildRoot)
    }
}
