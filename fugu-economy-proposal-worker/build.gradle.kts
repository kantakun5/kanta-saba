plugins {
    `java-library`
    application
}

version = "0.1.0-S11"

dependencies {
    implementation(project(":fugu-proposal-contract"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("dev.fugu.proposal.worker.EconomyProposalWorkerMain")
}

tasks.jar {
    archiveBaseName.set("FuguEconomyProposalWorker")
    archiveVersion.set("0.1.0-S11")
    manifest {
        attributes["Main-Class"] = "dev.fugu.proposal.worker.EconomyProposalWorkerMain"
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(project(":fugu-proposal-contract").sourceSets.main.get().output)
}

tasks.test {
    useJUnitPlatform()
}
