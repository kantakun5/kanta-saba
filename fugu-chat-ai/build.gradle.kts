plugins {
    `java-library`
}

version = "0.1.0-CHATAI"

dependencies {
    compileOnly(libs.paper.api)
    compileOnly(libs.sqlite.jdbc)
    compileOnly(project(":fugu-core-api"))

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.paper.api)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(project(":fugu-core-api"))
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.jar {
    archiveBaseName.set("FuguChatAi")
    archiveVersion.set(version.toString())
}

tasks.processResources {
    val props = mapOf("version" to version.toString())
    inputs.properties(props)
    filesMatching("plugin.yml") {
        expand(props)
    }

    val docsDir = rootProject.file("docs/player")
    val docsMissing = !docsDir.isDirectory ||
        docsDir.listFiles { file -> file.isFile && file.extension.equals("md", ignoreCase = true) }
            ?.isEmpty() != false
    if (docsMissing) {
        throw GradleException(
            "docs/player/*.md not found; L4 player knowledge documents must exist before processResources"
        )
    }
    inputs.dir(docsDir)
    from(docsDir) {
        include("*.md")
        into("knowledge")
    }
}

tasks.test {
    useJUnitPlatform()
}
