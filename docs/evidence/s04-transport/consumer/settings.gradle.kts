pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository { maven { url = uri(providers.gradleProperty("sdkRepository").get()) } }
            filter { includeGroup("jp.ydog.herdr-kt") }
        }
        mavenCentral()
    }
}
rootProject.name = "s04-attach-probe"
