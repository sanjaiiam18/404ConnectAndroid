pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "404-connect-android"

include(":app")
include(":core:common")
include(":core:protocol")
include(":core:security")
include(":core:database")
include(":core:network")
include(":service:connection")
include(":service:synchronization")
include(":feature:onboarding")
include(":feature:discovery")
include(":feature:pairing")
include(":feature:dashboard")
include(":feature:clipboard")
include(":feature:notifications")
include(":feature:filetransfer")
include(":feature:settings")
