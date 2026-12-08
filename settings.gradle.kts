rootProject.name = "ledgerline"

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
    }
}

include("ledger-domain")
include("ledger-service")
include("contracts")
include("fx-service")
include("payments-service")
include("reconciler")
