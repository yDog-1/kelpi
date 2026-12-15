plugins { kotlin("jvm") version "2.4.21" }
kotlin { jvmToolchain(17) }
dependencies {
    implementation("jp.ydog.herdr-kt:herdr-kt:0.1.0-SNAPSHOT")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
}
tasks.register<JavaExec>("probe") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "ProbeKt"
}
