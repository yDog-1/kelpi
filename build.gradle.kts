buildscript {
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
    }
}

plugins {
    id("com.android.application") version "9.2.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    id("org.jlleitschuh.gradle.ktlint") version "15.0.1"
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
