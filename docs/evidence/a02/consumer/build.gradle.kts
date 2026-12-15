plugins {
    id("com.android.application") version "9.2.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
}

android {
    namespace = "jp.ydog.kelpi.a02"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "jp.ydog.kelpi.a02"
        minSdk = 26
        targetSdk = 36
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("jp.ydog.herdr-kt:herdr-kt:0.1.0-SNAPSHOT")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.runtime:runtime")
}

tasks.register("verifyAndroidArtifact") {
    doLast {
        val artifacts = configurations.getByName("debugRuntimeClasspath").incoming.artifacts.artifacts
        check(artifacts.any {
            val id = it.id.componentIdentifier
            id is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                id.group == "jp.ydog.herdr-kt" && id.module == "herdr-kt-android" &&
                id.version == "0.1.0-SNAPSHOT" && it.file.extension == "aar"
        }) { "Pinned Android AAR was not resolved" }
        println("Resolved herdr-kt-android:0.1.0-SNAPSHOT AAR")
    }
}
