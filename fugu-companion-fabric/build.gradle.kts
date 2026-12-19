plugins {
    id("net.fabricmc.fabric-loom") version "1.17.19"
}

version = "0.1.6-S9"
group = "dev.fugu"

base {
    archivesName.set("FuguCompanion")
}

val clientBot = sourceSets.create("clientBot")

val fuguBotScenario = providers.gradleProperty("fuguBotScenario").orElse("")
val fuguBotOut = providers.gradleProperty("fuguBotOut").orElse("")
val fuguBotHost = providers.gradleProperty("fuguBotHost").orElse("127.0.0.1")
val fuguBotPort = providers.gradleProperty("fuguBotPort").orElse("1123")
val fuguBotUser = providers.gradleProperty("fuguBotUser").orElse("fugubot1")
val fuguBotRunDir = providers.gradleProperty("fuguBotRunDir").orElse("run-bot")

loom {
    splitEnvironmentSourceSets()
    mods {
        create("fugu-companion") {
            sourceSet("main")
            sourceSet("client")
        }
        create("fugu-client-bot") {
            sourceSet(clientBot)
        }
    }
    runs {
        create("clientBot") {
            client()
            displayName.set("Minecraft Client Bot")
            sourceSet.set(clientBot.name)
            val runDirName = fuguBotRunDir.get().trim().ifEmpty { "run-bot" }
            runDirectory.set(layout.projectDirectory.dir(runDirName))
            generateRunConfig.set(false)
            val host = fuguBotHost.get().trim()
            val port = fuguBotPort.get().trim()
            val user = fuguBotUser.get().trim().ifEmpty { "fugubot1" }
            jvmArguments.addAll(
                "-Dfugu.bot.scenario=${fuguBotScenario.get()}",
                "-Dfugu.bot.out=${fuguBotOut.get()}",
                "-Dfugu.bot.host=$host",
                "-Dfugu.bot.port=$port",
                "-Dfugu.bot.user=$user",
            )
            programArguments.addAll("--username", user)
            if (host.isNotEmpty() && port.isNotEmpty()) {
                programArguments.addAll("--quickPlayMultiplayer", "$host:$port")
            }
        }
    }
}

val mainSourceSet = sourceSets.getByName("main")
val clientSourceSet = sourceSets.getByName("client")
clientBot.compileClasspath +=
    mainSourceSet.output +
        clientSourceSet.output +
        configurations.getByName("clientCompileClasspath")
clientBot.runtimeClasspath +=
    mainSourceSet.output +
        clientSourceSet.output +
        configurations.getByName("clientRuntimeClasspath")

dependencies {
    minecraft("com.mojang:minecraft:26.2")
    implementation("net.fabricmc:fabric-loader:0.19.3")
    implementation("net.fabricmc.fabric-api:fabric-api:0.156.0+26.2")

    implementation(project(":fugu-companion-client"))
    include(project(":fugu-companion-client"))
    include(project(":fugu-companion-bridge"))
    include(project(":fugu-contracts"))
    implementation(project(":fugu-jukebox-core"))
    include(project(":fugu-jukebox-core"))
    implementation(project(":fugu-map-core"))
    include(project(":fugu-map-core"))
    implementation(project(":fugu-life-core"))
    include(project(":fugu-life-core"))
    implementation(project(":fugu-tv-core"))
    include(project(":fugu-tv-core"))
    implementation("io.github.jaredmdobson:concentus:1.0.2")
    include("io.github.jaredmdobson:concentus:1.0.2")

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.processResources {
    val ver = project.version.toString()
    inputs.property("version", ver)
    filesMatching("fabric.mod.json") {
        expand("version" to ver)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(25)
}

java {
    withSourcesJar()
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

tasks.named<Jar>("jar") {
    archiveBaseName.set("FuguCompanion")
}

val runClientBotTask = tasks.named<JavaExec>("runClientBot")
val clientBotRunConfig = loom.runs.named("clientBot")

val writeClientBotLaunchSpec by tasks.registering {
    group = "fabric"
    description = "Writes common JVM args, classpath, mainClass, and MC args for running clientBot directly via java @argfile."
    dependsOn("compileClientBotJava", "processClientBotResources", "clientBotClasses", "configureClientLaunch")
    inputs.files(clientBot.runtimeClasspath)

    val specOutFile = layout.buildDirectory.file("clientbot-launch-spec.json")
    val argOutFile = layout.buildDirectory.file("clientbot-launch-spec.argfile")
    outputs.files(specOutFile, argOutFile)

    doLast {
        val runTask = runClientBotTask.get()
        val runCfg = clientBotRunConfig.get()
        val mainClassName = runTask.mainClass.orNull ?: runCfg.mainClass.get()

        val classpathPaths = runTask.classpath.files
            .map { it.absolutePath }
            .distinct()

        val rawJvmArgs = buildList {
            addAll(runCfg.jvmArguments.get())
            runCfg.systemProperties.get().forEach { (k, v) -> add("-D$k=$v") }
            addAll(runTask.jvmArgs.orEmpty())
            runTask.systemProperties.forEach { (k, v) -> add("-D$k=$v") }
        }
        val commonJvmArgs = mutableListOf<String>()
        var skipNextJvm = false
        for (arg in rawJvmArgs) {
            if (skipNextJvm) {
                skipNextJvm = false
                continue
            }
            if (arg == "-cp" || arg == "-classpath") {
                skipNextJvm = true
                continue
            }
            if (arg.startsWith("@") || arg.startsWith("-Dfugu.bot.")) {
                continue
            }
            commonJvmArgs.add(arg)
        }

        val rawProgramArgs = buildList {
            addAll(runCfg.programArguments.get())
            addAll(runTask.args.orEmpty())
        }
        val commonArgs = mutableListOf<String>()
        var i = 0
        while (i < rawProgramArgs.size) {
            val arg = rawProgramArgs[i]
            if (arg == "--username" || arg == "--quickPlayMultiplayer") {
                i += 2
                continue
            }
            if (arg.startsWith("--username=") || arg.startsWith("--quickPlayMultiplayer=")) {
                i += 1
                continue
            }
            commonArgs.add(arg)
            i += 1
        }

        val envMap = linkedMapOf<String, String>()
        runCfg.environmentVars.get().forEach { (k, v) -> envMap[k] = v.toString() }

        val specFile = specOutFile.get().asFile
        val argFile = argOutFile.get().asFile
        specFile.parentFile.mkdirs()

        fun quoteArgFileToken(token: String): String {
            val needsQuote = token.isEmpty() || token.any { ch ->
                ch.isWhitespace() || ch == '#' || ch == '\'' || ch == '"' || ch == '\\'
            }
            if (!needsQuote) return token
            val escaped = buildString(token.length + 8) {
                append('"')
                for (ch in token) {
                    when (ch) {
                        '\\' -> append("\\\\")
                        '"' -> append("\\\"")
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        '\t' -> append("\\t")
                        else -> append(ch)
                    }
                }
                append('"')
            }
            return escaped
        }

        val argFileLines = buildList {
            commonJvmArgs.forEach { add(quoteArgFileToken(it)) }
            add("-cp")
            add(quoteArgFileToken(classpathPaths.joinToString(File.pathSeparator)))
            add(quoteArgFileToken(mainClassName))
            commonArgs.forEach { add(quoteArgFileToken(it)) }
        }
        argFile.writeText(argFileLines.joinToString("\n", postfix = "\n"), Charsets.UTF_8)

        val specPayload = linkedMapOf<String, Any>(
            "mainClass" to mainClassName,
            "classpath" to classpathPaths,
            "jvmArgs" to commonJvmArgs,
            "args" to commonArgs,
            "environment" to envMap,
            "argFile" to argFile.absolutePath,
        )
        val jsonText = groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(specPayload)) + "\n"
        specFile.writeText(jsonText, Charsets.UTF_8)
        logger.lifecycle("CLIENTBOT_LAUNCH_SPEC={}", specFile.absolutePath)
    }
}
