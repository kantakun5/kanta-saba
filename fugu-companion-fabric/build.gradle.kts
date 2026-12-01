plugins {
    id("net.fabricmc.fabric-loom") version "1.17.19"
}

version = "0.1.6-S9"
group = "dev.fugu"

base {
    archivesName.set("FuguCompanion")
}

loom {
    splitEnvironmentSourceSets()
    mods {
        create("fugu-companion") {
            sourceSet("main")
            sourceSet("client")
        }
    }
}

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
