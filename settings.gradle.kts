pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
            // Resolve Foojay's marker and implementation before contacting Maven Central.
            gradlePluginPortal {
                name = "FoojayPluginPortal"
                content {
                    includeGroup("org.gradle.toolchains.foojay-resolver-convention")
                    includeGroup("org.gradle.toolchains")
                }
            }
            // A 429 can stop resolution before Gradle tries the next repository.
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
    }
}

rootProject.name = "SilverBP"
include(":app")
include(":sync")
include(":cli")
project(":cli").projectDir = file("tools/cli")
