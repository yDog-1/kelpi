import com.android.build.api.variant.HostTestBuilder
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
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
        versionCode = 2
        versionName = "0.2.0"
    }

    buildFeatures {
        compose = true
    }

    sourceSets.getByName("testDebug") {
        kotlin.directories.add("src/fixture/kotlin/jp/ydog/kelpi/session")
    }

    // All three Bouncy Castle JARs carry the same license.
    packaging.resources.pickFirsts.add("META-INF/LICENSE.md")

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

val herdrKtGroup = "jp.ydog.herdr-kt"
val herdrKtVersion = "0.2.0"
val savedSshCryptoVersion = "1.87"
// JAR SHA-256 values from https://repo.maven.apache.org/maven2/org/bouncycastle/.
val savedSshCryptoDigests =
    mapOf(
        "bcpkix-jdk18on" to "a44be2660d72ed88673372b8cc2d53a25a5aaf27122fb803ed93f07147536aa1",
        "bcprov-jdk18on" to "12d2d3dd82a9ec15e92ec7c7943ee64f6097c6dc12c07e984f1693b77565b9aa",
        "bcutil-jdk18on" to "af46dd381553fdc466cd0c18f8bf2144c7dbcb7337eee3e16cab15e96613ddf0",
    )

dependencies {
    ktlintCli("com.pinterest.ktlint:ktlint-cli:1.8.0")
    implementation("$herdrKtGroup:herdr-kt:$herdrKtVersion")
    implementation("org.bouncycastle:bcpkix-jdk18on:$savedSshCryptoVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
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

val verifySavedSshCrypto =
    tasks.register("verifySavedSshCrypto") {
        doLast {
            val jars =
                configurations
                    .getByName("debugRuntimeClasspath")
                    .incoming
                    .artifactView {
                        componentFilter { it is ModuleComponentIdentifier && it.group == "org.bouncycastle" }
                    }.artifacts.artifacts
            check(jars.size == savedSshCryptoDigests.size) { "Unexpected saved SSH crypto artifacts" }
            for (jar in jars) {
                val id = jar.id.componentIdentifier as ModuleComponentIdentifier
                val digest = MessageDigest.getInstance("SHA-256").digest(jar.file.readBytes()).joinToString("") { "%02x".format(it) }
                check(id.version == savedSshCryptoVersion && digest == savedSshCryptoDigests[id.module]) {
                    "Saved SSH crypto checksum mismatch for $id"
                }
            }
        }
    }
tasks.named("preBuild") { dependsOn(verifySavedSshCrypto) }

if (providers.gradleProperty("kelpiFixture").orNull == "true") {
    val incompatible =
        listOf("kelpiTerminal", "kelpiS05", "kelpiS06", "kelpiProductionTerminal")
            .filter { providers.gradleProperty(it).orNull == "true" }
    check(incompatible.isEmpty()) {
        val flags = incompatible.joinToString { "-P$it=true" }
        "-PkelpiFixture=true cannot be combined with $flags. Run them in separate Gradle invocations."
    }
    dependencyLocking { lockMode = LockMode.STRICT }
    android.buildTypes.create("fixture") {
        initWith(android.buildTypes.getByName("debug"))
        applicationIdSuffix = ".fixture"
        matchingFallbacks += "debug"
    }
}

val terminalBuilds =
    buildList {
        if (providers.gradleProperty("kelpiTerminal").orNull == "true") add("terminal")
        if (providers.gradleProperty("kelpiS05").orNull == "true") add("s05")
        if (providers.gradleProperty("kelpiS06").orNull == "true") add("s06")
    }

val productionTerminal = providers.gradleProperty("kelpiProductionTerminal").orNull == "true"
android {
    for (type in listOf("debug", "release")) {
        sourceSets.getByName(type).kotlin.directories.add(
            if (productionTerminal) "src/connectedTerminal/kotlin" else "src/connectedFallback/kotlin",
        )
    }
    sourceSets
        .findByName("fixture")
        ?.kotlin
        ?.directories
        ?.add("src/connectedFallback/kotlin")
}
if (productionTerminal) {
    dependencyLocking {
        lockFile = file("gradle-production-terminal.lockfile")
        lockMode = LockMode.STRICT
    }
}

for ((localName, types) in listOf(
    ".terminal-renderer" to terminalBuilds,
    ".terminal-renderer-release" to if (productionTerminal) listOf("debug", "release") else emptyList(),
)) {
    if (types.isEmpty()) continue
    val production = localName == ".terminal-renderer-release"
    val local = rootProject.file(localName)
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
    val expectedPin =
        listOfNotNull(
            pins.getProperty("engine"),
            pins.getProperty("patched"),
            if (production) "release" else null,
            digest,
        )
    val notices = local.resolve("assets/notices")
    check(
        digest != null && pin == expectedPin &&
            sha256(notices.resolve("CONNECTBOT-APACHE-2.0.txt")) == pins.getProperty("apache_sha") &&
            sha256(notices.resolve("LIBVTERM-MIT.txt")) == pins.getProperty("mit_sha") &&
            sha256(notices.resolve("CONNECTBOT-MODIFICATIONS.txt")) == pins.getProperty("modifications_sha"),
    ) {
        "Missing or invalid terminal renderer. Run scripts/bootstrap-terminal-renderer.sh; see docs/evidence/s04-view."
    }
    for (type in types) {
        android {
            if (!production) {
                buildTypes.create(type) {
                    initWith(buildTypes.getByName("debug"))
                    applicationIdSuffix =
                        when (type) {
                            "terminal" -> ".s04view"
                            "s05" -> ".s05"
                            else -> ".s06"
                        }
                    matchingFallbacks += "debug"
                }
            }
            sourceSets.getByName(type) {
                if (!production) {
                    kotlin.directories.add(
                        if (type == "terminal") "src/connectedFallback/kotlin" else "src/connectedTerminal/kotlin",
                    )
                }
                assets.directories.add(local.resolve("assets").absolutePath)
                if (type == "terminal") {
                    kotlin.directories.add("src/s04Verifier/kotlin")
                    manifest.srcFile("src/s04Verifier/AndroidManifest.xml")
                } else {
                    if (!production) kotlin.directories.add("src/development/kotlin")
                    kotlin.directories.add("src/terminal/java")
                    assets.directories.add("src/terminal/assets")
                }
            }
        }
        androidComponents {
            val rendererVariant = selector().withBuildType(type)
            beforeVariants(rendererVariant) { variant ->
                if (type == "terminal") variant.hostTests.getValue(HostTestBuilder.UNIT_TEST_TYPE).enable = true
            }
            onVariants(rendererVariant) { variant ->
                variant.packaging.jniLibs.keepDebugSymbols
                    .add("**/*.so")
            }
        }
        dependencies {
            add("${type}Implementation", files(renderer))
            add("${type}Implementation", platform("androidx.compose:compose-bom:2026.06.01"))
            add("${type}Implementation", "androidx.appcompat:appcompat:1.8.0")
            add("${type}Implementation", "androidx.core:core-ktx:1.18.0")
            add("${type}Implementation", "androidx.compose.ui:ui-tooling-preview")
            add("${type}Implementation", "com.google.android.material:material:1.14.0")
            add("${type}Implementation", "org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
        }
    }
}

val herdrKtClasspaths = android.buildTypes.names.flatMap { listOf("${it}CompileClasspath", "${it}RuntimeClasspath") }
tasks.register("verifyAndroidArtifact") {
    doLast {
        val expected = "$herdrKtGroup:herdr-kt-android:$herdrKtVersion"
        for (classpath in herdrKtClasspaths) {
            val artifacts =
                configurations
                    .getByName(classpath)
                    .incoming
                    .artifactView {
                        componentFilter { it is ModuleComponentIdentifier && it.group == herdrKtGroup }
                    }.artifacts.artifacts
            val artifact = artifacts.singleOrNull()
            check(artifact != null && artifact.id.componentIdentifier.displayName == expected && artifact.file.extension == "aar") {
                "$classpath: expected only $expected as an AAR, found ${artifacts.map { it.id }}"
            }
            logger.lifecycle("$classpath: $expected (${artifact.variant.displayName}, ${artifact.file.name})")
        }
    }
}
