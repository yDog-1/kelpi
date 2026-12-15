import com.android.build.api.variant.HostTestBuilder
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jlleitschuh.gradle.ktlint")
}

android {
    namespace = "jp.ydog.kelpi"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "jp.ydog.kelpi"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

ktlint {
    version.set("1.7.1")
}

val ktlintCli by configurations.creating

dependencies {
    ktlintCli("com.pinterest.ktlint:ktlint-cli:1.7.1")
    implementation("jp.ydog.herdr-kt:herdr-kt:0.1.0-SNAPSHOT")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")

    testImplementation("junit:junit:4.13.2")
}

// The ktlint plugin does not discover AGP 9's built-in Kotlin source sets.
val kotlinSources = fileTree("src") { include("**/*.kt") }
val checkKotlinSources =
    tasks.register<JavaExec>("checkKotlinSources") {
        classpath = ktlintCli
        mainClass.set("com.pinterest.ktlint.Main")
        args(kotlinSources.files.map { it.absolutePath })
    }
val formatKotlinSources =
    tasks.register<JavaExec>("formatKotlinSources") {
        classpath = ktlintCli
        mainClass.set("com.pinterest.ktlint.Main")
        args("--format")
        args(kotlinSources.files.map { it.absolutePath })
    }
tasks.named("ktlintCheck") { dependsOn(checkKotlinSources) }
tasks.named("ktlintFormat") { dependsOn(formatKotlinSources) }

tasks.register("verifyAndroidArtifact") {
    doLast {
        val artifacts =
            configurations
                .getByName("debugRuntimeClasspath")
                .incoming.artifacts.artifacts
        check(
            artifacts.any {
                val id = it.id.componentIdentifier
                id is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                    id.group == "jp.ydog.herdr-kt" && id.module == "herdr-kt-android" && it.file.extension == "aar"
            },
        ) { "herdr-kt Android AAR was not resolved" }
    }
}

if (providers.gradleProperty("kelpiTerminal").orNull == "true") {
    val local = rootProject.file(".terminal-renderer")
    val renderer = local.resolve("termlib.aar")
    val pins =
        Properties().apply {
            rootProject.file("gradle/terminal-renderer.properties").inputStream().use { load(it) }
        }

    fun sha256(file: java.io.File): String? =
        file.takeIf { it.isFile }?.let {
            MessageDigest
                .getInstance("SHA-256")
                .digest(it.readBytes())
                .joinToString("") { byte -> "%02x".format(byte) }
        }
    val digest = sha256(renderer)
    val pin = local.resolve(".kelpi-terminal-pin").takeIf { it.isFile }?.readLines()
    val notices = local.resolve("assets/notices")
    check(
        digest != null && pin == listOf(pins.getProperty("engine"), pins.getProperty("patched"), digest) &&
            sha256(notices.resolve("CONNECTBOT-APACHE-2.0.txt")) == pins.getProperty("apache_sha") &&
            sha256(notices.resolve("LIBVTERM-MIT.txt")) == pins.getProperty("mit_sha") &&
            sha256(notices.resolve("CONNECTBOT-MODIFICATIONS.txt")) == pins.getProperty("modifications_sha"),
    ) {
        "Missing or invalid terminal renderer. Run scripts/bootstrap-terminal-renderer.sh; see docs/evidence/s04-view."
    }
    android {
        buildTypes.create("terminal") {
            initWith(buildTypes.getByName("debug"))
            applicationIdSuffix = ".s04view"
            matchingFallbacks += "debug"
        }
        sourceSets.getByName("terminal") {
            assets.directories.add(local.resolve("assets").absolutePath)
            kotlin.directories.add("src/s04Verifier/kotlin")
            manifest.srcFile("src/s04Verifier/AndroidManifest.xml")
        }
    }
    androidComponents {
        val terminal = selector().withBuildType("terminal")
        beforeVariants(terminal) { variant ->
            variant.hostTests.getValue(HostTestBuilder.UNIT_TEST_TYPE).enable = true
        }
        onVariants(terminal) { variant ->
            variant.packaging.jniLibs.keepDebugSymbols
                .add("**/*.so")
        }
    }
    dependencies {
        add("terminalImplementation", files(renderer))
        add("terminalImplementation", platform("androidx.compose:compose-bom:2026.05.01"))
        add("terminalImplementation", "androidx.appcompat:appcompat:1.7.1")
        add("terminalImplementation", "androidx.core:core-ktx:1.18.0")
        add("terminalImplementation", "androidx.compose.ui:ui-tooling-preview")
        add("terminalImplementation", "com.google.android.material:material:1.14.0")
        add("terminalImplementation", "org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    }
}
