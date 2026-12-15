buildscript {
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
    }
}

plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21" apply false
    id("org.jlleitschuh.gradle.ktlint") version "13.1.0"
}

allprojects {
    dependencyLocking {
        lockAllConfigurations()
        // This metadata-only alias can disappear from Android's runtime graph when locks are applied.
        // The actual kotlin-stdlib dependency is still locked.
        ignoredDependencies.add("org.jetbrains.kotlin:kotlin-stdlib-common")
    }
}

ktlint {
    version.set("1.7.1")
}
