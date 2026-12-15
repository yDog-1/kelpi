pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository { maven { url = uri(providers.gradleProperty("probeRepository").get()) } }
            filter { includeGroup("jp.ydog.herdr-kt") }
        }
        mavenCentral()
    }
}
rootProject.name = "kelpi-k01-probe"
