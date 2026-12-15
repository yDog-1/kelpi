plugins {
    id("com.android.application") version "9.2.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
}

android {
    namespace = "jp.ydog.kelpi.probe"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "jp.ydog.kelpi.probe"
        minSdk = providers.gradleProperty("probeMinSdk").orElse("26").get().toInt()
        targetSdk = 36
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("jp.ydog.herdr-kt:herdr-kt:0.1.0-SNAPSHOT")
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.material3:material3")
}

tasks.register("verifyAndroidArtifact") {
    doLast {
        val artifacts = configurations.getByName("debugRuntimeClasspath").incoming.artifacts.artifacts
        val sdk = artifacts.filter {
            val id = it.id.componentIdentifier
            id is org.gradle.api.artifacts.component.ModuleComponentIdentifier && id.group == "jp.ydog.herdr-kt"
        }
        check(sdk.any {
            val id = it.id.componentIdentifier as org.gradle.api.artifacts.component.ModuleComponentIdentifier
            id.module == "herdr-kt-android" && it.file.extension == "aar"
        }) { "Android AAR not resolved: $sdk" }
        println("Resolved SDK AAR: " + sdk.map { it.id.componentIdentifier.toString() + " (" + it.file.extension + ")" })
    }
}
