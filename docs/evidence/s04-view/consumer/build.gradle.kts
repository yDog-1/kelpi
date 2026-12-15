plugins {
    id("com.android.application") version "9.2.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
}

android {
    namespace = "jp.ydog.kelpi.s04view"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = namespace
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters.add("x86_64") }
    }

    buildFeatures { compose = true }
    packaging { jniLibs.keepDebugSymbols.add("**/*.so") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

val renderer = providers.gradleProperty("terminalAar")
dependencies {
    implementation(files(renderer))
    implementation("jp.ydog.herdr-kt:herdr-kt:0.1.0-SNAPSHOT")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation(platform("androidx.compose:compose-bom:2026.05.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("com.google.android.material:material:1.14.0")
    testImplementation("junit:junit:4.13.2")
}

tasks.register("verifyAndroidArtifact") {
    doLast {
        check(
            configurations.getByName("debugRuntimeClasspath").incoming.artifacts.artifacts.any {
                val id = it.id.componentIdentifier
                id is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                    id.group == "jp.ydog.herdr-kt" && id.module == "herdr-kt-android" && it.file.extension == "aar"
            },
        ) { "herdr-kt Android AAR was not resolved" }
    }
}
