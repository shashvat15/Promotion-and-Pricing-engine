package com.aptos.promo;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * The pricing core must stay a pure function: no framework, no database, no clock, no I/O,
 * no randomness, no hash-ordered collections. If any of these creep in, replay and the
 * 1,000-run determinism guarantee could silently break, so the build fails instead.
 */
class ArchitectureTest {

    private static final JavaClasses MAIN = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.aptos.promo");

    @Test
    void pricingCoreDoesNotDependOnFrameworksDatabasesOrIo() {
        noClasses().that().resideInAPackage("com.aptos.promo.pricing..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework..", "java.sql..", "javax.sql..", "jakarta..",
                        "java.net..", "java.nio.file..", "java.io..")
                .check(MAIN);
    }

    @Test
    void pricingCoreNeverReadsAClockOrRandomness() {
        noClasses().that().resideInAPackage("com.aptos.promo.pricing..")
                .should().dependOnClassesThat().haveFullyQualifiedName("java.time.Clock")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.util.Random")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.util.concurrent.ThreadLocalRandom")
                .orShould().callMethodWhere(com.tngtech.archunit.core.domain.JavaCall.Predicates.target(
                        com.tngtech.archunit.base.DescribedPredicate.describe("a now() method or System time",
                                t -> t.getName().equals("now")
                                        || t.getName().equals("currentTimeMillis")
                                        || t.getName().equals("nanoTime"))))
                .check(MAIN);
    }

    @Test
    void pricingCoreUsesNoHashOrderedCollections() {
        noClasses().that().resideInAPackage("com.aptos.promo.pricing..")
                .should().dependOnClassesThat().haveFullyQualifiedName("java.util.HashMap")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.util.HashSet")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.util.LinkedHashMap")
                .check(MAIN);
    }

    @Test
    void pricingModelAndMoneyDependOnNothingElseInTheApp() {
        noClasses().that().resideInAnyPackage("com.aptos.promo.pricing.model..", "com.aptos.promo.pricing.money..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.aptos.promo.pricing.compile..", "com.aptos.promo.pricing.solve..",
                        "com.aptos.promo.pricing.trace..", "com.aptos.promo.pricing.core..")
                .check(MAIN);
    }
}
