package dev.fugu.harness;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

/**
 * Architecture placeholder: bridge packages must not import SQLite driver/packages.
 * Imports only packages present on this module's classpath (companion/vault/rewards).
 */
class BridgeNoSqliteImportTest {
    @Test
    void bridgesDoNotDependOnSqlitePackages() {
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(
                        "dev.fugu.companion",
                        "dev.fugu.vault",
                        "dev.fugu.rewards",
                        "dev.fugu.harness",
                        "dev.fugu.trade",
                        "dev.fugu.auction");

        ArchRule rule = noClasses()
                .that()
                .resideInAnyPackage(
                        "dev.fugu.companion..",
                        "dev.fugu.vault..",
                        "dev.fugu.rewards..",
                        "dev.fugu.harness..",
                        "dev.fugu.trade..",
                        "dev.fugu.auction..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("org.sqlite..", "org.xerial.sqlite..");

        rule.check(classes);
    }
}
