pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android(\\..*)?")
                includeGroupByRegex("com\\.google(\\..*)?")
                includeGroupByRegex("androidx(\\..*)?")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

val watchSdkRepo =
    providers.gradleProperty("kelpiWatchSdkRepo").orNull?.let { path ->
        check(providers.gradleProperty("kelpiJvmOnly").orNull == "true") {
            "-PkelpiWatchSdkRepo requires -PkelpiJvmOnly=true. Release builds cannot use the source SDK."
        }
        java.io.File(path).also { repo ->
            check(repo.isAbsolute && repo.isDirectory) {
                "-PkelpiWatchSdkRepo must point to the absolute path of the local SDK publication directory."
            }
        }
    }

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android(\\..*)?")
                includeGroupByRegex("com\\.google(\\..*)?")
                includeGroupByRegex("androidx(\\..*)?")
            }
        }
        mavenCentral()
        if (watchSdkRepo != null) {
            exclusiveContent {
                forRepository { maven { url = uri(watchSdkRepo) } }
                filter { includeGroup("jp.ydog.herdr-kt") }
            }
        }
    }
}

rootProject.name = "Kelpi"
include(":app")
