plugins {
    `java-library`
    `java-test-fixtures`
}

description = "Framework-free ledger core: domain model, use cases, ports and the in-memory reference adapter."

dependencies {
    // The shared adapter contract is published as test fixtures so the Postgres adapter runs it too.
    testFixturesApi(platform(libs.junit.bom))
    testFixturesApi(libs.junit.jupiter.api)
    testFixturesApi(libs.assertj)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.jqwik)
    testImplementation(libs.archunit.junit5)
    testRuntimeOnly(libs.junit.platform.launcher)
}
