import groovy.json.JsonSlurper
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Properties

rootProject.name = "kelpi-monitoring-proof"

val sdk = Properties().apply { file("sdk.properties").inputStream().use(::load) }
val bundle = file(providers.gradleProperty("monitoringBundle").get()).toPath()
val manifest = bundle.resolve("manifest.json")

fun sha256(file: File): String =
    MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

check(!Files.isSymbolicLink(manifest) && Files.isRegularFile(manifest)) { "Missing bundle manifest" }
check(sha256(manifest.toFile()) == providers.gradleProperty("monitoringManifestSha256").get()) {
    "Monitoring bundle manifest digest mismatch"
}
val metadata = JsonSlurper().parse(manifest.toFile()) as Map<*, *>
check(metadata["version"] == sdk.getProperty("SDK_VERSION") && metadata["android"] == "false") {
    "Expected the pinned monitoring JVM bundle"
}
val actual = Files.walk(bundle).use { paths ->
    paths.iterator().asSequence().mapNotNull { entry ->
        check(!Files.isSymbolicLink(entry)) { "Symlink in monitoring bundle: $entry" }
        if (Files.isDirectory(entry) || entry == manifest) null else {
            check(Files.isRegularFile(entry)) { "Unexpected bundle entry: $entry" }
            bundle.relativize(entry).toString() to sha256(entry.toFile())
        }
    }.toMap()
}
check(actual == metadata["files"]) { "Monitoring bundle files do not match manifest" }

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        exclusiveContent {
            forRepository { maven { url = bundle.resolve("repository").toUri() } }
            filter { includeGroup("jp.ydog.herdr-kt") }
        }
        mavenCentral()
    }
}
