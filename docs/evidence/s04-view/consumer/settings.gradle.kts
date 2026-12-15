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
        exclusiveContent {
            forRepository { maven { url = uri(providers.gradleProperty("sdkRepository").get()) } }
            filter { includeGroup("jp.ydog.herdr-kt") }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "s04-view"
