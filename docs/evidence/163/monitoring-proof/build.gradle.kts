import java.util.Properties

plugins {
    kotlin("jvm") version "2.4.21"
    application
}

val sdk = Properties().apply { file("sdk.properties").inputStream().use(::load) }
val sdkVersion = sdk.getProperty("SDK_VERSION")

kotlin { jvmToolchain(17) }

application { mainClass.set("jp.ydog.kelpi.evidence.monitoring.CoreSmokeKt") }

dependencies {
    implementation("jp.ydog.herdr-kt:herdr-kt-jvm:$sdkVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation(kotlin("test-junit"))
}

val verifySdk = tasks.register("verifySdk") {
    doLast {
        for (name in listOf("runtimeClasspath", "testRuntimeClasspath")) {
            val sdkArtifacts = configurations.getByName(name).resolvedConfiguration.resolvedArtifacts
                .filter { it.moduleVersion.id.group == "jp.ydog.herdr-kt" }
                .map { "${it.moduleVersion.id}:${it.extension}" }
            check(sdkArtifacts == listOf("jp.ydog.herdr-kt:herdr-kt-jvm:$sdkVersion:jar")) { "$name: $sdkArtifacts" }
        }
    }
}

tasks.test { dependsOn(verifySdk) }
tasks.installDist {
    dependsOn(verifySdk)
    destinationDir = file(providers.gradleProperty("monitoringInstallDir").get())
}
