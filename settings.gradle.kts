pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android(\\..*)?")
                includeGroupByRegex("com\\.google(\\..*)?")
                includeGroupByRegex("androidx(\\..*)?")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

val sdkRepository = rootDir.resolve(".herdr-maven")
check(
    sdkRepository.isDirectory &&
        !java.nio.file.Files
            .isSymbolicLink(sdkRepository.toPath()),
) {
    "Publish the pinned SDK first with scripts/publish-herdr-kt.sh /path/to/herdr-kt."
}
run {
    val pin = sdkRepository.resolve(".kelpi-sdk-pin").takeIf { it.isFile }?.readLines()
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    sdkRepository
        .walkTopDown()
        .filter { it.isFile && it.name != ".kelpi-sdk-pin" }
        .sortedBy { it.relativeTo(sdkRepository).invariantSeparatorsPath }
        .forEach {
            digest.update(it.relativeTo(sdkRepository).invariantSeparatorsPath.toByteArray(Charsets.UTF_8))
            digest.update(0.toByte())
            digest.update(it.readBytes())
            digest.update(0.toByte())
        }
    val actual = digest.digest().joinToString("") { "%02x".format(it) }
    check(pin == listOf("d1cf92ff2b9772fce7d30c1bd3422b0246be2e44", actual)) {
        "Invalid .herdr-maven publication. Move it aside and run scripts/publish-herdr-kt.sh."
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        exclusiveContent {
            forRepository { maven { url = uri(rootDir.resolve(".herdr-maven")) } }
            filter { includeGroup("jp.ydog.herdr-kt") }
        }
        google {
            content {
                includeGroupByRegex("com\\.android(\\..*)?")
                includeGroupByRegex("com\\.google(\\..*)?")
                includeGroupByRegex("androidx(\\..*)?")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "Kelpi"
include(":app")
