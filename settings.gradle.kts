pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                // Hard guard: no Play Services / Firebase can ever resolve.
                excludeGroupByRegex("com\\.google\\.android\\.gms.*")
                excludeGroupByRegex("com\\.google\\.firebase.*")
            }
        }
        mavenCentral {
            content {
                excludeGroupByRegex("com\\.google\\.android\\.gms.*")
                excludeGroupByRegex("com\\.google\\.firebase.*")
            }
        }
    }
}

rootProject.name = "Quesel"
include(":core", ":app")
// The phone OCR benchmark is a development tool that is not part of every checkout.
if (file("tools/ocrbench").isDirectory) {
    include(":ocrbench")
    project(":ocrbench").projectDir = file("tools/ocrbench")
}
