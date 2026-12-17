import org.gradle.api.tasks.bundling.Jar

plugins {
    `java-library`
}

version = "0.1.0-COOKING"

evaluationDependsOn(":fugu-fishing-core")

dependencies {
    implementation(project(":fugu-fishing-core"))
    compileOnly(project(":fugu-contracts"))
    compileOnly(project(":fugu-core-api"))
    compileOnly(libs.paper.api)
    compileOnly(libs.sqlite.jdbc)

    testImplementation(project(":fugu-fishing-core"))
    testImplementation(project(":fugu-contracts"))
    testImplementation(project(":fugu-core-api"))
    testImplementation(libs.paper.api)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguCooking")
    archiveVersion.set("0.1.0-COOKING")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn(":fugu-fishing-core:jar")
    from({
        zipTree(project(":fugu-fishing-core").tasks.named<Jar>("jar").get().archiveFile.get().asFile)
    })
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
