pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository { maven { url = uri(providers.gradleProperty("probeRepository").get()) } }
            filter { includeGroup("jp.ydog.herdr-kt") }
        }
        google(); mavenCentral()
    }
}
rootProject.name = "kelpi-a01-probe"
