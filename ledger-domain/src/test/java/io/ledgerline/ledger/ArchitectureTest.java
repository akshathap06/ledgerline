package io.ledgerline.ledger;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Hexagonal architecture, enforced by the build: the domain knows nothing about the application
 * layer or adapters, and neither the domain nor the application layer may touch a framework,
 * JDBC or a network library. Breaking these rules fails CI.
 */
@AnalyzeClasses(packages = "io.ledgerline.ledger", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule layers = layeredArchitecture()
            .consideringOnlyDependenciesInLayers()
            .layer("Domain").definedBy("io.ledgerline.ledger.domain..")
            .layer("Application").definedBy("io.ledgerline.ledger.application..")
            .layer("Adapters").definedBy("io.ledgerline.ledger.adapter..")
            .whereLayer("Adapters").mayNotBeAccessedByAnyLayer()
            .whereLayer("Application").mayOnlyBeAccessedByLayers("Adapters")
            .whereLayer("Domain").mayOnlyBeAccessedByLayers("Application", "Adapters");

    @ArchTest
    static final ArchRule coreIsFrameworkFree = noClasses()
            .that().resideInAnyPackage("io.ledgerline.ledger.domain..", "io.ledgerline.ledger.application..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "org.springframework..", "jakarta..", "java.sql..", "javax.sql..", "java.net.http..", "org.apache.kafka..");
}
