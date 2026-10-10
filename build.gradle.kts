plugins {
    base
}

allprojects {
    group = "dev.fugu"
    version = "0.1.0-S0"
}

subprojects {
    // Keep build outputs on an ASCII path so Windows test workers can load classes
    // when the project directory contains non-ASCII characters.
    layout.buildDirectory.set(file("C:/Users/12100f/AppData/Local/Temp/fugu-build/${project.name}"))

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
