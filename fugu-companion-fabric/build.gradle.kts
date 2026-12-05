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
            runDirectory.set(layout.projectDirectory.dir("run-bot"))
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
