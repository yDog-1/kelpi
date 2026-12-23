plugins {
    id("com.android.application") version "9.2.0"
}

android {
    namespace = "jp.ydog.kelpi.k02backup"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "jp.ydog.kelpi.k02backup"
        minSdk = 26
        targetSdk = 36
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets.named("main") {
        kotlin.directories.add(layout.buildDirectory.dir("generated/host-profile").get().asFile.path)
    }
}

val syncHostProfileSources = tasks.register<Sync>("syncHostProfileSources") {
    val sourceRoot = "../../../../app/src/main/kotlin/jp/ydog/kelpi"
    from("$sourceRoot/host/StructuredTerminalAddress.kt")
    from("$sourceRoot/hoststorage/HostProfileStore.kt")
    into(layout.buildDirectory.dir("generated/host-profile"))
}

tasks.named("preBuild") { dependsOn(syncHostProfileSources) }

kotlin {
    jvmToolchain(17)
}
