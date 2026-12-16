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
    val base = "d1cf92ff2b9772fce7d30c1bd3422b0246be2e44"
    val checkout = rootDir.canonicalFile
    val patchPath = "gradle/herdr-kt/0001-bound-ssh-open.patch"
    val mismatch = "$patchPath must match the committed SDK recipe (HEAD)."
    val invalid = "Invalid .herdr-maven publication. Move it aside and run scripts/publish-herdr-kt.sh."

    fun git(vararg args: String) =
        providers
            .exec {
                workingDir(checkout)
                setEnvironment(environment.filterKeys { !it.startsWith("GIT_", ignoreCase = true) })
                commandLine(
                    "git",
                    "--no-replace-objects",
                    "--git-dir=${checkout.resolve(".git")}",
                    "--work-tree=$checkout",
                    *args,
                )
            }.standardOutput

    fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    fun java.io.File.isSymlink() =
        java.nio.file.Files
            .isSymbolicLink(toPath())

    val patch =
        patchPath.split('/').fold(checkout) { parent, component ->
            parent.resolve(component).also { check(!it.isSymlink()) { mismatch } }
        }
    val entry = git("ls-tree", "HEAD", "--", patchPath).asText.get()
    val patchDigest =
        if (entry.isEmpty()) {
            check(!patch.exists()) { mismatch }
            "none"
        } else {
            val (mode, kind, oid) = entry.substringBefore('\t').split(' ')
            check(mode in listOf("100644", "100755") && kind == "blob") { "Expected a regular committed SDK patch at $patchPath." }
            val committed = git("cat-file", "blob", oid).asBytes.get()
            val local = providers.fileContents(layout.settingsDirectory.file(patchPath)).asBytes.orNull
            check(local != null && local.contentEquals(committed)) { mismatch }
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(committed)
                .hex()
        }
    val receipt = sdkRepository.resolve(".kelpi-sdk-pin")
    check(receipt.isFile && !receipt.isSymlink()) { invalid }
    val pin = receipt.readLines()
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    sdkRepository
        .walkTopDown()
        .onEnter {
            check(!it.isSymlink()) { invalid }
            true
        }.onFail { _, _ -> error(invalid) }
        .filter {
            check(!it.isSymlink()) { invalid }
            it.isFile && it != receipt
        }.sortedBy { it.relativeTo(sdkRepository).invariantSeparatorsPath }
        .forEach {
            digest.update(it.relativeTo(sdkRepository).invariantSeparatorsPath.toByteArray(Charsets.UTF_8))
            digest.update(0.toByte())
            digest.update(it.readBytes())
            digest.update(0.toByte())
        }
    val actual = digest.digest().hex()
    check(pin == listOf(base, patchDigest, actual) || (patchDigest == "none" && pin == listOf(base, actual))) { invalid }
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
