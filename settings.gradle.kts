pluginManagement { includeBuild("build-logic") }

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
        // The nightly build against the kernel's main: the kernel built from a checkout, published to a folder
        // (-Peolent.repository=<folder>); only a project that names the folder looks there.
        providers.gradleProperty("eolent.repository").orNull?.let { maven { url = uri(it) } }
    }
}

rootProject.name = "eolent-payments-kotlin"

include(":payments:eolent-payments-domain")
include(":payments:eolent-payments-contracts")
include(":payments:eolent-payments-application")
include(":payments:eolent-payments-infrastructure")
include(":payments:eolent-payments-api")
include(":payments:eolent-payments")
include(":payments:eolent-payments-load")
