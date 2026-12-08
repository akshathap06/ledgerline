package io.ledgerline.payments;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** The saga is pure Java: no Spring, JDBC, HTTP or gRPC types may leak into it. */
@AnalyzeClasses(packages = "io.ledgerline.payments", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule sagaIsFrameworkFree = noClasses()
            .that().resideInAPackage("io.ledgerline.payments.saga..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "org.springframework..", "java.sql..", "javax.sql..", "io.grpc..", "java.net.http..",
                    "io.ledgerline.payments.adapter..", "io.ledgerline.payments.config..");

    @ArchTest
    static final ArchRule adaptersDoNotDependOnEachOther = noClasses()
            .that().resideInAPackage("io.ledgerline.payments.adapter.ledger..")
            .should().dependOnClassesThat().resideInAnyPackage("io.ledgerline.payments.adapter.fx..", "io.ledgerline.payments.adapter.postgres..");
}
