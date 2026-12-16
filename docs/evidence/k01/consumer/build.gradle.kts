plugins {
    kotlin("jvm") version "2.4.21"
    application
}

kotlin { jvmToolchain(17) }
sourceSets.main { kotlin.srcDir(providers.gradleProperty("keysSource").get()) }
dependencies {
    implementation("jp.ydog.herdr-kt:herdr-kt:0.1.0-SNAPSHOT")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.87")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
}
application { mainClass = "ProbeKt" }
